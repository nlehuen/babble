package org.babblelang.gpu.wgpu;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import org.babblelang.runtime.tensor.DType;
import org.babblelang.runtime.tensor.GpuBufferHandle;
import org.babblelang.runtime.tensor.Tensor;
import org.babblelang.runtime.tensor.TensorStorage;

/**
 * Lazy single-token RoPE + dual KV-cache {@code sliceUpdate} fusion ({@code BIP092-D9}, {@code
 * BIP092-D13}): collapses the 4 per-layer decode dispatches ({@code qRot = rope(q)}, {@code kRot =
 * rope(k)}, {@code kCache[pos] = kRot}, {@code vCache[pos] = v}) into a single {@link
 * #ROPE_Q_KV_APPEND_WGSL} kernel launch with zero intermediate {@code kRot} buffer allocation.
 */
final class WgpuRopeKvOps {

    static final String ROPE_Q_KV_APPEND_WGSL =
            """
            struct Params {
                q_len: u32,
                kv_len: u32,
                total_len: u32,
                wg_stride: u32,
                d: u32,
                mode: u32,
                off_q: u32,
                off_k: u32,
                off_v: u32,
                off_cos: u32,
                off_sin: u32,
                dst_kv_off: u32,
            }
            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> q_src: array<f32>;
            @group(0) @binding(2) var<storage, read> k_src: array<f32>;
            @group(0) @binding(3) var<storage, read> v_src: array<f32>;
            @group(0) @binding(4) var<storage, read> cos_buf: array<f32>;
            @group(0) @binding(5) var<storage, read> sin_buf: array<f32>;
            @group(0) @binding(6) var<storage, read_write> q_out: array<f32>;
            @group(0) @binding(7) var<storage, read_write> k_cache: array<f32>;
            @group(0) @binding(8) var<storage, read_write> v_cache: array<f32>;

            fn rope_elem_q(idx: u32, d: u32, mode: u32) -> f32 {
                let c = idx % d;
                let row = idx - c;
                let cs = cos_buf[params.off_cos + c];
                let sn = sin_buf[params.off_sin + c];
                let x = q_src[params.off_q + idx];
                var sw: f32;
                if (mode == 1u) {
                    let s = q_src[params.off_q + row + (c ^ 1u)];
                    sw = select(s, -s, (c & 1u) == 0u);
                } else {
                    let half = d >> 1u;
                    let first = c < half;
                    let s = q_src[params.off_q + row + select(c - half, c + half, first)];
                    sw = select(s, -s, first);
                }
                return x * cs + sw * sn;
            }

            fn rope_elem_k(idx: u32, d: u32, mode: u32) -> f32 {
                let c = idx % d;
                let row = idx - c;
                let cs = cos_buf[params.off_cos + c];
                let sn = sin_buf[params.off_sin + c];
                let x = k_src[params.off_k + idx];
                var sw: f32;
                if (mode == 1u) {
                    let s = k_src[params.off_k + row + (c ^ 1u)];
                    sw = select(s, -s, (c & 1u) == 0u);
                } else {
                    let half = d >> 1u;
                    let first = c < half;
                    let s = k_src[params.off_k + row + select(c - half, c + half, first)];
                    sw = select(s, -s, first);
                }
                return x * cs + sw * sn;
            }

            @compute @workgroup_size(256, 1, 1)
            fn main(@builtin(global_invocation_id) gid: vec3<u32>) {
                let i = gid.x + gid.y * params.wg_stride;
                if (i >= params.total_len) {
                    return;
                }
                let q_len = params.q_len;
                if (i < q_len) {
                    q_out[i] = rope_elem_q(i, params.d, params.mode);
                    return;
                }
                let j = i - q_len;
                let kv_len = params.kv_len;
                if (j < kv_len) {
                    k_cache[params.dst_kv_off + j] = rope_elem_k(j, params.d, params.mode);
                    return;
                }
                let vj = j - kv_len;
                v_cache[params.dst_kv_off + vj] = v_src[params.off_v + vj];
            }
            """;

