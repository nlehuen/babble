package org.babblelang.analysis;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.babblelang.analysis.AliasHeap.HeapNode;
import org.babblelang.analysis.AliasHeap.NodeId;
import org.babblelang.analysis.AliasHeap.Ownership;
import org.babblelang.analysis.AliasHeap.ValueRef;
import org.babblelang.analysis.model.Capability;

/**
 * Intra-procedural borrow liveness and deep-uniqueness diagnostic witnesses ({@code BIP053} §4.5,
 * §4.6).
 *
 * <p>Combines backward {@link org.babblelang.analysis.typed.Liveness} with {@link AliasHeap} and
 * {@link CoreEffectAnalyzer}'s in-flight expression operand stack: while any live {@code @BORROWED}
 * binding (other than the target itself) or any already-evaluated operand of an unfinished
 * expression reaches a node in the target's mutable graph ({@code reachable(H, other) ∩
 * reachable(H, target) ≠ ∅}), the target cannot be moved, frozen, or transferred into a {@code
 * unique} slot.
 *
 * <p>AST-free and reflection-free.
 */
final class BorrowLiveness {
    private BorrowLiveness() {}

    /**
     * Witness for a {@code BorrowLiveness} violation (§4.6): the conflicting live borrowed binding
     * (or {@code null} when the conflict comes from an in-flight expression operand) together with
     * the intersecting {@link NodeId}s.
     */
    record BorrowConflict(Object conflictingBinding, boolean inFlightOperand, Set<NodeId> shared) {}

    /**
     * Checks that no live {@code @BORROWED} binding (other than {@code targetBinding}) and no
     * in-flight expression operand reaches any node in {@code targetRef}'s reachable graph.
     *
     * <p>Returns {@code null} when the target is free of live borrows, or a {@link BorrowConflict}
     * witness naming the first conflicting borrow or in-flight operand.
     */
    static BorrowConflict checkNotBorrowed(
            AliasHeap heap,
            ValueRef targetRef,
            Object targetBinding,
            Collection<?> liveBindingsAfter,
            Map<Object, ValueRef> bindingRefs,
            Map<Object, Capability> bindingCaps,
            Collection<ValueRef> inFlightRefs) {
        if (heap == null || targetRef == null || targetRef.moved() || targetRef.nodes().isEmpty()) {
            return null;
        }
        Set<NodeId> targetReach = ownedReachable(heap, targetRef.nodes());
        if (targetReach.isEmpty()) {
            return null;
        }
        if (liveBindingsAfter != null && bindingRefs != null && bindingCaps != null) {
            for (Object other : liveBindingsAfter) {
                if (Objects.equals(other, targetBinding)) {
                    continue;
                }
                Capability cap = bindingCaps.get(other);
                if (cap == null || !cap.isBorrowed()) {
                    continue;
                }
                ValueRef otherRef = bindingRefs.get(other);
                if (otherRef == null || otherRef.moved() || otherRef.nodes().isEmpty()) {
                    continue;
                }
                Set<NodeId> overlap = intersectReachable(heap, otherRef.nodes(), targetReach);
                if (!overlap.isEmpty()) {
                    return new BorrowConflict(other, false, overlap);
                }
            }
        }
        if (inFlightRefs != null) {
            for (ValueRef inflight : inFlightRefs) {
                if (inflight == null
                        || inflight == targetRef
                        || inflight.moved()
                        || inflight.nodes().isEmpty()) {
                    continue;
                }
                // Skip an in-flight ref that is literally the target binding itself.
                if (targetBinding != null
                        && Objects.equals(inflight.sourceBinding(), targetBinding)) {
                    continue;
                }
                Set<NodeId> overlap = intersectReachable(heap, inflight.nodes(), targetReach);
                if (!overlap.isEmpty()) {
                    return new BorrowConflict(null, true, overlap);
                }
            }
        }
        return null;
    }

