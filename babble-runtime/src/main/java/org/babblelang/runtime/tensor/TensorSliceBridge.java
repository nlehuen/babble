package org.babblelang.runtime.tensor;

import java.lang.reflect.Array;
import java.util.Arrays;
import org.babblelang.runtime.jvm.BFloat16;
import org.babblelang.runtime.jvm.Float16;
import org.babblelang.runtime.jvm.NdArray;
import org.babblelang.runtime.jvm.NdSlice;
import org.babblelang.runtime.jvm.Range;
import org.babblelang.runtime.jvm.Slice;
import org.babblelang.runtime.jvm.Values;

/**
 * Two-way zero-copy runtime bridge between {@link Tensor} and {@link Slice} / {@link NdSlice} /
 * {@link NdArray} plus strict fail-fast {@code BIP108-D6}/{@code D7} indexing and multi-axis
 * slicing.
 *
 * <p>Strictly {@code java.base}-only.
 */
final class TensorSliceBridge {
    private static final int DEQUANT_CHUNK = 256;
    private static final ThreadLocal<float[]> DEQUANT_SCRATCH =
            ThreadLocal.withInitial(() -> new float[DEQUANT_CHUNK]);

    private TensorSliceBridge() {}

    static byte halfKindOf(DType dtype) {
        if (dtype == DType.FLOAT16) return Slice.HALF_F16;
        if (dtype == DType.BFLOAT16) return Slice.HALF_BF16;
        return Slice.HALF_NONE;
    }

    /**
     * Zero-copy forward coercion from {@code array of (DType, Shape...)} (1-D JVM array or {@link
     * NdArray}) into {@link Tensor} ({@code BIP108-D2}).
     */
    static Tensor fromArrayCoerce(DType dtype, Object arrOrNd) {
        Object raw = Values.unwrap(arrOrNd);
        if (raw == null) {
            throw new NullPointerException("Cannot coerce null array to tensor");
        }
        if (raw instanceof NdArray nd) {
            TensorStorage s = TensorStorage.wrapDenseArray(dtype, nd.backing);
            int[] sh = nd.shape();
            return new Tensor(s, 0L, sh, Tensor.contiguousStrides(sh), true, false);
        }
        int len = Array.getLength(raw);
        if (dtype == DType.FLOAT16 && raw instanceof Float16[] fa) {
            TensorStorage s = TensorStorage.allocateDense(DType.FLOAT16, len);
            short[] dst = s.shortArray();
            for (int i = 0; i < len; i++) {
                dst[i] = fa[i].rawBits();
            }
            return new Tensor(s, 0L, new int[] {len}, new long[] {1L}, true, false);
        }
        if (dtype == DType.BFLOAT16 && raw instanceof BFloat16[] ba) {
            TensorStorage s = TensorStorage.allocateDense(DType.BFLOAT16, len);
            short[] dst = s.shortArray();
            for (int i = 0; i < len; i++) {
                dst[i] = ba[i].rawBits();
            }
            return new Tensor(s, 0L, new int[] {len}, new long[] {1L}, true, false);
        }
        TensorStorage s = TensorStorage.wrapDenseArray(dtype, raw);
        return new Tensor(s, 0L, new int[] {len}, new long[] {1L}, true, false);
    }

