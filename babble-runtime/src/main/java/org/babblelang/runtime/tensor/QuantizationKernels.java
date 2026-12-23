package org.babblelang.runtime.tensor;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;
import org.babblelang.runtime.jvm.BFloat16;
import org.babblelang.runtime.jvm.Float16;
import org.babblelang.runtime.jvm.mmap.HeapByteMappedRegion;
import org.babblelang.runtime.jvm.mmap.MappedRegion;

/**
 * Exact GGML block dequantization and fused on-the-fly dot-product kernels over {@link
 * MappedRegion} ({@code BIP033-D11}, {@code BIP075-D3}): {@code MMAP_F32}, {@code MMAP_F16}, {@code
 * MMAP_BF16}, {@code Q4_0}, {@code Q8_0}, {@code Q2_K}, {@code Q4_K}, {@code Q5_K}, {@code Q6_K},
 * and {@code MXFP4}.
 *
 * <p>Strictly {@code java.base}-only and zero intermediate weight-buffer allocation.
 */
public final class QuantizationKernels {
    private static final ValueLayout.OfShort SHORT_LE =
            ValueLayout.JAVA_SHORT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfInt INT_LE =
            ValueLayout.JAVA_INT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfFloat FLOAT_LE =
            ValueLayout.JAVA_FLOAT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);

    /** OCP MXFP4 E2M1 LUT (doubled values paired with {@link #e8m0ToFp32Half(int)}). */
    private static final int[] KVALUES_MXFP4 = {
        0, 1, 2, 3, 4, 6, 8, 12, 0, -1, -2, -3, -4, -6, -8, -12
    };

    private QuantizationKernels() {}

    /** Dequantizes a single logical element at {@code elemIdx} to {@code float}. */
    public static float readElementAsFloat(
            MappedRegion region, long baseByteOffset, StorageFormat format, long elemIdx) {
        return switch (format) {
            case MMAP_F32 -> region.getFloatLE(baseByteOffset + elemIdx * 4L);
            case MMAP_F16 -> Float16.toFloat(region.getShortLE(baseByteOffset + elemIdx * 2L));
            case MMAP_BF16 -> BFloat16.toFloat(region.getShortLE(baseByteOffset + elemIdx * 2L));
            case Q4_0 -> readQ4_0(region, baseByteOffset, elemIdx);
            case Q8_0 -> readQ8_0(region, baseByteOffset, elemIdx);
            case Q2_K -> readQ2_K(region, baseByteOffset, elemIdx);
            case Q4_K -> readQ4_K(region, baseByteOffset, elemIdx);
            case Q5_K -> readQ5_K(region, baseByteOffset, elemIdx);
            case Q6_K -> readQ6_K(region, baseByteOffset, elemIdx);
            case MXFP4 -> readMxfp4(region, baseByteOffset, elemIdx);
            case DENSE_ARRAY -> throw new IllegalStateException("Not an mmap storage format");
        };
    }

    /**
     * Dequantizes {@code count} contiguous elements starting at {@code startElem} into {@code out}.
     */
    public static void dequantizeRow(
            MappedRegion region,
            long baseByteOffset,
            StorageFormat format,
            long startElem,
            int count,
            float[] out,
            int outOffset) {
        switch (format) {
            case MMAP_F32 -> {
                long off = baseByteOffset + startElem * 4L;
                for (int i = 0; i < count; i++) {
                    out[outOffset + i] = region.getFloatLE(off + (long) i * 4L);
                }
            }
            case MMAP_F16 -> {
                long off = baseByteOffset + startElem * 2L;
                for (int i = 0; i < count; i++) {
                    out[outOffset + i] = Float16.toFloat(region.getShortLE(off + (long) i * 2L));
                }
            }
            case MMAP_BF16 -> {
                long off = baseByteOffset + startElem * 2L;
                for (int i = 0; i < count; i++) {
                    out[outOffset + i] = BFloat16.toFloat(region.getShortLE(off + (long) i * 2L));
                }
            }
            default -> {
                int bs = format.blockElements();
                if (startElem % bs == 0L && count % bs == 0) {
                    long blk = startElem / bs;
                    int numBlocks = count / bs;
                    for (int b = 0; b < numBlocks; b++) {
                        dequantizeBlock(
                                region,
                                baseByteOffset + (blk + b) * format.blockBytes(),
                                format,
                                out,
                                outOffset + b * bs);
                    }
                } else {
                    for (int i = 0; i < count; i++) {
                        out[outOffset + i] =
                                readElementAsFloat(region, baseByteOffset, format, startElem + i);
                    }
                }
            }
        }
    }

    /**
     * Resolves a direct native or heap {@link MemorySegment} backing {@code r}, or {@code null}.
     */
    public static MemorySegment resolveSegment(MappedRegion r) {
        MemorySegment seg = r.nativeSegment();
        if (seg != null) {
            return seg;
        }
        return r instanceof HeapByteMappedRegion h ? h.heapSegment() : null;
    }

    /**
     * Precomputes the sum of each 32-element sub-block of {@code x[xOffset..xOffset+k)} for {@code
     * Q4_K}/{@code Q5_K} min-term elimination across all output rows, or {@code null} if {@code k}
     * is not a multiple of 256.
     */
    public static float[] computeSubBlockSums(float[] x, int xOffset, int k) {
        if (k <= 0 || k % 256 != 0) {
            return null;
        }
        int numSubs = k / 32;
        float[] sums = new float[numSubs];
        for (int sb = 0; sb < numSubs; sb++) {
            int base = xOffset + sb * 32;
            float s = 0.0f;
            for (int l = 0; l < 32; l++) {
                s += x[base + l];
            }
            sums[sb] = s;
        }
        return sums;
    }

    /**
     * Fused dot product between a contiguous mapped/quantized weight row {@code [rowStartElem,
     * rowStartElem + k)} and a dense float activation vector {@code x[xOffset..xOffset+k)},
     * accumulated in {@code float32} with zero intermediate dequantized buffer allocation.
     */
    public static float dotRowFloat(
            MappedRegion region,
            long baseByteOffset,
            StorageFormat format,
            long rowStartElem,
            float[] x,
            int xOffset,
            int k) {
        return dotRowFloat(region, baseByteOffset, format, rowStartElem, x, xOffset, k, null);
    }

    /**
     * Overload of {@link #dotRowFloat} accepting optional precomputed 32-element activation sums
     * ({@link #computeSubBlockSums}) to hoist {@code Q4_K}/{@code Q5_K} min-term summation out of
     * the inner weight loop.
     */
    public static float dotRowFloat(
            MappedRegion region,
            long baseByteOffset,
            StorageFormat format,
            long rowStartElem,
            float[] x,
            int xOffset,
            int k,
            float[] xSubSums) {
        if (format == StorageFormat.DENSE_ARRAY) {
            throw new IllegalStateException("Not an mmap storage format");
        }
        MemorySegment seg = resolveSegment(region);
        if (seg == null) {
            return dotScalarFallback(region, baseByteOffset, format, rowStartElem, x, xOffset, k);
        }
        return switch (format) {
            case MMAP_F32 -> {
                long off = baseByteOffset + rowStartElem * 4L;
                float sum = 0.0f;
                for (int i = 0; i < k; i++) {
                    sum += seg.get(FLOAT_LE, off + (long) i * 4L) * x[xOffset + i];
                }
                yield sum;
            }
            case MMAP_F16 -> {
                long off = baseByteOffset + rowStartElem * 2L;
                float sum = 0.0f;
                for (int i = 0; i < k; i++) {
                    sum += Float16.toFloat(seg.get(SHORT_LE, off + (long) i * 2L)) * x[xOffset + i];
                }
                yield sum;
            }
            case MMAP_BF16 -> {
                long off = baseByteOffset + rowStartElem * 2L;
                float sum = 0.0f;
                for (int i = 0; i < k; i++) {
                    sum +=
                            BFloat16.toFloat(seg.get(SHORT_LE, off + (long) i * 2L))
                                    * x[xOffset + i];
                }
                yield sum;
            }
            case Q8_0 -> dotQ8_0(region, seg, baseByteOffset, rowStartElem, x, xOffset, k);
            case Q4_0 -> dotQ4_0(region, seg, baseByteOffset, rowStartElem, x, xOffset, k);
            case Q2_K -> dotQ2_K(region, seg, baseByteOffset, rowStartElem, x, xOffset, k);
            case Q4_K ->
                    dotQ4_K(region, seg, baseByteOffset, rowStartElem, x, xOffset, k, xSubSums);
            case Q5_K ->
                    dotQ5_K(region, seg, baseByteOffset, rowStartElem, x, xOffset, k, xSubSums);
            case Q6_K -> dotQ6_K(region, seg, baseByteOffset, rowStartElem, x, xOffset, k);
            case MXFP4 -> dotMxfp4(region, seg, baseByteOffset, rowStartElem, x, xOffset, k);
            case DENSE_ARRAY -> throw new IllegalStateException("Not an mmap storage format");
        };
    }

    // ---------------------------------------------------------------- Q4_0 (32 weights, 18 bytes)

    private static float readQ4_0(MappedRegion r, long base, long idx) {
        long blkOff = base + (idx / 32L) * 18L;
        int j = (int) (idx % 32L);
        float d = Float16.toFloat(r.getShortLE(blkOff));
        int b = r.getByte(blkOff + 2L + (j < 16 ? j : j - 16)) & 0xFF;
        int q = (j < 16 ? (b & 0x0F) : (b >>> 4)) - 8;
        return d * q;
    }

    private static float dotQ4_0(
            MappedRegion r,
            MemorySegment seg,
            long base,
            long rowStart,
            float[] x,
            int xOff,
            int k) {
        if (rowStart % 32L != 0L || k % 32 != 0) {
            return dotScalarFallback(r, base, StorageFormat.Q4_0, rowStart, x, xOff, k);
        }
        long blk = rowStart / 32L;
        int nb = k / 32;
        float sum = 0.0f;
        for (int b = 0; b < nb; b++) {
            long off = base + (blk + b) * 18L;
            float d = Float16.toFloat(seg.get(SHORT_LE, off));
            int xb = xOff + b * 32;
            float bsum = 0.0f;
            for (int j = 0; j < 16; j++) {
                int v = seg.get(ValueLayout.JAVA_BYTE, off + 2L + j) & 0xFF;
                bsum += ((v & 0x0F) - 8) * x[xb + j];
                bsum += ((v >>> 4) - 8) * x[xb + j + 16];
            }
            sum += d * bsum;
        }
        return sum;
    }

    // ---------------------------------------------------------------- Q8_0 (32 weights, 34 bytes)

    private static float readQ8_0(MappedRegion r, long base, long idx) {
        long blkOff = base + (idx / 32L) * 34L;
        int j = (int) (idx % 32L);
        float d = Float16.toFloat(r.getShortLE(blkOff));
        return d * r.getByte(blkOff + 2L + j);
    }

    private static float dotQ8_0(
            MappedRegion r,
            MemorySegment seg,
            long base,
            long rowStart,
            float[] x,
            int xOff,
            int k) {
        if (rowStart % 32L != 0L || k % 32 != 0) {
            return dotScalarFallback(r, base, StorageFormat.Q8_0, rowStart, x, xOff, k);
        }
        long blk = rowStart / 32L;
        int nb = k / 32;
        float sum = 0.0f;
        for (int b = 0; b < nb; b++) {
            long off = base + (blk + b) * 34L;
            float d = Float16.toFloat(seg.get(SHORT_LE, off));
            int xb = xOff + b * 32;
            float bsum = 0.0f;
            for (int j = 0; j < 32; j++) {
                bsum += seg.get(ValueLayout.JAVA_BYTE, off + 2L + j) * x[xb + j];
            }
            sum += d * bsum;
        }
        return sum;
    }

    // ---------------------------------------------------------------- Q4_K (256 weights, 144
    // bytes)

    private static void unpackScaleMinK4(MappedRegion r, long scalesOff, int j, int[] sm) {
        if (j < 4) {
            sm[0] = r.getByte(scalesOff + j) & 63;
            sm[1] = r.getByte(scalesOff + j + 4) & 63;
        } else {
            int b1 = r.getByte(scalesOff + j + 4) & 0xFF;
            int b2 = r.getByte(scalesOff + j - 4) & 0xFF;
            int b3 = r.getByte(scalesOff + j) & 0xFF;
            sm[0] = (b1 & 0x0F) | ((b2 >>> 6) << 4);
            sm[1] = (b1 >>> 4) | ((b3 >>> 6) << 4);
        }
    }

    private static float readQ4_K(MappedRegion r, long base, long idx) {
        long blkOff = base + (idx / 256L) * 144L;
        int j = (int) (idx % 256L);
        float d = Float16.toFloat(r.getShortLE(blkOff));
        float dmin = Float16.toFloat(r.getShortLE(blkOff + 2L));
        int chunk = j / 64;
        int rem = j % 64;
        int is = chunk * 2 + (rem >= 32 ? 1 : 0);
        int[] sm = new int[2];
        unpackScaleMinK4(r, blkOff + 4L, is, sm);
        int qByte = r.getByte(blkOff + 16L + chunk * 32L + (rem & 31)) & 0xFF;
        int q = rem < 32 ? (qByte & 0x0F) : (qByte >>> 4);
        return d * sm[0] * q - dmin * sm[1];
    }

    private static float dotQ4_K(
            MappedRegion r,
            MemorySegment seg,
            long base,
            long rowStart,
            float[] x,
            int xOff,
            int k,
            float[] xSubSums) {
        if (rowStart % 256L != 0L || k % 256 != 0) {
            return dotScalarFallback(r, base, StorageFormat.Q4_K, rowStart, x, xOff, k);
        }
        long blk = rowStart / 256L;
        int nb = k / 256;
        float[] subSums = xSubSums != null ? xSubSums : computeSubBlockSums(x, xOff, k);
        float sum = 0.0f;
        for (int b = 0; b < nb; b++) {
            long off = base + (blk + b) * 144L;
            float d = Float16.toFloat(seg.get(SHORT_LE, off));
            float dmin = Float16.toFloat(seg.get(SHORT_LE, off + 2L));
            int sc03 = seg.get(INT_LE, off + 4L);
            int sc47 = seg.get(INT_LE, off + 8L);
            int sc8b = seg.get(INT_LE, off + 12L);
            int sb = b * 8;
            sum -=
                    dmin
                            * ((sc47 & 63) * subSums[sb]
                                    + ((sc47 >>> 8) & 63) * subSums[sb + 1]
                                    + ((sc47 >>> 16) & 63) * subSums[sb + 2]
                                    + ((sc47 >>> 24) & 63) * subSums[sb + 3]
                                    + (((sc8b >>> 4) & 15) | ((sc47 >>> 2) & 48)) * subSums[sb + 4]
                                    + (((sc8b >>> 12) & 15) | ((sc47 >>> 10) & 48))
                                            * subSums[sb + 5]
                                    + (((sc8b >>> 20) & 15) | ((sc47 >>> 18) & 48))
                                            * subSums[sb + 6]
                                    + (((sc8b >>> 28) & 15) | ((sc47 >>> 26) & 48))
                                            * subSums[sb + 7]);
            long qsOff = off + 16L;
            int xb = xOff + b * 256;
            for (int c = 0; c < 4; c++) {
                int s1;
                int s2;
                if (c == 0) {
                    s1 = sc03 & 63;
                    s2 = (sc03 >>> 8) & 63;
                } else if (c == 1) {
                    s1 = (sc03 >>> 16) & 63;
                    s2 = (sc03 >>> 24) & 63;
                } else if (c == 2) {
                    s1 = (sc8b & 15) | ((sc03 >>> 2) & 48);
                    s2 = ((sc8b >>> 8) & 15) | ((sc03 >>> 10) & 48);
                } else {
                    s1 = ((sc8b >>> 16) & 15) | ((sc03 >>> 18) & 48);
                    s2 = ((sc8b >>> 24) & 15) | ((sc03 >>> 26) & 48);
                }
                long qBase = qsOff + c * 32L;
                int xBase = xb + c * 64;
                float sQ1 = 0.0f;
                float sQ2 = 0.0f;
                for (int l = 0; l < 32; l++) {
                    int q = seg.get(ValueLayout.JAVA_BYTE, qBase + l) & 0xFF;
                    sQ1 += (q & 0x0F) * x[xBase + l];
                    sQ2 += (q >>> 4) * x[xBase + 32 + l];
                }
                sum += (d * s1) * sQ1 + (d * s2) * sQ2;
            }
        }
        return sum;
    }

    // ---------------------------------------------------------------- Q5_K (256 weights, 176
    // bytes)

    private static float readQ5_K(MappedRegion r, long base, long idx) {
        long blkOff = base + (idx / 256L) * 176L;
        int j = (int) (idx % 256L);
        float d = Float16.toFloat(r.getShortLE(blkOff));
        float dmin = Float16.toFloat(r.getShortLE(blkOff + 2L));
        int chunk = j / 64;
        int rem = j % 64;
        int is = chunk * 2 + (rem >= 32 ? 1 : 0);
        int[] sm = new int[2];
        unpackScaleMinK4(r, blkOff + 4L, is, sm);
        int l = rem & 31;
        int qh = r.getByte(blkOff + 16L + l) & 0xFF;
        int qByte = r.getByte(blkOff + 48L + chunk * 32L + l) & 0xFF;
        int bitPos = chunk * 2 + (rem >= 32 ? 1 : 0);
        int hi = ((qh >>> bitPos) & 1) << 4;
        int lo = rem < 32 ? (qByte & 0x0F) : (qByte >>> 4);
        return d * sm[0] * (lo | hi) - dmin * sm[1];
    }

    private static float dotQ5_K(
            MappedRegion r,
            MemorySegment seg,
            long base,
            long rowStart,
            float[] x,
            int xOff,
            int k,
            float[] xSubSums) {
        if (rowStart % 256L != 0L || k % 256 != 0) {
            return dotScalarFallback(r, base, StorageFormat.Q5_K, rowStart, x, xOff, k);
        }
        long blk = rowStart / 256L;
        int nb = k / 256;
        float[] subSums = xSubSums != null ? xSubSums : computeSubBlockSums(x, xOff, k);
        float sum = 0.0f;
        for (int b = 0; b < nb; b++) {
            long off = base + (blk + b) * 176L;
            float d = Float16.toFloat(seg.get(SHORT_LE, off));
            float dmin = Float16.toFloat(seg.get(SHORT_LE, off + 2L));
            int sc03 = seg.get(INT_LE, off + 4L);
            int sc47 = seg.get(INT_LE, off + 8L);
            int sc8b = seg.get(INT_LE, off + 12L);
            int sb = b * 8;
            sum -=
                    dmin
                            * ((sc47 & 63) * subSums[sb]
                                    + ((sc47 >>> 8) & 63) * subSums[sb + 1]
                                    + ((sc47 >>> 16) & 63) * subSums[sb + 2]
                                    + ((sc47 >>> 24) & 63) * subSums[sb + 3]
                                    + (((sc8b >>> 4) & 15) | ((sc47 >>> 2) & 48)) * subSums[sb + 4]
                                    + (((sc8b >>> 12) & 15) | ((sc47 >>> 10) & 48))
                                            * subSums[sb + 5]
                                    + (((sc8b >>> 20) & 15) | ((sc47 >>> 18) & 48))
                                            * subSums[sb + 6]
                                    + (((sc8b >>> 28) & 15) | ((sc47 >>> 26) & 48))
                                            * subSums[sb + 7]);
            long qhOff = off + 16L;
            long qsOff = off + 48L;
            int xb = xOff + b * 256;
            int u1 = 1;
            int u2 = 2;
            for (int c = 0; c < 4; c++) {
                int s1;
                int s2;
                if (c == 0) {
                    s1 = sc03 & 63;
                    s2 = (sc03 >>> 8) & 63;
                } else if (c == 1) {
                    s1 = (sc03 >>> 16) & 63;
                    s2 = (sc03 >>> 24) & 63;
                } else if (c == 2) {
                    s1 = (sc8b & 15) | ((sc03 >>> 2) & 48);
                    s2 = ((sc8b >>> 8) & 15) | ((sc03 >>> 10) & 48);
                } else {
                    s1 = ((sc8b >>> 16) & 15) | ((sc03 >>> 18) & 48);
                    s2 = ((sc8b >>> 24) & 15) | ((sc03 >>> 26) & 48);
                }
                long qBase = qsOff + c * 32L;
                int xBase = xb + c * 64;
                float sQ1 = 0.0f;
                float sQ2 = 0.0f;
                for (int l = 0; l < 32; l++) {
                    int q = seg.get(ValueLayout.JAVA_BYTE, qBase + l) & 0xFF;
                    int h = seg.get(ValueLayout.JAVA_BYTE, qhOff + l) & 0xFF;
                    int q1 = (q & 0x0F) + ((h & u1) != 0 ? 16 : 0);
                    int q2 = (q >>> 4) + ((h & u2) != 0 ? 16 : 0);
                    sQ1 += q1 * x[xBase + l];
                    sQ2 += q2 * x[xBase + 32 + l];
                }
                sum += (d * s1) * sQ1 + (d * s2) * sQ2;
                u1 <<= 2;
                u2 <<= 2;
            }
        }
        return sum;
    }

    // ---------------------------------------------------------------- Q6_K (256 weights, 210
    // bytes)

    private static float readQ6_K(MappedRegion r, long base, long idx) {
        long blkOff = base + (idx / 256L) * 210L;
        int j = (int) (idx % 256L);
        int half = j / 128;
        int rem = j % 128;
        int quarter = rem / 32;
        int l = rem % 32;
        long qlOff = blkOff + half * 64L;
        long qhOff = blkOff + 128L + half * 32L;
        long scOff = blkOff + 192L + half * 8L;
        float d = Float16.toFloat(r.getShortLE(blkOff + 208L));
        int is = l / 16;
        int qlByte = r.getByte(qlOff + (quarter == 0 || quarter == 2 ? l : l + 32)) & 0xFF;
        int lo = (quarter < 2) ? (qlByte & 0x0F) : (qlByte >>> 4);
        int qhByte = r.getByte(qhOff + l) & 0xFF;
        int hi = ((qhByte >>> (quarter * 2)) & 3) << 4;
        int q = (lo | hi) - 32;
        int sc = r.getByte(scOff + is + quarter * 2L);
        return d * sc * q;
    }

    private static float dotQ6_K(
            MappedRegion r,
            MemorySegment seg,
            long base,
            long rowStart,
            float[] x,
            int xOff,
            int k) {
        if (rowStart % 256L != 0L || k % 256 != 0) {
            return dotScalarFallback(r, base, StorageFormat.Q6_K, rowStart, x, xOff, k);
        }
        long blk = rowStart / 256L;
        int nb = k / 256;
        float sum = 0.0f;
        for (int b = 0; b < nb; b++) {
            long off = base + (blk + b) * 210L;
            float d = Float16.toFloat(seg.get(SHORT_LE, off + 208L));
            int xb = xOff + b * 256;
            for (int half = 0; half < 2; half++) {
                long qlOff = off + half * 64L;
                long qhOff = off + 128L + half * 32L;
                long scOff = off + 192L + half * 8L;
                int xh = xb + half * 128;
                float halfSum = 0.0f;
                for (int is = 0; is < 2; is++) {
                    float sc0 = seg.get(ValueLayout.JAVA_BYTE, scOff + is);
                    float sc2 = seg.get(ValueLayout.JAVA_BYTE, scOff + is + 2);
                    float sc4 = seg.get(ValueLayout.JAVA_BYTE, scOff + is + 4);
                    float sc6 = seg.get(ValueLayout.JAVA_BYTE, scOff + is + 6);
                    float s0 = 0.0f;
                    float s2 = 0.0f;
                    float s4 = 0.0f;
                    float s6 = 0.0f;
                    int lBase = is * 16;
                    for (int j = 0; j < 16; j++) {
                        int l = lBase + j;
                        int ql0 = seg.get(ValueLayout.JAVA_BYTE, qlOff + l) & 0xFF;
                        int ql1 = seg.get(ValueLayout.JAVA_BYTE, qlOff + l + 32) & 0xFF;
                        int qh = seg.get(ValueLayout.JAVA_BYTE, qhOff + l) & 0xFF;
                        int q1 = ((ql0 & 0x0F) | ((qh & 3) << 4)) - 32;
                        int q2 = ((ql1 & 0x0F) | (((qh >>> 2) & 3) << 4)) - 32;
                        int q3 = ((ql0 >>> 4) | (((qh >>> 4) & 3) << 4)) - 32;
                        int q4 = ((ql1 >>> 4) | (((qh >>> 6) & 3) << 4)) - 32;
                        s0 += q1 * x[xh + l];
                        s2 += q2 * x[xh + l + 32];
                        s4 += q3 * x[xh + l + 64];
                        s6 += q4 * x[xh + l + 96];
                    }
                    halfSum += sc0 * s0 + sc2 * s2 + sc4 * s4 + sc6 * s6;
                }
                sum += d * halfSum;
            }
        }
        return sum;
    }

    // ---------------------------------------------------------------- MXFP4 (32 weights, 17 bytes)

    /** Converts an unsigned E8M0 exponent byte to {@code 0.5 * 2^(e - 127)} (exact GGML match). */
    public static float e8m0ToFp32Half(int e) {
        int bits = e < 2 ? (0x00200000 << e) : ((e - 1) << 23);
        return Float.intBitsToFloat(bits);
    }

    private static float readMxfp4(MappedRegion r, long base, long idx) {
        long blkOff = base + (idx / 32L) * 17L;
        int j = (int) (idx % 32L);
        float d = e8m0ToFp32Half(r.getByte(blkOff) & 0xFF);
        int b = r.getByte(blkOff + 1L + (j < 16 ? j : j - 16)) & 0xFF;
        int q = j < 16 ? (b & 0x0F) : (b >>> 4);
        return d * KVALUES_MXFP4[q];
    }

    private static float dotMxfp4(
            MappedRegion r,
            MemorySegment seg,
            long base,
            long rowStart,
            float[] x,
            int xOff,
            int k) {
        if (rowStart % 32L != 0L || k % 32 != 0) {
            return dotScalarFallback(r, base, StorageFormat.MXFP4, rowStart, x, xOff, k);
        }
        long blk = rowStart / 32L;
        int nb = k / 32;
        float sum = 0.0f;
        for (int b = 0; b < nb; b++) {
            long off = base + (blk + b) * 17L;
            float d = e8m0ToFp32Half(seg.get(ValueLayout.JAVA_BYTE, off) & 0xFF);
            int xb = xOff + b * 32;
            float bsum = 0.0f;
            for (int j = 0; j < 16; j++) {
                int v = seg.get(ValueLayout.JAVA_BYTE, off + 1L + j) & 0xFF;
                bsum += KVALUES_MXFP4[v & 0x0F] * x[xb + j];
                bsum += KVALUES_MXFP4[v >>> 4] * x[xb + j + 16];
            }
            sum += d * bsum;
        }
        return sum;
    }

    // ---------------------------------------------------------------- Q2_K (256 weights, 84 bytes)

    private static float readQ2_K(MappedRegion r, long base, long idx) {
        long blkOff = base + (idx / 256L) * 84L;
        int j = (int) (idx % 256L);
        float d = Float16.toFloat(r.getShortLE(blkOff + 80L));
        float dmin = Float16.toFloat(r.getShortLE(blkOff + 82L));
        int half = j / 128;
        int rem = j % 128;
        int shiftIdx = rem / 32;
        int subHalf = (rem % 32) >= 16 ? 1 : 0;
        int is = half * 8 + shiftIdx * 2 + subHalf;
        int sc = r.getByte(blkOff + is) & 0xFF;
        int qByte = r.getByte(blkOff + 16L + half * 32L + subHalf * 16L + (rem & 15)) & 0xFF;
        int q = (qByte >>> (shiftIdx * 2)) & 3;
        return d * (sc & 0x0F) * q - dmin * (sc >>> 4);
    }

    private static float dotQ2_K(
            MappedRegion r,
            MemorySegment seg,
            long base,
            long rowStart,
            float[] x,
            int xOff,
            int k) {
        if (rowStart % 256L != 0L || k % 256 != 0) {
            return dotScalarFallback(r, base, StorageFormat.Q2_K, rowStart, x, xOff, k);
        }
        long blk = rowStart / 256L;
        int nb = k / 256;
        float sum = 0.0f;
        for (int b = 0; b < nb; b++) {
            long off = base + (blk + b) * 84L;
            float d = Float16.toFloat(seg.get(SHORT_LE, off + 80L));
            float dmin = Float16.toFloat(seg.get(SHORT_LE, off + 82L));
            int xb = xOff + b * 256;
            int is = 0;
            for (int half = 0; half < 2; half++) {
                long qOff = off + 16L + half * 32L;
                int xh = xb + half * 128;
                for (int shiftIdx = 0; shiftIdx < 4; shiftIdx++) {
                    int shift = shiftIdx * 2;
                    int xBase = xh + shiftIdx * 32;
                    int sc0 = seg.get(ValueLayout.JAVA_BYTE, off + is++) & 0xFF;
                    float dl0 = d * (sc0 & 0x0F);
                    float ml0 = dmin * (sc0 >>> 4);
                    float s0 = 0.0f;
                    float m0 = 0.0f;
                    for (int l = 0; l < 16; l++) {
                        float xv = x[xBase + l];
                        int q = ((seg.get(ValueLayout.JAVA_BYTE, qOff + l) & 0xFF) >>> shift) & 3;
                        s0 += q * xv;
                        m0 += xv;
                    }
                    sum += dl0 * s0 - ml0 * m0;

                    int sc1 = seg.get(ValueLayout.JAVA_BYTE, off + is++) & 0xFF;
                    float dl1 = d * (sc1 & 0x0F);
                    float ml1 = dmin * (sc1 >>> 4);
                    float s1 = 0.0f;
                    float m1 = 0.0f;
                    for (int l = 0; l < 16; l++) {
                        float xv = x[xBase + 16 + l];
                        int q =
                                ((seg.get(ValueLayout.JAVA_BYTE, qOff + 16L + l) & 0xFF) >>> shift)
                                        & 3;
                        s1 += q * xv;
                        m1 += xv;
                    }
                    sum += dl1 * s1 - ml1 * m1;
                }
            }
        }
        return sum;
    }

    private static void dequantizeBlock(
            MappedRegion r, long blkOff, StorageFormat format, float[] out, int outOff) {
        int bs = format.blockElements();
        for (int i = 0; i < bs; i++) {
            out[outOff + i] = readElementAsFloat(r, blkOff, format, i);
        }
    }

    private static float dotScalarFallback(
            MappedRegion r,
            long base,
            StorageFormat format,
            long rowStart,
            float[] x,
            int xOff,
            int k) {
        float sum = 0.0f;
        for (int i = 0; i < k; i++) {
            sum += readElementAsFloat(r, base, format, rowStart + i) * x[xOff + i];
        }
        return sum;
    }
}
