package org.babblelang.runtime.tensor;

import java.util.Arrays;
import org.babblelang.runtime.jvm.SpinPool;

/**
 * Strictly bit-exact, {@code java.base}-only, {@link SpinPool}-parallel fused tensor kernels
 * targeted by {@code -O2} {@code TensorOptPass} ({@code BIP085-D2}, {@code BIP085-D5}):
 *
 * <ul>
 *   <li>Single- and dual-output {@code addRmsNorm} / {@code addLayerNorm} (computing {@code h = x +
 *       r} and normalizing in one L1/L2-hot parallel pass, with optional FBIP in-place reuse of
 *       {@code x}).
 *   <li>Direct contiguous {@code matmulNT} ({@code A @ B^T}) and {@code matmulTN} ({@code A^T @ B})
 *       preserving exact {@code k = 0..K-1} accumulation order.
 *   <li>In-place epilogue-fused {@code matmulBias} ({@code (A @ B) + bias}) and {@code matmulScale}
 *       ({@code (A @ B) * scalar}) over freshly allocated matmul outputs.
 *   <li>Single-pass {@code logSoftmax} supporting both direct {@code (x - max) - log(sum(exp))} and
 *       exact {@code log(softmax(x))} modes.
 * </ul>
 */
final class CpuFusedTensorKernels {
    private static final int PARALLEL_THRESHOLD = 65_536;

    @FunctionalInterface
    private interface RangeAction {
        void run(int lo, int hi);
    }

    private CpuFusedTensorKernels() {}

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

    // ---------------------------------------------------------------- addRmsNorm (single & dual)

    static Tensor addRmsNorm(
            Tensor x,
            Tensor r,
            Tensor weight,
            double eps,
            int[] axes,
            boolean keepDims,
            boolean addsOne,
            boolean divMode,
            boolean reuseX) {
        Tensor[] pair =
                addRmsNormInternal(
                        x, r, weight, eps, axes, keepDims, addsOne, divMode, reuseX, false, false);
        return pair[1];
    }

    static Tensor[] addRmsNormPair(
            Tensor x,
            Tensor r,
            Tensor weight,
            double eps,
            int[] axes,
            boolean keepDims,
            boolean addsOne,
            boolean divMode,
            boolean reuseX,
            boolean reuseR) {
        return addRmsNormInternal(
                x, r, weight, eps, axes, keepDims, addsOne, divMode, reuseX, reuseR, true);
    }

