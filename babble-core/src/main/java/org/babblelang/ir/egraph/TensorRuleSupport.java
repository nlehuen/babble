package org.babblelang.ir.egraph;

import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.runtime.jvm.BFloat16;
import org.babblelang.runtime.jvm.Float16;

/**
 * Shared shape, dtype, scalar-constant, and permutation helpers for modular tensor e-graph rule
 * families ({@code BIP076-I3}, {@code BIP085-D3}).
 */
final class TensorRuleSupport {
    private TensorRuleSupport() {}

    static TensorInfo infoOf(ENode node) {
        return node != null && node.literal() instanceof TensorInfo ti ? ti : null;
    }

    static TensorInfo findTensorInfo(EGraphView g, int classId) {
        TensorInfo withDims = null;
        TensorInfo fallback = null;
        for (ENode n : g.nodesIn(classId)) {
            TensorInfo ti = infoOf(n);
            if (ti != null) {
                if (ti.symDims() != null) {
                    return ti;
                }
                if (ti.dims() != null && withDims == null) {
                    withDims = ti;
                } else if (fallback == null) {
                    fallback = ti;
                }
            }
        }
        return withDims != null ? withDims : fallback;
    }

    static boolean isClassNothrow(EGraphView g, int classId) {
        for (ENode n : g.nodesIn(classId)) {
            if (n.op() == ENode.Op.CONST) {
                return true;
            }
            TensorInfo ti = infoOf(n);
            if (ti != null && ti.nothrow()) {
                return true;
            }
        }
        return false;
    }

    static boolean hasRank(EGraphView g, int classId, int expectedRank) {
        TensorInfo ti = findTensorInfo(g, classId);
        return ti != null && ti.dims() != null && ti.dims().size() == expectedRank;
    }

    static boolean has2DShapeUnitAxis(EGraphView g, int classId, int unitAxis) {
        TensorInfo ti = findTensorInfo(g, classId);
        return ti != null
                && ti.dims() != null
                && ti.dims().size() == 2
                && ti.dims().get(unitAxis) == 1;
    }

    static boolean isIntegralDtype(String dt) {
        return "int".equals(dt) || "long".equals(dt);
    }

    static boolean isFloatingDtype(String dt) {
        return "float".equals(dt)
                || "double".equals(dt)
                || "float16".equals(dt)
                || "bfloat16".equals(dt);
    }

    static boolean isScalarClass(EGraphView g, int classId) {
        for (ENode n : g.nodesIn(classId)) {
            if ((n.op() == ENode.Op.CONST || n.op() == ENode.Op.OPAQUE) && n.kind().isNumeric()) {
                return true;
            }
        }
        return false;
    }

    static boolean isIntegralScalar(EGraphView g, int classId, String dtype) {
        for (ENode n : g.nodesIn(classId)) {
            if ((n.op() == ENode.Op.CONST || n.op() == ENode.Op.OPAQUE) && n.isIntegral()) {
                if ("int".equals(dtype) && n.kind() == PrimitiveKind.INT) {
                    return true;
                }
                if ("long".equals(dtype)
                        && (n.kind() == PrimitiveKind.LONG || n.kind() == PrimitiveKind.INT)) {
                    return true;
                }
            }
        }
        return false;
    }

    static boolean isOneScalar(EGraphView g, int classId) {
        return isExactSmallIntScalar(g, classId, 1);
    }

    static boolean isNegOneScalar(EGraphView g, int classId) {
        return isExactSmallIntScalar(g, classId, -1);
    }

    static boolean isTwoScalar(EGraphView g, int classId) {
        return isExactSmallIntScalar(g, classId, 2);
    }

    private static boolean isExactSmallIntScalar(EGraphView g, int classId, int target) {
        ENode c = g.constantOf(classId);
        if (c == null || c.literal() == null) {
            return false;
        }
        Object lit = c.literal();
        if (lit instanceof Integer i) {
            return i == target;
        }
        if (lit instanceof Long l) {
            return l == target;
        }
        if (lit instanceof Float f) {
            return Float.floatToRawIntBits(f) == Float.floatToRawIntBits((float) target);
        }
        if (lit instanceof Double d) {
            return Double.doubleToRawLongBits(d) == Double.doubleToRawLongBits((double) target);
        }
        if (lit instanceof Float16 f16) {
            return f16.floatValue() == (float) target;
        }
        if (lit instanceof BFloat16 bf16) {
            return bf16.floatValue() == (float) target;
        }
        return false;
    }

