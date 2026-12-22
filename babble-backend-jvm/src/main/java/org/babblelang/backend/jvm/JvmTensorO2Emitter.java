package org.babblelang.backend.jvm;

import java.lang.classfile.Opcode;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorCallPlan.OpKind;
import org.babblelang.ir.hir.HirExpr;

/**
 * JVM bytecode emission for {@code -O2}-only optimizer-synthesized tensor nodes ({@code
 * OP_MATMUL_MULTI}, {@code OP_MATMUL_MULTI_GET}, {@code OP_RMS_NORM}, {@code OP_RMS_NORM_DIV},
 * {@code OP_LAYER_NORM}, {@code OP_SOFTMAX}; {@code BIP076-I3}).
 */
final class JvmTensorO2Emitter {
    private JvmTensorO2Emitter() {}

    static void emitMatmulMulti(JvmTensorEmitter base, HirExpr.TensorOp op, TensorCallPlan plan) {
        JvmCodeWriter mv = base.emitter().ctx.mv;
        base.emitTensorArray(op.args());
        base.emitTensor(op.target());
        if (plan.accumDtypeName() != null) {
            mv.ldc(plan.accumDtypeName());
        } else {
            mv.aconst_null();
        }
        mv.invokestatic(
                JvmTensorEmitter.BRIDGE,
                "matmulMulti",
                "(["
                        + JvmTensorEmitter.TENSOR_DESC
                        + JvmTensorEmitter.TENSOR_DESC
                        + "Ljava/lang/String;)["
                        + JvmTensorEmitter.TENSOR_DESC);
    }

    static void emitMatmulMultiGet(JvmTensorEmitter base, HirExpr.TensorOp op) {
        HirEmitter emitter = base.emitter();
        JvmCodeWriter mv = emitter.ctx.mv;
        emitter.emitBoxed(op.target());
        mv.checkcast("[" + JvmTensorEmitter.TENSOR_DESC);
        emitter.emitAs(op.args().get(0), PrimitiveKind.INT);
        mv.insn(Opcode.AALOAD);
    }

    static void emitRmsNorm(JvmTensorEmitter base, HirExpr.TensorOp op, TensorCallPlan plan) {
        HirEmitter emitter = base.emitter();
        JvmCodeWriter mv = emitter.ctx.mv;
        base.emitTensor(op.target());
        emitNullableTensor(base, op.args().get(0));
        emitter.emitAs(op.args().get(1), PrimitiveKind.DOUBLE);
        base.emitConstIntArray(plan.resolvedAxes());
        mv.loadConstant(plan.keepDims() ? 1 : 0);
        mv.loadConstant("addsOne".equals(plan.opDetail()) ? 1 : 0);
        mv.loadConstant(plan.kind() == OpKind.OP_RMS_NORM_DIV ? 1 : 0);
        mv.invokestatic(
                JvmTensorEmitter.BRIDGE,
                "rmsNorm",
                "("
                        + JvmTensorEmitter.TENSOR_DESC
                        + JvmTensorEmitter.TENSOR_DESC
                        + "D[IZZZ)"
                        + JvmTensorEmitter.TENSOR_DESC);
    }

    static void emitLayerNorm(JvmTensorEmitter base, HirExpr.TensorOp op, TensorCallPlan plan) {
        HirEmitter emitter = base.emitter();
        JvmCodeWriter mv = emitter.ctx.mv;
        base.emitTensor(op.target());
        emitNullableTensor(base, op.args().get(0));
        emitNullableTensor(base, op.args().get(1));
        emitter.emitAs(op.args().get(2), PrimitiveKind.DOUBLE);
        base.emitConstIntArray(plan.resolvedAxes());
        mv.loadConstant(plan.keepDims() ? 1 : 0);
        mv.loadConstant("div".equals(plan.opDetail()) ? 1 : 0);
        mv.invokestatic(
                JvmTensorEmitter.BRIDGE,
                "layerNorm",
                "("
                        + JvmTensorEmitter.TENSOR_DESC
                        + JvmTensorEmitter.TENSOR_DESC
                        + JvmTensorEmitter.TENSOR_DESC
                        + "D[IZZ)"
                        + JvmTensorEmitter.TENSOR_DESC);
    }

    static void emitSoftmax(JvmTensorEmitter base, HirExpr.TensorOp op, TensorCallPlan plan) {
        JvmCodeWriter mv = base.emitter().ctx.mv;
        base.emitTensor(op.target());
        base.emitConstIntArray(plan.resolvedAxes());
        mv.loadConstant(plan.keepDims() ? 1 : 0);
        mv.invokestatic(
                JvmTensorEmitter.BRIDGE,
                "softmax",
                "(" + JvmTensorEmitter.TENSOR_DESC + "[IZ)" + JvmTensorEmitter.TENSOR_DESC);
    }

    private static void emitNullableTensor(JvmTensorEmitter base, HirExpr expr) {
        if (expr == null || (expr instanceof HirExpr.Const c && c.value() == null)) {
            base.emitter().ctx.mv.aconst_null();
        } else {
            base.emitTensor(expr);
        }
    }
}
