package org.babblelang.analysis.interop;

import java.lang.reflect.GenericArrayType;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.Type;

/**
 * Propagates {@link Capability} bindings for Java class type parameters across superinterfaces,
 * superclasses, method parameter types, and method return types ({@code BIP053-I3}).
 */
public final class JavaCapabilityEnv {
    private JavaCapabilityEnv() {}

    /** Builds a {@code TypeVariable -> Capability} map for {@code cls} and its supertypes. */
    public static Map<TypeVariable<?>, Capability> build(
            Class<?> cls, List<Capability> typeArgCaps) {
        if (cls == null || typeArgCaps == null || typeArgCaps.isEmpty()) {
            return Map.of();
        }
        Map<TypeVariable<?>, Capability> env = new HashMap<>();
        TypeVariable<?>[] ownParams = cls.getTypeParameters();
        for (int i = 0; i < Math.min(ownParams.length, typeArgCaps.size()); i++) {
            Capability cap = typeArgCaps.get(i);
            if (cap != null) {
                env.put(ownParams[i], cap);
            }
        }
        if (env.isEmpty()) {
            return Map.of();
        }
        ArrayDeque<Class<?>> queue = new ArrayDeque<>();
        Set<Class<?>> visited = new HashSet<>();
        queue.add(cls);
        visited.add(cls);
        while (!queue.isEmpty()) {
            Class<?> current = queue.poll();
            List<java.lang.reflect.Type> supers = new ArrayList<>();
            if (current.getGenericSuperclass() != null) {
                supers.add(current.getGenericSuperclass());
            }
            Collections.addAll(supers, current.getGenericInterfaces());
            for (java.lang.reflect.Type sup : supers) {
                if (sup instanceof ParameterizedType pt
                        && pt.getRawType() instanceof Class<?> raw) {
                    TypeVariable<?>[] rawParams = raw.getTypeParameters();
                    java.lang.reflect.Type[] rawArgs = pt.getActualTypeArguments();
                    for (int i = 0; i < Math.min(rawParams.length, rawArgs.length); i++) {
                        Capability c = capOf(rawArgs[i], env);
                        if (c != null) {
                            env.putIfAbsent(rawParams[i], c);
                        }
                    }
                    if (visited.add(raw)) {
                        queue.add(raw);
                    }
                } else if (sup instanceof Class<?> raw && visited.add(raw)) {
                    queue.add(raw);
                }
            }
        }
        return env;
    }

    /** Whether {@code javaType} mentions any {@link TypeVariable} in {@code vars}. */
    public static boolean mentionsAny(java.lang.reflect.Type javaType, Set<TypeVariable<?>> vars) {
        if (javaType instanceof TypeVariable<?> tv) {
            return vars.contains(tv);
        }
        if (javaType instanceof WildcardType wt) {
            for (java.lang.reflect.Type b : wt.getUpperBounds()) {
                if (mentionsAny(b, vars)) {
                    return true;
                }
            }
            for (java.lang.reflect.Type b : wt.getLowerBounds()) {
                if (mentionsAny(b, vars)) {
                    return true;
                }
            }
            return false;
        }
        if (javaType instanceof ParameterizedType pt) {
            for (java.lang.reflect.Type a : pt.getActualTypeArguments()) {
                if (mentionsAny(a, vars)) {
                    return true;
                }
            }
            return false;
        }
        if (javaType instanceof GenericArrayType gat) {
            return mentionsAny(gat.getGenericComponentType(), vars);
        }
        return false;
    }

    /**
     * Infers capabilities for a generic Java method's own type parameters from parameterized
     * collection/array arguments (e.g. {@code Collections.unmodifiableList(list of mut Box)}).
     */
    public static Map<TypeVariable<?>, Capability> inferMethodCaps(
            java.lang.reflect.Method method,
            List<Type> argTypes,
            boolean varArgs,
            List<Integer> conflictingArgIndicesOut) {
        Set<TypeVariable<?>> methodVars = Set.of(method.getTypeParameters());
        java.lang.reflect.Type[] genParams = method.getGenericParameterTypes();
        int fixed = varArgs ? genParams.length - 1 : -1;
        Map<TypeVariable<?>, Capability> inferred = new HashMap<>();
        for (int i = 0; i < argTypes.size(); i++) {
            int pIdx = varArgs ? Math.min(i, fixed) : i;
            java.lang.reflect.Type gp = genParams[pIdx];
            Type actual = Type.withoutNull(argTypes.get(i));
            if (gp instanceof ParameterizedType pt && pt.getRawType() instanceof Class<?> raw) {
                Map<TypeVariable<?>, Capability> actualEnv = buildForBabbleType(actual);
                if (!actualEnv.isEmpty()) {
                    TypeVariable<?>[] rawParams = raw.getTypeParameters();
                    java.lang.reflect.Type[] ptArgs = pt.getActualTypeArguments();
                    for (int k = 0; k < Math.min(rawParams.length, ptArgs.length); k++) {
                        TypeVariable<?> tv = unwrapTypeVar(ptArgs[k]);
                        if (tv != null && methodVars.contains(tv)) {
                            recordInferredCap(
                                    inferred,
                                    tv,
                                    actualEnv.get(rawParams[k]),
                                    i,
                                    conflictingArgIndicesOut);
                        }
                    }
                }
            } else if (!varArgs
                    && gp instanceof GenericArrayType gat
                    && actual instanceof Type.Array arr) {
                TypeVariable<?> tv = unwrapTypeVar(gat.getGenericComponentType());
                if (tv != null && methodVars.contains(tv)) {
                    recordInferredCap(
                            inferred, tv, arr.elementCapability(), i, conflictingArgIndicesOut);
                }
            }
        }
        return inferred;
    }

