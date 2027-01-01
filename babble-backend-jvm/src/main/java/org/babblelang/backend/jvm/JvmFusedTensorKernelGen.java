package org.babblelang.backend.jvm;

import static java.lang.classfile.ClassFile.ACC_PRIVATE;
import static java.lang.classfile.ClassFile.ACC_STATIC;
import static java.lang.classfile.ClassFile.ACC_SYNTHETIC;
import static org.babblelang.backend.jvm.JvmPrimitives.METAFACTORY;
import static org.babblelang.backend.jvm.JvmPrimitives.staticHandle;

import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.List;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.SeqCallPlan;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirIntrinsic;

/**
 * Compile-time specialized JVM bytecode emitter for contiguous {@code float32} {@link
 * HirExpr.TensorFusedKernel} DAGs ({@code BIP090-I2}).
 *
 * <p>For every {@code float} fused kernel whose inputs are statically classified as {@code Tensor}
 * or numeric scalar, emits a deduplicated pair of synthetic static methods on the owning module
 * class:
 *
 * <ul>
 *   <li>{@code $fused$N(Tensor..., float...) -> Tensor}: unboxed entry point that validates dense
 *       same-shape contiguity via {@code TensorRuntimeBridge.checkDenseFloat}, runs the tight loop
 *       directly for small tensors or dispatches via {@code LambdaMetafactory} + {@code SpinPool}
 *       for large tensors, and falls back transparently to {@code
 *       TensorRuntimeBridge.evalFusedKernel} for strided/broadcast/mmap views.
 *   <li>{@code $fusedLoop$N(float[] out, float[] a..., float s..., int lo, int hi) -> void}:
 *       register-resident unboxed {@code float[]} elementwise loop over {@code [lo, hi)} with zero
 *       step-dispatch switch or intermediate array allocations.
 * </ul>
 */
final class JvmFusedTensorKernelGen {
    private static final String RANGE_FN =
            "org/babblelang/runtime/tensor/TensorRuntimeBridge$FloatRangeFn";
    private static final String RANGE_FN_DESC = "L" + RANGE_FN + ";";
    private static final int PARALLEL_ARITH_THRESHOLD = 65_536;
    private static final int PARALLEL_TRANSCENDENTAL_THRESHOLD = 4_096;

    private JvmFusedTensorKernelGen() {}

    static boolean tryEmitSpecializedFloat(JvmTensorEmitter base, HirExpr.TensorFusedKernel fk) {
        if (!"float".equals(fk.dtypeName())) {
            return false;
        }
        List<HirExpr> inputs = fk.inputs();
        List<HirExpr.FusedTensorStep> steps = fk.steps();
        int nInputs = inputs.size();
        if (nInputs == 0 || steps.isEmpty()) {
            return false;
        }

        boolean[] isScalar = new boolean[nInputs];
        // Arrays and slices that need no Tensor around them, as another input gives the shape.
        boolean[] isSeq = new boolean[nInputs];
        boolean hasTensor = false;
        for (HirExpr input : inputs) {
            hasTensor |= input.meta().kind() == PrimitiveKind.NONE && coercedSeq(input) == null;
        }
        int firstTensorIdx = -1;
        for (int i = 0; i < nInputs; i++) {
            PrimitiveKind pk = inputs.get(i).meta().kind();
            if (pk == PrimitiveKind.NONE) {
                isSeq[i] = hasTensor && coercedSeq(inputs.get(i)) != null;
                if (firstTensorIdx < 0 && !isSeq[i]) {
                    firstTensorIdx = i;
                }
            } else if (pk.isNumeric()) {
                isScalar[i] = true;
            } else {
                return false;
            }
        }
        if (firstTensorIdx < 0) {
            return false;
        }

        boolean hasTranscendental = false;
        for (HirExpr.FusedTensorStep st : steps) {
            if (!isSupportedStep(st)) {
                return false;
            }
            if (isTranscendentalStep(st)) {
                hasTranscendental = true;
            }
        }

        boolean allowReuse = fk.reuseFirstUnique() && !isScalar[0] && !isSeq[0];
        String entryDesc = buildEntryDescriptor(isScalar, isSeq);
        String key = buildCacheKey(steps, isScalar, isSeq, allowReuse);

        HirEmitter emitter = base.emitter();
        String ownerInternalName = emitter.className;
        String entryName = base.fusedKernelMethods.get(key);
        if (entryName == null) {
            int id = base.fusedKernelMethods.size();
            entryName = "$fused$" + id;
            String loopName = "$fusedLoop$" + id;
            base.fusedKernelMethods.put(key, entryName);
            emitLoopMethod(emitter.classWriter, loopName, steps, isScalar);
            emitEntryMethod(
                    emitter.classWriter,
                    ownerInternalName,
                    entryName,
                    entryDesc,
                    loopName,
                    steps,
                    isScalar,
                    isSeq,
                    firstTensorIdx,
                    allowReuse,
                    hasTranscendental);
        }

        MethodEmitContext mc = emitter.ctx;
        JvmCodeWriter mv = mc.mv;
        mc.line(fk.meta().line());
        for (int i = 0; i < nInputs; i++) {
            if (isScalar[i]) {
                emitScalarAsFloat(emitter, mv, inputs.get(i));
            } else if (isSeq[i]) {
                emitter.emitBoxed(coercedSeq(inputs.get(i)));
            } else {
                base.emitTensor(inputs.get(i));
            }
        }
        mv.invokestatic(ownerInternalName, entryName, entryDesc);
        mc.stackKind = PrimitiveKind.NONE;
        return true;
    }

