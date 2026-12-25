package org.babblelang.analysis;

import java.lang.reflect.Method;
import java.lang.reflect.TypeVariable;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.effects.Effect;

/**
 * Member type signatures for built-in {@code array of T} bulk/binary operations, scalar {@code
 * .wrap}/{@code .toUnsignedInt}, and core collection {@code .copy()} ({@code BIP077-D6}).
 */
final class ArrayMemberTypes {
    private ArrayMemberTypes() {}

    static final Type UINT8_TYPE =
            new Type.BoundedScalar(Type.INT, PrimitiveKind.INT, IntBounds.of(0L, 255L));
    static final Type UINT16_TYPE =
            new Type.BoundedScalar(Type.INT, PrimitiveKind.INT, IntBounds.of(0L, 65535L));
    static final Type UINT32_TYPE =
            new Type.BoundedScalar(Type.LONG, PrimitiveKind.LONG, IntBounds.of(0L, 4294967295L));

    private static final Type INT_OR_LONG = Type.union(List.of(Type.INT, Type.LONG));

    private static final EffectSet ARRAY_READ_NOTHROW_EFFECTS =
            EffectSet.ofInferred(
                    EnumSet.of(
                            Effect.PURE,
                            Effect.HERMETIC,
                            Effect.DETERMINISTIC,
                            Effect.NOTHROW,
                            Effect.THREADSAFE),
                    false,
                    true,
                    false,
                    true);

    private static final EffectSet ARRAY_READ_EFFECTS =
            EffectSet.ofInferred(
                    EnumSet.of(
                            Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC, Effect.THREADSAFE),
                    false,
                    true,
                    false,
                    true);

    private static final EffectSet ARRAY_MUT_EFFECTS =
            EffectSet.ofInferred(
                    EnumSet.of(Effect.HERMETIC, Effect.DETERMINISTIC), true, true, false, true);

    private static final EffectSet ARRAY_ALLOC_EFFECTS =
            EffectSet.ofInferred(
                    EnumSet.of(Effect.HERMETIC, Effect.DETERMINISTIC, Effect.THREADSAFE),
                    false,
                    true,
                    true,
                    true);

    private static final EffectSet ARRAY_COPY_TO_EFFECTS =
            EffectSet.ofInferred(
                    EnumSet.of(Effect.HERMETIC, Effect.DETERMINISTIC), false, true, false, true);

    private static final Type.Function BYTE_WRAP =
            new Type.Function(
                    List.of(new Type.Parameter("value", INT_OR_LONG, false, false, true, false)),
                    Type.BYTE,
                    OperatorTypes.PURE_DET_NOTHROW);
    private static final Type.Function SHORT_WRAP =
            new Type.Function(
                    List.of(new Type.Parameter("value", INT_OR_LONG, false, false, true, false)),
                    Type.SHORT,
                    OperatorTypes.PURE_DET_NOTHROW);
    private static final Type.Function INT_WRAP =
            new Type.Function(
                    List.of(new Type.Parameter("value", Type.LONG, false, false, true, false)),
                    Type.INT,
                    OperatorTypes.PURE_DET_NOTHROW);

    private static final Type.Function BYTE_TO_UNSIGNED_INT =
            new Type.Function(List.of(), UINT8_TYPE, OperatorTypes.PURE_DET_NOTHROW);
    private static final Type.Function SHORT_TO_UNSIGNED_INT =
            new Type.Function(List.of(), UINT16_TYPE, OperatorTypes.PURE_DET_NOTHROW);
    private static final Type.Function INT_TO_UNSIGNED_LONG =
            new Type.Function(List.of(), UINT32_TYPE, OperatorTypes.PURE_DET_NOTHROW);

    private static final Type.Parameter OFF_PARAM =
            new Type.Parameter("off", Type.INT, false, false, true, false);

