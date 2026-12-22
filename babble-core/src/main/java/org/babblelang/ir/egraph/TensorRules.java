package org.babblelang.ir.egraph;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.runtime.jvm.BFloat16;
import org.babblelang.runtime.jvm.Float16;

/**
 * Declarative, strictly bit-exact tensor E-graph rewrite rules and cost model for {@code -O2}
 * {@code TensorOptPass} ({@code BIP076-D3}, {@code BIP076-P3}).
 *
 * <p>Zero AST or HIR dependencies: operates purely on {@link ENode} / {@link EGraphView} so rules
 * can be unit-tested independently in {@code TensorRulesTestCase}.
 *
 * <p>Strict FP safety invariant: scalar-matmul commutation ({@code (A * c) @ B <-> (A @ B) * c})
 * and matmul chain reassociation ({@code (A @ B) @ C <-> A @ (B @ C)}) are restricted strictly to
 * integral tensors ({@code "int"} / {@code "long"}); floating-point operations are never
 * reassociated.
 */
public final class TensorRules {
    private TensorRules() {}

    /**
     * Immutable tensor metadata carried in {@link ENode#literal()} for {@code TENSOR_*} e-nodes and
     * tensor {@link ENode.Op#OPAQUE} leaves.
     */
    public record TensorInfo(
            String dtype,
            List<Integer> dims,
            List<Integer> axes,
            boolean keepDims,
            String accumDtype,
            boolean addsOne,
            boolean hasCustomBroadcast,
            int contractedDim) {
        public TensorInfo {
            dims = dims != null ? List.copyOf(dims) : null;
            axes = axes != null ? List.copyOf(axes) : List.of();
        }

        public static TensorInfo leaf(String dtype, List<Integer> dims) {
            return new TensorInfo(dtype, dims, List.of(), false, null, false, false, -1);
        }

        public static TensorInfo elementwise(
                String dtype, List<Integer> dims, boolean hasCustomBroadcast) {
            return new TensorInfo(
                    dtype, dims, List.of(), false, null, false, hasCustomBroadcast, -1);
        }

        public static TensorInfo view(String dtype, List<Integer> dims, List<Integer> axes) {
            return new TensorInfo(dtype, dims, axes, false, null, false, false, -1);
        }

        public static TensorInfo reduction(
                String dtype, List<Integer> dims, List<Integer> axes, boolean keepDims) {
            return new TensorInfo(dtype, dims, axes, keepDims, null, false, false, -1);
        }

        public static TensorInfo matmul(
                String dtype, List<Integer> dims, String accumDtype, int contractedDim) {
            return new TensorInfo(
                    dtype, dims, List.of(), false, accumDtype, false, false, contractedDim);
        }

        public static TensorInfo norm(
                String dtype,
                List<Integer> dims,
                List<Integer> axes,
                boolean keepDims,
                boolean addsOne) {
            return new TensorInfo(dtype, dims, axes, keepDims, null, addsOne, false, -1);
        }

        public static TensorInfo softmax(
                String dtype, List<Integer> dims, List<Integer> axes, boolean keepDims) {
            return new TensorInfo(dtype, dims, axes, keepDims, null, false, false, -1);
        }

        public int rank() {
            return dims != null ? dims.size() : -1;
        }
    }

    private static final List<EGraphView.RewriteRule> ALL_RULES =
            List.of(
                    TensorRules::viewAlgebraRule,
                    TensorRules::commutativityRule,
                    TensorRules::integralScalarMatmulRule,
                    TensorRules::integralMatmulAssocRule,
                    TensorRules::rmsNormRule,
                    TensorRules::layerNormRule,
                    TensorRules::softmaxRule);

    private static final EGraph.CostModel COST_MODEL = TensorRules::computeTensorCost;

    public static List<EGraphView.RewriteRule> allRules() {
        return ALL_RULES;
    }

    public static EGraph.CostModel costModel() {
        return COST_MODEL;
    }

    // ---------------------------------------------------------------- monotonic cost model

    private static int computeTensorCost(ENode node, int[] cc) {
        int sum = nodeSelfCost(node);
        for (int c : cc) {
            sum = satAdd(sum, c);
        }
        return sum;
    }

    /** Self cost of a single {@link ENode} (shared with DAG cost evaluation). */
    public static int nodeSelfCost(ENode node) {
        TensorInfo info = infoOf(node);
        return switch (node.op()) {
            case TENSOR_MATMUL -> {
                if (info != null
                        && info.dims() != null
                        && info.dims().size() == 2
                        && info.contractedDim() > 0
                        && info.dims().get(0) > 0
                        && info.dims().get(1) > 0) {
                    long flops =
                            (long) info.dims().get(0) * info.contractedDim() * info.dims().get(1);
                    yield 50 + (int) Math.min(450_000L, flops);
                }
                yield 50;
            }
            case TENSOR_MUL, TENSOR_ADD, TENSOR_SUB, TENSOR_DIV, TENSOR_MAX, TENSOR_MIN -> {
                long elems = staticElementCount(info);
                if (elems > 0) {
                    yield 4 + (int) Math.min(50_000L, elems);
                }
                yield 4;
            }
            default -> EGraph.defaultCost(node);
        };
    }

    private static long staticElementCount(TensorInfo info) {
        if (info == null || info.dims() == null || info.dims().isEmpty()) {
            return -1L;
        }
        long total = 1L;
        for (int d : info.dims()) {
            if (d <= 0) {
                return -1L;
            }
            total *= d;
            if (total > 50_000L) {
                return 50_000L;
            }
        }
        return total;
    }

    private static int satAdd(int a, int b) {
        return Math.min(1_000_000, a + b);
    }

    // ---------------------------------------------------------------- R1: View algebra