    /** The array or slice that {@code input} passes as a tensor, or null. */
    private static HirExpr coercedSeq(HirExpr input) {
        return input instanceof HirExpr.Intrinsic in
                        && in.op() instanceof HirIntrinsic.NdSeqOp op
                        && op.plan() != null
                        && op.plan().kind() == SeqCallPlan.OpKind.COERCE_TO_TENSOR
                ? in.receiver()
                : null;
    }

    private static void emitScalarAsFloat(HirEmitter emitter, JvmCodeWriter mv, HirExpr expr) {
        switch (expr.meta().kind()) {
            case FLOAT -> emitter.emitAs(expr, PrimitiveKind.FLOAT);
            case DOUBLE -> {
                emitter.emitAs(expr, PrimitiveKind.DOUBLE);
                mv.insn(Opcode.D2F);
            }
            case LONG -> {
                emitter.emitAs(expr, PrimitiveKind.LONG);
                mv.insn(Opcode.L2F);
            }
            default -> {
                emitter.emitAs(expr, PrimitiveKind.INT);
                mv.insn(Opcode.I2F);
            }
        }
    }

    private static boolean isSupportedStep(HirExpr.FusedTensorStep st) {
        if (st.isUnary()) {
            return switch (st.op()) {
                case "NEG",
                        "ABS",
                        "EXP",
                        "LOG",
                        "SQRT",
                        "RSQRT",
                        "SIN",
                        "COS",
                        "TANH",
                        "SIGMOID",
                        "SILU",
                        "GELU" ->
                        true;
                default -> false;
            };
        }
        if (st.isTernary()) {
            return "CLAMP".equals(st.op());
        }
        return switch (st.op()) {
            case "ADD", "SUB", "MUL", "DIV", "MAX", "MIN" -> true;
            default -> false;
        };
    }

    private static boolean isTranscendentalStep(HirExpr.FusedTensorStep st) {
        if (st.isUnary()) {
            return switch (st.op()) {
                case "EXP",
                        "LOG",
                        "SQRT",
                        "RSQRT",
                        "SIN",
                        "COS",
                        "TANH",
                        "SIGMOID",
                        "SILU",
                        "GELU" ->
                        true;
                default -> false;
            };
        }
        return false;
    }

    private static String buildEntryDescriptor(boolean[] isScalar, boolean[] isSeq) {
        StringBuilder sb = new StringBuilder("(");
        for (int i = 0; i < isScalar.length; i++) {
            sb.append(
                    isScalar[i]
                            ? "F"
                            : isSeq[i] ? "Ljava/lang/Object;" : JvmTensorEmitter.TENSOR_DESC);
        }
        sb.append(')').append(JvmTensorEmitter.TENSOR_DESC);
        return sb.toString();
    }

