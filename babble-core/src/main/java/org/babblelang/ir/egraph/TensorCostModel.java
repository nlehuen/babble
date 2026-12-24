package org.babblelang.ir.egraph;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Contiguity- and element-count-aware cost model for {@code -O2} tensor e-graph extraction ({@code
 * BIP076-I3}, {@code BIP085-D4}).
 *
 * <p>Prices element counts across all compute ops (unary, binary, reduction, matmul, fused norms),
 * applies a strided-view surcharge whenever a compute op consumes a non-contiguous view child, and
 * rewards single-pass fused kernels over multi-pass intermediate allocations.
 */
public final class TensorCostModel {
    private static final long ELEM_CAP = 50_000L;
    private static final long FLOP_CAP = 450_000L;

    private static final EGraph.CostModel TREE_COST_MODEL = TensorCostModel::computeTreeCost;
    private static final EGraph.RichCostModel RICH_COST_MODEL = TensorCostModel::computeRichCost;

    private TensorCostModel() {}

    public static EGraph.CostModel treeCostModel() {
        return TREE_COST_MODEL;
    }

    public static EGraph.RichCostModel richCostModel() {
        return RICH_COST_MODEL;
    }

    private static int computeTreeCost(ENode node, int[] childCosts) {
        int sum = nodeSelfCost(node);
        for (int c : childCosts) {
            sum = satAdd(sum, c);
        }
        return sum;
    }

    private static int computeRichCost(ENode node, ENode[] childNodes, int[] childCosts) {
        int sum = nodeSelfCost(node);
        sum = satAdd(sum, stridedPenalty(node, childNodes));
        for (int c : childCosts) {
            sum = satAdd(sum, c);
        }
        return sum;
    }

    /**
     * Evaluates DAG-shared cost across one or more extracted roots (each canonical e-class counted
     * once), including strided-view penalties so DAG cost matches {@link #richCostModel()}.
     */
    public static int evaluateDagCost(List<EGraph.ExtractedDag> dags) {
        Set<Integer> visited = new HashSet<>();
        int total = 0;
        for (EGraph.ExtractedDag dag : dags) {
            total = satAdd(total, sumUniqueDag(dag, visited));
        }
        return total;
    }

    private static int sumUniqueDag(EGraph.ExtractedDag dag, Set<Integer> visited) {
        if (!visited.add(dag.classId())) {
            return 0;
        }
        ENode node = dag.node();
        List<EGraph.ExtractedDag> kids = dag.children();
        ENode[] childNodes = new ENode[kids.size()];
        for (int i = 0; i < kids.size(); i++) {
            childNodes[i] = kids.get(i).node();
        }
        int cost = satAdd(nodeSelfCost(node), stridedPenalty(node, childNodes));
        for (EGraph.ExtractedDag child : kids) {
            cost = satAdd(cost, sumUniqueDag(child, visited));
        }
        return cost;
    }

    /** Self cost of a single {@link ENode} (shared with DAG cost evaluation). */
    public static int nodeSelfCost(ENode node) {
        TensorInfo info = TensorRuleSupport.infoOf(node);
        long elems = TensorSymbolicShape.estimatedElementCount(info, ELEM_CAP);
        return switch (node.op()) {
            case TENSOR_MATMUL -> matmulCost(info, 50);
            case TENSOR_MATMUL_NT, TENSOR_MATMUL_TN -> matmulCost(info, 50);
            case TENSOR_MATMUL_BIAS, TENSOR_MATMUL_SCALE -> matmulCost(info, 52);
            case TENSOR_EINSUM -> elems > 0 ? 120 + (int) Math.min(FLOP_CAP, elems * 4L) : 120;
            case TENSOR_DOT -> elems > 0 ? 5 + (int) elems : 5;
            case TENSOR_ADD,
                    TENSOR_SUB,
                    TENSOR_MUL,
                    TENSOR_DIV,
                    TENSOR_MAX,
                    TENSOR_MIN,
                    TENSOR_POW ->
                    elems > 0 ? 4 + (int) elems : 4;
            case TENSOR_WHERE, TENSOR_CONCAT -> elems > 0 ? 5 + (int) elems : 5;
            case TENSOR_NEG,
                    TENSOR_ABS,
                    TENSOR_EXP,
                    TENSOR_LOG,
                    TENSOR_SQRT,
                    TENSOR_RSQRT,
                    TENSOR_SIN,
                    TENSOR_COS,
                    TENSOR_TANH,
                    TENSOR_SILU,
                    TENSOR_SIGMOID,
                    TENSOR_GELU,
                    TENSOR_CAST,
                    TENSOR_CLAMP ->
                    elems > 0 ? 3 + (int) elems : 3;
            case TENSOR_SUM, TENSOR_MEAN, TENSOR_RMAX, TENSOR_RMIN, TENSOR_PROD ->
                    elems > 0 ? 6 + (int) elems : 6;
            case TENSOR_FULL, TENSOR_EYE -> {
                long staticElems = TensorRuleSupport.staticElementCount(info, ELEM_CAP);
                yield staticElems > 0 ? 2 + (int) Math.max(1L, staticElems / 4L) : 4;
            }
            case TENSOR_CONTIGUOUS -> elems > 0 ? 3 + (int) elems : 8;
            case TENSOR_RMS_NORM,
                    TENSOR_RMS_NORM_DIV,
                    TENSOR_LAYER_NORM,
                    TENSOR_SOFTMAX,
                    TENSOR_ADD_RMS_NORM,
                    TENSOR_ADD_RMS_NORM_DIV,
                    TENSOR_ADD_LAYER_NORM,
                    TENSOR_LOG_SOFTMAX ->
                    elems > 0 ? 8 + (int) Math.max(1L, elems / 2L) : 8;
            case TENSOR_TRANSPOSE,
                    TENSOR_RESHAPE,
                    TENSOR_FLATTEN,
                    TENSOR_UNSQUEEZE,
                    TENSOR_SQUEEZE,
                    TENSOR_BROADCAST,
                    TENSOR_SLICE ->
                    1;
            case TENSOR_PERMUTE -> 2;
            default -> EGraph.defaultCost(node);
        };
    }

