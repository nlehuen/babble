package org.babblelang.runtime.tensor;

import org.babblelang.runtime.jvm.SpinPool;
import org.babblelang.runtime.jvm.mmap.MappedRegion;

/**
 * Parallel C2-auto-vectorizable pure {@code java.base} {@code float32} tensor kernels ({@code
 * BIP076-D6}), dispatched over {@link SpinPool} with exact IEEE-754 accumulation order matching the
 * unfused interpreter reference.
 *
 * <p>Strictly {@code java.base}-only.
 */
final class CpuFloatKernels {
    private static final int PARALLEL_UNARY_EXP_THRESHOLD = 32_768;
    private static final int PARALLEL_BINARY_THRESHOLD = 65_536;
    private static final long PARALLEL_MATMUL_WORK_THRESHOLD = 131_072L;

    @FunctionalInterface
    private interface RangeAction {
        void run(int lo, int hi);
    }

    private CpuFloatKernels() {}

    private static void dispatch1D(int n, int threshold, RangeAction action) {
        int threads = SpinPool.INSTANCE.prefillThreads();
        if (n >= threshold && threads > 1) {
            SpinPool.INSTANCE.run(
                    Math.min(n, threads),
                    (wid, active) -> {
                        int lo = (int) (((long) wid * n) / active);
                        int hi = (int) (((long) (wid + 1) * n) / active);
                        if (lo < hi) {
                            action.run(lo, hi);
                        }
                    });
        } else {
            action.run(0, n);
        }
    }

    // ---------------------------------------------------------------- shared fastExpFloat

    /**
     * Branchless plain IEEE-754 {@code float32} Cody-Waite degree-6 minimax {@code exp(x)} shared
     * identically with {@code WasmTensorNormGen} ({@code BIP076-Q3}, {@code BIP076-D6}). Uses only
     * plain {@code float32} {@code *} and {@code +} (no {@code Math.fma}) and two-step power-of-two
     * scaling so {@code x in [88.38f, 88.72284f)} never overflows prematurely to {@code +Infinity}.
     */
    static float fastExpFloat(float x) {
        float xc = Math.max(-104.0f, Math.min(88.72284f, x));
        float nf = (xc * 1.442695f + 12582912.0f) - 12582912.0f;
        int nInt = (int) nf;
        float r = xc + nf * -0.69314575f;
        r = r + nf * -0.0000014286068f;
        float p =
                (((((0.0013888889f * r + 0.008333334f) * r + 0.041666668f) * r + 0.16666667f) * r
                                                        + 0.5f)
                                                * r
                                        + 1.0f)
                                * r
                        + 1.0f;
        int k1 = nInt >> 1;
        int k2 = nInt - k1;
        float s1 = Float.intBitsToFloat((k1 + 127) << 23);
        float s2 = Float.intBitsToFloat((k2 + 127) << 23);
        float res = (p * s1) * s2;
        return x == Float.POSITIVE_INFINITY ? Float.POSITIVE_INFINITY : res;
    }

    static float fastTanhFloat(float y) {
        float ay = Math.abs(y);
        float t = fastExpFloat(-2.0f * ay);
        float mag = (1.0f - t) / (1.0f + t);
        return Math.copySign(mag, y);
    }

    static float fastSigmoidFloat(float v) {
        return 1.0f / (1.0f + fastExpFloat(-v));
    }

    static float fastSiluFloat(float v) {
        return v / (1.0f + fastExpFloat(-v));
    }

    static float fastGeluFloat(float v) {
        return 0.5f * v * (1.0f + fastTanhFloat(0.7978846f * (v + 0.044715f * v * v * v)));
    }

    // ---------------------------------------------------------------- elementwise binary & scalar

    static boolean runContiguousBinaryFloat(
            TensorBackend.BinaryOp op, float[] fa, float[] fb, float[] fo, int n) {
        switch (op) {
            case ADD ->
                    dispatch1D(
                            n,
                            PARALLEL_BINARY_THRESHOLD,
                            (lo, hi) -> {
                                for (int i = lo; i < hi; i++) fo[i] = fa[i] + fb[i];
                            });
            case SUB ->
                    dispatch1D(
                            n,
                            PARALLEL_BINARY_THRESHOLD,
                            (lo, hi) -> {
                                for (int i = lo; i < hi; i++) fo[i] = fa[i] - fb[i];
                            });
            case MUL ->
                    dispatch1D(
                            n,
                            PARALLEL_BINARY_THRESHOLD,
                            (lo, hi) -> {
                                for (int i = lo; i < hi; i++) fo[i] = fa[i] * fb[i];
                            });
            case DIV ->
                    dispatch1D(
                            n,
                            PARALLEL_BINARY_THRESHOLD,
                            (lo, hi) -> {
                                for (int i = lo; i < hi; i++) fo[i] = fa[i] / fb[i];
                            });
            default -> {
                return false;
            }
        }
        return true;
    }

    static boolean tryBinaryBroadcast2DFloat(
            TensorBackend.BinaryOp op, Tensor a, Tensor b, TensorStorage outStore, int[] outShape) {
        if (outShape.length != 2
                || a.dtype() != DType.FLOAT
                || b.dtype() != DType.FLOAT
                || a.rank() != 2
                || b.rank() != 2
                || !a.isContiguous()
                || !b.isContiguous()
                || !a.storage().isMutableDenseArray()
                || !b.storage().isMutableDenseArray()
                || a.offset() != 0L
                || b.offset() != 0L) {
            return false;
        }
        if (op != TensorBackend.BinaryOp.ADD
                && op != TensorBackend.BinaryOp.SUB
                && op != TensorBackend.BinaryOp.MUL
                && op != TensorBackend.BinaryOp.DIV) {
            return false;
        }
        int rows = outShape[0];
        int cols = outShape[1];
        int[] sa = a.shapeInternal();
        int[] sb = b.shapeInternal();
        float[] fa = a.storage().floatArray();
        float[] fb = b.storage().floatArray();
        float[] fo = outStore.floatArray();
        boolean aFull = sa[0] == rows && sa[1] == cols;
        boolean bFull = sb[0] == rows && sb[1] == cols;

        if (aFull && sb[0] == 1 && sb[1] == cols) {
            runBroadcast2DRow(op, fa, fb, fo, rows, cols, false);
            return true;
        }
        if (bFull && sa[0] == 1 && sa[1] == cols) {
            runBroadcast2DRow(op, fb, fa, fo, rows, cols, true);
            return true;
        }
        if (aFull && sb[0] == rows && sb[1] == 1) {
            runBroadcast2DCol(op, fa, fb, fo, rows, cols, false);
            return true;
        }
        if (bFull && sa[0] == rows && sa[1] == 1) {
            runBroadcast2DCol(op, fb, fa, fo, rows, cols, true);
            return true;
        }
        return false;
    }

