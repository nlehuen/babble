package org.babblelang.analysis.effects;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.CallableSummary;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.SymbolicEffectSummary;
import org.babblelang.analysis.model.Type;
import org.babblelang.effects.Effect;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Direct unit tests for the AST-free {@code BIP027-I4} algorithmic cores: {@link
 * EffectFixpointDriver} (Bourdoncle WTO), {@link Reachability} (depth-bounded {@code PathKey}
 * widening &amp; {@code BIP027-D5} prefix overlap), and {@link SymbolicEffectSummary} (single-pass
 * {@code O(k)} HOF instantiation).
 */
public class EffectCoreTestCase {

    @Test
    public void testBourdoncleWtoAcyclicOrderAndNestedCycles() {
        String a = new String("A");
        String b = new String("B");
        String c = new String("C");
        String d = new String("D");

        // Call graph: A -> {B, D}, B -> {A, C}, C -> {B}, D -> {}
        // D is acyclic callee; {A, B, C} has nested cycle B <-> C inside outer cycle A <-> B.
        Map<String, Set<String>> edges = new IdentityHashMap<>();
        edges.put(a, Set.of(b, d));
        edges.put(b, Set.of(a, c));
        edges.put(c, Set.of(b));
        edges.put(d, Set.of());

        List<EffectFixpointDriver.WtoElement<String>> wto =
                EffectFixpointDriver.buildWto(List.of(a, b, c, d), edges);
        Set<String> cyclic = EffectFixpointDriver.cyclicNodes(wto);
        Assertions.assertTrue(cyclic.contains(a));
        Assertions.assertTrue(cyclic.contains(b));
        Assertions.assertTrue(cyclic.contains(c));
        Assertions.assertFalse(cyclic.contains(d));

        // Monotone fixpoint: propagate integer level from C (2) and D (1) upward via max.
        Map<String, Integer> vals = new IdentityHashMap<>();
        vals.put(a, 0);
        vals.put(b, 0);
        vals.put(c, 2);
        vals.put(d, 1);
        List<String> evalOrder = new ArrayList<>();

        EffectFixpointDriver.solve(
                wto,
                vals,
                n -> n == d,
                (node, prev) -> {
                    evalOrder.add(node);
                    int max = prev;
                    for (String callee : edges.getOrDefault(node, Set.of())) {
                        max = Math.max(max, vals.get(callee));
                    }
                    return max;
                });

        Assertions.assertEquals(2, vals.get(a));
        Assertions.assertEquals(2, vals.get(b));
        Assertions.assertEquals(2, vals.get(c));
        Assertions.assertEquals(1, vals.get(d));
        Assertions.assertFalse(evalOrder.contains(d), "Fixed node should not be re-evaluated");
    }

    @Test
    public void testBourdoncleWtoSelfLoop() {
        String rec = new String("rec");
        String caller = new String("caller");
        Map<String, Set<String>> edges = new IdentityHashMap<>();
        edges.put(caller, Set.of(rec));
        edges.put(rec, Set.of(rec));

        List<EffectFixpointDriver.WtoElement<String>> wto =
                EffectFixpointDriver.buildWto(List.of(caller, rec), edges);
        Set<String> cyclic = EffectFixpointDriver.cyclicNodes(wto);
        Assertions.assertTrue(cyclic.contains(rec));
        Assertions.assertFalse(cyclic.contains(caller));

        Map<String, Integer> vals = new IdentityHashMap<>();
        vals.put(rec, 0);
        vals.put(caller, 0);
        EffectFixpointDriver.solve(
                wto,
                vals,
                n -> false,
                (node, prev) -> {
                    if (node == rec) {
                        return prev < 3 ? prev + 1 : prev;
                    }
                    return vals.get(rec);
                });
        Assertions.assertEquals(3, vals.get(rec));
        Assertions.assertEquals(3, vals.get(caller));
    }

