package org.babblelang.gpu.wgpu;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Arrays;
import org.babblelang.gpu.wgsl.WgslCompiledShader;
import org.babblelang.gpu.wgsl.WgslFusedKernelGen;
import org.babblelang.gpu.wgsl.WgslKernelId;
import org.babblelang.runtime.tensor.DType;
import org.babblelang.runtime.tensor.Tensor;
import org.babblelang.runtime.tensor.TensorBackend.ReduceOp;

/**
 * Reduction, top-k, fused elementwise DAG, normalization, and softmax WGSL dispatchers for {@link
 * WgpuTensorBackend} ({@code BIP092-I5}).
 */
final class WgpuNormOps {

    private final WgpuTensorBackend b;
    private final WgpuDenseOps d;

    WgpuNormOps(WgpuTensorBackend backend, WgpuDenseOps denseOps) {
        this.b = backend;
        this.d = denseOps;
    }

    Tensor tryReduce(ReduceOp op, Tensor x, int[] axes, boolean keepDims) {
        DType dt = x.dtype();
        if ((dt != DType.FLOAT && dt != DType.INT) || (dt == DType.INT && op == ReduceOp.MEAN)) {
            return null;
        }
        int rank = x.rank();
        long size = x.size();
        if (size <= 0L || size > Integer.MAX_VALUE || !d.shouldOffload(size, x)) {
            return null;
        }
        int ax;
        int[] srcShape = x.shape();
        int[] outShape;
        int reduceLen;
        int innerSize;
        int outLen;
        if (axes == null || axes.length == 0 || (rank == 0)) {
            if (op == ReduceOp.ARGMAX && rank > 1) {
                return null;
            }
            reduceLen = (int) size;
            innerSize = 1;
            outLen = 1;
            outShape = keepDims ? new int[rank] : new int[0];
            if (keepDims) {
                Arrays.fill(outShape, 1);
            }
        } else if (axes.length == 1) {
            ax = WgpuTensorBackend.normalizeAxis(axes[0], rank);
            reduceLen = srcShape[ax];
            if (reduceLen <= 0) {
                return null;
            }
            long inner = 1L;
            for (int d = ax + 1; d < rank; d++) {
                inner *= srcShape[d];
            }
            innerSize = (int) inner;
            outLen = (int) (size / reduceLen);
            if (keepDims) {
                outShape = srcShape.clone();
                outShape[ax] = 1;
            } else {
                outShape = new int[rank - 1];
                for (int d = 0, j = 0; d < rank; d++) {
                    if (d != ax) {
                        outShape[j++] = srcShape[d];
                    }
                }
            }
        } else {
            return null;
        }

        int opCode =
                switch (op) {
                    case SUM -> 0;
                    case MEAN -> 1;
                    case MAX -> 2;
                    case MIN -> 3;
                    case PROD -> 4;
                    case ARGMAX -> 5;
                };
        DType outDt = op == ReduceOp.ARGMAX ? DType.INT : dt;
        WgpuTensorBackend.DeviceView vx = b.ensureContigDeviceView(x);
        if (op == ReduceOp.ARGMAX
                && dt == DType.FLOAT
                && outLen == 1
                && innerSize == 1
                && reduceLen >= 8_192) {
            Tensor fastArgmax = dispatchTwoStageArgmax1D(vx, reduceLen, outShape);
            vx.releaseIfTemporary();
            return fastArgmax;
        }
        GpuBufferPool.WgpuBufferHandle outHandle = b.pool.allocateHandle((long) outLen * 4L, false);
        WgslKernelId kid =
                dt == DType.FLOAT ? WgslKernelId.REDUCE_AXIS_F32 : WgslKernelId.REDUCE_AXIS_I32;
        boolean wgCoop = dt == DType.FLOAT && reduceLen >= 256 && outLen <= 4096;
        int rowStride = Math.min(65_535, b.ctx.maxWorkgroupsPerDim());
        MemorySegment uni = WgpuContext.uniformScratch(32);
        uni.set(ValueLayout.JAVA_INT, 0L, outLen);
        uni.set(ValueLayout.JAVA_INT, 4L, wgCoop ? rowStride : WgpuTensorBackend.WG_STRIDE_1D);
        uni.set(ValueLayout.JAVA_INT, 8L, opCode);
        uni.set(ValueLayout.JAVA_INT, 12L, reduceLen);
        uni.set(ValueLayout.JAVA_INT, 16L, innerSize);
        uni.set(ValueLayout.JAVA_INT, 20L, vx.elemOffsetInBinding());
        uni.set(ValueLayout.JAVA_INT, 24L, 0);
        uni.set(ValueLayout.JAVA_INT, 28L, wgCoop ? 1 : 0);
        WgpuContext.BindingSlice[] binds = {
            vx.toBindingSlice(),
            new WgpuContext.BindingSlice(outHandle.buffer(), 0L, outHandle.bucketBytes())
        };
        if (wgCoop) {
            b.dispatchRows(b.pipelineFor(kid), uni, binds, outLen);
        } else {
            b.dispatch1D(b.pipelineFor(kid), uni, binds, outLen);
        }
        vx.releaseIfTemporary();
        return b.wrapGpuTensor(outDt, outShape, outHandle);
    }