    private static final Type.Function GET_U8 =
            new Type.Function(List.of(OFF_PARAM), UINT8_TYPE, ARRAY_READ_EFFECTS);
    private static final Type.Function GET_I16 =
            new Type.Function(List.of(OFF_PARAM), Type.INT, ARRAY_READ_EFFECTS);
    private static final Type.Function GET_U16 =
            new Type.Function(List.of(OFF_PARAM), UINT16_TYPE, ARRAY_READ_EFFECTS);
    private static final Type.Function GET_I32 =
            new Type.Function(List.of(OFF_PARAM), Type.INT, ARRAY_READ_EFFECTS);
    private static final Type.Function GET_I64 =
            new Type.Function(List.of(OFF_PARAM), Type.LONG, ARRAY_READ_EFFECTS);
    private static final Type.Function GET_F32 =
            new Type.Function(List.of(OFF_PARAM), Type.FLOAT, ARRAY_READ_EFFECTS);
    private static final Type.Function GET_F64 =
            new Type.Function(List.of(OFF_PARAM), Type.DOUBLE, ARRAY_READ_EFFECTS);

    private static final Type.Function SET_I16 =
            new Type.Function(
                    List.of(
                            OFF_PARAM,
                            new Type.Parameter("value", Type.INT, false, false, true, false)),
                    Type.NULL,
                    ARRAY_MUT_EFFECTS);
    private static final Type.Function SET_I32 = SET_I16;
    private static final Type.Function SET_I64 =
            new Type.Function(
                    List.of(
                            OFF_PARAM,
                            new Type.Parameter("value", Type.LONG, false, false, true, false)),
                    Type.NULL,
                    ARRAY_MUT_EFFECTS);
    private static final Type.Function SET_F32 =
            new Type.Function(
                    List.of(
                            OFF_PARAM,
                            new Type.Parameter("value", Type.FLOAT, false, false, true, false)),
                    Type.NULL,
                    ARRAY_MUT_EFFECTS);
    private static final Type.Function SET_F64 =
            new Type.Function(
                    List.of(
                            OFF_PARAM,
                            new Type.Parameter("value", Type.DOUBLE, false, false, true, false)),
                    Type.NULL,
                    ARRAY_MUT_EFFECTS);

    static Type scalarStaticMember(String scalarName, String memberName) {
        if (!"wrap".equals(memberName)) {
            return null;
        }
        return switch (scalarName) {
            case "byte" -> BYTE_WRAP;
            case "short" -> SHORT_WRAP;
            case "int" -> INT_WRAP;
            default -> null;
        };
    }

    static Type scalarInstanceMember(Type receiver, String memberName) {
        Type base = Type.unrefined(receiver);
        if ("toUnsignedInt".equals(memberName)) {
            if (base == Type.BYTE) {
                return BYTE_TO_UNSIGNED_INT;
            }
            if (base == Type.SHORT) {
                return SHORT_TO_UNSIGNED_INT;
            }
            return null;
        }
        if ("toUnsignedLong".equals(memberName) && base == Type.INT) {
            return INT_TO_UNSIGNED_LONG;
        }
        return null;
    }

