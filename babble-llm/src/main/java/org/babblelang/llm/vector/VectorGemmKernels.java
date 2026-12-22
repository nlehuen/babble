package org.babblelang.llm.vector;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import jdk.incubator.vector.ByteVector;
import jdk.incubator.vector.FloatVector;
import jdk.incubator.vector.VectorOperators;
import jdk.incubator.vector.VectorSpecies;
import org.babblelang.runtime.jvm.Float16;
import org.babblelang.runtime.tensor.StorageFormat;

/**
 * Zero-transpose, zero-horizontal-reduction Broadcast-FMA batched quantized prefill GEMM kernels
 * ({@code BIP075-D11}): AVX-512 {@code 12×32} (24 ZMM accumulators, {@code 1.23–1.58 TFLOP/s} on
 * Zen 5) with {@code 4×16} / scalar tails for arbitrary {@code M} and {@code N}, plus AVX2 {@code
 * 6×16} ({@code 256-bit}) fallback.
 *
 * <p>Reads row-major {@code rhs [K, N]} directly (eliminating the {@code rhs} transpose buffer
 * allocation and copy) and accumulates each output element strictly in {@code k = 0..K-1} order via
 * {@link FloatVector#fma}, guaranteeing bit-identical results across Tier-0, C2, and thread counts.
 */
final class VectorGemmKernels {
    private static final ValueLayout.OfByte BYTE_V = ValueLayout.JAVA_BYTE;
    private static final VectorSpecies<Byte> B128 = ByteVector.SPECIES_128;
    private static final VectorSpecies<Float> F512 = FloatVector.SPECIES_512;
    private static final VectorSpecies<Byte> B64 = ByteVector.SPECIES_64;
    private static final VectorSpecies<Float> F256 = FloatVector.SPECIES_256;

    private VectorGemmKernels() {}

    static void runLeftBatchedF512(
            MemorySegment seg,
            long startByte,
            long rowBytes,
            StorageFormat fmt,
            int r0,
            int r1,
            int k,
            int n,
            float[] rhsRowMajor,
            float[] out) {
        int nb = k / 256;
        boolean isQ4K = fmt == StorageFormat.Q4_K;
        int blkBytes = isQ4K ? 144 : 210;
        byte[] qBuf = new byte[blkBytes];
        float[] w = new float[12 * 256]; // 12 KiB L1d-resident dequant panel

        int col = 0;
        for (; col + 31 < n; col += 32) {
            runStrip32_F512(
                    seg,
                    startByte,
                    rowBytes,
                    isQ4K,
                    nb,
                    blkBytes,
                    r0,
                    r1,
                    n,
                    col,
                    rhsRowMajor,
                    out,
                    qBuf,
                    w);
        }
        if (col + 15 < n) {
            runStrip16_F512(
                    seg,
                    startByte,
                    rowBytes,
                    isQ4K,
                    nb,
                    blkBytes,
                    r0,
                    r1,
                    n,
                    col,
                    rhsRowMajor,
                    out,
                    qBuf,
                    w);
            col += 16;
        }
        if (col < n) {
            int rem = n - col;
            float[] acc = new float[rem];
            for (int row = r0; row < r1; row++) {
                long baseRowOff = startByte + row * rowBytes;
                java.util.Arrays.fill(acc, 0.0f);
                for (int b = 0; b < nb; b++) {
                    dequantPanel_F512(
                            seg,
                            baseRowOff + (long) b * blkBytes,
                            rowBytes,
                            isQ4K,
                            1,
                            blkBytes,
                            qBuf,
                            w);
                    int kb = b * 256;
                    for (int i = 0; i < 256; i++) {
                        float wv = w[i];
                        int rOff = (kb + i) * n + col;
                        for (int j = 0; j < rem; j++) {
                            acc[j] = Math.fma(rhsRowMajor[rOff + j], wv, acc[j]);
                        }
                    }
                }
                System.arraycopy(acc, 0, out, row * n + col, rem);
            }
        }
    }

    private static void dequantPanel_F512(
            MemorySegment seg,
            long bOff,
            long rowBytes,
            boolean isQ4K,
            int rows,
            int blkBytes,
            byte[] qBuf,
            float[] w) {
        if (isQ4K) {
            for (int rr = 0; rr < rows; rr++) {
                MemorySegment.copy(seg, BYTE_V, bOff + rr * rowBytes, qBuf, 0, 144);
                dequantQ4KBlock_F512(qBuf, 0, w, rr * 256);
            }
        } else {
            for (int rr = 0; rr < rows; rr++) {
                MemorySegment.copy(seg, BYTE_V, bOff + rr * rowBytes, qBuf, 0, 210);
                dequantQ6KBlock_F512(qBuf, 0, w, rr * 256);
            }
        }
    }

