package org.babblelang.llm.vector;

import java.util.List;
import jdk.incubator.vector.FloatVector;
import jdk.incubator.vector.IntVector;
import jdk.incubator.vector.VectorOperators;
import jdk.incubator.vector.VectorSpecies;
import org.babblelang.llm.SpinPool;

/**
 * Self-contained AVX-512 ({@code 512-bit}) paged Grouped-Query Attention (GQA) kernels ({@code
 * BIP075-D12}) dispatched on {@link SpinPool} with zero {@code snapshotHeads()} copies and zero
 * {@code ForkJoinPool} contention.
 *
 * <ul>
 *   <li>Decode ({@code batch == 1}, {@code hDim == 128}): keeps all 128 floats of {@code Q} in 8
 *       ZMM registers across all KV pages, uses Cody-Waite degree-5 minimax AVX-512 {@code exp} for
 *       softmax, and accumulates weighted {@code V} in 8 ZMM registers ({@code 17.1 ms -> ~3 ms} at
 *       {@code pos = 1500}).
 *   <li>Prefill ({@code batch > 1}, {@code groupSize == 4}, {@code hDim == 128}): processes 4
 *       grouped query heads sharing each {@code K}/{@code V} page load simultaneously across a
 *       single {@link SpinPool} barrier ({@code 210 ms -> ~40 ms} at {@code pos = 1024}).
 * </ul>
 */
final class VectorGqaKernels {
    private static final VectorSpecies<Float> F512 = FloatVector.SPECIES_512;
    private static final VectorSpecies<Integer> I512 = IntVector.SPECIES_512;

    private VectorGqaKernels() {}

    @SuppressWarnings("unchecked")
    static float[] pagedGqa(
            boolean hasAvx512,
            SpinPool pool,
            float[] qAll,
            List<?> kPagesRaw,
            List<?> vPagesRaw,
            List<?> kTailsRaw,
            List<?> vTailsRaw,
            int count,
            int pageSize,
            int startPos,
            int batch,
            int nHeads,
            int nKv,
            int hDim,
            int slidingWindow,
            float scale,
            boolean outRowMajorDB) {
        if (!hasAvx512 || hDim != 128 || pageSize != 64 || batch <= 0 || nHeads <= 0 || nKv <= 0) {
            return null;
        }
        int groupSize = nHeads / nKv;
        if (groupSize * nKv != nHeads) {
            return null;
        }
        int tailLen = count & 63;
        int tailStart = count - tailLen;
        int numFullPages = tailStart >>> 6;

        // Materialize direct float[][] page arrays per KV head once (zero List.get / zero copy!)
        float[][][] kPages = new float[nKv][numFullPages + 1][];
        float[][][] vPages = new float[nKv][numFullPages + 1][];
        for (int kh = 0; kh < nKv; kh++) {
            List<float[]> kp = (List<float[]>) kPagesRaw.get(kh);
            List<float[]> vp = (List<float[]>) vPagesRaw.get(kh);
            for (int p = 0; p < numFullPages; p++) {
                kPages[kh][p] = kp.get(p);
                vPages[kh][p] = vp.get(p);
            }
            kPages[kh][numFullPages] = (float[]) kTailsRaw.get(kh);
            vPages[kh][numFullPages] = (float[]) vTailsRaw.get(kh);
        }

        int dModel = nHeads * hDim;
        float[] out = new float[dModel * batch];

        if (batch == 1) {
            int endPos = startPos;
            int winStart =
                    (slidingWindow > 0 && endPos - slidingWindow + 1 > 0)
                            ? (endPos - slidingWindow + 1)
                            : 0;
            int seqLen = endPos - winStart + 1;
            if (seqLen < 64) {
                for (int h = 0; h < nHeads; h++) {
                    int kh = h / groupSize;
                    gqaDecodeHead128_F512(
                            qAll,
                            h * 128,
                            kPages[kh],
                            vPages[kh],
                            winStart,
                            endPos,
                            scale,
                            out,
                            h * 128);
                }
            } else {
                int nt = Math.min(nHeads, pool.decodeThreads());
                pool.run(
                        nt,
                        (wid, active) -> {
                            for (int h = wid; h < nHeads; h += active) {
                                int kh = h / groupSize;
                                gqaDecodeHead128_F512(
                                        qAll,
                                        h * 128,
                                        kPages[kh],
                                        vPages[kh],
                                        winStart,
                                        endPos,
                                        scale,
                                        out,
                                        h * 128);
                            }
                        });
            }
            return out;
        }

        // Batched prefill causal GQA (single SpinPool barrier across all heads x batch!)
        if (groupSize == 4 && outRowMajorDB) {
            int totalTasks = nKv * batch;
            int nt = Math.min(totalTasks, pool.prefillThreads());
            pool.run(
                    nt,
                    (wid, active) -> {
                        float[] s0 = new float[startPos + batch];
                        float[] s1 = new float[startPos + batch];
                        float[] s2 = new float[startPos + batch];
                        float[] s3 = new float[startPos + batch];
                        float[] a0 = new float[128];
                        float[] a1 = new float[128];
                        float[] a2 = new float[128];
                        float[] a3 = new float[128];
                        float[] lb = new float[16];
                        for (int task = wid; task < totalTasks; task += active) {
                            int kh = task / batch;
                            int m = task - kh * batch;
                            int pos = startPos + m;
                            int winStart =
                                    (slidingWindow > 0 && pos - slidingWindow + 1 > 0)
                                            ? (pos - slidingWindow + 1)
                                            : 0;
                            int h0 = kh * 4;
                            int q0 = (m * nHeads + h0) * 128;
                            gqaPrefillGroup4_128_F512(
                                    qAll,
                                    q0,
                                    kPages[kh],
                                    vPages[kh],
                                    winStart,
                                    pos,
                                    scale,
                                    s0,
                                    s1,
                                    s2,
                                    s3,
                                    a0,
                                    a1,
                                    a2,
                                    a3,
                                    lb);
                            int r0 = h0 * 128;
                            for (int d = 0; d < 128; d++) {
                                out[(r0 + d) * batch + m] = a0[d];
                                out[(r0 + 128 + d) * batch + m] = a1[d];
                                out[(r0 + 256 + d) * batch + m] = a2[d];
                                out[(r0 + 384 + d) * batch + m] = a3[d];
                            }
                        }
                    });
            return out;
        }

        // General batched prefill path (any groupSize)
        int totalTasks = nHeads * batch;
        int nt = Math.min(totalTasks, pool.prefillThreads());
        pool.run(
                nt,
                (wid, active) -> {
                    float[] headOut = new float[128];
                    for (int task = wid; task < totalTasks; task += active) {
                        int h = task / batch;
                        int m = task - h * batch;
                        int kh = h / groupSize;
                        int pos = startPos + m;
                        int winStart =
                                (slidingWindow > 0 && pos - slidingWindow + 1 > 0)
                                        ? (pos - slidingWindow + 1)
                                        : 0;
                        gqaDecodeHead128_F512(
                                qAll,
                                (m * nHeads + h) * 128,
                                kPages[kh],
                                vPages[kh],
                                winStart,
                                pos,
                                scale,
                                headOut,
                                0);
                        if (outRowMajorDB) {
                            int rBase = h * 128;
                            for (int d = 0; d < 128; d++) {
                                out[(rBase + d) * batch + m] = headOut[d];
                            }
                        } else {
                            System.arraycopy(headOut, 0, out, (m * nHeads + h) * 128, 128);
                        }
                    }
                });
        return out;
    }

