package org.babblelang.gpu.wgpu;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Arrays;
import org.babblelang.gpu.wgsl.WgslKernelId;
import org.babblelang.runtime.tensor.DType;
import org.babblelang.runtime.tensor.Tensor;
import org.babblelang.runtime.tensor.TensorBackend.BinaryOp;
import org.babblelang.runtime.tensor.TensorBackend.UnaryOp;
import org.babblelang.runtime.tensor.TensorShapeException;

/**
 * Dense WGSL compute kernel dispatcher for {@link WgpuTensorBackend} ({@code BIP092-I5}), sharing
 * {@code org.babblelang.gpu.wgsl} shaders with the WebAssembly WebGPU backend.
 */
final class WgpuDenseOps {

    private static final int MIN_EAGER_GPU_ELEMS = 64;
    private static final int HYBRID_OVERFLOW_MIN_EAGER_ELEMS = 65_536;

    private final WgpuTensorBackend b;
    final WgpuBatchOps batchOps;
    final WgpuNormOps normOps;

    WgpuDenseOps(WgpuTensorBackend backend) {
        this.b = backend;
        this.batchOps = new WgpuBatchOps(backend);
        this.normOps = new WgpuNormOps(backend, this);
    }

    int minEagerGpuElems() {
        return b.weightCache.hasRejectedUpload()
                ? HYBRID_OVERFLOW_MIN_EAGER_ELEMS
                : MIN_EAGER_GPU_ELEMS;
    }

    boolean shouldOffload(long elems, Tensor... tensors) {
        for (Tensor t : tensors) {
            if (t != null && (t.storage().hasGpuHandle() || t.storage().format().isMmap())) {
                return true;
            }
        }
        return elems >= minEagerGpuElems();
    }

