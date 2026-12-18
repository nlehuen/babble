package org.babblelang.analysis;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.Type;
import org.babblelang.runtime.jvm.JavaTypes;

/**
 * Java overload applicability ({@code JLS} §15.12.2): whether a Babble argument type can bind a
 * Java parameter, generic inference variables of a candidate, the expected type of an argument
 * across candidates, and most-specific candidate selection. Type translation stays in {@link
 * JavaTypeBridge}.
 */
final class JavaApplicability {
    private JavaApplicability() {}

    static Map<TypeVariable<?>, Type.TypeVar> candidateSolvingVars(Executable cand) {
        Map<TypeVariable<?>, Type.TypeVar> map = new HashMap<>();
        int idx = 0;
        if (cand instanceof Constructor<?>) {
            for (TypeVariable<?> tp : cand.getDeclaringClass().getTypeParameters()) {
                map.put(tp, new Type.TypeVar(null, tp.getName(), idx++));
            }
        }
        for (TypeVariable<?> tp : cand.getTypeParameters()) {
            map.putIfAbsent(tp, new Type.TypeVar(null, tp.getName(), idx++));
        }
        return map;
    }

    static <E extends Executable> Type expectedGenericJavaArgumentType(
            List<E> candidates,
            int index,
            boolean isLambdaArg,
            Map<TypeVariable<?>, Type> receiverEnv,
            boolean varArgs) {
        if (candidates.isEmpty()) {
            return null;
        }
        Set<Type> paramTypes = new LinkedHashSet<>();
        for (E candidate : candidates) {
            Map<TypeVariable<?>, Type> env = new HashMap<>(receiverEnv);
            candidateSolvingVars(candidate).forEach(env::putIfAbsent);
            Type paramType =
                    varArgs
                            ? JavaTypeBridge.javaVarArgParamType(candidate, index, env)
                            : JavaTypeBridge.javaExecutableParamType(candidate, index, env);
            if (isLambdaArg && Type.withoutNull(paramType) instanceof Type.TypeVar) {
                int fixed = candidate.getParameterCount() - 1;
                java.lang.reflect.Type genericParam =
                        varArgs && index >= fixed
                                ? (candidate.getGenericParameterTypes()[fixed]
                                                instanceof GenericArrayType gat
                                        ? gat.getGenericComponentType()
                                        : Object.class)
                                : candidate.getGenericParameterTypes()[index];
                if (genericParam instanceof TypeVariable<?> tv && !receiverEnv.containsKey(tv)) {
                    Map<TypeVariable<?>, Type> boundEnv = new HashMap<>(env);
                    boundEnv.remove(tv);
                    Type bound =
                            JavaTypeBridge.translateTypeVarBounds(
                                    tv,
                                    boundEnv,
                                    true,
                                    Collections.newSetFromMap(new IdentityHashMap<>()),
                                    new HashSet<>());
                    if (JavaTypeBridge.resolveJavaSam(bound)
                            instanceof JavaTypeBridge.JavaSamResolution.Valid) {
                        paramType = bound;
                    }
                }
            }
            paramTypes.add(paramType);
        }
        if (paramTypes.size() == 1) {
            return paramTypes.iterator().next();
        }
        if (isLambdaArg) {
            Type samType = null;
            for (Type candidateType : paramTypes) {
                Type base = Type.withoutNull(candidateType);
                if (JavaTypeBridge.resolveJavaSam(base)
                        instanceof JavaTypeBridge.JavaSamResolution.Valid) {
                    if (samType != null && !samType.equals(base)) {
                        return null;
                    }
                    samType = base;
                }
            }
            return samType;
        }
        return null;
    }

