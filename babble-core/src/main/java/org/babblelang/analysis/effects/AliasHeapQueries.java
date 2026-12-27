package org.babblelang.analysis.effects;

import static org.babblelang.analysis.effects.AliasHeapModel.*;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Read-only reachability, root-exposure, upward-ownership, shell-encapsulation, and borrow/alias
 * queries over {@link AliasHeap} ({@code BIP053} §5.3, {@code BIP098-D4}).
 */
final class AliasHeapQueries {
    private AliasHeapQueries() {}

    // ---------------------------------------------------------------- queries (§5.3 rules 7 & 9)

    /**
     * Standard BFS reachability from {@code start}; {@code shallow == true} returns {@code start}.
     */
    static Set<NodeId> reachable(AliasHeap heap, Set<NodeId> start, boolean shallow) {
        return reachableWithMode(heap, start, shallow, true, true);
    }

    static Set<NodeId> reachableWithMode(
            AliasHeap heap,
            Set<NodeId> start,
            boolean shallow,
            boolean includeExternal,
            boolean expandExternal) {
        if (start == null || start.isEmpty()) {
            return Set.of();
        }
        if (shallow && includeExternal) {
            return start;
        }
        Set<NodeId> visited = new LinkedHashSet<>();
        Deque<NodeId> work = new ArrayDeque<>();
        enqueueWithMode(start, visited, work, includeExternal, expandExternal);
        if (shallow) {
            return visited;
        }
        while (!work.isEmpty()) {
            NodeId id = work.poll();
            HeapNode n = heap.nodes().get(id);
            if (n == null) {
                continue;
            }
            for (Set<NodeId> targets : n.fields().values()) {
                enqueueWithMode(targets, visited, work, includeExternal, expandExternal);
            }
            enqueueWithMode(n.wildcardFields(), visited, work, includeExternal, expandExternal);
            enqueueWithMode(n.elements(), visited, work, includeExternal, expandExternal);
            for (Set<NodeId> targets : n.indexedElements().values()) {
                enqueueWithMode(targets, visited, work, includeExternal, expandExternal);
            }
            if (n.captures() != null) {
                for (CaptureInfo.CapturedSlot slot : n.captures().slots()) {
                    enqueueWithMode(
                            slot.targetNodes(), visited, work, includeExternal, expandExternal);
                }
            }
        }
        return visited;
    }

    private static void enqueueWithMode(
            Set<NodeId> targets,
            Set<NodeId> visited,
            Deque<NodeId> work,
            boolean includeExternal,
            boolean expandExternal) {
        for (NodeId t : targets) {
            boolean isExt = t instanceof NodeId.External;
            if (isExt && !includeExternal) {
                continue;
            }
            if (visited.add(t) && (!isExt || expandExternal)) {
                work.add(t);
            }
        }
    }

    private static void enqueueAll(Set<NodeId> targets, Set<NodeId> visited, Deque<NodeId> work) {
        for (NodeId t : targets) {
            if (visited.add(t)) {
                work.add(t);
            }
        }
    }

    /** Returns every non-null root exposed by {@code ref} (downward reachability, §5.3 rule 7). */
    static RootSummary exposes(AliasHeap heap, ValueRef ref) {
        if (ref == null || ref.nodes().isEmpty()) {
            return RootSummary.EMPTY;
        }
        return summarizeNodes(reachable(heap, ref.nodes(), false));
    }

    /**
     * Returns all {@code private} fields of {@code this} exposed by {@code ref}, detecting both
     * {@code FieldProj(This, f)} AND any node reachable from {@code H[This].fields[f]} (Law 15).
     */
    static Set<String> exposedPrivateThisFields(AliasHeap heap, ValueRef ref) {
        if (ref == null || ref.nodes().isEmpty()) {
            return Set.of();
        }
        Set<NodeId> reach = reachable(heap, ref.nodes(), false);
        Set<String> exposed = null;
        for (NodeId id : reach) {
            if (id instanceof NodeId.FieldProj fp && fp.parent() instanceof NodeId.This) {
                if (exposed == null) {
                    exposed = new LinkedHashSet<>();
                }
                exposed.add(fp.field());
            }
        }
        HeapNode thisNode = heap.nodes().get(NodeId.This.INSTANCE);
        if (thisNode != null && !thisNode.fields().isEmpty()) {
            for (Map.Entry<String, Set<NodeId>> e : thisNode.fields().entrySet()) {
                Set<NodeId> fieldReach = reachable(heap, e.getValue(), false);
                for (NodeId fn : fieldReach) {
                    if (reach.contains(fn)) {
                        if (exposed == null) {
                            exposed = new LinkedHashSet<>();
                        }
                        exposed.add(e.getKey());
                        break;
                    }
                }
            }
        }
        return exposed != null ? exposed : Set.of();
    }

