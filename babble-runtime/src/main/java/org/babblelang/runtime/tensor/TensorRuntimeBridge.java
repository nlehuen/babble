package org.babblelang.runtime.tensor;

import java.lang.reflect.Array;
import java.util.Random;
import org.babblelang.runtime.jvm.BFloat16;
import org.babblelang.runtime.jvm.Callable;
import org.babblelang.runtime.jvm.Float16;

/**
 * Direct static dispatch helpers called by compiled JVM bytecode ({@code JvmTensorEmitter}) and
 * fused elementwise kernels ({@code BIP033-I3}–{@code P5}). Strictly {@code java.base}-only.
 */
public final class TensorRuntimeBridge {
    private TensorRuntimeBridge() {}

    public static Tensor zeros(String dtypeName, int[] dims) {
        return Tensor.zeros(DType.fromBabbleName(dtypeName), dims);
    }

    public static Tensor ones(String dtypeName, int[] dims) {
        return Tensor.ones(DType.fromBabbleName(dtypeName), dims);
    }

    public static Tensor eye(String dtypeName, int[] dims) {
        return Tensor.eye(DType.fromBabbleName(dtypeName), dims.length > 0 ? dims[0] : 0);
    }

    public static Tensor full(String dtypeName, Object value, int[] dims) {
        return Tensor.full(DType.fromBabbleName(dtypeName), value, dims);
    }

    public static Tensor of(String dtypeName, int[] dims, Object[] args, boolean nested) {
        if (nested) {
            Tensor[] rows = new Tensor[args.length];
            for (int i = 0; i < args.length; i++) {
                rows[i] = (Tensor) args[i];
            }
            return Tensor.stack(0, rows);
        }
        int[] actualDims = (dims.length == 0 || hasNeg(dims)) ? new int[] {args.length} : dims;
        return Tensor.ofFlat(DType.fromBabbleName(dtypeName), actualDims, args);
    }

    public static Tensor rand(String dtypeName, int[] dims, Object seed) {
        Random rng = seed != null ? new Random(((Number) seed).longValue()) : null;
        return Tensor.rand(DType.fromBabbleName(dtypeName), rng, dims);
    }

    public static Tensor fromArray(String dtypeName, Object arr, int[] dims, boolean unique) {
        DType dt = DType.fromBabbleName(dtypeName);
        int[] actualDims =
                (dims.length == 0 || hasNeg(dims)) ? new int[] {Array.getLength(arr)} : dims;
        return unique
                ? Tensor.fromUnique(dt, arr, actualDims)
                : Tensor.fromArray(dt, arr, actualDims);
    }

    public static Tensor fromMmap(
            Object region, long byteOffset, Object fmt, String dtypeName, int[] dims) {
        return Tensor.fromMappedAny(region, byteOffset, fmt, DType.fromBabbleName(dtypeName), dims);
    }

    public static TensorBuilder builder(String dtypeName, int[] dims) {
        return Tensor.builder(DType.fromBabbleName(dtypeName), dims);
    }

    public static Tensor unary(Tensor t, String opName, boolean reuse) {
        TensorBackend.UnaryOp op = TensorBackend.UnaryOp.valueOf(opName);
        return TensorBackend.current().elementwiseUnary(op, t, reuse);
    }

    public static Tensor binary(
            Tensor left,
            Tensor right,
            String opName,
            int[] leftMap,
            int[] rightMap,
            boolean reuse) {
        TensorBackend.BinaryOp op = TensorBackend.BinaryOp.valueOf(opName);
        return Tensor.binaryAligned(op, left, right, leftMap, rightMap, reuse);
    }

    public static Tensor binaryScalar(
            Tensor t, Object scalar, String opName, boolean scalarOnLeft, boolean reuse) {
        TensorBackend.BinaryOp op = TensorBackend.BinaryOp.valueOf(opName);
        return Tensor.binaryWithScalar(op, t, scalar, scalarOnLeft, reuse);
    }

    public static Tensor reduce(Tensor t, String opName, int[] axes, boolean keepDims) {
        TensorBackend.ReduceOp op = TensorBackend.ReduceOp.valueOf(opName);
        return TensorBackend.current().reduce(op, t, axes, keepDims);
    }

