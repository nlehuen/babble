package org.babblelang.analysis.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.CoreOpSpec.CoreEffectSpec;
import org.babblelang.analysis.model.CoreOpSpec.CoreLoweringSpec;
import org.babblelang.analysis.model.CoreOpSpec.CoreLoweringSpec.CollectionHelperKind;
import org.babblelang.analysis.model.CoreOpSpec.CoreLoweringSpec.RangeOpKind;
import org.babblelang.analysis.model.CoreOpSpec.CoreLoweringSpec.ScalarOpKind;
import org.babblelang.analysis.model.CoreOpSpec.ElementFilter;
import org.babblelang.analysis.model.CoreOpSpec.MapLookupContext;
import org.babblelang.analysis.model.CoreOpSpec.SignatureTemplate;
import org.babblelang.analysis.model.LoweringTargets.FlagSetOpKind;
import org.babblelang.effects.Effect;

/**
 * Single declarative registry of fixed-schema core member operations across {@code array of T},
 * {@code slice of T}, {@code range of T}, synthetic Java collection helpers ({@code list}, {@code
 * set}, {@code sortedset}, {@code map}, {@code sortedmap}), {@code flagset of E}, and built-in
 * unsigned/wrapping scalar helpers ({@code BIP098-D5}).
 */
public final class CoreMemberRegistry {
    private CoreMemberRegistry() {}

    public static final Type UINT8_TYPE =
            new BoundedScalarType(Type.INT, PrimitiveKind.INT, IntBounds.of(0L, 255L));
    public static final Type UINT16_TYPE =
            new BoundedScalarType(Type.INT, PrimitiveKind.INT, IntBounds.of(0L, 65535L));
    public static final Type UINT32_TYPE =
            new BoundedScalarType(Type.LONG, PrimitiveKind.LONG, IntBounds.of(0L, 4294967295L));

    private static final Type INT_OR_LONG = Type.union(List.of(Type.INT, Type.LONG));

    private static final EffectSet PURE_DET_NOTHROW =
            EffectSet.ofInferred(
                    EnumSet.of(
                            Effect.PURE,
                            Effect.HERMETIC,
                            Effect.DETERMINISTIC,
                            Effect.NOTHROW,
                            Effect.THREADSAFE),
                    false,
                    false,
                    false,
                    true);

    private static final EffectSet RANGE_PURE_MAY_THROW =
            EffectSet.ofInferred(
                    EnumSet.of(
                            Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC, Effect.THREADSAFE),
                    false,
                    false,
                    false,
                    true);

    private static final EffectSet DEFAULT_MAP_HELPER_EFFECTS =
            EffectSet.ofInferred(
                    EnumSet.of(Effect.HERMETIC, Effect.DETERMINISTIC, Effect.THREADSAFE),
                    false,
                    true,
                    false,
                    true);

    private static final EffectSet FLAGSET_PURE_NOTHROW_TERMINATING =
            new EffectSet(
                    EnumSet.of(
                            Effect.PURE,
                            Effect.HERMETIC,
                            Effect.DETERMINISTIC,
                            Effect.NOTHROW,
                            Effect.THREADSAFE),
                    EnumSet.of(Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC, Effect.NOTHROW),
                    false,
                    true,
                    false,
                    false,
                    false,
                    true,
                    false,
                    false,
                    false);

    private static final FunctionType BYTE_WRAP_FN =
            new FunctionType(
                    List.of(new CallableParam("value", INT_OR_LONG, false, false, true, false)),
                    Type.BYTE,
                    PURE_DET_NOTHROW);
    private static final FunctionType SHORT_WRAP_FN =
            new FunctionType(
                    List.of(new CallableParam("value", INT_OR_LONG, false, false, true, false)),
                    Type.SHORT,
                    PURE_DET_NOTHROW);
    private static final FunctionType INT_WRAP_FN =
            new FunctionType(
                    List.of(new CallableParam("value", Type.LONG, false, false, true, false)),
                    Type.INT,
                    PURE_DET_NOTHROW);
    private static final FunctionType BYTE_TO_UNSIGNED_INT_FN =
            new FunctionType(List.of(), UINT8_TYPE, PURE_DET_NOTHROW);
    private static final FunctionType SHORT_TO_UNSIGNED_INT_FN =
            new FunctionType(List.of(), UINT16_TYPE, PURE_DET_NOTHROW);
    private static final FunctionType INT_TO_UNSIGNED_LONG_FN =
            new FunctionType(List.of(), UINT32_TYPE, PURE_DET_NOTHROW);

