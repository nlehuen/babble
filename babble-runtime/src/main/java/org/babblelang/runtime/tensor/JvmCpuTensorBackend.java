package org.babblelang.runtime.tensor;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.runtime.jvm.BFloat16;
import org.babblelang.runtime.jvm.Float16;
import org.babblelang.runtime.jvm.SpinPool;
import org.babblelang.runtime.jvm.mmap.MappedRegion;

/**
 * Pure {@code java.base} CPU {@link TensorBackend} baseline ({@code BIP033-D11}, {@code
 * BIP076-D6}):
 *
 * <ul>
 *   <li>Parallel C2-vectorizable contiguous {@code float32} paths ({@link CpuFloatKernels}) + FBIP
 *       in-place buffer reuse when {@code reuseFirstUnique && !isView && contiguous &&
 *       isMutableDenseArray()}.
 *   <li>Cache-tiled 64×64×64 {@code ikj} batched {@code matmul} and {@code matmulAccum}.
 *   <li>Fused on-the-fly dequantizing GEMV/GEMM over {@link MappedRegion} quantized weights with
 *       deterministic parallel row-block fan-out via {@link SpinPool}.
 *   <li>Exact {@code einsum}, reductions, {@code topk}, {@code gather}, {@code where}, and {@code
 *       sliceUpdate}.
 * </ul>
 */
public final class JvmCpuTensorBackend implements TensorBackend {
    public static final JvmCpuTensorBackend INSTANCE = new JvmCpuTensorBackend();

    private static final int TILE = 64;
    private static final long PARALLEL_WORK_THRESHOLD = 131_072L;

    private JvmCpuTensorBackend() {}

    // ---------------------------------------------------------------- elementwise binary

    @Override
    public Tensor elementwiseBinary(BinaryOp op, Tensor a, Tensor b, boolean reuseFirstUnique) {
        if (a.dtype() != b.dtype()) {
            throw new TensorShapeException(
                    "Tensor dtype mismatch: "
                            + a.dtype().babbleName()
                            + " vs "
                            + b.dtype().babbleName());
        }
        int[] outShape = broadcastOutputShape(a.shapeInternal(), b.shapeInternal());
        boolean isCmp = isComparison(op);
        DType outDType = isCmp ? DType.BOOL : a.dtype();
        long totalLong = Tensor.elementCount(outShape);
        if (totalLong > Integer.MAX_VALUE) {
            throw new TensorShapeException("Tensor too large for dense allocation: " + totalLong);
        }
        int total = (int) totalLong;
        boolean canReuse =
                !isCmp
                        && reuseFirstUnique
                        && a.canReuseInPlace()
                        && Arrays.equals(a.shapeInternal(), outShape);
        TensorStorage outStore =
                canReuse ? a.storage() : TensorStorage.allocateDense(outDType, total);

        if (!isCmp && CpuFloatKernels.tryBinaryBroadcast2DFloat(op, a, b, outStore, outShape)) {
            return new Tensor(
                    outStore, 0L, outShape, Tensor.contiguousStrides(outShape), true, false);
        }

        Tensor ba = a.broadcastToInternal(outShape);
        Tensor bb = b.broadcastToInternal(outShape);

        if (ba.isContiguous()
                && bb.isContiguous()
                && ba.storage().isMutableDenseArray()
                && bb.storage().isMutableDenseArray()
                && ba.offset() == 0L
                && bb.offset() == 0L) {
            runContiguousBinary(op, ba.dtype(), ba.storage(), bb.storage(), outStore, total);
        } else {
            long[] idxA = new long[outShape.length];
            long[] stridesA = ba.stridesInternal();
            long[] stridesB = bb.stridesInternal();
            long offA = ba.offset();
            long offB = bb.offset();
            for (int flat = 0; flat < total; flat++) {
                long ia = offA;
                long ib = offB;
                for (int d = 0; d < outShape.length; d++) {
                    ia += idxA[d] * stridesA[d];
                    ib += idxA[d] * stridesB[d];
                }
                applyBinaryAt(op, ba.dtype(), ba.storage(), ia, bb.storage(), ib, outStore, flat);
                incrementCoords(idxA, outShape);
            }
        }
        return new Tensor(outStore, 0L, outShape, Tensor.contiguousStrides(outShape), true, false);
    }

    @Override
    public Tensor elementwiseBinaryScalar(
            BinaryOp op, Tensor a, double scalar, boolean scalarOnLeft, boolean reuseFirstUnique) {
        int[] outShape = a.shapeInternal().clone();
        boolean isCmp = isComparison(op);
        DType outDType = isCmp ? DType.BOOL : a.dtype();
        int total = (int) Tensor.elementCount(outShape);
        boolean canReuse = !isCmp && reuseFirstUnique && a.canReuseInPlace();
        TensorStorage outStore =
                canReuse ? a.storage() : TensorStorage.allocateDense(outDType, total);
        boolean fastContig =
                a.isContiguous() && a.storage().isMutableDenseArray() && a.offset() == 0L;
        if (fastContig && !isCmp && a.dtype() == DType.FLOAT) {
            float[] fa = a.storage().floatArray();
            float[] fo = outStore.floatArray();
            float s = (float) scalar;
            if (CpuFloatKernels.runContiguousFloatBinaryScalar(
                    op, fa, fo, s, scalarOnLeft, total)) {
                return new Tensor(
                        outStore, 0L, outShape, Tensor.contiguousStrides(outShape), true, false);
            }
        }
        long[] coords = new long[outShape.length];
        long[] stridesA = a.stridesInternal();
        long offA = a.offset();
        for (int flat = 0; flat < total; flat++) {
            long ia = fastContig ? flat : flatOffset(coords, stridesA, offA);
            if (isCmp) {
                double av = a.storage().getDouble(ia);
                double l = scalarOnLeft ? scalar : av;
                double r = scalarOnLeft ? av : scalar;
                outStore.setBool(flat, evalCmp(op, l, r));
            } else if (a.dtype().isIntegral()) {
                long av = a.storage().getLong(ia);
                long sv = (long) scalar;
                long l = scalarOnLeft ? sv : av;
                long r = scalarOnLeft ? av : sv;
                outStore.setLong(flat, evalIntegralBinary(op, l, r));
            } else {
                double av = a.storage().getDouble(ia);
                double l = scalarOnLeft ? scalar : av;
                double r = scalarOnLeft ? av : scalar;
                outStore.setDouble(flat, evalFloatBinary(op, a.dtype(), l, r));
            }
            if (!fastContig) {
                incrementCoords(coords, outShape);
            }
        }
        return new Tensor(outStore, 0L, outShape, Tensor.contiguousStrides(outShape), true, false);
    }

    private static void runContiguousBinary(
            BinaryOp op,
            DType dtype,
            TensorStorage sa,
            TensorStorage sb,
            TensorStorage out,
            int n) {
        if (!isComparison(op) && dtype == DType.FLOAT) {
            if (CpuFloatKernels.runContiguousBinaryFloat(
                    op, sa.floatArray(), sb.floatArray(), out.floatArray(), n)) {
                return;
            }
        } else if (!isComparison(op) && dtype == DType.DOUBLE) {
            double[] da = sa.doubleArray();
            double[] db = sb.doubleArray();
            double[] doArr = out.doubleArray();
            switch (op) {
                case ADD -> {
                    for (int i = 0; i < n; i++) doArr[i] = da[i] + db[i];
                    return;
                }
                case SUB -> {
                    for (int i = 0; i < n; i++) doArr[i] = da[i] - db[i];
                    return;
                }
                case MUL -> {
                    for (int i = 0; i < n; i++) doArr[i] = da[i] * db[i];
                    return;
                }
                case DIV -> {
                    for (int i = 0; i < n; i++) doArr[i] = da[i] / db[i];
                    return;
                }
                default -> {}
            }
        }
        for (int i = 0; i < n; i++) {
            applyBinaryAt(op, dtype, sa, i, sb, i, out, i);
        }
    }

