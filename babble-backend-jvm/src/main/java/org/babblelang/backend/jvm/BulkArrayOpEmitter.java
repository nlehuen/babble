package org.babblelang.backend.jvm;

import static java.lang.classfile.ClassFile.*;
import static org.babblelang.backend.jvm.JvmPrimitives.RUNTIME;

import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.NominalRefTypes;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirIntrinsic;

/**
 * Emits {@code -O2} bulk array ({@code FILL}, {@code COPY}) and little-endian {@code byte[]}
 * multi-byte ({@code GET_U16_LE}, {@code GET_I32_LE}, {@code GET_I64_LE}, {@code SET_I16_LE},
 * {@code SET_I32_LE}, {@code SET_I64_LE}) operations produced by {@code HirArrayIdiomPass} ({@code
 * BIP064-I4}).
 */
final class BulkArrayOpEmitter {
    private BulkArrayOpEmitter() {}

    static void emit(
            HirEmitter emitter,
            HirExpr.Intrinsic in,
            HirIntrinsic.ArrayOp op,
            String castName,
            boolean valueNeeded) {
        MethodEmitContext c = emitter.ctx;
        JvmCodeWriter mv = c.mv;
        int ln = in.meta().line();
        PrimitiveKind elemKind = op.elemKind();
        switch (op.kind()) {
            case FILL -> {
                emitter.emitCheckedJavaReceiver(
                        in.receiver(), op.receiverText(), ln, false, castName, "notAScope", null);
                emitter.emitAs(in.args().get(0), PrimitiveKind.INT);
                emitter.emitAs(in.args().get(1), PrimitiveKind.INT);
                boolean fastPrim = elemKind != PrimitiveKind.NONE && !elemKind.isHalfFloat();
                if (fastPrim) {
                    emitter.emitAs(in.args().get(2), elemKind);
                } else {
                    emitter.emitBoxed(in.args().get(2));
                }
                c.line(ln);
                mv.invokestatic(
                        RUNTIME + "ArraySupport",
                        fastPrim ? "fill" : "fillAny",
                        fastPrim
                                ? "("
                                        + castName
                                        + "II"
                                        + NominalRefTypes.primitiveDesc(elemKind)
                                        + ")V"
                                : "(Ljava/lang/Object;IILjava/lang/Object;)V");
                if (valueNeeded) {
                    mv.aconst_null();
                }
                c.stackKind = PrimitiveKind.NONE;
            }
            case COPY -> {
                emitter.emitCheckedJavaReceiver(
                        in.receiver(), op.receiverText(), ln, false, castName, "notAScope", null);
                emitter.emitAs(in.args().get(0), PrimitiveKind.INT);
                emitter.emitCheckedJavaReceiver(
                        in.args().get(1), null, ln, false, castName, "notAScope", null);
                emitter.emitAs(in.args().get(2), PrimitiveKind.INT);
                emitter.emitAs(in.args().get(3), PrimitiveKind.INT);
                boolean fastPrim = elemKind != PrimitiveKind.NONE && !elemKind.isHalfFloat();
                c.line(ln);
                mv.invokestatic(
                        RUNTIME + "ArraySupport",
                        fastPrim ? "copyForward" : "copyForwardAny",
                        fastPrim
                                ? "(" + castName + "I" + castName + "II)V"
                                : "(Ljava/lang/Object;ILjava/lang/Object;II)V");
                if (valueNeeded) {
                    mv.aconst_null();
                }
                c.stackKind = PrimitiveKind.NONE;
            }
            case FILL_ALL -> {
                emitter.emitCheckedJavaReceiver(
                        in.receiver(), op.receiverText(), ln, false, castName, "notAScope", null);
                boolean fastPrim = elemKind != PrimitiveKind.NONE && !elemKind.isHalfFloat();
                if (fastPrim) {
                    emitter.emitAs(in.args().get(0), elemKind);
                    c.line(ln);
                    mv.invokestatic(
                            "java/util/Arrays",
                            "fill",
                            "(" + castName + NominalRefTypes.primitiveDesc(elemKind) + ")V");
                } else {
                    mv.dup();
                    mv.arraylength();
                    mv.iconst_0();
                    mv.swap();
                    emitter.emitBoxed(in.args().get(0));
                    c.line(ln);
                    mv.invokestatic(
                            RUNTIME + "ArraySupport",
                            "fillRangeAny",
                            "(Ljava/lang/Object;IILjava/lang/Object;)V");
                }
                if (valueNeeded) {
                    mv.aconst_null();
                }
                c.stackKind = PrimitiveKind.NONE;
            }
            case FILL_RANGE -> {
                emitter.emitCheckedJavaReceiver(
                        in.receiver(), op.receiverText(), ln, false, castName, "notAScope", null);
                emitter.emitAs(in.args().get(0), PrimitiveKind.INT);
                emitter.emitAs(in.args().get(1), PrimitiveKind.INT);
                boolean fastPrim = elemKind != PrimitiveKind.NONE && !elemKind.isHalfFloat();
                if (fastPrim) {
                    emitter.emitAs(in.args().get(2), elemKind);
                } else {
                    emitter.emitBoxed(in.args().get(2));
                }
                c.line(ln);
                mv.invokestatic(
                        RUNTIME + "ArraySupport",
                        fastPrim ? "fillRange" : "fillRangeAny",
                        fastPrim
                                ? "("
                                        + castName
                                        + "II"
                                        + NominalRefTypes.primitiveDesc(elemKind)
                                        + ")V"
                                : "(Ljava/lang/Object;IILjava/lang/Object;)V");
                if (valueNeeded) {
                    mv.aconst_null();
                }
                c.stackKind = PrimitiveKind.NONE;
            }
            case COPY_OF, COPY_OF_STRICT -> {
                emitter.emitCheckedJavaReceiver(
                        in.receiver(), op.receiverText(), ln, false, castName, "notAScope", null);
                emitter.emitAs(in.args().get(0), PrimitiveKind.INT);
                boolean strict = op.kind() == LoweringTargets.ArrayOpKind.COPY_OF_STRICT;
                boolean fastPrim =
                        !strict && elemKind != PrimitiveKind.NONE && !elemKind.isHalfFloat();
                c.line(ln);
                if (fastPrim) {
                    mv.invokestatic(
                            RUNTIME + "ArraySupport", "copyOf", "(" + castName + "I)" + castName);
                } else {
                    mv.iconst_0();
                    if (!strict) {
                        mv.pop();
                        mv.iconst_1();
                    }
                    mv.invokestatic(
                            RUNTIME + "ArraySupport",
                            "copyOfAny",
                            "(Ljava/lang/Object;IZ)Ljava/lang/Object;");
                }
                c.stackKind = PrimitiveKind.NONE;
            }
            case COPY_TO -> {
                // args = [dst, dstOff, srcOff, len]; ArraySupport.copyTo(src, srcOff, dst, dstOff,
                // len)
                int srcLocal = c.newLocal();
                int dstLocal = c.newLocal();
                int dstOffLocal = c.newLocal();
                int srcOffLocal = c.newLocal();
                int lenLocal = c.newLocal();
                emitter.emitCheckedJavaReceiver(
                        in.receiver(), op.receiverText(), ln, false, castName, "notAScope", null);
                mv.astore(srcLocal);
                emitter.emitCheckedJavaReceiver(
                        in.args().get(0), null, ln, false, castName, "notAScope", null);
                mv.astore(dstLocal);
                emitter.emitAs(in.args().get(1), PrimitiveKind.INT);
                mv.istore(dstOffLocal);
                emitter.emitAs(in.args().get(2), PrimitiveKind.INT);
                mv.istore(srcOffLocal);
                emitter.emitAs(in.args().get(3), PrimitiveKind.INT);
                mv.istore(lenLocal);
                mv.aload(srcLocal);
                mv.iload(srcOffLocal);
                mv.aload(dstLocal);
                mv.iload(dstOffLocal);
                mv.iload(lenLocal);
                boolean fastPrim = elemKind != PrimitiveKind.NONE && !elemKind.isHalfFloat();
                c.line(ln);
                mv.invokestatic(
                        RUNTIME + "ArraySupport",
                        fastPrim ? "copyTo" : "copyToAny",
                        fastPrim
                                ? "(" + castName + "I" + castName + "II)V"
                                : "(Ljava/lang/Object;ILjava/lang/Object;II)V");
                if (valueNeeded) {
                    mv.aconst_null();
                }
                c.stackKind = PrimitiveKind.NONE;
            }
            case GET_U8,
                    GET_I16_LE,
                    GET_I16_BE,
                    GET_U16_LE,
                    GET_U16_BE,
                    GET_I32_LE,
                    GET_I32_BE,
                    GET_I64_LE,
                    GET_I64_BE,
                    GET_F32_LE,
                    GET_F32_BE,
                    GET_F64_LE,
                    GET_F64_BE -> {
                emitter.emitCheckedJavaReceiver(
                        in.receiver(), op.receiverText(), ln, false, "[B", "notAScope", null);
                emitter.emitAs(in.args().get(0), PrimitiveKind.INT);
                c.line(ln);
                String mName =
                        switch (op.kind()) {
                            case GET_U8 -> "getU8";
                            case GET_I16_LE -> "getI16LE";
                            case GET_I16_BE -> "getI16BE";
                            case GET_U16_LE -> "getU16LE";
                            case GET_U16_BE -> "getU16BE";
                            case GET_I32_LE -> "getI32LE";
                            case GET_I32_BE -> "getI32BE";
                            case GET_I64_LE -> "getI64LE";
                            case GET_I64_BE -> "getI64BE";
                            case GET_F32_LE -> "getF32LE";
                            case GET_F32_BE -> "getF32BE";
                            case GET_F64_LE -> "getF64LE";
                            default -> "getF64BE";
                        };
                PrimitiveKind retKind =
                        switch (op.kind()) {
                            case GET_I64_LE, GET_I64_BE -> PrimitiveKind.LONG;
                            case GET_F32_LE, GET_F32_BE -> PrimitiveKind.FLOAT;
                            case GET_F64_LE, GET_F64_BE -> PrimitiveKind.DOUBLE;
                            default -> PrimitiveKind.INT;
                        };
                mv.invokestatic(
                        RUNTIME + "ByteArrayLittleEndian",
                        mName,
                        "([BI)" + NominalRefTypes.primitiveDesc(retKind));
                c.stackKind = retKind;
            }
            case SET_I16_LE,
                    SET_I16_BE,
                    SET_I32_LE,
                    SET_I32_BE,
                    SET_I64_LE,
                    SET_I64_BE,
                    SET_F32_LE,
                    SET_F32_BE,
                    SET_F64_LE,
                    SET_F64_BE -> {
                emitter.emitCheckedJavaReceiver(
                        in.receiver(), op.receiverText(), ln, false, "[B", "notAScope", null);
                emitter.emitAs(in.args().get(0), PrimitiveKind.INT);
                PrimitiveKind valKind =
                        switch (op.kind()) {
                            case SET_I64_LE, SET_I64_BE -> PrimitiveKind.LONG;
                            case SET_F32_LE, SET_F32_BE -> PrimitiveKind.FLOAT;
                            case SET_F64_LE, SET_F64_BE -> PrimitiveKind.DOUBLE;
                            default -> PrimitiveKind.INT;
                        };
                emitter.emitAs(in.args().get(1), valKind);
                c.line(ln);
                String mName =
                        switch (op.kind()) {
                            case SET_I16_LE -> "setI16LE";
                            case SET_I16_BE -> "setI16BE";
                            case SET_I32_LE -> "setI32LE";
                            case SET_I32_BE -> "setI32BE";
                            case SET_I64_LE -> "setI64LE";
                            case SET_I64_BE -> "setI64BE";
                            case SET_F32_LE -> "setF32LE";
                            case SET_F32_BE -> "setF32BE";
                            case SET_F64_LE -> "setF64LE";
                            default -> "setF64BE";
                        };
                mv.invokestatic(
                        RUNTIME + "ByteArrayLittleEndian",
                        mName,
                        "([BI" + NominalRefTypes.primitiveDesc(valKind) + ")V");
                if (valueNeeded) {
                    mv.aconst_null();
                }
                c.stackKind = PrimitiveKind.NONE;
            }
            default -> throw new IllegalStateException("Unexpected ArrayOpKind: " + op.kind());
        }
    }
}
