package org.babblelang.runtime.jvm;

import java.lang.reflect.Proxy;

/**
 * Value-level operations: hashing consistent with {@code ==}, identity, {@code is}, and the
 * conversions of values crossing the boundary with Java.
 */
public final class Values {
    private Values() {}

    /**
     * The hash consistent with {@code ==}: integral numbers and doubles with an integral value hash
     * alike, so {@code hash(1) == hash(1.0)}.
     */
    public static int hash(Object value) {
        if (value == null) {
            return 0;
        }
        if (value instanceof Integer
                || value instanceof Long
                || value instanceof Short
                || value instanceof Byte) {
            return Long.hashCode(((Number) value).longValue());
        }
        if (value instanceof Number number) {
            return hash(number.doubleValue());
        }
        Object unwrapped = unwrap(value);
        if (unwrapped != null && unwrapped.getClass().isArray()) {
            return ErrorFormat.deepHashCode(unwrapped);
        }
        return value.hashCode();
    }

    /** Numeric hash matching {@link #hash(Object)} for unboxed doubles in compiled records. */
    public static int hash(double d) {
        long l = (long) d;
        if (l == d && d >= Long.MIN_VALUE && d <= Long.MAX_VALUE) {
            return Long.hashCode(l);
        }
        return Double.hashCode(d);
    }

    /**
     * Reference identity, with value-based semantics for value types that have no meaningful object
     * identity: numbers, booleans, characters, strings, ranges, and Babble {@code record}s
     * (comparing record fields and comparable range bounds recursively with {@code same}). Equal
     * references always return {@code true} immediately.
     */
    public static boolean same(Object a, Object b) {
        if (a instanceof JavaValue wrapper) {
            a = wrapper.javaValue();
        }
        if (b instanceof JavaValue wrapper) {
            b = wrapper.javaValue();
        }
        if (a == b) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        if (isPlain(a) && isPlain(b)) {
            return Operators.structuralEqual(a, b);
        }
        if (a instanceof Range<?> ra && b instanceof Range<?> rb) {
            return ra.sameRange(rb);
        }
        if (a instanceof Tuple ta && b instanceof Tuple tb) {
            return ta.sameTuple(tb);
        }
        if (a instanceof BabbleFlagSet fa && b instanceof BabbleFlagSet fb) {
            return fa.equals(fb);
        }
        return BabbleObjects.sameRecord(a, b);
    }

    private static boolean isPlain(Object value) {
        return value instanceof Number
                || value instanceof Boolean
                || value instanceof Character
                || value instanceof String;
    }

    /** {@code value is type} for a built-in type name. */
    public static Object isBuiltin(Object value, String type) {
        if (value instanceof JavaValue wrapper) {
            value = wrapper.javaValue();
        }
        return switch (type) {
            case "byte" -> value instanceof Byte;
            case "short" -> value instanceof Short;
            case "int" -> value instanceof Integer;
            case "long" -> value instanceof Long;
            case "float16" -> value instanceof Float16;
            case "bfloat16" -> value instanceof BFloat16;
            case "float" -> value instanceof Float;
            case "double" -> value instanceof Double;
            case "bool" -> value instanceof Boolean;
            case "char" -> value instanceof Character;
            case "string" -> value instanceof String;
            case "any" -> value != null;
            case "list" ->
                    value instanceof DynamicInstance di
                            ? di.babbleClass().isJava(java.util.List.class)
                            : value instanceof java.util.List;
            case "set" ->
                    value instanceof DynamicInstance di
                            ? di.babbleClass().isJava(java.util.Set.class)
                            : value instanceof java.util.Set;
            case "sortedset" ->
                    value instanceof DynamicInstance di
                            ? di.babbleClass().isJava(java.util.SortedSet.class)
                            : value instanceof java.util.SortedSet;
            case "map" ->
                    value instanceof DynamicInstance di
                            ? di.babbleClass().isJava(java.util.Map.class)
                            : value instanceof java.util.Map;
            case "sortedmap" ->
                    value instanceof DynamicInstance di
                            ? di.babbleClass().isJava(java.util.SortedMap.class)
                            : value instanceof java.util.SortedMap;
            case "entry" ->
                    value instanceof DynamicInstance di
                            ? di.babbleClass().isJava(java.util.Map.Entry.class)
                            : value instanceof java.util.Map.Entry;
            case "tuple" -> value instanceof Tuple;
            case "range" -> value instanceof Range;
            case "array" ->
                    value != null && (value.getClass().isArray() || value instanceof NdArray);
            case "slice" -> value instanceof Slice || value instanceof NdSlice;
            case "tensor" -> value instanceof org.babblelang.runtime.tensor.Tensor;
            case "flagset" -> value instanceof BabbleFlagSet;
            case "exception" -> value instanceof BabbleException;
            default -> throw new BabbleException("Not a type: " + type);
        };
    }

