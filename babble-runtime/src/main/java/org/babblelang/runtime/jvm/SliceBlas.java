package org.babblelang.runtime.jvm;

/**
 * Zero-allocation deterministic 2-D BLAS-2/3 kernels ({@code gemv}, {@code ger}, {@code gemm}) on
 * strided {@link Slice} and {@link NdSlice} views ({@code BIP108-D8}).
 *
 * <p>Uses plain IEEE-754 {@code *} and {@code +} (no {@code Math.fma}) with canonical accumulation
 * orders so Interpreter, HotSpot C2 AVX2/AVX-512 auto-vectorization, and WebAssembly 3.0 {@code
 * v128} SIMD produce bit-for-bit identical results across all 11 {@code BIP067} engines:
 *
 * <ul>
 *   <li>{@code gemv}: canonical 4-way {@code k}-tree {@code ((s0 + s1) + (s2 + s3))} + scalar tail
 *       per row, register-blocked 4 rows at a time across {@code m}.
 *   <li>{@code ger}: {@code dst[i, j] = dst[i, j] + (alpha * x[i]) * y[j]}, vectorized across
 *       {@code j}.
 *   <li>{@code gemm}: pre-scales {@code dst} by {@code beta} ({@code beta == 0} overwrites with
 *       {@code 0} without reading prior {@code NaN}s), then accumulates {@code dst[i, j] = dst[i,
 *       j] + (alpha * A[i, k]) * B[k, j]} sequentially over {@code k = 0..<K}, vectorizing across
 *       {@code j = 0..<N} with 4-row {@code i} unrolling (or unit-stride {@code k} blocking when
 *       {@code B} is transposed with {@code B.stride(0) == 1}).
 * </ul>
 *
 * <p>Strictly confined to {@code java.base}.
 */
public final class SliceBlas {
    private SliceBlas() {}

    // ---------------------------------------------------------------- GEMV

    public static void gemvFloat(Slice dst, float alpha, NdSlice a, Slice x, float beta) {
        if (a.rank() != 2) {
            throw new IllegalArgumentException(
                    "gemv matrix A must have rank 2, got rank " + a.rank());
        }
        int m = a.dim(0);
        int k = a.dim(1);
        if (dst.length != m || x.length != k) {
            throw new IllegalArgumentException(
                    "gemv shape mismatch: dst("
                            + dst.length
                            + "), A("
                            + m
                            + ", "
                            + k
                            + "), x("
                            + x.length
                            + ")");
        }
        if (m == 0) {
            return;
        }
        float[] dArr = (float[]) dst.backing;
        float[] aArr = (float[]) a.backing;
        float[] xArr = (float[]) x.backing;
        int dOff = dst.offset;
        int dSt = dst.stride;
        int aOff = a.offset;
        int aS0 = a.stride(0);
        int aS1 = a.stride(1);
        int xOff = x.offset;
        int xSt = x.stride;

        int i = 0;
        if (aS1 == 1 && xSt == 1) {
            int mLim = m - 3;
            int kLim = k - 3;
            for (; i < mLim; i += 4) {
                int r0 = aOff + i * aS0;
                int r1 = r0 + aS0;
                int r2 = r1 + aS0;
                int r3 = r2 + aS0;
                float s00 = 0.0f, s01 = 0.0f, s02 = 0.0f, s03 = 0.0f;
                float s10 = 0.0f, s11 = 0.0f, s12 = 0.0f, s13 = 0.0f;
                float s20 = 0.0f, s21 = 0.0f, s22 = 0.0f, s23 = 0.0f;
                float s30 = 0.0f, s31 = 0.0f, s32 = 0.0f, s33 = 0.0f;
                int p = 0;
                for (; p < kLim; p += 4) {
                    float x0 = xArr[xOff + p];
                    float x1 = xArr[xOff + p + 1];
                    float x2 = xArr[xOff + p + 2];
                    float x3 = xArr[xOff + p + 3];
                    s00 += aArr[r0 + p] * x0;
                    s01 += aArr[r0 + p + 1] * x1;
                    s02 += aArr[r0 + p + 2] * x2;
                    s03 += aArr[r0 + p + 3] * x3;
                    s10 += aArr[r1 + p] * x0;
                    s11 += aArr[r1 + p + 1] * x1;
                    s12 += aArr[r1 + p + 2] * x2;
                    s13 += aArr[r1 + p + 3] * x3;
                    s20 += aArr[r2 + p] * x0;
                    s21 += aArr[r2 + p + 1] * x1;
                    s22 += aArr[r2 + p + 2] * x2;
                    s23 += aArr[r2 + p + 3] * x3;
                    s30 += aArr[r3 + p] * x0;
                    s31 += aArr[r3 + p + 1] * x1;
                    s32 += aArr[r3 + p + 2] * x2;
                    s33 += aArr[r3 + p + 3] * x3;
                }
                float sum0 = (s00 + s01) + (s02 + s03);
                float sum1 = (s10 + s11) + (s12 + s13);
                float sum2 = (s20 + s21) + (s22 + s23);
                float sum3 = (s30 + s31) + (s32 + s33);
                for (; p < k; p++) {
                    float xp = xArr[xOff + p];
                    sum0 += aArr[r0 + p] * xp;
                    sum1 += aArr[r1 + p] * xp;
                    sum2 += aArr[r2 + p] * xp;
                    sum3 += aArr[r3 + p] * xp;
                }
                storeGemvFloat(dArr, dOff + i * dSt, sum0, alpha, beta);
                storeGemvFloat(dArr, dOff + (i + 1) * dSt, sum1, alpha, beta);
                storeGemvFloat(dArr, dOff + (i + 2) * dSt, sum2, alpha, beta);
                storeGemvFloat(dArr, dOff + (i + 3) * dSt, sum3, alpha, beta);
            }
        }
        for (; i < m; i++) {
            float sum = Slice.dotFloatStrided(aArr, aOff + i * aS0, aS1, xArr, xOff, xSt, k);
            storeGemvFloat(dArr, dOff + i * dSt, sum, alpha, beta);
        }
    }

