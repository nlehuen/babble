package org.babblelang.analysis.model;

import java.math.BigInteger;

/**
 * Package-private wraparound-sound arithmetic and range-literal transfer functions for {@link
 * IntBounds} ({@code BIP047-D3}, {@code BIP047-D4}, {@code BIP047-D20}).
 */
final class IntBoundsArithmetic {
    private static final BigInteger TWO_POW_8 = BigInteger.ONE.shiftLeft(8);
    private static final BigInteger TWO_POW_16 = BigInteger.ONE.shiftLeft(16);
    private static final BigInteger TWO_POW_32 = BigInteger.ONE.shiftLeft(32);
    private static final BigInteger TWO_POW_64 = BigInteger.ONE.shiftLeft(64);

    private IntBoundsArithmetic() {}

    static long wrap(long value, PrimitiveKind kind) {
        return switch (kind) {
            case BYTE -> (long) (byte) value;
            case SHORT -> (long) (short) value;
            case CHAR -> (long) (char) value;
            case INT -> (long) (int) value;
            case LONG -> value;
            default -> throw new IllegalArgumentException("Not a discrete integral kind: " + kind);
        };
    }

    private static long wrapBig(BigInteger value, PrimitiveKind kind) {
        return wrap(value.longValue(), kind);
    }

    private static BigInteger ringSize(PrimitiveKind kind) {
        return switch (kind) {
            case BYTE -> TWO_POW_8;
            case SHORT, CHAR -> TWO_POW_16;
            case INT -> TWO_POW_32;
            case LONG -> TWO_POW_64;
            default -> throw new IllegalArgumentException("Not a discrete integral kind: " + kind);
        };
    }

    private static boolean fitsIn(IntBounds b, PrimitiveKind kind) {
        return b.min() >= IntBounds.minValue(kind) && b.max() <= IntBounds.maxValue(kind);
    }

