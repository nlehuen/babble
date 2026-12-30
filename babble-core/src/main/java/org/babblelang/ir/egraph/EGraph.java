package org.babblelang.ir.egraph;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.common.TestOnly;

/**
 * Compact, zero-dependency pure-expression E-graph with union-find, hash-consing,
 * congruence-closure rebuilding, eager constant-folding e-class analysis, bounded equality
 * saturation, and cost-based extraction ({@code BIP027-D1}).
 */
public final class EGraph implements EGraphView {
    /** Algebraic properties attached to pure call symbols ({@link ENode.Op#CALL}). */
    public record CallProps(
            boolean idempotent,
            boolean associative,
            boolean commutative,
            boolean involution,
            boolean monotone,
            boolean injective) {
        public static final CallProps NONE =
                new CallProps(false, false, false, false, false, false);
    }

    /**
     * Monotonic child-weighted cost model for bottom-up {@link #extract(int, CostModel)} ({@code
     * BIP042-D3}).
     */
    @FunctionalInterface
    public interface CostModel {
        int cost(ENode node, int[] childCosts);
    }

    /**
     * Child-node-aware monotonic cost model inspecting both chosen child {@link ENode}s and their
     * costs ({@code BIP085-D4}), enabling contiguity/strided-view penalties during extraction.
     */
    @FunctionalInterface
    public interface RichCostModel {
        int cost(ENode node, ENode[] childNodes, int[] childCosts);
    }

    /**
     * One stage of multi-stage equality saturation ({@code BIP085-D4}) separating non-expansive
     * normalizing/fusion rules from expansive rules subject to per-rule exponential match backoff.
     */
    public record Stage(
            List<EGraphView.RewriteRule> normalRules,
            List<EGraphView.RewriteRule> expansiveRules,
            int maxIterations,
            int stageMaxNodes) {
        public Stage {
            normalRules = normalRules != null ? List.copyOf(normalRules) : List.of();
            expansiveRules = expansiveRules != null ? List.copyOf(expansiveRules) : List.of();
        }
    }

    /** Extracted minimum-cost expression tree. */
    public record ExtractedTree(ENode node, List<ExtractedTree> children) {}

    /** Extracted minimum-cost expression DAG preserving canonical e-class IDs for CSE. */
    public record ExtractedDag(int classId, ENode node, List<ExtractedDag> children) {}

    private final List<Integer> parent = new ArrayList<>();
    private final List<Set<ENode>> classes = new ArrayList<>();
    private final List<List<ParentEdge>> parents = new ArrayList<>();
    private final Map<ENode, Integer> hashcons = new HashMap<>();
    private final Map<Integer, ENode> constOf = new HashMap<>();
    private final Map<Integer, IntBounds> boundsOf = new HashMap<>();
    private final Set<Integer> reflexiveEqClasses = new HashSet<>();
    private final Set<Integer> nonNullClasses = new HashSet<>();
    private final Set<Integer> nonDroppableClasses = new HashSet<>();
    private final Map<String, CallProps> callProps = new HashMap<>();
    private final Deque<Integer> worklist = new ArrayDeque<>();
    private List<DimConstraint> dimConstraints = List.of();
    private int totalNodes = 0;

    public void setDimConstraints(List<DimConstraint> constraints) {
        this.dimConstraints =
                constraints == null || constraints.isEmpty() ? List.of() : List.copyOf(constraints);
    }

    @Override
    public List<DimConstraint> dimConstraints() {
        return dimConstraints;
    }

    private record ParentEdge(ENode node, int classId) {}

    public void registerCallProps(String symbol, CallProps props) {
        if (symbol != null && props != null) {
            callProps.put(symbol, props);
        }
    }

    @Override
    public CallProps callProps(String symbol) {
        return callProps.getOrDefault(symbol, CallProps.NONE);
    }

    @TestOnly
    public int totalNodes() {
        return totalNodes;
    }

    @Override
    public int find(int id) {
        int root = id;
        while (parent.get(root) != root) {
            root = parent.get(root);
        }
        int cur = id;
        while (cur != root) {
            int next = parent.get(cur);
            parent.set(cur, root);
            cur = next;
        }
        return root;
    }

    public boolean areEquivalent(int a, int b) {
        return find(a) == find(b);
    }

