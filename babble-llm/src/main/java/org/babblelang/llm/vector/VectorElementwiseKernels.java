package org.babblelang.llm.vector;

import jdk.incubator.vector.FloatVector;
import jdk.incubator.vector.IntVector;
import jdk.incubator.vector.VectorOperators;
import jdk.incubator.vector.VectorSpecies;
import org.babblelang.llm.SpinPool;
import org.babblelang.runtime.tensor.DType;
import org.babblelang.runtime.tensor.Tensor;
import org.babblelang.runtime.tensor.TensorBackend;
import org.babblelang.runtime.tensor.TensorStorage;

/**
 * Self-contained AVX-512 ({@code 512-bit}) and AVX2 ({@code 256-bit}) float32 elementwise,
 * reduction, 2-D broadcast, and fused-kernel primitives ({@code BIP075-D12}).
 *
 * <p>Every hot loop keeps zero {@code Vector} parameters/returns so HotSpot C2 keeps all vector
 * values in ZMM/YMM registers with zero boxing. Transcendental {@code SILU} and {@code EXP} use
 * Cody-Waite range reduction with a degree-5 minimax polynomial ({@code maxErr <= 2.4e-7}, ~1 ULP
 * of float32), bit-identical across interpreter and C2 tiers because {@link FloatVector#fma}
 * matches {@link Math#fma} bit-for-bit.
 */
final class VectorElementwiseKernels {
    private static final VectorSpecies<Float> F512 = FloatVector.SPECIES_512;
    private static final VectorSpecies<Integer> I512 = IntVector.SPECIES_512;
    private static final VectorSpecies<Float> F256 = FloatVector.SPECIES_256;
    private static final VectorSpecies<Integer> I256 = IntVector.SPECIES_256;

    private static final int PARALLEL_UNARY_EXP_THRESHOLD = 32_768;
    private static final int PARALLEL_BINARY_THRESHOLD = 65_536;

    private VectorElementwiseKernels() {}

    // ---------------------------------------------------------------- fused float kernels

    static Tensor evalFusedFloat(
            boolean hasAvx512,
            SpinPool pool,
            String[] ops,
            int[] leftRefs,
            int[] rightRefs,
            boolean[] isUnary,
            float[][] inArrs,
            float[] scalarInputs,
            boolean[] isScalarInput,
            TensorStorage outStore,
            Tensor reusedTarget,
            int[] shape,
            int len) {
        int nInputs = inArrs.length;
        float[] outArr = outStore.floatArray();
        if (ops.length == 2) {
            // (a * s) * b  (Llama/Qwen RMSNorm: x * inv * w)
            if (!isUnary[0]
                    && !isUnary[1]
                    && "MUL".equals(ops[0])
                    && "MUL".equals(ops[1])
                    && nInputs == 3
                    && leftRefs[0] == 0
                    && rightRefs[0] == 1
                    && !isScalarInput[0]
                    && isScalarInput[1]
                    && leftRefs[1] == 3
                    && rightRefs[1] == 2
                    && !isScalarInput[2]) {
                if (hasAvx512) {
                    mulScalarMul_F512(inArrs[0], scalarInputs[1], inArrs[2], outArr, len);
                } else {
                    mulScalarMul_F256(inArrs[0], scalarInputs[1], inArrs[2], outArr, len);
                }
                return finish(outStore, reusedTarget, shape);
            }
            // silu(a) * b  (SwiGLU FFN)
            if (isUnary[0]
                    && !isUnary[1]
                    && "SILU".equals(ops[0])
                    && "MUL".equals(ops[1])
                    && nInputs == 2
                    && leftRefs[0] == 0
                    && !isScalarInput[0]
                    && leftRefs[1] == 2
                    && rightRefs[1] == 1
                    && !isScalarInput[1]) {
                float[] gate = inArrs[0];
                float[] up = inArrs[1];
                if (len >= PARALLEL_UNARY_EXP_THRESHOLD) {
                    int nt = pool.prefillThreads();
                    pool.run(
                            nt,
                            (wid, active) -> {
                                int step = hasAvx512 ? 16 : 8;
                                int chunk =
                                        (((len + active - 1) / active) + step - 1) & ~(step - 1);
                                int i0 = Math.min(len, wid * chunk);
                                int i1 = Math.min(len, i0 + chunk);
                                if (i0 < i1) {
                                    if (hasAvx512) {
                                        siluMulRange_F512(gate, up, outArr, i0, i1);
                                    } else {
                                        siluMulRange_F256(gate, up, outArr, i0, i1);
                                    }
                                }
                            });
                } else if (hasAvx512) {
                    siluMulRange_F512(gate, up, outArr, 0, len);
                } else {
                    siluMulRange_F256(gate, up, outArr, 0, len);
                }
                return finish(outStore, reusedTarget, shape);
            }
            // (a - s).exp()
            if (!isUnary[0]
                    && isUnary[1]
                    && "SUB".equals(ops[0])
                    && "EXP".equals(ops[1])
                    && nInputs == 2
                    && leftRefs[0] == 0
                    && rightRefs[0] == 1
                    && !isScalarInput[0]
                    && isScalarInput[1]
                    && leftRefs[1] == 2) {
                if (hasAvx512) {
                    subExpRange_F512(inArrs[0], scalarInputs[1], outArr, 0, len);
                } else {
                    subExpRange_F256(inArrs[0], scalarInputs[1], outArr, 0, len);
                }
                return finish(outStore, reusedTarget, shape);
            }
        } else if (ops.length == 3) {
            // (a * s1) * (b + s3)  (Gemma RMSNorm: x * inv * (w + 1.0f))
            if (!isUnary[0]
                    && !isUnary[1]
                    && !isUnary[2]
                    && "MUL".equals(ops[0])
                    && "ADD".equals(ops[1])
                    && "MUL".equals(ops[2])
                    && nInputs == 4
                    && leftRefs[0] == 0
                    && rightRefs[0] == 1
                    && !isScalarInput[0]
                    && isScalarInput[1]
                    && leftRefs[1] == 2
                    && rightRefs[1] == 3
                    && !isScalarInput[2]
                    && isScalarInput[3]
                    && leftRefs[2] == 4
                    && rightRefs[2] == 5) {
                if (hasAvx512) {
                    mulScalarMulAdd_F512(
                            inArrs[0], scalarInputs[1], inArrs[2], scalarInputs[3], outArr, len);
                } else {
                    mulScalarMulAdd_F256(
                            inArrs[0], scalarInputs[1], inArrs[2], scalarInputs[3], outArr, len);
                }
                return finish(outStore, reusedTarget, shape);
            }
        }
        return null;
    }

