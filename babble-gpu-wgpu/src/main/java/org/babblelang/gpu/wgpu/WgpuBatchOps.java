package org.babblelang.gpu.wgpu;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import org.babblelang.gpu.wgsl.WgslCompiledShader;
import org.babblelang.gpu.wgsl.WgslFusedKernelGen;
import org.babblelang.runtime.tensor.DType;
import org.babblelang.runtime.tensor.GpuBufferHandle;
import org.babblelang.runtime.tensor.StorageFormat;
import org.babblelang.runtime.tensor.Tensor;
import org.babblelang.runtime.tensor.TensorStorage;

/**
 * Batched GPU fast paths for {@link WgpuDenseOps} ({@code BIP092-D9}, {@code BIP092-D13}):
 *
 * <ul>
 *   <li>Coalesced axis-0 {@code [D, B]} column-wise {@code RMSNorm}, {@code AddRmsNorm}, and
 *       dual-output {@code AddRmsNormPair} (eliminating full-matrix activation transposes).
 *   <li>Zero-copy periodic-broadcast inputs inside fused {@code f32} elementwise DAGs (eliminating
 *       {@code CONTIGUOUS_32} broadcast materializations for RoPE tables, biases, and norms).
 *   <li>{@code O(N * D)} pair-swap dispatch when multiplying by a constant signed RoPE permutation
 *       matrix {@code [D, D]}.
 * </ul>
 */
final class WgpuBatchOps {

    private static final long MAX_CACHED_HOST_ELEMS = 16_777_216L;

    private final WgpuTensorBackend b;
    private final Map<TensorStorage, Integer> pairSwapCache =
            Collections.synchronizedMap(new WeakHashMap<>());

    WgpuBatchOps(WgpuTensorBackend backend) {
        this.b = backend;
    }

    /**
     * Uploads a host-backed {@link StorageFormat#DENSE_ARRAY} storage once and caches its {@link
     * GpuBufferPool.WgpuBufferHandle} on {@code st}, or returns {@code st}'s existing live handle.
     */
    GpuBufferPool.WgpuBufferHandle ensureBackingHandle(TensorStorage st, DType dt) {
        if (st.gpuHandle() instanceof GpuBufferPool.WgpuBufferHandle wh && wh.isLive()) {
            return wh;
        }
        if (st.format() == StorageFormat.DENSE_ARRAY
                && st.hasHostArray()
                && st.elementCount() > 0L
                && st.elementCount() <= MAX_CACHED_HOST_ELEMS) {
            GpuBufferPool.WgpuBufferHandle up =
                    b.pool.uploadJavaArray(dt, st.backingArray(), 0, (int) st.elementCount());
            GpuBufferHandle winner = st.cacheOrGetGpuHandle(up);
            if (winner instanceof GpuBufferPool.WgpuBufferHandle wh) {
                if (wh != up) {
                    up.donateToPool();
                }
                return wh;
            }
            return up;
        }
        return null;
    }

    // --- Coalesced Axis-0 [D, B] RMSNorm / AddRmsNorm / AddRmsNormPair ---

    private static boolean isAxis0Rank2Norm(Tensor x, int[] axes, boolean keepDims) {
        return x.dtype() == DType.FLOAT
                && x.rank() == 2
                && keepDims
                && axes != null
                && axes.length == 1
                && WgpuTensorBackend.normalizeAxis(axes[0], 2) == 0;
    }

    private void dispatchColNorm(
            WgpuFastKernels.Kernel kernel,
            MemorySegment uni,
            WgpuContext.BindingSlice[] binds,
            int cols) {
        int groups = (cols + WgpuFastKernels.COL_NORM_TILE - 1) / WgpuFastKernels.COL_NORM_TILE;
        int maxWg = Math.min(65_535, b.ctx.maxWorkgroupsPerDim());
        int gx = Math.min(groups, maxWg);
        int gy = (groups + gx - 1) / gx;
        uni.set(ValueLayout.JAVA_INT, 8L, gx);
        b.ctx.dispatch(b.pipelineFor(kernel), uni, binds, gx, gy, 1);
    }

