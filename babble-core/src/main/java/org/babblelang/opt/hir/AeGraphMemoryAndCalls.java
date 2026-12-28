package org.babblelang.opt.hir;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.effects.Effect;
import org.babblelang.ir.egraph.EGraph;
import org.babblelang.ir.egraph.ENode;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirMatchers;
import org.babblelang.ir.hir.IrEffect;
import org.babblelang.opt.HirEffectAnalysis;
import org.babblelang.opt.HirRewriter;

/**
 * Epoch-keyed alias-partitioned memory reads, unified GVN store-to-load forwarding, and pure/unary
 * call value-numbering for {@link AeGraphBuilder} ({@code BIP057-I3}).
 */
final class AeGraphMemoryAndCalls {
    private final AeGraphBuilder b;

    AeGraphMemoryAndCalls(AeGraphBuilder builder) {
        this.b = builder;
    }

    // ---------------------------------------------------------------- heap fields & alias RLE

    AeGraphBuilder.Res visitFieldSet(HirExpr.FieldSet a, AeGraphState state) {
        return switch (a.target()) {
            case HirFieldTarget.ThisField tf -> visitThisFieldAssign(a, tf, state);
            case HirFieldTarget.JavaField jf -> visitJavaFieldAssign(a, jf, state);
            case HirFieldTarget.ThisFieldInit _,
                    HirFieldTarget.ModuleExport _,
                    HirFieldTarget.DynamicMember _ ->
                    b.visitGeneric(a, state);
        };
    }

    AeGraphBuilder.Res visitFieldGet(HirExpr.FieldGet g, AeGraphState state) {
        return switch (g.target()) {
            case HirFieldTarget.ThisField tf -> visitThisFieldGet(g, tf, state);
            case HirFieldTarget.JavaField jf -> visitJavaFieldGet(g, jf, state);
            case HirFieldTarget.ModuleExport me -> visitModuleExportGet(g, me, state);
            case HirFieldTarget.DynamicMember _, HirFieldTarget.ThisFieldInit _ ->
                    b.visitGeneric(g, state);
        };
    }

