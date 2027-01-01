package org.babblelang.runtime.tensor;

import java.util.Arrays;
import java.util.Random;
import org.babblelang.runtime.jvm.BFloat16;
import org.babblelang.runtime.jvm.Callable;
import org.babblelang.runtime.jvm.Float16;
import org.babblelang.runtime.jvm.SpinPool;

/**
 * Direct static dispatch helpers called by compiled JVM bytecode ({@code JvmTensorEmitter}) and
 * fused elementwise kernels ({@code BIP033-I3}–{@code P5}). Strictly {@code java.base}-only.
 */
public final class TensorRuntimeBridge {
    private TensorRuntimeBridge() {}

    public static Tensor zeros(String dtypeName, int[] dims) {
        return Tensor.zeros(DType.fromBabbleName(dtypeName), dims);
    }

    public static Tensor ones(String dtypeName, int[] dims) {
        return Tensor.ones(DType.fromBabbleName(dtypeName), dims);
    }

    public static Tensor eye(String dtypeName, int[] dims) {
        return Tensor.eye(DType.fromBabbleName(dtypeName), dims.length > 0 ? dims[0] : 0);
    }

    public static Tensor full(String dtypeName, Object value, int[] dims) {
        return Tensor.full(DType.fromBabbleName(dtypeName), value, dims);
    }

    public static Tensor of(String dtypeName, int[] dims, Object[] args, boolean nested) {
        if (nested) {
            Tensor[] rows = new Tensor[args.length];
            for (int i = 0; i < args.length; i++) {
                rows[i] = (Tensor) args[i];
            }
            return Tensor.stack(0, rows);
        }
        int[] actualDims = (dims.length == 0 || hasNeg(dims)) ? new int[] {args.length} : dims;
        return Tensor.ofFlat(DType.fromBabbleName(dtypeName), actualDims, args);
    }

    public static Tensor rand(String dtypeName, int[] dims, Object seed) {
        Random rng = seed != null ? new Random(((Number) seed).longValue()) : null;
        return Tensor.rand(DType.fromBabbleName(dtypeName), rng, dims);
    }

    public static Tensor fromMmap(
            Object region, long byteOffset, Object fmt, String dtypeName, int[] dims) {
        return Tensor.fromMappedAny(region, byteOffset, fmt, DType.fromBabbleName(dtypeName), dims);
    }

    public static TensorBuilder builder(String dtypeName, int[] dims) {
        return Tensor.builder(DType.fromBabbleName(dtypeName), dims);
    }

    /**
     * Deterministic post-statement GPU buffer recycling hook emitted by {@code
     * JvmDeadTensorDonator} when a locally-owned, non-escaping {@link Tensor} binding dies after
     * {@code result} has been computed.
     */
    public static void donateDeadGpuOperand(Object result, Object candidate) {
        if (!(candidate instanceof Tensor t)) {
            return;
        }
        TensorStorage st = t.storage();
        if (st.hasHostArray() || st.format().isMmap()) {
            return;
        }
        GpuBufferHandle h = st.gpuHandle();
        if (h == null || !h.isLive() || sharesStorage(result, st)) {
            return;
        }
        h.tryDonateConsumed();
    }

    private static boolean sharesStorage(Object result, TensorStorage st) {
        if (result == null) {
            return false;
        }
        if (result instanceof Tensor rt) {
            return rt.storage() == st;
        }
        if (result instanceof Tensor[] arr) {
            for (Tensor rt : arr) {
                if (rt != null && rt.storage() == st) {
                    return true;
                }
            }
            return false;
        }
        if (result instanceof org.babblelang.runtime.jvm.Tuple tup) {
            int n = tup.size();
            for (int i = 0; i < n; i++) {
                if (sharesStorage(tup.get(i), st)) {
                    return true;
                }
            }
        }
        return false;
    }

    public static Tensor unary(Tensor t, String opName, boolean reuse) {
        TensorBackend.UnaryOp op = TensorBackend.UnaryOp.valueOf(opName);
        return TensorBackend.current().elementwiseUnary(op, t, reuse);
    }

