package org.babblelang.analysis.types;

import java.lang.reflect.TypeVariable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.IntersectionType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.JavaMethodType;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.runtime.jvm.Range;

/**
 * AST-free generic type substitution, Babble/Java supertype projections, and structural type
 * predicates extracted from {@link TypeAlgebra} ({@code BIP098-D4}).
 */
final class TypeProjections {
    private TypeProjections() {}

    static Map<TypeVar, Type> instanceEnv(TypeAlgebra.Env env, InstanceType instance) {
        List<TypeVar> params = env.typeParameters(instance.descriptor());
        List<Type> args = instance.typeArguments();
        if (params.isEmpty() || args.isEmpty()) {
            return Map.of();
        }
        Map<TypeVar, Type> bindings = new HashMap<>(params.size());
        for (int i = 0; i < Math.min(params.size(), args.size()); i++) {
            bindings.put(params.get(i), args.get(i));
        }
        return bindings;
    }

    static Type substitute(TypeAlgebra algebra, Type type, Map<TypeVar, Type> bindings) {
        if (type == null || bindings.isEmpty()) {
            return type;
        }
        return Type.mapTypes(
                type,
                t -> {
                    if (t instanceof TypeVar tv) {
                        return bindings.getOrDefault(tv, tv);
                    }
                    if (t instanceof TupleType tup) {
                        return TuplePackAlgebra.substituteTuple(algebra, tup, bindings);
                    }
                    if (t instanceof FunctionType fn) {
                        Map<TypeVar, Type> active = bindings;
                        if (!fn.typeParameters().isEmpty()) {
                            active = new HashMap<>(bindings);
                            fn.typeParameters().forEach(active::remove);
                            if (active.isEmpty()) {
                                return fn;
                            }
                        }
                        List<CallableParam> params =
                                TuplePackAlgebra.substituteFunctionParams(algebra, fn, active);
                        FunctionType substituted =
                                new FunctionType(
                                        fn.typeParameters(),
                                        params,
                                        substitute(algebra, fn.result(), active),
                                        fn.returnCapability(),
                                        fn.effects(),
                                        fn.forwardedEffectParams(),
                                        fn.capturedCallings());
                        algebra.env.derived(fn, substituted);
                        return substituted;
                    }
                    return null;
                });
    }

    static Type projectToBabble(
            TypeAlgebra algebra, InstanceType source, TypeDescriptor targetNode) {
        if (source.descriptor() == targetNode) {
            return source;
        }
        Map<TypeVar, Type> bindings = instanceEnv(algebra.env, source);
        Map<TypeVar, Capability> capBindings = instanceCapEnv(algebra.env, source);
        for (int i = 0; i < source.descriptor().parents.size(); i++) {
            Type rawParent = algebra.env.parentType(source.descriptor(), i);
            if (substitute(algebra, rawParent, bindings) instanceof InstanceType parent) {
                if (rawParent instanceof InstanceType rawInst && !capBindings.isEmpty()) {
                    parent = propagateInstanceCaps(rawInst, parent, capBindings);
                }
                Type projected = projectToBabble(algebra, parent, targetNode);
                if (projected != null) {
                    return projected;
                }
            }
        }
        return null;
    }

    private static Map<TypeVar, Capability> instanceCapEnv(
            TypeAlgebra.Env env, InstanceType instance) {
        List<TypeVar> params = env.typeParameters(instance.descriptor());
        List<Capability> caps = instance.typeArgCapabilities();
        if (params.isEmpty() || caps.isEmpty()) {
            return Map.of();
        }
        Map<TypeVar, Capability> bindings = new HashMap<>(params.size());
        for (int i = 0; i < Math.min(params.size(), caps.size()); i++) {
            bindings.put(params.get(i), caps.get(i));
        }
        return bindings;
    }

    private static InstanceType propagateInstanceCaps(
            InstanceType rawParent,
            InstanceType substitutedParent,
            Map<TypeVar, Capability> capBindings) {
        List<Type> rawArgs = rawParent.typeArguments();
        List<Capability> caps = new ArrayList<>(substitutedParent.typeArgCapabilities());
        boolean changed = false;
        for (int i = 0; i < Math.min(rawArgs.size(), caps.size()); i++) {
            if (rawArgs.get(i) instanceof TypeVar tv && capBindings.containsKey(tv)) {
                Capability c = capBindings.get(tv);
                if (caps.get(i) == Capability.CONST_SHARED && c != Capability.CONST_SHARED) {
                    caps.set(i, c);
                    changed = true;
                }
            }
        }
        return changed ? substitutedParent.withCapabilities(caps) : substitutedParent;
    }

