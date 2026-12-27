package org.babblelang.analysis.effects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.effects.AliasHeapModel.AllocResult;
import org.babblelang.analysis.effects.AliasHeapModel.NodeId;
import org.babblelang.analysis.effects.AliasHeapModel.Ownership;
import org.babblelang.analysis.effects.AliasHeapModel.ValueRef;
import org.babblelang.analysis.effects.BorrowLiveness.BorrowConflict;
import org.babblelang.analysis.model.Capability;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link BorrowLiveness} ({@code BIP053} §4.6) and {@link
 * AliasHeap#deepUniquenessFailureReason(ValueRef, Set)} ({@code BIP053} §4.5).
 */
public class BorrowLivenessTestCase {

    private static ValueRef refOf(AllocResult alloc) {
        return ValueRef.of(alloc.allocatedNode());
    }

    @Test
    public void directAndChildBorrowsBlockFreezeWhileLive() {
        AliasHeap h = AliasHeap.EMPTY;
        AllocResult childAlloc = h.allocate(1, false, Ownership.UNIQUE, null);
        h = childAlloc.heap();
        AllocResult holderAlloc = h.allocate(2, false, Ownership.UNIQUE, null);
        h = holderAlloc.heap();
        h = h.writeField(refOf(holderAlloc), "child", refOf(childAlloc), true, false, Set.of());

        ValueRef holderRef = refOf(holderAlloc).withSourceBinding("h");
        ValueRef directBorrow = refOf(holderAlloc).withSourceBinding("v");
        ValueRef childBorrow = refOf(childAlloc).withSourceBinding("c");

        Map<Object, ValueRef> refs = Map.of("h", holderRef, "v", directBorrow, "c", childBorrow);
        Map<Object, Capability> caps =
                Map.of(
                        "h", Capability.MUT_UNIQUE,
                        "v", Capability.CONST_BORROWED,
                        "c", Capability.MUT_BORROWED);

        // Live direct borrow blocks freeze/move of h.
        BorrowConflict direct =
                BorrowLiveness.checkNotBorrowed(
                        h, holderRef, "h", List.of("h", "v"), refs, caps, List.of());
        assertNotNull(direct);
        assertEquals("v", direct.conflictingBinding());
        assertFalse(direct.inFlightOperand());
        assertTrue(direct.shared().containsAll(refOf(holderAlloc).nodes()));

        // Live child borrow intersects reachable(h) and blocks freeze/move of h.
        BorrowConflict child =
                BorrowLiveness.checkNotBorrowed(
                        h, holderRef, "h", List.of("c"), refs, caps, List.of());
        assertNotNull(child);
        assertEquals("c", child.conflictingBinding());
        assertFalse(child.inFlightOperand());
        assertEquals(refOf(childAlloc).nodes(), child.shared());

        // Once both borrows are dead (absent from liveBindingsAfter), h can be moved/frozen.
        assertNull(
                BorrowLiveness.checkNotBorrowed(
                        h, holderRef, "h", List.of("h"), refs, caps, List.of()));
    }

    @Test
    public void nonBorrowedAndDisjointBindingsDoNotConflict() {
        AliasHeap h = AliasHeap.EMPTY;
        AllocResult a = h.allocate(10, false, Ownership.UNIQUE, null);
        h = a.heap();
        AllocResult b = h.allocate(11, false, Ownership.UNIQUE, null);
        h = b.heap();

        ValueRef aRef = refOf(a);
        ValueRef bRef = refOf(b);
        Map<Object, ValueRef> refs =
                Map.of(
                        "a", aRef,
                        "b", bRef,
                        "sharedA", aRef,
                        "movedBorrow", new ValueRef(aRef.nodes(), true, null));
        Map<Object, Capability> caps =
                Map.of(
                        "a", Capability.MUT_UNIQUE,
                        "b", Capability.CONST_BORROWED,
                        "sharedA", Capability.MUT_SHARED,
                        "movedBorrow", Capability.CONST_BORROWED);

        assertNull(
                BorrowLiveness.checkNotBorrowed(
                        h,
                        aRef,
                        "a",
                        List.of("a", "b", "sharedA", "movedBorrow", "missing"),
                        refs,
                        caps,
                        List.of()));

        // Null / moved / empty targets never report a borrow conflict.
        assertNull(
                BorrowLiveness.checkNotBorrowed(null, aRef, "a", List.of("b"), refs, caps, null));
        assertNull(BorrowLiveness.checkNotBorrowed(h, null, "a", List.of("b"), refs, caps, null));
        assertNull(
                BorrowLiveness.checkNotBorrowed(
                        h, ValueRef.EMPTY, "a", List.of("b"), refs, caps, null));
        assertNull(
                BorrowLiveness.checkNotBorrowed(
                        h,
                        new ValueRef(aRef.nodes(), true, null),
                        "a",
                        List.of("b"),
                        refs,
                        caps,
                        null));
    }

    @Test
    public void inFlightOperandBlocksFreezeEvenWithNoNamedBorrowBinding() {
        // Models: sneaky(borrowChild(h), freeze(h))
        AliasHeap h = AliasHeap.EMPTY;
        AllocResult child = h.allocate(20, false, Ownership.UNIQUE, null);
        h = child.heap();
        AllocResult holder = h.allocate(21, false, Ownership.UNIQUE, null);
        h = holder.heap();
        h = h.writeField(refOf(holder), "child", refOf(child), true, false, Set.of());

        ValueRef holderRef = refOf(holder).withSourceBinding("h");

        // In-flight ref pointing at child conflicts with freezing h.
        BorrowConflict conflict =
                BorrowLiveness.checkNotBorrowed(
                        h,
                        holderRef,
                        "h",
                        List.of(),
                        Map.of(),
                        Map.of(),
                        List.of(ValueRef.EMPTY, holderRef, refOf(child)));
        assertNotNull(conflict);
        assertNull(conflict.conflictingBinding());
        assertTrue(conflict.inFlightOperand());
        assertEquals(refOf(child).nodes(), conflict.shared());

        // In-flight ref of the target binding itself (or a disjoint object) does not conflict.
        AllocResult other = h.allocate(22, false, Ownership.UNIQUE, null);
        h = other.heap();
        assertNull(
                BorrowLiveness.checkNotBorrowed(
                        h,
                        holderRef,
                        "h",
                        List.of(),
                        Map.of(),
                        Map.of(),
                        List.of(
                                holderRef,
                                refOf(other),
                                new ValueRef(refOf(child).nodes(), true, null))));
    }

    @Test
    public void deepUniquenessFailureReasonAgreesWithIsDeeplyUniqueAndReportsPaths() {
        AliasHeap h = AliasHeap.EMPTY;
        AllocResult sharedBox = h.allocate(30, false, Ownership.SHARED, null);
        h = sharedBox.heap();
        AllocResult localFresh = h.allocate(31, false, Ownership.LOCAL_FRESH, null);
        h = localFresh.heap();
        AllocResult leafUnique = h.allocate(32, false, Ownership.UNIQUE, null);
        h = leafUnique.heap();
        AllocResult holder = h.allocate(33, false, Ownership.UNIQUE, null);
        h = holder.heap();

        // Clean deeply unique graph -> null reason.
        h = h.writeField(refOf(holder), "ok", refOf(leafUnique), true, false, Set.of());
        assertConsistent(h, refOf(holder), Set.of(), true, null);
        assertConsistent(h, ValueRef.EMPTY, Set.of(), true, null);

        // Moved or null ref.
        assertConsistent(h, null, Set.of(), false, "value has already been moved");
        assertConsistent(
                h,
                new ValueRef(refOf(holder).nodes(), true, null),
                Set.of(),
                false,
                "value has already been moved");

        // Root itself is SHARED or LOCAL_FRESH.
        assertConsistent(h, refOf(sharedBox), Set.of(), false, "reaches a shared mutable value");
        assertConsistent(h, refOf(localFresh), Set.of(), false, "reaches a non-unique value");

        // Root or nested field pinned by a live closure.
        Set<NodeId> pinnedRoot = refOf(holder).nodes();
        assertConsistent(h, refOf(holder), pinnedRoot, false, "captured by a live closure");
        Set<NodeId> pinnedLeaf = refOf(leafUnique).nodes();
        assertConsistent(
                h, refOf(holder), pinnedLeaf, false, "field ok is captured by a live closure");

        // Multi-hop field path: holder.ok.current -> leaf2 (pinned).
        AllocResult leaf2 = h.allocate(34, false, Ownership.UNIQUE, null);
        AliasHeap hNested = leaf2.heap();
        hNested =
                hNested.writeField(
                        refOf(leafUnique), "current", refOf(leaf2), true, false, Set.of());
        assertConsistent(hNested, refOf(holder), Set.of(), true, null);
        assertConsistent(
                hNested,
                refOf(holder),
                refOf(leaf2).nodes(),
                false,
                "field ok.current is captured by a live closure");

        // Demoting leaf2 to SHARED while holder stays UNIQUE reports nested shared field path.
        AliasHeap hNestedShared = hNested.demoteReachable(refOf(leaf2).nodes(), Ownership.SHARED);
        assertConsistent(
                hNestedShared,
                refOf(holder),
                Set.of(),
                false,
                "field ok.current reaches a shared mutable value");

        // Direct write of SHARED into UNIQUE holder demotes holder to LOCAL_FRESH.
        AllocResult h2Alloc = h.allocate(35, false, Ownership.UNIQUE, null);
        AliasHeap h2 = h2Alloc.heap();
        h2 = h2.writeField(refOf(h2Alloc), "current", refOf(sharedBox), false, false, Set.of());
        assertConsistent(h2, refOf(h2Alloc), Set.of(), false, "reaches a non-unique value");

        // Indexed element and unindexed element paths on UNIQUE containers.
        AllocResult listAlloc = h.allocate(36, false, Ownership.UNIQUE, null);
        AliasHeap hList = listAlloc.heap();
        hList = hList.writeElement(refOf(listAlloc), 0, refOf(leafUnique), true, Set.of());
        assertConsistent(hList, refOf(listAlloc), Set.of(), true, null);
        assertConsistent(
                hList,
                refOf(listAlloc),
                refOf(leafUnique).nodes(),
                false,
                "element [0] is captured by a live closure");

        AllocResult bagAlloc = h.allocate(37, false, Ownership.UNIQUE, null);
        AliasHeap hBag = bagAlloc.heap();
        hBag = hBag.writeElement(refOf(bagAlloc), null, refOf(leafUnique), true, Set.of());
        assertConsistent(hBag, refOf(bagAlloc), Set.of(), true, null);
        assertConsistent(
                hBag,
                refOf(bagAlloc),
                refOf(leafUnique).nodes(),
                false,
                "an element is captured by a live closure");

        // Nested element path inside a field: holder.items[0] and holder.bag[*].
        AliasHeap hWithList =
                hList.writeField(refOf(holder), "items", refOf(listAlloc), true, false, Set.of());
        assertConsistent(
                hWithList,
                refOf(holder),
                refOf(leafUnique).nodes(),
                false,
                "field ok is captured by a live closure");

        AllocResult containerOnly = hList.allocate(38, false, Ownership.UNIQUE, null);
        AliasHeap hC =
                containerOnly
                        .heap()
                        .writeField(
                                refOf(containerOnly),
                                "items",
                                refOf(listAlloc),
                                true,
                                false,
                                Set.of());
        assertConsistent(
                hC,
                refOf(containerOnly),
                refOf(leafUnique).nodes(),
                false,
                "field items[0] is captured by a live closure");

        AllocResult bagHolder = hBag.allocate(39, false, Ownership.UNIQUE, null);
        AliasHeap hB =
                bagHolder
                        .heap()
                        .writeField(
                                refOf(bagHolder), "bag", refOf(bagAlloc), true, false, Set.of());
        assertConsistent(
                hB,
                refOf(bagHolder),
                refOf(leafUnique).nodes(),
                false,
                "field bag[*] is captured by a live closure");

        // Wildcard field path (root wildcard and nested field.*)
        AllocResult wildHost = h.allocate(40, false, Ownership.UNIQUE, null);
        AliasHeap hWild =
                wildHost.heap()
                        .havocMutGraph(
                                null,
                                refOf(wildHost),
                                refOf(leafUnique).nodes(),
                                false,
                                false,
                                true);
        assertNull(BorrowLiveness.deepUniquenessFailureReason(hWild, refOf(wildHost), null));
        assertEquals(
                "a field is captured by a live closure",
                BorrowLiveness.deepUniquenessFailureReason(
                        hWild, refOf(wildHost), refOf(leafUnique).nodes()));
        AllocResult wildOuter = hWild.allocate(42, false, Ownership.UNIQUE, null);
        AliasHeap hWildOuter =
                wildOuter
                        .heap()
                        .writeField(refOf(wildOuter), "w", refOf(wildHost), true, false, Set.of());
        assertEquals(
                "field w.* is captured by a live closure",
                BorrowLiveness.deepUniquenessFailureReason(
                        hWildOuter, refOf(wildOuter), refOf(leafUnique).nodes()));
        assertNull(BorrowLiveness.deepUniquenessFailureReason(null, refOf(wildHost), null));

        // ownedReachable skips sub-nodes rooted at Param/External/SHARED
        AliasHeap hParam = AliasHeap.EMPTY.seedParam(0, false);
        AllocResult ownerWithParam = hParam.allocate(41, false, Ownership.UNIQUE, null);
        AliasHeap hMix =
                ownerWithParam
                        .heap()
                        .writeField(
                                refOf(ownerWithParam),
                                "p",
                                ValueRef.of(new NodeId.Param(0)),
                                false,
                                false,
                                Set.of());
        // Borrowing param 0 does NOT count as borrowing ownerWithParam's own nodes.
        assertNull(
                BorrowLiveness.checkNotBorrowed(
                        hMix,
                        refOf(ownerWithParam),
                        "o",
                        List.of("pb"),
                        Map.of("pb", ValueRef.of(new NodeId.Param(0))),
                        Map.of("pb", Capability.CONST_BORROWED),
                        List.of()));
    }

    private static void assertConsistent(
            AliasHeap heap,
            ValueRef ref,
            Set<NodeId> pinned,
            boolean expectedUnique,
            String expectedReason) {
        assertEquals(expectedUnique, heap.isDeeplyUnique(ref, pinned));
        String reason = heap.deepUniquenessFailureReason(ref, pinned);
        assertEquals(expectedUnique, reason == null, "reason mismatch: " + reason);
        assertEquals(expectedReason, reason);
    }
}
