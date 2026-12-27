package org.babblelang.tests;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.babblelang.analysis.BuiltinAxioms;
import org.babblelang.analysis.interop.AxiomDumper;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.IntBounds.CmpOp;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.wasm.WasmCompiler;
import org.babblelang.backend.wasm.WasmProgramLinker;
import org.babblelang.backend.wasm.WatPrinter;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.MapModuleSource;
import org.babblelang.ir.IrTarget;
import org.babblelang.ir.hir.HirCanonicalPrinter;
import org.junit.jupiter.api.Test;

/**
 * Exhaustive boundary and randomized soundness property tests for {@link IntBounds} ({@code
 * BIP047-I1}, {@code BIP047-D2}, {@code BIP047-D3}, {@code BIP047-D4}, {@code BIP047-D12}).
 */
public class IntBoundsTestCase {

    // ---------------------------------------------------------------- normalization & holes

    @Test
    public void endpointTighteningAndConstantCollapse() {
        assertNull(IntBounds.of(5, 4));
        assertNull(IntBounds.of(5, 5, 5L));

        // [0, 10] \ {0} -> [1, 10] with 1 interval
        IntBounds b1 = IntBounds.of(0, 10, 0L);
        assertNotNull(b1);
        assertEquals(1L, b1.min());
        assertEquals(10L, b1.max());
        assertEquals(1, b1.intervalCount());
        assertTrue(b1.isPositive());
        assertTrue(b1.isNonZero());

        // [0, 2] \ {0, 2} -> exact 1
        IntBounds b2 = IntBounds.of(0, 2, 0L, 2L);
        assertNotNull(b2);
        assertTrue(b2.isConstant());
        assertEquals(1L, b2.min());
        assertEquals(1, b2.intervalCount());

        // Excluding out-of-range holes is a no-op; excluding all values yields null.
        IntBounds b3 = IntBounds.of(1, 3, -5L, 10L, 2L);
        assertNotNull(b3);
        assertEquals(2, b3.intervalCount());
        assertEquals(1L, b3.intervalMin(0));
        assertEquals(1L, b3.intervalMax(0));
        assertEquals(3L, b3.intervalMin(1));
        assertEquals(3L, b3.intervalMax(1));
        assertFalse(b3.contains(2L));
        assertNull(b3.excluding(1L).excluding(3L));
    }

    @Test
    public void coarseningCapProtectsZeroAndSmallestGapsMergeFirst() {
        // 20 disjoint values including a gap across 0L -> coarsens to <= MAX_INTERVALS (16)
        long[] values = new long[20];
        for (int i = 0; i < 10; i++) {
            values[i] = -100L + i * 2L; // gap of 1 between each
        }
        values[10] = -1L;
        values[11] = 1L; // gap {0} across 0L
        for (int i = 12; i < 20; i++) {
            values[i] = 100L + (i - 12) * 10L; // gap of 9 between each
        }
        IntBounds b = ofValues(values);
        assertNotNull(b);
        assertEquals(IntBounds.MAX_INTERVALS, b.intervalCount());
        assertTrue(b.isNonZero(), "0L gap must always be protected when coarsening");
        assertFalse(b.contains(0L));
        // Every input value must still be contained (soundness).
        for (long v : values) {
            assertTrue(b.contains(v), "Soundness violation: dropped valid value " + v);
        }
        // Wide gaps (size 9) on the positive side must survive ahead of size-1 gaps.
        assertFalse(b.contains(105L));
        assertFalse(b.contains(115L));
    }

    @Test
    public void discreteSetsWideExcludedRangesAndPartialWraparound() {
        // Discrete set {1, 42, 1337}
        IntBounds set = ofValues(1337L, 1L, 42L, 42L);
        assertNotNull(set);
        assertEquals(3, set.intervalCount());
        assertTrue(set.contains(1L));
        assertTrue(set.contains(42L));
        assertTrue(set.contains(1337L));
        assertFalse(set.contains(10L));
        assertEquals(Boolean.FALSE, IntBounds.evalCmp(CmpOp.EQ, set, IntBounds.exact(10L)));

        // Exact shift & scale on discrete sets
        IntBounds shifted = IntBounds.add(set, IntBounds.exact(1L), PrimitiveKind.INT);
        assertEquals(ofValues(2L, 43L, 1338L), shifted);
        IntBounds scaled = IntBounds.mul(set, IntBounds.exact(2L), PrimitiveKind.INT);
        assertEquals(ofValues(2L, 84L, 2674L), scaled);

        // Wide excluded range: INT_FULL \ [0, 100] -> [INT_MIN, -1] U [101, INT_MAX]
        IntBounds excl = IntBounds.INT_FULL.excludingRange(0L, 100L);
        assertNotNull(excl);
        assertEquals(2, excl.intervalCount());
        assertTrue(excl.isNonZero());
        assertTrue(excl.contains(-1L));
        assertFalse(excl.contains(0L));
        assertFalse(excl.contains(50L));
        assertFalse(excl.contains(100L));
        assertTrue(excl.contains(101L));

        // Partial two's-complement wraparound splits into 2 intervals instead of INT_FULL
        IntBounds nearMax = IntBounds.of(Integer.MAX_VALUE - 5L, Integer.MAX_VALUE);
        IntBounds wrapped = IntBounds.add(nearMax, IntBounds.exact(3L), PrimitiveKind.INT);
        assertNotNull(wrapped);
        assertEquals(2, wrapped.intervalCount());
        assertTrue(wrapped.isNonZero());
        assertEquals(Integer.MIN_VALUE, wrapped.intervalMin(0));
        assertEquals(Integer.MIN_VALUE + 2L, wrapped.intervalMax(0));
        assertEquals(Integer.MAX_VALUE - 2L, wrapped.intervalMin(1));
        assertEquals(Integer.MAX_VALUE, wrapped.intervalMax(1));

        // Exact stepped ranges up to MAX_INTERVALS (16) elements
        IntBounds step5 =
                IntBounds.forDiscreteRange(
                        IntBounds.exact(0L),
                        IntBounds.exact(20L),
                        true,
                        IntBounds.exact(5L),
                        PrimitiveKind.INT);
        assertEquals(ofValues(0L, 5L, 10L, 15L, 20L), step5);

        // Math.abs on symmetric discrete set collapses to exact constant!
        IntBounds absSym = IntBounds.abs(ofValues(-5L, 5L), PrimitiveKind.INT);
        assertEquals(IntBounds.exact(5L), absSym);
        IntBounds absFull = IntBounds.abs(IntBounds.INT_FULL, PrimitiveKind.INT);
        assertNotNull(absFull);
        assertEquals(2, absFull.intervalCount());
        assertTrue(absFull.contains(Integer.MIN_VALUE));
        assertFalse(absFull.contains(-1L));
        assertTrue(absFull.contains(0L));

        // Exact floorMod wrapping across constant positive modulus
        IntBounds modWrap =
                IntBounds.floorMod(IntBounds.of(8L, 12L), IntBounds.exact(10L), PrimitiveKind.INT);
        assertEquals(ofIntervals(0L, 2L, 8L, 9L), modWrap);
        IntBounds modNoWrap =
                IntBounds.floorMod(IntBounds.of(12L, 15L), IntBounds.exact(10L), PrimitiveKind.INT);
        assertEquals(IntBounds.of(2L, 5L), modNoWrap);

        // Narrowing convert preserves wraparound precision
        IntBounds toByte =
                IntBounds.convert(IntBounds.of(125L, 130L), PrimitiveKind.INT, PrimitiveKind.BYTE);
        assertEquals(ofIntervals(-128L, -126L, 125L, 127L), toByte);
        assertEquals("[-128..-126] | [125..127]", toByte.toString());
    }

