package org.babblelang.runtime.tensor;

import java.util.concurrent.atomic.AtomicInteger;
import org.babblelang.runtime.jvm.SpinPool;
import org.babblelang.runtime.jvm.mmap.MappedRegion;

/**
 * Pure {@code java.base} reference and single-barrier {@link SpinPool}-parallel implementation of
 * {@code W.matmulIndexed(ids, x)} ({@code BIP090-I3}).
 *
 * <p>Contract:
 *
 * <ul>
 *   <li>{@code W}: rank-3 numeric tensor of shape {@code (E, M, K)}.
 *   <li>{@code ids}: {@code int} or {@code long} tensor of shape {@code (P)} or {@code (T, B)} with
 *       every entry {@code 0 <= eid < E} (else throws {@link TensorShapeException}).
 *   <li>{@code x}: tensor of the same {@link DType} as {@code W}:
 *       <ul>
 *         <li>1-D {@code ids: (P)} with {@code x: (K)} (broadcast across {@code P}) or {@code (K,
 *             P)} → output {@code (M, P)}.
 *         <li>2-D {@code ids: (T, B)} with {@code x: (K, B)} (broadcast across {@code T}) or {@code
 *             (K, T, B)} → output {@code (M, T, B)}.
 *       </ul>
 * </ul>
 */
public final class CpuIndexedMatmulKernels {
    private static final long PARALLEL_WORK_THRESHOLD = 131_072L;

    private CpuIndexedMatmulKernels() {}

    /** Validated shape and extracted expert IDs for {@code matmulIndexed}. */
    public record Plan(
            int e,
            int m,
            int k,
            boolean is1DIds,
            int dim0,
            int dim1,
            int totalSlots,
            boolean xBroadcast,
            int[] outShape,
            int[] expertIds) {}

    /**
     * Validates {@code W}, {@code ids}, and {@code x} shapes, dtypes, and expert ID bounds up front
     * so every backend (pure Java, native FFM, and Wasm) throws identical {@link
     * TensorShapeException}s before executing any kernel.
     */
    public static Plan validateAndExtract(Tensor w, Tensor ids, Tensor x) {
        if (w.dtype() == DType.BOOL) {
            throw new TensorShapeException("matmulIndexed requires a numeric tensor, got bool");
        }
        if (w.dtype() != x.dtype()) {
            throw new TensorShapeException(
                    "Tensor dtype mismatch in matmulIndexed: " + w.dtype() + " vs " + x.dtype());
        }
        if (w.rank() != 3) {
            throw new TensorShapeException(
                    "matmulIndexed requires rank-3 weights (E, M, K), got rank " + w.rank());
        }
        if (ids.dtype() != DType.INT && ids.dtype() != DType.LONG) {
            throw new TensorShapeException(
                    "matmulIndexed ids tensor must have dtype int or long, got " + ids.dtype());
        }
        int rIds = ids.rank();
        if (rIds != 1 && rIds != 2) {
            throw new TensorShapeException(
                    "matmulIndexed requires 1-D (P) or 2-D (T, B) ids tensor, got rank " + rIds);
        }
        int e = w.dim(0);
        int m = w.dim(1);
        int k = w.dim(2);
        int rx = x.rank();
        if (rx < 1 || x.dim(0) != k) {
            throw new TensorShapeException(
                    "matmulIndexed inner dimension mismatch: weights K="
                            + k
                            + " vs x shape "
                            + java.util.Arrays.toString(x.shapeInternal()));
        }

        boolean is1D = (rIds == 1);
        int dim0 = ids.dim(0);
        int dim1 = is1D ? 1 : ids.dim(1);
        int totalSlots = dim0 * dim1;
        boolean xBroadcast;
        int[] outShape;

        if (is1D) {
            if (rx == 1) {
                xBroadcast = true;
            } else if (rx == 2 && x.dim(1) == dim0) {
                xBroadcast = false;
            } else {
                throw new TensorShapeException(
                        "matmulIndexed with 1-D ids ("
                                + dim0
                                + ") requires x of shape ("
                                + k
                                + ") or ("
                                + k
                                + ", "
                                + dim0
                                + "), got "
                                + java.util.Arrays.toString(x.shapeInternal()));
            }
            outShape = new int[] {m, dim0};
        } else {
            if (rx == 2 && x.dim(1) == dim1) {
                xBroadcast = true;
            } else if (rx == 3 && x.dim(1) == dim0 && x.dim(2) == dim1) {
                xBroadcast = false;
            } else {
                throw new TensorShapeException(
                        "matmulIndexed with 2-D ids ("
                                + dim0
                                + ", "
                                + dim1
                                + ") requires x of shape ("
                                + k
                                + ", "
                                + dim1
                                + ") or ("
                                + k
                                + ", "
                                + dim0
                                + ", "
                                + dim1
                                + "), got "
                                + java.util.Arrays.toString(x.shapeInternal()));
            }
            outShape = new int[] {m, dim0, dim1};
        }

        int[] expertIds = new int[totalSlots];
        if (is1D) {
            for (int p = 0; p < dim0; p++) {
                long raw = readIntId1D(ids, p);
                if (raw < 0L || raw >= e) {
                    throw new TensorShapeException(
                            "matmulIndexed expert id out of bounds: "
                                    + raw
                                    + " not in [0, "
                                    + e
                                    + ")");
                }
                expertIds[p] = (int) raw;
            }
        } else {
            for (int t = 0; t < dim0; t++) {
                int base = t * dim1;
                for (int b = 0; b < dim1; b++) {
                    long raw = readIntId2D(ids, t, b);
                    if (raw < 0L || raw >= e) {
                        throw new TensorShapeException(
                                "matmulIndexed expert id out of bounds: "
                                        + raw
                                        + " not in [0, "
                                        + e
                                        + ")");
                    }
                    expertIds[base + b] = (int) raw;
                }
            }
        }
        return new Plan(e, m, k, is1D, dim0, dim1, totalSlots, xBroadcast, outShape, expertIds);
    }