    /** True iff {@code a * b} can never overflow {@code outKind} ({@code INT} or {@code LONG}). */
    static boolean mulCannotOverflow(IntBounds a, IntBounds b, PrimitiveKind outKind) {
        if (a == null
                || b == null
                || (outKind != PrimitiveKind.INT && outKind != PrimitiveKind.LONG)) {
            return false;
        }
        BigInteger kMin = BigInteger.valueOf(IntBounds.minValue(outKind));
        BigInteger kMax = BigInteger.valueOf(IntBounds.maxValue(outKind));
        BigInteger[] corners = {
            BigInteger.valueOf(a.min()).multiply(BigInteger.valueOf(b.min())),
            BigInteger.valueOf(a.min()).multiply(BigInteger.valueOf(b.max())),
            BigInteger.valueOf(a.max()).multiply(BigInteger.valueOf(b.min())),
            BigInteger.valueOf(a.max()).multiply(BigInteger.valueOf(b.max()))
        };
        for (BigInteger p : corners) {
            if (p.compareTo(kMin) < 0 || p.compareTo(kMax) > 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * Appends the exact wrapped image of the mathematical closed interval {@code [lo, hi]} under
     * {@code outKind}'s modular wraparound into {@code buf} (emitting 1 or 2 intervals), returning
     * the updated pair count.
     */
    private static int appendWrappedRange(
            BigInteger lo, BigInteger hi, PrimitiveKind outKind, long[] buf, int count) {
        long kMin = IntBounds.minValue(outKind);
        long kMax = IntBounds.maxValue(outKind);
        BigInteger span = hi.subtract(lo).add(BigInteger.ONE);
        if (span.compareTo(ringSize(outKind)) >= 0) {
            buf[count * 2] = kMin;
            buf[count * 2 + 1] = kMax;
            return count + 1;
        }
        long wLo = wrapBig(lo, outKind);
        long wHi = wrapBig(hi, outKind);
        if (wLo <= wHi) {
            buf[count * 2] = wLo;
            buf[count * 2 + 1] = wHi;
            return count + 1;
        }
        // Single wrap across kMax -> kMin boundary splits into [kMin, wHi] U [wLo, kMax].
        buf[count * 2] = kMin;
        buf[count * 2 + 1] = wHi;
        buf[(count + 1) * 2] = wLo;
        buf[(count + 1) * 2 + 1] = kMax;
        return count + 2;
    }

    /** Fast {@code long}-only wrapped range for exact {@code [lo, hi]} (when no long overflow). */
    private static int appendWrappedLongRange(
            long lo, long hi, PrimitiveKind outKind, long[] buf, int count) {
        long kMin = IntBounds.minValue(outKind);
        long kMax = IntBounds.maxValue(outKind);
        if (lo >= kMin && hi <= kMax) {
            buf[count * 2] = lo;
            buf[count * 2 + 1] = hi;
            return count + 1;
        }
        return appendWrappedRange(
                BigInteger.valueOf(lo), BigInteger.valueOf(hi), outKind, buf, count);
    }

    static IntBounds add(IntBounds a, IntBounds b, PrimitiveKind outKind) {
        if (a == null || b == null) {
            return null;
        }
        int ka = a.intervalCount();
        int kb = b.intervalCount();
        if (ka * kb > IntBounds.MAX_PAIRWISE_PRODUCTS) {
            long[] buf = new long[4];
            int n =
                    appendWrappedRange(
                            BigInteger.valueOf(a.min()).add(BigInteger.valueOf(b.min())),
                            BigInteger.valueOf(a.max()).add(BigInteger.valueOf(b.max())),
                            outKind,
                            buf,
                            0);
            return IntBounds.fromUnsortedPairs(buf, n);
        }
        long[] buf = new long[ka * kb * 4];
        int n = 0;
        for (int i = 0; i < ka; i++) {
            long aLo = a.intervalMin(i);
            long aHi = a.intervalMax(i);
            for (int j = 0; j < kb; j++) {
                long bLo = b.intervalMin(j);
                long bHi = b.intervalMax(j);
                n = appendSumWrapped(aLo, aHi, bLo, bHi, outKind, buf, n);
            }
        }
        return IntBounds.fromUnsortedPairs(buf, n);
    }

    private static int appendSumWrapped(
            long aLo, long aHi, long bLo, long bHi, PrimitiveKind outKind, long[] buf, int count) {
        if (outKind != PrimitiveKind.LONG) {
            try {
                long lo = Math.addExact(aLo, bLo);
                long hi = Math.addExact(aHi, bHi);
                return appendWrappedLongRange(lo, hi, outKind, buf, count);
            } catch (ArithmeticException ignored) {
                // Fall through to BigInteger.
            }
        }
        return appendWrappedRange(
                BigInteger.valueOf(aLo).add(BigInteger.valueOf(bLo)),
                BigInteger.valueOf(aHi).add(BigInteger.valueOf(bHi)),
                outKind,
                buf,
                count);
    }

    static IntBounds sub(IntBounds a, IntBounds b, PrimitiveKind outKind) {
        if (a == null || b == null) {
            return null;
        }
        int ka = a.intervalCount();
        int kb = b.intervalCount();
        if (ka * kb > IntBounds.MAX_PAIRWISE_PRODUCTS) {
            long[] buf = new long[4];
            int n =
                    appendWrappedRange(
                            BigInteger.valueOf(a.min()).subtract(BigInteger.valueOf(b.max())),
                            BigInteger.valueOf(a.max()).subtract(BigInteger.valueOf(b.min())),
                            outKind,
                            buf,
                            0);
            return IntBounds.fromUnsortedPairs(buf, n);
        }
        long[] buf = new long[ka * kb * 4];
        int n = 0;
        for (int i = 0; i < ka; i++) {
            long aLo = a.intervalMin(i);
            long aHi = a.intervalMax(i);
            for (int j = 0; j < kb; j++) {
                long bLo = b.intervalMin(j);
                long bHi = b.intervalMax(j);
                n = appendDiffWrapped(aLo, aHi, bLo, bHi, outKind, buf, n);
            }
        }
        return IntBounds.fromUnsortedPairs(buf, n);
    }

    private static int appendDiffWrapped(
            long aLo, long aHi, long bLo, long bHi, PrimitiveKind outKind, long[] buf, int count) {
        if (outKind != PrimitiveKind.LONG) {
            try {
                long lo = Math.subtractExact(aLo, bHi);
                long hi = Math.subtractExact(aHi, bLo);
                return appendWrappedLongRange(lo, hi, outKind, buf, count);
            } catch (ArithmeticException ignored) {
                // Fall through to BigInteger.
            }
        }
        return appendWrappedRange(
                BigInteger.valueOf(aLo).subtract(BigInteger.valueOf(bHi)),
                BigInteger.valueOf(aHi).subtract(BigInteger.valueOf(bLo)),
                outKind,
                buf,
                count);
    }

    static IntBounds negate(IntBounds a, PrimitiveKind outKind) {
        if (a == null) {
            return null;
        }
        int ka = a.intervalCount();
        long[] buf = new long[ka * 4];
        int n = 0;
        for (int i = 0; i < ka; i++) {
            long aLo = a.intervalMin(i);
            long aHi = a.intervalMax(i);
            n =
                    appendWrappedRange(
                            BigInteger.valueOf(aHi).negate(),
                            BigInteger.valueOf(aLo).negate(),
                            outKind,
                            buf,
                            n);
        }
        return IntBounds.fromUnsortedPairs(buf, n);
    }

    /**
     * Exact per-interval transfer function for {@link Math#abs} on {@code INT} / {@code LONG},
     * preserving {@code Math.abs(MIN_VALUE) == MIN_VALUE}.
     */
    static IntBounds abs(IntBounds a, PrimitiveKind outKind) {
        if (a == null) {
            return null;
        }
        if (!fitsIn(a, outKind)) {
            a = convert(a, outKind, outKind);
        }
        long kMin = IntBounds.minValue(outKind);
        long kMax = IntBounds.maxValue(outKind);
        int ka = a.intervalCount();
        long[] buf = new long[ka * 4];
        int n = 0;
        for (int i = 0; i < ka; i++) {
            long lo = a.intervalMin(i);
            long hi = a.intervalMax(i);
            if (lo >= 0L) {
                buf[n * 2] = lo;
                buf[n * 2 + 1] = hi;
                n++;
            } else if (hi <= 0L) {
                if (lo > kMin) {
                    buf[n * 2] = -hi;
                    buf[n * 2 + 1] = -lo;
                    n++;
                } else {
                    buf[n * 2] = kMin;
                    buf[n * 2 + 1] = kMin;
                    n++;
                    if (hi > kMin) {
                        buf[n * 2] = -hi;
                        buf[n * 2 + 1] = kMax;
                        n++;
                    }
                }
            } else {
                if (lo > kMin) {
                    buf[n * 2] = 0L;
                    buf[n * 2 + 1] = Math.max(-lo, hi);
                    n++;
                } else {
                    buf[n * 2] = kMin;
                    buf[n * 2 + 1] = kMin;
                    n++;
                    buf[n * 2] = 0L;
                    buf[n * 2 + 1] = kMax;
                    n++;
                }
            }
        }
        return IntBounds.fromUnsortedPairs(buf, n);
    }

    static IntBounds mul(IntBounds a, IntBounds b, PrimitiveKind outKind) {
        if (a == null || b == null) {
            return null;
        }
        if ((a.isConstant() && a.min() == 0L) || (b.isConstant() && b.min() == 0L)) {
            return IntBounds.exact(0L);
        }
        long kMin = IntBounds.minValue(outKind);
        long kMax = IntBounds.maxValue(outKind);
        BigInteger bkMin = BigInteger.valueOf(kMin);
        BigInteger bkMax = BigInteger.valueOf(kMax);
        int ka = a.intervalCount();
        int kb = b.intervalCount();
        IntBounds res;
        if (ka * kb > IntBounds.MAX_PAIRWISE_PRODUCTS) {
            res = mulPair(a.min(), a.max(), b.min(), b.max(), outKind, bkMin, bkMax);
            if (res.contains(0L)
                    && mulCannotOverflow(a, b, outKind)
                    && a.isNonZero()
                    && b.isNonZero()) {
                res = res.excluding(0L);
            }
        } else {
            long[] buf = new long[ka * kb * 2];
            int n = 0;
            for (int i = 0; i < ka; i++) {
                long aLo = a.intervalMin(i);
                long aHi = a.intervalMax(i);
                for (int j = 0; j < kb; j++) {
                    long bLo = b.intervalMin(j);
                    long bHi = b.intervalMax(j);
                    if (aLo == aHi && bLo == bHi) {
                        long v = wrap(aLo * bLo, outKind);
                        buf[n * 2] = v;
                        buf[n * 2 + 1] = v;
                        n++;
                    } else {
                        BigInteger p0 = BigInteger.valueOf(aLo).multiply(BigInteger.valueOf(bLo));
                        BigInteger p1 = BigInteger.valueOf(aLo).multiply(BigInteger.valueOf(bHi));
                        BigInteger p2 = BigInteger.valueOf(aHi).multiply(BigInteger.valueOf(bLo));
                        BigInteger p3 = BigInteger.valueOf(aHi).multiply(BigInteger.valueOf(bHi));
                        BigInteger minP = p0.min(p1).min(p2).min(p3);
                        BigInteger maxP = p0.max(p1).max(p2).max(p3);
                        if (minP.compareTo(bkMin) >= 0 && maxP.compareTo(bkMax) <= 0) {
                            buf[n * 2] = minP.longValue();
                            buf[n * 2 + 1] = maxP.longValue();
                        } else {
                            buf[n * 2] = kMin;
                            buf[n * 2 + 1] = kMax;
                        }
                        n++;
                    }
                }
            }
            res = IntBounds.fromUnsortedPairs(buf, n);
        }
        // Modular bijection hole preservation for odd constant multiplication (BIP047-D3, D20).
        if (b.isConstant() && fitsIn(a, outKind)) {
            res = applyOddMulBijection(res, a, b.min(), outKind);
        } else if (a.isConstant() && fitsIn(b, outKind)) {
            res = applyOddMulBijection(res, b, a.min(), outKind);
        }
        return res;
    }

    private static IntBounds mulPair(
            long aLo,
            long aHi,
            long bLo,
            long bHi,
            PrimitiveKind outKind,
            BigInteger bkMin,
            BigInteger bkMax) {
        BigInteger p0 = BigInteger.valueOf(aLo).multiply(BigInteger.valueOf(bLo));
        BigInteger p1 = BigInteger.valueOf(aLo).multiply(BigInteger.valueOf(bHi));
        BigInteger p2 = BigInteger.valueOf(aHi).multiply(BigInteger.valueOf(bLo));
        BigInteger p3 = BigInteger.valueOf(aHi).multiply(BigInteger.valueOf(bHi));
        BigInteger minP = p0.min(p1).min(p2).min(p3);
        BigInteger maxP = p0.max(p1).max(p2).max(p3);
        if (minP.compareTo(bkMin) >= 0 && maxP.compareTo(bkMax) <= 0) {
            return IntBounds.canonicalSingle(minP.longValue(), maxP.longValue());
        }
        return IntBounds.full(outKind);
    }

    private static IntBounds applyOddMulBijection(
            IntBounds res, IntBounds src, long c, PrimitiveKind outKind) {
        if ((c & 1L) == 0L) {
            return res;
        }
        if (src.isNonZero() && res.contains(0L)) {
            res = res.excluding(0L);
        }
        // Preserve singleton-gap holes via x |-> wrap(x * c, outKind).
        int k = src.intervalCount();
        for (int i = 0; i < k - 1; i++) {
            long u = src.intervalMax(i);
            long nextL = src.intervalMin(i + 1);
            if (u < Long.MAX_VALUE - 1L && nextL == u + 2L) {
                long h = u + 1L;
                long mapped = wrap(h * c, outKind);
                if (res.contains(mapped)) {
                    res = res.excluding(mapped);
                }
            }
        }
        return res;
    }

    /**
     * Sound transfer function for Babble floored division ({@code //}, matching {@link
     * Math#floorDiv}). Returns {@code null} iff {@code b} is strictly {@code [0, 0]} (guaranteed
     * {@code ArithmeticException}).
     */
    static IntBounds floorDiv(IntBounds a, IntBounds b, PrimitiveKind outKind) {
        if (a == null || b == null) {
            return null;
        }
        IntBounds nz = b.excluding(0L);
        if (nz == null) {
            return null;
        }
        if (nz.isConstant()) {
            if (nz.min() == 1L && fitsIn(a, outKind)) {
                return a;
            }
            if (nz.min() == -1L && fitsIn(a, outKind)) {
                return negate(a, outKind);
            }
        }
        long kMin = IntBounds.minValue(outKind);
        long kMax = IntBounds.maxValue(outKind);
        int ka = a.intervalCount();
        int kb = nz.intervalCount();
        if (ka * kb > IntBounds.MAX_PAIRWISE_PRODUCTS) {
            IntBounds bPos = IntBounds.meet(nz, IntBounds.of(1L, kMax));
            IntBounds bNeg = IntBounds.meet(nz, IntBounds.of(kMin, -1L));
            IntBounds res = null;
            if (bPos != null) {
                res = floorDivSinglePos(a.min(), a.max(), bPos.min(), bPos.max(), outKind);
            }
            if (bNeg != null) {
                res =
                        IntBounds.join(
                                res,
                                floorDivSingleNeg(
                                        a.min(), a.max(), bNeg.min(), bNeg.max(), kMin, outKind));
            }
            return res;
        }
        // Because 0L was stripped from nz, every interval of nz is strictly positive or negative.
        long[] buf = new long[ka * kb * 2];
        int n = 0;
        for (int i = 0; i < ka; i++) {
            long aLo = a.intervalMin(i);
            long aHi = a.intervalMax(i);
            for (int j = 0; j < kb; j++) {
                long bLo = nz.intervalMin(j);
                long bHi = nz.intervalMax(j);
                if (bLo >= 1L) {
                    long q0 = floorDivVal(aLo, bLo, outKind);
                    long q1 = floorDivVal(aLo, bHi, outKind);
                    long q2 = floorDivVal(aHi, bLo, outKind);
                    long q3 = floorDivVal(aHi, bHi, outKind);
                    buf[n * 2] = Math.min(Math.min(q0, q1), Math.min(q2, q3));
                    buf[n * 2 + 1] = Math.max(Math.max(q0, q1), Math.max(q2, q3));
                    n++;
                } else {
                    IntBounds neg = floorDivSingleNeg(aLo, aHi, bLo, bHi, kMin, outKind);
                    buf[n * 2] = neg.min();
                    buf[n * 2 + 1] = neg.max();
                    n++;
                }
            }
        }
        return IntBounds.fromUnsortedPairs(buf, n);
    }

    private static IntBounds floorDivSinglePos(
            long aLo, long aHi, long bLo, long bHi, PrimitiveKind outKind) {
        long q0 = floorDivVal(aLo, bLo, outKind);
        long q1 = floorDivVal(aLo, bHi, outKind);
        long q2 = floorDivVal(aHi, bLo, outKind);
        long q3 = floorDivVal(aHi, bHi, outKind);
        return IntBounds.canonicalSingle(
                Math.min(Math.min(q0, q1), Math.min(q2, q3)),
                Math.max(Math.max(q0, q1), Math.max(q2, q3)));
    }

    private static IntBounds floorDivSingleNeg(
            long aLo, long aHi, long bLo, long bHi, long kMin, PrimitiveKind outKind) {
        long lo = Long.MAX_VALUE;
        long hi = Long.MIN_VALUE;
        long[] aPts =
                (aLo == kMin && aHi > kMin)
                        ? new long[] {aLo, kMin + 1L, aHi}
                        : new long[] {aLo, aHi};
        long[] bPts =
                (bHi == -1L && bLo < -1L) ? new long[] {bLo, -2L, -1L} : new long[] {bLo, bHi};
        for (long av : aPts) {
            for (long bv : bPts) {
                long q = floorDivVal(av, bv, outKind);
                if (q < lo) lo = q;
                if (q > hi) hi = q;
            }
        }
        return IntBounds.canonicalSingle(lo, hi);
    }

    private static long floorDivVal(long a, long b, PrimitiveKind outKind) {
        if (outKind == PrimitiveKind.INT) {
            return Math.floorDiv((int) a, (int) b);
        }
        return Math.floorDiv(a, b);
    }

    private static long floorModVal(long a, long b, PrimitiveKind outKind) {
        if (outKind == PrimitiveKind.INT) {
            return Math.floorMod((int) a, (int) b);
        }
        return Math.floorMod(a, b);
    }

    /**
     * Sound transfer function for Babble floored modulo ({@code mod}, matching {@link
     * Math#floorMod}). Returns {@code null} iff {@code b} is strictly {@code [0, 0]} (guaranteed
     * {@code ArithmeticException}).
     */
    static IntBounds floorMod(IntBounds a, IntBounds b, PrimitiveKind outKind) {
        if (a == null || b == null) {
            return null;
        }
        IntBounds nz = b.excluding(0L);
        if (nz == null) {
            return null;
        }
        if (nz.isConstant() && (nz.min() == 1L || nz.min() == -1L)) {
            return IntBounds.exact(0L);
        }
        long kMin = IntBounds.minValue(outKind);
        long kMax = IntBounds.maxValue(outKind);
        int ka = a.intervalCount();
        int kb = nz.intervalCount();
        if (ka * kb > IntBounds.MAX_PAIRWISE_PRODUCTS) {
            long[] buf = new long[8];
            int n = 0;
            IntBounds bPos = IntBounds.meet(nz, IntBounds.of(1L, kMax));
            if (bPos != null) {
                n =
                        appendFloorModPair(
                                a.min(), a.max(), bPos.min(), bPos.max(), a, outKind, buf, n);
            }
            IntBounds bNeg = IntBounds.meet(nz, IntBounds.of(kMin, -1L));
            if (bNeg != null) {
                n =
                        appendFloorModPair(
                                a.min(), a.max(), bNeg.min(), bNeg.max(), a, outKind, buf, n);
            }
            return IntBounds.fromUnsortedPairs(buf, n);
        }
        long[] buf = new long[ka * kb * 4];
        int n = 0;
        for (int i = 0; i < ka; i++) {
            long aLo = a.intervalMin(i);
            long aHi = a.intervalMax(i);
            for (int j = 0; j < kb; j++) {
                n =
                        appendFloorModPair(
                                aLo, aHi, nz.intervalMin(j), nz.intervalMax(j), a, outKind, buf, n);
            }
        }
        return IntBounds.fromUnsortedPairs(buf, n);
    }

    private static int appendFloorModPair(
            long aLo,
            long aHi,
            long bLo,
            long bHi,
            IntBounds aFull,
            PrimitiveKind outKind,
            long[] buf,
            int n) {
        if (aLo == aHi && bLo == bHi) {
            long r = floorModVal(aLo, bLo, outKind);
            buf[n * 2] = r;
            buf[n * 2 + 1] = r;
            return n + 1;
        }
        if (bLo >= 1L) {
            if (aLo >= 0L && aHi < bLo) {
                buf[n * 2] = aLo;
                buf[n * 2 + 1] = aHi;
                return n + 1;
            }
            if (bLo == bHi && fitsIn(aFull, outKind)) {
                long m = bLo;
                long qLo = floorDivVal(aLo, m, outKind);
                long qHi = floorDivVal(aHi, m, outKind);
                if (qLo == qHi) {
                    buf[n * 2] = floorModVal(aLo, m, outKind);
                    buf[n * 2 + 1] = floorModVal(aHi, m, outKind);
                    return n + 1;
                }
                if (qLo < Long.MAX_VALUE && qHi == qLo + 1L) {
                    long rLo = floorModVal(aLo, m, outKind);
                    long rHi = floorModVal(aHi, m, outKind);
                    buf[n * 2] = 0L;
                    buf[n * 2 + 1] = rHi;
                    buf[(n + 1) * 2] = rLo;
                    buf[(n + 1) * 2 + 1] = m - 1L;
                    return n + 2;
                }
                buf[n * 2] = 0L;
                buf[n * 2 + 1] = m - 1L;
                return n + 1;
            }
            buf[n * 2] = 0L;
            buf[n * 2 + 1] = aLo >= 0L ? Math.min(aHi, bHi - 1L) : bHi - 1L;
            return n + 1;
        }
        if (aHi <= 0L && aLo > bHi) {
            buf[n * 2] = aLo;
            buf[n * 2 + 1] = aHi;
            return n + 1;
        }
        buf[n * 2] = aHi <= 0L ? Math.max(aLo, bLo + 1L) : bLo + 1L;
        buf[n * 2 + 1] = 0L;
        return n + 1;
    }

    /** Sound conversion transfer function between discrete integral kinds. */
    static IntBounds convert(IntBounds a, PrimitiveKind from, PrimitiveKind to) {
        if (a == null || !IntBounds.isDiscreteIntegral(to)) {
            return null;
        }
        long kMin = IntBounds.minValue(to);
        long kMax = IntBounds.maxValue(to);
        if (a.min() >= kMin && a.max() <= kMax) {
            return a;
        }
        int ka = a.intervalCount();
        long[] buf = new long[ka * 4];
        int n = 0;
        for (int i = 0; i < ka; i++) {
            n = appendWrappedLongRange(a.intervalMin(i), a.intervalMax(i), to, buf, n);
        }
        return IntBounds.fromUnsortedPairs(buf, n);
    }

    /**
     * Derives the element {@link IntBounds} of a discrete {@code BIP031} range ({@code lo..hi},
     * {@code lo..<hi}, optionally stepped by {@code step > 0}; {@code .reversed()} has identical
     * element bounds) per {@code BIP047-D4} and {@code BIP047-D18}.
     */
    static IntBounds forDiscreteRange(
            IntBounds lo, IntBounds hi, boolean inclusive, IntBounds step, PrimitiveKind elemKind) {
        if (lo == null || hi == null || !IntBounds.isDiscreteIntegral(elemKind)) {
            return null;
        }
        long kMin = IntBounds.minValue(elemKind);
        long effHiMax;
        if (inclusive) {
            effHiMax = hi.max();
        } else {
            if (hi.max() <= kMin) {
                return null;
            }
            effHiMax = hi.max() - 1L;
        }
        if (lo.min() > effHiMax) {
            return null;
        }
        if (step == null || (step.isConstant() && step.min() == 1L)) {
            return IntBounds.of(lo.min(), effHiMax);
        }
        IntBounds posStep = IntBounds.meet(step, IntBounds.of(1L, Long.MAX_VALUE));
        if (posStep == null) {
            return null;
        }
        // Case 3a: exact constant lo, hi, and positive step.
        if (lo.isConstant() && hi.isConstant() && posStep.isConstant()) {
            long a = lo.min();
            long s = posStep.min();
            long last = lastDiscreteElement(a, effHiMax, s);
            if (last < a) {
                return null;
            }
            if (s == 1L || last == a) {
                return IntBounds.of(a, last);
            }
            // Exact small-cardinality discrete set when yielded count <= MAX_INTERVALS (16).
            BigInteger span = BigInteger.valueOf(last).subtract(BigInteger.valueOf(a));
            BigInteger elemCount = span.divide(BigInteger.valueOf(s)).add(BigInteger.ONE);
            if (elemCount.compareTo(BigInteger.valueOf(IntBounds.MAX_INTERVALS)) <= 0) {
                int count = elemCount.intValue();
                long[] pairs = new long[count * 2];
                long cur = a;
                for (int i = 0; i < count; i++) {
                    pairs[i * 2] = cur;
                    pairs[i * 2 + 1] = cur;
                    if (i + 1 < count) {
                        cur += s;
                    }
                }
                return IntBounds.fromSortedDisjoint(pairs, count);
            }
            // Larger cardinality: keep tightened [a, last] + zero-congruence hole rule.
            if (a < 0L && last > 0L && zeroNotInProgression(a, s)) {
                return IntBounds.of(a, last, 0L);
            }
            return IntBounds.of(a, last);
        }
        // Case 3b: constant lo and constant step >= 2 -> zero-congruence hole rule.
        if (lo.isConstant() && posStep.isConstant() && posStep.min() >= 2L) {
            long a = lo.min();
            long s = posStep.min();
            if (a < 0L && effHiMax > 0L && zeroNotInProgression(a, s)) {
                return IntBounds.of(a, effHiMax, 0L);
            }
        }
        // Case 3c: general non-constant bounds/step.
        return IntBounds.of(lo.min(), effHiMax);
    }

    private static long lastDiscreteElement(long start, long effEnd, long step) {
        long udiff = effEnd - start;
        return effEnd - Long.remainderUnsigned(udiff, step);
    }

    /** True iff {@code 0} is not of the form {@code start + j * step} for any {@code j >= 0}. */
    private static boolean zeroNotInProgression(long start, long step) {
        // start < 0 and step > 0: distance from start to 0 is unsigned (-start).
        return Long.remainderUnsigned(-start, step) != 0L;
    }

    // ---------------------------------------------------------------- bitwise transfer ops

    static IntBounds bitNot(IntBounds a, PrimitiveKind outKind) {
        if (a == null) {
            return null;
        }
        if (!fitsIn(a, outKind)) {
            a = convert(a, outKind, outKind);
        }
        int ka = a.intervalCount();
        long[] buf = new long[ka * 2];
        for (int i = 0; i < ka; i++) {
            long lo = a.intervalMin(i);
            long hi = a.intervalMax(i);
            long nLo = wrap(~hi, outKind);
            long nHi = wrap(~lo, outKind);
            buf[i * 2] = Math.min(nLo, nHi);
            buf[i * 2 + 1] = Math.max(nLo, nHi);
        }
        return IntBounds.fromUnsortedPairs(buf, ka);
    }

    static IntBounds bitAnd(IntBounds a, IntBounds b, PrimitiveKind outKind) {
        if (a == null || b == null) {
            return null;
        }
        if (a.isConstant() && b.isConstant()) {
            return IntBounds.exact(wrap(a.min() & b.min(), outKind));
        }
        if (!fitsIn(a, outKind)) {
            a = convert(a, outKind, outKind);
        }
        if (!fitsIn(b, outKind)) {
            b = convert(b, outKind, outKind);
        }
        if (a.min() >= 0L && b.min() >= 0L) {
            return IntBounds.of(0L, Math.min(a.max(), b.max()));
        }
        if (a.min() >= 0L) {
            return IntBounds.of(0L, a.max());
        }
        if (b.min() >= 0L) {
            return IntBounds.of(0L, b.max());
        }
        return IntBounds.full(outKind);
    }

    static IntBounds bitOr(IntBounds a, IntBounds b, PrimitiveKind outKind) {
        if (a == null || b == null) {
            return null;
        }
        if (a.isConstant() && b.isConstant()) {
            return IntBounds.exact(wrap(a.min() | b.min(), outKind));
        }
        if (!fitsIn(a, outKind)) {
            a = convert(a, outKind, outKind);
        }
        if (!fitsIn(b, outKind)) {
            b = convert(b, outKind, outKind);
        }
        if (a.min() >= 0L && b.min() >= 0L) {
            long lo = Math.max(a.min(), b.min());
            long hi = Math.min(IntBounds.maxValue(outKind), fillBitsBelow(a.max() | b.max()));
            return IntBounds.of(lo, hi);
        }
        return IntBounds.full(outKind);
    }

    static IntBounds bitXor(IntBounds a, IntBounds b, PrimitiveKind outKind) {
        if (a == null || b == null) {
            return null;
        }
        if (a.isConstant() && b.isConstant()) {
            return IntBounds.exact(wrap(a.min() ^ b.min(), outKind));
        }
        if (!fitsIn(a, outKind)) {
            a = convert(a, outKind, outKind);
        }
        if (!fitsIn(b, outKind)) {
            b = convert(b, outKind, outKind);
        }
        if (a.min() >= 0L && b.min() >= 0L) {
            long hi = Math.min(IntBounds.maxValue(outKind), fillBitsBelow(a.max() | b.max()));
            return IntBounds.of(0L, hi);
        }
        return IntBounds.full(outKind);
    }

    static IntBounds shl(IntBounds a, IntBounds b, PrimitiveKind outKind) {
        if (a == null || b == null) {
            return null;
        }
        int mask = outKind == PrimitiveKind.LONG ? 63 : 31;
        if (a.isConstant() && b.isConstant()) {
            int s = (int) (b.min() & mask);
            long res = outKind == PrimitiveKind.LONG ? (a.min() << s) : ((int) a.min() << s);
            return IntBounds.exact(res);
        }
        if (!fitsIn(a, outKind)) {
            a = convert(a, outKind, outKind);
        }
        if (b.isConstant()) {
            int s = (int) (b.min() & mask);
            if (s == 0) {
                return a;
            }
            BigInteger lo = BigInteger.valueOf(a.min()).shiftLeft(s);
            BigInteger hi = BigInteger.valueOf(a.max()).shiftLeft(s);
            BigInteger kMin = BigInteger.valueOf(IntBounds.minValue(outKind));
            BigInteger kMax = BigInteger.valueOf(IntBounds.maxValue(outKind));
            if (lo.compareTo(kMin) >= 0 && hi.compareTo(kMax) <= 0) {
                return IntBounds.of(lo.longValue(), hi.longValue());
            }
        }
        return IntBounds.full(outKind);
    }

    static IntBounds shr(IntBounds a, IntBounds b, PrimitiveKind outKind) {
        if (a == null || b == null) {
            return null;
        }
        int mask = outKind == PrimitiveKind.LONG ? 63 : 31;
        if (a.isConstant() && b.isConstant()) {
            int s = (int) (b.min() & mask);
            long res = outKind == PrimitiveKind.LONG ? (a.min() >> s) : ((int) a.min() >> s);
            return IntBounds.exact(res);
        }
        if (!fitsIn(a, outKind)) {
            a = convert(a, outKind, outKind);
        }
        if (b.isConstant()) {
            int s = (int) (b.min() & mask);
            int ka = a.intervalCount();
            long[] buf = new long[ka * 2];
            for (int i = 0; i < ka; i++) {
                long lo = a.intervalMin(i);
                long hi = a.intervalMax(i);
                buf[i * 2] = outKind == PrimitiveKind.LONG ? (lo >> s) : ((int) lo >> s);
                buf[i * 2 + 1] = outKind == PrimitiveKind.LONG ? (hi >> s) : ((int) hi >> s);
            }
            return IntBounds.fromUnsortedPairs(buf, ka);
        }
        if (a.min() >= 0L) {
            return IntBounds.of(0L, a.max());
        }
        return IntBounds.full(outKind);
    }

    static IntBounds ushr(IntBounds a, IntBounds b, PrimitiveKind outKind) {
        if (a == null || b == null) {
            return null;
        }
        int mask = outKind == PrimitiveKind.LONG ? 63 : 31;
        if (a.isConstant() && b.isConstant()) {
            int s = (int) (b.min() & mask);
            long res = outKind == PrimitiveKind.LONG ? (a.min() >>> s) : ((int) a.min() >>> s);
            return IntBounds.exact(res);
        }
        if (!fitsIn(a, outKind)) {
            a = convert(a, outKind, outKind);
        }
        if (b.isConstant()) {
            int s = (int) (b.min() & mask);
            if (s == 0) {
                return a;
            }
            int ka = a.intervalCount();
            long[] buf = new long[ka * 4];
            int n = 0;
            for (int i = 0; i < ka; i++) {
                long lo = a.intervalMin(i);
                long hi = a.intervalMax(i);
                if (lo >= 0L || hi < 0L) {
                    long uLo = outKind == PrimitiveKind.LONG ? (lo >>> s) : ((int) lo >>> s);
                    long uHi = outKind == PrimitiveKind.LONG ? (hi >>> s) : ((int) hi >>> s);
                    buf[n * 2] = uLo;
                    buf[n * 2 + 1] = uHi;
                    n++;
                } else {
                    // Crosses 0: [0, hi] and [lo, -1]
                    long posHi = outKind == PrimitiveKind.LONG ? (hi >>> s) : ((int) hi >>> s);
                    buf[n * 2] = 0L;
                    buf[n * 2 + 1] = posHi;
                    n++;
                    long negLo = outKind == PrimitiveKind.LONG ? (lo >>> s) : ((int) lo >>> s);
                    long negHi = outKind == PrimitiveKind.LONG ? (-1L >>> s) : (-1 >>> s);
                    buf[n * 2] = negLo;
                    buf[n * 2 + 1] = negHi;
                    n++;
                }
            }
            return IntBounds.fromUnsortedPairs(buf, n);
        }
        if (b.min() >= 1L && b.max() <= mask) {
            long maxRes = outKind == PrimitiveKind.LONG ? (-1L >>> 1) : (-1 >>> 1);
            return IntBounds.of(0L, maxRes);
        }
        if (a.min() >= 0L) {
            return IntBounds.of(0L, a.max());
        }
        return IntBounds.full(outKind);
    }

    private static long fillBitsBelow(long v) {
        if (v <= 0L) {
            return 0L;
        }
        return -1L >>> Long.numberOfLeadingZeros(v);
    }
}
