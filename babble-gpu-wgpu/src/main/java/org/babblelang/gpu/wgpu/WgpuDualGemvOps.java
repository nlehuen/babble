package org.babblelang.gpu.wgpu;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import org.babblelang.gpu.wgsl.WgslMathSnippets;
import org.babblelang.runtime.tensor.DType;
import org.babblelang.runtime.tensor.GpuBufferHandle;
import org.babblelang.runtime.tensor.Tensor;
import org.babblelang.runtime.tensor.TensorBackend;
import org.babblelang.runtime.tensor.TensorStorage;

/**
 * Lazy 2-projection {@code Q4_K} GEMV pair ({@code [W_gate @ x, W_up @ x]}) that fuses directly
 * into a single {@link WgpuFastKernels.Kernel#GEMV_Q4K_GLU} / {@link
 * WgpuFastKernels.Kernel#GEMV_Q4K_GLU_16} dispatch when consumed by a downstream SwiGLU ({@code
 * silu(gate) * up}) or GeGLU ({@code gelu(gate) * up}) elementwise kernel, or materializes on
 * demand via {@link WgpuFastKernels.Kernel#GEMV_Q4K_MULTI} if read by any other operation.
 */
final class WgpuDualGemvOps {

    private WgpuDualGemvOps() {}

    private static final String GLU_TO_F16_PAD_WGSL =
            """
            struct Params {
                k: u32,
                n: u32,
                npad: u32,
                off_g: u32,
                off_u: u32,
                act_mode: u32,
                total: u32,
                wg_stride: u32,
            }
            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> g_buf: array<f32>;
            @group(0) @binding(2) var<storage, read> u_buf: array<f32>;
            @group(0) @binding(3) var<storage, read_write> xh: array<u32>;
            """
                    + WgslMathSnippets.FLOAT_ACTIVATIONS
                    + """
                    @compute @workgroup_size(256, 1, 1)
                    fn main(@builtin(global_invocation_id) gid: vec3<u32>) {
                        let i = gid.x + gid.y * params.wg_stride;
                        if (i >= params.total) {
                            return;
                        }
                        let hpad = params.npad >> 1u;
                        let row = i / hpad;
                        let c0 = (i - row * hpad) << 1u;
                        let base = row * params.n + c0;
                        var a: f32 = 0.0;
                        var b: f32 = 0.0;
                        if (c0 < params.n) {
                            let gv0 = g_buf[params.off_g + base];
                            let act0 = select(babble_silu(gv0), babble_gelu(gv0), params.act_mode != 0u);
                            a = act0 * u_buf[params.off_u + base];
                        }
                        if (c0 + 1u < params.n) {
                            let gv1 = g_buf[params.off_g + base + 1u];
                            let act1 = select(babble_silu(gv1), babble_gelu(gv1), params.act_mode != 0u);
                            b = act1 * u_buf[params.off_u + base + 1u];
                        }
                        xh[i] = pack2x16float(vec2<f32>(a, b));
                    }
                    """;

    private static final String F16_PAD_TO_F32_WGSL =
            """
            struct Params {
                k: u32,
                n: u32,
                npad: u32,
                total: u32,
                wg_stride: u32,
                p0: u32,
                p1: u32,
                p2: u32,
            }
            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> xh: array<u32>;
            @group(0) @binding(2) var<storage, read_write> out_buf: array<f32>;

            @compute @workgroup_size(256, 1, 1)
            fn main(@builtin(global_invocation_id) gid: vec3<u32>) {
                let i = gid.x + gid.y * params.wg_stride;
                if (i >= params.total) {
                    return;
                }
                let row = i / params.n;
                let col = i - row * params.n;
                let hidx = row * params.npad + col;
                let pair = unpack2x16float(xh[hidx >> 1u]);
                out_buf[i] = select(pair.x, pair.y, (hidx & 1u) != 0u);
            }
            """;

