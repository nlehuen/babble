package org.babblelang.analysis.effects;

import com.google.errorprone.annotations.CheckReturnValue;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.babblelang.analysis.effects.AliasHeapModel.AllocResult;
import org.babblelang.analysis.effects.AliasHeapModel.NodeId;
import org.babblelang.analysis.effects.AliasHeapModel.Ownership;
import org.babblelang.analysis.effects.AliasHeapModel.RootSummary;
import org.babblelang.analysis.effects.AliasHeapModel.ValueRef;
import org.babblelang.analysis.model.CallContract;
import org.babblelang.analysis.model.CallableSummary;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.CoreCollectionSpec;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.SymbolicEffectSummary;
import org.babblelang.analysis.model.ThrowSite;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.StructuredFlow;

/**
 * AST-free, reflection-free lifetime-separated state of a single intra-procedural effect walk over
 * {@link AliasHeap} ({@code BIP052-D6}, {@code BIP053-I2} §5.2–§5.3).
 */
final class EffectFlowState {

    /** Immutable callable configuration for one effect walk. */
    record CallableConfig(
            Object ownerKey,
            List<Object> paramKeys,
            Map<Object, Integer> paramIndex,
            String[] paramNames,
            boolean[] paramDeclaredShared,
            boolean[] paramDeclaredUnique,
            boolean[] paramInCalling,
            boolean inferMut,
            boolean isFunctionLiteral,
            boolean isFunctionOrInit,
            boolean isAxiom,
            boolean explicitVolatile,
            boolean explicitSharedThis,
            boolean constrainedPureOrHermetic,
            Set<Integer> forwardedParams,
            Map<Object, Integer> pseudoForwarded,
            Map<Integer, String> pseudoForwardedNames,
            Set<Object> frameChain,
            Set<Object> callingFrameChain,
            boolean trackSymbolic,
            boolean emitDiagnostics,
            boolean verifyCasePurity) {

        int paramCount() {
            return paramKeys.size();
        }

        String paramName(int index) {
            return index >= 0 && index < paramNames.length ? paramNames[index] : ("#" + index);
        }

        String pseudoForwardedName(int bit) {
            return pseudoForwardedNames.get(bit);
        }
    }

