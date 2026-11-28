package org.babblelang.analysis;

import java.math.BigInteger;
import java.util.Arrays;

/**
 * Sound, wraparound-aware abstract domain of discrete integral scalar bounds represented as a
 * closed 64-bit interval minus a small strictly sorted set of impossible interior values: {@code
 * [min, max] \ holes} ({@code BIP047-D2}, {@code BIP047-D3}, {@code BIP047-D12}).
 *
 * <p>Covers all five Babble discrete integral kinds ({@code byte}, {@code short}, {@code char},
 * {@code int}, {@code long}) with zero ANTLR or HIR dependency. An empty (unreachable) set is
 * represented by {@code null}.
 */
public final class IntBounds {
    public static final int MAX_HOLES = 8;
    public static final int MAX_JOIN_GAP = 4;

    private static final long[] NO_HOLES = new long[0];
    private static final long[] HOLE_ZERO = new long[] {0L};

    public static final IntBounds BYTE_FULL =
            new IntBounds(Byte.MIN_VALUE, Byte.MAX_VALUE, NO_HOLES);
    public static final IntBounds SHORT_FULL =
            new IntBounds(Short.MIN_VALUE, Short.MAX_VALUE, NO_HOLES);
    public static final IntBounds CHAR_FULL = new IntBounds(0L, 65535L, NO_HOLES);
    public static final IntBounds INT_FULL =
            new IntBounds(Integer.MIN_VALUE, Integer.MAX_VALUE, NO_HOLES);
    public static final IntBounds LONG_FULL =
            new IntBounds(Long.MIN_VALUE, Long.MAX_VALUE, NO_HOLES);

    public static final IntBounds NON_NEGATIVE_INT = new IntBounds(0L, Integer.MAX_VALUE, NO_HOLES);
    public static final IntBounds POSITIVE_INT = new IntBounds(1L, Integer.MAX_VALUE, NO_HOLES);
    public static final IntBounds NON_ZERO_INT =
            new IntBounds(Integer.MIN_VALUE, Integer.MAX_VALUE, HOLE_ZERO);

    public static final IntBounds NON_NEGATIVE_LONG = new IntBounds(0L, Long.MAX_VALUE, NO_HOLES);
    public static final IntBounds POSITIVE_LONG = new IntBounds(1L, Long.MAX_VALUE, NO_HOLES);
    public static final IntBounds NON_ZERO_LONG =
            new IntBounds(Long.MIN_VALUE, Long.MAX_VALUE, HOLE_ZERO);

    private static final long[] THRESHOLDS = {
        Long.MIN_VALUE, Integer.MIN_VALUE, -1L, 0L, 1L, Integer.MAX_VALUE, Long.MAX_VALUE
    };

    /**
     * Comparison operators decoupled from HIR so {@code analysis} and {@code opt} share one API.
     */
    public enum CmpOp {
        LT,
        LTE,
        EQ,
        NEQ,
        GTE,
        GT;

        public CmpOp negate() {
            return switch (this) {
                case LT -> GTE;
                case LTE -> GT;
                case EQ -> NEQ;
                case NEQ -> EQ;
                case GTE -> LT;
                case GT -> LTE;
            };
        }

        public CmpOp swap() {
            return switch (this) {
                case LT -> GT;
                case LTE -> GTE;
                case EQ -> EQ;
                case NEQ -> NEQ;
                case GTE -> LTE;
                case GT -> LT;
            };
        }
    }

    private final long min;
    private final long max;
    private final long[] holes;

    private IntBounds(long min, long max, long[] holes) {
        this.min = min;
        this.max = max;
        this.holes = holes;
    }

    // ---------------------------------------------------------------- factories & domain helpers

    public static boolean isDiscreteIntegral(PrimitiveKind kind) {
        if (kind == null) {
            return false;
        }
        return switch (kind) {
            case BYTE, SHORT, CHAR, INT, LONG -> true;
            default -> false;
        };
    }

    public static long minValue(PrimitiveKind kind) {
        return switch (kind) {
            case BYTE -> Byte.MIN_VALUE;
            case SHORT -> Short.MIN_VALUE;
            case CHAR -> 0L;
            case INT -> Integer.MIN_VALUE;
            case LONG -> Long.MIN_VALUE;
            default -> throw new IllegalArgumentException("Not a discrete integral kind : " + kind);
        };
    }

    public static long maxValue(PrimitiveKind kind) {
        return switch (kind) {
            case BYTE -> Byte.MAX_VALUE;
            case SHORT -> Short.MAX_VALUE;
            case CHAR -> 65535L;
            case INT -> Integer.MAX_VALUE;
            case LONG -> Long.MAX_VALUE;
            default -> throw new IllegalArgumentException("Not a discrete integral kind : " + kind);
        };
    }

    public static IntBounds full(PrimitiveKind kind) {
        if (kind == null) {
            return null;
        }
        return switch (kind) {
            case BYTE -> BYTE_FULL;
            case SHORT -> SHORT_FULL;
            case CHAR -> CHAR_FULL;
            case INT -> INT_FULL;
            case LONG -> LONG_FULL;
            default -> null;
        };
    }

