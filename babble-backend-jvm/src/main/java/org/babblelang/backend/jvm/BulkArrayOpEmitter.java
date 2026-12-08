package org.babblelang.backend.jvm;

import static org.babblelang.backend.jvm.JvmPrimitives.RUNTIME;
import static org.objectweb.asm.Opcodes.ACONST_NULL;
import static org.objectweb.asm.Opcodes.INVOKESTATIC;

import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.NominalRefTypes;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirExpr;
import org.objectweb.asm.MethodVisitor;

/**
 * Emits {@code -O2} bulk array ({@code FILL}, {@code COPY}) and little-endian {@code byte[]}
 * multi-byte ({@code GET_U16_LE}, {@code GET_I32_LE}, {@code GET_I64_LE}, {@code SET_I16_LE},
 * {@code SET_I32_LE}, {@code SET_I64_LE}) operations produced by {@code HirArrayIdiomPass} ({@code
 * BIP064-I4}).
 */
final class BulkArrayOpEmitter {
    private BulkArrayOpEmitter() {}

    static void emit(HirEmitter emitter, HirExpr.ArrayOp op, String castName, boolean valueNeeded) {
        MethodEmitContext c = emitter.ctx;
        MethodVisitor mv = c.mv;
        int ln = op.meta().line();
        PrimitiveKind elemKind = op.elemKind();
        switch (op.kind()) {
            case FILL -> {
                emitter.emitCheckedJavaReceiver(
                        op.receiver(), op.receiverText(), ln, false, castName, "notAScope", null);
                emitter.emitAs(op.args().get(0), PrimitiveKind.INT);
                emitter.emitAs(op.args().get(1), PrimitiveKind.INT);
                boolean fastPrim = elemKind == PrimitiveKind.BYTE || elemKind == PrimitiveKind.INT;
                if (fastPrim) {
                    emitter.emitAs(op.args().get(2), elemKind);
                } else {
                    emitter.emitBoxed(op.args().get(2));
                }
                c.line(ln);
                mv.visitMethodInsn(
                        INVOKESTATIC,
                        RUNTIME + "ArraySupport",
                        fastPrim ? "fill" : "fillAny",
                        fastPrim
                                ? "("
                                        + castName
                                        + "II"
                                        + NominalRefTypes.primitiveDesc(elemKind)
                                        + ")V"
                                : "(Ljava/lang/Object;IILjava/lang/Object;)V",
                        false);
                if (valueNeeded) {
                    mv.visitInsn(ACONST_NULL);
                }
                c.stackKind = PrimitiveKind.NONE;
            }
            case COPY -> {
                emitter.emitCheckedJavaReceiver(
                        op.receiver(), op.receiverText(), ln, false, castName, "notAScope", null);
                emitter.emitAs(op.args().get(0), PrimitiveKind.INT);
                emitter.emitCheckedJavaReceiver(
                        op.args().get(1), null, ln, false, castName, "notAScope", null);
                emitter.emitAs(op.args().get(2), PrimitiveKind.INT);
                emitter.emitAs(op.args().get(3), PrimitiveKind.INT);
                boolean fastPrim = elemKind == PrimitiveKind.BYTE || elemKind == PrimitiveKind.INT;
                c.line(ln);
                mv.visitMethodInsn(
                        INVOKESTATIC,
                        RUNTIME + "ArraySupport",
                        fastPrim ? "copyForward" : "copyForwardAny",
                        fastPrim
                                ? "(" + castName + "I" + castName + "II)V"
                                : "(Ljava/lang/Object;ILjava/lang/Object;II)V",
                        false);
                if (valueNeeded) {
                    mv.visitInsn(ACONST_NULL);
                }
                c.stackKind = PrimitiveKind.NONE;
            }
            case GET_U16_LE, GET_I32_LE, GET_I64_LE -> {
                emitter.emitCheckedJavaReceiver(
                        op.receiver(), op.receiverText(), ln, false, "[B", "notAScope", null);
                emitter.emitAs(op.args().get(0), PrimitiveKind.INT);
                c.line(ln);
                boolean is64 = op.kind() == LoweringTargets.ArrayOpKind.GET_I64_LE;
                String mName =
                        switch (op.kind()) {
                            case GET_U16_LE -> "getU16LE";
                            case GET_I32_LE -> "getI32LE";
                            default -> "getI64LE";
                        };
                mv.visitMethodInsn(
                        INVOKESTATIC,
                        RUNTIME + "ByteArrayLittleEndian",
                        mName,
                        is64 ? "([BI)J" : "([BI)I",
                        false);
                c.stackKind = is64 ? PrimitiveKind.LONG : PrimitiveKind.INT;
            }
            case SET_I16_LE, SET_I32_LE, SET_I64_LE -> {
                emitter.emitCheckedJavaReceiver(
                        op.receiver(), op.receiverText(), ln, false, "[B", "notAScope", null);
                emitter.emitAs(op.args().get(0), PrimitiveKind.INT);
                boolean is64 = op.kind() == LoweringTargets.ArrayOpKind.SET_I64_LE;
                emitter.emitAs(op.args().get(1), is64 ? PrimitiveKind.LONG : PrimitiveKind.INT);
                c.line(ln);
                String mName =
                        switch (op.kind()) {
                            case SET_I16_LE -> "setI16LE";
                            case SET_I32_LE -> "setI32LE";
                            default -> "setI64LE";
                        };
                mv.visitMethodInsn(
                        INVOKESTATIC,
                        RUNTIME + "ByteArrayLittleEndian",
                        mName,
                        is64 ? "([BIJ)V" : "([BII)V",
                        false);
                if (valueNeeded) {
                    mv.visitInsn(ACONST_NULL);
                }
                c.stackKind = PrimitiveKind.NONE;
            }
            default -> throw new IllegalStateException("Unexpected ArrayOpKind: " + op.kind());
        }
    }
}