    /** Immutable snapshot of the flow-sensitive heap + environment for {@link StructuredFlow}. */
    @CheckReturnValue
    record FlowSnapshot(
            AliasHeap heap,
            Map<Object, ValueRef> env,
            Map<Object, Capability> bindingCaps,
            Map<Object, Capability> narrowCaps,
            Set<BindingId> nonZeroBindings,
            Set<BindingId> nonNegativeBindings,
            Map<BindingId, Set<BindingId>> inBoundsOf,
            Map<BindingId, Set<BindingId>> upperBoundOf,
            Set<BindingId> nonEmptyContainers,
            Map<BindingId, BindingId> sizeAliasOf,
            Map<BindingId, CoreCollectionSpec> defaultCollections) {

        FlowSnapshot copy() {
            return new FlowSnapshot(
                    heap,
                    new HashMap<>(env),
                    new HashMap<>(bindingCaps),
                    narrowCaps.isEmpty() ? Map.of() : new HashMap<>(narrowCaps),
                    nonZeroBindings,
                    nonNegativeBindings,
                    inBoundsOf,
                    upperBoundOf,
                    nonEmptyContainers,
                    sizeAliasOf,
                    defaultCollections);
        }

        static FlowSnapshot join(FlowSnapshot a, FlowSnapshot b, boolean widen) {
            AliasHeap mergedHeap =
                    widen ? AliasHeap.widen(a.heap, b.heap) : AliasHeap.join(a.heap, b.heap);
            Map<Object, ValueRef> mergedEnv = mergeEnvs(a.env, b.env);
            Map<Object, Capability> mergedCaps = mergeCaps(a.bindingCaps, b.bindingCaps);
            Map<Object, Capability> mergedNarrow = mergeNarrowCaps(a.narrowCaps, b.narrowCaps);
            Set<BindingId> mergedNonZero = intersectSets(a.nonZeroBindings, b.nonZeroBindings);
            Set<BindingId> mergedNonNeg =
                    intersectSets(a.nonNegativeBindings, b.nonNegativeBindings);
            Map<BindingId, Set<BindingId>> mergedInBounds =
                    intersectSetMaps(a.inBoundsOf, b.inBoundsOf);
            Map<BindingId, Set<BindingId>> mergedUpperBound =
                    intersectSetMaps(a.upperBoundOf, b.upperBoundOf);
            Set<BindingId> mergedNonEmpty =
                    intersectSets(a.nonEmptyContainers, b.nonEmptyContainers);
            Map<BindingId, BindingId> mergedSizeAlias =
                    intersectValueMaps(a.sizeAliasOf, b.sizeAliasOf);
            Map<BindingId, CoreCollectionSpec> mergedDefaultCols =
                    intersectValueMaps(a.defaultCollections, b.defaultCollections);
            return new FlowSnapshot(
                    mergedHeap,
                    mergedEnv,
                    mergedCaps,
                    mergedNarrow,
                    mergedNonZero,
                    mergedNonNeg,
                    mergedInBounds,
                    mergedUpperBound,
                    mergedNonEmpty,
                    mergedSizeAlias,
                    mergedDefaultCols);
        }

        static Set<BindingId> intersectSets(Set<BindingId> a, Set<BindingId> b) {
            if (a.isEmpty() || b.isEmpty()) {
                return Set.of();
            }
            Set<BindingId> out = new HashSet<>();
            for (BindingId id : a) {
                if (b.contains(id)) {
                    out.add(id);
                }
            }
            return out.isEmpty() ? Set.of() : Set.copyOf(out);
        }

        static Map<BindingId, Set<BindingId>> intersectSetMaps(
                Map<BindingId, Set<BindingId>> a, Map<BindingId, Set<BindingId>> b) {
            if (a.isEmpty() || b.isEmpty()) {
                return Map.of();
            }
            Map<BindingId, Set<BindingId>> out = null;
            for (Map.Entry<BindingId, Set<BindingId>> e : a.entrySet()) {
                Set<BindingId> sb = b.get(e.getKey());
                if (sb == null || sb.isEmpty()) {
                    continue;
                }
                Set<BindingId> inter = intersectSets(e.getValue(), sb);
                if (!inter.isEmpty()) {
                    if (out == null) {
                        out = new HashMap<>();
                    }
                    out.put(e.getKey(), inter);
                }
            }
            return out != null ? Map.copyOf(out) : Map.of();
        }

        static <V> Map<BindingId, V> intersectValueMaps(Map<BindingId, V> a, Map<BindingId, V> b) {
            if (a.isEmpty() || b.isEmpty()) {
                return Map.of();
            }
            Map<BindingId, V> out = null;
            for (Map.Entry<BindingId, V> e : a.entrySet()) {
                V vb = b.get(e.getKey());
                if (vb != null && Objects.equals(e.getValue(), vb)) {
                    if (out == null) {
                        out = new HashMap<>();
                    }
                    out.put(e.getKey(), vb);
                }
            }
            return out != null ? Map.copyOf(out) : Map.of();
        }

        static <V> Map<BindingId, V> freezeValueMap(Map<BindingId, V> m) {
            return m.isEmpty() ? Map.of() : Map.copyOf(m);
        }

        static Set<BindingId> freezeSet(Set<BindingId> s) {
            return s.isEmpty() ? Set.of() : Set.copyOf(s);
        }

        static Map<BindingId, Set<BindingId>> freezeSetMap(Map<BindingId, Set<BindingId>> m) {
            if (m.isEmpty()) {
                return Map.of();
            }
            Map<BindingId, Set<BindingId>> out = new HashMap<>();
            for (Map.Entry<BindingId, Set<BindingId>> e : m.entrySet()) {
                if (!e.getValue().isEmpty()) {
                    out.put(e.getKey(), Set.copyOf(e.getValue()));
                }
            }
            return out.isEmpty() ? Map.of() : Map.copyOf(out);
        }

        static Map<Object, Capability> mergeNarrowCaps(
                Map<Object, Capability> a, Map<Object, Capability> b) {
            if (a.isEmpty() || b.isEmpty()) {
                return Map.of();
            }
            Map<Object, Capability> out = null;
            for (Map.Entry<Object, Capability> e : a.entrySet()) {
                Capability cb = b.get(e.getKey());
                if (cb != null) {
                    if (out == null) {
                        out = new HashMap<>();
                    }
                    out.put(e.getKey(), Capability.join(e.getValue(), cb));
                }
            }
            return out != null ? out : Map.of();
        }

        static Map<Object, Capability> mergeCaps(
                Map<Object, Capability> a, Map<Object, Capability> b) {
            Map<Object, Capability> out = new HashMap<>(Math.max(a.size(), b.size()));
            Set<Object> keys = new HashSet<>(a.keySet());
            keys.addAll(b.keySet());
            for (Object k : keys) {
                Capability ca = a.get(k);
                Capability cb = b.get(k);
                if (ca == null) {
                    out.put(k, cb);
                } else if (cb == null) {
                    out.put(k, ca);
                } else {
                    out.put(k, Capability.join(ca, cb));
                }
            }
            return out;
        }

        static Map<Object, ValueRef> mergeEnvs(Map<Object, ValueRef> a, Map<Object, ValueRef> b) {
            Map<Object, ValueRef> out = new HashMap<>(Math.max(a.size(), b.size()));
            Set<Object> keys = new HashSet<>(a.keySet());
            keys.addAll(b.keySet());
            for (Object k : keys) {
                ValueRef ra = a.get(k);
                ValueRef rb = b.get(k);
                if (ra == null) {
                    out.put(k, rb);
                } else if (rb == null) {
                    out.put(k, ra);
                } else {
                    out.put(k, ValueRef.join(ra, rb).withoutSourceBinding());
                }
            }
            return out;
        }

        static boolean same(FlowSnapshot a, FlowSnapshot b) {
            return a.heap.equals(b.heap)
                    && a.env.equals(b.env)
                    && a.bindingCaps.equals(b.bindingCaps)
                    && a.narrowCaps.equals(b.narrowCaps)
                    && a.nonZeroBindings.equals(b.nonZeroBindings)
                    && a.nonNegativeBindings.equals(b.nonNegativeBindings)
                    && a.inBoundsOf.equals(b.inBoundsOf)
                    && a.upperBoundOf.equals(b.upperBoundOf)
                    && a.nonEmptyContainers.equals(b.nonEmptyContainers)
                    && a.sizeAliasOf.equals(b.sizeAliasOf)
                    && a.defaultCollections.equals(b.defaultCollections);
        }

        FlowSnapshot withoutNothrowBinding(BindingId id) {
            if (id == null) {
                return this;
            }
            Set<BindingId> nz = withoutFromSet(nonZeroBindings, id);
            Set<BindingId> nn = withoutFromSet(nonNegativeBindings, id);
            Map<BindingId, Set<BindingId>> ib = withoutFromMap(inBoundsOf, id);
            Map<BindingId, Set<BindingId>> ub = withoutFromMap(upperBoundOf, id);
            Set<BindingId> ne = withoutFromSet(nonEmptyContainers, id);
            Map<BindingId, BindingId> sa = withoutFromAliasMap(sizeAliasOf, id);
            Map<BindingId, CoreCollectionSpec> dc = withoutKeyFromMap(defaultCollections, id);
            if (nz == nonZeroBindings
                    && nn == nonNegativeBindings
                    && ib == inBoundsOf
                    && ub == upperBoundOf
                    && ne == nonEmptyContainers
                    && sa == sizeAliasOf
                    && dc == defaultCollections) {
                return this;
            }
            return new FlowSnapshot(heap, env, bindingCaps, narrowCaps, nz, nn, ib, ub, ne, sa, dc);
        }

        private static <V> Map<BindingId, V> withoutKeyFromMap(Map<BindingId, V> m, BindingId id) {
            if (!m.containsKey(id)) {
                return m;
            }
            Map<BindingId, V> copy = new HashMap<>(m);
            copy.remove(id);
            return copy.isEmpty() ? Map.of() : Map.copyOf(copy);
        }

        private static Map<BindingId, BindingId> withoutFromAliasMap(
                Map<BindingId, BindingId> m, BindingId id) {
            if (m.isEmpty()) {
                return m;
            }
            boolean changed = m.containsKey(id) || m.containsValue(id);
            if (!changed) {
                return m;
            }
            Map<BindingId, BindingId> out = new HashMap<>();
            for (Map.Entry<BindingId, BindingId> e : m.entrySet()) {
                if (!id.equals(e.getKey()) && !id.equals(e.getValue())) {
                    out.put(e.getKey(), e.getValue());
                }
            }
            return out.isEmpty() ? Map.of() : Map.copyOf(out);
        }

        private static Set<BindingId> withoutFromSet(Set<BindingId> s, BindingId id) {
            if (!s.contains(id)) {
                return s;
            }
            Set<BindingId> copy = new HashSet<>(s);
            copy.remove(id);
            return copy.isEmpty() ? Set.of() : Set.copyOf(copy);
        }

        private static Map<BindingId, Set<BindingId>> withoutFromMap(
                Map<BindingId, Set<BindingId>> m, BindingId id) {
            if (m.isEmpty()) {
                return m;
            }
            boolean changed = m.containsKey(id);
            if (!changed) {
                for (Set<BindingId> v : m.values()) {
                    if (v.contains(id)) {
                        changed = true;
                        break;
                    }
                }
            }
            if (!changed) {
                return m;
            }
            Map<BindingId, Set<BindingId>> out = new HashMap<>();
            for (Map.Entry<BindingId, Set<BindingId>> e : m.entrySet()) {
                if (id.equals(e.getKey())) {
                    continue;
                }
                Set<BindingId> v = withoutFromSet(e.getValue(), id);
                if (!v.isEmpty()) {
                    out.put(e.getKey(), v);
                }
            }
            return out.isEmpty() ? Map.of() : Map.copyOf(out);
        }

        FlowSnapshot withNothrowGuardsFrom(FlowSnapshot guards) {
            return new FlowSnapshot(
                    heap,
                    env,
                    bindingCaps,
                    narrowCaps,
                    guards.nonZeroBindings(),
                    guards.nonNegativeBindings(),
                    guards.inBoundsOf(),
                    guards.upperBoundOf(),
                    guards.nonEmptyContainers(),
                    guards.sizeAliasOf(),
                    guards.defaultCollections());
        }
    }