    public static Tensor matmulAccum(Tensor a, Tensor b, String accumDtype) {
        return a.matmulAccum(b, DType.fromBabbleName(accumDtype));
    }

    public static Tensor cast(Tensor t, String targetDtype) {
        return t.cast(DType.fromBabbleName(targetDtype));
    }

    public static String dtypeName(Tensor t) {
        return t.dtype().babbleName();
    }

    public static Object withDims(Tensor t, Object fn) {
        return ((Callable) fn)
                .call(
                        new Object[] {t},
                        null,
                        new org.babblelang.common.CallSite(
                                "<tensor>", 0, "withDims", new String[] {"x"}));
    }

    /**
     * Executes a compile-time fused elementwise DAG over contiguous tensors in a single pass with
     * zero intermediate tensor allocations ({@code BIP033-I5}).
     */
    public static Tensor evalFusedKernel(
            String dtypeName,
            String[] ops,
            int[] leftRefs,
            int[] rightRefs,
            boolean[] isUnary,
            Object[] inputs,
            boolean reuseFirstUnique) {
        DType dtype = DType.fromBabbleName(dtypeName);
        // Compute broadcast output shape across all tensor inputs
        int[] shape = null;
        for (Object in : inputs) {
            if (in instanceof Tensor tt) {
                shape =
                        shape == null
                                ? tt.shape()
                                : JvmCpuTensorBackend.broadcastOutputShape(
                                        shape, tt.shapeInternal());
            }
        }
        if (shape == null) {
            throw new TensorShapeException("Fused tensor kernel has no tensor input");
        }
        int nSteps = ops.length;
        int nInputs = inputs.length;
        long total = Tensor.elementCount(shape);
        if (total > Integer.MAX_VALUE) {
            throw new TensorShapeException("Fused kernel size exceeds dense array capacity");
        }
        int len = (int) total;

        // Check fast contiguous float/double/f16/bf16 path and broadcast mismatched shapes
        boolean allContigSameShape = true;
        Tensor[] tInputs = new Tensor[nInputs];
        double[] scalarInputs = new double[nInputs];
        boolean[] isScalarInput = new boolean[nInputs];
        for (int i = 0; i < nInputs; i++) {
            if (inputs[i] instanceof Tensor tt) {
                boolean sameShape = java.util.Arrays.equals(tt.shapeInternal(), shape);
                tInputs[i] = sameShape ? tt : tt.broadcastToInternal(shape);
                if (!sameShape
                        || !tt.isContiguous()
                        || tt.offset() != 0L
                        || !tt.storage().isMutableDenseArray()) {
                    allContigSameShape = false;
                }
            } else {
                isScalarInput[i] = true;
                scalarInputs[i] = ((Number) inputs[i]).doubleValue();
            }
        }

        TensorStorage outStore;
        Tensor reusedTarget = null;
        if (reuseFirstUnique
                && inputs.length > 0
                && inputs[0] instanceof Tensor t0
                && t0.canReuseInPlace()
                && java.util.Arrays.equals(t0.shape(), shape)
                && t0.dtype() == dtype) {
            outStore = t0.storage();
            reusedTarget = t0;
        } else {
            outStore = TensorStorage.allocateDense(dtype, len);
        }

        if (allContigSameShape && dtype == DType.FLOAT) {
            float[] outArr = outStore.floatArray();
            float[][] inArrs = new float[nInputs][];
            float[] scalarFloats = new float[nInputs];
            for (int i = 0; i < nInputs; i++) {
                if (isScalarInput[i]) {
                    scalarFloats[i] = (float) scalarInputs[i];
                } else {
                    inArrs[i] = tInputs[i].storage().floatArray();
                }
            }
            Tensor accel =
                    TensorBackend.current()
                            .evalFusedFloat(
                                    ops,
                                    leftRefs,
                                    rightRefs,
                                    isUnary,
                                    inArrs,
                                    scalarFloats,
                                    isScalarInput,
                                    outStore,
                                    reusedTarget,
                                    shape,
                                    len);
            if (accel != null) {
                return accel;
            }
            if (!tryFastFloatFused(
                    ops,
                    leftRefs,
                    rightRefs,
                    isUnary,
                    inArrs,
                    scalarFloats,
                    isScalarInput,
                    outArr,
                    len)) {
                double[] regs = new double[nInputs + nSteps];
                for (int idx = 0; idx < len; idx++) {
                    for (int i = 0; i < nInputs; i++) {
                        regs[i] = isScalarInput[i] ? scalarFloats[i] : inArrs[i][idx];
                    }
                    for (int s = 0; s < nSteps; s++) {
                        float lv = (float) regs[leftRefs[s]];
                        if (isUnary[s]) {
                            regs[nInputs + s] = evalFloatUnary(ops[s], lv);
                        } else {
                            float rv = (float) regs[rightRefs[s]];
                            regs[nInputs + s] = evalFloatBinary(ops[s], lv, rv);
                        }
                    }
                    outArr[idx] = (float) regs[nInputs + nSteps - 1];
                }
            }
        } else if (!tryFastBroadcast2DNormFloat(
                dtype, ops, leftRefs, rightRefs, isUnary, inputs, shape, outStore)) {
            double[] regs = new double[nInputs + nSteps];
            long[] coords = new long[shape.length];
            for (int idx = 0; idx < len; idx++) {
                for (int i = 0; i < nInputs; i++) {
                    if (isScalarInput[i]) {
                        regs[i] = scalarInputs[i];
                    } else {
                        Tensor ti = tInputs[i];
                        long off =
                                ti.rank() == 0
                                        ? ti.offset()
                                        : JvmCpuTensorBackend.flatOffset(
                                                coords, ti.stridesInternal(), ti.offset());
                        regs[i] = ti.storage().getDouble(off);
                    }
                }
                for (int s = 0; s < nSteps; s++) {
                    double lv = regs[leftRefs[s]];
                    if (isUnary[s]) {
                        regs[nInputs + s] = evalGeneralUnary(dtype, ops[s], lv);
                    } else {
                        double rv = regs[rightRefs[s]];
                        regs[nInputs + s] = evalGeneralBinary(dtype, ops[s], lv, rv);
                    }
                }
                outStore.setDouble(idx, regs[nInputs + nSteps - 1]);
                JvmCpuTensorBackend.incrementCoords(coords, shape);
            }
        }
        return reusedTarget != null
                ? reusedTarget
                : new Tensor(outStore, 0L, shape, Tensor.contiguousStrides(shape), true, false);
    }

