package org.babblelang.analysis.model;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.babblelang.analysis.model.IntBounds.CmpOp;
import org.junit.jupiter.api.Test;

/**
 * Soundness property-bridge tests directly exercising {@link IntBounds} and {@link
 * IntBoundsArithmetic} across all discrete widths ({@code byte}, {@code short}, {@code char},
 * {@code int}, {@code long}), multi-interval shapes, overflow boundaries, modular bijections,
 * discrete ranges, bitwise/shift ops, and branch refinements ({@code BIP046-P2}, {@code BIP047},
 * {@code BIP064-I2}).
 */
public class IntBoundsSoundnessPropertyTestCase {

    private static final PrimitiveKind[] DISCRETE_KINDS = {
        PrimitiveKind.BYTE,
        PrimitiveKind.SHORT,
        PrimitiveKind.CHAR,
        PrimitiveKind.INT,
        PrimitiveKind.LONG
    };

    private static List<IntBounds> fixturesFor(PrimitiveKind kind) {
        long min = IntBounds.minValue(kind);
        long max = IntBounds.maxValue(kind);
        List<IntBounds> list = new ArrayList<>();
        list.add(IntBounds.full(kind));
        list.add(IntBounds.exact(min));
        list.add(IntBounds.exact(max));
        list.add(IntBounds.exact(0L));
        if (min < 0L) {
            list.add(IntBounds.exact(-1L));
            list.add(IntBounds.exact(-2L));
            list.add(IntBounds.exact(min + 1L));
            list.add(IntBounds.of(min, -1L));
            list.add(IntBounds.of(min, 0L));
            list.add(IntBounds.of(min, max, 0L));
            list.add(IntBounds.of(-10L, 10L, -3L, 0L, 7L));
            list.add(IntBounds.of(min, -1L, min + 1L));
        }
        list.add(IntBounds.exact(1L));
        list.add(IntBounds.exact(2L));
        list.add(IntBounds.exact(max - 1L));
        list.add(IntBounds.of(0L, 1L));
        list.add(IntBounds.of(0L, max));
        list.add(IntBounds.of(1L, max));
        list.add(IntBounds.of(1L, 15L, 4L, 9L, 12L));
        // 4-interval shape (also yields > 16 pairs for 8 x 8 pairwise multiplication).
        long[] four = {min, min + 1L, 1L, 3L, 7L, 11L, max - 2L, max};
        IntBounds b4 = IntBounds.fromUnsortedPairs(four, 4);
        if (b4 != null) {
            list.add(b4);
        }
        // High-interval shape (>= 6 disjoint intervals so 6 * 6 > MAX_PAIRWISE_PRODUCTS).
        long[] six = new long[12];
        for (int i = 0; i < 6; i++) {
            long v = Math.min(max, Math.max(min, min + i * 3L));
            six[i * 2] = v;
            six[i * 2 + 1] = v;
        }
        IntBounds b6 = IntBounds.fromUnsortedPairs(six, 6);
        if (b6 != null) {
            list.add(b6);
        }
        return list;
    }

    private static long[] sampleValues(IntBounds b, PrimitiveKind kind, int maxPerInterval) {
        if (b == null) {
            return new long[0];
        }
        if (kind == PrimitiveKind.BYTE && b.max() - b.min() <= 255L) {
            List<Long> all = new ArrayList<>();
            for (long v = b.min(); v <= b.max(); v++) {
                if (b.contains(v)) {
                    all.add(v);
                }
            }
            return all.stream().mapToLong(Long::longValue).toArray();
        }
        List<Long> pts = new ArrayList<>();
        long kMin = IntBounds.minValue(kind);
        long kMax = IntBounds.maxValue(kind);
        long[] globals = {
            kMin, kMin + 1L, kMin + 2L, -7L, -2L, -1L, 0L, 1L, 2L, 3L, 7L, kMax - 1L, kMax
        };
        for (long g : globals) {
            if (b.contains(g)) {
                pts.add(g);
            }
        }
        int k = b.intervalCount();
        for (int i = 0; i < k && pts.size() < maxPerInterval * k; i++) {
            long lo = b.intervalMin(i);
            long hi = b.intervalMax(i);
            pts.add(lo);
            pts.add(hi);
            if (lo < hi) {
                pts.add(lo + 1L);
                pts.add(hi - 1L);
                long mid = lo + ((hi - lo) >>> 1);
                pts.add(mid);
            }
        }
        return pts.stream().distinct().mapToLong(Long::longValue).toArray();
    }