    private static void storeGemvFloat(float[] dst, int idx, float dot, float alpha, float beta) {
        dst[idx] = beta == 0.0f ? alpha * dot : alpha * dot + beta * dst[idx];
    }

    public static void gemvDouble(Slice dst, double alpha, NdSlice a, Slice x, double beta) {
        if (a.rank() != 2) {
            throw new IllegalArgumentException(
                    "gemv matrix A must have rank 2, got rank " + a.rank());
        }
        int m = a.dim(0);
        int k = a.dim(1);
        if (dst.length != m || x.length != k) {
            throw new IllegalArgumentException(
                    "gemv shape mismatch: dst("
                            + dst.length
                            + "), A("
                            + m
                            + ", "
                            + k
                            + "), x("
                            + x.length
                            + ")");
        }
        if (m == 0) {
            return;
        }
        double[] dArr = (double[]) dst.backing;
        double[] aArr = (double[]) a.backing;
        double[] xArr = (double[]) x.backing;
        int dOff = dst.offset;
        int dSt = dst.stride;
        int aOff = a.offset;
        int aS0 = a.stride(0);
        int aS1 = a.stride(1);
        int xOff = x.offset;
        int xSt = x.stride;

        for (int i = 0; i < m; i++) {
            double sum = Slice.dotDoubleStrided(aArr, aOff + i * aS0, aS1, xArr, xOff, xSt, k);
            int idx = dOff + i * dSt;
            dArr[idx] = beta == 0.0 ? alpha * sum : alpha * sum + beta * dArr[idx];
        }
    }

    // ---------------------------------------------------------------- GER

    public static void gerFloat(NdSlice dst, float alpha, Slice x, Slice y) {
        if (dst.rank() != 2) {
            throw new IllegalArgumentException(
                    "ger target must have rank 2, got rank " + dst.rank());
        }
        int m = dst.dim(0);
        int n = dst.dim(1);
        if (x.length != m || y.length != n) {
            throw new IllegalArgumentException(
                    "ger shape mismatch: dst("
                            + m
                            + ", "
                            + n
                            + "), x("
                            + x.length
                            + "), y("
                            + y.length
                            + ")");
        }
        if (m == 0 || n == 0) {
            return;
        }
        float[] dArr = (float[]) dst.backing;
        float[] xArr = (float[]) x.backing;
        float[] yArr = (float[]) y.backing;
        int dOff = dst.offset;
        int dS0 = dst.stride(0);
        int dS1 = dst.stride(1);
        int xOff = x.offset;
        int xSt = x.stride;
        int yOff = y.offset;
        int ySt = y.stride;

        if (dS1 == 1 && ySt == 1) {
            for (int i = 0; i < m; i++) {
                float ax = alpha * xArr[xOff + i * xSt];
                int rowOff = dOff + i * dS0;
                for (int j = 0; j < n; j++) {
                    dArr[rowOff + j] += ax * yArr[yOff + j];
                }
            }
            return;
        }
        for (int i = 0; i < m; i++) {
            float ax = alpha * xArr[xOff + i * xSt];
            int rowOff = dOff + i * dS0;
            for (int j = 0; j < n; j++) {
                dArr[rowOff + j * dS1] += ax * yArr[yOff + j * ySt];
            }
        }
    }