    @Override
    public ENode constantOf(int classId) {
        return constOf.get(find(classId));
    }

    /** Records inferred {@link IntBounds} on {@code classId} (intersected if already present). */
    public void recordBounds(int classId, IntBounds bounds) {
        if (bounds == null) {
            return;
        }
        int root = find(classId);
        IntBounds prev = boundsOf.get(root);
        if (prev == null) {
            boundsOf.put(root, bounds);
        } else {
            IntBounds met = IntBounds.meet(prev, bounds);
            if (met != null) {
                boundsOf.put(root, met);
            }
        }
    }

    /** Returns known {@link IntBounds} for {@code classId} (or exact bounds if integral const). */
    @Override
    public IntBounds boundsOf(int classId) {
        int root = find(classId);
        ENode c = constOf.get(root);
        if (c != null) {
            Long v = c.asIntegralLong();
            if (v != null) {
                return IntBounds.exact(v);
            }
        }
        return boundsOf.get(root);
    }

    /**
     * Marks an e-class as having guaranteed reflexive equality (e.g. {@code string} opaque leaves).
     */
    public void markReflexiveEq(int classId) {
        reflexiveEqClasses.add(find(classId));
    }

    /**
     * True when {@code a == a -> true} and {@code a != a -> false} are sound for {@code classId}.
     */
    @Override
    public boolean isReflexiveEq(int classId) {
        return reflexiveEqClasses.contains(find(classId));
    }

    @Override
    public boolean isNonNull(int classId) {
        return nonNullClasses.contains(find(classId));
    }

    @Override
    public boolean isDroppable(int classId) {
        return !nonDroppableClasses.contains(find(classId));
    }

    /**
     * Marks an e-class as an expression that may throw, so that no rule may drop it ({@code
     * BIP096-D4}). Nodes added on top of it inherit the mark.
     */
    public void markNonDroppable(int classId) {
        nonDroppableClasses.add(find(classId));
    }

    @Override
    public int addHelper(ENode node) {
        return add(node);
    }

    @Override
    public Collection<ENode> nodesIn(int classId) {
        return new ArrayList<>(classes.get(find(classId)));
    }

    private ENode canonicalize(ENode node) {
        int n = node.arity();
        if (n == 0) {
            return node;
        }
        int[] kids = new int[n];
        boolean changed = false;
        for (int i = 0; i < n; i++) {
            int c = node.child(i);
            int fc = find(c);
            kids[i] = fc;
            if (fc != c) {
                changed = true;
            }
        }
        return changed ? node.withChildren(kids) : node;
    }

    public int add(ENode raw) {
        ENode node = canonicalize(raw);
        Integer existing = hashcons.get(node);
        if (existing != null) {
            return find(existing);
        }
        int id = parent.size();
        parent.add(id);
        Set<ENode> set = new LinkedHashSet<>();
        set.add(node);
        classes.add(set);
        parents.add(new ArrayList<>());
        hashcons.put(node, id);
        totalNodes++;
        for (int i = 0; i < node.arity(); i++) {
            parents.get(node.child(i)).add(new ParentEdge(node, id));
        }
        if (node.isReflexiveEq()) {
            reflexiveEqClasses.add(id);
        }
        if (node.isGuaranteedNonNull()
                || (node.op() == ENode.Op.CONVERT
                        && node.kind() == PrimitiveKind.NONE
                        && node.arity() == 1
                        && hasPrimitiveNode(node.child(0)))) {
            nonNullClasses.add(id);
        }
        for (int i = 0; i < node.arity(); i++) {
            if (!isDroppable(node.child(i))) {
                nonDroppableClasses.add(id);
                break;
            }
        }
        if (node.isConst()) {
            constOf.put(id, node);
        } else {
            ENode folded = ENodeConstFolder.tryFold(this, node);
            if (folded != null) {
                int constId = add(folded);
                union(id, constId);
            }
        }
        return find(id);
    }

    private boolean hasPrimitiveNode(int classId) {
        for (ENode n : classes.get(find(classId))) {
            if (n.kind().isPrimitive()) {
                return true;
            }
        }
        return false;
    }

