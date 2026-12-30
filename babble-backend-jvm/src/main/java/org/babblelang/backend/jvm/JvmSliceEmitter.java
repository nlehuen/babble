package org.babblelang.backend.jvm;

import static org.babblelang.backend.jvm.JvmPrimitives.RUNTIME;
import static org.babblelang.backend.jvm.JvmPrimitives.VALUES;
import static org.babblelang.backend.jvm.JvmPrimitives.boxOn;
import static org.babblelang.backend.jvm.JvmPrimitives.classDesc;
import static org.babblelang.backend.jvm.JvmPrimitives.unboxOn;

import org.babblelang.analysis.model.NominalRefTypes;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirIntrinsic;

/** JVM bytecode emitter for {@link HirIntrinsic.SliceOp} ({@code BIP078-D2}, {@code BIP078-D5}). */
final class JvmSliceEmitter {
    private static final String SLICE = RUNTIME + "Slice";
    private static final String SLICE_DESC = "L" + SLICE + ";";

    private JvmSliceEmitter() {}

    static void emit(
            HirEmitter emitter,
            HirExpr.Intrinsic in,
            HirIntrinsic.SliceOp op,
            boolean valueNeeded) {
        MethodEmitContext c = emitter.ctx;
        JvmCodeWriter mv = c.mv;
        int ln = in.meta().line();
        PrimitiveKind ek = op.elemKind();
        switch (op.kind()) {
            case OF_ARRAY -> {
                emitter.emitBoxed(in.receiver());
                c.line(ln);
                mv.invokestatic(SLICE, "ofArray", "(Ljava/lang/Object;)" + SLICE_DESC);
                c.stackKind = PrimitiveKind.NONE;
            }
            case OF_RANGE -> {
                emitter.emitBoxed(in.receiver());
                emitter.emitAs(in.args().get(0), PrimitiveKind.INT);
                emitter.emitAs(in.args().get(1), PrimitiveKind.INT);
                c.line(ln);
                mv.invokestatic(SLICE, "ofRange", "(Ljava/lang/Object;II)" + SLICE_DESC);
                c.stackKind = PrimitiveKind.NONE;
            }
            case OF_LEN -> {
                emitter.emitBoxed(in.receiver());
                emitter.emitAs(in.args().get(0), PrimitiveKind.INT);
                emitter.emitAs(in.args().get(1), PrimitiveKind.INT);
                c.line(ln);
                mv.invokestatic(SLICE, "ofLen", "(Ljava/lang/Object;II)" + SLICE_DESC);
                c.stackKind = PrimitiveKind.NONE;
            }
            case SPLIT_ARRAY_AT -> {
                emitter.emitBoxed(in.receiver());
                emitter.emitAs(in.args().get(0), PrimitiveKind.INT);
                c.line(ln);
                mv.invokestatic(
                        SLICE, "splitArrayAt", "(Ljava/lang/Object;I)L" + RUNTIME + "Tuple;");
                c.stackKind = PrimitiveKind.NONE;
            }
            case CHUNKS_ARRAY -> {
                emitter.emitBoxed(in.receiver());
                emitter.emitAs(in.args().get(0), PrimitiveKind.INT);
                c.line(ln);
                mv.invokestatic(SLICE, "chunksOfArray", "(Ljava/lang/Object;I)Ljava/util/List;");
                c.stackKind = PrimitiveKind.NONE;
            }
            case SUB_RANGE -> {
                emitSliceReceiver(emitter, in.receiver(), ln);
                emitter.emitAs(in.args().get(0), PrimitiveKind.INT);
                emitter.emitAs(in.args().get(1), PrimitiveKind.INT);
                c.line(ln);
                mv.invokevirtual(SLICE, "subRange", "(II)" + SLICE_DESC);
                c.stackKind = PrimitiveKind.NONE;
            }
            case SUB_LEN -> {
                emitSliceReceiver(emitter, in.receiver(), ln);
                emitter.emitAs(in.args().get(0), PrimitiveKind.INT);
                emitter.emitAs(in.args().get(1), PrimitiveKind.INT);
                c.line(ln);
                mv.invokevirtual(SLICE, "subLen", "(II)" + SLICE_DESC);
                c.stackKind = PrimitiveKind.NONE;
            }
            case SPLIT_SLICE_AT -> {
                emitSliceReceiver(emitter, in.receiver(), ln);
                emitter.emitAs(in.args().get(0), PrimitiveKind.INT);
                c.line(ln);
                mv.invokevirtual(SLICE, "splitAt", "(I)L" + RUNTIME + "Tuple;");
                c.stackKind = PrimitiveKind.NONE;
            }
            case CHUNKS_SLICE -> {
                emitSliceReceiver(emitter, in.receiver(), ln);
                emitter.emitAs(in.args().get(0), PrimitiveKind.INT);
                c.line(ln);
                mv.invokevirtual(SLICE, "chunks", "(I)Ljava/util/List;");
                c.stackKind = PrimitiveKind.NONE;
            }
            case SIZE -> {
                emitSliceReceiver(emitter, in.receiver(), ln);
                c.line(ln);
                mv.getfield(SLICE, "length", "I");
                c.stackKind = PrimitiveKind.INT;
            }
            case GET -> {
                emitSliceReceiver(emitter, in.receiver(), ln);
                emitter.emitAs(in.args().get(0), PrimitiveKind.INT);
                String suffix = op.inBounds() ? "Unchecked" : "";
                c.line(ln);
                if (ek.isHalfFloat()) {
                    mv.invokevirtual(SLICE, "getObject" + suffix, "(I)Ljava/lang/Object;");
                    unboxOn(mv, ek);
                    c.stackKind = ek;
                } else if (ek.isPrimitive()) {
                    mv.invokevirtual(
                            SLICE,
                            getPrimMethod(ek) + suffix,
                            "(I)" + NominalRefTypes.primitiveDesc(ek));
                    c.stackKind = ek;
                } else {
                    mv.invokevirtual(SLICE, "get" + suffix, "(I)Ljava/lang/Object;");
                    c.stackKind = PrimitiveKind.NONE;
                }
            }
            case SET -> {
                emitSliceReceiver(emitter, in.receiver(), ln);
                emitter.emitAs(in.args().get(0), PrimitiveKind.INT);
                String suffix = op.inBounds() ? "Unchecked" : "";
                if (ek.isHalfFloat()) {
                    emitter.emitAs(in.args().get(1), ek);
                    boxOn(mv, ek);
                    c.line(ln);
                    mv.invokevirtual(SLICE, "setObject" + suffix, "(ILjava/lang/Object;)V");
                } else if (ek.isPrimitive()) {
                    emitter.emitAs(in.args().get(1), ek);
                    c.line(ln);
                    mv.invokevirtual(
                            SLICE,
                            setPrimMethod(ek) + suffix,
                            "(I" + NominalRefTypes.primitiveDesc(ek) + ")V");
                } else {
                    emitter.emitBoxed(in.args().get(1));
                    if (op.componentClass() != null && op.componentClass().isInterface()) {
                        mv.ldc(classDesc(op.componentClass()));
                        mv.invokestatic(
                                RUNTIME + "Faces",
                                "toJava",
                                "(Ljava/lang/Object;Ljava/lang/Class;)Ljava/lang/Object;");
                    } else {
                        mv.invokestatic(VALUES, "unwrap", "(Ljava/lang/Object;)Ljava/lang/Object;");
                    }
                    c.line(ln);
                    mv.invokevirtual(SLICE, "setObject" + suffix, "(ILjava/lang/Object;)V");
                }
                if (valueNeeded) {
                    mv.aconst_null();
                }
                c.stackKind = PrimitiveKind.NONE;
            }
            case FILL_ALL -> {
                emitSliceReceiver(emitter, in.receiver(), ln);
                boolean fastPrim = ek.isPrimitive() && !ek.isHalfFloat();
                if (fastPrim) {
                    emitter.emitAs(in.args().get(0), ek);
                    c.line(ln);
                    mv.invokevirtual(
                            SLICE,
                            fillPrimMethod(ek),
                            "(" + NominalRefTypes.primitiveDesc(ek) + ")V");
                } else {
                    emitter.emitBoxed(in.args().get(0));
                    c.line(ln);
                    mv.invokevirtual(SLICE, "fill", "(Ljava/lang/Object;)V");
                }
                if (valueNeeded) {
                    mv.aconst_null();
                }
                c.stackKind = PrimitiveKind.NONE;
            }
            case FILL_RANGE -> {
                emitSliceReceiver(emitter, in.receiver(), ln);
                emitter.emitAs(in.args().get(0), PrimitiveKind.INT);
                emitter.emitAs(in.args().get(1), PrimitiveKind.INT);
                emitter.emitBoxed(in.args().get(2));
                c.line(ln);
                mv.invokevirtual(SLICE, "fillRange", "(IILjava/lang/Object;)V");
                if (valueNeeded) {
                    mv.aconst_null();
                }
                c.stackKind = PrimitiveKind.NONE;
            }
            case COPY_TO -> {
                emitSliceReceiver(emitter, in.receiver(), ln);
                emitter.emitBoxed(in.args().get(0));
                emitter.emitAs(in.args().get(1), PrimitiveKind.INT);
                emitter.emitAs(in.args().get(2), PrimitiveKind.INT);
                emitter.emitAs(in.args().get(3), PrimitiveKind.INT);
                c.line(ln);
                mv.invokevirtual(SLICE, "copyTo", "(Ljava/lang/Object;III)V");
                if (valueNeeded) {
                    mv.aconst_null();
                }
                c.stackKind = PrimitiveKind.NONE;
            }
            case COPY_FROM_ARRAY -> {
                // HIR args: [dst, dstOff, srcOff, len]; ArraySupport.copyToAny(src, srcOff, dst,
                // dstOff, len)
                int srcLocal = c.newLocal();
                int dstLocal = c.newLocal();
                int dstOffLocal = c.newLocal(PrimitiveKind.INT);
                int srcOffLocal = c.newLocal(PrimitiveKind.INT);
                int lenLocal = c.newLocal(PrimitiveKind.INT);
                emitter.emitBoxed(in.receiver());
                mv.astore(srcLocal);
                emitter.emitBoxed(in.args().get(0));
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
                c.line(ln);
                mv.invokestatic(
                        RUNTIME + "ArraySupport",
                        "copyToAny",
                        "(Ljava/lang/Object;ILjava/lang/Object;II)V");
                if (valueNeeded) {
                    mv.aconst_null();
                }
                c.stackKind = PrimitiveKind.NONE;
            }
            case TO_ARRAY -> {
                emitSliceReceiver(emitter, in.receiver(), ln);
                c.line(ln);
                mv.invokevirtual(SLICE, "toArray", "()Ljava/lang/Object;");
                c.stackKind = PrimitiveKind.NONE;
            }
            case EQUALS -> {
                emitSliceReceiver(emitter, in.receiver(), ln);
                emitter.emitBoxed(in.args().get(0));
                c.line(ln);
                mv.invokevirtual(SLICE, "equals", "(Ljava/lang/Object;)Z");
                c.stackKind = PrimitiveKind.BOOL;
            }
            case MISMATCH -> {
                emitSliceReceiver(emitter, in.receiver(), ln);
                emitSliceReceiver(emitter, in.args().get(0), ln);
                c.line(ln);
                mv.invokevirtual(SLICE, "mismatch", "(L" + SLICE + ";)I");
                c.stackKind = PrimitiveKind.INT;
            }
            case HASH_CODE -> {
                emitSliceReceiver(emitter, in.receiver(), ln);
                c.line(ln);
                mv.invokevirtual(SLICE, "hashCode", "()I");
                c.stackKind = PrimitiveKind.INT;
            }
            case TO_STRING -> {
                emitSliceReceiver(emitter, in.receiver(), ln);
                c.line(ln);
                mv.invokevirtual(SLICE, "toString", "()Ljava/lang/String;");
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
                emitSliceReceiver(emitter, in.receiver(), ln);
                emitter.emitAs(in.args().get(0), PrimitiveKind.INT);
                PrimitiveKind retKind = byteReadKind(op.kind());
                c.line(ln);
                mv.invokevirtual(
                        SLICE,
                        byteMethodName(op.kind()) + (op.inBounds() ? "Unchecked" : ""),
                        "(I)" + NominalRefTypes.primitiveDesc(retKind));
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
                emitSliceReceiver(emitter, in.receiver(), ln);
                emitter.emitAs(in.args().get(0), PrimitiveKind.INT);
                PrimitiveKind valKind = byteWriteKind(op.kind());
                emitter.emitAs(in.args().get(1), valKind);
                c.line(ln);
                mv.invokevirtual(
                        SLICE,
                        byteMethodName(op.kind()) + (op.inBounds() ? "Unchecked" : ""),
                        "(I" + NominalRefTypes.primitiveDesc(valKind) + ")V");
                if (valueNeeded) {
                    mv.aconst_null();
                }
                c.stackKind = PrimitiveKind.NONE;
            }
            case DOT -> {
                emitSliceReceiver(emitter, in.receiver(), ln);
                emitSliceReceiver(emitter, in.args().get(0), ln);
                c.line(ln);
                boolean dbl = ek == PrimitiveKind.DOUBLE;
                mv.invokevirtual(
                        SLICE,
                        dbl ? "dotDouble" : "dotFloat",
                        "(" + SLICE_DESC + ")" + (dbl ? "D" : "F"));
                c.stackKind = dbl ? PrimitiveKind.DOUBLE : PrimitiveKind.FLOAT;
            }
            case SCALE -> {
                emitSliceReceiver(emitter, in.receiver(), ln);
                boolean dbl = ek == PrimitiveKind.DOUBLE;
                emitter.emitAs(in.args().get(0), dbl ? PrimitiveKind.DOUBLE : PrimitiveKind.FLOAT);
                c.line(ln);
                mv.invokevirtual(SLICE, dbl ? "scaleDouble" : "scaleFloat", dbl ? "(D)V" : "(F)V");
                if (valueNeeded) {
                    mv.aconst_null();
                }
                c.stackKind = PrimitiveKind.NONE;
            }
            case AXPY -> {
                emitSliceReceiver(emitter, in.receiver(), ln);
                boolean dbl = ek == PrimitiveKind.DOUBLE;
                emitter.emitAs(in.args().get(0), dbl ? PrimitiveKind.DOUBLE : PrimitiveKind.FLOAT);
                emitSliceReceiver(emitter, in.args().get(1), ln);
                c.line(ln);
                mv.invokevirtual(
                        SLICE,
                        dbl ? "axpyDouble" : "axpyFloat",
                        "(" + (dbl ? "D" : "F") + SLICE_DESC + ")V");
                if (valueNeeded) {
                    mv.aconst_null();
                }
                c.stackKind = PrimitiveKind.NONE;
            }
            case DOT_RAW -> {
                boolean dbl = ek == PrimitiveKind.DOUBLE;
                String arrDesc = dbl ? "[D" : "[F";
                emitter.emitCheckedJavaReceiver(
                        in.receiver(), op.receiverText(), ln, false, arrDesc, "notAScope", null);
                emitter.emitAs(in.args().get(0), PrimitiveKind.INT);
                emitter.emitAs(in.args().get(1), PrimitiveKind.INT);
                emitter.emitCheckedJavaReceiver(
                        in.args().get(2), null, ln, false, arrDesc, "notAScope", null);
                emitter.emitAs(in.args().get(3), PrimitiveKind.INT);
                emitter.emitAs(in.args().get(4), PrimitiveKind.INT);
                c.line(ln);
                mv.invokestatic(
                        SLICE,
                        dbl ? "dotDoubleChecked" : "dotFloatChecked",
                        "(" + arrDesc + "II" + arrDesc + "II)" + (dbl ? "D" : "F"));
                c.stackKind = dbl ? PrimitiveKind.DOUBLE : PrimitiveKind.FLOAT;
            }
            case SCALE_RAW -> {
                boolean dbl = ek == PrimitiveKind.DOUBLE;
                String arrDesc = dbl ? "[D" : "[F";
                emitter.emitCheckedJavaReceiver(
                        in.receiver(), op.receiverText(), ln, false, arrDesc, "notAScope", null);
                emitter.emitAs(in.args().get(0), PrimitiveKind.INT);
                emitter.emitAs(in.args().get(1), PrimitiveKind.INT);
                emitter.emitAs(in.args().get(2), dbl ? PrimitiveKind.DOUBLE : PrimitiveKind.FLOAT);
                c.line(ln);
                mv.invokestatic(
                        SLICE,
                        dbl ? "scaleDouble" : "scaleFloat",
                        "(" + arrDesc + "II" + (dbl ? "D" : "F") + ")V");
                if (valueNeeded) {
                    mv.aconst_null();
                }
                c.stackKind = PrimitiveKind.NONE;
            }
            case AXPY_RAW -> {
                boolean dbl = ek == PrimitiveKind.DOUBLE;
                String arrDesc = dbl ? "[D" : "[F";
                emitter.emitCheckedJavaReceiver(
                        in.receiver(), op.receiverText(), ln, false, arrDesc, "notAScope", null);
                emitter.emitAs(in.args().get(0), PrimitiveKind.INT);
                emitter.emitAs(in.args().get(1), PrimitiveKind.INT);
                emitter.emitAs(in.args().get(2), dbl ? PrimitiveKind.DOUBLE : PrimitiveKind.FLOAT);
                emitter.emitCheckedJavaReceiver(
                        in.args().get(3), null, ln, false, arrDesc, "notAScope", null);
                emitter.emitAs(in.args().get(4), PrimitiveKind.INT);
                emitter.emitAs(in.args().get(5), PrimitiveKind.INT);
                c.line(ln);
                mv.invokestatic(
                        SLICE,
                        dbl ? "axpyDoubleChecked" : "axpyFloatChecked",
                        "(" + arrDesc + "II" + (dbl ? "D" : "F") + arrDesc + "II)V");
                if (valueNeeded) {
                    mv.aconst_null();
                }
                c.stackKind = PrimitiveKind.NONE;
            }
        }
        if (valueNeeded) {
            emitter.calls.finishCallCheck(in.meta());
        }
    }

