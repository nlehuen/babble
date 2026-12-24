package org.babblelang.runtime.tensor;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/**
 * Direct unit tests for {@link CpuFusedTensorKernels} covering every bit-exact fast path, parallel
 * threshold path, in-place FBIP reuse path, and generic fallback ({@code BIP085-I5}).
 */
public class CpuFusedTensorKernelsTestCase {

    private static Tensor floatTensor(int[] shape, float... vals) {
        Tensor t = TensorRuntimeBridge.zeros("float", shape);
        float[] dst = t.storage().floatArray();
        System.arraycopy(vals, 0, dst, 0, vals.length);
        return t;
    }

    private static Tensor doubleTensor(int[] shape, double... vals) {
        Tensor t = TensorRuntimeBridge.zeros("double", shape);
        double[] dst = t.storage().doubleArray();
        System.arraycopy(vals, 0, dst, 0, vals.length);
        return t;
    }

    private static Tensor copyFloat(Tensor t) {
        Tensor c = TensorRuntimeBridge.zeros("float", t.shapeInternal());
        float[] src = t.contiguous().storage().floatArray();
        float[] dst = c.storage().floatArray();
        System.arraycopy(src, 0, dst, 0, (int) t.size());
        return c;
    }

    private static void assertBitExactFloat(Tensor expected, Tensor actual) {
        assertArrayEquals(expected.shapeInternal(), actual.shapeInternal());
        Tensor ec = expected.contiguous();
        Tensor ac = actual.contiguous();
        float[] ea = ec.storage().floatArray();
        float[] aa = ac.storage().floatArray();
        int n = (int) ec.size();
        for (int i = 0; i < n; i++) {
            assertEquals(
                    Float.floatToRawIntBits(ea[i]),
                    Float.floatToRawIntBits(aa[i]),
                    "Bit mismatch at index " + i);
        }
    }

    @Test
    void addRmsNorm1DAnd2DAxesAllModesAndReuseX() {
        Tensor x1 = floatTensor(new int[] {4}, 1.0f, -2.0f, 3.0f, -4.0f);
        Tensor r1 = floatTensor(new int[] {4}, 0.5f, 1.5f, -0.25f, 2.0f);
        Tensor w1 = floatTensor(new int[] {4}, 0.5f, 1.5f, -0.5f, 2.0f);
        Tensor hRef = TensorRuntimeBridge.binary(x1, r1, "ADD", null, null, false);

        for (boolean addsOne : new boolean[] {false, true}) {
            for (boolean divMode : new boolean[] {false, true}) {
                for (Tensor w : new Tensor[] {null, w1}) {
                    Tensor yRef =
                            TensorRuntimeBridge.rmsNorm(
                                    hRef, w, 1.0e-5, new int[0], true, addsOne, divMode);
                    Tensor ySingle =
                            TensorRuntimeBridge.addRmsNorm(
                                    copyFloat(x1),
                                    r1,
                                    w,
                                    1.0e-5,
                                    new int[0],
                                    true,
                                    addsOne,
                                    divMode,
                                    true);
                    assertBitExactFloat(yRef, ySingle);

                    Tensor[] pair =
                            TensorRuntimeBridge.addRmsNormPair(
                                    copyFloat(x1),
                                    r1,
                                    w,
                                    1.0e-5,
                                    new int[0],
                                    true,
                                    addsOne,
                                    divMode,
                                    true);
                    assertBitExactFloat(hRef, pair[0]);
                    assertBitExactFloat(yRef, pair[1]);
                }
            }
        }

        Tensor x2 = floatTensor(new int[] {3, 4}, 1, -2, 3, -4, 5, -6, 7, -8, 0.5f, 1.5f, -2.5f, 3);
        Tensor r2 =
                floatTensor(new int[] {3, 4}, 0.25f, 0.5f, -1, 2, -0.5f, 1, 2, -3, 1, 0, 0.5f, 1);
        Tensor wRow = floatTensor(new int[] {4}, 1.0f, 2.0f, 0.5f, 1.5f);
        Tensor wCol = floatTensor(new int[] {3}, 1.0f, 0.5f, 2.0f);
        Tensor h2Ref = TensorRuntimeBridge.binary(x2, r2, "ADD", null, null, false);

        for (int ax : new int[] {0, 1}) {
            Tensor w = ax == 0 ? wCol : wRow;
            for (boolean addsOne : new boolean[] {false, true}) {
                for (boolean divMode : new boolean[] {false, true}) {
                    Tensor yRef =
                            TensorRuntimeBridge.rmsNorm(
                                    h2Ref, w, 1.0e-5, new int[] {ax}, true, addsOne, divMode);
                    Tensor[] pair =
                            TensorRuntimeBridge.addRmsNormPair(
                                    copyFloat(x2),
                                    r2,
                                    w,
                                    1.0e-5,
                                    new int[] {ax},
                                    true,
                                    addsOne,
                                    divMode,
                                    true);
                    assertBitExactFloat(h2Ref, pair[0]);
                    assertBitExactFloat(yRef, pair[1]);

                    Tensor yNoW =
                            TensorRuntimeBridge.addRmsNorm(
                                    x2,
                                    r2,
                                    null,
                                    1.0e-5,
                                    new int[] {ax},
                                    true,
                                    addsOne,
                                    divMode,
                                    false);
                    Tensor yNoWRef =
                            TensorRuntimeBridge.rmsNorm(
                                    h2Ref, null, 1.0e-5, new int[] {ax}, true, addsOne, divMode);
                    assertBitExactFloat(yNoWRef, yNoW);
                }
            }
        }

        // Large parallel 2D axis 0 & axis 1 (> 65536 elements)
        Tensor bigX = TensorRuntimeBridge.full("float", 1.5f, new int[] {256, 300});
        Tensor bigR = TensorRuntimeBridge.full("float", 0.5f, new int[] {256, 300});
        Tensor bigW0 = TensorRuntimeBridge.full("float", 2.0f, new int[] {256});
        Tensor bigW1 = TensorRuntimeBridge.full("float", 2.0f, new int[] {300});
        assertNotNull(
                TensorRuntimeBridge.addRmsNormPair(
                        copyFloat(bigX),
                        bigR,
                        bigW0,
                        1.0e-5,
                        new int[] {0},
                        true,
                        false,
                        false,
                        true));
        assertNotNull(
                TensorRuntimeBridge.addRmsNormPair(
                        copyFloat(bigX),
                        bigR,
                        bigW1,
                        1.0e-5,
                        new int[] {1},
                        true,
                        true,
                        false,
                        false));
    }