    public int union(int id1, int id2) {
        int r1 = find(id1);
        int r2 = find(id2);
        if (r1 == r2) {
            return r1;
        }
        // Keep the larger class as root (preferring the one with a constant if sizes tie).
        if (classes.get(r1).size() < classes.get(r2).size()) {
            int tmp = r1;
            r1 = r2;
            r2 = tmp;
        }
        parent.set(r2, r1);
        classes.get(r1).addAll(classes.get(r2));
        classes.get(r2).clear();
        parents.get(r1).addAll(parents.get(r2));
        parents.get(r2).clear();
        ENode c2 = constOf.remove(r2);
        if (c2 != null && !constOf.containsKey(r1)) {
            constOf.put(r1, c2);
        }
        IntBounds b2 = boundsOf.remove(r2);
        if (b2 != null) {
            IntBounds b1 = boundsOf.get(r1);
            if (b1 == null) {
                boundsOf.put(r1, b2);
            } else {
                IntBounds met = IntBounds.meet(b1, b2);
                if (met != null) {
                    boundsOf.put(r1, met);
                }
            }
        }
        if (reflexiveEqClasses.remove(r2)) {
            reflexiveEqClasses.add(r1);
        }
        if (nonNullClasses.remove(r2)) {
            nonNullClasses.add(r1);
        }
        if (nonDroppableClasses.remove(r2)) {
            nonDroppableClasses.add(r1);
        }
        worklist.add(r1);
        return r1;
    }

    public void rebuild() {
        while (!worklist.isEmpty()) {
            Set<Integer> todo = new LinkedHashSet<>();
            while (!worklist.isEmpty()) {
                todo.add(find(worklist.poll()));
            }
            for (int id : todo) {
                repair(id);
            }
        }
    }

    private void repair(int classId) {
        int root = find(classId);
        List<ParentEdge> edgeList = parents.get(root);
        parents.set(root, new ArrayList<>());
        Map<ENode, Integer> newParents = new LinkedHashMap<>();

        for (ParentEdge edge : edgeList) {
            ENode oldNode = edge.node();
            int oldClass = find(edge.classId());
            hashcons.remove(oldNode);
            ENode canon = canonicalize(oldNode);
            hashcons.put(canon, oldClass);
            if (!canon.equals(oldNode)) {
                Set<ENode> cls = classes.get(oldClass);
                cls.remove(oldNode);
                cls.add(canon);
            }
            Integer prev = newParents.get(canon);
            if (prev != null) {
                union(oldClass, prev);
            }
            newParents.put(canon, find(oldClass));

            if (!constOf.containsKey(find(oldClass))) {
                ENode folded = ENodeConstFolder.tryFold(this, canon);
                if (folded != null) {
                    int constId = add(folded);
                    union(oldClass, constId);
                }
            }
        }

        int finalRoot = find(root);
        List<ParentEdge> targetParents = parents.get(finalRoot);
        for (Map.Entry<ENode, Integer> e : newParents.entrySet()) {
            targetParents.add(new ParentEdge(e.getKey(), find(e.getValue())));
        }
    }

    // ---------------------------------------------------------------- equality saturation

    private record PendingUnion(int a, int b) {}

    private record PendingAdd(int classId, ENode node) {}

    /**
     * Runs equality saturation for at most {@code maxIterations} rounds or until the e-graph
     * reaches {@code maxNodes} e-nodes or hits a fixed point.
     */
    public void saturate(List<EGraphView.RewriteRule> rules, int maxIterations, int maxNodes) {
        rebuild();
        for (int iter = 0; iter < maxIterations && totalNodes < maxNodes; iter++) {
            List<PendingUnion> pendingUnions = new ArrayList<>();
            List<PendingAdd> pendingAdds = new ArrayList<>();
            EGraphView.MatchRecorder recorder =
                    new EGraphView.MatchRecorder() {
                        @Override
                        public void union(int classId, int targetClassId) {
                            if (find(classId) != find(targetClassId)) {
                                pendingUnions.add(new PendingUnion(classId, targetClassId));
                            }
                        }

                        @Override
                        public void addAndUnion(int classId, ENode replacement) {
                            if (totalNodes + pendingAdds.size() < maxNodes) {
                                pendingAdds.add(new PendingAdd(classId, replacement));
                            }
                        }
                    };

            int classCount = parent.size();
            for (int id = 0; id < classCount; id++) {
                if (parent.get(id) != id) {
                    continue;
                }
                List<ENode> snapshot = new ArrayList<>(classes.get(id));
                for (ENode node : snapshot) {
                    for (EGraphView.RewriteRule rule : rules) {
                        rule.apply(this, id, node, recorder);
                        if (totalNodes + pendingAdds.size() >= maxNodes) {
                            break;
                        }
                    }
                }
            }

            boolean changed = false;
            for (PendingUnion pu : pendingUnions) {
                if (find(pu.a()) != find(pu.b())) {
                    union(pu.a(), pu.b());
                    changed = true;
                }
            }
            for (PendingAdd pa : pendingAdds) {
                int before = totalNodes;
                int added = add(pa.node());
                if (totalNodes != before || find(pa.classId()) != find(added)) {
                    union(pa.classId(), added);
                    changed = true;
                }
            }
            rebuild();
            if (!changed) {
                break;
            }
        }
    }