    private static long readIntId1D(Tensor ids, int p) {
        long off = ids.offset() + (long) p * ids.stridesInternal()[0];
        return ids.storage().getLong(off);
    }

    private static long readIntId2D(Tensor ids, int t, int b) {
        long[] st = ids.stridesInternal();
        long off = ids.offset() + (long) t * st[0] + (long) b * st[1];
        return ids.storage().getLong(off);
    }

    public static Tensor matmulIndexed(Tensor w, Tensor ids, Tensor x, DType accumDType) {
        Plan plan = validateAndExtract(w, ids, x);
        int m = plan.m();
        int k = plan.k();
        int totalSlots = plan.totalSlots();
        DType dt = w.dtype();

        if (m == 0 || k == 0 || totalSlots == 0) {
            TensorStorage zeroStore = TensorStorage.allocateDense(dt, m * totalSlots);
            return new Tensor(
                    zeroStore,
                    0L,
                    plan.outShape(),
                    Tensor.contiguousStrides(plan.outShape()),
                    true,
                    false);
        }

        // Fast path 1: contiguous float32 mmap quantized/dense W with default float accumulation
        if (dt == DType.FLOAT && accumDType == null && w.storage().format().isMmap()) {
            long[] st = w.stridesInternal();
            if (st[0] == (long) m * k && st[1] == (long) k && st[2] == 1L) {
                return matmulIndexedMmapFloat(w, x, plan);
            }
        }

        // Fast path 2: contiguous dense float[] W with default float accumulation
        if (dt == DType.FLOAT
                && accumDType == null
                && w.isContiguous()
                && w.offset() == 0L
                && w.storage().isMutableDenseArray()) {
            return matmulIndexedDenseFloat(w, x, plan);
        }

        // General reference path (all dtypes, explicit accumDType, strided/transposed views)
        return matmulIndexedGeneral(w, x, plan, accumDType);
    }

