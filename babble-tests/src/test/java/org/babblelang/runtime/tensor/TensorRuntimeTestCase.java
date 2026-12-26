package org.babblelang.runtime.tensor;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import org.babblelang.runtime.jvm.BFloat16;
import org.babblelang.runtime.jvm.Float16;
import org.babblelang.runtime.jvm.RuntimeDiagnosticFormat;
import org.babblelang.runtime.jvm.Tuple;
import org.babblelang.runtime.jvm.Types;
import org.babblelang.runtime.jvm.Values;
import org.babblelang.runtime.jvm.mmap.FfmMappedRegion;
import org.babblelang.runtime.jvm.mmap.HeapByteMappedRegion;
import org.babblelang.runtime.jvm.mmap.MappedFile;
import org.babblelang.runtime.jvm.mmap.MappedFiles;
import org.babblelang.runtime.jvm.mmap.MappedRegion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Direct Java-value tests for {@code BIP033-I3} mmap, quantization kernels, and {@link Tensor}. */
public class TensorRuntimeTestCase {

    @Test
    public void ffmMappedRegionReadsAndSlices(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("sample.bin");
        ByteBuffer buf = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN);
        buf.put((byte) 0x7A);
        buf.put((byte) 0x00);
        buf.putShort((short) -1234);
        buf.putInt(0x11223344);
        buf.putLong(0x0102030405060708L);
        buf.putFloat(3.25f);
        buf.putDouble(-6.5);
        Files.write(f, buf.array());

