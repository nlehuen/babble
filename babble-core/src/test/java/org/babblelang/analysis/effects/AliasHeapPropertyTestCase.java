package org.babblelang.analysis.effects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.effects.AliasHeapModel.AllocResult;
import org.babblelang.analysis.effects.AliasHeapModel.NodeId;
import org.babblelang.analysis.effects.AliasHeapModel.Ownership;
import org.babblelang.analysis.effects.AliasHeapModel.ReadResult;
import org.babblelang.analysis.effects.AliasHeapModel.RootSummary;
import org.babblelang.analysis.effects.AliasHeapModel.ValueRef;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.typed.StructuredFlow;
import org.junit.jupiter.api.Test;

/**
 * Deterministic Tier-3 white-box property suite verifying all 15 algebraic and soundness laws of
 * {@link AliasHeap} and {@link CaptureInfo} ({@code BIP053-I2} §5.4).
 */
class AliasHeapPropertyTestCase {

    // Law 1: Join commutativity, associativity, idempotence, and monotonicity.
    @Test
    void law01_joinCommutativityAssociativityIdempotenceAndMonotonicity() {
        AliasHeap h1 = AliasHeap.EMPTY.seedParam(0, true);
        AllocResult a1 = h1.allocate(10, false, Ownership.UNIQUE, null);
        h1 =
                a1.heap()
                        .writeElement(
                                ValueRef.of(a1.allocatedNode()),
                                0,
                                ValueRef.of(new NodeId.Param(0)),
                                true,
                                Set.of());

        AliasHeap h2 = AliasHeap.EMPTY.seedParam(0, false);
        AllocResult a2 = h2.allocate(10, false, Ownership.LOCAL_FRESH, null);
        h2 =
                a2.heap()
                        .writeField(
                                ValueRef.of(a2.allocatedNode()),
                                "x",
                                ValueRef.EXTERNAL,
                                false,
                                false,
                                Set.of());

        AliasHeap h3 = AliasHeap.EMPTY.seedThis();
        AllocResult a3 = h3.allocate(10, false, Ownership.SHARED, null);
        h3 =
                a3.heap()
                        .writeField(
                                ValueRef.of(a3.allocatedNode()),
                                "y",
                                ValueRef.THIS,
                                false,
                                false,
                                Set.of());

        List<AliasHeap> samples = List.of(AliasHeap.EMPTY, h1, h2, h3);
        for (AliasHeap a : samples) {
            assertEquals(a, AliasHeap.join(a, a), "idempotence");
            for (AliasHeap b : samples) {
                AliasHeap ab = AliasHeap.join(a, b);
                AliasHeap ba = AliasHeap.join(b, a);
                assertEquals(ab, ba, "commutativity");
                assertEquals(ab, AliasHeap.join(ab, a), "monotonicity left");
                assertEquals(ab, AliasHeap.join(ab, b), "monotonicity right");
                for (AliasHeap c : samples) {
                    assertEquals(
                            AliasHeap.join(AliasHeap.join(a, b), c),
                            AliasHeap.join(a, AliasHeap.join(b, c)),
                            "associativity");
                }
            }
        }
    }

    // Law 2: Sound strong update drops replaced alias from reachable(p).
    @Test
    void law02_soundStrongUpdateDropsPreviousAlias() {
        AliasHeap h = AliasHeap.EMPTY.seedParam(0, false); // b = Param(0)
        AllocResult pAlloc = h.allocate(1, false, Ownership.UNIQUE, null);
        h = pAlloc.heap();
        ValueRef p = ValueRef.of(pAlloc.allocatedNode());
        ValueRef b = ValueRef.of(new NodeId.Param(0));

        // p.a = b (strong update, demotes p from UNIQUE -> LOCAL_FRESH because b is SHARED)
        h = h.writeField(p, "a", b, false, false, Set.of());
        assertEquals(Ownership.LOCAL_FRESH, h.node(pAlloc.allocatedNode()).ownership());
        assertTrue(h.reachable(p.nodes(), false).contains(new NodeId.Param(0)));

        // p.a = Box(4) (strong update on LOCAL_FRESH, !summary, unpinned -> drops b!)
        AllocResult box4 = h.allocate(2, false, Ownership.UNIQUE, null);
        h =
                box4.heap()
                        .writeField(
                                p, "a", ValueRef.of(box4.allocatedNode()), true, false, Set.of());
        assertFalse(h.reachable(p.nodes(), false).contains(new NodeId.Param(0)));
        // Ownership never rises back up from LOCAL_FRESH to UNIQUE
        assertEquals(Ownership.LOCAL_FRESH, h.node(pAlloc.allocatedNode()).ownership());

        ReadResult readPa = h.readField(p, "a", false);
        assertFalse(readPa.heap().staticallyAliases(readPa.value(), false, b, false));
    }

