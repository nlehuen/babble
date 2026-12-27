package org.babblelang.ir.egraph;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.types.DimAlgebra;

/**
 * Strictly integral-only ({@code "int"} / {@code "long"}) tensor ring, matmul, and reduction
 * rewrite rules ({@code BIP076-I3}, {@code BIP085-D3} Cluster 4).
 *
 * <p>Two's-complement wrapping arithmetic forms an exact commutative ring modulo {@code 2^32} /
 * {@code 2^64}. Floating-point tensors are never reassociated, distributed, or factored by this
 * rule family.
 */
final class TensorIntegralRules {
    private TensorIntegralRules() {}

    static List<EGraphView.RewriteRule> normalRules() {
        return List.of(
                TensorIntegralRules::integralIdentitiesAndFactorRule,
                TensorIntegralRules::integralMatmulLinearAndIdentityRule,
                TensorIntegralRules::integralMatmulAssocRule,
                TensorIntegralRules::integralReductionLinearityRule);
    }

    static List<EGraphView.RewriteRule> expansiveRules() {
        return List.of(
                TensorIntegralRules::integralScalarMatmulRule,
                TensorIntegralRules::integralRingAssocRule);
    }

    // ---------------------------------------------------------------- elementwise ring identities
    // & factoring

    private static void integralIdentitiesAndFactorRule(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        TensorInfo info = TensorRuleSupport.infoOf(n);
        if (info == null
                || !TensorRuleSupport.isIntegralDtype(info.dtype())
                || info.hasCustomBroadcast()) {
            return;
        }
        String dt = info.dtype();
        int l = n.arity() >= 1 ? n.child(0) : -1;
        int r = n.arity() >= 2 ? n.child(1) : -1;

        switch (n.op()) {
            case TENSOR_ADD -> {
                // A + 0 -> A, 0 + A -> A (scalar or matching-shape zeros tensor)
                if (TensorRuleSupport.isIntegralZeroScalar(g, r)
                        || isMatchingZeroTensor(g, r, l, dt)) {
                    out.union(id, l);
                    return;
                }
                if (TensorRuleSupport.isIntegralZeroScalar(g, l)
                        || isMatchingZeroTensor(g, l, r, dt)) {
                    out.union(id, r);
                    return;
                }
                // A * C + B * C -> (A + B) * C
                tryFactorBinaryMul(g, id, info, l, r, ENode.Op.TENSOR_ADD, out);
            }
            case TENSOR_SUB -> {
                // A - 0 -> A (scalar or matching-shape zeros tensor)
                if (TensorRuleSupport.isIntegralZeroScalar(g, r)
                        || isMatchingZeroTensor(g, r, l, dt)) {
                    out.union(id, l);
                    return;
                }
                // A - A -> zeros(shape) (guarded by nothrow + known shape)
                if (g.find(l) == g.find(r)
                        && TensorRuleSupport.isClassNothrow(g, l)
                        && TensorRuleSupport.hasKnownShape(info)) {
                    Object zero = "long".equals(dt) ? 0L : 0;
                    out.addAndUnion(
                            id,
                            ENode.tensor(
                                    ENode.Op.TENSOR_FULL,
                                    TensorRuleSupport.copySym(
                                            TensorInfo.factory(dt, info.dims(), true, zero),
                                            info)));
                    return;
                }
                // A * C - B * C -> (A - B) * C
                tryFactorBinaryMul(g, id, info, l, r, ENode.Op.TENSOR_SUB, out);
            }
            case TENSOR_MUL -> {
                // A * ones(S) -> A, ones(S) * A -> A (matching-shape integral ones tensor)
                if (isMatchingOneTensor(g, r, l, dt)) {
                    out.union(id, l);
                    return;
                }
                if (isMatchingOneTensor(g, l, r, dt)) {
                    out.union(id, r);
                    return;
                }
                // A * 0 -> zeros(shape), 0 * A -> zeros(shape) (scalar or matching zeros tensor)
                if (TensorRuleSupport.hasKnownShape(info)) {
                    Object zero = "long".equals(dt) ? 0L : 0;
                    if ((TensorRuleSupport.isIntegralZeroScalar(g, r)
                                    || isMatchingZeroTensor(g, r, l, dt))
                            && TensorRuleSupport.isClassNothrow(g, l)) {
                        out.addAndUnion(
                                id,
                                ENode.tensor(
                                        ENode.Op.TENSOR_FULL,
                                        TensorRuleSupport.copySym(
                                                TensorInfo.factory(dt, info.dims(), true, zero),
                                                info)));
                        return;
                    }
                    if ((TensorRuleSupport.isIntegralZeroScalar(g, l)
                                    || isMatchingZeroTensor(g, l, r, dt))
                            && TensorRuleSupport.isClassNothrow(g, r)) {
                        out.addAndUnion(
                                id,
                                ENode.tensor(
                                        ENode.Op.TENSOR_FULL,
                                        TensorRuleSupport.copySym(
                                                TensorInfo.factory(dt, info.dims(), true, zero),
                                                info)));
                    }
                }
            }
            default -> {}
        }
    }

