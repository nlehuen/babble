package org.babblelang.runtime.jvm;

import java.lang.reflect.Array;
import java.util.List;
import java.util.Set;
import org.babblelang.common.CallSite;

/**
 * Uniform runtime dispatch helpers shared by the parse-tree interpreter and compiled JVM bytecode
 * for multi-dimensional {@code array} ({@link NdArray} / 1-D JVM array) and strided {@code slice}
 * ({@link NdSlice} / {@link Slice}) operations ({@code BIP108}). Strictly {@code java.base}-only.
 */
public final class NdSeqRuntime {
    private NdSeqRuntime() {}

    public static Object allocInitFn(
            Class<?> componentType,
            byte halfKind,
            String babbleTypeId,
            String babbleDisplay,
            Set<String> babbleConforms,
            int babbleNestedDims,
            int[] dims,
            Object fnObj) {
        Object out =
                babbleTypeId != null
                        ? NdArray.ofBabbleDims(
                                babbleTypeId, babbleDisplay, babbleConforms, babbleNestedDims, dims)
                        : NdArray.ofDims(componentType, halfKind, dims);
        int total = out instanceof NdArray nd ? nd.size() : Array.getLength(out);
        if (total == 0) {
            return out;
        }
        Callable fn = Calls.callable(fnObj, new CallSite("<array>", 0, "init", null));
        Object[] coordArgs = new Object[dims.length];
        int[] coords = new int[dims.length];
        for (int flat = 0; flat < total; flat++) {
            for (int k = 0; k < dims.length; k++) {
                coordArgs[k] = Integer.valueOf(coords[k]);
            }
            Object val = fn.call(coordArgs, null, new CallSite("<array>", 0, "init", null));
            if (out instanceof NdArray nd) {
                nd.setFlat(flat, val);
            } else {
                ArraySupport.set(out, flat, val);
            }
            for (int k = dims.length - 1; k >= 0; k--) {
                coords[k]++;
                if (coords[k] < dims[k]) {
                    break;
                }
                coords[k] = 0;
            }
        }
        return out;
    }

    public static Object allocStaticOrInit(
            Class<?> componentType,
            byte halfKind,
            String babbleTypeId,
            String babbleDisplay,
            Set<String> babbleConforms,
            int babbleNestedDims,
            int[] dims,
            boolean hasInit,
            Object initVal) {
        if (babbleTypeId != null) {
            Object out =
                    NdArray.ofBabbleDims(
                            babbleTypeId, babbleDisplay, babbleConforms, babbleNestedDims, dims);
            if (hasInit) {
                fill(out, initVal);
            }
            return out;
        }
        return hasInit
                ? NdArray.ofInit(componentType, halfKind, initVal, dims)
                : NdArray.ofDims(componentType, halfKind, dims);
    }

    public static Object allocShapedOf(
            Class<?> componentType,
            byte halfKind,
            String babbleTypeId,
            String babbleDisplay,
            Set<String> babbleConforms,
            int babbleNestedDims,
            int[] dims,
            Object[] elements) {
        return babbleTypeId != null
                ? NdArray.ofBabbleFlat(
                        babbleTypeId,
                        babbleDisplay,
                        babbleConforms,
                        babbleNestedDims,
                        dims,
                        elements)
                : NdArray.ofFlat(componentType, halfKind, dims, elements);
    }

    public static int rank(Object seq) {
        Object raw = Values.unwrap(seq);
        if (raw instanceof NdArray nd) return nd.rank();
        if (raw instanceof NdSlice ns) return ns.rank();
        if (raw instanceof Slice) return 1;
        if (raw != null && raw.getClass().isArray()) return 1;
        throw new IllegalArgumentException("Not an array or slice: " + Types.describe(seq));
    }

    public static int size(Object seq) {
        Object raw = Values.unwrap(seq);
        if (raw instanceof NdArray nd) return nd.size();
        if (raw instanceof NdSlice ns) return ns.size();
        if (raw instanceof Slice sl) return sl.size();
        return Array.getLength(raw);
    }

    public static int dim(Object seq, int axis) {
        Object raw = Values.unwrap(seq);
        if (raw instanceof NdArray nd) return nd.dim(axis);
        if (raw instanceof NdSlice ns) return ns.dim(axis);
        if (raw instanceof Slice sl) {
            Slice.normalizeAxis(axis, 1);
            return sl.length;
        }
        Slice.normalizeAxis(axis, 1);
        return Array.getLength(raw);
    }

