package org.babblelang.ir.egraph;

import java.util.List;
import org.babblelang.analysis.model.PrimitiveKind;

/**
 * Shared declarative bitwise and shift rewrite rules for {@code BIP051-I0} operators ({@code
 * BIP057-D1}, {@code BIP057-D3}).
 *
 * <p>Operates against {@link EGraphView} so both cyclic {@link EGraph} and acyclic {@link AeGraph}
 * share identical bitwise identities, involutions, constant-mask folding, and shift-masking
 * semantics ({@code & 31} for {@code int}, {@code & 63} for {@code long}).
 */
public final class BitwiseRules {
    private BitwiseRules() {}

    private static final List<EGraphView.RewriteRule> RULES =
            List.of(
                    BitwiseRules::bitNotRules,
                    BitwiseRules::bitAndRules,
                    BitwiseRules::bitOrRules,
                    BitwiseRules::bitXorRules,
                    BitwiseRules::shiftRules);

    public static List<EGraphView.RewriteRule> rules() {
        return RULES;
    }

    private static ENode integralConst(PrimitiveKind kind, long value) {
        Object boxed =
                kind == PrimitiveKind.LONG
                        ? (Object) Long.valueOf(value)
                        : Integer.valueOf((int) value);
        return ENode.constVal(boxed, kind);
    }

    private static Long integralValue(EGraphView g, int classId) {
        ENode c = g.constantOf(classId);
        return c != null ? c.asIntegralLong() : null;
    }

    private static Boolean boolValue(EGraphView g, int classId) {
        ENode c = g.constantOf(classId);
        return c != null ? c.asBool() : null;
    }

    private static boolean isBitNotOf(
            EGraphView g, int classId, int targetClassId, PrimitiveKind k) {
        int t = g.find(targetClassId);
        for (ENode node : g.nodesIn(classId)) {
            if (node.op() == ENode.Op.BIT_NOT && node.kind() == k && g.find(node.child(0)) == t) {
                return true;
            }
        }
        return false;
    }

    private static void bitNotRules(EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (n.op() != ENode.Op.BIT_NOT || !n.isIntegral()) {
            return;
        }
        for (ENode inner : g.nodesIn(n.child(0))) {
            if (inner.op() == ENode.Op.BIT_NOT && inner.kind() == n.kind()) {
                out.union(id, inner.child(0));
            }
        }
    }

    private static void bitAndRules(EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (n.op() != ENode.Op.BIT_AND) {
            return;
        }
        int a = n.child(0);
        int b = n.child(1);
        if (n.kind() == PrimitiveKind.BOOL) {
            boolAndOrRules(g, id, a, b, true, out);
            return;
        }
        if (!n.isIntegral()) {
            return;
        }
        Long va = integralValue(g, a);
        Long vb = integralValue(g, b);
        if (vb != null) {
            if (vb == -1L) {
                out.union(id, a);
                return;
            }
            if (vb == 0L && g.isDroppable(a)) {
                out.addAndUnion(id, integralConst(n.kind(), 0L));
                return;
            }
        }
        if (va != null) {
            if (va == -1L) {
                out.union(id, b);
                return;
            }
            if (va == 0L && g.isDroppable(b)) {
                out.addAndUnion(id, integralConst(n.kind(), 0L));
                return;
            }
        }
        if (g.find(a) == g.find(b) && g.isDroppable(a)) {
            out.union(id, a);
            return;
        }
        if ((isBitNotOf(g, b, a, n.kind()) || isBitNotOf(g, a, b, n.kind()))
                && g.isDroppable(a)
                && g.isDroppable(b)) {
            out.addAndUnion(id, integralConst(n.kind(), 0L));
            return;
        }
        if (vb != null) {
            foldBitwiseConstChain(g, id, n, a, vb, out);
        } else {
            foldTwoSidedBitwiseConst(g, id, n, a, b, out);
        }
        emitCommutativeAndAssociative(g, id, n, a, b, out);
    }

