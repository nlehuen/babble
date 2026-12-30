package org.babblelang.runtime.tensor;

import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;

/**
 * Pluggable internal execution backend SPI for {@link Tensor} operations ({@code BIP033-D11}).
 * Discovered via {@link ServiceLoader} or defaults to {@link JvmCpuTensorBackend}.
 *
 * <p>Includes an optional compiled-region hook ({@link #supportsRegions}) so future graph
 * accelerators (e.g., StableHLO / XLA via PJRT) can compile connected pure tensor subgraphs with
 * static {@code unique} buffer donation without op-by-op dispatch overhead.
 */
public interface TensorBackend {
    enum BinaryOp {
        ADD,
        SUB,
        MUL,
        DIV,
        EQ,
        NE,
        LT,
        LE,
        GT,
        GE,
        MAX,
        MIN,
        POW
    }

    enum UnaryOp {
        NEG,
        EXP,
        LOG,
        SQRT,
        RSQRT,
        ABS,
        SIN,
        COS,
        TANH,
        GELU,
        SIGMOID,
        SILU
    }

    enum ReduceOp {
        SUM,
        MEAN,
        MAX,
        MIN,
        PROD,
        ARGMAX
    }

    Tensor elementwiseBinary(BinaryOp op, Tensor a, Tensor b, boolean reuseFirstUnique);

    Tensor elementwiseBinaryScalar(
            BinaryOp op, Tensor a, double scalar, boolean scalarOnLeft, boolean reuseFirstUnique);

    Tensor elementwiseUnary(UnaryOp op, Tensor x, boolean reuseFirstUnique);

    Tensor clamp(Tensor x, double lo, double hi, boolean reuseFirstUnique);

    Tensor cast(Tensor x, DType target);

    Tensor reduce(ReduceOp op, Tensor x, int[] axes, boolean keepDims);

    Tensor[] topk(Tensor x, int axis, int k);

    Tensor matmul(Tensor a, Tensor b, DType accumDType);

    /**
     * Optional fused multi-output linear projection ({@code [weights[0] @ x, weights[1] @ x, ...]})
     * sharing input {@code x} across a single parallel dispatch barrier ({@code BIP075-D10}).
     */
    default Tensor[] matmulMulti(Tensor[] weights, Tensor x, DType accumDType) {
        Tensor[] outs = new Tensor[weights.length];
        for (int i = 0; i < weights.length; i++) {
            outs[i] = matmul(weights[i], x, accumDType);
        }
        return outs;
    }

    /**
     * Fused sibling multi-output matrix multiplication with optional per-output bias epilogues
     * ({@code w_i @ x + b_i} where {@code biases[i]} may be {@code null}).
     */
    default Tensor[] matmulMulti(Tensor[] weights, Tensor x, Tensor[] biases, DType accumDType) {
        Tensor[] outs = matmulMulti(weights, x, accumDType);
        if (biases != null) {
            for (int i = 0; i < outs.length; i++) {
                if (biases[i] != null) {
                    outs[i] = elementwiseBinary(BinaryOp.ADD, outs[i], biases[i], true);
                }
            }
        }
        return outs;
    }

    /**
     * Indexed expert / grouped contraction {@code W.matmulIndexed(ids, x)} over a rank-3 weight
     * bank {@code W: (E, M, K)} ({@code BIP090-I3}).
     */
    default Tensor matmulIndexed(Tensor weights3D, Tensor ids, Tensor x, DType accumDType) {
        return CpuIndexedMatmulKernels.matmulIndexed(weights3D, ids, x, accumDType);
    }

    /**
     * Optional accelerated execution hook for contiguous {@code float32} fused elementwise kernels
     * emitted by {@code TensorOptPass} ({@code BIP075-D12}). Return {@code null} to fall back to
     * {@link TensorRuntimeBridge}'s baseline implementation.
     */
    default Tensor evalFusedFloat(
            String[] ops,
            int[] leftRefs,
            int[] rightRefs,
            int[] thirdRefs,
            boolean[] isUnary,
            float[][] inArrs,
            float[] scalarInputs,
            boolean[] isScalarInput,
            TensorStorage outStore,
            Tensor reusedTarget,
            int[] shape,
            int len) {
        return null;
    }

