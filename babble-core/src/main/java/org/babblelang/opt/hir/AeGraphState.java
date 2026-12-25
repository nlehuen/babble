package org.babblelang.opt.hir;

import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.egraph.AeGraph;
import org.babblelang.ir.egraph.AlgebraicRules;
import org.babblelang.ir.egraph.ENode;
import org.babblelang.ir.egraph.ScopedHashMap;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.ir.hir.IrEffect;
import org.babblelang.opt.HirEffectAnalysis;
import org.babblelang.opt.HirRewriter;

/**
 * Lexical-dominator scoped state for {@link HirAeGraphPass} backed by {@link AeGraph} and {@link
 * ScopedHashMap} ({@code BIP057-D1}, {@code BIP057-D6}).
 *
 * <p>Replaces per-scope map copying and ad-hoc side tables ({@code boxedOrigins}, {@code
 * unboxedOrigins}, {@code unaryCallOrigins}, {@code knownFields}, {@code knownJavaFields}) with
 * {@code O(1)} {@link #enterScope()} and {@code O(delta)} {@link #exitScope()} rollback.
 */
final class AeGraphState {
    /** A dominating variable binding for an e-class, valid only while {@code epoch} matches. */
    record VarBinding(HirVar var, int epoch, PrimitiveKind kind) {}

    /** Effects accumulated inside a lexical scope, returned by {@link #exitScope()}. */
    record ScopeFrame(
            int savedSharedEpoch,
            int savedImpureEpoch,
            Set<Integer> modifiedVars,
            List<IrEffect> writeBarriers) {}

    /** A dominating non-leaf expression eligible for lazy {@code $cseN} materialization. */
    static final class CseCandidate {
        final int valId;
        final HirExpr expr;
        final AeGraphExtractor.StmtScope scope;
        final int stmtIndex;
        final IrEffect effect;
        HirVar cseVar;

        CseCandidate(
                int valId,
                HirExpr expr,
                AeGraphExtractor.StmtScope scope,
                int stmtIndex,
                IrEffect effect) {
            this.valId = valId;
            this.expr = expr;
            this.scope = scope;
            this.stmtIndex = stmtIndex;
            this.effect = effect;
        }
    }

    final AeGraph graph;
    int nextVarEpoch = 1;
    int nextMemEpoch = 1;
    int nextCseIndex = 0;

    private final ScopedHashMap<Integer, Integer> varEpoch = new ScopedHashMap<>();
    private final ScopedHashMap<Integer, Integer> varToValId = new ScopedHashMap<>();
    private final ScopedHashMap<Integer, VarBinding> valIdToVar = new ScopedHashMap<>();
    private final ScopedHashMap<Integer, HirExpr.ThisRef> valIdToThis = new ScopedHashMap<>();
    private final ScopedHashMap<Integer, HirExpr.NameRead> valIdToName = new ScopedHashMap<>();
    private final ScopedHashMap<Integer, CseCandidate> cseCandidates = new ScopedHashMap<>();
    private final ScopedHashMap<Integer, Integer> uniqueEpochs = new ScopedHashMap<>();
    private int sharedEpoch = 0;
    private int impureEpoch = 0;
    private final Deque<ScopeFrame> scopeStack = new ArrayDeque<>();

    /** Per-function monotone HIR templates for reconstructing CALL / NARROW / EnumConstRef. */
    final Map<String, HirExpr> callTemplates = new HashMap<>();

    final Map<String, org.babblelang.ir.hir.AnnotationOp.Narrow> narrowTemplates = new HashMap<>();
    final Map<Integer, HirExpr.EnumConstRef> enumConstExprs = new HashMap<>();
    private final ScopedHashMap<Integer, Boolean> stringClasses = new ScopedHashMap<>();
    private final Map<Field, String> javaFieldSymbols = new HashMap<>();

    AeGraphState(int maxNodes) {
        this.graph =
                new AeGraph(
                        AlgebraicRules.aeGraphRules(),
                        maxNodes,
                        AeGraph.DEFAULT_MAX_ECLASS_ENODES,
                        AeGraph.DEFAULT_MAX_REWRITE_DEPTH);
        this.scopeStack.push(new ScopeFrame(0, 0, new HashSet<>(), new ArrayList<>()));
    }

    // ---------------------------------------------------------------- lexical scopes