    public static Tensor binary(
            Tensor left,
            Tensor right,
            String opName,
            int[] leftMap,
            int[] rightMap,
            boolean reuse) {
        TensorBackend.BinaryOp op = TensorBackend.BinaryOp.valueOf(opName);
        return Tensor.binaryAligned(op, left, right, leftMap, rightMap, reuse);
    }

    public static Tensor binaryScalar(
            Tensor t, Object scalar, String opName, boolean scalarOnLeft, boolean reuse) {
        TensorBackend.BinaryOp op = TensorBackend.BinaryOp.valueOf(opName);
        return Tensor.binaryWithScalar(op, t, scalar, scalarOnLeft, reuse);
    }

    public static Tensor reduce(Tensor t, String opName, int[] axes, boolean keepDims) {
        TensorBackend.ReduceOp op = TensorBackend.ReduceOp.valueOf(opName);
        return TensorBackend.current().reduce(op, t, axes, keepDims);
    }

    public static Tensor matmulAccum(Tensor a, Tensor b, String accumDtype) {
        return a.matmulAccum(b, DType.fromBabbleName(accumDtype));
    }

    public static Tensor matmulIndexed(Tensor w, Tensor ids, Tensor x, String accumDtype) {
        DType acc =
                (accumDtype == null || accumDtype.isEmpty())
                        ? null
                        : DType.fromBabbleName(accumDtype);
        return TensorBackend.current().matmulIndexed(w, ids, x, acc);
    }

    public static Tensor[] matmulMulti(Tensor[] weights, Tensor x, String accumDtype) {
        DType acc =
                (accumDtype == null || accumDtype.isEmpty())
                        ? null
                        : DType.fromBabbleName(accumDtype);
        return TensorBackend.current().matmulMulti(weights, x, acc);
    }

    public static Tensor[] matmulMultiBias(
            Tensor[] weights, Tensor x, Tensor[] biases, String accumDtype) {
        DType acc =
                (accumDtype == null || accumDtype.isEmpty())
                        ? null
                        : DType.fromBabbleName(accumDtype);
        return TensorBackend.current().matmulMulti(weights, x, biases, acc);
    }

    public static Tensor rmsNorm(
            Tensor x,
            Tensor weight,
            double eps,
            int[] axes,
            boolean keepDims,
            boolean addsOne,
            boolean divMode) {
        return TensorBackend.current().rmsNorm(x, weight, eps, axes, keepDims, addsOne, divMode);
    }

    public static Tensor layerNorm(
            Tensor x,
            Tensor weight,
            Tensor bias,
            double eps,
            int[] axes,
            boolean keepDims,
            boolean divMode) {
        return TensorBackend.current().layerNorm(x, weight, bias, eps, axes, keepDims, divMode);
    }

    public static Tensor softmax(Tensor x, int[] axes, boolean keepDims) {
        return TensorBackend.current().softmax(x, axes, keepDims);
    }

    public static Tensor addRmsNorm(
            Tensor x,
            Tensor r,
            Tensor weight,
            double eps,
            int[] axes,
            boolean keepDims,
            boolean addsOne,
            boolean divMode,
            boolean reuseX) {
        return TensorBackend.current()
                .addRmsNorm(x, r, weight, eps, axes, keepDims, addsOne, divMode, reuseX);
    }

    public static Tensor[] addRmsNormPair(
            Tensor x,
            Tensor r,
            Tensor weight,
            double eps,
            int[] axes,
            boolean keepDims,
            boolean addsOne,
            boolean divMode,
            boolean reuseX) {
        return TensorBackend.current()
                .addRmsNormPair(x, r, weight, eps, axes, keepDims, addsOne, divMode, reuseX, false);
    }

    public static Tensor[] addRmsNormPair(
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
        return TensorBackend.current()
                .addRmsNormPair(
                        x, r, weight, eps, axes, keepDims, addsOne, divMode, reuseX, reuseR);
    }