    private static void viewAlgebraRule(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        TensorInfo info = infoOf(n);
        switch (n.op()) {
            case TENSOR_TRANSPOSE -> {
                if (info == null || info.axes().size() != 2) {
                    return;
                }
                int a0 = info.axes().get(0);
                int a1 = info.axes().get(1);
                for (ENode inner : g.nodesIn(n.child(0))) {
                    if (inner.op() != ENode.Op.TENSOR_TRANSPOSE) {
                        continue;
                    }
                    TensorInfo ii = infoOf(inner);
                    if (ii == null || ii.axes().size() != 2) {
                        continue;
                    }
                    int b0 = ii.axes().get(0);
                    int b1 = ii.axes().get(1);
                    if ((a0 == b0 && a1 == b1) || (a0 == b1 && a1 == b0)) {
                        out.union(id, inner.child(0));
                    }
                }
            }
            case TENSOR_PERMUTE -> {
                if (info == null || info.axes().isEmpty()) {
                    return;
                }
                List<Integer> p2 = info.axes();
                if (isIdentityPerm(p2)) {
                    out.union(id, n.child(0));
                    return;
                }
                for (ENode inner : g.nodesIn(n.child(0))) {
                    if (inner.op() != ENode.Op.TENSOR_PERMUTE) {
                        continue;
                    }
                    TensorInfo ii = infoOf(inner);
                    if (ii == null || ii.axes().size() != p2.size()) {
                        continue;
                    }
                    List<Integer> p1 = ii.axes();
                    List<Integer> composed = new ArrayList<>(p2.size());
                    boolean valid = true;
                    for (int k = 0; k < p2.size(); k++) {
                        int idx = p2.get(k);
                        if (idx < 0) idx += p1.size();
                        if (idx < 0 || idx >= p1.size()) {
                            valid = false;
                            break;
                        }
                        int mapped = p1.get(idx);
                        if (mapped < 0) mapped += p1.size();
                        composed.add(mapped);
                    }
                    if (!valid) {
                        continue;
                    }
                    if (isIdentityPerm(composed)) {
                        out.union(id, inner.child(0));
                    } else {
                        TensorInfo merged = TensorInfo.view(info.dtype(), info.dims(), composed);
                        out.addAndUnion(
                                id, ENode.tensor(ENode.Op.TENSOR_PERMUTE, merged, inner.child(0)));
                    }
                }
            }
            case TENSOR_RESHAPE -> {
                if (info == null || !isStaticPositiveShape(info.dims())) {
                    return;
                }
                for (ENode inner : g.nodesIn(n.child(0))) {
                    if (inner.op() != ENode.Op.TENSOR_RESHAPE) {
                        continue;
                    }
                    TensorInfo ii = infoOf(inner);
                    if (ii != null && isStaticPositiveShape(ii.dims())) {
                        out.addAndUnion(
                                id, ENode.tensor(ENode.Op.TENSOR_RESHAPE, info, inner.child(0)));
                    }
                }
            }
            case TENSOR_SQUEEZE -> {
                if (info == null || info.axes().size() != 1) {
                    return;
                }
                int sqAx = info.axes().get(0);
                if (sqAx < 0) {
                    return;
                }
                for (ENode inner : g.nodesIn(n.child(0))) {
                    if (inner.op() != ENode.Op.TENSOR_UNSQUEEZE) {
                        continue;
                    }
                    TensorInfo ii = infoOf(inner);
                    if (ii != null && ii.axes().size() == 1 && ii.axes().get(0) == sqAx) {
                        out.union(id, inner.child(0));
                    }
                }
            }
            case TENSOR_UNSQUEEZE -> {
                if (info == null || info.axes().size() != 1) {
                    return;
                }
                int unAx = info.axes().get(0);
                if (unAx < 0) {
                    return;
                }
                for (ENode inner : g.nodesIn(n.child(0))) {
                    if (inner.op() != ENode.Op.TENSOR_SQUEEZE) {
                        continue;
                    }
                    TensorInfo ii = infoOf(inner);
                    if (ii == null || ii.axes().size() != 1 || ii.axes().get(0) != unAx) {
                        continue;
                    }
                    TensorInfo xInfo = findTensorInfo(g, inner.child(0));
                    if (xInfo != null
                            && xInfo.dims() != null
                            && unAx < xInfo.dims().size()
                            && xInfo.dims().get(unAx) == 1) {
                        out.union(id, inner.child(0));
                    }
                }
            }
            default -> {}
        }
    }

    // ---------------------------------------------------------------- R2: Commutativity
    // (bit-exact)

    private static void commutativityRule(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        switch (n.op()) {
            case TENSOR_ADD, TENSOR_MUL, TENSOR_MAX, TENSOR_MIN -> {
                TensorInfo info = infoOf(n);
                if (info != null && info.hasCustomBroadcast()) {
                    return;
                }
                int c0 = n.child(0);
                int c1 = n.child(1);
                if (g.find(c0) != g.find(c1)) {
                    out.addAndUnion(id, ENode.tensor(n.op(), info, c1, c0));
                }
            }
            default -> {}
        }
    }

    // ---------------------------------------------------------------- R3: Integral scalar-matmul
    // commutation

