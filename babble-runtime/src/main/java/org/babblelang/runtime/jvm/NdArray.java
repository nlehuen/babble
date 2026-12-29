package org.babblelang.runtime.jvm;

import java.lang.reflect.Array;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;

/**
 * Contiguous row-major multi-dimensional host array ({@code array of (T, D0, ..., D_{R-1})} for
 * rank {@code R >= 2}, {@code BIP108-D3}).
 *
 * <p>Rank-1 arrays remain raw zero-wrapper JVM {@code T[]} arrays; rank {@code >= 2} arrays use
 * {@link NdArray} wrapping a single flat primitive or reference JVM array of length {@code prod(D)}
 * ({@code <= Integer.MAX_VALUE}, validated with {@link Math#multiplyExact}). Half-precision floats
 * ({@code float16} / {@code bfloat16}) pack into a raw {@code short[]} with {@link #halfKind} so
 * coercion to {@code Tensor} is an {@code O(1)} zero-copy {@code DENSE_ARRAY} wrap while keeping
 * {@code NdArray} and {@code Tensor} runtime-disjoint under {@code is}.
 */
public final class NdArray implements Iterable<Object> {
    public final Object backing;
    private final int[] shape;
    private final int[] strides;
    private final int totalSize;
    public final byte halfKind;

    private NdArray(Object backing, int[] shape, int[] strides, int totalSize, byte halfKind) {
        this.backing = backing;
        this.shape = shape;
        this.strides = strides;
        this.totalSize = totalSize;
        this.halfKind = halfKind;
    }

    public static NdArray wrapDense(Object backing, int[] shape, byte halfKind) {
        if (shape.length < 2) {
            throw new IllegalArgumentException("NdArray requires rank >= 2, got " + shape.length);
        }
        int total = checkedProduct(shape);
        if (Array.getLength(backing) != total) {
            throw new IllegalArgumentException(
                    "NdArray backing length "
                            + Array.getLength(backing)
                            + " does not match shape "
                            + Arrays.toString(shape));
        }
        int[] cloned = shape.clone();
        return new NdArray(backing, cloned, contiguousStrides(cloned), total, halfKind);
    }

    static int checkedProduct(int[] dims) {
        long prod = 1L;
        for (int d : dims) {
            if (d < 0) {
                throw new NegativeArraySizeException("Negative array dimension: " + d);
            }
            prod = Math.multiplyExact(prod, (long) d);
            if (prod > (long) Integer.MAX_VALUE) {
                throw new IllegalArgumentException("Array element count exceeds Integer.MAX_VALUE");
            }
        }
        return (int) prod;
    }

    static int[] contiguousStrides(int[] dims) {
        int[] st = new int[dims.length];
        int cur = 1;
        for (int i = dims.length - 1; i >= 0; i--) {
            st[i] = cur;
            int factor = Math.max(dims[i], 1);
            cur = Math.multiplyExact(cur, factor);
        }
        return st;
    }

    private static Object allocateFlat(Class<?> componentType, byte halfKind, int total) {
        if (halfKind != Slice.HALF_NONE) {
            return new short[total];
        }
        return ArraySupport.newArray(componentType, total);
    }

    // ---------------------------------------------------------------- factories

    public static Object ofDims(Class<?> componentType, byte halfKind, int... dims) {
        if (dims.length == 1) {
            int n = dims[0];
            if (n < 0) throw new NegativeArraySizeException(String.valueOf(n));
            if (halfKind == Slice.HALF_F16) return ArraySupport.newFloat16Array(n);
            if (halfKind == Slice.HALF_BF16) return ArraySupport.newBFloat16Array(n);
            return ArraySupport.newArray(componentType, n);
        }
        int total = checkedProduct(dims);
        Object backing = allocateFlat(componentType, halfKind, total);
        int[] sh = dims.clone();
        return new NdArray(backing, sh, contiguousStrides(sh), total, halfKind);
    }

    public static Object ofInit(
            Class<?> componentType, byte halfKind, Object initVal, int... dims) {
        Object res = ofDims(componentType, halfKind, dims);
        if (res instanceof NdArray nd) {
            nd.fill(initVal);
            return nd;
        }
        int len = Array.getLength(res);
        if (len > 0) {
            ArraySupport.fillRangeAny(res, 0, len, initVal);
        }
        return res;
    }