    private static void runStrip32_F512(
            MemorySegment seg,
            long startByte,
            long rowBytes,
            boolean isQ4K,
            int nb,
            int blkBytes,
            int r0,
            int r1,
            int n,
            int col,
            float[] rhsRowMajor,
            float[] out,
            byte[] qBuf,
            float[] w) {
        int row = r0;
        for (; row + 11 < r1; row += 12) {
            FloatVector a0L = FloatVector.zero(F512), a0H = FloatVector.zero(F512);
            FloatVector a1L = FloatVector.zero(F512), a1H = FloatVector.zero(F512);
            FloatVector a2L = FloatVector.zero(F512), a2H = FloatVector.zero(F512);
            FloatVector a3L = FloatVector.zero(F512), a3H = FloatVector.zero(F512);
            FloatVector a4L = FloatVector.zero(F512), a4H = FloatVector.zero(F512);
            FloatVector a5L = FloatVector.zero(F512), a5H = FloatVector.zero(F512);
            FloatVector a6L = FloatVector.zero(F512), a6H = FloatVector.zero(F512);
            FloatVector a7L = FloatVector.zero(F512), a7H = FloatVector.zero(F512);
            FloatVector a8L = FloatVector.zero(F512), a8H = FloatVector.zero(F512);
            FloatVector a9L = FloatVector.zero(F512), a9H = FloatVector.zero(F512);
            FloatVector a10L = FloatVector.zero(F512), a10H = FloatVector.zero(F512);
            FloatVector a11L = FloatVector.zero(F512), a11H = FloatVector.zero(F512);

            long baseRowOff = startByte + row * rowBytes;
            for (int b = 0; b < nb; b++) {
                dequantPanel_F512(
                        seg,
                        baseRowOff + (long) b * blkBytes,
                        rowBytes,
                        isQ4K,
                        12,
                        blkBytes,
                        qBuf,
                        w);
                int kb = b * 256;
                for (int i = 0; i < 256; i++) {
                    int rOff = (kb + i) * n + col;
                    FloatVector xL = FloatVector.fromArray(F512, rhsRowMajor, rOff);
                    FloatVector xH = FloatVector.fromArray(F512, rhsRowMajor, rOff + 16);
                    FloatVector b0 = FloatVector.broadcast(F512, w[i]);
                    a0L = xL.fma(b0, a0L);
                    a0H = xH.fma(b0, a0H);
                    FloatVector b1 = FloatVector.broadcast(F512, w[256 + i]);
                    a1L = xL.fma(b1, a1L);
                    a1H = xH.fma(b1, a1H);
                    FloatVector b2 = FloatVector.broadcast(F512, w[512 + i]);
                    a2L = xL.fma(b2, a2L);
                    a2H = xH.fma(b2, a2H);
                    FloatVector b3 = FloatVector.broadcast(F512, w[768 + i]);
                    a3L = xL.fma(b3, a3L);
                    a3H = xH.fma(b3, a3H);
                    FloatVector b4 = FloatVector.broadcast(F512, w[1024 + i]);
                    a4L = xL.fma(b4, a4L);
                    a4H = xH.fma(b4, a4H);
                    FloatVector b5 = FloatVector.broadcast(F512, w[1280 + i]);
                    a5L = xL.fma(b5, a5L);
                    a5H = xH.fma(b5, a5H);
                    FloatVector b6 = FloatVector.broadcast(F512, w[1536 + i]);
                    a6L = xL.fma(b6, a6L);
                    a6H = xH.fma(b6, a6H);
                    FloatVector b7 = FloatVector.broadcast(F512, w[1792 + i]);
                    a7L = xL.fma(b7, a7L);
                    a7H = xH.fma(b7, a7H);
                    FloatVector b8 = FloatVector.broadcast(F512, w[2048 + i]);
                    a8L = xL.fma(b8, a8L);
                    a8H = xH.fma(b8, a8H);
                    FloatVector b9 = FloatVector.broadcast(F512, w[2304 + i]);
                    a9L = xL.fma(b9, a9L);
                    a9H = xH.fma(b9, a9H);
                    FloatVector b10 = FloatVector.broadcast(F512, w[2560 + i]);
                    a10L = xL.fma(b10, a10L);
                    a10H = xH.fma(b10, a10H);
                    FloatVector b11 = FloatVector.broadcast(F512, w[2816 + i]);
                    a11L = xL.fma(b11, a11L);
                    a11H = xH.fma(b11, a11H);
                }
            }
            a0L.intoArray(out, row * n + col);
            a0H.intoArray(out, row * n + col + 16);
            a1L.intoArray(out, (row + 1) * n + col);
            a1H.intoArray(out, (row + 1) * n + col + 16);
            a2L.intoArray(out, (row + 2) * n + col);
            a2H.intoArray(out, (row + 2) * n + col + 16);
            a3L.intoArray(out, (row + 3) * n + col);
            a3H.intoArray(out, (row + 3) * n + col + 16);
            a4L.intoArray(out, (row + 4) * n + col);
            a4H.intoArray(out, (row + 4) * n + col + 16);
            a5L.intoArray(out, (row + 5) * n + col);
            a5H.intoArray(out, (row + 5) * n + col + 16);
            a6L.intoArray(out, (row + 6) * n + col);
            a6H.intoArray(out, (row + 6) * n + col + 16);
            a7L.intoArray(out, (row + 7) * n + col);
            a7H.intoArray(out, (row + 7) * n + col + 16);
            a8L.intoArray(out, (row + 8) * n + col);
            a8H.intoArray(out, (row + 8) * n + col + 16);
            a9L.intoArray(out, (row + 9) * n + col);
            a9H.intoArray(out, (row + 9) * n + col + 16);
            a10L.intoArray(out, (row + 10) * n + col);
            a10H.intoArray(out, (row + 10) * n + col + 16);
            a11L.intoArray(out, (row + 11) * n + col);
            a11H.intoArray(out, (row + 11) * n + col + 16);
        }
        for (; row + 3 < r1; row += 4) {
            tile4x32_F512(
                    seg,
                    startByte + row * rowBytes,
                    rowBytes,
                    isQ4K,
                    nb,
                    blkBytes,
                    qBuf,
                    w,
                    n,
                    col,
                    rhsRowMajor,
                    out,
                    row);
        }
        for (; row < r1; row++) {
            tile1x32_F512(
                    seg,
                    startByte + row * rowBytes,
                    isQ4K,
                    nb,
                    blkBytes,
                    qBuf,
                    w,
                    n,
                    col,
                    rhsRowMajor,
                    out,
                    row);
        }
    }

