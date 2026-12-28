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
        WgpuTensorBackend.DeviceView vm = mask != null ? b.ensureContigDeviceView(mask) : null;
        MemorySegment dummy = vm == null ? b.pool.dummyZeroBuffer() : null;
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
            uni.set(ValueLayout.JAVA_INT, 52L, vm != null ? 1 : 0);
            uni.set(ValueLayout.JAVA_INT, 56L, vm != null ? vm.elemOffsetInBinding() : 0);
            uni.set(ValueLayout.JAVA_INT, 60L, maskBatchStride);
            uni.set(ValueLayout.JAVA_INT, 64L, maskMStride);
            uni.set(ValueLayout.JAVA_INT, 68L, scaleMode);
            uni.set(ValueLayout.JAVA_FLOAT, 72L, scale);

            WgpuContext.BindingSlice[] binds = {
                vq.toBindingSlice(),
                bk.slice(),
                bv.slice(),
                vm != null ? vm.toBindingSlice() : new WgpuContext.BindingSlice(dummy, 0L, 16L),
                new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes())
            };
            b.dispatchRows(b.pipelineFor(kid), uni, binds, totalQ);
        }
        vq.releaseIfTemporary();
        bk.releaseIfTemporary();
        bv.releaseIfTemporary();
        if (vm != null) {
            vm.releaseIfTemporary();
        }
        return b.wrapGpuTensor(DType.FLOAT, qSh, outH);
    }

    private KvBinding resolveKvBinding(Tensor kv, int rank, int seqLen, int hd) {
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
                int remElem = b.remElemOffset(rawByteOff, 4);
                return new KvBinding(
                        new WgpuContext.BindingSlice(wh.buffer(), rawByteOff, wh.bucketBytes()),
                        remElem,
                        (int) batchSt,
                        (int) seqSt,
                        null);
            }
        }
        WgpuTensorBackend.DeviceView dv = b.ensureContigDeviceView(kv);
        return new KvBinding(dv.toBindingSlice(), dv.elemOffsetInBinding(), seqLen * hd, hd, dv);
    }
}