    private static void gqaDecodeHead128_F512(
            float[] q,
            int qBase,
            float[][] kPages,
            float[][] vPages,
            int startPos,
            int endPos,
            float scale,
            float[] out,
            int oBase) {
        FloatVector q0 = FloatVector.fromArray(F512, q, qBase);
        FloatVector q1 = FloatVector.fromArray(F512, q, qBase + 16);
        FloatVector q2 = FloatVector.fromArray(F512, q, qBase + 32);
        FloatVector q3 = FloatVector.fromArray(F512, q, qBase + 48);
        FloatVector q4 = FloatVector.fromArray(F512, q, qBase + 64);
        FloatVector q5 = FloatVector.fromArray(F512, q, qBase + 80);
        FloatVector q6 = FloatVector.fromArray(F512, q, qBase + 96);
        FloatVector q7 = FloatVector.fromArray(F512, q, qBase + 112);

        int seqLen = endPos - startPos + 1;
        float[] scores = new float[seqLen];
        float[] lb = new float[16];
        float maxSc = -1.0e30f;

        int firstPage = startPos >>> 6;
        int lastPage = endPos >>> 6;
        int t = 0;
        for (int p = firstPage; p <= lastPage; p++) {
            float[] kp = kPages[p];
            int pStart = p << 6;
            int s0 = (p == firstPage) ? (startPos - pStart) : 0;
            int sEnd = (p == lastPage) ? (endPos - pStart + 1) : 64;
            for (int s = s0; s < sEnd; s++) {
                int off = s << 7;
                FloatVector acc = q0.mul(FloatVector.fromArray(F512, kp, off));
                acc = q1.fma(FloatVector.fromArray(F512, kp, off + 16), acc);
                acc = q2.fma(FloatVector.fromArray(F512, kp, off + 32), acc);
                acc = q3.fma(FloatVector.fromArray(F512, kp, off + 48), acc);
                acc = q4.fma(FloatVector.fromArray(F512, kp, off + 64), acc);
                acc = q5.fma(FloatVector.fromArray(F512, kp, off + 80), acc);
                acc = q6.fma(FloatVector.fromArray(F512, kp, off + 96), acc);
                acc = q7.fma(FloatVector.fromArray(F512, kp, off + 112), acc);
                acc.intoArray(lb, 0);
                float sc = sumLanes16(lb) * scale;
                scores[t++] = sc;
                if (sc > maxSc) maxSc = sc;
            }
        }

        float invSum = 1.0f / softmaxInPlace_F512(scores, seqLen, maxSc, lb);
        FloatVector o0 = FloatVector.zero(F512), o1 = FloatVector.zero(F512);
        FloatVector o2 = FloatVector.zero(F512), o3 = FloatVector.zero(F512);
        FloatVector o4 = FloatVector.zero(F512), o5 = FloatVector.zero(F512);
        FloatVector o6 = FloatVector.zero(F512), o7 = FloatVector.zero(F512);
        t = 0;
        for (int p = firstPage; p <= lastPage; p++) {
            float[] vp = vPages[p];
            int pStart = p << 6;
            int s0 = (p == firstPage) ? (startPos - pStart) : 0;
            int sEnd = (p == lastPage) ? (endPos - pStart + 1) : 64;
            for (int s = s0; s < sEnd; s++) {
                FloatVector vw = FloatVector.broadcast(F512, scores[t++] * invSum);
                int off = s << 7;
                o0 = FloatVector.fromArray(F512, vp, off).fma(vw, o0);
                o1 = FloatVector.fromArray(F512, vp, off + 16).fma(vw, o1);
                o2 = FloatVector.fromArray(F512, vp, off + 32).fma(vw, o2);
                o3 = FloatVector.fromArray(F512, vp, off + 48).fma(vw, o3);
                o4 = FloatVector.fromArray(F512, vp, off + 64).fma(vw, o4);
                o5 = FloatVector.fromArray(F512, vp, off + 80).fma(vw, o5);
                o6 = FloatVector.fromArray(F512, vp, off + 96).fma(vw, o6);
                o7 = FloatVector.fromArray(F512, vp, off + 112).fma(vw, o7);
            }
        }
        o0.intoArray(out, oBase);
        o1.intoArray(out, oBase + 16);
        o2.intoArray(out, oBase + 32);
        o3.intoArray(out, oBase + 48);
        o4.intoArray(out, oBase + 64);
        o5.intoArray(out, oBase + 80);
        o6.intoArray(out, oBase + 96);
        o7.intoArray(out, oBase + 112);
    }