    public static IntBounds nonNegative(PrimitiveKind kind) {
        return switch (kind) {
            case BYTE -> new IntBounds(0L, Byte.MAX_VALUE, NO_HOLES);
            case SHORT -> new IntBounds(0L, Short.MAX_VALUE, NO_HOLES);
            case CHAR -> CHAR_FULL;
            case INT -> NON_NEGATIVE_INT;
            case LONG -> NON_NEGATIVE_LONG;
            default -> null;
        };
    }

    public static IntBounds positive(PrimitiveKind kind) {
        return switch (kind) {
            case BYTE -> new IntBounds(1L, Byte.MAX_VALUE, NO_HOLES);
            case SHORT -> new IntBounds(1L, Short.MAX_VALUE, NO_HOLES);
            case CHAR -> new IntBounds(1L, 65535L, NO_HOLES);
            case INT -> POSITIVE_INT;
            case LONG -> POSITIVE_LONG;
            default -> null;
        };
    }

    public static IntBounds nonZero(PrimitiveKind kind) {
        return switch (kind) {
            case BYTE -> of(Byte.MIN_VALUE, Byte.MAX_VALUE, 0L);
            case SHORT -> of(Short.MIN_VALUE, Short.MAX_VALUE, 0L);
            case CHAR -> new IntBounds(1L, 65535L, NO_HOLES);
            case INT -> NON_ZERO_INT;
            case LONG -> NON_ZERO_LONG;
            default -> null;
        };
    }

    public static IntBounds exact(long value) {
        return new IntBounds(value, value, NO_HOLES);
    }

    public static IntBounds of(long min, long max) {
        if (min > max) {
            return null;
        }
        return canonicalNoHoles(min, max);
    }

    /**
     * Constructs a normalized {@link IntBounds} representing {@code [min, max] \ rawHoles},
     * tightening endpoints past excluded boundary values and capping interior holes at {@value
     * #MAX_HOLES}. Returns {@code null} when the resulting set is empty.
     */
    public static IntBounds of(long min, long max, long... rawHoles) {
        if (min > max) {
            return null;
        }
        if (rawHoles == null || rawHoles.length == 0) {
            return canonicalNoHoles(min, max);
        }
        long[] buf = new long[rawHoles.length];
        int n = 0;
        for (long h : rawHoles) {
            if (h >= min && h <= max) {
                buf[n++] = h;
            }
        }
        if (n == 0) {
            return canonicalNoHoles(min, max);
        }
        Arrays.sort(buf, 0, n);
        // Deduplicate in-place.
        int u = 1;
        for (int i = 1; i < n; i++) {
            if (buf[i] != buf[u - 1]) {
                buf[u++] = buf[i];
            }
        }
        int loIdx = 0;
        int hiIdx = u - 1;
        while (loIdx <= hiIdx && buf[loIdx] == min) {
            if (min == max) {
                return null;
            }
            min++;
            loIdx++;
        }
        while (loIdx <= hiIdx && buf[hiIdx] == max) {
            if (min == max) {
                return null;
            }
            max--;
            hiIdx--;
        }
        if (min > max) {
            return null;
        }
        int rem = hiIdx - loIdx + 1;
        if (rem <= 0) {
            return canonicalNoHoles(min, max);
        }
        if (rem == 1 && buf[loIdx] == 0L) {
            if (min == Integer.MIN_VALUE && max == Integer.MAX_VALUE) {
                return NON_ZERO_INT;
            }
            if (min == Long.MIN_VALUE && max == Long.MAX_VALUE) {
                return NON_ZERO_LONG;
            }
            return new IntBounds(min, max, HOLE_ZERO);
        }
        long[] finalHoles;
        if (rem <= MAX_HOLES) {
            finalHoles = Arrays.copyOfRange(buf, loIdx, hiIdx + 1);
        } else {
            finalHoles = capHoles(buf, loIdx, hiIdx + 1);
        }
        return new IntBounds(min, max, finalHoles);
    }

    private static IntBounds canonicalNoHoles(long min, long max) {
        if (min == Integer.MIN_VALUE && max == Integer.MAX_VALUE) {
            return INT_FULL;
        }
        if (min == 0L && max == Integer.MAX_VALUE) {
            return NON_NEGATIVE_INT;
        }
        if (min == 1L && max == Integer.MAX_VALUE) {
            return POSITIVE_INT;
        }
        if (min == Long.MIN_VALUE && max == Long.MAX_VALUE) {
            return LONG_FULL;
        }
        if (min == 0L && max == Long.MAX_VALUE) {
            return NON_NEGATIVE_LONG;
        }
        if (min == 1L && max == Long.MAX_VALUE) {
            return POSITIVE_LONG;
        }
        if (min == 0L && max == 65535L) {
            return CHAR_FULL;
        }
        if (min == Byte.MIN_VALUE && max == Byte.MAX_VALUE) {
            return BYTE_FULL;
        }
        if (min == Short.MIN_VALUE && max == Short.MAX_VALUE) {
            return SHORT_FULL;
        }
        return new IntBounds(min, max, NO_HOLES);
    }