    /**
     * Specialized non-interpreting {@code float[]} fast paths for common 2-op / 3-op fused chains
     * ({@code BIP075-D12}): RMSNorm ({@code x * inv * w} and {@code x * inv * (w + 1)}), SwiGLU
     * ({@code silu(gate) * up}), and shifted softmax ({@code (x - m).exp()}). Exact IEEE-754 {@code
     * float} evaluation order matches the unfused interpreter bit-for-bit.
     */
    private static boolean tryFastFloatFused(
            String[] ops,
            int[] leftRefs,
            int[] rightRefs,
            boolean[] isUnary,
            float[][] inArrs,
            float[] scalarFloats,
            boolean[] isScalarInput,
            float[] outArr,
            int len) {
        int nInputs = inArrs.length;
        if (ops.length == 2) {
            // Pattern 1: (a * s) * b  (Llama/Qwen RMSNorm: x * inv * w)
            if (!isUnary[0]
                    && !isUnary[1]
                    && "MUL".equals(ops[0])
                    && "MUL".equals(ops[1])
                    && nInputs == 3
                    && leftRefs[0] == 0
                    && rightRefs[0] == 1
                    && !isScalarInput[0]
                    && isScalarInput[1]
                    && leftRefs[1] == 3
                    && rightRefs[1] == 2
                    && !isScalarInput[2]) {
                float[] a0 = inArrs[0];
                float s1 = scalarFloats[1];
                float[] a2 = inArrs[2];
                for (int i = 0; i < len; i++) {
                    outArr[i] = (a0[i] * s1) * a2[i];
                }
                return true;
            }
            // Pattern 2: silu(a) * b  (SwiGLU FFN)
            if (isUnary[0]
                    && !isUnary[1]
                    && "SILU".equals(ops[0])
                    && "MUL".equals(ops[1])
                    && nInputs == 2
                    && leftRefs[0] == 0
                    && !isScalarInput[0]
                    && leftRefs[1] == 2
                    && rightRefs[1] == 1
                    && !isScalarInput[1]) {
                float[] a0 = inArrs[0];
                float[] a1 = inArrs[1];
                for (int i = 0; i < len; i++) {
                    float v = a0[i];
                    outArr[i] = ((float) (v / (1.0 + Math.exp(-v)))) * a1[i];
                }
                return true;
            }
            // Pattern 3: (a - s).exp()
            if (!isUnary[0]
                    && isUnary[1]
                    && "SUB".equals(ops[0])
                    && "EXP".equals(ops[1])
                    && nInputs == 2
                    && leftRefs[0] == 0
                    && rightRefs[0] == 1
                    && !isScalarInput[0]
                    && isScalarInput[1]
                    && leftRefs[1] == 2) {
                float[] a0 = inArrs[0];
                float s1 = scalarFloats[1];
                for (int i = 0; i < len; i++) {
                    outArr[i] = (float) Math.exp(a0[i] - s1);
                }
                return true;
            }
        } else if (ops.length == 3) {
            // Pattern 4: (a * s1) * (b + s3)  (Gemma RMSNorm: x * inv * (w + 1.0f))
            if (!isUnary[0]
                    && !isUnary[1]
                    && !isUnary[2]
                    && "MUL".equals(ops[0])
                    && "ADD".equals(ops[1])
                    && "MUL".equals(ops[2])
                    && nInputs == 4
                    && leftRefs[0] == 0
                    && rightRefs[0] == 1
                    && !isScalarInput[0]
                    && isScalarInput[1]
                    && leftRefs[1] == 2
                    && rightRefs[1] == 3
                    && !isScalarInput[2]
                    && isScalarInput[3]
                    && leftRefs[2] == 4
                    && rightRefs[2] == 5) {
                float[] a0 = inArrs[0];
                float s1 = scalarFloats[1];
                float[] a2 = inArrs[2];
                float s3 = scalarFloats[3];
                for (int i = 0; i < len; i++) {
                    outArr[i] = (a0[i] * s1) * (a2[i] + s3);
                }
                return true;
            }
        }
        return false;
    }