    private static final int BACKOFF_INITIAL_MATCH_LIMIT = 32;

    /**
     * Runs multi-stage equality saturation ({@code BIP085-D4}) with egg-style per-rule exponential
     * match backoff on {@link Stage#expansiveRules()} so associative/commutative expansion cannot
     * starve downstream fusion stages.
     */
    public void saturateStaged(List<Stage> stages, int maxNodes) {
        rebuild();
        for (Stage stage : stages) {
            int stageLimit = Math.min(maxNodes, stage.stageMaxNodes());
            int nExp = stage.expansiveRules().size();
            int[] matchLimits = new int[nExp];
            int[] banLen = new int[nExp];
            int[] banRem = new int[nExp];
            for (int r = 0; r < nExp; r++) {
                matchLimits[r] = BACKOFF_INITIAL_MATCH_LIMIT;
                banLen[r] = 1;
            }
            for (int iter = 0; iter < stage.maxIterations() && totalNodes < stageLimit; iter++) {
                List<PendingUnion> pendingUnions = new ArrayList<>();
                List<PendingAdd> pendingAdds = new ArrayList<>();
                int[] ruleMatches = {0};
                EGraphView.MatchRecorder recorder =
                        new EGraphView.MatchRecorder() {
                            @Override
                            public void union(int classId, int targetClassId) {
                                if (find(classId) != find(targetClassId)) {
                                    pendingUnions.add(new PendingUnion(classId, targetClassId));
                                    ruleMatches[0]++;
                                }
                            }

                            @Override
                            public void addAndUnion(int classId, ENode replacement) {
                                if (totalNodes + pendingAdds.size() < stageLimit) {
                                    pendingAdds.add(new PendingAdd(classId, replacement));
                                    ruleMatches[0]++;
                                }
                            }
                        };

                int classCount = parent.size();
                // 1. Non-expansive rules always run without backoff.
                for (EGraphView.RewriteRule rule : stage.normalRules()) {
                    if (totalNodes + pendingAdds.size() >= stageLimit) {
                        break;
                    }
                    for (int id = 0; id < classCount; id++) {
                        if (parent.get(id) != id) {
                            continue;
                        }
                        List<ENode> snapshot = new ArrayList<>(classes.get(id));
                        for (ENode node : snapshot) {
                            rule.apply(this, id, node, recorder);
                            if (totalNodes + pendingAdds.size() >= stageLimit) {
                                break;
                            }
                        }
                    }
                }
                // 2. Expansive rules run with per-rule exponential match backoff.
                for (int r = 0; r < nExp; r++) {
                    if (totalNodes + pendingAdds.size() >= stageLimit) {
                        break;
                    }
                    if (banRem[r] > 0) {
                        banRem[r]--;
                        continue;
                    }
                    EGraphView.RewriteRule rule = stage.expansiveRules().get(r);
                    ruleMatches[0] = 0;
                    int limit = matchLimits[r];
                    outer:
                    for (int id = 0; id < classCount; id++) {
                        if (parent.get(id) != id) {
                            continue;
                        }
                        List<ENode> snapshot = new ArrayList<>(classes.get(id));
                        for (ENode node : snapshot) {
                            rule.apply(this, id, node, recorder);
                            if (ruleMatches[0] >= limit
                                    || totalNodes + pendingAdds.size() >= stageLimit) {
                                break outer;
                            }
                        }
                    }
                    if (ruleMatches[0] >= limit) {
                        banRem[r] = banLen[r];
                        banLen[r] = Math.min(8, banLen[r] * 2);
                        matchLimits[r] = Math.min(256, matchLimits[r] * 2);
                    }
                }

                boolean changed = false;
                for (PendingUnion pu : pendingUnions) {
                    if (find(pu.a()) != find(pu.b())) {
                        union(pu.a(), pu.b());
                        changed = true;
                    }
                }
                for (PendingAdd pa : pendingAdds) {
                    int before = totalNodes;
                    int added = add(pa.node());
                    if (totalNodes != before || find(pa.classId()) != find(added)) {
                        union(pa.classId(), added);
                        changed = true;
                    }
                }
                rebuild();
                boolean anyBanned = false;
                for (int b : banRem) {
                    if (b > 0) {
                        anyBanned = true;
                        break;
                    }
                }
                if (!changed && !anyBanned) {
                    break;
                }
            }
        }
    }