    private static final List<CoreOpSpec> ALL_SPECS;
    private static final Map<CoreOpId, CoreOpSpec> BY_ID;
    private static final Map<CoreTypeFamily, Map<String, CoreOpSpec>> BY_FAMILY_AND_NAME;
    private static final Map<String, CoreOpSpec> SCALAR_STATIC_BY_KEY;
    private static final Set<String> SLICE_CREATION_NAMES =
            Set.of(
                    "asSlice",
                    "slice",
                    "sliceLen",
                    "sliceMut",
                    "sliceLenMut",
                    "splitAt",
                    "splitAtMut",
                    "chunksMut");
    private static final Set<String> BYTE_BINARY_READ_NAMES;
    private static final Set<String> BYTE_BINARY_WRITE_NAMES;

    static {
        List<CoreOpSpec> list = new ArrayList<>(132);
        ArraySliceCoreSpecs.registerAll(list);
        registerRangeOps(list);
        registerCollectionHelperOps(list);
        registerFlagSetOps(list);
        registerScalarOps(list);

        ALL_SPECS = Collections.unmodifiableList(list);
        EnumMap<CoreOpId, CoreOpSpec> byId = new EnumMap<>(CoreOpId.class);
        EnumMap<CoreTypeFamily, Map<String, CoreOpSpec>> byFam =
                new EnumMap<>(CoreTypeFamily.class);
        Map<String, CoreOpSpec> scalarStatic = new HashMap<>();
        List<String> binReads = new ArrayList<>();
        List<String> binWrites = new ArrayList<>();

        for (CoreOpSpec spec : ALL_SPECS) {
            if (byId.put(spec.id(), spec) != null) {
                throw new IllegalStateException("Duplicate CoreOpId: " + spec.id());
            }
            if (spec.ownerFamily() == CoreTypeFamily.SCALAR_STATIC) {
                String kw =
                        switch (spec.id()) {
                            case SCALAR_WRAP_BYTE -> "byte";
                            case SCALAR_WRAP_SHORT -> "short";
                            case SCALAR_WRAP_INT -> "int";
                            default -> throw new IllegalStateException("Unexpected " + spec.id());
                        };
                scalarStatic.put(kw + "." + spec.methodName(), spec);
            } else {
                Map<String, CoreOpSpec> famMap =
                        byFam.computeIfAbsent(spec.ownerFamily(), k -> new HashMap<>());
                if (famMap.put(spec.methodName(), spec) != null) {
                    throw new IllegalStateException(
                            "Duplicate CoreOpSpec for ("
                                    + spec.ownerFamily()
                                    + ", "
                                    + spec.methodName()
                                    + ")");
                }
            }
            if (spec.ownerFamily() == CoreTypeFamily.ARRAY
                    && spec.elementFilter() == ElementFilter.BYTE_ONLY) {
                if (spec.methodName().startsWith("get")) {
                    binReads.add(spec.methodName());
                } else {
                    binWrites.add(spec.methodName());
                }
            }
        }
        BY_ID = Collections.unmodifiableMap(byId);
        BY_FAMILY_AND_NAME = Collections.unmodifiableMap(byFam);
        SCALAR_STATIC_BY_KEY = Collections.unmodifiableMap(scalarStatic);
        BYTE_BINARY_READ_NAMES = Set.copyOf(binReads);
        BYTE_BINARY_WRITE_NAMES = Set.copyOf(binWrites);
    }

    public static List<CoreOpSpec> allSpecs() {
        return ALL_SPECS;
    }

    public static CoreOpSpec byId(CoreOpId id) {
        return BY_ID.get(id);
    }

    /**
     * Looks up a member spec by {@code (family, methodName)} before checking {@link ElementFilter}.
     */
    public static CoreOpSpec lookupRaw(CoreTypeFamily family, String methodName) {
        if (family == null || methodName == null) {
            return null;
        }
        Map<String, CoreOpSpec> famMap = BY_FAMILY_AND_NAME.get(family);
        return famMap != null ? famMap.get(methodName) : null;
    }

    /** Looks up an eligible {@link CoreOpSpec} for {@code receiver.methodName}, or {@code null}. */
    public static CoreOpSpec lookup(Type receiver, String methodName) {
        CoreTypeFamily family = CoreTypeFamily.ofReceiver(receiver);
        CoreOpSpec spec = lookupRaw(family, methodName);
        return spec != null && spec.elementFilter().matches(receiver) ? spec : null;
    }

