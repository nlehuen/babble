package org.babblelang.analysis.types;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.TreeMap;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.ir.egraph.EGraph;
import org.babblelang.ir.egraph.EGraphView;
import org.babblelang.ir.egraph.ENode;

/**
 * Deterministic two-layer algebraic dimension solver for {@link TensorShape} ({@code BIP033-D3}):
 *
 * <ol>
 *   <li>Fast polynomial + floor-division normalizer covering linear/polynomial identities, constant
 *       folding, and conv/pool formulas ({@code ((H + 2 * 1 - 3) / 1) + 1 -> H}).
 *   <li>Scoped equality saturation via {@link EGraph} ({@code BIP027-I2}) when explicit {@link
 *       DimConstraint}s (such as {@code D == H * K} or {@code M * N == P * Q}) are in scope,
 *       bounded to at most {@value #MAX_EGRAPH_NODES} e-nodes and {@value #MAX_EGRAPH_ITERS}
 *       iterations.
 * </ol>
 *
 * <p>AST-free. Zero external dependencies.
 */
public final class DimAlgebra {
    public static final int MAX_EGRAPH_NODES = 512;
    public static final int MAX_EGRAPH_ITERS = 8;

    private DimAlgebra() {}

    /** Result of validating constant arithmetic in a {@link DimExpr}. */
    public record ValidationResult(String errorMessage) {
        public static final ValidationResult OK = new ValidationResult(null);

        public boolean isOk() {
            return errorMessage == null;
        }
    }

    /**
     * Validates a static dimension expression for constant negative results and constant division
     * by zero.
     */
    public static ValidationResult validate(DimExpr expr) {
        if (expr == null || expr.hasDyn()) {
            return ValidationResult.OK;
        }
        try {
            Poly p = normalize(expr);
            if (p.isConstant()) {
                long c = p.constantTerm();
                if (c < 0) {
                    return new ValidationResult("Negative tensor dimension: " + c);
                }
            }
            return ValidationResult.OK;
        } catch (ArithmeticException e) {
            return new ValidationResult(
                    e.getMessage() != null
                            ? e.getMessage()
                            : "Division by zero in tensor dimension");
        }
    }

    /** Whether {@code expr} is a single unknown, which has nothing to normalize. */
    private static boolean isAtom(DimExpr expr) {
        return expr instanceof DimExpr.Var || expr instanceof DimExpr.Path;
    }

    /** Evaluates {@code expr} to a constant if its canonical form is a pure integer constant. */
    public static OptionalLong tryConstEval(DimExpr expr) {
        if (expr instanceof DimExpr.Const c) {
            return OptionalLong.of(c.value());
        }
        if (isAtom(expr)) {
            return OptionalLong.empty();
        }
        if (expr == null || expr.hasDyn()) {
            return OptionalLong.empty();
        }
        try {
            Poly p = normalize(expr);
            return p.isConstant() ? OptionalLong.of(p.constantTerm()) : OptionalLong.empty();
        } catch (ArithmeticException e) {
            return OptionalLong.empty();
        }
    }

    /**
     * Simplifies {@code expr} to a canonical {@link DimExpr} when static (preserves {@code dyn}).
     */
    public static DimExpr simplify(DimExpr expr) {
        // Already canonical (a negative constant is not: it becomes `0 - n`).
        if (isAtom(expr) || (expr instanceof DimExpr.Const c && c.value() >= 0L)) {
            return expr;
        }
        if (expr == null || expr.hasDyn()) {
            return expr;
        }
        try {
            return normalize(expr).toDimExpr();
        } catch (ArithmeticException e) {
            return expr;
        }
    }

    /**
     * Returns {@code true} iff two static dimension expressions are provably equal under {@code
     * constraints}. Two {@code dyn} expressions are NEVER statically equivalent ({@code
     * BIP033-D4}).
     */
    public static boolean areEquivalent(DimExpr a, DimExpr b, List<DimConstraint> constraints) {
        if (a == null || b == null || a.hasDyn() || b.hasDyn()) {
            return false;
        }
        if ((isAtom(a) || a instanceof DimExpr.Const) && a.equals(b)) {
            return true;
        }
        try {
            Poly pa = normalize(a);
            Poly pb = normalize(b);
            if (pa.equals(pb)) {
                return true;
            }
            if (constraints == null || constraints.isEmpty()) {
                return false;
            }
            // Fast path: direct single-var substitution from constraints (e.g. D == H * K).
            Map<TypeVar, Type> directSub = extractVarSubstitutions(constraints);
            if (!directSub.isEmpty()) {
                Poly sa = normalize(applyRepeatedSub(a, directSub));
                Poly sb = normalize(applyRepeatedSub(b, directSub));
                if (sa.equals(sb)) {
                    return true;
                }
            }
            return areEquivalentInEGraph(a, b, pa, pb, constraints);
        } catch (ArithmeticException e) {
            return false;
        }
    }