    static final String SINGLE_ROPE_WGSL =
            """
            struct Params {
                len: u32,
                wg_stride: u32,
                d: u32,
                mode: u32,
                off_x: u32,
                off_cos: u32,
                off_sin: u32,
                dst_off: u32,
            }
            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> x_src: array<f32>;
            @group(0) @binding(2) var<storage, read> cos_buf: array<f32>;
            @group(0) @binding(3) var<storage, read> sin_buf: array<f32>;
            @group(0) @binding(4) var<storage, read_write> out_buf: array<f32>;

            @compute @workgroup_size(256, 1, 1)
            fn main(@builtin(global_invocation_id) gid: vec3<u32>) {
                let i = gid.x + gid.y * params.wg_stride;
                if (i >= params.len) {
                    return;
                }
                let d = params.d;
                let c = i % d;
                let row = i - c;
                let cs = cos_buf[params.off_cos + c];
                let sn = sin_buf[params.off_sin + c];
                let x = x_src[params.off_x + i];
                var sw: f32;
                if (params.mode == 1u) {
                    let s = x_src[params.off_x + row + (c ^ 1u)];
                    sw = select(s, -s, (c & 1u) == 0u);
                } else {
                    let half = d >> 1u;
                    let first = c < half;
                    let s = x_src[params.off_x + row + select(c - half, c + half, first)];
                    sw = select(s, -s, first);
                }
                out_buf[params.dst_off + i] = x * cs + sw * sn;
            }
            """;

    private final WgpuTensorBackend b;
    private LazyRopeHandle prevLazyRope;
    private LazyRopeHandle lastLazyRope;
    private PendingKUpdate pendingK;
    private PendingKvAppend pendingKv;
    private boolean flushing;
    private MemorySegment dummyRwScratch = MemorySegment.NULL;

    WgpuRopeKvOps(WgpuTensorBackend backend) {
        this.b = backend;
    }

    private synchronized MemorySegment dummyRwScratchBuffer() {
        if (WgpuContext.isNull(dummyRwScratch)) {
            dummyRwScratch =
                    b.ctx.createRawBuffer(16L, WgpuFfmBindings.WGPU_BUFFER_USAGE_DEVICE_STORAGE);
            if (WgpuContext.isNull(dummyRwScratch)) {
                throw new OutOfMemoryError("Failed to allocate WebGPU scratch storage buffer");
            }
            b.pool.recordExternalBytes(16L);
        }
        return dummyRwScratch;
    }

    synchronized void destroyScratch() {
        if (!WgpuContext.isNull(dummyRwScratch)) {
            b.ctx.destroyRawBuffer(dummyRwScratch);
            b.pool.recordExternalBytes(-16L);
            dummyRwScratch = MemorySegment.NULL;
        }
    }

    /**
     * Recognizes {@code heads * cosRow + pairSwap(heads) * sinRow} over a 2D {@code [H, D]} head
     * slice and returns a zero-dispatch {@link LazyRopeHandle}.
     */
    synchronized Tensor tryCreateLazyRope(
            WgpuBatchOps.BroadcastView[] views,
            float[] sVals,
            boolean[] isScalar,
            String[] ops,
            int[] leftRefs,
            int[] rightRefs,
            int[] thirdRefs,
            boolean[] isUnary,
            int[] outShape,
            int len) {
        if (b.ctx.maxStorageBindings() < 8
                || outShape.length != 2
                || views.length != 4
                || sVals.length != 0
                || isScalar.length != 4
                || ops.length != 3
                || isUnary[0]
                || isUnary[1]
                || isUnary[2]
                || !"MUL".equals(ops[0])
                || !"MUL".equals(ops[1])
                || !"ADD".equals(ops[2])) {
            return null;
        }
        if (thirdRefs != null
                && thirdRefs.length >= 3
                && (thirdRefs[0] >= 0 || thirdRefs[1] >= 0 || thirdRefs[2] >= 0)) {
            return null;
        }
        boolean addMatches =
                (leftRefs[2] == 4 && rightRefs[2] == 5) || (leftRefs[2] == 5 && rightRefs[2] == 4);
        if (!addMatches) {
            return null;
        }
        int d = outShape[1];
        if (d < 2 || (d & 1) != 0 || outShape[0] <= 0 || outShape[0] * d != len) {
            return null;
        }
        for (boolean sc : isScalar) {
            if (sc) {
                return null;
            }
        }
        // Match one MUL as (heads, cos) and the other MUL as (pairSwap(heads), sin).
        int[] mulA = {leftRefs[0], rightRefs[0]};
        int[] mulB = {leftRefs[1], rightRefs[1]};
        LazyRopeHandle h = tryMatchMulPair(views, mulA, mulB, len, d);
        if (h == null) {
            h = tryMatchMulPair(views, mulB, mulA, len, d);
        }
        if (h == null) {
            return null;
        }
        for (WgpuBatchOps.BroadcastView v : views) {
            v.releaseIfTemporary();
        }
        this.prevLazyRope = this.lastLazyRope;
        this.lastLazyRope = h;
        return Tensor.wrapStorage(TensorStorage.wrapGpuBuffer(DType.FLOAT, len, h), outShape);
    }

