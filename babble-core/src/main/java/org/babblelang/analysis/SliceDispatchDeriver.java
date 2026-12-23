package org.babblelang.analysis;

import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.LoweringSink;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedLoweringData;

/**
 * Derives static {@link LoweringTargets.SliceOpTarget} metadata for {@code array} slice-creation
 * calls and all {@code slice of T} protocol calls ({@code BIP078-D2}, {@code BIP078-D5}).
 */
final class SliceDispatchDeriver {
    private SliceDispatchDeriver() {}

    private record FixedOp(LoweringTargets.SliceOpKind kind, int arity) {}

    private static final Map<String, FixedOp> ARRAY_FIXED_OPS =
            Map.of(
                    "asSlice", new FixedOp(LoweringTargets.SliceOpKind.OF_ARRAY, 0),
                    "slice", new FixedOp(LoweringTargets.SliceOpKind.OF_RANGE, 2),
                    "sliceMut", new FixedOp(LoweringTargets.SliceOpKind.OF_RANGE, 2),
                    "sliceLen", new FixedOp(LoweringTargets.SliceOpKind.OF_LEN, 2),
                    "sliceLenMut", new FixedOp(LoweringTargets.SliceOpKind.OF_LEN, 2),
                    "splitAt", new FixedOp(LoweringTargets.SliceOpKind.SPLIT_ARRAY_AT, 1),
                    "splitAtMut", new FixedOp(LoweringTargets.SliceOpKind.SPLIT_ARRAY_AT, 1),
                    "chunksMut", new FixedOp(LoweringTargets.SliceOpKind.CHUNKS_ARRAY, 1));

    private static final Map<String, FixedOp> SLICE_FIXED_OPS =
            Map.ofEntries(
                    Map.entry("slice", new FixedOp(LoweringTargets.SliceOpKind.SUB_RANGE, 2)),
                    Map.entry("sliceMut", new FixedOp(LoweringTargets.SliceOpKind.SUB_RANGE, 2)),
                    Map.entry("sliceLen", new FixedOp(LoweringTargets.SliceOpKind.SUB_LEN, 2)),
                    Map.entry("sliceLenMut", new FixedOp(LoweringTargets.SliceOpKind.SUB_LEN, 2)),
                    Map.entry(
                            "splitAt", new FixedOp(LoweringTargets.SliceOpKind.SPLIT_SLICE_AT, 1)),
                    Map.entry(
                            "splitAtMut",
                            new FixedOp(LoweringTargets.SliceOpKind.SPLIT_SLICE_AT, 1)),
                    Map.entry(
                            "chunksMut", new FixedOp(LoweringTargets.SliceOpKind.CHUNKS_SLICE, 1)),
                    Map.entry("size", new FixedOp(LoweringTargets.SliceOpKind.SIZE, 0)),
                    Map.entry("get", new FixedOp(LoweringTargets.SliceOpKind.GET, 1)),
                    Map.entry("at", new FixedOp(LoweringTargets.SliceOpKind.GET, 1)),
                    Map.entry("set", new FixedOp(LoweringTargets.SliceOpKind.SET, 2)),
                    Map.entry("toArray", new FixedOp(LoweringTargets.SliceOpKind.TO_ARRAY, 0)),
                    Map.entry("equals", new FixedOp(LoweringTargets.SliceOpKind.EQUALS, 1)),
                    Map.entry("mismatch", new FixedOp(LoweringTargets.SliceOpKind.MISMATCH, 1)),
                    Map.entry("hashCode", new FixedOp(LoweringTargets.SliceOpKind.HASH_CODE, 0)),
                    Map.entry("toString", new FixedOp(LoweringTargets.SliceOpKind.TO_STRING, 0)));

    private static final Map<String, FixedOp> SLICE_BYTE_OPS =
            Map.ofEntries(
                    Map.entry("getU8", new FixedOp(LoweringTargets.SliceOpKind.GET_U8, 1)),
                    Map.entry("getI16LE", new FixedOp(LoweringTargets.SliceOpKind.GET_I16_LE, 1)),
                    Map.entry("getI16BE", new FixedOp(LoweringTargets.SliceOpKind.GET_I16_BE, 1)),
                    Map.entry("getU16LE", new FixedOp(LoweringTargets.SliceOpKind.GET_U16_LE, 1)),
                    Map.entry("getU16BE", new FixedOp(LoweringTargets.SliceOpKind.GET_U16_BE, 1)),
                    Map.entry("getI32LE", new FixedOp(LoweringTargets.SliceOpKind.GET_I32_LE, 1)),
                    Map.entry("getI32BE", new FixedOp(LoweringTargets.SliceOpKind.GET_I32_BE, 1)),
                    Map.entry("getI64LE", new FixedOp(LoweringTargets.SliceOpKind.GET_I64_LE, 1)),
                    Map.entry("getI64BE", new FixedOp(LoweringTargets.SliceOpKind.GET_I64_BE, 1)),
                    Map.entry("getF32LE", new FixedOp(LoweringTargets.SliceOpKind.GET_F32_LE, 1)),
                    Map.entry("getF32BE", new FixedOp(LoweringTargets.SliceOpKind.GET_F32_BE, 1)),
                    Map.entry("getF64LE", new FixedOp(LoweringTargets.SliceOpKind.GET_F64_LE, 1)),
                    Map.entry("getF64BE", new FixedOp(LoweringTargets.SliceOpKind.GET_F64_BE, 1)),
                    Map.entry("setI16LE", new FixedOp(LoweringTargets.SliceOpKind.SET_I16_LE, 2)),
                    Map.entry("setI16BE", new FixedOp(LoweringTargets.SliceOpKind.SET_I16_BE, 2)),
                    Map.entry("setI32LE", new FixedOp(LoweringTargets.SliceOpKind.SET_I32_LE, 2)),
                    Map.entry("setI32BE", new FixedOp(LoweringTargets.SliceOpKind.SET_I32_BE, 2)),
                    Map.entry("setI64LE", new FixedOp(LoweringTargets.SliceOpKind.SET_I64_LE, 2)),
                    Map.entry("setI64BE", new FixedOp(LoweringTargets.SliceOpKind.SET_I64_BE, 2)),
                    Map.entry("setF32LE", new FixedOp(LoweringTargets.SliceOpKind.SET_F32_LE, 2)),
                    Map.entry("setF32BE", new FixedOp(LoweringTargets.SliceOpKind.SET_F32_BE, 2)),
                    Map.entry("setF64LE", new FixedOp(LoweringTargets.SliceOpKind.SET_F64_LE, 2)),
                    Map.entry("setF64BE", new FixedOp(LoweringTargets.SliceOpKind.SET_F64_BE, 2)));