    @Test
    void addLayerNorm1D2DAndFallbacks() {
        Tensor x2 = floatTensor(new int[] {3, 4}, 1, -2, 3, -4, 5, -6, 7, -8, 0.5f, 1.5f, -2.5f, 3);
        Tensor r2 =
                floatTensor(new int[] {3, 4}, 0.25f, 0.5f, -1, 2, -0.5f, 1, 2, -3, 1, 0, 0.5f, 1);
        Tensor wRow = floatTensor(new int[] {4}, 1.0f, 2.0f, 0.5f, 1.5f);
        Tensor bRow = floatTensor(new int[] {4}, 0.1f, -0.2f, 0.3f, -0.4f);
        Tensor wCol = floatTensor(new int[] {3}, 1.0f, 0.5f, 2.0f);
        Tensor bCol = floatTensor(new int[] {3}, -0.1f, 0.2f, -0.3f);
        Tensor h2Ref = TensorRuntimeBridge.binary(x2, r2, "ADD", null, null, false);

        for (int ax : new int[] {0, 1}) {
            Tensor w = ax == 0 ? wCol : wRow;
            Tensor b = ax == 0 ? bCol : bRow;
            for (boolean divMode : new boolean[] {false, true}) {
                Tensor yRef =
                        TensorRuntimeBridge.layerNorm(
                                h2Ref, w, b, 1.0e-5, new int[] {ax}, true, divMode);
                Tensor[] pair =
                        TensorRuntimeBridge.addLayerNormPair(
                                copyFloat(x2),
                                r2,
                                w,
                                b,
                                1.0e-5,
                                new int[] {ax},
                                true,
                                divMode,
                                true);
                assertBitExactFloat(h2Ref, pair[0]);
                assertBitExactFloat(yRef, pair[1]);

                Tensor yNoAff =
                        TensorRuntimeBridge.addLayerNorm(
                                x2, r2, null, null, 1.0e-5, new int[] {ax}, true, divMode, false);
                Tensor yNoAffRef =
                        TensorRuntimeBridge.layerNorm(
                                h2Ref, null, null, 1.0e-5, new int[] {ax}, true, divMode);
                assertBitExactFloat(yNoAffRef, yNoAff);
            }
        }

        Tensor x1 = floatTensor(new int[] {4}, 1.0f, -2.0f, 3.0f, -4.0f);
        Tensor r1 = floatTensor(new int[] {4}, 0.5f, 1.5f, -0.25f, 2.0f);
        Tensor[] p1 =
                TensorRuntimeBridge.addLayerNormPair(
                        copyFloat(x1), r1, wRow, bRow, 1.0e-5, new int[0], true, true, true);
        assertEquals(2, p1.length);

        Tensor xd = doubleTensor(new int[] {3}, 1.0, 2.0, 5.0);
        Tensor rd = doubleTensor(new int[] {3}, 0.5, -0.5, 1.0);
        assertEquals(
                2,
                TensorRuntimeBridge.addLayerNormPair(
                                xd, rd, null, null, 1.0e-5, new int[0], true, false, false)
                        .length);
        assertEquals(
                2,
                TensorRuntimeBridge.addRmsNormPair(
                                xd, rd, null, 1.0e-5, new int[0], true, false, false, false)
                        .length);
    }

