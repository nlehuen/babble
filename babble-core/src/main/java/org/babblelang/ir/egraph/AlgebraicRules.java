package org.babblelang.ir.egraph;

import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.PrimitiveKind;

/**
 * Shared declarative algebraic rewrite rules for {@link EGraph} ({@code BIP027-D1}).
 *
 * <p>Strictly enforces IEEE-754 floating-point arithmetic semantics: never applies {@code x * 0.0
 * -> 0.0}, {@code x + 0.0 -> x}, {@code x - x -> 0.0}, or floating-point reassociation. Reflexive
 * equality ({@code a == a -> true}, {@code a != a -> false}) applies to all 8 Babble primitives
 * (including {@code float}/{@code double}, since Babble {@code ==}/{@code !=} uses {@code
 * Float.compare}/{@code Double.compare}) and guaranteed {@code string} expressions, never arbitrary
 * {@code any}/{@code Object} references.
 */
public final class AlgebraicRules {
    private AlgebraicRules() {}

    private static final List<EGraphView.RewriteRule> OPTIMIZER_RULES;
    private static final List<EGraphView.RewriteRule> AEGRAPH_RULES;

    public static final String SYM_MIN = "$min";
    public static final String SYM_MAX = "$max";
    public static final String SYM_ABS = "$abs";

    private static final List<EGraphView.RewriteRule> VERIFIER_RULES;

    static {
        List<EGraphView.RewriteRule> opt = new ArrayList<>();
        opt.add(AlgebraicRules::integralAddRules);
        opt.add(AlgebraicRules::integralSubRules);
        opt.add(AlgebraicRules::integralMulRules);
        opt.add(AlgebraicRules::integralModRules);
        opt.add(AlgebraicRules::booleanRules);
        opt.add(AlgebraicRules::stringAssocRules);
        opt.add(AlgebraicRules::callAlgebraicRules);
        opt.add(AlgebraicRules::injectiveAndMonotoneRules);
        opt.addAll(BitwiseRules.rules());
        OPTIMIZER_RULES = List.copyOf(opt);

        List<EGraphView.RewriteRule> ae = new ArrayList<>(OPTIMIZER_RULES);
        ae.addAll(ConversionRules.rules());
        AEGRAPH_RULES = List.copyOf(ae);

        List<EGraphView.RewriteRule> all = new ArrayList<>(OPTIMIZER_RULES);
        all.addAll(VerifierRules.EXTRA_RULES);
        VERIFIER_RULES = List.copyOf(all);
    }

    /** Sound algebraic + bitwise simplification rules for expression-local simplification. */
    public static List<EGraphView.RewriteRule> optimizerRules() {
        return OPTIMIZER_RULES;
    }

    /** Full rule suite for {@code -O2} {@link AeGraph} (algebraic + bitwise + conversions). */
    public static List<EGraphView.RewriteRule> aeGraphRules() {
        return AEGRAPH_RULES;
    }

    /**
     * Extended equivalence rules for algebraic law verification ({@code EffectChecker} in
     * BIP027-I6).
     */
    public static List<EGraphView.RewriteRule> verifierRules() {
        return VERIFIER_RULES;
    }

    /**
     * The verifier rules for functions that may throw ({@code BIP096-D4}): both sides evaluate the
     * same operands, so one throws exactly when the other does. Absorbing, cancelling, idempotence
     * and short-circuit rules are left out, because they drop an operand.
     */
    public static List<EGraphView.RewriteRule> exceptionPreservingVerifierRules() {
        return VerifierRules.EXCEPTION_PRESERVING_RULES;
    }

    /** A {@code throw} in a verifier term. All of them are one e-class ({@code BIP096-D4}). */
    public static ENode throwNode() {
        return ENode.opaque(VerifierRules.SYM_THROW, PrimitiveKind.NONE);
    }

    // ---------------------------------------------------------------- INT / LONG arithmetic