    /**
     * Soundly trims a sorted slice of strictly interior holes down to {@value #MAX_HOLES}, always
     * keeping {@code 0L} first and then holes with smallest {@code |h|} (ties prefer positive).
     * Because {@code min < h < max}, no interior hole can equal {@code Long.MIN_VALUE}.
     */
    private static long[] capHoles(long[] sorted, int from, int to) {
        int len = to - from;
        Long[] boxed = new Long[len];
        for (int i = 0; i < len; i++) {
            boxed[i] = sorted[from + i];
        }
        Arrays.sort(
                boxed,
                (a, b) -> {
                    if (a == 0L) return b == 0L ? 0 : -1;
                    if (b == 0L) return 1;
                    long aa = a == Long.MIN_VALUE ? Long.MAX_VALUE : Math.abs(a);
                    long ab = b == Long.MIN_VALUE ? Long.MAX_VALUE : Math.abs(b);
                    int cmp = Long.compare(aa, ab);
                    if (cmp != 0) {
                        return cmp;
                    }
                    // Prefer positive over negative on equal magnitude.
                    return Long.compare(b, a);
                });
        long[] kept = new long[MAX_HOLES];
        for (int i = 0; i < MAX_HOLES; i++) {
            kept[i] = boxed[i];
        }
        Arrays.sort(kept);
        return kept;
    }

    // ---------------------------------------------------------------- accessors & predicates

    public long min() {
        return min;
    }

    public long max() {
        return max;
    }

    public int holeCount() {
        return holes.length;
    }

    public long holeAt(int index) {
        return holes[index];
    }

    public long[] holesCopy() {
        return holes.length == 0 ? NO_HOLES : holes.clone();
    }

    public boolean isConstant() {
        return min == max;
    }

    public boolean isNonZero() {
        return !contains(0L);
    }

    public boolean isNonNegative() {
        return min >= 0L;
    }

    public boolean isPositive() {
        return min > 0L;
    }

    public boolean isNegative() {
        return max < 0L;
    }

    public boolean isNonPositive() {
        return max <= 0L;
    }

    public boolean isFull(PrimitiveKind kind) {
        return isDiscreteIntegral(kind)
                && holes.length == 0
                && min == minValue(kind)
                && max == maxValue(kind);
    }

    public boolean contains(long v) {
        if (v < min || v > max) {
            return false;
        }
        return !hasHole(v);
    }

    private boolean hasHole(long v) {
        if (holes.length == 0) {
            return false;
        }
        return Arrays.binarySearch(holes, v) >= 0;
    }

    /** True iff every integer in {@code this} is also contained in {@code other}. */
    public boolean isSubsetOf(IntBounds other) {
        if (other == null) {
            return false;
        }
        if (this.min < other.min || this.max > other.max) {
            return false;
        }
        for (long h : other.holes) {
            if (this.contains(h)) {
                return false;
            }
        }
        return true;
    }

    /** Returns {@code this \ {value}}, or {@code null} if the resulting set is empty. */
    public IntBounds excluding(long value) {
        if (!contains(value)) {
            return this;
        }
        if (min == max) {
            return null;
        }
        if (value == min || value == max) {
            long[] merged = Arrays.copyOf(holes, holes.length + 1);
            merged[holes.length] = value;
            return of(min, max, merged);
        }
        long[] merged = Arrays.copyOf(holes, holes.length + 1);
        merged[holes.length] = value;
        return of(min, max, merged);
    }

    /**
     * Returns {@code this \ [lo, hi]} soundly (exact when removing edge or ≤ {@value #MAX_HOLES}).
     */
    public IntBounds excludingRange(long lo, long hi) {
        if (lo > hi || hi < min || lo > max) {
            return this;
        }
        if (lo <= min && hi >= max) {
            return null;
        }
        if (lo <= min) {
            return of(hi + 1L, max, holes);
        }
        if (hi >= max) {
            return of(min, lo - 1L, holes);
        }
        long width = hi - lo + 1L;
        if (width > 0L && width <= MAX_HOLES) {
            int w = (int) width;
            long[] merged = new long[holes.length + w];
            System.arraycopy(holes, 0, merged, 0, holes.length);
            for (int i = 0; i < w; i++) {
                merged[holes.length + i] = lo + i;
            }
            return of(min, max, merged);
        }
        return this;
    }

    // ---------------------------------------------------------------- lattice operations

