package org.babblelang.llm;

import org.babblelang.runtime.jvm.SpinPool;
import org.babblelang.runtime.tensor.DType;
import org.babblelang.runtime.tensor.JvmCpuTensorBackend;
import org.babblelang.runtime.tensor.Tensor;
import org.babblelang.runtime.tensor.TensorBackend;
import org.babblelang.runtime.tensor.TensorStorage;

/**
 * Strictly {@code java.base}-only 2-tier {@link TensorBackend} SPI façade ({@code BIP075}, {@code
 * BIP076-D8}):
 *
 * <ol>
 *   <li><b>Tier 1 (Native FFM)</b>: optional {@link NativeQuantKernels} ({@code libbabble_vnni}
 *       with runtime CPUID/HWCAP dispatch to AVX-512 VNNI {@code vpdpbusd}, AVX2+FMA, ARM64 DotProd
 *       {@code sdot}, or C11 scalar) for quantized matmul primitives, delegating all non-matmul ops
 *       to {@link JvmCpuTensorBackend#INSTANCE}.
 *   <li><b>Tier 2 (Pure {@code java.base})</b>: {@link JvmCpuTensorBackend#INSTANCE} backed by
 *       parallel C2-auto-vectorizable {@code float[]} kernels over {@link SpinPool}, always
 *       available on every JVM and OS/architecture.
 * </ol>
 */
public final class LlmTensorBackend implements TensorBackend {
    private final NativeQuantKernels nativeKernels;

    public LlmTensorBackend() {
        this.nativeKernels = NativeQuantKernels.tryLoad();
    }

    public boolean hasNativeKernels() {
        return nativeKernels != null;
    }

    public String nativeIsaName() {
        return nativeKernels != null ? nativeKernels.isaName() : null;
    }

    @Override
    public String name() {
        if (nativeKernels != null) {
            return "LlmTensorBackend (native "
                    + nativeKernels.isaName()
                    + ", SpinPool "
                    + SpinPool.INSTANCE.decodeThreads()
                    + "T/"
                    + SpinPool.INSTANCE.prefillThreads()
                    + "T)";
        }
        return "LlmTensorBackend (" + JvmCpuTensorBackend.INSTANCE.name() + ")";
    }

    @Override
    public Tensor matmul(Tensor a, Tensor b, DType accumDType) {
        if (nativeKernels != null) {
            Tensor fast = nativeKernels.tryMatmul(a, b, accumDType);
            if (fast != null) {
                return fast;
            }
        }
        return JvmCpuTensorBackend.INSTANCE.matmul(a, b, accumDType);
    }

    @Override
    public Tensor[] matmulMulti(Tensor[] weights, Tensor x, DType accumDType) {
        return matmulMulti(weights, x, null, accumDType);
    }

    @Override
    public Tensor[] matmulMulti(Tensor[] weights, Tensor x, Tensor[] biases, DType accumDType) {
        if (nativeKernels != null) {
            Tensor[] fast = nativeKernels.tryMatmulMulti(weights, x, biases, accumDType);
            if (fast != null) {
                return fast;
            }
        }
        return JvmCpuTensorBackend.INSTANCE.matmulMulti(weights, x, biases, accumDType);
    }

    @Override
    public Tensor matmulIndexed(Tensor weights3D, Tensor ids, Tensor x, DType accumDType) {
        if (nativeKernels != null) {
            Tensor fast = nativeKernels.tryMatmulIndexed(weights3D, ids, x, accumDType);
            if (fast != null) {
                return fast;
            }
        }
        return JvmCpuTensorBackend.INSTANCE.matmulIndexed(weights3D, ids, x, accumDType);
    }

    @Override
    public Tensor elementwiseBinary(BinaryOp op, Tensor a, Tensor b, boolean reuseFirstUnique) {
        return JvmCpuTensorBackend.INSTANCE.elementwiseBinary(op, a, b, reuseFirstUnique);
    }

    @Override
    public Tensor elementwiseBinaryScalar(
            BinaryOp op, Tensor a, double scalar, boolean scalarOnLeft, boolean reuseFirstUnique) {
        return JvmCpuTensorBackend.INSTANCE.elementwiseBinaryScalar(
                op, a, scalar, scalarOnLeft, reuseFirstUnique);
    }

    @Override
    public Tensor elementwiseUnary(UnaryOp op, Tensor a, boolean reuseFirstUnique) {
        return JvmCpuTensorBackend.INSTANCE.elementwiseUnary(op, a, reuseFirstUnique);
    }

    @Override
    public Tensor clamp(Tensor x, double lo, double hi, boolean reuseFirstUnique) {
        return JvmCpuTensorBackend.INSTANCE.clamp(x, lo, hi, reuseFirstUnique);
    }

    @Override
    public Tensor cast(Tensor x, DType target) {
        return JvmCpuTensorBackend.INSTANCE.cast(x, target);
    }

    @Override
    public Tensor reduce(ReduceOp op, Tensor a, int[] axes, boolean keepDims) {
        return JvmCpuTensorBackend.INSTANCE.reduce(op, a, axes, keepDims);
    }

    @Override
    public Tensor[] topk(Tensor x, int axis, int k) {
        return JvmCpuTensorBackend.INSTANCE.topk(x, axis, k);
    }

    @Override
    public Tensor evalFusedFloat(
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
        return JvmCpuTensorBackend.INSTANCE.evalFusedFloat(
                ops,
                leftRefs,
                rightRefs,
                thirdRefs,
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
    public Tensor einsum(String spec, Tensor... inputs) {
        return JvmCpuTensorBackend.INSTANCE.einsum(spec, inputs);
    }

    @Override
    public Tensor gather(Tensor table, int axis, Tensor indices) {
        return JvmCpuTensorBackend.INSTANCE.gather(table, axis, indices);
    }

    @Override
    public Tensor where(Tensor cond, Tensor x, Tensor y) {
        return JvmCpuTensorBackend.INSTANCE.where(cond, x, y);
    }

    @Override
    public Tensor sliceUpdate(
            Tensor target, int axis, int start, Tensor value, boolean reuseFirstUnique) {
        return JvmCpuTensorBackend.INSTANCE.sliceUpdate(
                target, axis, start, value, reuseFirstUnique);
    }
}