    static Type projectToJava(TypeAlgebra algebra, Type source, Class<?> targetClass) {
        if (targetClass == Object.class) {
            return Type.ANY;
        }
        if (source instanceof IntersectionType inter) {
            for (Type member : inter.members()) {
                Type projected = projectToJava(algebra, member, targetClass);
                if (projected != null) {
                    return projected;
                }
            }
            return null;
        }
        if (source instanceof JavaInstanceType ji) {
            if (ji.type() == targetClass) {
                return ji;
            }
            if (ji.type() == Range.class
                    && targetClass == Iterable.class
                    && !ji.typeArguments().isEmpty()
                    && Type.isDiscreteRangeElement(ji.typeArguments().get(0))) {
                return new JavaInstanceType(
                        Iterable.class,
                        List.of(ji.typeArguments().get(0)),
                        List.of(ji.typeArgCapabilities().get(0)));
            }
            if (!targetClass.isAssignableFrom(ji.type())) {
                return null;
            }
            TypeVariable<?>[] targetParams = targetClass.getTypeParameters();
            if (targetParams.length == 0) {
                return JavaTypeBridge.fromJava(targetClass);
            }
            Map<TypeVariable<?>, Type> javaEnv =
                    JavaTypeBridge.javaTypeEnv(ji.type(), ji.typeArguments());
            Map<TypeVariable<?>, Capability> capEnv =
                    JavaTypeBridge.javaCapEnv(ji.type(), ji.typeArgCapabilities());
            List<Type> args = new ArrayList<>(targetParams.length);
            List<Capability> caps = new ArrayList<>(targetParams.length);
            for (TypeVariable<?> tp : targetParams) {
                args.add(javaEnv.getOrDefault(tp, Type.NULLABLE_ANY));
                caps.add(capEnv.getOrDefault(tp, Capability.CONST_SHARED));
            }
            return new JavaInstanceType(targetClass, args, caps);
        }
        if (source instanceof InstanceType inst) {
            if (inst.descriptor().openCollectionSpec != null) {
                Type viaOpen =
                        projectToJava(
                                algebra,
                                new JavaInstanceType(
                                        inst.descriptor().openCollectionSpec.javaInterface,
                                        inst.typeArguments(),
                                        inst.typeArgCapabilities()),
                                targetClass);
                if (viaOpen != null) {
                    return viaOpen;
                }
            }
            Map<TypeVar, Type> bindings = instanceEnv(algebra.env, inst);
            Map<TypeVar, Capability> capBindings = instanceCapEnv(algebra.env, inst);
            for (int i = 0; i < inst.descriptor().parents.size(); i++) {
                Type rawParent = algebra.env.parentType(inst.descriptor(), i);
                Type substituted = substitute(algebra, rawParent, bindings);
                if (substituted instanceof JavaInstanceType subJava
                        && rawParent instanceof JavaInstanceType rawJava
                        && !capBindings.isEmpty()) {
                    List<Type> rawArgs = rawJava.typeArguments();
                    List<Capability> caps = new ArrayList<>(subJava.typeArgCapabilities());
                    boolean changed = false;
                    for (int j = 0; j < Math.min(rawArgs.size(), caps.size()); j++) {
                        if (rawArgs.get(j) instanceof TypeVar tv
                                && capBindings.containsKey(tv)
                                && caps.get(j) == Capability.CONST_SHARED) {
                            caps.set(j, capBindings.get(tv));
                            changed = true;
                        }
                    }
                    if (changed) {
                        substituted = subJava.withCapabilities(caps);
                    }
                } else if (substituted instanceof InstanceType subInst
                        && rawParent instanceof InstanceType rawInst
                        && !capBindings.isEmpty()) {
                    substituted = propagateInstanceCaps(rawInst, subInst, capBindings);
                }
                Type projected = projectToJava(algebra, substituted, targetClass);
                if (projected != null) {
                    return projected;
                }
            }
            return null;
        }
        if (Type.unrefined(source) instanceof Type.Simple simple && simple.javaClass() != null) {
            return projectToJava(algebra, new JavaInstanceType(simple.javaClass()), targetClass);
        }
        if (source instanceof TupleType tup) {
            return TuplePackAlgebra.projectToJava(algebra, tup, targetClass);
        }
        if (source instanceof Type.Array arr && arr.isRank1()) {
            return (targetClass == Cloneable.class || targetClass == java.io.Serializable.class)
                    ? JavaTypeBridge.fromJava(targetClass)
                    : null;
        }
        return null;
    }