    public static Tensor addLayerNorm(
            Tensor x,
            Tensor r,
            Tensor weight,
            Tensor bias,
            double eps,
            int[] axes,
            boolean keepDims,
            boolean divMode,
            boolean reuseX) {
        return TensorBackend.current()
                .addLayerNorm(x, r, weight, bias, eps, axes, keepDims, divMode, reuseX);
    }

    public static Tensor[] addLayerNormPair(
            Tensor x,
            Tensor r,
            Tensor weight,
            Tensor bias,
            double eps,
            int[] axes,
            boolean keepDims,
            boolean divMode,
            boolean reuseX) {
        return TensorBackend.current()
                .addLayerNormPair(x, r, weight, bias, eps, axes, keepDims, divMode, reuseX);
    }

    public static Tensor matmulNT(Tensor a, Tensor b, String accumDtype) {
        return TensorBackend.current().matmulNT(a, b, accumDtype);
    }

    public static Tensor matmulTN(Tensor a, Tensor b, String accumDtype) {
        return TensorBackend.current().matmulTN(a, b, accumDtype);
    }

    public static Tensor matmulBias(Tensor a, Tensor b, Tensor bias, String accumDtype) {
        return TensorBackend.current().matmulBias(a, b, bias, accumDtype);
    }

    public static Tensor matmulScale(Tensor a, Tensor b, Object scalar, String accumDtype) {
        return TensorBackend.current().matmulScale(a, b, scalar, accumDtype);
    }

    public static Tensor logSoftmax(
            Tensor x, int[] axes, boolean keepDims, boolean logOfSoftmaxMode) {
        return TensorBackend.current().logSoftmax(x, axes, keepDims, logOfSoftmaxMode);
    }

    public static Tensor flashAttention(
            Tensor q, Tensor k, Tensor v, Tensor mask, Object scale, int scaleMode) {
        return TensorBackend.current().flashAttention(q, k, v, mask, scale, scaleMode);
    }

    /** Zeros, in memory of their own, with the shape and dtype of {@code like}. */
    public static Tensor zerosLike(Tensor like) {
        return TensorScatterKernels.zeros(like.dtype(), like.shape());
    }

    /** Zeros like {@code x} if it is a tensor of floats, else {@code x} itself. */
    public static Object zeroTangent(Object x) {
        return x instanceof Tensor t && t.dtype().isFloating() ? zerosLike(t) : x;
    }

    /** Adds {@code grad} to {@code view}, a view of {@code base}, and returns {@code base}. */
    public static Tensor addIntoView(Tensor base, Tensor view, Tensor grad) {
        TensorScatterKernels.addInto(view, grad);
        return base;
    }

    /** The elements of {@code x} at {@code indices} along {@code axis}, all else being equal. */
    public static Tensor takeAlong(Tensor x, int axis, Tensor indices) {
        return TensorScatterKernels.moveAlong(x, indices.shape(), axis, indices, false);
    }

    /** The transpose of {@link #takeAlong}: zeros of {@code shape} plus the elements of x. */
    public static Tensor putAlong(Tensor x, int[] shape, int axis, Tensor indices) {
        return TensorScatterKernels.moveAlong(x, shape, axis, indices, true);
    }

    /** Sums {@code t} over the axes that a broadcast from {@code shape} added or stretched. */
    public static Tensor sumTo(Tensor t, int[] shape) {
        Tensor out = t;
        while (out.rank() > shape.length) {
            out = out.sum(new int[] {0}, false);
        }
        for (int axis = 0; axis < shape.length; axis++) {
            if (shape[axis] != out.dim(axis)) {
                out = out.sum(new int[] {axis}, true);
            }
        }
        return out;
    }

    public static float[] hoistContigFloat(Tensor t, int expectedRank) {
        if (t != null
                && !TensorBackend.current().isGpuBackend()
                && !t.storage().hasGpuHandle()
                && t.isContiguous()
                && t.offset() == 0L
                && t.rank() == expectedRank
                && t.storage().isMutableDenseArray()
                && t.dtype() == DType.FLOAT) {
            return t.storage().floatArray();
        }
        return null;
    }

