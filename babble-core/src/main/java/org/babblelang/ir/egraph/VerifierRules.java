package org.babblelang.ir.egraph;

import java.util.List;
import org.babblelang.analysis.model.PrimitiveKind;

/**
 * Extended equivalence-saturation rewrite rules used strictly by {@code AlgebraicVerifier} and
 * {@code BabbleEquivChecker} ({@code BIP027-I6}), separated from optimizer rules ({@link
 * AlgebraicRules}).
 */
final class VerifierRules {
    static final String SYM_THROW = "$throw";

    private static final int MAX_TOTAL_DEPTH = 4;

    private VerifierRules() {}

    static final List<EGraphView.RewriteRule> EXTRA_RULES =
            List.of(
                    VerifierRules::floatingCommutativityRules,
                    VerifierRules::integralDistributivityAndNegRules,
                    VerifierRules::integralDivisionIdentityRule,
                    VerifierRules::booleanLogicAndEqRules,
                    VerifierRules::iteAndOrderRules,
                    VerifierRules::callInvolutionRule);

    /** See {@link AlgebraicRules#exceptionPreservingVerifierRules}. */
    static final List<EGraphView.RewriteRule> EXCEPTION_PRESERVING_RULES =
            List.of(
                    VerifierRules::eagerCommutativityAndAssociativity,
                    VerifierRules::floatingCommutativity,
                    VerifierRules::integralDistributivityAndNegRules,
                    VerifierRules::comparisonFlips,
                    VerifierRules::totalLogicCommutativity,
                    VerifierRules::throwingGuards,
                    AlgebraicRules::stringAssociativity,
                    AlgebraicRules::callCommutativityAndAssociativity);

    /** The operators that evaluate both operands and are commutative and associative. */
    private static void eagerCommutativityAndAssociativity(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        boolean eligible =
                switch (n.op()) {
                    case ADD, MUL -> n.isIntegral();
                    case BIT_AND, BIT_OR, BIT_XOR ->
                            n.isIntegral() || n.kind() == PrimitiveKind.BOOL;
                    default -> false;
                };
        if (eligible) {
            RuleSupport.emitCommutativeAndAssociative(g, id, n, n.child(0), n.child(1), out);
        }
    }

    /**
     * Verifier-only division identity: {@code b * (a // b) + (a mod b) == a} for non-zero {@code
     * b}.
     */
    private static void integralDivisionIdentityRule(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (n.op() != ENode.Op.ADD || !n.isIntegral()) {
            return;
        }
        int lhs = n.child(0);
        int rhs = n.child(1);
        for (ENode modNode : g.nodesIn(rhs)) {
            if (modNode.op() != ENode.Op.MOD || modNode.kind() != n.kind()) {
                continue;
            }
            int a = g.find(modNode.child(0));
            int b = g.find(modNode.child(1));
            if (!RuleSupport.isNonZeroIntegral(g, b)) {
                continue;
            }
            for (ENode mulNode : g.nodesIn(lhs)) {
                if (mulNode.op() != ENode.Op.MUL || mulNode.kind() != n.kind()) {
                    continue;
                }
                int m0 = g.find(mulNode.child(0));
                int m1 = g.find(mulNode.child(1));
                int divClass = m0 == b ? m1 : (m1 == b ? m0 : -1);
                if (divClass < 0) {
                    continue;
                }
                for (ENode divNode : g.nodesIn(divClass)) {
                    if (divNode.op() == ENode.Op.FLOOR_DIV
                            && divNode.kind() == n.kind()
                            && g.find(divNode.child(0)) == a
                            && g.find(divNode.child(1)) == b) {
                        out.union(id, a);
                        return;
                    }
                }
            }
        }
    }

    private static void floatingCommutativity(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if ((n.op() == ENode.Op.ADD || n.op() == ENode.Op.MUL)
                && n.isFloating()
                && !g.canonicalizesCommutative()
                && g.find(n.child(0)) != g.find(n.child(1))) {
            out.addAndUnion(id, ENode.binary(n.op(), n.kind(), n.child(1), n.child(0)));
        }
    }

