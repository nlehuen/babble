package org.babblelang.runtime.tensor;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.function.UnaryOperator;
import org.babblelang.runtime.jvm.Float16;
import org.babblelang.runtime.jvm.mmap.HeapByteMappedRegion;
import org.junit.jupiter.api.Test;

/**
 * Direct unit tests for {@link TensorScatterKernels} ({@code BIP107-I1}): {@code sign}, {@code
 * scatterAdd}, transposes of views, and multi-block / parallel quantized backward {@code matmul}.
 */
class TensorScatterKernelsTestCase {

    @Test
    void signHandlesNaNAndReuseAndRejectsBool() {
        Tensor f = Tensor.fromFloatArray(new float[] {Float.NaN, -0.0f, 0.0f, -3.0f, 5.0f}, 5);
        Tensor sf = TensorScatterKernels.sign(f, false);
        assertTrue(Float.isNaN(sf.getFloat1D(0)));
        assertEquals(0, Float.floatToRawIntBits(sf.getFloat1D(1)));
        assertEquals(0, Float.floatToRawIntBits(sf.getFloat1D(2)));
        assertEquals(-1.0f, sf.getFloat1D(3));
        assertEquals(1.0f, sf.getFloat1D(4));

        Tensor reusable = Tensor.fromFloatArray(new float[] {-2.0f, 4.0f}, 2);
        Tensor sr = TensorScatterKernels.sign(reusable, true);
        assertSame(reusable.storage(), sr.storage());
        assertEquals(-1.0f, sr.getFloat1D(0));
        assertEquals(1.0f, sr.getFloat1D(1));

        Tensor d = Tensor.ofFlat(DType.DOUBLE, new int[] {2}, new Object[] {Double.NaN, -2.5});
        Tensor sd = TensorScatterKernels.sign(d, false);
        assertTrue(Double.isNaN(sd.getDouble1D(0)));
        assertEquals(-1.0, sd.getDouble1D(1));

        Tensor boolT = Tensor.ones(DType.BOOL, 2);
        assertThrows(TensorShapeException.class, () -> TensorScatterKernels.sign(boolT, false));
    }

    private static Tensor viewBackward(Tensor like, UnaryOperator<Tensor> view, Tensor grad) {
        Tensor zeros = TensorRuntimeBridge.zerosLike(like);
        return TensorRuntimeBridge.addIntoView(zeros, view.apply(zeros), grad);
    }

    @Test
    void viewTransposesAreAdjoint() {
        // Inner product test: <slice(x), g> == <x, viewBackward(g)>
        Tensor x = Tensor.fromFloatArray(new float[] {1f, 2f, 3f, 4f, 5f, 6f, 7f}, 7);
        Tensor sl = x.slice(0, 1, 6, 2); // indices 1, 3, 5 -> len 3
        Tensor g = Tensor.fromFloatArray(new float[] {0.5f, -1.5f, 2.0f}, 3);
        float lhsVal = ((Number) sl.mul(g).sum(new int[0], false).item()).floatValue();
        Tensor adj = viewBackward(x, t -> t.slice(0, 1, 6, 2), g);
        float rhsVal = ((Number) x.mul(adj).sum(new int[0], false).item()).floatValue();
        assertEquals(lhsVal, rhsVal, 1e-6f);

        // Inner product test: <unfold(x, 0, 3, 2), gu> == <x, viewBackward(gu)>
        Tensor xu = Tensor.fromFloatArray(new float[] {1f, -2f, 3f, 0.5f, -1f, 4f}, 6);
        Tensor uf = xu.unfold(0, 3, 2); // shape [2, 3]
        Tensor gu = Tensor.fromFloatArray(new float[] {1f, 2f, 3f, -1f, 0.5f, 2f}, 2, 3);
        float uLhs = ((Number) uf.mul(gu).sum(new int[0], false).item()).floatValue();
        Tensor uAdj = viewBackward(xu, t -> t.unfold(0, 3, 2), gu);
        assertArrayEquals(new int[] {6}, uAdj.shape());
        float uRhs = ((Number) xu.mul(uAdj).sum(new int[0], false).item()).floatValue();
        assertEquals(uLhs, uRhs, 1e-6f);
    }

    @Test
    void parallelQuantizedTransposedMatmulMatchesDenseBitForBit() {
        // 64 x 512 Q8_0 matrix (16 blocks per row, >131,072 FLOPs when n=8 -> triggers SpinPool!)
        int outRows = 64;
        int inCols = 512;
        int blocksPerRow = inCols / 32;
        byte[] raw = new byte[outRows * blocksPerRow * 34];
        short scaleBits = Float16.fromFloatBits(0.125f);
        int pos = 0;
        for (int r = 0; r < outRows; r++) {
            for (int b = 0; b < blocksPerRow; b++) {
                raw[pos++] = (byte) (scaleBits & 0xFF);
                raw[pos++] = (byte) ((scaleBits >>> 8) & 0xFF);
                for (int k = 0; k < 32; k++) {
                    raw[pos++] = (byte) (((r * 17 + b * 7 + k * 3) % 63) - 31);
                }
            }
        }
        Tensor wQuant =
                Tensor.fromMapped(
                        new HeapByteMappedRegion(raw),
                        0L,
                        StorageFormat.Q8_0,
                        DType.FLOAT,
                        new int[] {outRows, inCols});
        Tensor wDense = wQuant.contiguous();

        float[] dyArr = new float[outRows * 8];
        for (int i = 0; i < dyArr.length; i++) {
            dyArr[i] = ((i * 13) % 29 - 14) * 0.25f;
        }
        Tensor dy = Tensor.fromFloatArray(dyArr, outRows, 8);
        Tensor dy1D = Tensor.fromFloatArray(java.util.Arrays.copyOf(dyArr, outRows), outRows);

        // 2-D batched backward: W_quant^T @ dY ([512, 64] @ [64, 8] -> [512, 8])
        Tensor dxQ = wQuant.transpose(0, 1).matmul(dy);
        Tensor dxD = wDense.transpose(0, 1).matmul(dy);
        assertEquals(dxD, dxQ);

        // 1-D vector backward: W_quant^T @ dy1D ([512, 64] @ [64] -> [512])
        Tensor dx1Q = wQuant.transpose(0, 1).matmul(dy1D);
        Tensor dx1D = wDense.transpose(0, 1).matmul(dy1D);
        assertEquals(dx1D, dx1Q);

        // Right untransposed: dY^T @ W_quant ([8, 64] @ [64, 512] -> [8, 512])
        Tensor rQ = dy.transpose(0, 1).matmul(wQuant);
        Tensor rD = dy.transpose(0, 1).matmul(wDense);
        assertEquals(rD, rQ);
    }
}