    public static Tensor cast(Tensor t, String targetDtype) {
        return t.cast(DType.fromBabbleName(targetDtype));
    }

    public static String dtypeName(Tensor t) {
        return t.dtype().babbleName();
    }

    public static Object withDims(Tensor t, Object fn) {
        return ((Callable) fn)
                .call(
                        new Object[] {t},
                        null,
                        new org.babblelang.common.CallSite(
                                "<tensor>", 0, "withDims", new String[] {"x"}));
    }

    /**
     * Zero-copy forward coercion from {@code array} or {@code slice} (nullable-safe) into {@link
     * Tensor} ({@code BIP108-D2}).
     */
    public static Tensor coerceSeqToTensor(String dtypeName, Object seqValue) {
        if (seqValue == null) {
            return null;
        }
        if (seqValue instanceof Tensor t) {
            return t;
        }
        Object raw = org.babblelang.runtime.jvm.Values.unwrap(seqValue);
        if (raw == null) {
            return null;
        }
        if (raw instanceof Tensor t) {
            return t;
        }
        DType dt = DType.fromBabbleName(dtypeName);
        if (raw instanceof org.babblelang.runtime.jvm.Slice
                || raw instanceof org.babblelang.runtime.jvm.NdSlice) {
            return Tensor.fromSliceCoerce(dt, raw);
        }
        return Tensor.fromArrayCoerce(dt, raw);
    }

    /**
     * Range callback target for compile-time specialized {@code $fused$N} float loops ({@code
     * BIP090-I2}).
     */
    @FunctionalInterface
    public interface FloatRangeFn {
        void run(int lo, int hi);
    }

    /**
     * Returns {@code t}'s dense {@code float[]} when contiguous, offset-0, and same shape as {@code
     * first}.
     */
    public static float[] checkDenseFloat(Tensor t, Tensor first) {
        if (t == null
                || t.dtype() != DType.FLOAT
                || !t.isContiguous()
                || t.offset() != 0L
                || !t.storage().isMutableDenseArray()) {
            return null;
        }
        if (TensorBackend.current().isGpuBackend()
                && (t.storage().hasGpuHandle()
                        || (first != null && first.storage().hasGpuHandle())
                        || t.size() >= 64L)) {
            return null;
        }
        if (first != null && !Arrays.equals(t.shapeInternal(), first.shapeInternal())) {
            return null;
        }
        return t.storage().floatArray();
    }

    /**
     * Returns the {@code float[]} of an array or slice, if {@link #checkDenseFloat} would return it
     * for the tensor that {@code seq} passes as.
     */
    public static float[] checkDenseFloatSeq(Object seq, Tensor first) {
        Object raw = org.babblelang.runtime.jvm.Values.unwrap(seq);
        if (raw == null || first == null || TensorBackend.current().isGpuBackend()) {
            return null;
        }
        int[] shape = first.shapeInternal();
        if (raw instanceof float[] arr) {
            return shape.length == 1 && shape[0] == arr.length ? arr : null;
        }
        return org.babblelang.runtime.jvm.NdSeqRuntime.wholeData(raw, shape) instanceof float[] arr
                ? arr
                : null;
    }

    /**
     * Allocates a fresh {@code float[len]} or donates {@code first}'s backing array for FBIP reuse.
     */
    public static float[] allocOrReuseFusedFloat(Tensor first, boolean reuseFirstUnique, int len) {
        if (reuseFirstUnique && first.canReuseInPlace()) {
            return first.storage().floatArray();
        }
        return new float[len];
    }

    /**
     * Wraps the output {@code float[]} (or returns {@code first} directly when reused in place).
     */
    public static Tensor finishFusedFloat(Tensor first, float[] outArr, boolean reuseFirstUnique) {
        if (reuseFirstUnique && first.storage().floatArray() == outArr) {
            return first;
        }
        int[] shape = first.shapeInternal().clone();
        return new Tensor(
                TensorStorage.wrapDenseArray(DType.FLOAT, outArr),
                0L,
                shape,
                Tensor.contiguousStrides(shape),
                true,
                false);
    }

