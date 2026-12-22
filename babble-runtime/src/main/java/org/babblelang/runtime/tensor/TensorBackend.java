package org.babblelang.runtime.tensor;

import java.util.List;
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
     * Optional accelerated execution hook for contiguous {@code float32} fused elementwise kernels
     * emitted by {@code TensorOptPass} ({@code BIP075-D12}). Return {@code null} to fall back to
     * {@link TensorRuntimeBridge}'s baseline implementation.
     */
    default Tensor evalFusedFloat(
            String[] ops,
            int[] leftRefs,
            int[] rightRefs,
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

    /**
     * Optional accelerated paged Grouped-Query Attention kernel ({@code BIP075-D12}). Returns a
     * freshly allocated {@code float[batch * nHeads * hDim]} (or {@code float[nHeads * hDim *
     * batch]} in {@code [D, B]} layout when {@code outRowMajorDB} is {@code true}), or {@code null}
     * to fall back to the caller's portable Babble loop.
     */
    default float[] pagedGqa(
            float[] qAll,
            List<?> kPages,
            List<?> vPages,
            List<?> kTails,
            List<?> vTails,
            int count,
            int pageSize,
            int startPos,
            int batch,
            int nHeads,
            int nKv,
            int hDim,
            int slidingWindow,
            float scale,
            boolean outRowMajorDB) {
        return null;
    }

    static Tensor[] matmul2(Tensor w1, Tensor w2, Tensor x) {
        return current().matmulMulti(new Tensor[] {w1, w2}, x, null);
    }

    static Tensor[] matmul3(Tensor w1, Tensor w2, Tensor w3, Tensor x) {
        return current().matmulMulti(new Tensor[] {w1, w2, w3}, x, null);
    }

    static Tensor tryPagedGqa(
            float[] qAll,
            List<?> kPages,
            List<?> vPages,
            List<?> kTails,
            List<?> vTails,
            int count,
            int pageSize,
            int startPos,
            int batch,
            int nHeads,
            int nKv,
            int hDim,
            int slidingWindow,
            float scale,
            boolean outRowMajorDB) {
        float[] out =
                current()
                        .pagedGqa(
                                qAll,
                                kPages,
                                vPages,
                                kTails,
                                vTails,
                                count,
                                pageSize,
                                startPos,
                                batch,
                                nHeads,
                                nKv,
                                hDim,
                                slidingWindow,
                                scale,
                                outRowMajorDB);
        if (out == null) {
            return null;
        }
        int dModel = nHeads * hDim;
        int[] shape =
                batch == 1
                        ? new int[] {dModel}
                        : (outRowMajorDB ? new int[] {dModel, batch} : new int[] {batch, dModel});
        return Tensor.fromUnique(DType.FLOAT, out, shape);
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
                    // Optional accelerated SPI providers (e.g., jdk.incubator.vector) degrade
                    // cleanly to JvmCpuTensorBackend when their JDK module is not enabled.
                }
            }
            return JvmCpuTensorBackend.INSTANCE;
        }
    }
}