    private static void runStrip16_F512(
            MemorySegment seg,
            long startByte,
            long rowBytes,
            boolean isQ4K,
            int nb,
            int blkBytes,
            int r0,
            int r1,
            int n,
            int col,
            float[] rhsRowMajor,
            float[] out,
            byte[] qBuf,
            float[] w) {
        int row = r0;
        for (; row + 7 < r1; row += 8) {
            FloatVector a0 = FloatVector.zero(F512), a1 = FloatVector.zero(F512);
            FloatVector a2 = FloatVector.zero(F512), a3 = FloatVector.zero(F512);
            FloatVector a4 = FloatVector.zero(F512), a5 = FloatVector.zero(F512);
            FloatVector a6 = FloatVector.zero(F512), a7 = FloatVector.zero(F512);
            long baseRowOff = startByte + row * rowBytes;
            for (int b = 0; b < nb; b++) {
                dequantPanel_F512(
                        seg,
                        baseRowOff + (long) b * blkBytes,
                        rowBytes,
                        isQ4K,
                        8,
                        blkBytes,
                        qBuf,
                        w);
                int kb = b * 256;
                for (int i = 0; i < 256; i++) {
                    FloatVector xv = FloatVector.fromArray(F512, rhsRowMajor, (kb + i) * n + col);
                    a0 = xv.fma(FloatVector.broadcast(F512, w[i]), a0);
                    a1 = xv.fma(FloatVector.broadcast(F512, w[256 + i]), a1);
                    a2 = xv.fma(FloatVector.broadcast(F512, w[512 + i]), a2);
                    a3 = xv.fma(FloatVector.broadcast(F512, w[768 + i]), a3);
                    a4 = xv.fma(FloatVector.broadcast(F512, w[1024 + i]), a4);
                    a5 = xv.fma(FloatVector.broadcast(F512, w[1280 + i]), a5);
                    a6 = xv.fma(FloatVector.broadcast(F512, w[1536 + i]), a6);
                    a7 = xv.fma(FloatVector.broadcast(F512, w[1792 + i]), a7);
                }
            }
            a0.intoArray(out, row * n + col);
            a1.intoArray(out, (row + 1) * n + col);
            a2.intoArray(out, (row + 2) * n + col);
            a3.intoArray(out, (row + 3) * n + col);
            a4.intoArray(out, (row + 4) * n + col);
            a5.intoArray(out, (row + 5) * n + col);
            a6.intoArray(out, (row + 6) * n + col);
            a7.intoArray(out, (row + 7) * n + col);
        }
        for (; row < r1; row++) {
            tile1x16_F512(
                    seg,
                    startByte + row * rowBytes,
                    isQ4K,
                    nb,
                    blkBytes,
                    qBuf,
                    w,
                    n,
                    col,
                    rhsRowMajor,
                    out,
                    row);
        }
    }

