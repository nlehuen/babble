package org.babblelang.llm.vector;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;
import java.util.List;
import jdk.incubator.vector.ByteVector;
import jdk.incubator.vector.FloatVector;
import jdk.incubator.vector.VectorOperators;
import jdk.incubator.vector.VectorSpecies;
import org.babblelang.llm.SpinPool;
import org.babblelang.runtime.jvm.Float16;
import org.babblelang.runtime.jvm.mmap.MappedRegion;
import org.babblelang.runtime.tensor.DType;
import org.babblelang.runtime.tensor.JvmCpuTensorBackend;
import org.babblelang.runtime.tensor.QuantizationKernels;
import org.babblelang.runtime.tensor.StorageFormat;
import org.babblelang.runtime.tensor.Tensor;
import org.babblelang.runtime.tensor.TensorBackend;
import org.babblelang.runtime.tensor.TensorStorage;

/**
 * Optional {@code jdk.incubator.vector} SIMD {@link TensorBackend} SPI provider ({@code
 * BIP033-D11}, {@code BIP075-D9}–{@code D12}). Accelerates GGML quantized decode GEMV ({@code
 * SpinPool} + AVX-512/AVX2), fused multi-output GEMV ({@link #matmulMulti}), zero-transpose
 * Broadcast-FMA {@code 12×32} / {@code 6×16} batched prefill GEMM, and parallel AVX-512/AVX2
 * elementwise, 2-D broadcast, reduction, and fused float32 kernels with zero native code.
 *
 * <p>Registered via {@code META-INF/services/org.babblelang.runtime.tensor.TensorBackend}. When
 * {@code --add-modules jdk.incubator.vector} is omitted, {@link TensorBackend.Holder} catches
 * {@link LinkageError}/{@link java.util.ServiceConfigurationError} and falls back cleanly to {@link
 * JvmCpuTensorBackend}.
 */
public final class VectorTensorBackend implements TensorBackend {
    private static final ByteOrder LE = ByteOrder.LITTLE_ENDIAN;
    private static final ValueLayout.OfShort SHORT_LE =
            ValueLayout.JAVA_SHORT_UNALIGNED.withOrder(LE);
    private static final ValueLayout.OfInt INT_LE = ValueLayout.JAVA_INT_UNALIGNED.withOrder(LE);

    private static final VectorSpecies<Float> F_PREF = FloatVector.SPECIES_PREFERRED;
    private static final int F_LANES = F_PREF.length();
    private static final boolean HAS_AVX512 = F_LANES >= 16;
    private static final boolean HAS_AVX2 = F_LANES >= 8;

    private static final VectorSpecies<Byte> B128 = ByteVector.SPECIES_128;
    private static final VectorSpecies<Float> F512 = FloatVector.SPECIES_512;
    private static final VectorSpecies<Byte> B64 = ByteVector.SPECIES_64;
    private static final VectorSpecies<Float> F256 = FloatVector.SPECIES_256;

    private static final long PARALLEL_WORK_THRESHOLD = 131_072L;

    public VectorTensorBackend() {}

    @Override
    public String name() {
        return "VectorTensorBackend ("
                + (F_LANES * 32)
                + "-bit SIMD, SpinPool "
                + SpinPool.INSTANCE.decodeThreads()
                + "T/"
                + SpinPool.INSTANCE.prefillThreads()
                + "T)";
    }

    @Override
    public Tensor elementwiseBinary(BinaryOp op, Tensor a, Tensor b, boolean reuseFirstUnique) {
        if (HAS_AVX2 && a.dtype() == DType.FLOAT && b.dtype() == DType.FLOAT) {
            if (a.isContiguous()
                    && b.isContiguous()
                    && a.storage().isMutableDenseArray()
                    && b.storage().isMutableDenseArray()
                    && a.offset() == 0L
                    && b.offset() == 0L
                    && java.util.Arrays.equals(a.shape(), b.shape())) {
                int[] shape = a.shape();
                int total = (int) a.size();
                boolean canReuse = reuseFirstUnique && a.canReuseInPlace();
                float[] fa = a.storage().floatArray();
                float[] fo = canReuse ? fa : new float[total];
                if (VectorElementwiseKernels.tryBinaryFloat(
                        HAS_AVX512,
                        SpinPool.INSTANCE,
                        op,
                        fa,
                        b.storage().floatArray(),
                        fo,
                        total)) {
                    return canReuse ? a : Tensor.fromUnique(DType.FLOAT, fo, shape);
                }
            }
            Tensor bcast =
                    VectorElementwiseKernels.tryBinaryBroadcast2DFloat(
                            HAS_AVX512, op, a, b, reuseFirstUnique);
            if (bcast != null) {
                return bcast;
            }
        }
        return JvmCpuTensorBackend.INSTANCE.elementwiseBinary(op, a, b, reuseFirstUnique);
    }

    @Override
    public Tensor elementwiseBinaryScalar(
            BinaryOp op, Tensor a, double scalar, boolean scalarOnLeft, boolean reuseFirstUnique) {
        if (HAS_AVX2
                && a.dtype() == DType.FLOAT
                && a.isContiguous()
                && a.storage().isMutableDenseArray()
                && a.offset() == 0L) {
            int[] shape = a.shape();
            int total = (int) a.size();
            boolean canReuse = reuseFirstUnique && a.canReuseInPlace();
            float[] fa = a.storage().floatArray();
            float[] fo = canReuse ? fa : new float[total];
            if (VectorElementwiseKernels.tryBinaryScalarFloat(
                    HAS_AVX512, op, fa, (float) scalar, scalarOnLeft, fo, total)) {
                return canReuse ? a : Tensor.fromUnique(DType.FLOAT, fo, shape);
            }
        }
        return JvmCpuTensorBackend.INSTANCE.elementwiseBinaryScalar(
                op, a, scalar, scalarOnLeft, reuseFirstUnique);
    }

    @Override
    public Tensor elementwiseUnary(UnaryOp op, Tensor x, boolean reuseFirstUnique) {
        if (HAS_AVX2
                && x.dtype() == DType.FLOAT
                && x.isContiguous()
                && x.storage().isMutableDenseArray()
                && x.offset() == 0L) {
            int[] shape = x.shape();
            int total = (int) x.size();
            boolean canReuse = reuseFirstUnique && x.canReuseInPlace();
            float[] fx = x.storage().floatArray();
            float[] fo = canReuse ? fx : new float[total];
            if (VectorElementwiseKernels.tryUnaryFloat(
                    HAS_AVX512, SpinPool.INSTANCE, op, fx, fo, total)) {
                return canReuse ? x : Tensor.fromUnique(DType.FLOAT, fo, shape);
            }
        }
        return JvmCpuTensorBackend.INSTANCE.elementwiseUnary(op, x, reuseFirstUnique);
    }

    @Override
    public Tensor evalFusedFloat(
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
        if (!HAS_AVX2) {
            return null;
        }
        return VectorElementwiseKernels.evalFusedFloat(
                HAS_AVX512,
                SpinPool.INSTANCE,
                ops,
                leftRefs,
                rightRefs,
                isUnary,
                inArrs,
                scalarInputs,
                isScalarInput,
                outStore,
                reusedTarget,
                shape,
                len);
    }

