package org.babblelang.runtime.tensor;

import java.util.Arrays;
import org.babblelang.runtime.jvm.BFloat16;
import org.babblelang.runtime.jvm.Float16;
import org.babblelang.runtime.jvm.SpinPool;
import org.babblelang.runtime.jvm.mmap.MappedRegion;

/**
 * Pure {@code java.base} deterministic tensor adjoint and scatter kernels ({@code BIP107-D5},
 * {@code BIP107-D9}): {@code sign}, {@code scatterAdd}, the transposes of views and of {@code
 * topk}, and parallel block-streaming quantized backward matrix multiplications ({@code W_quant^T @
 * dY} and {@code dY_T @ W_quant}).
 */
public final class TensorScatterKernels {
    private static final long PARALLEL_WORK_THRESHOLD = 131_072L;

    private TensorScatterKernels() {}

    // ---------------------------------------------------------------- sign

    public static Tensor sign(Tensor x, boolean reuseFirstUnique) {
        DType dt = x.dtype();
        if (dt == DType.BOOL) {
            throw new TensorShapeException("sign() is not supported on bool tensor");
        }
        int[] shape = x.shapeInternal().clone();
        int total = (int) Tensor.elementCount(shape);
        boolean canReuse = reuseFirstUnique && x.canReuseInPlace();
        TensorStorage outStore = canReuse ? x.storage() : TensorStorage.allocateDense(dt, total);
        boolean fast = x.isContiguous() && x.storage().isMutableDenseArray() && x.offset() == 0L;

        if (fast && dt == DType.FLOAT) {
            float[] fx = x.storage().floatArray();
            float[] fo = outStore.floatArray();
            for (int i = 0; i < total; i++) {
                float v = fx[i];
                fo[i] = Float.isNaN(v) ? Float.NaN : (v > 0.0f ? 1.0f : (v < 0.0f ? -1.0f : 0.0f));
            }
            return new Tensor(outStore, 0L, shape, Tensor.contiguousStrides(shape), true, false);
        }
        if (fast && dt == DType.DOUBLE) {
            double[] dx = x.storage().doubleArray();
            double[] doArr = outStore.doubleArray();
            for (int i = 0; i < total; i++) {
                double v = dx[i];
                doArr[i] = Double.isNaN(v) ? Double.NaN : (v > 0.0 ? 1.0 : (v < 0.0 ? -1.0 : 0.0));
            }
            return new Tensor(outStore, 0L, shape, Tensor.contiguousStrides(shape), true, false);
        }

        long[] coords = new long[shape.length];
        long[] strides = x.stridesInternal();
        long off = x.offset();
        for (int flat = 0; flat < total; flat++) {
            long ix = fast ? flat : JvmCpuTensorBackend.flatOffset(coords, strides, off);
            if (dt.isIntegral()) {
                long v = x.storage().getLong(ix);
                outStore.setLong(flat, Long.compare(v, 0L));
            } else if (dt == DType.FLOAT16) {
                float v = x.storage().getFloat(ix);
                float s =
                        Float.isNaN(v) ? Float.NaN : (v > 0.0f ? 1.0f : (v < 0.0f ? -1.0f : 0.0f));
                outStore.setFloat(flat, Float16.toFloat(Float16.fromFloatBits(s)));
            } else if (dt == DType.BFLOAT16) {
                float v = x.storage().getFloat(ix);
                float s =
                        Float.isNaN(v) ? Float.NaN : (v > 0.0f ? 1.0f : (v < 0.0f ? -1.0f : 0.0f));
                outStore.setFloat(flat, BFloat16.toFloat(BFloat16.fromFloatBits(s)));
            } else {
                double v = x.storage().getDouble(ix);
                double s = Double.isNaN(v) ? Double.NaN : (v > 0.0 ? 1.0 : (v < 0.0 ? -1.0 : 0.0));
                outStore.setDouble(flat, s);
            }
            if (!fast) {
                JvmCpuTensorBackend.incrementCoords(coords, shape);
            }
        }
        return new Tensor(outStore, 0L, shape, Tensor.contiguousStrides(shape), true, false);
    }

