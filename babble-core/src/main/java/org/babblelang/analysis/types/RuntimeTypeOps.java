package org.babblelang.analysis.types;

import java.lang.reflect.Modifier;
import java.util.Collection;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.IntersectionType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.runtime.jvm.Range;

/**
 * Erased runtime inhabitation overlap ({@link #overlapsErased}), directional {@code as} castability
 * ({@link #canCast}), erased/covariant narrowing checks, and {@code is} target
 * narrowing/subtraction ({@code BIP053-D5}, {@code BIP098-D4}).
 */
public final class RuntimeTypeOps {
    private RuntimeTypeOps() {}

    private static boolean isErasedSubtype(Type from, Type to) {
        if (to == Type.ANY) {
            return true;
        }
        if (from instanceof InstanceType f && to instanceof InstanceType t) {
            return TypeProjections.isSubtype(f.descriptor(), t.descriptor());
        }
        if (from instanceof InstanceType f && to instanceof JavaInstanceType t) {
            return TypeProjections.implementsJava(f.descriptor(), t.type());
        }
        if (to instanceof JavaInstanceType t) {
            Class<?> fc = JavaTypeBridge.javaClassOf(from);
            return fc != null && t.type().isAssignableFrom(fc);
        }
        if (to instanceof Type.Array t) {
            return t.shape().isDefault1D()
                    && from instanceof Type.Array a
                    && a.isRank1()
                    && SubtypingDerivation.jvmArrayAssignable(a.element(), t.element());
        }
        return false;
    }

    static boolean overlapsErased(TypeAlgebra algebra, Type a, Type b) {
        if (a == Type.ERROR
                || b == Type.ERROR
                || a == Type.NOTHING
                || b == Type.NOTHING
                || a.equals(b)) {
            return true;
        }
        if (a == Type.NULL || b == Type.NULL) {
            return TypeAlgebra.canBeNull(a) && TypeAlgebra.canBeNull(b);
        }
        if ((a instanceof FunctionType || a instanceof Type.Overloaded)
                && (b instanceof FunctionType || b instanceof Type.Overloaded)) {
            return true;
        }
        if (a instanceof TypeVar
                || b instanceof TypeVar
                || a == Type.ANY
                || b == Type.ANY
                || Type.isParallelMarker(a)
                || Type.isParallelMarker(b)) {
            return true;
        }
        if (a instanceof Type.Union u) {
            return u.members().stream().anyMatch(m -> overlapsErased(algebra, m, b));
        }
        if (b instanceof Type.Union u) {
            return u.members().stream().anyMatch(m -> overlapsErased(algebra, a, m));
        }
        if (a instanceof IntersectionType i) {
            return i.members().stream().allMatch(m -> overlapsErased(algebra, m, b));
        }
        if (b instanceof IntersectionType i) {
            return i.members().stream().allMatch(m -> overlapsErased(algebra, a, m));
        }
        if (a instanceof TupleType ta && b instanceof TupleType tb) {
            return TuplePackAlgebra.overlapsErasedTuple(algebra, ta, tb);
        }
        if (a instanceof Type.Tensor ta && b instanceof Type.Tensor tb) {
            return !TensorTypeAlgebra.areDisjoint(ta, tb);
        }
        Boolean scalarOverlap = BoundedScalarAlgebra.overlapsErasedScalar(a, b);
        if (scalarOverlap != null) {
            return scalarOverlap;
        }
        if (a instanceof Type.Slice sa && b instanceof Type.Slice sb) {
            if (TensorTypeAlgebra.areSeqShapesDisjoint(sa.shape(), sb.shape())) {
                return false;
            }
            return overlapsErased(
                    algebra,
                    new Type.Array(sa.element(), sa.elementCapability()),
                    new Type.Array(sb.element(), sb.elementCapability()));
        }
        if (a instanceof Type.Array aa && b instanceof Type.Array ba) {
            if (TensorTypeAlgebra.areSeqShapesDisjoint(aa.shape(), ba.shape())) {
                return false;
            }
            Type ae = aa.element();
            Type be = ba.element();
            if (Type.isPrimitiveScalar(ae) || Type.isPrimitiveScalar(be)) {
                return Type.unrefined(ae).equals(Type.unrefined(be));
            }
            Type aBase = Type.withoutNull(ae);
            Type bBase = Type.withoutNull(be);
            if (aBase == Type.NOTHING || bBase == Type.NOTHING) {
                return true;
            }
            return overlapsErased(algebra, aBase, bBase);
        }
        if (algebra.runtimeSubtype(a, b)
                || algebra.runtimeSubtype(b, a)
                || isErasedSubtype(a, b)
                || isErasedSubtype(b, a)) {
            return true;
        }
        if (a instanceof InstanceType f && b instanceof InstanceType t) {
            return f.descriptor().isInterface() && t.descriptor().isInterface();
        }
        if (a instanceof InstanceType f && b instanceof JavaInstanceType t) {
            return f.descriptor().isInterface() && t.type().isInterface();
        }
        if (a instanceof JavaInstanceType f && b instanceof InstanceType t) {
            return f.type().isInterface() && t.descriptor().isInterface();
        }
        Class<?> ca = JavaTypeBridge.javaClassOf(a);
        Class<?> cb = JavaTypeBridge.javaClassOf(b);
        if (ca != null && cb != null) {
            if ((Range.class.isAssignableFrom(ca) && Collection.class.isAssignableFrom(cb))
                    || (Range.class.isAssignableFrom(cb)
                            && Collection.class.isAssignableFrom(ca))) {
                return false;
            }
            return (ca.isInterface() && cb.isInterface())
                    || (ca.isInterface() && !Modifier.isFinal(cb.getModifiers()))
                    || (cb.isInterface() && !Modifier.isFinal(ca.getModifiers()));
        }
        return false;
    }

