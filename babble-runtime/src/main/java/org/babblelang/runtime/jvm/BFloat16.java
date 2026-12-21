package org.babblelang.runtime.jvm;

/**
 * Boxed Brain Float 16 ({@code bfloat16}) scalar value ({@code BIP033-D7}).
 *
 * <p>Holds the raw 16-bit bfloat16 bit pattern (upper 16 bits of IEEE-754 binary32) in {@code short
 * bits}. Arithmetic widens operands to {@code float}, computes in IEEE-754 binary32, and rounds
 * back once using round-to-nearest-even preserving quiet NaN (bit-exact single rounding because
 * binary32's 24-bit significand satisfies {@code 24 > 2 * 8 + 1}).
 */
public final class BFloat16 extends Number implements Comparable<BFloat16> {
    public static final BFloat16 ZERO = new BFloat16((short) 0x0000);
    public static final BFloat16 NEGATIVE_ZERO = new BFloat16((short) 0x8000);
    public static final BFloat16 ONE = new BFloat16((short) 0x3F80);
    public static final BFloat16 POSITIVE_INFINITY = new BFloat16((short) 0x7F80);
    public static final BFloat16 NEGATIVE_INFINITY = new BFloat16((short) 0xFF80);
    public static final BFloat16 NaN = new BFloat16((short) 0x7FC0);

    private final short bits;

    private BFloat16(short bits) {
        this.bits = bits;
    }

    /** Returns a {@code BFloat16} with the exact bfloat16 bit pattern {@code bits}. */
    public static BFloat16 fromBits(short bits) {
        return switch (bits) {
            case 0x0000 -> ZERO;
            case (short) 0x8000 -> NEGATIVE_ZERO;
            case 0x3F80 -> ONE;
            case 0x7F80 -> POSITIVE_INFINITY;
            case (short) 0xFF80 -> NEGATIVE_INFINITY;
            case 0x7FC0 -> NaN;
            default -> new BFloat16(bits);
        };
    }

    /** Converts a {@code float} to {@code BFloat16} using round-to-nearest-even. */
    public static BFloat16 fromFloat(float value) {
        return fromBits(fromFloatBits(value));
    }

    /** Converts a {@code double} to {@code BFloat16} using exact single-step RNE rounding. */
    public static BFloat16 fromDouble(double value) {
        return fromBits(fromDoubleBits(value));
    }

    /** Rounds {@code float} to raw bfloat16 bits using RNE while preserving quiet NaN. */
    public static short fromFloatBits(float value) {
        int i = Float.floatToRawIntBits(value);
        if ((i & 0x7F80_0000) == 0x7F80_0000) {
            if ((i & 0x007F_FFFF) != 0) {
                return (short) ((i >>> 16) | 0x0040);
            }
            return (short) (i >>> 16);
        }
        int lsb = (i >>> 16) & 1;
        int rounded = i + 0x7FFF + lsb;
        return (short) (rounded >>> 16);
    }

    /**
     * Converts {@code double} directly to raw bfloat16 bits using exact single-step
     * round-to-nearest-even (avoiding intermediate {@code float} double-rounding).
     */
    public static short fromDoubleBits(double value) {
        long bits = Double.doubleToRawLongBits(value);
        int sign = (int) ((bits >>> 48) & 0x8000L);
        int exp = (int) ((bits >>> 52) & 0x7FFL);
        long frac = bits & 0x000F_FFFF_FFFF_FFFFL;

        if (exp == 0x7FF) {
            if (frac != 0L) {
                int payload = (int) (frac >>> 45) & 0x007F;
                return (short) (sign | 0x7FC0 | payload);
            }
            return (short) (sign | 0x7F80);
        }

        // Unbiased double exponent = exp - 1023; bfloat16 biased exponent = (exp - 1023) + 127.
        int bfExp = exp - 896;
        if (bfExp >= 255) {
            return (short) (sign | 0x7F80);
        }
        if (bfExp <= 0) {
            if (bfExp < -7) {
                return (short) sign;
            }
            long sig = (exp == 0 ? 0L : (1L << 52)) | frac;
            int shift = 46 - bfExp; // in [46, 53]
            long bfSig = sig >>> shift;
            long rem = sig & ((1L << shift) - 1L);
            long mid = 1L << (shift - 1);
            if (rem > mid || (rem == mid && (bfSig & 1L) != 0L)) {
                bfSig++;
            }
            return (short) (sign | (int) bfSig);
        }

        // Normal bfloat16: top 7 bits of 52-bit frac, round using lower 45 bits.
        int bfFrac = (int) (frac >>> 45);
        long rem = frac & ((1L << 45) - 1L);
        long mid = 1L << 44;
        int result = (bfExp << 7) | bfFrac;
        if (rem > mid || (rem == mid && (result & 1) != 0)) {
            result++;
        }
        return (short) (sign | result);
    }

    /** Widens raw bfloat16 bits to {@code float}. */
    public static float toFloat(short bits) {
        return Float.intBitsToFloat((bits & 0xFFFF) << 16);
    }

    /** Widens raw bfloat16 bits to {@code double}. */
    public static double toDouble(short bits) {
        return Float.intBitsToFloat((bits & 0xFFFF) << 16);
    }

    public static short addBits(short a, short b) {
        return fromFloatBits(toFloat(a) + toFloat(b));
    }

    public static short subBits(short a, short b) {
        return fromFloatBits(toFloat(a) - toFloat(b));
    }

    public static short mulBits(short a, short b) {
        return fromFloatBits(toFloat(a) * toFloat(b));
    }

    public static short divBits(short a, short b) {
        return fromFloatBits(toFloat(a) / toFloat(b));
    }

    public static short negBits(short a) {
        return (short) (a ^ 0x8000);
    }

    public static int compareBits(short a, short b) {
        return Float.compare(toFloat(a), toFloat(b));
    }

    public static boolean isNaNBits(short bits) {
        return (bits & 0x7FFF) > 0x7F80;
    }

    public static boolean isInfiniteBits(short bits) {
        return (bits & 0x7FFF) == 0x7F80;
    }

    public short rawBits() {
        return bits;
    }

    public boolean isNaN() {
        return isNaNBits(bits);
    }

    public boolean isInfinite() {
        return isInfiniteBits(bits);
    }

    @Override
    public int intValue() {
        return (int) floatValue();
    }

    @Override
    public long longValue() {
        return (long) floatValue();
    }

    @Override
    public float floatValue() {
        return toFloat(bits);
    }

    @Override
    public double doubleValue() {
        return toFloat(bits);
    }

    @Override
    public int compareTo(BFloat16 other) {
        return compareBits(this.bits, other.bits);
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof BFloat16 other && compareBits(this.bits, other.bits) == 0;
    }

    @Override
    public int hashCode() {
        return Float.hashCode(floatValue());
    }

    @Override
    public String toString() {
        return Float.toString(floatValue());
    }
}