    // ---------------------------------------------------------------- scatterAdd (gather VJP)

    public static Tensor scatterAdd(
            Tensor dst, int axis, Tensor indices, Tensor src, boolean reuseFirstUnique) {
        DType dt = dst.dtype();
        if (dt == DType.BOOL) {
            throw new TensorShapeException("scatterAdd() is not supported on bool tensor");
        }
        if (dt != src.dtype()) {
            throw new TensorShapeException(
                    "scatterAdd dtype mismatch: "
                            + dt.babbleName()
                            + " vs "
                            + src.dtype().babbleName());
        }
        if (indices.dtype() != DType.INT && indices.dtype() != DType.LONG) {
            throw new TensorShapeException(
                    "scatterAdd indices must have dtype int or long, got "
                            + indices.dtype().babbleName());
        }
        int[] dShape = dst.shapeInternal();
        if (dShape.length == 0) {
            throw new TensorShapeException("scatterAdd requires a destination of rank >= 1");
        }
        int ax = Tensor.normalizeAxis(axis, dShape.length);
        int[] iShape = indices.shapeInternal();
        int[] sShape = src.shapeInternal();
        int expectedRank = dShape.length - 1 + iShape.length;
        if (sShape.length != expectedRank) {
            throw new TensorShapeException(
                    "scatterAdd src rank mismatch: expected "
                            + expectedRank
                            + " for dst "
                            + Arrays.toString(dShape)
                            + " and indices "
                            + Arrays.toString(iShape)
                            + ", got "
                            + Arrays.toString(sShape));
        }
        for (int d = 0; d < ax; d++) {
            if (sShape[d] != dShape[d]) {
                throw new TensorShapeException(
                        "scatterAdd prefix shape mismatch at axis "
                                + d
                                + ": expected "
                                + dShape[d]
                                + ", got "
                                + sShape[d]);
            }
        }
        for (int d = 0; d < iShape.length; d++) {
            if (sShape[ax + d] != iShape[d]) {
                throw new TensorShapeException(
                        "scatterAdd index-window shape mismatch at axis "
                                + (ax + d)
                                + ": expected "
                                + iShape[d]
                                + ", got "
                                + sShape[ax + d]);
            }
        }
        for (int d = ax + 1; d < dShape.length; d++) {
            int sAx = d - 1 + iShape.length;
            if (sShape[sAx] != dShape[d]) {
                throw new TensorShapeException(
                        "scatterAdd suffix shape mismatch at axis "
                                + sAx
                                + ": expected "
                                + dShape[d]
                                + ", got "
                                + sShape[sAx]);
            }
        }

        Tensor out = prepareWritableTarget(dst, reuseFirstUnique);
        TensorStorage outStore = out.storage();
        long[] outStrides = out.stridesInternal();
        int axisDim = dShape[ax];
        int srcTotal = (int) Tensor.elementCount(sShape);
        if (srcTotal == 0) {
            return out;
        }

        // Fast path: 2-D embedding table [V, D] scatterAdd along axis 0 with 1-D [N] or 2-D [B, T]
        // contiguous indices and contiguous float src.
        if (ax == 0
                && dShape.length == 2
                && dt == DType.FLOAT
                && outStore.isMutableDenseArray()
                && src.isContiguous()
                && src.offset() == 0L
                && src.storage().isMutableDenseArray()
                && indices.isContiguous()
                && indices.offset() == 0L
                && indices.storage().isMutableDenseArray()) {
            int rowDim = dShape[1];
            int nIdx = (int) Tensor.elementCount(iShape);
            float[] dstF = outStore.floatArray();
            float[] srcF = src.storage().floatArray();
            if (indices.dtype() == DType.INT) {
                int[] idxI = indices.storage().intArray();
                for (int k = 0; k < nIdx; k++) {
                    int idxVal = idxI[k];
                    if (idxVal < 0 || idxVal >= axisDim) {
                        throw new IndexOutOfBoundsException(
                                "scatterAdd index "
                                        + idxVal
                                        + " out of bounds for size "
                                        + axisDim);
                    }
                    int dBase = idxVal * rowDim;
                    int sBase = k * rowDim;
                    for (int c = 0; c < rowDim; c++) {
                        dstF[dBase + c] += srcF[sBase + c];
                    }
                }
            } else {
                long[] idxL = indices.storage().longArray();
                for (int k = 0; k < nIdx; k++) {
                    long idxVal = idxL[k];
                    if (idxVal < 0 || idxVal >= axisDim) {
                        throw new IndexOutOfBoundsException(
                                "scatterAdd index "
                                        + idxVal
                                        + " out of bounds for size "
                                        + axisDim);
                    }
                    int dBase = (int) idxVal * rowDim;
                    int sBase = k * rowDim;
                    for (int c = 0; c < rowDim; c++) {
                        dstF[dBase + c] += srcF[sBase + c];
                    }
                }
            }
            return out;
        }

        long[] sCoords = new long[sShape.length];
        long[] iCoords = new long[iShape.length];
        long[] dCoords = new long[dShape.length];
        for (int flat = 0; flat < srcTotal; flat++) {
            System.arraycopy(sCoords, ax, iCoords, 0, iShape.length);
            long idxVal =
                    indices.storage()
                            .getLong(
                                    JvmCpuTensorBackend.flatOffset(
                                            iCoords, indices.stridesInternal(), indices.offset()));
            if (idxVal < 0 || idxVal >= axisDim) {
                throw new IndexOutOfBoundsException(
                        "scatterAdd index " + idxVal + " out of bounds for size " + axisDim);
            }
            System.arraycopy(sCoords, 0, dCoords, 0, ax);
            dCoords[ax] = idxVal;
            System.arraycopy(sCoords, ax + iShape.length, dCoords, ax + 1, dShape.length - ax - 1);
            int dOff = (int) JvmCpuTensorBackend.flatOffset(dCoords, outStrides, 0L);
            long sOff =
                    JvmCpuTensorBackend.flatOffset(sCoords, src.stridesInternal(), src.offset());
            addElementAt(dt, outStore, dOff, src.storage(), sOff);
            JvmCpuTensorBackend.incrementCoords(sCoords, sShape);
        }
        return out;
    }

