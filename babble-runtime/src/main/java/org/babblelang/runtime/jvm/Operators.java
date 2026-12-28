package org.babblelang.runtime.jvm;

import org.babblelang.common.OpSite;

/**
 * The binary operators, shared by the interpreter and compiled code.
 *
 * <p>Results are boxed. Arithmetic on two Integers stays an Integer, with Java's wrap-around; any
 * other pair of numbers gives a double.
 */
public final class Operators {
    private Operators() {}

    private static boolean isSubInt(Number n) {
        return n instanceof Byte || n instanceof Short || n instanceof Integer;
    }

    private static boolean isFloatDivOperand(Number n) {
        return n instanceof Byte
                || n instanceof Short
                || n instanceof Integer
                || n instanceof Float16
                || n instanceof BFloat16
                || n instanceof Float;
    }

    private static boolean isFloatArithOperand(Number n) {
        return isSubInt(n)
                || n instanceof Long
                || n instanceof Float16
                || n instanceof BFloat16
                || n instanceof Float;
    }

    private static void rejectMixedHalfFloats(Number a, Number b) {
        if ((a instanceof Float16 && b instanceof BFloat16)
                || (a instanceof BFloat16 && b instanceof Float16)) {
            throw new BabbleException("Cannot mix float16 and bfloat16: convert explicitly");
        }
    }

    public static Object mul(Object a, Object b, OpSite site) {
        Number na = number(a, site.leftText());
        Number nb = number(b, site.rightText());
        rejectMixedHalfFloats(na, nb);
        if (na instanceof Float16 fa && nb instanceof Float16 fb) {
            return Float16.fromBits(Float16.mulBits(fa.rawBits(), fb.rawBits()));
        }
        if (na instanceof BFloat16 ba && nb instanceof BFloat16 bb) {
            return BFloat16.fromBits(BFloat16.mulBits(ba.rawBits(), bb.rawBits()));
        }
        if (isSubInt(na) && isSubInt(nb)) {
            return na.intValue() * nb.intValue();
        }
        if ((isSubInt(na) || na instanceof Long) && (isSubInt(nb) || nb instanceof Long)) {
            return na.longValue() * nb.longValue();
        }
        if (isFloatArithOperand(na) && isFloatArithOperand(nb)) {
            return na.floatValue() * nb.floatValue();
        }
        return na.doubleValue() * nb.doubleValue();
    }

    /**
     * {@code a / b}: floating-point division. Yields {@code float16}/{@code bfloat16} for matching
     * half-float pairs, {@code float} when at least one operand is {@code float}/{@code
     * float16}/{@code bfloat16} and neither is {@code double}, {@code long}, or another {@code
     * Number}; otherwise yields {@code double}.
     */
    public static Object div(Object a, Object b, OpSite site) {
        Number na = number(a, site.leftText());
        Number nb = number(b, site.rightText());
        rejectMixedHalfFloats(na, nb);
        if (na instanceof Float16 fa && nb instanceof Float16 fb) {
            return Float16.fromBits(Float16.divBits(fa.rawBits(), fb.rawBits()));
        }
        if (na instanceof BFloat16 ba && nb instanceof BFloat16 bb) {
            return BFloat16.fromBits(BFloat16.divBits(ba.rawBits(), bb.rawBits()));
        }
        if ((na instanceof Float
                        || nb instanceof Float
                        || na instanceof Float16
                        || nb instanceof Float16
                        || na instanceof BFloat16
                        || nb instanceof BFloat16)
                && isFloatDivOperand(na)
                && isFloatDivOperand(nb)) {
            return na.floatValue() / nb.floatValue();
        }
        return na.doubleValue() / nb.doubleValue();
    }

    /**
     * {@code a mod b}: floored integer modulo ({@link Math#floorMod}). {@code byte}/{@code
     * short}/{@code int} operands yield {@code int}; if either operand is {@code long}, yields
     * {@code long}. Rejects floating-point and non-integer operands.
     */
    public static Object mod(Object a, Object b, OpSite site) {
        Number na = integer(a, site.leftText());
        Number nb = integer(b, site.rightText());
        if (isSubInt(na) && isSubInt(nb)) {
            return Math.floorMod(na.intValue(), nb.intValue());
        }
        return Math.floorMod(na.longValue(), nb.longValue());
    }

