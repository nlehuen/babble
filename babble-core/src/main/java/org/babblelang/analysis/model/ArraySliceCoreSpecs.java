package org.babblelang.analysis.model;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.babblelang.analysis.model.CoreOpSpec.CoreEffectSpec;
import org.babblelang.analysis.model.CoreOpSpec.CoreEffectSpec.EffectRule;
import org.babblelang.analysis.model.CoreOpSpec.CoreEffectSpec.ParamModeKind;
import org.babblelang.analysis.model.CoreOpSpec.CoreEffectSpec.ReceiverModeKind;
import org.babblelang.analysis.model.CoreOpSpec.CoreEffectSpec.ReturnKind;
import org.babblelang.analysis.model.CoreOpSpec.CoreLoweringSpec;
import org.babblelang.analysis.model.CoreOpSpec.CoreLoweringSpec.ArityRule;
import org.babblelang.analysis.model.CoreOpSpec.ElementFilter;
import org.babblelang.analysis.model.CoreOpSpec.SignatureTemplate;
import org.babblelang.analysis.model.LoweringTargets.ArrayOpKind;
import org.babblelang.analysis.model.LoweringTargets.SliceOpKind;
import org.babblelang.effects.Effect;

/**
 * Declarative {@link CoreOpSpec} table for {@code array of T} and {@code slice of T} operations,
 * sharing binary-I/O and slice-view descriptors across both sequence families ({@code BIP098-D5}).
 */
final class ArraySliceCoreSpecs {
    private ArraySliceCoreSpecs() {}

    static final EffectSet BORROW_PURE_NOTHROW =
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

    static final EffectSet BORROW_PURE_READ =
            EffectSet.ofInferred(
                    EnumSet.of(
                            Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC, Effect.THREADSAFE),
                    false,
                    true,
                    false,
                    true);

    static final EffectSet BORROW_MUT_EFFECTS =
            EffectSet.ofInferred(
                    EnumSet.of(Effect.HERMETIC, Effect.DETERMINISTIC), true, true, false, true);

    static final EffectSet BORROW_ALLOC_UNIQUE =
            EffectSet.ofInferred(
                    EnumSet.of(Effect.HERMETIC, Effect.DETERMINISTIC, Effect.THREADSAFE),
                    false,
                    true,
                    true,
                    true);

    private static final EffectSet BORROW_COPY_TO_EFFECTS =
            EffectSet.ofInferred(
                    EnumSet.of(Effect.HERMETIC, Effect.DETERMINISTIC), false, true, false, true);

    static final CallableParam INDEX_PARAM =
            new CallableParam("index", Type.INT, false, false, true, false);
    static final CallableParam START_PARAM =
            new CallableParam("start", Type.INT, false, false, true, false);
    private static final CallableParam END_PARAM =
            new CallableParam("end", Type.INT, false, false, true, false);
    static final CallableParam OPT_START_PARAM =
            new CallableParam("start", Type.INT, true, false, true, false);
    static final CallableParam OPT_END_PARAM =
            new CallableParam("end", Type.INT, true, false, true, false);
    private static final CallableParam LEN_PARAM =
            new CallableParam("len", Type.INT, false, false, true, false);
    private static final CallableParam MID_PARAM =
            new CallableParam("mid", Type.INT, false, false, true, false);
    private static final CallableParam CHUNK_SIZE_PARAM =
            new CallableParam("chunkSize", Type.INT, false, false, true, false);
    private static final CallableParam OFF_PARAM =
            new CallableParam("off", Type.INT, false, false, true, false);
    static final CallableParam EQUALS_OTHER_PARAM =
            new CallableParam("other", Type.NULLABLE_ANY, false, false, true, false);

    private static final FunctionType SIZE_FN =
            new FunctionType(List.of(), Type.NONNEG_INT, BORROW_PURE_NOTHROW);
    private static final FunctionType ARRAY_EQUALS_FN =
            new FunctionType(List.of(EQUALS_OTHER_PARAM), Type.BOOL, BORROW_PURE_NOTHROW);
    private static final FunctionType ARRAY_HASH_CODE_FN =
            new FunctionType(List.of(), Type.INT, BORROW_PURE_NOTHROW);
    private static final FunctionType ARRAY_TO_STRING_FN =
            new FunctionType(List.of(), Type.STRING, BORROW_PURE_NOTHROW);
    private static final FunctionType SLICE_EQUALS_FN =
            new FunctionType(List.of(EQUALS_OTHER_PARAM), Type.BOOL, BORROW_PURE_READ);
    private static final FunctionType SLICE_HASH_CODE_FN =
            new FunctionType(List.of(), Type.INT, BORROW_PURE_READ);
    private static final FunctionType SLICE_TO_STRING_FN =
            new FunctionType(List.of(), Type.STRING, BORROW_PURE_READ);