    static boolean isIntegralZeroScalar(EGraphView g, int classId) {
        ENode c = g.constantOf(classId);
        if (c == null || c.literal() == null) {
            return false;
        }
        Object lit = c.literal();
        return (lit instanceof Integer i && i == 0) || (lit instanceof Long l && l == 0L);
    }

    static boolean isNegZeroFloatScalar(EGraphView g, int classId) {
        ENode c = g.constantOf(classId);
        if (c == null || c.literal() == null) {
            return false;
        }
        Object lit = c.literal();
        if (lit instanceof Float f) {
            return Float.floatToRawIntBits(f) == Float.floatToRawIntBits(-0.0f);
        }
        if (lit instanceof Double d) {
            return Double.doubleToRawLongBits(d) == Double.doubleToRawLongBits(-0.0d);
        }
        if (lit instanceof Float16 f16) {
            return f16.rawBits() == (short) 0x8000;
        }
        if (lit instanceof BFloat16 bf16) {
            return bf16.rawBits() == (short) 0x8000;
        }
        return false;
    }

    static boolean isIdentityPerm(List<Integer> perm) {
        if (perm == null) {
            return false;
        }
        for (int i = 0; i < perm.size(); i++) {
            if (perm.get(i) != i) {
                return false;
            }
        }
        return true;
    }

    static boolean isStaticPositiveShape(List<Integer> dims) {
        if (dims == null || dims.isEmpty()) {
            return false;
        }
        for (int d : dims) {
            if (d <= 0) {
                return false;
            }
        }
        return true;
    }

    static long staticProduct(List<Integer> dims) {
        if (dims == null || dims.isEmpty()) {
            return -1L;
        }
        long prod = 1L;
        for (int d : dims) {
            if (d < 0) {
                return -1L;
            }
            prod = Math.multiplyExact(prod, d);
        }
        return prod;
    }

    static long staticElementCount(TensorInfo info, long cap) {
        if (info == null || info.dims() == null || info.dims().isEmpty()) {
            return -1L;
        }
        long total = 1L;
        for (int d : info.dims()) {
            if (d <= 0) {
                return -1L;
            }
            total *= d;
            if (total > cap) {
                return cap;
            }
        }
        return total;
    }

    static int normalizeAxis(int ax, int rank) {
        if (rank <= 0) {
            return -1;
        }
        int norm = ax < 0 ? ax + rank : ax;
        return (norm >= 0 && norm < rank) ? norm : -1;
    }

    static List<Integer> swapPerm(int rank, int a0, int a1) {
        List<Integer> p = new ArrayList<>(rank);
        for (int i = 0; i < rank; i++) {
            p.add(i);
        }
        p.set(a0, a1);
        p.set(a1, a0);
        return p;
    }

    static List<Integer> composePerm(List<Integer> p1, List<Integer> p2) {
        if (p1 == null || p2 == null || p1.size() != p2.size()) {
            return null;
        }
        int rank = p2.size();
        List<Integer> composed = new ArrayList<>(rank);
        for (int k = 0; k < rank; k++) {
            int idx = p2.get(k);
            if (idx < 0) {
                idx += rank;
            }
            if (idx < 0 || idx >= rank) {
                return null;
            }
            int mapped = p1.get(idx);
            if (mapped < 0) {
                mapped += rank;
            }
            if (mapped < 0 || mapped >= rank) {
                return null;
            }
            composed.add(mapped);
        }
        return composed;
    }

    static boolean isSingleSwapPerm(List<Integer> perm, int[] swapOut) {
        int diffCount = 0;
        int d0 = -1;
        int d1 = -1;
        for (int i = 0; i < perm.size(); i++) {
            int v = perm.get(i);
            if (v != i) {
                if (diffCount == 0) {
                    d0 = i;
                } else if (diffCount == 1) {
                    d1 = i;
                } else {
                    return false;
                }
                diffCount++;
            }
        }
        if (diffCount == 2 && perm.get(d0) == d1 && perm.get(d1) == d0) {
            swapOut[0] = d0;
            swapOut[1] = d1;
            return true;
        }
        return false;
    }

