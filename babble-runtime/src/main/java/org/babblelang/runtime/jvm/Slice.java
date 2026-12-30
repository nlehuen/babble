package org.babblelang.runtime.jvm;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;

/**
 * Zero-copy borrowed 1-D positive-strided sub-view over a JVM array ({@code slice of (T, D0)},
 * {@code BIP078-D2}, {@code BIP108-D4}).
 *
 * <p>Strictly positive {@link #stride} ({@code stride >= 1}) guarantees 1-to-1 coordinate
 * injectivity and monotone memory addressing. When {@link #halfKind} is non-zero ({@link #HALF_F16}
 * or {@link #HALF_BF16}), {@link #backing} is a raw {@code short[]} storing IEEE-754 half or
 * bfloat16 bit patterns (enabling zero-copy views over {@code Tensor} and {@link NdArray} storage).
 * Strictly confined to {@code java.base}.
 */
public final class Slice implements Iterable<Object> {
    public static final byte HALF_NONE = 0;
    public static final byte HALF_F16 = 1;
    public static final byte HALF_BF16 = 2;

    public final Object backing;
    public final int offset;
    public final int length;
    public final int stride;
    public final byte halfKind;

    private Slice(Object backing, int offset, int length, int stride, byte halfKind) {
        this.backing = backing;
        this.offset = offset;
        this.length = length;
        this.stride = stride;
        this.halfKind = halfKind;
    }

    public static Slice ofStrided(
            Object backing, int offset, int length, int stride, byte halfKind) {
        if (stride <= 0) {
            throw new IllegalArgumentException("Slice stride must be positive: " + stride);
        }
        int effOff = length == 0 ? 0 : offset;
        return new Slice(backing, effOff, length, stride, halfKind);
    }

    static void checkRange(int start, int end, int bound) {
        if (start < 0 || start > end || end > bound) {
            throw new ArrayIndexOutOfBoundsException(
                    "Slice range [" + start + ", " + end + ") out of bounds for length " + bound);
        }
    }

    private static void checkLen(int start, int len, int bound) {
        if (start < 0 || len < 0 || (long) start + (long) len > (long) bound) {
            throw new ArrayIndexOutOfBoundsException(
                    "Slice range ["
                            + start
                            + ", "
                            + ((long) start + (long) len)
                            + ") out of bounds for length "
                            + bound);
        }
    }

    static void checkElem(int idx, int bound) {
        if (idx < 0 || idx >= bound) {
            throw new ArrayIndexOutOfBoundsException(
                    "Index " + idx + " out of bounds for length " + bound);
        }
    }

    private void checkSub(int off, int width) {
        if (off < 0 || (long) off + (long) width > (long) length) {
            throw new ArrayIndexOutOfBoundsException(
                    "Index "
                            + off
                            + " with width "
                            + width
                            + " out of bounds for length "
                            + length);
        }
    }

    private void requireUnitStride() {
        if (stride != 1) {
            throw new IllegalArgumentException("requires a contiguous unit-stride byte slice");
        }
    }

    static int normalizeAxis(int axis, int rank) {
        int a = axis < 0 ? axis + rank : axis;
        if (a < 0 || a >= rank) {
            throw new IndexOutOfBoundsException("Axis " + axis + " out of bounds for rank " + rank);
        }
        return a;
    }

    /**
     * Parses a slice range selector ({@code null} for {@code _} wildcard or an {@link IntRange})
     * against axis extent {@code bound}, returning {@code {start, newLen, step}}.
     */
    static int[] parseRangeSelector(Object selector, int bound) {
        if (selector == null) {
            return new int[] {0, bound, 1};
        }
        if (!(selector instanceof Range<?> r) || !r.isIntProgression()) {
            throw new IllegalArgumentException("Expected range selector in slice, got " + selector);
        }
        if (r.descending()) {
            throw new IllegalArgumentException("Reversed range is not allowed in slice");
        }
        int step = r.intStep();
        if (step <= 0) {
            throw new IllegalArgumentException("Slice step must be positive: " + step);
        }
        int start = r.startInt();
        long endLong = r.inclusive() ? (long) r.endInt() + 1L : (long) r.endInt();
        if (start < 0 || endLong < (long) start || endLong > (long) bound) {
            throw new ArrayIndexOutOfBoundsException(
                    "Slice range ["
                            + start
                            + ", "
                            + endLong
                            + ") out of bounds for length "
                            + bound);
        }
        int end = (int) endLong;
        int span = end - start;
        int newLen = span == 0 ? 0 : (int) (((long) span + (long) step - 1L) / (long) step);
        return new int[] {start, newLen, step};
    }

    // ---------------------------------------------------------------- factories

    static Object requireArray(Object arr) {
        Object raw = Values.unwrap(arr);
        if (raw == null) {
            throw new NullPointerException("Cannot slice null array");
        }
        if (!raw.getClass().isArray()) {
            throw new IllegalArgumentException("Expected array for slice");
        }
        return raw;
    }

    public static Slice ofArray(Object arr) {
        Object raw = requireArray(arr);
        return new Slice(raw, 0, Array.getLength(raw), 1, HALF_NONE);
    }

    public static Slice ofRange(Object arr, int start, int end) {
        Object raw = requireArray(arr);
        int bound = Array.getLength(raw);
        checkRange(start, end, bound);
        int len = end - start;
        return new Slice(raw, len == 0 ? 0 : start, len, 1, HALF_NONE);
    }

    public static Slice ofLen(Object arr, int start, int len) {
        Object raw = requireArray(arr);
        int bound = Array.getLength(raw);
        checkLen(start, len, bound);
        return new Slice(raw, len == 0 ? 0 : start, len, 1, HALF_NONE);
    }

    public static Tuple splitArrayAt(Object arr, int mid) {
        return ofArray(arr).splitAt(mid);
    }

    public static List<Slice> chunksOfArray(Object arr, int chunkSize) {
        return ofArray(arr).chunks(chunkSize);
    }

    public Slice subRange(int start, int end) {
        checkRange(start, end, length);
        int newLen = end - start;
        int newOff = newLen == 0 ? 0 : offset + start * stride;
        return new Slice(backing, newOff, newLen, stride, halfKind);
    }

    public Slice subRangeObj(Object rangeOrWildcard) {
        if (rangeOrWildcard == null) {
            return this;
        }
        int[] parsed = parseRangeSelector(rangeOrWildcard, length);
        int start = parsed[0];
        int newLen = parsed[1];
        int step = parsed[2];
        int newOff = newLen == 0 ? 0 : offset + start * stride;
        int newStride = Math.multiplyExact(stride, step);
        return new Slice(backing, newOff, newLen, newStride, halfKind);
    }