    private static Tensor[] addRmsNormInternal(
            Tensor x,
            Tensor r,
            Tensor weight,
            double eps,
            int[] axes,
            boolean keepDims,
            boolean addsOne,
            boolean divMode,
            boolean reuseX,
            boolean reuseR,
            boolean emitResidual) {
        if (x.dtype() == DType.FLOAT
                && r.dtype() == DType.FLOAT
                && x.isContiguous()
                && r.isContiguous()
                && x.offset() == 0L
                && r.offset() == 0L
                && x.storage().isMutableDenseArray()
                && r.storage().isMutableDenseArray()
                && Arrays.equals(x.shapeInternal(), r.shapeInternal())
                && isContiguousFloatOrNull(weight)) {
            int rank = x.rank();
            int[] shape = x.shapeInternal();
            int[] normAxes = normalizeAxesList(axes, rank);
            float[] xArr = x.storage().floatArray();
            float[] rArr = r.storage().floatArray();
            float[] wArr = weight != null ? weight.storage().floatArray() : null;
            float epsF = (float) eps;
            boolean canReuseX = canReuseDisjoint(x, r, weight, reuseX);
            boolean canReuseR = canReuseDisjoint(r, x, weight, reuseR);

            if (rank == 1 && (normAxes.length == 0 || (normAxes.length == 1 && normAxes[0] == 0))) {
                int n = shape[0];
                if (n > 0 && (weight == null || (weight.rank() == 1 && weight.dim(0) == n))) {
                    TensorStorage hStore =
                            emitResidual ? allocateOrReuseFloat(x, canReuseX, n) : null;
                    TensorStorage outStore = allocateOrReuseFloat(r, canReuseR, n);
                    addRmsNorm1D(
                            xArr,
                            rArr,
                            wArr,
                            hStore != null ? hStore.floatArray() : null,
                            outStore.floatArray(),
                            n,
                            epsF,
                            addsOne,
                            divMode);
                    Tensor hTensor = emitResidual ? wrapOrReuse(x, hStore, shape) : null;
                    Tensor yTensor = wrapOrReuse(r, outStore, shape);
                    return new Tensor[] {hTensor, yTensor};
                }
            } else if (rank == 2 && normAxes.length == 1) {
                int rows = shape[0];
                int cols = shape[1];
                int ax = normAxes[0];
                if (rows > 0 && cols > 0 && ax == 0 && isAxis0Weight(weight, rows)) {
                    int total = rows * cols;
                    TensorStorage hStore =
                            emitResidual ? allocateOrReuseFloat(x, canReuseX, total) : null;
                    TensorStorage outStore = allocateOrReuseFloat(r, canReuseR, total);
                    addRmsNorm2DAxis0(
                            xArr,
                            rArr,
                            wArr,
                            hStore != null ? hStore.floatArray() : null,
                            outStore.floatArray(),
                            rows,
                            cols,
                            epsF,
                            addsOne,
                            divMode);
                    Tensor hTensor = emitResidual ? wrapOrReuse(x, hStore, shape) : null;
                    Tensor yTensor = wrapOrReuse(r, outStore, shape);
                    return new Tensor[] {hTensor, yTensor};
                }
                if (rows > 0 && cols > 0 && ax == 1 && isAxis1Weight(weight, cols)) {
                    int total = rows * cols;
                    TensorStorage hStore =
                            emitResidual ? allocateOrReuseFloat(x, canReuseX, total) : null;
                    TensorStorage outStore = allocateOrReuseFloat(r, canReuseR, total);
                    addRmsNorm2DAxis1(
                            xArr,
                            rArr,
                            wArr,
                            hStore != null ? hStore.floatArray() : null,
                            outStore.floatArray(),
                            rows,
                            cols,
                            epsF,
                            addsOne,
                            divMode);
                    Tensor hTensor = emitResidual ? wrapOrReuse(x, hStore, shape) : null;
                    Tensor yTensor = wrapOrReuse(r, outStore, shape);
                    return new Tensor[] {hTensor, yTensor};
                }
            }
        }
        Tensor h =
                TensorBackend.current().elementwiseBinary(TensorBackend.BinaryOp.ADD, x, r, reuseX);
        Tensor y = CpuFloatKernels.rmsNorm(h, weight, eps, axes, keepDims, addsOne, divMode);
        return new Tensor[] {h, y};
    }

    private static void addRmsNorm1D(
            float[] xArr,
            float[] rArr,
            float[] wArr,
            float[] hArr,
            float[] outArr,
            int n,
            float epsF,
            boolean addsOne,
            boolean divMode) {
        double sumSq = 0.0;
        if (hArr != null) {
            for (int i = 0; i < n; i++) {
                float hv = xArr[i] + rArr[i];
                hArr[i] = hv;
                float sq = hv * hv;
                sumSq += sq;
            }
        } else {
            for (int i = 0; i < n; i++) {
                float hv = xArr[i] + rArr[i];
                outArr[i] = hv;
                float sq = hv * hv;
                sumSq += sq;
            }
        }
        float meanSq = (float) (sumSq / n);
        float denomArg = meanSq + epsF;
        float scale = divMode ? (float) Math.sqrt(denomArg) : (float) (1.0 / Math.sqrt(denomArg));
        float[] src = hArr != null ? hArr : outArr;
        dispatch1D(
                n,
                PARALLEL_THRESHOLD,
                (lo, hi) -> {
                    if (wArr == null) {
                        if (divMode) {
                            for (int i = lo; i < hi; i++) outArr[i] = src[i] / scale;
                        } else {
                            for (int i = lo; i < hi; i++) outArr[i] = src[i] * scale;
                        }
                    } else if (addsOne) {
                        if (divMode) {
                            for (int i = lo; i < hi; i++)
                                outArr[i] = (src[i] / scale) * (wArr[i] + 1.0f);
                        } else {
                            for (int i = lo; i < hi; i++)
                                outArr[i] = (src[i] * scale) * (wArr[i] + 1.0f);
                        }
                    } else {
                        if (divMode) {
                            for (int i = lo; i < hi; i++) outArr[i] = (src[i] / scale) * wArr[i];
                        } else {
                            for (int i = lo; i < hi; i++) outArr[i] = (src[i] * scale) * wArr[i];
                        }
                    }
                });
    }