    private static void applyBinaryAt(
            BinaryOp op,
            DType dtype,
            TensorStorage sa,
            long ia,
            TensorStorage sb,
            long ib,
            TensorStorage out,
            int flat) {
        if (isComparison(op)) {
            if (dtype.isIntegral()) {
                out.setBool(flat, evalCmpLong(op, sa.getLong(ia), sb.getLong(ib)));
            } else if (dtype == DType.BOOL) {
                boolean a = sa.getBool(ia);
                boolean b = sb.getBool(ib);
                out.setBool(flat, op == BinaryOp.EQ ? a == b : a != b);
            } else {
                out.setBool(flat, evalCmp(op, sa.getDouble(ia), sb.getDouble(ib)));
            }
            return;
        }
        if (dtype.isIntegral()) {
            out.setLong(flat, evalIntegralBinary(op, sa.getLong(ia), sb.getLong(ib)));
        } else {
            out.setDouble(flat, evalFloatBinary(op, dtype, sa.getDouble(ia), sb.getDouble(ib)));
        }
    }

    private static boolean isComparison(BinaryOp op) {
        return switch (op) {
            case EQ, NE, LT, LE, GT, GE -> true;
            default -> false;
        };
    }

    private static boolean evalCmp(BinaryOp op, double a, double b) {
        return switch (op) {
            case EQ -> a == b;
            case NE -> a != b;
            case LT -> a < b;
            case LE -> a <= b;
            case GT -> a > b;
            case GE -> a >= b;
            default -> false;
        };
    }

    private static boolean evalCmpLong(BinaryOp op, long a, long b) {
        return switch (op) {
            case EQ -> a == b;
            case NE -> a != b;
            case LT -> a < b;
            case LE -> a <= b;
            case GT -> a > b;
            case GE -> a >= b;
            default -> false;
        };
    }

    private static long evalIntegralBinary(BinaryOp op, long a, long b) {
        return switch (op) {
            case ADD -> a + b;
            case SUB -> a - b;
            case MUL -> a * b;
            case DIV -> a / b;
            case MAX -> Math.max(a, b);
            case MIN -> Math.min(a, b);
            case POW -> (long) Math.pow((double) a, (double) b);
            default -> throw new IllegalStateException("Unsupported integral op: " + op);
        };
    }

    private static double evalFloatBinary(BinaryOp op, DType dtype, double a, double b) {
        if (dtype == DType.FLOAT || dtype == DType.FLOAT16 || dtype == DType.BFLOAT16) {
            float fa = (float) a;
            float fb = (float) b;
            float r =
                    switch (op) {
                        case ADD -> fa + fb;
                        case SUB -> fa - fb;
                        case MUL -> fa * fb;
                        case DIV -> fa / fb;
                        case MAX -> Math.max(fa, fb);
                        case MIN -> Math.min(fa, fb);
                        case POW -> (float) Math.pow(fa, fb);
                        default -> throw new IllegalStateException("Unsupported op: " + op);
                    };
            return dtype == DType.FLOAT16
                    ? Float16.toFloat(Float16.fromFloatBits(r))
                    : dtype == DType.BFLOAT16 ? BFloat16.toFloat(BFloat16.fromFloatBits(r)) : r;
        }
        return switch (op) {
            case ADD -> a + b;
            case SUB -> a - b;
            case MUL -> a * b;
            case DIV -> a / b;
            case MAX -> Math.max(a, b);
            case MIN -> Math.min(a, b);
            case POW -> Math.pow(a, b);
            default -> throw new IllegalStateException("Unsupported op: " + op);
        };
    }

    // ---------------------------------------------------------------- unary ufuncs, clamp, cast

    @Override
    public Tensor elementwiseUnary(UnaryOp op, Tensor x, boolean reuseFirstUnique) {
        int[] shape = x.shapeInternal().clone();
        int total = (int) Tensor.elementCount(shape);
        boolean canReuse = reuseFirstUnique && x.canReuseInPlace();
        TensorStorage outStore =
                canReuse ? x.storage() : TensorStorage.allocateDense(x.dtype(), total);
        boolean fast = x.isContiguous() && x.storage().isMutableDenseArray() && x.offset() == 0L;
        if (fast && x.dtype() == DType.FLOAT) {
            CpuFloatKernels.runContiguousFloatUnary(
                    op, x.storage().floatArray(), outStore.floatArray(), total);
            return new Tensor(outStore, 0L, shape, Tensor.contiguousStrides(shape), true, false);
        }
        long[] coords = new long[shape.length];
        long[] strides = x.stridesInternal();
        long off = x.offset();
        boolean isFloat = x.dtype() == DType.FLOAT;
        for (int flat = 0; flat < total; flat++) {
            long ix = fast ? flat : flatOffset(coords, strides, off);
            if (isFloat) {
                float v = x.storage().getFloat(ix);
                outStore.setFloat(flat, CpuFloatKernels.evalFloatUnary(op, v));
            } else if (x.dtype().isIntegral() && (op == UnaryOp.NEG || op == UnaryOp.ABS)) {
                long v = x.storage().getLong(ix);
                outStore.setLong(flat, op == UnaryOp.NEG ? -v : Math.abs(v));
            } else {
                double v = x.storage().getDouble(ix);
                outStore.setDouble(flat, evalUnaryDouble(op, v));
            }
            if (!fast) {
                incrementCoords(coords, shape);
            }
        }
        return new Tensor(outStore, 0L, shape, Tensor.contiguousStrides(shape), true, false);
    }

    @Override
    public Tensor evalFusedFloat(
            String[] ops,
            int[] leftRefs,
            int[] rightRefs,
            int[] thirdRefs,
            boolean[] isUnary,
            float[][] inArrs,
            float[] scalarInputs,
            boolean[] isScalarInput,
            TensorStorage outStore,
            Tensor reusedTarget,
            int[] shape,
            int len) {
        return CpuFloatKernels.evalFusedFloat(
                ops,
                leftRefs,
                rightRefs,
                thirdRefs,
                isUnary,
                inArrs,
                scalarInputs,
                isScalarInput,
                outStore,
                reusedTarget,
                shape,
                len);
    }

    private static double evalUnaryDouble(UnaryOp op, double v) {
        return switch (op) {
            case NEG -> -v;
            case EXP -> Math.exp(v);
            case LOG -> Math.log(v);
            case SQRT -> Math.sqrt(v);
            case RSQRT -> 1.0 / Math.sqrt(v);
            case ABS -> Math.abs(v);
            case SIN -> Math.sin(v);
            case COS -> Math.cos(v);
            case TANH -> Math.tanh(v);
            case SIGMOID -> 1.0 / (1.0 + Math.exp(-v));
            case SILU -> v / (1.0 + Math.exp(-v));
            case GELU -> {
                // Standard tanh-approximation GeLU used by Gemma / GPT / PyTorch
                // approximate='tanh'.
                double inner = 0.7978845608028654 * (v + 0.044715 * v * v * v);
                yield 0.5 * v * (1.0 + Math.tanh(inner));
            }
        };
    }

    @Override
    public Tensor clamp(Tensor x, double lo, double hi, boolean reuseFirstUnique) {
        int[] shape = x.shapeInternal().clone();
        int total = (int) Tensor.elementCount(shape);
        boolean canReuse = reuseFirstUnique && x.canReuseInPlace();
        TensorStorage outStore =
                canReuse ? x.storage() : TensorStorage.allocateDense(x.dtype(), total);
        boolean fast = x.isContiguous() && x.storage().isMutableDenseArray() && x.offset() == 0L;
        long[] coords = new long[shape.length];
        long[] strides = x.stridesInternal();
        long off = x.offset();
        for (int flat = 0; flat < total; flat++) {
            long ix = fast ? flat : flatOffset(coords, strides, off);
            double v = x.storage().getDouble(ix);
            double clamped = v < lo ? lo : (v > hi ? hi : v);
            outStore.setDouble(flat, clamped);
            if (!fast) incrementCoords(coords, shape);
        }
        return new Tensor(outStore, 0L, shape, Tensor.contiguousStrides(shape), true, false);
    }

    @Override
    public Tensor cast(Tensor x, DType target) {
        if (x.dtype() == target && x.storage().isMutableDenseArray()) {
            return x;
        }
        int[] shape = x.shapeInternal().clone();
        int total = (int) Tensor.elementCount(shape);
        TensorStorage outStore = TensorStorage.allocateDense(target, total);
        long[] coords = new long[shape.length];
        long[] strides = x.stridesInternal();
        long off = x.offset();
        boolean fast = x.isContiguous() && off == 0L;
        for (int flat = 0; flat < total; flat++) {
            long ix = fast ? flat : flatOffset(coords, strides, off);
            if (target == DType.BOOL) {
                outStore.setBool(flat, x.storage().getBool(ix));
            } else if (target.isIntegral() && x.dtype().isIntegral()) {
                outStore.setLong(flat, x.storage().getLong(ix));
            } else {
                outStore.setDouble(flat, x.storage().getDouble(ix));
            }
            if (!fast) incrementCoords(coords, shape);
        }
        return new Tensor(outStore, 0L, shape, Tensor.contiguousStrides(shape), true, false);
    }