    private static final FunctionType GET_U8_FN =
            new FunctionType(List.of(OFF_PARAM), CoreMemberRegistry.UINT8_TYPE, BORROW_PURE_READ);
    private static final FunctionType GET_I16_FN =
            new FunctionType(List.of(OFF_PARAM), Type.INT, BORROW_PURE_READ);
    private static final FunctionType GET_U16_FN =
            new FunctionType(List.of(OFF_PARAM), CoreMemberRegistry.UINT16_TYPE, BORROW_PURE_READ);
    private static final FunctionType GET_I32_FN =
            new FunctionType(List.of(OFF_PARAM), Type.INT, BORROW_PURE_READ);
    private static final FunctionType GET_I64_FN =
            new FunctionType(List.of(OFF_PARAM), Type.LONG, BORROW_PURE_READ);
    private static final FunctionType GET_F32_FN =
            new FunctionType(List.of(OFF_PARAM), Type.FLOAT, BORROW_PURE_READ);
    private static final FunctionType GET_F64_FN =
            new FunctionType(List.of(OFF_PARAM), Type.DOUBLE, BORROW_PURE_READ);

    private static final FunctionType SET_I16_FN =
            new FunctionType(
                    List.of(
                            OFF_PARAM,
                            new CallableParam("value", Type.INT, false, false, true, false)),
                    Type.NULL,
                    BORROW_MUT_EFFECTS);
    private static final FunctionType SET_I64_FN =
            new FunctionType(
                    List.of(
                            OFF_PARAM,
                            new CallableParam("value", Type.LONG, false, false, true, false)),
                    Type.NULL,
                    BORROW_MUT_EFFECTS);
    private static final FunctionType SET_F32_FN =
            new FunctionType(
                    List.of(
                            OFF_PARAM,
                            new CallableParam("value", Type.FLOAT, false, false, true, false)),
                    Type.NULL,
                    BORROW_MUT_EFFECTS);
    private static final FunctionType SET_F64_FN =
            new FunctionType(
                    List.of(
                            OFF_PARAM,
                            new CallableParam("value", Type.DOUBLE, false, false, true, false)),
                    Type.NULL,
                    BORROW_MUT_EFFECTS);

    private static final CoreEffectSpec EFF_ARRAY_BIN_READ =
            new CoreEffectSpec(
                    EffectRule.ALLOC_THROWING,
                    false,
                    ReceiverModeKind.CONST_BORROW,
                    ParamModeKind.ALL_IMMUTABLE_BORROW,
                    ReturnKind.IMMUTABLE_CONST_SHARED,
                    false,
                    false,
                    false);
    private static final CoreEffectSpec EFF_SLICE_BIN_READ =
            new CoreEffectSpec(
                    EffectRule.PURE_THROWING,
                    false,
                    ReceiverModeKind.CONST_BORROW,
                    ParamModeKind.ALL_IMMUTABLE_BORROW,
                    ReturnKind.IMMUTABLE_CONST_SHARED,
                    false,
                    false,
                    true);
    private static final CoreEffectSpec EFF_ARRAY_BIN_WRITE =
            new CoreEffectSpec(
                    EffectRule.ALLOC_THROWING,
                    false,
                    ReceiverModeKind.MUT_NO_REF_WRITE,
                    ParamModeKind.ALL_IMMUTABLE_BORROW,
                    ReturnKind.IMMUTABLE_CONST_SHARED,
                    true,
                    false,
                    false);
    private static final CoreEffectSpec EFF_SLICE_BIN_WRITE =
            new CoreEffectSpec(
                    EffectRule.ALLOC_THROWING,
                    false,
                    ReceiverModeKind.MUT_NO_REF_WRITE,
                    ParamModeKind.ALL_IMMUTABLE_BORROW,
                    ReturnKind.IMMUTABLE_CONST_SHARED,
                    true,
                    false,
                    true);

    private record SliceViewRow(
            String name,
            boolean nothrow,
            boolean mut,
            ArityRule arity,
            CoreOpId arrayId,
            SliceOpKind arrayKind,
            CoreOpId sliceId,
            SliceOpKind sliceKind) {}

    private static final List<SliceViewRow> SLICE_VIEW_ROWS =
            List.of(
                    new SliceViewRow(
                            "asSlice",
                            true,
                            false,
                            ArityRule.EXACT_POSITIONAL_0,
                            CoreOpId.ARRAY_AS_SLICE,
                            SliceOpKind.OF_ARRAY,
                            CoreOpId.SLICE_AS_SLICE,
                            null),
                    new SliceViewRow(
                            "slice",
                            false,
                            false,
                            ArityRule.EXACT_POSITIONAL_2,
                            CoreOpId.ARRAY_SLICE,
                            SliceOpKind.OF_RANGE,
                            CoreOpId.SLICE_SUB_SLICE,
                            SliceOpKind.SUB_RANGE),
                    new SliceViewRow(
                            "sliceLen",
                            false,
                            false,
                            ArityRule.EXACT_POSITIONAL_2,
                            CoreOpId.ARRAY_SLICE_LEN,
                            SliceOpKind.OF_LEN,
                            CoreOpId.SLICE_SUB_SLICE_LEN,
                            SliceOpKind.SUB_LEN),
                    new SliceViewRow(
                            "sliceMut",
                            false,
                            true,
                            ArityRule.EXACT_POSITIONAL_2,
                            CoreOpId.ARRAY_SLICE_MUT,
                            SliceOpKind.OF_RANGE,
                            CoreOpId.SLICE_SUB_SLICE_MUT,
                            SliceOpKind.SUB_RANGE),
                    new SliceViewRow(
                            "sliceLenMut",
                            false,
                            true,
                            ArityRule.EXACT_POSITIONAL_2,
                            CoreOpId.ARRAY_SLICE_LEN_MUT,
                            SliceOpKind.OF_LEN,
                            CoreOpId.SLICE_SUB_SLICE_LEN_MUT,
                            SliceOpKind.SUB_LEN),
                    new SliceViewRow(
                            "splitAt",
                            false,
                            false,
                            ArityRule.EXACT_POSITIONAL_1,
                            CoreOpId.ARRAY_SPLIT_AT,
                            SliceOpKind.SPLIT_ARRAY_AT,
                            CoreOpId.SLICE_SPLIT_AT,
                            SliceOpKind.SPLIT_SLICE_AT),
                    new SliceViewRow(
                            "splitAtMut",
                            false,
                            true,
                            ArityRule.EXACT_POSITIONAL_1,
                            CoreOpId.ARRAY_SPLIT_AT_MUT,
                            SliceOpKind.SPLIT_ARRAY_AT,
                            CoreOpId.SLICE_SPLIT_AT_MUT,
                            SliceOpKind.SPLIT_SLICE_AT),
                    new SliceViewRow(
                            "chunksMut",
                            false,
                            true,
                            ArityRule.EXACT_POSITIONAL_1,
                            CoreOpId.ARRAY_CHUNKS_MUT,
                            SliceOpKind.CHUNKS_ARRAY,
                            CoreOpId.SLICE_CHUNKS_MUT,
                            SliceOpKind.CHUNKS_SLICE));

