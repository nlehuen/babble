package org.babblelang.backend.jvm;

import static org.babblelang.backend.jvm.JvmPrimitives.*;

import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.util.List;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.NominalRefTypes;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.SeqCallPlan;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.types.TensorTypeAlgebra;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.runtime.jvm.Slice;

/**
 * JVM bytecode emitter for {@link HirIntrinsic.NdSeqOp} ({@code BIP108}): N-D {@code array}
 * factories, strided {@code slice} views, fast 2-D primitive element loads/stores, 2-D BLAS
 * kernels, {@code withDims}, and zero-copy {@code array}/{@code slice -> tensor} coercions.
 */
final class JvmNdSeqEmitter {
    private static final String ND_ARRAY = RUNTIME + "NdArray";
    private static final String ND_ARRAY_DESC = "L" + ND_ARRAY + ";";
    private static final String ND_SLICE = RUNTIME + "NdSlice";
    private static final String ND_SLICE_DESC = "L" + ND_SLICE + ";";
    private static final String ND_RUNTIME = RUNTIME + "NdSeqRuntime";
    private static final String SLICE = RUNTIME + "Slice";
    private static final String SLICE_DESC = "L" + SLICE + ";";
    private static final String SLICE_BLAS = RUNTIME + "SliceBlas";
    private static final String TENSOR_BRIDGE = "org/babblelang/runtime/tensor/TensorRuntimeBridge";
    private static final String TENSOR_DESC = "Lorg/babblelang/runtime/tensor/Tensor;";
    private static final String TUPLE_DESC = "L" + RUNTIME + "Tuple;";
    private static final String FACTORY_PREFIX_DESC =
            "Ljava/lang/Class;BLjava/lang/String;Ljava/lang/String;Ljava/util/Set;I";

    private JvmNdSeqEmitter() {}

