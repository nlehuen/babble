package org.babblelang.ir.egraph;

import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.types.DimAlgebra;

/**
 * Strictly bit-exact view/layout algebra and view–op/view–reduction commutation rules ({@code
 * BIP076-I3}, {@code BIP085-D3} Cluster 1).
 *
 * <p>Covers:
 *
 * <ul>
 *   <li>{@code transpose} ↔ {@code permute} unification, identity views, {@code flatten} ↔ {@code
 *       reshape}, size-checked {@code reshape}/{@code broadcast}/{@code slice} composition, and
 *       {@code contiguous} absorption.
 *   <li>{@code squeeze}/{@code unsqueeze} and {@code slice} commutation past {@code
 *       transpose}/{@code permute}.
 *   <li>Unary/binary view–elementwise commutation ({@code u(broadcast(x)) -> broadcast(u(x))},
 *       {@code u(transpose(x)) -> transpose(u(x))}, {@code view(x) op view(y) -> view(x op y)}).
 *   <li>View–reduction commutation ({@code reduce(permute(x, p), ax) -> permute'(reduce(x, p[ax]))}
 *       and full-reduction invariance under order-preserving views / {@code max}/{@code min} under
 *       permutations).
 * </ul>
 */
final class TensorViewRules {
    private TensorViewRules() {}

    static List<EGraphView.RewriteRule> normalRules() {
        return List.of(
                TensorViewRules::viewAlgebraRule,
                TensorViewRules::viewUnaryCommuteRule,
                TensorViewRules::viewBinaryCommuteRule,
                TensorViewRules::viewReductionCommuteRule);
    }

    static List<EGraphView.RewriteRule> expansiveRules() {
        return List.of(TensorViewRules::viewCrossCommuteRule);
    }

    // ---------------------------------------------------------------- R1: Core view algebra