    // ---------------------------------------------------------------- transposes of views and topk

    /** Zeros that are never shared with, or kept on, a device. */
    static Tensor zeros(DType dt, int[] shape) {
        TensorStorage store = TensorStorage.allocateDense(dt, (int) Tensor.elementCount(shape));
        return new Tensor(store, 0L, shape, Tensor.contiguousStrides(shape), true, false);
    }

    /** Adds {@code grad} to {@code view}, whose elements may overlap. */
    static void addInto(Tensor view, Tensor grad) {
        int[] shape = view.shapeInternal();
        if (!Arrays.equals(shape, grad.shapeInternal())) {
            throw new TensorShapeException(
                    "Tensor shape mismatch: gradient of a "
                            + Arrays.toString(shape)
                            + " view is "
                            + Arrays.toString(grad.shapeInternal()));
        }
        long[] at = new long[shape.length];
        for (long i = Tensor.elementCount(shape); i > 0; i--) {
            addElementAt(
                    view.dtype(),
                    view.storage(),
                    (int) JvmCpuTensorBackend.flatOffset(at, view.stridesInternal(), view.offset()),
                    grad.storage(),
                    JvmCpuTensorBackend.flatOffset(at, grad.stridesInternal(), grad.offset()));
            JvmCpuTensorBackend.incrementCoords(at, shape);
        }
    }