    static void emit(
            HirEmitter emitter,
            HirExpr.Intrinsic in,
            HirIntrinsic.NdSeqOp op,
            boolean valueNeeded) {
        MethodEmitContext mc = emitter.ctx;
        JvmCodeWriter mv = mc.mv;
        SeqCallPlan plan = op.plan();
        HirExpr recv = in.receiver();
        List<HirExpr> dims = op.dims(in.args());
        List<HirExpr> args = op.callArgs(in.args());
        PrimitiveKind ek = op.elemKind();
        PrimitiveKind outKind = in.meta().kind();
        int ln = in.meta().line();
        mc.line(ln);

        switch (plan.kind()) {
            case FACTORY_DIMS -> {
                pushFactoryMeta(emitter, mv, ek, op.creationTarget());
                emitIntArray(emitter, args);
                mv.iconst_0();
                mv.aconst_null();
                mv.invokestatic(
                        ND_RUNTIME,
                        "allocStaticOrInit",
                        "(" + FACTORY_PREFIX_DESC + "[IZLjava/lang/Object;)Ljava/lang/Object;");
                checkcastArrayShape(emitter, mv, plan.targetShape(), ek, op.creationTarget());
                mc.stackKind = PrimitiveKind.NONE;
            }
            case FACTORY_DIMS_INIT -> {
                pushFactoryMeta(emitter, mv, ek, op.creationTarget());
                emitIntArray(emitter, args.subList(0, args.size() - 1));
                mv.iconst_1();
                emitter.emitBoxed(args.get(args.size() - 1));
                mv.invokestatic(
                        ND_RUNTIME,
                        "allocStaticOrInit",
                        "(" + FACTORY_PREFIX_DESC + "[IZLjava/lang/Object;)Ljava/lang/Object;");
                checkcastArrayShape(emitter, mv, plan.targetShape(), ek, op.creationTarget());
                mc.stackKind = PrimitiveKind.NONE;
            }
            case FACTORY_STATIC_SHAPE -> {
                pushFactoryMeta(emitter, mv, ek, op.creationTarget());
                emitIntArray(emitter, dims);
                if (args.size() == 1) {
                    mv.iconst_1();
                    emitter.emitBoxed(args.get(0));
                } else {
                    mv.iconst_0();
                    mv.aconst_null();
                }
                mv.invokestatic(
                        ND_RUNTIME,
                        "allocStaticOrInit",
                        "(" + FACTORY_PREFIX_DESC + "[IZLjava/lang/Object;)Ljava/lang/Object;");
                checkcastArrayShape(emitter, mv, plan.targetShape(), ek, op.creationTarget());
                mc.stackKind = PrimitiveKind.NONE;
            }
            case FACTORY_INIT_FN -> {
                pushFactoryMeta(emitter, mv, ek, op.creationTarget());
                if (args.size() == 1) {
                    emitIntArray(emitter, dims);
                } else {
                    emitIntArray(emitter, args.subList(0, args.size() - 1));
                }
                emitter.emitBoxed(args.get(args.size() - 1));
                mv.invokestatic(
                        ND_RUNTIME,
                        "allocInitFn",
                        "(" + FACTORY_PREFIX_DESC + "[ILjava/lang/Object;)Ljava/lang/Object;");
                checkcastArrayShape(emitter, mv, plan.targetShape(), ek, op.creationTarget());
                mc.stackKind = PrimitiveKind.NONE;
            }
            case FACTORY_SHAPED_OF -> {
                pushFactoryMeta(emitter, mv, ek, op.creationTarget());
                emitIntArray(emitter, dims);
                emitObjectArray(emitter, args);
                mv.invokestatic(
                        ND_RUNTIME,
                        "allocShapedOf",
                        "(" + FACTORY_PREFIX_DESC + "[I[Ljava/lang/Object;)Ljava/lang/Object;");
                checkcastArrayShape(emitter, mv, plan.targetShape(), ek, op.creationTarget());
                mc.stackKind = PrimitiveKind.NONE;
            }
            case FACTORY_ROWS -> {
                pushFactoryMeta(emitter, mv, ek, op.creationTarget());
                emitObjectArray(emitter, args);
                mv.invokestatic(
                        ND_ARRAY,
                        "ofRows",
                        "(" + FACTORY_PREFIX_DESC + "[Ljava/lang/Object;)" + ND_ARRAY_DESC);
                mc.stackKind = PrimitiveKind.NONE;
            }
            case META_RANK -> {
                emitter.emitBoxed(recv);
                mc.line(ln);
                mv.invokestatic(ND_RUNTIME, "rank", "(Ljava/lang/Object;)I");
                finishScalar(mc, outKind, PrimitiveKind.INT);
            }
            case META_SIZE -> {
                emitter.emitBoxed(recv);
                mc.line(ln);
                mv.invokestatic(ND_RUNTIME, "size", "(Ljava/lang/Object;)I");
                finishScalar(mc, outKind, PrimitiveKind.INT);
            }
            case META_SHAPE -> {
                emitter.emitBoxed(recv);
                mc.line(ln);
                mv.invokestatic(ND_RUNTIME, "shape", "(Ljava/lang/Object;)[I");
                mc.stackKind = PrimitiveKind.NONE;
            }
            case META_IS_CONTIGUOUS -> {
                emitter.emitBoxed(recv);
                mc.line(ln);
                mv.invokestatic(ND_RUNTIME, "isContiguous", "(Ljava/lang/Object;)Z");
                finishScalar(mc, outKind, PrimitiveKind.BOOL);
            }
            case META_DIM -> {
                emitter.emitBoxed(recv);
                if (plan.resolvedAxes() != null) {
                    mv.loadConstant(plan.resolvedAxes()[0]);
                } else {
                    emitter.emitAs(args.get(0), PrimitiveKind.INT);
                }
                mc.line(ln);
                mv.invokestatic(ND_RUNTIME, "dim", "(Ljava/lang/Object;I)I");
                finishScalar(mc, outKind, PrimitiveKind.INT);
            }
            case META_ITERATOR -> {
                emitter.emitBoxed(recv);
                mc.line(ln);
                mv.invokestatic(ND_RUNTIME, "iterator", "(Ljava/lang/Object;)Ljava/util/Iterator;");
                mc.stackKind = PrimitiveKind.NONE;
            }
            case OP_AT -> {
                String fastOwner = known2DOwner(recv);
                if (fastOwner != null
                        && args.size() == 2
                        && ek.isPrimitive()
                        && !ek.isHalfFloat()) {
                    emitter.emitBoxed(recv);
                    mv.checkcast(fastOwner);
                    emitter.emitAs(args.get(0), PrimitiveKind.INT);
                    emitter.emitAs(args.get(1), PrimitiveKind.INT);
                    mc.line(ln);
                    mv.invokevirtual(
                            fastOwner, get2DMethod(ek), "(II)" + NominalRefTypes.primitiveDesc(ek));
                    finishScalar(mc, outKind, ek);
                } else {
                    emitter.emitBoxed(recv);
                    emitIntArray(emitter, args);
                    mc.line(ln);
                    mv.invokestatic(ND_RUNTIME, "at", "(Ljava/lang/Object;[I)Ljava/lang/Object;");
                    if (outKind.isPrimitive()) {
                        unboxOn(mv, outKind);
                        mc.stackKind = outKind;
                    } else {
                        mc.stackKind = PrimitiveKind.NONE;
                    }
                }
            }
            case OP_SET -> {
                String fastOwner = known2DOwner(recv);
                if (fastOwner != null
                        && args.size() == 3
                        && ek.isPrimitive()
                        && !ek.isHalfFloat()) {
                    emitter.emitBoxed(recv);
                    mv.checkcast(fastOwner);
                    emitter.emitAs(args.get(0), PrimitiveKind.INT);
                    emitter.emitAs(args.get(1), PrimitiveKind.INT);
                    emitter.emitAs(args.get(2), ek);
                    mc.line(ln);
                    mv.invokevirtual(
                            fastOwner,
                            set2DMethod(ek),
                            "(II" + NominalRefTypes.primitiveDesc(ek) + ")V");
                } else {
                    emitter.emitBoxed(recv);
                    emitIntArray(emitter, args.subList(0, args.size() - 1));
                    emitter.emitBoxed(args.get(args.size() - 1));
                    mc.line(ln);
                    mv.invokestatic(
                            ND_RUNTIME,
                            "set",
                            "(Ljava/lang/Object;[ILjava/lang/Object;)Ljava/lang/Object;");
                    mv.pop();
                }
                if (valueNeeded) {
                    mv.aconst_null();
                }
                mc.stackKind = PrimitiveKind.NONE;
            }
            case VIEW_AS_SLICE, VIEW_AS_SLICE_MUT -> {
                emitter.emitBoxed(recv);
                mc.line(ln);
                mv.invokestatic(ND_RUNTIME, "asSlice", "(Ljava/lang/Object;)Ljava/lang/Object;");
                checkcastSliceShape(mv, plan.targetShape());
                mc.stackKind = PrimitiveKind.NONE;
            }
            case VIEW_LEGACY_SLICE_1D, VIEW_LEGACY_SLICE_1D_MUT -> {
                emitter.emitBoxed(recv);
                emitter.emitAs(args.get(0), PrimitiveKind.INT);
                emitter.emitAs(args.get(1), PrimitiveKind.INT);
                mc.line(ln);
                mv.invokestatic(
                        ND_RUNTIME, "legacySlice1D", "(Ljava/lang/Object;II)Ljava/lang/Object;");
                mv.checkcast(SLICE);
                mc.stackKind = PrimitiveKind.NONE;
            }
            case VIEW_SLICE, VIEW_SLICE_MUT -> {
                emitter.emitBoxed(recv);
                emitObjectArray(emitter, args);
                mc.line(ln);
                mv.invokestatic(
                        ND_RUNTIME,
                        "sliceMulti",
                        "(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;");
                checkcastSliceShape(mv, plan.targetShape());
                mc.stackKind = PrimitiveKind.NONE;
            }
            case VIEW_SLICE_AXIS, VIEW_SLICE_AXIS_MUT -> {
                emitter.emitBoxed(recv);
                if (plan.resolvedAxes() != null) {
                    emitter.emitStmt(args.get(0));
                    mv.loadConstant(plan.resolvedAxes()[0]);
                } else {
                    emitter.emitAs(args.get(0), PrimitiveKind.INT);
                }
                emitter.emitBoxed(args.get(1));
                mc.line(ln);
                mv.invokestatic(
                        ND_RUNTIME,
                        "sliceAxis",
                        "(Ljava/lang/Object;ILjava/lang/Object;)Ljava/lang/Object;");
                checkcastSliceShape(mv, plan.targetShape());
                mc.stackKind = PrimitiveKind.NONE;
            }
            case VIEW_SELECT, VIEW_SELECT_MUT -> {
                emitter.emitBoxed(recv);
                if (plan.resolvedAxes() != null) {
                    emitter.emitStmt(args.get(0));
                    mv.loadConstant(plan.resolvedAxes()[0]);
                } else {
                    emitter.emitAs(args.get(0), PrimitiveKind.INT);
                }
                emitter.emitAs(args.get(1), PrimitiveKind.INT);
                mc.line(ln);
                mv.invokestatic(ND_RUNTIME, "select", "(Ljava/lang/Object;II)Ljava/lang/Object;");
                checkcastSliceShape(mv, plan.targetShape());
                mc.stackKind = PrimitiveKind.NONE;
            }
            case VIEW_TRANSPOSE, VIEW_TRANSPOSE_MUT -> {
                emitter.emitBoxed(recv);
                int[] axes = plan.resolvedAxes();
                if (args.isEmpty() && (axes == null || axes[0] < 0)) {
                    mc.line(ln);
                    mv.invokestatic(
                            ND_RUNTIME, "transpose", "(Ljava/lang/Object;)Ljava/lang/Object;");
                } else {
                    if (axes != null) {
                        for (HirExpr a : args) emitter.emitStmt(a);
                        mv.loadConstant(axes[0]);
                        mv.loadConstant(axes[1]);
                    } else {
                        emitter.emitAs(args.get(0), PrimitiveKind.INT);
                        emitter.emitAs(args.get(1), PrimitiveKind.INT);
                    }
                    mc.line(ln);
                    mv.invokestatic(
                            ND_RUNTIME, "transpose", "(Ljava/lang/Object;II)Ljava/lang/Object;");
                }
                checkcastSliceShape(mv, plan.targetShape());
                mc.stackKind = PrimitiveKind.NONE;
            }
            case VIEW_PERMUTE, VIEW_PERMUTE_MUT -> {
                emitter.emitBoxed(recv);
                if (plan.resolvedAxes() != null) {
                    for (HirExpr a : args) emitter.emitStmt(a);
                    emitConstIntArray(mv, plan.resolvedAxes());
                } else {
                    emitIntArray(emitter, args);
                }
                mc.line(ln);
                mv.invokestatic(ND_RUNTIME, "permute", "(Ljava/lang/Object;[I)Ljava/lang/Object;");
                checkcastSliceShape(mv, plan.targetShape());
                mc.stackKind = PrimitiveKind.NONE;
            }
            case VIEW_FLATTEN, VIEW_FLATTEN_MUT -> {
                emitter.emitBoxed(recv);
                int[] axes = plan.resolvedAxes();
                if (axes != null) {
                    for (HirExpr a : args) emitter.emitStmt(a);
                    mv.loadConstant(axes[0]);
                    mv.loadConstant(axes[1]);
                } else {
                    if (!args.isEmpty()) emitter.emitAs(args.get(0), PrimitiveKind.INT);
                    else mv.iconst_0();
                    if (args.size() >= 2) emitter.emitAs(args.get(1), PrimitiveKind.INT);
                    else mv.loadConstant(-1);
                }
                mc.line(ln);
                mv.invokestatic(
                        ND_RUNTIME, "flattenView", "(Ljava/lang/Object;II)Ljava/lang/Object;");
                checkcastSliceShape(mv, plan.targetShape());
                mc.stackKind = PrimitiveKind.NONE;
            }
            case VIEW_RESHAPE, VIEW_RESHAPE_MUT -> {
                emitter.emitBoxed(recv);
                emitIntArray(emitter, dims);
                mc.line(ln);
                mv.invokestatic(
                        ND_RUNTIME, "reshapeView", "(Ljava/lang/Object;[I)Ljava/lang/Object;");
                checkcastSliceShape(mv, plan.targetShape());
                mc.stackKind = PrimitiveKind.NONE;
            }
            case VIEW_SPLIT_AT, VIEW_SPLIT_AT_MUT -> {
                emitter.emitBoxed(recv);
                if (args.size() == 2) {
                    if (plan.resolvedAxes() != null) {
                        emitter.emitStmt(args.get(0));
                        mv.loadConstant(plan.resolvedAxes()[0]);
                    } else {
                        emitter.emitAs(args.get(0), PrimitiveKind.INT);
                    }
                    emitter.emitAs(args.get(1), PrimitiveKind.INT);
                } else {
                    mv.iconst_0();
                    emitter.emitAs(args.get(0), PrimitiveKind.INT);
                }
                mc.line(ln);
                mv.invokestatic(ND_RUNTIME, "splitAt", "(Ljava/lang/Object;II)" + TUPLE_DESC);
                mc.stackKind = PrimitiveKind.NONE;
            }
            case VIEW_CHUNKS, VIEW_CHUNKS_MUT -> {
                emitter.emitBoxed(recv);
                if (args.size() == 2) {
                    if (plan.resolvedAxes() != null) {
                        emitter.emitStmt(args.get(0));
                        mv.loadConstant(plan.resolvedAxes()[0]);
                    } else {
                        emitter.emitAs(args.get(0), PrimitiveKind.INT);
                    }
                    emitter.emitAs(args.get(1), PrimitiveKind.INT);
                } else {
                    mv.iconst_0();
                    emitter.emitAs(args.get(0), PrimitiveKind.INT);
                }
                mc.line(ln);
                mv.invokestatic(ND_RUNTIME, "chunks", "(Ljava/lang/Object;II)Ljava/util/List;");
                mc.stackKind = PrimitiveKind.NONE;
            }
            case OP_FILL -> {
                emitter.emitBoxed(recv);
                emitter.emitBoxed(args.get(0));
                mc.line(ln);
                mv.invokestatic(ND_RUNTIME, "fill", "(Ljava/lang/Object;Ljava/lang/Object;)V");
                if (valueNeeded) {
                    mv.aconst_null();
                }
                mc.stackKind = PrimitiveKind.NONE;
            }
            case OP_COPY_OF -> {
                emitter.emitBoxed(recv);
                if (args.isEmpty()) {
                    mc.line(ln);
                    mv.invokestatic(ND_RUNTIME, "copyOf", "(Ljava/lang/Object;)Ljava/lang/Object;");
                } else {
                    emitter.emitAs(args.get(0), PrimitiveKind.INT);
                    mc.line(ln);
                    mv.invokestatic(
                            ND_RUNTIME, "copyOf1D", "(Ljava/lang/Object;I)Ljava/lang/Object;");
                }
                checkcastArrayShape(emitter, mv, plan.targetShape(), ek, null);
                mc.stackKind = PrimitiveKind.NONE;
            }
            case OP_COPY_TO -> {
                if (args.size() == 1) {
                    emitter.emitBoxed(recv);
                    emitter.emitBoxed(args.get(0));
                    mc.line(ln);
                    mv.invokestatic(
                            ND_RUNTIME, "copyTo", "(Ljava/lang/Object;Ljava/lang/Object;)V");
                } else {
                    int recvLoc = mc.newLocal();
                    emitter.emitBoxed(recv);
                    mv.astore(recvLoc);
                    mv.aload(recvLoc);
                    emitter.emitBoxed(args.get(0));
                    emitter.emitAs(args.get(1), PrimitiveKind.INT);
                    int srcOffLoc = mc.newLocal(PrimitiveKind.INT);
                    if (args.size() >= 3) {
                        emitter.emitAs(args.get(2), PrimitiveKind.INT);
                    } else {
                        mv.iconst_0();
                    }
                    mv.dup();
                    mv.istore(srcOffLoc);
                    if (args.size() >= 4) {
                        emitter.emitAs(args.get(3), PrimitiveKind.INT);
                    } else {
                        mv.aload(recvLoc);
                        mv.invokestatic(ND_RUNTIME, "size", "(Ljava/lang/Object;)I");
                        mv.iload(srcOffLoc);
                        mv.insn(Opcode.ISUB);
                    }
                    mc.line(ln);
                    mv.invokestatic(
                            ND_RUNTIME, "copyTo1D", "(Ljava/lang/Object;Ljava/lang/Object;III)V");
                }
                if (valueNeeded) {
                    mv.aconst_null();
                }
                mc.stackKind = PrimitiveKind.NONE;
            }
            case OP_TO_ARRAY -> {
                emitter.emitBoxed(recv);
                mc.line(ln);
                mv.invokestatic(ND_RUNTIME, "toArray", "(Ljava/lang/Object;)Ljava/lang/Object;");
                checkcastArrayShape(emitter, mv, plan.targetShape(), ek, null);
                mc.stackKind = PrimitiveKind.NONE;
            }
            case BLAS_DOT -> {
                emitter.emitBoxed(recv);
                emitter.emitBoxed(args.get(0));
                mc.line(ln);
                if (ek == PrimitiveKind.DOUBLE) {
                    mv.invokestatic(
                            ND_RUNTIME, "dotDouble", "(Ljava/lang/Object;Ljava/lang/Object;)D");
                    finishScalar(mc, outKind, PrimitiveKind.DOUBLE);
                } else {
                    mv.invokestatic(
                            ND_RUNTIME, "dotFloat", "(Ljava/lang/Object;Ljava/lang/Object;)F");
                    finishScalar(mc, outKind, PrimitiveKind.FLOAT);
                }
            }
            case BLAS_SCALE -> {
                emitter.emitBoxed(recv);
                if (ek == PrimitiveKind.DOUBLE) {
                    emitter.emitAs(args.get(0), PrimitiveKind.DOUBLE);
                    mc.line(ln);
                    mv.invokestatic(ND_RUNTIME, "scaleDouble", "(Ljava/lang/Object;D)V");
                } else {
                    emitter.emitAs(args.get(0), PrimitiveKind.FLOAT);
                    mc.line(ln);
                    mv.invokestatic(ND_RUNTIME, "scaleFloat", "(Ljava/lang/Object;F)V");
                }
                if (valueNeeded) {
                    mv.aconst_null();
                }
                mc.stackKind = PrimitiveKind.NONE;
            }
            case BLAS_AXPY -> {
                emitter.emitBoxed(recv);
                if (ek == PrimitiveKind.DOUBLE) {
                    emitter.emitAs(args.get(0), PrimitiveKind.DOUBLE);
                    emitter.emitBoxed(args.get(1));
                    mc.line(ln);
                    mv.invokestatic(
                            ND_RUNTIME, "axpyDouble", "(Ljava/lang/Object;DLjava/lang/Object;)V");
                } else {
                    emitter.emitAs(args.get(0), PrimitiveKind.FLOAT);
                    emitter.emitBoxed(args.get(1));
                    mc.line(ln);
                    mv.invokestatic(
                            ND_RUNTIME, "axpyFloat", "(Ljava/lang/Object;FLjava/lang/Object;)V");
                }
                if (valueNeeded) {
                    mv.aconst_null();
                }
                mc.stackKind = PrimitiveKind.NONE;
            }
            case BLAS_GEMV -> {
                emitSlice1D(emitter, recv);
                boolean dbl = ek == PrimitiveKind.DOUBLE;
                PrimitiveKind sk = dbl ? PrimitiveKind.DOUBLE : PrimitiveKind.FLOAT;
                String sd = dbl ? "D" : "F";
                emitter.emitAs(args.get(0), sk);
                emitNdSlice(emitter, args.get(1));
                emitSlice1D(emitter, args.get(2));
                emitter.emitAs(args.get(3), sk);
                mc.line(ln);
                mv.invokestatic(
                        SLICE_BLAS,
                        dbl ? "gemvDouble" : "gemvFloat",
                        "(" + SLICE_DESC + sd + ND_SLICE_DESC + SLICE_DESC + sd + ")V");
                if (valueNeeded) {
                    mv.aconst_null();
                }
                mc.stackKind = PrimitiveKind.NONE;
            }
            case BLAS_GER -> {
                emitNdSlice(emitter, recv);
                boolean dbl = ek == PrimitiveKind.DOUBLE;
                PrimitiveKind sk = dbl ? PrimitiveKind.DOUBLE : PrimitiveKind.FLOAT;
                String sd = dbl ? "D" : "F";
                emitter.emitAs(args.get(0), sk);
                emitSlice1D(emitter, args.get(1));
                emitSlice1D(emitter, args.get(2));
                mc.line(ln);
                mv.invokestatic(
                        SLICE_BLAS,
                        dbl ? "gerDouble" : "gerFloat",
                        "(" + ND_SLICE_DESC + sd + SLICE_DESC + SLICE_DESC + ")V");
                if (valueNeeded) {
                    mv.aconst_null();
                }
                mc.stackKind = PrimitiveKind.NONE;
            }
            case BLAS_GEMM -> {
                emitNdSlice(emitter, recv);
                boolean dbl = ek == PrimitiveKind.DOUBLE;
                PrimitiveKind sk = dbl ? PrimitiveKind.DOUBLE : PrimitiveKind.FLOAT;
                String sd = dbl ? "D" : "F";
                emitter.emitAs(args.get(0), sk);
                emitNdSlice(emitter, args.get(1));
                emitNdSlice(emitter, args.get(2));
                emitter.emitAs(args.get(3), sk);
                mc.line(ln);
                mv.invokestatic(
                        SLICE_BLAS,
                        dbl ? "gemmDouble" : "gemmFloat",
                        "(" + ND_SLICE_DESC + sd + ND_SLICE_DESC + ND_SLICE_DESC + sd + ")V");
                if (valueNeeded) {
                    mv.aconst_null();
                }
                mc.stackKind = PrimitiveKind.NONE;
            }
            case OP_WITH_DIMS -> {
                emitter.emitBoxed(recv);
                emitter.emitBoxed(args.get(0));
                mc.line(ln);
                mv.invokestatic(
                        ND_RUNTIME,
                        "withDims",
                        "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;");
                if (outKind.isPrimitive()) {
                    unboxOn(mv, outKind);
                    mc.stackKind = outKind;
                } else {
                    mc.stackKind = PrimitiveKind.NONE;
                }
            }
            case COERCE_TO_TENSOR -> {
                mv.ldc(TensorTypeAlgebra.dtypeNameOf(plan.elemType()));
                emitter.emitBoxed(recv);
                mc.line(ln);
                mv.invokestatic(
                        TENSOR_BRIDGE,
                        "coerceSeqToTensor",
                        "(Ljava/lang/String;Ljava/lang/Object;)" + TENSOR_DESC);
                mc.stackKind = PrimitiveKind.NONE;
            }
        }
    }

