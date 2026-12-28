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
        Long va = RuleSupport.integralValue(g, a);
        Long vb = RuleSupport.integralValue(g, b);
        Long vc = vb != null ? vb : va;
        int other = vb != null ? a : b;
        if (vc != null) {
            if (vc == -1L) {
                out.union(id, other);
                return;
            }
            if (vc == 0L && (g.isDroppable(other) || g.allowsEffectRetainingRewrite())) {
                out.addAndUnion(id, RuleSupport.integralConst(n.kind(), 0L));
                return;
            }
        }
        if (g.find(a) == g.find(b) && (g.isDroppable(a) || g.allowsEffectRetainingRewrite())) {
            out.union(id, a);
            return;
        }
        if ((isBitNotOf(g, b, a, n.kind()) || isBitNotOf(g, a, b, n.kind()))
                && ((g.isDroppable(a) && g.isDroppable(b)) || g.allowsEffectRetainingRewrite())) {
            out.addAndUnion(id, RuleSupport.integralConst(n.kind(), 0L));
            return;
        }
        if (vc != null) {
            foldBitwiseConstChain(g, id, n, other, vc, out);
        } else {
            foldTwoSidedBitwiseConst(g, id, n, a, b, out);
        }
        RuleSupport.emitCommutativeAndAssociative(g, id, n, a, b, out);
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
        Long va = RuleSupport.integralValue(g, a);
        Long vb = RuleSupport.integralValue(g, b);
        Long vc = vb != null ? vb : va;
        int other = vb != null ? a : b;
        if (vc != null) {
            if (vc == 0L) {
                out.union(id, other);
                return;
            }
            if (vc == -1L && (g.isDroppable(other) || g.allowsEffectRetainingRewrite())) {
                out.addAndUnion(id, RuleSupport.integralConst(n.kind(), -1L));
                return;
            }
        }
        if (g.find(a) == g.find(b) && (g.isDroppable(a) || g.allowsEffectRetainingRewrite())) {
            out.union(id, a);
            return;
        }
        if ((isBitNotOf(g, b, a, n.kind()) || isBitNotOf(g, a, b, n.kind()))
                && ((g.isDroppable(a) && g.isDroppable(b)) || g.allowsEffectRetainingRewrite())) {
            out.addAndUnion(id, RuleSupport.integralConst(n.kind(), -1L));
            return;
        }
        if (vc != null) {
            foldBitwiseConstChain(g, id, n, other, vc, out);
        } else {
            foldTwoSidedBitwiseConst(g, id, n, a, b, out);
        }
        RuleSupport.emitCommutativeAndAssociative(g, id, n, a, b, out);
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
        Long va = RuleSupport.integralValue(g, a);
        Long vb = RuleSupport.integralValue(g, b);
        Long vc = vb != null ? vb : va;
        int other = vb != null ? a : b;
        if (vc != null) {
            if (vc == 0L) {
                out.union(id, other);
                return;
            }
            if (vc == -1L) {
                out.addAndUnion(id, ENode.unary(ENode.Op.BIT_NOT, n.kind(), other));
                return;
            }
        }
        if (g.find(a) == g.find(b) && (g.isDroppable(a) || g.allowsEffectRetainingRewrite())) {
            out.addAndUnion(id, RuleSupport.integralConst(n.kind(), 0L));
            return;
        }
        if ((isBitNotOf(g, b, a, n.kind()) || isBitNotOf(g, a, b, n.kind()))
                && ((g.isDroppable(a) && g.isDroppable(b)) || g.allowsEffectRetainingRewrite())) {
            out.addAndUnion(id, RuleSupport.integralConst(n.kind(), -1L));
            return;
        }
        // Self-inverse cancellation: (x ^ y) ^ y -> x and (x ^ y) ^ x -> y
        if (tryCancelXor(g, id, n.kind(), a, b, out) || tryCancelXor(g, id, n.kind(), b, a, out)) {
            return;
        }
        if (vc != null) {
            foldBitwiseConstChain(g, id, n, other, vc, out);
        } else {
            foldTwoSidedBitwiseConst(g, id, n, a, b, out);
        }
        RuleSupport.emitCommutativeAndAssociative(g, id, n, a, b, out);
    }

    private static boolean tryCancelXor(
            EGraphView g,
            int id,
            PrimitiveKind kind,
            int xorSide,
            int otherSide,
            EGraphView.MatchRecorder out) {
        if (!g.isDroppable(otherSide) && !g.allowsEffectRetainingRewrite()) {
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

    private static long combineBitwiseConst(ENode.Op op, long c1, long c2) {
        return switch (op) {
            case BIT_AND -> c1 & c2;
            case BIT_OR -> c1 | c2;
            case BIT_XOR -> c1 ^ c2;
            default -> throw new IllegalStateException();
        };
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
                Long c1 = RuleSupport.integralValue(g, left.child(1));
                int x = left.child(0);
                if (c1 == null) {
                    c1 = RuleSupport.integralValue(g, left.child(0));
                    x = left.child(1);
                }
                if (c1 != null) {
                    long merged = combineBitwiseConst(n.op(), c1, outerConst);
                    int cId = g.addHelper(RuleSupport.integralConst(n.kind(), merged));
                    out.addAndUnion(id, ENode.binary(n.op(), n.kind(), x, cId));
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
            Long c1 = RuleSupport.integralValue(g, left.child(1));
            int x = left.child(0);
            if (c1 == null) {
                c1 = RuleSupport.integralValue(g, left.child(0));
                x = left.child(1);
            }
            if (c1 == null) {
                continue;
            }
            for (ENode right : g.nodesIn(b)) {
                if (right.op() != n.op() || right.kind() != n.kind()) {
                    continue;
                }
                Long c2 = RuleSupport.integralValue(g, right.child(1));
                int y = right.child(0);
                if (c2 == null) {
                    c2 = RuleSupport.integralValue(g, right.child(0));
                    y = right.child(1);
                }
                if (c2 != null) {
                    long merged = combineBitwiseConst(n.op(), c1, c2);
                    int xy = g.addHelper(ENode.binary(n.op(), n.kind(), x, y));
                    int cId = g.addHelper(RuleSupport.integralConst(n.kind(), merged));
                    out.addAndUnion(id, ENode.binary(n.op(), n.kind(), xy, cId));
                }
            }
        }
    }

    private static void boolAndOrRules(
            EGraphView g, int id, int a, int b, boolean isAnd, EGraphView.MatchRecorder out) {
        Boolean va = RuleSupport.boolValue(g, a);
        Boolean vb = RuleSupport.boolValue(g, b);
        Boolean vc = vb != null ? vb : va;
        int other = vb != null ? a : b;
        if (vc != null) {
            if (vc == isAnd) {
                out.union(id, other);
                return;
            }
            if (g.isDroppable(other) || g.allowsEffectRetainingRewrite()) {
                out.addAndUnion(id, ENode.constVal(!isAnd, PrimitiveKind.BOOL));
                return;
            }
        }
        if (g.find(a) == g.find(b) && (g.isDroppable(a) || g.allowsEffectRetainingRewrite())) {
            out.union(id, a);
        }
    }

    private static void boolXorRules(
            EGraphView g, int id, int a, int b, EGraphView.MatchRecorder out) {
        Boolean va = RuleSupport.boolValue(g, a);
        Boolean vb = RuleSupport.boolValue(g, b);
        Boolean vc = vb != null ? vb : va;
        int other = vb != null ? a : b;
        if (vc != null) {
            if (!vc) {
                out.union(id, other);
            } else {
                out.addAndUnion(id, ENode.unary(ENode.Op.NOT, PrimitiveKind.BOOL, other));
            }
            return;
        }
        if (g.find(a) == g.find(b) && (g.isDroppable(a) || g.allowsEffectRetainingRewrite())) {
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
        Long vb = RuleSupport.integralValue(g, b);
        if (vb != null && (vb & mask) == 0L) {
            out.union(id, a);
            return;
        }
        Long va = RuleSupport.integralValue(g, a);
        if (va != null && (g.isDroppable(b) || g.allowsEffectRetainingRewrite())) {
            if (va == 0L) {
                out.addAndUnion(id, RuleSupport.integralConst(n.kind(), 0L));
            } else if (op == ENode.Op.SHR && va == -1L) {
                out.addAndUnion(id, RuleSupport.integralConst(n.kind(), -1L));
            }
        }
    }
}