    private record ByteOpRow(
            String name,
            FunctionType sig,
            boolean write,
            CoreOpId arrayId,
            ArrayOpKind arrayKind,
            CoreOpId sliceId,
            SliceOpKind sliceKind) {}

    private static final List<ByteOpRow> BYTE_OP_ROWS =
            List.of(
                    new ByteOpRow(
                            "getU8",
                            GET_U8_FN,
                            false,
                            CoreOpId.ARRAY_GET_U8,
                            ArrayOpKind.GET_U8,
                            CoreOpId.SLICE_GET_U8,
                            SliceOpKind.GET_U8),
                    new ByteOpRow(
                            "getI16LE",
                            GET_I16_FN,
                            false,
                            CoreOpId.ARRAY_GET_I16_LE,
                            ArrayOpKind.GET_I16_LE,
                            CoreOpId.SLICE_GET_I16_LE,
                            SliceOpKind.GET_I16_LE),
                    new ByteOpRow(
                            "getI16BE",
                            GET_I16_FN,
                            false,
                            CoreOpId.ARRAY_GET_I16_BE,
                            ArrayOpKind.GET_I16_BE,
                            CoreOpId.SLICE_GET_I16_BE,
                            SliceOpKind.GET_I16_BE),
                    new ByteOpRow(
                            "getU16LE",
                            GET_U16_FN,
                            false,
                            CoreOpId.ARRAY_GET_U16_LE,
                            ArrayOpKind.GET_U16_LE,
                            CoreOpId.SLICE_GET_U16_LE,
                            SliceOpKind.GET_U16_LE),
                    new ByteOpRow(
                            "getU16BE",
                            GET_U16_FN,
                            false,
                            CoreOpId.ARRAY_GET_U16_BE,
                            ArrayOpKind.GET_U16_BE,
                            CoreOpId.SLICE_GET_U16_BE,
                            SliceOpKind.GET_U16_BE),
                    new ByteOpRow(
                            "getI32LE",
                            GET_I32_FN,
                            false,
                            CoreOpId.ARRAY_GET_I32_LE,
                            ArrayOpKind.GET_I32_LE,
                            CoreOpId.SLICE_GET_I32_LE,
                            SliceOpKind.GET_I32_LE),
                    new ByteOpRow(
                            "getI32BE",
                            GET_I32_FN,
                            false,
                            CoreOpId.ARRAY_GET_I32_BE,
                            ArrayOpKind.GET_I32_BE,
                            CoreOpId.SLICE_GET_I32_BE,
                            SliceOpKind.GET_I32_BE),
                    new ByteOpRow(
                            "getI64LE",
                            GET_I64_FN,
                            false,
                            CoreOpId.ARRAY_GET_I64_LE,
                            ArrayOpKind.GET_I64_LE,
                            CoreOpId.SLICE_GET_I64_LE,
                            SliceOpKind.GET_I64_LE),
                    new ByteOpRow(
                            "getI64BE",
                            GET_I64_FN,
                            false,
                            CoreOpId.ARRAY_GET_I64_BE,
                            ArrayOpKind.GET_I64_BE,
                            CoreOpId.SLICE_GET_I64_BE,
                            SliceOpKind.GET_I64_BE),
                    new ByteOpRow(
                            "getF32LE",
                            GET_F32_FN,
                            false,
                            CoreOpId.ARRAY_GET_F32_LE,
                            ArrayOpKind.GET_F32_LE,
                            CoreOpId.SLICE_GET_F32_LE,
                            SliceOpKind.GET_F32_LE),
                    new ByteOpRow(
                            "getF32BE",
                            GET_F32_FN,
                            false,
                            CoreOpId.ARRAY_GET_F32_BE,
                            ArrayOpKind.GET_F32_BE,
                            CoreOpId.SLICE_GET_F32_BE,
                            SliceOpKind.GET_F32_BE),
                    new ByteOpRow(
                            "getF64LE",
                            GET_F64_FN,
                            false,
                            CoreOpId.ARRAY_GET_F64_LE,
                            ArrayOpKind.GET_F64_LE,
                            CoreOpId.SLICE_GET_F64_LE,
                            SliceOpKind.GET_F64_LE),
                    new ByteOpRow(
                            "getF64BE",
                            GET_F64_FN,
                            false,
                            CoreOpId.ARRAY_GET_F64_BE,
                            ArrayOpKind.GET_F64_BE,
                            CoreOpId.SLICE_GET_F64_BE,
                            SliceOpKind.GET_F64_BE),
                    new ByteOpRow(
                            "setI16LE",
                            SET_I16_FN,
                            true,
                            CoreOpId.ARRAY_SET_I16_LE,
                            ArrayOpKind.SET_I16_LE,
                            CoreOpId.SLICE_SET_I16_LE,
                            SliceOpKind.SET_I16_LE),
                    new ByteOpRow(
                            "setI16BE",
                            SET_I16_FN,
                            true,
                            CoreOpId.ARRAY_SET_I16_BE,
                            ArrayOpKind.SET_I16_BE,
                            CoreOpId.SLICE_SET_I16_BE,
                            SliceOpKind.SET_I16_BE),
                    new ByteOpRow(
                            "setI32LE",
                            SET_I16_FN,
                            true,
                            CoreOpId.ARRAY_SET_I32_LE,
                            ArrayOpKind.SET_I32_LE,
                            CoreOpId.SLICE_SET_I32_LE,
                            SliceOpKind.SET_I32_LE),
                    new ByteOpRow(
                            "setI32BE",
                            SET_I16_FN,
                            true,
                            CoreOpId.ARRAY_SET_I32_BE,
                            ArrayOpKind.SET_I32_BE,
                            CoreOpId.SLICE_SET_I32_BE,
                            SliceOpKind.SET_I32_BE),
                    new ByteOpRow(
                            "setI64LE",
                            SET_I64_FN,
                            true,
                            CoreOpId.ARRAY_SET_I64_LE,
                            ArrayOpKind.SET_I64_LE,
                            CoreOpId.SLICE_SET_I64_LE,
                            SliceOpKind.SET_I64_LE),
                    new ByteOpRow(
                            "setI64BE",
                            SET_I64_FN,
                            true,
                            CoreOpId.ARRAY_SET_I64_BE,
                            ArrayOpKind.SET_I64_BE,
                            CoreOpId.SLICE_SET_I64_BE,
                            SliceOpKind.SET_I64_BE),
                    new ByteOpRow(
                            "setF32LE",
                            SET_F32_FN,
                            true,
                            CoreOpId.ARRAY_SET_F32_LE,
                            ArrayOpKind.SET_F32_LE,
                            CoreOpId.SLICE_SET_F32_LE,
                            SliceOpKind.SET_F32_LE),
                    new ByteOpRow(
                            "setF32BE",
                            SET_F32_FN,
                            true,
                            CoreOpId.ARRAY_SET_F32_BE,
                            ArrayOpKind.SET_F32_BE,
                            CoreOpId.SLICE_SET_F32_BE,
                            SliceOpKind.SET_F32_BE),
                    new ByteOpRow(
                            "setF64LE",
                            SET_F64_FN,
                            true,
                            CoreOpId.ARRAY_SET_F64_LE,
                            ArrayOpKind.SET_F64_LE,
                            CoreOpId.SLICE_SET_F64_LE,
                            SliceOpKind.SET_F64_LE),
                    new ByteOpRow(
                            "setF64BE",
                            SET_F64_FN,
                            true,
                            CoreOpId.ARRAY_SET_F64_BE,
                            ArrayOpKind.SET_F64_BE,
                            CoreOpId.SLICE_SET_F64_BE,
                            SliceOpKind.SET_F64_BE));

