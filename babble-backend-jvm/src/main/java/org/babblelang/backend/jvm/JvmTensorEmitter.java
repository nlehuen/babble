package org.babblelang.backend.jvm;

import static org.babblelang.backend.jvm.JvmPrimitives.*;

import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorCallPlan.OpKind;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirIntrinsic;

/**
 * JVM bytecode emission for structured {@link HirIntrinsic.TensorOp} and {@link
 * HirExpr.TensorFusedKernel} nodes ({@code BIP033-I3}–{@code P5}).
 */
final class JvmTensorEmitter {
    static final String TENSOR = "org/babblelang/runtime/tensor/Tensor";
    static final String TENSOR_DESC = "L" + TENSOR + ";";
    private static final String BUILDER = "org/babblelang/runtime/tensor/TensorBuilder";
    private static final String BUILDER_DESC = "L" + BUILDER + ";";
    static final String BRIDGE = "org/babblelang/runtime/tensor/TensorRuntimeBridge";
    private static final String TUPLE_DESC = "Lorg/babblelang/runtime/jvm/Tuple;";

    private final HirEmitter emitter;
    final Map<String, String> fusedKernelMethods = new HashMap<>();

    JvmTensorEmitter(HirEmitter emitter) {
        this.emitter = emitter;
    }

    HirEmitter emitter() {
        return emitter;
    }