    // ---------------------------------------------------------------- reductions & topk

    @Override
    public Tensor reduce(ReduceOp op, Tensor x, int[] axes, boolean keepDims) {
        int[] inShape = x.shapeInternal();
        int rank = inShape.length;
        boolean[] reduced = new boolean[rank];
        if (axes == null || axes.length == 0) {
            Arrays.fill(reduced, true);
        } else {
            for (int ax : axes) {
                int a = Tensor.normalizeAxis(ax, rank);
                reduced[a] = true;
            }
        }
        List<Integer> outDims = new ArrayList<>();
        long reduceCount = 1L;
        for (int i = 0; i < rank; i++) {
            if (reduced[i]) {
                reduceCount *= inShape[i];
                if (keepDims) outDims.add(1);
            } else {
                outDims.add(inShape[i]);
            }
        }
        if (reduceCount == 0L
                && (op == ReduceOp.MAX || op == ReduceOp.MIN || op == ReduceOp.ARGMAX)) {
            throw new TensorShapeException("Cannot compute " + op + " over empty axis");
        }
        int[] outShape = outDims.stream().mapToInt(Integer::intValue).toArray();
        DType outDType = op == ReduceOp.ARGMAX ? DType.INT : x.dtype();
        int outTotal = (int) Tensor.elementCount(outShape);
        TensorStorage outStore = TensorStorage.allocateDense(outDType, outTotal);

        // Fast contiguous float[] full-reduction path (avoids per-element coordinate arrays &
        // storage dispatch in hot LLM RMSNorm / softmax / greedy argmax).
        if (outTotal == 1
                && x.dtype() == DType.FLOAT
                && x.isContiguous()
                && x.storage().isMutableDenseArray()
                && x.offset() == 0L
                && reduceCount == Tensor.elementCount(inShape)) {
            int n = (int) reduceCount;
            float[] fa = x.storage().floatArray();
            if (op == ReduceOp.ARGMAX) {
                outStore.setLong(0, CpuFloatKernels.argmaxContiguousFloat(fa, n));
            } else {
                double res = reduceContiguousFloat(op, fa, n);
                outStore.setDouble(0, res);
            }
            return new Tensor(
                    outStore, 0L, outShape, Tensor.contiguousStrides(outShape), true, false);
        }

        // Fast contiguous 2-D float[] column reduction (axis == 0, SUM or MEAN) for batched
        // RMSNorm (`(xMat * xMat).mean(0, true)` in BIP075-D12).
        if (rank == 2
                && reduced[0]
                && !reduced[1]
                && (op == ReduceOp.SUM || op == ReduceOp.MEAN)
                && x.dtype() == DType.FLOAT
                && x.isContiguous()
                && x.storage().isMutableDenseArray()
                && x.offset() == 0L) {
            int rows = inShape[0];
            int cols = inShape[1];
            CpuFloatKernels.reduceAxis0Float(
                    op, x.storage().floatArray(), outStore.floatArray(), rows, cols);
            return new Tensor(
                    outStore, 0L, outShape, Tensor.contiguousStrides(outShape), true, false);
        }

        // Fast contiguous 3-D float[] axis-1 reduction (SUM or MEAN), e.g. MoE (M, K, B).sum(1).
        if (rank == 3
                && !reduced[0]
                && reduced[1]
                && !reduced[2]
                && (op == ReduceOp.SUM || op == ReduceOp.MEAN)
                && x.dtype() == DType.FLOAT
                && x.isContiguous()
                && x.storage().isMutableDenseArray()
                && x.offset() == 0L) {
            CpuFloatKernels.reduceAxis1Of3DFloat(
                    op,
                    x.storage().floatArray(),
                    outStore.floatArray(),
                    inShape[0],
                    inShape[1],
                    inShape[2]);
            return new Tensor(
                    outStore, 0L, outShape, Tensor.contiguousStrides(outShape), true, false);
        }

        if (op == ReduceOp.ARGMAX) {
            int targetAxis =
                    axes == null || axes.length == 0 ? -1 : Tensor.normalizeAxis(axes[0], rank);
            double[] bestVal = new double[outTotal];
            Arrays.fill(bestVal, Double.NEGATIVE_INFINITY);
            boolean[] seen = new boolean[outTotal];
            long[] coords = new long[rank];
            long[] outStrides = Tensor.contiguousStrides(outShape);
            long totalIn = Tensor.elementCount(inShape);
            for (long flat = 0; flat < totalIn; flat++) {
                double v =
                        x.storage().getDouble(flatOffset(coords, x.stridesInternal(), x.offset()));
                int outIdx = mapReducedIndex(coords, reduced, keepDims, outStrides);
                int candIdx = targetAxis < 0 ? (int) flat : (int) coords[targetAxis];
                if (!seen[outIdx] || v > bestVal[outIdx]) {
                    bestVal[outIdx] = v;
                    outStore.setLong(outIdx, candIdx);
                    seen[outIdx] = true;
                }
                incrementCoords(coords, inShape);
            }
            return new Tensor(
                    outStore, 0L, outShape, Tensor.contiguousStrides(outShape), true, false);
        }

        double[] acc = new double[outTotal];
        if (op == ReduceOp.PROD) Arrays.fill(acc, 1.0);
        else if (op == ReduceOp.MAX) Arrays.fill(acc, Double.NEGATIVE_INFINITY);
        else if (op == ReduceOp.MIN) Arrays.fill(acc, Double.POSITIVE_INFINITY);
        boolean[] seen = new boolean[outTotal];

        long[] coords = new long[rank];
        long[] outStrides = Tensor.contiguousStrides(outShape);
        long totalIn = Tensor.elementCount(inShape);
        for (long flat = 0; flat < totalIn; flat++) {
            double v = x.storage().getDouble(flatOffset(coords, x.stridesInternal(), x.offset()));
            int outIdx = mapReducedIndex(coords, reduced, keepDims, outStrides);
            switch (op) {
                case SUM, MEAN -> acc[outIdx] += v;
                case PROD -> acc[outIdx] *= v;
                case MAX -> acc[outIdx] = !seen[outIdx] ? v : Math.max(acc[outIdx], v);
                case MIN -> acc[outIdx] = !seen[outIdx] ? v : Math.min(acc[outIdx], v);
                default -> {}
            }
            seen[outIdx] = true;
            incrementCoords(coords, inShape);
        }
        if (op == ReduceOp.MEAN && reduceCount > 0L) {
            for (int i = 0; i < outTotal; i++) {
                acc[i] /= reduceCount;
            }
        }
        for (int i = 0; i < outTotal; i++) {
            outStore.setDouble(i, acc[i]);
        }
        return new Tensor(outStore, 0L, outShape, Tensor.contiguousStrides(outShape), true, false);
    }

    private static double reduceContiguousFloat(ReduceOp op, float[] fa, int n) {
        return switch (op) {
            case SUM, MEAN -> {
                double s = 0.0;
                for (int i = 0; i < n; i++) s += fa[i];
                yield op == ReduceOp.MEAN && n > 0 ? s / n : s;
            }
            case PROD -> {
                double p = 1.0;
                for (int i = 0; i < n; i++) p *= fa[i];
                yield p;
            }
            case MAX -> {
                double m = fa[0];
                for (int i = 1; i < n; i++) {
                    if (fa[i] > m || Double.isNaN(fa[i])) m = fa[i];
                }
                yield m;
            }
            case MIN -> {
                double m = fa[0];
                for (int i = 1; i < n; i++) {
                    if (fa[i] < m || Double.isNaN(fa[i])) m = fa[i];
                }
                yield m;
            }
            default -> throw new IllegalStateException("Unexpected reduce op: " + op);
        };
    }

    private static int mapReducedIndex(
            long[] coords, boolean[] reduced, boolean keepDims, long[] outStrides) {
        int outPos = 0;
        long idx = 0L;
        for (int i = 0; i < coords.length; i++) {
            if (reduced[i]) {
                if (keepDims) {
                    outPos++;
                }
            } else {
                idx += coords[i] * outStrides[outPos++];
            }
        }
        return (int) idx;
    }

