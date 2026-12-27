package org.babblelang.ir.egraph;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.IntPredicate;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.types.DimAlgebra;

/**
 * Stage 2 tensor kernel-fusion rewrite rules ({@code RMSNorm}, {@code LayerNorm}, {@code Softmax},
 * and {@code BIP085-I6} fused targets; {@code BIP076-I3}, {@code BIP085-D5}).
 */
final class TensorFusionRules {
    private TensorFusionRules() {}

    static List<EGraphView.RewriteRule> fusionRules() {
        return List.of(
                TensorFusionRules::rmsNormRule,
                TensorFusionRules::layerNormRule,
                TensorFusionRules::softmaxRule,
                TensorFusionRules::addNormFusionRule,
                TensorFusionRules::matmulTransposedRule,
                TensorFusionRules::matmulEpilogueRule,
                TensorFusionRules::logSoftmaxRule);
    }

    // ---------------------------------------------------------------- RMSNorm fusion

    private record RmsCore(
            int xClass,
            int epsClass,
            String dtype,
            List<Integer> xDims,
            List<Integer> axes,
            boolean keepDims,
            boolean divMode) {}

    private static void rmsNormRule(EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        TensorInfo info = TensorRuleSupport.infoOf(n);
        if (info == null
                || !TensorRuleSupport.isFloatingDtype(info.dtype())
                || info.hasCustomBroadcast()) {
            return;
        }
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
            TensorInfo ni = TensorRuleSupport.infoOf(normNode);
            if (ni == null || !outerInfo.dtype().equals(ni.dtype()) || ni.hasCustomBroadcast()) {
                continue;
            }
            RmsCore core = matchRmsCore(g, normNode, ni);
            if (core == null) {
                continue;
            }
            WeightMatch wm =
                    extractCompatibleWeight(
                            g, core.xDims(), core.axes(), wExprClass, true, outerInfo.nothrow());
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
            if (c != null) {
                return c;
            }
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
        for (ENode inv : nodesUnwrappingStaticBroadcast(g, invClass, info.nothrow())) {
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
        for (ENode denom : nodesUnwrappingStaticBroadcast(g, denomClass, info.nothrow())) {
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
            TensorInfo ai = TensorRuleSupport.infoMatchingDtype(add, info.dtype(), true);
            if (ai == null) {
                continue;
            }
            for (int side = 0; side < 2; side++) {
                int msqClass = add.child(side);
                int epsClass = add.child(1 - side);
                if (!TensorRuleSupport.isScalarClass(g, epsClass)) {
                    continue;
                }
                for (ENode mean : g.nodesIn(msqClass)) {
                    if (mean.op() != ENode.Op.TENSOR_MEAN) {
                        continue;
                    }
                    TensorInfo mi = TensorRuleSupport.infoOf(mean);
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
                        TensorInfo si = TensorRuleSupport.infoOf(sq);
                        if (si == null
                                || !info.dtype().equals(si.dtype())
                                || si.hasCustomBroadcast()) {
                            continue;
                        }
                        if (g.find(sq.child(0)) == g.find(xClass)
                                && g.find(sq.child(1)) == g.find(xClass)) {
                            TensorInfo xInfo = TensorRuleSupport.findTensorInfo(g, xClass);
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

    // ---------------------------------------------------------------- LayerNorm fusion

    private record LayerCore(
            int xClass,
            int epsClass,
            String dtype,
            List<Integer> xDims,
            List<Integer> axes,
            boolean divMode) {}

    private static void layerNormRule(EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        TensorInfo info = TensorRuleSupport.infoOf(n);
        if (info == null
                || !TensorRuleSupport.isFloatingDtype(info.dtype())
                || info.hasCustomBroadcast()) {
            return;
        }
        LayerCore selfCore = matchLayerNormCore(g, n, info);
        if (selfCore != null) {
            int nullT = g.addHelper(ENode.constVal(null, PrimitiveKind.NONE));
            emitLayerNorm(id, selfCore, nullT, nullT, info.dims(), out);
            return;
        }

        if (n.op() == ENode.Op.TENSOR_MUL) {
            for (int side = 0; side < 2; side++) {
                int normClass = n.child(side);
                int wExpr = n.child(1 - side);
                for (ENode normNode : g.nodesIn(normClass)) {
                    TensorInfo ni = TensorRuleSupport.infoOf(normNode);
                    if (ni == null || !info.dtype().equals(ni.dtype())) {
                        continue;
                    }
                    LayerCore lc = matchLayerNormCore(g, normNode, ni);
                    if (lc == null) {
                        continue;
                    }
                    WeightMatch wm =
                            extractCompatibleWeight(
                                    g, lc.xDims(), lc.axes(), wExpr, false, info.nothrow());
                    if (wm != null) {
                        int nullT = g.addHelper(ENode.constVal(null, PrimitiveKind.NONE));
                        emitLayerNorm(id, lc, wm.weightClass(), nullT, info.dims(), out);
                    }
                }
            }
            return;
        }

        if (n.op() == ENode.Op.TENSOR_ADD) {
            for (int side = 0; side < 2; side++) {
                int scaledClass = n.child(side);
                int bExpr = n.child(1 - side);
                if (TensorRuleSupport.isScalarClass(g, bExpr)) {
                    continue;
                }
                for (ENode scNode : g.nodesIn(scaledClass)) {
                    TensorInfo si = TensorRuleSupport.infoOf(scNode);
                    if (si == null || !info.dtype().equals(si.dtype()) || si.hasCustomBroadcast()) {
                        continue;
                    }
                    LayerCore bareLc = matchLayerNormCore(g, scNode, si);
                    if (bareLc != null) {
                        WeightMatch bm =
                                extractCompatibleWeight(
                                        g,
                                        bareLc.xDims(),
                                        bareLc.axes(),
                                        bExpr,
                                        false,
                                        info.nothrow());
                        if (bm != null) {
                            int nullT = g.addHelper(ENode.constVal(null, PrimitiveKind.NONE));
                            emitLayerNorm(id, bareLc, nullT, bm.weightClass(), info.dims(), out);
                        }
                    }
                    if (scNode.op() == ENode.Op.TENSOR_MUL) {
                        for (int mSide = 0; mSide < 2; mSide++) {
                            int normClass = scNode.child(mSide);
                            int wExpr = scNode.child(1 - mSide);
                            for (ENode normNode : g.nodesIn(normClass)) {
                                TensorInfo ni = TensorRuleSupport.infoOf(normNode);
                                if (ni == null || !info.dtype().equals(ni.dtype())) {
                                    continue;
                                }
                                LayerCore lc = matchLayerNormCore(g, normNode, ni);
                                if (lc == null) {
                                    continue;
                                }
                                WeightMatch wm =
                                        extractCompatibleWeight(
                                                g,
                                                lc.xDims(),
                                                lc.axes(),
                                                wExpr,
                                                false,
                                                si.nothrow());
                                WeightMatch bm =
                                        extractCompatibleWeight(
                                                g,
                                                lc.xDims(),
                                                lc.axes(),
                                                bExpr,
                                                false,
                                                info.nothrow());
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
                TensorInfo.layerNorm(
                        lc.dtype(),
                        outDims != null ? outDims : lc.xDims(),
                        lc.axes(),
                        lc.divMode());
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
            if (c != null) {
                return c;
            }
            if (g.find(n.child(0)) != g.find(n.child(1))) {
                return matchLayerMulOrder(g, info, n.child(1), n.child(0));
            }
            return null;
        }
        if (n.op() == ENode.Op.TENSOR_DIV) {
            for (ENode denom : nodesUnwrappingStaticBroadcast(g, n.child(1), info.nothrow())) {
                if (denom.op() == ENode.Op.TENSOR_SQRT) {
                    LayerCore c = matchLayerDenom(g, info, n.child(0), denom.child(0), true);
                    if (c != null) {
                        return c;
                    }
                }
            }
        }
        return null;
    }

    private static LayerCore matchLayerMulOrder(
            EGraphView g, TensorInfo info, int diffClass, int invClass) {
        for (ENode inv : nodesUnwrappingStaticBroadcast(g, invClass, info.nothrow())) {
            if (inv.op() == ENode.Op.TENSOR_RSQRT) {
                LayerCore c = matchLayerDenom(g, info, diffClass, inv.child(0), false);
                if (c != null) {
                    return c;
                }
            }
        }
        return null;
    }

    private static LayerCore matchLayerDenom(
            EGraphView g, TensorInfo info, int diffClass, int denomArgClass, boolean divMode) {
        for (ENode add : g.nodesIn(denomArgClass)) {
            if (add.op() != ENode.Op.TENSOR_ADD) {
                continue;
            }
            TensorInfo ai = TensorRuleSupport.infoMatchingDtype(add, info.dtype(), true);
            if (ai == null) {
                continue;
            }
            for (int side = 0; side < 2; side++) {
                int varClass = add.child(side);
                int epsClass = add.child(1 - side);
                if (!TensorRuleSupport.isScalarClass(g, epsClass)) {
                    continue;
                }
                for (ENode varMean : g.nodesIn(varClass)) {
                    if (varMean.op() != ENode.Op.TENSOR_MEAN) {
                        continue;
                    }
                    TensorInfo vi = TensorRuleSupport.infoOf(varMean);
                    if (vi == null
                            || !info.dtype().equals(vi.dtype())
                            || vi.hasCustomBroadcast()
                            || (!vi.axes().isEmpty() && !vi.keepDims())) {
                        continue;
                    }
                    for (ENode sq : g.nodesIn(varMean.child(0))) {
                        if (sq.op() != ENode.Op.TENSOR_MUL) {
                            continue;
                        }
                        TensorInfo si = TensorRuleSupport.infoOf(sq);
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
                            if (diff.op() != ENode.Op.TENSOR_SUB) {
                                continue;
                            }
                            TensorInfo di = TensorRuleSupport.infoOf(diff);
                            if (di == null
                                    || !info.dtype().equals(di.dtype())
                                    || di.hasCustomBroadcast()) {
                                continue;
                            }
                            int xClass = diff.child(0);
                            for (ENode mean :
                                    nodesUnwrappingStaticBroadcast(
                                            g, diff.child(1), di.nothrow())) {
                                if (mean.op() != ENode.Op.TENSOR_MEAN) {
                                    continue;
                                }
                                TensorInfo mi = TensorRuleSupport.infoOf(mean);
                                if (mi == null
                                        || !info.dtype().equals(mi.dtype())
                                        || mi.hasCustomBroadcast()
                                        || !mi.axes().equals(vi.axes())
                                        || (!mi.axes().isEmpty() && !mi.keepDims())) {
                                    continue;
                                }
                                if (g.find(mean.child(0)) == g.find(xClass)) {
                                    TensorInfo xInfo = TensorRuleSupport.findTensorInfo(g, xClass);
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

    // ---------------------------------------------------------------- Softmax fusion

    private static void softmaxRule(EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (n.op() != ENode.Op.TENSOR_DIV) {
            return;
        }
        TensorInfo info = TensorRuleSupport.infoOf(n);
        if (info == null
                || !TensorRuleSupport.isFloatingDtype(info.dtype())
                || info.hasCustomBroadcast()) {
            return;
        }
        int expsClass = n.child(0);
        int sumClass = n.child(1);
        for (ENode sum : nodesUnwrappingStaticBroadcast(g, sumClass, info.nothrow())) {
            if (sum.op() != ENode.Op.TENSOR_SUM) {
                continue;
            }
            TensorInfo si = TensorRuleSupport.infoOf(sum);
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
                    TensorInfo subInfo = TensorRuleSupport.infoOf(sub);
                    if (subInfo == null || subInfo.hasCustomBroadcast()) {
                        continue;
                    }
                    int xClass = sub.child(0);
                    for (ENode max :
                            nodesUnwrappingStaticBroadcast(g, sub.child(1), subInfo.nothrow())) {
                        if (max.op() != ENode.Op.TENSOR_RMAX) {
                            continue;
                        }
                        TensorInfo maxInfo = TensorRuleSupport.infoOf(max);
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

    // ---------------------------------------------------------------- BIP085-I6: addNorm fusion

    private static void addNormFusionRule(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (n.op() != ENode.Op.TENSOR_RMS_NORM
                && n.op() != ENode.Op.TENSOR_RMS_NORM_DIV
                && n.op() != ENode.Op.TENSOR_LAYER_NORM) {
            return;
        }
        TensorInfo info = TensorRuleSupport.infoOf(n);
        if (info == null || !TensorRuleSupport.isFloatingDtype(info.dtype())) {
            return;
        }
        int hClass = n.child(0);
        for (ENode add : g.nodesIn(hClass)) {
            if (add.op() != ENode.Op.TENSOR_ADD) {
                continue;
            }
            TensorInfo ai = TensorRuleSupport.infoMatchingDtype(add, info.dtype(), true);
            if (ai == null) {
                continue;
            }
            int xClass = add.child(0);
            int rClass = add.child(1);
            if (TensorRuleSupport.isScalarClass(g, xClass)
                    || TensorRuleSupport.isScalarClass(g, rClass)) {
                continue;
            }
            if (n.op() == ENode.Op.TENSOR_LAYER_NORM) {
                out.addAndUnion(
                        id,
                        ENode.tensor(
                                ENode.Op.TENSOR_ADD_LAYER_NORM,
                                info,
                                xClass,
                                rClass,
                                n.child(1),
                                n.child(2),
                                n.child(3)));
            } else {
                ENode.Op fusedOp =
                        n.op() == ENode.Op.TENSOR_RMS_NORM_DIV
                                ? ENode.Op.TENSOR_ADD_RMS_NORM_DIV
                                : ENode.Op.TENSOR_ADD_RMS_NORM;
                out.addAndUnion(
                        id, ENode.tensor(fusedOp, info, xClass, rClass, n.child(1), n.child(2)));
            }
            return;
        }
    }

    // ---------------------------------------------------------------- BIP085-I6: matmulNT / TN

    private static void matmulTransposedRule(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (n.op() != ENode.Op.TENSOR_MATMUL) {
            return;
        }
        TensorInfo info = TensorRuleSupport.infoOf(n);
        if (info == null || info.dims() == null || info.dims().size() < 2) {
            return;
        }
        int rank = info.dims().size();
        int lhs = n.child(0);
        int rhs = n.child(1);

        // A @ B.transpose(-2, -1) -> matmulNT(A, B)
        for (ENode rn : g.nodesIn(rhs)) {
            if (isLastTwoTranspose(rn, rank)) {
                out.addAndUnion(
                        id, ENode.tensor(ENode.Op.TENSOR_MATMUL_NT, info, lhs, rn.child(0)));
                return;
            }
        }
        // A.transpose(-2, -1) @ B -> matmulTN(A, B)
        for (ENode ln : g.nodesIn(lhs)) {
            if (isLastTwoTranspose(ln, rank)) {
                out.addAndUnion(
                        id, ENode.tensor(ENode.Op.TENSOR_MATMUL_TN, info, ln.child(0), rhs));
                return;
            }
        }
    }

    private static boolean isLastTwoTranspose(ENode node, int rank) {
        return TensorRuleSupport.isLastTwoTranspose(node, rank);
    }

    // ---------------------------------------------------------------- BIP085-I6: matmulBias /
    // matmulScale

    private static void matmulEpilogueRule(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        TensorInfo info = TensorRuleSupport.infoOf(n);
        if (info == null || info.hasCustomBroadcast()) {
            return;
        }
        // (A @ B) + bias -> matmulBias(A, B, bias)
        if (n.op() == ENode.Op.TENSOR_ADD && TensorRuleSupport.isFloatingDtype(info.dtype())) {
            for (int side = 0; side < 2; side++) {
                int mmClass = n.child(side);
                int biasClass = n.child(1 - side);
                if (TensorRuleSupport.isScalarClass(g, biasClass)) {
                    continue;
                }
                for (ENode mm : g.nodesIn(mmClass)) {
                    if (mm.op() != ENode.Op.TENSOR_MATMUL) {
                        continue;
                    }
                    TensorInfo mi = TensorRuleSupport.infoMatchingDtype(mm, info.dtype(), false);
                    if (mi == null) {
                        continue;
                    }
                    TensorInfo outInfo =
                            TensorInfo.matmul(
                                    info.dtype(),
                                    info.dims() != null ? info.dims() : mi.dims(),
                                    mi.accumDtype(),
                                    mi.contractedDim(),
                                    info.nothrow());
                    out.addAndUnion(
                            id,
                            ENode.tensor(
                                    ENode.Op.TENSOR_MATMUL_BIAS,
                                    outInfo,
                                    mm.child(0),
                                    mm.child(1),
                                    biasClass));
                    if (mi.dims() != null && mi.dims().equals(outInfo.dims())) {
                        for (ENode bn : g.nodesIn(biasClass)) {
                            if (bn.op() == ENode.Op.TENSOR_BROADCAST) {
                                TensorInfo bi = TensorRuleSupport.infoOf(bn);
                                if (bi != null && bi.nothrow()) {
                                    out.addAndUnion(
                                            id,
                                            ENode.tensor(
                                                    ENode.Op.TENSOR_MATMUL_BIAS,
                                                    outInfo,
                                                    mm.child(0),
                                                    mm.child(1),
                                                    bn.child(0)));
                                }
                            }
                        }
                    }
                    return;
                }
            }
            return;
        }
        // (A @ B) * scalar -> matmulScale(A, B, scalar) (floating-point only; integral uses
        // scalar-matmul hoisting)
        if (n.op() == ENode.Op.TENSOR_MUL && TensorRuleSupport.isFloatingDtype(info.dtype())) {
            for (int side = 0; side < 2; side++) {
                int mmClass = n.child(side);
                int scalarClass = n.child(1 - side);
                if (!TensorRuleSupport.isScalarClass(g, scalarClass)) {
                    continue;
                }
                for (ENode mm : g.nodesIn(mmClass)) {
                    if (mm.op() != ENode.Op.TENSOR_MATMUL) {
                        continue;
                    }
                    TensorInfo mi = TensorRuleSupport.infoMatchingDtype(mm, info.dtype(), false);
                    if (mi == null) {
                        continue;
                    }
                    TensorInfo outInfo =
                            TensorInfo.matmul(
                                    info.dtype(),
                                    info.dims() != null ? info.dims() : mi.dims(),
                                    mi.accumDtype(),
                                    mi.contractedDim(),
                                    info.nothrow());
                    out.addAndUnion(
                            id,
                            ENode.tensor(
                                    ENode.Op.TENSOR_MATMUL_SCALE,
                                    outInfo,
                                    mm.child(0),
                                    mm.child(1),
                                    scalarClass));
                    return;
                }
            }
        }
    }

    // ---------------------------------------------------------------- BIP085-I6: logSoftmax fusion

    private static void logSoftmaxRule(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        TensorInfo info = TensorRuleSupport.infoOf(n);
        if (info == null
                || !TensorRuleSupport.isFloatingDtype(info.dtype())
                || info.hasCustomBroadcast()) {
            return;
        }
        // Pattern A: log(softmax(x, ax)) -> logSoftmax(x, ax, mode="logOfSoftmax")
        if (n.op() == ENode.Op.TENSOR_LOG) {
            for (ENode sm : g.nodesIn(n.child(0))) {
                if (sm.op() != ENode.Op.TENSOR_SOFTMAX) {
                    continue;
                }
                TensorInfo si = TensorRuleSupport.infoMatchingDtype(sm, info.dtype(), false);
                if (si == null) {
                    continue;
                }
                TensorInfo lsmInfo =
                        TensorInfo.softmax(info.dtype(), info.dims(), si.axes(), true)
                                .withExtra("logOfSoftmax");
                out.addAndUnion(
                        id, ENode.tensor(ENode.Op.TENSOR_LOG_SOFTMAX, lsmInfo, sm.child(0)));
                return;
            }
            return;
        }
        // Pattern B: (x - max(x)) - log(sum(exp(x - max(x)))) -> logSoftmax(x, ax, mode="direct")
        if (n.op() == ENode.Op.TENSOR_SUB) {
            int shiftedClass = n.child(0);
            int logSumClass = n.child(1);
            for (ENode logNode : g.nodesIn(logSumClass)) {
                if (logNode.op() != ENode.Op.TENSOR_LOG) {
                    continue;
                }
                for (ENode sum : g.nodesIn(logNode.child(0))) {
                    if (sum.op() != ENode.Op.TENSOR_SUM) {
                        continue;
                    }
                    TensorInfo si = TensorRuleSupport.infoOf(sum);
                    if (si == null
                            || !info.dtype().equals(si.dtype())
                            || si.hasCustomBroadcast()
                            || (!si.axes().isEmpty() && !si.keepDims())) {
                        continue;
                    }
                    for (ENode exp : g.nodesIn(sum.child(0))) {
                        if (exp.op() != ENode.Op.TENSOR_EXP
                                || g.find(exp.child(0)) != g.find(shiftedClass)) {
                            continue;
                        }
                        for (ENode sub : g.nodesIn(shiftedClass)) {
                            if (sub.op() != ENode.Op.TENSOR_SUB) {
                                continue;
                            }
                            TensorInfo subInfo = TensorRuleSupport.infoOf(sub);
                            if (subInfo == null || subInfo.hasCustomBroadcast()) {
                                continue;
                            }
                            int xClass = sub.child(0);
                            for (ENode max : g.nodesIn(sub.child(1))) {
                                if (max.op() != ENode.Op.TENSOR_RMAX) {
                                    continue;
                                }
                                TensorInfo mi = TensorRuleSupport.infoOf(max);
                                if (mi == null
                                        || !info.dtype().equals(mi.dtype())
                                        || mi.hasCustomBroadcast()
                                        || !mi.axes().equals(si.axes())
                                        || (!mi.axes().isEmpty() && !mi.keepDims())
                                        || g.find(max.child(0)) != g.find(xClass)) {
                                    continue;
                                }
                                TensorInfo lsmInfo =
                                        TensorInfo.softmax(
                                                        info.dtype(), info.dims(), si.axes(), true)
                                                .withExtra("direct");
                                out.addAndUnion(
                                        id,
                                        ENode.tensor(ENode.Op.TENSOR_LOG_SOFTMAX, lsmInfo, xClass));
                                return;
                            }
                        }
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- weight matching helpers

    private record WeightMatch(int weightClass, boolean addsOne) {}

    private static Collection<ENode> nodesUnwrappingStaticBroadcast(
            EGraphView g, int classId, boolean outerNothrow) {
        Collection<ENode> direct = g.nodesIn(classId);
        if (!outerNothrow) {
            return direct;
        }
        List<ENode> expanded = null;
        for (ENode n : direct) {
            if (n.op() == ENode.Op.TENSOR_BROADCAST) {
                TensorInfo bi = TensorRuleSupport.infoOf(n);
                if (bi != null && bi.nothrow()) {
                    if (expanded == null) {
                        expanded = new ArrayList<>(direct);
                    }
                    expanded.addAll(g.nodesIn(n.child(0)));
                }
            }
        }
        return expanded != null ? expanded : direct;
    }

    private static WeightMatch extractCompatibleWeight(
            EGraphView g,
            List<Integer> xDims,
            List<Integer> axes,
            int wExprClass,
            boolean allowAddsOne,
            boolean outerNothrow) {
        if (xDims == null) {
            return null;
        }
        int xRank = xDims.size();
        if (xRank == 1 && (axes.isEmpty() || (axes.size() == 1 && axes.get(0) == 0))) {
            WeightMatch w1 =
                    unwrapAddsOne(
                            g, wExprClass, allowAddsOne, id -> TensorRuleSupport.hasRank(g, id, 1));
            if (w1 != null && matchesDimIfStatic(g, w1.weightClass(), 0, xDims.get(0))) {
                return w1;
            }
            return null;
        }
        if (xRank == 2 && axes.size() == 1) {
            int ax = axes.get(0);
            if (ax == 0 || ax == 1) {
                int unsqueezeAxis = ax == 0 ? 1 : 0;
                int expectedDim = xDims.get(ax);
                for (ENode wn : nodesUnwrappingStaticBroadcast(g, wExprClass, outerNothrow)) {
                    if (wn.op() == ENode.Op.TENSOR_UNSQUEEZE
                            && TensorRuleSupport.hasSingleAxis(wn, unsqueezeAxis)) {
                        WeightMatch inner =
                                unwrapAddsOne(
                                        g,
                                        wn.child(0),
                                        allowAddsOne,
                                        id -> TensorRuleSupport.hasRank(g, id, 1));
                        if (inner != null
                                && matchesDimIfStatic(g, inner.weightClass(), 0, expectedDim)) {
                            return inner;
                        }
                        return null;
                    }
                }
                if (ax == 1) {
                    WeightMatch w1 =
                            unwrapAddsOne(
                                    g,
                                    wExprClass,
                                    allowAddsOne,
                                    id -> TensorRuleSupport.hasRank(g, id, 1));
                    if (w1 != null && matchesDimIfStatic(g, w1.weightClass(), 0, expectedDim)) {
                        return w1;
                    }
                }
                WeightMatch mat =
                        unwrapAddsOne(
                                g,
                                wExprClass,
                                allowAddsOne,
                                id -> TensorRuleSupport.has2DShapeUnitAxis(g, id, unsqueezeAxis));
                if (mat != null && matchesDimIfStatic(g, mat.weightClass(), ax, expectedDim)) {
                    return mat;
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
        TensorInfo ti = TensorRuleSupport.findTensorInfo(g, classId);
        if (ti == null || ti.dims() == null || axis >= ti.dims().size()) {
            return true;
        }
        int actual = ti.dims().get(axis);
        if (actual >= 0) {
            return actual == expectedDim;
        }
        List<DimExpr> sym = ti.effectiveSymDims();
        if (sym != null && axis < sym.size() && !sym.get(axis).hasDyn()) {
            return DimAlgebra.areEquivalent(
                    sym.get(axis), new DimExpr.Const(expectedDim), g.dimConstraints());
        }
        return true;
    }

    private static WeightMatch unwrapAddsOne(
            EGraphView g, int wClass, boolean allowAddsOne, IntPredicate shapeMatches) {
        if (allowAddsOne) {
            for (ENode n : g.nodesIn(wClass)) {
                if (n.op() != ENode.Op.TENSOR_ADD) {
                    continue;
                }
                TensorInfo ai = TensorRuleSupport.infoOf(n);
                if (ai != null && ai.hasCustomBroadcast()) {
                    continue;
                }
                for (int side = 0; side < 2; side++) {
                    int base = n.child(side);
                    int scalar = n.child(1 - side);
                    if (TensorRuleSupport.isOneScalar(g, scalar) && shapeMatches.test(base)) {
                        return new WeightMatch(base, true);
                    }
                }
            }
        }
        return shapeMatches.test(wClass) ? new WeightMatch(wClass, false) : null;
    }
}
