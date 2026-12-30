package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.common.SourceSpan;
import org.babblelang.ir.egraph.ENode;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirMatchers;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.ir.hir.IrEffect;
import org.babblelang.opt.HirEffectAnalysis;
import org.babblelang.opt.HirRewriter;

/**
 * Dominator-aware memoized cost-based extractor and lazy {@code $cseN} materializer for {@link
 * HirAeGraphPass} ({@code BIP057-D1}, {@code BIP057-I3}).
 *
 * <p>Uses a two-phase Plan → Materialize strategy over {@link org.babblelang.ir.egraph.AeGraph}:
 * Phase 1 searches frozen e-classes without mutating scope hoists; Phase 2 materializes {@code
 * $cseN} bindings only for candidates actually selected by the winning plan, and {@link
 * #finalizeScope} prunes any hoist whose consumers were folded away by enclosing rewrites.
 */
final class AeGraphExtractor {
    private static final int MAX_EXTRACT_DEPTH = 6;

    /** Tracks pending lazy {@code $cseN} hoists for one enclosing statement list. */
    static final class StmtScope {
        final int ownerMethodId;
        final List<List<HoistEntry>> hoistsByStmt;
        final List<HirVar> allHoistedVars = new ArrayList<>();

        StmtScope(int ownerMethodId, int stmtCount) {
            this.ownerMethodId = ownerMethodId;
            this.hoistsByStmt = new ArrayList<>(stmtCount);
            for (int i = 0; i < stmtCount; i++) {
                this.hoistsByStmt.add(null);
            }
        }

        void addHoist(int stmtIndex, HirVar var, HirExpr origExpr) {
            List<HoistEntry> list = hoistsByStmt.get(stmtIndex);
            if (list == null) {
                list = new ArrayList<>();
                hoistsByStmt.set(stmtIndex, list);
            }
            list.add(new HoistEntry(var, origExpr));
            allHoistedVars.add(var);
        }

        boolean hasHoists() {
            return !allHoistedVars.isEmpty();
        }
    }

    record HoistEntry(HirVar var, HirExpr origExpr) {}

    /**
     * A sub-expression of the current statement.
     *
     * @param orderPinned whether it keeps its place among the other pinned sub-expressions
     * @param reorderable whether it may still trade places with another reorderable one, which can
     *     only change which of their exceptions is raised ({@code BIP096-D4})
     */
    record SubExpr(
            int valId,
            HirExpr expr,
            HirVar boundVar,
            int cost,
            boolean droppable,
            boolean orderPinned,
            boolean reorderable,
            int seqOrder) {
        SubExpr(HirExpr expr, int cost, boolean droppable, int seqOrder) {
            this(-1, expr, null, cost, droppable, !droppable, false, seqOrder);
        }
    }

    record MaterializeResult(
            HirExpr expr, boolean exprDroppable, List<SubExpr> unemittedNonDroppables) {}

    private sealed interface Plan
            permits ConstPlan,
                    EnumConstPlan,
                    SubExprPlan,
                    ThisPlan,
                    NamePlan,
                    VarPlan,
                    CsePlan,
                    NodePlan {
        int cost();

        int maxLeafId();

        int priority();
    }

    private record ConstPlan(Object value, PrimitiveKind kind, boolean isString) implements Plan {
        @Override
        public int cost() {
            return 0;
        }

        @Override
        public int maxLeafId() {
            return -1;
        }

        @Override
        public int priority() {
            return 0;
        }
    }

    private record EnumConstPlan(HirExpr.EnumConstRef ref) implements Plan {
        @Override
        public int cost() {
            return 0;
        }

        @Override
        public int maxLeafId() {
            return -1;
        }

        @Override
        public int priority() {
            return 0;
        }
    }

    private record SubExprPlan(
            int valId,
            HirExpr expr,
            int cost,
            boolean orderPinned,
            boolean reorderable,
            int seqOrder)
            implements Plan {
        @Override
        public int maxLeafId() {
            return valId;
        }

        @Override
        public int priority() {
            return 2;
        }
    }

    private record ThisPlan(int valId, HirExpr.ThisRef ref) implements Plan {
        @Override
        public int cost() {
            return 1;
        }

        @Override
        public int maxLeafId() {
            return valId;
        }

        @Override
        public int priority() {
            return 1;
        }
    }

    private record NamePlan(int valId, HirExpr.NameRead ref) implements Plan {
        @Override
        public int cost() {
            return 1;
        }

        @Override
        public int maxLeafId() {
            return valId;
        }

        @Override
        public int priority() {
            return 1;
        }
    }

    private record VarPlan(int valId, HirVar var) implements Plan {
        @Override
        public int cost() {
            return 1;
        }

        @Override
        public int maxLeafId() {
            return valId;
        }

        @Override
        public int priority() {
            return 1;
        }
    }

    private record CsePlan(int valId, AeGraphState.CseCandidate cand) implements Plan {
        @Override
        public int cost() {
            return 1;
        }

        @Override
        public int maxLeafId() {
            return valId;
        }

        @Override
        public int priority() {
            return 2;
        }
    }

    private record NodePlan(int cost, int maxLeafId, ENode node, List<Plan> kids) implements Plan {
        @Override
        public int priority() {
            return 3;
        }
    }

    private AeGraphExtractor() {}

    record Extracted(HirExpr expr, int cost, int maxLeafId, boolean replacedByDominatingBinding) {}