    @Test
    public void hullFallbackAndWideningConvergence() {
        // Two 8-interval bounds (8 * 8 = 64 > MAX_PAIRWISE_PRODUCTS = 32) trigger hull fallback.
        IntBounds a8 = ofValues(-15L, -11L, -7L, -3L, 3L, 7L, 11L, 15L);
        IntBounds b8 = ofValues(-14L, -10L, -6L, -2L, 2L, 6L, 10L, 14L);
        assertEquals(8, a8.intervalCount());
        assertEquals(8, b8.intervalCount());

        IntBounds sum = IntBounds.add(a8, b8, PrimitiveKind.INT);
        IntBounds diff = IntBounds.sub(a8, b8, PrimitiveKind.INT);
        IntBounds prod = IntBounds.mul(a8, b8, PrimitiveKind.INT);
        IntBounds div = IntBounds.floorDiv(a8, b8, PrimitiveKind.INT);
        IntBounds mod = IntBounds.floorMod(a8, b8, PrimitiveKind.INT);
        assertTrue(
                prod.isNonZero(), "Non-overflowing hull mul of non-zero bounds must stay non-zero");
        for (int i = 0; i < a8.intervalCount(); i++) {
            long av = a8.intervalMin(i);
            for (int j = 0; j < b8.intervalCount(); j++) {
                long bv = b8.intervalMin(j);
                int wrappedSum = (int) (av + bv);
                int wrappedDiff = (int) (av - bv);
                int wrappedProd = (int) (av * bv);
                assertTrue(sum.contains(wrappedSum));
                assertTrue(diff.contains(wrappedDiff));
                assertTrue(prod.contains(wrappedProd));
                assertTrue(div.contains(Math.floorDiv((int) av, (int) bv)));
                assertTrue(mod.contains(Math.floorMod((int) av, (int) bv)));
            }
        }

        // Loop widening on `var x = 0; while x < 1000 then (x += 2)` converges in O(1) steps
        // without drifting through 16 intervals, and preserves x >= 0.
        IntBounds cur = IntBounds.exact(0L);
        int iters = 0;
        while (iters < 10) {
            IntBounds body = IntBounds.meet(cur, IntBounds.of(Integer.MIN_VALUE, 999L));
            IntBounds step =
                    IntBounds.join(
                            cur, IntBounds.add(body, IntBounds.exact(2L), PrimitiveKind.INT));
            IntBounds next = IntBounds.widen(cur, step, PrimitiveKind.INT);
            iters++;
            if (next.equals(cur)) {
                break;
            }
            cur = next;
        }
        assertTrue(iters <= 4, "Widening x = x + 2 should converge rapidly, took " + iters);
        assertEquals(IntBounds.NON_NEGATIVE_INT, cur);

        // Widening preserves gaps untouched by next (e.g. {-1, 1} ∇ {-2, -1, 1, 2} keeps != 0).
        IntBounds prevNz = ofValues(-1L, 1L);
        IntBounds nextNz = ofValues(-2L, -1L, 1L, 2L);
        IntBounds wNz = IntBounds.widen(prevNz, nextNz, PrimitiveKind.INT);
        assertTrue(wNz.isNonZero(), "Widen must preserve 0-gap when next does not contain 0");
        assertTrue(prevNz.isSubsetOf(wNz));
        assertTrue(nextNz.isSubsetOf(wNz));
    }

    // ---------------------------------------------------------------- bijective hole shifting