    void enterScope() {
        graph.enterScope();
        varEpoch.enterScope();
        varToValId.enterScope();
        valIdToVar.enterScope();
        valIdToThis.enterScope();
        valIdToName.enterScope();
        cseCandidates.enterScope();
        uniqueEpochs.enterScope();
        stringClasses.enterScope();
        scopeStack.push(
                new ScopeFrame(sharedEpoch, impureEpoch, new HashSet<>(), new ArrayList<>()));
    }

    ScopeFrame exitScope() {
        ScopeFrame popped = scopeStack.pop();
        sharedEpoch = popped.savedSharedEpoch();
        impureEpoch = popped.savedImpureEpoch();
        stringClasses.exitScope();
        uniqueEpochs.exitScope();
        cseCandidates.exitScope();
        valIdToName.exitScope();
        valIdToThis.exitScope();
        valIdToVar.exitScope();
        varToValId.exitScope();
        varEpoch.exitScope();
        graph.exitScope();
        return popped;
    }

    /** Absorbs variable modifications and memory write barriers from an exited child scope. */
    void absorbBranchEffects(ScopeFrame child) {
        bumpVars(child.modifiedVars());
        for (IrEffect barrier : child.writeBarriers()) {
            applyMemoryBarrier(barrier);
        }
    }

    // ---------------------------------------------------------------- variable epochs & bindings

    int varEpoch(int varId) {
        return varEpoch.getOrDefault(varId, 0);
    }

    int lookupVarValId(HirVar var, ExprMeta meta) {
        return lookupVarValId(var, meta, true);
    }

    int lookupVarValId(HirVar var, ExprMeta meta, boolean trustMeta) {
        boolean sameKind = meta != null && meta.kind() == var.primitiveKind();
        boolean isNonNull =
                var.primitiveKind().isPrimitive()
                        || (trustMeta && sameKind && (meta.stringType() || meta.nonNull()));
        Integer existing = varToValId.get(var.id());
        if (existing != null) {
            int root = graph.find(existing);
            if (trustMeta && sameKind && meta.bounds() != null) {
                graph.recordBounds(root, meta.bounds());
            }
            if (isNonNull) {
                graph.markNonNull(root);
            }
            if (trustMeta && sameKind && meta.stringType()) {
                markStringClass(root);
            }
            return root;
        }
        int ep = varEpoch(var.id());
        boolean isString = trustMeta && sameKind && meta.stringType();
        int id =
                graph.addOpaque(
                        "v#" + var.id() + "@" + ep,
                        var.primitiveKind(),
                        true,
                        isNonNull,
                        (var.primitiveKind().isPrimitive()
                                        && var.primitiveKind() != PrimitiveKind.FLOAT
                                        && var.primitiveKind() != PrimitiveKind.DOUBLE)
                                || isString,
                        trustMeta && sameKind ? meta.bounds() : null);
        varToValId.put(var.id(), id);
        valIdToVar.putIfAbsent(id, new VarBinding(var, ep, var.primitiveKind()));
        if (isString) {
            markStringClass(id);
        }
        return id;
    }

    /**
     * Updates {@code var -> valId} for subsequent reads in left-to-right order without exposing
     * {@code valId -> var} to sibling operands of an enclosing expression until statement
     * completion ({@link #promoteCompletedVarBinding}).
     */
    int bindVarToVal(HirVar var, int rawValId) {
        int valId = graph.find(rawValId);
        int ep = nextVarEpoch++;
        varEpoch.put(var.id(), ep);
        scopeStack.peek().modifiedVars().add(var.id());
        varToValId.put(var.id(), valId);
        return ep;
    }

    /**
     * Publishes {@code valId -> var} and marks {@code valId} droppable once a top-level {@code Def}
     * or {@code VarAssign} statement has completely finished executing.
     */
    void promoteCompletedVarBinding(HirVar var, int epoch, int rawValId) {
        if (varEpoch(var.id()) != epoch) {
            return;
        }
        int valId = graph.find(rawValId);
        VarBinding cur = valIdToVar.get(valId);
        if (cur == null || !isBindingLive(cur)) {
            valIdToVar.put(valId, new VarBinding(var, epoch, var.primitiveKind()));
        }
        graph.markDroppableInScope(valId);
    }

    /**
     * Aliases {@code var} to {@code targetValId} inside the current child scope without bumping its
     * variable epoch (used by {@code BIP057-D5} scoped branch equality {@code if a == b}).
     */
    void aliasVarInBranchScope(HirVar var, int rawTargetValId) {
        int target = graph.find(rawTargetValId);
        varToValId.put(var.id(), target);
    }