    /**
     * Moves elements between a tensor and its elements at {@code indices} along {@code axis}: out
     * of {@code x} if {@code put} is false, else into zeros of {@code shape}.
     */
    static Tensor moveAlong(Tensor x, int[] shape, int axis, Tensor indices, boolean put) {
        int ax = Tensor.normalizeAxis(axis, shape.length);
        Tensor out = zeros(x.dtype(), shape);
        int[] steps = indices.shapeInternal();
        long[] at = new long[steps.length];
        for (long i = Tensor.elementCount(steps); i > 0; i--) {
            long[] moved = at.clone();
            moved[ax] =
                    indices.storage()
                            .getLong(
                                    JvmCpuTensorBackend.flatOffset(
                                            at, indices.stridesInternal(), indices.offset()));
            addElementAt(
                    x.dtype(),
                    out.storage(),
                    (int)
                            JvmCpuTensorBackend.flatOffset(
                                    put ? moved : at, out.stridesInternal(), 0L),
                    x.storage(),
                    JvmCpuTensorBackend.flatOffset(
                            put ? at : moved, x.stridesInternal(), x.offset()));
            JvmCpuTensorBackend.incrementCoords(at, steps);
        }
        return out;
    }

    // ---------------------------------------------------------------- quantized backward matmul

    /**
     * Bit-exact streaming block-dequantizing {@code W_quant^T @ B} where {@code a2 =
     * W_quant.transpose(0, 1)} has logical shape {@code [m=In, k=Out]} and strides {@code [1, m]}
     * over underlying contiguous {@code [k=Out, m=In]} mapped/quantized rows ({@code BIP107-D9}).
     */
    static void matmulQuantizedLeftTransposed(
            Tensor a2,
            Tensor b2,
            int[] batchOut,
            int batchTotal,
            int m,
            int k,
            int n,
            TensorStorage outStore) {
        MappedRegion region = a2.storage().mapped();
        long baseByte = a2.storage().mappedByteOffset();
        StorageFormat fmt = a2.storage().format();
        long aElemOffset = a2.offset();

        Tensor bContig = b2.contiguous();
        int[] sB = bContig.shapeInternal();
        int[] batchB = Arrays.copyOf(sB, sB.length - 2);
        long[] bBatchStrides =
                JvmCpuTensorBackend.broadcastBatchStrides(batchB, batchOut, (long) k * n);
        float[] bFloat = extractFloatArray(bContig, sB);
        float[] outFloat = outStore.floatArray();

        int blockAlign = fmt.isQuantized() ? Math.max(fmt.blockElements(), 256) : 256;
        int numStripes = Math.max(1, (m + blockAlign - 1) / blockAlign);
        long[] bCoords = new long[batchOut.length];
        for (int bi = 0; bi < batchTotal; bi++) {
            int bBatchOff = (int) JvmCpuTensorBackend.flatOffset(bCoords, bBatchStrides, 0L);
            int outBatchOff = bi * m * n;
            long work = (long) m * (long) k * (long) n;
            int nt =
                    n == 1 ? SpinPool.INSTANCE.decodeThreads() : SpinPool.INSTANCE.prefillThreads();
            if (work >= PARALLEL_WORK_THRESHOLD && numStripes > 1 && nt > 1) {
                final int fBOff = bBatchOff;
                final int fOutOff = outBatchOff;
                SpinPool.INSTANCE.run(
                        Math.min(numStripes, nt),
                        (wid, active) -> {
                            int s0 = (wid * numStripes) / active;
                            int s1 = ((wid + 1) * numStripes) / active;
                            if (s0 < s1) {
                                int i0 = s0 * blockAlign;
                                int i1 = Math.min(m, s1 * blockAlign);
                                runLeftTransposedStripe(
                                        region,
                                        baseByte,
                                        fmt,
                                        aElemOffset,
                                        bFloat,
                                        fBOff,
                                        outFloat,
                                        fOutOff,
                                        m,
                                        k,
                                        n,
                                        i0,
                                        i1);
                            }
                        });
            } else {
                runLeftTransposedStripe(
                        region,
                        baseByte,
                        fmt,
                        aElemOffset,
                        bFloat,
                        bBatchOff,
                        outFloat,
                        outBatchOff,
                        m,
                        k,
                        n,
                        0,
                        m);
            }
            JvmCpuTensorBackend.incrementCoords(bCoords, batchOut);
        }
    }

