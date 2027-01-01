package org.babblelang.analysis.model;

/**
 * AST-free lowering plan for multi-dimensional / strided {@code array} and {@code slice} operations
 * and {@code array}/{@code slice -> tensor} zero-copy coercions ({@code BIP108}).
 */
public record SeqCallPlan(
        OpKind kind,
        Type elemType,
        TensorShape targetShape,
        int[] resolvedAxes,
        byte[] selectorKinds,
        boolean view,
        boolean mutatesReceiver,
        boolean requiresMutReceiver,
        boolean nothrow) {

    public static final byte SEL_ALL = 0;
    public static final byte SEL_RANGE = 1;
    public static final byte SEL_INDEX = 2;

    /** What {@link OpKind#RAISE_BOUNDS} says: {@code .at(...)} or {@code .select(...)}. */
    public static final int RAISE_ELEMENT = 0;

    /** What {@link OpKind#RAISE_BOUNDS} says: an index in {@code .slice(...)}. */
    public static final int RAISE_AXIS = 1;

    /** What {@link OpKind#RAISE_BOUNDS} says: a range without its end. */
    public static final int RAISE_RANGE = 2;

    /** What {@link OpKind#RAISE_BOUNDS} says: a range with its end. */
    public static final int RAISE_RANGE_TO = 3;

    public enum OpKind {
        // Factories
        FACTORY_DIMS,
        FACTORY_DIMS_INIT,
        FACTORY_STATIC_SHAPE,
        FACTORY_INIT_FN,
        FACTORY_SHAPED_OF,
        FACTORY_ROWS,

        // Metadata
        META_RANK,
        META_SIZE,
        META_SHAPE,
        META_IS_CONTIGUOUS,
        META_DIM,

        // Element access
        OP_AT,
        OP_SET,

        // Views & slicing
        VIEW_AS_SLICE,
        VIEW_AS_SLICE_MUT,
        VIEW_SLICE,
        VIEW_SLICE_MUT,
        VIEW_SLICE_AXIS,
        VIEW_SLICE_AXIS_MUT,
        VIEW_SELECT,
        VIEW_SELECT_MUT,
        VIEW_TRANSPOSE,
        VIEW_TRANSPOSE_MUT,
        VIEW_PERMUTE,
        VIEW_PERMUTE_MUT,
        VIEW_FLATTEN,
        VIEW_FLATTEN_MUT,
        VIEW_RESHAPE,
        VIEW_RESHAPE_MUT,
        VIEW_SPLIT_AT,
        VIEW_SPLIT_AT_MUT,
        VIEW_CHUNKS,
        VIEW_CHUNKS_MUT,

        // Bulk mutation & materialization
        OP_FILL,
        OP_COPY_OF,
        OP_COPY_TO,
        OP_TO_ARRAY,

        // BLAS-1/2/3 on strided / N-D slices
        BLAS_DOT,
        BLAS_SCALE,
        BLAS_AXPY,
        BLAS_GEMV,
        BLAS_GER,
        BLAS_GEMM,

        // Dynamic dimension unpacking & tensor coercion
        OP_WITH_DIMS,
        COERCE_TO_TENSOR,

        // Only from the optimizer: the fields of an array or slice, and a failed bounds check
        RAW_DATA,
        RAW_OFFSET,
        RAW_STRIDE,
        RAISE_BOUNDS
    }

    public static SeqCallPlan factory(OpKind kind, Type elem, TensorShape shape) {
        boolean nt = kind == OpKind.FACTORY_STATIC_SHAPE || kind == OpKind.FACTORY_SHAPED_OF;
        return new SeqCallPlan(kind, elem, shape, null, null, false, false, false, nt);
    }

    public static SeqCallPlan coerceToTensor(Type elem, TensorShape shape) {
        return new SeqCallPlan(
                OpKind.COERCE_TO_TENSOR, elem, shape, null, null, true, false, false, true);
    }

    public boolean isFactory() {
        return switch (kind) {
            case FACTORY_DIMS,
                    FACTORY_DIMS_INIT,
                    FACTORY_STATIC_SHAPE,
                    FACTORY_INIT_FN,
                    FACTORY_SHAPED_OF,
                    FACTORY_ROWS ->
                    true;
            default -> false;
        };
    }

    public boolean isView() {
        return view;
    }
}