    void emitTensorOp(HirExpr.Intrinsic in, HirIntrinsic.TensorOp op) {
        MethodEmitContext mc = emitter.ctx;
        JvmCodeWriter mv = mc.mv;
        TensorCallPlan plan = op.plan();
        HirExpr target = in.receiver();
        List<HirExpr> dims = op.dims(in.args());
        List<HirExpr> args = op.callArgs(in.args());
        mc.line(in.meta().line());

        switch (plan.kind()) {
            case FACTORY_ZEROS -> {
                mv.ldc(plan.dtypeName());
                emitIntArray(dims);
                mv.invokestatic(BRIDGE, "zeros", "(Ljava/lang/String;[I)" + TENSOR_DESC);
            }
            case FACTORY_ONES -> {
                mv.ldc(plan.dtypeName());
                emitIntArray(dims);
                mv.invokestatic(BRIDGE, "ones", "(Ljava/lang/String;[I)" + TENSOR_DESC);
            }
            case FACTORY_EYE -> {
                mv.ldc(plan.dtypeName());
                emitIntArray(dims);
                mv.invokestatic(BRIDGE, "eye", "(Ljava/lang/String;[I)" + TENSOR_DESC);
            }
            case FACTORY_FULL -> {
                mv.ldc(plan.dtypeName());
                emitter.emitBoxed(args.get(0));
                emitIntArray(dims);
                mv.invokestatic(
                        BRIDGE, "full", "(Ljava/lang/String;Ljava/lang/Object;[I)" + TENSOR_DESC);
            }
            case FACTORY_OF -> {
                mv.ldc(plan.dtypeName());
                emitIntArray(dims);
                emitObjectArray(args);
                mv.loadConstant(plan.nestedOf() ? 1 : 0);
                mv.invokestatic(
                        BRIDGE, "of", "(Ljava/lang/String;[I[Ljava/lang/Object;Z)" + TENSOR_DESC);
            }
            case FACTORY_ARANGE -> {
                if (args.size() == 1) {
                    mv.loadConstant(0);
                    emitter.emitAs(args.get(0), PrimitiveKind.INT);
                    mv.loadConstant(1);
                } else if (args.size() == 2) {
                    emitter.emitAs(args.get(0), PrimitiveKind.INT);
                    emitter.emitAs(args.get(1), PrimitiveKind.INT);
                    mv.loadConstant(1);
                } else {
                    emitter.emitAs(args.get(0), PrimitiveKind.INT);
                    emitter.emitAs(args.get(1), PrimitiveKind.INT);
                    emitter.emitAs(args.get(2), PrimitiveKind.INT);
                }
                mv.invokestatic(TENSOR, "arange", "(III)" + TENSOR_DESC);
            }
            case FACTORY_RAND -> {
                mv.ldc(plan.dtypeName());
                emitIntArray(dims);
                if (args.isEmpty()) {
                    mv.aconst_null();
                } else {
                    emitter.emitBoxed(args.get(0));
                }
                mv.invokestatic(
                        BRIDGE, "rand", "(Ljava/lang/String;[ILjava/lang/Object;)" + TENSOR_DESC);
            }
            case FACTORY_FROM_ARRAY, FACTORY_FROM_UNIQUE -> {
                mv.ldc(plan.dtypeName());
                emitter.emitBoxed(args.get(0));
                emitIntArray(dims);
                mv.loadConstant(plan.kind() == OpKind.FACTORY_FROM_UNIQUE ? 1 : 0);
                mv.invokestatic(
                        BRIDGE,
                        "fromArray",
                        "(Ljava/lang/String;Ljava/lang/Object;[IZ)" + TENSOR_DESC);
            }
            case FACTORY_FROM_MMAP -> {
                emitter.emitBoxed(args.get(0));
                emitter.emitAs(args.get(1), PrimitiveKind.LONG);
                emitter.emitBoxed(args.get(2));
                mv.ldc(plan.dtypeName());
                emitIntArray(dims);
                mv.invokestatic(
                        BRIDGE,
                        "fromMmap",
                        "(Ljava/lang/Object;JLjava/lang/Object;Ljava/lang/String;[I)"
                                + TENSOR_DESC);
            }
            case FACTORY_BUILDER -> {
                mv.ldc(plan.dtypeName());
                emitIntArray(dims);
                mv.invokestatic(BRIDGE, "builder", "(Ljava/lang/String;[I)" + BUILDER_DESC);
            }
            case FACTORY_CONCAT, FACTORY_STACK -> {
                mv.loadConstant(plan.resolvedAxes()[0]);
                emitTensorArray(args.subList(1, args.size()));
                mv.invokestatic(
                        TENSOR,
                        plan.kind() == OpKind.FACTORY_CONCAT ? "concat" : "stack",
                        "(I[" + TENSOR_DESC + ")" + TENSOR_DESC);
            }
            case FACTORY_WHERE -> {
                emitTensor(args.get(0));
                emitTensor(args.get(1));
                emitTensor(args.get(2));
                mv.invokestatic(
                        TENSOR,
                        "where",
                        "(" + TENSOR_DESC + TENSOR_DESC + TENSOR_DESC + ")" + TENSOR_DESC);
            }
            case FACTORY_EINSUM -> {
                mv.ldc(plan.opDetail());
                // Filter tensor operands (for einsum args[1..], for contract args[0..1])
                List<HirExpr> tensorArgs = new java.util.ArrayList<>();
                for (HirExpr a : args) {
                    if (!(a instanceof HirExpr.Const c && c.value() instanceof String)) {
                        tensorArgs.add(a);
                    }
                }
                emitTensorArray(tensorArgs);
                mv.invokestatic(
                        TENSOR, "einsum", "(Ljava/lang/String;[" + TENSOR_DESC + ")" + TENSOR_DESC);
            }
            // Metadata
            case META_RANK -> {
                emitTensor(target);
                mv.invokevirtual(TENSOR, "rank", "()I");
                boxIfNeeded(in.meta().kind(), PrimitiveKind.INT);
            }
            case META_SIZE -> {
                emitTensor(target);
                mv.invokevirtual(TENSOR, "size", "()J");
                boxIfNeeded(in.meta().kind(), PrimitiveKind.LONG);
            }
            case META_SHAPE -> {
                emitTensor(target);
                mv.invokevirtual(TENSOR, "shape", "()[I");
            }
            case META_DTYPE -> {
                emitTensor(target);
                mv.invokestatic(BRIDGE, "dtypeName", "(" + TENSOR_DESC + ")Ljava/lang/String;");
            }
            case META_IS_CONTIGUOUS -> {
                emitTensor(target);
                mv.invokevirtual(TENSOR, "isContiguous", "()Z");
                boxIfNeeded(in.meta().kind(), PrimitiveKind.BOOL);
            }
            case META_DIM -> {
                emitTensor(target);
                if (plan.resolvedAxes() != null && plan.resolvedAxes()[0] >= 0) {
                    mv.loadConstant(plan.resolvedAxes()[0]);
                } else {
                    emitter.emitAs(args.get(0), PrimitiveKind.INT);
                }
                mv.invokevirtual(TENSOR, "dim", "(I)I");
                boxIfNeeded(in.meta().kind(), PrimitiveKind.INT);
            }
            // Views
            case VIEW_RELABEL -> emitTensor(target);
            case VIEW_RESHAPE -> {
                emitTensor(target);
                emitIntArray(dims);
                mv.invokevirtual(TENSOR, "reshape", "([I)" + TENSOR_DESC);
            }
            case VIEW_FLATTEN -> {
                emitTensor(target);
                mv.loadConstant(plan.resolvedAxes()[0]);
                mv.loadConstant(plan.resolvedAxes()[1]);
                mv.invokevirtual(TENSOR, "flatten", "(II)" + TENSOR_DESC);
            }
            case VIEW_TRANSPOSE -> {
                emitTensor(target);
                mv.loadConstant(plan.resolvedAxes()[0]);
                mv.loadConstant(plan.resolvedAxes()[1]);
                mv.invokevirtual(TENSOR, "transpose", "(II)" + TENSOR_DESC);
            }
            case VIEW_PERMUTE -> {
                emitTensor(target);
                emitConstIntArray(plan.resolvedAxes());
                mv.invokevirtual(TENSOR, "permute", "([I)" + TENSOR_DESC);
            }
            case VIEW_UNSQUEEZE -> {
                emitTensor(target);
                mv.loadConstant(plan.resolvedAxes()[0]);
                mv.invokevirtual(TENSOR, "unsqueeze", "(I)" + TENSOR_DESC);
            }
            case VIEW_SQUEEZE -> {
                emitTensor(target);
                mv.loadConstant(plan.resolvedAxes()[0]);
                mv.invokevirtual(TENSOR, "squeeze", "(I)" + TENSOR_DESC);
            }
            case VIEW_BROADCAST -> {
                emitTensor(target);
                emitIntArray(dims);
                mv.invokevirtual(TENSOR, "broadcast", "([I)" + TENSOR_DESC);
            }
            case VIEW_SLICE,
                    VIEW_SLICE_MULTI,
                    VIEW_SLICE_AXIS,
                    VIEW_SELECT,
                    VIEW_INDEX,
                    VIEW_UNFOLD -> {
                emitTensor(target);
                emitViewOfStackTop(plan.kind(), plan.resolvedAxes(), args);
            }
            // Readout & updates
            case OP_GET -> {
                emitTensor(target);
                PrimitiveKind k = in.meta().kind();
                int arity = args.size();
                if ((arity == 1 || arity == 2)
                        && (k == PrimitiveKind.FLOAT
                                || k == PrimitiveKind.DOUBLE
                                || k == PrimitiveKind.INT
                                || k == PrimitiveKind.LONG)) {
                    for (int i = 0; i < arity; i++) {
                        emitter.emitAs(args.get(i), PrimitiveKind.INT);
                    }
                    String suffix = arity == 1 ? "1D" : "2D";
                    String argDesc = arity == 1 ? "(I)" : "(II)";
                    if (k == PrimitiveKind.FLOAT) {
                        mv.invokevirtual(TENSOR, "getFloat" + suffix, argDesc + "F");
                    } else if (k == PrimitiveKind.DOUBLE) {
                        mv.invokevirtual(TENSOR, "getDouble" + suffix, argDesc + "D");
                    } else if (k == PrimitiveKind.INT) {
                        mv.invokevirtual(TENSOR, "getInt" + suffix, argDesc + "I");
                    } else {
                        mv.invokevirtual(TENSOR, "getLong" + suffix, argDesc + "J");
                    }
                } else {
                    emitIntArray(args);
                    mv.invokevirtual(TENSOR, "get", "([I)Ljava/lang/Object;");
                    unboxIfNeeded(k);
                }
            }
            case OP_AT -> {
                emitTensor(target);
                emitIntArray(args);
                mv.invokevirtual(TENSOR, "at", "([I)Ljava/lang/Object;");
                unboxIfNeeded(in.meta().kind());
            }
            case OP_ITEM -> {
                emitTensor(target);
                mv.invokevirtual(TENSOR, "item", "()Ljava/lang/Object;");
                unboxIfNeeded(in.meta().kind());
            }
            case OP_CONTIGUOUS -> {
                emitTensor(target);
                mv.invokevirtual(TENSOR, "contiguous", "()" + TENSOR_DESC);
            }
            case OP_AS_SLICE -> {
                emitTensor(target);
                mv.invokevirtual(TENSOR, "asSlice", "()Ljava/lang/Object;");
                if (plan.targetShape() != null && plan.targetShape().isFixedRank()) {
                    mv.checkcast(
                            plan.targetShape().fixedRank() == 1
                                    ? RUNTIME + "Slice"
                                    : RUNTIME + "NdSlice");
                }
            }
            case OP_TO_ARRAY -> {
                emitTensor(target);
                mv.invokevirtual(TENSOR, "toArray", "()Ljava/lang/Object;");
                if (plan.targetShape() != null && plan.targetShape().isFixedRank()) {
                    if (plan.targetShape().fixedRank() == 1) {
                        String arrDesc = tensorArrayDescriptor(plan.dtypeName());
                        if (arrDesc != null) {
                            mv.checkcast(arrDesc);
                        }
                    } else {
                        mv.checkcast(RUNTIME + "NdArray");
                    }
                }
            }
            case OP_TO_LIST -> {
                emitTensor(target);
                mv.invokevirtual(TENSOR, "toList", "()Ljava/util/List;");
            }
            case OP_COPY_TO -> {
                emitTensor(target);
                emitter.emitBoxed(args.get(0));
                if (args.size() >= 2) {
                    emitter.emitAs(args.get(1), PrimitiveKind.INT);
                } else {
                    mv.iconst_0();
                }
                mv.invokevirtual(TENSOR, "copyTo", "(Ljava/lang/Object;I)V");
                mv.aconst_null();
            }
            case OP_COPY_TO_SLICE -> {
                emitTensor(target);
                emitter.emitBoxed(args.get(0));
                mv.invokevirtual(TENSOR, "copyToSlice", "(Ljava/lang/Object;)V");
                mv.aconst_null();
            }
            case OP_REPEAT_INTERLEAVE -> {
                emitTensor(target);
                mv.loadConstant(plan.resolvedAxes()[0]);
                emitter.emitAs(args.get(1), PrimitiveKind.INT);
                mv.invokevirtual(TENSOR, "repeatInterleave", "(II)" + TENSOR_DESC);
            }
            case OP_SLICE_UPDATE -> {
                emitTensor(target);
                mv.loadConstant(plan.resolvedAxes()[0]);
                emitter.emitAs(args.get(1), PrimitiveKind.INT);
                emitTensor(args.get(2));
                mv.invokevirtual(
                        TENSOR,
                        op.reuseFirstUnique() ? "sliceUpdateReuse" : "sliceUpdate",
                        "(II" + TENSOR_DESC + ")" + TENSOR_DESC);
            }
            case OP_WITH_DIMS -> {
                emitTensor(target);
                emitter.emitBoxed(args.get(0));
                mv.invokestatic(
                        BRIDGE,
                        "withDims",
                        "(" + TENSOR_DESC + "Ljava/lang/Object;)Ljava/lang/Object;");
                unboxIfNeeded(in.meta().kind());
            }
            // Math & comparisons
            case OP_UNARY -> {
                emitTensor(target);
                mv.ldc(plan.opDetail());
                mv.loadConstant(op.reuseFirstUnique() ? 1 : 0);
                mv.invokestatic(
                        BRIDGE, "unary", "(" + TENSOR_DESC + "Ljava/lang/String;Z)" + TENSOR_DESC);
            }
            case OP_SIGN -> {
                emitTensor(target);
                mv.invokevirtual(
                        TENSOR, op.reuseFirstUnique() ? "signReuse" : "sign", "()" + TENSOR_DESC);
            }
            case OP_BINARY -> {
                if (plan.scalarOnLeft()) {
                    emitTensor(args.get(0));
                    emitter.emitBoxed(target);
                    mv.ldc(plan.opDetail());
                    mv.loadConstant(1);
                    mv.loadConstant(0);
                    mv.invokestatic(
                            BRIDGE,
                            "binaryScalar",
                            "("
                                    + TENSOR_DESC
                                    + "Ljava/lang/Object;Ljava/lang/String;ZZ)"
                                    + TENSOR_DESC);
                } else if (plan.scalarOnRight()) {
                    emitTensor(target);
                    emitter.emitBoxed(args.get(0));
                    mv.ldc(plan.opDetail());
                    mv.loadConstant(0);
                    mv.loadConstant(op.reuseFirstUnique() ? 1 : 0);
                    mv.invokestatic(
                            BRIDGE,
                            "binaryScalar",
                            "("
                                    + TENSOR_DESC
                                    + "Ljava/lang/Object;Ljava/lang/String;ZZ)"
                                    + TENSOR_DESC);
                } else {
                    emitTensor(target);
                    emitTensor(args.get(0));
                    mv.ldc(plan.opDetail());
                    emitNullableConstIntArray(plan.leftBroadcastMap());
                    emitNullableConstIntArray(plan.rightBroadcastMap());
                    mv.loadConstant(op.reuseFirstUnique() ? 1 : 0);
                    mv.invokestatic(
                            BRIDGE,
                            "binary",
                            "("
                                    + TENSOR_DESC
                                    + TENSOR_DESC
                                    + "Ljava/lang/String;[I[IZ)"
                                    + TENSOR_DESC);
                }
            }
            case OP_CLAMP -> {
                emitTensor(target);
                emitter.emitAs(args.get(0), PrimitiveKind.DOUBLE);
                emitter.emitAs(args.get(1), PrimitiveKind.DOUBLE);
                mv.invokevirtual(TENSOR, "clamp", "(DD)" + TENSOR_DESC);
            }
            case OP_CAST -> {
                emitTensor(target);
                mv.ldc(plan.dtypeName());
                mv.invokestatic(
                        BRIDGE, "cast", "(" + TENSOR_DESC + "Ljava/lang/String;)" + TENSOR_DESC);
            }
            // Reductions & selection
            case OP_REDUCE -> {
                emitTensor(target);
                mv.ldc(plan.opDetail());
                emitConstIntArray(plan.resolvedAxes());
                mv.loadConstant(plan.keepDims() ? 1 : 0);
                mv.invokestatic(
                        BRIDGE,
                        "reduce",
                        "(" + TENSOR_DESC + "Ljava/lang/String;[IZ)" + TENSOR_DESC);
            }
            case OP_TOPK -> {
                emitTensor(target);
                mv.loadConstant(plan.resolvedAxes()[0]);
                emitter.emitAs(args.get(1), PrimitiveKind.INT);
                mv.invokevirtual(TENSOR, "topk", "(II)" + TUPLE_DESC);
            }
            case OP_GATHER -> {
                emitTensor(target);
                mv.loadConstant(plan.resolvedAxes()[0]);
                emitTensor(args.get(1));
                mv.invokevirtual(TENSOR, "gather", "(I" + TENSOR_DESC + ")" + TENSOR_DESC);
            }
            case OP_SCATTER_ADD -> {
                emitTensor(target);
                mv.loadConstant(plan.resolvedAxes()[0]);
                emitTensor(args.get(1));
                emitTensor(args.get(2));
                mv.invokevirtual(
                        TENSOR,
                        op.reuseFirstUnique() ? "scatterAddReuse" : "scatterAdd",
                        "(I" + TENSOR_DESC + TENSOR_DESC + ")" + TENSOR_DESC);
            }
            case OP_VIEW_BACKWARD -> {
                emitTensor(args.get(0));
                mv.invokestatic(BRIDGE, "zerosLike", "(" + TENSOR_DESC + ")" + TENSOR_DESC);
                mv.dup();
                emitViewOfStackTop(
                        OpKind.valueOf(plan.opDetail()),
                        plan.resolvedAxes(),
                        args.subList(1, args.size()));
                emitTensor(target);
                mv.invokestatic(
                        BRIDGE,
                        "addIntoView",
                        "(" + TENSOR_DESC + TENSOR_DESC + TENSOR_DESC + ")" + TENSOR_DESC);
            }
            case OP_TAKE_ALONG -> {
                emitTensor(target);
                mv.loadConstant(plan.resolvedAxes()[0]);
                emitTensor(args.get(0));
                mv.invokestatic(
                        BRIDGE,
                        "takeAlong",
                        "(" + TENSOR_DESC + "I" + TENSOR_DESC + ")" + TENSOR_DESC);
            }
            case OP_PUT_ALONG -> {
                emitTensor(target);
                emitTensor(args.get(1));
                mv.invokevirtual(TENSOR, "shape", "()[I");
                mv.loadConstant(plan.resolvedAxes()[0]);
                emitTensor(args.get(0));
                mv.invokestatic(
                        BRIDGE,
                        "putAlong",
                        "(" + TENSOR_DESC + "[II" + TENSOR_DESC + ")" + TENSOR_DESC);
            }
            case OP_ZERO_TANGENT -> {
                emitter.emitBoxed(args.get(0));
                mv.invokestatic(BRIDGE, "zeroTangent", "(Ljava/lang/Object;)Ljava/lang/Object;");
            }
            case OP_RESHAPE_LIKE -> {
                emitTensor(target);
                emitTensor(args.get(0));
                mv.invokevirtual(TENSOR, "shape", "()[I");
                mv.invokevirtual(TENSOR, "reshape", "([I)" + TENSOR_DESC);
            }
            case OP_SUM_TO -> {
                emitTensor(target);
                emitTensor(args.get(0));
                mv.invokevirtual(TENSOR, "shape", "()[I");
                mv.invokestatic(BRIDGE, "sumTo", "(" + TENSOR_DESC + "[I)" + TENSOR_DESC);
            }
            // Contractions
            case OP_MATMUL -> {
                emitTensor(target);
                emitTensor(args.get(0));
                mv.invokevirtual(TENSOR, "matmul", "(" + TENSOR_DESC + ")" + TENSOR_DESC);
            }
            case OP_MATMUL_ACCUM -> {
                emitTensor(target);
                emitTensor(args.get(0));
                mv.ldc(plan.accumDtypeName());
                mv.invokestatic(
                        BRIDGE,
                        "matmulAccum",
                        "(" + TENSOR_DESC + TENSOR_DESC + "Ljava/lang/String;)" + TENSOR_DESC);
            }
            case OP_MATMUL_INDEXED -> {
                emitTensor(target);
                emitTensor(args.get(0));
                emitTensor(args.get(1));
                if (plan.accumDtypeName() != null) {
                    mv.ldc(plan.accumDtypeName());
                } else {
                    mv.aconst_null();
                }
                mv.invokestatic(
                        BRIDGE,
                        "matmulIndexed",
                        "("
                                + TENSOR_DESC
                                + TENSOR_DESC
                                + TENSOR_DESC
                                + "Ljava/lang/String;)"
                                + TENSOR_DESC);
            }
            case OP_MATMUL_MULTI -> JvmTensorO2Emitter.emitMatmulMulti(this, in, op, plan);
            case OP_MATMUL_MULTI_GET -> JvmTensorO2Emitter.emitMatmulMultiGet(this, in, op);
            case OP_DOT -> {
                emitTensor(target);
                emitTensor(args.get(0));
                mv.invokevirtual(TENSOR, "dot", "(" + TENSOR_DESC + ")" + TENSOR_DESC);
            }
            case OP_DOT_SCALAR -> {
                emitTensor(target);
                emitTensor(args.get(0));
                mv.invokevirtual(TENSOR, "dotScalar", "(" + TENSOR_DESC + ")Ljava/lang/Object;");
                unboxIfNeeded(in.meta().kind());
            }
            case OP_RMS_NORM, OP_RMS_NORM_DIV -> JvmTensorO2Emitter.emitRmsNorm(this, in, op, plan);
            case OP_LAYER_NORM -> JvmTensorO2Emitter.emitLayerNorm(this, in, op, plan);
            case OP_SOFTMAX -> JvmTensorO2Emitter.emitSoftmax(this, in, plan);
            case OP_ADD_RMS_NORM, OP_ADD_RMS_NORM_DIV ->
                    JvmTensorO2Emitter.emitAddRmsNorm(this, in, op, plan, false);
            case OP_ADD_RMS_NORM_PAIR, OP_ADD_RMS_NORM_DIV_PAIR ->
                    JvmTensorO2Emitter.emitAddRmsNorm(this, in, op, plan, true);
            case OP_ADD_LAYER_NORM ->
                    JvmTensorO2Emitter.emitAddLayerNorm(this, in, op, plan, false);
            case OP_ADD_LAYER_NORM_PAIR ->
                    JvmTensorO2Emitter.emitAddLayerNorm(this, in, op, plan, true);
            case OP_TENSOR_PAIR_GET -> JvmTensorO2Emitter.emitMatmulMultiGet(this, in, op);
            case OP_MATMUL_NT ->
                    JvmTensorO2Emitter.emitMatmulTransposed(this, in, op, plan, "matmulNT");
            case OP_MATMUL_TN ->
                    JvmTensorO2Emitter.emitMatmulTransposed(this, in, op, plan, "matmulTN");
            case OP_MATMUL_BIAS -> JvmTensorO2Emitter.emitMatmulBias(this, in, op, plan);
            case OP_MATMUL_SCALE -> JvmTensorO2Emitter.emitMatmulScale(this, in, op, plan);
            case OP_LOG_SOFTMAX -> JvmTensorO2Emitter.emitLogSoftmax(this, in, plan);
            case OP_FLASH_ATTENTION -> JvmTensorO2Emitter.emitFlashAttention(this, in, op, plan);
            case OP_HOIST_CONTIG_FLOAT -> JvmTensorOptEmitter.emitHoistContigFloat(this, in, plan);
            case OP_GET_HOISTED_FLOAT ->
                    JvmTensorOptEmitter.emitGetHoistedFloat(this, in, op, plan);
            // Builder methods
            case BUILDER_FILL -> {
                emitBuilder(target);
                emitter.emitBoxed(args.get(0));
                mv.invokevirtual(BUILDER, "fill", "(Ljava/lang/Object;)" + BUILDER_DESC);
            }
            case BUILDER_SET -> {
                emitBuilder(target);
                int nIdx = args.size() - 1;
                emitIntArray(args.subList(0, nIdx));
                emitter.emitBoxed(args.get(nIdx));
                mv.invokevirtual(BUILDER, "set", "([ILjava/lang/Object;)" + BUILDER_DESC);
            }
            case BUILDER_BUILD -> {
                emitBuilder(target);
                mv.invokevirtual(BUILDER, "build", "()" + TENSOR_DESC);
            }
            case BUILDER_SHAPE -> {
                emitBuilder(target);
                mv.invokevirtual(BUILDER, "shape", "()[I");
            }
        }
        mc.stackKind = in.meta().kind();
    }