        try (MappedFile mf = MappedFiles.openRead(f)) {
            assertEquals(32L, mf.size());
            assertFalse(mf.isClosed());
            assertInstanceOf(FfmMappedRegion.class, mf);
            assertEquals((byte) 0x7A, mf.getByte(0));
            assertEquals((short) -1234, mf.getShortLE(2));
            assertEquals(0x11223344, mf.getIntLE(4));
            assertEquals(0x0102030405060708L, mf.getLongLE(8));
            assertEquals(3.25f, mf.getFloatLE(16));
            assertEquals(-6.5, mf.getDoubleLE(20));

            MappedRegion sub = mf.slice(16, 12);
            assertEquals(12L, sub.size());
            assertEquals(3.25f, sub.getFloatLE(0));
            assertEquals(-6.5, sub.getDoubleLE(4));

            byte[] dst = new byte[4];
            sub.getBytes(0, dst, 0, 4);
            assertEquals(
                    Float.floatToIntBits(3.25f),
                    ByteBuffer.wrap(dst).order(ByteOrder.LITTLE_ENDIAN).getInt(0));
            mf.load();
            mf.unload();
        }
    }

    @Test
    public void heapByteMappedRegionMatchesFfm() {
        ByteBuffer buf = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(42).putFloat(1.5f).putDouble(2.25);
        MappedRegion r = new HeapByteMappedRegion(buf.array());
        assertEquals(16L, r.size());
        assertEquals(42, r.getIntLE(0));
        assertEquals(1.5f, r.getFloatLE(4));
        assertEquals(2.25, r.getDoubleLE(8));
        MappedRegion s = r.slice(4, 12);
        assertEquals(1.5f, s.getFloatLE(0));
        assertEquals(2.25, s.getDoubleLE(4));
    }

    @Test
    public void quantizationKernelsRoundTripQ8_0AndQ4_0() {
        // Q8_0: 2 bytes f16 scale (0.5) + 32 signed int8 weights
        ByteBuffer q8 = ByteBuffer.allocate(34).order(ByteOrder.LITTLE_ENDIAN);
        q8.putShort(Float16.fromFloatBits(0.5f));
        float[] x = new float[32];
        float expectedDot = 0.0f;
        for (int i = 0; i < 32; i++) {
            byte w = (byte) (i - 16);
            q8.put(w);
            x[i] = i * 0.25f;
            expectedDot += (0.5f * w) * x[i];
        }
        MappedRegion r8 = new HeapByteMappedRegion(q8.array());
        assertEquals(
                -8.0f, QuantizationKernels.readElementAsFloat(r8, 0, StorageFormat.Q8_0, 0), 1e-5f);
        assertEquals(
                7.5f, QuantizationKernels.readElementAsFloat(r8, 0, StorageFormat.Q8_0, 31), 1e-5f);
        assertEquals(
                expectedDot,
                QuantizationKernels.dotRowFloat(r8, 0, StorageFormat.Q8_0, 0, x, 0, 32),
                1e-4f);

        // Q4_0: 2 bytes f16 scale (1.0) + 16 packed nibbles (lo = 0..15, hi = 16..31)
        ByteBuffer q4 = ByteBuffer.allocate(18).order(ByteOrder.LITTLE_ENDIAN);
        q4.putShort(Float16.fromFloatBits(1.0f));
        float expectedDot4 = 0.0f;
        for (int i = 0; i < 16; i++) {
            int lo = (i & 0x0F); // q0 = lo - 8
            int hi = ((15 - i) & 0x0F); // q1 = hi - 8
            q4.put((byte) (lo | (hi << 4)));
            expectedDot4 += (lo - 8) * x[i] + (hi - 8) * x[i + 16];
        }
        MappedRegion r4 = new HeapByteMappedRegion(q4.array());
        assertEquals(
                -8.0f, QuantizationKernels.readElementAsFloat(r4, 0, StorageFormat.Q4_0, 0), 1e-5f);
        assertEquals(
                7.0f, QuantizationKernels.readElementAsFloat(r4, 0, StorageFormat.Q4_0, 16), 1e-5f);
        assertEquals(
                expectedDot4,
                QuantizationKernels.dotRowFloat(r4, 0, StorageFormat.Q4_0, 0, x, 0, 32),
                1e-4f);

        // MXFP4: 1 byte E8M0 scale (e=127 -> 0.5f, so E2M1 values * 1.0) + 16 packed nibbles
        int[] kvals = {0, 1, 2, 3, 4, 6, 8, 12, 0, -1, -2, -3, -4, -6, -8, -12};
        ByteBuffer mxfp4 = ByteBuffer.allocate(17).order(ByteOrder.LITTLE_ENDIAN);
        mxfp4.put((byte) 127); // e8m0_to_fp32_half(127) = 0.5f
        float expectedDotMx = 0.0f;
        for (int i = 0; i < 16; i++) {
            int lo = i & 0x0F;
            int hi = (15 - i) & 0x0F;
            mxfp4.put((byte) (lo | (hi << 4)));
            expectedDotMx += (kvals[lo] * 0.5f) * x[i] + (kvals[hi] * 0.5f) * x[i + 16];
        }
        MappedRegion rMx = new HeapByteMappedRegion(mxfp4.array());
        assertEquals(
                0.0f,
                QuantizationKernels.readElementAsFloat(rMx, 0, StorageFormat.MXFP4, 0),
                1e-6f);
        assertEquals(
                6.0f,
                QuantizationKernels.readElementAsFloat(rMx, 0, StorageFormat.MXFP4, 7),
                1e-6f);
        assertEquals(
                -6.0f,
                QuantizationKernels.readElementAsFloat(rMx, 0, StorageFormat.MXFP4, 16),
                1e-6f);
        assertEquals(
                expectedDotMx,
                QuantizationKernels.dotRowFloat(rMx, 0, StorageFormat.MXFP4, 0, x, 0, 32),
                1e-4f);
        // Denormal E8M0 exponents e=0, e=1 and unaligned fallback
        assertEquals(Float.intBitsToFloat(0x00200000), QuantizationKernels.e8m0ToFp32Half(0), 0.0f);
        assertEquals(Float.intBitsToFloat(0x00400000), QuantizationKernels.e8m0ToFp32Half(1), 0.0f);
        assertEquals(1.0f, QuantizationKernels.e8m0ToFp32Half(128), 0.0f);
        assertEquals(
                (kvals[1] * 0.5f) * x[0] + (kvals[2] * 0.5f) * x[1],
                QuantizationKernels.dotRowFloat(rMx, 0, StorageFormat.MXFP4, 1, x, 0, 2),
                1e-5f);
        assertEquals(StorageFormat.MXFP4, StorageFormat.fromGgmlType(39));
        assertEquals(StorageFormat.MXFP4, StorageFormat.fromName("mxfp4"));
        assertEquals(StorageFormat.Q2_K, StorageFormat.fromGgmlType(10));
        assertEquals(StorageFormat.Q2_K, StorageFormat.fromName("q2_k"));
    }

    @Test
    public void quantizationKernelsQ4K_Q5K_Q6KConsistentBetweenReadAndDot() {
        float[] x = new float[256];
        for (int i = 0; i < 256; i++) {
            x[i] = ((i % 13) - 6) * 0.125f;
        }
        for (StorageFormat fmt :
                new StorageFormat[] {
                    StorageFormat.Q2_K, StorageFormat.Q4_K, StorageFormat.Q5_K, StorageFormat.Q6_K
                }) {
            byte[] block = new byte[fmt.blockBytes()];
            ByteBuffer bb = ByteBuffer.wrap(block).order(ByteOrder.LITTLE_ENDIAN);
            // Set valid small f16 scales at known positions
            if (fmt == StorageFormat.Q6_K) {
                for (int i = 0; i < 208; i++) block[i] = (byte) ((i * 37 + 11) & 0xFF);
                bb.putShort(208, Float16.fromFloatBits(0.25f));
            } else if (fmt == StorageFormat.Q2_K) {
                for (int i = 0; i < 80; i++) block[i] = (byte) ((i * 31 + 5) & 0xFF);
                bb.putShort(80, Float16.fromFloatBits(0.25f));
                bb.putShort(82, Float16.fromFloatBits(0.125f));
            } else {
                bb.putShort(0, Float16.fromFloatBits(0.25f));
                bb.putShort(2, Float16.fromFloatBits(0.125f));
                for (int i = 4; i < block.length; i++) block[i] = (byte) ((i * 29 + 7) & 0xFF);
            }
            MappedRegion reg = new HeapByteMappedRegion(block);
            float ref = 0.0f;
            for (int i = 0; i < 256; i++) {
                ref += QuantizationKernels.readElementAsFloat(reg, 0, fmt, i) * x[i];
            }
            float fused = QuantizationKernels.dotRowFloat(reg, 0, fmt, 0, x, 0, 256);
            assertEquals(ref, fused, 1e-3f, "Mismatch for " + fmt);
        }
    }

    @Test
    public void tensorViewsMatmulEinsumTopkAndFbipReuse() {
        Tensor a = Tensor.fromFloatArray(new float[] {1, 2, 3, 4, 5, 6}, 2, 3);
        Tensor b = Tensor.fromFloatArray(new float[] {7, 8, 9, 10, 11, 12}, 3, 2);
        Tensor c = a.matmul(b);
        assertArrayEquals(new int[] {2, 2}, c.shape());
        assertEquals(58.0f, (Float) c.get(0, 0), 1e-5f);
        assertEquals(64.0f, (Float) c.get(0, 1), 1e-5f);
        assertEquals(139.0f, (Float) c.get(1, 0), 1e-5f);
        assertEquals(154.0f, (Float) c.get(1, 1), 1e-5f);

        // Einsum parity with matmul
        Tensor e = Tensor.einsum("ik,kj->ij", a, b);
        assertEquals(c, e);

        // Transpose view shares storage (zero-copy)
        Tensor at = a.transpose(0, 1);
        assertTrue(at.isView());
        assertArrayEquals(new int[] {3, 2}, at.shape());
        assertEquals(4.0f, (Float) at.get(0, 1));

        // Topk
        Tensor v = Tensor.fromFloatArray(new float[] {1.0f, 5.0f, 3.0f, 9.0f, 2.0f}, 5);
        Tuple tk = v.topk(0, 2);
        Tensor vals = (Tensor) tk.get(0);
        Tensor idx = (Tensor) tk.get(1);
        assertEquals(9.0f, (Float) vals.get(0));
        assertEquals(5.0f, (Float) vals.get(1));
        assertEquals(3, idx.get(0));
        assertEquals(1, idx.get(1));

        // FBIP reuse on sliceUpdate & binaryOp
        Tensor cache = Tensor.zeros(DType.FLOAT, 4, 2);
        Tensor row = Tensor.fromFloatArray(new float[] {10.0f, 20.0f}, 1, 2);
        Tensor updated = cache.sliceUpdateReuse(0, 2, row);
        assertSame(cache, updated);
        assertEquals(10.0f, (Float) cache.get(2, 0));
        assertEquals(20.0f, (Float) cache.get(2, 1));

        // TensorBuilder
        TensorBuilder tb = Tensor.builder(DType.BFLOAT16, 2, 2);
        tb.set(new int[] {0, 1}, BFloat16.fromFloat(2.5f));
        Tensor built = tb.build();
        assertEquals(DType.BFLOAT16, built.dtype());
        assertEquals(2.5f, ((BFloat16) built.get(0, 1)).floatValue(), 1e-3f);
    }

    @Test
    public void runtimeTypesValuesAndE0611Classification() {
        Tensor t = Tensor.zeros(DType.FLOAT, 2, 3);
        assertEquals(Boolean.TRUE, Values.isBuiltin(t, "tensor"));
        assertTrue(Types.matches(t, "tensor|tensor of (float, 2, 3)|float:2:2,3"));
        assertTrue(Types.matches(t, "tensor|tensor of (float, dyn, 3)|float:2:-1,3"));
        assertTrue(Types.matches(t, "tensor|tensor|*: -1:".replace(" ", "")));
        assertFalse(Types.matches(t, "tensor|tensor of (float, 2, 4)|float:2:2,4"));

        TensorShapeException ex =
                assertThrows(
                        TensorShapeException.class,
                        () -> Types.check(t, "tensor|tensor of (float, 2, 4)|float:2:2,4"));
        assertEquals("E0611", RuntimeDiagnosticFormat.classifyCode(ex));
        assertEquals("tensor of (float, 2, 3)", Types.describe(t));

        // Values.same is reference identity for Tensor, while == is value equality
        Tensor t2 = Tensor.zeros(DType.FLOAT, 2, 3);
        assertEquals(t, t2);
        assertEquals(Values.hash(t), Values.hash(t2));
        assertFalse(Values.same(t, t2));
        assertTrue(Values.same(t, t));
    }

    @Test
    public void ffmMappedRegionEdgeCasesAndClosedGuards(@TempDir Path dir) throws Exception {
        Path empty = dir.resolve("empty.bin");
        Files.write(empty, new byte[0]);
        MappedFile mfEmpty = MappedFiles.openRead(empty);
        assertEquals(0L, mfEmpty.size());
        assertNotNull(((FfmMappedRegion) mfEmpty).nativeSegment());
        mfEmpty.load();
        mfEmpty.unload();
        mfEmpty.close();
        mfEmpty.close(); // idempotent close
        assertTrue(mfEmpty.isClosed());
        assertThrows(IllegalStateException.class, () -> mfEmpty.getByte(0));

        Path f = dir.resolve("slice.bin");
        Files.write(f, new byte[] {1, 2, 3, 4, 5, 6, 7, 8});
        MappedFile mf = MappedFiles.openRead(f);
        MappedRegion s = mf.slice(2, 4);
        assertThrows(IndexOutOfBoundsException.class, () -> mf.slice(-1, 2));
        assertThrows(IndexOutOfBoundsException.class, () -> mf.slice(6, 4));
        assertThrows(IndexOutOfBoundsException.class, () -> mf.getBytes(0, new byte[2], -1, 1));
        assertThrows(IndexOutOfBoundsException.class, () -> mf.getBytes(7, new byte[4], 0, 2));
        assertThrows(IndexOutOfBoundsException.class, () -> s.slice(-1, 1));
        assertThrows(IndexOutOfBoundsException.class, () -> s.slice(3, 2));
        assertThrows(IndexOutOfBoundsException.class, () -> s.getBytes(0, new byte[2], -1, 1));
        assertNotNull(s.slice(1, 2));
        mf.close();
        assertThrows(IllegalStateException.class, () -> s.getByte(0));
    }

    @Test
    public void halfFloatEdgeCasesAndObjectMethods() {
        Float16 h1 = Float16.fromDouble(Double.NaN);
        Float16 h2 = Float16.fromDouble(Double.POSITIVE_INFINITY);
        Float16 h3 = Float16.fromDouble(Double.NEGATIVE_INFINITY);
        Float16 h4 = Float16.fromDouble(1e-7);
        Float16 h5 = Float16.fromDouble(1e-30);
        Float16 h6 = Float16.fromDouble(1e10);
        assertTrue(h1.isNaN());
        assertTrue(h2.isInfinite());
        assertTrue(h3.isInfinite());
        assertTrue(Float16.isNaNBits(h1.rawBits()));
        assertTrue(Float16.isInfiniteBits(h2.rawBits()));
        assertFalse(Float16.isInfiniteBits(h4.rawBits()));
        assertEquals(0, Float16.compareBits(h4.rawBits(), h4.rawBits()));
        assertEquals(h4, Float16.fromBits(h4.rawBits()));
        assertEquals(h4.hashCode(), Float16.fromBits(h4.rawBits()).hashCode());
        assertNotEquals(h4, "not-f16");
        assertNotEquals(h4, h5);
        assertTrue(h6.isInfinite());
        assertTrue(h2.compareTo(h3) > 0);

        BFloat16 b1 = BFloat16.fromDouble(Double.NaN);
        BFloat16 b2 = BFloat16.fromDouble(Double.POSITIVE_INFINITY);
        BFloat16 b3 = BFloat16.fromDouble(Double.NEGATIVE_INFINITY);
        BFloat16 b4 = BFloat16.fromDouble(1e-40);
        BFloat16 b5 = BFloat16.fromDouble(1e-100);
        BFloat16 b6 = BFloat16.fromDouble(1e100);
        BFloat16 b7 = BFloat16.fromFloat(Float.NaN);
        assertTrue(b1.isNaN());
        assertTrue(b7.isNaN());
        assertTrue(b2.isInfinite());
        assertTrue(b3.isInfinite());
        assertTrue(BFloat16.isNaNBits(b1.rawBits()));
        assertTrue(BFloat16.isInfiniteBits(b2.rawBits()));
        assertFalse(BFloat16.isInfiniteBits(b4.rawBits()));
        assertEquals(0, BFloat16.compareBits(b4.rawBits(), b4.rawBits()));
        assertEquals(b4, BFloat16.fromBits(b4.rawBits()));
        assertEquals(b4.hashCode(), BFloat16.fromBits(b4.rawBits()).hashCode());
        assertNotEquals(b4, "not-bf16");
        assertNotEquals(b2, b5);
        assertTrue(b6.isInfinite());
        assertTrue(b2.compareTo(b3) > 0);
    }

    @Test
    public void heapByteMappedRegionAllReadsBoundsAndClose() {
        ByteBuffer buf = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        buf.put((byte) 7);
        buf.put((byte) 0);
        buf.putShort((short) 513);
        buf.putInt(42);
        buf.putLong(0x0102030405060708L);
        buf.putFloat(1.5f);
        buf.put((byte) 9);
        byte[] raw = buf.array();

        assertThrows(IndexOutOfBoundsException.class, () -> new HeapByteMappedRegion(raw, -1, 4));
        assertThrows(IndexOutOfBoundsException.class, () -> new HeapByteMappedRegion(raw, 0, -1));
        assertThrows(IndexOutOfBoundsException.class, () -> new HeapByteMappedRegion(raw, 20, 10));

        HeapByteMappedRegion r = new HeapByteMappedRegion(raw);
        assertEquals((byte) 7, r.getByte(0));
        assertEquals((short) 513, r.getShortLE(2));
        assertEquals(42, r.getIntLE(4));
        assertEquals(0x0102030405060708L, r.getLongLE(8));
        assertEquals(1.5f, r.getFloatLE(16));
        byte[] out = new byte[4];
        r.getBytes(4, out, 0, 4);
        assertEquals(42, ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).getInt(0));
        assertThrows(IndexOutOfBoundsException.class, () -> r.getByte(-1));
        assertThrows(IndexOutOfBoundsException.class, () -> r.getByte(24));
        assertThrows(IndexOutOfBoundsException.class, () -> r.getBytes(0, out, -1, 1));
        assertThrows(IndexOutOfBoundsException.class, () -> r.getBytes(0, out, 0, 5));
        assertThrows(IndexOutOfBoundsException.class, () -> r.getBytes(22, out, 0, 4));
        assertThrows(IndexOutOfBoundsException.class, () -> r.slice(-1, 2));
        assertThrows(IndexOutOfBoundsException.class, () -> r.slice(0, -1));
        assertThrows(IndexOutOfBoundsException.class, () -> r.slice(20, 8));
        MappedRegion sub = r.slice(8, 8);
        assertEquals(0x0102030405060708L, sub.getLongLE(0));
        r.close();
        assertTrue(r.isClosed());
    }

    @Test
    public void sharedRuntimeHalfFloatCellsOperatorsValuesAndFfmSlices(@TempDir Path dir)
            throws Exception {
        // Float16Cell & BFloat16Cell
        org.babblelang.runtime.jvm.Float16Cell fCell =
                org.babblelang.runtime.jvm.Float16Cell.undefined();
        assertThrows(org.babblelang.runtime.jvm.BabbleException.class, () -> fCell.read("x"));
        assertThrows(
                org.babblelang.runtime.jvm.BabbleException.class,
                () -> fCell.assign(Float16.fromFloatBits(1.0f), "x"));
        fCell.define(Float16.fromFloatBits(2.0f));
        assertEquals(Float16.fromFloatBits(2.0f), fCell.read("x"));
        fCell.assign(Float16.fromFloatBits(3.0f), "x");
        assertEquals(Float16.fromFloatBits(3.0f), fCell.read("x"));
        assertEquals(
                Float16.fromFloatBits(4.0f),
                org.babblelang.runtime.jvm.Float16Cell.of(Float16.fromFloatBits(4.0f)).read("y"));

        org.babblelang.runtime.jvm.BFloat16Cell bCell =
                org.babblelang.runtime.jvm.BFloat16Cell.undefined();
        assertThrows(org.babblelang.runtime.jvm.BabbleException.class, () -> bCell.read("x"));
        assertThrows(
                org.babblelang.runtime.jvm.BabbleException.class,
                () -> bCell.assign(BFloat16.fromFloatBits(1.0f), "x"));
        bCell.define(BFloat16.fromFloatBits(2.0f));
        assertEquals(BFloat16.fromFloatBits(2.0f), bCell.read("x"));
        bCell.assign(BFloat16.fromFloatBits(3.0f), "x");
        assertEquals(BFloat16.fromFloatBits(3.0f), bCell.read("x"));
        assertEquals(
                BFloat16.fromFloatBits(4.0f),
                org.babblelang.runtime.jvm.BFloat16Cell.of(BFloat16.fromFloatBits(4.0f)).read("y"));

        // Float16 & BFloat16 tie-to-even subnormal and infinity conversions
        assertTrue(BFloat16.isInfiniteBits(BFloat16.fromFloatBits(Float.POSITIVE_INFINITY)));
        assertTrue(BFloat16.isInfiniteBits(BFloat16.fromFloatBits(Float.NEGATIVE_INFINITY)));
        // BFloat16 subnormal tie-to-even round-up in fromDoubleBits
        double bfSubMid = Math.scalb(3.0, -134); // odd mantissa + exact half
        short bfSubBits = BFloat16.fromDoubleBits(bfSubMid);
        assertTrue(bfSubBits != 0);
        // Float16 subnormal tie-to-even round-up and normal tie-to-even in fromDoubleBits
        double f16SubMid = Math.scalb(3.0, -25);
        assertTrue(Float16.fromDoubleBits(f16SubMid) != 0);
        double f16NormMid = 1.0 + Math.scalb(3.0, -11);
        assertTrue(Float16.fromDoubleBits(f16NormMid) != Float16.fromFloatBits(1.0f));
        assertTrue(Float16.fromFloat(Float.POSITIVE_INFINITY).isInfinite());

        // Values.isBuiltin(..., "tensor") & widenNumeric for Float16/BFloat16
        Tensor t = Tensor.zeros(DType.FLOAT, 2);
        assertEquals(Boolean.TRUE, org.babblelang.runtime.jvm.Values.isBuiltin(t, "tensor"));
        assertEquals(Boolean.FALSE, org.babblelang.runtime.jvm.Values.isBuiltin(42, "tensor"));
        Float16 fh = Float16.fromFloat(1.5f);
        BFloat16 bh = BFloat16.fromFloat(1.5f);
        assertEquals(1.5f, org.babblelang.runtime.jvm.Values.widenNumeric(fh, 4));
        assertEquals(1.5d, org.babblelang.runtime.jvm.Values.widenNumeric(fh, 5));
        assertEquals(fh, org.babblelang.runtime.jvm.Values.widenNumeric(fh, 2));
        assertEquals(1.5f, org.babblelang.runtime.jvm.Values.widenNumeric(bh, 4));
        assertEquals(1.5d, org.babblelang.runtime.jvm.Values.widenNumeric(bh, 5));
        assertEquals(bh, org.babblelang.runtime.jvm.Values.widenNumeric(bh, 2));

        // Operators half-float paths & mixed rejection
        org.babblelang.common.OpSite site = new org.babblelang.common.OpSite("a", "b");
        assertEquals(
                Float16.fromFloat(3.0f), org.babblelang.runtime.jvm.Operators.add(fh, fh, site));
        assertEquals(
                Float16.fromFloat(0.0f), org.babblelang.runtime.jvm.Operators.sub(fh, fh, site));
        assertEquals(
                Float16.fromFloat(2.25f), org.babblelang.runtime.jvm.Operators.mul(fh, fh, site));
        assertEquals(
                Float16.fromFloat(1.0f), org.babblelang.runtime.jvm.Operators.div(fh, fh, site));
        assertEquals(
                Float16.fromFloat(-1.5f), org.babblelang.runtime.jvm.Operators.negate(fh, "a"));
        assertEquals(
                BFloat16.fromFloat(3.0f), org.babblelang.runtime.jvm.Operators.add(bh, bh, site));
        assertEquals(
                BFloat16.fromFloat(0.0f), org.babblelang.runtime.jvm.Operators.sub(bh, bh, site));
        assertEquals(
                BFloat16.fromFloat(2.25f), org.babblelang.runtime.jvm.Operators.mul(bh, bh, site));
        assertEquals(
                BFloat16.fromFloat(1.0f), org.babblelang.runtime.jvm.Operators.div(bh, bh, site));
        assertEquals(
                BFloat16.fromFloat(-1.5f), org.babblelang.runtime.jvm.Operators.negate(bh, "a"));
        assertEquals(2.5f, org.babblelang.runtime.jvm.Operators.add(fh, 1, site));
        assertEquals(2.5d, org.babblelang.runtime.jvm.Operators.add(fh, 1.0d, site));
        assertEquals(0.75f, org.babblelang.runtime.jvm.Operators.div(fh, 2, site));
        assertEquals(0.75d, org.babblelang.runtime.jvm.Operators.div(fh, 2L, site));
        assertThrows(
                org.babblelang.runtime.jvm.BabbleException.class,
                () -> org.babblelang.runtime.jvm.Operators.add(fh, bh, site));
        assertThrows(
                org.babblelang.runtime.jvm.BabbleException.class,
                () -> org.babblelang.runtime.jvm.Operators.add(bh, fh, site));

        // FfmMappedRegion load/unload on non-empty file, zero-len getBytes/slice, nativeSegment
        Path f = dir.resolve("nonempty.bin");
        Files.write(f, new byte[] {10, 20, 30, 40, 50, 60, 70, 80});
        MappedFile mf = MappedFiles.openRead(f);
        mf.load();
        mf.unload();
        assertNotNull(mf.nativeSegment());
        byte[] dst = new byte[4];
        mf.getBytes(0, dst, 0, 0); // len == 0 fast path
        assertThrows(IndexOutOfBoundsException.class, () -> mf.getBytes(0, dst, 0, -1));
        assertThrows(IndexOutOfBoundsException.class, () -> mf.getBytes(0, dst, 2, 4));
        assertThrows(IndexOutOfBoundsException.class, () -> mf.slice(0, -1));
        MappedRegion zSlice = mf.slice(2, 0);
        assertEquals(0L, zSlice.size());
        assertNotNull(zSlice.nativeSegment());
        MappedRegion sub2 = mf.slice(1, 6);
        assertNotNull(sub2.nativeSegment());
        sub2.getBytes(0, dst, 0, 0);
        assertThrows(IndexOutOfBoundsException.class, () -> sub2.getBytes(0, dst, 0, -1));
        assertThrows(IndexOutOfBoundsException.class, () -> sub2.getBytes(0, dst, 2, 4));
        assertThrows(IndexOutOfBoundsException.class, () -> sub2.slice(0, -1));
        assertEquals(0L, sub2.slice(1, 0).size());
        mf.close();
        assertThrows(IllegalStateException.class, mf::nativeSegment);
    }

    @Test
    void quantizedLeftMatmulAndSegmentHoisting(@TempDir Path dir) throws Exception {
        // Exercise MemorySegment-hoisted dotRowFloat, matmulFusedQuantizedLeft (seq + parallel,
        // n==1 and n>1, float + double rhs), copyContiguous mmap fast path, and custom-region
        // fallback.
        int m = 64;
        int k = 256;
        // Build Q4_K, Q5_K, Q6_K, Q4_0, Q8_0, MMAP_F32, MMAP_F16, MMAP_BF16 payloads on
        // FfmMappedRegion
        StorageFormat[] fmts = {
            StorageFormat.MMAP_F32,
            StorageFormat.MMAP_F16,
            StorageFormat.MMAP_BF16,
            StorageFormat.Q4_0,
            StorageFormat.Q8_0,
            StorageFormat.Q2_K,
            StorageFormat.Q4_K,
            StorageFormat.Q5_K,
            StorageFormat.Q6_K,
            StorageFormat.MXFP4
        };
        float[] xArr = new float[k];
        for (int i = 0; i < k; i++) {
            xArr[i] = ((i % 7) - 3) * 0.25f;
        }
        Tensor xVec = Tensor.fromArray(DType.FLOAT, xArr, k);
        float[] xMatArr = new float[k * 2];
        for (int i = 0; i < k; i++) {
            xMatArr[i * 2] = xArr[i];
            xMatArr[i * 2 + 1] = -xArr[i] * 0.5f;
        }
        Tensor xMat = Tensor.fromArray(DType.FLOAT, xMatArr, k, 2);

        for (StorageFormat fmt : fmts) {
            long byteSize = fmt.byteSizeForElements((long) m * k);
            byte[] raw = new byte[(int) byteSize];
            java.util.Random rng = new java.util.Random(fmt.ordinal() + 101);
            rng.nextBytes(raw);
            // Set finite fp16 scales at block headers to avoid NaN/Inf in random bit patterns
            if (fmt == StorageFormat.Q4_0 || fmt == StorageFormat.Q8_0) {
                int bs = fmt.blockBytes();
                short oneF16 = Float16.fromFloatBits(0.25f);
                for (int off = 0; off < raw.length; off += bs) {
                    raw[off] = (byte) (oneF16 & 0xFF);
                    raw[off + 1] = (byte) ((oneF16 >>> 8) & 0xFF);
                }
            } else if (fmt == StorageFormat.Q4_K || fmt == StorageFormat.Q5_K) {
                int bs = fmt.blockBytes();
                short dF16 = Float16.fromFloatBits(0.125f);
                short mF16 = Float16.fromFloatBits(0.0625f);
                for (int off = 0; off < raw.length; off += bs) {
                    raw[off] = (byte) (dF16 & 0xFF);
                    raw[off + 1] = (byte) ((dF16 >>> 8) & 0xFF);
                    raw[off + 2] = (byte) (mF16 & 0xFF);
                    raw[off + 3] = (byte) ((mF16 >>> 8) & 0xFF);
                }
            } else if (fmt == StorageFormat.Q6_K) {
                int bs = fmt.blockBytes();
                short dF16 = Float16.fromFloatBits(0.125f);
                for (int off = 0; off < raw.length; off += bs) {
                    raw[off + 208] = (byte) (dF16 & 0xFF);
                    raw[off + 209] = (byte) ((dF16 >>> 8) & 0xFF);
                }
            } else if (fmt == StorageFormat.Q2_K) {
                int bs = fmt.blockBytes();
                short dF16 = Float16.fromFloatBits(0.125f);
                short mF16 = Float16.fromFloatBits(0.0625f);
                for (int off = 0; off < raw.length; off += bs) {
                    raw[off + 80] = (byte) (dF16 & 0xFF);
                    raw[off + 81] = (byte) ((dF16 >>> 8) & 0xFF);
                    raw[off + 82] = (byte) (mF16 & 0xFF);
                    raw[off + 83] = (byte) ((mF16 >>> 8) & 0xFF);
                }
            } else if (fmt == StorageFormat.MXFP4) {
                int bs = fmt.blockBytes();
                for (int off = 0; off < raw.length; off += bs) {
                    raw[off] = (byte) (125 + ((off / bs) % 5));
                }
            } else if (fmt == StorageFormat.MMAP_F32) {
                java.nio.ByteBuffer bb =
                        java.nio.ByteBuffer.wrap(raw).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                for (int i = 0; i < m * k; i++) {
                    bb.putFloat(i * 4, ((i % 11) - 5) * 0.1f);
                }
            } else if (fmt == StorageFormat.MMAP_F16 || fmt == StorageFormat.MMAP_BF16) {
                java.nio.ByteBuffer bb =
                        java.nio.ByteBuffer.wrap(raw).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                for (int i = 0; i < m * k; i++) {
                    float v = ((i % 11) - 5) * 0.1f;
                    short bits =
                            fmt == StorageFormat.MMAP_F16
                                    ? Float16.fromFloatBits(v)
                                    : BFloat16.fromFloatBits(v);
                    bb.putShort(i * 2, bits);
                }
            }

            Path file = dir.resolve("w_" + fmt.name() + ".bin");
            Files.write(file, raw);
            try (MappedFile mf = MappedFiles.openRead(file)) {
                Tensor w = Tensor.fromMapped(mf, 0L, fmt, DType.FLOAT, m, k);
                // Parallel GEMV: w.matmul(xVec) vs xVec.matmul(w.transpose(0, 1))
                Tensor yLeft = w.matmul(xVec);
                Tensor yRight = xVec.matmul(w.transpose(0, 1));
                for (int r = 0; r < m; r++) {
                    assertEquals(
                            ((Float) yRight.get(r)).floatValue(),
                            ((Float) yLeft.get(r)).floatValue(),
                            1e-3f,
                            "GEMV mismatch for " + fmt + " row " + r);
                }
                // Parallel GEMM (n=2) + sequential small slice (m=2)
                Tensor yMat = w.matmul(xMat);
                assertEquals(2, yMat.dim(1));
                assertEquals(
                        ((Float) yLeft.get(0)).floatValue(),
                        ((Float) yMat.get(0, 0)).floatValue(),
                        1e-3f);
                Tensor wSmall = w.slice(0, 0, 2, 1);
                Tensor ySmall = wSmall.matmul(xVec);
                assertEquals(
                        ((Float) yLeft.get(1)).floatValue(),
                        ((Float) ySmall.get(1)).floatValue(),
                        1e-3f);

                // copyContiguous mmap float fast path via index(0, row).contiguous()
                Tensor row0 = w.index(0, 3).contiguous();
                assertEquals(k, row0.dim(0));
                assertEquals(
                        ((Float) w.get(3, 17)).floatValue(),
                        ((Float) row0.get(17)).floatValue(),
                        1e-5f);
            }
        }

        // Non-float (DOUBLE) rhs on matmulFusedQuantizedLeft + HeapByteMappedRegion.heapSegment
        byte[] f32Bytes = new byte[2 * 4 * 4];
        java.nio.ByteBuffer bb =
                java.nio.ByteBuffer.wrap(f32Bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 8; i++) bb.putFloat(i * 4, i + 1.0f);
        HeapByteMappedRegion heapReg = new HeapByteMappedRegion(f32Bytes);
        assertNotNull(heapReg.heapSegment());
        Tensor wDbl = Tensor.fromMapped(heapReg, 0L, StorageFormat.MMAP_F32, DType.DOUBLE, 2, 4);
        Tensor xDbl = Tensor.fromArray(DType.DOUBLE, new double[] {1, 2, 3, 4}, 4);
        Tensor yDbl = wDbl.matmul(xDbl);
        assertEquals(30.0, ((Double) yDbl.get(0)).doubleValue(), 1e-4);
        assertEquals(70.0, ((Double) yDbl.get(1)).doubleValue(), 1e-4);

        // Custom MappedRegion returning null nativeSegment() falls back cleanly to scalar dot
        MappedRegion custom =
                new MappedRegion() {
                    @Override
                    public long size() {
                        return f32Bytes.length;
                    }

                    @Override
                    public byte getByte(long o) {
                        return heapReg.getByte(o);
                    }

                    @Override
                    public short getShortLE(long o) {
                        return heapReg.getShortLE(o);
                    }

                    @Override
                    public int getIntLE(long o) {
                        return heapReg.getIntLE(o);
                    }

                    @Override
                    public long getLongLE(long o) {
                        return heapReg.getLongLE(o);
                    }

                    @Override
                    public float getFloatLE(long o) {
                        return heapReg.getFloatLE(o);
                    }

                    @Override
                    public double getDoubleLE(long o) {
                        return heapReg.getDoubleLE(o);
                    }

                    @Override
                    public void getBytes(long o, byte[] d, int doff, int l) {
                        heapReg.getBytes(o, d, doff, l);
                    }

                    @Override
                    public MappedRegion slice(long o, long l) {
                        return heapReg.slice(o, l);
                    }
                };
        assertEquals(
                30.0f,
                QuantizationKernels.dotRowFloat(
                        custom, 0L, StorageFormat.MMAP_F32, 0L, new float[] {1, 2, 3, 4}, 0, 4),
                1e-4f);

        heapReg.close();
        assertThrows(IllegalStateException.class, heapReg::heapSegment);
    }

    @Test
    public void fastPathsUnboxedGettersTopkMinHeapAndSubBlockSums() {
        // 1-D & 2-D unboxed getters (fast dense, negative index, non-contiguous view, errors)
        Tensor f1 = Tensor.fromArray(DType.FLOAT, new float[] {1.5f, 2.5f, 3.5f}, 3);
        Tensor d1 = Tensor.fromArray(DType.DOUBLE, new double[] {1.25, 2.25}, 2);
        Tensor i1 = Tensor.fromArray(DType.INT, new int[] {10, 20, 30}, 3);
        Tensor l1 = Tensor.fromArray(DType.LONG, new long[] {100L, 200L}, 2);
        assertArrayEquals(new long[] {1L}, f1.strides());
        assertEquals(1.5f, f1.getFloat1D(0));
        assertEquals(3.5f, f1.getFloat1D(-1));
        assertEquals(2.25, d1.getDouble1D(1));
        assertEquals(1.25, d1.getDouble1D(-2));
        assertEquals(20, i1.getInt1D(1));
        assertEquals(30, i1.getInt1D(-1));
        assertEquals(200L, l1.getLong1D(1));
        assertEquals(100L, l1.getLong1D(-2));
        assertArrayEquals(new float[] {1.5f, 2.5f, 3.5f}, f1.toFloatArray());

        // Non-contiguous 1-D slice fallback
        Tensor fSlice = f1.slice(0, 0, 3, 2);
        assertEquals(3.5f, fSlice.getFloat1D(1));
        assertArrayEquals(new float[] {1.5f, 3.5f}, fSlice.toFloatArray());

        // 2-D unboxed getters + transposed view fallback
        Tensor f2 = Tensor.fromArray(DType.FLOAT, new float[] {1f, 2f, 3f, 4f}, 2, 2);
        Tensor d2 = Tensor.fromArray(DType.DOUBLE, new double[] {1d, 2d, 3d, 4d}, 2, 2);
        Tensor i2 = Tensor.fromArray(DType.INT, new int[] {1, 2, 3, 4}, 2, 2);
        Tensor l2 = Tensor.fromArray(DType.LONG, new long[] {1L, 2L, 3L, 4L}, 2, 2);
        assertEquals(3f, f2.getFloat2D(1, 0));
        assertEquals(4f, f2.getFloat2D(-1, -1));
        assertEquals(2f, f2.transpose(0, 1).getFloat2D(1, 0));
        assertEquals(3d, d2.getDouble2D(1, 0));
        assertEquals(2d, d2.transpose(0, 1).getDouble2D(1, 0));
        assertEquals(3, i2.getInt2D(1, 0));
        assertEquals(2, i2.transpose(0, 1).getInt2D(1, 0));
        assertEquals(3L, l2.getLong2D(1, 0));
        assertEquals(2L, l2.transpose(0, 1).getLong2D(1, 0));

        // Rank mismatch and OOB bounds checks on 1-D and 2-D unboxed getters
        assertThrows(TensorShapeException.class, () -> f2.getFloat1D(0));
        assertThrows(TensorShapeException.class, () -> f1.getFloat2D(0, 0));
        assertThrows(IndexOutOfBoundsException.class, () -> f1.getFloat1D(3));
        assertThrows(IndexOutOfBoundsException.class, () -> f1.getFloat1D(-4));
        assertThrows(IndexOutOfBoundsException.class, () -> f2.getFloat2D(2, 0));
        assertThrows(IndexOutOfBoundsException.class, () -> f2.getFloat2D(0, 2));

        // Contiguous float[] fast paths in binaryScalar (all 4 ops, left & right + fallback)
        JvmCpuTensorBackend be = JvmCpuTensorBackend.INSTANCE;
        assertEquals(
                10.5f,
                be.elementwiseBinaryScalar(TensorBackend.BinaryOp.ADD, f1, 1.0, false, false)
                        .sum(null, false)
                        .item());
        assertEquals(
                10.5f,
                be.elementwiseBinaryScalar(TensorBackend.BinaryOp.ADD, f1, 1.0, true, false)
                        .sum(null, false)
                        .item());
        assertEquals(
                4.5f,
                be.elementwiseBinaryScalar(TensorBackend.BinaryOp.SUB, f1, 1.0, false, false)
                        .sum(null, false)
                        .item());
        assertEquals(
                -4.5f,
                be.elementwiseBinaryScalar(TensorBackend.BinaryOp.SUB, f1, 1.0, true, false)
                        .sum(null, false)
                        .item());
        assertEquals(
                15.0f,
                be.elementwiseBinaryScalar(TensorBackend.BinaryOp.MUL, f1, 2.0, false, false)
                        .sum(null, false)
                        .item());
        assertEquals(
                15.0f,
                be.elementwiseBinaryScalar(TensorBackend.BinaryOp.MUL, f1, 2.0, true, false)
                        .sum(null, false)
                        .item());
        assertEquals(
                3.75f,
                be.elementwiseBinaryScalar(TensorBackend.BinaryOp.DIV, f1, 2.0, false, false)
                        .sum(null, false)
                        .item());
        assertEquals(
                2.0f,
                be.elementwiseBinaryScalar(
                                TensorBackend.BinaryOp.DIV,
                                Tensor.fromArray(DType.FLOAT, new float[] {2f, 4f}, 2),
                                4.0,
                                true,
                                false)
                        .getFloat1D(0));
        assertEquals(
                2.5f,
                be.elementwiseBinaryScalar(TensorBackend.BinaryOp.MAX, f1, 2.5, false, false)
                        .getFloat1D(0));

        // Contiguous float[] fast paths in unary (all 12 UnaryOps)
        Tensor posF = Tensor.fromArray(DType.FLOAT, new float[] {0.25f, 1.0f, 4.0f}, 3);
        for (TensorBackend.UnaryOp uop : TensorBackend.UnaryOp.values()) {
            Tensor u = be.elementwiseUnary(uop, posF, false);
            assertEquals(3, u.dim(0));
            assertFalse(Float.isNaN(u.getFloat1D(1)));
        }

        // Contiguous float[] fast paths in full reduce (SUM, MEAN, PROD, MAX, MIN, ARGMAX + NaN)
        assertEquals(7.5f, (Float) be.reduce(TensorBackend.ReduceOp.SUM, f1, null, false).item());
        assertEquals(2.5f, (Float) be.reduce(TensorBackend.ReduceOp.MEAN, f1, null, false).item());
        assertEquals(
                13.125f, (Float) be.reduce(TensorBackend.ReduceOp.PROD, f1, null, false).item());
        assertEquals(3.5f, (Float) be.reduce(TensorBackend.ReduceOp.MAX, f1, null, false).item());
        assertEquals(1.5f, (Float) be.reduce(TensorBackend.ReduceOp.MIN, f1, null, false).item());
        assertEquals(2, (Integer) be.reduce(TensorBackend.ReduceOp.ARGMAX, f1, null, false).item());
        Tensor withNan = Tensor.fromArray(DType.FLOAT, new float[] {1.0f, Float.NaN, 2.0f}, 3);
        assertTrue(
                Float.isNaN(
                        (Float)
                                be.reduce(TensorBackend.ReduceOp.MAX, withNan, null, false)
                                        .item()));
        assertTrue(
                Float.isNaN(
                        (Float)
                                be.reduce(TensorBackend.ReduceOp.MIN, withNan, null, false)
                                        .item()));

        // Primitive min-heap topk: ties (ascending index order), k=0, k=1, k=4, 2-D axis
        Tensor tied =
                Tensor.fromArray(
                        DType.FLOAT, new float[] {2.0f, 5.0f, 5.0f, 1.0f, 5.0f, 3.0f, 2.0f}, 7);
        Tensor[] tk0 = be.topk(tied, 0, 0);
        assertEquals(0, tk0[0].dim(0));
        Tensor[] tk4 = be.topk(tied, 0, 4);
        assertEquals(5.0f, tk4[0].getFloat1D(0));
        assertEquals(1, tk4[1].getInt1D(0));
        assertEquals(5.0f, tk4[0].getFloat1D(1));
        assertEquals(2, tk4[1].getInt1D(1));
        assertEquals(5.0f, tk4[0].getFloat1D(2));
        assertEquals(4, tk4[1].getInt1D(2));
        assertEquals(3.0f, tk4[0].getFloat1D(3));
        assertEquals(5, tk4[1].getInt1D(3));
        Tensor[] tk2d = be.topk(f2, 1, 1);
        assertEquals(2.0f, tk2d[0].getFloat2D(0, 0));
        assertEquals(4.0f, tk2d[0].getFloat2D(1, 0));
        assertEquals(1, tk2d[1].getInt2D(0, 0));

        // computeSubBlockSums edge cases + evalFusedKernel with mmap tensor input
        assertNull(QuantizationKernels.computeSubBlockSums(new float[16], 0, 16));
        assertNull(QuantizationKernels.computeSubBlockSums(new float[0], 0, 0));
        float[] ones256 = new float[256];
        java.util.Arrays.fill(ones256, 1.0f);
        float[] subSums = QuantizationKernels.computeSubBlockSums(ones256, 0, 256);
        assertNotNull(subSums);
        assertEquals(8, subSums.length);
        assertEquals(32.0f, subSums[0]);

        byte[] mmapRaw = new byte[12];
        ByteBuffer.wrap(mmapRaw)
                .order(ByteOrder.LITTLE_ENDIAN)
                .putFloat(1.0f)
                .putFloat(2.0f)
                .putFloat(3.0f);
        Tensor mmapF =
                Tensor.fromMapped(
                        new HeapByteMappedRegion(mmapRaw),
                        0L,
                        StorageFormat.MMAP_F32,
                        DType.FLOAT,
                        3);
        Tensor fusedMmap =
                TensorRuntimeBridge.evalFusedKernel(
                        "float",
                        new String[] {"MUL", "ADD"},
                        new int[] {0, 3},
                        new int[] {1, 2},
                        new boolean[] {false, false},
                        new Object[] {f1, 2.0f, mmapF},
                        false);
        assertEquals(4.0f, fusedMmap.getFloat1D(0), 1e-5f);
        assertEquals(7.0f, fusedMmap.getFloat1D(1), 1e-5f);
        assertEquals(10.0f, fusedMmap.getFloat1D(2), 1e-5f);
    }

    @Test
    public void fastExpFloatEdgeCasesAccuracyAndContiguousVsStridedParity() {
        // Exact boundary & special values
        assertEquals(
                Float.floatToRawIntBits(1.0f),
                Float.floatToRawIntBits(CpuFloatKernels.fastExpFloat(0.0f)));
        assertEquals(
                Float.floatToRawIntBits(1.0f),
                Float.floatToRawIntBits(CpuFloatKernels.fastExpFloat(-0.0f)));
        assertEquals(
                Float.POSITIVE_INFINITY, CpuFloatKernels.fastExpFloat(Float.POSITIVE_INFINITY));
        assertEquals(0.0f, CpuFloatKernels.fastExpFloat(Float.NEGATIVE_INFINITY));
        assertEquals(0.0f, CpuFloatKernels.fastExpFloat(-104.0f));
        assertTrue(Float.isNaN(CpuFloatKernels.fastExpFloat(Float.NaN)));

        // Two-step scaling prevents premature +Infinity in [88.38f, 88.72284f)
        float exp885 = CpuFloatKernels.fastExpFloat(88.5f);
        assertTrue(
                Float.isFinite(exp885) && exp885 > 1e38f, "exp(88.5) should be finite: " + exp885);
        float exp8872 = CpuFloatKernels.fastExpFloat(88.72283f);
        assertTrue(
                Float.isFinite(exp8872) && exp8872 > 3e38f,
                "exp(88.72283) should be finite: " + exp8872);

        // Max ULP <= 3 across [-87.3f, 88.72283f]
        int maxUlp = 0;
        for (int k = 0; k <= 4000; k++) {
            float x = -87.3f + (k / 4000.0f) * (88.72283f + 87.3f);
            float approx = CpuFloatKernels.fastExpFloat(x);
            float exact = (float) Math.exp(x);
            assertTrue(Float.isFinite(approx), "Non-finite approx at x=" + x);
            int ulp = Math.abs(Float.floatToRawIntBits(approx) - Float.floatToRawIntBits(exact));
            if (ulp > maxUlp) {
                maxUlp = ulp;
            }
        }
        assertTrue(maxUlp <= 3, "Expected max ULP <= 3, got " + maxUlp);

        // Contiguous vs non-contiguous view vs fused kernel bit-identity on DType.FLOAT
        float[] vals = {-3.5f, -1.0f, -0.0f, 0.0f, 1.0f, 3.5f, -88.5f, Float.NaN};
        Tensor c1 = Tensor.fromArray(DType.FLOAT, vals, 2, 4);
        Tensor v1 = c1.transpose(0, 1);
        for (TensorBackend.UnaryOp op :
                new TensorBackend.UnaryOp[] {
                    TensorBackend.UnaryOp.SILU,
                    TensorBackend.UnaryOp.SIGMOID,
                    TensorBackend.UnaryOp.GELU,
                    TensorBackend.UnaryOp.TANH,
                    TensorBackend.UnaryOp.EXP
                }) {
            Tensor uc =
                    c1.dtype() == DType.FLOAT
                            ? JvmCpuTensorBackend.INSTANCE.elementwiseUnary(op, c1, false)
                            : null;
            Tensor uv =
                    JvmCpuTensorBackend.INSTANCE.elementwiseUnary(op, v1, false).transpose(0, 1);
            for (int r = 0; r < 2; r++) {
                for (int c = 0; c < 4; c++) {
                    assertEquals(
                            Float.floatToRawIntBits(uc.getFloat2D(r, c)),
                            Float.floatToRawIntBits(uv.getFloat2D(r, c)),
                            "Mismatch for " + op + " at (" + r + "," + c + ")");
                }
            }
        }
        // fastTanhFloat edge cases and accuracy
        assertEquals(0.0f, CpuFloatKernels.fastTanhFloat(0.0f), 0.0f);
        assertEquals(
                Float.floatToRawIntBits(-0.0f),
                Float.floatToRawIntBits(CpuFloatKernels.fastTanhFloat(-0.0f)));
        assertEquals(1.0f, CpuFloatKernels.fastTanhFloat(Float.POSITIVE_INFINITY), 0.0f);
        assertEquals(-1.0f, CpuFloatKernels.fastTanhFloat(Float.NEGATIVE_INFINITY), 0.0f);
        assertTrue(Float.isNaN(CpuFloatKernels.fastTanhFloat(Float.NaN)));
        for (int k = 0; k <= 2000; k++) {
            float x = -10.0f + (k / 2000.0f) * 20.0f;
            float approx = CpuFloatKernels.fastTanhFloat(x);
            float exact = (float) Math.tanh(x);
            assertEquals(exact, approx, 1e-6f, "fastTanhFloat mismatch at x=" + x);
        }
        // Fused silu(x) * 1.0f and tanh(x) * 1.0f match elementwiseUnary bit-for-bit
        Tensor ones = Tensor.ones(DType.FLOAT, 2, 4);
        Tensor fusedTanh =
                TensorRuntimeBridge.evalFusedKernel(
                        "float",
                        new String[] {"TANH", "MUL"},
                        new int[] {0, 2},
                        new int[] {0, 1},
                        new boolean[] {true, false},
                        new Object[] {c1, ones},
                        false);
        Tensor directTanh =
                JvmCpuTensorBackend.INSTANCE.elementwiseUnary(
                        TensorBackend.UnaryOp.TANH, c1, false);
        for (int r = 0; r < 2; r++) {
            for (int c = 0; c < 4; c++) {
                assertEquals(
                        Float.floatToRawIntBits(directTanh.getFloat2D(r, c)),
                        Float.floatToRawIntBits(fusedTanh.getFloat2D(r, c)));
            }
        }
        Tensor fusedSilu =
                TensorRuntimeBridge.evalFusedKernel(
                        "float",
                        new String[] {"SILU", "MUL"},
                        new int[] {0, 2},
                        new int[] {0, 1},
                        new boolean[] {true, false},
                        new Object[] {c1, ones},
                        false);
        Tensor directSilu =
                JvmCpuTensorBackend.INSTANCE.elementwiseUnary(
                        TensorBackend.UnaryOp.SILU, c1, false);
        for (int r = 0; r < 2; r++) {
            for (int c = 0; c < 4; c++) {
                assertEquals(
                        Float.floatToRawIntBits(directSilu.getFloat2D(r, c)),
                        Float.floatToRawIntBits(fusedSilu.getFloat2D(r, c)));
            }
        }
    }

    @Test
    public void rmsNormLayerNormSoftmaxBitIdenticalWithUnfusedAndEdgeCases() {
        java.util.Random rng = new java.util.Random(77);
        // 1. 1-D float RMSNorm, LayerNorm, Softmax
        int d = 64;
        float[] x1Arr = new float[d];
        float[] w1Arr = new float[d];
        float[] b1Arr = new float[d];
        for (int i = 0; i < d; i++) {
            x1Arr[i] = (rng.nextFloat() - 0.5f) * 4.0f;
            w1Arr[i] = rng.nextFloat() + 0.5f;
            b1Arr[i] = (rng.nextFloat() - 0.5f) * 0.25f;
        }
        Tensor x1 = Tensor.fromArray(DType.FLOAT, x1Arr, d);
        Tensor w1 = Tensor.fromArray(DType.FLOAT, w1Arr, d);
        Tensor b1 = Tensor.fromArray(DType.FLOAT, b1Arr, d);
        int[] ax0 = {0};
        double eps = 1e-5;

        Tensor unfusedRms1 = x1.mul(x1.mul(x1).mean(ax0, true).addScalar(eps).rsqrt()).mul(w1);
        Tensor fusedRms1 = TensorRuntimeBridge.rmsNorm(x1, w1, eps, ax0, true, false, false);
        assertBitIdentical(unfusedRms1, fusedRms1);

        Tensor unfusedRms1Add1 =
                x1.mul(x1.mul(x1).mean(ax0, true).addScalar(eps).rsqrt()).mul(w1.addScalar(1.0));
        Tensor fusedRms1Add1 = TensorRuntimeBridge.rmsNorm(x1, w1, eps, ax0, true, true, false);
        assertBitIdentical(unfusedRms1Add1, fusedRms1Add1);

        Tensor unfusedRms1Div = x1.div(x1.mul(x1).mean(ax0, true).addScalar(eps).sqrt()).mul(w1);
        Tensor fusedRms1Div = TensorRuntimeBridge.rmsNorm(x1, w1, eps, ax0, true, false, true);
        assertBitIdentical(unfusedRms1Div, fusedRms1Div);

        Tensor diff1 = x1.sub(x1.mean(ax0, true));
        Tensor unfusedLn1 =
                diff1.mul(diff1.mul(diff1).mean(ax0, true).addScalar(eps).rsqrt()).mul(w1).add(b1);
        Tensor fusedLn1 = TensorRuntimeBridge.layerNorm(x1, w1, b1, eps, ax0, true, false);
        assertBitIdentical(unfusedLn1, fusedLn1);

        Tensor shifted1 = x1.sub(x1.max(ax0, true));
        Tensor exps1 = shifted1.exp();
        Tensor unfusedSm1 = exps1.div(exps1.sum(ax0, true));
        Tensor fusedSm1 = TensorRuntimeBridge.softmax(x1, ax0, true);
        assertBitIdentical(unfusedSm1, fusedSm1);

        // 2. 2-D [rows, cols] batched axis=0 & axis=1 (including parallel size >= 65_536)
        int rows = 512;
        int cols = 128; // 65_536 elems triggers SpinPool parallel path
        float[] x2Arr = new float[rows * cols];
        float[] wrArr = new float[rows];
        float[] brArr = new float[rows];
        float[] wcArr = new float[cols];
        float[] bcArr = new float[cols];
        for (int i = 0; i < x2Arr.length; i++) x2Arr[i] = (rng.nextFloat() - 0.5f) * 3.0f;
        for (int r = 0; r < rows; r++) {
            wrArr[r] = rng.nextFloat() + 0.25f;
            brArr[r] = rng.nextFloat() - 0.5f;
        }
        for (int c = 0; c < cols; c++) {
            wcArr[c] = rng.nextFloat() + 0.25f;
            bcArr[c] = rng.nextFloat() - 0.5f;
        }
        Tensor x2 = Tensor.fromArray(DType.FLOAT, x2Arr, rows, cols);
        Tensor wr = Tensor.fromArray(DType.FLOAT, wrArr, rows);
        Tensor br = Tensor.fromArray(DType.FLOAT, brArr, rows);
        Tensor wc = Tensor.fromArray(DType.FLOAT, wcArr, cols);
        Tensor bc = Tensor.fromArray(DType.FLOAT, bcArr, cols);
        int[] ax1 = {1};

        // Axis 0 (applyNormBatch pattern: (x * inv) * w.unsqueeze(1))
        Tensor unfusedRms2Ax0 =
                x2.mul(x2.mul(x2).mean(ax0, true).addScalar(eps).rsqrt()).mul(wr.unsqueeze(1));
        assertBitIdentical(
                unfusedRms2Ax0,
                TensorRuntimeBridge.rmsNorm(x2, wr.unsqueeze(1), eps, ax0, true, false, false));
        assertBitIdentical(
                unfusedRms2Ax0, TensorRuntimeBridge.rmsNorm(x2, wr, eps, ax0, true, false, false));

        Tensor diff2Ax0 = x2.sub(x2.mean(ax0, true));
        Tensor unfusedLn2Ax0 =
                diff2Ax0.mul(diff2Ax0.mul(diff2Ax0).mean(ax0, true).addScalar(eps).rsqrt())
                        .mul(wr.unsqueeze(1))
                        .add(br.unsqueeze(1));
        assertBitIdentical(
                unfusedLn2Ax0,
                TensorRuntimeBridge.layerNorm(
                        x2, wr.unsqueeze(1), br.unsqueeze(1), eps, ax0, true, false));

        // Axis 1
        Tensor unfusedRms2Ax1 =
                x2.mul(x2.mul(x2).mean(ax1, true).addScalar(eps).rsqrt()).mul(wc.unsqueeze(0));
        assertBitIdentical(
                unfusedRms2Ax1, TensorRuntimeBridge.rmsNorm(x2, wc, eps, ax1, true, false, false));

        Tensor diff2Ax1 = x2.sub(x2.mean(ax1, true));
        Tensor unfusedLn2Ax1 =
                diff2Ax1.div(diff2Ax1.mul(diff2Ax1).mean(ax1, true).addScalar(eps).sqrt())
                        .mul(wc.unsqueeze(0))
                        .add(bc.unsqueeze(0));
        assertBitIdentical(
                unfusedLn2Ax1, TensorRuntimeBridge.layerNorm(x2, wc, bc, eps, ax1, true, true));

        // Softmax axis 0 & axis 1
        Tensor sm2Ax0Unfused = x2.sub(x2.max(ax0, true)).exp();
        sm2Ax0Unfused = sm2Ax0Unfused.div(sm2Ax0Unfused.sum(ax0, true));
        assertBitIdentical(sm2Ax0Unfused, TensorRuntimeBridge.softmax(x2, ax0, true));

        Tensor sm2Ax1Unfused = x2.sub(x2.max(ax1, true)).exp();
        sm2Ax1Unfused = sm2Ax1Unfused.div(sm2Ax1Unfused.sum(ax1, true));
        assertBitIdentical(sm2Ax1Unfused, TensorRuntimeBridge.softmax(x2, ax1, true));

        // Empty-axis softmax must throw exact TensorShapeException("Cannot compute MAX over empty
        // axis")
        Tensor empty = Tensor.zeros(DType.FLOAT, 2, 0);
        TensorShapeException emptyEx =
                assertThrows(
                        TensorShapeException.class,
                        () -> TensorRuntimeBridge.softmax(empty, ax1, true));
        assertEquals("Cannot compute MAX over empty axis", emptyEx.getMessage());

        // Double fallback parity
        Tensor xd = Tensor.fromArray(DType.DOUBLE, new double[] {1.0, 2.0, 3.0}, 3);
        Tensor wd = Tensor.fromArray(DType.DOUBLE, new double[] {2.0, 3.0, 4.0}, 3);
        Tensor rmsD = TensorRuntimeBridge.rmsNorm(xd, wd, 1e-6, ax0, true, false, false);
        Tensor rmsDUnfused = xd.mul(xd.mul(xd).mean(ax0, true).addScalar(1e-6).rsqrt()).mul(wd);
        assertEquals(rmsDUnfused, rmsD);
    }

    @Test
    public void parallelFloatKernelsAndMatmulMultiValidationOrder() {
        // Exercise SpinPool parallel paths >= 65_536 elements for binary, broadcast2D, scalar,
        // unary, argmax
        int rows = 256;
        int cols = 256;
        int len = rows * cols;
        float[] aArr = new float[len];
        float[] bArr = new float[len];
        for (int i = 0; i < len; i++) {
            aArr[i] = ((i % 17) - 8) * 0.25f;
            bArr[i] = ((i % 13) + 1) * 0.5f;
        }
        aArr[len - 7] = 999.0f;
        Tensor a = Tensor.fromArray(DType.FLOAT, aArr, rows, cols);
        Tensor b = Tensor.fromArray(DType.FLOAT, bArr, rows, cols);
        Tensor rowVec = Tensor.fromArray(DType.FLOAT, Arrays.copyOf(bArr, cols), 1, cols);
        Tensor colVec = Tensor.fromArray(DType.FLOAT, Arrays.copyOf(bArr, rows), rows, 1);

        assertEquals(aArr[0] + bArr[0], a.add(b).getFloat2D(0, 0), 1e-5f);
        assertEquals(aArr[0] - bArr[0], a.sub(b).getFloat2D(0, 0), 1e-5f);
        assertEquals(aArr[0] * bArr[0], a.mul(b).getFloat2D(0, 0), 1e-5f);
        assertEquals(aArr[0] / bArr[0], a.div(b).getFloat2D(0, 0), 1e-5f);
        assertEquals(aArr[0] + bArr[0], a.add(rowVec).getFloat2D(0, 0), 1e-5f);
        assertEquals(aArr[0] * bArr[0], a.mul(colVec).getFloat2D(0, 0), 1e-5f);
        assertEquals(aArr[0] + 2.0f, a.addScalar(2.0).getFloat2D(0, 0), 1e-5f);
        assertEquals(2.0f - aArr[0], a.subScalar(2.0, true).getFloat2D(0, 0), 1e-5f);
        assertEquals(len - 7, (Integer) a.argmax(null, false).item());
        assertEquals(cols, a.sum(new int[] {0}, false).dim(0));
        assertTrue(a.silu().getFloat2D(0, 0) < 0.0f);

        // matmulMulti: valid multi-projection + strict left-to-right shape validation order
        Tensor w0 = Tensor.fromFloatArray(new float[] {1, 2, 3, 4}, 2, 2);
        Tensor w1 = Tensor.fromFloatArray(new float[] {5, 6, 7, 8}, 2, 2);
        Tensor wBad1 = Tensor.fromFloatArray(new float[] {1, 2, 3, 4, 5, 6}, 2, 3);
        Tensor wBad2 = Tensor.zeros(DType.DOUBLE, 2, 2);
        Tensor x = Tensor.fromFloatArray(new float[] {2, 3}, 2);
        Tensor[] mm = TensorRuntimeBridge.matmulMulti(new Tensor[] {w0, w1}, x, null);
        assertEquals(2, mm.length);
        assertEquals(w0.matmul(x), mm[0]);
        assertEquals(w1.matmul(x), mm[1]);

        TensorShapeException ex1 =
                assertThrows(
                        TensorShapeException.class,
                        () ->
                                TensorRuntimeBridge.matmulMulti(
                                        new Tensor[] {w0, wBad1, wBad2}, x, null));
        assertTrue(ex1.getMessage().contains("inner dimension mismatch"));
        TensorShapeException ex2 =
                assertThrows(
                        TensorShapeException.class,
                        () ->
                                TensorRuntimeBridge.matmulMulti(
                                        new Tensor[] {w0, wBad2, wBad1}, x, null));
        assertTrue(ex2.getMessage().contains("dtype mismatch"));

        // matmulMultiBias: dense 1-D & 2-D [m, 1] biases, null mix, and tiny-M/K parallel matmul
        Tensor b0 = Tensor.fromFloatArray(new float[] {0.5f, -1.5f}, 2);
        Tensor[] mmBias1D =
                TensorRuntimeBridge.matmulMultiBias(
                        new Tensor[] {w0, w1}, x, new Tensor[] {b0, null}, null);
        assertEquals(w0.matmul(x).add(b0), mmBias1D[0]);
        assertEquals(w1.matmul(x), mmBias1D[1]);

        Tensor x2d = Tensor.fromFloatArray(new float[] {1, 2, 3, 4}, 2, 2);
        Tensor b0Col = b0.unsqueeze(1);
        Tensor[] mmBias2D =
                TensorRuntimeBridge.matmulMultiBias(
                        new Tensor[] {w0, w1}, x2d, new Tensor[] {b0Col, b0Col}, null);
        assertEquals(w0.matmul(x2d).add(b0Col), mmBias2D[0]);
        assertEquals(w1.matmul(x2d).add(b0Col), mmBias2D[1]);

        // Tiny-M/K parallel float32 matmul (m=3, k=3, n=4096) matches reference
        int tn = 4096;
        float[] tinyA = {0.5f, -0.25f, 1.0f, -0.75f, 0.25f, 0.5f, 1.25f, 0.0f, -0.5f};
        float[] tinyB = new float[3 * tn];
        for (int i = 0; i < tinyB.length; i++) {
            tinyB[i] = ((i % 19) - 9) * 0.125f;
        }
        Tensor tA = Tensor.fromFloatArray(tinyA, 3, 3);
        Tensor tB = Tensor.fromFloatArray(tinyB, 3, tn);
        Tensor tOut = tA.matmul(tB);
        assertArrayEquals(new int[] {3, tn}, tOut.shape());
        for (int r = 0; r < 3; r++) {
            for (int c : new int[] {0, 1, 17, tn / 2, tn - 1}) {
                float expected =
                        tinyA[r * 3] * tinyB[c]
                                + tinyA[r * 3 + 1] * tinyB[tn + c]
                                + tinyA[r * 3 + 2] * tinyB[2 * tn + c];
                assertEquals(expected, tOut.getFloat2D(r, c), 1e-5f);
            }
        }
    }

    private static void assertBitIdentical(Tensor expected, Tensor actual) {
        assertArrayEquals(expected.shape(), actual.shape());
        assertEquals(expected.dtype(), actual.dtype());
        float[] e = expected.toFloatArray();
        float[] a = actual.toFloatArray();
        for (int i = 0; i < e.length; i++) {
            assertEquals(
                    Float.floatToRawIntBits(e[i]),
                    Float.floatToRawIntBits(a[i]),
                    "Bit mismatch at flat index " + i + ": expected " + e[i] + " vs " + a[i]);
        }
    }
}