    /**
     * Checks whether the total element counts of two shapes are provably equal under {@code
     * constraints} (for {@code reshape of (...) ()}).
     */
    public static boolean productsEqual(
            TensorShape oldShape, TensorShape newShape, List<DimConstraint> constraints) {
        if (oldShape == null || newShape == null) {
            return false;
        }
        if (oldShape.hasDyn() || newShape.hasDyn()) {
            return false;
        }
        // Cancel an identical symbolic ShapeVar spread present on both sides (e.g. (Batch..., D) ->
        // (Batch..., H, K)).
        int oldSpread = oldShape.spreadIndex();
        int newSpread = newShape.spreadIndex();
        if (oldSpread >= 0 || newSpread >= 0) {
            if (oldSpread < 0 || newSpread < 0) {
                return false;
            }
            ShapeItem.Spread os = (ShapeItem.Spread) oldShape.items().get(oldSpread);
            ShapeItem.Spread ns = (ShapeItem.Spread) newShape.items().get(newSpread);
            if (os.var() == null || !Objects.equals(os.var(), ns.var())) {
                return false;
            }
        }
        DimExpr oldProd = axisProduct(oldShape);
        DimExpr newProd = axisProduct(newShape);
        return areEquivalent(oldProd, newProd, constraints);
    }

    private static DimExpr axisProduct(TensorShape shape) {
        DimExpr acc = null;
        for (ShapeItem item : shape.items()) {
            if (item instanceof ShapeItem.Axis a) {
                acc = acc == null ? a.dim() : new DimExpr.Mul(acc, a.dim());
            }
        }
        return acc != null ? acc : new DimExpr.Const(1L);
    }

    /**
     * Attempts to unify a pattern dimension expression against an actual dimension expression,
     * recording solved {@link TypeVar} bindings (including monomial splits such as {@code H * 64}
     * vs {@code 768 -> H = 12}).
     */
    public static boolean unify(
            DimExpr pattern,
            DimExpr actual,
            Map<TypeVar, DimExpr> bindings,
            List<DimConstraint> constraints) {
        if (pattern == null || actual == null) {
            return false;
        }
        if (pattern instanceof DimExpr.Dyn) {
            return true;
        }
        if (actual instanceof DimExpr.Dyn) {
            return false;
        }
        if (pattern instanceof DimExpr.Var pv) {
            DimExpr existing = bindings.get(pv.var());
            if (existing != null) {
                return areEquivalent(existing, actual, constraints);
            }
            bindings.put(pv.var(), simplify(actual));
            return true;
        }
        if (!bindings.isEmpty()) {
            pattern = substituteDimMap(pattern, bindings);
        }
        OptionalLong actualConst = tryConstEval(actual);
        if (actualConst.isPresent()) {
            long c = actualConst.getAsLong();
            // Solve linear/monomial patterns: v * k == c, k * v == c, v + k == c, v - k == c.
            if (pattern instanceof DimExpr.Mul m) {
                if (m.left() instanceof DimExpr.Var v) {
                    OptionalLong k = tryConstEval(m.right());
                    if (k.isPresent() && k.getAsLong() > 0 && c % k.getAsLong() == 0) {
                        return unify(
                                v, new DimExpr.Const(c / k.getAsLong()), bindings, constraints);
                    }
                } else if (m.right() instanceof DimExpr.Var v) {
                    OptionalLong k = tryConstEval(m.left());
                    if (k.isPresent() && k.getAsLong() > 0 && c % k.getAsLong() == 0) {
                        return unify(
                                v, new DimExpr.Const(c / k.getAsLong()), bindings, constraints);
                    }
                }
            } else if (pattern instanceof DimExpr.Add a) {
                if (a.left() instanceof DimExpr.Var v) {
                    OptionalLong k = tryConstEval(a.right());
                    if (k.isPresent() && c >= k.getAsLong()) {
                        return unify(
                                v, new DimExpr.Const(c - k.getAsLong()), bindings, constraints);
                    }
                } else if (a.right() instanceof DimExpr.Var v) {
                    OptionalLong k = tryConstEval(a.left());
                    if (k.isPresent() && c >= k.getAsLong()) {
                        return unify(
                                v, new DimExpr.Const(c - k.getAsLong()), bindings, constraints);
                    }
                }
            } else if (pattern instanceof DimExpr.Sub s && s.left() instanceof DimExpr.Var v) {
                OptionalLong k = tryConstEval(s.right());
                if (k.isPresent()) {
                    return unify(v, new DimExpr.Const(c + k.getAsLong()), bindings, constraints);
                }
            }
        }
        // Substitute already-known bindings and compare algebraically.
        DimExpr subst = substituteDimMap(pattern, bindings);
        if (areEquivalent(subst, actual, constraints)) {
            return true;
        }
        // Structural recursion for matching operator heads.
        if (pattern instanceof DimExpr.Add pa && actual instanceof DimExpr.Add aa) {
            return unify(pa.left(), aa.left(), bindings, constraints)
                    && unify(pa.right(), aa.right(), bindings, constraints);
        }
        if (pattern instanceof DimExpr.Sub ps && actual instanceof DimExpr.Sub as) {
            return unify(ps.left(), as.left(), bindings, constraints)
                    && unify(ps.right(), as.right(), bindings, constraints);
        }
        if (pattern instanceof DimExpr.Mul pm && actual instanceof DimExpr.Mul am) {
            return unify(pm.left(), am.left(), bindings, constraints)
                    && unify(pm.right(), am.right(), bindings, constraints);
        }
        if (pattern instanceof DimExpr.Div pd && actual instanceof DimExpr.Div ad) {
            return unify(pd.left(), ad.left(), bindings, constraints)
                    && unify(pd.right(), ad.right(), bindings, constraints);
        }
        return false;
    }

