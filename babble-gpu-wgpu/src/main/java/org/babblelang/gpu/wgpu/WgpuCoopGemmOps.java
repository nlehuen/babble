package org.babblelang.gpu.wgpu;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import org.babblelang.runtime.tensor.DType;
import org.babblelang.runtime.tensor.StorageFormat;
import org.babblelang.runtime.tensor.Tensor;

/**
 * Tensor-core cooperative-matrix {@code Q4_K} / {@code Q6_K} prefill GEMM dispatcher for {@link
 * WgpuQuantOps} ({@code BIP092-D9}).
 */
final class WgpuCoopGemmOps {

    /** {@code f16} activations zero-padded to a multiple of {@link WgpuCoopKernels#BN} columns. */
    record HalfX(GpuBufferPool.WgpuBufferHandle handle, int npad) {}

    /** Minimum activation columns (prompt tokens) before tensor-core GEMM beats the old path. */
    static final int COOP_MIN_N = 32;

    static int coopPaddedCols(int n) {
        int tileN = n > WgpuCoopKernels.BN ? WgpuCoopWideKernels.BN : WgpuCoopKernels.BN;
        return ((n + tileN - 1) / tileN) * tileN;
    }

    boolean coopEligibleX(Tensor x) {
        return b.ctx.hasCooperativeMatrix()
                && x.rank() == 2
                && x.dtype() == DType.FLOAT
                && x.shape()[1] >= COOP_MIN_N
                && (x.shape()[0] & 255) == 0
                && !"false".equalsIgnoreCase(System.getProperty("babble.wgpu.coopGemm", "true"));
    }

    HalfX toHalfPadded(WgpuTensorBackend.DeviceView vx, int k, int n) {
        int npad = coopPaddedCols(n);
        long total = (long) k * npad / 2L;
        GpuBufferPool.WgpuBufferHandle h = b.pool.allocateHandle(total * 4L, false);
        MemorySegment uni = WgpuContext.uniformScratch(32);
        uni.set(ValueLayout.JAVA_INT, 0L, k);
        uni.set(ValueLayout.JAVA_INT, 4L, n);
        uni.set(ValueLayout.JAVA_INT, 8L, npad);
        uni.set(ValueLayout.JAVA_INT, 12L, vx.elemOffsetInBinding());
        uni.set(ValueLayout.JAVA_INT, 16L, (int) total);
        uni.set(ValueLayout.JAVA_INT, 20L, WgpuTensorBackend.WG_STRIDE_1D);
        WgpuContext.BindingSlice[] binds = {
            vx.toBindingSlice(), new WgpuContext.BindingSlice(h.buffer(), 0L, h.bucketBytes())
        };
        b.dispatch1D(
                b.ctx.getOrCompileNamed(
                        "coop:X_TO_F16_PAD", "X_TO_F16_PAD", WgpuCoopKernels.X_TO_F16_PAD_WGSL),
                uni,
                binds,
                (int) total);
        return new HalfX(h, npad);
    }