    private static Tensor finish(TensorStorage outStore, Tensor reusedTarget, int[] shape) {
        return reusedTarget != null
                ? reusedTarget
                : Tensor.fromUnique(DType.FLOAT, outStore.floatArray(), shape);
    }

    // ---------------------------------------------------------------- unary float ops

    static boolean tryUnaryFloat(
            boolean hasAvx512,
            SpinPool pool,
            TensorBackend.UnaryOp op,
            float[] x,
            float[] out,
            int len) {
        if (op == TensorBackend.UnaryOp.SILU) {
            if (len >= PARALLEL_UNARY_EXP_THRESHOLD) {
                int nt = pool.prefillThreads();
                pool.run(
                        nt,
                        (wid, active) -> {
                            int step = hasAvx512 ? 16 : 8;
                            int chunk = (((len + active - 1) / active) + step - 1) & ~(step - 1);
                            int i0 = Math.min(len, wid * chunk);
                            int i1 = Math.min(len, i0 + chunk);
                            if (i0 < i1) {
                                if (hasAvx512) {
                                    siluRange_F512(x, out, i0, i1);
                                } else {
                                    siluRange_F256(x, out, i0, i1);
                                }
                            }
                        });
            } else if (hasAvx512) {
                siluRange_F512(x, out, 0, len);
            } else {
                siluRange_F256(x, out, 0, len);
            }
            return true;
        }
        if (op == TensorBackend.UnaryOp.EXP) {
            if (len >= PARALLEL_UNARY_EXP_THRESHOLD) {
                int nt = pool.prefillThreads();
                pool.run(
                        nt,
                        (wid, active) -> {
                            int step = hasAvx512 ? 16 : 8;
                            int chunk = (((len + active - 1) / active) + step - 1) & ~(step - 1);
                            int i0 = Math.min(len, wid * chunk);
                            int i1 = Math.min(len, i0 + chunk);
                            if (i0 < i1) {
                                if (hasAvx512) {
                                    subExpRange_F512(x, 0.0f, out, i0, i1);
                                } else {
                                    subExpRange_F256(x, 0.0f, out, i0, i1);
                                }
                            }
                        });
            } else if (hasAvx512) {
                subExpRange_F512(x, 0.0f, out, 0, len);
            } else {
                subExpRange_F256(x, 0.0f, out, 0, len);
            }
            return true;
        }
        if (op == TensorBackend.UnaryOp.RSQRT) {
            for (int i = 0; i < len; i++) {
                out[i] = (float) (1.0 / Math.sqrt(x[i]));
            }
            return true;
        }
        return false;
    }

    // ---------------------------------------------------------------- binary & 2-D broadcast float

    static boolean tryBinaryFloat(
            boolean hasAvx512,
            SpinPool pool,
            TensorBackend.BinaryOp op,
            float[] a,
            float[] b,
            float[] out,
            int len) {
        if (op != TensorBackend.BinaryOp.ADD
                && op != TensorBackend.BinaryOp.SUB
                && op != TensorBackend.BinaryOp.MUL
                && op != TensorBackend.BinaryOp.DIV) {
            return false;
        }
        if (len >= PARALLEL_BINARY_THRESHOLD) {
            int nt = pool.prefillThreads();
            pool.run(
                    nt,
                    (wid, active) -> {
                        int step = hasAvx512 ? 16 : 8;
                        int chunk = (((len + active - 1) / active) + step - 1) & ~(step - 1);
                        int i0 = Math.min(len, wid * chunk);
                        int i1 = Math.min(len, i0 + chunk);
                        if (i0 < i1) {
                            if (hasAvx512) {
                                binaryRange_F512(op, a, b, out, i0, i1);
                            } else {
                                binaryRange_F256(op, a, b, out, i0, i1);
                            }
                        }
                    });
        } else if (hasAvx512) {
            binaryRange_F512(op, a, b, out, 0, len);
        } else {
            binaryRange_F256(op, a, b, out, 0, len);
        }
        return true;
    }

