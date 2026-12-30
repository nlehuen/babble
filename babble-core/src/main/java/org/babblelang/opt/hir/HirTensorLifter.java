package org.babblelang.opt.hir;

import static org.babblelang.opt.hir.HirTensorInfoInference.collectMutatedVars;
import static org.babblelang.opt.hir.HirTensorInfoInference.constDouble;
import static org.babblelang.opt.hir.HirTensorInfoInference.constInt;
import static org.babblelang.opt.hir.HirTensorInfoInference.containsLiterally;
import static org.babblelang.opt.hir.HirTensorInfoInference.countVarReadsInList;
import static org.babblelang.opt.hir.HirTensorInfoInference.extractConstFill;
import static org.babblelang.opt.hir.HirTensorInfoInference.extractStaticDims;
import static org.babblelang.opt.hir.HirTensorInfoInference.firstInfo;
import static org.babblelang.opt.hir.HirTensorInfoInference.inferTensorInfo;
import static org.babblelang.opt.hir.HirTensorInfoInference.isClassNothrow;
import static org.babblelang.opt.hir.HirTensorInfoInference.isStaticPositiveShape;
import static org.babblelang.opt.hir.HirTensorInfoInference.mapBinaryOp;
import static org.babblelang.opt.hir.HirTensorInfoInference.mapReduceOp;
import static org.babblelang.opt.hir.HirTensorInfoInference.mapUnaryOp;
import static org.babblelang.opt.hir.HirTensorInfoInference.toAxisList;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorCallPlan.OpKind;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.types.DimAlgebra;
import org.babblelang.ir.egraph.EGraph;
import org.babblelang.ir.egraph.ENode;
import org.babblelang.ir.egraph.TensorInfo;
import org.babblelang.ir.egraph.TensorSymbolicShape;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.ir.hir.HirMatchers;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.opt.HirEffectAnalysis;