    /**
     * Propagates scoped path-sensitive equality facts ({@code BIP057-D5}) from an {@code if}
     * condition into the active {@code then} ({@code truthy = true}) or {@code else} ({@code truthy
     * = false}) child scope. Strictly restricted to exact discrete primitive locals ({@code
     * byte}/{@code short}/{@code int}/{@code long}/{@code bool}/{@code char}) and guaranteed {@code
     * string} locals — never {@code float}/{@code double} (signed zero {@code -0.0 == +0.0}),
     * arbitrary {@code any} objects, or captured/mutable-cell locals.
     */
    void applyBranchEqualities(HirExpr cond, int condValId, boolean truthy, HirEffectAnalysis fx) {
        List<int[]> eqPairs = new ArrayList<>(2);
        collectBranchEqualities(cond, condValId, truthy, fx, eqPairs);
        if (eqPairs.isEmpty()) {
            return;
        }
        // Two passes: constant equalities first so `if a == b and a == 5` propagates 5 to both.
        for (int[] pair : eqPairs) {
            applyOneBranchEquality(pair[0], pair[1], true);
        }
        for (int[] pair : eqPairs) {
            applyOneBranchEquality(pair[0], pair[1], false);
        }
    }

    private void collectBranchEqualities(
            HirExpr raw, int valId, boolean truthy, HirEffectAnalysis fx, List<int[]> out) {
        HirExpr expr = HirRewriter.unwrapTransparent(raw);
        if (expr instanceof HirExpr.Unary u
                && u.op() == HirExpr.UnaryOp.NOT
                && u.operand().meta().kind() == PrimitiveKind.BOOL) {
            collectBranchEqualities(u.operand(), -1, !truthy, fx, out);
            return;
        }
        if (truthy
                && expr instanceof HirExpr.Logic l
                && l.op() == HirExpr.LogicOp.AND
                && fx.effectOf(l.left()).isPureFloatable()
                && fx.effectOf(l.right()).isPureFloatable()) {
            collectBranchEqualities(l.left(), -1, true, fx, out);
            collectBranchEqualities(l.right(), -1, true, fx, out);
            return;
        }
        if (!truthy
                && expr instanceof HirExpr.Logic l
                && l.op() == HirExpr.LogicOp.OR
                && fx.effectOf(l.left()).isPureFloatable()
                && fx.effectOf(l.right()).isPureFloatable()) {
            collectBranchEqualities(l.left(), -1, false, fx, out);
            collectBranchEqualities(l.right(), -1, false, fx, out);
            return;
        }
        if (expr instanceof HirExpr.Binary b
                && ((truthy && b.op() == HirExpr.BinaryOp.EQ)
                        || (!truthy && b.op() == HirExpr.BinaryOp.NEQ))) {
            int lId = branchOperandValId(b.left());
            int rId = branchOperandValId(b.right());
            if (lId >= 0 && rId >= 0) {
                out.add(new int[] {lId, rId});
            }
            return;
        }
        int cid = valId;
        if (cid < 0
                && expr instanceof HirExpr.VarRead vr
                && vr.meta().kind() == PrimitiveKind.BOOL
                && !vr.var().isCaptured()
                && !vr.var().cell()) {
            Integer bound = varToValId.get(vr.var().id());
            cid = bound != null ? graph.find(bound) : valIdOfCseVar(vr.var().id());
        }
        if (cid >= 0) {
            ENode.Op wantOp = truthy ? ENode.Op.EQ : ENode.Op.NEQ;
            for (ENode n : graph.nodesIn(cid)) {
                if (n.op() == wantOp && n.arity() == 2) {
                    out.add(new int[] {graph.find(n.child(0)), graph.find(n.child(1))});
                }
            }
        }
    }

    private int branchOperandValId(HirExpr raw) {
        HirExpr e = HirRewriter.unwrapTransparent(raw);
        if (e.meta().wideningRank() >= 0 || e.meta().checkedType() != null) {
            return -1;
        }
        PrimitiveKind k = e.meta().kind();
        if (!isExactBranchKind(k, e.meta().stringType())) {
            return -1;
        }
        if (isEligibleBranchEqVar(e)) {
            HirExpr.VarRead vr = (HirExpr.VarRead) e;
            return lookupVarValId(vr.var(), vr.meta());
        }
        if (isEligibleBranchEqConst(e, k)) {
            HirExpr.Const c = (HirExpr.Const) e;
            return graph.addConst(c.value(), k);
        }
        return -1;
    }