    static boolean applicableGeneric(
            Executable candidate,
            int index,
            Type argument,
            Map<TypeVariable<?>, Type> receiverEnv,
            TypeAlgebra algebra,
            boolean borrowParam,
            boolean mutParam,
            boolean varArgs) {
        int fixed = candidate.getParameterCount() - 1;
        boolean inVarTail = varArgs && index >= fixed;
        Class<?> rawParam =
                inVarTail
                        ? candidate.getParameterTypes()[fixed].getComponentType()
                        : candidate.getParameterTypes()[index];
        java.lang.reflect.Type genericParam;
        if (inVarTail) {
            java.lang.reflect.Type vp = candidate.getGenericParameterTypes()[fixed];
            genericParam =
                    vp instanceof GenericArrayType gat
                            ? gat.getGenericComponentType()
                            : (vp instanceof Class<?> c && c.isArray()
                                    ? c.getComponentType()
                                    : Object.class);
        } else {
            genericParam = candidate.getGenericParameterTypes()[index];
        }
        if (genericParam instanceof TypeVariable<?> tv && TypeAlgebra.isCallable(argument)) {
            Type boundPattern;
            if (receiverEnv.containsKey(tv)) {
                boundPattern = receiverEnv.get(tv);
            } else {
                Map<TypeVariable<?>, Type> tvEnv = new HashMap<>(receiverEnv);
                candidateSolvingVars(candidate)
                        .forEach((k, v) -> {
                            if (k != tv) {
                                tvEnv.putIfAbsent(k, v);
                            }
                        });
                boundPattern =
                        JavaTypeBridge.translateTypeVarBounds(
                                tv,
                                tvEnv,
                                true,
                                Collections.newSetFromMap(new IdentityHashMap<>()),
                                new HashSet<>());
            }
            Type baseBound = Type.withoutNull(boundPattern);
            if (baseBound == Type.ANY) {
                return true;
            }
            if (JavaTypeBridge.resolveJavaSam(baseBound)
                    instanceof JavaTypeBridge.JavaSamResolution.Valid valid) {
                if (!Type.anyMatch(baseBound, t -> t instanceof Type.TypeVar)) {
                    Type.Function sam = JavaTypeBridge.samFunctionType(valid.samType(), null);
                    if (sam != null && !matchesCallableSamArity(argument, sam)) {
                        return false;
                    }
                }
                return true;
            }
            if (!receiverEnv.containsKey(tv)) {
                return false;
            }
        }
        if (!applicable(rawParam, argument, algebra)) {
            return false;
        }
        if (TypeChecker.isUnresolved(argument)) {
            return true;
        }
        if (genericParam instanceof Class<?> && !rawParam.isArray()) {
            return true;
        }
        Map<TypeVariable<?>, Type.TypeVar> tvToSyn = new HashMap<>(candidateSolvingVars(candidate));
        // Explicit class type arguments (`ArrayList of string (xs)`) are not re-solved for a
        // value argument (BIP032); a callback's effects are checked by its SAM contract instead.
        if (!TypeAlgebra.isCallable(argument)) {
            tvToSyn.keySet().removeAll(receiverEnv.keySet());
        }
        Map<TypeVariable<?>, Type> env = new HashMap<>(receiverEnv);
        env.putAll(tvToSyn);
        Type paramPattern =
                inVarTail
                        ? JavaTypeBridge.javaVarArgParamType(candidate, index, env)
                        : JavaTypeBridge.javaExecutableParamType(candidate, index, env);
        if (!Type.anyMatch(paramPattern, t -> t instanceof Type.TypeVar tv && tv.owner() == null)) {
            if (genericParam instanceof ParameterizedType pt
                    && hasWildcard(pt)
                    && !(Type.withoutNull(argument) instanceof Type.Function)
                    && !(Type.withoutNull(argument) instanceof Type.Overloaded)) {
                if (!Type.containsNull(paramPattern) && Type.containsNull(argument)) {
                    return false;
                }
                return JavaTypeBridge.satisfiesJavaBound(
                        Type.withoutNull(argument), pt, env, algebra);
            }
            return algebra.relate(
                    argument,
                    paramPattern,
                    TypeAlgebra.RelateMode.ASSIGNABLE,
                    null,
                    borrowParam,
                    !mutParam);
        }
        Type unwrappedPattern = Type.withoutNull(paramPattern);
        if (JavaTypeBridge.resolveJavaSam(unwrappedPattern)
                instanceof JavaTypeBridge.JavaSamResolution.Valid valid) {
            Type.Function sam = JavaTypeBridge.samFunctionType(valid.samType(), null);
            if (sam != null) {
                return matchesCallableSamArity(argument, sam);
            }
        }
        Set<Type.TypeVar> solving = Set.copyOf(tvToSyn.values());
        ConstraintStore store = algebra.store(solving, true);
        return algebra.relate(
                argument,
                paramPattern,
                TypeAlgebra.RelateMode.ASSIGNABLE,
                store,
                borrowParam,
                !mutParam);
    }

    private static boolean matchesCallableSamArity(Type argument, Type.Function sam) {
        if (argument instanceof Type.Function aFn) {
            return matchesSamArity(aFn, sam);
        }
        if (argument instanceof Type.Overloaded aOv) {
            for (Type.Function alt : aOv.alternatives()) {
                if (matchesSamArity(alt, sam)) {
                    return true;
                }
            }
            return false;
        }
        return true;
    }

