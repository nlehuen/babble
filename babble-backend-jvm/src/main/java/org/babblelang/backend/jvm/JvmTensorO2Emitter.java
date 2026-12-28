package org.babblelang.backend.jvm;

import java.lang.classfile.Opcode;
import java.util.List;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorCallPlan.OpKind;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirIntrinsic;

/**
 * JVM bytecode emission for {@code -O2}-only optimizer-synthesized tensor nodes ({@code
 * OP_MATMUL_MULTI}, {@code OP_MATMUL_MULTI_GET}, {@code OP_RMS_NORM}, {@code OP_RMS_NORM_DIV},
 * {@code OP_LAYER_NORM}, {@code OP_SOFTMAX}; {@code BIP076-I3}).
 */
final class JvmTensorO2Emitter {
    private JvmTensorO2Emitter() {}

    static void emitMatmulMulti(
            JvmTensorEmitter base,
            HirExpr.Intrinsic in,
            HirIntrinsic.TensorOp op,
            TensorCallPlan plan) {
        JvmCodeWriter mv = base.emitter().ctx.mv;
        List<HirExpr> allArgs = op.callArgs(in.args());
        boolean hasBiases = "biases".equals(plan.opDetail());
        if (hasBiases) {
            int k = allArgs.size() / 2;
            base.emitTensorArray(allArgs.subList(0, k));
            base.emitTensor(in.receiver());
            emitNullableTensorArray(base, allArgs.subList(k, allArgs.size()));
            if (plan.accumDtypeName() != null) {
                mv.ldc(plan.accumDtypeName());
            } else {
                mv.aconst_null();
            }
            mv.invokestatic(
                    JvmTensorEmitter.BRIDGE,
                    "matmulMultiBias",
                    "(["
                            + JvmTensorEmitter.TENSOR_DESC
                            + JvmTensorEmitter.TENSOR_DESC
                            + "["
                            + JvmTensorEmitter.TENSOR_DESC
                            + "Ljava/lang/String;)["
                            + JvmTensorEmitter.TENSOR_DESC);
            return;
        }
        base.emitTensorArray(allArgs);
        base.emitTensor(in.receiver());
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

    private static void emitNullableTensorArray(JvmTensorEmitter base, List<HirExpr> exprs) {
        JvmCodeWriter mv = base.emitter().ctx.mv;
        ConstantPool.pushInt(mv, exprs.size());
        mv.anewarray(JvmTensorEmitter.TENSOR);
        for (int i = 0; i < exprs.size(); i++) {
            mv.dup();
            ConstantPool.pushInt(mv, i);
            emitNullableTensor(base, exprs.get(i));
            mv.aastore();
        }
    }

    static void emitMatmulMultiGet(
            JvmTensorEmitter base, HirExpr.Intrinsic in, HirIntrinsic.TensorOp op) {
        HirEmitter emitter = base.emitter();
        JvmCodeWriter mv = emitter.ctx.mv;
        emitter.emitBoxed(in.receiver());
        mv.checkcast("[" + JvmTensorEmitter.TENSOR_DESC);
        emitter.emitAs(op.callArgs(in.args()).get(0), PrimitiveKind.INT);
        mv.insn(Opcode.AALOAD);
    }

    static void emitRmsNorm(
            JvmTensorEmitter base,
            HirExpr.Intrinsic in,
            HirIntrinsic.TensorOp op,
            TensorCallPlan plan) {
        HirEmitter emitter = base.emitter();
        JvmCodeWriter mv = emitter.ctx.mv;
        List<HirExpr> args = op.callArgs(in.args());
        base.emitTensor(in.receiver());
        emitNullableTensor(base, args.get(0));
        emitter.emitAs(args.get(1), PrimitiveKind.DOUBLE);
        base.emitConstIntArray(plan.resolvedAxes());
        emitBool(mv, plan.keepDims());
        emitBool(mv, "addsOne".equals(plan.opDetail()));
        emitBool(mv, plan.kind() == OpKind.OP_RMS_NORM_DIV);
        mv.invokestatic(
                JvmTensorEmitter.BRIDGE,
                "rmsNorm",
                "("
                        + JvmTensorEmitter.TENSOR_DESC
                        + JvmTensorEmitter.TENSOR_DESC
                        + "D[IZZZ)"
                        + JvmTensorEmitter.TENSOR_DESC);
    }

    static void emitLayerNorm(
            JvmTensorEmitter base,
            HirExpr.Intrinsic in,
            HirIntrinsic.TensorOp op,
            TensorCallPlan plan) {
        HirEmitter emitter = base.emitter();
        JvmCodeWriter mv = emitter.ctx.mv;
        List<HirExpr> args = op.callArgs(in.args());
        base.emitTensor(in.receiver());
        emitNullableTensor(base, args.get(0));
        emitNullableTensor(base, args.get(1));
        emitter.emitAs(args.get(2), PrimitiveKind.DOUBLE);
        base.emitConstIntArray(plan.resolvedAxes());
        emitBool(mv, plan.keepDims());
        emitBool(mv, "div".equals(plan.opDetail()));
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

    static void emitSoftmax(JvmTensorEmitter base, HirExpr.Intrinsic in, TensorCallPlan plan) {
        JvmCodeWriter mv = base.emitter().ctx.mv;
        base.emitTensor(in.receiver());
        base.emitConstIntArray(plan.resolvedAxes());
        emitBool(mv, plan.keepDims());
        mv.invokestatic(
                JvmTensorEmitter.BRIDGE,
                "softmax",
                "(" + JvmTensorEmitter.TENSOR_DESC + "[IZ)" + JvmTensorEmitter.TENSOR_DESC);
    }

    static void emitAddRmsNorm(
            JvmTensorEmitter base,
            HirExpr.Intrinsic in,
            HirIntrinsic.TensorOp op,
            TensorCallPlan plan,
            boolean pair) {
        HirEmitter emitter = base.emitter();
        JvmCodeWriter mv = emitter.ctx.mv;
        List<HirExpr> args = op.callArgs(in.args());
        base.emitTensor(in.receiver());
        base.emitTensor(args.get(0));
        emitNullableTensor(base, args.get(1));
        emitter.emitAs(args.get(2), PrimitiveKind.DOUBLE);
        base.emitConstIntArray(plan.resolvedAxes());
        emitBool(mv, plan.keepDims());
        emitBool(mv, TensorCallPlan.hasDetailFlag(plan.opDetail(), "addsOne"));
        boolean divMode =
                plan.kind() == OpKind.OP_ADD_RMS_NORM_DIV
                        || plan.kind() == OpKind.OP_ADD_RMS_NORM_DIV_PAIR;
        emitBool(mv, divMode);
        emitBool(mv, op.reuseFirstUnique());
        if (pair) {
            emitBool(mv, TensorCallPlan.hasDetailFlag(plan.opDetail(), "reuseB"));
            mv.invokestatic(
                    JvmTensorEmitter.BRIDGE,
                    "addRmsNormPair",
                    "("
                            + JvmTensorEmitter.TENSOR_DESC
                            + JvmTensorEmitter.TENSOR_DESC
                            + JvmTensorEmitter.TENSOR_DESC
                            + "D[IZZZZZ)["
                            + JvmTensorEmitter.TENSOR_DESC);
        } else {
            mv.invokestatic(
                    JvmTensorEmitter.BRIDGE,
                    "addRmsNorm",
                    "("
                            + JvmTensorEmitter.TENSOR_DESC
                            + JvmTensorEmitter.TENSOR_DESC
                            + JvmTensorEmitter.TENSOR_DESC
                            + "D[IZZZZ)"
                            + JvmTensorEmitter.TENSOR_DESC);
        }
    }

    static void emitAddLayerNorm(
            JvmTensorEmitter base,
            HirExpr.Intrinsic in,
            HirIntrinsic.TensorOp op,
            TensorCallPlan plan,
            boolean pair) {
        HirEmitter emitter = base.emitter();
        JvmCodeWriter mv = emitter.ctx.mv;
        List<HirExpr> args = op.callArgs(in.args());
        base.emitTensor(in.receiver());
        base.emitTensor(args.get(0));
        emitNullableTensor(base, args.get(1));
        emitNullableTensor(base, args.get(2));
        emitter.emitAs(args.get(3), PrimitiveKind.DOUBLE);
        base.emitConstIntArray(plan.resolvedAxes());
        emitBool(mv, plan.keepDims());
        emitBool(mv, "div".equals(plan.opDetail()));
        emitBool(mv, op.reuseFirstUnique());
        String retDesc = pair ? ("[" + JvmTensorEmitter.TENSOR_DESC) : JvmTensorEmitter.TENSOR_DESC;
        mv.invokestatic(
                JvmTensorEmitter.BRIDGE,
                pair ? "addLayerNormPair" : "addLayerNorm",
                "("
                        + JvmTensorEmitter.TENSOR_DESC
                        + JvmTensorEmitter.TENSOR_DESC
                        + JvmTensorEmitter.TENSOR_DESC
                        + JvmTensorEmitter.TENSOR_DESC
                        + "D[IZZZ)"
                        + retDesc);
    }

    static void emitMatmulTransposed(
            JvmTensorEmitter base,
            HirExpr.Intrinsic in,
            HirIntrinsic.TensorOp op,
            TensorCallPlan plan,
            String method) {
        JvmCodeWriter mv = base.emitter().ctx.mv;
        base.emitTensor(in.receiver());
        base.emitTensor(op.callArgs(in.args()).get(0));
        emitNullableString(mv, plan.accumDtypeName());
        mv.invokestatic(
                JvmTensorEmitter.BRIDGE,
                method,
                "("
                        + JvmTensorEmitter.TENSOR_DESC
                        + JvmTensorEmitter.TENSOR_DESC
                        + "Ljava/lang/String;)"
                        + JvmTensorEmitter.TENSOR_DESC);
    }

    static void emitMatmulBias(
            JvmTensorEmitter base,
            HirExpr.Intrinsic in,
            HirIntrinsic.TensorOp op,
            TensorCallPlan plan) {
        JvmCodeWriter mv = base.emitter().ctx.mv;
        List<HirExpr> args = op.callArgs(in.args());
        base.emitTensor(in.receiver());
        base.emitTensor(args.get(0));
        base.emitTensor(args.get(1));
        emitNullableString(mv, plan.accumDtypeName());
        mv.invokestatic(
                JvmTensorEmitter.BRIDGE,
                "matmulBias",
                "("
                        + JvmTensorEmitter.TENSOR_DESC
                        + JvmTensorEmitter.TENSOR_DESC
                        + JvmTensorEmitter.TENSOR_DESC
                        + "Ljava/lang/String;)"
                        + JvmTensorEmitter.TENSOR_DESC);
    }

    static void emitMatmulScale(
            JvmTensorEmitter base,
            HirExpr.Intrinsic in,
            HirIntrinsic.TensorOp op,
            TensorCallPlan plan) {
        HirEmitter emitter = base.emitter();
        JvmCodeWriter mv = emitter.ctx.mv;
        List<HirExpr> args = op.callArgs(in.args());
        base.emitTensor(in.receiver());
        base.emitTensor(args.get(0));
        emitter.emitBoxed(args.get(1));
        emitNullableString(mv, plan.accumDtypeName());
        mv.invokestatic(
                JvmTensorEmitter.BRIDGE,
                "matmulScale",
                "("
                        + JvmTensorEmitter.TENSOR_DESC
                        + JvmTensorEmitter.TENSOR_DESC
                        + "Ljava/lang/Object;Ljava/lang/String;)"
                        + JvmTensorEmitter.TENSOR_DESC);
    }

    static void emitLogSoftmax(JvmTensorEmitter base, HirExpr.Intrinsic in, TensorCallPlan plan) {
        JvmCodeWriter mv = base.emitter().ctx.mv;
        base.emitTensor(in.receiver());
        base.emitConstIntArray(plan.resolvedAxes());
        emitBool(mv, plan.keepDims());
        emitBool(mv, "logOfSoftmax".equals(plan.opDetail()));
        mv.invokestatic(
                JvmTensorEmitter.BRIDGE,
                "logSoftmax",
                "(" + JvmTensorEmitter.TENSOR_DESC + "[IZZ)" + JvmTensorEmitter.TENSOR_DESC);
    }

    static void emitFlashAttention(
            JvmTensorEmitter base,
            HirExpr.Intrinsic in,
            HirIntrinsic.TensorOp op,
            TensorCallPlan plan) {
        HirEmitter emitter = base.emitter();
        JvmCodeWriter mv = emitter.ctx.mv;
        List<HirExpr> args = op.callArgs(in.args());
        base.emitTensor(in.receiver());
        base.emitTensor(args.get(0));
        base.emitTensor(args.get(1));
        emitNullableTensor(base, args.get(2));
        emitter.emitBoxed(args.get(3));
        int scaleMode =
                "preScaleQ".equals(plan.opDetail())
                        ? 1
                        : ("unscaled".equals(plan.opDetail()) ? 2 : 0);
        ConstantPool.pushInt(mv, scaleMode);
        mv.invokestatic(
                JvmTensorEmitter.BRIDGE,
                "flashAttention",
                "("
                        + JvmTensorEmitter.TENSOR_DESC
                        + JvmTensorEmitter.TENSOR_DESC
                        + JvmTensorEmitter.TENSOR_DESC
                        + JvmTensorEmitter.TENSOR_DESC
                        + "Ljava/lang/Object;I)"
                        + JvmTensorEmitter.TENSOR_DESC);
    }

    private static void emitBool(JvmCodeWriter mv, boolean v) {
        mv.loadConstant(v ? 1 : 0);
    }

    private static void emitNullableString(JvmCodeWriter mv, String s) {
        if (s != null) {
            mv.ldc(s);
        } else {
            mv.aconst_null();
        }
    }

    private static void emitNullableTensor(JvmTensorEmitter base, HirExpr expr) {
        if (expr == null || (expr instanceof HirExpr.Const c && c.value() == null)) {
            base.emitter().ctx.mv.aconst_null();
        } else {
            base.emitTensor(expr);
        }
    }
}