    static Tensor[] tryCreateLazyDualWithNorm(
            WgpuTensorBackend b,
            GpuWeightCache.CachedWeight cw0,
            long rawW0,
            int srow0,
            GpuWeightCache.CachedWeight cw1,
            long rawW1,
            int srow1,
            WgpuNormGemvOps.PendingNormPair pnp,
            int m,
            int k,
            boolean sqN,
            boolean use16Lane) {
        PendingDualGemv pending =
                new PendingDualGemv(
                        b, cw0, rawW0, srow0, cw1, rawW1, srow1, null, 0L, 0, pnp, m, k, use16Lane);
        b.normGemvOps.setPendingDualFlushHook(pending::ensureMaterialized);
        int[] sh = sqN ? new int[] {m} : new int[] {m, 1};
        DualGemvSliceHandle h0 = new DualGemvSliceHandle(pending, 0);
        DualGemvSliceHandle h1 = new DualGemvSliceHandle(pending, 1);
        return new Tensor[] {
            Tensor.wrapStorage(TensorStorage.wrapGpuBuffer(DType.FLOAT, m, h0), sh),
            Tensor.wrapStorage(TensorStorage.wrapGpuBuffer(DType.FLOAT, m, h1), sh)
        };
    }

    static Tensor[] tryCreateLazyDual(
            WgpuTensorBackend b,
            GpuWeightCache.CachedWeight cw0,
            long rawW0,
            int srow0,
            GpuWeightCache.CachedWeight cw1,
            long rawW1,
            int srow1,
            WgpuTensorBackend.DeviceView vx,
            int m,
            int k,
            boolean sqN,
            boolean use16Lane) {
        GpuBufferPool.WgpuBufferHandle xHandle = vx.handle();
        if (xHandle == null || !xHandle.isLive()) {
            return null;
        }
        PendingDualGemv pending =
                new PendingDualGemv(
                        b,
                        cw0,
                        rawW0,
                        srow0,
                        cw1,
                        rawW1,
                        srow1,
                        xHandle,
                        vx.rawByteOffset(),
                        vx.elemOffsetInBinding(),
                        null,
                        m,
                        k,
                        use16Lane);
        int[] sh = sqN ? new int[] {m} : new int[] {m, 1};
        DualGemvSliceHandle h0 = new DualGemvSliceHandle(pending, 0);
        DualGemvSliceHandle h1 = new DualGemvSliceHandle(pending, 1);
        return new Tensor[] {
            Tensor.wrapStorage(TensorStorage.wrapGpuBuffer(DType.FLOAT, m, h0), sh),
            Tensor.wrapStorage(TensorStorage.wrapGpuBuffer(DType.FLOAT, m, h1), sh)
        };
    }

    static Tensor[] tryCreateLazyPrefillDual(
            WgpuTensorBackend b,
            GpuWeightCache.CachedWeight cw0,
            long rawW0,
            int srow0,
            GpuWeightCache.CachedWeight cw1,
            long rawW1,
            int srow1,
            WgpuCoopGemmOps.HalfX hx,
            boolean ownsHx,
            int m,
            int n,
            int k) {
        if (hx == null
                || !hx.handle().isLive()
                || hx.npad() < WgpuCoopWideKernels.BN
                || (hx.npad() % WgpuCoopWideKernels.BN) != 0
                || (m % WgpuCoopWideKernels.BM) != 0
                || (k & 255) != 0) {
            return null;
        }
        PendingPrefillDualGemm pending =
                new PendingPrefillDualGemm(
                        b, cw0, rawW0, srow0, cw1, rawW1, srow1, hx, ownsHx, m, n, k);
        int[] sh = new int[] {m, n};
        int len = m * n;
        PrefillDualGemmSliceHandle h0 = new PrefillDualGemmSliceHandle(pending, 0);
        PrefillDualGemmSliceHandle h1 = new PrefillDualGemmSliceHandle(pending, 1);
        return new Tensor[] {
            Tensor.wrapStorage(TensorStorage.wrapGpuBuffer(DType.FLOAT, len, h0), sh),
            Tensor.wrapStorage(TensorStorage.wrapGpuBuffer(DType.FLOAT, len, h1), sh)
        };
    }

