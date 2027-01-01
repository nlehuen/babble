package org.babblelang.analysis.types;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.IntersectionType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.common.ClassShape;
import org.babblelang.runtime.jvm.Range;

/**
 * The algebra of {@link Type}s ({@code BIP010} §4.1, {@code BIP098-D4}), bound to the {@link Env}
 * of one analysis and delegating cleanly to four cohesive engines: {@link SubtypingDerivation},
 * {@link RuntimeTypeOps}, {@link TypeJoins}, and {@link TypeProjections}.
 */
public final class TypeAlgebra {
    public enum RelateMode {
        /**
         * Top-level value flow: allows {@code int -> double} widening and Function/SAM subtyping.
         */
        ASSIGNABLE,
        /**
         * Container type arguments and Function returns: forbids {@code int -> double}, keeps
         * Function/SAM subtyping.
         */
        SUBTYPE,
        /**
         * Runtime representation ({@code narrowTarget}/{@code subtractType}/{@code
         * overlapsErased}): no widening or Function/SAM variance.
         */
        RUNTIME_EXACT,
        /** Exact type-argument matching inside invariant generics. */
        INVARIANT_ARG
    }

    /** What the algebra needs from the analysis it serves. */
    public interface Env {
        List<TypeVar> typeParameters(TypeDescriptor node);

        Type parentType(TypeDescriptor node, int index);

        FunctionType samFunctionType(JavaInstanceType java);

        boolean checkingEffects();

        boolean callableSatisfies(Type from, FunctionType target);

        boolean isDeeplyImmutable(Type type);

        default boolean isSend(Type type) {
            return false;
        }

        default boolean isSync(Type type) {
            return false;
        }

        default List<TensorShape.DimConstraint> activeDimConstraints() {
            return List.of();
        }

        default void derived(FunctionType from, FunctionType to) {}

        default boolean isBabbleParamCovariant(
                TypeDescriptor node, int paramIndex, boolean readOnly) {
            return readOnly || node.kind == ClassShape.Kind.VALUE_CLASS;
        }

        /** Whether a read-only {@code node} hands out mutable values of its type parameter. */
        default boolean exposesMutableParam(TypeDescriptor node, int paramIndex) {
            return false;
        }

        default List<FunctionType> callableSignatures(Type from) {
            return null;
        }

        default boolean isJavaParamCovariant(Class<?> raw, int paramIndex, boolean readOnly) {
            return readOnly || raw == java.util.Optional.class || raw == Range.class;
        }
    }

    public record BadArraySubstitution(
            TypeVar cause, Type.Array patternArray, Type substitutedElement) {
        public String message() {
            return "Type error: type argument "
                    + substitutedElement
                    + " cannot be a primitive in "
                    + patternArray;
        }
    }

    final Env env;

    public TypeAlgebra(Env env) {
        this.env = env;
    }

    public boolean isDeeplyImmutable(Type type) {
        return env.isDeeplyImmutable(type);
    }

    public List<TensorShape.DimConstraint> activeDimConstraints() {
        return env.activeDimConstraints();
    }

    public boolean isBabbleParamReadOnlyCovariant(TypeDescriptor node, int paramIndex) {
        return env.isBabbleParamCovariant(node, paramIndex, true);
    }

    public boolean isJavaParamReadOnlyCovariant(Class<?> raw, int paramIndex) {
        return env.isJavaParamCovariant(raw, paramIndex, true);
    }

    public ConstraintStore store(Set<TypeVar> solving, boolean allowNumericWidening) {
        return new ConstraintStore(this, solving, allowNumericWidening);
    }

    // ---------------------------------------------------------------- Subtyping & Coercion

    public boolean assignable(Type from, Type to) {
        return new SubtypingDerivation(this, null)
                        .rel(from, to, RelateMode.ASSIGNABLE, false, false)
                != null;
    }

    public boolean borrowAssignable(Type from, Type to) {
        return new SubtypingDerivation(this, null).rel(from, to, RelateMode.ASSIGNABLE, true, false)
                != null;
    }

    public boolean subtype(Type from, Type to) {
        return new SubtypingDerivation(this, null).rel(from, to, RelateMode.SUBTYPE, false, false)
                != null;
    }

    public boolean runtimeSubtype(Type from, Type to) {
        return new SubtypingDerivation(this, null)
                        .rel(from, to, RelateMode.RUNTIME_EXACT, false, false)
                != null;
    }

    public boolean relate(Type sub, Type sup, RelateMode mode, ConstraintStore store) {
        return relate(sub, sup, mode, store, false, false);
    }

    public boolean relate(
            Type sub, Type sup, RelateMode mode, ConstraintStore store, boolean borrowCovariant) {
        return relate(sub, sup, mode, store, borrowCovariant, false);
    }

    public boolean relate(
            Type sub,
            Type sup,
            RelateMode mode,
            ConstraintStore store,
            boolean borrowCovariant,
            boolean waiveArrayNullness) {
        return new SubtypingDerivation(this, store)
                        .rel(sub, sup, mode, borrowCovariant, waiveArrayNullness)
                != null;
    }