    public Slice subLen(int start, int len) {
        checkLen(start, len, length);
        int newOff = len == 0 ? 0 : offset + start * stride;
        return new Slice(backing, newOff, len, stride, halfKind);
    }

    public Slice sliceAxis(int axis, Object rangeOrWildcard) {
        normalizeAxis(axis, 1);
        return subRangeObj(rangeOrWildcard);
    }

    public Slice permute(int... perm) {
        if (perm.length != 1) {
            throw new IllegalArgumentException(
                    "permute length mismatch: expected 1, got " + perm.length);
        }
        normalizeAxis(perm[0], 1);
        return this;
    }

    public Slice flattenView() {
        if (!isContiguous()) {
            throw new IllegalStateException("flattenView requires a contiguous slice");
        }
        return stride == 1 ? this : new Slice(backing, offset, length, 1, halfKind);
    }

    public Object reshapeView(int... targetDims) {
        if (!isContiguous()) {
            throw new IllegalStateException("reshapeView requires a contiguous slice");
        }
        int[] resolved = NdSlice.resolveReshapeDims(length, targetDims);
        if (resolved.length == 1) {
            return new Slice(backing, length == 0 ? 0 : offset, resolved[0], 1, halfKind);
        }
        return NdSlice.ofValidated(
                backing,
                length == 0 ? 0 : offset,
                resolved,
                NdArray.contiguousStrides(resolved),
                true,
                halfKind);
    }

    public static Object reshapeArrayView(Object arr, int... targetDims) {
        return ofArray(arr).reshapeView(targetDims);
    }

    public Tuple splitAt(int mid) {
        if (mid < 0 || mid > length) {
            throw new ArrayIndexOutOfBoundsException(
                    "Split index " + mid + " out of bounds for length " + length);
        }
        int rightLen = length - mid;
        return Tuple.of(
                new Slice(backing, mid == 0 ? 0 : offset, mid, stride, halfKind),
                new Slice(
                        backing,
                        rightLen == 0 ? 0 : offset + mid * stride,
                        rightLen,
                        stride,
                        halfKind));
    }

    public Tuple splitAtAxis(int axis, int mid) {
        normalizeAxis(axis, 1);
        return splitAt(mid);
    }

    public List<Slice> chunks(int chunkSize) {
        if (chunkSize <= 0) {
            throw new IllegalArgumentException("chunkSize must be positive: " + chunkSize);
        }
        int count =
                length == 0
                        ? 0
                        : (int) (((long) length + (long) chunkSize - 1L) / (long) chunkSize);
        List<Slice> out = new ArrayList<>(count);
        for (int pos = 0; pos < length; pos += chunkSize) {
            int end = Math.min(pos + chunkSize, length);
            out.add(new Slice(backing, offset + pos * stride, end - pos, stride, halfKind));
        }
        return out;
    }

    public List<Slice> chunksAxis(int axis, int chunkSize) {
        normalizeAxis(axis, 1);
        return chunks(chunkSize);
    }

    // ---------------------------------------------------------------- metadata & element access

    public int rank() {
        return 1;
    }

    public int dim(int axis) {
        normalizeAxis(axis, 1);
        return length;
    }

    public int[] shape() {
        return new int[] {length};
    }

    public int size() {
        return length;
    }

    public boolean isContiguous() {
        return length <= 1 || stride == 1;
    }

    public float getFloat(int i) {
        checkElem(i, length);
        return ((float[]) backing)[offset + i * stride];
    }

    public void setFloat(int i, float v) {
        checkElem(i, length);
        ((float[]) backing)[offset + i * stride] = v;
    }

    public double getDouble(int i) {
        checkElem(i, length);
        return ((double[]) backing)[offset + i * stride];
    }

    public void setDouble(int i, double v) {
        checkElem(i, length);
        ((double[]) backing)[offset + i * stride] = v;
    }

    public int getInt(int i) {
        checkElem(i, length);
        return ((int[]) backing)[offset + i * stride];
    }

    public void setInt(int i, int v) {
        checkElem(i, length);
        ((int[]) backing)[offset + i * stride] = v;
    }

    public long getLong(int i) {
        checkElem(i, length);
        return ((long[]) backing)[offset + i * stride];
    }

    public void setLong(int i, long v) {
        checkElem(i, length);
        ((long[]) backing)[offset + i * stride] = v;
    }

    public byte getByte(int i) {
        checkElem(i, length);
        return ((byte[]) backing)[offset + i * stride];
    }

    public void setByte(int i, byte v) {
        checkElem(i, length);
        ((byte[]) backing)[offset + i * stride] = v;
    }

    public short getShort(int i) {
        checkElem(i, length);
        return ((short[]) backing)[offset + i * stride];
    }

    public void setShort(int i, short v) {
        checkElem(i, length);
        ((short[]) backing)[offset + i * stride] = v;
    }

    public char getChar(int i) {
        checkElem(i, length);
        return ((char[]) backing)[offset + i * stride];
    }

    public void setChar(int i, char v) {
        checkElem(i, length);
        ((char[]) backing)[offset + i * stride] = v;
    }

    public boolean getBool(int i) {
        checkElem(i, length);
        return ((boolean[]) backing)[offset + i * stride];
    }

    public void setBool(int i, boolean v) {
        checkElem(i, length);
        ((boolean[]) backing)[offset + i * stride] = v;
    }

    public Object getObject(int i) {
        checkElem(i, length);
        int idx = offset + i * stride;
        if (halfKind == HALF_F16) {
            return Float16.fromBits(((short[]) backing)[idx]);
        }
        if (halfKind == HALF_BF16) {
            return BFloat16.fromBits(((short[]) backing)[idx]);
        }
        return ((Object[]) backing)[idx];
    }

    public void setObject(int i, Object v) {
        checkElem(i, length);
        int idx = offset + i * stride;
        if (halfKind == HALF_F16) {
            ((short[]) backing)[idx] =
                    v instanceof Float16 f16
                            ? f16.rawBits()
                            : Float16.fromDoubleBits(((Number) v).doubleValue());
            return;
        }
        if (halfKind == HALF_BF16) {
            ((short[]) backing)[idx] =
                    v instanceof BFloat16 bf16
                            ? bf16.rawBits()
                            : BFloat16.fromDoubleBits(((Number) v).doubleValue());
            return;
        }
        ((Object[]) backing)[idx] = v;
    }

    /** Generic element read (used by Interpreter and polymorphic calls). */
    public Object get(int i) {
        checkElem(i, length);
        int idx = offset + i * stride;
        if (halfKind == HALF_F16) {
            return Float16.fromBits(((short[]) backing)[idx]);
        }
        if (halfKind == HALF_BF16) {
            return BFloat16.fromBits(((short[]) backing)[idx]);
        }
        return ArraySupport.get(backing, idx);
    }

