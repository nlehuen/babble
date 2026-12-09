package org.babblelang.analysis.model;

import java.util.Arrays;

/**
 * Sound, wraparound-aware abstract domain of discrete integral scalar bounds represented as a
 * canonical sorted list of disjoint, non-adjacent closed 64-bit intervals: {@code [l0, u0] ∪ [l1,
 * u1] ∪ ... ∪ [l_{k-1}, u_{k-1}]} with {@code 1 <= k <= MAX_INTERVALS} ({@code BIP047-D18}, {@code
 * BIP047-D19}, {@code BIP047-D20}).
 *
 * <p>Canonically unifies multiple positive (included) ranges and negative (excluded) ranges —
 * representing exact discrete sets (e.g. {@code {1, 42, 1337}}), arbitrary excluded ranges ({@code
 * INT_FULL \ [0, 100]}), holes ({@code != 0}, {@code != c}), and partial two's-complement
 * wraparound splits — with zero auxiliary array allocation for the common single-interval case
 * ({@code k == 1}).
 *
 * <p>Covers all five Babble discrete integral kinds ({@code byte}, {@code short}, {@code char},
 * {@code int}, {@code long}) with zero AST or HIR dependency. An empty (unreachable) set is
 * represented by {@code null}.
 */
public final class IntBounds {
    public static final int MAX_INTERVALS = 16;
    static final int MAX_PAIRWISE_PRODUCTS = 32;

    public static final IntBounds BYTE_FULL = new IntBounds(Byte.MIN_VALUE, Byte.MAX_VALUE, null);
    public static final IntBounds SHORT_FULL =
            new IntBounds(Short.MIN_VALUE, Short.MAX_VALUE, null);
    public static final IntBounds CHAR_FULL = new IntBounds(0L, 65535L, null);
    public static final IntBounds INT_FULL =
            new IntBounds(Integer.MIN_VALUE, Integer.MAX_VALUE, null);
    public static final IntBounds LONG_FULL = new IntBounds(Long.MIN_VALUE, Long.MAX_VALUE, null);

    public static final IntBounds NON_NEGATIVE_INT = new IntBounds(0L, Integer.MAX_VALUE, null);
    public static final IntBounds POSITIVE_INT = new IntBounds(1L, Integer.MAX_VALUE, null);
    public static final IntBounds NON_ZERO_INT =
            new IntBounds(
                    Integer.MIN_VALUE,
                    Integer.MAX_VALUE,
                    new long[] {Integer.MIN_VALUE, -1L, 1L, Integer.MAX_VALUE});

    public static final IntBounds NON_NEGATIVE_LONG = new IntBounds(0L, Long.MAX_VALUE, null);
    public static final IntBounds POSITIVE_LONG = new IntBounds(1L, Long.MAX_VALUE, null);
    public static final IntBounds NON_ZERO_LONG =
            new IntBounds(
                    Long.MIN_VALUE,
                    Long.MAX_VALUE,
                    new long[] {Long.MIN_VALUE, -1L, 1L, Long.MAX_VALUE});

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

    /**
     * {@code null} when this bound is a single closed interval {@code [min, max]} (zero array
     * allocation). Otherwise a canonical array of length {@code 2 * k} ({@code 2 <= k <=
     * MAX_INTERVALS}) with {@code l_i <= u_i}, {@code u_i < Long.MAX_VALUE && u_i + 1 < l_{i+1}},
     * {@code intervals[0] == min}, and {@code intervals[2 * k - 1] == max}.
     */
    private final long[] intervals;