    private static void emitSlice1D(HirEmitter emitter, HirExpr expr) {
        emitter.emitBoxed(expr);
        emitter.ctx.mv.invokestatic(ND_RUNTIME, "toSlice1D", "(Ljava/lang/Object;)" + SLICE_DESC);
    }

    private static void emitNdSlice(HirEmitter emitter, HirExpr expr) {
        emitter.emitBoxed(expr);
        emitter.ctx.mv.invokestatic(
                ND_RUNTIME, "toNdSlice", "(Ljava/lang/Object;)" + ND_SLICE_DESC);
    }

    private static String known2DOwner(HirExpr recv) {
        if (recv instanceof HirExpr.VarRead vr && vr.var() != null) {
            String ref = vr.var().refInternalName();
            if (ND_ARRAY.equals(ref) || ND_SLICE.equals(ref)) {
                return ref;
            }
        }
        return null;
    }

    private static String get2DMethod(PrimitiveKind ek) {
        return switch (ek) {
            case BYTE -> "getByte2D";
            case SHORT -> "getShort2D";
            case INT -> "getInt2D";
            case LONG -> "getLong2D";
            case FLOAT -> "getFloat2D";
            case DOUBLE -> "getDouble2D";
            case BOOL -> "getBool2D";
            case CHAR -> "getChar2D";
            default -> throw new IllegalStateException("Not a fast 2D primitive: " + ek);
        };
    }

