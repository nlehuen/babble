package org.babblelang.gpu.wgpu;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Arrays;
import org.babblelang.gpu.wgsl.WgslCompiledShader;
import org.babblelang.gpu.wgsl.WgslCoreShaders;
import org.babblelang.gpu.wgsl.WgslKernelId;
import org.babblelang.gpu.wgsl.WgslMatmulAndNormShaders;
import org.babblelang.gpu.wgsl.WgslShaderRegistry;
import org.babblelang.runtime.tensor.DType;
import org.babblelang.runtime.tensor.GpuBufferHandle;
import org.babblelang.runtime.tensor.StorageFormat;
import org.babblelang.runtime.tensor.Tensor;
import org.babblelang.runtime.tensor.TensorBackend;
import org.babblelang.runtime.tensor.TensorShapeException;
import org.babblelang.runtime.tensor.TensorStorage;

/**
 * Optional standalone JVM {@link TensorBackend} SPI provider executing Babble's shared WGSL compute
 * shaders natively on Vulkan, Metal, and DirectX 12 via JDK 25 FFM {@code webgpu.h} bindings
 * ({@code BIP092-D1}, {@code BIP092-D12}, {@code BIP092-I5}).
 */
public final class WgpuTensorBackend implements TensorBackend {

    public static final int WG_STRIDE_1D = 65_535 * WgslCoreShaders.WORKGROUP_SIZE;

    /** Resolved contiguous GPU storage buffer slice ready for shader binding. */
    record DeviceView(
            MemorySegment buffer,
            long rawByteOffset,
            long totalBufferBytes,
            int elemOffsetInBinding,
            GpuBufferPool.WgpuBufferHandle handle,
            boolean temporary) {
        DeviceView(
                MemorySegment buffer,
                long rawByteOffset,
                long totalBufferBytes,
                int elemOffsetInBinding,
                GpuBufferPool.WgpuBufferHandle handle) {
            this(buffer, rawByteOffset, totalBufferBytes, elemOffsetInBinding, handle, false);
        }

        WgpuContext.BindingSlice toBindingSlice() {
            return new WgpuContext.BindingSlice(buffer, rawByteOffset, totalBufferBytes);
        }

        void releaseIfTemporary() {
            if (temporary && handle != null) {
                handle.donateToPool();
            }
        }
    }

    final WgpuContext ctx;
    final GpuBufferPool pool;
    final GpuWeightCache weightCache;
    final WgslShaderRegistry shaderRegistry = new WgslShaderRegistry();
    private final WgpuDenseOps denseOps;
    private final WgpuQuantOps quantOps;
    private final WgpuAttentionOps attentionOps;

    public WgpuTensorBackend() {
        WgpuFfmBindings bindings = WgpuFfmBindings.tryLoad();
        WgpuContext created = WgpuContext.tryCreate(bindings);
        this.ctx = created;
        if (created != null) {
            this.pool = new GpuBufferPool(created);
            this.weightCache = new GpuWeightCache(created, this.pool);
            this.denseOps = new WgpuDenseOps(this);
            this.quantOps = new WgpuQuantOps(this);
            this.attentionOps = new WgpuAttentionOps(this);
        } else {
            this.pool = null;
            this.weightCache = null;
            this.denseOps = null;
            this.quantOps = null;
            this.attentionOps = null;
        }
    }

    public WgpuContext context() {
        return ctx;
    }

    public GpuBufferPool bufferPool() {
        return pool;
    }

    public GpuWeightCache weightCache() {
        return weightCache;
    }

    @Override
    public String name() {
        return isGpuAvailable()
                ? "WgpuTensorBackend (" + ctx.adapterName() + ")"
                : "WgpuTensorBackend (unavailable)";
    }

    @Override
    public boolean isGpuBackend() {
        return isGpuAvailable();
    }

    @Override
    public int priority() {
        return 100;
    }

    @Override
    public boolean isGpuAvailable() {
        return ctx != null && ctx.isAvailable();
    }

    @Override
    public String gpuDeviceName() {
        return isGpuAvailable() ? ctx.adapterName() : "";
    }

    @Override
    public long gpuMaxBufferSize() {
        return isGpuAvailable() ? ctx.maxBufferSize() : 0L;
    }

