package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import org.babblelang.analysis.DimAlgebra;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorCallPlan.OpKind;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.ir.egraph.EGraph;
import org.babblelang.ir.egraph.ENode;
import org.babblelang.ir.egraph.TensorRules.TensorInfo;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.opt.HirPurity;
import org.babblelang.opt.HirRewriter;

/**
 * Soundness-checked HIR-to-{@link EGraph} lifter for {@code -O2} {@link TensorOptPass} ({@code
 * BIP076-D3}, {@code BIP076-P3}).
 *
 * <p>Lifts straight-line tensor computation segments (including multi-{@code def} chains such as
 * {@code applyNormBatch} and multi-statement softmax) and standalone tensor expressions into the
 * {@code TENSOR_*} E-node dialect while keeping multi-use heavy producers ({@code MATMUL}, {@code
 * NORM}, {@code SOFTMAX}, multi-use {@code REDUCE}) as opaque {@link HirExpr.VarRead} leaves.
 */
final class HirTensorLifter {
    enum StepKind {
        PRESERVED_OPAQUE_DEF,
        LIFTED_DEF,
        TAIL_EXPR,
        TAIL_RETURN
    }

    record SegmentStep(
            StepKind kind,
            int stmtIndex,
            HirExpr originalStmt,
            HirExpr.Def defNode,
            int classId,
            boolean liveRoot) {}

    static final class LiftedSegment {
        final EGraph graph;
        final int startIdx;
        final int endIdx;
        final List<SegmentStep> steps;
        final List<Integer> liveRootClassIds;
        final Map<String, HirExpr> leaves;
        final Map<ENode, HirExpr.TensorOp> origOps;

        LiftedSegment(
                EGraph graph,
                int startIdx,
                int endIdx,
                List<SegmentStep> steps,
                List<Integer> liveRootClassIds,
                Map<String, HirExpr> leaves,
                Map<ENode, HirExpr.TensorOp> origOps) {
            this.graph = graph;
            this.startIdx = startIdx;
            this.endIdx = endIdx;
            this.steps = steps;
            this.liveRootClassIds = liveRootClassIds;
            this.leaves = leaves;
            this.origOps = origOps;
        }
    }

    static final class LiftedExpr {
        final EGraph graph;
        final int rootId;
        final Map<String, HirExpr> leaves;
        final Map<ENode, HirExpr.TensorOp> origOps;

        LiftedExpr(
                EGraph graph,
                int rootId,
                Map<String, HirExpr> leaves,
                Map<ENode, HirExpr.TensorOp> origOps) {
            this.graph = graph;
            this.rootId = rootId;
            this.leaves = leaves;
            this.origOps = origOps;
        }
    }

    private final HirModule module;
    private final Map<Integer, TensorInfo> paramInfos = new HashMap<>();

    HirTensorLifter(HirModule module, HirFunction fn) {
        this.module = module;
        if (fn != null) {
            for (HirParam p : fn.params()) {
                if (p.var() != null && p.checkedType() != null) {
                    TensorInfo ti = parseTensorDescriptor(p.checkedType());
                    if (ti != null) {
                        paramInfos.put(p.var().id(), ti);
                    }
                }
            }
        }
    }