    private LazyRopeHandle tryMatchMulPair(
            WgpuBatchOps.BroadcastView[] views, int[] cosMul, int[] sinMul, int len, int d) {
        int iSwap = views[sinMul[0]].pairSwapMode() != 0 ? sinMul[0] : sinMul[1];
        int iSin = iSwap == sinMul[0] ? sinMul[1] : sinMul[0];
        WgpuBatchOps.BroadcastView vP = views[iSwap];
        WgpuBatchOps.BroadcastView vS = views[iSin];
        if (vP.isBroadcast() || vP.pairSwapMode() == 0 || vP.pairSwapD() != d) {
            return null;
        }
        int c0 = cosMul[0];
        boolean c0MatchesSwap =
                !views[c0].isSpecial()
                        && views[c0].slice().buffer().equals(vP.slice().buffer())
                        && views[c0].elemOffset() == vP.elemOffset();
        int iHeads = c0MatchesSwap ? c0 : cosMul[1];
        int iCos = iHeads == c0 ? cosMul[1] : c0;
        WgpuBatchOps.BroadcastView vH = views[iHeads];
        WgpuBatchOps.BroadcastView vC = views[iCos];
        boolean validCos =
                vC.pairSwapMode() == 0
                        && (vC.isBroadcast() ? (vC.group() == len && vC.inner() == d) : len == d);
        boolean validSin =
                vS.pairSwapMode() == 0
                        && (vS.isBroadcast() ? (vS.group() == len && vS.inner() == d) : len == d);
        if (vH.isSpecial()
                || vH.fallback() == null
                || vH.fallback().temporary()
                || vH.fallback().handle() == null
                || !vH.fallback().handle().isLive()
                || !validCos
                || !validSin) {
            return null;
        }
        if (!vH.slice().buffer().equals(vP.slice().buffer())
                || vH.elemOffset() != vP.elemOffset()) {
            return null;
        }
        return new LazyRopeHandle(
                vH.fallback().handle(),
                vH.slice(),
                vH.elemOffset(),
                vC.slice(),
                vC.elemOffset(),
                vS.slice(),
                vS.elemOffset(),
                len,
                d,
                vP.pairSwapMode());
    }

    /** Flushes any stashed KV-cache RoPE/append update before an unrelated operation runs. */
    synchronized void flushPendingK() {
        if (flushing || (pendingK == null && pendingKv == null)) {
            return;
        }
        flushing = true;
        PendingKUpdate pk = pendingK;
        PendingKvAppend pkv = pendingKv;
        pendingK = null;
        pendingKv = null;
        try {
            if (pk != null) {
                pk.kRope.dispatchInto(pk.kCacheH, pk.pos * pk.kvLen);
            }
            if (pkv != null) {
                try {
                    dispatchFusedAppendSlices(pkv.pk, pkv.vCacheH, pkv.vSrcSlice, pkv.vSrcElemOff);
                } finally {
                    pkv.releaseExtraPins();
                }
            }
        } finally {
            flushing = false;
        }
    }