    private static void floatingCommutativityRules(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (!n.isFloating()) {
            return;
        }
        floatingCommutativity(g, id, n, out);
        if (n.op() == ENode.Op.NEG) {
            for (ENode inner : g.nodesIn(n.child(0))) {
                if (inner.op() == ENode.Op.NEG && inner.kind() == n.kind()) {
                    out.union(id, inner.child(0));
                }
            }
        }
        if (n.op() == ENode.Op.MUL) {
            int a = n.child(0);
            int b = n.child(1);
            for (ENode left : g.nodesIn(a)) {
                if (left.op() == ENode.Op.NEG && left.kind() == n.kind()) {
                    for (ENode right : g.nodesIn(b)) {
                        if (right.op() == ENode.Op.NEG && right.kind() == n.kind()) {
                            out.addAndUnion(
                                    id,
                                    ENode.binary(
                                            ENode.Op.MUL, n.kind(), left.child(0), right.child(0)));
                        }
                    }
                    int negB = g.addHelper(ENode.unary(ENode.Op.NEG, n.kind(), b));
                    out.addAndUnion(id, ENode.binary(ENode.Op.MUL, n.kind(), left.child(0), negB));
                }
            }
        }
    }

    private static void integralDistributivityAndNegRules(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (!n.isIntegral()) {
            return;
        }
        if (n.op() == ENode.Op.SUB) {
            int negB = g.addHelper(ENode.unary(ENode.Op.NEG, n.kind(), n.child(1)));
            out.addAndUnion(id, ENode.binary(ENode.Op.ADD, n.kind(), n.child(0), negB));
            int bSubA = g.addHelper(ENode.binary(ENode.Op.SUB, n.kind(), n.child(1), n.child(0)));
            out.addAndUnion(id, ENode.unary(ENode.Op.NEG, n.kind(), bSubA));
        }
        if (n.op() == ENode.Op.NEG) {
            for (ENode inner : g.nodesIn(n.child(0))) {
                if (inner.op() == ENode.Op.ADD && inner.kind() == n.kind()) {
                    int na = g.addHelper(ENode.unary(ENode.Op.NEG, n.kind(), inner.child(0)));
                    int nb = g.addHelper(ENode.unary(ENode.Op.NEG, n.kind(), inner.child(1)));
                    out.addAndUnion(id, ENode.binary(ENode.Op.ADD, n.kind(), na, nb));
                } else if (inner.op() == ENode.Op.MUL && inner.kind() == n.kind()) {
                    int na = g.addHelper(ENode.unary(ENode.Op.NEG, n.kind(), inner.child(0)));
                    out.addAndUnion(id, ENode.binary(ENode.Op.MUL, n.kind(), na, inner.child(1)));
                }
            }
        }
        if (n.op() == ENode.Op.MUL) {
            int a = n.child(0);
            int b = n.child(1);
            for (ENode right : g.nodesIn(b)) {
                if (right.op() == ENode.Op.ADD && right.kind() == n.kind()) {
                    int ab = g.addHelper(ENode.binary(ENode.Op.MUL, n.kind(), a, right.child(0)));
                    int ac = g.addHelper(ENode.binary(ENode.Op.MUL, n.kind(), a, right.child(1)));
                    out.addAndUnion(id, ENode.binary(ENode.Op.ADD, n.kind(), ab, ac));
                }
            }
            for (ENode left : g.nodesIn(a)) {
                if (left.op() == ENode.Op.NEG && left.kind() == n.kind()) {
                    for (ENode right : g.nodesIn(b)) {
                        if (right.op() == ENode.Op.NEG && right.kind() == n.kind()) {
                            out.addAndUnion(
                                    id,
                                    ENode.binary(
                                            ENode.Op.MUL, n.kind(), left.child(0), right.child(0)));
                        }
                    }
                    int innerMul =
                            g.addHelper(ENode.binary(ENode.Op.MUL, n.kind(), left.child(0), b));
                    out.addAndUnion(id, ENode.unary(ENode.Op.NEG, n.kind(), innerMul));
                }
            }
        }
    }

