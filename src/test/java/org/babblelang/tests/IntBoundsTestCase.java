package org.babblelang.tests;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.babblelang.analysis.AxiomDumper;
import org.babblelang.analysis.BuiltinAxioms;
import org.babblelang.analysis.CompilationTarget;
import org.babblelang.analysis.IntBounds;
import org.babblelang.analysis.IntBounds.CmpOp;
import org.babblelang.analysis.PrimitiveKind;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.MapModuleSource;
import org.babblelang.ir.IrTarget;
import org.babblelang.ir.hir.HirCanonicalPrinter;
import org.babblelang.wasm.WasmCompiler;
import org.babblelang.wasm.WasmProgramLinker;
import org.babblelang.wasm.WatPrinter;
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

        // [0, 10] \ {0} -> [1, 10] with 0 holes
        IntBounds b1 = IntBounds.of(0, 10, 0L);
        assertNotNull(b1);
        assertEquals(1L, b1.min());
        assertEquals(10L, b1.max());
        assertEquals(0, b1.holeCount());
        assertTrue(b1.isPositive());
        assertTrue(b1.isNonZero());

        // [0, 2] \ {0, 2} -> exact 1
        IntBounds b2 = IntBounds.of(0, 2, 0L, 2L);
        assertNotNull(b2);
        assertTrue(b2.isConstant());
        assertEquals(1L, b2.min());
        assertEquals(0, b2.holeCount());

        // Excluding out-of-range holes is a no-op; excluding all values yields null.
        IntBounds b3 = IntBounds.of(1, 3, -5L, 10L, 2L);
        assertNotNull(b3);
        assertEquals(1, b3.holeCount());
        assertEquals(2L, b3.holeAt(0));
        assertNull(b3.excluding(1L).excluding(3L));
    }

    @Test
    public void holeCapPrioritizesZeroThenSmallestAbs() {
        long[] many = {-20, -10, -5, -2, -1, 0, 1, 2, 3, 4, 5, 10, 20};
        IntBounds b = IntBounds.of(-100, 100, many);
        assertNotNull(b);
        assertEquals(IntBounds.MAX_HOLES, b.holeCount());
        assertTrue(b.isNonZero(), "0L must always be retained when capping holes");
        assertFalse(b.contains(0L));
        // Every remaining concrete value in [-100, 100] outside `many` must still be contained!
        for (long v = -100; v <= 100; v++) {
            boolean excluded = false;
            for (long h : many) {
                if (h == v) excluded = true;
            }
            if (!excluded) {
                assertTrue(b.contains(v), "Soundness violation: dropped valid value " + v);
            }
        }
    }

    // ---------------------------------------------------------------- bijective hole shifting

    @Test
    public void bijectiveHoleShiftingAcrossWraparound() {
        // Canonical BIP047 motivating case: if (x == 1) ... else (100 // (x - 1))
        IntBounds x = IntBounds.INT_FULL.excluding(1L);
        assertNotNull(x);
        assertEquals(1, x.holeCount());
        assertEquals(1L, x.holeAt(0));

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
        // def sign = if flag then (-1) else (1) -> [-1, 1] \ {0} (nonZero!)
        IntBounds sign = IntBounds.join(IntBounds.exact(-1L), IntBounds.exact(1L));
        assertNotNull(sign);
        assertEquals(-1L, sign.min());
        assertEquals(1L, sign.max());
        assertTrue(sign.isNonZero());
        assertEquals(1, sign.holeCount());
        assertEquals(0L, sign.holeAt(0));

        // Gap of 4 (<= MAX_JOIN_GAP): [0, 0] U [5, 5] -> [0, 5] \ {1, 2, 3, 4}
        IntBounds gap4 = IntBounds.join(IntBounds.exact(0L), IntBounds.exact(5L));
        assertNotNull(gap4);
        assertEquals(4, gap4.holeCount());
        assertFalse(gap4.contains(2L));

        // Gap of 5 (> MAX_JOIN_GAP): [0, 0] U [6, 6] -> [0, 6] with 0 holes
        IntBounds gap5 = IntBounds.join(IntBounds.exact(0L), IntBounds.exact(6L));
        assertNotNull(gap5);
        assertEquals(0, gap5.holeCount());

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
                        assertTrue(
                                mul.contains((long) (ai * bi)),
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
                org.babblelang.runtime.IntRange.class.getMethod("step");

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

        // AxiomDumper emits canonical `nonneg` and `positive` keywords.
        String strDump = AxiomDumper.dumpClass(String.class, BuiltinAxioms.standard());
        assertTrue(
                strDump.contains("def length: fn nothrow foldable nonneg (): int"),
                "Expected nonneg on String.length :\n" + strDump);
        String rangeDump =
                AxiomDumper.dumpClass(
                        org.babblelang.runtime.IntRange.class, BuiltinAxioms.standard());
        assertTrue(
                rangeDump.contains("def step: fn nothrow positive (): int"),
                "Expected positive on IntRange.step :\n" + rangeDump);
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
                        "add unsound : " + a + " + " + b + " -> " + addB + " missed " + addC);

                // sub
                IntBounds subB = IntBounds.sub(a, b, kind);
                long subC = kind == PrimitiveKind.INT ? (long) ((int) av - (int) bv) : (av - bv);
                assertTrue(
                        subB.contains(subC),
                        "sub unsound : " + a + " - " + b + " -> " + subB + " missed " + subC);

                // negate
                IntBounds negB = IntBounds.negate(a, kind);
                long negC = kind == PrimitiveKind.INT ? (long) (-(int) av) : (-av);
                assertTrue(
                        negB.contains(negC),
                        "neg unsound : -" + a + " -> " + negB + " missed " + negC);

                // mul
                IntBounds mulB = IntBounds.mul(a, b, kind);
                long mulC = kind == PrimitiveKind.INT ? (long) ((int) av * (int) bv) : (av * bv);
                assertTrue(
                        mulB.contains(mulC),
                        "mul unsound : " + a + " * " + b + " -> " + mulB + " missed " + mulC);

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
                    assertNotNull(divB, "floorDiv null when bv != 0 : " + a + " // " + b);
                    assertTrue(
                            divB.contains(divC),
                            "floorDiv unsound : "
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
                    assertNotNull(modB, "floorMod null when bv != 0 : " + a + " mod " + b);
                    assertTrue(
                            modB.contains(modC),
                            "floorMod unsound : "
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
                                "evalCmp unsound : " + a + " " + op + " " + b);
                    }
                    IntBounds ref = IntBounds.refineLeft(op, a, b, concrete, kind);
                    assertNotNull(ref, "refineLeft null for true witness");
                    assertTrue(
                            ref.contains(av),
                            "refineLeft unsound : " + op + " " + concrete + " on " + a + "," + b);
                }
            }
        }
    }

    private static IntBounds randomBounds(java.util.Random rng, long[] edges, PrimitiveKind kind) {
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
        if (rng.nextInt(4) == 0) return b.min();
        if (rng.nextInt(4) == 0) return b.max();
        for (int i = 0; i < 16; i++) {
            long span = b.max() - b.min();
            long cand =
                    span > 0L
                            ? b.min() + Long.remainderUnsigned(rng.nextLong(), span + 1L)
                            : b.min();
            if (b.contains(cand)) {
                return cand;
            }
        }
        return b.min();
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
                        + "    for i in 0..<n then (\n"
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
                "Expected dead d <= 0 branch to be pruned via cross-module return bounds :\n"
                        + hir);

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
                "Expected inline i32.div_u from cross-module positive divisor :\n" + useLibWat);
        assertFalse(
                useLibWat.contains("$floor_div_i"),
                "Should not call $floor_div_i when dividend >= 0 and divisor >= 1 :\n" + useLibWat);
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