    private static DimExpr substituteDimMap(DimExpr expr, Map<TypeVar, DimExpr> bindings) {
        if (bindings.isEmpty()) {
            return expr;
        }
        Map<TypeVar, Type> env = new HashMap<>(bindings.size() * 2);
        for (Map.Entry<TypeVar, DimExpr> e : bindings.entrySet()) {
            env.put(e.getKey(), new Type.DimArg(e.getValue(), null));
        }
        return expr.substitute(env);
    }

    private static Map<TypeVar, Type> extractVarSubstitutions(List<DimConstraint> constraints) {
        Map<TypeVar, Type> sub = new LinkedHashMap<>();
        for (DimConstraint c : constraints) {
            if (c.left() instanceof DimExpr.Var v && !containsVar(c.right(), v.var())) {
                sub.putIfAbsent(v.var(), new Type.DimArg(c.right(), null));
            } else if (c.right() instanceof DimExpr.Var v && !containsVar(c.left(), v.var())) {
                sub.putIfAbsent(v.var(), new Type.DimArg(c.left(), null));
            }
        }
        return sub;
    }

    private static DimExpr applyRepeatedSub(DimExpr expr, Map<TypeVar, Type> sub) {
        DimExpr cur = expr;
        for (int i = 0; i < 6; i++) {
            DimExpr next = cur.substitute(sub);
            if (next.equals(cur)) {
                break;
            }
            cur = next;
        }
        return cur;
    }

    private static boolean containsVar(DimExpr expr, TypeVar target) {
        return switch (expr) {
            case DimExpr.Var v -> v.var().equals(target);
            case DimExpr.Add a -> containsVar(a.left(), target) || containsVar(a.right(), target);
            case DimExpr.Sub s -> containsVar(s.left(), target) || containsVar(s.right(), target);
            case DimExpr.Mul m -> containsVar(m.left(), target) || containsVar(m.right(), target);
            case DimExpr.Div d -> containsVar(d.left(), target) || containsVar(d.right(), target);
            case DimExpr.Const ignored -> false;
            case DimExpr.Dyn ignored -> false;
            case DimExpr.Path ignored -> false;
        };
    }

    // ---------------------------------------------------------------- Layer 1: Polynomial
    // normalizer

    private sealed interface Atom extends Comparable<Atom> {
        record VarAtom(TypeVar var, String sortKey) implements Atom {
            @Override
            public int compareTo(Atom o) {
                if (o instanceof VarAtom va) {
                    int cmp = sortKey.compareTo(va.sortKey);
                    if (cmp != 0) {
                        return cmp;
                    }
                    return Integer.compare(
                            System.identityHashCode(var.owner()),
                            System.identityHashCode(va.var.owner()));
                }
                return -1;
            }
        }