    @Override
    public float[] pagedGqa(
            float[] qAll,
            List<?> kPages,
            List<?> vPages,
            List<?> kTails,
            List<?> vTails,
            int count,
            int pageSize,
            int startPos,
            int batch,
            int nHeads,
            int nKv,
            int hDim,
            int slidingWindow,
            float scale,
            boolean outRowMajorDB) {
        return VectorGqaKernels.pagedGqa(
                HAS_AVX512,
                SpinPool.INSTANCE,
                qAll,
                kPages,
                vPages,
                kTails,
                vTails,
                count,
                pageSize,
                startPos,
                batch,
                nHeads,
                nKv,
                hDim,
                slidingWindow,
                scale,
                outRowMajorDB);
    }

    @Override
    public Tensor clamp(Tensor x, double lo, double hi, boolean reuseFirstUnique) {
        return JvmCpuTensorBackend.INSTANCE.clamp(x, lo, hi, reuseFirstUnique);
    }

    @Override
    public Tensor cast(Tensor x, DType target) {
        return JvmCpuTensorBackend.INSTANCE.cast(x, target);
    }

    @Override
    public Tensor reduce(ReduceOp op, Tensor x, int[] axes, boolean keepDims) {
        if (HAS_AVX2) {
            Tensor ax0 =
                    VectorElementwiseKernels.tryReduceAxis0Float(
                            HAS_AVX512, op, x, axes, keepDims);
            if (ax0 != null) {
                return ax0;
            }
        }
        return JvmCpuTensorBackend.INSTANCE.reduce(op, x, axes, keepDims);
    }

    @Override
    public Tensor[] topk(Tensor x, int axis, int k) {
        return JvmCpuTensorBackend.INSTANCE.topk(x, axis, k);
    }

    @Override
    public Tensor einsum(String spec, Tensor... inputs) {
        return JvmCpuTensorBackend.INSTANCE.einsum(spec, inputs);
    }

    @Override
    public Tensor gather(Tensor table, int axis, Tensor indices) {
        return JvmCpuTensorBackend.INSTANCE.gather(table, axis, indices);
    }

    @Override
    public Tensor where(Tensor cond, Tensor x, Tensor y) {
        return JvmCpuTensorBackend.INSTANCE.where(cond, x, y);
    }

    @Override
    public Tensor sliceUpdate(
            Tensor target, int axis, int start, Tensor value, boolean reuseFirstUnique) {
        return JvmCpuTensorBackend.INSTANCE.sliceUpdate(
                target, axis, start, value, reuseFirstUnique);
    }

    @Override
    public Tensor[] matmulMulti(Tensor[] weights, Tensor x, DType accumDType) {
        if (!HAS_AVX2
                || weights == null
                || weights.length < 2
                || x.dtype() != DType.FLOAT
                || x.rank() != 1
                || (accumDType != null && accumDType != DType.FLOAT)) {
            return TensorBackend.super.matmulMulti(weights, x, accumDType);
        }
        int k = x.dim(0);
        int nMat = weights.length;
        MemorySegment[] segs = new MemorySegment[nMat];
        long[] startBytes = new long[nMat];
        long[] rowBytesArr = new long[nMat];
        StorageFormat[] fmts = new StorageFormat[nMat];
        int[] ms = new int[nMat];
        float[][] outs = new float[nMat][];
        int totalRows = 0;
        boolean needSubSums = false;
        for (int i = 0; i < nMat; i++) {
            Tensor w = weights[i];
            if (w.dtype() != DType.FLOAT || w.rank() != 2 || w.dim(1) != k) {
                return TensorBackend.super.matmulMulti(weights, x, accumDType);
            }
            long[] st = w.strides();
            StorageFormat fmt = w.storage().format();
            if (!fmt.isMmap()
                    || st[0] != (long) k
                    || st[1] != 1L
                    || !supportsSimdFormat(fmt, w.offset(), k)) {
                return TensorBackend.super.matmulMulti(weights, x, accumDType);
            }
            MemorySegment seg = QuantizationKernels.resolveSegment(w.storage().mapped());
            if (seg == null) {
                return TensorBackend.super.matmulMulti(weights, x, accumDType);
            }
            segs[i] = seg;
            fmts[i] = fmt;
            ms[i] = w.dim(0);
            rowBytesArr[i] = fmt.byteSizeForElements(k);
            startBytes[i] =
                    w.storage().mappedByteOffset()
                            + (w.offset() / fmt.blockElements()) * fmt.blockBytes();
            outs[i] = new float[ms[i]];
            totalRows += ms[i];
            if (fmt == StorageFormat.Q4_K || fmt == StorageFormat.Q5_K) {
                needSubSums = true;
            }
        }
        float[] xFloat = x.contiguous().storage().floatArray();
        float[] xSub =
                needSubSums ? QuantizationKernels.computeSubBlockSums(xFloat, 0, k) : null;
        final int totR = totalRows;
        if ((long) totR * (long) k >= PARALLEL_WORK_THRESHOLD && totR >= 64) {
            SpinPool.INSTANCE.run(
                    SpinPool.INSTANCE.decodeThreads(),
                    (wid, active) -> {
                        float[] laneBuf = new float[F_LANES];
                        // Split EVERY matrix proportionally across workers so mixed Q4_K / Q6_K
                        // (e.g. wq/wk Q4_K + wv Q6_K) has zero tail-worker load imbalance!
                        for (int gi = 0; gi < nMat; gi++) {
                            int m = ms[gi];
                            int r0 = (wid * m) / active;
                            int r1 = ((wid + 1) * m) / active;
                            if (r0 >= r1) continue;
                            MemorySegment seg = segs[gi];
                            long sb = startBytes[gi];
                            long rb = rowBytesArr[gi];
                            StorageFormat fmt = fmts[gi];
                            float[] dst = outs[gi];
                            for (int r = r0; r < r1; r++) {
                                dst[r] =
                                        dotRowSimd(
                                                seg, sb + r * rb, fmt, k, xFloat, 0, xSub, laneBuf);
                            }
                        }
                    });
        } else {
            float[] laneBuf = new float[F_LANES];
            for (int gi = 0; gi < nMat; gi++) {
                long rb = rowBytesArr[gi];
                for (int r = 0; r < ms[gi]; r++) {
                    outs[gi][r] =
                            dotRowSimd(
                                    segs[gi],
                                    startBytes[gi] + r * rb,
                                    fmts[gi],
                                    k,
                                    xFloat,
                                    0,
                                    xSub,
                                    laneBuf);
                }
            }
        }
        Tensor[] result = new Tensor[nMat];
        for (int i = 0; i < nMat; i++) {
            result[i] = Tensor.fromUnique(DType.FLOAT, outs[i], ms[i]);
        }
        return result;
    }