    /**
     * {@code a // b}: floored integer division ({@link Math#floorDiv}). {@code byte}/{@code
     * short}/{@code int} operands yield {@code int}; if either operand is {@code long}, yields
     * {@code long}. Rejects floating-point and non-integer operands.
     */
    public static Object floorDiv(Object a, Object b, OpSite site) {
        Number na = integer(a, site.leftText());
        Number nb = integer(b, site.rightText());
        if (isSubInt(na) && isSubInt(nb)) {
            return Math.floorDiv(na.intValue(), nb.intValue());
        }
        return Math.floorDiv(na.longValue(), nb.longValue());
    }

    public static Object add(Object a, Object b, OpSite site) {
        if (a instanceof String sa) {
            return sa + ErrorFormat.format(b);
        }
        Number na = number(a, site.leftText());
        Number nb = number(b, site.rightText());
        rejectMixedHalfFloats(na, nb);
        if (na instanceof Float16 fa && nb instanceof Float16 fb) {
            return Float16.fromBits(Float16.addBits(fa.rawBits(), fb.rawBits()));
        }
        if (na instanceof BFloat16 ba && nb instanceof BFloat16 bb) {
            return BFloat16.fromBits(BFloat16.addBits(ba.rawBits(), bb.rawBits()));
        }
        if (isSubInt(na) && isSubInt(nb)) {
            return na.intValue() + nb.intValue();
        }
        if ((isSubInt(na) || na instanceof Long) && (isSubInt(nb) || nb instanceof Long)) {
            return na.longValue() + nb.longValue();
        }
        if (isFloatArithOperand(na) && isFloatArithOperand(nb)) {
            return na.floatValue() + nb.floatValue();
        }
        return na.doubleValue() + nb.doubleValue();
    }

    /** The method {@code -a} calls on a Babble instance: {@code a.neg()}. */
    public static final String NEGATE = "neg";

    /** The method {@code ~a} calls on a Babble instance: {@code a.bitNot()}. */
    public static final String BIT_NOT = "bitNot";

    /**
     * The method an arithmetic or bitwise operator calls when its left operand is a Babble
     * instance: {@code a + b} is {@code a.plus(b)}, then {@code minus}, {@code times}, {@code div},
     * {@code floorDiv}, {@code mod}, {@code bitAnd}, {@code bitOr}, {@code bitXor}, {@code shl},
     * {@code shr} and {@code ushr}. Null for the other operators.
     */
    public static String method(String operator) {
        return switch (operator) {
            case "+" -> "plus";
            case "-" -> "minus";
            case "*" -> "times";
            case "/" -> "div";
            case "//" -> "floorDiv";
            case "%" -> "mod";
            case "&" -> "bitAnd";
            case "|" -> "bitOr";
            case "^" -> "bitXor";
            case "<<" -> "shl";
            case ">>" -> "shr";
            case ">>>" -> "ushr";
            default -> null;
        };
    }

    /**
     * The operator a compound assignment applies: {@code x += v} is {@code x = x + v}, then {@code
     * -=}, {@code *=}, {@code /=}, {@code //=}, {@code &=}, {@code |=}, {@code ^=}, {@code <<=},
     * {@code >>=} and {@code >>>=}. Null for a plain {@code =}.
     */
    public static String compound(String assignment) {
        return switch (assignment) {
            case "+=" -> "+";
            case "-=" -> "-";
            case "*=" -> "*";
            case "/=" -> "/";
            case "//=" -> "//";
            case "%=" -> "%";
            case "&=" -> "&";
            case "|=" -> "|";
            case "^=" -> "^";
            case "<<=" -> "<<";
            case ">>=" -> ">>";
            case ">>>=" -> ">>>";
            default -> null;
        };
    }

    /** An arithmetic or bitwise operator on two values that aren't Babble instances. */
    public static Object arithmetic(String operator, Object a, Object b, OpSite site) {
        return switch (operator) {
            case "+" -> add(a, b, site);
            case "-" -> sub(a, b, site);
            case "*" -> mul(a, b, site);
            case "/" -> div(a, b, site);
            case "//" -> floorDiv(a, b, site);
            case "%" -> mod(a, b, site);
            case "&" -> bitAnd(a, b, site);
            case "|" -> bitOr(a, b, site);
            case "^" -> bitXor(a, b, site);
            case "<<" -> shl(a, b, site);
            case ">>" -> shr(a, b, site);
            case ">>>" -> ushr(a, b, site);
            default ->
                    throw new IllegalArgumentException("Not an arithmetic operator: " + operator);
        };
    }