    static final class ActiveForLoop {
        ValueRef iterableRef;
        boolean mutated;
        boolean listMutated;

        ActiveForLoop(ValueRef iterableRef) {
            this.iterableRef = iterableRef;
        }
    }

    /** Joined value reference and capability across all {@code break <val>} exits of one loop. */
    static final class LoopBreakAcc {
        ValueRef ref;
        Capability cap;
    }

    static final class TryFrame {
        final int level;
        final Object catchClauses;
        final ValueRef[] caughtRefs;
        final Capability[] caughtCaps;
        final StructuredFlow.TryScope<FlowSnapshot> scope;
        ValueRef nonLocalStoredRefs;
        boolean hadLocalThrow;
        boolean hadEscapingThrow;
        boolean hadEscapingJavaError;

        TryFrame(
                int level,
                Object catchClauses,
                int catchCount,
                StructuredFlow.TryScope<FlowSnapshot> scope) {
            this.level = level;
            this.catchClauses = catchClauses;
            this.caughtRefs = new ValueRef[catchCount];
            this.caughtCaps = new Capability[catchCount];
            this.scope = scope;
        }
    }

    /** Flow-sensitive {@link AliasHeap}, variable environment, and control-flow stacks. */
    static final class FlowEnv {
        static final StructuredFlow.Domain<FlowSnapshot> SNAPSHOT_DOMAIN =
                new StructuredFlow.Domain<>() {
                    @Override
                    public FlowSnapshot join(FlowSnapshot a, FlowSnapshot b) {
                        return FlowSnapshot.join(a, b, false);
                    }

                    @Override
                    public FlowSnapshot copy(FlowSnapshot state) {
                        return state.copy();
                    }

                    @Override
                    public FlowSnapshot widen(FlowSnapshot prev, FlowSnapshot next, int iteration) {
                        return FlowSnapshot.join(prev, next, iteration >= 2);
                    }

                    @Override
                    public boolean same(FlowSnapshot a, FlowSnapshot b) {
                        return FlowSnapshot.same(a, b);
                    }
                };