    @Test
    public void bijectiveHoleShiftingAcrossWraparound() {
        // Canonical BIP047 motivating case: if (x == 1) ... else (100 // (x - 1))
        IntBounds x = IntBounds.INT_FULL.excluding(1L);
        assertNotNull(x);
        assertEquals(2, x.intervalCount());
        assertFalse(x.contains(1L));

        IntBounds xm1 = IntBounds.sub(x, IntBounds.exact(1L), PrimitiveKind.INT);
        assertNotNull(xm1);
        assertTrue(xm1.isNonZero(), "x != 1 must prove (x - 1) != 0 even across INT_MIN wrap");
        assertFalse(xm1.contains(0L));

        // 1 - x is also non-zero
        IntBounds oneMinusX = IntBounds.sub(IntBounds.exact(1L), x, PrimitiveKind.INT);
        assertNotNull(oneMinusX);
        assertTrue(oneMinusX.isNonZero());

        // x + (-1) is also non-zero
        IntBounds xPlusNeg1 = IntBounds.add(x, IntBounds.exact(-1L), PrimitiveKind.INT);
        assertNotNull(xPlusNeg1);
        assertTrue(xPlusNeg1.isNonZero());

        // Boundary exclusion with wraparound: x <= 0 -> x - 1 wraps at INT_MIN, yet 1 not in x => 0
        // not in (x - 1)!
        IntBounds nonPos = IntBounds.of(Integer.MIN_VALUE, 0);
        IntBounds nonPosMinus1 = IntBounds.sub(nonPos, IntBounds.exact(1L), PrimitiveKind.INT);
        assertNotNull(nonPosMinus1);
        assertTrue(nonPosMinus1.isNonZero());

        // Negation bijection: x != 0 => -x != 0 even when x includes INT_MIN
        IntBounds negNz = IntBounds.negate(IntBounds.NON_ZERO_INT, PrimitiveKind.INT);
        assertNotNull(negNz);
        assertTrue(negNz.isNonZero());

        // Odd constant multiplication bijection: x != 0 => x * 3 != 0 even with wraparound!
        IntBounds mulOdd =
                IntBounds.mul(IntBounds.NON_ZERO_INT, IntBounds.exact(3L), PrimitiveKind.INT);
        assertNotNull(mulOdd);
        assertTrue(mulOdd.isNonZero());

        // Even constant multiplication WITH overflow: x != 0 does NOT imply x * 2 != 0 (INT_MIN * 2
        // == 0)!
        IntBounds mulEvenOverflow =
                IntBounds.mul(IntBounds.NON_ZERO_INT, IntBounds.exact(2L), PrimitiveKind.INT);
        assertNotNull(mulEvenOverflow);
        assertTrue(mulEvenOverflow.contains(0L), "INT_MIN * 2 wraps to 0 in int32");

        // Non-constant multiplication WITH overflow: (2^16) * (2^16) == 0 in int32!
        IntBounds mulTwoNonZeroOverflow =
                IntBounds.mul(IntBounds.NON_ZERO_INT, IntBounds.NON_ZERO_INT, PrimitiveKind.INT);
        assertNotNull(mulTwoNonZeroOverflow);
        assertTrue(mulTwoNonZeroOverflow.contains(0L));

        // Non-constant multiplication WITHOUT overflow: [-100, 100]\{0} * [-100, 100]\{0} != 0!
        IntBounds smallNz = IntBounds.of(-100, 100, 0L);
        IntBounds smallProd = IntBounds.mul(smallNz, smallNz, PrimitiveKind.INT);
        assertNotNull(smallProd);
        assertTrue(smallProd.isNonZero());
    }

    // ---------------------------------------------------------------- join / meet / widen

    @Test
    public void joinTinyGapCaptureAndMeet() {
        // def sign = if flag then (-1) else (1) -> [-1, -1] U [1, 1] (nonZero!)
        IntBounds sign = IntBounds.join(IntBounds.exact(-1L), IntBounds.exact(1L));
        assertNotNull(sign);
        assertEquals(-1L, sign.min());
        assertEquals(1L, sign.max());
        assertTrue(sign.isNonZero());
        assertEquals(2, sign.intervalCount());
        assertFalse(sign.contains(0L));

        // Exact disjoint joins of any gap width (BIP047-D18)
        IntBounds gap4 = IntBounds.join(IntBounds.exact(0L), IntBounds.exact(5L));
        assertNotNull(gap4);
        assertEquals(2, gap4.intervalCount());
        assertFalse(gap4.contains(2L));

        IntBounds gapLarge = IntBounds.join(IntBounds.exact(0L), IntBounds.exact(1000L));
        assertNotNull(gapLarge);
        assertEquals(2, gapLarge.intervalCount());
        assertFalse(gapLarge.contains(500L));

        // Meet with excluded hole -> empty (null)
        assertNull(IntBounds.meet(sign, IntBounds.exact(0L)));
        assertEquals(Boolean.FALSE, IntBounds.evalCmp(CmpOp.EQ, sign, IntBounds.exact(0L)));
        assertEquals(Boolean.TRUE, IntBounds.evalCmp(CmpOp.NEQ, sign, IntBounds.exact(0L)));
    }

    @Test
    public void thresholdWideningPreservesNonNegativeAndConverges() {
        // Simulates: var i = 0; while i < n then (i += 1)
        IntBounds h = IntBounds.exact(0L);
        IntBounds next =
                IntBounds.join(h, IntBounds.add(h, IntBounds.exact(1L), PrimitiveKind.INT));
        IntBounds w = IntBounds.widen(h, next, PrimitiveKind.INT);
        assertNotNull(w);
        assertEquals(0L, w.min(), "Widening [0,0] -> [0,1] must preserve i >= 0");
        assertEquals(1L, w.max());
        IntBounds next2 =
                IntBounds.join(w, IntBounds.add(w, IntBounds.exact(1L), PrimitiveKind.INT));
        IntBounds w2 = IntBounds.widen(w, next2, PrimitiveKind.INT);
        assertEquals(IntBounds.NON_NEGATIVE_INT, w2);
    }

    // ---------------------------------------------------------------- BIP031 range derivation