    Tensor tryUnary(UnaryOp op, Tensor x, boolean reuseFirstUnique) {
        DType dt = x.dtype();
        long size = x.size();
        if (size <= 0L || size > Integer.MAX_VALUE || !shouldOffload(size, x)) {
            return null;
        }
        boolean nativeF16 = dt == DType.FLOAT16 && b.ctx.hasShaderF16();
        if (dt != DType.FLOAT && !nativeF16) {
            return null;
        }
        int len = (int) size;
        int opCode =
                switch (op) {
                    case NEG -> 0;
                    case EXP -> 1;
                    case LOG -> 2;
                    case SQRT -> 3;
                    case RSQRT -> 4;
                    case ABS -> 5;
                    case SIN -> 6;
                    case COS -> 7;
                    case TANH -> 8;
                    case GELU -> 9;
                    case SIGMOID -> 10;
                    case SILU -> 11;
                };
        WgpuTensorBackend.DeviceView src = b.ensureContigDeviceView(x);
        // Allocate output buffer before donating `x` so WebGPU never binds the same WGPUBuffer
        // simultaneously as read-only storage and read-write storage in one dispatch.
        GpuBufferPool.WgpuBufferHandle outHandle =
                b.pool.allocateHandle((long) len * dt.byteWidth(), false);
        WgslKernelId kid = nativeF16 ? WgslKernelId.UNARY_F16_NATIVE : WgslKernelId.UNARY_F32;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment uni = arena.allocate(16L, 8L);
            uni.set(ValueLayout.JAVA_INT, 0L, len);
            uni.set(ValueLayout.JAVA_INT, 4L, WgpuTensorBackend.WG_STRIDE_1D);
            uni.set(ValueLayout.JAVA_INT, 8L, opCode);
            uni.set(ValueLayout.JAVA_INT, 12L, src.elemOffsetInBinding());
            WgpuContext.BindingSlice[] binds = {
                src.toBindingSlice(),
                new WgpuContext.BindingSlice(outHandle.buffer(), 0L, outHandle.bucketBytes())
            };
            b.dispatch1D(b.pipelineFor(kid), uni, binds, len);
        }
        src.releaseIfTemporary();
        b.maybeDonateUniqueInput(x, reuseFirstUnique);
        return b.wrapGpuTensor(dt, x.shape(), outHandle);
    }

    Tensor tryBinary(BinaryOp op, Tensor a, Tensor rhs, boolean reuseFirstUnique) {
        if (a.dtype() != rhs.dtype()) {
            throw new TensorShapeException(
                    "Tensor dtype mismatch: "
                            + a.dtype().babbleName()
                            + " vs "
                            + rhs.dtype().babbleName());
        }
        DType dt = a.dtype();
        if (dt != DType.FLOAT && dt != DType.INT) {
            return null;
        }
        int[] outShape = WgpuTensorBackend.broadcastShape(a.shape(), rhs.shape());
        if (outShape.length > 8) {
            return null;
        }
        long size = 1L;
        for (int d : outShape) {
            size = Math.multiplyExact(size, d);
        }
        if (size <= 0L || size > Integer.MAX_VALUE || !shouldOffload(size, a, rhs)) {
            return null;
        }
        boolean isCmp =
                switch (op) {
                    case EQ, NE, LT, LE, GT, GE -> true;
                    default -> false;
                };
        if (!isCmp && dt == DType.INT && op == BinaryOp.POW) {
            return null;
        }
        if (!isCmp && dt == DType.INT && op == BinaryOp.DIV) {
            // Integer division throws ArithmeticException on 0 on CPU; keep exact exception parity
            // unless we know no zero divisor, so let CPU handle INT DIV unless safe.
            return null;
        }
        int len = (int) size;
        int opCode =
                switch (op) {
                    case ADD -> 0;
                    case SUB -> 1;
                    case MUL -> 2;
                    case DIV -> 3;
                    case MAX -> 4;
                    case MIN -> 5;
                    case POW -> 6;
                    case EQ -> 7;
                    case NE -> 8;
                    case LT -> 9;
                    case LE -> 10;
                    case GT -> 11;
                    case GE -> 12;
                };

        boolean sameContig =
                Arrays.equals(a.shape(), outShape)
                        && Arrays.equals(rhs.shape(), outShape)
                        && a.isContiguous()
                        && rhs.isContiguous();

        WgpuTensorBackend.DeviceView va;
        WgpuTensorBackend.DeviceView vb;
        long[] strA;
        long[] strB;
        int baseOffA;
        int baseOffB;
        if (sameContig) {
            va = b.ensureContigDeviceView(a);
            vb = b.ensureContigDeviceView(rhs);
            strA = null;
            strB = null;
            baseOffA = va.elemOffsetInBinding();
            baseOffB = vb.elemOffsetInBinding();
        } else {
            // Upload full underlying storages (or use compact base views) with broadcast strides
            va = ensureBroadcastBaseView(a, outShape);
            vb = ensureBroadcastBaseView(rhs, outShape);
            if (va == null || vb == null) {
                return null;
            }
            strA =
                    broadcastStrides(
                            a.shape(),
                            a.strides(),
                            outShape,
                            va.handle() != a.storage().gpuHandle());
            strB =
                    broadcastStrides(
                            rhs.shape(),
                            rhs.strides(),
                            outShape,
                            vb.handle() != rhs.storage().gpuHandle());
            baseOffA =
                    va.elemOffsetInBinding()
                            + (va.handle() == a.storage().gpuHandle() ? (int) a.offset() : 0);
            baseOffB =
                    vb.elemOffsetInBinding()
                            + (vb.handle() == rhs.storage().gpuHandle() ? (int) rhs.offset() : 0);
        }

        DType outDt = isCmp ? DType.BOOL : dt;
        GpuBufferPool.WgpuBufferHandle outHandle =
                b.pool.allocateHandle((long) len * outDt.byteWidth(), false);
        int wordLen = (len + 3) >>> 2;
        WgslKernelId kid =
                isCmp
                        ? (dt == DType.FLOAT ? WgslKernelId.CMP_F32 : WgslKernelId.CMP_I32)
                        : (dt == DType.FLOAT ? WgslKernelId.BINARY_F32 : WgslKernelId.BINARY_I32);

        try (Arena arena = Arena.ofConfined()) {
            MemorySegment uni = arena.allocate(176L, 8L);
            uni.fill((byte) 0);
            uni.set(ValueLayout.JAVA_INT, 0L, len);
            uni.set(ValueLayout.JAVA_INT, 4L, WgpuTensorBackend.WG_STRIDE_1D);
            uni.set(ValueLayout.JAVA_INT, 8L, opCode);
            uni.set(ValueLayout.JAVA_INT, 12L, outShape.length);
            uni.set(ValueLayout.JAVA_INT, 16L, sameContig ? 1 : 0);
            uni.set(ValueLayout.JAVA_INT, 20L, baseOffA);
            uni.set(ValueLayout.JAVA_INT, 24L, baseOffB);
            uni.set(ValueLayout.JAVA_INT, 28L, isCmp ? wordLen : 0);
            if (!sameContig) {
                for (int d = 0; d < outShape.length; d++) {
                    uni.set(ValueLayout.JAVA_INT, 32L + d * 4L, outShape[d]);
                    uni.set(ValueLayout.JAVA_INT, 64L + d * 4L, (int) strA[d]);
                    uni.set(ValueLayout.JAVA_INT, 96L + d * 4L, (int) strB[d]);
                }
            }
            WgpuContext.BindingSlice[] binds = {
                va.toBindingSlice(),
                vb.toBindingSlice(),
                new WgpuContext.BindingSlice(outHandle.buffer(), 0L, outHandle.bucketBytes())
            };
            b.dispatch1D(b.pipelineFor(kid), uni, binds, isCmp ? wordLen : len);
        }
        va.releaseIfTemporary();
        vb.releaseIfTemporary();
        b.maybeDonateUniqueInput(a, reuseFirstUnique);
        return b.wrapGpuTensor(outDt, outShape, outHandle);
    }

    private WgpuTensorBackend.DeviceView ensureBroadcastBaseView(Tensor t, int[] outShape) {
        GpuBufferPool.WgpuBufferHandle wh = batchOps.ensureBackingHandle(t.storage(), t.dtype());
        if (wh != null) {
            return new WgpuTensorBackend.DeviceView(wh.buffer(), 0L, wh.bucketBytes(), 0, wh);
        }
        // Materialize t into a contiguous GPU buffer of shape t.shape()
        Tensor contig = t.isContiguous() ? t : t.copyContiguousCpu();
        return b.ensureContigDeviceView(contig);
    }

    private static long[] broadcastStrides(
            int[] srcShape, long[] srcStrides, int[] outShape, boolean srcWasCompacted) {
        long[] effSrcStrides = srcStrides;
        if (srcWasCompacted) {
            effSrcStrides = new long[srcShape.length];
            long cur = 1L;
            for (int i = srcShape.length - 1; i >= 0; i--) {
                effSrcStrides[i] = cur;
                cur *= Math.max(1, srcShape[i]);
            }
        }
        int lead = outShape.length - srcShape.length;
        long[] out = new long[outShape.length];
        for (int i = 0; i < outShape.length; i++) {
            if (i < lead) {
                out[i] = 0L;
            } else {
                int sd = srcShape[i - lead];
                out[i] = (sd == 1 && outShape[i] > 1) ? 0L : effSrcStrides[i - lead];
            }
        }
        return out;
    }

    Tensor tryBinaryScalar(
            BinaryOp op, Tensor a, double scalar, boolean scalarOnLeft, boolean reuseFirstUnique) {
        DType dt = a.dtype();
        long size = a.size();
        if ((dt != DType.FLOAT && dt != DType.INT)
                || size <= 0L
                || size > Integer.MAX_VALUE
                || !shouldOffload(size, a)) {
            return null;
        }
        int opCode =
                switch (op) {
                    case ADD -> 0;
                    case SUB -> 1;
                    case MUL -> 2;
                    case DIV -> dt == DType.FLOAT ? 3 : -1;
                    case MAX -> 4;
                    case MIN -> 5;
                    case POW -> dt == DType.FLOAT ? 6 : -1;
                    default -> -1;
                };
        if (opCode < 0) {
            return null;
        }
        int len = (int) size;
        WgpuTensorBackend.DeviceView src = b.ensureContigDeviceView(a);
        GpuBufferPool.WgpuBufferHandle outHandle = b.pool.allocateHandle((long) len * 4L, false);
        WgslKernelId kid =
                dt == DType.FLOAT ? WgslKernelId.BINARY_SCALAR_F32 : WgslKernelId.BINARY_SCALAR_I32;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment uni = arena.allocate(32L, 8L);
            uni.fill((byte) 0);
            uni.set(ValueLayout.JAVA_INT, 0L, len);
            uni.set(ValueLayout.JAVA_INT, 4L, WgpuTensorBackend.WG_STRIDE_1D);
            uni.set(ValueLayout.JAVA_INT, 8L, opCode);
            uni.set(ValueLayout.JAVA_INT, 12L, scalarOnLeft ? 1 : 0);
            uni.set(ValueLayout.JAVA_INT, 16L, src.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 20L, 0);
            if (dt == DType.FLOAT) {
                uni.set(ValueLayout.JAVA_FLOAT, 24L, (float) scalar);
            } else {
                uni.set(ValueLayout.JAVA_INT, 24L, (int) scalar);
            }
            WgpuContext.BindingSlice[] binds = {
                src.toBindingSlice(),
                new WgpuContext.BindingSlice(outHandle.buffer(), 0L, outHandle.bucketBytes())
            };
            b.dispatch1D(b.pipelineFor(kid), uni, binds, len);
        }
        src.releaseIfTemporary();
        b.maybeDonateUniqueInput(a, reuseFirstUnique);
        return b.wrapGpuTensor(dt, a.shape(), outHandle);
    }

    Tensor tryClamp(Tensor x, double lo, double hi, boolean reuseFirstUnique) {
        if (lo > hi) {
            return null; // Let CPU throw exact TensorShapeException
        }
        DType dt = x.dtype();
        long size = x.size();
        if ((dt != DType.FLOAT && dt != DType.INT)
                || size <= 0L
                || size > Integer.MAX_VALUE
                || !shouldOffload(size, x)) {
            return null;
        }
        int len = (int) size;
        WgpuTensorBackend.DeviceView src = b.ensureContigDeviceView(x);
        GpuBufferPool.WgpuBufferHandle outHandle = b.pool.allocateHandle((long) len * 4L, false);
        WgslKernelId kid = dt == DType.FLOAT ? WgslKernelId.CLAMP_F32 : WgslKernelId.CLAMP_I32;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment uni = arena.allocate(32L, 8L);
            uni.fill((byte) 0);
            uni.set(ValueLayout.JAVA_INT, 0L, len);
            uni.set(ValueLayout.JAVA_INT, 4L, WgpuTensorBackend.WG_STRIDE_1D);
            uni.set(ValueLayout.JAVA_INT, 8L, src.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 12L, 0);
            if (dt == DType.FLOAT) {
                uni.set(ValueLayout.JAVA_FLOAT, 16L, (float) lo);
                uni.set(ValueLayout.JAVA_FLOAT, 20L, (float) hi);
            } else {
                uni.set(ValueLayout.JAVA_INT, 16L, (int) lo);
                uni.set(ValueLayout.JAVA_INT, 20L, (int) hi);
            }
            WgpuContext.BindingSlice[] binds = {
                src.toBindingSlice(),
                new WgpuContext.BindingSlice(outHandle.buffer(), 0L, outHandle.bucketBytes())
            };
            b.dispatch1D(b.pipelineFor(kid), uni, binds, len);
        }
        src.releaseIfTemporary();
        b.maybeDonateUniqueInput(x, reuseFirstUnique);
        return b.wrapGpuTensor(dt, x.shape(), outHandle);
    }

    Tensor tryCast(Tensor x, DType target) {
        if (x.dtype() == target) {
            return x;
        }
        int srcCode = castDtypeCode(x.dtype());
        int dstCode = castDtypeCode(target);
        long size = x.size();
        if (srcCode < 0
                || dstCode < 0
                || size <= 0L
                || size > Integer.MAX_VALUE
                || !shouldOffload(size, x)) {
            return null;
        }
        int len = (int) size;
        WgpuTensorBackend.DeviceView src = b.ensureContigDeviceView(x);
        int workItems = (dstCode == 2 || dstCode == 3) ? ((len + 1) >>> 1) : len;
        GpuBufferPool.WgpuBufferHandle outHandle =
                b.pool.allocateHandle((long) len * target.byteWidth(), false);
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment uni = arena.allocate(32L, 8L);
            uni.fill((byte) 0);
            uni.set(ValueLayout.JAVA_INT, 0L, len);
            uni.set(ValueLayout.JAVA_INT, 4L, WgpuTensorBackend.WG_STRIDE_1D);
            uni.set(ValueLayout.JAVA_INT, 8L, srcCode);
            uni.set(ValueLayout.JAVA_INT, 12L, dstCode);
            uni.set(ValueLayout.JAVA_INT, 16L, src.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 20L, workItems);
            WgpuContext.BindingSlice[] binds = {
                src.toBindingSlice(),
                new WgpuContext.BindingSlice(outHandle.buffer(), 0L, outHandle.bucketBytes())
            };
            b.dispatch1D(b.pipelineFor(WgslKernelId.CAST), uni, binds, workItems);
        }
        src.releaseIfTemporary();
        return b.wrapGpuTensor(target, x.shape(), outHandle);
    }

    private static int castDtypeCode(DType dt) {
        return switch (dt) {
            case FLOAT -> 0;
            case FLOAT16 -> 2;
            case BFLOAT16 -> 3;
            case INT -> 6;
            default -> -1;
        };
    }

    Tensor tryWhere(Tensor cond, Tensor x, Tensor y) {
        if (cond.dtype() != DType.BOOL || x.dtype() != y.dtype()) {
            return null;
        }
        DType dt = x.dtype();
        if (dt != DType.FLOAT && dt != DType.INT) {
            return null;
        }
        if (!Arrays.equals(cond.shape(), x.shape()) || !Arrays.equals(x.shape(), y.shape())) {
            return null;
        }
        long size = x.size();
        if (size <= 0L || size > Integer.MAX_VALUE || !shouldOffload(size, cond, x, y)) {
            return null;
        }
        int len = (int) size;
        WgpuTensorBackend.DeviceView vc = b.ensureContigDeviceView(cond);
        WgpuTensorBackend.DeviceView vx = b.ensureContigDeviceView(x);
        WgpuTensorBackend.DeviceView vy = b.ensureContigDeviceView(y);
        GpuBufferPool.WgpuBufferHandle outHandle = b.pool.allocateHandle((long) len * 4L, false);
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment uni = arena.allocate(32L, 8L);
            uni.fill((byte) 0);
            uni.set(ValueLayout.JAVA_INT, 0L, len);
            uni.set(ValueLayout.JAVA_INT, 4L, WgpuTensorBackend.WG_STRIDE_1D);
            uni.set(
                    ValueLayout.JAVA_INT,
                    8L,
                    b.remByteOffset(vc.rawByteOffset(), vc.totalBufferBytes()));
            uni.set(ValueLayout.JAVA_INT, 12L, vx.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 16L, vy.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 20L, 0);
            WgpuContext.BindingSlice[] binds = {
                vc.toBindingSlice(),
                vx.toBindingSlice(),
                vy.toBindingSlice(),
                new WgpuContext.BindingSlice(outHandle.buffer(), 0L, outHandle.bucketBytes())
            };
            b.dispatch1D(b.pipelineFor(WgslKernelId.WHERE_32), uni, binds, len);
        }
        vc.releaseIfTemporary();
        vx.releaseIfTemporary();
        vy.releaseIfTemporary();
        return b.wrapGpuTensor(dt, x.shape(), outHandle);
    }

    Tensor tryGather(Tensor table, int axis, Tensor indices) {
        DType dt = table.dtype();
        if ((dt != DType.FLOAT && dt != DType.INT) || indices.dtype() != DType.INT) {
            return null;
        }
        int[] tSh = table.shape();
        int[] iSh = indices.shape();
        if (tSh.length == 0) {
            return null;
        }
        int ax = WgpuTensorBackend.normalizeAxis(axis, tSh.length);
        int axisLen = tSh[ax];
        int[] outSh = new int[tSh.length - 1 + iSh.length];
        int p = 0;
        long outer = 1L;
        for (int d = 0; d < ax; d++) {
            outSh[p++] = tSh[d];
            outer *= tSh[d];
        }
        for (int d : iSh) {
            outSh[p++] = d;
        }
        long inner = 1L;
        for (int d = ax + 1; d < tSh.length; d++) {
            outSh[p++] = tSh[d];
            inner *= tSh[d];
        }
        long idxLen = indices.size();
        long totalOut = outer * idxLen * inner;
        if (totalOut <= 0L
                || totalOut > Integer.MAX_VALUE
                || idxLen <= 0L
                || axisLen <= 0
                || !shouldOffload(totalOut, table, indices)) {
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
                if (v < 0 || v >= axisLen) {
                    throw new IndexOutOfBoundsException(
                            "gather index " + v + " out of bounds for axis size " + axisLen);
                }
            }
        }
        WgpuTensorBackend.DeviceView vt = b.ensureContigDeviceView(table);
        WgpuTensorBackend.DeviceView vi = b.ensureContigDeviceView(indices);
        GpuBufferPool.WgpuBufferHandle outHandle = b.pool.allocateHandle(totalOut * 4L, false);
        GpuBufferPool.WgpuBufferHandle latch = idxOnGpu ? b.pool.allocateHandle(16L, true) : null;
        MemorySegment dummy = latch == null ? b.pool.dummyZeroBuffer() : null;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment uni = arena.allocate(32L, 8L);
            uni.fill((byte) 0);
            uni.set(ValueLayout.JAVA_INT, 0L, (int) totalOut);
            uni.set(ValueLayout.JAVA_INT, 4L, WgpuTensorBackend.WG_STRIDE_1D);
            uni.set(ValueLayout.JAVA_INT, 8L, axisLen);
            uni.set(ValueLayout.JAVA_INT, 12L, (int) idxLen);
            uni.set(ValueLayout.JAVA_INT, 16L, (int) inner);
            uni.set(ValueLayout.JAVA_INT, 20L, vt.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 24L, vi.elemOffsetInBinding());
            WgpuContext.BindingSlice[] binds = {
                vt.toBindingSlice(),
                vi.toBindingSlice(),
                new WgpuContext.BindingSlice(outHandle.buffer(), 0L, outHandle.bucketBytes()),
                latch != null
                        ? new WgpuContext.BindingSlice(latch.buffer(), 0L, latch.bucketBytes())
                        : new WgpuContext.BindingSlice(dummy, 0L, 16L)
            };
            b.dispatch1D(b.pipelineFor(WgslKernelId.GATHER_32), uni, binds, (int) totalOut);
        }
        vt.releaseIfTemporary();
        vi.releaseIfTemporary();
        if (latch != null && b.pool.readAndReleaseIntLatch(latch) != 0) {
            outHandle.donateToPool();
            throw new IndexOutOfBoundsException("gather index out of bounds");
        }
        return b.wrapGpuTensor(dt, outSh, outHandle);
    }

    private static final String SLICE_UPDATE_STRIDED_AX0_WGSL =
            """
            struct Params {
                len: u32,
                wg_stride: u32,
                src_off: u32,
                dst_off: u32,
                d1: u32,
                d2: u32,
                d3: u32,
                p0: u32,
                s0: u32,
                s1: u32,
                s2: u32,
                s3: u32,
            }
            @group(0) @binding(0) var<uniform> params: Params;
            @group(0) @binding(1) var<storage, read> src_buf: array<u32>;
            @group(0) @binding(2) var<storage, read_write> dst_buf: array<u32>;

            @compute @workgroup_size(256, 1, 1)
            fn main(@builtin(global_invocation_id) gid: vec3<u32>) {
                let i = gid.x + gid.y * params.wg_stride;
                if (i >= params.len) {
                    return;
                }
                let c3 = i % params.d3;
                let t2 = i / params.d3;
                let c2 = t2 % params.d2;
                let t1 = t2 / params.d2;
                let c1 = t1 % params.d1;
                let c0 = t1 / params.d1;
                let si = params.src_off + c0 * params.s0 + c1 * params.s1 + c2 * params.s2 + c3 * params.s3;
                dst_buf[params.dst_off + i] = src_buf[si];
            }
            """;

    Tensor trySliceUpdate(
            Tensor target, int axis, int start, Tensor value, boolean reuseFirstUnique) {
        DType dt = target.dtype();
        if (dt != value.dtype() || (dt != DType.FLOAT && dt != DType.INT)) {
            return null;
        }
        int[] tSh = target.shape();
        int[] vSh = value.shape();
        if (tSh.length == 0 || tSh.length != vSh.length) {
            return null;
        }
        int ax = WgpuTensorBackend.normalizeAxis(axis, tSh.length);
        for (int d = 0; d < tSh.length; d++) {
            if (d != ax && tSh[d] != vSh[d]) {
                return null;
            }
        }
        int tAx = tSh[ax];
        int vAx = vSh[ax];
        if (start < 0 || start + vAx > tAx) {
            return null;
        }
        long tSize = target.size();
        long vSize = value.size();
        if (tSize <= 0L
                || tSize > Integer.MAX_VALUE
                || vSize <= 0L
                || !shouldOffload(tSize, target, value)) {
            return null;
        }
        long inner = 1L;
        for (int d = ax + 1; d < tSh.length; d++) {
            inner *= tSh[d];
        }
        Tensor fusedKv =
                b.ropeKvOps.tryInterceptSliceUpdate(
                        target, ax, start, vAx, inner, value, reuseFirstUnique);
        if (fusedKv != null) {
            return fusedKv;
        }
        if (reuseFirstUnique
                && ax == 0
                && !value.isContiguous()
                && vSh.length <= 4
                && value.offset() >= 0L
                && target.isContiguous()
                && target.offset() == 0L
                && target.canReuseGpuInPlace()
                && target.storage().gpuHandle() instanceof GpuBufferPool.WgpuBufferHandle dstH
                && dstH.isLive()
                && value.storage().gpuHandle() instanceof GpuBufferPool.WgpuBufferHandle srcH
                && srcH.isLive()
                && !dstH.buffer().equals(srcH.buffer())) {
            long[] vSt = value.strides();
            int[] tr = batchOps.matchTiledTranspose32(vSh, vSt);
            if (tr != null) {
                batchOps.dispatchTiledTranspose32(
                        srcH, value.offset(), dstH, (int) (start * inner), tr[0], tr[1], tr[2]);
                target.storage().invalidateHostArrayForGpuWrite();
                return target;
            }
            boolean nonNegStrides = true;
            for (long s : vSt) {
                if (s < 0L || s > Integer.MAX_VALUE) {
                    nonNegStrides = false;
                    break;
                }
            }
            if (nonNegStrides && value.offset() <= Integer.MAX_VALUE) {
                int[] dims4 = {1, 1, 1, 1};
                int[] str4 = {0, 0, 0, 0};
                int pad = 4 - vSh.length;
                for (int d = 0; d < vSh.length; d++) {
                    dims4[pad + d] = vSh[d];
                    str4[pad + d] = (int) vSt[d];
                }
                long rawSrc = value.offset() * 4L;
                int remSrc = b.remElemOffset(rawSrc, 4, srcH.bucketBytes());
                try (Arena arena = Arena.ofConfined()) {
                    MemorySegment uni = arena.allocate(48L, 8L);
                    uni.set(ValueLayout.JAVA_INT, 0L, (int) vSize);
                    uni.set(ValueLayout.JAVA_INT, 4L, WgpuTensorBackend.WG_STRIDE_1D);
                    uni.set(ValueLayout.JAVA_INT, 8L, remSrc);
                    uni.set(ValueLayout.JAVA_INT, 12L, (int) (start * inner));
                    uni.set(ValueLayout.JAVA_INT, 16L, dims4[1]);
                    uni.set(ValueLayout.JAVA_INT, 20L, dims4[2]);
                    uni.set(ValueLayout.JAVA_INT, 24L, dims4[3]);
                    uni.set(ValueLayout.JAVA_INT, 28L, 0);
                    uni.set(ValueLayout.JAVA_INT, 32L, str4[0]);
                    uni.set(ValueLayout.JAVA_INT, 36L, str4[1]);
                    uni.set(ValueLayout.JAVA_INT, 40L, str4[2]);
                    uni.set(ValueLayout.JAVA_INT, 44L, str4[3]);
                    WgpuContext.BindingSlice[] binds = {
                        new WgpuContext.BindingSlice(srcH.buffer(), rawSrc, srcH.bucketBytes()),
                        new WgpuContext.BindingSlice(dstH.buffer(), 0L, dstH.bucketBytes())
                    };
                    b.dispatch1D(
                            b.ctx.getOrCompileNamed(
                                    "fast:SLICE_UPDATE_STRIDED_AX0_32",
                                    "SLICE_UPDATE_STRIDED_AX0_32",
                                    SLICE_UPDATE_STRIDED_AX0_WGSL),
                            uni,
                            binds,
                            (int) vSize);
                }
                target.storage().invalidateHostArrayForGpuWrite();
                return target;
            }
        }
        WgpuTensorBackend.DeviceView vt = b.ensureContigDeviceView(target);
        WgpuTensorBackend.DeviceView vv = b.ensureContigDeviceView(value);
        boolean inPlace =
                reuseFirstUnique
                        && target.canReuseGpuInPlace()
                        && vt.rawByteOffset() == 0L
                        && vt.handle() == target.storage().gpuHandle()
                        && !vt.buffer().equals(vv.buffer());
        GpuBufferPool.WgpuBufferHandle outHandle =
                inPlace ? vt.handle() : b.pool.allocateHandle(tSize * 4L, false);
        int threads = (int) (inPlace ? vSize : tSize);
        MemorySegment dummy = b.pool.dummyZeroBuffer();
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment uni = arena.allocate(48L, 8L);
            uni.fill((byte) 0);
            uni.set(ValueLayout.JAVA_INT, 0L, threads);
            uni.set(ValueLayout.JAVA_INT, 4L, WgpuTensorBackend.WG_STRIDE_1D);
            uni.set(ValueLayout.JAVA_INT, 8L, tAx);
            uni.set(ValueLayout.JAVA_INT, 12L, vAx);
            uni.set(ValueLayout.JAVA_INT, 16L, start);
            uni.set(ValueLayout.JAVA_INT, 20L, (int) inner);
            uni.set(ValueLayout.JAVA_INT, 24L, vt.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 28L, vv.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 32L, 0);
            uni.set(ValueLayout.JAVA_INT, 36L, inPlace ? 1 : 0);
            // Note: WebGPU forbids aliasing the same storage buffer as both read & read_write in
            // one bind group! Bind dummyZeroBuffer to binding 1 when running inPlace.
            WgpuContext.BindingSlice[] binds = {
                inPlace ? new WgpuContext.BindingSlice(dummy, 0L, 16L) : vt.toBindingSlice(),
                vv.toBindingSlice(),
                new WgpuContext.BindingSlice(outHandle.buffer(), 0L, outHandle.bucketBytes())
            };
            b.dispatch1D(b.pipelineFor(WgslKernelId.SLICE_UPDATE_32), uni, binds, threads);
        }
        vv.releaseIfTemporary();
        if (inPlace) {
            target.storage().invalidateHostArrayForGpuWrite();
            return target;
        }
        vt.releaseIfTemporary();
        return b.wrapGpuTensor(dt, tSh, outHandle);
    }

    // mode: 0 = standard A[M,K] @ B[K,N], 1 = NT A[M,K] @ B[N,K]^T, 2 = TN A[K,M]^T @ B[K,N]
    Tensor tryMatmul(Tensor a, Tensor rhs, Tensor bias, float scale, DType accumDt, int mode) {
        DType dt = a.dtype();
        if (dt != rhs.dtype()) {
            return null;
        }
        if (dt != DType.FLOAT && dt != DType.INT && dt != DType.FLOAT16 && dt != DType.BFLOAT16) {
            return null;
        }
        if ((dt == DType.INT || dt == DType.FLOAT16 || dt == DType.BFLOAT16)
                && (mode != 0 || bias != null)) {
            return null;
        }
        if (accumDt != null && accumDt != dt && !(dt.isFloating() && accumDt == DType.FLOAT)) {
            return null;
        }
        if (mode == 0
                && bias == null
                && scale == 1.0f
                && (accumDt == null || accumDt == DType.FLOAT)) {
            Tensor swapped = batchOps.tryPairSwapMatmul(a, rhs);
            if (swapped != null) {
                return swapped;
            }
        }
        int[] aSh = a.shape();
        int[] bSh = rhs.shape();
        int rA = aSh.length;
        int rB = bSh.length;
        if (rA == 0 || rB == 0 || (mode != 0 && (rA < 2 || rB < 2))) {
            return null;
        }

        boolean sqM = rA == 1;
        boolean sqN = rB == 1;
        int m;
        int kA;
        if (sqM) {
            m = 1;
            kA = aSh[0];
        } else if (mode == 2) {
            kA = aSh[rA - 2];
            m = aSh[rA - 1];
        } else {
            m = aSh[rA - 2];
            kA = aSh[rA - 1];
        }

        int kB;
        int n;
        if (sqN) {
            kB = bSh[0];
            n = 1;
        } else if (mode == 1) {
            n = bSh[rB - 2];
            kB = bSh[rB - 1];
        } else {
            kB = bSh[rB - 2];
            n = bSh[rB - 1];
        }
        if (kA != kB || m <= 0 || n <= 0 || kA <= 0) {
            return null;
        }
        int k = kA;

        int batchRankA = Math.max(0, rA - 2);
        int batchRankB = Math.max(0, rB - 2);
        if (batchRankA != batchRankB) {
            // Only equal batch ranks (or broadcast 1 vs B within equal rank) here
            if (batchRankA > 0 && batchRankB > 0) {
                return null;
            }
        }
        int batchRank = Math.max(batchRankA, batchRankB);
        if (batchRank > 1) {
            return null;
        }
        int batches = 1;
        int batchStrideA = 0;
        int batchStrideB = 0;
        if (batchRank == 1) {
            int ba = batchRankA == 1 ? aSh[0] : 1;
            int bb = batchRankB == 1 ? bSh[0] : 1;
            if (ba != bb && ba != 1 && bb != 1) {
                return null;
            }
            batches = Math.max(ba, bb);
            batchStrideA = ba == 1 ? 0 : m * k;
            batchStrideB = bb == 1 ? 0 : k * n;
        }

        int wgX = WgpuTensorBackend.tileGrid(n);
        int wgY = WgpuTensorBackend.tileGrid(m);
        int maxWg = Math.min(65_535, b.ctx.maxWorkgroupsPerDim());
        if (wgX > maxWg || wgY > maxWg || batches <= 0 || batches > maxWg) {
            return null;
        }
        if (!shouldOffload((long) batches * m * n * k, a, rhs, bias)) {
            return null;
        }
        if (bias != null
                && (bias.dtype() != DType.FLOAT || bias.rank() != 1 || bias.shape()[0] != n)) {
            return null;
        }

        int[] outShape;
        if (sqM && sqN) {
            outShape = new int[0];
        } else if (sqM) {
            outShape = batchRank == 1 ? new int[] {batches, n} : new int[] {n};
        } else if (sqN) {
            outShape = batchRank == 1 ? new int[] {batches, m} : new int[] {m};
        } else {
            outShape = batchRank == 1 ? new int[] {batches, m, n} : new int[] {m, n};
        }

        DType outDt =
                (accumDt == DType.FLOAT && (dt == DType.FLOAT16 || dt == DType.BFLOAT16))
                        ? DType.FLOAT
                        : dt;
        long outElems = (long) batches * m * n;
        WgpuTensorBackend.DeviceView va = b.ensureContigDeviceView(a);
        WgpuTensorBackend.DeviceView vb = b.ensureContigDeviceView(rhs);
        MemorySegment dummy = b.pool.dummyZeroBuffer();

        if (dt == DType.INT) {
            GpuBufferPool.WgpuBufferHandle outH = b.pool.allocateHandle(outElems * 4L, false);
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment uni = arena.allocate(32L, 8L);
                uni.set(ValueLayout.JAVA_INT, 0L, m);
                uni.set(ValueLayout.JAVA_INT, 4L, n);
                uni.set(ValueLayout.JAVA_INT, 8L, k);
                uni.set(ValueLayout.JAVA_INT, 12L, va.elemOffsetInBinding());
                uni.set(ValueLayout.JAVA_INT, 16L, vb.elemOffsetInBinding());
                uni.set(ValueLayout.JAVA_INT, 20L, 0);
                uni.set(ValueLayout.JAVA_INT, 24L, batchStrideA);
                uni.set(ValueLayout.JAVA_INT, 28L, batchStrideB);
                WgpuContext.BindingSlice[] binds = {
                    va.toBindingSlice(),
                    vb.toBindingSlice(),
                    new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes())
                };
                b.ctx.dispatch(
                        b.pipelineFor(WgslKernelId.MATMUL_I32), uni, binds, wgX, wgY, batches);
            }
            va.releaseIfTemporary();
            vb.releaseIfTemporary();
            return b.wrapGpuTensor(DType.INT, outShape, outH);
        }

        if (dt == DType.FLOAT16 || dt == DType.BFLOAT16) {
            boolean outF32 = outDt == DType.FLOAT;
            boolean nativeF16 = dt == DType.FLOAT16 && b.ctx.hasShaderF16();
            GpuBufferPool.WgpuBufferHandle outH =
                    b.pool.allocateHandle(outElems * outDt.byteWidth(), !outF32 && !nativeF16);
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment uni = arena.allocate(48L, 8L);
                uni.fill((byte) 0);
                uni.set(ValueLayout.JAVA_INT, 0L, m);
                uni.set(ValueLayout.JAVA_INT, 4L, n);
                uni.set(ValueLayout.JAVA_INT, 8L, k);
                if (nativeF16) {
                    uni.set(ValueLayout.JAVA_INT, 12L, va.elemOffsetInBinding());
                    uni.set(ValueLayout.JAVA_INT, 16L, vb.elemOffsetInBinding());
                    uni.set(ValueLayout.JAVA_INT, 20L, 0);
                    uni.set(ValueLayout.JAVA_INT, 24L, 0);
                } else {
                    uni.set(ValueLayout.JAVA_INT, 12L, dt == DType.FLOAT16 ? 2 : 3);
                    uni.set(ValueLayout.JAVA_INT, 16L, va.elemOffsetInBinding());
                    uni.set(ValueLayout.JAVA_INT, 20L, vb.elemOffsetInBinding());
                    uni.set(ValueLayout.JAVA_INT, 24L, 0);
                }
                uni.set(ValueLayout.JAVA_INT, 28L, batchStrideA);
                uni.set(ValueLayout.JAVA_INT, 32L, batchStrideB);
                uni.set(ValueLayout.JAVA_INT, 36L, m * n);
                uni.set(ValueLayout.JAVA_INT, 40L, outF32 ? 1 : 0);
                uni.set(ValueLayout.JAVA_FLOAT, 44L, scale);
                WgpuContext.BindingSlice outSlice =
                        new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes());
                WgpuContext.BindingSlice dummySlice = new WgpuContext.BindingSlice(dummy, 0L, 16L);
                WgpuContext.BindingSlice[] binds = {
                    va.toBindingSlice(),
                    vb.toBindingSlice(),
                    outF32 ? dummySlice : outSlice,
                    outF32 ? outSlice : dummySlice
                };
                WgslKernelId kid =
                        nativeF16
                                ? WgslKernelId.MATMUL_F16_NATIVE
                                : WgslKernelId.MATMUL_HALF_UNPACK_F32;
                b.ctx.dispatch(b.pipelineFor(kid), uni, binds, wgX, wgY, batches);
            }
            va.releaseIfTemporary();
            vb.releaseIfTemporary();
            return b.wrapGpuTensor(outDt, outShape, outH);
        }

        // Standard f32 / NT / TN
        WgpuTensorBackend.DeviceView vBias = bias != null ? b.ensureContigDeviceView(bias) : null;
        GpuBufferPool.WgpuBufferHandle outH = b.pool.allocateHandle(outElems * 4L, false);
        if (mode == 0
                && batches == 1
                && n == 1
                && (k & 3) == 0
                && b.ctx.hasUniformSubgroup32()
                && (va.elemOffsetInBinding() & 3) == 0
                && (vb.elemOffsetInBinding() & 3) == 0) {
            boolean oneRow = m <= 4_096;
            int rowsPerWg = oneRow ? 4 : 8;
            int groups = (m + rowsPerWg - 1) / rowsPerWg;
            int fx = Math.min(groups, maxWg);
            int fy = (groups + fx - 1) / fx;
            int biasMode = vBias == null ? 0 : (bias.size() == 1L ? 1 : 2);
            MemorySegment uni = WgpuContext.uniformScratch(48);
            uni.set(ValueLayout.JAVA_INT, 0L, m);
            uni.set(ValueLayout.JAVA_INT, 4L, k >>> 2);
            uni.set(ValueLayout.JAVA_INT, 8L, va.elemOffsetInBinding() >>> 2);
            uni.set(ValueLayout.JAVA_INT, 12L, vb.elemOffsetInBinding() >>> 2);
            uni.set(ValueLayout.JAVA_INT, 16L, vBias != null ? vBias.elemOffsetInBinding() : 0);
            uni.set(ValueLayout.JAVA_INT, 20L, biasMode);
            uni.set(ValueLayout.JAVA_FLOAT, 24L, scale);
            uni.set(ValueLayout.JAVA_INT, 28L, fx);
            uni.set(ValueLayout.JAVA_INT, 32L, oneRow ? 1 : 0);
            WgpuContext.BindingSlice[] binds = {
                va.toBindingSlice(),
                vb.toBindingSlice(),
                vBias != null
                        ? vBias.toBindingSlice()
                        : new WgpuContext.BindingSlice(dummy, 0L, 16L),
                new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes())
            };
            b.ctx.dispatch(
                    b.ctx.getOrCompileNamed(
                            "fast:GEMV_F32", "GEMV_F32", WgpuMxfp4Kernels.GEMV_F32_WGSL),
                    uni,
                    binds,
                    fx,
                    fy,
                    1);
            va.releaseIfTemporary();
            vb.releaseIfTemporary();
            if (vBias != null) {
                vBias.releaseIfTemporary();
            }
            return b.wrapGpuTensor(DType.FLOAT, outShape, outH);
        }
        WgslKernelId kid =
                mode == 1
                        ? WgslKernelId.MATMUL_NT_F32
                        : (mode == 2 ? WgslKernelId.MATMUL_TN_F32 : WgslKernelId.MATMUL_F32);
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment uni = arena.allocate(48L, 8L);
            uni.set(ValueLayout.JAVA_INT, 0L, m);
            uni.set(ValueLayout.JAVA_INT, 4L, n);
            uni.set(ValueLayout.JAVA_INT, 8L, k);
            uni.set(ValueLayout.JAVA_INT, 12L, va.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 16L, vb.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 20L, vBias != null ? vBias.elemOffsetInBinding() : 0);
            uni.set(ValueLayout.JAVA_INT, 24L, 0);
            uni.set(ValueLayout.JAVA_INT, 28L, batchStrideA);
            uni.set(ValueLayout.JAVA_INT, 32L, batchStrideB);
            uni.set(ValueLayout.JAVA_INT, 36L, m * n);
            uni.set(ValueLayout.JAVA_INT, 40L, vBias != null ? 1 : 0);
            uni.set(ValueLayout.JAVA_FLOAT, 44L, scale);
            WgpuContext.BindingSlice[] binds = {
                va.toBindingSlice(),
                vb.toBindingSlice(),
                vBias != null
                        ? vBias.toBindingSlice()
                        : new WgpuContext.BindingSlice(dummy, 0L, 16L),
                new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes())
            };
            b.ctx.dispatch(b.pipelineFor(kid), uni, binds, wgX, wgY, batches);
        }
        va.releaseIfTemporary();
        vb.releaseIfTemporary();
        if (vBias != null) {
            vBias.releaseIfTemporary();
        }
        return b.wrapGpuTensor(DType.FLOAT, outShape, outH);
    }

    Tensor tryMatmulIndexed(Tensor w, Tensor ids, Tensor x, DType accumDt) {
        if (w.dtype() != DType.FLOAT
                || x.dtype() != DType.FLOAT
                || ids.dtype() != DType.INT
                || (accumDt != null && accumDt != DType.FLOAT)) {
            return null;
        }
        int[] wSh = w.shape();
        int[] idsSh = ids.shape();
        int[] xSh = x.shape();
        if (wSh.length != 3 || (idsSh.length != 1 && idsSh.length != 2) || xSh.length < 1) {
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
        int wgX = WgpuTensorBackend.tileGrid(totalSlots);
        int wgY = WgpuTensorBackend.tileGrid(m);
        int maxWg = Math.min(65_535, b.ctx.maxWorkgroupsPerDim());
        if (totalSlots <= 0 || wgX > maxWg || wgY > maxWg) {
            return null;
        }
        if (!shouldOffload((long) m * totalSlots * k, w, ids, x)) {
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

        WgpuTensorBackend.DeviceView vw = b.ensureContigDeviceView(w);
        WgpuTensorBackend.DeviceView vids = b.ensureContigDeviceView(ids);
        WgpuTensorBackend.DeviceView vx = b.ensureContigDeviceView(x);
        GpuBufferPool.WgpuBufferHandle outH =
                b.pool.allocateHandle((long) m * totalSlots * 4L, false);
        GpuBufferPool.WgpuBufferHandle latch = idsOnGpu ? b.pool.allocateHandle(16L, true) : null;
        MemorySegment dummy = latch == null ? b.pool.dummyZeroBuffer() : null;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment uni = arena.allocate(48L, 8L);
            uni.fill((byte) 0);
            uni.set(ValueLayout.JAVA_INT, 0L, e);
            uni.set(ValueLayout.JAVA_INT, 4L, m);
            uni.set(ValueLayout.JAVA_INT, 8L, k);
            uni.set(ValueLayout.JAVA_INT, 12L, totalSlots);
            uni.set(ValueLayout.JAVA_INT, 16L, xCols);
            uni.set(ValueLayout.JAVA_INT, 20L, xMode);
            uni.set(ValueLayout.JAVA_INT, 24L, dim1);
            uni.set(ValueLayout.JAVA_INT, 28L, vw.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 32L, vids.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 36L, vx.elemOffsetInBinding());
            uni.set(ValueLayout.JAVA_INT, 40L, 0);
            WgpuContext.BindingSlice[] binds = {
                vw.toBindingSlice(),
                vids.toBindingSlice(),
                vx.toBindingSlice(),
                new WgpuContext.BindingSlice(outH.buffer(), 0L, outH.bucketBytes()),
                latch != null
                        ? new WgpuContext.BindingSlice(latch.buffer(), 0L, latch.bucketBytes())
                        : new WgpuContext.BindingSlice(dummy, 0L, 16L)
            };
            b.ctx.dispatch(b.pipelineFor(WgslKernelId.MATMUL_INDEXED_F32), uni, binds, wgX, wgY, 1);
        }
        vw.releaseIfTemporary();
        vids.releaseIfTemporary();
        vx.releaseIfTemporary();
        if (latch != null && b.pool.readAndReleaseIntLatch(latch) != 0) {
            outH.donateToPool();
            throw new TensorShapeException("matmulIndexed expert id out of bounds");
        }
        return b.wrapGpuTensor(DType.FLOAT, outShape, outH);
    }
}