    /**
     * Fast path for 2-D batched RMSNorm fused broadcast: {@code (xMat[R, C] * inv[1, C]) * w[R, 1]}
     * in exact IEEE-754 {@code float} order ({@code BIP075-D12}).
     */
    private static boolean tryFastBroadcast2DNormFloat(
            DType dtype,
            String[] ops,
            int[] leftRefs,
            int[] rightRefs,
            boolean[] isUnary,
            Object[] inputs,
            int[] shape,
            TensorStorage outStore) {
        if (dtype != DType.FLOAT
                || shape.length != 2
                || ops.length != 2
                || inputs.length != 3
                || isUnary[0]
                || isUnary[1]
                || !"MUL".equals(ops[0])
                || !"MUL".equals(ops[1])
                || leftRefs[0] != 0
                || rightRefs[0] != 1
                || leftRefs[1] != 3
                || rightRefs[1] != 2
                || !(inputs[0] instanceof Tensor t0)
                || !(inputs[1] instanceof Tensor t1)
                || !(inputs[2] instanceof Tensor t2)) {
            return false;
        }
        int rows = shape[0];
        int cols = shape[1];
        if (!t0.isContiguous()
                || !t1.isContiguous()
                || !t2.isContiguous()
                || !t0.storage().isMutableDenseArray()
                || !t1.storage().isMutableDenseArray()
                || !t2.storage().isMutableDenseArray()
                || t0.offset() != 0L
                || t1.offset() != 0L
                || t2.offset() != 0L) {
            return false;
        }
        int[] s0 = t0.shapeInternal();
        int[] s1 = t1.shapeInternal();
        int[] s2 = t2.shapeInternal();
        if (s0.length != 2
                || s0[0] != rows
                || s0[1] != cols
                || s1.length != 2
                || s1[0] != 1
                || s1[1] != cols
                || s2.length != 2
                || s2[0] != rows
                || s2[1] != 1) {
            return false;
        }
        float[] xArr = t0.storage().floatArray();
        float[] invArr = t1.storage().floatArray();
        float[] wArr = t2.storage().floatArray();
        float[] outArr = outStore.floatArray();
        for (int r = 0; r < rows; r++) {
            int base = r * cols;
            float wr = wArr[r];
            for (int c = 0; c < cols; c++) {
                outArr[base + c] = (xArr[base + c] * invArr[c]) * wr;
            }
        }
        return true;
    }

