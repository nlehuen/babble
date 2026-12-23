package org.babblelang.runtime.tensor;

/**
 * Physical backing storage format for {@link TensorStorage} ({@code BIP033-D11}): dense JVM
 * primitive arrays or read-only memory-mapped / GGML-quantized weight tensors.
 */
public enum StorageFormat {
    DENSE_ARRAY(1, 0, -1),
    MMAP_F32(1, 4, 0),
    MMAP_F16(1, 2, 1),
    MMAP_BF16(1, 2, 30),
    Q4_0(32, 18, 2),
    Q8_0(32, 34, 8),
    Q2_K(256, 84, 10),
    Q4_K(256, 144, 12),
    Q5_K(256, 176, 13),
    Q6_K(256, 210, 14),
    MXFP4(32, 17, 39);

    private final int blockElements;
    private final int blockBytes;
    private final int ggmlTypeId;

    StorageFormat(int blockElements, int blockBytes, int ggmlTypeId) {
        this.blockElements = blockElements;
        this.blockBytes = blockBytes;
        this.ggmlTypeId = ggmlTypeId;
    }

    public int blockElements() {
        return blockElements;
    }

    public int blockBytes() {
        return blockBytes;
    }

    public int ggmlTypeId() {
        return ggmlTypeId;
    }

    public boolean isQuantized() {
        return this == Q4_0
                || this == Q8_0
                || this == Q2_K
                || this == Q4_K
                || this == Q5_K
                || this == Q6_K
                || this == MXFP4;
    }

    public boolean isMmap() {
        return this != DENSE_ARRAY;
    }

    public long byteSizeForElements(long elementCount) {
        if (this == DENSE_ARRAY) {
            throw new IllegalStateException("DENSE_ARRAY byte size depends on DType");
        }
        if (elementCount % blockElements != 0L) {
            throw new TensorShapeException(
                    "Element count "
                            + elementCount
                            + " is not divisible by "
                            + name()
                            + " block size "
                            + blockElements);
        }
        return (elementCount / blockElements) * blockBytes;
    }

    public static StorageFormat fromGgmlType(int ggmlType) {
        return switch (ggmlType) {
            case 0 -> MMAP_F32;
            case 1 -> MMAP_F16;
            case 2 -> Q4_0;
            case 8 -> Q8_0;
            case 10 -> Q2_K;
            case 12 -> Q4_K;
            case 13 -> Q5_K;
            case 14 -> Q6_K;
            case 30 -> MMAP_BF16;
            case 39 -> MXFP4;
            default ->
                    throw new TensorShapeException(
                            "Unsupported GGML storage format id: " + ggmlType);
        };
    }

    public static StorageFormat fromName(String name) {
        if (name == null) {
            throw new TensorShapeException("Storage format name cannot be null");
        }
        return switch (name.toUpperCase(java.util.Locale.ROOT)) {
            case "F32", "FLOAT", "FLOAT32", "MMAP_F32" -> MMAP_F32;
            case "F16", "FLOAT16", "MMAP_F16" -> MMAP_F16;
            case "BF16", "BFLOAT16", "MMAP_BF16" -> MMAP_BF16;
            case "Q4_0" -> Q4_0;
            case "Q8_0" -> Q8_0;
            case "Q2_K" -> Q2_K;
            case "Q4_K" -> Q4_K;
            case "Q5_K" -> Q5_K;
            case "Q6_K" -> Q6_K;
            case "MXFP4" -> MXFP4;
            default -> throw new TensorShapeException("Unknown storage format: " + name);
        };
    }
}