    // Law 3: Weak-update fallback on summary, SHARED, multi-node, and pinned bases.
    @Test
    void law03_weakUpdateFallbackOnSummarySharedMultiNodeAndPinned() {
        ValueRef b = ValueRef.of(new NodeId.Param(0));
        ValueRef fresh2 = ValueRef.of(new NodeId.AllocSite(2, true));

        // 1. Summary base
        AliasHeap hSum =
                AliasHeap.EMPTY.seedParam(0, false).ensureSummarizedAlloc(1, Ownership.UNIQUE);
        ValueRef sumRef = ValueRef.of(new NodeId.AllocSite(1, false));
        hSum = hSum.writeField(sumRef, "a", b, false, false, Set.of());
        hSum = hSum.allocate(2, false, Ownership.UNIQUE, null).heap();
        hSum = hSum.writeField(sumRef, "a", fresh2, true, false, Set.of());
        assertTrue(hSum.reachable(sumRef.nodes(), false).contains(new NodeId.Param(0)));

        // 2. SHARED base
        AliasHeap hShared = AliasHeap.EMPTY.seedParam(0, false).seedParam(1, false);
        ValueRef p1 = ValueRef.of(new NodeId.Param(1));
        hShared = hShared.writeField(p1, "a", b, false, false, Set.of());
        hShared = hShared.allocate(2, false, Ownership.UNIQUE, null).heap();
        hShared = hShared.writeField(p1, "a", fresh2, true, false, Set.of());
        assertTrue(hShared.reachable(p1.nodes(), false).contains(new NodeId.Param(0)));

        // 3. Multi-node base
        AliasHeap hMulti = AliasHeap.EMPTY.seedParam(0, false);
        AllocResult r1 = hMulti.allocate(10, false, Ownership.UNIQUE, null);
        AllocResult r2 = r1.heap().allocate(11, false, Ownership.UNIQUE, null);
        hMulti = r2.heap();
        ValueRef both = ValueRef.of(Set.of(r1.allocatedNode(), r2.allocatedNode()));
        hMulti = hMulti.writeField(both, "a", b, false, false, Set.of());
        AllocResult r3 = hMulti.allocate(12, false, Ownership.UNIQUE, null);
        hMulti =
                r3.heap()
                        .writeField(
                                both, "a", ValueRef.of(r3.allocatedNode()), true, false, Set.of());
        assertTrue(hMulti.reachable(both.nodes(), false).contains(new NodeId.Param(0)));

        // 4. Pinned base
        AliasHeap hPin = AliasHeap.EMPTY.seedParam(0, false);
        AllocResult rp = hPin.allocate(20, false, Ownership.UNIQUE, null);
        hPin = rp.heap();
        ValueRef pinRef = ValueRef.of(rp.allocatedNode());
        hPin = hPin.writeField(pinRef, "a", b, false, false, Set.of());
        AllocResult rp2 = hPin.allocate(21, false, Ownership.UNIQUE, null);
        hPin =
                rp2.heap()
                        .writeField(
                                pinRef,
                                "a",
                                ValueRef.of(rp2.allocatedNode()),
                                true,
                                false,
                                Set.of(rp.allocatedNode()));
        assertTrue(hPin.reachable(pinRef.nodes(), false).contains(new NodeId.Param(0)));
    }