    private static float evalFloatUnary(String op, float v) {
        return switch (op) {
            case "NEG" -> -v;
            case "ABS" -> Math.abs(v);
            case "EXP" -> (float) Math.exp(v);
            case "LOG" -> (float) Math.log(v);
            case "SQRT" -> (float) Math.sqrt(v);
            case "RSQRT" -> (float) (1.0 / Math.sqrt(v));
            case "SIN" -> (float) Math.sin(v);
            case "COS" -> (float) Math.cos(v);
            case "TANH" -> (float) Math.tanh(v);
            case "SIGMOID" -> (float) (1.0 / (1.0 + Math.exp(-v)));
            case "SILU" -> (float) (v / (1.0 + Math.exp(-v)));
            case "GELU" -> {
                double d = v;
                yield (float)
                        (0.5
                                * d
                                * (1.0
                                        + Math.tanh(
                                                Math.sqrt(2.0 / Math.PI)
                                                        * (d + 0.044715 * d * d * d))));
            }
            default -> throw new TensorShapeException("Unknown fused unary op: " + op);
        };
    }

    private static float evalFloatBinary(String op, float a, float b) {
        return switch (op) {
            case "ADD" -> a + b;
            case "SUB" -> a - b;
            case "MUL" -> a * b;
            case "DIV" -> a / b;
            case "MAX" -> Math.max(a, b);
            case "MIN" -> Math.min(a, b);
            case "POW" -> (float) Math.pow(a, b);
            default -> throw new TensorShapeException("Unknown fused binary op: " + op);
        };
    }

    private static double evalGeneralUnary(DType dt, String op, double v) {
        double r =
                switch (op) {
                    case "NEG" -> -v;
                    case "ABS" -> Math.abs(v);
                    case "EXP" -> Math.exp(v);
                    case "LOG" -> Math.log(v);
                    case "SQRT" -> Math.sqrt(v);
                    case "RSQRT" -> 1.0 / Math.sqrt(v);
                    case "SIN" -> Math.sin(v);
                    case "COS" -> Math.cos(v);
                    case "TANH" -> Math.tanh(v);
                    case "SIGMOID" -> 1.0 / (1.0 + Math.exp(-v));
                    case "SILU" -> v / (1.0 + Math.exp(-v));
                    case "GELU" ->
                            0.5
                                    * v
                                    * (1.0
                                            + Math.tanh(
                                                    Math.sqrt(2.0 / Math.PI)
                                                            * (v + 0.044715 * v * v * v)));
                    default -> throw new TensorShapeException("Unknown fused unary op: " + op);
                };
        return roundToDType(dt, r);
    }

    private static double evalGeneralBinary(DType dt, String op, double a, double b) {
        double r =
                switch (op) {
                    case "ADD" -> a + b;
                    case "SUB" -> a - b;
                    case "MUL" -> a * b;
                    case "DIV" -> a / b;
                    case "MAX" -> Math.max(a, b);
                    case "MIN" -> Math.min(a, b);
                    case "POW" -> Math.pow(a, b);
                    default -> throw new TensorShapeException("Unknown fused binary op: " + op);
                };
        return roundToDType(dt, r);
    }

    private static double roundToDType(DType dt, double v) {
        return switch (dt) {
            case FLOAT16 -> Float16.toFloat(Float16.fromFloatBits((float) v));
            case BFLOAT16 -> BFloat16.toFloat(BFloat16.fromFloatBits((float) v));
            case FLOAT -> (float) v;
            default -> v;
        };
    }

    private static boolean hasNeg(int[] dims) {
        for (int d : dims) {
            if (d < 0) return true;
        }
        return false;
    }
}