        AliasHeap heap = AliasHeap.EMPTY;
        Map<Object, ValueRef> env = new HashMap<>();
        Map<Object, Capability> bindingCaps = new HashMap<>();
        Map<Object, Capability> narrowCaps = new HashMap<>();
        Set<BindingId> nonZeroBindings = new HashSet<>();
        Set<BindingId> nonNegativeBindings = new HashSet<>();
        Map<BindingId, Set<BindingId>> inBoundsOf = new HashMap<>();
        Map<BindingId, Set<BindingId>> upperBoundOf = new HashMap<>();
        Set<BindingId> nonEmptyContainers = new HashSet<>();
        Map<BindingId, BindingId> sizeAliasOf = new HashMap<>();
        Map<BindingId, CoreCollectionSpec> defaultCollections = new HashMap<>();
        final StructuredFlow<FlowSnapshot> structured = new StructuredFlow<>(SNAPSHOT_DOMAIN);
        final Deque<ValueRef> inFlightOperands = new ArrayDeque<>();
        final Deque<Boolean> inFlightTensorFlags = new ArrayDeque<>();
        final List<ActiveForLoop> activeForIterables = new ArrayList<>();
        final Deque<LoopBreakAcc> loopBreaks = new ArrayDeque<>();
        final Map<ValueRef, AliasHeap> uniqueBranchHeaps = new IdentityHashMap<>();
        final Deque<TryFrame> activeTryStack = new ArrayDeque<>();
        final Map<Object, Integer> syntheticSiteIds = new IdentityHashMap<>();
        final Map<Integer, Capability> constBackedCursors = new HashMap<>();
        final Set<NodeId> tensorLoanedNodes = new HashSet<>();

        /** Allocation sites whose recent node this flow folded into its summary, in order. */
        final List<Integer> recencyMerges = new ArrayList<>();

        int loopDepth;
        int nextSyntheticSiteId = -2;
        int deepestThrowEscapeLevel = Integer.MAX_VALUE;
        boolean constructingSelf;
        Object discardedExprKey;

        FlowSnapshot snapshot() {
            return new FlowSnapshot(
                    heap,
                    new HashMap<>(env),
                    new HashMap<>(bindingCaps),
                    narrowCaps.isEmpty() ? Map.of() : new HashMap<>(narrowCaps),
                    FlowSnapshot.freezeSet(nonZeroBindings),
                    FlowSnapshot.freezeSet(nonNegativeBindings),
                    FlowSnapshot.freezeSetMap(inBoundsOf),
                    FlowSnapshot.freezeSetMap(upperBoundOf),
                    FlowSnapshot.freezeSet(nonEmptyContainers),
                    FlowSnapshot.freezeValueMap(sizeAliasOf),
                    FlowSnapshot.freezeValueMap(defaultCollections));
        }

        void restore(FlowSnapshot saved) {
            this.heap = saved.heap();
            this.env = new HashMap<>(saved.env());
            this.bindingCaps = new HashMap<>(saved.bindingCaps());
            this.narrowCaps =
                    saved.narrowCaps().isEmpty()
                            ? new HashMap<>()
                            : new HashMap<>(saved.narrowCaps());
            this.nonZeroBindings = new HashSet<>(saved.nonZeroBindings());
            this.nonNegativeBindings = new HashSet<>(saved.nonNegativeBindings());
            this.inBoundsOf = new HashMap<>();
            for (Map.Entry<BindingId, Set<BindingId>> e : saved.inBoundsOf().entrySet()) {
                this.inBoundsOf.put(e.getKey(), new HashSet<>(e.getValue()));
            }
            this.upperBoundOf = new HashMap<>();
            for (Map.Entry<BindingId, Set<BindingId>> e : saved.upperBoundOf().entrySet()) {
                this.upperBoundOf.put(e.getKey(), new HashSet<>(e.getValue()));
            }
            this.nonEmptyContainers = new HashSet<>(saved.nonEmptyContainers());
            this.sizeAliasOf = new HashMap<>(saved.sizeAliasOf());
            this.defaultCollections = new HashMap<>(saved.defaultCollections());
        }