    /**
     * Sound over-approximation of {@code a ∪ b} ({@code BIP047-D12}): preserves all holes excluded
     * from both operands and captures disjoint gaps of size {@code <= MAX_JOIN_GAP} whenever total
     * resulting holes fit within {@value #MAX_HOLES}.
     */
    public static IntBounds join(IntBounds a, IntBounds b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        if (a.equals(b)) {
            return a;
        }
        long lo = Math.min(a.min, b.min);
        long hi = Math.max(a.max, b.max);
        long[] scratch = new long[a.holes.length + b.holes.length + MAX_JOIN_GAP];
        int n = 0;
        for (long h : a.holes) {
            if (!b.contains(h)) {
                scratch[n++] = h;
            }
        }
        for (long h : b.holes) {
            if (!a.contains(h)) {
                scratch[n++] = h;
            }
        }
        // Tiny-gap capture for disjoint intervals (e.g. join([-1,-1], [1,1]) -> [-1,1] \ {0}).
        IntBounds left = a.max < b.min ? a : (b.max < a.min ? b : null);
        if (left != null) {
            IntBounds right = left == a ? b : a;
            // Guard against signed overflow when computing right.min - left.max - 1.
            long gap = safeGapSize(left.max, right.min);
            if (gap >= 1L && gap <= MAX_JOIN_GAP && n + gap <= MAX_HOLES) {
                for (long g = 1L; g <= gap; g++) {
                    scratch[n++] = left.max + g;
                }
            }
        }
        if (n == 0) {
            return canonicalNoHoles(lo, hi);
        }
        return of(lo, hi, Arrays.copyOf(scratch, n));
    }

    private static long safeGapSize(long leftMax, long rightMin) {
        if (rightMin <= leftMax) {
            return 0L;
        }
        BigInteger diff = BigInteger.valueOf(rightMin).subtract(BigInteger.valueOf(leftMax));
        BigInteger gap = diff.subtract(BigInteger.ONE);
        if (gap.compareTo(BigInteger.valueOf(MAX_JOIN_GAP)) > 0) {
            return Long.MAX_VALUE;
        }
        return gap.longValue();
    }

    /** Exact intersection {@code a ∩ b}, returning {@code null} when disjoint. */
    public static IntBounds meet(IntBounds a, IntBounds b) {
        if (a == null || b == null) {
            return null;
        }
        long lo = Math.max(a.min, b.min);
        long hi = Math.min(a.max, b.max);
        if (lo > hi) {
            return null;
        }
        if (a.holes.length == 0 && b.holes.length == 0) {
            return canonicalNoHoles(lo, hi);
        }
        long[] merged = new long[a.holes.length + b.holes.length];
        System.arraycopy(a.holes, 0, merged, 0, a.holes.length);
        System.arraycopy(b.holes, 0, merged, a.holes.length, b.holes.length);
        return of(lo, hi, merged);
    }

    /**
     * Threshold widening {@code prev ∇ next} for structured loop fixpoints: widens unstable
     * endpoints along {@code {kindMin, -1, 0, 1, kindMax}} and monotonically shrinks {@code holes}
     * to those excluded from both {@code prev} and {@code next}, guaranteeing convergence in O(1)
     * iterations.
     */
    public static IntBounds widen(IntBounds prev, IntBounds next, PrimitiveKind kind) {
        if (prev == null) {
            return next;
        }
        if (next == null) {
            return prev;
        }
        long kMin = minValue(kind);
        long kMax = maxValue(kind);
        long newMin = prev.min;
        if (next.min < prev.min) {
            newMin = nextLowerThreshold(next.min, kMin);
        }
        long newMax = prev.max;
        if (next.max > prev.max) {
            newMax = nextUpperThreshold(next.max, kMax);
        }
        long[] kept = new long[prev.holes.length];
        int n = 0;
        for (long h : prev.holes) {
            if (!next.contains(h)) {
                kept[n++] = h;
            }
        }
        return n == 0
                ? canonicalNoHoles(newMin, newMax)
                : of(newMin, newMax, Arrays.copyOf(kept, n));
    }

    private static long nextLowerThreshold(long target, long kMin) {
        long best = kMin;
        for (long t : THRESHOLDS) {
            if (t >= kMin && t <= target && t > best) {
                best = t;
            }
        }
        return best;
    }

    private static long nextUpperThreshold(long target, long kMax) {
        long best = kMax;
        for (long t : THRESHOLDS) {
            if (t <= kMax && t >= target && t < best) {
                best = t;
            }
        }
        return best;
    }

    // ---------------------------------------------------------------- arithmetic transfer ops

    public static long wrap(long value, PrimitiveKind kind) {
        return switch (kind) {
            case BYTE -> (long) (byte) value;
            case SHORT -> (long) (short) value;
            case CHAR -> (long) (char) value;
            case INT -> (long) (int) value;
            case LONG -> value;
            default -> throw new IllegalArgumentException("Not a discrete integral kind : " + kind);
        };
    }

    private static boolean fitsIn(IntBounds b, PrimitiveKind kind) {
        return b.min >= minValue(kind) && b.max <= maxValue(kind);
    }

