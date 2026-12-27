package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.types.TypeAlgebra;
import org.babblelang.ast.AstNode;

/**
 * Persistent lexical occurrence-typing environment ({@code BIP010} §4.4, {@code BIP077-D2}, {@code
 * BIP079-D6}): wraps an immutable map of narrowed types for local declarations and immutable {@code
 * def} field chains ({@link PathKey}) plus flow-sensitive dimension equality constraints, with
 * algebraic {@link Refinement} combinators and explicit {@link #evict}, {@link #evictAll}, and
 * {@link #enterCallable} barriers.
 */
final class TypeEnv {
    static final TypeEnv EMPTY = new TypeEnv(Collections.emptyMap(), List.of());

    /**
     * Occurrence-typing key: either a bare local declaration ({@code fields} empty) or a field
     * chain {@code root.f1.f2...} ({@code BIP077-D2}, {@code BIP099-D5}). Uses identity equality on
     * {@code root} and value equality on {@code fields}; {@code hasVarStep} marks Tier-2
     * mutable-field chains subject to flow-sensitive eviction on field writes and mutating calls.
     */
    record PathKey(AstNode root, List<String> fields, boolean hasVarStep) {
        static PathKey ofDecl(AstNode root) {
            return new PathKey(root, List.of(), false);
        }

        static PathKey ofFields(AstNode root, List<String> fields) {
            return ofFields(root, fields, false);
        }