    /**
     * Intercepts {@code kCache.sliceUpdate(0, pos, kRot)} and the immediately following {@code
     * vCache.sliceUpdate(0, pos, vFlat)} to fuse {@code qRot + kRot + kWrite + vWrite} into one
     * dispatch.
     */
    synchronized Tensor tryInterceptSliceUpdate(
            Tensor target,
            int ax,
            int start,
            int vAx,
            long inner,
            Tensor value,
            boolean reuseFirstUnique) {
        if (!reuseFirstUnique
                || ax != 0
                || vAx != 1
                || inner <= 0L
                || inner > Integer.MAX_VALUE
                || !target.isContiguous()
                || target.offset() != 0L
                || !target.canReuseGpuInPlace()
                || !(target.storage().gpuHandle() instanceof GpuBufferPool.WgpuBufferHandle dstH)
                || !dstH.isLive()) {
            flushPendingK();
            return null;
        }
        int kvLen = (int) inner;

        // Phase 1: kCache.sliceUpdate(0, pos, LazyRopeHandle)
        if (value.isContiguous()
                && value.offset() == 0L
                && value.size() == kvLen
                && value.storage().gpuHandle() instanceof LazyRopeHandle kRope
                && kRope.canConsumeDirect()
                && !dstH.buffer().equals(kRope.srcSlice.buffer())) {
            flushPendingK();
            LazyRopeHandle other = (kRope == lastLazyRope) ? prevLazyRope : lastLazyRope;
            LazyRopeHandle qCand =
                    (other != null
                                    && other != kRope
                                    && other.canConsumeDirect()
                                    && other.matchesTrig(kRope)
                                    && !dstH.buffer().equals(other.srcSlice.buffer()))
                            ? other
                            : null;
            this.prevLazyRope = null;
            this.lastLazyRope = null;
            this.pendingK = new PendingKUpdate(dstH, start, kvLen, kRope, qCand);
            target.storage().invalidateHostArrayForGpuWrite();
            return target;
        }

        // Phase 2: vCache.sliceUpdate(0, pos, vFlat) immediately after pendingK
        if (pendingK != null
                && start == pendingK.pos
                && kvLen == pendingK.kvLen
                && !dstH.buffer().equals(pendingK.kCacheH.buffer())
                && value.isContiguous()
                && value.size() == kvLen
                && !(value.storage().gpuHandle() instanceof LazyRopeHandle)) {
            PendingKUpdate pk = pendingK;
            pendingK = null;
            flushing = true;
            WgpuTensorBackend.DeviceView vv;
            try {
                vv = b.ensureContigDeviceView(value);
            } finally {
                flushing = false;
            }
            if (vv.buffer().equals(pk.kCacheH.buffer()) || vv.buffer().equals(dstH.buffer())) {
                pk.kRope.dispatchInto(pk.kCacheH, pk.pos * pk.kvLen);
                vv.releaseIfTemporary();
                return null;
            }
            boolean canDeferToFlash =
                    !vv.temporary()
                            && vv.handle() != null
                            && vv.handle().isLive()
                            && pk.qRope != null
                            && pk.qRope.canConsumeDirect()
                            && (pk.kRope.d & 7) == 0
                            && pk.kRope.d <= WgpuFastKernels.FLASH_DECODE_MAX_D
                            && b.ctx.hasUniformSubgroup32()
                            && b.ctx.maxStorageBindings() >= 8
                            && !pk.qRope.srcSlice.buffer().equals(pk.kCacheH.buffer())
                            && !pk.qRope.srcSlice.buffer().equals(dstH.buffer())
                            && !"false"
                                    .equalsIgnoreCase(
                                            System.getProperty(
                                                    "babble.wgpu.fuseRopeFlash", "true"));
            if (canDeferToFlash) {
                vv.handle().addPin();
                pk.kCacheH.addPin();
                dstH.addPin();
                this.pendingKv =
                        new PendingKvAppend(
                                pk,
                                dstH,
                                vv.handle(),
                                vv.toBindingSlice(),
                                vv.elemOffsetInBinding());
                target.storage().invalidateHostArrayForGpuWrite();
                return target;
            }
            dispatchFusedAppendSlices(pk, dstH, vv.toBindingSlice(), vv.elemOffsetInBinding());
            vv.releaseIfTemporary();
            target.storage().invalidateHostArrayForGpuWrite();
            return target;
        }

        flushPendingK();
        return null;
    }