    public static Object ofBabbleDims(
            String typeId,
            String displayName,
            Set<String> conformIds,
            int nestedDims,
            int... dims) {
        if (dims.length == 1) {
            int n = dims[0];
            if (n < 0) throw new NegativeArraySizeException(String.valueOf(n));
            return ArraySupport.newBabbleArray(typeId, displayName, conformIds, nestedDims, n);
        }
        int total = checkedProduct(dims);
        Object backing =
                ArraySupport.newBabbleArray(typeId, displayName, conformIds, nestedDims, total);
        int[] sh = dims.clone();
        return new NdArray(backing, sh, contiguousStrides(sh), total, Slice.HALF_NONE);
    }

    public static Object ofFlat(
            Class<?> componentType, byte halfKind, int[] dims, Object[] elements) {
        if (dims.length == 1) {
            int expected = dims[0];
            if (expected >= 0 && elements.length != expected) {
                throw new IllegalArgumentException(
                        "Array.of element count mismatch: expected "
                                + expected
                                + ", got "
                                + elements.length);
            }
            if (halfKind == Slice.HALF_F16) {
                Float16[] out = new Float16[elements.length];
                for (int i = 0; i < elements.length; i++) {
                    out[i] =
                            elements[i] instanceof Float16 f16
                                    ? f16
                                    : Float16.fromDouble(((Number) elements[i]).doubleValue());
                }
                return out;
            }
            if (halfKind == Slice.HALF_BF16) {
                BFloat16[] out = new BFloat16[elements.length];
                for (int i = 0; i < elements.length; i++) {
                    out[i] =
                            elements[i] instanceof BFloat16 bf16
                                    ? bf16
                                    : BFloat16.fromDouble(((Number) elements[i]).doubleValue());
                }
                return out;
            }
            return ArraySupport.of(componentType, elements);
        }
        int total = checkedProduct(dims);
        if (elements.length != total) {
            throw new IllegalArgumentException(
                    "Array.of element count mismatch: expected "
                            + total
                            + " for shape "
                            + Arrays.toString(dims)
                            + ", got "
                            + elements.length);
        }
        Object backing = allocateFlat(componentType, halfKind, total);
        for (int i = 0; i < total; i++) {
            Slice.writeRawElem(backing, i, halfKind, elements[i]);
        }
        int[] sh = dims.clone();
        return new NdArray(backing, sh, contiguousStrides(sh), total, halfKind);
    }

    public static Object ofBabbleFlat(
            String typeId,
            String displayName,
            Set<String> conformIds,
            int nestedDims,
            int[] dims,
            Object[] elements) {
        if (dims.length == 1) {
            int expected = dims[0];
            if (expected >= 0 && elements.length != expected) {
                throw new IllegalArgumentException(
                        "Array.of element count mismatch: expected "
                                + expected
                                + ", got "
                                + elements.length);
            }
            return ArraySupport.ofBabble(typeId, displayName, conformIds, nestedDims, elements);
        }
        int total = checkedProduct(dims);
        if (elements.length != total) {
            throw new IllegalArgumentException(
                    "Array.of element count mismatch: expected "
                            + total
                            + " for shape "
                            + Arrays.toString(dims)
                            + ", got "
                            + elements.length);
        }
        Object backing =
                ArraySupport.ofBabble(typeId, displayName, conformIds, nestedDims, elements);
        int[] sh = dims.clone();
        return new NdArray(backing, sh, contiguousStrides(sh), total, Slice.HALF_NONE);
    }

    /**
     * Stacked row factory {@code array.rows(r0, r1, ...)} ({@code BIP108-D5}): stacks {@code M >=
     * 1} rank-{@code K} arrays or slices of matching shape {@code (D1, ..., D_K)} into a single
     * contiguous rank-{@code (K + 1)} {@link NdArray} of shape {@code (M, D1, ..., D_K)}.
     */
    public static NdArray ofRows(
            Class<?> componentType,
            byte halfKind,
            String babbleTypeId,
            String babbleDisplay,
            Set<String> babbleConforms,
            int babbleNestedDims,
            Object[] rows) {
        if (rows == null || rows.length == 0) {
            throw new IllegalArgumentException("array.rows requires at least one row");
        }
        int m = rows.length;
        int[] subShape = extractRowShape(rows[0]);
        int[] outShape = new int[1 + subShape.length];
        outShape[0] = m;
        System.arraycopy(subShape, 0, outShape, 1, subShape.length);
        for (int i = 1; i < m; i++) {
            int[] otherShape = extractRowShape(rows[i]);
            if (!Arrays.equals(subShape, otherShape)) {
                throw new IllegalArgumentException("array.rows shape mismatch");
            }
        }
        int rowElems = checkedProduct(subShape);
        int total = Math.multiplyExact(m, rowElems);
        Object backing =
                babbleTypeId != null
                        ? ArraySupport.newBabbleArray(
                                babbleTypeId,
                                babbleDisplay,
                                babbleConforms,
                                babbleNestedDims,
                                total)
                        : allocateFlat(componentType, halfKind, total);
        if (babbleTypeId == null && componentType == null && halfKind == Slice.HALF_NONE) {
            copyFirstRowElementTag(rows[0], backing);
        }
        int dstPos = 0;
        for (int i = 0; i < m; i++) {
            copyRowInto(rows[i], backing, dstPos, rowElems, halfKind);
            dstPos += rowElems;
        }
        return new NdArray(backing, outShape, contiguousStrides(outShape), total, halfKind);
    }