    /** {@code ~a}: byte/short/int yield int, long yields long, flagset yields masked complement. */
    public static Object bitNot(Object a, String text) {
        if (a instanceof BabbleFlagSet fs) {
            return fs.complement();
        }
        Number n = integer(a, text);
        if (isSubInt(n)) {
            return ~n.intValue();
        }
        return ~n.longValue();
    }

    /** {@code a & b}: integral bitwise AND, boolean AND, or flagset intersection. */
    public static Object bitAnd(Object a, Object b, OpSite site) {
        if (a instanceof BabbleFlagSet fa) {
            if (b instanceof BabbleFlagSet fb) {
                return fa.intersect(fb);
            }
            if (b instanceof BabbleEnumConstant) {
                return BabbleFlagSet.of(fa.schema(), fa.longBits() & fa.schema().bitOf(b));
            }
        }
        if (b instanceof BabbleFlagSet fb && a instanceof BabbleEnumConstant) {
            return BabbleFlagSet.of(fb.schema(), fb.schema().bitOf(a) & fb.longBits());
        }
        if (a instanceof Boolean ba && b instanceof Boolean bb) {
            return ba & bb;
        }
        Number na = integer(a, site.leftText());
        Number nb = integer(b, site.rightText());
        if (isSubInt(na) && isSubInt(nb)) {
            return na.intValue() & nb.intValue();
        }
        return na.longValue() & nb.longValue();
    }

    /** {@code a | b}: integral bitwise OR, boolean OR, or flagset union. */
    public static Object bitOr(Object a, Object b, OpSite site) {
        if (a instanceof BabbleFlagSet fa) {
            if (b instanceof BabbleFlagSet fb) {
                return fa.union(fb);
            }
            if (b instanceof BabbleEnumConstant) {
                return fa.with(b);
            }
        }
        if (b instanceof BabbleFlagSet fb && a instanceof BabbleEnumConstant) {
            return fb.with(a);
        }
        if (a instanceof Boolean ba && b instanceof Boolean bb) {
            return ba | bb;
        }
        Number na = integer(a, site.leftText());
        Number nb = integer(b, site.rightText());
        if (isSubInt(na) && isSubInt(nb)) {
            return na.intValue() | nb.intValue();
        }
        return na.longValue() | nb.longValue();
    }

    /** {@code a ^ b}: integral bitwise XOR, boolean XOR, or flagset symmetric difference. */
    public static Object bitXor(Object a, Object b, OpSite site) {
        if (a instanceof BabbleFlagSet fa) {
            if (b instanceof BabbleFlagSet fb) {
                return fa.xor(fb);
            }
            if (b instanceof BabbleEnumConstant) {
                return BabbleFlagSet.of(fa.schema(), fa.longBits() ^ fa.schema().bitOf(b));
            }
        }
        if (b instanceof BabbleFlagSet fb && a instanceof BabbleEnumConstant) {
            return BabbleFlagSet.of(fb.schema(), fb.schema().bitOf(a) ^ fb.longBits());
        }
        if (a instanceof Boolean ba && b instanceof Boolean bb) {
            return ba ^ bb;
        }
        Number na = integer(a, site.leftText());
        Number nb = integer(b, site.rightText());
        if (isSubInt(na) && isSubInt(nb)) {
            return na.intValue() ^ nb.intValue();
        }
        return na.longValue() ^ nb.longValue();
    }

    /**
     * {@code a << b}: result type depends only on left operand (byte/short/int -> int, long ->
     * long).
     */
    public static Object shl(Object a, Object b, OpSite site) {
        Number na = integer(a, site.leftText());
        Number nb = integer(b, site.rightText());
        if (isSubInt(na)) {
            return na.intValue() << nb.intValue();
        }
        return na.longValue() << nb.intValue();
    }

    /** {@code a >> b}: signed arithmetic right shift. */
    public static Object shr(Object a, Object b, OpSite site) {
        Number na = integer(a, site.leftText());
        Number nb = integer(b, site.rightText());
        if (isSubInt(na)) {
            return na.intValue() >> nb.intValue();
        }
        return na.longValue() >> nb.intValue();
    }