    @Test
    public void discreteRangeLiteralBoundDerivation() {
        // 0..9 -> [0, 9]
        assertEquals(
                IntBounds.of(0, 9),
                IntBounds.forDiscreteRange(
                        IntBounds.exact(0), IntBounds.exact(9), true, null, PrimitiveKind.INT));
        // 0..<100 -> [0, 99]
        assertEquals(
                IntBounds.of(0, 99),
                IntBounds.forDiscreteRange(
                        IntBounds.exact(0), IntBounds.exact(100), false, null, PrimitiveKind.INT));
        // 1..<n -> [1, INT_MAX - 1]
        assertEquals(
                IntBounds.of(1, Integer.MAX_VALUE - 1L),
                IntBounds.forDiscreteRange(
                        IntBounds.exact(1), IntBounds.INT_FULL, false, null, PrimitiveKind.INT));
        // 5..<5 -> empty (null)
        assertNull(
                IntBounds.forDiscreteRange(
                        IntBounds.exact(5), IntBounds.exact(5), false, null, PrimitiveKind.INT));
        // 0..<INT_MIN -> empty (overflow-safe!)
        assertNull(
                IntBounds.forDiscreteRange(
                        IntBounds.INT_FULL,
                        IntBounds.exact(Integer.MIN_VALUE),
                        false,
                        null,
                        PrimitiveKind.INT));
        // 0L..<LONG_MIN -> empty (overflow-safe!)
        assertNull(
                IntBounds.forDiscreteRange(
                        IntBounds.LONG_FULL,
                        IntBounds.exact(Long.MIN_VALUE),
                        false,
                        null,
                        PrimitiveKind.LONG));
        // (3..<10).step(5) -> exact {3, 8} = [3, 8] \ {4, 5, 6, 7}
        IntBounds stepped =
                IntBounds.forDiscreteRange(
                        IntBounds.exact(3),
                        IntBounds.exact(10),
                        false,
                        IntBounds.exact(5),
                        PrimitiveKind.INT);
        assertEquals(IntBounds.of(3, 8, 4L, 5L, 6L, 7L), stepped);

        // (-1..1).step(2) -> {-1, 1} = [-1, 1] \ {0} (nonZero!)
        IntBounds oddSmall =
                IntBounds.forDiscreteRange(
                        IntBounds.exact(-1),
                        IntBounds.exact(1),
                        true,
                        IntBounds.exact(2),
                        PrimitiveKind.INT);
        assertEquals(IntBounds.of(-1, 1, 0L), oddSmall);
        assertTrue(oddSmall.isNonZero());

        // (-1..<n).step(2) -> zero-congruence hole: 0 is impossible for ANY n!
        IntBounds oddDynamic =
                IntBounds.forDiscreteRange(
                        IntBounds.exact(-1),
                        IntBounds.INT_FULL,
                        false,
                        IntBounds.exact(2),
                        PrimitiveKind.INT);
        assertNotNull(oddDynamic);
        assertTrue(oddDynamic.isNonZero());
        assertEquals(-1L, oddDynamic.min());
        assertEquals(Integer.MAX_VALUE - 1L, oddDynamic.max());

        // (-2..<n).step(2) -> hits 0 (-2 + 2 == 0), so 0 MUST be contained!
        IntBounds evenDynamic =
                IntBounds.forDiscreteRange(
                        IntBounds.exact(-2),
                        IntBounds.INT_FULL,
                        false,
                        IntBounds.exact(2),
                        PrimitiveKind.INT);
        assertNotNull(evenDynamic);
        assertTrue(evenDynamic.contains(0L));

        // Non-positive step -> null (always throws)
        assertNull(
                IntBounds.forDiscreteRange(
                        IntBounds.exact(0),
                        IntBounds.exact(10),
                        false,
                        IntBounds.of(-5, 0),
                        PrimitiveKind.INT));
    }

    // ---------------------------------------------------------------- exhaustive soundness fuzz

    @Test
    public void exhaustiveIntTransferSoundness() {
        long[] interesting = {
            Integer.MIN_VALUE,
            Integer.MIN_VALUE + 1L,
            -65536L,
            -100L,
            -3L,
            -2L,
            -1L,
            0L,
            1L,
            2L,
            3L,
            100L,
            65536L,
            Integer.MAX_VALUE - 1L,
            Integer.MAX_VALUE
        };
        List<IntBounds> intervals = buildSampleBounds(interesting, PrimitiveKind.INT);
        Random rng = new Random(0xB1047L);

        for (IntBounds a : intervals) {
            long[] sa = sampleValues(a, interesting, rng);
            // Unary negate
            IntBounds neg = IntBounds.negate(a, PrimitiveKind.INT);
            for (long av : sa) {
                int concrete = -(int) av;
                assertTrue(neg.contains(concrete), "negate failed for " + a + " at " + av);
            }
            for (IntBounds b : intervals) {
                long[] sb = sampleValues(b, interesting, rng);
                IntBounds add = IntBounds.add(a, b, PrimitiveKind.INT);
                IntBounds sub = IntBounds.sub(a, b, PrimitiveKind.INT);
                IntBounds mul = IntBounds.mul(a, b, PrimitiveKind.INT);
                IntBounds div = IntBounds.floorDiv(a, b, PrimitiveKind.INT);
                IntBounds mod = IntBounds.floorMod(a, b, PrimitiveKind.INT);
                IntBounds joined = IntBounds.join(a, b);
                IntBounds met = IntBounds.meet(a, b);

                for (long av : sa) {
                    assertTrue(joined.contains(av));
                    int ai = (int) av;
                    for (long bv : sb) {
                        int bi = (int) bv;
                        assertTrue(
                                add.contains((long) (ai + bi)),
                                "add failed: " + a + " + " + b + " at " + ai + "," + bi);
                        assertTrue(
                                sub.contains((long) (ai - bi)),
                                "sub failed: " + a + " - " + b + " at " + ai + "," + bi);
                        int wrappedMul = ai * bi;
                        assertTrue(
                                mul.contains(wrappedMul),
                                "mul failed: " + a + " * " + b + " at " + ai + "," + bi);
                        if (bi != 0) {
                            assertNotNull(div);
                            assertNotNull(mod);
                            assertTrue(
                                    div.contains(Math.floorDiv(ai, bi)),
                                    "floorDiv failed: " + a + " // " + b + " at " + ai + "," + bi);
                            assertTrue(
                                    mod.contains(Math.floorMod(ai, bi)),
                                    "floorMod failed: " + a + " mod " + b + " at " + ai + "," + bi);
                        }
                        if (av == bv) {
                            assertNotNull(met);
                            assertTrue(met.contains(av));
                        }
                        for (CmpOp op : CmpOp.values()) {
                            boolean concreteCmp = evalConcreteCmp(op, ai, bi);
                            Boolean abst = IntBounds.evalCmp(op, a, b);
                            if (abst != null) {
                                assertEquals(
                                        concreteCmp,
                                        abst,
                                        "evalCmp " + op + " failed on " + a + ", " + b);
                            }
                            IntBounds refined =
                                    IntBounds.refineLeft(op, a, b, concreteCmp, PrimitiveKind.INT);
                            assertNotNull(
                                    refined,
                                    "refineLeft returned null for valid witness "
                                            + ai
                                            + " "
                                            + op
                                            + " "
                                            + bi);
                            assertTrue(refined.contains(av));
                        }
                    }
                }
            }
        }
    }