    public static void gerDouble(NdSlice dst, double alpha, Slice x, Slice y) {
        if (dst.rank() != 2) {
            throw new IllegalArgumentException(
                    "ger target must have rank 2, got rank " + dst.rank());
        }
        int m = dst.dim(0);
        int n = dst.dim(1);
        if (x.length != m || y.length != n) {
            throw new IllegalArgumentException(
                    "ger shape mismatch: dst("
                            + m
                            + ", "
                            + n
                            + "), x("
                            + x.length
                            + "), y("
                            + y.length
                            + ")");
        }
        if (m == 0 || n == 0) {
            return;
        }
        double[] dArr = (double[]) dst.backing;
        double[] xArr = (double[]) x.backing;
        double[] yArr = (double[]) y.backing;
        int dOff = dst.offset;
        int dS0 = dst.stride(0);
        int dS1 = dst.stride(1);
        int xOff = x.offset;
        int xSt = x.stride;
        int yOff = y.offset;
        int ySt = y.stride;

        if (dS1 == 1 && ySt == 1) {
            for (int i = 0; i < m; i++) {
                double ax = alpha * xArr[xOff + i * xSt];
                int rowOff = dOff + i * dS0;
                for (int j = 0; j < n; j++) {
                    dArr[rowOff + j] += ax * yArr[yOff + j];
                }
            }
            return;
        }
        for (int i = 0; i < m; i++) {
            double ax = alpha * xArr[xOff + i * xSt];
            int rowOff = dOff + i * dS0;
            for (int j = 0; j < n; j++) {
                dArr[rowOff + j * dS1] += ax * yArr[yOff + j * ySt];
            }
        }
    }

    // ---------------------------------------------------------------- GEMM

    public static void gemmFloat(NdSlice dst, float alpha, NdSlice a, NdSlice b, float beta) {
        validateGemmShapes(dst, a, b);
        int m = dst.dim(0);
        int n = dst.dim(1);
        int k = a.dim(1);
        if (m == 0 || n == 0) {
            return;
        }
        float[] dArr = (float[]) dst.backing;
        float[] aArr = (float[]) a.backing;
        float[] bArr = (float[]) b.backing;
        int dOff = dst.offset;
        int dS0 = dst.stride(0);
        int dS1 = dst.stride(1);
        int aOff = a.offset;
        int aS0 = a.stride(0);
        int aS1 = a.stride(1);
        int bOff = b.offset;
        int bS0 = b.stride(0);
        int bS1 = b.stride(1);

        // Transposed-B fast path (e.g. Q @ K^T where B = K.transpose() has bS0 == 1 and A has aS1
        // == 1): sequential k = 0..<K with 2x2 register blocking produces the exact same IEEE-754
        // accumulation sequence as the (i, k, j) loop while streaming unit-stride k lines.
        if (bS1 != 1 && aS1 == 1 && bS0 == 1) {
            gemmFloatTransposedB(
                    dArr, dOff, dS0, dS1, alpha, aArr, aOff, aS0, bArr, bOff, bS1, beta, m, n, k);
            return;
        }

        // Scale/zero dst rows before sequential-k accumulation.
        initGemmDstFloat(dArr, dOff, dS0, dS1, m, n, beta);
        if (k == 0) {
            return;
        }

        if (dS1 == 1 && bS1 == 1) {
            gemmFloatRows(dArr, dOff, dS0, alpha, aArr, aOff, aS0, aS1, bArr, bOff, bS0, m, n, k);
            return;
        }

        for (int i = 0; i < m; i++) {
            int dr = dOff + i * dS0;
            int ar = aOff + i * aS0;
            for (int p = 0; p < k; p++) {
                float av = alpha * aArr[ar + p * aS1];
                int br = bOff + p * bS0;
                for (int j = 0; j < n; j++) {
                    dArr[dr + j * dS1] += av * bArr[br + j * bS1];
                }
            }
        }
    }

