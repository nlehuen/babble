package org.babblelang.opt.hir;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.effects.Effect;
import org.babblelang.ir.egraph.ConversionRules;
import org.babblelang.ir.egraph.EGraph;
import org.babblelang.ir.egraph.ENode;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirPattern;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.ir.hir.IrEffect;
import org.babblelang.opt.HirEffectAnalysis;
import org.babblelang.opt.HirPurity;
import org.babblelang.opt.HirRewriter;

/**
 * Dominator-preorder {@link org.babblelang.ir.egraph.AeGraph} builder over structured {@link
 * HirExpr} trees ({@code BIP057-I3}).
 *
 * <p>Unifies algebraic simplification, {@code BIP051-I0} bitwise rules, GVN/CSE, alias-partitioned
 * GVN store-to-load forwarding, conversion/boxing/narrowing elimination, and lazy {@code $cseN}
 * materialization inside one acyclic e-graph pass.
 */
final class AeGraphBuilder {
    private final HirModule module;
    private final HirEffectAnalysis fx;
    private final int ownerMethodId;
    private final int[] nextVarId;
    private final int[] rewrites;

    private AeGraphExtractor.StmtScope currentScope;
    private int currentStmtIndex = -1;
    private boolean canHoistInCurrentStmt = false;
    private boolean currentStmtHasPriorEffect = false;
    private boolean mutatedVarInStmt = false;
    private final Map<Integer, AeGraphExtractor.SubExpr> stmtSubExprs = new HashMap<>();

    AeGraphBuilder(
            HirModule module,
            HirEffectAnalysis fx,
            int ownerMethodId,
            int[] nextVarId,
            int[] rewrites) {
        this.module = module;
        this.fx = fx;
        this.ownerMethodId = ownerMethodId;
        this.nextVarId = nextVarId;
        this.rewrites = rewrites;
    }

    /**
     * Result of visiting one HIR node:
     *
     * <ul>
     *   <li>{@code expr}: rewritten HIR expression for this site.
     *   <li>{@code valId}: canonical e-class of the produced value (used for bindings/forwarding).
     *   <li>{@code operandValId}: e-class exposed to an enclosing expression (a fresh non-droppable
     *       pinned opaque when {@code expr} performs a statement-level side effect like {@code
     *       VarAssign} so enclosing rules cannot drop it).
     *   <li>{@code exprDroppable}: {@code true} iff replacing {@code expr} itself cannot drop any
     *       side effect, throw, or non-termination.
     * </ul>
     */
    record Res(
            HirExpr expr,
            int valId,
            int operandValId,
            boolean exprDroppable,
            int exprCost,
            int maxLeafId) {
        static Res pure(HirExpr expr, int valId, int exprCost, int maxLeafId) {
            return new Res(expr, valId, valId, true, exprCost, maxLeafId);
        }

        static Res pure(HirExpr expr, int valId) {
            boolean isConst = expr instanceof HirExpr.Const || expr instanceof HirExpr.EnumConstRef;
            return new Res(expr, valId, valId, true, isConst ? 0 : 1, isConst ? -1 : valId);
        }

        static Res impureSameVal(HirExpr expr, int valId, int exprCost, int maxLeafId) {
            return new Res(expr, valId, valId, false, exprCost, maxLeafId);
        }

        static Res impureSameVal(HirExpr expr, int valId) {
            return new Res(expr, valId, valId, false, 1, valId);
        }
    }

    private List<HirExpr> rewriteStmtList(
            List<HirExpr> stmts,
            AeGraphState state,
            boolean wrapInBlockIfHoisted,
            List<HirVar> outExtraVars,
            int[] outLastValId) {
        AeGraphExtractor.StmtScope prevScope = currentScope;
        int prevIdx = currentStmtIndex;
        boolean prevHoist = canHoistInCurrentStmt;
        boolean prevEffect = currentStmtHasPriorEffect;
        boolean prevMutated = mutatedVarInStmt;
        boolean anyMutated = false;
        boolean anyEffect = false;

        AeGraphExtractor.StmtScope scope =
                new AeGraphExtractor.StmtScope(ownerMethodId, stmts.size());
        currentScope = scope;
        List<HirExpr> copy = null;
        int lastValId = -1;
        for (int i = 0; i < stmts.size(); i++) {
            currentStmtIndex = i;
            canHoistInCurrentStmt = true;
            currentStmtHasPriorEffect = false;
            mutatedVarInStmt = false;
            stmtSubExprs.clear();
            HirExpr old = stmts.get(i);
            Res r = visit(old, state);
            anyMutated |= mutatedVarInStmt;
            anyEffect |= currentStmtHasPriorEffect;
            lastValId = r.valId();
            if (r.expr() != old) {
                if (copy == null) copy = new ArrayList<>(stmts);
                copy.set(i, r.expr());
            }
        }
        stmtSubExprs.clear();
        if (outLastValId != null) {
            outLastValId[0] = lastValId;
        }
        currentScope = prevScope;
        currentStmtIndex = prevIdx;
        canHoistInCurrentStmt = prevHoist && !anyMutated;
        currentStmtHasPriorEffect = prevEffect || anyEffect;
        mutatedVarInStmt = prevMutated || anyMutated;

        List<HirExpr> base = copy != null ? copy : stmts;
        List<HirExpr> finalized =
                AeGraphExtractor.finalizeScope(base, scope, wrapInBlockIfHoisted, outExtraVars);
        state.removeCseCandidatesForScope(scope);
        return finalized;
    }

    List<HirExpr> rewriteBody(List<HirExpr> stmts, AeGraphState state, boolean wrapInBlock) {
        return rewriteStmtList(stmts, state, wrapInBlock, new ArrayList<>(), null);
    }

    Res visit(HirExpr expr, AeGraphState state) {
        if (expr == null) {
            return freshOpaqueRes(null, PrimitiveKind.NONE, false, state);
        }
        Res res =
                switch (expr) {
                    case HirExpr.Const c -> visitConst(c, state);
                    case HirExpr.EnumConstRef e -> visitEnumConstRef(e, state);
                    case HirExpr.EnumOp eo -> visitEnumOp(eo, state);
                    case HirExpr.VarRead v -> visitVarRead(v, state);
                    case HirExpr.ThisRef t -> visitThisRef(t, state);
                    case HirExpr.Def d -> visitDef(d, state);
                    case HirExpr.VarAssign a -> visitVarAssign(a, state);
                    case HirExpr.ThisFieldInit a -> visitGeneric(a, state);
                    case HirExpr.ThisFieldAssign a -> visitThisFieldAssign(a, state);
                    case HirExpr.JavaFieldAssign a -> visitJavaFieldAssign(a, state);
                    case HirExpr.ThisFieldGet g -> visitThisFieldGet(g, state);
                    case HirExpr.JavaFieldGet g -> visitJavaFieldGet(g, state);
                    case HirExpr.ArrayOp op -> visitArrayOp(op, state);
                    case HirExpr.ModuleExportGet g -> visitModuleExportGet(g, state);
                    case HirExpr.NameRead nr -> visitNameRead(nr, state);
                    case HirExpr.Block b -> visitBlock(b, state);
                    case HirExpr.If i -> visitIf(i, state);
                    case HirExpr.Match m -> visitMatch(m, state);
                    case HirExpr.While w -> visitWhile(w, state);
                    case HirExpr.For f -> visitFor(f, state);
                    case HirExpr.Try t -> visitTry(t, state);
                    case HirExpr.Logic l -> visitLogic(l, state);
                    case HirExpr.SafeCall sc -> visitSafeCall(sc, state);
                    case HirExpr.Convert cv -> visitConvert(cv, state);
                    case HirExpr.Widen w -> visitWiden(w, state);
                    case HirExpr.As a -> visitAs(a, state);
                    case HirExpr.Narrow n -> visitNarrow(n, state);
                    case HirExpr.NonNull nn -> visitNonNull(nn, state);
                    case HirExpr.Unary u -> visitUnary(u, state);
                    case HirExpr.Binary b -> visitBinary(b, state);
                    case HirExpr.JavaMethodCall jm -> visitJavaMethodCall(jm, state);
                    case HirExpr.CoreMethodCall cm -> visitCoreMethodCall(cm, state);
                    case HirExpr.DirectBabbleCall dc -> visitDirectBabbleCall(dc, state);
                    case HirExpr.DirectStaticMethodCall sc ->
                            visitDirectStaticMethodCall(sc, state);
                    case HirExpr.DirectThisMethodCall mc -> visitDirectThisMethodCall(mc, state);
                    case HirExpr.InterfaceCall ic -> visitInterfaceCall(ic, state);
                    case HirExpr.Literally l -> visitLiterally(l, state);
                    default -> visitGeneric(expr, state);
                };
        if (res.expr() != null) {
            if (res.expr().meta().bounds() != null) {
                state.graph.recordBounds(res.valId(), res.expr().meta().bounds());
            }
            if (res.expr().meta().stringType()) {
                state.stringClasses.add(state.graph.find(res.valId()));
            }
        }
        return res;
    }

