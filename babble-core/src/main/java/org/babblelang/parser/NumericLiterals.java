package org.babblelang.parser;

import java.math.BigInteger;
import org.babblelang.runtime.jvm.BFloat16;
import org.babblelang.runtime.jvm.Float16;

/**
 * Shared parser and validator for Babble integer, long, float, and double literals ({@code
 * BIP069-D8}): {@code 0x} hex, {@code 0b} binary, {@code 0o} octal (two's-complement 32-bit/64-bit
 * bit patterns), IEEE-754 {@code 0x1.0p-1022} hexadecimal floating-point literals, {@code _} digit
 * separators, and rejection of leading-zero multi-digit decimal literals ({@code E0007}).
 */
public final class NumericLiterals {
    private NumericLiterals() {}

    /**
     * Returns an {@code E0007} message if {@code raw} is a multi-digit decimal integer or long
     * literal starting with {@code '0'} (e.g. {@code 0755}, {@code 00}, {@code 0_1}, {@code 00L}),
     * or {@code null} if valid.
     */
    public static String leadingZeroError(String raw) {
        String body = stripLongSuffix(raw);
        if (body.length() >= 2 && body.charAt(0) == '0' && radixFromPrefix(body) == 10) {
            return "leading zeros are not allowed on decimal literals: "
                    + raw
                    + " (use 0o"
                    + stripLeadingZerosAndUnderscore(body)
                    + (raw.endsWith("L") ? "L" : "")
                    + " for octal or "
                    + stripLeadingZerosAndUnderscore(body)
                    + (raw.endsWith("L") ? "L" : "")
                    + " for decimal)";
        }
        return null;
    }

    private static String stripLeadingZerosAndUnderscore(String body) {
        int i = 0;
        while (i < body.length() && (body.charAt(i) == '0' || body.charAt(i) == '_')) {
            i++;
        }
        return i == body.length() ? "0" : body.substring(i);
    }

    /** Whether {@code raw} carries a {@code 0x}, {@code 0b}, or {@code 0o} radix prefix. */
    public static boolean isNonDecimal(String raw) {
        return radixFromPrefix(stripLongSuffix(raw)) != 10;
    }

    /** Whether {@code raw} is a hexadecimal floating-point literal ({@code 0x...p...}). */
    public static boolean isHexFloat(String raw) {
        return raw.length() > 2
                && raw.charAt(0) == '0'
                && (raw.charAt(1) == 'x' || raw.charAt(1) == 'X');
    }

    /** Radix of an integer or long literal ({@code 16}, {@code 2}, {@code 8}, or {@code 10}). */
    public static int radixFromPrefix(String rawWithoutSuffix) {
        if (rawWithoutSuffix.length() > 2 && rawWithoutSuffix.charAt(0) == '0') {
            return switch (rawWithoutSuffix.charAt(1)) {
                case 'x', 'X' -> 16;
                case 'b', 'B' -> 2;
                case 'o', 'O' -> 8;
                default -> 10;
            };
        }
        return 10;
    }

    /** Strips {@code '_'} digit separators when present. */
    public static String stripUnderscores(String s) {
        if (s.indexOf('_') < 0) {
            return s;
        }
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '_') {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /**
     * Whether an integer or long literal token denotes exact zero ({@code 0}, {@code 0x0}, ...).
     */
    public static boolean isZeroInteger(String raw) {
        String body = stripLongSuffix(raw);
        int radix = radixFromPrefix(body);
        int start = radix == 10 ? 0 : 2;
        boolean sawDigit = false;
        for (int i = start; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == '_') {
                continue;
            }
            if (c != '0') {
                return false;
            }
            sawDigit = true;
        }
        return sawDigit;
    }

