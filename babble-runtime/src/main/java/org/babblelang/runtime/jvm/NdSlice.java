package org.babblelang.runtime.jvm;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;

/**
 * Zero-copy borrowed multi-dimensional positive-strided view ({@code slice of (T, D0, ...,
 * D_{R-1})} for rank {@code R >= 2}, {@code BIP108-D4}).
 *
 * <p>Every axis stride is strictly positive ({@code strides[k] >= 1}), guaranteeing 1-to-1
 * coordinate injectivity (no self-aliasing under {@code mut}) and monotone memory addresses.
 * Strictly confined to {@code java.base}.
 */
public final class NdSlice implements Iterable<Object> {
    public final Object backing;
    public final int offset;
    private final int[] shape;
    private final int[] strides;
    private final int totalSize;
    private final boolean contiguous;
    public final byte halfKind;

    private NdSlice(
            Object backing,
            int offset,
            int[] shape,
            int[] strides,
            int totalSize,
            boolean contiguous,
            byte halfKind) {
        this.backing = backing;
        this.offset = offset;
        this.shape = shape;
        this.strides = strides;
        this.totalSize = totalSize;
        this.contiguous = contiguous;
        this.halfKind = halfKind;
    }

    public static NdSlice ofValidated(
            Object backing,
            int offset,
            int[] shape,
            int[] strides,
            boolean contiguous,
            byte halfKind) {
        if (shape.length < 2 || strides.length != shape.length) {
            throw new IllegalArgumentException("NdSlice requires rank >= 2, got " + shape.length);
        }
        for (int s : strides) {
            if (s <= 0) {
                throw new IllegalArgumentException("NdSlice stride must be positive: " + s);
            }
        }
        int total = NdArray.checkedProduct(shape);
        int effOff = total == 0 ? 0 : offset;
        return new NdSlice(backing, effOff, shape, strides, total, contiguous, halfKind);
    }

    static boolean isContiguousLayout(int[] dims, int[] strides) {
        for (int d : dims) {
            if (d == 0) {
                return true;
            }
        }
        int cur = 1;
        for (int i = dims.length - 1; i >= 0; i--) {
            if (dims[i] > 1 && strides[i] != cur) {
                return false;
            }
            cur = Math.multiplyExact(cur, Math.max(dims[i], 1));
        }
        return true;
    }

    static int[] resolveReshapeDims(int total, int[] targetDims) {
        if (targetDims == null || targetDims.length == 0) {
            throw new IllegalArgumentException("reshapeView requires rank >= 1");
        }
        int wildcard = -1;
        long knownProd = 1L;
        for (int i = 0; i < targetDims.length; i++) {
            int d = targetDims[i];
            if (d == -1) {
                if (wildcard >= 0) {
                    throw new IllegalArgumentException(
                            "At most one -1 wildcard allowed in reshapeView");
                }
                wildcard = i;
            } else if (d < 0) {
                throw new IllegalArgumentException("Negative reshapeView dimension: " + d);
            } else {
                knownProd = Math.multiplyExact(knownProd, (long) d);
            }
        }
        int[] resolved = targetDims.clone();
        if (wildcard >= 0) {
            if (knownProd == 0L || (long) total % knownProd != 0L) {
                throw new IllegalArgumentException(
                        "Cannot reshapeView size " + total + " to " + Arrays.toString(targetDims));
            }
            resolved[wildcard] = (int) ((long) total / knownProd);
        } else if (knownProd != (long) total) {
            throw new IllegalArgumentException(
                    "Cannot reshapeView size " + total + " to " + Arrays.toString(resolved));
        }
        return resolved;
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
        return contiguous;
    }

    // ---------------------------------------------------------------- element access