    private static void integralAddRules(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (n.op() != ENode.Op.ADD || !n.isIntegral()) {
            return;
        }
        int a = n.child(0);
        int b = n.child(1);
        if (RuleSupport.hasIntegralValue(g, b, 0L)) {
            out.union(id, a);
            return;
        }
        if (RuleSupport.hasIntegralValue(g, a, 0L)) {
            out.union(id, b);
            return;
        }
        // Cross-statement wraparound-sound inverse cancellation: (x - y) + y -> x
        if (tryCancelSubAdd(g, id, n.kind(), a, b, out)
                || tryCancelSubAdd(g, id, n.kind(), b, a, out)) {
            return;
        }
        // x + (-y) -> x - y
        for (ENode rn : g.nodesIn(b)) {
            if (rn.op() == ENode.Op.NEG && rn.kind() == n.kind()) {
                out.addAndUnion(id, ENode.binary(ENode.Op.SUB, n.kind(), a, rn.child(0)));
            }
        }
        // (-y) + b -> b - y (Tier 2a: allowed when at least one side is safely swappable,
        // BIP096-I1)
        for (ENode ln : g.nodesIn(a)) {
            if (ln.op() == ENode.Op.NEG
                    && ln.kind() == n.kind()
                    && g.canSwapOperands(b, ln.child(0))) {
                out.addAndUnion(id, ENode.binary(ENode.Op.SUB, n.kind(), b, ln.child(0)));
            }
        }
        // Constant-gathering reassociation: (x + c1) + c2 -> x + (c1 + c2), (x - c1) + c2 -> x +
        // (c2 - c1) (symmetric across canonicalized ADD children).
        Long va = RuleSupport.integralValue(g, a);
        Long vb = RuleSupport.integralValue(g, b);
        Long vc = vb != null ? vb : va;
        int innerClass = vb != null ? a : b;
        if (vc != null) {
            for (ENode left : g.nodesIn(innerClass)) {
                if (left.kind() != n.kind()) {
                    continue;
                }
                if (left.op() == ENode.Op.ADD) {
                    Long c1 = RuleSupport.integralValue(g, left.child(1));
                    int x = left.child(0);
                    if (c1 == null) {
                        c1 = RuleSupport.integralValue(g, left.child(0));
                        x = left.child(1);
                    }
                    if (c1 != null) {
                        long sum = RuleSupport.wrapIntegral(n.kind(), c1 + vc);
                        if (sum == 0L) {
                            out.union(id, x);
                            return;
                        }
                        int cId = g.addHelper(RuleSupport.integralConst(n.kind(), sum));
                        out.addAndUnion(id, ENode.binary(ENode.Op.ADD, n.kind(), x, cId));
                    }
                } else if (left.op() == ENode.Op.SUB) {
                    Long c1 = RuleSupport.integralValue(g, left.child(1));
                    if (c1 != null) {
                        long diff = RuleSupport.wrapIntegral(n.kind(), vc - c1);
                        if (diff == 0L) {
                            out.union(id, left.child(0));
                            return;
                        }
                        int cId = g.addHelper(RuleSupport.integralConst(n.kind(), diff));
                        out.addAndUnion(
                                id, ENode.binary(ENode.Op.ADD, n.kind(), left.child(0), cId));
                    } else {
                        Long c0 = RuleSupport.integralValue(g, left.child(0));
                        if (c0 != null) {
                            long sum = RuleSupport.wrapIntegral(n.kind(), c0 + vc);
                            if (sum == 0L) {
                                out.addAndUnion(
                                        id, ENode.unary(ENode.Op.NEG, n.kind(), left.child(1)));
                            } else {
                                int cId = g.addHelper(RuleSupport.integralConst(n.kind(), sum));
                                out.addAndUnion(
                                        id,
                                        ENode.binary(ENode.Op.SUB, n.kind(), cId, left.child(1)));
                            }
                        }
                    }
                }
            }
        }
        // Two-sided constant-gathering: (x + c1) + (y + c2) -> (x + y) + (c1 + c2)
        for (ENode left : g.nodesIn(a)) {
            if (left.op() == ENode.Op.ADD && left.kind() == n.kind()) {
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
                    if (right.op() == ENode.Op.ADD && right.kind() == n.kind()) {
                        Long c2 = RuleSupport.integralValue(g, right.child(1));
                        int y = right.child(0);
                        if (c2 == null) {
                            c2 = RuleSupport.integralValue(g, right.child(0));
                            y = right.child(1);
                        }
                        if (c2 != null) {
                            long sum = RuleSupport.wrapIntegral(n.kind(), c1 + c2);
                            int xy = g.addHelper(ENode.binary(ENode.Op.ADD, n.kind(), x, y));
                            if (sum == 0L) {
                                out.union(id, xy);
                            } else {
                                int cId = g.addHelper(RuleSupport.integralConst(n.kind(), sum));
                                out.addAndUnion(id, ENode.binary(ENode.Op.ADD, n.kind(), xy, cId));
                            }
                        }
                    }
                }
            }
        }
        RuleSupport.emitCommutativeAndAssociative(g, id, n, a, b, out);
    }

    private static boolean tryCancelSubAdd(
            EGraphView g,
            int id,
            PrimitiveKind kind,
            int subSide,
            int otherSide,
            EGraphView.MatchRecorder out) {
        if (!g.isDroppable(otherSide) && !g.allowsEffectRetainingRewrite()) {
            return false;
        }
        int fOther = g.find(otherSide);
        for (ENode inner : g.nodesIn(subSide)) {
            if (inner.op() == ENode.Op.SUB
                    && inner.kind() == kind
                    && g.find(inner.child(1)) == fOther) {
                out.union(id, inner.child(0));
                return true;
            }
        }
        return false;
    }

    private static void integralSubRules(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (n.op() == ENode.Op.NEG && n.isIntegral()) {
            for (ENode inner : g.nodesIn(n.child(0))) {
                if (inner.op() == ENode.Op.NEG && inner.kind() == n.kind()) {
                    out.union(id, inner.child(0));
                }
            }
            return;
        }
        if (n.op() != ENode.Op.SUB || !n.isIntegral()) {
            return;
        }
        int a = n.child(0);
        int b = n.child(1);
        if (RuleSupport.hasIntegralValue(g, b, 0L)) {
            out.union(id, a);
            return;
        }
        if (RuleSupport.hasIntegralValue(g, a, 0L)) {
            out.addAndUnion(id, ENode.unary(ENode.Op.NEG, n.kind(), b));
            return;
        }
        if (g.find(a) == g.find(b) && (g.isDroppable(a) || g.allowsEffectRetainingRewrite())) {
            out.addAndUnion(id, RuleSupport.integralConst(n.kind(), 0L));
            return;
        }
        // Cross-statement wraparound-sound inverse cancellation:
        // (x + y) - y -> x, (x + y) - x -> y, (x - y) - x -> -y
        int fb = g.find(b);
        if (g.isDroppable(b) || g.allowsEffectRetainingRewrite()) {
            for (ENode left : g.nodesIn(a)) {
                if (left.op() == ENode.Op.ADD && left.kind() == n.kind()) {
                    if (g.find(left.child(1)) == fb) {
                        out.union(id, left.child(0));
                        return;
                    }
                    if (g.find(left.child(0)) == fb) {
                        out.union(id, left.child(1));
                        return;
                    }
                } else if (left.op() == ENode.Op.SUB
                        && left.kind() == n.kind()
                        && g.find(left.child(0)) == fb) {
                    out.addAndUnion(id, ENode.unary(ENode.Op.NEG, n.kind(), left.child(1)));
                    return;
                }
            }
        }
        // x - (-y) -> x + y
        for (ENode rn : g.nodesIn(b)) {
            if (rn.op() == ENode.Op.NEG && rn.kind() == n.kind()) {
                out.addAndUnion(id, ENode.binary(ENode.Op.ADD, n.kind(), a, rn.child(0)));
            }
        }
        // Constant-gathering: (x + c1) - c2 -> x + (c1 - c2), (x - c1) - c2 -> x - (c1 + c2)
        Long vb = RuleSupport.integralValue(g, b);
        if (vb != null) {
            for (ENode left : g.nodesIn(a)) {
                if (left.kind() != n.kind()) {
                    continue;
                }
                if (left.op() == ENode.Op.ADD) {
                    Long c1 = RuleSupport.integralValue(g, left.child(1));
                    int x = left.child(0);
                    if (c1 == null) {
                        c1 = RuleSupport.integralValue(g, left.child(0));
                        x = left.child(1);
                    }
                    if (c1 != null) {
                        long diff = RuleSupport.wrapIntegral(n.kind(), c1 - vb);
                        if (diff == 0L) {
                            out.union(id, x);
                            return;
                        }
                        int cId = g.addHelper(RuleSupport.integralConst(n.kind(), diff));
                        out.addAndUnion(id, ENode.binary(ENode.Op.ADD, n.kind(), x, cId));
                    }
                } else if (left.op() == ENode.Op.SUB) {
                    Long c1 = RuleSupport.integralValue(g, left.child(1));
                    if (c1 != null) {
                        long sum = RuleSupport.wrapIntegral(n.kind(), c1 + vb);
                        if (sum == 0L) {
                            out.union(id, left.child(0));
                            return;
                        }
                        int cId = g.addHelper(RuleSupport.integralConst(n.kind(), sum));
                        out.addAndUnion(
                                id, ENode.binary(ENode.Op.SUB, n.kind(), left.child(0), cId));
                    } else {
                        Long c0 = RuleSupport.integralValue(g, left.child(0));
                        if (c0 != null) {
                            long diff = RuleSupport.wrapIntegral(n.kind(), c0 - vb);
                            if (diff == 0L) {
                                out.addAndUnion(
                                        id, ENode.unary(ENode.Op.NEG, n.kind(), left.child(1)));
                            } else {
                                int cId = g.addHelper(RuleSupport.integralConst(n.kind(), diff));
                                out.addAndUnion(
                                        id,
                                        ENode.binary(ENode.Op.SUB, n.kind(), cId, left.child(1)));
                            }
                        }
                    }
                }
            }
        }
        // Two-sided constant-gathering: (x + c1) - (y + c2) -> (x - y) + (c1 - c2)
        for (ENode left : g.nodesIn(a)) {
            if (left.op() == ENode.Op.ADD && left.kind() == n.kind()) {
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
                    if (right.op() == ENode.Op.ADD && right.kind() == n.kind()) {
                        Long c2 = RuleSupport.integralValue(g, right.child(1));
                        int y = right.child(0);
                        if (c2 == null) {
                            c2 = RuleSupport.integralValue(g, right.child(0));
                            y = right.child(1);
                        }
                        if (c2 != null) {
                            long diff = RuleSupport.wrapIntegral(n.kind(), c1 - c2);
                            int xy = g.addHelper(ENode.binary(ENode.Op.SUB, n.kind(), x, y));
                            if (diff == 0L) {
                                out.union(id, xy);
                            } else {
                                int cId = g.addHelper(RuleSupport.integralConst(n.kind(), diff));
                                out.addAndUnion(id, ENode.binary(ENode.Op.ADD, n.kind(), xy, cId));
                            }
                        }
                    }
                }
            }
        }
    }

    private static void integralMulRules(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (n.op() != ENode.Op.MUL || !n.isIntegral()) {
            return;
        }
        int a = n.child(0);
        int b = n.child(1);
        if (RuleSupport.hasIntegralValue(g, b, 1L)) {
            out.union(id, a);
            return;
        }
        if (RuleSupport.hasIntegralValue(g, a, 1L)) {
            out.union(id, b);
            return;
        }
        if (RuleSupport.hasIntegralValue(g, b, 0L)
                && (g.isDroppable(a) || g.allowsEffectRetainingRewrite())) {
            out.addAndUnion(id, RuleSupport.integralConst(n.kind(), 0L));
            return;
        }
        if (RuleSupport.hasIntegralValue(g, a, 0L)
                && (g.isDroppable(b) || g.allowsEffectRetainingRewrite())) {
            out.addAndUnion(id, RuleSupport.integralConst(n.kind(), 0L));
            return;
        }
        // Constant-gathering: (x * c1) * c2 -> x * (c1 * c2)
        Long va = RuleSupport.integralValue(g, a);
        Long vb = RuleSupport.integralValue(g, b);
        Long vc = vb != null ? vb : va;
        int innerClass = vb != null ? a : b;
        if (vc != null) {
            for (ENode left : g.nodesIn(innerClass)) {
                if (left.op() == ENode.Op.MUL && left.kind() == n.kind()) {
                    Long c1 = RuleSupport.integralValue(g, left.child(1));
                    int x = left.child(0);
                    if (c1 == null) {
                        c1 = RuleSupport.integralValue(g, left.child(0));
                        x = left.child(1);
                    }
                    if (c1 != null) {
                        long prod = RuleSupport.wrapIntegral(n.kind(), c1 * vc);
                        if (prod == 1L) {
                            out.union(id, x);
                            return;
                        }
                        if (prod == 0L && (g.isDroppable(x) || g.allowsEffectRetainingRewrite())) {
                            out.addAndUnion(id, RuleSupport.integralConst(n.kind(), 0L));
                            return;
                        }
                        int cId = g.addHelper(RuleSupport.integralConst(n.kind(), prod));
                        out.addAndUnion(id, ENode.binary(ENode.Op.MUL, n.kind(), x, cId));
                    }
                }
            }
        }
        // Two-sided constant-gathering: (x * c1) * (y * c2) -> (x * y) * (c1 * c2)
        for (ENode left : g.nodesIn(a)) {
            if (left.op() == ENode.Op.MUL && left.kind() == n.kind()) {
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
                    if (right.op() == ENode.Op.MUL && right.kind() == n.kind()) {
                        Long c2 = RuleSupport.integralValue(g, right.child(1));
                        int y = right.child(0);
                        if (c2 == null) {
                            c2 = RuleSupport.integralValue(g, right.child(0));
                            y = right.child(1);
                        }
                        if (c2 != null) {
                            long prod = RuleSupport.wrapIntegral(n.kind(), c1 * c2);
                            int xy = g.addHelper(ENode.binary(ENode.Op.MUL, n.kind(), x, y));
                            if (prod == 1L) {
                                out.union(id, xy);
                            } else {
                                int cId = g.addHelper(RuleSupport.integralConst(n.kind(), prod));
                                out.addAndUnion(id, ENode.binary(ENode.Op.MUL, n.kind(), xy, cId));
                            }
                        }
                    }
                }
            }
        }
        RuleSupport.emitCommutativeAndAssociative(g, id, n, a, b, out);
    }

    /**
     * Soundness guard for {@code (x * b) // b -> x}: returns {@code true} only when {@code x * b}
     * cannot overflow {@code resultKind} ({@code INT} or {@code LONG}).
     */
    private static boolean mulCannotOverflow(
            EGraphView g, PrimitiveKind resultKind, int xClass, int bClass) {
        ENode cb = g.constantOf(bClass);
        Long bv = cb != null ? cb.asIntegralLong() : null;
        if (bv != null && bv == 1L) {
            return true;
        }
        IntBounds bb = effectiveIntegralBounds(g, bClass, resultKind);
        if (bb == null || !bb.isNonZero()) {
            return false;
        }
        IntBounds xb = effectiveIntegralBounds(g, xClass, resultKind);
        return IntBounds.mulCannotOverflow(xb, bb, resultKind);
    }

    private static IntBounds effectiveIntegralBounds(
            EGraphView g, int classId, PrimitiveKind resultKind) {
        IntBounds b = g.boundsOf(classId);
        if (b != null) {
            return b;
        }
        ENode c = g.constantOf(classId);
        Long v = c != null ? c.asIntegralLong() : null;
        if (v != null && IntBounds.isDiscreteIntegral(resultKind)) {
            return IntBounds.exact(IntBounds.wrap(v, resultKind));
        }
        for (ENode n : g.nodesIn(classId)) {
            IntBounds nb = narrowerKindBounds(n.kind(), resultKind);
            if (nb != null) {
                return nb;
            }
            if ((n.op() == ENode.Op.CONVERT || n.op() == ENode.Op.WIDEN) && n.arity() == 1) {
                for (ENode child : g.nodesIn(n.child(0))) {
                    IntBounds cb = narrowerKindBounds(child.kind(), resultKind);
                    if (cb != null) {
                        return cb;
                    }
                }
            }
        }
        return null;
    }

    private static IntBounds narrowerKindBounds(PrimitiveKind kind, PrimitiveKind resultKind) {
        if (kind == PrimitiveKind.BYTE
                || kind == PrimitiveKind.SHORT
                || kind == PrimitiveKind.CHAR) {
            return IntBounds.full(kind);
        }
        if (resultKind == PrimitiveKind.LONG && kind == PrimitiveKind.INT) {
            return IntBounds.INT_FULL;
        }
        return null;
    }

    private static void integralModRules(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (!n.isIntegral()) {
            return;
        }
        if (n.op() == ENode.Op.MOD) {
            int a = n.child(0);
            int b = n.child(1);
            // Unit divisor: a mod 1 == 0, a mod -1 == 0 (never throws, no overflow)
            if ((RuleSupport.hasIntegralValue(g, b, 1L) || RuleSupport.hasIntegralValue(g, b, -1L))
                    && (g.isDroppable(a) || g.allowsEffectRetainingRewrite())) {
                out.addAndUnion(id, RuleSupport.integralConst(n.kind(), 0L));
            }
            // Repeated-divisor idempotence: (x mod b) mod b == x mod b
            for (ENode left : g.nodesIn(a)) {
                if (left.op() == ENode.Op.MOD
                        && left.kind() == n.kind()
                        && g.find(left.child(1)) == g.find(b)
                        && (g.isDroppable(b) || g.allowsEffectRetainingRewrite())) {
                    out.union(id, a);
                }
            }
            // Non-zero-guarded zero dividend and self mod: 0 mod b == 0, b mod b == 0
            if (RuleSupport.isNonZeroIntegral(g, b)
                    && (g.isDroppable(b) || g.allowsEffectRetainingRewrite())) {
                if (RuleSupport.hasIntegralValue(g, a, 0L) || g.find(a) == g.find(b)) {
                    out.addAndUnion(id, RuleSupport.integralConst(n.kind(), 0L));
                }
            }
            return;
        }
        if (n.op() == ENode.Op.FLOOR_DIV) {
            int a = n.child(0);
            int b = n.child(1);
            // Unit divisor: a // 1 == a, a // -1 == -a (wrapping MIN_VALUE // -1 == MIN_VALUE ==
            // -MIN_VALUE)
            if (RuleSupport.hasIntegralValue(g, b, 1L)) {
                out.union(id, a);
            } else if (RuleSupport.hasIntegralValue(g, b, -1L)) {
                out.addAndUnion(id, ENode.unary(ENode.Op.NEG, n.kind(), a));
            }
            // Non-zero-guarded zero dividend, self division, and overflow-guarded factor
            // cancellation
            if (RuleSupport.isNonZeroIntegral(g, b)
                    && (g.isDroppable(b) || g.allowsEffectRetainingRewrite())) {
                if (RuleSupport.hasIntegralValue(g, a, 0L)) {
                    out.addAndUnion(id, RuleSupport.integralConst(n.kind(), 0L));
                } else if (g.find(a) == g.find(b)) {
                    out.addAndUnion(id, RuleSupport.integralConst(n.kind(), 1L));
                }
                int fb = g.find(b);
                for (ENode left : g.nodesIn(a)) {
                    if (left.op() == ENode.Op.MUL && left.kind() == n.kind()) {
                        if (g.find(left.child(1)) == fb
                                && mulCannotOverflow(g, n.kind(), left.child(0), b)) {
                            out.union(id, left.child(0));
                        } else if (g.find(left.child(0)) == fb
                                && mulCannotOverflow(g, n.kind(), left.child(1), b)) {
                            out.union(id, left.child(1));
                        }
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- boolean & string rules

    private static void booleanRules(EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (n.op() == ENode.Op.NOT && n.kind() == PrimitiveKind.BOOL) {
            for (ENode inner : g.nodesIn(n.child(0))) {
                if (inner.op() == ENode.Op.NOT && inner.kind() == PrimitiveKind.BOOL) {
                    out.union(id, inner.child(0));
                } else if (RuleSupport.isComparisonOp(inner.op())) {
                    PrimitiveKind lk = RuleSupport.inferClassKind(g, inner.child(0));
                    PrimitiveKind rk = RuleSupport.inferClassKind(g, inner.child(1));
                    boolean eqNeq = inner.op() == ENode.Op.EQ || inner.op() == ENode.Op.NEQ;
                    boolean exactOrdered =
                            lk != null
                                    && rk != null
                                    && lk.isPrimitive()
                                    && lk != PrimitiveKind.FLOAT
                                    && lk != PrimitiveKind.DOUBLE
                                    && rk.isPrimitive()
                                    && rk != PrimitiveKind.FLOAT
                                    && rk != PrimitiveKind.DOUBLE;
                    if (eqNeq || exactOrdered) {
                        out.addAndUnion(
                                id,
                                ENode.binary(
                                        RuleSupport.negateComparison(inner.op()),
                                        PrimitiveKind.BOOL,
                                        inner.child(0),
                                        inner.child(1)));
                    }
                }
            }
            return;
        }
        if ((n.op() == ENode.Op.EQ || n.op() == ENode.Op.NEQ) && n.kind() == PrimitiveKind.BOOL) {
            int a = n.child(0);
            int b = n.child(1);
            if (g.find(a) == g.find(b)
                    && g.isReflexiveEq(a)
                    && (g.isDroppable(a) || g.allowsEffectRetainingRewrite())) {
                out.addAndUnion(id, ENode.constVal(n.op() == ENode.Op.EQ, PrimitiveKind.BOOL));
                return;
            }
            if (RuleSupport.hasKind(g, a, PrimitiveKind.BOOL)
                    && RuleSupport.hasKind(g, b, PrimitiveKind.BOOL)) {
                Boolean bv = RuleSupport.boolValue(g, b);
                if (bv != null) {
                    boolean wantSame = (n.op() == ENode.Op.EQ) == bv;
                    if (wantSame) {
                        out.union(id, a);
                    } else {
                        out.addAndUnion(id, ENode.unary(ENode.Op.NOT, PrimitiveKind.BOOL, a));
                    }
                }
                Boolean av = RuleSupport.boolValue(g, a);
                if (av != null) {
                    boolean wantSame = (n.op() == ENode.Op.EQ) == av;
                    if (wantSame) {
                        out.union(id, b);
                    } else {
                        out.addAndUnion(id, ENode.unary(ENode.Op.NOT, PrimitiveKind.BOOL, b));
                    }
                }
            }
        }
    }

    private static void stringAssocRules(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (n.op() != ENode.Op.STR_ADD) {
            return;
        }
        int a = n.child(0);
        int b = n.child(1);
        // Constant-gathering string concat: (s + "a") + "b" -> s + "ab"
        ENode cb = g.constantOf(b);
        if (cb != null && cb.literal() instanceof String sb) {
            for (ENode left : g.nodesIn(a)) {
                if (left.op() == ENode.Op.STR_ADD) {
                    ENode c1 = g.constantOf(left.child(1));
                    if (c1 != null
                            && c1.literal() instanceof String s1
                            && s1.length() + sb.length()
                                    <= ENodeConstFolder.MAX_FOLDED_STRING_LENGTH) {
                        int merged = g.addHelper(ENode.constVal(s1 + sb, PrimitiveKind.NONE));
                        out.addAndUnion(
                                id,
                                ENode.binary(
                                        ENode.Op.STR_ADD,
                                        PrimitiveKind.NONE,
                                        left.child(0),
                                        merged));
                    }
                }
            }
        }
        ENode ca = g.constantOf(a);
        if (ca != null && ca.literal() instanceof String sa) {
            for (ENode right : g.nodesIn(b)) {
                if (right.op() == ENode.Op.STR_ADD) {
                    ENode c1 = g.constantOf(right.child(0));
                    if (c1 != null
                            && c1.literal() instanceof String s1
                            && sa.length() + s1.length()
                                    <= ENodeConstFolder.MAX_FOLDED_STRING_LENGTH) {
                        int merged = g.addHelper(ENode.constVal(sa + s1, PrimitiveKind.NONE));
                        out.addAndUnion(
                                id,
                                ENode.binary(
                                        ENode.Op.STR_ADD,
                                        PrimitiveKind.NONE,
                                        merged,
                                        right.child(1)));
                    }
                }
            }
        }
        stringAssociativity(g, id, n, out);
    }

    /** String concatenation is associative (never commutative!). */
    static void stringAssociativity(EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (n.op() != ENode.Op.STR_ADD || !g.allowAssociativeExpansion()) {
            return;
        }
        int a = n.child(0);
        int b = n.child(1);
        for (ENode left : g.nodesIn(a)) {
            if (left.op() == ENode.Op.STR_ADD) {
                int yz =
                        g.addHelper(
                                ENode.binary(
                                        ENode.Op.STR_ADD, PrimitiveKind.NONE, left.child(1), b));
                out.addAndUnion(
                        id, ENode.binary(ENode.Op.STR_ADD, PrimitiveKind.NONE, left.child(0), yz));
            }
        }
        for (ENode right : g.nodesIn(b)) {
            if (right.op() == ENode.Op.STR_ADD) {
                int xy =
                        g.addHelper(
                                ENode.binary(
                                        ENode.Op.STR_ADD, PrimitiveKind.NONE, a, right.child(0)));
                out.addAndUnion(
                        id, ENode.binary(ENode.Op.STR_ADD, PrimitiveKind.NONE, xy, right.child(1)));
            }
        }
    }

    // ---------------------------------------------------------------- generic pure calls

    private static void callAlgebraicRules(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (n.op() != ENode.Op.CALL) {
            return;
        }
        EGraph.CallProps props = g.callProps(n.symbol());
        if (props.idempotent() && n.arity() == 1) {
            for (ENode inner : g.nodesIn(n.child(0))) {
                if (inner.op() == ENode.Op.CALL
                        && n.symbol().equals(inner.symbol())
                        && inner.arity() == 1) {
                    out.union(id, n.child(0));
                }
            }
        }
        callCommutativityAndAssociativity(g, id, n, out);
    }

    /** The declared or inferred laws of a pure binary callee. */
    static void callCommutativityAndAssociativity(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (n.op() != ENode.Op.CALL) {
            return;
        }
        EGraph.CallProps props = g.callProps(n.symbol());
        if (props.commutative()
                && n.arity() == 2
                && !g.canonicalizesCommutative()
                && g.find(n.child(0)) != g.find(n.child(1))) {
            out.addAndUnion(id, ENode.call(n.symbol(), n.kind(), n.child(1), n.child(0)));
        }
        if (props.associative() && n.arity() == 2 && g.allowAssociativeExpansion()) {
            int a = n.child(0);
            int b = n.child(1);
            for (ENode left : g.nodesIn(a)) {
                if (left.op() == ENode.Op.CALL
                        && n.symbol().equals(left.symbol())
                        && left.arity() == 2) {
                    int yz = g.addHelper(ENode.call(n.symbol(), n.kind(), left.child(1), b));
                    out.addAndUnion(id, ENode.call(n.symbol(), n.kind(), left.child(0), yz));
                }
            }
            for (ENode right : g.nodesIn(b)) {
                if (right.op() == ENode.Op.CALL
                        && n.symbol().equals(right.symbol())
                        && right.arity() == 2) {
                    int xy = g.addHelper(ENode.call(n.symbol(), n.kind(), a, right.child(0)));
                    out.addAndUnion(id, ENode.call(n.symbol(), n.kind(), xy, right.child(1)));
                }
            }
        }
    }

    /**
     * Sound unary {@code injective} and {@code monotone + injective} comparison cancellation
     * ({@code BIP042-I1}):
     *
     * <ul>
     *   <li>{@code f(a) == f(b) -> a == b} and {@code f(a) != f(b) -> a != b} when {@code f} is
     *       {@code injective} and {@code a}, {@code b} share a primitive or guaranteed-{@code
     *       string} type.
     *   <li>{@code f(a) <op> f(b) -> a <op> b} for {@code <, <=, >, >=} when {@code f} is both
     *       {@code monotone} and {@code injective} and {@code a}, {@code b} share an ordered
     *       numeric or {@code char} primitive type.
     * </ul>
     */
    private static void injectiveAndMonotoneRules(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (!RuleSupport.isComparisonOp(n.op()) || n.kind() != PrimitiveKind.BOOL) {
            return;
        }
        if (!g.isDroppable(n.child(0)) || !g.isDroppable(n.child(1))) {
            return;
        }
        boolean isEq = n.op() == ENode.Op.EQ || n.op() == ENode.Op.NEQ;
        for (ENode left : g.nodesIn(n.child(0))) {
            if (left.op() != ENode.Op.CALL || left.arity() != 1) {
                continue;
            }
            EGraph.CallProps props = g.callProps(left.symbol());
            if (!props.injective() || (!isEq && !props.monotone())) {
                continue;
            }
            int a = left.child(0);
            PrimitiveKind ka = RuleSupport.inferClassKind(g, a);
            if (ka == null) {
                continue;
            }
            for (ENode right : g.nodesIn(n.child(1))) {
                if (right.op() != ENode.Op.CALL
                        || right.arity() != 1
                        || !left.symbol().equals(right.symbol())) {
                    continue;
                }
                int b = right.child(0);
                PrimitiveKind kb = RuleSupport.inferClassKind(g, b);
                if (kb != ka) {
                    continue;
                }
                boolean typeOk =
                        ka != PrimitiveKind.FLOAT
                                && ka != PrimitiveKind.DOUBLE
                                && (isEq
                                        ? (ka.isPrimitive()
                                                || (g.isReflexiveEq(a) && g.isReflexiveEq(b)))
                                        : (ka.isNumeric() || ka == PrimitiveKind.CHAR));
                if (typeOk) {
                    out.addAndUnion(id, ENode.binary(n.op(), PrimitiveKind.BOOL, a, b));
                }
            }
        }
    }
}