    /** Dispatches a compiled {@code $fusedLoop$N} range callback across {@link SpinPool}. */
    public static void dispatchFusedFloat(int len, FloatRangeFn fn) {
        int maxThreads = SpinPool.INSTANCE.nativeDecodeThreads();
        int threads = Math.min(maxThreads, Math.max(1, len / 1024));
        if (threads > 1) {
            SpinPool.INSTANCE.run(
                    Math.min(len, threads),
                    (wid, active) -> {
                        int lo = (int) (((long) wid * len) / active);
                        int hi = (int) (((long) (wid + 1) * len) / active);
                        if (lo < hi) {
                            fn.run(lo, hi);
                        }
                    });
        } else {
            fn.run(0, len);
        }
    }

    public static float fastTanh(float v) {
        return CpuFloatKernels.fastTanhFloat(v);
    }

    public static float fastSigmoid(float v) {
        return CpuFloatKernels.fastSigmoidFloat(v);
    }

    public static float fastSilu(float v) {
        return CpuFloatKernels.fastSiluFloat(v);
    }

    public static float fastGelu(float v) {
        return CpuFloatKernels.fastGeluFloat(v);
    }

    /**
     * Executes a compile-time fused elementwise DAG over contiguous tensors in a single pass with
     * zero intermediate tensor allocations ({@code BIP033-I5}, {@code BIP090-I2}).
     */
    public static Tensor evalFusedKernel(
            String dtypeName,
            String[] ops,
            int[] leftRefs,
            int[] rightRefs,
            boolean[] isUnary,
            Object[] inputs,
            boolean reuseFirstUnique) {
        return evalFusedKernel(
                dtypeName, ops, leftRefs, rightRefs, null, isUnary, inputs, reuseFirstUnique);
    }

