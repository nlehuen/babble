package org.babblelang.runtime.jvm;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.babblelang.runtime.tensor.DType;
import org.babblelang.runtime.tensor.Tensor;
import org.babblelang.runtime.tensor.TensorShapeException;

/**
 * The runtime side of declared types (T9, BIP003): wherever a value meets a declared type (an
 * argument, a result, a definition or an assignment), both modes check it here, and fail the same
 * way: {@code Type error: expected int, got string}.
 *
 * <p>The analysis describes each declared type with a string, {@code kind|display|payload}:
 *
 * <ul>
 *   <li>{@code int}, {@code double}, {@code bool}, {@code string}: the built-in types;
 *   <li>{@code fn}: a function type, which any callable value satisfies;
 *   <li>{@code java}, with the Java class's name;
 *   <li>{@code babble}, with the id of the class or interface expression (nominal);
 *   <li>{@code union} and {@code inter}, with their members' encoded descriptors (BIP022).
 * </ul>
 *
 * {@code display} is how the type reads in the message. Types that need no check ({@code any}) have
 * no descriptor.
 */
public final class Types {
    private static final Map<String, Type> PARSED = new ConcurrentHashMap<>();

    private Types() {}

    /** A declared type, ready to check values against. */
    public abstract static sealed class Type
            permits Builtin,
                    BoundedScalarType,
                    FunctionType,
                    JavaClassType,
                    NominalType,
                    BabbleArrayType,
                    NdArrayType,
                    SliceType,
                    TensorType,
                    FlagSetType,
                    NullType,
                    AnyType,
                    NullableAnyType,
                    TupleType,
                    UnionType,
                    IntersectionType {
        private final String display;

        Type(String display) {
            this.display = display;
        }

        /**
         * Whether a value has the type (allowing numeric widening and SAM conversion, for
         * casts/annotations).
         */
        abstract boolean accepts(Object value);

        /** Exact runtime type test for {@code is} (no numeric widening, no SAM conversion). */
        boolean isInstance(Object value) {
            return accepts(value);
        }

        /** The value to store: the value itself, or an int widened to a double. */
        Object convert(Object value) {
            return value;
        }

        @Override
        public String toString() {
            return display;
        }
    }

    static final class Builtin extends Type {
        private final Class<?> javaClass;

        Builtin(String display, Class<?> javaClass) {
            super(display);
            this.javaClass = javaClass;
        }

        @Override
        boolean accepts(Object value) {
            return value != null
                    && (javaClass.isInstance(value)
                            || JavaTypes.isWidening(value.getClass(), javaClass));
        }

        @Override
        boolean isInstance(Object value) {
            Object java = value instanceof JavaValue wrapper ? wrapper.javaValue() : value;
            return java != null && javaClass.isInstance(java);
        }

        @Override
        Object convert(Object value) {
            return value != null
                            && !javaClass.isInstance(value)
                            && JavaTypes.isWidening(value.getClass(), javaClass)
                    ? JavaTypes.widen(value, javaClass)
                    : value;
        }
    }

    /**
     * A discrete scalar refined by sorted, disjoint closed intervals ({@code BIP047-I7}): {@code
     * bounded|int(> 0, != 5)|int:1..4;6..2147483647}. {@code is} needs the exact boxed class;
     * {@code as} and declared boundaries widen numerically first, then check the bounds.
     */
    static final class BoundedScalarType extends Type {
        private final Class<?> javaClass;
        private final long[] intervals;

        BoundedScalarType(String display, Class<?> javaClass, long[] intervals) {
            super(display);
            this.javaClass = javaClass;
            this.intervals = intervals;
        }

        boolean contains(long v) {
            for (int i = 0; i < intervals.length; i += 2) {
                if (v >= intervals[i] && v <= intervals[i + 1]) {
                    return true;
                }
            }
            return false;
        }

        private static long longValue(Object value) {
            return value instanceof Character c ? c : ((Number) value).longValue();
        }

        @Override
        boolean accepts(Object value) {
            if (value == null) {
                return false;
            }
            if (javaClass.isInstance(value)) {
                return contains(longValue(value));
            }
            // Only integral widening (byte -> int, char -> long, ...) keeps the value exact.
            return JavaTypes.isWidening(value.getClass(), javaClass)
                    && !(value instanceof Float
                            || value instanceof Double
                            || value instanceof Float16
                            || value instanceof BFloat16)
                    && contains(longValue(value));
        }