    private void dispatchFusedAppendSlices(
            PendingKUpdate pk,
            GpuBufferPool.WgpuBufferHandle vCacheH,
            WgpuContext.BindingSlice vSlice,
            int vElemOff) {
        LazyRopeHandle qRope = pk.qRope;
        boolean fuseQ =
                qRope != null
                        && qRope.canConsumeDirect()
                        && !qRope.srcSlice.buffer().equals(pk.kCacheH.buffer())
                        && !qRope.srcSlice.buffer().equals(vCacheH.buffer());
        int qLen = fuseQ ? qRope.len : 0;
        int kvLen = pk.kvLen;
        int totalLen = qLen + 2 * kvLen;
        GpuBufferPool.WgpuBufferHandle qOutH =
                fuseQ ? b.pool.allocateHandle((long) qLen * 4L, false) : null;
        MemorySegment dummyRead = b.pool.dummyZeroBuffer();
        MemorySegment dummyWrite = fuseQ ? MemorySegment.NULL : dummyRwScratchBuffer();
        try {
            MemorySegment uni = WgpuContext.uniformScratch(48);
            uni.set(ValueLayout.JAVA_INT, 0L, qLen);
            uni.set(ValueLayout.JAVA_INT, 4L, kvLen);
            uni.set(ValueLayout.JAVA_INT, 8L, totalLen);
            uni.set(ValueLayout.JAVA_INT, 12L, WgpuTensorBackend.WG_STRIDE_1D);
            uni.set(ValueLayout.JAVA_INT, 16L, pk.kRope.d);
            uni.set(ValueLayout.JAVA_INT, 20L, pk.kRope.mode);
            uni.set(ValueLayout.JAVA_INT, 24L, fuseQ ? qRope.srcElemOff : 0);
            uni.set(ValueLayout.JAVA_INT, 28L, pk.kRope.srcElemOff);
            uni.set(ValueLayout.JAVA_INT, 32L, vElemOff);
            uni.set(ValueLayout.JAVA_INT, 36L, pk.kRope.cosElemOff);
            uni.set(ValueLayout.JAVA_INT, 40L, pk.kRope.sinElemOff);
            uni.set(ValueLayout.JAVA_INT, 44L, pk.pos * kvLen);
            WgpuContext.BindingSlice[] binds = {
                fuseQ ? qRope.srcSlice : new WgpuContext.BindingSlice(dummyRead, 0L, 16L),
                pk.kRope.srcSlice,
                vSlice,
                pk.kRope.cosSlice,
                pk.kRope.sinSlice,
                fuseQ
                        ? new WgpuContext.BindingSlice(qOutH.buffer(), 0L, qOutH.bucketBytes())
                        : new WgpuContext.BindingSlice(dummyWrite, 0L, 16L),
                new WgpuContext.BindingSlice(pk.kCacheH.buffer(), 0L, pk.kCacheH.bucketBytes()),
                new WgpuContext.BindingSlice(vCacheH.buffer(), 0L, vCacheH.bucketBytes())
            };
            b.dispatch1D(
                    b.ctx.getOrCompileNamed(
                            "fast:ROPE_Q_KV_APPEND_F32",
                            "ROPE_Q_KV_APPEND_F32",
                            ROPE_Q_KV_APPEND_WGSL),
                    uni,
                    binds,
                    totalLen);
        } finally {
            pk.kRope.markConsumedInPlace();
            if (fuseQ) {
                qRope.markMaterialized(qOutH);
            }
        }
    }

    record ConsumedKvAppend(
            WgpuContext.BindingSlice qSrcSlice,
            int qSrcElemOff,
            WgpuContext.BindingSlice kSrcSlice,
            int kSrcElemOff,
            WgpuContext.BindingSlice vSrcSlice,
            int vSrcElemOff,
            WgpuContext.BindingSlice cosSlice,
            int cosElemOff,
            WgpuContext.BindingSlice sinSlice,
            int sinElemOff,
            int ropeMode,
            PendingKvAppend raw) {
        void complete() {
            try {
                raw.pk.kRope.markConsumedInPlace();
                raw.pk.qRope.markConsumedInPlace();
            } finally {
                raw.releaseExtraPins();
            }
        }
    }

