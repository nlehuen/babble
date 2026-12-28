package org.babblelang.analysis.types;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.runtime.jvm.Range;

/**
 * AST-free value-equality and Java-collection-equality domain overlap predicates ({@code
 * BIP066-I1}).
 *
 * <p>Models Babble's two distinct runtime equality relations:
 *
 * <ul>
 *   <li>{@link #overlapsValue}: Babble scalar and structural {@code ==} / {@code !=} ({@code
 *       Operators.equal}) and {@code match} value/relational patterns—cross-numeric scalars overlap
 *       each other, {@code null} overlaps only nullable/type-variable domains, and parameterized
 *       containers require overlapping element/key-value domains when {@link #overlapsEquality} is
 *       queried.
 *   <li>{@link #overlapsJavaEquality}: {@code Collection.contains}, {@code List.indexOf}, {@code
 *       Map.get}, and {@code Range.contains}—boxed Java {@code Object.equals}, under which distinct
 *       numeric scalar types (e.g. {@code int} vs. {@code long}) never hold equal boxed instances.
 * </ul>
 */
public final class ValueEqualityOverlap {
    private ValueEqualityOverlap() {}

    /** Overlap predicate for {@code match} value and {@code ==}/{@code !=} relational patterns. */
    public static boolean overlapsValue(TypeAlgebra algebra, Type a, Type b) {
        if (isErrorOrNothing(a) || isErrorOrNothing(b)) {
            return true;
        }
        if (a == Type.NULL) {
            return canEqualNull(b);
        }
        if (b == Type.NULL) {
            return canEqualNull(a);
        }
        for (Type am : Type.membersOf(a)) {
            for (Type bm : Type.membersOf(b)) {
                if (am == Type.NULL && bm == Type.NULL) {
                    return true;
                }
                if (am == Type.NULL || bm == Type.NULL) {
                    continue;
                }
                if (isNumericDomain(am) && isNumericDomain(bm)) {
                    return true;
                }
                JavaInstanceType ca = projectContentCollection(algebra, am);
                JavaInstanceType cb = projectContentCollection(algebra, bm);
                if (ca != null && cb != null) {
                    if (parameterizedContainersOverlap(algebra, ca, cb)) {
                        return true;
                    }
                    continue;
                }
                if (algebra.overlapsErased(am, bm)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Overlap predicate for binary {@code ==} and {@code !=} ({@code BIP066-I1}, {@code E0234}):
     * refines {@link #overlapsValue} by also checking parameterized Java container type arguments
     * ({@code List}, {@code Set}, {@code Map}, {@code Map.Entry}, {@code Optional}, {@code Range})
     * so comparing {@code list of int == list of string} is rejected.
     */
    public static boolean overlapsEquality(TypeAlgebra algebra, Type a, Type b) {
        if (isErrorOrNothing(a) || isErrorOrNothing(b)) {
            return true;
        }
        if (a == Type.NULL) {
            return canEqualNull(b);
        }
        if (b == Type.NULL) {
            return canEqualNull(a);
        }
        for (Type am : Type.membersOf(a)) {
            for (Type bm : Type.membersOf(b)) {
                if (am == Type.NULL && bm == Type.NULL) {
                    return true;
                }
                if (am == Type.NULL || bm == Type.NULL) {
                    continue;
                }
                if (overlapsSingleEquality(algebra, am, bm)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean overlapsSingleEquality(TypeAlgebra algebra, Type am, Type bm) {
        if (isNumericDomain(am) && isNumericDomain(bm)) {
            return true;
        }
        if (am == Type.ANY || bm == Type.ANY || am instanceof TypeVar || bm instanceof TypeVar) {
            return true;
        }
        if (am instanceof TupleType ta && bm instanceof TupleType tb) {
            return tuplesOverlapEquality(algebra, ta, tb);
        }
        JavaInstanceType ca = projectContentCollection(algebra, am);
        JavaInstanceType cb = projectContentCollection(algebra, bm);
        if (ca != null && cb != null) {
            return parameterizedContainersOverlap(algebra, ca, cb);
        }
        if (!algebra.overlapsErased(am, bm)) {
            return false;
        }
        if (am instanceof Type.Array aa && bm instanceof Type.Array ba) {
            return overlapsJavaEquality(algebra, aa.element(), ba.element());
        }
        if (am instanceof Type.Slice sa && bm instanceof Type.Slice sb) {
            return overlapsJavaEquality(algebra, sa.element(), sb.element());
        }
        if (am instanceof JavaInstanceType ja && bm instanceof JavaInstanceType jb) {
            return parameterizedContainersOverlap(algebra, ja, jb);
        }
        return true;
    }

    private static final List<Class<?>> CONTENT_INTERFACES =
            List.of(
                    SortedSet.class,
                    Set.class,
                    List.class,
                    SortedMap.class,
                    Map.class,
                    Map.Entry.class);

    private static JavaInstanceType projectContentCollection(TypeAlgebra algebra, Type t) {
        if (t instanceof JavaInstanceType ji) {
            for (Class<?> iface : CONTENT_INTERFACES) {
                if (iface.isAssignableFrom(ji.type())) {
                    return ji;
                }
            }
            return null;
        }
        for (Class<?> iface : CONTENT_INTERFACES) {
            Type proj = algebra.projectToJava(t, iface);
            if (proj instanceof JavaInstanceType ji) {
                return ji;
            }
        }
        return null;
    }

    private static boolean tuplesOverlapEquality(TypeAlgebra algebra, TupleType ta, TupleType tb) {
        if (!ta.isConcrete() || !tb.isConcrete()) {
            int prefix = 0;
            while (prefix < ta.elements().size()
                    && prefix < tb.elements().size()
                    && !ta.elements().get(prefix).spread()
                    && !tb.elements().get(prefix).spread()) {
                if (!overlapsEquality(
                        algebra,
                        ta.elements().get(prefix).type(),
                        tb.elements().get(prefix).type())) {
                    return false;
                }
                prefix++;
            }
            return true;
        }
        if (ta.size() != tb.size()) {
            return false;
        }
        for (int i = 0; i < ta.size(); i++) {
            if (!overlapsEquality(
                    algebra, ta.elements().get(i).type(), tb.elements().get(i).type())) {
                return false;
            }
        }
        return true;
    }

    private static boolean parameterizedContainersOverlap(
            TypeAlgebra algebra, JavaInstanceType ja, JavaInstanceType jb) {
        if (Map.class.isAssignableFrom(ja.type()) && Map.class.isAssignableFrom(jb.type())) {
            Type pa = algebra.projectToJava(ja, Map.class);
            Type pb = algebra.projectToJava(jb, Map.class);
            if (pa instanceof JavaInstanceType ma
                    && pb instanceof JavaInstanceType mb
                    && ma.typeArguments().size() == 2
                    && mb.typeArguments().size() == 2) {
                return overlapsJavaEquality(
                                algebra, ma.typeArguments().get(0), mb.typeArguments().get(0))
                        && overlapsJavaEquality(
                                algebra, ma.typeArguments().get(1), mb.typeArguments().get(1));
            }
        }
        if (Map.Entry.class.isAssignableFrom(ja.type())
                && Map.Entry.class.isAssignableFrom(jb.type())) {
            Type pa = algebra.projectToJava(ja, Map.Entry.class);
            Type pb = algebra.projectToJava(jb, Map.Entry.class);
            if (pa instanceof JavaInstanceType ea
                    && pb instanceof JavaInstanceType eb
                    && ea.typeArguments().size() == 2
                    && eb.typeArguments().size() == 2) {
                return overlapsJavaEquality(
                                algebra, ea.typeArguments().get(0), eb.typeArguments().get(0))
                        && overlapsJavaEquality(
                                algebra, ea.typeArguments().get(1), eb.typeArguments().get(1));
            }
        }
        for (Class<?> unary : List.of(List.class, Set.class, Optional.class, Range.class)) {
            if (unary.isAssignableFrom(ja.type()) && unary.isAssignableFrom(jb.type())) {
                Type pa = algebra.projectToJava(ja, unary);
                Type pb = algebra.projectToJava(jb, unary);
                if (pa instanceof JavaInstanceType ua
                        && pb instanceof JavaInstanceType ub
                        && ua.typeArguments().size() == 1
                        && ub.typeArguments().size() == 1) {
                    return overlapsJavaEquality(
                            algebra, ua.typeArguments().get(0), ub.typeArguments().get(0));
                }
            }
        }
        if (Collection.class.isAssignableFrom(ja.type())
                && Collection.class.isAssignableFrom(jb.type())) {
            if ((List.class.isAssignableFrom(ja.type()) && Set.class.isAssignableFrom(jb.type()))
                    || (Set.class.isAssignableFrom(ja.type())
                            && List.class.isAssignableFrom(jb.type()))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Overlap predicate for containers using boxed Java {@code Object.equals} ({@code
     * Collection.contains}, {@code List.indexOf}, {@code Map.get}, {@code Range.contains}).
     */
    public static boolean overlapsJavaEquality(TypeAlgebra algebra, Type a, Type b) {
        if (isErrorOrNothing(a) || isErrorOrNothing(b)) {
            return true;
        }
        if (a == Type.NULL) {
            return canEqualNull(b);
        }
        if (b == Type.NULL) {
            return canEqualNull(a);
        }
        for (Type am : Type.membersOf(a)) {
            for (Type bm : Type.membersOf(b)) {
                if (am == Type.NULL && bm == Type.NULL) {
                    return true;
                }
                if (am == Type.NULL || bm == Type.NULL) {
                    continue;
                }
                if (Type.isNumericScalar(am) && Type.isNumericScalar(bm)) {
                    // Boxed equality needs the same scalar kind; scalar bounds (BIP047-I6) are
                    // inferred, so bound-only disjointness stays silent.
                    if (Type.unrefined(am).equals(Type.unrefined(bm))) {
                        return true;
                    }
                } else if (overlapsSingleEquality(algebra, am, bm)) {
                    return true;
                }
            }
        }
        return false;
    }

    public static boolean canEqualNull(Type type) {
        if (type == null || isErrorOrNothing(type)) {
            return true;
        }
        return TypeAlgebra.canBeNull(type);
    }

    private static boolean isErrorOrNothing(Type type) {
        return type == null || type == Type.ERROR || type == Type.NOTHING;
    }

    private static boolean isNumericDomain(Type type) {
        return Type.isNumericScalar(type)
                || (type instanceof JavaInstanceType ji
                        && Number.class.isAssignableFrom(ji.type()));
    }
}