    private static void bitOrRules(EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (n.op() != ENode.Op.BIT_OR) {
            return;
        }
        int a = n.child(0);
        int b = n.child(1);
        if (n.kind() == PrimitiveKind.BOOL) {
            boolAndOrRules(g, id, a, b, false, out);
            return;
        }
        if (!n.isIntegral()) {
            return;
        }
        Long va = integralValue(g, a);
        Long vb = integralValue(g, b);
        if (vb != null) {
            if (vb == 0L) {
                out.union(id, a);
                return;
            }
            if (vb == -1L && g.isDroppable(a)) {
                out.addAndUnion(id, integralConst(n.kind(), -1L));
                return;
            }
        }
        if (va != null) {
            if (va == 0L) {
                out.union(id, b);
                return;
            }
            if (va == -1L && g.isDroppable(b)) {
                out.addAndUnion(id, integralConst(n.kind(), -1L));
                return;
            }
        }
        if (g.find(a) == g.find(b) && g.isDroppable(a)) {
            out.union(id, a);
            return;
        }
        if ((isBitNotOf(g, b, a, n.kind()) || isBitNotOf(g, a, b, n.kind()))
                && g.isDroppable(a)
                && g.isDroppable(b)) {
            out.addAndUnion(id, integralConst(n.kind(), -1L));
            return;
        }
        if (vb != null) {
            foldBitwiseConstChain(g, id, n, a, vb, out);
        } else {
            foldTwoSidedBitwiseConst(g, id, n, a, b, out);
        }
        emitCommutativeAndAssociative(g, id, n, a, b, out);
    }

    private static void bitXorRules(EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (n.op() != ENode.Op.BIT_XOR) {
            return;
        }
        int a = n.child(0);
        int b = n.child(1);
        if (n.kind() == PrimitiveKind.BOOL) {
            boolXorRules(g, id, a, b, out);
            return;
        }
        if (!n.isIntegral()) {
            return;
        }
        Long va = integralValue(g, a);
        Long vb = integralValue(g, b);
        if (vb != null) {
            if (vb == 0L) {
                out.union(id, a);
                return;
            }
            if (vb == -1L) {
                out.addAndUnion(id, ENode.unary(ENode.Op.BIT_NOT, n.kind(), a));
                return;
            }
        }
        if (va != null) {
            if (va == 0L) {
                out.union(id, b);
                return;
            }
            if (va == -1L) {
                out.addAndUnion(id, ENode.unary(ENode.Op.BIT_NOT, n.kind(), b));
                return;
            }
        }
        if (g.find(a) == g.find(b) && g.isDroppable(a)) {
            out.addAndUnion(id, integralConst(n.kind(), 0L));
            return;
        }
        if ((isBitNotOf(g, b, a, n.kind()) || isBitNotOf(g, a, b, n.kind()))
                && g.isDroppable(a)
                && g.isDroppable(b)) {
            out.addAndUnion(id, integralConst(n.kind(), -1L));
            return;
        }
        // Self-inverse cancellation: (x ^ y) ^ y -> x and (x ^ y) ^ x -> y
        if (tryCancelXor(g, id, n.kind(), a, b, out) || tryCancelXor(g, id, n.kind(), b, a, out)) {
            return;
        }
        if (vb != null) {
            foldBitwiseConstChain(g, id, n, a, vb, out);
        } else {
            foldTwoSidedBitwiseConst(g, id, n, a, b, out);
        }
        emitCommutativeAndAssociative(g, id, n, a, b, out);
    }

    private static boolean tryCancelXor(
            EGraphView g,
            int id,
            PrimitiveKind kind,
            int xorSide,
            int otherSide,
            EGraphView.MatchRecorder out) {
        if (!g.isDroppable(otherSide)) {
            return false;
        }
        int fOther = g.find(otherSide);
        for (ENode inner : g.nodesIn(xorSide)) {
            if (inner.op() == ENode.Op.BIT_XOR && inner.kind() == kind) {
                if (g.find(inner.child(1)) == fOther) {
                    out.union(id, inner.child(0));
                    return true;
                }
                if (g.find(inner.child(0)) == fOther) {
                    out.union(id, inner.child(1));
                    return true;
                }
            }
        }
        return false;
    }

    private static void foldBitwiseConstChain(
            EGraphView g,
            int id,
            ENode n,
            int innerClass,
            long outerConst,
            EGraphView.MatchRecorder out) {
        for (ENode left : g.nodesIn(innerClass)) {
            if (left.op() == n.op() && left.kind() == n.kind()) {
                Long c1 = integralValue(g, left.child(1));
                if (c1 != null) {
                    long merged =
                            switch (n.op()) {
                                case BIT_AND -> c1 & outerConst;
                                case BIT_OR -> c1 | outerConst;
                                case BIT_XOR -> c1 ^ outerConst;
                                default -> throw new IllegalStateException();
                            };
                    int cId = g.addHelper(integralConst(n.kind(), merged));
                    out.addAndUnion(id, ENode.binary(n.op(), n.kind(), left.child(0), cId));
                }
            }
        }
    }