    private AeGraphBuilder.Res visitThisFieldAssign(
            HirExpr.FieldSet a, HirFieldTarget.ThisField tf, AeGraphState state) {
        AeGraphBuilder.Res recv = b.visit(a.receiver(), state);
        AeGraphBuilder.Res val = b.visit(a.value(), state);
        HirExpr.FieldSet cur =
                (recv.expr() != a.receiver() || val.expr() != a.value())
                        ? a.withReceiverAndValue(recv.expr(), val.expr())
                        : a;
        IrEffect eff = b.fx.shallowEffectOf(cur);
        state.applyMemoryBarrier(eff);
        b.currentStmtHasPriorEffect = true;
        boolean hasKnownField =
                (tf.classId() >= 0 && tf.memberIndex() >= 0)
                        || (tf.externalClassJvmName() != null && tf.memberName() != null);
        boolean canForwardStore =
                a.operator() == null
                        && AeGraphBuilder.isNoOpWidening(
                                val.expr().meta().kind(), a.meta().wideningRank());
        if (canForwardStore && hasKnownField) {
            IrEffect.AliasClass alias = b.fx.aliasOf(cur.receiver());
            int ep = state.effectiveMemEpochFor(alias);
            String sym =
                    AeGraphState.babbleFieldSymbol(
                            tf.classId(),
                            tf.externalClassJvmName(),
                            tf.memberIndex(),
                            tf.memberName());
            PrimitiveKind storedKind = val.expr().meta().kind();
            state.graph.bindGvn(
                    ENode.read(ENode.Op.FIELD_GET, sym, ep, storedKind, recv.valId()), val.valId());
            if (storedKind.isPrimitive()) {
                int boxedId =
                        state.graph.addAndElaborate(
                                ENode.convert(PrimitiveKind.NONE, val.valId()), true);
                state.graph.bindGvn(
                        ENode.read(ENode.Op.FIELD_GET, sym, ep, PrimitiveKind.NONE, recv.valId()),
                        boxedId);
            }
        }
        boolean sameResultValue =
                canForwardStore
                        && val.expr().meta().kind() == cur.meta().kind()
                        && val.expr().meta().wideningRank() < 0;
        return sameResultValue
                ? b.pinStatementResult(cur, val.valId(), state)
                : b.freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    private AeGraphBuilder.Res visitJavaFieldAssign(
            HirExpr.FieldSet a, HirFieldTarget.JavaField jf, AeGraphState state) {
        AeGraphBuilder.Res recv =
                a.receiver() != null && (!jf.target().isStatic() || !jf.pureStaticReceiver())
                        ? b.visit(a.receiver(), state)
                        : AeGraphBuilder.Res.pure(a.receiver(), -1);
        AeGraphBuilder.Res val = b.visit(a.value(), state);
        HirExpr.FieldSet cur =
                (recv.expr() != a.receiver() || val.expr() != a.value())
                        ? a.withReceiverAndValue(recv.expr(), val.expr())
                        : a;
        IrEffect eff = b.fx.shallowEffectOf(cur);
        state.applyMemoryBarrier(eff);
        b.currentStmtHasPriorEffect = true;
        boolean canForwardStore =
                a.operator() == null
                        && AeGraphBuilder.isNoOpWidening(
                                val.expr().meta().kind(), a.meta().wideningRank());
        if (canForwardStore) {
            IrEffect.AliasClass alias =
                    jf.target().isStatic()
                            ? IrEffect.AliasClass.SHARED
                            : b.fx.aliasOf(cur.receiver());
            int ep = state.effectiveMemEpochFor(alias);
            String sym = state.javaFieldSymbol(jf.target().field());
            PrimitiveKind storedKind = val.expr().meta().kind();
            ENode key =
                    jf.target().isStatic()
                            ? ENode.read(ENode.Op.JAVA_FIELD_GET, sym, ep, storedKind)
                            : ENode.read(
                                    ENode.Op.JAVA_FIELD_GET, sym, ep, storedKind, recv.valId());
            state.graph.bindGvn(key, val.valId());
        }
        boolean sameResultValue =
                canForwardStore
                        && val.expr().meta().kind() == cur.meta().kind()
                        && val.expr().meta().wideningRank() < 0;
        return sameResultValue
                ? b.pinStatementResult(cur, val.valId(), state)
                : b.freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    private AeGraphBuilder.Res visitThisFieldGet(
            HirExpr.FieldGet g, HirFieldTarget.ThisField tf, AeGraphState state) {
        AeGraphBuilder.Res recv = b.visit(g.receiver(), state);
        HirExpr.FieldGet cur = recv.expr() != g.receiver() ? g.withReceiver(recv.expr()) : g;
        IrEffect eff = b.fx.shallowEffectOf(cur);
        boolean hasKnownField =
                (tf.classId() >= 0 && tf.memberIndex() >= 0)
                        || (tf.externalClassJvmName() != null && tf.memberName() != null);
        boolean eligible =
                hasKnownField
                        && cur.meta().checkedType() == null
                        && cur.meta().wideningRank() < 0
                        && (eff.isValueNumberable()
                                || (eff.kind() == IrEffect.Kind.READ && eff.deterministic()));
        if (!eligible || state.graph.overBudget()) {
            b.noteEffect(eff, state);
            return b.freshOpaqueRes(cur, cur.meta().kind(), false, state);
        }
        int epoch = state.effectiveMemEpochFor(eff.alias());
        String sym =
                AeGraphState.babbleFieldSymbol(
                        tf.classId(), tf.externalClassJvmName(), tf.memberIndex(), tf.memberName());
        int recvId = recv.operandValId();
        ENode node = ENode.read(ENode.Op.FIELD_GET, sym, epoch, cur.meta().kind(), recvId);
        return b.finishAeGraphNode(
                cur,
                node,
                eff,
                5,
                recvId,
                state,
                true,
                true,
                recv.exprDroppable(),
                recv.unemittedNonDroppables());
    }

    private AeGraphBuilder.Res visitJavaFieldGet(
            HirExpr.FieldGet g, HirFieldTarget.JavaField jf, AeGraphState state) {
        AeGraphBuilder.Res recv =
                g.receiver() != null && (!jf.target().isStatic() || !jf.pureStaticReceiver())
                        ? b.visit(g.receiver(), state)
                        : AeGraphBuilder.Res.pure(g.receiver(), -1);
        HirExpr.FieldGet cur = recv.expr() != g.receiver() ? g.withReceiver(recv.expr()) : g;
        IrEffect eff = b.fx.shallowEffectOf(cur);
        boolean eligible =
                cur.meta().checkedType() == null
                        && cur.meta().wideningRank() < 0
                        && (eff.isValueNumberable()
                                || (eff.kind() == IrEffect.Kind.READ && eff.deterministic()));
        if (!eligible || state.graph.overBudget()) {
            b.noteEffect(eff, state);
            return b.freshOpaqueRes(cur, cur.meta().kind(), false, state);
        }
        int epoch = state.effectiveMemEpochFor(eff.alias());
        String sym = state.javaFieldSymbol(jf.target().field());
        int recvId = recv.operandValId();
        ENode node =
                jf.target().isStatic()
                        ? ENode.read(ENode.Op.JAVA_FIELD_GET, sym, epoch, cur.meta().kind())
                        : ENode.read(
                                ENode.Op.JAVA_FIELD_GET, sym, epoch, cur.meta().kind(), recvId);
        return b.finishAeGraphNode(
                cur,
                node,
                eff,
                5,
                recvId,
                state,
                true,
                false,
                recv.exprDroppable(),
                recv.unemittedNonDroppables());
    }

    AeGraphBuilder.Res visitArrayOp(
            HirExpr.Intrinsic in,
            org.babblelang.ir.hir.HirIntrinsic.ArrayOp op,
            AeGraphState state) {
        AeGraphBuilder.Res recv = b.visit(in.receiver(), state);
        List<HirExpr> newArgs = null;
        List<Integer> argValIds = new ArrayList<>(in.args().size());
        boolean allArgsDrop = recv.exprDroppable();
        List<AeGraphExtractor.SubExpr> obligations = recv.unemittedNonDroppables();
        for (int i = 0; i < in.args().size(); i++) {
            HirExpr old = in.args().get(i);
            AeGraphBuilder.Res r = b.visit(old, state);
            argValIds.add(r.operandValId());
            allArgsDrop &= r.exprDroppable();
            obligations = AeGraphBuilder.mergeObligations(obligations, r.unemittedNonDroppables());
            if (r.expr() != old) {
                if (newArgs == null) newArgs = new ArrayList<>(in.args());
                newArgs.set(i, r.expr());
            }
        }
        HirExpr.Intrinsic cur =
                (recv.expr() != in.receiver() || newArgs != null)
                        ? in.withReceiverAndArgs(recv.expr(), newArgs != null ? newArgs : in.args())
                        : in;
        IrEffect eff = b.fx.shallowEffectOf(cur);
        if (op.kind() == LoweringTargets.ArrayOpKind.SIZE
                && cur.meta().checkedType() == null
                && cur.meta().wideningRank() < 0
                && !state.graph.overBudget()) {
            ENode node =
                    ENode.read(ENode.Op.ARRAY_LEN, null, 0, PrimitiveKind.INT, recv.operandValId());
            return b.finishAeGraphNode(
                    cur,
                    node,
                    eff,
                    5,
                    recv.operandValId(),
                    state,
                    true,
                    false,
                    allArgsDrop,
                    obligations);
        }
        if (op.kind() == LoweringTargets.ArrayOpKind.GET
                && !argValIds.isEmpty()
                && cur.meta().checkedType() == null
                && cur.meta().wideningRank() < 0
                && (eff.isValueNumberable()
                        || (eff.kind() == IrEffect.Kind.READ && eff.deterministic()))
                && !state.graph.overBudget()) {
            int epoch = state.effectiveMemEpochFor(eff.alias());
            ENode node =
                    ENode.read(
                            ENode.Op.ARRAY_GET,
                            null,
                            epoch,
                            cur.meta().kind(),
                            recv.operandValId(),
                            argValIds.get(0));
            return b.finishAeGraphNode(
                    cur,
                    node,
                    eff,
                    5,
                    Math.max(recv.operandValId(), argValIds.get(0)),
                    state,
                    true,
                    false,
                    allArgsDrop,
                    obligations);
        }
        b.noteEffect(eff, state);
        return b.freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    AeGraphBuilder.Res visitSliceOp(
            HirExpr.Intrinsic in,
            org.babblelang.ir.hir.HirIntrinsic.SliceOp op,
            AeGraphState state) {
        AeGraphBuilder.Res recv =
                in.receiver() != null
                        ? b.visit(in.receiver(), state)
                        : AeGraphBuilder.Res.pure(null, -1);
        List<HirExpr> newArgs = null;
        List<Integer> argValIds = new ArrayList<>(in.args().size());
        boolean allArgsDrop = recv.exprDroppable();
        List<AeGraphExtractor.SubExpr> obligations = recv.unemittedNonDroppables();
        for (int i = 0; i < in.args().size(); i++) {
            HirExpr old = in.args().get(i);
            AeGraphBuilder.Res r = b.visit(old, state);
            argValIds.add(r.operandValId());
            allArgsDrop &= r.exprDroppable();
            obligations = AeGraphBuilder.mergeObligations(obligations, r.unemittedNonDroppables());
            if (r.expr() != old) {
                if (newArgs == null) newArgs = new ArrayList<>(in.args());
                newArgs.set(i, r.expr());
            }
        }
        HirExpr.Intrinsic cur =
                (recv.expr() != in.receiver() || newArgs != null)
                        ? in.withReceiverAndArgs(recv.expr(), newArgs != null ? newArgs : in.args())
                        : in;
        IrEffect eff = b.fx.shallowEffectOf(cur);
        if (op.kind() == LoweringTargets.SliceOpKind.SIZE
                && cur.receiver() != null
                && cur.meta().checkedType() == null
                && cur.meta().wideningRank() < 0
                && !state.graph.overBudget()) {
            ENode node =
                    ENode.read(
                            ENode.Op.ARRAY_LEN, "slice", 0, PrimitiveKind.INT, recv.operandValId());
            return b.finishAeGraphNode(
                    cur,
                    node,
                    eff,
                    5,
                    recv.operandValId(),
                    state,
                    true,
                    false,
                    allArgsDrop,
                    obligations);
        }
        if (op.kind() == LoweringTargets.SliceOpKind.GET
                && cur.receiver() != null
                && !argValIds.isEmpty()
                && cur.meta().checkedType() == null
                && cur.meta().wideningRank() < 0
                && (eff.isValueNumberable()
                        || (eff.kind() == IrEffect.Kind.READ && eff.deterministic()))
                && !state.graph.overBudget()) {
            int epoch = state.effectiveMemEpochFor(eff.alias());
            ENode node =
                    ENode.read(
                            ENode.Op.ARRAY_GET,
                            "slice",
                            epoch,
                            cur.meta().kind(),
                            recv.operandValId(),
                            argValIds.get(0));
            return b.finishAeGraphNode(
                    cur,
                    node,
                    eff,
                    5,
                    Math.max(recv.operandValId(), argValIds.get(0)),
                    state,
                    true,
                    false,
                    allArgsDrop,
                    obligations);
        }
        b.noteEffect(eff, state);
        return b.freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    private AeGraphBuilder.Res visitModuleExportGet(
            HirExpr.FieldGet g, HirFieldTarget.ModuleExport me, AeGraphState state) {
        AeGraphBuilder.Res recv = b.visit(g.receiver(), state);
        HirExpr.FieldGet cur = recv.expr() != g.receiver() ? g.withReceiver(recv.expr()) : g;
        IrEffect eff = b.fx.shallowEffectOf(cur);
        if (cur.meta().checkedType() == null
                && cur.meta().wideningRank() < 0
                && !state.graph.overBudget()) {
            String sym = me.target().index() + "#" + me.target().name();
            ENode node =
                    ENode.read(
                            ENode.Op.MODULE_EXPORT_GET,
                            sym,
                            0,
                            cur.meta().kind(),
                            recv.operandValId());
            return b.finishAeGraphNode(
                    cur,
                    node,
                    eff,
                    5,
                    recv.operandValId(),
                    state,
                    true,
                    false,
                    recv.exprDroppable(),
                    recv.unemittedNonDroppables());
        }
        b.noteEffect(eff, state);
        return b.freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    AeGraphBuilder.Res visitNameRead(HirExpr.NameRead nr, AeGraphState state) {
        IrEffect eff = b.fx.shallowEffectOf(nr);
        if (nr.meta().checkedType() != null
                || nr.meta().wideningRank() >= 0
                || state.graph.overBudget()) {
            b.noteEffect(eff, state);
            return b.freshOpaqueRes(nr, nr.meta().kind(), false, state);
        }
        if (nr.finalBinding() && nr.definitelyDefined()) {
            int id =
                    state.graph.addAndElaborate(
                            ENode.read(ENode.Op.NAME_READ, nr.name(), -1, nr.meta().kind()), true);
            state.registerFinalNameRead(id, nr);
            return AeGraphBuilder.Res.pure(nr, id);
        }
        if (eff.isValueNumberable() || (eff.kind() == IrEffect.Kind.READ && eff.deterministic())) {
            int ep = state.effectiveMemEpochFor(eff.alias());
            ENode node = ENode.read(ENode.Op.NAME_READ, nr.name(), ep, nr.meta().kind());
            return b.finishAeGraphNode(nr, node, eff, 5, -1, state, true, false, true, List.of());
        }
        b.noteEffect(eff, state);
        return b.freshOpaqueRes(nr, nr.meta().kind(), false, state);
    }

    // ---------------------------------------------------------------- calls

    AeGraphBuilder.Res visitJavaMethodCall(
            HirExpr.Call c, HirCallTarget.JavaMethod jm, AeGraphState state) {
        AeGraphBuilder.Res recv =
                c.receiver() != null && (!jm.target().isStatic() || !jm.pureStaticReceiver())
                        ? b.visit(c.receiver(), state)
                        : AeGraphBuilder.Res.pure(c.receiver(), -1);
        List<Integer> argIds = new ArrayList<>(c.args().size());
        int argCostSum = (!jm.target().isStatic() && c.receiver() != null) ? recv.exprCost() : 0;
        boolean allKidsDrop = recv.exprDroppable();
        List<AeGraphExtractor.SubExpr> obligations = recv.unemittedNonDroppables();
        List<HirCallArg> newArgs = null;
        for (int i = 0; i < c.args().size(); i++) {
            HirCallArg old = c.args().get(i);
            AeGraphBuilder.Res ar = b.visit(old.value(), state);
            argIds.add(ar.operandValId());
            argCostSum += ar.exprCost();
            allKidsDrop &= ar.exprDroppable();
            obligations = AeGraphBuilder.mergeObligations(obligations, ar.unemittedNonDroppables());
            if (ar.expr() != old.value()) {
                if (newArgs == null) newArgs = new ArrayList<>(c.args());
                newArgs.set(i, old.withValue(ar.expr()));
            }
        }
        HirExpr.Call cur = c.withReceiverAndArgs(recv.expr(), newArgs != null ? newArgs : c.args());
        HirExpr folded = HirIntrinsicFolder.tryFoldJavaCall(cur, b.module);
        if (folded != null) {
            b.rewrites[0]++;
            return b.visit(folded, state);
        }
        IrEffect eff = b.fx.shallowEffectOf(cur);
        Method m = jm.target().method();
        String sym = HirENodeSupport.javaMethodSymbol(jm.target().isStatic(), m);
        boolean algUnary = HirENodeSupport.isAlgebraicUnaryJavaEligible(cur, b.module);
        if (algUnary) {
            state.callTemplates.putIfAbsent(sym, cur);
            state.graph.registerCallProps(
                    sym,
                    new EGraph.CallProps(
                            HirEffectAnalysis.isIdempotentCall(cur, b.module),
                            false,
                            cur.meta().isCommutative(),
                            false,
                            HirEffectAnalysis.isMonotoneCall(cur, b.module),
                            HirEffectAnalysis.isInjectiveCall(cur, b.module)));
        } else if (cur.meta().isCommutative() && argIds.size() == 2 && jm.target().isStatic()) {
            state.graph.registerCallProps(
                    sym, new EGraph.CallProps(false, false, true, false, false, false));
        }
        boolean canValueNumber =
                (eff.isValueNumberable() && AeGraphExtractor.isCseReturnable(cur.meta()))
                        || algUnary;
        if (canValueNumber
                && cur.meta().wideningRank() < 0
                && (cur.meta().checkedType() == null || algUnary)
                && !state.graph.overBudget()) {
            int[] callArgs =
                    jm.target().isStatic()
                            ? AeGraphExtractor.toIntArray(argIds)
                            : prepend(recv.operandValId(), argIds);
            ENode node = ENode.call(sym, cur.meta().kind(), callArgs);
            boolean allowCse =
                    eff.isValueNumberable()
                            && AeGraphExtractor.isCseReturnable(cur.meta())
                            && cur.meta().checkedType() == null;
            return b.finishAeGraphNode(
                    cur,
                    node,
                    eff,
                    HirENodeSupport.opCost(ENode.Op.CALL) + argCostSum,
                    maxOf(callArgs),
                    state,
                    allowCse,
                    algUnary,
                    allKidsDrop,
                    obligations);
        }
        b.noteEffect(eff, state);
        return b.freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    AeGraphBuilder.Res visitDirectBabbleCall(
            HirExpr.Call c, HirCallTarget.DirectBabble db, AeGraphState state) {
        AeGraphBuilder.Res recvRes = b.visit(c.receiver(), state);
        HirExpr newCallee = recvRes.expr();
        List<Integer> argIds = new ArrayList<>(c.args().size());
        int argCostSum = 0;
        boolean allKidsDrop = recvRes.exprDroppable();
        List<AeGraphExtractor.SubExpr> obligations = recvRes.unemittedNonDroppables();
        List<HirCallArg> newArgs = null;
        for (int i = 0; i < c.args().size(); i++) {
            HirCallArg old = c.args().get(i);
            AeGraphBuilder.Res ar = b.visit(old.value(), state);
            argIds.add(ar.operandValId());
            argCostSum += ar.exprCost();
            allKidsDrop &= ar.exprDroppable();
            obligations = AeGraphBuilder.mergeObligations(obligations, ar.unemittedNonDroppables());
            if (ar.expr() != old.value()) {
                if (newArgs == null) newArgs = new ArrayList<>(c.args());
                newArgs.set(i, old.withValue(ar.expr()));
            }
        }
        HirExpr.Call cur = c.withReceiverAndArgs(newCallee, newArgs != null ? newArgs : c.args());
        IrEffect eff = b.fx.shallowEffectOf(cur);
        String sym = HirENodeSupport.babbleCallSymbol(db);
        boolean algUnary = HirENodeSupport.isAlgebraicUnaryBabbleEligible(cur, b.module);
        boolean comm = AeGraphExtractor.isCommutativeBabbleCall(cur, b.module);
        if (algUnary || comm) {
            if (algUnary) {
                state.callTemplates.putIfAbsent(sym, cur);
            }
            state.graph.registerCallProps(
                    sym,
                    new EGraph.CallProps(
                            algUnary && HirEffectAnalysis.isIdempotentCall(cur, b.module),
                            false,
                            comm,
                            false,
                            algUnary && HirEffectAnalysis.isMonotoneCall(cur, b.module),
                            algUnary && HirEffectAnalysis.isInjectiveCall(cur, b.module)));
        }
        boolean canValueNumber =
                (eff.isValueNumberable() && AeGraphExtractor.isCseReturnable(cur.meta()))
                        || algUnary;
        if (canValueNumber
                && cur.meta().checkedType() == null
                && cur.meta().wideningRank() < 0
                && (db.binding() == null || db.binding().isIdentityPositional())
                && !state.graph.overBudget()) {
            int[] callArgs = AeGraphExtractor.toIntArray(argIds);
            ENode node = ENode.call(sym, cur.meta().kind(), callArgs);
            boolean allowCse =
                    eff.isValueNumberable() && AeGraphExtractor.isCseReturnable(cur.meta());
            return b.finishAeGraphNode(
                    cur,
                    node,
                    eff,
                    HirENodeSupport.opCost(ENode.Op.CALL) + argCostSum,
                    maxOf(callArgs),
                    state,
                    allowCse,
                    algUnary,
                    allKidsDrop,
                    obligations);
        }
        b.noteEffect(eff, state);
        return b.freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    AeGraphBuilder.Res visitDirectStaticMethodCall(
            HirExpr.Call c, HirCallTarget.DirectStaticMethod ds, AeGraphState state) {
        AeGraphBuilder.Res recvRes = b.visit(c.receiver(), state);
        HirExpr newRecv = recvRes.expr();
        List<Integer> argIds = new ArrayList<>(c.args().size());
        boolean allKidsDrop = recvRes.exprDroppable();
        List<AeGraphExtractor.SubExpr> obligations = recvRes.unemittedNonDroppables();
        List<HirCallArg> newArgs = null;
        for (int i = 0; i < c.args().size(); i++) {
            HirCallArg old = c.args().get(i);
            AeGraphBuilder.Res ar = b.visit(old.value(), state);
            argIds.add(ar.operandValId());
            allKidsDrop &= ar.exprDroppable();
            obligations = AeGraphBuilder.mergeObligations(obligations, ar.unemittedNonDroppables());
            if (ar.expr() != old.value()) {
                if (newArgs == null) newArgs = new ArrayList<>(c.args());
                newArgs.set(i, old.withValue(ar.expr()));
            }
        }
        HirExpr.Call cur = c.withReceiverAndArgs(newRecv, newArgs != null ? newArgs : c.args());
        IrEffect eff = b.fx.shallowEffectOf(cur);
        if (eff.isValueNumberable()
                && AeGraphExtractor.isCseReturnable(cur.meta())
                && cur.meta().checkedType() == null
                && cur.meta().wideningRank() < 0
                && (ds.binding() == null || ds.binding().isIdentityPositional())
                && !state.graph.overBudget()) {
            String sym =
                    ds.externalTarget() != null
                            ? "static-ext#" + ds.externalTarget().canonicalKey()
                            : "static#" + ds.targetFunctionId();
            if (HirEffectAnalysis.isCommutativeCall(cur, b.module)) {
                state.graph.registerCallProps(
                        sym, new EGraph.CallProps(false, false, true, false, false, false));
            }
            int[] callArgs = AeGraphExtractor.toIntArray(argIds);
            ENode node = ENode.call(sym, cur.meta().kind(), callArgs);
            return b.finishAeGraphNode(
                    cur,
                    node,
                    eff,
                    10 + callArgs.length,
                    maxOf(callArgs),
                    state,
                    true,
                    false,
                    allKidsDrop,
                    obligations);
        }
        b.noteEffect(eff, state);
        return b.freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    AeGraphBuilder.Res visitDirectThisMethodCall(
            HirExpr.Call c, HirCallTarget.DirectThisMethod dt, AeGraphState state) {
        AeGraphBuilder.Res recv = b.visit(c.receiver(), state);
        List<Integer> argIds = new ArrayList<>(c.args().size());
        boolean allKidsDrop = recv.exprDroppable();
        List<AeGraphExtractor.SubExpr> obligations = recv.unemittedNonDroppables();
        List<HirCallArg> newArgs = null;
        for (int i = 0; i < c.args().size(); i++) {
            HirCallArg old = c.args().get(i);
            AeGraphBuilder.Res ar = b.visit(old.value(), state);
            argIds.add(ar.operandValId());
            allKidsDrop &= ar.exprDroppable();
            obligations = AeGraphBuilder.mergeObligations(obligations, ar.unemittedNonDroppables());
            if (ar.expr() != old.value()) {
                if (newArgs == null) newArgs = new ArrayList<>(c.args());
                newArgs.set(i, old.withValue(ar.expr()));
            }
        }
        HirExpr.Call cur = c.withReceiverAndArgs(recv.expr(), newArgs != null ? newArgs : c.args());
        IrEffect eff = b.fx.shallowEffectOf(cur);
        if (eff.isValueNumberable()
                && AeGraphExtractor.isCseReturnable(cur.meta())
                && dt.targetFunctionId() >= 0
                && cur.meta().checkedType() == null
                && cur.meta().wideningRank() < 0
                && (dt.binding() == null || dt.binding().isIdentityPositional())
                && !state.graph.overBudget()) {
            HirFunction fn = b.module.function(dt.targetFunctionId());
            boolean comm =
                    cur.meta().isCommutative()
                            || (fn != null && fn.effects().has(Effect.COMMUTATIVE));
            int[] args =
                    comm
                                    && argIds.size() == 2
                                    && state.graph.canSwapOperands(argIds.get(0), argIds.get(1))
                                    && argIds.get(0) > argIds.get(1)
                            ? new int[] {recv.operandValId(), argIds.get(1), argIds.get(0)}
                            : prepend(recv.operandValId(), argIds);
            ENode node = ENode.call("meth#" + dt.targetFunctionId(), cur.meta().kind(), args);
            return b.finishAeGraphNode(
                    cur,
                    node,
                    eff,
                    10 + args.length,
                    maxOf(args),
                    state,
                    true,
                    false,
                    allKidsDrop,
                    obligations);
        }
        b.noteEffect(eff, state);
        return b.freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    AeGraphBuilder.Res visitInterfaceCall(
            HirExpr.Call c, HirCallTarget.Interface ic, AeGraphState state) {
        AeGraphBuilder.Res recv = b.visit(c.receiver(), state);
        List<Integer> argIds = new ArrayList<>(c.args().size());
        boolean allKidsDrop = recv.exprDroppable();
        List<AeGraphExtractor.SubExpr> obligations = recv.unemittedNonDroppables();
        List<HirCallArg> newArgs = null;
        for (int i = 0; i < c.args().size(); i++) {
            HirCallArg old = c.args().get(i);
            AeGraphBuilder.Res ar = b.visit(old.value(), state);
            argIds.add(ar.operandValId());
            allKidsDrop &= ar.exprDroppable();
            obligations = AeGraphBuilder.mergeObligations(obligations, ar.unemittedNonDroppables());
            if (ar.expr() != old.value()) {
                if (newArgs == null) newArgs = new ArrayList<>(c.args());
                newArgs.set(i, old.withValue(ar.expr()));
            }
        }
        HirExpr.Call cur = c.withReceiverAndArgs(recv.expr(), newArgs != null ? newArgs : c.args());
        IrEffect eff = b.fx.shallowEffectOf(cur);
        boolean nonNullRecv =
                state.graph.isNonNull(recv.valId())
                        || cur.receiver() instanceof HirExpr.VarRead
                        || HirMatchers.asNarrow(cur.receiver()) != null;
        if (eff.kind() == IrEffect.Kind.PURE
                && eff.deterministic()
                && nonNullRecv
                && AeGraphExtractor.isCseReturnable(cur.meta())
                && cur.meta().checkedType() == null
                && cur.meta().wideningRank() < 0
                && (ic.binding() == null || ic.binding().isIdentityPositional())
                && allImmutableInputs(cur.receiver(), cur.argExprs())
                && !state.graph.overBudget()) {
            boolean comm = cur.meta().isCommutative();
            int[] args =
                    comm
                                    && argIds.size() == 2
                                    && state.graph.canSwapOperands(argIds.get(0), argIds.get(1))
                                    && argIds.get(0) > argIds.get(1)
                            ? new int[] {recv.operandValId(), argIds.get(1), argIds.get(0)}
                            : prepend(recv.operandValId(), argIds);
            StringBuilder sym = new StringBuilder("iface#");
            sym.append(ic.interfaceTypeId()).append('#').append(ic.memberName());
            if (ic.signature() != null) {
                for (PrimitiveKind pk : ic.signature().parameterKinds()) {
                    sym.append(':').append(pk.ordinal());
                }
            }
            ENode node = ENode.call(sym.toString(), cur.meta().kind(), args);
            return b.finishAeGraphNode(
                    cur,
                    node,
                    eff,
                    10 + args.length,
                    maxOf(args),
                    state,
                    true,
                    false,
                    allKidsDrop,
                    obligations);
        }
        b.noteEffect(eff, state);
        return b.freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    AeGraphBuilder.Res visitCoreMethodCall(HirExpr.Call cm, AeGraphState state) {
        HirExpr.Call cur =
                (HirExpr.Call)
                        HirRewriter.rewriteChildren(cm, child -> b.visit(child, state).expr());
        HirExpr folded = HirIntrinsicFolder.tryFoldCoreMethodCall(cur, b.module);
        if (folded != null) {
            b.rewrites[0]++;
            return b.visit(folded, state);
        }
        b.noteEffect(b.fx.shallowEffectOf(cur), state);
        return b.freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    private boolean allImmutableInputs(HirExpr recv, List<HirExpr> args) {
        if (!(b.fx.aliasOf(recv) instanceof IrEffect.AliasClass.Frozen)) {
            return false;
        }
        for (HirExpr arg : args) {
            if (!(b.fx.aliasOf(arg) instanceof IrEffect.AliasClass.Frozen)) {
                return false;
            }
        }
        return true;
    }

    private static int[] prepend(int first, List<Integer> rest) {
        int[] out = new int[rest.size() + 1];
        out[0] = first;
        for (int i = 0; i < rest.size(); i++) {
            out[i + 1] = rest.get(i);
        }
        return out;
    }

    private static int maxOf(int[] arr) {
        int m = -1;
        for (int v : arr) {
            if (v > m) m = v;
        }
        return m;
    }
}
