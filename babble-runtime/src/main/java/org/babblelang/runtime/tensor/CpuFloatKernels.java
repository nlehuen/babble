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
    interface RangeAction {
        void run(int lo, int hi);
    }

    private CpuFloatKernels() {}

    private static int preferredThreads() {
        String pre = System.getProperty("babble.vector.prefillThreads");
        String all = System.getProperty("babble.vector.threads");
        if ((pre != null && !pre.isBlank()) || (all != null && !all.isBlank())) {
            return SpinPool.INSTANCE.prefillThreads();
        }
        return SpinPool.INSTANCE.nativeDecodeThreads();
    }

    private static void dispatch1D(int n, int threshold, RangeAction action) {
        int threads = preferredThreads();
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

    /**
     * Dispatches 2-D axis-0 column work in 16-float (64-byte cache-line) aligned column stripes so
     * concurrent threads never false-share cache lines on small-batch prefill ({@code cols < 64}).
     */
    static void dispatchAlignedCols(int cols, long totalElems, int threshold, RangeAction action) {
        int threads = preferredThreads();
        int blocks = cols / 16;
        if (totalElems >= threshold && blocks >= 4 && threads > 1) {
            int nt = Math.min(blocks, threads);
            SpinPool.INSTANCE.run(
                    nt,
                    (wid, active) -> {
                        int b0 = (wid * blocks) / active;
                        int b1 = ((wid + 1) * blocks) / active;
                        int c0 = b0 * 16;
                        int c1 = (wid + 1 == active) ? cols : (b1 * 16);
                        if (c0 < c1) {
                            action.run(c0, c1);
                        }
                    });
        } else {
            action.run(0, cols);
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
        float xc = x < -104.0f ? -104.0f : (x > 89.0f ? 89.0f : x);
        float nf = (xc * 1.442695f + 12582912.0f) - 12582912.0f;
        int nInt = (int) nf;
        float r = xc + nf * -0.69314575f;
        r = r + nf * -0.0000014286068f;
        float r2 = r * r;
        float p01 = 1.0f + r;
        float p23 = 0.5f + 0.16666667f * r;
        float p45 = 0.041666668f + 0.008333334f * r;
        float p = (p01 + p23 * r2) + (p45 + 0.0013888889f * r2) * (r2 * r2);
        int k1 = nInt >> 1;
        int k2 = nInt - k1;
        float s1 = Float.intBitsToFloat((k1 + 127) << 23);
        float s2 = Float.intBitsToFloat((k2 + 127) << 23);
        return (p * s1) * s2;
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

    private static boolean isBroadcast2DRow(Tensor t, int rows, int cols) {
        int[] s = t.shapeInternal();
        if (s[0] == 1 && s[1] == cols && t.isContiguous()) {
            return true;
        }
        long[] st = t.stridesInternal();
        return s[0] == rows && s[1] == cols && st[0] == 0L && st[1] == 1L;
    }

    private static boolean isBroadcast2DCol(Tensor t, int rows, int cols) {
        int[] s = t.shapeInternal();
        if (s[0] == rows && s[1] == 1 && t.isContiguous()) {
            return true;
        }
        long[] st = t.stridesInternal();
        return s[0] == rows && s[1] == cols && st[0] == 1L && st[1] == 0L;
    }

    private static boolean isBroadcast3DAxis0(Tensor t, int d0, int d1, int d2) {
        int[] s = t.shapeInternal();
        if (s[0] == 1 && s[1] == d1 && s[2] == d2 && t.isContiguous()) {
            return true;
        }
        long[] st = t.stridesInternal();
        return s[0] == d0
                && s[1] == d1
                && s[2] == d2
                && st[0] == 0L
                && st[1] == (long) d2
                && st[2] == 1L;
    }

    static boolean tryBinaryBroadcast2DFloat(
            TensorBackend.BinaryOp op, Tensor a, Tensor b, TensorStorage outStore, int[] outShape) {
        if (a.dtype() != DType.FLOAT
                || b.dtype() != DType.FLOAT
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
        if (outShape.length == 3 && a.rank() == 3 && b.rank() == 3) {
            int d0 = outShape[0];
            int d1 = outShape[1];
            int d2 = outShape[2];
            int[] sa = a.shapeInternal();
            int[] sb = b.shapeInternal();
            boolean aFull = a.isContiguous() && sa[0] == d0 && sa[1] == d1 && sa[2] == d2;
            boolean bFull = b.isContiguous() && sb[0] == d0 && sb[1] == d1 && sb[2] == d2;
            if (aFull && isBroadcast3DAxis0(b, d0, d1, d2)) {
                runBroadcast2DRow(
                        op,
                        a.storage().floatArray(),
                        b.storage().floatArray(),
                        outStore.floatArray(),
                        d0,
                        d1 * d2,
                        false);
                return true;
            }
            if (bFull && isBroadcast3DAxis0(a, d0, d1, d2)) {
                runBroadcast2DRow(
                        op,
                        b.storage().floatArray(),
                        a.storage().floatArray(),
                        outStore.floatArray(),
                        d0,
                        d1 * d2,
                        true);
                return true;
            }
            return false;
        }
        if (outShape.length != 2 || a.rank() != 2 || b.rank() != 2) {
            return false;
        }
        int rows = outShape[0];
        int cols = outShape[1];
        int[] sa = a.shapeInternal();
        int[] sb = b.shapeInternal();
        float[] fa = a.storage().floatArray();
        float[] fb = b.storage().floatArray();
        float[] fo = outStore.floatArray();
        boolean aFull = a.isContiguous() && sa[0] == rows && sa[1] == cols;
        boolean bFull = b.isContiguous() && sb[0] == rows && sb[1] == cols;

        if (aFull && isBroadcast2DRow(b, rows, cols)) {
            runBroadcast2DRow(op, fa, fb, fo, rows, cols, false);
            return true;
        }
        if (bFull && isBroadcast2DRow(a, rows, cols)) {
            runBroadcast2DRow(op, fb, fa, fo, rows, cols, true);
            return true;
        }
        if (aFull && isBroadcast2DCol(b, rows, cols)) {
            runBroadcast2DCol(op, fa, fb, fo, rows, cols, false);
            return true;
        }
        if (bFull && isBroadcast2DCol(a, rows, cols)) {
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
            case TANH -> fastTanhFloat(v);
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
                                for (int i = lo; i < hi; i++) fo[i] = fastTanhFloat(fx[i]);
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
            int[] thirdRefs,
            boolean[] isUnary,
            float[][] inArrs,
            float[] scalarInputs,
            boolean[] isScalarInput,
            TensorStorage outStore,
            Tensor reusedTarget,
            int[] shape,
            int len) {
        float[] outArr = outStore.floatArray();
        int nInputs = inArrs.length;
        int nSteps = ops.length;
        dispatch1D(
                len,
                PARALLEL_UNARY_EXP_THRESHOLD,
                (lo, hi) -> {
                    float[] regs = new float[nInputs + nSteps];
                    for (int idx = lo; idx < hi; idx++) {
                        for (int i = 0; i < nInputs; i++) {
                            regs[i] = isScalarInput[i] ? scalarInputs[i] : inArrs[i][idx];
                        }
                        for (int s = 0; s < nSteps; s++) {
                            float lv = regs[leftRefs[s]];
                            if (isUnary[s]) {
                                regs[nInputs + s] = evalFloatUnaryOp(ops[s], lv);
                            } else if (thirdRefs != null && thirdRefs[s] >= 0) {
                                float loB = regs[rightRefs[s]];
                                float hiB = regs[thirdRefs[s]];
                                regs[nInputs + s] = lv < loB ? loB : (lv > hiB ? hiB : lv);
                            } else {
                                float rv = regs[rightRefs[s]];
                                regs[nInputs + s] = evalFloatBinaryOp(ops[s], lv, rv);
                            }
                        }
                        outArr[idx] = regs[nInputs + nSteps - 1];
                    }
                });
        return reusedTarget != null
                ? reusedTarget
                : new Tensor(outStore, 0L, shape, Tensor.contiguousStrides(shape), true, false);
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
            case "TANH" -> fastTanhFloat(v);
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
        int threads = preferredThreads();
        if ((long) rows * cols >= PARALLEL_BINARY_THRESHOLD
                && rows >= 64
                && cols <= 4096
                && threads > 1) {
            int nt = Math.min(threads, rows / 16);
            double[][] partialSums = new double[nt][];
            int[] used = new int[1];
            SpinPool.INSTANCE.run(
                    nt,
                    (wid, active) -> {
                        if (wid == 0) {
                            used[0] = active;
                        }
                        int r0 = (wid * rows) / active;
                        int r1 = ((wid + 1) * rows) / active;
                        double[] localSum = new double[cols];
                        for (int r = r0; r < r1; r++) {
                            int base = r * cols;
                            for (int c = 0; c < cols; c++) {
                                localSum[c] += fa[base + c];
                            }
                        }
                        partialSums[wid] = localSum;
                    });
            int active = used[0];
            double[] sum = partialSums[0];
            for (int w = 1; w < active; w++) {
                double[] pw = partialSums[w];
                for (int c = 0; c < cols; c++) {
                    sum[c] += pw[c];
                }
            }
            for (int c = 0; c < cols; c++) {
                fo[c] = (float) (sum[c] * invRows);
            }
            return;
        }
        dispatchAlignedCols(
                cols,
                (long) rows * cols,
                PARALLEL_BINARY_THRESHOLD,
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
    }

    static void reduceAxis1Of3DFloat(
            TensorBackend.ReduceOp op, float[] fa, float[] fo, int d0, int d1, int d2) {
        double invD1 = (op == TensorBackend.ReduceOp.MEAN && d1 > 0) ? (1.0 / d1) : 1.0;
        int plane = d1 * d2;
        int threshold =
                (long) d0 * plane >= PARALLEL_BINARY_THRESHOLD && d0 > 1 ? 1 : Integer.MAX_VALUE;
        dispatch1D(
                d0,
                threshold,
                (r0, r1) -> {
                    double[] acc = new double[d2];
                    for (int i = r0; i < r1; i++) {
                        int inBase = i * plane;
                        java.util.Arrays.fill(acc, 0.0);
                        for (int j = 0; j < d1; j++) {
                            int rowOff = inBase + j * d2;
                            for (int k = 0; k < d2; k++) {
                                acc[k] += fa[rowOff + k];
                            }
                        }
                        int outBase = i * d2;
                        for (int k = 0; k < d2; k++) {
                            fo[outBase + k] = (float) (acc[k] * invD1);
                        }
                    }
                });
    }

    static int argmaxContiguousFloat(float[] fa, int n) {
        int threads = preferredThreads();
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
        int threads = preferredThreads();
        if ((long) rows * cols >= PARALLEL_BINARY_THRESHOLD
                && rows >= 64
                && cols <= 4096
                && threads > 1) {
            int nt = Math.min(threads, rows / 16);
            double[][] partialSums = new double[nt][];
            int[] used = new int[1];
            SpinPool.INSTANCE.run(
                    nt,
                    (wid, active) -> {
                        if (wid == 0) {
                            used[0] = active;
                        }
                        int r0 = (wid * rows) / active;
                        int r1 = ((wid + 1) * rows) / active;
                        double[] localSum = new double[cols];
                        for (int r = r0; r < r1; r++) {
                            int base = r * cols;
                            for (int c = 0; c < cols; c++) {
                                float xv = xArr[base + c];
                                float sq = xv * xv;
                                localSum[c] += sq;
                            }
                        }
                        partialSums[wid] = localSum;
                    });
            int active = used[0];
            double[] colAcc = partialSums[0];
            for (int w = 1; w < active; w++) {
                double[] pw = partialSums[w];
                for (int c = 0; c < cols; c++) {
                    colAcc[c] += pw[c];
                }
            }
            float[] scales = new float[cols];
            for (int c = 0; c < cols; c++) {
                float sqFloat = (float) (colAcc[c] * invRows);
                float denomArg = sqFloat + epsF;
                scales[c] =
                        divMode ? (float) Math.sqrt(denomArg) : (float) (1.0 / Math.sqrt(denomArg));
            }
            SpinPool.INSTANCE.run(
                    active,
                    (wid, act) -> {
                        int r0 = (wid * rows) / act;
                        int r1 = ((wid + 1) * rows) / act;
                        for (int r = r0; r < r1; r++) {
                            int base = r * cols;
                            if (wArr == null) {
                                if (divMode) {
                                    for (int c = 0; c < cols; c++) {
                                        outArr[base + c] = xArr[base + c] / scales[c];
                                    }
                                } else {
                                    for (int c = 0; c < cols; c++) {
                                        outArr[base + c] = xArr[base + c] * scales[c];
                                    }
                                }
                            } else {
                                float wr = addsOne ? (wArr[r] + 1.0f) : wArr[r];
                                if (divMode) {
                                    for (int c = 0; c < cols; c++) {
                                        outArr[base + c] = (xArr[base + c] / scales[c]) * wr;
                                    }
                                } else {
                                    for (int c = 0; c < cols; c++) {
                                        outArr[base + c] = (xArr[base + c] * scales[c]) * wr;
                                    }
                                }
                            }
                        }
                    });
            return;
        }
        dispatchAlignedCols(
                cols,
                (long) rows * cols,
                PARALLEL_BINARY_THRESHOLD,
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

    /**
     * Parallel contiguous float matmul fast path for tiny-{@code M, K} ({@code 0 < M <= 8, 0 < K <=
     * 8}) mixing/projection contractions ({@code [M, K] @ [K, N]}) where splitting along {@code N}
     * keeps every worker's slice L1-hot and C2 AVX-512 auto-vectorizable while preserving exact
     * left-to-right {@code +0.0f}-initialized IEEE-754 accumulation order.
     */
    static void matmulFloatTinyMK(float[] a, float[] b, float[] out, int m, int k, int n) {
        if (m <= 0 || k <= 0 || n <= 0) {
            return;
        }
        int threshold =
                (long) m * k * n >= PARALLEL_BINARY_THRESHOLD && n >= 256 ? 1 : Integer.MAX_VALUE;
        dispatch1D(
                n,
                threshold,
                (j0, j1) -> {
                    if (k == 3) {
                        int b1 = n;
                        int b2 = 2 * n;
                        for (int i = 0; i < m; i++) {
                            int aRow = i * 3;
                            int cRow = i * n;
                            float a0 = a[aRow];
                            float a1 = a[aRow + 1];
                            float a2 = a[aRow + 2];
                            for (int j = j0; j < j1; j++) {
                                out[cRow + j] =
                                        ((0.0f + a0 * b[j]) + a1 * b[b1 + j]) + a2 * b[b2 + j];
                            }
                        }
                        return;
                    }
                    for (int i = 0; i < m; i++) {
                        int aRow = i * k;
                        int cRow = i * n;
                        for (int p = 0; p < k; p++) {
                            float ap = a[aRow + p];
                            int bRow = p * n;
                            for (int j = j0; j < j1; j++) {
                                out[cRow + j] += ap * b[bRow + j];
                            }
                        }
                    }
                });
    }

    // ---------------------------------------------------------------- parallel quantized
    // matmulMulti

    static Tensor[] tryQuantizedMatmulMulti(Tensor[] weights, Tensor x) {
        return tryQuantizedMatmulMulti(weights, x, null);
    }

    /**
     * Classifies an optional float bias tensor relative to a {@code [m]} (if {@code is1D}) or
     * {@code [m, n]} matmul output: {@code 0} = none, {@code 1} = per-row broadcast, {@code 2} =
     * per-column broadcast, {@code 3} = exact elementwise, {@code -1} = generic fallback.
     */
    static int classifyFloatBias(Tensor bias, int m, int n, boolean is1D) {
        if (bias == null) {
            return 0;
        }
        if (bias.dtype() != DType.FLOAT
                || bias.offset() != 0L
                || !bias.storage().isMutableDenseArray()) {
            return -1;
        }
        int[] bSh = bias.shapeInternal();
        long[] bSt = bias.stridesInternal();
        if (is1D) {
            return (bSh.length == 1 && bSh[0] == m && bias.isContiguous()) ? 1 : -1;
        }
        if (bSh.length == 2 && bSh[0] == m && bSh[1] == 1 && bias.isContiguous()) {
            return 1;
        }
        if (bSh.length == 2 && bSh[0] == m && bSh[1] == n && bSt[0] == 1L && bSt[1] == 0L) {
            return 1;
        }
        if (bSh.length == 1 && bSh[0] == n && bias.isContiguous()) {
            return 2;
        }
        if (bSh.length == 2 && bSh[0] == 1 && bSh[1] == n && bias.isContiguous()) {
            return 2;
        }
        if (bSh.length == 2 && bSh[0] == m && bSh[1] == n && bSt[0] == 0L && bSt[1] == 1L) {
            return 2;
        }
        if (bSh.length == 2 && bSh[0] == m && bSh[1] == n && bias.isContiguous()) {
            return 3;
        }
        return -1;
    }

    static void applyFloatBiasRows(
            float[] out, int r0, int r1, int n, float[] biasArr, int biasKind) {
        if (biasKind == 1) {
            if (n == 1) {
                for (int r = r0; r < r1; r++) {
                    out[r] += biasArr[r];
                }
            } else {
                for (int r = r0; r < r1; r++) {
                    float bv = biasArr[r];
                    int base = r * n;
                    for (int c = 0; c < n; c++) {
                        out[base + c] += bv;
                    }
                }
            }
        } else if (biasKind == 2) {
            for (int r = r0; r < r1; r++) {
                int base = r * n;
                for (int c = 0; c < n; c++) {
                    out[base + c] += biasArr[c];
                }
            }
        } else if (biasKind == 3) {
            int lo = r0 * n;
            int hi = r1 * n;
            for (int i = lo; i < hi; i++) {
                out[i] += biasArr[i];
            }
        }
    }

    static Tensor[] tryQuantizedMatmulMulti(Tensor[] weights, Tensor x, Tensor[] biases) {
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
        int[] biasKinds = new int[nMat];
        float[][] biasArrs = new float[nMat][];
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
            if (biases != null && biases[i] != null) {
                int bk = classifyFloatBias(biases[i], ms[i], n, is1D);
                biasKinds[i] = bk;
                if (bk > 0) {
                    biasArrs[i] = biases[i].storage().floatArray();
                }
            }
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
                            if (biasKinds[gi] > 0) {
                                applyFloatBiasRows(dst, r0, r1, n, biasArrs[gi], biasKinds[gi]);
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
                if (biasKinds[gi] > 0) {
                    applyFloatBiasRows(dst, 0, m, n, biasArrs[gi], biasKinds[gi]);
                }
            }
        }

        Tensor[] result = new Tensor[nMat];
        for (int i = 0; i < nMat; i++) {
            Tensor res =
                    is1D
                            ? Tensor.fromUnique(DType.FLOAT, outs[i], ms[i])
                            : Tensor.fromUnique(DType.FLOAT, outs[i], ms[i], n);
            if (biasKinds[i] < 0) {
                res =
                        TensorBackend.current()
                                .elementwiseBinary(
                                        TensorBackend.BinaryOp.ADD, res, biases[i], true);
            }
            result[i] = res;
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
