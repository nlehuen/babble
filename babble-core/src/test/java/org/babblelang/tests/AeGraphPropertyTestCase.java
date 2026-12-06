package org.babblelang.tests;

import java.util.List;
import java.util.Random;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.egraph.AeGraph;
import org.babblelang.ir.egraph.AlgebraicRules;
import org.babblelang.ir.egraph.ENode;
import org.babblelang.ir.egraph.ScopedHashMap;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

/**
 * Tier-3 white-box property tests for {@link ScopedHashMap} and Cranelift-style {@link AeGraph}
 * invariants L1–L5 ({@code BIP057-I1}).
 */
public class AeGraphPropertyTestCase {

    @Test
    public void testL2ScopedHashMapIsolationAndRollback() {
        ScopedHashMap<String, Integer> map = new ScopedHashMap<>();
        Assertions.assertEquals(0, map.scopeDepth());
        map.put("a", 1);
        map.put("b", 2);
        Assertions.assertEquals(2, map.size());
        Assertions.assertEquals(1, map.get("a"));
        Assertions.assertEquals(99, map.getOrDefault("missing", 99));

        map.enterScope();
        Assertions.assertEquals(1, map.scopeDepth());
        map.put("a", 10);
        map.put("c", 30);
        map.putIfAbsent("b", 200);
        map.putIfAbsent("d", 40);
        Assertions.assertEquals(10, map.get("a"));
        Assertions.assertEquals(2, map.get("b"));
        Assertions.assertEquals(30, map.get("c"));
        Assertions.assertEquals(40, map.get("d"));

        map.enterScope();
        map.remove("a");
        map.remove("nonexistent");
        map.removeValuesIf(v -> v >= 30);
        Assertions.assertFalse(map.containsKey("a"));
        Assertions.assertFalse(map.containsKey("c"));
        Assertions.assertFalse(map.containsKey("d"));
        Assertions.assertEquals(2, map.get("b"));
        map.exitScope();

        Assertions.assertEquals(10, map.get("a"));
        Assertions.assertEquals(2, map.get("b"));
        Assertions.assertEquals(30, map.get("c"));
        Assertions.assertEquals(40, map.get("d"));
        map.exitScope();

        Assertions.assertEquals(0, map.scopeDepth());
        Assertions.assertEquals(2, map.size());
        Assertions.assertEquals(1, map.get("a"));
        Assertions.assertEquals(2, map.get("b"));
        Assertions.assertFalse(map.containsKey("c"));
        Assertions.assertFalse(map.containsKey("d"));
        Assertions.assertThrows(IllegalStateException.class, map::exitScope);
    }

    @Test
    public void testL1StructuralAcyclicityUnderRandomizedExpressions() {
        Random rng = new Random(0xB1057L);
        ENode.Op[] binOps = {
            ENode.Op.ADD,
            ENode.Op.SUB,
            ENode.Op.MUL,
            ENode.Op.BIT_AND,
            ENode.Op.BIT_OR,
            ENode.Op.BIT_XOR,
            ENode.Op.SHL,
            ENode.Op.SHR,
            ENode.Op.USHR
        };
        for (int trial = 0; trial < 20; trial++) {
            AeGraph g = new AeGraph(AlgebraicRules.aeGraphRules(), 512, 8, 3);
            int[] pool = new int[32];
            int count = 0;
            pool[count++] = g.addOpaque("x", PrimitiveKind.INT, true, false, true, null);
            pool[count++] = g.addOpaque("y", PrimitiveKind.INT, true, false, true, null);
            pool[count++] = g.addOpaque("z", PrimitiveKind.INT, true, false, true, null);
            pool[count++] = g.addConst(0, PrimitiveKind.INT);
            pool[count++] = g.addConst(1, PrimitiveKind.INT);
            pool[count++] = g.addConst(-1, PrimitiveKind.INT);
            pool[count++] = g.addConst(7, PrimitiveKind.INT);

            for (int step = 0; step < 80; step++) {
                boolean entered = step % 15 == 0;
                if (entered) {
                    g.enterScope();
                }
                int id;
                if (rng.nextInt(5) == 0) {
                    int a = pool[rng.nextInt(count)];
                    ENode.Op uop = rng.nextBoolean() ? ENode.Op.NEG : ENode.Op.BIT_NOT;
                    id = g.addAndElaborate(ENode.unary(uop, PrimitiveKind.INT, a), true);
                } else {
                    int a = pool[rng.nextInt(count)];
                    int b = pool[rng.nextInt(count)];
                    ENode.Op bop = binOps[rng.nextInt(binOps.length)];
                    id = g.addAndElaborate(ENode.binary(bop, PrimitiveKind.INT, a, b), true);
                }
                if (count < pool.length) {
                    pool[count++] = id;
                } else {
                    pool[7 + rng.nextInt(pool.length - 7)] = id;
                }
                if (entered) {
                    g.exitScope();
                    count = Math.min(count, 7);
                }
            }
            g.verifyAcyclicityInvariants();
        }
    }