    /**
     * Fast 2-D contiguous broadcast binary op for {@code [rows, cols]} with {@code [1, cols]} or
     * {@code [rows, 1]} (used by pure-Babble {@code applyNormBatch} and {@code addBiasBatch}).
     */
    static Tensor tryBinaryBroadcast2DFloat(
            boolean hasAvx512,
            TensorBackend.BinaryOp op,
            Tensor a,
            Tensor b,
            boolean reuseFirstUnique) {
        if ((op != TensorBackend.BinaryOp.ADD && op != TensorBackend.BinaryOp.MUL)
                || a.dtype() != DType.FLOAT
                || b.dtype() != DType.FLOAT
                || a.rank() != 2
                || b.rank() != 2
                || !a.isContiguous()
                || !b.isContiguous()
                || !a.storage().isMutableDenseArray()
                || !b.storage().isMutableDenseArray()
                || a.offset() != 0L
                || b.offset() != 0L) {
            return null;
        }
        int[] sa = a.shape();
        int[] sb = b.shape();
        int rows = sa[0];
        int cols = sa[1];
        boolean rowVec = (sb[0] == 1 && sb[1] == cols);
        boolean colVec = (sb[0] == rows && sb[1] == 1);
        if (!rowVec && !colVec) {
            return null;
        }
        int total = rows * cols;
        boolean canReuse = reuseFirstUnique && a.canReuseInPlace();
        float[] fa = a.storage().floatArray();
        float[] fb = b.storage().floatArray();
        float[] fo = canReuse ? fa : new float[total];
        if (rowVec) {
            if (hasAvx512 && cols >= 16) {
                broadcastRowVec_F512(op == TensorBackend.BinaryOp.MUL, fa, fb, fo, rows, cols);
            } else {
                broadcastRowVec_Scalar(op == TensorBackend.BinaryOp.MUL, fa, fb, fo, rows, cols);
            }
        } else {
            if (hasAvx512 && cols >= 16) {
                broadcastColVec_F512(op == TensorBackend.BinaryOp.MUL, fa, fb, fo, rows, cols);
            } else {
                broadcastColVec_Scalar(op == TensorBackend.BinaryOp.MUL, fa, fb, fo, rows, cols);
            }
        }
        return canReuse ? a : Tensor.fromUnique(DType.FLOAT, fo, rows, cols);
    }

    static boolean tryBinaryScalarFloat(
            boolean hasAvx512,
            TensorBackend.BinaryOp op,
            float[] a,
            float s,
            boolean scalarOnLeft,
            float[] out,
            int len) {
        if (op != TensorBackend.BinaryOp.ADD
                && op != TensorBackend.BinaryOp.SUB
                && op != TensorBackend.BinaryOp.MUL
                && op != TensorBackend.BinaryOp.DIV) {
            return false;
        }
        if (hasAvx512) {
            binaryScalar_F512(op, a, s, scalarOnLeft, out, len);
        } else {
            binaryScalar_F256(op, a, s, scalarOnLeft, out, len);
        }
        return true;
    }

    // ---------------------------------------------------------------- reductions (full & axis 0)

    static Tensor tryReduceAxis0Float(
            boolean hasAvx512, TensorBackend.ReduceOp op, Tensor x, int[] axes, boolean keepDims) {
        if ((op != TensorBackend.ReduceOp.SUM && op != TensorBackend.ReduceOp.MEAN)
                || x.dtype() != DType.FLOAT
                || x.rank() != 2
                || axes == null
                || axes.length != 1
                || (axes[0] != 0 && axes[0] != -2)
                || !x.isContiguous()
                || !x.storage().isMutableDenseArray()
                || x.offset() != 0L) {
            return null;
        }
        int[] inShape = x.shape();
        int rows = inShape[0];
        int cols = inShape[1];
        float[] fa = x.storage().floatArray();
        int[] outShape = keepDims ? new int[] {1, cols} : new int[] {cols};
        float[] fo = new float[cols];
        float invRows = (op == TensorBackend.ReduceOp.MEAN && rows > 0) ? (1.0f / rows) : 1.0f;
        if (hasAvx512 && cols >= 16) {
            reduceAxis0_F512(fa, fo, rows, cols, invRows);
        } else {
            double[] acc = new double[cols];
            for (int r = 0; r < rows; r++) {
                int base = r * cols;
                for (int c = 0; c < cols; c++) acc[c] += fa[base + c];
            }
            double invD = (op == TensorBackend.ReduceOp.MEAN && rows > 0) ? (1.0 / rows) : 1.0;
            for (int c = 0; c < cols; c++) fo[c] = (float) (acc[c] * invD);
        }
        return Tensor.fromUnique(DType.FLOAT, fo, outShape);
    }

    // ================================================================ AVX-512 inner loops