    /** The array that holds the elements of {@code seq}. */
    public static Object rawData(Object seq) {
        Object raw = Values.unwrap(seq);
        if (raw instanceof NdArray nd) return nd.backing;
        if (raw instanceof NdSlice ns) return ns.backing;
        if (raw instanceof Slice sl) return sl.backing;
        return raw;
    }

    /** The array that holds just the elements of {@code seq} if its shape is {@code shape}. */
    public static Object wholeData(Object seq, int[] shape) {
        Object raw = Values.unwrap(seq);
        if (!isContiguous(raw) || rawOffset(raw) != 0 || rank(raw) != shape.length) {
            return null;
        }
        for (int k = 0; k < shape.length; k++) {
            if (dim(raw, k) != shape[k]) {
                return null;
            }
        }
        Object data = rawData(raw);
        return Array.getLength(data) == size(raw) ? data : null;
    }

    /** The place of the first element of {@code seq} in {@link #rawData}. */
    public static int rawOffset(Object seq) {
        Object raw = Values.unwrap(seq);
        if (raw instanceof NdSlice ns) return ns.offset;
        return raw instanceof Slice sl ? sl.offset : 0;
    }

    /** The distance in {@link #rawData} between neighbours on {@code axis}. */
    public static int rawStride(Object seq, int axis) {
        Object raw = Values.unwrap(seq);
        if (raw instanceof NdArray nd) return nd.strides[axis];
        if (raw instanceof NdSlice ns) return ns.strides[axis];
        return raw instanceof Slice sl ? sl.stride : 1;
    }

    /**
     * Throws what a failed bounds check of an array or slice throws.
     *
     * @param what 0 for an element, 1 for an index on an axis, 2 for a range, 3 for a range that
     *     contains its end
     * @param more the axis, or the end of the range
     */
    public static void raiseBounds(int what, int from, int bound, int more) {
        throw new ArrayIndexOutOfBoundsException(
                switch (what) {
                    case 0 -> "Index " + from + " out of bounds for length " + bound;
                    case 1 ->
                            "Index "
                                    + from
                                    + " out of bounds for axis "
                                    + more
                                    + " of size "
                                    + bound;
                    default ->
                            "Slice range ["
                                    + from
                                    + ", "
                                    + (what == 3 ? more + 1L : more)
                                    + ") out of bounds for length "
                                    + bound;
                });
    }

    public static int[] shape(Object seq) {
        Object raw = Values.unwrap(seq);
        if (raw instanceof NdArray nd) return nd.shape();
        if (raw instanceof NdSlice ns) return ns.shape();
        if (raw instanceof Slice sl) return new int[] {sl.length};
        return new int[] {Array.getLength(raw)};
    }

    public static boolean isContiguous(Object seq) {
        Object raw = Values.unwrap(seq);
        if (raw instanceof NdArray) return true;
        if (raw instanceof NdSlice ns) return ns.isContiguous();
        if (raw instanceof Slice sl) return sl.isContiguous();
        return true;
    }

    public static Object asSlice(Object seq) {
        Object raw = Values.unwrap(seq);
        if (raw instanceof NdArray nd) return nd.asSlice();
        if (raw instanceof NdSlice ns) return ns;
        if (raw instanceof Slice sl) return sl;
        return Slice.ofArray(raw);
    }

    public static Object at(Object seq, int... indices) {
        Object raw = Values.unwrap(seq);
        if (raw instanceof NdArray nd) return nd.get(indices);
        if (raw instanceof NdSlice ns) return ns.get(indices);
        if (indices.length != 1) {
            throw new IllegalArgumentException(
                    "Index count mismatch: expected 1, got " + indices.length);
        }
        if (raw instanceof Slice sl) return sl.get(indices[0]);
        return ArraySupport.get(raw, indices[0]);
    }

    public static Object set(Object seq, int[] indices, Object value) {
        Object raw = Values.unwrap(seq);
        if (raw instanceof NdArray nd) return nd.set(indices, value);
        if (raw instanceof NdSlice ns) return ns.set(indices, value);
        if (indices.length != 1) {
            throw new IllegalArgumentException(
                    "Index count mismatch: expected 1, got " + indices.length);
        }
        if (raw instanceof Slice sl) {
            sl.set(indices[0], value);
            return null;
        }
        ArraySupport.set(raw, indices[0], value);
        return null;
    }

