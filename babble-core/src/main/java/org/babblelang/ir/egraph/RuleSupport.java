package org.babblelang.ir.egraph;

import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.PrimitiveKind;

/**
 * Shared package-private query and emission primitives for {@link AlgebraicRules}, {@link
 * BitwiseRules}, {@link ConversionRules}, and {@link VerifierRules}.
 */
final class RuleSupport {
    private RuleSupport() {}

    static long wrapIntegral(PrimitiveKind kind, long value) {
        return kind == PrimitiveKind.LONG ? value : (int) value;
    }

    static ENode integralConst(PrimitiveKind kind, long value) {
        Object boxed =
                kind == PrimitiveKind.LONG
                        ? (Object) Long.valueOf(value)
                        : Integer.valueOf((int) value);
        return ENode.constVal(boxed, kind);
    }

    static Long integralValue(EGraphView g, int classId) {
        ENode c = g.constantOf(classId);
        return c != null ? c.asIntegralLong() : null;
    }

    static boolean hasIntegralValue(EGraphView g, int classId, long expected) {
        Long v = integralValue(g, classId);
        return v != null && v == expected;
    }

    static Boolean boolValue(EGraphView g, int classId) {
        ENode c = g.constantOf(classId);
        return c != null ? c.asBool() : null;
    }

    static boolean isNonZeroIntegral(EGraphView g, int classId) {
        Long v = integralValue(g, classId);
        if (v != null && v != 0L) {
            return true;
        }
        IntBounds b = g.boundsOf(classId);
        return b != null && b.isNonZero();
    }

    static boolean hasKind(EGraphView g, int classId, PrimitiveKind expected) {
        for (ENode node : g.nodesIn(classId)) {
            if (node.kind() == expected) {
                return true;
            }
        }
        return false;
    }

    static PrimitiveKind inferClassKind(EGraphView g, int classId) {
        PrimitiveKind found = null;
        for (ENode node : g.nodesIn(classId)) {
            if (found == null) {
                found = node.kind();
            } else if (found != node.kind()) {
                return null;
            }
        }
        return found;
    }

    static boolean isComparisonOp(ENode.Op op) {
        return op == ENode.Op.LT
                || op == ENode.Op.LTE
                || op == ENode.Op.GT
                || op == ENode.Op.GTE
                || op == ENode.Op.EQ
                || op == ENode.Op.NEQ;
    }

    static ENode.Op negateComparison(ENode.Op op) {
        return switch (op) {
            case LT -> ENode.Op.GTE;
            case LTE -> ENode.Op.GT;
            case GT -> ENode.Op.LTE;
            case GTE -> ENode.Op.LT;
            case EQ -> ENode.Op.NEQ;
            case NEQ -> ENode.Op.EQ;
            default -> throw new IllegalStateException();
        };
    }

    static void emitCommutativeAndAssociative(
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
}