    private static void mulScalarMul_F512(float[] a, float s, float[] b, float[] out, int len) {
        FloatVector vs = FloatVector.broadcast(F512, s);
        int i = 0;
        for (; i + 15 < len; i += 16) {
            FloatVector.fromArray(F512, a, i)
                    .mul(vs)
                    .mul(FloatVector.fromArray(F512, b, i))
                    .intoArray(out, i);
        }
        for (; i < len; i++) {
            out[i] = (a[i] * s) * b[i];
        }
    }

    private static void mulScalarMulAdd_F512(
            float[] a, float s1, float[] b, float s3, float[] out, int len) {
        FloatVector vs1 = FloatVector.broadcast(F512, s1);
        FloatVector vs3 = FloatVector.broadcast(F512, s3);
        int i = 0;
        for (; i + 15 < len; i += 16) {
            FloatVector.fromArray(F512, a, i)
                    .mul(vs1)
                    .mul(FloatVector.fromArray(F512, b, i).add(vs3))
                    .intoArray(out, i);
        }
        for (; i < len; i++) {
            out[i] = (a[i] * s1) * (b[i] + s3);
        }
    }

    private static float fastExpScalar(float x) {
        float xc = Math.max(-88.0f, Math.min(88.0f, x));
        float nf = (xc * 1.4426950408889634f + 12582912.0f) - 12582912.0f;
        int nInt = (int) nf;
        float r = Math.fma(nf, -0.693359375f, xc);
        r = Math.fma(nf, 2.12194440e-4f, r);
        float p = Math.fma(0.0013888889f, r, 0.008333334f);
        p = Math.fma(p, r, 0.041666668f);
        p = Math.fma(p, r, 0.16666667f);
        p = Math.fma(p, r, 0.5f);
        p = Math.fma(p, r, 1.0f);
        p = Math.fma(p, r, 1.0f);
        return p * Float.intBitsToFloat((nInt + 127) << 23);
    }

    private static void siluRange_F512(float[] x, float[] out, int i0, int i1) {
        FloatVector vInvLn2 = FloatVector.broadcast(F512, 1.4426950408889634f);
        FloatVector vNegLn2Hi = FloatVector.broadcast(F512, -0.693359375f);
        FloatVector vNegLn2Lo = FloatVector.broadcast(F512, 2.12194440e-4f);
        FloatVector c1 = FloatVector.broadcast(F512, 1.0f);
        FloatVector c2 = FloatVector.broadcast(F512, 0.5f);
        FloatVector c3 = FloatVector.broadcast(F512, 0.16666667f);
        FloatVector c4 = FloatVector.broadcast(F512, 0.041666668f);
        FloatVector c5 = FloatVector.broadcast(F512, 0.008333334f);
        FloatVector c6 = FloatVector.broadcast(F512, 0.0013888889f);
        FloatVector vMin = FloatVector.broadcast(F512, -88.0f);
        FloatVector vMax = FloatVector.broadcast(F512, 88.0f);
        FloatVector magic = FloatVector.broadcast(F512, 12582912.0f);
        IntVector v127 = IntVector.broadcast(I512, 127);
        int i = i0;
        for (; i + 15 < i1; i += 16) {
            FloatVector gv = FloatVector.fromArray(F512, x, i);
            FloatVector neg = gv.neg().max(vMin).min(vMax);
            FloatVector nf = neg.mul(vInvLn2).add(magic).sub(magic);
            IntVector nInt = (IntVector) nf.convertShape(VectorOperators.F2I, I512, 0);
            FloatVector r = nf.fma(vNegLn2Hi, neg);
            r = nf.fma(vNegLn2Lo, r);
            FloatVector p = c6.fma(r, c5).fma(r, c4).fma(r, c3).fma(r, c2).fma(r, c1).fma(r, c1);
            FloatVector expNeg =
                    p.mul(nInt.add(v127).lanewise(VectorOperators.LSHL, 23).reinterpretAsFloats());
            gv.div(c1.add(expNeg)).intoArray(out, i);
        }
        for (; i < i1; i++) {
            float v = x[i];
            out[i] = v / (1.0f + fastExpScalar(-v));
        }
    }

    private static void siluMulRange_F512(float[] gate, float[] up, float[] out, int i0, int i1) {
        FloatVector vInvLn2 = FloatVector.broadcast(F512, 1.4426950408889634f);
        FloatVector vNegLn2Hi = FloatVector.broadcast(F512, -0.693359375f);
        FloatVector vNegLn2Lo = FloatVector.broadcast(F512, 2.12194440e-4f);
        FloatVector c1 = FloatVector.broadcast(F512, 1.0f);
        FloatVector c2 = FloatVector.broadcast(F512, 0.5f);
        FloatVector c3 = FloatVector.broadcast(F512, 0.16666667f);
        FloatVector c4 = FloatVector.broadcast(F512, 0.041666668f);
        FloatVector c5 = FloatVector.broadcast(F512, 0.008333334f);
        FloatVector c6 = FloatVector.broadcast(F512, 0.0013888889f);
        FloatVector vMin = FloatVector.broadcast(F512, -88.0f);
        FloatVector vMax = FloatVector.broadcast(F512, 88.0f);
        FloatVector magic = FloatVector.broadcast(F512, 12582912.0f);
        IntVector v127 = IntVector.broadcast(I512, 127);
        int i = i0;
        for (; i + 15 < i1; i += 16) {
            FloatVector gv = FloatVector.fromArray(F512, gate, i);
            FloatVector uv = FloatVector.fromArray(F512, up, i);
            FloatVector neg = gv.neg().max(vMin).min(vMax);
            FloatVector nf = neg.mul(vInvLn2).add(magic).sub(magic);
            IntVector nInt = (IntVector) nf.convertShape(VectorOperators.F2I, I512, 0);
            FloatVector r = nf.fma(vNegLn2Hi, neg);
            r = nf.fma(vNegLn2Lo, r);
            FloatVector p = c6.fma(r, c5).fma(r, c4).fma(r, c3).fma(r, c2).fma(r, c1).fma(r, c1);
            FloatVector expNeg =
                    p.mul(nInt.add(v127).lanewise(VectorOperators.LSHL, 23).reinterpretAsFloats());
            gv.div(c1.add(expNeg)).mul(uv).intoArray(out, i);
        }
        for (; i < i1; i++) {
            float v = gate[i];
            out[i] = (v / (1.0f + fastExpScalar(-v))) * up[i];
        }
    }