    /**
     * Attempts to extract a strictly better (or canonicalized / shorter-dependency) HIR expression
     * for {@code valId} than {@code origExpr}.
     */
    static Extracted tryExtractBetter(
            int rawValId,
            ExprMeta wantMeta,
            HirExpr origExpr,
            int origCost,
            int origMaxLeafId,
            AeGraphState state,
            Map<Integer, SubExpr> stmtSubExprs,
            int[] nextVarId,
            int[] rewrites,
            boolean allowCse,
            boolean allowReconstruct) {
        if (wantMeta.wideningRank() >= 0) {
            return null;
        }
        if (wantMeta.checkedType() != null && HirMatchers.asJavaMethod(origExpr) == null) {
            return null;
        }
        int id = state.graph.find(rawValId);
        Plan best =
                planBest(
                        id,
                        wantMeta.kind(),
                        wantMeta.stringType(),
                        wantMeta.checkedType(),
                        origExpr,
                        allowCse,
                        allowReconstruct,
                        0,
                        state,
                        stmtSubExprs,
                        new HashMap<>());
        if (best == null) {
            return null;
        }
        if (best instanceof VarPlan vp
                && origExpr instanceof HirExpr.VarRead vr
                && vp.var().id() == vr.var().id()) {
            return null;
        }
        if (best instanceof NamePlan np
                && origExpr instanceof HirExpr.NameRead nr
                && np.ref().name().equals(nr.name())) {
            return null;
        }
        if (best instanceof SubExprPlan sp && sp.expr() == origExpr) {
            return null;
        }
        boolean accept = best.cost() < origCost;
        if (!accept && best.cost() == origCost) {
            if (best instanceof ConstPlan
                    || best instanceof EnumConstPlan
                    || best instanceof ThisPlan
                    || best instanceof NamePlan
                    || best instanceof VarPlan
                    || best instanceof CsePlan) {
                accept = !(origExpr instanceof HirExpr.Const);
            } else if (best instanceof NodePlan np) {
                if (origMaxLeafId >= 0 && np.maxLeafId() < origMaxLeafId) {
                    accept = true;
                } else if (isConstRightFlip(origExpr, np)) {
                    accept = true;
                }
            }
        }
        if (!accept) {
            return null;
        }
        HirExpr built = materialize(best, wantMeta, state, nextVarId, rewrites);
        if (built == null || built == origExpr) {
            return null;
        }
        boolean replacedByDominating =
                best instanceof VarPlan
                        || best instanceof CsePlan
                        || best instanceof ThisPlan
                        || best instanceof NamePlan
                        || best instanceof EnumConstPlan;
        rewrites[0]++;
        return new Extracted(built, best.cost(), best.maxLeafId(), replacedByDominating);
    }

    private static boolean isConstRightFlip(HirExpr origExpr, NodePlan np) {
        if (!(origExpr instanceof HirExpr.Binary b) || np.kids().size() != 2) {
            return false;
        }
        if (b.op() != HirExpr.BinaryOp.ADD && b.op() != HirExpr.BinaryOp.MUL) {
            return false;
        }
        if (b.meta().kind() != PrimitiveKind.INT && b.meta().kind() != PrimitiveKind.LONG) {
            return false;
        }
        return HirRewriter.unwrapTransparent(b.left()) instanceof HirExpr.Const
                && !(HirRewriter.unwrapTransparent(b.right()) instanceof HirExpr.Const)
                && np.kids().get(1) instanceof ConstPlan
                && !(np.kids().get(0) instanceof ConstPlan);
    }

