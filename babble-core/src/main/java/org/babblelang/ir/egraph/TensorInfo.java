package org.babblelang.ir.egraph;

import java.util.List;

/**
 * Immutable tensor metadata carried in {@link ENode#literal()} for {@code TENSOR_*} e-nodes and
 * tensor {@link ENode.Op#OPAQUE} leaves ({@code BIP076-I3}, {@code BIP085-D6}).
 *
 * <p>Carries both shape/operator descriptors and explicit soundness/layout facts ({@code nothrow},
 * {@code nonEmpty}, {@code contiguous}) propagated by {@code HirTensorLifter} so dropping/hoisting
 * rewrite guards and strided-view cost penalties remain self-contained and formally auditable.
 */
public record TensorInfo(
        String dtype,
        List<Integer> dims,
        List<Integer> axes,
        boolean keepDims,
        String accumDtype,
        boolean addsOne,
        boolean hasCustomBroadcast,
        int contractedDim,
        boolean nothrow,
        boolean nonEmpty,
        boolean contiguous,
        Object extra) {
    public TensorInfo {
        dims = dims != null ? List.copyOf(dims) : null;
        axes = axes != null ? List.copyOf(axes) : List.of();
    }

    public static TensorInfo leaf(String dtype, List<Integer> dims) {
        return leaf(dtype, dims, false, false);
    }

    public static TensorInfo leaf(
            String dtype, List<Integer> dims, boolean nothrow, boolean contiguous) {
        return new TensorInfo(
                dtype,
                dims,
                List.of(),
                false,
                null,
                false,
                false,
                -1,
                nothrow,
                isAllPositive(dims),
                contiguous,
                null);
    }

    public static TensorInfo elementwise(
            String dtype, List<Integer> dims, boolean hasCustomBroadcast) {
        return elementwise(dtype, dims, hasCustomBroadcast, false);
    }

    public static TensorInfo elementwise(
            String dtype, List<Integer> dims, boolean hasCustomBroadcast, boolean nothrow) {
        return new TensorInfo(
                dtype,
                dims,
                List.of(),
                false,
                null,
                false,
                hasCustomBroadcast,
                -1,
                nothrow,
                isAllPositive(dims),
                true,
                null);
    }

    public static TensorInfo view(String dtype, List<Integer> dims, List<Integer> axes) {
        return view(dtype, dims, axes, false, false, null);
    }

    public static TensorInfo view(
            String dtype,
            List<Integer> dims,
            List<Integer> axes,
            boolean nothrow,
            boolean contiguous,
            Object extra) {
        return new TensorInfo(
                dtype,
                dims,
                axes,
                false,
                null,
                false,
                false,
                -1,
                nothrow,
                isAllPositive(dims),
                contiguous,
                extra);
    }

    public static TensorInfo reduction(
            String dtype, List<Integer> dims, List<Integer> axes, boolean keepDims) {
        return reduction(dtype, dims, axes, keepDims, false);
    }

    public static TensorInfo reduction(
            String dtype,
            List<Integer> dims,
            List<Integer> axes,
            boolean keepDims,
            boolean nothrow) {
        return new TensorInfo(
                dtype,
                dims,
                axes,
                keepDims,
                null,
                false,
                false,
                -1,
                nothrow,
                isAllPositive(dims),
                true,
                null);
    }

    public static TensorInfo matmul(
            String dtype, List<Integer> dims, String accumDtype, int contractedDim) {
        return matmul(dtype, dims, accumDtype, contractedDim, false);
    }

    public static TensorInfo matmul(
            String dtype,
            List<Integer> dims,
            String accumDtype,
            int contractedDim,
            boolean nothrow) {
        return new TensorInfo(
                dtype,
                dims,
                List.of(),
                false,
                accumDtype,
                false,
                false,
                contractedDim,
                nothrow,
                isAllPositive(dims),
                true,
                null);
    }

    public static TensorInfo norm(
            String dtype,
            List<Integer> dims,
            List<Integer> axes,
            boolean keepDims,
            boolean addsOne) {
        return new TensorInfo(
                dtype,
                dims,
                axes,
                keepDims,
                null,
                addsOne,
                false,
                -1,
                false,
                isAllPositive(dims),
                true,
                null);
    }

    public static TensorInfo layerNorm(
            String dtype, List<Integer> dims, List<Integer> axes, boolean divMode) {
        return new TensorInfo(
                dtype,
                dims,
                axes,
                true,
                divMode ? "div" : null,
                false,
                false,
                -1,
                false,
                isAllPositive(dims),
                true,
                null);
    }

    public static TensorInfo softmax(
            String dtype, List<Integer> dims, List<Integer> axes, boolean keepDims) {
        return new TensorInfo(
                dtype,
                dims,
                axes,
                keepDims,
                null,
                false,
                false,
                -1,
                false,
                isAllPositive(dims),
                true,
                null);
    }

    public static TensorInfo factory(
            String dtype, List<Integer> dims, boolean nothrow, Object extra) {
        return new TensorInfo(
                dtype,
                dims,
                List.of(),
                false,
                null,
                false,
                false,
                -1,
                nothrow,
                isAllPositive(dims),
                true,
                extra);
    }

    public TensorInfo withFacts(boolean nothrow, boolean nonEmpty, boolean contiguous) {
        return new TensorInfo(
                dtype,
                dims,
                axes,
                keepDims,
                accumDtype,
                addsOne,
                hasCustomBroadcast,
                contractedDim,
                nothrow,
                nonEmpty,
                contiguous,
                extra);
    }

    public TensorInfo withContiguous(boolean contiguous) {
        return this.contiguous == contiguous ? this : withFacts(nothrow, nonEmpty, contiguous);
    }

    public TensorInfo withDims(List<Integer> newDims) {
        return new TensorInfo(
                dtype,
                newDims,
                axes,
                keepDims,
                accumDtype,
                addsOne,
                hasCustomBroadcast,
                contractedDim,
                nothrow,
                isAllPositive(newDims),
                contiguous,
                extra);
    }

    public TensorInfo withExtra(Object newExtra) {
        return new TensorInfo(
                dtype,
                dims,
                axes,
                keepDims,
                accumDtype,
                addsOne,
                hasCustomBroadcast,
                contractedDim,
                nothrow,
                nonEmpty,
                contiguous,
                newExtra);
    }

    public int rank() {
        return dims != null ? dims.size() : -1;
    }

    private static boolean isAllPositive(List<Integer> dims) {
        if (dims == null || dims.isEmpty()) {
            return false;
        }
        for (int d : dims) {
            if (d <= 0) {
                return false;
            }
        }
        return true;
    }
}
