package org.babblelang.runtime.tensor;

import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Random;
import java.util.concurrent.ThreadLocalRandom;
import org.babblelang.runtime.jvm.BFloat16;
import org.babblelang.runtime.jvm.Float16;
import org.babblelang.runtime.jvm.Operators;
import org.babblelang.runtime.jvm.Tuple;
import org.babblelang.runtime.jvm.Values;
import org.babblelang.runtime.jvm.mmap.MappedRegion;

/**
 * Immutable strided multi-dimensional dense or mmap/quantized {@link Tensor} ({@code BIP033-D8},
 * {@code BIP033-D11}).
 *
 * <p>Strictly {@code java.base}-only. Zero-copy views ({@link #transpose}, {@link #permute}, {@link
 * #slice}, {@link #index}, {@link #broadcast}, {@link #unsqueeze}, {@link #squeeze}, {@link
 * #unfold}, contiguous {@link #reshape}/{@link #flatten}) set {@code isView = true} and share the
 * underlying immutable {@link TensorStorage}.
 */
public final class Tensor implements Iterable<Object> {
    private final TensorStorage storage;
    private final long offset;
    private final int[] shape;
    private final long[] strides;
    private final boolean contiguous;
    private final boolean isView;

    Tensor(
            TensorStorage storage,
            long offset,
            int[] shape,
            long[] strides,
            boolean contiguous,
            boolean isView) {
        this.storage = Objects.requireNonNull(storage, "storage");
        this.offset = offset;
        this.shape = shape;
        this.strides = strides;
        this.contiguous = contiguous;
        this.isView = isView;
    }

    // ---------------------------------------------------------------- metadata & internals

    public DType dtype() {
        return storage.dtype();
    }

    public TensorStorage storage() {
        return storage;
    }

    public long offset() {
        return offset;
    }

    public int rank() {
        return shape.length;
    }

    public long size() {
        return elementCount(shape);
    }

    public int[] shape() {
        return shape.clone();
    }

    public long[] strides() {
        return strides.clone();
    }

    int[] shapeInternal() {
        return shape;
    }

    long[] stridesInternal() {
        return strides;
    }

    public int dim(int axis) {
        return shape[normalizeAxis(axis, shape.length)];
    }

    public boolean isContiguous() {
        return contiguous;
    }

    public boolean isView() {
        return isView;
    }

    public boolean canReuseInPlace() {
        return !isView
                && contiguous
                && offset == 0L
                && storage.isMutableDenseArray()
                && !storage.hasGpuHandle();
    }

    /**
     * Returns {@code true} when this tensor owns a contiguous offset-0 GPU storage buffer that may
     * be mutated or donated in place by a {@code const unique} GPU kernel ({@code BIP092-D6}).
     */
    public boolean canReuseGpuInPlace() {
        return !isView && contiguous && offset == 0L && storage.hasGpuHandle();
    }

    /** Wraps a contiguous offset-0 {@link TensorStorage} with validated dimensions. */
    public static Tensor wrapStorage(TensorStorage storage, int... dims) {
        Objects.requireNonNull(storage, "storage");
        validateDims(dims);
        long expected = elementCount(dims);
        if (expected != storage.elementCount()) {
            throw new TensorShapeException(
                    "Storage element count "
                            + storage.elementCount()
                            + " does not match shape "
                            + Arrays.toString(dims));
        }
        return new Tensor(storage, 0L, dims.clone(), contiguousStrides(dims), true, false);
    }

    /**
     * Returns a zero-copy view wrapper with distinct reference identity and {@code isView = true}
     * ({@code BIP107}).
     */
    public Tensor shallowViewClone() {
        return new Tensor(storage, offset, shape, strides, contiguous, true);
    }

    // ---------------------------------------------------------------- factories

    public static Tensor zeros(DType dtype, int... dims) {
        validateDims(dims);
        long total = elementCount(dims);
        if (total > Integer.MAX_VALUE) {
            throw new TensorShapeException("Tensor size exceeds dense array capacity: " + total);
        }
        Tensor gpuZeros = TensorBackend.current().zeros(dtype, dims);
        if (gpuZeros != null) {
            return gpuZeros;
        }
        TensorStorage s = TensorStorage.allocateDense(dtype, (int) total);
        return new Tensor(s, 0L, dims.clone(), contiguousStrides(dims), true, false);
    }

    public static Tensor ones(DType dtype, int... dims) {
        Object one =
                switch (dtype) {
                    case BYTE -> (byte) 1;
                    case SHORT -> (short) 1;
                    case INT -> 1;
                    case LONG -> 1L;
                    case FLOAT16 -> Float16.fromFloat(1.0f);
                    case BFLOAT16 -> BFloat16.fromFloat(1.0f);
                    case FLOAT -> 1.0f;
                    case DOUBLE -> 1.0;
                    case BOOL -> Boolean.TRUE;
                };
        return full(dtype, one, dims);
    }

    public static Tensor full(DType dtype, Object value, int... dims) {
        validateDims(dims);
        long total = elementCount(dims);
        if (total > Integer.MAX_VALUE) {
            throw new TensorShapeException("Tensor size exceeds dense array capacity: " + total);
        }
        TensorStorage s = TensorStorage.allocateDense(dtype, (int) total);
        Tensor t = new Tensor(s, 0L, dims.clone(), contiguousStrides(dims), true, false);
        int n = (int) total;
        for (int i = 0; i < n; i++) {
            t.storage.setBoxed(i, value);
        }
        return t;
    }

    public static Tensor ofFlat(DType dtype, int[] dims, Object[] values) {
        validateDims(dims);
        long expected = elementCount(dims);
        if (values.length != expected) {
            throw new TensorShapeException(
                    "Tensor.of element count mismatch: expected "
                            + expected
                            + " for shape "
                            + Arrays.toString(dims)
                            + ", got "
                            + values.length);
        }
        TensorStorage s = TensorStorage.allocateDense(dtype, values.length);
        for (int i = 0; i < values.length; i++) {
            s.setBoxed(i, values[i]);
        }
        return new Tensor(s, 0L, dims.clone(), contiguousStrides(dims), true, false);
    }

    public static Tensor fromArray(DType dtype, Object array, int... dims) {
        int arrLen = java.lang.reflect.Array.getLength(array);
        int[] effDims = (dims.length == 1 && dims[0] < 0) ? new int[] {arrLen} : dims;
        validateDims(effDims);
        long expected = elementCount(effDims);
        if (arrLen != expected) {
            throw new TensorShapeException(
                    "fromArray length mismatch: expected "
                            + expected
                            + " for shape "
                            + Arrays.toString(effDims)
                            + ", got "
                            + arrLen);
        }
        TensorStorage s = TensorStorage.allocateDense(dtype, arrLen);
        if (dtype == DType.FLOAT && array instanceof float[] fa) {
            System.arraycopy(fa, 0, s.floatArray(), 0, arrLen);
        } else if (dtype == DType.DOUBLE && array instanceof double[] da) {
            System.arraycopy(da, 0, s.doubleArray(), 0, arrLen);
        } else if (dtype == DType.INT && array instanceof int[] ia) {
            System.arraycopy(ia, 0, s.intArray(), 0, arrLen);
        } else if (dtype == DType.LONG && array instanceof long[] la) {
            System.arraycopy(la, 0, s.longArray(), 0, arrLen);
        } else if (dtype == DType.SHORT && array instanceof short[] sa) {
            System.arraycopy(sa, 0, s.shortArray(), 0, arrLen);
        } else if (dtype == DType.BYTE && array instanceof byte[] ba) {
            System.arraycopy(ba, 0, s.byteArray(), 0, arrLen);
        } else if (dtype == DType.BOOL && array instanceof boolean[] za) {
            System.arraycopy(za, 0, s.boolArray(), 0, arrLen);
        } else {
            for (int i = 0; i < arrLen; i++) {
                s.setBoxed(i, java.lang.reflect.Array.get(array, i));
            }
        }
        return new Tensor(s, 0L, effDims.clone(), contiguousStrides(effDims), true, false);
    }