        static PathKey ofFields(AstNode root, List<String> fields, boolean hasVarStep) {
            return new PathKey(
                    root, fields.isEmpty() ? List.of() : List.copyOf(fields), hasVarStep);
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

    record Refinement(
            Map<PathKey, Type> whenTrue,
            Map<PathKey, Type> whenFalse,
            List<DimConstraint> whenTrueDims,
            List<DimConstraint> whenFalseDims) {
        static final Refinement EMPTY = new Refinement(Map.of(), Map.of(), List.of(), List.of());

        Refinement(Map<PathKey, Type> whenTrue, Map<PathKey, Type> whenFalse) {
            this(whenTrue, whenFalse, List.of(), List.of());
        }

        Refinement withDims(List<DimConstraint> trueDims, List<DimConstraint> falseDims) {
            return new Refinement(
                    whenTrue,
                    whenFalse,
                    concat(whenTrueDims, trueDims),
                    concat(whenFalseDims, falseDims));
        }

        Refinement invert() {
            return new Refinement(whenFalse, whenTrue, whenFalseDims, whenTrueDims);
        }

        Refinement and(Refinement other, java.util.function.BinaryOperator<Type> combiner) {
            return new Refinement(
                    merge(whenTrue, other.whenTrue, combiner),
                    Map.of(),
                    concat(whenTrueDims, other.whenTrueDims),
                    List.of());
        }

        Refinement or(Refinement other, java.util.function.BinaryOperator<Type> combiner) {
            return new Refinement(
                    Map.of(),
                    merge(whenFalse, other.whenFalse, combiner),
                    List.of(),
                    concat(whenFalseDims, other.whenFalseDims));
        }

        Refinement without(Set<AstNode> excluded) {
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
            return new Refinement(nextTrue, nextFalse, whenTrueDims, whenFalseDims);
        }

        Refinement withoutVarField(String fieldName) {
            if (fieldName == null || (whenTrue.isEmpty() && whenFalse.isEmpty())) {
                return this;
            }
            Map<PathKey, Type> nextTrue = stripVarField(whenTrue, fieldName);
            Map<PathKey, Type> nextFalse = stripVarField(whenFalse, fieldName);
            if (nextTrue == whenTrue && nextFalse == whenFalse) {
                return this;
            }
            return new Refinement(nextTrue, nextFalse, whenTrueDims, whenFalseDims);
        }

        Refinement withoutAllVarFields() {
            if (whenTrue.isEmpty() && whenFalse.isEmpty()) {
                return this;
            }
            Map<PathKey, Type> nextTrue = stripAllVarFields(whenTrue);
            Map<PathKey, Type> nextFalse = stripAllVarFields(whenFalse);
            if (nextTrue == whenTrue && nextFalse == whenFalse) {
                return this;
            }
            return new Refinement(nextTrue, nextFalse, whenTrueDims, whenFalseDims);
        }

        private static Map<PathKey, Type> stripVarField(Map<PathKey, Type> map, String fieldName) {
            if (map.isEmpty()) {
                return map;
            }
            Map<PathKey, Type> copy = null;
            for (PathKey key : map.keySet()) {
                if (key.hasVarStep() && key.fields().contains(fieldName)) {
                    if (copy == null) {
                        copy = new HashMap<>(map);
                    }
                    copy.remove(key);
                }
            }
            return copy == null
                    ? map
                    : (copy.isEmpty() ? Map.of() : Collections.unmodifiableMap(copy));
        }

        private static Map<PathKey, Type> stripAllVarFields(Map<PathKey, Type> map) {
            if (map.isEmpty()) {
                return map;
            }
            Map<PathKey, Type> copy = null;
            for (PathKey key : map.keySet()) {
                if (key.hasVarStep()) {
                    if (copy == null) {
                        copy = new HashMap<>(map);
                    }
                    copy.remove(key);
                }
            }
            return copy == null
                    ? map
                    : (copy.isEmpty() ? Map.of() : Collections.unmodifiableMap(copy));
        }

        private static List<DimConstraint> concat(List<DimConstraint> a, List<DimConstraint> b) {
            if (a == null || a.isEmpty()) {
                return b == null || b.isEmpty() ? List.of() : b;
            }
            if (b == null || b.isEmpty()) {
                return a;
            }
            List<DimConstraint> out = new ArrayList<>(a.size() + b.size());
            out.addAll(a);
            out.addAll(b);
            return Collections.unmodifiableList(out);
        }

        private static Map<PathKey, Type> strip(Map<PathKey, Type> map, Set<AstNode> excluded) {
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
    private final List<DimConstraint> dimConstraints;

    private TypeEnv(Map<PathKey, Type> narrowings, List<DimConstraint> dimConstraints) {
        this.narrowings = narrowings;
        this.dimConstraints = dimConstraints;
    }

    boolean isEmpty() {
        return narrowings.isEmpty() && dimConstraints.isEmpty();
    }

    List<DimConstraint> dimConstraints() {
        return dimConstraints;
    }

    Type lookup(AstNode declaration) {
        return narrowings.isEmpty() ? null : narrowings.get(PathKey.ofDecl(declaration));
    }

    Type lookup(PathKey key) {
        return narrowings.isEmpty() ? null : narrowings.get(key);
    }

    TypeEnv apply(Map<PathKey, Type> refinements) {
        return apply(refinements, List.of());
    }

    TypeEnv apply(Map<PathKey, Type> refinements, List<DimConstraint> addedDims) {
        boolean hasTypes = refinements != null && !refinements.isEmpty();
        boolean hasDims = addedDims != null && !addedDims.isEmpty();
        if (!hasTypes && !hasDims) {
            return this;
        }
        Map<PathKey, Type> nextTypes = narrowings;
        if (hasTypes) {
            Map<PathKey, Type> copy = new HashMap<>(narrowings);
            copy.putAll(refinements);
            nextTypes = Collections.unmodifiableMap(copy);
        }
        List<DimConstraint> nextDims = dimConstraints;
        if (hasDims) {
            List<DimConstraint> copy = new ArrayList<>(dimConstraints.size() + addedDims.size());
            copy.addAll(dimConstraints);
            copy.addAll(addedDims);
            nextDims = Collections.unmodifiableList(copy);
        }
        return new TypeEnv(nextTypes, nextDims);
    }

    TypeEnv evict(AstNode declaration) {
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
        return next.isEmpty() && dimConstraints.isEmpty()
                ? EMPTY
                : new TypeEnv(Collections.unmodifiableMap(next), dimConstraints);
    }

    TypeEnv evictAll(Set<AstNode> declarations) {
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
        return next.isEmpty() && dimConstraints.isEmpty()
                ? EMPTY
                : new TypeEnv(Collections.unmodifiableMap(next), dimConstraints);
    }

    boolean hasVarFieldNarrowings() {
        for (PathKey key : narrowings.keySet()) {
            if (key.hasVarStep()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Evicts every Tier-2 {@code var}-field chain mentioning {@code fieldName} ({@code BIP099-D5}).
     */
    TypeEnv evictVarField(String fieldName) {
        if (fieldName == null || narrowings.isEmpty()) {
            return this;
        }
        boolean changed = false;
        Map<PathKey, Type> next = null;
        for (PathKey key : narrowings.keySet()) {
            if (key.hasVarStep() && key.fields().contains(fieldName)) {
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
        return next.isEmpty() && dimConstraints.isEmpty()
                ? EMPTY
                : new TypeEnv(Collections.unmodifiableMap(next), dimConstraints);
    }

    /** Evicts all Tier-2 {@code var}-field chains ({@code BIP099-D5}). */
    TypeEnv evictAllVarFields() {
        if (narrowings.isEmpty()) {
            return this;
        }
        boolean changed = false;
        Map<PathKey, Type> next = null;
        for (PathKey key : narrowings.keySet()) {
            if (key.hasVarStep()) {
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
        return next.isEmpty() && dimConstraints.isEmpty()
                ? EMPTY
                : new TypeEnv(Collections.unmodifiableMap(next), dimConstraints);
    }

    TypeEnv enterCallable() {
        if (narrowings.isEmpty()) {
            return this;
        }
        boolean changed = false;
        Map<PathKey, Type> next = null;
        for (PathKey key : narrowings.keySet()) {
            if (ScopeAnalysis.isVar(key.root()) || key.hasVarStep()) {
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
        return next.isEmpty() && dimConstraints.isEmpty()
                ? EMPTY
                : new TypeEnv(Collections.unmodifiableMap(next), dimConstraints);
    }

    /**
     * Joins two post-branch environments: evicts any key whose narrowing was killed or replaced by
     * a type no longer subsumed by {@code base}'s narrowing in either branch.
     */
    static TypeEnv joinBranches(
            TypeEnv base, TypeEnv branchA, TypeEnv branchB, TypeAlgebra algebra) {
        if (base.narrowings.isEmpty()) {
            return base.dimConstraints.isEmpty()
                    ? EMPTY
                    : new TypeEnv(Map.of(), base.dimConstraints);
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
        return joined.isEmpty() && base.dimConstraints.isEmpty()
                ? EMPTY
                : new TypeEnv(Collections.unmodifiableMap(joined), base.dimConstraints);
    }
}