    private static final Map<String, FixedOp> SLICE_FLOAT_OPS =
            Map.of(
                    "dot", new FixedOp(LoweringTargets.SliceOpKind.DOT, 1),
                    "scale", new FixedOp(LoweringTargets.SliceOpKind.SCALE, 1),
                    "axpy", new FixedOp(LoweringTargets.SliceOpKind.AXPY, 2));

    private static LoweringTargets.SliceOpKind matchFixed(
            FixedOp op, boolean hasNamed, int argCount) {
        return op != null && !hasNamed && argCount == op.arity() ? op.kind() : null;
    }

    static boolean derive(
            int nodeId,
            Object astOrigin,
            TypedExpr receiver,
            String name,
            List<TypedExpr.CallArg> arguments,
            TypedLoweringData lowering,
            LoweringSink sink) {
        if (receiver == null
                || DispatchTargetDeriver.unwrapWiden(receiver) instanceof TypedExpr.SuperRef) {
            return false;
        }
        boolean hasNamed = false;
        for (TypedExpr.CallArg arg : arguments) {
            if (arg.isSpread()) {
                return false;
            }
            if (arg.namedParam() != null) {
                hasNamed = true;
            }
        }
        int argc = arguments.size();
        Type rawRecv = DispatchTargetDeriver.rawType(receiver);
        if (rawRecv instanceof Type.Array arr) {
            LoweringTargets.SliceOpKind kind =
                    matchFixed(ARRAY_FIXED_OPS.get(name), hasNamed, argc);
            if (kind == null) {
                return false;
            }
            return recordTarget(nodeId, astOrigin, arr, kind, lowering, sink);
        }
        if (!(rawRecv instanceof Type.Slice sl)) {
            return false;
        }
        LoweringTargets.SliceOpKind kind = resolveSliceKind(sl, name, hasNamed, argc);
        if (kind == null) {
            return false;
        }
        return recordTarget(nodeId, astOrigin, new Type.Array(sl.element()), kind, lowering, sink);
    }

    private static LoweringTargets.SliceOpKind resolveSliceKind(
            Type.Slice sl, String name, boolean hasNamed, int argc) {
        if ("fill".equals(name)) {
            if (!hasNamed && argc == 1) {
                return LoweringTargets.SliceOpKind.FILL_ALL;
            }
            return argc >= 1 && argc <= 3 ? LoweringTargets.SliceOpKind.FILL_RANGE : null;
        }
        if ("copyTo".equals(name)) {
            return argc >= 1 && argc <= 4 ? LoweringTargets.SliceOpKind.COPY_TO : null;
        }
        FixedOp fixed = SLICE_FIXED_OPS.get(name);
        if (fixed != null) {
            return matchFixed(fixed, hasNamed, argc);
        }
        Type elem = Type.unrefined(sl.element());
        if (elem == Type.BYTE) {
            return matchFixed(SLICE_BYTE_OPS.get(name), hasNamed, argc);
        }
        if (elem == Type.FLOAT || elem == Type.DOUBLE) {
            return matchFixed(SLICE_FLOAT_OPS.get(name), hasNamed, argc);
        }
        return null;
    }

    private static boolean recordTarget(
            int nodeId,
            Object astOrigin,
            Type.Array arr,
            LoweringTargets.SliceOpKind kind,
            TypedLoweringData lowering,
            LoweringSink sink) {
        Class<?> arrCls = JavaTypeBridge.checkedArrayClass(arr);
        LoweringTargets.SliceOpTarget target =
                new LoweringTargets.SliceOpTarget(
                        kind, PrimitiveKind.of(arr.element()), arrCls, arrCls.getComponentType());
        lowering.setSliceOpTarget(nodeId, target);
        sink.onSliceOpTarget(astOrigin, target);
        return true;
    }
}