    /** Zero-copy transfer from a statically {@code unique} primitive array ({@code BIP033-D8}). */
    public static Tensor fromUnique(DType dtype, Object array, int... dims) {
        int arrLen = java.lang.reflect.Array.getLength(array);
        int[] effDims = (dims.length == 1 && dims[0] < 0) ? new int[] {arrLen} : dims;
        validateDims(effDims);
        long expected = elementCount(effDims);
        if (arrLen != expected) {
            throw new TensorShapeException(
                    "fromUnique length mismatch: expected "
                            + expected
                            + " for shape "
                            + Arrays.toString(effDims)
                            + ", got "
                            + arrLen);
        }
        if ((dtype == DType.FLOAT && array instanceof float[])
                || (dtype == DType.DOUBLE && array instanceof double[])
                || (dtype == DType.INT && array instanceof int[])
                || (dtype == DType.LONG && array instanceof long[])
                || (dtype == DType.SHORT && array instanceof short[])
                || (dtype == DType.BYTE && array instanceof byte[])
                || (dtype == DType.BOOL && array instanceof boolean[])) {
            TensorStorage s = TensorStorage.wrapDenseArray(dtype, array);
            return new Tensor(s, 0L, effDims.clone(), contiguousStrides(effDims), true, false);
        }
        // Float16[] / BFloat16[] pack into dense short[]
        return fromArray(dtype, array, effDims);
    }

    /** Zero-copy forward coercion from {@code array of (DType, Shape...)} ({@code BIP108-D2}). */
    public static Tensor fromArrayCoerce(DType dtype, Object arrOrNd) {
        return TensorSliceBridge.fromArrayCoerce(dtype, arrOrNd);
    }

    /** Zero-copy forward coercion from {@code slice of (DType, Shape...)} ({@code BIP108-D2}). */
    public static Tensor fromSliceCoerce(DType dtype, Object sliceOrNd) {
        return TensorSliceBridge.fromSliceCoerce(dtype, sliceOrNd);
    }

    /** Zero-copy memory-mapped / quantized tensor view over a {@link MappedRegion}. */
    public static Tensor fromMapped(
            MappedRegion region, long byteOffset, StorageFormat format, DType dtype, int... dims) {
        validateDims(dims);
        long count = elementCount(dims);
        TensorStorage s = TensorStorage.wrapMapped(dtype, format, region, byteOffset, count);
        return new Tensor(s, 0L, dims.clone(), contiguousStrides(dims), true, true);
    }

    /**
     * Bridges Babble {@code std/io} {@code MappedRegion} / {@code MappedFile} / {@code byte[]} and
     * string or enum {@link StorageFormat} arguments into {@link #fromMapped}.
     */
    public static Tensor fromMappedAny(
            Object regionObj, long byteOffset, Object formatObj, DType dtype, int... dims) {
        StorageFormat fmt =
                formatObj instanceof StorageFormat sf
                        ? sf
                        : StorageFormat.fromName(String.valueOf(formatObj));
        MappedRegion reg = unwrapMappedRegion(regionObj, byteOffset, fmt, elementCount(dims));
        if (reg == null) {
            throw new TensorShapeException("Expected MappedRegion for fromMmap");
        }
        return fromMapped(
                reg,
                reg == regionObj
                                || regionObj
                                        instanceof
                                        org.babblelang.runtime.jvm.mmap.MappedRegionProvider
                                || regionObj instanceof byte[]
                        ? byteOffset
                        : 0L,
                fmt,
                dtype,
                dims);
    }

    private static MappedRegion unwrapMappedRegion(
            Object obj, long byteOffset, StorageFormat fmt, long elemCount) {
        if (obj instanceof MappedRegion mr) {
            return mr;
        }
        if (obj instanceof org.babblelang.runtime.jvm.mmap.MappedRegionProvider prov) {
            return prov.unwrapMappedRegion();
        }
        if (obj instanceof byte[] bytes) {
            return new org.babblelang.runtime.jvm.mmap.HeapByteMappedRegion(bytes);
        }
        // Portable Babble BytesMappedRegion: read exact byte window via readBytes(long, byte[],
        // int, int).
        long needed = fmt.byteSizeForElements(elemCount);
        if (needed > Integer.MAX_VALUE) {
            throw new TensorShapeException("In-memory mapped region too large: " + needed);
        }
        byte[] copy = new byte[(int) needed];
        try {
            Object fn = org.babblelang.runtime.jvm.Members.select(obj, "readBytes", "region");
            if (fn instanceof org.babblelang.runtime.jvm.Callable c) {
                Object got =
                        c.call(
                                new Object[] {byteOffset, copy, 0, (int) needed},
                                null,
                                new org.babblelang.common.CallSite(
                                        "<tensor>", 0, "readBytes", new String[0]));
                if (got instanceof Number n && n.intValue() < (int) needed) {
                    throw new TensorShapeException(
                            "MappedRegion too small: needed "
                                    + needed
                                    + " bytes, got "
                                    + n.intValue());
                }
                return new org.babblelang.runtime.jvm.mmap.HeapByteMappedRegion(copy);
            }
        } catch (TensorShapeException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new TensorShapeException("Failed to read MappedRegion: " + e.getMessage(), e);
        }
        return null;
    }

    /**
     * Aligns {@code this} to a target rank using compile-time axis mapping ({@code -1} = insert
     * 1-axis).
     */
    public Tensor alignAxes(int[] axisMap, int[] targetShape) {
        if (axisMap == null) {
            return Arrays.equals(this.shape, targetShape) ? this : broadcast(targetShape);
        }
        int outRank = targetShape.length;
        long[] outStrides = new long[outRank];
        for (int i = 0; i < outRank; i++) {
            int srcAxis = axisMap[i];
            if (srcAxis < 0) {
                outStrides[i] = 0L;
            } else {
                int srcDim = this.shape[srcAxis];
                int dstDim = targetShape[i];
                if (srcDim == dstDim) {
                    outStrides[i] = this.strides[srcAxis];
                } else if (srcDim == 1) {
                    outStrides[i] = 0L;
                } else {
                    throw new TensorShapeException(
                            "Broadcast dimension mismatch on axis "
                                    + i
                                    + ": "
                                    + srcDim
                                    + " vs "
                                    + dstDim);
                }
            }
        }
        return new Tensor(
                storage,
                offset,
                targetShape.clone(),
                outStrides,
                isContiguousLayout(targetShape, outStrides),
                true);
    }

    /**
     * Aligns {@code left} and {@code right} using pre-resolved axis maps and computes a binary op.
     */
    public static Tensor binaryAligned(
            TensorBackend.BinaryOp op,
            Tensor left,
            Tensor right,
            int[] leftMap,
            int[] rightMap,
            boolean reuseLeft) {
        if (leftMap == null && rightMap == null) {
            if (left.rank() == 0 && right.rank() > 0) {
                left = left.broadcast(right.shape);
                reuseLeft = false;
            } else if (right.rank() == 0 && left.rank() > 0) {
                right = right.broadcast(left.shape);
            }
            return TensorBackend.current().elementwiseBinary(op, left, right, reuseLeft);
        }
        int outRank = leftMap != null ? leftMap.length : rightMap.length;
        int[] outShape = new int[outRank];
        for (int i = 0; i < outRank; i++) {
            int ld = (leftMap != null && leftMap[i] >= 0) ? left.shape[leftMap[i]] : 1;
            int rd = (rightMap != null && rightMap[i] >= 0) ? right.shape[rightMap[i]] : 1;
            if (ld != rd && ld != 1 && rd != 1) {
                throw new TensorShapeException(
                        "Broadcast dimension mismatch on axis " + i + ": " + ld + " vs " + rd);
            }
            outShape[i] = Math.max(ld, rd);
        }
        Tensor la = left.alignAxes(leftMap, outShape);
        Tensor ra = right.alignAxes(rightMap, outShape);
        boolean canReuse = reuseLeft && la == left;
        return TensorBackend.current().elementwiseBinary(op, la, ra, canReuse);
    }