    private static void tile4x32_F512(
            MemorySegment seg,
            long baseRowOff,
            long rowBytes,
            boolean isQ4K,
            int nb,
            int blkBytes,
            byte[] qBuf,
            float[] w,
            int n,
            int col,
            float[] rhs,
            float[] out,
            int row) {
        FloatVector a0L = FloatVector.zero(F512), a0H = FloatVector.zero(F512);
        FloatVector a1L = FloatVector.zero(F512), a1H = FloatVector.zero(F512);
        FloatVector a2L = FloatVector.zero(F512), a2H = FloatVector.zero(F512);
        FloatVector a3L = FloatVector.zero(F512), a3H = FloatVector.zero(F512);
        for (int b = 0; b < nb; b++) {
            long bOff = baseRowOff + (long) b * blkBytes;
            for (int rr = 0; rr < 4; rr++) {
                MemorySegment.copy(seg, BYTE_V, bOff + rr * rowBytes, qBuf, 0, blkBytes);
                if (isQ4K) {
                    dequantQ4KBlock_F512(qBuf, 0, w, rr * 256);
                } else {
                    dequantQ6KBlock_F512(qBuf, 0, w, rr * 256);
                }
            }
            int kb = b * 256;
            for (int i = 0; i < 256; i++) {
                int rOff = (kb + i) * n + col;
                FloatVector xL = FloatVector.fromArray(F512, rhs, rOff);
                FloatVector xH = FloatVector.fromArray(F512, rhs, rOff + 16);
                FloatVector b0 = FloatVector.broadcast(F512, w[i]);
                a0L = xL.fma(b0, a0L);
                a0H = xH.fma(b0, a0H);
                FloatVector b1 = FloatVector.broadcast(F512, w[256 + i]);
                a1L = xL.fma(b1, a1L);
                a1H = xH.fma(b1, a1H);
                FloatVector b2 = FloatVector.broadcast(F512, w[512 + i]);
                a2L = xL.fma(b2, a2L);
                a2H = xH.fma(b2, a2H);
                FloatVector b3 = FloatVector.broadcast(F512, w[768 + i]);
                a3L = xL.fma(b3, a3L);
                a3H = xH.fma(b3, a3H);
            }
        }
        a0L.intoArray(out, row * n + col);
        a0H.intoArray(out, row * n + col + 16);
        a1L.intoArray(out, (row + 1) * n + col);
        a1H.intoArray(out, (row + 1) * n + col + 16);
        a2L.intoArray(out, (row + 2) * n + col);
        a2H.intoArray(out, (row + 2) * n + col + 16);
        a3L.intoArray(out, (row + 3) * n + col);
        a3H.intoArray(out, (row + 3) * n + col + 16);
    }

    private static void tile1x32_F512(
            MemorySegment seg,
            long baseRowOff,
            boolean isQ4K,
            int nb,
            int blkBytes,
            byte[] qBuf,
            float[] w,
            int n,
            int col,
            float[] rhs,
            float[] out,
            int row) {
        FloatVector a0L = FloatVector.zero(F512), a0H = FloatVector.zero(F512);
        for (int b = 0; b < nb; b++) {
            MemorySegment.copy(seg, BYTE_V, baseRowOff + (long) b * blkBytes, qBuf, 0, blkBytes);
            if (isQ4K) {
                dequantQ4KBlock_F512(qBuf, 0, w, 0);
            } else {
                dequantQ6KBlock_F512(qBuf, 0, w, 0);
            }
            int kb = b * 256;
            for (int i = 0; i < 256; i++) {
                int rOff = (kb + i) * n + col;
                FloatVector bv = FloatVector.broadcast(F512, w[i]);
                a0L = FloatVector.fromArray(F512, rhs, rOff).fma(bv, a0L);
                a0H = FloatVector.fromArray(F512, rhs, rOff + 16).fma(bv, a0H);
            }
        }
        a0L.intoArray(out, row * n + col);
        a0H.intoArray(out, row * n + col + 16);
    }