    public Coercion coercion(Type from, Type to) {
        if (from == null || to == null) {
            return null;
        }
        Coercion c =
                new SubtypingDerivation(this, null)
                        .rel(from, to, RelateMode.ASSIGNABLE, false, false);
        return c != null
                ? c
                : new SubtypingDerivation(this, null)
                        .rel(from, to, RelateMode.ASSIGNABLE, true, false);
    }

    public int wideningRank(Type from, Type to) {
        Coercion c = coercion(from, to);
        return c == null ? -1 : Coercion.wideningRank(c);
    }

    public boolean needsNumericWidening(Type from, Type to) {
        return wideningRank(from, to) >= 0;
    }

    public boolean needsDoubleWidening(Type from, Type to) {
        return wideningRank(from, to) == 5;
    }

    public boolean alwaysIs(Type from, Type to) {
        return from != Type.ERROR
                && to != Type.ERROR
                && from != Type.NOTHING
                && from != Type.NULL
                && new SubtypingDerivation(this, null)
                                .rel(from, to, RelateMode.ASSIGNABLE, false, false)
                        instanceof Coercion.Identity;
    }

    public static boolean mayContainBabbleCallable(Type type) {
        if (type == null || type == Type.ERROR || type == Type.NOTHING) {
            return false;
        }
        if (isCallable(type) || type == Type.ANY) {
            return true;
        }
        if (type instanceof Type.Union union) {
            return union.members().stream().anyMatch(TypeAlgebra::mayContainBabbleCallable);
        }
        return false;
    }

    public boolean assignableIgnoringEffects(FunctionType from, FunctionType to) {
        return functionRelates(from, to, false);
    }

    public boolean functionRelates(FunctionType from, FunctionType to, boolean withEffects) {
        return new SubtypingDerivation(this, null).functionRelates(from, to, withEffects);
    }

    public static Type distribute(IntersectionType intersection) {
        return SubtypingDerivation.distribute(intersection);
    }

    public static List<Type> alternatives(Type type) {
        return SubtypingDerivation.alternatives(type);
    }

    public static boolean isInterfaceLike(Type type) {
        return SubtypingDerivation.isInterfaceLike(type);
    }

    public static boolean isErasedToObjectArray(Type base) {
        return SubtypingDerivation.isErasedToObjectArray(base);
    }

    public static boolean isReifiableArrayElement(Type base) {
        return SubtypingDerivation.isReifiableArrayElement(base);
    }

    public static boolean jvmArrayAssignable(Type srcElem, Type tgtElem) {
        return SubtypingDerivation.jvmArrayAssignable(srcElem, tgtElem);
    }

    // ---------------------------------------------------------------- Runtime Tags & Narrowing

    public boolean overlapsErased(Type a, Type b) {
        return RuntimeTypeOps.overlapsErased(this, a, b);
    }

    public boolean canCast(Type from, Type to) {
        return RuntimeTypeOps.canCast(this, from, to);
    }

    public boolean isErasedOrCovariantNarrow(Type current, Type target) {
        return RuntimeTypeOps.isErasedOrCovariantNarrow(this, current, target);
    }

    public Type narrowTarget(Type current, Type target) {
        return BoundedScalarAlgebra.narrowTarget(this, current, target);
    }

    public Type subtractType(Type current, Type target) {
        return BoundedScalarAlgebra.subtractType(this, current, target);
    }

    // ---------------------------------------------------------------- Joins

    public Type join(Type a, Type b) {
        return TypeJoins.join(this, a, b);
    }

    public Type reassignmentJoin(Type current, Type value) {
        return TypeJoins.reassignmentJoin(this, current, value);
    }

    // ---------------------------------------------------------------- Generics & Projections

    public Map<TypeVar, Type> instanceEnv(InstanceType instance) {
        return TypeProjections.instanceEnv(env, instance);
    }

    public Type substitute(Type type, Map<TypeVar, Type> bindings) {
        return TypeProjections.substitute(this, type, bindings);
    }

    public Type projectToBabble(InstanceType source, TypeDescriptor targetNode) {
        return TypeProjections.projectToBabble(this, source, targetNode);
    }

    public Type projectToJava(Type source, Class<?> targetClass) {
        return TypeProjections.projectToJava(this, source, targetClass);
    }

    public static boolean isCallable(Type type) {
        return TypeProjections.isCallable(type);
    }

    public static int singleNumericRank(Type type) {
        return TypeProjections.singleNumericRank(type);
    }

    public static boolean canBeNull(Type type) {
        return TypeProjections.canBeNull(type);
    }

    public static boolean containsFunction(Type type) {
        return TypeProjections.containsFunction(type);
    }

    public static boolean isSubtype(TypeDescriptor node, TypeDescriptor target) {
        return TypeProjections.isSubtype(node, target);
    }

    public BadArraySubstitution findPrimitiveArraySubstitution(
            Type pattern, Map<TypeVar, Type> env) {
        return TypeProjections.findPrimitiveArraySubstitution(this, pattern, env);
    }

    public static boolean implementsJava(TypeDescriptor node, Class<?> java) {
        return TypeProjections.implementsJava(node, java);
    }
}