    /**
     * Zero-copy forward coercion from {@code slice of (DType, Shape...)} ({@link Slice} or {@link
     * NdSlice}) into a borrowed {@link Tensor} view ({@code BIP108-D2}).
     */
    static Tensor fromSliceCoerce(DType dtype, Object sliceOrNd) {
        Object raw = Values.unwrap(sliceOrNd);
        if (raw == null) {
            throw new NullPointerException("Cannot coerce null slice to tensor");
        }
        if (raw instanceof Slice sl) {
            if (dtype == DType.FLOAT16
                    && sl.halfKind == Slice.HALF_NONE
                    && sl.backing instanceof Float16[] fa) {
                TensorStorage s = TensorStorage.allocateDense(DType.FLOAT16, sl.length);
                short[] dst = s.shortArray();
                for (int i = 0, p = sl.offset; i < sl.length; i++, p += sl.stride) {
                    dst[i] = fa[p].rawBits();
                }
                return new Tensor(s, 0L, new int[] {sl.length}, new long[] {1L}, true, true);
            }
            if (dtype == DType.BFLOAT16
                    && sl.halfKind == Slice.HALF_NONE
                    && sl.backing instanceof BFloat16[] ba) {
                TensorStorage s = TensorStorage.allocateDense(DType.BFLOAT16, sl.length);
                short[] dst = s.shortArray();
                for (int i = 0, p = sl.offset; i < sl.length; i++, p += sl.stride) {
                    dst[i] = ba[p].rawBits();
                }
                return new Tensor(s, 0L, new int[] {sl.length}, new long[] {1L}, true, true);
            }
            TensorStorage s = TensorStorage.wrapDenseArray(dtype, sl.backing);
            return new Tensor(
                    s,
                    sl.offset,
                    new int[] {sl.length},
                    new long[] {sl.stride},
                    sl.isContiguous(),
                    true);
        }
        if (raw instanceof NdSlice ns) {
            TensorStorage s = TensorStorage.wrapDenseArray(dtype, ns.backing);
            int[] sh = ns.shape();
            long[] st = new long[sh.length];
            for (int i = 0; i < sh.length; i++) {
                st[i] = ns.stride(i);
            }
            return new Tensor(s, ns.offset, sh, st, ns.isContiguous(), true);
        }
        throw new TensorShapeException("Expected Slice or NdSlice to coerce to tensor");
    }

    /**
     * Reverse zero-copy {@code t.asSlice(): slice? of (DType, Shape...)} ({@code BIP108-D2}):
     * returns a {@link Slice} (rank 1) or {@link NdSlice} (rank {@code >= 2}) when {@code t} is
     * backed by unquantized host {@code DENSE_ARRAY} storage with strictly positive strides, or
     * {@code null} otherwise.
     */
    static Object asSlice(Tensor t) {
        int[] sh = t.shapeInternal();
        if (sh.length == 0) {
            return null;
        }
        TensorStorage st = t.storage();
        if (!st.isMutableDenseArray() || !st.hasHostArray()) {
            return null;
        }
        long off = t.offset();
        if (off < 0L || off > (long) Integer.MAX_VALUE) {
            return null;
        }
        long[] tStrides = t.stridesInternal();
        for (long s : tStrides) {
            if (s <= 0L || s > (long) Integer.MAX_VALUE) {
                return null;
            }
        }
        byte hk = halfKindOf(t.dtype());
        Object backing = st.backingArray();
        if (sh.length == 1) {
            return Slice.ofStrided(backing, (int) off, sh[0], (int) tStrides[0], hk);
        }
        int[] intStrides = new int[sh.length];
        for (int i = 0; i < sh.length; i++) {
            intStrides[i] = (int) tStrides[i];
        }
        return NdSlice.ofValidated(
                backing, (int) off, sh.clone(), intStrides, t.isContiguous(), hk);
    }

    /**
     * Shaped {@code t.toArray()} ({@code BIP108-D3}): returns a 1-D primitive/half-float array for
     * rank-1 tensors and an {@link NdArray} for rank {@code >= 2} tensors.
     */
    static Object toShapedArray(Tensor t) {
        int[] sh = t.shapeInternal();
        if (sh.length <= 1) {
            return t.toFlatArray();
        }
        long totalLong = t.size();
        if (totalLong > (long) Integer.MAX_VALUE) {
            throw new TensorShapeException("Tensor size exceeds array capacity: " + totalLong);
        }
        int total = (int) totalLong;
        DType dt = t.dtype();
        byte hk = halfKindOf(dt);
        if (hk != Slice.HALF_NONE) {
            short[] out = new short[total];
            copyHalfBitsFlat(t, out);
            return NdArray.wrapDense(out, sh, hk);
        }
        Object flat = t.toFlatArray();
        return NdArray.wrapDense(flat, sh, Slice.HALF_NONE);
    }