    /** True iff {@code a * b} can never overflow {@code outKind} ({@code INT} or {@code LONG}). */
    public static boolean mulCannotOverflow(IntBounds a, IntBounds b, PrimitiveKind outKind) {
        if (a == null
                || b == null
                || (outKind != PrimitiveKind.INT && outKind != PrimitiveKind.LONG)) {
            return false;
        }
        BigInteger kMin = BigInteger.valueOf(minValue(outKind));
        BigInteger kMax = BigInteger.valueOf(maxValue(outKind));
        BigInteger[] corners = {
            BigInteger.valueOf(a.min).multiply(BigInteger.valueOf(b.min)),
            BigInteger.valueOf(a.min).multiply(BigInteger.valueOf(b.max)),
            BigInteger.valueOf(a.max).multiply(BigInteger.valueOf(b.min)),
            BigInteger.valueOf(a.max).multiply(BigInteger.valueOf(b.max))
        };
        for (BigInteger p : corners) {
            if (p.compareTo(kMin) < 0 || p.compareTo(kMax) > 0) {
                return false;
            }
        }
        return true;
    }

    public static IntBounds add(IntBounds a, IntBounds b, PrimitiveKind outKind) {
        if (a == null || b == null) {
            return null;
        }
        long kMin = minValue(outKind);
        long kMax = maxValue(outKind);
        long lo;
        long hi;
        boolean overflow = false;
        try {
            lo = Math.addExact(a.min, b.min);
            hi = Math.addExact(a.max, b.max);
            if (lo < kMin || hi > kMax) {
                overflow = true;
            }
        } catch (ArithmeticException ex) {
            overflow = true;
            lo = kMin;
            hi = kMax;
        }
        if (overflow) {
            lo = kMin;
            hi = kMax;
        }
        long[] shifted = NO_HOLES;
        if (b.isConstant() && fitsIn(a, outKind)) {
            shifted = shiftAddHoles(a, b.min, outKind);
        } else if (a.isConstant() && fitsIn(b, outKind)) {
            shifted = shiftAddHoles(b, a.min, outKind);
        }
        return shifted.length == 0 ? canonicalNoHoles(lo, hi) : of(lo, hi, shifted);
    }

    private static long[] shiftAddHoles(IntBounds src, long c, PrimitiveKind outKind) {
        long preZero = wrap(-c, outKind);
        boolean zeroExcluded = !src.contains(preZero);
        if (src.holes.length == 0 && !zeroExcluded) {
            return NO_HOLES;
        }
        long[] out = new long[src.holes.length + (zeroExcluded ? 1 : 0)];
        int n = 0;
        for (long h : src.holes) {
            out[n++] = wrap(h + c, outKind);
        }
        if (zeroExcluded) {
            out[n++] = 0L;
        }
        return out;
    }

    public static IntBounds sub(IntBounds a, IntBounds b, PrimitiveKind outKind) {
        if (a == null || b == null) {
            return null;
        }
        long kMin = minValue(outKind);
        long kMax = maxValue(outKind);
        long lo;
        long hi;
        boolean overflow = false;
        try {
            lo = Math.subtractExact(a.min, b.max);
            hi = Math.subtractExact(a.max, b.min);
            if (lo < kMin || hi > kMax) {
                overflow = true;
            }
        } catch (ArithmeticException ex) {
            overflow = true;
            lo = kMin;
            hi = kMax;
        }
        if (overflow) {
            lo = kMin;
            hi = kMax;
        }
        long[] shifted = NO_HOLES;
        if (b.isConstant() && fitsIn(a, outKind)) {
            long c = b.min;
            long preZero = wrap(c, outKind);
            boolean zeroExcluded = !a.contains(preZero);
            if (a.holes.length > 0 || zeroExcluded) {
                shifted = new long[a.holes.length + (zeroExcluded ? 1 : 0)];
                int n = 0;
                for (long h : a.holes) {
                    shifted[n++] = wrap(h - c, outKind);
                }
                if (zeroExcluded) {
                    shifted[n++] = 0L;
                }
            }
        } else if (a.isConstant() && fitsIn(b, outKind)) {
            long c = a.min;
            long preZero = wrap(c, outKind);
            boolean zeroExcluded = !b.contains(preZero);
            if (b.holes.length > 0 || zeroExcluded) {
                shifted = new long[b.holes.length + (zeroExcluded ? 1 : 0)];
                int n = 0;
                for (long h : b.holes) {
                    shifted[n++] = wrap(c - h, outKind);
                }
                if (zeroExcluded) {
                    shifted[n++] = 0L;
                }
            }
        }
        return shifted.length == 0 ? canonicalNoHoles(lo, hi) : of(lo, hi, shifted);
    }