    /** Scalar-left or scalar-right elementwise binary operation. */
    public static Tensor binaryWithScalar(
            TensorBackend.BinaryOp op,
            Tensor tensor,
            Object scalar,
            boolean scalarOnLeft,
            boolean reuseTensor) {
        if (scalar instanceof Number num) {
            DType dt = tensor.dtype();
            if (dt.isFloating() || dt == DType.INT || dt == DType.SHORT || dt == DType.BYTE) {
                return TensorBackend.current()
                        .elementwiseBinaryScalar(
                                op, tensor, num.doubleValue(), scalarOnLeft, reuseTensor);
            }
        }
        Tensor sc = full(tensor.dtype(), scalar, new int[0]).broadcast(tensor.shape);
        if (scalarOnLeft) {
            return TensorBackend.current().elementwiseBinary(op, sc, tensor, false);
        }
        return TensorBackend.current().elementwiseBinary(op, tensor, sc, reuseTensor);
    }

    public static Tensor fromFloatArray(float[] data, int... dims) {
        return fromArray(DType.FLOAT, data, dims);
    }

    public static Tensor fromDoubleArray(double[] data, int... dims) {
        return fromArray(DType.DOUBLE, data, dims);
    }

    public static Tensor arange(int start, int end, int step) {
        if (step <= 0) {
            throw new TensorShapeException("arange step must be > 0, got " + step);
        }
        int len = end <= start ? 0 : (end - start + step - 1) / step;
        int[] data = new int[len];
        for (int i = 0; i < len; i++) {
            data[i] = start + i * step;
        }
        TensorStorage s = TensorStorage.wrapDenseArray(DType.INT, data);
        return new Tensor(s, 0L, new int[] {len}, new long[] {1L}, true, false);
    }

    public static Tensor eye(DType dtype, int n) {
        if (n < 0) {
            throw new TensorShapeException("Negative eye dimension: " + n);
        }
        Tensor t = zeros(dtype, n, n);
        for (int i = 0; i < n; i++) {
            t.storage.setDouble(i * n + i, 1.0);
        }
        return t;
    }

    public static Tensor rand(DType dtype, Random rng, int... dims) {
        Tensor t = zeros(dtype, dims);
        Random r = rng != null ? rng : ThreadLocalRandom.current();
        int n = (int) t.size();
        for (int i = 0; i < n; i++) {
            t.storage.setDouble(i, r.nextDouble());
        }
        return t;
    }

    public static TensorBuilder builder(DType dtype, int... dims) {
        validateDims(dims);
        return new TensorBuilder(dtype, dims);
    }

    // ---------------------------------------------------------------- structural views & indexing

    public Tensor contiguous() {
        if (TensorBackend.current().isGpuBackend()
                && (storage.hasGpuHandle() || storage.format().isMmap())) {
            return TensorBackend.current().contiguous(this);
        }
        if (contiguous && offset == 0L && storage.isMutableDenseArray()) {
            return this;
        }
        return copyContiguous();
    }

    public Tensor copyContiguousCpu() {
        return copyContiguous();
    }

    Tensor copyContiguous() {
        int total = (int) size();
        TensorStorage outStore = TensorStorage.allocateDense(dtype(), total);
        if (contiguous && storage.isMutableDenseArray()) {
            copyDenseSlice(storage, (int) offset, outStore, total);
        } else if (contiguous && dtype() == DType.FLOAT && storage.format().isMmap()) {
            QuantizationKernels.dequantizeRow(
                    storage.mapped(),
                    storage.mappedByteOffset(),
                    storage.format(),
                    offset,
                    total,
                    outStore.floatArray(),
                    0);
        } else {
            long[] coords = new long[shape.length];
            for (int i = 0; i < total; i++) {
                long srcOff = JvmCpuTensorBackend.flatOffset(coords, strides, offset);
                outStore.setBoxed(i, storage.getBoxed(srcOff));
                JvmCpuTensorBackend.incrementCoords(coords, shape);
            }
        }
        return new Tensor(outStore, 0L, shape.clone(), contiguousStrides(shape), true, false);
    }

    /**
     * Copies all elements of this tensor in row-major logical order into {@code dst} starting at
     * {@code dstOff} ({@code BIP077-D4}).
     */
    public void copyTo(Object dst, int dstOff) {
        long totalLong = size();
        if (totalLong > Integer.MAX_VALUE) {
            throw new TensorShapeException("Tensor size exceeds array capacity: " + totalLong);
        }
        int total = (int) totalLong;
        int dstLen = java.lang.reflect.Array.getLength(dst);
        if (dstOff < 0 || dstOff > dstLen - total) {
            throw new ArrayIndexOutOfBoundsException(
                    "Tensor.copyTo out of bounds: dstOff="
                            + dstOff
                            + ", len="
                            + total
                            + ", dstLen="
                            + dstLen);
        }
        if (total == 0) {
            return;
        }
        DType dt = dtype();
        if (contiguous && storage.isMutableDenseArray()) {
            int off = (int) offset;
            switch (dt) {
                case FLOAT, DOUBLE, INT, LONG, SHORT, BYTE, BOOL ->
                        System.arraycopy(storage.backingArray(), off, dst, dstOff, total);
                case FLOAT16 -> {
                    short[] src = storage.shortArray();
                    Float16[] out = (Float16[]) dst;
                    for (int i = 0; i < total; i++) {
                        out[dstOff + i] = Float16.fromBits(src[off + i]);
                    }
                }
                case BFLOAT16 -> {
                    short[] src = storage.shortArray();
                    BFloat16[] out = (BFloat16[]) dst;
                    for (int i = 0; i < total; i++) {
                        out[dstOff + i] = BFloat16.fromBits(src[off + i]);
                    }
                }
            }
            return;
        }
        if (contiguous
                && dt == DType.FLOAT
                && storage.format().isMmap()
                && dst instanceof float[] fa) {
            QuantizationKernels.dequantizeRow(
                    storage.mapped(),
                    storage.mappedByteOffset(),
                    storage.format(),
                    offset,
                    total,
                    fa,
                    dstOff);
            return;
        }
        long[] coords = new long[shape.length];
        switch (dt) {
            case FLOAT -> {
                float[] out = (float[]) dst;
                for (int i = 0; i < total; i++) {
                    out[dstOff + i] =
                            storage.getFloat(
                                    JvmCpuTensorBackend.flatOffset(coords, strides, offset));
                    JvmCpuTensorBackend.incrementCoords(coords, shape);
                }
            }
            case DOUBLE -> {
                double[] out = (double[]) dst;
                for (int i = 0; i < total; i++) {
                    out[dstOff + i] =
                            storage.getDouble(
                                    JvmCpuTensorBackend.flatOffset(coords, strides, offset));
                    JvmCpuTensorBackend.incrementCoords(coords, shape);
                }
            }
            case INT -> {
                int[] out = (int[]) dst;
                for (int i = 0; i < total; i++) {
                    out[dstOff + i] =
                            (int)
                                    storage.getLong(
                                            JvmCpuTensorBackend.flatOffset(
                                                    coords, strides, offset));
                    JvmCpuTensorBackend.incrementCoords(coords, shape);
                }
            }
            case LONG -> {
                long[] out = (long[]) dst;
                for (int i = 0; i < total; i++) {
                    out[dstOff + i] =
                            storage.getLong(
                                    JvmCpuTensorBackend.flatOffset(coords, strides, offset));
                    JvmCpuTensorBackend.incrementCoords(coords, shape);
                }
            }
            case SHORT -> {
                short[] out = (short[]) dst;
                for (int i = 0; i < total; i++) {
                    out[dstOff + i] =
                            (short)
                                    storage.getLong(
                                            JvmCpuTensorBackend.flatOffset(
                                                    coords, strides, offset));
                    JvmCpuTensorBackend.incrementCoords(coords, shape);
                }
            }
            case BYTE -> {
                byte[] out = (byte[]) dst;
                for (int i = 0; i < total; i++) {
                    out[dstOff + i] =
                            (byte)
                                    storage.getLong(
                                            JvmCpuTensorBackend.flatOffset(
                                                    coords, strides, offset));
                    JvmCpuTensorBackend.incrementCoords(coords, shape);
                }
            }
            case BOOL -> {
                boolean[] out = (boolean[]) dst;
                for (int i = 0; i < total; i++) {
                    out[dstOff + i] =
                            storage.getBool(
                                    JvmCpuTensorBackend.flatOffset(coords, strides, offset));
                    JvmCpuTensorBackend.incrementCoords(coords, shape);
                }
            }
            case FLOAT16 -> {
                Float16[] out = (Float16[]) dst;
                for (int i = 0; i < total; i++) {
                    out[dstOff + i] =
                            (Float16)
                                    storage.getBoxed(
                                            JvmCpuTensorBackend.flatOffset(
                                                    coords, strides, offset));
                    JvmCpuTensorBackend.incrementCoords(coords, shape);
                }
            }
            case BFLOAT16 -> {
                BFloat16[] out = (BFloat16[]) dst;
                for (int i = 0; i < total; i++) {
                    out[dstOff + i] =
                            (BFloat16)
                                    storage.getBoxed(
                                            JvmCpuTensorBackend.flatOffset(
                                                    coords, strides, offset));
                    JvmCpuTensorBackend.incrementCoords(coords, shape);
                }
            }
        }
    }