    private static Tensor matmulIndexedMmapFloat(Tensor w, Tensor x, Plan plan) {
        int m = plan.m();
        int k = plan.k();
        int totalSlots = plan.totalSlots();
        int uniqueCols = plan.xBroadcast() ? (plan.is1DIds() ? 1 : plan.dim1()) : totalSlots;

        float[] xFlat = x.contiguous().storage().floatArray();
        float[] xCols = transposeToColMajor(xFlat, k, uniqueCols);
        StorageFormat fmt = w.storage().format();
        boolean needSubSums =
                (fmt == StorageFormat.Q4_K || fmt == StorageFormat.Q5_K) && (k % 256 == 0);
        float[][] colSubSums = null;
        if (needSubSums) {
            colSubSums = new float[uniqueCols][];
            for (int c = 0; c < uniqueCols; c++) {
                colSubSums[c] = QuantizationKernels.computeSubBlockSums(xCols, c * k, k);
            }
        }

        MappedRegion reg = w.storage().mapped();
        long baseByte = w.storage().mappedByteOffset();
        long wOff = w.offset();
        long expElems = (long) m * k;
        int[] eids = plan.expertIds();
        boolean xBroad = plan.xBroadcast();
        boolean is1D = plan.is1DIds();
        int dim1 = plan.dim1();
        float[] out = new float[m * totalSlots];
        final float[][] fSub = colSubSums;

        long work = (long) totalSlots * (long) m * (long) k;
        if (work >= PARALLEL_WORK_THRESHOLD) {
            int nt =
                    totalSlots <= 16
                            ? SpinPool.INSTANCE.decodeThreads()
                            : SpinPool.INSTANCE.prefillThreads();
            int tile = 32;
            int tilesPerSlot = (m + tile - 1) / tile;
            int totalTiles = totalSlots * tilesPerSlot;
            AtomicInteger next = new AtomicInteger(0);
            SpinPool.INSTANCE.run(
                    Math.min(totalTiles, nt),
                    (wid, active) -> {
                        for (; ; ) {
                            int ti = next.getAndIncrement();
                            if (ti >= totalTiles) break;
                            int slot = ti / tilesPerSlot;
                            int r0 = (ti % tilesPerSlot) * tile;
                            int r1 = Math.min(m, r0 + tile);
                            int eid = eids[slot];
                            int xCol = xBroad ? (is1D ? 0 : (slot % dim1)) : slot;
                            long expStart = wOff + (long) eid * expElems;
                            float[] sub = fSub != null ? fSub[xCol] : null;
                            int xOff = xCol * k;
                            for (int r = r0; r < r1; r++) {
                                out[r * totalSlots + slot] =
                                        QuantizationKernels.dotRowFloat(
                                                reg,
                                                baseByte,
                                                fmt,
                                                expStart + (long) r * k,
                                                xCols,
                                                xOff,
                                                k,
                                                sub);
                            }
                        }
                    });
        } else {
            for (int slot = 0; slot < totalSlots; slot++) {
                int eid = eids[slot];
                int xCol = xBroad ? (is1D ? 0 : (slot % dim1)) : slot;
                long expStart = wOff + (long) eid * expElems;
                float[] sub = fSub != null ? fSub[xCol] : null;
                int xOff = xCol * k;
                for (int r = 0; r < m; r++) {
                    out[r * totalSlots + slot] =
                            QuantizationKernels.dotRowFloat(
                                    reg,
                                    baseByte,
                                    fmt,
                                    expStart + (long) r * k,
                                    xCols,
                                    xOff,
                                    k,
                                    sub);
                }
            }
        }
        return Tensor.fromUnique(DType.FLOAT, out, plan.outShape());
    }

    private static Tensor matmulIndexedDenseFloat(Tensor w, Tensor x, Plan plan) {
        int m = plan.m();
        int k = plan.k();
        int totalSlots = plan.totalSlots();
        int uniqueCols = plan.xBroadcast() ? (plan.is1DIds() ? 1 : plan.dim1()) : totalSlots;

        float[] wArr = w.storage().floatArray();
        float[] xFlat = x.contiguous().storage().floatArray();
        float[] xCols = transposeToColMajor(xFlat, k, uniqueCols);
        int[] eids = plan.expertIds();
        boolean xBroad = plan.xBroadcast();
        boolean is1D = plan.is1DIds();
        int dim1 = plan.dim1();
        int expStride = m * k;
        float[] out = new float[m * totalSlots];

        long work = (long) totalSlots * (long) m * (long) k;
        if (work >= PARALLEL_WORK_THRESHOLD) {
            int nt =
                    totalSlots <= 16
                            ? SpinPool.INSTANCE.decodeThreads()
                            : SpinPool.INSTANCE.prefillThreads();
            int tile = 32;
            int tilesPerSlot = (m + tile - 1) / tile;
            int totalTiles = totalSlots * tilesPerSlot;
            AtomicInteger next = new AtomicInteger(0);
            SpinPool.INSTANCE.run(
                    Math.min(totalTiles, nt),
                    (wid, active) -> {
                        for (; ; ) {
                            int ti = next.getAndIncrement();
                            if (ti >= totalTiles) break;
                            int slot = ti / tilesPerSlot;
                            int r0 = (ti % tilesPerSlot) * tile;
                            int r1 = Math.min(m, r0 + tile);
                            int eid = eids[slot];
                            int xCol = xBroad ? (is1D ? 0 : (slot % dim1)) : slot;
                            int wExp = eid * expStride;
                            int xOff = xCol * k;
                            for (int r = r0; r < r1; r++) {
                                int wRow = wExp + r * k;
                                float sum = 0.0f;
                                for (int p = 0; p < k; p++) {
                                    sum += wArr[wRow + p] * xCols[xOff + p];
                                }
                                out[r * totalSlots + slot] = sum;
                            }
                        }
                    });
        } else {
            for (int slot = 0; slot < totalSlots; slot++) {
                int eid = eids[slot];
                int xCol = xBroad ? (is1D ? 0 : (slot % dim1)) : slot;
                int wExp = eid * expStride;
                int xOff = xCol * k;
                for (int r = 0; r < m; r++) {
                    int wRow = wExp + r * k;
                    float sum = 0.0f;
                    for (int p = 0; p < k; p++) {
                        sum += wArr[wRow + p] * xCols[xOff + p];
                    }
                    out[r * totalSlots + slot] = sum;
                }
            }
        }
        return Tensor.fromUnique(DType.FLOAT, out, plan.outShape());
    }

