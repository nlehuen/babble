package org.babblelang.runtime.jvm;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Zero-copy borrowed 1-D sub-view over a JVM array ({@code slice of T}, {@code BIP078-D2}).
 *
 * <p>Bounds {@code 0 <= offset <= offset + length <= Array.getLength(backing)} are validated once
 * on construction; element accesses validate {@code 0 <= index < length} via {@link
 * Objects#checkIndex}. Strictly confined to {@code java.base}.
 */
public final class Slice {
    public final Object backing;
    public final int offset;
    public final int length;

    private Slice(Object backing, int offset, int length) {
        this.backing = backing;
        this.offset = offset;
        this.length = length;
    }

    private static void checkRange(int start, int end, int bound) {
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

    private static void checkElem(int idx, int bound) {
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

    // ---------------------------------------------------------------- factories

    private static Object requireArray(Object arr) {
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
        return new Slice(raw, 0, Array.getLength(raw));
    }

    public static Slice ofRange(Object arr, int start, int end) {
        Object raw = requireArray(arr);
        int bound = Array.getLength(raw);
        checkRange(start, end, bound);
        return new Slice(raw, start, end - start);
    }

    public static Slice ofLen(Object arr, int start, int len) {
        Object raw = requireArray(arr);
        int bound = Array.getLength(raw);
        checkLen(start, len, bound);
        return new Slice(raw, start, len);
    }

    public static Tuple splitArrayAt(Object arr, int mid) {
        Slice s = ofArray(arr);
        return s.splitAt(mid);
    }

    public static List<Slice> chunksOfArray(Object arr, int chunkSize) {
        return ofArray(arr).chunks(chunkSize);
    }

    public Slice subRange(int start, int end) {
        checkRange(start, end, length);
        return new Slice(backing, offset + start, end - start);
    }

    public Slice subLen(int start, int len) {
        checkLen(start, len, length);
        return new Slice(backing, offset + start, len);
    }

    public Tuple splitAt(int mid) {
        if (mid < 0 || mid > length) {
            throw new ArrayIndexOutOfBoundsException(
                    "Split index " + mid + " out of bounds for length " + length);
        }
        return Tuple.of(
                new Slice(backing, offset, mid), new Slice(backing, offset + mid, length - mid));
    }

    public List<Slice> chunks(int chunkSize) {
        if (chunkSize <= 0) {
            throw new IllegalArgumentException("chunkSize must be positive: " + chunkSize);
        }
        int count = length == 0 ? 0 : (int) (((long) length + chunkSize - 1L) / chunkSize);
        List<Slice> out = new ArrayList<>(count);
        for (int pos = 0; pos < length; pos += chunkSize) {
            int end = Math.min(pos + chunkSize, length);
            out.add(new Slice(backing, offset + pos, end - pos));
        }
        return out;
    }

    // ---------------------------------------------------------------- size & element access

    public int size() {
        return length;
    }

    public float getFloat(int i) {
        checkElem(i, length);
        return ((float[]) backing)[offset + i];
    }

    public void setFloat(int i, float v) {
        checkElem(i, length);
        ((float[]) backing)[offset + i] = v;
    }

    public double getDouble(int i) {
        checkElem(i, length);
        return ((double[]) backing)[offset + i];
    }

    public void setDouble(int i, double v) {
        checkElem(i, length);
        ((double[]) backing)[offset + i] = v;
    }

    public int getInt(int i) {
        checkElem(i, length);
        return ((int[]) backing)[offset + i];
    }

    public void setInt(int i, int v) {
        checkElem(i, length);
        ((int[]) backing)[offset + i] = v;
    }

    public long getLong(int i) {
        checkElem(i, length);
        return ((long[]) backing)[offset + i];
    }

    public void setLong(int i, long v) {
        checkElem(i, length);
        ((long[]) backing)[offset + i] = v;
    }

    public byte getByte(int i) {
        checkElem(i, length);
        return ((byte[]) backing)[offset + i];
    }

    public void setByte(int i, byte v) {
        checkElem(i, length);
        ((byte[]) backing)[offset + i] = v;
    }

    public short getShort(int i) {
        checkElem(i, length);
        return ((short[]) backing)[offset + i];
    }

    public void setShort(int i, short v) {
        checkElem(i, length);
        ((short[]) backing)[offset + i] = v;
    }

    public char getChar(int i) {
        checkElem(i, length);
        return ((char[]) backing)[offset + i];
    }

    public void setChar(int i, char v) {
        checkElem(i, length);
        ((char[]) backing)[offset + i] = v;
    }

    public boolean getBool(int i) {
        checkElem(i, length);
        return ((boolean[]) backing)[offset + i];
    }

    public void setBool(int i, boolean v) {
        checkElem(i, length);
        ((boolean[]) backing)[offset + i] = v;
    }

    public Object getObject(int i) {
        checkElem(i, length);
        return ((Object[]) backing)[offset + i];
    }

    public void setObject(int i, Object v) {
        checkElem(i, length);
        ((Object[]) backing)[offset + i] = v;
    }

    /** Generic element read (used by Interpreter and polymorphic calls). */
    public Object get(int i) {
        checkElem(i, length);
        return ArraySupport.get(backing, offset + i);
    }

    /** Generic element write (used by Interpreter and polymorphic calls). */
    public Object set(int i, Object v) {
        checkElem(i, length);
        return ArraySupport.set(backing, offset + i, v);
    }

    // ---------------------------------------------------------------- bulk ops

    public void fill(Object val) {
        ArraySupport.fillRangeAny(backing, offset, offset + length, val);
    }

    public void fillRange(int start, int end, Object val) {
        checkRange(start, end, length);
        ArraySupport.fillRangeAny(backing, offset + start, offset + end, val);
    }

    public void fillFloat(float val) {
        Arrays.fill((float[]) backing, offset, offset + length, val);
    }

    public void fillDouble(double val) {
        Arrays.fill((double[]) backing, offset, offset + length, val);
    }

    public void fillInt(int val) {
        Arrays.fill((int[]) backing, offset, offset + length, val);
    }

    public void fillLong(long val) {
        Arrays.fill((long[]) backing, offset, offset + length, val);
    }

    public void fillByte(byte val) {
        Arrays.fill((byte[]) backing, offset, offset + length, val);
    }

    public void fillShort(short val) {
        Arrays.fill((short[]) backing, offset, offset + length, val);
    }

    public void fillChar(char val) {
        Arrays.fill((char[]) backing, offset, offset + length, val);
    }

    public void fillBool(boolean val) {
        Arrays.fill((boolean[]) backing, offset, offset + length, val);
    }

    public void copyTo(Object dst, int dstOff) {
        copyTo(dst, dstOff, 0, length);
    }

    public void copyTo(Object dst, int dstOff, int srcOff, int len) {
        Object rawDst = Values.unwrap(dst);
        Object dstBacking;
        int dstBase;
        int dstLen;
        if (rawDst instanceof Slice ds) {
            dstBacking = ds.backing;
            dstBase = ds.offset;
            dstLen = ds.length;
        } else if (rawDst != null && rawDst.getClass().isArray()) {
            dstBacking = rawDst;
            dstBase = 0;
            dstLen = Array.getLength(rawDst);
        } else {
            throw new IllegalArgumentException("copyTo target must be an array or slice");
        }
        ArraySupport.copyRange(
                backing, offset, length, srcOff, dstBacking, dstBase, dstLen, dstOff, len, null);
    }

    public Object toArray() {
        Class<?> comp = backing.getClass().getComponentType();
        Object out = Array.newInstance(comp, length);
        System.arraycopy(backing, offset, out, 0, length);
        ArraySupport.copyElementTag(backing, out);
        return out;
    }

    // ---------------------------------------------------------------- byte slice LE/BE ops

    public int getU8(int off) {
        checkElem(off, length);
        return ((byte[]) backing)[offset + off] & 0xFF;
    }

    public int getI16LE(int off) {
        checkSub(off, 2);
        return ByteArrayLittleEndian.getI16LE((byte[]) backing, offset + off);
    }

    public int getI16BE(int off) {
        checkSub(off, 2);
        return ByteArrayLittleEndian.getI16BE((byte[]) backing, offset + off);
    }

    public int getU16LE(int off) {
        checkSub(off, 2);
        return ByteArrayLittleEndian.getU16LE((byte[]) backing, offset + off);
    }

    public int getU16BE(int off) {
        checkSub(off, 2);
        return ByteArrayLittleEndian.getU16BE((byte[]) backing, offset + off);
    }

    public int getI32LE(int off) {
        checkSub(off, 4);
        return ByteArrayLittleEndian.getI32LE((byte[]) backing, offset + off);
    }

    public int getI32BE(int off) {
        checkSub(off, 4);
        return ByteArrayLittleEndian.getI32BE((byte[]) backing, offset + off);
    }

    public long getI64LE(int off) {
        checkSub(off, 8);
        return ByteArrayLittleEndian.getI64LE((byte[]) backing, offset + off);
    }

    public long getI64BE(int off) {
        checkSub(off, 8);
        return ByteArrayLittleEndian.getI64BE((byte[]) backing, offset + off);
    }

    public float getF32LE(int off) {
        checkSub(off, 4);
        return ByteArrayLittleEndian.getF32LE((byte[]) backing, offset + off);
    }

    public float getF32BE(int off) {
        checkSub(off, 4);
        return ByteArrayLittleEndian.getF32BE((byte[]) backing, offset + off);
    }

    public double getF64LE(int off) {
        checkSub(off, 8);
        return ByteArrayLittleEndian.getF64LE((byte[]) backing, offset + off);
    }

    public double getF64BE(int off) {
        checkSub(off, 8);
        return ByteArrayLittleEndian.getF64BE((byte[]) backing, offset + off);
    }

    public void setI16LE(int off, int val) {
        checkSub(off, 2);
        ByteArrayLittleEndian.setI16LE((byte[]) backing, offset + off, val);
    }

    public void setI16BE(int off, int val) {
        checkSub(off, 2);
        ByteArrayLittleEndian.setI16BE((byte[]) backing, offset + off, val);
    }

    public void setI32LE(int off, int val) {
        checkSub(off, 4);
        ByteArrayLittleEndian.setI32LE((byte[]) backing, offset + off, val);
    }

    public void setI32BE(int off, int val) {
        checkSub(off, 4);
        ByteArrayLittleEndian.setI32BE((byte[]) backing, offset + off, val);
    }

    public void setI64LE(int off, long val) {
        checkSub(off, 8);
        ByteArrayLittleEndian.setI64LE((byte[]) backing, offset + off, val);
    }

    public void setI64BE(int off, long val) {
        checkSub(off, 8);
        ByteArrayLittleEndian.setI64BE((byte[]) backing, offset + off, val);
    }

    public void setF32LE(int off, float val) {
        checkSub(off, 4);
        ByteArrayLittleEndian.setF32LE((byte[]) backing, offset + off, val);
    }

    public void setF32BE(int off, float val) {
        checkSub(off, 4);
        ByteArrayLittleEndian.setF32BE((byte[]) backing, offset + off, val);
    }

    public void setF64LE(int off, double val) {
        checkSub(off, 8);
        ByteArrayLittleEndian.setF64LE((byte[]) backing, offset + off, val);
    }

    public void setF64BE(int off, double val) {
        checkSub(off, 8);
        ByteArrayLittleEndian.setF64BE((byte[]) backing, offset + off, val);
    }

    // ---------------------------------------------------------------- BIP078-D5 canonical 4-way
    // BLAS-1 primitives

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

    public static float dotFloatChecked(
            float[] a, int aOff, int aLen, float[] b, int bOff, int bLen) {
        if (aLen != bLen) {
            throw new IllegalArgumentException(
                    "Slice length mismatch in dot: " + aLen + " vs " + bLen);
        }
        return dotFloat(a, aOff, b, bOff, aLen);
    }

    public float dotFloat(Slice other) {
        return dotFloatChecked(
                (float[]) backing,
                offset,
                length,
                (float[]) other.backing,
                other.offset,
                other.length);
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

    public static double dotDoubleChecked(
            double[] a, int aOff, int aLen, double[] b, int bOff, int bLen) {
        if (aLen != bLen) {
            throw new IllegalArgumentException(
                    "Slice length mismatch in dot: " + aLen + " vs " + bLen);
        }
        return dotDouble(a, aOff, b, bOff, aLen);
    }

    public double dotDouble(Slice other) {
        return dotDoubleChecked(
                (double[]) backing,
                offset,
                length,
                (double[]) other.backing,
                other.offset,
                other.length);
    }

    public static void scaleFloat(float[] dst, int off, int len, float alpha) {
        for (int i = 0; i < len; i++) {
            dst[off + i] *= alpha;
        }
    }

    public void scaleFloat(float alpha) {
        scaleFloat((float[]) backing, offset, length, alpha);
    }

    public static void scaleDouble(double[] dst, int off, int len, double alpha) {
        for (int i = 0; i < len; i++) {
            dst[off + i] *= alpha;
        }
    }

    public void scaleDouble(double alpha) {
        scaleDouble((double[]) backing, offset, length, alpha);
    }

    public static void axpyFloat(
            float[] dst, int dstOff, float alpha, float[] x, int xOff, int len) {
        for (int i = 0; i < len; i++) {
            dst[dstOff + i] += alpha * x[xOff + i];
        }
    }

    public static void axpyFloatChecked(
            float[] dst, int dstOff, int dstLen, float alpha, float[] x, int xOff, int xLen) {
        if (dstLen != xLen) {
            throw new IllegalArgumentException(
                    "Slice length mismatch in axpy: " + dstLen + " vs " + xLen);
        }
        axpyFloat(dst, dstOff, alpha, x, xOff, dstLen);
    }

    public void axpyFloat(float alpha, Slice x) {
        axpyFloatChecked(
                (float[]) backing, offset, length, alpha, (float[]) x.backing, x.offset, x.length);
    }

    public static void axpyDouble(
            double[] dst, int dstOff, double alpha, double[] x, int xOff, int len) {
        for (int i = 0; i < len; i++) {
            dst[dstOff + i] += alpha * x[xOff + i];
        }
    }

    public static void axpyDoubleChecked(
            double[] dst, int dstOff, int dstLen, double alpha, double[] x, int xOff, int xLen) {
        if (dstLen != xLen) {
            throw new IllegalArgumentException(
                    "Slice length mismatch in axpy: " + dstLen + " vs " + xLen);
        }
        axpyDouble(dst, dstOff, alpha, x, xOff, dstLen);
    }

    public void axpyDouble(double alpha, Slice x) {
        axpyDoubleChecked(
                (double[]) backing,
                offset,
                length,
                alpha,
                (double[]) x.backing,
                x.offset,
                x.length);
    }

    // ---------------------------------------------------------------- Object contract

    /**
     * Returns the index of the first mismatch between {@code this} and {@code other}, or {@code -1}
     * if they are equal ({@code BIP078-D2}).
     */
    public int mismatch(Slice other) {
        if (this == other) {
            return -1;
        }
        if (backing instanceof Float16[] a && other.backing instanceof Float16[] b) {
            return ArraySupport.mismatchHalfFloat(a, offset, length, b, other.offset, other.length);
        }
        if (backing instanceof BFloat16[] a && other.backing instanceof BFloat16[] b) {
            return ArraySupport.mismatchHalfFloat(a, offset, length, b, other.offset, other.length);
        }
        if (backing instanceof Object[] a && other.backing instanceof Object[] b) {
            return ArraySupport.mismatchObjectRange(
                    a, offset, length, b, other.offset, other.length);
        }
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

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof Slice other) || length != other.length) {
            return false;
        }
        if (backing instanceof Object[] a && other.backing instanceof Object[] b) {
            for (int i = 0; i < length; i++) {
                if (!Operators.structuralEqual(
                        Values.fromJava(a[offset + i]), Values.fromJava(b[other.offset + i]))) {
                    return false;
                }
            }
            return true;
        }
        if (backing.getClass() != other.backing.getClass()) {
            return false;
        }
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

    @Override
    public int hashCode() {
        int h = 1;
        for (int i = 0; i < length; i++) {
            Object e = ArraySupport.get(backing, offset + i);
            h = 31 * h + (e == null ? 0 : e.hashCode());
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
            sb.append(
                    org.babblelang.runtime.jvm.natives.ConvertFunction.toStringValue(
                            ArraySupport.get(backing, offset + i)));
        }
        sb.append(']');
        return sb.toString();
    }
}