    private void applyOneBranchEquality(int rawL, int rawR, boolean constPass) {
        int lId = graph.find(rawL);
        int rId = graph.find(rawR);
        if (lId == rId) {
            return;
        }
        PrimitiveKind k = inferExactBranchKind(lId);
        if (k == null || k != inferExactBranchKind(rId)) {
            return;
        }
        if (k == PrimitiveKind.NONE && !(isStringClass(lId) && isStringClass(rId))) {
            return;
        }
        ENode lc = graph.constantOf(lId);
        ENode rc = graph.constantOf(rId);
        VarBinding lb = dominatingEligibleBranchVar(lId, k);
        VarBinding rb = dominatingEligibleBranchVar(rId, k);
        if (constPass) {
            if (lb != null && rc != null && (k.isPrimitive() || rc.literal() instanceof String)) {
                aliasVarInBranchScope(lb.var(), rId);
            } else if (rb != null
                    && lc != null
                    && (k.isPrimitive() || lc.literal() instanceof String)) {
                aliasVarInBranchScope(rb.var(), lId);
            }
            return;
        }
        if (lb != null && rb != null && lb.var().id() != rb.var().id()) {
            int curL = graph.find(varToValId.getOrDefault(lb.var().id(), lId));
            int curR = graph.find(varToValId.getOrDefault(rb.var().id(), rId));
            if (curL == curR) {
                return;
            }
            boolean lConst = graph.constantOf(curL) != null;
            boolean rConst = graph.constantOf(curR) != null;
            if (lConst && !rConst) {
                aliasVarInBranchScope(rb.var(), curL);
            } else if (rConst && !lConst) {
                aliasVarInBranchScope(lb.var(), curR);
            } else if (curL < curR) {
                aliasVarInBranchScope(rb.var(), curL);
            } else {
                aliasVarInBranchScope(lb.var(), curR);
            }
        }
    }

    private VarBinding dominatingEligibleBranchVar(int id, PrimitiveKind kind) {
        VarBinding vb = dominatingVarFor(id, kind);
        if (vb != null
                && !vb.var().isCaptured()
                && !vb.var().cell()
                && (!vb.var().mayBeUndefined() || vb.var().definitelyDefined())) {
            return vb;
        }
        return null;
    }

    private PrimitiveKind inferExactBranchKind(int id) {
        ENode c = graph.constantOf(id);
        if (c != null) {
            return isExactBranchKind(c.kind(), c.literal() instanceof String) ? c.kind() : null;
        }
        for (ENode n : graph.nodesIn(id)) {
            if (isExactBranchKind(n.kind(), isStringClass(id))) {
                return n.kind();
            }
        }
        return null;
    }

    private static boolean isExactBranchKind(PrimitiveKind k, boolean isString) {
        return k == PrimitiveKind.BYTE
                || k == PrimitiveKind.SHORT
                || k == PrimitiveKind.INT
                || k == PrimitiveKind.LONG
                || k == PrimitiveKind.BOOL
                || k == PrimitiveKind.CHAR
                || (k == PrimitiveKind.NONE && isString);
    }

    private static boolean isEligibleBranchEqVar(HirExpr e) {
        return e instanceof HirExpr.VarRead vr
                && !vr.var().isCaptured()
                && !vr.var().cell()
                && (!vr.var().mayBeUndefined() || vr.var().definitelyDefined())
                && vr.meta().kind() == vr.var().primitiveKind();
    }

    private static boolean isEligibleBranchEqConst(HirExpr e, PrimitiveKind kind) {
        return e instanceof HirExpr.Const c && (kind.isPrimitive() || c.value() instanceof String);
    }

    void bumpVar(int varId) {
        varEpoch.put(varId, nextVarEpoch++);
        varToValId.remove(varId);
        scopeStack.peek().modifiedVars().add(varId);
    }

    void bumpVars(Set<Integer> varIds) {
        for (int id : varIds) {
            bumpVar(id);
        }
    }

    boolean isBindingLive(VarBinding binding) {
        return binding != null && varEpoch(binding.var().id()) == binding.epoch();
    }

    VarBinding dominatingVarFor(int rawValId, PrimitiveKind wantKind) {
        VarBinding b = valIdToVar.get(graph.find(rawValId));
        if (b != null && b.kind() == wantKind && isBindingLive(b)) {
            return b;
        }
        return null;
    }