    @Override
    public Tensor[] topk(Tensor x, int axis, int k) {
        int[] inShape = x.shapeInternal();
        int rank = inShape.length;
        int ax = Tensor.normalizeAxis(axis, rank);
        int axisLen = inShape[ax];
        if (k < 0 || k > axisLen) {
            throw new TensorShapeException(
                    "topk k=" + k + " out of bounds for axis " + ax + " of size " + axisLen);
        }
        int[] outShape = inShape.clone();
        outShape[ax] = k;
        int outTotal = (int) Tensor.elementCount(outShape);
        TensorStorage valStore = TensorStorage.allocateDense(x.dtype(), outTotal);
        TensorStorage idxStore = TensorStorage.allocateDense(DType.INT, outTotal);

        int[] outerShape = new int[rank - 1];
        for (int i = 0, j = 0; i < rank; i++) {
            if (i != ax) outerShape[j++] = inShape[i];
        }
        long outerTotal = Tensor.elementCount(outerShape);
        long[] outerCoords = new long[outerShape.length];
        long[] inCoords = new long[rank];
        long[] outStrides = Tensor.contiguousStrides(outShape);
        boolean fastFloat1D =
                rank == 1
                        && x.dtype() == DType.FLOAT
                        && x.isContiguous()
                        && x.storage().isMutableDenseArray()
                        && x.offset() == 0L;
        float[] fastArr = fastFloat1D ? x.storage().floatArray() : null;
        double[] heapVal = new double[k];
        int[] heapIdx = new int[k];

        for (long o = 0; o < outerTotal; o++) {
            for (int i = 0, j = 0; i < rank; i++) {
                inCoords[i] = i == ax ? 0L : outerCoords[j++];
            }
            int sz = 0;
            if (k > 0) {
                for (int t = 0; t < axisLen; t++) {
                    double v;
                    if (fastFloat1D) {
                        v = fastArr[t];
                    } else {
                        inCoords[ax] = t;
                        v =
                                x.storage()
                                        .getDouble(
                                                flatOffset(
                                                        inCoords, x.stridesInternal(), x.offset()));
                    }
                    if (sz < k) {
                        int p = sz++;
                        while (p > 0) {
                            int par = (p - 1) >>> 1;
                            if (!topkIsWorse(v, t, heapVal[par], heapIdx[par])) {
                                break;
                            }
                            heapVal[p] = heapVal[par];
                            heapIdx[p] = heapIdx[par];
                            p = par;
                        }
                        heapVal[p] = v;
                        heapIdx[p] = t;
                    } else if (topkIsWorse(heapVal[0], heapIdx[0], v, t)) {
                        int p = 0;
                        while (true) {
                            int left = (p << 1) + 1;
                            if (left >= k) break;
                            int right = left + 1;
                            int worst =
                                    (right < k
                                                    && topkIsWorse(
                                                            heapVal[right],
                                                            heapIdx[right],
                                                            heapVal[left],
                                                            heapIdx[left]))
                                            ? right
                                            : left;
                            if (!topkIsWorse(heapVal[worst], heapIdx[worst], v, t)) {
                                break;
                            }
                            heapVal[p] = heapVal[worst];
                            heapIdx[p] = heapIdx[worst];
                            p = worst;
                        }
                        heapVal[p] = v;
                        heapIdx[p] = t;
                    }
                }
                // Extract min-heap root repeatedly into positions k-1 .. 0 -> sorted descending by
                // value, ascending by index (exact tie-breaking match with Arrays.sort).
                for (int end = k - 1; end >= 0; end--) {
                    double bestV = heapVal[0];
                    int bestI = heapIdx[0];
                    inCoords[ax] = end;
                    int outFlat = fastFloat1D ? end : (int) flatOffset(inCoords, outStrides, 0L);
                    valStore.setDouble(outFlat, bestV);
                    idxStore.setLong(outFlat, bestI);
                    if (end > 0) {
                        double lv = heapVal[end];
                        int li = heapIdx[end];
                        int p = 0;
                        while (true) {
                            int left = (p << 1) + 1;
                            if (left >= end) break;
                            int right = left + 1;
                            int worst =
                                    (right < end
                                                    && topkIsWorse(
                                                            heapVal[right],
                                                            heapIdx[right],
                                                            heapVal[left],
                                                            heapIdx[left]))
                                            ? right
                                            : left;
                            if (!topkIsWorse(heapVal[worst], heapIdx[worst], lv, li)) {
                                break;
                            }
                            heapVal[p] = heapVal[worst];
                            heapIdx[p] = heapIdx[worst];
                            p = worst;
                        }
                        heapVal[p] = lv;
                        heapIdx[p] = li;
                    }
                }
            }
            incrementCoords(outerCoords, outerShape);
        }
        long[] os = Tensor.contiguousStrides(outShape);
        return new Tensor[] {
            new Tensor(valStore, 0L, outShape, os, true, false),
            new Tensor(idxStore, 0L, outShape, os, true, false)
        };
    }

    /** True iff candidate (vA, iA) ranks strictly below (vB, iB) in descending-value order. */
    private static boolean topkIsWorse(double vA, int iA, double vB, int iB) {
        int cmp = Double.compare(vA, vB);
        return cmp < 0 || (cmp == 0 && iA > iB);
    }

    // ---------------------------------------------------------------- matmul & quantized GEMV/GEMM

    private static void validateMatmulOperands(Tensor a, Tensor b) {
        if (a.dtype() != b.dtype()) {
            throw new TensorShapeException(
                    "matmul dtype mismatch: "
                            + a.dtype().babbleName()
                            + " vs "
                            + b.dtype().babbleName());
        }
        int[] sa = a.shapeInternal();
        int[] sb = b.shapeInternal();
        if (sa.length == 0 || sb.length == 0) {
            throw new TensorShapeException("matmul requires rank >= 1 operands");
        }
        if (sa.length == 1 && sb.length == 1) {
            if (sa[0] != sb[0]) {
                throw new TensorShapeException(
                        "matmul 1-D dimension mismatch: " + sa[0] + " vs " + sb[0]);
            }
            return;
        }
        boolean squeezeM = sa.length == 1;
        boolean squeezeN = sb.length == 1;
        int k = sa[sa.length - 1];
        int kB = squeezeN ? sb[0] : sb[sb.length - 2];
        if (k != kB) {
            throw new TensorShapeException(
                    "matmul inner dimension mismatch: "
                            + Arrays.toString(sa)
                            + " x "
                            + Arrays.toString(sb));
        }
        int[] batchA = squeezeM ? new int[0] : Arrays.copyOf(sa, sa.length - 2);
        int[] batchB = squeezeN ? new int[0] : Arrays.copyOf(sb, sb.length - 2);
        broadcastOutputShape(batchA, batchB);
    }

    @Override
    public Tensor[] matmulMulti(Tensor[] weights, Tensor x, DType accumDType) {
        return matmulMulti(weights, x, null, accumDType);
    }

    @Override
    public Tensor[] matmulMulti(Tensor[] weights, Tensor x, Tensor[] biases, DType accumDType) {
        if (weights == null || weights.length == 0) {
            return new Tensor[0];
        }
        if (weights.length == 1) {
            Tensor mm = matmul(weights[0], x, accumDType);
            if (biases != null && biases[0] != null) {
                mm = elementwiseBinary(BinaryOp.ADD, mm, biases[0], true);
            }
            return new Tensor[] {mm};
        }
        // Validate all shapes and dtypes strictly left-to-right before parallel dispatch.
        for (Tensor w : weights) {
            validateMatmulOperands(w, x);
        }
        if (x.dtype() == DType.FLOAT
                && (accumDType == null || accumDType == DType.FLOAT)
                && (x.rank() == 1 || x.rank() == 2)) {
            Tensor[] fast = CpuFloatKernels.tryQuantizedMatmulMulti(weights, x, biases);
            if (fast != null) {
                return fast;
            }
        }
        Tensor[] outs = new Tensor[weights.length];
        for (int i = 0; i < weights.length; i++) {
            Tensor mm = matmul(weights[i], x, accumDType);
            if (biases != null && biases[i] != null) {
                mm = elementwiseBinary(BinaryOp.ADD, mm, biases[i], true);
            }
            outs[i] = mm;
        }
        return outs;
    }

