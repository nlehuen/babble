package org.babblelang.backend.jvm;

import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.util.List;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirIntrinsic;

/**
 * JVM bytecode emission for {@code -O1}/{@code -O2} optimizer-synthesized tensor nodes ({@link
 * HirExpr.TensorFusedKernel}, {@code OP_HOIST_CONTIG_FLOAT}, {@code OP_GET_HOISTED_FLOAT}; {@code
 * BIP033-I5}, {@code BIP076-I4}).
 */
final class JvmTensorOptEmitter {
    private JvmTensorOptEmitter() {}

    static void emitTensorFusedKernel(JvmTensorEmitter base, HirExpr.TensorFusedKernel fk) {
        if (JvmFusedTensorKernelGen.tryEmitSpecializedFloat(base, fk)) {
            return;
        }
        HirEmitter emitter = base.emitter();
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
        // int[] leftRefs, rightRefs, thirdRefs
        int[] lefts = new int[nSteps];
        int[] rights = new int[nSteps];
        int[] thirds = new int[nSteps];
        for (int i = 0; i < nSteps; i++) {
            lefts[i] = fk.steps().get(i).leftRef();
            rights[i] = fk.steps().get(i).rightRef();
            thirds[i] = fk.steps().get(i).thirdRef();
        }
        base.emitConstIntArray(lefts);
        base.emitConstIntArray(rights);
        base.emitConstIntArray(thirds);
        // boolean[] isUnary
        mv.loadConstant(nSteps);
        mv.newarray(TypeKind.BOOLEAN);
        for (int i = 0; i < nSteps; i++) {
            mv.dup();
            mv.loadConstant(i);
            mv.loadConstant(fk.steps().get(i).isUnary() ? 1 : 0);
            mv.bastore();
        }
        base.emitObjectArray(fk.inputs());
        mv.loadConstant(fk.reuseFirstUnique() ? 1 : 0);
        mv.invokestatic(
                JvmTensorEmitter.BRIDGE,
                "evalFusedKernel",
                "(Ljava/lang/String;[Ljava/lang/String;[I[I[I[Z[Ljava/lang/Object;Z)"
                        + JvmTensorEmitter.TENSOR_DESC);
        mc.stackKind = PrimitiveKind.NONE;
    }

    static void emitHoistContigFloat(
            JvmTensorEmitter base, HirExpr.Intrinsic in, TensorCallPlan plan) {
        JvmCodeWriter mv = base.emitter().ctx.mv;
        base.emitTensor(in.receiver());
        int rank =
                plan.resolvedAxes() != null && plan.resolvedAxes().length > 0
                        ? plan.resolvedAxes()[0]
                        : 1;
        mv.loadConstant(rank);
        mv.invokestatic(
                JvmTensorEmitter.BRIDGE,
                "hoistContigFloat",
                "(" + JvmTensorEmitter.TENSOR_DESC + "I)[F");
    }

    static void emitGetHoistedFloat(
            JvmTensorEmitter base,
            HirExpr.Intrinsic in,
            HirIntrinsic.TensorOp op,
            TensorCallPlan plan) {
        HirEmitter emitter = base.emitter();
        MethodEmitContext mc = emitter.ctx;
        JvmCodeWriter mv = mc.mv;
        List<HirExpr> args = op.callArgs(in.args());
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
                emitter.emitBoxed(in.receiver());
                mv.checkcast("[F");
                mv.astore(arrSlot);
                HirExpr rowExpr = args.get(1);
                HirExpr colExpr = args.get(2);
                HirExpr dim0Expr = args.get(3);
                HirExpr dim1Expr = args.get(4);
                emitter.emitAs(rowExpr, PrimitiveKind.INT);
                mv.istore(rSlot);
                emitter.emitAs(colExpr, PrimitiveKind.INT);
                mv.istore(cSlot);

                JvmLabel coldPath = new JvmLabel();
                JvmLabel done = new JvmLabel();
                mv.aload(arrSlot);
                mv.ifnull(coldPath);

                boolean inBounds0 = (inBoundsMask & 1) != 0 || isConstBounded(rowExpr, dim0Expr);
                boolean nonNeg0 = inBounds0 || isNonNegative(emitter, rowExpr);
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
                boolean nonNeg1 = inBounds1 || isNonNegative(emitter, colExpr);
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
                base.emitTensor(args.get(0));
                mv.iload(rSlot);
                mv.iload(cSlot);
                mv.invokevirtual(JvmTensorEmitter.TENSOR, "getFloat2D", "(II)F");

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
                emitter.emitBoxed(in.receiver());
                mv.checkcast("[F");
                mv.astore(arrSlot);
                HirExpr idxExpr = args.get(1);
                HirExpr dim0Expr = args.get(2);
                emitter.emitAs(idxExpr, PrimitiveKind.INT);
                mv.istore(idxSlot);

                JvmLabel coldPath = new JvmLabel();
                JvmLabel done = new JvmLabel();
                mv.aload(arrSlot);
                mv.ifnull(coldPath);

                boolean inBounds0 = (inBoundsMask & 1) != 0 || isConstBounded(idxExpr, dim0Expr);
                boolean nonNeg0 = inBounds0 || isNonNegative(emitter, idxExpr);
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
                base.emitTensor(args.get(0));
                mv.iload(idxSlot);
                mv.invokevirtual(JvmTensorEmitter.TENSOR, "getFloat1D", "(I)F");

                mv.labelBinding(done);
            } finally {
                mc.releaseTemp(idxSlot, PrimitiveKind.INT);
                mc.releaseTemp(arrSlot, PrimitiveKind.NONE);
            }
        }
    }

    private static boolean isNonNegative(HirEmitter emitter, HirExpr expr) {
        return emitter.controlOps.loops.isStaticallyNonNegative(expr);
    }

    private static boolean isConstBounded(HirExpr idxExpr, HirExpr dimExpr) {
        if (dimExpr instanceof HirExpr.Const c && c.value() instanceof Number n) {
            var bounds = idxExpr.meta().bounds();
            return bounds != null && bounds.isNonNegative() && bounds.max() < n.longValue();
        }
        return false;
    }
}