    private static void copyFirstRowElementTag(Object row, Object dstBacking) {
        Object raw = Values.unwrap(row);
        if (raw instanceof NdArray nd) {
            ArraySupport.copyElementTag(nd.backing, dstBacking);
        } else if (raw instanceof NdSlice ns) {
            ArraySupport.copyElementTag(ns.backing, dstBacking);
        } else if (raw instanceof Slice sl) {
            ArraySupport.copyElementTag(sl.backing, dstBacking);
        } else if (raw != null && raw.getClass().isArray()) {
            ArraySupport.copyElementTag(raw, dstBacking);
        }
    }

    private static int[] extractRowShape(Object row) {
        Object raw = Values.unwrap(row);
        if (raw instanceof NdArray nd) return nd.shape;
        if (raw instanceof NdSlice ns) return ns.shapeInternal();
        if (raw instanceof Slice sl) return new int[] {sl.length};
        if (raw != null && raw.getClass().isArray()) return new int[] {Array.getLength(raw)};
        throw new IllegalArgumentException(
                "Expected array or slice in array.rows, got " + Types.describe(row));
    }

    private static void copyRowInto(
            Object row, Object dstBacking, int dstOff, int rowElems, byte dstHalf) {
        if (rowElems == 0) return;
        Object raw = Values.unwrap(row);
        if (raw instanceof Slice sl) {
            Slice.copyStridedSpan(
                    sl.backing,
                    sl.offset,
                    sl.stride,
                    sl.halfKind,
                    dstBacking,
                    dstOff,
                    1,
                    dstHalf,
                    rowElems);
            return;
        }
        if (raw instanceof NdArray nd) {
            Slice.copyStridedSpan(
                    nd.backing, 0, 1, nd.halfKind, dstBacking, dstOff, 1, dstHalf, rowElems);
            return;
        }
        if (raw instanceof NdSlice ns) {
            ns.copyLinearTo(dstBacking, dstOff, dstHalf);
            return;
        }
        Slice.copyStridedSpan(raw, 0, 1, Slice.HALF_NONE, dstBacking, dstOff, 1, dstHalf, rowElems);
    }

    // ---------------------------------------------------------------- metadata

    int[] shapeInternal() {
        return shape;
    }

    int[] stridesInternal() {
        return strides;
    }

    public int rank() {
        return shape.length;
    }

    public int dim(int axis) {
        return shape[Slice.normalizeAxis(axis, shape.length)];
    }

    public int stride(int axis) {
        return strides[Slice.normalizeAxis(axis, shape.length)];
    }

    public int[] shape() {
        return shape.clone();
    }

    public int size() {
        return totalSize;
    }

    public boolean isContiguous() {
        return true;
    }

    // ---------------------------------------------------------------- element access

    public int flatIndex(int[] indices) {
        if (indices.length != shape.length) {
            throw new IllegalArgumentException(
                    "Index count mismatch: expected " + shape.length + ", got " + indices.length);
        }
        int flat = 0;
        for (int k = 0; k < shape.length; k++) {
            int idx = indices[k];
            int bound = shape[k];
            if (idx < 0 || idx >= bound) {
                throw new ArrayIndexOutOfBoundsException(
                        "Index " + idx + " out of bounds for length " + bound);
            }
            flat += idx * strides[k];
        }
        return flat;
    }

    public int flatIndex2D(int i0, int i1) {
        if (shape.length != 2) {
            throw new IllegalArgumentException(
                    "Index count mismatch: expected " + shape.length + ", got 2");
        }
        if (i0 < 0 || i0 >= shape[0]) {
            throw new ArrayIndexOutOfBoundsException(
                    "Index " + i0 + " out of bounds for length " + shape[0]);
        }
        if (i1 < 0 || i1 >= shape[1]) {
            throw new ArrayIndexOutOfBoundsException(
                    "Index " + i1 + " out of bounds for length " + shape[1]);
        }
        return i0 * strides[0] + i1;
    }

