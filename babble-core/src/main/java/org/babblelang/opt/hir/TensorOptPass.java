package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import org.babblelang.analysis.DimAlgebra;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorCallPlan.OpKind;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.ir.egraph.EGraph;
import org.babblelang.ir.egraph.TensorRules;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirPass;
import org.babblelang.opt.HirPurity;
import org.babblelang.opt.HirRewriter;
import org.babblelang.opt.PassContext;

/**
 * {@code BIP033-I5} &amp; {@code BIP076-I3} HIR tensor optimization pass:
 *
 * <ol>
 *   <li><b>{@code -O1} &amp; {@code -O2} view, metadata, and elementwise fusion</b>: cancels {@code
 *       transpose(transpose)}, composes {@code permute(permute)}, collapses {@code
 *       reshape(reshape)}, eliminates {@code relabel}, no-op {@code cast}, redundant {@code
 *       contiguous()}, static {@code rank()}/{@code size()}/{@code dim(i)}/{@code dtype()},
 *       redundant {@code as tensor of (...)}, and fuses elementwise chains into {@link
 *       HirExpr.TensorFusedKernel}.
 *   <li><b>{@code -O2} E-graph tensor algebra &amp; normalization/softmax fusion</b>: runs {@link
 *       HirTensorLifter} → {@link EGraph#saturate} ({@link TensorRules#allRules()}, {@value
 *       #TENSOR_MAX_ITERS} iters, {@value #TENSOR_MAX_NODES} e-nodes) → {@link EGraph#extractDag} →
 *       {@link HirTensorLowerer} only on blocks/expressions containing {@link HirExpr.TensorOp}.
 *   <li><b>{@code -O2} Sibling {@code MATMUL_MULTI} fusion</b>: coalesces straight-line {@code
 *       w_i.matmul(x)} projections sharing {@code VarRead(x)} and {@code accumDtypeName} into a
 *       single {@link OpKind#OP_MATMUL_MULTI} + {@link OpKind#OP_MATMUL_MULTI_GET} dispatch.
 * </ol>
 */
public final class TensorOptPass implements HirPass {
    public static final int TENSOR_MAX_ITERS = 8;
    public static final int TENSOR_MAX_NODES = 256;

    @Override
    public String name() {
        return "TensorOpt";
    }

    @Override
    public Result run(HirModule module, PassContext context) {
        boolean isO2 = context.optLevel() >= 2;
        int[] nextVarId = {module.nextVarId()};
        int[] rewrites = {0};
        HirModule updated =
                HirRewriter.rewriteModule(
                        module,
                        (ownerId, fnId, stmts) -> {
                            HirFunction fn = fnId >= 0 ? module.function(fnId) : null;
                            return rewriteStatements(
                                    module, fn, ownerId, stmts, isO2, nextVarId, rewrites);
                        },
                        e -> optStandaloneExpr(e, module, null, -1, isO2, nextVarId, rewrites),
                        () -> nextVarId[0]);
        return updated == module || rewrites[0] == 0
                ? Result.unchanged(module)
                : new Result(updated, rewrites[0]);
    }

    private List<HirExpr> rewriteStatements(
            HirModule module,
            HirFunction fn,
            int ownerId,
            List<HirExpr> stmts,
            boolean isO2,
            int[] nextVarId,
            int[] rewrites) {
        if (stmts.isEmpty()) {
            return stmts;
        }
        // 1. Recursively rewrite nested blocks/control-flow first
        List<HirExpr> rec = null;
        for (int i = 0; i < stmts.size(); i++) {
            HirExpr old = stmts.get(i);
            HirExpr nw = rewriteNestedExpr(old, module, fn, ownerId, isO2, nextVarId, rewrites);
            if (nw != old) {
                if (rec == null) {
                    rec = new ArrayList<>(stmts);
                }
                rec.set(i, nw);
            }
        }
        List<HirExpr> current = rec != null ? rec : stmts;

        // Fast skip when no TensorOp exists in this statement list
        if (!containsAnyTensorOp(current)) {
            return current;
        }

        // 2. -O2 E-graph tensor rewrite pass on segments + standalone tensor expressions
        if (isO2) {
            current = runEGraphOnStatements(current, module, fn, ownerId, nextVarId, rewrites);
        }

        // 3. Direct view/metadata algebra + elementwise TensorFusedKernel fusion
        List<HirExpr> afterDirect =
                HirRewriter.rewriteList(current, s -> optExpr(s, module, rewrites));

        // 4. -O2 Post-extraction sibling MATMUL_MULTI fusion
        if (isO2) {
            afterDirect = fuseSiblingMatmuls(afterDirect, module, ownerId, nextVarId, rewrites);
        }
        return afterDirect;
    }