    public Object getUnchecked(int i) {
        int idx = offset + i * stride;
        if (halfKind == HALF_F16) {
            return Float16.fromBits(((short[]) backing)[idx]);
        }
        if (halfKind == HALF_BF16) {
            return BFloat16.fromBits(((short[]) backing)[idx]);
        }
        return ArraySupport.get(backing, idx);
    }

    /** Generic element write (used by Interpreter and polymorphic calls). */
    public Object set(int i, Object v) {
        checkElem(i, length);
        int idx = offset + i * stride;
        if (halfKind == HALF_F16 || halfKind == HALF_BF16) {
            setObject(i, v);
            return null;
        }
        return ArraySupport.set(backing, idx, v);
    }

    // ---------------------------------------------------------------- unchecked element access
    // (BIP096-I6: emitted only when SliceOp.inBounds() proves 0 <= i < length)

    public float getFloatUnchecked(int i) {
        return ((float[]) backing)[offset + i * stride];
    }

    public void setFloatUnchecked(int i, float v) {
        ((float[]) backing)[offset + i * stride] = v;
    }

    public double getDoubleUnchecked(int i) {
        return ((double[]) backing)[offset + i * stride];
    }

    public void setDoubleUnchecked(int i, double v) {
        ((double[]) backing)[offset + i * stride] = v;
    }

    public int getIntUnchecked(int i) {
        return ((int[]) backing)[offset + i * stride];
    }

    public void setIntUnchecked(int i, int v) {
        ((int[]) backing)[offset + i * stride] = v;
    }

    public long getLongUnchecked(int i) {
        return ((long[]) backing)[offset + i * stride];
    }

    public void setLongUnchecked(int i, long v) {
        ((long[]) backing)[offset + i * stride] = v;
    }

    public byte getByteUnchecked(int i) {
        return ((byte[]) backing)[offset + i * stride];
    }

    public void setByteUnchecked(int i, byte v) {
        ((byte[]) backing)[offset + i * stride] = v;
    }

    public short getShortUnchecked(int i) {
        return ((short[]) backing)[offset + i * stride];
    }

    public void setShortUnchecked(int i, short v) {
        ((short[]) backing)[offset + i * stride] = v;
    }

    public char getCharUnchecked(int i) {
        return ((char[]) backing)[offset + i * stride];
    }

    public void setCharUnchecked(int i, char v) {
        ((char[]) backing)[offset + i * stride] = v;
    }

    public boolean getBoolUnchecked(int i) {
        return ((boolean[]) backing)[offset + i * stride];
    }

    public void setBoolUnchecked(int i, boolean v) {
        ((boolean[]) backing)[offset + i * stride] = v;
    }

    public Object getObjectUnchecked(int i) {
        int idx = offset + i * stride;
        if (halfKind == HALF_F16) {
            return Float16.fromBits(((short[]) backing)[idx]);
        }
        if (halfKind == HALF_BF16) {
            return BFloat16.fromBits(((short[]) backing)[idx]);
        }
        return ((Object[]) backing)[idx];
    }

    public void setObjectUnchecked(int i, Object v) {
        int idx = offset + i * stride;
        if (halfKind == HALF_F16) {
            ((short[]) backing)[idx] =
                    v instanceof Float16 f16
                            ? f16.rawBits()
                            : Float16.fromDoubleBits(((Number) v).doubleValue());
            return;
        }
        if (halfKind == HALF_BF16) {
            ((short[]) backing)[idx] =
                    v instanceof BFloat16 bf16
                            ? bf16.rawBits()
                            : BFloat16.fromDoubleBits(((Number) v).doubleValue());
            return;
        }
        ((Object[]) backing)[idx] = v;
    }

    // ---------------------------------------------------------------- bulk ops

    public void fill(Object val) {
        fillRange(0, length, val);
    }

    public void fillRange(int start, int end, Object val) {
        checkRange(start, end, length);
        int count = end - start;
        if (count == 0) {
            return;
        }
        if (halfKind == HALF_F16) {
            short bits =
                    val instanceof Float16 f16
                            ? f16.rawBits()
                            : Float16.fromDoubleBits(((Number) val).doubleValue());
            fillShortSpan((short[]) backing, offset + start * stride, count, stride, bits);
            return;
        }
        if (halfKind == HALF_BF16) {
            short bits =
                    val instanceof BFloat16 bf16
                            ? bf16.rawBits()
                            : BFloat16.fromDoubleBits(((Number) val).doubleValue());
            fillShortSpan((short[]) backing, offset + start * stride, count, stride, bits);
            return;
        }
        if (stride == 1) {
            ArraySupport.fillRangeAny(backing, offset + start, offset + end, val);
            return;
        }
        int pos = offset + start * stride;
        for (int i = 0; i < count; i++, pos += stride) {
            ArraySupport.set(backing, pos, val);
        }
    }

    private static void fillShortSpan(short[] arr, int off, int count, int st, short val) {
        if (count == 0) return;
        if (st == 1) {
            Arrays.fill(arr, off, off + count, val);
        } else {
            for (int i = 0, p = off; i < count; i++, p += st) {
                arr[p] = val;
            }
        }
    }

    public void fillFloat(float val) {
        if (length == 0) return;
        float[] a = (float[]) backing;
        if (stride == 1) {
            Arrays.fill(a, offset, offset + length, val);
        } else {
            for (int i = 0, p = offset; i < length; i++, p += stride) a[p] = val;
        }
    }

    public void fillDouble(double val) {
        if (length == 0) return;
        double[] a = (double[]) backing;
        if (stride == 1) {
            Arrays.fill(a, offset, offset + length, val);
        } else {
            for (int i = 0, p = offset; i < length; i++, p += stride) a[p] = val;
        }
    }

    public void fillInt(int val) {
        if (length == 0) return;
        int[] a = (int[]) backing;
        if (stride == 1) {
            Arrays.fill(a, offset, offset + length, val);
        } else {
            for (int i = 0, p = offset; i < length; i++, p += stride) a[p] = val;
        }
    }

    public void fillLong(long val) {
        if (length == 0) return;
        long[] a = (long[]) backing;
        if (stride == 1) {
            Arrays.fill(a, offset, offset + length, val);
        } else {
            for (int i = 0, p = offset; i < length; i++, p += stride) a[p] = val;
        }
    }

    public void fillByte(byte val) {
        if (length == 0) return;
        byte[] a = (byte[]) backing;
        if (stride == 1) {
            Arrays.fill(a, offset, offset + length, val);
        } else {
            for (int i = 0, p = offset; i < length; i++, p += stride) a[p] = val;
        }
    }