    private static void booleanLogicAndEqRules(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (n.op() == ENode.Op.AND || n.op() == ENode.Op.OR) {
            int a = n.child(0);
            int b = n.child(1);
            boolean isAnd = n.op() == ENode.Op.AND;
            Boolean av = RuleSupport.boolValue(g, a);
            if (av != null) {
                if (av == isAnd) {
                    out.union(id, b);
                } else {
                    out.addAndUnion(id, ENode.constVal(!isAnd, PrimitiveKind.BOOL));
                }
            }
            Boolean bv = RuleSupport.boolValue(g, b);
            if (bv != null) {
                if (bv == isAnd) {
                    out.union(id, a);
                } else {
                    out.addAndUnion(id, ENode.constVal(!isAnd, PrimitiveKind.BOOL));
                }
            }
            if (g.find(a) == g.find(b)) {
                out.union(id, a);
            } else {
                out.addAndUnion(id, ENode.binary(n.op(), PrimitiveKind.BOOL, b, a));
            }
            for (ENode left : g.nodesIn(a)) {
                if (left.op() == n.op()) {
                    int yz =
                            g.addHelper(ENode.binary(n.op(), PrimitiveKind.BOOL, left.child(1), b));
                    out.addAndUnion(
                            id, ENode.binary(n.op(), PrimitiveKind.BOOL, left.child(0), yz));
                }
            }
            for (ENode right : g.nodesIn(b)) {
                if (right.op() == n.op()) {
                    int xy =
                            g.addHelper(
                                    ENode.binary(n.op(), PrimitiveKind.BOOL, a, right.child(0)));
                    out.addAndUnion(
                            id, ENode.binary(n.op(), PrimitiveKind.BOOL, xy, right.child(1)));
                }
            }
        }
        if (n.op() == ENode.Op.NOT && n.kind() == PrimitiveKind.BOOL) {
            for (ENode inner : g.nodesIn(n.child(0))) {
                if (inner.op() == ENode.Op.AND || inner.op() == ENode.Op.OR) {
                    ENode.Op dual = inner.op() == ENode.Op.AND ? ENode.Op.OR : ENode.Op.AND;
                    int na =
                            g.addHelper(
                                    ENode.unary(ENode.Op.NOT, PrimitiveKind.BOOL, inner.child(0)));
                    int nb =
                            g.addHelper(
                                    ENode.unary(ENode.Op.NOT, PrimitiveKind.BOOL, inner.child(1)));
                    out.addAndUnion(id, ENode.binary(dual, PrimitiveKind.BOOL, na, nb));
                }
            }
        }
        if ((n.op() == ENode.Op.EQ || n.op() == ENode.Op.NEQ)
                && !g.canonicalizesCommutative()
                && g.find(n.child(0)) != g.find(n.child(1))) {
            out.addAndUnion(id, ENode.binary(n.op(), PrimitiveKind.BOOL, n.child(1), n.child(0)));
        }
        orderFlips(id, n, out);
    }

    /** {@code a == b <-> b == a} on primitives, and {@code a < b <-> b > a}. */
    private static void comparisonFlips(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if ((n.op() == ENode.Op.EQ || n.op() == ENode.Op.NEQ)
                && isPrimitiveClass(g, n.child(0))
                && isPrimitiveClass(g, n.child(1))
                && g.find(n.child(0)) != g.find(n.child(1))) {
            out.addAndUnion(id, ENode.binary(n.op(), PrimitiveKind.BOOL, n.child(1), n.child(0)));
        }
        orderFlips(id, n, out);
    }

