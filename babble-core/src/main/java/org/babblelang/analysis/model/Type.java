package org.babblelang.analysis.model;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

/** A static type, as the type checker computes it (see BIP008). */
public sealed interface Type {
    /** The built-in types, and the special ones. */
    record Simple(String name, Class<?> javaClass) implements Type {
        @Override
        public String toString() {
            return name;
        }
    }

    /**
     * Internal sentinel for an expression or declaration whose type failed to resolve (never a
     * language type).
     */
    Simple ERROR = new Simple("<error>", null);

    /**
     * The sound non-null top type: assignable from every non-null type, usable only once narrowed
     * or cast.
     */
    Simple ANY = new Simple("any", Object.class);

    /** The type of an expression that never yields a value: {@code return}. */
    Simple NOTHING = new Simple("nothing", null);

    Simple NULL = new Simple("null", null);
    Simple BYTE = new Simple("byte", Byte.class);
    Simple SHORT = new Simple("short", Short.class);
    Simple INT = new Simple("int", Integer.class);
    Simple LONG = new Simple("long", Long.class);
    Simple FLOAT16 = new Simple("float16", org.babblelang.runtime.jvm.Float16.class);
    Simple BFLOAT16 = new Simple("bfloat16", org.babblelang.runtime.jvm.BFloat16.class);
    Simple FLOAT = new Simple("float", Float.class);
    Simple DOUBLE = new Simple("double", Double.class);
    Simple BOOL = new Simple("bool", Boolean.class);
    Simple CHAR = new Simple("char", Character.class);
    Simple STRING = new Simple("string", String.class);

    /** Built-in erased structural marker interface for cross-thread ownership transfer (BIP043). */
    Simple SEND = new Simple("Send", Object.class);

    /** Built-in erased structural marker interface for safe concurrent shared access (BIP043). */
    Simple SYNC = new Simple("Sync", Object.class);

    /**
     * Non-negative 32-bit integer {@code int(>= 0)}, the type-level synonym for {@code dim} ({@code
     * BIP079-D1}).
     */
    BoundedScalar NONNEG_INT =
            new BoundedScalar(INT, PrimitiveKind.INT, IntBounds.NON_NEGATIVE_INT);

    /**
     * Whether {@code t} is a statically non-negative {@code int} usable as a path-dependent {@code
     * dim} ({@code BIP079-D1}).
     */
    static boolean isDimCompatible(Type t) {
        return t instanceof BoundedScalar bs
                && bs.kind() == PrimitiveKind.INT
                && bs.bounds().min() >= 0L;
    }

    /**
     * A discrete integral or character scalar type refined by non-empty, non-full {@link IntBounds}
     * ({@code BIP047-D9}, {@code BIP047-D10}). Normalized via {@link #bounded(Simple, IntBounds)}
     * so full bounds collapse to {@code base} ({@link #BYTE}, {@link #SHORT}, {@link #CHAR}, {@link
     * #INT}, {@link #LONG}).
     */
    record BoundedScalar(Simple base, PrimitiveKind kind, IntBounds bounds) implements Type {
        public BoundedScalar {
            if (!IntBounds.isDiscreteIntegral(kind)) {
                throw new IllegalArgumentException("Not a discrete scalar kind: " + kind);
            }
            if (bounds == null || bounds.isFull(kind)) {
                throw new IllegalArgumentException(
                        "BoundedScalar requires non-null, non-full bounds for "
                                + kind
                                + ": "
                                + bounds);
            }
            if (bounds.min() < IntBounds.minValue(kind)
                    || bounds.max() > IntBounds.maxValue(kind)) {
                throw new IllegalArgumentException("Bounds " + bounds + " exceed range of " + kind);
            }
        }

        @Override
        public String toString() {
            return bounds.formatSurface(kind);
        }
    }

    /** Returns the unrefined discrete scalar {@link Simple} type for {@code kind}. */
    static Simple discreteSimpleOfKind(PrimitiveKind kind) {
        return switch (kind) {
            case BYTE -> BYTE;
            case SHORT -> SHORT;
            case CHAR -> CHAR;
            case INT -> INT;
            case LONG -> LONG;
            default -> throw new IllegalArgumentException("Not a discrete scalar kind: " + kind);
        };
    }

    /**
     * Constructs a normalized bounded scalar over {@code base}: clamps {@code bounds} to {@code
     * base}'s range, returning {@link #NOTHING} when empty and {@code base} when full.
     */
    static Type bounded(Simple base, IntBounds bounds) {
        PrimitiveKind kind = PrimitiveKind.of(base);
        if (!IntBounds.isDiscreteIntegral(kind)) {
            throw new IllegalArgumentException("Not a discrete scalar base: " + base);
        }
        IntBounds clamped = IntBounds.meet(bounds, IntBounds.full(kind));
        if (clamped == null) {
            return NOTHING;
        }
        if (clamped.isFull(kind)) {
            return base;
        }
        return new BoundedScalar(base, kind, clamped);
    }

    /** Constructs a normalized bounded scalar for {@code kind}. */
    static Type bounded(PrimitiveKind kind, IntBounds bounds) {
        return bounded(discreteSimpleOfKind(kind), bounds);
    }

    /** Strips top-level scalar bounds ({@code int(> 0) -> int}); leaves other types unchanged. */
    static Type unrefined(Type type) {
        return type instanceof BoundedScalar bs ? bs.base() : type;
    }

    /** Whether {@code type} is or recursively contains a {@link BoundedScalar}. */
    static boolean containsBoundedScalar(Type type) {
        return type != null && anyMatch(type, BoundedScalar.class::isInstance);
    }

    /**
     * Exact {@link IntBounds} of {@code type} when {@code type} is a discrete scalar, a {@link
     * BoundedScalar}, or a non-null {@link Union} of discrete scalars sharing one base kind;
     * otherwise {@code null}.
     */
    static IntBounds effectiveIntBounds(Type type) {
        if (type instanceof BoundedScalar bs) {
            return bs.bounds();
        }
        if (type instanceof Simple) {
            PrimitiveKind kind = PrimitiveKind.of(type);
            return IntBounds.full(kind);
        }
        if (type instanceof Union u && !u.members().isEmpty()) {
            PrimitiveKind shared = null;
            IntBounds acc = null;
            for (Type m : u.members()) {
                PrimitiveKind mk =
                        m instanceof BoundedScalar bs
                                ? bs.kind()
                                : (m instanceof Simple ? PrimitiveKind.of(m) : PrimitiveKind.NONE);
                if (!IntBounds.isDiscreteIntegral(mk)) {
                    return null;
                }
                if (shared == null) {
                    shared = mk;
                } else if (shared != mk) {
                    return null;
                }
                IntBounds mb = m instanceof BoundedScalar bs ? bs.bounds() : IntBounds.full(mk);
                acc = acc == null ? mb : IntBounds.join(acc, mb);
            }
            return acc;
        }
        return null;
    }

    static boolean isParallelMarker(Type type) {
        return type == SEND || type == SYNC;
    }