    /** Looks up a built-in static member on a core scalar keyword (e.g. {@code byte.wrap}). */
    public static CoreOpSpec lookupScalarStatic(String scalarKeyword, String methodName) {
        if (scalarKeyword == null || methodName == null) {
            return null;
        }
        return SCALAR_STATIC_BY_KEY.get(scalarKeyword + "." + methodName);
    }

    public static Type memberType(Type receiver, String methodName) {
        CoreOpSpec spec = lookup(receiver, methodName);
        return spec != null ? spec.instantiateType(receiver) : null;
    }

    public static Type scalarStaticMemberType(String scalarKeyword, String methodName) {
        CoreOpSpec spec = lookupScalarStatic(scalarKeyword, methodName);
        return spec != null ? spec.instantiateType(null) : null;
    }

    public static boolean isSliceCreationMethod(String name) {
        return name != null && SLICE_CREATION_NAMES.contains(name);
    }

    public static boolean isByteBinaryRead(String name) {
        return name != null && BYTE_BINARY_READ_NAMES.contains(name);
    }

    public static boolean isByteBinaryWrite(String name) {
        return name != null && BYTE_BINARY_WRITE_NAMES.contains(name);
    }

    public static boolean isSliceBlasMethod(String name) {
        CoreOpSpec spec = lookupRaw(CoreTypeFamily.SLICE, name);
        return spec != null && spec.elementFilter() == ElementFilter.FLOAT_OR_DOUBLE;
    }

    public static boolean isRangeSpecificMember(String name) {
        CoreOpSpec spec = lookupRaw(CoreTypeFamily.RANGE, name);
        return spec != null
                && spec.id() != CoreOpId.RANGE_ITERATOR
                && spec.id() != CoreOpId.RANGE_EQUALS
                && spec.id() != CoreOpId.RANGE_HASH_CODE
                && spec.id() != CoreOpId.RANGE_TO_STRING;
    }

    // -------------------------------------------------------------------------
    // Registration helpers for range, collection, flagset, and scalar families
    // -------------------------------------------------------------------------

    private static void addDelegated(
            List<CoreOpSpec> out,
            CoreOpId id,
            CoreTypeFamily family,
            String name,
            ElementFilter filter,
            SignatureTemplate sig,
            CoreLoweringSpec lowering) {
        out.add(new CoreOpSpec(id, family, name, filter, sig, CoreEffectSpec.DELEGATED, lowering));
    }

    private static EffectSet rangeElemEffects(Type unrefinedElem) {
        boolean scalar = Type.isNumericScalar(unrefinedElem) || unrefinedElem == Type.CHAR;
        return (scalar || unrefinedElem == Type.STRING) ? PURE_DET_NOTHROW : RANGE_PURE_MAY_THROW;
    }

    private static Type unrefinedRangeElem(Type r) {
        Type elem = Type.rangeElement(r);
        return Type.unrefined(elem != null ? elem : Type.ANY);
    }