    private HirExpr rewriteNestedExpr(
            HirExpr expr,
            HirModule module,
            HirFunction fn,
            int ownerId,
            boolean isO2,
            int[] nextVarId,
            int[] rewrites) {
        if (expr == null || expr instanceof HirExpr.Literally) {
            return expr; // BIP048-D5
        }
        if (expr instanceof HirExpr.Block b) {
            List<HirExpr> nb =
                    rewriteStatements(
                            module, fn, ownerId, b.statements(), isO2, nextVarId, rewrites);
            return nb == b.statements()
                    ? b
                    : new HirExpr.Block(
                            nb,
                            b.opensNamespaceScope(),
                            b.declaredNames(),
                            b.declaredVars(),
                            b.innerWideningRank(),
                            b.meta());
        }
        if (expr instanceof HirExpr.For f) {
            HirExpr iter =
                    rewriteNestedExpr(f.iterable(), module, fn, ownerId, isO2, nextVarId, rewrites);
            HirExpr.CountedRangeLoop cr = f.countedRange();
            if (cr != null) {
                HirExpr s =
                        rewriteNestedExpr(
                                cr.start(), module, fn, ownerId, isO2, nextVarId, rewrites);
                HirExpr e =
                        rewriteNestedExpr(cr.end(), module, fn, ownerId, isO2, nextVarId, rewrites);
                HirExpr st =
                        rewriteNestedExpr(
                                cr.step(), module, fn, ownerId, isO2, nextVarId, rewrites);
                if (s != cr.start() || e != cr.end() || st != cr.step()) {
                    cr =
                            new HirExpr.CountedRangeLoop(
                                    s, e, st, cr.inclusive(), cr.descending(), cr.elemKind());
                }
            }
            List<HirExpr> nb =
                    rewriteStatements(module, fn, ownerId, f.body(), isO2, nextVarId, rewrites);
            return (iter == f.iterable() && cr == f.countedRange() && nb == f.body())
                    ? f
                    : new HirExpr.For(
                            iter,
                            f.target(),
                            f.loopVar(),
                            f.bodyDeclaredVars(),
                            nb,
                            f.bodyWideningRank(),
                            f.elemSamTarget(),
                            cr,
                            f.meta());
        }
        if (expr instanceof HirExpr.Try t) {
            List<HirExpr> tb =
                    rewriteStatements(module, fn, ownerId, t.tryBody(), isO2, nextVarId, rewrites);
            List<HirExpr.HirCatch> nc = null;
            for (int i = 0; i < t.catches().size(); i++) {
                HirExpr.HirCatch cc = t.catches().get(i);
                List<HirExpr> cb =
                        rewriteStatements(
                                module, fn, ownerId, cc.body(), isO2, nextVarId, rewrites);
                if (cb != cc.body()) {
                    if (nc == null) nc = new ArrayList<>(t.catches());
                    nc.set(
                            i,
                            new HirExpr.HirCatch(
                                    cc.var(),
                                    cc.target(),
                                    cb,
                                    cc.declaredVars(),
                                    cc.opensNamespaceScope(),
                                    cc.declaredNames(),
                                    cc.wideningRank(),
                                    cc.line()));
                }
            }
            List<HirExpr> fb =
                    rewriteStatements(
                            module, fn, ownerId, t.finallyBody(), isO2, nextVarId, rewrites);
            if (tb == t.tryBody() && nc == null && fb == t.finallyBody()) {
                return t;
            }
            return new HirExpr.Try(
                    tb,
                    t.tryDeclaredVars(),
                    t.tryOpensNamespaceScope(),
                    t.tryDeclaredNames(),
                    t.tryWideningRank(),
                    nc != null ? nc : t.catches(),
                    fb,
                    t.finallyDeclaredVars(),
                    t.finallyOpensNamespaceScope(),
                    t.finallyDeclaredNames(),
                    t.finallyNothrow(),
                    t.hasFinally(),
                    t.meta());
        }
        return HirRewriter.rewriteChildren(
                expr, c -> rewriteNestedExpr(c, module, fn, ownerId, isO2, nextVarId, rewrites));
    }

    // ---------------------------------------------------------------- -O2 E-Graph driver

    private List<HirExpr> runEGraphOnStatements(
            List<HirExpr> stmts,
            HirModule module,
            HirFunction fn,
            int ownerId,
            int[] nextVarId,
            int[] rewrites) {
        HirTensorLifter lifter = new HirTensorLifter(module, fn);
        List<HirExpr> out = null;
        int i = 0;
        while (i < stmts.size()) {
            HirTensorLifter.LiftedSegment seg = lifter.tryLiftSegment(stmts, i);
            if (seg != null) {
                List<HirExpr> lowered = optimizeSegment(seg, ownerId, nextVarId);
                if (lowered != null) {
                    if (out == null) {
                        out = new ArrayList<>(stmts.size());
                        for (int k = 0; k < i; k++) {
                            out.add(stmts.get(k));
                        }
                    }
                    out.addAll(lowered);
                    rewrites[0]++;
                    i = seg.endIdx + 1;
                    continue;
                }
            }
            HirExpr cur = stmts.get(i);
            HirExpr opt = optEGraphInsideExpr(cur, lifter, ownerId, nextVarId, rewrites);
            if (opt != cur) {
                if (out == null) {
                    out = new ArrayList<>(stmts.size());
                    for (int k = 0; k < i; k++) {
                        out.add(stmts.get(k));
                    }
                }
                out.add(opt);
            } else if (out != null) {
                out.add(cur);
            }
            i++;
        }
        return out != null ? out : stmts;
    }