    private static int matmulCost(TensorInfo info, int base) {
        if (info != null && info.dims() != null && info.contractedDim() > 0) {
            int r = info.dims().size();
            if (r >= 2) {
                long batch = 1L;
                boolean valid = true;
                for (int i = 0; i < r - 2; i++) {
                    int d = info.dims().get(i);
                    if (d <= 0) {
                        valid = false;
                        break;
                    }
                    batch *= d;
                    if (batch > FLOP_CAP) {
                        batch = FLOP_CAP;
                    }
                }
                int m = info.dims().get(r - 2);
                int n = info.dims().get(r - 1);
                if (valid && m > 0 && n > 0) {
                    long flops = satMul(satMul(batch, m), satMul(info.contractedDim(), n));
                    return base + (int) Math.min(FLOP_CAP, flops);
                }
            }
        }
        // BIP087-D6: symbolic matmul proxy FLOP estimate when dims include symbolic axes
        if (info != null) {
            List<org.babblelang.analysis.model.TensorShape.DimExpr> sym = info.effectiveSymDims();
            if (sym != null && sym.size() >= 2 && TensorSymbolicShape.hasKnownNonDynDims(sym)) {
                long outElems = TensorSymbolicShape.estimatedElementCount(info, FLOP_CAP);
                long kEst =
                        info.contractedDim() > 0
                                ? info.contractedDim()
                                : TensorSymbolicShape.SYM_DIM_ESTIMATE;
                if (outElems > 0) {
                    return base + (int) Math.min(FLOP_CAP, satMul(outElems, kEst));
                }
            }
        }
        return base;
    }

    private static int stridedPenalty(ENode node, ENode[] childNodes) {
        if (childNodes == null || childNodes.length == 0 || !isComputeOp(node.op())) {
            return 0;
        }
        int nonContigInputs = 0;
        for (ENode child : childNodes) {
            if (isNonContiguousViewOp(child.op())) {
                nonContigInputs++;
            } else {
                TensorInfo ci = TensorRuleSupport.infoOf(child);
                if (ci != null && !ci.contiguous() && child.op() != ENode.Op.OPAQUE) {
                    nonContigInputs++;
                }
            }
        }
        if (nonContigInputs == 0) {
            return 0;
        }
        TensorInfo info = TensorRuleSupport.infoOf(node);
        long elems = TensorSymbolicShape.estimatedElementCount(info, ELEM_CAP);
        int perInput = elems > 0 ? Math.max(4, (int) Math.min(25_000L, elems / 2L)) : 12;
        return satAdd(0, perInput * nonContigInputs);
    }

    private static boolean isComputeOp(ENode.Op op) {
        return switch (op) {
            case TENSOR_NEG,
                    TENSOR_ABS,
                    TENSOR_EXP,
                    TENSOR_LOG,
                    TENSOR_SQRT,
                    TENSOR_RSQRT,
                    TENSOR_SIN,
                    TENSOR_COS,
                    TENSOR_TANH,
                    TENSOR_SILU,
                    TENSOR_SIGMOID,
                    TENSOR_GELU,
                    TENSOR_CAST,
                    TENSOR_CLAMP,
                    TENSOR_ADD,
                    TENSOR_SUB,
                    TENSOR_MUL,
                    TENSOR_DIV,
                    TENSOR_MAX,
                    TENSOR_MIN,
                    TENSOR_POW,
                    TENSOR_SUM,
                    TENSOR_MEAN,
                    TENSOR_RMAX,
                    TENSOR_RMIN,
                    TENSOR_PROD ->
                    true;
            default -> false;
        };
    }

    private static boolean isNonContiguousViewOp(ENode.Op op) {
        return op == ENode.Op.TENSOR_TRANSPOSE
                || op == ENode.Op.TENSOR_PERMUTE
                || op == ENode.Op.TENSOR_BROADCAST
                || op == ENode.Op.TENSOR_SLICE;
    }

    private static long satMul(long a, long b) {
        if (a <= 0 || b <= 0) {
            return 0L;
        }
        if (a > FLOP_CAP / b) {
            return FLOP_CAP;
        }
        return a * b;
    }

    private static int satAdd(int a, int b) {
        return Math.min(1_000_000, a + b);
    }
}