    private static Type elemOf(Type r) {
        return r instanceof Type.Array a ? a.element() : ((Type.Slice) r).element();
    }

    private static Capability elemCapOf(Type r) {
        return r instanceof Type.Array a
                ? a.elementCapability()
                : ((Type.Slice) r).elementCapability();
    }

    private static SignatureTemplate constSig(Type fixed) {
        return (r, ctx) -> fixed;
    }

    private static TensorShape shapeOf(Type r) {
        return r instanceof Type.Array a ? a.shape() : ((Type.Slice) r).shape();
    }

    private static Type copyToSig(Type r) {
        Type elem = elemOf(r);
        Capability cap = elemCapOf(r);
        Type dstUnion = Type.union(List.of(new Type.Array(elem, cap), new Type.Slice(elem, cap)));
        return new FunctionType(
                List.of(
                        new CallableParam(
                                "dst",
                                dstUnion,
                                false,
                                false,
                                false,
                                false,
                                Capability.MUT_BORROWED),
                        new CallableParam("dstOff", Type.INT, true, false, true, false),
                        new CallableParam("srcOff", Type.INT, true, false, true, false),
                        new CallableParam("len", Type.INT, true, false, true, false)),
                Type.NULL,
                BORROW_COPY_TO_EFFECTS);
    }