    synchronized ConsumedKvAppend tryTakePendingKvForFlash(
            LazyRopeHandle qRope,
            WgpuContext.BindingSlice kSlice,
            int kElemOff,
            int kBatchStride,
            int kSeqStride,
            WgpuContext.BindingSlice vSlice,
            int vElemOff,
            int vBatchStride,
            int vSeqStride,
            int batches,
            int kvBatches,
            int qRows,
            int seqLen,
            int hd) {
        PendingKvAppend p = pendingKv;
        if (p == null) {
            return null;
        }
        LazyRopeHandle kr = p.pk.kRope;
        long expectedTailBytes = (long) p.pk.pos * p.pk.kvLen * 4L;
        boolean match =
                batches == kvBatches
                        && p.pk.qRope == qRope
                        && qRope.canConsumeDirect()
                        && kr.canConsumeDirect()
                        && p.vSrcHandle.isLive()
                        && p.pk.kCacheH.isLive()
                        && p.vCacheH.isLive()
                        && qRope.len == batches * qRows * hd
                        && p.pk.kvLen == batches * hd
                        && kr.d == hd
                        && (kElemOff & 3) == 0
                        && (kBatchStride & 3) == 0
                        && (kSeqStride & 3) == 0
                        && (vElemOff & 3) == 0
                        && (vBatchStride & 3) == 0
                        && (vSeqStride & 3) == 0
                        && kBatchStride == hd
                        && vBatchStride == hd
                        && kSeqStride == p.pk.kvLen
                        && vSeqStride == p.pk.kvLen
                        && kSlice.buffer().equals(p.pk.kCacheH.buffer())
                        && vSlice.buffer().equals(p.vCacheH.buffer())
                        && kSlice.rawByteOffset() + (long) (seqLen - 1) * kSeqStride * 4L
                                == expectedTailBytes
                        && vSlice.rawByteOffset() + (long) (seqLen - 1) * vSeqStride * 4L
                                == expectedTailBytes;
        if (!match) {
            return null;
        }
        pendingKv = null;
        return new ConsumedKvAppend(
                qRope.srcSlice,
                qRope.srcElemOff,
                kr.srcSlice,
                kr.srcElemOff,
                p.vSrcSlice,
                p.vSrcElemOff,
                kr.cosSlice,
                kr.cosElemOff,
                kr.sinSlice,
                kr.sinElemOff,
                kr.mode,
                p);
    }

    private record PendingKvAppend(
            PendingKUpdate pk,
            GpuBufferPool.WgpuBufferHandle vCacheH,
            GpuBufferPool.WgpuBufferHandle vSrcHandle,
            WgpuContext.BindingSlice vSrcSlice,
            int vSrcElemOff) {
        void releaseExtraPins() {
            vSrcHandle.releasePin();
            pk.kCacheH.releasePin();
            vCacheH.releasePin();
        }
    }

    private record PendingKUpdate(
            GpuBufferPool.WgpuBufferHandle kCacheH,
            int pos,
            int kvLen,
            LazyRopeHandle kRope,
            LazyRopeHandle qRope) {}

    final class LazyRopeHandle implements GpuBufferHandle {
        final GpuBufferPool.WgpuBufferHandle srcHandle;
        final WgpuContext.BindingSlice srcSlice;
        final int srcElemOff;
        final WgpuContext.BindingSlice cosSlice;
        final int cosElemOff;
        final WgpuContext.BindingSlice sinSlice;
        final int sinElemOff;
        final int len;
        final int d;
        final int mode;

        private GpuBufferPool.WgpuBufferHandle materialized;
        private boolean consumedInPlace;
        private boolean srcPinReleased;
        private boolean donateDeferred;
        private volatile boolean released;

        LazyRopeHandle(
                GpuBufferPool.WgpuBufferHandle srcHandle,
                WgpuContext.BindingSlice srcSlice,
                int srcElemOff,
                WgpuContext.BindingSlice cosSlice,
                int cosElemOff,
                WgpuContext.BindingSlice sinSlice,
                int sinElemOff,
                int len,
                int d,
                int mode) {
            this.srcHandle = srcHandle;
            this.srcSlice = srcSlice;
            this.srcElemOff = srcElemOff;
            this.cosSlice = cosSlice;
            this.cosElemOff = cosElemOff;
            this.sinSlice = sinSlice;
            this.sinElemOff = sinElemOff;
            this.len = len;
            this.d = d;
            this.mode = mode;
            srcHandle.addPin();
        }