    /** {@code a and b <-> b and a}: either operand may be skipped, so neither may throw. */
    private static void totalLogicCommutativity(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if ((n.op() == ENode.Op.AND || n.op() == ENode.Op.OR)
                && isTotal(g, n.child(0), MAX_TOTAL_DEPTH)
                && isTotal(g, n.child(1), MAX_TOTAL_DEPTH)) {
            out.addAndUnion(id, ENode.binary(n.op(), PrimitiveKind.BOOL, n.child(1), n.child(0)));
        }
    }

    /** Whether some form of the class uses only operators that cannot throw. */
    private static boolean isTotal(EGraphView g, int classId, int depth) {
        if (depth == 0) {
            return false;
        }
        for (ENode node : g.nodesIn(classId)) {
            boolean total =
                    switch (node.op()) {
                        case CONST -> true;
                        case OPAQUE -> !SYM_THROW.equals(node.symbol());
                        case NEG, NOT, ADD, SUB, MUL, AND, OR -> node.kind().isPrimitive();
                        case EQ, NEQ, LT, LTE, GT, GTE ->
                                isPrimitiveClass(g, node.child(0))
                                        && isPrimitiveClass(g, node.child(1));
                        default -> false;
                    };
            for (int i = 0; total && i < node.arity(); i++) {
                total = isTotal(g, node.child(i), depth - 1);
            }
            if (total) {
                return true;
            }
        }
        return false;
    }

    /**
     * Guards that throw: {@code if c then throw else e}. Normalizes them to throw in the first
     * branch, splits a guard on {@code or}, and swaps two guards in a row, which evaluate both
     * conditions unless one of them throws.
     */
    private static void throwingGuards(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (n.op() != ENode.Op.ITE) {
            return;
        }
        int c = n.child(0);
        int t = n.child(1);
        int e = n.child(2);
        boolean thenThrows = isThrow(g, t);
        if (thenThrows == isThrow(g, e)) {
            return;
        }
        for (ENode cn : g.nodesIn(c)) {
            if (cn.op() == ENode.Op.NOT) {
                out.addAndUnion(id, ENode.ite(n.kind(), cn.child(0), e, t));
            } else if (thenThrows && cn.op() == ENode.Op.OR) {
                int rest = g.addHelper(ENode.ite(n.kind(), cn.child(1), t, e));
                out.addAndUnion(id, ENode.ite(n.kind(), cn.child(0), t, rest));
            } else if (!thenThrows && cn.op() == ENode.Op.AND) {
                int rest = g.addHelper(ENode.ite(n.kind(), cn.child(1), t, e));
                out.addAndUnion(id, ENode.ite(n.kind(), cn.child(0), rest, e));
            }
        }
        if (!thenThrows) {
            int notC = g.addHelper(ENode.unary(ENode.Op.NOT, PrimitiveKind.BOOL, c));
            out.addAndUnion(id, ENode.ite(n.kind(), notC, e, t));
            return;
        }
        for (ENode en : g.nodesIn(e)) {
            if (en.op() == ENode.Op.ITE && isThrow(g, en.child(1))) {
                int rest = g.addHelper(ENode.ite(n.kind(), c, t, en.child(2)));
                out.addAndUnion(id, ENode.ite(n.kind(), en.child(0), t, rest));
            }
        }
    }

    private static boolean isThrow(EGraphView g, int classId) {
        for (ENode node : g.nodesIn(classId)) {
            if (node.op() == ENode.Op.OPAQUE && SYM_THROW.equals(node.symbol())) {
                return true;
            }
        }
        return false;
    }

    /** Whether {@code ==} on the class can run no user-defined {@code equals}. */
    private static boolean isPrimitiveClass(EGraphView g, int classId) {
        PrimitiveKind kind = RuleSupport.inferClassKind(g, classId);
        return kind != null && kind.isPrimitive();
    }