    private static String buildLoopDescriptor(boolean[] isScalar) {
        StringBuilder sb = new StringBuilder("([F");
        for (boolean sc : isScalar) {
            sb.append(sc ? "F" : "[F");
        }
        sb.append("II)V");
        return sb.toString();
    }

    private static String buildIndyDescriptor(boolean[] isScalar) {
        StringBuilder sb = new StringBuilder("([F");
        for (boolean sc : isScalar) {
            sb.append(sc ? "F" : "[F");
        }
        sb.append(')').append(RANGE_FN_DESC);
        return sb.toString();
    }

    private static String buildCacheKey(
            List<HirExpr.FusedTensorStep> steps,
            boolean[] isScalar,
            boolean[] isSeq,
            boolean allowReuse) {
        StringBuilder sb = new StringBuilder();
        sb.append(allowReuse ? '1' : '0').append('|');
        for (int i = 0; i < isScalar.length; i++) {
            sb.append(isScalar[i] ? 'F' : isSeq[i] ? 'S' : 'T');
        }
        for (HirExpr.FusedTensorStep st : steps) {
            sb.append('|')
                    .append(st.op())
                    .append(':')
                    .append(st.leftRef())
                    .append(',')
                    .append(st.rightRef())
                    .append(',')
                    .append(st.thirdRef())
                    .append(',')
                    .append(st.isUnary() ? 'U' : 'N');
        }
        return sb.toString();
    }

    private static void emitEntryMethod(
            JvmClassBuilder cw,
            String ownerInternalName,
            String entryName,
            String entryDesc,
            String loopName,
            List<HirExpr.FusedTensorStep> steps,
            boolean[] isScalar,
            boolean[] isSeq,
            int firstTensorIdx,
            boolean allowReuse,
            boolean hasTranscendental) {
        int nInputs = isScalar.length;
        int[] arrSlots = new int[nInputs];
        int nextSlot = nInputs;
        for (int i = 0; i < nInputs; i++) {
            if (!isScalar[i]) {
                arrSlots[i] = nextSlot++;
            } else {
                arrSlots[i] = -1;
            }
        }
        int lenSlot = nextSlot++;
        int outArrSlot = nextSlot;

        JvmCodeWriter mv = cw.beginMethod(ACC_STATIC | ACC_SYNTHETIC, entryName, entryDesc);
        JvmLabel fallback = new JvmLabel();
        JvmLabel parallel = new JvmLabel();
        JvmLabel finish = new JvmLabel();

        // Check every tensor input for contiguous offset-0 dense float[] with identical shape
        for (int i = 0; i < nInputs; i++) {
            if (!isScalar[i]) {
                mv.aload(i);
                if (i == firstTensorIdx) {
                    mv.aconst_null();
                } else {
                    mv.aload(firstTensorIdx);
                }
                mv.invokestatic(
                        JvmTensorEmitter.BRIDGE,
                        isSeq[i] ? "checkDenseFloatSeq" : "checkDenseFloat",
                        "("
                                + (isSeq[i] ? "Ljava/lang/Object;" : JvmTensorEmitter.TENSOR_DESC)
                                + JvmTensorEmitter.TENSOR_DESC
                                + ")[F");
                mv.astore(arrSlots[i]);
                mv.aload(arrSlots[i]);
                mv.ifnull(fallback);
            }
        }

        // len = arrFirst.length
        mv.aload(arrSlots[firstTensorIdx]);
        mv.arraylength();
        mv.istore(lenSlot);

        // outArr = allocOrReuseFusedFloat(firstTensor, allowReuse, len)
        mv.aload(firstTensorIdx);
        mv.loadConstant(allowReuse ? 1 : 0);
        mv.iload(lenSlot);
        mv.invokestatic(
                JvmTensorEmitter.BRIDGE,
                "allocOrReuseFusedFloat",
                "(" + JvmTensorEmitter.TENSOR_DESC + "ZI)[F");
        mv.astore(outArrSlot);

        // Branch to parallel SpinPool dispatch when len >= threshold
        int threshold =
                hasTranscendental ? PARALLEL_TRANSCENDENTAL_THRESHOLD : PARALLEL_ARITH_THRESHOLD;
        mv.iload(lenSlot);
        ConstantPool.pushInt(mv, threshold);
        mv.if_icmpge(parallel);

        // Sequential hot path: $fusedLoop$N(outArr, in0, ..., 0, len)
        String loopDesc = buildLoopDescriptor(isScalar);
        mv.aload(outArrSlot);
        for (int i = 0; i < nInputs; i++) {
            if (isScalar[i]) {
                mv.fload(i);
            } else {
                mv.aload(arrSlots[i]);
            }
        }
        mv.loadConstant(0);
        mv.iload(lenSlot);
        mv.invokestatic(ownerInternalName, loopName, loopDesc);
        mv.goto_(finish);

        // Parallel SpinPool path via LambdaMetafactory FloatRangeFn
        mv.labelBinding(parallel);
        mv.iload(lenSlot);
        mv.aload(outArrSlot);
        for (int i = 0; i < nInputs; i++) {
            if (isScalar[i]) {
                mv.fload(i);
            } else {
                mv.aload(arrSlots[i]);
            }
        }
        MethodTypeDesc samType = MethodTypeDesc.ofDescriptor("(II)V");
        DirectMethodHandleDesc loopHandle = staticHandle(ownerInternalName, loopName, loopDesc);
        mv.invokedynamic(
                "run", buildIndyDescriptor(isScalar), METAFACTORY, samType, loopHandle, samType);
        mv.invokestatic(JvmTensorEmitter.BRIDGE, "dispatchFusedFloat", "(I" + RANGE_FN_DESC + ")V");

        // Wrap dense output (or return reused firstTensor)
        mv.labelBinding(finish);
        mv.aload(firstTensorIdx);
        mv.aload(outArrSlot);
        mv.loadConstant(allowReuse ? 1 : 0);
        mv.invokestatic(
                JvmTensorEmitter.BRIDGE,
                "finishFusedFloat",
                "(" + JvmTensorEmitter.TENSOR_DESC + "[FZ)" + JvmTensorEmitter.TENSOR_DESC);
        mv.areturn();

        // Fallback path for broadcast / strided / mmap views
        mv.labelBinding(fallback);
        for (int i = 0; i < nInputs; i++) {
            if (isSeq[i]) {
                mv.ldc("float");
                mv.aload(i);
                mv.invokestatic(
                        JvmTensorEmitter.BRIDGE,
                        "coerceSeqToTensor",
                        "(Ljava/lang/String;Ljava/lang/Object;)" + JvmTensorEmitter.TENSOR_DESC);
                mv.astore(i);
            }
        }
        emitFallbackEvalCall(mv, steps, isScalar, allowReuse);
        mv.areturn();
    }