    private static void gemmFloatTransposedB(
            float[] dArr,
            int dOff,
            int dS0,
            int dS1,
            float alpha,
            float[] aArr,
            int aOff,
            int aS0,
            float[] bArr,
            int bOff,
            int bS1,
            float beta,
            int m,
            int n,
            int k) {
        int i = 0;
        int mLim = m - 1;
        int nLim = n - 1;
        for (; i < mLim; i += 2) {
            int ar0 = aOff + i * aS0;
            int ar1 = ar0 + aS0;
            int dr0 = dOff + i * dS0;
            int dr1 = dr0 + dS0;
            int j = 0;
            for (; j < nLim; j += 2) {
                int bc0 = bOff + j * bS1;
                int bc1 = bc0 + bS1;
                int d00Idx = dr0 + j * dS1;
                int d01Idx = d00Idx + dS1;
                int d10Idx = dr1 + j * dS1;
                int d11Idx = d10Idx + dS1;
                float c00 = beta == 0.0f ? 0.0f : beta * dArr[d00Idx];
                float c01 = beta == 0.0f ? 0.0f : beta * dArr[d01Idx];
                float c10 = beta == 0.0f ? 0.0f : beta * dArr[d10Idx];
                float c11 = beta == 0.0f ? 0.0f : beta * dArr[d11Idx];
                for (int p = 0; p < k; p++) {
                    float a0 = alpha * aArr[ar0 + p];
                    float a1 = alpha * aArr[ar1 + p];
                    float b0 = bArr[bc0 + p];
                    float b1 = bArr[bc1 + p];
                    c00 += a0 * b0;
                    c01 += a0 * b1;
                    c10 += a1 * b0;
                    c11 += a1 * b1;
                }
                dArr[d00Idx] = c00;
                dArr[d01Idx] = c01;
                dArr[d10Idx] = c10;
                dArr[d11Idx] = c11;
            }
            for (; j < n; j++) {
                int bc = bOff + j * bS1;
                int d0Idx = dr0 + j * dS1;
                int d1Idx = dr1 + j * dS1;
                float c0 = beta == 0.0f ? 0.0f : beta * dArr[d0Idx];
                float c1 = beta == 0.0f ? 0.0f : beta * dArr[d1Idx];
                for (int p = 0; p < k; p++) {
                    float b0 = bArr[bc + p];
                    c0 += (alpha * aArr[ar0 + p]) * b0;
                    c1 += (alpha * aArr[ar1 + p]) * b0;
                }
                dArr[d0Idx] = c0;
                dArr[d1Idx] = c1;
            }
        }
        for (; i < m; i++) {
            int ar = aOff + i * aS0;
            int dr = dOff + i * dS0;
            for (int j = 0; j < n; j++) {
                int bc = bOff + j * bS1;
                int dIdx = dr + j * dS1;
                float c = beta == 0.0f ? 0.0f : beta * dArr[dIdx];
                for (int p = 0; p < k; p++) {
                    c += (alpha * aArr[ar + p]) * bArr[bc + p];
                }
                dArr[dIdx] = c;
            }
        }
    }

    /**
     * {@code dst += alpha * a * b} for rows with unit stride. Four steps of {@code k} share one
     * load and store of each {@code dst} element, in the order of the plain {@code k} loop, so the
     * result has the same bits. The smaller of {@code dst} and {@code b} stays in the cache.
     */
    private static void gemmFloatRows(
            float[] dArr,
            int dOff,
            int dS0,
            float alpha,
            float[] aArr,
            int aOff,
            int aS0,
            int aS1,
            float[] bArr,
            int bOff,
            int bS0,
            int m,
            int n,
            int k) {
        if (m <= k) {
            for (int p = 0; p < k; p += 4) {
                for (int i = 0; i < m; i++) {
                    addRowsFloat(
                            dArr,
                            dOff + i * dS0,
                            alpha,
                            aArr,
                            aOff + i * aS0 + p * aS1,
                            aS1,
                            bArr,
                            bOff + p * bS0,
                            bS0,
                            n,
                            Math.min(4, k - p));
                }
            }
            return;
        }
        for (int i = 0; i < m; i++) {
            for (int p = 0; p < k; p += 4) {
                addRowsFloat(
                        dArr,
                        dOff + i * dS0,
                        alpha,
                        aArr,
                        aOff + i * aS0 + p * aS1,
                        aS1,
                        bArr,
                        bOff + p * bS0,
                        bS0,
                        n,
                        Math.min(4, k - p));
            }
        }
    }