        Capability constBackedCursorCap(ValueRef ref) {
            if (ref == null || constBackedCursors.isEmpty()) {
                return null;
            }
            for (NodeId id : ref.nodes()) {
                if (id instanceof NodeId.AllocSite site) {
                    Capability c = constBackedCursors.get(site.typedNodeId());
                    if (c != null) {
                        return c;
                    }
                }
            }
            return null;
        }

        Capability bindingCap(Object key) {
            Capability narrowed = narrowCaps.get(key);
            return narrowed != null ? narrowed : bindingCaps.get(key);
        }

        void setBindingCap(Object key, Capability cap) {
            if (key != null && cap != null) {
                narrowCaps.remove(key);
                bindingCaps.put(key, cap);
            }
        }

        void putNarrowCap(Object key, Capability cap) {
            if (key != null && cap != null) {
                narrowCaps.put(key, cap);
            }
        }

        Map<Object, Capability> snapshotNarrowCaps() {
            return narrowCaps.isEmpty() ? Map.of() : new HashMap<>(narrowCaps);
        }

        void restoreNarrowCaps(Map<Object, Capability> saved) {
            narrowCaps.clear();
            if (saved != null && !saved.isEmpty()) {
                narrowCaps.putAll(saved);
            }
        }

        int syntheticSiteId(Object key) {
            if (key == null) {
                return -1;
            }
            return syntheticSiteIds.computeIfAbsent(key, k -> nextSyntheticSiteId--);
        }

        /**
         * Allocates a fresh node at {@code siteId}, performing Balakrishnan–Reps recency merge and
         * atomically remapping all live references in {@link FlowEnv} when inside a loop.
         */
        ValueRef allocate(int siteId, Ownership initialOwnership, CaptureInfo captures) {
            AllocResult res = heap.allocate(siteId, loopDepth > 0, initialOwnership, captures);
            this.heap = res.heap();
            if (res.mergedRecentToSummary()) {
                remapLiveReferences(res.allocatedNode(), res.summaryNode());
                recencyMerges.add(siteId);
            }
            return ValueRef.of(res.allocatedNode());
        }

        /**
         * Replays on this flow a recency merge that another path over the same heap performed, such
         * as a {@code parallel} branch evaluated from a snapshot ({@code BIP070-D8}).
         */
        void replayRecencyMerge(int siteId) {
            AliasHeap merged = heap.mergeRecentIntoSummary(siteId);
            if (merged != heap) {
                heap = merged;
                remapLiveReferences(
                        new NodeId.AllocSite(siteId, true), new NodeId.AllocSite(siteId, false));
            }
        }

        private void remapLiveReferences(NodeId from, NodeId to) {
            if (!env.isEmpty()) {
                for (Map.Entry<Object, ValueRef> e : env.entrySet()) {
                    ValueRef r = e.getValue();
                    if (r != null) {
                        ValueRef remapped = r.remapNode(from, to);
                        if (remapped != r) {
                            e.setValue(remapped);
                        }
                    }
                }
            }
            if (!inFlightOperands.isEmpty()) {
                List<ValueRef> updated = new ArrayList<>(inFlightOperands.size());
                for (ValueRef r : inFlightOperands) {
                    updated.add(r != null ? r.remapNode(from, to) : null);
                }
                inFlightOperands.clear();
                inFlightOperands.addAll(updated);
            }
            for (ActiveForLoop loop : activeForIterables) {
                if (loop.iterableRef != null) {
                    loop.iterableRef = loop.iterableRef.remapNode(from, to);
                }
            }
            for (LoopBreakAcc brk : loopBreaks) {
                if (brk.ref != null) {
                    brk.ref = brk.ref.remapNode(from, to);
                }
            }
            for (TryFrame frame : activeTryStack) {
                if (frame.nonLocalStoredRefs != null) {
                    frame.nonLocalStoredRefs = frame.nonLocalStoredRefs.remapNode(from, to);
                }
                for (int i = 0; i < frame.caughtRefs.length; i++) {
                    if (frame.caughtRefs[i] != null) {
                        frame.caughtRefs[i] = frame.caughtRefs[i].remapNode(from, to);
                    }
                }
            }
            if (tensorLoanedNodes.remove(from)) {
                tensorLoanedNodes.add(to);
            }
        }

        void markTensorLoanNodes(ValueRef ref) {
            if (ref != null && !ref.isEmpty()) {
                tensorLoanedNodes.addAll(heap.reachable(ref.nodes(), false));
            }
        }

        boolean isTensorLoanRef(ValueRef ref) {
            if (ref == null || ref.isEmpty() || tensorLoanedNodes.isEmpty()) {
                return false;
            }
            for (NodeId id : heap.reachable(ref.nodes(), false)) {
                if (tensorLoanedNodes.contains(id)) {
                    return true;
                }
            }
            return false;
        }