    void registerThisRef(int rawValId, HirExpr.ThisRef thisRef) {
        valIdToThis.putIfAbsent(graph.find(rawValId), thisRef);
    }

    HirExpr.ThisRef dominatingThisFor(int rawValId) {
        return valIdToThis.get(graph.find(rawValId));
    }

    void registerFinalNameRead(int rawValId, HirExpr.NameRead nr) {
        valIdToName.putIfAbsent(graph.find(rawValId), nr);
    }

    HirExpr.NameRead dominatingNameFor(int rawValId, PrimitiveKind wantKind, boolean wantString) {
        HirExpr.NameRead nr = valIdToName.get(graph.find(rawValId));
        if (nr != null && nr.meta().kind() == wantKind && (!wantString || nr.meta().stringType())) {
            return nr;
        }
        return null;
    }

    // ---------------------------------------------------------------- CSE candidates

    CseCandidate cseCandidateFor(int rawValId) {
        return cseCandidates.get(graph.find(rawValId));
    }

    void registerCseCandidate(CseCandidate cand) {
        cseCandidates.putIfAbsent(graph.find(cand.valId), cand);
    }

    int valIdOfCseVar(int varId) {
        for (CseCandidate c : cseCandidates.valuesSnapshot()) {
            if (c.cseVar != null && c.cseVar.id() == varId) {
                return graph.find(c.valId);
            }
        }
        return -1;
    }

    /** Removes all CSE candidates bound to a finalized {@link AeGraphExtractor.StmtScope}. */
    void removeCseCandidatesForScope(AeGraphExtractor.StmtScope scope) {
        cseCandidates.removeValuesIf(c -> c.scope == scope);
    }

    // ---------------------------------------------------------------- memory epochs

    void applyMemoryBarrier(IrEffect effect) {
        if (effect == null
                || effect.kind() == IrEffect.Kind.PURE
                || effect.kind() == IrEffect.Kind.READ) {
            return;
        }
        if (effect.kind() == IrEffect.Kind.WRITE
                && (effect.alias() instanceof IrEffect.AliasClass.None
                        || effect.alias() instanceof IrEffect.AliasClass.Frozen)) {
            return;
        }
        scopeStack.peek().writeBarriers().add(effect);
        if (effect.kind() == IrEffect.Kind.IMPURE) {
            sharedEpoch = nextMemEpoch++;
            for (Integer idx : uniqueEpochs.keysSnapshot()) {
                uniqueEpochs.put(idx, nextMemEpoch++);
            }
            impureEpoch = nextMemEpoch++;
        } else if (effect.alias() instanceof IrEffect.AliasClass.Shared) {
            sharedEpoch = nextMemEpoch++;
        } else if (effect.alias() instanceof IrEffect.AliasClass.UniqueParam u) {
            uniqueEpochs.put(u.paramIndex(), nextMemEpoch++);
        }
    }

    int effectiveMemEpochFor(IrEffect.AliasClass alias) {
        if (alias instanceof IrEffect.AliasClass.Frozen
                || alias instanceof IrEffect.AliasClass.None) {
            return 0;
        }
        if (alias instanceof IrEffect.AliasClass.UniqueParam u) {
            int ue = uniqueEpochs.getOrDefault(u.paramIndex(), 0);
            return Math.max(ue, impureEpoch);
        }
        return Math.max(sharedEpoch, impureEpoch);
    }

    // ---------------------------------------------------------------- symbol keys

    String javaFieldSymbol(Field field) {
        return javaFieldSymbols.computeIfAbsent(field, f -> "jf#" + javaFieldSymbols.size());
    }

    static String babbleFieldSymbol(
            int classId, String externalClassJvmName, int memberIndex, String memberName) {
        if (classId >= 0 && memberIndex >= 0) {
            return "f#" + classId + "#" + memberIndex;
        }
        return "ef#" + externalClassJvmName + "#" + memberName;
    }

    void markStringClass(int rawValId) {
        stringClasses.put(graph.find(rawValId), Boolean.TRUE);
    }

    boolean isStringClass(int rawValId) {
        int id = graph.find(rawValId);
        if (Boolean.TRUE.equals(stringClasses.get(id))) {
            return true;
        }
        ENode c = graph.constantOf(id);
        return c != null && c.literal() instanceof String;
    }
}
