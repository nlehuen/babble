package org.babblelang.gpu.wgpu;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import org.babblelang.gpu.wgsl.WgslAttentionAndSubgroupShaders;
import org.babblelang.gpu.wgsl.WgslKernelId;
import org.babblelang.runtime.tensor.DType;
import org.babblelang.runtime.tensor.Tensor;

/**
 * Fused Scaled Dot-Product / Grouped-Query FlashAttention WGSL dispatcher for {@link
 * WgpuTensorBackend} ({@code BIP092-D13}, {@code BIP092-I6}), supporting zero-copy strided KV-cache
 * views ({@code [MaxSeq, Hkv, D].slice(...).transpose(0, 1)}) and automatic {@code subgroups}
 * shader selection.
 */
final class WgpuAttentionOps {

    private static final int MIN_FLASH_FLOPS = 512;

    private record KvBinding(
            WgpuContext.BindingSlice slice,
            int elemOffset,
            int batchStride,
            int seqStride,
            WgpuTensorBackend.DeviceView tempView) {
        void releaseIfTemporary() {
            if (tempView != null) {
                tempView.releaseIfTemporary();
            }
        }
    }

    private final WgpuTensorBackend b;

    WgpuAttentionOps(WgpuTensorBackend backend) {
        this.b = backend;
    }