    private static Tensor matmulIndexedGeneral(Tensor w, Tensor x, Plan plan, DType accumDType) {
        int m = plan.m();
        int k = plan.k();
        int totalSlots = plan.totalSlots();
        DType dt = w.dtype();
        DType acc = accumDType != null ? accumDType : dt;
        TensorStorage outStore = TensorStorage.allocateDense(dt, m * totalSlots);

        long[] wSt = w.stridesInternal();
        long wOff = w.offset();
        TensorStorage wStore = w.storage();
        long[] xSt = x.stridesInternal();
        long xOff = x.offset();
        TensorStorage xStore = x.storage();

        int[] eids = plan.expertIds();
        boolean xBroad = plan.xBroadcast();
        boolean is1D = plan.is1DIds();
        int dim1 = plan.dim1();

        for (int slot = 0; slot < totalSlots; slot++) {
            int eid = eids[slot];
            long wExpBase = wOff + (long) eid * wSt[0];
            long xColBase;
            if (is1D) {
                xColBase = xBroad ? xOff : xOff + (long) slot * xSt[1];
            } else {
                int t = slot / dim1;
                int b = slot % dim1;
                xColBase =
                        xBroad
                                ? xOff + (long) b * xSt[1]
                                : xOff + (long) t * xSt[1] + (long) b * xSt[2];
            }
            long xKStride = xSt[0];
            for (int r = 0; r < m; r++) {
                long wRowBase = wExpBase + (long) r * wSt[1];
                int outIdx = r * totalSlots + slot;
                if (acc.isIntegral()) {
                    long sum = 0L;
                    for (int p = 0; p < k; p++) {
                        sum +=
                                wStore.getLong(wRowBase + (long) p * wSt[2])
                                        * xStore.getLong(xColBase + (long) p * xKStride);
                    }
                    outStore.setLong(outIdx, sum);
                } else if (acc == DType.FLOAT) {
                    float sum = 0.0f;
                    for (int p = 0; p < k; p++) {
                        sum +=
                                (float) wStore.getDouble(wRowBase + (long) p * wSt[2])
                                        * (float) xStore.getDouble(xColBase + (long) p * xKStride);
                    }
                    outStore.setDouble(outIdx, sum);
                } else {
                    double sum = 0.0;
                    for (int p = 0; p < k; p++) {
                        sum +=
                                wStore.getDouble(wRowBase + (long) p * wSt[2])
                                        * xStore.getDouble(xColBase + (long) p * xKStride);
                    }
                    outStore.setDouble(outIdx, sum);
                }
            }
        }
        return new Tensor(
                outStore,
                0L,
                plan.outShape(),
                Tensor.contiguousStrides(plan.outShape()),
                true,
                false);
    }

    private static float[] transposeToColMajor(float[] xFlat, int k, int cols) {
        if (cols == 1) {
            return xFlat;
        }
        float[] colMajor = new float[cols * k];
        for (int p = 0; p < k; p++) {
            int rowBase = p * cols;
            for (int c = 0; c < cols; c++) {
                colMajor[c * k + p] = xFlat[rowBase + c];
            }
        }
        return colMajor;
    }
}