    private static List<HirExpr> optimizeSegment(
            HirTensorLifter.LiftedSegment seg, int ownerId, int[] nextVarId) {
        EGraph.CostModel costModel = TensorRules.costModel();
        List<EGraph.ExtractedDag> origDags = new ArrayList<>(seg.liveRootClassIds.size());
        for (int rid : seg.liveRootClassIds) {
            origDags.add(seg.graph.extractDag(rid, costModel));
        }
        int origCost = HirTensorLowerer.evaluateDagCost(origDags, costModel);

        seg.graph.saturate(TensorRules.allRules(), TENSOR_MAX_ITERS, TENSOR_MAX_NODES);

        List<EGraph.ExtractedDag> bestDags = new ArrayList<>(seg.liveRootClassIds.size());
        for (int rid : seg.liveRootClassIds) {
            bestDags.add(seg.graph.extractDag(rid, costModel));
        }
        int bestCost = HirTensorLowerer.evaluateDagCost(bestDags, costModel);
        if (bestCost >= origCost) {
            return null;
        }
        HirTensorLowerer lowerer =
                new HirTensorLowerer(seg.leaves, seg.origOps, ownerId, nextVarId);
        return lowerer.lowerSegment(seg, bestDags);
    }

    private HirExpr optEGraphInsideExpr(
            HirExpr expr, HirTensorLifter lifter, int ownerId, int[] nextVarId, int[] rewrites) {
        if (expr == null
                || expr instanceof HirExpr.Literally
                || expr instanceof HirExpr.Block
                || expr instanceof HirExpr.For
                || expr instanceof HirExpr.Try) {
            return expr;
        }
        if (HirTensorLifter.isLiftableExpr(expr)) {
            HirTensorLifter.LiftedExpr le = lifter.tryLiftExpr(expr);
            if (le != null) {
                HirExpr lowered = optimizeStandalone(le, expr, ownerId, nextVarId);
                if (lowered != null) {
                    rewrites[0]++;
                    return lowered;
                }
            }
        }
        return HirRewriter.rewriteChildren(
                expr, c -> optEGraphInsideExpr(c, lifter, ownerId, nextVarId, rewrites));
    }

    private static HirExpr optimizeStandalone(
            HirTensorLifter.LiftedExpr le, HirExpr origExpr, int ownerId, int[] nextVarId) {
        EGraph.CostModel costModel = TensorRules.costModel();
        EGraph.ExtractedDag origDag = le.graph.extractDag(le.rootId, costModel);
        int origCost = HirTensorLowerer.evaluateDagCost(List.of(origDag), costModel);

        le.graph.saturate(TensorRules.allRules(), TENSOR_MAX_ITERS, TENSOR_MAX_NODES);

        EGraph.ExtractedDag bestDag = le.graph.extractDag(le.rootId, costModel);
        int bestCost = HirTensorLowerer.evaluateDagCost(List.of(bestDag), costModel);
        if (bestCost >= origCost) {
            return null;
        }
        HirTensorLowerer lowerer = new HirTensorLowerer(le.leaves, le.origOps, ownerId, nextVarId);
        return lowerer.lowerStandalone(bestDag, origExpr);
    }

    private HirExpr optStandaloneExpr(
            HirExpr expr,
            HirModule module,
            HirFunction fn,
            int ownerId,
            boolean isO2,
            int[] nextVarId,
            int[] rewrites) {
        HirExpr cur = expr;
        if (isO2 && containsAnyTensorOp(List.of(cur))) {
            HirTensorLifter lifter = new HirTensorLifter(module, fn);
            cur = optEGraphInsideExpr(cur, lifter, ownerId, nextVarId, rewrites);
        }
        return optExpr(cur, module, rewrites);
    }

    // ---------------------------------------------------------------- -O2 Sibling MATMUL_MULTI

    private record MatmulCandidate(int idx, HirExpr.Def def, HirExpr.TensorOp op) {}