    private static String set2DMethod(PrimitiveKind ek) {
        return switch (ek) {
            case BYTE -> "setByte2D";
            case SHORT -> "setShort2D";
            case INT -> "setInt2D";
            case LONG -> "setLong2D";
            case FLOAT -> "setFloat2D";
            case DOUBLE -> "setDouble2D";
            case BOOL -> "setBool2D";
            case CHAR -> "setChar2D";
            default -> throw new IllegalStateException("Not a fast 2D primitive: " + ek);
        };
    }

    private static void finishScalar(
            MethodEmitContext mc, PrimitiveKind expected, PrimitiveKind produced) {
        if (!expected.isPrimitive()) {
            boxOn(mc.mv, produced);
            mc.stackKind = PrimitiveKind.NONE;
        } else {
            mc.stackKind = produced;
        }
    }

    private static void checkcastSliceShape(JvmCodeWriter mv, TensorShape shape) {
        if (shape != null && shape.isFixedRank()) {
            mv.checkcast(shape.fixedRank() == 1 ? SLICE : ND_SLICE);
        }
    }

    private static String resolveBabbleJvmName(HirEmitter emitter, String typeId) {
        if (typeId == null) {
            return null;
        }
        String jvm = emitter.allClassJvmNames.get(typeId);
        if (jvm != null) {
            return jvm;
        }
        jvm = emitter.allInterfaceJvmNames.get(typeId);
        if (jvm != null) {
            return jvm;
        }
        return emitter.resolveEnumJvmName(typeId);
    }