    private static void integralScalarMatmulRule(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        TensorInfo info = infoOf(n);
        if (info == null || !isIntegralDtype(info.dtype()) || info.hasCustomBroadcast()) {
            return;
        }
        if (n.op() == ENode.Op.TENSOR_MATMUL) {
            if (info.accumDtype() != null && !info.accumDtype().equals(info.dtype())) {
                return;
            }
            int lhs = n.child(0);
            int rhs = n.child(1);
            // (A * c) @ B -> (A @ B) * c
            for (ENode ln : g.nodesIn(lhs)) {
                if (ln.op() != ENode.Op.TENSOR_MUL) {
                    continue;
                }
                TensorInfo li = infoOf(ln);
                if (li != null && li.hasCustomBroadcast()) {
                    continue;
                }
                int aClass = -1;
                int cClass = -1;
                if (isIntegralScalar(g, ln.child(1), info.dtype())) {
                    aClass = ln.child(0);
                    cClass = ln.child(1);
                } else if (isIntegralScalar(g, ln.child(0), info.dtype())) {
                    aClass = ln.child(1);
                    cClass = ln.child(0);
                }
                if (aClass >= 0) {
                    int ab = g.addHelper(ENode.tensor(ENode.Op.TENSOR_MATMUL, info, aClass, rhs));
                    TensorInfo mulInfo = TensorInfo.elementwise(info.dtype(), info.dims(), false);
                    out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_MUL, mulInfo, ab, cClass));
                }
            }
            // A @ (B * c) -> (A @ B) * c
            for (ENode rn : g.nodesIn(rhs)) {
                if (rn.op() != ENode.Op.TENSOR_MUL) {
                    continue;
                }
                TensorInfo ri = infoOf(rn);
                if (ri != null && ri.hasCustomBroadcast()) {
                    continue;
                }
                int bClass = -1;
                int cClass = -1;
                if (isIntegralScalar(g, rn.child(1), info.dtype())) {
                    bClass = rn.child(0);
                    cClass = rn.child(1);
                } else if (isIntegralScalar(g, rn.child(0), info.dtype())) {
                    bClass = rn.child(1);
                    cClass = rn.child(0);
                }
                if (bClass >= 0) {
                    int ab = g.addHelper(ENode.tensor(ENode.Op.TENSOR_MATMUL, info, lhs, bClass));
                    TensorInfo mulInfo = TensorInfo.elementwise(info.dtype(), info.dims(), false);
                    out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_MUL, mulInfo, ab, cClass));
                }
            }
        } else if (n.op() == ENode.Op.TENSOR_MUL) {
            // (A @ B) * c -> (A * c) @ B and A @ (B * c)
            int mmClass = -1;
            int cClass = -1;
            if (isIntegralScalar(g, n.child(1), info.dtype())) {
                mmClass = n.child(0);
                cClass = n.child(1);
            } else if (isIntegralScalar(g, n.child(0), info.dtype())) {
                mmClass = n.child(1);
                cClass = n.child(0);
            }
            if (mmClass < 0) {
                return;
            }
            for (ENode mm : g.nodesIn(mmClass)) {
                if (mm.op() != ENode.Op.TENSOR_MATMUL) {
                    continue;
                }
                TensorInfo mi = infoOf(mm);
                if (mi == null
                        || !info.dtype().equals(mi.dtype())
                        || (mi.accumDtype() != null && !mi.accumDtype().equals(mi.dtype()))) {
                    continue;
                }
                int aClass = mm.child(0);
                int bClass = mm.child(1);
                TensorInfo aInfo = findTensorInfo(g, aClass);
                TensorInfo bInfo = findTensorInfo(g, bClass);
                TensorInfo aMulInfo =
                        TensorInfo.elementwise(
                                info.dtype(), aInfo != null ? aInfo.dims() : null, false);
                TensorInfo bMulInfo =
                        TensorInfo.elementwise(
                                info.dtype(), bInfo != null ? bInfo.dims() : null, false);
                int ac = g.addHelper(ENode.tensor(ENode.Op.TENSOR_MUL, aMulInfo, aClass, cClass));
                int bc = g.addHelper(ENode.tensor(ENode.Op.TENSOR_MUL, bMulInfo, bClass, cClass));
                out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_MATMUL, mi, ac, bClass));
                out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_MATMUL, mi, aClass, bc));
            }
        }
    }

    // ---------------------------------------------------------------- R4: Integral matmul chain
    // reassociation (rank >= 2)

    private static void integralMatmulAssocRule(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (n.op() != ENode.Op.TENSOR_MATMUL) {
            return;
        }
        TensorInfo outerInfo = infoOf(n);
        if (outerInfo == null || !isIntegralDtype(outerInfo.dtype())) {
            return;
        }
        String dtype = outerInfo.dtype();
        String accum = outerInfo.accumDtype();
        int leftClass = n.child(0);
        int rightClass = n.child(1);

        // (A @ B) @ C -> A @ (B @ C)
        for (ENode ab : g.nodesIn(leftClass)) {
            if (ab.op() != ENode.Op.TENSOR_MATMUL) {
                continue;
            }
            TensorInfo abInfo = infoOf(ab);
            if (abInfo == null
                    || !dtype.equals(abInfo.dtype())
                    || !Objects.equals(accum, abInfo.accumDtype())) {
                continue;
            }
            int a = ab.child(0);
            int b = ab.child(1);
            int c = rightClass;
            int[] dA = static2D(g, a);
            int[] dB = static2D(g, b);
            int[] dC = static2D(g, c);
            if (dA == null || dB == null || dC == null) {
                continue;
            }
            int m = dA[0], k = dA[1], k2 = dB[0], nDim = dB[1], n2 = dC[0], p = dC[1];
            if (k != k2 || nDim != n2) {
                continue;
            }
            long leftFlops = (long) m * k * nDim + (long) m * nDim * p;
            long rightFlops = (long) k * nDim * p + (long) m * k * p;
            if (rightFlops < leftFlops) {
                TensorInfo bcInfo = TensorInfo.matmul(dtype, List.of(k, p), accum, nDim);
                int bc = g.addHelper(ENode.tensor(ENode.Op.TENSOR_MATMUL, bcInfo, b, c));
                TensorInfo abcInfo = TensorInfo.matmul(dtype, List.of(m, p), accum, k);
                out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_MATMUL, abcInfo, a, bc));
            }
        }

        // A @ (B @ C) -> (A @ B) @ C
        for (ENode bc : g.nodesIn(rightClass)) {
            if (bc.op() != ENode.Op.TENSOR_MATMUL) {
                continue;
            }
            TensorInfo bcInfo = infoOf(bc);
            if (bcInfo == null
                    || !dtype.equals(bcInfo.dtype())
                    || !Objects.equals(accum, bcInfo.accumDtype())) {
                continue;
            }
            int a = leftClass;
            int b = bc.child(0);
            int c = bc.child(1);
            int[] dA = static2D(g, a);
            int[] dB = static2D(g, b);
            int[] dC = static2D(g, c);
            if (dA == null || dB == null || dC == null) {
                continue;
            }
            int m = dA[0], k = dA[1], k2 = dB[0], nDim = dB[1], n2 = dC[0], p = dC[1];
            if (k != k2 || nDim != n2) {
                continue;
            }
            long leftFlops = (long) m * k * nDim + (long) m * nDim * p;
            long rightFlops = (long) k * nDim * p + (long) m * k * p;
            if (leftFlops < rightFlops) {
                TensorInfo abInfo = TensorInfo.matmul(dtype, List.of(m, nDim), accum, k);
                int ab = g.addHelper(ENode.tensor(ENode.Op.TENSOR_MATMUL, abInfo, a, b));
                TensorInfo abcInfo = TensorInfo.matmul(dtype, List.of(m, p), accum, nDim);
                out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_MATMUL, abcInfo, ab, c));
            }
        }
    }

    // ---------------------------------------------------------------- R5: RMSNorm fusion

    private record RmsCore(
            int xClass,
            int epsClass,
            String dtype,
            List<Integer> xDims,
            List<Integer> axes,
            boolean keepDims,
            boolean divMode) {}

    private static void rmsNormRule(EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        TensorInfo info = infoOf(n);
        if (info == null || !isFloatingDtype(info.dtype()) || info.hasCustomBroadcast()) {
            return;
        }
        // Weightless RMSNorm on norm node itself
        RmsCore selfCore = matchRmsCore(g, n, info);
        if (selfCore != null) {
            int nullWeight = g.addHelper(ENode.constVal(null, PrimitiveKind.NONE));
            TensorInfo normInfo =
                    TensorInfo.norm(
                            selfCore.dtype(), selfCore.xDims(), selfCore.axes(), true, false);
            ENode.Op op =
                    selfCore.divMode() ? ENode.Op.TENSOR_RMS_NORM_DIV : ENode.Op.TENSOR_RMS_NORM;
            out.addAndUnion(
                    id,
                    ENode.tensor(op, normInfo, selfCore.xClass(), nullWeight, selfCore.epsClass()));
            return;
        }

        // Weighted RMSNorm: norm * wExpr or wExpr * norm
        if (n.op() != ENode.Op.TENSOR_MUL) {
            return;
        }
        tryWeightedRms(g, id, info, n.child(0), n.child(1), out);
        if (g.find(n.child(0)) != g.find(n.child(1))) {
            tryWeightedRms(g, id, info, n.child(1), n.child(0), out);
        }
    }

    private static void tryWeightedRms(
            EGraphView g,
            int id,
            TensorInfo outerInfo,
            int normClass,
            int wExprClass,
            EGraphView.MatchRecorder out) {
        for (ENode normNode : g.nodesIn(normClass)) {
            TensorInfo ni = infoOf(normNode);
            if (ni == null || !outerInfo.dtype().equals(ni.dtype()) || ni.hasCustomBroadcast()) {
                continue;
            }
            RmsCore core = matchRmsCore(g, normNode, ni);
            if (core == null) {
                continue;
            }
            WeightMatch wm =
                    extractCompatibleWeight(g, core.xDims(), core.axes(), wExprClass, true);
            if (wm == null) {
                continue;
            }
            TensorInfo normInfo =
                    TensorInfo.norm(
                            core.dtype(),
                            outerInfo.dims() != null ? outerInfo.dims() : core.xDims(),
                            core.axes(),
                            true,
                            wm.addsOne());
            ENode.Op op = core.divMode() ? ENode.Op.TENSOR_RMS_NORM_DIV : ENode.Op.TENSOR_RMS_NORM;
            out.addAndUnion(
                    id,
                    ENode.tensor(op, normInfo, core.xClass(), wm.weightClass(), core.epsClass()));
        }
    }

    private static RmsCore matchRmsCore(EGraphView g, ENode n, TensorInfo info) {
        if (n.op() == ENode.Op.TENSOR_MUL) {
            RmsCore c = matchRmsMulOrder(g, info, n.child(0), n.child(1));
            if (c != null) return c;
            if (g.find(n.child(0)) != g.find(n.child(1))) {
                return matchRmsMulOrder(g, info, n.child(1), n.child(0));
            }
            return null;
        }
        if (n.op() == ENode.Op.TENSOR_DIV) {
            return matchRmsDiv(g, info, n.child(0), n.child(1));
        }
        return null;
    }

    private static RmsCore matchRmsMulOrder(
            EGraphView g, TensorInfo info, int xClass, int invClass) {
        for (ENode inv : g.nodesIn(invClass)) {
            if (inv.op() != ENode.Op.TENSOR_RSQRT) {
                continue;
            }
            RmsCore c = matchRmsDenom(g, info, xClass, inv.child(0), false);
            if (c != null) {
                return c;
            }
        }
        return null;
    }

    private static RmsCore matchRmsDiv(EGraphView g, TensorInfo info, int xClass, int denomClass) {
        for (ENode denom : g.nodesIn(denomClass)) {
            if (denom.op() != ENode.Op.TENSOR_SQRT) {
                continue;
            }
            RmsCore c = matchRmsDenom(g, info, xClass, denom.child(0), true);
            if (c != null) {
                return c;
            }
        }
        return null;
    }

    private static RmsCore matchRmsDenom(
            EGraphView g, TensorInfo info, int xClass, int denomArgClass, boolean divMode) {
        for (ENode add : g.nodesIn(denomArgClass)) {
            if (add.op() != ENode.Op.TENSOR_ADD) {
                continue;
            }
            TensorInfo ai = infoOf(add);
            if (ai == null || !info.dtype().equals(ai.dtype()) || ai.hasCustomBroadcast()) {
                continue;
            }
            for (int side = 0; side < 2; side++) {
                int msqClass = add.child(side);
                int epsClass = add.child(1 - side);
                if (!isScalarClass(g, epsClass)) {
                    continue;
                }
                for (ENode mean : g.nodesIn(msqClass)) {
                    if (mean.op() != ENode.Op.TENSOR_MEAN) {
                        continue;
                    }
                    TensorInfo mi = infoOf(mean);
                    if (mi == null
                            || !info.dtype().equals(mi.dtype())
                            || mi.hasCustomBroadcast()
                            || (!mi.axes().isEmpty() && !mi.keepDims())) {
                        continue;
                    }
                    for (ENode sq : g.nodesIn(mean.child(0))) {
                        if (sq.op() != ENode.Op.TENSOR_MUL) {
                            continue;
                        }
                        TensorInfo si = infoOf(sq);
                        if (si == null
                                || !info.dtype().equals(si.dtype())
                                || si.hasCustomBroadcast()) {
                            continue;
                        }
                        if (g.find(sq.child(0)) == g.find(xClass)
                                && g.find(sq.child(1)) == g.find(xClass)) {
                            TensorInfo xInfo = findTensorInfo(g, xClass);
                            List<Integer> xDims = xInfo != null ? xInfo.dims() : info.dims();
                            return new RmsCore(
                                    xClass,
                                    epsClass,
                                    info.dtype(),
                                    xDims,
                                    mi.axes(),
                                    mi.keepDims(),
                                    divMode);
                        }
                    }
                }
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- R6: LayerNorm fusion

    private record LayerCore(
            int xClass,
            int epsClass,
            String dtype,
            List<Integer> xDims,
            List<Integer> axes,
            boolean divMode) {}

    private static void layerNormRule(EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        TensorInfo info = infoOf(n);
        if (info == null || !isFloatingDtype(info.dtype()) || info.hasCustomBroadcast()) {
            return;
        }
        // Case 1: bare norm (no weight, no bias)
        LayerCore selfCore = matchLayerNormCore(g, n, info);
        if (selfCore != null) {
            int nullT = g.addHelper(ENode.constVal(null, PrimitiveKind.NONE));
            emitLayerNorm(id, selfCore, nullT, nullT, info.dims(), out);
            return;
        }

        // Case 2: norm * w (no bias)
        if (n.op() == ENode.Op.TENSOR_MUL) {
            for (int side = 0; side < 2; side++) {
                int normClass = n.child(side);
                int wExpr = n.child(1 - side);
                for (ENode normNode : g.nodesIn(normClass)) {
                    TensorInfo ni = infoOf(normNode);
                    if (ni == null || !info.dtype().equals(ni.dtype())) continue;
                    LayerCore lc = matchLayerNormCore(g, normNode, ni);
                    if (lc == null) continue;
                    WeightMatch wm =
                            extractCompatibleWeight(g, lc.xDims(), lc.axes(), wExpr, false);
                    if (wm != null) {
                        int nullT = g.addHelper(ENode.constVal(null, PrimitiveKind.NONE));
                        emitLayerNorm(id, lc, wm.weightClass(), nullT, info.dims(), out);
                    }
                }
            }
            return;
        }

        // Case 3: (norm * w) + b or norm + b
        if (n.op() == ENode.Op.TENSOR_ADD) {
            for (int side = 0; side < 2; side++) {
                int scaledClass = n.child(side);
                int bExpr = n.child(1 - side);
                if (isScalarClass(g, bExpr)) {
                    continue;
                }
                for (ENode scNode : g.nodesIn(scaledClass)) {
                    TensorInfo si = infoOf(scNode);
                    if (si == null || !info.dtype().equals(si.dtype()) || si.hasCustomBroadcast()) {
                        continue;
                    }
                    // Case 3a: norm + b (no weight)
                    LayerCore bareLc = matchLayerNormCore(g, scNode, si);
                    if (bareLc != null) {
                        WeightMatch bm =
                                extractCompatibleWeight(
                                        g, bareLc.xDims(), bareLc.axes(), bExpr, false);
                        if (bm != null) {
                            int nullT = g.addHelper(ENode.constVal(null, PrimitiveKind.NONE));
                            emitLayerNorm(id, bareLc, nullT, bm.weightClass(), info.dims(), out);
                        }
                    }
                    // Case 3b: (norm * w) + b
                    if (scNode.op() == ENode.Op.TENSOR_MUL) {
                        for (int mSide = 0; mSide < 2; mSide++) {
                            int normClass = scNode.child(mSide);
                            int wExpr = scNode.child(1 - mSide);
                            for (ENode normNode : g.nodesIn(normClass)) {
                                TensorInfo ni = infoOf(normNode);
                                if (ni == null || !info.dtype().equals(ni.dtype())) continue;
                                LayerCore lc = matchLayerNormCore(g, normNode, ni);
                                if (lc == null) continue;
                                WeightMatch wm =
                                        extractCompatibleWeight(
                                                g, lc.xDims(), lc.axes(), wExpr, false);
                                WeightMatch bm =
                                        extractCompatibleWeight(
                                                g, lc.xDims(), lc.axes(), bExpr, false);
                                if (wm != null && bm != null) {
                                    emitLayerNorm(
                                            id,
                                            lc,
                                            wm.weightClass(),
                                            bm.weightClass(),
                                            info.dims(),
                                            out);
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private static void emitLayerNorm(
            int id,
            LayerCore lc,
            int wClass,
            int bClass,
            List<Integer> outDims,
            EGraphView.MatchRecorder out) {
        TensorInfo lnInfo =
                new TensorInfo(
                        lc.dtype(),
                        outDims != null ? outDims : lc.xDims(),
                        lc.axes(),
                        true,
                        lc.divMode() ? "div" : null,
                        false,
                        false,
                        -1);
        out.addAndUnion(
                id,
                ENode.tensor(
                        ENode.Op.TENSOR_LAYER_NORM,
                        lnInfo,
                        lc.xClass(),
                        wClass,
                        bClass,
                        lc.epsClass()));
    }

    private static LayerCore matchLayerNormCore(EGraphView g, ENode n, TensorInfo info) {
        if (n.op() == ENode.Op.TENSOR_MUL) {
            LayerCore c = matchLayerMulOrder(g, info, n.child(0), n.child(1));
            if (c != null) return c;
            if (g.find(n.child(0)) != g.find(n.child(1))) {
                return matchLayerMulOrder(g, info, n.child(1), n.child(0));
            }
            return null;
        }
        if (n.op() == ENode.Op.TENSOR_DIV) {
            for (ENode denom : g.nodesIn(n.child(1))) {
                if (denom.op() == ENode.Op.TENSOR_SQRT) {
                    LayerCore c = matchLayerDenom(g, info, n.child(0), denom.child(0), true);
                    if (c != null) return c;
                }
            }
        }
        return null;
    }

    private static LayerCore matchLayerMulOrder(
            EGraphView g, TensorInfo info, int diffClass, int invClass) {
        for (ENode inv : g.nodesIn(invClass)) {
            if (inv.op() == ENode.Op.TENSOR_RSQRT) {
                LayerCore c = matchLayerDenom(g, info, diffClass, inv.child(0), false);
                if (c != null) return c;
            }
        }
        return null;
    }

    private static LayerCore matchLayerDenom(
            EGraphView g, TensorInfo info, int diffClass, int denomArgClass, boolean divMode) {
        for (ENode add : g.nodesIn(denomArgClass)) {
            if (add.op() != ENode.Op.TENSOR_ADD) continue;
            TensorInfo ai = infoOf(add);
            if (ai == null || !info.dtype().equals(ai.dtype()) || ai.hasCustomBroadcast()) continue;
            for (int side = 0; side < 2; side++) {
                int varClass = add.child(side);
                int epsClass = add.child(1 - side);
                if (!isScalarClass(g, epsClass)) continue;
                for (ENode varMean : g.nodesIn(varClass)) {
                    if (varMean.op() != ENode.Op.TENSOR_MEAN) continue;
                    TensorInfo vi = infoOf(varMean);
                    if (vi == null
                            || !info.dtype().equals(vi.dtype())
                            || vi.hasCustomBroadcast()
                            || (!vi.axes().isEmpty() && !vi.keepDims())) {
                        continue;
                    }
                    for (ENode sq : g.nodesIn(varMean.child(0))) {
                        if (sq.op() != ENode.Op.TENSOR_MUL) continue;
                        TensorInfo si = infoOf(sq);
                        if (si == null
                                || !info.dtype().equals(si.dtype())
                                || si.hasCustomBroadcast()) {
                            continue;
                        }
                        if (g.find(sq.child(0)) != g.find(diffClass)
                                || g.find(sq.child(1)) != g.find(diffClass)) {
                            continue;
                        }
                        for (ENode diff : g.nodesIn(diffClass)) {
                            if (diff.op() != ENode.Op.TENSOR_SUB) continue;
                            TensorInfo di = infoOf(diff);
                            if (di == null
                                    || !info.dtype().equals(di.dtype())
                                    || di.hasCustomBroadcast()) {
                                continue;
                            }
                            int xClass = diff.child(0);
                            for (ENode mean : g.nodesIn(diff.child(1))) {
                                if (mean.op() != ENode.Op.TENSOR_MEAN) continue;
                                TensorInfo mi = infoOf(mean);
                                if (mi == null
                                        || !info.dtype().equals(mi.dtype())
                                        || mi.hasCustomBroadcast()
                                        || !mi.axes().equals(vi.axes())
                                        || (!mi.axes().isEmpty() && !mi.keepDims())) {
                                    continue;
                                }
                                if (g.find(mean.child(0)) == g.find(xClass)) {
                                    TensorInfo xInfo = findTensorInfo(g, xClass);
                                    List<Integer> xDims =
                                            xInfo != null ? xInfo.dims() : info.dims();
                                    return new LayerCore(
                                            xClass,
                                            epsClass,
                                            info.dtype(),
                                            xDims,
                                            vi.axes(),
                                            divMode);
                                }
                            }
                        }
                    }
                }
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- R7: Softmax fusion

    private static void softmaxRule(EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (n.op() != ENode.Op.TENSOR_DIV) {
            return;
        }
        TensorInfo info = infoOf(n);
        if (info == null || !isFloatingDtype(info.dtype()) || info.hasCustomBroadcast()) {
            return;
        }
        int expsClass = n.child(0);
        int sumClass = n.child(1);
        for (ENode sum : g.nodesIn(sumClass)) {
            if (sum.op() != ENode.Op.TENSOR_SUM) {
                continue;
            }
            TensorInfo si = infoOf(sum);
            if (si == null
                    || !info.dtype().equals(si.dtype())
                    || si.hasCustomBroadcast()
                    || (!si.axes().isEmpty() && !si.keepDims())
                    || g.find(sum.child(0)) != g.find(expsClass)) {
                continue;
            }
            for (ENode exp : g.nodesIn(expsClass)) {
                if (exp.op() != ENode.Op.TENSOR_EXP) {
                    continue;
                }
                for (ENode sub : g.nodesIn(exp.child(0))) {
                    if (sub.op() != ENode.Op.TENSOR_SUB) {
                        continue;
                    }
                    TensorInfo subInfo = infoOf(sub);
                    if (subInfo == null || subInfo.hasCustomBroadcast()) {
                        continue;
                    }
                    int xClass = sub.child(0);
                    for (ENode max : g.nodesIn(sub.child(1))) {
                        if (max.op() != ENode.Op.TENSOR_RMAX) {
                            continue;
                        }
                        TensorInfo maxInfo = infoOf(max);
                        if (maxInfo == null
                                || !info.dtype().equals(maxInfo.dtype())
                                || maxInfo.hasCustomBroadcast()
                                || !maxInfo.axes().equals(si.axes())
                                || (!maxInfo.axes().isEmpty() && !maxInfo.keepDims())
                                || g.find(max.child(0)) != g.find(xClass)) {
                            continue;
                        }
                        TensorInfo smInfo =
                                TensorInfo.softmax(info.dtype(), info.dims(), si.axes(), true);
                        out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_SOFTMAX, smInfo, xClass));
                        return;
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- shared helpers

    private record WeightMatch(int weightClass, boolean addsOne) {}

    private static WeightMatch extractCompatibleWeight(
            EGraphView g,
            List<Integer> xDims,
            List<Integer> axes,
            int wExprClass,
            boolean allowAddsOne) {
        if (xDims == null) {
            return null;
        }
        int xRank = xDims.size();
        if (xRank == 1 && (axes.isEmpty() || (axes.size() == 1 && axes.get(0) == 0))) {
            WeightMatch w1 = unwrapAddsOneIf1D(g, wExprClass, allowAddsOne);
            if (w1 != null && matchesDimIfStatic(g, w1.weightClass(), 0, xDims.get(0))) {
                return w1;
            }
            return null;
        }
        if (xRank == 2 && axes.size() == 1) {
            int ax = axes.get(0);
            if (ax == 0) {
                // Only fuse `w.unsqueeze(1)` (1-D w on known rank-2 `x`) or static `[R, 1]` 2-D
                // tensor; never bare 1-D `w` (which broadcasts along axis 1, not axis 0!), and
                // never when a statically known dim0 mismatches `w`.
                for (ENode wn : g.nodesIn(wExprClass)) {
                    if (wn.op() == ENode.Op.TENSOR_UNSQUEEZE) {
                        TensorInfo wi = infoOf(wn);
                        if (wi != null && wi.axes().size() == 1 && wi.axes().get(0) == 1) {
                            WeightMatch inner = unwrapAddsOneIf1D(g, wn.child(0), allowAddsOne);
                            if (inner != null
                                    && matchesDimIfStatic(
                                            g, inner.weightClass(), 0, xDims.get(0))) {
                                return inner;
                            }
                            return null;
                        }
                    }
                }
                WeightMatch col = unwrapAddsOneIfCol2D(g, wExprClass, allowAddsOne);
                if (col != null && matchesDimIfStatic(g, col.weightClass(), 0, xDims.get(0))) {
                    return col;
                }
                return null;
            }
            if (ax == 1) {
                for (ENode wn : g.nodesIn(wExprClass)) {
                    if (wn.op() == ENode.Op.TENSOR_UNSQUEEZE) {
                        TensorInfo wi = infoOf(wn);
                        if (wi != null && wi.axes().size() == 1 && wi.axes().get(0) == 0) {
                            WeightMatch inner = unwrapAddsOneIf1D(g, wn.child(0), allowAddsOne);
                            if (inner != null
                                    && matchesDimIfStatic(
                                            g, inner.weightClass(), 0, xDims.get(1))) {
                                return inner;
                            }
                            return null;
                        }
                    }
                }
                WeightMatch w1 = unwrapAddsOneIf1D(g, wExprClass, allowAddsOne);
                if (w1 != null && matchesDimIfStatic(g, w1.weightClass(), 0, xDims.get(1))) {
                    return w1;
                }
                WeightMatch row = unwrapAddsOneIfRow2D(g, wExprClass, allowAddsOne);
                if (row != null && matchesDimIfStatic(g, row.weightClass(), 1, xDims.get(1))) {
                    return row;
                }
                return null;
            }
        }
        return null;
    }

    private static boolean matchesDimIfStatic(
            EGraphView g, int classId, int axis, int expectedDim) {
        if (expectedDim < 0) {
            return true;
        }
        TensorInfo ti = findTensorInfo(g, classId);
        if (ti == null || ti.dims() == null || axis >= ti.dims().size()) {
            return true;
        }
        int actual = ti.dims().get(axis);
        return actual < 0 || actual == expectedDim;
    }

    private static WeightMatch unwrapAddsOneIf1D(EGraphView g, int wClass, boolean allowAddsOne) {
        if (allowAddsOne) {
            for (ENode n : g.nodesIn(wClass)) {
                if (n.op() != ENode.Op.TENSOR_ADD) continue;
                TensorInfo ai = infoOf(n);
                if (ai != null && ai.hasCustomBroadcast()) continue;
                for (int side = 0; side < 2; side++) {
                    int base = n.child(side);
                    int scalar = n.child(1 - side);
                    if (isOneScalar(g, scalar) && hasRank(g, base, 1)) {
                        return new WeightMatch(base, true);
                    }
                }
            }
        }
        if (hasRank(g, wClass, 1)) {
            return new WeightMatch(wClass, false);
        }
        return null;
    }

    private static WeightMatch unwrapAddsOneIfCol2D(
            EGraphView g, int wClass, boolean allowAddsOne) {
        if (allowAddsOne) {
            for (ENode n : g.nodesIn(wClass)) {
                if (n.op() != ENode.Op.TENSOR_ADD) continue;
                TensorInfo ai = infoOf(n);
                if (ai != null && ai.hasCustomBroadcast()) continue;
                for (int side = 0; side < 2; side++) {
                    int base = n.child(side);
                    int scalar = n.child(1 - side);
                    if (isOneScalar(g, scalar) && has2DShapeUnitAxis(g, base, 1)) {
                        return new WeightMatch(base, true);
                    }
                }
            }
        }
        if (has2DShapeUnitAxis(g, wClass, 1)) {
            return new WeightMatch(wClass, false);
        }
        return null;
    }

    private static WeightMatch unwrapAddsOneIfRow2D(
            EGraphView g, int wClass, boolean allowAddsOne) {
        if (allowAddsOne) {
            for (ENode n : g.nodesIn(wClass)) {
                if (n.op() != ENode.Op.TENSOR_ADD) continue;
                TensorInfo ai = infoOf(n);
                if (ai != null && ai.hasCustomBroadcast()) continue;
                for (int side = 0; side < 2; side++) {
                    int base = n.child(side);
                    int scalar = n.child(1 - side);
                    if (isOneScalar(g, scalar) && has2DShapeUnitAxis(g, base, 0)) {
                        return new WeightMatch(base, true);
                    }
                }
            }
        }
        if (has2DShapeUnitAxis(g, wClass, 0)) {
            return new WeightMatch(wClass, false);
        }
        return null;
    }

    private static boolean hasRank(EGraphView g, int classId, int expectedRank) {
        TensorInfo ti = findTensorInfo(g, classId);
        return ti != null && ti.dims() != null && ti.dims().size() == expectedRank;
    }

    private static boolean has2DShapeUnitAxis(EGraphView g, int classId, int unitAxis) {
        TensorInfo ti = findTensorInfo(g, classId);
        return ti != null
                && ti.dims() != null
                && ti.dims().size() == 2
                && ti.dims().get(unitAxis) == 1;
    }

    public static TensorInfo infoOf(ENode node) {
        return node.literal() instanceof TensorInfo ti ? ti : null;
    }

    private static TensorInfo findTensorInfo(EGraphView g, int classId) {
        for (ENode n : g.nodesIn(classId)) {
            TensorInfo ti = infoOf(n);
            if (ti != null) {
                return ti;
            }
        }
        return null;
    }

    private static int[] static2D(EGraphView g, int classId) {
        TensorInfo ti = findTensorInfo(g, classId);
        if (ti == null || ti.dims() == null || ti.dims().size() != 2) {
            return null;
        }
        int d0 = ti.dims().get(0);
        int d1 = ti.dims().get(1);
        return (d0 > 0 && d1 > 0) ? new int[] {d0, d1} : null;
    }

    private static boolean isIntegralDtype(String dt) {
        return "int".equals(dt) || "long".equals(dt);
    }

    private static boolean isFloatingDtype(String dt) {
        return "float".equals(dt)
                || "double".equals(dt)
                || "float16".equals(dt)
                || "bfloat16".equals(dt);
    }

    private static boolean isScalarClass(EGraphView g, int classId) {
        for (ENode n : g.nodesIn(classId)) {
            if (n.op() == ENode.Op.CONST && n.kind().isNumeric()) {
                return true;
            }
            if (n.op() == ENode.Op.OPAQUE && n.kind().isNumeric()) {
                return true;
            }
        }
        return false;
    }

    private static boolean isIntegralScalar(EGraphView g, int classId, String dtype) {
        for (ENode n : g.nodesIn(classId)) {
            if ((n.op() == ENode.Op.CONST || n.op() == ENode.Op.OPAQUE) && n.isIntegral()) {
                if ("int".equals(dtype) && n.kind() == PrimitiveKind.INT) return true;
                if ("long".equals(dtype)
                        && (n.kind() == PrimitiveKind.LONG || n.kind() == PrimitiveKind.INT)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isOneScalar(EGraphView g, int classId) {
        ENode c = g.constantOf(classId);
        if (c == null || c.literal() == null) {
            return false;
        }
        Object lit = c.literal();
        if (lit instanceof Float f) {
            return Float.floatToRawIntBits(f) == Float.floatToRawIntBits(1.0f);
        }
        if (lit instanceof Double d) {
            return Double.doubleToRawLongBits(d) == Double.doubleToRawLongBits(1.0d);
        }
        if (lit instanceof Float16 f16) {
            return f16.floatValue() == 1.0f;
        }
        if (lit instanceof BFloat16 bf16) {
            return bf16.floatValue() == 1.0f;
        }
        return false;
    }

    private static boolean isIdentityPerm(List<Integer> perm) {
        for (int i = 0; i < perm.size(); i++) {
            if (perm.get(i) != i) return false;
        }
        return true;
    }

    private static boolean isStaticPositiveShape(List<Integer> dims) {
        if (dims == null || dims.isEmpty()) {
            return false;
        }
        for (int d : dims) {
            if (d <= 0) return false;
        }
        return true;
    }
}