    private static void subExpRange_F512(float[] x, float sub, float[] out, int i0, int i1) {
        FloatVector vSub = FloatVector.broadcast(F512, sub);
        FloatVector vInvLn2 = FloatVector.broadcast(F512, 1.4426950408889634f);
        FloatVector vNegLn2Hi = FloatVector.broadcast(F512, -0.693359375f);
        FloatVector vNegLn2Lo = FloatVector.broadcast(F512, 2.12194440e-4f);
        FloatVector c1 = FloatVector.broadcast(F512, 1.0f);
        FloatVector c2 = FloatVector.broadcast(F512, 0.5f);
        FloatVector c3 = FloatVector.broadcast(F512, 0.16666667f);
        FloatVector c4 = FloatVector.broadcast(F512, 0.041666668f);
        FloatVector c5 = FloatVector.broadcast(F512, 0.008333334f);
        FloatVector c6 = FloatVector.broadcast(F512, 0.0013888889f);
        FloatVector vMin = FloatVector.broadcast(F512, -88.0f);
        FloatVector vMax = FloatVector.broadcast(F512, 88.0f);
        FloatVector magic = FloatVector.broadcast(F512, 12582912.0f);
        IntVector v127 = IntVector.broadcast(I512, 127);
        int i = i0;
        for (; i + 15 < i1; i += 16) {
            FloatVector xv = FloatVector.fromArray(F512, x, i).sub(vSub).max(vMin).min(vMax);
            FloatVector nf = xv.mul(vInvLn2).add(magic).sub(magic);
            IntVector nInt = (IntVector) nf.convertShape(VectorOperators.F2I, I512, 0);
            FloatVector r = nf.fma(vNegLn2Hi, xv);
            r = nf.fma(vNegLn2Lo, r);
            FloatVector p = c6.fma(r, c5).fma(r, c4).fma(r, c3).fma(r, c2).fma(r, c1).fma(r, c1);
            p.mul(nInt.add(v127).lanewise(VectorOperators.LSHL, 23).reinterpretAsFloats())
                    .intoArray(out, i);
        }
        for (; i < i1; i++) {
            out[i] = fastExpScalar(x[i] - sub);
        }
    }

    private static void binaryRange_F512(
            TensorBackend.BinaryOp op, float[] a, float[] b, float[] out, int i0, int i1) {
        int i = i0;
        switch (op) {
            case ADD -> {
                for (; i + 15 < i1; i += 16) {
                    FloatVector.fromArray(F512, a, i)
                            .add(FloatVector.fromArray(F512, b, i))
                            .intoArray(out, i);
                }
                for (; i < i1; i++) out[i] = a[i] + b[i];
            }
            case SUB -> {
                for (; i + 15 < i1; i += 16) {
                    FloatVector.fromArray(F512, a, i)
                            .sub(FloatVector.fromArray(F512, b, i))
                            .intoArray(out, i);
                }
                for (; i < i1; i++) out[i] = a[i] - b[i];
            }
            case MUL -> {
                for (; i + 15 < i1; i += 16) {
                    FloatVector.fromArray(F512, a, i)
                            .mul(FloatVector.fromArray(F512, b, i))
                            .intoArray(out, i);
                }
                for (; i < i1; i++) out[i] = a[i] * b[i];
            }
            case DIV -> {
                for (; i + 15 < i1; i += 16) {
                    FloatVector.fromArray(F512, a, i)
                            .div(FloatVector.fromArray(F512, b, i))
                            .intoArray(out, i);
                }
                for (; i < i1; i++) out[i] = a[i] / b[i];
            }
            default -> {}
        }
    }