    Tensor tryRmsNormAxis0(
            Tensor x,
            Tensor weight,
            double eps,
            int[] axes,
            boolean keepDims,
            boolean addsOne,
            boolean divMode) {
        if (!isAxis0Rank2Norm(x, axes, keepDims)) {
            return null;
        }
        int[] sh = x.shape();
        int rows = sh[0];
        int cols = sh[1];
        long size = x.size();
        if (rows <= 0 || cols <= 0 || size > Integer.MAX_VALUE) {
            return null;
        }
        if (weight != null && (weight.dtype() != DType.FLOAT || weight.size() != rows)) {
            return null;
        }
        WgpuTensorBackend.DeviceView vx = b.ensureContigDeviceView(x);
        WgpuTensorBackend.DeviceView vw = weight != null ? b.ensureContigDeviceView(weight) : null;
        GpuBufferPool.WgpuBufferHandle outH = b.pool.allocateHandle(size * 4L, false);
        int flags = (vw != null ? 1 : 0) | (addsOne ? 2 : 0) | (divMode ? 4 : 0);
        MemorySegment dummy = vw == null ? b.pool.dummyZeroBuffer() : null;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment uni = arena.allocate(32L, 8L);
            uni.fill((byte) 0);
            uni.set(ValueLayout.JAVA_INT, 0L, rows);
            uni.set(ValueLayout.JAVA_INT, 4L, cols);
            uni.set(ValueLayout.JAVA_INT, 12L, flags);
            uni.set(ValueLayout.JAVA_INT, 16L, vx.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 20L, vw != null ? vw.elemOffsetInBinding() : 0);
            uni.set(ValueLayout.JAVA_FLOAT, 28L, (float) eps);
            WgpuContext.BindingSlice[] binds = {
                vx.toBindingSlice(),
                vw != null ? vw.toBindingSlice() : new WgpuContext.BindingSlice(dummy, 0L, 16L),
                new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes())
            };
            dispatchColNorm(WgpuFastKernels.Kernel.RMS_NORM_COL_F32, uni, binds, cols);
        }
        vx.releaseIfTemporary();
        if (vw != null) {
            vw.releaseIfTemporary();
        }
        return b.wrapGpuTensor(DType.FLOAT, sh, outH);
    }

    Tensor tryAddRmsNormAxis0(
            Tensor x,
            Tensor r,
            Tensor weight,
            double eps,
            int[] axes,
            boolean keepDims,
            boolean addsOne,
            boolean divMode,
            boolean reuseX) {
        if (!isAxis0Rank2Norm(x, axes, keepDims)
                || r.dtype() != DType.FLOAT
                || !Arrays.equals(x.shape(), r.shape())) {
            return null;
        }
        int[] sh = x.shape();
        int rows = sh[0];
        int cols = sh[1];
        long size = x.size();
        if (rows <= 0 || cols <= 0 || size > Integer.MAX_VALUE) {
            return null;
        }
        if (weight != null && (weight.dtype() != DType.FLOAT || weight.size() != rows)) {
            return null;
        }
        WgpuTensorBackend.DeviceView vx = b.ensureContigDeviceView(x);
        WgpuTensorBackend.DeviceView vr = b.ensureContigDeviceView(r);
        WgpuTensorBackend.DeviceView vw = weight != null ? b.ensureContigDeviceView(weight) : null;
        GpuBufferPool.WgpuBufferHandle outH = b.pool.allocateHandle(size * 4L, false);
        int flags = (vw != null ? 1 : 0) | (addsOne ? 2 : 0) | (divMode ? 4 : 0);
        MemorySegment dummy = vw == null ? b.pool.dummyZeroBuffer() : null;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment uni = arena.allocate(32L, 8L);
            uni.fill((byte) 0);
            uni.set(ValueLayout.JAVA_INT, 0L, rows);
            uni.set(ValueLayout.JAVA_INT, 4L, cols);
            uni.set(ValueLayout.JAVA_INT, 12L, flags);
            uni.set(ValueLayout.JAVA_INT, 16L, vx.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 20L, vr.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 24L, vw != null ? vw.elemOffsetInBinding() : 0);
            uni.set(ValueLayout.JAVA_FLOAT, 28L, (float) eps);
            WgpuContext.BindingSlice[] binds = {
                vx.toBindingSlice(),
                vr.toBindingSlice(),
                vw != null ? vw.toBindingSlice() : new WgpuContext.BindingSlice(dummy, 0L, 16L),
                new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes())
            };
            dispatchColNorm(WgpuFastKernels.Kernel.ADD_RMS_NORM_COL_F32, uni, binds, cols);
        }
        vx.releaseIfTemporary();
        vr.releaseIfTemporary();
        if (vw != null) {
            vw.releaseIfTemporary();
        }
        b.maybeDonateUniqueInput(x, reuseX);
        return b.wrapGpuTensor(DType.FLOAT, sh, outH);
    }

    Tensor[] tryAddRmsNormPairAxis0(
            Tensor x,
            Tensor r,
            Tensor weight,
            double eps,
            int[] axes,
            boolean keepDims,
            boolean addsOne,
            boolean divMode,
            boolean reuseX,
            boolean reuseR) {
        if (!isAxis0Rank2Norm(x, axes, keepDims)
                || r.dtype() != DType.FLOAT
                || !Arrays.equals(x.shape(), r.shape())) {
            return null;
        }
        int[] sh = x.shape();
        int rows = sh[0];
        int cols = sh[1];
        long size = x.size();
        if (rows <= 0 || cols <= 0 || size > Integer.MAX_VALUE) {
            return null;
        }
        if (weight != null && (weight.dtype() != DType.FLOAT || weight.size() != rows)) {
            return null;
        }
        WgpuTensorBackend.DeviceView vx = b.ensureContigDeviceView(x);
        WgpuTensorBackend.DeviceView vr = b.ensureContigDeviceView(r);
        WgpuTensorBackend.DeviceView vw = weight != null ? b.ensureContigDeviceView(weight) : null;
        GpuBufferPool.WgpuBufferHandle hOut = b.pool.allocateHandle(size * 4L, false);
        GpuBufferPool.WgpuBufferHandle yOut = b.pool.allocateHandle(size * 4L, false);
        int flags = (vw != null ? 1 : 0) | (addsOne ? 2 : 0) | (divMode ? 4 : 0);
        MemorySegment dummy = vw == null ? b.pool.dummyZeroBuffer() : null;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment uni = arena.allocate(32L, 8L);
            uni.fill((byte) 0);
            uni.set(ValueLayout.JAVA_INT, 0L, rows);
            uni.set(ValueLayout.JAVA_INT, 4L, cols);
            uni.set(ValueLayout.JAVA_INT, 12L, flags);
            uni.set(ValueLayout.JAVA_INT, 16L, vx.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 20L, vr.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 24L, vw != null ? vw.elemOffsetInBinding() : 0);
            uni.set(ValueLayout.JAVA_FLOAT, 28L, (float) eps);
            WgpuContext.BindingSlice[] binds = {
                vx.toBindingSlice(),
                vr.toBindingSlice(),
                vw != null ? vw.toBindingSlice() : new WgpuContext.BindingSlice(dummy, 0L, 16L),
                new WgpuContext.BindingSlice(hOut.buffer(), 0L, hOut.bucketBytes()),
                new WgpuContext.BindingSlice(yOut.buffer(), 0L, yOut.bucketBytes())
            };
            dispatchColNorm(WgpuFastKernels.Kernel.ADD_RMS_NORM_PAIR_COL_F32, uni, binds, cols);
        }
        vx.releaseIfTemporary();
        vr.releaseIfTemporary();
        if (vw != null) {
            vw.releaseIfTemporary();
        }
        b.maybeDonateUniqueInput(x, reuseX);
        b.maybeDonateUniqueInput(r, reuseR);
        return new Tensor[] {
            b.wrapGpuTensor(DType.FLOAT, sh, hOut), b.wrapGpuTensor(DType.FLOAT, sh, yOut)
        };
    }

    // --- O(N * D) Signed Pair-Swap Permutation Matmul (RoPE) ---

    /**
     * Lazy zero-dispatch {@link GpuBufferHandle} representing a signed RoPE pair-swap over {@code
     * srcHandle}: fused directly into a downstream {@code babble_fused} elementwise kernel when
     * consumed by RoPE, or materialized via {@link WgpuFastKernels.Kernel#PAIR_SWAP_F32} on demand
     * if read by any non-fused consumer.
     */
    final class PairSwapHandle implements GpuBufferHandle {
        @SuppressWarnings("unused")
        private final TensorStorage srcOwner;

        private final GpuBufferPool.WgpuBufferHandle srcHandle;
        private final int elemOffset;
        private final int len;
        private final int d;
        private final int mode;
        private volatile GpuBufferPool.WgpuBufferHandle materialized;
        private volatile boolean released;

        PairSwapHandle(
                TensorStorage srcOwner,
                GpuBufferPool.WgpuBufferHandle srcHandle,
                int elemOffset,
                int len,
                int d,
                int mode) {
            this.srcOwner = srcOwner;
            this.srcHandle = srcHandle;
            this.elemOffset = elemOffset;
            this.len = len;
            this.d = d;
            this.mode = mode;
            srcHandle.addPin();
        }

        GpuBufferPool.WgpuBufferHandle srcHandle() {
            return srcHandle;
        }

        int elemOffset() {
            return elemOffset;
        }

        int len() {
            return len;
        }

        int d() {
            return d;
        }

        int mode() {
            return mode;
        }

        synchronized GpuBufferPool.WgpuBufferHandle materializeGpu() {
            if (materialized != null && materialized.isLive()) {
                return materialized;
            }
            if (!srcHandle.isLive()) {
                throw new IllegalStateException("PairSwap source GPU buffer already released");
            }
            long rawByteOff = (long) elemOffset * 4L;
            int remOff = b.remElemOffset(rawByteOff, 4, srcHandle.bucketBytes());
            GpuBufferPool.WgpuBufferHandle outH =
                    dispatchPairSwap(
                            new WgpuContext.BindingSlice(
                                    srcHandle.buffer(), rawByteOff, srcHandle.bucketBytes()),
                            remOff,
                            len,
                            d,
                            mode);
            this.materialized = outH;
            return outH;
        }

        @Override
        public Object materializeHostArray(DType dtype, int length) {
            return materializeGpu().materializeHostArray(dtype, length);
        }

        @Override
        public boolean isLive() {
            return !released && srcHandle.isLive();
        }

        @Override
        public synchronized void donateToPool() {
            if (!released) {
                released = true;
                if (materialized != null) {
                    materialized.tryDonateConsumed();
                }
                srcHandle.releasePin();
            }
        }
    }

    private GpuBufferPool.WgpuBufferHandle dispatchPairSwap(
            WgpuContext.BindingSlice srcSlice, int remElemOff, int len, int d, int mode) {
        GpuBufferPool.WgpuBufferHandle outH = b.pool.allocateHandle((long) len * 4L, false);
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment uni = arena.allocate(32L, 8L);
            uni.fill((byte) 0);
            uni.set(ValueLayout.JAVA_INT, 0L, len);
            uni.set(ValueLayout.JAVA_INT, 4L, WgpuTensorBackend.WG_STRIDE_1D);
            uni.set(ValueLayout.JAVA_INT, 8L, d);
            uni.set(ValueLayout.JAVA_INT, 12L, mode);
            uni.set(ValueLayout.JAVA_INT, 16L, remElemOff);
            WgpuContext.BindingSlice[] binds = {
                srcSlice, new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes())
            };
            b.dispatch1D(b.pipelineFor(WgpuFastKernels.Kernel.PAIR_SWAP_F32), uni, binds, len);
        }
        return outH;
    }

    Tensor tryPairSwapMatmul(Tensor a, Tensor rhs) {
        b.normGemvOps.flushPending();
        b.ropeKvOps.flushPendingK();
        if (a.dtype() != DType.FLOAT
                || rhs.dtype() != DType.FLOAT
                || a.rank() < 1
                || rhs.rank() != 2) {
            return null;
        }
        int d = rhs.shape()[0];
        if (d < 2
                || d > 256
                || (d & 1) != 0
                || rhs.shape()[1] != d
                || a.shape()[a.rank() - 1] != d) {
            return null;
        }
        long size = a.size();
        if (size <= 0L || size > Integer.MAX_VALUE) {
            return null;
        }
        int mode = classifyPairSwap(rhs, d);
        if (mode == 0) {
            return null;
        }
        int len = (int) size;
        if (a.isContiguous()
                && a.offset() >= 0L
                && a.offset() <= Integer.MAX_VALUE
                && a.storage().gpuHandle() instanceof GpuBufferPool.WgpuBufferHandle srcH
                && srcH.isLive()) {
            PairSwapHandle lazy =
                    new PairSwapHandle(a.storage(), srcH, (int) a.offset(), len, d, mode);
            return Tensor.wrapStorage(
                    TensorStorage.wrapGpuBuffer(DType.FLOAT, len, lazy), a.shape());
        }
        WgpuTensorBackend.DeviceView va = b.ensureContigDeviceView(a);
        GpuBufferPool.WgpuBufferHandle outH =
                dispatchPairSwap(va.toBindingSlice(), va.elemOffsetInBinding(), len, d, mode);
        va.releaseIfTemporary();
        return b.wrapGpuTensor(DType.FLOAT, a.shape(), outH);
    }

    private int classifyPairSwap(Tensor rhs, int d) {
        TensorStorage st = rhs.storage();
        if (st.format() != StorageFormat.DENSE_ARRAY
                || !st.hasHostArray()
                || rhs.offset() != 0L
                || !rhs.isContiguous()) {
            return 0;
        }
        Integer cached = pairSwapCache.get(st);
        if (cached != null) {
            return cached;
        }
        float[] m = st.floatArray();
        if (m == null || m.length < d * d) {
            return 0;
        }
        int mode = 0;
        if (matchesInterleavedSwap(m, d)) {
            mode = 1;
        } else if (matchesSplitHalfSwap(m, d)) {
            mode = 2;
        }
        pairSwapCache.put(st, mode);
        return mode;
    }

    private static boolean matchesInterleavedSwap(float[] m, int d) {
        int half = d >>> 1;
        for (int r = 0; r < d; r++) {
            for (int c = 0; c < d; c++) {
                float v = m[r * d + c];
                int i = c >>> 1;
                float exp = 0.0f;
                if (i < half) {
                    if ((c & 1) == 0 && r == c + 1) {
                        exp = -1.0f;
                    } else if ((c & 1) == 1 && r == c - 1) {
                        exp = 1.0f;
                    }
                }
                if (Float.floatToRawIntBits(v) != Float.floatToRawIntBits(exp)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean matchesSplitHalfSwap(float[] m, int d) {
        int half = d >>> 1;
        for (int r = 0; r < d; r++) {
            for (int c = 0; c < d; c++) {
                float v = m[r * d + c];
                float exp = 0.0f;
                if (c < half && r == c + half) {
                    exp = -1.0f;
                } else if (c >= half && r == c - half) {
                    exp = 1.0f;
                }
                if (Float.floatToRawIntBits(v) != Float.floatToRawIntBits(exp)) {
                    return false;
                }
            }
        }
        return true;
    }

    // --- Zero-Copy Periodic Broadcast Fused Elementwise Kernels ---

    record BroadcastView(
            WgpuContext.BindingSlice slice,
            int elemOffset,
            int group,
            int inner,
            int outerMod,
            boolean isBroadcast,
            int pairSwapMode,
            int pairSwapD,
            WgpuTensorBackend.DeviceView fallback) {
        boolean isSpecial() {
            return isBroadcast || pairSwapMode != 0;
        }

        void releaseIfTemporary() {
            if (fallback != null) {
                fallback.releaseIfTemporary();
            }
        }
    }

    /**
     * Resolves {@code input} to a zero-copy periodic broadcast view {@code off + ((i / group) %
     * outerMod) * inner + (i % inner)} or lazy RoPE pair-swap view when applicable, falling back to
     * {@link WgpuTensorBackend#ensureContigDeviceView} otherwise.
     */
    BroadcastView resolveFusedInput(Tensor input, int[] outShape, int len) {
        Tensor tt = Arrays.equals(input.shape(), outShape) ? input : input.broadcast(outShape);
        if (tt.isContiguous()
                && tt.offset() == 0L
                && tt.size() == len
                && tt.storage().gpuHandle() instanceof PairSwapHandle psh
                && psh.isLive()
                && psh.len() == len) {
            long rawByteOff = (long) psh.elemOffset() * 4L;
            int elemOff = b.remElemOffset(rawByteOff, 4, psh.srcHandle().bucketBytes());
            return new BroadcastView(
                    new WgpuContext.BindingSlice(
                            psh.srcHandle().buffer(), rawByteOff, psh.srcHandle().bucketBytes()),
                    elemOff,
                    len,
                    len,
                    1,
                    false,
                    psh.mode(),
                    psh.d(),
                    null);
        }
        if (!tt.isContiguous()) {
            GpuBufferPool.WgpuBufferHandle wh = ensureBackingHandle(tt.storage(), DType.FLOAT);
            if (wh != null && tt.offset() >= 0L) {
                int[] sh = tt.shape();
                long[] st = tt.strides();
                int r = sh.length;
                long inner = 1L;
                int k = r - 1;
                while (k >= 0 && (sh[k] == 1 || st[k] == inner)) {
                    if (sh[k] > 1) {
                        inner *= sh[k];
                    }
                    k--;
                }
                long rep = 1L;
                while (k >= 0 && (sh[k] == 1 || st[k] == 0L)) {
                    rep *= sh[k];
                    k--;
                }
                long expected = inner;
                long outer = 1L;
                boolean ok = true;
                while (k >= 0 && (sh[k] == 1 || st[k] == expected)) {
                    if (sh[k] > 1) {
                        expected *= sh[k];
                        outer *= sh[k];
                    }
                    k--;
                }
                long leadRep = 1L;
                while (k >= 0 && (sh[k] == 1 || st[k] == 0L)) {
                    leadRep *= sh[k];
                    k--;
                }
                if (k >= 0 || (rep <= 1L && leadRep <= 1L)) {
                    ok = false;
                }
                long group = rep * inner;
                if (ok
                        && leadRep * outer * group == len
                        && group > 0L
                        && group <= Integer.MAX_VALUE
                        && inner > 0L
                        && inner <= Integer.MAX_VALUE
                        && outer > 0L
                        && outer <= Integer.MAX_VALUE) {
                    long rawByteOff = tt.offset() * 4L;
                    int elemOff = b.remElemOffset(rawByteOff, 4, wh.bucketBytes());
                    return new BroadcastView(
                            new WgpuContext.BindingSlice(wh.buffer(), rawByteOff, wh.bucketBytes()),
                            elemOff,
                            (int) group,
                            (int) inner,
                            (int) outer,
                            true,
                            0,
                            0,
                            null);
                }
            }
        }
        WgpuTensorBackend.DeviceView dv = b.ensureContigDeviceView(tt);
        return new BroadcastView(
                dv.toBindingSlice(), dv.elemOffsetInBinding(), len, len, 1, false, 0, 0, dv);
    }

    Tensor tryEvalBroadcastFused(
            BroadcastView[] views,
            float[] sVals,
            boolean[] isScalar,
            String[] ops,
            int[] leftRefs,
            int[] rightRefs,
            int[] thirdRefs,
            boolean[] isUnary,
            int[] outShape,
            int len,
            Tensor firstTensor,
            boolean reuseFirstUnique) {
        int tensorCount = views.length;
        int scalarCount = sVals.length;
        boolean inPlace =
                reuseFirstUnique
                        && !isScalar[0]
                        && firstTensor != null
                        && !views[0].isSpecial()
                        && Arrays.equals(firstTensor.shape(), outShape)
                        && firstTensor.canReuseGpuInPlace()
                        && views[0].slice().rawByteOffset() == 0L;
        if (inPlace) {
            for (int j = 1; j < tensorCount; j++) {
                if (views[j].slice().buffer().equals(views[0].slice().buffer())) {
                    inPlace = false;
                    break;
                }
            }
        }
        if (!inPlace) {
            Tensor lazyRope =
                    b.ropeKvOps.tryCreateLazyRope(
                            views, sVals, isScalar, ops, leftRefs, rightRefs, thirdRefs, isUnary,
                            outShape, len);
            if (lazyRope != null) {
                return lazyRope;
            }
        }
        StringBuilder maskSb = new StringBuilder(tensorCount * 4);
        for (int j = 0; j < tensorCount; j++) {
            if (views[j].pairSwapMode() != 0) {
                maskSb.append('P')
                        .append(views[j].pairSwapMode())
                        .append('_')
                        .append(views[j].pairSwapD());
            } else {
                maskSb.append(views[j].isBroadcast() ? 'B' : 'C');
            }
        }
        String baseKey =
                WgslFusedKernelGen.buildCacheKey(
                        inPlace, isScalar, ops, leftRefs, rightRefs, thirdRefs, isUnary);
        String fullKey = "fusedbc:" + maskSb + "|" + baseKey;
        boolean finalInPlace = inPlace;
        int rawWords = 2 + tensorCount + (inPlace ? 0 : 1) + scalarCount + 3 * tensorCount;
        int uniformBytes = ((rawWords + 3) / 4) * 16;

        WgpuContext.PipelineEntry pipe =
                b.ctx.getOrCompileNamed(
                        fullKey,
                        "babble_fused",
                        buildBroadcastWgsl(
                                finalInPlace,
                                views,
                                isScalar,
                                ops,
                                leftRefs,
                                rightRefs,
                                thirdRefs,
                                isUnary,
                                rawWords));

        GpuBufferPool.WgpuBufferHandle firstH =
                inPlace
                                && firstTensor.storage().gpuHandle()
                                        instanceof GpuBufferPool.WgpuBufferHandle wh
                        ? wh
                        : null;
        GpuBufferPool.WgpuBufferHandle outHandle =
                firstH != null ? firstH : b.pool.allocateHandle((long) len * 4L, false);

        try (Arena arena = Arena.ofConfined()) {
            MemorySegment uni = arena.allocate(uniformBytes, 8L);
            uni.fill((byte) 0);
            uni.set(ValueLayout.JAVA_INT, 0L, len);
            uni.set(ValueLayout.JAVA_INT, 4L, WgpuTensorBackend.WG_STRIDE_1D);
            long pos = 8L;
            for (int j = 0; j < tensorCount; j++) {
                uni.set(ValueLayout.JAVA_INT, pos, views[j].elemOffset());
                pos += 4L;
            }
            if (!inPlace) {
                uni.set(ValueLayout.JAVA_INT, pos, 0);
                pos += 4L;
            }
            for (int j = 0; j < scalarCount; j++) {
                uni.set(ValueLayout.JAVA_FLOAT, pos, sVals[j]);
                pos += 4L;
            }
            for (int j = 0; j < tensorCount; j++) {
                uni.set(ValueLayout.JAVA_INT, pos, views[j].group());
                uni.set(ValueLayout.JAVA_INT, pos + 4L, views[j].inner());
                uni.set(ValueLayout.JAVA_INT, pos + 8L, views[j].outerMod());
                pos += 12L;
            }
            WgpuContext.BindingSlice[] binds =
                    new WgpuContext.BindingSlice[inPlace ? tensorCount : (tensorCount + 1)];
            for (int j = 0; j < tensorCount; j++) {
                binds[j] = views[j].slice();
            }
            if (!inPlace) {
                binds[tensorCount] =
                        new WgpuContext.BindingSlice(
                                outHandle.buffer(), 0L, outHandle.bucketBytes());
            }
            b.dispatch1D(pipe, uni, binds, len);
        }

        for (int j = 0; j < tensorCount; j++) {
            views[j].releaseIfTemporary();
        }
        if (firstH != null) {
            firstTensor.storage().invalidateHostArrayForGpuWrite();
            return firstTensor;
        }
        if (firstTensor != null) {
            b.maybeDonateUniqueInput(firstTensor, reuseFirstUnique);
        }
        return b.wrapGpuTensor(DType.FLOAT, outShape, outHandle);
    }

    private static String buildBroadcastWgsl(
            boolean inPlace,
            BroadcastView[] views,
            boolean[] isScalar,
            String[] ops,
            int[] leftRefs,
            int[] rightRefs,
            int[] thirdRefs,
            boolean[] isUnary,
            int rawWords) {
        WgslCompiledShader base =
                WgslFusedKernelGen.compile(
                        0, inPlace, isScalar, ops, leftRefs, rightRefs, thirdRefs, isUnary);
        String src = base.wgslSource();
        int structEnd = src.indexOf("}\n\n@group(0)");
        String header = src.substring(0, structEnd);
        int padIdx = header.indexOf("    pad0:");
        if (padIdx >= 0) {
            header = header.substring(0, padIdx);
        }
        StringBuilder sb = new StringBuilder(src.length() + 256);
        sb.append(header);
        for (int j = 0; j < views.length; j++) {
            sb.append("    grp").append(j).append(": u32,\n");
            sb.append("    inn").append(j).append(": u32,\n");
            sb.append("    mod").append(j).append(": u32,\n");
        }
        int paddedWords = ((rawWords + 3) / 4) * 4;
        for (int p = rawWords; p < paddedWords; p++) {
            sb.append("    pad").append(p - rawWords).append(": u32,\n");
        }
        sb.append(src.substring(structEnd));
        String patched = sb.toString();
        for (int j = 0; j < views.length; j++) {
            if (views[j].pairSwapMode() == 1) {
                int d = views[j].pairSwapD();
                String target = "let v" + j + " = buf" + j + "[params.off" + j + " + i];";
                String repl =
                        "let ps_c"
                                + j
                                + " = i % "
                                + d
                                + "u; let ps_s"
                                + j
                                + " = buf"
                                + j
                                + "[params.off"
                                + j
                                + " + (i - ps_c"
                                + j
                                + ") + (ps_c"
                                + j
                                + " ^ 1u)]; let v"
                                + j
                                + " = select(ps_s"
                                + j
                                + ", -ps_s"
                                + j
                                + ", (ps_c"
                                + j
                                + " & 1u) == 0u);";
                patched = patched.replace(target, repl);
            } else if (views[j].pairSwapMode() == 2) {
                int d = views[j].pairSwapD();
                int half = d >>> 1;
                String target = "let v" + j + " = buf" + j + "[params.off" + j + " + i];";
                String repl =
                        "let ps_c"
                                + j
                                + " = i % "
                                + d
                                + "u; let ps_f"
                                + j
                                + " = ps_c"
                                + j
                                + " < "
                                + half
                                + "u; let ps_s"
                                + j
                                + " = buf"
                                + j
                                + "[params.off"
                                + j
                                + " + (i - ps_c"
                                + j
                                + ") + select(ps_c"
                                + j
                                + " - "
                                + half
                                + "u, ps_c"
                                + j
                                + " + "
                                + half
                                + "u, ps_f"
                                + j
                                + ")]; let v"
                                + j
                                + " = select(ps_s"
                                + j
                                + ", -ps_s"
                                + j
                                + ", ps_f"
                                + j
                                + ");";
                patched = patched.replace(target, repl);
            } else if (views[j].isBroadcast()) {
                String target = "let v" + j + " = buf" + j + "[params.off" + j + " + i];";
                String repl =
                        "let v"
                                + j
                                + " = buf"
                                + j
                                + "[params.off"
                                + j
                                + " + ((i / params.grp"
                                + j
                                + ") % params.mod"
                                + j
                                + ") * params.inn"
                                + j
                                + " + (i % params.inn"
                                + j
                                + ")];";
                patched = patched.replace(target, repl);
            }
        }
        return patched;
    }

    private static final String TRANSPOSE_BATCH_2D_32_WGSL =
            """
            struct Params {
                r_len: u32,
                c_len: u32,
                src_off: u32,
                dst_off: u32,
            }
            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> src_buf: array<u32>;
            @group(0) @binding(2) var<storage, read_write> dst_buf: array<u32>;

            var<workgroup> tile: array<u32, 1056>;

            @compute @workgroup_size(256, 1, 1)
            fn main(
                @builtin(workgroup_id) wid: vec3<u32>,
                @builtin(local_invocation_index) tid: u32
            ) {
                let tx = tid & 31u;
                let ty = tid >> 5u;
                let c0 = wid.x * 32u;
                let r0 = wid.y * 32u;
                let b = wid.z;
                let R = params.r_len;
                let C = params.c_len;
                let sbase = params.src_off + b * R * C;
                let c_in = c0 + tx;
                for (var j: u32 = 0u; j < 32u; j = j + 8u) {
                    let r_in = r0 + ty + j;
                    if (r_in < R && c_in < C) {
                        tile[(ty + j) * 33u + tx] = src_buf[sbase + r_in * C + c_in];
                    }
                }
                workgroupBarrier();
                let dbase = params.dst_off + b * C * R;
                let r_out = r0 + tx;
                for (var j: u32 = 0u; j < 32u; j = j + 8u) {
                    let c_out = c0 + ty + j;
                    if (c_out < C && r_out < R) {
                        dst_buf[dbase + c_out * R + r_out] = tile[tx * 33u + (ty + j)];
                    }
                }
            }
            """;

    /**
     * Recognizes a 32-bit strided view whose collapsed non-unit dimensions form a 2D transpose
     * {@code [C, R]} (strides {@code [1, C]}) or batched 2D transpose {@code [B, C, R]} (strides
     * {@code [R * C, 1, C]}), returning {@code {B, R, C}} or {@code null}.
     */
    int[] matchTiledTranspose32(int[] shape, long[] strides) {
        int[] cSh = new int[shape.length];
        long[] cSt = new long[shape.length];
        int n = 0;
        for (int i = 0; i < shape.length; i++) {
            int d = shape[i];
            if (d <= 1) {
                continue;
            }
            long st = strides[i];
            if (n > 0 && cSt[n - 1] == st * d) {
                cSh[n - 1] *= d;
                cSt[n - 1] = st;
            } else {
                cSh[n] = d;
                cSt[n] = st;
                n++;
            }
        }
        int batches;
        int outC;
        int outR;
        if (n == 2 && cSt[0] == 1L && cSt[1] == cSh[0]) {
            batches = 1;
            outC = cSh[0];
            outR = cSh[1];
        } else if (n == 3 && cSt[1] == 1L && cSt[2] == cSh[1] && cSt[0] == (long) cSh[1] * cSh[2]) {
            batches = cSh[0];
            outC = cSh[1];
            outR = cSh[2];
        } else {
            return null;
        }
        int maxWg = Math.min(65_535, b.ctx.maxWorkgroupsPerDim());
        if (batches > maxWg || (outC + 31) / 32 > maxWg || (outR + 31) / 32 > maxWg) {
            return null;
        }
        return new int[] {batches, outR, outC};
    }

    void dispatchTiledTranspose32(
            GpuBufferPool.WgpuBufferHandle srcH,
            long srcElemOffset,
            GpuBufferPool.WgpuBufferHandle dstH,
            int dstElemOffset,
            int batches,
            int srcRows,
            int srcCols) {
        long rawSrc = srcElemOffset * 4L;
        int remSrc = b.remElemOffset(rawSrc, 4, srcH.bucketBytes());
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment uni = arena.allocate(16L, 8L);
            uni.set(ValueLayout.JAVA_INT, 0L, srcRows);
            uni.set(ValueLayout.JAVA_INT, 4L, srcCols);
            uni.set(ValueLayout.JAVA_INT, 8L, remSrc);
            uni.set(ValueLayout.JAVA_INT, 12L, dstElemOffset);
            WgpuContext.BindingSlice[] binds = {
                new WgpuContext.BindingSlice(srcH.buffer(), rawSrc, srcH.bucketBytes()),
                new WgpuContext.BindingSlice(dstH.buffer(), 0L, dstH.bucketBytes())
            };
            b.ctx.dispatch(
                    b.ctx.getOrCompileNamed(
                            "fast:TRANSPOSE_BATCH_2D_32",
                            "TRANSPOSE_BATCH_2D_32",
                            TRANSPOSE_BATCH_2D_32_WGSL),
                    uni,
                    binds,
                    (srcCols + 31) / 32,
                    (srcRows + 31) / 32,
                    batches);
        }
    }
}