        @Override
        boolean isInstance(Object value) {
            Object java = value instanceof JavaValue wrapper ? wrapper.javaValue() : value;
            return java != null && javaClass.isInstance(java) && contains(longValue(java));
        }

        @Override
        Object convert(Object value) {
            return value != null && !javaClass.isInstance(value)
                    ? JavaTypes.widen(value, javaClass)
                    : value;
        }
    }

    static final class FunctionType extends Type {
        FunctionType(String display) {
            super(display);
        }

        @Override
        boolean accepts(Object value) {
            return value instanceof Callable;
        }
    }

    static final class JavaClassType extends Type {
        private final Class<?> javaClass;

        JavaClassType(String display, Class<?> javaClass) {
            super(display);
            this.javaClass = javaClass;
        }

        @Override
        boolean accepts(Object value) {
            Object java = value instanceof JavaValue wrapper ? wrapper.javaValue() : value;
            if (java == null) {
                return false;
            }
            if (java instanceof DynamicInstance instance) {
                return instance.babbleClass().isJava(javaClass);
            }
            BabbleClass cls = BabbleObjects.babbleClass(java);
            return javaClass.isInstance(java) || (cls != null && cls.isJava(javaClass));
        }

        @Override
        boolean isInstance(Object value) {
            Object java = value instanceof JavaValue wrapper ? wrapper.javaValue() : value;
            if (java == null) {
                return false;
            }
            // What an interpreted instance implements in Java (Comparable included) is not what
            // its Babble class implements.
            if (java instanceof DynamicInstance instance) {
                return instance.babbleClass().isJava(javaClass);
            }
            BabbleClass cls = BabbleObjects.babbleClass(java);
            return JavaTypes.box(javaClass).isInstance(java)
                    || (cls != null && cls.isJava(javaClass));
        }
    }

    static final class NominalType extends Type {
        private final String id;

        NominalType(String display, String id) {
            super(display);
            this.id = id;
        }

        @Override
        boolean accepts(Object value) {
            BabbleClass cls = BabbleObjects.babbleClass(value);
            return cls != null && cls.conformsTo(id);
        }
    }

    static final class BabbleArrayType extends Type {
        private final String typeId;
        private final int dims;

        BabbleArrayType(String display, String typeId, int dims) {
            super(display);
            this.typeId = typeId;
            this.dims = dims;
        }

        @Override
        boolean accepts(Object value) {
            return ArraySupport.matchesBabbleArray(value, typeId, dims);
        }
    }

    static final class NdArrayType extends Type {
        private final int expectedRank; // -1 => any rank >= 1
        private final int[] expectedDims; // null if expectedRank < 0; -1 entries are dynamic
        private final byte expectedHalfKind;
        private final Type backingArrayType;

        NdArrayType(
                String display,
                int expectedRank,
                int[] expectedDims,
                byte expectedHalfKind,
                Type backingArrayType) {
            super(display);
            this.expectedRank = expectedRank;
            this.expectedDims = expectedDims;
            this.expectedHalfKind = expectedHalfKind;
            this.backingArrayType = backingArrayType;
        }

        @Override
        boolean accepts(Object value) {
            Object raw = Values.unwrap(value);
            if (raw == null) {
                return false;
            }
            if (raw.getClass().isArray()) {
                if (expectedRank != -1 && expectedRank != 1) {
                    return false;
                }
                if (expectedRank == 1
                        && expectedDims != null
                        && expectedDims[0] >= 0
                        && java.lang.reflect.Array.getLength(raw) != expectedDims[0]) {
                    return false;
                }
                return backingArrayType == null || backingArrayType.accepts(raw);
            }
            if (raw instanceof NdArray nd) {
                if (expectedRank >= 0) {
                    if (nd.rank() != expectedRank) {
                        return false;
                    }
                    for (int i = 0; i < expectedRank; i++) {
                        if (expectedDims[i] >= 0 && nd.dim(i) != expectedDims[i]) {
                            return false;
                        }
                    }
                }
                if (backingArrayType == null) {
                    return true; // The element type is a type variable.
                }
                if (expectedHalfKind != Slice.HALF_NONE) {
                    return nd.halfKind == expectedHalfKind;
                }
                return nd.halfKind == Slice.HALF_NONE && backingArrayType.accepts(nd.backing);
            }
            return false;
        }
    }