    public static Object sliceMulti(Object seq, Object... selectors) {
        Object raw = Values.unwrap(seq);
        if (raw instanceof NdArray nd) return nd.sliceMulti(selectors);
        if (raw instanceof NdSlice ns) return ns.sliceMulti(selectors);
        if (selectors.length != 1) {
            throw new IllegalArgumentException(
                    "slice selector count mismatch: expected 1, got " + selectors.length);
        }
        if (selectors[0] instanceof Number) {
            throw new IllegalArgumentException(
                    "slice must keep at least one axis (use .at(...) for scalar element access)");
        }
        Slice base = raw instanceof Slice sl ? sl : Slice.ofArray(raw);
        return base.subRangeObj(selectors[0]);
    }

    /** What a loop over the first axis visits: an element of a 1-D sequence, else a view. */
    public static Object crossSection(Object seq, int idx) {
        Object raw = Values.unwrap(seq);
        if (raw instanceof Slice sl) return sl.get(idx);
        if (raw.getClass().isArray()) return ArraySupport.get(raw, idx);
        return select(raw, 0, idx);
    }

    public static Object sliceAxis(Object seq, int axis, Object rangeOrWildcard) {
        Object raw = Values.unwrap(seq);
        if (raw instanceof NdArray nd) return nd.sliceAxis(axis, rangeOrWildcard);
        if (raw instanceof NdSlice ns) return ns.sliceAxis(axis, rangeOrWildcard);
        Slice base = raw instanceof Slice sl ? sl : Slice.ofArray(raw);
        return base.sliceAxis(axis, rangeOrWildcard);
    }

    public static Object select(Object seq, int axis, int idx) {
        Object raw = Values.unwrap(seq);
        if (raw instanceof NdArray nd) return nd.select(axis, idx);
        if (raw instanceof NdSlice ns) return ns.select(axis, idx);
        throw new IllegalArgumentException("select requires rank >= 2 (use .at(i) on 1-D)");
    }

    public static Object transpose(Object seq) {
        Object raw = Values.unwrap(seq);
        if (raw instanceof NdArray nd) return nd.transpose();
        if (raw instanceof NdSlice ns) return ns.transpose();
        throw new IllegalArgumentException("transpose requires rank >= 2");
    }

    public static Object transpose(Object seq, int ax0, int ax1) {
        Object raw = Values.unwrap(seq);
        if (raw instanceof NdArray nd) return nd.transpose(ax0, ax1);
        if (raw instanceof NdSlice ns) return ns.transpose(ax0, ax1);
        Slice.normalizeAxis(ax0, 1);
        Slice.normalizeAxis(ax1, 1);
        return raw instanceof Slice sl ? sl : Slice.ofArray(raw);
    }

    public static Object permute(Object seq, int... perm) {
        Object raw = Values.unwrap(seq);
        if (raw instanceof NdArray nd) return nd.permute(perm);
        if (raw instanceof NdSlice ns) return ns.permute(perm);
        Slice base = raw instanceof Slice sl ? sl : Slice.ofArray(raw);
        return base.permute(perm);
    }

    public static Object flattenView(Object seq, int startAxis, int endAxis) {
        Object raw = Values.unwrap(seq);
        if (raw instanceof NdArray nd) {
            return endAxis < 0 && startAxis == 0
                    ? nd.flattenView()
                    : nd.flattenView(startAxis, endAxis);
        }
        if (raw instanceof NdSlice ns) {
            return endAxis < 0 && startAxis == 0
                    ? ns.flattenView()
                    : ns.flattenView(startAxis, endAxis);
        }
        Slice base = raw instanceof Slice sl ? sl : Slice.ofArray(raw);
        Slice.normalizeAxis(startAxis, 1);
        if (endAxis != -1) {
            Slice.normalizeAxis(endAxis, 1);
        }
        return base.flattenView();
    }

    public static Object reshapeView(Object seq, int... targetDims) {
        Object raw = Values.unwrap(seq);
        if (raw instanceof NdArray nd) return nd.reshapeView(targetDims);
        if (raw instanceof NdSlice ns) return ns.reshapeView(targetDims);
        if (raw instanceof Slice sl) return sl.reshapeView(targetDims);
        return Slice.reshapeArrayView(raw, targetDims);
    }

    public static Tuple splitAt(Object seq, int axis, int mid) {
        Object raw = Values.unwrap(seq);
        if (raw instanceof NdArray nd) return nd.splitAtAxis(axis, mid);
        if (raw instanceof NdSlice ns) return ns.splitAtAxis(axis, mid);
        Slice.normalizeAxis(axis, 1);
        if (raw instanceof Slice sl) return sl.splitAt(mid);
        return Slice.splitArrayAt(raw, mid);
    }