    private List<HirExpr> fuseSiblingMatmuls(
            List<HirExpr> stmts, HirModule module, int ownerId, int[] nextVarId, int[] rewrites) {
        if (stmts.size() < 2) {
            return stmts;
        }
        List<HirExpr> out = null;
        int i = 0;
        while (i < stmts.size()) {
            MatmulCandidate first = matchMatmulDef(stmts.get(i), i, module);
            if (first != null) {
                int xVarId = ((HirExpr.VarRead) first.op.args().get(0)).var().id();
                String accumDtype = first.op.plan().accumDtypeName();
                if (first.def.var().id() != xVarId
                        && !readsVar(first.op.target(), first.def.var().id())) {
                    List<MatmulCandidate> group = new ArrayList<>();
                    group.add(first);
                    Set<Integer> groupVarIds = new HashSet<>();
                    groupVarIds.add(first.def.var().id());
                    Set<Integer> interveningVarIds = new HashSet<>();

                    for (int j = i + 1; j < stmts.size(); j++) {
                        HirExpr sj = stmts.get(j);
                        MatmulCandidate cand = matchMatmulDef(sj, j, module);
                        if (cand != null
                                && ((HirExpr.VarRead) cand.op.args().get(0)).var().id() == xVarId
                                && Objects.equals(cand.op.plan().accumDtypeName(), accumDtype)
                                && cand.def.var().id() != xVarId
                                && !readsAnyVar(cand.op.target(), groupVarIds)
                                && !readsAnyVar(cand.op.target(), interveningVarIds)) {
                            group.add(cand);
                            groupVarIds.add(cand.def.var().id());
                            continue;
                        }
                        if (sj instanceof HirExpr.Def idDef
                                && idDef.var() != null
                                && !idDef.var().cell()
                                && idDef.var().id() != xVarId
                                && idDef.value() != null
                                && HirPurity.isPureNothrowTerminating(idDef.value(), module)
                                && !readsAnyVar(idDef.value(), groupVarIds)) {
                            interveningVarIds.add(idDef.var().id());
                            continue;
                        }
                        break;
                    }

                    if (group.size() >= 2) {
                        int endIdx = group.get(group.size() - 1).idx;
                        if (out == null) {
                            out = new ArrayList<>(stmts.size());
                            for (int k = 0; k < i; k++) {
                                out.add(stmts.get(k));
                            }
                        }
                        out.add(
                                buildMatmulMultiBlock(
                                        stmts, i, endIdx, group, accumDtype, ownerId, nextVarId));
                        rewrites[0]++;
                        i = endIdx + 1;
                        continue;
                    }
                }
            }
            if (out != null) {
                out.add(stmts.get(i));
            }
            i++;
        }
        return out != null ? out : stmts;
    }

    private static MatmulCandidate matchMatmulDef(HirExpr stmt, int idx, HirModule module) {
        if (!(stmt instanceof HirExpr.Def d)
                || d.var() == null
                || d.var().cell()
                || !(d.value() instanceof HirExpr.TensorOp to)
                || to.meta().checkedType() != null) {
            return null;
        }
        OpKind k = to.plan().kind();
        if (k != OpKind.OP_MATMUL && k != OpKind.OP_MATMUL_ACCUM) {
            return null;
        }
        if (to.target() == null
                || to.args().size() != 1
                || !(to.args().get(0) instanceof HirExpr.VarRead xr)
                || xr.var().cell()
                || !HirPurity.isPureNothrowTerminating(to.target(), module)) {
            return null;
        }
        return new MatmulCandidate(idx, d, to);
    }

    private static HirExpr buildMatmulMultiBlock(
            List<HirExpr> stmts,
            int startIdx,
            int endIdx,
            List<MatmulCandidate> group,
            String accumDtype,
            int ownerId,
            int[] nextVarId) {
        int line = group.get(0).def.meta().line();
        HirVar mmVar =
                new HirVar(
                        nextVarId[0]++,
                        "$mmMulti#" + nextVarId[0],
                        VariableKind.DEFINITION,
                        ownerId,
                        PrimitiveKind.NONE,
                        false,
                        true,
                        false,
                        true,
                        false,
                        false);
        List<HirExpr> weights = new ArrayList<>(group.size());
        for (MatmulCandidate mc : group) {
            weights.add(mc.op.target());
        }
        HirExpr.VarRead xRead = (HirExpr.VarRead) group.get(0).op.args().get(0);
        TensorCallPlan mmPlan =
                new TensorCallPlan(
                        OpKind.OP_MATMUL_MULTI,
                        null,
                        group.get(0).op.plan().dtypeName(),
                        accumDtype,
                        null,
                        null,
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false);
        HirExpr mmOp =
                new HirExpr.TensorOp(
                        mmPlan,
                        xRead,
                        List.of(),
                        weights,
                        false,
                        ExprMeta.of(line, PrimitiveKind.NONE));
        HirExpr mmDef =
                new HirExpr.Def(
                        mmVar.name(),
                        new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1),
                        mmVar,
                        mmOp,
                        ExprMeta.of(line, PrimitiveKind.NONE));