    @Override
    public Tensor matmul(Tensor a, Tensor b, DType accumDType) {
        if (!HAS_AVX2
                || a.dtype() != DType.FLOAT
                || b.dtype() != DType.FLOAT
                || (accumDType != null && accumDType != DType.FLOAT)) {
            return JvmCpuTensorBackend.INSTANCE.matmul(a, b, accumDType);
        }
        int[] sa = a.shape();
        int[] sb = b.shape();
        if (sa.length == 0 || sb.length == 0 || (sa.length == 1 && sb.length == 1)) {
            return JvmCpuTensorBackend.INSTANCE.matmul(a, b, accumDType);
        }

        boolean squeezeM = sa.length == 1;
        boolean squeezeN = sb.length == 1;
        Tensor a2 = squeezeM ? a.unsqueeze(0) : a;
        Tensor b2 = squeezeN ? b.unsqueeze(1) : b;
        int[] sA = a2.shape();
        int[] sB = b2.shape();
        if (sA.length != 2 || sB.length != 2) {
            return JvmCpuTensorBackend.INSTANCE.matmul(a, b, accumDType);
        }
        int m = sA[0];
        int k = sA[1];
        int kB = sB[0];
        int n = sB[1];
        if (k != kB) {
            return JvmCpuTensorBackend.INSTANCE.matmul(a, b, accumDType);
        }

        // Fast path 1: quantized left-operand 2-D row-major matrix A [M, K] @ B [K, N]
        long[] stA = a2.strides();
        if (a2.storage().format().isMmap() && stA[0] == (long) k && stA[1] == 1L) {
            Tensor res = tryQuantizedLeft(a2, b2, m, k, n, squeezeM, squeezeN);
            if (res != null) {
                return res;
            }
        }

        // Fast path 2: quantized transposed right-operand A [M, K] @ B [K, N] (B.strides=[1, K])
        long[] stB = b2.strides();
        if (b2.storage().format().isMmap() && stB[0] == 1L && stB[1] == (long) k) {
            Tensor res = tryQuantizedTransposed(a2, b2, m, k, n, squeezeM, squeezeN);
            if (res != null) {
                return res;
            }
        }
        return JvmCpuTensorBackend.INSTANCE.matmul(a, b, accumDType);
    }

    private static boolean supportsSimdFormat(StorageFormat fmt, long elemOff, int k) {
        return switch (fmt) {
            case Q4_K, Q5_K, Q6_K -> elemOff % 256L == 0L && k > 0 && k % 256 == 0;
            case Q4_0, Q8_0 -> elemOff % 32L == 0L && k > 0 && k % 32 == 0;
            default -> false;
        };
    }

    private static Tensor tryQuantizedLeft(
            Tensor a2, Tensor b2, int m, int k, int n, boolean squeezeM, boolean squeezeN) {
        StorageFormat fmt = a2.storage().format();
        long aElemOff = a2.offset();
        if (!supportsSimdFormat(fmt, aElemOff, k)) {
            return null;
        }
        MappedRegion region = a2.storage().mapped();
        MemorySegment seg = QuantizationKernels.resolveSegment(region);
        if (seg == null) {
            return null;
        }
        long baseByte = a2.storage().mappedByteOffset();
        long rowBytes = fmt.byteSizeForElements(k);
        long startByte = baseByte + (aElemOff / fmt.blockElements()) * fmt.blockBytes();

        Tensor bContig = b2.contiguous();
        float[] bFloat = bContig.storage().floatArray();
        boolean useBatchedBroadcast =
                n >= 4 && (fmt == StorageFormat.Q4_K || fmt == StorageFormat.Q6_K);
        int vecPadAlign = HAS_AVX512 ? 16 : 8;
        int nEff = useBatchedBroadcast ? ((n + vecPadAlign - 1) & ~(vecPadAlign - 1)) : n;

        float[] rhs;
        if (n == 1 || (useBatchedBroadcast && nEff == n)) {
            // Zero-transpose fast path: N=1 vector or Broadcast-FMA reading row-major [K, N]!
            rhs = bFloat;
        } else if (useBatchedBroadcast) {
            // Zero-pad remainder columns (e.g. N=15 -> 16) so Broadcast-FMA never hits scalar tail!
            rhs = new float[k * nEff];
            for (int p = 0; p < k; p++) {
                System.arraycopy(bFloat, p * n, rhs, p * nEff, n);
            }
        } else {
            rhs = new float[n * k];
            for (int col = 0; col < n; col++) {
                int dst = col * k;
                for (int p = 0; p < k; p++) {
                    rhs[dst + p] = bFloat[p * n + col];
                }
            }
        }

        float[] outWork = new float[m * nEff];
        boolean needSubSums =
                !useBatchedBroadcast && (fmt == StorageFormat.Q4_K || fmt == StorageFormat.Q5_K);
        float[][] colSubSums = null;
        if (needSubSums) {
            colSubSums = new float[n][];
            for (int col = 0; col < n; col++) {
                colSubSums[col] = QuantizationKernels.computeSubBlockSums(rhs, col * k, k);
            }
        }

        long work = (long) m * (long) n * (long) k;
        final int fNEff = nEff;
        if (work >= PARALLEL_WORK_THRESHOLD && m >= 64) {
            int reqThreads =
                    useBatchedBroadcast
                            ? SpinPool.INSTANCE.prefillThreads()
                            : SpinPool.INSTANCE.decodeThreads();
            final float[][] fSub = colSubSums;
            final int rowAlign = useBatchedBroadcast ? (HAS_AVX512 ? 12 : 6) : 1;
            SpinPool.INSTANCE.run(
                    reqThreads,
                    (wid, active) -> {
                        int rawChunk = (m + active - 1) / active;
                        int chunk =
                                rowAlign > 1
                                        ? ((rawChunk + rowAlign - 1) / rowAlign) * rowAlign
                                        : rawChunk;
                        int r0 = Math.min(m, wid * chunk);
                        int r1 = Math.min(m, r0 + chunk);
                        if (r0 >= r1) return;
                        if (useBatchedBroadcast) {
                            if (HAS_AVX512) {
                                VectorGemmKernels.runLeftBatchedF512(
                                        seg, startByte, rowBytes, fmt, r0, r1, k, fNEff, rhs,
                                        outWork);
                            } else {
                                VectorGemmKernels.runLeftBatchedF256(
                                        seg, startByte, rowBytes, fmt, r0, r1, k, fNEff, rhs,
                                        outWork);
                            }
                        } else {
                            runLeftRows(
                                    seg, startByte, rowBytes, fmt, r0, r1, k, n, rhs, fSub,
                                    outWork);
                        }
                    });
        } else if (useBatchedBroadcast) {
            if (HAS_AVX512) {
                VectorGemmKernels.runLeftBatchedF512(
                        seg, startByte, rowBytes, fmt, 0, m, k, nEff, rhs, outWork);
            } else {
                VectorGemmKernels.runLeftBatchedF256(
                        seg, startByte, rowBytes, fmt, 0, m, k, nEff, rhs, outWork);
            }
        } else {
            runLeftRows(seg, startByte, rowBytes, fmt, 0, m, k, n, rhs, colSubSums, outWork);
        }

        float[] out;
        if (nEff == n) {
            out = outWork;
        } else {
            out = new float[m * n];
            for (int r = 0; r < m; r++) {
                System.arraycopy(outWork, r * nEff, out, r * n, n);
            }
        }

        Tensor res = Tensor.fromUnique(DType.FLOAT, out, m, n);
        if (squeezeM) res = res.squeeze(0);
        if (squeezeN) res = res.squeeze(res.rank() - 1);
        return res;
    }