        boolean overlapsTensorLoan(ValueRef loanRef, ValueRef targetRef) {
            if (loanRef == null
                    || loanRef.isEmpty()
                    || targetRef == null
                    || targetRef.isEmpty()
                    || tensorLoanedNodes.isEmpty()) {
                return false;
            }
            Set<NodeId> loanReach = heap.reachable(loanRef.nodes(), false);
            Set<NodeId> tgtReach = heap.reachable(targetRef.nodes(), false);
            for (NodeId id : loanReach) {
                if (tensorLoanedNodes.contains(id) && tgtReach.contains(id)) {
                    return true;
                }
            }
            return false;
        }

        void pushOperand(ValueRef ref) {
            pushOperand(ref, false);
        }

        void pushOperand(ValueRef ref, boolean tensorLoan) {
            ValueRef norm = ref != null ? ref : ValueRef.EMPTY;
            inFlightOperands.push(norm);
            inFlightTensorFlags.push(tensorLoan && isTensorLoanRef(norm));
        }

        void popOperand() {
            if (!inFlightOperands.isEmpty()) {
                inFlightOperands.pop();
                inFlightTensorFlags.pop();
            }
        }

        void popOperands(int count) {
            for (int i = 0; i < count && !inFlightOperands.isEmpty(); i++) {
                inFlightOperands.pop();
                inFlightTensorFlags.pop();
            }
        }

        void recordActiveTryUnwinds() {
            structured.mayThrow(snapshot());
        }

        void recordStoredInActiveTry(ValueRef ref) {
            if (activeTryStack.isEmpty() || ref == null || ref.isEmpty()) {
                return;
            }
            for (TryFrame frame : activeTryStack) {
                frame.nonLocalStoredRefs =
                        frame.nonLocalStoredRefs == null
                                ? ref.withoutSourceBinding()
                                : ValueRef.join(
                                        frame.nonLocalStoredRefs, ref.withoutSourceBinding());
            }
        }
    }

    /** Monotone summary accumulator widened across the callable body. */
    static final class EffectAccum {
        boolean hermetic = true;
        boolean deterministic = true;
        boolean nothrow = true;
        boolean threadsafe = true;
        String nonThreadsafeDetail;
        boolean throwsJavaError;
        boolean uniqueResult = true;
        boolean terminating;
        boolean mutThis;
        boolean deepMutThis;
        boolean mutThisWritesRef;
        boolean borrowThis;
        boolean readsThis;
        final boolean[] mutParams;
        final boolean[] mutParamWritesRef;
        final boolean[] borrowParams;
        final boolean[] uniqueParams;
        final boolean[] readParams;
        final BitSet returnParams = new BitSet();
        boolean returnThis;
        boolean returnExternal;
        final BitSet ctorStoredParams = new BitSet();
        boolean stmtHasSideEffect;
        boolean stmtHasError;
        final Set<Object> frameReadOwners = new HashSet<>();
        final Set<Object> frameWriteOwners = new HashSet<>();
        final Map<Object, Boolean> mutatedOuterDecls = new HashMap<>();
        final Set<Object> escapedOuterDecls = new HashSet<>();
        final Map<Object, CaptureInfo.AssignedVarEffect> assignedOuterVars = new LinkedHashMap<>();
        final Set<String> thisReadFields = new java.util.LinkedHashSet<>();
        final Set<String> thisMutatedFields = new java.util.LinkedHashSet<>();
        boolean wholeThisRead;
        boolean wholeThisMutated;
        final List<ThrowSite> throwSites = new ArrayList<>();
        int throwEventSerial;

        void recordThrowSite(ThrowSite site) {
            throwEventSerial++;
            if (site == null || throwSites.size() >= ThrowSite.MAX_PER_CALLABLE) {
                return;
            }
            for (ThrowSite existing : throwSites) {
                if (Objects.equals(existing.span(), site.span())
                        && existing.reason() == site.reason()) {
                    return;
                }
            }
            throwSites.add(site);
        }

        void markMayThrow(ThrowSite site) {
            nothrow = false;
            recordThrowSite(site);
        }

        void recordThisFieldRead(String field) {
            if (wholeThisRead || field == null) {
                return;
            }
            if (thisReadFields.size() >= CallableSummary.ThisFieldFootprint.MAX_FIELDS
                    && !thisReadFields.contains(field)) {
                wholeThisRead = true;
                thisReadFields.clear();
            } else {
                thisReadFields.add(field);
            }
        }

        void recordThisFieldMutated(String field) {
            if (wholeThisMutated || field == null) {
                return;
            }
            if (thisMutatedFields.size() >= CallableSummary.ThisFieldFootprint.MAX_FIELDS
                    && !thisMutatedFields.contains(field)) {
                wholeThisMutated = true;
                thisMutatedFields.clear();
            } else {
                thisMutatedFields.add(field);
            }
        }

        void markWholeThisRead() {
            wholeThisRead = true;
            thisReadFields.clear();
        }

        void markWholeThisMutated() {
            wholeThisMutated = true;
            thisMutatedFields.clear();
        }