    private static void binaryScalar_F512(
            TensorBackend.BinaryOp op,
            float[] a,
            float s,
            boolean scalarOnLeft,
            float[] out,
            int len) {
        FloatVector vs = FloatVector.broadcast(F512, s);
        int i = 0;
        switch (op) {
            case ADD -> {
                for (; i + 15 < len; i += 16) {
                    FloatVector.fromArray(F512, a, i).add(vs).intoArray(out, i);
                }
                for (; i < len; i++) out[i] = a[i] + s;
            }
            case SUB -> {
                if (scalarOnLeft) {
                    for (; i + 15 < len; i += 16) {
                        vs.sub(FloatVector.fromArray(F512, a, i)).intoArray(out, i);
                    }
                    for (; i < len; i++) out[i] = s - a[i];
                } else {
                    for (; i + 15 < len; i += 16) {
                        FloatVector.fromArray(F512, a, i).sub(vs).intoArray(out, i);
                    }
                    for (; i < len; i++) out[i] = a[i] - s;
                }
            }
            case MUL -> {
                for (; i + 15 < len; i += 16) {
                    FloatVector.fromArray(F512, a, i).mul(vs).intoArray(out, i);
                }
                for (; i < len; i++) out[i] = a[i] * s;
            }
            case DIV -> {
                if (scalarOnLeft) {
                    for (; i + 15 < len; i += 16) {
                        vs.div(FloatVector.fromArray(F512, a, i)).intoArray(out, i);
                    }
                    for (; i < len; i++) out[i] = s / a[i];
                } else {
                    for (; i + 15 < len; i += 16) {
                        FloatVector.fromArray(F512, a, i).div(vs).intoArray(out, i);
                    }
                    for (; i < len; i++) out[i] = a[i] / s;
                }
            }
            default -> {}
        }
    }

    private static void broadcastRowVec_F512(
            boolean isMul, float[] a, float[] rowVec, float[] out, int rows, int cols) {
        for (int r = 0; r < rows; r++) {
            int base = r * cols;
            int c = 0;
            if (isMul) {
                for (; c + 15 < cols; c += 16) {
                    FloatVector.fromArray(F512, a, base + c)
                            .mul(FloatVector.fromArray(F512, rowVec, c))
                            .intoArray(out, base + c);
                }
                for (; c < cols; c++) out[base + c] = a[base + c] * rowVec[c];
            } else {
                for (; c + 15 < cols; c += 16) {
                    FloatVector.fromArray(F512, a, base + c)
                            .add(FloatVector.fromArray(F512, rowVec, c))
                            .intoArray(out, base + c);
                }
                for (; c < cols; c++) out[base + c] = a[base + c] + rowVec[c];
            }
        }
    }

    private static void broadcastColVec_F512(
            boolean isMul, float[] a, float[] colVec, float[] out, int rows, int cols) {
        for (int r = 0; r < rows; r++) {
            int base = r * cols;
            float s = colVec[r];
            FloatVector vs = FloatVector.broadcast(F512, s);
            int c = 0;
            if (isMul) {
                for (; c + 15 < cols; c += 16) {
                    FloatVector.fromArray(F512, a, base + c).mul(vs).intoArray(out, base + c);
                }
                for (; c < cols; c++) out[base + c] = a[base + c] * s;
            } else {
                for (; c + 15 < cols; c += 16) {
                    FloatVector.fromArray(F512, a, base + c).add(vs).intoArray(out, base + c);
                }
                for (; c < cols; c++) out[base + c] = a[base + c] + s;
            }
        }
    }

    private static void broadcastRowVec_Scalar(
            boolean isMul, float[] a, float[] rowVec, float[] out, int rows, int cols) {
        for (int r = 0; r < rows; r++) {
            int base = r * cols;
            if (isMul) {
                for (int c = 0; c < cols; c++) out[base + c] = a[base + c] * rowVec[c];
            } else {
                for (int c = 0; c < cols; c++) out[base + c] = a[base + c] + rowVec[c];
            }
        }
    }

    private static void broadcastColVec_Scalar(
            boolean isMul, float[] a, float[] colVec, float[] out, int rows, int cols) {
        for (int r = 0; r < rows; r++) {
            int base = r * cols;
            float s = colVec[r];
            if (isMul) {
                for (int c = 0; c < cols; c++) out[base + c] = a[base + c] * s;
            } else {
                for (int c = 0; c < cols; c++) out[base + c] = a[base + c] + s;
            }
        }
    }

    private static void reduceAxis0_F512(
            float[] fa, float[] out, int rows, int cols, float invRows) {
        int c = 0;
        FloatVector vInv = FloatVector.broadcast(F512, invRows);
        for (; c + 15 < cols; c += 16) {
            FloatVector acc = FloatVector.zero(F512);
            for (int r = 0; r < rows; r++) {
                acc = acc.add(FloatVector.fromArray(F512, fa, r * cols + c));
            }
            acc.mul(vInv).intoArray(out, c);
        }
        for (; c < cols; c++) {
            float acc = 0.0f;
            for (int r = 0; r < rows; r++) {
                acc += fa[r * cols + c];
            }
            out[c] = acc * invRows;
        }
    }

    // ================================================================ AVX2 (256-bit) fallbacks

    private static void mulScalarMul_F256(float[] a, float s, float[] b, float[] out, int len) {
        FloatVector vs = FloatVector.broadcast(F256, s);
        int i = 0;
        for (; i + 7 < len; i += 8) {
            FloatVector.fromArray(F256, a, i)
                    .mul(vs)
                    .mul(FloatVector.fromArray(F256, b, i))
                    .intoArray(out, i);
        }
        for (; i < len; i++) out[i] = (a[i] * s) * b[i];
    }