    /**
     * Attempts to lift a maximal straight-line tensor segment starting at {@code stmts.get(start)}.
     */
    LiftedSegment tryLiftSegment(List<HirExpr> stmts, int start) {
        Map<Integer, Integer> totalUses = countVarReadsInList(stmts);
        Set<Integer> mutated = collectMutatedVars(stmts);

        EGraph graph = new EGraph();
        Map<String, HirExpr> leaves = new LinkedHashMap<>();
        Map<Integer, String> leafKeys = new HashMap<>();
        Map<ENode, HirExpr.TensorOp> origOps = new HashMap<>();
        Map<Integer, TensorInfo> varInfos = new HashMap<>(paramInfos);
        Map<Integer, Integer> varToClass = new HashMap<>();
        Map<Integer, Integer> inlinedUses = new HashMap<>();
        int[] nextOpaque = {0};

        List<SegmentStep> rawSteps = new ArrayList<>();
        int idx = start;
        boolean sawLiftableTensor = false;

        while (idx < stmts.size()) {
            HirExpr stmt = stmts.get(idx);
            if (containsLiterally(stmt)) {
                break;
            }
            if (stmt instanceof HirExpr.Def d && d.var() != null && d.value() != null) {
                int vid = d.var().id();
                TensorInfo rhsInfo = inferTensorInfo(d.value(), varInfos);
                if (rhsInfo != null) {
                    varInfos.put(vid, rhsInfo);
                }
                int uses = totalUses.getOrDefault(vid, 0);
                boolean inlineable =
                        !mutated.contains(vid)
                                && !d.var().cell()
                                && !d.var().isCaptured()
                                && isLiftableExpr(d.value())
                                && !isMultiUseHeavyProducer(d.value(), uses);
                if (inlineable) {
                    // Do not inline MATMUL/MATMUL_ACCUM across intervening defs to preserve
                    // exact exception order on sibling matmuls.
                    if (isMatmulOp(d.value()) && !canInlineMatmulSafely(stmts, idx, vid, uses)) {
                        if (!rawSteps.isEmpty()) {
                            break;
                        }
                        return null;
                    }
                    int cid =
                            liftExpr(
                                    d.value(),
                                    graph,
                                    leaves,
                                    leafKeys,
                                    origOps,
                                    varInfos,
                                    varToClass,
                                    inlinedUses,
                                    nextOpaque);
                    varToClass.put(vid, cid);
                    rawSteps.add(new SegmentStep(StepKind.LIFTED_DEF, idx, stmt, d, cid, false));
                    sawLiftableTensor = true;
                    idx++;
                    continue;
                }
                if (isPureNothrowIntervening(d.value())) {
                    rawSteps.add(
                            new SegmentStep(StepKind.PRESERVED_OPAQUE_DEF, idx, stmt, d, -1, true));
                    idx++;
                    continue;
                }
                break;
            }
            if (idx == stmts.size() - 1) {
                if (stmt instanceof HirExpr.Return r
                        && r.value() != null
                        && isLiftableExpr(r.value())) {
                    int cid =
                            liftExpr(
                                    r.value(),
                                    graph,
                                    leaves,
                                    leafKeys,
                                    origOps,
                                    varInfos,
                                    varToClass,
                                    inlinedUses,
                                    nextOpaque);
                    rawSteps.add(new SegmentStep(StepKind.TAIL_RETURN, idx, stmt, null, cid, true));
                    sawLiftableTensor = true;
                    idx++;
                } else if (isLiftableExpr(stmt)) {
                    int cid =
                            liftExpr(
                                    stmt,
                                    graph,
                                    leaves,
                                    leafKeys,
                                    origOps,
                                    varInfos,
                                    varToClass,
                                    inlinedUses,
                                    nextOpaque);
                    rawSteps.add(new SegmentStep(StepKind.TAIL_EXPR, idx, stmt, null, cid, true));
                    sawLiftableTensor = true;
                    idx++;
                }
            }
            break;
        }

        if (!sawLiftableTensor || rawSteps.isEmpty()) {
            return null;
        }
        // Trim trailing PRESERVED_OPAQUE_DEF steps that belong after the last lifted step
        int lastLifted = -1;
        for (int i = 0; i < rawSteps.size(); i++) {
            if (rawSteps.get(i).kind() != StepKind.PRESERVED_OPAQUE_DEF) {
                lastLifted = i;
            }
        }
        if (lastLifted < 0) {
            return null;
        }
        List<SegmentStep> steps = new ArrayList<>(rawSteps.subList(0, lastLifted + 1));
        int endIdx = steps.get(steps.size() - 1).stmtIndex();

        // Determine which LIFTED_DEF steps must remain live roots:
        // - any Def whose var has uses outside the lifted expressions (e.g. external stmts or
        //   preserved opaque defs), or
        // - any Def with 0 total uses (conservative: preserve potential TensorShapeException).
        List<Integer> liveRootClassIds = new ArrayList<>();
        for (int i = 0; i < steps.size(); i++) {
            SegmentStep st = steps.get(i);
            if (st.kind() == StepKind.LIFTED_DEF) {
                int vid = st.defNode().var().id();
                int total = totalUses.getOrDefault(vid, 0);
                int inlined = inlinedUses.getOrDefault(vid, 0);
                boolean live = (total == 0) || (inlined < total);
                if (live) {
                    steps.set(
                            i,
                            new SegmentStep(
                                    st.kind(),
                                    st.stmtIndex(),
                                    st.originalStmt(),
                                    st.defNode(),
                                    st.classId(),
                                    true));
                    liveRootClassIds.add(st.classId());
                }
            } else if (st.kind() == StepKind.TAIL_EXPR || st.kind() == StepKind.TAIL_RETURN) {
                liveRootClassIds.add(st.classId());
            }
        }
        if (liveRootClassIds.isEmpty()) {
            return null;
        }
        return new LiftedSegment(
                graph,
                start,
                endIdx,
                List.copyOf(steps),
                List.copyOf(liveRootClassIds),
                leaves,
                origOps);
    }