    private static Tensor tryQuantizedTransposed(
            Tensor a2, Tensor b2, int m, int k, int n, boolean squeezeM, boolean squeezeN) {
        StorageFormat fmt = b2.storage().format();
        long bElemOff = b2.offset();
        if (!supportsSimdFormat(fmt, bElemOff, k)) {
            return null;
        }
        MappedRegion region = b2.storage().mapped();
        MemorySegment seg = QuantizationKernels.resolveSegment(region);
        if (seg == null) {
            return null;
        }
        long baseByte = b2.storage().mappedByteOffset();
        long rowBytes = fmt.byteSizeForElements(k);
        long startByte = baseByte + (bElemOff / fmt.blockElements()) * fmt.blockBytes();

        Tensor aContig = a2.contiguous();
        float[] aFloat = aContig.storage().floatArray();
        boolean needSubSums = fmt == StorageFormat.Q4_K || fmt == StorageFormat.Q5_K;
        float[][] rowSubSums = null;
        if (needSubSums) {
            rowSubSums = new float[m][];
            for (int row = 0; row < m; row++) {
                rowSubSums[row] = QuantizationKernels.computeSubBlockSums(aFloat, row * k, k);
            }
        }

        float[] out = new float[m * n];
        long work = (long) m * (long) n * (long) k;
        if (work >= PARALLEL_WORK_THRESHOLD && n >= 64) {
            final float[][] fSub = rowSubSums;
            SpinPool.INSTANCE.run(
                    SpinPool.INSTANCE.decodeThreads(),
                    (wid, active) -> {
                        int chunk = (n + active - 1) / active;
                        int c0 = Math.min(n, wid * chunk);
                        int c1 = Math.min(n, c0 + chunk);
                        if (c0 < c1) {
                            runTransposedCols(
                                    seg, startByte, rowBytes, fmt, c0, c1, m, k, n, aFloat, fSub,
                                    out);
                        }
                    });
        } else {
            runTransposedCols(
                    seg, startByte, rowBytes, fmt, 0, n, m, k, n, aFloat, rowSubSums, out);
        }

        Tensor res = Tensor.fromUnique(DType.FLOAT, out, m, n);
        if (squeezeM) res = res.squeeze(0);
        if (squeezeN) res = res.squeeze(res.rank() - 1);
        return res;
    }

    private static void runLeftRows(
            MemorySegment seg,
            long startByte,
            long rowBytes,
            StorageFormat fmt,
            int r0,
            int r1,
            int k,
            int n,
            float[] rhs,
            float[][] colSubSums,
            float[] out) {
        float[] laneBuf = new float[F_LANES];
        if (n == 1) {
            float[] sub = colSubSums != null ? colSubSums[0] : null;
            for (int row = r0; row < r1; row++) {
                out[row] =
                        dotRowSimd(seg, startByte + row * rowBytes, fmt, k, rhs, 0, sub, laneBuf);
            }
            return;
        }
        for (int row = r0; row < r1; row++) {
            long rowOff = startByte + row * rowBytes;
            int oBase = row * n;
            for (int col = 0; col < n; col++) {
                out[oBase + col] =
                        dotRowSimd(
                                seg,
                                rowOff,
                                fmt,
                                k,
                                rhs,
                                col * k,
                                colSubSums != null ? colSubSums[col] : null,
                                laneBuf);
            }
        }
    }

    private static void runTransposedCols(
            MemorySegment seg,
            long startByte,
            long rowBytes,
            StorageFormat fmt,
            int c0,
            int c1,
            int m,
            int k,
            int n,
            float[] aFloat,
            float[][] rowSubSums,
            float[] out) {
        float[] laneBuf = new float[F_LANES];
        for (int col = c0; col < c1; col++) {
            long wRowOff = startByte + col * rowBytes;
            for (int row = 0; row < m; row++) {
                out[row * n + col] =
                        dotRowSimd(
                                seg,
                                wRowOff,
                                fmt,
                                k,
                                aFloat,
                                row * k,
                                rowSubSums != null ? rowSubSums[row] : null,
                                laneBuf);
            }
        }
    }

    /** Deterministic tree-order sum over {@code laneBuf[0..len)} (bit-identical across tiers). */
    private static float sumLanes16(float[] b) {
        float s0 = (b[0] + b[1]) + (b[2] + b[3]);
        float s1 = (b[4] + b[5]) + (b[6] + b[7]);
        float s2 = (b[8] + b[9]) + (b[10] + b[11]);
        float s3 = (b[12] + b[13]) + (b[14] + b[15]);
        return (s0 + s1) + (s2 + s3);
    }

    private static float sumLanes8(float[] b) {
        return ((b[0] + b[1]) + (b[2] + b[3])) + ((b[4] + b[5]) + (b[6] + b[7]));
    }

    private static float dotRowSimd(
            MemorySegment seg,
            long rowOff,
            StorageFormat fmt,
            int k,
            float[] x,
            int xOff,
            float[] xSubSums,
            float[] laneBuf) {
        if (HAS_AVX512) {
            return switch (fmt) {
                case Q4_K -> dotQ4K_F512(seg, rowOff, k / 256, x, xOff, xSubSums, laneBuf);
                case Q6_K -> dotQ6K_F512(seg, rowOff, k / 256, x, xOff, laneBuf);
                case Q5_K -> dotQ5K_F512(seg, rowOff, k / 256, x, xOff, xSubSums, laneBuf);
                case Q8_0 -> dotQ8_0_F512(seg, rowOff, k / 32, x, xOff, laneBuf);
                case Q4_0 -> dotQ4_0_F512(seg, rowOff, k / 32, x, xOff, laneBuf);
                default -> throw new IllegalStateException("Unexpected SIMD format: " + fmt);
            };
        }
        return switch (fmt) {
            case Q4_K -> dotQ4K_F256(seg, rowOff, k / 256, x, xOff, xSubSums, laneBuf);
            case Q6_K -> dotQ6K_F256(seg, rowOff, k / 256, x, xOff, laneBuf);
            case Q5_K -> dotQ5K_F256(seg, rowOff, k / 256, x, xOff, xSubSums, laneBuf);
            case Q8_0 -> dotQ8_0_F256(seg, rowOff, k / 32, x, xOff, laneBuf);
            case Q4_0 -> dotQ4_0_F256(seg, rowOff, k / 32, x, xOff, laneBuf);
            default -> throw new IllegalStateException("Unexpected SIMD format: " + fmt);
        };
    }

    // ================================================================ AVX-512 (512-bit) GEMV