    public static Tensor evalFusedKernel(
            String dtypeName,
            String[] ops,
            int[] leftRefs,
            int[] rightRefs,
            int[] thirdRefs,
            boolean[] isUnary,
            Object[] inputs,
            boolean reuseFirstUnique) {
        DType dtype = DType.fromBabbleName(dtypeName);
        // Compute broadcast output shape across all tensor inputs
        int[] shape = null;
        for (Object in : inputs) {
            if (in instanceof Tensor tt) {
                shape =
                        shape == null
                                ? tt.shape()
                                : JvmCpuTensorBackend.broadcastOutputShape(
                                        shape, tt.shapeInternal());
            }
        }
        if (shape == null) {
            throw new TensorShapeException("Fused tensor kernel has no tensor input");
        }
        int nSteps = ops.length;
        int nInputs = inputs.length;
        long total = Tensor.elementCount(shape);
        if (total > Integer.MAX_VALUE) {
            throw new TensorShapeException("Fused kernel size exceeds dense array capacity");
        }
        int len = (int) total;

        TensorBackend activeBackend = TensorBackend.current();
        if (activeBackend.isGpuBackend()) {
            Tensor gpuOut =
                    activeBackend.evalFusedKernel(
                            dtype,
                            ops,
                            leftRefs,
                            rightRefs,
                            thirdRefs,
                            isUnary,
                            inputs,
                            shape,
                            len,
                            reuseFirstUnique);
            if (gpuOut != null) {
                return gpuOut;
            }
        }

        // Check fast contiguous float/double/f16/bf16 path and broadcast mismatched shapes
        boolean allContigSameShape = true;
        Tensor[] tInputs = new Tensor[nInputs];
        double[] scalarInputs = new double[nInputs];
        boolean[] isScalarInput = new boolean[nInputs];
        for (int i = 0; i < nInputs; i++) {
            if (inputs[i] instanceof Tensor tt) {
                boolean sameShape = Arrays.equals(tt.shapeInternal(), shape);
                tInputs[i] = sameShape ? tt : tt.broadcastToInternal(shape);
                if (!sameShape
                        || !tt.isContiguous()
                        || tt.offset() != 0L
                        || !tt.storage().isMutableDenseArray()) {
                    allContigSameShape = false;
                }
            } else {
                isScalarInput[i] = true;
                scalarInputs[i] = ((Number) inputs[i]).doubleValue();
            }
        }

        TensorStorage outStore;
        Tensor reusedTarget = null;
        if (reuseFirstUnique
                && inputs.length > 0
                && inputs[0] instanceof Tensor t0
                && t0.canReuseInPlace()
                && Arrays.equals(t0.shape(), shape)
                && t0.dtype() == dtype) {
            outStore = t0.storage();
            reusedTarget = t0;
        } else {
            outStore = TensorStorage.allocateDense(dtype, len);
        }

        if (allContigSameShape && dtype == DType.FLOAT) {
            float[][] inArrs = new float[nInputs][];
            float[] scalarFloats = new float[nInputs];
            for (int i = 0; i < nInputs; i++) {
                if (isScalarInput[i]) {
                    scalarFloats[i] = (float) scalarInputs[i];
                } else {
                    inArrs[i] = tInputs[i].storage().floatArray();
                }
            }
            Tensor accel =
                    TensorBackend.current()
                            .evalFusedFloat(
                                    ops,
                                    leftRefs,
                                    rightRefs,
                                    thirdRefs,
                                    isUnary,
                                    inArrs,
                                    scalarFloats,
                                    isScalarInput,
                                    outStore,
                                    reusedTarget,
                                    shape,
                                    len);
            if (accel != null) {
                return accel;
            }
            return CpuFloatKernels.evalFusedFloat(
                    ops,
                    leftRefs,
                    rightRefs,
                    thirdRefs,
                    isUnary,
                    inArrs,
                    scalarFloats,
                    isScalarInput,
                    outStore,
                    reusedTarget,
                    shape,
                    len);
        } else if (thirdRefs != null
                || !tryFastBroadcast2DNormFloat(
                        dtype, ops, leftRefs, rightRefs, isUnary, inputs, shape, outStore)) {
            double[] regs = new double[nInputs + nSteps];
            long[] coords = new long[shape.length];
            for (int idx = 0; idx < len; idx++) {
                for (int i = 0; i < nInputs; i++) {
                    if (isScalarInput[i]) {
                        regs[i] = scalarInputs[i];
                    } else {
                        Tensor ti = tInputs[i];
                        long off =
                                ti.rank() == 0
                                        ? ti.offset()
                                        : JvmCpuTensorBackend.flatOffset(
                                                coords, ti.stridesInternal(), ti.offset());
                        regs[i] = ti.storage().getDouble(off);
                    }
                }
                for (int s = 0; s < nSteps; s++) {
                    double lv = regs[leftRefs[s]];
                    if (isUnary[s]) {
                        regs[nInputs + s] = evalGeneralUnary(dtype, ops[s], lv);
                    } else if (thirdRefs != null && thirdRefs[s] >= 0) {
                        double loB = regs[rightRefs[s]];
                        double hiB = regs[thirdRefs[s]];
                        regs[nInputs + s] =
                                roundToDType(dtype, lv < loB ? loB : (lv > hiB ? hiB : lv));
                    } else {
                        double rv = regs[rightRefs[s]];
                        regs[nInputs + s] = evalGeneralBinary(dtype, ops[s], lv, rv);
                    }
                }
                outStore.setDouble(idx, regs[nInputs + nSteps - 1]);
                JvmCpuTensorBackend.incrementCoords(coords, shape);
            }
        }
        return reusedTarget != null
                ? reusedTarget
                : new Tensor(outStore, 0L, shape, Tensor.contiguousStrides(shape), true, false);
    }