    private static final int ARGMAX_PARTIAL_WGS = 128;

    private static final String ARGMAX_2STAGE_WGSL =
            """
            struct Params {
                n: u32,
                in_off: u32,
                stage: u32,
                n_wgs: u32,
            }
            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> src: array<f32>;
            @group(0) @binding(2) var<storage, read_write> part_val: array<f32>;
            @group(0) @binding(3) var<storage, read_write> part_idx: array<i32>;
            @group(0) @binding(4) var<storage, read_write> out_idx: array<i32>;

            var<workgroup> wg_val: array<f32, 256>;
            var<workgroup> wg_idx: array<i32, 256>;

            fn argmax_prefers(cand_v: f32, cand_i: i32, cur_v: f32, cur_i: i32) -> bool {
                let cand_nan = cand_v != cand_v;
                let cur_nan = cur_v != cur_v;
                if (cand_nan && !cur_nan) {
                    return true;
                }
                if (cand_nan && cur_nan) {
                    return cand_i < cur_i;
                }
                if (cur_nan) {
                    return false;
                }
                return cand_v > cur_v || (cand_v == cur_v && cand_i < cur_i);
            }

            @compute @workgroup_size(256, 1, 1)
            fn main(@builtin(workgroup_id) wid: vec3<u32>, @builtin(local_invocation_index) tid: u32) {
                var best_v: f32 = -3.402823466e+38;
                var best_i: i32 = 2147483647;
                if (params.stage == 0u) {
                    let stride = params.n_wgs * 256u;
                    for (var idx: u32 = wid.x * 256u + tid; idx < params.n; idx = idx + stride) {
                        let v = src[params.in_off + idx];
                        let ii = i32(idx);
                        if (best_i == 2147483647 || argmax_prefers(v, ii, best_v, best_i)) {
                            best_v = v;
                            best_i = ii;
                        }
                    }
                } else if (tid < params.n_wgs) {
                    best_v = part_val[tid];
                    best_i = part_idx[tid];
                }
                wg_val[tid] = best_v;
                wg_idx[tid] = best_i;
                workgroupBarrier();
                for (var s: u32 = 128u; s > 0u; s = s >> 1u) {
                    if (tid < s) {
                        let oi = wg_idx[tid + s];
                        if (oi != 2147483647) {
                            let ov = wg_val[tid + s];
                            let ci = wg_idx[tid];
                            if (ci == 2147483647 || argmax_prefers(ov, oi, wg_val[tid], ci)) {
                                wg_val[tid] = ov;
                                wg_idx[tid] = oi;
                            }
                        }
                    }
                    workgroupBarrier();
                }
                if (tid == 0u) {
                    if (params.stage == 0u) {
                        part_val[wid.x] = wg_val[0];
                        part_idx[wid.x] = wg_idx[0];
                    } else {
                        out_idx[0] = wg_idx[0];
                    }
                }
            }
            """;

    private Tensor dispatchTwoStageArgmax1D(
            WgpuTensorBackend.DeviceView vx, int reduceLen, int[] outShape) {
        MemorySegment dummy = b.pool.dummyZeroBuffer();
        GpuBufferPool.WgpuBufferHandle partVal =
                b.pool.allocateHandle(ARGMAX_PARTIAL_WGS * 4L, false);
        GpuBufferPool.WgpuBufferHandle partIdx =
                b.pool.allocateHandle(ARGMAX_PARTIAL_WGS * 4L, false);
        GpuBufferPool.WgpuBufferHandle outHandle = b.pool.allocateHandle(4L, false);
        WgpuContext.PipelineEntry pipe =
                b.ctx.getOrCompileNamed("fast:ARGMAX_2STAGE", "ARGMAX_2STAGE", ARGMAX_2STAGE_WGSL);
        WgpuContext.BindingSlice[] binds = {
            vx.toBindingSlice(),
            new WgpuContext.BindingSlice(partVal.buffer(), 0L, partVal.bucketBytes()),
            new WgpuContext.BindingSlice(partIdx.buffer(), 0L, partIdx.bucketBytes()),
            new WgpuContext.BindingSlice(outHandle.buffer(), 0L, outHandle.bucketBytes())
        };
        MemorySegment uni1 = WgpuContext.uniformScratch(16);
        uni1.set(ValueLayout.JAVA_INT, 0L, reduceLen);
        uni1.set(ValueLayout.JAVA_INT, 4L, vx.elemOffsetInBinding());
        uni1.set(ValueLayout.JAVA_INT, 8L, 0);
        uni1.set(ValueLayout.JAVA_INT, 12L, ARGMAX_PARTIAL_WGS);
        b.ctx.dispatch(pipe, uni1, binds, ARGMAX_PARTIAL_WGS, 1, 1);

        MemorySegment uni2 = WgpuContext.uniformScratch(16);
        uni2.set(ValueLayout.JAVA_INT, 0L, reduceLen);
        uni2.set(ValueLayout.JAVA_INT, 4L, 0);
        uni2.set(ValueLayout.JAVA_INT, 8L, 1);
        uni2.set(ValueLayout.JAVA_INT, 12L, ARGMAX_PARTIAL_WGS);
        WgpuContext.BindingSlice[] binds2 = {
            new WgpuContext.BindingSlice(dummy, 0L, 16L), binds[1], binds[2], binds[3]
        };
        b.ctx.dispatch(pipe, uni2, binds2, 1, 1, 1);
        partVal.donateToPool();
        partIdx.donateToPool();
        return b.wrapGpuTensor(DType.INT, outShape, outHandle);
    }