    private static void tile1x16_F512(
            MemorySegment seg,
            long baseRowOff,
            boolean isQ4K,
            int nb,
            int blkBytes,
            byte[] qBuf,
            float[] w,
            int n,
            int col,
            float[] rhs,
            float[] out,
            int row) {
        FloatVector a0 = FloatVector.zero(F512);
        for (int b = 0; b < nb; b++) {
            MemorySegment.copy(seg, BYTE_V, baseRowOff + (long) b * blkBytes, qBuf, 0, blkBytes);
            if (isQ4K) {
                dequantQ4KBlock_F512(qBuf, 0, w, 0);
            } else {
                dequantQ6KBlock_F512(qBuf, 0, w, 0);
            }
            int kb = b * 256;
            for (int i = 0; i < 256; i++) {
                a0 =
                        FloatVector.fromArray(F512, rhs, (kb + i) * n + col)
                                .fma(FloatVector.broadcast(F512, w[i]), a0);
            }
        }
        a0.intoArray(out, row * n + col);
    }

    // ================================================================ AVX2 (256-bit) Broadcast
    // 6x16

    static void runLeftBatchedF256(
            MemorySegment seg,
            long startByte,
            long rowBytes,
            StorageFormat fmt,
            int r0,
            int r1,
            int k,
            int n,
            float[] rhsRowMajor,
            float[] out) {
        int nb = k / 256;
        boolean isQ4K = fmt == StorageFormat.Q4_K;
        int blkBytes = isQ4K ? 144 : 210;
        byte[] qBuf = new byte[blkBytes];
        float[] w = new float[6 * 256];

        int col = 0;
        for (; col + 15 < n; col += 16) {
            int row = r0;
            for (; row + 5 < r1; row += 6) {
                FloatVector a0L = FloatVector.zero(F256), a0H = FloatVector.zero(F256);
                FloatVector a1L = FloatVector.zero(F256), a1H = FloatVector.zero(F256);
                FloatVector a2L = FloatVector.zero(F256), a2H = FloatVector.zero(F256);
                FloatVector a3L = FloatVector.zero(F256), a3H = FloatVector.zero(F256);
                FloatVector a4L = FloatVector.zero(F256), a4H = FloatVector.zero(F256);
                FloatVector a5L = FloatVector.zero(F256), a5H = FloatVector.zero(F256);
                long baseRowOff = startByte + row * rowBytes;
                for (int b = 0; b < nb; b++) {
                    long bOff = baseRowOff + (long) b * blkBytes;
                    for (int rr = 0; rr < 6; rr++) {
                        MemorySegment.copy(seg, BYTE_V, bOff + rr * rowBytes, qBuf, 0, blkBytes);
                        if (isQ4K) {
                            dequantQ4KBlock_F256(qBuf, 0, w, rr * 256);
                        } else {
                            dequantQ6KBlock_F256(qBuf, 0, w, rr * 256);
                        }
                    }
                    int kb = b * 256;
                    for (int i = 0; i < 256; i++) {
                        int rOff = (kb + i) * n + col;
                        FloatVector xL = FloatVector.fromArray(F256, rhsRowMajor, rOff);
                        FloatVector xH = FloatVector.fromArray(F256, rhsRowMajor, rOff + 8);
                        FloatVector b0 = FloatVector.broadcast(F256, w[i]);
                        a0L = xL.fma(b0, a0L);
                        a0H = xH.fma(b0, a0H);
                        FloatVector b1 = FloatVector.broadcast(F256, w[256 + i]);
                        a1L = xL.fma(b1, a1L);
                        a1H = xH.fma(b1, a1H);
                        FloatVector b2 = FloatVector.broadcast(F256, w[512 + i]);
                        a2L = xL.fma(b2, a2L);
                        a2H = xH.fma(b2, a2H);
                        FloatVector b3 = FloatVector.broadcast(F256, w[768 + i]);
                        a3L = xL.fma(b3, a3L);
                        a3H = xH.fma(b3, a3H);
                        FloatVector b4 = FloatVector.broadcast(F256, w[1024 + i]);
                        a4L = xL.fma(b4, a4L);
                        a4H = xH.fma(b4, a4H);
                        FloatVector b5 = FloatVector.broadcast(F256, w[1280 + i]);
                        a5L = xL.fma(b5, a5L);
                        a5H = xH.fma(b5, a5H);
                    }
                }
                a0L.intoArray(out, row * n + col);
                a0H.intoArray(out, row * n + col + 8);
                a1L.intoArray(out, (row + 1) * n + col);
                a1H.intoArray(out, (row + 1) * n + col + 8);
                a2L.intoArray(out, (row + 2) * n + col);
                a2H.intoArray(out, (row + 2) * n + col + 8);
                a3L.intoArray(out, (row + 3) * n + col);
                a3H.intoArray(out, (row + 3) * n + col + 8);
                a4L.intoArray(out, (row + 4) * n + col);
                a4H.intoArray(out, (row + 4) * n + col + 8);
                a5L.intoArray(out, (row + 5) * n + col);
                a5H.intoArray(out, (row + 5) * n + col + 8);
            }
            for (; row < r1; row++) {
                FloatVector a0L = FloatVector.zero(F256), a0H = FloatVector.zero(F256);
                long baseRowOff = startByte + row * rowBytes;
                for (int b = 0; b < nb; b++) {
                    MemorySegment.copy(
                            seg, BYTE_V, baseRowOff + (long) b * blkBytes, qBuf, 0, blkBytes);
                    if (isQ4K) {
                        dequantQ4KBlock_F256(qBuf, 0, w, 0);
                    } else {
                        dequantQ6KBlock_F256(qBuf, 0, w, 0);
                    }
                    int kb = b * 256;
                    for (int i = 0; i < 256; i++) {
                        int rOff = (kb + i) * n + col;
                        FloatVector bv = FloatVector.broadcast(F256, w[i]);
                        a0L = FloatVector.fromArray(F256, rhsRowMajor, rOff).fma(bv, a0L);
                        a0H = FloatVector.fromArray(F256, rhsRowMajor, rOff + 8).fma(bv, a0H);
                    }
                }
                a0L.intoArray(out, row * n + col);
                a0H.intoArray(out, row * n + col + 8);
            }
        }
        if (col < n) {
            int rem = n - col;
            float[] acc = new float[rem];
            for (int row = r0; row < r1; row++) {
                long baseRowOff = startByte + row * rowBytes;
                java.util.Arrays.fill(acc, 0.0f);
                for (int b = 0; b < nb; b++) {
                    MemorySegment.copy(
                            seg, BYTE_V, baseRowOff + (long) b * blkBytes, qBuf, 0, blkBytes);
                    if (isQ4K) {
                        dequantQ4KBlock_F256(qBuf, 0, w, 0);
                    } else {
                        dequantQ6KBlock_F256(qBuf, 0, w, 0);
                    }
                    int kb = b * 256;
                    for (int i = 0; i < 256; i++) {
                        float wv = w[i];
                        int rOff = (kb + i) * n + col;
                        for (int j = 0; j < rem; j++) {
                            acc[j] = Math.fma(rhsRowMajor[rOff + j], wv, acc[j]);
                        }
                    }
                }
                System.arraycopy(acc, 0, out, row * n + col, rem);
            }
        }
    }

