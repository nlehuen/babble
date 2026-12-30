package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.egraph.ConversionRules;
import org.babblelang.ir.egraph.ENode;
import org.babblelang.ir.hir.AnnotationOp;
import org.babblelang.ir.hir.CoerceOp;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirMatchers;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.ir.hir.IrEffect;
import org.babblelang.opt.HirEffectAnalysis;
import org.babblelang.opt.HirRewriter;

/**
 * Dominator-preorder {@link org.babblelang.ir.egraph.AeGraph} builder over structured {@link
 * HirExpr} trees ({@code BIP057-I3}).
 *
 * <p>Coordinates statement-list traversal, local bindings, conversions/guards, operators, and
 * {@link AeGraphExtractor} extraction, delegating memory/call value-numbering to {@link
 * AeGraphMemoryAndCalls} and structured control-flow scoping to {@link AeGraphControlFlow}.
 */
final class AeGraphBuilder {
    final HirModule module;
    final HirEffectAnalysis fx;
    final int ownerMethodId;
    final int[] nextVarId;
    final int[] rewrites;
    private final AeGraphMemoryAndCalls memAndCalls;
    private final AeGraphControlFlow controlFlow;

    private AeGraphExtractor.StmtScope currentScope;
    private int currentStmtIndex = -1;
    boolean canHoistInCurrentStmt = false;
    boolean currentStmtHasPriorEffect = false;
    boolean mutatedVarInStmt = false;
    private int stmtSubExprSeq = 0;
    private Res lastDefRhs;
    final Map<Integer, AeGraphExtractor.SubExpr> stmtSubExprs = new HashMap<>();
    final Set<Integer> stmtModifiedVars = new HashSet<>();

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
        this.memAndCalls = new AeGraphMemoryAndCalls(this);
        this.controlFlow = new AeGraphControlFlow(this);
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
            int maxLeafId,
            List<AeGraphExtractor.SubExpr> unemittedNonDroppables) {
        static Res pure(HirExpr expr, int valId, int exprCost, int maxLeafId) {
            return new Res(expr, valId, valId, true, exprCost, maxLeafId, List.of());
        }

        static Res pure(HirExpr expr, int valId) {
            boolean isConst = expr instanceof HirExpr.Const || expr instanceof HirExpr.EnumConstRef;
            return new Res(
                    expr, valId, valId, true, isConst ? 0 : 1, isConst ? -1 : valId, List.of());
        }

        static Res impureSameVal(
                HirExpr expr,
                int valId,
                int exprCost,
                int maxLeafId,
                List<AeGraphExtractor.SubExpr> unemittedNonDroppables) {
            return new Res(expr, valId, valId, false, exprCost, maxLeafId, unemittedNonDroppables);
        }
    }

    List<HirExpr> rewriteStmtList(
            List<HirExpr> stmts,
            AeGraphState state,
            boolean wrapInBlockIfHoisted,
            List<HirVar> outExtraVars,
            int[] outLastValId) {
        return rewriteStmtList(
                stmts, state, wrapInBlockIfHoisted, outExtraVars, outLastValId, null);
    }

    List<HirExpr> rewriteStmtList(
            List<HirExpr> stmts,
            AeGraphState state,
            boolean wrapInBlockIfHoisted,
            List<HirVar> outExtraVars,
            int[] outLastValId,
            Res[] outLastRes) {
        return rewriteStmtList(
                stmts, state, wrapInBlockIfHoisted, outExtraVars, outLastValId, outLastRes, null);
    }

    List<HirExpr> rewriteStmtList(
            List<HirExpr> stmts,
            AeGraphState state,
            boolean wrapInBlockIfHoisted,
            List<HirVar> outExtraVars,
            int[] outLastValId,
            Res[] outLastRes,
            List<Res> outStmtRhsRes) {
        AeGraphExtractor.StmtScope prevScope = currentScope;
        int prevIdx = currentStmtIndex;
        boolean prevHoist = canHoistInCurrentStmt;
        boolean prevEffect = currentStmtHasPriorEffect;
        boolean prevMutated = mutatedVarInStmt;
        int prevSubSeq = stmtSubExprSeq;
        Map<Integer, AeGraphExtractor.SubExpr> prevSubExprs = new HashMap<>(stmtSubExprs);
        Set<Integer> prevModVars = new HashSet<>(stmtModifiedVars);
        boolean anyMutated = false;
        boolean anyEffect = false;

        AeGraphExtractor.StmtScope scope =
                new AeGraphExtractor.StmtScope(ownerMethodId, stmts.size());
        currentScope = scope;
        List<HirExpr> copy = null;
        int lastValId = -1;
        Res lastRes = null;
        for (int i = 0; i < stmts.size(); i++) {
            currentStmtIndex = i;
            canHoistInCurrentStmt = true;
            currentStmtHasPriorEffect = false;
            mutatedVarInStmt = false;
            stmtSubExprs.clear();
            stmtModifiedVars.clear();
            stmtSubExprSeq = 0;
            Res prevDefRhs = lastDefRhs;
            lastDefRhs = null;
            HirExpr old = stmts.get(i);
            Res r = visit(old, state);
            Res stmtRhs = (r.expr() instanceof HirExpr.Def && lastDefRhs != null) ? lastDefRhs : r;
            lastDefRhs = prevDefRhs;
            if (outStmtRhsRes != null) {
                outStmtRhsRes.add(stmtRhs);
            }
            promoteCompletedStmtDroppable(r.expr(), r.valId(), state);
            anyMutated |= mutatedVarInStmt;
            anyEffect |= currentStmtHasPriorEffect;
            lastValId = r.valId();
            lastRes = r;
            if (r.expr() != old) {
                if (copy == null) copy = new ArrayList<>(stmts);
                copy.set(i, r.expr());
            }
        }
        stmtSubExprs.clear();
        stmtSubExprs.putAll(prevSubExprs);
        stmtModifiedVars.clear();
        stmtModifiedVars.addAll(prevModVars);
        if (outLastValId != null) {
            outLastValId[0] = lastValId;
        }
        if (outLastRes != null) {
            outLastRes[0] = lastRes;
        }
        currentScope = prevScope;
        currentStmtIndex = prevIdx;
        canHoistInCurrentStmt = prevHoist && !anyMutated;
        currentStmtHasPriorEffect = prevEffect || anyEffect;
        mutatedVarInStmt = prevMutated || anyMutated;
        stmtSubExprSeq = prevSubSeq;

        List<HirExpr> base = copy != null ? copy : stmts;
        List<HirExpr> finalized =
                AeGraphExtractor.finalizeScope(base, scope, wrapInBlockIfHoisted, outExtraVars);
        state.removeCseCandidatesForScope(scope);
        return finalized;
    }

    private static void promoteCompletedStmtDroppable(
            HirExpr rawStmt, int stmtValId, AeGraphState state) {
        if (stmtValId < 0 || rawStmt == null) {
            return;
        }
        HirExpr stmt = HirRewriter.unwrapTransparent(rawStmt);
        if (stmt instanceof HirExpr.Def d
                && d.var() != null
                && !d.var().isCaptured()
                && !d.var().cell()
                && d.value() != null
                && isNoOpWidening(d.var().primitiveKind(), d.meta().wideningRank())
                && d.value().meta().kind() == d.var().primitiveKind()
                && d.value().meta().wideningRank() < 0) {
            state.promoteCompletedVarBinding(d.var(), state.varEpoch(d.var().id()), stmtValId);
        } else if (stmt instanceof HirExpr.VarAssign a
                && a.operator() == null
                && !a.var().isCaptured()
                && !a.var().cell()
                && isNoOpWidening(a.var().primitiveKind(), a.meta().wideningRank())
                && a.value().meta().kind() == a.var().primitiveKind()
                && a.value().meta().wideningRank() < 0) {
            state.promoteCompletedVarBinding(a.var(), state.varEpoch(a.var().id()), stmtValId);
        }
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
                    case HirExpr.VarRead v -> visitVarRead(v, state, true);
                    case HirExpr.ThisRef t -> visitThisRef(t, state);
                    case HirExpr.Def d -> visitDef(d, state);
                    case HirExpr.VarAssign a -> visitVarAssign(a, state);
                    case HirExpr.FieldSet fs -> memAndCalls.visitFieldSet(fs, state);
                    case HirExpr.FieldGet fg -> memAndCalls.visitFieldGet(fg, state);
                    case HirExpr.Intrinsic in ->
                            switch (in.op()) {
                                case org.babblelang.ir.hir.HirIntrinsic.EnumOp eo ->
                                        visitEnumOp(in, eo, state);
                                case org.babblelang.ir.hir.HirIntrinsic.FlagSetOp fo ->
                                        visitFlagSetOp(in, fo, state);
                                case org.babblelang.ir.hir.HirIntrinsic.ArrayOp ao ->
                                        memAndCalls.visitArrayOp(in, ao, state);
                                case org.babblelang.ir.hir.HirIntrinsic.SliceOp so ->
                                        memAndCalls.visitSliceOp(in, so, state);
                                default -> visitGeneric(in, state);
                            };
                    case HirExpr.NameRead nr -> memAndCalls.visitNameRead(nr, state);
                    case HirExpr.Block b -> controlFlow.visitBlock(b, state);
                    case HirExpr.If i -> controlFlow.visitIf(i, state);
                    case HirExpr.Match m -> controlFlow.visitMatch(m, state);
                    case HirExpr.While w -> controlFlow.visitWhile(w, state);
                    case HirExpr.For f -> controlFlow.visitFor(f, state);
                    case HirExpr.Try t -> controlFlow.visitTry(t, state);
                    case HirExpr.Logic l -> controlFlow.visitLogic(l, state);
                    case HirExpr.Coerce c -> visitCoerce(c, state);
                    case HirExpr.As a -> visitAs(a, state);
                    case HirExpr.Annotation a when a.op() instanceof AnnotationOp.Narrow n ->
                            visitNarrow(a, n, state);
                    case HirExpr.Unary u -> visitUnary(u, state);
                    case HirExpr.Binary b -> visitBinary(b, state);
                    case HirExpr.Call c ->
                            switch (c.target()) {
                                case HirCallTarget.Safe sc ->
                                        controlFlow.visitSafeCall(c, sc, state);
                                case HirCallTarget.JavaMethod jm ->
                                        memAndCalls.visitJavaMethodCall(c, jm, state);
                                case HirCallTarget.CoreMethod _ ->
                                        memAndCalls.visitCoreMethodCall(c, state);
                                case HirCallTarget.DirectBabble db ->
                                        memAndCalls.visitDirectBabbleCall(c, db, state);
                                case HirCallTarget.DirectStaticMethod ds ->
                                        memAndCalls.visitDirectStaticMethodCall(c, ds, state);
                                case HirCallTarget.DirectThisMethod dt ->
                                        memAndCalls.visitDirectThisMethodCall(c, dt, state);
                                case HirCallTarget.Interface ic ->
                                        memAndCalls.visitInterfaceCall(c, ic, state);
                                default -> visitGeneric(c, state);
                            };
                    case HirExpr.Literally l -> controlFlow.visitLiterally(l, state);
                    default -> visitGeneric(expr, state);
                };
        if (res.expr() != null && !(expr instanceof HirExpr.VarRead)) {
            if (res.expr().meta().bounds() != null) {
                state.graph.recordBounds(res.valId(), res.expr().meta().bounds());
            }
            if (res.expr().meta().stringType()) {
                state.markStringClass(res.valId());
            }
        }
        return res;
    }

    // ---------------------------------------------------------------- leaves & locals

    Res visitConst(HirExpr.Const c, AeGraphState state) {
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
        AeGraphExtractor.SubExpr sub = putSubExpr(id, cur, 1, false, true);
        return Res.impureSameVal(cur, id, 1, id, List.of(sub));
    }

    private Res visitEnumOp(
            HirExpr.Intrinsic in,
            org.babblelang.ir.hir.HirIntrinsic.EnumOp eo,
            AeGraphState state) {
        Res recv = visit(in.receiver(), state);
        HirExpr oldArg = eo.arg(in.args());
        Res arg = oldArg != null ? visit(oldArg, state) : null;
        HirExpr.Intrinsic cur =
                (recv.expr() != in.receiver() || (arg != null && arg.expr() != oldArg))
                        ? in.withReceiverAndArgs(
                                recv.expr(), arg != null ? List.of(arg.expr()) : List.of())
                        : in;
        HirExpr folded = HirEnumOpt.tryFoldEnumOp(cur, eo, module);
        if (folded != null) {
            rewrites[0]++;
            return visit(folded, state);
        }
        if (!eo.nothrowOp()) {
            currentStmtHasPriorEffect = true;
        }
        return freshOpaqueRes(
                cur,
                cur.meta().kind(),
                eo.nothrowOp() && fx.effectOf(cur).isRemovableIfUnused(),
                state);
    }

    private Res visitFlagSetOp(
            HirExpr.Intrinsic in,
            org.babblelang.ir.hir.HirIntrinsic.FlagSetOp fo,
            AeGraphState state) {
        Res recv = in.receiver() != null ? visit(in.receiver(), state) : null;
        boolean changed = recv != null && recv.expr() != in.receiver();
        List<HirExpr> newArgs = in.args();
        if (!in.args().isEmpty()) {
            List<HirExpr> rebuilt = new ArrayList<>(in.args().size());
            for (HirExpr a : in.args()) {
                Res r = visit(a, state);
                if (r.expr() != a) {
                    changed = true;
                }
                rebuilt.add(r.expr());
            }
            if (changed) {
                newArgs = rebuilt;
            }
        }
        HirExpr.Intrinsic cur =
                changed ? in.withReceiverAndArgs(recv != null ? recv.expr() : null, newArgs) : in;
        HirExpr folded = HirIntrinsicFolder.tryFoldFlagSetOp(cur, fo, module);
        if (folded != null) {
            rewrites[0]++;
            return visit(folded, state);
        }
        return freshOpaqueRes(
                cur, cur.meta().kind(), fx.effectOf(cur).isRemovableIfUnused(), state);
    }

    private Res visitVarRead(HirExpr.VarRead v, AeGraphState state, boolean trustMeta) {
        if (v.var().isCaptured() || v.var().cell()) {
            noteEffect(fx.shallowEffectOf(v), state);
            return freshOpaqueRes(v, v.meta().kind(), false, state);
        }
        int id = state.lookupVarValId(v.var(), v.meta(), trustMeta);
        boolean defDefined = !v.var().mayBeUndefined() || v.var().definitelyDefined();
        if (v.meta().checkedType() == null && v.meta().wideningRank() < 0 && defDefined) {
            if (trustMeta) {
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
                if (better != null && better.expr().meta().kind() == v.meta().kind()) {
                    return Res.pure(better.expr(), id, better.cost(), better.maxLeafId());
                }
            }
            if (stmtModifiedVars.contains(v.var().id())) {
                putSubExpr(id, v, 1, true, true);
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
        lastDefRhs = rhs;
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
        stmtModifiedVars.add(var.id());
        if (var.isCaptured() || var.cell()) {
            noteEffect(fx.shallowEffectOf(cur), state);
            return freshOpaqueRes(cur, cur.meta().kind(), false, state);
        }
        if (a.operator() == null
                && isNoOpWidening(var.primitiveKind(), a.meta().wideningRank())
                && rhs.expr().meta().kind() == var.primitiveKind()
                && rhs.expr().meta().wideningRank() < 0) {
            state.bindVarToVal(var, rhs.valId());
            return pinStatementResult(cur, rhs.valId(), state);
        }
        state.bumpVar(var.id());
        if (a.operator() != null) {
            currentStmtHasPriorEffect = true;
        }
        return freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    // ---------------------------------------------------------------- conversions & guards

    private Res visitCoerce(HirExpr.Coerce c, AeGraphState state) {
        return switch (c.op()) {
            case CoerceOp.Convert cv -> visitConvert(c, cv, state);
            case CoerceOp.ProvenConvert pv -> visitProvenConvert(c, pv, state);
            case CoerceOp.Widen w -> visitWiden(c, w, state);
            case CoerceOp.NonNull ignored -> visitNonNull(c, state);
            default -> visitGeneric(c, state);
        };
    }

    private Res visitConvert(HirExpr.Coerce c, CoerceOp.Convert cv, AeGraphState state) {
        Res op = visit(c.operand(), state);
        HirExpr.Coerce cur = op.expr() != c.operand() ? c.withOperand(op.expr()) : c;
        HirExpr folded = HirIntrinsicFolder.tryFoldConvert(cur, cv);
        if (folded != null) {
            rewrites[0]++;
            return visit(folded, state);
        }
        IrEffect eff = fx.shallowEffectOf(cur);
        if (!cv.isChecked()
                && cur.meta().checkedType() == null
                && cur.meta().wideningRank() < 0
                && !state.graph.overBudget()) {
            ENode node = ENode.convert(cv.targetKind(), op.operandValId());
            return finishAeGraphNode(
                    cur,
                    node,
                    eff,
                    HirENodeSupport.opCost(ENode.Op.CONVERT) + op.exprCost(),
                    op.maxLeafId(),
                    state,
                    true,
                    true,
                    op.exprDroppable(),
                    op.unemittedNonDroppables());
        }
        noteEffect(eff, state);
        return freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    private Res visitProvenConvert(
            HirExpr.Coerce c, CoerceOp.ProvenConvert pv, AeGraphState state) {
        Res op = visit(c.operand(), state);
        HirExpr.Coerce cur = op.expr() != c.operand() ? c.withOperand(op.expr()) : c;
        HirExpr folded = HirIntrinsicFolder.tryFoldProvenConvert(cur, pv);
        if (folded != null) {
            rewrites[0]++;
            return visit(folded, state);
        }
        IrEffect eff = fx.shallowEffectOf(cur);
        PrimitiveKind from = cur.operand().meta().kind();
        PrimitiveKind to = pv.targetKind();
        if (PrimitiveKind.isWidening(from, to)
                && cur.meta().checkedType() == null
                && cur.meta().wideningRank() < 0
                && !state.graph.overBudget()) {
            ENode node = ENode.convert(to, op.operandValId());
            return finishAeGraphNode(
                    cur,
                    node,
                    eff,
                    HirENodeSupport.opCost(ENode.Op.CONVERT) + op.exprCost(),
                    op.maxLeafId(),
                    state,
                    true,
                    true,
                    op.exprDroppable(),
                    op.unemittedNonDroppables());
        }
        noteEffect(eff, state);
        return freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    private Res visitWiden(HirExpr.Coerce c, CoerceOp.Widen w, AeGraphState state) {
        Res op = visit(c.operand(), state);
        HirExpr.Coerce cur = op.expr() != c.operand() ? c.withOperand(op.expr()) : c;
        HirExpr folded = HirIntrinsicFolder.tryFoldWiden(cur, w);
        if (folded != null) {
            rewrites[0]++;
            return visit(folded, state);
        }
        IrEffect eff = fx.shallowEffectOf(cur);
        if (cur.meta().checkedType() == null
                && cur.meta().wideningRank() < 0
                && !state.graph.overBudget()) {
            ENode node = ENode.widen(w.wideningRank(), cur.meta().kind(), op.operandValId());
            return finishAeGraphNode(
                    cur,
                    node,
                    eff,
                    HirENodeSupport.opCost(ENode.Op.WIDEN) + op.exprCost(),
                    op.maxLeafId(),
                    state,
                    true,
                    true,
                    op.exprDroppable(),
                    op.unemittedNonDroppables());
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
                            cur.meta().withCheckedType(null),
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
                AeGraphExtractor.MaterializeResult mr =
                        AeGraphExtractor.materializeWithPrefix(
                                better.expr(),
                                cur.meta(),
                                op.unemittedNonDroppables(),
                                ownerMethodId,
                                state,
                                nextVarId);
                return mr.exprDroppable()
                        ? Res.pure(mr.expr(), id, better.cost(), better.maxLeafId())
                        : Res.impureSameVal(
                                mr.expr(),
                                id,
                                better.cost(),
                                better.maxLeafId(),
                                mr.unemittedNonDroppables());
            }
        }
        noteEffect(fx.shallowEffectOf(cur), state);
        return freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    private Res visitNarrow(HirExpr.Annotation a, AnnotationOp.Narrow n, AeGraphState state) {
        Res op =
                (n.narrowKind() != HirExpr.NarrowKind.BOUNDS
                                && a.operand() instanceof HirExpr.VarRead vr)
                        ? visitVarRead(vr, state, false)
                        : visit(a.operand(), state);
        HirExpr.Annotation cur = op.expr() != a.operand() ? a.withOperand(op.expr()) : a;
        String narrowKey =
                ConversionRules.narrowKey(n.narrowKind().name(), n.guardId(), n.targetDesc());
        state.narrowTemplates.putIfAbsent(narrowKey, n);
        if (n.narrowKind() == HirExpr.NarrowKind.BOUNDS) {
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
                            op.maxLeafId(),
                            op.unemittedNonDroppables());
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
                                cur.meta().withCheckedType(null),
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
                    AeGraphExtractor.MaterializeResult mr =
                            AeGraphExtractor.materializeWithPrefix(
                                    better.expr(),
                                    cur.meta(),
                                    op.unemittedNonDroppables(),
                                    ownerMethodId,
                                    state,
                                    nextVarId);
                    return mr.exprDroppable()
                            ? Res.pure(mr.expr(), id, better.cost(), better.maxLeafId())
                            : Res.impureSameVal(
                                    mr.expr(),
                                    id,
                                    better.cost(),
                                    better.maxLeafId(),
                                    mr.unemittedNonDroppables());
                }
            }
            if (n.narrowKind() == HirExpr.NarrowKind.NON_NULL) {
                state.graph.markNonNull(op.operandValId());
            }
            AeGraphExtractor.SubExpr sub = putSubExpr(id, cur, 2, false, true);
            return Res.impureSameVal(cur, id, 2, id, List.of(sub));
        }
        return freshOpaqueRes(cur, cur.meta().kind(), false, state);
    }

    private Res visitNonNull(HirExpr.Coerce c, AeGraphState state) {
        Res op = visit(c.operand(), state);
        HirExpr.Coerce cur = op.expr() != c.operand() ? c.withOperand(op.expr()) : c;
        if (cur.meta().checkedType() == null
                && cur.meta().wideningRank() < 0
                && !state.graph.overBudget()) {
            int id =
                    state.graph.addAndElaborate(
                            ENode.nonNull(cur.meta().kind(), op.operandValId()), false);
            AeGraphExtractor.Extracted better =
                    AeGraphExtractor.tryExtractBetter(
                            id,
                            cur.meta(),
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
                AeGraphExtractor.MaterializeResult mr =
                        AeGraphExtractor.materializeWithPrefix(
                                better.expr(),
                                cur.meta(),
                                op.unemittedNonDroppables(),
                                ownerMethodId,
                                state,
                                nextVarId);
                return mr.exprDroppable()
                        ? Res.pure(mr.expr(), id, better.cost(), better.maxLeafId())
                        : Res.impureSameVal(
                                mr.expr(),
                                id,
                                better.cost(),
                                better.maxLeafId(),
                                mr.unemittedNonDroppables());
            }
            noteEffect(fx.shallowEffectOf(cur), state);
            state.graph.markNonNull(op.operandValId());
            AeGraphExtractor.SubExpr sub = putSubExpr(id, cur, 2, false, true);
            return Res.impureSameVal(cur, id, 2, id, List.of(sub));
        }
        noteEffect(fx.shallowEffectOf(cur), state);
        if (op.operandValId() >= 0) {
            state.graph.markNonNull(op.operandValId());
        }
        PrimitiveKind ck = cur.meta().kind();
        int id =
                state.graph.addOpaque(
                        null,
                        ck,
                        false,
                        true,
                        ck.isPrimitive() && ck != PrimitiveKind.FLOAT && ck != PrimitiveKind.DOUBLE,
                        null);
        AeGraphExtractor.SubExpr sub = putSubExpr(id, cur, 2, false, true);
        return Res.impureSameVal(cur, id, 2, id, List.of(sub));
    }

    // ---------------------------------------------------------------- unary & binary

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
            return finishAeGraphNode(
                    cur,
                    node,
                    eff,
                    origCost,
                    op.maxLeafId(),
                    state,
                    true,
                    true,
                    op.exprDroppable(),
                    op.unemittedNonDroppables());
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
        IrEffect eff = fx.shallowEffectOf(cur);
        if (cur.meta().checkedType() == null
                && cur.meta().wideningRank() < 0
                && !state.graph.overBudget()) {
            ENode node = buildBinaryENode(cur, l.operandValId(), r.operandValId());
            if (node != null) {
                int origCost = HirENodeSupport.opCost(node.op()) + l.exprCost() + r.exprCost();
                int maxLeaf = Math.max(l.maxLeafId(), r.maxLeafId());
                List<AeGraphExtractor.SubExpr> obligations =
                        mergeObligations(l.unemittedNonDroppables(), r.unemittedNonDroppables());
                return finishAeGraphNode(
                        cur,
                        node,
                        eff,
                        origCost,
                        maxLeaf,
                        state,
                        true,
                        true,
                        l.exprDroppable() && r.exprDroppable(),
                        obligations);
            }
        }
        HirExpr modUnit = HirENodeSupport.tryFoldImpureModUnit(cur, l.exprDroppable());
        if (modUnit != null) {
            rewrites[0]++;
            return visit(modUnit, state);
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

    Res visitGeneric(HirExpr expr, AeGraphState state) {
        HirExpr cur = HirRewriter.rewriteChildren(expr, child -> visit(child, state).expr());
        IrEffect eff = fx.shallowEffectOf(cur);
        noteEffect(eff, state);
        boolean droppable =
                (cur instanceof HirExpr.NameRead || cur instanceof HirExpr.FunctionRef)
                        && eff.kind() == IrEffect.Kind.PURE
                        && eff.isRemovableIfUnused();
        return freshOpaqueRes(cur, cur.meta().kind(), droppable, state);
    }

    // ---------------------------------------------------------------- shared AeGraph helpers

    Res finishAeGraphNode(
            HirExpr cur,
            ENode node,
            IrEffect shallowEff,
            int origCost,
            int origMaxLeafId,
            AeGraphState state,
            boolean allowCse,
            boolean allowReconstruct,
            boolean allKidsExprDroppable,
            List<AeGraphExtractor.SubExpr> childObligations) {
        IrEffect fullEff = fx.effectOf(cur);
        boolean subtreeSafeForGvn =
                fullEff.kind() == IrEffect.Kind.PURE || fullEff.kind() == IrEffect.Kind.READ;
        boolean droppable =
                fullEff.isRemovableIfUnused()
                        || (fullEff.kind() == IrEffect.Kind.PURE
                                && HirEffectAnalysis.isPureNothrowTerminating(cur, module));
        boolean allKidsDroppable = allKidsExprDroppable;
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
                                || fullEff.isValueNumberable()
                                || fullEff.kind() == IrEffect.Kind.READ
                                || HirMatchers.isInterfaceCall(cur));

        boolean reorderable = fullEff.isReorderable();
        int id = state.graph.addAndElaborate(node, nodeDroppable, allowGvn, reorderable);
        if (cur.meta().bounds() != null) {
            state.graph.recordBounds(id, cur.meta().bounds());
        }
        if (cur.meta().stringType()) {
            state.markStringClass(id);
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
            AeGraphExtractor.MaterializeResult mr =
                    AeGraphExtractor.materializeWithPrefix(
                            better.expr(),
                            cur.meta(),
                            childObligations,
                            ownerMethodId,
                            state,
                            nextVarId);
            boolean betterDrop =
                    mr.exprDroppable()
                            && mr.unemittedNonDroppables().isEmpty()
                            && (mr.expr() instanceof HirExpr.VarRead
                                    || mr.expr() instanceof HirExpr.Const
                                    || fx.effectOf(mr.expr()).isRemovableIfUnused()
                                    || HirEffectAnalysis.isPureNothrowTerminating(
                                            mr.expr(), module));
            if (betterDrop) {
                return Res.pure(mr.expr(), id, better.cost(), better.maxLeafId());
            }
            List<AeGraphExtractor.SubExpr> obs = mr.unemittedNonDroppables();
            if (obs.isEmpty()) {
                AeGraphExtractor.SubExpr existing = stmtSubExprs.get(id);
                if (allowGvn
                        && ((existing != null && existing.expr() == mr.expr())
                                || state.graph.isDroppable(id))) {
                    return Res.pure(mr.expr(), id, better.cost(), better.maxLeafId());
                }
                obs = List.of(putSubExpr(id, mr.expr(), better.cost(), false, true));
            }
            return Res.impureSameVal(mr.expr(), id, better.cost(), better.maxLeafId(), obs);
        }

        boolean shallowRemovable = shallowEff.isRemovableIfUnused();
        boolean alreadyDominated =
                !shallowRemovable
                        && allowGvn
                        && (stmtSubExprs.containsKey(id) || state.graph.isDroppable(id));
        if (alreadyDominated) {
            noteEffect(shallowEff, state);
            return Res.pure(cur, id, origCost, origMaxLeafId);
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
        AeGraphExtractor.SubExpr curSub =
                putSubExpr(
                        id,
                        cur,
                        origCost,
                        nodeDroppable,
                        !nodeDroppable || !stmtModifiedVars.isEmpty(),
                        reorderable && stmtModifiedVars.isEmpty());
        if (shallowRemovable) {
            boolean resDrop = nodeDroppable && childObligations.isEmpty();
            return resDrop
                    ? Res.pure(cur, id, origCost, origMaxLeafId)
                    : Res.impureSameVal(cur, id, origCost, origMaxLeafId, childObligations);
        }
        if (!nodeDroppable) {
            return Res.impureSameVal(cur, id, origCost, origMaxLeafId, List.of(curSub));
        }
        return Res.pure(cur, id, origCost, origMaxLeafId);
    }

    private AeGraphExtractor.SubExpr putSubExpr(
            int id, HirExpr expr, int cost, boolean droppable, boolean orderPinned) {
        return putSubExpr(id, expr, cost, droppable, orderPinned, false);
    }

    private AeGraphExtractor.SubExpr putSubExpr(
            int id,
            HirExpr expr,
            int cost,
            boolean droppable,
            boolean orderPinned,
            boolean reorderable) {
        AeGraphExtractor.SubExpr existing = stmtSubExprs.get(id);
        if (existing != null) {
            return existing;
        }
        AeGraphExtractor.SubExpr sub =
                new AeGraphExtractor.SubExpr(
                        id,
                        expr,
                        null,
                        cost,
                        droppable,
                        orderPinned,
                        reorderable,
                        stmtSubExprSeq++);
        stmtSubExprs.put(id, sub);
        return sub;
    }

    AeGraphExtractor.SubExpr newBlockSubExpr(HirExpr expr, HirVar boundVar) {
        return new AeGraphExtractor.SubExpr(
                -1, expr, boundVar, 1, false, true, false, stmtSubExprSeq++);
    }

    AeGraphExtractor.SubExpr newUnorderedBlockSubExpr(
            int valId, HirExpr expr, HirVar boundVar, int cost) {
        return new AeGraphExtractor.SubExpr(valId, expr, boundVar, cost, false, true, false, -1);
    }

    void registerStmtSubExprIfAbsent(int id, AeGraphExtractor.SubExpr sub) {
        if (id >= 0 && sub != null) {
            stmtSubExprs.putIfAbsent(id, sub);
        }
    }

    AeGraphExtractor.SubExpr resequenceSubExpr(AeGraphExtractor.SubExpr sub) {
        return new AeGraphExtractor.SubExpr(
                sub.valId(),
                sub.expr(),
                sub.boundVar(),
                sub.cost(),
                sub.droppable(),
                sub.orderPinned(),
                sub.reorderable(),
                stmtSubExprSeq++);
    }

    record StmtExprSnapshot(
            Map<Integer, AeGraphExtractor.SubExpr> subExprs, Set<Integer> modVars, int seq) {}

    StmtExprSnapshot snapshotStmtExprState() {
        return new StmtExprSnapshot(
                new HashMap<>(stmtSubExprs), new HashSet<>(stmtModifiedVars), stmtSubExprSeq);
    }

    void restoreStmtExprState(StmtExprSnapshot snap, boolean clear) {
        stmtSubExprs.clear();
        stmtModifiedVars.clear();
        if (clear) {
            stmtSubExprSeq = 0;
        } else {
            stmtSubExprs.putAll(snap.subExprs());
            stmtModifiedVars.addAll(snap.modVars());
            stmtSubExprSeq = snap.seq();
        }
    }

    static List<AeGraphExtractor.SubExpr> mergeObligations(
            List<AeGraphExtractor.SubExpr> left, List<AeGraphExtractor.SubExpr> right) {
        if (left.isEmpty()) {
            return right;
        }
        if (right.isEmpty()) {
            return left;
        }
        List<AeGraphExtractor.SubExpr> out = new ArrayList<>(left.size() + right.size());
        int i = 0;
        int j = 0;
        while (i < left.size() && j < right.size()) {
            AeGraphExtractor.SubExpr a = left.get(i);
            AeGraphExtractor.SubExpr b = right.get(j);
            if (a.seqOrder() < b.seqOrder()) {
                out.add(a);
                i++;
            } else if (b.seqOrder() < a.seqOrder()) {
                out.add(b);
                j++;
            } else {
                out.add(a);
                i++;
                j++;
            }
        }
        while (i < left.size()) {
            out.add(left.get(i++));
        }
        while (j < right.size()) {
            out.add(right.get(j++));
        }
        return List.copyOf(out);
    }

    static boolean isNoOpWidening(PrimitiveKind kind, int rank) {
        return rank < 0 || (rank >= 1 && kind.numericRank() == rank);
    }

    Res freshOpaqueRes(HirExpr expr, PrimitiveKind kind, boolean droppable, AeGraphState state) {
        boolean isStr = expr != null && expr.meta().stringType();
        boolean nonNull = kind.isPrimitive() || (expr != null && expr.meta().nonNull());
        boolean exactRefl =
                (kind.isPrimitive() && kind != PrimitiveKind.FLOAT && kind != PrimitiveKind.DOUBLE)
                        || isStr;
        int id =
                state.graph.addOpaque(
                        null,
                        kind,
                        droppable,
                        nonNull,
                        exactRefl,
                        expr != null ? expr.meta().bounds() : null);
        if (expr != null) {
            AeGraphExtractor.SubExpr sub = putSubExpr(id, expr, 1, droppable, !droppable);
            return droppable
                    ? Res.pure(expr, id)
                    : Res.impureSameVal(expr, id, 1, id, List.of(sub));
        }
        return droppable ? Res.pure(expr, id) : Res.impureSameVal(expr, id, 1, id, List.of());
    }

    Res pinNonDroppable(HirExpr expr, int valId, AeGraphState state) {
        PrimitiveKind pk = expr.meta().kind();
        boolean exactRefl =
                (pk.isPrimitive() && pk != PrimitiveKind.FLOAT && pk != PrimitiveKind.DOUBLE)
                        || expr.meta().stringType();
        int pinnedId =
                state.graph.addOpaque(
                        null,
                        pk,
                        false,
                        pk.isPrimitive() || expr.meta().nonNull(),
                        exactRefl,
                        expr.meta().bounds());
        AeGraphExtractor.SubExpr sub = putSubExpr(pinnedId, expr, 1, false, true);
        return new Res(expr, valId, pinnedId, false, 1, pinnedId, List.of(sub));
    }

    Res pinStatementResult(HirExpr expr, int valId, AeGraphState state) {
        return pinNonDroppable(expr, valId, state);
    }

    void noteEffect(IrEffect eff, AeGraphState state) {
        if (eff == null) return;
        state.applyMemoryBarrier(eff);
        if (!eff.isPureFloatable()) {
            currentStmtHasPriorEffect = true;
        }
    }
}