    public void copyTo(Object dst) {
        Object raw = Values.unwrap(dst);
        if (raw instanceof org.babblelang.runtime.jvm.Slice
                || raw instanceof org.babblelang.runtime.jvm.NdSlice
                || raw instanceof org.babblelang.runtime.jvm.NdArray) {
            TensorSliceBridge.copyToSlice(this, raw);
            return;
        }
        copyTo(raw, 0);
    }

    public void copyToSlice(Object dst) {
        TensorSliceBridge.copyToSlice(this, dst);
    }

    /** Zero-copy {@code t.asSlice(): slice? of (DType, Shape...)} ({@code BIP108-D2}). */
    public Object asSlice() {
        return TensorSliceBridge.asSlice(this);
    }

    /**
     * Materializes all elements into a shaped array ({@code T[]} for rank 1, {@link
     * org.babblelang.runtime.jvm.NdArray} for rank {@code >= 2}, {@code BIP108-D3}).
     */
    public Object toArray() {
        return TensorSliceBridge.toShapedArray(this);
    }

    /**
     * Materializes all elements into a flat 1-D typed primitive/half-float array ({@code
     * BIP077-D4}).
     */
    public Object toFlatArray() {
        long totalLong = size();
        if (totalLong > Integer.MAX_VALUE) {
            throw new TensorShapeException("Tensor size exceeds array capacity: " + totalLong);
        }
        int total = (int) totalLong;
        Object arr =
                switch (dtype()) {
                    case FLOAT -> new float[total];
                    case DOUBLE -> new double[total];
                    case INT -> new int[total];
                    case LONG -> new long[total];
                    case SHORT -> new short[total];
                    case BYTE -> new byte[total];
                    case BOOL -> new boolean[total];
                    case FLOAT16 -> new Float16[total];
                    case BFLOAT16 -> new BFloat16[total];
                };
        copyTo(arr, 0);
        return arr;
    }

    /** Materializes all elements into a fresh {@link java.util.ArrayList} ({@code BIP077-D4}). */
    public java.util.List<Object> toList() {
        long totalLong = size();
        if (totalLong > Integer.MAX_VALUE) {
            throw new TensorShapeException("Tensor size exceeds list capacity: " + totalLong);
        }
        int total = (int) totalLong;
        java.util.ArrayList<Object> out = new java.util.ArrayList<>(total);
        if (total == 0) {
            return out;
        }
        if (contiguous && storage.isMutableDenseArray()) {
            for (int i = 0; i < total; i++) {
                out.add(storage.getBoxed(offset + i));
            }
            return out;
        }
        long[] coords = new long[shape.length];
        for (int i = 0; i < total; i++) {
            out.add(storage.getBoxed(JvmCpuTensorBackend.flatOffset(coords, strides, offset)));
            JvmCpuTensorBackend.incrementCoords(coords, shape);
        }
        return out;
    }

    public Tensor reshape(int... targetDims) {
        int wildcard = -1;
        long knownProd = 1L;
        for (int i = 0; i < targetDims.length; i++) {
            int d = targetDims[i];
            if (d == -1) {
                if (wildcard >= 0) {
                    throw new TensorShapeException("At most one -1 wildcard allowed in reshape");
                }
                wildcard = i;
            } else if (d < 0) {
                throw new TensorShapeException("Negative reshape dimension: " + d);
            } else {
                knownProd *= d;
            }
        }
        long total = size();
        int[] resolved = targetDims.clone();
        if (wildcard >= 0) {
            if (knownProd == 0L || total % knownProd != 0L) {
                throw new TensorShapeException(
                        "Cannot reshape size " + total + " to " + Arrays.toString(targetDims));
            }
            resolved[wildcard] = (int) (total / knownProd);
        } else if (knownProd != total) {
            throw new TensorShapeException(
                    "Cannot reshape "
                            + Arrays.toString(shape)
                            + " to "
                            + Arrays.toString(resolved));
        }
        if (contiguous) {
            return new Tensor(storage, offset, resolved, contiguousStrides(resolved), true, true);
        }
        Tensor c = copyContiguous();
        return new Tensor(c.storage, 0L, resolved, contiguousStrides(resolved), true, false);
    }

    public Tensor flatten(int startAxis, int endAxis) {
        int s = normalizeAxis(startAxis, shape.length);
        int e = normalizeAxis(endAxis, shape.length);
        if (s > e) {
            throw new TensorShapeException("flatten startAxis > endAxis: " + s + " > " + e);
        }
        int newRank = shape.length - (e - s);
        int[] newShape = new int[newRank];
        int k = 0;
        for (int i = 0; i < s; i++) newShape[k++] = shape[i];
        long merged = 1L;
        for (int i = s; i <= e; i++) merged *= shape[i];
        newShape[k++] = (int) merged;
        for (int i = e + 1; i < shape.length; i++) newShape[k++] = shape[i];
        return reshape(newShape);
    }

    public Tensor transpose(int axisA, int axisB) {
        int a = normalizeAxis(axisA, shape.length);
        int b = normalizeAxis(axisB, shape.length);
        int[] ns = shape.clone();
        long[] nst = strides.clone();
        int ts = ns[a];
        ns[a] = ns[b];
        ns[b] = ts;
        long tstr = nst[a];
        nst[a] = nst[b];
        nst[b] = tstr;
        return new Tensor(storage, offset, ns, nst, isContiguousLayout(ns, nst), true);
    }

    public Tensor permute(int... perm) {
        if (perm.length != shape.length) {
            throw new TensorShapeException(
                    "permute length mismatch: expected " + shape.length + ", got " + perm.length);
        }
        boolean[] seen = new boolean[shape.length];
        int[] ns = new int[shape.length];
        long[] nst = new long[shape.length];
        for (int i = 0; i < perm.length; i++) {
            int p = normalizeAxis(perm[i], shape.length);
            if (seen[p]) {
                throw new TensorShapeException("Duplicate axis in permute: " + p);
            }
            seen[p] = true;
            ns[i] = shape[p];
            nst[i] = strides[p];
        }
        return new Tensor(storage, offset, ns, nst, isContiguousLayout(ns, nst), true);
    }

