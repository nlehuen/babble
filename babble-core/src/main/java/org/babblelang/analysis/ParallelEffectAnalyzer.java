package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.AliasHeap.RootSummary;
import org.babblelang.analysis.AliasHeap.ValueRef;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.TypedExpr;

/**
 * AST-free {@code @THREADSAFE} and structured parallelism effect verification ({@code BIP043},
 * matching the Lean 4 DRF proofs in {@code formal/BabbleFormal/ParallelDRF.lean}).
 */
final class ParallelEffectAnalyzer {
    private ParallelEffectAnalyzer() {}

    /** Per-branch DRF tracking state active while evaluating a {@code parallel} branch. */
    static final class BranchContext {
        final Set<Object> outerBindings;
        final Map<Object, ValueRef> outerEnv;
        final Map<Object, Capability> outerCaps;
        final Map<Object, String> readOuterNames = new LinkedHashMap<>();
        final Map<Object, Type> readOuterTypes = new HashMap<>();
        final Map<Object, Capability> readOuterCaps = new HashMap<>();
        final Map<Object, String> mutatedOuterNames = new LinkedHashMap<>();
        final BranchContext parent;

        BranchContext(
                Set<Object> outerBindings,
                Map<Object, ValueRef> outerEnv,
                Map<Object, Capability> outerCaps,
                BranchContext parent) {
            this.outerBindings = outerBindings;
            this.outerEnv = outerEnv;
            this.outerCaps = outerCaps;
            this.parent = parent;
        }

        boolean isOuter(Object binding) {
            return binding != null
                    && (outerBindings.contains(binding)
                            || (parent != null && parent.isOuter(binding)));
        }

        Capability outerCap(Object binding, Capability fallback) {
            Capability c = outerCaps.get(binding);
            if (c != null) {
                return c;
            }
            return parent != null ? parent.outerCap(binding, fallback) : fallback;
        }
    }