    void emitTensorFusedKernel(HirExpr.TensorFusedKernel fk) {
        JvmTensorOptEmitter.emitTensorFusedKernel(this, fk);
    }

    void emitTensor(HirExpr expr) {
        emitter.emitBoxed(expr);
        emitter.ctx.mv.checkcast(TENSOR);
    }

    private void emitBuilder(HirExpr expr) {
        emitter.emitBoxed(expr);
        emitter.ctx.mv.checkcast(BUILDER);
    }

    private void emitIntArray(List<HirExpr> exprs) {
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

    void emitConstIntArray(int[] values) {
        JvmCodeWriter mv = emitter.ctx.mv;
        int len = values != null ? values.length : 0;
        mv.loadConstant(len);
        mv.newarray(TypeKind.INT);
        for (int i = 0; i < len; i++) {
            mv.dup();
            mv.loadConstant(i);
            mv.loadConstant(values[i]);
            mv.insn(Opcode.IASTORE);
        }
    }

    private void emitNullableConstIntArray(int[] values) {
        if (values == null) {
            emitter.ctx.mv.aconst_null();
        } else {
            emitConstIntArray(values);
        }
    }

    void emitObjectArray(List<HirExpr> exprs) {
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

    void emitTensorArray(List<HirExpr> exprs) {
        JvmCodeWriter mv = emitter.ctx.mv;
        mv.loadConstant(exprs.size());
        mv.anewarray(TENSOR);
        for (int i = 0; i < exprs.size(); i++) {
            mv.dup();
            mv.loadConstant(i);
            emitTensor(exprs.get(i));
            mv.aastore();
        }
    }

    private void boxIfNeeded(PrimitiveKind expected, PrimitiveKind produced) {
        if (!expected.isPrimitive()) {
            boxOn(emitter.ctx.mv, produced);
        }
    }

    private static String tensorArrayDescriptor(String dtypeName) {
        if (dtypeName == null) {
            return null;
        }
        return switch (dtypeName) {
            case "float" -> "[F";
            case "double" -> "[D";
            case "int" -> "[I";
            case "long" -> "[J";
            case "short" -> "[S";
            case "byte" -> "[B";
            case "bool" -> "[Z";
            case "float16" -> "[Lorg/babblelang/runtime/jvm/Float16;";
            case "bfloat16" -> "[Lorg/babblelang/runtime/jvm/BFloat16;";
            default -> null;
        };
    }

    private void unboxIfNeeded(PrimitiveKind expected) {
        if (expected.isPrimitive()) {
            unboxOn(emitter.ctx.mv, expected);
        }
    }

    /** Replaces the tensor on the stack by a view of it. */
    private void emitViewOfStackTop(OpKind kind, int[] axes, List<HirExpr> args) {
        JvmCodeWriter mv = emitter.ctx.mv;
        switch (kind) {
            case VIEW_SLICE -> {
                mv.loadConstant(axes[0]);
                emitter.emitAs(args.get(1), PrimitiveKind.INT);
                emitter.emitAs(args.get(2), PrimitiveKind.INT);
                if (args.size() >= 4) {
                    emitter.emitAs(args.get(3), PrimitiveKind.INT);
                } else {
                    mv.loadConstant(1);
                }
                mv.invokevirtual(TENSOR, "slice", "(IIII)" + TENSOR_DESC);
            }
            case VIEW_SLICE_MULTI -> {
                emitObjectArray(args);
                mv.invokevirtual(TENSOR, "sliceMulti", "([Ljava/lang/Object;)" + TENSOR_DESC);
            }
            case VIEW_SLICE_AXIS -> {
                if (axes != null && axes[0] >= 0) {
                    emitter.emitStmt(args.get(0));
                    mv.loadConstant(axes[0]);
                } else {
                    emitter.emitAs(args.get(0), PrimitiveKind.INT);
                }
                emitter.emitBoxed(args.get(1));
                mv.invokevirtual(TENSOR, "sliceRangeStrict", "(ILjava/lang/Object;)" + TENSOR_DESC);
            }
            case VIEW_INDEX -> {
                mv.loadConstant(axes[0]);
                emitter.emitAs(args.get(1), PrimitiveKind.INT);
                mv.invokevirtual(TENSOR, "index", "(II)" + TENSOR_DESC);
            }
            case VIEW_SELECT -> {
                if (axes != null && axes[0] >= 0) {
                    emitter.emitStmt(args.get(0));
                    mv.loadConstant(axes[0]);
                } else {
                    emitter.emitAs(args.get(0), PrimitiveKind.INT);
                }
                emitter.emitAs(args.get(1), PrimitiveKind.INT);
                mv.invokevirtual(TENSOR, "selectStrict", "(II)" + TENSOR_DESC);
            }
            case VIEW_UNFOLD -> {
                mv.loadConstant(axes[0]);
                emitter.emitAs(args.get(1), PrimitiveKind.INT);
                emitter.emitAs(args.get(2), PrimitiveKind.INT);
                mv.invokevirtual(TENSOR, "unfold", "(III)" + TENSOR_DESC);
            }
            default -> throw new IllegalStateException("Not a view: " + kind);
        }
    }
}