    public int flatIndex3D(int i0, int i1, int i2) {
        if (shape.length != 3) {
            throw new IllegalArgumentException(
                    "Index count mismatch: expected " + shape.length + ", got 3");
        }
        if (i0 < 0 || i0 >= shape[0]) {
            throw new ArrayIndexOutOfBoundsException(
                    "Index " + i0 + " out of bounds for length " + shape[0]);
        }
        if (i1 < 0 || i1 >= shape[1]) {
            throw new ArrayIndexOutOfBoundsException(
                    "Index " + i1 + " out of bounds for length " + shape[1]);
        }
        if (i2 < 0 || i2 >= shape[2]) {
            throw new ArrayIndexOutOfBoundsException(
                    "Index " + i2 + " out of bounds for length " + shape[2]);
        }
        return i0 * strides[0] + i1 * strides[1] + i2;
    }

    public Object get(int... indices) {
        return Slice.readRawElem(backing, flatIndex(indices), halfKind);
    }

    public Object set(int[] indices, Object value) {
        Slice.writeRawElem(backing, flatIndex(indices), halfKind, value);
        return null;
    }

    public float getFloat2D(int i0, int i1) {
        return ((float[]) backing)[flatIndex2D(i0, i1)];
    }

    public void setFloat2D(int i0, int i1, float v) {
        ((float[]) backing)[flatIndex2D(i0, i1)] = v;
    }

    public double getDouble2D(int i0, int i1) {
        return ((double[]) backing)[flatIndex2D(i0, i1)];
    }

    public void setDouble2D(int i0, int i1, double v) {
        ((double[]) backing)[flatIndex2D(i0, i1)] = v;
    }

    public int getInt2D(int i0, int i1) {
        return ((int[]) backing)[flatIndex2D(i0, i1)];
    }

    public void setInt2D(int i0, int i1, int v) {
        ((int[]) backing)[flatIndex2D(i0, i1)] = v;
    }

    public long getLong2D(int i0, int i1) {
        return ((long[]) backing)[flatIndex2D(i0, i1)];
    }

    public void setLong2D(int i0, int i1, long v) {
        ((long[]) backing)[flatIndex2D(i0, i1)] = v;
    }

    public byte getByte2D(int i0, int i1) {
        return ((byte[]) backing)[flatIndex2D(i0, i1)];
    }

    public void setByte2D(int i0, int i1, byte v) {
        ((byte[]) backing)[flatIndex2D(i0, i1)] = v;
    }

    public short getShort2D(int i0, int i1) {
        return ((short[]) backing)[flatIndex2D(i0, i1)];
    }

    public void setShort2D(int i0, int i1, short v) {
        ((short[]) backing)[flatIndex2D(i0, i1)] = v;
    }

    public char getChar2D(int i0, int i1) {
        return ((char[]) backing)[flatIndex2D(i0, i1)];
    }

    public void setChar2D(int i0, int i1, char v) {
        ((char[]) backing)[flatIndex2D(i0, i1)] = v;
    }

    public boolean getBool2D(int i0, int i1) {
        return ((boolean[]) backing)[flatIndex2D(i0, i1)];
    }

    public void setBool2D(int i0, int i1, boolean v) {
        ((boolean[]) backing)[flatIndex2D(i0, i1)] = v;
    }

    public Object getFlat(int flatIdx) {
        return Slice.readRawElem(backing, flatIdx, halfKind);
    }

    public void setFlat(int flatIdx, Object val) {
        Slice.writeRawElem(backing, flatIdx, halfKind, val);
    }

    // ---------------------------------------------------------------- views & bulk ops

    public NdSlice asSlice() {
        return NdSlice.ofValidated(backing, 0, shape.clone(), strides.clone(), true, halfKind);
    }

    public Object sliceMulti(Object... selectors) {
        return asSlice().sliceMulti(selectors);
    }

    public NdSlice sliceAxis(int axis, Object rangeOrWildcard) {
        return asSlice().sliceAxis(axis, rangeOrWildcard);
    }

    public Object select(int axis, int idx) {
        return asSlice().select(axis, idx);
    }

    public NdSlice transpose() {
        return asSlice().transpose();
    }

    public NdSlice transpose(int ax0, int ax1) {
        return asSlice().transpose(ax0, ax1);
    }