    @Test
    public void exhaustiveLongTransferSoundness() {
        long[] interesting = {
            Long.MIN_VALUE,
            Long.MIN_VALUE + 1L,
            -1_000_000_000L,
            -2L,
            -1L,
            0L,
            1L,
            2L,
            1_000_000_000L,
            Long.MAX_VALUE - 1L,
            Long.MAX_VALUE
        };
        List<IntBounds> intervals = buildSampleBounds(interesting, PrimitiveKind.LONG);
        Random rng = new Random(0xB1047_64L);

        for (IntBounds a : intervals) {
            long[] sa = sampleValues(a, interesting, rng);
            IntBounds neg = IntBounds.negate(a, PrimitiveKind.LONG);
            for (long av : sa) {
                assertTrue(neg.contains(-av), "long negate failed for " + a + " at " + av);
            }
            for (IntBounds b : intervals) {
                long[] sb = sampleValues(b, interesting, rng);
                IntBounds add = IntBounds.add(a, b, PrimitiveKind.LONG);
                IntBounds sub = IntBounds.sub(a, b, PrimitiveKind.LONG);
                IntBounds mul = IntBounds.mul(a, b, PrimitiveKind.LONG);
                IntBounds div = IntBounds.floorDiv(a, b, PrimitiveKind.LONG);
                IntBounds mod = IntBounds.floorMod(a, b, PrimitiveKind.LONG);
                for (long av : sa) {
                    for (long bv : sb) {
                        assertTrue(add.contains(av + bv));
                        assertTrue(sub.contains(av - bv));
                        assertTrue(mul.contains(av * bv));
                        if (bv != 0L) {
                            assertNotNull(div);
                            assertNotNull(mod);
                            assertTrue(
                                    div.contains(Math.floorDiv(av, bv)),
                                    "long floorDiv failed: "
                                            + a
                                            + " // "
                                            + b
                                            + " at "
                                            + av
                                            + ","
                                            + bv);
                            assertTrue(
                                    mod.contains(Math.floorMod(av, bv)),
                                    "long floorMod failed: "
                                            + a
                                            + " mod "
                                            + b
                                            + " at "
                                            + av
                                            + ","
                                            + bv);
                        }
                    }
                }
            }
        }
    }

    private static List<IntBounds> buildSampleBounds(long[] pts, PrimitiveKind kind) {
        long kMin = IntBounds.minValue(kind);
        long kMax = IntBounds.maxValue(kind);
        List<IntBounds> list = new ArrayList<>();
        list.add(IntBounds.full(kind));
        list.add(IntBounds.nonZero(kind));
        list.add(IntBounds.nonNegative(kind));
        list.add(IntBounds.positive(kind));
        list.add(IntBounds.of(kMin, 0L));
        list.add(IntBounds.of(kMin, -1L));
        list.add(IntBounds.full(kind).excluding(1L));
        list.add(IntBounds.full(kind).excluding(-1L));
        list.add(IntBounds.of(-10, 10, 0L, 1L, -2L));
        list.add(IntBounds.of(0, 100));
        list.add(IntBounds.of(-5, -1));
        list.add(IntBounds.of(1, 5));
        list.add(IntBounds.of(kMin, kMin + 1L));
        list.add(IntBounds.of(kMax - 1L, kMax));
        for (long p : pts) {
            list.add(IntBounds.exact(p));
        }
        return list;
    }

    private static long[] sampleValues(IntBounds b, long[] pts, Random rng) {
        List<Long> vals = new ArrayList<>();
        vals.add(b.min());
        vals.add(b.max());
        for (long p : pts) {
            if (b.contains(p)) vals.add(p);
        }
        // Add 2 interior random points when range is wide.
        if (b.max() > b.min() + 1L) {
            for (int i = 0; i < 4; i++) {
                long span = b.max() - b.min();
                long cand =
                        span > 0L
                                ? b.min() + (Math.floorMod(rng.nextLong(), span))
                                : b.min() + (rng.nextInt(1000) & 0xFFFFL);
                if (b.contains(cand)) {
                    vals.add(cand);
                }
            }
        }
        return vals.stream().mapToLong(Long::longValue).distinct().toArray();
    }

    // ---------------------------------------------------------------- BIP047-I4 axioms &
    // cross-module

    @Test
    public void curatedAxiomReturnBoundsAndEmptyIsolation() throws Exception {
        java.lang.reflect.Method strLen = String.class.getMethod("length");
        java.lang.reflect.Method sbLen = StringBuilder.class.getMethod("length");
        java.lang.reflect.Method csLen = CharSequence.class.getMethod("length");
        java.lang.reflect.Method listSize = java.util.List.class.getMethod("size");
        java.lang.reflect.Method mapSize = java.util.Map.class.getMethod("size");
        java.lang.reflect.Method intRangeStep =
                org.babblelang.runtime.jvm.IntRange.class.getMethod("step");

        // Final / static JDK & runtime methods carry sound return bounds.
        assertEquals(
                IntBounds.NON_NEGATIVE_INT,
                BuiltinAxioms.standard().returnBounds(strLen, PrimitiveKind.INT));
        assertEquals(
                IntBounds.NON_NEGATIVE_INT,
                BuiltinAxioms.standard().returnBounds(sbLen, PrimitiveKind.INT));
        assertEquals(
                IntBounds.POSITIVE_INT,
                BuiltinAxioms.standard().returnBounds(intRangeStep, PrimitiveKind.INT));

        // Open interfaces must NOT carry unchecked nonneg axioms (a Babble class implementing
        // CharSequence/Collection/Map could legally return -1; BIP032 soundness invariant).
        assertNull(BuiltinAxioms.standard().returnBounds(csLen, PrimitiveKind.INT));
        assertNull(BuiltinAxioms.standard().returnBounds(listSize, PrimitiveKind.INT));
        assertNull(BuiltinAxioms.standard().returnBounds(mapSize, PrimitiveKind.INT));

        // BuiltinAxioms.EMPTY must know nothing (BIP019 invariant).
        assertNull(BuiltinAxioms.EMPTY.returnBounds(strLen, PrimitiveKind.INT));
        assertNull(BuiltinAxioms.EMPTY.returnBounds(sbLen, PrimitiveKind.INT));
        assertNull(BuiltinAxioms.EMPTY.returnBounds(intRangeStep, PrimitiveKind.INT));

        // AxiomDumper emits canonical surface `int(>= 0)` and `nonneg`/`positive` keywords.
        String strDump = AxiomDumper.dumpClass(String.class, BuiltinAxioms.standard().registry());
        assertTrue(
                strDump.contains("def length: fn nothrow foldable (): int(>= 0)"),
                "Expected int(>= 0) on String.length:\n" + strDump);
        String rangeDump =
                AxiomDumper.dumpClass(
                        org.babblelang.runtime.jvm.IntRange.class,
                        BuiltinAxioms.standard().registry());
        assertTrue(
                rangeDump.contains("def step: fn nothrow positive (): int"),
                "Expected positive on IntRange.step:\n" + rangeDump);
    }