    private static void foldTwoSidedBitwiseConst(
            EGraphView g, int id, ENode n, int a, int b, EGraphView.MatchRecorder out) {
        for (ENode left : g.nodesIn(a)) {
            if (left.op() != n.op() || left.kind() != n.kind()) {
                continue;
            }
            Long c1 = integralValue(g, left.child(1));
            if (c1 == null) {
                continue;
            }
            for (ENode right : g.nodesIn(b)) {
                if (right.op() != n.op() || right.kind() != n.kind()) {
                    continue;
                }
                Long c2 = integralValue(g, right.child(1));
                if (c2 != null) {
                    long merged =
                            switch (n.op()) {
                                case BIT_AND -> c1 & c2;
                                case BIT_OR -> c1 | c2;
                                case BIT_XOR -> c1 ^ c2;
                                default -> throw new IllegalStateException();
                            };
                    int xy =
                            g.addHelper(
                                    ENode.binary(n.op(), n.kind(), left.child(0), right.child(0)));
                    int cId = g.addHelper(integralConst(n.kind(), merged));
                    out.addAndUnion(id, ENode.binary(n.op(), n.kind(), xy, cId));
                }
            }
        }
    }

    private static void emitCommutativeAndAssociative(
            EGraphView g, int id, ENode n, int a, int b, EGraphView.MatchRecorder out) {
        if (!g.canonicalizesCommutative() && g.find(a) != g.find(b)) {
            out.addAndUnion(id, ENode.binary(n.op(), n.kind(), b, a));
        }
        if (!g.allowAssociativeExpansion()) {
            return;
        }
        for (ENode left : g.nodesIn(a)) {
            if (left.op() == n.op() && left.kind() == n.kind()) {
                int yz = g.addHelper(ENode.binary(n.op(), n.kind(), left.child(1), b));
                out.addAndUnion(id, ENode.binary(n.op(), n.kind(), left.child(0), yz));
            }
        }
        for (ENode right : g.nodesIn(b)) {
            if (right.op() == n.op() && right.kind() == n.kind()) {
                int xy = g.addHelper(ENode.binary(n.op(), n.kind(), a, right.child(0)));
                out.addAndUnion(id, ENode.binary(n.op(), n.kind(), xy, right.child(1)));
            }
        }
    }

    private static void boolAndOrRules(
            EGraphView g, int id, int a, int b, boolean isAnd, EGraphView.MatchRecorder out) {
        Boolean va = boolValue(g, a);
        Boolean vb = boolValue(g, b);
        if (vb != null) {
            if (vb == isAnd) {
                out.union(id, a);
                return;
            }
            if (g.isDroppable(a)) {
                out.addAndUnion(id, ENode.constVal(!isAnd, PrimitiveKind.BOOL));
                return;
            }
        }
        if (va != null) {
            if (va == isAnd) {
                out.union(id, b);
                return;
            }
            if (g.isDroppable(b)) {
                out.addAndUnion(id, ENode.constVal(!isAnd, PrimitiveKind.BOOL));
                return;
            }
        }
        if (g.find(a) == g.find(b) && g.isDroppable(a)) {
            out.union(id, a);
        }
    }

    private static void boolXorRules(
            EGraphView g, int id, int a, int b, EGraphView.MatchRecorder out) {
        Boolean va = boolValue(g, a);
        Boolean vb = boolValue(g, b);
        if (vb != null) {
            if (!vb) {
                out.union(id, a);
            } else {
                out.addAndUnion(id, ENode.unary(ENode.Op.NOT, PrimitiveKind.BOOL, a));
            }
            return;
        }
        if (va != null) {
            if (!va) {
                out.union(id, b);
            } else {
                out.addAndUnion(id, ENode.unary(ENode.Op.NOT, PrimitiveKind.BOOL, b));
            }
            return;
        }
        if (g.find(a) == g.find(b) && g.isDroppable(a)) {
            out.addAndUnion(id, ENode.constVal(false, PrimitiveKind.BOOL));
            return;
        }
        tryCancelXor(g, id, PrimitiveKind.BOOL, a, b, out);
        tryCancelXor(g, id, PrimitiveKind.BOOL, b, a, out);
    }

    private static void shiftRules(EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        ENode.Op op = n.op();
        if ((op != ENode.Op.SHL && op != ENode.Op.SHR && op != ENode.Op.USHR) || !n.isIntegral()) {
            return;
        }
        int a = n.child(0);
        int b = n.child(1);
        long mask = n.kind() == PrimitiveKind.LONG ? 63L : 31L;
        Long vb = integralValue(g, b);
        if (vb != null && (vb & mask) == 0L) {
            out.union(id, a);
            return;
        }
        Long va = integralValue(g, a);
        if (va != null && g.isDroppable(b)) {
            if (va == 0L) {
                out.addAndUnion(id, integralConst(n.kind(), 0L));
            } else if (op == ENode.Op.SHR && va == -1L) {
                out.addAndUnion(id, integralConst(n.kind(), -1L));
            }
        }
    }
}