    private static void checkcastArrayShape(
            HirEmitter emitter,
            JvmCodeWriter mv,
            TensorShape shape,
            PrimitiveKind ek,
            LoweringTargets.ArrayCreationTarget act) {
        if (shape == null || !shape.isFixedRank()) {
            return;
        }
        if (shape.fixedRank() >= 2) {
            mv.checkcast(ND_ARRAY);
            return;
        }
        if (ek != null && ek.isPrimitive() && !ek.isHalfFloat()) {
            mv.checkcast("[" + NominalRefTypes.primitiveDesc(ek));
        } else if (ek == PrimitiveKind.FLOAT16) {
            mv.checkcast("[L" + FLOAT16 + ";");
        } else if (ek == PrimitiveKind.BFLOAT16) {
            mv.checkcast("[L" + BFLOAT16 + ";");
        } else if (act != null && act.babbleTypeId() != null) {
            String base = resolveBabbleJvmName(emitter, act.babbleTypeId());
            if (base != null) {
                mv.checkcast("[".repeat(1 + act.nestedDims()) + "L" + base + ";");
            }
        } else if (act != null
                && act.componentClass() != null
                && !act.componentClass().isPrimitive()) {
            mv.checkcast("[L" + act.componentClass().getName().replace('.', '/') + ";");
        }
    }