    private static void registerRangeOps(List<CoreOpSpec> out) {
        addDelegated(
                out,
                CoreOpId.RANGE_START,
                CoreTypeFamily.RANGE,
                "start",
                ElementFilter.ANY,
                (r, ctx) -> new FunctionType(List.of(), unrefinedRangeElem(r), PURE_DET_NOTHROW),
                new CoreLoweringSpec.RangeOp(RangeOpKind.START, 0));
        addDelegated(
                out,
                CoreOpId.RANGE_END,
                CoreTypeFamily.RANGE,
                "end",
                ElementFilter.ANY,
                (r, ctx) -> new FunctionType(List.of(), unrefinedRangeElem(r), PURE_DET_NOTHROW),
                new CoreLoweringSpec.RangeOp(RangeOpKind.END, 0));
        addDelegated(
                out,
                CoreOpId.RANGE_INCLUSIVE,
                CoreTypeFamily.RANGE,
                "inclusive",
                ElementFilter.ANY,
                (r, ctx) -> new FunctionType(List.of(), Type.BOOL, PURE_DET_NOTHROW),
                new CoreLoweringSpec.RangeOp(RangeOpKind.INCLUSIVE, 0));
        addDelegated(
                out,
                CoreOpId.RANGE_IS_EMPTY,
                CoreTypeFamily.RANGE,
                "isEmpty",
                ElementFilter.ANY,
                (r, ctx) ->
                        new FunctionType(
                                List.of(), Type.BOOL, rangeElemEffects(unrefinedRangeElem(r))),
                new CoreLoweringSpec.RangeOp(RangeOpKind.IS_EMPTY, 0));
        addDelegated(
                out,
                CoreOpId.RANGE_CONTAINS,
                CoreTypeFamily.RANGE,
                "contains",
                ElementFilter.ANY,
                (r, ctx) -> {
                    Type u = unrefinedRangeElem(r);
                    return new FunctionType(
                            List.of(new CallableParam("value", u, false, false, true, false)),
                            Type.BOOL,
                            rangeElemEffects(u));
                },
                new CoreLoweringSpec.RangeOp(RangeOpKind.CONTAINS, 1));
        addDelegated(
                out,
                CoreOpId.RANGE_STEP,
                CoreTypeFamily.RANGE,
                "step",
                ElementFilter.DISCRETE_RANGE,
                (r, ctx) -> {
                    Type stepParam = unrefinedRangeElem(r) == Type.LONG ? Type.LONG : Type.INT;
                    return new FunctionType(
                            List.of(new CallableParam("k", stepParam, false, false, true, false)),
                            r,
                            RANGE_PURE_MAY_THROW);
                },
                new CoreLoweringSpec.RangeOp(RangeOpKind.STEP, 1));
        addDelegated(
                out,
                CoreOpId.RANGE_REVERSED,
                CoreTypeFamily.RANGE,
                "reversed",
                ElementFilter.DISCRETE_RANGE,
                (r, ctx) -> new FunctionType(List.of(), r, PURE_DET_NOTHROW),
                new CoreLoweringSpec.RangeOp(RangeOpKind.REVERSED, 0));
        addDelegated(
                out,
                CoreOpId.RANGE_ITERATOR,
                CoreTypeFamily.RANGE,
                "iterator",
                ElementFilter.DISCRETE_RANGE,
                (r, ctx) -> {
                    Type elem = Type.rangeElement(r);
                    return new FunctionType(
                            List.of(),
                            new JavaInstanceType(
                                    Iterator.class, List.of(elem != null ? elem : Type.ANY)),
                            PURE_DET_NOTHROW);
                },
                new CoreLoweringSpec.RangeOp(RangeOpKind.ITERATOR, 0));
        addDelegated(
                out,
                CoreOpId.RANGE_EQUALS,
                CoreTypeFamily.RANGE,
                "equals",
                ElementFilter.ANY,
                (r, ctx) ->
                        new FunctionType(
                                List.of(ArraySliceCoreSpecs.EQUALS_OTHER_PARAM),
                                Type.BOOL,
                                rangeElemEffects(unrefinedRangeElem(r))),
                new CoreLoweringSpec.RangeOp(RangeOpKind.EQUALS, 1));
        addDelegated(
                out,
                CoreOpId.RANGE_HASH_CODE,
                CoreTypeFamily.RANGE,
                "hashCode",
                ElementFilter.ANY,
                (r, ctx) ->
                        new FunctionType(
                                List.of(), Type.INT, rangeElemEffects(unrefinedRangeElem(r))),
                new CoreLoweringSpec.RangeOp(RangeOpKind.HASH_CODE, 0));
        addDelegated(
                out,
                CoreOpId.RANGE_TO_STRING,
                CoreTypeFamily.RANGE,
                "toString",
                ElementFilter.ANY,
                (r, ctx) ->
                        new FunctionType(
                                List.of(), Type.STRING, rangeElemEffects(unrefinedRangeElem(r))),
                new CoreLoweringSpec.RangeOp(RangeOpKind.TO_STRING, 0));
    }

    private static Type buildCollectionCopySig(CoreTypeFamily family, Type receiver) {
        JavaInstanceType instance = (JavaInstanceType) receiver;
        Class<?> iface = family.backingInterface();
        Type result =
                instance.typeArgCapabilities().isEmpty()
                        ? new JavaInstanceType(iface, instance.typeArguments())
                        : new JavaInstanceType(
                                iface, instance.typeArguments(), instance.typeArgCapabilities());
        return new FunctionType(List.of(), result, ArraySliceCoreSpecs.BORROW_ALLOC_UNIQUE);
    }

