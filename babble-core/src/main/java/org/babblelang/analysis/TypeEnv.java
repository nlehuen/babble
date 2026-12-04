package org.babblelang.analysis;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.model.Type;

/**
 * Persistent lexical occurrence-typing environment ({@code
 * docs/design/bip010_type-checker-simplification.md} §4.4): wraps an immutable map of narrowed
 * types for local {@code def} and parameter declarations, with algebraic {@link Refinement}
 * combinators and explicit {@link #evict}, {@link #evictAll}, and {@link #enterCallable} barriers.
 */
final class TypeEnv {
    static final TypeEnv EMPTY = new TypeEnv(Collections.emptyMap());

    record Refinement(
            Map<ParserRuleContext, Type> whenTrue, Map<ParserRuleContext, Type> whenFalse) {
        static final Refinement EMPTY = new Refinement(Map.of(), Map.of());

        Refinement invert() {
            return new Refinement(whenFalse, whenTrue);
        }

        Refinement and(Refinement other, java.util.function.BinaryOperator<Type> combiner) {
            return new Refinement(merge(whenTrue, other.whenTrue, combiner), Map.of());
        }

        Refinement or(Refinement other, java.util.function.BinaryOperator<Type> combiner) {
            return new Refinement(Map.of(), merge(whenFalse, other.whenFalse, combiner));
        }

        Refinement without(Set<ParserRuleContext> excluded) {
            if (excluded == null
                    || excluded.isEmpty()
                    || (whenTrue.isEmpty() && whenFalse.isEmpty())) {
                return this;
            }
            Map<ParserRuleContext, Type> nextTrue = strip(whenTrue, excluded);
            Map<ParserRuleContext, Type> nextFalse = strip(whenFalse, excluded);
            if (nextTrue == whenTrue && nextFalse == whenFalse) {
                return this;
            }
            return new Refinement(nextTrue, nextFalse);
        }

        private static Map<ParserRuleContext, Type> strip(
                Map<ParserRuleContext, Type> map, Set<ParserRuleContext> excluded) {
            if (map.isEmpty()) {
                return map;
            }
            Map<ParserRuleContext, Type> copy = null;
            for (ParserRuleContext decl : map.keySet()) {
                if (excluded.contains(decl)) {
                    if (copy == null) {
                        copy = new IdentityHashMap<>(map);
                    }
                    copy.remove(decl);
                }
            }
            if (copy == null) {
                return map;
            }
            return copy.isEmpty() ? Map.of() : Collections.unmodifiableMap(copy);
        }

        private static Map<ParserRuleContext, Type> merge(
                Map<ParserRuleContext, Type> a,
                Map<ParserRuleContext, Type> b,
                java.util.function.BinaryOperator<Type> combiner) {
            if (a.isEmpty()) {
                return b;
            }
            if (b.isEmpty()) {
                return a;
            }
            Map<ParserRuleContext, Type> merged = new IdentityHashMap<>(a);
            for (Map.Entry<ParserRuleContext, Type> entry : b.entrySet()) {
                merged.merge(entry.getKey(), entry.getValue(), combiner);
            }
            return Collections.unmodifiableMap(merged);
        }
    }

    private final Map<ParserRuleContext, Type> narrowings;

    private TypeEnv(Map<ParserRuleContext, Type> narrowings) {
        this.narrowings = narrowings;
    }

    Type lookup(ParserRuleContext declaration) {
        return narrowings.get(declaration);
    }

    TypeEnv apply(Map<ParserRuleContext, Type> refinements) {
        if (refinements == null || refinements.isEmpty()) {
            return this;
        }
        Map<ParserRuleContext, Type> next = new IdentityHashMap<>(narrowings);
        next.putAll(refinements);
        return new TypeEnv(Collections.unmodifiableMap(next));
    }

    TypeEnv evict(ParserRuleContext declaration) {
        if (declaration == null || !narrowings.containsKey(declaration)) {
            return this;
        }
        Map<ParserRuleContext, Type> next = new IdentityHashMap<>(narrowings);
        next.remove(declaration);
        return next.isEmpty() ? EMPTY : new TypeEnv(Collections.unmodifiableMap(next));
    }

    TypeEnv evictAll(Set<ParserRuleContext> declarations) {
        if (narrowings.isEmpty() || declarations == null || declarations.isEmpty()) {
            return this;
        }
        boolean changed = false;
        Map<ParserRuleContext, Type> next = null;
        for (ParserRuleContext decl : narrowings.keySet()) {
            if (declarations.contains(decl)) {
                if (!changed) {
                    next = new IdentityHashMap<>(narrowings);
                    changed = true;
                }
                next.remove(decl);
            }
        }
        if (!changed) {
            return this;
        }
        return next.isEmpty() ? EMPTY : new TypeEnv(Collections.unmodifiableMap(next));
    }

    TypeEnv enterCallable() {
        if (narrowings.isEmpty()) {
            return this;
        }
        boolean changed = false;
        Map<ParserRuleContext, Type> next = null;
        for (ParserRuleContext decl : narrowings.keySet()) {
            if (ScopeAnalysis.isVar(decl)) {
                if (!changed) {
                    next = new IdentityHashMap<>(narrowings);
                    changed = true;
                }
                next.remove(decl);
            }
        }
        if (!changed) {
            return this;
        }
        return next.isEmpty() ? EMPTY : new TypeEnv(Collections.unmodifiableMap(next));
    }

    /**
     * Joins two post-branch environments: evicts any declaration whose narrowing was killed or
     * replaced by a type no longer subsumed by {@code base}'s narrowing in either branch.
     */
    static TypeEnv joinBranches(
            TypeEnv base, TypeEnv branchA, TypeEnv branchB, TypeAlgebra algebra) {
        if (base.narrowings.isEmpty()) {
            return EMPTY;
        }
        Map<ParserRuleContext, Type> joined = null;
        for (Map.Entry<ParserRuleContext, Type> entry : base.narrowings.entrySet()) {
            ParserRuleContext decl = entry.getKey();
            Type baseType = entry.getValue();
            Type typeA = branchA.narrowings.get(decl);
            Type typeB = branchB.narrowings.get(decl);
            boolean keepA =
                    typeA != null && (typeA.equals(baseType) || algebra.subtype(typeA, baseType));
            boolean keepB =
                    typeB != null && (typeB.equals(baseType) || algebra.subtype(typeB, baseType));
            if (!keepA || !keepB) {
                if (joined == null) {
                    joined = new IdentityHashMap<>(base.narrowings);
                }
                joined.remove(decl);
            }
        }
        if (joined == null) {
            return base;
        }
        return joined.isEmpty() ? EMPTY : new TypeEnv(Collections.unmodifiableMap(joined));
    }
}