    public static List<?> chunks(Object seq, int axis, int chunkSize) {
        Object raw = Values.unwrap(seq);
        if (raw instanceof NdArray nd) return nd.chunksAxis(axis, chunkSize);
        if (raw instanceof NdSlice ns) return ns.chunksAxis(axis, chunkSize);
        Slice.normalizeAxis(axis, 1);
        if (raw instanceof Slice sl) return sl.chunks(chunkSize);
        return Slice.chunksOfArray(raw, chunkSize);
    }

    public static void fill(Object seq, Object val) {
        Object raw = Values.unwrap(seq);
        if (raw instanceof NdArray nd) {
            nd.fill(val);
            return;
        }
        if (raw instanceof NdSlice ns) {
            ns.fill(val);
            return;
        }
        if (raw instanceof Slice sl) {
            sl.fill(val);
            return;
        }
        int len = Array.getLength(raw);
        if (len > 0) {
            ArraySupport.fillRangeAny(raw, 0, len, val);
        }
    }

    public static Object copyOf(Object seq) {
        Object raw = Values.unwrap(seq);
        if (raw instanceof NdArray nd) return nd.copyOf();
        return ArraySupport.copyOfAny(raw, Array.getLength(raw), true);
    }

    public static void copyTo(Object seq, Object dst) {
        Object raw = Values.unwrap(seq);
        if (raw instanceof NdArray nd) {
            nd.copyTo(dst);
            return;
        }
        if (raw instanceof NdSlice ns) {
            ns.copyTo(dst);
            return;
        }
        Slice src = raw instanceof Slice sl ? sl : Slice.ofArray(raw);
        src.copyTo(dst);
    }

    public static Object toArray(Object seq) {
        Object raw = Values.unwrap(seq);
        if (raw instanceof NdSlice ns) return ns.toArray();
        return ((Slice) raw).toArray();
    }

    public static Slice toSlice1D(Object seq) {
        Object raw = Values.unwrap(seq);
        if (raw instanceof Slice sl) {
            return sl;
        }
        if (raw instanceof NdArray || raw instanceof NdSlice) {
            throw new IllegalArgumentException("Expected 1-D slice or array, got N-D sequence");
        }
        return Slice.ofArray(raw);
    }

    public static NdSlice toNdSlice(Object seq) {
        Object raw = Values.unwrap(seq);
        if (raw instanceof NdSlice ns) {
            return ns;
        }
        if (raw instanceof NdArray nd) {
            return nd.asSlice();
        }
        if (raw instanceof Slice sl) {
            return NdSlice.ofValidated(
                    sl.backing,
                    sl.offset,
                    new int[] {sl.length},
                    new int[] {sl.stride},
                    sl.isContiguous(),
                    sl.halfKind);
        }
        Slice s1 = Slice.ofArray(raw);
        return NdSlice.ofValidated(
                s1.backing, 0, new int[] {s1.length}, new int[] {1}, true, Slice.HALF_NONE);
    }

    public static float dotFloat(Object a, Object b) {
        return toSlice1D(a).dotFloat(toSlice1D(b));
    }

    public static double dotDouble(Object a, Object b) {
        return toSlice1D(a).dotDouble(toSlice1D(b));
    }

    public static void scaleFloat(Object seq, float alpha) {
        Object raw = Values.unwrap(seq);
        if (raw instanceof NdSlice ns) {
            ns.scaleFloat(alpha);
        } else {
            toSlice1D(raw).scaleFloat(alpha);
        }
    }

    public static void scaleDouble(Object seq, double alpha) {
        Object raw = Values.unwrap(seq);
        if (raw instanceof NdSlice ns) {
            ns.scaleDouble(alpha);
        } else {
            toSlice1D(raw).scaleDouble(alpha);
        }
    }

    public static void axpyFloat(Object dst, float alpha, Object x) {
        Object rd = Values.unwrap(dst);
        if (rd instanceof NdSlice ns) {
            ns.axpyFloat(alpha, toNdSlice(x));
        } else {
            toSlice1D(rd).axpyFloat(alpha, toSlice1D(x));
        }
    }

    public static void axpyDouble(Object dst, double alpha, Object x) {
        Object rd = Values.unwrap(dst);
        if (rd instanceof NdSlice ns) {
            ns.axpyDouble(alpha, toNdSlice(x));
        } else {
            toSlice1D(rd).axpyDouble(alpha, toSlice1D(x));
        }
    }

    public static Object withDims(Object seq, Object fn) {
        return ((Callable) fn)
                .call(
                        new Object[] {seq},
                        null,
                        new CallSite("<seq>", 0, "withDims", new String[] {"x"}));
    }
}