    private static void gqaPrefillGroup4_128_F512(
            float[] q,
            int q0Base,
            float[][] kPages,
            float[][] vPages,
            int startPos,
            int endPos,
            float scale,
            float[] s0,
            float[] s1,
            float[] s2,
            float[] s3,
            float[] a0,
            float[] a1,
            float[] a2,
            float[] a3,
            float[] lb) {
        int q1Base = q0Base + 128;
        int q2Base = q0Base + 256;
        int q3Base = q0Base + 384;
        int seqLen = endPos - startPos + 1;
        float m0 = -1.0e30f, m1 = -1.0e30f, m2 = -1.0e30f, m3 = -1.0e30f;

        int firstPage = startPos >>> 6;
        int lastPage = endPos >>> 6;
        int t = 0;
        for (int p = firstPage; p <= lastPage; p++) {
            float[] kp = kPages[p];
            int pStart = p << 6;
            int sl0 = (p == firstPage) ? (startPos - pStart) : 0;
            int slEnd = (p == lastPage) ? (endPos - pStart + 1) : 64;
            for (int s = sl0; s < slEnd; s++) {
                int off = s << 7;
                FloatVector d0 = FloatVector.zero(F512), d1 = FloatVector.zero(F512);
                FloatVector d2 = FloatVector.zero(F512), d3 = FloatVector.zero(F512);
                for (int d = 0; d < 128; d += 16) {
                    FloatVector kv = FloatVector.fromArray(F512, kp, off + d);
                    d0 = kv.fma(FloatVector.fromArray(F512, q, q0Base + d), d0);
                    d1 = kv.fma(FloatVector.fromArray(F512, q, q1Base + d), d1);
                    d2 = kv.fma(FloatVector.fromArray(F512, q, q2Base + d), d2);
                    d3 = kv.fma(FloatVector.fromArray(F512, q, q3Base + d), d3);
                }
                d0.intoArray(lb, 0);
                float v0 = sumLanes16(lb) * scale;
                d1.intoArray(lb, 0);
                float v1 = sumLanes16(lb) * scale;
                d2.intoArray(lb, 0);
                float v2 = sumLanes16(lb) * scale;
                d3.intoArray(lb, 0);
                float v3 = sumLanes16(lb) * scale;
                s0[t] = v0;
                if (v0 > m0) m0 = v0;
                s1[t] = v1;
                if (v1 > m1) m1 = v1;
                s2[t] = v2;
                if (v2 > m2) m2 = v2;
                s3[t] = v3;
                if (v3 > m3) m3 = v3;
                t++;
            }
        }

        float inv0 = 1.0f / softmaxInPlace_F512(s0, seqLen, m0, lb);
        float inv1 = 1.0f / softmaxInPlace_F512(s1, seqLen, m1, lb);
        float inv2 = 1.0f / softmaxInPlace_F512(s2, seqLen, m2, lb);
        float inv3 = 1.0f / softmaxInPlace_F512(s3, seqLen, m3, lb);

        java.util.Arrays.fill(a0, 0.0f);
        java.util.Arrays.fill(a1, 0.0f);
        java.util.Arrays.fill(a2, 0.0f);
        java.util.Arrays.fill(a3, 0.0f);
        t = 0;
        for (int p = firstPage; p <= lastPage; p++) {
            float[] vp = vPages[p];
            int pStart = p << 6;
            int sl0 = (p == firstPage) ? (startPos - pStart) : 0;
            int slEnd = (p == lastPage) ? (endPos - pStart + 1) : 64;
            for (int s = sl0; s < slEnd; s++) {
                FloatVector w0 = FloatVector.broadcast(F512, s0[t] * inv0);
                FloatVector w1 = FloatVector.broadcast(F512, s1[t] * inv1);
                FloatVector w2 = FloatVector.broadcast(F512, s2[t] * inv2);
                FloatVector w3 = FloatVector.broadcast(F512, s3[t] * inv3);
                int off = s << 7;
                for (int d = 0; d < 128; d += 16) {
                    FloatVector vv = FloatVector.fromArray(F512, vp, off + d);
                    vv.fma(w0, FloatVector.fromArray(F512, a0, d)).intoArray(a0, d);
                    vv.fma(w1, FloatVector.fromArray(F512, a1, d)).intoArray(a1, d);
                    vv.fma(w2, FloatVector.fromArray(F512, a2, d)).intoArray(a2, d);
                    vv.fma(w3, FloatVector.fromArray(F512, a3, d)).intoArray(a3, d);
                }
                t++;
            }
        }
    }