    private static Type buildMapLookupSig(boolean fill, Type receiver, MapLookupContext ctx) {
        Type keyType = Type.NULLABLE_ANY;
        Type valType = Type.NULLABLE_ANY;
        Capability keyCap = Capability.CONST_SHARED;
        Capability valCap = Capability.CONST_SHARED;
        EffectSet fnEffects = DEFAULT_MAP_HELPER_EFFECTS;
        if (ctx != null) {
            keyType = ctx.keyType();
            valType = ctx.valueType();
            keyCap = ctx.keyCap();
            valCap = ctx.valueCap();
            fnEffects = ctx.effects();
        } else if (receiver instanceof JavaInstanceType ji && ji.typeArguments().size() >= 2) {
            keyType = ji.typeArguments().get(0);
            valType = ji.typeArguments().get(1);
            if (ji.typeArgCapabilities().size() >= 2) {
                keyCap = ji.typeArgCapabilities().get(0);
                valCap = ji.typeArgCapabilities().get(1);
            }
        }
        CallableParam keyParam =
                fill
                        ? new CallableParam("key", keyType, false, false, false, keyCap.isMut())
                        : new CallableParam("key", keyType, false, false, true, false);
        Capability cbRetCap =
                fill
                        ? (valCap.isMut() ? Capability.MUT_SHARED : Capability.CONST_SHARED)
                        : (valCap.isMut() ? Capability.MUT_BORROWED : Capability.CONST_BORROWED);
        FunctionType builder0 =
                new FunctionType(
                        List.of(),
                        List.of(),
                        valType,
                        cbRetCap,
                        EffectSet.EMPTY,
                        Set.of(),
                        Set.of());
        FunctionType builder1 =
                new FunctionType(
                        List.of(),
                        List.of(keyParam),
                        valType,
                        cbRetCap,
                        EffectSet.EMPTY,
                        Set.of(),
                        Set.of());
        FunctionType arm0 =
                new FunctionType(
                        List.of(),
                        List.of(
                                keyParam,
                                new CallableParam("builder", builder0, false, false, true, false)),
                        valType,
                        cbRetCap,
                        fnEffects,
                        Set.of(1),
                        Set.of());
        FunctionType arm1 =
                new FunctionType(
                        List.of(),
                        List.of(
                                keyParam,
                                new CallableParam("builder", builder1, false, false, true, false)),
                        valType,
                        cbRetCap,
                        fnEffects,
                        Set.of(1),
                        Set.of());
        return new Type.Overloaded(List.of(arm0, arm1));
    }