    private static Type sliceCreationSig(Type r, Type elem, Capability elemCap, String name) {
        Type.Slice sliceType = new Type.Slice(elem, elemCap);
        return switch (name) {
            case "asSlice" ->
                    new FunctionType(
                            List.of(),
                            List.of(),
                            new Type.Slice(elem, shapeOf(r), elemCap),
                            Capability.CONST_BORROWED,
                            BORROW_PURE_NOTHROW,
                            Set.of(),
                            Set.of());
            case "slice" ->
                    new FunctionType(
                            List.of(),
                            List.of(START_PARAM, END_PARAM),
                            sliceType,
                            Capability.CONST_BORROWED,
                            BORROW_PURE_READ,
                            Set.of(),
                            Set.of());
            case "sliceLen" ->
                    new FunctionType(
                            List.of(),
                            List.of(START_PARAM, LEN_PARAM),
                            sliceType,
                            Capability.CONST_BORROWED,
                            BORROW_PURE_READ,
                            Set.of(),
                            Set.of());
            case "sliceMut" ->
                    new FunctionType(
                            List.of(),
                            List.of(START_PARAM, END_PARAM),
                            sliceType,
                            Capability.MUT_BORROWED,
                            BORROW_MUT_EFFECTS,
                            Set.of(),
                            Set.of());
            case "sliceLenMut" ->
                    new FunctionType(
                            List.of(),
                            List.of(START_PARAM, LEN_PARAM),
                            sliceType,
                            Capability.MUT_BORROWED,
                            BORROW_MUT_EFFECTS,
                            Set.of(),
                            Set.of());
            case "splitAt" ->
                    new FunctionType(
                            List.of(),
                            List.of(MID_PARAM),
                            new TupleType(
                                    List.of(
                                            new TupleElem(sliceType, Capability.CONST_BORROWED),
                                            new TupleElem(sliceType, Capability.CONST_BORROWED))),
                            Capability.CONST_BORROWED,
                            BORROW_PURE_READ,
                            Set.of(),
                            Set.of());
            case "splitAtMut" ->
                    new FunctionType(
                            List.of(),
                            List.of(MID_PARAM),
                            new TupleType(
                                    List.of(
                                            new TupleElem(sliceType, Capability.MUT_BORROWED),
                                            new TupleElem(sliceType, Capability.MUT_BORROWED))),
                            Capability.MUT_BORROWED,
                            BORROW_MUT_EFFECTS,
                            Set.of(),
                            Set.of());
            case "chunksMut" ->
                    new FunctionType(
                            List.of(),
                            List.of(CHUNK_SIZE_PARAM),
                            new JavaInstanceType(
                                    List.class,
                                    List.of(sliceType),
                                    List.of(Capability.MUT_BORROWED)),
                            Capability.MUT_BORROWED,
                            BORROW_MUT_EFFECTS,
                            Set.of(),
                            Set.of());
            default -> throw new IllegalArgumentException("Unknown slice op: " + name);
        };
    }

