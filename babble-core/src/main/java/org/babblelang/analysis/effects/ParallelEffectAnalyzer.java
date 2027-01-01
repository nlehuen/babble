package org.babblelang.analysis.effects;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.effects.AliasHeapModel.RootSummary;
import org.babblelang.analysis.effects.AliasHeapModel.ValueRef;
import org.babblelang.analysis.model.CallContract;
import org.babblelang.analysis.model.CallableSummary;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.FunctionType;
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
        if (type instanceof FunctionType fn) {
            int cid = w.tree.typingFacts().functionLiteralId(fn);
            if (cid > 0) {
                CallableSummary cs = w.ec.summaries.get(cid);
                if (cs != null) {
                    return cs.effects().isThreadsafe();
                }
            }
            return fn.effects().isThreadsafe();
        }
        if (type instanceof Type.Overloaded ov) {
            for (FunctionType alt : ov.alternatives()) {
                if (!isCallableTypeThreadsafe(w, alt)) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    /**
     * Whether {@code decl} captured by the current callable qualifies for {@code BIP078-D1}
     * implicit scoped {@code const borrowed} demotion: the current callable is a non-escaping
     * {@code fn threadsafe} callback, {@code decl} is a non-reassigned, non-escaped, {@code Send}
     * {@code mut} binding local to an enclosing caller frame (or non-exported script top-level when
     * the callback is itself at script top-level).
     */
    static boolean canScopedConstBorrowOuter(
            CoreEffectAnalyzer w,
            BindingId decl,
            BindingInfo info,
            Type declType,
            Capability refCap) {
        if (w.ownerCallableId <= 0
                || !w.ec.scopedParallelCallbacks.contains(w.ownerCallableId)
                || refCap == null
                || (!refCap.isMut() && refCap != Capability.CONST_BORROWED)
                || info == null
                || info.isReassigned()
                || w.ec.escapedCapturedLocals.contains(decl)
                || declType == null
                || declType == Type.ERROR
                || w.ec.host.isQualSync(declType, refCap)
                || !w.ec.host.isSend(declType)) {
            return false;
        }
        int declFn = info.enclosingFunctionCallableId();
        if (declFn > 0) {
            return w.frameChain.contains(declFn);
        }
        org.babblelang.analysis.typed.TypedCallable cur = w.tree.callable(w.ownerCallableId);
        return cur != null
                && cur.enclosingCallableId() == 0
                && !info.isExported()
                && !info.isStaticBodyScope()
                && !info.isClassOrInterfaceBodyScope();
    }

    /**
     * Whether {@code this} inside the current non-escaping {@code fn threadsafe} callback can be
     * temporarily demoted from {@code mut} to {@code const borrowed} ({@code BIP078-D1}).
     */
    static boolean canScopedConstBorrowThis(CoreEffectAnalyzer w, Type thisType) {
        return w.ownerCallableId > 0
                && w.ec.scopedParallelCallbacks.contains(w.ownerCallableId)
                && w.thisCap != null
                && (w.thisCap.isMut() || w.thisCap == Capability.CONST_BORROWED)
                && thisType != null
                && thisType != Type.ERROR
                && !w.ec.host.isQualSync(thisType, w.thisCap)
                && w.ec.host.isSend(thisType);
    }

    /**
     * Checks an outer variable capture inside a callable body (or {@code parallel} branch) for
     * thread-safety ({@code BIP043-I3}, {@code BIP043-I4}, {@code BIP078-D1}).
     */
    static void onOuterRead(
            CoreEffectAnalyzer w,
            BindingId decl,
            BindingInfo info,
            Type declType,
            Capability refCap,
            TypedExpr.VarRef ref) {
        if (decl == null) {
            return;
        }
        SharedCaptures.onRead(w, decl, info, declType, refCap, ref.name());
        if (w.isCapturedClassDef(decl)) {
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
            CallableSummary cs = w.ec.summaries.get(boundCid);
            if (cs != null && !cs.effects().isThreadsafe()) {
                w.accum.markNonThreadsafe("captures non-threadsafe callable '" + ref.name() + "'");
            }
            return;
        }
        if (declType instanceof FunctionType || declType instanceof Type.Overloaded) {
            if (!isCallableTypeThreadsafe(w, declType)) {
                w.accum.markNonThreadsafe("captures non-threadsafe callable '" + ref.name() + "'");
            }
            return;
        }
        if (declType != null && declType != Type.ERROR) {
            if (w.ec.host.isQualSync(declType, refCap)) {
                return;
            }
            // BIP078-D1: non-escaping `fn threadsafe` callbacks may read-only borrow enclosing
            // `mut` `Send` bindings as scoped `const borrowed` (`Sync` for the call duration);
            // `CallTransfer` Step 6 verifies alias disjointness against all mutable call args.
            if (refCap == Capability.CONST_BORROWED
                    && w.ownerCallableId > 0
                    && w.ec.scopedParallelCallbacks.contains(w.ownerCallableId)
                    && !w.ec.escapedCapturedLocals.contains(decl)
                    && w.ec.host.isSend(declType)) {
                return;
            }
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

    /**
     * Records an outer binding captured by a nested closure created inside an active {@code
     * parallel} branch ({@code BIP078-D1} soundness guard: prevents a sibling branch from moving or
     * mutating an outer binding captured by a nested parallel callback).
     */
    static void onBranchOuterCapture(
            CoreEffectAnalyzer w,
            BranchContext br,
            BindingId decl,
            BindingInfo info,
            Type declType,
            Capability refCap,
            String name) {
        if (br == null || decl == null || !br.isOuter(decl)) {
            return;
        }
        if (info != null && info.isReassigned()) {
            w.accum.markNonThreadsafe("captures mutable variable '" + name + "'");
            return;
        }
        Capability cap = br.outerCap(decl, refCap);
        for (BranchContext cur = br; cur != null; cur = cur.parent) {
            if (cur.outerBindings.contains(decl)) {
                cur.readOuterNames.putIfAbsent(decl, name);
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
        if (cap != null && cap.isUnique() && w.ec.host.isSend(declType)) {
            return;
        }
        w.accum.markNonThreadsafe("captures non-Sync variable '" + name + "'");
    }

    /**
     * Checks whether a function value referenced inside an active {@code parallel} branch carries
     * captured outer bindings (e.g., a named local {@code def f = fn threadsafe ... -> q.at(i)}),
     * registering every aliased outer binding in {@link BranchContext#readOuterNames} so sibling
     * branches cannot move or mutate them concurrently ({@code BIP078-D1}).
     */
    private static void checkCapturedSlotsInBranch(
            CoreEffectAnalyzer w, BranchContext br, BindingId fnDecl) {
        ValueRef fnRef = w.flow.env.getOrDefault(fnDecl, br.outerEnv.get(fnDecl));
        if (fnRef == null || fnRef.isEmpty()) {
            return;
        }
        CaptureInfo capInfo = w.flow.heap.captureOf(fnRef);
        if (capInfo == null) {
            return;
        }
        for (CaptureInfo.CapturedSlot slot : capInfo.slots()) {
            ValueRef slotRef = ValueRef.of(AliasHeap.resolveCapturedSlotNodes(slot, w.flow.env));
            if (slot.mut()) {
                w.accum.markNonThreadsafe(
                        "captures closure mutating outer variable '"
                                + (slot.label() != null ? slot.label() : fnDecl.name())
                                + "'");
                continue;
            }
            for (BranchContext cur = br; cur != null; cur = cur.parent) {
                for (Map.Entry<Object, ValueRef> entry : cur.outerEnv.entrySet()) {
                    Object outerKey = entry.getKey();
                    if (outerKey.equals(fnDecl)) {
                        continue;
                    }
                    ValueRef outerRef = entry.getValue();
                    if (outerRef == null || outerRef.isEmpty() || outerRef.moved()) {
                        continue;
                    }
                    if (w.flow.heap.mayAlias(outerRef, slotRef)) {
                        String lbl =
                                outerKey instanceof BindingId b
                                        ? b.name()
                                        : bindingName(cur, outerKey);
                        cur.readOuterNames.putIfAbsent(outerKey, lbl);
                        if (outerKey instanceof BindingId ob) {
                            BindingInfo obi = w.tree.bindingInfo(ob);
                            Type ot = obi != null ? obi.type() : null;
                            Capability oc = cur.outerCap(ob, w.ec.bindingCapabilities.get(ob));
                            if (ot != null) {
                                cur.readOuterTypes.putIfAbsent(ob, ot);
                            }
                            if (oc != null) {
                                cur.readOuterCaps.putIfAbsent(ob, oc);
                            }
                            if (ot != null
                                    && ot != Type.ERROR
                                    && !w.ec.host.isQualSync(ot, oc)
                                    && !(oc != null && oc.isUnique() && w.ec.host.isSend(ot))) {
                                w.accum.markNonThreadsafe(
                                        "captures closure referencing non-Sync variable '"
                                                + lbl
                                                + "'");
                            }
                        }
                    }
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
            CallableSummary cs = w.ec.summaries.get(boundCid);
            if (cs != null && !cs.effects().isThreadsafe()) {
                w.accum.markNonThreadsafe("captures non-threadsafe callable '" + ref.name() + "'");
            }
            checkCapturedSlotsInBranch(w, br, decl);
            return;
        }
        if (declType instanceof FunctionType || declType instanceof Type.Overloaded) {
            if (!isCallableTypeThreadsafe(w, declType)) {
                w.accum.markNonThreadsafe("captures non-threadsafe callable '" + ref.name() + "'");
            }
            checkCapturedSlotsInBranch(w, br, decl);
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