    // ---------------------------------------------------------------- leaves & locals

    private Res visitConst(HirExpr.Const c, AeGraphState state) {
        HirExpr.Const cur = c;
        if (c.meta().wideningRank() >= 0) {
            HirExpr.Const widened =
                    HirConstFolder.applyWidening(c.value(), c.meta().kind(), c.meta());
            if (widened != null) {
                rewrites[0]++;
                cur = widened;
            }
        }
        if (cur.meta().wideningRank() >= 0 || cur.meta().checkedType() != null) {
            return freshOpaqueRes(cur, cur.meta().kind(), false, state);
        }
        int id = state.graph.addConst(cur.value(), cur.meta().kind());
        return Res.pure(cur, id);
    }

    private Res visitEnumConstRef(HirExpr.EnumConstRef e, AeGraphState state) {
        HirExpr.EnumConstRef cur = e;
        if (e.receiver() != null) {
            Res recv = visit(e.receiver(), state);
            if (recv.expr() != e.receiver()) {
                cur =
                        new HirExpr.EnumConstRef(
                                recv.expr(),
                                e.classId(),
                                e.typeId(),
                                e.enumName(),
                                e.constantName(),
                                e.ordinal(),
                                e.meta());
            }
        }
        if (HirEnumOpt.isPureEnumRef(cur, module)) {
            int id =
                    state.graph.addAndElaborate(
                            ENode.read(
                                    ENode.Op.ENUM_CONST,
                                    cur.typeId(),
                                    cur.ordinal(),
                                    PrimitiveKind.NONE),
                            true);
            if (cur.meta().wideningRank() < 0 && cur.meta().checkedType() == null) {
                state.enumConstExprs.putIfAbsent(id, cur);
            }
            return Res.pure(cur, id, 0, -1);
        }
        int id =
                state.graph.addOpaque(
                        null, PrimitiveKind.NONE, false, true, true, cur.meta().bounds());
        stmtSubExprs.put(id, new AeGraphExtractor.SubExpr(cur, 1, false));
        return Res.impureSameVal(cur, id);
    }

    private Res visitEnumOp(HirExpr.EnumOp eo, AeGraphState state) {
        Res recv = visit(eo.receiver(), state);
        Res arg = eo.arg() != null ? visit(eo.arg(), state) : null;
        HirExpr.EnumOp cur =
                (recv.expr() != eo.receiver() || (arg != null && arg.expr() != eo.arg()))
                        ? new HirExpr.EnumOp(
                                eo.op(),
                                recv.expr(),
                                arg != null ? arg.expr() : null,
                                eo.typeId(),
                                eo.enumName(),
                                eo.valueKind(),
                                eo.valueJvmDesc(),
                                eo.nothrowOp(),
                                eo.meta())
                        : eo;
        HirExpr folded = HirEnumOpt.tryFoldEnumOp(cur, module);
        if (folded != null) {
            rewrites[0]++;
            return visit(folded, state);
        }
        if (!cur.nothrowOp()) {
            currentStmtHasPriorEffect = true;
        }
        return freshOpaqueRes(
                cur,
                cur.meta().kind(),
                cur.nothrowOp() && fx.effectOf(cur).isRemovableIfUnused(),
                state);
    }

    private Res visitVarRead(HirExpr.VarRead v, AeGraphState state) {
        if (v.var().isCaptured() || v.var().cell()) {
            noteEffect(fx.shallowEffectOf(v), state);
            return freshOpaqueRes(v, v.meta().kind(), false, state);
        }
        int id = state.lookupVarValId(v.var(), v.meta());
        boolean defDefined = !v.var().mayBeUndefined() || v.var().definitelyDefined();
        if (v.meta().checkedType() == null && v.meta().wideningRank() < 0 && defDefined) {
            AeGraphExtractor.Extracted better =
                    AeGraphExtractor.tryExtractBetter(
                            id,
                            v.meta(),
                            v,
                            1,
                            id,
                            state,
                            stmtSubExprs,
                            nextVarId,
                            rewrites,
                            false,
                            false);
            if (better != null) {
                return Res.pure(better.expr(), id, better.cost(), better.maxLeafId());
            }
            return Res.pure(v, id);
        }
        return pinNonDroppable(v, id, state);
    }

    private Res visitThisRef(HirExpr.ThisRef t, AeGraphState state) {
        int id =
                state.graph.addAndElaborate(
                        ENode.read(
                                ENode.Op.THIS_REF,
                                (t.var() != null ? t.var().id() : -1) + "#" + t.enclosingClassId(),
                                0,
                                PrimitiveKind.NONE),
                        true);
        state.registerThisRef(id, t);
        return Res.pure(t, id);
    }

    private Res visitDef(HirExpr.Def d, AeGraphState state) {
        boolean prevHoist = canHoistInCurrentStmt;
        Res rhs =
                d.value() != null
                        ? visit(d.value(), state)
                        : freshOpaqueRes(null, PrimitiveKind.NONE, false, state);
        canHoistInCurrentStmt = prevHoist && canHoistInCurrentStmt;
        HirExpr.Def cur =
                rhs.expr() != d.value()
                        ? new HirExpr.Def(d.name(), d.target(), d.var(), rhs.expr(), d.meta())
                        : d;
        if (d.var() != null && !d.var().isCaptured() && !d.var().cell()) {
            boolean noOpWiden = isNoOpWidening(d.var().primitiveKind(), d.meta().wideningRank());
            boolean kindMatches =
                    rhs.expr() != null
                            && noOpWiden
                            && rhs.expr().meta().kind() == d.var().primitiveKind()
                            && rhs.expr().meta().wideningRank() < 0;
            if (kindMatches) {
                state.bindVarToVal(d.var(), rhs.valId());
                state.graph.markDroppableInScope(rhs.valId());
            } else {
                state.bumpVar(d.var().id());
            }
        } else {
            noteEffect(fx.shallowEffectOf(cur), state);
        }
        return pinStatementResult(cur, rhs.valId(), state);
    }