    private static boolean matchesSamArity(Type.Function aFn, Type.Function sam) {
        int aRest = aFn.restIndex();
        if (aRest < 0 && aFn.parameters().size() < sam.parameters().size()) {
            return false;
        }
        for (int i = sam.parameters().size(); i < aFn.parameters().size(); i++) {
            Type.Parameter p = aFn.parameters().get(i);
            if (!p.optional() && !p.rest()) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasWildcard(ParameterizedType pt) {
        for (java.lang.reflect.Type arg : pt.getActualTypeArguments()) {
            if (arg instanceof WildcardType
                    || (arg instanceof ParameterizedType nested && hasWildcard(nested))) {
                return true;
            }
        }
        return false;
    }

    /**
     * The overload more specific than all the others, as {@code Overloads.resolve} finds it, or
     * null.
     */
    static <E extends Executable> E mostSpecific(List<E> applicable) {
        return mostSpecific(applicable, false);
    }

    static <E extends Executable> E mostSpecific(List<E> applicable, boolean varArgs) {
        for (E candidate : applicable) {
            boolean beatsAll = true;
            for (E other : applicable) {
                if (other == candidate) {
                    continue;
                }
                boolean more =
                        varArgs
                                ? org.babblelang.runtime.jvm.Overloads.isVarArgsMoreSpecific(
                                        candidate, other)
                                : org.babblelang.runtime.jvm.Overloads.isMoreSpecific(
                                        candidate, other);
                if (!more) {
                    beatsAll = false;
                    break;
                }
                if (varArgs) {
                    boolean reverse =
                            org.babblelang.runtime.jvm.Overloads.isVarArgsMoreSpecific(
                                    other, candidate);
                    boolean sameParams =
                            Arrays.equals(candidate.getParameterTypes(), other.getParameterTypes());
                    if (reverse && !sameParams) {
                        beatsAll = false;
                        break;
                    }
                }
            }
            if (beatsAll) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * Whether an argument of a static type can be passed to a Java parameter (as {@code Overloads}
     * decides at runtime).
     */
    static boolean applicable(Class<?> parameter, Type argument, TypeAlgebra algebra) {
        if (TypeChecker.isUnresolved(argument)) {
            return true;
        }
        if (argument instanceof Type.Union union) {
            return union.members().stream()
                    .allMatch(member -> applicable(parameter, member, algebra));
        }
        if (argument == Type.NULL) {
            return !parameter.isPrimitive();
        }
        if (argument instanceof Type.Array array) {
            if (parameter == Object.class
                    || parameter == Cloneable.class
                    || parameter == java.io.Serializable.class) {
                return true;
            }
            if (!parameter.isArray()) {
                return false;
            }
            return TypeAlgebra.jvmArrayAssignable(
                    array.element(),
                    JavaTypeBridge.fromJavaArrayComponent(parameter.getComponentType()));
        }
        Class<?> java = JavaTypeBridge.javaClassOf(argument);
        if (java != null) {
            return JavaTypes.box(parameter).isAssignableFrom(java)
                    || (parameter.isPrimitive()
                            && JavaTypes.isWidening(java, JavaTypes.box(parameter)));
        }
        if (argument instanceof Type.Instance instance) {
            return parameter == Object.class
                    || TypeAlgebra.implementsJava(instance.descriptor(), parameter);
        }
        if (TypeAlgebra.isCallable(argument)) {
            return parameter == Object.class || JavaTypes.isFunctionalInterface(parameter);
        }
        return !parameter.isPrimitive();
    }

    static boolean guaranteedApplicable(Class<?> parameter, Type argument) {
        if (parameter == Object.class) {
            return true;
        }
        return !containsDynamicOrTypeVar(argument, JavaTypes.isFunctionalInterface(parameter));
    }

    private static boolean containsDynamicOrTypeVar(Type type, boolean rejectCallables) {
        if (type == null
                || TypeChecker.isUnresolved(type)
                || type == Type.ANY
                || type instanceof Type.TypeVar) {
            return true;
        }
        if (rejectCallables && type instanceof Type.JavaMethod) {
            return true;
        }
        if (type instanceof Type.Union union) {
            return union.members().stream()
                    .anyMatch(m -> containsDynamicOrTypeVar(m, rejectCallables));
        }
        return false;
    }
}