    public static IntBounds negate(IntBounds a, PrimitiveKind outKind) {
        if (a == null) {
            return null;
        }
        long kMin = minValue(outKind);
        long kMax = maxValue(outKind);
        if (a.isConstant()) {
            return exact(wrap(-a.min, outKind));
        }
        long lo;
        long hi;
        if (a.min > kMin && a.max <= kMax) {
            lo = -a.max;
            hi = -a.min;
        } else {
            lo = kMin;
            hi = kMax;
        }
        long[] shifted = NO_HOLES;
        if (fitsIn(a, outKind)) {
            boolean zeroExcluded = !a.contains(0L);
            if (a.holes.length > 0 || zeroExcluded) {
                shifted = new long[a.holes.length + (zeroExcluded ? 1 : 0)];
                int n = 0;
                for (long h : a.holes) {
                    shifted[n++] = wrap(-h, outKind);
                }
                if (zeroExcluded) {
                    shifted[n++] = 0L;
                }
            }
        }
        return shifted.length == 0 ? canonicalNoHoles(lo, hi) : of(lo, hi, shifted);
    }

    public static IntBounds mul(IntBounds a, IntBounds b, PrimitiveKind outKind) {
        if (a == null || b == null) {
            return null;
        }
        if ((a.isConstant() && a.min == 0L) || (b.isConstant() && b.min == 0L)) {
            return exact(0L);
        }
        long kMin = minValue(outKind);
        long kMax = maxValue(outKind);
        BigInteger bkMin = BigInteger.valueOf(kMin);
        BigInteger bkMax = BigInteger.valueOf(kMax);
        BigInteger p0 = BigInteger.valueOf(a.min).multiply(BigInteger.valueOf(b.min));
        BigInteger p1 = BigInteger.valueOf(a.min).multiply(BigInteger.valueOf(b.max));
        BigInteger p2 = BigInteger.valueOf(a.max).multiply(BigInteger.valueOf(b.min));
        BigInteger p3 = BigInteger.valueOf(a.max).multiply(BigInteger.valueOf(b.max));
        BigInteger minP = p0.min(p1).min(p2).min(p3);
        BigInteger maxP = p0.max(p1).max(p2).max(p3);
        boolean noOverflow = minP.compareTo(bkMin) >= 0 && maxP.compareTo(bkMax) <= 0;
        long lo = noOverflow ? minP.longValue() : kMin;
        long hi = noOverflow ? maxP.longValue() : kMax;

        long[] holesOut = NO_HOLES;
        if (b.isConstant() && fitsIn(a, outKind)) {
            holesOut = shiftMulHoles(a, b.min, noOverflow, outKind);
        } else if (a.isConstant() && fitsIn(b, outKind)) {
            holesOut = shiftMulHoles(b, a.min, noOverflow, outKind);
        } else if (noOverflow && a.isNonZero() && b.isNonZero()) {
            holesOut = HOLE_ZERO;
        }
        return holesOut.length == 0 ? canonicalNoHoles(lo, hi) : of(lo, hi, holesOut);
    }

    private static long[] shiftMulHoles(
            IntBounds src, long c, boolean noOverflow, PrimitiveKind outKind) {
        boolean odd = (c & 1L) != 0L;
        if (!noOverflow && !odd) {
            return NO_HOLES;
        }
        boolean zeroExcluded = src.isNonZero();
        if (src.holes.length == 0 && !zeroExcluded) {
            return NO_HOLES;
        }
        long[] out = new long[src.holes.length + (zeroExcluded ? 1 : 0)];
        int n = 0;
        for (long h : src.holes) {
            out[n++] = wrap(h * c, outKind);
        }
        if (zeroExcluded) {
            out[n++] = 0L;
        }
        return out;
    }

    /**
     * Sound transfer function for Babble floored division ({@code //}, matching {@link
     * Math#floorDiv}). Returns {@code null} iff {@code b} is strictly {@code [0, 0]} (guaranteed
     * {@code ArithmeticException}).
     */
    public static IntBounds floorDiv(IntBounds a, IntBounds b, PrimitiveKind outKind) {
        if (a == null || b == null) {
            return null;
        }
        IntBounds nz = b.excluding(0L);
        if (nz == null) {
            return null;
        }
        if (nz.isConstant()) {
            if (nz.min == 1L && fitsIn(a, outKind)) {
                return a;
            }
            if (nz.min == -1L && fitsIn(a, outKind)) {
                return negate(a, outKind);
            }
        }
        long kMin = minValue(outKind);
        long kMax = maxValue(outKind);
        IntBounds bPos = meet(nz, of(1L, kMax));
        IntBounds bNeg = meet(nz, of(kMin, -1L));
        IntBounds res = null;
        if (bPos != null) {
            long q0 = floorDivVal(a.min, bPos.min, outKind);
            long q1 = floorDivVal(a.min, bPos.max, outKind);
            long q2 = floorDivVal(a.max, bPos.min, outKind);
            long q3 = floorDivVal(a.max, bPos.max, outKind);
            long lo = Math.min(Math.min(q0, q1), Math.min(q2, q3));
            long hi = Math.max(Math.max(q0, q1), Math.max(q2, q3));
            res = of(lo, hi);
        }
        if (bNeg != null) {
            long lo = Long.MAX_VALUE;
            long hi = Long.MIN_VALUE;
            long[] aPts =
                    (a.min == kMin && a.max > kMin)
                            ? new long[] {a.min, kMin + 1L, a.max}
                            : new long[] {a.min, a.max};
            long[] bPts =
                    (bNeg.max == -1L && bNeg.min < -1L)
                            ? new long[] {bNeg.min, -2L, -1L}
                            : new long[] {bNeg.min, bNeg.max};
            for (long av : aPts) {
                for (long bv : bPts) {
                    long q = floorDivVal(av, bv, outKind);
                    if (q < lo) lo = q;
                    if (q > hi) hi = q;
                }
            }
            res = join(res, of(lo, hi));
        }
        return res;
    }