    public Tensor unsqueeze(int axis) {
        int ax = axis < 0 ? axis + shape.length + 1 : axis;
        if (ax < 0 || ax > shape.length) {
            throw new TensorShapeException(
                    "unsqueeze axis " + axis + " out of range for rank " + shape.length);
        }
        int[] ns = new int[shape.length + 1];
        long[] nst = new long[shape.length + 1];
        for (int i = 0, j = 0; i < ns.length; i++) {
            if (i == ax) {
                ns[i] = 1;
                nst[i] = (j < strides.length) ? strides[j] * shape[j] : 1L;
            } else {
                ns[i] = shape[j];
                nst[i] = strides[j];
                j++;
            }
        }
        return new Tensor(storage, offset, ns, nst, contiguous, true);
    }

    public Tensor squeeze(int axis) {
        int ax = normalizeAxis(axis, shape.length);
        if (shape[ax] != 1) {
            throw new TensorShapeException(
                    "Cannot squeeze axis " + ax + " of size " + shape[ax] + " (expected 1)");
        }
        int[] ns = new int[shape.length - 1];
        long[] nst = new long[shape.length - 1];
        for (int i = 0, j = 0; i < shape.length; i++) {
            if (i != ax) {
                ns[j] = shape[i];
                nst[j] = strides[i];
                j++;
            }
        }
        return new Tensor(storage, offset, ns, nst, isContiguousLayout(ns, nst), true);
    }

    public Tensor broadcast(int... targetShape) {
        validateDims(targetShape);
        return broadcastToInternal(targetShape);
    }

    Tensor broadcastToInternal(int[] targetShape) {
        if (Arrays.equals(shape, targetShape)) {
            return this;
        }
        if (targetShape.length < shape.length) {
            throw new TensorShapeException(
                    "Cannot broadcast "
                            + Arrays.toString(shape)
                            + " to "
                            + Arrays.toString(targetShape));
        }
        int lead = targetShape.length - shape.length;
        long[] nst = new long[targetShape.length];
        for (int i = 0; i < targetShape.length; i++) {
            if (i < lead) {
                nst[i] = 0L;
            } else {
                int sd = shape[i - lead];
                int td = targetShape[i];
                if (sd == td) {
                    nst[i] = strides[i - lead];
                } else if (sd == 1) {
                    nst[i] = 0L;
                } else {
                    throw new TensorShapeException(
                            "Cannot broadcast "
                                    + Arrays.toString(shape)
                                    + " to "
                                    + Arrays.toString(targetShape));
                }
            }
        }
        return new Tensor(
                storage,
                offset,
                targetShape.clone(),
                nst,
                isContiguousLayout(targetShape, nst),
                true);
    }

    public Tensor slice(int axis, int start, int end, int step) {
        int ax = normalizeAxis(axis, shape.length);
        if (step <= 0) {
            throw new TensorShapeException("slice step must be > 0, got " + step);
        }
        int dim = shape[ax];
        int s = Math.max(0, Math.min(start < 0 ? dim + start : start, dim));
        int e = Math.max(s, Math.min(end < 0 ? dim + end : end, dim));
        int newLen = e <= s ? 0 : (e - s + step - 1) / step;
        int[] ns = shape.clone();
        long[] nst = strides.clone();
        ns[ax] = newLen;
        nst[ax] = strides[ax] * step;
        long newOff = offset + (long) s * strides[ax];
        return new Tensor(storage, newOff, ns, nst, isContiguousLayout(ns, nst), true);
    }

    public Tensor index(int axis, int i) {
        int ax = normalizeAxis(axis, shape.length);
        int idx = i < 0 ? shape[ax] + i : i;
        if (idx < 0 || idx >= shape[ax]) {
            throw new IndexOutOfBoundsException(
                    "Index " + i + " out of bounds for axis " + ax + " of size " + shape[ax]);
        }
        int[] ns = new int[shape.length - 1];
        long[] nst = new long[shape.length - 1];
        for (int d = 0, j = 0; d < shape.length; d++) {
            if (d != ax) {
                ns[j] = shape[d];
                nst[j] = strides[d];
                j++;
            }
        }
        long newOff = offset + (long) idx * strides[ax];
        return new Tensor(storage, newOff, ns, nst, isContiguousLayout(ns, nst), true);
    }

    public Tensor sliceRangeStrict(int axis, Object rangeOrWildcard) {
        return TensorSliceBridge.sliceRangeStrict(this, axis, rangeOrWildcard);
    }

    public Tensor selectStrict(int axis, int idx) {
        return TensorSliceBridge.selectStrict(this, axis, idx);
    }

    public Tensor sliceMulti(Object... selectors) {
        return TensorSliceBridge.sliceMulti(this, selectors);
    }

    public Object at(int... indices) {
        return storage.getBoxed(TensorSliceBridge.strictFlatIndex(this, indices));
    }

    public Object get(int... indices) {
        if (indices.length != shape.length) {
            throw new TensorShapeException(
                    "get index count mismatch: expected "
                            + shape.length
                            + ", got "
                            + indices.length);
        }
        long flat = offset;
        for (int i = 0; i < shape.length; i++) {
            int idx = indices[i] < 0 ? shape[i] + indices[i] : indices[i];
            if (idx < 0 || idx >= shape[i]) {
                throw new IndexOutOfBoundsException(
                        "Index "
                                + indices[i]
                                + " out of bounds for axis "
                                + i
                                + " of size "
                                + shape[i]);
            }
            flat += (long) idx * strides[i];
        }
        return storage.getBoxed(flat);
    }

    private long flatIndex1D(int i0) {
        if (shape.length != 1) {
            throw new TensorShapeException(
                    "get index count mismatch: expected " + shape.length + ", got 1");
        }
        int idx = i0 < 0 ? shape[0] + i0 : i0;
        if (idx < 0 || idx >= shape[0]) {
            throw new IndexOutOfBoundsException(
                    "Index " + i0 + " out of bounds for axis 0 of size " + shape[0]);
        }
        return offset + (long) idx * strides[0];
    }

    private long flatIndex2D(int i0, int i1) {
        if (shape.length != 2) {
            throw new TensorShapeException(
                    "get index count mismatch: expected " + shape.length + ", got 2");
        }
        int idx0 = i0 < 0 ? shape[0] + i0 : i0;
        if (idx0 < 0 || idx0 >= shape[0]) {
            throw new IndexOutOfBoundsException(
                    "Index " + i0 + " out of bounds for axis 0 of size " + shape[0]);
        }
        int idx1 = i1 < 0 ? shape[1] + i1 : i1;
        if (idx1 < 0 || idx1 >= shape[1]) {
            throw new IndexOutOfBoundsException(
                    "Index " + i1 + " out of bounds for axis 1 of size " + shape[1]);
        }
        return offset + (long) idx0 * strides[0] + (long) idx1 * strides[1];
    }

    public float getFloat1D(int i0) {
        if (contiguous
                && offset == 0L
                && shape.length == 1
                && i0 >= 0
                && i0 < shape[0]
                && storage.isMutableDenseArray()
                && storage.dtype() == DType.FLOAT) {
            return storage.floatArray()[i0];
        }
        return storage.getFloat(flatIndex1D(i0));
    }

    public double getDouble1D(int i0) {
        if (contiguous
                && offset == 0L
                && shape.length == 1
                && i0 >= 0
                && i0 < shape[0]
                && storage.isMutableDenseArray()
                && storage.dtype() == DType.DOUBLE) {
            return storage.doubleArray()[i0];
        }
        return storage.getDouble(flatIndex1D(i0));
    }

    public int getInt1D(int i0) {
        if (contiguous
                && offset == 0L
                && shape.length == 1
                && i0 >= 0
                && i0 < shape[0]
                && storage.isMutableDenseArray()
                && storage.dtype() == DType.INT) {
            return storage.intArray()[i0];
        }
        return (int) storage.getLong(flatIndex1D(i0));
    }

