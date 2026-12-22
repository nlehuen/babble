package org.babblelang.backend.jvm;

import static org.babblelang.backend.jvm.JvmPrimitives.*;

import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.util.List;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorCallPlan.OpKind;
import org.babblelang.ir.hir.HirExpr;

/**
 * JVM bytecode emission for structured {@link HirExpr.TensorOp} and {@link
 * HirExpr.TensorFusedKernel} nodes ({@code BIP033-I3}–{@code P5}).
 */
final class JvmTensorEmitter {
    private static final String TENSOR = "org/babblelang/runtime/tensor/Tensor";
    private static final String TENSOR_DESC = "L" + TENSOR + ";";
    private static final String BUILDER = "org/babblelang/runtime/tensor/TensorBuilder";
    private static final String BUILDER_DESC = "L" + BUILDER + ";";
    private static final String BRIDGE = "org/babblelang/runtime/tensor/TensorRuntimeBridge";
    private static final String TUPLE_DESC = "Lorg/babblelang/runtime/jvm/Tuple;";

    private final HirEmitter emitter;

    JvmTensorEmitter(HirEmitter emitter) {
        this.emitter = emitter;
    }

    void emitTensorOp(HirExpr.TensorOp op) {
        MethodEmitContext mc = emitter.ctx;
        JvmCodeWriter mv = mc.mv;
        TensorCallPlan plan = op.plan();
        mc.line(op.meta().line());

        switch (plan.kind()) {
            case FACTORY_ZEROS -> {
                mv.ldc(plan.dtypeName());
                emitIntArray(op.dims());
                mv.invokestatic(BRIDGE, "zeros", "(Ljava/lang/String;[I)" + TENSOR_DESC);
            }
            case FACTORY_ONES -> {
                mv.ldc(plan.dtypeName());
                emitIntArray(op.dims());
                mv.invokestatic(BRIDGE, "ones", "(Ljava/lang/String;[I)" + TENSOR_DESC);
            }
            case FACTORY_EYE -> {
                mv.ldc(plan.dtypeName());
                emitIntArray(op.dims());
                mv.invokestatic(BRIDGE, "eye", "(Ljava/lang/String;[I)" + TENSOR_DESC);
            }
            case FACTORY_FULL -> {
                mv.ldc(plan.dtypeName());
                emitter.emitBoxed(op.args().get(0));
                emitIntArray(op.dims());
                mv.invokestatic(
                        BRIDGE, "full", "(Ljava/lang/String;Ljava/lang/Object;[I)" + TENSOR_DESC);
            }
            case FACTORY_OF -> {
                mv.ldc(plan.dtypeName());
                emitIntArray(op.dims());
                emitObjectArray(op.args());
                mv.loadConstant(plan.nestedOf() ? 1 : 0);
                mv.invokestatic(
                        BRIDGE, "of", "(Ljava/lang/String;[I[Ljava/lang/Object;Z)" + TENSOR_DESC);
            }
            case FACTORY_ARANGE -> {
                if (op.args().size() == 1) {
                    mv.loadConstant(0);
                    emitter.emitAs(op.args().get(0), PrimitiveKind.INT);
                    mv.loadConstant(1);
                } else if (op.args().size() == 2) {
                    emitter.emitAs(op.args().get(0), PrimitiveKind.INT);
                    emitter.emitAs(op.args().get(1), PrimitiveKind.INT);
                    mv.loadConstant(1);
                } else {
                    emitter.emitAs(op.args().get(0), PrimitiveKind.INT);
                    emitter.emitAs(op.args().get(1), PrimitiveKind.INT);
                    emitter.emitAs(op.args().get(2), PrimitiveKind.INT);
                }
                mv.invokestatic(TENSOR, "arange", "(III)" + TENSOR_DESC);
            }
            case FACTORY_RAND -> {
                mv.ldc(plan.dtypeName());
                emitIntArray(op.dims());
                if (op.args().isEmpty()) {
                    mv.aconst_null();
                } else {
                    emitter.emitBoxed(op.args().get(0));
                }
                mv.invokestatic(
                        BRIDGE, "rand", "(Ljava/lang/String;[ILjava/lang/Object;)" + TENSOR_DESC);
            }
            case FACTORY_FROM_ARRAY, FACTORY_FROM_UNIQUE -> {
                mv.ldc(plan.dtypeName());
                emitter.emitBoxed(op.args().get(0));
                emitIntArray(op.dims());
                mv.loadConstant(plan.kind() == OpKind.FACTORY_FROM_UNIQUE ? 1 : 0);
                mv.invokestatic(
                        BRIDGE,
                        "fromArray",
                        "(Ljava/lang/String;Ljava/lang/Object;[IZ)" + TENSOR_DESC);
            }
            case FACTORY_FROM_MMAP -> {
                emitter.emitBoxed(op.args().get(0));
                emitter.emitAs(op.args().get(1), PrimitiveKind.LONG);
                emitter.emitBoxed(op.args().get(2));
                mv.ldc(plan.dtypeName());
                emitIntArray(op.dims());
                mv.invokestatic(
                        BRIDGE,
                        "fromMmap",
                        "(Ljava/lang/Object;JLjava/lang/Object;Ljava/lang/String;[I)"
                                + TENSOR_DESC);
            }
            case FACTORY_BUILDER -> {
                mv.ldc(plan.dtypeName());
                emitIntArray(op.dims());
                mv.invokestatic(BRIDGE, "builder", "(Ljava/lang/String;[I)" + BUILDER_DESC);
            }
            case FACTORY_CONCAT, FACTORY_STACK -> {
                mv.loadConstant(plan.resolvedAxes()[0]);
                emitTensorArray(op.args().subList(1, op.args().size()));
                mv.invokestatic(
                        TENSOR,
                        plan.kind() == OpKind.FACTORY_CONCAT ? "concat" : "stack",
                        "(I[" + TENSOR_DESC + ")" + TENSOR_DESC);
            }
            case FACTORY_WHERE -> {
                emitTensor(op.args().get(0));
                emitTensor(op.args().get(1));
                emitTensor(op.args().get(2));
                mv.invokestatic(
                        TENSOR,
                        "where",
                        "(" + TENSOR_DESC + TENSOR_DESC + TENSOR_DESC + ")" + TENSOR_DESC);
            }
            case FACTORY_EINSUM -> {
                mv.ldc(plan.opDetail());
                // Filter tensor operands (for einsum args[1..], for contract args[0..1])
                List<HirExpr> tensorArgs = new java.util.ArrayList<>();
                for (HirExpr a : op.args()) {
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
                emitTensor(op.target());
                mv.invokevirtual(TENSOR, "rank", "()I");
                boxIfNeeded(op.meta().kind(), PrimitiveKind.INT);
            }
            case META_SIZE -> {
                emitTensor(op.target());
                mv.invokevirtual(TENSOR, "size", "()J");
                boxIfNeeded(op.meta().kind(), PrimitiveKind.LONG);
            }
            case META_SHAPE -> {
                emitTensor(op.target());
                mv.invokevirtual(TENSOR, "shape", "()[I");
            }
            case META_DTYPE -> {
                emitTensor(op.target());
                mv.invokestatic(BRIDGE, "dtypeName", "(" + TENSOR_DESC + ")Ljava/lang/String;");
            }
            case META_IS_CONTIGUOUS -> {
                emitTensor(op.target());
                mv.invokevirtual(TENSOR, "isContiguous", "()Z");
                boxIfNeeded(op.meta().kind(), PrimitiveKind.BOOL);
            }
            case META_DIM -> {
                emitTensor(op.target());
                if (plan.resolvedAxes() != null && plan.resolvedAxes()[0] >= 0) {
                    mv.loadConstant(plan.resolvedAxes()[0]);
                } else {
                    emitter.emitAs(op.args().get(0), PrimitiveKind.INT);
                }
                mv.invokevirtual(TENSOR, "dim", "(I)I");
                boxIfNeeded(op.meta().kind(), PrimitiveKind.INT);
            }
            // Views
            case VIEW_RELABEL -> emitTensor(op.target());
            case VIEW_RESHAPE -> {
                emitTensor(op.target());
                emitIntArray(op.dims());
                mv.invokevirtual(TENSOR, "reshape", "([I)" + TENSOR_DESC);
            }
            case VIEW_FLATTEN -> {
                emitTensor(op.target());
                mv.loadConstant(plan.resolvedAxes()[0]);
                mv.loadConstant(plan.resolvedAxes()[1]);
                mv.invokevirtual(TENSOR, "flatten", "(II)" + TENSOR_DESC);
            }
            case VIEW_TRANSPOSE -> {
                emitTensor(op.target());
                mv.loadConstant(plan.resolvedAxes()[0]);
                mv.loadConstant(plan.resolvedAxes()[1]);
                mv.invokevirtual(TENSOR, "transpose", "(II)" + TENSOR_DESC);
            }
            case VIEW_PERMUTE -> {
                emitTensor(op.target());
                emitConstIntArray(plan.resolvedAxes());
                mv.invokevirtual(TENSOR, "permute", "([I)" + TENSOR_DESC);
            }
            case VIEW_UNSQUEEZE -> {
                emitTensor(op.target());
                mv.loadConstant(plan.resolvedAxes()[0]);
                mv.invokevirtual(TENSOR, "unsqueeze", "(I)" + TENSOR_DESC);
            }
            case VIEW_SQUEEZE -> {
                emitTensor(op.target());
                mv.loadConstant(plan.resolvedAxes()[0]);
                mv.invokevirtual(TENSOR, "squeeze", "(I)" + TENSOR_DESC);
            }
            case VIEW_BROADCAST -> {
                emitTensor(op.target());
                emitIntArray(op.dims());
                mv.invokevirtual(TENSOR, "broadcast", "([I)" + TENSOR_DESC);
            }
            case VIEW_SLICE -> {
                emitTensor(op.target());
                mv.loadConstant(plan.resolvedAxes()[0]);
                emitter.emitAs(op.args().get(1), PrimitiveKind.INT);
                emitter.emitAs(op.args().get(2), PrimitiveKind.INT);
                if (op.args().size() >= 4) {
                    emitter.emitAs(op.args().get(3), PrimitiveKind.INT);
                } else {
                    mv.loadConstant(1);
                }
                mv.invokevirtual(TENSOR, "slice", "(IIII)" + TENSOR_DESC);
            }
            case VIEW_INDEX -> {
                emitTensor(op.target());
                mv.loadConstant(plan.resolvedAxes()[0]);
                emitter.emitAs(op.args().get(1), PrimitiveKind.INT);
                mv.invokevirtual(TENSOR, "index", "(II)" + TENSOR_DESC);
            }
            case VIEW_UNFOLD -> {
                emitTensor(op.target());
                mv.loadConstant(plan.resolvedAxes()[0]);
                emitter.emitAs(op.args().get(1), PrimitiveKind.INT);
                emitter.emitAs(op.args().get(2), PrimitiveKind.INT);
                mv.invokevirtual(TENSOR, "unfold", "(III)" + TENSOR_DESC);
            }
            // Readout & updates
            case OP_GET -> {
                emitTensor(op.target());
                PrimitiveKind k = op.meta().kind();
                int arity = op.args().size();
                if ((arity == 1 || arity == 2)
                        && (k == PrimitiveKind.FLOAT
                                || k == PrimitiveKind.DOUBLE
                                || k == PrimitiveKind.INT
                                || k == PrimitiveKind.LONG)) {
                    for (int i = 0; i < arity; i++) {
                        emitter.emitAs(op.args().get(i), PrimitiveKind.INT);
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
                    emitIntArray(op.args());
                    mv.invokevirtual(TENSOR, "get", "([I)Ljava/lang/Object;");
                    unboxIfNeeded(k);
                }
            }
            case OP_ITEM -> {
                emitTensor(op.target());
                mv.invokevirtual(TENSOR, "item", "()Ljava/lang/Object;");
                unboxIfNeeded(op.meta().kind());
            }
            case OP_CONTIGUOUS -> {
                emitTensor(op.target());
                mv.invokevirtual(TENSOR, "contiguous", "()" + TENSOR_DESC);
            }
            case OP_REPEAT_INTERLEAVE -> {
                emitTensor(op.target());
                mv.loadConstant(plan.resolvedAxes()[0]);
                emitter.emitAs(op.args().get(1), PrimitiveKind.INT);
                mv.invokevirtual(TENSOR, "repeatInterleave", "(II)" + TENSOR_DESC);
            }
            case OP_SLICE_UPDATE -> {
                emitTensor(op.target());
                mv.loadConstant(plan.resolvedAxes()[0]);
                emitter.emitAs(op.args().get(1), PrimitiveKind.INT);
                emitTensor(op.args().get(2));
                mv.invokevirtual(
                        TENSOR,
                        op.reuseFirstUnique() ? "sliceUpdateReuse" : "sliceUpdate",
                        "(II" + TENSOR_DESC + ")" + TENSOR_DESC);
            }
            case OP_WITH_DIMS -> {
                emitTensor(op.target());
                emitter.emitBoxed(op.args().get(0));
                mv.invokestatic(
                        BRIDGE,
                        "withDims",
                        "(" + TENSOR_DESC + "Ljava/lang/Object;)Ljava/lang/Object;");
                unboxIfNeeded(op.meta().kind());
            }
            // Math & comparisons
            case OP_UNARY -> {
                emitTensor(op.target());
                mv.ldc(plan.opDetail());
                mv.loadConstant(op.reuseFirstUnique() ? 1 : 0);
                mv.invokestatic(
                        BRIDGE, "unary", "(" + TENSOR_DESC + "Ljava/lang/String;Z)" + TENSOR_DESC);
            }
            case OP_BINARY -> {
                if (plan.scalarOnLeft()) {
                    emitTensor(op.args().get(0));
                    emitter.emitBoxed(op.target());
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
                    emitTensor(op.target());
                    emitter.emitBoxed(op.args().get(0));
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
                    emitTensor(op.target());
                    emitTensor(op.args().get(0));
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
                emitTensor(op.target());
                emitter.emitAs(op.args().get(0), PrimitiveKind.DOUBLE);
                emitter.emitAs(op.args().get(1), PrimitiveKind.DOUBLE);
                mv.invokevirtual(TENSOR, "clamp", "(DD)" + TENSOR_DESC);
            }
            case OP_CAST -> {
                emitTensor(op.target());
                mv.ldc(plan.dtypeName());
                mv.invokestatic(
                        BRIDGE, "cast", "(" + TENSOR_DESC + "Ljava/lang/String;)" + TENSOR_DESC);
            }
            // Reductions & selection
            case OP_REDUCE -> {
                emitTensor(op.target());
                mv.ldc(plan.opDetail());
                emitConstIntArray(plan.resolvedAxes());
                mv.loadConstant(plan.keepDims() ? 1 : 0);
                mv.invokestatic(
                        BRIDGE,
                        "reduce",
                        "(" + TENSOR_DESC + "Ljava/lang/String;[IZ)" + TENSOR_DESC);
            }
            case OP_TOPK -> {
                emitTensor(op.target());
                mv.loadConstant(plan.resolvedAxes()[0]);
                emitter.emitAs(op.args().get(1), PrimitiveKind.INT);
                mv.invokevirtual(TENSOR, "topk", "(II)" + TUPLE_DESC);
            }
            case OP_GATHER -> {
                emitTensor(op.target());
                mv.loadConstant(plan.resolvedAxes()[0]);
                emitTensor(op.args().get(1));
                mv.invokevirtual(TENSOR, "gather", "(I" + TENSOR_DESC + ")" + TENSOR_DESC);
            }
            // Contractions
            case OP_MATMUL -> {
                emitTensor(op.target());
                emitTensor(op.args().get(0));
                mv.invokevirtual(TENSOR, "matmul", "(" + TENSOR_DESC + ")" + TENSOR_DESC);
            }
            case OP_MATMUL_ACCUM -> {
                emitTensor(op.target());
                emitTensor(op.args().get(0));
                mv.ldc(plan.accumDtypeName());
                mv.invokestatic(
                        BRIDGE,
                        "matmulAccum",
                        "(" + TENSOR_DESC + TENSOR_DESC + "Ljava/lang/String;)" + TENSOR_DESC);
            }
            case OP_MATMUL_MULTI -> {
                emitTensorArray(op.args());
                emitTensor(op.target());
                if (plan.accumDtypeName() != null) {
                    mv.ldc(plan.accumDtypeName());
                } else {
                    mv.aconst_null();
                }
                mv.invokestatic(
                        BRIDGE,
                        "matmulMulti",
                        "([" + TENSOR_DESC + TENSOR_DESC + "Ljava/lang/String;)[" + TENSOR_DESC);
            }
            case OP_MATMUL_MULTI_GET -> {
                emitter.emitBoxed(op.target());
                mv.checkcast("[" + TENSOR_DESC);
                emitter.emitAs(op.args().get(0), PrimitiveKind.INT);
                mv.insn(Opcode.AALOAD);
            }
            case OP_DOT -> {
                emitTensor(op.target());
                emitTensor(op.args().get(0));
                mv.invokevirtual(TENSOR, "dot", "(" + TENSOR_DESC + ")" + TENSOR_DESC);
            }
            case OP_DOT_SCALAR -> {
                emitTensor(op.target());
                emitTensor(op.args().get(0));
                mv.invokevirtual(TENSOR, "dotScalar", "(" + TENSOR_DESC + ")Ljava/lang/Object;");
                unboxIfNeeded(op.meta().kind());
            }
            case OP_RMS_NORM, OP_RMS_NORM_DIV -> {
                emitTensor(op.target());
                emitNullableTensor(op.args().get(0));
                emitter.emitAs(op.args().get(1), PrimitiveKind.DOUBLE);
                emitConstIntArray(plan.resolvedAxes());
                mv.loadConstant(plan.keepDims() ? 1 : 0);
                mv.loadConstant("addsOne".equals(plan.opDetail()) ? 1 : 0);
                mv.loadConstant(plan.kind() == OpKind.OP_RMS_NORM_DIV ? 1 : 0);
                mv.invokestatic(
                        BRIDGE,
                        "rmsNorm",
                        "(" + TENSOR_DESC + TENSOR_DESC + "D[IZZZ)" + TENSOR_DESC);
            }
            case OP_LAYER_NORM -> {
                emitTensor(op.target());
                emitNullableTensor(op.args().get(0));
                emitNullableTensor(op.args().get(1));
                emitter.emitAs(op.args().get(2), PrimitiveKind.DOUBLE);
                emitConstIntArray(plan.resolvedAxes());
                mv.loadConstant(plan.keepDims() ? 1 : 0);
                mv.loadConstant("div".equals(plan.opDetail()) ? 1 : 0);
                mv.invokestatic(
                        BRIDGE,
                        "layerNorm",
                        "(" + TENSOR_DESC + TENSOR_DESC + TENSOR_DESC + "D[IZZ)" + TENSOR_DESC);
            }
            case OP_SOFTMAX -> {
                emitTensor(op.target());
                emitConstIntArray(plan.resolvedAxes());
                mv.loadConstant(plan.keepDims() ? 1 : 0);
                mv.invokestatic(BRIDGE, "softmax", "(" + TENSOR_DESC + "[IZ)" + TENSOR_DESC);
            }
            case OP_HOIST_CONTIG_FLOAT -> {
                emitTensor(op.target());
                int rank =
                        plan.resolvedAxes() != null && plan.resolvedAxes().length > 0
                                ? plan.resolvedAxes()[0]
                                : 1;
                mv.loadConstant(rank);
                mv.invokestatic(BRIDGE, "hoistContigFloat", "(" + TENSOR_DESC + "I)[F");
            }
            case OP_GET_HOISTED_FLOAT -> emitGetHoistedFloat(op, plan);
            // Builder methods
            case BUILDER_FILL -> {
                emitBuilder(op.target());
                emitter.emitBoxed(op.args().get(0));
                mv.invokevirtual(BUILDER, "fill", "(Ljava/lang/Object;)" + BUILDER_DESC);
            }
            case BUILDER_SET -> {
                emitBuilder(op.target());
                int nIdx = op.args().size() - 1;
                emitIntArray(op.args().subList(0, nIdx));
                emitter.emitBoxed(op.args().get(nIdx));
                mv.invokevirtual(BUILDER, "set", "([ILjava/lang/Object;)" + BUILDER_DESC);
            }
            case BUILDER_BUILD -> {
                emitBuilder(op.target());
                mv.invokevirtual(BUILDER, "build", "()" + TENSOR_DESC);
            }
            case BUILDER_SHAPE -> {
                emitBuilder(op.target());
                mv.invokevirtual(BUILDER, "shape", "()[I");
            }
        }
        mc.stackKind = op.meta().kind();
    }

    void emitTensorFusedKernel(HirExpr.TensorFusedKernel fk) {
        MethodEmitContext mc = emitter.ctx;
        JvmCodeWriter mv = mc.mv;
        mc.line(fk.meta().line());
        int nSteps = fk.steps().size();
        mv.ldc(fk.dtypeName());

        // String[] ops
        mv.loadConstant(nSteps);
        mv.anewarray("java/lang/String");
        for (int i = 0; i < nSteps; i++) {
            mv.dup();
            mv.loadConstant(i);
            mv.ldc(fk.steps().get(i).op());
            mv.aastore();
        }
        // int[] leftRefs
        int[] lefts = new int[nSteps];
        int[] rights = new int[nSteps];
        for (int i = 0; i < nSteps; i++) {
            lefts[i] = fk.steps().get(i).leftRef();
            rights[i] = fk.steps().get(i).rightRef();
        }
        emitConstIntArray(lefts);
        emitConstIntArray(rights);
        // boolean[] isUnary
        mv.loadConstant(nSteps);
        mv.newarray(TypeKind.BOOLEAN);
        for (int i = 0; i < nSteps; i++) {
            mv.dup();
            mv.loadConstant(i);
            mv.loadConstant(fk.steps().get(i).isUnary() ? 1 : 0);
            mv.bastore();
        }
        emitObjectArray(fk.inputs());
        mv.loadConstant(fk.reuseFirstUnique() ? 1 : 0);
        mv.invokestatic(
                BRIDGE,
                "evalFusedKernel",
                "(Ljava/lang/String;[Ljava/lang/String;[I[I[Z[Ljava/lang/Object;Z)" + TENSOR_DESC);
        mc.stackKind = PrimitiveKind.NONE;
    }

    private void emitGetHoistedFloat(HirExpr.TensorOp op, TensorCallPlan plan) {
        MethodEmitContext mc = emitter.ctx;
        JvmCodeWriter mv = mc.mv;
        int arity =
                plan.resolvedAxes() != null && plan.resolvedAxes().length > 0
                        ? plan.resolvedAxes()[0]
                        : 1;
        int inBoundsMask =
                plan.resolvedAxes() != null && plan.resolvedAxes().length > 1
                        ? plan.resolvedAxes()[1]
                        : 0;

        int arrSlot = mc.acquireTemp(PrimitiveKind.NONE);
        if (arity == 2) {
            int rSlot = mc.acquireTemp(PrimitiveKind.INT);
            int cSlot = mc.acquireTemp(PrimitiveKind.INT);
            int dim1Slot = mc.acquireTemp(PrimitiveKind.INT);
            try {
                emitter.emitBoxed(op.target());
                mv.checkcast("[F");
                mv.astore(arrSlot);
                HirExpr rowExpr = op.args().get(1);
                HirExpr colExpr = op.args().get(2);
                HirExpr dim0Expr = op.args().get(3);
                HirExpr dim1Expr = op.args().get(4);
                emitter.emitAs(rowExpr, PrimitiveKind.INT);
                mv.istore(rSlot);
                emitter.emitAs(colExpr, PrimitiveKind.INT);
                mv.istore(cSlot);

                JvmLabel coldPath = new JvmLabel();
                JvmLabel done = new JvmLabel();
                mv.aload(arrSlot);
                mv.ifnull(coldPath);

                boolean inBounds0 = (inBoundsMask & 1) != 0 || isConstBounded(rowExpr, dim0Expr);
                boolean nonNeg0 = inBounds0 || isNonNegative(rowExpr);
                if (!inBounds0) {
                    if (!nonNeg0) {
                        mv.iload(rSlot);
                        mv.branch(Opcode.IFLT, coldPath);
                    }
                    mv.iload(rSlot);
                    emitter.emitAs(dim0Expr, PrimitiveKind.INT);
                    mv.if_icmpge(coldPath);
                }

                emitter.emitAs(dim1Expr, PrimitiveKind.INT);
                mv.istore(dim1Slot);

                boolean inBounds1 = (inBoundsMask & 2) != 0 || isConstBounded(colExpr, dim1Expr);
                boolean nonNeg1 = inBounds1 || isNonNegative(colExpr);
                if (!inBounds1) {
                    if (!nonNeg1) {
                        mv.iload(cSlot);
                        mv.branch(Opcode.IFLT, coldPath);
                    }
                    mv.iload(cSlot);
                    mv.iload(dim1Slot);
                    mv.if_icmpge(coldPath);
                }

                mv.aload(arrSlot);
                mv.iload(rSlot);
                mv.iload(dim1Slot);
                mv.insn(Opcode.IMUL);
                mv.iload(cSlot);
                mv.insn(Opcode.IADD);
                mv.insn(Opcode.FALOAD);
                mv.goto_(done);

                mv.labelBinding(coldPath);
                emitTensor(op.args().get(0));
                mv.iload(rSlot);
                mv.iload(cSlot);
                mv.invokevirtual(TENSOR, "getFloat2D", "(II)F");

                mv.labelBinding(done);
            } finally {
                mc.releaseTemp(dim1Slot, PrimitiveKind.INT);
                mc.releaseTemp(cSlot, PrimitiveKind.INT);
                mc.releaseTemp(rSlot, PrimitiveKind.INT);
                mc.releaseTemp(arrSlot, PrimitiveKind.NONE);
            }
        } else {
            int idxSlot = mc.acquireTemp(PrimitiveKind.INT);
            try {
                emitter.emitBoxed(op.target());
                mv.checkcast("[F");
                mv.astore(arrSlot);
                HirExpr idxExpr = op.args().get(1);
                HirExpr dim0Expr = op.args().get(2);
                emitter.emitAs(idxExpr, PrimitiveKind.INT);
                mv.istore(idxSlot);

                JvmLabel coldPath = new JvmLabel();
                JvmLabel done = new JvmLabel();
                mv.aload(arrSlot);
                mv.ifnull(coldPath);

                boolean inBounds0 = (inBoundsMask & 1) != 0 || isConstBounded(idxExpr, dim0Expr);
                boolean nonNeg0 = inBounds0 || isNonNegative(idxExpr);
                if (!inBounds0) {
                    if (!nonNeg0) {
                        mv.iload(idxSlot);
                        mv.branch(Opcode.IFLT, coldPath);
                    }
                    mv.iload(idxSlot);
                    emitter.emitAs(dim0Expr, PrimitiveKind.INT);
                    mv.if_icmpge(coldPath);
                }

                mv.aload(arrSlot);
                mv.iload(idxSlot);
                mv.insn(Opcode.FALOAD);
                mv.goto_(done);

                mv.labelBinding(coldPath);
                emitTensor(op.args().get(0));
                mv.iload(idxSlot);
                mv.invokevirtual(TENSOR, "getFloat1D", "(I)F");

                mv.labelBinding(done);
            } finally {
                mc.releaseTemp(idxSlot, PrimitiveKind.INT);
                mc.releaseTemp(arrSlot, PrimitiveKind.NONE);
            }
        }
    }

    private boolean isNonNegative(HirExpr expr) {
        return emitter.controlOps.loops.isStaticallyNonNegative(expr);
    }

    private static boolean isConstBounded(HirExpr idxExpr, HirExpr dimExpr) {
        if (dimExpr instanceof HirExpr.Const c && c.value() instanceof Number n) {
            var bounds = idxExpr.meta().bounds();
            return bounds != null && bounds.isNonNegative() && bounds.max() < n.longValue();
        }
        return false;
    }

    private void emitTensor(HirExpr expr) {
        emitter.emitBoxed(expr);
        emitter.ctx.mv.checkcast(TENSOR);
    }

    private void emitNullableTensor(HirExpr expr) {
        if (expr == null || (expr instanceof HirExpr.Const c && c.value() == null)) {
            emitter.ctx.mv.aconst_null();
        } else {
            emitTensor(expr);
        }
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

    private void emitConstIntArray(int[] values) {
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

    private void emitObjectArray(List<HirExpr> exprs) {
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

    private void emitTensorArray(List<HirExpr> exprs) {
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

    private void unboxIfNeeded(PrimitiveKind expected) {
        if (expected.isPrimitive()) {
            unboxOn(emitter.ctx.mv, expected);
        }
    }
}
