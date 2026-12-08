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
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.IrEffect;
import org.babblelang.opt.HirPurity;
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

    AeGraphBuilder.Res visitThisFieldAssign(HirExpr.ThisFieldAssign a, AeGraphState state) {
        AeGraphBuilder.Res recv = b.visit(a.receiver(), state);
        AeGraphBuilder.Res val = b.visit(a.value(), state);
        HirExpr.ThisFieldAssign cur =
                (recv.expr() != a.receiver() || val.expr() != a.value())
                        ? a.withReceiverAndValue(recv.expr(), val.expr())
                        : a;
        IrEffect eff = b.fx.shallowEffectOf(cur);
        state.applyMemoryBarrier(eff);
        b.currentStmtHasPriorEffect = true;
        boolean hasKnownField =
                (a.classId() >= 0 && a.memberIndex() >= 0)
                        || (a.externalClassJvmName() != null && a.memberName() != null);
        boolean canForwardStore =
                a.operator() == null
                        && AeGraphBuilder.isNoOpWidening(
                                val.expr().meta().kind(), a.meta().wideningRank());
        if (canForwardStore && hasKnownField) {
            IrEffect.AliasClass alias = b.fx.aliasOf(cur.receiver());
            int ep = state.effectiveMemEpochFor(alias);
            String sym =
                    AeGraphState.babbleFieldSymbol(
                            a.classId(), a.externalClassJvmName(), a.memberIndex(), a.memberName());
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

    AeGraphBuilder.Res visitJavaFieldAssign(HirExpr.JavaFieldAssign a, AeGraphState state) {
        AeGraphBuilder.Res recv =
                a.receiver() != null && (!a.target().isStatic() || !a.pureStaticReceiver())
                        ? b.visit(a.receiver(), state)
                        : AeGraphBuilder.Res.pure(a.receiver(), -1);
        AeGraphBuilder.Res val = b.visit(a.value(), state);
        HirExpr.JavaFieldAssign cur =
                (recv.expr() != a.receiver() || val.expr() != a.value())
                        ? new HirExpr.JavaFieldAssign(
                                recv.expr(),
                                a.receiverText(),
                                a.pureStaticReceiver(),
                                a.target(),
                                a.operator(),
                                val.expr(),
                                a.targetText(),
                                a.valueText(),
                                a.meta())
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
                    a.target().isStatic()
                            ? IrEffect.AliasClass.SHARED
                            : b.fx.aliasOf(cur.receiver());
            int ep = state.effectiveMemEpochFor(alias);
            String sym = state.javaFieldSymbol(a.target().field());
            PrimitiveKind storedKind = val.expr().meta().kind();
            ENode key =
                    a.target().isStatic()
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

    AeGraphBuilder.Res visitThisFieldGet(HirExpr.ThisFieldGet g, AeGraphState state) {
        AeGraphBuilder.Res recv = b.visit(g.receiver(), state);
        HirExpr.ThisFieldGet cur =
                recv.expr() != g.receiver()
                        ? new HirExpr.ThisFieldGet(
                                recv.expr(),
                                g.receiverText(),
                                g.classId(),
                                g.externalClassJvmName(),
                                g.memberIndex(),
                                g.memberName(),
                                g.fieldKind(),
                                g.immutableField(),
                                g.definitelyDefined(),
                                g.meta(),
                                g.fieldNominalDescriptor())
                        : g;
        IrEffect eff = b.fx.shallowEffectOf(cur);
        boolean hasKnownField =
                (cur.classId() >= 0 && cur.memberIndex() >= 0)
                        || (cur.externalClassJvmName() != null && cur.memberName() != null);
        boolean eligible =
                hasKnownField
                        && cur.meta().checkedType() == null
                        && cur.meta().wideningRank() < 0
                        && (eff.isPureFloatable()
                                || (eff.kind() == IrEffect.Kind.READ
                                        && eff.deterministic()
                                        && eff.terminates()));
        if (!eligible || state.graph.overBudget()) {
            b.noteEffect(eff, state);
            return b.freshOpaqueRes(cur, cur.meta().kind(), false, state);
        }
        int epoch = state.effectiveMemEpochFor(eff.alias());
        String sym =
                AeGraphState.babbleFieldSymbol(
                        cur.classId(),
                        cur.externalClassJvmName(),
                        cur.memberIndex(),
                        cur.memberName());
        int recvId = recv.operandValId();
        ENode node = ENode.read(ENode.Op.FIELD_GET, sym, epoch, cur.meta().kind(), recvId);
        return b.finishAeGraphNode(cur, node, eff, 5, recvId, state, true, true);
    }

    AeGraphBuilder.Res visitJavaFieldGet(HirExpr.JavaFieldGet g, AeGraphState state) {
        AeGraphBuilder.Res recv =
                g.receiver() != null && (!g.target().isStatic() || !g.pureStaticReceiver())
                        ? b.visit(g.receiver(), state)
                        : AeGraphBuilder.Res.pure(g.receiver(), -1);
        HirExpr.JavaFieldGet cur =
                recv.expr() != g.receiver()
                        ? new HirExpr.JavaFieldGet(
                                recv.expr(),
                                g.receiverText(),
                                g.pureStaticReceiver(),
                                g.target(),
                                g.meta())
                        : g;
        IrEffect eff = b.fx.shallowEffectOf(cur);
        boolean eligible =
                cur.meta().checkedType() == null
                        && cur.meta().wideningRank() < 0
                        && (eff.isPureFloatable()
                                || (eff.kind() == IrEffect.Kind.READ
                                        && eff.deterministic()
                                        && eff.terminates()));
        if (!eligible || state.graph.overBudget()) {
            b.noteEffect(eff, state);
            return b.freshOpaqueRes(cur, cur.meta().kind(), false, state);
        }
        int epoch = state.effectiveMemEpochFor(eff.alias());
        String sym = state.javaFieldSymbol(cur.target().field());
        int recvId = recv.operandValId();
        ENode node =
                cur.target().isStatic()
                        ? ENode.read(ENode.Op.JAVA_FIELD_GET, sym, epoch, cur.meta().kind())
                        : ENode.read(
                                ENode.Op.JAVA_FIELD_GET, sym, epoch, cur.meta().kind(), recvId);
        return b.finishAeGraphNode(cur, node, eff, 5, recvId, state, true, false);
    }

    AeGraphBuilder.Res visitArrayOp(HirExpr.ArrayOp op, AeGraphState state) {
        AeGraphBuilder.Res recv = b.visit(op.receiver(), state);
        List<HirExpr> newArgs = null;
        List<Integer> argValIds = new ArrayList<>(op.args().size());
        for (int i = 0; i < op.args().size(); i++) {
            HirExpr old = op.args().get(i);
            AeGraphBuilder.Res r = b.visit(old, state);
            argValIds.add(r.operandValId());
            if (r.expr() != old) {
                if (newArgs == null) newArgs = new ArrayList<>(op.args());
                newArgs.set(i, r.expr());
            }
        }
        HirExpr.ArrayOp cur =
                (recv.expr() != op.receiver() || newArgs != null)
                        ? new HirExpr.ArrayOp(
                                op.kind(),
                                recv.expr(),
                                op.receiverText(),
                                op.elemKind(),
                                op.elementType(),
                                op.arrayClass(),
                                op.componentClass(),
                                newArgs != null ? newArgs : op.args(),
                                op.inBounds(),
                                op.meta())
                        : op;
        IrEffect eff = b.fx.shallowEffectOf(cur);
        if (cur.kind() == LoweringTargets.ArrayOpKind.SIZE
                && cur.meta().checkedType() == null
                && cur.meta().wideningRank() < 0
                && !state.graph.overBudget()) {
            ENode node =
                    ENode.read(ENode.Op.ARRAY_LEN, null, 0, PrimitiveKind.INT, recv.operandValId());
            return b.finishAeGraphNode(cur, node, eff, 5, recv.operandValId(), state, true, false);
        }
        if (cur.kind() == LoweringTargets.ArrayOpKind.GET
                && cur.inBounds()
                && !argValIds.isEmpty()
                && cur.meta().checkedType() == null
                && cur.meta().wideningRank() < 0
                && eff.isReadFloatable()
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
                    false);
        }
        b.noteEffect(eff, state);
        return b.freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    AeGraphBuilder.Res visitModuleExportGet(HirExpr.ModuleExportGet g, AeGraphState state) {
        AeGraphBuilder.Res recv = b.visit(g.receiver(), state);
        HirExpr.ModuleExportGet cur =
                recv.expr() != g.receiver()
                        ? new HirExpr.ModuleExportGet(recv.expr(), g.target(), g.meta())
                        : g;
        IrEffect eff = b.fx.shallowEffectOf(cur);
        if (cur.meta().checkedType() == null
                && cur.meta().wideningRank() < 0
                && !state.graph.overBudget()) {
            String sym = cur.target().index() + "#" + cur.target().name();
            ENode node =
                    ENode.read(
                            ENode.Op.MODULE_EXPORT_GET,
                            sym,
                            0,
                            cur.meta().kind(),
                            recv.operandValId());
            return b.finishAeGraphNode(cur, node, eff, 5, recv.operandValId(), state, true, false);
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
        if (eff.isReadFloatable()) {
            int ep = state.effectiveMemEpochFor(eff.alias());
            ENode node = ENode.read(ENode.Op.NAME_READ, nr.name(), ep, nr.meta().kind());
            return b.finishAeGraphNode(nr, node, eff, 5, -1, state, true, false);
        }
        b.noteEffect(eff, state);
        return b.freshOpaqueRes(nr, nr.meta().kind(), false, state);
    }

    // ---------------------------------------------------------------- calls

    AeGraphBuilder.Res visitJavaMethodCall(HirExpr.JavaMethodCall jm, AeGraphState state) {
        AeGraphBuilder.Res recv =
                jm.receiver() != null && (!jm.target().isStatic() || !jm.pureStaticReceiver())
                        ? b.visit(jm.receiver(), state)
                        : AeGraphBuilder.Res.pure(jm.receiver(), -1);
        List<Integer> argIds = new ArrayList<>(jm.args().size());
        int argCostSum = (!jm.target().isStatic() && jm.receiver() != null) ? recv.exprCost() : 0;
        List<HirExpr> newArgs = null;
        for (int i = 0; i < jm.args().size(); i++) {
            HirExpr old = jm.args().get(i);
            AeGraphBuilder.Res ar = b.visit(old, state);
            argIds.add(ar.operandValId());
            argCostSum += ar.exprCost();
            if (ar.expr() != old) {
                if (newArgs == null) newArgs = new ArrayList<>(jm.args());
                newArgs.set(i, ar.expr());
            }
        }
        HirExpr.JavaMethodCall cur =
                (recv.expr() != jm.receiver() || newArgs != null)
                        ? new HirExpr.JavaMethodCall(
                                recv.expr(),
                                jm.receiverText(),
                                jm.selectorLine(),
                                jm.pureStaticReceiver(),
                                jm.target(),
                                newArgs != null ? newArgs : jm.args(),
                                jm.meta())
                        : jm;
        HirExpr folded = HirConstFolder.tryFoldJavaCall(cur, b.module);
        if (folded != null) {
            b.rewrites[0]++;
            return b.visit(folded, state);
        }
        IrEffect eff = b.fx.shallowEffectOf(cur);
        Method m = cur.target().method();
        String sym = HirENodeSupport.javaMethodSymbol(cur.target().isStatic(), m);
        boolean algUnary = HirENodeSupport.isAlgebraicUnaryJavaEligible(cur, b.module);
        if (algUnary) {
            state.callTemplates.putIfAbsent(sym, cur);
            state.graph.registerCallProps(
                    sym,
                    new EGraph.CallProps(
                            HirPurity.isIdempotentCall(cur, b.module),
                            false,
                            cur.meta().isCommutative(),
                            false,
                            HirPurity.isMonotoneCall(cur, b.module),
                            HirPurity.isInjectiveCall(cur, b.module)));
        } else if (cur.meta().isCommutative() && argIds.size() == 2 && cur.target().isStatic()) {
            state.graph.registerCallProps(
                    sym, new EGraph.CallProps(false, false, true, false, false, false));
        }
        boolean canValueNumber =
                (eff.isPureFloatable() && AeGraphExtractor.isCseReturnable(cur.meta())) || algUnary;
        if (canValueNumber
                && cur.meta().wideningRank() < 0
                && (cur.meta().checkedType() == null || algUnary)
                && !state.graph.overBudget()) {
            int[] callArgs =
                    cur.target().isStatic()
                            ? AeGraphExtractor.toIntArray(argIds)
                            : prepend(recv.operandValId(), argIds);
            ENode node = ENode.call(sym, cur.meta().kind(), callArgs);
            boolean allowCse =
                    eff.isPureFloatable()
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
                    algUnary);
        }
        b.noteEffect(eff, state);
        return b.freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    AeGraphBuilder.Res visitDirectBabbleCall(HirExpr.DirectBabbleCall dc, AeGraphState state) {
        HirExpr newCallee = b.visit(dc.callee(), state).expr();
        List<Integer> argIds = new ArrayList<>(dc.args().size());
        int argCostSum = 0;
        List<HirExpr> newArgs = null;
        for (int i = 0; i < dc.args().size(); i++) {
            HirExpr old = dc.args().get(i);
            AeGraphBuilder.Res ar = b.visit(old, state);
            argIds.add(ar.operandValId());
            argCostSum += ar.exprCost();
            if (ar.expr() != old) {
                if (newArgs == null) newArgs = new ArrayList<>(dc.args());
                newArgs.set(i, ar.expr());
            }
        }
        HirExpr.DirectBabbleCall cur =
                (newCallee != dc.callee() || newArgs != null)
                        ? new HirExpr.DirectBabbleCall(
                                newCallee,
                                dc.targetFunctionId(),
                                dc.externalTarget(),
                                newArgs != null ? newArgs : dc.args(),
                                dc.binding(),
                                dc.meta())
                        : dc;
        IrEffect eff = b.fx.shallowEffectOf(cur);
        String sym = HirENodeSupport.babbleCallSymbol(cur);
        boolean algUnary = HirENodeSupport.isAlgebraicUnaryBabbleEligible(cur, b.module);
        boolean comm = AeGraphExtractor.isCommutativeBabbleCall(cur, b.module);
        if (algUnary || comm) {
            if (algUnary) {
                state.callTemplates.putIfAbsent(sym, cur);
            }
            state.graph.registerCallProps(
                    sym,
                    new EGraph.CallProps(
                            algUnary && HirPurity.isIdempotentCall(cur, b.module),
                            false,
                            comm,
                            false,
                            algUnary && HirPurity.isMonotoneCall(cur, b.module),
                            algUnary && HirPurity.isInjectiveCall(cur, b.module)));
        }
        boolean canValueNumber =
                (eff.isPureFloatable() && AeGraphExtractor.isCseReturnable(cur.meta())) || algUnary;
        if (canValueNumber
                && cur.meta().checkedType() == null
                && cur.meta().wideningRank() < 0
                && (cur.binding() == null || cur.binding().isIdentityPositional())
                && !state.graph.overBudget()) {
            int[] callArgs = AeGraphExtractor.toIntArray(argIds);
            ENode node = ENode.call(sym, cur.meta().kind(), callArgs);
            boolean allowCse =
                    eff.isPureFloatable() && AeGraphExtractor.isCseReturnable(cur.meta());
            return b.finishAeGraphNode(
                    cur,
                    node,
                    eff,
                    HirENodeSupport.opCost(ENode.Op.CALL) + argCostSum,
                    maxOf(callArgs),
                    state,
                    allowCse,
                    algUnary);
        }
        b.noteEffect(eff, state);
        return b.freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    AeGraphBuilder.Res visitDirectStaticMethodCall(
            HirExpr.DirectStaticMethodCall sc, AeGraphState state) {
        HirExpr newRecv = b.visit(sc.receiver(), state).expr();
        List<Integer> argIds = new ArrayList<>(sc.args().size());
        List<HirExpr> newArgs = null;
        for (int i = 0; i < sc.args().size(); i++) {
            HirExpr old = sc.args().get(i);
            AeGraphBuilder.Res ar = b.visit(old, state);
            argIds.add(ar.operandValId());
            if (ar.expr() != old) {
                if (newArgs == null) newArgs = new ArrayList<>(sc.args());
                newArgs.set(i, ar.expr());
            }
        }
        HirExpr.DirectStaticMethodCall cur =
                (newRecv != sc.receiver() || newArgs != null)
                        ? new HirExpr.DirectStaticMethodCall(
                                newRecv,
                                sc.memberName(),
                                sc.overloadAltIndex(),
                                sc.targetFunctionId(),
                                sc.externalTarget(),
                                newArgs != null ? newArgs : sc.args(),
                                sc.binding(),
                                sc.meta())
                        : sc;
        IrEffect eff = b.fx.shallowEffectOf(cur);
        if (eff.isPureFloatable()
                && AeGraphExtractor.isCseReturnable(cur.meta())
                && cur.meta().checkedType() == null
                && cur.meta().wideningRank() < 0
                && (cur.binding() == null || cur.binding().isIdentityPositional())
                && !state.graph.overBudget()) {
            String sym =
                    cur.externalTarget() != null
                            ? "static-ext#" + cur.externalTarget().canonicalKey()
                            : "static#" + cur.targetFunctionId();
            if (HirPurity.isCommutativeCall(cur, b.module)) {
                state.graph.registerCallProps(
                        sym, new EGraph.CallProps(false, false, true, false, false, false));
            }
            int[] callArgs = AeGraphExtractor.toIntArray(argIds);
            ENode node = ENode.call(sym, cur.meta().kind(), callArgs);
            return b.finishAeGraphNode(
                    cur, node, eff, 10 + callArgs.length, maxOf(callArgs), state, true, false);
        }
        b.noteEffect(eff, state);
        return b.freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    AeGraphBuilder.Res visitDirectThisMethodCall(
            HirExpr.DirectThisMethodCall mc, AeGraphState state) {
        AeGraphBuilder.Res recv = b.visit(mc.receiver(), state);
        List<Integer> argIds = new ArrayList<>(mc.args().size());
        List<HirCallArg> newArgs = null;
        for (int i = 0; i < mc.args().size(); i++) {
            HirCallArg old = mc.args().get(i);
            AeGraphBuilder.Res ar = b.visit(old.value(), state);
            argIds.add(ar.operandValId());
            if (ar.expr() != old.value()) {
                if (newArgs == null) newArgs = new ArrayList<>(mc.args());
                newArgs.set(i, old.withValue(ar.expr()));
            }
        }
        HirExpr.DirectThisMethodCall cur =
                (recv.expr() != mc.receiver() || newArgs != null)
                        ? new HirExpr.DirectThisMethodCall(
                                recv.expr(),
                                mc.receiverText(),
                                mc.classId(),
                                mc.externalClassJvmName(),
                                mc.classTypeId(),
                                mc.memberName(),
                                mc.overloadAltIndex(),
                                mc.targetFunctionId(),
                                mc.externalSignature(),
                                newArgs != null ? newArgs : mc.args(),
                                mc.binding(),
                                mc.callSite(),
                                mc.meta())
                        : mc;
        IrEffect eff = b.fx.shallowEffectOf(cur);
        if (eff.isPureFloatable()
                && AeGraphExtractor.isCseReturnable(cur.meta())
                && cur.targetFunctionId() >= 0
                && cur.meta().checkedType() == null
                && cur.meta().wideningRank() < 0
                && (cur.binding() == null || cur.binding().isIdentityPositional())
                && !state.graph.overBudget()) {
            HirFunction fn = b.module.function(cur.targetFunctionId());
            boolean comm =
                    cur.meta().isCommutative()
                            || (fn != null && fn.effects().has(Effect.COMMUTATIVE));
            int[] args =
                    comm
                                    && argIds.size() == 2
                                    && state.graph.isDroppable(argIds.get(0))
                                    && state.graph.isDroppable(argIds.get(1))
                                    && argIds.get(0) > argIds.get(1)
                            ? new int[] {recv.operandValId(), argIds.get(1), argIds.get(0)}
                            : prepend(recv.operandValId(), argIds);
            ENode node = ENode.call("meth#" + cur.targetFunctionId(), cur.meta().kind(), args);
            return b.finishAeGraphNode(
                    cur, node, eff, 10 + args.length, maxOf(args), state, true, false);
        }
        b.noteEffect(eff, state);
        return b.freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    AeGraphBuilder.Res visitInterfaceCall(HirExpr.InterfaceCall ic, AeGraphState state) {
        AeGraphBuilder.Res recv = b.visit(ic.receiver(), state);
        List<Integer> argIds = new ArrayList<>(ic.args().size());
        List<HirExpr> newArgs = null;
        for (int i = 0; i < ic.args().size(); i++) {
            HirExpr old = ic.args().get(i);
            AeGraphBuilder.Res ar = b.visit(old, state);
            argIds.add(ar.operandValId());
            if (ar.expr() != old) {
                if (newArgs == null) newArgs = new ArrayList<>(ic.args());
                newArgs.set(i, ar.expr());
            }
        }
        HirExpr.InterfaceCall cur =
                (recv.expr() != ic.receiver() || newArgs != null)
                        ? new HirExpr.InterfaceCall(
                                recv.expr(),
                                ic.receiverText(),
                                ic.selectorLine(),
                                ic.interfaceTypeId(),
                                ic.memberName(),
                                ic.signature(),
                                newArgs != null ? newArgs : ic.args(),
                                ic.binding(),
                                ic.meta())
                        : ic;
        IrEffect eff = b.fx.shallowEffectOf(cur);
        boolean nonNullRecv =
                state.graph.isNonNull(recv.valId())
                        || cur.receiver() instanceof HirExpr.VarRead
                        || cur.receiver() instanceof HirExpr.Narrow;
        if (eff.kind() == IrEffect.Kind.PURE
                && eff.deterministic()
                && nonNullRecv
                && AeGraphExtractor.isCseReturnable(cur.meta())
                && cur.meta().checkedType() == null
                && cur.meta().wideningRank() < 0
                && (cur.binding() == null || cur.binding().isIdentityPositional())
                && allImmutableInputs(cur.receiver(), cur.args())
                && !state.graph.overBudget()) {
            boolean comm = cur.meta().isCommutative();
            int[] args =
                    comm
                                    && argIds.size() == 2
                                    && state.graph.isDroppable(argIds.get(0))
                                    && state.graph.isDroppable(argIds.get(1))
                                    && argIds.get(0) > argIds.get(1)
                            ? new int[] {recv.operandValId(), argIds.get(1), argIds.get(0)}
                            : prepend(recv.operandValId(), argIds);
            StringBuilder sym = new StringBuilder("iface#");
            sym.append(cur.interfaceTypeId()).append('#').append(cur.memberName());
            if (cur.signature() != null) {
                for (PrimitiveKind pk : cur.signature().parameterKinds()) {
                    sym.append(':').append(pk.ordinal());
                }
            }
            ENode node = ENode.call(sym.toString(), cur.meta().kind(), args);
            return b.finishAeGraphNode(
                    cur, node, eff, 10 + args.length, maxOf(args), state, true, false);
        }
        b.noteEffect(eff, state);
        return b.freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    AeGraphBuilder.Res visitCoreMethodCall(HirExpr.CoreMethodCall cm, AeGraphState state) {
        HirExpr.CoreMethodCall cur =
                (HirExpr.CoreMethodCall)
                        HirRewriter.rewriteChildren(cm, child -> b.visit(child, state).expr());
        HirExpr folded = HirConstFolder.tryFoldCoreMethodCall(cur, b.module);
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