    private static void runLeftTransposedStripe(
            MappedRegion region,
            long baseByte,
            StorageFormat fmt,
            long aElemOffset,
            float[] bFloat,
            int bBatchOff,
            float[] outFloat,
            int outBatchOff,
            int m,
            int k,
            int n,
            int i0,
            int i1) {
        int span = i1 - i0;
        if (span <= 0) {
            return;
        }
        Arrays.fill(outFloat, outBatchOff + i0 * n, outBatchOff + i1 * n, 0.0f);
        float[] wBlk = new float[span];
        if (n == 1) {
            int outOff = outBatchOff + i0;
            for (int p = 0; p < k; p++) {
                float bp = bFloat[bBatchOff + p];
                QuantizationKernels.dequantizeRow(
                        region, baseByte, fmt, aElemOffset + (long) p * m + i0, span, wBlk, 0);
                for (int d = 0; d < span; d++) {
                    outFloat[outOff + d] += wBlk[d] * bp;
                }
            }
        } else {
            for (int p = 0; p < k; p++) {
                int bRow = bBatchOff + p * n;
                QuantizationKernels.dequantizeRow(
                        region, baseByte, fmt, aElemOffset + (long) p * m + i0, span, wBlk, 0);
                for (int d = 0; d < span; d++) {
                    float wv = wBlk[d];
                    int cRow = outBatchOff + (i0 + d) * n;
                    for (int j = 0; j < n; j++) {
                        outFloat[cRow + j] += wv * bFloat[bRow + j];
                    }
                }
            }
        }
    }

    /**
     * Bit-exact streaming block-dequantizing {@code A @ W_quant} where {@code b2 = W_quant} has
     * untransposed logical shape {@code [k=Out, n=In]} and contiguous strides {@code [n, 1]}
     * ({@code BIP107-D9}).
     */
    static void matmulQuantizedRightUntransposed(
            Tensor a2,
            Tensor b2,
            int[] batchOut,
            int batchTotal,
            int m,
            int k,
            int n,
            TensorStorage outStore) {
        MappedRegion region = b2.storage().mapped();
        long baseByte = b2.storage().mappedByteOffset();
        StorageFormat fmt = b2.storage().format();
        long bElemOffset = b2.offset();

        Tensor aContig = a2.contiguous();
        int[] sA = aContig.shapeInternal();
        int[] batchA = Arrays.copyOf(sA, sA.length - 2);
        long[] aBatchStrides =
                JvmCpuTensorBackend.broadcastBatchStrides(batchA, batchOut, (long) m * k);
        float[] aFloat = extractFloatArray(aContig, sA);
        float[] outFloat = outStore.floatArray();

        int blockAlign = fmt.isQuantized() ? Math.max(fmt.blockElements(), 256) : 256;
        int numStripes = Math.max(1, (n + blockAlign - 1) / blockAlign);
        long[] bCoords = new long[batchOut.length];
        for (int bi = 0; bi < batchTotal; bi++) {
            int aBatchOff = (int) JvmCpuTensorBackend.flatOffset(bCoords, aBatchStrides, 0L);
            int outBatchOff = bi * m * n;
            long work = (long) m * (long) k * (long) n;
            int nt =
                    m == 1 ? SpinPool.INSTANCE.decodeThreads() : SpinPool.INSTANCE.prefillThreads();
            if (work >= PARALLEL_WORK_THRESHOLD && numStripes > 1 && nt > 1) {
                final int fAOff = aBatchOff;
                final int fOutOff = outBatchOff;
                SpinPool.INSTANCE.run(
                        Math.min(numStripes, nt),
                        (wid, active) -> {
                            int s0 = (wid * numStripes) / active;
                            int s1 = ((wid + 1) * numStripes) / active;
                            if (s0 < s1) {
                                int j0 = s0 * blockAlign;
                                int j1 = Math.min(n, s1 * blockAlign);
                                runRightUntransposedStripe(
                                        region,
                                        baseByte,
                                        fmt,
                                        bElemOffset,
                                        aFloat,
                                        fAOff,
                                        outFloat,
                                        fOutOff,
                                        m,
                                        k,
                                        n,
                                        j0,
                                        j1);
                            }
                        });
            } else {
                runRightUntransposedStripe(
                        region,
                        baseByte,
                        fmt,
                        bElemOffset,
                        aFloat,
                        aBatchOff,
                        outFloat,
                        outBatchOff,
                        m,
                        k,
                        n,
                        0,
                        n);
            }
            JvmCpuTensorBackend.incrementCoords(bCoords, batchOut);
        }
    }