    @Override
    public long gpuVramUsedBytes() {
        return isGpuAvailable() ? pool.vramUsedBytes() : 0L;
    }

    @Override
    public void gpuSync() {
        if (ctx != null && ctx.isAvailable()) {
            ctx.flushAndSync();
        }
    }

    @Override
    public void setGpuVramBudgetBytes(long bytes) {
        if (pool != null) {
            pool.setVramBudgetBytes(bytes);
        }
    }

    @Override
    public void setGpuLayers(int layers) {
        if (weightCache != null) {
            weightCache.setMaxGpuLayers(layers);
        }
    }

    private TensorBackend cpu() {
        return TensorBackend.cpuFallback();
    }

    WgpuContext.PipelineEntry pipelineFor(WgslKernelId id) {
        WgslCompiledShader compiled = shaderRegistry.requireBuiltin(id);
        return ctx.getOrCompileBuiltin(id.id(), compiled.wgslSource());
    }

    int remElemOffset(long rawByteOffset, int elemBytes) {
        int remBytes = (int) (rawByteOffset & (ctx.storageOffsetAlignment() - 1L));
        return remBytes / elemBytes;
    }

    int remByteOffset(long rawByteOffset) {
        return (int) (rawByteOffset & (ctx.storageOffsetAlignment() - 1L));
    }

    Tensor wrapGpuTensor(DType dtype, int[] shape, GpuBufferPool.WgpuBufferHandle handle) {
        long elems = 1L;
        for (int d : shape) {
            elems = Math.multiplyExact(elems, d);
        }
        TensorStorage store = TensorStorage.wrapGpuBuffer(dtype, elems, handle);
        return Tensor.wrapStorage(store, shape);
    }

    void maybeDonateUniqueInput(Tensor input, boolean reuseFirstUnique) {
        if (reuseFirstUnique && input != null && input.canReuseGpuInPlace()) {
            GpuBufferHandle h = input.storage().gpuHandle();
            if (h != null) {
                h.donateToPool();
            }
        }
    }

    /**
     * Ensures {@code t} is available as a contiguous device buffer slice, compacting strided GPU
     * views or dequantizing contiguous mmap slices directly in VRAM when possible.
     */
    DeviceView ensureContigDeviceView(Tensor t) {
        DType dt = t.dtype();
        int elemBytes = dt.byteWidth();
        long count = t.size();
        TensorStorage st = t.storage();

        if (st.gpuHandle() instanceof GpuBufferPool.WgpuBufferHandle wh && wh.isLive()) {
            if (t.isContiguous()) {
                long rawByteOff = t.offset() * elemBytes;
                return new DeviceView(
                        wh.buffer(),
                        rawByteOff,
                        wh.bucketBytes(),
                        remElemOffset(rawByteOff, elemBytes),
                        wh);
            }
            if (t.rank() <= 8 && (elemBytes == 4 || elemBytes == 2) && count <= Integer.MAX_VALUE) {
                GpuBufferPool.WgpuBufferHandle compacted =
                        compactStridedGpuView(t, wh, elemBytes, (int) count);
                return new DeviceView(
                        compacted.buffer(), 0L, compacted.bucketBytes(), 0, compacted, true);
            }
        }

        if (st.format().isMmap()
                && dt == DType.FLOAT
                && t.isContiguous()
                && count <= Integer.MAX_VALUE) {
            if (st.format() == StorageFormat.MMAP_F32) {
                GpuWeightCache.CachedWeight cw = weightCache.getOrUpload(st);
                if (cw != null) {
                    long rawOff = cw.rawByteOffset() + t.offset() * 4L;
                    return new DeviceView(
                            cw.buffer(), rawOff, cw.allocBytes(), remElemOffset(rawOff, 4), null);
                }
            } else {
                GpuBufferPool.WgpuBufferHandle deq = quantOps.tryDequantizeToHandle(t);
                if (deq != null) {
                    return new DeviceView(deq.buffer(), 0L, deq.bucketBytes(), 0, deq, true);
                }
            }
        }

        Tensor contigCpu =
                (t.isContiguous() && st.isMutableDenseArray()) ? t : t.copyContiguousCpu();
        Object arr = contigCpu.storage().backingArray();
        int off = contigCpu == t ? (int) t.offset() : 0;
        GpuBufferPool.WgpuBufferHandle uploaded = pool.uploadJavaArray(dt, arr, off, (int) count);
        boolean cached = false;
        if (contigCpu == t && !t.isView() && off == 0 && count == st.elementCount()) {
            GpuBufferHandle winner = st.cacheOrGetGpuHandle(uploaded);
            if (winner instanceof GpuBufferPool.WgpuBufferHandle wh && wh != uploaded) {
                uploaded.donateToPool();
                uploaded = wh;
            }
            cached = true;
        }
        return new DeviceView(uploaded.buffer(), 0L, uploaded.bucketBytes(), 0, uploaded, !cached);
    }

