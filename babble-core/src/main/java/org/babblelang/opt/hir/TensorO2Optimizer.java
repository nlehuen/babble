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
import org.babblelang.ir.egraph.TensorCostModel;
import org.babblelang.ir.egraph.TensorRules;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.ir.hir.HirMatchers;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirEffectAnalysis;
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
        if (lifter.isLiftable(expr)) {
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
        EGraph.RichCostModel costModel = TensorRules.richCostModel();
        List<EGraph.ExtractedDag> origDags = new ArrayList<>(seg.liveRootClassIds.size());
        for (int rid : seg.liveRootClassIds) {
            origDags.add(EGraphDagExtractor.extractDag(seg.graph, rid, costModel));
        }
        int origCost = TensorCostModel.evaluateDagCost(origDags);

        int maxNodes = TensorRules.configuredMaxNodes();
        seg.graph.saturateStaged(TensorRules.stages(maxNodes), maxNodes);

        List<EGraph.ExtractedDag> bestDags = new ArrayList<>(seg.liveRootClassIds.size());
        for (int rid : seg.liveRootClassIds) {
            bestDags.add(EGraphDagExtractor.extractDag(seg.graph, rid, costModel));
        }
        int bestCost = TensorCostModel.evaluateDagCost(bestDags);
        if (bestCost >= origCost) {
            return null;
        }
        HirTensorLowerer lowerer =
                new HirTensorLowerer(seg.leaves, seg.origOps, seg.dimBindings, ownerId, nextVarId);
        return lowerer.lowerSegment(seg, bestDags);
    }

    private static HirExpr optimizeStandalone(
            HirTensorLifter.LiftedExpr le, HirExpr origExpr, int ownerId, int[] nextVarId) {
        EGraph.RichCostModel costModel = TensorRules.richCostModel();
        EGraph.ExtractedDag origDag = EGraphDagExtractor.extractDag(le.graph, le.rootId, costModel);
        int origCost = TensorCostModel.evaluateDagCost(List.of(origDag));

        int maxNodes = TensorRules.configuredMaxNodes();
        le.graph.saturateStaged(TensorRules.stages(maxNodes), maxNodes);

        EGraph.ExtractedDag bestDag = EGraphDagExtractor.extractDag(le.graph, le.rootId, costModel);
        int bestCost = TensorCostModel.evaluateDagCost(List.of(bestDag));
        if (bestCost >= origCost) {
            return null;
        }
        HirTensorLowerer lowerer =
                new HirTensorLowerer(le.leaves, le.origOps, le.dimBindings, ownerId, nextVarId);
        return lowerer.lowerStandalone(bestDag, origExpr);
    }

    // ---------------------------------------------------------------- -O2 Dual-Output Residual +
    // Norm Coalescing (BIP085-D5)

    private record AddStmt(
            int idx,
            HirExpr originalStmt,
            HirVar targetVar,
            boolean isDef,
            HirExpr.Def defNode,
            HirExpr.VarAssign assignNode,
            HirExpr.Intrinsic addOp) {}

    private record NormMatch(
            int idx,
            HirExpr originalStmt,
            HirVar targetVar,
            boolean isDef,
            HirExpr.Def defNode,
            HirExpr.VarAssign assignNode,
            List<HirExpr> prefixStmts,
            List<HirVar> prefixDeclaredVars,
            HirExpr.Intrinsic normOp) {}

    /**
     * Coalesces straight-line dual-output residual add + norm sequences (both {@code def h = x + r}
     * and loop-carried {@code var x = x + r} followed by direct or inlined-{@link HirExpr.Block}
     * {@code OP_RMS_NORM}/{@code OP_RMS_NORM_DIV}/{@code OP_LAYER_NORM}) into a single {@code
     * OP_ADD_*_NORM_PAIR} + {@code OP_TENSOR_PAIR_GET} dispatch ({@code BIP085-D5}).
     */
    static List<HirExpr> fuseResidualNorms(
            List<HirExpr> stmts,
            HirModule module,
            HirFunction fn,
            int ownerId,
            int[] nextVarId,
            int[] rewrites) {
        if (stmts.size() < 2) {
            return stmts;
        }
        Set<Integer> reusableVars = null;
        List<HirExpr> out = null;
        int i = 0;
        while (i < stmts.size()) {
            AddStmt add = matchResidualAdd(stmts.get(i), i);
            if (add != null) {
                int hVarId = add.targetVar.id();
                Set<Integer> interveningVars = new HashSet<>();
                NormMatch match = null;
                for (int j = i + 1; j < stmts.size(); j++) {
                    HirExpr sj = stmts.get(j);
                    NormMatch cand = matchNormConsumer(sj, j, hVarId, module, ownerId, nextVarId);
                    if (cand != null) {
                        boolean conflict = false;
                        for (HirExpr a : tensorArgs(cand.normOp)) {
                            if (readsVarOrAny(a, hVarId, interveningVars)) {
                                conflict = true;
                                break;
                            }
                        }
                        for (HirExpr ps : cand.prefixStmts) {
                            if (readsVarOrAny(ps, hVarId, interveningVars)) {
                                conflict = true;
                                break;
                            }
                        }
                        if (!conflict) {
                            match = cand;
                        }
                        break;
                    }
                    if (sj instanceof HirExpr.Def idDef
                            && idDef.var() != null
                            && !idDef.var().cell()
                            && idDef.var().id() != hVarId
                            && idDef.value() != null
                            && isPureNothrowForHoist(idDef.value(), module)
                            && !readsVar(idDef.value(), hVarId)) {
                        interveningVars.add(idDef.var().id());
                        continue;
                    }
                    break;
                }
                if (match != null) {
                    if (reusableVars == null) {
                        reusableVars = FbipReusePass.findReusableTensorVars(fn);
                    }
                    if (out == null) {
                        out = new ArrayList<>(stmts.size());
                        for (int k = 0; k < i; k++) {
                            out.add(stmts.get(k));
                        }
                    }
                    out.add(
                            buildResidualNormPairBlock(
                                    stmts, add, match, reusableVars, ownerId, nextVarId));
                    rewrites[0]++;
                    i = match.idx + 1;
                    continue;
                }
            }
            if (out != null) {
                out.add(stmts.get(i));
            }
            i++;
        }
        return out != null ? out : stmts;
    }

    private static AddStmt matchResidualAdd(HirExpr stmt, int idx) {
        HirVar targetVar;
        HirExpr rhs;
        boolean isDef;
        HirExpr.Def defNode = null;
        HirExpr.VarAssign assignNode = null;
        if (stmt instanceof HirExpr.Def d && d.var() != null && !d.var().cell()) {
            targetVar = d.var();
            rhs = d.value();
            isDef = true;
            defNode = d;
        } else if (stmt instanceof HirExpr.VarAssign va
                && va.operator() == null
                && va.var() != null
                && !va.var().cell()) {
            targetVar = va.var();
            rhs = va.value();
            isDef = false;
            assignNode = va;
        } else {
            return null;
        }
        HirExpr.Intrinsic toIn = HirMatchers.asTensorOp(rhs);
        HirIntrinsic.TensorOp to = toIn != null ? HirMatchers.tensorOp(toIn) : null;
        if (to == null
                || toIn.meta().checkedType() != null
                || to.plan() == null
                || to.plan().kind() != OpKind.OP_BINARY
                || !"ADD".equals(to.plan().opDetail())
                || to.plan().scalarOnLeft()
                || to.plan().scalarOnRight()
                || to.plan().leftBroadcastMap() != null
                || to.plan().rightBroadcastMap() != null
                || toIn.receiver() == null
                || to.callArgs(toIn.args()).size() != 1) {
            return null;
        }
        return new AddStmt(idx, stmt, targetVar, isDef, defNode, assignNode, toIn);
    }

    private static NormMatch matchNormConsumer(
            HirExpr stmt, int idx, int hVarId, HirModule module, int ownerId, int[] nextVarId) {
        HirVar targetVar;
        HirExpr rhs;
        boolean isDef;
        HirExpr.Def defNode = null;
        HirExpr.VarAssign assignNode = null;
        if (stmt instanceof HirExpr.Def d && d.var() != null && !d.var().cell()) {
            targetVar = d.var();
            rhs = d.value();
            isDef = true;
            defNode = d;
        } else if (stmt instanceof HirExpr.VarAssign va
                && va.operator() == null
                && va.var() != null
                && !va.var().cell()) {
            targetVar = va.var();
            rhs = va.value();
            isDef = false;
            assignNode = va;
        } else {
            return null;
        }
        if (targetVar.id() == hVarId || rhs == null) {
            return null;
        }
        List<HirExpr> prefixStmts = new ArrayList<>();
        List<HirVar> prefixVars = new ArrayList<>();
        Set<Integer> hAliases = new HashSet<>();
        hAliases.add(hVarId);
        HirExpr tail = rhs;
        while (tail instanceof HirExpr.Block blk
                && !blk.opensNamespaceScope()
                && !blk.statements().isEmpty()
                && blk.meta().checkedType() == null) {
            List<HirExpr> bs = blk.statements();
            for (int k = 0; k < bs.size() - 1; k++) {
                HirExpr s = bs.get(k);
                if (s instanceof HirExpr.Def pd
                        && pd.var() != null
                        && !pd.var().cell()
                        && pd.value() != null) {
                    if (pd.value() instanceof HirExpr.VarRead vr
                            && hAliases.contains(vr.var().id())) {
                        hAliases.add(pd.var().id());
                        continue;
                    }
                    if (isPureNothrowForHoist(pd.value(), module)) {
                        prefixStmts.add(pd);
                        prefixVars.add(pd.var());
                        continue;
                    }
                }
                return null;
            }
            tail = bs.get(bs.size() - 1);
        }
        HirExpr.Call dbc = HirMatchers.asDirectBabble(tail);
        if (dbc != null) {
            HirCallTarget.DirectBabble db = HirMatchers.directBabble(dbc);
            if (db.targetFunctionId() >= 0
                    && db.externalTarget() == null
                    && dbc.meta().checkedType() == null) {
                return matchDirectCallNorm(
                        idx,
                        stmt,
                        targetVar,
                        isDef,
                        defNode,
                        assignNode,
                        dbc,
                        db,
                        hAliases,
                        prefixStmts,
                        prefixVars,
                        module,
                        ownerId,
                        nextVarId);
            }
        }
        HirExpr.Intrinsic normIn = HirMatchers.asTensorOp(tail);
        HirIntrinsic.TensorOp normOp = normIn != null ? HirMatchers.tensorOp(normIn) : null;
        if (normOp == null || normIn.meta().checkedType() != null || normOp.plan() == null) {
            return null;
        }
        OpKind k = normOp.plan().kind();
        if (k != OpKind.OP_RMS_NORM && k != OpKind.OP_RMS_NORM_DIV && k != OpKind.OP_LAYER_NORM) {
            return null;
        }
        if (!(normIn.receiver() instanceof HirExpr.VarRead vr)
                || !hAliases.contains(vr.var().id())) {
            return null;
        }
        // Ensure no other norm arg or prefix stmt reads any hAlias (which would be dropped)
        for (HirExpr a : normOp.callArgs(normIn.args())) {
            if (readsAnyVar(a, hAliases)) {
                return null;
            }
        }
        for (HirExpr ps : prefixStmts) {
            if (readsAnyVar(ps, hAliases)) {
                return null;
            }
        }
        return new NormMatch(
                idx, stmt, targetVar, isDef, defNode, assignNode, prefixStmts, prefixVars, normIn);
    }

    private static NormMatch matchDirectCallNorm(
            int idx,
            HirExpr stmt,
            HirVar targetVar,
            boolean isDef,
            HirExpr.Def defNode,
            HirExpr.VarAssign assignNode,
            HirExpr.Call dbc,
            HirCallTarget.DirectBabble db,
            Set<Integer> hAliases,
            List<HirExpr> outerPrefixStmts,
            List<HirVar> outerPrefixVars,
            HirModule module,
            int ownerId,
            int[] nextVarId) {
        HirFunction fn = module.function(db.targetFunctionId());
        if (fn == null
                || fn.namespaceScope()
                || fn.params().isEmpty()
                || fn.params().size() != dbc.args().size()
                || fn.body().isEmpty()
                || fn.body().size() > 6) {
            return null;
        }
        if (!(dbc.argExpr(0) instanceof HirExpr.VarRead arg0)
                || !hAliases.contains(arg0.var().id())) {
            return null;
        }
        for (int p = 1; p < dbc.args().size(); p++) {
            HirExpr arg = dbc.argExpr(p);
            if (arg == null || readsAnyVar(arg, hAliases) || !isPureNothrowForHoist(arg, module)) {
                return null;
            }
        }
        List<HirExpr> body = fn.body();
        HirExpr last = body.get(body.size() - 1);
        if (last instanceof HirExpr.Return ret) {
            last = ret.value();
        }
        HirExpr.Intrinsic bodyNormIn = HirMatchers.asTensorOp(last);
        HirIntrinsic.TensorOp bodyNorm =
                bodyNormIn != null ? HirMatchers.tensorOp(bodyNormIn) : null;
        if (bodyNorm == null
                || bodyNormIn.meta().checkedType() != null
                || bodyNorm.plan() == null) {
            return null;
        }
        OpKind k = bodyNorm.plan().kind();
        if (k != OpKind.OP_RMS_NORM && k != OpKind.OP_RMS_NORM_DIV && k != OpKind.OP_LAYER_NORM) {
            return null;
        }
        int p0Id = fn.params().get(0).var().id();
        if (!(bodyNormIn.receiver() instanceof HirExpr.VarRead tvr) || tvr.var().id() != p0Id) {
            return null;
        }
        for (HirExpr na : bodyNorm.callArgs(bodyNormIn.args())) {
            if (readsVar(na, p0Id)) {
                return null;
            }
        }
        for (int b = 0; b < body.size() - 1; b++) {
            HirExpr bs = body.get(b);
            if (!(bs instanceof HirExpr.Def bd)
                    || bd.var() == null
                    || bd.var().cell()
                    || bd.value() == null
                    || readsVar(bd.value(), p0Id)
                    || !isPureNothrowForHoist(bd.value(), module)) {
                return null;
            }
        }
        // Build fresh parameter & body-local substitutions (preserving single evaluation of args)
        int line = dbc.meta().line();
        List<HirExpr> prefixStmts = new ArrayList<>(outerPrefixStmts);
        List<HirVar> prefixVars = new ArrayList<>(outerPrefixVars);
        java.util.Map<Integer, HirExpr> subst = new java.util.HashMap<>();
        subst.put(p0Id, dbc.argExpr(0));
        for (int p = 1; p < fn.params().size(); p++) {
            HirVar pv = fn.params().get(p).var();
            HirExpr arg = dbc.argExpr(p);
            if (arg instanceof HirExpr.VarRead || arg instanceof HirExpr.Const) {
                subst.put(pv.id(), arg);
            } else {
                HirVar tmp =
                        new HirVar(
                                nextVarId[0]++,
                                "$rnArg#" + nextVarId[0],
                                VariableKind.DEFINITION,
                                ownerId,
                                pv.primitiveKind(),
                                false,
                                true,
                                false,
                                true,
                                false,
                                false);
                prefixVars.add(tmp);
                prefixStmts.add(
                        new HirExpr.Def(
                                tmp.name(),
                                new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1),
                                tmp,
                                arg,
                                ExprMeta.of(line, PrimitiveKind.NONE)));
                subst.put(
                        pv.id(),
                        new HirExpr.VarRead(
                                tmp, ExprMeta.of(line, tmp.primitiveKind(), false, false)));
            }
        }
        for (int b = 0; b < body.size() - 1; b++) {
            HirExpr.Def bd = (HirExpr.Def) body.get(b);
            HirVar fresh =
                    new HirVar(
                            nextVarId[0]++,
                            "$rnLoc#" + nextVarId[0],
                            VariableKind.DEFINITION,
                            ownerId,
                            bd.var().primitiveKind(),
                            false,
                            true,
                            false,
                            true,
                            false,
                            false);
            HirExpr val = substituteVars(bd.value(), subst);
            prefixVars.add(fresh);
            prefixStmts.add(
                    new HirExpr.Def(
                            fresh.name(),
                            new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1),
                            fresh,
                            val,
                            ExprMeta.of(line, PrimitiveKind.NONE)));
            subst.put(
                    bd.var().id(),
                    new HirExpr.VarRead(
                            fresh, ExprMeta.of(line, fresh.primitiveKind(), false, false)));
        }
        HirExpr.Intrinsic substNorm = (HirExpr.Intrinsic) substituteVars(bodyNormIn, subst);
        return new NormMatch(
                idx,
                stmt,
                targetVar,
                isDef,
                defNode,
                assignNode,
                prefixStmts,
                prefixVars,
                substNorm);
    }

    private static HirExpr substituteVars(HirExpr expr, java.util.Map<Integer, HirExpr> subst) {
        if (expr == null) {
            return null;
        }
        if (expr instanceof HirExpr.VarRead vr) {
            HirExpr repl = subst.get(vr.var().id());
            return repl != null ? repl : vr;
        }
        return HirRewriter.rewriteChildren(expr, c -> substituteVars(c, subst));
    }

    private static boolean sameVarOperand(HirExpr a, HirExpr b) {
        HirExpr ua = HirMatchers.isMove(a) ? ((HirExpr.Annotation) a).operand() : a;
        HirExpr ub = HirMatchers.isMove(b) ? ((HirExpr.Annotation) b).operand() : b;
        return ua instanceof HirExpr.VarRead va
                && ub instanceof HirExpr.VarRead vb
                && va.var().id() == vb.var().id();
    }

    private static HirExpr buildResidualNormPairBlock(
            List<HirExpr> stmts,
            AddStmt add,
            NormMatch norm,
            Set<Integer> reusableVars,
            int ownerId,
            int[] nextVarId) {
        int line = add.originalStmt.meta().line();
        HirVar pairVar =
                new HirVar(
                        nextVarId[0]++,
                        "$rnPair#" + nextVarId[0],
                        VariableKind.DEFINITION,
                        ownerId,
                        PrimitiveKind.NONE,
                        false,
                        true,
                        false,
                        true,
                        false,
                        false);

        TensorCallPlan nPlan = tensorPlan(norm.normOp);
        OpKind pairKind =
                switch (nPlan.kind()) {
                    case OP_RMS_NORM_DIV -> OpKind.OP_ADD_RMS_NORM_DIV_PAIR;
                    case OP_LAYER_NORM -> OpKind.OP_ADD_LAYER_NORM_PAIR;
                    default -> OpKind.OP_ADD_RMS_NORM_PAIR;
                };
        HirExpr xExpr = add.addOp.receiver();
        HirExpr rExpr = tensorArgs(add.addOp).get(0);
        boolean reuseX =
                ((HirIntrinsic.TensorOp) add.addOp.op()).reuseFirstUnique()
                        || FbipReusePass.isReusableUniqueTensor(xExpr, reusableVars);
        boolean reuseR =
                pairKind != OpKind.OP_ADD_LAYER_NORM_PAIR
                        && !sameVarOperand(xExpr, rExpr)
                        && FbipReusePass.isReusableUniqueTensor(rExpr, reusableVars);
        String pairDetail =
                reuseR
                        ? TensorCallPlan.withDetailFlag(nPlan.opDetail(), "reuseB")
                        : nPlan.opDetail();
        TensorCallPlan pairPlan =
                new TensorCallPlan(
                        pairKind,
                        pairDetail,
                        nPlan.dtypeName(),
                        nPlan.accumDtypeName(),
                        nPlan.targetShape(),
                        nPlan.resolvedAxes(),
                        null,
                        null,
                        nPlan.keepDims(),
                        false,
                        false,
                        false,
                        false,
                        false);
        List<HirExpr> pairArgs = new ArrayList<>(1 + tensorArgs(norm.normOp).size());
        pairArgs.add(rExpr);
        pairArgs.addAll(tensorArgs(norm.normOp));
        HirExpr pairOp =
                HirExpr.Intrinsic.tensorOp(
                        pairPlan,
                        xExpr,
                        List.of(),
                        pairArgs,
                        reuseX,
                        ExprMeta.of(line, PrimitiveKind.NONE));
        HirExpr pairDef =
                new HirExpr.Def(
                        pairVar.name(),
                        new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1),
                        pairVar,
                        pairOp,
                        ExprMeta.of(line, PrimitiveKind.NONE));

        HirExpr get0 =
                HirExpr.Intrinsic.tensorOp(
                        new TensorCallPlan(
                                OpKind.OP_TENSOR_PAIR_GET,
                                null,
                                tensorPlan(add.addOp).dtypeName(),
                                null,
                                tensorPlan(add.addOp).targetShape(),
                                null,
                                null,
                                null,
                                false,
                                false,
                                false,
                                false,
                                false,
                                false),
                        new HirExpr.VarRead(pairVar, ExprMeta.of(line, PrimitiveKind.NONE)),
                        List.of(),
                        List.of(
                                new HirExpr.Const(
                                        0, ExprMeta.of(line, PrimitiveKind.INT, true, false))),
                        false,
                        add.addOp.meta());
        int nLine = norm.normOp.meta().line();
        HirExpr get1 =
                HirExpr.Intrinsic.tensorOp(
                        new TensorCallPlan(
                                OpKind.OP_TENSOR_PAIR_GET,
                                null,
                                nPlan.dtypeName(),
                                null,
                                nPlan.targetShape(),
                                null,
                                null,
                                null,
                                false,
                                false,
                                false,
                                false,
                                false,
                                false),
                        new HirExpr.VarRead(pairVar, ExprMeta.of(nLine, PrimitiveKind.NONE)),
                        List.of(),
                        List.of(
                                new HirExpr.Const(
                                        1, ExprMeta.of(nLine, PrimitiveKind.INT, true, false))),
                        false,
                        norm.normOp.meta());

        HirExpr hAssign =
                add.isDef
                        ? new HirExpr.Def(
                                add.defNode.name(),
                                add.defNode.target(),
                                add.defNode.var(),
                                get0,
                                add.defNode.meta())
                        : new HirExpr.VarAssign(
                                add.assignNode.var(),
                                add.assignNode.operator(),
                                get0,
                                add.assignNode.targetText(),
                                add.assignNode.valueText(),
                                add.assignNode.meta());
        HirExpr yAssign =
                norm.isDef
                        ? new HirExpr.Def(
                                norm.defNode.name(),
                                norm.defNode.target(),
                                norm.defNode.var(),
                                get1,
                                norm.defNode.meta())
                        : new HirExpr.VarAssign(
                                norm.assignNode.var(),
                                norm.assignNode.operator(),
                                get1,
                                norm.assignNode.targetText(),
                                norm.assignNode.valueText(),
                                norm.assignNode.meta());

        List<HirExpr> blockStmts = new ArrayList<>();
        blockStmts.addAll(norm.prefixStmts);
        blockStmts.add(pairDef);
        blockStmts.add(hAssign);
        for (int k = add.idx + 1; k < norm.idx; k++) {
            blockStmts.add(stmts.get(k));
        }
        blockStmts.add(yAssign);

        List<HirVar> declared = new ArrayList<>(1 + norm.prefixDeclaredVars.size());
        declared.addAll(norm.prefixDeclaredVars);
        declared.add(pairVar);
        return new HirExpr.Block(
                blockStmts,
                false,
                new String[0],
                List.copyOf(declared),
                -1,
                ExprMeta.of(line, PrimitiveKind.NONE));
    }

    private static boolean isPureNothrowForHoist(HirExpr expr, HirModule module) {
        return HirTensorInfoInference.isPureNothrowTensorExpr(expr, module);
    }

    // ---------------------------------------------------------------- -O2 Sibling MATMUL_MULTI

    private record MatmulCandidate(int idx, HirExpr.Def def, HirExpr.Intrinsic op, HirExpr bias) {}

    static List<HirExpr> fuseSiblingMatmuls(
            List<HirExpr> stmts, HirModule module, int ownerId, int[] nextVarId, int[] rewrites) {
        return fuseSiblingMatmuls(stmts, module, null, ownerId, nextVarId, rewrites);
    }

    static List<HirExpr> fuseSiblingMatmuls(
            List<HirExpr> stmts,
            HirModule module,
            HirFunction fn,
            int ownerId,
            int[] nextVarId,
            int[] rewrites) {
        if (stmts.size() < 2) {
            return stmts;
        }
        java.util.Map<Integer, org.babblelang.ir.egraph.TensorInfo> varInfos = null;
        List<HirExpr> out = null;
        int i = 0;
        while (i < stmts.size()) {
            MatmulCandidate first = matchMatmulDef(stmts.get(i), i, module);
            if (first != null) {
                HirExpr.VarRead xRead = (HirExpr.VarRead) tensorArgs(first.op).get(0);
                int xVarId = xRead.var().id();
                boolean xImmutable = !xRead.var().mutable();
                String accumDtype = tensorPlan(first.op).accumDtypeName();
                if (first.def.var().id() != xVarId
                        && !readsVar(first.op.receiver(), first.def.var().id())
                        && (first.bias == null || !readsVar(first.bias, first.def.var().id()))) {
                    List<MatmulCandidate> group = new ArrayList<>();
                    group.add(first);
                    Set<Integer> groupVarIds = new HashSet<>();
                    groupVarIds.add(first.def.var().id());
                    Set<Integer> interveningVarIds = new HashSet<>();
                    boolean crossedEffectful = false;

                    for (int j = i + 1; j < stmts.size(); j++) {
                        HirExpr sj = stmts.get(j);
                        MatmulCandidate cand = matchMatmulDef(sj, j, module);
                        if (cand != null
                                && ((HirExpr.VarRead) tensorArgs(cand.op).get(0)).var().id()
                                        == xVarId
                                && Objects.equals(tensorPlan(cand.op).accumDtypeName(), accumDtype)
                                && cand.def.var().id() != xVarId
                                && !readsAnyVar(cand.op.receiver(), groupVarIds)
                                && !readsAnyVar(cand.op.receiver(), interveningVarIds)
                                && (cand.bias == null
                                        || (!readsAnyVar(cand.bias, groupVarIds)
                                                && !readsAnyVar(cand.bias, interveningVarIds)))) {
                            if (crossedEffectful) {
                                if (varInfos == null) {
                                    varInfos =
                                            HirTensorInfoInference.collectFunctionVarInfos(
                                                    fn, module);
                                }
                                if (!isStaticallySafeToHoist(cand, xVarId, varInfos, module)) {
                                    // Cannot hoist this candidate across earlier side effects;
                                    // still safe to keep scanning if its own def is side-effect
                                    // free, else stop.
                                    interveningVarIds.add(cand.def.var().id());
                                    continue;
                                }
                            }
                            group.add(cand);
                            groupVarIds.add(cand.def.var().id());
                            continue;
                        }
                        if (sj instanceof HirExpr.Def idDef
                                && idDef.var() != null
                                && !idDef.var().cell()
                                && idDef.var().id() != xVarId
                                && idDef.value() != null
                                && HirEffectAnalysis.isPureNothrowTerminating(
                                        idDef.value(), module)) {
                            interveningVarIds.add(idDef.var().id());
                            continue;
                        }
                        if (xImmutable && canScanPastStatement(sj, xVarId)) {
                            collectAssignedAndDeclaredVars(sj, interveningVarIds);
                            crossedEffectful = true;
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

    private static boolean canScanPastStatement(HirExpr stmt, int xVarId) {
        if (stmt == null) {
            return true;
        }
        if (stmt instanceof HirExpr.Return
                || stmt instanceof HirExpr.Throw
                || stmt instanceof HirExpr.Break
                || stmt instanceof HirExpr.Continue
                || stmt instanceof HirExpr.Try
                || stmt instanceof HirExpr.Parallel
                || stmt instanceof HirExpr.Literally) {
            return false;
        }
        if (stmt instanceof HirExpr.VarAssign a && a.var() != null && a.var().id() == xVarId) {
            return false;
        }
        if (stmt instanceof HirExpr.Def d && d.var() != null && d.var().id() == xVarId) {
            return false;
        }
        boolean[] ok = {true};
        stmt.forEachChild(c -> {
            if (ok[0] && !canScanPastStatement(c, xVarId)) {
                ok[0] = false;
            }
        });
        return ok[0];
    }

    private static void collectAssignedAndDeclaredVars(HirExpr expr, Set<Integer> out) {
        if (expr == null) {
            return;
        }
        if (expr instanceof HirExpr.Def d && d.var() != null) {
            out.add(d.var().id());
        } else if (expr instanceof HirExpr.VarAssign a && a.var() != null) {
            out.add(a.var().id());
        } else if (expr instanceof HirExpr.For f && f.loopVar() != null) {
            out.add(f.loopVar().id());
        }
        expr.forEachChild(c -> collectAssignedAndDeclaredVars(c, out));
    }

    private static boolean isStaticallySafeToHoist(
            MatmulCandidate cand,
            int xVarId,
            java.util.Map<Integer, org.babblelang.ir.egraph.TensorInfo> varInfos,
            HirModule module) {
        if (cand.bias != null) {
            return false;
        }
        org.babblelang.ir.egraph.TensorInfo xInfo = varInfos.get(xVarId);
        org.babblelang.ir.egraph.TensorInfo wInfo =
                HirTensorInfoInference.inferTensorInfo(cand.op.receiver(), varInfos, module);
        if (xInfo == null
                || wInfo == null
                || xInfo.dtype() == null
                || !xInfo.dtype().equals(wInfo.dtype())) {
            return false;
        }
        List<Integer> wDims = wInfo.dims();
        List<Integer> xDims = xInfo.dims();
        if (wDims == null
                || xDims == null
                || wDims.size() != 2
                || (xDims.size() != 1 && xDims.size() != 2)) {
            return false;
        }
        int wk = wDims.get(1);
        int xk = xDims.get(0);
        if (wk > 0 && xk > 0) {
            return wk == xk;
        }
        List<org.babblelang.analysis.model.TensorShape.DimExpr> wSym = wInfo.effectiveSymDims();
        List<org.babblelang.analysis.model.TensorShape.DimExpr> xSym = xInfo.effectiveSymDims();
        if (wSym == null || xSym == null || wSym.size() != 2 || xSym.isEmpty()) {
            return false;
        }
        var wkSym = wSym.get(1);
        var xkSym = xSym.get(0);
        if (wkSym.hasDyn() || xkSym.hasDyn()) {
            return false;
        }
        return org.babblelang.analysis.DimAlgebra.areEquivalent(
                wkSym, xkSym, module.tensorSymMeta().dimConstraints());
    }

    private static MatmulCandidate matchMatmulDef(HirExpr stmt, int idx, HirModule module) {
        if (!(stmt instanceof HirExpr.Def d) || d.var() == null || d.var().cell()) {
            return null;
        }
        HirExpr.Intrinsic toIn = HirMatchers.asTensorOp(d.value());
        if (toIn == null || toIn.meta().checkedType() != null) {
            return null;
        }
        HirIntrinsic.TensorOp to = HirMatchers.tensorOp(toIn);
        OpKind k = to.plan().kind();
        if (k != OpKind.OP_MATMUL && k != OpKind.OP_MATMUL_ACCUM && k != OpKind.OP_MATMUL_BIAS) {
            return null;
        }
        List<HirExpr> toArgs = to.callArgs(toIn.args());
        int expectedArgs = (k == OpKind.OP_MATMUL_BIAS) ? 2 : 1;
        if (toIn.receiver() == null
                || toArgs.size() != expectedArgs
                || !(toArgs.get(0) instanceof HirExpr.VarRead xr)
                || xr.var().cell()
                || !HirEffectAnalysis.isPureNothrowTerminating(toIn.receiver(), module)) {
            return null;
        }
        HirExpr bias = null;
        if (k == OpKind.OP_MATMUL_BIAS) {
            bias = toArgs.get(1);
            if (!HirEffectAnalysis.isPureNothrowTerminating(bias, module)
                    && !isPureNothrowForHoist(bias, module)) {
                return null;
            }
        }
        return new MatmulCandidate(idx, d, toIn, bias);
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
        boolean hasAnyBias = false;
        for (MatmulCandidate mc : group) {
            if (mc.bias != null) {
                hasAnyBias = true;
                break;
            }
        }
        List<HirExpr> mmArgs = new ArrayList<>(hasAnyBias ? group.size() * 2 : group.size());
        for (MatmulCandidate mc : group) {
            mmArgs.add(mc.op.receiver());
        }
        if (hasAnyBias) {
            for (MatmulCandidate mc : group) {
                mmArgs.add(
                        mc.bias != null
                                ? mc.bias
                                : new HirExpr.Const(null, ExprMeta.of(line, PrimitiveKind.NONE)));
            }
        }
        HirExpr.VarRead xRead = (HirExpr.VarRead) tensorArgs(group.get(0).op).get(0);
        TensorCallPlan mmPlan =
                new TensorCallPlan(
                        OpKind.OP_MATMUL_MULTI,
                        hasAnyBias ? "biases" : null,
                        tensorPlan(group.get(0).op).dtypeName(),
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
                HirExpr.Intrinsic.tensorOp(
                        mmPlan,
                        xRead,
                        List.of(),
                        mmArgs,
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
                                tensorPlan(mc.op).dtypeName(),
                                null,
                                tensorPlan(mc.op).targetShape(),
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
                        HirExpr.Intrinsic.tensorOp(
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
        return readsVarOrAny(expr, varId, Set.of());
    }

    private static boolean readsAnyVar(HirExpr expr, Set<Integer> varIds) {
        return !varIds.isEmpty() && readsVarOrAny(expr, Integer.MIN_VALUE, varIds);
    }

    private static boolean readsVarOrAny(HirExpr expr, int singleId, Set<Integer> varIds) {
        if (expr == null) return false;
        if (expr instanceof HirExpr.VarRead vr) {
            int vid = vr.var().id();
            return vid == singleId || varIds.contains(vid);
        }
        boolean[] found = {false};
        expr.forEachChild(c -> {
            if (!found[0] && readsVarOrAny(c, singleId, varIds)) {
                found[0] = true;
            }
        });
        return found[0];
    }

    private static TensorCallPlan tensorPlan(HirExpr.Intrinsic in) {
        return ((HirIntrinsic.TensorOp) in.op()).plan();
    }

    private static List<HirExpr> tensorArgs(HirExpr.Intrinsic in) {
        return ((HirIntrinsic.TensorOp) in.op()).callArgs(in.args());
    }
}