    @Test
    void testLatticeOperationsSoundAndExactAcrossMultiIntervals() {
        for (PrimitiveKind kind : DISCRETE_KINDS) {
            List<IntBounds> fixtures = fixturesFor(kind);
            long kMin = IntBounds.minValue(kind);
            long kMax = IntBounds.maxValue(kind);
            for (int ia = 0; ia < fixtures.size(); ia++) {
                IntBounds a = fixtures.get(ia);
                long[] sa = sampleValues(a, kind, 4);
                for (long x : sa) {
                    assertTrue(a.contains(x), "sample must be in a");
                    IntBounds ex = a.excluding(x);
                    assertFalse(ex != null && ex.contains(x), "excluding must remove x");
                    for (long y : sa) {
                        if (y != x) {
                            assertTrue(ex != null && ex.contains(y), "excluding must retain y!=x");
                        }
                    }
                    assertTrue(
                            a.intersectsRange(x, x), "intersectsRange must report present point");
                }
                for (int ib = 0; ib < fixtures.size(); ib++) {
                    IntBounds b = fixtures.get(ib);
                    IntBounds j = IntBounds.join(a, b);
                    IntBounds m = IntBounds.meet(a, b);
                    IntBounds w = IntBounds.widen(a, b, kind);
                    assertTrue(a.isSubsetOf(j) && b.isSubsetOf(j), "join must contain both");
                    assertTrue(a.isSubsetOf(w) && b.isSubsetOf(w), "widen must contain both");
                    for (long v : sa) {
                        assertEquals(a.contains(v) && b.contains(v), m != null && m.contains(v));
                    }
                    long rLo = Math.max(kMin, Math.min(a.min(), b.min()));
                    long rHi = Math.min(kMax, Math.max(a.min(), b.max()));
                    if (rLo <= rHi) {
                        IntBounds er = a.excludingRange(rLo, rHi);
                        for (long v : sa) {
                            if (v < rLo || v > rHi) {
                                assertTrue(er != null && er.contains(v));
                            } else {
                                assertFalse(er != null && er.contains(v));
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    void testArithmeticWraparoundDivModAndConvertSoundness() {
        for (PrimitiveKind kind : DISCRETE_KINDS) {
            List<IntBounds> fixtures = fixturesFor(kind);
            for (IntBounds a : fixtures) {
                long[] sa = sampleValues(a, kind, 3);
                IntBounds neg = IntBoundsArithmetic.negate(a, kind);
                IntBounds abs = IntBoundsArithmetic.abs(a, kind);
                for (long x : sa) {
                    long wxNeg = IntBoundsArithmetic.wrap(-x, kind);
                    assertTrue(neg != null && neg.contains(wxNeg), () -> "neg failed " + a);
                    if (kind == PrimitiveKind.INT || kind == PrimitiveKind.LONG) {
                        long rawAbs =
                                kind == PrimitiveKind.INT
                                        ? (long) (int) Math.abs((int) x)
                                        : Math.abs(x);
                        assertTrue(abs != null && abs.contains(rawAbs), () -> "abs failed " + a);
                    }
                }
                for (PrimitiveKind to : DISCRETE_KINDS) {
                    IntBounds conv = IntBoundsArithmetic.convert(a, kind, to);
                    for (long x : sa) {
                        long wc = IntBoundsArithmetic.wrap(x, to);
                        assertTrue(conv != null && conv.contains(wc), () -> "convert failed");
                    }
                }
            }

            // Subset pairwise binary checks so runtime stays sub-second even on 64-bit grids.
            for (int i = 0; i < fixtures.size(); i++) {
                IntBounds a = fixtures.get(i);
                long[] sa = sampleValues(a, kind, 2);
                for (int j = 0; j < fixtures.size(); j++) {
                    IntBounds b = fixtures.get(j);
                    if (i % 2 != 0
                            && j % 2 != 0
                            && a.intervalCount() <= 2
                            && b.intervalCount() <= 2) {
                        continue;
                    }
                    long[] sb = sampleValues(b, kind, 2);
                    IntBounds sum = IntBoundsArithmetic.add(a, b, kind);
                    IntBounds diff = IntBoundsArithmetic.sub(a, b, kind);
                    IntBounds prod = IntBoundsArithmetic.mul(a, b, kind);
                    boolean noOvf = IntBoundsArithmetic.mulCannotOverflow(a, b, kind);
                    IntBounds q =
                            (kind == PrimitiveKind.INT || kind == PrimitiveKind.LONG)
                                    ? IntBoundsArithmetic.floorDiv(a, b, kind)
                                    : null;
                    IntBounds rem =
                            (kind == PrimitiveKind.INT || kind == PrimitiveKind.LONG)
                                    ? IntBoundsArithmetic.floorMod(a, b, kind)
                                    : null;
                    for (long x : sa) {
                        for (long y : sb) {
                            assertTrue(
                                    sum != null
                                            && sum.contains(IntBoundsArithmetic.wrap(x + y, kind)));
                            assertTrue(
                                    diff != null
                                            && diff.contains(
                                                    IntBoundsArithmetic.wrap(x - y, kind)));
                            assertTrue(
                                    prod != null
                                            && prod.contains(
                                                    IntBoundsArithmetic.wrap(x * y, kind)));
                            if (noOvf) {
                                long pVal =
                                        kind == PrimitiveKind.INT
                                                ? Math.multiplyExact((int) x, (int) y)
                                                : Math.multiplyExact(x, y);
                                assertEquals(
                                        java.math.BigInteger.valueOf(x)
                                                .multiply(java.math.BigInteger.valueOf(y)),
                                        java.math.BigInteger.valueOf(pVal));
                            }
                            if ((kind == PrimitiveKind.INT || kind == PrimitiveKind.LONG)
                                    && y != 0L) {
                                long qVal =
                                        kind == PrimitiveKind.INT
                                                ? Math.floorDiv((int) x, (int) y)
                                                : Math.floorDiv(x, y);
                                long rVal =
                                        kind == PrimitiveKind.INT
                                                ? Math.floorMod((int) x, (int) y)
                                                : Math.floorMod(x, y);
                                assertTrue(
                                        q != null && q.contains(qVal), () -> "fdiv " + x + "/" + y);
                                assertTrue(
                                        rem != null && rem.contains(rVal),
                                        () -> "fmod " + x + "%" + y);
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    void testDiscreteRangesBitwiseShiftsAndComparisonsSoundness() {
        // 1. forDiscreteRange across INT & LONG edge cases (negative steps, zero-hole, MAX bounds)
        long[][] rangeCases = {
            {-5L, 7L, 3L},
            {-5L, 7L, 4L},
            {0L, 10L, 2L},
            {Long.MIN_VALUE, Long.MIN_VALUE + 10L, 3L},
            {Long.MAX_VALUE - 10L, Long.MAX_VALUE, 4L},
            {5L, 5L, 2L},
            {6L, 5L, 1L},
            {Integer.MIN_VALUE, Integer.MAX_VALUE, 1L << 29}
        };
        for (long[] rc : rangeCases) {
            long lo = rc[0];
            long hi = rc[1];
            long step = rc[2];
            for (boolean inclusive : new boolean[] {true, false}) {
                PrimitiveKind kind =
                        (lo >= Integer.MIN_VALUE && hi <= Integer.MAX_VALUE)
                                ? PrimitiveKind.INT
                                : PrimitiveKind.LONG;
                IntBounds res =
                        IntBoundsArithmetic.forDiscreteRange(
                                IntBounds.exact(lo),
                                IntBounds.exact(hi),
                                inclusive,
                                IntBounds.exact(step),
                                kind);
                if (!inclusive && hi == IntBounds.minValue(kind)) {
                    assertNull(res);
                    continue;
                }
                long effHi = inclusive ? hi : hi - 1L;
                if (lo > effHi) {
                    assertNull(res);
                    continue;
                }
                assertNotNull(res);
                assertTrue(res.contains(lo));
                long cur = lo;
                for (int steps = 0; steps < 64 && cur <= effHi; steps++) {
                    long elem = cur;
                    assertTrue(res.contains(elem), () -> "range missed " + elem);
                    if (effHi - cur < step) {
                        break;
                    }
                    cur += step;
                }
            }
        }

        // 2. Bitwise, shifts, evalCmp, and refineLeft across INT and LONG multi-interval shapes
        Random rng = new Random(0xB01D5L);
        for (PrimitiveKind kind : new PrimitiveKind[] {PrimitiveKind.INT, PrimitiveKind.LONG}) {
            List<IntBounds> fixtures = fixturesFor(kind);
            long mask = kind == PrimitiveKind.LONG ? 63L : 31L;
            for (int trial = 0; trial < 80; trial++) {
                IntBounds a = fixtures.get(rng.nextInt(fixtures.size()));
                IntBounds b = fixtures.get(rng.nextInt(fixtures.size()));
                long[] sa = sampleValues(a, kind, 3);
                long[] sb = sampleValues(b, kind, 3);

                IntBounds bNot = IntBoundsArithmetic.bitNot(a, kind);
                IntBounds bAnd = IntBoundsArithmetic.bitAnd(a, b, kind);
                IntBounds bOr = IntBoundsArithmetic.bitOr(a, b, kind);
                IntBounds bXor = IntBoundsArithmetic.bitXor(a, b, kind);
                IntBounds bShl = IntBoundsArithmetic.shl(a, b, kind);
                IntBounds bShr = IntBoundsArithmetic.shr(a, b, kind);
                IntBounds bUshr = IntBoundsArithmetic.ushr(a, b, kind);

                for (long x : sa) {
                    assertTrue(bNot != null && bNot.contains(IntBoundsArithmetic.wrap(~x, kind)));
                    for (long y : sb) {
                        assertTrue(
                                bAnd != null
                                        && bAnd.contains(IntBoundsArithmetic.wrap(x & y, kind)));
                        assertTrue(
                                bOr != null && bOr.contains(IntBoundsArithmetic.wrap(x | y, kind)));
                        assertTrue(
                                bXor != null
                                        && bXor.contains(IntBoundsArithmetic.wrap(x ^ y, kind)));
                        int s = (int) (y & mask);
                        long shlV = kind == PrimitiveKind.LONG ? (x << s) : ((int) x << s);
                        long shrV = kind == PrimitiveKind.LONG ? (x >> s) : ((int) x >> s);
                        long ushrV = kind == PrimitiveKind.LONG ? (x >>> s) : ((int) x >>> s);
                        assertTrue(bShl != null && bShl.contains(shlV));
                        assertTrue(bShr != null && bShr.contains(shrV));
                        assertTrue(bUshr != null && bUshr.contains(ushrV));

                        for (CmpOp op : CmpOp.values()) {
                            boolean actual = evalCmpConcrete(op, x, y);
                            Boolean abst = IntBounds.evalCmp(op, a, b);
                            if (abst != null) {
                                assertEquals(actual, abst.booleanValue(), () -> op + " mismatch");
                            }
                            IntBounds refined = IntBounds.refineLeft(op, a, b, actual, kind);
                            assertTrue(
                                    refined != null && refined.contains(x),
                                    () -> "refineLeft dropped valid witness " + x);
                        }
                    }
                }
            }
        }
    }

    private static boolean evalCmpConcrete(CmpOp op, long x, long y) {
        return switch (op) {
            case LT -> x < y;
            case LTE -> x <= y;
            case EQ -> x == y;
            case NEQ -> x != y;
            case GTE -> x >= y;
            case GT -> x > y;
        };
    }
}