    private GpuBufferPool.WgpuBufferHandle compactStridedGpuView(
            Tensor t, GpuBufferPool.WgpuBufferHandle srcHandle, int elemBytes, int len) {
        int[] shape = t.shape();
        long[] strides = t.strides();
        int rank = shape.length;
        long outBytes = (long) len * elemBytes;
        GpuBufferPool.WgpuBufferHandle outHandle =
                pool.allocateHandle(Math.max(4L, outBytes), false);
        if (len == 0) {
            return outHandle;
        }
        boolean is16 = elemBytes == 2;
        int workItems = is16 ? ((len + 1) >>> 1) : len;
        WgslKernelId kid = is16 ? WgslKernelId.CONTIGUOUS_16 : WgslKernelId.CONTIGUOUS_32;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment uni = arena.allocate(96L, 8L);
            uni.fill((byte) 0);
            uni.set(ValueLayout.JAVA_INT, 0L, len);
            uni.set(ValueLayout.JAVA_INT, 4L, WG_STRIDE_1D);
            uni.set(ValueLayout.JAVA_INT, 8L, rank);
            uni.set(ValueLayout.JAVA_INT, 12L, (int) t.offset());
            for (int d = 0; d < rank; d++) {
                uni.set(ValueLayout.JAVA_INT, 16L + d * 4L, shape[d]);
                uni.set(ValueLayout.JAVA_INT, 48L + d * 4L, (int) strides[d]);
            }
            if (is16) {
                uni.set(ValueLayout.JAVA_INT, 80L, workItems);
            }
            WgpuContext.BindingSlice[] binds = {
                new WgpuContext.BindingSlice(srcHandle.buffer(), 0L, srcHandle.bucketBytes()),
                new WgpuContext.BindingSlice(outHandle.buffer(), 0L, outHandle.bucketBytes())
            };
            dispatch1D(pipelineFor(kid), uni, binds, workItems);
        }
        return outHandle;
    }

    void dispatch1D(
            WgpuContext.PipelineEntry pipe,
            MemorySegment uni,
            WgpuContext.BindingSlice[] binds,
            int totalThreads) {
        if (totalThreads <= 0) {
            return;
        }
        int totalWgs =
                (totalThreads + WgslCoreShaders.WORKGROUP_SIZE - 1)
                        / WgslCoreShaders.WORKGROUP_SIZE;
        int maxWg = Math.min(65_535, ctx.maxWorkgroupsPerDim());
        int wgX = Math.min(totalWgs, maxWg);
        int wgY = (totalWgs + maxWg - 1) / maxWg;
        ctx.dispatch(pipe, uni, binds, wgX, wgY, 1);
    }

    void dispatchRows(
            WgpuContext.PipelineEntry pipe,
            MemorySegment uni,
            WgpuContext.BindingSlice[] binds,
            int totalRows) {
        if (totalRows <= 0) {
            return;
        }
        int maxWg = Math.min(65_535, ctx.maxWorkgroupsPerDim());
        int wgX = Math.min(totalRows, maxWg);
        int wgY = (totalRows + maxWg - 1) / maxWg;
        ctx.dispatch(pipe, uni, binds, wgX, wgY, 1);
    }

    // --- TensorBackend SPI implementation ---

    @Override
    public Tensor contiguous(Tensor x) {
        if (!isGpuAvailable()) {
            return x.copyContiguousCpu();
        }
        if (x.isContiguous() && x.offset() == 0L && x.storage().hasGpuHandle()) {
            return x;
        }
        try {
            if (x.storage().format().isMmap() && x.dtype() == DType.FLOAT && x.isContiguous()) {
                Tensor deq = quantOps.tryDequantizeTensor(x);
                if (deq != null) {
                    return deq;
                }
            }
            if (x.storage().hasGpuHandle()
                    && (x.dtype().byteWidth() == 4 || x.dtype().byteWidth() == 2)
                    && x.rank() <= 8
                    && x.size() <= Integer.MAX_VALUE) {
                DeviceView dv = ensureContigDeviceView(x);
                if (dv.rawByteOffset() == 0L && dv.handle() != null) {
                    if (dv.handle() != x.storage().gpuHandle()) {
                        return wrapGpuTensor(x.dtype(), x.shape(), dv.handle());
                    }
                    // Offset-0 contiguous slice of a larger buffer: copy exact byte range
                    int len = (int) x.size();
                    long bytes = (long) len * x.dtype().byteWidth();
                    GpuBufferPool.WgpuBufferHandle copy =
                            pool.allocateHandle(Math.max(4L, bytes), false);
                    if (bytes > 0L) {
                        ctx.copyBufferToBuffer(
                                dv.buffer(), 0L, copy.buffer(), 0L, WgpuContext.align4(bytes));
                    }
                    return wrapGpuTensor(x.dtype(), x.shape(), copy);
                }
                if (dv.handle() != null) {
                    int len = (int) x.size();
                    long bytes = (long) len * x.dtype().byteWidth();
                    GpuBufferPool.WgpuBufferHandle copy =
                            pool.allocateHandle(Math.max(4L, bytes), false);
                    if (bytes > 0L) {
                        ctx.copyBufferToBuffer(
                                dv.buffer(),
                                dv.rawByteOffset(),
                                copy.buffer(),
                                0L,
                                WgpuContext.align4(bytes));
                    }
                    return wrapGpuTensor(x.dtype(), x.shape(), copy);
                }
            }
        } catch (OutOfMemoryError e) {
            throw e;
        } catch (RuntimeException ignored) {
            // Fall through to CPU contiguous materialization.
        }
        return x.copyContiguousCpu();
    }

    @Override
    public Tensor elementwiseUnary(UnaryOp op, Tensor x, boolean reuseFirstUnique) {
        if (isGpuAvailable()) {
            Tensor r = denseOps.tryUnary(op, x, reuseFirstUnique);
            if (r != null) {
                return r;
            }
        }
        return cpu().elementwiseUnary(op, x, reuseFirstUnique);
    }

    @Override
    public Tensor elementwiseBinary(BinaryOp op, Tensor a, Tensor b, boolean reuseFirstUnique) {
        if (isGpuAvailable()) {
            Tensor r = denseOps.tryBinary(op, a, b, reuseFirstUnique);
            if (r != null) {
                return r;
            }
        }
        return cpu().elementwiseBinary(op, a, b, reuseFirstUnique);
    }

    @Override
    public Tensor elementwiseBinaryScalar(
            BinaryOp op, Tensor a, double scalar, boolean scalarOnLeft, boolean reuseFirstUnique) {
        if (isGpuAvailable()) {
            Tensor r = denseOps.tryBinaryScalar(op, a, scalar, scalarOnLeft, reuseFirstUnique);
            if (r != null) {
                return r;
            }
        }
        return cpu().elementwiseBinaryScalar(op, a, scalar, scalarOnLeft, reuseFirstUnique);
    }

    @Override
    public Tensor clamp(Tensor x, double lo, double hi, boolean reuseFirstUnique) {
        if (isGpuAvailable()) {
            Tensor r = denseOps.tryClamp(x, lo, hi, reuseFirstUnique);
            if (r != null) {
                return r;
            }
        }
        return cpu().clamp(x, lo, hi, reuseFirstUnique);
    }

    @Override
    public Tensor cast(Tensor x, DType target) {
        if (isGpuAvailable()) {
            Tensor r = denseOps.tryCast(x, target);
            if (r != null) {
                return r;
            }
        }
        return cpu().cast(x, target);
    }

    @Override
    public Tensor reduce(ReduceOp op, Tensor x, int[] axes, boolean keepDims) {
        if (isGpuAvailable()) {
            Tensor r = denseOps.tryReduce(op, x, axes, keepDims);
            if (r != null) {
                return r;
            }
        }
        return cpu().reduce(op, x, axes, keepDims);
    }

    @Override
    public Tensor[] topk(Tensor x, int axis, int k) {
        if (isGpuAvailable()) {
            Tensor[] r = denseOps.tryTopk(x, axis, k);
            if (r != null) {
                return r;
            }
        }
        return cpu().topk(x, axis, k);
    }

    @Override
    public Tensor matmul(Tensor a, Tensor b, DType accumDType) {
        if (isGpuAvailable()) {
            if (a.storage().format().isMmap() && a.storage().format() != StorageFormat.MMAP_F32) {
                Tensor q = quantOps.tryQuantMatmul(a, b, null, 1.0f, accumDType);
                if (q != null) {
                    return q;
                }
                return cpu().matmul(a, b, accumDType);
            }
            Tensor r = denseOps.tryMatmul(a, b, null, 1.0f, accumDType, 0);
            if (r != null) {
                return r;
            }
        }
        return cpu().matmul(a, b, accumDType);
    }

    @Override
    public Tensor[] matmulMulti(Tensor[] weights, Tensor x, DType accumDType) {
        return matmulMulti(weights, x, null, accumDType);
    }

    @Override
    public Tensor[] matmulMulti(Tensor[] weights, Tensor x, Tensor[] biases, DType accumDType) {
        if (isGpuAvailable() && weights.length > 0) {
            Tensor[] q = quantOps.tryMatmulMulti(weights, x, biases, accumDType);
            if (q != null) {
                return q;
            }
        }
        return cpu().matmulMulti(weights, x, biases, accumDType);
    }

    @Override
    public Tensor matmulIndexed(Tensor weights3D, Tensor ids, Tensor x, DType accumDType) {
        if (isGpuAvailable()) {
            if (weights3D.storage().format().isMmap()
                    && weights3D.storage().format() != StorageFormat.MMAP_F32) {
                Tensor q = quantOps.tryQuantMatmulIndexed(weights3D, ids, x, accumDType);
                if (q != null) {
                    return q;
                }
                return cpu().matmulIndexed(weights3D, ids, x, accumDType);
            }
            Tensor r = denseOps.tryMatmulIndexed(weights3D, ids, x, accumDType);
            if (r != null) {
                return r;
            }
        }
        return cpu().matmulIndexed(weights3D, ids, x, accumDType);
    }

    @Override
    public Tensor matmulNT(Tensor a, Tensor b, String accumDtype) {
        if (isGpuAvailable()) {
            DType acc = parseAccum(accumDtype);
            Tensor r = denseOps.tryMatmul(a, b, null, 1.0f, acc, 1);
            if (r != null) {
                return r;
            }
        }
        return cpu().matmulNT(a, b, accumDtype);
    }

    @Override
    public Tensor matmulTN(Tensor a, Tensor b, String accumDtype) {
        if (isGpuAvailable()) {
            DType acc = parseAccum(accumDtype);
            Tensor r = denseOps.tryMatmul(a, b, null, 1.0f, acc, 2);
            if (r != null) {
                return r;
            }
        }
        return cpu().matmulTN(a, b, accumDtype);
    }

    @Override
    public Tensor matmulBias(Tensor a, Tensor b, Tensor bias, String accumDtype) {
        if (isGpuAvailable()) {
            DType acc = parseAccum(accumDtype);
            if (a.storage().format().isMmap() && a.storage().format() != StorageFormat.MMAP_F32) {
                Tensor q = quantOps.tryQuantMatmul(a, b, bias, 1.0f, acc);
                if (q != null) {
                    return q;
                }
                return cpu().matmulBias(a, b, bias, accumDtype);
            }
            Tensor r = denseOps.tryMatmul(a, b, bias, 1.0f, acc, 0);
            if (r != null) {
                return r;
            }
        }
        return cpu().matmulBias(a, b, bias, accumDtype);
    }

    @Override
    public Tensor matmulScale(Tensor a, Tensor b, Object scalar, String accumDtype) {
        if (isGpuAvailable() && scalar instanceof Number num) {
            DType acc = parseAccum(accumDtype);
            float scale = num.floatValue();
            if (a.storage().format().isMmap() && a.storage().format() != StorageFormat.MMAP_F32) {
                Tensor q = quantOps.tryQuantMatmul(a, b, null, scale, acc);
                if (q != null) {
                    return q;
                }
                return cpu().matmulScale(a, b, scalar, accumDtype);
            }
            Tensor r = denseOps.tryMatmul(a, b, null, scale, acc, 0);
            if (r != null) {
                return r;
            }
        }
        return cpu().matmulScale(a, b, scalar, accumDtype);
    }

    @Override
    public Tensor rmsNorm(
            Tensor x,
            Tensor weight,
            double eps,
            int[] axes,
            boolean keepDims,
            boolean addsOne,
            boolean divMode) {
        if (isGpuAvailable()) {
            Tensor r = denseOps.tryRmsNorm(x, weight, eps, axes, keepDims, addsOne, divMode);
            if (r != null) {
                return r;
            }
        }
        return cpu().rmsNorm(x, weight, eps, axes, keepDims, addsOne, divMode);
    }

    @Override
    public Tensor addRmsNorm(
            Tensor x,
            Tensor r,
            Tensor weight,
            double eps,
            int[] axes,
            boolean keepDims,
            boolean addsOne,
            boolean divMode,
            boolean reuseX) {
        if (isGpuAvailable()) {
            Tensor out =
                    denseOps.tryAddRmsNorm(
                            x, r, weight, eps, axes, keepDims, addsOne, divMode, reuseX);
            if (out != null) {
                return out;
            }
        }
        return cpu().addRmsNorm(x, r, weight, eps, axes, keepDims, addsOne, divMode, reuseX);
    }

    @Override
    public Tensor[] addRmsNormPair(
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
        if (isGpuAvailable()) {
            Tensor[] out =
                    denseOps.tryAddRmsNormPair(
                            x, r, weight, eps, axes, keepDims, addsOne, divMode, reuseX, reuseR);
            if (out != null) {
                return out;
            }
        }
        return cpu().addRmsNormPair(
                        x, r, weight, eps, axes, keepDims, addsOne, divMode, reuseX, reuseR);
    }

    @Override
    public Tensor layerNorm(
            Tensor x,
            Tensor weight,
            Tensor bias,
            double eps,
            int[] axes,
            boolean keepDims,
            boolean divMode) {
        if (isGpuAvailable()) {
            Tensor out = denseOps.tryLayerNorm(x, weight, bias, eps, axes, keepDims, divMode);
            if (out != null) {
                return out;
            }
        }
        return cpu().layerNorm(x, weight, bias, eps, axes, keepDims, divMode);
    }

    @Override
    public Tensor addLayerNorm(
            Tensor x,
            Tensor r,
            Tensor weight,
            Tensor bias,
            double eps,
            int[] axes,
            boolean keepDims,
            boolean divMode,
            boolean reuseX) {
        if (isGpuAvailable()) {
            Tensor out =
                    denseOps.tryAddLayerNorm(
                            x, r, weight, bias, eps, axes, keepDims, divMode, reuseX);
            if (out != null) {
                return out;
            }
        }
        return cpu().addLayerNorm(x, r, weight, bias, eps, axes, keepDims, divMode, reuseX);
    }

    @Override
    public Tensor[] addLayerNormPair(
            Tensor x,
            Tensor r,
            Tensor weight,
            Tensor bias,
            double eps,
            int[] axes,
            boolean keepDims,
            boolean divMode,
            boolean reuseX) {
        if (isGpuAvailable()) {
            Tensor[] out =
                    denseOps.tryAddLayerNormPair(
                            x, r, weight, bias, eps, axes, keepDims, divMode, reuseX);
            if (out != null) {
                return out;
            }
        }
        return cpu().addLayerNormPair(x, r, weight, bias, eps, axes, keepDims, divMode, reuseX);
    }

    @Override
    public Tensor softmax(Tensor x, int[] axes, boolean keepDims) {
        if (isGpuAvailable()) {
            Tensor out = denseOps.trySoftmax(x, axes, keepDims, false, false);
            if (out != null) {
                return out;
            }
        }
        return cpu().softmax(x, axes, keepDims);
    }

    @Override
    public Tensor logSoftmax(Tensor x, int[] axes, boolean keepDims, boolean logOfSoftmaxMode) {
        if (isGpuAvailable()) {
            Tensor out = denseOps.trySoftmax(x, axes, keepDims, true, logOfSoftmaxMode);
            if (out != null) {
                return out;
            }
        }
        return cpu().logSoftmax(x, axes, keepDims, logOfSoftmaxMode);
    }

    @Override
    public Tensor evalFusedKernel(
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
        if (isGpuAvailable()) {
            return denseOps.tryEvalFusedKernel(
                    dtype,
                    ops,
                    leftRefs,
                    rightRefs,
                    thirdRefs,
                    isUnary,
                    inputs,
                    outShape,
                    len,
                    reuseFirstUnique);
        }
        return null;
    }

    @Override
    public Tensor gather(Tensor table, int axis, Tensor indices) {
        if (isGpuAvailable()) {
            if (table.storage().format().isMmap()
                    && table.storage().format() != StorageFormat.MMAP_F32) {
                Tensor q = quantOps.tryQuantGather(table, axis, indices);
                if (q != null) {
                    return q;
                }
                return cpu().gather(table, axis, indices);
            }
            Tensor r = denseOps.tryGather(table, axis, indices);
            if (r != null) {
                return r;
            }
        }
        return cpu().gather(table, axis, indices);
    }

    @Override
    public Tensor where(Tensor cond, Tensor x, Tensor y) {
        if (isGpuAvailable()) {
            Tensor r = denseOps.tryWhere(cond, x, y);
            if (r != null) {
                return r;
            }
        }
        return cpu().where(cond, x, y);
    }

    @Override
    public Tensor sliceUpdate(
            Tensor target, int axis, int start, Tensor value, boolean reuseFirstUnique) {
        if (isGpuAvailable()) {
            Tensor r = denseOps.trySliceUpdate(target, axis, start, value, reuseFirstUnique);
            if (r != null) {
                return r;
            }
        }
        return cpu().sliceUpdate(target, axis, start, value, reuseFirstUnique);
    }

    @Override
    public Tensor flashAttention(
            Tensor q, Tensor k, Tensor v, Tensor mask, Object scale, int scaleMode) {
        if (isGpuAvailable()) {
            Tensor r = attentionOps.tryFlashAttention(q, k, v, mask, scale, scaleMode);
            if (r != null) {
                return r;
            }
        }
        return cpu().flashAttention(q, k, v, mask, scale, scaleMode);
    }

    @Override
    public Tensor einsum(String spec, Tensor... inputs) {
        return cpu().einsum(spec, inputs);
    }

    static DType parseAccum(String accumDtype) {
        return (accumDtype == null || accumDtype.isEmpty())
                ? null
                : DType.fromBabbleName(accumDtype);
    }

    static int[] broadcastShape(int[] a, int[] b) {
        int rank = Math.max(a.length, b.length);
        int[] out = new int[rank];
        for (int i = 0; i < rank; i++) {
            int da = i < rank - a.length ? 1 : a[i - (rank - a.length)];
            int db = i < rank - b.length ? 1 : b[i - (rank - b.length)];
            if (da != db && da != 1 && db != 1) {
                throw new TensorShapeException(
                        "Broadcast dimension mismatch: "
                                + Arrays.toString(a)
                                + " vs "
                                + Arrays.toString(b));
            }
            out[i] = Math.max(da, db);
        }
        return out;
    }

    static int normalizeAxis(int axis, int rank) {
        int a = axis < 0 ? axis + rank : axis;
        if (a < 0 || a >= rank) {
            throw new TensorShapeException("Axis " + axis + " out of bounds for rank " + rank);
        }
        return a;
    }

    static int tileGrid(int dim) {
        return (dim + WgslMatmulAndNormShaders.TILE_DIM - 1) / WgslMatmulAndNormShaders.TILE_DIM;
    }
}
