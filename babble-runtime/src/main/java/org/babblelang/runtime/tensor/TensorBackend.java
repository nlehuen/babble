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

    static TensorBackend current() {
        return Holder.INSTANCE;
    }

    final class Holder {
        static final TensorBackend INSTANCE = load();

        private static TensorBackend load() {
            var it = ServiceLoader.load(TensorBackend.class).stream().iterator();
            while (true) {
                try {
                    if (!it.hasNext()) {
                        break;
                    }
                    TensorBackend candidate = it.next().get();
                    if (candidate != null) {
                        return candidate;
                    }
                } catch (ServiceConfigurationError | LinkageError ignored) {
                    // Optional SPI providers that cannot initialize degrade cleanly to
                    // JvmCpuTensorBackend.
                }
            }
            return JvmCpuTensorBackend.INSTANCE;
        }
    }
}