    private static float dotQ4K_F512(
            MemorySegment seg,
            long rowOff,
            int nb,
            float[] x,
            int xOff,
            float[] xSubSums,
            float[] laneBuf) {
        FloatVector acc = FloatVector.zero(F512);
        ByteVector mask0F = ByteVector.broadcast(B128, (byte) 0x0F);
        float minTotal = 0.0f;
        for (int b = 0; b < nb; b++) {
            long off = rowOff + b * 144L;
            float d = Float16.toFloat(seg.get(SHORT_LE, off));
            float dmin = Float16.toFloat(seg.get(SHORT_LE, off + 2L));
            int sc03 = seg.get(INT_LE, off + 4L);
            int sc47 = seg.get(INT_LE, off + 8L);
            int sc8b = seg.get(INT_LE, off + 12L);
            int sbBase = b * 8;
            minTotal +=
                    dmin
                            * ((sc47 & 63) * xSubSums[sbBase]
                                    + ((sc47 >>> 8) & 63) * xSubSums[sbBase + 1]
                                    + ((sc47 >>> 16) & 63) * xSubSums[sbBase + 2]
                                    + ((sc47 >>> 24) & 63) * xSubSums[sbBase + 3]
                                    + (((sc8b >>> 4) & 15) | ((sc47 >>> 2) & 48))
                                            * xSubSums[sbBase + 4]
                                    + (((sc8b >>> 12) & 15) | ((sc47 >>> 10) & 48))
                                            * xSubSums[sbBase + 5]
                                    + (((sc8b >>> 20) & 15) | ((sc47 >>> 18) & 48))
                                            * xSubSums[sbBase + 6]
                                    + (((sc8b >>> 28) & 15) | ((sc47 >>> 26) & 48))
                                            * xSubSums[sbBase + 7]);

            long qOff = off + 16L;
            int xb = xOff + b * 256;
            for (int c = 0; c < 4; c++) {
                int sLo, sHi;
                if (c == 0) {
                    sLo = sc03 & 63;
                    sHi = (sc03 >>> 8) & 63;
                } else if (c == 1) {
                    sLo = (sc03 >>> 16) & 63;
                    sHi = (sc03 >>> 24) & 63;
                } else if (c == 2) {
                    sLo = (sc8b & 15) | ((sc03 >>> 2) & 48);
                    sHi = ((sc8b >>> 8) & 15) | ((sc03 >>> 10) & 48);
                } else {
                    sLo = ((sc8b >>> 16) & 15) | ((sc03 >>> 18) & 48);
                    sHi = ((sc8b >>> 24) & 15) | ((sc03 >>> 26) & 48);
                }
                long qBase = qOff + c * 32L;
                int xBase = xb + c * 64;
                ByteVector qb0 = ByteVector.fromMemorySegment(B128, seg, qBase, LE);
                ByteVector qb1 = ByteVector.fromMemorySegment(B128, seg, qBase + 16L, LE);
                FloatVector qLo0 =
                        (FloatVector) qb0.and(mask0F).convertShape(VectorOperators.B2F, F512, 0);
                FloatVector qLo1 =
                        (FloatVector) qb1.and(mask0F).convertShape(VectorOperators.B2F, F512, 0);
                FloatVector qHi0 =
                        (FloatVector)
                                qb0.lanewise(VectorOperators.LSHR, 4)
                                        .and(mask0F)
                                        .convertShape(VectorOperators.B2F, F512, 0);
                FloatVector qHi1 =
                        (FloatVector)
                                qb1.lanewise(VectorOperators.LSHR, 4)
                                        .and(mask0F)
                                        .convertShape(VectorOperators.B2F, F512, 0);

                FloatVector x0 = FloatVector.fromArray(F512, x, xBase);
                FloatVector x1 = FloatVector.fromArray(F512, x, xBase + 16);
                FloatVector x2 = FloatVector.fromArray(F512, x, xBase + 32);
                FloatVector x3 = FloatVector.fromArray(F512, x, xBase + 48);

                FloatVector pLo = qLo0.fma(x0, qLo1.mul(x1));
                FloatVector pHi = qHi0.fma(x2, qHi1.mul(x3));
                acc = pLo.fma(FloatVector.broadcast(F512, d * sLo), acc);
                acc = pHi.fma(FloatVector.broadcast(F512, d * sHi), acc);
            }
        }
        acc.intoArray(laneBuf, 0);
        return sumLanes16(laneBuf) - minTotal;
    }

    private static float dotQ6K_F512(
            MemorySegment seg, long rowOff, int nb, float[] x, int xOff, float[] laneBuf) {
        FloatVector totalAcc = FloatVector.zero(F512);
        ByteVector mask0F = ByteVector.broadcast(B128, (byte) 0x0F);
        ByteVector mask03 = ByteVector.broadcast(B128, (byte) 0x03);
        ByteVector sub32 = ByteVector.broadcast(B128, (byte) 32);
        for (int b = 0; b < nb; b++) {
            long off = rowOff + b * 210L;
            float d = Float16.toFloat(seg.get(SHORT_LE, off + 208L));
            int xb = xOff + b * 256;
            for (int half = 0; half < 2; half++) {
                long qlOff = off + half * 64L;
                long qhOff = off + 128L + half * 32L;
                long scOff = off + 192L + half * 8L;
                int xh = xb + half * 128;
                for (int is = 0; is < 2; is++) {
                    float d0 = d * seg.get(ValueLayout.JAVA_BYTE, scOff + is);
                    float d2 = d * seg.get(ValueLayout.JAVA_BYTE, scOff + is + 2);
                    float d4 = d * seg.get(ValueLayout.JAVA_BYTE, scOff + is + 4);
                    float d6 = d * seg.get(ValueLayout.JAVA_BYTE, scOff + is + 6);
                    int lBase = is * 16;
                    ByteVector ql0 = ByteVector.fromMemorySegment(B128, seg, qlOff + lBase, LE);
                    ByteVector ql1 =
                            ByteVector.fromMemorySegment(B128, seg, qlOff + lBase + 32L, LE);
                    ByteVector qh = ByteVector.fromMemorySegment(B128, seg, qhOff + lBase, LE);

                    ByteVector q1b =
                            ql0.and(mask0F)
                                    .or(qh.and(mask03).lanewise(VectorOperators.LSHL, 4))
                                    .sub(sub32);
                    ByteVector q2b =
                            ql1.and(mask0F)
                                    .or(
                                            qh.lanewise(VectorOperators.LSHR, 2)
                                                    .and(mask03)
                                                    .lanewise(VectorOperators.LSHL, 4))
                                    .sub(sub32);
                    ByteVector q3b =
                            ql0.lanewise(VectorOperators.LSHR, 4)
                                    .and(mask0F)
                                    .or(
                                            qh.lanewise(VectorOperators.LSHR, 4)
                                                    .and(mask03)
                                                    .lanewise(VectorOperators.LSHL, 4))
                                    .sub(sub32);
                    ByteVector q4b =
                            ql1.lanewise(VectorOperators.LSHR, 4)
                                    .and(mask0F)
                                    .or(
                                            qh.lanewise(VectorOperators.LSHR, 6)
                                                    .and(mask03)
                                                    .lanewise(VectorOperators.LSHL, 4))
                                    .sub(sub32);

                    int idx = xh + lBase;
                    totalAcc =
                            ((FloatVector) q1b.convertShape(VectorOperators.B2F, F512, 0))
                                    .mul(FloatVector.fromArray(F512, x, idx))
                                    .fma(FloatVector.broadcast(F512, d0), totalAcc);
                    totalAcc =
                            ((FloatVector) q2b.convertShape(VectorOperators.B2F, F512, 0))
                                    .mul(FloatVector.fromArray(F512, x, idx + 32))
                                    .fma(FloatVector.broadcast(F512, d2), totalAcc);
                    totalAcc =
                            ((FloatVector) q3b.convertShape(VectorOperators.B2F, F512, 0))
                                    .mul(FloatVector.fromArray(F512, x, idx + 64))
                                    .fma(FloatVector.broadcast(F512, d4), totalAcc);
                    totalAcc =
                            ((FloatVector) q4b.convertShape(VectorOperators.B2F, F512, 0))
                                    .mul(FloatVector.fromArray(F512, x, idx + 96))
                                    .fma(FloatVector.broadcast(F512, d6), totalAcc);
                }
            }
        }
        totalAcc.intoArray(laneBuf, 0);
        return sumLanes16(laneBuf);
    }