    private static void runRightUntransposedStripe(
            MappedRegion region,
            long baseByte,
            StorageFormat fmt,
            long bElemOffset,
            float[] aFloat,
            int aBatchOff,
            float[] outFloat,
            int outBatchOff,
            int m,
            int k,
            int n,
            int j0,
            int j1) {
        int span = j1 - j0;
        if (span <= 0) {
            return;
        }
        for (int i = 0; i < m; i++) {
            Arrays.fill(outFloat, outBatchOff + i * n + j0, outBatchOff + i * n + j1, 0.0f);
        }
        float[] wBlk = new float[span];
        for (int p = 0; p < k; p++) {
            QuantizationKernels.dequantizeRow(
                    region, baseByte, fmt, bElemOffset + (long) p * n + j0, span, wBlk, 0);
            for (int i = 0; i < m; i++) {
                float av = aFloat[aBatchOff + i * k + p];
                int cBase = outBatchOff + i * n + j0;
                for (int d = 0; d < span; d++) {
                    outFloat[cBase + d] += av * wBlk[d];
                }
            }
        }
    }

    private static float[] extractFloatArray(Tensor contig, int[] shape) {
        if (contig.dtype() == DType.FLOAT && contig.storage().isMutableDenseArray()) {
            return contig.storage().floatArray();
        }
        int len = (int) Tensor.elementCount(shape);
        float[] arr = new float[len];
        for (int i = 0; i < len; i++) {
            arr[i] = contig.storage().getFloat(i);
        }
        return arr;
    }

    private static Tensor prepareWritableTarget(Tensor dst, boolean reuseFirstUnique) {
        if (reuseFirstUnique && dst.canReuseInPlace()) {
            return dst;
        }
        Tensor copy = dst.copyContiguousCpu();
        if (copy.canReuseInPlace() && copy != dst) {
            return copy;
        }
        int[] sh = dst.shapeInternal().clone();
        int total = (int) Tensor.elementCount(sh);
        TensorStorage s = TensorStorage.allocateDense(dst.dtype(), total);
        for (int i = 0; i < total; i++) {
            s.setBoxed(i, copy.storage().getBoxed(copy.offset() + i));
        }
        return new Tensor(s, 0L, sh, Tensor.contiguousStrides(sh), true, false);
    }

    private static void addElementAt(
            DType dt, TensorStorage dst, int dstFlat, TensorStorage src, long srcFlat) {
        if (dt.isIntegral()) {
            dst.setLong(dstFlat, dst.getLong(dstFlat) + src.getLong(srcFlat));
        } else if (dt == DType.FLOAT) {
            dst.setFloat(dstFlat, dst.getFloat(dstFlat) + src.getFloat(srcFlat));
        } else if (dt == DType.FLOAT16) {
            float sum = dst.getFloat(dstFlat) + src.getFloat(srcFlat);
            dst.setFloat(dstFlat, Float16.toFloat(Float16.fromFloatBits(sum)));
        } else if (dt == DType.BFLOAT16) {
            float sum = dst.getFloat(dstFlat) + src.getFloat(srcFlat);
            dst.setFloat(dstFlat, BFloat16.toFloat(BFloat16.fromFloatBits(sum)));
        } else {
            dst.setDouble(dstFlat, dst.getDouble(dstFlat) + src.getDouble(srcFlat));
        }
    }
}