    private static long floorDivVal(long a, long b, PrimitiveKind outKind) {
        if (outKind == PrimitiveKind.INT) {
            return Math.floorDiv((int) a, (int) b);
        }
        return Math.floorDiv(a, b);
    }

    /**
     * Sound transfer function for Babble floored modulo ({@code mod}, matching {@link
     * Math#floorMod}). Returns {@code null} iff {@code b} is strictly {@code [0, 0]} (guaranteed
     * {@code ArithmeticException}).
     */
    public static IntBounds floorMod(IntBounds a, IntBounds b, PrimitiveKind outKind) {
        if (a == null || b == null) {
            return null;
        }
        IntBounds nz = b.excluding(0L);
        if (nz == null) {
            return null;
        }
        if (nz.isConstant() && (nz.min == 1L || nz.min == -1L)) {
            return exact(0L);
        }
        if (a.isConstant() && nz.isConstant()) {
            long r =
                    outKind == PrimitiveKind.INT
                            ? Math.floorMod((int) a.min, (int) nz.min)
                            : Math.floorMod(a.min, nz.min);
            return exact(r);
        }
        long kMin = minValue(outKind);
        long kMax = maxValue(outKind);
        IntBounds bPos = meet(nz, of(1L, kMax));
        IntBounds bNeg = meet(nz, of(kMin, -1L));
        IntBounds res = null;
        if (bPos != null) {
            if (a.min >= 0L && a.max < bPos.min) {
                // 0 <= a < b : a mod b == a (exact, preserves all holes!).
                res = a;
            } else if (a.min >= 0L) {
                res = of(0L, Math.min(a.max, bPos.max - 1L));
            } else {
                res = of(0L, bPos.max - 1L);
            }
        }
        if (bNeg != null) {
            IntBounds negRes;
            if (a.max <= 0L && a.min > bNeg.max) {
                negRes = a;
            } else if (a.max <= 0L) {
                negRes = of(Math.max(a.min, bNeg.min + 1L), 0L);
            } else {
                negRes = of(bNeg.min + 1L, 0L);
            }
            res = join(res, negRes);
        }
        return res;
    }

    /** Sound conversion transfer function between discrete integral kinds. */
    public static IntBounds convert(IntBounds a, PrimitiveKind from, PrimitiveKind to) {
        if (a == null || !isDiscreteIntegral(to)) {
            return null;
        }
        long kMin = minValue(to);
        long kMax = maxValue(to);
        if (a.min >= kMin && a.max <= kMax) {
            return a;
        }
        return full(to);
    }

    // ---------------------------------------------------------------- comparisons & refinement

    /**
     * Soundly evaluates {@code a op b}: returns {@link Boolean#TRUE} if guaranteed true, {@link
     * Boolean#FALSE} if guaranteed false, or {@code null} if undecided.
     */
    public static Boolean evalCmp(CmpOp op, IntBounds a, IntBounds b) {
        if (a == null || b == null) {
            return null;
        }
        return switch (op) {
            case EQ -> {
                if (a.isConstant() && b.isConstant()) {
                    yield a.min == b.min;
                }
                if (meet(a, b) == null) {
                    yield Boolean.FALSE;
                }
                yield null;
            }
            case NEQ -> {
                Boolean eq = evalCmp(CmpOp.EQ, a, b);
                yield eq == null ? null : !eq;
            }
            case LT -> {
                if (a.max < b.min) yield Boolean.TRUE;
                if (a.min >= b.max) yield Boolean.FALSE;
                yield null;
            }
            case LTE -> {
                if (a.max <= b.min) yield Boolean.TRUE;
                if (a.min > b.max) yield Boolean.FALSE;
                yield null;
            }
            case GT -> evalCmp(CmpOp.LT, b, a);
            case GTE -> evalCmp(CmpOp.LTE, b, a);
        };
    }