    /** Adds {@code steps <= 4} scaled rows of {@code b} to one row of {@code dst}. */
    private static void addRowsFloat(
            float[] dArr,
            int dr,
            float alpha,
            float[] aArr,
            int ar,
            int aS1,
            float[] bArr,
            int b0,
            int bS0,
            int n,
            int steps) {
        if (steps < 4) {
            for (int s = 0; s < steps; s++) {
                float av = alpha * aArr[ar + s * aS1];
                int br = b0 + s * bS0;
                for (int j = 0; j < n; j++) {
                    dArr[dr + j] += av * bArr[br + j];
                }
            }
            return;
        }
        float a0 = alpha * aArr[ar];
        float a1 = alpha * aArr[ar + aS1];
        float a2 = alpha * aArr[ar + 2 * aS1];
        float a3 = alpha * aArr[ar + 3 * aS1];
        int b1 = b0 + bS0;
        int b2 = b1 + bS0;
        int b3 = b2 + bS0;
        for (int j = 0; j < n; j++) {
            dArr[dr + j] =
                    dArr[dr + j]
                            + a0 * bArr[b0 + j]
                            + a1 * bArr[b1 + j]
                            + a2 * bArr[b2 + j]
                            + a3 * bArr[b3 + j];
        }
    }

    private static void initGemmDstFloat(
            float[] dArr, int dOff, int dS0, int dS1, int m, int n, float beta) {
        if (beta == 0.0f) {
            if (dS1 == 1) {
                for (int i = 0; i < m; i++) {
                    int row = dOff + i * dS0;
                    java.util.Arrays.fill(dArr, row, row + n, 0.0f);
                }
            } else {
                for (int i = 0; i < m; i++) {
                    int row = dOff + i * dS0;
                    for (int j = 0; j < n; j++) {
                        dArr[row + j * dS1] = 0.0f;
                    }
                }
            }
        } else if (beta != 1.0f) {
            if (dS1 == 1) {
                for (int i = 0; i < m; i++) {
                    int row = dOff + i * dS0;
                    for (int j = 0; j < n; j++) {
                        dArr[row + j] *= beta;
                    }
                }
            } else {
                for (int i = 0; i < m; i++) {
                    int row = dOff + i * dS0;
                    for (int j = 0; j < n; j++) {
                        dArr[row + j * dS1] *= beta;
                    }
                }
            }
        }
    }

    public static void gemmDouble(NdSlice dst, double alpha, NdSlice a, NdSlice b, double beta) {
        validateGemmShapes(dst, a, b);
        int m = dst.dim(0);
        int n = dst.dim(1);
        int k = a.dim(1);
        if (m == 0 || n == 0) {
            return;
        }
        double[] dArr = (double[]) dst.backing;
        double[] aArr = (double[]) a.backing;
        double[] bArr = (double[]) b.backing;
        int dOff = dst.offset;
        int dS0 = dst.stride(0);
        int dS1 = dst.stride(1);
        int aOff = a.offset;
        int aS0 = a.stride(0);
        int aS1 = a.stride(1);
        int bOff = b.offset;
        int bS0 = b.stride(0);
        int bS1 = b.stride(1);

        initGemmDstDouble(dArr, dOff, dS0, dS1, m, n, beta);
        if (k == 0) {
            return;
        }

        if (dS1 == 1 && bS1 == 1) {
            gemmDoubleRows(dArr, dOff, dS0, alpha, aArr, aOff, aS0, aS1, bArr, bOff, bS0, m, n, k);
            return;
        }

        for (int i = 0; i < m; i++) {
            int dr = dOff + i * dS0;
            int ar = aOff + i * aS0;
            for (int p = 0; p < k; p++) {
                double av = alpha * aArr[ar + p * aS1];
                int br = bOff + p * bS0;
                for (int j = 0; j < n; j++) {
                    dArr[dr + j * dS1] += av * bArr[br + j * bS1];
                }
            }
        }
    }

