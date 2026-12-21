package org.babblelang.runtime.jvm;

/**
 * Boxed IEEE-754 binary16 ({@code float16}) scalar value ({@code BIP033-D7}).
 *
 * <p>Holds the raw 16-bit binary16 bit pattern in {@code short bits}. Arithmetic widens operands to
 * {@code float} via {@link Float#float16ToFloat(short)}, computes in IEEE-754 binary32, and rounds
 * back once via {@link Float#floatToFloat16(float)} (bit-exact single rounding because binary32's
 * 24-bit significand satisfies {@code 24 > 2 * 11 + 1}).
 */
public final class Float16 extends Number implements Comparable<Float16> {
    public static final float MAX_VALUE = 65504.0f;

    public static final Float16 ZERO = new Float16((short) 0x0000);
    public static final Float16 NEGATIVE_ZERO = new Float16((short) 0x8000);
    public static final Float16 ONE = new Float16((short) 0x3C00);
    public static final Float16 POSITIVE_INFINITY = new Float16((short) 0x7C00);
    public static final Float16 NEGATIVE_INFINITY = new Float16((short) 0xFC00);
    public static final Float16 NaN = new Float16((short) 0x7E00);

    private final short bits;

    private Float16(short bits) {
        this.bits = bits;
    }

    /** Returns a {@code Float16} with the exact IEEE-754 binary16 bit pattern {@code bits}. */
    public static Float16 fromBits(short bits) {
        return switch (bits) {
            case 0x0000 -> ZERO;
            case (short) 0x8000 -> NEGATIVE_ZERO;
            case 0x3C00 -> ONE;
            case 0x7C00 -> POSITIVE_INFINITY;
            case (short) 0xFC00 -> NEGATIVE_INFINITY;
            case 0x7E00 -> NaN;
            default -> new Float16(bits);
        };
    }

    /** Converts a {@code float} to {@code Float16} using IEEE-754 round-to-nearest-even. */
    public static Float16 fromFloat(float value) {
        return fromBits(fromFloatBits(value));
    }

    /** Converts a {@code double} to {@code Float16} with exact single-step RNE rounding. */
    public static Float16 fromDouble(double value) {
        return fromBits(fromDoubleBits(value));
    }

    /** Raw IEEE-754 binary16 bits for {@code float} via JDK {@link Float#floatToFloat16(float)}. */
    public static short fromFloatBits(float value) {
        return Float.floatToFloat16(value);
    }

    /**
     * Converts {@code double} directly to IEEE-754 binary16 bits using exact single-step
     * round-to-nearest-even (avoiding intermediate {@code float} double-rounding).
     */
    public static short fromDoubleBits(double value) {
        long bits = Double.doubleToRawLongBits(value);
        int sign = (int) ((bits >>> 48) & 0x8000L);
        int exp = (int) ((bits >>> 52) & 0x7FFL);
        long frac = bits & 0x000F_FFFF_FFFF_FFFFL;

        if (exp == 0x7FF) {
            if (frac != 0L) {
                // Quiet NaN preserving payload bits where available.
                int payload = (int) (frac >>> 42) & 0x03FF;
                return (short) (sign | 0x7E00 | payload);
            }
            return (short) (sign | 0x7C00);
        }

        // Unbiased double exponent = exp - 1023; binary16 biased exponent = (exp - 1023) + 15.
        int halfExp = exp - 1008;
        if (halfExp >= 31) {
            return (short) (sign | 0x7C00);
        }
        if (halfExp <= 0) {
            // Subnormal or underflow to signed zero.
            if (halfExp < -10) {
                return (short) sign;
            }
            // Add implicit leading 1 to 52-bit significand -> 53-bit significand.
            long sig = (exp == 0 ? 0L : (1L << 52)) | frac;
            int shift = 43 - halfExp; // in [43, 53]
            long halfSig = sig >>> shift;
            long rem = sig & ((1L << shift) - 1L);
            long mid = 1L << (shift - 1);
            if (rem > mid || (rem == mid && (halfSig & 1L) != 0L)) {
                halfSig++;
            }
            return (short) (sign | (int) halfSig);
        }

        // Normal binary16: top 10 bits of 52-bit frac, round using lower 42 bits.
        int halfFrac = (int) (frac >>> 42);
        long rem = frac & ((1L << 42) - 1L);
        long mid = 1L << 41;
        int result = (halfExp << 10) | halfFrac;
        if (rem > mid || (rem == mid && (result & 1) != 0)) {
            result++;
        }
        return (short) (sign | result);
    }

    /** Widens raw binary16 bits to {@code float}. */
    public static float toFloat(short bits) {
        return Float.float16ToFloat(bits);
    }

    /** Widens raw binary16 bits to {@code double}. */
    public static double toDouble(short bits) {
        return Float.float16ToFloat(bits);
    }

    public static short addBits(short a, short b) {
        return Float.floatToFloat16(Float.float16ToFloat(a) + Float.float16ToFloat(b));
    }

    public static short subBits(short a, short b) {
        return Float.floatToFloat16(Float.float16ToFloat(a) - Float.float16ToFloat(b));
    }

    public static short mulBits(short a, short b) {
        return Float.floatToFloat16(Float.float16ToFloat(a) * Float.float16ToFloat(b));
    }

    public static short divBits(short a, short b) {
        return Float.floatToFloat16(Float.float16ToFloat(a) / Float.float16ToFloat(b));
    }

    public static short negBits(short a) {
        return (short) (a ^ 0x8000);
    }

    public static int compareBits(short a, short b) {
        return Float.compare(Float.float16ToFloat(a), Float.float16ToFloat(b));
    }

    public static boolean isNaNBits(short bits) {
        return (bits & 0x7FFF) > 0x7C00;
    }

    public static boolean isInfiniteBits(short bits) {
        return (bits & 0x7FFF) == 0x7C00;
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
        return Float.float16ToFloat(bits);
    }

    @Override
    public double doubleValue() {
        return Float.float16ToFloat(bits);
    }

    @Override
    public int compareTo(Float16 other) {
        return compareBits(this.bits, other.bits);
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof Float16 other && compareBits(this.bits, other.bits) == 0;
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