    @Override
    public Tensor matmul(Tensor a, Tensor b, DType accumDType) {
        if (a.dtype() != b.dtype()) {
            throw new TensorShapeException(
                    "matmul dtype mismatch: "
                            + a.dtype().babbleName()
                            + " vs "
                            + b.dtype().babbleName());
        }
        int[] sa = a.shapeInternal();
        int[] sb = b.shapeInternal();
        if (sa.length == 0 || sb.length == 0) {
            throw new TensorShapeException("matmul requires rank >= 1 operands");
        }
        // 1-D x 1-D -> 0-D dot product
        if (sa.length == 1 && sb.length == 1) {
            if (sa[0] != sb[0]) {
                throw new TensorShapeException(
                        "matmul 1-D dimension mismatch: " + sa[0] + " vs " + sb[0]);
            }
            double sum = 0.0;
            for (int k = 0; k < sa[0]; k++) {
                sum +=
                        a.storage().getDouble(a.offset() + k * a.stridesInternal()[0])
                                * b.storage().getDouble(b.offset() + k * b.stridesInternal()[0]);
            }
            TensorStorage out = TensorStorage.allocateDense(a.dtype(), 1);
            out.setDouble(0, sum);
            return new Tensor(out, 0L, new int[0], new long[0], true, false);
        }

        boolean squeezeM = sa.length == 1;
        boolean squeezeN = sb.length == 1;
        Tensor a2 = squeezeM ? a.unsqueeze(0) : a;
        Tensor b2 = squeezeN ? b.unsqueeze(1) : b;
        int[] sA = a2.shapeInternal();
        int[] sB = b2.shapeInternal();
        int m = sA[sA.length - 2];
        int k = sA[sA.length - 1];
        int kB = sB[sB.length - 2];
        int n = sB[sB.length - 1];
        if (k != kB) {
            throw new TensorShapeException(
                    "matmul inner dimension mismatch: "
                            + Arrays.toString(sa)
                            + " x "
                            + Arrays.toString(sb));
        }

        int[] batchA = Arrays.copyOf(sA, sA.length - 2);
        int[] batchB = Arrays.copyOf(sB, sB.length - 2);
        int[] batchOut = broadcastOutputShape(batchA, batchB);
        int[] fullOutShape = new int[batchOut.length + 2];
        System.arraycopy(batchOut, 0, fullOutShape, 0, batchOut.length);
        fullOutShape[batchOut.length] = m;
        fullOutShape[batchOut.length + 1] = n;

        int batchTotal = (int) Tensor.elementCount(batchOut);
        int outTotal = (int) Tensor.elementCount(fullOutShape);
        DType outDType = a.dtype();
        TensorStorage outStore = TensorStorage.allocateDense(outDType, outTotal);

        // Fast path: quantized / mmap weight matrix B transposed as [N, K] (contiguous rows of K)
        // accessed via b2 = w.transpose(0, 1) -> strides[last-2] == 1, strides[last-1] == K,
        // or symmetric left-operand quantized weight matrix A [M, K] -> strides[0] == K, strides[1]
        // == 1 (BIP075-D3).
        if (b2.storage().format().isMmap()
                && sB.length == 2
                && b2.stridesInternal()[0] == 1L
                && b2.stridesInternal()[1] == (long) k) {
            matmulFusedQuantizedTransposed(a2, b2, batchOut, batchTotal, m, k, n, outStore);
        } else if (a2.storage().format().isMmap()
                && sA.length == 2
                && a2.stridesInternal()[0] == (long) k
                && a2.stridesInternal()[1] == 1L) {
            matmulFusedQuantizedLeft(a2, b2, batchOut, batchTotal, m, k, n, outStore);
        } else if (outDType == DType.FLOAT
                && (accumDType == null || accumDType == DType.FLOAT)
                && a2.storage().format().isMmap()
                && sA.length == 2
                && a2.stridesInternal()[0] == 1L
                && a2.stridesInternal()[1] == (long) m) {
            TensorScatterKernels.matmulQuantizedLeftTransposed(
                    a2, b2, batchOut, batchTotal, m, k, n, outStore);
        } else if (outDType == DType.FLOAT
                && (accumDType == null || accumDType == DType.FLOAT)
                && b2.storage().format().isMmap()
                && sB.length == 2
                && b2.stridesInternal()[0] == (long) n
                && b2.stridesInternal()[1] == 1L) {
            TensorScatterKernels.matmulQuantizedRightUntransposed(
                    a2, b2, batchOut, batchTotal, m, k, n, outStore);
        } else if (outDType == DType.FLOAT
                && (accumDType == null || accumDType == DType.FLOAT)
                && a2.storage().isMutableDenseArray()
                && b2.storage().isMutableDenseArray()) {
            matmulFloatTiled(a2, b2, batchOut, batchTotal, m, k, n, outStore.floatArray());
        } else {
            matmulGeneric(a2, b2, batchOut, batchTotal, m, k, n, outDType, accumDType, outStore);
        }

        Tensor res =
                new Tensor(
                        outStore,
                        0L,
                        fullOutShape,
                        Tensor.contiguousStrides(fullOutShape),
                        true,
                        false);
        if (squeezeM) res = res.squeeze(res.rank() - 2);
        if (squeezeN) res = res.squeeze(res.rank() - 1);
        return res;
    }

    private static void matmulFusedQuantizedTransposed(
            Tensor a2,
            Tensor b2,
            int[] batchOut,
            int batchTotal,
            int m,
            int k,
            int n,
            TensorStorage outStore) {
        MappedRegion region = b2.storage().mapped();
        long baseByte = b2.storage().mappedByteOffset();
        StorageFormat fmt = b2.storage().format();
        long bElemOffset = b2.offset();

        Tensor aContig = a2.contiguous();
        int[] sA = aContig.shapeInternal();
        int[] batchA = Arrays.copyOf(sA, sA.length - 2);
        long[] aBatchStrides = broadcastBatchStrides(batchA, batchOut, (long) m * k);

        // Convert activation slices to contiguous float[] once for tight inner dotRowFloat.
        float[] aFloat;
        if (aContig.dtype() == DType.FLOAT && aContig.storage().isMutableDenseArray()) {
            aFloat = aContig.storage().floatArray();
        } else {
            int aLen = (int) Tensor.elementCount(sA);
            aFloat = new float[aLen];
            for (int i = 0; i < aLen; i++) {
                aFloat[i] = aContig.storage().getFloat(i);
            }
        }

        long[] bCoords = new long[batchOut.length];
        boolean needSubSums =
                (fmt == StorageFormat.Q4_K || fmt == StorageFormat.Q5_K) && (k % 256 == 0);
        float[] outFloat =
                outStore.dtype() == DType.FLOAT && outStore.isMutableDenseArray()
                        ? outStore.floatArray()
                        : null;
        for (int bi = 0; bi < batchTotal; bi++) {
            int aBatchOff = (int) flatOffset(bCoords, aBatchStrides, 0L);
            int outBatchOff = bi * m * n;
            float[][] rowSubSums = null;
            if (needSubSums) {
                rowSubSums = new float[m][];
                for (int row = 0; row < m; row++) {
                    rowSubSums[row] =
                            QuantizationKernels.computeSubBlockSums(aFloat, aBatchOff + row * k, k);
                }
            }
            long work = (long) m * (long) n * (long) k;
            if (work >= PARALLEL_WORK_THRESHOLD && n >= 64) {
                final int fAOff = aBatchOff;
                final int fOutOff = outBatchOff;
                final float[][] fSubSums = rowSubSums;
                int nt =
                        m == 1
                                ? SpinPool.INSTANCE.decodeThreads()
                                : SpinPool.INSTANCE.prefillThreads();
                SpinPool.INSTANCE.run(
                        Math.min(n, nt),
                        (wid, active) -> {
                            int c0 = (wid * n) / active;
                            int c1 = ((wid + 1) * n) / active;
                            for (int col = c0; col < c1; col++) {
                                long wRowStart = bElemOffset + (long) col * k;
                                for (int row = 0; row < m; row++) {
                                    float dot =
                                            QuantizationKernels.dotRowFloat(
                                                    region,
                                                    baseByte,
                                                    fmt,
                                                    wRowStart,
                                                    aFloat,
                                                    fAOff + row * k,
                                                    k,
                                                    fSubSums != null ? fSubSums[row] : null);
                                    int outIdx = fOutOff + row * n + col;
                                    if (outFloat != null) {
                                        outFloat[outIdx] = dot;
                                    } else {
                                        outStore.setFloat(outIdx, dot);
                                    }
                                }
                            }
                        });
            } else {
                for (int col = 0; col < n; col++) {
                    long wRowStart = bElemOffset + (long) col * k;
                    for (int row = 0; row < m; row++) {
                        float dot =
                                QuantizationKernels.dotRowFloat(
                                        region,
                                        baseByte,
                                        fmt,
                                        wRowStart,
                                        aFloat,
                                        aBatchOff + row * k,
                                        k,
                                        rowSubSums != null ? rowSubSums[row] : null);
                        int outIdx = outBatchOff + row * n + col;
                        if (outFloat != null) {
                            outFloat[outIdx] = dot;
                        } else {
                            outStore.setFloat(outIdx, dot);
                        }
                    }
                }
            }
            incrementCoords(bCoords, batchOut);
        }
    }