    /** Converts a widened numeric value to {@code double} when static inference widened it. */
    public static Object toDouble(Object value) {
        if (value instanceof Float16 f16) {
            return f16.doubleValue();
        }
        if (value instanceof BFloat16 bf16) {
            return bf16.doubleValue();
        }
        return value instanceof Number n && numericRank(value) < 5 ? n.doubleValue() : value;
    }

    /**
     * Converts a widened numeric value to {@code short}, {@code int}, {@code long}, {@code float},
     * or {@code double}. Half-precision floats ({@link Float16}, {@link BFloat16}) only widen to
     * {@code float} (rank 4) or {@code double} (rank 5) per the {@code BIP033-D7} scalar DAG.
     */
    public static Object widenNumeric(Object value, int targetRank) {
        if (value instanceof Float16 f16) {
            if (targetRank == 4) return f16.floatValue();
            if (targetRank == 5) return f16.doubleValue();
            return value;
        }
        if (value instanceof BFloat16 bf16) {
            if (targetRank == 4) return bf16.floatValue();
            if (targetRank == 5) return bf16.doubleValue();
            return value;
        }
        // Only a narrower Babble number converts: a site's rank also covers values of members kept
        // as they are (a type variable, java.lang.Number), which a widening must never narrow.
        if (!(value instanceof Number n) || numericRank(value) >= targetRank) {
            return value;
        }
        return switch (targetRank) {
            case 1 -> value instanceof Short ? value : n.shortValue();
            case 2 -> value instanceof Integer ? value : n.intValue();
            case 3 -> value instanceof Long ? value : n.longValue();
            case 4 -> value instanceof Float ? value : n.floatValue();
            case 5 -> value instanceof Double ? value : n.doubleValue();
            default -> value;
        };
    }

    /**
     * The rank of a boxed Babble number in {@code byte < short < int < long < float < double} (0 to
     * 5), or 6 for any other value, which no widening converts.
     */
    private static int numericRank(Object value) {
        return switch (value) {
            case Byte b -> 0;
            case Short s -> 1;
            case Integer i -> 2;
            case Long l -> 3;
            case Float f -> 4;
            case Double d -> 5;
            default -> 6;
        };
    }

    /**
     * A function, a bound method, a Java method, or a class value: what converts to a Java
     * functional interface.
     */
    public static boolean isBabbleCallable(Object value) {
        return value instanceof BabbleFunction
                || value instanceof BoundMethod
                || value instanceof OverloadSet
                || value instanceof BabbleClass
                || (value instanceof Callable && !(value instanceof JavaType));
    }

    /** Unwraps a {@link JavaValue} wrapper to its underlying Java object, if wrapped. */
    public static Object unwrap(Object value) {
        return value instanceof JavaValue wrapper ? wrapper.javaValue() : value;
    }

    /** A value coming back from Java: the face of a Babble instance is the instance again. */
    public static Object fromJava(Object value) {
        if (value instanceof Proxy && Proxy.getInvocationHandler(value) instanceof FaceProxy face) {
            return face.instance();
        }
        return value;
    }

    public static Object[] fromJava(Object[] values) {
        if (values == null) {
            return Arguments.NONE;
        }
        Object[] result = new Object[values.length];
        for (int i = 0; i < values.length; i++) {
            result[i] = fromJava(values[i]);
        }
        return result;
    }

    /** The arity of a Babble callable, as {min, max}, or null when it is not known. */
    static int[] arity(Callable callable) {
        if (callable instanceof BabbleFunction function && function.minArity() >= 0) {
            return new int[] {function.minArity(), function.maxArity()};
        }
        if (callable instanceof BoundMethod bound) {
            return arity(bound.function());
        }
        if (callable instanceof BabbleClass babbleClass) {
            return new int[] {
                babbleClass.shape().requiredParameters(), babbleClass.shape().parameters().length
            };
        }
        return null;
    }
}