    /**
     * Lifts a single standalone expression containing at least one liftable {@link
     * HirExpr.TensorOp}.
     */
    LiftedExpr tryLiftExpr(HirExpr expr) {
        if (expr == null || containsLiterally(expr) || !isLiftableExpr(expr)) {
            return null;
        }
        EGraph graph = new EGraph();
        Map<String, HirExpr> leaves = new LinkedHashMap<>();
        Map<Integer, String> leafKeys = new HashMap<>();
        Map<ENode, HirExpr.TensorOp> origOps = new HashMap<>();
        Map<Integer, TensorInfo> varInfos = new HashMap<>(paramInfos);
        int rootId =
                liftExpr(
                        expr,
                        graph,
                        leaves,
                        leafKeys,
                        origOps,
                        varInfos,
                        Map.of(),
                        new HashMap<>(),
                        new int[] {0});
        return new LiftedExpr(graph, rootId, leaves, origOps);
    }

    // ---------------------------------------------------------------- lifting expressions

    private int liftExpr(
            HirExpr raw,
            EGraph graph,
            Map<String, HirExpr> leaves,
            Map<Integer, String> leafKeys,
            Map<ENode, HirExpr.TensorOp> origOps,
            Map<Integer, TensorInfo> varInfos,
            Map<Integer, Integer> varToClass,
            Map<Integer, Integer> inlinedUses,
            int[] nextOpaque) {
        if (raw instanceof HirExpr.Const c
                && (c.meta().kind().isNumeric() || c.value() == null)
                && c.meta().checkedType() == null) {
            return graph.add(ENode.constVal(c.value(), c.meta().kind()));
        }
        if (raw instanceof HirExpr.VarRead vr && vr.meta().checkedType() == null) {
            Integer existingClass = varToClass.get(vr.var().id());
            if (existingClass != null) {
                inlinedUses.merge(vr.var().id(), 1, Integer::sum);
                return existingClass;
            }
            String key = leafKeys.computeIfAbsent(vr.var().id(), k -> "v#" + vr.var().id());
            leaves.putIfAbsent(key, raw);
            TensorInfo ti = varInfos.get(vr.var().id());
            return graph.add(ENode.opaqueWithLiteral(key, vr.meta().kind(), ti));
        }
        if (raw instanceof HirExpr.TensorOp to && to.meta().checkedType() == null) {
            ENode node =
                    tryBuildTensorENode(
                            to,
                            graph,
                            leaves,
                            leafKeys,
                            origOps,
                            varInfos,
                            varToClass,
                            inlinedUses,
                            nextOpaque);
            if (node != null) {
                origOps.putIfAbsent(node, to);
                return graph.add(node);
            }
        }
        // Opaque fallback leaf
        String key = "$op#" + (nextOpaque[0]++);
        leaves.put(key, raw);
        TensorInfo ti = inferTensorInfo(raw, varInfos);
        return graph.add(ENode.opaqueWithLiteral(key, raw.meta().kind(), ti));
    }

