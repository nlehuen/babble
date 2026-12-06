package org.babblelang.tests;

import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.egraph.AeGraph;
import org.babblelang.ir.egraph.AlgebraicRules;
import org.babblelang.ir.egraph.BitwiseRules;
import org.babblelang.ir.egraph.ConversionRules;
import org.babblelang.ir.egraph.EGraph;
import org.babblelang.ir.egraph.ENode;
import org.babblelang.ir.egraph.ENodeConstFolder;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Unit tests verifying shared {@link AlgebraicRules}, {@link
 * org.babblelang.ir.egraph.BitwiseRules}, and {@link ConversionRules} across cyclic {@link EGraph}
 * and acyclic {@link AeGraph} ({@code BIP057-I2}).
 */
public class AeGraphRulesTestCase {

    @Test
    public void testCrossStatementInverseAndConstantGatheringIntAndLong() {
        AeGraph g = new AeGraph(AlgebraicRules.aeGraphRules());
        int x = g.addOpaque("x", PrimitiveKind.INT, true, false, true, null);
        int y = g.addOpaque("y", PrimitiveKind.INT, true, false, true, null);
        int c1 = g.addConst(10, PrimitiveKind.INT);
        int c2 = g.addConst(20, PrimitiveKind.INT);

        // (x + 10) - 10 == x
        int xPlus10 = g.addAndElaborate(ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, x, c1), true);
        int back =
                g.addAndElaborate(ENode.binary(ENode.Op.SUB, PrimitiveKind.INT, xPlus10, c1), true);
        Assertions.assertEquals(x, back);