    /**
     * Returns whose state a mutation of {@code targetNodes} changes via upward reachability through
     * reverse edges (§5.3 rule 7, Law 8).
     */
    static RootSummary owners(AliasHeap heap, Set<NodeId> targetNodes, boolean shallow) {
        if (targetNodes == null || targetNodes.isEmpty()) {
            return RootSummary.EMPTY;
        }
        Set<NodeId> seed =
                shallow ? targetNodes : reachableWithMode(heap, targetNodes, false, true, false);
        Map<NodeId, Set<NodeId>> rev = buildReverseAdjacency(heap);
        Set<NodeId> ancestors = new LinkedHashSet<>(seed);
        Deque<NodeId> work = new ArrayDeque<>(seed);
        while (!work.isEmpty()) {
            NodeId cur = work.poll();
            Set<NodeId> parents = rev.get(cur);
            if (parents != null) {
                enqueueAll(parents, ancestors, work);
            }
        }
        return summarizeNodes(ancestors);
    }

    /**
     * Returns {@code true} iff a shallow mutation of {@code targetNodes} is confined to {@code
     * this} itself and shell-encapsulated {@code private} fields of {@code this} (§5.3 rule 1, Law
     * 15), keeping {@code deepMutThis == false}.
     */
    static boolean isConfinedToEncapsulatedThis(
            AliasHeap heap,
            Set<NodeId> targetNodes,
            boolean shallow,
            Predicate<String> isEncapsulatedField) {
        if (!shallow || targetNodes == null || targetNodes.isEmpty()) {
            return false;
        }
        RootSummary own = owners(heap, targetNodes, true);
        if (!own.hasThis() || !own.params().isEmpty() || own.hasExternalOrOuter()) {
            return false;
        }
        HeapNode thisNode = heap.nodes().get(NodeId.This.INSTANCE);
        Set<NodeId> encapsulatedTargets = new HashSet<>();
        if (thisNode != null) {
            for (Map.Entry<String, Set<NodeId>> e : thisNode.fields().entrySet()) {
                if (isEncapsulatedField.test(e.getKey())) {
                    encapsulatedTargets.addAll(e.getValue());
                }
            }
        }
        for (NodeId id : targetNodes) {
            if (id instanceof NodeId.This) {
                continue;
            }
            if (id instanceof NodeId.FieldProj fp
                    && fp.parent() instanceof NodeId.This
                    && isEncapsulatedField.test(fp.field())) {
                continue;
            }
            if (id instanceof NodeId.AllocSite && encapsulatedTargets.contains(id)) {
                continue;
            }
            return false;
        }
        return true;
    }

    /**
     * Shallow/deep static aliasing check for call-site exclusivity ({@code BIP007-D9}, §5.3 rule
     * 7).
     */
    static boolean staticallyAliases(
            AliasHeap heap, ValueRef a, boolean aShallow, ValueRef b, boolean bShallow) {
        return BorrowLiveness.staticallyAliases(heap, a, aShallow, b, bShallow);
    }

    static Set<NodeId> reachableForExclusivity(AliasHeap heap, Set<NodeId> start, boolean shallow) {
        return reachableWithMode(heap, start, shallow, false, false);
    }

    /**
     * Sound may-alias query used where soundness depends on the answer ({@code for}-loop
     * certification, §5.3 rule 7, Law 13).
     */
    static boolean mayAlias(AliasHeap heap, ValueRef a, ValueRef b) {
        return BorrowLiveness.mayAlias(heap, a, b);
    }

