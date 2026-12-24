package org.babblelang.opt.hir;

import static org.babblelang.opt.hir.HirTensorInfoInference.collectFunctionVarInfos;
import static org.babblelang.opt.hir.HirTensorInfoInference.collectMutatedVars;
import static org.babblelang.opt.hir.HirTensorInfoInference.constDouble;
import static org.babblelang.opt.hir.HirTensorInfoInference.constInt;
import static org.babblelang.opt.hir.HirTensorInfoInference.containsLiterally;
import static org.babblelang.opt.hir.HirTensorInfoInference.countVarReadsInList;
import static org.babblelang.opt.hir.HirTensorInfoInference.extractConstFill;
import static org.babblelang.opt.hir.HirTensorInfoInference.extractStaticDims;
import static org.babblelang.opt.hir.HirTensorInfoInference.firstInfo;
import static org.babblelang.opt.hir.HirTensorInfoInference.inferTensorInfo;
import static org.babblelang.opt.hir.HirTensorInfoInference.isBroadcastCompatible;
import static org.babblelang.opt.hir.HirTensorInfoInference.isClassNothrow;
import static org.babblelang.opt.hir.HirTensorInfoInference.isStaticPositiveShape;
import static org.babblelang.opt.hir.HirTensorInfoInference.mapBinaryOp;
import static org.babblelang.opt.hir.HirTensorInfoInference.mapReduceOp;
import static org.babblelang.opt.hir.HirTensorInfoInference.mapUnaryOp;
import static org.babblelang.opt.hir.HirTensorInfoInference.product;
import static org.babblelang.opt.hir.HirTensorInfoInference.toAxisList;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorCallPlan.OpKind;
import org.babblelang.ir.egraph.EGraph;
import org.babblelang.ir.egraph.ENode;
import org.babblelang.ir.egraph.TensorInfo;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.opt.HirPurity;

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
    private final Map<Integer, TensorInfo> paramInfos;

    HirTensorLifter(HirModule module, HirFunction fn) {
        this.module = module;
        this.paramInfos = collectFunctionVarInfos(fn);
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
            boolean varNothrow = !vr.var().mayBeUndefined() || vr.var().definitelyDefined();
            TensorInfo base = varInfos.get(vr.var().id());
            TensorInfo ti =
                    base != null
                            ? base.withFacts(varNothrow, base.nonEmpty(), base.contiguous())
                            : TensorInfo.leaf(null, null, varNothrow, false);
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
        TensorInfo base = inferTensorInfo(raw, varInfos);
        boolean opNothrow = HirPurity.isPureNothrowTerminating(raw, module);
        boolean opContig = TensorOptPass.isKnownContiguousProducer(raw);
        TensorInfo ti =
                base != null
                        ? base.withFacts(opNothrow, base.nonEmpty(), opContig || base.contiguous())
                        : TensorInfo.leaf(null, null, opNothrow, opContig);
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
                boolean nt = isClassNothrow(graph, child);
                return ENode.tensor(uop, TensorInfo.elementwise(dtype, dims, false, nt), child);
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
                boolean divMayThrow =
                        bop == ENode.Op.TENSOR_DIV && ("int".equals(dtype) || "long".equals(dtype));
                boolean nt =
                        !divMayThrow
                                && isClassNothrow(graph, l)
                                && isClassNothrow(graph, r)
                                && (p.scalarOnLeft()
                                        || p.scalarOnRight()
                                        || "static".equals(p.accumDtypeName())
                                        || isStaticPositiveShape(dims));
                return ENode.tensor(bop, TensorInfo.elementwise(dtype, dims, customBc, nt), l, r);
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
                TensorInfo cInfo = firstInfo(graph, child);
                boolean childNonEmpty = cInfo != null && cInfo.nonEmpty();
                boolean nt =
                        isClassNothrow(graph, child)
                                && (childNonEmpty || rop != ENode.Op.TENSOR_RMAX);
                return ENode.tensor(
                        rop,
                        TensorInfo.reduction(
                                dtype, dims, toAxisList(p.resolvedAxes()), p.keepDims(), nt),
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
                boolean nt = isClassNothrow(graph, child) && dims != null;
                return ENode.tensor(
                        ENode.Op.TENSOR_TRANSPOSE,
                        TensorInfo.view(dtype, dims, toAxisList(p.resolvedAxes()), nt, false, null),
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
                boolean nt = isClassNothrow(graph, child) && dims != null;
                return ENode.tensor(
                        ENode.Op.TENSOR_PERMUTE,
                        TensorInfo.view(dtype, dims, toAxisList(p.resolvedAxes()), nt, false, null),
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
                TensorInfo cInfo = firstInfo(graph, child);
                boolean sameSize =
                        cInfo != null
                                && isStaticPositiveShape(cInfo.dims())
                                && product(cInfo.dims()) == product(dims);
                boolean nt = isClassNothrow(graph, child) && sameSize;
                boolean contig = cInfo != null && cInfo.contiguous();
                return ENode.tensor(
                        ENode.Op.TENSOR_RESHAPE,
                        TensorInfo.view(dtype, dims, List.of(), nt, contig, null),
                        child);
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
                TensorInfo cInfo = firstInfo(graph, child);
                boolean nt = isClassNothrow(graph, child) && dims != null;
                boolean contig = cInfo != null && cInfo.contiguous();
                return ENode.tensor(
                        ENode.Op.TENSOR_UNSQUEEZE,
                        TensorInfo.view(
                                dtype, dims, toAxisList(p.resolvedAxes()), nt, contig, null),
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
                TensorInfo cInfo = firstInfo(graph, child);
                int ax = p.resolvedAxes()[0];
                boolean unitAxis =
                        cInfo != null
                                && cInfo.dims() != null
                                && ax >= 0
                                && ax < cInfo.dims().size()
                                && cInfo.dims().get(ax) == 1;
                boolean nt = isClassNothrow(graph, child) && unitAxis;
                boolean contig = cInfo != null && cInfo.contiguous();
                return ENode.tensor(
                        ENode.Op.TENSOR_SQUEEZE,
                        TensorInfo.view(
                                dtype, dims, toAxisList(p.resolvedAxes()), nt, contig, null),
                        child);
            }
            case VIEW_BROADCAST -> {
                boolean staticPos = isStaticPositiveShape(dims);
                boolean staticSym =
                        !staticPos
                                && dims != null
                                && "static".equals(p.accumDtypeName())
                                && allSimplePureShapeArgs(to.dims());
                if (to.target() == null || (!staticPos && !staticSym)) return null;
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
                TensorInfo cInfo = firstInfo(graph, child);
                boolean compat =
                        staticSym
                                || (cInfo != null
                                        && isStaticPositiveShape(cInfo.dims())
                                        && isBroadcastCompatible(cInfo.dims(), dims));
                boolean nt = isClassNothrow(graph, child) && compat;
                Object extra = staticSym ? ("sym:" + (nextOpaque[0]++)) : null;
                return ENode.tensor(
                        ENode.Op.TENSOR_BROADCAST,
                        TensorInfo.view(dtype, dims, List.of(), nt, false, extra),
                        child);
            }
            case VIEW_FLATTEN -> {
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
                TensorInfo cInfo = firstInfo(graph, child);
                boolean nt = isClassNothrow(graph, child) && dims != null;
                boolean contig = cInfo != null && cInfo.contiguous();
                return ENode.tensor(
                        ENode.Op.TENSOR_FLATTEN,
                        TensorInfo.view(
                                dtype, dims, toAxisList(p.resolvedAxes()), nt, contig, null),
                        child);
            }
            case OP_CONTIGUOUS -> {
                if (to.target() == null) return null;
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
                boolean nt = isClassNothrow(graph, child);
                return ENode.tensor(
                        ENode.Op.TENSOR_CONTIGUOUS,
                        TensorInfo.view(dtype, dims, List.of(), nt, true, null),
                        child);
            }
            case VIEW_SLICE -> {
                if (to.target() == null
                        || p.resolvedAxes() == null
                        || p.resolvedAxes().length != 1
                        || to.args().size() < 3) {
                    return null;
                }
                Integer s = constInt(to.args().get(1));
                Integer e = constInt(to.args().get(2));
                Integer st =
                        to.args().size() >= 4 ? constInt(to.args().get(3)) : Integer.valueOf(1);
                if (s == null || e == null || st == null || st <= 0) {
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
                TensorInfo cInfo = firstInfo(graph, child);
                int ax = p.resolvedAxes()[0];
                boolean inBounds =
                        cInfo != null
                                && cInfo.dims() != null
                                && ax >= 0
                                && ax < cInfo.dims().size()
                                && cInfo.dims().get(ax) >= 0
                                && s >= 0
                                && e >= s
                                && e <= cInfo.dims().get(ax);
                boolean nt = isClassNothrow(graph, child) && inBounds;
                return ENode.tensor(
                        ENode.Op.TENSOR_SLICE,
                        TensorInfo.view(dtype, dims, List.of(ax), nt, false, List.of(s, e, st)),
                        child);
            }
            case OP_CAST -> {
                if (to.target() == null) return null;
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
                boolean nt = isClassNothrow(graph, child);
                return ENode.tensor(
                        ENode.Op.TENSOR_CAST,
                        TensorInfo.elementwise(dtype, dims, false, nt).withExtra(p.opDetail()),
                        child);
            }
            case OP_CLAMP -> {
                if (to.target() == null || to.args().size() != 2) return null;
                Double lo = constDouble(to.args().get(0));
                Double hi = constDouble(to.args().get(1));
                if (lo == null || hi == null) return null;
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
                boolean nt = isClassNothrow(graph, child) && lo <= hi;
                return ENode.tensor(
                        ENode.Op.TENSOR_CLAMP,
                        TensorInfo.elementwise(dtype, dims, false, nt).withExtra(List.of(lo, hi)),
                        child);
            }
            case OP_DOT -> {
                if (to.target() == null || to.args().size() != 1) return null;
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
                TensorInfo li = firstInfo(graph, l);
                TensorInfo ri = firstInfo(graph, r);
                boolean compat =
                        li != null
                                && ri != null
                                && isStaticPositiveShape(li.dims())
                                && li.dims().size() == 1
                                && li.dims().equals(ri.dims());
                boolean nt = isClassNothrow(graph, l) && isClassNothrow(graph, r) && compat;
                return ENode.tensor(
                        ENode.Op.TENSOR_DOT,
                        TensorInfo.elementwise(dtype, List.of(), false, nt),
                        l,
                        r);
            }
            case FACTORY_EINSUM -> {
                if (p.opDetail() == null) return null;
                List<HirExpr> tArgs = new ArrayList<>();
                for (HirExpr a : to.args()) {
                    if (!(a instanceof HirExpr.Const c && c.value() instanceof String)) {
                        tArgs.add(a);
                    }
                }
                if (tArgs.isEmpty() || tArgs.size() > 2) return null;
                int[] kids = new int[tArgs.size()];
                boolean nt = isStaticPositiveShape(dims);
                for (int i = 0; i < tArgs.size(); i++) {
                    kids[i] =
                            liftExpr(
                                    tArgs.get(i),
                                    graph,
                                    leaves,
                                    leafKeys,
                                    origOps,
                                    varInfos,
                                    varToClass,
                                    inlinedUses,
                                    nextOpaque);
                    nt &= isClassNothrow(graph, kids[i]);
                }
                return ENode.tensor(
                        ENode.Op.TENSOR_EINSUM,
                        TensorInfo.factory(dtype, dims, nt, p.opDetail()),
                        kids);
            }
            case FACTORY_WHERE -> {
                if (to.args().size() != 3) return null;
                int c =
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
                int a =
                        liftExpr(
                                to.args().get(1),
                                graph,
                                leaves,
                                leafKeys,
                                origOps,
                                varInfos,
                                varToClass,
                                inlinedUses,
                                nextOpaque);
                int b =
                        liftExpr(
                                to.args().get(2),
                                graph,
                                leaves,
                                leafKeys,
                                origOps,
                                varInfos,
                                varToClass,
                                inlinedUses,
                                nextOpaque);
                boolean nt =
                        isClassNothrow(graph, c)
                                && isClassNothrow(graph, a)
                                && isClassNothrow(graph, b)
                                && isStaticPositiveShape(dims);
                return ENode.tensor(
                        ENode.Op.TENSOR_WHERE,
                        TensorInfo.elementwise(dtype, dims, false, nt),
                        c,
                        a,
                        b);
            }
            case FACTORY_CONCAT -> {
                if (p.resolvedAxes() == null
                        || p.resolvedAxes().length != 1
                        || to.args().size() < 3) {
                    return null;
                }
                int nT = to.args().size() - 1;
                int[] kids = new int[nT];
                boolean nt = isStaticPositiveShape(dims);
                for (int i = 0; i < nT; i++) {
                    kids[i] =
                            liftExpr(
                                    to.args().get(i + 1),
                                    graph,
                                    leaves,
                                    leafKeys,
                                    origOps,
                                    varInfos,
                                    varToClass,
                                    inlinedUses,
                                    nextOpaque);
                    nt &= isClassNothrow(graph, kids[i]);
                }
                return ENode.tensor(
                        ENode.Op.TENSOR_CONCAT,
                        TensorInfo.view(dtype, dims, List.of(p.resolvedAxes()[0]), nt, true, null),
                        kids);
            }
            case FACTORY_ZEROS, FACTORY_ONES, FACTORY_FULL -> {
                if (!isStaticPositiveShape(dims)) return null;
                Object fill = extractConstFill(p.kind(), dtype, to.args());
                if (fill == null) return null;
                return ENode.tensor(
                        ENode.Op.TENSOR_FULL, TensorInfo.factory(dtype, dims, true, fill));
            }
            case FACTORY_EYE -> {
                if (!isStaticPositiveShape(dims)
                        || dims.size() != 2
                        || !dims.get(0).equals(dims.get(1))) {
                    return null;
                }
                return ENode.tensor(
                        ENode.Op.TENSOR_EYE, TensorInfo.factory(dtype, dims, true, null));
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
                TensorInfo rhsInfo = inferTensorInfo(to.args().get(0), varInfos);
                int contractedDim =
                        (lhsInfo != null
                                        && lhsInfo.dims() != null
                                        && lhsInfo.dims().size() >= 2
                                        && lhsInfo.dims().get(lhsInfo.dims().size() - 1) > 0)
                                ? lhsInfo.dims().get(lhsInfo.dims().size() - 1)
                                : -1;
                boolean staticCompat =
                        contractedDim > 0
                                && rhsInfo != null
                                && rhsInfo.dims() != null
                                && rhsInfo.dims().size() >= 2
                                && rhsInfo.dims().get(rhsInfo.dims().size() - 2) == contractedDim
                                && isStaticPositiveShape(dims);
                boolean nt =
                        isClassNothrow(graph, lhs) && isClassNothrow(graph, rhs) && staticCompat;
                return ENode.tensor(
                        ENode.Op.TENSOR_MATMUL,
                        TensorInfo.matmul(dtype, dims, p.accumDtypeName(), contractedDim, nt),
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
            case VIEW_BROADCAST -> {
                List<Integer> d = extractStaticDims(p.targetShape());
                yield isStaticPositiveShape(d)
                        || (d != null
                                && "static".equals(p.accumDtypeName())
                                && allSimplePureShapeArgs(to.dims()));
            }
            case VIEW_FLATTEN -> p.resolvedAxes() != null && p.resolvedAxes().length == 2;
            case OP_CONTIGUOUS -> true;
            case VIEW_SLICE ->
                    p.resolvedAxes() != null
                            && p.resolvedAxes().length == 1
                            && to.args().size() >= 3
                            && constInt(to.args().get(1)) != null
                            && constInt(to.args().get(2)) != null
                            && (to.args().size() < 4 || constInt(to.args().get(3)) != null);
            case OP_CAST -> true;
            case OP_CLAMP ->
                    to.args().size() == 2
                            && constDouble(to.args().get(0)) != null
                            && constDouble(to.args().get(1)) != null;
            case OP_DOT -> true;
            case FACTORY_EINSUM -> p.opDetail() != null;
            case FACTORY_WHERE -> to.args().size() == 3;
            case FACTORY_CONCAT ->
                    p.resolvedAxes() != null
                            && p.resolvedAxes().length == 1
                            && to.args().size() >= 3;
            case FACTORY_ZEROS, FACTORY_ONES, FACTORY_FULL ->
                    isStaticPositiveShape(extractStaticDims(p.targetShape()))
                            && extractConstFill(p.kind(), p.dtypeName(), to.args()) != null;
            case FACTORY_EYE -> {
                List<Integer> d = extractStaticDims(p.targetShape());
                yield isStaticPositiveShape(d) && d.size() == 2 && d.get(0).equals(d.get(1));
            }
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
                    OP_MATMUL_NT,
                    OP_MATMUL_TN,
                    OP_MATMUL_BIAS,
                    OP_MATMUL_SCALE,
                    OP_RMS_NORM,
                    OP_RMS_NORM_DIV,
                    OP_LAYER_NORM,
                    OP_SOFTMAX,
                    OP_ADD_RMS_NORM,
                    OP_ADD_RMS_NORM_DIV,
                    OP_ADD_LAYER_NORM,
                    OP_LOG_SOFTMAX ->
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

    private boolean isPureNothrowIntervening(HirExpr expr) {
        return HirTensorInfoInference.isPureNothrowTensorExpr(expr, module);
    }

    private static boolean allSimplePureShapeArgs(List<HirExpr> args) {
        if (args == null) {
            return true;
        }
        for (HirExpr a : args) {
            if (!isSimplePureShapeArg(a)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isSimplePureShapeArg(HirExpr expr) {
        if (expr instanceof HirExpr.Const) {
            return true;
        }
        if (expr instanceof HirExpr.VarRead vr) {
            return !vr.var().mayBeUndefined() || vr.var().definitelyDefined();
        }
        if (expr instanceof HirExpr.TensorOp to
                && to.plan() != null
                && to.plan().kind() == OpKind.META_DIM) {
            return to.target() != null
                    && isSimplePureShapeArg(to.target())
                    && allSimplePureShapeArgs(to.args());
        }
        if (expr instanceof HirExpr.ThisRef) {
            return true;
        }
        if (expr instanceof HirExpr.ThisFieldGet fr) {
            return fr.immutableField()
                    && fr.definitelyDefined()
                    && fr.receiver() != null
                    && isSimplePureShapeArg(fr.receiver());
        }
        if (expr instanceof HirExpr.Unary u) {
            return isSimplePureShapeArg(u.operand());
        }
        if (expr instanceof HirExpr.Binary b) {
            return switch (b.op()) {
                case ADD, SUB, MUL ->
                        isSimplePureShapeArg(b.left()) && isSimplePureShapeArg(b.right());
                default -> false;
            };
        }
        return false;
    }
}