    private static void recordInferredCap(
            Map<TypeVariable<?>, Capability> inferred,
            TypeVariable<?> tv,
            Capability c,
            int argIndex,
            List<Integer> conflicts) {
        if (c == null) {
            return;
        }
        Capability prev = inferred.get(tv);
        if (prev != null && prev != c) {
            conflicts.add(argIndex);
            inferred.put(tv, Capability.join(prev, c));
        } else {
            inferred.put(tv, c);
        }
    }

    public static Map<TypeVariable<?>, Capability> buildForBabbleType(Type type) {
        Type base = Type.withoutNull(type);
        if (base instanceof JavaInstanceType ji && !ji.typeArgCapabilities().isEmpty()) {
            return build(ji.type(), ji.typeArgCapabilities());
        }
        return Map.of();
    }

    public static TypeVariable<?> unwrapTypeVar(java.lang.reflect.Type t) {
        if (t instanceof TypeVariable<?> tv) {
            return tv;
        }
        if (t instanceof WildcardType wt) {
            if (wt.getUpperBounds().length > 0
                    && wt.getUpperBounds()[0] instanceof TypeVariable<?> tv) {
                return tv;
            }
            if (wt.getLowerBounds().length > 0
                    && wt.getLowerBounds()[0] instanceof TypeVariable<?> tv) {
                return tv;
            }
        }
        return null;
    }

    /** Resolves a direct or wildcard-wrapped Java type variable's capability from {@code env}. */
    public static Capability capOf(
            java.lang.reflect.Type javaType, Map<TypeVariable<?>, Capability> env) {
        if (env == null || env.isEmpty() || javaType == null) {
            return null;
        }
        if (javaType instanceof TypeVariable<?> tv) {
            return env.get(tv);
        }
        if (javaType instanceof WildcardType wt) {
            if (wt.getUpperBounds().length > 0
                    && wt.getUpperBounds()[0] instanceof TypeVariable<?> tv) {
                return env.get(tv);
            }
            if (wt.getLowerBounds().length > 0
                    && wt.getLowerBounds()[0] instanceof TypeVariable<?> tv) {
                return env.get(tv);
            }
        }
        return null;
    }

    /**
     * Attaches capabilities from {@code env} onto a translated Babble type corresponding to {@code
     * javaType} (recursing into parameterized Java instances and generic arrays).
     */
    public static Type applyCaps(
            Type babbleType,
            java.lang.reflect.Type javaType,
            Map<TypeVariable<?>, Capability> env) {
        if (babbleType == null || javaType == null || env == null || env.isEmpty()) {
            return babbleType;
        }
        boolean nullable = Type.containsNull(babbleType);
        Type base = Type.withoutNull(babbleType);
        if (javaType instanceof WildcardType wt) {
            java.lang.reflect.Type inner =
                    wt.getUpperBounds().length > 0 && wt.getUpperBounds()[0] != Object.class
                            ? wt.getUpperBounds()[0]
                            : (wt.getLowerBounds().length > 0 ? wt.getLowerBounds()[0] : null);
            return inner != null ? applyCaps(babbleType, inner, env) : babbleType;
        }
        if (javaType instanceof ParameterizedType pt
                && base instanceof JavaInstanceType ji
                && pt.getActualTypeArguments().length == ji.typeArguments().size()) {
            java.lang.reflect.Type[] rawArgs = pt.getActualTypeArguments();
            List<Type> newArgs = new ArrayList<>(rawArgs.length);
            List<Capability> newCaps = new ArrayList<>(rawArgs.length);
            boolean changed = false;
            for (int i = 0; i < rawArgs.length; i++) {
                Type origArg = ji.typeArguments().get(i);
                Type updatedArg = applyCaps(origArg, rawArgs[i], env);
                if (updatedArg != origArg) {
                    changed = true;
                }
                newArgs.add(updatedArg);
                Capability origCap =
                        i < ji.typeArgCapabilities().size()
                                ? ji.typeArgCapabilities().get(i)
                                : Capability.CONST_SHARED;
                Capability mapped = capOf(rawArgs[i], env);
                if (mapped != null && mapped != origCap) {
                    newCaps.add(mapped);
                    changed = true;
                } else {
                    newCaps.add(origCap);
                }
            }
            if (!changed) {
                return babbleType;
            }
            Type updated = new JavaInstanceType(ji.type(), newArgs, newCaps);
            return nullable ? Type.nullable(updated) : updated;
        }
        if (javaType instanceof GenericArrayType gat && base instanceof Type.Array arr) {
            Type updatedElem = applyCaps(arr.element(), gat.getGenericComponentType(), env);
            Capability mapped = capOf(gat.getGenericComponentType(), env);
            Capability cap = mapped != null ? mapped : arr.elementCapability();
            if (updatedElem == arr.element() && cap == arr.elementCapability()) {
                return babbleType;
            }
            Type updated = new Type.Array(updatedElem, cap);
            return nullable ? Type.nullable(updated) : updated;
        }
        return babbleType;
    }