    // Law 4: indexedElements eviction on demotion, summarization, and pinning.
    @Test
    void law04_indexedElementsEvictionOnDemotionSummarizationAndPinning() {
        AliasHeap h = AliasHeap.EMPTY;
        AllocResult arr = h.allocate(1, false, Ownership.UNIQUE, null);
        AllocResult b0 = arr.heap().allocate(2, false, Ownership.UNIQUE, null);
        AllocResult b1 = b0.heap().allocate(3, false, Ownership.UNIQUE, null);
        h = b1.heap();
        ValueRef arrRef = ValueRef.of(arr.allocatedNode());
        h = h.writeElement(arrRef, 0, ValueRef.of(b0.allocatedNode()), true, Set.of());
        h = h.writeElement(arrRef, 1, ValueRef.of(b1.allocatedNode()), true, Set.of());
        assertEquals(2, h.node(arr.allocatedNode()).indexedElements().size());

        // Constant-indexed reads are disjoint while UNIQUE, !summary, unpinned
        ReadResult r0 = h.readElement(arrRef, 0, Set.of());
        ReadResult r1 = r0.heap().readElement(arrRef, 1, Set.of());
        assertFalse(r1.heap().staticallyAliases(r0.value(), false, r1.value(), false));

        // 1. Demotion evicts indexedElements into elements
        AliasHeap demoted = h.demoteShallow(arrRef.nodes(), Ownership.LOCAL_FRESH);
        assertTrue(demoted.node(arr.allocatedNode()).indexedElements().isEmpty());
        assertTrue(
                demoted.node(arr.allocatedNode())
                        .elements()
                        .containsAll(Set.of(b0.allocatedNode(), b1.allocatedNode())));

        // 2. Summarization (recency merge in loop) evicts indexedElements
        AllocResult looped = h.allocate(1, true, Ownership.UNIQUE, null);
        assertTrue(looped.mergedRecentToSummary());
        assertTrue(looped.heap().node(looped.summaryNode()).indexedElements().isEmpty());
        assertTrue(
                looped.heap()
                        .node(looped.summaryNode())
                        .elements()
                        .containsAll(Set.of(b0.allocatedNode(), b1.allocatedNode())));

        // 3. Pinning evicts indexedElements on writeElement and bypasses them on readElement
        AllocResult b2 = h.allocate(12, false, Ownership.UNIQUE, null);
        AliasHeap pinnedWrite =
                b2.heap()
                        .writeElement(
                                arrRef, 0, ValueRef.of(b2.allocatedNode()), true, arrRef.nodes());
        assertTrue(pinnedWrite.node(arr.allocatedNode()).indexedElements().isEmpty());
        assertTrue(
                pinnedWrite
                        .node(arr.allocatedNode())
                        .elements()
                        .containsAll(
                                Set.of(
                                        b0.allocatedNode(),
                                        b1.allocatedNode(),
                                        b2.allocatedNode())));
        ReadResult pinnedRead = h.readElement(arrRef, 0, arrRef.nodes());
        assertTrue(
                pinnedRead
                        .value()
                        .nodes()
                        .containsAll(Set.of(b0.allocatedNode(), b1.allocatedNode())));
    }

    // Law 5: Loop-head convergence on cyclic heaps with strong updates in the body.
    @Test
    void law05_loopHeadConvergenceWithCyclicStrongUpdates() {
        AliasHeap init = AliasHeap.EMPTY;
        AllocResult head = init.allocate(1, false, Ownership.UNIQUE, null);
        init = head.heap();
        ValueRef headRef = ValueRef.of(head.allocatedNode());

        StructuredFlow<AliasHeap> sf =
                new StructuredFlow<>(
                        new StructuredFlow.Domain<>() {
                            @Override
                            public AliasHeap join(AliasHeap a, AliasHeap b) {
                                return AliasHeap.join(a, b);
                            }

                            @Override
                            public AliasHeap copy(AliasHeap state) {
                                return state;
                            }

                            @Override
                            public AliasHeap widen(AliasHeap prev, AliasHeap next, int iteration) {
                                return AliasHeap.widen(prev, next);
                            }
                        });

        int[] iters = {0};
        AliasHeap converged =
                sf.runLoopFixpoint(
                        null,
                        init,
                        null,
                        cur -> {
                            iters[0]++;
                            assertTrue(iters[0] <= 10, "loop fixpoint must converge rapidly");
                            AllocResult nextNode = cur.allocate(2, true, Ownership.UNIQUE, null);
                            AliasHeap h = nextNode.heap();
                            // Strong update creating a cycle back through head
                            h =
                                    h.writeField(
                                            ValueRef.of(nextNode.allocatedNode()),
                                            "next",
                                            headRef,
                                            false,
                                            false,
                                            Set.of());
                            h =
                                    h.writeField(
                                            headRef,
                                            "next",
                                            ValueRef.of(nextNode.allocatedNode()),
                                            false,
                                            false,
                                            Set.of());
                            return h;
                        });
        assertNotNull(converged.node(new NodeId.AllocSite(2, false)));
        assertTrue(converged.node(new NodeId.AllocSite(2, false)).summary());
    }