    // ---------------------------------------------------------------- cost-based extraction

    record BestNode(int cost, ENode node) {}

    /**
     * Extracts the minimum-cost expression tree rooted at {@code rootId} under a monotonic
     * child-weighted {@link CostModel} ({@code BIP042-D3}).
     */
    public ExtractedTree extract(int rootId, CostModel costModel) {
        return extract(rootId, (node, childNodes, childCosts) -> costModel.cost(node, childCosts));
    }

    /**
     * Extracts the minimum-cost expression tree rooted at {@code rootId} under a child-node-aware
     * {@link RichCostModel} ({@code BIP085-D4}).
     */
    public ExtractedTree extract(int rootId, RichCostModel costModel) {
        Map<Integer, BestNode> best = computeBestNodes(costModel);
        return buildTree(find(rootId), best);
    }

    Map<Integer, BestNode> computeBestNodes(CostModel costModel) {
        return computeBestNodes((node, childNodes, childCosts) -> costModel.cost(node, childCosts));
    }

    Map<Integer, BestNode> computeBestNodes(RichCostModel costModel) {
        rebuild();
        Map<Integer, BestNode> best = new HashMap<>();
        boolean changed = true;
        int guard = 0;
        int limit = Math.max(parent.size() * 4, 32);
        while (changed && guard++ < limit) {
            changed = false;
            for (int id = 0; id < parent.size(); id++) {
                if (parent.get(id) != id) {
                    continue;
                }
                for (ENode node : classes.get(id)) {
                    int cost = computeNodeCost(node, best, costModel);
                    if (cost < 0) {
                        continue;
                    }
                    BestNode prev = best.get(id);
                    if (prev == null || isBetter(cost, node, prev.cost(), prev.node())) {
                        best.put(id, new BestNode(cost, node));
                        changed = true;
                    }
                }
            }
        }
        return best;
    }

    private static final ENode[] EMPTY_NODES = new ENode[0];

    private int computeNodeCost(ENode node, Map<Integer, BestNode> best, RichCostModel costModel) {
        int arity = node.arity();
        int[] childCosts = arity == 0 ? EMPTY_COSTS : new int[arity];
        ENode[] childNodes = arity == 0 ? EMPTY_NODES : new ENode[arity];
        for (int i = 0; i < arity; i++) {
            BestNode childBest = best.get(find(node.child(i)));
            if (childBest == null) {
                return -1;
            }
            childCosts[i] = childBest.cost();
            childNodes[i] = childBest.node();
        }
        int total = costModel.cost(node, childNodes, childCosts);
        if (total < 0 || total > 1_000_000) {
            return 1_000_000;
        }
        return total;
    }

    private static final int[] EMPTY_COSTS = new int[0];

    private boolean isBetter(int cost, ENode candidate, int prevCost, ENode prev) {
        if (cost != prevCost) {
            return cost < prevCost;
        }
        // Prefer constants over non-constants, and canonical `x + c` (const on right) over `c + x`.
        if (candidate.isConst() != prev.isConst()) {
            return candidate.isConst();
        }
        if (candidate.arity() == 2 && prev.arity() == 2 && candidate.op() == prev.op()) {
            boolean candConstRight =
                    constantOf(candidate.child(1)) != null
                            && constantOf(candidate.child(0)) == null;
            boolean prevConstRight =
                    constantOf(prev.child(1)) != null && constantOf(prev.child(0)) == null;
            if (candConstRight != prevConstRight) {
                return candConstRight;
            }
        }
        return false;
    }