    Tensor einsum(String spec, Tensor... inputs);

    Tensor gather(Tensor table, int axis, Tensor indices);

    Tensor where(Tensor cond, Tensor x, Tensor y);

    Tensor sliceUpdate(Tensor target, int axis, int start, Tensor value, boolean reuseFirstUnique);

    default Tensor sign(Tensor x, boolean reuseFirstUnique) {
        return TensorScatterKernels.sign(x, reuseFirstUnique);
    }

    default Tensor scatterAdd(
            Tensor dst, int axis, Tensor indices, Tensor src, boolean reuseFirstUnique) {
        return TensorScatterKernels.scatterAdd(dst, axis, indices, src, reuseFirstUnique);
    }

    /** Materializes a strided or quantized tensor into a contiguous dense tensor. */
    default Tensor contiguous(Tensor x) {
        return x.copyContiguousCpu();
    }

    /** Optional device-resident zero-initialized allocation hook (returns {@code null} for CPU). */
    default Tensor zeros(DType dtype, int[] dims) {
        return null;
    }

    /**
     * Optional device-resident concatenation hook along normalized {@code axis} (returns {@code
     * null} for CPU fallback).
     */
    default Tensor concat(DType dtype, int axis, int[] outShape, Tensor[] tensors) {
        return null;
    }

    default Tensor rmsNorm(
            Tensor x,
            Tensor weight,
            double eps,
            int[] axes,
            boolean keepDims,
            boolean addsOne,
            boolean divMode) {
        return CpuFloatKernels.rmsNorm(x, weight, eps, axes, keepDims, addsOne, divMode);
    }

    default Tensor layerNorm(
            Tensor x,
            Tensor weight,
            Tensor bias,
            double eps,
            int[] axes,
            boolean keepDims,
            boolean divMode) {
        return CpuFloatKernels.layerNorm(x, weight, bias, eps, axes, keepDims, divMode);
    }

    default Tensor softmax(Tensor x, int[] axes, boolean keepDims) {
        return CpuFloatKernels.softmax(x, axes, keepDims);
    }

    default Tensor logSoftmax(Tensor x, int[] axes, boolean keepDims, boolean logOfSoftmaxMode) {
        return CpuFusedTensorKernels.logSoftmax(x, axes, keepDims, logOfSoftmaxMode);
    }

    default Tensor addRmsNorm(
            Tensor x,
            Tensor r,
            Tensor weight,
            double eps,
            int[] axes,
            boolean keepDims,
            boolean addsOne,
            boolean divMode,
            boolean reuseX) {
        return CpuFusedTensorKernels.addRmsNorm(
                x, r, weight, eps, axes, keepDims, addsOne, divMode, reuseX);
    }

    default Tensor[] addRmsNormPair(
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
        return CpuFusedTensorKernels.addRmsNormPair(
                x, r, weight, eps, axes, keepDims, addsOne, divMode, reuseX, reuseR);
    }

    default Tensor addLayerNorm(
            Tensor x,
            Tensor r,
            Tensor weight,
            Tensor bias,
            double eps,
            int[] axes,
            boolean keepDims,
            boolean divMode,
            boolean reuseX) {
        return CpuFusedTensorKernels.addLayerNorm(
                x, r, weight, bias, eps, axes, keepDims, divMode, reuseX);
    }

    default Tensor[] addLayerNormPair(
            Tensor x,
            Tensor r,
            Tensor weight,
            Tensor bias,
            double eps,
            int[] axes,
            boolean keepDims,
            boolean divMode,
            boolean reuseX) {
        return CpuFusedTensorKernels.addLayerNormPair(
                x, r, weight, bias, eps, axes, keepDims, divMode, reuseX);
    }