    static void registerAll(List<CoreOpSpec> out) {
        registerSequenceCommons(out, CoreTypeFamily.ARRAY);
        registerSequenceCommons(out, CoreTypeFamily.SLICE);

        // array-only copyOf & slice-only toArray / BLAS ops
        out.add(
                new CoreOpSpec(
                        CoreOpId.ARRAY_COPY_OF,
                        CoreTypeFamily.ARRAY,
                        "copyOf",
                        ElementFilter.ANY,
                        (r, ctx) ->
                                new FunctionType(
                                        List.of(
                                                new CallableParam(
                                                        "newLength",
                                                        Type.INT,
                                                        true,
                                                        false,
                                                        true,
                                                        false)),
                                        r,
                                        BORROW_ALLOC_UNIQUE),
                        new CoreEffectSpec(
                                EffectRule.COPY_OF_ARITY_DEPENDENT,
                                false,
                                ReceiverModeKind.CONST_BORROW,
                                ParamModeKind.ALL_IMMUTABLE_BORROW,
                                ReturnKind.FRESH_ARRAY_COPY_ELEM_ALIAS,
                                false,
                                false,
                                false),
                        new CoreLoweringSpec.ArrayOp(
                                ArrayOpKind.COPY_OF,
                                ArrayOpKind.COPY_OF_STRICT,
                                ArityRule.COPY_OF_0_TO_1)));

        out.add(
                new CoreOpSpec(
                        CoreOpId.SLICE_TO_ARRAY,
                        CoreTypeFamily.SLICE,
                        "toArray",
                        ElementFilter.ANY,
                        (r, ctx) ->
                                new FunctionType(
                                        List.of(),
                                        List.of(),
                                        new Type.Array(elemOf(r), shapeOf(r), elemCapOf(r)),
                                        Capability.MUT_UNIQUE,
                                        BORROW_ALLOC_UNIQUE,
                                        Set.of(),
                                        Set.of()),
                        new CoreEffectSpec(
                                EffectRule.ALLOC_NOTHROW,
                                true,
                                ReceiverModeKind.CONST_BORROW,
                                ParamModeKind.NONE,
                                ReturnKind.FRESH_ARRAY_UNALIASED,
                                false,
                                false,
                                true),
                        new CoreLoweringSpec.SliceOp(
                                SliceOpKind.TO_ARRAY, ArityRule.EXACT_POSITIONAL_0)));

        out.add(
                new CoreOpSpec(
                        CoreOpId.SLICE_DOT,
                        CoreTypeFamily.SLICE,
                        "dot",
                        ElementFilter.FLOAT_OR_DOUBLE,
                        (r, ctx) -> {
                            Type base = Type.unrefined(elemOf(r));
                            return new FunctionType(
                                    List.of(
                                            new CallableParam(
                                                    "other",
                                                    new Type.Slice(elemOf(r), elemCapOf(r)),
                                                    false,
                                                    false,
                                                    false,
                                                    false,
                                                    Capability.CONST_BORROWED)),
                                    base,
                                    BORROW_PURE_READ);
                        },
                        new CoreEffectSpec(
                                EffectRule.PURE_THROWING,
                                false,
                                ReceiverModeKind.CONST_BORROW,
                                ParamModeKind.ALL_CONST_BORROW,
                                ReturnKind.IMMUTABLE_CONST_SHARED,
                                false,
                                false,
                                true),
                        new CoreLoweringSpec.SliceOp(
                                SliceOpKind.DOT, ArityRule.EXACT_POSITIONAL_1)));

        out.add(
                new CoreOpSpec(
                        CoreOpId.SLICE_SCALE,
                        CoreTypeFamily.SLICE,
                        "scale",
                        ElementFilter.FLOAT_OR_DOUBLE,
                        (r, ctx) -> {
                            Type base = Type.unrefined(elemOf(r));
                            return new FunctionType(
                                    List.of(
                                            new CallableParam(
                                                    "alpha", base, false, false, true, false)),
                                    Type.NULL,
                                    BORROW_MUT_EFFECTS);
                        },
                        new CoreEffectSpec(
                                EffectRule.ALLOC_NOTHROW,
                                true,
                                ReceiverModeKind.MUT_NO_REF_WRITE,
                                ParamModeKind.ALL_IMMUTABLE_BORROW,
                                ReturnKind.IMMUTABLE_CONST_SHARED,
                                true,
                                false,
                                true),
                        new CoreLoweringSpec.SliceOp(
                                SliceOpKind.SCALE, ArityRule.EXACT_POSITIONAL_1)));

        out.add(
                new CoreOpSpec(
                        CoreOpId.SLICE_AXPY,
                        CoreTypeFamily.SLICE,
                        "axpy",
                        ElementFilter.FLOAT_OR_DOUBLE,
                        (r, ctx) -> {
                            Type base = Type.unrefined(elemOf(r));
                            return new FunctionType(
                                    List.of(
                                            new CallableParam(
                                                    "alpha", base, false, false, true, false),
                                            new CallableParam(
                                                    "x",
                                                    new Type.Slice(elemOf(r), elemCapOf(r)),
                                                    false,
                                                    false,
                                                    false,
                                                    false,
                                                    Capability.CONST_BORROWED)),
                                    Type.NULL,
                                    BORROW_MUT_EFFECTS);
                        },
                        new CoreEffectSpec(
                                EffectRule.ALLOC_THROWING,
                                false,
                                ReceiverModeKind.MUT_NO_REF_WRITE,
                                ParamModeKind.CONST_BORROW_X_AT_1,
                                ReturnKind.IMMUTABLE_CONST_SHARED,
                                true,
                                false,
                                true),
                        new CoreLoweringSpec.SliceOp(
                                SliceOpKind.AXPY, ArityRule.EXACT_POSITIONAL_2)));

        // Shared slice-view creation & sub-slicing table
        for (SliceViewRow row : SLICE_VIEW_ROWS) {
            CoreEffectSpec eff =
                    new CoreEffectSpec(
                            row.mut()
                                    ? EffectRule.ALLOC_THROWING
                                    : (row.nothrow()
                                            ? EffectRule.PURE_NOTHROW
                                            : EffectRule.PURE_THROWING),
                            row.nothrow(),
                            row.mut()
                                    ? ReceiverModeKind.MUT_NO_REF_WRITE
                                    : ReceiverModeKind.CONST_BORROW,
                            ParamModeKind.ALL_IMMUTABLE_BORROW,
                            row.mut() ? ReturnKind.BORROW_VIEW_MUT : ReturnKind.BORROW_VIEW_CONST,
                            false,
                            false,
                            true);
            SignatureTemplate sig =
                    (r, ctx) -> sliceCreationSig(r, elemOf(r), elemCapOf(r), row.name());
            out.add(
                    new CoreOpSpec(
                            row.arrayId(),
                            CoreTypeFamily.ARRAY,
                            row.name(),
                            ElementFilter.ANY,
                            sig,
                            eff,
                            new CoreLoweringSpec.SliceOp(row.arrayKind(), row.arity())));
            out.add(
                    new CoreOpSpec(
                            row.sliceId(),
                            CoreTypeFamily.SLICE,
                            row.name(),
                            ElementFilter.ANY,
                            sig,
                            eff,
                            row.sliceKind() != null
                                    ? new CoreLoweringSpec.SliceOp(row.sliceKind(), row.arity())
                                    : CoreLoweringSpec.NONE));
        }

        // Shared 23-op byte binary read/write table for both array of byte and slice of byte
        for (ByteOpRow row : BYTE_OP_ROWS) {
            ArityRule arity =
                    row.write() ? ArityRule.EXACT_POSITIONAL_2 : ArityRule.EXACT_POSITIONAL_1;
            SignatureTemplate sig = constSig(row.sig());
            out.add(
                    new CoreOpSpec(
                            row.arrayId(),
                            CoreTypeFamily.ARRAY,
                            row.name(),
                            ElementFilter.BYTE_ONLY,
                            sig,
                            row.write() ? EFF_ARRAY_BIN_WRITE : EFF_ARRAY_BIN_READ,
                            new CoreLoweringSpec.ArrayOp(row.arrayKind(), arity)));
            out.add(
                    new CoreOpSpec(
                            row.sliceId(),
                            CoreTypeFamily.SLICE,
                            row.name(),
                            ElementFilter.BYTE_ONLY,
                            sig,
                            row.write() ? EFF_SLICE_BIN_WRITE : EFF_SLICE_BIN_READ,
                            new CoreLoweringSpec.SliceOp(row.sliceKind(), arity)));
        }
    }