    private static void pushFactoryMeta(
            HirEmitter emitter,
            JvmCodeWriter mv,
            PrimitiveKind ek,
            LoweringTargets.ArrayCreationTarget act) {
        String compiledBabbleJvm =
                act != null ? resolveBabbleJvmName(emitter, act.babbleTypeId()) : null;
        if (compiledBabbleJvm != null) {
            java.lang.constant.ClassDesc cd = JvmClassHierarchy.classDescOf(compiledBabbleJvm);
            if (act.nestedDims() > 0) {
                cd = cd.arrayType(act.nestedDims());
            }
            mv.ldc(cd);
        } else if (act != null && act.babbleTypeId() != null) {
            mv.aconst_null();
        } else if (ek == PrimitiveKind.FLOAT16 || ek == PrimitiveKind.BFLOAT16) {
            mv.ldc(JvmClassHierarchy.classDescOf(ek == PrimitiveKind.FLOAT16 ? FLOAT16 : BFLOAT16));
        } else if (ek != null && ek.isPrimitive()) {
            AssignAndMemberEmitter.pushPrimitiveClass(mv, ek);
        } else if (act != null && act.componentClass() != null) {
            mv.ldc(classDesc(act.componentClass()));
        } else {
            mv.ldc(classDesc(Object.class));
        }
        byte hk =
                ek == PrimitiveKind.FLOAT16
                        ? Slice.HALF_F16
                        : (ek == PrimitiveKind.BFLOAT16 ? Slice.HALF_BF16 : Slice.HALF_NONE);
        ConstantPool.pushInt(mv, hk);
        if (compiledBabbleJvm == null && act != null && act.babbleTypeId() != null) {
            mv.ldc(act.babbleTypeId());
            if (act.babbleDisplayName() != null) {
                mv.ldc(act.babbleDisplayName());
            } else {
                mv.aconst_null();
            }
            pushStringSet(mv, act.babbleConformIds());
            ConstantPool.pushInt(mv, act.nestedDims());
        } else {
            mv.aconst_null();
            mv.aconst_null();
            mv.aconst_null();
            mv.iconst_0();
        }
    }