    @Test
    public void randomizedGaloisSoundnessFuzzing() {
        java.util.Random rng = new java.util.Random(0xB1B047L);
        long[] edgeInts = {
            Integer.MIN_VALUE,
            Integer.MIN_VALUE + 1,
            -65536,
            -100,
            -3,
            -2,
            -1,
            0,
            1,
            2,
            3,
            100,
            65536,
            Integer.MAX_VALUE - 1,
            Integer.MAX_VALUE
        };
        long[] edgeLongs = {
            Long.MIN_VALUE,
            Long.MIN_VALUE + 1L,
            Integer.MIN_VALUE,
            -100L,
            -2L,
            -1L,
            0L,
            1L,
            2L,
            100L,
            Integer.MAX_VALUE,
            Long.MAX_VALUE - 1L,
            Long.MAX_VALUE
        };
        for (PrimitiveKind kind : new PrimitiveKind[] {PrimitiveKind.INT, PrimitiveKind.LONG}) {
            long[] edges = kind == PrimitiveKind.INT ? edgeInts : edgeLongs;
            for (int trial = 0; trial < 2000; trial++) {
                IntBounds a = randomBounds(rng, edges, kind);
                IntBounds b = randomBounds(rng, edges, kind);
                long av = sampleFrom(rng, a);
                long bv = sampleFrom(rng, b);

                // add
                IntBounds addB = IntBounds.add(a, b, kind);
                long addC = kind == PrimitiveKind.INT ? (long) ((int) av + (int) bv) : (av + bv);
                assertTrue(
                        addB.contains(addC),
                        "add unsound: " + a + " + " + b + " -> " + addB + " missed " + addC);

                // sub
                IntBounds subB = IntBounds.sub(a, b, kind);
                long subC = kind == PrimitiveKind.INT ? (long) ((int) av - (int) bv) : (av - bv);
                assertTrue(
                        subB.contains(subC),
                        "sub unsound: " + a + " - " + b + " -> " + subB + " missed " + subC);

                // negate
                IntBounds negB = IntBounds.negate(a, kind);
                long negC = kind == PrimitiveKind.INT ? (long) (-(int) av) : (-av);
                assertTrue(
                        negB.contains(negC),
                        "neg unsound: -" + a + " -> " + negB + " missed " + negC);

                // mul
                IntBounds mulB = IntBounds.mul(a, b, kind);
                int intMulC = (int) av * (int) bv;
                long mulC = kind == PrimitiveKind.INT ? intMulC : (av * bv);
                assertTrue(
                        mulB.contains(mulC),
                        "mul unsound: " + a + " * " + b + " -> " + mulB + " missed " + mulC);

                // mulCannotOverflow soundness
                if (IntBounds.mulCannotOverflow(a, b, kind)) {
                    java.math.BigInteger exact =
                            java.math.BigInteger.valueOf(av)
                                    .multiply(java.math.BigInteger.valueOf(bv));
                    assertEquals(
                            java.math.BigInteger.valueOf(mulC),
                            exact,
                            "mulCannotOverflow lied on "
                                    + a
                                    + " * "
                                    + b
                                    + " at ("
                                    + av
                                    + ","
                                    + bv
                                    + ")");
                }

                // floorDiv & floorMod when bv != 0
                if (bv != 0L) {
                    IntBounds divB = IntBounds.floorDiv(a, b, kind);
                    long divC =
                            kind == PrimitiveKind.INT
                                    ? (long) Math.floorDiv((int) av, (int) bv)
                                    : Math.floorDiv(av, bv);
                    assertNotNull(divB, "floorDiv null when bv != 0: " + a + " // " + b);
                    assertTrue(
                            divB.contains(divC),
                            "floorDiv unsound: "
                                    + a
                                    + " // "
                                    + b
                                    + " -> "
                                    + divB
                                    + " missed "
                                    + divC);

                    IntBounds modB = IntBounds.floorMod(a, b, kind);
                    long modC =
                            kind == PrimitiveKind.INT
                                    ? (long) Math.floorMod((int) av, (int) bv)
                                    : Math.floorMod(av, bv);
                    assertNotNull(modB, "floorMod null when bv != 0: " + a + " mod " + b);
                    assertTrue(
                            modB.contains(modC),
                            "floorMod unsound: "
                                    + a
                                    + " mod "
                                    + b
                                    + " -> "
                                    + modB
                                    + " missed "
                                    + modC);
                }

                // evalCmp & refineLeft
                for (CmpOp op : CmpOp.values()) {
                    boolean concrete = evalConcreteCmp(op, av, bv);
                    Boolean abs = IntBounds.evalCmp(op, a, b);
                    if (abs != null) {
                        assertEquals(
                                concrete,
                                abs.booleanValue(),
                                "evalCmp unsound: " + a + " " + op + " " + b);
                    }
                    IntBounds ref = IntBounds.refineLeft(op, a, b, concrete, kind);
                    assertNotNull(ref, "refineLeft null for true witness");
                    assertTrue(
                            ref.contains(av),
                            "refineLeft unsound: " + op + " " + concrete + " on " + a + "," + b);
                }

                // abs soundness
                IntBounds absB = IntBounds.abs(a, kind);
                long absC = kind == PrimitiveKind.INT ? (long) Math.abs((int) av) : Math.abs(av);
                assertNotNull(absB);
                assertTrue(absB.contains(absC), "abs unsound : " + a + " -> " + absB);

                // widen soundness: a ⊆ widen(a, b) and b ⊆ widen(a, b)
                IntBounds wB = IntBounds.widen(a, b, kind);
                assertNotNull(wB);
                assertTrue(a.isSubsetOf(wB), "widen lost prev : " + a + " ∇ " + b + " -> " + wB);
                assertTrue(b.isSubsetOf(wB), "widen lost next : " + a + " ∇ " + b + " -> " + wB);

                // convert soundness across narrow kinds
                for (PrimitiveKind to :
                        new PrimitiveKind[] {
                            PrimitiveKind.BYTE,
                            PrimitiveKind.SHORT,
                            PrimitiveKind.CHAR,
                            PrimitiveKind.INT
                        }) {
                    IntBounds convB = IntBounds.convert(a, kind, to);
                    assertNotNull(convB);
                    long convC = IntBounds.wrap(av, to);
                    assertTrue(
                            convB.contains(convC),
                            "convert unsound : " + a + " to " + to + " -> " + convB);
                }

                // excludingRange soundness
                long exLo = Math.min(bv, av);
                long exHi = Math.max(bv, av);
                if (exLo < exHi) {
                    IntBounds exB = a.excludingRange(exLo + 1L, exHi);
                    if (av <= exLo) {
                        assertNotNull(exB);
                        assertTrue(exB.contains(av), "excludingRange dropped " + av);
                    }
                }
            }
        }
    }