    public NdSlice permute(int... perm) {
        return asSlice().permute(perm);
    }

    public Slice flattenView() {
        return Slice.ofStrided(backing, 0, totalSize, 1, halfKind);
    }

    public Object flattenView(int startAxis, int endAxis) {
        return asSlice().flattenView(startAxis, endAxis);
    }

    public Object reshapeView(int... targetDims) {
        int[] resolved = NdSlice.resolveReshapeDims(totalSize, targetDims);
        if (resolved.length == 1) {
            return Slice.ofStrided(backing, 0, resolved[0], 1, halfKind);
        }
        return NdSlice.ofValidated(
                backing, 0, resolved, contiguousStrides(resolved), true, halfKind);
    }

    public Tuple splitAt(int mid) {
        return asSlice().splitAtAxis(0, mid);
    }

    public Tuple splitAtAxis(int axis, int mid) {
        return asSlice().splitAtAxis(axis, mid);
    }

    public List<NdSlice> chunks(int chunkSize) {
        return asSlice().chunksAxis(0, chunkSize);
    }

    public List<NdSlice> chunksAxis(int axis, int chunkSize) {
        return asSlice().chunksAxis(axis, chunkSize);
    }

    public void fill(Object val) {
        if (totalSize == 0) return;
        if (halfKind == Slice.HALF_F16) {
            short bits =
                    val instanceof Float16 f16
                            ? f16.rawBits()
                            : Float16.fromDoubleBits(((Number) val).doubleValue());
            Arrays.fill((short[]) backing, bits);
            return;
        }
        if (halfKind == Slice.HALF_BF16) {
            short bits =
                    val instanceof BFloat16 bf16
                            ? bf16.rawBits()
                            : BFloat16.fromDoubleBits(((Number) val).doubleValue());
            Arrays.fill((short[]) backing, bits);
            return;
        }
        ArraySupport.fillRangeAny(backing, 0, totalSize, val);
    }

    public NdArray copyOf() {
        Object copy = ArraySupport.copyOfAny(backing, totalSize, true);
        return new NdArray(copy, shape.clone(), strides.clone(), totalSize, halfKind);
    }

    public void copyTo(Object dst) {
        asSlice().copyTo(dst);
    }

    // ---------------------------------------------------------------- Iterable & Object contract

    @Override
    public Iterator<Object> iterator() {
        int len = shape[0];
        return new Iterator<>() {
            private int i = 0;

            @Override
            public boolean hasNext() {
                return i < len;
            }

            @Override
            public Object next() {
                if (i >= len) {
                    throw new NoSuchElementException();
                }
                return select(0, i++);
            }
        };
    }

    String describeElement() {
        if (halfKind == Slice.HALF_F16) return "float16";
        if (halfKind == Slice.HALF_BF16) return "bfloat16";
        String tagged = ArraySupport.describeBabbleElement(backing);
        if (tagged != null) return tagged;
        return Types.describeComponent(backing.getClass().getComponentType());
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof NdArray other)) return false;
        if (!Arrays.equals(shape, other.shape)) return false;
        if (Slice.elementDomainKey(backing, halfKind)
                != Slice.elementDomainKey(other.backing, other.halfKind)) {
            return false;
        }
        if (totalSize == 0) return true;
        if (halfKind == Slice.HALF_NONE
                && other.halfKind == Slice.HALF_NONE
                && !(backing instanceof Object[])
                && backing.getClass() == other.backing.getClass()) {
            return ErrorFormat.deepEquals(backing, other.backing);
        }
        for (int i = 0; i < totalSize; i++) {
            if (!Operators.structuralEqual(
                    Values.fromJava(getFlat(i)), Values.fromJava(other.getFlat(i)))) {
                return false;
            }
        }
        return true;
    }

    @Override
    public int hashCode() {
        int h = Arrays.hashCode(shape);
        for (int i = 0; i < totalSize; i++) {
            h = 31 * h + Values.hash(getFlat(i));
        }
        return h;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        formatAxis(sb, 0, 0);
        return sb.toString();
    }

    private void formatAxis(StringBuilder sb, int axis, int curOff) {
        sb.append('[');
        int n = shape[axis];
        int st = strides[axis];
        for (int i = 0; i < n; i++) {
            if (i > 0) sb.append(", ");
            int nextOff = curOff + i * st;
            if (axis == shape.length - 1) {
                sb.append(ErrorFormat.format(getFlat(nextOff)));
            } else {
                formatAxis(sb, axis + 1, nextOff);
            }
        }
        sb.append(']');
    }
}