    private static float dotQ5K_F512(
            MemorySegment seg,
            long rowOff,
            int nb,
            float[] x,
            int xOff,
            float[] xSubSums,
            float[] laneBuf) {
        FloatVector acc = FloatVector.zero(F512);
        ByteVector mask0F = ByteVector.broadcast(B128, (byte) 0x0F);
        ByteVector mask01 = ByteVector.broadcast(B128, (byte) 0x01);
        float minTotal = 0.0f;
        for (int b = 0; b < nb; b++) {
            long off = rowOff + b * 176L;
            float d = Float16.toFloat(seg.get(SHORT_LE, off));
            float dmin = Float16.toFloat(seg.get(SHORT_LE, off + 2L));
            int sc03 = seg.get(INT_LE, off + 4L);
            int sc47 = seg.get(INT_LE, off + 8L);
            int sc8b = seg.get(INT_LE, off + 12L);
            int sbBase = b * 8;
            minTotal +=
                    dmin
                            * ((sc47 & 63) * xSubSums[sbBase]
                                    + ((sc47 >>> 8) & 63) * xSubSums[sbBase + 1]
                                    + ((sc47 >>> 16) & 63) * xSubSums[sbBase + 2]
                                    + ((sc47 >>> 24) & 63) * xSubSums[sbBase + 3]
                                    + (((sc8b >>> 4) & 15) | ((sc47 >>> 2) & 48))
                                            * xSubSums[sbBase + 4]
                                    + (((sc8b >>> 12) & 15) | ((sc47 >>> 10) & 48))
                                            * xSubSums[sbBase + 5]
                                    + (((sc8b >>> 20) & 15) | ((sc47 >>> 18) & 48))
                                            * xSubSums[sbBase + 6]
                                    + (((sc8b >>> 28) & 15) | ((sc47 >>> 26) & 48))
                                            * xSubSums[sbBase + 7]);

            ByteVector qh0 = ByteVector.fromMemorySegment(B128, seg, off + 16L, LE);
            ByteVector qh1 = ByteVector.fromMemorySegment(B128, seg, off + 32L, LE);
            long qOff = off + 48L;
            int xb = xOff + b * 256;
            for (int c = 0; c < 4; c++) {
                int sLo, sHi;
                if (c == 0) {
                    sLo = sc03 & 63;
                    sHi = (sc03 >>> 8) & 63;
                } else if (c == 1) {
                    sLo = (sc03 >>> 16) & 63;
                    sHi = (sc03 >>> 24) & 63;
                } else if (c == 2) {
                    sLo = (sc8b & 15) | ((sc03 >>> 2) & 48);
                    sHi = ((sc8b >>> 8) & 15) | ((sc03 >>> 10) & 48);
                } else {
                    sLo = ((sc8b >>> 16) & 15) | ((sc03 >>> 18) & 48);
                    sHi = ((sc8b >>> 24) & 15) | ((sc03 >>> 26) & 48);
                }
                int shLo = c * 2;
                int shHi = shLo + 1;
                long qBase = qOff + c * 32L;
                int xBase = xb + c * 64;
                ByteVector qb0 = ByteVector.fromMemorySegment(B128, seg, qBase, LE);
                ByteVector qb1 = ByteVector.fromMemorySegment(B128, seg, qBase + 16L, LE);

                ByteVector hiLo0 =
                        (shLo == 0 ? qh0 : qh0.lanewise(VectorOperators.LSHR, shLo))
                                .and(mask01)
                                .lanewise(VectorOperators.LSHL, 4);
                ByteVector hiLo1 =
                        (shLo == 0 ? qh1 : qh1.lanewise(VectorOperators.LSHR, shLo))
                                .and(mask01)
                                .lanewise(VectorOperators.LSHL, 4);
                ByteVector hiHi0 =
                        qh0.lanewise(VectorOperators.LSHR, shHi)
                                .and(mask01)
                                .lanewise(VectorOperators.LSHL, 4);
                ByteVector hiHi1 =
                        qh1.lanewise(VectorOperators.LSHR, shHi)
                                .and(mask01)
                                .lanewise(VectorOperators.LSHL, 4);

                FloatVector qLo0 =
                        (FloatVector)
                                qb0.and(mask0F).or(hiLo0).convertShape(VectorOperators.B2F, F512, 0);
                FloatVector qLo1 =
                        (FloatVector)
                                qb1.and(mask0F).or(hiLo1).convertShape(VectorOperators.B2F, F512, 0);
                FloatVector qHi0 =
                        (FloatVector)
                                qb0.lanewise(VectorOperators.LSHR, 4)
                                        .and(mask0F)
                                        .or(hiHi0)
                                        .convertShape(VectorOperators.B2F, F512, 0);
                FloatVector qHi1 =
                        (FloatVector)
                                qb1.lanewise(VectorOperators.LSHR, 4)
                                        .and(mask0F)
                                        .or(hiHi1)
                                        .convertShape(VectorOperators.B2F, F512, 0);

                FloatVector pLo =
                        qLo0.fma(
                                FloatVector.fromArray(F512, x, xBase),
                                qLo1.mul(FloatVector.fromArray(F512, x, xBase + 16)));
                FloatVector pHi =
                        qHi0.fma(
                                FloatVector.fromArray(F512, x, xBase + 32),
                                qHi1.mul(FloatVector.fromArray(F512, x, xBase + 48)));
                acc = pLo.fma(FloatVector.broadcast(F512, d * sLo), acc);
                acc = pHi.fma(FloatVector.broadcast(F512, d * sHi), acc);
            }
        }
        acc.intoArray(laneBuf, 0);
        return sumLanes16(laneBuf) - minTotal;
    }

    private static float dotQ8_0_F512(
            MemorySegment seg, long rowOff, int nb, float[] x, int xOff, float[] laneBuf) {
        FloatVector acc = FloatVector.zero(F512);
        for (int b = 0; b < nb; b++) {
            long off = rowOff + b * 34L;
            float d = Float16.toFloat(seg.get(SHORT_LE, off));
            int xb = xOff + b * 32;
            FloatVector q0 =
                    (FloatVector)
                            ByteVector.fromMemorySegment(B128, seg, off + 2L, LE)
                                    .convertShape(VectorOperators.B2F, F512, 0);
            FloatVector q1 =
                    (FloatVector)
                            ByteVector.fromMemorySegment(B128, seg, off + 18L, LE)
                                    .convertShape(VectorOperators.B2F, F512, 0);
            FloatVector p =
                    q0.fma(
                            FloatVector.fromArray(F512, x, xb),
                            q1.mul(FloatVector.fromArray(F512, x, xb + 16)));
            acc = p.fma(FloatVector.broadcast(F512, d), acc);
        }
        acc.intoArray(laneBuf, 0);
        return sumLanes16(laneBuf);
    }

    private static float dotQ4_0_F512(
            MemorySegment seg, long rowOff, int nb, float[] x, int xOff, float[] laneBuf) {
        FloatVector acc = FloatVector.zero(F512);
        ByteVector mask0F = ByteVector.broadcast(B128, (byte) 0x0F);
        ByteVector sub8 = ByteVector.broadcast(B128, (byte) 8);
        for (int b = 0; b < nb; b++) {
            long off = rowOff + b * 18L;
            float d = Float16.toFloat(seg.get(SHORT_LE, off));
            int xb = xOff + b * 32;
            ByteVector qb = ByteVector.fromMemorySegment(B128, seg, off + 2L, LE);
            FloatVector q0 =
                    (FloatVector)
                            qb.and(mask0F).sub(sub8).convertShape(VectorOperators.B2F, F512, 0);
            FloatVector q1 =
                    (FloatVector)
                            qb.lanewise(VectorOperators.LSHR, 4)
                                    .and(mask0F)
                                    .sub(sub8)
                                    .convertShape(VectorOperators.B2F, F512, 0);
            FloatVector p =
                    q0.fma(
                            FloatVector.fromArray(F512, x, xb),
                            q1.mul(FloatVector.fromArray(F512, x, xb + 16)));
            acc = p.fma(FloatVector.broadcast(F512, d), acc);
        }
        acc.intoArray(laneBuf, 0);
        return sumLanes16(laneBuf);
    }

    // ================================================================ AVX2 (256-bit) GEMV