    private static void matmulFusedQuantizedLeft(
            Tensor a2,
            Tensor b2,
            int[] batchOut,
            int batchTotal,
            int m,
            int k,
            int n,
            TensorStorage outStore) {
        MappedRegion region = a2.storage().mapped();
        long baseByte = a2.storage().mappedByteOffset();
        StorageFormat fmt = a2.storage().format();
        long aElemOffset = a2.offset();

        Tensor bContig = b2.contiguous();
        int[] sB = bContig.shapeInternal();
        int[] batchB = Arrays.copyOf(sB, sB.length - 2);
        long[] bBatchStrides = broadcastBatchStrides(batchB, batchOut, (long) k * n);

        float[] bFloat;
        if (bContig.dtype() == DType.FLOAT && bContig.storage().isMutableDenseArray()) {
            bFloat = bContig.storage().floatArray();
        } else {
            int bLen = (int) Tensor.elementCount(sB);
            bFloat = new float[bLen];
            for (int i = 0; i < bLen; i++) {
                bFloat[i] = bContig.storage().getFloat(i);
            }
        }

        long[] bCoords = new long[batchOut.length];
        float[] bColBuf = n > 1 ? new float[n * k] : null;
        boolean needSubSums =
                (fmt == StorageFormat.Q4_K || fmt == StorageFormat.Q5_K) && (k % 256 == 0);
        float[] outFloat =
                outStore.dtype() == DType.FLOAT && outStore.isMutableDenseArray()
                        ? outStore.floatArray()
                        : null;
        for (int bi = 0; bi < batchTotal; bi++) {
            int bBatchOff = (int) flatOffset(bCoords, bBatchStrides, 0L);
            int outBatchOff = bi * m * n;
            float[] rhs;
            int rhsBase;
            if (n == 1) {
                rhs = bFloat;
                rhsBase = bBatchOff;
            } else {
                for (int col = 0; col < n; col++) {
                    int dst = col * k;
                    for (int p = 0; p < k; p++) {
                        bColBuf[dst + p] = bFloat[bBatchOff + p * n + col];
                    }
                }
                rhs = bColBuf;
                rhsBase = 0;
            }
            float[][] colSubSums = null;
            if (needSubSums) {
                colSubSums = new float[n][];
                for (int col = 0; col < n; col++) {
                    colSubSums[col] =
                            QuantizationKernels.computeSubBlockSums(rhs, rhsBase + col * k, k);
                }
            }
            long work = (long) m * (long) n * (long) k;
            if (work >= PARALLEL_WORK_THRESHOLD && m >= 64) {
                final float[] fRhs = rhs;
                final int fRhsBase = rhsBase;
                final int fOutOff = outBatchOff;
                final float[][] fSubSums = colSubSums;
                int nt =
                        n == 1
                                ? SpinPool.INSTANCE.decodeThreads()
                                : SpinPool.INSTANCE.prefillThreads();
                SpinPool.INSTANCE.run(
                        Math.min(m, nt),
                        (wid, active) -> {
                            int r0 = (wid * m) / active;
                            int r1 = ((wid + 1) * m) / active;
                            for (int row = r0; row < r1; row++) {
                                long wRowStart = aElemOffset + (long) row * k;
                                for (int col = 0; col < n; col++) {
                                    float dot =
                                            QuantizationKernels.dotRowFloat(
                                                    region,
                                                    baseByte,
                                                    fmt,
                                                    wRowStart,
                                                    fRhs,
                                                    fRhsBase + col * k,
                                                    k,
                                                    fSubSums != null ? fSubSums[col] : null);
                                    int outIdx = fOutOff + row * n + col;
                                    if (outFloat != null) {
                                        outFloat[outIdx] = dot;
                                    } else {
                                        outStore.setFloat(outIdx, dot);
                                    }
                                }
                            }
                        });
            } else {
                for (int row = 0; row < m; row++) {
                    long wRowStart = aElemOffset + (long) row * k;
                    for (int col = 0; col < n; col++) {
                        float dot =
                                QuantizationKernels.dotRowFloat(
                                        region,
                                        baseByte,
                                        fmt,
                                        wRowStart,
                                        rhs,
                                        rhsBase + col * k,
                                        k,
                                        colSubSums != null ? colSubSums[col] : null);
                        int outIdx = outBatchOff + row * n + col;
                        if (outFloat != null) {
                            outFloat[outIdx] = dot;
                        } else {
                            outStore.setFloat(outIdx, dot);
                        }
                    }
                }
            }
            incrementCoords(bCoords, batchOut);
        }
    }

    private static void matmulFloatTiled(
            Tensor a2,
            Tensor b2,
            int[] batchOut,
            int batchTotal,
            int m,
            int k,
            int n,
            float[] out) {
        Tensor ac = a2.contiguous();
        Tensor bc = b2.contiguous();
        float[] af = ac.storage().floatArray();
        float[] bf = bc.storage().floatArray();
        if (batchTotal == 1 && m > 0 && m <= 8 && k > 0 && k <= 8 && n > 0) {
            CpuFloatKernels.matmulFloatTinyMK(af, bf, out, m, k, n);
            return;
        }
        int[] batchA = Arrays.copyOf(ac.shapeInternal(), ac.shapeInternal().length - 2);
        int[] batchB = Arrays.copyOf(bc.shapeInternal(), bc.shapeInternal().length - 2);
        long[] aBatchStrides = broadcastBatchStrides(batchA, batchOut, (long) m * k);
        long[] bBatchStrides = broadcastBatchStrides(batchB, batchOut, (long) k * n);

        long[] bCoords = new long[batchOut.length];
        for (int bi = 0; bi < batchTotal; bi++) {
            int aOff = (int) flatOffset(bCoords, aBatchStrides, 0L);
            int bOff = (int) flatOffset(bCoords, bBatchStrides, 0L);
            int cOff = bi * m * n;
            // Cache-tiled ikj loop order for C2 auto-vectorization.
            for (int ii = 0; ii < m; ii += TILE) {
                int iEnd = Math.min(ii + TILE, m);
                for (int kk = 0; kk < k; kk += TILE) {
                    int kEnd = Math.min(kk + TILE, k);
                    for (int jj = 0; jj < n; jj += TILE) {
                        int jEnd = Math.min(jj + TILE, n);
                        for (int i = ii; i < iEnd; i++) {
                            int aRow = aOff + i * k;
                            int cRow = cOff + i * n;
                            for (int p = kk; p < kEnd; p++) {
                                float aVal = af[aRow + p];
                                int bRow = bOff + p * n;
                                for (int j = jj; j < jEnd; j++) {
                                    out[cRow + j] += aVal * bf[bRow + j];
                                }
                            }
                        }
                    }
                }
            }
            incrementCoords(bCoords, batchOut);
        }
    }