    public long getLong1D(int i0) {
        if (contiguous
                && offset == 0L
                && shape.length == 1
                && i0 >= 0
                && i0 < shape[0]
                && storage.isMutableDenseArray()
                && storage.dtype() == DType.LONG) {
            return storage.longArray()[i0];
        }
        return storage.getLong(flatIndex1D(i0));
    }

    public float getFloat2D(int i0, int i1) {
        if (contiguous
                && offset == 0L
                && shape.length == 2
                && i0 >= 0
                && i0 < shape[0]
                && i1 >= 0
                && i1 < shape[1]
                && storage.isMutableDenseArray()
                && storage.dtype() == DType.FLOAT) {
            return storage.floatArray()[i0 * shape[1] + i1];
        }
        return storage.getFloat(flatIndex2D(i0, i1));
    }

    public double getDouble2D(int i0, int i1) {
        if (contiguous
                && offset == 0L
                && shape.length == 2
                && i0 >= 0
                && i0 < shape[0]
                && i1 >= 0
                && i1 < shape[1]
                && storage.isMutableDenseArray()
                && storage.dtype() == DType.DOUBLE) {
            return storage.doubleArray()[i0 * shape[1] + i1];
        }
        return storage.getDouble(flatIndex2D(i0, i1));
    }

    public int getInt2D(int i0, int i1) {
        if (contiguous
                && offset == 0L
                && shape.length == 2
                && i0 >= 0
                && i0 < shape[0]
                && i1 >= 0
                && i1 < shape[1]
                && storage.isMutableDenseArray()
                && storage.dtype() == DType.INT) {
            return storage.intArray()[i0 * shape[1] + i1];
        }
        return (int) storage.getLong(flatIndex2D(i0, i1));
    }

    public long getLong2D(int i0, int i1) {
        if (contiguous
                && offset == 0L
                && shape.length == 2
                && i0 >= 0
                && i0 < shape[0]
                && i1 >= 0
                && i1 < shape[1]
                && storage.isMutableDenseArray()
                && storage.dtype() == DType.LONG) {
            return storage.longArray()[i0 * shape[1] + i1];
        }
        return storage.getLong(flatIndex2D(i0, i1));
    }

    public Object item() {
        if (size() != 1L) {
            throw new TensorShapeException(
                    "item() requires a 1-element tensor, got shape " + Arrays.toString(shape));
        }
        return storage.getBoxed(offset);
    }

    public Tensor unfold(int axis, int windowSize, int step) {
        int ax = normalizeAxis(axis, shape.length);
        if (windowSize < 1 || step < 1) {
            throw new TensorShapeException(
                    "unfold requires size >= 1 and step >= 1, got size="
                            + windowSize
                            + ", step="
                            + step);
        }
        int n = shape[ax];
        if (windowSize > n) {
            throw new TensorShapeException(
                    "unfold window size " + windowSize + " exceeds axis dim " + n);
        }
        int outWindows = ((n - windowSize) / step) + 1;
        int[] ns = new int[shape.length + 1];
        long[] nst = new long[shape.length + 1];
        for (int i = 0; i < ax; i++) {
            ns[i] = shape[i];
            nst[i] = strides[i];
        }
        ns[ax] = outWindows;
        nst[ax] = strides[ax] * step;
        ns[ax + 1] = windowSize;
        nst[ax + 1] = strides[ax];
        for (int i = ax + 1; i < shape.length; i++) {
            ns[i + 1] = shape[i];
            nst[i + 1] = strides[i];
        }
        return new Tensor(storage, offset, ns, nst, isContiguousLayout(ns, nst), true);
    }

    public Tensor repeatInterleave(int axis, int repeats) {
        int ax = normalizeAxis(axis, shape.length);
        if (repeats < 1) {
            throw new TensorShapeException(
                    "repeatInterleave requires repeats >= 1, got " + repeats);
        }
        if (repeats == 1) {
            return this;
        }
        int[] ns = shape.clone();
        ns[ax] = shape[ax] * repeats;
        int total = (int) elementCount(ns);
        TensorStorage outStore = TensorStorage.allocateDense(dtype(), total);
        long[] outCoords = new long[ns.length];
        long[] inCoords = new long[shape.length];
        for (int flat = 0; flat < total; flat++) {
            System.arraycopy(outCoords, 0, inCoords, 0, shape.length);
            inCoords[ax] = outCoords[ax] / repeats;
            long srcOff = JvmCpuTensorBackend.flatOffset(inCoords, strides, offset);
            outStore.setBoxed(flat, storage.getBoxed(srcOff));
            JvmCpuTensorBackend.incrementCoords(outCoords, ns);
        }
        return new Tensor(outStore, 0L, ns, contiguousStrides(ns), true, false);
    }

    public static Tensor concat(int axis, Tensor... tensors) {
        if (tensors == null || tensors.length == 0) {
            throw new TensorShapeException("concat requires at least one tensor");
        }
        Tensor first = tensors[0];
        DType dtype = first.dtype();
        int rank = first.rank();
        int ax = normalizeAxis(axis, rank);
        int sumAxis = 0;
        for (Tensor t : tensors) {
            if (t.dtype() != dtype) {
                throw new TensorShapeException("concat dtype mismatch");
            }
            if (t.rank() != rank) {
                throw new TensorShapeException("concat rank mismatch");
            }
            for (int d = 0; d < rank; d++) {
                if (d != ax && t.shape[d] != first.shape[d]) {
                    throw new TensorShapeException(
                            "concat shape mismatch on axis "
                                    + d
                                    + ": "
                                    + t.shape[d]
                                    + " vs "
                                    + first.shape[d]);
                }
            }
            sumAxis += t.shape[ax];
        }
        int[] outShape = first.shape.clone();
        outShape[ax] = sumAxis;
        int total = (int) elementCount(outShape);
        if (total > 0) {
            Tensor gpuOut = TensorBackend.current().concat(dtype, ax, outShape, tensors);
            if (gpuOut != null) {
                return gpuOut;
            }
        }
        TensorStorage outStore = TensorStorage.allocateDense(dtype, total);
        long[] outStrides = contiguousStrides(outShape);
        if (ax == 0 && dtype == DType.FLOAT) {
            boolean allContig = true;
            for (Tensor t : tensors) {
                if (!t.isContiguous() || !t.storage.hasHostArray()) {
                    allContig = false;
                    break;
                }
            }
            if (allContig) {
                float[] dstArr = outStore.floatArray();
                int dstPos = 0;
                for (Tensor t : tensors) {
                    int n = (int) t.size();
                    if (n > 0) {
                        System.arraycopy(t.storage.floatArray(), (int) t.offset, dstArr, dstPos, n);
                        dstPos += n;
                    }
                }
                return new Tensor(outStore, 0L, outShape, outStrides, true, false);
            }
        }
        int axOff = 0;
        for (Tensor t : tensors) {
            long[] coords = new long[rank];
            long tTotal = t.size();
            for (long step = 0; step < tTotal; step++) {
                long dst = 0L;
                for (int d = 0; d < rank; d++) {
                    long c = d == ax ? coords[d] + axOff : coords[d];
                    dst += c * outStrides[d];
                }
                long src = JvmCpuTensorBackend.flatOffset(coords, t.strides, t.offset);
                outStore.setBoxed((int) dst, t.storage.getBoxed(src));
                JvmCpuTensorBackend.incrementCoords(coords, t.shape);
            }
            axOff += t.shape[ax];
        }
        return new Tensor(outStore, 0L, outShape, outStrides, true, false);
    }

    public static Tensor stack(int axis, Tensor... tensors) {
        if (tensors == null || tensors.length == 0) {
            throw new TensorShapeException("stack requires at least one tensor");
        }
        Tensor[] expanded = new Tensor[tensors.length];
        for (int i = 0; i < tensors.length; i++) {
            expanded[i] = tensors[i].unsqueeze(axis);
        }
        return concat(axis, expanded);
    }