    private static void emitSliceReceiver(HirEmitter emitter, HirExpr expr, int line) {
        emitter.emitBoxed(expr);
        emitter.ctx.line(line);
        emitter.ctx.mv.checkcast(SLICE);
    }

    private static String getPrimMethod(PrimitiveKind k) {
        return switch (k) {
            case FLOAT -> "getFloat";
            case DOUBLE -> "getDouble";
            case INT -> "getInt";
            case LONG -> "getLong";
            case BYTE -> "getByte";
            case SHORT -> "getShort";
            case CHAR -> "getChar";
            case BOOL -> "getBool";
            default -> "getObject";
        };
    }

    private static String setPrimMethod(PrimitiveKind k) {
        return switch (k) {
            case FLOAT -> "setFloat";
            case DOUBLE -> "setDouble";
            case INT -> "setInt";
            case LONG -> "setLong";
            case BYTE -> "setByte";
            case SHORT -> "setShort";
            case CHAR -> "setChar";
            case BOOL -> "setBool";
            default -> "setObject";
        };
    }

    private static String fillPrimMethod(PrimitiveKind k) {
        return switch (k) {
            case FLOAT -> "fillFloat";
            case DOUBLE -> "fillDouble";
            case INT -> "fillInt";
            case LONG -> "fillLong";
            case BYTE -> "fillByte";
            case SHORT -> "fillShort";
            case CHAR -> "fillChar";
            case BOOL -> "fillBool";
            default -> "fill";
        };
    }

