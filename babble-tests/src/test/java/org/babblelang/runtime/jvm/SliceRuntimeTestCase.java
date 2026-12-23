package org.babblelang.runtime.jvm;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** Direct Java-value unit tests for {@link Slice} and {@link ArraySupport} bulk/binary edges. */
public class SliceRuntimeTestCase {

    @Test
    public void testSliceEqualsAndCopyAcrossAllBackingTypes() {
        assertEquals(Slice.ofArray(new byte[] {1, 2}), Slice.ofArray(new byte[] {1, 2}));
        assertNotEquals(Slice.ofArray(new byte[] {1, 2}), Slice.ofArray(new byte[] {1, 3}));
        assertNotEquals(Slice.ofArray(new byte[] {1, 2}), Slice.ofArray(new byte[] {1}));
        assertNotEquals(Slice.ofArray(new byte[] {1, 2}), "not-a-slice");
        assertNotEquals(Slice.ofArray(new byte[] {1, 2}), Slice.ofArray(new int[] {1, 2}));

        assertEquals(Slice.ofArray(new short[] {3, 4}), Slice.ofArray(new short[] {3, 4}));
        assertNotEquals(Slice.ofArray(new short[] {3, 4}), Slice.ofArray(new short[] {3, 5}));
        assertEquals(Slice.ofArray(new char[] {'a', 'b'}), Slice.ofArray(new char[] {'a', 'b'}));
        assertNotEquals(Slice.ofArray(new char[] {'a', 'b'}), Slice.ofArray(new char[] {'a', 'c'}));
        assertEquals(Slice.ofArray(new int[] {5, 6}), Slice.ofArray(new int[] {5, 6}));
        assertNotEquals(Slice.ofArray(new int[] {5, 6}), Slice.ofArray(new int[] {5, 7}));
        assertEquals(Slice.ofArray(new long[] {7L, 8L}), Slice.ofArray(new long[] {7L, 8L}));
        assertNotEquals(Slice.ofArray(new long[] {7L, 8L}), Slice.ofArray(new long[] {7L, 9L}));
        assertEquals(
                Slice.ofArray(new float[] {1.0f, Float.NaN}),
                Slice.ofArray(new float[] {1.0f, Float.NaN}));
        assertNotEquals(
                Slice.ofArray(new float[] {1.0f, 2.0f}), Slice.ofArray(new float[] {1.0f, 3.0f}));
        assertEquals(
                Slice.ofArray(new double[] {1.0, Double.NaN}),
                Slice.ofArray(new double[] {1.0, Double.NaN}));
        assertNotEquals(
                Slice.ofArray(new double[] {1.0, 2.0}), Slice.ofArray(new double[] {1.0, 3.0}));
        assertEquals(
                Slice.ofArray(new boolean[] {true, false}),
                Slice.ofArray(new boolean[] {true, false}));
        assertNotEquals(
                Slice.ofArray(new boolean[] {true, false}),
                Slice.ofArray(new boolean[] {true, true}));
        assertEquals(
                Slice.ofArray(new Object[] {"a", null}), Slice.ofArray(new Object[] {"a", null}));
        assertNotEquals(
                Slice.ofArray(new Object[] {"a", "b"}), Slice.ofArray(new Object[] {"a", "c"}));
        Slice self = Slice.ofArray(new int[] {1, 2});
        assertEquals(self, self);
    }

    @Test
    public void testSliceCopyAndValidationEdges() {
        assertThrows(NullPointerException.class, () -> Slice.ofArray(null));
        assertThrows(
                ArrayIndexOutOfBoundsException.class, () -> Slice.ofRange(new int[] {1, 2}, -1, 1));
        assertThrows(
                ArrayIndexOutOfBoundsException.class, () -> Slice.ofLen(new int[] {1, 2}, 0, -1));
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> Slice.ofArray(new int[] {1, 2}).splitAt(3));
        assertThrows(
                IllegalArgumentException.class, () -> Slice.ofArray(new int[] {1, 2}).chunks(0));