    /** {@code a >>> b}: unsigned logical right shift. */
    public static Object ushr(Object a, Object b, OpSite site) {
        Number na = integer(a, site.leftText());
        Number nb = integer(b, site.rightText());
        if (isSubInt(na)) {
            return na.intValue() >>> nb.intValue();
        }
        return na.longValue() >>> nb.intValue();
    }

    /**
     * {@code -a}: byte/short/int yield int, long yields long, float16 yields float16, bfloat16
     * yields bfloat16, float yields float, double/other yield double.
     */
    public static Object negate(Object a, String text) {
        Number n = number(a, text);
        if (isSubInt(n)) {
            return -n.intValue();
        }
        if (n instanceof Long l) {
            return -l;
        }
        if (n instanceof Float16 f16) {
            return Float16.fromBits(Float16.negBits(f16.rawBits()));
        }
        if (n instanceof BFloat16 bf16) {
            return BFloat16.fromBits(BFloat16.negBits(bf16.rawBits()));
        }
        if (n instanceof Float f) {
            return -f;
        }
        return -n.doubleValue();
    }

    public static Object sub(Object a, Object b, OpSite site) {
        Number na = number(a, site.leftText());
        Number nb = number(b, site.rightText());
        rejectMixedHalfFloats(na, nb);
        if (na instanceof Float16 fa && nb instanceof Float16 fb) {
            return Float16.fromBits(Float16.subBits(fa.rawBits(), fb.rawBits()));
        }
        if (na instanceof BFloat16 ba && nb instanceof BFloat16 bb) {
            return BFloat16.fromBits(BFloat16.subBits(ba.rawBits(), bb.rawBits()));
        }
        if (isSubInt(na) && isSubInt(nb)) {
            return na.intValue() - nb.intValue();
        }
        if ((isSubInt(na) || na instanceof Long) && (isSubInt(nb) || nb instanceof Long)) {
            return na.longValue() - nb.longValue();
        }
        if (isFloatArithOperand(na) && isFloatArithOperand(nb)) {
            return na.floatValue() - nb.floatValue();
        }
        return na.doubleValue() - nb.doubleValue();
    }

    public static Object lt(Object a, Object b, OpSite site) {
        if (a instanceof Number na && b instanceof Number nb) {
            if (isIntegral(na) && isIntegral(nb)) {
                return na.longValue() < nb.longValue();
            }
            return na.doubleValue() < nb.doubleValue();
        }
        return compare(a, b, site) < 0;
    }

    public static Object le(Object a, Object b, OpSite site) {
        if (a instanceof Number na && b instanceof Number nb) {
            if (isIntegral(na) && isIntegral(nb)) {
                return na.longValue() <= nb.longValue();
            }
            return na.doubleValue() <= nb.doubleValue();
        }
        return compare(a, b, site) <= 0;
    }

    public static Object gt(Object a, Object b, OpSite site) {
        if (a instanceof Number na && b instanceof Number nb) {
            if (isIntegral(na) && isIntegral(nb)) {
                return na.longValue() > nb.longValue();
            }
            return na.doubleValue() > nb.doubleValue();
        }
        return compare(a, b, site) > 0;
    }

    public static Object ge(Object a, Object b, OpSite site) {
        if (a instanceof Number na && b instanceof Number nb) {
            if (isIntegral(na) && isIntegral(nb)) {
                return na.longValue() >= nb.longValue();
            }
            return na.doubleValue() >= nb.doubleValue();
        }
        return compare(a, b, site) >= 0;
    }

    public static Object eq(Object a, Object b, OpSite site) {
        return equal(a, b);
    }

    public static Object ne(Object a, Object b, OpSite site) {
        return !equal(a, b);
    }

    /**
     * Babble scalar equality ({@code ==} / {@code !=}): IEEE-754 numeric equality on numbers
     * ({@code NaN != NaN}, {@code -0.0 == +0.0}, cross-numeric comparison), null-safe {@link
     * Object#equals} on non-numeric values, and deep array equality on unwrapped arrays.
     */
    public static boolean equal(Object a, Object b) {
        if (a == null || b == null) {
            return a == b;
        }
        if (a instanceof Number na && b instanceof Number nb) {
            if (isIntegral(na) && isIntegral(nb)) {
                return na.longValue() == nb.longValue();
            }
            return na.doubleValue() == nb.doubleValue();
        }
        Object ua = Values.unwrap(a);
        Object ub = Values.unwrap(b);
        if (ua != null && ub != null && ua.getClass().isArray() && ub.getClass().isArray()) {
            return ErrorFormat.deepEquals(ua, ub);
        }
        return equalObjects(a, b);
    }

