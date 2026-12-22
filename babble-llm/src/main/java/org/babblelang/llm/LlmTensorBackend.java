package org.babblelang.llm;

import java.util.List;
import org.babblelang.runtime.tensor.DType;
import org.babblelang.runtime.tensor.JvmCpuTensorBackend;
import org.babblelang.runtime.tensor.Tensor;
import org.babblelang.runtime.tensor.TensorBackend;
import org.babblelang.runtime.tensor.TensorStorage;

/**
 * Strictly {@code java.base}-only 3-tier {@link TensorBackend} SPI façade ({@code BIP075}):
 *
 * <ol>
 *   <li><b>Tier 1 (Native FFM)</b>: optional {@link NativeQuantKernels} ({@code libbabble_vnni}
 *       with runtime CPUID/HWCAP dispatch to AVX-512 VNNI {@code vpdpbusd}, AVX2+FMA, ARM64 DotProd
 *       {@code sdot}, or C11 scalar) — works even when {@code --add-modules jdk.incubator.vector}
 *       is omitted.
 *   <li><b>Tier 2 (Pure Java SIMD)</b>: optional {@code
 *       org.babblelang.llm.vector.VectorTensorBackend} ({@code jdk.incubator.vector} AVX-512 / AVX2
 *       FP32 + paged GQA + elementwise), loaded reflectively so omitting the incubator module never
 *       causes a {@link LinkageError}.
 *   <li><b>Tier 3 (Pure {@code java.base})</b>: {@link JvmCpuTensorBackend#INSTANCE}, always
 *       available on every JVM and OS/architecture.
 * </ol>
 */
public final class LlmTensorBackend implements TensorBackend {
    private static final String VECTOR_BACKEND_CLASS =
            "org.babblelang.llm.vector.VectorTensorBackend";

    private final NativeQuantKernels nativeKernels;
    private final TensorBackend fallbackDelegate;
    private final boolean hasVectorBackend;

    public LlmTensorBackend() {
        this.nativeKernels = NativeQuantKernels.tryLoad();
        TensorBackend vec = tryLoadVectorBackend();
        this.hasVectorBackend = vec != null;
        this.fallbackDelegate = vec != null ? vec : JvmCpuTensorBackend.INSTANCE;
    }

    private static TensorBackend tryLoadVectorBackend() {
        try {
            Class<?> cls = Class.forName(VECTOR_BACKEND_CLASS);
            return (TensorBackend) cls.getDeclaredConstructor().newInstance();
        } catch (Throwable ignored) {
            return null;
        }
    }

    public boolean hasNativeKernels() {
        return nativeKernels != null;
    }

    public boolean hasVectorBackend() {
        return hasVectorBackend;
    }

    public String nativeIsaName() {
        return nativeKernels != null ? nativeKernels.isaName() : null;
    }

    @Override
    public String name() {
        if (nativeKernels != null && hasVectorBackend) {
            return "LlmTensorBackend (native "
                    + nativeKernels.isaName()
                    + " + "
                    + fallbackDelegate.name()
                    + ")";
        }
        if (nativeKernels != null) {
            return "LlmTensorBackend (native "
                    + nativeKernels.isaName()
                    + ", SpinPool "
                    + SpinPool.INSTANCE.decodeThreads()
                    + "T/"
                    + SpinPool.INSTANCE.prefillThreads()
                    + "T)";
        }
        return "LlmTensorBackend (" + fallbackDelegate.name() + ")";
    }

    @Override
    public Tensor matmul(Tensor a, Tensor b, DType accumDType) {
        if (nativeKernels != null) {
            Tensor fast = nativeKernels.tryMatmul(a, b, accumDType);
            if (fast != null) {
                return fast;
            }
        }
        return fallbackDelegate.matmul(a, b, accumDType);
    }

    @Override
    public Tensor[] matmulMulti(Tensor[] weights, Tensor x, DType accumDType) {
        if (nativeKernels != null) {
            Tensor[] fast = nativeKernels.tryMatmulMulti(weights, x, accumDType);
            if (fast != null) {
                return fast;
            }
        }
        return fallbackDelegate.matmulMulti(weights, x, accumDType);
    }

    @Override
    public Tensor elementwiseBinary(BinaryOp op, Tensor a, Tensor b, boolean reuseFirstUnique) {
        return fallbackDelegate.elementwiseBinary(op, a, b, reuseFirstUnique);
    }

    @Override
    public Tensor elementwiseBinaryScalar(
            BinaryOp op, Tensor a, double scalar, boolean scalarOnLeft, boolean reuseFirstUnique) {
        return fallbackDelegate.elementwiseBinaryScalar(
                op, a, scalar, scalarOnLeft, reuseFirstUnique);
    }

    @Override
    public Tensor elementwiseUnary(UnaryOp op, Tensor a, boolean reuseFirstUnique) {
        return fallbackDelegate.elementwiseUnary(op, a, reuseFirstUnique);
    }

    @Override
    public Tensor clamp(Tensor x, double lo, double hi, boolean reuseFirstUnique) {
        return fallbackDelegate.clamp(x, lo, hi, reuseFirstUnique);
    }

    @Override
    public Tensor cast(Tensor x, DType target) {
        return fallbackDelegate.cast(x, target);
    }

    @Override
    public Tensor reduce(ReduceOp op, Tensor a, int[] axes, boolean keepDims) {
        return fallbackDelegate.reduce(op, a, axes, keepDims);
    }

    @Override
    public Tensor[] topk(Tensor x, int axis, int k) {
        return fallbackDelegate.topk(x, axis, k);
    }

    @Override
    public Tensor evalFusedFloat(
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
        return fallbackDelegate.evalFusedFloat(
                ops,
                leftRefs,
                rightRefs,
                isUnary,
                inArrs,
                scalarInputs,
                isScalarInput,
                outStore,
                reusedTarget,
                shape,
                len);
    }

    @Override
    public float[] pagedGqa(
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
        return fallbackDelegate.pagedGqa(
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
    }

    @Override
    public Tensor einsum(String spec, Tensor... inputs) {
        return fallbackDelegate.einsum(spec, inputs);
    }

    @Override
    public Tensor gather(Tensor table, int axis, Tensor indices) {
        return fallbackDelegate.gather(table, axis, indices);
    }

    @Override
    public Tensor where(Tensor cond, Tensor x, Tensor y) {
        return fallbackDelegate.where(cond, x, y);
    }

    @Override
    public Tensor sliceUpdate(
            Tensor target, int axis, int start, Tensor value, boolean reuseFirstUnique) {
        return fallbackDelegate.sliceUpdate(target, axis, start, value, reuseFirstUnique);
    }
}