    static boolean canCast(TypeAlgebra algebra, Type from, Type to) {
        if (from == Type.ERROR || to == Type.ERROR || from == Type.NOTHING) {
            return true;
        }
        if (from instanceof Type.Union union) {
            return union.members().stream().anyMatch(member -> canCast(algebra, member, to));
        }
        if (to instanceof Type.Union union) {
            return union.members().stream().anyMatch(member -> canCast(algebra, from, member));
        }
        if (from instanceof IntersectionType intersection) {
            return intersection.members().stream().allMatch(member -> canCast(algebra, member, to));
        }
        if (to instanceof IntersectionType intersection) {
            if (TypeProjections.isCallable(from)) {
                return JavaTypeBridge.resolveJavaSam(intersection)
                                instanceof JavaTypeBridge.JavaSamResolution.Valid
                        && algebra.assignable(from, intersection);
            }
            return intersection.members().stream()
                    .allMatch(member -> canCast(algebra, from, member));
        }
        if (from == Type.NULL || to == Type.NULL) {
            return from == to || Type.isParallelMarker(from);
        }
        if (from instanceof TypeVar || to instanceof TypeVar || from == Type.ANY) {
            return true;
        }
        if (to == Type.ANY) {
            return !(from instanceof JavaInstanceType fj
                    && JavaInteropPort.current().violatesAnyCuratedSupertypeEffects(fj.type()));
        }
        if (Type.isNumericScalar(from) && Type.isNumericScalar(to)) {
            return Type.isWideningNumeric(from, to);
        }
        if (((from instanceof Type.Array || from instanceof Type.Slice)
                        && to instanceof Type.Tensor)
                || (from instanceof Type.Tensor
                        && (to instanceof Type.Array || to instanceof Type.Slice))) {
            return false;
        }
        if (from instanceof JavaInstanceType fj
                && to instanceof JavaInstanceType tj
                && JavaInteropPort.current().violatesSupertypeEffects(fj.type(), tj.type())) {
            return false;
        }
        return algebra.assignable(from, to)
                || algebra.assignable(to, from)
                || overlapsErased(algebra, from, to);
    }