    private static void orderFlips(int id, ENode n, EGraphView.MatchRecorder out) {
        if (n.op() == ENode.Op.LT
                || n.op() == ENode.Op.LTE
                || n.op() == ENode.Op.GT
                || n.op() == ENode.Op.GTE) {
            ENode.Op flipped =
                    switch (n.op()) {
                        case LT -> ENode.Op.GT;
                        case LTE -> ENode.Op.GTE;
                        case GT -> ENode.Op.LT;
                        case GTE -> ENode.Op.LTE;
                        default -> throw new IllegalStateException();
                    };
            out.addAndUnion(id, ENode.binary(flipped, PrimitiveKind.BOOL, n.child(1), n.child(0)));
        }
    }

    private static boolean classHasNegOf(
            EGraphView g, int classId, int targetClassId, PrimitiveKind kind) {
        int t = g.find(targetClassId);
        for (ENode node : g.nodesIn(classId)) {
            if (node.op() == ENode.Op.NEG && node.kind() == kind && g.find(node.child(0)) == t) {
                return true;
            }
        }
        return false;
    }

    private static void iteAndOrderRules(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (n.op() == ENode.Op.ITE) {
            int c = n.child(0);
            int t = n.child(1);
            int e = n.child(2);
            Boolean cv = RuleSupport.boolValue(g, c);
            if (cv != null) {
                out.union(id, cv ? t : e);
                return;
            }
            if (g.find(t) == g.find(e)) {
                out.union(id, t);
                return;
            }
            int fc = g.find(c);
            for (ENode cn : g.nodesIn(c)) {
                if (cn.op() == ENode.Op.NOT) {
                    out.addAndUnion(id, ENode.ite(n.kind(), cn.child(0), e, t));
                }
                if (n.isExactOrdered() && cn.arity() == 2) {
                    int a = cn.child(0);
                    int b = cn.child(1);
                    if (cn.op() == ENode.Op.LT || cn.op() == ENode.Op.LTE) {
                        if (g.find(t) == g.find(a) && g.find(e) == g.find(b)) {
                            out.addAndUnion(id, ENode.call(AlgebraicRules.SYM_MIN, n.kind(), a, b));
                        } else if (g.find(t) == g.find(b) && g.find(e) == g.find(a)) {
                            out.addAndUnion(id, ENode.call(AlgebraicRules.SYM_MAX, n.kind(), a, b));
                        } else if (n.isIntegral()
                                && RuleSupport.hasIntegralValue(g, b, 0L)
                                && g.find(e) == g.find(a)
                                && classHasNegOf(g, t, a, n.kind())) {
                            out.addAndUnion(id, ENode.call(AlgebraicRules.SYM_ABS, n.kind(), a));
                        }
                    } else if (cn.op() == ENode.Op.GT || cn.op() == ENode.Op.GTE) {
                        if (g.find(t) == g.find(a) && g.find(e) == g.find(b)) {
                            out.addAndUnion(id, ENode.call(AlgebraicRules.SYM_MAX, n.kind(), a, b));
                        } else if (g.find(t) == g.find(b) && g.find(e) == g.find(a)) {
                            out.addAndUnion(id, ENode.call(AlgebraicRules.SYM_MIN, n.kind(), a, b));
                        } else if (n.isIntegral()
                                && RuleSupport.hasIntegralValue(g, b, 0L)
                                && g.find(t) == g.find(a)
                                && classHasNegOf(g, e, a, n.kind())) {
                            out.addAndUnion(id, ENode.call(AlgebraicRules.SYM_ABS, n.kind(), a));
                        }
                    }
                }
            }
            for (ENode tn : g.nodesIn(t)) {
                if (tn.op() == ENode.Op.ITE && g.find(tn.child(0)) == fc) {
                    out.addAndUnion(id, ENode.ite(n.kind(), c, tn.child(1), e));
                }
            }
            for (ENode en : g.nodesIn(e)) {
                if (en.op() == ENode.Op.ITE && g.find(en.child(0)) == fc) {
                    out.addAndUnion(id, ENode.ite(n.kind(), c, t, en.child(2)));
                }
            }
            return;
        }
        if (n.op() != ENode.Op.CALL) {
            return;
        }
        String sym = n.symbol();
        if ((AlgebraicRules.SYM_MIN.equals(sym) || AlgebraicRules.SYM_MAX.equals(sym))
                && n.arity() == 2) {
            int a = n.child(0);
            int b = n.child(1);
            boolean isMin = AlgebraicRules.SYM_MIN.equals(sym);
            if (g.find(a) == g.find(b)) {
                out.union(id, a);
                return;
            }
            Long la = RuleSupport.integralValue(g, a);
            Long lb = RuleSupport.integralValue(g, b);
            if (la != null && lb != null && n.isIntegral()) {
                out.addAndUnion(
                        id,
                        RuleSupport.integralConst(
                                n.kind(), isMin ? Math.min(la, lb) : Math.max(la, lb)));
                return;
            }
            out.addAndUnion(id, ENode.call(sym, n.kind(), b, a));
            for (ENode left : g.nodesIn(a)) {
                if (left.op() == ENode.Op.CALL && sym.equals(left.symbol()) && left.arity() == 2) {
                    int yz = g.addHelper(ENode.call(sym, n.kind(), left.child(1), b));
                    out.addAndUnion(id, ENode.call(sym, n.kind(), left.child(0), yz));
                }
            }
            for (ENode right : g.nodesIn(b)) {
                if (right.op() == ENode.Op.CALL
                        && sym.equals(right.symbol())
                        && right.arity() == 2) {
                    int xy = g.addHelper(ENode.call(sym, n.kind(), a, right.child(0)));
                    out.addAndUnion(id, ENode.call(sym, n.kind(), xy, right.child(1)));
                }
            }
            if (lb != null && n.isIntegral()) {
                String dual = isMin ? AlgebraicRules.SYM_MAX : AlgebraicRules.SYM_MIN;
                for (ENode left : g.nodesIn(a)) {
                    if (left.op() == ENode.Op.CALL
                            && dual.equals(left.symbol())
                            && left.arity() == 2) {
                        Long l1 = RuleSupport.integralValue(g, left.child(1));
                        if (l1 != null) {
                            int xOpB = g.addHelper(ENode.call(sym, n.kind(), left.child(0), b));
                            int c1OpB =
                                    g.addHelper(
                                            RuleSupport.integralConst(
                                                    n.kind(),
                                                    isMin ? Math.min(l1, lb) : Math.max(l1, lb)));
                            out.addAndUnion(id, ENode.call(dual, n.kind(), xOpB, c1OpB));
                        }
                    }
                }
            }
        } else if (AlgebraicRules.SYM_ABS.equals(sym) && n.arity() == 1) {
            int a = n.child(0);
            for (ENode inner : g.nodesIn(a)) {
                if (inner.op() == ENode.Op.CALL
                        && AlgebraicRules.SYM_ABS.equals(inner.symbol())
                        && inner.arity() == 1) {
                    out.union(id, a);
                } else if (n.isIntegral()
                        && inner.op() == ENode.Op.NEG
                        && inner.kind() == n.kind()) {
                    out.addAndUnion(
                            id, ENode.call(AlgebraicRules.SYM_ABS, n.kind(), inner.child(0)));
                }
            }
        }
    }

    private static void callInvolutionRule(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (n.op() == ENode.Op.CALL && n.arity() == 1 && g.callProps(n.symbol()).involution()) {
            for (ENode inner : g.nodesIn(n.child(0))) {
                if (inner.op() == ENode.Op.CALL
                        && n.symbol().equals(inner.symbol())
                        && inner.arity() == 1) {
                    out.union(id, inner.child(0));
                }
            }
        }
    }
}