/**
 * Soundness-checked HIR-to-{@link EGraph} lifter for {@code -O2} {@link TensorOptPass} ({@code
 * BIP076-D3}, {@code BIP076-I3}).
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
        final Map<ENode, HirExpr.Intrinsic> origOps;
        final HirDimBindingTable dimBindings;

        LiftedSegment(
                EGraph graph,
                int startIdx,
                int endIdx,
                List<SegmentStep> steps,
                List<Integer> liveRootClassIds,
                Map<String, HirExpr> leaves,
                Map<ENode, HirExpr.Intrinsic> origOps,
                HirDimBindingTable dimBindings) {
            this.graph = graph;
            this.startIdx = startIdx;
            this.endIdx = endIdx;
            this.steps = steps;
            this.liveRootClassIds = liveRootClassIds;
            this.leaves = leaves;
            this.origOps = origOps;
            this.dimBindings = dimBindings;
        }
    }

    static final class LiftedExpr {
        final EGraph graph;
        final int rootId;
        final Map<String, HirExpr> leaves;
        final Map<ENode, HirExpr.Intrinsic> origOps;
        final HirDimBindingTable dimBindings;

        LiftedExpr(
                EGraph graph,
                int rootId,
                Map<String, HirExpr> leaves,
                Map<ENode, HirExpr.Intrinsic> origOps,
                HirDimBindingTable dimBindings) {
            this.graph = graph;
            this.rootId = rootId;
            this.leaves = leaves;
            this.origOps = origOps;
            this.dimBindings = dimBindings;
        }
    }

    private record LiftCtx(
            EGraph graph,
            Map<String, HirExpr> leaves,
            Map<Integer, String> leafKeys,
            Map<ENode, HirExpr.Intrinsic> origOps,
            Map<Integer, TensorInfo> varInfos,
            Map<Integer, Integer> varToClass,
            Map<Integer, Integer> inlinedUses,
            int[] nextOpaque,
            HirDimBindingTable dimBindings) {}

    private final HirTensorFacts facts;
    private final HirModule module;
    private final Map<Integer, TensorInfo> paramInfos;
    private final Map<Integer, Integer> externalUses;
    private final Set<Integer> externalMutated;
    // Totals for the statement list segments are lifted from: one scan, not one per start index.
    private List<HirExpr> scannedStmts;
    private Map<Integer, Integer> totalUses;
    private Set<Integer> mutated;

    /**
     * @param scopeStmts the nested statement list of {@code fn} to lift from, or null for the whole
     *     body
     */
    HirTensorLifter(HirTensorFacts facts, HirFunction fn, List<HirExpr> scopeStmts) {
        this.facts = facts;
        this.module = facts.module();
        this.paramInfos = facts.varInfos(fn);
        if (fn != null && scopeStmts != null && scopeStmts != fn.body()) {
            Map<Integer, Integer> localUses = countVarReadsInList(scopeStmts);
            Map<Integer, Integer> ext = new HashMap<>();
            for (Map.Entry<Integer, Integer> e : facts.bodyReads(fn).entrySet()) {
                int diff = e.getValue() - localUses.getOrDefault(e.getKey(), 0);
                if (diff > 0) {
                    ext.put(e.getKey(), diff);
                }
            }
            this.externalUses = ext;
            this.externalMutated = facts.bodyMutations(fn);
        } else {
            this.externalUses = Map.of();
            this.externalMutated = Set.of();
        }
    }

    private void scanStatements(List<HirExpr> stmts) {
        if (stmts == scannedStmts) {
            return;
        }
        totalUses = countVarReadsInList(stmts);
        externalUses.forEach((id, uses) -> totalUses.merge(id, uses, Integer::sum));
        mutated = collectMutatedVars(stmts);
        mutated.addAll(externalMutated);
        scannedStmts = stmts;
    }

    boolean isLiftable(HirExpr expr) {
        return isLiftableExpr(expr, module);
    }

    static boolean hasLayoutObserverUse(List<HirExpr> stmts, int fromIdx, HirExpr.Def def) {
        int varId = def.var() != null ? def.var().id() : -1;
        String defName = def.name();
        boolean[] found = {false};
        for (int i = fromIdx; i < stmts.size() && !found[0]; i++) {
            scanLayoutObserver(stmts.get(i), varId, defName, found);
        }
        return found[0];
    }

    private static void scanLayoutObserver(
            HirExpr expr, int varId, String defName, boolean[] found) {
        if (expr == null || found[0]) {
            return;
        }
        if (expr instanceof HirExpr.Intrinsic in
                && in.op() instanceof HirIntrinsic.TensorOp to
                && (to.plan().kind() == OpKind.OP_AS_SLICE
                        || to.plan().kind() == OpKind.META_IS_CONTIGUOUS)) {
            HirExpr recv = in.receiver();
            if ((varId >= 0
                            && recv instanceof HirExpr.VarRead vr
                            && vr.var() != null
                            && vr.var().id() == varId)
                    || (defName != null
                            && recv instanceof HirExpr.NameRead nr
                            && defName.equals(nr.name()))) {
                found[0] = true;
                return;
            }
        }
        expr.forEachChild(c -> scanLayoutObserver(c, varId, defName, found));
    }

    /**
     * Attempts to lift a maximal straight-line tensor segment starting at {@code stmts.get(start)}.
     */
    LiftedSegment tryLiftSegment(List<HirExpr> stmts, int start) {
        scanStatements(stmts);

        EGraph graph = new EGraph();
        HirDimBindingTable dimBindings = new HirDimBindingTable(facts);
        graph.setDimConstraints(dimBindings.constraints());
        Map<Integer, TensorInfo> varInfos = new HashMap<>(paramInfos);
        dimBindings.preScan(stmts, start, varInfos, module);
        LiftCtx ctx =
                new LiftCtx(
                        graph,
                        new LinkedHashMap<>(),
                        new HashMap<>(),
                        new HashMap<>(),
                        varInfos,
                        new HashMap<>(),
                        new HashMap<>(),
                        new int[] {0},
                        dimBindings);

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
                TensorInfo rhsInfo = inferTensorInfo(d.value(), ctx.varInfos(), module);
                if (rhsInfo != null) {
                    ctx.varInfos().put(vid, rhsInfo);
                }
                int uses = totalUses.getOrDefault(vid, 0);
                boolean inlineable =
                        !mutated.contains(vid)
                                && !d.var().cell()
                                && !d.var().isCaptured()
                                && isLiftableExpr(d.value(), module)
                                && !isMultiUseHeavyProducer(d.value(), uses)
                                && !hasLayoutObserverUse(stmts, idx + 1, d);
                if (inlineable) {
                    // Do not inline MATMUL/MATMUL_ACCUM across intervening defs to preserve
                    // exact exception order on sibling matmuls.
                    if (isMatmulOp(d.value()) && !canInlineMatmulSafely(stmts, idx, vid, uses)) {
                        if (!rawSteps.isEmpty()) {
                            break;
                        }
                        return null;
                    }
                    int cid = liftExpr(d.value(), ctx);
                    ctx.varToClass().put(vid, cid);
                    rawSteps.add(new SegmentStep(StepKind.LIFTED_DEF, idx, stmt, d, cid, false));
                    sawLiftableTensor = true;
                    idx++;
                    continue;
                }
                if (isPureNothrowIntervening(d.value())) {
                    dimBindings.observeLocalDef(vid, d.value(), ctx.varInfos(), module);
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
                        && isLiftableExpr(r.value(), module)) {
                    int cid = liftExpr(r.value(), ctx);
                    rawSteps.add(new SegmentStep(StepKind.TAIL_RETURN, idx, stmt, null, cid, true));
                    sawLiftableTensor = true;
                    idx++;
                } else if (isLiftableExpr(stmt, module)) {
                    int cid = liftExpr(stmt, ctx);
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
                int inlined = ctx.inlinedUses().getOrDefault(vid, 0);
                boolean live = (total == 0) || (inlined < total);
                if (!live
                        && !isClassNothrow(graph, st.classId())
                        && crossesMayThrowBeforeConsumer(steps, i, vid, ctx, module)) {
                    live = true;
                }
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
                ctx.leaves(),
                ctx.origOps(),
                dimBindings);
    }

    /**
     * Lifts a single standalone expression containing at least one liftable {@link
     * HirExpr.TensorOp}.
     */
    LiftedExpr tryLiftExpr(HirExpr expr) {
        if (expr == null || containsLiterally(expr) || !isLiftableExpr(expr, module)) {
            return null;
        }
        EGraph graph = new EGraph();
        HirDimBindingTable dimBindings = new HirDimBindingTable(facts);
        graph.setDimConstraints(dimBindings.constraints());
        Map<Integer, TensorInfo> varInfos = new HashMap<>(paramInfos);
        dimBindings.preScanExpr(expr, varInfos, module);
        LiftCtx ctx =
                new LiftCtx(
                        graph,
                        new LinkedHashMap<>(),
                        new HashMap<>(),
                        new HashMap<>(),
                        varInfos,
                        Map.of(),
                        new HashMap<>(),
                        new int[] {0},
                        dimBindings);
        int rootId = liftExpr(expr, ctx);
        return new LiftedExpr(graph, rootId, ctx.leaves(), ctx.origOps(), dimBindings);
    }

    // ---------------------------------------------------------------- lifting expressions

    private int liftExpr(HirExpr raw, LiftCtx ctx) {
        if (raw instanceof HirExpr.Const c
                && (c.meta().kind().isNumeric() || c.value() == null)
                && c.meta().checkedType() == null) {
            return ctx.graph().add(ENode.constVal(c.value(), c.meta().kind()));
        }
        if (raw instanceof HirExpr.VarRead vr && vr.meta().checkedType() == null) {
            Integer existingClass = ctx.varToClass().get(vr.var().id());
            if (existingClass != null) {
                ctx.inlinedUses().merge(vr.var().id(), 1, Integer::sum);
                return existingClass;
            }
            String key = ctx.leafKeys().computeIfAbsent(vr.var().id(), k -> "v#" + vr.var().id());
            ctx.leaves().putIfAbsent(key, raw);
            boolean varNothrow = !vr.var().mayBeUndefined() || vr.var().definitelyDefined();
            TensorInfo base = ctx.varInfos().get(vr.var().id());
            TensorInfo ti;
            if (base != null) {
                List<DimExpr> sym = ctx.dimBindings().normalizeLeafShape(base.effectiveSymDims());
                ctx.dimBindings().observeTensorLeaf(raw, sym, module);
                boolean ne = base.nonEmpty() || ctx.dimBindings().isShapeNonEmpty(sym);
                ti = attachSym(base.withFacts(varNothrow, ne, base.contiguous()), sym);
            } else {
                ti = TensorInfo.leaf(null, null, varNothrow, false);
            }
            return ctx.graph().add(ENode.opaqueWithLiteral(key, vr.meta().kind(), ti));
        }
        if (raw instanceof HirExpr.Intrinsic toIn
                && toIn.op() instanceof HirIntrinsic.TensorOp to
                && toIn.meta().checkedType() == null) {
            ENode node = tryBuildTensorENode(toIn, to, ctx);
            if (node != null) {
                ctx.origOps().putIfAbsent(node, toIn);
                return ctx.graph().add(node);
            }
        }
        // Opaque fallback leaf
        String key = "$op#" + (ctx.nextOpaque()[0]++);
        ctx.leaves().put(key, raw);
        TensorInfo base = inferTensorInfo(raw, ctx.varInfos(), module);
        boolean opNothrow =
                HirEffectAnalysis.isPureNothrowTerminating(raw, module)
                        || HirTensorFlashAttention.isNothrowViewChain(raw, module);
        boolean opContig = TensorOptPass.isKnownContiguousProducer(raw);
        TensorInfo ti;
        if (base != null) {
            List<DimExpr> sym = ctx.dimBindings().normalizeLeafShape(base.effectiveSymDims());
            ctx.dimBindings().observeTensorLeaf(raw, sym, module);
            boolean ne = base.nonEmpty() || ctx.dimBindings().isShapeNonEmpty(sym);
            ti = attachSym(base.withFacts(opNothrow, ne, opContig || base.contiguous()), sym);
        } else {
            ti = TensorInfo.leaf(null, null, opNothrow, opContig);
        }
        return ctx.graph().add(ENode.opaqueWithLiteral(key, raw.meta().kind(), ti));
    }

    private static TensorInfo attachSym(TensorInfo info, List<DimExpr> symDims) {
        if (symDims != null && TensorSymbolicShape.hasSymbolicAxis(symDims)) {
            return info.withSymDims(symDims);
        }
        return info;
    }

    private static TensorInfo finalizeInfo(
            TensorInfo info, List<DimExpr> symDims, HirDimBindingTable db) {
        TensorInfo out = attachSym(info, symDims);
        if (!out.nonEmpty() && db.isShapeNonEmpty(symDims)) {
            out = out.withFacts(out.nothrow(), true, out.contiguous());
        }
        return out;
    }

    private ENode tryBuildTensorENode(
            HirExpr.Intrinsic toIn, HirIntrinsic.TensorOp to, LiftCtx ctx) {
        TensorCallPlan p = to.plan();
        HirExpr toTarget = toIn.receiver();
        List<HirExpr> toDims = to.dims(toIn.args());
        List<HirExpr> toArgs = to.callArgs(toIn.args());
        if (p == null) {
            return null;
        }
        EGraph graph = ctx.graph();
        HirDimBindingTable db = ctx.dimBindings();
        List<DimConstraint> constraints = db.constraints();
        String dtype = p.dtypeName();
        List<Integer> dims = extractStaticDims(p.targetShape());
        List<DimExpr> symDims = db.normalizeShape(p.targetShape(), toDims, ctx.varInfos(), module);
        boolean knownSym = TensorSymbolicShape.hasKnownNonDynDims(symDims);
        switch (p.kind()) {
            case OP_UNARY -> {
                ENode.Op uop = mapUnaryOp(p.opDetail());
                if (uop == null || toTarget == null) return null;
                int child = liftExpr(toTarget, ctx);
                boolean nt = isClassNothrow(graph, child);
                return ENode.tensor(
                        uop,
                        finalizeInfo(TensorInfo.elementwise(dtype, dims, false, nt), symDims, db),
                        child);
            }
            case OP_BINARY -> {
                ENode.Op bop = mapBinaryOp(p.opDetail());
                if (bop == null || toTarget == null || toArgs.size() != 1) return null;
                int l = liftExpr(toTarget, ctx);
                int r = liftExpr(toArgs.get(0), ctx);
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
                                        || knownSym);
                return ENode.tensor(
                        bop,
                        finalizeInfo(
                                TensorInfo.elementwise(dtype, dims, customBc, nt), symDims, db),
                        l,
                        r);
            }
            case OP_REDUCE -> {
                ENode.Op rop = mapReduceOp(p.opDetail());
                if (rop == null || toTarget == null) return null;
                int child = liftExpr(toTarget, ctx);
                TensorInfo cInfo = firstInfo(graph, child);
                boolean childNonEmpty = cInfo != null && cInfo.nonEmpty();
                boolean nt =
                        isClassNothrow(graph, child)
                                && (childNonEmpty || rop != ENode.Op.TENSOR_RMAX);
                return ENode.tensor(
                        rop,
                        finalizeInfo(
                                TensorInfo.reduction(
                                        dtype,
                                        dims,
                                        toAxisList(p.resolvedAxes()),
                                        p.keepDims(),
                                        nt),
                                symDims,
                                db),
                        child);
            }
            case VIEW_TRANSPOSE -> {
                if (toTarget == null || p.resolvedAxes() == null || p.resolvedAxes().length != 2) {
                    return null;
                }
                int child = liftExpr(toTarget, ctx);
                boolean nt = isClassNothrow(graph, child) && dims != null;
                return ENode.tensor(
                        ENode.Op.TENSOR_TRANSPOSE,
                        finalizeInfo(
                                TensorInfo.view(
                                        dtype, dims, toAxisList(p.resolvedAxes()), nt, false, null),
                                symDims,
                                db),
                        child);
            }
            case VIEW_PERMUTE -> {
                if (toTarget == null || p.resolvedAxes() == null) return null;
                int child = liftExpr(toTarget, ctx);
                boolean nt = isClassNothrow(graph, child) && dims != null;
                return ENode.tensor(
                        ENode.Op.TENSOR_PERMUTE,
                        finalizeInfo(
                                TensorInfo.view(
                                        dtype, dims, toAxisList(p.resolvedAxes()), nt, false, null),
                                symDims,
                                db),
                        child);
            }
            case VIEW_RESHAPE -> {
                if (toTarget == null
                        || !knownSym
                        || !TensorOptPass.isPureNothrowDims(toDims, module)) {
                    return null;
                }
                int child = liftExpr(toTarget, ctx);
                TensorInfo cInfo = firstInfo(graph, child);
                boolean sameSize =
                        cInfo != null
                                && TensorSymbolicShape.sameElementCount(
                                        cInfo.effectiveSymDims(), symDims, constraints);
                boolean nt = isClassNothrow(graph, child) && sameSize;
                boolean contig = cInfo != null && cInfo.contiguous();
                return ENode.tensor(
                        ENode.Op.TENSOR_RESHAPE,
                        finalizeInfo(
                                TensorInfo.view(dtype, dims, List.of(), nt, contig, null),
                                symDims,
                                db),
                        child);
            }
            case VIEW_UNSQUEEZE -> {
                if (toTarget == null || p.resolvedAxes() == null || p.resolvedAxes().length != 1) {
                    return null;
                }
                int child = liftExpr(toTarget, ctx);
                TensorInfo cInfo = firstInfo(graph, child);
                boolean nt = isClassNothrow(graph, child) && dims != null;
                boolean contig = cInfo != null && cInfo.contiguous();
                return ENode.tensor(
                        ENode.Op.TENSOR_UNSQUEEZE,
                        finalizeInfo(
                                TensorInfo.view(
                                        dtype,
                                        dims,
                                        toAxisList(p.resolvedAxes()),
                                        nt,
                                        contig,
                                        null),
                                symDims,
                                db),
                        child);
            }
            case VIEW_SQUEEZE -> {
                if (toTarget == null || p.resolvedAxes() == null || p.resolvedAxes().length != 1) {
                    return null;
                }
                int child = liftExpr(toTarget, ctx);
                TensorInfo cInfo = firstInfo(graph, child);
                int ax = p.resolvedAxes()[0];
                boolean unitAxis =
                        cInfo != null
                                && ((cInfo.dims() != null
                                                && ax >= 0
                                                && ax < cInfo.dims().size()
                                                && cInfo.dims().get(ax) == 1)
                                        || (cInfo.effectiveSymDims() != null
                                                && ax >= 0
                                                && ax < cInfo.effectiveSymDims().size()
                                                && DimAlgebra.areEquivalent(
                                                        cInfo.effectiveSymDims().get(ax),
                                                        new DimExpr.Const(1),
                                                        constraints)));
                boolean nt = isClassNothrow(graph, child) && unitAxis;
                boolean contig = cInfo != null && cInfo.contiguous();
                return ENode.tensor(
                        ENode.Op.TENSOR_SQUEEZE,
                        finalizeInfo(
                                TensorInfo.view(
                                        dtype,
                                        dims,
                                        toAxisList(p.resolvedAxes()),
                                        nt,
                                        contig,
                                        null),
                                symDims,
                                db),
                        child);
            }
            case VIEW_BROADCAST -> {
                boolean knownSymBc = knownSym && TensorOptPass.isPureNothrowDims(toDims, module);
                boolean staticSym =
                        !knownSymBc
                                && dims != null
                                && "static".equals(p.accumDtypeName())
                                && TensorOptPass.isPureNothrowDims(toDims, module);
                if (toTarget == null || (!knownSymBc && !staticSym)) return null;
                int child = liftExpr(toTarget, ctx);
                TensorInfo cInfo = firstInfo(graph, child);
                boolean compat =
                        (knownSymBc
                                        && cInfo != null
                                        && TensorSymbolicShape.isBroadcastCompatible(
                                                cInfo.effectiveSymDims(), symDims, constraints))
                                || staticSym
                                || "static".equals(p.accumDtypeName());
                boolean nt = isClassNothrow(graph, child) && compat;
                Object extra = staticSym ? ("sym:" + (ctx.nextOpaque()[0]++)) : null;
                return ENode.tensor(
                        ENode.Op.TENSOR_BROADCAST,
                        finalizeInfo(
                                TensorInfo.view(dtype, dims, List.of(), nt, false, extra),
                                symDims,
                                db),
                        child);
            }
            case VIEW_FLATTEN -> {
                if (toTarget == null || p.resolvedAxes() == null || p.resolvedAxes().length != 2) {
                    return null;
                }
                int child = liftExpr(toTarget, ctx);
                TensorInfo cInfo = firstInfo(graph, child);
                boolean nt = isClassNothrow(graph, child) && dims != null;
                boolean contig = cInfo != null && cInfo.contiguous();
                return ENode.tensor(
                        ENode.Op.TENSOR_FLATTEN,
                        finalizeInfo(
                                TensorInfo.view(
                                        dtype,
                                        dims,
                                        toAxisList(p.resolvedAxes()),
                                        nt,
                                        contig,
                                        null),
                                symDims,
                                db),
                        child);
            }
            case OP_CONTIGUOUS -> {
                if (toTarget == null) return null;
                int child = liftExpr(toTarget, ctx);
                boolean nt = isClassNothrow(graph, child);
                return ENode.tensor(
                        ENode.Op.TENSOR_CONTIGUOUS,
                        finalizeInfo(
                                TensorInfo.view(dtype, dims, List.of(), nt, true, null),
                                symDims,
                                db),
                        child);
            }
            case VIEW_SLICE -> {
                if (toTarget == null
                        || p.resolvedAxes() == null
                        || p.resolvedAxes().length != 1
                        || toArgs.size() < 3) {
                    return null;
                }
                Integer s = constInt(toArgs.get(1));
                Integer e = constInt(toArgs.get(2));
                Integer st = toArgs.size() >= 4 ? constInt(toArgs.get(3)) : Integer.valueOf(1);
                if (s == null || st == null || st <= 0) {
                    return null;
                }
                DimExpr endDim = null;
                if (e == null) {
                    // BIP087: symbolic full-axis slice `slice(ax, 0, D, 1)` where D is a known
                    // DimExpr. Validate before lifting `toTarget` so falling back to an opaque leaf
                    // never increments `ctx.inlinedUses()` for `toTarget`.
                    if (s != 0 || st != 1) {
                        return null;
                    }
                    endDim = db.inferDimFromRuntimeExpr(toArgs.get(2), ctx.varInfos(), module);
                    if (endDim == null || endDim.hasDyn()) {
                        return null;
                    }
                }
                int child = liftExpr(toTarget, ctx);
                TensorInfo cInfo = firstInfo(graph, child);
                int ax = p.resolvedAxes()[0];
                if (e != null) {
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
                            finalizeInfo(
                                    TensorInfo.view(
                                            dtype, dims, List.of(ax), nt, false, List.of(s, e, st)),
                                    symDims,
                                    db),
                            child);
                }
                db.observeRuntimeDim(endDim, toArgs.get(2), module, ctx.varInfos());
                List<DimExpr> cSym = cInfo != null ? cInfo.effectiveSymDims() : null;
                boolean inBounds =
                        cSym != null
                                && ax >= 0
                                && ax < cSym.size()
                                && DimAlgebra.areEquivalent(endDim, cSym.get(ax), constraints);
                boolean nt = isClassNothrow(graph, child) && inBounds;
                return ENode.tensor(
                        ENode.Op.TENSOR_SLICE,
                        finalizeInfo(
                                TensorInfo.view(
                                        dtype, dims, List.of(ax), nt, false, List.of(0, endDim, 1)),
                                symDims,
                                db),
                        child);
            }
            case OP_CAST -> {
                if (toTarget == null) return null;
                int child = liftExpr(toTarget, ctx);
                boolean nt = isClassNothrow(graph, child);
                return ENode.tensor(
                        ENode.Op.TENSOR_CAST,
                        finalizeInfo(
                                TensorInfo.elementwise(dtype, dims, false, nt)
                                        .withExtra(p.opDetail()),
                                symDims,
                                db),
                        child);
            }
            case OP_CLAMP -> {
                if (toTarget == null || toArgs.size() != 2) return null;
                Double lo = constDouble(toArgs.get(0));
                Double hi = constDouble(toArgs.get(1));
                if (lo == null || hi == null) return null;
                int child = liftExpr(toTarget, ctx);
                boolean nt = isClassNothrow(graph, child) && lo <= hi;
                return ENode.tensor(
                        ENode.Op.TENSOR_CLAMP,
                        finalizeInfo(
                                TensorInfo.elementwise(dtype, dims, false, nt)
                                        .withExtra(List.of(lo, hi)),
                                symDims,
                                db),
                        child);
            }
            case OP_DOT -> {
                if (toTarget == null || toArgs.size() != 1) return null;
                int l = liftExpr(toTarget, ctx);
                int r = liftExpr(toArgs.get(0), ctx);
                TensorInfo li = firstInfo(graph, l);
                TensorInfo ri = firstInfo(graph, r);
                boolean compat =
                        li != null
                                && ri != null
                                && ((isStaticPositiveShape(li.dims())
                                                && li.dims().size() == 1
                                                && li.dims().equals(ri.dims()))
                                        || (li.effectiveSymDims() != null
                                                && li.effectiveSymDims().size() == 1
                                                && TensorSymbolicShape.sameShape(
                                                        li.effectiveSymDims(),
                                                        ri.effectiveSymDims(),
                                                        constraints)));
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
                for (HirExpr a : toArgs) {
                    if (!(a instanceof HirExpr.Const c && c.value() instanceof String)) {
                        tArgs.add(a);
                    }
                }
                if (tArgs.isEmpty() || tArgs.size() > 2) return null;
                int[] kids = new int[tArgs.size()];
                boolean nt = knownSym;
                for (int i = 0; i < tArgs.size(); i++) {
                    kids[i] = liftExpr(tArgs.get(i), ctx);
                    nt &= isClassNothrow(graph, kids[i]);
                }
                return ENode.tensor(
                        ENode.Op.TENSOR_EINSUM,
                        finalizeInfo(
                                TensorInfo.factory(dtype, dims, nt, p.opDetail()), symDims, db),
                        kids);
            }
            case FACTORY_WHERE -> {
                if (toArgs.size() != 3) return null;
                int c = liftExpr(toArgs.get(0), ctx);
                int a = liftExpr(toArgs.get(1), ctx);
                int b = liftExpr(toArgs.get(2), ctx);
                boolean nt =
                        isClassNothrow(graph, c)
                                && isClassNothrow(graph, a)
                                && isClassNothrow(graph, b)
                                && knownSym;
                return ENode.tensor(
                        ENode.Op.TENSOR_WHERE,
                        finalizeInfo(TensorInfo.elementwise(dtype, dims, false, nt), symDims, db),
                        c,
                        a,
                        b);
            }
            case FACTORY_CONCAT -> {
                if (p.resolvedAxes() == null || p.resolvedAxes().length != 1 || toArgs.size() < 3) {
                    return null;
                }
                int nT = toArgs.size() - 1;
                int[] kids = new int[nT];
                boolean nt = knownSym;
                for (int i = 0; i < nT; i++) {
                    kids[i] = liftExpr(toArgs.get(i + 1), ctx);
                    nt &= isClassNothrow(graph, kids[i]);
                }
                return ENode.tensor(
                        ENode.Op.TENSOR_CONCAT,
                        finalizeInfo(
                                TensorInfo.view(
                                        dtype, dims, List.of(p.resolvedAxes()[0]), nt, true, null),
                                symDims,
                                db),
                        kids);
            }
            case FACTORY_ZEROS, FACTORY_ONES, FACTORY_FULL -> {
                if (!knownSym || !TensorOptPass.isPureNothrowDims(toDims, module)) return null;
                Object fill = extractConstFill(p.kind(), dtype, toArgs);
                if (fill == null) return null;
                return ENode.tensor(
                        ENode.Op.TENSOR_FULL,
                        finalizeInfo(TensorInfo.factory(dtype, dims, true, fill), symDims, db));
            }
            case FACTORY_EYE -> {
                if (!knownSym
                        || symDims.size() != 2
                        || !DimAlgebra.areEquivalent(symDims.get(0), symDims.get(1), constraints)
                        || !TensorOptPass.isPureNothrowDims(toDims, module)) {
                    return null;
                }
                return ENode.tensor(
                        ENode.Op.TENSOR_EYE,
                        finalizeInfo(TensorInfo.factory(dtype, dims, true, null), symDims, db));
            }
            case OP_MATMUL, OP_MATMUL_ACCUM -> {
                if (toTarget == null || toArgs.size() != 1) return null;
                int lhs = liftExpr(toTarget, ctx);
                int rhs = liftExpr(toArgs.get(0), ctx);
                TensorInfo lhsInfo = firstInfo(graph, lhs);
                TensorInfo rhsInfo = firstInfo(graph, rhs);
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
                boolean symCompat = false;
                if (!staticCompat && knownSym && lhsInfo != null && rhsInfo != null) {
                    List<DimExpr> lSym = lhsInfo.effectiveSymDims();
                    List<DimExpr> rSym = rhsInfo.effectiveSymDims();
                    if (lSym != null && rSym != null && lSym.size() >= 2 && rSym.size() >= 2) {
                        symCompat =
                                DimAlgebra.areEquivalent(
                                        lSym.get(lSym.size() - 1),
                                        rSym.get(rSym.size() - 2),
                                        constraints);
                    }
                }
                boolean nt =
                        isClassNothrow(graph, lhs)
                                && isClassNothrow(graph, rhs)
                                && (staticCompat || symCompat);
                return ENode.tensor(
                        ENode.Op.TENSOR_MATMUL,
                        finalizeInfo(
                                TensorInfo.matmul(
                                        dtype, dims, p.accumDtypeName(), contractedDim, nt),
                                symDims,
                                db),
                        lhs,
                        rhs);
            }
            default -> {
                return null;
            }
        }
    }

    // ---------------------------------------------------------------- predicates & info inference

    static boolean isLiftableExpr(HirExpr e, HirModule module) {
        if (!(e instanceof HirExpr.Intrinsic toIn && toIn.op() instanceof HirIntrinsic.TensorOp to)
                || to.plan() == null
                || e.meta().checkedType() != null) {
            return false;
        }
        TensorCallPlan p = to.plan();
        List<HirExpr> toDims = to.dims(toIn.args());
        List<HirExpr> toArgs = to.callArgs(toIn.args());
        return switch (p.kind()) {
            case OP_UNARY -> mapUnaryOp(p.opDetail()) != null;
            case OP_BINARY -> mapBinaryOp(p.opDetail()) != null;
            case OP_REDUCE -> mapReduceOp(p.opDetail()) != null;
            case VIEW_TRANSPOSE -> p.resolvedAxes() != null && p.resolvedAxes().length == 2;
            case VIEW_PERMUTE -> p.resolvedAxes() != null;
            case VIEW_RESHAPE ->
                    TensorSymbolicShape.hasKnownNonDynDims(
                                    TensorSymbolicShape.fromShape(p.targetShape()))
                            && TensorOptPass.isPureNothrowDims(toDims, module);
            case VIEW_UNSQUEEZE, VIEW_SQUEEZE ->
                    p.resolvedAxes() != null && p.resolvedAxes().length == 1;
            case VIEW_BROADCAST -> {
                List<Integer> d = extractStaticDims(p.targetShape());
                yield (TensorSymbolicShape.hasKnownNonDynDims(
                                        TensorSymbolicShape.fromShape(p.targetShape()))
                                && TensorOptPass.isPureNothrowDims(toDims, module))
                        || (d != null
                                && "static".equals(p.accumDtypeName())
                                && TensorOptPass.isPureNothrowDims(toDims, module));
            }
            case VIEW_FLATTEN -> p.resolvedAxes() != null && p.resolvedAxes().length == 2;
            case OP_CONTIGUOUS -> true;
            case VIEW_SLICE ->
                    p.resolvedAxes() != null
                            && p.resolvedAxes().length == 1
                            && toArgs.size() >= 3
                            && constInt(toArgs.get(1)) != null
                            && (constInt(toArgs.get(2)) != null
                                    || (Integer.valueOf(0).equals(constInt(toArgs.get(1)))
                                            && (toArgs.size() < 4
                                                    || Integer.valueOf(1)
                                                            .equals(constInt(toArgs.get(3))))
                                            && TensorOptPass.isPureNothrowDims(
                                                    List.of(toArgs.get(2)), module)))
                            && (toArgs.size() < 4 || constInt(toArgs.get(3)) != null);
            case OP_CAST -> true;
            case OP_CLAMP ->
                    toArgs.size() == 2
                            && constDouble(toArgs.get(0)) != null
                            && constDouble(toArgs.get(1)) != null;
            case OP_DOT -> true;
            case FACTORY_EINSUM -> p.opDetail() != null;
            case FACTORY_WHERE -> toArgs.size() == 3;
            case FACTORY_CONCAT ->
                    p.resolvedAxes() != null && p.resolvedAxes().length == 1 && toArgs.size() >= 3;
            case FACTORY_ZEROS, FACTORY_ONES, FACTORY_FULL ->
                    TensorSymbolicShape.hasKnownNonDynDims(
                                    TensorSymbolicShape.fromShape(p.targetShape()))
                            && TensorOptPass.isPureNothrowDims(toDims, module)
                            && extractConstFill(p.kind(), p.dtypeName(), toArgs) != null;
            case FACTORY_EYE -> {
                List<DimExpr> sym = TensorSymbolicShape.fromShape(p.targetShape());
                yield TensorSymbolicShape.hasKnownNonDynDims(sym)
                        && sym.size() == 2
                        && TensorOptPass.isPureNothrowDims(toDims, module);
            }
            case OP_MATMUL, OP_MATMUL_ACCUM -> true;
            default -> false;
        };
    }

    private static boolean isMultiUseHeavyProducer(HirExpr e, int uses) {
        if (uses <= 1
                || !(e instanceof HirExpr.Intrinsic in
                        && in.op() instanceof HirIntrinsic.TensorOp to)
                || to.plan() == null) {
            return false;
        }
        return switch (to.plan().kind()) {
            case OP_MATMUL,
                    OP_MATMUL_ACCUM,
                    OP_MATMUL_INDEXED,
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
        HirExpr.Intrinsic in = HirMatchers.asTensorOp(e);
        if (in == null) {
            return false;
        }
        HirIntrinsic.TensorOp to = HirMatchers.tensorOp(in);
        return to.plan() != null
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
                        && ((HirExpr.Intrinsic) d.value()).receiver() instanceof HirExpr.VarRead vr
                        && vr.var().id() == vid) {
                    return true;
                }
                if (HirEffectAnalysis.isPureNothrowTerminating(d.value(), module)) {
                    continue;
                }
                return false;
            }
            if (j == stmts.size() - 1) {
                HirExpr rhs = s instanceof HirExpr.Return r ? r.value() : s;
                if (isMatmulOp(rhs)
                        && ((HirExpr.Intrinsic) rhs).receiver() instanceof HirExpr.VarRead vr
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

    private static boolean crossesMayThrowBeforeConsumer(
            List<SegmentStep> steps, int defIdx, int vid, LiftCtx ctx, HirModule module) {
        int lastConsumer = -1;
        for (int j = defIdx + 1; j < steps.size(); j++) {
            if (readsVar(stepValueExpr(steps.get(j)), vid)) {
                lastConsumer = j;
            }
        }
        if (lastConsumer < 0) {
            return true;
        }
        Set<Integer> earlierDefVars = new java.util.HashSet<>();
        for (int p = 0; p < defIdx; p++) {
            SegmentStep ps = steps.get(p);
            if (ps.defNode() != null && ps.defNode().var() != null) {
                earlierDefVars.add(ps.defNode().var().id());
            }
        }
        for (int k = defIdx + 1; k <= lastConsumer; k++) {
            HirExpr kExpr = stepValueExpr(steps.get(k));
            if (readsVar(kExpr, vid)) {
                boolean[] seenTarget = {false};
                boolean[] mayThrowBefore = {false};
                scanPrefixBeforeVar(
                        kExpr, vid, earlierDefVars, ctx, module, seenTarget, mayThrowBefore);
                if (mayThrowBefore[0]) {
                    return true;
                }
            } else if (k < lastConsumer && !isStepNothrow(steps.get(k), ctx.graph(), module)) {
                return true;
            }
        }
        return false;
    }

    private static HirExpr stepValueExpr(SegmentStep step) {
        if (step.kind() == StepKind.LIFTED_DEF || step.kind() == StepKind.PRESERVED_OPAQUE_DEF) {
            return step.defNode().value();
        }
        if (step.kind() == StepKind.TAIL_RETURN
                && step.originalStmt() instanceof HirExpr.Return r) {
            return r.value();
        }
        return step.originalStmt();
    }

    private static boolean isStepNothrow(SegmentStep step, EGraph graph, HirModule module) {
        if (step.classId() >= 0) {
            return isClassNothrow(graph, step.classId());
        }
        HirExpr e = stepValueExpr(step);
        return HirTensorInfoInference.isPureNothrowTensorExpr(e, module)
                || HirTensorFlashAttention.isNothrowViewChain(e, module);
    }

    private static boolean readsVar(HirExpr expr, int vid) {
        if (expr == null) {
            return false;
        }
        if (expr instanceof HirExpr.VarRead vr) {
            return vr.var().id() == vid;
        }
        boolean[] found = {false};
        expr.forEachChild(c -> {
            if (!found[0] && readsVar(c, vid)) {
                found[0] = true;
            }
        });
        return found[0];
    }

    private static void scanPrefixBeforeVar(
            HirExpr expr,
            int targetVid,
            Set<Integer> earlierDefVars,
            LiftCtx ctx,
            HirModule module,
            boolean[] seenTarget,
            boolean[] mayThrowBefore) {
        if (expr == null || seenTarget[0] || mayThrowBefore[0]) {
            return;
        }
        if (expr instanceof HirExpr.VarRead vr) {
            int id = vr.var().id();
            if (id == targetVid) {
                seenTarget[0] = true;
                return;
            }
            if (!earlierDefVars.contains(id)) {
                Integer cid = ctx.varToClass().get(id);
                if (cid != null && !isClassNothrow(ctx.graph(), cid)) {
                    mayThrowBefore[0] = true;
                }
            }
            return;
        }
        if (HirEffectAnalysis.isPureNothrowTerminating(expr, module)
                || HirTensorFlashAttention.isNothrowViewChain(expr, module)) {
            if (readsVar(expr, targetVid)) {
                seenTarget[0] = true;
            }
            return;
        }
        expr.forEachChild(c ->
                scanPrefixBeforeVar(
                        c, targetVid, earlierDefVars, ctx, module, seenTarget, mayThrowBefore));
        if (!seenTarget[0]) {
            mayThrowBefore[0] = true;
        }
    }
}