    default Tensor matmulNT(Tensor a, Tensor b, String accumDtype) {
        return CpuFusedTensorKernels.matmulNT(a, b, accumDtype);
    }

    default Tensor matmulTN(Tensor a, Tensor b, String accumDtype) {
        return CpuFusedTensorKernels.matmulTN(a, b, accumDtype);
    }

    default Tensor matmulBias(Tensor a, Tensor b, Tensor bias, String accumDtype) {
        return CpuFusedTensorKernels.matmulBias(a, b, bias, accumDtype);
    }

    default Tensor matmulScale(Tensor a, Tensor b, Object scalar, String accumDtype) {
        return CpuFusedTensorKernels.matmulScale(a, b, scalar, accumDtype);
    }

    /**
     * Fused Scaled Dot-Product / Grouped-Query Attention {@code softmax((Q @ K^T) * scale + mask) @
     * V} ({@code BIP092-D13}, {@code BIP092-I6}).
     */
    default Tensor flashAttention(
            Tensor q, Tensor k, Tensor v, Tensor mask, Object scale, int scaleMode) {
        return CpuFusedTensorKernels.flashAttention(q, k, v, mask, scale, scaleMode);
    }

    /**
     * Optional GPU/accelerator fused DAG execution hook invoked before host {@code float[]}
     * materialization ({@code BIP092-D2}, {@code BIP092-I5}). Return {@code null} to fall back to
     * CPU evaluation.
     */
    default Tensor evalFusedKernel(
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
        return null;
    }

    /**
     * Sets the maximum number of transformer weight layers pinned in GPU VRAM ({@code < 0} = all).
     */
    default void setGpuLayers(int layers) {}

    /** Optional whole-region compilation capability (false on default CPU baseline). */
    default boolean supportsRegions() {
        return false;
    }

    default Object compileRegion(byte[] irPayload, long uniqueDonationMask) {
        throw new UnsupportedOperationException("Region compilation not supported by " + name());
    }

    default Tensor[] executeRegion(Object compiledRegion, Tensor[] inputs) {
        throw new UnsupportedOperationException("Region execution not supported by " + name());
    }

    default String name() {
        return getClass().getSimpleName();
    }

    /**
     * Provider selection priority ({@code BIP092-D1}): {@code 0} for baseline Java CPU, {@code > 0}
     * for accelerated native CPU providers, and {@code >= 100} for GPU providers.
     */
    default int priority() {
        return isGpuBackend() ? 100 : 10;
    }

    /** Whether this backend dispatches tensor operations to a compute GPU ({@code BIP092-D1}). */
    default boolean isGpuBackend() {
        return false;
    }

    /** Whether a usable compute GPU device is currently active ({@code std/gpu.isAvailable}). */
    default boolean isGpuAvailable() {
        return false;
    }

    /** Active GPU adapter/device name, or {@code ""} when running on CPU ({@code std/gpu}). */
    default String gpuDeviceName() {
        return "";
    }

    /** Maximum single GPU storage buffer size in bytes, or {@code 0L} on CPU ({@code std/gpu}). */
    default long gpuMaxBufferSize() {
        return 0L;
    }

    /** Current bytes allocated/pooled in GPU VRAM, or {@code 0L} on CPU ({@code std/gpu}). */
    default long gpuVramUsedBytes() {
        return 0L;
    }

    /** Flushes and waits for all pending GPU command buffers to complete ({@code std/gpu.sync}). */
    default void gpuSync() {}

    /** Updates the advisory VRAM pool/weight-cache budget in bytes ({@code std/gpu}). */
    default void setGpuVramBudgetBytes(long bytes) {}

    /**
     * Enters a {@code literally (...)} forced-CPU bit-exact evaluation scope ({@code BIP092-D8}).
     */
    static void enterForceCpu() {
        Holder.FORCE_CPU_DEPTH.set(Holder.FORCE_CPU_DEPTH.get() + 1);
    }