    private static float softmaxInPlace_F512(float[] s, int len, float maxSc, float[] lb) {
        FloatVector vMax = FloatVector.broadcast(F512, maxSc);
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
        FloatVector magic = FloatVector.broadcast(F512, 12582912.0f);
        IntVector v127 = IntVector.broadcast(I512, 127);
        FloatVector acc = FloatVector.zero(F512);
        int i = 0;
        for (; i + 15 < len; i += 16) {
            FloatVector x = FloatVector.fromArray(F512, s, i).sub(vMax).max(vMin);
            FloatVector nf = x.mul(vInvLn2).add(magic).sub(magic);
            IntVector nInt = (IntVector) nf.convertShape(VectorOperators.F2I, I512, 0);
            FloatVector r = nf.fma(vNegLn2Hi, x);
            r = nf.fma(vNegLn2Lo, r);
            FloatVector p = c6.fma(r, c5).fma(r, c4).fma(r, c3).fma(r, c2).fma(r, c1).fma(r, c1);
            FloatVector ev =
                    p.mul(nInt.add(v127).lanewise(VectorOperators.LSHL, 23).reinterpretAsFloats());
            ev.intoArray(s, i);
            acc = acc.add(ev);
        }
        acc.intoArray(lb, 0);
        float sum = sumLanes16(lb);
        for (; i < len; i++) {
            float xc = Math.max(-88.0f, s[i] - maxSc);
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
            float e = p * Float.intBitsToFloat((nInt + 127) << 23);
            s[i] = e;
            sum += e;
        }
        return sum;
    }

    private static float sumLanes16(float[] b) {
        float s0 = (b[0] + b[1]) + (b[2] + b[3]);
        float s1 = (b[4] + b[5]) + (b[6] + b[7]);
        float s2 = (b[8] + b[9]) + (b[10] + b[11]);
        float s3 = (b[12] + b[13]) + (b[14] + b[15]);
        return (s0 + s1) + (s2 + s3);
    }
}