    public void fillShort(short val) {
        fillShortSpan((short[]) backing, offset, length, stride, val);
    }

    public void fillChar(char val) {
        if (length == 0) return;
        char[] a = (char[]) backing;
        if (stride == 1) {
            Arrays.fill(a, offset, offset + length, val);
        } else {
            for (int i = 0, p = offset; i < length; i++, p += stride) a[p] = val;
        }
    }

    public void fillBool(boolean val) {
        if (length == 0) return;
        boolean[] a = (boolean[]) backing;
        if (stride == 1) {
            Arrays.fill(a, offset, offset + length, val);
        } else {
            for (int i = 0, p = offset; i < length; i++, p += stride) a[p] = val;
        }
    }

    /** Shape-checked 1-D {@code copyTo(dst)} ({@code BIP108-D4}). */
    public void copyTo(Object dst) {
        Object rawDst = Values.unwrap(dst);
        int dstLen;
        if (rawDst instanceof Slice ds) {
            dstLen = ds.length;
        } else if (rawDst != null && rawDst.getClass().isArray()) {
            dstLen = Array.getLength(rawDst);
        } else {
            throw new IllegalArgumentException("copyTo target must be a 1-D array or slice");
        }
        if (dstLen != length) {
            throw new IllegalArgumentException(
                    "Slice length mismatch in copyTo: " + length + " vs " + dstLen);
        }
        copyTo(rawDst, 0, 0, length);
    }

    public void copyTo(Object dst, int dstOff) {
        copyTo(dst, dstOff, 0, length);
    }

    public void copyTo(Object dst, int dstOff, int srcOff, int len) {
        Object rawDst = Values.unwrap(dst);
        Object dstBacking;
        int dstBase;
        int dstLen;
        int dstStride;
        byte dstHalf;
        if (rawDst instanceof Slice ds) {
            dstBacking = ds.backing;
            dstBase = ds.offset;
            dstLen = ds.length;
            dstStride = ds.stride;
            dstHalf = ds.halfKind;
        } else if (rawDst != null && rawDst.getClass().isArray()) {
            dstBacking = rawDst;
            dstBase = 0;
            dstLen = Array.getLength(rawDst);
            dstStride = 1;
            dstHalf = HALF_NONE;
        } else {
            throw new IllegalArgumentException("copyTo target must be an array or slice");
        }
        if (len < 0 || srcOff < 0 || dstOff < 0 || srcOff > length - len || dstOff > dstLen - len) {
            throw new ArrayIndexOutOfBoundsException(
                    "copyTo out of bounds: srcOff="
                            + srcOff
                            + ", dstOff="
                            + dstOff
                            + ", len="
                            + len
                            + ", srcLen="
                            + length
                            + ", dstLen="
                            + dstLen);
        }
        if (len == 0) {
            return;
        }
        int sPos = offset + srcOff * stride;
        int dPos = dstBase + dstOff * dstStride;
        if (stride == 1 && dstStride == 1 && halfKind == dstHalf) {
            if (dstBacking.getClass().isAssignableFrom(backing.getClass())) {
                System.arraycopy(backing, sPos, dstBacking, dPos, len);
                return;
            }
        }
        copyStridedSpan(backing, sPos, stride, halfKind, dstBacking, dPos, dstStride, dstHalf, len);
    }

    static void copyStridedSpan(
            Object srcBack,
            int srcOff,
            int srcStride,
            byte srcHalf,
            Object dstBack,
            int dstOff,
            int dstStride,
            byte dstHalf,
            int len) {
        if (len <= 0) {
            return;
        }
        if (srcStride == 1
                && dstStride == 1
                && srcHalf == dstHalf
                && dstBack.getClass().isAssignableFrom(srcBack.getClass())) {
            System.arraycopy(srcBack, srcOff, dstBack, dstOff, len);
            return;
        }
        if (srcBack == dstBack) {
            Object[] tmp = new Object[len];
            for (int i = 0; i < len; i++) {
                tmp[i] = readRawElem(srcBack, srcOff + i * srcStride, srcHalf);
            }
            for (int i = 0; i < len; i++) {
                writeRawElem(dstBack, dstOff + i * dstStride, dstHalf, tmp[i]);
            }
            return;
        }
        for (int i = 0; i < len; i++) {
            Object v = readRawElem(srcBack, srcOff + i * srcStride, srcHalf);
            writeRawElem(dstBack, dstOff + i * dstStride, dstHalf, v);
        }
    }

    static Object readRawElem(Object arr, int idx, byte hk) {
        if (hk == HALF_F16) return Float16.fromBits(((short[]) arr)[idx]);
        if (hk == HALF_BF16) return BFloat16.fromBits(((short[]) arr)[idx]);
        return ArraySupport.get(arr, idx);
    }

    static void writeRawElem(Object arr, int idx, byte hk, Object val) {
        if (hk == HALF_F16) {
            ((short[]) arr)[idx] =
                    val instanceof Float16 f16
                            ? f16.rawBits()
                            : Float16.fromDoubleBits(((Number) val).doubleValue());
        } else if (hk == HALF_BF16) {
            ((short[]) arr)[idx] =
                    val instanceof BFloat16 bf16
                            ? bf16.rawBits()
                            : BFloat16.fromDoubleBits(((Number) val).doubleValue());
        } else {
            ArraySupport.set(arr, idx, val);
        }
    }

    public Object toArray() {
        if (halfKind == HALF_F16) {
            Float16[] out = new Float16[length];
            short[] src = (short[]) backing;
            for (int i = 0, p = offset; i < length; i++, p += stride) {
                out[i] = Float16.fromBits(src[p]);
            }
            return out;
        }
        if (halfKind == HALF_BF16) {
            BFloat16[] out = new BFloat16[length];
            short[] src = (short[]) backing;
            for (int i = 0, p = offset; i < length; i++, p += stride) {
                out[i] = BFloat16.fromBits(src[p]);
            }
            return out;
        }
        Class<?> comp = backing.getClass().getComponentType();
        Object out = Array.newInstance(comp, length);
        if (length > 0) {
            if (stride == 1) {
                System.arraycopy(backing, offset, out, 0, length);
            } else {
                copyStridedToContiguous(backing, offset, stride, out, length);
            }
        }
        ArraySupport.copyElementTag(backing, out);
        return out;
    }