    private ENode tryBuildTensorENode(
            HirExpr.TensorOp to,
            EGraph graph,
            Map<String, HirExpr> leaves,
            Map<Integer, String> leafKeys,
            Map<ENode, HirExpr.TensorOp> origOps,
            Map<Integer, TensorInfo> varInfos,
            Map<Integer, Integer> varToClass,
            Map<Integer, Integer> inlinedUses,
            int[] nextOpaque) {
        TensorCallPlan p = to.plan();
        if (p == null) {
            return null;
        }
        String dtype = p.dtypeName();
        List<Integer> dims = extractStaticDims(p.targetShape());
        switch (p.kind()) {
            case OP_UNARY -> {
                ENode.Op uop = mapUnaryOp(p.opDetail());
                if (uop == null || to.target() == null) return null;
                int child =
                        liftExpr(
                                to.target(),
                                graph,
                                leaves,
                                leafKeys,
                                origOps,
                                varInfos,
                                varToClass,
                                inlinedUses,
                                nextOpaque);
                return ENode.tensor(uop, TensorInfo.elementwise(dtype, dims, false), child);
            }
            case OP_BINARY -> {
                ENode.Op bop = mapBinaryOp(p.opDetail());
                if (bop == null || to.target() == null || to.args().size() != 1) return null;
                int l =
                        liftExpr(
                                to.target(),
                                graph,
                                leaves,
                                leafKeys,
                                origOps,
                                varInfos,
                                varToClass,
                                inlinedUses,
                                nextOpaque);
                int r =
                        liftExpr(
                                to.args().get(0),
                                graph,
                                leaves,
                                leafKeys,
                                origOps,
                                varInfos,
                                varToClass,
                                inlinedUses,
                                nextOpaque);
                boolean customBc =
                        !p.scalarOnLeft()
                                && !p.scalarOnRight()
                                && (p.leftBroadcastMap() != null || p.rightBroadcastMap() != null);
                return ENode.tensor(bop, TensorInfo.elementwise(dtype, dims, customBc), l, r);
            }
            case OP_REDUCE -> {
                ENode.Op rop = mapReduceOp(p.opDetail());
                if (rop == null || to.target() == null) return null;
                int child =
                        liftExpr(
                                to.target(),
                                graph,
                                leaves,
                                leafKeys,
                                origOps,
                                varInfos,
                                varToClass,
                                inlinedUses,
                                nextOpaque);
                return ENode.tensor(
                        rop,
                        TensorInfo.reduction(
                                dtype, dims, toAxisList(p.resolvedAxes()), p.keepDims()),
                        child);
            }
            case VIEW_TRANSPOSE -> {
                if (to.target() == null
                        || p.resolvedAxes() == null
                        || p.resolvedAxes().length != 2) {
                    return null;
                }
                int child =
                        liftExpr(
                                to.target(),
                                graph,
                                leaves,
                                leafKeys,
                                origOps,
                                varInfos,
                                varToClass,
                                inlinedUses,
                                nextOpaque);
                return ENode.tensor(
                        ENode.Op.TENSOR_TRANSPOSE,
                        TensorInfo.view(dtype, dims, toAxisList(p.resolvedAxes())),
                        child);
            }
            case VIEW_PERMUTE -> {
                if (to.target() == null || p.resolvedAxes() == null) return null;
                int child =
                        liftExpr(
                                to.target(),
                                graph,
                                leaves,
                                leafKeys,
                                origOps,
                                varInfos,
                                varToClass,
                                inlinedUses,
                                nextOpaque);
                return ENode.tensor(
                        ENode.Op.TENSOR_PERMUTE,
                        TensorInfo.view(dtype, dims, toAxisList(p.resolvedAxes())),
                        child);
            }
            case VIEW_RESHAPE -> {
                if (to.target() == null || !isStaticPositiveShape(dims)) return null;
                int child =
                        liftExpr(
                                to.target(),
                                graph,
                                leaves,
                                leafKeys,
                                origOps,
                                varInfos,
                                varToClass,
                                inlinedUses,
                                nextOpaque);
                return ENode.tensor(
                        ENode.Op.TENSOR_RESHAPE, TensorInfo.view(dtype, dims, List.of()), child);
            }
            case VIEW_UNSQUEEZE -> {
                if (to.target() == null
                        || p.resolvedAxes() == null
                        || p.resolvedAxes().length != 1) {
                    return null;
                }
                int child =
                        liftExpr(
                                to.target(),
                                graph,
                                leaves,
                                leafKeys,
                                origOps,
                                varInfos,
                                varToClass,
                                inlinedUses,
                                nextOpaque);
                return ENode.tensor(
                        ENode.Op.TENSOR_UNSQUEEZE,
                        TensorInfo.view(dtype, dims, toAxisList(p.resolvedAxes())),
                        child);
            }
            case VIEW_SQUEEZE -> {
                if (to.target() == null
                        || p.resolvedAxes() == null
                        || p.resolvedAxes().length != 1) {
                    return null;
                }
                int child =
                        liftExpr(
                                to.target(),
                                graph,
                                leaves,
                                leafKeys,
                                origOps,
                                varInfos,
                                varToClass,
                                inlinedUses,
                                nextOpaque);
                return ENode.tensor(
                        ENode.Op.TENSOR_SQUEEZE,
                        TensorInfo.view(dtype, dims, toAxisList(p.resolvedAxes())),
                        child);
            }
            case OP_MATMUL, OP_MATMUL_ACCUM -> {
                if (to.target() == null || to.args().size() != 1) return null;
                int lhs =
                        liftExpr(
                                to.target(),
                                graph,
                                leaves,
                                leafKeys,
                                origOps,
                                varInfos,
                                varToClass,
                                inlinedUses,
                                nextOpaque);
                int rhs =
                        liftExpr(
                                to.args().get(0),
                                graph,
                                leaves,
                                leafKeys,
                                origOps,
                                varInfos,
                                varToClass,
                                inlinedUses,
                                nextOpaque);
                TensorInfo lhsInfo = inferTensorInfo(to.target(), varInfos);
                int contractedDim =
                        (lhsInfo != null
                                        && lhsInfo.dims() != null
                                        && lhsInfo.dims().size() == 2
                                        && lhsInfo.dims().get(1) > 0)
                                ? lhsInfo.dims().get(1)
                                : -1;
                return ENode.tensor(
                        ENode.Op.TENSOR_MATMUL,
                        TensorInfo.matmul(dtype, dims, p.accumDtypeName(), contractedDim),
                        lhs,
                        rhs);
            }
            default -> {
                return null;
            }
        }
    }