    /**
     * Returns the subset of nodes reachable from {@code targetRoots} that belong to {@code target}
     * itself (its root nodes, owned {@code UNIQUE}/{@code LOCAL_FRESH} sub-nodes, and projections
     * rooted at them), excluding pre-existing {@code SHARED}/{@code This}/{@code Param}/{@code
     * External} nodes that {@code target} merely points to as elements or fields.
     */
    private static Set<NodeId> ownedReachable(AliasHeap heap, Set<NodeId> targetRoots) {
        Set<NodeId> all = heap.reachable(targetRoots, false);
        Set<NodeId> owned = new LinkedHashSet<>();
        for (NodeId id : all) {
            if (targetRoots.contains(id)) {
                owned.add(id);
                continue;
            }
            NodeId root = AliasHeap.rootOf(id);
            if (root != null && !targetRoots.contains(root)) {
                // Node is rooted at This/Param/External/OuterBinding, not owned by target.
                continue;
            }
            HeapNode n = heap.node(id);
            if (n == null || n.ownership() != Ownership.SHARED) {
                owned.add(id);
            }
        }
        return owned;
    }

    private static Set<NodeId> intersectReachable(
            AliasHeap heap, Set<NodeId> otherRoots, Set<NodeId> targetReach) {
        Set<NodeId> otherReach = heap.reachable(otherRoots, false);
        Set<NodeId> overlap = null;
        for (NodeId id : otherReach) {
            if (targetReach.contains(id)) {
                if (overlap == null) {
                    overlap = new LinkedHashSet<>();
                }
                overlap.add(id);
            }
        }
        return overlap != null ? overlap : Set.of();
    }

    /**
     * Explains why {@link AliasHeap#isDeeplyUnique(ValueRef, Set)} failed for {@code ref}, or
     * returns {@code null} when {@code ref} is deeply unique (§4.5).
     *
     * <p>Performs a breadth-first walk from {@code ref.nodes()} to report the shortest field or
     * element path leading to a non-{@code UNIQUE} or closure-pinned node (for example, {@code
     * "field current reaches a shared mutable value"} or {@code "captured by a live closure"}).
     */
    static String deepUniquenessFailureReason(
            AliasHeap heap, ValueRef ref, Set<NodeId> pinnedNodes) {
        if (ref == null || ref.moved()) {
            return "value has already been moved";
        }
        if (ref.nodes().isEmpty() || heap == null) {
            return null;
        }
        Set<NodeId> pinned = pinnedNodes != null ? pinnedNodes : Set.of();
        Deque<Step> work = new ArrayDeque<>();
        Set<NodeId> seen = new LinkedHashSet<>();
        for (NodeId root : ref.nodes()) {
            if (seen.add(root)) {
                work.add(new Step(root, ""));
            }
        }
        while (!work.isEmpty()) {
            Step step = work.removeFirst();
            HeapNode n = heap.node(step.id());
            if (pinned.contains(step.id())) {
                return step.path().isEmpty()
                        ? "captured by a live closure"
                        : step.path() + " is captured by a live closure";
            }
            if (n == null || n.ownership() != Ownership.UNIQUE) {
                String why =
                        (n != null && n.ownership() == Ownership.LOCAL_FRESH)
                                ? "reaches a non-unique value"
                                : "reaches a shared mutable value";
                return step.path().isEmpty() ? why : step.path() + " " + why;
            }
            for (Map.Entry<String, Set<NodeId>> e : n.fields().entrySet()) {
                String nextPath =
                        step.path().isEmpty()
                                ? "field " + e.getKey()
                                : step.path() + "." + e.getKey();
                enqueueAll(work, seen, e.getValue(), nextPath);
            }
            if (!n.wildcardFields().isEmpty()) {
                String nextPath = step.path().isEmpty() ? "a field" : step.path() + ".*";
                enqueueAll(work, seen, n.wildcardFields(), nextPath);
            }
            if (!n.elements().isEmpty()) {
                String nextPath = step.path().isEmpty() ? "an element" : step.path() + "[*]";
                enqueueAll(work, seen, n.elements(), nextPath);
            }
            for (Map.Entry<Object, Set<NodeId>> e : n.indexedElements().entrySet()) {
                String nextPath =
                        step.path().isEmpty()
                                ? "element [" + e.getKey() + "]"
                                : step.path() + "[" + e.getKey() + "]";
                enqueueAll(work, seen, e.getValue(), nextPath);
            }
        }
        return null;
    }

    private static void enqueueAll(
            Deque<Step> work, Set<NodeId> seen, Set<NodeId> targets, String nextPath) {
        for (NodeId t : targets) {
            if (seen.add(t)) {
                work.addLast(new Step(t, nextPath));
            }
        }
    }

    private record Step(NodeId id, String path) {}
}