    static boolean containsParallelMarker(Type type) {
        if (type == null) {
            return false;
        }
        if (isParallelMarker(type)) {
            return true;
        }
        if (type instanceof Union u) {
            for (Type m : u.members()) {
                if (containsParallelMarker(m)) {
                    return true;
                }
            }
        }
        if (type instanceof Intersection i) {
            for (Type m : i.members()) {
                if (containsParallelMarker(m)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Position in the strict widening chain {@code byte < short < int < long < float < double}, or
     * -1.
     */
    static int numericRank(Type type) {
        type = unrefined(type);
        if (type == BYTE) return 0;
        if (type == SHORT) return 1;
        if (type == INT) return 2;
        if (type == LONG) return 3;
        if (type == FLOAT) return 4;
        if (type == DOUBLE) return 5;
        return -1;
    }

    static Simple numericOfRank(int rank) {
        return switch (rank) {
            case 0 -> BYTE;
            case 1 -> SHORT;
            case 2 -> INT;
            case 3 -> LONG;
            case 4 -> FLOAT;
            case 5 -> DOUBLE;
            default -> throw new IllegalArgumentException("Invalid numeric rank: " + rank);
        };
    }

    static boolean isHalfFloat(Type type) {
        type = unrefined(type);
        return type == FLOAT16 || type == BFLOAT16;
    }

    static boolean isFloatingScalar(Type type) {
        type = unrefined(type);
        return type == FLOAT16 || type == BFLOAT16 || type == FLOAT || type == DOUBLE;
    }

    static boolean isNumericScalar(Type type) {
        return numericRank(type) >= 0 || isHalfFloat(type);
    }

    /**
     * Whether {@code from} widens implicitly to {@code to} in the scalar DAG ({@code BIP033-D7}):
     * {@code byte -> short -> int -> long -> float -> double}, {@code float16 -> float -> double},
     * {@code bfloat16 -> float -> double}.
     */
    static boolean isWideningNumeric(Type from, Type to) {
        from = unrefined(from);
        to = unrefined(to);
        if (from == to) {
            return isNumericScalar(from);
        }
        if (from == FLOAT16 || from == BFLOAT16) {
            return to == FLOAT || to == DOUBLE;
        }
        int rf = numericRank(from);
        int rt = numericRank(to);
        return rf >= 0 && rt >= 0 && rf < rt;
    }

    static boolean isIntegralScalar(Type type) {
        type = unrefined(type);
        return type == BYTE || type == SHORT || type == INT || type == LONG;
    }

    static boolean isDiscreteRangeElement(Type type) {
        type = unrefined(type);
        return type == BYTE
                || type == SHORT
                || type == INT
                || type == LONG
                || type == CHAR
                || (type instanceof Instance inst && inst.descriptor().isEnum());
    }

    static Type rangeElement(Type type) {
        if (type instanceof JavaInstance ji
                && ji.type() == org.babblelang.runtime.jvm.Range.class) {
            return ji.typeArguments().isEmpty() ? ANY : ji.typeArguments().get(0);
        }
        return null;
    }

    static boolean isPrimitiveScalar(Type type) {
        type = unrefined(type);
        return isNumericScalar(type) || type == BOOL || type == CHAR;
    }

    static boolean isCoreScalar(Type type) {
        type = unrefined(type);
        return isNumericScalar(type) || type == BOOL || type == CHAR || type == STRING;
    }

    /**
     * A union of distinct non-union, non-nothing, non-error types (with {@code null}, if present,
     * last).
     */
    record Union(List<Type> members) implements Type {
        @Override
        public String toString() {
            if (members.size() == 2 && members.get(1) == NULL) {
                Type base = members.get(0);
                return (base instanceof Function
                                        || base instanceof Intersection
                                        || base instanceof Array
                                ? "(" + base + ")"
                                : base.toString())
                        + "?";
            }
            return members.stream()
                    .map(m -> m instanceof Function ? "(" + m + ")" : m.toString())
                    .collect(Collectors.joining(" | "));
        }
    }

    /** The universal nullable top type {@code any?}. */
    Type NULLABLE_ANY = new Union(List.of(ANY, NULL));

    /**
     * An intersection of interface types (BIP022): the values that are all of its members. Built by
     * {@link #intersection}, so it has at least two distinct members, none of them an intersection,
     * {@code any} or a type another member implies; a member may be a union of interfaces, which
     * relations distribute (BIP022-D2).
     */
    record Intersection(List<Type> members) implements Type {
        @Override
        public String toString() {
            return members.stream()
                    .map(m ->
                            m instanceof Union || m instanceof Function
                                    ? "(" + m + ")"
                                    : m.toString())
                    .collect(Collectors.joining(" & "));
        }
    }

    static Type intersection(Type... types) {
        return intersection(Arrays.asList(types));
    }

    /**
     * The normal form of an intersection (BIP022-D2): nested intersections flattened, {@code any}
     * and duplicates dropped, and a member another member implies dropped ({@code Shape & Base} is
     * {@code Shape} when {@code Shape extends Base}); one member left is that member.
     */
    static Type intersection(Collection<? extends Type> types) {
        List<Type> flat = new ArrayList<>();
        for (Type t : types) {
            if (t == ERROR || t == NOTHING) {
                return t;
            }
            if (t instanceof Intersection i) {
                flat.addAll(i.members());
            } else if (t != ANY) {
                flat.add(t);
            }
        }
        List<Type> kept = new ArrayList<>(flat.size());
        for (int i = 0; i < flat.size(); i++) {
            Type candidate = flat.get(i);
            boolean redundant = false;
            for (int j = 0; j < flat.size() && !redundant; j++) {
                if (i == j) {
                    continue;
                }
                Type other = flat.get(j);
                redundant = other.equals(candidate) ? j < i : impliesNominally(other, candidate);
            }
            if (!redundant) {
                kept.add(candidate);
            }
        }
        if (kept.isEmpty()) {
            return ANY;
        }
        return kept.size() == 1 ? kept.get(0) : new Intersection(List.copyOf(kept));
    }

    /**
     * Whether every value of {@code sub} is a {@code sup}, by declared interfaces alone (no type
     * arguments on {@code sup}).
     */
    private static boolean impliesNominally(Type sub, Type sup) {
        if (sub == SYNC && sup == SEND) {
            return true;
        }
        if (sub instanceof Instance s && sup instanceof Instance t && t.typeArguments().isEmpty()) {
            return s.descriptor() != t.descriptor() && s.descriptor().isSubtypeOf(t.descriptor());
        }
        if (sub instanceof JavaInstance s
                && sup instanceof JavaInstance t
                && t.typeArguments().isEmpty()) {
            return s.type() != t.type() && t.type().isAssignableFrom(s.type());
        }
        return false;
    }

    /** Default stored capability list ({@code CONST_SHARED}) for {@code size} type arguments. */
    static List<Capability> defaultStoredCaps(int size) {
        return size == 0 ? List.of() : java.util.Collections.nCopies(size, Capability.CONST_SHARED);
    }

    /** Normalizes a type-argument capability list to match {@code args.size()}. */
    static List<Capability> normalizeCaps(List<Type> args, List<Capability> caps) {
        int n = args.size();
        if (n == 0) {
            return List.of();
        }
        if (caps == null || caps.isEmpty()) {
            return defaultStoredCaps(n);
        }
        if (caps.size() == n) {
            return List.copyOf(caps);
        }
        List<Capability> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            out.add(i < caps.size() && caps.get(i) != null ? caps.get(i) : Capability.CONST_SHARED);
        }
        return List.copyOf(out);
    }

    private static String formatTypeArg(Type t, Capability cap) {
        String prefix =
                cap == null || cap == Capability.CONST_SHARED ? "" : cap.surfacePrefixStored();
        return prefix + t;
    }

    private static String formatTypeArgs(List<Type> args, List<Capability> caps) {
        StringBuilder sb = new StringBuilder("(");
        for (int i = 0; i < args.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            Capability cap = i < caps.size() ? caps.get(i) : Capability.CONST_SHARED;
            sb.append(formatTypeArg(args.get(i), cap));
        }
        sb.append(")");
        return sb.toString();
    }

    /** One slot of a structural {@link Tuple} type, either a single element or a spliced pack. */
    record TupleElem(Type type, Capability capability, boolean spread) {
        public TupleElem {
            capability = capability != null ? capability : Capability.CONST_SHARED;
        }

        public TupleElem(Type type) {
            this(type, Capability.CONST_SHARED, false);
        }

        public TupleElem(Type type, Capability capability) {
            this(type, capability, false);
        }

        public TupleElem withType(Type newType) {
            return newType == type ? this : new TupleElem(newType, capability, spread);
        }

        public TupleElem withCapability(Capability newCap) {
            return newCap == capability ? this : new TupleElem(type, newCap, spread);
        }

        @Override
        public String toString() {
            String prefix =
                    capability == Capability.CONST_SHARED ? "" : capability.surfacePrefixStored();
            if (!spread) {
                return prefix + type;
            }
            boolean needsParens =
                    type instanceof Union
                            || type instanceof Intersection
                            || type instanceof Function;
            return prefix + (needsParens ? "(" + type + ")" : type) + "...";
        }
    }

    /** A structural product type {@code tuple of (T0, ..., Tn-1)} (BIP059). */
    record Tuple(List<TupleElem> elements) implements Type {
        public static final Tuple EMPTY = new Tuple(List.of());

        public Tuple {
            elements = normalizeElements(elements);
        }

        public static Tuple of(List<Type> elementTypes) {
            if (elementTypes == null || elementTypes.isEmpty()) {
                return EMPTY;
            }
            List<TupleElem> out = new ArrayList<>(elementTypes.size());
            for (Type t : elementTypes) {
                out.add(new TupleElem(t, Capability.CONST_SHARED, false));
            }
            return new Tuple(out);
        }

        public static Tuple of(Type... elementTypes) {
            return of(Arrays.asList(elementTypes));
        }

        private static List<TupleElem> normalizeElements(List<TupleElem> raw) {
            if (raw == null || raw.isEmpty()) {
                return List.of();
            }
            boolean needsFlatten = false;
            for (TupleElem e : raw) {
                if (e.spread() && e.type() instanceof Tuple) {
                    needsFlatten = true;
                    break;
                }
            }
            if (!needsFlatten) {
                return List.copyOf(raw);
            }
            List<TupleElem> flat = new ArrayList<>(raw.size());
            for (TupleElem e : raw) {
                if (e.spread() && e.type() instanceof Tuple inner) {
                    flat.addAll(inner.elements());
                } else {
                    flat.add(e);
                }
            }
            return List.copyOf(flat);
        }

        public boolean isConcrete() {
            for (TupleElem e : elements) {
                if (e.spread()) {
                    return false;
                }
            }
            return true;
        }

        public int size() {
            return elements.size();
        }

        public int fixedPrefixCount() {
            int n = 0;
            while (n < elements.size() && !elements.get(n).spread()) {
                n++;
            }
            return n;
        }

        public int fixedSuffixCount() {
            int lastSpread = -1;
            for (int i = elements.size() - 1; i >= 0; i--) {
                if (elements.get(i).spread()) {
                    lastSpread = i;
                    break;
                }
            }
            return lastSpread < 0 ? 0 : elements.size() - 1 - lastSpread;
        }

        public int minArity() {
            int count = 0;
            for (TupleElem e : elements) {
                if (!e.spread()) {
                    count++;
                }
            }
            return count;
        }

        public int spreadCount() {
            int count = 0;
            for (TupleElem e : elements) {
                if (e.spread()) {
                    count++;
                }
            }
            return count;
        }

        public Type elementUnion() {
            if (elements.isEmpty()) {
                return NOTHING;
            }
            List<Type> types = new ArrayList<>(elements.size());
            for (TupleElem e : elements) {
                if (e.spread() && e.type() instanceof TypeVar tv) {
                    types.add(tv.effectiveBound());
                } else {
                    types.add(e.type());
                }
            }
            return union(types);
        }

        @Override
        public String toString() {
            return "tuple of ("
                    + elements.stream().map(TupleElem::toString).collect(Collectors.joining(", "))
                    + ")";
        }
    }

    /** A JVM array {@code array of T} (BIP020-D1) with stored/view element capability (BIP053). */
    record Array(Type element, Capability elementCapability) implements Type {
        public Array {
            elementCapability =
                    elementCapability != null ? elementCapability : Capability.CONST_SHARED;
        }

        public Array(Type element) {
            this(element, Capability.CONST_SHARED);
        }

        public Array withCapability(Capability cap) {
            return cap == elementCapability ? this : new Array(element, cap);
        }

        @Override
        public String toString() {
            String prefix =
                    elementCapability == Capability.CONST_SHARED
                            ? ""
                            : elementCapability.surfacePrefixStored();
            return "array of " + prefix + formatElement(element);
        }

        static String formatElement(Type t) {
            return isSimpleElement(t) ? t.toString() : "(" + t + ")";
        }

        private static boolean isSimpleElement(Type t) {
            return switch (t) {
                case Simple ignored -> true;
                case BoundedScalar ignored -> true;
                case TypeVar ignored -> true;
                case Instance i -> i.typeArguments().isEmpty();
                case JavaInstance j -> j.typeArguments().isEmpty();
                case CoreCollection c -> c.typeArguments().isEmpty();
                case Union u ->
                        u.members().size() == 2
                                && u.members().get(1) == NULL
                                && isSimpleElement(u.members().get(0));
                default -> false;
            };
        }
    }

    /**
     * Zero-copy borrowed 1-D sub-view {@code slice of T} ({@code BIP078-D2}) with stored/view
     * element capability. Always {@code borrowed} (non-escaping).
     */
    record Slice(Type element, Capability elementCapability) implements Type {
        public Slice {
            elementCapability =
                    elementCapability != null ? elementCapability : Capability.CONST_SHARED;
        }

        public Slice(Type element) {
            this(element, Capability.CONST_SHARED);
        }

        public Slice withCapability(Capability cap) {
            return cap == elementCapability ? this : new Slice(element, cap);
        }

        @Override
        public String toString() {
            String prefix =
                    elementCapability == Capability.CONST_SHARED
                            ? ""
                            : elementCapability.surfacePrefixStored();
            return "slice of " + prefix + Array.formatElement(element);
        }
    }

    /** Immutable dense tensor type {@code tensor of (T, ...)} ({@code BIP033}). */
    record Tensor(Type element, TensorShape shape) implements Type {
        public Tensor {
            shape = shape != null ? shape : TensorShape.SCALAR;
        }

        @Override
        public String toString() {
            return TensorShape.formatTensor(element, shape);
        }
    }

    /** Core tensor factory value {@code tensor of (T, ...)} ({@code BIP033}). */
    record CoreTensor(Type element, TensorShape shape) implements Type {
        public CoreTensor {
            shape = shape != null ? shape : TensorShape.SCALAR;
        }

        @Override
        public String toString() {
            return TensorShape.formatTensor(element, shape);
        }
    }

    /**
     * Mutable typed tensor builder returned by {@code (tensor of (...)).builder()} ({@code
     * BIP033-D8}).
     */
    record TensorBuilder(Type element, TensorShape shape) implements Type {
        public TensorBuilder {
            shape = shape != null ? shape : TensorShape.SCALAR;
        }

        @Override
        public String toString() {
            return "TensorBuilder of (" + element + ", " + shape.format() + ")";
        }
    }

    /**
     * Uninvoked method/factory reference on {@code tensor}, {@code tensor of (...)}, a tensor
     * value, or a {@link TensorBuilder} ({@code BIP033}). Resolved at call sites by {@code
     * TensorCallTyping}.
     */
    record TensorMethod(Type receiver, String name, TensorShape explicitShape, Type explicitDType)
            implements Type {
        @Override
        public String toString() {
            return receiver + "." + name;
        }
    }

    /** Type-level dimension argument wrapping a {@link TensorShape.DimExpr} ({@code BIP033}). */
    record DimArg(TensorShape.DimExpr dim, String label) implements Type {
        public DimArg(TensorShape.DimExpr dim) {
            this(dim, null);
        }

        @Override
        public String toString() {
            return label != null ? label + ": " + dim.format() : dim.format();
        }
    }

    /** Type-level shape argument wrapping a {@link TensorShape} ({@code BIP033}). */
    record ShapeArg(TensorShape shape) implements Type {
        @Override
        public String toString() {
            return shape.format();
        }
    }

    /** Opaque identity key for type variables without retaining AST nodes. */
    final class SymbolId {
        private final String label;

        public SymbolId(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    /**
     * A Babble generic type parameter declared on a class, interface, type alias, function
     * def/literal, or function type.
     */
    final class TypeVar implements Type {
        public enum Kind {
            TYPE,
            DIM,
            SHAPE
        }

        private final SymbolId owner;
        private final String name;
        private final int index;
        private final boolean variadic;
        private final Kind kind;
        private volatile Type bound;

        public TypeVar(SymbolId owner, String name, int index) {
            this(owner, name, index, null, false, Kind.TYPE);
        }

        public TypeVar(SymbolId owner, String name, int index, Type bound) {
            this(owner, name, index, bound, false, Kind.TYPE);
        }

        public TypeVar(SymbolId owner, String name, int index, Type bound, boolean variadic) {
            this(owner, name, index, bound, variadic, Kind.TYPE);
        }

        public TypeVar(
                SymbolId owner, String name, int index, Type bound, boolean variadic, Kind kind) {
            this.owner = owner;
            this.name = name;
            this.index = index;
            this.bound = bound;
            this.variadic = variadic;
            this.kind = kind != null ? kind : Kind.TYPE;
        }

        public Kind kind() {
            return kind;
        }

        public boolean isDim() {
            return kind == Kind.DIM;
        }

        public boolean isShape() {
            return kind == Kind.SHAPE;
        }

        public boolean isVariadic() {
            return variadic;
        }

        public SymbolId owner() {
            return owner;
        }

        public String name() {
            return name;
        }

        public int index() {
            return index;
        }

        /**
         * Declared upper bound, or null when unbounded (effective bound {@link Type#NULLABLE_ANY}).
         */
        public Type bound() {
            return bound;
        }

        public Type effectiveBound() {
            return bound != null ? bound : NULLABLE_ANY;
        }

        public void setBound(Type bound) {
            this.bound = bound;
        }

        @Override
        public boolean equals(Object o) {
            return this == o
                    || (o instanceof TypeVar other
                            && index == other.index
                            && java.util.Objects.equals(owner, other.owner)
                            && java.util.Objects.equals(name, other.name));
        }

        @Override
        public int hashCode() {
            return java.util.Objects.hash(owner, name, index);
        }

        @Override
        public String toString() {
            return name;
        }
    }

    /**
     * A parameter of a function type: its name and 2×3 {@link Capability} are part of the type
     * ({@code BIP053-D10}, {@code BIP053-D14}).
     */
    record Parameter(
            String name,
            Type type,
            boolean optional,
            boolean keywordOnly,
            boolean rest,
            boolean packRest,
            Capability capability) {
        public Parameter {
            capability = capability != null ? capability : Capability.CONST_BORROWED;
        }

        public Parameter(
                String name,
                Type type,
                boolean optional,
                boolean keywordOnly,
                boolean rest,
                Capability capability) {
            this(name, type, optional, keywordOnly, rest, false, capability);
        }

        public Parameter(String name, Type type, boolean optional) {
            this(name, type, optional, false, false, false, Capability.CONST_BORROWED);
        }

        public Parameter(
                String name,
                Type type,
                boolean optional,
                boolean keywordOnly,
                boolean rest,
                boolean mut,
                boolean borrow,
                boolean explicitShared,
                boolean unique) {
            this(
                    name,
                    type,
                    optional,
                    keywordOnly,
                    rest,
                    capabilityFromLegacyFlags(mut, borrow, explicitShared, unique));
        }

        public Parameter(
                String name,
                Type type,
                boolean optional,
                boolean mut,
                boolean borrow,
                boolean explicitShared) {
            this(name, type, optional, false, false, mut, borrow, explicitShared, false);
        }

        public Parameter(
                String name,
                Type type,
                boolean optional,
                boolean mut,
                boolean borrow,
                boolean explicitShared,
                boolean unique) {
            this(name, type, optional, false, false, mut, borrow, explicitShared, unique);
        }

        public Parameter(
                String name,
                Type type,
                boolean optional,
                boolean keywordOnly,
                boolean mut,
                boolean borrow,
                boolean explicitShared,
                boolean unique) {
            this(name, type, optional, keywordOnly, false, mut, borrow, explicitShared, unique);
        }

        private static Capability capabilityFromLegacyFlags(
                boolean mut, boolean borrow, boolean explicitShared, boolean unique) {
            Capability.Mutability m = mut ? Capability.Mutability.MUT : Capability.Mutability.CONST;
            Capability.Ownership o =
                    unique
                            ? Capability.Ownership.UNIQUE
                            : ((explicitShared || !borrow)
                                    ? Capability.Ownership.SHARED
                                    : Capability.Ownership.BORROWED);
            return Capability.of(m, o);
        }

        public boolean mut() {
            return capability.isMut();
        }

        public boolean borrow() {
            return capability.isBorrowed();
        }

        public boolean explicitShared() {
            return capability.isShared();
        }

        public boolean unique() {
            return capability.isUnique();
        }

        public boolean isAnyRest() {
            return rest || packRest;
        }

        public Parameter withType(Type newType) {
            return new Parameter(name, newType, optional, keywordOnly, rest, packRest, capability);
        }

        public Parameter withCapability(Capability newCapability) {
            return newCapability == capability
                    ? this
                    : new Parameter(
                            name, type, optional, keywordOnly, rest, packRest, newCapability);
        }

        public Parameter withModifiers(boolean newMut, boolean newBorrow) {
            Capability.Mutability m =
                    newMut ? Capability.Mutability.MUT : Capability.Mutability.CONST;
            Capability.Ownership o =
                    capability.isUnique()
                            ? Capability.Ownership.UNIQUE
                            : (capability.isShared() || !newBorrow
                                    ? Capability.Ownership.SHARED
                                    : Capability.Ownership.BORROWED);
            return withCapability(Capability.of(m, o));
        }

        /**
         * This parameter with its ownership and mutation modes replaced, keeping its name, type,
         * optionality, keyword-only and {@code rest} flags.
         */
        public Parameter withModes(
                boolean newMut, boolean newBorrow, boolean newExplicitShared, boolean newUnique) {
            return withCapability(
                    capabilityFromLegacyFlags(newMut, newBorrow, newExplicitShared, newUnique));
        }

        private static String formatRestType(Type t) {
            if (t instanceof Union u) {
                if (u.members().size() == 2 && u.members().get(1) == NULL) {
                    return t.toString();
                }
                return "(" + t + ")";
            }
            if (t instanceof Intersection || t instanceof Function) {
                return "(" + t + ")";
            }
            return t.toString();
        }

        public String format(boolean showInferredShared) {
            String capPrefix =
                    (showInferredShared || !capability.isShared() || capability.isShared())
                            ? capability.surfacePrefixNonStored()
                            : "";
            return name
                    + (type == ERROR
                            ? ""
                            : ": "
                                    + capPrefix
                                    + (rest || packRest ? formatRestType(type) + "..." : type))
                    + (optional ? " = ..." : "");
        }

        @Override
        public String toString() {
            return format(false);
        }
    }

    /**
     * A function type. {@code forwardedEffectParams} are the indices of its own callback parameters
     * named in {@code calling} (BIP017-D1); {@code capturedCallings} the names of callback
     * parameters of an enclosing function it captures and forwards the effects of ({@code fn
     * calling (f, g) (a: A): C} returned by {@code compose}), which a call of that enclosing
     * function replaces by the effects of its arguments (BIP017-D5).
     */
    record Function(
            List<TypeVar> typeParameters,
            List<Parameter> parameters,
            Type result,
            Capability returnCapability,
            EffectSet effects,
            Set<Integer> forwardedEffectParams,
            Set<String> capturedCallings,
            List<TensorShape.DimConstraint> dimConstraints)
            implements Type {
        public Function {
            effects = effects != null ? effects : EffectSet.EMPTY;
            returnCapability =
                    returnCapability != null ? returnCapability : Capability.CONST_BORROWED;
            forwardedEffectParams =
                    forwardedEffectParams == null || forwardedEffectParams.isEmpty()
                            ? Set.of()
                            : Set.copyOf(forwardedEffectParams);
            capturedCallings =
                    capturedCallings == null || capturedCallings.isEmpty()
                            ? Set.of()
                            : java.util.Collections.unmodifiableSet(
                                    new java.util.TreeSet<>(capturedCallings));
            dimConstraints =
                    dimConstraints == null || dimConstraints.isEmpty()
                            ? List.of()
                            : List.copyOf(dimConstraints);
        }

        public Function(
                List<TypeVar> typeParameters,
                List<Parameter> parameters,
                Type result,
                Capability returnCapability,
                EffectSet effects,
                Set<Integer> forwardedEffectParams,
                Set<String> capturedCallings) {
            this(
                    typeParameters,
                    parameters,
                    result,
                    returnCapability,
                    effects,
                    forwardedEffectParams,
                    capturedCallings,
                    List.of());
        }

        public Function(
                List<TypeVar> typeParameters,
                List<Parameter> parameters,
                Type result,
                EffectSet effects,
                Set<Integer> forwardedEffectParams,
                Set<String> capturedCallings) {
            this(
                    typeParameters,
                    parameters,
                    result,
                    effects != null && effects.explicitUniqueResult()
                            ? Capability.CONST_UNIQUE
                            : Capability.CONST_BORROWED,
                    effects,
                    forwardedEffectParams,
                    capturedCallings);
        }

        public Function(
                List<TypeVar> typeParameters,
                List<Parameter> parameters,
                Type result,
                EffectSet effects,
                Set<Integer> forwardedEffectParams) {
            this(typeParameters, parameters, result, effects, forwardedEffectParams, Set.of());
        }

        public Capability receiverCapability() {
            return effects.receiverCapability();
        }

        /** Index of the single rest parameter ({@code xs: T...}), or {@code -1} if none. */
        public int restIndex() {
            for (int i = 0; i < parameters.size(); i++) {
                if (parameters.get(i).rest()) {
                    return i;
                }
            }
            return -1;
        }

        /** Index of the trailing pack rest parameter ({@code args: Args...}), or {@code -1}. */
        public int packRestIndex() {
            for (int i = 0; i < parameters.size(); i++) {
                if (parameters.get(i).packRest()) {
                    return i;
                }
            }
            return -1;
        }

        /** This type with a different return type (and the same everything else). */
        public Function withResult(Type newResult) {
            return new Function(
                    typeParameters,
                    parameters,
                    newResult,
                    returnCapability,
                    effects,
                    forwardedEffectParams,
                    capturedCallings,
                    dimConstraints);
        }

        /** This type with a different return type and return capability. */
        public Function withResult(Type newResult, Capability newReturnCapability) {
            return new Function(
                    typeParameters,
                    parameters,
                    newResult,
                    newReturnCapability,
                    effects,
                    forwardedEffectParams,
                    capturedCallings,
                    dimConstraints);
        }

        public Function withReturnCapability(Capability newReturnCapability) {
            return newReturnCapability == returnCapability
                    ? this
                    : new Function(
                            typeParameters,
                            parameters,
                            result,
                            newReturnCapability,
                            effects,
                            forwardedEffectParams,
                            capturedCallings,
                            dimConstraints);
        }

        public Function withDimConstraints(List<TensorShape.DimConstraint> newConstraints) {
            return new Function(
                    typeParameters,
                    parameters,
                    result,
                    returnCapability,
                    effects,
                    forwardedEffectParams,
                    capturedCallings,
                    newConstraints);
        }

        /**
         * The names of the enclosing function's parameters that {@code type} (a result) forwards.
         */
        public static Set<String> capturedCallingsOf(Type type) {
            Set<String> names = new java.util.TreeSet<>();
            for (Type member : membersOf(type)) {
                if (member instanceof Function fn) {
                    names.addAll(fn.capturedCallings());
                    names.addAll(capturedCallingsOf(fn.result()));
                }
            }
            return names;
        }

        public Function(List<Parameter> parameters, Type result) {
            this(List.of(), parameters, result, EffectSet.EMPTY, Set.of());
        }

        public Function(List<Parameter> parameters, Type result, EffectSet effects) {
            this(List.of(), parameters, result, effects, Set.of());
        }

        public Function(List<TypeVar> typeParameters, List<Parameter> parameters, Type result) {
            this(typeParameters, parameters, result, EffectSet.EMPTY, Set.of());
        }

        public Function(
                List<TypeVar> typeParameters,
                List<Parameter> parameters,
                Type result,
                EffectSet effects) {
            this(typeParameters, parameters, result, effects, Set.of());
        }

        public Function withEffects(EffectSet newEffects) {
            return new Function(
                    typeParameters,
                    parameters,
                    result,
                    returnCapability,
                    newEffects,
                    forwardedEffectParams,
                    capturedCallings);
        }

        public Function withEffects(EffectSet newEffects, List<Parameter> newParameters) {
            return new Function(
                    typeParameters,
                    newParameters,
                    result,
                    returnCapability,
                    newEffects,
                    forwardedEffectParams,
                    capturedCallings);
        }

        /**
         * The names a {@code calling} clause lists: own callback parameters, then captured ones.
         */
        public List<String> callingNames() {
            List<String> names =
                    new ArrayList<>(
                            forwardedEffectParams.stream()
                                    .sorted()
                                    .filter(i -> i >= 0 && i < parameters.size())
                                    .map(i -> parameters.get(i).name())
                                    .toList());
            names.addAll(capturedCallings);
            return names;
        }

        private String formatCallingClause() {
            List<String> names = callingNames();
            if (names.isEmpty()) {
                return "";
            }
            return names.size() == 1
                    ? "calling " + names.get(0) + " "
                    : "calling (" + String.join(", ", names) + ") ";
        }

        private static String formatTypeParams(List<TypeVar> typeParameters) {
            if (typeParameters.isEmpty()) {
                return "";
            }
            if (typeParameters.size() == 1
                    && typeParameters.get(0).bound() == null
                    && !typeParameters.get(0).isVariadic()
                    && typeParameters.get(0).kind() == TypeVar.Kind.TYPE) {
                return "of " + typeParameters.get(0).name() + " ";
            }
            StringBuilder sb = new StringBuilder("of (");
            for (int i = 0; i < typeParameters.size(); i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                TypeVar tv = typeParameters.get(i);
                sb.append(tv.name());
                if (tv.isVariadic()) {
                    sb.append("...");
                }
                if (tv.isDim()) {
                    sb.append(": dim");
                } else if (tv.isShape()) {
                    sb.append(": shape");
                } else if (tv.bound() != null) {
                    sb.append(": ").append(tv.bound());
                }
            }
            sb.append(") ");
            return sb.toString();
        }

        /** Formats this function type highlighting guarantees relevant to {@code expected}. */
        public String describeAgainst(Function expected) {
            java.util.EnumSet<org.babblelang.effects.Effect> shown =
                    EffectSet.copySet(effects.declared());
            for (org.babblelang.effects.Effect req : expected.effects().effects()) {
                if (effects.has(req)) {
                    shown.add(req);
                }
            }
            boolean showIO =
                    effects.isIO() || (expected.effects().isHermetic() && !effects.isHermetic());
            boolean showVolatile =
                    !showIO
                            && (effects.explicitVolatile()
                                    || (expected.effects().isDeterministic()
                                            && effects.isHermetic()
                                            && !effects.isDeterministic()));
            boolean showSharedThis =
                    effects.explicitSharedThis()
                            || (expected.effects().borrowThis() && !effects.borrowThis());

            String prefix =
                    EffectSet.formatSurface(
                                    shown, showIO, showVolatile, effects.mutThis(), showSharedThis)
                            + formatCallingClause();
            boolean showFn = !expected.typeParameters().isEmpty() || !typeParameters.isEmpty();
            String tp = formatTypeParams(typeParameters);
            StringBuilder params = new StringBuilder("(");
            boolean emittedKwSep = false;
            boolean sawRest = false;
            for (int i = 0; i < parameters.size(); i++) {
                if (i > 0) {
                    params.append(", ");
                }
                Parameter p = parameters.get(i);
                if (p.keywordOnly() && !emittedKwSep && !sawRest) {
                    params.append("..., ");
                    emittedKwSep = true;
                }
                if (p.rest() || p.packRest()) {
                    sawRest = true;
                }
                boolean showShared =
                        i < expected.parameters().size() && expected.parameters().get(i).borrow();
                params.append(p.format(showShared));
            }
            params.append(")");
            String retPrefix =
                    suppressReturnCapPrefix(result)
                            ? ""
                            : returnCapability.surfacePrefixNonStored();
            return (showFn ? "fn " : "")
                    + tp
                    + prefix
                    + params
                    + (result == ERROR ? "" : ": " + retPrefix + result);
        }

        @Override
        public String toString() {
            String tp = formatTypeParams(typeParameters);
            StringBuilder params = new StringBuilder("(");
            boolean emittedKwSep = false;
            boolean sawRest = false;
            for (int i = 0; i < parameters.size(); i++) {
                if (i > 0) {
                    params.append(", ");
                }
                Parameter p = parameters.get(i);
                if (p.keywordOnly() && !emittedKwSep && !sawRest) {
                    params.append("..., ");
                    emittedKwSep = true;
                }
                if (p.rest() || p.packRest()) {
                    sawRest = true;
                }
                params.append(p);
            }
            params.append(")");
            return (typeParameters.isEmpty() ? "" : "fn ")
                    + tp
                    + effects.formatDeclaredPrefix()
                    + formatCallingClause()
                    + params
                    + (result == ERROR
                            ? ""
                            : ": "
                                    + (suppressReturnCapPrefix(result)
                                            ? ""
                                            : returnCapability.surfacePrefixNonStored())
                                    + result);
        }

        private static boolean suppressReturnCapPrefix(Type t) {
            Type base = Type.withoutNull(t);
            return Type.isCoreScalar(base) || base == STRING || base == NULL || base == NOTHING;
        }
    }

    /**
     * An overload set type {@code overload (fn ..., fn ...)} (BIP021-D12): flattened list of {@link
     * Function} alternatives, validated for static unambiguity (BIP021-D10) where built.
     */
    record Overloaded(List<Function> alternatives) implements Type {
        public Overloaded {
            alternatives = List.copyOf(alternatives);
        }

        @Override
        public String toString() {
            return "overload ("
                    + alternatives.stream()
                            .map(alt ->
                                    alt.typeParameters().isEmpty() ? "fn " + alt : alt.toString())
                            .collect(Collectors.joining(", "))
                    + ")";
        }
    }

    /**
     * An instance of a class, object literal or interface: nominal, with optional named {@code dim}
     * field refinements ({@code ModelConfig of (hiddenDim = 4096)}, {@code BIP079-D3}).
     */
    record Instance(
            TypeDescriptor descriptor,
            List<Type> typeArguments,
            List<Capability> typeArgCapabilities,
            Map<String, TensorShape.DimExpr> dimRefinements)
            implements Type {
        public Instance {
            typeArguments = typeArguments != null ? List.copyOf(typeArguments) : List.of();
            typeArgCapabilities = normalizeCaps(typeArguments, typeArgCapabilities);
            dimRefinements =
                    dimRefinements == null || dimRefinements.isEmpty()
                            ? Map.of()
                            : Collections.unmodifiableMap(new LinkedHashMap<>(dimRefinements));
        }

        public Instance(
                TypeDescriptor descriptor,
                List<Type> typeArguments,
                List<Capability> typeArgCapabilities) {
            this(descriptor, typeArguments, typeArgCapabilities, Map.of());
        }

        public Instance(TypeDescriptor descriptor) {
            this(descriptor, List.of(), List.of(), Map.of());
        }

        public Instance(TypeDescriptor descriptor, List<Type> typeArguments) {
            this(descriptor, typeArguments, List.of(), Map.of());
        }

        public Capability typeArgCapability(int index) {
            return index >= 0 && index < typeArgCapabilities.size()
                    ? typeArgCapabilities.get(index)
                    : Capability.CONST_SHARED;
        }

        public Instance withCapabilities(List<Capability> caps) {
            return new Instance(descriptor, typeArguments, caps, dimRefinements);
        }

        public Instance withDimRefinements(Map<String, TensorShape.DimExpr> refinements) {
            if (refinements == null || refinements.isEmpty()) {
                return dimRefinements.isEmpty()
                        ? this
                        : new Instance(descriptor, typeArguments, typeArgCapabilities, Map.of());
            }
            return new Instance(descriptor, typeArguments, typeArgCapabilities, refinements);
        }

        public Instance withoutDimRefinements() {
            return dimRefinements.isEmpty()
                    ? this
                    : new Instance(descriptor, typeArguments, typeArgCapabilities, Map.of());
        }

        @Override
        public String toString() {
            return dimRefinements.isEmpty()
                    ? (typeArguments.isEmpty()
                            ? descriptor.name
                            : descriptor.name + formatTypeArgs(typeArguments, typeArgCapabilities))
                    : TypeWalk.formatInstance(this);
        }
    }

    /**
     * The value of {@code def name = type T} (a type alias, BIP023): what annotations naming it
     * stand for, generic over {@code typeParameters}. Not a value programs can use.
     */
    record TypeAlias(String name, List<TypeVar> typeParameters, Type aliased, Capability capability)
            implements Type {
        public TypeAlias(String name, List<TypeVar> typeParameters, Type aliased) {
            this(name, typeParameters, aliased, null);
        }

        @Override
        public String toString() {
            return "type "
                    + (capability != null ? capability.surfacePrefixNonStored() : "")
                    + aliased;
        }
    }

    /**
     * The value of a class or interface expression: its constructor and statics, optionally
     * specialized via {@code of}.
     */
    record ClassValue(
            TypeDescriptor descriptor,
            List<Type> typeArguments,
            List<Capability> typeArgCapabilities)
            implements Type {
        public ClassValue {
            typeArguments = typeArguments != null ? List.copyOf(typeArguments) : List.of();
            typeArgCapabilities = normalizeCaps(typeArguments, typeArgCapabilities);
        }

        public ClassValue(TypeDescriptor descriptor) {
            this(descriptor, List.of(), List.of());
        }

        public ClassValue(TypeDescriptor descriptor, List<Type> typeArguments) {
            this(descriptor, typeArguments, List.of());
        }

        @Override
        public String toString() {
            String base = (descriptor.isInterface() ? "interface " : "class ") + descriptor.name;
            return typeArguments.isEmpty()
                    ? base
                    : base + formatTypeArgs(typeArguments, typeArgCapabilities);
        }
    }

    /**
     * A core collection constructor value ({@code list}, {@code list of int}, {@code map of
     * (string, int)}, etc.).
     */
    record CoreCollection(
            String kind, List<Type> typeArguments, List<Capability> typeArgCapabilities)
            implements Type {
        public CoreCollection {
            typeArguments = typeArguments != null ? List.copyOf(typeArguments) : List.of();
            typeArgCapabilities = normalizeCaps(typeArguments, typeArgCapabilities);
        }

        public CoreCollection(String kind) {
            this(kind, List.of(), List.of());
        }

        public CoreCollection(String kind, List<Type> typeArguments) {
            this(kind, typeArguments, List.of());
        }

        @Override
        public String toString() {
            return typeArguments.isEmpty()
                    ? kind
                    : kind + formatTypeArgs(typeArguments, typeArgCapabilities);
        }
    }

    /**
     * The {@code of} factory of an array type ({@code array.of} or {@code (array of T).of}, BIP020
     * §2.3).
     */
    record ArrayOfFactory(Type element, Capability elementCapability) implements Type {
        public ArrayOfFactory {
            elementCapability =
                    elementCapability != null ? elementCapability : Capability.CONST_SHARED;
        }

        public ArrayOfFactory(Type element) {
            this(element, Capability.CONST_SHARED);
        }

        @Override
        public String toString() {
            return element == null
                    ? "array.of"
                    : "(" + new Array(element, elementCapability) + ").of";
        }
    }

    /** A module imported statically: its exports are its members (BIP005 §8.2). */
    record Module(ModuleDescriptor module) implements Type {
        @Override
        public String toString() {
            return "module " + module.name();
        }
    }

    record JavaPackage(String name) implements Type {
        @Override
        public String toString() {
            return "package " + name;
        }
    }

    /**
     * A Java class as a value: its constructors, static methods and member classes, optionally
     * specialized via {@code of}.
     */
    record JavaClassValue(
            Class<?> type, List<Type> typeArguments, List<Capability> typeArgCapabilities)
            implements Type {
        public JavaClassValue {
            typeArguments = typeArguments != null ? List.copyOf(typeArguments) : List.of();
            typeArgCapabilities = normalizeCaps(typeArguments, typeArgCapabilities);
        }

        public JavaClassValue(Class<?> type) {
            this(type, List.of(), List.of());
        }

        public JavaClassValue(Class<?> type, List<Type> typeArguments) {
            this(type, typeArguments, List.of());
        }

        @Override
        public String toString() {
            String base = "class " + type.getName();
            return typeArguments.isEmpty()
                    ? base
                    : base + formatTypeArgs(typeArguments, typeArgCapabilities);
        }
    }

    /** An instance of a Java class, as a constructor returns it. */
    record JavaInstance(
            Class<?> type, List<Type> typeArguments, List<Capability> typeArgCapabilities)
            implements Type {
        public JavaInstance {
            typeArguments = typeArguments != null ? List.copyOf(typeArguments) : List.of();
            typeArgCapabilities = normalizeCaps(typeArguments, typeArgCapabilities);
        }

        public JavaInstance(Class<?> type) {
            this(type, List.of(), List.of());
        }

        public JavaInstance(Class<?> type, List<Type> typeArguments) {
            this(type, typeArguments, List.of());
        }

        public Capability typeArgCapability(int index) {
            return index >= 0 && index < typeArgCapabilities.size()
                    ? typeArgCapabilities.get(index)
                    : Capability.CONST_SHARED;
        }

        public JavaInstance withCapabilities(List<Capability> caps) {
            return new JavaInstance(type, typeArguments, caps);
        }

        @Override
        public String toString() {
            String name = coreCollectionDisplayName(type);
            return typeArguments.isEmpty()
                    ? name
                    : name + formatTypeArgs(typeArguments, typeArgCapabilities);
        }

        private static String coreCollectionDisplayName(Class<?> type) {
            if (type == java.util.List.class) {
                return "list";
            }
            if (type == java.util.Set.class) {
                return "set";
            }
            if (type == java.util.SortedSet.class) {
                return "sortedset";
            }
            if (type == java.util.Map.class) {
                return "map";
            }
            if (type == java.util.SortedMap.class) {
                return "sortedmap";
            }
            if (type == java.util.Map.Entry.class) {
                return "entry";
            }
            if (type == org.babblelang.runtime.jvm.Range.class) {
                return "range";
            }
            if (type == org.babblelang.runtime.jvm.BabbleException.class) {
                return "exception";
            }
            return type.getName();
        }
    }

    /** The methods of a Java class with one name, selected through the class or an instance. */
    record JavaMethod(
            Class<?> owner,
            List<Type> typeArguments,
            List<Capability> typeArgCapabilities,
            String name,
            List<Type> methodTypeArguments)
            implements Type {
        public JavaMethod {
            typeArguments = typeArguments != null ? List.copyOf(typeArguments) : List.of();
            typeArgCapabilities = normalizeCaps(typeArguments, typeArgCapabilities);
            methodTypeArguments =
                    methodTypeArguments != null ? List.copyOf(methodTypeArguments) : List.of();
        }

        public JavaMethod(Class<?> owner, List<Type> typeArguments, String name) {
            this(owner, typeArguments, List.of(), name, List.of());
        }

        public JavaMethod(
                Class<?> owner,
                List<Type> typeArguments,
                String name,
                List<Type> methodTypeArguments) {
            this(owner, typeArguments, List.of(), name, methodTypeArguments);
        }

        @Override
        public String toString() {
            return owner.getName() + "." + name;
        }
    }

    static Type nullable(Type type) {
        return union(type, NULL);
    }

    static Type union(Type... types) {
        return union(Arrays.asList(types));
    }

    static Type union(Collection<? extends Type> types) {
        Set<Type> nonNull = new LinkedHashSet<>();
        boolean hasNull = false;
        boolean hasAny = false;
        for (Type t : types) {
            if (t == ERROR) {
                return ERROR;
            }
            if (t instanceof Union u) {
                for (Type member : u.members()) {
                    if (member == ERROR) {
                        return ERROR;
                    }
                    if (member == NULL) {
                        hasNull = true;
                    } else if (member == ANY) {
                        hasAny = true;
                    } else if (member != NOTHING) {
                        nonNull.add(member);
                    }
                }
            } else if (t == NULL) {
                hasNull = true;
            } else if (t == ANY) {
                hasAny = true;
            } else if (t != NOTHING) {
                nonNull.add(t);
            }
        }
        if (hasAny) {
            return hasNull ? NULLABLE_ANY : ANY;
        }
        if (nonNull.isEmpty()) {
            return hasNull ? NULL : NOTHING;
        }
        if (nonNull.size() > 1) {
            nonNull = mergeSameShapeCapabilities(nonNull);
        }
        if (!hasNull && nonNull.size() == 1) {
            return nonNull.iterator().next();
        }
        List<Type> members = new ArrayList<>(nonNull.size() + (hasNull ? 1 : 0));
        members.addAll(nonNull);
        if (hasNull) {
            members.add(NULL);
        }
        return new Union(List.copyOf(members));
    }

    private static Set<Type> mergeSameShapeCapabilities(Set<Type> input) {
        List<Type> out = new ArrayList<>(input.size());
        for (Type t : input) {
            Type cur = t;
            boolean mergedAny;
            do {
                mergedAny = false;
                for (int i = 0; i < out.size(); i++) {
                    Type existing = out.get(i);
                    Type combined = tryMergeSameShapeCap(existing, cur);
                    if (combined != null) {
                        out.remove(i);
                        cur = combined;
                        mergedAny = true;
                        break;
                    }
                }
            } while (mergedAny);
            out.add(cur);
        }
        return new LinkedHashSet<>(out);
    }

    private static Type tryMergeSameShapeCap(Type a, Type b) {
        if (a instanceof BoundedScalar bsa && b == bsa.base()) {
            return b;
        }
        if (b instanceof BoundedScalar bsb && a == bsb.base()) {
            return a;
        }
        if (a instanceof BoundedScalar bsa
                && b instanceof BoundedScalar bsb
                && bsa.base() == bsb.base()) {
            IntBounds joined = IntBounds.join(bsa.bounds(), bsb.bounds());
            if (joined.intervalCount()
                    < bsa.bounds().intervalCount() + bsb.bounds().intervalCount()) {
                return bounded(bsa.base(), joined);
            }
            return null;
        }
        if (a instanceof JavaInstance ja
                && b instanceof JavaInstance jb
                && ja.type() == jb.type()
                && ja.typeArguments().equals(jb.typeArguments())) {
            return new JavaInstance(
                    ja.type(),
                    ja.typeArguments(),
                    joinCapLists(ja.typeArgCapabilities(), jb.typeArgCapabilities()));
        }
        if (a instanceof Array aa && b instanceof Array ab && aa.element().equals(ab.element())) {
            return new Array(
                    aa.element(), Capability.join(aa.elementCapability(), ab.elementCapability()));
        }
        if (a instanceof Instance ia
                && b instanceof Instance ib
                && ia.descriptor().equals(ib.descriptor())
                && ia.typeArguments().equals(ib.typeArguments())) {
            return new Instance(
                    ia.descriptor(),
                    ia.typeArguments(),
                    joinCapLists(ia.typeArgCapabilities(), ib.typeArgCapabilities()));
        }
        if (a instanceof CoreCollection ca
                && b instanceof CoreCollection cb
                && ca.kind().equals(cb.kind())
                && ca.typeArguments().equals(cb.typeArguments())) {
            return new CoreCollection(
                    ca.kind(),
                    ca.typeArguments(),
                    joinCapLists(ca.typeArgCapabilities(), cb.typeArgCapabilities()));
        }
        if (a instanceof Tuple ta
                && b instanceof Tuple tb
                && ta.elements().size() == tb.elements().size()) {
            List<TupleElem> merged = new ArrayList<>(ta.elements().size());
            for (int i = 0; i < ta.elements().size(); i++) {
                TupleElem ea = ta.elements().get(i);
                TupleElem eb = tb.elements().get(i);
                if (ea.spread() != eb.spread() || !ea.type().equals(eb.type())) {
                    return null;
                }
                merged.add(
                        new TupleElem(
                                ea.type(),
                                Capability.join(ea.capability(), eb.capability()),
                                ea.spread()));
            }
            return new Tuple(merged);
        }
        return null;
    }

    private static List<Capability> joinCapLists(List<Capability> a, List<Capability> b) {
        int n = Math.max(a.size(), b.size());
        List<Capability> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            Capability ca = i < a.size() ? a.get(i) : Capability.CONST_SHARED;
            Capability cb = i < b.size() ? b.get(i) : Capability.CONST_SHARED;
            out.add(Capability.join(ca, cb));
        }
        return out;
    }

    static boolean containsNull(Type type) {
        return type == NULL || (type instanceof Union union && union.members().contains(NULL));
    }

    static Type withoutNull(Type type) {
        if (type == NULL) {
            return NOTHING;
        }
        if (type instanceof Union union) {
            List<Type> filtered = new ArrayList<>(union.members().size());
            for (Type member : union.members()) {
                if (member != NULL) {
                    filtered.add(member);
                }
            }
            return union(filtered);
        }
        return type;
    }

    static List<Type> membersOf(Type type) {
        return type instanceof Union union ? union.members() : List.of(type);
    }

    /** Whether {@code type} mentions a type variable. */
    static boolean hasTypeVar(Type type) {
        return anyMatch(type, Type.TypeVar.class::isInstance);
    }

    /**
     * Whether {@code type} mentions a synthetic type variable (one a call is still solving, with no
     * owner).
     */
    static boolean hasSyntheticTypeVar(Type type) {
        return anyMatch(type, t -> t instanceof Type.TypeVar tv && tv.owner() == null);
    }

    /** Structural predicate catamorphism over {@code type} and all nested type children. */
    static boolean anyMatch(Type type, Predicate<Type> predicate) {
        return TypeWalk.anyMatch(type, predicate);
    }

    /**
     * Top-down structural map catamorphism: {@code mapper.apply(node)} returns a replacement to
     * short-circuit, or {@code null} to descend into children. Preserves physical identity when no
     * child changes.
     */
    static Type mapTypes(Type type, UnaryOperator<Type> mapper) {
        return TypeWalk.mapTypes(type, mapper);
    }

    /** Whether {@code type} (unwrapping nullability) is a Babble {@code record}. */
    public static boolean isRecord(Type type) {
        if (type == null) {
            return false;
        }
        Type u = withoutNull(type);
        return u instanceof Instance inst && inst.descriptor().isRecord();
    }
}