    // ---------------------------------------------------------------- predicates & info inference

    static boolean isLiftableExpr(HirExpr e) {
        if (!(e instanceof HirExpr.TensorOp to)
                || to.plan() == null
                || e.meta().checkedType() != null) {
            return false;
        }
        TensorCallPlan p = to.plan();
        return switch (p.kind()) {
            case OP_UNARY -> mapUnaryOp(p.opDetail()) != null;
            case OP_BINARY -> mapBinaryOp(p.opDetail()) != null;
            case OP_REDUCE -> mapReduceOp(p.opDetail()) != null;
            case VIEW_TRANSPOSE -> p.resolvedAxes() != null && p.resolvedAxes().length == 2;
            case VIEW_PERMUTE -> p.resolvedAxes() != null;
            case VIEW_RESHAPE -> isStaticPositiveShape(extractStaticDims(p.targetShape()));
            case VIEW_UNSQUEEZE, VIEW_SQUEEZE ->
                    p.resolvedAxes() != null && p.resolvedAxes().length == 1;
            case OP_MATMUL, OP_MATMUL_ACCUM -> true;
            default -> false;
        };
    }

    private static boolean isMultiUseHeavyProducer(HirExpr e, int uses) {
        if (uses <= 1 || !(e instanceof HirExpr.TensorOp to) || to.plan() == null) {
            return false;
        }
        return switch (to.plan().kind()) {
            case OP_MATMUL,
                    OP_MATMUL_ACCUM,
                    OP_RMS_NORM,
                    OP_RMS_NORM_DIV,
                    OP_LAYER_NORM,
                    OP_SOFTMAX ->
                    true;
            default -> false;
        };
    }

    private static boolean isMatmulOp(HirExpr e) {
        return e instanceof HirExpr.TensorOp to
                && to.plan() != null
                && (to.plan().kind() == OpKind.OP_MATMUL
                        || to.plan().kind() == OpKind.OP_MATMUL_ACCUM);
    }