    static final class SliceType extends Type {
        private final int expectedRank; // -1 => any rank >= 1
        private final int[] expectedDims; // null if expectedRank < 0; -1 entries are dynamic
        private final byte expectedHalfKind;
        private final Type backingArrayType;

        SliceType(String display, Type backingArrayType) {
            this(display, 1, new int[] {-1}, detectHalfKind(backingArrayType), backingArrayType);
        }

        SliceType(
                String display,
                int expectedRank,
                int[] expectedDims,
                byte expectedHalfKind,
                Type backingArrayType) {
            super(display);
            this.expectedRank = expectedRank;
            this.expectedDims = expectedDims;
            this.expectedHalfKind = expectedHalfKind;
            this.backingArrayType = backingArrayType;
        }

        private static byte detectHalfKind(Type backingArrayType) {
            if (backingArrayType instanceof JavaClassType jc) {
                if (jc.javaClass == Float16[].class) return Slice.HALF_F16;
                if (jc.javaClass == BFloat16[].class) return Slice.HALF_BF16;
            }
            return Slice.HALF_NONE;
        }

        private boolean matchesBacking(Object backing, byte actualHalfKind) {
            if (backingArrayType == null) {
                return true; // The element type is a type variable.
            }
            if (expectedHalfKind == Slice.HALF_F16) {
                return actualHalfKind == Slice.HALF_F16
                        || (actualHalfKind == Slice.HALF_NONE && backing instanceof Float16[]);
            }
            if (expectedHalfKind == Slice.HALF_BF16) {
                return actualHalfKind == Slice.HALF_BF16
                        || (actualHalfKind == Slice.HALF_NONE && backing instanceof BFloat16[]);
            }
            return actualHalfKind == Slice.HALF_NONE && backingArrayType.accepts(backing);
        }

        @Override
        boolean accepts(Object value) {
            if (value instanceof Slice sl) {
                if (expectedRank != -1 && expectedRank != 1) {
                    return false;
                }
                if (expectedRank == 1 && expectedDims != null && expectedDims[0] >= 0) {
                    if (sl.length != expectedDims[0]) {
                        return false;
                    }
                }
                return matchesBacking(sl.backing, sl.halfKind);
            }
            if (value instanceof NdSlice ns) {
                if (expectedRank >= 0) {
                    if (ns.rank() != expectedRank) {
                        return false;
                    }
                    for (int i = 0; i < expectedRank; i++) {
                        if (expectedDims[i] >= 0 && ns.dim(i) != expectedDims[i]) {
                            return false;
                        }
                    }
                }
                return matchesBacking(ns.backing, ns.halfKind);
            }
            return false;
        }
    }

    /**
     * Runtime tensor descriptor ({@code BIP033-D4}): {@code tensor|<display>|<dtype>:<rank>:<dims>}
     * where {@code dtype} is {@code *} or a {@link DType} Babble name, {@code rank} is {@code -1}
     * (dynamic rank) or an exact rank, and each comma-separated dim is {@code -1} (dynamic) or a
     * non-negative static extent.
     */
    static final class TensorType extends Type {
        private final DType expectedDtype; // null => any dtype
        private final int expectedRank; // -1 => any rank
        private final int[] expectedDims; // null if expectedRank < 0; -1 entries are dynamic

        TensorType(String display, DType expectedDtype, int expectedRank, int[] expectedDims) {
            super(display);
            this.expectedDtype = expectedDtype;
            this.expectedRank = expectedRank;
            this.expectedDims = expectedDims;
        }

        @Override
        boolean accepts(Object value) {
            if (!(value instanceof Tensor t)) {
                return false;
            }
            if (expectedDtype != null && t.dtype() != expectedDtype) {
                return false;
            }
            if (expectedRank >= 0) {
                if (t.rank() != expectedRank) {
                    return false;
                }
                for (int i = 0; i < expectedRank; i++) {
                    if (expectedDims[i] >= 0 && t.dim(i) != expectedDims[i]) {
                        return false;
                    }
                }
            }
            return true;
        }
    }

    static final class NullType extends Type {
        NullType(String display) {
            super(display);
        }

        @Override
        boolean accepts(Object value) {
            return value == null;
        }
    }

    static final class AnyType extends Type {
        AnyType(String display) {
            super(display);
        }