    private static float dotQ4K_F256(
            MemorySegment seg,
            long rowOff,
            int nb,
            float[] x,
            int xOff,
            float[] xSubSums,
            float[] laneBuf) {
        FloatVector acc = FloatVector.zero(F256);
        ByteVector mask0F = ByteVector.broadcast(B64, (byte) 0x0F);
        float minTotal = 0.0f;
        for (int b = 0; b < nb; b++) {
            long off = rowOff + b * 144L;
            float d = Float16.toFloat(seg.get(SHORT_LE, off));
            float dmin = Float16.toFloat(seg.get(SHORT_LE, off + 2L));
            int sc03 = seg.get(INT_LE, off + 4L);
            int sc47 = seg.get(INT_LE, off + 8L);
            int sc8b = seg.get(INT_LE, off + 12L);
            int sbBase = b * 8;
            minTotal +=
                    dmin
                            * ((sc47 & 63) * xSubSums[sbBase]
                                    + ((sc47 >>> 8) & 63) * xSubSums[sbBase + 1]
                                    + ((sc47 >>> 16) & 63) * xSubSums[sbBase + 2]
                                    + ((sc47 >>> 24) & 63) * xSubSums[sbBase + 3]
                                    + (((sc8b >>> 4) & 15) | ((sc47 >>> 2) & 48))
                                            * xSubSums[sbBase + 4]
                                    + (((sc8b >>> 12) & 15) | ((sc47 >>> 10) & 48))
                                            * xSubSums[sbBase + 5]
                                    + (((sc8b >>> 20) & 15) | ((sc47 >>> 18) & 48))
                                            * xSubSums[sbBase + 6]
                                    + (((sc8b >>> 28) & 15) | ((sc47 >>> 26) & 48))
                                            * xSubSums[sbBase + 7]);
            long qOff = off + 16L;
            int xb = xOff + b * 256;
            for (int c = 0; c < 4; c++) {
                int sLo, sHi;
                if (c == 0) {
                    sLo = sc03 & 63;
                    sHi = (sc03 >>> 8) & 63;
                } else if (c == 1) {
                    sLo = (sc03 >>> 16) & 63;
                    sHi = (sc03 >>> 24) & 63;
                } else if (c == 2) {
                    sLo = (sc8b & 15) | ((sc03 >>> 2) & 48);
                    sHi = ((sc8b >>> 8) & 15) | ((sc03 >>> 10) & 48);
                } else {
                    sLo = ((sc8b >>> 16) & 15) | ((sc03 >>> 18) & 48);
                    sHi = ((sc8b >>> 24) & 15) | ((sc03 >>> 26) & 48);
                }
                FloatVector dLo = FloatVector.broadcast(F256, d * sLo);
                FloatVector dHi = FloatVector.broadcast(F256, d * sHi);
                long qBase = qOff + c * 32L;
                int xBase = xb + c * 64;
                for (int l = 0; l < 32; l += 8) {
                    ByteVector qb = ByteVector.fromMemorySegment(B64, seg, qBase + l, LE);
                    FloatVector qLo =
                            (FloatVector) qb.and(mask0F).convertShape(VectorOperators.B2F, F256, 0);
                    FloatVector qHi =
                            (FloatVector)
                                    qb.lanewise(VectorOperators.LSHR, 4)
                                            .and(mask0F)
                                            .convertShape(VectorOperators.B2F, F256, 0);
                    acc = qLo.mul(FloatVector.fromArray(F256, x, xBase + l)).fma(dLo, acc);
                    acc = qHi.mul(FloatVector.fromArray(F256, x, xBase + 32 + l)).fma(dHi, acc);
                }
            }
        }
        acc.intoArray(laneBuf, 0);
        return sumLanes8(laneBuf) - minTotal;
    }

    private static float dotQ6K_F256(
            MemorySegment seg, long rowOff, int nb, float[] x, int xOff, float[] laneBuf) {
        FloatVector acc = FloatVector.zero(F256);
        ByteVector mask0F = ByteVector.broadcast(B64, (byte) 0x0F);
        ByteVector mask03 = ByteVector.broadcast(B64, (byte) 0x03);
        ByteVector sub32 = ByteVector.broadcast(B64, (byte) 32);
        for (int b = 0; b < nb; b++) {
            long off = rowOff + b * 210L;
            float d = Float16.toFloat(seg.get(SHORT_LE, off + 208L));
            int xb = xOff + b * 256;
            for (int half = 0; half < 2; half++) {
                long qlOff = off + half * 64L;
                long qhOff = off + 128L + half * 32L;
                long scOff = off + 192L + half * 8L;
                int xh = xb + half * 128;
                for (int is = 0; is < 2; is++) {
                    FloatVector d0 =
                            FloatVector.broadcast(
                                    F256, d * seg.get(ValueLayout.JAVA_BYTE, scOff + is));
                    FloatVector d2 =
                            FloatVector.broadcast(
                                    F256, d * seg.get(ValueLayout.JAVA_BYTE, scOff + is + 2));
                    FloatVector d4 =
                            FloatVector.broadcast(
                                    F256, d * seg.get(ValueLayout.JAVA_BYTE, scOff + is + 4));
                    FloatVector d6 =
                            FloatVector.broadcast(
                                    F256, d * seg.get(ValueLayout.JAVA_BYTE, scOff + is + 6));
                    for (int j = 0; j < 16; j += 8) {
                        int l = is * 16 + j;
                        ByteVector ql0 = ByteVector.fromMemorySegment(B64, seg, qlOff + l, LE);
                        ByteVector ql1 =
                                ByteVector.fromMemorySegment(B64, seg, qlOff + l + 32L, LE);
                        ByteVector qh = ByteVector.fromMemorySegment(B64, seg, qhOff + l, LE);
                        int idx = xh + l;
                        acc =
                                ((FloatVector)
                                                ql0.and(mask0F)
                                                        .or(
                                                                qh.and(mask03)
                                                                        .lanewise(
                                                                                VectorOperators
                                                                                        .LSHL,
                                                                                4))
                                                        .sub(sub32)
                                                        .convertShape(VectorOperators.B2F, F256, 0))
                                        .mul(FloatVector.fromArray(F256, x, idx))
                                        .fma(d0, acc);
                        acc =
                                ((FloatVector)
                                                ql1.and(mask0F)
                                                        .or(
                                                                qh.lanewise(
                                                                                VectorOperators
                                                                                        .LSHR,
                                                                                2)
                                                                        .and(mask03)
                                                                        .lanewise(
                                                                                VectorOperators
                                                                                        .LSHL,
                                                                                4))
                                                        .sub(sub32)
                                                        .convertShape(VectorOperators.B2F, F256, 0))
                                        .mul(FloatVector.fromArray(F256, x, idx + 32))
                                        .fma(d2, acc);
                        acc =
                                ((FloatVector)
                                                ql0.lanewise(VectorOperators.LSHR, 4)
                                                        .and(mask0F)
                                                        .or(
                                                                qh.lanewise(
                                                                                VectorOperators
                                                                                        .LSHR,
                                                                                4)
                                                                        .and(mask03)
                                                                        .lanewise(
                                                                                VectorOperators
                                                                                        .LSHL,
                                                                                4))
                                                        .sub(sub32)
                                                        .convertShape(VectorOperators.B2F, F256, 0))
                                        .mul(FloatVector.fromArray(F256, x, idx + 64))
                                        .fma(d4, acc);
                        acc =
                                ((FloatVector)
                                                ql1.lanewise(VectorOperators.LSHR, 4)
                                                        .and(mask0F)
                                                        .or(
                                                                qh.lanewise(
                                                                                VectorOperators
                                                                                        .LSHR,
                                                                                6)
                                                                        .and(mask03)
                                                                        .lanewise(
                                                                                VectorOperators
                                                                                        .LSHL,
                                                                                4))
                                                        .sub(sub32)
                                                        .convertShape(VectorOperators.B2F, F256, 0))
                                        .mul(FloatVector.fromArray(F256, x, idx + 96))
                                        .fma(d6, acc);
                    }
                }
            }
        }
        acc.intoArray(laneBuf, 0);
        return sumLanes8(laneBuf);
    }