    private static void registerSequenceCommons(List<CoreOpSpec> out, CoreTypeFamily fam) {
        boolean sl = fam == CoreTypeFamily.SLICE;
        out.add(
                new CoreOpSpec(
                        sl ? CoreOpId.SLICE_SIZE : CoreOpId.ARRAY_SIZE,
                        fam,
                        "size",
                        ElementFilter.ANY,
                        constSig(SIZE_FN),
                        new CoreEffectSpec(
                                EffectRule.PURE_NOTHROW,
                                true,
                                ReceiverModeKind.IMMUTABLE_BORROW,
                                ParamModeKind.NONE,
                                ReturnKind.IMMUTABLE_CONST_SHARED,
                                false,
                                false,
                                sl),
                        sl
                                ? new CoreLoweringSpec.SliceOp(
                                        SliceOpKind.SIZE, ArityRule.EXACT_POSITIONAL_0)
                                : new CoreLoweringSpec.ArrayOp(
                                        ArrayOpKind.SIZE, ArityRule.EXACT_POSITIONAL_0)));

        SignatureTemplate getSig =
                (r, ctx) -> new FunctionType(List.of(INDEX_PARAM), elemOf(r), BORROW_PURE_READ);
        CoreEffectSpec getEff =
                new CoreEffectSpec(
                        EffectRule.ALLOC_THROWING,
                        false,
                        ReceiverModeKind.CONST_BORROW,
                        ParamModeKind.SINGLE_INDEX_BORROW,
                        ReturnKind.ELEMENT_PROJECTION,
                        false,
                        false,
                        sl);
        CoreLoweringSpec getLow =
                sl
                        ? new CoreLoweringSpec.SliceOp(
                                SliceOpKind.GET, ArityRule.EXACT_POSITIONAL_1)
                        : new CoreLoweringSpec.ArrayOp(
                                ArrayOpKind.GET, ArityRule.EXACT_POSITIONAL_1);
        out.add(
                new CoreOpSpec(
                        sl ? CoreOpId.SLICE_GET : CoreOpId.ARRAY_GET,
                        fam,
                        "get",
                        ElementFilter.ANY,
                        getSig,
                        getEff,
                        getLow));
        out.add(
                new CoreOpSpec(
                        sl ? CoreOpId.SLICE_AT : CoreOpId.ARRAY_AT,
                        fam,
                        "at",
                        ElementFilter.ANY,
                        getSig,
                        getEff,
                        getLow));

        out.add(
                new CoreOpSpec(
                        sl ? CoreOpId.SLICE_SET : CoreOpId.ARRAY_SET,
                        fam,
                        "set",
                        ElementFilter.ANY,
                        (r, ctx) ->
                                new FunctionType(
                                        List.of(
                                                INDEX_PARAM,
                                                new CallableParam(
                                                        "value", elemOf(r), false, false, false,
                                                        true)),
                                        Type.NULL,
                                        BORROW_MUT_EFFECTS),
                        new CoreEffectSpec(
                                EffectRule.ALLOC_THROWING,
                                false,
                                ReceiverModeKind.MUT_NO_REF_WRITE,
                                ParamModeKind.VALUE_AT_1,
                                ReturnKind.IMMUTABLE_CONST_SHARED,
                                true,
                                false,
                                sl),
                        sl
                                ? new CoreLoweringSpec.SliceOp(
                                        SliceOpKind.SET, ArityRule.EXACT_POSITIONAL_2)
                                : new CoreLoweringSpec.ArrayOp(
                                        ArrayOpKind.SET, ArityRule.EXACT_POSITIONAL_2)));

        out.add(
                new CoreOpSpec(
                        sl ? CoreOpId.SLICE_FILL : CoreOpId.ARRAY_FILL,
                        fam,
                        "fill",
                        ElementFilter.ANY,
                        (r, ctx) ->
                                new FunctionType(
                                        List.of(
                                                new CallableParam(
                                                        "value", elemOf(r), false, false, false,
                                                        true),
                                                OPT_START_PARAM,
                                                OPT_END_PARAM),
                                        Type.NULL,
                                        BORROW_MUT_EFFECTS),
                        new CoreEffectSpec(
                                EffectRule.FILL_ARITY_DEPENDENT,
                                false,
                                ReceiverModeKind.MUT_ELEM_DEPENDENT,
                                ParamModeKind.VALUE_AT_0,
                                ReturnKind.IMMUTABLE_CONST_SHARED,
                                true,
                                false,
                                sl),
                        sl
                                ? new CoreLoweringSpec.SliceOp(
                                        SliceOpKind.FILL_ALL,
                                        SliceOpKind.FILL_RANGE,
                                        ArityRule.FILL_1_TO_3)
                                : new CoreLoweringSpec.ArrayOp(
                                        ArrayOpKind.FILL_ALL,
                                        ArrayOpKind.FILL_RANGE,
                                        ArityRule.FILL_1_TO_3)));

        out.add(
                new CoreOpSpec(
                        sl ? CoreOpId.SLICE_COPY_TO : CoreOpId.ARRAY_COPY_TO,
                        fam,
                        "copyTo",
                        ElementFilter.ANY,
                        (r, ctx) -> copyToSig(r),
                        new CoreEffectSpec(
                                EffectRule.ALLOC_THROWING,
                                false,
                                ReceiverModeKind.IMMUTABLE_BORROW,
                                sl ? ParamModeKind.DST_AT_0 : ParamModeKind.DST_AT_0_WITH_MUT_CAP,
                                ReturnKind.IMMUTABLE_CONST_SHARED,
                                sl,
                                sl,
                                sl),
                        sl
                                ? new CoreLoweringSpec.SliceOp(
                                        SliceOpKind.COPY_TO, ArityRule.COPY_TO_1_TO_4)
                                : new CoreLoweringSpec.ArrayOp(
                                        ArrayOpKind.COPY_TO, ArityRule.COPY_TO_1_TO_4)));

        CoreEffectSpec eqEff =
                new CoreEffectSpec(
                        EffectRule.ELEM_EQUALITY,
                        false,
                        ReceiverModeKind.CONST_BORROW,
                        ParamModeKind.SINGLE_OPTIONAL_CONST_BORROW,
                        ReturnKind.IMMUTABLE_CONST_SHARED,
                        false,
                        false,
                        sl);
        out.add(
                new CoreOpSpec(
                        sl ? CoreOpId.SLICE_EQUALS : CoreOpId.ARRAY_EQUALS,
                        fam,
                        "equals",
                        ElementFilter.ANY,
                        constSig(sl ? SLICE_EQUALS_FN : ARRAY_EQUALS_FN),
                        eqEff,
                        sl
                                ? new CoreLoweringSpec.SliceOp(
                                        SliceOpKind.EQUALS, ArityRule.EXACT_POSITIONAL_1)
                                : new CoreLoweringSpec.ArrayOp(
                                        ArrayOpKind.EQUALS, ArityRule.EXACT_POSITIONAL_1)));

        out.add(
                new CoreOpSpec(
                        sl ? CoreOpId.SLICE_MISMATCH : CoreOpId.ARRAY_MISMATCH,
                        fam,
                        "mismatch",
                        ElementFilter.ANY,
                        (r, ctx) ->
                                new FunctionType(
                                        List.of(
                                                new CallableParam(
                                                        "other",
                                                        sl
                                                                ? new Type.Slice(
                                                                        elemOf(r), elemCapOf(r))
                                                                : new Type.Array(
                                                                        elemOf(r), elemCapOf(r)),
                                                        false,
                                                        false,
                                                        false,
                                                        false,
                                                        Capability.CONST_BORROWED)),
                                        Type.INT,
                                        BORROW_PURE_NOTHROW),
                        eqEff,
                        sl
                                ? new CoreLoweringSpec.SliceOp(
                                        SliceOpKind.MISMATCH, ArityRule.EXACT_POSITIONAL_1)
                                : new CoreLoweringSpec.ArrayOp(
                                        ArrayOpKind.MISMATCH, ArityRule.EXACT_POSITIONAL_1)));

        out.add(
                new CoreOpSpec(
                        sl ? CoreOpId.SLICE_HASH_CODE : CoreOpId.ARRAY_HASH_CODE,
                        fam,
                        "hashCode",
                        ElementFilter.ANY,
                        constSig(sl ? SLICE_HASH_CODE_FN : ARRAY_HASH_CODE_FN),
                        new CoreEffectSpec(
                                EffectRule.ELEM_HASH_CODE,
                                false,
                                ReceiverModeKind.CONST_BORROW,
                                ParamModeKind.NONE,
                                ReturnKind.IMMUTABLE_CONST_SHARED,
                                false,
                                false,
                                sl),
                        sl
                                ? new CoreLoweringSpec.SliceOp(
                                        SliceOpKind.HASH_CODE, ArityRule.EXACT_POSITIONAL_0)
                                : new CoreLoweringSpec.ArrayOp(
                                        ArrayOpKind.HASH_CODE, ArityRule.EXACT_POSITIONAL_0)));

        out.add(
                new CoreOpSpec(
                        sl ? CoreOpId.SLICE_TO_STRING : CoreOpId.ARRAY_TO_STRING,
                        fam,
                        "toString",
                        ElementFilter.ANY,
                        constSig(sl ? SLICE_TO_STRING_FN : ARRAY_TO_STRING_FN),
                        new CoreEffectSpec(
                                EffectRule.ELEM_TO_STRING,
                                false,
                                ReceiverModeKind.CONST_BORROW,
                                ParamModeKind.NONE,
                                ReturnKind.IMMUTABLE_CONST_SHARED,
                                false,
                                false,
                                sl),
                        sl
                                ? new CoreLoweringSpec.SliceOp(
                                        SliceOpKind.TO_STRING, ArityRule.EXACT_POSITIONAL_0)
                                : new CoreLoweringSpec.ArrayOp(
                                        ArrayOpKind.TO_STRING, ArityRule.EXACT_POSITIONAL_0)));
    }
}