    static Type arrayBulkOrBinaryMember(Type.Array array, String name) {
        return switch (name) {
            case "fill" ->
                    new Type.Function(
                            List.of(
                                    new Type.Parameter(
                                            "value", array.element(), false, false, false, true),
                                    new Type.Parameter("start", Type.INT, true, false, true, false),
                                    new Type.Parameter("end", Type.INT, true, false, true, false)),
                            Type.NULL,
                            ARRAY_MUT_EFFECTS);
            case "copyOf" ->
                    new Type.Function(
                            List.of(
                                    new Type.Parameter(
                                            "newLength", Type.INT, true, false, true, false)),
                            array,
                            ARRAY_ALLOC_EFFECTS);
            case "copyTo" ->
                    new Type.Function(
                            List.of(
                                    new Type.Parameter(
                                            "dst",
                                            Type.union(
                                                    List.of(
                                                            array,
                                                            new Type.Slice(
                                                                    array.element(),
                                                                    array.elementCapability()))),
                                            false,
                                            false,
                                            false,
                                            false,
                                            Capability.MUT_BORROWED),
                                    new Type.Parameter(
                                            "dstOff", Type.INT, true, false, true, false),
                                    new Type.Parameter(
                                            "srcOff", Type.INT, true, false, true, false),
                                    new Type.Parameter("len", Type.INT, true, false, true, false)),
                            Type.NULL,
                            ARRAY_COPY_TO_EFFECTS);
            case "mismatch" ->
                    new Type.Function(
                            List.of(
                                    new Type.Parameter(
                                            "other",
                                            array,
                                            false,
                                            false,
                                            false,
                                            false,
                                            Capability.CONST_BORROWED)),
                            Type.INT,
                            ARRAY_READ_NOTHROW_EFFECTS);
            default -> {
                Type sliceCreation =
                        SliceMemberTypes.sliceCreationMember(
                                array.element(), array.elementCapability(), name);
                yield sliceCreation != null
                        ? sliceCreation
                        : byteBinaryMember(array.element(), name);
            }
        };
    }

    static Type byteBinaryMember(Type elemType, String name) {
        if (Type.unrefined(elemType) != Type.BYTE) {
            return null;
        }
        return switch (name) {
            case "getU8" -> GET_U8;
            case "getI16LE", "getI16BE" -> GET_I16;
            case "getU16LE", "getU16BE" -> GET_U16;
            case "getI32LE", "getI32BE" -> GET_I32;
            case "getI64LE", "getI64BE" -> GET_I64;
            case "getF32LE", "getF32BE" -> GET_F32;
            case "getF64LE", "getF64BE" -> GET_F64;
            case "setI16LE", "setI16BE" -> SET_I16;
            case "setI32LE", "setI32BE" -> SET_I32;
            case "setI64LE", "setI64BE" -> SET_I64;
            case "setF32LE", "setF32BE" -> SET_F32;
            case "setF64LE", "setF64BE" -> SET_F64;
            default -> null;
        };
    }

    static boolean isByteBinaryRead(String name) {
        return switch (name) {
            case "getU8",
                    "getI16LE",
                    "getI16BE",
                    "getU16LE",
                    "getU16BE",
                    "getI32LE",
                    "getI32BE",
                    "getI64LE",
                    "getI64BE",
                    "getF32LE",
                    "getF32BE",
                    "getF64LE",
                    "getF64BE" ->
                    true;
            default -> false;
        };
    }

    static boolean isByteBinaryWrite(String name) {
        return switch (name) {
            case "setI16LE",
                    "setI16BE",
                    "setI32LE",
                    "setI32BE",
                    "setI64LE",
                    "setI64BE",
                    "setF32LE",
                    "setF32BE",
                    "setF64LE",
                    "setF64BE" ->
                    true;
            default -> false;
        };
    }

    static Type collectionCopyMember(Type.JavaInstance instance, String name) {
        if (!"copy".equals(name) || JavaTypeBridge.hasJavaMethod(instance.type(), "copy")) {
            return null;
        }
        Class<?> cls = instance.type();
        Class<?> iface;
        if (java.util.List.class.isAssignableFrom(cls)) {
            iface = java.util.List.class;
        } else if (java.util.SortedSet.class.isAssignableFrom(cls)) {
            iface = java.util.SortedSet.class;
        } else if (java.util.Set.class.isAssignableFrom(cls)) {
            iface = java.util.Set.class;
        } else if (java.util.SortedMap.class.isAssignableFrom(cls)) {
            iface = java.util.SortedMap.class;
        } else if (java.util.Map.class.isAssignableFrom(cls)) {
            iface = java.util.Map.class;
        } else {
            return null;
        }
        Type result =
                instance.typeArgCapabilities().isEmpty()
                        ? new Type.JavaInstance(iface, instance.typeArguments())
                        : new Type.JavaInstance(
                                iface, instance.typeArguments(), instance.typeArgCapabilities());
        return new Type.Function(List.of(), result, ARRAY_ALLOC_EFFECTS);
    }