    // ---------------------------------------------------------------- arithmetic, ufuncs,
    // contractions

    public Tensor add(Tensor other) {
        return TensorBackend.current()
                .elementwiseBinary(TensorBackend.BinaryOp.ADD, this, other, false);
    }

    public Tensor addReuse(Tensor other) {
        return TensorBackend.current()
                .elementwiseBinary(TensorBackend.BinaryOp.ADD, this, other, true);
    }

    public Tensor sub(Tensor other) {
        return TensorBackend.current()
                .elementwiseBinary(TensorBackend.BinaryOp.SUB, this, other, false);
    }

    public Tensor subReuse(Tensor other) {
        return TensorBackend.current()
                .elementwiseBinary(TensorBackend.BinaryOp.SUB, this, other, true);
    }

    public Tensor mul(Tensor other) {
        return TensorBackend.current()
                .elementwiseBinary(TensorBackend.BinaryOp.MUL, this, other, false);
    }

    public Tensor mulReuse(Tensor other) {
        return TensorBackend.current()
                .elementwiseBinary(TensorBackend.BinaryOp.MUL, this, other, true);
    }

    public Tensor div(Tensor other) {
        return TensorBackend.current()
                .elementwiseBinary(TensorBackend.BinaryOp.DIV, this, other, false);
    }

    public Tensor divReuse(Tensor other) {
        return TensorBackend.current()
                .elementwiseBinary(TensorBackend.BinaryOp.DIV, this, other, true);
    }

    public Tensor addScalar(double s) {
        return TensorBackend.current()
                .elementwiseBinaryScalar(TensorBackend.BinaryOp.ADD, this, s, false, false);
    }

    public Tensor subScalar(double s, boolean scalarLeft) {
        return TensorBackend.current()
                .elementwiseBinaryScalar(TensorBackend.BinaryOp.SUB, this, s, scalarLeft, false);
    }

    public Tensor mulScalar(double s) {
        return TensorBackend.current()
                .elementwiseBinaryScalar(TensorBackend.BinaryOp.MUL, this, s, false, false);
    }

    public Tensor divScalar(double s, boolean scalarLeft) {
        return TensorBackend.current()
                .elementwiseBinaryScalar(TensorBackend.BinaryOp.DIV, this, s, scalarLeft, false);
    }

    public Tensor neg() {
        return TensorBackend.current().elementwiseUnary(TensorBackend.UnaryOp.NEG, this, false);
    }

    public Tensor exp() {
        return TensorBackend.current().elementwiseUnary(TensorBackend.UnaryOp.EXP, this, false);
    }

    public Tensor log() {
        return TensorBackend.current().elementwiseUnary(TensorBackend.UnaryOp.LOG, this, false);
    }

    public Tensor sqrt() {
        return TensorBackend.current().elementwiseUnary(TensorBackend.UnaryOp.SQRT, this, false);
    }

    public Tensor rsqrt() {
        return TensorBackend.current().elementwiseUnary(TensorBackend.UnaryOp.RSQRT, this, false);
    }

    public Tensor abs() {
        return TensorBackend.current().elementwiseUnary(TensorBackend.UnaryOp.ABS, this, false);
    }

    public Tensor sin() {
        return TensorBackend.current().elementwiseUnary(TensorBackend.UnaryOp.SIN, this, false);
    }

    public Tensor cos() {
        return TensorBackend.current().elementwiseUnary(TensorBackend.UnaryOp.COS, this, false);
    }

    public Tensor tanh() {
        return TensorBackend.current().elementwiseUnary(TensorBackend.UnaryOp.TANH, this, false);
    }

    public Tensor gelu() {
        return TensorBackend.current().elementwiseUnary(TensorBackend.UnaryOp.GELU, this, false);
    }

    public Tensor sigmoid() {
        return TensorBackend.current().elementwiseUnary(TensorBackend.UnaryOp.SIGMOID, this, false);
    }

    public Tensor silu() {
        return TensorBackend.current().elementwiseUnary(TensorBackend.UnaryOp.SILU, this, false);
    }

    public Tensor sign() {
        return TensorBackend.current().sign(this, false);
    }

    public Tensor signReuse() {
        return TensorBackend.current().sign(this, true);
    }

    public Tensor clamp(double lo, double hi) {
        return TensorBackend.current().clamp(this, lo, hi, false);
    }

    public Tensor eq(Tensor other) {
        return TensorBackend.current()
                .elementwiseBinary(TensorBackend.BinaryOp.EQ, this, other, false);
    }

    public Tensor ne(Tensor other) {
        return TensorBackend.current()
                .elementwiseBinary(TensorBackend.BinaryOp.NE, this, other, false);
    }

    public Tensor lt(Tensor other) {
        return TensorBackend.current()
                .elementwiseBinary(TensorBackend.BinaryOp.LT, this, other, false);
    }

    public Tensor le(Tensor other) {
        return TensorBackend.current()
                .elementwiseBinary(TensorBackend.BinaryOp.LE, this, other, false);
    }

    public Tensor gt(Tensor other) {
        return TensorBackend.current()
                .elementwiseBinary(TensorBackend.BinaryOp.GT, this, other, false);
    }

    public Tensor ge(Tensor other) {
        return TensorBackend.current()
                .elementwiseBinary(TensorBackend.BinaryOp.GE, this, other, false);
    }

    public Tensor cast(DType target) {
        return TensorBackend.current().cast(this, target);
    }

    public Tensor sum(int[] axes, boolean keepDims) {
        return TensorBackend.current().reduce(TensorBackend.ReduceOp.SUM, this, axes, keepDims);
    }

    public Tensor mean(int[] axes, boolean keepDims) {
        return TensorBackend.current().reduce(TensorBackend.ReduceOp.MEAN, this, axes, keepDims);
    }

    public Tensor max(int[] axes, boolean keepDims) {
        return TensorBackend.current().reduce(TensorBackend.ReduceOp.MAX, this, axes, keepDims);
    }

    public Tensor min(int[] axes, boolean keepDims) {
        return TensorBackend.current().reduce(TensorBackend.ReduceOp.MIN, this, axes, keepDims);
    }

    public Tensor prod(int[] axes, boolean keepDims) {
        return TensorBackend.current().reduce(TensorBackend.ReduceOp.PROD, this, axes, keepDims);
    }

    public Tensor argmax(int[] axes, boolean keepDims) {
        return TensorBackend.current().reduce(TensorBackend.ReduceOp.ARGMAX, this, axes, keepDims);
    }

    public Tuple topk(int axis, int k) {
        Tensor[] pair = TensorBackend.current().topk(this, axis, k);
        return Tuple.of(pair[0], pair[1]);
    }

    public Tensor matmul(Tensor other) {
        return TensorBackend.current().matmul(this, other, null);
    }

    public Tensor matmulAccum(Tensor other, DType accumDType) {
        return TensorBackend.current().matmul(this, other, accumDType);
    }

    public Tensor matmulIndexed(Tensor ids, Tensor x) {
        return TensorBackend.current().matmulIndexed(this, ids, x, null);
    }

    public Tensor matmulIndexedAccum(Tensor ids, Tensor x, DType accumDType) {
        return TensorBackend.current().matmulIndexed(this, ids, x, accumDType);
    }

    public Tensor dot(Tensor other) {
        return matmul(other);
    }

    public Object dotScalar(Tensor other) {
        return matmul(other).item();
    }

    public static Tensor einsum(String spec, Tensor... inputs) {
        return TensorBackend.current().einsum(spec, inputs);
    }

    public Tensor gather(int axis, Tensor indices) {
        return TensorBackend.current().gather(this, axis, indices);
    }