    static void copyStridedToContiguous(
            Object src, int srcOff, int srcStride, Object dst, int len) {
        switch (src) {
            case float[] a -> {
                float[] d = (float[]) dst;
                for (int i = 0, p = srcOff; i < len; i++, p += srcStride) d[i] = a[p];
            }
            case double[] a -> {
                double[] d = (double[]) dst;
                for (int i = 0, p = srcOff; i < len; i++, p += srcStride) d[i] = a[p];
            }
            case int[] a -> {
                int[] d = (int[]) dst;
                for (int i = 0, p = srcOff; i < len; i++, p += srcStride) d[i] = a[p];
            }
            case long[] a -> {
                long[] d = (long[]) dst;
                for (int i = 0, p = srcOff; i < len; i++, p += srcStride) d[i] = a[p];
            }
            case byte[] a -> {
                byte[] d = (byte[]) dst;
                for (int i = 0, p = srcOff; i < len; i++, p += srcStride) d[i] = a[p];
            }
            case short[] a -> {
                short[] d = (short[]) dst;
                for (int i = 0, p = srcOff; i < len; i++, p += srcStride) d[i] = a[p];
            }
            case char[] a -> {
                char[] d = (char[]) dst;
                for (int i = 0, p = srcOff; i < len; i++, p += srcStride) d[i] = a[p];
            }
            case boolean[] a -> {
                boolean[] d = (boolean[]) dst;
                for (int i = 0, p = srcOff; i < len; i++, p += srcStride) d[i] = a[p];
            }
            default -> {
                Object[] a = (Object[]) src;
                Object[] d = (Object[]) dst;
                for (int i = 0, p = srcOff; i < len; i++, p += srcStride) d[i] = a[p];
            }
        }
    }

    // ---------------------------------------------------------------- byte slice LE/BE ops

    public int getU8(int off) {
        checkElem(off, length);
        return ((byte[]) backing)[offset + off * stride] & 0xFF;
    }

    public int getI16LE(int off) {
        requireUnitStride();
        checkSub(off, 2);
        return ByteArrayLittleEndian.getI16LE((byte[]) backing, offset + off);
    }

    public int getI16BE(int off) {
        requireUnitStride();
        checkSub(off, 2);
        return ByteArrayLittleEndian.getI16BE((byte[]) backing, offset + off);
    }

    public int getU16LE(int off) {
        requireUnitStride();
        checkSub(off, 2);
        return ByteArrayLittleEndian.getU16LE((byte[]) backing, offset + off);
    }

    public int getU16BE(int off) {
        requireUnitStride();
        checkSub(off, 2);
        return ByteArrayLittleEndian.getU16BE((byte[]) backing, offset + off);
    }

    public int getI32LE(int off) {
        requireUnitStride();
        checkSub(off, 4);
        return ByteArrayLittleEndian.getI32LE((byte[]) backing, offset + off);
    }

    public int getI32BE(int off) {
        requireUnitStride();
        checkSub(off, 4);
        return ByteArrayLittleEndian.getI32BE((byte[]) backing, offset + off);
    }

    public long getI64LE(int off) {
        requireUnitStride();
        checkSub(off, 8);
        return ByteArrayLittleEndian.getI64LE((byte[]) backing, offset + off);
    }

    public long getI64BE(int off) {
        requireUnitStride();
        checkSub(off, 8);
        return ByteArrayLittleEndian.getI64BE((byte[]) backing, offset + off);
    }

    public float getF32LE(int off) {
        requireUnitStride();
        checkSub(off, 4);
        return ByteArrayLittleEndian.getF32LE((byte[]) backing, offset + off);
    }

    public float getF32BE(int off) {
        requireUnitStride();
        checkSub(off, 4);
        return ByteArrayLittleEndian.getF32BE((byte[]) backing, offset + off);
    }

    public double getF64LE(int off) {
        requireUnitStride();
        checkSub(off, 8);
        return ByteArrayLittleEndian.getF64LE((byte[]) backing, offset + off);
    }

    public double getF64BE(int off) {
        requireUnitStride();
        checkSub(off, 8);
        return ByteArrayLittleEndian.getF64BE((byte[]) backing, offset + off);
    }

    public void setI16LE(int off, int val) {
        requireUnitStride();
        checkSub(off, 2);
        ByteArrayLittleEndian.setI16LE((byte[]) backing, offset + off, val);
    }

    public void setI16BE(int off, int val) {
        requireUnitStride();
        checkSub(off, 2);
        ByteArrayLittleEndian.setI16BE((byte[]) backing, offset + off, val);
    }

    public void setI32LE(int off, int val) {
        requireUnitStride();
        checkSub(off, 4);
        ByteArrayLittleEndian.setI32LE((byte[]) backing, offset + off, val);
    }

    public void setI32BE(int off, int val) {
        requireUnitStride();
        checkSub(off, 4);
        ByteArrayLittleEndian.setI32BE((byte[]) backing, offset + off, val);
    }

    public void setI64LE(int off, long val) {
        requireUnitStride();
        checkSub(off, 8);
        ByteArrayLittleEndian.setI64LE((byte[]) backing, offset + off, val);
    }

    public void setI64BE(int off, long val) {
        requireUnitStride();
        checkSub(off, 8);
        ByteArrayLittleEndian.setI64BE((byte[]) backing, offset + off, val);
    }

    public void setF32LE(int off, float val) {
        requireUnitStride();
        checkSub(off, 4);
        ByteArrayLittleEndian.setF32LE((byte[]) backing, offset + off, val);
    }

    public void setF32BE(int off, float val) {
        requireUnitStride();
        checkSub(off, 4);
        ByteArrayLittleEndian.setF32BE((byte[]) backing, offset + off, val);
    }

    public void setF64LE(int off, double val) {
        requireUnitStride();
        checkSub(off, 8);
        ByteArrayLittleEndian.setF64LE((byte[]) backing, offset + off, val);
    }

    public void setF64BE(int off, double val) {
        requireUnitStride();
        checkSub(off, 8);
        ByteArrayLittleEndian.setF64BE((byte[]) backing, offset + off, val);
    }

    public int getU8Unchecked(int off) {
        return ((byte[]) backing)[offset + off * stride] & 0xFF;
    }

    public int getI16LEUnchecked(int off) {
        requireUnitStride();
        return ByteArrayLittleEndian.getI16LE((byte[]) backing, offset + off);
    }

    public int getI16BEUnchecked(int off) {
        requireUnitStride();
        return ByteArrayLittleEndian.getI16BE((byte[]) backing, offset + off);
    }

    public int getU16LEUnchecked(int off) {
        requireUnitStride();
        return ByteArrayLittleEndian.getU16LE((byte[]) backing, offset + off);
    }

    public int getU16BEUnchecked(int off) {
        requireUnitStride();
        return ByteArrayLittleEndian.getU16BE((byte[]) backing, offset + off);
    }