    /**
     * Parses an 8-bit {@code byte} contextual integer literal. Non-decimal {@code 0x}/{@code
     * 0b}/{@code 0o} literals parse as unsigned 8-bit two's-complement bit patterns ({@code <=
     * 0xFF}, or {@code -0x80..-0x00} when negated); decimal literals parse in signed range {@code
     * -128..127}.
     *
     * @throws NumberFormatException if out of 8-bit range
     */
    public static byte parseByte(String raw, boolean negated) {
        int radix = radixFromPrefix(raw);
        String digits = stripUnderscores(radix == 10 ? raw : raw.substring(2));
        if (radix != 10) {
            int bits = Integer.parseUnsignedInt(digits, radix);
            if (negated) {
                if (Integer.compareUnsigned(bits, 128) > 0) {
                    throw new NumberFormatException("Out of byte range: -" + raw);
                }
                return (byte) (-bits);
            }
            if ((bits & ~0xFF) != 0) {
                throw new NumberFormatException("Out of byte range: " + raw);
            }
            return (byte) bits;
        }
        return Byte.parseByte(negated ? "-" + digits : digits, 10);
    }

    /**
     * Parses a 16-bit {@code short} contextual integer literal. Non-decimal {@code 0x}/{@code
     * 0b}/{@code 0o} literals parse as unsigned 16-bit two's-complement bit patterns ({@code <=
     * 0xFFFF}, or {@code -0x8000..-0x0000} when negated); decimal literals parse in signed range
     * {@code -32_768..32_767}.
     *
     * @throws NumberFormatException if out of 16-bit range
     */
    public static short parseShort(String raw, boolean negated) {
        int radix = radixFromPrefix(raw);
        String digits = stripUnderscores(radix == 10 ? raw : raw.substring(2));
        if (radix != 10) {
            int bits = Integer.parseUnsignedInt(digits, radix);
            if (negated) {
                if (Integer.compareUnsigned(bits, 32768) > 0) {
                    throw new NumberFormatException("Out of short range: -" + raw);
                }
                return (short) (-bits);
            }
            if ((bits & ~0xFFFF) != 0) {
                throw new NumberFormatException("Out of short range: " + raw);
            }
            return (short) bits;
        }
        return Short.parseShort(negated ? "-" + digits : digits, 10);
    }

    /**
     * Parses the unsigned magnitude of an {@code INT} literal into a non-negative {@code long} when
     * it fits in {@code 0..0xFFFF_FFFFL}, or throws {@link NumberFormatException}.
     */
    public static long parseUnsignedIntMagnitude(String raw) {
        int radix = radixFromPrefix(raw);
        String digits = stripUnderscores(radix == 10 ? raw : raw.substring(2));
        return Integer.toUnsignedLong(Integer.parseUnsignedInt(digits, radix));
    }

    /**
     * Parses a 32-bit {@code INT} literal token ({@code negated = true} when folded with an
     * adjacent unary {@code '-'}). Non-decimal {@code 0x}/{@code 0b}/{@code 0o} literals parse as
     * unsigned 32-bit two's-complement bit patterns ({@code <= 0xFFFF_FFFF}); decimal literals
     * parse in signed range {@code -2_147_483_648 .. 2_147_483_647}.
     *
     * @throws NumberFormatException if out of 32-bit range
     */
    public static int parseInt(String raw, boolean negated) {
        int radix = radixFromPrefix(raw);
        String digits = stripUnderscores(radix == 10 ? raw : raw.substring(2));
        if (radix != 10) {
            int bits = Integer.parseUnsignedInt(digits, radix);
            return negated ? -bits : bits;
        }
        return Integer.parseInt(negated ? "-" + digits : digits, 10);
    }

    /**
     * Parses a 64-bit {@code LONG_LIT} (or widened {@code INT}) literal token. Non-decimal {@code
     * 0x}/{@code 0b}/{@code 0o} literals parse as unsigned 64-bit two's-complement bit patterns
     * ({@code <= 0xFFFF_FFFF_FFFF_FFFFL}); decimal literals parse in signed 64-bit range.
     *
     * @throws NumberFormatException if out of 64-bit range
     */
    public static long parseLong(String raw, boolean negated) {
        String body = stripLongSuffix(raw);
        int radix = radixFromPrefix(body);
        String digits = stripUnderscores(radix == 10 ? body : body.substring(2));
        if (radix != 10) {
            long bits = Long.parseUnsignedLong(digits, radix);
            return negated ? -bits : bits;
        }
        return Long.parseLong(negated ? "-" + digits : digits, 10);
    }