    private static void addRmsNorm2DAxis0(
            float[] xArr,
            float[] rArr,
            float[] wArr,
            float[] hArr,
            float[] outArr,
            int rows,
            int cols,
            float epsF,
            boolean addsOne,
            boolean divMode) {
        double invRows = 1.0 / rows;
        float[] dstH = hArr != null ? hArr : outArr;
        int threads = preferredThreads();
        if ((long) rows * cols >= PARALLEL_THRESHOLD && rows >= 64 && cols <= 4096 && threads > 1) {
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
                        for (int row = r0; row < r1; row++) {
                            int base = row * cols;
                            for (int c = 0; c < cols; c++) {
                                float hv = xArr[base + c] + rArr[base + c];
                                dstH[base + c] = hv;
                                float sq = hv * hv;
                                localSum[c] += sq;
                            }
                        }
                        partialSums[wid] = localSum;
                    });
            int active = used[0];
            double[] sumSq = partialSums[0];
            for (int w = 1; w < active; w++) {
                double[] pw = partialSums[w];
                for (int c = 0; c < cols; c++) {
                    sumSq[c] += pw[c];
                }
            }
            float[] scales = new float[cols];
            for (int c = 0; c < cols; c++) {
                float meanSq = (float) (sumSq[c] * invRows);
                float denomArg = meanSq + epsF;
                scales[c] =
                        divMode ? (float) Math.sqrt(denomArg) : (float) (1.0 / Math.sqrt(denomArg));
            }
            SpinPool.INSTANCE.run(
                    active,
                    (wid, act) -> {
                        int r0 = (wid * rows) / act;
                        int r1 = ((wid + 1) * rows) / act;
                        for (int row = r0; row < r1; row++) {
                            int base = row * cols;
                            if (wArr == null) {
                                if (divMode) {
                                    for (int c = 0; c < cols; c++) {
                                        outArr[base + c] = dstH[base + c] / scales[c];
                                    }
                                } else {
                                    for (int c = 0; c < cols; c++) {
                                        outArr[base + c] = dstH[base + c] * scales[c];
                                    }
                                }
                            } else {
                                float wv = addsOne ? (wArr[row] + 1.0f) : wArr[row];
                                if (divMode) {
                                    for (int c = 0; c < cols; c++) {
                                        outArr[base + c] = (dstH[base + c] / scales[c]) * wv;
                                    }
                                } else {
                                    for (int c = 0; c < cols; c++) {
                                        outArr[base + c] = (dstH[base + c] * scales[c]) * wv;
                                    }
                                }
                            }
                        }
                    });
            return;
        }
        CpuFloatKernels.dispatchAlignedCols(
                cols,
                (long) rows * cols,
                PARALLEL_THRESHOLD,
                (c0, c1) -> {
                    int span = c1 - c0;
                    double[] sumSq = new double[span];
                    // Pass 1: fused residual add + sum-of-squares while stripe stays hot in cache
                    for (int row = 0; row < rows; row++) {
                        int base = row * cols + c0;
                        for (int k = 0; k < span; k++) {
                            float hv = xArr[base + k] + rArr[base + k];
                            dstH[base + k] = hv;
                            float sq = hv * hv;
                            sumSq[k] += sq;
                        }
                    }
                    float[] scales = new float[span];
                    for (int k = 0; k < span; k++) {
                        float meanSq = (float) (sumSq[k] * invRows);
                        float denomArg = meanSq + epsF;
                        scales[k] =
                                divMode
                                        ? (float) Math.sqrt(denomArg)
                                        : (float) (1.0 / Math.sqrt(denomArg));
                    }
                    // Pass 2: normalize directly from cache-hot dstH
                    for (int row = 0; row < rows; row++) {
                        int base = row * cols + c0;
                        if (wArr == null) {
                            if (divMode) {
                                for (int k = 0; k < span; k++)
                                    outArr[base + k] = dstH[base + k] / scales[k];
                            } else {
                                for (int k = 0; k < span; k++)
                                    outArr[base + k] = dstH[base + k] * scales[k];
                            }
                        } else {
                            float wv = addsOne ? (wArr[row] + 1.0f) : wArr[row];
                            if (divMode) {
                                for (int k = 0; k < span; k++)
                                    outArr[base + k] = (dstH[base + k] / scales[k]) * wv;
                            } else {
                                for (int k = 0; k < span; k++)
                                    outArr[base + k] = (dstH[base + k] * scales[k]) * wv;
                            }
                        }
                    }
                });
    }

    private static void addRmsNorm2DAxis1(
            float[] xArr,
            float[] rArr,
            float[] wArr,
            float[] hArr,
            float[] outArr,
            int rows,
            int cols,
            float epsF,
            boolean addsOne,
            boolean divMode) {
        double invCols = 1.0 / cols;
        int threshold =
                ((long) rows * cols >= PARALLEL_THRESHOLD && rows > 1) ? 1 : Integer.MAX_VALUE;
        dispatch1D(
                rows,
                threshold,
                (r0, r1) -> {
                    float[] dstH = hArr != null ? hArr : outArr;
                    for (int row = r0; row < r1; row++) {
                        int base = row * cols;
                        double sumSq = 0.0;
                        for (int c = 0; c < cols; c++) {
                            float hv = xArr[base + c] + rArr[base + c];
                            dstH[base + c] = hv;
                            float sq = hv * hv;
                            sumSq += sq;
                        }
                        float meanSq = (float) (sumSq * invCols);
                        float denomArg = meanSq + epsF;
                        float scale =
                                divMode
                                        ? (float) Math.sqrt(denomArg)
                                        : (float) (1.0 / Math.sqrt(denomArg));
                        if (wArr == null) {
                            if (divMode) {
                                for (int c = 0; c < cols; c++)
                                    outArr[base + c] = dstH[base + c] / scale;
                            } else {
                                for (int c = 0; c < cols; c++)
                                    outArr[base + c] = dstH[base + c] * scale;
                            }
                        } else if (addsOne) {
                            if (divMode) {
                                for (int c = 0; c < cols; c++)
                                    outArr[base + c] = (dstH[base + c] / scale) * (wArr[c] + 1.0f);
                            } else {
                                for (int c = 0; c < cols; c++)
                                    outArr[base + c] = (dstH[base + c] * scale) * (wArr[c] + 1.0f);
                            }
                        } else {
                            if (divMode) {
                                for (int c = 0; c < cols; c++)
                                    outArr[base + c] = (dstH[base + c] / scale) * wArr[c];
                            } else {
                                for (int c = 0; c < cols; c++)
                                    outArr[base + c] = (dstH[base + c] * scale) * wArr[c];
                            }
                        }
                    }
                });
    }

    // ---------------------------------------------------------------- addLayerNorm (single & dual)

    static Tensor addLayerNorm(
            Tensor x,
            Tensor r,
            Tensor weight,
            Tensor bias,
            double eps,
            int[] axes,
            boolean keepDims,
            boolean divMode,
            boolean reuseX) {
        return addLayerNormInternal(
                x, r, weight, bias, eps, axes, keepDims, divMode, reuseX, false)[1];
    }

    static Tensor[] addLayerNormPair(
            Tensor x,
            Tensor r,
            Tensor weight,
            Tensor bias,
            double eps,
            int[] axes,
            boolean keepDims,
            boolean divMode,
            boolean reuseX) {
        return addLayerNormInternal(x, r, weight, bias, eps, axes, keepDims, divMode, reuseX, true);
    }

    private static Tensor[] addLayerNormInternal(
            Tensor x,
            Tensor r,
            Tensor weight,
            Tensor bias,
            double eps,
            int[] axes,
            boolean keepDims,
            boolean divMode,
            boolean reuseX,
            boolean emitResidual) {
        if (x.dtype() == DType.FLOAT
                && r.dtype() == DType.FLOAT
                && x.isContiguous()
                && r.isContiguous()
                && x.offset() == 0L
                && r.offset() == 0L
                && x.storage().isMutableDenseArray()
                && r.storage().isMutableDenseArray()
                && Arrays.equals(x.shapeInternal(), r.shapeInternal())
                && isContiguousFloatOrNull(weight)
                && isContiguousFloatOrNull(bias)) {
            int rank = x.rank();
            int[] shape = x.shapeInternal();
            int[] normAxes = normalizeAxesList(axes, rank);
            float[] xArr = x.storage().floatArray();
            float[] rArr = r.storage().floatArray();
            float[] wArr = weight != null ? weight.storage().floatArray() : null;
            float[] bArr = bias != null ? bias.storage().floatArray() : null;
            float epsF = (float) eps;

            if (rank == 1 && (normAxes.length == 0 || (normAxes.length == 1 && normAxes[0] == 0))) {
                int n = shape[0];
                if (n > 0
                        && (weight == null || (weight.rank() == 1 && weight.dim(0) == n))
                        && (bias == null || (bias.rank() == 1 && bias.dim(0) == n))) {
                    TensorStorage hStore = emitResidual ? allocateOrReuseFloat(x, reuseX, n) : null;
                    TensorStorage outStore = TensorStorage.allocateDense(DType.FLOAT, n);
                    float[] dstH = hStore != null ? hStore.floatArray() : outStore.floatArray();
                    double sum = 0.0;
                    for (int i = 0; i < n; i++) {
                        float hv = xArr[i] + rArr[i];
                        dstH[i] = hv;
                        sum += hv;
                    }
                    float mean = (float) (sum / n);
                    double sumSq = 0.0;
                    for (int i = 0; i < n; i++) {
                        float d = dstH[i] - mean;
                        float sq = d * d;
                        sumSq += sq;
                    }
                    float denomArg = (float) (sumSq / n) + epsF;
                    float scale =
                            divMode
                                    ? (float) Math.sqrt(denomArg)
                                    : (float) (1.0 / Math.sqrt(denomArg));
                    float[] outArr = outStore.floatArray();
                    for (int i = 0; i < n; i++) {
                        float d = dstH[i] - mean;
                        float val = divMode ? (d / scale) : (d * scale);
                        if (wArr != null) val = val * wArr[i];
                        if (bArr != null) val = val + bArr[i];
                        outArr[i] = val;
                    }
                    return new Tensor[] {
                        emitResidual ? wrapOrReuse(x, hStore, shape) : null,
                        wrapDense(outStore, shape)
                    };
                }
            }
        }
        Tensor h =
                TensorBackend.current().elementwiseBinary(TensorBackend.BinaryOp.ADD, x, r, reuseX);
        Tensor y = CpuFloatKernels.layerNorm(h, weight, bias, eps, axes, keepDims, divMode);
        return new Tensor[] {h, y};
    }

    // ---------------------------------------------------------------- matmulNT & matmulTN

    static Tensor matmulNT(Tensor a, Tensor b, String accumDtype) {
        DType acc = parseAccum(accumDtype);
        // Fast contiguous float32 path: A[..., M, K] @ B[..., N, K]^T with stride-1 inner dot
        if (a.dtype() == DType.FLOAT
                && b.dtype() == DType.FLOAT
                && (acc == null || acc == DType.FLOAT)
                && a.rank() >= 2
                && b.rank() >= 2
                && a.isContiguous()
                && b.isContiguous()
                && a.offset() == 0L
                && b.offset() == 0L
                && a.storage().isMutableDenseArray()
                && b.storage().isMutableDenseArray()) {
            int[] sA = a.shapeInternal();
            int[] sB = b.shapeInternal();
            int rA = sA.length, rB = sB.length;
            int m = sA[rA - 2], kA = sA[rA - 1];
            int n = sB[rB - 2], kB = sB[rB - 1];
            if (kA == kB && rA == rB) {
                boolean sameBatch = true;
                int batchTotal = 1;
                for (int d = 0; d < rA - 2; d++) {
                    if (sA[d] != sB[d]) {
                        sameBatch = false;
                        break;
                    }
                    batchTotal *= sA[d];
                }
                if (sameBatch && m > 0 && n > 0 && batchTotal > 0) {
                    int[] outShape = Arrays.copyOf(sA, rA);
                    outShape[rA - 1] = n;
                    TensorStorage outStore =
                            TensorStorage.allocateDense(DType.FLOAT, batchTotal * m * n);
                    float[] af = a.storage().floatArray();
                    float[] bf = b.storage().floatArray();
                    float[] of = outStore.floatArray();
                    int totalRows = batchTotal * m;
                    int threshold =
                            ((long) totalRows * n * Math.max(1, kA) >= PARALLEL_THRESHOLD
                                            && totalRows > 1)
                                    ? 1
                                    : Integer.MAX_VALUE;
                    dispatch1D(
                            totalRows,
                            threshold,
                            (rowLo, rowHi) -> {
                                for (int gr = rowLo; gr < rowHi; gr++) {
                                    int bi = gr / m;
                                    int i = gr % m;
                                    int aRow = (bi * m + i) * kA;
                                    int bBatch = bi * n * kA;
                                    int cRow = gr * n;
                                    for (int j = 0; j < n; j++) {
                                        int bRow = bBatch + j * kA;
                                        float sum = 0.0f;
                                        for (int p = 0; p < kA; p++) {
                                            sum += af[aRow + p] * bf[bRow + p];
                                        }
                                        of[cRow + j] = sum;
                                    }
                                }
                            });
                    return wrapDense(outStore, outShape);
                }
            }
        }
        Tensor bt = b.transpose(-2, -1);
        return acc == null ? a.matmul(bt) : a.matmulAccum(bt, acc);
    }

    static Tensor matmulTN(Tensor a, Tensor b, String accumDtype) {
        DType acc = parseAccum(accumDtype);
        Tensor at = a.transpose(-2, -1);
        return acc == null ? at.matmul(b) : at.matmulAccum(b, acc);
    }

    // ---------------------------------------------------------------- matmulBias & matmulScale

    static Tensor matmulBias(Tensor a, Tensor b, Tensor bias, String accumDtype) {
        DType acc = parseAccum(accumDtype);
        // Validate and compute matmul first (exact left-to-right exception parity!)
        Tensor mm = acc == null ? a.matmul(b) : a.matmulAccum(b, acc);
        if (mm.dtype() == DType.FLOAT
                && bias.dtype() == DType.FLOAT
                && mm.canReuseInPlace()
                && !bias.storage().hasGpuHandle()
                && bias.isContiguous()
                && bias.offset() == 0L
                && bias.storage().isMutableDenseArray()) {
            float[] mf = mm.storage().floatArray();
            float[] bf = bias.storage().floatArray();
            int[] mSh = mm.shapeInternal();
            int[] bSh = bias.shapeInternal();
            if (Arrays.equals(mSh, bSh)) {
                int len = mf.length;
                dispatch1D(
                        len,
                        PARALLEL_THRESHOLD,
                        (lo, hi) -> {
                            for (int i = lo; i < hi; i++) mf[i] = mf[i] + bf[i];
                        });
                return mm;
            }
            if (mSh.length == 2 && bSh.length == 1 && bSh[0] == mSh[1]) {
                int rows = mSh[0], cols = mSh[1];
                int threshold =
                        ((long) rows * cols >= PARALLEL_THRESHOLD && rows > 1)
                                ? 1
                                : Integer.MAX_VALUE;
                dispatch1D(
                        rows,
                        threshold,
                        (r0, r1) -> {
                            for (int row = r0; row < r1; row++) {
                                int base = row * cols;
                                for (int c = 0; c < cols; c++) {
                                    mf[base + c] = mf[base + c] + bf[c];
                                }
                            }
                        });
                return mm;
            }
            if (mSh.length == 2 && bSh.length == 2 && bSh[0] == mSh[0] && bSh[1] == 1) {
                int rows = mSh[0], cols = mSh[1];
                int threshold =
                        ((long) rows * cols >= PARALLEL_THRESHOLD && rows > 1)
                                ? 1
                                : Integer.MAX_VALUE;
                dispatch1D(
                        rows,
                        threshold,
                        (r0, r1) -> {
                            for (int row = r0; row < r1; row++) {
                                int base = row * cols;
                                float bv = bf[row];
                                for (int c = 0; c < cols; c++) {
                                    mf[base + c] = mf[base + c] + bv;
                                }
                            }
                        });
                return mm;
            }
        }
        return TensorBackend.current()
                .elementwiseBinary(TensorBackend.BinaryOp.ADD, mm, bias, true);
    }

    static Tensor matmulScale(Tensor a, Tensor b, Object scalar, String accumDtype) {
        DType acc = parseAccum(accumDtype);
        Tensor mm = acc == null ? a.matmul(b) : a.matmulAccum(b, acc);
        return applyScaleEpilogue(mm, scalar);
    }

    private static Tensor applyScaleEpilogue(Tensor mm, Object scalar) {
        if (mm.dtype() == DType.FLOAT && mm.canReuseInPlace()) {
            float s = ((Number) scalar).floatValue();
            float[] mf = mm.storage().floatArray();
            dispatch1D(
                    mf.length,
                    PARALLEL_THRESHOLD,
                    (lo, hi) -> {
                        for (int i = lo; i < hi; i++) mf[i] = mf[i] * s;
                    });
            return mm;
        }
        return Tensor.binaryWithScalar(TensorBackend.BinaryOp.MUL, mm, scalar, false, true);
    }

    /**
     * Bit-exact CPU reference implementation of {@code OP_FLASH_ATTENTION} ({@code softmax((Q @
     * K^T) * scale + mask) @ V}), matching the unfused sequence at {@code 0} ULP ({@code
     * BIP085-D1}, {@code BIP092-D8}).
     */
    static Tensor flashAttention(
            Tensor q, Tensor k, Tensor v, Tensor mask, Object scale, int scaleMode) {
        Tensor scores;
        if (scaleMode == 1) {
            Tensor qScaled =
                    Tensor.binaryWithScalar(TensorBackend.BinaryOp.MUL, q, scale, false, false);
            scores = matmulNT(qScaled, k, null);
        } else if (scaleMode == 2) {
            scores = matmulNT(q, k, null);
        } else {
            scores = applyScaleEpilogue(matmulNT(q, k, null), scale);
        }
        if (mask != null) {
            scores =
                    TensorBackend.current()
                            .elementwiseBinary(TensorBackend.BinaryOp.ADD, scores, mask, true);
        }
        Tensor probs = CpuFloatKernels.softmax(scores, new int[] {scores.rank() - 1}, true);
        return probs.matmul(v);
    }

    // ---------------------------------------------------------------- logSoftmax

    static Tensor logSoftmax(Tensor x, int[] axes, boolean keepDims, boolean logOfSoftmaxMode) {
        int rank = x.rank();
        int[] normAxes = normalizeAxesList(axes, rank);
        if (x.dtype() == DType.FLOAT
                && x.isContiguous()
                && x.offset() == 0L
                && x.storage().isMutableDenseArray()) {
            int[] shape = x.shapeInternal();
            float[] xArr = x.storage().floatArray();
            if (rank == 1 && (normAxes.length == 0 || (normAxes.length == 1 && normAxes[0] == 0))) {
                int n = shape[0];
                if (n > 0) {
                    TensorStorage outStore = TensorStorage.allocateDense(DType.FLOAT, n);
                    logSoftmax1D(xArr, outStore.floatArray(), n, logOfSoftmaxMode);
                    return wrapDense(outStore, shape);
                }
            } else if (rank == 2 && normAxes.length == 1) {
                int rows = shape[0], cols = shape[1];
                int ax = normAxes[0];
                if (rows > 0 && cols > 0 && ax == 1) {
                    TensorStorage outStore = TensorStorage.allocateDense(DType.FLOAT, rows * cols);
                    logSoftmax2DAxis1(xArr, outStore.floatArray(), rows, cols, logOfSoftmaxMode);
                    return wrapDense(outStore, shape);
                }
                if (rows > 0 && cols > 0 && ax == 0) {
                    TensorStorage outStore = TensorStorage.allocateDense(DType.FLOAT, rows * cols);
                    logSoftmax2DAxis0(xArr, outStore.floatArray(), rows, cols, logOfSoftmaxMode);
                    return wrapDense(outStore, shape);
                }
            }
        }
        if (logOfSoftmaxMode) {
            return CpuFloatKernels.softmax(x, axes, keepDims).log();
        }
        Tensor shifted = x.sub(x.max(axes, true));
        return shifted.sub(shifted.exp().sum(axes, true).log());
    }

    private static void logSoftmax1D(
            float[] xArr, float[] outArr, int n, boolean logOfSoftmaxMode) {
        double m = xArr[0];
        for (int i = 1; i < n; i++) {
            float v = xArr[i];
            if (v > m || Double.isNaN(v)) m = v;
        }
        float maxF = (float) m;
        double sum = 0.0;
        if (logOfSoftmaxMode) {
            for (int i = 0; i < n; i++) {
                float e = (float) Math.exp(xArr[i] - maxF);
                outArr[i] = e;
                sum += e;
            }
            float sumF = (float) sum;
            for (int i = 0; i < n; i++) {
                outArr[i] = (float) Math.log(outArr[i] / sumF);
            }
        } else {
            for (int i = 0; i < n; i++) {
                float s = xArr[i] - maxF;
                outArr[i] = s;
                float e = (float) Math.exp(s);
                sum += e;
            }
            float logSumF = (float) Math.log((float) sum);
            for (int i = 0; i < n; i++) {
                outArr[i] = outArr[i] - logSumF;
            }
        }
    }

    private static void logSoftmax2DAxis1(
            float[] xArr, float[] outArr, int rows, int cols, boolean logOfSoftmaxMode) {
        int threshold =
                ((long) rows * cols >= PARALLEL_THRESHOLD && rows > 1) ? 1 : Integer.MAX_VALUE;
        dispatch1D(
                rows,
                threshold,
                (r0, r1) -> {
                    for (int row = r0; row < r1; row++) {
                        int base = row * cols;
                        double m = xArr[base];
                        for (int c = 1; c < cols; c++) {
                            float v = xArr[base + c];
                            if (v > m || Double.isNaN(v)) m = v;
                        }
                        float maxF = (float) m;
                        double sum = 0.0;
                        if (logOfSoftmaxMode) {
                            for (int c = 0; c < cols; c++) {
                                float e = (float) Math.exp(xArr[base + c] - maxF);
                                outArr[base + c] = e;
                                sum += e;
                            }
                            float sumF = (float) sum;
                            for (int c = 0; c < cols; c++) {
                                outArr[base + c] = (float) Math.log(outArr[base + c] / sumF);
                            }
                        } else {
                            for (int c = 0; c < cols; c++) {
                                float s = xArr[base + c] - maxF;
                                outArr[base + c] = s;
                                float e = (float) Math.exp(s);
                                sum += e;
                            }
                            float logSumF = (float) Math.log((float) sum);
                            for (int c = 0; c < cols; c++) {
                                outArr[base + c] = outArr[base + c] - logSumF;
                            }
                        }
                    }
                });
    }

    private static void logSoftmax2DAxis0(
            float[] xArr, float[] outArr, int rows, int cols, boolean logOfSoftmaxMode) {
        int threshold =
                ((long) rows * cols >= PARALLEL_THRESHOLD && cols >= 16) ? 1 : Integer.MAX_VALUE;
        dispatch1D(
                cols,
                threshold,
                (c0, c1) -> {
                    int span = c1 - c0;
                    double[] maxAcc = new double[span];
                    for (int k = 0; k < span; k++) maxAcc[k] = xArr[c0 + k];
                    for (int row = 1; row < rows; row++) {
                        int base = row * cols + c0;
                        for (int k = 0; k < span; k++) {
                            float v = xArr[base + k];
                            if (v > maxAcc[k] || Double.isNaN(v)) maxAcc[k] = v;
                        }
                    }
                    float[] maxF = new float[span];
                    for (int k = 0; k < span; k++) maxF[k] = (float) maxAcc[k];
                    double[] sumAcc = new double[span];
                    if (logOfSoftmaxMode) {
                        for (int row = 0; row < rows; row++) {
                            int base = row * cols + c0;
                            for (int k = 0; k < span; k++) {
                                float e = (float) Math.exp(xArr[base + k] - maxF[k]);
                                outArr[base + k] = e;
                                sumAcc[k] += e;
                            }
                        }
                        float[] sumF = new float[span];
                        for (int k = 0; k < span; k++) sumF[k] = (float) sumAcc[k];
                        for (int row = 0; row < rows; row++) {
                            int base = row * cols + c0;
                            for (int k = 0; k < span; k++) {
                                outArr[base + k] = (float) Math.log(outArr[base + k] / sumF[k]);
                            }
                        }
                    } else {
                        for (int row = 0; row < rows; row++) {
                            int base = row * cols + c0;
                            for (int k = 0; k < span; k++) {
                                float s = xArr[base + k] - maxF[k];
                                outArr[base + k] = s;
                                float e = (float) Math.exp(s);
                                sumAcc[k] += e;
                            }
                        }
                        float[] logSumF = new float[span];
                        for (int k = 0; k < span; k++)
                            logSumF[k] = (float) Math.log((float) sumAcc[k]);
                        for (int row = 0; row < rows; row++) {
                            int base = row * cols + c0;
                            for (int k = 0; k < span; k++) {
                                outArr[base + k] = outArr[base + k] - logSumF[k];
                            }
                        }
                    }
                });
    }

    // ---------------------------------------------------------------- helpers

    private static DType parseAccum(String accumDtype) {
        return (accumDtype == null || accumDtype.isEmpty())
                ? null
                : DType.fromBabbleName(accumDtype);
    }

    private static boolean canReuseDisjoint(
            Tensor target, Tensor other, Tensor weight, boolean flag) {
        return flag
                && target.storage() != other.storage()
                && (weight == null || target.storage() != weight.storage());
    }

    private static TensorStorage allocateOrReuseFloat(Tensor x, boolean reuseX, int len) {
        if (reuseX && x.canReuseInPlace()) {
            return x.storage();
        }
        return TensorStorage.allocateDense(DType.FLOAT, len);
    }

    private static Tensor wrapOrReuse(Tensor x, TensorStorage store, int[] shape) {
        return store == x.storage() ? x : wrapDense(store, shape);
    }

    private static Tensor wrapDense(TensorStorage store, int[] shape) {
        return new Tensor(store, 0L, shape.clone(), Tensor.contiguousStrides(shape), true, false);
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
        if (w.rank() == 1 && w.dim(0) == rows) return true;
        return w.rank() == 2 && w.dim(0) == rows && w.dim(1) == 1;
    }

    private static boolean isAxis1Weight(Tensor w, int cols) {
        if (w == null) return true;
        if (w.rank() == 1 && w.dim(0) == cols) return true;
        return w.rank() == 2 && w.dim(0) == 1 && w.dim(1) == cols;
    }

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
}