    @Test
    void matmulNT_TN_Bias_Scale_AndLogSoftmaxAllPaths() {
        Tensor a = floatTensor(new int[] {2, 3}, 1, 2, 3, 4, 5, 6);
        Tensor bNT = floatTensor(new int[] {2, 3}, 1, -1, 2, 0.5f, 2, -1);
        Tensor bTN = floatTensor(new int[] {2, 3}, 1, 2, 3, 4, 5, 6);
        Tensor b2 = floatTensor(new int[] {3, 2}, 1, 2, 3, 4, 5, 6);

        assertBitExactFloat(
                a.matmul(bNT.transpose(0, 1)), TensorRuntimeBridge.matmulNT(a, bNT, null));
        assertBitExactFloat(
                TensorRuntimeBridge.matmulAccum(a, bNT.transpose(0, 1), "double"),
                TensorRuntimeBridge.matmulNT(a, bNT, "double"));
        assertBitExactFloat(
                b2.transpose(0, 1).matmul(bNT.transpose(0, 1)),
                TensorRuntimeBridge.matmulNT(b2.transpose(0, 1), bNT, null));

        assertBitExactFloat(
                a.transpose(0, 1).matmul(bTN), TensorRuntimeBridge.matmulTN(a, bTN, null));
        assertBitExactFloat(
                TensorRuntimeBridge.matmulAccum(a.transpose(0, 1), bTN, "double"),
                TensorRuntimeBridge.matmulTN(a, bTN, "double"));

        Tensor mmRef = a.matmul(b2);
        Tensor biasSame = floatTensor(new int[] {2, 2}, 1, 2, 3, 4);
        Tensor bias1D = floatTensor(new int[] {2}, 0.5f, -1.5f);
        Tensor biasRow = bias1D.unsqueeze(0);
        Tensor biasCol = bias1D.unsqueeze(1);
        assertBitExactFloat(
                TensorRuntimeBridge.binary(mmRef, biasSame, "ADD", null, null, false),
                TensorRuntimeBridge.matmulBias(a, b2, biasSame, null));
        assertBitExactFloat(
                TensorRuntimeBridge.binary(mmRef, biasRow, "ADD", null, null, false),
                TensorRuntimeBridge.matmulBias(a, b2, biasRow, null));
        assertBitExactFloat(
                TensorRuntimeBridge.binary(mmRef, biasCol, "ADD", null, null, false),
                TensorRuntimeBridge.matmulBias(a, b2, biasCol, null));
        assertBitExactFloat(
                TensorRuntimeBridge.binary(mmRef, biasRow, "ADD", null, null, false),
                TensorRuntimeBridge.matmulBias(a, b2, bias1D, null));

        assertBitExactFloat(
                TensorRuntimeBridge.binaryScalar(mmRef, 0.25f, "MUL", false, false),
                TensorRuntimeBridge.matmulScale(a, b2, 0.25f, null));
        assertBitExactFloat(
                TensorRuntimeBridge.binaryScalar(
                        TensorRuntimeBridge.matmulAccum(a, b2, "double"),
                        0.5f,
                        "MUL",
                        false,
                        false),
                TensorRuntimeBridge.matmulScale(a, b2, 0.5f, "double"));

        for (boolean logOfSm : new boolean[] {false, true}) {
            Tensor v1 = floatTensor(new int[] {4}, 1.0f, 2.0f, 3.0f, -1.0f);
            Tensor ls1 = TensorRuntimeBridge.logSoftmax(v1, new int[0], true, logOfSm);
            assertEquals(4, ls1.size());

            for (int ax : new int[] {0, 1}) {
                Tensor ls2 = TensorRuntimeBridge.logSoftmax(a, new int[] {ax}, true, logOfSm);
                assertArrayEquals(a.shapeInternal(), ls2.shapeInternal());
            }
        }
        Tensor big = TensorRuntimeBridge.full("float", 1.0f, new int[] {256, 300});
        assertNotNull(TensorRuntimeBridge.logSoftmax(big, new int[] {0}, true, false));
        assertNotNull(TensorRuntimeBridge.logSoftmax(big, new int[] {1}, true, true));

        Tensor d2 = doubleTensor(new int[] {2, 2}, 1.0, 2.0, 3.0, 4.0);
        assertNotNull(TensorRuntimeBridge.logSoftmax(d2, new int[] {1}, true, false));
        assertNotNull(TensorRuntimeBridge.logSoftmax(d2, new int[] {1}, true, true));
    }