    private ExtractedTree buildTree(int classId, Map<Integer, BestNode> best) {
        BestNode b = best.get(classId);
        if (b == null) {
            throw new IllegalStateException(
                    "E-class #" + classId + " has no extractable acyclic node");
        }
        ENode node = b.node();
        if (node.arity() == 0) {
            return new ExtractedTree(node, List.of());
        }
        List<ExtractedTree> kids = new ArrayList<>(node.arity());
        for (int i = 0; i < node.arity(); i++) {
            kids.add(buildTree(find(node.child(i)), best));
        }
        return new ExtractedTree(node, kids);
    }

    public static int defaultCost(ENode node) {
        return switch (node.op()) {
            case CONST, ENUM_CONST -> 1;
            case OPAQUE, THIS_REF, NAME_READ -> 2;
            case CONVERT, WIDEN, AS, NARROW, NON_NULL -> 2;
            case NOT, NEG, BIT_NOT -> 3;
            case ADD,
                    SUB,
                    MUL,
                    DIV,
                    FLOOR_DIV,
                    MOD,
                    BIT_AND,
                    BIT_OR,
                    BIT_XOR,
                    SHL,
                    SHR,
                    USHR,
                    STR_ADD,
                    EQ,
                    NEQ,
                    LT,
                    LTE,
                    GT,
                    GTE,
                    AND,
                    OR ->
                    4;
            case ARRAY_LEN, ARRAY_GET, FIELD_GET, JAVA_FIELD_GET, MODULE_EXPORT_GET -> 5;
            case ITE, PIPE_SRC, PIPE_RANGE, PIPE_FOR_EACH -> 5;
            case CALL, PIPE_MAP -> 10;
            case PIPE_TAKE_WHILE -> 12;
            case PIPE_GUARD_RANGE -> 14;
            case PIPE_DISTINCT, PIPE_FOLD_PAIRWISE -> 15;
            case PIPE_FILTER -> 20;
            case PIPE_FOLD -> 30;
            case PIPE_MATERIALIZE -> 200;
            case TENSOR_TRANSPOSE,
                    TENSOR_PERMUTE,
                    TENSOR_RESHAPE,
                    TENSOR_FLATTEN,
                    TENSOR_UNSQUEEZE,
                    TENSOR_SQUEEZE,
                    TENSOR_BROADCAST,
                    TENSOR_SLICE,
                    TENSOR_CONTIGUOUS,
                    TENSOR_NEG,
                    TENSOR_ABS,
                    TENSOR_SIN,
                    TENSOR_COS,
                    TENSOR_TANH,
                    TENSOR_CAST,
                    TENSOR_CLAMP,
                    TENSOR_ADD,
                    TENSOR_SUB,
                    TENSOR_MUL,
                    TENSOR_DIV,
                    TENSOR_MAX,
                    TENSOR_MIN,
                    TENSOR_POW,
                    TENSOR_EXP,
                    TENSOR_LOG,
                    TENSOR_SQRT,
                    TENSOR_RSQRT,
                    TENSOR_SILU,
                    TENSOR_SIGMOID,
                    TENSOR_GELU,
                    TENSOR_RMS_NORM,
                    TENSOR_RMS_NORM_DIV,
                    TENSOR_SOFTMAX,
                    TENSOR_ADD_RMS_NORM,
                    TENSOR_ADD_RMS_NORM_DIV,
                    TENSOR_ADD_LAYER_NORM,
                    TENSOR_MATMUL_NT,
                    TENSOR_MATMUL_TN,
                    TENSOR_MATMUL_BIAS,
                    TENSOR_MATMUL_SCALE,
                    TENSOR_LOG_SOFTMAX,
                    TENSOR_FUSED_ELEM,
                    TENSOR_LAYER_NORM,
                    TENSOR_SUM,
                    TENSOR_MEAN,
                    TENSOR_RMAX,
                    TENSOR_RMIN,
                    TENSOR_PROD,
                    TENSOR_MATMUL,
                    TENSOR_DOT,
                    TENSOR_EINSUM,
                    TENSOR_WHERE,
                    TENSOR_CONCAT,
                    TENSOR_FULL,
                    TENSOR_EYE ->
                    10;
        };
    }
}