    Tensor[] tryTopk(Tensor x, int axis, int k) {
        if (x.dtype() != DType.FLOAT || x.rank() == 0 || k <= 0 || k > 64) {
            return null;
        }
        int[] sh = x.shape();
        int ax = WgpuTensorBackend.normalizeAxis(axis, sh.length);
        int axisLen = sh[ax];
        if (k > axisLen || axisLen <= 0) {
            return null;
        }
        long size = x.size();
        if (size <= 0L || size > Integer.MAX_VALUE || !d.shouldOffload(size, x)) {
            return null;
        }
        int sliceCount = (int) (size / axisLen);
        long inner = 1L;
        for (int d = ax + 1; d < sh.length; d++) {
            inner *= sh[d];
        }
        int[] outShape = sh.clone();
        outShape[ax] = k;
        long outElems = (long) sliceCount * k;

        WgpuTensorBackend.DeviceView vx = b.ensureContigDeviceView(x);
        GpuBufferPool.WgpuBufferHandle valsHandle = b.pool.allocateHandle(outElems * 4L, false);
        GpuBufferPool.WgpuBufferHandle idxsHandle = b.pool.allocateHandle(outElems * 4L, false);
        boolean wgCoop = axisLen >= 256 && sliceCount <= 4096;
        int rowStride = Math.min(65_535, b.ctx.maxWorkgroupsPerDim());
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment uni = arena.allocate(32L, 8L);
            uni.fill((byte) 0);
            uni.set(ValueLayout.JAVA_INT, 0L, sliceCount);
            uni.set(ValueLayout.JAVA_INT, 4L, wgCoop ? rowStride : WgpuTensorBackend.WG_STRIDE_1D);
            uni.set(ValueLayout.JAVA_INT, 8L, axisLen);
            uni.set(ValueLayout.JAVA_INT, 12L, k);
            uni.set(ValueLayout.JAVA_INT, 16L, (int) inner);
            uni.set(ValueLayout.JAVA_INT, 20L, vx.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 24L, wgCoop ? 1 : 0);
            WgpuContext.BindingSlice[] binds = {
                vx.toBindingSlice(),
                new WgpuContext.BindingSlice(valsHandle.buffer(), 0L, valsHandle.bucketBytes()),
                new WgpuContext.BindingSlice(idxsHandle.buffer(), 0L, idxsHandle.bucketBytes())
            };
            if (wgCoop) {
                b.dispatchRows(b.pipelineFor(WgslKernelId.TOPK_F32), uni, binds, sliceCount);
            } else {
                b.dispatch1D(b.pipelineFor(WgslKernelId.TOPK_F32), uni, binds, sliceCount);
            }
        }
        vx.releaseIfTemporary();
        return new Tensor[] {
            b.wrapGpuTensor(DType.FLOAT, outShape, valsHandle),
            b.wrapGpuTensor(DType.INT, outShape, idxsHandle)
        };
    }

    Tensor tryEvalFusedKernel(
            DType dtype,
            String[] ops,
            int[] leftRefs,
            int[] rightRefs,
            int[] thirdRefs,
            boolean[] isUnary,
            Object[] inputs,
            int[] outShape,
            int len,
            boolean reuseFirstUnique) {
        if (dtype != DType.FLOAT || len <= 0 || inputs.length == 0 || ops.length == 0) {
            return null;
        }
        Tensor fusedGlu =
                WgpuDualGemvOps.tryFuseGlu(
                        ops, leftRefs, rightRefs, thirdRefs, isUnary, inputs, outShape, len);
        if (fusedGlu != null) {
            if (reuseFirstUnique && inputs[0] instanceof Tensor firstT) {
                b.maybeDonateUniqueInput(firstT, true);
            }
            return fusedGlu;
        }
        b.normGemvOps.flushPending();
        b.ropeKvOps.flushPendingK();
        boolean anyGpu = len >= d.minEagerGpuElems();
        int tensorCount = 0;
        int scalarCount = 0;
        boolean[] isScalar = new boolean[inputs.length];
        for (int i = 0; i < inputs.length; i++) {
            if (inputs[i] instanceof Tensor tt) {
                if (tt.dtype() != DType.FLOAT) {
                    return null;
                }
                if (tt.storage().hasGpuHandle() || tt.storage().format().isMmap()) {
                    anyGpu = true;
                }
                tensorCount++;
            } else if (inputs[i] instanceof Number) {
                isScalar[i] = true;
                scalarCount++;
            } else {
                return null;
            }
        }
        if (!anyGpu || tensorCount == 0 || tensorCount + 1 > b.ctx.maxStorageBindings()) {
            return null;
        }
        for (int s = 0; s < ops.length; s++) {
            boolean tern =
                    !isUnary[s] && thirdRefs != null && s < thirdRefs.length && thirdRefs[s] >= 0;
            if (!WgslFusedKernelGen.isSupportedStep(ops[s], isUnary[s], tern)) {
                return null;
            }
        }

        WgpuBatchOps.BroadcastView[] bViews = new WgpuBatchOps.BroadcastView[tensorCount];
        float[] sVals = new float[scalarCount];
        int ti = 0;
        int si = 0;
        boolean anyBroadcast = false;
        Tensor firstTensor = null;
        for (int i = 0; i < inputs.length; i++) {
            if (isScalar[i]) {
                sVals[si++] = ((Number) inputs[i]).floatValue();
            } else {
                Tensor tt = (Tensor) inputs[i];
                if (i == 0) {
                    firstTensor = tt;
                }
                WgpuBatchOps.BroadcastView bv = d.batchOps.resolveFusedInput(tt, outShape, len);
                if (bv.isSpecial()) {
                    anyBroadcast = true;
                }
                bViews[ti++] = bv;
            }
        }
        if (anyBroadcast) {
            return d.batchOps.tryEvalBroadcastFused(
                    bViews,
                    sVals,
                    isScalar,
                    ops,
                    leftRefs,
                    rightRefs,
                    thirdRefs,
                    isUnary,
                    outShape,
                    len,
                    firstTensor,
                    reuseFirstUnique);
        }

        WgpuTensorBackend.DeviceView[] tViews = new WgpuTensorBackend.DeviceView[tensorCount];
        for (int j = 0; j < tensorCount; j++) {
            tViews[j] = bViews[j].fallback();
        }

        boolean inPlace =
                reuseFirstUnique
                        && !isScalar[0]
                        && firstTensor != null
                        && Arrays.equals(firstTensor.shape(), outShape)
                        && firstTensor.canReuseGpuInPlace()
                        && tViews[0].rawByteOffset() == 0L
                        && tViews[0].handle() == firstTensor.storage().gpuHandle();
        if (inPlace) {
            for (int j = 1; j < tensorCount; j++) {
                if (tViews[j].buffer().equals(tViews[0].buffer())) {
                    inPlace = false;
                    break;
                }
            }
        }

        WgslCompiledShader shader =
                b.shaderRegistry.registerFused(
                        inPlace, isScalar, ops, leftRefs, rightRefs, thirdRefs, isUnary);
        String key =
                WgslFusedKernelGen.buildCacheKey(
                        inPlace, isScalar, ops, leftRefs, rightRefs, thirdRefs, isUnary);
        WgpuContext.PipelineEntry pipe = b.ctx.getOrCompileFused(key, shader.wgslSource());

        GpuBufferPool.WgpuBufferHandle outHandle =
                inPlace ? tViews[0].handle() : b.pool.allocateHandle((long) len * 4L, false);

        try (Arena arena = Arena.ofConfined()) {
            MemorySegment uni = arena.allocate(shader.uniformByteSize(), 8L);
            uni.fill((byte) 0);
            uni.set(ValueLayout.JAVA_INT, 0L, len);
            uni.set(ValueLayout.JAVA_INT, 4L, WgpuTensorBackend.WG_STRIDE_1D);
            long pos = 8L;
            for (int j = 0; j < tensorCount; j++) {
                uni.set(ValueLayout.JAVA_INT, pos, tViews[j].elemOffsetInBinding());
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

            WgpuContext.BindingSlice[] binds =
                    new WgpuContext.BindingSlice[inPlace ? tensorCount : (tensorCount + 1)];
            for (int j = 0; j < tensorCount; j++) {
                binds[j] = tViews[j].toBindingSlice();
            }
            if (!inPlace) {
                binds[tensorCount] =
                        new WgpuContext.BindingSlice(
                                outHandle.buffer(), 0L, outHandle.bucketBytes());
            }
            b.dispatch1D(pipe, uni, binds, len);
        }

        if (inPlace && firstTensor != null) {
            for (int j = 1; j < tensorCount; j++) {
                tViews[j].releaseIfTemporary();
            }
            firstTensor.storage().invalidateHostArrayForGpuWrite();
            return firstTensor;
        }
        for (int j = 0; j < tensorCount; j++) {
            tViews[j].releaseIfTemporary();
        }
        if (firstTensor != null) {
            b.maybeDonateUniqueInput(firstTensor, reuseFirstUnique);
        }
        return b.wrapGpuTensor(DType.FLOAT, outShape, outHandle);
    }

    // --- Normalizations & Softmax ---

    private boolean isLastAxisNorm(Tensor x, int[] axes, boolean keepDims) {
        if (x.dtype() != DType.FLOAT || x.rank() == 0) {
            return false;
        }
        if (axes == null || axes.length == 0) {
            return x.rank() == 1;
        }
        return (keepDims || x.rank() == 1)
                && axes.length == 1
                && WgpuTensorBackend.normalizeAxis(axes[0], x.rank()) == x.rank() - 1;
    }

    Tensor tryRmsNorm(
            Tensor x,
            Tensor weight,
            double eps,
            int[] axes,
            boolean keepDims,
            boolean addsOne,
            boolean divMode) {
        if (!isLastAxisNorm(x, axes, keepDims)) {
            return d.shouldOffload(x.size(), x, weight)
                    ? d.batchOps.tryRmsNormAxis0(x, weight, eps, axes, keepDims, addsOne, divMode)
                    : null;
        }
        int[] sh = x.shape();
        int cols = sh[sh.length - 1];
        long size = x.size();
        if (cols <= 0
                || size <= 0L
                || size > Integer.MAX_VALUE
                || !d.shouldOffload(size, x, weight)) {
            return null;
        }
        if (weight != null && (weight.dtype() != DType.FLOAT || weight.size() != cols)) {
            return null;
        }
        int rows = (int) (size / cols);
        WgpuTensorBackend.DeviceView vx = b.ensureContigDeviceView(x);
        WgpuTensorBackend.DeviceView vw = weight != null ? b.ensureContigDeviceView(weight) : null;
        GpuBufferPool.WgpuBufferHandle outH = b.pool.allocateHandle(size * 4L, false);
        int flags = (vw != null ? 1 : 0) | (addsOne ? 2 : 0) | (divMode ? 4 : 0);
        int rowStride = Math.min(65_535, b.ctx.maxWorkgroupsPerDim());
        MemorySegment dummy = vw == null ? b.pool.dummyZeroBuffer() : null;
        MemorySegment uni = WgpuContext.uniformScratch(32);
        uni.set(ValueLayout.JAVA_INT, 0L, rows);
        uni.set(ValueLayout.JAVA_INT, 4L, cols);
        uni.set(ValueLayout.JAVA_INT, 8L, rowStride);
        uni.set(ValueLayout.JAVA_INT, 12L, flags);
        uni.set(ValueLayout.JAVA_INT, 16L, vx.elemOffsetInBinding());
        uni.set(ValueLayout.JAVA_INT, 20L, vw != null ? vw.elemOffsetInBinding() : 0);
        uni.set(ValueLayout.JAVA_INT, 24L, 0);
        uni.set(ValueLayout.JAVA_FLOAT, 28L, (float) eps);
        WgpuContext.BindingSlice[] binds = {
            vx.toBindingSlice(),
            vw != null ? vw.toBindingSlice() : new WgpuContext.BindingSlice(dummy, 0L, 16L),
            new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes())
        };
        WgslKernelId kid =
                b.ctx.hasSubgroups()
                        ? WgslKernelId.RMS_NORM_SUBGROUP_F32
                        : WgslKernelId.RMS_NORM_F32;
        b.dispatchRows(b.pipelineFor(kid), uni, binds, rows);
        vx.releaseIfTemporary();
        if (vw != null) {
            vw.releaseIfTemporary();
        }
        return b.wrapGpuTensor(DType.FLOAT, sh, outH);
    }

    Tensor tryAddRmsNorm(
            Tensor x,
            Tensor r,
            Tensor weight,
            double eps,
            int[] axes,
            boolean keepDims,
            boolean addsOne,
            boolean divMode,
            boolean reuseX) {
        if (!isLastAxisNorm(x, axes, keepDims)
                || r.dtype() != DType.FLOAT
                || !Arrays.equals(x.shape(), r.shape())) {
            return d.shouldOffload(x.size(), x, r, weight)
                    ? d.batchOps.tryAddRmsNormAxis0(
                            x, r, weight, eps, axes, keepDims, addsOne, divMode, reuseX)
                    : null;
        }
        int[] sh = x.shape();
        int cols = sh[sh.length - 1];
        long size = x.size();
        if (cols <= 0
                || size <= 0L
                || size > Integer.MAX_VALUE
                || !d.shouldOffload(size, x, r, weight)) {
            return null;
        }
        if (weight != null && (weight.dtype() != DType.FLOAT || weight.size() != cols)) {
            return null;
        }
        int rows = (int) (size / cols);
        WgpuTensorBackend.DeviceView vx = b.ensureContigDeviceView(x);
        WgpuTensorBackend.DeviceView vr = b.ensureContigDeviceView(r);
        WgpuTensorBackend.DeviceView vw = weight != null ? b.ensureContigDeviceView(weight) : null;
        GpuBufferPool.WgpuBufferHandle outH = b.pool.allocateHandle(size * 4L, false);
        int flags = (vw != null ? 1 : 0) | (addsOne ? 2 : 0) | (divMode ? 4 : 0);
        int rowStride = Math.min(65_535, b.ctx.maxWorkgroupsPerDim());
        MemorySegment dummy = vw == null ? b.pool.dummyZeroBuffer() : null;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment uni = arena.allocate(32L, 8L);
            uni.set(ValueLayout.JAVA_INT, 0L, rows);
            uni.set(ValueLayout.JAVA_INT, 4L, cols);
            uni.set(ValueLayout.JAVA_INT, 8L, rowStride);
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
            WgslKernelId kid =
                    b.ctx.hasSubgroups()
                            ? WgslKernelId.ADD_RMS_NORM_SUBGROUP_F32
                            : WgslKernelId.ADD_RMS_NORM_F32;
            b.dispatchRows(b.pipelineFor(kid), uni, binds, rows);
        }
        vx.releaseIfTemporary();
        vr.releaseIfTemporary();
        if (vw != null) {
            vw.releaseIfTemporary();
        }
        b.maybeDonateUniqueInput(x, reuseX);
        return b.wrapGpuTensor(DType.FLOAT, sh, outH);
    }

    Tensor[] tryAddRmsNormPair(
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
        if (!isLastAxisNorm(x, axes, keepDims)
                || r.dtype() != DType.FLOAT
                || !Arrays.equals(x.shape(), r.shape())) {
            return d.shouldOffload(x.size(), x, r, weight)
                    ? d.batchOps.tryAddRmsNormPairAxis0(
                            x, r, weight, eps, axes, keepDims, addsOne, divMode, reuseX, reuseR)
                    : null;
        }
        int[] sh = x.shape();
        int cols = sh[sh.length - 1];
        long size = x.size();
        if (cols <= 0
                || size <= 0L
                || size > Integer.MAX_VALUE
                || !d.shouldOffload(size, x, r, weight)) {
            return null;
        }
        if (weight != null && (weight.dtype() != DType.FLOAT || weight.size() != cols)) {
            return null;
        }
        int rows = (int) (size / cols);
        if (rows == 1) {
            Tensor[] lazy =
                    b.normGemvOps.tryCreateLazyPair(
                            x, r, weight, sh, cols, (float) eps, addsOne, divMode, reuseX, reuseR);
            if (lazy != null) {
                return lazy;
            }
        }
        WgpuTensorBackend.DeviceView vx = b.ensureContigDeviceView(x);
        WgpuTensorBackend.DeviceView vr = b.ensureContigDeviceView(r);
        WgpuTensorBackend.DeviceView vw = weight != null ? b.ensureContigDeviceView(weight) : null;
        GpuBufferPool.WgpuBufferHandle hOut = b.pool.allocateHandle(size * 4L, false);
        GpuBufferPool.WgpuBufferHandle yOut = b.pool.allocateHandle(size * 4L, false);
        int flags = (vw != null ? 1 : 0) | (addsOne ? 2 : 0) | (divMode ? 4 : 0);
        int rowStride = Math.min(65_535, b.ctx.maxWorkgroupsPerDim());
        MemorySegment dummy = vw == null ? b.pool.dummyZeroBuffer() : null;
        MemorySegment uni = WgpuContext.uniformScratch(32);
        uni.set(ValueLayout.JAVA_INT, 0L, rows);
        uni.set(ValueLayout.JAVA_INT, 4L, cols);
        uni.set(ValueLayout.JAVA_INT, 8L, rowStride);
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
        WgslKernelId kid =
                b.ctx.hasSubgroups()
                        ? WgslKernelId.ADD_RMS_NORM_PAIR_SUBGROUP_F32
                        : WgslKernelId.ADD_RMS_NORM_PAIR_F32;
        b.dispatchRows(b.pipelineFor(kid), uni, binds, rows);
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

    Tensor tryLayerNorm(
            Tensor x,
            Tensor weight,
            Tensor bias,
            double eps,
            int[] axes,
            boolean keepDims,
            boolean divMode) {
        if (!isLastAxisNorm(x, axes, keepDims)) {
            return null;
        }
        int[] sh = x.shape();
        int cols = sh[sh.length - 1];
        long size = x.size();
        if (cols <= 0
                || size <= 0L
                || size > Integer.MAX_VALUE
                || !d.shouldOffload(size, x, weight, bias)) {
            return null;
        }
        if (weight != null && (weight.dtype() != DType.FLOAT || weight.size() != cols)) {
            return null;
        }
        if (bias != null && (bias.dtype() != DType.FLOAT || bias.size() != cols)) {
            return null;
        }
        int rows = (int) (size / cols);
        WgpuTensorBackend.DeviceView vx = b.ensureContigDeviceView(x);
        WgpuTensorBackend.DeviceView vw = weight != null ? b.ensureContigDeviceView(weight) : null;
        WgpuTensorBackend.DeviceView vb = bias != null ? b.ensureContigDeviceView(bias) : null;
        GpuBufferPool.WgpuBufferHandle outH = b.pool.allocateHandle(size * 4L, false);
        int flags = (vw != null ? 1 : 0) | (vb != null ? 2 : 0) | (divMode ? 4 : 0);
        int rowStride = Math.min(65_535, b.ctx.maxWorkgroupsPerDim());
        MemorySegment dummy = b.pool.dummyZeroBuffer();
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment uni = arena.allocate(32L, 8L);
            uni.set(ValueLayout.JAVA_INT, 0L, rows);
            uni.set(ValueLayout.JAVA_INT, 4L, cols);
            uni.set(ValueLayout.JAVA_INT, 8L, rowStride);
            uni.set(ValueLayout.JAVA_INT, 12L, flags);
            uni.set(ValueLayout.JAVA_INT, 16L, vx.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 20L, vw != null ? vw.elemOffsetInBinding() : 0);
            uni.set(ValueLayout.JAVA_INT, 24L, vb != null ? vb.elemOffsetInBinding() : 0);
            uni.set(ValueLayout.JAVA_FLOAT, 28L, (float) eps);
            WgpuContext.BindingSlice[] binds = {
                vx.toBindingSlice(),
                vw != null ? vw.toBindingSlice() : new WgpuContext.BindingSlice(dummy, 0L, 16L),
                vb != null ? vb.toBindingSlice() : new WgpuContext.BindingSlice(dummy, 0L, 16L),
                new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes())
            };
            b.dispatchRows(b.pipelineFor(WgslKernelId.LAYER_NORM_F32), uni, binds, rows);
        }
        vx.releaseIfTemporary();
        if (vw != null) {
            vw.releaseIfTemporary();
        }
        if (vb != null) {
            vb.releaseIfTemporary();
        }
        return b.wrapGpuTensor(DType.FLOAT, sh, outH);
    }

    Tensor tryAddLayerNorm(
            Tensor x,
            Tensor r,
            Tensor weight,
            Tensor bias,
            double eps,
            int[] axes,
            boolean keepDims,
            boolean divMode,
            boolean reuseX) {
        if (!isLastAxisNorm(x, axes, keepDims)
                || r.dtype() != DType.FLOAT
                || !Arrays.equals(x.shape(), r.shape())) {
            return null;
        }
        int[] sh = x.shape();
        int cols = sh[sh.length - 1];
        long size = x.size();
        if (cols <= 0
                || size <= 0L
                || size > Integer.MAX_VALUE
                || !d.shouldOffload(size, x, r, weight, bias)) {
            return null;
        }
        if (weight != null && (weight.dtype() != DType.FLOAT || weight.size() != cols)) {
            return null;
        }
        if (bias != null && (bias.dtype() != DType.FLOAT || bias.size() != cols)) {
            return null;
        }
        int rows = (int) (size / cols);
        WgpuTensorBackend.DeviceView vx = b.ensureContigDeviceView(x);
        WgpuTensorBackend.DeviceView vr = b.ensureContigDeviceView(r);
        WgpuTensorBackend.DeviceView vw = weight != null ? b.ensureContigDeviceView(weight) : null;
        WgpuTensorBackend.DeviceView vb = bias != null ? b.ensureContigDeviceView(bias) : null;
        GpuBufferPool.WgpuBufferHandle outH = b.pool.allocateHandle(size * 4L, false);
        int flags = (vw != null ? 1 : 0) | (vb != null ? 2 : 0) | (divMode ? 4 : 0);
        int rowStride = Math.min(65_535, b.ctx.maxWorkgroupsPerDim());
        MemorySegment dummy = b.pool.dummyZeroBuffer();
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment uni = arena.allocate(48L, 8L);
            uni.fill((byte) 0);
            uni.set(ValueLayout.JAVA_INT, 0L, rows);
            uni.set(ValueLayout.JAVA_INT, 4L, cols);
            uni.set(ValueLayout.JAVA_INT, 8L, rowStride);
            uni.set(ValueLayout.JAVA_INT, 12L, flags);
            uni.set(ValueLayout.JAVA_INT, 16L, vx.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 20L, vr.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 24L, vw != null ? vw.elemOffsetInBinding() : 0);
            uni.set(ValueLayout.JAVA_FLOAT, 28L, (float) eps);
            uni.set(ValueLayout.JAVA_INT, 32L, vb != null ? vb.elemOffsetInBinding() : 0);
            WgpuContext.BindingSlice[] binds = {
                vx.toBindingSlice(),
                vr.toBindingSlice(),
                vw != null ? vw.toBindingSlice() : new WgpuContext.BindingSlice(dummy, 0L, 16L),
                vb != null ? vb.toBindingSlice() : new WgpuContext.BindingSlice(dummy, 0L, 16L),
                new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes())
            };
            b.dispatchRows(b.pipelineFor(WgslKernelId.ADD_LAYER_NORM_F32), uni, binds, rows);
        }
        vx.releaseIfTemporary();
        vr.releaseIfTemporary();
        if (vw != null) {
            vw.releaseIfTemporary();
        }
        if (vb != null) {
            vb.releaseIfTemporary();
        }
        b.maybeDonateUniqueInput(x, reuseX);
        return b.wrapGpuTensor(DType.FLOAT, sh, outH);
    }

    Tensor[] tryAddLayerNormPair(
            Tensor x,
            Tensor r,
            Tensor weight,
            Tensor bias,
            double eps,
            int[] axes,
            boolean keepDims,
            boolean divMode,
            boolean reuseX) {
        if (!isLastAxisNorm(x, axes, keepDims)
                || r.dtype() != DType.FLOAT
                || !Arrays.equals(x.shape(), r.shape())
                || b.ctx.maxStorageBindings() < 6) {
            return null;
        }
        int[] sh = x.shape();
        int cols = sh[sh.length - 1];
        long size = x.size();
        if (cols <= 0
                || size <= 0L
                || size > Integer.MAX_VALUE
                || !d.shouldOffload(size, x, r, weight, bias)) {
            return null;
        }
        if (weight != null && (weight.dtype() != DType.FLOAT || weight.size() != cols)) {
            return null;
        }
        if (bias != null && (bias.dtype() != DType.FLOAT || bias.size() != cols)) {
            return null;
        }
        int rows = (int) (size / cols);
        WgpuTensorBackend.DeviceView vx = b.ensureContigDeviceView(x);
        WgpuTensorBackend.DeviceView vr = b.ensureContigDeviceView(r);
        WgpuTensorBackend.DeviceView vw = weight != null ? b.ensureContigDeviceView(weight) : null;
        WgpuTensorBackend.DeviceView vb = bias != null ? b.ensureContigDeviceView(bias) : null;
        GpuBufferPool.WgpuBufferHandle hOut = b.pool.allocateHandle(size * 4L, false);
        GpuBufferPool.WgpuBufferHandle yOut = b.pool.allocateHandle(size * 4L, false);
        int flags = (vw != null ? 1 : 0) | (vb != null ? 2 : 0) | (divMode ? 4 : 0);
        int rowStride = Math.min(65_535, b.ctx.maxWorkgroupsPerDim());
        MemorySegment dummy = b.pool.dummyZeroBuffer();
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment uni = arena.allocate(48L, 8L);
            uni.fill((byte) 0);
            uni.set(ValueLayout.JAVA_INT, 0L, rows);
            uni.set(ValueLayout.JAVA_INT, 4L, cols);
            uni.set(ValueLayout.JAVA_INT, 8L, rowStride);
            uni.set(ValueLayout.JAVA_INT, 12L, flags);
            uni.set(ValueLayout.JAVA_INT, 16L, vx.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 20L, vr.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 24L, vw != null ? vw.elemOffsetInBinding() : 0);
            uni.set(ValueLayout.JAVA_FLOAT, 28L, (float) eps);
            uni.set(ValueLayout.JAVA_INT, 32L, vb != null ? vb.elemOffsetInBinding() : 0);
            WgpuContext.BindingSlice[] binds = {
                vx.toBindingSlice(),
                vr.toBindingSlice(),
                vw != null ? vw.toBindingSlice() : new WgpuContext.BindingSlice(dummy, 0L, 16L),
                vb != null ? vb.toBindingSlice() : new WgpuContext.BindingSlice(dummy, 0L, 16L),
                new WgpuContext.BindingSlice(hOut.buffer(), 0L, hOut.bucketBytes()),
                new WgpuContext.BindingSlice(yOut.buffer(), 0L, yOut.bucketBytes())
            };
            b.dispatchRows(b.pipelineFor(WgslKernelId.ADD_LAYER_NORM_PAIR_F32), uni, binds, rows);
        }
        vx.releaseIfTemporary();
        vr.releaseIfTemporary();
        if (vw != null) {
            vw.releaseIfTemporary();
        }
        if (vb != null) {
            vb.releaseIfTemporary();
        }
        b.maybeDonateUniqueInput(x, reuseX);
        return new Tensor[] {
            b.wrapGpuTensor(DType.FLOAT, sh, hOut), b.wrapGpuTensor(DType.FLOAT, sh, yOut)
        };
    }

    Tensor trySoftmax(
            Tensor x, int[] axes, boolean keepDims, boolean isLogSoftmax, boolean logOfSmMode) {
        if ((!keepDims && x.rank() > 1) || x.dtype() != DType.FLOAT || x.rank() == 0) {
            return null;
        }
        long size = x.size();
        if (size <= 0L || size > Integer.MAX_VALUE || !d.shouldOffload(size, x)) {
            return null;
        }
        int[] sh = x.shape();
        int ax;
        if (axes == null || axes.length == 0) {
            if (sh.length != 1) {
                return null;
            }
            ax = 0;
        } else if (axes.length == 1) {
            ax = WgpuTensorBackend.normalizeAxis(axes[0], sh.length);
        } else {
            return null;
        }
        int axisLen = sh[ax];
        if (axisLen <= 0) {
            return null;
        }
        int sliceCount = (int) (size / axisLen);
        long inner = 1L;
        for (int d = ax + 1; d < sh.length; d++) {
            inner *= sh[d];
        }
        int sliceStride = Math.min(65_535, b.ctx.maxWorkgroupsPerDim());
        WgpuTensorBackend.DeviceView vx = b.ensureContigDeviceView(x);
        GpuBufferPool.WgpuBufferHandle outH = b.pool.allocateHandle(size * 4L, false);
        WgslKernelId kid =
                isLogSoftmax
                        ? WgslKernelId.LOG_SOFTMAX_F32
                        : (b.ctx.hasSubgroups()
                                ? WgslKernelId.SOFTMAX_SUBGROUP_F32
                                : WgslKernelId.SOFTMAX_F32);
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment uni = arena.allocate(32L, 8L);
            uni.fill((byte) 0);
            uni.set(ValueLayout.JAVA_INT, 0L, sliceCount);
            uni.set(ValueLayout.JAVA_INT, 4L, axisLen);
            uni.set(ValueLayout.JAVA_INT, 8L, (int) inner);
            uni.set(ValueLayout.JAVA_INT, 12L, sliceStride);
            uni.set(ValueLayout.JAVA_INT, 16L, vx.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 20L, 0);
            if (isLogSoftmax) {
                uni.set(ValueLayout.JAVA_INT, 24L, logOfSmMode ? 1 : 0);
            }
            WgpuContext.BindingSlice[] binds = {
                vx.toBindingSlice(),
                new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes())
            };
            b.dispatchRows(b.pipelineFor(kid), uni, binds, sliceCount);
        }
        vx.releaseIfTemporary();
        return b.wrapGpuTensor(DType.FLOAT, sh, outH);
    }
}
