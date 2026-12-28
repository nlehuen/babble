package org.babblelang.gpu.wgpu;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import org.babblelang.gpu.wgsl.WgslAttentionAndSubgroupShaders;
import org.babblelang.gpu.wgsl.WgslKernelId;
import org.babblelang.gpu.wgsl.WgslQuantizedShaders;
import org.babblelang.runtime.tensor.DType;
import org.babblelang.runtime.tensor.StorageFormat;
import org.babblelang.runtime.tensor.Tensor;
import org.babblelang.runtime.tensor.TensorShapeException;
import org.babblelang.runtime.tensor.TensorStorage;

/**
 * Zero-repack GGML quantized and half-precision mmap WGSL dispatcher for {@link WgpuTensorBackend}
 * ({@code BIP092-D9}, {@code BIP092-I5}), backed by {@link GpuWeightCache} zero-copy {@code
 * FfmMappedRegion} uploads.
 */
final class WgpuQuantOps {

    private final WgpuTensorBackend b;

    WgpuQuantOps(WgpuTensorBackend backend) {
        this.b = backend;
    }

    static int wgslFormatCode(StorageFormat fmt) {
        return switch (fmt) {
            case MMAP_F16 -> WgslQuantizedShaders.FMT_F16;
            case MMAP_BF16 -> WgslQuantizedShaders.FMT_BF16;
            case Q4_0 -> WgslQuantizedShaders.FMT_Q4_0;
            case Q8_0 -> WgslQuantizedShaders.FMT_Q8_0;
            case Q2_K -> WgslQuantizedShaders.FMT_Q2_K;
            case Q4_K -> WgslQuantizedShaders.FMT_Q4_K;
            case Q5_K -> WgslQuantizedShaders.FMT_Q5_K;
            case Q6_K -> WgslQuantizedShaders.FMT_Q6_K;
            case MXFP4 -> WgslQuantizedShaders.FMT_MXFP4;
            default -> -1;
        };
    }

    GpuBufferPool.WgpuBufferHandle tryDequantizeToHandle(Tensor t) {
        TensorStorage st = t.storage();
        StorageFormat fmt = st.format();
        int fmtCode = wgslFormatCode(fmt);
        long size = t.size();
        if (fmtCode < 0
                || t.dtype() != DType.FLOAT
                || !t.isContiguous()
                || size > Integer.MAX_VALUE) {
            return null;
        }
        int count = (int) size;
        long elemOff = t.offset();
        int blkElems = fmt.blockElements();
        // Fast sub-row path: when slicing a tiny block-aligned window (e.g. a single embedding row)
        // out of a multi-megabyte uncached GGUF table, upload only the needed blocks rather than
        // transferring hundreds of megabytes over PCIe for one row lookup.
        if (count > 0
                && (elemOff % blkElems) == 0L
                && (count % blkElems) == 0
                && st.mapped() != null
                && st.mappedByteLength() > (4L << 20)
                && fmt.byteSizeForElements(count) <= (256L << 10)
                && !b.weightCache.isCached(st)) {
            long sliceOff = st.mappedByteOffset() + fmt.byteSizeForElements(elemOff);
            long sliceLen = fmt.byteSizeForElements(count);
            long alignedLen = WgpuContext.align4(sliceLen);
            GpuBufferPool.WgpuBufferHandle tmpIn = b.pool.allocateHandle(alignedLen, false);
            try {
                MemorySegment nat = st.mapped().nativeSegment();
                if (nat != null && (sliceLen & 3L) == 0L) {
                    b.ctx.writeBuffer(tmpIn.buffer(), 0L, nat.asSlice(sliceOff, sliceLen));
                } else {
                    byte[] raw = new byte[(int) alignedLen];
                    st.mapped().getBytes(sliceOff, raw, 0, (int) sliceLen);
                    try (Arena arena = Arena.ofConfined()) {
                        MemorySegment seg = arena.allocate(alignedLen, 4L);
                        MemorySegment.copy(raw, 0, seg, ValueLayout.JAVA_BYTE, 0L, raw.length);
                        b.ctx.writeBuffer(tmpIn.buffer(), 0L, seg);
                    }
                }
                GpuBufferPool.WgpuBufferHandle outH =
                        b.pool.allocateHandle(Math.max(4L, (long) count * 4L), false);
                try (Arena arena = Arena.ofConfined()) {
                    MemorySegment uni = arena.allocate(32L, 8L);
                    uni.fill((byte) 0);
                    uni.set(ValueLayout.JAVA_INT, 0L, count);
                    uni.set(ValueLayout.JAVA_INT, 4L, WgpuTensorBackend.WG_STRIDE_1D);
                    uni.set(ValueLayout.JAVA_INT, 8L, fmtCode);
                    WgpuContext.BindingSlice[] binds = {
                        new WgpuContext.BindingSlice(tmpIn.buffer(), 0L, tmpIn.bucketBytes()),
                        new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes())
                    };
                    b.dispatch1D(b.pipelineFor(WgslKernelId.QUANT_DEQUANT_F32), uni, binds, count);
                }
                return outH;
            } finally {
                tmpIn.donateToPool();
            }
        }