    private static void matmulGeneric(
            Tensor a2,
            Tensor b2,
            int[] batchOut,
            int batchTotal,
            int m,
            int k,
            int n,
            DType outDType,
            DType accumDType,
            TensorStorage outStore) {
        int[] sA = a2.shapeInternal();
        int[] sB = b2.shapeInternal();
        int batchRankA = sA.length - 2;
        int batchRankB = sB.length - 2;
        long[] stA = a2.stridesInternal();
        long[] stB = b2.stridesInternal();
        long sAm = stA[sA.length - 2];
        long sAk = stA[sA.length - 1];
        long sBk = stB[sB.length - 2];
        long sBn = stB[sB.length - 1];
        boolean useFloat32Accum =
                accumDType == DType.FLOAT
                        || (accumDType == null
                                && (outDType == DType.FLOAT
                                        || outDType == DType.FLOAT16
                                        || outDType == DType.BFLOAT16));

        long[] bCoords = new long[batchOut.length];
        for (int bi = 0; bi < batchTotal; bi++) {
            long baseA = a2.offset();
            for (int d = 0; d < batchRankA; d++) {
                int outD = batchOut.length - batchRankA + d;
                long c = sA[d] == 1 ? 0L : bCoords[outD];
                baseA += c * stA[d];
            }
            long baseB = b2.offset();
            for (int d = 0; d < batchRankB; d++) {
                int outD = batchOut.length - batchRankB + d;
                long c = sB[d] == 1 ? 0L : bCoords[outD];
                baseB += c * stB[d];
            }
            int outBase = bi * m * n;
            for (int i = 0; i < m; i++) {
                for (int j = 0; j < n; j++) {
                    if (outDType.isIntegral() && (accumDType == null || accumDType.isIntegral())) {
                        long acc = 0L;
                        for (int p = 0; p < k; p++) {
                            acc +=
                                    a2.storage().getLong(baseA + i * sAm + p * sAk)
                                            * b2.storage().getLong(baseB + p * sBk + j * sBn);
                        }
                        outStore.setLong(outBase + i * n + j, acc);
                    } else if (useFloat32Accum) {
                        float acc = 0.0f;
                        for (int p = 0; p < k; p++) {
                            acc +=
                                    a2.storage().getFloat(baseA + i * sAm + p * sAk)
                                            * b2.storage().getFloat(baseB + p * sBk + j * sBn);
                        }
                        outStore.setFloat(outBase + i * n + j, acc);
                    } else {
                        double acc = 0.0;
                        for (int p = 0; p < k; p++) {
                            acc +=
                                    a2.storage().getDouble(baseA + i * sAm + p * sAk)
                                            * b2.storage().getDouble(baseB + p * sBk + j * sBn);
                        }
                        outStore.setDouble(outBase + i * n + j, acc);
                    }
                }
            }
            incrementCoords(bCoords, batchOut);
        }
    }

    // ---------------------------------------------------------------- einsum

    @Override
    public Tensor einsum(String spec, Tensor... inputs) {
        if (inputs == null || inputs.length == 0) {
            throw new TensorShapeException("einsum requires at least one input tensor");
        }
        DType dtype = inputs[0].dtype();
        for (Tensor t : inputs) {
            if (t.dtype() != dtype) {
                throw new TensorShapeException("einsum dtype mismatch");
            }
        }
        String clean = spec.replace(" ", "");
        int arrow = clean.indexOf("->");
        String lhs = arrow >= 0 ? clean.substring(0, arrow) : clean;
        String rhs = arrow >= 0 ? clean.substring(arrow + 2) : null;
        String[] terms = lhs.split(",", -1);
        if (terms.length != inputs.length) {
            throw new TensorShapeException(
                    "einsum input count mismatch: spec has "
                            + terms.length
                            + ", got "
                            + inputs.length);
        }

        // Expand optional "..." ellipsis into synthetic unique letters (char codes '\u0100'+).
        int ellRank = 0;
        for (int i = 0; i < terms.length; i++) {
            if (terms[i].contains("...")) {
                int r = inputs[i].rank() - (terms[i].length() - 3);
                if (r < 0) {
                    throw new TensorShapeException("einsum term exceeds tensor rank: " + terms[i]);
                }
                ellRank = Math.max(ellRank, r);
            }
        }
        StringBuilder ellLetters = new StringBuilder(ellRank);
        for (int i = 0; i < ellRank; i++) {
            ellLetters.append((char) (0x0100 + i));
        }
        String ellStr = ellLetters.toString();
        String[] expTerms = new String[terms.length];
        for (int i = 0; i < terms.length; i++) {
            int dot = terms[i].indexOf("...");
            if (dot >= 0) {
                int r = inputs[i].rank() - (terms[i].length() - 3);
                String localEll = ellStr.substring(ellRank - r);
                expTerms[i] = terms[i].substring(0, dot) + localEll + terms[i].substring(dot + 3);
            } else {
                expTerms[i] = terms[i];
            }
            if (expTerms[i].length() != inputs[i].rank()) {
                throw new TensorShapeException(
                        "einsum term rank mismatch for input "
                                + i
                                + ": expected "
                                + expTerms[i].length()
                                + ", got "
                                + inputs[i].rank());
            }
        }

        Map<Character, Integer> dimSizes = new LinkedHashMap<>();
        Map<Character, Integer> counts = new HashMap<>();
        for (int i = 0; i < expTerms.length; i++) {
            int[] sh = inputs[i].shapeInternal();
            for (int j = 0; j < expTerms[i].length(); j++) {
                char c = expTerms[i].charAt(j);
                counts.merge(c, 1, Integer::sum);
                Integer prev = dimSizes.putIfAbsent(c, sh[j]);
                if (prev != null && prev != sh[j]) {
                    throw new TensorShapeException(
                            "einsum dimension mismatch on subscript '"
                                    + c
                                    + "': "
                                    + prev
                                    + " vs "
                                    + sh[j]);
                }
            }
        }

        String expRhs;
        if (rhs != null) {
            expRhs = rhs.replace("...", ellStr);
        } else {
            StringBuilder auto = new StringBuilder();
            for (char c : dimSizes.keySet()) {
                if (counts.getOrDefault(c, 0) == 1) {
                    auto.append(c);
                }
            }
            expRhs = auto.toString();
        }

        int[] outShape = new int[expRhs.length()];
        List<Character> allChars = new ArrayList<>();
        for (int i = 0; i < expRhs.length(); i++) {
            char c = expRhs.charAt(i);
            Integer sz = dimSizes.get(c);
            if (sz == null) {
                throw new TensorShapeException("Unknown einsum output subscript: " + c);
            }
            outShape[i] = sz;
            // Only the gradient of a diagonal repeats an output subscript
            if (!allChars.contains(c)) {
                allChars.add(c);
            }
        }
        for (char c : dimSizes.keySet()) {
            if (!allChars.contains(c)) {
                allChars.add(c);
            }
        }
        int numAll = allChars.size();
        Map<Character, Integer> charPos = new HashMap<>();
        int[] allDims = new int[numAll];
        for (int i = 0; i < numAll; i++) {
            char c = allChars.get(i);
            charPos.put(c, i);
            allDims[i] = dimSizes.get(c);
        }
        int[][] inputAxisToAll = new int[inputs.length][];
        for (int i = 0; i < inputs.length; i++) {
            inputAxisToAll[i] = new int[expTerms[i].length()];
            for (int j = 0; j < expTerms[i].length(); j++) {
                inputAxisToAll[i][j] = charPos.get(expTerms[i].charAt(j));
            }
        }

        int[] outAxisToAll = expRhs.chars().map(c -> charPos.get((char) c)).toArray();

        int outTotal = (int) Tensor.elementCount(outShape);
        double[] outAcc = new double[outTotal];
        long[] outStrides = Tensor.contiguousStrides(outShape);
        long totalIter = Tensor.elementCount(allDims);
        long[] allCoords = new long[numAll];
        for (long step = 0; step < totalIter; step++) {
            double prod = 1.0;
            for (int t = 0; t < inputs.length; t++) {
                Tensor in = inputs[t];
                long off = in.offset();
                long[] st = in.stridesInternal();
                int[] map = inputAxisToAll[t];
                for (int j = 0; j < map.length; j++) {
                    off += allCoords[map[j]] * st[j];
                }
                prod *= in.storage().getDouble(off);
            }
            long outIdx = 0L;
            for (int d = 0; d < outAxisToAll.length; d++) {
                outIdx += allCoords[outAxisToAll[d]] * outStrides[d];
            }
            outAcc[(int) outIdx] += prod;
            incrementCoords(allCoords, allDims);
        }
        TensorStorage outStore = TensorStorage.allocateDense(dtype, outTotal);
        for (int i = 0; i < outTotal; i++) {
            outStore.setDouble(i, outAcc[i]);
        }
        return new Tensor(outStore, 0L, outShape, outStrides, true, false);
    }

    // ---------------------------------------------------------------- gather, where, sliceUpdate