    public Tensor scatterAdd(int axis, Tensor indices, Tensor src) {
        return TensorBackend.current().scatterAdd(this, axis, indices, src, false);
    }

    public Tensor scatterAddReuse(int axis, Tensor indices, Tensor src) {
        return TensorBackend.current().scatterAdd(this, axis, indices, src, true);
    }

    public static Tensor where(Tensor cond, Tensor x, Tensor y) {
        return TensorBackend.current().where(cond, x, y);
    }

    public Tensor sliceUpdate(int axis, int start, Tensor value) {
        return TensorBackend.current().sliceUpdate(this, axis, start, value, false);
    }

    public Tensor sliceUpdateReuse(int axis, int start, Tensor value) {
        return TensorBackend.current().sliceUpdate(this, axis, start, value, true);
    }

    // ---------------------------------------------------------------- Java interop & iteration

    public float[] toFloatArray() {
        int n = (int) size();
        float[] out = new float[n];
        if (contiguous && storage.isMutableDenseArray() && storage.dtype() == DType.FLOAT) {
            System.arraycopy(storage.floatArray(), (int) offset, out, 0, n);
            return out;
        }
        long[] coords = new long[shape.length];
        for (int i = 0; i < n; i++) {
            out[i] = storage.getFloat(JvmCpuTensorBackend.flatOffset(coords, strides, offset));
            JvmCpuTensorBackend.incrementCoords(coords, shape);
        }
        return out;
    }

    public double[] toDoubleArray() {
        int n = (int) size();
        double[] out = new double[n];
        long[] coords = new long[shape.length];
        for (int i = 0; i < n; i++) {
            out[i] = storage.getDouble(JvmCpuTensorBackend.flatOffset(coords, strides, offset));
            JvmCpuTensorBackend.incrementCoords(coords, shape);
        }
        return out;
    }

    public FloatBuffer toFloatBuffer() {
        return FloatBuffer.wrap(toFloatArray());
    }

    @Override
    public Iterator<Object> iterator() {
        if (shape.length == 0) {
            throw new TensorShapeException("Cannot iterate over 0-D scalar tensor");
        }
        int len = shape[0];
        return new Iterator<>() {
            int i = 0;

            @Override
            public boolean hasNext() {
                return i < len;
            }

            @Override
            public Object next() {
                if (i >= len) {
                    throw new NoSuchElementException();
                }
                return shape.length == 1 ? get(i++) : index(0, i++);
            }
        };
    }

    // ---------------------------------------------------------------- equality, hashCode, toString

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Tensor other)) return false;
        if (dtype() != other.dtype() || !Arrays.equals(shape, other.shape)) return false;
        long total = size();
        long[] coords = new long[shape.length];
        for (long i = 0; i < total; i++) {
            Object a = storage.getBoxed(JvmCpuTensorBackend.flatOffset(coords, strides, offset));
            Object b =
                    other.storage.getBoxed(
                            JvmCpuTensorBackend.flatOffset(coords, other.strides, other.offset));
            if (!Operators.structuralEqual(a, b)) {
                return false;
            }
            JvmCpuTensorBackend.incrementCoords(coords, shape);
        }
        return true;
    }

    @Override
    public int hashCode() {
        int h = 31 * dtype().hashCode() + Arrays.hashCode(shape);
        long total = size();
        long[] coords = new long[shape.length];
        for (long i = 0; i < total; i++) {
            Object v = storage.getBoxed(JvmCpuTensorBackend.flatOffset(coords, strides, offset));
            h = 31 * h + Values.hash(v);
            JvmCpuTensorBackend.incrementCoords(coords, shape);
        }
        return h;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        sb.append("tensor<").append(dtype().babbleName()).append(", ");
        sb.append(Arrays.toString(shape)).append(">(");
        long total = size();
        if (total == 0L) {
            sb.append("[]");
        } else if (shape.length == 0) {
            sb.append(storage.getBoxed(offset));
        } else if (total > 1000L) {
            sb.append("[...]");
        } else {
            formatSlice(sb, 0, offset);
        }
        sb.append(")");
        return sb.toString();
    }

    private void formatSlice(StringBuilder sb, int axis, long curOff) {
        sb.append("[");
        int n = shape[axis];
        for (int i = 0; i < n; i++) {
            if (i > 0) sb.append(", ");
            long nextOff = curOff + (long) i * strides[axis];
            if (axis == shape.length - 1) {
                sb.append(storage.getBoxed(nextOff));
            } else {
                formatSlice(sb, axis + 1, nextOff);
            }
        }
        sb.append("]");
    }

    // ---------------------------------------------------------------- shape & stride utilities

    public static void checkRuntimeShape(
            Tensor t, DType expectedDType, int expectedRank, int... expectedDims) {
        if (t == null) {
            throw new TensorShapeException("Expected tensor, got null");
        }
        if (expectedDType != null && t.dtype() != expectedDType) {
            throw new TensorShapeException(
                    "Tensor dtype mismatch: expected "
                            + expectedDType.babbleName()
                            + ", got "
                            + t.dtype().babbleName());
        }
        if (expectedRank >= 0 && t.rank() != expectedRank) {
            throw new TensorShapeException(
                    "Tensor rank mismatch: expected " + expectedRank + ", got " + t.rank());
        }
        if (expectedDims != null) {
            for (int i = 0; i < expectedDims.length; i++) {
                if (expectedDims[i] >= 0 && t.shape[i] != expectedDims[i]) {
                    throw new TensorShapeException(
                            "Tensor dimension mismatch on axis "
                                    + i
                                    + ": expected "
                                    + expectedDims[i]
                                    + ", got "
                                    + t.shape[i]);
                }
            }
        }
    }

    static int normalizeAxis(int axis, int rank) {
        int a = axis < 0 ? axis + rank : axis;
        if (a < 0 || a >= rank) {
            throw new TensorShapeException("Axis " + axis + " out of bounds for rank " + rank);
        }
        return a;
    }

    static void validateDims(int[] dims) {
        for (int d : dims) {
            if (d < 0) {
                throw new TensorShapeException("Negative tensor dimension: " + d);
            }
        }
    }

    static long elementCount(int[] dims) {
        long prod = 1L;
        for (int d : dims) {
            prod = Math.multiplyExact(prod, d);
        }
        return prod;
    }

    static long[] contiguousStrides(int[] dims) {
        long[] s = new long[dims.length];
        long cur = 1L;
        for (int i = dims.length - 1; i >= 0; i--) {
            s[i] = cur;
            cur *= Math.max(dims[i], 1);
        }
        return s;
    }

    static boolean checkContiguousLayout(int[] dims, long[] strides) {
        return isContiguousLayout(dims, strides);
    }

    private static boolean isContiguousLayout(int[] dims, long[] strides) {
        long cur = 1L;
        for (int i = dims.length - 1; i >= 0; i--) {
            if (dims[i] > 1 && strides[i] != cur) {
                return false;
            }
            cur *= Math.max(dims[i], 1);
        }
        return true;
    }

    private static void copyDenseSlice(TensorStorage src, int srcOff, TensorStorage dst, int len) {
        switch (src.dtype()) {
            case BYTE -> System.arraycopy(src.byteArray(), srcOff, dst.byteArray(), 0, len);
            case SHORT, FLOAT16, BFLOAT16 ->
                    System.arraycopy(src.shortArray(), srcOff, dst.shortArray(), 0, len);
            case INT -> System.arraycopy(src.intArray(), srcOff, dst.intArray(), 0, len);
            case LONG -> System.arraycopy(src.longArray(), srcOff, dst.longArray(), 0, len);
            case FLOAT -> System.arraycopy(src.floatArray(), srcOff, dst.floatArray(), 0, len);
            case DOUBLE -> System.arraycopy(src.doubleArray(), srcOff, dst.doubleArray(), 0, len);
            case BOOL -> System.arraycopy(src.boolArray(), srcOff, dst.boolArray(), 0, len);
        }
    }
}
