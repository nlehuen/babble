package org.babblelang.analysis;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.model.Type;

/**
 * Persistent lexical occurrence-typing environment ({@code BIP010} §4.4, {@code BIP077-D2}): wraps
 * an immutable map of narrowed types for local declarations and immutable {@code def} field chains
 * ({@link PathKey}), with algebraic {@link Refinement} combinators and explicit {@link #evict},
 * {@link #evictAll}, and {@link #enterCallable} barriers.
 */
final class TypeEnv {
    static final TypeEnv EMPTY = new TypeEnv(Collections.emptyMap());

    /**
     * Occurrence-typing key: either a bare local declaration ({@code fields} empty) or an immutable
     * {@code def} field chain {@code root.f1.f2...} ({@code BIP077-D2}). Uses identity equality on
     * {@code root} and value equality on {@code fields}.
     */
    record PathKey(ParserRuleContext root, List<String> fields) {
        static PathKey ofDecl(ParserRuleContext root) {
            return new PathKey(root, List.of());
        }

        static PathKey ofFields(ParserRuleContext root, List<String> fields) {
            return new PathKey(root, fields.isEmpty() ? List.of() : List.copyOf(fields));
        }

        boolean isBareDecl() {
            return fields.isEmpty();
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof PathKey other
                    && this.root == other.root
                    && this.fields.equals(other.fields);
        }

        @Override
        public int hashCode() {
            return 31 * System.identityHashCode(root) + fields.hashCode();
        }
    }

    record Refinement(Map<PathKey, Type> whenTrue, Map<PathKey, Type> whenFalse) {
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
            Map<PathKey, Type> nextTrue = strip(whenTrue, excluded);
            Map<PathKey, Type> nextFalse = strip(whenFalse, excluded);
            if (nextTrue == whenTrue && nextFalse == whenFalse) {
                return this;
            }
            return new Refinement(nextTrue, nextFalse);
        }

        private static Map<PathKey, Type> strip(
                Map<PathKey, Type> map, Set<ParserRuleContext> excluded) {
            if (map.isEmpty()) {
                return map;
            }
            Map<PathKey, Type> copy = null;
            for (PathKey key : map.keySet()) {
                if (excluded.contains(key.root())) {
                    if (copy == null) {
                        copy = new HashMap<>(map);
                    }
                    copy.remove(key);
                }
            }
            if (copy == null) {
                return map;
            }
            return copy.isEmpty() ? Map.of() : Collections.unmodifiableMap(copy);
        }

        private static Map<PathKey, Type> merge(
                Map<PathKey, Type> a,
                Map<PathKey, Type> b,
                java.util.function.BinaryOperator<Type> combiner) {
            if (a.isEmpty()) {
                return b;
            }
            if (b.isEmpty()) {
                return a;
            }
            Map<PathKey, Type> merged = new HashMap<>(a);
            for (Map.Entry<PathKey, Type> entry : b.entrySet()) {
                merged.merge(entry.getKey(), entry.getValue(), combiner);
            }
            return Collections.unmodifiableMap(merged);
        }
    }

    private final Map<PathKey, Type> narrowings;

    private TypeEnv(Map<PathKey, Type> narrowings) {
        this.narrowings = narrowings;
    }

    boolean isEmpty() {
        return narrowings.isEmpty();
    }

    Type lookup(ParserRuleContext declaration) {
        return narrowings.isEmpty() ? null : narrowings.get(PathKey.ofDecl(declaration));
    }

    Type lookup(PathKey key) {
        return narrowings.isEmpty() ? null : narrowings.get(key);
    }

    TypeEnv apply(Map<PathKey, Type> refinements) {
        if (refinements == null || refinements.isEmpty()) {
            return this;
        }
        Map<PathKey, Type> next = new HashMap<>(narrowings);
        next.putAll(refinements);
        return new TypeEnv(Collections.unmodifiableMap(next));
    }

    TypeEnv evict(ParserRuleContext declaration) {
        if (declaration == null || narrowings.isEmpty()) {
            return this;
        }
        boolean changed = false;
        Map<PathKey, Type> next = null;
        for (PathKey key : narrowings.keySet()) {
            if (key.root() == declaration) {
                if (!changed) {
                    next = new HashMap<>(narrowings);
                    changed = true;
                }
                next.remove(key);
            }
        }
        if (!changed) {
            return this;
        }
        return next.isEmpty() ? EMPTY : new TypeEnv(Collections.unmodifiableMap(next));
    }

    TypeEnv evictAll(Set<ParserRuleContext> declarations) {
        if (narrowings.isEmpty() || declarations == null || declarations.isEmpty()) {
            return this;
        }
        boolean changed = false;
        Map<PathKey, Type> next = null;
        for (PathKey key : narrowings.keySet()) {
            if (declarations.contains(key.root())) {
                if (!changed) {
                    next = new HashMap<>(narrowings);
                    changed = true;
                }
                next.remove(key);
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
        Map<PathKey, Type> next = null;
        for (PathKey key : narrowings.keySet()) {
            if (ScopeAnalysis.isVar(key.root())) {
                if (!changed) {
                    next = new HashMap<>(narrowings);
                    changed = true;
                }
                next.remove(key);
            }
        }
        if (!changed) {
            return this;
        }
        return next.isEmpty() ? EMPTY : new TypeEnv(Collections.unmodifiableMap(next));
    }

    /**
     * Joins two post-branch environments: evicts any key whose narrowing was killed or replaced by
     * a type no longer subsumed by {@code base}'s narrowing in either branch.
     */
    static TypeEnv joinBranches(
            TypeEnv base, TypeEnv branchA, TypeEnv branchB, TypeAlgebra algebra) {
        if (base.narrowings.isEmpty()) {
            return EMPTY;
        }
        Map<PathKey, Type> joined = null;
        for (Map.Entry<PathKey, Type> entry : base.narrowings.entrySet()) {
            PathKey key = entry.getKey();
            Type baseType = entry.getValue();
            Type typeA = branchA.narrowings.get(key);
            Type typeB = branchB.narrowings.get(key);
            boolean keepA =
                    typeA != null && (typeA.equals(baseType) || algebra.subtype(typeA, baseType));
            boolean keepB =
                    typeB != null && (typeB.equals(baseType) || algebra.subtype(typeB, baseType));
            if (!keepA || !keepB) {
                if (joined == null) {
                    joined = new HashMap<>(base.narrowings);
                }
                joined.remove(key);
            }
        }
        if (joined == null) {
            return base;
        }
        return joined.isEmpty() ? EMPTY : new TypeEnv(Collections.unmodifiableMap(joined));
    }
}