    private static void copyHalfBitsFlat(Tensor t, short[] out) {
        int total = out.length;
        if (total == 0) return;
        TensorStorage storage = t.storage();
        if (t.isContiguous() && storage.isMutableDenseArray()) {
            System.arraycopy(storage.shortArray(), (int) t.offset(), out, 0, total);
            return;
        }
        int[] shape = t.shapeInternal();
        long[] strides = t.stridesInternal();
        long off = t.offset();
        long[] coords = new long[shape.length];
        boolean f16 = t.dtype() == DType.FLOAT16;
        for (int i = 0; i < total; i++) {
            Object v = storage.getBoxed(JvmCpuTensorBackend.flatOffset(coords, strides, off));
            out[i] = f16 ? ((Float16) v).rawBits() : ((BFloat16) v).rawBits();
            JvmCpuTensorBackend.incrementCoords(coords, shape);
        }
    }

    /**
     * Streaming zero-intermediate-allocation {@code t.copyTo(dst)} into any matching-shape {@link
     * Slice}, {@link NdSlice}, {@link NdArray}, or 1-D JVM array ({@code BIP108-D2}).
     */
    static void copyToSlice(Tensor t, Object dstObj) {
        Object raw = Values.unwrap(dstObj);
        if (raw == null) {
            throw new NullPointerException("Cannot copy tensor to null slice");
        }
        int[] sh = t.shapeInternal();
        if (raw instanceof Slice sl) {
            if (sh.length != 1 || sh[0] != sl.length) {
                throw new TensorShapeException(
                        "Tensor.copyTo shape mismatch: tensor "
                                + Arrays.toString(sh)
                                + " vs slice ["
                                + sl.length
                                + "]");
            }
            copy1DToSlice(t, sl);
            return;
        }
        if (raw.getClass().isArray()) {
            int len = Array.getLength(raw);
            if (sh.length != 1 || sh[0] != len) {
                throw new TensorShapeException(
                        "Tensor.copyTo shape mismatch: tensor "
                                + Arrays.toString(sh)
                                + " vs array ["
                                + len
                                + "]");
            }
            t.copyTo(raw, 0);
            return;
        }
        NdSlice dst;
        if (raw instanceof NdSlice ns) {
            dst = ns;
        } else if (raw instanceof NdArray nd) {
            dst = nd.asSlice();
        } else {
            throw new IllegalArgumentException(
                    "Tensor.copyTo target must be a slice or array, got " + raw.getClass());
        }
        if (sh.length != dst.rank()) {
            throw new TensorShapeException(
                    "Tensor.copyTo rank mismatch: tensor "
                            + Arrays.toString(sh)
                            + " vs slice rank "
                            + dst.rank());
        }
        for (int i = 0; i < sh.length; i++) {
            if (sh[i] != dst.dim(i)) {
                throw new TensorShapeException(
                        "Tensor.copyTo shape mismatch on axis "
                                + i
                                + ": tensor "
                                + sh[i]
                                + " vs slice "
                                + dst.dim(i));
            }
        }
        if (dst.size() == 0) {
            return;
        }
        if (dst.isContiguous() && dst.halfKind == Slice.HALF_NONE) {
            t.copyTo(dst.backing, dst.offset);
            return;
        }
        copyNdAxis(t, 0, t.offset(), dst, dst.offset);
    }

    private static void copyNdAxis(Tensor t, int axis, long tOff, NdSlice dst, int dOff) {
        int[] sh = t.shapeInternal();
        long[] tSt = t.stridesInternal();
        int n = sh[axis];
        long ts = tSt[axis];
        int ds = dst.stride(axis);
        if (axis == sh.length - 1) {
            copy1DSpan(t.storage(), t.dtype(), tOff, ts, dst.backing, dOff, ds, dst.halfKind, n);
            return;
        }
        for (int i = 0; i < n; i++) {
            copyNdAxis(t, axis + 1, tOff + (long) i * ts, dst, dOff + i * ds);
        }
    }