    static TensorInfo infoNoBroadcast(ENode node) {
        TensorInfo ti = infoOf(node);
        return (ti != null && !ti.hasCustomBroadcast()) ? ti : null;
    }

    static TensorInfo infoMatchingDtype(ENode node, String dtype, boolean forbidCustomBroadcast) {
        TensorInfo ti = infoOf(node);
        if (ti == null || !dtype.equals(ti.dtype())) {
            return null;
        }
        return (forbidCustomBroadcast && ti.hasCustomBroadcast()) ? null : ti;
    }

    static boolean hasSameAccumDtype(TensorInfo info) {
        return info.accumDtype() == null || info.accumDtype().equals(info.dtype());
    }

    static boolean isLastTwoTranspose(ENode node, int rank) {
        if (node.op() != ENode.Op.TENSOR_TRANSPOSE) {
            return false;
        }
        TensorInfo ti = infoOf(node);
        if (ti == null || ti.axes().size() != 2) {
            return false;
        }
        int a0 = normalizeAxis(ti.axes().get(0), rank);
        int a1 = normalizeAxis(ti.axes().get(1), rank);
        return Math.min(a0, a1) == rank - 2 && Math.max(a0, a1) == rank - 1;
    }

    static boolean hasSingleAxis(ENode node, int expectedAxis) {
        TensorInfo ti = infoOf(node);
        return ti != null && ti.axes().size() == 1 && ti.axes().get(0) == expectedAxis;
    }

    static TensorInfo infoWithKnownExtra(ENode node) {
        TensorInfo ti = infoOf(node);
        return (ti != null && ti.extra() != null && hasKnownShape(ti)) ? ti : null;
    }

    /** True iff {@code info} has a known concrete or non-dyn symbolic shape ({@code BIP087-D1}). */
    static boolean hasKnownShape(TensorInfo info) {
        return info != null && TensorSymbolicShape.hasKnownNonDynDims(info.effectiveSymDims());
    }

    /** True iff {@code a} and {@code b} have provably identical concrete or symbolic shapes. */
    static boolean sameShape(EGraphView g, TensorInfo a, TensorInfo b) {
        if (a == null || b == null) {
            return false;
        }
        if (isStaticPositiveShape(a.dims()) && isStaticPositiveShape(b.dims())) {
            return a.dims().equals(b.dims());
        }
        return TensorSymbolicShape.sameShape(
                a.effectiveSymDims(), b.effectiveSymDims(), g.dimConstraints());
    }

    /** True iff {@code a} and {@code b} have provably identical element counts. */
    static boolean sameElementCount(EGraphView g, TensorInfo a, TensorInfo b) {
        if (isStaticPositiveShape(a.dims()) && isStaticPositiveShape(b.dims())) {
            return staticProduct(a.dims()) == staticProduct(b.dims());
        }
        return TensorSymbolicShape.sameElementCount(
                a.effectiveSymDims(), b.effectiveSymDims(), g.dimConstraints());
    }

    static TensorInfo withSym(TensorInfo info, List<DimExpr> sym) {
        return (sym != null && TensorSymbolicShape.hasSymbolicAxis(sym))
                ? info.withSymDims(sym)
                : info;
    }

    static TensorInfo copySym(TensorInfo dst, TensorInfo src) {
        return (src != null && src.symDims() != null) ? dst.withSymDims(src.symDims()) : dst;
    }

    static TensorInfo copySym(TensorInfo dst, TensorInfo primary, TensorInfo fallback) {
        return copySym(dst, primary.symDims() != null ? primary : fallback);
    }

    static boolean isZeroFillValue(Object extra) {
        return (extra instanceof Integer i && i == 0)
                || (extra instanceof Long l && l == 0L)
                || (extra instanceof Float f && Float.floatToRawIntBits(f) == 0)
                || (extra instanceof Double d && Double.doubleToRawLongBits(d) == 0L);
    }

    static boolean isIntegralOneFillValue(Object extra) {
        return (extra instanceof Integer i && i == 1) || (extra instanceof Long l && l == 1L);
    }
}