    @Test
    public void testL3CommutativeCanonicalizationAndZeroDuplicates() {
        AeGraph g = new AeGraph(AlgebraicRules.aeGraphRules());
        int x = g.addOpaque("x", PrimitiveKind.INT, true, false, true, null);
        int y = g.addOpaque("y", PrimitiveKind.INT, true, false, true, null);
        int five = g.addConst(5, PrimitiveKind.INT);

        int xy = g.addAndElaborate(ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, x, y), true);
        int before = g.classCount();
        int yx = g.addAndElaborate(ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, y, x), true);
        Assertions.assertEquals(xy, yx);
        Assertions.assertEquals(before, g.classCount());

        int fivePlusX =
                g.addAndElaborate(ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, five, x), true);
        int xPlusFive =
                g.addAndElaborate(ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, x, five), true);
        Assertions.assertEquals(fivePlusX, xPlusFive);
        ENode canon = g.nodesIn(fivePlusX).iterator().next();
        Assertions.assertEquals(x, canon.child(0));
        Assertions.assertEquals(five, canon.child(1));
        g.verifyAcyclicityInvariants();
    }

    @Test
    public void testL4DropSafetyForNonDroppableOperands() {
        AeGraph g = new AeGraph(AlgebraicRules.aeGraphRules());
        int eff = g.addOpaque("eff", PrimitiveKind.INT, false, false, true, null);
        int zero = g.addConst(0, PrimitiveKind.INT);
        int one = g.addConst(1, PrimitiveKind.INT);
        int minusOne = g.addConst(-1, PrimitiveKind.INT);

        // Non-dropping identities MUST still fire on non-droppable operands:
        Assertions.assertEquals(
                eff,
                g.addAndElaborate(ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, eff, zero), false));
        Assertions.assertEquals(
                eff,
                g.addAndElaborate(ENode.binary(ENode.Op.MUL, PrimitiveKind.INT, eff, one), false));
        Assertions.assertEquals(
                eff,
                g.addAndElaborate(
                        ENode.binary(ENode.Op.BIT_AND, PrimitiveKind.INT, eff, minusOne), false));
        Assertions.assertEquals(
                eff,
                g.addAndElaborate(ENode.binary(ENode.Op.SHL, PrimitiveKind.INT, eff, zero), false));

        // Dropping rules MUST NOT fire on non-droppable operands:
        int mul0 =
                g.addAndElaborate(ENode.binary(ENode.Op.MUL, PrimitiveKind.INT, eff, zero), false);
        Assertions.assertNull(g.constantOf(mul0));

        int subSelf =
                g.addAndElaborate(ENode.binary(ENode.Op.SUB, PrimitiveKind.INT, eff, eff), false);
        Assertions.assertNull(g.constantOf(subSelf));

        int eqSelf =
                g.addAndElaborate(ENode.binary(ENode.Op.EQ, PrimitiveKind.BOOL, eff, eff), false);
        Assertions.assertNull(g.constantOf(eqSelf));

        int and0 =
                g.addAndElaborate(
                        ENode.binary(ENode.Op.BIT_AND, PrimitiveKind.INT, eff, zero), false);
        Assertions.assertNull(g.constantOf(and0));

        int orM1 =
                g.addAndElaborate(
                        ENode.binary(ENode.Op.BIT_OR, PrimitiveKind.INT, eff, minusOne), false);
        Assertions.assertNull(g.constantOf(orM1));

        int xorSelf =
                g.addAndElaborate(
                        ENode.binary(ENode.Op.BIT_XOR, PrimitiveKind.INT, eff, eff), false);
        Assertions.assertNull(g.constantOf(xorSelf));
        g.verifyAcyclicityInvariants();
    }

    @Test
    public void testL5BudgetGraceAndScopedBoundsIsolation() {
        AeGraph g = new AeGraph(AlgebraicRules.aeGraphRules(), 6, 4, 2);
        int x = g.addOpaque("x", PrimitiveKind.INT, true, false, true, null);
        int cur = x;
        for (int i = 1; i <= 20; i++) {
            int c = g.addConst(i, PrimitiveKind.INT);
            cur = g.addAndElaborate(ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, cur, c), true);
        }
        Assertions.assertTrue(g.overBudget());
        g.verifyAcyclicityInvariants();

        // Scoped bounds & GVN store forwarding do not leak across exitScope:
        AeGraph scoped = new AeGraph(AlgebraicRules.aeGraphRules());
        int v = scoped.addOpaque("v", PrimitiveKind.INT, true, false, true, null);
        int r = scoped.addOpaque("recv", PrimitiveKind.NONE, true, true, false, null);
        ENode fieldKey = ENode.read(ENode.Op.FIELD_GET, "0#0", 1, PrimitiveKind.INT, r);

        scoped.enterScope();
        scoped.recordBounds(v, IntBounds.of(1, 10));
        scoped.markNonNull(v);
        scoped.bindGvn(fieldKey, v);
        Assertions.assertNotNull(scoped.boundsOf(v));
        Assertions.assertTrue(scoped.boundsOf(v).isNonZero());
        Assertions.assertTrue(scoped.isNonNull(v));
        Assertions.assertEquals(v, scoped.addAndElaborate(fieldKey, true));
        scoped.exitScope();

        Assertions.assertNull(scoped.boundsOf(v));
        Assertions.assertFalse(scoped.isNonNull(v));
        Assertions.assertNotEquals(v, scoped.addAndElaborate(fieldKey, true));
        scoped.verifyAcyclicityInvariants();

        // Empty rule list still respects budget & acyclicity
        AeGraph bare = new AeGraph(List.of(), 4, 2, 0);
        int a = bare.addConst(2, PrimitiveKind.INT);
        int b = bare.addConst(3, PrimitiveKind.INT);
        int sum = bare.addAndElaborate(ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, a, b), true);
        Assertions.assertEquals(5, bare.constantOf(sum).literal());
        Assertions.assertTrue(bare.areEquivalent(sum, sum));
        Assertions.assertFalse(bare.areEquivalent(a, b));
        bare.recordBounds(a, null);
        bare.markNonNull(a);
        bare.verifyAcyclicityInvariants();

        // ENode equality, toString, and raw float/double NaN/signed-zero bits
        ENode n0 = ENode.constVal(-0.0, PrimitiveKind.DOUBLE);
        ENode p0 = ENode.constVal(0.0, PrimitiveKind.DOUBLE);
        ENode nf0 = ENode.constVal(-0.0f, PrimitiveKind.FLOAT);
        ENode pf0 = ENode.constVal(0.0f, PrimitiveKind.FLOAT);
        Assertions.assertNotEquals(n0, p0);
        Assertions.assertNotEquals(nf0, pf0);
        Assertions.assertNotEquals(n0, "not-an-enode");
        Assertions.assertNotNull(n0.toString());
        Assertions.assertNotNull(ENode.opaque("x", PrimitiveKind.INT).toString());
        Assertions.assertNotNull(ENode.call("f", PrimitiveKind.INT, a).toString());
        Assertions.assertNotNull(ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, a, b).toString());
    }

    @Test
    @ResourceLock(Resources.GLOBAL)
    public void testConfiguredMaxNodesProperty() {
        String prev = System.getProperty("babble.aegraph.maxNodes");
        try {
            System.setProperty("babble.aegraph.maxNodes", "256");
            Assertions.assertEquals(256, AeGraph.configuredMaxNodes());
            System.setProperty("babble.aegraph.maxNodes", "0");
            Assertions.assertEquals(
                    AeGraph.DEFAULT_MAX_FUNCTION_NODES, AeGraph.configuredMaxNodes());
            System.setProperty("babble.aegraph.maxNodes", "not-a-number");
            Assertions.assertEquals(
                    AeGraph.DEFAULT_MAX_FUNCTION_NODES, AeGraph.configuredMaxNodes());
            System.clearProperty("babble.aegraph.maxNodes");
            Assertions.assertEquals(
                    AeGraph.DEFAULT_MAX_FUNCTION_NODES, AeGraph.configuredMaxNodes());
        } finally {
            if (prev == null) {
                System.clearProperty("babble.aegraph.maxNodes");
            } else {
                System.setProperty("babble.aegraph.maxNodes", prev);
            }
        }
    }
}