    // Law 6: Non-UNIQUE params: p.a and p.b may alias for points-to, while shallow exclusivity
    // separates them.
    @Test
    void law06_nonUniqueParamFieldsMayAliasButShallowExclusivityDistinguishes() {
        AliasHeap h = AliasHeap.EMPTY.seedParam(0, false);
        ValueRef p = ValueRef.of(new NodeId.Param(0));
        ReadResult pa = h.readField(p, "a", false);
        ReadResult pb = pa.heap().readField(p, "b", false);
        AliasHeap h2 = pb.heap();

        assertFalse(
                h2.staticallyAliases(pa.value(), true, pb.value(), true),
                "shallow exclusivity distinguishes p.a and p.b");
        assertTrue(
                h2.staticallyAliases(pa.value(), false, pb.value(), false),
                "deep points-to sees Region(Param(0))");
        assertTrue(h2.mayAlias(pa.value(), pb.value()), "mayAlias returns true for Pair(x, x)");
    }

    // Law 7: Two non-UNIQUE params passed as mut args do not alias via External.
    @Test
    void law07_twoNonUniqueParamsDoNotAliasViaExternal() {
        AliasHeap h = AliasHeap.EMPTY.seedParam(0, false).seedParam(1, false);
        ValueRef p0 = ValueRef.of(new NodeId.Param(0));
        ValueRef p1 = ValueRef.of(new NodeId.Param(1));

        assertFalse(h.staticallyAliases(p0, false, p1, false));
        assertFalse(h.reachable(p0.nodes(), false).contains(NodeId.External.INSTANCE));
        assertFalse(h.reachable(p1.nodes(), false).contains(NodeId.External.INSTANCE));
    }

    // Law 8: exposes(p.a) contains Param(p); owners of fresh object stored in p.a contains
    // Param(p).
    @Test
    void law08_exposesAndUpwardOwners() {
        AliasHeap h = AliasHeap.EMPTY.seedParam(0, false);
        ValueRef p = ValueRef.of(new NodeId.Param(0));
        ReadResult pa = h.readField(p, "a", false);
        assertTrue(pa.heap().exposes(pa.value()).params().get(0));

        AllocResult fresh = pa.heap().allocate(5, false, Ownership.UNIQUE, null);
        h =
                fresh.heap()
                        .writeField(
                                p, "a", ValueRef.of(fresh.allocatedNode()), true, false, Set.of());
        RootSummary owners = h.owners(Set.of(fresh.allocatedNode()), true);
        assertTrue(owners.params().get(0));
    }

    // Law 9: Exceptional edge via StructuredFlow.mayThrow sees pre-write target b in catch.
    @Test
    void law09_exceptionalEdgePreservesPreWriteTarget() {
        AliasHeap h = AliasHeap.EMPTY.seedParam(0, false);
        AllocResult pAlloc = h.allocate(1, false, Ownership.UNIQUE, null);
        h = pAlloc.heap();
        ValueRef p = ValueRef.of(pAlloc.allocatedNode());
        ValueRef b = ValueRef.of(new NodeId.Param(0));

        StructuredFlow<AliasHeap> sf =
                new StructuredFlow<>(
                        new StructuredFlow.Domain<>() {
                            @Override
                            public AliasHeap join(AliasHeap a, AliasHeap bHeap) {
                                return AliasHeap.join(a, bHeap);
                            }

                            @Override
                            public AliasHeap copy(AliasHeap state) {
                                return state;
                            }
                        });
        StructuredFlow.TryScope<AliasHeap> tryScope = sf.enterTry(null);
        // p.a = b
        h = h.writeField(p, "a", b, false, false, Set.of());
        // Evaluating RHS of `p.a = mayThrow()` triggers mayThrow BEFORE strong update commits
        sf.mayThrow(h);
        AllocResult box4 = h.allocate(2, false, Ownership.UNIQUE, null);
        h =
                box4.heap()
                        .writeField(
                                p, "a", ValueRef.of(box4.allocatedNode()), true, false, Set.of());
        AliasHeap catchHeap = sf.exitTry(tryScope);

        assertFalse(
                h.reachable(p.nodes(), false).contains(new NodeId.Param(0)),
                "normal path dropped b");
        assertTrue(
                catchHeap.reachable(p.nodes(), false).contains(new NodeId.Param(0)),
                "catch path still sees b");
    }