    private static void emitFallbackEvalCall(
            JvmCodeWriter mv,
            List<HirExpr.FusedTensorStep> steps,
            boolean[] isScalar,
            boolean allowReuse) {
        int nSteps = steps.size();
        int nInputs = isScalar.length;
        mv.ldc("float");

        // String[] ops
        ConstantPool.pushInt(mv, nSteps);
        mv.anewarray("java/lang/String");
        for (int i = 0; i < nSteps; i++) {
            mv.dup();
            ConstantPool.pushInt(mv, i);
            mv.ldc(steps.get(i).op());
            mv.aastore();
        }

        // int[] leftRefs, rightRefs, thirdRefs
        emitConstIntArray(mv, steps, 0);
        emitConstIntArray(mv, steps, 1);
        emitConstIntArray(mv, steps, 2);

        // boolean[] isUnary
        ConstantPool.pushInt(mv, nSteps);
        mv.newarray(TypeKind.BOOLEAN);
        for (int i = 0; i < nSteps; i++) {
            mv.dup();
            ConstantPool.pushInt(mv, i);
            mv.loadConstant(steps.get(i).isUnary() ? 1 : 0);
            mv.bastore();
        }

        // Object[] inputs
        ConstantPool.pushInt(mv, nInputs);
        mv.anewarray("java/lang/Object");
        for (int i = 0; i < nInputs; i++) {
            mv.dup();
            ConstantPool.pushInt(mv, i);
            if (isScalar[i]) {
                mv.fload(i);
                mv.invokestatic("java/lang/Float", "valueOf", "(F)Ljava/lang/Float;");
            } else {
                mv.aload(i);
            }
            mv.aastore();
        }

        mv.loadConstant(allowReuse ? 1 : 0);
        mv.invokestatic(
                JvmTensorEmitter.BRIDGE,
                "evalFusedKernel",
                "(Ljava/lang/String;[Ljava/lang/String;[I[I[I[Z[Ljava/lang/Object;Z)"
                        + JvmTensorEmitter.TENSOR_DESC);
    }