        List<HirExpr> blockStmts = new ArrayList<>((endIdx - startIdx) + 2);
        blockStmts.add(mmDef);
        int gIdx = 0;
        for (int idx = startIdx; idx <= endIdx; idx++) {
            if (gIdx < group.size() && group.get(gIdx).idx == idx) {
                MatmulCandidate mc = group.get(gIdx);
                int cLine = mc.def.meta().line();
                TensorCallPlan getPlan =
                        new TensorCallPlan(
                                OpKind.OP_MATMUL_MULTI_GET,
                                null,
                                mc.op.plan().dtypeName(),
                                null,
                                mc.op.plan().targetShape(),
                                null,
                                null,
                                null,
                                false,
                                false,
                                false,
                                false,
                                false,
                                false);
                HirExpr mmRead = new HirExpr.VarRead(mmVar, ExprMeta.of(cLine, PrimitiveKind.NONE));
                HirExpr idxConst =
                        new HirExpr.Const(gIdx, ExprMeta.of(cLine, PrimitiveKind.INT, true, false));
                HirExpr getOp =
                        new HirExpr.TensorOp(
                                getPlan, mmRead, List.of(), List.of(idxConst), false, mc.op.meta());
                blockStmts.add(
                        new HirExpr.Def(
                                mc.def.name(),
                                mc.def.target(),
                                mc.def.var(),
                                getOp,
                                mc.def.meta()));
                gIdx++;
            } else {
                blockStmts.add(stmts.get(idx));
            }
        }
        return new HirExpr.Block(
                blockStmts,
                false,
                new String[0],
                List.of(mmVar),
                -1,
                ExprMeta.of(line, PrimitiveKind.NONE));
    }

    // ---------------------------------------------------------------- -O1/-O2 direct expression
    // optimization

    private HirExpr optExpr(HirExpr expr, HirModule module, int[] rewrites) {
        if (expr instanceof HirExpr.Literally
                || expr instanceof HirExpr.Block
                || expr instanceof HirExpr.For
                || expr instanceof HirExpr.Try) {
            return expr; // BIP048-D5 & avoid re-traversing already-processed child statement blocks
        }
        HirExpr cur = HirRewriter.rewriteChildren(expr, c -> optExpr(c, module, rewrites));

        // 1. Static shape-check elimination on `x as tensor of (...)`
        if (cur instanceof HirExpr.As a
                && a.targetDescriptor() != null
                && a.targetDescriptor().startsWith("tensor|")) {
            if (staticallySatisfiesTensorDesc(a.left(), a.targetDescriptor())) {
                rewrites[0]++;
                return a.left();
            }
            return cur;
        }

        if (!(cur instanceof HirExpr.TensorOp op)) {
            return cur;
        }
        TensorCallPlan plan = op.plan();

        // 2. Algebraic view & metadata simplifications
        HirExpr simplified = simplifyTensorOp(op, plan, module, rewrites);
        if (simplified != op) {
            return simplified;
        }

        // 3. Elementwise kernel fusion
        HirExpr fused = tryFuse(op, rewrites);
        if (fused != op) {
            return fused;
        }
        return op;
    }

    private HirExpr simplifyTensorOp(
            HirExpr.TensorOp op, TensorCallPlan plan, HirModule module, int[] rewrites) {
        switch (plan.kind()) {
            case VIEW_RELABEL -> {
                if (op.target() != null) {
                    rewrites[0]++;
                    return op.target();
                }
            }
            case VIEW_TRANSPOSE -> {
                if (op.target() instanceof HirExpr.TensorOp inner
                        && inner.plan().kind() == OpKind.VIEW_TRANSPOSE) {
                    int[] o = plan.resolvedAxes();
                    int[] i = inner.plan().resolvedAxes();
                    if (o != null
                            && i != null
                            && o.length == 2
                            && i.length == 2
                            && ((o[0] == i[0] && o[1] == i[1]) || (o[0] == i[1] && o[1] == i[0]))) {
                        rewrites[0]++;
                        return inner.target();
                    }
                }
            }
            case VIEW_PERMUTE -> {
                int[] p2 = plan.resolvedAxes();
                if (p2 != null && isIdentityPerm(p2)) {
                    rewrites[0]++;
                    return op.target();
                }
                if (p2 != null
                        && op.target() instanceof HirExpr.TensorOp inner
                        && inner.plan().kind() == OpKind.VIEW_PERMUTE
                        && inner.plan().resolvedAxes() != null
                        && inner.plan().resolvedAxes().length == p2.length) {
                    int[] p1 = inner.plan().resolvedAxes();
                    int[] composed = new int[p2.length];
                    boolean valid = true;
                    for (int k = 0; k < p2.length; k++) {
                        int idx = p2[k] < 0 ? p2[k] + p1.length : p2[k];
                        if (idx < 0 || idx >= p1.length) {
                            valid = false;
                            break;
                        }
                        composed[k] = p1[idx] < 0 ? p1[idx] + p1.length : p1[idx];
                    }
                    if (valid) {
                        rewrites[0]++;
                        if (isIdentityPerm(composed)) {
                            return inner.target();
                        }
                        TensorCallPlan merged =
                                new TensorCallPlan(
                                        OpKind.VIEW_PERMUTE,
                                        plan.opDetail(),
                                        plan.dtypeName(),
                                        plan.accumDtypeName(),
                                        plan.targetShape(),
                                        composed,
                                        null,
                                        null,
                                        false,
                                        true,
                                        false,
                                        false,
                                        false,
                                        false);
                        return new HirExpr.TensorOp(
                                merged, inner.target(), List.of(), List.of(), false, op.meta());
                    }
                }
            }
            case VIEW_RESHAPE -> {
                if (op.target() instanceof HirExpr.TensorOp inner
                        && inner.plan().kind() == OpKind.VIEW_RESHAPE
                        && hasStaticSize(inner.plan().targetShape())
                        && hasStaticSize(plan.targetShape())) {
                    rewrites[0]++;
                    return new HirExpr.TensorOp(
                            plan, inner.target(), op.dims(), op.args(), false, op.meta());
                }
            }
            case OP_CAST -> {
                if (plan.opDetail() != null && plan.opDetail().equals(plan.dtypeName())) {
                    rewrites[0]++;
                    return op.target();
                }
            }
            case OP_CONTIGUOUS -> {
                if (isKnownContiguousProducer(op.target())) {
                    rewrites[0]++;
                    return op.target();
                }
            }
            case META_RANK -> {
                if (plan.targetShape() != null
                        && plan.targetShape().isFixedRank()
                        && isSideEffectFreeTarget(op.target(), module)) {
                    rewrites[0]++;
                    return new HirExpr.Const(
                            plan.targetShape().fixedRank(),
                            ExprMeta.of(op.meta().line(), PrimitiveKind.INT, true, false));
                }
            }
            case META_SIZE -> {
                OptionalLong sz = staticSize(plan.targetShape());
                if (sz.isPresent() && isSideEffectFreeTarget(op.target(), module)) {
                    rewrites[0]++;
                    return new HirExpr.Const(
                            sz.getAsLong(),
                            ExprMeta.of(op.meta().line(), PrimitiveKind.LONG, true, false));
                }
            }
            case META_DIM -> {
                if (plan.targetShape() != null
                        && plan.targetShape().isFixedRank()
                        && plan.resolvedAxes() != null
                        && plan.resolvedAxes().length == 1
                        && isSideEffectFreeTarget(op.target(), module)) {
                    int ax = plan.resolvedAxes()[0];
                    int rank = plan.targetShape().fixedRank();
                    if (ax < 0) ax += rank;
                    if (ax >= 0 && ax < rank) {
                        ShapeItem.Axis item = (ShapeItem.Axis) plan.targetShape().items().get(ax);
                        OptionalLong d = DimAlgebra.tryConstEval(item.dim());
                        if (d.isPresent()) {
                            rewrites[0]++;
                            return new HirExpr.Const(
                                    (int) d.getAsLong(),
                                    ExprMeta.of(op.meta().line(), PrimitiveKind.INT, true, false));
                        }
                    }
                }
            }
            case META_DTYPE -> {
                if (plan.dtypeName() != null && isSideEffectFreeTarget(op.target(), module)) {
                    rewrites[0]++;
                    return new HirExpr.Const(
                            plan.dtypeName(),
                            ExprMeta.of(op.meta().line(), PrimitiveKind.NONE, true, false));
                }
            }
            default -> {}
        }
        return op;
    }

    // ---------------------------------------------------------------- elementwise kernel fusion

    private HirExpr tryFuse(HirExpr.TensorOp op, int[] rewrites) {
        if (!isFusableOp(op)) {
            return op;
        }
        String dtype = op.plan().dtypeName();
        if (dtype == null || "bool".equals(dtype)) {
            return op;
        }
        boolean childFusable = isFusableChild(op.target(), dtype);
        if (!childFusable && op.plan().kind() == OpKind.OP_BINARY && !op.args().isEmpty()) {
            childFusable = isFusableChild(op.args().get(0), dtype);
        }
        if (!childFusable) {
            return op;
        }

        List<HirExpr> inputs = new ArrayList<>();
        List<HirExpr.FusedTensorStep> rawSteps = new ArrayList<>();
        collectFused(op, dtype, inputs, rawSteps);
        if (rawSteps.size() < 2 || rawSteps.size() > 16 || inputs.size() > 8) {
            return op;
        }
        rewrites[0]++;
        return finalizeFused(dtype, inputs, rawSteps, op.meta());
    }

    private int collectFused(
            HirExpr expr, String dtype, List<HirExpr> inputs, List<HirExpr.FusedTensorStep> steps) {
        if (expr instanceof HirExpr.TensorFusedKernel fk && dtype.equals(fk.dtypeName())) {
            int[] map = new int[fk.inputs().size() + fk.steps().size()];
            for (int i = 0; i < fk.inputs().size(); i++) {
                map[i] = inputs.size();
                inputs.add(fk.inputs().get(i));
            }
            for (int s = 0; s < fk.steps().size(); s++) {
                HirExpr.FusedTensorStep st = fk.steps().get(s);
                int lRef = map[st.leftRef()];
                int rRef = st.isUnary() ? -1 : map[st.rightRef()];
                int newStepIdx = steps.size();
                steps.add(new HirExpr.FusedTensorStep(st.op(), lRef, rRef, st.isUnary()));
                map[fk.inputs().size() + s] = -1 - newStepIdx;
            }
            return map[fk.inputs().size() + fk.steps().size() - 1];
        }
        if (expr instanceof HirExpr.TensorOp to
                && isFusableOp(to)
                && dtype.equals(to.plan().dtypeName())) {
            if (to.plan().kind() == OpKind.OP_UNARY) {
                int lRef = collectFused(to.target(), dtype, inputs, steps);
                if (lRef < -1000) return lRef;
                int stepIdx = steps.size();
                steps.add(new HirExpr.FusedTensorStep(to.plan().opDetail(), lRef, -1, true));
                return -1 - stepIdx;
            }
            if (to.plan().kind() == OpKind.OP_BINARY) {
                int lRef = collectFused(to.target(), dtype, inputs, steps);
                int rRef = collectFused(to.args().get(0), dtype, inputs, steps);
                if (lRef < -1000 || rRef < -1000) return -2000;
                int stepIdx = steps.size();
                steps.add(new HirExpr.FusedTensorStep(to.plan().opDetail(), lRef, rRef, false));
                return -1 - stepIdx;
            }
        }
        int idx = inputs.size();
        inputs.add(expr);
        return idx;
    }

    private HirExpr finalizeFused(
            String dtype,
            List<HirExpr> inputs,
            List<HirExpr.FusedTensorStep> rawSteps,
            ExprMeta meta) {
        int nIn = inputs.size();
        List<HirExpr.FusedTensorStep> fixed = new ArrayList<>(rawSteps.size());
        for (HirExpr.FusedTensorStep st : rawSteps) {
            int l = st.leftRef() < 0 ? nIn + (-1 - st.leftRef()) : st.leftRef();
            int r =
                    st.isUnary()
                            ? -1
                            : (st.rightRef() < 0 ? nIn + (-1 - st.rightRef()) : st.rightRef());
            fixed.add(new HirExpr.FusedTensorStep(st.op(), l, r, st.isUnary()));
        }
        return new HirExpr.TensorFusedKernel(dtype, fixed, inputs, false, meta);
    }

    private static boolean isFusableChild(HirExpr e, String dtype) {
        if (e instanceof HirExpr.TensorFusedKernel fk) {
            return dtype.equals(fk.dtypeName());
        }
        return e instanceof HirExpr.TensorOp to
                && isFusableOp(to)
                && dtype.equals(to.plan().dtypeName());
    }

    private static boolean isFusableOp(HirExpr.TensorOp op) {
        TensorCallPlan p = op.plan();
        if (p.kind() == OpKind.OP_UNARY) {
            return p.opDetail() != null;
        }
        if (p.kind() == OpKind.OP_BINARY) {
            if (p.leftBroadcastMap() != null) {
                return false;
            }
            if (p.scalarOnLeft() && !isFusableScalar(op.target(), p.dtypeName())) {
                return false;
            }
            if (p.scalarOnRight()
                    && (op.args().isEmpty() || !isFusableScalar(op.args().get(0), p.dtypeName()))) {
                return false;
            }
            String d = p.opDetail();
            return "ADD".equals(d)
                    || "SUB".equals(d)
                    || "MUL".equals(d)
                    || "DIV".equals(d)
                    || "MAX".equals(d)
                    || "MIN".equals(d);
        }
        return false;
    }

    private static boolean isFusableScalar(HirExpr expr, String dtype) {
        return expr.meta().kind().isNumeric() && !"long".equals(dtype);
    }

    // ---------------------------------------------------------------- helpers

    static boolean isKnownContiguousProducer(HirExpr e) {
        if (e instanceof HirExpr.TensorFusedKernel) {
            return true;
        }
        if (!(e instanceof HirExpr.TensorOp to)) {
            return false;
        }
        return switch (to.plan().kind()) {
            case FACTORY_ZEROS,
                    FACTORY_ONES,
                    FACTORY_EYE,
                    FACTORY_FULL,
                    FACTORY_OF,
                    FACTORY_ARANGE,
                    FACTORY_RAND,
                    FACTORY_FROM_ARRAY,
                    FACTORY_FROM_UNIQUE,
                    FACTORY_CONCAT,
                    FACTORY_STACK,
                    FACTORY_WHERE,
                    FACTORY_EINSUM,
                    OP_CONTIGUOUS,
                    OP_REPEAT_INTERLEAVE,
                    OP_SLICE_UPDATE,
                    OP_UNARY,
                    OP_BINARY,
                    OP_CLAMP,
                    OP_CAST,
                    OP_REDUCE,
                    OP_GATHER,
                    OP_MATMUL,
                    OP_MATMUL_ACCUM,
                    OP_MATMUL_MULTI_GET,
                    OP_DOT,
                    OP_RMS_NORM,
                    OP_RMS_NORM_DIV,
                    OP_LAYER_NORM,
                    OP_SOFTMAX,
                    BUILDER_BUILD ->
                    true;
            default -> false;
        };
    }

    private static boolean containsAnyTensorOp(List<HirExpr> stmts) {
        for (HirExpr s : stmts) {
            if (containsTensorOpExpr(s)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsTensorOpExpr(HirExpr expr) {
        if (expr == null || expr instanceof HirExpr.Literally) {
            return false;
        }
        if (expr instanceof HirExpr.TensorOp || expr instanceof HirExpr.As) {
            return true;
        }
        boolean[] found = {false};
        HirRewriter.rewriteChildren(
                expr,
                c -> {
                    if (!found[0] && containsTensorOpExpr(c)) {
                        found[0] = true;
                    }
                    return c;
                });
        return found[0];
    }

    private static boolean readsVar(HirExpr expr, int varId) {
        if (expr == null) return false;
        if (expr instanceof HirExpr.VarRead vr) {
            return vr.var().id() == varId;
        }
        boolean[] found = {false};
        HirRewriter.rewriteChildren(
                expr,
                c -> {
                    if (!found[0] && readsVar(c, varId)) {
                        found[0] = true;
                    }
                    return c;
                });
        return found[0];
    }

    private static boolean readsAnyVar(HirExpr expr, Set<Integer> varIds) {
        if (expr == null || varIds.isEmpty()) return false;
        if (expr instanceof HirExpr.VarRead vr) {
            return varIds.contains(vr.var().id());
        }
        boolean[] found = {false};
        HirRewriter.rewriteChildren(
                expr,
                c -> {
                    if (!found[0] && readsAnyVar(c, varIds)) {
                        found[0] = true;
                    }
                    return c;
                });
        return found[0];
    }

    private static boolean isSideEffectFreeTarget(HirExpr e, HirModule module) {
        if (e == null) return false;
        return e instanceof HirExpr.VarRead
                || e instanceof HirExpr.NameRead
                || HirPurity.isPureNothrowTerminating(e, module);
    }

    private static boolean isIdentityPerm(int[] perm) {
        for (int i = 0; i < perm.length; i++) {
            if (perm[i] != i) return false;
        }
        return true;
    }

    private static boolean hasStaticSize(TensorShape shape) {
        return staticSize(shape).isPresent();
    }

    private static OptionalLong staticSize(TensorShape shape) {
        if (shape == null || !shape.isFixedRank()) {
            return OptionalLong.empty();
        }
        long total = 1;
        for (ShapeItem item : shape.items()) {
            OptionalLong d = DimAlgebra.tryConstEval(((ShapeItem.Axis) item).dim());
            if (d.isEmpty() || d.getAsLong() < 0) {
                return OptionalLong.empty();
            }
            total *= d.getAsLong();
        }
        return OptionalLong.of(total);
    }

    private static boolean staticallySatisfiesTensorDesc(HirExpr expr, String desc) {
        if (!(expr instanceof HirExpr.TensorOp to)) {
            return false;
        }
        TensorCallPlan plan = to.plan();
        if (plan.dtypeName() == null || plan.targetShape() == null) {
            return false;
        }
        int lastPipe = desc.lastIndexOf('|');
        if (lastPipe < 0) return false;
        String payload = desc.substring(lastPipe + 1);
        String[] parts = payload.split(":", -1);
        if (parts.length < 2) return false;
        if (!"*".equals(parts[0]) && !parts[0].equals(plan.dtypeName())) {
            return false;
        }
        int expRank = Integer.parseInt(parts[1]);
        if (expRank < 0) {
            return true;
        }
        if (!plan.targetShape().isFixedRank() || plan.targetShape().fixedRank() != expRank) {
            return false;
        }
        if (parts.length >= 3 && !parts[2].isEmpty()) {
            String[] dims = parts[2].split(",", -1);
            for (int i = 0; i < dims.length; i++) {
                int exp = Integer.parseInt(dims[i]);
                if (exp >= 0) {
                    ShapeItem.Axis ax = (ShapeItem.Axis) plan.targetShape().items().get(i);
                    OptionalLong actual = DimAlgebra.tryConstEval(ax.dim());
                    if (actual.isEmpty() || actual.getAsLong() != exp) {
                        return false;
                    }
                }
            }
        }
        return true;
    }
}