    /**
     * {@code dst += alpha * a * b} for rows with unit stride. Four steps of {@code k} share one
     * load and store of each {@code dst} element, in the order of the plain {@code k} loop, so the
     * result has the same bits. The smaller of {@code dst} and {@code b} stays in the cache.
     */
    private static void gemmDoubleRows(
            double[] dArr,
            int dOff,
            int dS0,
            double alpha,
            double[] aArr,
            int aOff,
            int aS0,
            int aS1,
            double[] bArr,
            int bOff,
            int bS0,
            int m,
            int n,
            int k) {
        if (m <= k) {
            for (int p = 0; p < k; p += 4) {
                for (int i = 0; i < m; i++) {
                    addRowsDouble(
                            dArr,
                            dOff + i * dS0,
                            alpha,
                            aArr,
                            aOff + i * aS0 + p * aS1,
                            aS1,
                            bArr,
                            bOff + p * bS0,
                            bS0,
                            n,
                            Math.min(4, k - p));
                }
            }
            return;
        }
        for (int i = 0; i < m; i++) {
            for (int p = 0; p < k; p += 4) {
                addRowsDouble(
                        dArr,
                        dOff + i * dS0,
                        alpha,
                        aArr,
                        aOff + i * aS0 + p * aS1,
                        aS1,
                        bArr,
                        bOff + p * bS0,
                        bS0,
                        n,
                        Math.min(4, k - p));
            }
        }
    }

    /** Adds {@code steps <= 4} scaled rows of {@code b} to one row of {@code dst}. */
    private static void addRowsDouble(
            double[] dArr,
            int dr,
            double alpha,
            double[] aArr,
            int ar,
            int aS1,
            double[] bArr,
            int b0,
            int bS0,
            int n,
            int steps) {
        if (steps < 4) {
            for (int s = 0; s < steps; s++) {
                double av = alpha * aArr[ar + s * aS1];
                int br = b0 + s * bS0;
                for (int j = 0; j < n; j++) {
                    dArr[dr + j] += av * bArr[br + j];
                }
            }
            return;
        }
        double a0 = alpha * aArr[ar];
        double a1 = alpha * aArr[ar + aS1];
        double a2 = alpha * aArr[ar + 2 * aS1];
        double a3 = alpha * aArr[ar + 3 * aS1];
        int b1 = b0 + bS0;
        int b2 = b1 + bS0;
        int b3 = b2 + bS0;
        for (int j = 0; j < n; j++) {
            dArr[dr + j] =
                    dArr[dr + j]
                            + a0 * bArr[b0 + j]
                            + a1 * bArr[b1 + j]
                            + a2 * bArr[b2 + j]
                            + a3 * bArr[b3 + j];
        }
    }

    private static void initGemmDstDouble(
            double[] dArr, int dOff, int dS0, int dS1, int m, int n, double beta) {
        if (beta == 0.0) {
            if (dS1 == 1) {
                for (int i = 0; i < m; i++) {
                    int row = dOff + i * dS0;
                    java.util.Arrays.fill(dArr, row, row + n, 0.0);
                }
            } else {
                for (int i = 0; i < m; i++) {
                    int row = dOff + i * dS0;
                    for (int j = 0; j < n; j++) {
                        dArr[row + j * dS1] = 0.0;
                    }
                }
            }
        } else if (beta != 1.0) {
            if (dS1 == 1) {
                for (int i = 0; i < m; i++) {
                    int row = dOff + i * dS0;
                    for (int j = 0; j < n; j++) {
                        dArr[row + j] *= beta;
                    }
                }
            } else {
                for (int i = 0; i < m; i++) {
                    int row = dOff + i * dS0;
                    for (int j = 0; j < n; j++) {
                        dArr[row + j * dS1] *= beta;
                    }
                }
            }
        }
    }

    private static void validateGemmShapes(NdSlice dst, NdSlice a, NdSlice b) {
        if (dst.rank() != 2 || a.rank() != 2 || b.rank() != 2) {
            throw new IllegalArgumentException(
                    "gemm requires rank-2 slices, got ranks ("
                            + dst.rank()
                            + ", "
                            + a.rank()
                            + ", "
                            + b.rank()
                            + ")");
        }
        int m = dst.dim(0);
        int n = dst.dim(1);
        if (a.dim(0) != m || a.dim(1) != b.dim(0) || b.dim(1) != n) {
            throw new IllegalArgumentException(
                    "gemm shape mismatch: dst("
                            + m
                            + ", "
                            + n
                            + "), A("
                            + a.dim(0)
                            + ", "
                            + a.dim(1)
                            + "), B("
                            + b.dim(0)
                            + ", "
                            + b.dim(1)
                            + ")");
        }
    }
}