    private static void emitConstIntArray(
            JvmCodeWriter mv, List<HirExpr.FusedTensorStep> steps, int which) {
        int n = steps.size();
        ConstantPool.pushInt(mv, n);
        mv.newarray(TypeKind.INT);
        for (int i = 0; i < n; i++) {
            mv.dup();
            ConstantPool.pushInt(mv, i);
            HirExpr.FusedTensorStep st = steps.get(i);
            int v = which == 0 ? st.leftRef() : (which == 1 ? st.rightRef() : st.thirdRef());
            ConstantPool.pushInt(mv, v);
            mv.insn(Opcode.IASTORE);
        }
    }

    private static void emitLoopMethod(
            JvmClassBuilder cw,
            String loopName,
            List<HirExpr.FusedTensorStep> steps,
            boolean[] isScalar) {
        int nInputs = isScalar.length;
        int nSteps = steps.size();
        int loSlot = 1 + nInputs;
        int hiSlot = 2 + nInputs;
        int idxSlot = 3 + nInputs;
        int firstStepSlot = 4 + nInputs;
        int tmpVSlot = firstStepSlot + nSteps;

        String loopDesc = buildLoopDescriptor(isScalar);
        JvmCodeWriter mv =
                cw.beginMethod(ACC_PRIVATE | ACC_STATIC | ACC_SYNTHETIC, loopName, loopDesc);

        JvmLabel head = new JvmLabel();
        JvmLabel end = new JvmLabel();

        mv.iload(loSlot);
        mv.istore(idxSlot);

        mv.labelBinding(head);
        mv.iload(idxSlot);
        mv.iload(hiSlot);
        mv.if_icmpge(end);

        for (int s = 0; s < nSteps; s++) {
            HirExpr.FusedTensorStep st = steps.get(s);
            boolean isLast = (s == nSteps - 1);
            if (isLast) {
                mv.aload(0); // out[]
                mv.iload(idxSlot);
            }
            emitStepValue(mv, st, nInputs, isScalar, idxSlot, firstStepSlot, tmpVSlot);
            if (isLast) {
                mv.insn(Opcode.FASTORE);
            } else {
                mv.fstore(firstStepSlot + s);
            }
        }

        mv.iinc(idxSlot, 1);
        mv.goto_(head);

        mv.labelBinding(end);
        mv.return_();
    }