    private static float dotQ5K_F256(
            MemorySegment seg,
            long rowOff,
            int nb,
            float[] x,
            int xOff,
            float[] xSubSums,
            float[] laneBuf) {
        FloatVector acc = FloatVector.zero(F256);
        ByteVector mask0F = ByteVector.broadcast(B64, (byte) 0x0F);
        ByteVector mask01 = ByteVector.broadcast(B64, (byte) 0x01);
        float minTotal = 0.0f;
        for (int b = 0; b < nb; b++) {
            long off = rowOff + b * 176L;
            float d = Float16.toFloat(seg.get(SHORT_LE, off));
            float dmin = Float16.toFloat(seg.get(SHORT_LE, off + 2L));
            int sc03 = seg.get(INT_LE, off + 4L);
            int sc47 = seg.get(INT_LE, off + 8L);
            int sc8b = seg.get(INT_LE, off + 12L);
            int sbBase = b * 8;
            minTotal +=
                    dmin
                            * ((sc47 & 63) * xSubSums[sbBase]
                                    + ((sc47 >>> 8) & 63) * xSubSums[sbBase + 1]
                                    + ((sc47 >>> 16) & 63) * xSubSums[sbBase + 2]
                                    + ((sc47 >>> 24) & 63) * xSubSums[sbBase + 3]
                                    + (((sc8b >>> 4) & 15) | ((sc47 >>> 2) & 48))
                                            * xSubSums[sbBase + 4]
                                    + (((sc8b >>> 12) & 15) | ((sc47 >>> 10) & 48))
                                            * xSubSums[sbBase + 5]
                                    + (((sc8b >>> 20) & 15) | ((sc47 >>> 18) & 48))
                                            * xSubSums[sbBase + 6]
                                    + (((sc8b >>> 28) & 15) | ((sc47 >>> 26) & 48))
                                            * xSubSums[sbBase + 7]);
            long qhOff = off + 16L;
            long qOff = off + 48L;
            int xb = xOff + b * 256;
            for (int c = 0; c < 4; c++) {
                int sLo, sHi;
                if (c == 0) {
                    sLo = sc03 & 63;
                    sHi = (sc03 >>> 8) & 63;
                } else if (c == 1) {
                    sLo = (sc03 >>> 16) & 63;
                    sHi = (sc03 >>> 24) & 63;
                } else if (c == 2) {
                    sLo = (sc8b & 15) | ((sc03 >>> 2) & 48);
                    sHi = ((sc8b >>> 8) & 15) | ((sc03 >>> 10) & 48);
                } else {
                    sLo = ((sc8b >>> 16) & 15) | ((sc03 >>> 18) & 48);
                    sHi = ((sc8b >>> 24) & 15) | ((sc03 >>> 26) & 48);
                }
                int shLo = c * 2;
                int shHi = shLo + 1;
                FloatVector dLo = FloatVector.broadcast(F256, d * sLo);
                FloatVector dHi = FloatVector.broadcast(F256, d * sHi);
                long qBase = qOff + c * 32L;
                int xBase = xb + c * 64;
                for (int l = 0; l < 32; l += 8) {
                    ByteVector qb = ByteVector.fromMemorySegment(B64, seg, qBase + l, LE);
                    ByteVector qh = ByteVector.fromMemorySegment(B64, seg, qhOff + l, LE);
                    ByteVector hiLo =
                            (shLo == 0 ? qh : qh.lanewise(VectorOperators.LSHR, shLo))
                                    .and(mask01)
                                    .lanewise(VectorOperators.LSHL, 4);
                    ByteVector hiHi =
                            qh.lanewise(VectorOperators.LSHR, shHi)
                                    .and(mask01)
                                    .lanewise(VectorOperators.LSHL, 4);
                    FloatVector qLo =
                            (FloatVector)
                                    qb.and(mask0F)
                                            .or(hiLo)
                                            .convertShape(VectorOperators.B2F, F256, 0);
                    FloatVector qHi =
                            (FloatVector)
                                    qb.lanewise(VectorOperators.LSHR, 4)
                                            .and(mask0F)
                                            .or(hiHi)
                                            .convertShape(VectorOperators.B2F, F256, 0);
                    acc = qLo.mul(FloatVector.fromArray(F256, x, xBase + l)).fma(dLo, acc);
                    acc = qHi.mul(FloatVector.fromArray(F256, x, xBase + 32 + l)).fma(dHi, acc);
                }
            }
        }
        acc.intoArray(laneBuf, 0);
        return sumLanes8(laneBuf) - minTotal;
    }

    private static float dotQ8_0_F256(
            MemorySegment seg, long rowOff, int nb, float[] x, int xOff, float[] laneBuf) {
        FloatVector acc = FloatVector.zero(F256);
        for (int b = 0; b < nb; b++) {
            long off = rowOff + b * 34L;
            FloatVector vd = FloatVector.broadcast(F256, Float16.toFloat(seg.get(SHORT_LE, off)));
            int xb = xOff + b * 32;
            for (int l = 0; l < 32; l += 8) {
                FloatVector q =
                        (FloatVector)
                                ByteVector.fromMemorySegment(B64, seg, off + 2L + l, LE)
                                        .convertShape(VectorOperators.B2F, F256, 0);
                acc = q.mul(FloatVector.fromArray(F256, x, xb + l)).fma(vd, acc);
            }
        }
        acc.intoArray(laneBuf, 0);
        return sumLanes8(laneBuf);
    }

    private static float dotQ4_0_F256(
            MemorySegment seg, long rowOff, int nb, float[] x, int xOff, float[] laneBuf) {
        FloatVector acc = FloatVector.zero(F256);
        ByteVector mask0F = ByteVector.broadcast(B64, (byte) 0x0F);
        ByteVector sub8 = ByteVector.broadcast(B64, (byte) 8);
        for (int b = 0; b < nb; b++) {
            long off = rowOff + b * 18L;
            FloatVector vd = FloatVector.broadcast(F256, Float16.toFloat(seg.get(SHORT_LE, off)));
            int xb = xOff + b * 32;
            for (int l = 0; l < 16; l += 8) {
                ByteVector qb = ByteVector.fromMemorySegment(B64, seg, off + 2L + l, LE);
                FloatVector q0 =
                        (FloatVector)
                                qb.and(mask0F).sub(sub8).convertShape(VectorOperators.B2F, F256, 0);
                FloatVector q1 =
                        (FloatVector)
                                qb.lanewise(VectorOperators.LSHR, 4)
                                        .and(mask0F)
                                        .sub(sub8)
                                        .convertShape(VectorOperators.B2F, F256, 0);
                acc = q0.mul(FloatVector.fromArray(F256, x, xb + l)).fma(vd, acc);
                acc = q1.mul(FloatVector.fromArray(F256, x, xb + 16 + l)).fma(vd, acc);
            }
        }
        acc.intoArray(laneBuf, 0);
        return sumLanes8(laneBuf);
    }
}