        @Override
        boolean accepts(Object value) {
            return value != null;
        }
    }

    static final class UnionType extends Type {
        private final Type[] members;

        UnionType(String display, Type[] members) {
            super(display);
            this.members = members;
        }

        @Override
        boolean accepts(Object value) {
            for (Type member : members) {
                if (member.accepts(value)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        boolean isInstance(Object value) {
            for (Type member : members) {
                if (member.isInstance(value)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        Object convert(Object value) {
            Type fallback = null;
            for (Type member : members) {
                if (member.accepts(value)) {
                    Object converted = member.convert(value);
                    if (converted == value) {
                        return converted;
                    }
                    if (fallback == null) {
                        fallback = member;
                    }
                }
            }
            return fallback != null ? fallback.convert(value) : value;
        }
    }

    /** An intersection of interfaces (BIP022-D6): a value has it when it has every member. */
    static final class IntersectionType extends Type {
        private final Type[] members;

        IntersectionType(String display, Type[] members) {
            super(display);
            this.members = members;
        }

        @Override
        boolean accepts(Object value) {
            if (Values.isBabbleCallable(Values.unwrap(value))) {
                return false;
            }
            for (Type member : members) {
                if (!member.accepts(value)) {
                    return false;
                }
            }
            return true;
        }

        @Override
        boolean isInstance(Object value) {
            for (Type member : members) {
                if (!member.isInstance(value)) {
                    return false;
                }
            }
            return true;
        }
    }

    static final class NullableAnyType extends Type {
        static final NullableAnyType INSTANCE = new NullableAnyType();

        NullableAnyType() {
            super("any?");
        }

        @Override
        boolean accepts(Object value) {
            return true;
        }
    }

    static final class TupleType extends Type {
        private final Type[] elemTypes;

        TupleType(String display, Type[] elemTypes) {
            super(display);
            this.elemTypes = elemTypes;
        }

        @Override
        boolean accepts(Object value) {
            return isInstance(value);
        }

        @Override
        boolean isInstance(Object value) {
            if (!(value instanceof Tuple t) || t.size() != elemTypes.length) {
                return false;
            }
            Object[] raw = t.rawElements();
            for (int i = 0; i < elemTypes.length; i++) {
                if (!elemTypes[i].isInstance(raw[i])) {
                    return false;
                }
            }
            return true;
        }
    }

    static final class FlagSetType extends Type {
        private final String enumTypeId;

        FlagSetType(String display, String enumTypeId) {
            super(display);
            this.enumTypeId = enumTypeId;
        }

        @Override
        boolean accepts(Object value) {
            return value instanceof BabbleFlagSet fs && fs.enumTypeId().equals(enumTypeId);
        }
    }

    /** Encodes a sub-descriptor so it contains neither {@code ','} nor {@code '|'}. */
    public static String encodeComponent(String component) {
        return component.replace("%", "%25").replace(",", "%2C").replace("|", "%7C");
    }

    static String decodeComponent(String component) {
        return org.babblelang.common.OverloadAltMeta.decodeComponent(component);
    }

    /** Cap on cached parsed type descriptors to prevent unbounded growth in long-lived JVMs. */
    private static final int MAX_CACHED_DESCRIPTORS = 4_096;

    /**
     * The type a descriptor describes, parsed once (skipping ephemeral nominal {@code T<N>} IDs).
     */
    public static Type parse(String descriptor) {
        if (isEphemeralNominal(descriptor)) {
            return doParse(descriptor);
        }
        Type cached = PARSED.get(descriptor);
        if (cached != null) {
            return cached;
        }
        Type parsed = doParse(descriptor);
        if (PARSED.size() >= MAX_CACHED_DESCRIPTORS) {
            return parsed;
        }
        Type existing = PARSED.putIfAbsent(descriptor, parsed);
        return existing != null ? existing : parsed;
    }

    /**
     * Nominal descriptors of non-module scripts embed a monotonically increasing {@code T<N>} ID
     * ({@code babble|<Name>|T17}). Caching them globally would leak memory across long-running
     * {@code -crib} trials ({@code BIP041-D7}).
     */
    private static boolean isEphemeralNominal(String descriptor) {
        return hasEphemeralMarker(descriptor, "|T") || hasEphemeralMarker(descriptor, ":T");
    }

    private static boolean hasEphemeralMarker(String descriptor, String marker) {
        int idx = descriptor.indexOf(marker);
        while (idx >= 0) {
            int p = idx + marker.length();
            if (p < descriptor.length() && Character.isDigit(descriptor.charAt(p))) {
                while (p < descriptor.length() && Character.isDigit(descriptor.charAt(p))) {
                    p++;
                }
                if (p == descriptor.length()
                        || descriptor.charAt(p) == ','
                        || descriptor.charAt(p) == '%') {
                    return true;
                }
            }
            idx = descriptor.indexOf(marker, idx + marker.length());
        }
        return false;
    }

    private static Type doParse(String descriptor) {
        int first = descriptor.indexOf('|');
        int last = descriptor.lastIndexOf('|');
        if (first < 0 || first == last) {
            throw new IllegalArgumentException("Bad type descriptor: " + descriptor);
        }
        String kind = descriptor.substring(0, first);
        String display = descriptor.substring(first + 1, last);
        String payload = descriptor.substring(last + 1);
        return switch (kind) {
            case "byte" -> new Builtin(display, Byte.class);
            case "short" -> new Builtin(display, Short.class);
            case "int" -> new Builtin(display, Integer.class);
            case "long" -> new Builtin(display, Long.class);
            case "float16" -> new Builtin(display, Float16.class);
            case "bfloat16" -> new Builtin(display, BFloat16.class);
            case "float" -> new Builtin(display, Float.class);
            case "double" -> new Builtin(display, Double.class);
            case "bool" -> new Builtin(display, Boolean.class);
            case "char" -> new Builtin(display, Character.class);
            case "string" -> new Builtin(display, String.class);
            case "null" -> new NullType(display);
            case "any" -> new AnyType(display);
            case "nullable_any" -> NullableAnyType.INSTANCE;
            case "tuple" -> {
                if (payload.isEmpty()) {
                    yield new TupleType(display, new Type[0]);
                }
                String[] encoded = payload.split(",", -1);
                Type[] elems = new Type[encoded.length];
                for (int i = 0; i < encoded.length; i++) {
                    elems[i] = parse(decodeComponent(encoded[i]));
                }
                yield new TupleType(display, elems);
            }
            case "bounded" -> parseBounded(display, payload, descriptor);
            case "fn" -> new FunctionType(display);
            case "java" -> new JavaClassType(display, javaClass(payload));
            case "babble" -> new NominalType(display, payload);
            case "babble_array" -> {
                int sep = payload.indexOf(':');
                if (sep <= 0) {
                    throw new IllegalArgumentException(
                            "Bad babble_array descriptor: " + descriptor);
                }
                int dims = Integer.parseInt(payload.substring(0, sep));
                yield new BabbleArrayType(display, payload.substring(sep + 1), dims);
            }
            case "ndarray" -> parseShapedSeq(display, payload, descriptor, false);
            case "slice" ->
                    payload.startsWith("#")
                            ? parseShapedSeq(display, payload.substring(1), descriptor, true)
                            : new SliceType(
                                    display,
                                    payload.isEmpty() ? null : parse(decodeComponent(payload)));
            case "tensor" -> parseTensor(display, payload, descriptor);
            case "flagset" -> new FlagSetType(display, payload);
            case "union" -> {
                String[] encoded = payload.split(",", -1);
                Type[] members = new Type[encoded.length];
                for (int i = 0; i < encoded.length; i++) {
                    members[i] = parse(decodeComponent(encoded[i]));
                }
                yield new UnionType(display, members);
            }
            case "inter" -> {
                String[] encoded = payload.split(",", -1);
                Type[] members = new Type[encoded.length];
                for (int i = 0; i < encoded.length; i++) {
                    members[i] = parse(decodeComponent(encoded[i]));
                }
                yield new IntersectionType(display, members);
            }
            default -> throw new IllegalArgumentException("Bad type descriptor: " + descriptor);
        };
    }

    private static Type parseShapedSeq(
            String display, String payload, String descriptor, boolean isSlice) {
        // Format: <rank>:<d0,d1,...>:<halfKind>:<encodedBacking1DDesc>
        int c1 = payload.indexOf(':');
        int c2 = c1 >= 0 ? payload.indexOf(':', c1 + 1) : -1;
        int c3 = c2 >= 0 ? payload.indexOf(':', c2 + 1) : -1;
        if (c1 <= 0 || c2 <= c1 || c3 <= c2) {
            throw new IllegalArgumentException("Bad shaped seq descriptor: " + descriptor);
        }
        int rank = Integer.parseInt(payload.substring(0, c1));
        int[] dims = null;
        if (rank >= 0) {
            dims = new int[rank];
            String dimPart = payload.substring(c1 + 1, c2);
            if (rank > 0) {
                String[] parts = dimPart.split(",", -1);
                if (parts.length != rank) {
                    throw new IllegalArgumentException("Bad shaped seq descriptor: " + descriptor);
                }
                for (int i = 0; i < rank; i++) {
                    dims[i] = Integer.parseInt(parts[i]);
                }
            }
        }
        byte halfKind = Byte.parseByte(payload.substring(c2 + 1, c3));
        String backingEnc = payload.substring(c3 + 1);
        Type backingType = backingEnc.isEmpty() ? null : parse(decodeComponent(backingEnc));
        return isSlice
                ? new SliceType(display, rank, dims, halfKind, backingType)
                : new NdArrayType(display, rank, dims, halfKind, backingType);
    }

    private static TensorType parseTensor(String display, String payload, String descriptor) {
        if (payload.isEmpty() || "*".equals(payload)) {
            return new TensorType(display, null, -1, null);
        }
        int c1 = payload.indexOf(':');
        int c2 = c1 >= 0 ? payload.indexOf(':', c1 + 1) : -1;
        if (c1 <= 0 || c2 <= c1) {
            throw new IllegalArgumentException("Bad tensor descriptor: " + descriptor);
        }
        String dtypeStr = payload.substring(0, c1);
        DType dtype = "*".equals(dtypeStr) ? null : DType.fromBabbleName(dtypeStr);
        int rank = Integer.parseInt(payload.substring(c1 + 1, c2));
        int[] dims = null;
        if (rank >= 0) {
            dims = new int[rank];
            String dimPart = payload.substring(c2 + 1);
            if (rank > 0) {
                String[] parts = dimPart.split(",", -1);
                if (parts.length != rank) {
                    throw new IllegalArgumentException("Bad tensor descriptor: " + descriptor);
                }
                for (int i = 0; i < rank; i++) {
                    dims[i] = Integer.parseInt(parts[i]);
                }
            }
        }
        return new TensorType(display, dtype, rank, dims);
    }

    private static BoundedScalarType parseBounded(
            String display, String payload, String descriptor) {
        int sep = payload.indexOf(':');
        if (sep <= 0) {
            throw new IllegalArgumentException("Bad bounded descriptor: " + descriptor);
        }
        Class<?> javaClass =
                switch (payload.substring(0, sep)) {
                    case "byte" -> Byte.class;
                    case "short" -> Short.class;
                    case "char" -> Character.class;
                    case "int" -> Integer.class;
                    case "long" -> Long.class;
                    default ->
                            throw new IllegalArgumentException(
                                    "Bad bounded descriptor: " + descriptor);
                };
        String[] parts = payload.substring(sep + 1).split(";", -1);
        long[] intervals = new long[parts.length * 2];
        for (int i = 0; i < parts.length; i++) {
            int dots = parts[i].indexOf("..", 1);
            intervals[2 * i] = Long.parseLong(parts[i].substring(0, dots));
            intervals[2 * i + 1] = Long.parseLong(parts[i].substring(dots + 2));
        }
        return new BoundedScalarType(display, javaClass, intervals);
    }

    private static Class<?> javaClass(String name) {
        try {
            return Class.forName(name, false, Types.class.getClassLoader());
        } catch (ClassNotFoundException e) {
            throw new IllegalArgumentException("Unknown class in a type descriptor: " + name, e);
        }
    }

    /** Checks a value against a declared type, and returns what to store. */
    public static Object check(Object value, Type type) {
        if (!type.accepts(value)) {
            String got = describe(value);
            if (type instanceof TensorType && value instanceof Tensor) {
                throw new TensorShapeException(
                        "Tensor shape mismatch: expected " + type + ", got " + got);
            }
            BabbleClass cls =
                    type instanceof NominalType && got.equals(type.toString())
                            ? BabbleObjects.babbleClass(value)
                            : null;
            if (type instanceof NominalType nominal && cls != null) {
                // Two classes of one name, as two modules may define: their ids tell which.
                got += " (expected " + nominal.id + ", got " + cls.shape().id() + ")";
            }
            throw new BabbleException("Type error: expected " + type + ", got " + got);
        }
        return type.convert(value);
    }

    /** The same, by descriptor: no check for a null one. */
    public static Object check(Object value, String descriptor) {
        return descriptor == null ? value : check(value, parse(descriptor));
    }

    /**
     * Exact runtime type test for {@code is}: null descriptor means {@code any?}, matching
     * everything.
     */
    public static boolean matches(Object value, String descriptor) {
        return descriptor == null || parse(descriptor).isInstance(value);
    }

    /** What a value is, in the words of the type checker. */
    public static String describe(Object value) {
        if (value instanceof JavaValue wrapper) {
            value = wrapper.javaValue();
        }
        if (value == null) {
            return "null";
        }
        if (value instanceof Byte) {
            return "byte";
        }
        if (value instanceof Short) {
            return "short";
        }
        if (value instanceof Integer) {
            return "int";
        }
        if (value instanceof Long) {
            return "long";
        }
        if (value instanceof Float16) {
            return "float16";
        }
        if (value instanceof BFloat16) {
            return "bfloat16";
        }
        if (value instanceof Float) {
            return "float";
        }
        if (value instanceof Double) {
            return "double";
        }
        if (value instanceof Boolean) {
            return "bool";
        }
        if (value instanceof Character) {
            return "char";
        }
        if (value instanceof String) {
            return "string";
        }
        BabbleClass cls = BabbleObjects.babbleClass(value);
        if (cls != null) {
            return cls.name();
        }
        if (value instanceof BabbleType type) {
            return type.toString();
        }
        if (value instanceof Callable) {
            return "function";
        }
        if (value instanceof Tuple) {
            return "tuple";
        }
        if (value instanceof Tensor t) {
            StringBuilder sb = new StringBuilder("tensor of (");
            sb.append(t.dtype().babbleName());
            for (int i = 0; i < t.rank(); i++) {
                sb.append(", ").append(t.dim(i));
            }
            sb.append(')');
            return sb.toString();
        }
        if (value instanceof Slice sl) {
            String elem =
                    sl.halfKind == Slice.HALF_F16
                            ? "float16"
                            : sl.halfKind == Slice.HALF_BF16
                                    ? "bfloat16"
                                    : describeArrayComponent(
                                            sl.backing.getClass().getComponentType());
            return "slice of " + elem;
        }
        if (value instanceof NdSlice ns) {
            StringBuilder sb = new StringBuilder("slice of (").append(ns.describeElement());
            for (int i = 0; i < ns.rank(); i++) {
                sb.append(", ").append(ns.dim(i));
            }
            return sb.append(')').toString();
        }
        if (value instanceof NdArray nd) {
            StringBuilder sb = new StringBuilder("array of (").append(nd.describeElement());
            for (int i = 0; i < nd.rank(); i++) {
                sb.append(", ").append(nd.dim(i));
            }
            return sb.append(')').toString();
        }
        if (value instanceof BabbleFlagSet fs) {
            return "flagset of " + fs.schema().enumName();
        }
        if (value.getClass().isArray()) {
            return describeArray(value.getClass());
        }
        return value.getClass().getName();
    }

    private static final Map<Class<?>, String> ARRAY_COMPONENT_NAMES =
            Map.ofEntries(
                    Map.entry(byte.class, "byte"),
                    Map.entry(short.class, "short"),
                    Map.entry(int.class, "int"),
                    Map.entry(long.class, "long"),
                    Map.entry(float.class, "float"),
                    Map.entry(double.class, "double"),
                    Map.entry(boolean.class, "bool"),
                    Map.entry(char.class, "char"),
                    Map.entry(Byte.class, "byte?"),
                    Map.entry(Short.class, "short?"),
                    Map.entry(Integer.class, "int?"),
                    Map.entry(Long.class, "long?"),
                    Map.entry(Float16.class, "float16"),
                    Map.entry(BFloat16.class, "bfloat16"),
                    Map.entry(Float.class, "float?"),
                    Map.entry(Double.class, "double?"),
                    Map.entry(Boolean.class, "bool?"),
                    Map.entry(Character.class, "char?"),
                    Map.entry(String.class, "string"),
                    Map.entry(Tensor.class, "tensor"),
                    Map.entry(BabbleFlagSet.class, "flagset"),
                    Map.entry(Object.class, "any"),
                    Map.entry(DynamicInstance.class, "any"));

    private static String describeArray(Class<?> arrayClass) {
        Class<?> comp = arrayClass.getComponentType();
        if (comp.isArray()) {
            return "array of (" + describeArray(comp) + ")";
        }
        return "array of " + describeArrayComponent(comp);
    }

    static String describeComponent(Class<?> comp) {
        return describeArrayComponent(comp);
    }

    private static String describeArrayComponent(Class<?> comp) {
        String named = ARRAY_COMPONENT_NAMES.get(comp);
        if (named != null) {
            return named;
        }
        if (BabbleObjects.isCompiledClass(comp)) {
            return "any";
        }
        String canonical = comp.getCanonicalName();
        return canonical != null ? canonical : comp.getName();
    }

    /**
     * Whether a non-null Java parameter of erased class {@code javaParam} on a {@code default} Java
     * interface method can match a Babble parameter with runtime check {@code descriptor} (so e.g.
     * {@code Collection.toArray(IntFunction)} stays on Java's {@code default} overload when Babble
     * implements {@code toArray(array of ...)}).
     */
    public static boolean canAcceptJavaParamClass(String descriptor, Class<?> javaParam) {
        return descriptor == null
                || javaParam == Object.class
                || canAcceptJavaType(parse(descriptor), javaParam);
    }

    /** {@code CONSTANT_Dynamic} bootstrap materializing a parsed {@link Type} lazily. */
    public static Type constant(
            java.lang.invoke.MethodHandles.Lookup lookup,
            String name,
            Class<Type> type,
            String descriptor) {
        return parse(descriptor);
    }

    private static boolean canAcceptJavaType(Type type, Class<?> javaParam) {
        Class<?> boxed = JavaTypes.box(javaParam);
        return switch (type) {
            case AnyType ignored -> true;
            case NullableAnyType ignored -> true;
            case TupleType ignored ->
                    Tuple.class.isAssignableFrom(boxed) || boxed.isAssignableFrom(Tuple.class);
            case NullType ignored -> !javaParam.isPrimitive();
            case UnionType u ->
                    java.util.Arrays.stream(u.members)
                            .anyMatch(m -> canAcceptJavaType(m, javaParam));
            case IntersectionType inter ->
                    java.util.Arrays.stream(inter.members)
                            .allMatch(m -> canAcceptJavaType(m, javaParam));
            case Builtin b ->
                    b.javaClass.isAssignableFrom(boxed) || JavaTypes.isWidening(boxed, b.javaClass);
            // A bounded parameter never accepts every value of a Java parameter class.
            case BoundedScalarType ignored -> false;
            case FunctionType ignored ->
                    Callable.class.isAssignableFrom(boxed)
                            || boxed.isAssignableFrom(Callable.class);
            case NominalType ignored ->
                    !javaParam.isPrimitive() && !javaParam.isArray() && boxed.isInterface();
            case BabbleArrayType ignored ->
                    boxed.isAssignableFrom(Object[].class) || boxed.isArray();
            case NdArrayType nd ->
                    nd.expectedRank == 1
                            ? boxed.isAssignableFrom(Object[].class) || boxed.isArray()
                            : NdArray.class.isAssignableFrom(boxed)
                                    || boxed.isAssignableFrom(NdArray.class)
                                    || (nd.expectedRank < 0 && boxed.isArray());
            case SliceType sl ->
                    sl.expectedRank == 1
                            ? Slice.class.isAssignableFrom(boxed)
                                    || boxed.isAssignableFrom(Slice.class)
                            : NdSlice.class.isAssignableFrom(boxed)
                                    || boxed.isAssignableFrom(NdSlice.class)
                                    || (sl.expectedRank < 0
                                            && (Slice.class.isAssignableFrom(boxed)
                                                    || boxed.isAssignableFrom(Slice.class)));
            case TensorType ignored ->
                    Tensor.class.isAssignableFrom(boxed) || boxed.isAssignableFrom(Tensor.class);
            case FlagSetType ignored ->
                    BabbleFlagSet.class.isAssignableFrom(boxed)
                            || boxed.isAssignableFrom(BabbleFlagSet.class);
            case JavaClassType j ->
                    j.javaClass.isAssignableFrom(boxed)
                            || boxed.isAssignableFrom(j.javaClass)
                            || (boxed.isInterface() && j.javaClass.isInterface());
        };
    }
}