    private static void viewAlgebraRule(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        TensorInfo info = TensorRuleSupport.infoOf(n);
        if (info == null) {
            return;
        }
        switch (n.op()) {
            case TENSOR_CONTIGUOUS -> {
                for (ENode inner : g.nodesIn(n.child(0))) {
                    if (inner.op() == ENode.Op.TENSOR_CONTIGUOUS) {
                        out.union(id, n.child(0));
                        return;
                    }
                    TensorInfo ii = TensorRuleSupport.infoOf(inner);
                    if (ii != null && ii.contiguous()) {
                        out.union(id, n.child(0));
                        return;
                    }
                }
            }
            case TENSOR_TRANSPOSE -> {
                if (info.axes().size() != 2) {
                    return;
                }
                TensorInfo xInfo = TensorRuleSupport.findTensorInfo(g, n.child(0));
                int rank = info.rank() >= 0 ? info.rank() : (xInfo != null ? xInfo.rank() : -1);
                int rawA0 = info.axes().get(0);
                int rawA1 = info.axes().get(1);
                int a0 = rank > 0 ? TensorRuleSupport.normalizeAxis(rawA0, rank) : rawA0;
                int a1 = rank > 0 ? TensorRuleSupport.normalizeAxis(rawA1, rank) : rawA1;
                if (a0 >= 0 && a0 == a1 && (rank > 0 || info.nothrow())) {
                    out.union(id, n.child(0));
                    return;
                }
                // transpose(x, a, b) -> permute(x, swapPerm) when rank >= 2
                if (rank >= 2 && a0 >= 0 && a1 >= 0 && a0 != a1) {
                    List<Integer> swap = TensorRuleSupport.swapPerm(rank, a0, a1);
                    TensorInfo permInfo =
                            TensorRuleSupport.copySym(
                                    TensorInfo.view(
                                            info.dtype(),
                                            info.dims(),
                                            swap,
                                            info.nothrow(),
                                            false,
                                            null),
                                    info);
                    out.addAndUnion(
                            id, ENode.tensor(ENode.Op.TENSOR_PERMUTE, permInfo, n.child(0)));
                }
                for (ENode inner : g.nodesIn(n.child(0))) {
                    if (inner.op() != ENode.Op.TENSOR_TRANSPOSE) {
                        continue;
                    }
                    TensorInfo ii = TensorRuleSupport.infoOf(inner);
                    if (ii == null || ii.axes().size() != 2) {
                        continue;
                    }
                    int b0 =
                            rank > 0
                                    ? TensorRuleSupport.normalizeAxis(ii.axes().get(0), rank)
                                    : ii.axes().get(0);
                    int b1 =
                            rank > 0
                                    ? TensorRuleSupport.normalizeAxis(ii.axes().get(1), rank)
                                    : ii.axes().get(1);
                    if ((a0 == b0 && a1 == b1) || (a0 == b1 && a1 == b0)) {
                        out.union(id, inner.child(0));
                    }
                }
            }
            case TENSOR_PERMUTE -> {
                if (info.axes().isEmpty()) {
                    return;
                }
                List<Integer> p2 = info.axes();
                if (TensorRuleSupport.isIdentityPerm(p2)) {
                    out.union(id, n.child(0));
                    return;
                }
                int[] swap = new int[2];
                if (TensorRuleSupport.isSingleSwapPerm(p2, swap)) {
                    TensorInfo trInfo =
                            TensorRuleSupport.copySym(
                                    TensorInfo.view(
                                            info.dtype(),
                                            info.dims(),
                                            List.of(swap[0], swap[1]),
                                            info.nothrow(),
                                            false,
                                            null),
                                    info);
                    out.addAndUnion(
                            id, ENode.tensor(ENode.Op.TENSOR_TRANSPOSE, trInfo, n.child(0)));
                }
                for (ENode inner : g.nodesIn(n.child(0))) {
                    if (inner.op() != ENode.Op.TENSOR_PERMUTE) {
                        continue;
                    }
                    TensorInfo ii = TensorRuleSupport.infoOf(inner);
                    if (ii == null || ii.axes().size() != p2.size()) {
                        continue;
                    }
                    List<Integer> composed = TensorRuleSupport.composePerm(ii.axes(), p2);
                    if (composed == null) {
                        continue;
                    }
                    if (TensorRuleSupport.isIdentityPerm(composed)) {
                        out.union(id, inner.child(0));
                    } else {
                        TensorInfo merged =
                                TensorRuleSupport.copySym(
                                        TensorInfo.view(
                                                info.dtype(),
                                                info.dims(),
                                                composed,
                                                info.nothrow() && ii.nothrow(),
                                                false,
                                                null),
                                        info);
                        out.addAndUnion(
                                id, ENode.tensor(ENode.Op.TENSOR_PERMUTE, merged, inner.child(0)));
                    }
                }
            }
            case TENSOR_FLATTEN -> {
                if (info.axes().size() == 2
                        && info.axes().get(0).equals(info.axes().get(1))
                        && info.nothrow()) {
                    out.union(id, n.child(0));
                    return;
                }
                if (!TensorRuleSupport.hasKnownShape(info)) {
                    return;
                }
                TensorInfo xInfo = TensorRuleSupport.findTensorInfo(g, n.child(0));
                if (xInfo != null
                        && TensorRuleSupport.hasKnownShape(xInfo)
                        && TensorRuleSupport.sameElementCount(g, xInfo, info)) {
                    if (TensorRuleSupport.sameShape(g, xInfo, info)) {
                        out.union(id, n.child(0));
                    } else {
                        TensorInfo rInfo =
                                TensorRuleSupport.copySym(
                                        TensorInfo.view(
                                                info.dtype(),
                                                info.dims(),
                                                List.of(),
                                                info.nothrow(),
                                                xInfo.contiguous(),
                                                null),
                                        info);
                        out.addAndUnion(
                                id, ENode.tensor(ENode.Op.TENSOR_RESHAPE, rInfo, n.child(0)));
                    }
                }
            }
            case TENSOR_RESHAPE -> {
                if (!TensorRuleSupport.hasKnownShape(info)) {
                    return;
                }
                TensorInfo xInfo = TensorRuleSupport.findTensorInfo(g, n.child(0));
                if (xInfo != null && TensorRuleSupport.sameShape(g, xInfo, info)) {
                    out.union(id, n.child(0));
                    return;
                }
                for (ENode inner : g.nodesIn(n.child(0))) {
                    if (inner.op() != ENode.Op.TENSOR_RESHAPE) {
                        continue;
                    }
                    TensorInfo ii = TensorRuleSupport.infoOf(inner);
                    if (ii != null
                            && TensorRuleSupport.hasKnownShape(ii)
                            && TensorRuleSupport.sameElementCount(g, ii, info)) {
                        out.addAndUnion(
                                id, ENode.tensor(ENode.Op.TENSOR_RESHAPE, info, inner.child(0)));
                    }
                }
            }
            case TENSOR_BROADCAST -> {
                if (!TensorRuleSupport.hasKnownShape(info) || info.extra() != null) {
                    return;
                }
                TensorInfo xInfo = TensorRuleSupport.findTensorInfo(g, n.child(0));
                if (xInfo != null && TensorRuleSupport.sameShape(g, xInfo, info)) {
                    out.union(id, n.child(0));
                    return;
                }
                for (ENode inner : g.nodesIn(n.child(0))) {
                    if (inner.op() != ENode.Op.TENSOR_BROADCAST) {
                        continue;
                    }
                    TensorInfo ii = TensorRuleSupport.infoOf(inner);
                    if (ii != null
                            && TensorRuleSupport.hasKnownShape(ii)
                            && ii.extra() == null
                            && ii.nothrow()) {
                        out.addAndUnion(
                                id, ENode.tensor(ENode.Op.TENSOR_BROADCAST, info, inner.child(0)));
                    }
                }
            }
            case TENSOR_SLICE -> {
                if (info.axes().size() != 1) {
                    return;
                }
                int ax = info.axes().get(0);
                // BIP087: symbolic full-axis slice `slice(ax, 0, D, 1) -> x` when D == x.dim(ax)
                DimExpr symEnd = symSliceEnd(info);
                if (symEnd != null) {
                    TensorInfo xInfo = TensorRuleSupport.findTensorInfo(g, n.child(0));
                    List<DimExpr> xSym = xInfo != null ? xInfo.effectiveSymDims() : null;
                    if (xSym != null
                            && ax >= 0
                            && ax < xSym.size()
                            && DimAlgebra.areEquivalent(symEnd, xSym.get(ax), g.dimConstraints())) {
                        out.union(id, n.child(0));
                    }
                    return;
                }
                int[] sl = sliceParams(info);
                if (sl == null) {
                    return;
                }
                int start = sl[0];
                int end = sl[1];
                int step = sl[2];
                TensorInfo xInfo = TensorRuleSupport.findTensorInfo(g, n.child(0));
                if (xInfo != null
                        && xInfo.dims() != null
                        && ax >= 0
                        && ax < xInfo.dims().size()
                        && start == 0
                        && step == 1
                        && end == xInfo.dims().get(ax)
                        && end >= 0) {
                    out.union(id, n.child(0));
                    return;
                }
                for (ENode inner : g.nodesIn(n.child(0))) {
                    if (inner.op() != ENode.Op.TENSOR_SLICE) {
                        continue;
                    }
                    TensorInfo ii = TensorRuleSupport.infoOf(inner);
                    int[] isl = sliceParams(ii);
                    if (ii == null
                            || isl == null
                            || ii.axes().size() != 1
                            || ii.axes().get(0) != ax) {
                        continue;
                    }
                    int s1 = isl[0], e1 = isl[1], st1 = isl[2];
                    int len1 = (e1 - s1 + st1 - 1) / st1;
                    if (end > len1) {
                        continue;
                    }
                    long ns = (long) s1 + (long) start * st1;
                    long nst = (long) st1 * step;
                    long ne = Math.min((long) e1, (long) s1 + (long) end * st1);
                    if (ns <= Integer.MAX_VALUE
                            && ne <= Integer.MAX_VALUE
                            && nst <= Integer.MAX_VALUE) {
                        TensorInfo merged =
                                TensorRuleSupport.copySym(
                                        TensorInfo.view(
                                                info.dtype(),
                                                info.dims(),
                                                List.of(ax),
                                                info.nothrow() && ii.nothrow(),
                                                false,
                                                List.of((int) ns, (int) ne, (int) nst)),
                                        info);
                        out.addAndUnion(
                                id, ENode.tensor(ENode.Op.TENSOR_SLICE, merged, inner.child(0)));
                    }
                }
            }
            case TENSOR_SQUEEZE -> {
                if (info.axes().size() != 1) {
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
                    if (TensorRuleSupport.hasSingleAxis(inner, sqAx)) {
                        out.union(id, inner.child(0));
                    }
                }
            }
            case TENSOR_UNSQUEEZE -> {
                if (info.axes().size() != 1) {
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
                    if (!TensorRuleSupport.hasSingleAxis(inner, unAx)) {
                        continue;
                    }
                    TensorInfo xInfo = TensorRuleSupport.findTensorInfo(g, inner.child(0));
                    if (xInfo != null
                            && ((xInfo.dims() != null
                                            && unAx < xInfo.dims().size()
                                            && xInfo.dims().get(unAx) == 1)
                                    || (xInfo.effectiveSymDims() != null
                                            && unAx < xInfo.effectiveSymDims().size()
                                            && DimAlgebra.areEquivalent(
                                                    xInfo.effectiveSymDims().get(unAx),
                                                    new DimExpr.Const(1),
                                                    g.dimConstraints())))) {
                        out.union(id, inner.child(0));
                    }
                }
            }
            default -> {}
        }
    }