    private static void runBroadcast2DRow(
            TensorBackend.BinaryOp op,
            float[] mat,
            float[] rowVec,
            float[] fo,
            int rows,
            int cols,
            boolean vecOnLeft) {
        int threshold =
                (long) rows * cols >= PARALLEL_BINARY_THRESHOLD && rows > 1 ? 1 : Integer.MAX_VALUE;
        dispatch1D(
                rows,
                threshold,
                (r0, r1) -> {
                    for (int r = r0; r < r1; r++) {
                        int base = r * cols;
                        switch (op) {
                            case ADD -> {
                                for (int c = 0; c < cols; c++) {
                                    fo[base + c] = mat[base + c] + rowVec[c];
                                }
                            }
                            case SUB -> {
                                if (vecOnLeft) {
                                    for (int c = 0; c < cols; c++) {
                                        fo[base + c] = rowVec[c] - mat[base + c];
                                    }
                                } else {
                                    for (int c = 0; c < cols; c++) {
                                        fo[base + c] = mat[base + c] - rowVec[c];
                                    }
                                }
                            }
                            case MUL -> {
                                for (int c = 0; c < cols; c++) {
                                    fo[base + c] = mat[base + c] * rowVec[c];
                                }
                            }
                            case DIV -> {
                                if (vecOnLeft) {
                                    for (int c = 0; c < cols; c++) {
                                        fo[base + c] = rowVec[c] / mat[base + c];
                                    }
                                } else {
                                    for (int c = 0; c < cols; c++) {
                                        fo[base + c] = mat[base + c] / rowVec[c];
                                    }
                                }
                            }
                            default -> {}
                        }
                    }
                });
    }

    private static void runBroadcast2DCol(
            TensorBackend.BinaryOp op,
            float[] mat,
            float[] colVec,
            float[] fo,
            int rows,
            int cols,
            boolean vecOnLeft) {
        int threshold =
                (long) rows * cols >= PARALLEL_BINARY_THRESHOLD && rows > 1 ? 1 : Integer.MAX_VALUE;
        dispatch1D(
                rows,
                threshold,
                (r0, r1) -> {
                    for (int r = r0; r < r1; r++) {
                        int base = r * cols;
                        float s = colVec[r];
                        switch (op) {
                            case ADD -> {
                                for (int c = 0; c < cols; c++) {
                                    fo[base + c] = mat[base + c] + s;
                                }
                            }
                            case SUB -> {
                                if (vecOnLeft) {
                                    for (int c = 0; c < cols; c++) {
                                        fo[base + c] = s - mat[base + c];
                                    }
                                } else {
                                    for (int c = 0; c < cols; c++) {
                                        fo[base + c] = mat[base + c] - s;
                                    }
                                }
                            }
                            case MUL -> {
                                for (int c = 0; c < cols; c++) {
                                    fo[base + c] = mat[base + c] * s;
                                }
                            }
                            case DIV -> {
                                if (vecOnLeft) {
                                    for (int c = 0; c < cols; c++) {
                                        fo[base + c] = s / mat[base + c];
                                    }
                                } else {
                                    for (int c = 0; c < cols; c++) {
                                        fo[base + c] = mat[base + c] / s;
                                    }
                                }
                            }
                            default -> {}
                        }
                    }
                });
    }