    private static void registerCollectionHelperOps(List<CoreOpSpec> out) {
        CoreLoweringSpec copyLowering =
                new CoreLoweringSpec.CollectionHelper(CollectionHelperKind.COPY, 0, 0);
        for (var e :
                List.of(
                        Map.entry(CoreOpId.LIST_COPY, CoreTypeFamily.LIST),
                        Map.entry(CoreOpId.SET_COPY, CoreTypeFamily.SET),
                        Map.entry(CoreOpId.SORTED_SET_COPY, CoreTypeFamily.SORTED_SET),
                        Map.entry(CoreOpId.MAP_COPY, CoreTypeFamily.MAP),
                        Map.entry(CoreOpId.SORTED_MAP_COPY, CoreTypeFamily.SORTED_MAP))) {
            CoreTypeFamily fam = e.getValue();
            addDelegated(
                    out,
                    e.getKey(),
                    fam,
                    "copy",
                    ElementFilter.ANY,
                    (r, ctx) -> buildCollectionCopySig(fam, r),
                    copyLowering);
        }
        addDelegated(
                out,
                CoreOpId.LIST_SLICE,
                CoreTypeFamily.LIST,
                "slice",
                ElementFilter.ANY,
                (r, ctx) -> {
                    JavaInstanceType instance = (JavaInstanceType) r;
                    Type result =
                            instance.typeArgCapabilities().isEmpty()
                                    ? new JavaInstanceType(List.class, instance.typeArguments())
                                    : new JavaInstanceType(
                                            List.class,
                                            instance.typeArguments(),
                                            instance.typeArgCapabilities());
                    return new FunctionType(
                            List.of(
                                    ArraySliceCoreSpecs.START_PARAM,
                                    ArraySliceCoreSpecs.OPT_END_PARAM),
                            result,
                            ArraySliceCoreSpecs.BORROW_ALLOC_UNIQUE);
                },
                new CoreLoweringSpec.CollectionHelper(CollectionHelperKind.LIST_SLICE, 1, 2));
        addDelegated(
                out,
                CoreOpId.LIST_AT,
                CoreTypeFamily.LIST,
                "at",
                ElementFilter.ANY,
                (r, ctx) -> {
                    JavaInstanceType instance = (JavaInstanceType) r;
                    return new JavaMethodType(
                            instance.type(),
                            instance.typeArguments(),
                            instance.typeArgCapabilities(),
                            "get",
                            List.of());
                },
                new CoreLoweringSpec.CollectionHelper(CollectionHelperKind.LIST_AT, 1, 1));
        addDelegated(
                out,
                CoreOpId.LIST_REMOVE_AT,
                CoreTypeFamily.LIST,
                "removeAt",
                ElementFilter.ANY,
                (r, ctx) -> {
                    JavaInstanceType instance = (JavaInstanceType) r;
                    Type elem =
                            instance.typeArguments().isEmpty()
                                    ? Type.NULLABLE_ANY
                                    : instance.typeArguments().get(0);
                    Capability elemCap =
                            instance.typeArgCapabilities().isEmpty()
                                    ? Capability.CONST_SHARED
                                    : instance.typeArgCapabilities().get(0);
                    EffectSet mutListFx =
                            EffectSet.ofDeclared(
                                    EnumSet.of(
                                            Effect.HERMETIC,
                                            Effect.DETERMINISTIC,
                                            Effect.THREADSAFE),
                                    true,
                                    true,
                                    false,
                                    false,
                                    false,
                                    false,
                                    true);
                    return new FunctionType(
                            List.of(),
                            List.of(
                                    new CallableParam(
                                            "index", Type.INT, false, false, true, false)),
                            elem,
                            elemCap,
                            mutListFx,
                            Set.of(),
                            Set.of());
                },
                new CoreLoweringSpec.CollectionHelper(CollectionHelperKind.LIST_REMOVE_AT, 1, 1));
        for (var e :
                List.of(
                        Map.entry(CoreOpId.MAP_GET_OR_BUILD, CoreTypeFamily.MAP),
                        Map.entry(CoreOpId.SORTED_MAP_GET_OR_BUILD, CoreTypeFamily.SORTED_MAP))) {
            addDelegated(
                    out,
                    e.getKey(),
                    e.getValue(),
                    "getOrBuild",
                    ElementFilter.ANY,
                    (r, ctx) -> buildMapLookupSig(false, r, ctx),
                    new CoreLoweringSpec.CollectionHelper(
                            CollectionHelperKind.MAP_GET_OR_BUILD, 2, 2));
        }
        for (var e :
                List.of(
                        Map.entry(CoreOpId.MAP_GET_OR_FILL, CoreTypeFamily.MAP),
                        Map.entry(CoreOpId.SORTED_MAP_GET_OR_FILL, CoreTypeFamily.SORTED_MAP))) {
            addDelegated(
                    out,
                    e.getKey(),
                    e.getValue(),
                    "getOrFill",
                    ElementFilter.ANY,
                    (r, ctx) -> buildMapLookupSig(true, r, ctx),
                    new CoreLoweringSpec.CollectionHelper(
                            CollectionHelperKind.MAP_GET_OR_FILL, 2, 2));
        }
    }

    private static FunctionType flagSetFn(List<CallableParam> params, Type result) {
        return new FunctionType(
                List.of(),
                params,
                result,
                Capability.CONST_SHARED,
                FLAGSET_PURE_NOTHROW_TERMINATING,
                Set.of(),
                Set.of());
    }

    private static Type coreFlagSetBitsSig(Type r, boolean nullable) {
        InstanceType enumType = ((Type.CoreFlagSet) r).enumType();
        if (enumType == null) {
            return Type.ERROR;
        }
        Type.FlagSet fsType = new Type.FlagSet(enumType);
        FlagSetLayout layout = fsType.layout();
        Type bitsType = layout != null ? layout.bitsType() : Type.INT;
        return flagSetFn(
                List.of(
                        new CallableParam(
                                "bits",
                                bitsType,
                                false,
                                false,
                                false,
                                false,
                                Capability.CONST_SHARED)),
                nullable ? Type.union(fsType, Type.NULL) : fsType);
    }