    public int getI32LEUnchecked(int off) {
        requireUnitStride();
        return ByteArrayLittleEndian.getI32LE((byte[]) backing, offset + off);
    }

    public int getI32BEUnchecked(int off) {
        requireUnitStride();
        return ByteArrayLittleEndian.getI32BE((byte[]) backing, offset + off);
    }

    public long getI64LEUnchecked(int off) {
        requireUnitStride();
        return ByteArrayLittleEndian.getI64LE((byte[]) backing, offset + off);
    }

    public long getI64BEUnchecked(int off) {
        requireUnitStride();
        return ByteArrayLittleEndian.getI64BE((byte[]) backing, offset + off);
    }

    public float getF32LEUnchecked(int off) {
        requireUnitStride();
        return ByteArrayLittleEndian.getF32LE((byte[]) backing, offset + off);
    }

    public float getF32BEUnchecked(int off) {
        requireUnitStride();
        return ByteArrayLittleEndian.getF32BE((byte[]) backing, offset + off);
    }

    public double getF64LEUnchecked(int off) {
        requireUnitStride();
        return ByteArrayLittleEndian.getF64LE((byte[]) backing, offset + off);
    }

    public double getF64BEUnchecked(int off) {
        requireUnitStride();
        return ByteArrayLittleEndian.getF64BE((byte[]) backing, offset + off);
    }

    public void setI16LEUnchecked(int off, int val) {
        requireUnitStride();
        ByteArrayLittleEndian.setI16LE((byte[]) backing, offset + off, val);
    }

    public void setI16BEUnchecked(int off, int val) {
        requireUnitStride();
        ByteArrayLittleEndian.setI16BE((byte[]) backing, offset + off, val);
    }

    public void setI32LEUnchecked(int off, int val) {
        requireUnitStride();
        ByteArrayLittleEndian.setI32LE((byte[]) backing, offset + off, val);
    }

    public void setI32BEUnchecked(int off, int val) {
        requireUnitStride();
        ByteArrayLittleEndian.setI32BE((byte[]) backing, offset + off, val);
    }

    public void setI64LEUnchecked(int off, long val) {
        requireUnitStride();
        ByteArrayLittleEndian.setI64LE((byte[]) backing, offset + off, val);
    }

    public void setI64BEUnchecked(int off, long val) {
        requireUnitStride();
        ByteArrayLittleEndian.setI64BE((byte[]) backing, offset + off, val);
    }

    public void setF32LEUnchecked(int off, float val) {
        requireUnitStride();
        ByteArrayLittleEndian.setF32LE((byte[]) backing, offset + off, val);
    }

    public void setF32BEUnchecked(int off, float val) {
        requireUnitStride();
        ByteArrayLittleEndian.setF32BE((byte[]) backing, offset + off, val);
    }

    public void setF64LEUnchecked(int off, double val) {
        requireUnitStride();
        ByteArrayLittleEndian.setF64LE((byte[]) backing, offset + off, val);
    }

    public void setF64BEUnchecked(int off, double val) {
        requireUnitStride();
        ByteArrayLittleEndian.setF64BE((byte[]) backing, offset + off, val);
    }

    // ---------------------------------------------------------------- BIP078-D5 & BIP108-D8
    // canonical 4-way BLAS-1 primitives

    /** Canonical 4-way float dot product: {@code ((s0 + s1) + (s2 + s3))} + scalar tail. */
    public static float dotFloat(float[] a, int aOff, float[] b, int bOff, int len) {
        float s0 = 0.0f;
        float s1 = 0.0f;
        float s2 = 0.0f;
        float s3 = 0.0f;
        int i = 0;
        int lim = len - 3;
        while (i < lim) {
            s0 += a[aOff + i] * b[bOff + i];
            s1 += a[aOff + i + 1] * b[bOff + i + 1];
            s2 += a[aOff + i + 2] * b[bOff + i + 2];
            s3 += a[aOff + i + 3] * b[bOff + i + 3];
            i += 4;
        }
        float sum = (s0 + s1) + (s2 + s3);
        while (i < len) {
            sum += a[aOff + i] * b[bOff + i];
            i++;
        }
        return sum;
    }

    public static float dotFloatStrided(
            float[] a, int aOff, int aStride, float[] b, int bOff, int bStride, int len) {
        if (len == 0) return 0.0f;
        if (aStride == 1 && bStride == 1) {
            return dotFloat(a, aOff, b, bOff, len);
        }
        float s0 = 0.0f;
        float s1 = 0.0f;
        float s2 = 0.0f;
        float s3 = 0.0f;
        int i = 0;
        int lim = len - 3;
        while (i < lim) {
            int pa = aOff + i * aStride;
            int pb = bOff + i * bStride;
            s0 += a[pa] * b[pb];
            s1 += a[pa + aStride] * b[pb + bStride];
            s2 += a[pa + 2 * aStride] * b[pb + 2 * bStride];
            s3 += a[pa + 3 * aStride] * b[pb + 3 * bStride];
            i += 4;
        }
        float sum = (s0 + s1) + (s2 + s3);
        while (i < len) {
            sum += a[aOff + i * aStride] * b[bOff + i * bStride];
            i++;
        }
        return sum;
    }

    public static float dotFloatChecked(
            float[] a, int aOff, int aLen, float[] b, int bOff, int bLen) {
        if (aLen != bLen) {
            throw new IllegalArgumentException(
                    "Slice length mismatch in dot: " + aLen + " vs " + bLen);
        }
        return aLen == 0 ? 0.0f : dotFloat(a, aOff, b, bOff, aLen);
    }

    public float dotFloat(Slice other) {
        if (length != other.length) {
            throw new IllegalArgumentException(
                    "Slice length mismatch in dot: " + length + " vs " + other.length);
        }
        return dotFloatStrided(
                (float[]) backing,
                offset,
                stride,
                (float[]) other.backing,
                other.offset,
                other.stride,
                length);
    }

    /** Canonical 4-way double dot product: {@code ((s0 + s1) + (s2 + s3))} + scalar tail. */
    public static double dotDouble(double[] a, int aOff, double[] b, int bOff, int len) {
        double s0 = 0.0;
        double s1 = 0.0;
        double s2 = 0.0;
        double s3 = 0.0;
        int i = 0;
        int lim = len - 3;
        while (i < lim) {
            s0 += a[aOff + i] * b[bOff + i];
            s1 += a[aOff + i + 1] * b[bOff + i + 1];
            s2 += a[aOff + i + 2] * b[bOff + i + 2];
            s3 += a[aOff + i + 3] * b[bOff + i + 3];
            i += 4;
        }
        double sum = (s0 + s1) + (s2 + s3);
        while (i < len) {
            sum += a[aOff + i] * b[bOff + i];
            i++;
        }
        return sum;
    }