    static boolean isCallable(Type type) {
        if (type instanceof Type.Union union) {
            return union.members().stream().allMatch(TypeProjections::isCallable);
        }
        return type instanceof FunctionType
                || type instanceof Type.Overloaded
                || type instanceof JavaMethodType
                || (type instanceof Type.ClassValue value && !value.descriptor().isInterface());
    }

    static int singleNumericRank(Type type) {
        return Type.numericRank(Type.withoutNull(type));
    }

    static boolean canBeNull(Type type) {
        return Type.membersOf(type).stream()
                .anyMatch(m -> m instanceof TypeVar || Type.admitsNull(m));
    }

    static boolean containsFunction(Type type) {
        if (type instanceof FunctionType || type instanceof Type.Overloaded) {
            return true;
        }
        return (type instanceof Type.Union union
                        && union.members().stream().anyMatch(TypeProjections::containsFunction))
                || (type instanceof TupleType t
                        && t.elements().stream().anyMatch(e -> containsFunction(e.type())));
    }

    static boolean isSubtype(TypeDescriptor node, TypeDescriptor target) {
        if (node == target) {
            return true;
        }
        for (Object parent : node.parents) {
            if (parent instanceof TypeDescriptor parentNode && isSubtype(parentNode, target)) {
                return true;
            }
        }
        return false;
    }

    static boolean arrayClassDependsOnSolvingVar(Type elem, ConstraintStore store) {
        if (store == null || elem == null) {
            return false;
        }
        return switch (elem) {
            case TypeVar tv -> store.solving().contains(tv);
            case Type.Array a -> arrayClassDependsOnSolvingVar(a.element(), store);
            case Type.Union u ->
                    u.members().stream().anyMatch(m -> arrayClassDependsOnSolvingVar(m, store));
            case IntersectionType i ->
                    i.members().stream().anyMatch(m -> arrayClassDependsOnSolvingVar(m, store));
            default -> false;
        };
    }

    static TypeAlgebra.BadArraySubstitution findPrimitiveArraySubstitution(
            TypeAlgebra algebra, Type pattern, Map<TypeVar, Type> env) {
        if (pattern == null || env == null || env.isEmpty()) {
            return null;
        }
        boolean anyPrimitive =
                env.values().stream().anyMatch(v -> v != null && Type.isPrimitiveScalar(v));
        if (!anyPrimitive) {
            return null;
        }
        TypeAlgebra.BadArraySubstitution[] found = new TypeAlgebra.BadArraySubstitution[1];
        Type.anyMatch(
                pattern,
                t -> {
                    if (t instanceof Type.Array arr
                            && arr.shape().isFixedRank()
                            && arr.shape().fixedRank() == 1
                            && !Type.isPrimitiveScalar(arr.element())) {
                        Type sub = substitute(algebra, arr.element(), env);
                        if (Type.isPrimitiveScalar(sub)) {
                            found[0] =
                                    new TypeAlgebra.BadArraySubstitution(
                                            findPrimitivelyBoundVar(arr.element(), env), arr, sub);
                            return true;
                        }
                    }
                    return false;
                });
        return found[0];
    }

    private static TypeVar findPrimitivelyBoundVar(Type elem, Map<TypeVar, Type> env) {
        TypeVar[] found = new TypeVar[1];
        Type.anyMatch(
                elem,
                t -> {
                    if (t instanceof TypeVar tv && Type.isPrimitiveScalar(env.get(tv))) {
                        found[0] = tv;
                        return true;
                    }
                    return false;
                });
        return found[0];
    }

    static boolean implementsJava(TypeDescriptor node, Class<?> java) {
        if (node.openCollectionSpec != null
                && java.isAssignableFrom(node.openCollectionSpec.javaInterface)) {
            return true;
        }
        for (Object parent : node.parents) {
            if (parent instanceof TypeDescriptor parentNode
                    ? implementsJava(parentNode, java)
                    : (parent instanceof Class<?> c && java.isAssignableFrom(c))) {
                return true;
            }
        }
        return java == Object.class;
    }
}