    private static IntBounds randomBounds(java.util.Random rng, long[] edges, PrimitiveKind kind) {
        int mode = rng.nextInt(3);
        if (mode == 0) {
            // Discrete set of 1..6 values
            int n = 1 + rng.nextInt(6);
            long[] vals = new long[n];
            for (int i = 0; i < n; i++) {
                vals[i] =
                        rng.nextBoolean() ? edges[rng.nextInt(edges.length)] : randomVal(rng, kind);
            }
            return ofValues(vals);
        }
        if (mode == 1) {
            // Union of 2..4 intervals
            int k = 2 + rng.nextInt(3);
            long[] pairs = new long[k * 2];
            for (int i = 0; i < k; i++) {
                long lo =
                        rng.nextBoolean() ? edges[rng.nextInt(edges.length)] : randomVal(rng, kind);
                long hi =
                        rng.nextBoolean() ? edges[rng.nextInt(edges.length)] : randomVal(rng, kind);
                if (lo > hi) {
                    long t = lo;
                    lo = hi;
                    hi = t;
                }
                pairs[i * 2] = lo;
                pairs[i * 2 + 1] = hi;
            }
            IntBounds b = ofIntervals(pairs);
            return b != null ? b : IntBounds.exact(0L);
        }
        long lo = rng.nextBoolean() ? edges[rng.nextInt(edges.length)] : randomVal(rng, kind);
        long hi = rng.nextBoolean() ? edges[rng.nextInt(edges.length)] : randomVal(rng, kind);
        if (lo > hi) {
            long t = lo;
            lo = hi;
            hi = t;
        }
        int holeCount = rng.nextInt(5);
        long[] holes = new long[holeCount];
        for (int i = 0; i < holeCount; i++) {
            holes[i] = rng.nextInt(3) == 0 ? 0L : edges[rng.nextInt(edges.length)];
        }
        IntBounds b = IntBounds.of(lo, hi, holes);
        return b != null ? b : IntBounds.exact(lo);
    }

    private static long randomVal(java.util.Random rng, PrimitiveKind kind) {
        return kind == PrimitiveKind.INT ? (long) rng.nextInt() : rng.nextLong();
    }

    private static long sampleFrom(java.util.Random rng, IntBounds b) {
        int idx = rng.nextInt(b.intervalCount());
        long lo = b.intervalMin(idx);
        long hi = b.intervalMax(idx);
        if (lo == hi || rng.nextInt(4) == 0) return lo;
        if (rng.nextInt(4) == 0) return hi;
        long span = hi - lo;
        if (span > 0L) {
            return lo + Long.remainderUnsigned(rng.nextLong(), span + 1L);
        }
        return lo;
    }

    @Test
    public void crossModuleInferredReturnBoundsAndWasmBce() throws Exception {
        String libSrc =
                "export def clampPos = fn (x: int): int -> (\n"
                        + "    if x < 1 then (return 1)\n"
                        + "    if x > 100 then (return 100)\n"
                        + "    x\n"
                        + ")\n";
        String mainSrc =
                "def lib = import(\"lib.ba\")\n"
                        + "export def useLib = fn (n: int, x: int): int -> (\n"
                        + "    def d = lib.clampPos(x)\n"
                        + "    if d <= 0 then (return -999)\n"
                        + "    var s = 0\n"
                        + "    for i in 0..<n do (\n"
                        + "        s += i // d\n"
                        + "    )\n"
                        + "    s\n"
                        + ")\n";
        BabbleScriptEngine engine =
                (BabbleScriptEngine) new BabbleScriptEngineFactory().getScriptEngine();
        engine.put("babble.mode", "compile");
        engine.put("babble.opt", 2);
        MapModuleSource src = new MapModuleSource().put("lib.ba", libSrc).put("main.ba", mainSrc);
        List<BabbleScriptEngine.HirProgramModule> mods =
                engine.compileProgramToHir(src, "main.ba", CompilationTarget.WASM_JS);
        BabbleScriptEngine.HirProgramModule mainMod =
                mods.stream()
                        .filter(m -> m.id().displayName().endsWith("main.ba"))
                        .findFirst()
                        .orElseThrow();
        String hir = HirCanonicalPrinter.print(mainMod.hir(), new IrTarget.Fn("useLib"));
        assertFalse(
                hir.contains("-999"),
                "Expected dead d <= 0 branch to be pruned via cross-module return bounds:\n" + hir);

        List<WasmProgramLinker.ModuleInput> inputs =
                mods.stream()
                        .map(m ->
                                new WasmProgramLinker.ModuleInput(
                                        m.id().key(),
                                        m.id().displayName(),
                                        m.hir(),
                                        m.staticImportKeys()))
                        .toList();
        WasmCompiler.CompileResult wasmRes =
                WasmCompiler.compile(
                        inputs,
                        new WasmCompiler.Options(
                                CompilationTarget.WASM_JS, true, true, false, false),
                        "bounds_xmod.wasm");
        assertTrue(wasmRes.ok(), "Expected Wasm 3.0 compilation to succeed");
        String useLibWat =
                WatPrinter.asDumpable(wasmRes.module()).printCanonical(new IrTarget.Fn("useLib"));
        assertTrue(
                useLibWat.contains("i32.div_u"),
                "Expected inline i32.div_u from cross-module positive divisor:\n" + useLibWat);
        assertFalse(
                useLibWat.contains("$floor_div_i"),
                "Should not call $floor_div_i when dividend >= 0 and divisor >= 1:\n" + useLibWat);
    }