        Slice s1 = Slice.ofArray(new int[] {1, 2, 3});
        int[] dst = new int[3];
        s1.copyTo(dst, 0, 0, 3);
        assertArrayEquals(new int[] {1, 2, 3}, dst);
        s1.copyTo(Slice.ofArray(dst), 0, 0, 0);
        assertThrows(ArrayIndexOutOfBoundsException.class, () -> s1.copyTo(dst, 0, 0, -1));
        assertThrows(ArrayIndexOutOfBoundsException.class, () -> s1.copyTo(dst, 0, 1, 3));
        assertThrows(ArrayIndexOutOfBoundsException.class, () -> s1.copyTo(dst, 1, 0, 3));

        Slice dstSlice = Slice.ofArray(new int[3]);
        ArraySupport.copyToAny(new int[] {9, 8, 7}, 0, dstSlice, 0, 3, null);
        assertEquals(9, dstSlice.getInt(0));
        ArraySupport.copyToAny(new int[] {1}, 0, dstSlice, 0, 0, null);
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ArraySupport.copyToAny(new int[] {1}, 0, dstSlice, 0, -1, null));
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ArraySupport.copyToAny(new int[] {1}, 0, dstSlice, 0, 2, null));
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ArraySupport.copyToAny(new int[] {1, 2, 3, 4}, 0, dstSlice, 0, 4, null));

        assertThrows(
                IllegalArgumentException.class,
                () ->
                        Slice.dotDoubleChecked(
                                new double[] {1.0, 2.0}, 0, 2, new double[] {1.0}, 0, 1));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        Slice.axpyDoubleChecked(
                                new double[] {1.0, 2.0}, 0, 2, 2.0, new double[] {1.0}, 0, 1));
    }

    @Test
    public void testSliceEqualsHashCodeAndMembers() {
        Slice sInt = Slice.ofArray(new int[] {1, 2});
        assertEquals(sInt, sInt);
        assertNotEquals(sInt, "not-a-slice");
        assertNotEquals(sInt, Slice.ofArray(new int[] {1}));
        assertNotEquals(sInt, Slice.ofArray(new long[] {1L, 2L}));
        assertEquals(Slice.ofArray(new byte[] {1, 2}), Slice.ofArray(new byte[] {1, 2}));
        assertEquals(Slice.ofArray(new short[] {1, 2}), Slice.ofArray(new short[] {1, 2}));
        assertEquals(Slice.ofArray(new long[] {1L, 2L}), Slice.ofArray(new long[] {1L, 2L}));
        assertEquals(Slice.ofArray(new float[] {1f, 2f}), Slice.ofArray(new float[] {1f, 2f}));
        assertEquals(
                Slice.ofArray(new double[] {1.0, 2.0}), Slice.ofArray(new double[] {1.0, 2.0}));
        assertEquals(Slice.ofArray(new char[] {'a', 'b'}), Slice.ofArray(new char[] {'a', 'b'}));
        assertEquals(
                Slice.ofArray(new boolean[] {true, false}),
                Slice.ofArray(new boolean[] {true, false}));
        Slice sObj = Slice.ofArray(new Object[] {null, "a"});
        assertEquals(sObj, Slice.ofArray(new Object[] {null, "a"}));
        assertNotEquals(sObj, Slice.ofArray(new Object[] {"b", "a"}));
        assertNotEquals(0, sObj.hashCode());
        assertEquals("[null, a]", sObj.toString());

        // 2-arg copyTo and overlapping copyTo
        int[] buf = new int[] {1, 2, 3, 4};
        Slice s2 = Slice.ofRange(buf, 0, 2);
        int[] out = new int[4];
        s2.copyTo(out, 1);
        assertArrayEquals(new int[] {0, 1, 2, 0}, out);
        // Overlapping Object[] copy via copyRange slow path
        Object[] oa = new Object[] {"a", "b", "c", "d"};
        Number[] na = new Number[] {1, 2, 3, 4};
        ArraySupport.copyRange(na, 0, 4, 0, oa, 0, 4, 1, 2, null);
        assertEquals(1, oa[1]);
        ArraySupport.copyRange(oa, 0, 4, 0, oa, 0, 4, 1, 2, null);

        // SliceMembers dynamic dispatch & arity checks
        Callable asSlice = SliceMembers.arrayMember(buf, "asSlice");
        assertEquals(4, ((Slice) asSlice.call(null, new Object[0], null, null)).size());
        Callable arrSlice = SliceMembers.arrayMember(buf, "slice");
        assertEquals(4, ((Slice) arrSlice.call(null, new Object[0], null, null)).size());
        assertEquals(2, ((Slice) arrSlice.call(null, new Object[] {0, 2}, null, null)).size());
        assertThrows(
                BabbleException.class, () -> arrSlice.call(null, new Object[] {1}, null, null));
        Callable arrSliceLen = SliceMembers.arrayMember(buf, "sliceLen");
        assertEquals(2, ((Slice) arrSliceLen.call(null, new Object[] {1, 2}, null, null)).size());
        assertThrows(
                BabbleException.class, () -> arrSliceLen.call(null, new Object[] {1}, null, null));
        assertNull(SliceMembers.arrayMember(buf, "unknown"));

        Callable slSlice = (Callable) SliceMembers.member(s2, "slice");
        assertSame(s2, slSlice.call(null, new Object[0], null, null));
        assertThrows(BabbleException.class, () -> slSlice.call(null, new Object[] {1}, null, null));
        Callable slFill = (Callable) SliceMembers.member(s2, "fill");
        slFill.call(null, new Object[] {9}, null, null);
        slFill.call(null, new Object[] {8, 1}, null, null);
        assertThrows(BabbleException.class, () -> slFill.call(null, new Object[0], null, null));
        Callable slCopy = (Callable) SliceMembers.member(s2, "copyTo");
        slCopy.call(null, new Object[] {out, 0, 0, 2}, null, null);
        assertThrows(BabbleException.class, () -> slCopy.call(null, new Object[0], null, null));
        assertEquals(
                Boolean.TRUE,
                ((Callable) SliceMembers.member(s2, "equals"))
                        .call(null, new Object[] {s2}, null, null));
        assertNotNull(
                ((Callable) SliceMembers.member(s2, "hashCode"))
                        .call(null, new Object[0], null, null));
        assertNotNull(
                ((Callable) SliceMembers.member(s2, "toString"))
                        .call(null, new Object[0], null, null));
        assertThrows(BabbleException.class, () -> SliceMembers.member(s2, "bogus"));
        assertThrows(
                BabbleException.class,
                () -> SliceMembers.member(Slice.ofArray(new byte[4]), "bogus"));
    }

    @Test
    public void testArraySupportBulkCopyAndFillEdges() {
        byte[] b = new byte[4];
        ArraySupport.fillRange(b, 1, 3, (byte) 5);
        assertEquals(5, b[1]);
        short[] s = new short[4];
        ArraySupport.fillRange(s, 1, 3, (short) 6);
        assertEquals(6, s[1]);
        char[] c = new char[4];
        ArraySupport.fillRange(c, 1, 3, 'k');
        assertEquals('k', c[1]);
        long[] l = new long[4];
        ArraySupport.fillRange(l, 1, 3, 7L);
        assertEquals(7L, l[1]);
        float[] f = new float[4];
        ArraySupport.fillRange(f, 1, 3, 2.5f);
        assertEquals(2.5f, f[1]);
        double[] d = new double[4];
        ArraySupport.fillRange(d, 1, 3, 3.5);
        assertEquals(3.5, d[1]);
        boolean[] z = new boolean[4];
        ArraySupport.fillRange(z, 1, 3, true);
        assertTrue(z[1]);

        // copyOf & copyTo across all 8 primitive types
        assertEquals(2, ArraySupport.copyOf(b, 2).length);
        assertEquals(2, ArraySupport.copyOf(s, 2).length);
        assertEquals(2, ArraySupport.copyOf(new int[3], 2).length);
        assertEquals(2, ArraySupport.copyOf(l, 2).length);
        assertEquals(2, ArraySupport.copyOf(f, 2).length);
        assertEquals(2, ArraySupport.copyOf(d, 2).length);
        assertEquals(2, ArraySupport.copyOf(z, 2).length);
        assertEquals(2, ArraySupport.copyOf(c, 2).length);
        assertThrows(NegativeArraySizeException.class, () -> ArraySupport.copyOf(b, -1));
        assertThrows(
                BabbleException.class, () -> ArraySupport.copyOfAny(new String[] {"a"}, 3, false));
        assertEquals(
                Float16.ZERO,
                ((Float16[]) ArraySupport.copyOfAny(new Float16[] {Float16.ZERO}, 2, true))[1]);
        assertEquals(
                BFloat16.ZERO,
                ((BFloat16[]) ArraySupport.copyOfAny(new BFloat16[] {BFloat16.ZERO}, 2, true))[1]);

        ArraySupport.copyTo(b, 0, b, 1, 2);
        ArraySupport.copyTo(s, 0, s, 1, 2);
        ArraySupport.copyTo(l, 0, l, 1, 2);
        ArraySupport.copyTo(f, 0, f, 1, 2);
        ArraySupport.copyTo(d, 0, d, 1, 2);
        ArraySupport.copyTo(z, 0, z, 1, 2);
        ArraySupport.copyTo(c, 0, c, 1, 2);

        // copyForward across all 8 primitive types + copyForwardAny (fast, overlapping, len<=0)
        ArraySupport.copyForward(b, 0, b, 1, 2);
        ArraySupport.copyForward(b, 1, b, 0, 2);
        ArraySupport.copyForward(b, 0, b, 0, 0);
        ArraySupport.copyForward(s, 0, s, 1, 2);
        ArraySupport.copyForward(s, 1, s, 0, 2);
        ArraySupport.copyForward(s, 0, s, 0, 0);
        ArraySupport.copyForward(c, 0, c, 1, 2);
        ArraySupport.copyForward(c, 1, c, 0, 2);
        ArraySupport.copyForward(c, 0, c, 0, 0);
        ArraySupport.copyForward(l, 0, l, 1, 2);
        ArraySupport.copyForward(l, 1, l, 0, 2);
        ArraySupport.copyForward(l, 0, l, 0, 0);
        ArraySupport.copyForward(f, 0, f, 1, 2);
        ArraySupport.copyForward(f, 1, f, 0, 2);
        ArraySupport.copyForward(f, 0, f, 0, 0);
        ArraySupport.copyForward(d, 0, d, 1, 2);
        ArraySupport.copyForward(d, 1, d, 0, 2);
        ArraySupport.copyForward(d, 0, d, 0, 0);
        ArraySupport.copyForward(z, 0, z, 1, 2);
        ArraySupport.copyForward(z, 1, z, 0, 2);
        ArraySupport.copyForward(z, 0, z, 0, 0);
        int[] a = new int[] {1, 2, 3, 4};
        ArraySupport.copyForward(a, 0, a, 1, 2);
        ArraySupport.copyForward(a, 1, a, 0, 2);
        ArraySupport.copyForward(a, 0, a, 0, 0);
        Object[] oa = new Object[] {"x", "y", "z"};
        ArraySupport.copyForwardAny(oa, 0, oa, 1, 2);
        ArraySupport.copyForwardAny(oa, 1, oa, 0, 2);
        ArraySupport.copyForwardAny(oa, 0, oa, 0, 0);

        ArraySupport.copyTo(a, 0, a, 1, 3);
        ArraySupport.copyTo(a, 1, a, 0, 3);
        ArraySupport.copyTo(a, 0, a, 0, 0);
        assertThrows(
                ArrayIndexOutOfBoundsException.class, () -> ArraySupport.copyTo(a, 0, a, 0, -1));
        assertThrows(
                ArrayIndexOutOfBoundsException.class, () -> ArraySupport.copyTo(a, 0, a, 2, 3));

        // ByteArrayLittleEndian out-of-bounds cold paths
        byte[] small = new byte[1];
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ByteArrayLittleEndian.getI16LE(small, 0));
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ByteArrayLittleEndian.getI16BE(small, 0));
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ByteArrayLittleEndian.getU16LE(small, 0));
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ByteArrayLittleEndian.getU16BE(small, 0));
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ByteArrayLittleEndian.getI32LE(small, 0));
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ByteArrayLittleEndian.getI32BE(small, 0));
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ByteArrayLittleEndian.getI64LE(small, 0));
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ByteArrayLittleEndian.getI64BE(small, 0));
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ByteArrayLittleEndian.setI16LE(small, 0, 1));
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ByteArrayLittleEndian.setI16BE(small, 0, 1));
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ByteArrayLittleEndian.setI32LE(small, 0, 1));
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ByteArrayLittleEndian.setI32BE(small, 0, 1));
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ByteArrayLittleEndian.setI64LE(small, 0, 1L));
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ByteArrayLittleEndian.setI64BE(small, 0, 1L));

        // ArraySupport direct helper edge branches
        assertFalse(ArraySupport.matchesBabbleArray(null, "T", 1));
        assertFalse(ArraySupport.matchesBabbleArray("x", "T", 1));
        assertFalse(ArraySupport.matchesBabbleArray(new Object[0], "T", 0));
        assertFalse(ArraySupport.matchesBabbleArray(new Object[0], null, 1));
        assertFalse(ArraySupport.matchesBabbleArray(new String[0], "T", 2));
        assertFalse(ArraySupport.isArray(null));
        assertFalse(ArraySupport.isArray("not-an-array"));
        assertTrue(ArraySupport.isArray(new int[1]));
        assertEquals(2, ArraySupport.size(ArraySupport.newArray(null, 2)));
        assertEquals(1, ArraySupport.size(ArraySupport.of(String.class, new Object[] {"a"})));
        assertThrows(NullPointerException.class, () -> ArraySupport.from(String.class, null, null));
        assertThrows(BabbleException.class, () -> ArraySupport.from(String.class, 42, null));
        assertThrows(
                NullPointerException.class,
                () -> ArraySupport.fromBabble("T", "T", null, 0, null, null));
        assertThrows(
                BabbleException.class, () -> ArraySupport.fromBabble("T", "T", null, 0, 42, null));
        assertNotNull(ArraySupport.member(a, "equals"));
        assertNotNull(ArraySupport.member(a, "hashCode"));
        assertNotNull(ArraySupport.member(a, "toString"));
        assertThrows(BabbleException.class, () -> ArraySupport.member(a, "length"));
        ArraySupport.fillAny(new Object[2], 0, 2, "v");
        ArraySupport.fillAny(new byte[2], 0, 2, (byte) 1);
        ArraySupport.fillAny(new short[2], 0, 2, (short) 1);
        ArraySupport.fillAny(new int[2], 0, 2, 1);
        ArraySupport.fillAny(new long[2], 0, 2, 1L);
        ArraySupport.fillAny(new float[2], 0, 2, 1f);
        ArraySupport.fillAny(new double[2], 0, 2, 1.0);
        ArraySupport.fillAny(new boolean[2], 0, 2, true);
        ArraySupport.fillAny(new char[2], 0, 2, 'a');
        assertEquals(
                Boolean.TRUE,
                ((Callable) ArraySupport.member(a, "equals"))
                        .call(null, new Object[] {a}, null, null));
        assertNotNull(
                ((Callable) ArraySupport.member(a, "hashCode"))
                        .call(null, new Object[0], null, null));
        assertNotNull(
                ((Callable) ArraySupport.member(a, "toString"))
                        .call(null, new Object[0], null, null));
        Callable fillM = (Callable) ArraySupport.member(a, "fill");
        fillM.call(null, new Object[] {4}, null, null);
        fillM.call(null, new Object[] {5, 1}, null, null);
        fillM.call(null, new Object[] {6, 1, 2}, null, null);
        assertThrows(BabbleException.class, () -> fillM.call(null, new Object[0], null, null));
        Callable copyOfM = (Callable) ArraySupport.member(a, "copyOf");
        assertEquals(4, ArraySupport.size(copyOfM.call(null, new Object[0], null, null)));
        assertEquals(2, ArraySupport.size(copyOfM.call(null, new Object[] {2}, null, null)));
        Callable copyToM = (Callable) ArraySupport.member(a, "copyTo");
        int[] dst2 = new int[4];
        copyToM.call(null, new Object[] {dst2}, null, null);
        copyToM.call(null, new Object[] {dst2, 0}, null, null);
        copyToM.call(null, new Object[] {dst2, 0, 0}, null, null);
        copyToM.call(null, new Object[] {dst2, 0, 0, 2}, null, null);
        assertEquals(1L, ((Long[]) ArraySupport.from(Long.class, java.util.List.of(1), null))[0]);
        assertTrue(ArraySupport.contains(new int[] {1, 2}, 2));
        assertFalse(ArraySupport.contains(new int[] {1, 2}, 9));
        assertTrue(ArraySupport.contains(new Object[] {null, "a"}, null));
        assertFalse(ArraySupport.contains(new Object[] {"a"}, null));
    }
}