    @Test
    public void testAliasHeapFieldProjDepthBoundOverlapAndExclusivity() {
        AliasHeap h = AliasHeap.EMPTY.seedParam(0, false).seedParam(1, false);
        AliasHeapModel.ValueRef p0 = AliasHeapModel.ValueRef.of(new AliasHeapModel.NodeId.Param(0));
        AliasHeapModel.ValueRef p1 = AliasHeapModel.ValueRef.of(new AliasHeapModel.NodeId.Param(1));

        AliasHeapModel.ReadResult rA = h.readField(p0, "a", false);
        h = rA.heap();
        AliasHeapModel.ReadResult rB = h.readField(p0, "b", false);
        h = rB.heap();
        AliasHeapModel.ReadResult rAX = h.readField(rA.value(), "x", false);
        h = rAX.heap();
        AliasHeapModel.ReadResult rAXY = h.readField(rAX.value(), "y", false);
        h = rAXY.heap();
        AliasHeapModel.ReadResult rAXYZ = h.readField(rAXY.value(), "z", false);
        h = rAXYZ.heap();
        AliasHeapModel.ReadResult rOther = h.readField(p1, "a", false);
        h = rOther.heap();

        // Depth bound k = 3: 4th segment collapses to the parameter's shared Region.
        AliasHeapModel.NodeId nAXY = rAXY.value().nodes().iterator().next();
        AliasHeapModel.NodeId nAXYZ = rAXYZ.value().nodes().iterator().next();
        Assertions.assertInstanceOf(AliasHeapModel.NodeId.FieldProj.class, nAXY);
        Assertions.assertEquals("y", ((AliasHeapModel.NodeId.FieldProj) nAXY).field());
        Assertions.assertInstanceOf(AliasHeapModel.NodeId.Region.class, nAXYZ);

        // Shallow exclusivity separates disjoint sibling fields while catching prefix overlap.
        Assertions.assertTrue(h.staticallyAliases(p0, false, rA.value(), true));
        Assertions.assertTrue(h.staticallyAliases(rA.value(), true, p0, false));
        Assertions.assertFalse(
                h.staticallyAliases(rA.value(), true, rB.value(), true),
                "Disjoint sibling fields must not shallow-alias");
        Assertions.assertFalse(
                h.staticallyAliases(rA.value(), true, rOther.value(), true),
                "Different roots must not alias");
        Assertions.assertFalse(
                h.staticallyAliases(p0, false, AliasHeapModel.ValueRef.EMPTY, false));
    }

    @Test
    public void testSymbolicEffectSummaryInstantiation() {
        EffectSet pureEff =
                EffectSet.ofInferred(
                        EnumSet.of(
                                Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC, Effect.NOTHROW),
                        false,
                        true,
                        false,
                        true);
        CallableSummary base =
                new CallableSummary(
                        EffectSet.EMPTY, new boolean[] {false, false}, new boolean[] {true, true});

        BitSet called = new BitSet();
        called.set(0);
        long[][] paramFlow =
                new long[][] {new long[] {1L << 1}, null}; // param 1 flows into arg 0 of cb 0
        boolean[][] thisFlow = new boolean[][] {new boolean[] {false}, null};
        boolean[][] extFlow = new boolean[][] {new boolean[] {false}, null};

        SymbolicEffectSummary sym =
                new SymbolicEffectSummary(
                        base,
                        false,
                        pureEff,
                        new boolean[] {false, false},
                        new boolean[] {true, true},
                        new boolean[] {false, false},
                        false,
                        called,
                        new EffectSet[] {EffectSet.EMPTY, null},
                        paramFlow,
                        thisFlow,
                        extFlow);

        // 1. Instantiate with pure callback reading arg 0 -> pure, readParams[1] = true.
        CallableParam readParam =
                new CallableParam("b", Type.ANY, false, false, false, true, false, false);
        FunctionType pureReader = new FunctionType(List.of(readParam), Type.INT, pureEff);

        CallableSummary instPure = sym.instantiate(new FunctionType[] {pureReader, null});
        Assertions.assertTrue(instPure.effects().isPure());
        Assertions.assertFalse(instPure.mutParams()[1]);
        Assertions.assertTrue(instPure.readParams()[1]);

        // 2. Instantiate with mut+borrow callback on arg 0 -> mutParams[1] = true, borrowParams[1]
        // stays true, not pure.
        EffectSet mutEff =
                EffectSet.ofInferred(
                        EnumSet.of(Effect.HERMETIC, Effect.DETERMINISTIC, Effect.NOTHROW),
                        false,
                        true,
                        false,
                        true);
        CallableParam mutBorrowParam =
                new CallableParam("b", Type.ANY, false, false, true, true, false, false);
        FunctionType mutBorrowCb = new FunctionType(List.of(mutBorrowParam), Type.INT, mutEff);
        CallableSummary instMut = sym.instantiate(new FunctionType[] {mutBorrowCb, null});
        Assertions.assertFalse(instMut.effects().isPure());
        Assertions.assertTrue(instMut.effects().isHermetic());
        Assertions.assertTrue(instMut.mutParams()[1]);
        Assertions.assertTrue(instMut.borrowParams()[1]);

        // 3. Instantiate with shared (non-borrow) callback on arg 0 -> borrowParams[1] = false.
        CallableParam sharedParam =
                new CallableParam("b", Type.ANY, false, false, false, false, true, false);
        FunctionType sharedCb = new FunctionType(List.of(sharedParam), Type.INT, pureEff);
        CallableSummary instShared = sym.instantiate(new FunctionType[] {sharedCb, null});
        Assertions.assertFalse(instShared.borrowParams()[1]);

        // 3. Instantiate with IO callback -> IO.
        FunctionType ioCb = new FunctionType(List.of(readParam), Type.INT, EffectSet.IO_DECLARED);
        CallableSummary instIo = sym.instantiate(new FunctionType[] {ioCb, null});
        Assertions.assertTrue(instIo.effects().isIO());
        Assertions.assertFalse(instIo.effects().isHermetic());
    }
}