    private static void copy1DToSlice(Tensor t, Slice sl) {
        int n = sl.length;
        if (n == 0) return;
        if (sl.stride == 1 && sl.halfKind == Slice.HALF_NONE) {
            t.copyTo(sl.backing, sl.offset);
            return;
        }
        copy1DSpan(
                t.storage(),
                t.dtype(),
                t.offset(),
                t.stridesInternal()[0],
                sl.backing,
                sl.offset,
                sl.stride,
                sl.halfKind,
                n);
    }

    private static void copy1DSpan(
            TensorStorage storage,
            DType dt,
            long srcOff,
            long srcStride,
            Object dstBack,
            int dstOff,
            int dstStride,
            byte dstHalf,
            int n) {
        if (n == 0) return;
        // Fast block-dequantized path into strided float[] slice (e.g. tokenEmbd row -> xBuf col)
        if (dt == DType.FLOAT
                && srcStride == 1L
                && storage.format().isMmap()
                && dstBack instanceof float[] out) {
            if (dstStride == 1) {
                QuantizationKernels.dequantizeRow(
                        storage.mapped(),
                        storage.mappedByteOffset(),
                        storage.format(),
                        srcOff,
                        n,
                        out,
                        dstOff);
                return;
            }
            float[] scratch = DEQUANT_SCRATCH.get();
            int pos = 0;
            while (pos < n) {
                int chunk = Math.min(DEQUANT_CHUNK, n - pos);
                QuantizationKernels.dequantizeRow(
                        storage.mapped(),
                        storage.mappedByteOffset(),
                        storage.format(),
                        srcOff + pos,
                        chunk,
                        scratch,
                        0);
                int dp = dstOff + pos * dstStride;
                for (int i = 0; i < chunk; i++, dp += dstStride) {
                    out[dp] = scratch[i];
                }
                pos += chunk;
            }
            return;
        }
        if (dt == DType.FLOAT && dstBack instanceof float[] out) {
            for (int i = 0, dp = dstOff; i < n; i++, dp += dstStride) {
                out[dp] = storage.getFloat(srcOff + (long) i * srcStride);
            }
            return;
        }
        if (dt == DType.DOUBLE && dstBack instanceof double[] out) {
            for (int i = 0, dp = dstOff; i < n; i++, dp += dstStride) {
                out[dp] = storage.getDouble(srcOff + (long) i * srcStride);
            }
            return;
        }
        if (dt == DType.INT && dstBack instanceof int[] out) {
            for (int i = 0, dp = dstOff; i < n; i++, dp += dstStride) {
                out[dp] = (int) storage.getLong(srcOff + (long) i * srcStride);
            }
            return;
        }
        Slice tmpDst = Slice.ofStrided(dstBack, dstOff, n, dstStride, dstHalf);
        for (int i = 0; i < n; i++) {
            tmpDst.set(i, storage.getBoxed(srcOff + (long) i * srcStride));
        }
    }

    // ---------------------------------------------------------------- strict BIP108-D6/D7 indexing

    static long strictFlatIndex(Tensor t, int[] indices) {
        int[] shape = t.shapeInternal();
        if (indices.length != shape.length) {
            throw new TensorShapeException(
                    "at index count mismatch: expected "
                            + shape.length
                            + ", got "
                            + indices.length);
        }
        long[] strides = t.stridesInternal();
        long flat = t.offset();
        for (int k = 0; k < shape.length; k++) {
            int idx = indices[k];
            if (idx < 0 || idx >= shape[k]) {
                throw new IndexOutOfBoundsException(
                        "Index " + idx + " out of bounds for axis " + k + " of size " + shape[k]);
            }
            flat += (long) idx * strides[k];
        }
        return flat;
    }

