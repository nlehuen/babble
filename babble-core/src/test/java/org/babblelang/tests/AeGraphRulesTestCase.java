package org.babblelang.tests;

import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.egraph.AeGraph;
import org.babblelang.ir.egraph.AlgebraicRules;
import org.babblelang.ir.egraph.ConversionRules;
import org.babblelang.ir.egraph.EGraph;
import org.babblelang.ir.egraph.ENode;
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
}
