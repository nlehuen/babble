package org.babblelang.analysis.model;

/**
 * Canonical identifier for every built-in fixed-schema core member operation registered in {@link
 * CoreMemberRegistry} ({@code BIP098-D5}, {@code BIP098-D6}).
 */
public enum CoreOpId {
    // array of T core & bulk operations
    ARRAY_SIZE,
    ARRAY_GET,
    ARRAY_AT,
    ARRAY_SET,
    ARRAY_FILL,
    ARRAY_COPY_OF,
    ARRAY_COPY_TO,
    ARRAY_EQUALS,
    ARRAY_MISMATCH,
    ARRAY_HASH_CODE,
    ARRAY_TO_STRING,

    // array of T -> slice of T creation operations
    ARRAY_AS_SLICE,
    ARRAY_SLICE,
    ARRAY_SLICE_LEN,
    ARRAY_SLICE_MUT,
    ARRAY_SLICE_LEN_MUT,
    ARRAY_SPLIT_AT,
    ARRAY_SPLIT_AT_MUT,
    ARRAY_CHUNKS_MUT,

    // array of byte binary read/write operations
    ARRAY_GET_U8,
    ARRAY_GET_I16_LE,
    ARRAY_GET_I16_BE,
    ARRAY_GET_U16_LE,
    ARRAY_GET_U16_BE,
    ARRAY_GET_I32_LE,
    ARRAY_GET_I32_BE,
    ARRAY_GET_I64_LE,
    ARRAY_GET_I64_BE,
    ARRAY_GET_F32_LE,
    ARRAY_GET_F32_BE,
    ARRAY_GET_F64_LE,
    ARRAY_GET_F64_BE,
    ARRAY_SET_I16_LE,
    ARRAY_SET_I16_BE,
    ARRAY_SET_I32_LE,
    ARRAY_SET_I32_BE,
    ARRAY_SET_I64_LE,
    ARRAY_SET_I64_BE,
    ARRAY_SET_F32_LE,
    ARRAY_SET_F32_BE,
    ARRAY_SET_F64_LE,
    ARRAY_SET_F64_BE,

    // slice of T core & bulk operations
    SLICE_SIZE,
    SLICE_GET,
    SLICE_AT,
    SLICE_SET,
    SLICE_FILL,
    SLICE_COPY_TO,
    SLICE_TO_ARRAY,
    SLICE_EQUALS,
    SLICE_MISMATCH,
    SLICE_HASH_CODE,
    SLICE_TO_STRING,

    // slice of T sub-slicing operations
    SLICE_AS_SLICE,
    SLICE_SUB_SLICE,
    SLICE_SUB_SLICE_LEN,
    SLICE_SUB_SLICE_MUT,
    SLICE_SUB_SLICE_LEN_MUT,
    SLICE_SPLIT_AT,
    SLICE_SPLIT_AT_MUT,
    SLICE_CHUNKS_MUT,

    // slice of (float | double) BLAS operations
    SLICE_DOT,
    SLICE_SCALE,
    SLICE_AXPY,

    // slice of byte binary read/write operations
    SLICE_GET_U8,
    SLICE_GET_I16_LE,
    SLICE_GET_I16_BE,
    SLICE_GET_U16_LE,
    SLICE_GET_U16_BE,
    SLICE_GET_I32_LE,
    SLICE_GET_I32_BE,
    SLICE_GET_I64_LE,
    SLICE_GET_I64_BE,
    SLICE_GET_F32_LE,
    SLICE_GET_F32_BE,
    SLICE_GET_F64_LE,
    SLICE_GET_F64_BE,
    SLICE_SET_I16_LE,
    SLICE_SET_I16_BE,
    SLICE_SET_I32_LE,
    SLICE_SET_I32_BE,
    SLICE_SET_I64_LE,
    SLICE_SET_I64_BE,
    SLICE_SET_F32_LE,
    SLICE_SET_F32_BE,
    SLICE_SET_F64_LE,
    SLICE_SET_F64_BE,

    // range of T operations
    RANGE_START,
    RANGE_END,
    RANGE_INCLUSIVE,
    RANGE_IS_EMPTY,
    RANGE_CONTAINS,
    RANGE_STEP,
    RANGE_REVERSED,
    RANGE_ITERATOR,
    RANGE_EQUALS,
    RANGE_HASH_CODE,
    RANGE_TO_STRING,

    // Synthetic Java collection helper operations
    LIST_COPY,
    SET_COPY,
    SORTED_SET_COPY,
    MAP_COPY,
    SORTED_MAP_COPY,
    LIST_SLICE,
    LIST_AT,
    LIST_REMOVE_AT,
    MAP_GET_OR_BUILD,
    SORTED_MAP_GET_OR_BUILD,
    MAP_GET_OR_FILL,
    SORTED_MAP_GET_OR_FILL,

    // (flagset of E) static factory members
    FLAGSET_EMPTY,
    FLAGSET_ALL,
    FLAGSET_OF,
    FLAGSET_FROM_BITS,
    FLAGSET_FROM_BITS_TRUNCATING,

    // flagset of E instance members
    FLAGSET_BITS,
    FLAGSET_HAS,
    FLAGSET_HAS_ALL,
    FLAGSET_HAS_ANY,
    FLAGSET_WITH,
    FLAGSET_WITHOUT,
    FLAGSET_IS_EMPTY,
    FLAGSET_SIZE,
    FLAGSET_TO_STRING,
    FLAGSET_HASH_CODE,
    FLAGSET_EQUALS,

    // Core scalar static & instance helpers
    SCALAR_WRAP_BYTE,
    SCALAR_WRAP_SHORT,
    SCALAR_WRAP_INT,
    SCALAR_TO_UNSIGNED_INT,
    SCALAR_TO_UNSIGNED_LONG;

    public boolean isCollectionCopy() {
        return this == LIST_COPY
                || this == SET_COPY
                || this == SORTED_SET_COPY
                || this == MAP_COPY
                || this == SORTED_MAP_COPY;
    }

    public boolean isMapLookupHelper() {
        return this == MAP_GET_OR_BUILD
                || this == SORTED_MAP_GET_OR_BUILD
                || this == MAP_GET_OR_FILL
                || this == SORTED_MAP_GET_OR_FILL;
    }
}
