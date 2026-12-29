package org.babblelang.analysis.model;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/** A static type, as the type checker computes it ({@code BIP008}, {@code BIP098-D2}). */
public sealed interface Type
        permits BoundedScalarType,
                IntersectionType,
                TupleType,
                TypeVar,
                FunctionType,
                InstanceType,
                JavaInstanceType,
                JavaMethodType,
                Type.Simple,
                Type.Union,
                Type.Array,
                Type.Slice,
                Type.CoreArray,
                Type.SeqMethod,
                Type.FlagSet,
                Type.CoreFlagSet,
                Type.Tensor,
                Type.CoreTensor,
                Type.TensorBuilder,
                Type.TensorMethod,
                Type.DimArg,
                Type.ShapeArg,
                Type.Overloaded,
                Type.TypeAlias,
                Type.ClassValue,
                Type.CoreCollection,
                Type.ArrayOfFactory,
                Type.Module,
                Type.JavaPackage,
                Type.JavaClassValue {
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
    BoundedScalarType NONNEG_INT =
            new BoundedScalarType(INT, PrimitiveKind.INT, IntBounds.NON_NEGATIVE_INT);

    /** Whether {@code type} is an unresolved sentinel ({@link #ERROR} or {@link #NOTHING}). */
    static boolean isUnresolved(Type type) {
        return type == ERROR || type == NOTHING;
    }

    static boolean isDimCompatible(Type t) {
        return BoundedScalarType.isDimCompatible(t);
    }

    static Simple discreteSimpleOfKind(PrimitiveKind kind) {
        return BoundedScalarType.discreteSimpleOfKind(kind);
    }

    static Type bounded(Simple base, IntBounds bounds) {
        return BoundedScalarType.of(base, bounds);
    }

    static Type bounded(PrimitiveKind kind, IntBounds bounds) {
        return BoundedScalarType.of(kind, bounds);
    }

    static Type unrefined(Type type) {
        return type instanceof BoundedScalarType bs ? bs.base() : type;
    }

    static boolean containsBoundedScalar(Type type) {
        return type != null && anyMatch(type, BoundedScalarType.class::isInstance);
    }

    static IntBounds effectiveIntBounds(Type type) {
        return BoundedScalarType.effectiveIntBounds(type);
    }

    static boolean isParallelMarker(Type type) {
        return type == SEND || type == SYNC;
    }

    static boolean containsParallelMarker(Type type) {
        return TypeWalk.containsParallelMarker(type);
    }

    static int numericRank(Type type) {
        return BoundedScalarType.numericRank(type);
    }

    static Simple numericOfRank(int rank) {
        return BoundedScalarType.numericOfRank(rank);
    }

    static boolean isHalfFloat(Type type) {
        return BoundedScalarType.isHalfFloat(type);
    }

    static boolean isFloatingScalar(Type type) {
        return BoundedScalarType.isFloatingScalar(type);
    }

    static boolean isNumericScalar(Type type) {
        return BoundedScalarType.isNumericScalar(type);
    }

    static boolean isWideningNumeric(Type from, Type to) {
        return BoundedScalarType.isWideningNumeric(from, to);
    }

    static boolean isIntegralScalar(Type type) {
        return BoundedScalarType.isIntegralScalar(type);
    }

    static boolean isDiscreteRangeElement(Type type) {
        return BoundedScalarType.isDiscreteRangeElement(type);
    }

    static Type rangeElement(Type type) {
        return BoundedScalarType.rangeElement(type);
    }

    static boolean isPrimitiveScalar(Type type) {
        return BoundedScalarType.isPrimitiveScalar(type);
    }

    static boolean isCoreScalar(Type type) {
        return BoundedScalarType.isCoreScalar(type);
    }

    /**
     * A union of distinct non-union, non-nothing, non-error types (with {@code null}, if present,
     * last).
     */
    record Union(List<Type> members) implements Type {
        @Override
        public String toString() {
            return TypeWalk.formatUnion(members);
        }
    }

    /** The universal nullable top type {@code any?}. */
    Type NULLABLE_ANY = new Union(List.of(ANY, NULL));

    static Type intersection(Type... types) {
        return intersection(Arrays.asList(types));
    }

    static Type intersection(Collection<? extends Type> types) {
        return IntersectionType.of(types);
    }

    /** Default stored capability list ({@code CONST_SHARED}) for {@code size} type arguments. */
    static List<Capability> defaultStoredCaps(int size) {
        return size == 0 ? List.of() : Collections.nCopies(size, Capability.CONST_SHARED);
    }

    /** Normalizes a type-argument capability list to match {@code args.size()}. */
    static List<Capability> normalizeCaps(List<Type> args, List<Capability> caps) {
        return TypeWalk.normalizeCaps(args, caps);
    }

    /**
     * A Babble array {@code array of T} or {@code array of (T, D0, ...)} ({@code BIP020-D1}, {@code
     * BIP108-D1}) with stored/view element capability ({@code BIP053}).
     */
    record Array(Type element, TensorShape shape, Capability elementCapability) implements Type {
        public Array {
            shape = shape != null ? shape : TensorShape.DYN_1D;
            elementCapability =
                    elementCapability != null ? elementCapability : Capability.CONST_SHARED;
        }

        public Array(Type element) {
            this(element, TensorShape.DYN_1D, Capability.CONST_SHARED);
        }

        public Array(Type element, Capability elementCapability) {
            this(element, TensorShape.DYN_1D, elementCapability);
        }

        public Array(Type element, TensorShape shape) {
            this(element, shape, Capability.CONST_SHARED);
        }

        public boolean isRank1() {
            return shape.isFixedRank() && shape.fixedRank() == 1;
        }

        public Array withCapability(Capability cap) {
            return cap == elementCapability ? this : new Array(element, shape, cap);
        }

        public Array withShape(TensorShape newShape) {
            TensorShape norm = newShape != null ? newShape : TensorShape.DYN_1D;
            return shape.equals(norm) ? this : new Array(element, norm, elementCapability);
        }

        @Override
        public String toString() {
            return TensorShape.formatArrayOrSlice("array", element, elementCapability, shape);
        }
    }

    /**
     * Zero-copy borrowed strided view {@code slice of T} or {@code slice of (T, D0, ...)} ({@code
     * BIP078-D2}, {@code BIP108-D1}) with stored/view element capability. Always {@code borrowed}
     * (non-escaping).
     */
    record Slice(Type element, TensorShape shape, Capability elementCapability) implements Type {
        public Slice {
            shape = shape != null ? shape : TensorShape.DYN_1D;
            elementCapability =
                    elementCapability != null ? elementCapability : Capability.CONST_SHARED;
        }

        public Slice(Type element) {
            this(element, TensorShape.DYN_1D, Capability.CONST_SHARED);
        }

        public Slice(Type element, Capability elementCapability) {
            this(element, TensorShape.DYN_1D, elementCapability);
        }

        public Slice(Type element, TensorShape shape) {
            this(element, shape, Capability.CONST_SHARED);
        }

        public boolean isRank1() {
            return shape.isFixedRank() && shape.fixedRank() == 1;
        }

        public Slice withCapability(Capability cap) {
            return cap == elementCapability ? this : new Slice(element, shape, cap);
        }

        public Slice withShape(TensorShape newShape) {
            TensorShape norm = newShape != null ? newShape : TensorShape.DYN_1D;
            return shape.equals(norm) ? this : new Slice(element, norm, elementCapability);
        }

        @Override
        public String toString() {
            return TensorShape.formatArrayOrSlice("slice", element, elementCapability, shape);
        }
    }

    /** Core N-D array factory value {@code array of (T, D0, ...)} ({@code BIP108-D4}). */
    record CoreArray(Type element, TensorShape shape, Capability elementCapability)
            implements Type {
        public CoreArray {
            shape = shape != null ? shape : TensorShape.DYN_1D;
            elementCapability =
                    elementCapability != null ? elementCapability : Capability.CONST_SHARED;
        }

        @Override
        public String toString() {
            return TensorShape.formatArrayOrSlice("array", element, elementCapability, shape);
        }
    }

    /**
     * Uninvoked method/factory reference on {@code array}, {@code array of (...)}, or an {@code
     * array}/{@code slice} value ({@code BIP108}). Resolved at call sites by {@code
     * ArraySliceCallTyping}.
     */
    record SeqMethod(Type receiver, String name, TensorShape explicitShape) implements Type {
        @Override
        public String toString() {
            return receiver + "." + name;
        }
    }

    /** Strictly immutable unboxed bitflag set {@code flagset of E} ({@code BIP082-D1}). */
    record FlagSet(InstanceType enumType) implements Type {
        public TypeDescriptor enumDescriptor() {
            return enumType.descriptor();
        }

        public FlagSetLayout layout() {
            return FlagSetLayout.ofOrNull(enumType.descriptor());
        }

        @Override
        public String toString() {
            return "flagset of " + enumType;
        }
    }

    /** Core {@code flagset} or {@code flagset of E} factory value ({@code BIP082-D2}). */
    record CoreFlagSet(InstanceType enumType) implements Type {
        public static final CoreFlagSet BARE = new CoreFlagSet(null);

        @Override
        public String toString() {
            return enumType == null ? "flagset" : "flagset of " + enumType;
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

    /**
     * An overload set type {@code overload (fn ..., fn ...)} (BIP021-D12): flattened list of {@link
     * FunctionType} alternatives, validated for static unambiguity (BIP021-D10) where built.
     */
    record Overloaded(List<FunctionType> alternatives) implements Type {
        public Overloaded {
            alternatives = List.copyOf(alternatives);
        }

        @Override
        public String toString() {
            return TypeWalk.formatOverloaded(alternatives);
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
            return TypeWalk.formatClassValue(descriptor, typeArguments, typeArgCapabilities);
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
            return TypeWalk.formatCoreCollection(kind, typeArguments, typeArgCapabilities);
        }
    }

    /**
     * The {@code of} factory of an array type ({@code array.of}, {@code (array of T).of}, or {@code
     * (array of (T, D0, ...)).of}, {@code BIP020} §2.3, {@code BIP108-D4}).
     */
    record ArrayOfFactory(Type element, TensorShape shape, Capability elementCapability)
            implements Type {
        public ArrayOfFactory {
            shape = shape != null ? shape : TensorShape.DYN_1D;
            elementCapability =
                    elementCapability != null ? elementCapability : Capability.CONST_SHARED;
        }

        public ArrayOfFactory(Type element) {
            this(element, TensorShape.DYN_1D, Capability.CONST_SHARED);
        }

        public ArrayOfFactory(Type element, Capability elementCapability) {
            this(element, TensorShape.DYN_1D, elementCapability);
        }

        @Override
        public String toString() {
            return element == null
                    ? "array.of"
                    : "(" + new Array(element, shape, elementCapability) + ").of";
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
            return TypeWalk.formatJavaClassValue(type, typeArguments, typeArgCapabilities);
        }
    }

    static Type nullable(Type type) {
        return union(type, NULL);
    }

    static Type union(Type... types) {
        return union(Arrays.asList(types));
    }

    static Type union(Collection<? extends Type> types) {
        return TypeWalk.union(types);
    }

    static boolean containsNull(Type type) {
        return type == NULL || (type instanceof Union union && union.members().contains(NULL));
    }

    /**
     * Whether {@code null} is a value of {@code type}: of a type variable without a non-null bound,
     * and of {@code Send} and {@code Sync}, since {@code null} crosses threads.
     */
    static boolean admitsNull(Type type) {
        return switch (type) {
            case Union union -> union.members().stream().anyMatch(Type::admitsNull);
            case IntersectionType inter -> inter.members().stream().allMatch(Type::admitsNull);
            case TypeVar tv -> tv.owner() != null && (tv.bound() == null || admitsNull(tv.bound()));
            default -> type == NULL || isParallelMarker(type);
        };
    }

    /** What a value of {@code type} is once it is known not to be {@code null}. */
    static Type knownNonNull(Type type) {
        Type nonNull = withoutNull(type);
        if (isParallelMarker(nonNull)) {
            return intersection(ANY, nonNull);
        }
        return nonNull instanceof Union union
                        && union.members().stream().anyMatch(Type::isParallelMarker)
                ? union(union.members().stream().map(Type::knownNonNull).toList())
                : nonNull;
    }

    static Type withoutNull(Type type) {
        return TypeWalk.withoutNull(type);
    }

    static List<Type> membersOf(Type type) {
        return type instanceof Union union ? union.members() : List.of(type);
    }

    static boolean hasTypeVar(Type type) {
        return anyMatch(type, TypeVar.class::isInstance);
    }

    static boolean hasSyntheticTypeVar(Type type) {
        return anyMatch(type, t -> t instanceof TypeVar tv && tv.owner() == null);
    }

    static boolean anyMatch(Type type, Predicate<Type> predicate) {
        return TypeWalk.anyMatch(type, predicate);
    }

    static Type mapTypes(Type type, UnaryOperator<Type> mapper) {
        return TypeWalk.mapTypes(type, mapper);
    }

    static boolean isRecord(Type type) {
        return type != null
                && withoutNull(type) instanceof InstanceType inst
                && inst.descriptor().isRecord();
    }
}