    @Override
    public Tensor gather(Tensor table, int axis, Tensor indices) {
        if (!indices.dtype().isIntegral()) {
            throw new TensorShapeException(
                    "gather indices must be integral, got " + indices.dtype().babbleName());
        }
        int[] tShape = table.shapeInternal();
        int[] iShape = indices.shapeInternal();
        int ax = Tensor.normalizeAxis(axis, tShape.length);
        int axisDim = tShape[ax];

        int[] outShape = new int[tShape.length - 1 + iShape.length];
        System.arraycopy(tShape, 0, outShape, 0, ax);
        System.arraycopy(iShape, 0, outShape, ax, iShape.length);
        System.arraycopy(tShape, ax + 1, outShape, ax + iShape.length, tShape.length - ax - 1);

        int outTotal = (int) Tensor.elementCount(outShape);
        TensorStorage outStore = TensorStorage.allocateDense(table.dtype(), outTotal);

        // Fast row gather on axis 0 for 2-D embedding tables (including quantized mmap tables!).
        if (ax == 0
                && tShape.length == 2
                && table.storage().format().isMmap()
                && table.isContiguous()) {
            int rowDim = tShape[1];
            int idxTotal = (int) Tensor.elementCount(iShape);
            long[] iCoords = new long[iShape.length];
            float[] rowBuf = new float[rowDim];
            for (int k = 0; k < idxTotal; k++) {
                long idxVal =
                        indices.storage()
                                .getLong(
                                        flatOffset(
                                                iCoords,
                                                indices.stridesInternal(),
                                                indices.offset()));
                if (idxVal < 0 || idxVal >= axisDim) {
                    throw new IndexOutOfBoundsException(
                            "gather index " + idxVal + " out of bounds for size " + axisDim);
                }
                QuantizationKernels.dequantizeRow(
                        table.storage().mapped(),
                        table.storage().mappedByteOffset(),
                        table.storage().format(),
                        table.offset() + idxVal * rowDim,
                        rowDim,
                        rowBuf,
                        0);
                int baseOut = k * rowDim;
                for (int c = 0; c < rowDim; c++) {
                    outStore.setFloat(baseOut + c, rowBuf[c]);
                }
                incrementCoords(iCoords, iShape);
            }
            return new Tensor(
                    outStore, 0L, outShape, Tensor.contiguousStrides(outShape), true, false);
        }

        long[] outCoords = new long[outShape.length];
        long[] idxCoords = new long[iShape.length];
        long[] tblCoords = new long[tShape.length];
        for (int flat = 0; flat < outTotal; flat++) {
            System.arraycopy(outCoords, ax, idxCoords, 0, iShape.length);
            long idxVal =
                    indices.storage()
                            .getLong(
                                    flatOffset(
                                            idxCoords,
                                            indices.stridesInternal(),
                                            indices.offset()));
            if (idxVal < 0 || idxVal >= axisDim) {
                throw new IndexOutOfBoundsException(
                        "gather index " + idxVal + " out of bounds for size " + axisDim);
            }
            System.arraycopy(outCoords, 0, tblCoords, 0, ax);
            tblCoords[ax] = idxVal;
            System.arraycopy(
                    outCoords, ax + iShape.length, tblCoords, ax + 1, tShape.length - ax - 1);
            long tblOff = flatOffset(tblCoords, table.stridesInternal(), table.offset());
            outStore.setBoxed(flat, table.storage().getBoxed(tblOff));
            incrementCoords(outCoords, outShape);
        }
        return new Tensor(outStore, 0L, outShape, Tensor.contiguousStrides(outShape), true, false);
    }

    @Override
    public Tensor where(Tensor cond, Tensor x, Tensor y) {
        if (cond.dtype() != DType.BOOL) {
            throw new TensorShapeException(
                    "where condition must have dtype bool, got " + cond.dtype().babbleName());
        }
        if (x.dtype() != y.dtype()) {
            throw new TensorShapeException(
                    "where branch dtype mismatch: "
                            + x.dtype().babbleName()
                            + " vs "
                            + y.dtype().babbleName());
        }
        int[] outShape =
                broadcastOutputShape(
                        broadcastOutputShape(cond.shapeInternal(), x.shapeInternal()),
                        y.shapeInternal());
        Tensor bc = cond.broadcastToInternal(outShape);
        Tensor bx = x.broadcastToInternal(outShape);
        Tensor by = y.broadcastToInternal(outShape);
        int outTotal = (int) Tensor.elementCount(outShape);
        TensorStorage outStore = TensorStorage.allocateDense(x.dtype(), outTotal);
        long[] coords = new long[outShape.length];
        for (int flat = 0; flat < outTotal; flat++) {
            boolean c = bc.storage().getBool(flatOffset(coords, bc.stridesInternal(), bc.offset()));
            if (c) {
                outStore.setBoxed(
                        flat,
                        bx.storage()
                                .getBoxed(flatOffset(coords, bx.stridesInternal(), bx.offset())));
            } else {
                outStore.setBoxed(
                        flat,
                        by.storage()
                                .getBoxed(flatOffset(coords, by.stridesInternal(), by.offset())));
            }
            incrementCoords(coords, outShape);
        }
        return new Tensor(outStore, 0L, outShape, Tensor.contiguousStrides(outShape), true, false);
    }

    @Override
    public Tensor sliceUpdate(
            Tensor target, int axis, int start, Tensor value, boolean reuseFirstUnique) {
        if (target.dtype() != value.dtype()) {
            throw new TensorShapeException(
                    "sliceUpdate dtype mismatch: "
                            + target.dtype().babbleName()
                            + " vs "
                            + value.dtype().babbleName());
        }
        int[] tShape = target.shapeInternal();
        int[] vShape = value.shapeInternal();
        if (tShape.length != vShape.length) {
            throw new TensorShapeException(
                    "sliceUpdate rank mismatch: " + tShape.length + " vs " + vShape.length);
        }
        int ax = Tensor.normalizeAxis(axis, tShape.length);
        for (int i = 0; i < tShape.length; i++) {
            if (i != ax && tShape[i] != vShape[i]) {
                throw new TensorShapeException(
                        "sliceUpdate shape mismatch on axis "
                                + i
                                + ": "
                                + tShape[i]
                                + " vs "
                                + vShape[i]);
            }
        }
        if (start < 0 || start + vShape[ax] > tShape[ax]) {
            throw new IndexOutOfBoundsException(
                    "sliceUpdate range ["
                            + start
                            + ", +"
                            + vShape[ax]
                            + ") out of bounds for axis "
                            + ax
                            + " of size "
                            + tShape[ax]);
        }
        Tensor outTensor =
                (reuseFirstUnique && target.canReuseInPlace()) ? target : target.copyContiguous();
        TensorStorage outStore = outTensor.storage();
        long[] outStrides = outTensor.stridesInternal();
        long[] vCoords = new long[vShape.length];
        long vTotal = Tensor.elementCount(vShape);
        for (long step = 0; step < vTotal; step++) {
            long dstOff = outTensor.offset();
            for (int d = 0; d < vShape.length; d++) {
                long c = d == ax ? vCoords[d] + start : vCoords[d];
                dstOff += c * outStrides[d];
            }
            long srcOff = flatOffset(vCoords, value.stridesInternal(), value.offset());
            outStore.setBoxed((int) dstOff, value.storage().getBoxed(srcOff));
            incrementCoords(vCoords, vShape);
        }
        return outTensor;
    }

    // ---------------------------------------------------------------- coordinate helpers

    static int[] broadcastOutputShape(int[] a, int[] b) {
        int rank = Math.max(a.length, b.length);
        int[] out = new int[rank];
        for (int i = 0; i < rank; i++) {
            int da = i < rank - a.length ? 1 : a[i - (rank - a.length)];
            int db = i < rank - b.length ? 1 : b[i - (rank - b.length)];
            if (da != db && da != 1 && db != 1) {
                throw new TensorShapeException(
                        "Cannot broadcast shapes "
                                + Arrays.toString(a)
                                + " and "
                                + Arrays.toString(b));
            }
            out[i] = Math.max(da, db);
        }
        return out;
    }

    static long[] broadcastBatchStrides(int[] batchShape, int[] outBatch, long matSize) {
        long[] strides = new long[outBatch.length];
        long cur = matSize;
        for (int i = batchShape.length - 1; i >= 0; i--) {
            int outIdx = outBatch.length - batchShape.length + i;
            strides[outIdx] = batchShape[i] == 1 ? 0L : cur;
            cur *= batchShape[i];
        }
        return strides;
    }

    static long flatOffset(long[] coords, long[] strides, long baseOffset) {
        long idx = baseOffset;
        for (int i = 0; i < coords.length; i++) {
            idx += coords[i] * strides[i];
        }
        return idx;
    }

    static void incrementCoords(long[] coords, int[] shape) {
        for (int d = coords.length - 1; d >= 0; d--) {
            coords[d]++;
            if (coords[d] < shape[d]) {
                return;
            }
            coords[d] = 0L;
        }
    }
}