    private Res visitVarAssign(HirExpr.VarAssign a, AeGraphState state) {
        Res rhs = visit(a.value(), state);
        HirExpr.VarAssign cur =
                rhs.expr() != a.value()
                        ? new HirExpr.VarAssign(
                                a.var(),
                                a.operator(),
                                rhs.expr(),
                                a.targetText(),
                                a.valueText(),
                                a.meta())
                        : a;
        HirVar var = a.var();
        canHoistInCurrentStmt = false;
        mutatedVarInStmt = true;
        if (var.isCaptured() || var.cell()) {
            noteEffect(fx.shallowEffectOf(cur), state);
            return freshOpaqueRes(cur, cur.meta().kind(), false, state);
        }
        if (a.operator() == null
                && isNoOpWidening(var.primitiveKind(), a.meta().wideningRank())
                && rhs.expr().meta().kind() == var.primitiveKind()
                && rhs.expr().meta().wideningRank() < 0) {
            state.bindVarToVal(var, rhs.valId());
            state.graph.markDroppableInScope(rhs.valId());
            return pinStatementResult(cur, rhs.valId(), state);
        }
        state.bumpVar(var.id());
        if (a.operator() != null) {
            currentStmtHasPriorEffect = true;
        }
        return freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    // ---------------------------------------------------------------- heap fields & alias RLE

    private Res visitThisFieldAssign(HirExpr.ThisFieldAssign a, AeGraphState state) {
        Res recv = visit(a.receiver(), state);
        Res val = visit(a.value(), state);
        HirExpr.ThisFieldAssign cur =
                (recv.expr() != a.receiver() || val.expr() != a.value())
                        ? new HirExpr.ThisFieldAssign(
                                recv.expr(),
                                a.classId(),
                                a.memberIndex(),
                                a.memberName(),
                                a.operator(),
                                val.expr(),
                                a.targetText(),
                                a.valueText(),
                                a.meta())
                        : a;
        IrEffect eff = fx.shallowEffectOf(cur);
        state.applyMemoryBarrier(eff);
        currentStmtHasPriorEffect = true;
        if (a.operator() == null
                && a.classId() >= 0
                && a.memberIndex() >= 0
                && isNoOpWidening(val.expr().meta().kind(), a.meta().wideningRank())) {
            IrEffect.AliasClass alias = fx.aliasOf(cur.receiver());
            int ep = state.effectiveMemEpochFor(alias);
            String sym =
                    AeGraphState.babbleFieldSymbol(
                            a.classId(), null, a.memberIndex(), a.memberName());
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
        return pinStatementResult(cur, val.valId(), state);
    }

    private Res visitJavaFieldAssign(HirExpr.JavaFieldAssign a, AeGraphState state) {
        Res recv =
                a.receiver() != null && (!a.target().isStatic() || !a.pureStaticReceiver())
                        ? visit(a.receiver(), state)
                        : Res.pure(a.receiver(), -1);
        Res val = visit(a.value(), state);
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
        IrEffect eff = fx.shallowEffectOf(cur);
        state.applyMemoryBarrier(eff);
        currentStmtHasPriorEffect = true;
        if (a.operator() == null
                && isNoOpWidening(val.expr().meta().kind(), a.meta().wideningRank())) {
            IrEffect.AliasClass alias =
                    a.target().isStatic() ? IrEffect.AliasClass.SHARED : fx.aliasOf(cur.receiver());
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
        return pinStatementResult(cur, val.valId(), state);
    }

    private Res visitThisFieldGet(HirExpr.ThisFieldGet g, AeGraphState state) {
        Res recv = visit(g.receiver(), state);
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
                                g.meta())
                        : g;
        IrEffect eff = fx.shallowEffectOf(cur);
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
            noteEffect(eff, state);
            return freshOpaqueRes(cur, cur.meta().kind(), false, state);
        }
        int epoch = state.effectiveMemEpochFor(eff.alias());
        String sym =
                AeGraphState.babbleFieldSymbol(
                        cur.classId(),
                        cur.externalClassJvmName(),
                        cur.memberIndex(),
                        cur.memberName());
        ENode node = ENode.read(ENode.Op.FIELD_GET, sym, epoch, cur.meta().kind(), recv.valId());
        return finishAeGraphNode(cur, node, eff, 5, recv.valId(), state, true, true);
    }

    private Res visitJavaFieldGet(HirExpr.JavaFieldGet g, AeGraphState state) {
        Res recv =
                g.receiver() != null && (!g.target().isStatic() || !g.pureStaticReceiver())
                        ? visit(g.receiver(), state)
                        : Res.pure(g.receiver(), -1);
        HirExpr.JavaFieldGet cur =
                recv.expr() != g.receiver()
                        ? new HirExpr.JavaFieldGet(
                                recv.expr(),
                                g.receiverText(),
                                g.pureStaticReceiver(),
                                g.target(),
                                g.meta())
                        : g;
        IrEffect eff = fx.shallowEffectOf(cur);
        boolean eligible =
                cur.meta().checkedType() == null
                        && cur.meta().wideningRank() < 0
                        && (eff.isPureFloatable()
                                || (eff.kind() == IrEffect.Kind.READ
                                        && eff.deterministic()
                                        && eff.terminates()));
        if (!eligible || state.graph.overBudget()) {
            noteEffect(eff, state);
            return freshOpaqueRes(cur, cur.meta().kind(), false, state);
        }
        int epoch = state.effectiveMemEpochFor(eff.alias());
        String sym = state.javaFieldSymbol(cur.target().field());
        ENode node =
                cur.target().isStatic()
                        ? ENode.read(ENode.Op.JAVA_FIELD_GET, sym, epoch, cur.meta().kind())
                        : ENode.read(
                                ENode.Op.JAVA_FIELD_GET,
                                sym,
                                epoch,
                                cur.meta().kind(),
                                recv.valId());
        return finishAeGraphNode(cur, node, eff, 5, recv.valId(), state, true, false);
    }

    private Res visitArrayOp(HirExpr.ArrayOp op, AeGraphState state) {
        Res recv = visit(op.receiver(), state);
        List<HirExpr> newArgs = null;
        List<Integer> argValIds = new ArrayList<>(op.args().size());
        for (int i = 0; i < op.args().size(); i++) {
            HirExpr old = op.args().get(i);
            Res r = visit(old, state);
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
        IrEffect eff = fx.shallowEffectOf(cur);
        if (cur.kind() == LoweringTargets.ArrayOpKind.SIZE
                && cur.meta().checkedType() == null
                && cur.meta().wideningRank() < 0
                && !state.graph.overBudget()) {
            ENode node =
                    ENode.read(ENode.Op.ARRAY_LEN, null, 0, PrimitiveKind.INT, recv.operandValId());
            return finishAeGraphNode(cur, node, eff, 5, recv.operandValId(), state, true, false);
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
            return finishAeGraphNode(
                    cur,
                    node,
                    eff,
                    5,
                    Math.max(recv.operandValId(), argValIds.get(0)),
                    state,
                    true,
                    false);
        }
        noteEffect(eff, state);
        return freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    private Res visitModuleExportGet(HirExpr.ModuleExportGet g, AeGraphState state) {
        Res recv = visit(g.receiver(), state);
        HirExpr.ModuleExportGet cur =
                recv.expr() != g.receiver()
                        ? new HirExpr.ModuleExportGet(recv.expr(), g.target(), g.meta())
                        : g;
        IrEffect eff = fx.shallowEffectOf(cur);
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
            return finishAeGraphNode(cur, node, eff, 5, recv.operandValId(), state, true, false);
        }
        noteEffect(eff, state);
        return freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    private Res visitNameRead(HirExpr.NameRead nr, AeGraphState state) {
        IrEffect eff = fx.shallowEffectOf(nr);
        if (nr.meta().checkedType() != null
                || nr.meta().wideningRank() >= 0
                || state.graph.overBudget()) {
            noteEffect(eff, state);
            return freshOpaqueRes(nr, nr.meta().kind(), false, state);
        }
        if (nr.finalBinding()) {
            // Final top-level names are value-numbered for call CSE & algebraic extraction.
            int id =
                    state.graph.addAndElaborate(
                            ENode.read(ENode.Op.NAME_READ, nr.name(), -1, nr.meta().kind()), true);
            state.registerFinalNameRead(id, nr);
            return Res.pure(nr, id);
        }
        if (eff.isReadFloatable()) {
            int ep = state.effectiveMemEpochFor(eff.alias());
            ENode node = ENode.read(ENode.Op.NAME_READ, nr.name(), ep, nr.meta().kind());
            return finishAeGraphNode(curName(nr), node, eff, 5, -1, state, true, false);
        }
        noteEffect(eff, state);
        return freshOpaqueRes(nr, nr.meta().kind(), false, state);
    }

    private static HirExpr.NameRead curName(HirExpr.NameRead nr) {
        return nr;
    }

    // ---------------------------------------------------------------- conversions & guards

    private Res visitConvert(HirExpr.Convert cv, AeGraphState state) {
        Res op = visit(cv.operand(), state);
        HirExpr.Convert cur =
                op.expr() != cv.operand()
                        ? new HirExpr.Convert(op.expr(), cv.targetKind(), cv.meta())
                        : cv;
        HirExpr folded = HirConstFolder.tryFoldConvert(cur);
        if (folded != null) {
            rewrites[0]++;
            return visit(folded, state);
        }
        IrEffect eff = fx.shallowEffectOf(cur);
        if (cur.meta().checkedType() == null
                && cur.meta().wideningRank() < 0
                && !state.graph.overBudget()) {
            ENode node = ENode.convert(cur.targetKind(), op.operandValId());
            return finishAeGraphNode(
                    cur,
                    node,
                    eff,
                    HirENodeSupport.opCost(ENode.Op.CONVERT) + op.exprCost(),
                    op.maxLeafId(),
                    state,
                    true,
                    true);
        }
        noteEffect(eff, state);
        return freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    private Res visitWiden(HirExpr.Widen w, AeGraphState state) {
        Res op = visit(w.operand(), state);
        HirExpr.Widen cur =
                op.expr() != w.operand()
                        ? new HirExpr.Widen(op.expr(), w.wideningRank(), w.meta())
                        : w;
        HirExpr folded = HirConstFolder.tryFoldWiden(cur);
        if (folded != null) {
            rewrites[0]++;
            return visit(folded, state);
        }
        IrEffect eff = fx.shallowEffectOf(cur);
        if (cur.meta().checkedType() == null
                && cur.meta().wideningRank() < 0
                && !state.graph.overBudget()) {
            ENode node = ENode.widen(cur.wideningRank(), cur.meta().kind(), op.operandValId());
            return finishAeGraphNode(
                    cur,
                    node,
                    eff,
                    HirENodeSupport.opCost(ENode.Op.WIDEN) + op.exprCost(),
                    op.maxLeafId(),
                    state,
                    true,
                    true);
        }
        noteEffect(eff, state);
        return freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    private Res visitAs(HirExpr.As a, AeGraphState state) {
        Res op = visit(a.left(), state);
        HirExpr.As cur =
                op.expr() != a.left()
                        ? new HirExpr.As(
                                op.expr(),
                                a.target(),
                                a.samTarget(),
                                a.targetDescriptor(),
                                a.meta())
                        : a;
        if (cur.samTarget() == null
                && cur.targetDescriptor() != null
                && cur.meta().kind().isPrimitive()
                && cur.meta().wideningRank() < 0
                && !state.graph.overBudget()) {
            int id =
                    state.graph.addAndElaborate(
                            ENode.asCast(
                                    cur.targetDescriptor(), cur.meta().kind(), op.operandValId()),
                            false);
            AeGraphExtractor.Extracted better =
                    AeGraphExtractor.tryExtractBetter(
                            id,
                            org.babblelang.ir.hir.ExprMeta.of(cur.meta().line(), cur.meta().kind()),
                            cur,
                            3,
                            op.maxLeafId(),
                            state,
                            stmtSubExprs,
                            nextVarId,
                            rewrites,
                            false,
                            false);
            if (better != null) {
                return Res.pure(better.expr(), id, better.cost(), better.maxLeafId());
            }
        }
        noteEffect(fx.shallowEffectOf(cur), state);
        return freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    private Res visitNarrow(HirExpr.Narrow n, AeGraphState state) {
        Res op = visit(n.operand(), state);
        HirExpr.Narrow cur =
                op.expr() != n.operand()
                        ? new HirExpr.Narrow(
                                op.expr(), n.narrowKind(), n.guardId(), n.targetDesc(), n.meta())
                        : n;
        String narrowKey =
                ConversionRules.narrowKey(cur.narrowKind().name(), cur.guardId(), cur.targetDesc());
        state.narrowTemplates.putIfAbsent(narrowKey, cur);
        if (cur.narrowKind() == HirExpr.NarrowKind.BOUNDS) {
            if (cur.meta().bounds() != null) {
                state.graph.recordBounds(op.valId(), cur.meta().bounds());
            }
            return op.exprDroppable()
                    ? Res.pure(cur, op.valId(), op.exprCost(), op.maxLeafId())
                    : new Res(
                            cur,
                            op.valId(),
                            op.operandValId(),
                            false,
                            op.exprCost(),
                            op.maxLeafId());
        }
        if (cur.meta().wideningRank() < 0 && !state.graph.overBudget()) {
            boolean safeBoxedVar =
                    cur.meta().kind().isPrimitive()
                            && cur.operand() instanceof HirExpr.VarRead vr
                            && vr.var().primitiveKind() == PrimitiveKind.NONE
                            && !vr.var().isCaptured()
                            && !vr.var().cell();
            int id =
                    state.graph.addAndElaborate(
                            ENode.narrow(narrowKey, cur.meta().kind(), op.operandValId()),
                            safeBoxedVar);
            if (cur.meta().kind().isPrimitive()) {
                AeGraphExtractor.Extracted better =
                        AeGraphExtractor.tryExtractBetter(
                                id,
                                org.babblelang.ir.hir.ExprMeta.of(
                                        cur.meta().line(), cur.meta().kind()),
                                cur,
                                3,
                                op.maxLeafId(),
                                state,
                                stmtSubExprs,
                                nextVarId,
                                rewrites,
                                false,
                                false);
                if (better != null) {
                    return Res.pure(better.expr(), id, better.cost(), better.maxLeafId());
                }
            }
            if (cur.narrowKind() == HirExpr.NarrowKind.NON_NULL) {
                state.graph.markNonNull(op.operandValId());
            }
            return Res.impureSameVal(cur, id);
        }
        return freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    private Res visitNonNull(HirExpr.NonNull nn, AeGraphState state) {
        Res op = visit(nn.operand(), state);
        HirExpr.NonNull cur =
                op.expr() != nn.operand()
                        ? new HirExpr.NonNull(op.expr(), nn.expectedType(), nn.meta())
                        : nn;
        if (cur.meta().checkedType() == null
                && cur.meta().wideningRank() < 0
                && !state.graph.overBudget()) {
            int id =
                    state.graph.addAndElaborate(
                            ENode.nonNull(cur.meta().kind(), op.operandValId()), false);
            AeGraphExtractor.Extracted better =
                    AeGraphExtractor.tryExtractBetter(
                            id,
                            org.babblelang.ir.hir.ExprMeta.of(cur.meta().line(), cur.meta().kind()),
                            cur,
                            3,
                            op.maxLeafId(),
                            state,
                            stmtSubExprs,
                            nextVarId,
                            rewrites,
                            false,
                            false);
            if (better != null) {
                return Res.pure(better.expr(), id, better.cost(), better.maxLeafId());
            }
            noteEffect(fx.shallowEffectOf(cur), state);
            state.graph.markNonNull(op.operandValId());
            return Res.impureSameVal(cur, id);
        }
        noteEffect(fx.shallowEffectOf(cur), state);
        if (op.operandValId() >= 0) {
            state.graph.markNonNull(op.operandValId());
        }
        int id =
                state.graph.addOpaque(
                        null,
                        cur.meta().kind(),
                        false,
                        true,
                        cur.meta().kind().isPrimitive(),
                        null);
        stmtSubExprs.put(id, new AeGraphExtractor.SubExpr(cur, 2, false));
        return Res.impureSameVal(cur, id);
    }

    // ---------------------------------------------------------------- unary, binary & calls

    private Res visitUnary(HirExpr.Unary u, AeGraphState state) {
        Res op = visit(u.operand(), state);
        HirExpr.Unary cur =
                op.expr() != u.operand()
                        ? new HirExpr.Unary(u.op(), op.expr(), u.operandText(), u.meta())
                        : u;
        HirExpr folded = HirConstFolder.tryFoldUnary(cur);
        if (folded != null) {
            rewrites[0]++;
            return visit(folded, state);
        }
        IrEffect eff = fx.shallowEffectOf(cur);
        ENode.Op uop = HirENodeSupport.toUnaryOp(cur);
        if (uop != null
                && cur.meta().checkedType() == null
                && cur.meta().wideningRank() < 0
                && !state.graph.overBudget()) {
            ENode node = ENode.unary(uop, cur.meta().kind(), op.operandValId());
            int origCost = HirENodeSupport.opCost(uop) + op.exprCost();
            return finishAeGraphNode(cur, node, eff, origCost, op.maxLeafId(), state, true, true);
        }
        noteEffect(eff, state);
        return freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    private Res visitBinary(HirExpr.Binary b, AeGraphState state) {
        Res l = visit(b.left(), state);
        Res r = visit(b.right(), state);
        HirExpr.Binary cur =
                (l.expr() != b.left() || r.expr() != b.right())
                        ? new HirExpr.Binary(
                                b.op(), l.expr(), r.expr(), b.leftText(), b.rightText(), b.meta())
                        : b;
        HirExpr folded = HirConstFolder.tryFoldBinary(cur, module);
        if (folded != null) {
            rewrites[0]++;
            return visit(folded, state);
        }
        // Preserve `impure mod 1 -> (impure; 0)` / `impure mod -1 -> (impure; 0)`
        if (cur.op() == HirExpr.BinaryOp.MOD
                && cur.meta().checkedType() == null
                && cur.meta().wideningRank() < 0
                && HirPurity.isIntegralKind(cur.meta().kind())
                && cur.left().meta().kind() == cur.meta().kind()
                && cur.right().meta().kind() == cur.meta().kind()
                && !l.exprDroppable()) {
            Long rVal = HirConstFolder.asIntegral(HirRewriter.unwrapTransparent(cur.right()));
            if (rVal != null && (rVal == 1L || rVal == -1L)) {
                Object zeroVal =
                        cur.meta().kind() == PrimitiveKind.LONG ? (Object) 0L : Integer.valueOf(0);
                HirExpr zero = new HirExpr.Const(zeroVal, cur.meta());
                rewrites[0]++;
                return visit(
                        new HirExpr.Block(
                                List.of(cur.left(), zero),
                                false,
                                new String[0],
                                List.of(),
                                -1,
                                cur.meta()),
                        state);
            }
        }
        IrEffect eff = fx.shallowEffectOf(cur);
        if (cur.meta().checkedType() == null
                && cur.meta().wideningRank() < 0
                && !state.graph.overBudget()) {
            ENode node = buildBinaryENode(cur, l.operandValId(), r.operandValId());
            if (node != null) {
                int origCost = HirENodeSupport.opCost(node.op()) + l.exprCost() + r.exprCost();
                int maxLeaf = Math.max(l.maxLeafId(), r.maxLeafId());
                return finishAeGraphNode(cur, node, eff, origCost, maxLeaf, state, true, true);
            }
        }
        noteEffect(eff, state);
        return freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    private ENode buildBinaryENode(HirExpr.Binary cur, int lid, int rid) {
        ENode.Op algOp = HirENodeSupport.toArithmeticOrBitwiseOp(cur);
        if (algOp != null) {
            return ENode.binary(algOp, cur.meta().kind(), lid, rid);
        }
        if (HirENodeSupport.isLowerableComparison(cur)) {
            return ENode.binary(
                    HirENodeSupport.toComparisonOp(cur.op()), PrimitiveKind.BOOL, lid, rid);
        }
        if (cur.op() == HirExpr.BinaryOp.ADD
                && cur.left().meta().stringType()
                && cur.right().meta().stringType()
                && cur.left().meta().wideningRank() < 0
                && cur.right().meta().wideningRank() < 0) {
            return ENode.binary(ENode.Op.STR_ADD, PrimitiveKind.NONE, lid, rid);
        }
        if ((cur.meta().kind() == PrimitiveKind.FLOAT || cur.meta().kind() == PrimitiveKind.DOUBLE)
                && cur.left().meta().kind() == cur.meta().kind()
                && cur.right().meta().kind() == cur.meta().kind()
                && cur.left().meta().wideningRank() < 0
                && cur.right().meta().wideningRank() < 0) {
            ENode.Op fop =
                    switch (cur.op()) {
                        case ADD -> ENode.Op.ADD;
                        case SUB -> ENode.Op.SUB;
                        case MUL -> ENode.Op.MUL;
                        case DIV -> ENode.Op.DIV;
                        default -> null;
                    };
            if (fop != null) {
                return ENode.binary(fop, cur.meta().kind(), lid, rid);
            }
        }
        return null;
    }

    private Res visitJavaMethodCall(HirExpr.JavaMethodCall jm, AeGraphState state) {
        Res recv =
                jm.receiver() != null && (!jm.target().isStatic() || !jm.pureStaticReceiver())
                        ? visit(jm.receiver(), state)
                        : Res.pure(jm.receiver(), -1);
        List<Integer> argIds = new ArrayList<>(jm.args().size());
        int argCostSum = curCostOfRecv(jm, recv);
        List<HirExpr> newArgs = null;
        for (int i = 0; i < jm.args().size(); i++) {
            HirExpr old = jm.args().get(i);
            Res ar = visit(old, state);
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
        HirExpr folded = HirConstFolder.tryFoldJavaCall(cur, module);
        if (folded != null) {
            rewrites[0]++;
            return visit(folded, state);
        }
        IrEffect eff = fx.shallowEffectOf(cur);
        Method m = cur.target().method();
        String sym = HirENodeSupport.javaMethodSymbol(cur.target().isStatic(), m);
        boolean algUnary = HirENodeSupport.isAlgebraicUnaryJavaEligible(cur, module);
        if (algUnary) {
            state.callTemplates.putIfAbsent(sym, cur);
            state.graph.registerCallProps(
                    sym,
                    new EGraph.CallProps(
                            HirPurity.isIdempotentCall(cur, module),
                            false,
                            cur.meta().isCommutative(),
                            false,
                            HirPurity.isMonotoneCall(cur, module),
                            HirPurity.isInjectiveCall(cur, module)));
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
            return finishAeGraphNode(
                    cur,
                    node,
                    eff,
                    HirENodeSupport.opCost(ENode.Op.CALL) + argCostSum,
                    maxOf(callArgs),
                    state,
                    allowCse,
                    algUnary);
        }
        noteEffect(eff, state);
        return freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    private Res visitDirectBabbleCall(HirExpr.DirectBabbleCall dc, AeGraphState state) {
        HirExpr newCallee = visit(dc.callee(), state).expr();
        List<Integer> argIds = new ArrayList<>(dc.args().size());
        int argCostSum = 0;
        List<HirExpr> newArgs = null;
        for (int i = 0; i < dc.args().size(); i++) {
            HirExpr old = dc.args().get(i);
            Res ar = visit(old, state);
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
        IrEffect eff = fx.shallowEffectOf(cur);
        String sym = HirENodeSupport.babbleCallSymbol(cur);
        boolean algUnary = HirENodeSupport.isAlgebraicUnaryBabbleEligible(cur, module);
        boolean comm = AeGraphExtractor.isCommutativeBabbleCall(cur, module);
        if (algUnary || comm) {
            if (algUnary) {
                state.callTemplates.putIfAbsent(sym, cur);
            }
            state.graph.registerCallProps(
                    sym,
                    new EGraph.CallProps(
                            algUnary && HirPurity.isIdempotentCall(cur, module),
                            false,
                            comm,
                            false,
                            algUnary && HirPurity.isMonotoneCall(cur, module),
                            algUnary && HirPurity.isInjectiveCall(cur, module)));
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
            return finishAeGraphNode(
                    cur,
                    node,
                    eff,
                    HirENodeSupport.opCost(ENode.Op.CALL) + argCostSum,
                    maxOf(callArgs),
                    state,
                    allowCse,
                    algUnary);
        }
        noteEffect(eff, state);
        return freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    private Res visitDirectStaticMethodCall(HirExpr.DirectStaticMethodCall sc, AeGraphState state) {
        HirExpr newRecv = visit(sc.receiver(), state).expr();
        List<Integer> argIds = new ArrayList<>(sc.args().size());
        List<HirExpr> newArgs = null;
        for (int i = 0; i < sc.args().size(); i++) {
            HirExpr old = sc.args().get(i);
            Res ar = visit(old, state);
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
        IrEffect eff = fx.shallowEffectOf(cur);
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
            if (HirPurity.isCommutativeCall(cur, module)) {
                state.graph.registerCallProps(
                        sym, new EGraph.CallProps(false, false, true, false, false, false));
            }
            int[] callArgs = AeGraphExtractor.toIntArray(argIds);
            ENode node = ENode.call(sym, cur.meta().kind(), callArgs);
            return finishAeGraphNode(
                    cur, node, eff, 10 + callArgs.length, maxOf(callArgs), state, true, false);
        }
        noteEffect(eff, state);
        return freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    private Res visitDirectThisMethodCall(HirExpr.DirectThisMethodCall mc, AeGraphState state) {
        Res recv = visit(mc.receiver(), state);
        List<Integer> argIds = new ArrayList<>(mc.args().size());
        List<HirCallArg> newArgs = null;
        for (int i = 0; i < mc.args().size(); i++) {
            HirCallArg old = mc.args().get(i);
            Res ar = visit(old.value(), state);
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
        IrEffect eff = fx.shallowEffectOf(cur);
        if (eff.isPureFloatable()
                && AeGraphExtractor.isCseReturnable(cur.meta())
                && cur.targetFunctionId() >= 0
                && cur.meta().checkedType() == null
                && cur.meta().wideningRank() < 0
                && (cur.binding() == null || cur.binding().isIdentityPositional())
                && !state.graph.overBudget()) {
            HirFunction fn = module.function(cur.targetFunctionId());
            boolean comm =
                    cur.meta().isCommutative()
                            || (fn != null && fn.effects().has(Effect.COMMUTATIVE));
            int[] args =
                    comm && argIds.size() == 2 && argIds.get(0) > argIds.get(1)
                            ? new int[] {recv.operandValId(), argIds.get(1), argIds.get(0)}
                            : prepend(recv.operandValId(), argIds);
            ENode node = ENode.call("meth#" + cur.targetFunctionId(), cur.meta().kind(), args);
            return finishAeGraphNode(
                    cur, node, eff, 10 + args.length, maxOf(args), state, true, false);
        }
        noteEffect(eff, state);
        return freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    private Res visitInterfaceCall(HirExpr.InterfaceCall ic, AeGraphState state) {
        Res recv = visit(ic.receiver(), state);
        List<Integer> argIds = new ArrayList<>(ic.args().size());
        List<HirExpr> newArgs = null;
        for (int i = 0; i < ic.args().size(); i++) {
            HirExpr old = ic.args().get(i);
            Res ar = visit(old, state);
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
        IrEffect eff = fx.shallowEffectOf(cur);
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
                    comm && argIds.size() == 2 && argIds.get(0) > argIds.get(1)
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
            return finishAeGraphNode(
                    cur, node, eff, 10 + args.length, maxOf(args), state, true, false);
        }
        noteEffect(eff, state);
        return freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    private boolean allImmutableInputs(HirExpr recv, List<HirExpr> args) {
        if (!(fx.aliasOf(recv) instanceof IrEffect.AliasClass.Frozen)) {
            return false;
        }
        for (HirExpr arg : args) {
            if (!(fx.aliasOf(arg) instanceof IrEffect.AliasClass.Frozen)) {
                return false;
            }
        }
        return true;
    }

    // ---------------------------------------------------------------- structured control flow

    private Res visitBlock(HirExpr.Block b, AeGraphState state) {
        if (b.isTransparentSingleExpr()) {
            return visit(b.statements().get(0), state);
        }
        state.enterScope();
        List<HirVar> extraVars = new ArrayList<>();
        int[] lastVal = {-1};
        List<HirExpr> ns = rewriteStmtList(b.statements(), state, false, extraVars, lastVal);
        AeGraphState.ScopeFrame blockFrame = state.exitScope();
        state.absorbBranchEffects(blockFrame);

        List<HirVar> allDecl = b.declaredVars();
        if (!extraVars.isEmpty()) {
            allDecl = new ArrayList<>(b.declaredVars().size() + extraVars.size());
            allDecl.addAll(b.declaredVars());
            allDecl.addAll(extraVars);
        }
        HirExpr.Block nb =
                (ns == b.statements() && allDecl == b.declaredVars())
                        ? b
                        : new HirExpr.Block(
                                ns,
                                b.opensNamespaceScope(),
                                b.declaredNames(),
                                allDecl,
                                b.innerWideningRank(),
                                b.meta());
        if (nb.isTransparentSingleExpr() && nb.statements().get(0) instanceof HirExpr.Const c) {
            rewrites[0]++;
            return visitConst(c, state);
        }
        boolean prefixPure = true;
        Set<Integer> localIds = null;
        if (!nb.declaredVars().isEmpty()) {
            localIds = new HashSet<>(nb.declaredVars().size());
            for (HirVar dv : nb.declaredVars()) {
                if (!dv.cell()) {
                    localIds.add(dv.id());
                }
            }
        }
        for (int i = 0; i < nb.statements().size() - 1; i++) {
            HirExpr st = nb.statements().get(i);
            if (st instanceof HirExpr.Def d
                    && d.var() != null
                    && localIds != null
                    && localIds.contains(d.var().id())
                    && (d.value() == null || fx.effectOf(d.value()).isPureFloatable())) {
                continue;
            }
            if (!fx.effectOf(st).isPureFloatable()) {
                prefixPure = false;
                break;
            }
        }
        if (prefixPure
                && lastVal[0] >= 0
                && nb.innerWideningRank() < 0
                && nb.meta().wideningRank() < 0
                && !nb.statements().isEmpty()
                && nb.statements().get(nb.statements().size() - 1).meta().kind()
                        == nb.meta().kind()) {
            boolean drop = fx.effectOf(nb).isRemovableIfUnused();
            return drop ? Res.pure(nb, lastVal[0]) : pinStatementResult(nb, lastVal[0], state);
        }
        return freshOpaqueRes(nb, nb.meta().kind(), false, state);
    }

    private HirExpr visitBranchExpr(HirExpr branch, AeGraphState state) {
        if (branch == null) return null;
        if (branch instanceof HirExpr.Block b && !b.isTransparentSingleExpr()) {
            return visitBlock(b, state).expr();
        }
        List<HirExpr> wrapped = rewriteBody(List.of(branch), state, true);
        return wrapped.size() == 1 ? wrapped.get(0) : branch;
    }

    private Res visitIf(HirExpr.If i, AeGraphState state) {
        Res cond = visit(i.cond(), state);
        canHoistInCurrentStmt = false;

        state.enterScope();
        state.applyBranchEqualities(cond.expr(), cond.valId(), true, fx);
        HirExpr nt = visitBranchExpr(i.thenBranch(), state);
        AeGraphState.ScopeFrame thenFrame = state.exitScope();

        state.enterScope();
        if (i.elseBranch() != null) {
            state.applyBranchEqualities(cond.expr(), cond.valId(), false, fx);
        }
        HirExpr ne = visitBranchExpr(i.elseBranch(), state);
        AeGraphState.ScopeFrame elseFrame = state.exitScope();

        state.absorbBranchEffects(thenFrame);
        state.absorbBranchEffects(elseFrame);
        currentStmtHasPriorEffect = true;

        HirExpr.If rebuilt =
                (cond.expr() == i.cond() && nt == i.thenBranch() && ne == i.elseBranch())
                        ? i
                        : new HirExpr.If(cond.expr(), nt, ne, i.meta());
        HirExpr pruned = HirConstFolder.tryPruneIf(rebuilt);
        if (pruned != null) {
            rewrites[0]++;
            return freshOpaqueRes(pruned, pruned.meta().kind(), false, state);
        }
        return freshOpaqueRes(rebuilt, rebuilt.meta().kind(), false, state);
    }

    private Res visitMatch(HirExpr.Match m, AeGraphState state) {
        Res scrut = visit(m.scrutinee(), state);
        canHoistInCurrentStmt = false;

        boolean changed = scrut.expr() != m.scrutinee();
        List<HirExpr.MatchArm> narms = new ArrayList<>(m.arms().size());
        List<AeGraphState.ScopeFrame> branchFrames = new ArrayList<>();
        for (HirExpr.MatchArm arm : m.arms()) {
            state.enterScope();
            HirPattern np =
                    HirRewriter.rewritePattern(arm.pattern(), child -> visit(child, state).expr());
            for (HirVar bv : arm.boundVars()) state.bumpVar(bv.id());
            HirExpr ng = arm.guard() != null ? visit(arm.guard(), state).expr() : null;
            HirExpr nb = visit(arm.body(), state).expr();
            branchFrames.add(state.exitScope());
            if (np != arm.pattern() || ng != arm.guard() || nb != arm.body()) {
                changed = true;
                narms.add(
                        new HirExpr.MatchArm(
                                np, arm.boundVars(), ng, nb, arm.bodyWideningRank(), arm.line()));
            } else {
                narms.add(arm);
            }
        }
        HirExpr.MatchElse ne = m.elseArm();
        if (ne != null) {
            state.enterScope();
            if (ne.var() != null) state.bumpVar(ne.var().id());
            HirExpr neb = visit(ne.body(), state).expr();
            branchFrames.add(state.exitScope());
            if (neb != ne.body()) {
                changed = true;
                ne = new HirExpr.MatchElse(ne.var(), neb, ne.bodyWideningRank(), ne.line());
            }
        }
        for (AeGraphState.ScopeFrame bf : branchFrames) {
            state.absorbBranchEffects(bf);
        }
        currentStmtHasPriorEffect = true;

        HirExpr.Match rebuilt =
                changed
                        ? new HirExpr.Match(
                                scrut.expr(), m.scrutineeVar(), narms, ne, m.exhaustive(), m.meta())
                        : m;
        HirExpr unwrappedScrut = HirRewriter.unwrapTransparent(rebuilt.scrutinee());
        if (unwrappedScrut instanceof HirExpr.Const sc && rebuilt.meta().checkedType() == null) {
            HirExpr folded = HirConstFolder.tryFoldConstMatch(sc, rebuilt, module);
            if (folded != null) {
                rewrites[0]++;
                return freshOpaqueRes(folded, folded.meta().kind(), false, state);
            }
        }
        if (unwrappedScrut instanceof HirExpr.EnumConstRef ecr
                && rebuilt.meta().checkedType() == null) {
            HirExpr folded = HirEnumOpt.tryFoldEnumMatch(ecr, rebuilt, module);
            if (folded != null) {
                rewrites[0]++;
                return visit(folded, state);
            }
        }
        return freshOpaqueRes(rebuilt, rebuilt.meta().kind(), false, state);
    }

    private Res visitWhile(HirExpr.While w, AeGraphState state) {
        Set<Integer> loopMod = new HashSet<>();
        HirPurity.collectModifiedVars(w.cond(), loopMod);
        HirPurity.collectModifiedVars(w.body(), loopMod);
        state.bumpVars(loopMod);
        AeGraphExtractor.applySubtreeWriteBarriers(w.cond(), fx, state);
        AeGraphExtractor.applySubtreeWriteBarriers(w.body(), fx, state);

        canHoistInCurrentStmt = false;
        state.enterScope();
        HirExpr nc = visit(w.cond(), state).expr();
        HirExpr nb = visit(w.body(), state).expr();
        AeGraphState.ScopeFrame loopFrame = state.exitScope();
        state.absorbBranchEffects(loopFrame);
        currentStmtHasPriorEffect = true;

        HirExpr.While rebuilt =
                (nc == w.cond() && nb == w.body()) ? w : new HirExpr.While(nc, nb, w.meta());
        return freshOpaqueRes(rebuilt, rebuilt.meta().kind(), false, state);
    }

    private Res visitFor(HirExpr.For f, AeGraphState state) {
        HirExpr ni = f.iterable() != null ? visit(f.iterable(), state).expr() : null;
        HirExpr.CountedRangeLoop cr = f.countedRange();
        HirExpr.CountedRangeLoop ncr = cr;
        if (cr != null) {
            HirExpr ns = visit(cr.start(), state).expr();
            HirExpr ne = visit(cr.end(), state).expr();
            HirExpr nk = cr.step() != null ? visit(cr.step(), state).expr() : null;
            if (ns != cr.start() || ne != cr.end() || nk != cr.step()) {
                ncr =
                        new HirExpr.CountedRangeLoop(
                                ns, ne, nk, cr.inclusive(), cr.descending(), cr.elemKind());
            }
        }
        Set<Integer> loopMod = new HashSet<>();
        if (f.loopVar() != null) loopMod.add(f.loopVar().id());
        for (HirExpr s : f.body()) HirPurity.collectModifiedVars(s, loopMod);
        state.bumpVars(loopMod);
        if (f.countedRange() == null
                && f.target() != null
                && f.target().kind() != LoweringTargets.ForKind.ARRAY
                && f.target().kind() != LoweringTargets.ForKind.COUNTED_RANGE
                && (!f.meta().effects().isHermetic()
                        || f.target().kind() != LoweringTargets.ForKind.JAVA_ITERABLE)) {
            noteEffect(IrEffect.IMPURE_THROW, state);
        }
        for (HirExpr s : f.body()) AeGraphExtractor.applySubtreeWriteBarriers(s, fx, state);

        state.enterScope();
        List<HirExpr> nb = rewriteBody(f.body(), state, true);
        AeGraphState.ScopeFrame loopFrame = state.exitScope();
        state.absorbBranchEffects(loopFrame);
        currentStmtHasPriorEffect = true;

        HirExpr.For rebuilt =
                (ni == f.iterable() && ncr == cr && nb == f.body())
                        ? f
                        : new HirExpr.For(
                                ni,
                                f.target(),
                                f.loopVar(),
                                f.bodyDeclaredVars(),
                                nb,
                                f.bodyWideningRank(),
                                f.elemSamTarget(),
                                ncr,
                                f.meta());
        return freshOpaqueRes(rebuilt, rebuilt.meta().kind(), false, state);
    }

    private Res visitTry(HirExpr.Try t, AeGraphState state) {
        state.enterScope();
        List<HirExpr> ntb = rewriteBody(t.tryBody(), state, true);
        AeGraphState.ScopeFrame tryFrame = state.exitScope();

        Set<Integer> tryMod = new HashSet<>();
        for (HirExpr s : t.tryBody()) HirPurity.collectModifiedVars(s, tryMod);

        List<HirExpr.HirCatch> ncs = null;
        List<AeGraphState.ScopeFrame> catchFrames = new ArrayList<>();
        for (int idx = 0; idx < t.catches().size(); idx++) {
            HirExpr.HirCatch cc = t.catches().get(idx);
            state.enterScope();
            state.bumpVars(tryMod);
            for (IrEffect b : tryFrame.writeBarriers()) state.applyMemoryBarrier(b);
            if (cc.var() != null) state.bumpVar(cc.var().id());
            List<HirExpr> ncb = rewriteBody(cc.body(), state, true);
            catchFrames.add(state.exitScope());
            if (ncb != cc.body()) {
                if (ncs == null) ncs = new ArrayList<>(t.catches());
                ncs.set(
                        idx,
                        new HirExpr.HirCatch(
                                cc.var(),
                                cc.target(),
                                ncb,
                                cc.declaredVars(),
                                cc.opensNamespaceScope(),
                                cc.declaredNames(),
                                cc.wideningRank(),
                                cc.line()));
            }
        }

        state.absorbBranchEffects(tryFrame);
        for (AeGraphState.ScopeFrame cf : catchFrames) state.absorbBranchEffects(cf);

        List<HirExpr> nfb = t.finallyBody();
        if (t.hasFinally()) {
            state.enterScope();
            nfb = rewriteBody(t.finallyBody(), state, true);
            AeGraphState.ScopeFrame finFrame = state.exitScope();
            state.absorbBranchEffects(finFrame);
        }
        currentStmtHasPriorEffect = true;

        HirExpr.Try rebuilt =
                (ntb == t.tryBody() && ncs == null && nfb == t.finallyBody())
                        ? t
                        : new HirExpr.Try(
                                ntb,
                                t.tryDeclaredVars(),
                                t.tryOpensNamespaceScope(),
                                t.tryDeclaredNames(),
                                t.tryWideningRank(),
                                ncs != null ? ncs : t.catches(),
                                nfb,
                                t.finallyDeclaredVars(),
                                t.finallyOpensNamespaceScope(),
                                t.finallyDeclaredNames(),
                                t.finallyNothrow(),
                                t.hasFinally(),
                                t.meta());
        return freshOpaqueRes(rebuilt, rebuilt.meta().kind(), false, state);
    }

    private Res visitLogic(HirExpr.Logic l, AeGraphState state) {
        Res left = visit(l.left(), state);
        canHoistInCurrentStmt = false;
        state.enterScope();
        HirExpr nr = visit(l.right(), state).expr();
        AeGraphState.ScopeFrame rightFrame = state.exitScope();
        state.absorbBranchEffects(rightFrame);
        HirExpr.Logic cur =
                (left.expr() == l.left() && nr == l.right())
                        ? l
                        : new HirExpr.Logic(l.op(), left.expr(), nr, l.rightNarrowed(), l.meta());
        HirExpr folded = HirConstFolder.tryFoldLogic(cur);
        if (folded != null) {
            rewrites[0]++;
            return visit(folded, state);
        }
        return freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    private Res visitSafeCall(HirExpr.SafeCall sc, AeGraphState state) {
        Res recv = visit(sc.receiver(), state);
        canHoistInCurrentStmt = false;
        state.enterScope();
        List<HirCallArg> newArgs = null;
        for (int i = 0; i < sc.args().size(); i++) {
            HirCallArg a = sc.args().get(i);
            HirExpr nv = visit(a.value(), state).expr();
            if (nv != a.value()) {
                if (newArgs == null) newArgs = new ArrayList<>(sc.args());
                newArgs.set(i, a.withValue(nv));
            }
        }
        AeGraphState.ScopeFrame argFrame = state.exitScope();
        state.absorbBranchEffects(argFrame);
        noteEffect(IrEffect.IMPURE_THROW, state);
        HirExpr.SafeCall rebuilt =
                (recv.expr() == sc.receiver() && newArgs == null)
                        ? sc
                        : new HirExpr.SafeCall(
                                recv.expr(),
                                sc.receiverText(),
                                sc.memberName(),
                                sc.selectorLine(),
                                sc.selectorCheckedType(),
                                newArgs != null ? newArgs : sc.args(),
                                sc.binding(),
                                sc.babbleSig(),
                                sc.callSite(),
                                sc.meta());
        return freshOpaqueRes(rebuilt, rebuilt.meta().kind(), false, state);
    }

    private Res visitLiterally(HirExpr.Literally l, AeGraphState state) {
        Set<Integer> mod = new HashSet<>();
        HirPurity.collectModifiedVars(l.body(), mod);
        state.bumpVars(mod);
        AeGraphExtractor.applySubtreeWriteBarriers(l.body(), fx, state);
        noteEffect(IrEffect.IMPURE_THROW, state);
        canHoistInCurrentStmt = false;
        if (!mod.isEmpty()) {
            mutatedVarInStmt = true;
        }
        return freshOpaqueRes(l, l.meta().kind(), false, state);
    }

    private Res visitCoreMethodCall(HirExpr.CoreMethodCall cm, AeGraphState state) {
        HirExpr.CoreMethodCall cur =
                (HirExpr.CoreMethodCall)
                        HirRewriter.rewriteChildren(cm, child -> visit(child, state).expr());
        HirExpr folded = HirConstFolder.tryFoldCoreMethodCall(cur, module);
        if (folded != null) {
            rewrites[0]++;
            return visit(folded, state);
        }
        noteEffect(fx.shallowEffectOf(cur), state);
        return freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    private Res visitGeneric(HirExpr expr, AeGraphState state) {
        HirExpr cur = HirRewriter.rewriteChildren(expr, child -> visit(child, state).expr());
        noteEffect(fx.shallowEffectOf(cur), state);
        return freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    // ---------------------------------------------------------------- shared AeGraph helpers

    private Res finishAeGraphNode(
            HirExpr cur,
            ENode node,
            IrEffect shallowEff,
            int origCost,
            int origMaxLeafId,
            AeGraphState state,
            boolean allowCse,
            boolean allowReconstruct) {
        IrEffect fullEff = fx.effectOf(cur);
        boolean subtreeSafeForGvn =
                fullEff.kind() == IrEffect.Kind.PURE || fullEff.kind() == IrEffect.Kind.READ;
        boolean droppable =
                fullEff.isRemovableIfUnused()
                        || (fullEff.kind() == IrEffect.Kind.PURE
                                && HirPurity.isPureNothrowTerminating(cur, module));
        boolean allKidsDroppable = true;
        for (int i = 0; i < node.arity(); i++) {
            if (!state.graph.isDroppable(node.child(i))) {
                allKidsDroppable = false;
                break;
            }
        }
        boolean nodeDroppable = droppable && allKidsDroppable;
        boolean allowGvn =
                subtreeSafeForGvn
                        && fullEff.deterministic()
                        && (nodeDroppable
                                || fullEff.terminates()
                                || cur instanceof HirExpr.InterfaceCall);

        int id = state.graph.addAndElaborate(node, nodeDroppable, allowGvn);
        if (cur.meta().bounds() != null) {
            state.graph.recordBounds(id, cur.meta().bounds());
        }
        if (cur.meta().stringType()) {
            state.stringClasses.add(id);
        }

        AeGraphExtractor.Extracted better =
                AeGraphExtractor.tryExtractBetter(
                        id,
                        cur.meta(),
                        cur,
                        origCost,
                        origMaxLeafId,
                        state,
                        stmtSubExprs,
                        nextVarId,
                        rewrites,
                        allowCse && allowGvn,
                        allowReconstruct);
        if (better != null) {
            boolean betterDrop =
                    fx.effectOf(better.expr()).isRemovableIfUnused()
                            || HirPurity.isPureNothrowTerminating(better.expr(), module);
            return betterDrop
                    ? Res.pure(better.expr(), id, better.cost(), better.maxLeafId())
                    : Res.impureSameVal(better.expr(), id, better.cost(), better.maxLeafId());
        }

        if (allowCse
                && allowGvn
                && canHoistInCurrentStmt
                && currentScope != null
                && currentStmtIndex >= 0
                && AeGraphExtractor.isWorthCse(cur)
                && !AeGraphExtractor.containsNarrow(cur)
                && (fullEff.isPureFloatable() || !currentStmtHasPriorEffect)) {
            state.registerCseCandidate(
                    new AeGraphState.CseCandidate(
                            id, cur, currentScope, currentStmtIndex, fullEff));
        }
        noteEffect(shallowEff, state);
        stmtSubExprs.put(id, new AeGraphExtractor.SubExpr(cur, origCost, nodeDroppable));
        if (!nodeDroppable) {
            return Res.impureSameVal(cur, id, origCost, origMaxLeafId);
        }
        return Res.pure(cur, id, origCost, origMaxLeafId);
    }

    private static boolean isNoOpWidening(PrimitiveKind kind, int rank) {
        return rank < 0 || (rank >= 1 && kind.numericRank() == rank);
    }

    private static int curCostOfRecv(HirExpr.JavaMethodCall jm, Res recv) {
        return (!jm.target().isStatic() && jm.receiver() != null) ? recv.exprCost() : 0;
    }

    private Res freshOpaqueRes(
            HirExpr expr, PrimitiveKind kind, boolean droppable, AeGraphState state) {
        boolean isStr = expr != null && expr.meta().stringType();
        int id =
                state.graph.addOpaque(
                        null,
                        kind,
                        droppable,
                        false,
                        kind.isPrimitive() || isStr,
                        expr != null ? expr.meta().bounds() : null);
        if (expr != null) {
            stmtSubExprs.put(id, new AeGraphExtractor.SubExpr(expr, 1, droppable));
        }
        return droppable ? Res.pure(expr, id) : Res.impureSameVal(expr, id);
    }

    private Res pinNonDroppable(HirExpr expr, int valId, AeGraphState state) {
        int pinnedId =
                state.graph.addOpaque(
                        null,
                        expr.meta().kind(),
                        false,
                        false,
                        expr.meta().kind().isPrimitive() || expr.meta().stringType(),
                        expr.meta().bounds());
        stmtSubExprs.put(pinnedId, new AeGraphExtractor.SubExpr(expr, 1, false));
        return new Res(expr, valId, pinnedId, false, 1, pinnedId);
    }

    private Res pinStatementResult(HirExpr expr, int valId, AeGraphState state) {
        return pinNonDroppable(expr, valId, state);
    }

    private void noteEffect(IrEffect eff, AeGraphState state) {
        if (eff == null) return;
        state.applyMemoryBarrier(eff);
        if (!eff.isPureFloatable()) {
            currentStmtHasPriorEffect = true;
        }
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