        record PathAtom(DimExpr.Path path, String sortKey) implements Atom {
            @Override
            public int compareTo(Atom o) {
                if (o instanceof VarAtom) {
                    return 1;
                }
                if (o instanceof PathAtom pa) {
                    int cmp = sortKey.compareTo(pa.sortKey);
                    if (cmp != 0) {
                        return cmp;
                    }
                    if (path.root() instanceof TensorShape.DimRoot.Local l1
                            && pa.path.root() instanceof TensorShape.DimRoot.Local l2) {
                        return Integer.compare(
                                System.identityHashCode(l1.symbol()),
                                System.identityHashCode(l2.symbol()));
                    }
                    return 0;
                }
                return -1;
            }
        }

        record DivAtom(Poly num, Poly den) implements Atom {
            @Override
            public int compareTo(Atom o) {
                if (o instanceof DivAtom da) {
                    int cmp = num.compareTo(da.num);
                    return cmp != 0 ? cmp : den.compareTo(da.den);
                }
                return 1;
            }
        }
    }

    private static final class Monomial implements Comparable<Monomial> {
        static final Monomial ONE = new Monomial(new TreeMap<>());
        final TreeMap<Atom, Integer> powers;

        Monomial(TreeMap<Atom, Integer> powers) {
            this.powers = powers;
        }

        static Monomial of(Atom a) {
            TreeMap<Atom, Integer> m = new TreeMap<>();
            m.put(a, 1);
            return new Monomial(m);
        }

        boolean isOne() {
            return powers.isEmpty();
        }

        Monomial mul(Monomial other) {
            if (isOne()) return other;
            if (other.isOne()) return this;
            TreeMap<Atom, Integer> out = new TreeMap<>(powers);
            for (Map.Entry<Atom, Integer> e : other.powers.entrySet()) {
                out.merge(e.getKey(), e.getValue(), Integer::sum);
            }
            return new Monomial(out);
        }

        boolean divisibleBy(Monomial d) {
            for (Map.Entry<Atom, Integer> e : d.powers.entrySet()) {
                if (powers.getOrDefault(e.getKey(), 0) < e.getValue()) {
                    return false;
                }
            }
            return true;
        }

        Monomial divBy(Monomial d) {
            TreeMap<Atom, Integer> out = new TreeMap<>(powers);
            for (Map.Entry<Atom, Integer> e : d.powers.entrySet()) {
                int rem = out.get(e.getKey()) - e.getValue();
                if (rem == 0) {
                    out.remove(e.getKey());
                } else {
                    out.put(e.getKey(), rem);
                }
            }
            return new Monomial(out);
        }

        @Override
        public int compareTo(Monomial o) {
            int sz = Integer.compare(powers.size(), o.powers.size());
            if (sz != 0) return sz;
            var it1 = powers.entrySet().iterator();
            var it2 = o.powers.entrySet().iterator();
            while (it1.hasNext()) {
                var e1 = it1.next();
                var e2 = it2.next();
                int c = e1.getKey().compareTo(e2.getKey());
                if (c != 0) return c;
                c = Integer.compare(e1.getValue(), e2.getValue());
                if (c != 0) return c;
            }
            return 0;
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof Monomial m && powers.equals(m.powers));
        }

