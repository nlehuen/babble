package org.babblelang.tests;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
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
    public void testL2RandomizedScopedHashMapModelEquivalence() {
        Random rng = new Random(0x5C09EDL);
        for (int trial = 0; trial < 25; trial++) {
            ScopedHashMap<Integer, Integer> actual = new ScopedHashMap<>();
            Deque<Map<Integer, Integer>> modelStack = new ArrayDeque<>();
            Map<Integer, Integer> model = new HashMap<>();
            for (int step = 0; step < 120; step++) {
                int action = rng.nextInt(10);
                int key = rng.nextInt(12);
                int val = rng.nextInt(50);
                if (action == 0 && modelStack.size() < 6) {
                    actual.enterScope();
                    modelStack.push(new HashMap<>(model));
                } else if (action == 1 && !modelStack.isEmpty()) {
                    actual.exitScope();
                    model = modelStack.pop();
                } else if (action <= 4) {
                    Assertions.assertEquals(model.put(key, val), actual.put(key, val));
                } else if (action <= 6) {
                    Assertions.assertEquals(
                            model.putIfAbsent(key, val), actual.putIfAbsent(key, val));
                } else if (action <= 8) {
                    Assertions.assertEquals(model.remove(key), actual.remove(key));
                } else {
                    int cutoff = rng.nextInt(50);
                    model.entrySet().removeIf(e -> e.getValue() >= cutoff);
                    actual.removeValuesIf(v -> v >= cutoff);
                }
                Assertions.assertEquals(modelStack.size(), actual.scopeDepth());
                Assertions.assertEquals(model.size(), actual.size());
                Assertions.assertEquals(model.keySet(), new HashSet<>(actual.keysSnapshot()));
                for (int k = 0; k < 12; k++) {
                    Assertions.assertEquals(model.containsKey(k), actual.containsKey(k));
                    Assertions.assertEquals(model.get(k), actual.get(k));
                }
            }
            while (!modelStack.isEmpty()) {
                actual.exitScope();
                model = modelStack.pop();
                Assertions.assertEquals(model.size(), actual.size());
                for (int k = 0; k < 12; k++) {
                    Assertions.assertEquals(model.get(k), actual.get(k));
                }
            }
        }
    }

    @Test
    public void testL1SemanticOracleNestedScopesAndNonDroppableOrder() {
        Random rng = new Random(0xAE67A94L);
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
        int[][] assignments = {
            {0, 0, 0, 0, 0, 0},
            {1, 2, 3, 4, 5, 6},
            {-1, 7, -13, 42, -99, 255},
            {Integer.MIN_VALUE, 1, -1, Integer.MAX_VALUE, 31, 32},
            {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, -2147483648, 0, 63},
            {123456789, -987654321, 65536, -65536, 17, -17}
        };

        for (int trial = 0; trial < 20; trial++) {
            AeGraph g = new AeGraph(AlgebraicRules.aeGraphRules(), 512, 8, 3);
            List<Integer> pool = new ArrayList<>();
            Map<Integer, int[]> expectedVals = new HashMap<>();
            Map<Integer, List<String>> expectedEffects = new HashMap<>();
            Deque<Integer> scopeMarks = new ArrayDeque<>();

            String[] pureNames = {"x", "y", "z"};
            for (int i = 0; i < 3; i++) {
                int id = g.addOpaque(pureNames[i], PrimitiveKind.INT, true, false, true, null);
                int[] vals = new int[assignments.length];
                for (int a = 0; a < assignments.length; a++) vals[a] = assignments[a][i];
                pool.add(id);
                expectedVals.put(id, vals);
                expectedEffects.put(id, List.of());
            }
            String[] effNames = {"e0", "e1", "e2"};
            for (int i = 0; i < 3; i++) {
                int id = g.addOpaque(effNames[i], PrimitiveKind.INT, false, false, true, null);
                int[] vals = new int[assignments.length];
                for (int a = 0; a < assignments.length; a++) vals[a] = assignments[a][3 + i];
                pool.add(id);
                expectedVals.put(id, vals);
                expectedEffects.put(id, List.of(effNames[i]));
            }
            for (int c : new int[] {0, 1, -1, 7, 32, Integer.MIN_VALUE}) {
                int id = g.addConst(c, PrimitiveKind.INT);
                int[] vals = new int[assignments.length];
                java.util.Arrays.fill(vals, c);
                pool.add(id);
                expectedVals.put(id, vals);
                expectedEffects.put(id, List.of());
            }

            for (int step = 0; step < 60; step++) {
                int scopeAct = rng.nextInt(8);
                if (scopeAct == 0 && scopeMarks.size() < 4) {
                    g.enterScope();
                    scopeMarks.push(pool.size());
                } else if (scopeAct == 1 && !scopeMarks.isEmpty()) {
                    g.exitScope();
                    int mark = scopeMarks.pop();
                    while (pool.size() > mark) {
                        pool.removeLast();
                    }
                }
                int id;
                int[] refVals = new int[assignments.length];
                List<String> refEffs = new ArrayList<>();
                if (rng.nextInt(4) == 0) {
                    int a = pool.get(rng.nextInt(pool.size()));
                    ENode.Op uop = rng.nextBoolean() ? ENode.Op.NEG : ENode.Op.BIT_NOT;
                    boolean drop = g.isDroppable(a);
                    int[] va = expectedVals.get(a);
                    for (int k = 0; k < assignments.length; k++) {
                        refVals[k] = uop == ENode.Op.NEG ? -va[k] : ~va[k];
                    }
                    refEffs.addAll(expectedEffects.get(a));
                    id = g.addAndElaborate(ENode.unary(uop, PrimitiveKind.INT, a), drop);
                } else {
                    int a = pool.get(rng.nextInt(pool.size()));
                    int b = pool.get(rng.nextInt(pool.size()));
                    ENode.Op bop = binOps[rng.nextInt(binOps.length)];
                    boolean drop = g.isDroppable(a) && g.isDroppable(b);
                    int[] va = expectedVals.get(a);
                    int[] vb = expectedVals.get(b);
                    for (int k = 0; k < assignments.length; k++) {
                        refVals[k] = evalIntBinary(bop, va[k], vb[k]);
                    }
                    refEffs.addAll(expectedEffects.get(a));
                    refEffs.addAll(expectedEffects.get(b));
                    id = g.addAndElaborate(ENode.binary(bop, PrimitiveKind.INT, a, b), drop);
                }
                int root = g.find(id);
                expectedVals.putIfAbsent(root, refVals);
                expectedEffects.putIfAbsent(root, refEffs);
                pool.add(root);

                // Every constant and every ENode in root must match the semantic oracle & preserve
                // non-droppable subsequence order (BIP096-I1).
                ENode cn = g.constantOf(root);
                if (cn != null) {
                    int cv = ((Number) cn.literal()).intValue();
                    for (int k = 0; k < assignments.length; k++) {
                        Assertions.assertEquals(refVals[k], cv);
                    }
                }
                for (ENode alt : g.nodesIn(root)) {
                    for (int k = 0; k < assignments.length; k++) {
                        int actual = evalClassNode(g, alt, assignments[k], new HashMap<>());
                        Assertions.assertEquals(refVals[k], actual);
                    }
                    List<String> altEffs = new ArrayList<>();
                    collectNodeEffects(g, alt, altEffs);
                    Assertions.assertTrue(
                            isSubsequence(altEffs, refEffs),
                            "Effects reordered or duplicated: expected subsequence of "
                                    + refEffs
                                    + ", got "
                                    + altEffs);
                }
            }
            while (!scopeMarks.isEmpty()) {
                g.exitScope();
                scopeMarks.pop();
            }
            g.verifyAcyclicityInvariants();
        }

        // Frozen nodesIn must return an unmodifiable view
        AeGraph snap = new AeGraph(AlgebraicRules.aeGraphRules());
        int c = snap.addConst(1, PrimitiveKind.INT);
        Assertions.assertThrows(
                UnsupportedOperationException.class,
                () -> snap.nodesIn(c).add(ENode.constVal(2, PrimitiveKind.INT)));
    }

    private static int evalIntBinary(ENode.Op op, int a, int b) {
        return switch (op) {
            case ADD -> a + b;
            case SUB -> a - b;
            case MUL -> a * b;
            case BIT_AND -> a & b;
            case BIT_OR -> a | b;
            case BIT_XOR -> a ^ b;
            case SHL -> a << b;
            case SHR -> a >> b;
            case USHR -> a >>> b;
            default -> throw new IllegalStateException("Unexpected op: " + op);
        };
    }

    private static int evalClassNode(AeGraph g, ENode node, int[] env, Map<Integer, Integer> memo) {
        return switch (node.op()) {
            case CONST -> ((Number) node.literal()).intValue();
            case OPAQUE ->
                    switch (node.symbol()) {
                        case "x" -> env[0];
                        case "y" -> env[1];
                        case "z" -> env[2];
                        case "e0" -> env[3];
                        case "e1" -> env[4];
                        case "e2" -> env[5];
                        default -> throw new IllegalStateException("Unknown sym: " + node.symbol());
                    };
            case NEG -> -evalClass(g, node.child(0), env, memo);
            case BIT_NOT -> ~evalClass(g, node.child(0), env, memo);
            default ->
                    evalIntBinary(
                            node.op(),
                            evalClass(g, node.child(0), env, memo),
                            evalClass(g, node.child(1), env, memo));
        };
    }

    private static int evalClass(AeGraph g, int id, int[] env, Map<Integer, Integer> memo) {
        int root = g.find(id);
        Integer cached = memo.get(root);
        if (cached != null) {
            return cached;
        }
        ENode first = g.nodesIn(root).iterator().next();
        int v = evalClassNode(g, first, env, memo);
        memo.put(root, v);
        return v;
    }

    private static void collectNodeEffects(AeGraph g, ENode node, List<String> out) {
        if (node.op() == ENode.Op.OPAQUE
                && node.symbol() != null
                && node.symbol().startsWith("e")) {
            out.add(node.symbol());
            return;
        }
        for (int i = 0; i < node.arity(); i++) {
            int ch = g.find(node.child(i));
            ENode first = g.nodesIn(ch).iterator().next();
            collectNodeEffects(g, first, out);
        }
    }

    private static boolean isSubsequence(List<String> sub, List<String> seq) {
        int j = 0;
        for (int i = 0; i < seq.size() && j < sub.size(); i++) {
            if (seq.get(i).equals(sub.get(j))) {
                j++;
            }
        }
        return j == sub.size();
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
        Assertions.assertTrue(g.allowsEffectRetainingRewrite());
        Assertions.assertFalse(
                new org.babblelang.ir.egraph.EGraph().allowsEffectRetainingRewrite());

        int eff = g.addOpaque("eff", PrimitiveKind.INT, false, false, true, null);
        int eff2 = g.addOpaque("eff2", PrimitiveKind.INT, false, false, true, null);
        int pureX = g.addOpaque("x", PrimitiveKind.INT, true, false, true, null);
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

        // Tier 2a: single-throw commutative swap allowed with droppable sibling, never two
        // non-droppable operands:
        int xPlusEff =
                g.addAndElaborate(
                        ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, pureX, eff), false, true);
        int effPlusX =
                g.addAndElaborate(
                        ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, eff, pureX), false, true);
        Assertions.assertEquals(xPlusEff, effPlusX);

        int eff1PlusEff2 =
                g.addAndElaborate(
                        ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, eff, eff2), false, true);
        int eff2PlusEff1 =
                g.addAndElaborate(
                        ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, eff2, eff), false, true);
        Assertions.assertNotEquals(eff1PlusEff2, eff2PlusEff1);

        // Effect-retaining cancelling/absorbing rules fire in AeGraph for integral/reflexive kinds
        // so AeGraphExtractor can emit discard prefixes (BIP096-I1):
        int mul0 =
                g.addAndElaborate(ENode.binary(ENode.Op.MUL, PrimitiveKind.INT, eff, zero), false);
        Assertions.assertEquals(zero, mul0);
        int subSelf =
                g.addAndElaborate(ENode.binary(ENode.Op.SUB, PrimitiveKind.INT, eff, eff), false);
        Assertions.assertEquals(zero, subSelf);
        int eqSelf =
                g.addAndElaborate(ENode.binary(ENode.Op.EQ, PrimitiveKind.BOOL, eff, eff), false);
        Assertions.assertEquals(Boolean.TRUE, g.constantOf(eqSelf).literal());
        int and0 =
                g.addAndElaborate(
                        ENode.binary(ENode.Op.BIT_AND, PrimitiveKind.INT, eff, zero), false);
        Assertions.assertEquals(zero, and0);
        int orM1 =
                g.addAndElaborate(
                        ENode.binary(ENode.Op.BIT_OR, PrimitiveKind.INT, eff, minusOne), false);
        Assertions.assertEquals(minusOne, orM1);
        int xorSelf =
                g.addAndElaborate(
                        ENode.binary(ENode.Op.BIT_XOR, PrimitiveKind.INT, eff, eff), false);
        Assertions.assertEquals(zero, xorSelf);

        // Strict IEEE-754 exclusions (BIP096-D2): never fold float/double a - a, 0 * a, or a == a:
        int effD = g.addOpaque("effD", PrimitiveKind.DOUBLE, false, false, false, null);
        int dZero = g.addConst(0.0, PrimitiveKind.DOUBLE);
        Assertions.assertNull(
                g.constantOf(
                        g.addAndElaborate(
                                ENode.binary(ENode.Op.SUB, PrimitiveKind.DOUBLE, effD, effD),
                                false)));
        Assertions.assertNull(
                g.constantOf(
                        g.addAndElaborate(
                                ENode.binary(ENode.Op.MUL, PrimitiveKind.DOUBLE, effD, dZero),
                                false)));
        Assertions.assertNull(
                g.constantOf(
                        g.addAndElaborate(
                                ENode.binary(ENode.Op.EQ, PrimitiveKind.BOOL, effD, effD), false)));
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