    private static Plan planBest(
            int rawId,
            PrimitiveKind wantKind,
            boolean wantString,
            String wantCheckedType,
            HirExpr rootOrigExpr,
            boolean allowCse,
            boolean allowReconstruct,
            int depth,
            AeGraphState state,
            Map<Integer, SubExpr> stmtSubExprs,
            Map<Long, Plan> memo) {
        int id = state.graph.find(rawId);
        boolean canExpand = allowReconstruct && depth < MAX_EXTRACT_DEPTH;
        long key =
                (((long) id) << 7)
                        | ((long) wantKind.ordinal() << 3)
                        | (canExpand ? 4L : 0L)
                        | (wantString ? 2L : 0L)
                        | (allowCse ? 1L : 0L);
        if (depth > 0 && wantCheckedType == null && memo.containsKey(key)) {
            return memo.get(key);
        }

        // 1. Constant (cost 0)
        ENode c = state.graph.constantOf(id);
        if (c != null && c.kind() == wantKind && (!wantString || c.literal() instanceof String)) {
            Plan p = new ConstPlan(c.literal(), wantKind, c.literal() instanceof String);
            if (depth > 0 && wantCheckedType == null) memo.put(key, p);
            return p;
        }

        // 2. Pure enum constant (cost 0)
        HirExpr.EnumConstRef ecr = state.enumConstExprs.get(id);
        if (ecr != null && wantKind == PrimitiveKind.NONE && !wantString) {
            Plan p = new EnumConstPlan(ecr);
            if (depth > 0 && wantCheckedType == null) memo.put(key, p);
            return p;
        }

        // 3. Dominating ThisRef (cost 1)
        HirExpr.ThisRef tr = state.dominatingThisFor(id);
        if (tr != null && wantKind == PrimitiveKind.NONE && !wantString) {
            Plan p = new ThisPlan(id, tr);
            if (depth > 0 && wantCheckedType == null) memo.put(key, p);
            return p;
        }

        // 4. Dominating live epoch-checked VarRead (cost 1; preferred over NameRead / GETSTATIC)
        AeGraphState.VarBinding vb = state.dominatingVarFor(id, wantKind);
        if (vb != null
                && !vb.var().isCaptured()
                && !vb.var().cell()
                && (!vb.var().mayBeUndefined() || vb.var().definitelyDefined())) {
            Plan p = new VarPlan(id, vb.var());
            if (depth > 0 && wantCheckedType == null) memo.put(key, p);
            return p;
        }

        // 5. Dominating final NameRead (cost 1)
        HirExpr.NameRead nr = state.dominatingNameFor(id, wantKind, wantString);
        if (nr != null) {
            Plan p = new NamePlan(id, nr);
            if (depth > 0 && wantCheckedType == null) memo.put(key, p);
            return p;
        }

        // 5b. Already-materialized $cseN variable in the current dominating scope (cost 1)
        AeGraphState.CseCandidate cand = state.cseCandidateFor(id);
        if (wantCheckedType == null
                && cand != null
                && cand.cseVar != null
                && cand.expr.meta().kind() == wantKind
                && (!wantString || cand.expr.meta().stringType())) {
            Plan p = new VarPlan(id, cand.cseVar);
            if (depth > 0) memo.put(key, p);
            return p;
        }

        Plan best = null;

        // 6. Dominating unmaterialized CseCandidate (cost 1, never matching our own site or strict
        // descendant so `f(x) -> x` reuses x in place instead of hoisting $cseN).
        if (allowCse
                && wantCheckedType == null
                && cand != null
                && cand.expr != rootOrigExpr
                && !isStrictDescendant(cand.expr, rootOrigExpr)
                && cand.expr.meta().kind() == wantKind
                && cand.expr.meta().wideningRank() < 0
                && cand.expr.meta().checkedType() == null
                && (!wantString || cand.expr.meta().stringType())
                && cand.scope != null) {
            best = new CsePlan(id, cand);
        }

        // 7. Strict descendant sub-expression already evaluated in the current statement (carries
        // its true cost so we never falsely prefer duplicating an expensive call over $cseN).
        SubExpr sub = stmtSubExprs != null ? stmtSubExprs.get(id) : null;
        if (sub != null
                && sub.expr() != rootOrigExpr
                && isStrictDescendant(sub.expr(), rootOrigExpr)
                && sub.expr().meta().kind() == wantKind
                && sub.expr().meta().wideningRank() < 0
                && (sub.expr().meta().checkedType() == null
                        || java.util.Objects.equals(
                                sub.expr().meta().checkedType(), wantCheckedType))
                && (!wantString || sub.expr().meta().stringType())) {
            Plan sp =
                    new SubExprPlan(
                            id,
                            sub.expr(),
                            sub.cost(),
                            sub.orderPinned(),
                            sub.reorderable(),
                            sub.seqOrder());
            if (isBetter(sp, best)) {
                best = sp;
            }
        }

        // 8. Reconstructible e-nodes in this frozen e-class
        if (allowReconstruct && depth < MAX_EXTRACT_DEPTH) {
            for (ENode node : state.graph.nodesIn(id)) {
                if (node.kind() != wantKind || !isReconstructible(node, state)) {
                    continue;
                }
                if (wantString
                        && node.op() != ENode.Op.STR_ADD
                        && !(node.op() == ENode.Op.CALL && callTemplateIsString(node, state))) {
                    continue;
                }
                Plan candPlan = planNode(node, rootOrigExpr, depth, state, stmtSubExprs, memo);
                if (candPlan != null && isBetter(candPlan, best)) {
                    best = candPlan;
                }
            }
        }

        if (depth > 0 && wantCheckedType == null) {
            memo.put(key, best);
        }
        return best;
    }

    private static boolean callTemplateIsString(ENode node, AeGraphState state) {
        HirExpr tmpl = state.callTemplates.get(node.symbol());
        return tmpl != null && tmpl.meta().stringType();
    }

    private static boolean isReconstructible(ENode node, AeGraphState state) {
        return switch (node.op()) {
            case NOT,
                    NEG,
                    BIT_NOT,
                    ADD,
                    SUB,
                    MUL,
                    FLOOR_DIV,
                    MOD,
                    BIT_AND,
                    BIT_OR,
                    BIT_XOR,
                    SHL,
                    SHR,
                    USHR,
                    EQ,
                    NEQ,
                    LT,
                    LTE,
                    GT,
                    GTE,
                    STR_ADD,
                    CONVERT,
                    WIDEN ->
                    true;
            case NARROW -> state.narrowTemplates.containsKey(node.symbol());
            case CALL -> state.callTemplates.containsKey(node.symbol());
            default -> false;
        };
    }

    private static Plan planNode(
            ENode node,
            HirExpr rootOrigExpr,
            int depth,
            AeGraphState state,
            Map<Integer, SubExpr> stmtSubExprs,
            Map<Long, Plan> memo) {
        int arity = node.arity();
        List<Plan> kids = new ArrayList<>(arity);
        int sumCost = HirENodeSupport.opCost(node.op());
        int maxLeaf = -1;
        for (int i = 0; i < arity; i++) {
            int childId = state.graph.find(node.child(i));
            PrimitiveKind childKind = expectedChildKind(node, i, childId, state);
            if (childKind == null) {
                return null;
            }
            boolean childStr =
                    node.op() == ENode.Op.STR_ADD
                            || (childKind == PrimitiveKind.NONE && state.isStringClass(childId));
            Plan kp =
                    planBest(
                            childId,
                            childKind,
                            childStr,
                            null,
                            rootOrigExpr,
                            false,
                            true,
                            depth + 1,
                            state,
                            stmtSubExprs,
                            memo);
            if (kp == null) {
                return null;
            }
            kids.add(kp);
            sumCost += kp.cost();
            maxLeaf = Math.max(maxLeaf, kp.maxLeafId());
        }
        NodePlan np = new NodePlan(sumCost, maxLeaf, node, kids);
        if (depth == 0 && violatesNonDroppableOrder(np, new ArrayList<>())) {
            return null;
        }
        return np;
    }

