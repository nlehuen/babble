package org.babblelang.runtime.tensor;

import java.util.Objects;
import org.babblelang.runtime.jvm.BFloat16;
import org.babblelang.runtime.jvm.Float16;
import org.babblelang.runtime.jvm.mmap.MappedRegion;

/**
 * Backing storage for a {@link Tensor} ({@code BIP033-D11}): either a dense primitive JVM array
 * ({@code byte[]}, {@code short[]}, {@code int[]}, {@code long[]}, {@code float[]}, {@code
 * double[]}, {@code boolean[]}) or a read-only {@link MappedRegion} slice (dense mmap or GGML
 * quantized blocks).
 *
 * <p>Strictly {@code java.base}-only.
 */
public final class TensorStorage {
    private final DType dtype;
    private final StorageFormat format;
    private volatile Object backingArray;
    private final MappedRegion mapped;
    private final long mappedByteOffset;
    private final long mappedByteLength;
    private final long elementCount;
    private volatile Object backendHandle;

    private TensorStorage(
            DType dtype,
            StorageFormat format,
            Object backingArray,
            MappedRegion mapped,
            long mappedByteOffset,
            long mappedByteLength,
            long elementCount,
            Object backendHandle) {
        this.dtype = Objects.requireNonNull(dtype, "dtype");
        this.format = Objects.requireNonNull(format, "format");
        this.backingArray = backingArray;
        this.mapped = mapped;
        this.mappedByteOffset = mappedByteOffset;
        this.mappedByteLength = mappedByteLength;
        this.elementCount = elementCount;
        this.backendHandle = backendHandle;
    }

    public static TensorStorage allocateDense(DType dtype, int length) {
        if (length < 0) {
            throw new TensorShapeException("Negative tensor element count: " + length);
        }
        Object arr =
                switch (dtype) {
                    case BYTE -> new byte[length];
                    case SHORT, FLOAT16, BFLOAT16 -> new short[length];
                    case INT -> new int[length];
                    case LONG -> new long[length];
                    case FLOAT -> new float[length];
                    case DOUBLE -> new double[length];
                    case BOOL -> new boolean[length];
                };
        return new TensorStorage(dtype, StorageFormat.DENSE_ARRAY, arr, null, 0L, 0L, length, null);
    }

    public static TensorStorage wrapDenseArray(DType dtype, Object array) {
        Objects.requireNonNull(dtype, "dtype");
        Objects.requireNonNull(array, "array");
        int len =
                switch (dtype) {
                    case BYTE -> ((byte[]) array).length;
                    case SHORT, FLOAT16, BFLOAT16 -> ((short[]) array).length;
                    case INT -> ((int[]) array).length;
                    case LONG -> ((long[]) array).length;
                    case FLOAT -> ((float[]) array).length;
                    case DOUBLE -> ((double[]) array).length;
                    case BOOL -> ((boolean[]) array).length;
                };
        return new TensorStorage(dtype, StorageFormat.DENSE_ARRAY, array, null, 0L, 0L, len, null);
    }

    public static TensorStorage wrapMapped(
            DType dtype,
            StorageFormat format,
            MappedRegion region,
            long byteOffset,
            long elementCount) {
        Objects.requireNonNull(dtype, "dtype");
        Objects.requireNonNull(format, "format");
        Objects.requireNonNull(region, "region");
        if (!format.isMmap()) {
            throw new TensorShapeException("Expected an mmap StorageFormat, got " + format);
        }
        long byteLen = format.byteSizeForElements(elementCount);
        if (byteOffset < 0 || byteOffset + byteLen > region.size()) {
            throw new TensorShapeException(
                    "Mapped tensor range ["
                            + byteOffset
                            + ", +"
                            + byteLen
                            + ") exceeds region size "
                            + region.size());
        }
        return new TensorStorage(
                dtype, format, null, region, byteOffset, byteLen, elementCount, null);
    }