    // ---------------------------------------------------------------- R2: Cross-view commutation
    // (expansive)

    private static void viewCrossCommuteRule(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        TensorInfo info = TensorRuleSupport.infoOf(n);
        if (info == null) {
            return;
        }
        // squeeze(permute(x, p), ax) -> permute'(squeeze(x, p[ax]))
        if (n.op() == ENode.Op.TENSOR_SQUEEZE && info.axes().size() == 1) {
            int ax = info.axes().get(0);
            if (ax < 0) {
                return;
            }
            for (ENode inner : g.nodesIn(n.child(0))) {
                if (inner.op() != ENode.Op.TENSOR_PERMUTE) {
                    continue;
                }
                TensorInfo pi = TensorRuleSupport.infoOf(inner);
                if (pi == null || ax >= pi.axes().size()) {
                    continue;
                }
                int origAx = pi.axes().get(ax);
                if (origAx < 0 || origAx >= pi.axes().size()) {
                    continue;
                }
                TensorInfo xInfo = TensorRuleSupport.findTensorInfo(g, inner.child(0));
                List<Integer> sqDims = removeDim(xInfo != null ? xInfo.dims() : null, origAx);
                TensorInfo sqInfo =
                        TensorInfo.view(
                                info.dtype(),
                                sqDims,
                                List.of(origAx),
                                info.nothrow() && pi.nothrow(),
                                xInfo != null && xInfo.contiguous(),
                                null);
                int sqNode =
                        g.addHelper(ENode.tensor(ENode.Op.TENSOR_SQUEEZE, sqInfo, inner.child(0)));
                List<Integer> pPrime = permAfterRemovingAxis(pi.axes(), ax, origAx);
                if (TensorRuleSupport.isIdentityPerm(pPrime)) {
                    out.union(id, sqNode);
                } else {
                    TensorInfo pOut =
                            TensorInfo.view(
                                    info.dtype(),
                                    info.dims(),
                                    pPrime,
                                    info.nothrow() && pi.nothrow(),
                                    false,
                                    null);
                    out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_PERMUTE, pOut, sqNode));
                }
            }
            return;
        }
        // permute(unsqueeze(x, u), p) -> unsqueeze(permute'(x, p'), outPos)
        if (n.op() == ENode.Op.TENSOR_PERMUTE && !info.axes().isEmpty()) {
            List<Integer> p = info.axes();
            for (ENode inner : g.nodesIn(n.child(0))) {
                if (inner.op() != ENode.Op.TENSOR_UNSQUEEZE) {
                    continue;
                }
                TensorInfo ui = TensorRuleSupport.infoOf(inner);
                if (ui == null || ui.axes().size() != 1) {
                    continue;
                }
                int u = ui.axes().get(0);
                if (u < 0 || u >= p.size()) {
                    continue;
                }
                int outPos = p.indexOf(u);
                if (outPos < 0) {
                    continue;
                }
                List<Integer> pPrime = permAfterRemovingAxis(p, outPos, u);
                int base;
                if (TensorRuleSupport.isIdentityPerm(pPrime)) {
                    base = inner.child(0);
                } else {
                    TensorInfo xInfo = TensorRuleSupport.findTensorInfo(g, inner.child(0));
                    List<Integer> pDims = permuteDims(xInfo != null ? xInfo.dims() : null, pPrime);
                    TensorInfo pInfo =
                            TensorInfo.view(
                                    info.dtype(),
                                    pDims,
                                    pPrime,
                                    info.nothrow() && ui.nothrow(),
                                    false,
                                    null);
                    base =
                            g.addHelper(
                                    ENode.tensor(ENode.Op.TENSOR_PERMUTE, pInfo, inner.child(0)));
                }
                TensorInfo uOut =
                        TensorInfo.view(
                                info.dtype(),
                                info.dims(),
                                List.of(outPos),
                                info.nothrow() && ui.nothrow(),
                                false,
                                null);
                out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_UNSQUEEZE, uOut, base));
            }
            return;
        }
        // slice(permute(x, p), ax, s, e, st) -> permute(slice(x, p[ax], s, e, st), p)
        if (n.op() == ENode.Op.TENSOR_SLICE && info.axes().size() == 1) {
            int[] sl = sliceParams(info);
            int ax = info.axes().get(0);
            if (sl == null || ax < 0) {
                return;
            }
            for (ENode inner : g.nodesIn(n.child(0))) {
                if (inner.op() != ENode.Op.TENSOR_PERMUTE) {
                    continue;
                }
                TensorInfo pi = TensorRuleSupport.infoOf(inner);
                if (pi == null || ax >= pi.axes().size()) {
                    continue;
                }
                int origAx = pi.axes().get(ax);
                if (origAx < 0 || origAx >= pi.axes().size()) {
                    continue;
                }
                TensorInfo xInfo = TensorRuleSupport.findTensorInfo(g, inner.child(0));
                List<Integer> slDims =
                        replaceDim(
                                xInfo != null ? xInfo.dims() : null,
                                origAx,
                                info.dims() != null && ax < info.dims().size()
                                        ? info.dims().get(ax)
                                        : -1);
                TensorInfo slInfo =
                        TensorInfo.view(
                                info.dtype(),
                                slDims,
                                List.of(origAx),
                                info.nothrow() && pi.nothrow(),
                                false,
                                info.extra());
                int sliced =
                        g.addHelper(ENode.tensor(ENode.Op.TENSOR_SLICE, slInfo, inner.child(0)));
                TensorInfo pOut =
                        TensorInfo.view(
                                info.dtype(),
                                info.dims(),
                                pi.axes(),
                                info.nothrow() && pi.nothrow(),
                                false,
                                null);
                out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_PERMUTE, pOut, sliced));
            }
        }
    }

    // ---------------------------------------------------------------- R3: View-unary commutation

    private static void viewUnaryCommuteRule(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (!isCommutableUnaryOp(n.op())) {
            return;
        }
        TensorInfo info = TensorRuleSupport.infoOf(n);
        if (info == null) {
            return;
        }
        int childClass = n.child(0);
        for (ENode inner : g.nodesIn(childClass)) {
            TensorInfo vi = TensorRuleSupport.infoOf(inner);
            if (vi == null) {
                continue;
            }
            switch (inner.op()) {
                case TENSOR_BROADCAST -> {
                    // u(broadcast(x, s)) -> broadcast(u(x), s) — shrinks element count!
                    if (!TensorRuleSupport.hasKnownShape(vi) || vi.extra() != null) {
                        continue;
                    }
                    TensorInfo xInfo = TensorRuleSupport.findTensorInfo(g, inner.child(0));
                    TensorInfo uxInfo =
                            TensorRuleSupport.copySym(
                                    TensorInfo.elementwise(
                                            info.dtype(),
                                            xInfo != null ? xInfo.dims() : null,
                                            false,
                                            xInfo != null && xInfo.nothrow()),
                                    xInfo);
                    int ux = g.addHelper(ENode.tensor(n.op(), uxInfo, inner.child(0)));
                    TensorInfo bcOut =
                            TensorRuleSupport.copySym(
                                    TensorInfo.view(
                                            info.dtype(),
                                            info.dims() != null ? info.dims() : vi.dims(),
                                            List.of(),
                                            info.nothrow() && vi.nothrow(),
                                            false,
                                            null),
                                    info,
                                    vi);
                    out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_BROADCAST, bcOut, ux));
                }
                case TENSOR_TRANSPOSE, TENSOR_PERMUTE -> {
                    // u(transpose/permute(x)) -> transpose/permute(u(x)) — restores contiguity!
                    TensorInfo xInfo = TensorRuleSupport.findTensorInfo(g, inner.child(0));
                    TensorInfo uxInfo =
                            TensorRuleSupport.copySym(
                                    TensorInfo.elementwise(
                                            info.dtype(),
                                            xInfo != null ? xInfo.dims() : null,
                                            false,
                                            xInfo != null && xInfo.nothrow()),
                                    xInfo);
                    int ux = g.addHelper(ENode.tensor(n.op(), uxInfo, inner.child(0)));
                    TensorInfo vOut =
                            TensorRuleSupport.copySym(
                                    TensorInfo.view(
                                            info.dtype(),
                                            info.dims() != null ? info.dims() : vi.dims(),
                                            vi.axes(),
                                            info.nothrow() && vi.nothrow(),
                                            false,
                                            null),
                                    info,
                                    vi);
                    out.addAndUnion(id, ENode.tensor(inner.op(), vOut, ux));
                }
                case TENSOR_RESHAPE -> {
                    if (!TensorRuleSupport.hasKnownShape(vi)) {
                        continue;
                    }
                    TensorInfo xInfo = TensorRuleSupport.findTensorInfo(g, inner.child(0));
                    TensorInfo uxInfo =
                            TensorRuleSupport.copySym(
                                    TensorInfo.elementwise(
                                            info.dtype(),
                                            xInfo != null ? xInfo.dims() : null,
                                            false,
                                            xInfo != null && xInfo.nothrow()),
                                    xInfo);
                    int ux = g.addHelper(ENode.tensor(n.op(), uxInfo, inner.child(0)));
                    TensorInfo vOut =
                            TensorRuleSupport.copySym(
                                    TensorInfo.view(
                                            info.dtype(),
                                            info.dims() != null ? info.dims() : vi.dims(),
                                            List.of(),
                                            info.nothrow() && vi.nothrow(),
                                            true,
                                            null),
                                    info,
                                    vi);
                    out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_RESHAPE, vOut, ux));
                }
                case TENSOR_UNSQUEEZE, TENSOR_SQUEEZE -> {
                    TensorInfo xInfo = TensorRuleSupport.findTensorInfo(g, inner.child(0));
                    TensorInfo uxInfo =
                            TensorRuleSupport.copySym(
                                    TensorInfo.elementwise(
                                            info.dtype(),
                                            xInfo != null ? xInfo.dims() : null,
                                            false,
                                            xInfo != null && xInfo.nothrow()),
                                    xInfo);
                    int ux = g.addHelper(ENode.tensor(n.op(), uxInfo, inner.child(0)));
                    TensorInfo vOut =
                            TensorRuleSupport.copySym(
                                    TensorInfo.view(
                                            info.dtype(),
                                            info.dims() != null ? info.dims() : vi.dims(),
                                            vi.axes(),
                                            info.nothrow() && vi.nothrow(),
                                            true,
                                            null),
                                    info,
                                    vi);
                    out.addAndUnion(id, ENode.tensor(inner.op(), vOut, ux));
                }
                default -> {}
            }
        }
    }

    // ---------------------------------------------------------------- R4: View-binary commutation

    private static void viewBinaryCommuteRule(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (!isCommutableBinaryOp(n.op())) {
            return;
        }
        TensorInfo info = TensorRuleSupport.infoOf(n);
        if (info == null || info.hasCustomBroadcast()) {
            return;
        }
        int lClass = n.child(0);
        int rClass = n.child(1);
        if (TensorRuleSupport.isScalarClass(g, lClass)) {
            commuteScalarBinaryView(g, id, n, info, lClass, rClass, true, out);
            return;
        }
        if (TensorRuleSupport.isScalarClass(g, rClass)) {
            commuteScalarBinaryView(g, id, n, info, rClass, lClass, false, out);
            return;
        }
        // view(x) op view(y) -> view(x op y) when both sides share identical view parameters
        for (ENode ln : g.nodesIn(lClass)) {
            if (!isSameViewCommutable(ln.op())) {
                continue;
            }
            TensorInfo li = TensorRuleSupport.infoOf(ln);
            if (li == null) {
                continue;
            }
            for (ENode rn : g.nodesIn(rClass)) {
                if (rn.op() != ln.op()) {
                    continue;
                }
                TensorInfo ri = TensorRuleSupport.infoOf(rn);
                if (ri == null || !sameViewParams(g, ln.op(), li, ri)) {
                    continue;
                }
                TensorInfo lx = TensorRuleSupport.findTensorInfo(g, ln.child(0));
                TensorInfo rx = TensorRuleSupport.findTensorInfo(g, rn.child(0));
                if (ln.op() == ENode.Op.TENSOR_BROADCAST) {
                    if (!TensorRuleSupport.hasKnownShape(li) || li.extra() != null) {
                        continue;
                    }
                    if (isPotentiallyThrowingBinary(n.op(), info.dtype()) && !info.nonEmpty()) {
                        continue;
                    }
                    // Only pull broadcast out when pre-broadcast shapes provably match
                    if (!TensorRuleSupport.hasKnownShape(lx)
                            || !TensorRuleSupport.sameShape(g, lx, rx)) {
                        continue;
                    }
                }
                List<Integer> preDims =
                        (lx != null && lx.dims() != null)
                                ? lx.dims()
                                : (rx != null ? rx.dims() : null);
                if (ln.op() == ENode.Op.TENSOR_RESHAPE && !TensorRuleSupport.sameShape(g, lx, rx)) {
                    continue;
                }
                TensorInfo preSrc = (lx != null && lx.symDims() != null) ? lx : rx;
                TensorInfo binInfo =
                        TensorRuleSupport.copySym(
                                TensorInfo.elementwise(
                                        info.dtype(),
                                        preDims,
                                        false,
                                        info.nothrow() && li.nothrow() && ri.nothrow()),
                                preSrc);
                int combined = g.addHelper(ENode.tensor(n.op(), binInfo, ln.child(0), rn.child(0)));
                boolean vContig =
                        ln.op() == ENode.Op.TENSOR_RESHAPE
                                || ln.op() == ENode.Op.TENSOR_UNSQUEEZE
                                || ln.op() == ENode.Op.TENSOR_SQUEEZE;
                TensorInfo vOut =
                        TensorRuleSupport.copySym(
                                TensorInfo.view(
                                        info.dtype(),
                                        info.dims() != null ? info.dims() : li.dims(),
                                        li.axes(),
                                        info.nothrow() && li.nothrow() && ri.nothrow(),
                                        vContig,
                                        null),
                                info,
                                li);
                out.addAndUnion(id, ENode.tensor(ln.op(), vOut, combined));
            }
        }
    }

    private static void commuteScalarBinaryView(
            EGraphView g,
            int id,
            ENode n,
            TensorInfo info,
            int scalarClass,
            int tensorClass,
            boolean scalarOnLeft,
            EGraphView.MatchRecorder out) {
        boolean mayThrow = isPotentiallyThrowingBinary(n.op(), info.dtype());
        for (ENode inner : g.nodesIn(tensorClass)) {
            if (!isSameViewCommutable(inner.op())) {
                continue;
            }
            TensorInfo vi = TensorRuleSupport.infoOf(inner);
            if (vi == null) {
                continue;
            }
            if (inner.op() == ENode.Op.TENSOR_BROADCAST) {
                if (!TensorRuleSupport.hasKnownShape(vi) || vi.extra() != null) {
                    continue;
                }
                if (mayThrow && !info.nonEmpty()) {
                    continue;
                }
            }
            if (inner.op() == ENode.Op.TENSOR_RESHAPE && !TensorRuleSupport.hasKnownShape(vi)) {
                continue;
            }
            TensorInfo xInfo = TensorRuleSupport.findTensorInfo(g, inner.child(0));
            TensorInfo binInfo =
                    TensorRuleSupport.copySym(
                            TensorInfo.elementwise(
                                    info.dtype(),
                                    xInfo != null ? xInfo.dims() : null,
                                    false,
                                    !mayThrow && xInfo != null && xInfo.nothrow()),
                            xInfo);
            int c0 = scalarOnLeft ? scalarClass : inner.child(0);
            int c1 = scalarOnLeft ? inner.child(0) : scalarClass;
            int bin = g.addHelper(ENode.tensor(n.op(), binInfo, c0, c1));
            boolean vContig =
                    inner.op() == ENode.Op.TENSOR_RESHAPE
                            || inner.op() == ENode.Op.TENSOR_UNSQUEEZE
                            || inner.op() == ENode.Op.TENSOR_SQUEEZE;
            TensorInfo vOut =
                    TensorRuleSupport.copySym(
                            TensorInfo.view(
                                    info.dtype(),
                                    info.dims() != null ? info.dims() : vi.dims(),
                                    vi.axes(),
                                    info.nothrow() && vi.nothrow(),
                                    vContig,
                                    null),
                            info,
                            vi);
            out.addAndUnion(id, ENode.tensor(inner.op(), vOut, bin));
        }
    }

    // ---------------------------------------------------------------- R5: View-reduction
    // commutation

    private static void viewReductionCommuteRule(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (!isReduceOp(n.op())) {
            return;
        }
        TensorInfo info = TensorRuleSupport.infoOf(n);
        if (info == null) {
            return;
        }
        // Case 1: Full reduction (no axes, keepDims=false)
        if (info.axes().isEmpty() && !info.keepDims()) {
            for (ENode inner : g.nodesIn(n.child(0))) {
                TensorInfo vi = TensorRuleSupport.infoOf(inner);
                if (vi == null || !vi.nothrow()) {
                    continue;
                }
                // Order-preserving shape views preserve exact flat iteration order for all reduces
                if (inner.op() == ENode.Op.TENSOR_RESHAPE
                        || inner.op() == ENode.Op.TENSOR_UNSQUEEZE
                        || inner.op() == ENode.Op.TENSOR_SQUEEZE) {
                    out.addAndUnion(id, ENode.tensor(n.op(), info, inner.child(0)));
                } else if ((n.op() == ENode.Op.TENSOR_RMAX || n.op() == ENode.Op.TENSOR_RMIN)
                        && (inner.op() == ENode.Op.TENSOR_TRANSPOSE
                                || inner.op() == ENode.Op.TENSOR_PERMUTE)) {
                    // Full max/min is invariant under any axis permutation
                    out.addAndUnion(id, ENode.tensor(n.op(), info, inner.child(0)));
                }
            }
            return;
        }

        // Case 2: Single-axis reduction over permute:
        // reduce(permute(x, p), ax, kd) -> permute'(reduce(x, p[ax], kd))
        if (info.axes().size() != 1) {
            return;
        }
        int rawAx = info.axes().get(0);
        for (ENode inner : g.nodesIn(n.child(0))) {
            if (inner.op() != ENode.Op.TENSOR_PERMUTE) {
                continue;
            }
            TensorInfo pi = TensorRuleSupport.infoOf(inner);
            if (pi == null || pi.axes().isEmpty()) {
                continue;
            }
            int rank = pi.axes().size();
            int ax = TensorRuleSupport.normalizeAxis(rawAx, rank);
            if (ax < 0) {
                continue;
            }
            int origAx = TensorRuleSupport.normalizeAxis(pi.axes().get(ax), rank);
            if (origAx < 0) {
                continue;
            }
            TensorInfo xInfo = TensorRuleSupport.findTensorInfo(g, inner.child(0));
            List<Integer> xDims = xInfo != null ? xInfo.dims() : null;
            List<Integer> redDims =
                    info.keepDims() ? replaceDim(xDims, origAx, 1) : removeDim(xDims, origAx);
            List<DimExpr> xSym = xInfo != null ? xInfo.effectiveSymDims() : null;
            List<DimExpr> redSym = TensorSymbolicShape.reduce(xSym, origAx, info.keepDims());
            TensorInfo redInfo =
                    TensorRuleSupport.withSym(
                            TensorInfo.reduction(
                                    info.dtype(),
                                    redDims,
                                    List.of(origAx),
                                    info.keepDims(),
                                    info.nothrow() && pi.nothrow()),
                            redSym);
            int redNode = g.addHelper(ENode.tensor(n.op(), redInfo, inner.child(0)));
            List<Integer> pPrime =
                    info.keepDims() ? pi.axes() : permAfterRemovingAxis(pi.axes(), ax, origAx);
            if (pPrime.isEmpty() || TensorRuleSupport.isIdentityPerm(pPrime)) {
                out.union(id, redNode);
            } else {
                TensorInfo pOut =
                        TensorRuleSupport.copySym(
                                TensorInfo.view(
                                        info.dtype(),
                                        info.dims(),
                                        pPrime,
                                        info.nothrow() && pi.nothrow(),
                                        false,
                                        null),
                                info);
                out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_PERMUTE, pOut, redNode));
            }
        }
    }

    // ---------------------------------------------------------------- helpers

    private static boolean isCommutableUnaryOp(ENode.Op op) {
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
                    TENSOR_GELU ->
                    true;
            default -> false;
        };
    }

    private static boolean isCommutableBinaryOp(ENode.Op op) {
        return switch (op) {
            case TENSOR_ADD, TENSOR_SUB, TENSOR_MUL, TENSOR_DIV, TENSOR_MAX, TENSOR_MIN -> true;
            default -> false;
        };
    }

    private static boolean isPotentiallyThrowingBinary(ENode.Op op, String dtype) {
        return op == ENode.Op.TENSOR_DIV && TensorRuleSupport.isIntegralDtype(dtype);
    }

    private static boolean isSameViewCommutable(ENode.Op op) {
        return switch (op) {
            case TENSOR_TRANSPOSE,
                    TENSOR_PERMUTE,
                    TENSOR_RESHAPE,
                    TENSOR_UNSQUEEZE,
                    TENSOR_SQUEEZE,
                    TENSOR_BROADCAST ->
                    true;
            default -> false;
        };
    }

    private static boolean sameViewParams(EGraphView g, ENode.Op op, TensorInfo a, TensorInfo b) {
        return switch (op) {
            case TENSOR_TRANSPOSE -> {
                if (a.axes().size() != 2 || b.axes().size() != 2) {
                    yield false;
                }
                int a0 = a.axes().get(0), a1 = a.axes().get(1);
                int b0 = b.axes().get(0), b1 = b.axes().get(1);
                yield Math.min(a0, a1) == Math.min(b0, b1) && Math.max(a0, a1) == Math.max(b0, b1);
            }
            case TENSOR_PERMUTE, TENSOR_UNSQUEEZE, TENSOR_SQUEEZE -> a.axes().equals(b.axes());
            case TENSOR_RESHAPE, TENSOR_BROADCAST ->
                    a.extra() == null && b.extra() == null && TensorRuleSupport.sameShape(g, a, b);
            default -> false;
        };
    }

    private static DimExpr symSliceEnd(TensorInfo info) {
        if (info == null || !(info.extra() instanceof List<?> raw) || raw.size() != 3) {
            return null;
        }
        if (Integer.valueOf(0).equals(raw.get(0))
                && raw.get(1) instanceof DimExpr endDim
                && Integer.valueOf(1).equals(raw.get(2))) {
            return endDim;
        }
        return null;
    }

    private static boolean isReduceOp(ENode.Op op) {
        return switch (op) {
            case TENSOR_SUM, TENSOR_MEAN, TENSOR_RMAX, TENSOR_RMIN, TENSOR_PROD -> true;
            default -> false;
        };
    }

    @SuppressWarnings("unchecked")
    private static int[] sliceParams(TensorInfo info) {
        if (info == null || !(info.extra() instanceof List<?> raw) || raw.size() != 3) {
            return null;
        }
        if (raw.get(0) instanceof Integer s
                && raw.get(1) instanceof Integer e
                && raw.get(2) instanceof Integer st
                && st > 0
                && s >= 0
                && e >= s) {
            return new int[] {s, e, st};
        }
        return null;
    }

    private static List<Integer> permAfterRemovingAxis(List<Integer> p, int outIdx, int origAx) {
        List<Integer> res = new ArrayList<>(p.size() - 1);
        for (int k = 0; k < p.size(); k++) {
            if (k == outIdx) {
                continue;
            }
            int v = p.get(k);
            res.add(v > origAx ? v - 1 : v);
        }
        return res;
    }

    private static List<Integer> removeDim(List<Integer> dims, int ax) {
        if (dims == null || ax < 0 || ax >= dims.size()) {
            return null;
        }
        List<Integer> res = new ArrayList<>(dims.size() - 1);
        for (int i = 0; i < dims.size(); i++) {
            if (i != ax) {
                res.add(dims.get(i));
            }
        }
        return res;
    }

    private static List<Integer> replaceDim(List<Integer> dims, int ax, int newDim) {
        if (dims == null || ax < 0 || ax >= dims.size()) {
            return null;
        }
        List<Integer> res = new ArrayList<>(dims);
        res.set(ax, newDim);
        return res;
    }

    private static List<Integer> permuteDims(List<Integer> dims, List<Integer> perm) {
        if (dims == null || perm == null || dims.size() != perm.size()) {
            return null;
        }
        List<Integer> res = new ArrayList<>(dims.size());
        for (int idx : perm) {
            if (idx < 0 || idx >= dims.size()) {
                return null;
            }
            res.add(dims.get(idx));
        }
        return res;
    }
}