    // Law 10: Recency keeps earlier objects in AllocSite(site, false) even when recent node is
    // unchanged.
    @Test
    void law10_recencyMaintainsSummaryAcrossLoopIterations() {
        AliasHeap h = AliasHeap.EMPTY;
        AllocResult iter1 = h.allocate(42, true, Ownership.UNIQUE, null);
        assertFalse(iter1.mergedRecentToSummary());
        h = iter1.heap();
        Map<Object, ValueRef> env = new HashMap<>();
        env.put("prev", ValueRef.of(iter1.allocatedNode()));

        AllocResult iter2 = h.allocate(42, true, Ownership.UNIQUE, null);
        assertTrue(iter2.mergedRecentToSummary());
        assertEquals(new NodeId.AllocSite(42, false), iter2.summaryNode());
        h = iter2.heap();
        env.replaceAll((k, v) -> v.remapNode(iter2.allocatedNode(), iter2.summaryNode()));

        assertTrue(h.node(iter2.summaryNode()).summary());
        assertFalse(h.node(iter2.allocatedNode()).summary());
        assertEquals(Set.of(iter2.summaryNode()), env.get("prev").nodes());
    }

    // Law 11: Havoc: non-hermetic breaks UNIQUE; pure primitive-only keeps UNIQUE; self-aliasing
    // demotes.
    @Test
    void law11_havocNonHermeticPureAndSelfAliasing() {
        AliasHeap base = AliasHeap.EMPTY;
        AllocResult pAlloc = base.allocate(1, false, Ownership.UNIQUE, null);
        AllocResult aAlloc = pAlloc.heap().allocate(2, false, Ownership.UNIQUE, null);
        base =
                aAlloc.heap()
                        .writeField(
                                ValueRef.of(pAlloc.allocatedNode()),
                                "a",
                                ValueRef.of(aAlloc.allocatedNode()),
                                true,
                                false,
                                Set.of());
        ValueRef p = ValueRef.of(pAlloc.allocatedNode());
        assertTrue(base.isDeeplyUnique(p, Set.of()));

        // 1. Non-hermetic callee breaks isDeeplyUnique
        AliasHeap afterIo = base.havocMutGraph(base, p, Set.of(), false, false, false);
        assertFalse(afterIo.isDeeplyUnique(p, Set.of()));
        assertTrue(afterIo.exposes(p).hasExternal());

        // 2. Hermetic primitive-only callee (no storedTargets, !mayInternalAlias) preserves UNIQUE
        AliasHeap afterPure = base.havocMutGraph(base, p, Set.of(), false, false, true);
        assertTrue(afterPure.isDeeplyUnique(p, Set.of()));

        // 3. Hermetic reference-copying callee (p.b = p.a) demotes aliased nodes out of UNIQUE
        AliasHeap afterSelfAlias = base.havocMutGraph(base, p, Set.of(), false, true, true);
        assertFalse(afterSelfAlias.isDeeplyUnique(p, Set.of()));
        assertEquals(
                Ownership.LOCAL_FRESH, afterSelfAlias.node(pAlloc.allocatedNode()).ownership());
    }

    // Law 12: Parent-keyed FieldProj distinguishes line.start.x and line.end.x.
    @Test
    void law12_parentKeyedFieldProjDistinguishesPaths() {
        AliasHeap h = AliasHeap.EMPTY.seedParam(0, true);
        ValueRef line = ValueRef.of(new NodeId.Param(0));
        ReadResult start = h.readField(line, "start", false);
        ReadResult end = start.heap().readField(line, "end", false);
        ReadResult startX = end.heap().readField(start.value(), "x", false);
        ReadResult endX = startX.heap().readField(end.value(), "x", false);

        assertNotEquals(startX.value().nodes(), endX.value().nodes());
        assertFalse(endX.heap().staticallyAliases(startX.value(), false, endX.value(), false));
    }

