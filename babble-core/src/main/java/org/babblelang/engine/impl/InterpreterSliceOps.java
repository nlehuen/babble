package org.babblelang.engine.impl;

import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.runtime.jvm.ScriptRuntime;
import org.babblelang.runtime.jvm.Slice;
import org.babblelang.runtime.jvm.Values;

/**
 * Interpreter execution helpers for {@code slice of T} and {@code array} slice-creation operations
 * ({@code BIP078-D2}, {@code BIP078-D3}, {@code BIP078-D5}).
 */
final class InterpreterSliceOps {
    private InterpreterSliceOps() {}

    static Object execute(
            LoweringTargets.SliceOpTarget target,
            Object receiver,
            Object[] args,
            String[] argNames,
            ScriptRuntime runtime) {
        Object raw = Values.unwrap(receiver);
        InterpreterAdTape.rejectTracked("an operation on arrays or slices", raw);
        InterpreterAdTape.rejectTracked("an operation on arrays or slices", args);
        return switch (target.kind()) {
            case OF_ARRAY -> Slice.ofArray(raw);
            case OF_RANGE ->
                    Slice.ofRange(
                            raw, ((Number) args[0]).intValue(), ((Number) args[1]).intValue());
            case OF_LEN ->
                    Slice.ofLen(raw, ((Number) args[0]).intValue(), ((Number) args[1]).intValue());
            case SPLIT_ARRAY_AT -> Slice.splitArrayAt(raw, ((Number) args[0]).intValue());
            case CHUNKS_ARRAY -> Slice.chunksOfArray(raw, ((Number) args[0]).intValue());
            case SUB_RANGE ->
                    ((Slice) raw)
                            .subRange(((Number) args[0]).intValue(), ((Number) args[1]).intValue());
            case SUB_LEN ->
                    ((Slice) raw)
                            .subLen(((Number) args[0]).intValue(), ((Number) args[1]).intValue());
            case SPLIT_SLICE_AT -> ((Slice) raw).splitAt(((Number) args[0]).intValue());
            case CHUNKS_SLICE -> ((Slice) raw).chunks(((Number) args[0]).intValue());
            case SIZE -> ((Slice) raw).size();
            case GET -> ((Slice) raw).get(((Number) args[0]).intValue());
            case SET -> {
                ((Slice) raw).set(((Number) args[0]).intValue(), args[1]);
                yield null;
            }
            case FILL_ALL -> {
                ((Slice) raw).fill(args[0]);
                yield null;
            }
            case FILL_RANGE -> {
                Slice sl = (Slice) raw;
                Object val = pickArg(args, argNames, "value", 0, null);
                int start = ((Number) pickArg(args, argNames, "start", 1, 0)).intValue();
                int end = ((Number) pickArg(args, argNames, "end", 2, sl.length)).intValue();
                sl.fillRange(start, end, val);
                yield null;
            }
            case COPY_TO -> {
                Slice sl = (Slice) raw;
                Object dst = pickArg(args, argNames, "dst", 0, null);
                int dstOff = ((Number) pickArg(args, argNames, "dstOff", 1, 0)).intValue();
                int srcOff = ((Number) pickArg(args, argNames, "srcOff", 2, 0)).intValue();
                int len =
                        ((Number) pickArg(args, argNames, "len", 3, sl.length - srcOff)).intValue();
                sl.copyTo(dst, dstOff, srcOff, len);
                yield null;
            }
            case TO_ARRAY -> ((Slice) raw).toArray();
            case EQUALS -> ((Slice) raw).equals(args[0]);
            case MISMATCH -> ((Slice) raw).mismatch((Slice) Values.unwrap(args[0]));
            case HASH_CODE -> ((Slice) raw).hashCode();
            case TO_STRING -> ((Slice) raw).toString();
            case GET_U8 -> ((Slice) raw).getU8(((Number) args[0]).intValue());
            case GET_I16_LE -> ((Slice) raw).getI16LE(((Number) args[0]).intValue());
            case GET_I16_BE -> ((Slice) raw).getI16BE(((Number) args[0]).intValue());
            case GET_U16_LE -> ((Slice) raw).getU16LE(((Number) args[0]).intValue());
            case GET_U16_BE -> ((Slice) raw).getU16BE(((Number) args[0]).intValue());
            case GET_I32_LE -> ((Slice) raw).getI32LE(((Number) args[0]).intValue());
            case GET_I32_BE -> ((Slice) raw).getI32BE(((Number) args[0]).intValue());
            case GET_I64_LE -> ((Slice) raw).getI64LE(((Number) args[0]).intValue());
            case GET_I64_BE -> ((Slice) raw).getI64BE(((Number) args[0]).intValue());
            case GET_F32_LE -> ((Slice) raw).getF32LE(((Number) args[0]).intValue());
            case GET_F32_BE -> ((Slice) raw).getF32BE(((Number) args[0]).intValue());
            case GET_F64_LE -> ((Slice) raw).getF64LE(((Number) args[0]).intValue());
            case GET_F64_BE -> ((Slice) raw).getF64BE(((Number) args[0]).intValue());
            case SET_I16_LE -> {
                ((Slice) raw)
                        .setI16LE(((Number) args[0]).intValue(), ((Number) args[1]).intValue());
                yield null;
            }
            case SET_I16_BE -> {
                ((Slice) raw)
                        .setI16BE(((Number) args[0]).intValue(), ((Number) args[1]).intValue());
                yield null;
            }
            case SET_I32_LE -> {
                ((Slice) raw)
                        .setI32LE(((Number) args[0]).intValue(), ((Number) args[1]).intValue());
                yield null;
            }
            case SET_I32_BE -> {
                ((Slice) raw)
                        .setI32BE(((Number) args[0]).intValue(), ((Number) args[1]).intValue());
                yield null;
            }
            case SET_I64_LE -> {
                ((Slice) raw)
                        .setI64LE(((Number) args[0]).intValue(), ((Number) args[1]).longValue());
                yield null;
            }
            case SET_I64_BE -> {
                ((Slice) raw)
                        .setI64BE(((Number) args[0]).intValue(), ((Number) args[1]).longValue());
                yield null;
            }
            case SET_F32_LE -> {
                ((Slice) raw)
                        .setF32LE(((Number) args[0]).intValue(), ((Number) args[1]).floatValue());
                yield null;
            }
            case SET_F32_BE -> {
                ((Slice) raw)
                        .setF32BE(((Number) args[0]).intValue(), ((Number) args[1]).floatValue());
                yield null;
            }
            case SET_F64_LE -> {
                ((Slice) raw)
                        .setF64LE(((Number) args[0]).intValue(), ((Number) args[1]).doubleValue());
                yield null;
            }
            case SET_F64_BE -> {
                ((Slice) raw)
                        .setF64BE(((Number) args[0]).intValue(), ((Number) args[1]).doubleValue());
                yield null;
            }
            case DOT -> {
                Slice other = (Slice) Values.unwrap(args[0]);
                if (target.elemKind() == PrimitiveKind.DOUBLE) {
                    yield Double.valueOf(((Slice) raw).dotDouble(other));
                }
                yield Float.valueOf(((Slice) raw).dotFloat(other));
            }
            case SCALE -> {
                if (target.elemKind() == PrimitiveKind.DOUBLE) {
                    ((Slice) raw).scaleDouble(((Number) args[0]).doubleValue());
                } else {
                    ((Slice) raw).scaleFloat(((Number) args[0]).floatValue());
                }
                yield null;
            }
            case AXPY -> {
                Slice x = (Slice) Values.unwrap(args[1]);
                if (target.elemKind() == PrimitiveKind.DOUBLE) {
                    ((Slice) raw).axpyDouble(((Number) args[0]).doubleValue(), x);
                } else {
                    ((Slice) raw).axpyFloat(((Number) args[0]).floatValue(), x);
                }
                yield null;
            }
            case COPY_FROM_ARRAY, DOT_RAW, SCALE_RAW, AXPY_RAW ->
                    throw new IllegalStateException("Compiled-only slice op in interpreter");
        };
    }

    static Object getSliceElem(Slice sl, int idx) {
        return Values.fromJava(sl.get(idx));
    }

    private static Object pickArg(
            Object[] args, String[] names, String name, int posIndex, Object fallback) {
        if (names != null) {
            for (int i = 0; i < names.length; i++) {
                if (name.equals(names[i])) {
                    return args[i];
                }
            }
        }
        if (posIndex < args.length && (names == null || names[posIndex] == null)) {
            return args[posIndex];
        }
        return fallback;
    }
}