        void mergeThisFootprint(CallableSummary.ThisFieldFootprint fp) {
            if (fp == null || fp.isEmpty()) {
                return;
            }
            if (fp.wholeThisRead()) {
                markWholeThisRead();
            } else {
                for (String f : fp.readFields()) {
                    recordThisFieldRead(f);
                }
            }
            if (fp.wholeThisMutated()) {
                markWholeThisMutated();
            } else {
                for (String f : fp.mutatedFields()) {
                    recordThisFieldMutated(f);
                }
            }
        }

        CallableSummary.ThisFieldFootprint toThisFootprint() {
            return new CallableSummary.ThisFieldFootprint(
                    thisReadFields, thisMutatedFields, wholeThisRead, wholeThisMutated);
        }

        EffectAccum(
                boolean[] mutParams,
                boolean[] borrowParams,
                boolean[] uniqueParams,
                boolean mutThis,
                boolean borrowThis,
                boolean terminating) {
            this.mutParams = mutParams;
            this.mutParamWritesRef = new boolean[mutParams.length];
            this.borrowParams = borrowParams;
            this.uniqueParams = uniqueParams;
            this.readParams = new boolean[mutParams.length];
            this.mutThis = mutThis;
            this.borrowThis = borrowThis;
            this.terminating = terminating;
        }

        void markNonThreadsafe(String detail) {
            threadsafe = false;
            if (nonThreadsafeDetail == null && detail != null) {
                nonThreadsafeDetail = detail;
            }
        }

        void recordAssignedOuterVar(
                Object varBinding,
                AliasHeap heap,
                ValueRef rhs,
                boolean rhsIsImmutable,
                int paramCount) {
            if (varBinding == null || rhsIsImmutable || rhs == null || rhs.isEmpty()) {
                return;
            }
            RootSummary exp = heap.exposes(rhs);
            BitSet pBits = new BitSet();
            for (int p = exp.params().nextSetBit(0);
                    p >= 0 && p < paramCount;
                    p = exp.params().nextSetBit(p + 1)) {
                pBits.set(p);
            }
            boolean hasFresh = false;
            for (NodeId id : rhs.nodes()) {
                if (AliasHeapModel.rootOf(id) == null) {
                    hasFresh = true;
                    break;
                }
            }
            boolean hasPureExternal = exp.hasExternal() && exp.outerBindings().isEmpty();
            CaptureInfo.AssignedVarEffect eff =
                    new CaptureInfo.AssignedVarEffect(
                            varBinding,
                            pBits,
                            exp.outerBindings(),
                            exp.hasThis(),
                            hasPureExternal,
                            hasFresh);
            assignedOuterVars.merge(varBinding, eff, CaptureInfo.AssignedVarEffect::join);
        }

        void applyEffects(EffectSet callee) {
            if (!callee.isHermetic()) {
                hermetic = false;
            }
            if (!callee.isDeterministic()) {
                deterministic = false;
            }
            if (!callee.isNothrow()) {
                nothrow = false;
            }
            if (!callee.isThreadsafe()) {
                threadsafe = false;
            }
            if (!callee.terminating()) {
                terminating = false;
            }
        }

        /**
         * Applies effects of a hermetic, deterministic {@code mut} call on a locally-owned target.
         */
        void applyLocallyOwnedMutEffects(EffectSet callee) {
            if (!callee.isHermetic()) {
                hermetic = false;
            }
            if (!callee.isDeterministic()) {
                deterministic = false;
            }
            if (!callee.isNothrow()) {
                nothrow = false;
            }
            if (!callee.isThreadsafe() && (!callee.isHermetic() || !callee.isDeterministic())) {
                threadsafe = false;
            }
            if (!callee.terminating()) {
                terminating = false;
            }
        }

        void applyFrameOwners(
                CallableConfig config,
                Set<Object> readOwners,
                Set<Object> writeOwners,
                EffectDiagnosticPort port) {
            for (Object readOwner : readOwners) {
                if (!Objects.equals(readOwner, config.ownerKey())) {
                    if (config.frameChain().contains(readOwner)) {
                        frameReadOwners.add(readOwner);
                    } else {
                        deterministic = false;
                    }
                }
            }
            for (Object writeOwner : writeOwners) {
                stmtHasSideEffect = true;
                port.checkCaseFrameWrite(null);
                if (!Objects.equals(writeOwner, config.ownerKey())) {
                    threadsafe = false;
                    if (config.frameChain().contains(writeOwner)) {
                        frameWriteOwners.add(writeOwner);
                    } else {
                        hermetic = false;
                        deterministic = false;
                    }
                }
            }
        }
    }

    /**
     * Parametric higher-order callback flow accumulator ({@code BIP027-I4}, {@code BIP052-D13},
     * using {@link NodeId.CallbackReturn} identity tokens in {@link AliasHeap}).
     */
    static final class SymbolicFlowBuilder {
        final boolean enabled;
        final BitSet calledCallbacks = new BitSet();
        final long[][] symParamFlow;
        final boolean[][] symThisFlow;
        final boolean[][] symExtFlow;
        final CallContract.CallbackReturnSink[] returnSinks;
        final BitSet activeCallbackReturns = new BitSet();