    private boolean canInlineMatmulSafely(List<HirExpr> stmts, int defIdx, int vid, int uses) {
        if (uses != 1) {
            return false;
        }
        for (int j = defIdx + 1; j < stmts.size(); j++) {
            HirExpr s = stmts.get(j);
            if (s instanceof HirExpr.Def d && d.value() != null) {
                if (isMatmulOp(d.value())
                        && ((HirExpr.TensorOp) d.value()).target() instanceof HirExpr.VarRead vr
                        && vr.var().id() == vid) {
                    return true;
                }
                if (HirPurity.isPureNothrowTerminating(d.value(), module)) {
                    continue;
                }
                return false;
            }
            if (j == stmts.size() - 1) {
                HirExpr rhs = s instanceof HirExpr.Return r ? r.value() : s;
                if (isMatmulOp(rhs)
                        && ((HirExpr.TensorOp) rhs).target() instanceof HirExpr.VarRead vr
                        && vr.var().id() == vid) {
                    return true;
                }
            }
            return false;
        }
        return false;
    }

    private TensorInfo inferTensorInfo(HirExpr expr, Map<Integer, TensorInfo> varInfos) {
        if (expr == null) {
            return null;
        }
        if (expr instanceof HirExpr.VarRead vr) {
            return varInfos.get(vr.var().id());
        }
        if (expr instanceof HirExpr.TensorOp to && to.plan() != null) {
            return TensorInfo.leaf(
                    to.plan().dtypeName(), extractStaticDims(to.plan().targetShape()));
        }
        if (expr instanceof HirExpr.If iff) {
            TensorInfo t = inferTensorInfo(iff.thenBranch(), varInfos);
            if (t != null) return t;
            return inferTensorInfo(iff.elseBranch(), varInfos);
        }
        if (expr instanceof HirExpr.Block blk && !blk.statements().isEmpty()) {
            return inferTensorInfo(blk.statements().get(blk.statements().size() - 1), varInfos);
        }
        return null;
    }

    private static TensorInfo parseTensorDescriptor(String desc) {
        if (desc == null || !desc.startsWith("tensor|")) {
            return null;
        }
        int lastPipe = desc.lastIndexOf('|');
        if (lastPipe < 0) return null;
        String payload = desc.substring(lastPipe + 1);
        String[] parts = payload.split(":", -1);
        if (parts.length < 2) return null;
        String dt = "*".equals(parts[0]) ? null : parts[0];
        int rank = Integer.parseInt(parts[1]);
        if (rank < 0) {
            return TensorInfo.leaf(dt, null);
        }
        List<Integer> dims = new ArrayList<>(rank);
        if (parts.length >= 3 && !parts[2].isEmpty()) {
            for (String ds : parts[2].split(",", -1)) {
                dims.add(Integer.parseInt(ds));
            }
        } else {
            for (int i = 0; i < rank; i++) {
                dims.add(-1);
            }
        }
        return TensorInfo.leaf(dt, dims);
    }

    private static List<Integer> extractStaticDims(TensorShape shape) {
        if (shape == null || !shape.isFixedRank()) {
            return null;
        }
        List<Integer> dims = new ArrayList<>(shape.fixedRank());
        for (ShapeItem item : shape.items()) {
            if (item instanceof ShapeItem.Axis ax) {
                OptionalLong c = DimAlgebra.tryConstEval(ax.dim());
                dims.add(c.isPresent() && c.getAsLong() >= 0 ? (int) c.getAsLong() : -1);
            } else {
                return null;
            }
        }
        return dims;
    }

    private static List<Integer> toAxisList(int[] axes) {
        if (axes == null || axes.length == 0) {
            return List.of();
        }
        List<Integer> list = new ArrayList<>(axes.length);
        for (int a : axes) {
            list.add(a);
        }
        return list;
    }