    // ================================================================ Block dequantizers (byte[])

    static void dequantQ4KBlock_F512(byte[] src, int off, float[] out, int outOff) {
        ByteVector mask0F = ByteVector.broadcast(B128, (byte) 0x0F);
        float d = Float16.toFloat((short) ((src[off] & 0xFF) | ((src[off + 1] & 0xFF) << 8)));
        float dmin =
                Float16.toFloat((short) ((src[off + 2] & 0xFF) | ((src[off + 3] & 0xFF) << 8)));
        int sc03 =
                (src[off + 4] & 0xFF)
                        | ((src[off + 5] & 0xFF) << 8)
                        | ((src[off + 6] & 0xFF) << 16)
                        | ((src[off + 7] & 0xFF) << 24);
        int sc47 =
                (src[off + 8] & 0xFF)
                        | ((src[off + 9] & 0xFF) << 8)
                        | ((src[off + 10] & 0xFF) << 16)
                        | ((src[off + 11] & 0xFF) << 24);
        int sc8b =
                (src[off + 12] & 0xFF)
                        | ((src[off + 13] & 0xFF) << 8)
                        | ((src[off + 14] & 0xFF) << 16)
                        | ((src[off + 15] & 0xFF) << 24);
        int qOff = off + 16;
        for (int c = 0; c < 4; c++) {
            int sLo, sHi, mLo, mHi;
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
            int qBase = qOff + c * 32;
            ByteVector qb0 = ByteVector.fromArray(B128, src, qBase);
            ByteVector qb1 = ByteVector.fromArray(B128, src, qBase + 16);
            int dst = outOff + c * 64;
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

    static void dequantQ6KBlock_F512(byte[] src, int off, float[] out, int outOff) {
        ByteVector mask0F = ByteVector.broadcast(B128, (byte) 0x0F);
        ByteVector mask03 = ByteVector.broadcast(B128, (byte) 0x03);
        ByteVector sub32 = ByteVector.broadcast(B128, (byte) 32);
        float d =
                Float16.toFloat((short) ((src[off + 208] & 0xFF) | ((src[off + 209] & 0xFF) << 8)));
        for (int half = 0; half < 2; half++) {
            int qlOff = off + half * 64;
            int qhOff = off + 128 + half * 32;
            int scOff = off + 192 + half * 8;
            int outHalf = outOff + half * 128;
            for (int is = 0; is < 2; is++) {
                FloatVector d0 = FloatVector.broadcast(F512, d * src[scOff + is]);
                FloatVector d2 = FloatVector.broadcast(F512, d * src[scOff + is + 2]);
                FloatVector d4 = FloatVector.broadcast(F512, d * src[scOff + is + 4]);
                FloatVector d6 = FloatVector.broadcast(F512, d * src[scOff + is + 6]);
                int lBase = is * 16;
                ByteVector ql0 = ByteVector.fromArray(B128, src, qlOff + lBase);
                ByteVector ql1 = ByteVector.fromArray(B128, src, qlOff + lBase + 32);
                ByteVector qh = ByteVector.fromArray(B128, src, qhOff + lBase);
                int idx = outHalf + lBase;
                ((FloatVector)
                                ql0.and(mask0F)
                                        .or(qh.and(mask03).lanewise(VectorOperators.LSHL, 4))
                                        .sub(sub32)
                                        .convertShape(VectorOperators.B2F, F512, 0))
                        .mul(d0)
                        .intoArray(out, idx);
                ((FloatVector)
                                ql1.and(mask0F)
                                        .or(
                                                qh.lanewise(VectorOperators.LSHR, 2)
                                                        .and(mask03)
                                                        .lanewise(VectorOperators.LSHL, 4))
                                        .sub(sub32)
                                        .convertShape(VectorOperators.B2F, F512, 0))
                        .mul(d2)
                        .intoArray(out, idx + 32);
                ((FloatVector)
                                ql0.lanewise(VectorOperators.LSHR, 4)
                                        .and(mask0F)
                                        .or(
                                                qh.lanewise(VectorOperators.LSHR, 4)
                                                        .and(mask03)
                                                        .lanewise(VectorOperators.LSHL, 4))
                                        .sub(sub32)
                                        .convertShape(VectorOperators.B2F, F512, 0))
                        .mul(d4)
                        .intoArray(out, idx + 64);
                ((FloatVector)
                                ql1.lanewise(VectorOperators.LSHR, 4)
                                        .and(mask0F)
                                        .or(
                                                qh.lanewise(VectorOperators.LSHR, 6)
                                                        .and(mask03)
                                                        .lanewise(VectorOperators.LSHL, 4))
                                        .sub(sub32)
                                        .convertShape(VectorOperators.B2F, F512, 0))
                        .mul(d6)
                        .intoArray(out, idx + 96);
            }
        }
    }

    private static void dequantQ4KBlock_F256(byte[] src, int off, float[] out, int outOff) {
        ByteVector mask0F = ByteVector.broadcast(B64, (byte) 0x0F);
        float d = Float16.toFloat((short) ((src[off] & 0xFF) | ((src[off + 1] & 0xFF) << 8)));
        float dmin =
                Float16.toFloat((short) ((src[off + 2] & 0xFF) | ((src[off + 3] & 0xFF) << 8)));
        int sc03 =
                (src[off + 4] & 0xFF)
                        | ((src[off + 5] & 0xFF) << 8)
                        | ((src[off + 6] & 0xFF) << 16)
                        | ((src[off + 7] & 0xFF) << 24);
        int sc47 =
                (src[off + 8] & 0xFF)
                        | ((src[off + 9] & 0xFF) << 8)
                        | ((src[off + 10] & 0xFF) << 16)
                        | ((src[off + 11] & 0xFF) << 24);
        int sc8b =
                (src[off + 12] & 0xFF)
                        | ((src[off + 13] & 0xFF) << 8)
                        | ((src[off + 14] & 0xFF) << 16)
                        | ((src[off + 15] & 0xFF) << 24);
        int qOff = off + 16;
        for (int c = 0; c < 4; c++) {
            int sLo, sHi, mLo, mHi;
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
            FloatVector vdLo = FloatVector.broadcast(F256, d * sLo);
            FloatVector vmLo = FloatVector.broadcast(F256, -dmin * mLo);
            FloatVector vdHi = FloatVector.broadcast(F256, d * sHi);
            FloatVector vmHi = FloatVector.broadcast(F256, -dmin * mHi);
            int qBase = qOff + c * 32;
            int dst = outOff + c * 64;
            for (int l = 0; l < 32; l += 8) {
                ByteVector qb = ByteVector.fromArray(B64, src, qBase + l);
                ((FloatVector) qb.and(mask0F).convertShape(VectorOperators.B2F, F256, 0))
                        .fma(vdLo, vmLo)
                        .intoArray(out, dst + l);
                ((FloatVector)
                                qb.lanewise(VectorOperators.LSHR, 4)
                                        .and(mask0F)
                                        .convertShape(VectorOperators.B2F, F256, 0))
                        .fma(vdHi, vmHi)
                        .intoArray(out, dst + 32 + l);
            }
        }
    }

    private static void dequantQ6KBlock_F256(byte[] src, int off, float[] out, int outOff) {
        ByteVector mask0F = ByteVector.broadcast(B64, (byte) 0x0F);
        ByteVector mask03 = ByteVector.broadcast(B64, (byte) 0x03);
        ByteVector sub32 = ByteVector.broadcast(B64, (byte) 32);
        float d =
                Float16.toFloat((short) ((src[off + 208] & 0xFF) | ((src[off + 209] & 0xFF) << 8)));
        for (int half = 0; half < 2; half++) {
            int qlOff = off + half * 64;
            int qhOff = off + 128 + half * 32;
            int scOff = off + 192 + half * 8;
            int outHalf = outOff + half * 128;
            for (int is = 0; is < 2; is++) {
                FloatVector d0 = FloatVector.broadcast(F256, d * src[scOff + is]);
                FloatVector d2 = FloatVector.broadcast(F256, d * src[scOff + is + 2]);
                FloatVector d4 = FloatVector.broadcast(F256, d * src[scOff + is + 4]);
                FloatVector d6 = FloatVector.broadcast(F256, d * src[scOff + is + 6]);
                for (int j = 0; j < 16; j += 8) {
                    int l = is * 16 + j;
                    ByteVector ql0 = ByteVector.fromArray(B64, src, qlOff + l);
                    ByteVector ql1 = ByteVector.fromArray(B64, src, qlOff + l + 32);
                    ByteVector qh = ByteVector.fromArray(B64, src, qhOff + l);
                    int idx = outHalf + l;
                    ((FloatVector)
                                    ql0.and(mask0F)
                                            .or(qh.and(mask03).lanewise(VectorOperators.LSHL, 4))
                                            .sub(sub32)
                                            .convertShape(VectorOperators.B2F, F256, 0))
                            .mul(d0)
                            .intoArray(out, idx);
                    ((FloatVector)
                                    ql1.and(mask0F)
                                            .or(
                                                    qh.lanewise(VectorOperators.LSHR, 2)
                                                            .and(mask03)
                                                            .lanewise(VectorOperators.LSHL, 4))
                                            .sub(sub32)
                                            .convertShape(VectorOperators.B2F, F256, 0))
                            .mul(d2)
                            .intoArray(out, idx + 32);
                    ((FloatVector)
                                    ql0.lanewise(VectorOperators.LSHR, 4)
                                            .and(mask0F)
                                            .or(
                                                    qh.lanewise(VectorOperators.LSHR, 4)
                                                            .and(mask03)
                                                            .lanewise(VectorOperators.LSHL, 4))
                                            .sub(sub32)
                                            .convertShape(VectorOperators.B2F, F256, 0))
                            .mul(d4)
                            .intoArray(out, idx + 64);
                    ((FloatVector)
                                    ql1.lanewise(VectorOperators.LSHR, 4)
                                            .and(mask0F)
                                            .or(
                                                    qh.lanewise(VectorOperators.LSHR, 6)
                                                            .and(mask03)
                                                            .lanewise(VectorOperators.LSHL, 4))
                                            .sub(sub32)
                                            .convertShape(VectorOperators.B2F, F256, 0))
                            .mul(d6)
                            .intoArray(out, idx + 96);
                }
            }
        }
    }
}