        SymbolicFlowBuilder(boolean enabled, int paramCount) {
            this.enabled = enabled;
            this.symParamFlow = enabled ? new long[paramCount][] : null;
            this.symThisFlow = enabled ? new boolean[paramCount][] : null;
            this.symExtFlow = enabled ? new boolean[paramCount][] : null;
            this.returnSinks = new CallContract.CallbackReturnSink[paramCount];
            Arrays.fill(this.returnSinks, CallContract.CallbackReturnSink.DISCARDED);
        }

        ValueRef freshCallbackReturnRef(
                FlowEnv flow, int cbIdx, boolean uniqueResult, boolean immutable) {
            if (immutable || cbIdx < 0 || cbIdx >= returnSinks.length) {
                return ValueRef.EMPTY;
            }
            activeCallbackReturns.set(cbIdx);
            flow.heap = flow.heap.seedCallbackReturn(cbIdx, uniqueResult);
            return ValueRef.of(new NodeId.CallbackReturn(cbIdx));
        }

        void recordCallbackReturnSink(int cbIdx, CallContract.CallbackReturnSink sink) {
            if (cbIdx < 0 || cbIdx >= returnSinks.length || sink == null) {
                return;
            }
            returnSinks[cbIdx] = CallContract.CallbackReturnSink.join(returnSinks[cbIdx], sink);
        }

        boolean recordRefSink(
                AliasHeap heap, ValueRef value, CallContract.CallbackReturnSink sink) {
            if (activeCallbackReturns.isEmpty() || value == null || value.isEmpty()) {
                return false;
            }
            RootSummary exp = heap.exposes(value);
            boolean matched = false;
            for (int cbIdx : exp.callbackReturns()) {
                recordCallbackReturnSink(cbIdx, sink);
                matched = true;
            }
            return matched;
        }

        boolean hasNonDiscardedReturnSinks() {
            for (CallContract.CallbackReturnSink s : returnSinks) {
                if (s != null && !(s instanceof CallContract.CallbackReturnSink.Discarded)) {
                    return true;
                }
            }
            return false;
        }

        void recordCallbackArgFlow(int cbIdx, int slotIdx, AliasHeap heap, ValueRef argRef) {
            if (!enabled || cbIdx < 0 || cbIdx >= symParamFlow.length || slotIdx < 0) {
                return;
            }
            calledCallbacks.set(cbIdx);
            ensureFlowCapacity(cbIdx, slotIdx + 1);
            if (argRef == null || argRef.isEmpty()) {
                return;
            }
            RootSummary exp = heap.exposes(argRef);
            long mask = 0L;
            for (int p = exp.params().nextSetBit(0);
                    p >= 0 && p < 64;
                    p = exp.params().nextSetBit(p + 1)) {
                mask |= (1L << p);
            }
            symParamFlow[cbIdx][slotIdx] |= mask;
            if (exp.hasThis()) {
                symThisFlow[cbIdx][slotIdx] = true;
            }
            if (exp.hasExternalOrOuter()) {
                symExtFlow[cbIdx][slotIdx] = true;
            }
        }

        private void ensureFlowCapacity(int cbIdx, int minSlots) {
            if (symParamFlow[cbIdx] == null || symParamFlow[cbIdx].length < minSlots) {
                symParamFlow[cbIdx] =
                        symParamFlow[cbIdx] == null
                                ? new long[minSlots]
                                : Arrays.copyOf(symParamFlow[cbIdx], minSlots);
                symThisFlow[cbIdx] =
                        symThisFlow[cbIdx] == null
                                ? new boolean[minSlots]
                                : Arrays.copyOf(symThisFlow[cbIdx], minSlots);
                symExtFlow[cbIdx] =
                        symExtFlow[cbIdx] == null
                                ? new boolean[minSlots]
                                : Arrays.copyOf(symExtFlow[cbIdx], minSlots);
            }
        }

        SymbolicEffectSummary build(CallableSummary residual, EffectSet[] defaultCbEffects) {
            return new SymbolicEffectSummary(
                    residual,
                    false,
                    residual.effects(),
                    residual.mutParams().clone(),
                    residual.borrowParams().clone(),
                    residual.readParams().clone(),
                    residual.readsThis(),
                    (BitSet) calledCallbacks.clone(),
                    defaultCbEffects,
                    symParamFlow,
                    symThisFlow,
                    symExtFlow,
                    returnSinks.clone());
        }
    }

    final CallableConfig config;
    final FlowEnv flow = new FlowEnv();
    final EffectAccum accum;
    final SymbolicFlowBuilder symbolic;
    ParallelEffectAnalyzer.BranchContext activeParallelBranch;
    boolean activeThreadsafeCall;

    EffectFlowState(
            CallableConfig config,
            boolean[] mutParams,
            boolean[] borrowParams,
            boolean[] uniqueParams,
            boolean mutThis,
            boolean borrowThis,
            boolean terminating) {
        this.config = config;
        this.accum =
                new EffectAccum(
                        mutParams, borrowParams, uniqueParams, mutThis, borrowThis, terminating);
        this.symbolic = new SymbolicFlowBuilder(config.trackSymbolic(), config.paramCount());
    }
}