    private static boolean isCallableTypeThreadsafe(CoreEffectAnalyzer w, Type type) {
        if (type instanceof Type.Function fn) {
            int cid = w.tree.typingFacts().functionLiteralId(fn);
            if (cid > 0) {
                EffectChecker.CallableSummary cs = w.ec.summaries.get(cid);
                if (cs != null) {
                    return cs.effects().isThreadsafe();
                }
            }
            return fn.effects().isThreadsafe();
        }
        if (type instanceof Type.Overloaded ov) {
            for (Type.Function alt : ov.alternatives()) {
                if (!isCallableTypeThreadsafe(w, alt)) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    /**
     * Checks an outer variable capture inside a callable body (or {@code parallel} branch) for
     * thread-safety ({@code BIP043-I3}, {@code BIP043-I4}).
     */
    static void onOuterRead(
            CoreEffectAnalyzer w,
            BindingId decl,
            BindingInfo info,
            Type declType,
            Capability refCap,
            TypedExpr.VarRef ref) {
        if (decl == null || w.isCapturedClassDef(decl)) {
            return;
        }
        BranchContext br = w.state.activeParallelBranch;
        if (br != null && br.isOuter(decl)) {
            onBranchOuterRead(w, br, decl, info, declType, refCap, ref);
            return;
        }
        if (info != null && info.isReassigned()) {
            w.accum.markNonThreadsafe("captures mutable variable '" + ref.name() + "'");
            return;
        }
        int boundCid = w.tree.boundCallableId(decl);
        if (boundCid > 0) {
            EffectChecker.CallableSummary cs = w.ec.summaries.get(boundCid);
            if (cs != null && !cs.effects().isThreadsafe()) {
                w.accum.markNonThreadsafe("captures non-threadsafe callable '" + ref.name() + "'");
            }
            return;
        }
        if (declType instanceof Type.Function || declType instanceof Type.Overloaded) {
            if (!isCallableTypeThreadsafe(w, declType)) {
                w.accum.markNonThreadsafe("captures non-threadsafe callable '" + ref.name() + "'");
            }
            return;
        }
        if (declType != null && declType != Type.ERROR && !w.ec.host.isQualSync(declType, refCap)) {
            w.accum.markNonThreadsafe("captures non-Sync variable '" + ref.name() + "'");
        }
    }

    /**
     * Called on every owned-scope local read when inside an active {@code parallel} branch so reads
     * of outer enclosing-scope locals are tracked for scoped borrowing and disjointness.
     */
    static void onLocalRead(
            CoreEffectAnalyzer w,
            BindingId decl,
            BindingInfo info,
            Type declType,
            Capability refCap,
            TypedExpr.VarRef ref) {
        BranchContext br = w.state.activeParallelBranch;
        if (br == null || !br.isOuter(decl)) {
            return;
        }
        onBranchOuterRead(w, br, decl, info, declType, refCap, ref);
    }

    private static String bindingName(BranchContext br, Object key) {
        for (BranchContext cur = br; cur != null; cur = cur.parent) {
            String name = cur.readOuterNames.get(key);
            if (name != null) {
                return name;
            }
        }
        if (key instanceof BindingId b) {
            return b.name();
        }
        return key.toString();
    }

    /** Called on owned-scope local assignment when inside an active {@code parallel} branch. */
    static void onLocalAssign(CoreEffectAnalyzer w, BindingId decl, String name) {
        BranchContext br = w.state.activeParallelBranch;
        if (br != null && br.isOuter(decl)) {
            w.accum.markNonThreadsafe("writes outer variable '" + name + "'");
            for (BranchContext cur = br; cur != null; cur = cur.parent) {
                if (cur.outerBindings.contains(decl)) {
                    cur.mutatedOuterNames.putIfAbsent(decl, name);
                }
            }
        }
    }

    /**
     * Called when mutating a heap target inside an active {@code parallel} branch: mutating an
     * unmoved outer binding that is not {@code Sync} violates DRF unless transferred via {@code
     * move(...)}.
     */
    static void onBranchTargetMutation(
            EffectFlowState state,
            ValueRef target,
            EffectSet callEffects,
            EffectDiagnosticPort port) {
        BranchContext br = state.activeParallelBranch;
        if (br == null || target == null || target.isEmpty() || target.moved()) {
            return;
        }
        if (callEffects != null && callEffects.isThreadsafe()) {
            return;
        }
        if (state.flow.heap.owners(target.nodes(), false).hasThis()) {
            state.accum.markNonThreadsafe("mutates 'this' inside parallel branch");
            return;
        }
        Object src = target.sourceBinding();
        if (src != null && br.isOuter(src)) {
            ValueRef curRef = state.flow.env.get(src);
            if (curRef == null || !curRef.moved()) {
                String lbl = bindingName(br, src);
                for (BranchContext cur = br; cur != null; cur = cur.parent) {
                    if (cur.outerBindings.contains(src)) {
                        cur.mutatedOuterNames.putIfAbsent(src, lbl);
                    }
                }
                state.accum.markNonThreadsafe("mutates outer variable '" + lbl + "' without move");
            }
            return;
        }
        // Check if any target heap node belongs to an unmoved outer binding in any enclosing
        // parallel branch.
        for (BranchContext cur = br; cur != null; cur = cur.parent) {
            for (Map.Entry<Object, ValueRef> entry : cur.outerEnv.entrySet()) {
                Object outerKey = entry.getKey();
                ValueRef outerRef = entry.getValue();
                if (outerRef == null || outerRef.isEmpty() || outerRef.moved()) {
                    continue;
                }
                ValueRef live = state.flow.env.get(outerKey);
                if (live != null && live.moved()) {
                    continue;
                }
                if (state.flow.heap.mayAlias(outerRef, target)) {
                    String lbl = bindingName(cur, outerKey);
                    cur.mutatedOuterNames.putIfAbsent(outerKey, lbl);
                    state.accum.markNonThreadsafe(
                            "mutates outer variable '" + lbl + "' without move");
                }
            }
        }
    }

    private static void onBranchOuterRead(
            CoreEffectAnalyzer w,
            BranchContext br,
            BindingId decl,
            BindingInfo info,
            Type declType,
            Capability refCap,
            TypedExpr.VarRef ref) {
        if (info != null && info.isReassigned()) {
            w.accum.markNonThreadsafe("captures mutable variable '" + ref.name() + "'");
            return;
        }
        int boundCid = w.tree.boundCallableId(decl);
        if (boundCid > 0) {
            EffectChecker.CallableSummary cs = w.ec.summaries.get(boundCid);
            if (cs != null && !cs.effects().isThreadsafe()) {
                w.accum.markNonThreadsafe("captures non-threadsafe callable '" + ref.name() + "'");
            }
            return;
        }
        if (declType instanceof Type.Function || declType instanceof Type.Overloaded) {
            if (!isCallableTypeThreadsafe(w, declType)) {
                w.accum.markNonThreadsafe("captures non-threadsafe callable '" + ref.name() + "'");
            }
            return;
        }
        Capability cap = br.outerCap(decl, refCap);
        for (BranchContext cur = br; cur != null; cur = cur.parent) {
            if (cur.outerBindings.contains(decl)) {
                cur.readOuterNames.putIfAbsent(decl, ref.name());
                if (declType != null) {
                    cur.readOuterTypes.putIfAbsent(decl, declType);
                }
                if (cap != null) {
                    cur.readOuterCaps.putIfAbsent(decl, cap);
                }
            }
        }
        if (declType == null || declType == Type.ERROR) {
            return;
        }
        if (w.ec.host.isQualSync(declType, cap)) {
            return;
        }
        // Scoped read-only borrow or disjoint move of an outer `unique` Send binding is allowed
        // and verified across sibling branches after all branches finish (BIP043-D7, Lean 4
        // ParallelDRF.scoped_borrow_drf_and_unwritten).
        if (cap != null && cap.isUnique() && w.ec.host.isSend(declType)) {
            return;
        }
        w.accum.markNonThreadsafe("captures non-Sync variable '" + ref.name() + "'");
    }

    /**
     * Evaluates a structured {@code parallel (...) [then (...)]} expression ({@code BIP043-I4}),
     * enforcing DRF, thread-safety, disjoint {@code move}, scoped {@code mut unique} borrowing, and
     * post-join capability preservation.
     */
    static EvalResult evalParallel(CoreEffectAnalyzer w, TypedExpr.Parallel par) {
        EffectFlowState.FlowSnapshot outerSnap = w.flow.snapshot();
        Set<Object> outerKeys = new LinkedHashSet<>(outerSnap.env().keySet());
        outerKeys.addAll(outerSnap.bindingCaps().keySet());
        outerKeys.addAll(w.config.paramIndex().keySet());

        boolean savedHermetic = w.accum.hermetic;
        boolean savedDeterministic = w.accum.deterministic;
        boolean savedNothrow = w.accum.nothrow;
        boolean savedThreadsafe = w.accum.threadsafe;
        boolean savedTerminating = w.accum.terminating;
        String savedDetail = w.accum.nonThreadsafeDetail;

        boolean combinedHermetic = savedHermetic;
        boolean combinedDeterministic = savedDeterministic;
        boolean combinedNothrow = savedNothrow;
        boolean combinedTerminating = savedTerminating;

        int n = par.branches().size();
        List<BranchContext> branchContexts = new ArrayList<>(n);
        List<Set<Object>> branchMovedOuter = new ArrayList<>(n);
        List<EvalResult> branchResults = new ArrayList<>(n);
        List<AliasHeap> branchHeaps = new ArrayList<>(n);

        int mergesBefore = w.flow.recencyMerges.size();
        BranchContext prevBranch = w.state.activeParallelBranch;
        for (int i = 0; i < n; i++) {
            TypedExpr.ParallelBranch branch = par.branches().get(i);
            w.flow.restore(outerSnap.copy());
            w.accum.hermetic = true;
            w.accum.deterministic = true;
            w.accum.nothrow = true;
            w.accum.threadsafe = true;
            w.accum.terminating = true;
            w.accum.nonThreadsafeDetail = null;

            BranchContext ctx =
                    new BranchContext(
                            outerKeys, outerSnap.env(), outerSnap.bindingCaps(), prevBranch);
            w.state.activeParallelBranch = ctx;
            EvalResult res;
            try {
                res = w.eval(branch.value());
            } finally {
                w.state.activeParallelBranch = prevBranch;
            }
            branchContexts.add(ctx);
            branchResults.add(res);
            branchHeaps.add(w.flow.heap);

            Set<Object> moved = new LinkedHashSet<>();
            for (Map.Entry<Object, ValueRef> entry : outerSnap.env().entrySet()) {
                Object key = entry.getKey();
                ValueRef before = entry.getValue();
                ValueRef after = w.flow.env.get(key);
                if (before != null && !before.moved() && after != null && after.moved()) {
                    moved.add(key);
                    Type t = ctx.readOuterTypes.get(key);
                    if (t != null && t != Type.ERROR && !w.ec.host.isSend(t)) {
                        String nm = bindingName(ctx, key);
                        w.reportOnce(
                                "Cannot move non-Send variable '" + nm + "' into parallel branch",
                                branch.value());
                    }
                }
            }
            branchMovedOuter.add(moved);

            // Prevent scoped-borrow escape: a branch result may not alias an unmoved outer
            // non-Sync binding (BIP043-D7, Lean 4 ParallelDRF.scoped_borrow_drf_and_unwritten).
            Type branchValType =
                    branch.declaredType() != null ? branch.declaredType() : branch.value().type();
            if (branch.target() != null
                    && res != null
                    && res.ref() != null
                    && !res.ref().isEmpty()
                    && !w.ec.javaResolver.isDeeplyImmutable(branchValType)) {
                for (Map.Entry<Object, ValueRef> entry : outerSnap.env().entrySet()) {
                    Object outerKey = entry.getKey();
                    if (moved.contains(outerKey)) {
                        continue;
                    }
                    // The branch's own env holds the ref after any recency remap it performed.
                    ValueRef outerRef = w.flow.env.getOrDefault(outerKey, entry.getValue());
                    if (outerRef == null || outerRef.isEmpty() || outerRef.moved()) {
                        continue;
                    }
                    Type outerType = ctx.readOuterTypes.get(outerKey);
                    Capability outerCap = outerSnap.bindingCaps().get(outerKey);
                    if (outerType != null
                            && outerType != Type.ERROR
                            && w.ec.host.isQualSync(outerType, outerCap)) {
                        continue;
                    }
                    if (outerKey.equals(res.ref().sourceBinding())
                            || w.flow.heap.mayAlias(outerRef, res.ref())) {
                        String nm = bindingName(ctx, outerKey);
                        w.reportOnce(
                                "Cannot return scoped-borrowed outer variable '"
                                        + nm
                                        + "' from parallel branch: use move("
                                        + nm
                                        + ") or freeze(...)",
                                branch.value());
                        break;
                    }
                }
            }

            if (!w.accum.threadsafe) {
                String reason =
                        w.accum.nonThreadsafeDetail != null
                                ? ": " + w.accum.nonThreadsafeDetail
                                : "";
                w.reportOnce("Parallel branch must be threadsafe" + reason, branch.value());
            }
            combinedHermetic &= w.accum.hermetic;
            combinedDeterministic &= w.accum.deterministic;
            combinedNothrow &= w.accum.nothrow;
            combinedTerminating &= w.accum.terminating;
        }

        // Cross-branch disjointness verification (BabbleFormal.ParallelDRF):
        Set<Object> allMoved = new LinkedHashSet<>();
        for (int i = 0; i < n; i++) {
            for (Object movedKey : branchMovedOuter.get(i)) {
                allMoved.add(movedKey);
                String name = bindingName(branchContexts.get(i), movedKey);
                for (int j = 0; j < n; j++) {
                    if (i == j) {
                        continue;
                    }
                    if (branchMovedOuter.get(j).contains(movedKey)
                            || branchContexts.get(j).readOuterNames.containsKey(movedKey)
                            || branchContexts.get(j).mutatedOuterNames.containsKey(movedKey)) {
                        w.reportOnce(
                                "Cannot move '"
                                        + name
                                        + "' in parallel while another branch also uses it",
                                par.branches().get(i).value());
                        break;
                    }
                }
            }
        }

        // Restore outer state (preserving `mut unique` on scoped-borrowed outer collections) and
        // mark any bindings moved into branches as moved after the parallel block.
        w.flow.restore(outerSnap.copy());
        // BIP070-D8: keep each branch result's own heap nodes, so a result the branch allocated
        // stays fresh in the join block instead of reading as an unknown external object. A loop
        // allocation in a branch first folds the outer object of its site into the summary node.
        for (int site :
                List.copyOf(
                        w.flow.recencyMerges.subList(mergesBefore, w.flow.recencyMerges.size()))) {
            w.flow.replayRecencyMerge(site);
        }
        for (int i = 0; i < n; i++) {
            if (par.branches().get(i).target() != null) {
                w.flow.heap =
                        w.flow.heap.importReachable(
                                branchHeaps.get(i), branchResults.get(i).ref().nodes());
            }
        }
        for (Object movedKey : allMoved) {
            ValueRef prevRef = w.flow.env.get(movedKey);
            if (prevRef != null) {
                w.flow.env.put(movedKey, ValueRef.MOVED);
            }
        }
        w.accum.hermetic = combinedHermetic;
        w.accum.deterministic = combinedDeterministic;
        w.accum.nothrow = combinedNothrow;
        w.accum.threadsafe = savedThreadsafe;
        w.accum.terminating = combinedTerminating;
        w.accum.nonThreadsafeDetail = savedDetail;

        // Bind branch `def` results into the join scope with preserved capabilities.
        for (int i = 0; i < n; i++) {
            TypedExpr.ParallelBranch branch = par.branches().get(i);
            if (branch.target() == null) {
                continue;
            }
            EvalResult res = branchResults.get(i);
            Type valType =
                    branch.declaredType() != null ? branch.declaredType() : branch.value().type();
            Capability cap;
            if (branch.declaredCap() != null) {
                w.checkTransfer(
                        res.ref(),
                        res.cap(),
                        branch.declaredCap(),
                        branch.value().type(),
                        valType,
                        "parallel binding " + branch.target().name(),
                        branch.value());
                cap = branch.declaredCap();
            } else {
                cap =
                        w.ec.javaResolver.isDeeplyImmutable(valType)
                                ? Capability.CONST_SHARED
                                : res.cap();
            }
            w.flow.setBindingCap(branch.target(), cap);
            ValueRef boundRef = w.bindLocalRef(branch.target(), res.ref(), valType, cap);
            w.flow.env.put(branch.target(), boundRef);
        }

        if (par.joinBlock() != null) {
            return w.eval(par.joinBlock());
        }
        return EvalResult.of(ValueRef.EMPTY, Capability.CONST_SHARED);
    }

    /**
     * Whether a call whose {@link EffectSet} lacks {@code Effect.THREADSAFE} solely because of
     * {@code mut} (hermetic + deterministic) is still thread-safe at this call site because every
     * mutated target is exclusively owned by the current invocation (local fresh object or {@code
     * mut} parameter, matching {@code BabbleFormal.ParallelDRF.disjoint_inplace_drf}).
     */
    static boolean isLocalMutCallThreadsafe(
            CallContract contract,
            CallTransfer.CallSiteInput input,
            EffectFlowState state,
            EffectDiagnosticPort port) {
        EffectSet fx = contract.effects();
        if (fx.isThreadsafe()) {
            return true;
        }
        if (!fx.isHermetic() || !fx.isDeterministic()) {
            return false;
        }
        if (!fx.mutThis() && !hasAnyMutParam(contract)) {
            return false;
        }
        if (input.hasReceiver()
                && contract.receiverMode() != null
                && contract.receiverMode().mut()
                && !isTargetLocallyOwned(input.receiverRef(), state)) {
            return false;
        }
        for (int i = 0; i < input.args().size(); i++) {
            CallTransfer.CallArg arg = input.args().get(i);
            int pIdx = arg.formalIndex();
            if (pIdx >= 0
                    && pIdx < contract.paramModes().length
                    && contract.paramModes()[pIdx].mut()
                    && !isTargetLocallyOwned(arg.effectiveRef(), state)) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasAnyMutParam(CallContract contract) {
        for (CallContract.SlotMode pm : contract.paramModes()) {
            if (pm != null && pm.mut()) {
                return true;
            }
        }
        return false;
    }

    private static boolean isTargetLocallyOwned(ValueRef target, EffectFlowState state) {
        if (target == null || target.isEmpty() || target.moved()) {
            return true;
        }
        BranchContext br = state.activeParallelBranch;
        if (br != null) {
            Object src = target.sourceBinding();
            if (src != null && br.isOuter(src)) {
                ValueRef cur = state.flow.env.get(src);
                if (cur == null || !cur.moved()) {
                    return false;
                }
            }
        }
        RootSummary own = state.flow.heap.owners(target.nodes(), false);
        if (own.hasExternal()
                || !own.outerBindings().isEmpty()
                || !own.callbackReturns().isEmpty()) {
            return false;
        }
        if (own.hasThis()) {
            return br == null && (state.flow.constructingSelf || state.accum.mutThis);
        }
        int pCount = state.config.paramCount();
        for (int p = own.params().nextSetBit(0); p >= 0; p = own.params().nextSetBit(p + 1)) {
            if (p >= pCount) {
                return false;
            }
            if (!state.accum.mutParams[p] && !state.accum.uniqueParams[p]) {
                return false;
            }
        }
        return true;
    }
}