    private IntBounds(long min, long max, long[] intervals) {
        this.min = min;
        this.max = max;
        this.intervals = intervals;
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
            default -> throw new IllegalArgumentException("Not a discrete integral kind: " + kind);
        };
    }

    public static long maxValue(PrimitiveKind kind) {
        return switch (kind) {
            case BYTE -> Byte.MAX_VALUE;
            case SHORT -> Short.MAX_VALUE;
            case CHAR -> 65535L;
            case INT -> Integer.MAX_VALUE;
            case LONG -> Long.MAX_VALUE;
            default -> throw new IllegalArgumentException("Not a discrete integral kind: " + kind);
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
        return isDiscreteIntegral(kind) ? of(0L, maxValue(kind)) : null;
    }

    public static IntBounds positive(PrimitiveKind kind) {
        return isDiscreteIntegral(kind) ? of(1L, maxValue(kind)) : null;
    }

    public static IntBounds nonZero(PrimitiveKind kind) {
        return isDiscreteIntegral(kind) ? full(kind).excluding(0L) : null;
    }

    public static IntBounds exact(long value) {
        return new IntBounds(value, value, null);
    }

    public static IntBounds of(long min, long max) {
        if (min > max) {
            return null;
        }
        return canonicalSingle(min, max);
    }

    /**
     * Constructs a normalized {@link IntBounds} representing {@code [min, max] \ rawHoles},
     * tightening endpoints past excluded boundary values and splitting around interior holes.
     * Returns {@code null} when the resulting set is empty.
     */
    public static IntBounds of(long min, long max, long... rawHoles) {
        if (min > max) {
            return null;
        }
        if (rawHoles == null || rawHoles.length == 0) {
            return canonicalSingle(min, max);
        }
        long[] buf = new long[rawHoles.length];
        int n = 0;
        for (long h : rawHoles) {
            if (h >= min && h <= max) {
                buf[n++] = h;
            }
        }
        if (n == 0) {
            return canonicalSingle(min, max);
        }
        Arrays.sort(buf, 0, n);
        int u = 1;
        for (int i = 1; i < n; i++) {
            if (buf[i] != buf[u - 1]) {
                buf[u++] = buf[i];
            }
        }
        long[] pairs = new long[(u + 1) * 2];
        int count = 0;
        long cur = min;
        boolean exhausted = false;
        for (int i = 0; i < u; i++) {
            long h = buf[i];
            if (cur < h) {
                pairs[count * 2] = cur;
                pairs[count * 2 + 1] = h - 1L;
                count++;
            }
            if (h == Long.MAX_VALUE) {
                exhausted = true;
                break;
            }
            cur = h + 1L;
        }
        if (!exhausted && cur <= max) {
            pairs[count * 2] = cur;
            pairs[count * 2 + 1] = max;
            count++;
        }
        return fromSortedDisjoint(pairs, count);
    }

    static IntBounds fromUnsortedPairs(long[] pairs, int pairCount) {
        if (pairCount <= 0) {
            return null;
        }
        // Filter out empty intervals (lo > hi) in-place into a compact scratch array.
        long[] work = new long[pairCount * 2];
        int valid = 0;
        for (int i = 0; i < pairCount; i++) {
            long lo = pairs[i * 2];
            long hi = pairs[i * 2 + 1];
            if (lo <= hi) {
                work[valid * 2] = lo;
                work[valid * 2 + 1] = hi;
                valid++;
            }
        }
        if (valid == 0) {
            return null;
        }
        if (valid == 1) {
            return canonicalSingle(work[0], work[1]);
        }
        // Insertion sort by (lo, hi) — fast and allocation-free for small pair counts.
        for (int i = 1; i < valid; i++) {
            long lo = work[i * 2];
            long hi = work[i * 2 + 1];
            int j = i - 1;
            while (j >= 0 && (work[j * 2] > lo || (work[j * 2] == lo && work[j * 2 + 1] > hi))) {
                work[(j + 1) * 2] = work[j * 2];
                work[(j + 1) * 2 + 1] = work[j * 2 + 1];
                j--;
            }
            work[(j + 1) * 2] = lo;
            work[(j + 1) * 2 + 1] = hi;
        }
        // Coalesce overlapping or adjacent intervals in-place.
        int out = 0;
        long curLo = work[0];
        long curHi = work[1];
        for (int i = 1; i < valid; i++) {
            long nLo = work[i * 2];
            long nHi = work[i * 2 + 1];
            if (curHi == Long.MAX_VALUE || nLo <= curHi + 1L) {
                if (nHi > curHi) {
                    curHi = nHi;
                }
            } else {
                work[out * 2] = curLo;
                work[out * 2 + 1] = curHi;
                out++;
                curLo = nLo;
                curHi = nHi;
            }
        }
        work[out * 2] = curLo;
        work[out * 2 + 1] = curHi;
        out++;
        return fromSortedDisjoint(work, out);
    }

    /**
     * Builds a canonical {@link IntBounds} from {@code count} already-sorted, disjoint,
     * non-adjacent intervals stored in {@code pairs[0 .. 2*count-1]}, coarsening soundly if {@code
     * count > MAX_INTERVALS} ({@code BIP047-D19}).
     */
    static IntBounds fromSortedDisjoint(long[] pairs, int count) {
        if (count <= 0) {
            return null;
        }
        if (count == 1) {
            return canonicalSingle(pairs[0], pairs[1]);
        }
        int k = count;
        if (k > MAX_INTERVALS) {
            long[] buf = Arrays.copyOf(pairs, k * 2);
            k = coarsen(buf, k);
            pairs = buf;
        }
        if (k == 1) {
            return canonicalSingle(pairs[0], pairs[1]);
        }
        if (k == 2 && pairs[1] == -1L && pairs[2] == 1L) {
            if (pairs[0] == Integer.MIN_VALUE && pairs[3] == Integer.MAX_VALUE) {
                return NON_ZERO_INT;
            }
            if (pairs[0] == Long.MIN_VALUE && pairs[3] == Long.MAX_VALUE) {
                return NON_ZERO_LONG;
            }
        }
        long[] exact = (pairs.length == k * 2) ? pairs : Arrays.copyOf(pairs, k * 2);
        return new IntBounds(exact[0], exact[k * 2 - 1], exact);
    }

    /**
     * Soundly merges adjacent intervals in {@code pairs[0 .. 2*k-1]} until {@code k <=
     * MAX_INTERVALS}, always choosing the smallest unsigned gap while protecting any gap containing
     * {@code 0L} ({@code BIP047-D19}).
     */
    private static int coarsen(long[] pairs, int k) {
        while (k > MAX_INTERVALS) {
            int best = -1;
            long bestGap = 0L;
            for (int i = 0; i < k - 1; i++) {
                long u = pairs[i * 2 + 1];
                long nextL = pairs[(i + 1) * 2];
                // Protect the unique gap containing 0L to preserve isNonZero().
                if (u < 0L && nextL > 0L) {
                    continue;
                }
                // Since nextL >= u + 2 in Z, unsigned (nextL - u - 1) is exact in [1, 2^64 - 2].
                long gap = (nextL - u) - 1L;
                if (best < 0 || Long.compareUnsigned(gap, bestGap) < 0) {
                    best = i;
                    bestGap = gap;
                }
            }
            // Merge pairs[best] and pairs[best + 1].
            pairs[best * 2 + 1] = pairs[(best + 1) * 2 + 1];
            int remaining = k - best - 2;
            if (remaining > 0) {
                System.arraycopy(pairs, (best + 2) * 2, pairs, (best + 1) * 2, remaining * 2);
            }
            k--;
        }
        return k;
    }

    static IntBounds canonicalSingle(long min, long max) {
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
        return new IntBounds(min, max, null);
    }

    // ---------------------------------------------------------------- accessors & predicates

    public long min() {
        return min;
    }

    public long max() {
        return max;
    }

    public int intervalCount() {
        return intervals == null ? 1 : (intervals.length >>> 1);
    }

    public long intervalMin(int index) {
        if (intervals == null) {
            if (index != 0) {
                throw new IndexOutOfBoundsException(index);
            }
            return min;
        }
        return intervals[index * 2];
    }

    public long intervalMax(int index) {
        if (intervals == null) {
            if (index != 0) {
                throw new IndexOutOfBoundsException(index);
            }
            return max;
        }
        return intervals[index * 2 + 1];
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
                && intervals == null
                && min == minValue(kind)
                && max == maxValue(kind);
    }

    public boolean contains(long v) {
        if (v < min || v > max) {
            return false;
        }
        if (intervals == null) {
            return true;
        }
        int lo = 0;
        int hi = (intervals.length >>> 1) - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            long iLo = intervals[mid * 2];
            long iHi = intervals[mid * 2 + 1];
            if (v < iLo) {
                hi = mid - 1;
            } else if (v > iHi) {
                lo = mid + 1;
            } else {
                return true;
            }
        }
        return false;
    }

    /** True iff every integer in {@code this} is also contained in {@code other}. */
    public boolean isSubsetOf(IntBounds other) {
        if (other == null || this.min < other.min || this.max > other.max) {
            return false;
        }
        if (other.intervals == null) {
            return true;
        }
        int kThis = intervalCount();
        int kOther = other.intervalCount();
        int j = 0;
        for (int i = 0; i < kThis; i++) {
            long aLo = intervalMin(i);
            long aHi = intervalMax(i);
            while (j < kOther && other.intervalMax(j) < aLo) {
                j++;
            }
            if (j >= kOther || other.intervalMin(j) > aLo || other.intervalMax(j) < aHi) {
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
        return excludingRange(value, value);
    }

    /**
     * Returns {@code this \ [lo, hi]}, splitting at most one interval into two (soundly coarsening
     * only if the result would exceed {@value #MAX_INTERVALS}). Returns {@code null} when empty.
     */
    public IntBounds excludingRange(long lo, long hi) {
        if (lo > hi || hi < min || lo > max) {
            return this;
        }
        if (lo <= min && hi >= max) {
            return null;
        }
        int k = intervalCount();
        long[] out = new long[(k + 1) * 2];
        int n = 0;
        boolean changed = false;
        for (int i = 0; i < k; i++) {
            long aLo = intervalMin(i);
            long aHi = intervalMax(i);
            if (hi < aLo || lo > aHi) {
                out[n * 2] = aLo;
                out[n * 2 + 1] = aHi;
                n++;
            } else {
                changed = true;
                if (aLo < lo) {
                    out[n * 2] = aLo;
                    out[n * 2 + 1] = lo - 1L;
                    n++;
                }
                if (aHi > hi) {
                    out[n * 2] = hi + 1L;
                    out[n * 2 + 1] = aHi;
                    n++;
                }
            }
        }
        if (!changed) {
            return this;
        }
        return fromSortedDisjoint(out, n);
    }

    // ---------------------------------------------------------------- lattice operations

    /**
     * Exact union {@code a ∪ b} up to {@value #MAX_INTERVALS} disjoint intervals, soundly
     * coarsening across the smallest non-zero gap when more intervals result ({@code BIP047-D18},
     * {@code BIP047-D19}).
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
        if (a.intervals == null && b.intervals == null) {
            if (a.min <= b.min) {
                if (a.max == Long.MAX_VALUE || b.min <= a.max + 1L) {
                    return canonicalSingle(a.min, Math.max(a.max, b.max));
                }
                return fromSortedDisjoint(new long[] {a.min, a.max, b.min, b.max}, 2);
            } else {
                if (b.max == Long.MAX_VALUE || a.min <= b.max + 1L) {
                    return canonicalSingle(b.min, Math.max(a.max, b.max));
                }
                return fromSortedDisjoint(new long[] {b.min, b.max, a.min, a.max}, 2);
            }
        }
        int ka = a.intervalCount();
        int kb = b.intervalCount();
        long[] out = new long[(ka + kb) * 2];
        int n = 0;
        int i = 0;
        int j = 0;
        while (i < ka || j < kb) {
            long lo;
            long hi;
            if (j >= kb || (i < ka && a.intervalMin(i) <= b.intervalMin(j))) {
                lo = a.intervalMin(i);
                hi = a.intervalMax(i);
                i++;
            } else {
                lo = b.intervalMin(j);
                hi = b.intervalMax(j);
                j++;
            }
            if (n == 0) {
                out[0] = lo;
                out[1] = hi;
                n = 1;
            } else {
                long prevHi = out[(n - 1) * 2 + 1];
                if (prevHi == Long.MAX_VALUE || lo <= prevHi + 1L) {
                    if (hi > prevHi) {
                        out[(n - 1) * 2 + 1] = hi;
                    }
                } else {
                    out[n * 2] = lo;
                    out[n * 2 + 1] = hi;
                    n++;
                }
            }
        }
        return fromSortedDisjoint(out, n);
    }

    /** Exact intersection {@code a ∩ b}, returning {@code null} when disjoint. */
    public static IntBounds meet(IntBounds a, IntBounds b) {
        if (a == null || b == null || a.max < b.min || b.max < a.min) {
            return null;
        }
        if (a.intervals == null && b.intervals == null) {
            return canonicalSingle(
                    /* min= */ Math.max(a.min, b.min), /* max= */ Math.min(a.max, b.max));
        }
        int ka = a.intervalCount();
        int kb = b.intervalCount();
        long[] out = new long[(ka + kb) * 2];
        int n = 0;
        int i = 0;
        int j = 0;
        while (i < ka && j < kb) {
            long aLo = a.intervalMin(i);
            long aHi = a.intervalMax(i);
            long bLo = b.intervalMin(j);
            long bHi = b.intervalMax(j);
            long lo = Math.max(aLo, bLo);
            long hi = Math.min(aHi, bHi);
            if (lo <= hi) {
                out[n * 2] = lo;
                out[n * 2 + 1] = hi;
                n++;
            }
            if (aHi < bHi) {
                i++;
            } else {
                j++;
            }
        }
        return fromSortedDisjoint(out, n);
    }

    /**
     * Threshold widening {@code prev ∇ next} for structured loop fixpoints ({@code BIP047-D20}):
     * widens unstable outer endpoints along {@code {kindMin, -1, 0, 1, kindMax}} and retains only
     * gaps of {@code prev} that are completely disjoint from {@code next}, guaranteeing fast,
     * strictly monotone convergence in O(1) iterations.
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
        if (prev.intervals == null) {
            return canonicalSingle(newMin, newMax);
        }
        IntBounds res = canonicalSingle(newMin, newMax);
        int kPrev = prev.intervalCount();
        for (int i = 0; i < kPrev - 1; i++) {
            long gLo = prev.intervalMax(i) + 1L;
            long gHi = prev.intervalMin(i + 1) - 1L;
            if (!next.intersectsRange(gLo, gHi)) {
                res = res.excludingRange(gLo, gHi);
            }
        }
        return res;
    }

    boolean intersectsRange(long lo, long hi) {
        if (lo > hi || hi < min || lo > max) {
            return false;
        }
        if (intervals == null) {
            return true;
        }
        int l = 0;
        int r = (intervals.length >>> 1) - 1;
        while (l <= r) {
            int mid = (l + r) >>> 1;
            long iLo = intervals[mid * 2];
            long iHi = intervals[mid * 2 + 1];
            if (hi < iLo) {
                r = mid - 1;
            } else if (lo > iHi) {
                l = mid + 1;
            } else {
                return true;
            }
        }
        return false;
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
        return IntBoundsArithmetic.wrap(value, kind);
    }

    public static boolean mulCannotOverflow(IntBounds a, IntBounds b, PrimitiveKind outKind) {
        return IntBoundsArithmetic.mulCannotOverflow(a, b, outKind);
    }

    public static IntBounds add(IntBounds a, IntBounds b, PrimitiveKind outKind) {
        return IntBoundsArithmetic.add(a, b, outKind);
    }

    public static IntBounds sub(IntBounds a, IntBounds b, PrimitiveKind outKind) {
        return IntBoundsArithmetic.sub(a, b, outKind);
    }

    public static IntBounds negate(IntBounds a, PrimitiveKind outKind) {
        return IntBoundsArithmetic.negate(a, outKind);
    }

    public static IntBounds abs(IntBounds a, PrimitiveKind outKind) {
        return IntBoundsArithmetic.abs(a, outKind);
    }

    public static IntBounds mul(IntBounds a, IntBounds b, PrimitiveKind outKind) {
        return IntBoundsArithmetic.mul(a, b, outKind);
    }

    public static IntBounds floorDiv(IntBounds a, IntBounds b, PrimitiveKind outKind) {
        return IntBoundsArithmetic.floorDiv(a, b, outKind);
    }

    public static IntBounds floorMod(IntBounds a, IntBounds b, PrimitiveKind outKind) {
        return IntBoundsArithmetic.floorMod(a, b, outKind);
    }

    public static IntBounds convert(IntBounds a, PrimitiveKind from, PrimitiveKind to) {
        return IntBoundsArithmetic.convert(a, from, to);
    }

    public static IntBounds bitNot(IntBounds a, PrimitiveKind outKind) {
        return IntBoundsArithmetic.bitNot(a, outKind);
    }

    public static IntBounds bitAnd(IntBounds a, IntBounds b, PrimitiveKind outKind) {
        return IntBoundsArithmetic.bitAnd(a, b, outKind);
    }

    public static IntBounds bitOr(IntBounds a, IntBounds b, PrimitiveKind outKind) {
        return IntBoundsArithmetic.bitOr(a, b, outKind);
    }

    public static IntBounds bitXor(IntBounds a, IntBounds b, PrimitiveKind outKind) {
        return IntBoundsArithmetic.bitXor(a, b, outKind);
    }

    public static IntBounds shl(IntBounds a, IntBounds b, PrimitiveKind outKind) {
        return IntBoundsArithmetic.shl(a, b, outKind);
    }

    public static IntBounds shr(IntBounds a, IntBounds b, PrimitiveKind outKind) {
        return IntBoundsArithmetic.shr(a, b, outKind);
    }

    public static IntBounds ushr(IntBounds a, IntBounds b, PrimitiveKind outKind) {
        return IntBoundsArithmetic.ushr(a, b, outKind);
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
     * element bounds) per {@code BIP047-D4} and {@code BIP047-D18}.
     *
     * <p>Returns {@code null} iff the range is statically guaranteed empty (or {@code step <= 0}).
     */
    public static IntBounds forDiscreteRange(
            IntBounds lo, IntBounds hi, boolean inclusive, IntBounds step, PrimitiveKind elemKind) {
        return IntBoundsArithmetic.forDiscreteRange(lo, hi, inclusive, step, elemKind);
    }

    // ---------------------------------------------------------------- surface formatting
    // (BIP047-D9)

    /**
     * Canonical Babble surface keyword for a discrete integral or character {@link PrimitiveKind}.
     */
    public static String surfaceKindName(PrimitiveKind kind) {
        return switch (kind) {
            case BYTE -> "byte";
            case SHORT -> "short";
            case CHAR -> "char";
            case INT -> "int";
            case LONG -> "long";
            default -> throw new IllegalArgumentException("Not a discrete integral kind: " + kind);
        };
    }

    /** Formats a single scalar bound constant as a valid Babble {@code constScalarLit}. */
    public static String formatBoundValue(long v, PrimitiveKind kind) {
        if (kind == PrimitiveKind.CHAR) {
            return switch ((int) v) {
                case '\0' -> "'\\0'";
                case '\b' -> "'\\b'";
                case '\t' -> "'\\t'";
                case '\n' -> "'\\n'";
                case '\f' -> "'\\f'";
                case '\r' -> "'\\r'";
                case '\'' -> "'\\''";
                case '\\' -> "'\\\\'";
                default -> {
                    if (v >= 32L && v <= 126L) {
                        yield "'" + (char) v + "'";
                    }
                    yield String.format(java.util.Locale.ROOT, "'\\u%04x'", v & 0xFFFFL);
                }
            };
        }
        if (kind == PrimitiveKind.LONG && (v < Integer.MIN_VALUE || v > Integer.MAX_VALUE)) {
            return Long.toString(v) + "L";
        }
        return Long.toString(v);
    }

    /**
     * Formats {@code this} as canonical, round-trippable Babble surface syntax for {@code kind}
     * (e.g. {@code int(> 0)}, {@code int(!= 0)}, {@code int(0..100)}, {@code int(> 0, != 5)},
     * {@code int(!= 0..100)}, {@code char('a'..'z')}; {@code BIP047-D9}).
     */
    public String formatSurface(PrimitiveKind kind) {
        String name = surfaceKindName(kind);
        if (isFull(kind)) {
            return name;
        }
        long kMin = minValue(kind);
        long kMax = maxValue(kind);
        StringBuilder sb = new StringBuilder(name).append('(');
        boolean hasClause = false;
        if (min > kMin || max < kMax) {
            appendHullClause(sb, min, max, kMin, kMax, kind);
            hasClause = true;
        }
        int k = intervalCount();
        for (int i = 0; i < k - 1; i++) {
            if (hasClause) {
                sb.append(", ");
            }
            long gapLo = intervalMax(i) + 1L;
            long gapHi = intervalMin(i + 1) - 1L;
            sb.append("!= ").append(formatBoundValue(gapLo, kind));
            if (gapLo < gapHi) {
                sb.append("..").append(formatBoundValue(gapHi, kind));
            }
            hasClause = true;
        }
        return sb.append(')').toString();
    }

    private static void appendHullClause(
            StringBuilder sb, long lo, long hi, long kMin, long kMax, PrimitiveKind kind) {
        if (lo == hi) {
            sb.append("== ").append(formatBoundValue(lo, kind));
            return;
        }
        if (lo == kMin) {
            if (kind != PrimitiveKind.CHAR && hi == -1L) {
                sb.append("< 0");
            } else {
                sb.append("<= ").append(formatBoundValue(hi, kind));
            }
            return;
        }
        if (hi == kMax) {
            if (kind != PrimitiveKind.CHAR && lo == 1L) {
                sb.append("> 0");
            } else {
                sb.append(">= ").append(formatBoundValue(lo, kind));
            }
            return;
        }
        sb.append(formatBoundValue(lo, kind)).append("..").append(formatBoundValue(hi, kind));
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
        return min == other.min && max == other.max && Arrays.equals(intervals, other.intervals);
    }

    @Override
    public int hashCode() {
        int h = Long.hashCode(min);
        h = 31 * h + Long.hashCode(max);
        h = 31 * h + Arrays.hashCode(intervals);
        return h;
    }

    @Override
    public String toString() {
        if (intervals == null) {
            return "[" + min + ".." + max + "]";
        }
        StringBuilder sb = new StringBuilder();
        int k = intervals.length >>> 1;
        for (int i = 0; i < k; i++) {
            if (i > 0) {
                sb.append(" | ");
            }
            long lo = intervals[i * 2];
            long hi = intervals[i * 2 + 1];
            if (lo == hi) {
                sb.append('[').append(lo).append(']');
            } else {
                sb.append('[').append(lo).append("..").append(hi).append(']');
            }
        }
        return sb.toString();
    }
}