    /** Wraps a device-resident {@link GpuBufferHandle} with lazy host array materialization. */
    public static TensorStorage wrapGpuBuffer(
            DType dtype, long elementCount, GpuBufferHandle handle) {
        Objects.requireNonNull(dtype, "dtype");
        Objects.requireNonNull(handle, "handle");
        if (elementCount < 0 || elementCount > Integer.MAX_VALUE) {
            throw new TensorShapeException("Invalid GPU tensor element count: " + elementCount);
        }
        return new TensorStorage(
                dtype, StorageFormat.DENSE_ARRAY, null, null, 0L, 0L, elementCount, handle);
    }

    public DType dtype() {
        return dtype;
    }

    public StorageFormat format() {
        return format;
    }

    public boolean isMutableDenseArray() {
        return format == StorageFormat.DENSE_ARRAY;
    }

    public boolean hasHostArray() {
        return backingArray != null;
    }

    public boolean hasGpuHandle() {
        return backendHandle instanceof GpuBufferHandle h && h.isLive();
    }

    public GpuBufferHandle gpuHandle() {
        return backendHandle instanceof GpuBufferHandle h ? h : null;
    }

    /**
     * Atomically attaches {@code candidate} to this storage when no live GPU handle is attached
     * yet, returning the winning live {@link GpuBufferHandle}.
     */
    public GpuBufferHandle cacheOrGetGpuHandle(GpuBufferHandle candidate) {
        Objects.requireNonNull(candidate, "candidate");
        synchronized (this) {
            if (this.backendHandle instanceof GpuBufferHandle existing && existing.isLive()) {
                return existing;
            }
            this.backendHandle = candidate;
            return candidate;
        }
    }

    /** Invalidates any cached host array mirror after an in-place {@code const unique} GPU op. */
    public void invalidateHostArrayForGpuWrite() {
        if (!(backendHandle instanceof GpuBufferHandle)) {
            throw new IllegalStateException("Expected GPU-backed TensorStorage");
        }
        this.backingArray = null;
    }

    private Object ensureHostArray() {
        Object arr = backingArray;
        if (arr != null) {
            return arr;
        }
        if (backendHandle instanceof GpuBufferHandle h) {
            synchronized (this) {
                arr = backingArray;
                if (arr == null) {
                    arr = h.materializeHostArray(dtype, (int) elementCount);
                    backingArray = Objects.requireNonNull(arr, "materialized host array");
                }
                return arr;
            }
        }
        return null;
    }

    public Object backingArray() {
        return ensureHostArray();
    }

    public MappedRegion mapped() {
        return mapped;
    }

    public long mappedByteOffset() {
        return mappedByteOffset;
    }

    public long mappedByteLength() {
        return mappedByteLength;
    }

    public long elementCount() {
        return elementCount;
    }

    public Object backendHandle() {
        return backendHandle;
    }

    public byte[] byteArray() {
        return (byte[]) ensureHostArray();
    }

    public short[] shortArray() {
        return (short[]) ensureHostArray();
    }

    public int[] intArray() {
        return (int[]) ensureHostArray();
    }

    public long[] longArray() {
        return (long[]) ensureHostArray();
    }

    public float[] floatArray() {
        return (float[]) ensureHostArray();
    }

    public double[] doubleArray() {
        return (double[]) ensureHostArray();
    }

    public boolean[] boolArray() {
        return (boolean[]) ensureHostArray();
    }

    /**
     * Reads element {@code idx} as {@code double} (works for both dense and mmap/quantized
     * storage).
     */
    public double getDouble(long idx) {
        if (format != StorageFormat.DENSE_ARRAY) {
            return QuantizationKernels.readElementAsFloat(mapped, mappedByteOffset, format, idx);
        }
        Object arr = ensureHostArray();
        int i = (int) idx;
        return switch (dtype) {
            case BYTE -> ((byte[]) arr)[i];
            case SHORT -> ((short[]) arr)[i];
            case INT -> ((int[]) arr)[i];
            case LONG -> ((long[]) arr)[i];
            case FLOAT16 -> Float16.toFloat(((short[]) arr)[i]);
            case BFLOAT16 -> BFloat16.toFloat(((short[]) arr)[i]);
            case FLOAT -> ((float[]) arr)[i];
            case DOUBLE -> ((double[]) arr)[i];
            case BOOL -> ((boolean[]) arr)[i] ? 1.0 : 0.0;
        };
    }

