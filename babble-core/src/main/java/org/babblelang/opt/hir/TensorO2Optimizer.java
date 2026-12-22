package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorCallPlan.OpKind;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.ir.egraph.EGraph;
import org.babblelang.ir.egraph.EGraphDagExtractor;
import org.babblelang.ir.egraph.TensorRules;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirPurity;
import org.babblelang.opt.HirRewriter;

/**
 * {@code -O2}-only tensor E-graph rewrite driver and sibling {@code MATMUL_MULTI} fusion helper
 * invoked by {@link TensorOptPass} ({@code BIP076-I3}).
 */
final class TensorO2Optimizer {
    private TensorO2Optimizer() {}

    static List<HirExpr> runEGraphOnStatements(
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

    static HirExpr optEGraphInsideExpr(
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

    private static List<HirExpr> optimizeSegment(
            HirTensorLifter.LiftedSegment seg, int ownerId, int[] nextVarId) {
        EGraph.CostModel costModel = TensorRules.costModel();
        List<EGraph.ExtractedDag> origDags = new ArrayList<>(seg.liveRootClassIds.size());
        for (int rid : seg.liveRootClassIds) {
            origDags.add(EGraphDagExtractor.extractDag(seg.graph, rid, costModel));
        }
        int origCost = HirTensorLowerer.evaluateDagCost(origDags, costModel);

        seg.graph.saturate(
                TensorRules.allRules(),
                TensorOptPass.TENSOR_MAX_ITERS,
                TensorOptPass.TENSOR_MAX_NODES);

        List<EGraph.ExtractedDag> bestDags = new ArrayList<>(seg.liveRootClassIds.size());
        for (int rid : seg.liveRootClassIds) {
            bestDags.add(EGraphDagExtractor.extractDag(seg.graph, rid, costModel));
        }
        int bestCost = HirTensorLowerer.evaluateDagCost(bestDags, costModel);
        if (bestCost >= origCost) {
            return null;
        }
        HirTensorLowerer lowerer =
                new HirTensorLowerer(seg.leaves, seg.origOps, ownerId, nextVarId);
        return lowerer.lowerSegment(seg, bestDags);
    }

    private static HirExpr optimizeStandalone(
            HirTensorLifter.LiftedExpr le, HirExpr origExpr, int ownerId, int[] nextVarId) {
        EGraph.CostModel costModel = TensorRules.costModel();
        EGraph.ExtractedDag origDag = EGraphDagExtractor.extractDag(le.graph, le.rootId, costModel);
        int origCost = HirTensorLowerer.evaluateDagCost(List.of(origDag), costModel);

        le.graph.saturate(
                TensorRules.allRules(),
                TensorOptPass.TENSOR_MAX_ITERS,
                TensorOptPass.TENSOR_MAX_NODES);

        EGraph.ExtractedDag bestDag = EGraphDagExtractor.extractDag(le.graph, le.rootId, costModel);
        int bestCost = HirTensorLowerer.evaluateDagCost(List.of(bestDag), costModel);
        if (bestCost >= origCost) {
            return null;
        }
        HirTensorLowerer lowerer = new HirTensorLowerer(le.leaves, le.origOps, ownerId, nextVarId);
        return lowerer.lowerStandalone(bestDag, origExpr);
    }

    // ---------------------------------------------------------------- -O2 Sibling MATMUL_MULTI

    private record MatmulCandidate(int idx, HirExpr.Def def, HirExpr.TensorOp op) {}

    static List<HirExpr> fuseSiblingMatmuls(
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
}