    private static PrimitiveKind byteReadKind(
            org.babblelang.analysis.model.LoweringTargets.SliceOpKind k) {
        return switch (k) {
            case GET_I64_LE, GET_I64_BE -> PrimitiveKind.LONG;
            case GET_F32_LE, GET_F32_BE -> PrimitiveKind.FLOAT;
            case GET_F64_LE, GET_F64_BE -> PrimitiveKind.DOUBLE;
            default -> PrimitiveKind.INT;
        };
    }

    private static PrimitiveKind byteWriteKind(
            org.babblelang.analysis.model.LoweringTargets.SliceOpKind k) {
        return switch (k) {
            case SET_I64_LE, SET_I64_BE -> PrimitiveKind.LONG;
            case SET_F32_LE, SET_F32_BE -> PrimitiveKind.FLOAT;
            case SET_F64_LE, SET_F64_BE -> PrimitiveKind.DOUBLE;
            default -> PrimitiveKind.INT;
        };
    }

    private static String byteMethodName(
            org.babblelang.analysis.model.LoweringTargets.SliceOpKind k) {
        return switch (k) {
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
            case GET_F64_BE -> "getF64BE";
            case SET_I16_LE -> "setI16LE";
            case SET_I16_BE -> "setI16BE";
            case SET_I32_LE -> "setI32LE";
            case SET_I32_BE -> "setI32BE";
            case SET_I64_LE -> "setI64LE";
            case SET_I64_BE -> "setI64BE";
            case SET_F32_LE -> "setF32LE";
            case SET_F32_BE -> "setF32BE";
            case SET_F64_LE -> "setF64LE";
            case SET_F64_BE -> "setF64BE";
            default -> throw new IllegalStateException("Unexpected byte slice op: " + k);
        };
    }
}
