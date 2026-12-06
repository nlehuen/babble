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

    final Map<String, HirExpr.Narrow> narrowTemplates = new HashMap<>();
    final Map<Integer, HirExpr.EnumConstRef> enumConstExprs = new HashMap<>();
    final Set<Integer> stringClasses = new HashSet<>();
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
        scopeStack.push(
                new ScopeFrame(sharedEpoch, impureEpoch, new HashSet<>(), new ArrayList<>()));
    }

    ScopeFrame exitScope() {
        ScopeFrame popped = scopeStack.pop();
        sharedEpoch = popped.savedSharedEpoch();
        impureEpoch = popped.savedImpureEpoch();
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
        Integer existing = varToValId.get(var.id());
        if (existing != null) {
            int root = graph.find(existing);
            if (meta != null && meta.bounds() != null) {
                graph.recordBounds(root, meta.bounds());
            }
            if (meta != null && meta.stringType()) {
                stringClasses.add(root);
            }
            return root;
        }
        int ep = varEpoch(var.id());
        boolean isString = meta != null && meta.stringType();
        int id =
                graph.addOpaque(
                        "v#" + var.id() + "@" + ep,
                        var.primitiveKind(),
                        true,
                        false,
                        var.primitiveKind().isPrimitive() || isString,
                        meta != null ? meta.bounds() : null);
        varToValId.put(var.id(), id);
        valIdToVar.putIfAbsent(id, new VarBinding(var, ep, var.primitiveKind()));
        if (isString) {
            stringClasses.add(id);
        }
        return id;
    }

    void bindVarToVal(HirVar var, int rawValId) {
        int valId = graph.find(rawValId);
        int ep = nextVarEpoch++;
        varEpoch.put(var.id(), ep);
        scopeStack.peek().modifiedVars().add(var.id());
        varToValId.put(var.id(), valId);
        VarBinding cur = valIdToVar.get(valId);
        if (cur == null || !isBindingLive(cur)) {
            valIdToVar.put(valId, new VarBinding(var, ep, var.primitiveKind()));
        }
    }

    /**
     * Aliases {@code var} to {@code targetValId} inside the current child scope without bumping its
     * variable epoch (used by {@code BIP057-D5} scoped branch equality {@code if a == b}).
     */
    void aliasVarInBranchScope(HirVar var, int rawTargetValId) {
        int target = graph.find(rawTargetValId);
        varToValId.put(var.id(), target);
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

    boolean isStringClass(int rawValId) {
        int id = graph.find(rawValId);
        if (stringClasses.contains(id)) {
            return true;
        }
        ENode c = graph.constantOf(id);
        return c != null && c.literal() instanceof String;
    }
}