    static boolean isErasedOrCovariantNarrow(TypeAlgebra algebra, Type current, Type target) {
        if (current == null || target == null) {
            return false;
        }
        if (!isErasedOrCovariantNarrowTarget(target)) {
            return false;
        }
        for (Type member : SubtypingDerivation.alternatives(current)) {
            if (member == Type.NULL) {
                continue;
            }
            if (!algebra.runtimeSubtype(member, target)
                    && overlapsErased(algebra, member, target)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isErasedOrCovariantNarrowTarget(Type target) {
        if (target == null) {
            return false;
        }
        Type base = Type.withoutNull(target);
        if (base instanceof Type.Union u) {
            for (Type m : u.members()) {
                if (isErasedOrCovariantNarrowTarget(m)) {
                    return true;
                }
            }
            return false;
        }
        if (base instanceof IntersectionType inter) {
            for (Type m : inter.members()) {
                if (isErasedOrCovariantNarrowTarget(m)) {
                    return true;
                }
            }
            return false;
        }
        if (base instanceof Type.Array arr) {
            return isErasedSeqElement(arr.element());
        }
        if (base instanceof Type.Slice sl) {
            return isErasedSeqElement(sl.element());
        }
        if (base instanceof InstanceType inst
                && (!inst.typeArguments().isEmpty()
                        || OpenCollectionCapRules.hasOpenCollectionSupertype(inst))) {
            return true;
        }
        if (base instanceof JavaInstanceType ji && !ji.typeArguments().isEmpty()) {
            return true;
        }
        return false;
    }

    private static boolean isErasedSeqElement(Type elem) {
        if (Type.isPrimitiveScalar(elem)) {
            return false;
        }
        Type elemBase = Type.withoutNull(elem);
        return !(Type.containsNull(elem) && Type.isPrimitiveScalar(elemBase));
    }

    public static boolean isArrayTypeErasedAtRuntime(Type.Array array) {
        Type elem = array.element();
        if (Type.isPrimitiveScalar(elem)) {
            return false;
        }
        Type base = Type.withoutNull(elem);
        if (Type.containsNull(elem) && Type.isPrimitiveScalar(base)) {
            return false;
        }
        if (!Type.containsNull(elem)) {
            return true;
        }
        if (base instanceof JavaInstanceType ji) {
            for (Type arg : ji.typeArguments()) {
                if (!Type.NULLABLE_ANY.equals(arg)) {
                    return true;
                }
            }
            return false;
        }
        if (base instanceof Type.Array inner) {
            return isArrayTypeErasedAtRuntime(inner);
        }
        return base != Type.STRING && base != Type.ANY;
    }

    public static java.util.List<Type> flattenCatchUnion(Type target) {
        if (target instanceof Type.Union u) {
            java.util.List<Type> out = new java.util.ArrayList<>();
            for (Type m : u.members()) {
                out.addAll(flattenCatchUnion(m));
            }
            return out;
        }
        return java.util.List.of(target);
    }

    public static boolean mayBeJavaError(Type type) {
        if (type instanceof org.babblelang.analysis.model.TypeVar tv) {
            return mayBeJavaError(tv.effectiveBound());
        }
        if (type instanceof JavaInstanceType ji) {
            return Error.class.isAssignableFrom(ji.type())
                    || ji.type().isAssignableFrom(Error.class);
        }
        if (type instanceof Type.Union u) {
            for (Type m : u.members()) {
                if (mayBeJavaError(m)) {
                    return true;
                }
            }
        }
        if (type instanceof IntersectionType inter) {
            for (Type m : inter.members()) {
                if (mayBeJavaError(m)) {
                    return true;
                }
            }
        }
        return false;
    }
}