    /**
     * Whether {@code plan}, evaluated after the pinned sub-expressions of {@code before}, repeats
     * one of them, or runs one ahead of an earlier one that it may not trade places with.
     */
    private static boolean violatesNonDroppableOrder(Plan plan, List<SubExprPlan> before) {
        if (plan instanceof SubExprPlan sp) {
            if (sp.orderPinned()) {
                if (sp.seqOrder() < 0) {
                    return true;
                }
                for (SubExprPlan prev : before) {
                    if (sp.seqOrder() == prev.seqOrder()
                            || (sp.seqOrder() < prev.seqOrder()
                                    && !(sp.reorderable() && prev.reorderable()))) {
                        return true;
                    }
                }
                before.add(sp);
            }
            return false;
        }
        if (plan instanceof NodePlan np) {
            for (Plan k : np.kids()) {
                if (violatesNonDroppableOrder(k, before)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static PrimitiveKind expectedChildKind(
            ENode node, int childIdx, int childId, AeGraphState state) {
        return switch (node.op()) {
            case NOT -> PrimitiveKind.BOOL;
            case NEG, BIT_NOT, ADD, SUB, MUL, FLOOR_DIV, MOD, BIT_AND, BIT_OR, BIT_XOR ->
                    node.kind();
            case SHL, SHR, USHR -> childIdx == 0 ? node.kind() : inferChildKind(childId, state);
            case STR_ADD -> PrimitiveKind.NONE;
            case EQ, NEQ, LT, LTE, GT, GTE, CONVERT, WIDEN -> inferChildKind(childId, state);
            case NARROW -> PrimitiveKind.NONE;
            case CALL -> {
                HirExpr tmpl = state.callTemplates.get(node.symbol());
                if (tmpl instanceof HirExpr.Call c) {
                    if (c.target() instanceof HirCallTarget.DirectBabble
                            && childIdx < c.args().size()) {
                        yield c.argExpr(childIdx).meta().kind();
                    }
                    if (c.target() instanceof HirCallTarget.JavaMethod jm) {
                        if (jm.target().isStatic() && childIdx < c.args().size()) {
                            yield c.argExpr(childIdx).meta().kind();
                        }
                        if (!jm.target().isStatic() && childIdx == 0 && c.receiver() != null) {
                            yield c.receiver().meta().kind();
                        }
                    }
                }
                yield inferChildKind(childId, state);
            }
            default -> null;
        };
    }

    private static PrimitiveKind inferChildKind(int childId, AeGraphState state) {
        ENode c = state.graph.constantOf(childId);
        if (c != null) {
            return c.kind();
        }
        for (ENode n : state.graph.nodesIn(childId)) {
            return n.kind();
        }
        return null;
    }

    private static boolean isBetter(Plan cand, Plan prev) {
        if (prev == null) {
            return true;
        }
        if (cand.cost() != prev.cost()) {
            return cand.cost() < prev.cost();
        }
        if (cand.priority() != prev.priority()) {
            return cand.priority() < prev.priority();
        }
        if (cand.maxLeafId() != prev.maxLeafId()) {
            return cand.maxLeafId() < prev.maxLeafId();
        }
        if (cand instanceof NodePlan cn
                && prev instanceof NodePlan pn
                && cn.kids().size() == 2
                && pn.kids().size() == 2) {
            boolean candCR =
                    cn.kids().get(1) instanceof ConstPlan
                            && !(cn.kids().get(0) instanceof ConstPlan);
            boolean prevCR =
                    pn.kids().get(1) instanceof ConstPlan
                            && !(pn.kids().get(0) instanceof ConstPlan);
            if (candCR != prevCR) {
                return candCR;
            }
        }
        return false;
    }

    private static HirExpr materialize(
            Plan plan, ExprMeta wantMeta, AeGraphState state, int[] nextVarId, int[] rewrites) {
        return switch (plan) {
            case ConstPlan cp -> {
                ExprMeta m =
                        cp.isString()
                                ? new ExprMeta(
                                        wantMeta.line(),
                                        PrimitiveKind.NONE,
                                        -1,
                                        null,
                                        wantMeta.effects(),
                                        true,
                                        true)
                                : wantMeta.withKind(cp.kind()).withWideningRank(-1);
                yield new HirExpr.Const(cp.value(), m);
            }
            case EnumConstPlan ecp -> {
                HirExpr.EnumConstRef ecr = ecp.ref();
                yield new HirExpr.EnumConstRef(
                        null,
                        ecr.classId(),
                        ecr.typeId(),
                        ecr.enumName(),
                        ecr.constantName(),
                        ecr.ordinal(),
                        wantMeta);
            }
            case SubExprPlan sp -> sp.expr();
            case ThisPlan tp ->
                    new HirExpr.ThisRef(tp.ref().var(), tp.ref().enclosingClassId(), wantMeta);
            case NamePlan np ->
                    new HirExpr.NameRead(
                            np.ref().name(),
                            np.ref().finalBinding(),
                            np.ref().definitelyDefined(),
                            wantMeta.flagSet() != null
                                    ? wantMeta
                                    : wantMeta.withFlagSet(np.ref().meta().flagSet()));
            case VarPlan vp ->
                    new HirExpr.VarRead(
                            vp.var(),
                            wantMeta.flagSet() != null
                                    ? wantMeta
                                    : wantMeta.withFlagSet(vp.var().flagSet()));
            case CsePlan cp -> {
                AeGraphState.CseCandidate cand = cp.cand();
                if (cand.cseVar == null) {
                    int id = nextVarId[0]++;
                    int idx = state.nextCseIndex++;
                    cand.cseVar =
                            new HirVar(
                                            id,
                                            HirVar.CSE_TEMP_PREFIX + idx,
                                            VariableKind.DEFINITION,
                                            cand.scope.ownerMethodId,
                                            wantMeta.kind(),
                                            false,
                                            true,
                                            false,
                                            true)
                                    .withFlagSet(
                                            wantMeta.flagSet() != null
                                                    ? wantMeta.flagSet()
                                                    : cand.expr.meta().flagSet())
                                    .withNonNullSlot(
                                            org.babblelang.opt.HirEffectAnalysis.isNonNull(
                                                    cand.expr));
                    cand.scope.addHoist(cand.stmtIndex, cand.cseVar, cand.expr);
                    rewrites[0]++;
                }
                yield new HirExpr.VarRead(
                        cand.cseVar,
                        wantMeta.flagSet() != null
                                ? wantMeta
                                : wantMeta.withFlagSet(cand.cseVar.flagSet()));
            }
            case NodePlan np -> materializeNode(np, wantMeta, state, nextVarId, rewrites);
        };
    }

    private static HirExpr materializeNode(
            NodePlan np, ExprMeta wantMeta, AeGraphState state, int[] nextVarId, int[] rewrites) {
        ENode n = np.node();
        int line = wantMeta.line();
        return switch (n.op()) {
            case NOT, NEG, BIT_NOT -> {
                PrimitiveKind ck = n.op() == ENode.Op.NOT ? PrimitiveKind.BOOL : n.kind();
                HirExpr op =
                        materialize(
                                np.kids().get(0),
                                ExprMeta.of(line, ck),
                                state,
                                nextVarId,
                                rewrites);
                HirExpr.UnaryOp uop =
                        switch (n.op()) {
                            case NOT -> HirExpr.UnaryOp.NOT;
                            case NEG -> HirExpr.UnaryOp.NEGATE;
                            case BIT_NOT -> HirExpr.UnaryOp.BIT_NOT;
                            default -> throw new IllegalStateException();
                        };
                yield new HirExpr.Unary(
                        uop, op, "", wantMeta.withKind(n.kind()).withWideningRank(-1));
            }
            case ADD,
                    SUB,
                    MUL,
                    FLOOR_DIV,
                    MOD,
                    BIT_AND,
                    BIT_OR,
                    BIT_XOR,
                    SHL,
                    SHR,
                    USHR,
                    EQ,
                    NEQ,
                    LT,
                    LTE,
                    GT,
                    GTE -> {
                PrimitiveKind lk = expectedChildKind(n, 0, state.graph.find(n.child(0)), state);
                PrimitiveKind rk = expectedChildKind(n, 1, state.graph.find(n.child(1)), state);
                boolean ls = lk == PrimitiveKind.NONE && state.isStringClass(n.child(0));
                boolean rs = rk == PrimitiveKind.NONE && state.isStringClass(n.child(1));
                HirExpr l =
                        materialize(
                                np.kids().get(0),
                                ExprMeta.of(line, lk, ls || lk.isPrimitive(), ls),
                                state,
                                nextVarId,
                                rewrites);
                HirExpr r =
                        materialize(
                                np.kids().get(1),
                                ExprMeta.of(line, rk, rs || rk.isPrimitive(), rs),
                                state,
                                nextVarId,
                                rewrites);
                yield new HirExpr.Binary(
                        HirENodeSupport.toHirBinaryOp(n.op()),
                        l,
                        r,
                        "",
                        "",
                        wantMeta.withKind(n.kind()).withWideningRank(-1));
            }
            case STR_ADD -> {
                ExprMeta sm =
                        new ExprMeta(
                                line, PrimitiveKind.NONE, -1, null, wantMeta.effects(), true, true);
                HirExpr l = materialize(np.kids().get(0), sm, state, nextVarId, rewrites);
                HirExpr r = materialize(np.kids().get(1), sm, state, nextVarId, rewrites);
                yield new HirExpr.Binary(HirExpr.BinaryOp.ADD, l, r, "", "", sm);
            }
            case CONVERT -> {
                PrimitiveKind ck = inferChildKind(state.graph.find(n.child(0)), state);
                HirExpr op =
                        materialize(
                                np.kids().get(0),
                                ExprMeta.of(line, ck),
                                state,
                                nextVarId,
                                rewrites);
                ExprMeta convMeta = wantMeta.withKind(n.kind()).withWideningRank(-1);
                boolean implicitCompatible =
                        ck == PrimitiveKind.NONE
                                || n.kind() == PrimitiveKind.NONE
                                || PrimitiveKind.isWidening(ck, n.kind());
                yield implicitCompatible
                        ? HirExpr.Coerce.convert(op, n.kind(), convMeta)
                        : HirExpr.Coerce.provenConvert(op, n.kind(), convMeta);
            }
            case WIDEN -> {
                PrimitiveKind ck = inferChildKind(state.graph.find(n.child(0)), state);
                HirExpr op =
                        materialize(
                                np.kids().get(0),
                                ExprMeta.of(line, ck),
                                state,
                                nextVarId,
                                rewrites);
                yield HirExpr.Coerce.widen(
                        op, n.intTag(), wantMeta.withKind(n.kind()).withWideningRank(-1));
            }
            case NARROW -> {
                org.babblelang.ir.hir.AnnotationOp.Narrow tmpl =
                        state.narrowTemplates.get(n.symbol());
                HirExpr op =
                        materialize(
                                np.kids().get(0),
                                ExprMeta.of(line, PrimitiveKind.NONE),
                                state,
                                nextVarId,
                                rewrites);
                yield HirExpr.Annotation.narrow(
                        op,
                        tmpl.narrowKind(),
                        tmpl.guardId(),
                        tmpl.targetDesc(),
                        wantMeta.withKind(n.kind()).withWideningRank(-1));
            }
            case CALL -> {
                HirExpr.Call tmpl = (HirExpr.Call) state.callTemplates.get(n.symbol());
                if (tmpl.target() instanceof HirCallTarget.DirectBabble) {
                    List<HirExpr> args = new ArrayList<>(np.kids().size());
                    for (int i = 0; i < np.kids().size(); i++) {
                        args.add(
                                materialize(
                                        np.kids().get(i),
                                        tmpl.argExpr(i).meta().withLine(line),
                                        state,
                                        nextVarId,
                                        rewrites));
                    }
                    yield tmpl.withArgExprs(args).withMeta(tmpl.meta().withLine(line));
                }
                HirCallTarget.JavaMethod jm = (HirCallTarget.JavaMethod) tmpl.target();
                if (jm.target().isStatic()) {
                    List<HirExpr> args = new ArrayList<>(np.kids().size());
                    for (int i = 0; i < np.kids().size(); i++) {
                        args.add(
                                materialize(
                                        np.kids().get(i),
                                        tmpl.argExpr(i).meta().withLine(line),
                                        state,
                                        nextVarId,
                                        rewrites));
                    }
                    yield tmpl.withArgExprs(args).withMeta(tmpl.meta().withLine(line));
                }
                HirExpr recv =
                        materialize(
                                np.kids().get(0),
                                tmpl.receiver().meta().withLine(line),
                                state,
                                nextVarId,
                                rewrites);
                yield tmpl.withReceiver(recv).withMeta(tmpl.meta().withLine(line));
            }
            default -> throw new IllegalStateException("Cannot materialize op: " + n.op());
        };
    }

    // ---------------------------------------------------------------- lazy $cseN finalization

    /**
     * Applies materialized {@code $cseN} definitions to {@code stmts}, pruning any hoist whose
     * consumers were completely eliminated by enclosing algebraic rewrites.
     */
    static List<HirExpr> finalizeScope(
            List<HirExpr> stmts,
            StmtScope scope,
            boolean wrapInBlockIfHoisted,
            List<HirVar> outExtraDeclaredVars) {
        if (!scope.hasHoists()) {
            return stmts;
        }
        // Compute live hoists: a hoist is live iff its $cseN var is actually read in `stmts` (or in
        // another live hoist's origExpr).
        Set<Integer> liveHoistIds = new HashSet<>();
        for (HirVar v : scope.allHoistedVars) {
            for (HirExpr s : stmts) {
                if (readsAnyVar(s, Set.of(v.id()))) {
                    liveHoistIds.add(v.id());
                    break;
                }
            }
        }
        boolean added = true;
        while (added) {
            added = false;
            for (List<HoistEntry> list : scope.hoistsByStmt) {
                if (list == null) continue;
                for (HoistEntry h : list) {
                    if (!liveHoistIds.contains(h.var().id())) continue;
                    for (HirVar cand : scope.allHoistedVars) {
                        if (!liveHoistIds.contains(cand.id())
                                && readsAnyVar(h.origExpr(), Set.of(cand.id()))) {
                            liveHoistIds.add(cand.id());
                            added = true;
                        }
                    }
                }
            }
        }
        if (liveHoistIds.isEmpty()) {
            return stmts;
        }

        List<HirVar> liveVars = new ArrayList<>();
        for (HirVar v : scope.allHoistedVars) {
            if (liveHoistIds.contains(v.id())) {
                liveVars.add(v);
            }
        }

        int firstHoistIdx = -1;
        for (int i = 0; i < stmts.size(); i++) {
            if (hasLiveHoist(scope.hoistsByStmt.get(i), liveHoistIds)) {
                firstHoistIdx = i;
                break;
            }
        }
        if (firstHoistIdx < 0) {
            return stmts;
        }

        List<HirExpr> spliced = new ArrayList<>(stmts.size() + liveVars.size());
        IdentityHashMap<HirExpr, HirVar> activeReplacements = new IdentityHashMap<>();
        if (!wrapInBlockIfHoisted) {
            outExtraDeclaredVars.addAll(liveVars);
            for (int i = 0; i < stmts.size(); i++) {
                appendHoists(spliced, scope.hoistsByStmt.get(i), liveHoistIds, activeReplacements);
                spliced.add(replaceFirstOccurrences(stmts.get(i), activeReplacements, null));
            }
            return spliced;
        }

        for (int i = 0; i < firstHoistIdx; i++) {
            spliced.add(stmts.get(i));
        }
        List<HirExpr> rewritten = new ArrayList<>(stmts.size() - firstHoistIdx);
        List<List<HirExpr>> hoistedDefsByRelIdx = new ArrayList<>(stmts.size() - firstHoistIdx);
        for (int i = firstHoistIdx; i < stmts.size(); i++) {
            List<HirExpr> defs = new ArrayList<>();
            appendHoists(defs, scope.hoistsByStmt.get(i), liveHoistIds, activeReplacements);
            hoistedDefsByRelIdx.add(defs);
            rewritten.add(replaceFirstOccurrences(stmts.get(i), activeReplacements, null));
        }
        int lastUse = 0;
        for (int i = rewritten.size() - 1; i > 0; i--) {
            if (!hoistedDefsByRelIdx.get(i).isEmpty()
                    || readsAnyVar(rewritten.get(i), liveHoistIds)) {
                lastUse = i;
                break;
            }
        }
        List<HirExpr> tail = new ArrayList<>(lastUse + 1 + liveVars.size());
        for (int i = 0; i <= lastUse; i++) {
            tail.addAll(hoistedDefsByRelIdx.get(i));
            tail.add(rewritten.get(i));
        }
        HirExpr last = rewritten.get(lastUse);
        ExprMeta blockMeta = last.meta().withWideningRank(-1);
        spliced.add(
                new HirExpr.Block(
                        tail, false, new String[0], List.copyOf(liveVars), -1, blockMeta));
        spliced.addAll(rewritten.subList(lastUse + 1, rewritten.size()));
        return spliced;
    }

    private static boolean hasLiveHoist(List<HoistEntry> hoists, Set<Integer> liveIds) {
        if (hoists == null) {
            return false;
        }
        for (HoistEntry h : hoists) {
            if (liveIds.contains(h.var().id())) {
                return true;
            }
        }
        return false;
    }

    private static boolean readsAnyVar(HirExpr expr, Set<Integer> ids) {
        if (expr == null) {
            return false;
        }
        if (expr instanceof HirExpr.VarRead vr && ids.contains(vr.var().id())) {
            return true;
        }
        boolean[] found = {false};
        expr.forEachChild(c -> {
            if (!found[0] && readsAnyVar(c, ids)) {
                found[0] = true;
            }
        });
        return found[0];
    }

    private static void appendHoists(
            List<HirExpr> out,
            List<HoistEntry> hoists,
            Set<Integer> liveIds,
            IdentityHashMap<HirExpr, HirVar> activeReplacements) {
        if (hoists != null) {
            List<HoistEntry> ordered = new ArrayList<>(hoists.size());
            for (HoistEntry h : hoists) {
                if (!liveIds.contains(h.var().id())) {
                    continue;
                }
                int insertAt = ordered.size();
                for (int i = 0; i < ordered.size(); i++) {
                    if (isStrictDescendant(h.origExpr(), ordered.get(i).origExpr())) {
                        insertAt = i;
                        break;
                    }
                }
                ordered.add(insertAt, h);
            }
            for (HoistEntry h : ordered) {
                HirExpr rhs =
                        replaceFirstOccurrences(h.origExpr(), activeReplacements, h.origExpr());
                out.add(
                        new HirExpr.Def(
                                h.var().name(),
                                new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1),
                                h.var(),
                                rhs,
                                rhs.meta().withWideningRank(-1)));
                activeReplacements.put(h.origExpr(), h.var());
            }
        }
    }

    private static HirExpr replaceFirstOccurrences(
            HirExpr expr, Map<HirExpr, HirVar> map, HirExpr skipRoot) {
        if (expr == null || map.isEmpty() || expr instanceof HirExpr.Literally) {
            return expr;
        }
        if (expr != skipRoot) {
            HirVar replacement = map.get(expr);
            if (replacement != null) {
                return new HirExpr.VarRead(replacement, expr.meta());
            }
        }
        return HirRewriter.rewriteChildren(
                expr, child -> replaceFirstOccurrences(child, map, null));
    }

    static MaterializeResult materializeWithPrefix(
            HirExpr extracted,
            ExprMeta wantMeta,
            List<SubExpr> obligations,
            int ownerMethodId,
            AeGraphState state,
            int[] nextVarId) {
        if (obligations.isEmpty()) {
            return new MaterializeResult(extracted, true, List.of());
        }
        List<SubExpr> ordered = new ArrayList<>(obligations);
        ordered.sort(Comparator.comparingInt(SubExpr::seqOrder));

        boolean[] satisfiedByCse = new boolean[ordered.size()];
        boolean[] presentInExtracted = new boolean[ordered.size()];
        int maxDroppedSeq = -1;
        List<SubExpr> remainingPresent = new ArrayList<>(ordered.size());

        for (int i = 0; i < ordered.size(); i++) {
            SubExpr sub = ordered.get(i);
            if (sub.boundVar() == null && sub.valId() >= 0) {
                AeGraphState.CseCandidate cand = state.cseCandidateFor(sub.valId());
                if (cand != null
                        && cand.cseVar != null
                        && readsAnyVar(extracted, Set.of(cand.cseVar.id()))) {
                    satisfiedByCse[i] = true;
                    continue;
                }
            }
            if (sub.boundVar() == null && containsIdenticalExpr(extracted, sub.expr())) {
                presentInExtracted[i] = true;
                remainingPresent.add(sub);
                continue;
            }
            if (sub.seqOrder() > maxDroppedSeq) {
                maxDroppedSeq = sub.seqOrder();
            }
        }

        if (maxDroppedSeq < 0) {
            return new MaterializeResult(
                    extracted, remainingPresent.isEmpty(), List.copyOf(remainingPresent));
        }

        List<HirExpr> prefixStmts = new ArrayList<>(ordered.size() + 1);
        List<HirVar> declaredVars = new ArrayList<>(ordered.size());
        IdentityHashMap<HirExpr, HirVar> spillReplacements = new IdentityHashMap<>();
        List<SubExpr> newObligations = new ArrayList<>(ordered.size());

        for (int i = 0; i < ordered.size(); i++) {
            SubExpr sub = ordered.get(i);
            if (satisfiedByCse[i]) {
                continue;
            }
            if (presentInExtracted[i]) {
                newObligations.add(sub);
                if (sub.seqOrder() < maxDroppedSeq) {
                    HirVar spillVar =
                            new HirVar(
                                            nextVarId[0]++,
                                            HirVar.CSE_TEMP_PREFIX + (state.nextCseIndex++),
                                            VariableKind.DEFINITION,
                                            ownerMethodId,
                                            sub.expr().meta().kind(),
                                            false,
                                            true,
                                            false,
                                            true)
                                    .withFlagSet(sub.expr().meta().flagSet());
                    declaredVars.add(spillVar);
                    prefixStmts.add(
                            new HirExpr.Def(
                                    spillVar.name(),
                                    new LoweringTargets.DefTarget(
                                            LoweringTargets.DefKind.LEXICAL, -1),
                                    spillVar,
                                    sub.expr(),
                                    sub.expr().meta().withWideningRank(-1)));
                    spillReplacements.put(sub.expr(), spillVar);
                }
            } else if (sub.boundVar() != null) {
                HirVar bv = sub.boundVar();
                declaredVars.add(bv);
                prefixStmts.add(
                        new HirExpr.Def(
                                bv.name(),
                                new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1),
                                bv,
                                sub.expr(),
                                sub.expr().meta().withWideningRank(-1)));
                newObligations.add(sub);
            } else {
                HirVar discardVar =
                        new HirVar(
                                nextVarId[0]++,
                                "_",
                                VariableKind.DEFINITION,
                                ownerMethodId,
                                sub.expr().meta().kind(),
                                false,
                                false,
                                false,
                                true);
                declaredVars.add(discardVar);
                prefixStmts.add(
                        new HirExpr.Def(
                                "_",
                                new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1),
                                discardVar,
                                sub.expr(),
                                sub.expr().meta().withWideningRank(-1)));
                newObligations.add(sub);
            }
        }

        HirExpr tail =
                spillReplacements.isEmpty()
                        ? extracted
                        : replaceFirstOccurrences(extracted, spillReplacements, null);
        prefixStmts.add(tail);
        SourceSpan leftSpan =
                wantMeta.span() != SourceSpan.UNKNOWN
                        ? wantMeta.span()
                        : ordered.get(0).expr().meta().span();
        ExprMeta blockMeta =
                tail.meta()
                        .withWideningRank(-1)
                        .withSpanAndInlineSite(leftSpan, wantMeta.inlineSite());
        HirExpr block =
                new HirExpr.Block(
                        List.copyOf(prefixStmts),
                        false,
                        new String[0],
                        List.copyOf(declaredVars),
                        -1,
                        blockMeta);
        return new MaterializeResult(block, false, List.copyOf(newObligations));
    }

    private static boolean containsIdenticalExpr(HirExpr haystack, HirExpr needle) {
        if (haystack == null || needle == null) {
            return false;
        }
        if (haystack == needle) {
            return true;
        }
        if (haystack instanceof HirExpr.Literally) {
            return false;
        }
        boolean[] found = {false};
        haystack.forEachChild(child -> {
            if (!found[0] && containsIdenticalExpr(child, needle)) {
                found[0] = true;
            }
        });
        return found[0];
    }

    // ---------------------------------------------------------------- predicates & helpers

    private static boolean isStrictDescendant(HirExpr needle, HirExpr haystack) {
        if (haystack == null || needle == haystack || haystack instanceof HirExpr.Literally) {
            return false;
        }
        boolean[] found = {false};
        haystack.forEachChild(child -> {
            if (!found[0] && (child == needle || isStrictDescendant(needle, child))) {
                found[0] = true;
            }
        });
        return found[0];
    }

    static boolean isWorthCse(HirExpr expr) {
        return !(expr instanceof HirExpr.Const
                || expr instanceof HirExpr.EnumConstRef
                || expr instanceof HirExpr.VarRead
                || expr instanceof HirExpr.ThisRef);
    }

    static boolean isCseReturnable(ExprMeta meta) {
        return meta.kind().isPrimitive() || meta.stringType() || meta.valueIdentity();
    }

    static boolean containsNarrow(HirExpr expr) {
        if (expr == null) return false;
        if (HirMatchers.asNarrow(expr) != null) return true;
        boolean[] found = {false};
        expr.forEachChild(c -> {
            if (!found[0] && containsNarrow(c)) found[0] = true;
        });
        return found[0];
    }

    static void applySubtreeWriteBarriers(HirExpr expr, HirEffectAnalysis fx, AeGraphState state) {
        if (expr == null) return;
        IrEffect eff = fx.shallowEffectOf(expr);
        if (eff.kind() == IrEffect.Kind.WRITE || eff.kind() == IrEffect.Kind.IMPURE) {
            state.applyMemoryBarrier(eff);
        }
        expr.forEachChild(child -> applySubtreeWriteBarriers(child, fx, state));
    }

    static boolean isCommutativeBabbleCall(HirExpr.Call c, HirModule module) {
        if (c.meta().isCommutative()) return true;
        if (!(c.target() instanceof HirCallTarget.DirectBabble db)) {
            return false;
        }
        if (db.externalTarget() != null
                && db.externalTarget().effects().has(org.babblelang.effects.Effect.COMMUTATIVE)) {
            return true;
        }
        if (db.targetFunctionId() >= 0) {
            HirFunction fn = module.function(db.targetFunctionId());
            if (fn != null && fn.effects().has(org.babblelang.effects.Effect.COMMUTATIVE)) {
                return true;
            }
        }
        return false;
    }

    static int[] toIntArray(List<Integer> list) {
        int[] out = new int[list.size()];
        for (int i = 0; i < list.size(); i++) {
            out[i] = list.get(i);
        }
        return out;
    }
}