    @Test
    public void bitwiseTransferFunctionsAreSound() {
        // Soundness across signed/unsigned/zero/constant intervals for both INT and LONG.
        IntBounds[] intSamples = {
            IntBounds.exact(0L),
            IntBounds.exact(1L),
            IntBounds.exact(-1L),
            IntBounds.exact(Integer.MIN_VALUE),
            IntBounds.exact(Integer.MAX_VALUE),
            IntBounds.of(0, 7),
            IntBounds.of(3, 15),
            IntBounds.of(-8, -1),
            IntBounds.of(-5, 5),
            IntBounds.of(0, 255),
            IntBounds.of(Integer.MIN_VALUE, -1),
            IntBounds.of(0, Integer.MAX_VALUE),
            IntBounds.INT_FULL
        };
        for (IntBounds a : intSamples) {
            IntBounds notA = IntBounds.bitNot(a, PrimitiveKind.INT);
            for (long x : sampleValues(a, PrimitiveKind.INT)) {
                assertTrue(notA.contains(~((int) x)), "bitNot int failed for " + x + " in " + a);
            }
            for (IntBounds b : intSamples) {
                IntBounds andB = IntBounds.bitAnd(a, b, PrimitiveKind.INT);
                IntBounds orB = IntBounds.bitOr(a, b, PrimitiveKind.INT);
                IntBounds xorB = IntBounds.bitXor(a, b, PrimitiveKind.INT);
                IntBounds shlB = IntBounds.shl(a, b, PrimitiveKind.INT);
                IntBounds shrB = IntBounds.shr(a, b, PrimitiveKind.INT);
                IntBounds ushrB = IntBounds.ushr(a, b, PrimitiveKind.INT);
                for (long x : sampleValues(a, PrimitiveKind.INT)) {
                    int xi = (int) x;
                    for (long y : sampleValues(b, PrimitiveKind.INT)) {
                        int yi = (int) y;
                        assertTrue(andB.contains(xi & yi), "bitAnd int failed: " + xi + " & " + yi);
                        assertTrue(orB.contains(xi | yi), "bitOr int failed: " + xi + " | " + yi);
                        assertTrue(xorB.contains(xi ^ yi), "bitXor int failed: " + xi + " ^ " + yi);
                        assertTrue(shlB.contains(xi << yi), "shl int failed: " + xi + " << " + yi);
                        assertTrue(shrB.contains(xi >> yi), "shr int failed: " + xi + " >> " + yi);
                        assertTrue(
                                ushrB.contains(xi >>> yi), "ushr int failed: " + xi + " >>> " + yi);
                    }
                }
            }
        }
        IntBounds[] longSamples = {
            IntBounds.exact(0L),
            IntBounds.exact(1L),
            IntBounds.exact(-1L),
            IntBounds.exact(Long.MIN_VALUE),
            IntBounds.exact(Long.MAX_VALUE),
            IntBounds.of(0L, 15L),
            IntBounds.of(-4L, 4L),
            IntBounds.of(0L, 63L),
            IntBounds.of(Long.MIN_VALUE, -1L),
            IntBounds.of(0L, Long.MAX_VALUE),
            IntBounds.LONG_FULL
        };
        for (IntBounds a : longSamples) {
            IntBounds notA = IntBounds.bitNot(a, PrimitiveKind.LONG);
            for (long x : sampleValues(a, PrimitiveKind.LONG)) {
                assertTrue(notA.contains(~x), "bitNot long failed for " + x + " in " + a);
            }
            for (IntBounds b : longSamples) {
                IntBounds andB = IntBounds.bitAnd(a, b, PrimitiveKind.LONG);
                IntBounds orB = IntBounds.bitOr(a, b, PrimitiveKind.LONG);
                IntBounds xorB = IntBounds.bitXor(a, b, PrimitiveKind.LONG);
                IntBounds shlB = IntBounds.shl(a, b, PrimitiveKind.LONG);
                IntBounds shrB = IntBounds.shr(a, b, PrimitiveKind.LONG);
                IntBounds ushrB = IntBounds.ushr(a, b, PrimitiveKind.LONG);
                for (long x : sampleValues(a, PrimitiveKind.LONG)) {
                    for (long y : sampleValues(b, PrimitiveKind.LONG)) {
                        assertTrue(andB.contains(x & y), "bitAnd long failed: " + x + " & " + y);
                        assertTrue(orB.contains(x | y), "bitOr long failed: " + x + " | " + y);
                        assertTrue(xorB.contains(x ^ y), "bitXor long failed: " + x + " ^ " + y);
                        assertTrue(shlB.contains(x << y), "shl long failed: " + x + " << " + y);
                        assertTrue(shrB.contains(x >> y), "shr long failed: " + x + " >> " + y);
                        assertTrue(ushrB.contains(x >>> y), "ushr long failed: " + x + " >>> " + y);
                    }
                }
            }
        }
        // Precision checks: non-negative masking, unsigned shift of negative, constant folding.
        assertEquals(
                IntBounds.of(0, 255),
                IntBounds.bitAnd(IntBounds.INT_FULL, IntBounds.exact(255), PrimitiveKind.INT));
        assertEquals(
                IntBounds.of(0, Integer.MAX_VALUE),
                IntBounds.ushr(IntBounds.INT_FULL, IntBounds.exact(1), PrimitiveKind.INT));
        assertEquals(
                IntBounds.exact(~42), IntBounds.bitNot(IntBounds.exact(42), PrimitiveKind.INT));
        assertEquals(
                IntBounds.of(-10, -2), IntBounds.bitNot(IntBounds.of(1, 9), PrimitiveKind.INT));
    }

    private static long[] sampleValues(IntBounds b, PrimitiveKind kind) {
        long min = b.min();
        long max = b.max();
        long mid = min + ((max - min) >>> 1);
        long[] candidates = {min, max, mid, 0L, 1L, -1L, 31L, 32L, 63L, 64L};
        long[] out = new long[candidates.length];
        int n = 0;
        for (long v : candidates) {
            if (b.contains(v)) {
                out[n++] = kind == PrimitiveKind.INT ? (int) v : v;
            }
        }
        return java.util.Arrays.copyOf(out, n);
    }

    private static IntBounds ofValues(long... values) {
        IntBounds acc = null;
        for (long v : values) {
            acc = IntBounds.join(acc, IntBounds.exact(v));
        }
        return acc;
    }

    private static IntBounds ofIntervals(long... pairs) {
        IntBounds acc = null;
        for (int i = 0; i < pairs.length; i += 2) {
            acc = IntBounds.join(acc, IntBounds.of(pairs[i], pairs[i + 1]));
        }
        return acc;
    }

    private static boolean evalConcreteCmp(CmpOp op, long a, long b) {
        return switch (op) {
            case LT -> a < b;
            case LTE -> a <= b;
            case EQ -> a == b;
            case NEQ -> a != b;
            case GTE -> a >= b;
            case GT -> a > b;
        };
    }
}