    /**
     * Structural / total-order value equality ({@link Double#compare}: {@code NaN == NaN}, {@code
     * -0.0 != +0.0}), used by {@code same()}, record/tuple/array equality, enums, and {@code match}
     * value patterns ({@code BIP061-I5}).
     */
    public static boolean structuralEqual(Object a, Object b) {
        if (a == null || b == null) {
            return a == b;
        }
        if (a instanceof Number na && b instanceof Number nb) {
            return compareNumbers(na, nb) == 0;
        }
        Object ua = Values.unwrap(a);
        Object ub = Values.unwrap(b);
        if (ua != null && ub != null && ua.getClass().isArray() && ub.getClass().isArray()) {
            return ErrorFormat.deepEquals(ua, ub);
        }
        return equalObjects(a, b);
    }

    /**
     * {@code a.equals(b)}, where a Java object {@code a} sees the Java interfaces of an interpreted
     * instance {@code b}, as it does those of a compiled one.
     */
    private static boolean equalObjects(Object a, Object b) {
        Object ua = Values.unwrap(a);
        if (ua == null) {
            return Values.unwrap(b) == null;
        }
        return ua.equals(ua instanceof DynamicInstance ? b : CollectionEquality.view(b));
    }

    /**
     * Total-order comparison ({@link Double#compare} on floats/doubles) exposed for {@link
     * MatchSupport#relational} ({@code BIP061-I5}).
     */
    public static int totalCompare(Object a, Object b, OpSite site) {
        return compare(a, b, site);
    }

    /** Babble relational comparison with {@link Double#compare} total order for containers. */
    private static int compare(Object a, Object b, OpSite site) {
        if (a instanceof Number na && b instanceof Number nb) {
            return compareNumbers(na, nb);
        }
        if (naturallyComparable(a, b)) {
            @SuppressWarnings("unchecked")
            Comparable<Object> comparable = (Comparable<Object>) a;
            return comparable.compareTo(b);
        }
        throw new BabbleException(
                "Not comparable: " + site.leftText() + " and " + site.rightText());
    }

    /**
     * Whether Java's natural order compares {@code a} with {@code b}: as for compiled instances, an
     * interpreted one only with one of its own class, and only if that implements {@code
     * java.lang.Comparable}.
     */
    private static boolean naturallyComparable(Object a, Object b) {
        if (a instanceof DynamicInstance instance) {
            return b instanceof DynamicInstance other
                    && other.babbleClass() == instance.babbleClass()
                    && instance.babbleClass().isJava(Comparable.class);
        }
        return a instanceof Comparable<?> && a.getClass().isInstance(b);
    }

    /** Element-wise value comparison shared with {@link Tuple#compareTo(Tuple)}. */
    static int compareValues(Object a, Object b) {
        if (a instanceof Number na && b instanceof Number nb) {
            return compareNumbers(na, nb);
        }
        if (b != null && naturallyComparable(a, b)) {
            @SuppressWarnings("unchecked")
            Comparable<Object> comparable = (Comparable<Object>) a;
            return comparable.compareTo(b);
        }
        throw new BabbleException(
                "Not comparable: " + Types.describe(a) + " and " + Types.describe(b));
    }

    private static int compareNumbers(Number a, Number b) {
        if (isIntegral(a) && isIntegral(b)) {
            return Long.compare(a.longValue(), b.longValue());
        }
        return Double.compare(a.doubleValue(), b.doubleValue());
    }

    private static boolean isIntegral(Number n) {
        return n instanceof Integer || n instanceof Long || n instanceof Short || n instanceof Byte;
    }

    private static Number number(Object a, String text) {
        if (a instanceof Number n) {
            return n;
        }
        throw new BabbleException("Not a number: " + text);
    }

    private static Number integer(Object a, String text) {
        if (a instanceof Number n && isIntegral(n)) {
            return n;
        }
        throw new BabbleException("Not an integer: " + text);
    }
}