    static Type listSliceMember(Type.JavaInstance instance, String name) {
        if (!"slice".equals(name)
                || !java.util.List.class.isAssignableFrom(instance.type())
                || JavaTypeBridge.hasJavaMethod(instance.type(), "slice")) {
            return null;
        }
        Type result =
                instance.typeArgCapabilities().isEmpty()
                        ? new Type.JavaInstance(java.util.List.class, instance.typeArguments())
                        : new Type.JavaInstance(
                                java.util.List.class,
                                instance.typeArguments(),
                                instance.typeArgCapabilities());
        return new Type.Function(
                List.of(
                        new Type.Parameter("start", Type.INT, false, false, true, false),
                        new Type.Parameter("end", Type.INT, true, false, true, false)),
                result,
                ARRAY_ALLOC_EFFECTS);
    }

    static boolean isListSliceReceiver(Type recvType) {
        return recvType instanceof Type.JavaInstance ji
                && java.util.List.class.isAssignableFrom(ji.type())
                && !JavaTypeBridge.hasJavaMethod(ji.type(), "slice");
    }

    static String collectionCopyKind(Type recvType) {
        if (!(recvType instanceof Type.JavaInstance ji)
                || JavaTypeBridge.hasJavaMethod(ji.type(), "copy")) {
            return null;
        }
        Class<?> cls = ji.type();
        if (java.util.List.class.isAssignableFrom(cls)) return "list";
        if (java.util.SortedSet.class.isAssignableFrom(cls)) return "sortedset";
        if (java.util.Set.class.isAssignableFrom(cls)) return "set";
        if (java.util.SortedMap.class.isAssignableFrom(cls)) return "sortedmap";
        if (java.util.Map.class.isAssignableFrom(cls)) return "map";
        return null;
    }

    private static final Method MAP_GET_METHOD = resolveMapMethod("get", Object.class);
    private static final Method MAP_PUT_METHOD =
            resolveMapMethod("put", Object.class, Object.class);
    private static final TypeVariable<?>[] MAP_TYPE_PARAMS = Map.class.getTypeParameters();

    private static Method resolveMapMethod(String name, Class<?>... params) {
        try {
            return Map.class.getMethod(name, params);
        } catch (NoSuchMethodException e) {
            throw new AssertionError(e);
        }
    }

    static boolean isMapLookupHelperReceiver(Type recvType, String name) {
        return ("getOrBuild".equals(name) || "getOrFill".equals(name))
                && recvType instanceof Type.JavaInstance ji
                && Map.class.isAssignableFrom(ji.type())
                && !JavaTypeBridge.hasJavaMethod(ji.type(), name);
    }

    static Type mapLookupKeyType(Type.JavaInstance instance) {
        Map<TypeVariable<?>, Type> env =
                JavaTypeBridge.javaTypeEnv(instance.type(), instance.typeArguments());
        return env.getOrDefault(MAP_TYPE_PARAMS[0], Type.NULLABLE_ANY);
    }

    static Type mapLookupValueType(Type.JavaInstance instance) {
        Map<TypeVariable<?>, Type> env =
                JavaTypeBridge.javaTypeEnv(instance.type(), instance.typeArguments());
        return env.getOrDefault(MAP_TYPE_PARAMS[1], Type.NULLABLE_ANY);
    }

    static Capability mapLookupKeyCap(Type.JavaInstance instance) {
        if (instance.typeArgCapabilities().isEmpty()) {
            return Capability.CONST_SHARED;
        }
        Map<TypeVariable<?>, Capability> capEnv =
                JavaCapabilityEnv.build(instance.type(), instance.typeArgCapabilities());
        return capEnv.getOrDefault(MAP_TYPE_PARAMS[0], Capability.CONST_SHARED);
    }