    static int[] parseStrictRange(Object selector, int bound) {
        if (selector == null) {
            return new int[] {0, bound, 1};
        }
        if (!(selector instanceof Range<?> r) || !r.isIntProgression()) {
            throw new TensorShapeException("Expected range selector in slice, got " + selector);
        }
        if (r.descending()) {
            throw new IllegalArgumentException("Reversed range is not allowed in slice: " + r);
        }
        int step = r.intStep();
        if (step <= 0) {
            throw new IllegalArgumentException("Slice step must be positive: " + step);
        }
        int start = r.startInt();
        long endLong = r.inclusive() ? (long) r.endInt() + 1L : (long) r.endInt();
        if (start < 0 || endLong < (long) start || endLong > (long) bound) {
            throw new IndexOutOfBoundsException(
                    "Slice range ["
                            + start
                            + ", "
                            + endLong
                            + ") out of bounds for axis size "
                            + bound);
        }
        int end = (int) endLong;
        int span = end - start;
        int newLen = span == 0 ? 0 : (int) (((long) span + (long) step - 1L) / (long) step);
        return new int[] {start, newLen, step};
    }

    static Tensor sliceRangeStrict(Tensor t, int axis, Object rangeOrNull) {
        int[] shape = t.shapeInternal();
        int ax = Tensor.normalizeAxis(axis, shape.length);
        if (rangeOrNull == null) {
            return t;
        }
        int[] parsed = parseStrictRange(rangeOrNull, shape[ax]);
        int start = parsed[0];
        int newLen = parsed[1];
        int step = parsed[2];
        int[] ns = shape.clone();
        long[] nst = t.stridesInternal().clone();
        ns[ax] = newLen;
        nst[ax] = nst[ax] * (long) step;
        long newOff = t.offset() + (long) start * t.stridesInternal()[ax];
        return new Tensor(
                t.storage(), newOff, ns, nst, Tensor.checkContiguousLayout(ns, nst), true);
    }

    static Tensor selectStrict(Tensor t, int axis, int idx) {
        int[] shape = t.shapeInternal();
        int ax = Tensor.normalizeAxis(axis, shape.length);
        if (idx < 0 || idx >= shape[ax]) {
            throw new IndexOutOfBoundsException(
                    "Index " + idx + " out of bounds for axis " + ax + " of size " + shape[ax]);
        }
        int[] ns = new int[shape.length - 1];
        long[] nst = new long[shape.length - 1];
        long[] strides = t.stridesInternal();
        for (int d = 0, j = 0; d < shape.length; d++) {
            if (d != ax) {
                ns[j] = shape[d];
                nst[j] = strides[d];
                j++;
            }
        }
        long newOff = t.offset() + (long) idx * strides[ax];
        return new Tensor(
                t.storage(), newOff, ns, nst, Tensor.checkContiguousLayout(ns, nst), true);
    }

    static Tensor sliceMulti(Tensor t, Object[] selectors) {
        int[] shape = t.shapeInternal();
        if (selectors.length != shape.length) {
            throw new TensorShapeException(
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
            throw new TensorShapeException(
                    "slice must keep at least one axis (use .at(...) for scalar access)");
        }
        int[] ns = new int[kept];
        long[] nst = new long[kept];
        long[] strides = t.stridesInternal();
        long newOff = t.offset();
        int outAx = 0;
        for (int k = 0; k < shape.length; k++) {
            Object sel = selectors[k];
            int bound = shape[k];
            if (sel instanceof Number num) {
                int idx = num.intValue();
                if (idx < 0 || idx >= bound) {
                    throw new IndexOutOfBoundsException(
                            "Index " + idx + " out of bounds for axis " + k + " of size " + bound);
                }
                newOff += (long) idx * strides[k];
            } else {
                int[] parsed = parseStrictRange(sel, bound);
                newOff += (long) parsed[0] * strides[k];
                ns[outAx] = parsed[1];
                nst[outAx] = strides[k] * (long) parsed[2];
                outAx++;
            }
        }
        return new Tensor(
                t.storage(), newOff, ns, nst, Tensor.checkContiguousLayout(ns, nst), true);
    }
}