    /**
     * Leaves a {@code literally (...)} forced-CPU bit-exact evaluation scope ({@code BIP092-D8}).
     */
    static void leaveForceCpu() {
        int next = Holder.FORCE_CPU_DEPTH.get() - 1;
        if (next <= 0) {
            Holder.FORCE_CPU_DEPTH.remove();
        } else {
            Holder.FORCE_CPU_DEPTH.set(next);
        }
    }

    /** Whether the current thread is inside a {@code literally (...)} forced-CPU scope. */
    static boolean isForceCpuActive() {
        return Holder.FORCE_CPU_DEPTH.get() > 0;
    }

    /** Best available non-GPU CPU backend (e.g. {@code LlmTensorBackend} or {@code JvmCpu}). */
    static TensorBackend cpuFallback() {
        return Holder.CPU_FALLBACK;
    }

    static TensorBackend current() {
        return Holder.FORCE_CPU_DEPTH.get() > 0 ? Holder.CPU_FALLBACK : Holder.INSTANCE;
    }

    // --- Static facade methods bound by std/gpu.jvm.ba (BIP092-D10) ---

    static boolean gpuAvailable() {
        return current().isGpuAvailable();
    }

    static String deviceName() {
        String name = current().gpuDeviceName();
        return name != null ? name : "";
    }

    static long maxBufferSize() {
        return current().gpuMaxBufferSize();
    }

    static long vramUsedBytes() {
        return current().gpuVramUsedBytes();
    }

    static void sync() {
        Holder.INSTANCE.gpuSync();
    }

    static void setVramBudgetBytes(long bytes) {
        Holder.INSTANCE.setGpuVramBudgetBytes(bytes);
    }

    static void setMaxGpuLayers(int layers) {
        Holder.INSTANCE.setGpuLayers(layers);
    }

    final class Holder {
        static final ThreadLocal<Integer> FORCE_CPU_DEPTH = ThreadLocal.withInitial(() -> 0);
        static final TensorBackend CPU_FALLBACK;
        static final TensorBackend INSTANCE;

        static {
            TensorBackend bestCpu = JvmCpuTensorBackend.INSTANCE;
            TensorBackend bestGpu = null;
            var it = ServiceLoader.load(TensorBackend.class).stream().iterator();
            while (true) {
                try {
                    if (!it.hasNext()) {
                        break;
                    }
                    TensorBackend candidate = it.next().get();
                    if (candidate == null) {
                        continue;
                    }
                    if (candidate.isGpuBackend()) {
                        if (bestGpu == null || candidate.priority() > bestGpu.priority()) {
                            bestGpu = candidate;
                        }
                    } else if (candidate.priority() > bestCpu.priority()
                            || bestCpu == JvmCpuTensorBackend.INSTANCE) {
                        bestCpu = candidate;
                    }
                } catch (ServiceConfigurationError | LinkageError ignored) {
                    // Optional SPI providers that cannot initialize degrade cleanly to CPU.
                }
            }
            CPU_FALLBACK = bestCpu;
            String mode =
                    System.getProperty("babble.tensor.backend", "")
                            .trim()
                            .toLowerCase(java.util.Locale.ROOT);
            if ("cpu".equals(mode) || "none".equals(mode) || "off".equals(mode)) {
                INSTANCE = bestCpu;
            } else if ("gpu".equals(mode) || "wgpu".equals(mode) || "webgpu".equals(mode)) {
                if (bestGpu == null || !bestGpu.isGpuAvailable()) {
                    throw new IllegalStateException(
                            "Requested -Dbabble.tensor.backend="
                                    + mode
                                    + ", but no usable GPU TensorBackend is available on the"
                                    + " classpath");
                }
                INSTANCE = bestGpu;
            } else {
                INSTANCE = (bestGpu != null && bestGpu.isGpuAvailable()) ? bestGpu : bestCpu;
            }
        }
    }
}