        @Override
        public int hashCode() {
            return powers.hashCode();
        }
    }

    private static final class Poly implements Comparable<Poly> {
        static final Poly ZERO = new Poly(new TreeMap<>());
        final TreeMap<Monomial, Long> terms;

        Poly(TreeMap<Monomial, Long> terms) {
            this.terms = terms;
        }

        static Poly constant(long c) {
            if (c == 0L) return ZERO;
            TreeMap<Monomial, Long> m = new TreeMap<>();
            m.put(Monomial.ONE, c);
            return new Poly(m);
        }

        static Poly atom(Atom a) {
            TreeMap<Monomial, Long> m = new TreeMap<>();
            m.put(Monomial.of(a), 1L);
            return new Poly(m);
        }

        boolean isZero() {
            return terms.isEmpty();
        }

        boolean isConstant() {
            return terms.isEmpty() || (terms.size() == 1 && terms.containsKey(Monomial.ONE));
        }

        long constantTerm() {
            return terms.getOrDefault(Monomial.ONE, 0L);
        }

        Poly add(Poly other) {
            if (isZero()) return other;
            if (other.isZero()) return this;
            TreeMap<Monomial, Long> out = new TreeMap<>(terms);
            for (Map.Entry<Monomial, Long> e : other.terms.entrySet()) {
                long sum = Math.addExact(out.getOrDefault(e.getKey(), 0L), e.getValue());
                if (sum == 0L) {
                    out.remove(e.getKey());
                } else {
                    out.put(e.getKey(), sum);
                }
            }
            return new Poly(out);
        }

        Poly negate() {
            if (isZero()) return ZERO;
            TreeMap<Monomial, Long> out = new TreeMap<>();
            for (Map.Entry<Monomial, Long> e : terms.entrySet()) {
                out.put(e.getKey(), Math.negateExact(e.getValue()));
            }
            return new Poly(out);
        }

        Poly sub(Poly other) {
            return add(other.negate());
        }

        Poly mul(Poly other) {
            if (isZero() || other.isZero()) return ZERO;
            TreeMap<Monomial, Long> out = new TreeMap<>();
            for (Map.Entry<Monomial, Long> a : terms.entrySet()) {
                for (Map.Entry<Monomial, Long> b : other.terms.entrySet()) {
                    Monomial m = a.getKey().mul(b.getKey());
                    long prod = Math.multiplyExact(a.getValue(), b.getValue());
                    long sum = Math.addExact(out.getOrDefault(m, 0L), prod);
                    if (sum == 0L) {
                        out.remove(m);
                    } else {
                        out.put(m, sum);
                    }
                }
            }
            return new Poly(out);
        }

        Poly floorDiv(Poly den) {
            if (den.isZero()) {
                throw new ArithmeticException("Division by zero in tensor dimension");
            }
            if (isZero()) {
                return ZERO;
            }
            if (den.isConstant()) {
                long k = den.constantTerm();
                if (k == 1L) {
                    return this;
                }
                if (isConstant()) {
                    return constant(Math.floorDiv(constantTerm(), k));
                }
                if (k > 0L) {
                    // Split off every term whose coefficient is an exact multiple of k:
                    // (q * k + r) / k = q + r / k (exact for positive k!).
                    TreeMap<Monomial, Long> quot = new TreeMap<>();
                    TreeMap<Monomial, Long> rem = new TreeMap<>();
                    for (Map.Entry<Monomial, Long> e : terms.entrySet()) {
                        long c = e.getValue();
                        long q = Math.floorDiv(c, k);
                        long r = Math.floorMod(c, k);
                        if (q != 0L && (r == 0L || e.getKey().isOne())) {
                            quot.put(e.getKey(), q);
                            if (r != 0L) {
                                rem.put(e.getKey(), r);
                            }
                        } else {
                            rem.put(e.getKey(), c);
                        }
                    }
                    Poly qPoly = new Poly(quot);
                    if (rem.isEmpty()) {
                        return qPoly;
                    }
                    Poly rPoly = new Poly(rem);
                    return qPoly.add(atom(new Atom.DivAtom(rPoly, den)));
                }
            }
            // Exact single-monomial denominator cancellation: (a * m) / (c * m) when all terms
            // share m.
            if (den.terms.size() == 1) {
                Map.Entry<Monomial, Long> de = den.terms.firstEntry();
                long dc = de.getValue();
                Monomial dm = de.getKey();
                if (dc > 0L
                        && terms.entrySet().stream()
                                .allMatch(e ->
                                        e.getKey().divisibleBy(dm) && e.getValue() % dc == 0L)) {
                    TreeMap<Monomial, Long> out = new TreeMap<>();
                    for (Map.Entry<Monomial, Long> e : terms.entrySet()) {
                        out.put(e.getKey().divBy(dm), e.getValue() / dc);
                    }
                    return new Poly(out);
                }
            }
            if (this.equals(den)) {
                return constant(1L);
            }
            return atom(new Atom.DivAtom(this, den));
        }

        DimExpr toDimExpr() {
            if (terms.isEmpty()) {
                return new DimExpr.Const(0L);
            }
            List<Map.Entry<Monomial, Long>> pos = new ArrayList<>();
            List<Map.Entry<Monomial, Long>> neg = new ArrayList<>();
            for (Map.Entry<Monomial, Long> e : terms.entrySet()) {
                if (e.getValue() >= 0L) {
                    pos.add(e);
                } else {
                    neg.add(e);
                }
            }
            pos.sort(Comparator.comparing(e -> e.getKey().isOne()));
            neg.sort(Comparator.comparing(e -> e.getKey().isOne()));
            DimExpr acc = null;
            for (Map.Entry<Monomial, Long> e : pos) {
                DimExpr term = termToDimExpr(e.getKey(), e.getValue());
                acc = acc == null ? term : new DimExpr.Add(acc, term);
            }
            for (Map.Entry<Monomial, Long> e : neg) {
                long abs = Math.abs(e.getValue());
                DimExpr term = termToDimExpr(e.getKey(), abs);
                acc =
                        acc == null
                                ? new DimExpr.Sub(new DimExpr.Const(0L), term)
                                : new DimExpr.Sub(acc, term);
            }
            return acc;
        }

        private static DimExpr termToDimExpr(Monomial m, long coeff) {
            if (m.isOne()) {
                return new DimExpr.Const(coeff);
            }
            DimExpr acc = coeff == 1L ? null : new DimExpr.Const(coeff);
            for (Map.Entry<Atom, Integer> e : m.powers.entrySet()) {
                DimExpr base =
                        switch (e.getKey()) {
                            case Atom.VarAtom va -> new DimExpr.Var(va.var());
                            case Atom.PathAtom pa -> pa.path();
                            case Atom.DivAtom da ->
                                    new DimExpr.Div(da.num().toDimExpr(), da.den().toDimExpr());
                        };
                for (int p = 0; p < e.getValue(); p++) {
                    acc = acc == null ? base : new DimExpr.Mul(acc, base);
                }
            }
            return acc;
        }

        @Override
        public int compareTo(Poly o) {
            int sz = Integer.compare(terms.size(), o.terms.size());
            if (sz != 0) return sz;
            var it1 = terms.entrySet().iterator();
            var it2 = o.terms.entrySet().iterator();
            while (it1.hasNext()) {
                var e1 = it1.next();
                var e2 = it2.next();
                int c = e1.getKey().compareTo(e2.getKey());
                if (c != 0) return c;
                c = Long.compare(e1.getValue(), e2.getValue());
                if (c != 0) return c;
            }
            return 0;
        }

        @Override
        public boolean equals(Object o) {
            return this == o || (o instanceof Poly p && terms.equals(p.terms));
        }

        @Override
        public int hashCode() {
            return terms.hashCode();
        }
    }

    private static String pathSortKey(DimExpr.Path p) {
        String rootKey =
                switch (p.root()) {
                    case TensorShape.DimRoot.Local l -> "L:" + l.name();
                    case TensorShape.DimRoot.Param pr -> "P:" + pr.index();
                    case TensorShape.DimRoot.This th -> "T:" + th.typeId();
                    case TensorShape.DimRoot.ModuleDef md ->
                            "M:" + md.moduleKey() + ":" + md.name();
                };
        return p.fields().isEmpty() ? rootKey : rootKey + "." + String.join(".", p.fields());
    }

    private static Poly normalize(DimExpr expr) {
        return switch (expr) {
            case DimExpr.Const c -> Poly.constant(c.value());
            case DimExpr.Var v ->
                    Poly.atom(new Atom.VarAtom(v.var(), v.var().name() + "#" + v.var().index()));
            case DimExpr.Path p -> Poly.atom(new Atom.PathAtom(p, pathSortKey(p)));
            case DimExpr.Add a -> normalize(a.left()).add(normalize(a.right()));
            case DimExpr.Sub s -> normalize(s.left()).sub(normalize(s.right()));
            case DimExpr.Mul m -> normalize(m.left()).mul(normalize(m.right()));
            case DimExpr.Div d -> normalize(d.left()).floorDiv(normalize(d.right()));
            case DimExpr.Dyn ignored ->
                    throw new IllegalStateException("Cannot normalize dynamic dimension");
        };
    }

    // ---------------------------------------------------------------- Layer 2: Scoped E-graph

    private static boolean areEquivalentInEGraph(
            DimExpr a, DimExpr b, Poly pa, Poly pb, List<DimConstraint> constraints) {
        EGraph eg = new EGraph();
        Map<TypeVar, String> varSyms = new HashMap<>();
        Map<DimExpr.Path, String> pathSyms = new HashMap<>();
        int idA = intern(eg, a, varSyms, pathSyms);
        int idB = intern(eg, b, varSyms, pathSyms);
        int idPa = intern(eg, pa.toDimExpr(), varSyms, pathSyms);
        int idPb = intern(eg, pb.toDimExpr(), varSyms, pathSyms);
        eg.union(idA, idPa);
        eg.union(idB, idPb);
        for (DimConstraint c : constraints) {
            if (c.left().hasDyn() || c.right().hasDyn()) {
                continue;
            }
            int l = intern(eg, c.left(), varSyms, pathSyms);
            int r = intern(eg, c.right(), varSyms, pathSyms);
            eg.union(l, r);
            try {
                int lp = intern(eg, normalize(c.left()).toDimExpr(), varSyms, pathSyms);
                int rp = intern(eg, normalize(c.right()).toDimExpr(), varSyms, pathSyms);
                eg.union(l, lp);
                eg.union(r, rp);
                eg.union(lp, rp);
            } catch (ArithmeticException ignored) {
                // ignore malformed constraint normalization
            }
        }
        eg.saturate(DIM_RULES, MAX_EGRAPH_ITERS, MAX_EGRAPH_NODES);
        return eg.areEquivalent(idA, idB);
    }

    private static int intern(
            EGraph eg,
            DimExpr expr,
            Map<TypeVar, String> varSyms,
            Map<DimExpr.Path, String> pathSyms) {
        return switch (expr) {
            case DimExpr.Const c -> eg.add(ENode.constVal(c.value(), PrimitiveKind.LONG));
            case DimExpr.Var v -> {
                String sym =
                        varSyms.computeIfAbsent(
                                v.var(), k -> "dim$" + varSyms.size() + "$" + k.name());
                yield eg.add(ENode.opaque(sym, PrimitiveKind.LONG));
            }
            case DimExpr.Path p -> {
                String sym =
                        pathSyms.computeIfAbsent(
                                p, k -> "pdim$" + pathSyms.size() + "$" + k.format());
                yield eg.add(ENode.opaque(sym, PrimitiveKind.LONG));
            }
            case DimExpr.Add a ->
                    eg.add(
                            ENode.binary(
                                    ENode.Op.ADD,
                                    PrimitiveKind.LONG,
                                    intern(eg, a.left(), varSyms, pathSyms),
                                    intern(eg, a.right(), varSyms, pathSyms)));
            case DimExpr.Sub s ->
                    eg.add(
                            ENode.binary(
                                    ENode.Op.SUB,
                                    PrimitiveKind.LONG,
                                    intern(eg, s.left(), varSyms, pathSyms),
                                    intern(eg, s.right(), varSyms, pathSyms)));
            case DimExpr.Mul m ->
                    eg.add(
                            ENode.binary(
                                    ENode.Op.MUL,
                                    PrimitiveKind.LONG,
                                    intern(eg, m.left(), varSyms, pathSyms),
                                    intern(eg, m.right(), varSyms, pathSyms)));
            case DimExpr.Div d ->
                    eg.add(
                            ENode.binary(
                                    ENode.Op.FLOOR_DIV,
                                    PrimitiveKind.LONG,
                                    intern(eg, d.left(), varSyms, pathSyms),
                                    intern(eg, d.right(), varSyms, pathSyms)));
            case DimExpr.Dyn ignored -> eg.add(ENode.opaque("dyn$", PrimitiveKind.LONG));
        };
    }

    private static final List<EGraphView.RewriteRule> DIM_RULES =
            List.of(
                    // Commutativity: a + b = b + a; a * b = b * a
                    (eg, cid, node, out) -> {
                        if ((node.op() == ENode.Op.ADD || node.op() == ENode.Op.MUL)
                                && node.child(0) != node.child(1)) {
                            out.addAndUnion(
                                    cid,
                                    ENode.binary(
                                            node.op(),
                                            PrimitiveKind.LONG,
                                            node.child(1),
                                            node.child(0)));
                        }
                    },
                    // Associativity: (a op b) op c <-> a op (b op c) for ADD and MUL
                    (eg, cid, node, out) -> {
                        if (node.op() != ENode.Op.ADD && node.op() != ENode.Op.MUL) {
                            return;
                        }
                        ENode.Op op = node.op();
                        for (ENode left : eg.nodesIn(node.child(0))) {
                            if (left.op() == op) {
                                int bc =
                                        eg.addHelper(
                                                ENode.binary(
                                                        op,
                                                        PrimitiveKind.LONG,
                                                        left.child(1),
                                                        node.child(1)));
                                out.addAndUnion(
                                        cid,
                                        ENode.binary(op, PrimitiveKind.LONG, left.child(0), bc));
                            }
                        }
                        for (ENode right : eg.nodesIn(node.child(1))) {
                            if (right.op() == op) {
                                int ab =
                                        eg.addHelper(
                                                ENode.binary(
                                                        op,
                                                        PrimitiveKind.LONG,
                                                        node.child(0),
                                                        right.child(0)));
                                out.addAndUnion(
                                        cid,
                                        ENode.binary(op, PrimitiveKind.LONG, ab, right.child(1)));
                            }
                        }
                    },
                    // Distributivity: a * (b + c) = a * b + a * c
                    (eg, cid, node, out) -> {
                        if (node.op() == ENode.Op.MUL) {
                            int a = node.child(0);
                            for (ENode rhs : eg.nodesIn(node.child(1))) {
                                if (rhs.op() == ENode.Op.ADD || rhs.op() == ENode.Op.SUB) {
                                    int ab =
                                            eg.addHelper(
                                                    ENode.binary(
                                                            ENode.Op.MUL,
                                                            PrimitiveKind.LONG,
                                                            a,
                                                            rhs.child(0)));
                                    int ac =
                                            eg.addHelper(
                                                    ENode.binary(
                                                            ENode.Op.MUL,
                                                            PrimitiveKind.LONG,
                                                            a,
                                                            rhs.child(1)));
                                    out.addAndUnion(
                                            cid,
                                            ENode.binary(rhs.op(), PrimitiveKind.LONG, ab, ac));
                                }
                            }
                        }
                    },
                    // Identities and cancellations: +0, *1, *0, (a+b)-b=a, (a-b)+b=a, (a*b)/b=a
                    (eg, cid, node, out) -> {
                        if (node.op() == ENode.Op.ADD) {
                            ENode c0 = eg.constantOf(node.child(0));
                            ENode c1 = eg.constantOf(node.child(1));
                            if (c0 != null && Long.valueOf(0L).equals(c0.asIntegralLong())) {
                                out.union(cid, node.child(1));
                            }
                            if (c1 != null && Long.valueOf(0L).equals(c1.asIntegralLong())) {
                                out.union(cid, node.child(0));
                            }
                            for (ENode left : eg.nodesIn(node.child(0))) {
                                if (left.op() == ENode.Op.SUB
                                        && eg.find(left.child(1)) == eg.find(node.child(1))) {
                                    out.union(cid, left.child(0));
                                }
                            }
                        } else if (node.op() == ENode.Op.SUB) {
                            if (eg.find(node.child(0)) == eg.find(node.child(1))) {
                                out.addAndUnion(cid, ENode.constVal(0L, PrimitiveKind.LONG));
                            }
                            for (ENode left : eg.nodesIn(node.child(0))) {
                                if (left.op() == ENode.Op.ADD
                                        && eg.find(left.child(1)) == eg.find(node.child(1))) {
                                    out.union(cid, left.child(0));
                                }
                            }
                        } else if (node.op() == ENode.Op.MUL) {
                            ENode c0 = eg.constantOf(node.child(0));
                            ENode c1 = eg.constantOf(node.child(1));
                            if (c0 != null && Long.valueOf(1L).equals(c0.asIntegralLong())) {
                                out.union(cid, node.child(1));
                            }
                            if (c1 != null && Long.valueOf(1L).equals(c1.asIntegralLong())) {
                                out.union(cid, node.child(0));
                            }
                            if ((c0 != null && Long.valueOf(0L).equals(c0.asIntegralLong()))
                                    || (c1 != null
                                            && Long.valueOf(0L).equals(c1.asIntegralLong()))) {
                                out.addAndUnion(cid, ENode.constVal(0L, PrimitiveKind.LONG));
                            }
                        } else if (node.op() == ENode.Op.FLOOR_DIV) {
                            ENode c1 = eg.constantOf(node.child(1));
                            if (c1 != null && Long.valueOf(1L).equals(c1.asIntegralLong())) {
                                out.union(cid, node.child(0));
                            }
                            for (ENode num : eg.nodesIn(node.child(0))) {
                                if (num.op() == ENode.Op.MUL) {
                                    if (eg.find(num.child(1)) == eg.find(node.child(1))) {
                                        out.union(cid, num.child(0));
                                    } else if (eg.find(num.child(0)) == eg.find(node.child(1))) {
                                        out.union(cid, num.child(1));
                                    }
                                }
                            }
                        }
                    });
}