    Tensor tryFlashAttention(
            Tensor q, Tensor k, Tensor v, Tensor mask, Object scaleObj, int scaleMode) {
        if (q.dtype() != DType.FLOAT
                || k.dtype() != DType.FLOAT
                || v.dtype() != DType.FLOAT
                || (mask != null && mask.dtype() != DType.FLOAT)) {
            return null;
        }
        int[] qSh = q.shape();
        int[] kSh = k.shape();
        int[] vSh = v.shape();
        int rank = qSh.length;
        if ((rank != 2 && rank != 3) || kSh.length != rank || vSh.length != rank) {
            return null;
        }

        int batches;
        int kvBatches;
        int qRows;
        int seqLen;
        int hd;
        if (rank == 2) {
            batches = 1;
            kvBatches = 1;
            qRows = qSh[0];
            hd = qSh[1];
            seqLen = kSh[0];
            if (kSh[1] != hd || vSh[0] != seqLen || vSh[1] != hd) {
                return null;
            }
        } else {
            batches = qSh[0];
            kvBatches = kSh[0];
            qRows = qSh[1];
            hd = qSh[2];
            seqLen = kSh[1];
            if ((kvBatches != batches && kvBatches != 1)
                    || vSh[0] != kvBatches
                    || kSh[2] != hd
                    || vSh[1] != seqLen
                    || vSh[2] != hd) {
                return null;
            }
        }

        long totalQLong = (long) batches * qRows;
        if (totalQLong <= 0L
                || totalQLong > Integer.MAX_VALUE
                || seqLen <= 0
                || hd <= 0
                || hd > WgslAttentionAndSubgroupShaders.FLASH_MAX_HEAD_DIM) {
            return null;
        }
        int totalQ = (int) totalQLong;
        long outElems = (long) totalQ * hd;
        if (outElems > Integer.MAX_VALUE) {
            return null;
        }

        boolean anyGpu =
                q.storage().hasGpuHandle()
                        || k.storage().hasGpuHandle()
                        || v.storage().hasGpuHandle()
                        || (mask != null && mask.storage().hasGpuHandle())
                        || ((long) totalQ * seqLen * hd >= MIN_FLASH_FLOPS);
        if (!anyGpu) {
            return null;
        }

        int maskBatchStride = 0;
        int maskMStride = 0;
        if (mask != null) {
            int[] mSh = mask.shape();
            if (mSh.length < 1 || mSh.length > rank || mSh[mSh.length - 1] != seqLen) {
                return null;
            }
            int mM = mSh.length >= 2 ? mSh[mSh.length - 2] : 1;
            int mB = mSh.length == 3 ? mSh[0] : 1;
            if ((mB != batches && mB != 1) || (mM != qRows && mM != 1)) {
                return null;
            }
            maskMStride = mM == 1 ? 0 : seqLen;
            maskBatchStride = mB == 1 ? 0 : mM * seqLen;
        }

        float scale = scaleObj instanceof Number n ? n.floatValue() : 1.0f;
        if (mask == null
                && rank == 3
                && qRows <= WgpuFastKernels.FLASH_DECODE_MAX_G
                && hd <= WgpuFastKernels.FLASH_DECODE_MAX_D
                && (hd & 7) == 0
                && b.ctx.hasUniformSubgroup32()
                && q.isContiguous()
                && q.offset() == 0L
                && q.storage().gpuHandle() instanceof WgpuRopeKvOps.LazyRopeHandle qRope
                && !"false".equalsIgnoreCase(System.getProperty("babble.wgpu.fastFlash", "true"))) {
            KvBinding bkDirect = tryResolveDirectKvBinding(k, rank);
            KvBinding bvDirect = tryResolveDirectKvBinding(v, rank);
            if (bkDirect != null && bvDirect != null) {
                Tensor fused =
                        tryFlashDecodeRopeSplit(
                                q, qRope, bkDirect, bvDirect, batches, kvBatches, qRows, seqLen, hd,
                                scale, scaleMode);
                if (fused != null) {
                    return fused;
                }
            }
        }
        WgpuTensorBackend.DeviceView vq = b.ensureContigDeviceView(q);
        KvBinding bk = resolveKvBinding(k, rank, seqLen, hd);
        KvBinding bv = resolveKvBinding(v, rank, seqLen, hd);
        if (bk == null || bv == null) {
            vq.releaseIfTemporary();
            if (bk != null) {
                bk.releaseIfTemporary();
            }
            if (bv != null) {
                bv.releaseIfTemporary();
            }
            return null;
        }
        if (mask == null
                && rank == 3
                && qRows <= WgpuFastKernels.FLASH_DECODE_MAX_G
                && hd <= WgpuFastKernels.FLASH_DECODE_MAX_D
                && (hd & 3) == 0
                && b.ctx.hasUniformSubgroup32()
                && (bk.elemOffset() & 3) == 0
                && (bk.batchStride() & 3) == 0
                && (bk.seqStride() & 3) == 0
                && (bv.elemOffset() & 3) == 0
                && (bv.batchStride() & 3) == 0
                && (bv.seqStride() & 3) == 0
                && !"false".equalsIgnoreCase(System.getProperty("babble.wgpu.fastFlash", "true"))) {
            Tensor fast =
                    flashDecodeSplit(
                            q, vq, bk, bv, batches, kvBatches, qRows, seqLen, hd, scale, scaleMode);
            vq.releaseIfTemporary();
            bk.releaseIfTemporary();
            bv.releaseIfTemporary();
            return fast;
        }
        KvBinding bm = mask != null ? resolveMaskBinding(mask, maskBatchStride, maskMStride) : null;
        if (bm != null) {
            maskBatchStride = bm.batchStride();
            maskMStride = bm.seqStride();
        }
        WgpuContext.BindingSlice maskSlice = bm != null ? bm.slice() : null;
        int maskElemOff = bm != null ? bm.elemOffset() : 0;
        if (rank == 3
                && hd <= 128
                && (hd & 3) == 0
                && b.ctx.hasUniformSubgroup32()
                && !"false".equalsIgnoreCase(System.getProperty("babble.wgpu.fastFlash", "true"))) {
            Tensor fast =
                    flashPrefillTiled(
                            q,
                            vq,
                            bk,
                            bv,
                            maskSlice,
                            maskElemOff,
                            batches,
                            kvBatches,
                            qRows,
                            seqLen,
                            hd,
                            maskBatchStride,
                            maskMStride,
                            scale,
                            scaleMode);
            vq.releaseIfTemporary();
            bk.releaseIfTemporary();
            bv.releaseIfTemporary();
            if (bm != null) {
                bm.releaseIfTemporary();
            }
            return fast;
        }
        MemorySegment dummy = maskSlice == null ? b.pool.dummyZeroBuffer() : null;
        GpuBufferPool.WgpuBufferHandle outH = b.pool.allocateHandle(outElems * 4L, false);
        int qStride = Math.min(65_535, b.ctx.maxWorkgroupsPerDim());
        WgslKernelId kid =
                b.ctx.hasSubgroups()
                        ? WgslKernelId.FLASH_GQA_SUBGROUP_F32
                        : WgslKernelId.FLASH_GQA_F32;

        try (Arena arena = Arena.ofConfined()) {
            MemorySegment uni = arena.allocate(80L, 8L);
            uni.fill((byte) 0);
            uni.set(ValueLayout.JAVA_INT, 0L, batches);
            uni.set(ValueLayout.JAVA_INT, 4L, qRows);
            uni.set(ValueLayout.JAVA_INT, 8L, seqLen);
            uni.set(ValueLayout.JAVA_INT, 12L, hd);
            uni.set(ValueLayout.JAVA_INT, 16L, qStride);
            uni.set(ValueLayout.JAVA_INT, 20L, kvBatches);
            uni.set(ValueLayout.JAVA_INT, 24L, vq.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 28L, bk.elemOffset());
            uni.set(ValueLayout.JAVA_INT, 32L, bk.batchStride());
            uni.set(ValueLayout.JAVA_INT, 36L, bk.seqStride());
            uni.set(ValueLayout.JAVA_INT, 40L, bv.elemOffset());
            uni.set(ValueLayout.JAVA_INT, 44L, bv.batchStride());
            uni.set(ValueLayout.JAVA_INT, 48L, bv.seqStride());
            uni.set(ValueLayout.JAVA_INT, 52L, maskSlice != null ? 1 : 0);
            uni.set(ValueLayout.JAVA_INT, 56L, maskElemOff);
            uni.set(ValueLayout.JAVA_INT, 60L, maskBatchStride);
            uni.set(ValueLayout.JAVA_INT, 64L, maskMStride);
            uni.set(ValueLayout.JAVA_INT, 68L, scaleMode);
            uni.set(ValueLayout.JAVA_FLOAT, 72L, scale);

            WgpuContext.BindingSlice[] binds = {
                vq.toBindingSlice(),
                bk.slice(),
                bv.slice(),
                maskSlice != null ? maskSlice : new WgpuContext.BindingSlice(dummy, 0L, 16L),
                new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes())
            };
            b.dispatchRows(b.pipelineFor(kid), uni, binds, totalQ);
        }
        vq.releaseIfTemporary();
        bk.releaseIfTemporary();
        bv.releaseIfTemporary();
        if (bm != null) {
            bm.releaseIfTemporary();
        }
        return b.wrapGpuTensor(DType.FLOAT, qSh, outH);
    }

    /**
     * Split-K flash decoding ({@link WgpuFastKernels#FLASH_DECODE_SPLIT_WGSL}) for unmasked
     * grouped-query attention with few query rows per KV head over long KV-cache windows.
     */
    private Tensor flashDecodeSplit(
            Tensor q,
            WgpuTensorBackend.DeviceView vq,
            KvBinding bk,
            KvBinding bv,
            int batches,
            int kvBatches,
            int qRows,
            int seqLen,
            int hd,
            float scale,
            int scaleMode) {
        int chunk = WgpuFastKernels.FLASH_DECODE_CHUNK;
        int nsplit = (seqLen + chunk - 1) / chunk;
        int rows = batches * qRows;
        GpuBufferPool.WgpuBufferHandle outH = b.pool.allocateHandle((long) rows * hd * 4L, false);
        if (qRows >= 2
                && qRows <= 8
                && seqLen <= 64
                && (hd & 3) == 0
                && hd <= 128
                && batches >= 1
                && batches <= b.ctx.maxWorkgroupsPerDim()
                && (bk.elemOffset() & 3) == 0
                && (bk.batchStride() & 3) == 0
                && (bk.seqStride() & 3) == 0
                && (bv.elemOffset() & 3) == 0
                && (bv.batchStride() & 3) == 0
                && (bv.seqStride() & 3) == 0
                && !"false"
                        .equalsIgnoreCase(
                                System.getProperty("babble.wgpu.flashGqa1Pass", "true"))) {
            MemorySegment uni = WgpuContext.uniformScratch(64);
            uni.set(ValueLayout.JAVA_INT, 0L, batches);
            uni.set(ValueLayout.JAVA_INT, 4L, qRows);
            uni.set(ValueLayout.JAVA_INT, 8L, seqLen);
            uni.set(ValueLayout.JAVA_INT, 12L, hd);
            uni.set(ValueLayout.JAVA_INT, 16L, 1);
            uni.set(ValueLayout.JAVA_INT, 20L, kvBatches == 1 && batches > 1 ? 1 : 0);
            uni.set(ValueLayout.JAVA_INT, 24L, vq.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 28L, bk.elemOffset());
            uni.set(ValueLayout.JAVA_INT, 32L, bk.batchStride());
            uni.set(ValueLayout.JAVA_INT, 36L, bk.seqStride());
            uni.set(ValueLayout.JAVA_INT, 40L, bv.elemOffset());
            uni.set(ValueLayout.JAVA_INT, 44L, bv.batchStride());
            uni.set(ValueLayout.JAVA_INT, 48L, bv.seqStride());
            uni.set(ValueLayout.JAVA_INT, 52L, scaleMode);
            uni.set(ValueLayout.JAVA_FLOAT, 56L, scale);
            WgpuContext.BindingSlice[] binds = {
                vq.toBindingSlice(),
                bk.slice(),
                bv.slice(),
                new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes())
            };
            b.ctx.dispatch(
                    b.pipelineFor(WgpuFastKernels.Kernel.FLASH_DECODE_GQA_1PASS),
                    uni,
                    binds,
                    batches,
                    1,
                    1);
            return b.wrapGpuTensor(DType.FLOAT, q.shape(), outH);
        }
        if (qRows == 1
                && seqLen <= 256
                && rows >= 8
                && rows <= b.ctx.maxWorkgroupsPerDim()
                && (bv.elemOffset() & 3) == 0
                && (bv.batchStride() & 3) == 0
                && (bv.seqStride() & 3) == 0) {
            MemorySegment uni = WgpuContext.uniformScratch(64);
            uni.set(ValueLayout.JAVA_INT, 0L, batches);
            uni.set(ValueLayout.JAVA_INT, 4L, qRows);
            uni.set(ValueLayout.JAVA_INT, 8L, seqLen);
            uni.set(ValueLayout.JAVA_INT, 12L, hd);
            uni.set(ValueLayout.JAVA_INT, 16L, 1);
            uni.set(ValueLayout.JAVA_INT, 20L, kvBatches == 1 && batches > 1 ? 1 : 0);
            uni.set(ValueLayout.JAVA_INT, 24L, vq.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 28L, bk.elemOffset());
            uni.set(ValueLayout.JAVA_INT, 32L, bk.batchStride());
            uni.set(ValueLayout.JAVA_INT, 36L, bk.seqStride());
            uni.set(ValueLayout.JAVA_INT, 40L, bv.elemOffset());
            uni.set(ValueLayout.JAVA_INT, 44L, bv.batchStride());
            uni.set(ValueLayout.JAVA_INT, 48L, bv.seqStride());
            uni.set(ValueLayout.JAVA_INT, 52L, scaleMode);
            uni.set(ValueLayout.JAVA_FLOAT, 56L, scale);
            WgpuContext.BindingSlice[] binds = {
                vq.toBindingSlice(),
                bk.slice(),
                bv.slice(),
                new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes())
            };
            b.ctx.dispatch(
                    b.pipelineFor(WgpuFastKernels.Kernel.FLASH_DECODE_1PASS),
                    uni,
                    binds,
                    rows,
                    1,
                    1);
            return b.wrapGpuTensor(DType.FLOAT, q.shape(), outH);
        }
        int nsplitCap = Math.max(nsplit, 64);
        GpuBufferPool.WgpuBufferHandle partH =
                nsplit > 1
                        ? b.pool.allocateHandle((long) rows * nsplitCap * (hd + 2) * 4L, false)
                        : null;
        MemorySegment uni = WgpuContext.uniformScratch(64);
        uni.set(ValueLayout.JAVA_INT, 0L, batches);
        uni.set(ValueLayout.JAVA_INT, 4L, qRows);
        uni.set(ValueLayout.JAVA_INT, 8L, seqLen);
        uni.set(ValueLayout.JAVA_INT, 12L, hd);
        uni.set(ValueLayout.JAVA_INT, 16L, nsplit);
        uni.set(ValueLayout.JAVA_INT, 20L, kvBatches == 1 && batches > 1 ? 1 : 0);
        uni.set(ValueLayout.JAVA_INT, 24L, vq.elemOffsetInBinding());
        uni.set(ValueLayout.JAVA_INT, 28L, bk.elemOffset());
        uni.set(ValueLayout.JAVA_INT, 32L, bk.batchStride());
        uni.set(ValueLayout.JAVA_INT, 36L, bk.seqStride());
        uni.set(ValueLayout.JAVA_INT, 40L, bv.elemOffset());
        uni.set(ValueLayout.JAVA_INT, 44L, bv.batchStride());
        uni.set(ValueLayout.JAVA_INT, 48L, bv.seqStride());
        uni.set(ValueLayout.JAVA_INT, 52L, scaleMode);
        uni.set(ValueLayout.JAVA_FLOAT, 56L, scale);
        uni.set(ValueLayout.JAVA_INT, 60L, 0);
        WgpuContext.BindingSlice partSlice =
                partH != null
                        ? new WgpuContext.BindingSlice(partH.buffer(), 0L, partH.bucketBytes())
                        : new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes());
        WgpuContext.BindingSlice[] binds = {
            vq.toBindingSlice(),
            bk.slice(),
            bv.slice(),
            partSlice,
            new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes())
        };
        if (partH == null) {
            GpuBufferPool.WgpuBufferHandle scratch = b.pool.allocateHandle(16L, false);
            binds[3] = new WgpuContext.BindingSlice(scratch.buffer(), 0L, scratch.bucketBytes());
            b.ctx.dispatch(
                    b.pipelineFor(WgpuFastKernels.Kernel.FLASH_DECODE_SPLIT),
                    uni,
                    binds,
                    nsplit,
                    batches,
                    1);
            scratch.donateToPool();
        } else {
            b.ctx.dispatch(
                    b.pipelineFor(WgpuFastKernels.Kernel.FLASH_DECODE_SPLIT),
                    uni,
                    binds,
                    nsplit,
                    batches,
                    1);
            WgpuContext.BindingSlice[] cBinds = {
                new WgpuContext.BindingSlice(partH.buffer(), 0L, partH.bucketBytes()),
                new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes())
            };
            b.ctx.dispatch(
                    b.pipelineFor(WgpuFastKernels.Kernel.FLASH_DECODE_COMBINE),
                    uni,
                    cBinds,
                    rows,
                    1,
                    1);
            partH.donateToPool();
        }
        return b.wrapGpuTensor(DType.FLOAT, q.shape(), outH);
    }

    /** Tiled masked flash attention ({@link WgpuFastKernels#FLASH_PREFILL_TILED_WGSL}). */
    private Tensor flashPrefillTiled(
            Tensor q,
            WgpuTensorBackend.DeviceView vq,
            KvBinding bk,
            KvBinding bv,
            WgpuContext.BindingSlice maskSlice,
            int maskElemOff,
            int batches,
            int kvBatches,
            int qRows,
            int seqLen,
            int hd,
            int maskBatchStride,
            int maskMStride,
            float scale,
            int scaleMode) {
        int rows = batches * qRows;
        GpuBufferPool.WgpuBufferHandle outH = b.pool.allocateHandle((long) rows * hd * 4L, false);
        MemorySegment dummy = maskSlice == null ? b.pool.dummyZeroBuffer() : null;
        MemorySegment uni = WgpuContext.uniformScratch(80);
        uni.set(ValueLayout.JAVA_INT, 0L, batches);
        uni.set(ValueLayout.JAVA_INT, 4L, qRows);
        uni.set(ValueLayout.JAVA_INT, 8L, seqLen);
        uni.set(ValueLayout.JAVA_INT, 12L, hd);
        uni.set(ValueLayout.JAVA_INT, 16L, kvBatches == 1 && batches > 1 ? 1 : 0);
        uni.set(ValueLayout.JAVA_INT, 20L, maskSlice != null ? 1 : 0);
        uni.set(ValueLayout.JAVA_INT, 24L, vq.elemOffsetInBinding());
        uni.set(ValueLayout.JAVA_INT, 28L, bk.elemOffset());
        uni.set(ValueLayout.JAVA_INT, 32L, bk.batchStride());
        uni.set(ValueLayout.JAVA_INT, 36L, bk.seqStride());
        uni.set(ValueLayout.JAVA_INT, 40L, bv.elemOffset());
        uni.set(ValueLayout.JAVA_INT, 44L, bv.batchStride());
        uni.set(ValueLayout.JAVA_INT, 48L, bv.seqStride());
        uni.set(ValueLayout.JAVA_INT, 52L, maskElemOff);
        uni.set(ValueLayout.JAVA_INT, 56L, maskBatchStride);
        uni.set(ValueLayout.JAVA_INT, 60L, maskMStride);
        uni.set(ValueLayout.JAVA_INT, 64L, scaleMode);
        uni.set(ValueLayout.JAVA_FLOAT, 68L, scale);
        WgpuContext.BindingSlice[] binds = {
            vq.toBindingSlice(),
            bk.slice(),
            bv.slice(),
            maskSlice != null ? maskSlice : new WgpuContext.BindingSlice(dummy, 0L, 16L),
            new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes())
        };
        boolean coop =
                b.ctx.hasCooperativeMatrix()
                        && WgpuCoopFlashKernels.supportsHeadDim(hd)
                        && !"false"
                                .equalsIgnoreCase(
                                        System.getProperty("babble.wgpu.coopFlash", "true"));
        int tileRows = coop ? WgpuCoopFlashKernels.ROWS : WgpuFastKernels.FLASH_PREFILL_TILE;
        WgpuContext.PipelineEntry pipeline =
                coop
                        ? b.ctx.getOrCompileNamed(
                                "coopflash:" + hd,
                                "FLASH_PREFILL_COOP",
                                WgpuCoopFlashKernels.flashPrefillWgsl(hd))
                        : b.pipelineFor(WgpuFastKernels.Kernel.FLASH_PREFILL_TILED);
        b.ctx.dispatch(pipeline, uni, binds, (qRows + tileRows - 1) / tileRows, batches, 1);
        return b.wrapGpuTensor(DType.FLOAT, q.shape(), outH);
    }

    private KvBinding resolveMaskBinding(Tensor mask, int contigBatchStride, int contigMStride) {
        int r = mask.rank();
        GpuBufferPool.WgpuBufferHandle wh =
                b.denseOps.batchOps.ensureBackingHandle(mask.storage(), DType.FLOAT);
        if (wh != null) {
            long[] st = mask.strides();
            long inner = st[r - 1];
            long mSt = r >= 2 ? st[r - 2] : 0L;
            long bSt = r == 3 ? st[0] : 0L;
            if (inner == 1L
                    && mSt >= 0L
                    && mSt <= Integer.MAX_VALUE
                    && bSt >= 0L
                    && bSt <= Integer.MAX_VALUE) {
                long rawByteOff = mask.offset() * 4L;
                int remElem = b.remElemOffset(rawByteOff, 4, wh.bucketBytes());
                return new KvBinding(
                        new WgpuContext.BindingSlice(wh.buffer(), rawByteOff, wh.bucketBytes()),
                        remElem,
                        (int) bSt,
                        (int) mSt,
                        null);
            }
        }
        WgpuTensorBackend.DeviceView dv = b.ensureContigDeviceView(mask);
        return new KvBinding(
                dv.toBindingSlice(),
                dv.elemOffsetInBinding(),
                contigBatchStride,
                contigMStride,
                dv);
    }

    private Tensor tryFlashDecodeRopeSplit(
            Tensor q,
            WgpuRopeKvOps.LazyRopeHandle qRope,
            KvBinding bk,
            KvBinding bv,
            int batches,
            int kvBatches,
            int qRows,
            int seqLen,
            int hd,
            float scale,
            int scaleMode) {
        WgpuRopeKvOps.ConsumedKvAppend ckv =
                b.ropeKvOps.tryTakePendingKvForFlash(
                        qRope,
                        bk.slice(),
                        bk.elemOffset(),
                        bk.batchStride(),
                        bk.seqStride(),
                        bv.slice(),
                        bv.elemOffset(),
                        bv.batchStride(),
                        bv.seqStride(),
                        batches,
                        kvBatches,
                        qRows,
                        seqLen,
                        hd);
        if (ckv == null) {
            return null;
        }
        try {
            int chunk = WgpuFastKernels.FLASH_DECODE_CHUNK;
            int nsplit = (seqLen + chunk - 1) / chunk;
            int rows = batches * qRows;
            GpuBufferPool.WgpuBufferHandle outH =
                    b.pool.allocateHandle((long) rows * hd * 4L, false);
            int nsplitCap = Math.max(nsplit, 64);
            GpuBufferPool.WgpuBufferHandle partH =
                    nsplit > 1
                            ? b.pool.allocateHandle((long) rows * nsplitCap * (hd + 2) * 4L, false)
                            : null;
            MemorySegment uni = WgpuContext.uniformScratch(80);
            uni.set(ValueLayout.JAVA_INT, 0L, batches);
            uni.set(ValueLayout.JAVA_INT, 4L, qRows);
            uni.set(ValueLayout.JAVA_INT, 8L, seqLen);
            uni.set(ValueLayout.JAVA_INT, 12L, hd);
            uni.set(ValueLayout.JAVA_INT, 16L, nsplit);
            uni.set(ValueLayout.JAVA_INT, 20L, ckv.ropeMode());
            uni.set(ValueLayout.JAVA_INT, 24L, ckv.qSrcElemOff());
            uni.set(ValueLayout.JAVA_INT, 28L, ckv.kSrcElemOff());
            uni.set(ValueLayout.JAVA_INT, 32L, ckv.vSrcElemOff());
            uni.set(ValueLayout.JAVA_INT, 36L, ckv.cosElemOff());
            uni.set(ValueLayout.JAVA_INT, 40L, ckv.sinElemOff());
            uni.set(ValueLayout.JAVA_INT, 44L, bk.elemOffset());
            uni.set(ValueLayout.JAVA_INT, 48L, bk.batchStride());
            uni.set(ValueLayout.JAVA_INT, 52L, bk.seqStride());
            uni.set(ValueLayout.JAVA_INT, 56L, bv.elemOffset());
            uni.set(ValueLayout.JAVA_INT, 60L, bv.batchStride());
            uni.set(ValueLayout.JAVA_INT, 64L, bv.seqStride());
            uni.set(ValueLayout.JAVA_INT, 68L, scaleMode);
            uni.set(ValueLayout.JAVA_FLOAT, 72L, scale);
            uni.set(ValueLayout.JAVA_INT, 76L, 0);
            WgpuContext.BindingSlice dstSlice =
                    partH != null
                            ? new WgpuContext.BindingSlice(partH.buffer(), 0L, partH.bucketBytes())
                            : new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes());
            WgpuContext.BindingSlice[] binds = {
                ckv.qSrcSlice(),
                ckv.kSrcSlice(),
                ckv.vSrcSlice(),
                ckv.cosSlice(),
                ckv.sinSlice(),
                bk.slice(),
                bv.slice(),
                dstSlice
            };
            b.ctx.dispatch(
                    b.pipelineFor(WgpuFastKernels.Kernel.FLASH_DECODE_ROPE_SPLIT),
                    uni,
                    binds,
                    nsplit,
                    batches,
                    1);
            if (partH != null) {
                MemorySegment cUni = WgpuContext.uniformScratch(64);
                cUni.set(ValueLayout.JAVA_INT, 0L, batches);
                cUni.set(ValueLayout.JAVA_INT, 4L, qRows);
                cUni.set(ValueLayout.JAVA_INT, 8L, seqLen);
                cUni.set(ValueLayout.JAVA_INT, 12L, hd);
                cUni.set(ValueLayout.JAVA_INT, 16L, nsplit);
                WgpuContext.BindingSlice[] cBinds = {
                    new WgpuContext.BindingSlice(partH.buffer(), 0L, partH.bucketBytes()),
                    new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes())
                };
                b.ctx.dispatch(
                        b.pipelineFor(WgpuFastKernels.Kernel.FLASH_DECODE_COMBINE),
                        cUni,
                        cBinds,
                        rows,
                        1,
                        1);
                partH.donateToPool();
            }
            return b.wrapGpuTensor(DType.FLOAT, q.shape(), outH);
        } finally {
            ckv.complete();
        }
    }

    private KvBinding tryResolveDirectKvBinding(Tensor kv, int rank) {
        if (kv.storage().gpuHandle() instanceof GpuBufferPool.WgpuBufferHandle wh && wh.isLive()) {
            long[] st = kv.strides();
            long inner = st[rank - 1];
            long seqSt = st[rank - 2];
            long batchSt = rank == 3 ? st[0] : 0L;
            if (inner == 1L
                    && seqSt >= 0L
                    && seqSt <= Integer.MAX_VALUE
                    && batchSt >= 0L
                    && batchSt <= Integer.MAX_VALUE) {
                long rawByteOff = kv.offset() * 4L;
                int remElem = b.remElemOffset(rawByteOff, 4, wh.bucketBytes());
                return new KvBinding(
                        new WgpuContext.BindingSlice(wh.buffer(), rawByteOff, wh.bucketBytes()),
                        remElem,
                        (int) batchSt,
                        (int) seqSt,
                        null);
            }
        }
        return null;
    }

    private KvBinding resolveKvBinding(Tensor kv, int rank, int seqLen, int hd) {
        KvBinding direct = tryResolveDirectKvBinding(kv, rank);
        if (direct != null) {
            return direct;
        }
        WgpuTensorBackend.DeviceView dv = b.ensureContigDeviceView(kv);
        return new KvBinding(dv.toBindingSlice(), dv.elemOffsetInBinding(), seqLen * hd, hd, dv);
    }
}