    public static double dotDoubleStrided(
            double[] a, int aOff, int aStride, double[] b, int bOff, int bStride, int len) {
        if (len == 0) return 0.0;
        if (aStride == 1 && bStride == 1) {
            return dotDouble(a, aOff, b, bOff, len);
        }
        double s0 = 0.0;
        double s1 = 0.0;
        double s2 = 0.0;
        double s3 = 0.0;
        int i = 0;
        int lim = len - 3;
        while (i < lim) {
            int pa = aOff + i * aStride;
            int pb = bOff + i * bStride;
            s0 += a[pa] * b[pb];
            s1 += a[pa + aStride] * b[pb + bStride];
            s2 += a[pa + 2 * aStride] * b[pb + 2 * bStride];
            s3 += a[pa + 3 * aStride] * b[pb + 3 * bStride];
            i += 4;
        }
        double sum = (s0 + s1) + (s2 + s3);
        while (i < len) {
            sum += a[aOff + i * aStride] * b[bOff + i * bStride];
            i++;
        }
        return sum;
    }

    public static double dotDoubleChecked(
            double[] a, int aOff, int aLen, double[] b, int bOff, int bLen) {
        if (aLen != bLen) {
            throw new IllegalArgumentException(
                    "Slice length mismatch in dot: " + aLen + " vs " + bLen);
        }
        return aLen == 0 ? 0.0 : dotDouble(a, aOff, b, bOff, aLen);
    }

    public double dotDouble(Slice other) {
        if (length != other.length) {
            throw new IllegalArgumentException(
                    "Slice length mismatch in dot: " + length + " vs " + other.length);
        }
        return dotDoubleStrided(
                (double[]) backing,
                offset,
                stride,
                (double[]) other.backing,
                other.offset,
                other.stride,
                length);
    }

    public static void scaleFloat(float[] dst, int off, int len, float alpha) {
        for (int i = 0; i < len; i++) {
            dst[off + i] *= alpha;
        }
    }

    public static void scaleFloatStrided(
            float[] dst, int off, int dstStride, int len, float alpha) {
        if (len == 0) return;
        if (dstStride == 1) {
            scaleFloat(dst, off, len, alpha);
            return;
        }
        for (int i = 0, p = off; i < len; i++, p += dstStride) {
            dst[p] *= alpha;
        }
    }

    public void scaleFloat(float alpha) {
        scaleFloatStrided((float[]) backing, offset, stride, length, alpha);
    }

    public static void scaleDouble(double[] dst, int off, int len, double alpha) {
        for (int i = 0; i < len; i++) {
            dst[off + i] *= alpha;
        }
    }

    public static void scaleDoubleStrided(
            double[] dst, int off, int dstStride, int len, double alpha) {
        if (len == 0) return;
        if (dstStride == 1) {
            scaleDouble(dst, off, len, alpha);
            return;
        }
        for (int i = 0, p = off; i < len; i++, p += dstStride) {
            dst[p] *= alpha;
        }
    }

    public void scaleDouble(double alpha) {
        scaleDoubleStrided((double[]) backing, offset, stride, length, alpha);
    }

    public static void axpyFloat(
            float[] dst, int dstOff, float alpha, float[] x, int xOff, int len) {
        for (int i = 0; i < len; i++) {
            dst[dstOff + i] += alpha * x[xOff + i];
        }
    }

    public static void axpyFloatStrided(
            float[] dst,
            int dstOff,
            int dstStride,
            float alpha,
            float[] x,
            int xOff,
            int xStride,
            int len) {
        if (len == 0) return;
        if (dstStride == 1 && xStride == 1) {
            axpyFloat(dst, dstOff, alpha, x, xOff, len);
            return;
        }
        for (int i = 0, pd = dstOff, px = xOff; i < len; i++, pd += dstStride, px += xStride) {
            dst[pd] += alpha * x[px];
        }
    }

    public static void axpyFloatChecked(
            float[] dst, int dstOff, int dstLen, float alpha, float[] x, int xOff, int xLen) {
        if (dstLen != xLen) {
            throw new IllegalArgumentException(
                    "Slice length mismatch in axpy: " + dstLen + " vs " + xLen);
        }
        if (dstLen > 0) {
            axpyFloat(dst, dstOff, alpha, x, xOff, dstLen);
        }
    }

    public void axpyFloat(float alpha, Slice x) {
        if (length != x.length) {
            throw new IllegalArgumentException(
                    "Slice length mismatch in axpy: " + length + " vs " + x.length);
        }
        axpyFloatStrided(
                (float[]) backing,
                offset,
                stride,
                alpha,
                (float[]) x.backing,
                x.offset,
                x.stride,
                length);
    }

    public static void axpyDouble(
            double[] dst, int dstOff, double alpha, double[] x, int xOff, int len) {
        for (int i = 0; i < len; i++) {
            dst[dstOff + i] += alpha * x[xOff + i];
        }
    }

    public static void axpyDoubleStrided(
            double[] dst,
            int dstOff,
            int dstStride,
            double alpha,
            double[] x,
            int xOff,
            int xStride,
            int len) {
        if (len == 0) return;
        if (dstStride == 1 && xStride == 1) {
            axpyDouble(dst, dstOff, alpha, x, xOff, len);
            return;
        }
        for (int i = 0, pd = dstOff, px = xOff; i < len; i++, pd += dstStride, px += xStride) {
            dst[pd] += alpha * x[px];
        }
    }

    public static void axpyDoubleChecked(
            double[] dst, int dstOff, int dstLen, double alpha, double[] x, int xOff, int xLen) {
        if (dstLen != xLen) {
            throw new IllegalArgumentException(
                    "Slice length mismatch in axpy: " + dstLen + " vs " + xLen);
        }
        if (dstLen > 0) {
            axpyDouble(dst, dstOff, alpha, x, xOff, dstLen);
        }
    }

    public void axpyDouble(double alpha, Slice x) {
        if (length != x.length) {
            throw new IllegalArgumentException(
                    "Slice length mismatch in axpy: " + length + " vs " + x.length);
        }
        axpyDoubleStrided(
                (double[]) backing,
                offset,
                stride,
                alpha,
                (double[]) x.backing,
                x.offset,
                x.stride,
                length);
    }

    // ---------------------------------------------------------------- BLAS-2: gemv

    public void gemvFloat(float alpha, NdSlice a, Slice x, float beta) {
        SliceBlas.gemvFloat(this, alpha, a, x, beta);
    }

    public void gemvDouble(double alpha, NdSlice a, Slice x, double beta) {
        SliceBlas.gemvDouble(this, alpha, a, x, beta);
    }