    public int flatIndex(int[] indices) {
        if (indices.length != shape.length) {
            throw new IllegalArgumentException(
                    "Index count mismatch: expected " + shape.length + ", got " + indices.length);
        }
        int flat = offset;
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
        return offset + i0 * strides[0] + i1 * strides[1];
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
        return offset + i0 * strides[0] + i1 * strides[1] + i2 * strides[2];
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

    // ---------------------------------------------------------------- multi-axis & structural
    // views

    /**
     * Multi-axis {@code .slice(s0, ..., s_{R-1})} / {@code .sliceMut(s0, ..., s_{R-1})} ({@code
     * BIP108-D7}). Each selector is {@code null} ({@code _} whole-axis wildcard), an {@link
     * IntRange} (sub-range keeping the axis), or a {@link Number} ({@code int} index dropping the
     * axis). Returns {@link Slice} when 1 axis remains, or {@link NdSlice} when {@code >= 2}
     * remain.
     */
    public Object sliceMulti(Object... selectors) {
        if (selectors.length == 0) {
            return this;
        }
        if (selectors.length != shape.length) {
            throw new IllegalArgumentException(
                    "slice selector count mismatch: expected "
                            + shape.length
                            + ", got "
                            + selectors.length);
        }
        int kept = 0;
        for (Object sel : selectors) {
            if (!(sel instanceof Number)) {
                kept++;
            }
        }
        if (kept == 0) {
            throw new IllegalArgumentException(
                    "slice must keep at least one axis (use .at(...) for scalar element access)");
        }
        int[] newShape = new int[kept];
        int[] newStrides = new int[kept];
        long newOffLong = offset;
        boolean anyZero = false;
        int outAx = 0;
        for (int k = 0; k < shape.length; k++) {
            Object sel = selectors[k];
            int bound = shape[k];
            int st = strides[k];
            if (sel instanceof Number num) {
                int idx = num.intValue();
                if (idx < 0 || idx >= bound) {
                    throw new ArrayIndexOutOfBoundsException(
                            "Index " + idx + " out of bounds for axis " + k + " of size " + bound);
                }
                newOffLong += (long) idx * (long) st;
            } else {
                int[] parsed = Slice.parseRangeSelector(sel, bound);
                int start = parsed[0];
                int newLen = parsed[1];
                int step = parsed[2];
                if (newLen == 0) {
                    anyZero = true;
                } else {
                    newOffLong += (long) start * (long) st;
                }
                newShape[outAx] = newLen;
                newStrides[outAx] = Math.multiplyExact(st, step);
                outAx++;
            }
        }
        int finalOff = anyZero ? 0 : Math.toIntExact(newOffLong);
        if (kept == 1) {
            return Slice.ofStrided(backing, finalOff, newShape[0], newStrides[0], halfKind);
        }
        return ofValidated(
                backing,
                finalOff,
                newShape,
                newStrides,
                isContiguousLayout(newShape, newStrides),
                halfKind);
    }

    public NdSlice sliceAxis(int axis, Object rangeOrWildcard) {
        int ax = Slice.normalizeAxis(axis, shape.length);
        if (rangeOrWildcard == null) {
            return this;
        }
        int[] parsed = Slice.parseRangeSelector(rangeOrWildcard, shape[ax]);
        int start = parsed[0];
        int newLen = parsed[1];
        int step = parsed[2];
        int[] ns = shape.clone();
        int[] nst = strides.clone();
        ns[ax] = newLen;
        nst[ax] = Math.multiplyExact(strides[ax], step);
        int newOff = (totalSize == 0 || newLen == 0) ? 0 : offset + start * strides[ax];
        return ofValidated(backing, newOff, ns, nst, isContiguousLayout(ns, nst), halfKind);
    }

    public Object select(int axis, int idx) {
        int ax = Slice.normalizeAxis(axis, shape.length);
        int bound = shape[ax];
        if (idx < 0 || idx >= bound) {
            throw new ArrayIndexOutOfBoundsException(
                    "Index " + idx + " out of bounds for length " + bound);
        }
        int newRank = shape.length - 1;
        int[] ns = new int[newRank];
        int[] nst = new int[newRank];
        boolean anyZero = false;
        for (int k = 0, j = 0; k < shape.length; k++) {
            if (k != ax) {
                ns[j] = shape[k];
                nst[j] = strides[k];
                if (ns[j] == 0) anyZero = true;
                j++;
            }
        }
        int newOff = anyZero ? 0 : offset + idx * strides[ax];
        if (newRank == 1) {
            return Slice.ofStrided(backing, newOff, ns[0], nst[0], halfKind);
        }
        return ofValidated(backing, newOff, ns, nst, isContiguousLayout(ns, nst), halfKind);
    }

    public NdSlice transpose() {
        return transpose(shape.length - 2, shape.length - 1);
    }

    public NdSlice transpose(int ax0, int ax1) {
        int a = Slice.normalizeAxis(ax0, shape.length);
        int b = Slice.normalizeAxis(ax1, shape.length);
        if (a == b) {
            return this;
        }
        int[] ns = shape.clone();
        int[] nst = strides.clone();
        int ts = ns[a];
        ns[a] = ns[b];
        ns[b] = ts;
        int tst = nst[a];
        nst[a] = nst[b];
        nst[b] = tst;
        return new NdSlice(
                backing, offset, ns, nst, totalSize, isContiguousLayout(ns, nst), halfKind);
    }

    public NdSlice permute(int... perm) {
        if (perm.length != shape.length) {
            throw new IllegalArgumentException(
                    "permute length mismatch: expected " + shape.length + ", got " + perm.length);
        }
        boolean[] seen = new boolean[shape.length];
        int[] ns = new int[shape.length];
        int[] nst = new int[shape.length];
        for (int i = 0; i < perm.length; i++) {
            int p = Slice.normalizeAxis(perm[i], shape.length);
            if (seen[p]) {
                throw new IllegalArgumentException("Duplicate axis in permute: " + p);
            }
            seen[p] = true;
            ns[i] = shape[p];
            nst[i] = strides[p];
        }
        return new NdSlice(
                backing, offset, ns, nst, totalSize, isContiguousLayout(ns, nst), halfKind);
    }

    public Slice flattenView() {
        if (!contiguous) {
            throw new IllegalStateException("flattenView requires a contiguous slice");
        }
        return Slice.ofStrided(backing, totalSize == 0 ? 0 : offset, totalSize, 1, halfKind);
    }

    public Object flattenView(int startAxis, int endAxis) {
        int s = Slice.normalizeAxis(startAxis, shape.length);
        int e = endAxis < 0 ? endAxis + shape.length : endAxis;
        e = Slice.normalizeAxis(e, shape.length);
        if (s > e) {
            throw new IllegalArgumentException("flattenView start axis " + s + " > end axis " + e);
        }
        if (s == 0 && e == shape.length - 1) {
            return flattenView();
        }
        long prod = 1L;
        for (int i = s; i <= e; i++) {
            prod = Math.multiplyExact(prod, (long) shape[i]);
        }
        int mergedDim = Math.toIntExact(prod);
        int baseStride = strides[e];
        if (prod > 0L) {
            long cur = baseStride;
            for (int i = e; i >= s; i--) {
                if (shape[i] > 1 && (long) strides[i] != cur) {
                    throw new IllegalStateException("flattenView requires contiguous axes");
                }
                cur = Math.multiplyExact(cur, Math.max(shape[i], 1));
            }
        }
        int newRank = shape.length - (e - s);
        int[] ns = new int[newRank];
        int[] nst = new int[newRank];
        int pos = 0;
        for (int i = 0; i < s; i++) {
            ns[pos] = shape[i];
            nst[pos] = strides[i];
            pos++;
        }
        ns[pos] = mergedDim;
        nst[pos] = baseStride;
        pos++;
        for (int i = e + 1; i < shape.length; i++) {
            ns[pos] = shape[i];
            nst[pos] = strides[i];
            pos++;
        }
        if (newRank == 1) {
            return Slice.ofStrided(backing, totalSize == 0 ? 0 : offset, ns[0], nst[0], halfKind);
        }
        return ofValidated(
                backing,
                totalSize == 0 ? 0 : offset,
                ns,
                nst,
                isContiguousLayout(ns, nst),
                halfKind);
    }

    public Object reshapeView(int... targetDims) {
        if (!contiguous) {
            throw new IllegalStateException("reshapeView requires a contiguous slice");
        }
        int[] resolved = resolveReshapeDims(totalSize, targetDims);
        if (resolved.length == 1) {
            return Slice.ofStrided(backing, totalSize == 0 ? 0 : offset, resolved[0], 1, halfKind);
        }
        return ofValidated(
                backing,
                totalSize == 0 ? 0 : offset,
                resolved,
                NdArray.contiguousStrides(resolved),
                true,
                halfKind);
    }

    public Tuple splitAt(int mid) {
        return splitAtAxis(0, mid);
    }

    private NdSlice sliceAxisRange(int ax, int start, int end) {
        int newLen = end - start;
        int[] ns = shape.clone();
        int[] nst = strides.clone();
        ns[ax] = newLen;
        int newOff = (totalSize == 0 || newLen == 0) ? 0 : offset + start * strides[ax];
        return ofValidated(backing, newOff, ns, nst, isContiguousLayout(ns, nst), halfKind);
    }

    public Tuple splitAtAxis(int axis, int mid) {
        int ax = Slice.normalizeAxis(axis, shape.length);
        int bound = shape[ax];
        if (mid < 0 || mid > bound) {
            throw new ArrayIndexOutOfBoundsException(
                    "Split index " + mid + " out of bounds for axis " + ax + " of size " + bound);
        }
        NdSlice left = sliceAxisRange(ax, 0, mid);
        NdSlice right = sliceAxisRange(ax, mid, bound);
        return Tuple.of(left, right);
    }

    public List<NdSlice> chunks(int chunkSize) {
        return chunksAxis(0, chunkSize);
    }

    public List<NdSlice> chunksAxis(int axis, int chunkSize) {
        int ax = Slice.normalizeAxis(axis, shape.length);
        if (chunkSize <= 0) {
            throw new IllegalArgumentException("chunkSize must be positive: " + chunkSize);
        }
        int bound = shape[ax];
        int count =
                bound == 0 ? 0 : (int) (((long) bound + (long) chunkSize - 1L) / (long) chunkSize);
        List<NdSlice> out = new ArrayList<>(count);
        for (int pos = 0; pos < bound; pos += chunkSize) {
            int end = Math.min(pos + chunkSize, bound);
            out.add(sliceAxisRange(ax, pos, end));
        }
        return out;
    }

    // ---------------------------------------------------------------- bulk ops & BLAS

    public void fill(Object val) {
        if (totalSize == 0) return;
        if (contiguous) {
            Slice.ofStrided(backing, offset, totalSize, 1, halfKind).fill(val);
            return;
        }
        fillAxis(0, offset, val);
    }

    private void fillAxis(int axis, int curOff, Object val) {
        int n = shape[axis];
        int st = strides[axis];
        if (axis == shape.length - 1) {
            Slice.ofStrided(backing, curOff, n, st, halfKind).fill(val);
            return;
        }
        for (int i = 0; i < n; i++) {
            fillAxis(axis + 1, curOff + i * st, val);
        }
    }

    public void copyTo(Object dst) {
        Object rawDst = Values.unwrap(dst);
        NdSlice dstView;
        if (rawDst instanceof NdSlice ns) {
            dstView = ns;
        } else if (rawDst instanceof NdArray nd) {
            dstView = nd.asSlice();
        } else {
            throw new IllegalArgumentException(
                    "copyTo target must be an N-D array or slice of matching rank");
        }
        if (!Arrays.equals(shape, dstView.shape)) {
            throw new IllegalArgumentException(
                    "Slice shape mismatch in copyTo: "
                            + Arrays.toString(shape)
                            + " vs "
                            + Arrays.toString(dstView.shape));
        }
        if (totalSize == 0) return;
        if (contiguous && dstView.contiguous) {
            Slice.copyStridedSpan(
                    backing,
                    offset,
                    1,
                    halfKind,
                    dstView.backing,
                    dstView.offset,
                    1,
                    dstView.halfKind,
                    totalSize);
            return;
        }
        if (backing == dstView.backing) {
            Object[] tmp = new Object[totalSize];
            readLinearBoxed(0, offset, tmp, 0);
            dstView.writeLinearBoxed(0, dstView.offset, tmp, 0);
            return;
        }
        copyAxis(0, offset, dstView, dstView.offset);
    }

    private void copyAxis(int axis, int srcOff, NdSlice dst, int dstOff) {
        int n = shape[axis];
        int sst = strides[axis];
        int dstSt = dst.strides[axis];
        if (axis == shape.length - 1) {
            Slice.copyStridedSpan(
                    backing, srcOff, sst, halfKind, dst.backing, dstOff, dstSt, dst.halfKind, n);
            return;
        }
        for (int i = 0; i < n; i++) {
            copyAxis(axis + 1, srcOff + i * sst, dst, dstOff + i * dstSt);
        }
    }

    private int readLinearBoxed(int axis, int curOff, Object[] out, int outPos) {
        int n = shape[axis];
        int st = strides[axis];
        if (axis == shape.length - 1) {
            for (int i = 0; i < n; i++) {
                out[outPos++] = Slice.readRawElem(backing, curOff + i * st, halfKind);
            }
            return outPos;
        }
        for (int i = 0; i < n; i++) {
            outPos = readLinearBoxed(axis + 1, curOff + i * st, out, outPos);
        }
        return outPos;
    }

    private int writeLinearBoxed(int axis, int curOff, Object[] in, int inPos) {
        int n = shape[axis];
        int st = strides[axis];
        if (axis == shape.length - 1) {
            for (int i = 0; i < n; i++) {
                Slice.writeRawElem(backing, curOff + i * st, halfKind, in[inPos++]);
            }
            return inPos;
        }
        for (int i = 0; i < n; i++) {
            inPos = writeLinearBoxed(axis + 1, curOff + i * st, in, inPos);
        }
        return inPos;
    }

    void copyLinearTo(Object dstBacking, int dstOff, byte dstHalf) {
        if (totalSize == 0) return;
        if (contiguous) {
            Slice.copyStridedSpan(
                    backing, offset, 1, halfKind, dstBacking, dstOff, 1, dstHalf, totalSize);
            return;
        }
        copyLinearAxisTo(0, offset, dstBacking, dstOff, dstHalf);
    }

    private int copyLinearAxisTo(
            int axis, int curOff, Object dstBacking, int dstPos, byte dstHalf) {
        int n = shape[axis];
        int st = strides[axis];
        if (axis == shape.length - 1) {
            Slice.copyStridedSpan(backing, curOff, st, halfKind, dstBacking, dstPos, 1, dstHalf, n);
            return dstPos + n;
        }
        for (int i = 0; i < n; i++) {
            dstPos = copyLinearAxisTo(axis + 1, curOff + i * st, dstBacking, dstPos, dstHalf);
        }
        return dstPos;
    }

    public NdArray toArray() {
        Class<?> comp = backing.getClass().getComponentType();
        Object out = Array.newInstance(comp, totalSize);
        copyLinearTo(out, 0, halfKind);
        ArraySupport.copyElementTag(backing, out);
        return NdArray.wrapDense(out, shape, halfKind);
    }

    public void scaleFloat(float alpha) {
        if (totalSize == 0) return;
        float[] a = (float[]) backing;
        if (contiguous) {
            Slice.scaleFloat(a, offset, totalSize, alpha);
            return;
        }
        scaleFloatAxis(0, offset, alpha);
    }

    private void scaleFloatAxis(int axis, int curOff, float alpha) {
        int n = shape[axis];
        int st = strides[axis];
        if (axis == shape.length - 1) {
            Slice.scaleFloatStrided((float[]) backing, curOff, st, n, alpha);
            return;
        }
        for (int i = 0; i < n; i++) {
            scaleFloatAxis(axis + 1, curOff + i * st, alpha);
        }
    }

    public void scaleDouble(double alpha) {
        if (totalSize == 0) return;
        double[] a = (double[]) backing;
        if (contiguous) {
            Slice.scaleDouble(a, offset, totalSize, alpha);
            return;
        }
        scaleDoubleAxis(0, offset, alpha);
    }

    private void scaleDoubleAxis(int axis, int curOff, double alpha) {
        int n = shape[axis];
        int st = strides[axis];
        if (axis == shape.length - 1) {
            Slice.scaleDoubleStrided((double[]) backing, curOff, st, n, alpha);
            return;
        }
        for (int i = 0; i < n; i++) {
            scaleDoubleAxis(axis + 1, curOff + i * st, alpha);
        }
    }

    public void axpyFloat(float alpha, NdSlice x) {
        if (!Arrays.equals(shape, x.shape)) {
            throw new IllegalArgumentException(
                    "Slice shape mismatch in axpy: "
                            + Arrays.toString(shape)
                            + " vs "
                            + Arrays.toString(x.shape));
        }
        if (totalSize == 0) return;
        if (contiguous && x.contiguous) {
            Slice.axpyFloat(
                    (float[]) backing, offset, alpha, (float[]) x.backing, x.offset, totalSize);
            return;
        }
        axpyFloatAxis(0, offset, alpha, x, x.offset);
    }

    private void axpyFloatAxis(int axis, int dstOff, float alpha, NdSlice x, int xOff) {
        int n = shape[axis];
        int dstSt = strides[axis];
        int xSt = x.strides[axis];
        if (axis == shape.length - 1) {
            Slice.axpyFloatStrided(
                    (float[]) backing, dstOff, dstSt, alpha, (float[]) x.backing, xOff, xSt, n);
            return;
        }
        for (int i = 0; i < n; i++) {
            axpyFloatAxis(axis + 1, dstOff + i * dstSt, alpha, x, xOff + i * xSt);
        }
    }

    public void axpyDouble(double alpha, NdSlice x) {
        if (!Arrays.equals(shape, x.shape)) {
            throw new IllegalArgumentException(
                    "Slice shape mismatch in axpy: "
                            + Arrays.toString(shape)
                            + " vs "
                            + Arrays.toString(x.shape));
        }
        if (totalSize == 0) return;
        if (contiguous && x.contiguous) {
            Slice.axpyDouble(
                    (double[]) backing, offset, alpha, (double[]) x.backing, x.offset, totalSize);
            return;
        }
        axpyDoubleAxis(0, offset, alpha, x, x.offset);
    }

    private void axpyDoubleAxis(int axis, int dstOff, double alpha, NdSlice x, int xOff) {
        int n = shape[axis];
        int dstSt = strides[axis];
        int xSt = x.strides[axis];
        if (axis == shape.length - 1) {
            Slice.axpyDoubleStrided(
                    (double[]) backing, dstOff, dstSt, alpha, (double[]) x.backing, xOff, xSt, n);
            return;
        }
        for (int i = 0; i < n; i++) {
            axpyDoubleAxis(axis + 1, dstOff + i * dstSt, alpha, x, xOff + i * xSt);
        }
    }

    public void gerFloat(float alpha, Slice x, Slice y) {
        SliceBlas.gerFloat(this, alpha, x, y);
    }

    public void gerDouble(double alpha, Slice x, Slice y) {
        SliceBlas.gerDouble(this, alpha, x, y);
    }

    public void gemmFloat(float alpha, NdSlice a, NdSlice b, float beta) {
        SliceBlas.gemmFloat(this, alpha, a, b, beta);
    }

    public void gemmDouble(double alpha, NdSlice a, NdSlice b, double beta) {
        SliceBlas.gemmDouble(this, alpha, a, b, beta);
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
        if (!(o instanceof NdSlice other)) return false;
        if (!Arrays.equals(shape, other.shape)) return false;
        if (Slice.elementDomainKey(backing, halfKind)
                != Slice.elementDomainKey(other.backing, other.halfKind)) {
            return false;
        }
        if (totalSize == 0) return true;
        return equalsAxis(0, offset, other, other.offset);
    }

    private boolean equalsAxis(int axis, int offA, NdSlice other, int offB) {
        int n = shape[axis];
        int stA = strides[axis];
        int stB = other.strides[axis];
        if (axis == shape.length - 1) {
            return Slice.ofStrided(backing, offA, n, stA, halfKind)
                    .equals(Slice.ofStrided(other.backing, offB, n, stB, other.halfKind));
        }
        for (int i = 0; i < n; i++) {
            if (!equalsAxis(axis + 1, offA + i * stA, other, offB + i * stB)) {
                return false;
            }
        }
        return true;
    }

    @Override
    public int hashCode() {
        int h = Arrays.hashCode(shape);
        return hashAxis(0, offset, h);
    }

    private int hashAxis(int axis, int curOff, int h) {
        int n = shape[axis];
        int st = strides[axis];
        if (axis == shape.length - 1) {
            for (int i = 0; i < n; i++) {
                h = 31 * h + Values.hash(Slice.readRawElem(backing, curOff + i * st, halfKind));
            }
            return h;
        }
        for (int i = 0; i < n; i++) {
            h = hashAxis(axis + 1, curOff + i * st, h);
        }
        return h;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        formatAxis(sb, 0, offset);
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
                sb.append(ErrorFormat.format(Slice.readRawElem(backing, nextOff, halfKind)));
            } else {
                formatAxis(sb, axis + 1, nextOff);
            }
        }
        sb.append(']');
    }
}