    private static final TypeVariable<?>[] MAP_TYPE_PARAMS = Map.class.getTypeParameters();

    public static Type mapLookupKeyType(JavaInstanceType instance) {
        Map<TypeVariable<?>, Type> env =
                org.babblelang.analysis.types.JavaTypeBridge.javaTypeEnv(
                        instance.type(), instance.typeArguments());
        return env.getOrDefault(MAP_TYPE_PARAMS[0], Type.NULLABLE_ANY);
    }

    public static Type mapLookupValueType(JavaInstanceType instance) {
        Map<TypeVariable<?>, Type> env =
                org.babblelang.analysis.types.JavaTypeBridge.javaTypeEnv(
                        instance.type(), instance.typeArguments());
        return env.getOrDefault(MAP_TYPE_PARAMS[1], Type.NULLABLE_ANY);
    }

    public static Capability mapLookupKeyCap(JavaInstanceType instance) {
        if (instance.typeArgCapabilities().isEmpty()) {
            return Capability.CONST_SHARED;
        }
        Map<TypeVariable<?>, Capability> capEnv =
                build(instance.type(), instance.typeArgCapabilities());
        return capEnv.getOrDefault(MAP_TYPE_PARAMS[0], Capability.CONST_SHARED);
    }

    public static Capability mapLookupValueCap(JavaInstanceType instance) {
        if (instance.typeArgCapabilities().isEmpty()) {
            return Capability.CONST_SHARED;
        }
        Map<TypeVariable<?>, Capability> capEnv =
                build(instance.type(), instance.typeArgCapabilities());
        return capEnv.getOrDefault(MAP_TYPE_PARAMS[1], Capability.CONST_SHARED);
    }

    private static final java.lang.reflect.Method MAP_GET_METHOD =
            resolveMapMethod("get", Object.class);
    private static final java.lang.reflect.Method MAP_PUT_METHOD =
            resolveMapMethod("put", Object.class, Object.class);

    private static java.lang.reflect.Method resolveMapMethod(String name, Class<?>... params) {
        try {
            return Map.class.getMethod(name, params);
        } catch (NoSuchMethodException e) {
            throw new AssertionError(e);
        }
    }

    /** Builds the axiom-aware {@link org.babblelang.analysis.model.CoreOpSpec.MapLookupContext}. */
    public static org.babblelang.analysis.model.CoreOpSpec.MapLookupContext mapLookupContext(
            JavaInstanceType instance, boolean fill) {
        AxiomData.MemberAxiom getAx =
                AxiomRegistry.current().methodAxiom(instance.type(), "get", MAP_GET_METHOD);
        AxiomData.MemberAxiom putAx =
                fill
                        ? AxiomRegistry.current()
                                .methodAxiom(instance.type(), "put", MAP_PUT_METHOD)
                        : null;
        boolean mutRecv = fill || (getAx != null && getAx.effects().mutThis());
        boolean det =
                (getAx == null || getAx.effects().isDeterministic())
                        && (!fill || putAx == null || putAx.effects().isDeterministic());
        boolean threadsafe =
                (getAx == null || getAx.effects().isThreadsafe())
                        && (!fill || (putAx != null && putAx.effects().isThreadsafe()));
        java.util.EnumSet<org.babblelang.effects.Effect> effs =
                java.util.EnumSet.of(org.babblelang.effects.Effect.HERMETIC);
        if (det) {
            effs.add(org.babblelang.effects.Effect.DETERMINISTIC);
        }
        if (threadsafe) {
            effs.add(org.babblelang.effects.Effect.THREADSAFE);
        }
        org.babblelang.analysis.model.EffectSet fnEffects =
                org.babblelang.analysis.model.EffectSet.ofInferred(
                        effs, mutRecv, true, false, true);
        return new org.babblelang.analysis.model.CoreOpSpec.MapLookupContext(
                mapLookupKeyType(instance),
                mapLookupValueType(instance),
                mapLookupKeyCap(instance),
                mapLookupValueCap(instance),
                fnEffects);
    }
}