        boolean matchesTrig(LazyRopeHandle other) {
            return d == other.d
                    && mode == other.mode
                    && cosElemOff == other.cosElemOff
                    && sinElemOff == other.sinElemOff
                    && cosSlice.buffer().equals(other.cosSlice.buffer())
                    && sinSlice.buffer().equals(other.sinSlice.buffer());
        }

        synchronized boolean canConsumeDirect() {
            return !released && !consumedInPlace && materialized == null && srcHandle.isLive();
        }

        private void releaseSrcPinOnce() {
            if (!srcPinReleased) {
                srcPinReleased = true;
                srcHandle.releasePin();
            }
        }

        synchronized void markConsumedInPlace() {
            consumedInPlace = true;
            if (donateDeferred) {
                released = true;
            }
            releaseSrcPinOnce();
        }

        synchronized void markMaterialized(GpuBufferPool.WgpuBufferHandle outH) {
            this.materialized = outH;
            releaseSrcPinOnce();
            if (released) {
                outH.tryDonateConsumed();
            }
        }

        synchronized void dispatchInto(GpuBufferPool.WgpuBufferHandle dstH, int dstElemOff) {
            if (consumedInPlace || materialized != null) {
                return;
            }
            consumedInPlace = true;
            if (donateDeferred) {
                released = true;
            }
            runSingleRope(dstH, dstElemOff);
            releaseSrcPinOnce();
        }

        GpuBufferPool.WgpuBufferHandle materializeGpu() {
            flushPendingK();
            synchronized (this) {
                if (materialized != null && materialized.isLive()) {
                    return materialized;
                }
                if (consumedInPlace || !srcHandle.isLive()) {
                    throw new IllegalStateException("LazyRope GPU buffer already consumed");
                }
                GpuBufferPool.WgpuBufferHandle outH = b.pool.allocateHandle((long) len * 4L, false);
                runSingleRope(outH, 0);
                this.materialized = outH;
                releaseSrcPinOnce();
                return outH;
            }
        }

        private void runSingleRope(GpuBufferPool.WgpuBufferHandle dstH, int dstElemOff) {
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment uni = arena.allocate(32L, 8L);
                uni.set(ValueLayout.JAVA_INT, 0L, len);
                uni.set(ValueLayout.JAVA_INT, 4L, WgpuTensorBackend.WG_STRIDE_1D);
                uni.set(ValueLayout.JAVA_INT, 8L, d);
                uni.set(ValueLayout.JAVA_INT, 12L, mode);
                uni.set(ValueLayout.JAVA_INT, 16L, srcElemOff);
                uni.set(ValueLayout.JAVA_INT, 20L, cosElemOff);
                uni.set(ValueLayout.JAVA_INT, 24L, sinElemOff);
                uni.set(ValueLayout.JAVA_INT, 28L, dstElemOff);
                WgpuContext.BindingSlice[] binds = {
                    srcSlice,
                    cosSlice,
                    sinSlice,
                    new WgpuContext.BindingSlice(dstH.buffer(), 0L, dstH.bucketBytes())
                };
                b.dispatch1D(
                        b.ctx.getOrCompileNamed(
                                "fast:SINGLE_ROPE_F32", "SINGLE_ROPE_F32", SINGLE_ROPE_WGSL),
                        uni,
                        binds,
                        len);
            }
        }

        @Override
        public Object materializeHostArray(DType dtype, int length) {
            return materializeGpu().materializeHostArray(dtype, length);
        }

        @Override
        public synchronized boolean isLive() {
            if (released) {
                return false;
            }
            if (materialized != null) {
                return materialized.isLive();
            }
            return !consumedInPlace && srcHandle.isLive();
        }

        @Override
        public void donateToPool() {
            synchronized (WgpuRopeKvOps.this) {
                if ((pendingK != null && (pendingK.kRope == this || pendingK.qRope == this))
                        || (pendingKv != null
                                && (pendingKv.pk.kRope == this || pendingKv.pk.qRope == this))) {
                    synchronized (this) {
                        donateDeferred = true;
                    }
                    return;
                }
            }
            synchronized (this) {
                if (!released) {
                    released = true;
                    if (materialized != null) {
                        materialized.tryDonateConsumed();
                    }
                    releaseSrcPinOnce();
                }
            }
        }
    }
}