        GpuWeightCache.CachedWeight cw = b.weightCache.getOrUpload(st);
        if (cw == null) {
            return null;
        }
        long rawOff = cw.rawByteOffset();
        int effStartElem;
        if (elemOff > 0L && (elemOff % blkElems) == 0L) {
            rawOff += fmt.byteSizeForElements(elemOff);
            effStartElem = 0;
        } else if (elemOff <= Integer.MAX_VALUE) {
            effStartElem = (int) elemOff;
        } else {
            return null;
        }

        GpuBufferPool.WgpuBufferHandle outH =
                b.pool.allocateHandle(Math.max(4L, (long) count * 4L), false);
        if (count == 0) {
            return outH;
        }
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment uni = arena.allocate(32L, 8L);
            uni.fill((byte) 0);
            uni.set(ValueLayout.JAVA_INT, 0L, count);
            uni.set(ValueLayout.JAVA_INT, 4L, WgpuTensorBackend.WG_STRIDE_1D);
            uni.set(ValueLayout.JAVA_INT, 8L, fmtCode);
            uni.set(ValueLayout.JAVA_INT, 12L, b.remByteOffset(rawOff));
            uni.set(ValueLayout.JAVA_INT, 16L, effStartElem);
            uni.set(ValueLayout.JAVA_INT, 20L, 0);
            WgpuContext.BindingSlice[] binds = {
                new WgpuContext.BindingSlice(cw.buffer(), rawOff, cw.allocBytes()),
                new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes())
            };
            b.dispatch1D(b.pipelineFor(WgslKernelId.QUANT_DEQUANT_F32), uni, binds, count);
        }
        return outH;
    }

    Tensor tryDequantizeTensor(Tensor t) {
        GpuBufferPool.WgpuBufferHandle h = tryDequantizeToHandle(t);
        return h != null ? b.wrapGpuTensor(DType.FLOAT, t.shape(), h) : null;
    }

    Tensor tryQuantGather(Tensor table, int axis, Tensor indices) {
        TensorStorage st = table.storage();
        int fmtCode = wgslFormatCode(st.format());
        if (fmtCode < 0
                || table.dtype() != DType.FLOAT
                || indices.dtype() != DType.INT
                || table.rank() != 2
                || !table.isContiguous()) {
            return null;
        }
        int ax = WgpuTensorBackend.normalizeAxis(axis, 2);
        if (ax != 0) {
            return null;
        }
        int[] tSh = table.shape();
        int rows = tSh[0];
        int cols = tSh[1];
        long elemOff = table.offset();
        if (rows <= 0 || cols <= 0 || (elemOff % cols) != 0L) {
            return null;
        }
        int[] iSh = indices.shape();
        long idxLen = indices.size();
        long totalOut = idxLen * cols;
        if (totalOut <= 0L || totalOut > Integer.MAX_VALUE) {
            return null;
        }

        GpuWeightCache.CachedWeight cw = b.weightCache.getOrUpload(st);
        if (cw == null) {
            return null;
        }

        boolean idxOnGpu = indices.storage().hasGpuHandle();
        if (!idxOnGpu) {
            int[] idxArr =
                    indices.isContiguous() && indices.offset() == 0L
                            ? indices.storage().intArray()
                            : (int[]) indices.toArray();
            for (int i = 0; i < (int) idxLen; i++) {
                int v = idxArr[i];
                if (v < 0 || v >= rows) {
                    throw new IndexOutOfBoundsException(
                            "gather index " + v + " out of bounds for axis size " + rows);
                }
            }
        }

        int[] outShape = new int[iSh.length + 1];
        System.arraycopy(iSh, 0, outShape, 0, iSh.length);
        outShape[iSh.length] = cols;

        long rawT = cw.rawByteOffset();
        int startRow = (int) (elemOff / cols);
        if (elemOff > 0L && (elemOff % st.format().blockElements()) == 0L) {
            rawT += st.format().byteSizeForElements(elemOff);
            startRow = 0;
        }

        WgpuTensorBackend.DeviceView vi = b.ensureContigDeviceView(indices);
        GpuBufferPool.WgpuBufferHandle outH = b.pool.allocateHandle(totalOut * 4L, false);
        GpuBufferPool.WgpuBufferHandle latch = idxOnGpu ? b.pool.allocateHandle(16L, true) : null;
        MemorySegment dummy = latch == null ? b.pool.dummyZeroBuffer() : null;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment uni = arena.allocate(32L, 8L);
            uni.set(ValueLayout.JAVA_INT, 0L, (int) totalOut);
            uni.set(ValueLayout.JAVA_INT, 4L, WgpuTensorBackend.WG_STRIDE_1D);
            uni.set(ValueLayout.JAVA_INT, 8L, rows);
            uni.set(ValueLayout.JAVA_INT, 12L, cols);
            uni.set(ValueLayout.JAVA_INT, 16L, fmtCode);
            uni.set(ValueLayout.JAVA_INT, 20L, b.remByteOffset(rawT));
            uni.set(ValueLayout.JAVA_INT, 24L, startRow);
            uni.set(ValueLayout.JAVA_INT, 28L, vi.elemOffsetInBinding());
            WgpuContext.BindingSlice[] binds = {
                new WgpuContext.BindingSlice(cw.buffer(), rawT, cw.allocBytes()),
                vi.toBindingSlice(),
                new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes()),
                latch != null
                        ? new WgpuContext.BindingSlice(latch.buffer(), 0L, latch.bucketBytes())
                        : new WgpuContext.BindingSlice(dummy, 0L, 16L)
            };
            b.dispatch1D(b.pipelineFor(WgslKernelId.QUANT_GATHER_F32), uni, binds, (int) totalOut);
        }
        vi.releaseIfTemporary();
        if (latch != null && b.pool.readAndReleaseIntLatch(latch) != 0) {
            outH.donateToPool();
            throw new IndexOutOfBoundsException("gather index out of bounds");
        }
        return b.wrapGpuTensor(DType.FLOAT, outShape, outH);
    }

    Tensor tryQuantMatmul(Tensor w, Tensor x, Tensor bias, float scale, DType accumDt) {
        WgpuTensorBackend.DeviceView vx = null;
        return tryQuantMatmulWithSharedX(w, x, vx, bias, scale, accumDt);
    }

    Tensor[] tryMatmulMulti(Tensor[] weights, Tensor x, Tensor[] biases, DType accumDt) {
        if (x.dtype() != DType.FLOAT || (accumDt != null && accumDt != DType.FLOAT)) {
            return null;
        }
        int rX = x.rank();
        if (rX != 1 && rX != 2) {
            return null;
        }
        // Check whether every weight can reside in VRAM; if any weight overflows VRAM budget,
        // execute each weight either on GPU (cached) or CPU fallback cleanly!
        WgpuTensorBackend.DeviceView sharedX = null;
        Tensor[] outs = new Tensor[weights.length];
        for (int i = 0; i < weights.length; i++) {
            Tensor wi = weights[i];
            Tensor bi = (biases != null && i < biases.length) ? biases[i] : null;
            Tensor res = null;
            if (wi.storage().format().isMmap() && wi.storage().format() != StorageFormat.MMAP_F32) {
                if (sharedX == null) {
                    sharedX = b.ensureContigDeviceView(x);
                }
                res = tryQuantMatmulWithSharedX(wi, x, sharedX, bi, 1.0f, accumDt);
            } else {
                res = bi != null ? b.matmulBias(wi, x, bi, null) : b.matmul(wi, x, accumDt);
            }
            if (res == null) {
                res = TensorBackendCpuSingleMatmul(wi, x, bi, accumDt);
            }
            outs[i] = res;
        }
        if (sharedX != null) {
            sharedX.releaseIfTemporary();
        }
        return outs;
    }

    private static Tensor TensorBackendCpuSingleMatmul(
            Tensor w, Tensor x, Tensor bias, DType accumDt) {
        Tensor y = org.babblelang.runtime.tensor.TensorBackend.cpuFallback().matmul(w, x, accumDt);
        if (bias != null) {
            y =
                    org.babblelang.runtime.tensor.TensorBackend.cpuFallback()
                            .elementwiseBinary(
                                    org.babblelang.runtime.tensor.TensorBackend.BinaryOp.ADD,
                                    y,
                                    bias,
                                    true);
        }
        return y;
    }

    private Tensor tryQuantMatmulWithSharedX(
            Tensor w,
            Tensor x,
            WgpuTensorBackend.DeviceView preUploadedX,
            Tensor bias,
            float scale,
            DType accumDt) {
        TensorStorage st = w.storage();
        StorageFormat fmt = st.format();
        int fmtCode = wgslFormatCode(fmt);
        if (fmtCode < 0
                || w.dtype() != DType.FLOAT
                || x.dtype() != DType.FLOAT
                || (accumDt != null && accumDt != DType.FLOAT)
                || w.rank() != 2
                || !w.isContiguous()) {
            return null;
        }
        int[] wSh = w.shape();
        int[] xSh = x.shape();
        int m = wSh[0];
        int k = wSh[1];
        boolean sqN = xSh.length == 1;
        if (!sqN && xSh.length != 2) {
            return null;
        }
        int kX = xSh[0];
        int n = sqN ? 1 : xSh[1];
        long elemOff = w.offset();
        if (k != kX || m <= 0 || n <= 0 || k <= 0 || (elemOff % k) != 0L) {
            return null;
        }

        int biasMode = 0;
        if (bias != null) {
            if (bias.dtype() != DType.FLOAT || bias.rank() != 1) {
                return null;
            }
            int bLen = bias.shape()[0];
            if (sqN) {
                if (bLen != m) {
                    return null;
                }
                biasMode = 2;
            } else {
                if (bLen != n) {
                    return null;
                }
                biasMode = 1;
            }
        }

        int maxWg = Math.min(65_535, b.ctx.maxWorkgroupsPerDim());
        int wgX;
        int wgY;
        WgslKernelId kid;
        if (n <= 4) {
            boolean useSub = b.ctx.hasSubgroups();
            int rowsPerWg =
                    useSub
                            ? WgslAttentionAndSubgroupShaders.SUBGROUP_GEMV_ROWS_PER_WG
                            : WgslQuantizedShaders.GEMV_ROWS_PER_WG;
            int rowGroups = (m + rowsPerWg - 1) / rowsPerWg;
            wgX = Math.min(rowGroups, maxWg);
            wgY = (rowGroups + maxWg - 1) / maxWg;
            if (wgY > maxWg) {
                return null;
            }
            kid = useSub ? WgslKernelId.QUANT_GEMV_SUBGROUP_F32 : WgslKernelId.QUANT_GEMV_F32;
        } else {
            wgX = WgpuTensorBackend.tileGrid(n);
            wgY = WgpuTensorBackend.tileGrid(m);
            if (wgX > maxWg || wgY > maxWg) {
                return null;
            }
            kid = WgslKernelId.QUANT_GEMM_F32;
        }

        GpuWeightCache.CachedWeight cw = b.weightCache.getOrUpload(st);
        if (cw == null) {
            return null;
        }

        long rawW = cw.rawByteOffset();
        int startRow = (int) (elemOff / k);
        if (elemOff > 0L && (elemOff % fmt.blockElements()) == 0L) {
            rawW += fmt.byteSizeForElements(elemOff);
            startRow = 0;
        }

        WgpuTensorBackend.DeviceView vx =
                preUploadedX != null ? preUploadedX : b.ensureContigDeviceView(x);
        WgpuTensorBackend.DeviceView vBias = biasMode != 0 ? b.ensureContigDeviceView(bias) : null;
        MemorySegment dummy = vBias == null ? b.pool.dummyZeroBuffer() : null;
        GpuBufferPool.WgpuBufferHandle outH = b.pool.allocateHandle((long) m * n * 4L, false);

        try (Arena arena = Arena.ofConfined()) {
            MemorySegment uni = arena.allocate(48L, 8L);
            uni.set(ValueLayout.JAVA_INT, 0L, m);
            uni.set(ValueLayout.JAVA_INT, 4L, n);
            uni.set(ValueLayout.JAVA_INT, 8L, k);
            uni.set(ValueLayout.JAVA_INT, 12L, fmtCode);
            uni.set(ValueLayout.JAVA_INT, 16L, b.remByteOffset(rawW));
            uni.set(ValueLayout.JAVA_INT, 20L, startRow);
            uni.set(ValueLayout.JAVA_INT, 24L, vx.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 28L, vBias != null ? vBias.elemOffsetInBinding() : 0);
            uni.set(ValueLayout.JAVA_INT, 32L, 0);
            uni.set(ValueLayout.JAVA_INT, 36L, biasMode);
            uni.set(ValueLayout.JAVA_INT, 40L, maxWg);
            uni.set(ValueLayout.JAVA_FLOAT, 44L, scale);
            WgpuContext.BindingSlice[] binds = {
                new WgpuContext.BindingSlice(cw.buffer(), rawW, cw.allocBytes()),
                vx.toBindingSlice(),
                vBias != null
                        ? vBias.toBindingSlice()
                        : new WgpuContext.BindingSlice(dummy, 0L, 16L),
                new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes())
            };
            b.ctx.dispatch(b.pipelineFor(kid), uni, binds, wgX, wgY, 1);
        }
        if (preUploadedX == null) {
            vx.releaseIfTemporary();
        }
        if (vBias != null) {
            vBias.releaseIfTemporary();
        }
        int[] outShape = sqN ? new int[] {m} : new int[] {m, n};
        return b.wrapGpuTensor(DType.FLOAT, outShape, outH);
    }

    Tensor tryQuantMatmulIndexed(Tensor w, Tensor ids, Tensor x, DType accumDt) {
        TensorStorage st = w.storage();
        int fmtCode = wgslFormatCode(st.format());
        if (fmtCode < 0
                || w.dtype() != DType.FLOAT
                || x.dtype() != DType.FLOAT
                || ids.dtype() != DType.INT
                || (accumDt != null && accumDt != DType.FLOAT)
                || w.rank() != 3
                || w.offset() != 0L
                || !w.isContiguous()) {
            return null;
        }
        int[] wSh = w.shape();
        int[] idsSh = ids.shape();
        int[] xSh = x.shape();
        if ((idsSh.length != 1 && idsSh.length != 2) || xSh.length < 1) {
            return null;
        }
        int e = wSh[0];
        int m = wSh[1];
        int k = wSh[2];
        if (xSh[0] != k || e <= 0 || m <= 0 || k <= 0) {
            return null;
        }
        int dim0 = idsSh[0];
        int dim1;
        int xMode;
        int xCols;
        int[] outShape;
        if (idsSh.length == 1) {
            dim1 = 1;
            if (xSh.length == 1) {
                xMode = 0;
                xCols = 1;
            } else if (xSh.length == 2 && xSh[1] == dim0) {
                xMode = 1;
                xCols = dim0;
            } else {
                return null;
            }
            outShape = new int[] {m, dim0};
        } else {
            dim1 = idsSh[1];
            if (xSh.length == 2 && xSh[1] == dim1) {
                xMode = 2;
                xCols = dim1;
            } else if (xSh.length == 3 && xSh[1] == dim0 && xSh[2] == dim1) {
                xMode = 1;
                xCols = dim0 * dim1;
            } else {
                return null;
            }
            outShape = new int[] {m, dim0, dim1};
        }

        int totalSlots = dim0 * dim1;
        int maxWg = Math.min(65_535, b.ctx.maxWorkgroupsPerDim());
        boolean useSub = b.ctx.hasSubgroups();
        int rowsPerWg =
                useSub
                        ? WgslAttentionAndSubgroupShaders.SUBGROUP_GEMV_ROWS_PER_WG
                        : WgslQuantizedShaders.GEMV_ROWS_PER_WG;
        int wgY = (m + rowsPerWg - 1) / rowsPerWg;
        if (totalSlots <= 0 || wgY > maxWg) {
            return null;
        }
        int wgX = Math.min(totalSlots, maxWg);
        int wgZ = (totalSlots + maxWg - 1) / maxWg;
        if (wgZ > maxWg) {
            return null;
        }

        GpuWeightCache.CachedWeight cw = b.weightCache.getOrUpload(st);
        if (cw == null) {
            return null;
        }

        boolean idsOnGpu = ids.storage().hasGpuHandle();
        if (!idsOnGpu) {
            int[] idArr =
                    ids.isContiguous() && ids.offset() == 0L
                            ? ids.storage().intArray()
                            : (int[]) ids.toArray();
            for (int i = 0; i < totalSlots; i++) {
                int eid = idArr[i];
                if (eid < 0 || eid >= e) {
                    throw new TensorShapeException(
                            "matmulIndexed expert id " + eid + " out of bounds [0, " + e + ")");
                }
            }
        }

        long rawW = cw.rawByteOffset();
        WgpuTensorBackend.DeviceView vids = b.ensureContigDeviceView(ids);
        WgpuTensorBackend.DeviceView vx = b.ensureContigDeviceView(x);
        GpuBufferPool.WgpuBufferHandle outH =
                b.pool.allocateHandle((long) m * totalSlots * 4L, false);
        GpuBufferPool.WgpuBufferHandle latch = idsOnGpu ? b.pool.allocateHandle(16L, true) : null;
        MemorySegment dummy = latch == null ? b.pool.dummyZeroBuffer() : null;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment uni = arena.allocate(48L, 8L);
            uni.set(ValueLayout.JAVA_INT, 0L, e);
            uni.set(ValueLayout.JAVA_INT, 4L, m);
            uni.set(ValueLayout.JAVA_INT, 8L, k);
            uni.set(ValueLayout.JAVA_INT, 12L, fmtCode);
            uni.set(ValueLayout.JAVA_INT, 16L, b.remByteOffset(rawW));
            uni.set(ValueLayout.JAVA_INT, 20L, vids.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 24L, vx.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 28L, dim1);
            uni.set(ValueLayout.JAVA_INT, 32L, totalSlots);
            uni.set(ValueLayout.JAVA_INT, 36L, xMode);
            uni.set(ValueLayout.JAVA_INT, 40L, xCols);
            uni.set(ValueLayout.JAVA_INT, 44L, maxWg);
            WgpuContext.BindingSlice[] binds = {
                new WgpuContext.BindingSlice(cw.buffer(), rawW, cw.allocBytes()),
                vids.toBindingSlice(),
                vx.toBindingSlice(),
                new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes()),
                latch != null
                        ? new WgpuContext.BindingSlice(latch.buffer(), 0L, latch.bucketBytes())
                        : new WgpuContext.BindingSlice(dummy, 0L, 16L)
            };
            WgslKernelId kid =
                    useSub
                            ? WgslKernelId.QUANT_MATMUL_INDEXED_SUBGROUP_F32
                            : WgslKernelId.QUANT_MATMUL_INDEXED_F32;
            b.ctx.dispatch(b.pipelineFor(kid), uni, binds, wgX, wgY, wgZ);
        }
        vids.releaseIfTemporary();
        vx.releaseIfTemporary();
        if (latch != null && b.pool.readAndReleaseIntLatch(latch) != 0) {
            outH.donateToPool();
            throw new TensorShapeException("matmulIndexed expert id out of bounds");
        }
        return b.wrapGpuTensor(DType.FLOAT, outShape, outH);
    }
}