    private static void pushStringSet(JvmCodeWriter mv, Set<String> set) {
        if (set == null || set.isEmpty()) {
            mv.invokestatic("java/util/Set", "of", "()Ljava/util/Set;", true);
            return;
        }
        ConstantPool.pushInt(mv, set.size());
        mv.anewarray("java/lang/Object");
        int i = 0;
        for (String s : set) {
            mv.dup();
            ConstantPool.pushInt(mv, i++);
            mv.ldc(s);
            mv.aastore();
        }
        mv.invokestatic("java/util/Set", "of", "([Ljava/lang/Object;)Ljava/util/Set;", true);
    }

    private static void emitIntArray(HirEmitter emitter, List<HirExpr> exprs) {
        JvmCodeWriter mv = emitter.ctx.mv;
        mv.loadConstant(exprs.size());
        mv.newarray(TypeKind.INT);
        for (int i = 0; i < exprs.size(); i++) {
            mv.dup();
            mv.loadConstant(i);
            emitter.emitAs(exprs.get(i), PrimitiveKind.INT);
            mv.insn(Opcode.IASTORE);
        }
    }

    private static void emitConstIntArray(JvmCodeWriter mv, int[] values) {
        mv.loadConstant(values.length);
        mv.newarray(TypeKind.INT);
        for (int i = 0; i < values.length; i++) {
            mv.dup();
            mv.loadConstant(i);
            mv.loadConstant(values[i]);
            mv.insn(Opcode.IASTORE);
        }
    }

    private static void emitObjectArray(HirEmitter emitter, List<HirExpr> exprs) {
        JvmCodeWriter mv = emitter.ctx.mv;
        mv.loadConstant(exprs.size());
        mv.anewarray("java/lang/Object");
        for (int i = 0; i < exprs.size(); i++) {
            mv.dup();
            mv.loadConstant(i);
            emitter.emitBoxed(exprs.get(i));
            mv.aastore();
        }
    }
}
