package org.babblelang.examples.llm.vector;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.concurrent.ForkJoinPool;
import java.util.stream.IntStream;
import jdk.incubator.vector.ByteVector;
import jdk.incubator.vector.FloatVector;
import jdk.incubator.vector.VectorOperators;
import jdk.incubator.vector.VectorSpecies;
import org.babblelang.runtime.jvm.Float16;
import org.babblelang.runtime.jvm.mmap.MappedRegion;
import org.babblelang.runtime.tensor.DType;
import org.babblelang.runtime.tensor.JvmCpuTensorBackend;
import org.babblelang.runtime.tensor.QuantizationKernels;
import org.babblelang.runtime.tensor.StorageFormat;
import org.babblelang.runtime.tensor.Tensor;
import org.babblelang.runtime.tensor.TensorBackend;

/**
 * Optional {@code jdk.incubator.vector} SIMD {@link TensorBackend} SPI provider ({@code
 * BIP033-D11}). Accelerates GGML quantized GEMV ({@code M=1} decode) and batched quantized GEMM
 * ({@code M>1} prefill) using inlined AVX-512 ({@code 512-bit}) or AVX2 ({@code 256-bit}) vector
 * kernels with zero native code.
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
        return "VectorTensorBackend (" + (F_LANES * 32) + "-bit SIMD)";
    }

    @Override
    public Tensor elementwiseBinary(BinaryOp op, Tensor a, Tensor b, boolean reuseFirstUnique) {
        return JvmCpuTensorBackend.INSTANCE.elementwiseBinary(op, a, b, reuseFirstUnique);
    }

    @Override
    public Tensor elementwiseBinaryScalar(
            BinaryOp op, Tensor a, double scalar, boolean scalarOnLeft, boolean reuseFirstUnique) {
        return JvmCpuTensorBackend.INSTANCE.elementwiseBinaryScalar(
                op, a, scalar, scalarOnLeft, reuseFirstUnique);
    }

    @Override
    public Tensor elementwiseUnary(UnaryOp op, Tensor x, boolean reuseFirstUnique) {
        return JvmCpuTensorBackend.INSTANCE.elementwiseUnary(op, x, reuseFirstUnique);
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
        float[] rhs;
        if (n == 1) {
            rhs = bFloat;
        } else {
            rhs = new float[n * k];
            for (int col = 0; col < n; col++) {
                int dst = col * k;
                for (int p = 0; p < k; p++) {
                    rhs[dst + p] = bFloat[p * n + col];
                }
            }
        }

        float[] out = new float[m * n];
        boolean useBatchedDequant =
                n >= 4 && HAS_AVX512 && (fmt == StorageFormat.Q4_K || fmt == StorageFormat.Q6_K);
        boolean needSubSums =
                !useBatchedDequant && (fmt == StorageFormat.Q4_K || fmt == StorageFormat.Q5_K);
        float[][] colSubSums = null;
        if (needSubSums) {
            colSubSums = new float[n][];
            for (int col = 0; col < n; col++) {
                colSubSums[col] = QuantizationKernels.computeSubBlockSums(rhs, col * k, k);
            }
        }

        long work = (long) m * (long) n * (long) k;
        if (work >= PARALLEL_WORK_THRESHOLD && m >= 64) {
            int chunks = Math.min(m, Math.max(1, ForkJoinPool.getCommonPoolParallelism() * 2));
            int chunkSize = (m + chunks - 1) / chunks;
            final float[][] fSub = colSubSums;
            ForkJoinPool.commonPool()
                    .submit(() ->
                            IntStream.range(0, chunks)
                                    .parallel()
                                    .forEach(c -> {
                                        int r0 = c * chunkSize;
                                        int r1 = Math.min(m, r0 + chunkSize);
                                        if (useBatchedDequant) {
                                            runLeftBatchedF512(
                                                    seg, startByte, rowBytes, fmt, r0, r1, k, n,
                                                    rhs, out);
                                        } else {
                                            runLeftRows(
                                                    seg, startByte, rowBytes, fmt, r0, r1, k, n,
                                                    rhs, fSub, out);
                                        }
                                    }))
                    .join();
        } else if (useBatchedDequant) {
            runLeftBatchedF512(seg, startByte, rowBytes, fmt, 0, m, k, n, rhs, out);
        } else {
            runLeftRows(seg, startByte, rowBytes, fmt, 0, m, k, n, rhs, colSubSums, out);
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
            int chunks = Math.min(n, Math.max(1, ForkJoinPool.getCommonPoolParallelism() * 2));
            int chunkSize = (n + chunks - 1) / chunks;
            final float[][] fSub = rowSubSums;
            ForkJoinPool.commonPool()
                    .submit(() ->
                            IntStream.range(0, chunks)
                                    .parallel()
                                    .forEach(c -> {
                                        int c0 = c * chunkSize;
                                        int c1 = Math.min(n, c0 + chunkSize);
                                        runTransposedCols(
                                                seg, startByte, rowBytes, fmt, c0, c1, m, k, n,
                                                aFloat, fSub, out);
                                    }))
                    .join();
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

    // ================================================================ AVX-512 (512-bit) kernels
    // Every hot loop stays fully self-contained (zero Vector parameters/returns) so HotSpot C2
    // keeps all ByteVector/FloatVector values in ZMM registers with zero vector boxing.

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
                int sLo;
                int sHi;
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

                    FloatVector f1 = (FloatVector) q1b.convertShape(VectorOperators.B2F, F512, 0);
                    FloatVector f2 = (FloatVector) q2b.convertShape(VectorOperators.B2F, F512, 0);
                    FloatVector f3 = (FloatVector) q3b.convertShape(VectorOperators.B2F, F512, 0);
                    FloatVector f4 = (FloatVector) q4b.convertShape(VectorOperators.B2F, F512, 0);

                    int idx = xh + lBase;
                    FloatVector x0 = FloatVector.fromArray(F512, x, idx);
                    FloatVector x2 = FloatVector.fromArray(F512, x, idx + 32);
                    FloatVector x4 = FloatVector.fromArray(F512, x, idx + 64);
                    FloatVector x6 = FloatVector.fromArray(F512, x, idx + 96);

                    totalAcc = f1.mul(x0).fma(FloatVector.broadcast(F512, d0), totalAcc);
                    totalAcc = f2.mul(x2).fma(FloatVector.broadcast(F512, d2), totalAcc);
                    totalAcc = f3.mul(x4).fma(FloatVector.broadcast(F512, d4), totalAcc);
                    totalAcc = f4.mul(x6).fma(FloatVector.broadcast(F512, d6), totalAcc);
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
                int sLo;
                int sHi;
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

    // ================================================================ AVX-512 Batched Prefill GEMM
    // Dequantizes each 256-weight block ONCE into L1 float[256] and runs 4-token-unrolled AVX-512
    // FMA across all `n` prompt tokens simultaneously (amortizing DRAM weight reads by `n`).

    private static void runLeftBatchedF512(
            MemorySegment seg,
            long startByte,
            long rowBytes,
            StorageFormat fmt,
            int r0,
            int r1,
            int k,
            int n,
            float[] rhs,
            float[] out) {
        int nb = k / 256;
        boolean isQ4K = fmt == StorageFormat.Q4_K;
        long blkBytes = isQ4K ? 144L : 210L;
        float[] wBlk = new float[256];
        float[] laneBuf = new float[16];
        for (int row = r0; row < r1; row++) {
            long rowOff = startByte + row * rowBytes;
            int oBase = row * n;
            Arrays.fill(out, oBase, oBase + n, 0.0f);
            for (int b = 0; b < nb; b++) {
                long blkOff = rowOff + b * blkBytes;
                if (isQ4K) {
                    dequantQ4KBlock_F512(seg, blkOff, wBlk);
                } else {
                    dequantQ6KBlock_F512(seg, blkOff, wBlk);
                }
                int xb = b * 256;
                int col = 0;
                for (; col + 3 < n; col += 4) {
                    int x0 = col * k + xb;
                    int x1 = (col + 1) * k + xb;
                    int x2 = (col + 2) * k + xb;
                    int x3 = (col + 3) * k + xb;
                    FloatVector a0 = FloatVector.zero(F512);
                    FloatVector a1 = FloatVector.zero(F512);
                    FloatVector a2 = FloatVector.zero(F512);
                    FloatVector a3 = FloatVector.zero(F512);
                    for (int i = 0; i < 256; i += 16) {
                        FloatVector wv = FloatVector.fromArray(F512, wBlk, i);
                        a0 = wv.fma(FloatVector.fromArray(F512, rhs, x0 + i), a0);
                        a1 = wv.fma(FloatVector.fromArray(F512, rhs, x1 + i), a1);
                        a2 = wv.fma(FloatVector.fromArray(F512, rhs, x2 + i), a2);
                        a3 = wv.fma(FloatVector.fromArray(F512, rhs, x3 + i), a3);
                    }
                    a0.intoArray(laneBuf, 0);
                    out[oBase + col] += sumLanes16(laneBuf);
                    a1.intoArray(laneBuf, 0);
                    out[oBase + col + 1] += sumLanes16(laneBuf);
                    a2.intoArray(laneBuf, 0);
                    out[oBase + col + 2] += sumLanes16(laneBuf);
                    a3.intoArray(laneBuf, 0);
                    out[oBase + col + 3] += sumLanes16(laneBuf);
                }
                for (; col < n; col++) {
                    int xc = col * k + xb;
                    FloatVector a0 = FloatVector.zero(F512);
                    for (int i = 0; i < 256; i += 16) {
                        a0 =
                                FloatVector.fromArray(F512, wBlk, i)
                                        .fma(FloatVector.fromArray(F512, rhs, xc + i), a0);
                    }
                    a0.intoArray(laneBuf, 0);
                    out[oBase + col] += sumLanes16(laneBuf);
                }
            }
        }
    }

    private static void dequantQ4KBlock_F512(MemorySegment seg, long off, float[] out) {
        ByteVector mask0F = ByteVector.broadcast(B128, (byte) 0x0F);
        float d = Float16.toFloat(seg.get(SHORT_LE, off));
        float dmin = Float16.toFloat(seg.get(SHORT_LE, off + 2L));
        int sc03 = seg.get(INT_LE, off + 4L);
        int sc47 = seg.get(INT_LE, off + 8L);
        int sc8b = seg.get(INT_LE, off + 12L);
        long qOff = off + 16L;
        for (int c = 0; c < 4; c++) {
            int sLo;
            int sHi;
            int mLo;
            int mHi;
            if (c == 0) {
                sLo = sc03 & 63;
                sHi = (sc03 >>> 8) & 63;
                mLo = sc47 & 63;
                mHi = (sc47 >>> 8) & 63;
            } else if (c == 1) {
                sLo = (sc03 >>> 16) & 63;
                sHi = (sc03 >>> 24) & 63;
                mLo = (sc47 >>> 16) & 63;
                mHi = (sc47 >>> 24) & 63;
            } else if (c == 2) {
                sLo = (sc8b & 15) | ((sc03 >>> 2) & 48);
                sHi = ((sc8b >>> 8) & 15) | ((sc03 >>> 10) & 48);
                mLo = ((sc8b >>> 4) & 15) | ((sc47 >>> 2) & 48);
                mHi = ((sc8b >>> 12) & 15) | ((sc47 >>> 10) & 48);
            } else {
                sLo = ((sc8b >>> 16) & 15) | ((sc03 >>> 18) & 48);
                sHi = ((sc8b >>> 24) & 15) | ((sc03 >>> 26) & 48);
                mLo = ((sc8b >>> 20) & 15) | ((sc47 >>> 18) & 48);
                mHi = ((sc8b >>> 28) & 15) | ((sc47 >>> 26) & 48);
            }
            FloatVector vdLo = FloatVector.broadcast(F512, d * sLo);
            FloatVector vmLo = FloatVector.broadcast(F512, -dmin * mLo);
            FloatVector vdHi = FloatVector.broadcast(F512, d * sHi);
            FloatVector vmHi = FloatVector.broadcast(F512, -dmin * mHi);
            long qBase = qOff + c * 32L;
            ByteVector qb0 = ByteVector.fromMemorySegment(B128, seg, qBase, LE);
            ByteVector qb1 = ByteVector.fromMemorySegment(B128, seg, qBase + 16L, LE);
            int dst = c * 64;
            ((FloatVector) qb0.and(mask0F).convertShape(VectorOperators.B2F, F512, 0))
                    .fma(vdLo, vmLo)
                    .intoArray(out, dst);
            ((FloatVector) qb1.and(mask0F).convertShape(VectorOperators.B2F, F512, 0))
                    .fma(vdLo, vmLo)
                    .intoArray(out, dst + 16);
            ((FloatVector)
                            qb0.lanewise(VectorOperators.LSHR, 4)
                                    .and(mask0F)
                                    .convertShape(VectorOperators.B2F, F512, 0))
                    .fma(vdHi, vmHi)
                    .intoArray(out, dst + 32);
            ((FloatVector)
                            qb1.lanewise(VectorOperators.LSHR, 4)
                                    .and(mask0F)
                                    .convertShape(VectorOperators.B2F, F512, 0))
                    .fma(vdHi, vmHi)
                    .intoArray(out, dst + 48);
        }
    }

    private static void dequantQ6KBlock_F512(MemorySegment seg, long off, float[] out) {
        ByteVector mask0F = ByteVector.broadcast(B128, (byte) 0x0F);
        ByteVector mask03 = ByteVector.broadcast(B128, (byte) 0x03);
        ByteVector sub32 = ByteVector.broadcast(B128, (byte) 32);
        float d = Float16.toFloat(seg.get(SHORT_LE, off + 208L));
        for (int half = 0; half < 2; half++) {
            long qlOff = off + half * 64L;
            long qhOff = off + 128L + half * 32L;
            long scOff = off + 192L + half * 8L;
            int outHalf = half * 128;
            for (int is = 0; is < 2; is++) {
                FloatVector d0 =
                        FloatVector.broadcast(F512, d * seg.get(ValueLayout.JAVA_BYTE, scOff + is));
                FloatVector d2 =
                        FloatVector.broadcast(
                                F512, d * seg.get(ValueLayout.JAVA_BYTE, scOff + is + 2));
                FloatVector d4 =
                        FloatVector.broadcast(
                                F512, d * seg.get(ValueLayout.JAVA_BYTE, scOff + is + 4));
                FloatVector d6 =
                        FloatVector.broadcast(
                                F512, d * seg.get(ValueLayout.JAVA_BYTE, scOff + is + 6));
                int lBase = is * 16;
                ByteVector ql0 = ByteVector.fromMemorySegment(B128, seg, qlOff + lBase, LE);
                ByteVector ql1 = ByteVector.fromMemorySegment(B128, seg, qlOff + lBase + 32L, LE);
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

                int idx = outHalf + lBase;
                ((FloatVector) q1b.convertShape(VectorOperators.B2F, F512, 0))
                        .mul(d0)
                        .intoArray(out, idx);
                ((FloatVector) q2b.convertShape(VectorOperators.B2F, F512, 0))
                        .mul(d2)
                        .intoArray(out, idx + 32);
                ((FloatVector) q3b.convertShape(VectorOperators.B2F, F512, 0))
                        .mul(d4)
                        .intoArray(out, idx + 64);
                ((FloatVector) q4b.convertShape(VectorOperators.B2F, F512, 0))
                        .mul(d6)
                        .intoArray(out, idx + 96);
            }
        }
    }

    // ================================================================ AVX2 (256-bit) kernels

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
                int sLo;
                int sHi;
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
                        int idx = xh + l;
                        acc =
                                ((FloatVector) q1b.convertShape(VectorOperators.B2F, F256, 0))
                                        .mul(FloatVector.fromArray(F256, x, idx))
                                        .fma(d0, acc);
                        acc =
                                ((FloatVector) q2b.convertShape(VectorOperators.B2F, F256, 0))
                                        .mul(FloatVector.fromArray(F256, x, idx + 32))
                                        .fma(d2, acc);
                        acc =
                                ((FloatVector) q3b.convertShape(VectorOperators.B2F, F256, 0))
                                        .mul(FloatVector.fromArray(F256, x, idx + 64))
                                        .fma(d4, acc);
                        acc =
                                ((FloatVector) q4b.convertShape(VectorOperators.B2F, F256, 0))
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
                int sLo;
                int sHi;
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