    private boolean isPureNothrowIntervening(HirExpr expr) {
        if (expr == null) {
            return true;
        }
        if (HirPurity.isPureNothrowTerminating(expr, module)) {
            return true;
        }
        if (expr.meta().checkedType() != null) {
            return false;
        }
        if (expr instanceof HirExpr.If cond) {
            return isPureNothrowIntervening(cond.cond())
                    && isPureNothrowIntervening(cond.thenBranch())
                    && isPureNothrowIntervening(cond.elseBranch());
        }
        if (expr instanceof HirExpr.TensorOp to
                && to.plan().kind() == OpKind.OP_BINARY
                && (to.plan().scalarOnLeft() || to.plan().scalarOnRight())) {
            String dt = to.plan().dtypeName();
            String op = to.plan().opDetail();
            return ("float".equals(dt) || "double".equals(dt))
                    && ("ADD".equals(op) || "SUB".equals(op) || "MUL".equals(op))
                    && isPureNothrowIntervening(to.target())
                    && to.args().size() == 1
                    && isPureNothrowIntervening(to.args().get(0));
        }
        return false;
    }

    private static boolean isStaticPositiveShape(List<Integer> dims) {
        if (dims == null || dims.isEmpty()) return false;
        for (int d : dims) {
            if (d <= 0) return false;
        }
        return true;
    }

    static ENode.Op mapUnaryOp(String detail) {
        if (detail == null) return null;
        return switch (detail) {
            case "NEG" -> ENode.Op.TENSOR_NEG;
            case "EXP" -> ENode.Op.TENSOR_EXP;
            case "LOG" -> ENode.Op.TENSOR_LOG;
            case "SQRT" -> ENode.Op.TENSOR_SQRT;
            case "RSQRT" -> ENode.Op.TENSOR_RSQRT;
            case "ABS" -> ENode.Op.TENSOR_ABS;
            case "SILU" -> ENode.Op.TENSOR_SILU;
            case "SIGMOID" -> ENode.Op.TENSOR_SIGMOID;
            case "GELU" -> ENode.Op.TENSOR_GELU;
            default -> null;
        };
    }

    static ENode.Op mapBinaryOp(String detail) {
        if (detail == null) return null;
        return switch (detail) {
            case "ADD" -> ENode.Op.TENSOR_ADD;
            case "SUB" -> ENode.Op.TENSOR_SUB;
            case "MUL" -> ENode.Op.TENSOR_MUL;
            case "DIV" -> ENode.Op.TENSOR_DIV;
            case "MAX" -> ENode.Op.TENSOR_MAX;
            case "MIN" -> ENode.Op.TENSOR_MIN;
            default -> null;
        };
    }

    static ENode.Op mapReduceOp(String detail) {
        if (detail == null) return null;
        return switch (detail) {
            case "SUM" -> ENode.Op.TENSOR_SUM;
            case "MEAN" -> ENode.Op.TENSOR_MEAN;
            case "MAX" -> ENode.Op.TENSOR_RMAX;
            default -> null;
        };
    }

    private static Map<Integer, Integer> countVarReadsInList(List<HirExpr> stmts) {
        Map<Integer, Integer> counts = new HashMap<>();
        for (HirExpr s : stmts) {
            walkReads(s, counts);
        }
        return counts;
    }

    private static void walkReads(HirExpr expr, Map<Integer, Integer> counts) {
        if (expr == null) return;
        if (expr instanceof HirExpr.VarRead vr) {
            counts.merge(vr.var().id(), 1, Integer::sum);
            return;
        }
        HirRewriter.rewriteChildren(
                expr,
                c -> {
                    walkReads(c, counts);
                    return c;
                });
    }

    private static Set<Integer> collectMutatedVars(List<HirExpr> stmts) {
        Set<Integer> mutated = new HashSet<>();
        for (HirExpr s : stmts) {
            walkMutated(s, mutated);
        }
        return mutated;
    }

    private static void walkMutated(HirExpr expr, Set<Integer> mutated) {
        if (expr == null) return;
        if (expr instanceof HirExpr.VarAssign va) {
            mutated.add(va.var().id());
        }
        HirRewriter.rewriteChildren(
                expr,
                c -> {
                    walkMutated(c, mutated);
                    return c;
                });
    }

    private static boolean containsLiterally(HirExpr expr) {
        if (expr == null) return false;
        if (expr instanceof HirExpr.Literally) return true;
        boolean[] found = {false};
        HirRewriter.rewriteChildren(
                expr,
                c -> {
                    if (!found[0] && containsLiterally(c)) {
                        found[0] = true;
                    }
                    return c;
                });
        return found[0];
    }
}