    public float getFloat(long idx) {
        if (format != StorageFormat.DENSE_ARRAY) {
            return QuantizationKernels.readElementAsFloat(mapped, mappedByteOffset, format, idx);
        }
        Object arr = ensureHostArray();
        int i = (int) idx;
        return switch (dtype) {
            case BYTE -> ((byte[]) arr)[i];
            case SHORT -> ((short[]) arr)[i];
            case INT -> ((int[]) arr)[i];
            case LONG -> ((long[]) arr)[i];
            case FLOAT16 -> Float16.toFloat(((short[]) arr)[i]);
            case BFLOAT16 -> BFloat16.toFloat(((short[]) arr)[i]);
            case FLOAT -> ((float[]) arr)[i];
            case DOUBLE -> (float) ((double[]) arr)[i];
            case BOOL -> ((boolean[]) arr)[i] ? 1.0f : 0.0f;
        };
    }

    public long getLong(long idx) {
        if (format != StorageFormat.DENSE_ARRAY) {
            return (long)
                    QuantizationKernels.readElementAsFloat(mapped, mappedByteOffset, format, idx);
        }
        Object arr = ensureHostArray();
        int i = (int) idx;
        return switch (dtype) {
            case BYTE -> ((byte[]) arr)[i];
            case SHORT -> ((short[]) arr)[i];
            case INT -> ((int[]) arr)[i];
            case LONG -> ((long[]) arr)[i];
            case FLOAT16 -> (long) Float16.toFloat(((short[]) arr)[i]);
            case BFLOAT16 -> (long) BFloat16.toFloat(((short[]) arr)[i]);
            case FLOAT -> (long) ((float[]) arr)[i];
            case DOUBLE -> (long) ((double[]) arr)[i];
            case BOOL -> ((boolean[]) arr)[i] ? 1L : 0L;
        };
    }

    public boolean getBool(long idx) {
        if (format != StorageFormat.DENSE_ARRAY) {
            return QuantizationKernels.readElementAsFloat(mapped, mappedByteOffset, format, idx)
                    != 0.0f;
        }
        Object arr = ensureHostArray();
        int i = (int) idx;
        return switch (dtype) {
            case BOOL -> ((boolean[]) arr)[i];
            case BYTE -> ((byte[]) arr)[i] != 0;
            case SHORT -> ((short[]) arr)[i] != 0;
            case INT -> ((int[]) arr)[i] != 0;
            case LONG -> ((long[]) arr)[i] != 0L;
            case FLOAT16 -> Float16.toFloat(((short[]) arr)[i]) != 0.0f;
            case BFLOAT16 -> BFloat16.toFloat(((short[]) arr)[i]) != 0.0f;
            case FLOAT -> ((float[]) arr)[i] != 0.0f;
            case DOUBLE -> ((double[]) arr)[i] != 0.0;
        };
    }

    /** Returns the Babble-boxed scalar value for element {@code idx}. */
    public Object getBoxed(long idx) {
        if (format != StorageFormat.DENSE_ARRAY) {
            float f = QuantizationKernels.readElementAsFloat(mapped, mappedByteOffset, format, idx);
            return switch (dtype) {
                case FLOAT -> f;
                case DOUBLE -> (double) f;
                case FLOAT16 -> Float16.fromFloat(f);
                case BFLOAT16 -> BFloat16.fromFloat(f);
                case INT -> (int) f;
                case LONG -> (long) f;
                case SHORT -> (short) f;
                case BYTE -> (byte) f;
                case BOOL -> f != 0.0f;
            };
        }
        Object arr = ensureHostArray();
        int i = (int) idx;
        return switch (dtype) {
            case BYTE -> ((byte[]) arr)[i];
            case SHORT -> ((short[]) arr)[i];
            case INT -> ((int[]) arr)[i];
            case LONG -> ((long[]) arr)[i];
            case FLOAT16 -> Float16.fromBits(((short[]) arr)[i]);
            case BFLOAT16 -> BFloat16.fromBits(((short[]) arr)[i]);
            case FLOAT -> ((float[]) arr)[i];
            case DOUBLE -> ((double[]) arr)[i];
            case BOOL -> ((boolean[]) arr)[i];
        };
    }