    private static void mulScalarMulAdd_F256(
            float[] a, float s1, float[] b, float s3, float[] out, int len) {
        FloatVector vs1 = FloatVector.broadcast(F256, s1);
        FloatVector vs3 = FloatVector.broadcast(F256, s3);
        int i = 0;
        for (; i + 7 < len; i += 8) {
            FloatVector.fromArray(F256, a, i)
                    .mul(vs1)
                    .mul(FloatVector.fromArray(F256, b, i).add(vs3))
                    .intoArray(out, i);
        }
        for (; i < len; i++) out[i] = (a[i] * s1) * (b[i] + s3);
    }

    private static void siluRange_F256(float[] x, float[] out, int i0, int i1) {
        FloatVector vInvLn2 = FloatVector.broadcast(F256, 1.4426950408889634f);
        FloatVector vNegLn2Hi = FloatVector.broadcast(F256, -0.693359375f);
        FloatVector vNegLn2Lo = FloatVector.broadcast(F256, 2.12194440e-4f);
        FloatVector c1 = FloatVector.broadcast(F256, 1.0f);
        FloatVector c2 = FloatVector.broadcast(F256, 0.5f);
        FloatVector c3 = FloatVector.broadcast(F256, 0.16666667f);
        FloatVector c4 = FloatVector.broadcast(F256, 0.041666668f);
        FloatVector c5 = FloatVector.broadcast(F256, 0.008333334f);
        FloatVector c6 = FloatVector.broadcast(F256, 0.0013888889f);
        FloatVector vMin = FloatVector.broadcast(F256, -88.0f);
        FloatVector vMax = FloatVector.broadcast(F256, 88.0f);
        FloatVector magic = FloatVector.broadcast(F256, 12582912.0f);
        IntVector v127 = IntVector.broadcast(I256, 127);
        int i = i0;
        for (; i + 7 < i1; i += 8) {
            FloatVector gv = FloatVector.fromArray(F256, x, i);
            FloatVector neg = gv.neg().max(vMin).min(vMax);
            FloatVector nf = neg.mul(vInvLn2).add(magic).sub(magic);
            IntVector nInt = (IntVector) nf.convertShape(VectorOperators.F2I, I256, 0);
            FloatVector r = nf.fma(vNegLn2Hi, neg);
            r = nf.fma(vNegLn2Lo, r);
            FloatVector p = c6.fma(r, c5).fma(r, c4).fma(r, c3).fma(r, c2).fma(r, c1).fma(r, c1);
            FloatVector expNeg =
                    p.mul(nInt.add(v127).lanewise(VectorOperators.LSHL, 23).reinterpretAsFloats());
            gv.div(c1.add(expNeg)).intoArray(out, i);
        }
        for (; i < i1; i++) {
            float v = x[i];
            out[i] = v / (1.0f + fastExpScalar(-v));
        }
    }

    private static void siluMulRange_F256(float[] gate, float[] up, float[] out, int i0, int i1) {
        FloatVector vInvLn2 = FloatVector.broadcast(F256, 1.4426950408889634f);
        FloatVector vNegLn2Hi = FloatVector.broadcast(F256, -0.693359375f);
        FloatVector vNegLn2Lo = FloatVector.broadcast(F256, 2.12194440e-4f);
        FloatVector c1 = FloatVector.broadcast(F256, 1.0f);
        FloatVector c2 = FloatVector.broadcast(F256, 0.5f);
        FloatVector c3 = FloatVector.broadcast(F256, 0.16666667f);
        FloatVector c4 = FloatVector.broadcast(F256, 0.041666668f);
        FloatVector c5 = FloatVector.broadcast(F256, 0.008333334f);
        FloatVector c6 = FloatVector.broadcast(F256, 0.0013888889f);
        FloatVector vMin = FloatVector.broadcast(F256, -88.0f);
        FloatVector vMax = FloatVector.broadcast(F256, 88.0f);
        FloatVector magic = FloatVector.broadcast(F256, 12582912.0f);
        IntVector v127 = IntVector.broadcast(I256, 127);
        int i = i0;
        for (; i + 7 < i1; i += 8) {
            FloatVector gv = FloatVector.fromArray(F256, gate, i);
            FloatVector uv = FloatVector.fromArray(F256, up, i);
            FloatVector neg = gv.neg().max(vMin).min(vMax);
            FloatVector nf = neg.mul(vInvLn2).add(magic).sub(magic);
            IntVector nInt = (IntVector) nf.convertShape(VectorOperators.F2I, I256, 0);
            FloatVector r = nf.fma(vNegLn2Hi, neg);
            r = nf.fma(vNegLn2Lo, r);
            FloatVector p = c6.fma(r, c5).fma(r, c4).fma(r, c3).fma(r, c2).fma(r, c1).fma(r, c1);
            FloatVector expNeg =
                    p.mul(nInt.add(v127).lanewise(VectorOperators.LSHL, 23).reinterpretAsFloats());
            gv.div(c1.add(expNeg)).mul(uv).intoArray(out, i);
        }
        for (; i < i1; i++) {
            float v = gate[i];
            out[i] = (v / (1.0f + fastExpScalar(-v))) * up[i];
        }
    }

