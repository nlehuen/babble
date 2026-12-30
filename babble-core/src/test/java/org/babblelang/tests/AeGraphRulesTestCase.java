package org.babblelang.tests;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.effects.Effect;
import org.babblelang.ir.egraph.AeGraph;
import org.babblelang.ir.egraph.AlgebraicRules;
import org.babblelang.ir.egraph.BitwiseRules;
import org.babblelang.ir.egraph.ConversionRules;
import org.babblelang.ir.egraph.EGraph;
import org.babblelang.ir.egraph.ENode;
import org.babblelang.ir.egraph.ENodeConstFolder;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.PassContext;
import org.babblelang.opt.hir.HirAeGraphPass;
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
    public void testReorderableOperandsSwapButOrderPinnedOnesDoNot() {
        AeGraph g = new AeGraph(AlgebraicRules.aeGraphRules());
        int x = g.addOpaque("x", PrimitiveKind.INT, true, false, true, null);
        int y = g.addOpaque("y", PrimitiveKind.INT, true, false, true, null);
        int pinned = g.addOpaque("pinned", PrimitiveKind.INT, false, false, true, null);
        int ten = g.addConst(10, PrimitiveKind.INT);
        int divX = addMayThrow(g, ENode.binary(ENode.Op.FLOOR_DIV, PrimitiveKind.INT, ten, x));
        int divY = addMayThrow(g, ENode.binary(ENode.Op.FLOOR_DIV, PrimitiveKind.INT, ten, y));

        // BIP096-D4: both quotients may throw, and either exception may win.
        Assertions.assertEquals(
                addMayThrow(g, ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, divX, divY)),
                addMayThrow(g, ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, divY, divX)));

        // An operand with another effect keeps its place, and so does every parent of it, even
        // when the caller claims that the parent is reorderable.
        Assertions.assertNotEquals(
                addMayThrow(g, ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, divX, pinned)),
                addMayThrow(g, ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, pinned, divX)));
        int negPinned = addMayThrow(g, ENode.unary(ENode.Op.NEG, PrimitiveKind.INT, pinned));
        Assertions.assertNotEquals(
                addMayThrow(g, ENode.binary(ENode.Op.MUL, PrimitiveKind.INT, divX, negPinned)),
                addMayThrow(g, ENode.binary(ENode.Op.MUL, PrimitiveKind.INT, negPinned, divX)));
        g.verifyAcyclicityInvariants();
    }

    private static int addMayThrow(AeGraph g, ENode node) {
        return g.addAndElaborate(node, false, true, true);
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

        // Both sides non-droppable: (-effA) + effB MUST NEVER swap to effB - effA.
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

        // Memory-read droppable + mutating non-droppable MUST NOT swap (would reorder READ past
        // WRITE/IMPURE):
        int arr = g.addOpaque("arr", PrimitiveKind.NONE, true, true, false, null);
        int zeroIdx = g.addConst(0, PrimitiveKind.INT);
        int memRead =
                g.addAndElaborate(
                        ENode.read(ENode.Op.ARRAY_GET, null, 0, PrimitiveKind.INT, arr, zeroIdx),
                        true,
                        true);
        int mutReadOrder =
                g.addAndElaborate(
                        ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, negEffA, memRead), false);
        for (ENode n : g.nodesIn(mutReadOrder)) {
            Assertions.assertNotEquals(
                    ENode.Op.SUB,
                    n.op(),
                    "(-mutatingOpaque) + memRead must not swap to memRead - mutatingOpaque");
        }

        // Tier 2a: (-pureX) + effB -> effB - pureX and (-effA) + pureY -> pureY - effA ARE
        // allowed because pureX / pureY are pure droppable:
        int swapPureLeft =
                g.addAndElaborate(
                        ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, negPureX, effB), false);
        Assertions.assertTrue(
                g.nodesIn(swapPureLeft).stream()
                        .anyMatch(n ->
                                n.op() == ENode.Op.SUB
                                        && g.find(n.child(0)) == effB
                                        && g.find(n.child(1)) == pureX));
        int swapPureRight =
                g.addAndElaborate(
                        ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, negEffA, pureY), false);
        Assertions.assertTrue(
                g.nodesIn(swapPureRight).stream()
                        .anyMatch(n ->
                                n.op() == ENode.Op.SUB
                                        && g.find(n.child(0)) == pureY
                                        && g.find(n.child(1)) == effA));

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

        // Effect-retaining cancelling/absorbing rules fire on AeGraph (allowsEffectRetainingRewrite
        // == true) while cyclic EGraph keeps allowsEffectRetainingRewrite == false:
        int xPlusEffA =
                g.addAndElaborate(
                        ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, pureX, effA), false);
        Assertions.assertEquals(
                pureX,
                g.addAndElaborate(
                        ENode.binary(ENode.Op.SUB, PrimitiveKind.INT, xPlusEffA, effA), false));
        int xSubEffA =
                g.addAndElaborate(
                        ENode.binary(ENode.Op.SUB, PrimitiveKind.INT, pureX, effA), false);
        Assertions.assertEquals(
                pureX,
                g.addAndElaborate(
                        ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, xSubEffA, effA), false));
        int xXorEffA =
                g.addAndElaborate(
                        ENode.binary(ENode.Op.BIT_XOR, PrimitiveKind.INT, pureX, effA), false);
        Assertions.assertEquals(
                pureX,
                g.addAndElaborate(
                        ENode.binary(ENode.Op.BIT_XOR, PrimitiveKind.INT, xXorEffA, effA), false));

        Assertions.assertEquals(
                zero,
                g.addAndElaborate(
                        ENode.binary(ENode.Op.SHL, PrimitiveKind.INT, zero, effA), false));
        Assertions.assertEquals(
                minusOne,
                g.addAndElaborate(
                        ENode.binary(ENode.Op.SHR, PrimitiveKind.INT, minusOne, effA), false));
        Assertions.assertEquals(
                zero,
                g.addAndElaborate(ENode.binary(ENode.Op.MOD, PrimitiveKind.INT, effA, one), false));
        int effBool = g.addOpaque("effP", PrimitiveKind.BOOL, false, false, true, null);
        int bFalse = g.addConst(false, PrimitiveKind.BOOL);
        int bTrue = g.addConst(true, PrimitiveKind.BOOL);
        Assertions.assertEquals(
                Boolean.FALSE,
                g.constantOf(
                                g.addAndElaborate(
                                        ENode.binary(
                                                ENode.Op.BIT_AND,
                                                PrimitiveKind.BOOL,
                                                bFalse,
                                                effBool),
                                        false))
                        .literal());
        Assertions.assertEquals(
                Boolean.TRUE,
                g.constantOf(
                                g.addAndElaborate(
                                        ENode.binary(
                                                ENode.Op.BIT_OR,
                                                PrimitiveKind.BOOL,
                                                bTrue,
                                                effBool),
                                        false))
                        .literal());
        Assertions.assertEquals(
                Boolean.FALSE,
                g.constantOf(
                                g.addAndElaborate(
                                        ENode.binary(
                                                ENode.Op.BIT_XOR,
                                                PrimitiveKind.BOOL,
                                                effBool,
                                                effBool),
                                        false))
                        .literal());

        int obj = g.addOpaque("obj", PrimitiveKind.NONE, true, false, false, null);
        int throwingNnInt = g.addAndElaborate(ENode.nonNull(PrimitiveKind.INT, obj), false, true);
        Assertions.assertNotEquals(
                obj, g.addAndElaborate(ENode.convert(PrimitiveKind.NONE, throwingNnInt), false));
        g.verifyAcyclicityInvariants();
    }

    @Test
    public void testBip096P1PrefixSeqAndTier2aHirPass() {
        EffectSet pureThrowNonTerm =
                new EffectSet(
                        EnumSet.of(Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC),
                        EnumSet.noneOf(Effect.class),
                        false,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false);
        EffectSet pureNothrowTerm =
                new EffectSet(
                        EnumSet.of(
                                Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC, Effect.NOTHROW),
                        EnumSet.noneOf(Effect.class),
                        false,
                        false,
                        false,
                        false,
                        false,
                        true,
                        false,
                        false,
                        false);

        ExprMeta intThrowMeta =
                new ExprMeta(10, PrimitiveKind.INT, -1, null, pureThrowNonTerm, true, false);
        ExprMeta boolThrowMeta =
                new ExprMeta(30, PrimitiveKind.BOOL, -1, null, pureThrowNonTerm, true, false);
        ExprMeta dblThrowMeta =
                new ExprMeta(40, PrimitiveKind.DOUBLE, -1, null, pureThrowNonTerm, true, false);
        ExprMeta intPureMeta =
                new ExprMeta(5, PrimitiveKind.INT, -1, null, pureNothrowTerm, true, false);

        HirVar xVar =
                new HirVar(
                        1,
                        "x",
                        VariableKind.PARAMETER,
                        100,
                        PrimitiveKind.INT,
                        false,
                        true,
                        false,
                        true);
        HirVar nzVar =
                new HirVar(
                        2,
                        "nz",
                        VariableKind.PARAMETER,
                        100,
                        PrimitiveKind.INT,
                        false,
                        true,
                        false,
                        true);
        HirVar rVar =
                new HirVar(
                        3,
                        "r",
                        VariableKind.DEFINITION,
                        100,
                        PrimitiveKind.INT,
                        false,
                        true,
                        false,
                        true);

        HirExpr fnAName = new HirExpr.NameRead("a", true, true, ExprMeta.of(1, PrimitiveKind.NONE));
        HirExpr fnBName = new HirExpr.NameRead("b", true, true, ExprMeta.of(2, PrimitiveKind.NONE));
        HirExpr fnCName = new HirExpr.NameRead("c", true, true, ExprMeta.of(3, PrimitiveKind.NONE));
        HirExpr fnDName = new HirExpr.NameRead("d", true, true, ExprMeta.of(4, PrimitiveKind.NONE));

        HirExpr mayThrowBody =
                new HirExpr.Throw(
                        new HirExpr.Const("boom", ExprMeta.of(1, PrimitiveKind.NONE, true, true)),
                        false,
                        ExprMeta.of(1, PrimitiveKind.NONE));

        HirFunction fnA =
                new HirFunction(
                        1,
                        "a",
                        "a",
                        -1,
                        null,
                        false,
                        new String[0],
                        List.of(),
                        List.of(),
                        List.of(),
                        0,
                        0,
                        -1,
                        -1,
                        PrimitiveKind.INT,
                        -1,
                        pureThrowNonTerm,
                        List.of(mayThrowBody),
                        1,
                        "test",
                        "I",
                        false);
        HirFunction fnB =
                new HirFunction(
                        2,
                        "b",
                        "b",
                        -1,
                        null,
                        false,
                        new String[0],
                        List.of(),
                        List.of(),
                        List.of(),
                        0,
                        0,
                        -1,
                        -1,
                        PrimitiveKind.INT,
                        -1,
                        pureThrowNonTerm,
                        List.of(mayThrowBody),
                        2,
                        "test",
                        "I",
                        false);
        HirFunction fnC =
                new HirFunction(
                        3,
                        "c",
                        "c",
                        -1,
                        null,
                        false,
                        new String[0],
                        List.of(),
                        List.of(),
                        List.of(),
                        0,
                        0,
                        -1,
                        -1,
                        PrimitiveKind.BOOL,
                        -1,
                        pureThrowNonTerm,
                        List.of(mayThrowBody),
                        3,
                        "test",
                        "Z",
                        false);
        HirFunction fnD =
                new HirFunction(
                        4,
                        "d",
                        "d",
                        -1,
                        null,
                        false,
                        new String[0],
                        List.of(),
                        List.of(),
                        List.of(),
                        0,
                        0,
                        -1,
                        -1,
                        PrimitiveKind.DOUBLE,
                        -1,
                        pureThrowNonTerm,
                        List.of(mayThrowBody),
                        4,
                        "test",
                        "D",
                        false);

        java.util.function.IntFunction<HirExpr> callA =
                line ->
                        HirExpr.Call.directBabble(
                                fnAName, 1, List.of(), null, intThrowMeta.withLine(line));
        java.util.function.IntFunction<HirExpr> callB =
                line ->
                        HirExpr.Call.directBabble(
                                fnBName, 2, List.of(), null, intThrowMeta.withLine(line));
        HirExpr callC = HirExpr.Call.directBabble(fnCName, 3, List.of(), null, boolThrowMeta);
        java.util.function.IntFunction<HirExpr> callD =
                line ->
                        HirExpr.Call.directBabble(
                                fnDName, 4, List.of(), null, dblThrowMeta.withLine(line));

        HirExpr xRead = new HirExpr.VarRead(xVar, intPureMeta);
        HirExpr nzRead = new HirExpr.VarRead(nzVar, intPureMeta.withBounds(IntBounds.of(1, 100)));

        // Statements exercising Pillar 1 + Tier 2a:
        // 0: a()@10 - a()@11 => (def _ = a()@10; 0)
        HirExpr sSubSelf =
                new HirExpr.Binary(
                        HirExpr.BinaryOp.SUB,
                        callA.apply(10),
                        callA.apply(11),
                        "",
                        "",
                        intThrowMeta.withLine(10));
        // 1: (a()@12 + b()@13) - b()@14 => (def $t = a()@12; def _ = b()@13; $t)
        HirExpr sAddSubB =
                new HirExpr.Binary(
                        HirExpr.BinaryOp.SUB,
                        new HirExpr.Binary(
                                HirExpr.BinaryOp.ADD,
                                callA.apply(12),
                                callB.apply(13),
                                "",
                                "",
                                intThrowMeta.withLine(12)),
                        callB.apply(14),
                        "",
                        "",
                        intThrowMeta.withLine(12));
        // 2: (a()@15 - b()@16) - a()@17 => (def _ = a()@15; -b()@16)
        HirExpr sSubSubA =
                new HirExpr.Binary(
                        HirExpr.BinaryOp.SUB,
                        new HirExpr.Binary(
                                HirExpr.BinaryOp.SUB,
                                callA.apply(15),
                                callB.apply(16),
                                "",
                                "",
                                intThrowMeta.withLine(15)),
                        callA.apply(17),
                        "",
                        "",
                        intThrowMeta.withLine(15));
        // 3: 1 + (a()@18 - a()@19) => (def _ = a()@18; 1)
        HirExpr sNestedAdd =
                new HirExpr.Binary(
                        HirExpr.BinaryOp.ADD,
                        new HirExpr.Const(1, intPureMeta),
                        new HirExpr.Binary(
                                HirExpr.BinaryOp.SUB,
                                callA.apply(18),
                                callA.apply(19),
                                "",
                                "",
                                intThrowMeta.withLine(18)),
                        "",
                        "",
                        intThrowMeta.withLine(18));
        // 4: 0 * (a()@20 - a()@21) => (def _ = a()@20; 0)
        HirExpr sNestedMul0 =
                new HirExpr.Binary(
                        HirExpr.BinaryOp.MUL,
                        new HirExpr.Const(0, intPureMeta),
                        new HirExpr.Binary(
                                HirExpr.BinaryOp.SUB,
                                callA.apply(20),
                                callA.apply(21),
                                "",
                                "",
                                intThrowMeta.withLine(20)),
                        "",
                        "",
                        intThrowMeta.withLine(20));
        // 5: if c()@30 then x else x => (def _ = c()@30; x)
        HirExpr sSameBranchIf = new HirExpr.If(callC, xRead, xRead, intThrowMeta.withLine(30));
        // 6: 0.0 * d()@40 => MUST NOT fold to 0.0
        HirExpr sDoubleMul0 =
                new HirExpr.Binary(
                        HirExpr.BinaryOp.MUL,
                        new HirExpr.Const(0.0, ExprMeta.of(40, PrimitiveKind.DOUBLE)),
                        callD.apply(40),
                        "",
                        "",
                        dblThrowMeta);
        // 7: 0 * (a()@22 // b()@23) (unguarded divisor!) => MUST preserve a() // b()
        HirExpr sUnguardedDiv =
                new HirExpr.Binary(
                        HirExpr.BinaryOp.MUL,
                        new HirExpr.Const(0, intPureMeta),
                        new HirExpr.Binary(
                                HirExpr.BinaryOp.FLOOR_DIV,
                                callA.apply(22),
                                callB.apply(23),
                                "",
                                "",
                                intThrowMeta.withLine(22)),
                        "",
                        "",
                        intThrowMeta.withLine(22));
        // 8: 0 // nz (non-zero non-droppable not needed, test a()@24 + 1 + 2 => a()@24 + 3)
        HirExpr sTier2aAssoc =
                new HirExpr.Binary(
                        HirExpr.BinaryOp.ADD,
                        new HirExpr.Binary(
                                HirExpr.BinaryOp.ADD,
                                callA.apply(24),
                                new HirExpr.Const(1, intPureMeta),
                                "",
                                "",
                                intThrowMeta.withLine(24)),
                        new HirExpr.Const(2, intPureMeta),
                        "",
                        "",
                        intThrowMeta.withLine(24));
        // 9: 0 * nz (pure droppable non-zero var) => 0, and nz // nz => 1
        HirExpr sNzDivSelf =
                new HirExpr.Binary(HirExpr.BinaryOp.FLOOR_DIV, nzRead, nzRead, "", "", intPureMeta);
        // 10 & 11: def r = a()@50; r + a()@51 => reuses r
        HirExpr sDefR =
                new HirExpr.Def(
                        "r",
                        new org.babblelang.analysis.model.LoweringTargets.DefTarget(
                                org.babblelang.analysis.model.LoweringTargets.DefKind.LEXICAL, -1),
                        rVar,
                        callA.apply(50),
                        intThrowMeta.withLine(50));
        HirExpr sReuseR =
                new HirExpr.Binary(
                        HirExpr.BinaryOp.ADD,
                        new HirExpr.VarRead(rVar, intPureMeta),
                        callA.apply(51),
                        "",
                        "",
                        intThrowMeta.withLine(51));

        // Helper to optimize an isolated body so statement 0's $cse doesn't hoist across unrelated
        // test cases:
        java.util.function.Function<List<HirExpr>, List<HirExpr>> optBody =
                stmts -> {
                    HirFunction drv =
                            new HirFunction(
                                    100,
                                    "driver",
                                    "driver",
                                    -1,
                                    null,
                                    false,
                                    new String[0],
                                    List.of(rVar),
                                    List.of(),
                                    List.of(
                                            new org.babblelang.ir.hir.HirParam(
                                                    "x",
                                                    xVar,
                                                    PrimitiveKind.INT,
                                                    -1,
                                                    null,
                                                    -1,
                                                    null,
                                                    null,
                                                    null,
                                                    false,
                                                    1),
                                            new org.babblelang.ir.hir.HirParam(
                                                    "nz",
                                                    nzVar,
                                                    PrimitiveKind.INT,
                                                    -1,
                                                    null,
                                                    -1,
                                                    null,
                                                    null,
                                                    null,
                                                    false,
                                                    1)),
                                    2,
                                    2,
                                    -1,
                                    -1,
                                    PrimitiveKind.INT,
                                    -1,
                                    pureThrowNonTerm,
                                    stmts,
                                    1,
                                    "test",
                                    "I",
                                    false);
                    HirModule mod =
                            new HirModule(
                                    "TestMod",
                                    "test.ba",
                                    1,
                                    new String[0],
                                    new String[0],
                                    new boolean[0],
                                    List.of(),
                                    Map.of(1, fnA, 2, fnB, 3, fnC, 4, fnD, 100, drv),
                                    Map.of(),
                                    Map.of(),
                                    Map.of(),
                                    Map.of(),
                                    Map.of(),
                                    Map.of(),
                                    Map.of(),
                                    Map.of(),
                                    200,
                                    200,
                                    List.of());
                    return new HirAeGraphPass()
                            .run(mod, PassContext.of(2, true, null))
                            .module()
                            .function(100)
                            .body();
                };

        // 0: (def _ = a()@10; 0)
        List<HirExpr> out0 = optBody.apply(List.of(sSubSelf));
        HirExpr.Block b0 = Assertions.assertInstanceOf(HirExpr.Block.class, out0.get(0));
        Assertions.assertEquals(2, b0.statements().size());
        HirExpr.Def d0 = Assertions.assertInstanceOf(HirExpr.Def.class, b0.statements().get(0));
        Assertions.assertEquals(10, d0.value().meta().line());
        Assertions.assertEquals(
                0,
                Assertions.assertInstanceOf(HirExpr.Const.class, b0.statements().get(1)).value());

        // 1: (def $t = a()@12; def _ = b()@13; $t)
        List<HirExpr> out1 = optBody.apply(List.of(sAddSubB));
        HirExpr.Block b1 = Assertions.assertInstanceOf(HirExpr.Block.class, out1.get(0));
        Assertions.assertEquals(3, b1.statements().size());
        HirExpr.Def b1d0 = Assertions.assertInstanceOf(HirExpr.Def.class, b1.statements().get(0));
        HirExpr.Def b1d1 = Assertions.assertInstanceOf(HirExpr.Def.class, b1.statements().get(1));
        Assertions.assertEquals(12, b1d0.value().meta().line());
        Assertions.assertEquals(13, b1d1.value().meta().line());
        HirExpr.VarRead b1Tail =
                Assertions.assertInstanceOf(HirExpr.VarRead.class, b1.statements().get(2));
        Assertions.assertEquals(b1d0.var().id(), b1Tail.var().id());

        // 2: (def _ = a()@15; -b()@16)
        List<HirExpr> out2 = optBody.apply(List.of(sSubSubA));
        HirExpr.Block b2 = Assertions.assertInstanceOf(HirExpr.Block.class, out2.get(0));
        Assertions.assertEquals(2, b2.statements().size());
        Assertions.assertEquals(
                15,
                Assertions.assertInstanceOf(HirExpr.Def.class, b2.statements().get(0))
                        .value()
                        .meta()
                        .line());
        Assertions.assertEquals(
                HirExpr.UnaryOp.NEGATE,
                Assertions.assertInstanceOf(HirExpr.Unary.class, b2.statements().get(1)).op());

        // 3: (def _ = a()@18; 1)
        List<HirExpr> out3 = optBody.apply(List.of(sNestedAdd));
        HirExpr.Block b3 = Assertions.assertInstanceOf(HirExpr.Block.class, out3.get(0));
        Assertions.assertEquals(2, b3.statements().size());
        Assertions.assertEquals(
                18,
                Assertions.assertInstanceOf(HirExpr.Def.class, b3.statements().get(0))
                        .value()
                        .meta()
                        .line());
        Assertions.assertEquals(
                1,
                Assertions.assertInstanceOf(HirExpr.Const.class, b3.statements().get(1)).value());

        // 4: (def _ = a()@20; 0)
        List<HirExpr> out4 = optBody.apply(List.of(sNestedMul0));
        HirExpr.Block b4 = Assertions.assertInstanceOf(HirExpr.Block.class, out4.get(0));
        Assertions.assertEquals(2, b4.statements().size());
        Assertions.assertEquals(
                0,
                Assertions.assertInstanceOf(HirExpr.Const.class, b4.statements().get(1)).value());

        // 5: (def _ = c()@30; x)
        List<HirExpr> out5 = optBody.apply(List.of(sSameBranchIf));
        HirExpr.Block b5 = Assertions.assertInstanceOf(HirExpr.Block.class, out5.get(0));
        Assertions.assertEquals(2, b5.statements().size());
        Assertions.assertEquals(
                30,
                Assertions.assertInstanceOf(HirExpr.Def.class, b5.statements().get(0))
                        .value()
                        .meta()
                        .line());
        Assertions.assertEquals(
                xVar.id(),
                Assertions.assertInstanceOf(HirExpr.VarRead.class, b5.statements().get(1))
                        .var()
                        .id());

        // 6: 0.0 * d() NOT folded
        List<HirExpr> out6 = optBody.apply(List.of(sDoubleMul0));
        HirExpr.Binary b6 = Assertions.assertInstanceOf(HirExpr.Binary.class, out6.get(0));
        Assertions.assertEquals(HirExpr.BinaryOp.MUL, b6.op());

        // 7: 0 * (a() // b()) preserves a() // b()
        List<HirExpr> out7 = optBody.apply(List.of(sUnguardedDiv));
        HirExpr.Block b7 = Assertions.assertInstanceOf(HirExpr.Block.class, out7.get(0));
        HirExpr.Def b7d = Assertions.assertInstanceOf(HirExpr.Def.class, b7.statements().get(0));
        Assertions.assertEquals(
                HirExpr.BinaryOp.FLOOR_DIV,
                Assertions.assertInstanceOf(HirExpr.Binary.class, b7d.value()).op());
        Assertions.assertEquals(
                0,
                Assertions.assertInstanceOf(HirExpr.Const.class, b7.statements().get(1)).value());

        // 8: (a() + 1) + 2 => a() + 3
        List<HirExpr> out8 = optBody.apply(List.of(sTier2aAssoc));
        HirExpr.Binary b8 = Assertions.assertInstanceOf(HirExpr.Binary.class, out8.get(0));
        Assertions.assertEquals(HirExpr.BinaryOp.ADD, b8.op());
        Assertions.assertEquals(
                3, Assertions.assertInstanceOf(HirExpr.Const.class, b8.right()).value());

        // 9: nz // nz => 1
        List<HirExpr> out9 = optBody.apply(List.of(sNzDivSelf));
        Assertions.assertEquals(
                1, Assertions.assertInstanceOf(HirExpr.Const.class, out9.get(0)).value());

        // 10 & 11: def r = a()@50; r + a()@51 => def r = a()@50; r + r
        List<HirExpr> out10 = optBody.apply(List.of(sDefR, sReuseR));
        HirExpr.Binary b11 = Assertions.assertInstanceOf(HirExpr.Binary.class, out10.get(1));
        Assertions.assertEquals(
                rVar.id(),
                Assertions.assertInstanceOf(HirExpr.VarRead.class, b11.right()).var().id());

        // 12 (Finding 1): (10 // x) - (0 + (10 // x)) => (def _ = 10 // x; 0), single eval
        HirExpr div10xLeft =
                new HirExpr.Binary(
                        HirExpr.BinaryOp.FLOOR_DIV,
                        new HirExpr.Const(10, intPureMeta),
                        xRead,
                        "",
                        "",
                        intThrowMeta.withLine(55));
        HirExpr div10xRight =
                new HirExpr.Binary(
                        HirExpr.BinaryOp.FLOOR_DIV,
                        new HirExpr.Const(10, intPureMeta),
                        xRead,
                        "",
                        "",
                        intThrowMeta.withLine(56));
        HirExpr sFinding1 =
                new HirExpr.Binary(
                        HirExpr.BinaryOp.SUB,
                        div10xLeft,
                        new HirExpr.Binary(
                                HirExpr.BinaryOp.ADD,
                                new HirExpr.Const(0, intPureMeta),
                                div10xRight,
                                "",
                                "",
                                intThrowMeta.withLine(56)),
                        "",
                        "",
                        intThrowMeta.withLine(55));
        List<HirExpr> out12 = optBody.apply(List.of(sFinding1));
        HirExpr.Block b12 = Assertions.assertInstanceOf(HirExpr.Block.class, out12.get(0));
        Assertions.assertEquals(2, b12.statements().size());
        Assertions.assertEquals(
                HirExpr.BinaryOp.FLOOR_DIV,
                Assertions.assertInstanceOf(
                                HirExpr.Binary.class,
                                Assertions.assertInstanceOf(
                                                HirExpr.Def.class, b12.statements().get(0))
                                        .value())
                        .op());
        Assertions.assertEquals(
                0,
                Assertions.assertInstanceOf(HirExpr.Const.class, b12.statements().get(1)).value());

        // 13 (Finding 2a): ((def t = a()@60; t) + b()@61) - b()@62 => (def $t = a()@60; def _ =
        // b()@61; $t)
        HirVar tVar1 =
                new HirVar(
                        11,
                        "t",
                        VariableKind.DEFINITION,
                        100,
                        PrimitiveKind.INT,
                        false,
                        true,
                        false,
                        true);
        HirExpr blkT1 =
                new HirExpr.Block(
                        List.of(
                                new HirExpr.Def(
                                        "t",
                                        new org.babblelang.analysis.model.LoweringTargets.DefTarget(
                                                org.babblelang.analysis.model.LoweringTargets
                                                        .DefKind.LEXICAL,
                                                -1),
                                        tVar1,
                                        callA.apply(60),
                                        intThrowMeta.withLine(60)),
                                new HirExpr.VarRead(tVar1, intPureMeta)),
                        false,
                        new String[0],
                        List.of(tVar1),
                        -1,
                        intThrowMeta.withLine(60));
        HirExpr sFinding2a =
                new HirExpr.Binary(
                        HirExpr.BinaryOp.SUB,
                        new HirExpr.Binary(
                                HirExpr.BinaryOp.ADD,
                                blkT1,
                                callB.apply(61),
                                "",
                                "",
                                intThrowMeta.withLine(60)),
                        callB.apply(62),
                        "",
                        "",
                        intThrowMeta.withLine(60));
        List<HirExpr> out13 = optBody.apply(List.of(sFinding2a));
        HirExpr.Block b13 = Assertions.assertInstanceOf(HirExpr.Block.class, out13.get(0));
        Assertions.assertEquals(3, b13.statements().size());
        HirExpr.Def b13d0 = Assertions.assertInstanceOf(HirExpr.Def.class, b13.statements().get(0));
        HirExpr.Def b13d1 = Assertions.assertInstanceOf(HirExpr.Def.class, b13.statements().get(1));
        Assertions.assertEquals(60, b13d0.value().meta().line());
        Assertions.assertEquals(61, b13d1.value().meta().line());
        Assertions.assertEquals(
                b13d0.var().id(),
                Assertions.assertInstanceOf(HirExpr.VarRead.class, b13.statements().get(2))
                        .var()
                        .id());

        // 14 (Finding 2b): (def t = a()@70 + 1; t) - 1 => a()@70 (single Call, no duplication)
        HirVar tVar2 =
                new HirVar(
                        12,
                        "t2",
                        VariableKind.DEFINITION,
                        100,
                        PrimitiveKind.INT,
                        false,
                        true,
                        false,
                        true);
        HirExpr blkT2 =
                new HirExpr.Block(
                        List.of(
                                new HirExpr.Def(
                                        "t2",
                                        new org.babblelang.analysis.model.LoweringTargets.DefTarget(
                                                org.babblelang.analysis.model.LoweringTargets
                                                        .DefKind.LEXICAL,
                                                -1),
                                        tVar2,
                                        new HirExpr.Binary(
                                                HirExpr.BinaryOp.ADD,
                                                callA.apply(70),
                                                new HirExpr.Const(1, intPureMeta),
                                                "",
                                                "",
                                                intThrowMeta.withLine(70)),
                                        intThrowMeta.withLine(70)),
                                new HirExpr.VarRead(tVar2, intPureMeta)),
                        false,
                        new String[0],
                        List.of(tVar2),
                        -1,
                        intThrowMeta.withLine(70));
        HirExpr sFinding2b =
                new HirExpr.Binary(
                        HirExpr.BinaryOp.SUB,
                        blkT2,
                        new HirExpr.Const(1, intPureMeta),
                        "",
                        "",
                        intThrowMeta.withLine(70));
        List<HirExpr> out14 = optBody.apply(List.of(sFinding2b));
        HirExpr.Call c14 = Assertions.assertInstanceOf(HirExpr.Call.class, out14.get(0));
        Assertions.assertEquals(70, c14.meta().line());

        // 15: Canonicalized Tier 2a constant-gathering when constants precede a() in e-class IDs
        HirExpr seedConsts =
                new HirExpr.Binary(
                        HirExpr.BinaryOp.ADD,
                        new HirExpr.Binary(
                                HirExpr.BinaryOp.ADD,
                                xRead,
                                new HirExpr.Const(1, intPureMeta),
                                "",
                                "",
                                intPureMeta),
                        new HirExpr.Const(2, intPureMeta),
                        "",
                        "",
                        intPureMeta);
        HirExpr sTier2aAfterConsts =
                new HirExpr.Binary(
                        HirExpr.BinaryOp.ADD,
                        new HirExpr.Binary(
                                HirExpr.BinaryOp.ADD,
                                callA.apply(80),
                                new HirExpr.Const(1, intPureMeta),
                                "",
                                "",
                                intThrowMeta.withLine(80)),
                        new HirExpr.Const(2, intPureMeta),
                        "",
                        "",
                        intThrowMeta.withLine(80));
        List<HirExpr> out15 = optBody.apply(List.of(seedConsts, sTier2aAfterConsts));
        HirExpr.Binary b15 = Assertions.assertInstanceOf(HirExpr.Binary.class, out15.get(1));
        Assertions.assertEquals(HirExpr.BinaryOp.ADD, b15.op());
        Assertions.assertEquals(
                3, Assertions.assertInstanceOf(HirExpr.Const.class, b15.right()).value());
    }

    @Test
    public void testAeGraphDefensiveRedirectDepthAndSafeHelperOps() {
        // Non-effect-retaining graph rejects replacing non-droppable class with const
        AeGraph gNoRetain = new AeGraph(AlgebraicRules.aeGraphRules(), 64, 16, 2, false);
        int x = gNoRetain.addOpaque("x", PrimitiveKind.INT, false, false, true, null);
        int zero = gNoRetain.addConst(0, PrimitiveKind.INT);
        int mulZero =
                gNoRetain.addAndElaborate(
                        ENode.binary(ENode.Op.MUL, PrimitiveKind.INT, x, zero), true);
        Assertions.assertNotEquals(zero, gNoRetain.find(mulZero));
        // Second identical node hits GVN even when non-droppable
        int mulZero2 =
                gNoRetain.addAndElaborate(
                        ENode.binary(ENode.Op.MUL, PrimitiveKind.INT, x, zero), true);
        Assertions.assertEquals(gNoRetain.find(mulZero), gNoRetain.find(mulZero2));

        // Safe helper ops: SYM_MIN / SYM_MAX / SYM_ABS vs opaque call + maxRewriteDepth=0
        AeGraph gShallow = new AeGraph(AlgebraicRules.aeGraphRules(), 64, 16, 0, true);
        int a = gShallow.addOpaque("a", PrimitiveKind.INT, true, false, true, null);
        int minSelf =
                gShallow.addAndElaborate(
                        ENode.call(AlgebraicRules.SYM_MIN, PrimitiveKind.INT, a, a), false);
        int maxSelf =
                gShallow.addAndElaborate(
                        ENode.call(AlgebraicRules.SYM_MAX, PrimitiveKind.INT, a, a), true);
        int negA = gShallow.addAndElaborate(ENode.unary(ENode.Op.NEG, PrimitiveKind.INT, a), true);
        int absNeg =
                gShallow.addAndElaborate(
                        ENode.call(AlgebraicRules.SYM_ABS, PrimitiveKind.INT, negA), true);
        int opaqueCall =
                gShallow.addAndElaborate(ENode.call("custom", PrimitiveKind.INT, a, a), true);
        Assertions.assertNotEquals(minSelf, opaqueCall);
        Assertions.assertTrue(gShallow.find(maxSelf) >= 0);
        Assertions.assertTrue(gShallow.find(absNeg) >= 0);
    }

    @Test
    public void testAeGraphBuilderDefensiveVisitNarrowNonNullConstAndRedirect() {
        // Direct AeGraph: maxEClassNodes=2 cap and allowEffectRetainingRewrite=true vs false
        // redirect
        AeGraph gTiny = new AeGraph(AlgebraicRules.aeGraphRules(), 64, 2, 2, true);
        int a = gTiny.addOpaque("a", PrimitiveKind.INT, true, false, true, null);
        int b = gTiny.addOpaque("b", PrimitiveKind.INT, true, false, true, null);
        int addAb =
                gTiny.addAndElaborate(ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, a, b), true);
        Assertions.assertTrue(gTiny.find(addAb) >= 0);
        gTiny.verifyAcyclicityInvariants();

        // HirAeGraphPass on hand-built HIR exercising visitConst, visitNarrow, and visitNonNull
        ExprMeta intPure = ExprMeta.of(1, PrimitiveKind.INT);
        ExprMeta objPure = ExprMeta.of(1, PrimitiveKind.NONE);
        HirVar boxedParam =
                new HirVar(
                        1,
                        "bp",
                        VariableKind.PARAMETER,
                        0,
                        PrimitiveKind.NONE,
                        false,
                        true,
                        false,
                        true,
                        true);
        HirVar capVar =
                new HirVar(
                        2,
                        "cv",
                        VariableKind.DEFINITION,
                        0,
                        PrimitiveKind.NONE,
                        false,
                        true,
                        false,
                        true,
                        true,
                        true);
        HirVar strVar =
                new HirVar(
                        3,
                        "sv",
                        VariableKind.PARAMETER,
                        0,
                        PrimitiveKind.NONE,
                        false,
                        true,
                        false,
                        true,
                        true);

        HirExpr wideConst = new HirExpr.Const(5, intPure.withWideningRank(0));
        HirExpr checkedConst = new HirExpr.Const(7, intPure.withCheckedType("int"));
        HirExpr boundsNarrow =
                HirExpr.Annotation.narrow(
                        new HirExpr.VarRead(strVar, objPure),
                        HirExpr.NarrowKind.BOUNDS,
                        10,
                        "int",
                        intPure.withBounds(IntBounds.of(0, 4)));
        HirExpr safeBoxedNarrow =
                HirExpr.Annotation.narrow(
                        new HirExpr.VarRead(boxedParam, objPure),
                        HirExpr.NarrowKind.NON_NULL,
                        11,
                        "int",
                        intPure);
        HirExpr capturedNarrow =
                HirExpr.Annotation.narrow(
                        new HirExpr.VarRead(capVar, objPure),
                        HirExpr.NarrowKind.NON_NULL,
                        12,
                        "int",
                        intPure);
        HirExpr widenedNarrow =
                HirExpr.Annotation.narrow(
                        new HirExpr.VarRead(boxedParam, objPure),
                        HirExpr.NarrowKind.NON_NULL,
                        13,
                        "int",
                        intPure.withWideningRank(0));
        HirExpr checkedNonNull =
                HirExpr.Coerce.nonNull(
                        new HirExpr.VarRead(strVar, objPure),
                        "string",
                        objPure.withCheckedType("string"));
        HirExpr widenedNonNull =
                HirExpr.Coerce.nonNull(
                        new HirExpr.VarRead(strVar, objPure),
                        "string",
                        objPure.withWideningRank(0));
        HirExpr pureLitNonNull =
                HirExpr.Coerce.nonNull(new HirExpr.Const("ok", objPure), "string", objPure);

        HirFunction fn =
                new HirFunction(
                        1,
                        "aeEdges",
                        "aeEdges",
                        -1,
                        null,
                        false,
                        new String[0],
                        List.of(),
                        List.of(),
                        List.of(),
                        1,
                        1,
                        -1,
                        -1,
                        PrimitiveKind.NONE,
                        -1,
                        EffectSet.EMPTY,
                        List.of(
                                wideConst,
                                checkedConst,
                                boundsNarrow,
                                safeBoxedNarrow,
                                capturedNarrow,
                                widenedNarrow,
                                checkedNonNull,
                                widenedNonNull,
                                pureLitNonNull),
                        1,
                        "TestMod",
                        "()V",
                        false);
        HirModule mod =
                new HirModule(
                        "TestMod",
                        "test.ba",
                        1,
                        new String[0],
                        new String[0],
                        new boolean[0],
                        List.of(),
                        Map.of(1, fn),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        10,
                        1,
                        List.of(),
                        org.babblelang.ir.hir.HirTensorSymMeta.EMPTY);

        var out = new HirAeGraphPass().run(mod, PassContext.of(2, false, null));
        Assertions.assertTrue(out.module().function(1).body().size() >= 9);
    }
}