    @Test
    void addRmsNormPairDualReuseAndAliasGuards() {
        double eps = 1.0e-5;
        int[] ax0 = new int[] {0};
        int[] ax1 = new int[] {1};
        Tensor a1 = floatTensor(new int[] {4}, 1f, -2f, 3f, -4f);
        Tensor b1 = floatTensor(new int[] {4}, 0.5f, 1.5f, -0.5f, 2f);
        Tensor w1 = floatTensor(new int[] {4}, 0.5f, 1.5f, -1f, 2f);
        Tensor sum1 = a1.add(b1);
        Tensor norm1 = TensorRuntimeBridge.rmsNorm(sum1, w1, eps, ax0, true, false, false);

        // Dual in-place reuse on disjoint fresh buffers
        Tensor a1Fresh = floatTensor(new int[] {4}, 1f, -2f, 3f, -4f);
        Tensor b1Fresh = floatTensor(new int[] {4}, 0.5f, 1.5f, -0.5f, 2f);
        Tensor[] pair1 =
                TensorRuntimeBridge.addRmsNormPair(
                        a1Fresh, b1Fresh, w1, eps, ax0, true, false, false, true, true);
        assertSame(a1Fresh.storage(), pair1[0].storage());
        assertSame(b1Fresh.storage(), pair1[1].storage());
        assertBitExactFloat(sum1, pair1[0]);
        assertBitExactFloat(norm1, pair1[1]);

        // Alias guards: shared storage between x/r or r/weight must not overwrite live storage
        Tensor[] aliasXR =
                TensorRuntimeBridge.addRmsNormPair(
                        a1, a1, w1, eps, ax0, true, false, false, false, true);
        assertNotSame(a1.storage(), aliasXR[1].storage());
        Tensor[] aliasRW =
                TensorRuntimeBridge.addRmsNormPair(
                        a1, w1, w1, eps, ax0, true, false, false, false, true);
        assertNotSame(w1.storage(), aliasRW[1].storage());
        assertEquals(0.5f, w1.getFloat1D(0));

        // 2D axis-0 and axis-1 dual reuse
        Tensor m1 = floatTensor(new int[] {2, 2}, 1f, -2f, 3f, -4f);
        Tensor m2 = floatTensor(new int[] {2, 2}, 0.5f, 1f, -1f, 2f);
        Tensor w2 = floatTensor(new int[] {2}, 0.5f, 1.5f);
        Tensor sum2 = m1.add(m2);
        Tensor m1c = floatTensor(new int[] {2, 2}, 1f, -2f, 3f, -4f);
        Tensor m2c = floatTensor(new int[] {2, 2}, 0.5f, 1f, -1f, 2f);
        Tensor[] pair2Ax0 =
                TensorRuntimeBridge.addRmsNormPair(
                        m1c, m2c, w2.unsqueeze(1), eps, ax0, true, true, false, true, true);
        assertSame(m1c.storage(), pair2Ax0[0].storage());
        assertSame(m2c.storage(), pair2Ax0[1].storage());
        assertBitExactFloat(sum2, pair2Ax0[0]);
        assertBitExactFloat(
                TensorRuntimeBridge.rmsNorm(sum2, w2, eps, ax0, true, true, false), pair2Ax0[1]);

        Tensor m1d = floatTensor(new int[] {2, 2}, 1f, -2f, 3f, -4f);
        Tensor m2d = floatTensor(new int[] {2, 2}, 0.5f, 1f, -1f, 2f);
        Tensor[] pair2Ax1 =
                TensorRuntimeBridge.addRmsNormPair(
                        m1d, m2d, w2.unsqueeze(0), eps, ax1, true, false, true, true, true);
        assertSame(m1d.storage(), pair2Ax1[0].storage());
        assertSame(m2d.storage(), pair2Ax1[1].storage());
        assertBitExactFloat(sum2, pair2Ax1[0]);
        assertBitExactFloat(
                TensorRuntimeBridge.rmsNorm(sum2, w2, eps, ax1, true, false, true), pair2Ax1[1]);
    }
}