    private static void subExpRange_F256(float[] x, float sub, float[] out, int i0, int i1) {
        FloatVector vSub = FloatVector.broadcast(F256, sub);
        FloatVector vInvLn2 = FloatVector.broadcast(F256, 1.4426950408889634f);
        FloatVector vNegLn2Hi = FloatVector.broadcast(F256, -0.693359375f);
        FloatVector vNegLn2Lo = FloatVector.broadcast(F256, 2.12194440e-4f);
        FloatVector c1 = FloatVector.broadcast(F256, 1.0f);
        FloatVector c2 = FloatVector.broadcast(F256, 0.5f);
        FloatVector c3 = FloatVector.broadcast(F256, 0.16666667f);
        FloatVector c4 = FloatVector.broadcast(F256, 0.041666668f);
        FloatVector c5 = FloatVector.broadcast(F256, 0.008333334f);
        FloatVector c6 = FloatVector.broadcast(F256, 0.0013888889f);
        FloatVector vMin = FloatVector.broadcast(F256, -88.0f);
        FloatVector vMax = FloatVector.broadcast(F256, 88.0f);
        FloatVector magic = FloatVector.broadcast(F256, 12582912.0f);
        IntVector v127 = IntVector.broadcast(I256, 127);
        int i = i0;
        for (; i + 7 < i1; i += 8) {
            FloatVector xv = FloatVector.fromArray(F256, x, i).sub(vSub).max(vMin).min(vMax);
            FloatVector nf = xv.mul(vInvLn2).add(magic).sub(magic);
            IntVector nInt = (IntVector) nf.convertShape(VectorOperators.F2I, I256, 0);
            FloatVector r = nf.fma(vNegLn2Hi, xv);
            r = nf.fma(vNegLn2Lo, r);
            FloatVector p = c6.fma(r, c5).fma(r, c4).fma(r, c3).fma(r, c2).fma(r, c1).fma(r, c1);
            p.mul(nInt.add(v127).lanewise(VectorOperators.LSHL, 23).reinterpretAsFloats())
                    .intoArray(out, i);
        }
        for (; i < i1; i++) out[i] = fastExpScalar(x[i] - sub);
    }

    private static void binaryRange_F256(
            TensorBackend.BinaryOp op, float[] a, float[] b, float[] out, int i0, int i1) {
        int i = i0;
        switch (op) {
            case ADD -> {
                for (; i + 7 < i1; i += 8) {
                    FloatVector.fromArray(F256, a, i)
                            .add(FloatVector.fromArray(F256, b, i))
                            .intoArray(out, i);
                }
                for (; i < i1; i++) out[i] = a[i] + b[i];
            }
            case SUB -> {
                for (; i + 7 < i1; i += 8) {
                    FloatVector.fromArray(F256, a, i)
                            .sub(FloatVector.fromArray(F256, b, i))
                            .intoArray(out, i);
                }
                for (; i < i1; i++) out[i] = a[i] - b[i];
            }
            case MUL -> {
                for (; i + 7 < i1; i += 8) {
                    FloatVector.fromArray(F256, a, i)
                            .mul(FloatVector.fromArray(F256, b, i))
                            .intoArray(out, i);
                }
                for (; i < i1; i++) out[i] = a[i] * b[i];
            }
            case DIV -> {
                for (; i + 7 < i1; i += 8) {
                    FloatVector.fromArray(F256, a, i)
                            .div(FloatVector.fromArray(F256, b, i))
                            .intoArray(out, i);
                }
                for (; i < i1; i++) out[i] = a[i] / b[i];
            }
            default -> {}
        }
    }

    private static void binaryScalar_F256(
            TensorBackend.BinaryOp op,
            float[] a,
            float s,
            boolean scalarOnLeft,
            float[] out,
            int len) {
        FloatVector vs = FloatVector.broadcast(F256, s);
        int i = 0;
        switch (op) {
            case ADD -> {
                for (; i + 7 < len; i += 8)
                    FloatVector.fromArray(F256, a, i).add(vs).intoArray(out, i);
                for (; i < len; i++) out[i] = a[i] + s;
            }
            case SUB -> {
                if (scalarOnLeft) {
                    for (; i + 7 < len; i += 8)
                        vs.sub(FloatVector.fromArray(F256, a, i)).intoArray(out, i);
                    for (; i < len; i++) out[i] = s - a[i];
                } else {
                    for (; i + 7 < len; i += 8)
                        FloatVector.fromArray(F256, a, i).sub(vs).intoArray(out, i);
                    for (; i < len; i++) out[i] = a[i] - s;
                }
            }
            case MUL -> {
                for (; i + 7 < len; i += 8)
                    FloatVector.fromArray(F256, a, i).mul(vs).intoArray(out, i);
                for (; i < len; i++) out[i] = a[i] * s;
            }
            case DIV -> {
                if (scalarOnLeft) {
                    for (; i + 7 < len; i += 8)
                        vs.div(FloatVector.fromArray(F256, a, i)).intoArray(out, i);
                    for (; i < len; i++) out[i] = s / a[i];
                } else {
                    for (; i + 7 < len; i += 8)
                        FloatVector.fromArray(F256, a, i).div(vs).intoArray(out, i);
                    for (; i < len; i++) out[i] = a[i] / s;
                }
            }
            default -> {}
        }
    }
}