    // ---------------------------------------------------------------- Iterable & Object contract

    @Override
    public Iterator<Object> iterator() {
        return new Iterator<>() {
            private int idx = 0;

            @Override
            public boolean hasNext() {
                return idx < length;
            }

            @Override
            public Object next() {
                if (idx >= length) {
                    throw new NoSuchElementException();
                }
                return get(idx++);
            }
        };
    }

    /**
     * Returns the index of the first mismatch between {@code this} and {@code other}, or {@code -1}
     * if they are equal ({@code BIP078-D2}).
     */
    public int mismatch(Slice other) {
        if (this == other) {
            return -1;
        }
        if (stride == 1
                && other.stride == 1
                && halfKind == HALF_NONE
                && other.halfKind == HALF_NONE) {
            if (length == 0 && other.length == 0) {
                return -1;
            }
            if (backing instanceof Float16[] a && other.backing instanceof Float16[] b) {
                return ArraySupport.mismatchHalfFloat(
                        a, offset, length, b, other.offset, other.length);
            }
            if (backing instanceof BFloat16[] a && other.backing instanceof BFloat16[] b) {
                return ArraySupport.mismatchHalfFloat(
                        a, offset, length, b, other.offset, other.length);
            }
            if (backing instanceof Object[] a && other.backing instanceof Object[] b) {
                return ArraySupport.mismatchObjectRange(
                        a, offset, length, b, other.offset, other.length);
            }
            if (length > 0 && other.length > 0 && backing.getClass() == other.backing.getClass()) {
                return switch (backing) {
                    case float[] a ->
                            Arrays.mismatch(
                                    a,
                                    offset,
                                    offset + length,
                                    (float[]) other.backing,
                                    other.offset,
                                    other.offset + other.length);
                    case double[] a ->
                            Arrays.mismatch(
                                    a,
                                    offset,
                                    offset + length,
                                    (double[]) other.backing,
                                    other.offset,
                                    other.offset + other.length);
                    case int[] a ->
                            Arrays.mismatch(
                                    a,
                                    offset,
                                    offset + length,
                                    (int[]) other.backing,
                                    other.offset,
                                    other.offset + other.length);
                    case long[] a ->
                            Arrays.mismatch(
                                    a,
                                    offset,
                                    offset + length,
                                    (long[]) other.backing,
                                    other.offset,
                                    other.offset + other.length);
                    case byte[] a ->
                            Arrays.mismatch(
                                    a,
                                    offset,
                                    offset + length,
                                    (byte[]) other.backing,
                                    other.offset,
                                    other.offset + other.length);
                    case short[] a ->
                            Arrays.mismatch(
                                    a,
                                    offset,
                                    offset + length,
                                    (short[]) other.backing,
                                    other.offset,
                                    other.offset + other.length);
                    case char[] a ->
                            Arrays.mismatch(
                                    a,
                                    offset,
                                    offset + length,
                                    (char[]) other.backing,
                                    other.offset,
                                    other.offset + other.length);
                    case boolean[] a ->
                            Arrays.mismatch(
                                    a,
                                    offset,
                                    offset + length,
                                    (boolean[]) other.backing,
                                    other.offset,
                                    other.offset + other.length);
                    default -> 0;
                };
            }
        }
        int minLen = Math.min(length, other.length);
        for (int i = 0; i < minLen; i++) {
            if (!Operators.structuralEqual(
                    Values.fromJava(get(i)), Values.fromJava(other.get(i)))) {
                return i;
            }
        }
        return length != other.length ? minLen : -1;
    }

    boolean sameElementDomain(Slice other) {
        int k1 = elementDomainKey(backing, halfKind);
        int k2 = elementDomainKey(other.backing, other.halfKind);
        return k1 == k2;
    }

    static int elementDomainKey(Object arr, byte hk) {
        if (hk == HALF_F16) return 101;
        if (hk == HALF_BF16) return 102;
        if (arr instanceof Float16[]) return 101;
        if (arr instanceof BFloat16[]) return 102;
        if (arr instanceof byte[]) return 1;
        if (arr instanceof short[]) return 2;
        if (arr instanceof int[]) return 3;
        if (arr instanceof long[]) return 4;
        if (arr instanceof float[]) return 5;
        if (arr instanceof double[]) return 6;
        if (arr instanceof boolean[]) return 7;
        if (arr instanceof char[]) return 8;
        return 9;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof Slice other) || length != other.length || !sameElementDomain(other)) {
            return false;
        }
        if (length == 0) {
            return true;
        }
        if (stride == 1
                && other.stride == 1
                && halfKind == HALF_NONE
                && other.halfKind == HALF_NONE
                && !(backing instanceof Object[])
                && backing.getClass() == other.backing.getClass()) {
            return switch (backing) {
                case float[] a ->
                        Arrays.equals(
                                a,
                                offset,
                                offset + length,
                                (float[]) other.backing,
                                other.offset,
                                other.offset + length);
                case double[] a ->
                        Arrays.equals(
                                a,
                                offset,
                                offset + length,
                                (double[]) other.backing,
                                other.offset,
                                other.offset + length);
                case int[] a ->
                        Arrays.equals(
                                a,
                                offset,
                                offset + length,
                                (int[]) other.backing,
                                other.offset,
                                other.offset + length);
                case long[] a ->
                        Arrays.equals(
                                a,
                                offset,
                                offset + length,
                                (long[]) other.backing,
                                other.offset,
                                other.offset + length);
                case byte[] a ->
                        Arrays.equals(
                                a,
                                offset,
                                offset + length,
                                (byte[]) other.backing,
                                other.offset,
                                other.offset + length);
                case short[] a ->
                        Arrays.equals(
                                a,
                                offset,
                                offset + length,
                                (short[]) other.backing,
                                other.offset,
                                other.offset + length);
                case char[] a ->
                        Arrays.equals(
                                a,
                                offset,
                                offset + length,
                                (char[]) other.backing,
                                other.offset,
                                other.offset + length);
                case boolean[] a ->
                        Arrays.equals(
                                a,
                                offset,
                                offset + length,
                                (boolean[]) other.backing,
                                other.offset,
                                other.offset + length);
                default -> false;
            };
        }
        for (int i = 0; i < length; i++) {
            if (!Operators.structuralEqual(
                    Values.fromJava(get(i)), Values.fromJava(other.get(i)))) {
                return false;
            }
        }
        return true;
    }

    @Override
    public int hashCode() {
        int h = 1;
        for (int i = 0; i < length; i++) {
            Object e = get(i);
            h = 31 * h + Values.hash(e);
        }
        return h;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < length; i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(ErrorFormat.format(get(i)));
        }
        sb.append(']');
        return sb.toString();
    }
}