    static Capability mapLookupValueCap(Type.JavaInstance instance) {
        if (instance.typeArgCapabilities().isEmpty()) {
            return Capability.CONST_SHARED;
        }
        Map<TypeVariable<?>, Capability> capEnv =
                JavaCapabilityEnv.build(instance.type(), instance.typeArgCapabilities());
        return capEnv.getOrDefault(MAP_TYPE_PARAMS[1], Capability.CONST_SHARED);
    }

    static Type mapLookupHelperMember(Type.JavaInstance instance, String name) {
        if (!isMapLookupHelperReceiver(instance, name)) {
            return null;
        }
        boolean fill = "getOrFill".equals(name);
        Type keyType = mapLookupKeyType(instance);
        Type valType = mapLookupValueType(instance);
        Capability keyCap = mapLookupKeyCap(instance);
        Capability valCap = mapLookupValueCap(instance);

        AxiomData.MemberAxiom getAx =
                BuiltinAxioms.current().methodAxiom(instance.type(), "get", MAP_GET_METHOD);
        AxiomData.MemberAxiom putAx =
                fill
                        ? BuiltinAxioms.current()
                                .methodAxiom(instance.type(), "put", MAP_PUT_METHOD)
                        : null;
        boolean mutRecv = fill || (getAx != null && getAx.effects().mutThis());
        boolean det =
                (getAx == null || getAx.effects().isDeterministic())
                        && (!fill || putAx == null || putAx.effects().isDeterministic());
        boolean threadsafe =
                (getAx == null || getAx.effects().isThreadsafe())
                        && (!fill || (putAx != null && putAx.effects().isThreadsafe()));
        EnumSet<Effect> effs = EnumSet.of(Effect.HERMETIC);
        if (det) {
            effs.add(Effect.DETERMINISTIC);
        }
        if (threadsafe) {
            effs.add(Effect.THREADSAFE);
        }
        EffectSet fnEffects = EffectSet.ofInferred(effs, mutRecv, true, false, true);

        Type.Parameter keyParam =
                fill
                        ? new Type.Parameter("key", keyType, false, false, false, keyCap.isMut())
                        : new Type.Parameter("key", keyType, false, false, true, false);
        Capability cbRetCap =
                fill
                        ? (valCap.isMut() ? Capability.MUT_SHARED : Capability.CONST_SHARED)
                        : (valCap.isMut() ? Capability.MUT_BORROWED : Capability.CONST_BORROWED);
        Type.Parameter cbKeyParam =
                fill
                        ? new Type.Parameter("key", keyType, false, false, false, keyCap.isMut())
                        : new Type.Parameter("key", keyType, false, false, true, false);
        Type.Function builder0 =
                new Type.Function(
                        List.of(),
                        List.of(),
                        valType,
                        cbRetCap,
                        EffectSet.EMPTY,
                        Set.of(),
                        Set.of());
        Type.Function builder1 =
                new Type.Function(
                        List.of(),
                        List.of(cbKeyParam),
                        valType,
                        cbRetCap,
                        EffectSet.EMPTY,
                        Set.of(),
                        Set.of());
        Type.Function arm0 =
                new Type.Function(
                        List.of(),
                        List.of(
                                keyParam,
                                new Type.Parameter("builder", builder0, false, false, true, false)),
                        valType,
                        cbRetCap,
                        fnEffects,
                        Set.of(1),
                        Set.of());
        Type.Function arm1 =
                new Type.Function(
                        List.of(),
                        List.of(
                                keyParam,
                                new Type.Parameter("builder", builder1, false, false, true, false)),
                        valType,
                        cbRetCap,
                        fnEffects,
                        Set.of(1),
                        Set.of());
        return new Type.Overloaded(List.of(arm0, arm1));
    }
}