    static boolean runContiguousFloatBinaryScalar(
            TensorBackend.BinaryOp op,
            float[] fa,
            float[] fo,
            float s,
            boolean scalarOnLeft,
            int n) {
        switch (op) {
            case ADD ->
                    dispatch1D(
                            n,
                            PARALLEL_BINARY_THRESHOLD,
                            (lo, hi) -> {
                                for (int i = lo; i < hi; i++)
                                    fo[i] = scalarOnLeft ? s + fa[i] : fa[i] + s;
                            });
            case SUB -> {
                if (scalarOnLeft) {
                    dispatch1D(
                            n,
                            PARALLEL_BINARY_THRESHOLD,
                            (lo, hi) -> {
                                for (int i = lo; i < hi; i++) fo[i] = s - fa[i];
                            });
                } else {
                    dispatch1D(
                            n,
                            PARALLEL_BINARY_THRESHOLD,
                            (lo, hi) -> {
                                for (int i = lo; i < hi; i++) fo[i] = fa[i] - s;
                            });
                }
            }
            case MUL ->
                    dispatch1D(
                            n,
                            PARALLEL_BINARY_THRESHOLD,
                            (lo, hi) -> {
                                for (int i = lo; i < hi; i++)
                                    fo[i] = scalarOnLeft ? s * fa[i] : fa[i] * s;
                            });
            case DIV -> {
                if (!scalarOnLeft) {
                    dispatch1D(
                            n,
                            PARALLEL_BINARY_THRESHOLD,
                            (lo, hi) -> {
                                for (int i = lo; i < hi; i++) fo[i] = fa[i] / s;
                            });
                } else {
                    dispatch1D(
                            n,
                            PARALLEL_BINARY_THRESHOLD,
                            (lo, hi) -> {
                                for (int i = lo; i < hi; i++) fo[i] = s / fa[i];
                            });
                }
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    // ---------------------------------------------------------------- elementwise unary

    static float evalFloatUnary(TensorBackend.UnaryOp op, float v) {
        return switch (op) {
            case NEG -> -v;
            case ABS -> Math.abs(v);
            case EXP -> (float) Math.exp(v);
            case LOG -> (float) Math.log(v);
            case SQRT -> (float) Math.sqrt(v);
            case RSQRT -> (float) (1.0 / Math.sqrt(v));
            case SIN -> (float) Math.sin(v);
            case COS -> (float) Math.cos(v);
            case TANH -> (float) Math.tanh(v);
            case SIGMOID -> fastSigmoidFloat(v);
            case SILU -> fastSiluFloat(v);
            case GELU -> fastGeluFloat(v);
        };
    }

    static void runContiguousFloatUnary(TensorBackend.UnaryOp op, float[] fx, float[] fo, int n) {
        switch (op) {
            case NEG ->
                    dispatch1D(
                            n,
                            PARALLEL_BINARY_THRESHOLD,
                            (lo, hi) -> {
                                for (int i = lo; i < hi; i++) fo[i] = -fx[i];
                            });
            case ABS ->
                    dispatch1D(
                            n,
                            PARALLEL_BINARY_THRESHOLD,
                            (lo, hi) -> {
                                for (int i = lo; i < hi; i++) fo[i] = Math.abs(fx[i]);
                            });
            case EXP ->
                    dispatch1D(
                            n,
                            PARALLEL_UNARY_EXP_THRESHOLD,
                            (lo, hi) -> {
                                for (int i = lo; i < hi; i++) fo[i] = (float) Math.exp(fx[i]);
                            });
            case LOG ->
                    dispatch1D(
                            n,
                            PARALLEL_UNARY_EXP_THRESHOLD,
                            (lo, hi) -> {
                                for (int i = lo; i < hi; i++) fo[i] = (float) Math.log(fx[i]);
                            });
            case SQRT ->
                    dispatch1D(
                            n,
                            PARALLEL_UNARY_EXP_THRESHOLD,
                            (lo, hi) -> {
                                for (int i = lo; i < hi; i++) fo[i] = (float) Math.sqrt(fx[i]);
                            });
            case RSQRT ->
                    dispatch1D(
                            n,
                            PARALLEL_UNARY_EXP_THRESHOLD,
                            (lo, hi) -> {
                                for (int i = lo; i < hi; i++)
                                    fo[i] = (float) (1.0 / Math.sqrt(fx[i]));
                            });
            case SIN ->
                    dispatch1D(
                            n,
                            PARALLEL_UNARY_EXP_THRESHOLD,
                            (lo, hi) -> {
                                for (int i = lo; i < hi; i++) fo[i] = (float) Math.sin(fx[i]);
                            });
            case COS ->
                    dispatch1D(
                            n,
                            PARALLEL_UNARY_EXP_THRESHOLD,
                            (lo, hi) -> {
                                for (int i = lo; i < hi; i++) fo[i] = (float) Math.cos(fx[i]);
                            });
            case TANH ->
                    dispatch1D(
                            n,
                            PARALLEL_UNARY_EXP_THRESHOLD,
                            (lo, hi) -> {
                                for (int i = lo; i < hi; i++) fo[i] = (float) Math.tanh(fx[i]);
                            });
            case SIGMOID ->
                    dispatch1D(
                            n,
                            PARALLEL_UNARY_EXP_THRESHOLD,
                            (lo, hi) -> {
                                for (int i = lo; i < hi; i++) fo[i] = fastSigmoidFloat(fx[i]);
                            });
            case SILU ->
                    dispatch1D(
                            n,
                            PARALLEL_UNARY_EXP_THRESHOLD,
                            (lo, hi) -> {
                                for (int i = lo; i < hi; i++) fo[i] = fastSiluFloat(fx[i]);
                            });
            case GELU ->
                    dispatch1D(
                            n,
                            PARALLEL_UNARY_EXP_THRESHOLD,
                            (lo, hi) -> {
                                for (int i = lo; i < hi; i++) fo[i] = fastGeluFloat(fx[i]);
                            });
        }
    }

    // ---------------------------------------------------------------- fused float kernels

    static Tensor evalFusedFloat(
            String[] ops,
            int[] leftRefs,
            int[] rightRefs,
            boolean[] isUnary,
            float[][] inArrs,
            float[] scalarInputs,
            boolean[] isScalarInput,
            TensorStorage outStore,
            Tensor reusedTarget,
            int[] shape,
            int len) {
        float[] outArr = outStore.floatArray();
        if (!tryFastFloatFused(
                ops,
                leftRefs,
                rightRefs,
                isUnary,
                inArrs,
                scalarInputs,
                isScalarInput,
                outArr,
                len)) {
            int nInputs = inArrs.length;
            int nSteps = ops.length;
            dispatch1D(
                    len,
                    PARALLEL_UNARY_EXP_THRESHOLD,
                    (lo, hi) -> {
                        double[] regs = new double[nInputs + nSteps];
                        for (int idx = lo; idx < hi; idx++) {
                            for (int i = 0; i < nInputs; i++) {
                                regs[i] = isScalarInput[i] ? scalarInputs[i] : inArrs[i][idx];
                            }
                            for (int s = 0; s < nSteps; s++) {
                                float lv = (float) regs[leftRefs[s]];
                                if (isUnary[s]) {
                                    regs[nInputs + s] = evalFloatUnaryOp(ops[s], lv);
                                } else {
                                    float rv = (float) regs[rightRefs[s]];
                                    regs[nInputs + s] = evalFloatBinaryOp(ops[s], lv, rv);
                                }
                            }
                            outArr[idx] = (float) regs[nInputs + nSteps - 1];
                        }
                    });
        }
        return reusedTarget != null
                ? reusedTarget
                : new Tensor(outStore, 0L, shape, Tensor.contiguousStrides(shape), true, false);
    }

    static boolean tryFastFloatFused(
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
                dispatch1D(
                        len,
                        PARALLEL_BINARY_THRESHOLD,
                        (lo, hi) -> {
                            for (int i = lo; i < hi; i++) {
                                outArr[i] = (a0[i] * s1) * a2[i];
                            }
                        });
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
                dispatch1D(
                        len,
                        PARALLEL_UNARY_EXP_THRESHOLD,
                        (lo, hi) -> {
                            for (int i = lo; i < hi; i++) {
                                outArr[i] = fastSiluFloat(a0[i]) * a1[i];
                            }
                        });
                return true;
            }
            // Pattern 3: (a - s).exp() — strict Math.exp preserved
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
                dispatch1D(
                        len,
                        PARALLEL_UNARY_EXP_THRESHOLD,
                        (lo, hi) -> {
                            for (int i = lo; i < hi; i++) {
                                outArr[i] = (float) Math.exp(a0[i] - s1);
                            }
                        });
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
                dispatch1D(
                        len,
                        PARALLEL_BINARY_THRESHOLD,
                        (lo, hi) -> {
                            for (int i = lo; i < hi; i++) {
                                outArr[i] = (a0[i] * s1) * (a2[i] + s3);
                            }
                        });
                return true;
            }
        }
        return false;
    }

    static void runBroadcast2DNormFloat(
            float[] xArr, float[] invArr, float[] wArr, float[] outArr, int rows, int cols) {
        int threshold =
                (long) rows * cols >= PARALLEL_BINARY_THRESHOLD && rows > 1 ? 1 : Integer.MAX_VALUE;
        dispatch1D(
                rows,
                threshold,
                (r0, r1) -> {
                    for (int r = r0; r < r1; r++) {
                        int base = r * cols;
                        float wr = wArr[r];
                        for (int c = 0; c < cols; c++) {
                            outArr[base + c] = (xArr[base + c] * invArr[c]) * wr;
                        }
                    }
                });
    }