    /**
     * Intercepts {@code act(s0) * s1} (or {@code s1 * act(s0)}) where {@code act} is {@code SILU}
     * or {@code GELU} and {@code (s0, s1)} are the unmaterialized outputs of a single {@link
     * PendingDualGemv}, executing both GEMVs and the gated activation in one kernel launch.
     */
    static Tensor tryFuseGlu(
            String[] ops,
            int[] leftRefs,
            int[] rightRefs,
            int[] thirdRefs,
            boolean[] isUnary,
            Object[] inputs,
            int[] outShape,
            int len) {
        if (inputs.length != 2
                || ops.length != 2
                || !isUnary[0]
                || isUnary[1]
                || (thirdRefs != null && thirdRefs.length > 1 && thirdRefs[1] >= 0)
                || !"MUL".equals(ops[1])) {
            return null;
        }
        int actMode;
        if ("SILU".equals(ops[0])) {
            actMode = 0;
        } else if ("GELU".equals(ops[0])) {
            actMode = 1;
        } else {
            return null;
        }
        int gateIdx = leftRefs[0];
        if (gateIdx != 0 && gateIdx != 1) {
            return null;
        }
        int upIdx = 1 - gateIdx;
        boolean mulMatches =
                (leftRefs[1] == 2 && rightRefs[1] == upIdx)
                        || (leftRefs[1] == upIdx && rightRefs[1] == 2);
        if (!mulMatches
                || !(inputs[gateIdx] instanceof Tensor tGate)
                || !(inputs[upIdx] instanceof Tensor tUp)
                || !tGate.isContiguous()
                || !tUp.isContiguous()
                || tGate.offset() != 0L
                || tUp.offset() != 0L
                || tGate.size() != len
                || tUp.size() != len) {
            return null;
        }
        if (tGate.storage().gpuHandle() instanceof DualGemvSliceHandle hGate
                && tUp.storage().gpuHandle() instanceof DualGemvSliceHandle hUp) {
            return hGate.pending.tryDispatchGlu(hGate.role, hUp.role, actMode, outShape, len);
        }
        if (outShape.length == 2
                && tGate.storage().gpuHandle() instanceof PrefillDualGemmSliceHandle pgGate
                && tUp.storage().gpuHandle() instanceof PrefillDualGemmSliceHandle pgUp
                && pgGate.pending == pgUp.pending) {
            return pgGate.pending.tryDispatchGlu(pgGate.role, pgUp.role, actMode, outShape, len);
        }
        // Batched prefill SwiGLU / GeGLU -> direct f16 HalfX buffer for downstream coop GEMM.
        if (outShape.length == 2
                && outShape[1] >= WgpuCoopGemmOps.COOP_MIN_N
                && (outShape[0] & 255) == 0
                && TensorBackend.current() instanceof WgpuTensorBackend wb
                && wb.ctx != null
                && wb.ctx.hasCooperativeMatrix()
                && tGate.storage().gpuHandle() instanceof GpuBufferPool.WgpuBufferHandle gh
                && gh.isLive()
                && tUp.storage().gpuHandle() instanceof GpuBufferPool.WgpuBufferHandle uh
                && uh.isLive()) {
            wb.normGemvOps.flushPending();
            wb.ropeKvOps.flushPendingK();
            int k = outShape[0];
            int n = outShape[1];
            int npad = WgpuCoopGemmOps.coopPaddedCols(n);
            long totalWords = (long) k * npad / 2L;
            GpuBufferPool.WgpuBufferHandle halfH = wb.pool.allocateHandle(totalWords * 4L, false);
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment uni = arena.allocate(32L, 8L);
                uni.set(ValueLayout.JAVA_INT, 0L, k);
                uni.set(ValueLayout.JAVA_INT, 4L, n);
                uni.set(ValueLayout.JAVA_INT, 8L, npad);
                uni.set(ValueLayout.JAVA_INT, 12L, 0);
                uni.set(ValueLayout.JAVA_INT, 16L, 0);
                uni.set(ValueLayout.JAVA_INT, 20L, actMode);
                uni.set(ValueLayout.JAVA_INT, 24L, (int) totalWords);
                uni.set(ValueLayout.JAVA_INT, 28L, WgpuTensorBackend.WG_STRIDE_1D);
                WgpuContext.BindingSlice[] binds = {
                    new WgpuContext.BindingSlice(gh.buffer(), 0L, gh.bucketBytes()),
                    new WgpuContext.BindingSlice(uh.buffer(), 0L, uh.bucketBytes()),
                    new WgpuContext.BindingSlice(halfH.buffer(), 0L, halfH.bucketBytes())
                };
                wb.dispatch1D(
                        wb.ctx.getOrCompileNamed(
                                "coop:GLU_TO_F16_PAD", "GLU_TO_F16_PAD", GLU_TO_F16_PAD_WGSL),
                        uni,
                        binds,
                        (int) totalWords);
            }
            PreHalfActivationHandle ph = new PreHalfActivationHandle(wb, halfH, k, n, npad);
            return Tensor.wrapStorage(TensorStorage.wrapGpuBuffer(DType.FLOAT, len, ph), outShape);
        }
        return null;
    }

    static final class PreHalfActivationHandle implements GpuBufferHandle {
        private final WgpuTensorBackend b;
        private final GpuBufferPool.WgpuBufferHandle halfHandle;
        private final int k;
        private final int n;
        private final int npad;
        private GpuBufferPool.WgpuBufferHandle f32Fallback;
        private volatile boolean released;

        PreHalfActivationHandle(
                WgpuTensorBackend b,
                GpuBufferPool.WgpuBufferHandle halfHandle,
                int k,
                int n,
                int npad) {
            this.b = b;
            this.halfHandle = halfHandle;
            this.k = k;
            this.n = n;
            this.npad = npad;
        }

        GpuBufferPool.WgpuBufferHandle halfHandle() {
            return halfHandle;
        }

        int npad() {
            return npad;
        }

        synchronized GpuBufferPool.WgpuBufferHandle materializeF32() {
            if (f32Fallback != null && f32Fallback.isLive()) {
                return f32Fallback;
            }
            int total = k * n;
            GpuBufferPool.WgpuBufferHandle outH = b.pool.allocateHandle((long) total * 4L, false);
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment uni = arena.allocate(32L, 8L);
                uni.fill((byte) 0);
                uni.set(ValueLayout.JAVA_INT, 0L, k);
                uni.set(ValueLayout.JAVA_INT, 4L, n);
                uni.set(ValueLayout.JAVA_INT, 8L, npad);
                uni.set(ValueLayout.JAVA_INT, 12L, total);
                uni.set(ValueLayout.JAVA_INT, 16L, WgpuTensorBackend.WG_STRIDE_1D);
                WgpuContext.BindingSlice[] binds = {
                    new WgpuContext.BindingSlice(halfHandle.buffer(), 0L, halfHandle.bucketBytes()),
                    new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes())
                };
                b.dispatch1D(
                        b.ctx.getOrCompileNamed(
                                "coop:F16_PAD_TO_F32", "F16_PAD_TO_F32", F16_PAD_TO_F32_WGSL),
                        uni,
                        binds,
                        total);
            }
            this.f32Fallback = outH;
            return outH;
        }

        @Override
        public Object materializeHostArray(DType dtype, int length) {
            return materializeF32().materializeHostArray(dtype, length);
        }

        @Override
        public boolean isLive() {
            return !released && halfHandle.isLive();
        }

        @Override
        public synchronized void donateToPool() {
            if (!released) {
                released = true;
                halfHandle.tryDonateConsumed();
                if (f32Fallback != null) {
                    f32Fallback.tryDonateConsumed();
                }
            }
        }
    }

    static final class DualGemvSliceHandle implements GpuBufferHandle {
        final PendingDualGemv pending;
        final int role;
        private volatile boolean released;

        DualGemvSliceHandle(PendingDualGemv pending, int role) {
            this.pending = pending;
            this.role = role;
        }

        GpuBufferPool.WgpuBufferHandle materializeBuffer() {
            return pending.ensureMaterialized();
        }

        long rawByteOffset() {
            return role == 0 ? 0L : (long) pending.m * 4L;
        }

        @Override
        public Object materializeHostArray(DType dtype, int length) {
            GpuBufferPool.WgpuBufferHandle buf = pending.ensureMaterialized();
            float[] full = (float[]) buf.materializeHostArray(DType.FLOAT, pending.m * 2);
            int off = role == 0 ? 0 : pending.m;
            float[] dst = new float[length];
            System.arraycopy(full, off, dst, 0, length);
            return dst;
        }

        @Override
        public boolean isLive() {
            return !released && pending.isLive();
        }

        @Override
        public void donateToPool() {
            if (!released) {
                released = true;
                pending.onSliceReleased();
            }
        }
    }

    private static final class PendingDualGemv {
        final WgpuTensorBackend b;
        final GpuWeightCache.CachedWeight cw0;
        final long rawW0;
        final int srow0;
        final GpuWeightCache.CachedWeight cw1;
        final long rawW1;
        final int srow1;
        final GpuBufferPool.WgpuBufferHandle xHandle;
        final long xRawByteOffset;
        final int xElemOff;
        final WgpuNormGemvOps.PendingNormPair pnp;
        final int m;
        final int k;
        final boolean use16Lane;

        private GpuBufferPool.WgpuBufferHandle materializedCombined;
        private boolean consumedFused;
        private boolean xReleased;
        private int releasedSlices;

        PendingDualGemv(
                WgpuTensorBackend b,
                GpuWeightCache.CachedWeight cw0,
                long rawW0,
                int srow0,
                GpuWeightCache.CachedWeight cw1,
                long rawW1,
                int srow1,
                GpuBufferPool.WgpuBufferHandle xHandle,
                long xRawByteOffset,
                int xElemOff,
                WgpuNormGemvOps.PendingNormPair pnp,
                int m,
                int k,
                boolean use16Lane) {
            this.b = b;
            this.cw0 = cw0;
            this.rawW0 = rawW0;
            this.srow0 = srow0;
            this.cw1 = cw1;
            this.rawW1 = rawW1;
            this.srow1 = srow1;
            this.xHandle = xHandle;
            this.xRawByteOffset = xRawByteOffset;
            this.xElemOff = xElemOff;
            this.pnp = pnp;
            this.m = m;
            this.k = k;
            this.use16Lane = use16Lane;
            if (xHandle != null) {
                xHandle.addPin();
            }
        }

        synchronized boolean isLive() {
            if (materializedCombined != null) {
                return materializedCombined.isLive();
            }
            return !consumedFused && (pnp != null ? pnp.hOut.isLive() : xHandle.isLive());
        }

        private void releaseXOnce() {
            if (!xReleased) {
                xReleased = true;
                if (xHandle != null) {
                    xHandle.releasePin();
                }
            }
        }

        synchronized Tensor tryDispatchGlu(
                int gateRole, int upRole, int actMode, int[] outShape, int len) {
            if (consumedFused
                    || materializedCombined != null
                    || gateRole == upRole
                    || len != m
                    || (pnp == null && !xHandle.isLive())) {
                return null;
            }
            consumedFused = true;
            if (pnp != null) {
                b.normGemvOps.setPendingDualFlushHook(null);
            }
            GpuWeightCache.CachedWeight gCw = gateRole == 0 ? cw0 : cw1;
            long gRaw = gateRole == 0 ? rawW0 : rawW1;
            int gSrow = gateRole == 0 ? srow0 : srow1;
            GpuWeightCache.CachedWeight uCw = upRole == 0 ? cw0 : cw1;
            long uRaw = upRole == 0 ? rawW0 : rawW1;
            int uSrow = upRole == 0 ? srow0 : srow1;

            GpuBufferPool.WgpuBufferHandle outH = b.pool.allocateHandle((long) m * 4L, false);
            if (pnp != null) {
                b.normGemvOps.dispatchGluWithNorm(
                        gCw, gRaw, gSrow, uCw, uRaw, uSrow, pnp, outH, m, k, actMode, use16Lane);
                return b.wrapGpuTensor(DType.FLOAT, outShape, outH);
            }
            int maxWg = Math.min(65_535, b.ctx.maxWorkgroupsPerDim());
            int groups =
                    (m + WgpuFastKernels.GEMV_ROWS_PER_WG - 1) / WgpuFastKernels.GEMV_ROWS_PER_WG;
            int fx = Math.min(groups, maxWg);
            int fy = (groups + fx - 1) / fx;
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment uni = arena.allocate(48L, 8L);
                uni.fill((byte) 0);
                uni.set(ValueLayout.JAVA_INT, 0L, m);
                uni.set(ValueLayout.JAVA_INT, 4L, k);
                uni.set(ValueLayout.JAVA_INT, 8L, b.remByteOffset(gRaw, gCw.allocBytes()));
                uni.set(ValueLayout.JAVA_INT, 12L, b.remByteOffset(uRaw, uCw.allocBytes()));
                uni.set(ValueLayout.JAVA_INT, 16L, xElemOff);
                uni.set(ValueLayout.JAVA_INT, 20L, actMode);
                uni.set(ValueLayout.JAVA_INT, 24L, fx);
                uni.set(ValueLayout.JAVA_INT, 28L, gSrow);
                uni.set(ValueLayout.JAVA_INT, 32L, uSrow);
                WgpuContext.BindingSlice[] binds = {
                    new WgpuContext.BindingSlice(gCw.buffer(), gRaw, gCw.allocBytes()),
                    new WgpuContext.BindingSlice(uCw.buffer(), uRaw, uCw.allocBytes()),
                    new WgpuContext.BindingSlice(
                            xHandle.buffer(), xRawByteOffset, xHandle.bucketBytes()),
                    new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes())
                };
                WgpuFastKernels.Kernel kernel =
                        use16Lane
                                ? WgpuFastKernels.Kernel.GEMV_Q4K_GLU_16
                                : WgpuFastKernels.Kernel.GEMV_Q4K_GLU;
                b.ctx.dispatch(b.pipelineFor(kernel), uni, binds, fx, fy, 1);
            } finally {
                releaseXOnce();
            }
            return b.wrapGpuTensor(DType.FLOAT, outShape, outH);
        }

        synchronized GpuBufferPool.WgpuBufferHandle ensureMaterialized() {
            if (materializedCombined != null) {
                return materializedCombined;
            }
            if (consumedFused || (pnp == null && !xHandle.isLive())) {
                throw new IllegalStateException("DualGemv GPU buffer already consumed or released");
            }
            if (pnp != null) {
                b.normGemvOps.setPendingDualFlushHook(null);
            }
            int m01 = m * 2;
            if (pnp != null) {
                Tensor[] pair =
                        b.normGemvOps.dispatchFusedMultiGemv(
                                new GpuWeightCache.CachedWeight[] {cw0, cw1, cw1},
                                new long[] {rawW0, rawW1, rawW1},
                                new int[] {srow0, srow1, srow1},
                                null,
                                2,
                                false,
                                use16Lane,
                                m,
                                m01,
                                m01,
                                k,
                                true,
                                pnp);
                GpuBufferPool.WgpuBufferHandle outH =
                        (GpuBufferPool.WgpuBufferHandle) pair[0].storage().gpuHandle();
                outH.setRequiredDonations(2 - releasedSlices);
                this.materializedCombined = outH;
                return outH;
            }
            GpuBufferPool.WgpuBufferHandle outH = b.pool.allocateHandle((long) m01 * 4L, false);
            outH.setRequiredDonations(2 - releasedSlices);
            int maxWg = Math.min(65_535, b.ctx.maxWorkgroupsPerDim());
            int groups =
                    (m01 + WgpuFastKernels.GEMV_ROWS_PER_WG - 1) / WgpuFastKernels.GEMV_ROWS_PER_WG;
            int fx = Math.min(groups, maxWg);
            int fy = (groups + fx - 1) / fx;
            MemorySegment dummy = b.pool.dummyZeroBuffer();
            WgpuContext.BindingSlice dummySlice = new WgpuContext.BindingSlice(dummy, 0L, 16L);
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment uni = arena.allocate(64L, 8L);
                uni.fill((byte) 0);
                uni.set(ValueLayout.JAVA_INT, 0L, m);
                uni.set(ValueLayout.JAVA_INT, 4L, m01);
                uni.set(ValueLayout.JAVA_INT, 8L, m01);
                uni.set(ValueLayout.JAVA_INT, 12L, k);
                uni.set(ValueLayout.JAVA_INT, 16L, b.remByteOffset(rawW0, cw0.allocBytes()));
                uni.set(ValueLayout.JAVA_INT, 20L, b.remByteOffset(rawW1, cw1.allocBytes()));
                uni.set(ValueLayout.JAVA_INT, 24L, b.remByteOffset(rawW1, cw1.allocBytes()));
                uni.set(ValueLayout.JAVA_INT, 28L, xElemOff);
                uni.set(ValueLayout.JAVA_INT, 48L, fx);
                uni.set(ValueLayout.JAVA_INT, 52L, srow0);
                uni.set(ValueLayout.JAVA_INT, 56L, srow1);
                uni.set(ValueLayout.JAVA_INT, 60L, srow1);
                WgpuContext.BindingSlice[] binds = {
                    new WgpuContext.BindingSlice(cw0.buffer(), rawW0, cw0.allocBytes()),
                    new WgpuContext.BindingSlice(cw1.buffer(), rawW1, cw1.allocBytes()),
                    new WgpuContext.BindingSlice(cw1.buffer(), rawW1, cw1.allocBytes()),
                    new WgpuContext.BindingSlice(
                            xHandle.buffer(), xRawByteOffset, xHandle.bucketBytes()),
                    dummySlice,
                    dummySlice,
                    dummySlice,
                    new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes())
                };
                WgpuFastKernels.Kernel kernel =
                        use16Lane
                                ? WgpuFastKernels.Kernel.GEMV_Q4K_MULTI_16
                                : WgpuFastKernels.Kernel.GEMV_Q4K_MULTI;
                b.ctx.dispatch(b.pipelineFor(kernel), uni, binds, fx, fy, 1);
            } finally {
                releaseXOnce();
            }
            this.materializedCombined = outH;
            return outH;
        }

        synchronized void onSliceReleased() {
            releasedSlices++;
            if (materializedCombined != null) {
                materializedCombined.tryDonateConsumed();
            } else if (releasedSlices >= 2) {
                releaseXOnce();
            }
        }
    }

    static final class PrefillDualGemmSliceHandle implements GpuBufferHandle {
        final PendingPrefillDualGemm pending;
        final int role;
        private volatile boolean released;

        PrefillDualGemmSliceHandle(PendingPrefillDualGemm pending, int role) {
            this.pending = pending;
            this.role = role;
        }

        GpuBufferPool.WgpuBufferHandle materializeBuffer() {
            return pending.ensureMaterialized(role);
        }

        @Override
        public Object materializeHostArray(DType dtype, int length) {
            return pending.ensureMaterialized(role).materializeHostArray(dtype, length);
        }

        @Override
        public boolean isLive() {
            return !released && pending.isLive(role);
        }

        @Override
        public void donateToPool() {
            if (!released) {
                released = true;
                pending.onSliceReleased(role);
            }
        }
    }

    private static final class PendingPrefillDualGemm {
        final WgpuTensorBackend b;
        final GpuWeightCache.CachedWeight cw0;
        final long rawW0;
        final int srow0;
        final GpuWeightCache.CachedWeight cw1;
        final long rawW1;
        final int srow1;
        final WgpuCoopGemmOps.HalfX hx;
        final boolean ownsHx;
        final int m;
        final int n;
        final int k;

        private GpuBufferPool.WgpuBufferHandle mat0;
        private GpuBufferPool.WgpuBufferHandle mat1;
        private boolean consumedFused;
        private boolean hxReleased;
        private final boolean[] sliceReleased = new boolean[2];

        PendingPrefillDualGemm(
                WgpuTensorBackend b,
                GpuWeightCache.CachedWeight cw0,
                long rawW0,
                int srow0,
                GpuWeightCache.CachedWeight cw1,
                long rawW1,
                int srow1,
                WgpuCoopGemmOps.HalfX hx,
                boolean ownsHx,
                int m,
                int n,
                int k) {
            this.b = b;
            this.cw0 = cw0;
            this.rawW0 = rawW0;
            this.srow0 = srow0;
            this.cw1 = cw1;
            this.rawW1 = rawW1;
            this.srow1 = srow1;
            this.hx = hx;
            this.ownsHx = ownsHx;
            this.m = m;
            this.n = n;
            this.k = k;
            if (!ownsHx) {
                hx.handle().addPin();
            }
        }

        private void releaseHxOnce() {
            if (!hxReleased) {
                hxReleased = true;
                if (ownsHx) {
                    hx.handle().donateToPool();
                } else {
                    hx.handle().releasePin();
                }
            }
        }

        synchronized boolean isLive(int role) {
            GpuBufferPool.WgpuBufferHandle mh = role == 0 ? mat0 : mat1;
            if (mh != null) {
                return mh.isLive();
            }
            return !consumedFused && hx.handle().isLive();
        }

        synchronized Tensor tryDispatchGlu(
                int gateRole, int upRole, int actMode, int[] outShape, int len) {
            if (consumedFused
                    || mat0 != null
                    || mat1 != null
                    || gateRole == upRole
                    || outShape[0] != m
                    || outShape[1] != n
                    || len != m * n
                    || !hx.handle().isLive()) {
                return null;
            }
            b.normGemvOps.flushPending();
            b.ropeKvOps.flushPendingK();
            consumedFused = true;
            GpuWeightCache.CachedWeight gCw = gateRole == 0 ? cw0 : cw1;
            long gRaw = gateRole == 0 ? rawW0 : rawW1;
            int gSrow = gateRole == 0 ? srow0 : srow1;
            GpuWeightCache.CachedWeight uCw = upRole == 0 ? cw0 : cw1;
            long uRaw = upRole == 0 ? rawW0 : rawW1;
            int uSrow = upRole == 0 ? srow0 : srow1;
            int npad = hx.npad();
            long totalWords = (long) m * npad / 2L;
            GpuBufferPool.WgpuBufferHandle halfH = b.pool.allocateHandle(totalWords * 4L, false);
            try {
                MemorySegment uni = WgpuContext.uniformScratch(48);
                uni.set(ValueLayout.JAVA_INT, 0L, m);
                uni.set(ValueLayout.JAVA_INT, 4L, n);
                uni.set(ValueLayout.JAVA_INT, 8L, npad);
                uni.set(ValueLayout.JAVA_INT, 12L, k);
                uni.set(ValueLayout.JAVA_INT, 16L, b.remByteOffset(gRaw, gCw.allocBytes()));
                uni.set(ValueLayout.JAVA_INT, 20L, gSrow);
                uni.set(ValueLayout.JAVA_INT, 24L, b.remByteOffset(uRaw, uCw.allocBytes()));
                uni.set(ValueLayout.JAVA_INT, 28L, uSrow);
                uni.set(ValueLayout.JAVA_INT, 32L, actMode);
                WgpuContext.BindingSlice[] binds = {
                    new WgpuContext.BindingSlice(gCw.buffer(), gRaw, gCw.allocBytes()),
                    new WgpuContext.BindingSlice(uCw.buffer(), uRaw, uCw.allocBytes()),
                    new WgpuContext.BindingSlice(
                            hx.handle().buffer(), 0L, hx.handle().bucketBytes()),
                    new WgpuContext.BindingSlice(halfH.buffer(), 0L, halfH.bucketBytes())
                };
                b.ctx.dispatch(
                        b.ctx.getOrCompileNamed(
                                "coop:GEMM_Q4K_GLU_256",
                                "GEMM_Q4K_GLU_256",
                                WgpuCoopWideKernels.GEMM_Q4K_GLU_256_WGSL),
                        uni,
                        binds,
                        npad / WgpuCoopWideKernels.BN,
                        m / WgpuCoopWideKernels.BM,
                        1);
            } finally {
                releaseHxOnce();
            }
            PreHalfActivationHandle ph = new PreHalfActivationHandle(b, halfH, m, n, npad);
            return Tensor.wrapStorage(TensorStorage.wrapGpuBuffer(DType.FLOAT, len, ph), outShape);
        }

        synchronized GpuBufferPool.WgpuBufferHandle ensureMaterialized(int role) {
            if (consumedFused) {
                throw new IllegalStateException("PrefillDualGemm already consumed by fused GLU");
            }
            if (mat0 == null && mat1 == null) {
                mat0 = b.quantOps.coopOps.materializeCoopQ4KContig(cw0, rawW0, srow0, m, n, k, hx);
                mat1 = b.quantOps.coopOps.materializeCoopQ4KContig(cw1, rawW1, srow1, m, n, k, hx);
                releaseHxOnce();
                if (sliceReleased[0] && mat0 != null) {
                    mat0.tryDonateConsumed();
                }
                if (sliceReleased[1] && mat1 != null) {
                    mat1.tryDonateConsumed();
                }
            }
            return role == 0 ? mat0 : mat1;
        }

        synchronized void onSliceReleased(int role) {
            sliceReleased[role] = true;
            GpuBufferPool.WgpuBufferHandle mh = role == 0 ? mat0 : mat1;
            if (mh != null) {
                mh.tryDonateConsumed();
            } else if (sliceReleased[0] && sliceReleased[1]) {
                releaseHxOnce();
            }
        }
    }
}