    /**
     * Refines {@code x} assuming {@code (x op y) == truth}. Returns {@code null} if the branch is
     * statically unreachable (empty intersection).
     */
    public static IntBounds refineLeft(
            CmpOp op, IntBounds x, IntBounds y, boolean truth, PrimitiveKind kind) {
        if (x == null || y == null) {
            return null;
        }
        CmpOp eff = truth ? op : op.negate();
        long kMin = minValue(kind);
        long kMax = maxValue(kind);
        return switch (eff) {
            case EQ -> meet(x, y);
            case NEQ -> y.isConstant() ? x.excluding(y.min) : x;
            case LT -> {
                if (y.max == Long.MIN_VALUE || y.max <= kMin) {
                    yield null;
                }
                yield meet(x, of(kMin, Math.min(kMax, y.max - 1L)));
            }
            case LTE -> meet(x, of(kMin, Math.min(kMax, y.max)));
            case GT -> {
                if (y.min == Long.MAX_VALUE || y.min >= kMax) {
                    yield null;
                }
                yield meet(x, of(Math.max(kMin, y.min + 1L), kMax));
            }
            case GTE -> meet(x, of(Math.max(kMin, y.min), kMax));
        };
    }

    // ---------------------------------------------------------------- discrete range derivation

    /**
     * Derives the element {@link IntBounds} of a discrete {@code BIP031} range ({@code lo..hi},
     * {@code lo..<hi}, optionally stepped by {@code step > 0}; {@code .reversed()} has identical
     * element bounds) per {@code BIP047-D4}.
     *
     * <p>Returns {@code null} iff the range is statically guaranteed empty (or {@code step <= 0}).
     */
    public static IntBounds forDiscreteRange(
            IntBounds lo, IntBounds hi, boolean inclusive, IntBounds step, PrimitiveKind elemKind) {
        if (lo == null || hi == null || !isDiscreteIntegral(elemKind)) {
            return null;
        }
        long kMin = minValue(elemKind);
        long effHiMax;
        if (inclusive) {
            effHiMax = hi.max;
        } else {
            if (hi.max <= kMin) {
                return null;
            }
            effHiMax = hi.max - 1L;
        }
        if (lo.min > effHiMax) {
            return null;
        }
        if (step == null || (step.isConstant() && step.min == 1L)) {
            return of(lo.min, effHiMax);
        }
        IntBounds posStep = meet(step, of(1L, Long.MAX_VALUE));
        if (posStep == null) {
            return null;
        }
        // Case 3a: exact constant lo, hi, and positive step.
        if (lo.isConstant() && hi.isConstant() && posStep.isConstant()) {
            long a = lo.min;
            long s = posStep.min;
            long last = lastDiscreteElement(a, effHiMax, s);
            if (last < a) {
                return null;
            }
            if (s == 1L || last == a) {
                return of(a, last);
            }
            // Exact small-cardinality holes when total skipped integers <= MAX_HOLES.
            BigInteger span = BigInteger.valueOf(last).subtract(BigInteger.valueOf(a));
            BigInteger stepsCount = span.divide(BigInteger.valueOf(s));
            BigInteger skipped = span.subtract(stepsCount);
            if (skipped.compareTo(BigInteger.valueOf(MAX_HOLES)) <= 0) {
                int skipCount = skipped.intValue();
                long[] holesOut = new long[skipCount];
                int idx = 0;
                long cur = a;
                while (cur < last) {
                    long next = cur + s;
                    for (long v = cur + 1L; v < next && idx < skipCount; v++) {
                        holesOut[idx++] = v;
                    }
                    cur = next;
                }
                return of(a, last, holesOut);
            }
            // Larger cardinality: keep tightened [a, last] + zero-congruence hole rule.
            if (a < 0L && last > 0L && zeroNotInProgression(a, s)) {
                return of(a, last, 0L);
            }
            return of(a, last);
        }
        // Case 3b: constant lo and constant step >= 2 -> zero-congruence hole rule.
        if (lo.isConstant() && posStep.isConstant() && posStep.min >= 2L) {
            long a = lo.min;
            long s = posStep.min;
            if (a < 0L && effHiMax > 0L && zeroNotInProgression(a, s)) {
                return of(a, effHiMax, 0L);
            }
        }
        // Case 3c: general non-constant bounds/step.
        return of(lo.min, effHiMax);
    }

    private static long lastDiscreteElement(long start, long effEnd, long step) {
        if (step <= 1L) {
            return effEnd;
        }
        long udiff = effEnd - start;
        return effEnd - Long.remainderUnsigned(udiff, step);
    }

    /** True iff {@code 0} is not of the form {@code start + j * step} for any {@code j >= 0}. */
    private static boolean zeroNotInProgression(long start, long step) {
        // start < 0 and step > 0 : distance from start to 0 is unsigned (-start).
        return Long.remainderUnsigned(-start, step) != 0L;
    }

    // ---------------------------------------------------------------- Object contract

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof IntBounds other)) {
            return false;
        }
        return min == other.min && max == other.max && Arrays.equals(holes, other.holes);
    }

    @Override
    public int hashCode() {
        int h = Long.hashCode(min);
        h = 31 * h + Long.hashCode(max);
        h = 31 * h + Arrays.hashCode(holes);
        return h;
    }

    @Override
    public String toString() {
        String base = "[" + min + ".." + max + "]";
        if (holes.length == 0) {
            return base;
        }
        return base + "\\" + Arrays.toString(holes);
    }
}