    // Law 13: mayAlias returns true for distinct param Regions, two Param roots, and escaped
    // AllocSite vs External.
    @Test
    void law13_mayAliasSoundness() {
        AliasHeap h = AliasHeap.EMPTY.seedParam(0, false).seedParam(1, false);
        ValueRef p0 = ValueRef.of(new NodeId.Param(0));
        ValueRef p1 = ValueRef.of(new NodeId.Param(1));
        assertTrue(h.mayAlias(p0, p1), "two SHARED Param roots may alias (list of int)");
        assertTrue(
                h.mayAlias(
                        ValueRef.of(new NodeId.Region(new NodeId.Param(0))),
                        ValueRef.of(new NodeId.Region(new NodeId.Param(1)))),
                "Regions of distinct params may alias");

        AllocResult xs = h.allocate(1, false, Ownership.UNIQUE, null);
        AliasHeap h2 = xs.heap();
        ValueRef xsRef = ValueRef.of(xs.allocatedNode());
        assertFalse(
                h2.mayAlias(xsRef, ValueRef.EXTERNAL),
                "un-escaped UNIQUE alloc cannot alias External");

        AliasHeap hEscaped = h2.demoteReachable(xsRef.nodes(), Ownership.SHARED);
        assertTrue(
                hEscaped.mayAlias(xsRef, ValueRef.EXTERNAL),
                "escaped SHARED alloc may alias External");

        // Distinct un-escaped allocs do not alias
        AllocResult ys = h2.allocate(2, false, Ownership.UNIQUE, null);
        assertFalse(ys.heap().mayAlias(xsRef, ValueRef.of(ys.allocatedNode())));
    }

    // Law 14: Local aliasing demotes UNIQUE -> SHARED; live closures & in-flight operands pin until
    // dead.
    @Test
    void law14_localAliasingDemotionAndClosurePinning() {
        AliasHeap h = AliasHeap.EMPTY;
        AllocResult bAlloc = h.allocate(1, false, Ownership.UNIQUE, null);
        h = bAlloc.heap();
        ValueRef b = ValueRef.of(bAlloc.allocatedNode());
        CaptureInfo cap =
                CaptureInfo.of(
                        List.of(
                                new CaptureInfo.CapturedSlot(
                                        b.nodes(), false, false, Capability.MUT_SHARED, "b")),
                        Set.of(),
                        Set.of());
        AllocResult closAlloc = h.allocate(2, false, Ownership.LOCAL_FRESH, cap);
        h = closAlloc.heap();
        ValueRef clos = ValueRef.of(closAlloc.allocatedNode());

        Map<Object, ValueRef> env = Map.of("b", b, "c", clos);
        // While closure c is live, b is pinned -> isDeeplyUnique is false
        Set<NodeId> pinnedLive = h.pinnedNodes(Set.of("c"), env, List.of());
        assertTrue(pinnedLive.contains(bAlloc.allocatedNode()));
        assertFalse(h.isDeeplyUnique(b, pinnedLive));

        // While closure c is an in-flight operand (even if binding c is dead), b is still pinned
        Set<NodeId> pinnedInFlight = h.pinnedNodes(Set.of(), env, List.of(clos));
        assertTrue(pinnedInFlight.contains(bAlloc.allocatedNode()));
        assertFalse(h.isDeeplyUnique(b, pinnedInFlight));

        // Once closure c is dead and not in-flight, b is no longer pinned -> isDeeplyUnique is true
        Set<NodeId> pinnedDead = h.pinnedNodes(Set.of("b"), env, List.of());
        assertFalse(pinnedDead.contains(bAlloc.allocatedNode()));
        assertTrue(h.isDeeplyUnique(b, pinnedDead));

        // Local aliasing demotes UNIQUE -> SHARED
        AliasHeap afterAlias = h.demoteReachable(b.nodes(), Ownership.SHARED);
        assertEquals(Ownership.SHARED, afterAlias.node(bAlloc.allocatedNode()).ownership());
        assertFalse(afterAlias.isDeeplyUnique(b, Set.of()));
    }