    /**
     * Whether an overflowing {@code INT} literal would fit in a 64-bit {@code long} with {@code L}.
     */
    public static boolean fitsInLong(String raw, boolean negated) {
        try {
            parseLong(raw, negated);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /**
     * Evaluates an integer or long literal to an exact mathematical {@link BigInteger} (treating
     * non-decimal {@code <= 32}-bit / {@code <= 64}-bit bit patterns per their decoded signed
     * two's-complement value when in range, or unsigned magnitude otherwise).
     */
    public static BigInteger parseExactInteger(String raw, boolean isLong, boolean negated) {
        try {
            long v = isLong ? parseLong(raw, negated) : parseInt(raw, negated);
            return BigInteger.valueOf(v);
        } catch (NumberFormatException e) {
            String body = stripLongSuffix(raw);
            int radix = radixFromPrefix(body);
            String digits = stripUnderscores(radix == 10 ? body : body.substring(2));
            BigInteger mag = new BigInteger(digits, radix);
            return negated ? mag.negate() : mag;
        }
    }

    /** Parses a 32-bit {@code FLOAT_LIT} token (decimal or IEEE {@code 0x...p...f}). */
    public static float parseFloat(String raw, boolean negated) {
        String clean = stripUnderscores(raw);
        if (!clean.isEmpty()) {
            char last = clean.charAt(clean.length() - 1);
            if (last == 'f' || last == 'F') {
                clean = clean.substring(0, clean.length() - 1);
            }
        }
        return Float.parseFloat(negated ? "-" + clean : clean);
    }

    /**
     * Parses a 16-bit {@code FLOAT16_LIT} token (decimal or IEEE {@code 0x...p...f16}) to raw
     * IEEE-754 binary16 bits ({@code BIP033-D7}).
     */
    public static short parseFloat16Bits(String raw, boolean negated) {
        return Float16.fromDoubleBits(parseHalfDouble(raw, 3, negated));
    }

    /** Parses a 16-bit {@code FLOAT16_LIT} token to a boxed {@link Float16}. */
    public static Float16 parseFloat16(String raw, boolean negated) {
        return Float16.fromBits(parseFloat16Bits(raw, negated));
    }

    /**
     * Parses a 16-bit {@code BFLOAT16_LIT} token (decimal or IEEE {@code 0x...p...bf16}) to raw
     * bfloat16 bits ({@code BIP033-D7}).
     */
    public static short parseBFloat16Bits(String raw, boolean negated) {
        return BFloat16.fromDoubleBits(parseHalfDouble(raw, 4, negated));
    }

    /** Parses a 16-bit {@code BFLOAT16_LIT} token to a boxed {@link BFloat16}. */
    public static BFloat16 parseBFloat16(String raw, boolean negated) {
        return BFloat16.fromBits(parseBFloat16Bits(raw, negated));
    }

    /**
     * Whether a finite numeric value {@code d} fits in {@code float16}'s finite range ({@code
     * -65504.0 .. 65504.0}) without overflowing to infinity.
     */
    public static boolean fitsInFloat16(double d) {
        return !Double.isFinite(d) || Math.abs(d) <= Float16.MAX_VALUE;
    }

    private static double parseHalfDouble(String raw, int suffixLen, boolean negated) {
        String clean = stripUnderscores(raw);
        if (clean.length() > suffixLen) {
            clean = clean.substring(0, clean.length() - suffixLen);
        }
        return Double.parseDouble(negated ? "-" + clean : clean);
    }

    /** Parses a 64-bit {@code DOUBLE_LIT} token (decimal or IEEE {@code 0x...p...[dD]?}). */
    public static double parseDouble(String raw, boolean negated) {
        String clean = stripUnderscores(raw);
        if (!clean.isEmpty()) {
            char last = clean.charAt(clean.length() - 1);
            if (last == 'd' || last == 'D') {
                clean = clean.substring(0, clean.length() - 1);
            }
        }
        return Double.parseDouble(negated ? "-" + clean : clean);
    }

    private static String stripLongSuffix(String raw) {
        if (!raw.isEmpty()) {
            char last = raw.charAt(raw.length() - 1);
            if (last == 'L' || last == 'l') {
                return raw.substring(0, raw.length() - 1);
            }
        }
        return raw;
    }
}