    private static void registerFlagSetOps(List<CoreOpSpec> out) {
        SignatureTemplate propFactorySig =
                (r, ctx) -> {
                    InstanceType enumType = ((Type.CoreFlagSet) r).enumType();
                    return enumType != null ? new Type.FlagSet(enumType) : Type.ERROR;
                };
        addDelegated(
                out,
                CoreOpId.FLAGSET_EMPTY,
                CoreTypeFamily.FLAGSET_FACTORY,
                "empty",
                ElementFilter.ANY,
                propFactorySig,
                new CoreLoweringSpec.FlagSetOp(FlagSetOpKind.EMPTY, true, true));
        addDelegated(
                out,
                CoreOpId.FLAGSET_ALL,
                CoreTypeFamily.FLAGSET_FACTORY,
                "all",
                ElementFilter.ANY,
                propFactorySig,
                new CoreLoweringSpec.FlagSetOp(FlagSetOpKind.ALL, true, true));
        addDelegated(
                out,
                CoreOpId.FLAGSET_OF,
                CoreTypeFamily.FLAGSET_FACTORY,
                "of",
                ElementFilter.ANY,
                (r, ctx) -> {
                    InstanceType enumType = ((Type.CoreFlagSet) r).enumType();
                    return enumType == null
                            ? Type.ERROR
                            : flagSetFn(
                                    List.of(
                                            new CallableParam(
                                                    "flags",
                                                    enumType,
                                                    false,
                                                    false,
                                                    true,
                                                    false,
                                                    Capability.CONST_SHARED)),
                                    new Type.FlagSet(enumType));
                },
                new CoreLoweringSpec.FlagSetOp(FlagSetOpKind.OF, false, true));
        addDelegated(
                out,
                CoreOpId.FLAGSET_FROM_BITS,
                CoreTypeFamily.FLAGSET_FACTORY,
                "fromBits",
                ElementFilter.ANY,
                (r, ctx) -> coreFlagSetBitsSig(r, true),
                new CoreLoweringSpec.FlagSetOp(FlagSetOpKind.FROM_BITS, false, true));
        addDelegated(
                out,
                CoreOpId.FLAGSET_FROM_BITS_TRUNCATING,
                CoreTypeFamily.FLAGSET_FACTORY,
                "fromBitsTruncating",
                ElementFilter.ANY,
                (r, ctx) -> coreFlagSetBitsSig(r, false),
                new CoreLoweringSpec.FlagSetOp(FlagSetOpKind.FROM_BITS_TRUNCATING, false, true));

        addDelegated(
                out,
                CoreOpId.FLAGSET_BITS,
                CoreTypeFamily.FLAGSET,
                "bits",
                ElementFilter.ANY,
                (r, ctx) -> {
                    FlagSetLayout layout = ((Type.FlagSet) r).layout();
                    return layout != null ? layout.boundedBitsType() : Type.INT;
                },
                new CoreLoweringSpec.FlagSetOp(FlagSetOpKind.BITS, true, false));
        addDelegated(
                out,
                CoreOpId.FLAGSET_HAS,
                CoreTypeFamily.FLAGSET,
                "has",
                ElementFilter.ANY,
                (r, ctx) ->
                        flagSetFn(
                                List.of(
                                        new CallableParam(
                                                "flag",
                                                ((Type.FlagSet) r).enumType(),
                                                false,
                                                false,
                                                false,
                                                false,
                                                Capability.CONST_SHARED)),
                                Type.BOOL),
                new CoreLoweringSpec.FlagSetOp(FlagSetOpKind.HAS, false, false));

        SignatureTemplate setPredSig =
                (r, ctx) ->
                        flagSetFn(
                                List.of(
                                        new CallableParam(
                                                "other",
                                                r,
                                                false,
                                                false,
                                                false,
                                                false,
                                                Capability.CONST_SHARED)),
                                Type.BOOL);
        addDelegated(
                out,
                CoreOpId.FLAGSET_HAS_ALL,
                CoreTypeFamily.FLAGSET,
                "hasAll",
                ElementFilter.ANY,
                setPredSig,
                new CoreLoweringSpec.FlagSetOp(FlagSetOpKind.HAS_ALL, false, false));
        addDelegated(
                out,
                CoreOpId.FLAGSET_HAS_ANY,
                CoreTypeFamily.FLAGSET,
                "hasAny",
                ElementFilter.ANY,
                setPredSig,
                new CoreLoweringSpec.FlagSetOp(FlagSetOpKind.HAS_ANY, false, false));

        SignatureTemplate flagUpdateSig =
                (r, ctx) ->
                        flagSetFn(
                                List.of(
                                        new CallableParam(
                                                "flag",
                                                ((Type.FlagSet) r).enumType(),
                                                false,
                                                false,
                                                false,
                                                false,
                                                Capability.CONST_SHARED)),
                                r);
        addDelegated(
                out,
                CoreOpId.FLAGSET_WITH,
                CoreTypeFamily.FLAGSET,
                "with",
                ElementFilter.ANY,
                flagUpdateSig,
                new CoreLoweringSpec.FlagSetOp(FlagSetOpKind.WITH, false, false));
        addDelegated(
                out,
                CoreOpId.FLAGSET_WITHOUT,
                CoreTypeFamily.FLAGSET,
                "without",
                ElementFilter.ANY,
                flagUpdateSig,
                new CoreLoweringSpec.FlagSetOp(FlagSetOpKind.WITHOUT, false, false));
        addDelegated(
                out,
                CoreOpId.FLAGSET_IS_EMPTY,
                CoreTypeFamily.FLAGSET,
                "isEmpty",
                ElementFilter.ANY,
                (r, ctx) -> flagSetFn(List.of(), Type.BOOL),
                new CoreLoweringSpec.FlagSetOp(FlagSetOpKind.IS_EMPTY, false, false));
        addDelegated(
                out,
                CoreOpId.FLAGSET_SIZE,
                CoreTypeFamily.FLAGSET,
                "size",
                ElementFilter.ANY,
                (r, ctx) -> {
                    FlagSetLayout layout = ((Type.FlagSet) r).layout();
                    return flagSetFn(
                            List.of(), layout != null ? layout.sizeType() : Type.NONNEG_INT);
                },
                new CoreLoweringSpec.FlagSetOp(FlagSetOpKind.SIZE, false, false));
        addDelegated(
                out,
                CoreOpId.FLAGSET_TO_STRING,
                CoreTypeFamily.FLAGSET,
                "toString",
                ElementFilter.ANY,
                (r, ctx) -> flagSetFn(List.of(), Type.STRING),
                new CoreLoweringSpec.FlagSetOp(FlagSetOpKind.TO_STRING, false, false));
        addDelegated(
                out,
                CoreOpId.FLAGSET_HASH_CODE,
                CoreTypeFamily.FLAGSET,
                "hashCode",
                ElementFilter.ANY,
                (r, ctx) -> flagSetFn(List.of(), Type.INT),
                new CoreLoweringSpec.FlagSetOp(FlagSetOpKind.HASH_CODE, false, false));
        addDelegated(
                out,
                CoreOpId.FLAGSET_EQUALS,
                CoreTypeFamily.FLAGSET,
                "equals",
                ElementFilter.ANY,
                (r, ctx) ->
                        flagSetFn(
                                List.of(
                                        new CallableParam(
                                                "other",
                                                Type.NULLABLE_ANY,
                                                false,
                                                false,
                                                false,
                                                false,
                                                Capability.CONST_BORROWED)),
                                Type.BOOL),
                new CoreLoweringSpec.FlagSetOp(FlagSetOpKind.EQUALS, false, false));
    }

