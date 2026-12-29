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
    final WgpuCoopGemmOps coopOps;

    WgpuQuantOps(WgpuTensorBackend backend) {
        this.b = backend;
        this.coopOps = new WgpuCoopGemmOps(backend, this);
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
        boolean oversizedPartialSlice =
                st.mappedByteLength() >= (256L << 20) && (long) count * 64L < st.elementCount();
        boolean tableFitsComfortably =
                !oversizedPartialSlice
                        && b.pool.vramUsedBytes() + st.mappedByteLength() + (512L << 20)
                                <= b.pool.vramBudgetBytes();
        if (count > 0
                && !tableFitsComfortably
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
            uni.set(ValueLayout.JAVA_INT, 12L, b.remByteOffset(rawOff, cw.allocBytes()));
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

        GpuBufferPool.WgpuBufferHandle sparse =
                tryGatherUncachedRows(table, indices, rows, cols, idxLen, totalOut);
        if (sparse != null) {
            int[] outShape = new int[iSh.length + 1];
            System.arraycopy(iSh, 0, outShape, 0, iSh.length);
            outShape[iSh.length] = cols;
            return b.wrapGpuTensor(DType.FLOAT, outShape, sparse);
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
                            : (int[]) indices.toFlatArray();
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
            uni.set(ValueLayout.JAVA_INT, 20L, b.remByteOffset(rawT, cw.allocBytes()));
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

    /**
     * Embedding lookups into a large table that is not VRAM-resident yet (e.g. prompt prefill)
     * upload only the requested block-aligned rows instead of the whole table, then dequantize them
     * on the GPU; returns {@code null} when the table is cached or the shortcut does not apply.
     * Index bounds are validated on the host exactly like the cached path.
     */
    private GpuBufferPool.WgpuBufferHandle tryGatherUncachedRows(
            Tensor table, Tensor indices, int rows, int cols, long idxLen, long totalOut) {
        TensorStorage st = table.storage();
        StorageFormat fmt = st.format();
        int blk = fmt.blockElements();
        boolean oversizedPartialGather =
                st.mappedByteLength() >= (256L << 20) && totalOut * 64L < st.elementCount();
        boolean tableFitsComfortably =
                !oversizedPartialGather
                        && b.pool.vramUsedBytes() + st.mappedByteLength() + (512L << 20)
                                <= b.pool.vramBudgetBytes();
        if (tableFitsComfortably
                || indices.storage().hasGpuHandle()
                || st.mapped() == null
                || (cols % blk) != 0
                || b.weightCache.isCached(st)) {
            return null;
        }
        long rowBytes = fmt.byteSizeForElements(cols);
        long need = rowBytes * idxLen;
        if ((rowBytes & 3L) != 0L || need * 16L > st.mappedByteLength() || need > (64L << 20)) {
            return null;
        }
        int[] idxArr =
                indices.isContiguous() && indices.offset() == 0L
                        ? indices.storage().intArray()
                        : (int[]) indices.toArray();
        long base = st.mappedByteOffset() + fmt.byteSizeForElements(table.offset());
        GpuBufferPool.WgpuBufferHandle raw = b.pool.allocateHandle(need, false);
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment host = arena.allocate(need, 8L);
            MemorySegment nat = st.mapped().nativeSegment();
            for (int i = 0; i < (int) idxLen; i++) {
                int v = idxArr[i];
                if (v < 0 || v >= rows) {
                    raw.donateToPool();
                    throw new IndexOutOfBoundsException(
                            "gather index " + v + " out of bounds for axis size " + rows);
                }
                long src = base + rowBytes * v;
                if (nat != null) {
                    MemorySegment.copy(nat, src, host, rowBytes * i, rowBytes);
                } else {
                    byte[] tmp = new byte[(int) rowBytes];
                    st.mapped().getBytes(src, tmp, 0, (int) rowBytes);
                    MemorySegment.copy(
                            tmp, 0, host, ValueLayout.JAVA_BYTE, rowBytes * i, tmp.length);
                }
            }
            b.ctx.writeBuffer(raw.buffer(), 0L, host);
            GpuBufferPool.WgpuBufferHandle outH = b.pool.allocateHandle(totalOut * 4L, false);
            MemorySegment uni = arena.allocate(32L, 8L);
            uni.fill((byte) 0);
            uni.set(ValueLayout.JAVA_INT, 0L, (int) totalOut);
            uni.set(ValueLayout.JAVA_INT, 4L, WgpuTensorBackend.WG_STRIDE_1D);
            uni.set(ValueLayout.JAVA_INT, 8L, wgslFormatCode(fmt));
            WgpuContext.BindingSlice[] binds = {
                new WgpuContext.BindingSlice(raw.buffer(), 0L, raw.bucketBytes()),
                new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes())
            };
            b.dispatch1D(b.pipelineFor(WgslKernelId.QUANT_DEQUANT_F32), uni, binds, (int) totalOut);
            return outH;
        } finally {
            raw.donateToPool();
        }
    }

    Tensor tryQuantMatmul(Tensor w, Tensor x, Tensor bias, float scale, DType accumDt) {
        WgpuTensorBackend.DeviceView vx = null;
        return tryQuantMatmulWithSharedX(w, x, vx, null, bias, scale, accumDt);
    }

    Tensor[] tryMatmulMulti(Tensor[] weights, Tensor x, Tensor[] biases, DType accumDt) {
        if (x.dtype() != DType.FLOAT || (accumDt != null && accumDt != DType.FLOAT)) {
            return null;
        }
        int rX = x.rank();
        if (rX != 1 && rX != 2) {
            return null;
        }
        Tensor[] multiFast = tryFastMultiGemvQ4K(weights, x, biases, accumDt);
        if (multiFast != null) {
            return multiFast;
        }
        if (rX == 2 && biases == null && weights.length == 2 && coopOps.coopEligibleX(x)) {
            Tensor[] prefillDual = coopOps.tryPrefillDualQ4K(weights[0], weights[1], x);
            if (prefillDual != null) {
                return prefillDual;
            }
        }
        if (rX == 2
                && biases == null
                && (weights.length == 2 || weights.length == 3)
                && coopOps.coopEligibleX(x)) {
            Tensor[] prefillMulti = coopOps.tryPrefillMultiQ4K(weights, x, accumDt);
            if (prefillMulti != null) {
                return prefillMulti;
            }
        }
        // Check whether every weight can reside in VRAM; if any weight overflows VRAM budget,
        // execute each weight either on GPU (cached) or CPU fallback cleanly!
        WgpuTensorBackend.DeviceView sharedX = null;
        WgpuCoopGemmOps.HalfX sharedHalf = null;
        boolean ownsSharedHalf = false;
        if (x.rank() == 2
                && x.isContiguous()
                && x.offset() == 0L
                && x.storage().gpuHandle() instanceof WgpuDualGemvOps.PreHalfActivationHandle phh
                && phh.isLive()) {
            sharedHalf = new WgpuCoopGemmOps.HalfX(phh.halfHandle(), phh.npad());
        }
        Tensor[] outs = new Tensor[weights.length];
        for (int i = 0; i < weights.length; i++) {
            Tensor wi = weights[i];
            Tensor bi = (biases != null && i < biases.length) ? biases[i] : null;
            Tensor res = null;
            if (wi.storage().format().isMmap() && wi.storage().format() != StorageFormat.MMAP_F32) {
                if (sharedHalf == null) {
                    if (sharedX == null) {
                        sharedX = b.ensureContigDeviceView(x);
                    }
                    if (coopOps.coopEligibleX(x)) {
                        sharedHalf = coopOps.toHalfPadded(sharedX, x.shape()[0], x.shape()[1]);
                        ownsSharedHalf = true;
                    }
                }
                res = tryQuantMatmulWithSharedX(wi, x, sharedX, sharedHalf, bi, 1.0f, accumDt);
                if (res == null && bi != null) {
                    // Bias shapes the fused epilogue cannot express (e.g. broadcast [M, B]
                    // prefill biases): keep the product on the GPU and add the bias there,
                    // matching TensorBackend's default matmulMulti(..., biases) semantics.
                    Tensor y =
                            tryQuantMatmulWithSharedX(
                                    wi, x, sharedX, sharedHalf, null, 1.0f, accumDt);
                    if (y != null) {
                        res =
                                b.elementwiseBinary(
                                        org.babblelang.runtime.tensor.TensorBackend.BinaryOp.ADD,
                                        y,
                                        bi,
                                        true);
                    }
                }
            } else {
                res = bi != null ? b.matmulBias(wi, x, bi, null) : b.matmul(wi, x, accumDt);
            }
            if (res == null) {
                res = cpuSingleMatmul(wi, x, bi, accumDt);
            }
            outs[i] = res;
        }
        if (sharedX != null) {
            sharedX.releaseIfTemporary();
        }
        if (sharedHalf != null && ownsSharedHalf) {
            sharedHalf.handle().donateToPool();
        }
        return outs;
    }

    static Tensor cpuSingleMatmul(Tensor w, Tensor x, Tensor bias, DType accumDt) {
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

    Tensor tryQuantMatmulWithSharedX(
            Tensor w,
            Tensor x,
            WgpuTensorBackend.DeviceView preUploadedX,
            WgpuCoopGemmOps.HalfX preHalf,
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

        if (biasMode == 0
                && scale == 1.0f
                && !sqN
                && preUploadedX == null
                && preHalf == null
                && x.isContiguous()
                && x.offset() == 0L
                && x.storage().gpuHandle() instanceof WgpuDualGemvOps.PreHalfActivationHandle phh
                && phh.isLive()
                && (fmt == StorageFormat.Q4_K || fmt == StorageFormat.Q6_K)
                && (k & 255) == 0
                && (m % WgpuCoopWideKernels.BM) == 0) {
            Tensor coop =
                    coopOps.tryCoopGemm(
                            fmt,
                            cw,
                            rawW,
                            startRow,
                            m,
                            n,
                            k,
                            new WgpuCoopGemmOps.HalfX(phh.halfHandle(), phh.npad()));
            if (coop != null) {
                return coop;
            }
        }

        WgpuTensorBackend.DeviceView vx =
                preUploadedX != null ? preUploadedX : b.ensureContigDeviceView(x);
        if (biasMode == 0
                && scale == 1.0f
                && !sqN
                && (preHalf != null || coopOps.coopEligibleX(x))
                && (fmt == StorageFormat.Q4_K || fmt == StorageFormat.Q6_K)
                && (k & 255) == 0
                && (m % WgpuCoopWideKernels.BM) == 0) {
            WgpuCoopGemmOps.HalfX hx = preHalf != null ? preHalf : coopOps.toHalfPadded(vx, k, n);
            Tensor coop = coopOps.tryCoopGemm(fmt, cw, rawW, startRow, m, n, k, hx);
            if (preHalf == null) {
                hx.handle().donateToPool();
            }
            if (coop != null) {
                if (preUploadedX == null) {
                    vx.releaseIfTemporary();
                }
                return coop;
            }
        }
        WgpuTensorBackend.DeviceView vBias = biasMode != 0 ? b.ensureContigDeviceView(bias) : null;
        MemorySegment dummy = vBias == null ? b.pool.dummyZeroBuffer() : null;
        GpuBufferPool.WgpuBufferHandle outH = b.pool.allocateHandle((long) m * n * 4L, false);

        WgpuFastKernels.Kernel fast = fastGemvKernel(fmt, n, k, rawW, cw.allocBytes(), vx);
        WgpuContext.PipelineEntry fastPipe = fast != null ? b.pipelineFor(fast) : null;
        if (fastPipe == null
                && n == 1
                && (k & 31) == 0
                && b.ctx.hasUniformSubgroup32()
                && (vx.elemOffsetInBinding() & 3) == 0
                && !"false".equalsIgnoreCase(System.getProperty("babble.wgpu.fastGemv", "true"))) {
            if (fmt == StorageFormat.MXFP4) {
                fastPipe =
                        b.ctx.getOrCompileNamed(
                                "fast:GEMV_MXFP4", "GEMV_MXFP4", WgpuMxfp4Kernels.GEMV_MXFP4_WGSL);
            } else if (fmt == StorageFormat.Q8_0
                    && (b.remByteOffset(rawW, cw.allocBytes()) & 1) == 0) {
                fastPipe =
                        b.ctx.getOrCompileNamed(
                                "fast:GEMV_Q8_0", "GEMV_Q8_0", WgpuMxfp4Kernels.GEMV_Q8_0_WGSL);
            }
        }
        if (fastPipe != null) {
            boolean oneRow = m <= 4_096;
            int rowsPerWg = oneRow ? 4 : WgpuFastKernels.GEMV_ROWS_PER_WG;
            int groups = (m + rowsPerWg - 1) / rowsPerWg;
            int fx = Math.min(groups, maxWg);
            int fy = (groups + fx - 1) / fx;
            MemorySegment uni = WgpuContext.uniformScratch(48);
            uni.set(ValueLayout.JAVA_INT, 0L, m);
            uni.set(ValueLayout.JAVA_INT, 4L, k);
            uni.set(ValueLayout.JAVA_INT, 8L, b.remByteOffset(rawW, cw.allocBytes()));
            uni.set(ValueLayout.JAVA_INT, 12L, startRow);
            uni.set(ValueLayout.JAVA_INT, 16L, vx.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 20L, vBias != null ? vBias.elemOffsetInBinding() : 0);
            uni.set(ValueLayout.JAVA_INT, 24L, 0);
            uni.set(ValueLayout.JAVA_INT, 28L, biasMode);
            uni.set(ValueLayout.JAVA_FLOAT, 32L, scale);
            uni.set(ValueLayout.JAVA_INT, 36L, fx);
            uni.set(ValueLayout.JAVA_INT, 40L, oneRow ? 1 : 0);
            uni.set(ValueLayout.JAVA_INT, 44L, 0);
            WgpuContext.BindingSlice[] binds = {
                new WgpuContext.BindingSlice(cw.buffer(), rawW, cw.allocBytes()),
                vx.toBindingSlice(),
                vBias != null
                        ? vBias.toBindingSlice()
                        : new WgpuContext.BindingSlice(dummy, 0L, 16L),
                new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes())
            };
            b.ctx.dispatch(fastPipe, uni, binds, fx, fy, 1);
            if (preUploadedX == null) {
                vx.releaseIfTemporary();
            }
            if (vBias != null) {
                vBias.releaseIfTemporary();
            }
            int[] outShape = sqN ? new int[] {m} : new int[] {m, n};
            return b.wrapGpuTensor(DType.FLOAT, outShape, outH);
        }

        try (Arena arena = Arena.ofConfined()) {
            MemorySegment uni = arena.allocate(48L, 8L);
            uni.set(ValueLayout.JAVA_INT, 0L, m);
            uni.set(ValueLayout.JAVA_INT, 4L, n);
            uni.set(ValueLayout.JAVA_INT, 8L, k);
            uni.set(ValueLayout.JAVA_INT, 12L, fmtCode);
            uni.set(ValueLayout.JAVA_INT, 16L, b.remByteOffset(rawW, cw.allocBytes()));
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

    /**
     * Selects a bandwidth-tuned {@link WgpuFastKernels} single-column GEMV when the adapter has
     * fixed 32-lane subgroups and the weight/activation bindings meet its alignment needs.
     */
    private WgpuFastKernels.Kernel fastGemvKernel(
            StorageFormat fmt,
            int n,
            int k,
            long rawW,
            long totalWBytes,
            WgpuTensorBackend.DeviceView vx) {
        if (n != 1
                || (k & 255) != 0
                || !b.ctx.hasUniformSubgroup32()
                || (vx.elemOffsetInBinding() & 3) != 0
                || "false".equalsIgnoreCase(System.getProperty("babble.wgpu.fastGemv", "true"))) {
            return null;
        }
        int rem = b.remByteOffset(rawW, totalWBytes);
        if (fmt == StorageFormat.Q4_K) {
            int nb = k >>> 8;
            boolean prefer16 = (nb & 3) != 0 && (nb & 1) == 0;
            if (prefer16 && (rem & 7) == 0) {
                return WgpuFastKernels.Kernel.GEMV_Q4K_16;
            }
            if ((rem & 15) == 0) {
                return WgpuFastKernels.Kernel.GEMV_Q4K;
            }
            if ((rem & 7) == 0) {
                return WgpuFastKernels.Kernel.GEMV_Q4K_16;
            }
        }
        if (fmt == StorageFormat.Q6_K && (rem & 1) == 0) {
            return WgpuFastKernels.Kernel.GEMV_Q6K;
        }
        return null;
    }

    /**
     * Fuses 2 or 3 single-token {@code Q4_K} projections sharing {@code x} into a single {@link
     * WgpuFastKernels.Kernel#GEMV_Q4K_MULTI} dispatch (handling {@code [Q4_K, Q4_K, Q6_K]} mixed
     * {@code Q4_K_M} Q/K/V triples by fusing the {@code Q4_K} pair and running the third projection
     * over the already-prepared {@code x} view).
     */
    private Tensor[] tryFastMultiGemvQ4K(
            Tensor[] weights, Tensor x, Tensor[] biases, DType accumDt) {
        int nWeights = weights.length;
        if ((nWeights != 2 && nWeights != 3)
                || !b.ctx.hasUniformSubgroup32()
                || b.ctx.maxStorageBindings() < 8
                || "false".equalsIgnoreCase(System.getProperty("babble.wgpu.fastGemv", "true"))) {
            return null;
        }
        boolean sqN = x.rank() == 1;
        int n = sqN ? 1 : x.shape()[1];
        int k = x.shape()[0];
        if (n != 1 || k <= 0 || (k & 255) != 0) {
            return null;
        }
        int nb = k >>> 8;
        boolean use16Lane = (nb & 3) != 0 && (nb & 1) == 0;
        int q4AlignMask = use16Lane ? 7 : 15;
        int fuseCount = 0;
        boolean mixedThirdQ6K = false;
        GpuWeightCache.CachedWeight[] cws = new GpuWeightCache.CachedWeight[3];
        long[] rawWs = new long[3];
        int[] startRows = new int[3];
        int[] ms = new int[3];
        for (int i = 0; i < nWeights; i++) {
            Tensor wi = weights[i];
            Tensor bi = (biases != null && i < biases.length) ? biases[i] : null;
            StorageFormat fmt = wi.storage().format();
            boolean isThirdQ6K = (i == 2 && fuseCount == 2 && fmt == StorageFormat.Q6_K);
            if (wi.dtype() != DType.FLOAT
                    || wi.rank() != 2
                    || !wi.isContiguous()
                    || (fmt != StorageFormat.Q4_K && !isThirdQ6K)
                    || wi.shape()[1] != k
                    || wi.shape()[0] <= 0
                    || (wi.shape()[0] & 1) != 0
                    || (wi.offset() % k) != 0L) {
                break;
            }
            if (bi != null
                    && (bi.dtype() != DType.FLOAT
                            || bi.rank() != 1
                            || bi.shape()[0] != wi.shape()[0])) {
                break;
            }
            GpuWeightCache.CachedWeight cw = b.weightCache.getOrUpload(wi.storage());
            if (cw == null) {
                break;
            }
            long rawW = cw.rawByteOffset();
            long elemOff = wi.offset();
            int srow = (int) (elemOff / k);
            if (elemOff > 0L && (elemOff % fmt.blockElements()) == 0L) {
                rawW += fmt.byteSizeForElements(elemOff);
                srow = 0;
            }
            int alignReq = isThirdQ6K ? 1 : q4AlignMask;
            if ((b.remByteOffset(rawW, cw.allocBytes()) & alignReq) != 0) {
                break;
            }
            cws[i] = cw;
            rawWs[i] = rawW;
            startRows[i] = srow;
            ms[i] = wi.shape()[0];
            if (isThirdQ6K) {
                mixedThirdQ6K = true;
            }
            fuseCount++;
        }
        if (fuseCount < 2) {
            return null;
        }
        long mTotalLong = (long) ms[0] + ms[1] + (fuseCount == 3 ? ms[2] : 0);
        if (mTotalLong > Integer.MAX_VALUE) {
            return null;
        }
        int m0 = ms[0];
        int m01 = m0 + ms[1];
        int m012 = (int) mTotalLong;
        boolean hasAnyBias = false;
        if (biases != null) {
            for (int i = 0; i < fuseCount && i < biases.length; i++) {
                if (biases[i] != null) {
                    hasAnyBias = true;
                    break;
                }
            }
        }
        if (fuseCount == nWeights) {
            boolean wantNormFuse = !(nWeights == 2 && m0 > 10_000);
            WgpuNormGemvOps.PendingNormPair pnp =
                    wantNormFuse ? b.normGemvOps.tryClaimPendingY(x) : null;
            if (pnp != null) {
                if (nWeights == 2 && !mixedThirdQ6K && ms[0] == ms[1] && !hasAnyBias) {
                    return WgpuDualGemvOps.tryCreateLazyDualWithNorm(
                            b,
                            cws[0],
                            rawWs[0],
                            startRows[0],
                            cws[1],
                            rawWs[1],
                            startRows[1],
                            pnp,
                            m0,
                            k,
                            sqN,
                            use16Lane);
                }
                return b.normGemvOps.dispatchFusedMultiGemv(
                        cws,
                        rawWs,
                        startRows,
                        biases,
                        fuseCount,
                        mixedThirdQ6K,
                        use16Lane,
                        m0,
                        m01,
                        m012,
                        k,
                        sqN,
                        pnp);
            }
        }
        WgpuTensorBackend.DeviceView vx = b.ensureContigDeviceView(x);
        if ((vx.elemOffsetInBinding() & 3) != 0) {
            vx.releaseIfTemporary();
            return null;
        }
        WgpuTensorBackend.DeviceView[] vBiases = new WgpuTensorBackend.DeviceView[3];
        int biasMask = 0;
        for (int i = 0; i < fuseCount; i++) {
            Tensor bi = (biases != null && i < biases.length) ? biases[i] : null;
            if (bi != null) {
                vBiases[i] = b.ensureContigDeviceView(bi);
                biasMask |= (1 << i);
            }
        }
        if (nWeights == 2 && fuseCount == 2 && !mixedThirdQ6K && ms[0] == ms[1] && biasMask == 0) {
            Tensor[] lazyDual =
                    WgpuDualGemvOps.tryCreateLazyDual(
                            b,
                            cws[0],
                            rawWs[0],
                            startRows[0],
                            cws[1],
                            rawWs[1],
                            startRows[1],
                            vx,
                            m0,
                            k,
                            sqN,
                            use16Lane);
            if (lazyDual != null) {
                vx.releaseIfTemporary();
                return lazyDual;
            }
        }
        MemorySegment dummy = b.pool.dummyZeroBuffer();
        GpuBufferPool.WgpuBufferHandle outH = b.pool.allocateHandle((long) m012 * 4L, false);
        outH.setRequiredDonations(fuseCount);
        int maxWg = Math.min(65_535, b.ctx.maxWorkgroupsPerDim());
        int groups =
                (m012 + WgpuFastKernels.GEMV_ROWS_PER_WG - 1) / WgpuFastKernels.GEMV_ROWS_PER_WG;
        int fx = Math.min(groups, maxWg);
        int fy = (groups + fx - 1) / fx;
        int last = fuseCount - 1;
        MemorySegment uni = WgpuContext.uniformScratch(64);
        uni.set(ValueLayout.JAVA_INT, 0L, m0);
        uni.set(ValueLayout.JAVA_INT, 4L, m01);
        uni.set(ValueLayout.JAVA_INT, 8L, m012);
        uni.set(ValueLayout.JAVA_INT, 12L, k);
        uni.set(ValueLayout.JAVA_INT, 16L, b.remByteOffset(rawWs[0], cws[0].allocBytes()));
        uni.set(ValueLayout.JAVA_INT, 20L, b.remByteOffset(rawWs[1], cws[1].allocBytes()));
        uni.set(ValueLayout.JAVA_INT, 24L, b.remByteOffset(rawWs[last], cws[last].allocBytes()));
        uni.set(ValueLayout.JAVA_INT, 28L, vx.elemOffsetInBinding());
        uni.set(
                ValueLayout.JAVA_INT,
                32L,
                vBiases[0] != null ? vBiases[0].elemOffsetInBinding() : 0);
        uni.set(
                ValueLayout.JAVA_INT,
                36L,
                vBiases[1] != null ? vBiases[1].elemOffsetInBinding() : 0);
        uni.set(
                ValueLayout.JAVA_INT,
                40L,
                vBiases[2] != null ? vBiases[2].elemOffsetInBinding() : 0);
        uni.set(ValueLayout.JAVA_INT, 44L, biasMask);
        uni.set(ValueLayout.JAVA_INT, 48L, fx);
        uni.set(ValueLayout.JAVA_INT, 52L, startRows[0]);
        uni.set(ValueLayout.JAVA_INT, 56L, startRows[1]);
        uni.set(ValueLayout.JAVA_INT, 60L, startRows[last]);
        WgpuContext.BindingSlice dummySlice = new WgpuContext.BindingSlice(dummy, 0L, 16L);
        WgpuContext.BindingSlice[] binds = {
            new WgpuContext.BindingSlice(cws[0].buffer(), rawWs[0], cws[0].allocBytes()),
            new WgpuContext.BindingSlice(cws[1].buffer(), rawWs[1], cws[1].allocBytes()),
            new WgpuContext.BindingSlice(cws[last].buffer(), rawWs[last], cws[last].allocBytes()),
            vx.toBindingSlice(),
            vBiases[0] != null ? vBiases[0].toBindingSlice() : dummySlice,
            vBiases[1] != null ? vBiases[1].toBindingSlice() : dummySlice,
            vBiases[2] != null ? vBiases[2].toBindingSlice() : dummySlice,
            new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes())
        };
        WgpuFastKernels.Kernel multiKernel =
                mixedThirdQ6K
                        ? (use16Lane
                                ? WgpuFastKernels.Kernel.GEMV_Q4K_Q4K_Q6K_16
                                : WgpuFastKernels.Kernel.GEMV_Q4K_Q4K_Q6K)
                        : (use16Lane
                                ? WgpuFastKernels.Kernel.GEMV_Q4K_MULTI_16
                                : WgpuFastKernels.Kernel.GEMV_Q4K_MULTI);
        b.ctx.dispatch(b.pipelineFor(multiKernel), uni, binds, fx, fy, 1);
        for (int i = 0; i < fuseCount; i++) {
            if (vBiases[i] != null) {
                vBiases[i].releaseIfTemporary();
            }
        }
        Tensor combined =
                b.wrapGpuTensor(DType.FLOAT, sqN ? new int[] {m012} : new int[] {m012, 1}, outH);
        Tensor[] outs = new Tensor[nWeights];
        outs[0] = combined.slice(0, 0, m0, 1);
        outs[1] = combined.slice(0, m0, m01, 1);
        if (fuseCount == 3) {
            outs[2] = combined.slice(0, m01, m012, 1);
        } else if (nWeights == 3) {
            Tensor bi2 = (biases != null && biases.length > 2) ? biases[2] : null;
            Tensor rem = tryQuantMatmulWithSharedX(weights[2], x, vx, null, bi2, 1.0f, accumDt);
            outs[2] = rem != null ? rem : cpuSingleMatmul(weights[2], x, bi2, accumDt);
        }
        vx.releaseIfTemporary();
        return outs;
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
        boolean useMxfp4Fast =
                st.format() == StorageFormat.MXFP4
                        && (k & 31) == 0
                        && b.ctx.hasUniformSubgroup32()
                        && !"false"
                                .equalsIgnoreCase(
                                        System.getProperty("babble.wgpu.fastGemv", "true"));
        boolean useSub = b.ctx.hasSubgroups();
        int rowsPerWg =
                useMxfp4Fast
                        ? WgpuMxfp4Kernels.INDEXED_ROWS_PER_WG
                        : (useSub
                                ? WgslAttentionAndSubgroupShaders.SUBGROUP_GEMV_ROWS_PER_WG
                                : WgslQuantizedShaders.GEMV_ROWS_PER_WG);
        int wgY = (m + rowsPerWg - 1) / rowsPerWg;
        if (totalSlots <= 0 || wgY > maxWg) {
            return null;
        }
        int wgX = Math.min(totalSlots, maxWg);
        int wgZ = (totalSlots + maxWg - 1) / maxWg;
        if (wgZ > maxWg) {
            return null;
        }

        GpuWeightCache.CachedWeight cw =
                b.weightCache.getOrUpload(st, /* sparseExpertBank= */ e >= 16);
        if (cw == null) {
            return null;
        }

        boolean idsOnGpu = ids.storage().hasGpuHandle();
        if (!idsOnGpu) {
            int[] idArr =
                    ids.isContiguous() && ids.offset() == 0L
                            ? ids.storage().intArray()
                            : (int[]) ids.toFlatArray();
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
            uni.set(ValueLayout.JAVA_INT, 16L, b.remByteOffset(rawW, cw.allocBytes()));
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
            WgpuContext.PipelineEntry pipe =
                    useMxfp4Fast
                            ? b.ctx.getOrCompileNamed(
                                    "fast:GEMV_MXFP4_INDEXED",
                                    "GEMV_MXFP4_INDEXED",
                                    WgpuMxfp4Kernels.GEMV_MXFP4_INDEXED_WGSL)
                            : b.pipelineFor(
                                    useSub
                                            ? WgslKernelId.QUANT_MATMUL_INDEXED_SUBGROUP_F32
                                            : WgslKernelId.QUANT_MATMUL_INDEXED_F32);
            b.ctx.dispatch(pipe, uni, binds, wgX, wgY, wgZ);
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