        // (x - y) + y == x and (x + y) - x == y
        int xMinusY = g.addAndElaborate(ENode.binary(ENode.Op.SUB, PrimitiveKind.INT, x, y), true);
        Assertions.assertEquals(
                x,
                g.addAndElaborate(ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, xMinusY, y), true));
        int xPlusY = g.addAndElaborate(ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, x, y), true);
        Assertions.assertEquals(
                y,
                g.addAndElaborate(ENode.binary(ENode.Op.SUB, PrimitiveKind.INT, xPlusY, x), true));

        // (x + 10) + 20 == x + 30
        int c30 = g.addConst(30, PrimitiveKind.INT);
        int xPlus30 =
                g.addAndElaborate(ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, x, c30), true);
        int chain =
                g.addAndElaborate(ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, xPlus10, c2), true);
        Assertions.assertEquals(xPlus30, chain);

        // Wraparound MIN_VALUE: (x + MIN_VALUE) + MIN_VALUE == x
        int minInt = g.addConst(Integer.MIN_VALUE, PrimitiveKind.INT);
        int xPlusMin =
                g.addAndElaborate(ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, x, minInt), true);
        int wrapBack =
                g.addAndElaborate(
                        ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, xPlusMin, minInt), true);
        Assertions.assertEquals(x, wrapBack);

        // x + (-y) == x - y and x - (-y) == x + y
        int negY = g.addAndElaborate(ENode.unary(ENode.Op.NEG, PrimitiveKind.INT, y), true);
        Assertions.assertEquals(
                xMinusY,
                g.addAndElaborate(ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, x, negY), true));
        Assertions.assertEquals(
                xPlusY,
                g.addAndElaborate(ENode.binary(ENode.Op.SUB, PrimitiveKind.INT, x, negY), true));

        // (x + y) + z == x + (y + z) via bounded associativity
        int z = g.addOpaque("z", PrimitiveKind.INT, true, false, true, null);
        int xyZ = g.addAndElaborate(ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, xPlusY, z), true);
        int yz = g.addAndElaborate(ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, y, z), true);
        int xYz = g.addAndElaborate(ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, x, yz), true);
        Assertions.assertEquals(xyZ, xYz);
        g.verifyAcyclicityInvariants();
    }

    @Test
    public void testBitwiseRulesAcrossCyclicAndAcyclicGraphs() {
        // Acyclic AeGraph
        AeGraph ag = new AeGraph(AlgebraicRules.aeGraphRules());
        int x = ag.addOpaque("x", PrimitiveKind.INT, true, false, true, null);
        int y = ag.addOpaque("y", PrimitiveKind.INT, true, false, true, null);
        int zero = ag.addConst(0, PrimitiveKind.INT);
        int m1 = ag.addConst(-1, PrimitiveKind.INT);
        int c255 = ag.addConst(255, PrimitiveKind.INT);
        int c15 = ag.addConst(15, PrimitiveKind.INT);
        int c32 = ag.addConst(32, PrimitiveKind.INT);

        int notX = ag.addAndElaborate(ENode.unary(ENode.Op.BIT_NOT, PrimitiveKind.INT, x), true);
        Assertions.assertEquals(
                x,
                ag.addAndElaborate(ENode.unary(ENode.Op.BIT_NOT, PrimitiveKind.INT, notX), true));
        Assertions.assertEquals(
                zero,
                ag.addAndElaborate(
                        ENode.binary(ENode.Op.BIT_AND, PrimitiveKind.INT, x, zero), true));
        Assertions.assertEquals(
                x,
                ag.addAndElaborate(ENode.binary(ENode.Op.BIT_AND, PrimitiveKind.INT, x, m1), true));
        Assertions.assertEquals(
                zero,
                ag.addAndElaborate(
                        ENode.binary(ENode.Op.BIT_AND, PrimitiveKind.INT, x, notX), true));
        Assertions.assertEquals(
                m1,
                ag.addAndElaborate(
                        ENode.binary(ENode.Op.BIT_OR, PrimitiveKind.INT, x, notX), true));
        Assertions.assertEquals(
                notX,
                ag.addAndElaborate(ENode.binary(ENode.Op.BIT_XOR, PrimitiveKind.INT, x, m1), true));

        // (x ^ y) ^ y == x
        int xy = ag.addAndElaborate(ENode.binary(ENode.Op.BIT_XOR, PrimitiveKind.INT, x, y), true);
        Assertions.assertEquals(
                x,
                ag.addAndElaborate(ENode.binary(ENode.Op.BIT_XOR, PrimitiveKind.INT, xy, y), true));

        // (x & 255) & 15 == x & 15
        int x255 =
                ag.addAndElaborate(
                        ENode.binary(ENode.Op.BIT_AND, PrimitiveKind.INT, x, c255), true);
        int x15 =
                ag.addAndElaborate(ENode.binary(ENode.Op.BIT_AND, PrimitiveKind.INT, x, c15), true);
        Assertions.assertEquals(
                x15,
                ag.addAndElaborate(
                        ENode.binary(ENode.Op.BIT_AND, PrimitiveKind.INT, x255, c15), true));

        // Shift by 0 and 32 (masked & 31 == 0) -> x; 0 << y -> 0; -1 >> y -> -1
        Assertions.assertEquals(
                x, ag.addAndElaborate(ENode.binary(ENode.Op.SHL, PrimitiveKind.INT, x, c32), true));
        Assertions.assertEquals(
                zero,
                ag.addAndElaborate(ENode.binary(ENode.Op.USHR, PrimitiveKind.INT, zero, y), true));
        Assertions.assertEquals(
                m1, ag.addAndElaborate(ENode.binary(ENode.Op.SHR, PrimitiveKind.INT, m1, y), true));

        // Long shift by 32 is NOT identity, shift by 64 IS identity
        int lx = ag.addOpaque("lx", PrimitiveKind.LONG, true, false, true, null);
        int c64 = ag.addConst(64, PrimitiveKind.INT);
        int shl32 =
                ag.addAndElaborate(ENode.binary(ENode.Op.SHL, PrimitiveKind.LONG, lx, c32), true);
        Assertions.assertNotEquals(lx, shl32);
        Assertions.assertEquals(
                lx,
                ag.addAndElaborate(ENode.binary(ENode.Op.SHL, PrimitiveKind.LONG, lx, c64), true));

        // Cyclic EGraph gets the exact same bitwise rules via AlgebraicRules.optimizerRules()
        EGraph cg = new EGraph();
        int cx = cg.add(ENode.opaque("x", PrimitiveKind.INT));
        int ck = cg.add(ENode.opaque("k", PrimitiveKind.INT));
        int cxk = cg.add(ENode.binary(ENode.Op.BIT_XOR, PrimitiveKind.INT, cx, ck));
        int cxkk = cg.add(ENode.binary(ENode.Op.BIT_XOR, PrimitiveKind.INT, cxk, ck));
        cg.saturate(AlgebraicRules.optimizerRules(), 6, 64);
        Assertions.assertTrue(cg.areEquivalent(cxkk, cx));
        ag.verifyAcyclicityInvariants();
    }

    @Test
    public void testConversionRulesBoxUnboxAsNarrowNonNullWiden() {
        AeGraph g = new AeGraph(AlgebraicRules.aeGraphRules());
        int x = g.addOpaque("x", PrimitiveKind.INT, true, false, true, null);
        int boxed = g.addAndElaborate(ENode.convert(PrimitiveKind.NONE, x), true);
        Assertions.assertTrue(g.isNonNull(boxed));

        // unbox(box(x)) -> x
        Assertions.assertEquals(
                x, g.addAndElaborate(ENode.convert(PrimitiveKind.INT, boxed), true));
        // box(x) as int -> x
        Assertions.assertEquals(
                x,
                g.addAndElaborate(
                        ENode.asCast(
                                ConversionRules.exactPrimitiveDescriptor(PrimitiveKind.INT),
                                PrimitiveKind.INT,
                                boxed),
                        true));
        // narrow[NON_NULL | int](box(x)) -> x
        Assertions.assertEquals(
                x,
                g.addAndElaborate(
                        ENode.narrow(
                                ConversionRules.narrowKey("NON_NULL", 1, ""),
                                PrimitiveKind.INT,
                                boxed),
                        true));
        Assertions.assertEquals(
                x,
                g.addAndElaborate(
                        ENode.narrow(
                                ConversionRules.narrowKey("IS_TYPE", 2, "int"),
                                PrimitiveKind.INT,
                                boxed),
                        true));
        // nonnull(box(x)):obj -> box(x); nonnull(box(x)):int -> x
        Assertions.assertEquals(
                boxed, g.addAndElaborate(ENode.nonNull(PrimitiveKind.NONE, boxed), true));
        Assertions.assertEquals(
                x, g.addAndElaborate(ENode.nonNull(PrimitiveKind.INT, boxed), true));

        // Lossless widen chain: widen[long](widen[int](b:byte)) -> widen[long](b)
        int b = g.addOpaque("b", PrimitiveKind.BYTE, true, false, true, null);
        int wInt = g.addAndElaborate(ENode.widen(2, PrimitiveKind.INT, b), true);
        int wLong = g.addAndElaborate(ENode.widen(3, PrimitiveKind.LONG, wInt), true);
        int directLong = g.addAndElaborate(ENode.widen(3, PrimitiveKind.LONG, b), true);
        Assertions.assertEquals(wLong, directLong);

        // Strict IEEE-754 floating-point non-rewriting
        int d = g.addOpaque("d", PrimitiveKind.DOUBLE, true, false, true, null);
        int dZero = g.addConst(0.0, PrimitiveKind.DOUBLE);
        Assertions.assertNotEquals(
                d,
                g.addAndElaborate(
                        ENode.binary(ENode.Op.ADD, PrimitiveKind.DOUBLE, d, dZero), true));
        Assertions.assertNull(
                g.constantOf(
                        g.addAndElaborate(
                                ENode.binary(ENode.Op.MUL, PrimitiveKind.DOUBLE, d, dZero), true)));
        g.verifyAcyclicityInvariants();
    }

    @Test
    public void testENodeConstFolderAllKindsAndEdgeCases() {
        AeGraph g = new AeGraph(AlgebraicRules.aeGraphRules());
        int i5 = g.addConst(5, PrimitiveKind.INT);
        int i0 = g.addConst(0, PrimitiveKind.INT);
        int l5 = g.addConst(5L, PrimitiveKind.LONG);
        int l0 = g.addConst(0L, PrimitiveKind.LONG);
        int f2 = g.addConst(2.0f, PrimitiveKind.FLOAT);
        int d2 = g.addConst(2.0, PrimitiveKind.DOUBLE);
        int bT = g.addConst(true, PrimitiveKind.BOOL);
        int bF = g.addConst(false, PrimitiveKind.BOOL);
        int chA = g.addConst('a', PrimitiveKind.CHAR);
        int chB = g.addConst('b', PrimitiveKind.CHAR);
        int sA = g.addConst("hi", PrimitiveKind.NONE);
        int sB = g.addConst("lo", PrimitiveKind.NONE);

        // foldConvertOrWiden across all primitive kinds + non-primitive/mismatched guards
        Assertions.assertEquals(
                (byte) 5,
                ENodeConstFolder.tryFold(g, ENode.convert(PrimitiveKind.BYTE, i5)).literal());
        Assertions.assertEquals(
                (short) 5,
                ENodeConstFolder.tryFold(g, ENode.convert(PrimitiveKind.SHORT, i5)).literal());
        Assertions.assertEquals(
                5, ENodeConstFolder.tryFold(g, ENode.convert(PrimitiveKind.INT, l5)).literal());
        Assertions.assertEquals(
                5L, ENodeConstFolder.tryFold(g, ENode.widen(3, PrimitiveKind.LONG, i5)).literal());
        Assertions.assertEquals(
                5.0f,
                ENodeConstFolder.tryFold(g, ENode.convert(PrimitiveKind.FLOAT, i5)).literal());
        Assertions.assertEquals(
                5.0,
                ENodeConstFolder.tryFold(g, ENode.widen(5, PrimitiveKind.DOUBLE, i5)).literal());
        Assertions.assertEquals(
                true, ENodeConstFolder.tryFold(g, ENode.convert(PrimitiveKind.BOOL, bT)).literal());
        Assertions.assertEquals(
                'a', ENodeConstFolder.tryFold(g, ENode.convert(PrimitiveKind.CHAR, chA)).literal());
        Assertions.assertNull(ENodeConstFolder.tryFold(g, ENode.convert(PrimitiveKind.NONE, i5)));
        Assertions.assertNull(ENodeConstFolder.tryFold(g, ENode.convert(PrimitiveKind.INT, sA)));
        Assertions.assertNull(ENodeConstFolder.tryFold(g, ENode.convert(PrimitiveKind.CHAR, i5)));

        // Unary BIT_NOT, NEG, NOT + guards
        Assertions.assertEquals(
                ~5,
                ENodeConstFolder.tryFold(g, ENode.unary(ENode.Op.BIT_NOT, PrimitiveKind.INT, i5))
                        .literal());
        Assertions.assertEquals(
                ~5L,
                ENodeConstFolder.tryFold(g, ENode.unary(ENode.Op.BIT_NOT, PrimitiveKind.LONG, l5))
                        .literal());
        Assertions.assertNull(
                ENodeConstFolder.tryFold(
                        g, ENode.unary(ENode.Op.BIT_NOT, PrimitiveKind.DOUBLE, d2)));
        Assertions.assertEquals(
                -2.0f,
                ENodeConstFolder.tryFold(g, ENode.unary(ENode.Op.NEG, PrimitiveKind.FLOAT, f2))
                        .literal());
        Assertions.assertEquals(
                -2.0,
                ENodeConstFolder.tryFold(g, ENode.unary(ENode.Op.NEG, PrimitiveKind.DOUBLE, d2))
                        .literal());
        Assertions.assertNull(
                ENodeConstFolder.tryFold(g, ENode.unary(ENode.Op.NEG, PrimitiveKind.BYTE, i5)));

        // Binary div/mod by zero, shifts, float/double/bool/string
        Assertions.assertNull(
                ENodeConstFolder.tryFold(g, ENode.binary(ENode.Op.DIV, PrimitiveKind.INT, i5, i0)));
        Assertions.assertNull(
                ENodeConstFolder.tryFold(g, ENode.binary(ENode.Op.MOD, PrimitiveKind.INT, i5, i0)));
        Assertions.assertNull(
                ENodeConstFolder.tryFold(
                        g, ENode.binary(ENode.Op.DIV, PrimitiveKind.LONG, l5, l0)));
        Assertions.assertNull(
                ENodeConstFolder.tryFold(
                        g, ENode.binary(ENode.Op.MOD, PrimitiveKind.LONG, l5, l0)));
        Assertions.assertEquals(
                true,
                ENodeConstFolder.tryFold(
                                g, ENode.binary(ENode.Op.BIT_XOR, PrimitiveKind.BOOL, bT, bF))
                        .literal());
        Assertions.assertEquals(
                4.0f,
                ENodeConstFolder.tryFold(g, ENode.binary(ENode.Op.ADD, PrimitiveKind.FLOAT, f2, f2))
                        .literal());
        Assertions.assertEquals(
                4.0,
                ENodeConstFolder.tryFold(
                                g, ENode.binary(ENode.Op.MUL, PrimitiveKind.DOUBLE, d2, d2))
                        .literal());
        Assertions.assertNull(
                ENodeConstFolder.tryFold(
                        g, ENode.binary(ENode.Op.BIT_AND, PrimitiveKind.FLOAT, f2, f2)));
        Assertions.assertNull(
                ENodeConstFolder.tryFold(
                        g, ENode.binary(ENode.Op.BIT_AND, PrimitiveKind.DOUBLE, d2, d2)));
        Assertions.assertNull(
                ENodeConstFolder.tryFold(
                        g, ENode.binary(ENode.Op.ADD, PrimitiveKind.BYTE, i5, i5)));
        String longStr = "x".repeat(700);
        int sLong = g.addConst(longStr, PrimitiveKind.NONE);
        Assertions.assertNull(
                ENodeConstFolder.tryFold(
                        g, ENode.binary(ENode.Op.ADD, PrimitiveKind.NONE, sLong, sLong)));

        // Comparisons: bool, string, char, float, double, unsupported
        Assertions.assertEquals(
                true,
                ENodeConstFolder.tryFold(g, ENode.binary(ENode.Op.NEQ, PrimitiveKind.BOOL, bT, bF))
                        .literal());
        Assertions.assertNull(
                ENodeConstFolder.tryFold(g, ENode.binary(ENode.Op.LT, PrimitiveKind.BOOL, bT, bF)));
        Assertions.assertEquals(
                true,
                ENodeConstFolder.tryFold(g, ENode.binary(ENode.Op.NEQ, PrimitiveKind.BOOL, sA, sB))
                        .literal());
        Assertions.assertEquals(
                false,
                ENodeConstFolder.tryFold(g, ENode.binary(ENode.Op.EQ, PrimitiveKind.BOOL, sA, sB))
                        .literal());
        Assertions.assertNull(
                ENodeConstFolder.tryFold(g, ENode.binary(ENode.Op.LT, PrimitiveKind.BOOL, sA, sB)));
        Assertions.assertEquals(
                true,
                ENodeConstFolder.tryFold(g, ENode.binary(ENode.Op.LT, PrimitiveKind.BOOL, chA, chB))
                        .literal());
        Assertions.assertEquals(
                true,
                ENodeConstFolder.tryFold(g, ENode.binary(ENode.Op.EQ, PrimitiveKind.BOOL, f2, f2))
                        .literal());
        Assertions.assertEquals(
                false,
                ENodeConstFolder.tryFold(g, ENode.binary(ENode.Op.GT, PrimitiveKind.BOOL, d2, d2))
                        .literal());
    }

    @Test
    public void testConversionRulesDescriptorsChainsAndEdgeCases() {
        for (PrimitiveKind k : PrimitiveKind.values()) {
            String desc = ConversionRules.exactPrimitiveDescriptor(k);
            Assertions.assertNotNull(desc);
        }
        Assertions.assertEquals("", ConversionRules.exactPrimitiveDescriptor(PrimitiveKind.NONE));
        Assertions.assertFalse(
                ConversionRules.matchesExactPrimitiveNarrow(PrimitiveKind.INT, null));
        Assertions.assertFalse(
                ConversionRules.matchesExactPrimitiveNarrow(PrimitiveKind.NONE, "int"));
        Assertions.assertTrue(
                ConversionRules.matchesExactPrimitiveNarrow(PrimitiveKind.BYTE, "byte"));
        Assertions.assertTrue(
                ConversionRules.matchesExactPrimitiveNarrow(PrimitiveKind.SHORT, "short"));
        Assertions.assertTrue(
                ConversionRules.matchesExactPrimitiveNarrow(PrimitiveKind.LONG, "long"));
        Assertions.assertTrue(
                ConversionRules.matchesExactPrimitiveNarrow(PrimitiveKind.FLOAT, "float"));
        Assertions.assertTrue(
                ConversionRules.matchesExactPrimitiveNarrow(PrimitiveKind.DOUBLE, "double"));
        Assertions.assertTrue(
                ConversionRules.matchesExactPrimitiveNarrow(PrimitiveKind.BOOL, "bool"));
        Assertions.assertTrue(
                ConversionRules.matchesExactPrimitiveNarrow(PrimitiveKind.CHAR, "char"));
        Assertions.assertEquals("NON_NULL|1|", ConversionRules.narrowKey("NON_NULL", 1, null));

        AeGraph g = new AeGraph(AlgebraicRules.aeGraphRules());
        int b = g.addOpaque("b", PrimitiveKind.BYTE, true, false, true, null);
        int i = g.addOpaque("i", PrimitiveKind.INT, true, false, true, null);
        int obj = g.addOpaque("o", PrimitiveKind.NONE, true, false, false, null);

        // Same-kind convert and widen identity
        Assertions.assertEquals(i, g.addAndElaborate(ENode.convert(PrimitiveKind.INT, i), true));
        Assertions.assertEquals(i, g.addAndElaborate(ENode.widen(2, PrimitiveKind.INT, i), true));

        // Lossless convert chains: byte -> int -> long collapses to byte -> long;
        // byte -> int -> double collapses to byte -> double
        int bToI = g.addAndElaborate(ENode.convert(PrimitiveKind.INT, b), true);
        int bToLDirect = g.addAndElaborate(ENode.convert(PrimitiveKind.LONG, b), true);
        Assertions.assertEquals(
                bToLDirect, g.addAndElaborate(ENode.convert(PrimitiveKind.LONG, bToI), true));
        int bToDDirect = g.addAndElaborate(ENode.convert(PrimitiveKind.DOUBLE, b), true);
        Assertions.assertEquals(
                bToDDirect, g.addAndElaborate(ENode.convert(PrimitiveKind.DOUBLE, bToI), true));

        // box(narrow[int](obj)) -> narrow[obj](obj); box(nonNull[int](obj)) -> obj when droppable
        int narrowedInt =
                g.addAndElaborate(
                        ENode.narrow(
                                ConversionRules.narrowKey("IS_TYPE", 4, "int"),
                                PrimitiveKind.INT,
                                obj),
                        true,
                        true);
        int boxedNarrow = g.addAndElaborate(ENode.convert(PrimitiveKind.NONE, narrowedInt), true);
        int directNarrowObj =
                g.addAndElaborate(
                        ENode.narrow(
                                ConversionRules.narrowKey("IS_TYPE", 4, "int"),
                                PrimitiveKind.NONE,
                                obj),
                        true,
                        true);
        Assertions.assertEquals(directNarrowObj, boxedNarrow);

        int nnInt = g.addAndElaborate(ENode.nonNull(PrimitiveKind.INT, obj), true, true);
        Assertions.assertEquals(
                obj, g.addAndElaborate(ENode.convert(PrimitiveKind.NONE, nnInt), true));

        // Mismatched AS / malformed NARROW keys do not collapse
        int boxed = g.addAndElaborate(ENode.convert(PrimitiveKind.NONE, i), true);
        int badAs = g.addAndElaborate(ENode.asCast("other", PrimitiveKind.INT, boxed), true);
        Assertions.assertNotEquals(i, badAs);
        int badNarrow1 =
                g.addAndElaborate(ENode.narrow("malformed", PrimitiveKind.INT, boxed), true);
        Assertions.assertNotEquals(i, badNarrow1);
        int badNarrow2 =
                g.addAndElaborate(
                        ENode.narrow(
                                ConversionRules.narrowKey("IS_TYPE", 3, "long"),
                                PrimitiveKind.INT,
                                boxed),
                        true);
        Assertions.assertNotEquals(i, badNarrow2);

        // BitwiseRules on cyclic EGraph (hits non-canonicalizing commutativity & bool rules)
        EGraph cg = new EGraph();
        int ca = cg.add(ENode.opaque("a", PrimitiveKind.INT));
        int cb = cg.add(ENode.opaque("b", PrimitiveKind.INT));
        int cAnd = cg.add(ENode.binary(ENode.Op.BIT_AND, PrimitiveKind.INT, ca, cb));
        int cAndRev = cg.add(ENode.binary(ENode.Op.BIT_AND, PrimitiveKind.INT, cb, ca));
        int cp = cg.add(ENode.opaque("p", PrimitiveKind.BOOL));
        int cTrue = cg.add(ENode.constVal(true, PrimitiveKind.BOOL));
        int cXorT = cg.add(ENode.binary(ENode.Op.BIT_XOR, PrimitiveKind.BOOL, cp, cTrue));
        int cNotP = cg.add(ENode.unary(ENode.Op.NOT, PrimitiveKind.BOOL, cp));
        cg.saturate(BitwiseRules.rules(), 6, 64);
        Assertions.assertTrue(cg.areEquivalent(cAnd, cAndRev));
        Assertions.assertTrue(cg.areEquivalent(cXorT, cNotP));
        g.verifyAcyclicityInvariants();
    }

    @Test
    public void testNonDroppableOperandsPreserveEvaluationAndOrderAcrossAllRules() {
        AeGraph g = new AeGraph(AlgebraicRules.aeGraphRules());
        int effA = g.addOpaque("effA", PrimitiveKind.INT, false, false, true, null);
        int effB = g.addOpaque("effB", PrimitiveKind.INT, false, false, true, null);
        int pureX = g.addOpaque("x", PrimitiveKind.INT, true, false, true, null);
        int pureY = g.addOpaque("y", PrimitiveKind.INT, true, false, true, null);
        int zero = g.addConst(0, PrimitiveKind.INT);
        int one = g.addConst(1, PrimitiveKind.INT);
        int minusOne = g.addConst(-1, PrimitiveKind.INT);

        // Regression for Blocker #1: (-effA) + effB and (-pureX) + effB and (-effA) + pureY must
        // NEVER emit SUB(rhs, lhs), whereas (-pureX) + pureY DOES emit SUB(pureY, pureX) and
        // effA + (-effB) DOES emit SUB(effA, effB).
        int negEffA = g.addAndElaborate(ENode.unary(ENode.Op.NEG, PrimitiveKind.INT, effA), false);
        int negPureX = g.addAndElaborate(ENode.unary(ENode.Op.NEG, PrimitiveKind.INT, pureX), true);
        int negEffB = g.addAndElaborate(ENode.unary(ENode.Op.NEG, PrimitiveKind.INT, effB), false);

        int swapImpureBoth =
                g.addAndElaborate(
                        ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, negEffA, effB), false);
        for (ENode n : g.nodesIn(swapImpureBoth)) {
            Assertions.assertNotEquals(
                    ENode.Op.SUB, n.op(), "(-effA) + effB must not swap to effB - effA");
        }
        int swapImpureRight =
                g.addAndElaborate(
                        ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, negPureX, effB), false);
        for (ENode n : g.nodesIn(swapImpureRight)) {
            Assertions.assertNotEquals(
                    ENode.Op.SUB, n.op(), "(-pureX) + effB must not swap to effB - pureX");
        }
        int swapImpureLeft =
                g.addAndElaborate(
                        ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, negEffA, pureY), false);
        for (ENode n : g.nodesIn(swapImpureLeft)) {
            Assertions.assertNotEquals(
                    ENode.Op.SUB, n.op(), "(-effA) + pureY must not swap to pureY - effA");
        }

        int swapPureBoth =
                g.addAndElaborate(
                        ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, negPureX, pureY), true);
        int pureYSubX =
                g.addAndElaborate(
                        ENode.binary(ENode.Op.SUB, PrimitiveKind.INT, pureY, pureX), true);
        Assertions.assertEquals(pureYSubX, swapPureBoth);

        int keepOrderAddNeg =
                g.addAndElaborate(
                        ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, effA, negEffB), false);
        boolean foundOrderPreservingSub = false;
        for (ENode n : g.nodesIn(keepOrderAddNeg)) {
            if (n.op() == ENode.Op.SUB
                    && g.find(n.child(0)) == effA
                    && g.find(n.child(1)) == effB) {
                foundOrderPreservingSub = true;
            }
        }
        Assertions.assertTrue(foundOrderPreservingSub);

        // Inverse cancellations must NOT drop non-droppable operands:
        int xPlusEffA =
                g.addAndElaborate(
                        ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, pureX, effA), false);
        Assertions.assertNotEquals(
                pureX,
                g.addAndElaborate(
                        ENode.binary(ENode.Op.SUB, PrimitiveKind.INT, xPlusEffA, effA), false));
        int xSubEffA =
                g.addAndElaborate(
                        ENode.binary(ENode.Op.SUB, PrimitiveKind.INT, pureX, effA), false);
        Assertions.assertNotEquals(
                pureX,
                g.addAndElaborate(
                        ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, xSubEffA, effA), false));
        int xXorEffA =
                g.addAndElaborate(
                        ENode.binary(ENode.Op.BIT_XOR, PrimitiveKind.INT, pureX, effA), false);
        Assertions.assertNotEquals(
                pureX,
                g.addAndElaborate(
                        ENode.binary(ENode.Op.BIT_XOR, PrimitiveKind.INT, xXorEffA, effA), false));

        // Absorbers, shifts, mod, bool, and conversions must NOT drop non-droppable operands:
        Assertions.assertNull(
                g.constantOf(
                        g.addAndElaborate(
                                ENode.binary(ENode.Op.SHL, PrimitiveKind.INT, zero, effA), false)));
        Assertions.assertNull(
                g.constantOf(
                        g.addAndElaborate(
                                ENode.binary(ENode.Op.SHR, PrimitiveKind.INT, minusOne, effA),
                                false)));
        Assertions.assertNull(
                g.constantOf(
                        g.addAndElaborate(
                                ENode.binary(ENode.Op.MOD, PrimitiveKind.INT, effA, one), false)));
        int effBool = g.addOpaque("effP", PrimitiveKind.BOOL, false, false, true, null);
        int bFalse = g.addConst(false, PrimitiveKind.BOOL);
        int bTrue = g.addConst(true, PrimitiveKind.BOOL);
        Assertions.assertNull(
                g.constantOf(
                        g.addAndElaborate(
                                ENode.binary(ENode.Op.BIT_AND, PrimitiveKind.BOOL, bFalse, effBool),
                                false)));
        Assertions.assertNull(
                g.constantOf(
                        g.addAndElaborate(
                                ENode.binary(ENode.Op.BIT_OR, PrimitiveKind.BOOL, bTrue, effBool),
                                false)));
        Assertions.assertNull(
                g.constantOf(
                        g.addAndElaborate(
                                ENode.binary(
                                        ENode.Op.BIT_XOR, PrimitiveKind.BOOL, effBool, effBool),
                                false)));

        int obj = g.addOpaque("obj", PrimitiveKind.NONE, true, false, false, null);
        int throwingNnInt = g.addAndElaborate(ENode.nonNull(PrimitiveKind.INT, obj), false, true);
        Assertions.assertNotEquals(
                obj, g.addAndElaborate(ENode.convert(PrimitiveKind.NONE, throwingNnInt), false));
        g.verifyAcyclicityInvariants();
    }
}