    private static void registerScalarOps(List<CoreOpSpec> out) {
        addDelegated(
                out,
                CoreOpId.SCALAR_WRAP_BYTE,
                CoreTypeFamily.SCALAR_STATIC,
                "wrap",
                ElementFilter.ANY,
                (r, ctx) -> BYTE_WRAP_FN,
                new CoreLoweringSpec.ScalarOp(ScalarOpKind.WRAP_BYTE, 1));
        addDelegated(
                out,
                CoreOpId.SCALAR_WRAP_SHORT,
                CoreTypeFamily.SCALAR_STATIC,
                "wrap",
                ElementFilter.ANY,
                (r, ctx) -> SHORT_WRAP_FN,
                new CoreLoweringSpec.ScalarOp(ScalarOpKind.WRAP_SHORT, 1));
        addDelegated(
                out,
                CoreOpId.SCALAR_WRAP_INT,
                CoreTypeFamily.SCALAR_STATIC,
                "wrap",
                ElementFilter.ANY,
                (r, ctx) -> INT_WRAP_FN,
                new CoreLoweringSpec.ScalarOp(ScalarOpKind.WRAP_INT, 1));
        addDelegated(
                out,
                CoreOpId.SCALAR_TO_UNSIGNED_INT,
                CoreTypeFamily.SCALAR,
                "toUnsignedInt",
                ElementFilter.BYTE_OR_SHORT,
                (r, ctx) ->
                        Type.unrefined(r) == Type.BYTE
                                ? BYTE_TO_UNSIGNED_INT_FN
                                : SHORT_TO_UNSIGNED_INT_FN,
                new CoreLoweringSpec.ScalarOp(ScalarOpKind.TO_UNSIGNED_INT, 0));
        addDelegated(
                out,
                CoreOpId.SCALAR_TO_UNSIGNED_LONG,
                CoreTypeFamily.SCALAR,
                "toUnsignedLong",
                ElementFilter.INT_ONLY,
                (r, ctx) -> INT_TO_UNSIGNED_LONG_FN,
                new CoreLoweringSpec.ScalarOp(ScalarOpKind.TO_UNSIGNED_LONG, 0));
    }
}