    static float evalFloatUnaryOp(String op, float v) {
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
            case "SIGMOID" -> fastSigmoidFloat(v);
            case "SILU" -> fastSiluFloat(v);
            case "GELU" -> fastGeluFloat(v);
            default -> throw new TensorShapeException("Unknown fused unary op: " + op);
        };
    }

    static float evalFloatBinaryOp(String op, float a, float b) {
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

    // ---------------------------------------------------------------- reductions

    static void reduceAxis0Float(
            TensorBackend.ReduceOp op, float[] fa, float[] fo, int rows, int cols) {
        double invRows = (op == TensorBackend.ReduceOp.MEAN && rows > 0) ? (1.0 / rows) : 1.0;
        if ((long) rows * cols >= PARALLEL_BINARY_THRESHOLD && cols >= 16) {
            dispatch1D(
                    cols,
                    1,
                    (c0, c1) -> {
                        int span = c1 - c0;
                        double[] colAcc = new double[span];
                        for (int r = 0; r < rows; r++) {
                            int base = r * cols + c0;
                            for (int k = 0; k < span; k++) {
                                colAcc[k] += fa[base + k];
                            }
                        }
                        for (int k = 0; k < span; k++) {
                            fo[c0 + k] = (float) (colAcc[k] * invRows);
                        }
                    });
            return;
        }
        double[] colAcc = new double[cols];
        for (int r = 0; r < rows; r++) {
            int base = r * cols;
            for (int c = 0; c < cols; c++) {
                colAcc[c] += fa[base + c];
            }
        }
        for (int c = 0; c < cols; c++) {
            fo[c] = (float) (colAcc[c] * invRows);
        }
    }

    static int argmaxContiguousFloat(float[] fa, int n) {
        int threads = SpinPool.INSTANCE.prefillThreads();
        if (n >= PARALLEL_BINARY_THRESHOLD && threads > 1) {
            int activeMax = Math.min(n, threads);
            float[] bestVals = new float[activeMax];
            int[] bestIdxs = new int[activeMax];
            int[] used = new int[1];
            SpinPool.INSTANCE.run(
                    activeMax,
                    (wid, active) -> {
                        if (wid == 0) {
                            used[0] = active;
                        }
                        int lo = (int) (((long) wid * n) / active);
                        int hi = (int) (((long) (wid + 1) * n) / active);
                        if (lo < hi) {
                            int bi = lo;
                            float bv = fa[lo];
                            for (int i = lo + 1; i < hi; i++) {
                                float v = fa[i];
                                if (v > bv) {
                                    bv = v;
                                    bi = i;
                                }
                            }
                            bestVals[wid] = bv;
                            bestIdxs[wid] = bi;
                        }
                    });
            int active = used[0];
            int bestIdx = bestIdxs[0];
            float bestVal = bestVals[0];
            for (int w = 1; w < active; w++) {
                float v = bestVals[w];
                int idx = bestIdxs[w];
                if (v > bestVal) {
                    bestVal = v;
                    bestIdx = idx;
                }
            }
            return bestIdx;
        }
        int bestIdx = 0;
        float bestVal = fa[0];
        for (int i = 1; i < n; i++) {
            float v = fa[i];
            if (v > bestVal) {
                bestVal = v;
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    // ---------------------------------------------------------------- single-pass norm & softmax

    static Tensor rmsNorm(
            Tensor x,
            Tensor weight,
            double eps,
            int[] axes,
            boolean keepDims,
            boolean addsOne,
            boolean divMode) {
        int rank = x.rank();
        int[] normAxes = normalizeAxesList(axes, rank);
        if (x.dtype() == DType.FLOAT
                && x.isContiguous()
                && x.offset() == 0L
                && x.storage().isMutableDenseArray()
                && isContiguousFloatOrNull(weight)) {
            int[] shape = x.shapeInternal();
            if (rank == 1 && (normAxes.length == 0 || (normAxes.length == 1 && normAxes[0] == 0))) {
                int n = shape[0];
                if (n > 0 && (weight == null || (weight.rank() == 1 && weight.dim(0) == n))) {
                    float[] xArr = x.storage().floatArray();
                    float[] wArr = weight != null ? weight.storage().floatArray() : null;
                    TensorStorage outStore = TensorStorage.allocateDense(DType.FLOAT, n);
                    float[] outArr = outStore.floatArray();
                    rmsNorm1D(xArr, wArr, outArr, n, (float) eps, addsOne, divMode);
                    return new Tensor(
                            outStore,
                            0L,
                            shape.clone(),
                            Tensor.contiguousStrides(shape),
                            true,
                            false);
                }
            } else if (rank == 2 && normAxes.length == 1) {
                int rows = shape[0];
                int cols = shape[1];
                int ax = normAxes[0];
                if (rows > 0 && cols > 0 && ax == 0 && isAxis0Weight(weight, rows)) {
                    float[] xArr = x.storage().floatArray();
                    float[] wArr = weight != null ? weight.storage().floatArray() : null;
                    TensorStorage outStore = TensorStorage.allocateDense(DType.FLOAT, rows * cols);
                    float[] outArr = outStore.floatArray();
                    rmsNorm2DAxis0(xArr, wArr, outArr, rows, cols, (float) eps, addsOne, divMode);
                    return new Tensor(
                            outStore,
                            0L,
                            shape.clone(),
                            Tensor.contiguousStrides(shape),
                            true,
                            false);
                }
                if (rows > 0 && cols > 0 && ax == 1 && isAxis1Weight(weight, cols)) {
                    float[] xArr = x.storage().floatArray();
                    float[] wArr = weight != null ? weight.storage().floatArray() : null;
                    TensorStorage outStore = TensorStorage.allocateDense(DType.FLOAT, rows * cols);
                    float[] outArr = outStore.floatArray();
                    rmsNorm2DAxis1(xArr, wArr, outArr, rows, cols, (float) eps, addsOne, divMode);
                    return new Tensor(
                            outStore,
                            0L,
                            shape.clone(),
                            Tensor.contiguousStrides(shape),
                            true,
                            false);
                }
            }
        }
        return evalUnfusedRmsNorm(x, weight, eps, axes, addsOne, divMode);
    }

    private static void rmsNorm1D(
            float[] xArr,
            float[] wArr,
            float[] outArr,
            int n,
            float epsF,
            boolean addsOne,
            boolean divMode) {
        double sumSq = 0.0;
        for (int i = 0; i < n; i++) {
            float xv = xArr[i];
            float sq = xv * xv;
            sumSq += sq;
        }
        float sqFloat = (float) (sumSq / n);
        float denomArg = sqFloat + epsF;
        float scale = divMode ? (float) Math.sqrt(denomArg) : (float) (1.0 / Math.sqrt(denomArg));
        dispatch1D(
                n,
                PARALLEL_BINARY_THRESHOLD,
                (lo, hi) -> {
                    if (wArr == null) {
                        if (divMode) {
                            for (int i = lo; i < hi; i++) outArr[i] = xArr[i] / scale;
                        } else {
                            for (int i = lo; i < hi; i++) outArr[i] = xArr[i] * scale;
                        }
                    } else if (addsOne) {
                        if (divMode) {
                            for (int i = lo; i < hi; i++) {
                                outArr[i] = (xArr[i] / scale) * (wArr[i] + 1.0f);
                            }
                        } else {
                            for (int i = lo; i < hi; i++) {
                                outArr[i] = (xArr[i] * scale) * (wArr[i] + 1.0f);
                            }
                        }
                    } else {
                        if (divMode) {
                            for (int i = lo; i < hi; i++) outArr[i] = (xArr[i] / scale) * wArr[i];
                        } else {
                            for (int i = lo; i < hi; i++) outArr[i] = (xArr[i] * scale) * wArr[i];
                        }
                    }
                });
    }

    private static void rmsNorm2DAxis0(
            float[] xArr,
            float[] wArr,
            float[] outArr,
            int rows,
            int cols,
            float epsF,
            boolean addsOne,
            boolean divMode) {
        double invRows = 1.0 / rows;
        int threshold =
                ((long) rows * cols >= PARALLEL_BINARY_THRESHOLD && cols >= 16)
                        ? 1
                        : Integer.MAX_VALUE;
        dispatch1D(
                cols,
                threshold,
                (c0, c1) -> {
                    int span = c1 - c0;
                    double[] colAcc = new double[span];
                    for (int r = 0; r < rows; r++) {
                        int base = r * cols + c0;
                        for (int k = 0; k < span; k++) {
                            float xv = xArr[base + k];
                            float sq = xv * xv;
                            colAcc[k] += sq;
                        }
                    }
                    float[] scales = new float[span];
                    for (int k = 0; k < span; k++) {
                        float sqFloat = (float) (colAcc[k] * invRows);
                        float denomArg = sqFloat + epsF;
                        scales[k] =
                                divMode
                                        ? (float) Math.sqrt(denomArg)
                                        : (float) (1.0 / Math.sqrt(denomArg));
                    }
                    for (int r = 0; r < rows; r++) {
                        int base = r * cols + c0;
                        if (wArr == null) {
                            if (divMode) {
                                for (int k = 0; k < span; k++) {
                                    outArr[base + k] = xArr[base + k] / scales[k];
                                }
                            } else {
                                for (int k = 0; k < span; k++) {
                                    outArr[base + k] = xArr[base + k] * scales[k];
                                }
                            }
                        } else {
                            float wr = addsOne ? (wArr[r] + 1.0f) : wArr[r];
                            if (divMode) {
                                for (int k = 0; k < span; k++) {
                                    outArr[base + k] = (xArr[base + k] / scales[k]) * wr;
                                }
                            } else {
                                for (int k = 0; k < span; k++) {
                                    outArr[base + k] = (xArr[base + k] * scales[k]) * wr;
                                }
                            }
                        }
                    }
                });
    }

    private static void rmsNorm2DAxis1(
            float[] xArr,
            float[] wArr,
            float[] outArr,
            int rows,
            int cols,
            float epsF,
            boolean addsOne,
            boolean divMode) {
        int threshold =
                ((long) rows * cols >= PARALLEL_BINARY_THRESHOLD && rows > 1)
                        ? 1
                        : Integer.MAX_VALUE;
        dispatch1D(
                rows,
                threshold,
                (r0, r1) -> {
                    for (int r = r0; r < r1; r++) {
                        int base = r * cols;
                        double sumSq = 0.0;
                        for (int c = 0; c < cols; c++) {
                            float xv = xArr[base + c];
                            float sq = xv * xv;
                            sumSq += sq;
                        }
                        float sqFloat = (float) (sumSq / cols);
                        float denomArg = sqFloat + epsF;
                        float scale =
                                divMode
                                        ? (float) Math.sqrt(denomArg)
                                        : (float) (1.0 / Math.sqrt(denomArg));
                        if (wArr == null) {
                            if (divMode) {
                                for (int c = 0; c < cols; c++) {
                                    outArr[base + c] = xArr[base + c] / scale;
                                }
                            } else {
                                for (int c = 0; c < cols; c++) {
                                    outArr[base + c] = xArr[base + c] * scale;
                                }
                            }
                        } else if (addsOne) {
                            if (divMode) {
                                for (int c = 0; c < cols; c++) {
                                    outArr[base + c] = (xArr[base + c] / scale) * (wArr[c] + 1.0f);
                                }
                            } else {
                                for (int c = 0; c < cols; c++) {
                                    outArr[base + c] = (xArr[base + c] * scale) * (wArr[c] + 1.0f);
                                }
                            }
                        } else {
                            if (divMode) {
                                for (int c = 0; c < cols; c++) {
                                    outArr[base + c] = (xArr[base + c] / scale) * wArr[c];
                                }
                            } else {
                                for (int c = 0; c < cols; c++) {
                                    outArr[base + c] = (xArr[base + c] * scale) * wArr[c];
                                }
                            }
                        }
                    }
                });
    }

    private static Tensor evalUnfusedRmsNorm(
            Tensor x, Tensor weight, double eps, int[] axes, boolean addsOne, boolean divMode) {
        Tensor sq = x.mul(x).mean(axes, true);
        Tensor denomArg = sq.addScalar(eps);
        Tensor norm = divMode ? x.div(denomArg.sqrt()) : x.mul(denomArg.rsqrt());
        if (weight == null) {
            return norm;
        }
        Tensor wEff = addsOne ? weight.addScalar(1.0) : weight;
        if (x.rank() == 2 && axes != null && axes.length == 1) {
            int ax = Tensor.normalizeAxis(axes[0], 2);
            if (ax == 0 && wEff.rank() == 1) {
                wEff = wEff.unsqueeze(1);
            }
        }
        return norm.mul(wEff);
    }

    static Tensor layerNorm(
            Tensor x,
            Tensor weight,
            Tensor bias,
            double eps,
            int[] axes,
            boolean keepDims,
            boolean divMode) {
        int rank = x.rank();
        int[] normAxes = normalizeAxesList(axes, rank);
        if (x.dtype() == DType.FLOAT
                && x.isContiguous()
                && x.offset() == 0L
                && x.storage().isMutableDenseArray()
                && isContiguousFloatOrNull(weight)
                && isContiguousFloatOrNull(bias)) {
            int[] shape = x.shapeInternal();
            if (rank == 1 && (normAxes.length == 0 || (normAxes.length == 1 && normAxes[0] == 0))) {
                int n = shape[0];
                if (n > 0
                        && (weight == null || (weight.rank() == 1 && weight.dim(0) == n))
                        && (bias == null || (bias.rank() == 1 && bias.dim(0) == n))) {
                    float[] xArr = x.storage().floatArray();
                    float[] wArr = weight != null ? weight.storage().floatArray() : null;
                    float[] bArr = bias != null ? bias.storage().floatArray() : null;
                    TensorStorage outStore = TensorStorage.allocateDense(DType.FLOAT, n);
                    layerNorm1D(xArr, wArr, bArr, outStore.floatArray(), n, (float) eps, divMode);
                    return new Tensor(
                            outStore,
                            0L,
                            shape.clone(),
                            Tensor.contiguousStrides(shape),
                            true,
                            false);
                }
            } else if (rank == 2 && normAxes.length == 1) {
                int rows = shape[0];
                int cols = shape[1];
                int ax = normAxes[0];
                if (rows > 0
                        && cols > 0
                        && ax == 0
                        && isAxis0Weight(weight, rows)
                        && isAxis0Weight(bias, rows)) {
                    float[] xArr = x.storage().floatArray();
                    float[] wArr = weight != null ? weight.storage().floatArray() : null;
                    float[] bArr = bias != null ? bias.storage().floatArray() : null;
                    TensorStorage outStore = TensorStorage.allocateDense(DType.FLOAT, rows * cols);
                    layerNorm2DAxis0(
                            xArr,
                            wArr,
                            bArr,
                            outStore.floatArray(),
                            rows,
                            cols,
                            (float) eps,
                            divMode);
                    return new Tensor(
                            outStore,
                            0L,
                            shape.clone(),
                            Tensor.contiguousStrides(shape),
                            true,
                            false);
                }
                if (rows > 0
                        && cols > 0
                        && ax == 1
                        && isAxis1Weight(weight, cols)
                        && isAxis1Weight(bias, cols)) {
                    float[] xArr = x.storage().floatArray();
                    float[] wArr = weight != null ? weight.storage().floatArray() : null;
                    float[] bArr = bias != null ? bias.storage().floatArray() : null;
                    TensorStorage outStore = TensorStorage.allocateDense(DType.FLOAT, rows * cols);
                    layerNorm2DAxis1(
                            xArr,
                            wArr,
                            bArr,
                            outStore.floatArray(),
                            rows,
                            cols,
                            (float) eps,
                            divMode);
                    return new Tensor(
                            outStore,
                            0L,
                            shape.clone(),
                            Tensor.contiguousStrides(shape),
                            true,
                            false);
                }
            }
        }
        return evalUnfusedLayerNorm(x, weight, bias, eps, axes, divMode);
    }

    private static void layerNorm1D(
            float[] xArr,
            float[] wArr,
            float[] bArr,
            float[] outArr,
            int n,
            float epsF,
            boolean divMode) {
        double sum = 0.0;
        for (int i = 0; i < n; i++) {
            sum += xArr[i];
        }
        float mean = (float) (sum / n);
        double sumSq = 0.0;
        for (int i = 0; i < n; i++) {
            float d = xArr[i] - mean;
            float sq = d * d;
            sumSq += sq;
        }
        float varFloat = (float) (sumSq / n);
        float denomArg = varFloat + epsF;
        float scale = divMode ? (float) Math.sqrt(denomArg) : (float) (1.0 / Math.sqrt(denomArg));
        dispatch1D(
                n,
                PARALLEL_BINARY_THRESHOLD,
                (lo, hi) -> {
                    for (int i = lo; i < hi; i++) {
                        float d = xArr[i] - mean;
                        float val = divMode ? (d / scale) : (d * scale);
                        if (wArr != null) {
                            val = val * wArr[i];
                        }
                        if (bArr != null) {
                            val = val + bArr[i];
                        }
                        outArr[i] = val;
                    }
                });
    }

    private static void layerNorm2DAxis0(
            float[] xArr,
            float[] wArr,
            float[] bArr,
            float[] outArr,
            int rows,
            int cols,
            float epsF,
            boolean divMode) {
        double invRows = 1.0 / rows;
        int threshold =
                ((long) rows * cols >= PARALLEL_BINARY_THRESHOLD && cols >= 16)
                        ? 1
                        : Integer.MAX_VALUE;
        dispatch1D(
                cols,
                threshold,
                (c0, c1) -> {
                    int span = c1 - c0;
                    double[] sumAcc = new double[span];
                    for (int r = 0; r < rows; r++) {
                        int base = r * cols + c0;
                        for (int k = 0; k < span; k++) {
                            sumAcc[k] += xArr[base + k];
                        }
                    }
                    float[] means = new float[span];
                    for (int k = 0; k < span; k++) {
                        means[k] = (float) (sumAcc[k] * invRows);
                    }
                    double[] sqAcc = new double[span];
                    for (int r = 0; r < rows; r++) {
                        int base = r * cols + c0;
                        for (int k = 0; k < span; k++) {
                            float d = xArr[base + k] - means[k];
                            float sq = d * d;
                            sqAcc[k] += sq;
                        }
                    }
                    float[] scales = new float[span];
                    for (int k = 0; k < span; k++) {
                        float varFloat = (float) (sqAcc[k] * invRows);
                        float denomArg = varFloat + epsF;
                        scales[k] =
                                divMode
                                        ? (float) Math.sqrt(denomArg)
                                        : (float) (1.0 / Math.sqrt(denomArg));
                    }
                    for (int r = 0; r < rows; r++) {
                        int base = r * cols + c0;
                        if (wArr == null && bArr == null) {
                            for (int k = 0; k < span; k++) {
                                float d = xArr[base + k] - means[k];
                                outArr[base + k] = divMode ? (d / scales[k]) : (d * scales[k]);
                            }
                        } else if (wArr != null && bArr == null) {
                            float wr = wArr[r];
                            for (int k = 0; k < span; k++) {
                                float d = xArr[base + k] - means[k];
                                outArr[base + k] =
                                        (divMode ? (d / scales[k]) : (d * scales[k])) * wr;
                            }
                        } else if (wArr == null) {
                            float br = bArr[r];
                            for (int k = 0; k < span; k++) {
                                float d = xArr[base + k] - means[k];
                                outArr[base + k] =
                                        (divMode ? (d / scales[k]) : (d * scales[k])) + br;
                            }
                        } else {
                            float wr = wArr[r];
                            float br = bArr[r];
                            for (int k = 0; k < span; k++) {
                                float d = xArr[base + k] - means[k];
                                outArr[base + k] =
                                        (divMode ? (d / scales[k]) : (d * scales[k])) * wr + br;
                            }
                        }
                    }
                });
    }

    private static void layerNorm2DAxis1(
            float[] xArr,
            float[] wArr,
            float[] bArr,
            float[] outArr,
            int rows,
            int cols,
            float epsF,
            boolean divMode) {
        int threshold =
                ((long) rows * cols >= PARALLEL_BINARY_THRESHOLD && rows > 1)
                        ? 1
                        : Integer.MAX_VALUE;
        dispatch1D(
                rows,
                threshold,
                (r0, r1) -> {
                    for (int r = r0; r < r1; r++) {
                        int base = r * cols;
                        double sum = 0.0;
                        for (int c = 0; c < cols; c++) {
                            sum += xArr[base + c];
                        }
                        float mean = (float) (sum / cols);
                        double sumSq = 0.0;
                        for (int c = 0; c < cols; c++) {
                            float d = xArr[base + c] - mean;
                            float sq = d * d;
                            sumSq += sq;
                        }
                        float varFloat = (float) (sumSq / cols);
                        float denomArg = varFloat + epsF;
                        float scale =
                                divMode
                                        ? (float) Math.sqrt(denomArg)
                                        : (float) (1.0 / Math.sqrt(denomArg));
                        for (int c = 0; c < cols; c++) {
                            float d = xArr[base + c] - mean;
                            float val = divMode ? (d / scale) : (d * scale);
                            if (wArr != null) {
                                val = val * wArr[c];
                            }
                            if (bArr != null) {
                                val = val + bArr[c];
                            }
                            outArr[base + c] = val;
                        }
                    }
                });
    }

    private static Tensor evalUnfusedLayerNorm(
            Tensor x, Tensor weight, Tensor bias, double eps, int[] axes, boolean divMode) {
        Tensor diff = x.sub(x.mean(axes, true));
        Tensor var = diff.mul(diff).mean(axes, true);
        Tensor denomArg = var.addScalar(eps);
        Tensor norm = divMode ? diff.div(denomArg.sqrt()) : diff.mul(denomArg.rsqrt());
        Tensor out = norm;
        if (weight != null) {
            Tensor wEff = weight;
            if (x.rank() == 2 && axes != null && axes.length == 1) {
                int ax = Tensor.normalizeAxis(axes[0], 2);
                if (ax == 0 && wEff.rank() == 1) {
                    wEff = wEff.unsqueeze(1);
                }
            }
            out = out.mul(wEff);
        }
        if (bias != null) {
            Tensor bEff = bias;
            if (x.rank() == 2 && axes != null && axes.length == 1) {
                int ax = Tensor.normalizeAxis(axes[0], 2);
                if (ax == 0 && bEff.rank() == 1) {
                    bEff = bEff.unsqueeze(1);
                }
            }
            out = out.add(bEff);
        }
        return out;
    }

    /**
     * Single-pass softmax preserving exact {@link Math#exp} and {@code TensorShapeException("Cannot
     * compute MAX over empty axis")} parity across all Babble execution modes ({@code BIP076-D6}).
     */
    static Tensor softmax(Tensor x, int[] axes, boolean keepDims) {
        int rank = x.rank();
        int[] shape = x.shapeInternal();
        int[] normAxes = normalizeAxesList(axes, rank);
        long reduceCount = 1L;
        if (normAxes.length == 0) {
            for (int d : shape) reduceCount *= d;
        } else {
            boolean[] seen = new boolean[rank];
            for (int a : normAxes) {
                if (!seen[a]) {
                    seen[a] = true;
                    reduceCount *= shape[a];
                }
            }
        }
        if (reduceCount == 0L) {
            throw new TensorShapeException("Cannot compute MAX over empty axis");
        }
        if (x.dtype() == DType.FLOAT
                && x.isContiguous()
                && x.offset() == 0L
                && x.storage().isMutableDenseArray()) {
            if (rank == 1 && (normAxes.length == 0 || (normAxes.length == 1 && normAxes[0] == 0))) {
                int n = shape[0];
                float[] xArr = x.storage().floatArray();
                TensorStorage outStore = TensorStorage.allocateDense(DType.FLOAT, n);
                float[] outArr = outStore.floatArray();
                softmax1D(xArr, outArr, n);
                return new Tensor(
                        outStore, 0L, shape.clone(), Tensor.contiguousStrides(shape), true, false);
            }
            if (rank == 2 && normAxes.length == 1) {
                int rows = shape[0];
                int cols = shape[1];
                int ax = normAxes[0];
                if (ax == 1) {
                    float[] xArr = x.storage().floatArray();
                    TensorStorage outStore = TensorStorage.allocateDense(DType.FLOAT, rows * cols);
                    softmax2DAxis1(xArr, outStore.floatArray(), rows, cols);
                    return new Tensor(
                            outStore,
                            0L,
                            shape.clone(),
                            Tensor.contiguousStrides(shape),
                            true,
                            false);
                }
                if (ax == 0) {
                    float[] xArr = x.storage().floatArray();
                    TensorStorage outStore = TensorStorage.allocateDense(DType.FLOAT, rows * cols);
                    softmax2DAxis0(xArr, outStore.floatArray(), rows, cols);
                    return new Tensor(
                            outStore,
                            0L,
                            shape.clone(),
                            Tensor.contiguousStrides(shape),
                            true,
                            false);
                }
            }
        }
        Tensor shifted = x.sub(x.max(axes, true));
        Tensor exps = shifted.exp();
        return exps.div(exps.sum(axes, true));
    }

    private static void softmax1D(float[] xArr, float[] outArr, int n) {
        double m = xArr[0];
        for (int i = 1; i < n; i++) {
            float v = xArr[i];
            if (v > m || Double.isNaN(v)) {
                m = v;
            }
        }
        float maxF = (float) m;
        double sum = 0.0;
        for (int i = 0; i < n; i++) {
            float e = (float) Math.exp(xArr[i] - maxF);
            outArr[i] = e;
            sum += e;
        }
        float sumF = (float) sum;
        dispatch1D(
                n,
                PARALLEL_BINARY_THRESHOLD,
                (lo, hi) -> {
                    for (int i = lo; i < hi; i++) {
                        outArr[i] = outArr[i] / sumF;
                    }
                });
    }

    private static void softmax2DAxis1(float[] xArr, float[] outArr, int rows, int cols) {
        int threshold =
                ((long) rows * cols >= PARALLEL_UNARY_EXP_THRESHOLD && rows > 1)
                        ? 1
                        : Integer.MAX_VALUE;
        dispatch1D(
                rows,
                threshold,
                (r0, r1) -> {
                    for (int r = r0; r < r1; r++) {
                        int base = r * cols;
                        double m = xArr[base];
                        for (int c = 1; c < cols; c++) {
                            float v = xArr[base + c];
                            if (v > m || Double.isNaN(v)) {
                                m = v;
                            }
                        }
                        float maxF = (float) m;
                        double sum = 0.0;
                        for (int c = 0; c < cols; c++) {
                            float e = (float) Math.exp(xArr[base + c] - maxF);
                            outArr[base + c] = e;
                            sum += e;
                        }
                        float sumF = (float) sum;
                        for (int c = 0; c < cols; c++) {
                            outArr[base + c] = outArr[base + c] / sumF;
                        }
                    }
                });
    }

    private static void softmax2DAxis0(float[] xArr, float[] outArr, int rows, int cols) {
        int threshold =
                ((long) rows * cols >= PARALLEL_UNARY_EXP_THRESHOLD && cols >= 16)
                        ? 1
                        : Integer.MAX_VALUE;
        dispatch1D(
                cols,
                threshold,
                (c0, c1) -> {
                    int span = c1 - c0;
                    double[] maxAcc = new double[span];
                    for (int k = 0; k < span; k++) {
                        maxAcc[k] = xArr[c0 + k];
                    }
                    for (int r = 1; r < rows; r++) {
                        int base = r * cols + c0;
                        for (int k = 0; k < span; k++) {
                            float v = xArr[base + k];
                            if (v > maxAcc[k] || Double.isNaN(v)) {
                                maxAcc[k] = v;
                            }
                        }
                    }
                    float[] maxF = new float[span];
                    for (int k = 0; k < span; k++) {
                        maxF[k] = (float) maxAcc[k];
                    }
                    double[] sumAcc = new double[span];
                    for (int r = 0; r < rows; r++) {
                        int base = r * cols + c0;
                        for (int k = 0; k < span; k++) {
                            float e = (float) Math.exp(xArr[base + k] - maxF[k]);
                            outArr[base + k] = e;
                            sumAcc[k] += e;
                        }
                    }
                    float[] sumF = new float[span];
                    for (int k = 0; k < span; k++) {
                        sumF[k] = (float) sumAcc[k];
                    }
                    for (int r = 0; r < rows; r++) {
                        int base = r * cols + c0;
                        for (int k = 0; k < span; k++) {
                            outArr[base + k] = outArr[base + k] / sumF[k];
                        }
                    }
                });
    }

    // ---------------------------------------------------------------- parallel quantized
    // matmulMulti

    static Tensor[] tryQuantizedMatmulMulti(Tensor[] weights, Tensor x) {
        int nMat = weights.length;
        boolean is1D = x.rank() == 1;
        int k = x.dim(0);
        int n = is1D ? 1 : x.dim(1);

        MappedRegion[] regions = new MappedRegion[nMat];
        long[] baseBytes = new long[nMat];
        StorageFormat[] fmts = new StorageFormat[nMat];
        long[] elemOffsets = new long[nMat];
        int[] ms = new int[nMat];
        float[][] outs = new float[nMat][];
        int totalRows = 0;
        boolean needSubSums = false;

        for (int i = 0; i < nMat; i++) {
            Tensor w = weights[i];
            if (w.dtype() != DType.FLOAT || w.rank() != 2 || w.dim(1) != k) {
                return null;
            }
            long[] st = w.stridesInternal();
            StorageFormat fmt = w.storage().format();
            if (!fmt.isMmap() || st[0] != (long) k || st[1] != 1L) {
                return null;
            }
            regions[i] = w.storage().mapped();
            baseBytes[i] = w.storage().mappedByteOffset();
            fmts[i] = fmt;
            elemOffsets[i] = w.offset();
            ms[i] = w.dim(0);
            outs[i] = new float[ms[i] * n];
            totalRows += ms[i];
            if ((fmt == StorageFormat.Q4_K || fmt == StorageFormat.Q5_K) && (k % 256 == 0)) {
                needSubSums = true;
            }
        }

        Tensor xContig = x.contiguous();
        float[] xFloat = xContig.storage().floatArray();
        float[] rhs;
        if (n == 1) {
            rhs = xFloat;
        } else {
            rhs = new float[n * k];
            for (int col = 0; col < n; col++) {
                int dst = col * k;
                for (int p = 0; p < k; p++) {
                    rhs[dst + p] = xFloat[p * n + col];
                }
            }
        }
        float[][] colSubSums = null;
        if (needSubSums) {
            colSubSums = new float[n][];
            for (int col = 0; col < n; col++) {
                colSubSums[col] = QuantizationKernels.computeSubBlockSums(rhs, col * k, k);
            }
        }

        final float[][] fSub = colSubSums;
        long work = (long) totalRows * (long) n * (long) k;
        if (work >= PARALLEL_MATMUL_WORK_THRESHOLD && totalRows >= 64) {
            int nt =
                    n == 1 ? SpinPool.INSTANCE.decodeThreads() : SpinPool.INSTANCE.prefillThreads();
            SpinPool.INSTANCE.run(
                    Math.min(totalRows, nt),
                    (wid, active) -> {
                        for (int gi = 0; gi < nMat; gi++) {
                            int m = ms[gi];
                            int r0 = (wid * m) / active;
                            int r1 = ((wid + 1) * m) / active;
                            if (r0 >= r1) continue;
                            MappedRegion reg = regions[gi];
                            long baseByte = baseBytes[gi];
                            StorageFormat fmt = fmts[gi];
                            long off = elemOffsets[gi];
                            float[] dst = outs[gi];
                            for (int row = r0; row < r1; row++) {
                                long wRowStart = off + (long) row * k;
                                int outBase = row * n;
                                for (int col = 0; col < n; col++) {
                                    dst[outBase + col] =
                                            QuantizationKernels.dotRowFloat(
                                                    reg,
                                                    baseByte,
                                                    fmt,
                                                    wRowStart,
                                                    rhs,
                                                    col * k,
                                                    k,
                                                    fSub != null
                                                                    && (fmt == StorageFormat.Q4_K
                                                                            || fmt
                                                                                    == StorageFormat
                                                                                            .Q5_K)
                                                            ? fSub[col]
                                                            : null);
                                }
                            }
                        }
                    });
        } else {
            for (int gi = 0; gi < nMat; gi++) {
                int m = ms[gi];
                MappedRegion reg = regions[gi];
                long baseByte = baseBytes[gi];
                StorageFormat fmt = fmts[gi];
                long off = elemOffsets[gi];
                float[] dst = outs[gi];
                for (int row = 0; row < m; row++) {
                    long wRowStart = off + (long) row * k;
                    int outBase = row * n;
                    for (int col = 0; col < n; col++) {
                        dst[outBase + col] =
                                QuantizationKernels.dotRowFloat(
                                        reg,
                                        baseByte,
                                        fmt,
                                        wRowStart,
                                        rhs,
                                        col * k,
                                        k,
                                        fSub != null
                                                        && (fmt == StorageFormat.Q4_K
                                                                || fmt == StorageFormat.Q5_K)
                                                ? fSub[col]
                                                : null);
                    }
                }
            }
        }

        Tensor[] result = new Tensor[nMat];
        for (int i = 0; i < nMat; i++) {
            result[i] =
                    is1D
                            ? Tensor.fromUnique(DType.FLOAT, outs[i], ms[i])
                            : Tensor.fromUnique(DType.FLOAT, outs[i], ms[i], n);
        }
        return result;
    }

    // ---------------------------------------------------------------- helpers

    private static int[] normalizeAxesList(int[] axes, int rank) {
        if (axes == null || axes.length == 0) {
            return new int[0];
        }
        int[] out = new int[axes.length];
        for (int i = 0; i < axes.length; i++) {
            out[i] = Tensor.normalizeAxis(axes[i], rank);
        }
        return out;
    }

    private static boolean isContiguousFloatOrNull(Tensor t) {
        return t == null
                || (t.dtype() == DType.FLOAT
                        && t.isContiguous()
                        && t.offset() == 0L
                        && t.storage().isMutableDenseArray());
    }

    private static boolean isAxis0Weight(Tensor w, int rows) {
        if (w == null) return true;
        return (w.rank() == 1 && w.dim(0) == rows)
                || (w.rank() == 2 && w.dim(0) == rows && w.dim(1) == 1);
    }

    private static boolean isAxis1Weight(Tensor w, int cols) {
        if (w == null) return true;
        return (w.rank() == 1 && w.dim(0) == cols)
                || (w.rank() == 2 && w.dim(0) == 1 && w.dim(1) == cols);
    }
}