    /**
     * Deep sole-ownership check gating {@code freeze} and transfers into {@code unique} slots
     * (§4.5, §5.3 rule 7, {@code BIP101-D1}).
     */
    static boolean isDeeplyUnique(AliasHeap heap, ValueRef ref, Set<NodeId> pinnedNodes) {
        return BorrowLiveness.isDeeplyUnique(heap, ref, pinnedNodes);
    }

    /**
     * Shortest field/element path explaining why {@link #isDeeplyUnique(AliasHeap, ValueRef, Set)}
     * failed, or {@code null} when deeply unique ({@code BIP053} §4.5).
     */
    static String deepUniquenessFailureReason(
            AliasHeap heap, ValueRef ref, Set<NodeId> pinnedNodes) {
        return BorrowLiveness.deepUniquenessFailureReason(heap, ref, pinnedNodes);
    }

    /**
     * Returns {@code true} iff every node in {@code ref} is {@code UNIQUE} or {@code LOCAL_FRESH}.
     */
    static boolean isOwnedShell(AliasHeap heap, ValueRef ref) {
        if (ref == null || ref.moved() || ref.nodes().isEmpty()) {
            return false;
        }
        for (NodeId id : ref.nodes()) {
            HeapNode n = heap.nodes().get(id);
            if (n == null || n.ownership() == Ownership.SHARED) {
                return false;
            }
        }
        return true;
    }

    /**
     * Returns {@code true} iff every node in {@code ref} is {@code LOCAL_FRESH} (and not {@code
     * UNIQUE}).
     */
    static boolean isLocalFreshShell(AliasHeap heap, ValueRef ref) {
        if (ref == null || ref.moved() || ref.nodes().isEmpty()) {
            return false;
        }
        boolean anyLocalFresh = false;
        for (NodeId id : ref.nodes()) {
            HeapNode n = heap.nodes().get(id);
            if (n == null || n.ownership() == Ownership.SHARED) {
                return false;
            }
            if (n.ownership() == Ownership.LOCAL_FRESH) {
                anyLocalFresh = true;
            }
        }
        return anyLocalFresh;
    }

    /**
     * Collects all nodes pinned by closures reachable from live bindings or in-flight operands
     * (§5.3 rule 9, Law 14).
     */
    static Set<NodeId> pinnedNodes(
            AliasHeap heap,
            Collection<?> liveBindings,
            Map<Object, ValueRef> env,
            Collection<ValueRef> inFlightRefs) {
        return BorrowLiveness.pinnedNodes(heap, liveBindings, env, inFlightRefs);
    }

    /** Resolves a captured slot against the current {@code env} (for captured {@code var}s). */
    static Set<NodeId> resolveCapturedSlotNodes(
            CaptureInfo.CapturedSlot slot, Map<Object, ValueRef> env) {
        if (slot.varBinding() != null && env != null) {
            ValueRef cur = env.get(slot.varBinding());
            if (cur != null && !cur.moved() && !cur.nodes().isEmpty()) {
                return cur.nodes();
            }
        }
        return slot.targetNodes();
    }

    /** Collects combined {@link CaptureInfo} across all nodes in {@code ref}. */
    static CaptureInfo captureOf(AliasHeap heap, ValueRef ref) {
        if (ref == null || ref.nodes().isEmpty()) {
            return null;
        }
        CaptureInfo combined = null;
        for (NodeId id : ref.nodes()) {
            HeapNode n = heap.nodes().get(id);
            if (n != null && n.captures() != null) {
                combined = CaptureInfo.join(combined, n.captures());
            }
        }
        return combined;
    }

    private static Map<NodeId, Set<NodeId>> buildReverseAdjacency(AliasHeap heap) {
        Map<NodeId, Set<NodeId>> rev = new HashMap<>(heap.nodes().size());
        for (HeapNode n : heap.nodes().values()) {
            NodeId src = n.id();
            for (Set<NodeId> targets : n.fields().values()) {
                addReverse(rev, src, targets);
            }
            addReverse(rev, src, n.wildcardFields());
            addReverse(rev, src, n.elements());
            for (Set<NodeId> targets : n.indexedElements().values()) {
                addReverse(rev, src, targets);
            }
            if (n.captures() != null) {
                for (CaptureInfo.CapturedSlot slot : n.captures().slots()) {
                    addReverse(rev, src, slot.targetNodes());
                }
            }
        }
        return rev;
    }
}