    /**
     * Tensor-core prefill GEMM ({@link WgpuCoopWideKernels} for {@code N > 128}, {@link
     * WgpuCoopKernels} otherwise) for {@code Q4_K} / {@code Q6_K} weights, or {@code null} when the
     * device, format, or shape is unsupported.
     */
    Tensor tryCoopGemm(
            StorageFormat fmt,
            GpuWeightCache.CachedWeight cw,
            long rawW,
            int startRow,
            int m,
            int n,
            int k,
            HalfX hx) {
        int rem = b.remByteOffset(rawW, cw.allocBytes());
        int npad = hx.npad();
        int nb = k >>> 8;
        boolean can256 =
                ((fmt == StorageFormat.Q4_K && (rem & 3) == 0)
                                || (fmt == StorageFormat.Q6_K && (rem & 1) == 0))
                        && npad >= WgpuCoopWideKernels.BN
                        && (npad % WgpuCoopWideKernels.BN) == 0
                        && (m % WgpuCoopWideKernels.BM_WIDE) == 0;
        long tiles256 =
                can256
                        ? (long) (m / WgpuCoopWideKernels.BM_WIDE) * (npad / WgpuCoopWideKernels.BN)
                        : 0L;
        int splitK = 1;
        boolean use256 = false;
        if (can256) {
            if (tiles256 >= 180L && fmt == StorageFormat.Q4_K) {
                use256 = true;
            } else if (tiles256 > 0L && tiles256 < 180L && nb >= 32) {
                use256 = true;
                splitK = Math.min(8, Math.max(2, (int) ((480L + tiles256 - 1L) / tiles256)));
            }
        }
        boolean use64x128 =
                !use256
                        && npad >= WgpuCoopWideKernels.BN_128
                        && (npad % WgpuCoopWideKernels.BN_128) == 0
                        && (m % WgpuCoopWideKernels.BM) == 0
                        && ((fmt == StorageFormat.Q4_K && (rem & 3) == 0)
                                || (fmt == StorageFormat.Q6_K && (rem & 1) == 0));
        boolean usePrefetched128 =
                !use256
                        && !use64x128
                        && (m % WgpuCoopKernels.BM) == 0
                        && (npad % WgpuCoopKernels.BN) == 0
                        && ((fmt == StorageFormat.Q4_K && (rem & 3) == 0)
                                || (fmt == StorageFormat.Q6_K && (rem & 1) == 0));
        int tileM =
                use256
                        ? WgpuCoopWideKernels.BM_WIDE
                        : (use64x128 ? WgpuCoopWideKernels.BM : WgpuCoopKernels.BM);
        int tileN =
                use256
                        ? WgpuCoopWideKernels.BN
                        : (use64x128 ? WgpuCoopWideKernels.BN_128 : WgpuCoopKernels.BN);
        if (m % tileM != 0 || npad % tileN != 0 || npad / tileN > 65_535) {
            return null;
        }
        String key;
        String wgsl;
        if (use256) {
            if (fmt == StorageFormat.Q4_K) {
                key = "GEMM_Q4K_COOP_256";
                wgsl = WgpuCoopWideKernels.GEMM_Q4K_256_WGSL;
            } else {
                key = "GEMM_Q6K_COOP_256";
                wgsl = WgpuCoopWideKernels.GEMM_Q6K_256_WGSL;
            }
        } else if (use64x128) {
            if (fmt == StorageFormat.Q4_K) {
                key = "GEMM_Q4K_COOP_128";
                wgsl = WgpuCoopWideKernels.GEMM_Q4K_128_WGSL;
            } else {
                key = "GEMM_Q6K_COOP_128";
                wgsl = WgpuCoopWideKernels.GEMM_Q6K_128_WGSL;
            }
        } else if (usePrefetched128) {
            if (fmt == StorageFormat.Q4_K) {
                key = "GEMM_Q4K_COOP";
                wgsl = WgpuCoopKernels.GEMM_Q4K_WGSL;
            } else {
                key = "GEMM_Q6K_COOP";
                wgsl = WgpuCoopKernels.GEMM_Q6K_WGSL;
            }
        } else {
            return null;
        }
        int sbPerSplit = splitK > 1 ? (nb + splitK - 1) / splitK : 0;
        int effSplits = splitK > 1 ? (nb + sbPerSplit - 1) / sbPerSplit : 1;
        GpuBufferPool.WgpuBufferHandle outH = b.pool.allocateHandle((long) m * npad * 4L, false);
        GpuBufferPool.WgpuBufferHandle dstH =
                effSplits > 1
                        ? b.pool.allocateHandle((long) effSplits * m * npad * 4L, false)
                        : outH;
        MemorySegment uni = WgpuContext.uniformScratch(WgpuCoopKernels.PARAMS_BYTES);
        uni.set(ValueLayout.JAVA_INT, 0L, m);
        uni.set(ValueLayout.JAVA_INT, 4L, npad);
        uni.set(ValueLayout.JAVA_INT, 8L, k);
        uni.set(ValueLayout.JAVA_INT, 12L, rem);
        uni.set(ValueLayout.JAVA_INT, 16L, startRow);
        uni.set(ValueLayout.JAVA_INT, 20L, effSplits > 1 ? sbPerSplit : 0);
        WgpuContext.BindingSlice[] binds = {
            new WgpuContext.BindingSlice(cw.buffer(), rawW, cw.allocBytes()),
            new WgpuContext.BindingSlice(hx.handle().buffer(), 0L, hx.handle().bucketBytes()),
            new WgpuContext.BindingSlice(dstH.buffer(), 0L, dstH.bucketBytes())
        };
        b.ctx.dispatch(
                b.ctx.getOrCompileNamed("coop:" + key, key, wgsl),
                uni,
                binds,
                npad / tileN,
                m / tileM,
                effSplits);
        if (effSplits > 1) {
            int mn4 = (m * npad) >>> 2;
            MemorySegment runi = WgpuContext.uniformScratch(16);
            runi.set(ValueLayout.JAVA_INT, 0L, mn4);
            runi.set(ValueLayout.JAVA_INT, 4L, effSplits);
            runi.set(ValueLayout.JAVA_INT, 8L, WgpuTensorBackend.WG_STRIDE_1D);
            WgpuContext.BindingSlice[] rbinds = {
                new WgpuContext.BindingSlice(dstH.buffer(), 0L, dstH.bucketBytes()),
                new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes())
            };
            b.dispatch1D(
                    b.ctx.getOrCompileNamed(
                            "coop:SPLITK_REDUCE_F32",
                            "SPLITK_REDUCE_F32",
                            WgpuCoopWideKernels.SPLITK_REDUCE_F32_WGSL),
                    runi,
                    rbinds,
                    mn4);
            dstH.donateToPool();
        }
        Tensor full = b.wrapGpuTensor(DType.FLOAT, new int[] {m, npad}, outH);
        return npad == n ? full : full.slice(1, 0, n, 1);
    }

    GpuBufferPool.WgpuBufferHandle materializeCoopQ4KContig(
            GpuWeightCache.CachedWeight cw,
            long rawW,
            int startRow,
            int m,
            int n,
            int k,
            HalfX hx) {
        Tensor t = tryCoopGemm(StorageFormat.Q4_K, cw, rawW, startRow, m, n, k, hx);
        if (t == null) {
            throw new IllegalStateException("Cooperative Q4_K fallback GEMM failed");
        }
        if (t.isContiguous()
                && t.offset() == 0L
                && t.storage().gpuHandle() instanceof GpuBufferPool.WgpuBufferHandle wh) {
            return wh;
        }
        Tensor contig = b.contiguous(t);
        t.storage().gpuHandle().tryDonateConsumed();
        return (GpuBufferPool.WgpuBufferHandle) contig.storage().gpuHandle();
    }

    Tensor[] tryPrefillMultiQ4K(Tensor[] weights, Tensor x, DType accumDt) {
        int nW = weights.length;
        int k = x.shape()[0];
        int n = x.shape()[1];
        if (n <= WgpuCoopKernels.BN || (k & 255) != 0) {
            return null;
        }
        int npad = coopPaddedCols(n);
        if (npad < WgpuCoopWideKernels.BN_128
                || (npad % WgpuCoopWideKernels.BN_128) != 0
                || npad / WgpuCoopWideKernels.BN_128 > 65_535) {
            return null;
        }
        int fuseCount = 0;
        for (int i = 0; i < nW; i++) {
            Tensor wi = weights[i];
            if (wi.dtype() != DType.FLOAT
                    || wi.rank() != 2
                    || !wi.isContiguous()
                    || wi.shape()[1] != k
                    || (wi.shape()[0] % WgpuCoopWideKernels.BM) != 0
                    || (wi.offset() % k) != 0L
                    || wi.storage().format() != StorageFormat.Q4_K) {
                break;
            }
            fuseCount++;
        }
        if (fuseCount < 2) {
            return null;
        }
        GpuWeightCache.CachedWeight[] cws = new GpuWeightCache.CachedWeight[fuseCount];
        long[] rawWs = new long[fuseCount];
        int[] srows = new int[fuseCount];
        int blk = StorageFormat.Q4_K.blockElements();
        long mSum = 0L;
        for (int i = 0; i < fuseCount; i++) {
            Tensor wi = weights[i];
            GpuWeightCache.CachedWeight cw = b.weightCache.getOrUpload(wi.storage());
            if (cw == null) {
                return null;
            }
            long rawW = cw.rawByteOffset();
            int srow = (int) (wi.offset() / k);
            if (wi.offset() > 0L && (wi.offset() % blk) == 0L) {
                rawW += StorageFormat.Q4_K.byteSizeForElements(wi.offset());
                srow = 0;
            }
            if ((b.remByteOffset(rawW, cw.allocBytes()) & 3) != 0) {
                return null;
            }
            cws[i] = cw;
            rawWs[i] = rawW;
            srows[i] = srow;
            mSum += wi.shape()[0];
        }
        if (mSum <= 0L
                || mSum * npad > Integer.MAX_VALUE
                || mSum / WgpuCoopWideKernels.BM > 65_535) {
            return null;
        }
        int m0 = weights[0].shape()[0];
        int m01 = m0 + weights[1].shape()[0];
        int m012 = (int) mSum;
        WgpuTensorBackend.DeviceView vx = null;
        HalfX hx;
        boolean ownsHx;
        if (x.isContiguous()
                && x.offset() == 0L
                && x.storage().gpuHandle() instanceof WgpuDualGemvOps.PreHalfActivationHandle phh
                && phh.isLive()
                && phh.npad() == npad) {
            hx = new HalfX(phh.halfHandle(), phh.npad());
            ownsHx = false;
        } else {
            vx = b.ensureContigDeviceView(x);
            hx = toHalfPadded(vx, k, n);
            ownsHx = true;
        }
        GpuBufferPool.WgpuBufferHandle outH = b.pool.allocateHandle((long) m012 * npad * 4L, false);
        outH.setRequiredDonations(fuseCount);
        int last = fuseCount - 1;
        MemorySegment uni = WgpuContext.uniformScratch(48);
        uni.set(ValueLayout.JAVA_INT, 0L, m0);
        uni.set(ValueLayout.JAVA_INT, 4L, m01);
        uni.set(ValueLayout.JAVA_INT, 8L, m012);
        uni.set(ValueLayout.JAVA_INT, 12L, npad);
        uni.set(ValueLayout.JAVA_INT, 16L, k);
        uni.set(ValueLayout.JAVA_INT, 20L, b.remByteOffset(rawWs[0], cws[0].allocBytes()));
        uni.set(ValueLayout.JAVA_INT, 24L, b.remByteOffset(rawWs[1], cws[1].allocBytes()));
        uni.set(ValueLayout.JAVA_INT, 28L, b.remByteOffset(rawWs[last], cws[last].allocBytes()));
        uni.set(ValueLayout.JAVA_INT, 32L, srows[0]);
        uni.set(ValueLayout.JAVA_INT, 36L, srows[1]);
        uni.set(ValueLayout.JAVA_INT, 40L, srows[last]);
        WgpuContext.BindingSlice[] binds = {
            new WgpuContext.BindingSlice(cws[0].buffer(), rawWs[0], cws[0].allocBytes()),
            new WgpuContext.BindingSlice(cws[1].buffer(), rawWs[1], cws[1].allocBytes()),
            new WgpuContext.BindingSlice(cws[last].buffer(), rawWs[last], cws[last].allocBytes()),
            new WgpuContext.BindingSlice(hx.handle().buffer(), 0L, hx.handle().bucketBytes()),
            new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes())
        };
        b.ctx.dispatch(
                b.ctx.getOrCompileNamed(
                        "coop:GEMM_Q4K_MULTI_128",
                        "GEMM_Q4K_MULTI_128",
                        WgpuCoopWideKernels.GEMM_Q4K_MULTI_128_WGSL),
                uni,
                binds,
                npad / WgpuCoopWideKernels.BN_128,
                m012 / WgpuCoopWideKernels.BM,
                1);
        Tensor combined = b.wrapGpuTensor(DType.FLOAT, new int[] {m012, npad}, outH);
        if (npad != n) {
            combined = combined.slice(1, 0, n, 1);
        }
        Tensor[] outs = new Tensor[nW];
        outs[0] = combined.slice(0, 0, m0, 1);
        outs[1] = combined.slice(0, m0, m01, 1);
        if (fuseCount == 3) {
            outs[2] = combined.slice(0, m01, m012, 1);
        } else if (nW == 3) {
            Tensor rem = q.tryQuantMatmulWithSharedX(weights[2], x, vx, hx, null, 1.0f, accumDt);
            outs[2] =
                    rem != null ? rem : WgpuQuantOps.cpuSingleMatmul(weights[2], x, null, accumDt);
        }
        if (ownsHx) {
            hx.handle().donateToPool();
        }
        if (vx != null) {
            vx.releaseIfTemporary();
        }
        return outs;
    }

    Tensor[] tryPrefillDualQ4K(Tensor w0, Tensor w1, Tensor x) {
        if (w0.dtype() != DType.FLOAT
                || w1.dtype() != DType.FLOAT
                || w0.rank() != 2
                || w1.rank() != 2
                || !w0.isContiguous()
                || !w1.isContiguous()
                || w0.storage().format() != StorageFormat.Q4_K
                || w1.storage().format() != StorageFormat.Q4_K) {
            return null;
        }
        int m = w0.shape()[0];
        int k = w0.shape()[1];
        int n = x.shape()[1];
        if (w1.shape()[0] != m
                || w1.shape()[1] != k
                || x.shape()[0] != k
                || n <= WgpuCoopKernels.BN
                || (k & 255) != 0
                || (m % WgpuCoopWideKernels.BM) != 0
                || (w0.offset() % k) != 0L
                || (w1.offset() % k) != 0L) {
            return null;
        }
        int npad = coopPaddedCols(n);
        if (npad < WgpuCoopWideKernels.BN
                || (npad % WgpuCoopWideKernels.BN) != 0
                || npad / WgpuCoopWideKernels.BN > 65_535) {
            return null;
        }
        GpuWeightCache.CachedWeight cw0 = b.weightCache.getOrUpload(w0.storage());
        GpuWeightCache.CachedWeight cw1 =
                cw0 != null ? b.weightCache.getOrUpload(w1.storage()) : null;
        if (cw0 == null || cw1 == null) {
            return null;
        }
        int blk = StorageFormat.Q4_K.blockElements();
        long rawW0 = cw0.rawByteOffset();
        int srow0 = (int) (w0.offset() / k);
        if (w0.offset() > 0L && (w0.offset() % blk) == 0L) {
            rawW0 += StorageFormat.Q4_K.byteSizeForElements(w0.offset());
            srow0 = 0;
        }
        long rawW1 = cw1.rawByteOffset();
        int srow1 = (int) (w1.offset() / k);
        if (w1.offset() > 0L && (w1.offset() % blk) == 0L) {
            rawW1 += StorageFormat.Q4_K.byteSizeForElements(w1.offset());
            srow1 = 0;
        }
        if ((b.remByteOffset(rawW0, cw0.allocBytes()) & 3) != 0
                || (b.remByteOffset(rawW1, cw1.allocBytes()) & 3) != 0) {
            return null;
        }
        HalfX hx;
        boolean ownsHx;
        if (x.isContiguous()
                && x.offset() == 0L
                && x.storage().gpuHandle() instanceof WgpuDualGemvOps.PreHalfActivationHandle phh
                && phh.isLive()
                && phh.npad() == npad) {
            hx = new HalfX(phh.halfHandle(), phh.npad());
            ownsHx = false;
        } else {
            WgpuTensorBackend.DeviceView vx = b.ensureContigDeviceView(x);
            hx = toHalfPadded(vx, k, n);
            vx.releaseIfTemporary();
            ownsHx = true;
        }
        Tensor[] res =
                WgpuDualGemvOps.tryCreateLazyPrefillDual(
                        b, cw0, rawW0, srow0, cw1, rawW1, srow1, hx, ownsHx, m, n, k);
        if (res == null && ownsHx) {
            hx.handle().donateToPool();
        }
        return res;
    }

    private final WgpuTensorBackend b;
    private final WgpuQuantOps q;

    WgpuCoopGemmOps(WgpuTensorBackend backend, WgpuQuantOps quantOps) {
        this.b = backend;
        this.q = quantOps;
    }
}