    /**
     * Fast path for 2-D batched RMSNorm fused broadcast: {@code (xMat[R, C] * inv[1, C]) * w[R, 1]}
     * in exact IEEE-754 {@code float} order ({@code BIP075-D12}, {@code BIP076-D6}).
     */
    private static boolean tryFastBroadcast2DNormFloat(
            DType dtype,
            String[] ops,
            int[] leftRefs,
            int[] rightRefs,
            boolean[] isUnary,
            Object[] inputs,
            int[] shape,
            TensorStorage outStore) {
        if (dtype != DType.FLOAT
                || shape.length != 2
                || ops.length != 2
                || inputs.length != 3
                || isUnary[0]
                || isUnary[1]
                || !"MUL".equals(ops[0])
                || !"MUL".equals(ops[1])
                || leftRefs[0] != 0
                || rightRefs[0] != 1
                || leftRefs[1] != 3
                || rightRefs[1] != 2
                || !(inputs[0] instanceof Tensor t0)
                || !(inputs[1] instanceof Tensor t1)
                || !(inputs[2] instanceof Tensor t2)) {
            return false;
        }
        int rows = shape[0];
        int cols = shape[1];
        if (!t0.isContiguous()
                || !t1.isContiguous()
                || !t2.isContiguous()
                || !t0.storage().isMutableDenseArray()
                || !t1.storage().isMutableDenseArray()
                || !t2.storage().isMutableDenseArray()
                || t0.offset() != 0L
                || t1.offset() != 0L
                || t2.offset() != 0L) {
            return false;
        }
        int[] s0 = t0.shapeInternal();
        int[] s1 = t1.shapeInternal();
        int[] s2 = t2.shapeInternal();
        if (s0.length != 2
                || s0[0] != rows
                || s0[1] != cols
                || s1.length != 2
                || s1[0] != 1
                || s1[1] != cols
                || s2.length != 2
                || s2[0] != rows
                || s2[1] != 1) {
            return false;
        }
        CpuFloatKernels.runBroadcast2DNormFloat(
                t0.storage().floatArray(),
                t1.storage().floatArray(),
                t2.storage().floatArray(),
                outStore.floatArray(),
                rows,
                cols);
        return true;
    }

    private static double evalGeneralUnary(DType dt, String op, double v) {
        if (dt == DType.FLOAT && ("SIGMOID".equals(op) || "SILU".equals(op) || "GELU".equals(op))) {
            return CpuFloatKernels.evalFloatUnaryOp(op, (float) v);
        }
        double r =
                switch (op) {
                    case "NEG" -> -v;
                    case "ABS" -> Math.abs(v);
                    case "EXP" -> Math.exp(v);
                    case "LOG" -> Math.log(v);
                    case "SQRT" -> Math.sqrt(v);
                    case "RSQRT" -> 1.0 / Math.sqrt(v);
                    case "SIN" -> Math.sin(v);
                    case "COS" -> Math.cos(v);
                    case "TANH" -> Math.tanh(v);
                    case "SIGMOID" -> 1.0 / (1.0 + Math.exp(-v));
                    case "SILU" -> v / (1.0 + Math.exp(-v));
                    case "GELU" ->
                            0.5
                                    * v
                                    * (1.0
                                            + Math.tanh(
                                                    Math.sqrt(2.0 / Math.PI)
                                                            * (v + 0.044715 * v * v * v)));
                    default -> throw new TensorShapeException("Unknown fused unary op: " + op);
                };
        return roundToDType(dt, r);
    }

    private static double evalGeneralBinary(DType dt, String op, double a, double b) {
        double r =
                switch (op) {
                    case "ADD" -> a + b;
                    case "SUB" -> a - b;
                    case "MUL" -> a * b;
                    case "DIV" -> a / b;
                    case "MAX" -> Math.max(a, b);
                    case "MIN" -> Math.min(a, b);
                    case "POW" -> Math.pow(a, b);
                    default -> throw new TensorShapeException("Unknown fused binary op: " + op);
                };
        return roundToDType(dt, r);
    }

    private static double roundToDType(DType dt, double v) {
        return switch (dt) {
            case FLOAT16 -> Float16.toFloat(Float16.fromFloatBits((float) v));
            case BFLOAT16 -> BFloat16.toFloat(BFloat16.fromFloatBits((float) v));
            case FLOAT -> (float) v;
            default -> v;
        };
    }

    private static boolean hasNeg(int[] dims) {
        for (int d : dims) {
            if (d < 0) return true;
        }
        return false;
    }
}
