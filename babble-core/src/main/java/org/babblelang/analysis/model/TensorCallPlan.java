package org.babblelang.analysis.model;

import java.util.Arrays;

/**
 * AST-free compile-time execution plan for a Babble tensor factory, view, operator, reduction, or
 * contraction ({@code BIP033-I3}–{@code P5}).
 *
 * <p>All string axis labels (e.g. {@code "seqK"}) and labeled-subset broadcast alignments are
 * resolved once during type checking into integer indices and axis maps so runtime execution
 * carries zero string-label overhead on JVM and WebAssembly.
 */
public record TensorCallPlan(
        OpKind kind,
        String opDetail,
        String dtypeName,
        String accumDtypeName,
        TensorShape targetShape,
        int[] resolvedAxes,
        int[] leftBroadcastMap,
        int[] rightBroadcastMap,
        boolean keepDims,
        boolean isView,
        boolean requiresUniqueArg0,
        boolean scalarOnLeft,
        boolean scalarOnRight,
        boolean nestedOf) {

    public enum OpKind {
        // Factories
        FACTORY_ZEROS,
        FACTORY_ONES,
        FACTORY_EYE,
        FACTORY_FULL,
        FACTORY_OF,
        FACTORY_ARANGE,
        FACTORY_RAND,
        FACTORY_FROM_ARRAY,
        FACTORY_FROM_UNIQUE,
        FACTORY_FROM_MMAP,
        FACTORY_BUILDER,
        FACTORY_CONCAT,
        FACTORY_STACK,
        FACTORY_WHERE,
        FACTORY_EINSUM,
        // Metadata
        META_RANK,
        META_SIZE,
        META_SHAPE,
        META_DIM,
        META_DTYPE,
        META_IS_CONTIGUOUS,
        // Views (demote const unique -> const shared)
        VIEW_RELABEL,
        VIEW_RESHAPE,
        VIEW_FLATTEN,
        VIEW_TRANSPOSE,
        VIEW_PERMUTE,
        VIEW_UNSQUEEZE,
        VIEW_SQUEEZE,
        VIEW_BROADCAST,
        VIEW_SLICE,
        VIEW_SLICE_MULTI,
        VIEW_SLICE_AXIS,
        VIEW_SELECT,
        VIEW_INDEX,
        VIEW_UNFOLD,
        // Element readout & updates
        OP_AT,
        OP_GET,
        OP_ITEM,
        OP_CONTIGUOUS,
        OP_AS_SLICE,
        OP_TO_ARRAY,
        OP_TO_LIST,
        OP_COPY_TO,
        OP_COPY_TO_SLICE,
        OP_REPEAT_INTERLEAVE,
        OP_SLICE_UPDATE,
        OP_WITH_DIMS,
        // Math & comparisons
        OP_UNARY,
        OP_SIGN,
        OP_BINARY,
        OP_CLAMP,
        OP_CAST,
        // Reductions & selection
        OP_REDUCE,
        OP_TOPK,
        OP_GATHER,
        OP_SCATTER_ADD,
        OP_VIEW_BACKWARD,
        OP_TAKE_ALONG,
        OP_PUT_ALONG,
        OP_RESHAPE_LIKE,
        OP_SUM_TO,
        OP_ZERO_TANGENT,
        // Contractions & fused normalization/softmax (BIP076-I3)
        OP_MATMUL,
        OP_MATMUL_ACCUM,
        OP_MATMUL_INDEXED,
        OP_MATMUL_MULTI,
        OP_MATMUL_MULTI_GET,
        OP_DOT,
        OP_DOT_SCALAR,
        OP_RMS_NORM,
        OP_RMS_NORM_DIV,
        OP_LAYER_NORM,
        OP_SOFTMAX,
        // Fused residual+norm, transposed/epilogue matmul & log-softmax kernels (BIP085-D2/D5)
        OP_ADD_RMS_NORM,
        OP_ADD_RMS_NORM_DIV,
        OP_ADD_RMS_NORM_PAIR,
        OP_ADD_RMS_NORM_DIV_PAIR,
        OP_ADD_LAYER_NORM,
        OP_ADD_LAYER_NORM_PAIR,
        OP_TENSOR_PAIR_GET,
        OP_MATMUL_NT,
        OP_MATMUL_TN,
        OP_MATMUL_BIAS,
        OP_MATMUL_SCALE,
        OP_LOG_SOFTMAX,
        OP_FLASH_ATTENTION,
        // Internal LICM contiguous tensor hoist ops (BIP076-I4)
        OP_HOIST_CONTIG_FLOAT,
        OP_GET_HOISTED_FLOAT,
        // Builder methods
        BUILDER_SET,
        BUILDER_FILL,
        BUILDER_BUILD,
        BUILDER_SHAPE
    }

    public TensorCallPlan {
        resolvedAxes = resolvedAxes != null ? resolvedAxes.clone() : null;
        leftBroadcastMap = leftBroadcastMap != null ? leftBroadcastMap.clone() : null;
        rightBroadcastMap = rightBroadcastMap != null ? rightBroadcastMap.clone() : null;
    }

    /** The name of the operation as a method, such as {@code toArray} for {@code OP_TO_ARRAY}. */
    public String methodName() {
        String[] words = kind.name().toLowerCase(java.util.Locale.ROOT).split("_");
        StringBuilder name = new StringBuilder(words[1]);
        for (int i = 2; i < words.length; i++) {
            name.append(Character.toUpperCase(words[i].charAt(0)))
                    .append(words[i], 1, words[i].length());
        }
        return name.toString();
    }

    public static TensorCallPlan simple(OpKind kind, String dtypeName, boolean isView) {
        return new TensorCallPlan(
                kind, null, dtypeName, null, null, null, null, null, false, isView, false, false,
                false, false);
    }

    public static TensorCallPlan factory(OpKind kind, String dtypeName, TensorShape shape) {
        return new TensorCallPlan(
                kind,
                null,
                dtypeName,
                null,
                shape,
                null,
                null,
                null,
                false,
                false,
                kind == OpKind.FACTORY_FROM_UNIQUE,
                false,
                false,
                false);
    }

    public boolean producesUnique() {
        return !isView
                && switch (kind) {
                    case META_RANK,
                            META_SIZE,
                            META_DIM,
                            META_DTYPE,
                            META_IS_CONTIGUOUS,
                            OP_AT,
                            OP_GET,
                            OP_ITEM,
                            OP_AS_SLICE,
                            OP_COPY_TO,
                            OP_COPY_TO_SLICE,
                            OP_DOT_SCALAR,
                            OP_MATMUL_MULTI,
                            OP_ADD_RMS_NORM_PAIR,
                            OP_ADD_RMS_NORM_DIV_PAIR,
                            OP_ADD_LAYER_NORM_PAIR,
                            OP_HOIST_CONTIG_FLOAT,
                            OP_GET_HOISTED_FLOAT,
                            OP_WITH_DIMS,
                            BUILDER_SET,
                            BUILDER_FILL ->
                            false;
                    default -> true;
                };
    }

    public static boolean hasDetailFlag(String opDetail, String flag) {
        if (opDetail == null || opDetail.isEmpty()) {
            return false;
        }
        if (opDetail.equals(flag)) {
            return true;
        }
        int start = 0;
        int len = opDetail.length();
        while (start < len) {
            int comma = opDetail.indexOf(',', start);
            int end = comma < 0 ? len : comma;
            if (end - start == flag.length()
                    && opDetail.regionMatches(start, flag, 0, end - start)) {
                return true;
            }
            if (comma < 0) {
                break;
            }
            start = comma + 1;
        }
        return false;
    }

    public static String withDetailFlag(String opDetail, String flag) {
        if (opDetail == null || opDetail.isEmpty()) {
            return flag;
        }
        if (hasDetailFlag(opDetail, flag)) {
            return opDetail;
        }
        return opDetail + "," + flag;
    }

    @Override
    public String toString() {
        return "TensorCallPlan("
                + kind
                + (opDetail != null ? ":" + opDetail : "")
                + (dtypeName != null ? "," + dtypeName : "")
                + (resolvedAxes != null ? ",axes=" + Arrays.toString(resolvedAxes) : "")
                + ")";
    }
}
