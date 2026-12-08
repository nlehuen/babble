package org.babblelang.runtime.jvm;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import javax.script.SimpleBindings;
import org.babblelang.compiler.BabbleCompiler;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ByteArrayLittleEndian}, {@link ArraySupport} bulk {@code fill*}/{@code
 * copyForward*} helpers, and {@code -O2} expression-position / statement-position JVM emission
 * ({@code BIP064-P4}).
 */
public class ByteArrayLittleEndianAndBulkArrayTestCase {

    @Test
    public void testLittleEndianFastAndOutOfBoundsPaths() {
        byte[] buf = new byte[10];
        ByteArrayLittleEndian.setI16LE(buf, 1, 0x1234);
        assertEquals(0x1234, ByteArrayLittleEndian.getU16LE(buf, 1));

        ByteArrayLittleEndian.setI32LE(buf, 2, 0x89AB_CDEF);
        assertEquals(0x89AB_CDEF, ByteArrayLittleEndian.getI32LE(buf, 2));

        ByteArrayLittleEndian.setI64LE(buf, 1, 0x0123_4567_89AB_CDEFL);
        assertEquals(0x0123_4567_89AB_CDEFL, ByteArrayLittleEndian.getI64LE(buf, 1));

        // Negative & trailing OOB reads throw exact BALOAD index
        ArrayIndexOutOfBoundsException neg16 =
                assertThrows(
                        ArrayIndexOutOfBoundsException.class,
                        () -> ByteArrayLittleEndian.getU16LE(buf, -1));
        assertEquals("Index -1 out of bounds for length 10", neg16.getMessage());

        ArrayIndexOutOfBoundsException end16 =
                assertThrows(
                        ArrayIndexOutOfBoundsException.class,
                        () -> ByteArrayLittleEndian.getU16LE(buf, 9));
        assertEquals("Index 10 out of bounds for length 10", end16.getMessage());

        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ByteArrayLittleEndian.getI32LE(buf, -1));
        assertThrows(
                ArrayIndexOutOfBoundsException.class, () -> ByteArrayLittleEndian.getI32LE(buf, 8));
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ByteArrayLittleEndian.getI64LE(buf, -1));
        assertThrows(
                ArrayIndexOutOfBoundsException.class, () -> ByteArrayLittleEndian.getI64LE(buf, 5));

        // Partial OOB writes mutate prefix bytes before throwing exact BASTORE index
        byte[] shortDst = new byte[5];
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ByteArrayLittleEndian.setI16LE(shortDst, 4, 0x55AA));
        assertEquals((byte) 0xAA, shortDst[4]);

        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ByteArrayLittleEndian.setI16LE(shortDst, -1, 0x55AA));

        byte[] midDst = new byte[5];
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ByteArrayLittleEndian.setI32LE(midDst, 2, 0x1122_3344));
        assertEquals((byte) 0x44, midDst[2]);
        assertEquals((byte) 0x33, midDst[3]);
        assertEquals((byte) 0x22, midDst[4]);
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ByteArrayLittleEndian.setI32LE(midDst, -1, 0x1122_3344));

        byte[] wideDst = new byte[6];
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ByteArrayLittleEndian.setI64LE(wideDst, 1, 0x0807_0605_0403_0201L));
        assertEquals((byte) 1, wideDst[1]);
        assertEquals((byte) 5, wideDst[5]);
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ByteArrayLittleEndian.setI64LE(wideDst, -1, 1L));
    }

    @Test
    public void testBulkFillAndCopyForwardAcrossAllArrayTypes() {
        // byte[]
        byte[] b = new byte[5];
        ArraySupport.fill(b, 99, 0, (byte) 1);
        ArraySupport.fill(b, -5, -2, (byte) 1);
        ArraySupport.fill(b, 1, 3, (byte) 7);
        assertArrayEquals(new byte[] {0, 7, 7, 7, 0}, b);
        assertThrows(
                ArrayIndexOutOfBoundsException.class, () -> ArraySupport.fill(b, -1, 2, (byte) 1));
        assertThrows(
                ArrayIndexOutOfBoundsException.class, () -> ArraySupport.fill(b, 3, 4, (byte) 9));
        assertEquals((byte) 9, b[4]);

        byte[] b2 = new byte[] {1, 2, 3, 4, 5};
        ArraySupport.copyForward(b2, 99, b2, -99, 0);
        // Non-overlapping & backward self-copy
        ArraySupport.copyForward(b2, 0, b2, 2, 2);
        assertArrayEquals(new byte[] {3, 4, 3, 4, 5}, b2);
        // Disjoint later self-copy (dstOff - srcOff >= len)
        ArraySupport.copyForward(b2, 3, b2, 0, 2);
        assertArrayEquals(new byte[] {3, 4, 3, 3, 4}, b2);
        // LZ77 RLE forward overlap (0 < dstOff - srcOff < len)
        byte[] rle = new byte[] {9, 0, 0, 0, 0};
        ArraySupport.copyForward(rle, 1, rle, 0, 4);
        assertArrayEquals(new byte[] {9, 9, 9, 9, 9}, rle);
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ArraySupport.copyForward(b2, -1, b, 0, 2));
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ArraySupport.copyForward(b2, 4, b, 0, 2));
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ArraySupport.copyForward(b2, 0, b, -1, 2));
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ArraySupport.copyForward(b2, 0, b, 4, 2));

        // int[]
        int[] ia = new int[4];
        ArraySupport.fill(ia, 10, 0, 1);
        ArraySupport.fill(ia, 0, 4, 11);
        assertArrayEquals(new int[] {11, 11, 11, 11}, ia);
        assertThrows(ArrayIndexOutOfBoundsException.class, () -> ArraySupport.fill(ia, -1, 1, 5));
        assertThrows(ArrayIndexOutOfBoundsException.class, () -> ArraySupport.fill(ia, 2, 3, 5));

        int[] ib = new int[] {5, 0, 0, 0};
        ArraySupport.copyForward(ib, 0, ib, 0, 0);
        ArraySupport.copyForward(ib, 1, ib, 0, 3);
        assertArrayEquals(new int[] {5, 5, 5, 5}, ib);
        ArraySupport.copyForward(ia, 0, ib, 1, 2);
        ArraySupport.copyForward(ib, 0, ib, 2, 2);
        ArraySupport.copyForward(ib, 2, ib, 0, 2);
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ArraySupport.copyForward(ia, -1, ib, 0, 1));
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ArraySupport.copyForward(ia, 3, ib, 0, 2));
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ArraySupport.copyForward(ia, 0, ib, -1, 1));
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ArraySupport.copyForward(ia, 0, ib, 3, 2));

        // fillAny & copyForwardAny across long[], double[], short[], float[], boolean[], char[],
        // Object[]
        long[] la = new long[3];
        ArraySupport.fillAny(la, 0, 0, 1L);
        ArraySupport.fillAny(la, 0, 3, 42L);
        assertEquals(42L, la[2]);
        ArraySupport.copyForwardAny(la, 0, new long[] {7L, 8L, 9L}, 0, 3);
        ArraySupport.copyForwardAny(la, 1, la, 0, 2);
        assertArrayEquals(new long[] {7L, 7L, 7L}, la);

        double[] da = new double[2];
        ArraySupport.fillAny(da, 0, 2, 3.5);
        assertEquals(3.5, da[1]);

        short[] sa = new short[2];
        ArraySupport.fillAny(sa, 0, 2, (short) 9);
        assertEquals((short) 9, sa[1]);

        float[] fa = new float[2];
        ArraySupport.fillAny(fa, 0, 2, 1.25f);
        assertEquals(1.25f, fa[1]);

        boolean[] za = new boolean[2];
        ArraySupport.fillAny(za, 0, 2, true);
        assertEquals(true, za[1]);

        char[] ca = new char[2];
        ArraySupport.fillAny(ca, 0, 2, 'Q');
        assertEquals('Q', ca[1]);

        String[] oa = new String[3];
        ArraySupport.fillAny(oa, 0, 3, "hi");
        ArraySupport.fillAny(oa, 1, 1, null);
        assertNull(oa[1]);
        assertThrows(
                ArrayStoreException.class,
                () -> ArraySupport.fillAny(oa, 0, 2, Integer.valueOf(5)));
        assertThrows(
                ArrayIndexOutOfBoundsException.class, () -> ArraySupport.fillAny(oa, -1, 2, "x"));
        assertThrows(
                ArrayIndexOutOfBoundsException.class, () -> ArraySupport.fillAny(oa, 2, 3, "x"));

        Object[] anySrc = new Object[] {"a", "b"};
        ArraySupport.copyForwardAny(oa, 0, oa, 0, 0);
        // Covariant Object[] -> String[] falls back to element-checked copy
        ArraySupport.copyForwardAny(oa, 0, anySrc, 0, 2);
        assertEquals("b", oa[1]);
        ArraySupport.copyForwardAny(oa, 0, oa, 1, 2);
        ArraySupport.copyForwardAny(oa, 2, oa, 0, 1);
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ArraySupport.copyForwardAny(oa, -1, anySrc, 0, 1));
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ArraySupport.copyForwardAny(oa, 2, anySrc, 0, 2));
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ArraySupport.copyForwardAny(oa, 0, anySrc, -1, 1));
        assertThrows(
                ArrayIndexOutOfBoundsException.class,
                () -> ArraySupport.copyForwardAny(oa, 0, anySrc, 1, 2));
    }

    @Test
    public void testO2ExpressionPositionValueNeededArrayOps() throws Exception {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, "compile");
        engine.put(BabbleCompiler.OPT_LEVEL, 2);
        String src =
                """
                def exprFill = fn (a: mut array of byte): any? -> (
                    for i in 0..<a.size() then (a.set(i, byte(3)))
                )
                def exprCopy = fn (d: mut array of byte, s: array of byte): any? -> (
                    for i in 0..<s.size() then (d.set(i, s.get(i)))
                )
                def exprSet32 = fn (d: mut array of byte, v: int): any? -> (
                    d.set(0, byte(v & 255)); d.set(1, byte((v >>> 8) & 255))
                    d.set(2, byte((v >>> 16) & 255)); d.set(3, byte((v >>> 24) & 255))
                )
                def a = array of byte(4)
                def b = array of byte(4)
                assert(exprFill(a) == null and exprCopy(b, a) == null and exprSet32(b, 67305985) == null)
                b.get(3)
                """;
        Object res = engine.compile(src).eval(new SimpleBindings());
        assertEquals((byte) 4, ((Number) res).byteValue());
    }
}
