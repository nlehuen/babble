package org.babblelang.analysis.types;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeVar;

/**
 * The bounds a call-site relation puts on the type variables it solves, with lazy lower-bound
 * joining ({@code [Par20]}, {@code [XCJO26]}).
 *
 * <p>Its whole state is one immutable {@link Bounds} value: abandoning a speculative branch
 * (right-union members, left-intersection members, overload alternatives, candidate signatures)
 * restores the value saved before it, so no failed branch can leave a bound behind. Only {@link
 * TypeAlgebra}'s choice combinator saves and restores it. A relation that fails without
 * backtracking keeps the bounds it reached, which callers read as hints.
 */
public final class ConstraintStore {
    /** A deferred compound dimension unification equation (e.g. {@code H * D == 12}). */
    public record DimEquation(DimExpr target, DimExpr actual) {}

    /** An immutable snapshot of every bound (maps and lists are never mutated once published). */
    public record Bounds(
            Map<TypeVar, Type> lowers,
            Map<TypeVar, List<Type>> uppers,
            Set<TypeVar> dynCaptured,
            String dynConflictName,
            List<DimEquation> deferredDimEqs) {
        public static final Bounds EMPTY =
                new Bounds(Map.of(), Map.of(), Set.of(), null, List.of());

        public Bounds withLower(TypeVar tv, Type lower) {
            Map<TypeVar, Type> next = new HashMap<>(lowers);
            next.put(tv, lower);
            return new Bounds(
                    Map.copyOf(next), uppers, dynCaptured, dynConflictName, deferredDimEqs);
        }

        public Bounds withUpper(TypeVar tv, Type upper) {
            List<Type> list = new ArrayList<>(uppers.getOrDefault(tv, List.of()));
            list.add(upper);
            Map<TypeVar, List<Type>> next = new HashMap<>(uppers);
            next.put(tv, List.copyOf(list));
            return new Bounds(
                    lowers, Map.copyOf(next), dynCaptured, dynConflictName, deferredDimEqs);
        }

        public Bounds withDynCaptured(TypeVar tv) {
            Set<TypeVar> next = new java.util.HashSet<>(dynCaptured);
            next.add(tv);
            return new Bounds(lowers, uppers, Set.copyOf(next), dynConflictName, deferredDimEqs);
        }

        public Bounds withDynConflict(String name) {
            return dynConflictName != null
                    ? this
                    : new Bounds(lowers, uppers, dynCaptured, name, deferredDimEqs);
        }

        public Bounds withDeferredDimEq(DimEquation eq) {
            List<DimEquation> next = new ArrayList<>(deferredDimEqs);
            next.add(eq);
            return new Bounds(lowers, uppers, dynCaptured, dynConflictName, List.copyOf(next));
        }
    }

    private final TypeAlgebra algebra;
    private final Set<TypeVar> solving;
    private final boolean allowNumericWidening;
    private Bounds bounds = Bounds.EMPTY;

    public ConstraintStore(
            TypeAlgebra algebra, Set<TypeVar> solving, boolean allowNumericWidening) {
        this.algebra = algebra;
        this.solving = solving;
        this.allowNumericWidening = allowNumericWidening;
    }

    public Set<TypeVar> solving() {
        return solving;
    }

    /** Whether {@code type} is one of the variables this store solves. */
    public boolean isSolving(Type type) {
        return type instanceof TypeVar tv && solving.contains(tv);
    }

    /** Whether {@code type} mentions a variable this store solves. */
    public boolean mentionsSolving(Type type) {
        return Type.anyMatch(type, this::isSolving);
    }

    /** The current snapshot, for {@link TypeAlgebra}'s choice combinator only. */
    public Bounds bounds() {
        return bounds;
    }

    /** Restores a snapshot taken by {@link #bounds()}, for the choice combinator only. */
    public void restore(Bounds saved) {
        bounds = saved;
    }

    /**
     * Adds {@code bound} to the lower bound of {@code tv} (joined with the previous one), then
     * checks it against every upper bound; the joined bound stays even when the check fails.
     */
    public boolean addLower(TypeVar tv, Type bound) {
        Type prev = bounds.lowers().get(tv);
        Type next;
        if (prev == null) {
            next = bound;
        } else {
            next =
                    allowNumericWidening
                            ? algebra.join(prev, bound)
                            : (prev.equals(bound) ? prev : Type.union(prev, bound));
            if (next == null) {
                return false;
            }
        }
        bounds = bounds.withLower(tv, next);
        for (Type upper : uppers(tv)) {
            if (!algebra.assignable(next, upper)) {
                return false;
            }
        }
        return true;
    }

    /** Adds an upper bound to {@code tv}, then checks the lower bound against it. */
    public boolean addUpper(TypeVar tv, Type bound) {
        bounds = bounds.withUpper(tv, bound);
        Type low = bounds.lowers().get(tv);
        return low == null || algebra.assignable(low, bound);
    }

    /**
     * Sets an exact binding for a {@code dim} or {@code shape} solving variable ({@code BIP033}).
     */
    public boolean setExact(TypeVar tv, Type exact) {
        bounds = bounds.withLower(tv, exact);
        return true;
    }

    public boolean isDynCaptured(TypeVar tv) {
        return bounds.dynCaptured().contains(tv);
    }

    public void markDynCaptured(TypeVar tv) {
        bounds = bounds.withDynCaptured(tv);
    }

    public void recordDynConflict(String dimName) {
        bounds = bounds.withDynConflict(dimName);
    }

    public String dynConflictName() {
        return bounds.dynConflictName();
    }

    public void addDeferredDimEq(DimExpr target, DimExpr actual) {
        bounds = bounds.withDeferredDimEq(new DimEquation(target, actual));
    }

    public List<DimEquation> deferredDimEqs() {
        return bounds.deferredDimEqs();
    }

    public Type lower(TypeVar tv) {
        return bounds.lowers().get(tv);
    }

    /**
     * The current solution of {@code tv}: its lower bound, else its first upper bound, else null.
     */
    public Type solution(TypeVar tv) {
        Type lower = lower(tv);
        if (lower != null) {
            return lower;
        }
        List<Type> list = uppers(tv);
        return list.isEmpty() ? null : list.get(0);
    }

    public List<Type> uppers(TypeVar tv) {
        return bounds.uppers().getOrDefault(tv, List.of());
    }
}