    // Law 15: Shell-encapsulated FieldProj(This, f) omits Region(This) until disqualified by
    // escape.
    @Test
    void law15_shellEncapsulatedPrivateThisField() {
        AliasHeap h = AliasHeap.EMPTY.seedThis();
        ReadResult buckets = h.readField(ValueRef.THIS, "buckets", true);
        AliasHeap h2 = buckets.heap();

        assertEquals(
                Set.of(new NodeId.FieldProj(NodeId.This.INSTANCE, "buckets")),
                buckets.value().nodes());
        assertFalse(
                h2.reachable(buckets.value().nodes(), false)
                        .contains(new NodeId.Region(NodeId.This.INSTANCE)));
        assertTrue(
                h2.isConfinedToEncapsulatedThis(buckets.value().nodes(), true, "buckets"::equals));
        assertEquals(Set.of("buckets"), h2.exposedPrivateThisFields(buckets.value()));

        // Local alias tmp stored into this.buckets and then returned still exposes "buckets"
        AllocResult tmp = h2.allocate(9, false, Ownership.UNIQUE, null);
        ValueRef tmpRef = ValueRef.of(tmp.allocatedNode());
        AliasHeap h3 =
                tmp.heap().writeField(ValueRef.THIS, "buckets", tmpRef, true, true, Set.of());
        assertTrue(h3.isConfinedToEncapsulatedThis(tmpRef.nodes(), true, "buckets"::equals));
        assertEquals(Set.of("buckets"), h3.exposedPrivateThisFields(tmpRef));

        // Non-encapsulated field read DOES reach Region(This)
        ReadResult pubField = h3.readField(ValueRef.THIS, "publicList", false);
        assertTrue(
                pubField.heap()
                        .reachable(pubField.value().nodes(), false)
                        .contains(new NodeId.Region(NodeId.This.INSTANCE)));
        assertFalse(
                pubField.heap()
                        .isConfinedToEncapsulatedThis(
                                pubField.value().nodes(), true, "buckets"::equals));
    }

    // Extra check: AssignedVarEffect join algebra
    @Test
    void captureInfoAssignedVarEffectJoinAndWiden() {
        BitSet p0 = new BitSet();
        p0.set(0);
        BitSet p1 = new BitSet();
        p1.set(1);
        CaptureInfo.AssignedVarEffect e1 =
                new CaptureInfo.AssignedVarEffect("acc", p0, Set.of("outerA"), false, false, true);
        CaptureInfo.AssignedVarEffect e2 =
                new CaptureInfo.AssignedVarEffect("acc", p1, Set.of("outerB"), true, false, false);
        CaptureInfo c1 =
                CaptureInfo.of(
                        List.of(
                                new CaptureInfo.CapturedSlot(
                                        Set.of(new NodeId.Param(0)),
                                        "acc",
                                        true,
                                        true,
                                        Capability.MUT_SHARED,
                                        "acc")),
                        Set.of("f1"),
                        Set.of(),
                        Map.of("acc", e1));
        CaptureInfo c2 =
                CaptureInfo.of(
                        List.of(
                                new CaptureInfo.CapturedSlot(
                                        Set.of(new NodeId.Param(1)),
                                        "acc",
                                        true,
                                        false,
                                        Capability.CONST_SHARED,
                                        "acc")),
                        Set.of(),
                        Set.of("f2"),
                        Map.of("acc", e2));
        CaptureInfo joined = CaptureInfo.join(c1, c2);
        CaptureInfo.AssignedVarEffect merged = joined.assignedVars().get("acc");
        assertTrue(merged.closureParamIndices().get(0));
        assertTrue(merged.closureParamIndices().get(1));
        assertEquals(Set.of("outerA", "outerB"), merged.outerBindings());
        assertTrue(merged.assignsThis());
        assertTrue(merged.assignsFresh());
        assertFalse(merged.assignsExternal());

        CaptureInfo widened = CaptureInfo.widen(c1, c2);
        assertEquals(joined.assignedVars(), widened.assignedVars());
    }
}