    private static void emitStepValue(
            JvmCodeWriter mv,
            HirExpr.FusedTensorStep st,
            int nInputs,
            boolean[] isScalar,
            int idxSlot,
            int firstStepSlot,
            int tmpVSlot) {
        if (st.isUnary()) {
            if ("RSQRT".equals(st.op())) {
                mv.ldc(1.0d);
                emitLoadRef(mv, st.leftRef(), nInputs, isScalar, idxSlot, firstStepSlot);
                mv.insn(Opcode.F2D);
                mv.invokestatic("java/lang/Math", "sqrt", "(D)D");
                mv.insn(Opcode.DDIV);
                mv.insn(Opcode.D2F);
                return;
            }
            emitLoadRef(mv, st.leftRef(), nInputs, isScalar, idxSlot, firstStepSlot);
            switch (st.op()) {
                case "NEG" -> mv.insn(Opcode.FNEG);
                case "ABS" -> mv.invokestatic("java/lang/Math", "abs", "(F)F");
                case "EXP" -> {
                    mv.insn(Opcode.F2D);
                    mv.invokestatic("java/lang/Math", "exp", "(D)D");
                    mv.insn(Opcode.D2F);
                }
                case "LOG" -> {
                    mv.insn(Opcode.F2D);
                    mv.invokestatic("java/lang/Math", "log", "(D)D");
                    mv.insn(Opcode.D2F);
                }
                case "SQRT" -> {
                    mv.insn(Opcode.F2D);
                    mv.invokestatic("java/lang/Math", "sqrt", "(D)D");
                    mv.insn(Opcode.D2F);
                }
                case "SIN" -> {
                    mv.insn(Opcode.F2D);
                    mv.invokestatic("java/lang/Math", "sin", "(D)D");
                    mv.insn(Opcode.D2F);
                }
                case "COS" -> {
                    mv.insn(Opcode.F2D);
                    mv.invokestatic("java/lang/Math", "cos", "(D)D");
                    mv.insn(Opcode.D2F);
                }
                case "TANH" -> mv.invokestatic(JvmTensorEmitter.BRIDGE, "fastTanh", "(F)F");
                case "SIGMOID" -> mv.invokestatic(JvmTensorEmitter.BRIDGE, "fastSigmoid", "(F)F");
                case "SILU" -> mv.invokestatic(JvmTensorEmitter.BRIDGE, "fastSilu", "(F)F");
                case "GELU" -> mv.invokestatic(JvmTensorEmitter.BRIDGE, "fastGelu", "(F)F");
                default -> throw new IllegalStateException("Unsupported unary op: " + st.op());
            }
            return;
        }
        if (st.isTernary() && "CLAMP".equals(st.op())) {
            // Exact IEEE-754 parity with JvmCpuTensorBackend.clamp: v < lo ? lo : (v > hi ? hi : v)
            int vSlot;
            if (st.leftRef() >= nInputs) {
                vSlot = firstStepSlot + (st.leftRef() - nInputs);
            } else if (isScalar[st.leftRef()]) {
                vSlot = 1 + st.leftRef();
            } else {
                emitLoadRef(mv, st.leftRef(), nInputs, isScalar, idxSlot, firstStepSlot);
                mv.fstore(tmpVSlot);
                vSlot = tmpVSlot;
            }
            JvmLabel checkHi = new JvmLabel();
            JvmLabel keepV = new JvmLabel();
            JvmLabel done = new JvmLabel();

            mv.fload(vSlot);
            emitLoadRef(mv, st.rightRef(), nInputs, isScalar, idxSlot, firstStepSlot);
            mv.insn(Opcode.FCMPG);
            mv.branch(Opcode.IFGE, checkHi);
            emitLoadRef(mv, st.rightRef(), nInputs, isScalar, idxSlot, firstStepSlot);
            mv.goto_(done);

            mv.labelBinding(checkHi);
            mv.fload(vSlot);
            emitLoadRef(mv, st.thirdRef(), nInputs, isScalar, idxSlot, firstStepSlot);
            mv.insn(Opcode.FCMPL);
            mv.branch(Opcode.IFLE, keepV);
            emitLoadRef(mv, st.thirdRef(), nInputs, isScalar, idxSlot, firstStepSlot);
            mv.goto_(done);

            mv.labelBinding(keepV);
            mv.fload(vSlot);

            mv.labelBinding(done);
            return;
        }
        emitLoadRef(mv, st.leftRef(), nInputs, isScalar, idxSlot, firstStepSlot);
        emitLoadRef(mv, st.rightRef(), nInputs, isScalar, idxSlot, firstStepSlot);
        switch (st.op()) {
            case "ADD" -> mv.insn(Opcode.FADD);
            case "SUB" -> mv.insn(Opcode.FSUB);
            case "MUL" -> mv.insn(Opcode.FMUL);
            case "DIV" -> mv.insn(Opcode.FDIV);
            case "MAX" -> mv.invokestatic("java/lang/Math", "max", "(FF)F");
            case "MIN" -> mv.invokestatic("java/lang/Math", "min", "(FF)F");
            default -> throw new IllegalStateException("Unsupported binary op: " + st.op());
        }
    }

    private static void emitLoadRef(
            JvmCodeWriter mv,
            int ref,
            int nInputs,
            boolean[] isScalar,
            int idxSlot,
            int firstStepSlot) {
        if (ref >= nInputs) {
            mv.fload(firstStepSlot + (ref - nInputs));
        } else if (isScalar[ref]) {
            mv.fload(1 + ref);
        } else {
            mv.aload(1 + ref);
            mv.iload(idxSlot);
            mv.insn(Opcode.FALOAD);
        }
    }
}