    private static boolean isMatchingZeroTensor(
            EGraphView g, int zeroClass, int otherClass, String dt) {
        TensorInfo oi = TensorRuleSupport.findTensorInfo(g, otherClass);
        if (!TensorRuleSupport.hasKnownShape(oi)) {
            return false;
        }
        for (ENode n : g.nodesIn(zeroClass)) {
            if (n.op() == ENode.Op.TENSOR_FULL && isZeroFill(n)) {
                TensorInfo fi = TensorRuleSupport.infoOf(n);
                if (fi != null && dt.equals(fi.dtype()) && TensorRuleSupport.sameShape(g, fi, oi)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isMatchingOneTensor(
            EGraphView g, int oneClass, int otherClass, String dt) {
        TensorInfo oi = TensorRuleSupport.findTensorInfo(g, otherClass);
        if (!TensorRuleSupport.hasKnownShape(oi)) {
            return false;
        }
        for (ENode n : g.nodesIn(oneClass)) {
            if (n.op() == ENode.Op.TENSOR_FULL) {
                TensorInfo fi = TensorRuleSupport.infoOf(n);
                if (fi != null
                        && dt.equals(fi.dtype())
                        && TensorRuleSupport.isIntegralOneFillValue(fi.extra())
                        && TensorRuleSupport.sameShape(g, fi, oi)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void tryFactorBinaryMul(
            EGraphView g,
            int id,
            TensorInfo info,
            int lClass,
            int rClass,
            ENode.Op addOrSub,
            EGraphView.MatchRecorder out) {
        for (ENode ln : g.nodesIn(lClass)) {
            if (ln.op() != ENode.Op.TENSOR_MUL) {
                continue;
            }
            TensorInfo li = TensorRuleSupport.infoOf(ln);
            if (li == null || li.hasCustomBroadcast()) {
                continue;
            }
            for (ENode rn : g.nodesIn(rClass)) {
                if (rn.op() != ENode.Op.TENSOR_MUL) {
                    continue;
                }
                TensorInfo ri = TensorRuleSupport.infoOf(rn);
                if (ri == null || ri.hasCustomBroadcast()) {
                    continue;
                }
                int a0 = g.find(ln.child(0)), a1 = g.find(ln.child(1));
                int b0 = g.find(rn.child(0)), b1 = g.find(rn.child(1));
                int common = -1, leftRem = -1, rightRem = -1;
                if (a1 == b1) {
                    common = a1;
                    leftRem = a0;
                    rightRem = b0;
                } else if (a0 == b0) {
                    common = a0;
                    leftRem = a1;
                    rightRem = b1;
                } else if (a1 == b0) {
                    common = a1;
                    leftRem = a0;
                    rightRem = b1;
                } else if (a0 == b1) {
                    common = a0;
                    leftRem = a1;
                    rightRem = b0;
                }
                if (common < 0) {
                    continue;
                }
                // Ensure both remaining terms are tensor-shaped with provably matching shapes
                TensorInfo lrInfo = TensorRuleSupport.findTensorInfo(g, leftRem);
                TensorInfo rrInfo = TensorRuleSupport.findTensorInfo(g, rightRem);
                if (!TensorRuleSupport.hasKnownShape(lrInfo)
                        || !TensorRuleSupport.sameShape(g, lrInfo, rrInfo)) {
                    continue;
                }
                TensorInfo sumInfo =
                        TensorRuleSupport.copySym(
                                TensorInfo.elementwise(
                                        info.dtype(),
                                        lrInfo.dims(),
                                        false,
                                        lrInfo.nothrow() && rrInfo.nothrow()),
                                lrInfo);
                int combined = g.addHelper(ENode.tensor(addOrSub, sumInfo, leftRem, rightRem));
                out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_MUL, info, combined, common));
                return;
            }
        }
    }

    // ---------------------------------------------------------------- integral elementwise
    // associativity (expansive)

    private static void integralRingAssocRule(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (n.op() != ENode.Op.TENSOR_ADD && n.op() != ENode.Op.TENSOR_MUL) {
            return;
        }
        TensorInfo info = TensorRuleSupport.infoOf(n);
        if (info == null
                || !TensorRuleSupport.isIntegralDtype(info.dtype())
                || info.hasCustomBroadcast()
                || !TensorRuleSupport.hasKnownShape(info)) {
            return;
        }
        int l = n.child(0), r = n.child(1);
        // (A op B) op C -> A op (B op C) when all 3 operands share the same known shape
        for (ENode ln : g.nodesIn(l)) {
            if (ln.op() != n.op()) {
                continue;
            }
            TensorInfo li = TensorRuleSupport.infoNoBroadcast(ln);
            if (li == null || !TensorRuleSupport.sameShape(g, info, li)) {
                continue;
            }
            TensorInfo bi = TensorRuleSupport.findTensorInfo(g, ln.child(1));
            TensorInfo ci = TensorRuleSupport.findTensorInfo(g, r);
            if (sameShapeOrScalar(g, bi, info, ln.child(1))
                    && sameShapeOrScalar(g, ci, info, r)
                    && !(TensorRuleSupport.isScalarClass(g, ln.child(1))
                            && TensorRuleSupport.isScalarClass(g, r))) {
                int bc = g.addHelper(ENode.tensor(n.op(), info, ln.child(1), r));
                out.addAndUnion(id, ENode.tensor(n.op(), info, ln.child(0), bc));
            }
        }
        // A op (B op C) -> (A op B) op C
        for (ENode rn : g.nodesIn(r)) {
            if (rn.op() != n.op()) {
                continue;
            }
            TensorInfo ri = TensorRuleSupport.infoNoBroadcast(rn);
            if (ri == null || !TensorRuleSupport.sameShape(g, info, ri)) {
                continue;
            }
            TensorInfo ai = TensorRuleSupport.findTensorInfo(g, l);
            TensorInfo bi = TensorRuleSupport.findTensorInfo(g, rn.child(0));
            if (sameShapeOrScalar(g, ai, info, l)
                    && sameShapeOrScalar(g, bi, info, rn.child(0))
                    && !(TensorRuleSupport.isScalarClass(g, l)
                            && TensorRuleSupport.isScalarClass(g, rn.child(0)))) {
                int ab = g.addHelper(ENode.tensor(n.op(), info, l, rn.child(0)));
                out.addAndUnion(id, ENode.tensor(n.op(), info, ab, rn.child(1)));
            }
        }
    }

    private static boolean sameShapeOrScalar(
            EGraphView g, TensorInfo ti, TensorInfo expectedInfo, int classId) {
        if (TensorRuleSupport.isScalarClass(g, classId)) {
            return true;
        }
        return TensorRuleSupport.sameShape(g, ti, expectedInfo);
    }

    // ---------------------------------------------------------------- matmul distributivity &
    // eye/zeros identities

    private static void integralMatmulLinearAndIdentityRule(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        TensorInfo info = TensorRuleSupport.infoOf(n);
        if (info == null || !TensorRuleSupport.isIntegralDtype(info.dtype())) {
            return;
        }
        String dt = info.dtype();

        // 1. Matmul factoring: A @ C +/- B @ C -> (A +/- B) @ C and A @ B +/- A @ C -> A @ (B +/-
        // C)
        if ((n.op() == ENode.Op.TENSOR_ADD || n.op() == ENode.Op.TENSOR_SUB)
                && !info.hasCustomBroadcast()) {
            int l = n.child(0), r = n.child(1);
            for (ENode lm : g.nodesIn(l)) {
                if (lm.op() != ENode.Op.TENSOR_MATMUL) {
                    continue;
                }
                TensorInfo li = TensorRuleSupport.infoMatchingDtype(lm, dt, false);
                if (li == null || !TensorRuleSupport.hasSameAccumDtype(li)) {
                    continue;
                }
                for (ENode rm : g.nodesIn(r)) {
                    if (rm.op() != ENode.Op.TENSOR_MATMUL) {
                        continue;
                    }
                    TensorInfo ri = TensorRuleSupport.infoMatchingDtype(rm, dt, false);
                    if (ri == null || !Objects.equals(li.accumDtype(), ri.accumDtype())) {
                        continue;
                    }
                    // A @ C +/- B @ C -> (A +/- B) @ C
                    if (g.find(lm.child(1)) == g.find(rm.child(1))) {
                        TensorInfo aInfo = TensorRuleSupport.findTensorInfo(g, lm.child(0));
                        TensorInfo bInfo = TensorRuleSupport.findTensorInfo(g, rm.child(0));
                        if (TensorRuleSupport.hasKnownShape(aInfo)
                                && TensorRuleSupport.sameShape(g, aInfo, bInfo)) {
                            TensorInfo abInfo =
                                    TensorRuleSupport.copySym(
                                            TensorInfo.elementwise(
                                                    dt,
                                                    aInfo.dims(),
                                                    false,
                                                    aInfo.nothrow() && bInfo.nothrow()),
                                            aInfo);
                            int ab =
                                    g.addHelper(
                                            ENode.tensor(n.op(), abInfo, lm.child(0), rm.child(0)));
                            out.addAndUnion(
                                    id, ENode.tensor(ENode.Op.TENSOR_MATMUL, li, ab, lm.child(1)));
                            return;
                        }
                    }
                    // A @ B +/- A @ C -> A @ (B +/- C)
                    if (g.find(lm.child(0)) == g.find(rm.child(0))) {
                        TensorInfo bInfo = TensorRuleSupport.findTensorInfo(g, lm.child(1));
                        TensorInfo cInfo = TensorRuleSupport.findTensorInfo(g, rm.child(1));
                        if (TensorRuleSupport.hasKnownShape(bInfo)
                                && TensorRuleSupport.sameShape(g, bInfo, cInfo)) {
                            TensorInfo bcInfo =
                                    TensorRuleSupport.copySym(
                                            TensorInfo.elementwise(
                                                    dt,
                                                    bInfo.dims(),
                                                    false,
                                                    bInfo.nothrow() && cInfo.nothrow()),
                                            bInfo);
                            int bc =
                                    g.addHelper(
                                            ENode.tensor(n.op(), bcInfo, lm.child(1), rm.child(1)));
                            out.addAndUnion(
                                    id, ENode.tensor(ENode.Op.TENSOR_MATMUL, li, lm.child(0), bc));
                            return;
                        }
                    }
                }
            }
            return;
        }

        // 2. Matmul identities with eye / zeros (2-D concrete or symbolic shapes)
        if (n.op() != ENode.Op.TENSOR_MATMUL) {
            return;
        }
        if (!TensorRuleSupport.hasSameAccumDtype(info)) {
            return;
        }
        int lhs = n.child(0), rhs = n.child(1);
        TensorInfo lInfo = TensorRuleSupport.findTensorInfo(g, lhs);
        TensorInfo rInfo = TensorRuleSupport.findTensorInfo(g, rhs);
        List<DimExpr> lSym = lInfo != null ? lInfo.effectiveSymDims() : null;
        List<DimExpr> rSym = rInfo != null ? rInfo.effectiveSymDims() : null;
        if (!TensorSymbolicShape.hasKnownNonDynDims(lSym)
                || !TensorSymbolicShape.hasKnownNonDynDims(rSym)
                || lSym.size() != 2
                || rSym.size() != 2
                || !DimAlgebra.areEquivalent(lSym.get(1), rSym.get(0), g.dimConstraints())) {
            return;
        }
        List<DimExpr> outSym = List.of(lSym.get(0), rSym.get(1));
        List<Integer> outDims = TensorSymbolicShape.toStaticDims(outSym);
        Object zero = "long".equals(dt) ? 0L : 0;
        for (ENode rn : g.nodesIn(rhs)) {
            if (rn.op() == ENode.Op.TENSOR_EYE) {
                out.union(id, lhs);
                return;
            }
            if (rn.op() == ENode.Op.TENSOR_FULL
                    && isZeroFill(rn)
                    && TensorRuleSupport.isClassNothrow(g, lhs)) {
                out.addAndUnion(
                        id,
                        ENode.tensor(
                                ENode.Op.TENSOR_FULL,
                                TensorRuleSupport.withSym(
                                        TensorInfo.factory(dt, outDims, true, zero), outSym)));
                return;
            }
        }
        for (ENode ln : g.nodesIn(lhs)) {
            if (ln.op() == ENode.Op.TENSOR_EYE) {
                out.union(id, rhs);
                return;
            }
            if (ln.op() == ENode.Op.TENSOR_FULL
                    && isZeroFill(ln)
                    && TensorRuleSupport.isClassNothrow(g, rhs)) {
                out.addAndUnion(
                        id,
                        ENode.tensor(
                                ENode.Op.TENSOR_FULL,
                                TensorRuleSupport.withSym(
                                        TensorInfo.factory(dt, outDims, true, zero), outSym)));
                return;
            }
        }
    }

    private static boolean isZeroFill(ENode node) {
        TensorInfo ti = TensorRuleSupport.infoOf(node);
        if (ti == null || ti.extra() == null) {
            return false;
        }
        return (ti.extra() instanceof Integer i && i == 0)
                || (ti.extra() instanceof Long l && l == 0L);
    }

    // ---------------------------------------------------------------- scalar-matmul commutation

    private static void integralScalarMatmulRule(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        TensorInfo info = TensorRuleSupport.infoOf(n);
        if (info == null
                || !TensorRuleSupport.isIntegralDtype(info.dtype())
                || info.hasCustomBroadcast()) {
            return;
        }
        if (n.op() == ENode.Op.TENSOR_MATMUL) {
            if (!TensorRuleSupport.hasSameAccumDtype(info)) {
                return;
            }
            int lhs = n.child(0);
            int rhs = n.child(1);
            // (A * c) @ B -> (A @ B) * c
            for (ENode ln : g.nodesIn(lhs)) {
                if (ln.op() != ENode.Op.TENSOR_MUL) {
                    continue;
                }
                TensorInfo li = TensorRuleSupport.infoOf(ln);
                if (li != null && li.hasCustomBroadcast()) {
                    continue;
                }
                int aClass = -1, cClass = -1;
                if (TensorRuleSupport.isIntegralScalar(g, ln.child(1), info.dtype())) {
                    aClass = ln.child(0);
                    cClass = ln.child(1);
                } else if (TensorRuleSupport.isIntegralScalar(g, ln.child(0), info.dtype())) {
                    aClass = ln.child(1);
                    cClass = ln.child(0);
                }
                if (aClass >= 0) {
                    int ab = g.addHelper(ENode.tensor(ENode.Op.TENSOR_MATMUL, info, aClass, rhs));
                    TensorInfo mulInfo =
                            TensorRuleSupport.copySym(
                                    TensorInfo.elementwise(
                                            info.dtype(), info.dims(), false, info.nothrow()),
                                    info);
                    out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_MUL, mulInfo, ab, cClass));
                }
            }
            // A @ (B * c) -> (A @ B) * c
            for (ENode rn : g.nodesIn(rhs)) {
                if (rn.op() != ENode.Op.TENSOR_MUL) {
                    continue;
                }
                TensorInfo ri = TensorRuleSupport.infoOf(rn);
                if (ri != null && ri.hasCustomBroadcast()) {
                    continue;
                }
                int bClass = -1, cClass = -1;
                if (TensorRuleSupport.isIntegralScalar(g, rn.child(1), info.dtype())) {
                    bClass = rn.child(0);
                    cClass = rn.child(1);
                } else if (TensorRuleSupport.isIntegralScalar(g, rn.child(0), info.dtype())) {
                    bClass = rn.child(1);
                    cClass = rn.child(0);
                }
                if (bClass >= 0) {
                    int ab = g.addHelper(ENode.tensor(ENode.Op.TENSOR_MATMUL, info, lhs, bClass));
                    TensorInfo mulInfo =
                            TensorRuleSupport.copySym(
                                    TensorInfo.elementwise(
                                            info.dtype(), info.dims(), false, info.nothrow()),
                                    info);
                    out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_MUL, mulInfo, ab, cClass));
                }
            }
        } else if (n.op() == ENode.Op.TENSOR_MUL) {
            // (A @ B) * c -> (A * c) @ B and A @ (B * c)
            int mmClass = -1, cClass = -1;
            if (TensorRuleSupport.isIntegralScalar(g, n.child(1), info.dtype())) {
                mmClass = n.child(0);
                cClass = n.child(1);
            } else if (TensorRuleSupport.isIntegralScalar(g, n.child(0), info.dtype())) {
                mmClass = n.child(1);
                cClass = n.child(0);
            }
            if (mmClass < 0) {
                return;
            }
            for (ENode mm : g.nodesIn(mmClass)) {
                if (mm.op() != ENode.Op.TENSOR_MATMUL) {
                    continue;
                }
                TensorInfo mi = TensorRuleSupport.infoMatchingDtype(mm, info.dtype(), false);
                if (mi == null || !TensorRuleSupport.hasSameAccumDtype(mi)) {
                    continue;
                }
                int aClass = mm.child(0);
                int bClass = mm.child(1);
                TensorInfo aInfo = TensorRuleSupport.findTensorInfo(g, aClass);
                TensorInfo bInfo = TensorRuleSupport.findTensorInfo(g, bClass);
                TensorInfo aMulInfo =
                        TensorRuleSupport.copySym(
                                TensorInfo.elementwise(
                                        info.dtype(),
                                        aInfo != null ? aInfo.dims() : null,
                                        false,
                                        aInfo != null && aInfo.nothrow()),
                                aInfo);
                TensorInfo bMulInfo =
                        TensorRuleSupport.copySym(
                                TensorInfo.elementwise(
                                        info.dtype(),
                                        bInfo != null ? bInfo.dims() : null,
                                        false,
                                        bInfo != null && bInfo.nothrow()),
                                bInfo);
                int ac = g.addHelper(ENode.tensor(ENode.Op.TENSOR_MUL, aMulInfo, aClass, cClass));
                int bc = g.addHelper(ENode.tensor(ENode.Op.TENSOR_MUL, bMulInfo, bClass, cClass));
                out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_MATMUL, mi, ac, bClass));
                out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_MATMUL, mi, aClass, bc));
            }
        }
    }

    // ---------------------------------------------------------------- batched N-D matmul chain
    // reassociation

    private static void integralMatmulAssocRule(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (n.op() != ENode.Op.TENSOR_MATMUL) {
            return;
        }
        TensorInfo outerInfo = TensorRuleSupport.infoOf(n);
        if (outerInfo == null || !TensorRuleSupport.isIntegralDtype(outerInfo.dtype())) {
            return;
        }
        String dtype = outerInfo.dtype();
        String accum = outerInfo.accumDtype();
        int leftClass = n.child(0);
        int rightClass = n.child(1);

        // (A @ B) @ C -> A @ (B @ C) for matching batch prefix (concrete or symbolic, BIP087-D6)
        for (ENode ab : g.nodesIn(leftClass)) {
            if (ab.op() != ENode.Op.TENSOR_MATMUL) {
                continue;
            }
            TensorInfo abInfo = TensorRuleSupport.infoOf(ab);
            if (abInfo == null
                    || !dtype.equals(abInfo.dtype())
                    || !Objects.equals(accum, abInfo.accumDtype())) {
                continue;
            }
            ChainDims cd = matchBatchedChain(g, ab.child(0), ab.child(1), rightClass);
            if (cd == null) {
                continue;
            }
            long leftFlops = cd.mEst * cd.kEst * cd.nEst + cd.mEst * cd.nEst * cd.pEst;
            long rightFlops = cd.kEst * cd.nEst * cd.pEst + cd.mEst * cd.kEst * cd.pEst;
            if (rightFlops < leftFlops) {
                List<DimExpr> bcSym = withTail(cd.batch, cd.k, cd.p);
                List<DimExpr> abcSym = withTail(cd.batch, cd.m, cd.p);
                TensorInfo bcInfo =
                        TensorRuleSupport.withSym(
                                TensorInfo.matmul(
                                        dtype,
                                        TensorSymbolicShape.toStaticDims(bcSym),
                                        accum,
                                        cd.nConst,
                                        outerInfo.nothrow()),
                                bcSym);
                int bc =
                        g.addHelper(
                                ENode.tensor(
                                        ENode.Op.TENSOR_MATMUL, bcInfo, ab.child(1), rightClass));
                TensorInfo abcInfo =
                        TensorRuleSupport.withSym(
                                TensorInfo.matmul(
                                        dtype,
                                        TensorSymbolicShape.toStaticDims(abcSym),
                                        accum,
                                        cd.kConst,
                                        outerInfo.nothrow()),
                                abcSym);
                out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_MATMUL, abcInfo, ab.child(0), bc));
            }
        }

        // A @ (B @ C) -> (A @ B) @ C
        for (ENode bc : g.nodesIn(rightClass)) {
            if (bc.op() != ENode.Op.TENSOR_MATMUL) {
                continue;
            }
            TensorInfo bcInfo = TensorRuleSupport.infoOf(bc);
            if (bcInfo == null
                    || !dtype.equals(bcInfo.dtype())
                    || !Objects.equals(accum, bcInfo.accumDtype())) {
                continue;
            }
            ChainDims cd = matchBatchedChain(g, leftClass, bc.child(0), bc.child(1));
            if (cd == null) {
                continue;
            }
            long leftFlops = cd.mEst * cd.kEst * cd.nEst + cd.mEst * cd.nEst * cd.pEst;
            long rightFlops = cd.kEst * cd.nEst * cd.pEst + cd.mEst * cd.kEst * cd.pEst;
            if (leftFlops < rightFlops) {
                List<DimExpr> abSym = withTail(cd.batch, cd.m, cd.n);
                List<DimExpr> abcSym = withTail(cd.batch, cd.m, cd.p);
                TensorInfo abInfo =
                        TensorRuleSupport.withSym(
                                TensorInfo.matmul(
                                        dtype,
                                        TensorSymbolicShape.toStaticDims(abSym),
                                        accum,
                                        cd.kConst,
                                        outerInfo.nothrow()),
                                abSym);
                int ab =
                        g.addHelper(
                                ENode.tensor(
                                        ENode.Op.TENSOR_MATMUL, abInfo, leftClass, bc.child(0)));
                TensorInfo abcInfo =
                        TensorRuleSupport.withSym(
                                TensorInfo.matmul(
                                        dtype,
                                        TensorSymbolicShape.toStaticDims(abcSym),
                                        accum,
                                        cd.nConst,
                                        outerInfo.nothrow()),
                                abcSym);
                out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_MATMUL, abcInfo, ab, bc.child(1)));
            }
        }
    }

    private record ChainDims(
            List<DimExpr> batch,
            DimExpr m,
            DimExpr k,
            DimExpr n,
            DimExpr p,
            long mEst,
            long kEst,
            long nEst,
            long pEst,
            int kConst,
            int nConst) {}

    private static ChainDims matchBatchedChain(EGraphView g, int a, int b, int c) {
        TensorInfo ai = TensorRuleSupport.findTensorInfo(g, a);
        TensorInfo bi = TensorRuleSupport.findTensorInfo(g, b);
        TensorInfo ci = TensorRuleSupport.findTensorInfo(g, c);
        List<DimExpr> as = ai != null ? ai.effectiveSymDims() : null;
        List<DimExpr> bs = bi != null ? bi.effectiveSymDims() : null;
        List<DimExpr> cs = ci != null ? ci.effectiveSymDims() : null;
        if (!TensorSymbolicShape.hasKnownNonDynDims(as)
                || !TensorSymbolicShape.hasKnownNonDynDims(bs)
                || !TensorSymbolicShape.hasKnownNonDynDims(cs)) {
            return null;
        }
        int r = as.size();
        if (r < 2 || bs.size() != r || cs.size() != r) {
            return null;
        }
        List<DimExpr> batch = as.subList(0, r - 2);
        if (!TensorSymbolicShape.sameShape(batch, bs.subList(0, r - 2), g.dimConstraints())
                || !TensorSymbolicShape.sameShape(
                        batch, cs.subList(0, r - 2), g.dimConstraints())) {
            return null;
        }
        DimExpr m = as.get(r - 2), k = as.get(r - 1);
        DimExpr k2 = bs.get(r - 2), n = bs.get(r - 1);
        DimExpr n2 = cs.get(r - 2), p = cs.get(r - 1);
        if (!DimAlgebra.areEquivalent(k, k2, g.dimConstraints())
                || !DimAlgebra.areEquivalent(n, n2, g.dimConstraints())) {
            return null;
        }
        int kConst = ai.dims() != null && ai.dims().size() == r ? ai.dims().get(r - 1) : -1;
        int nConst = bi.dims() != null && bi.dims().size() == r ? bi.dims().get(r - 1) : -1;
        return new ChainDims(
                batch,
                m,
                k,
                n,
                p,
                TensorSymbolicShape.estimateDim(m, TensorSymbolicShape.SYM_DIM_ESTIMATE),
                TensorSymbolicShape.estimateDim(k, TensorSymbolicShape.SYM_DIM_ESTIMATE),
                TensorSymbolicShape.estimateDim(n, TensorSymbolicShape.SYM_DIM_ESTIMATE),
                TensorSymbolicShape.estimateDim(p, TensorSymbolicShape.SYM_DIM_ESTIMATE),
                kConst,
                nConst);
    }

    private static <T> List<T> withTail(List<T> batch, T d0, T d1) {
        List<T> res = new ArrayList<>(batch.size() + 2);
        res.addAll(batch);
        res.add(d0);
        res.add(d1);
        return res;
    }

    // ---------------------------------------------------------------- integral reduction linearity

    private static void integralReductionLinearityRule(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        TensorInfo info = TensorRuleSupport.infoOf(n);
        if (info == null || !TensorRuleSupport.isIntegralDtype(info.dtype())) {
            return;
        }
        String dt = info.dtype();
        if (n.op() == ENode.Op.TENSOR_SUM) {
            for (ENode inner : g.nodesIn(n.child(0))) {
                // sum(A * c, ax, kd) -> sum(A, ax, kd) * c (hoists scalar multiply out of sum!)
                if (inner.op() == ENode.Op.TENSOR_MUL) {
                    TensorInfo mi = TensorRuleSupport.infoOf(inner);
                    if (mi != null && mi.hasCustomBroadcast()) {
                        continue;
                    }
                    int aClass = -1, cClass = -1;
                    if (TensorRuleSupport.isIntegralScalar(g, inner.child(1), dt)) {
                        aClass = inner.child(0);
                        cClass = inner.child(1);
                    } else if (TensorRuleSupport.isIntegralScalar(g, inner.child(0), dt)) {
                        aClass = inner.child(1);
                        cClass = inner.child(0);
                    }
                    if (aClass >= 0) {
                        int sumA = g.addHelper(ENode.tensor(ENode.Op.TENSOR_SUM, info, aClass));
                        TensorInfo mulInfo =
                                TensorRuleSupport.copySym(
                                        TensorInfo.elementwise(
                                                dt, info.dims(), false, info.nothrow()),
                                        info);
                        out.addAndUnion(
                                id, ENode.tensor(ENode.Op.TENSOR_MUL, mulInfo, sumA, cClass));
                    }
                }
                // sum(full(shape, c), ax, kd) -> full(outShape, c * reducedCount)
                if (inner.op() == ENode.Op.TENSOR_FULL
                        && TensorRuleSupport.isStaticPositiveShape(info.dims())) {
                    TensorInfo fi = TensorRuleSupport.infoOf(inner);
                    if (fi == null
                            || fi.extra() == null
                            || !TensorRuleSupport.isStaticPositiveShape(fi.dims())) {
                        continue;
                    }
                    long inProd = TensorRuleSupport.staticProduct(fi.dims());
                    long outProd = TensorRuleSupport.staticProduct(info.dims());
                    if (outProd > 0 && inProd % outProd == 0) {
                        long factor = inProd / outProd;
                        Object folded =
                                "long".equals(dt)
                                        ? ((Number) fi.extra()).longValue() * factor
                                        : (int) (((Number) fi.extra()).intValue() * factor);
                        out.addAndUnion(
                                id,
                                ENode.tensor(
                                        ENode.Op.TENSOR_FULL,
                                        TensorInfo.factory(dt, info.dims(), true, folded)));
                    }
                }
            }
            return;
        }
        // sum(A, ax, kd) + sum(B, ax, kd) -> sum(A + B, ax, kd) when shapes provably match
        if ((n.op() == ENode.Op.TENSOR_ADD || n.op() == ENode.Op.TENSOR_SUB)
                && !info.hasCustomBroadcast()) {
            for (ENode ls : g.nodesIn(n.child(0))) {
                if (ls.op() != ENode.Op.TENSOR_SUM) {
                    continue;
                }
                TensorInfo li = TensorRuleSupport.infoOf(ls);
                if (li == null) {
                    continue;
                }
                for (ENode rs : g.nodesIn(n.child(1))) {
                    if (rs.op() != ENode.Op.TENSOR_SUM) {
                        continue;
                    }
                    TensorInfo ri = TensorRuleSupport.infoOf(rs);
                    if (ri == null
                            || !li.axes().equals(ri.axes())
                            || li.keepDims() != ri.keepDims()) {
                        continue;
                    }
                    TensorInfo aInfo = TensorRuleSupport.findTensorInfo(g, ls.child(0));
                    TensorInfo bInfo = TensorRuleSupport.findTensorInfo(g, rs.child(0));
                    if (TensorRuleSupport.hasKnownShape(aInfo)
                            && TensorRuleSupport.sameShape(g, aInfo, bInfo)) {
                        TensorInfo combInfo =
                                TensorRuleSupport.copySym(
                                        TensorInfo.elementwise(
                                                dt,
                                                aInfo.dims(),
                                                false,
                                                aInfo.nothrow() && bInfo.nothrow()),
                                        aInfo);
                        int comb =
                                g.addHelper(
                                        ENode.tensor(n.op(), combInfo, ls.child(0), rs.child(0)));
                        out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_SUM, li, comb));
                        return;
                    }
                }
            }
        }
    }
}