    public void setDouble(int idx, double value) {
        switch (dtype) {
            case BYTE -> ((byte[]) backingArray)[idx] = (byte) value;
            case SHORT -> ((short[]) backingArray)[idx] = (short) value;
            case INT -> ((int[]) backingArray)[idx] = (int) value;
            case LONG -> ((long[]) backingArray)[idx] = (long) value;
            case FLOAT16 -> ((short[]) backingArray)[idx] = Float16.fromDoubleBits((double) value);
            case BFLOAT16 ->
                    ((short[]) backingArray)[idx] = BFloat16.fromDoubleBits((double) value);
            case FLOAT -> ((float[]) backingArray)[idx] = (float) value;
            case DOUBLE -> ((double[]) backingArray)[idx] = value;
            case BOOL -> ((boolean[]) backingArray)[idx] = value != 0.0;
        }
    }

    public void setFloat(int idx, float value) {
        switch (dtype) {
            case BYTE -> ((byte[]) backingArray)[idx] = (byte) value;
            case SHORT -> ((short[]) backingArray)[idx] = (short) value;
            case INT -> ((int[]) backingArray)[idx] = (int) value;
            case LONG -> ((long[]) backingArray)[idx] = (long) value;
            case FLOAT16 -> ((short[]) backingArray)[idx] = Float16.fromFloatBits(value);
            case BFLOAT16 -> ((short[]) backingArray)[idx] = BFloat16.fromFloatBits(value);
            case FLOAT -> ((float[]) backingArray)[idx] = value;
            case DOUBLE -> ((double[]) backingArray)[idx] = value;
            case BOOL -> ((boolean[]) backingArray)[idx] = value != 0.0f;
        }
    }

    public void setLong(int idx, long value) {
        switch (dtype) {
            case BYTE -> ((byte[]) backingArray)[idx] = (byte) value;
            case SHORT -> ((short[]) backingArray)[idx] = (short) value;
            case INT -> ((int[]) backingArray)[idx] = (int) value;
            case LONG -> ((long[]) backingArray)[idx] = value;
            case FLOAT16 -> ((short[]) backingArray)[idx] = Float16.fromDoubleBits((double) value);
            case BFLOAT16 ->
                    ((short[]) backingArray)[idx] = BFloat16.fromDoubleBits((double) value);
            case FLOAT -> ((float[]) backingArray)[idx] = (float) value;
            case DOUBLE -> ((double[]) backingArray)[idx] = (double) value;
            case BOOL -> ((boolean[]) backingArray)[idx] = value != 0L;
        }
    }

    public void setBool(int idx, boolean value) {
        if (dtype == DType.BOOL) {
            ((boolean[]) backingArray)[idx] = value;
        } else {
            setLong(idx, value ? 1L : 0L);
        }
    }

    public void setBoxed(int idx, Object value) {
        switch (dtype) {
            case BOOL -> ((boolean[]) backingArray)[idx] = (Boolean) value;
            case BYTE -> ((byte[]) backingArray)[idx] = ((Number) value).byteValue();
            case SHORT -> ((short[]) backingArray)[idx] = ((Number) value).shortValue();
            case INT -> ((int[]) backingArray)[idx] = ((Number) value).intValue();
            case LONG -> ((long[]) backingArray)[idx] = ((Number) value).longValue();
            case FLOAT16 ->
                    ((short[]) backingArray)[idx] =
                            value instanceof Float16 f16
                                    ? f16.rawBits()
                                    : Float16.fromDoubleBits(((Number) value).doubleValue());
            case BFLOAT16 ->
                    ((short[]) backingArray)[idx] =
                            value instanceof BFloat16 bf16
                                    ? bf16.rawBits()
                                    : BFloat16.fromDoubleBits(((Number) value).doubleValue());
            case FLOAT -> ((float[]) backingArray)[idx] = ((Number) value).floatValue();
            case DOUBLE -> ((double[]) backingArray)[idx] = ((Number) value).doubleValue();
        }
    }
}
