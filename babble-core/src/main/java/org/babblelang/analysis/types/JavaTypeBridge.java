package org.babblelang.analysis.types;

import java.lang.reflect.AnnotatedArrayType;
import java.lang.reflect.AnnotatedParameterizedType;
import java.lang.reflect.AnnotatedType;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.IntersectionType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.JavaMethodType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.Nullness;
import org.babblelang.analysis.model.SymbolId;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.runtime.jvm.JavaTypes;

/**
 * Reflection and JLS type-bridge helpers ({@code BIP010} §4.6): {@code java.lang.reflect}
 * translation (with F-bounded wildcard cycle guards), generic supertype environments, wildcard
 * bound checks, SAM extraction, JPMS/bytecode accessibility, and single-walk boxed/widening
 * overload applicability and {@code mostSpecific} selection.
 */
public final class JavaTypeBridge {
    private JavaTypeBridge() {}

    /**
     * The Babble type of a Java class: Babble's 9 core scalars are Java's
     * primitives/wrappers/String.
     */
    public static Type fromJava(Class<?> java) {
        if (java == byte.class || java == Byte.class) {
            return Type.BYTE;
        }
        if (java == short.class || java == Short.class) {
            return Type.SHORT;
        }
        if (java == int.class || java == Integer.class) {
            return Type.INT;
        }
        if (java == long.class || java == Long.class) {
            return Type.LONG;
        }
        if (java == org.babblelang.runtime.jvm.Float16.class) {
            return Type.FLOAT16;
        }
        if (java == org.babblelang.runtime.jvm.BFloat16.class) {
            return Type.BFLOAT16;
        }
        if (java == float.class || java == Float.class) {
            return Type.FLOAT;
        }
        if (java == double.class || java == Double.class) {
            return Type.DOUBLE;
        }
        if (java == boolean.class || java == Boolean.class) {
            return Type.BOOL;
        }
        if (java == char.class || java == Character.class) {
            return Type.CHAR;
        }
        if (java == String.class) {
            return Type.STRING;
        }
        if (java == void.class) {
            return Type.NULL;
        }
        if (java.isArray()) {
            return new Type.Array(fromJavaArrayComponent(java.getComponentType()));
        }
        if (java == Object.class) {
            return Type.ANY;
        }
        if (java.isPrimitive()) {
            return new JavaInstanceType(JavaTypes.box(java));
        }
        if (java.getTypeParameters().length > 0) {
            return new JavaInstanceType(
                    java, Collections.nCopies(java.getTypeParameters().length, Type.NULLABLE_ANY));
        }
        return new JavaInstanceType(java);
    }

    private static boolean isBoxedPrimitive(Class<?> java) {
        return java == Byte.class
                || java == Short.class
                || java == Integer.class
                || java == Long.class
                || java == Float.class
                || java == Double.class
                || java == Boolean.class
                || java == Character.class;
    }

    public static Type fromJavaArrayComponent(Class<?> comp) {
        if (comp.isPrimitive()) {
            return fromJava(comp);
        }
        if (isBoxedPrimitive(comp)) {
            return Type.nullable(fromJava(comp));
        }
        if (comp.isArray()) {
            return new Type.Array(fromJavaArrayComponent(comp.getComponentType()));
        }
        return fromJava(comp);
    }

    /**
     * Translates a reflected Java class according to its nullability (unannotated references become
     * {@code T?}).
     */
    public static Type fromJavaReflected(Class<?> java, Nullness nullness) {
        if (java == void.class) {
            return Type.NULL;
        }
        if (java.isArray()) {
            Class<?> compCls = java.getComponentType();
            Type comp;
            if (compCls.isPrimitive()) {
                comp = fromJava(compCls);
            } else if (isBoxedPrimitive(compCls)) {
                comp = Type.nullable(fromJava(compCls));
            } else {
                comp = fromJavaReflected(compCls, Nullness.UNSPECIFIED);
            }
            Type arr = new Type.Array(comp);
            return nullness == Nullness.NON_NULL ? arr : Type.nullable(arr);
        }
        Type base = fromJava(java);
        if (java.isPrimitive() || nullness == Nullness.NON_NULL) {
            return base;
        }
        return Type.nullable(base);
    }

    /**
     * {@code java} seen through a raw {@code is} test or {@code as} cast: each type argument is a
     * rigid type variable bounded by {@code any?}, so a contravariant method parameter accepts no
     * argument ({@code x is java.lang.Comparable}, then {@code x.compareTo(42)}) while results
     * still read as {@code any?} (BIP032 round 28).
     */
    private static final ClassValue<SymbolId> RAW_OWNER_VALUES =
            new ClassValue<>() {
                @Override
                protected SymbolId computeValue(Class<?> c) {
                    return new SymbolId("raw " + c.getName());
                }
            };

    public static Type rawJavaInstance(Class<?> java) {
        TypeVariable<?>[] params = java.getTypeParameters();
        if (params.length == 0) {
            return fromJava(java);
        }
        return new JavaInstanceType(java, Collections.nCopies(params.length, Type.NULLABLE_ANY));
    }

    public static Type rigidRawJavaInstance(Class<?> java) {
        TypeVariable<?>[] params = java.getTypeParameters();
        if (params.length == 0) {
            return fromJava(java);
        }
        SymbolId owner = RAW_OWNER_VALUES.get(java);
        List<Type> args = new ArrayList<>(params.length);
        for (int i = 0; i < params.length; i++) {
            args.add(new TypeVar(owner, params[i].getName(), i));
        }
        return new JavaInstanceType(java, args);
    }

    /**
     * The only public method of {@code owner} named {@code name} with {@code arity} parameters, or
     * null.
     */
    public static Method uniqueArityMethod(Class<?> owner, String name, int arity) {
        Method found = null;
        for (Method m : owner.getMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == arity) {
                if (found != null) {
                    return null;
                }
                found = m;
            }
        }
        return found;
    }

    /**
     * Resolves a unique public overload of {@code owner.name} matching {@code targetParams} (using
     * Java overload specificity when multiple overloads share the arity, e.g. {@code
     * String.valueOf} assigned to {@code fn (n: int): string}).
     */
    public static Method resolveMethodForTarget(
            Class<?> owner,
            String name,
            List<CallableParam> targetParams,
            java.util.function.BiPredicate<Type, Type> assignable) {
        int arity = targetParams.size();
        Method byArity = uniqueArityMethod(owner, name, arity);
        if (byArity != null) {
            return byArity;
        }
        List<Method> applicable = new ArrayList<>();
        for (Method m : owner.getMethods()) {
            if (!m.getName().equals(name)
                    || m.getParameterCount() != arity
                    || m.isBridge()
                    || m.isSynthetic()) {
                continue;
            }
            Class<?>[] pts = m.getParameterTypes();
            boolean ok = true;
            for (int i = 0; i < arity; i++) {
                Type argType = targetParams.get(i).type();
                if (argType == null || argType == Type.ERROR) {
                    ok = false;
                    break;
                }
                Type paramType =
                        pts[i].isPrimitive() ? fromJava(pts[i]) : Type.nullable(fromJava(pts[i]));
                if (!assignable.test(argType, paramType)) {
                    ok = false;
                    break;
                }
            }
            if (ok) {
                applicable.add(m);
            }
        }
        if (applicable.size() == 1) {
            return applicable.get(0);
        }
        return applicable.isEmpty() ? null : JavaApplicability.mostSpecific(applicable);
    }

    public static int checkJavaTypeArguments(Class<?> java, List<Type> args, TypeAlgebra algebra) {
        TypeVariable<?>[] params = java.getTypeParameters();
        Map<TypeVariable<?>, Type> env = javaTypeEnv(java, args);
        for (int i = 0; i < params.length; i++) {
            if (!satisfiesJavaBounds(args.get(i), params[i], env, algebra)) {
                return i;
            }
        }
        return -1;
    }

    public static Map<TypeVariable<?>, Type> javaTypeEnv(Class<?> cls, List<Type> typeArgs) {
        Map<TypeVariable<?>, Type> env = new HashMap<>();
        if (cls == null) {
            return env;
        }
        TypeVariable<?>[] ownParams = cls.getTypeParameters();
        for (int i = 0; i < Math.min(ownParams.length, typeArgs.size()); i++) {
            env.put(ownParams[i], typeArgs.get(i));
        }
        populateSuperJavaEnv(cls, env);
        return env;
    }

    private static void populateSuperJavaEnv(Class<?> cls, Map<TypeVariable<?>, Type> env) {
        ArrayDeque<Class<?>> queue = new ArrayDeque<>();
        Set<Class<?>> visited = new HashSet<>();
        Set<WildcardType> activeWildcards = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<TypeVariable<?>> activeTypeVars = new HashSet<>();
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
                        env.putIfAbsent(
                                rawParams[i],
                                fromJavaType(
                                        rawArgs[i],
                                        null,
                                        env,
                                        false,
                                        false,
                                        Nullness.UNSPECIFIED,
                                        true,
                                        activeWildcards,
                                        activeTypeVars));
                    }
                    if (visited.add(raw)) {
                        queue.add(raw);
                    }
                } else if (sup instanceof Class<?> raw && visited.add(raw)) {
                    queue.add(raw);
                }
            }
        }
    }

    public static Type fromJavaType(
            java.lang.reflect.Type type,
            Map<TypeVariable<?>, Type> env,
            boolean widenTopTypeVar,
            boolean forParam) {
        return fromJavaType(
                type,
                null,
                env,
                widenTopTypeVar,
                forParam,
                Nullness.UNSPECIFIED,
                false,
                Collections.newSetFromMap(new IdentityHashMap<>()),
                new HashSet<>());
    }

    public static Type fromJavaType(
            java.lang.reflect.Type type,
            AnnotatedType annType,
            Map<TypeVariable<?>, Type> env,
            boolean widenTopTypeVar,
            boolean forParam,
            Nullness topNullness,
            boolean nullMarked) {
        return fromJavaType(
                type,
                annType,
                env,
                widenTopTypeVar,
                forParam,
                topNullness,
                nullMarked,
                Collections.newSetFromMap(new IdentityHashMap<>()),
                new HashSet<>());
    }

    private static Nullness effectiveNullness(
            Nullness explicit, AnnotatedType annType, boolean nullMarked) {
        if (explicit != null && explicit != Nullness.UNSPECIFIED) {
            return explicit;
        }
        Nullness scanned = JavaInteropPort.current().scanAnnotatedType(annType);
        if (scanned != Nullness.UNSPECIFIED) {
            return scanned;
        }
        return nullMarked ? Nullness.NON_NULL : Nullness.UNSPECIFIED;
    }

    public static Type translateTypeVarBounds(TypeVariable<?> tv, Map<TypeVariable<?>, Type> env) {
        return translateTypeVarBounds(
                tv, env, true, Collections.newSetFromMap(new IdentityHashMap<>()), new HashSet<>());
    }

    public static Type translateTypeVarBounds(
            TypeVariable<?> tv,
            Map<TypeVariable<?>, Type> env,
            boolean nullMarked,
            Set<WildcardType> activeWildcards,
            Set<TypeVariable<?>> activeTypeVars) {
        if (!activeTypeVars.add(tv)) {
            return Type.NULLABLE_ANY;
        }
        try {
            java.lang.reflect.Type[] bounds = tv.getBounds();
            List<Type> translated = new ArrayList<>(bounds.length);
            for (java.lang.reflect.Type bound : bounds) {
                if (bound == Object.class) {
                    continue;
                }
                Type bt =
                        fromJavaType(
                                bound,
                                null,
                                env,
                                false,
                                false,
                                Nullness.NON_NULL,
                                nullMarked,
                                activeWildcards,
                                activeTypeVars);
                Type base = Type.withoutNull(bt);
                if (base == Type.ANY) {
                    continue;
                }
                if (!isInterfaceIntersectable(base)) {
                    if (translated.isEmpty()) {
                        return bt;
                    }
                    continue;
                }
                translated.add(base);
            }
            if (translated.isEmpty()) {
                return Type.NULLABLE_ANY;
            }
            return translated.size() == 1 ? translated.get(0) : Type.intersection(translated);
        } finally {
            activeTypeVars.remove(tv);
        }
    }

    private static boolean isInterfaceIntersectable(Type base) {
        return (base instanceof JavaInstanceType ji && ji.type().isInterface())
                || base instanceof IntersectionType
                || (base instanceof InstanceType inst && inst.descriptor().isInterface());
    }

    private static Type fromJavaType(
            java.lang.reflect.Type type,
            AnnotatedType annType,
            Map<TypeVariable<?>, Type> env,
            boolean widenTopTypeVar,
            boolean forParam,
            Nullness topNullness,
            boolean nullMarked,
            Set<WildcardType> activeWildcards,
            Set<TypeVariable<?>> activeTypeVars) {
        Nullness eff = effectiveNullness(topNullness, annType, nullMarked);
        if (type instanceof TypeVariable<?> tv) {
            Type resolved = env.get(tv);
            if (resolved == null) {
                resolved =
                        translateTypeVarBounds(
                                tv, env, nullMarked, activeWildcards, activeTypeVars);
            }
            if (topNullness == Nullness.PARAMETRIC) {
                return resolved;
            }
            if (topNullness == Nullness.NON_NULL) {
                return Type.withoutNull(resolved);
            }
            if (topNullness == Nullness.NULLABLE) {
                return Type.nullable(resolved);
            }
            Nullness scanned = JavaInteropPort.current().scanAnnotatedType(annType);
            if (scanned == Nullness.NON_NULL) {
                return Type.withoutNull(resolved);
            }
            if (scanned == Nullness.NULLABLE) {
                return Type.nullable(resolved);
            }
            if (nullMarked || !widenTopTypeVar) {
                return resolved;
            }
            return Type.nullable(resolved);
        }
        if (type instanceof WildcardType wt) {
            if (!activeWildcards.add(wt)) {
                return Type.NULLABLE_ANY;
            }
            try {
                Type resolved;
                if (forParam && wt.getLowerBounds().length > 0) {
                    resolved =
                            fromJavaType(
                                    wt.getLowerBounds()[0],
                                    null,
                                    env,
                                    false,
                                    false,
                                    Nullness.UNSPECIFIED,
                                    nullMarked,
                                    activeWildcards,
                                    activeTypeVars);
                } else if (wt.getUpperBounds().length > 0
                        && wt.getUpperBounds()[0] != Object.class) {
                    resolved =
                            fromJavaType(
                                    wt.getUpperBounds()[0],
                                    null,
                                    env,
                                    false,
                                    false,
                                    Nullness.UNSPECIFIED,
                                    nullMarked,
                                    activeWildcards,
                                    activeTypeVars);
                } else {
                    resolved = Type.NULLABLE_ANY;
                }
                if (eff == Nullness.NON_NULL) {
                    return resolved;
                }
                if (eff == Nullness.NULLABLE || widenTopTypeVar) {
                    return Type.nullable(resolved);
                }
                return resolved;
            } finally {
                activeWildcards.remove(wt);
            }
        }
        if (type instanceof ParameterizedType pt && pt.getRawType() instanceof Class<?> raw) {
            java.lang.reflect.Type[] rawArgs = pt.getActualTypeArguments();
            AnnotatedType[] annArgs =
                    annType instanceof AnnotatedParameterizedType apt
                            ? apt.getAnnotatedActualTypeArguments()
                            : null;
            List<Type> args = new ArrayList<>(rawArgs.length);
            for (int i = 0; i < rawArgs.length; i++) {
                AnnotatedType argAnn = annArgs != null && i < annArgs.length ? annArgs[i] : null;
                args.add(
                        fromJavaType(
                                rawArgs[i],
                                argAnn,
                                env,
                                false,
                                forParam,
                                Nullness.UNSPECIFIED,
                                nullMarked,
                                activeWildcards,
                                activeTypeVars));
            }
            Type base =
                    raw.getTypeParameters().length == args.size()
                            ? new JavaInstanceType(raw, args)
                            : fromJava(raw);
            return eff == Nullness.NON_NULL ? base : Type.nullable(base);
        }
        if (type instanceof GenericArrayType gat) {
            AnnotatedType compAnn =
                    annType instanceof AnnotatedArrayType aat
                            ? aat.getAnnotatedGenericComponentType()
                            : null;
            Type component =
                    fromJavaType(
                            gat.getGenericComponentType(),
                            compAnn,
                            env,
                            false,
                            false,
                            Nullness.UNSPECIFIED,
                            nullMarked,
                            activeWildcards,
                            activeTypeVars);
            Type arr = new Type.Array(component);
            return eff == Nullness.NON_NULL ? arr : Type.nullable(arr);
        }
        if (type instanceof Class<?> cls) {
            if (cls.isArray()) {
                AnnotatedType compAnn =
                        annType instanceof AnnotatedArrayType aat
                                ? aat.getAnnotatedGenericComponentType()
                                : null;
                Class<?> compCls = cls.getComponentType();
                Type comp;
                if (compCls.isPrimitive()) {
                    comp = fromJava(compCls);
                } else if (isBoxedPrimitive(compCls)) {
                    comp = Type.nullable(fromJava(compCls));
                } else {
                    comp =
                            fromJavaType(
                                    compCls,
                                    compAnn,
                                    env,
                                    false,
                                    false,
                                    Nullness.UNSPECIFIED,
                                    nullMarked,
                                    activeWildcards,
                                    activeTypeVars);
                }
                Type arr = new Type.Array(comp);
                return eff == Nullness.NON_NULL ? arr : Type.nullable(arr);
            }
            return fromJavaReflected(cls, eff);
        }
        return Type.NULLABLE_ANY;
    }

    public static boolean satisfiesJavaBounds(
            Type actual,
            TypeVariable<?> param,
            Map<TypeVariable<?>, Type> env,
            TypeAlgebra algebra) {
        if (actual == Type.ERROR || actual == Type.NOTHING || actual instanceof TypeVar) {
            return true;
        }
        for (java.lang.reflect.Type bound : param.getBounds()) {
            if (bound == Object.class) {
                continue;
            }
            if (!satisfiesJavaBound(actual, bound, env, algebra)) {
                return false;
            }
        }
        return true;
    }

    public static boolean satisfiesJavaBound(
            Type actual,
            java.lang.reflect.Type bound,
            Map<TypeVariable<?>, Type> env,
            TypeAlgebra algebra) {
        if (bound == Object.class) {
            return true;
        }
        if (bound instanceof ParameterizedType pt && pt.getRawType() instanceof Class<?> raw) {
            Type projected = algebra.projectToJava(actual, raw);
            if (!(projected instanceof JavaInstanceType proj)) {
                return false;
            }
            java.lang.reflect.Type[] ptArgs = pt.getActualTypeArguments();
            List<Type> actualArgs = proj.typeArguments();
            if (ptArgs.length != actualArgs.size()) {
                return true;
            }
            for (int i = 0; i < ptArgs.length; i++) {
                java.lang.reflect.Type ptArg = ptArgs[i];
                Type a = actualArgs.get(i);
                if (ptArg instanceof WildcardType wt) {
                    if (wt.getLowerBounds().length > 0) {
                        Type lower =
                                fromJavaType(
                                        wt.getLowerBounds()[0],
                                        null,
                                        env,
                                        false,
                                        false,
                                        Nullness.UNSPECIFIED,
                                        true);
                        if (!algebra.relate(lower, a, TypeAlgebra.RelateMode.ASSIGNABLE, null)) {
                            return false;
                        }
                    } else if (wt.getUpperBounds().length > 0
                            && wt.getUpperBounds()[0] != Object.class) {
                        Type upper =
                                fromJavaType(
                                        wt.getUpperBounds()[0],
                                        null,
                                        env,
                                        false,
                                        false,
                                        Nullness.UNSPECIFIED,
                                        true);
                        if (!algebra.relate(a, upper, TypeAlgebra.RelateMode.SUBTYPE, null)) {
                            return false;
                        }
                    }
                } else {
                    Type expectedArg =
                            fromJavaType(
                                    ptArg, null, env, false, false, Nullness.UNSPECIFIED, true);
                    if (!algebra.relate(a, expectedArg, TypeAlgebra.RelateMode.SUBTYPE, null)) {
                        return false;
                    }
                }
            }
            return true;
        }
        Type expectedBound =
                fromJavaType(bound, null, env, false, false, Nullness.UNSPECIFIED, true);
        return algebra.relate(actual, expectedBound, TypeAlgebra.RelateMode.ASSIGNABLE, null);
    }

    public record BadJavaArrayTypeArg(int index, String message) {}

    /**
     * Checks BIP020-D13 (§2.6) on a generic Java class instantiation: rejects primitive scalar type
     * arguments for any class type parameter used directly as an array element {@code T[]}.
     */
    public static BadJavaArrayTypeArg checkJavaClassArrayTypeArgs(
            Class<?> java, List<Type> args, TypeAlgebra algebra) {
        if (args.isEmpty() || args.stream().noneMatch(Type::isPrimitiveScalar)) {
            return null;
        }
        TypeVariable<?>[] tps = java.getTypeParameters();
        if (tps.length != args.size()) {
            return null;
        }
        Map<TypeVariable<?>, Type> synEnv = new HashMap<>();
        Map<TypeVar, Type> subEnv = new HashMap<>();
        List<TypeVar> synVars = new ArrayList<>(tps.length);
        for (int i = 0; i < tps.length; i++) {
            TypeVar tv = new TypeVar(null, tps[i].getName(), i);
            synVars.add(tv);
            synEnv.put(tps[i], tv);
            subEnv.put(tv, args.get(i));
        }
        TypeAlgebra.BadArraySubstitution bad =
                scanClassHierarchyForArrayTypeVars(java, synEnv, subEnv, algebra, new HashSet<>());
        if (bad == null) {
            return null;
        }
        int idx = bad.cause() != null ? synVars.indexOf(bad.cause()) : 0;
        return new BadJavaArrayTypeArg(Math.max(0, idx), bad.message());
    }

    private static TypeAlgebra.BadArraySubstitution scanClassHierarchyForArrayTypeVars(
            Class<?> cls,
            Map<TypeVariable<?>, Type> synEnv,
            Map<TypeVar, Type> subEnv,
            TypeAlgebra algebra,
            Set<Class<?>> visited) {
        if (cls == null || cls == Object.class || !visited.add(cls)) {
            return null;
        }
        for (Constructor<?> ctor : cls.getConstructors()) {
            TypeAlgebra.BadArraySubstitution bad =
                    scanExecutableWithEnv(ctor, synEnv, subEnv, algebra);
            if (bad != null) {
                return bad;
            }
        }
        for (Field f : cls.getDeclaredFields()) {
            if (!Modifier.isPublic(f.getModifiers()) || Modifier.isStatic(f.getModifiers())) {
                continue;
            }
            if (!(f.getGenericType() instanceof Class<?>)) {
                Type pat =
                        fromJavaType(
                                f.getGenericType(),
                                f.getAnnotatedType(),
                                synEnv,
                                false,
                                false,
                                JavaInteropPort.current().fieldNullness(f),
                                JavaInteropPort.current().isNullMarkedClass(cls));
                TypeAlgebra.BadArraySubstitution bad =
                        algebra.findPrimitiveArraySubstitution(pat, subEnv);
                if (bad != null) {
                    return bad;
                }
            }
        }
        for (Method m : cls.getDeclaredMethods()) {
            if (!Modifier.isPublic(m.getModifiers())
                    || Modifier.isStatic(m.getModifiers())
                    || JavaTypes.isObjectMethod(m)) {
                continue;
            }
            TypeAlgebra.BadArraySubstitution bad =
                    scanExecutableWithEnv(m, synEnv, subEnv, algebra);
            if (bad != null) {
                return bad;
            }
        }
        java.lang.reflect.Type genericSuper = cls.getGenericSuperclass();
        if (genericSuper != null) {
            TypeAlgebra.BadArraySubstitution bad =
                    scanSuperTypeForArrayTypeVars(genericSuper, synEnv, subEnv, algebra, visited);
            if (bad != null) {
                return bad;
            }
        }
        for (java.lang.reflect.Type genericIface : cls.getGenericInterfaces()) {
            TypeAlgebra.BadArraySubstitution bad =
                    scanSuperTypeForArrayTypeVars(genericIface, synEnv, subEnv, algebra, visited);
            if (bad != null) {
                return bad;
            }
        }
        return null;
    }

    private static TypeAlgebra.BadArraySubstitution scanSuperTypeForArrayTypeVars(
            java.lang.reflect.Type superType,
            Map<TypeVariable<?>, Type> synEnv,
            Map<TypeVar, Type> subEnv,
            TypeAlgebra algebra,
            Set<Class<?>> visited) {
        if (!(superType instanceof ParameterizedType pt)
                || !(pt.getRawType() instanceof Class<?> rawSuper)) {
            return null;
        }
        TypeVariable<?>[] superTps = rawSuper.getTypeParameters();
        java.lang.reflect.Type[] actualArgs = pt.getActualTypeArguments();
        if (superTps.length != actualArgs.length) {
            return null;
        }
        Map<TypeVariable<?>, Type> parentSynEnv = new HashMap<>();
        for (int i = 0; i < superTps.length; i++) {
            parentSynEnv.put(
                    superTps[i],
                    fromJavaType(
                            actualArgs[i], null, synEnv, false, false, Nullness.UNSPECIFIED, true));
        }
        return scanClassHierarchyForArrayTypeVars(rawSuper, parentSynEnv, subEnv, algebra, visited);
    }

    private static TypeAlgebra.BadArraySubstitution scanExecutableWithEnv(
            Executable exec,
            Map<TypeVariable<?>, Type> synEnv,
            Map<TypeVar, Type> subEnv,
            TypeAlgebra algebra) {
        return scanExecutableWithEnv(exec, synEnv, subEnv, algebra, false);
    }

    private static TypeAlgebra.BadArraySubstitution scanExecutableWithEnv(
            Executable exec,
            Map<TypeVariable<?>, Type> synEnv,
            Map<TypeVar, Type> subEnv,
            TypeAlgebra algebra,
            boolean varArgs) {
        java.lang.reflect.Type[] gParams = exec.getGenericParameterTypes();
        int fixed = varArgs ? gParams.length - 1 : gParams.length;
        for (int i = 0; i < fixed; i++) {
            if (!(gParams[i] instanceof Class<?>)) {
                Type pat = javaExecutableParamType(exec, i, synEnv);
                TypeAlgebra.BadArraySubstitution bad =
                        algebra.findPrimitiveArraySubstitution(pat, subEnv);
                if (bad != null) {
                    return bad;
                }
            }
        }
        if (varArgs && gParams.length > 0 && !(gParams[fixed] instanceof Class<?>)) {
            Type compPat = javaVarArgParamType(exec, fixed, synEnv);
            TypeAlgebra.BadArraySubstitution bad =
                    algebra.findPrimitiveArraySubstitution(compPat, subEnv);
            if (bad != null) {
                return bad;
            }
        }
        if (exec instanceof Method m && !(m.getGenericReturnType() instanceof Class<?>)) {
            Type pat =
                    fromJavaType(
                            m.getGenericReturnType(),
                            m.getAnnotatedReturnType(),
                            synEnv,
                            true,
                            false,
                            JavaInteropPort.current().returnNullness(m),
                            JavaInteropPort.current().isNullMarked(m));
            return algebra.findPrimitiveArraySubstitution(pat, subEnv);
        }
        return null;
    }

    /**
     * Checks BIP020-D13 (§2.6) on a generic Java method or constructor call with solved/explicit
     * type arguments: rejects primitive scalars bound to a type parameter used in {@code T[]}.
     */
    public static BadJavaArrayTypeArg checkJavaExecutableArrayTypeArgs(
            Executable exec,
            List<TypeVariable<?>> orderedVars,
            Map<TypeVariable<?>, Type> fullSolvedEnv,
            TypeAlgebra algebra) {
        return checkJavaExecutableArrayTypeArgs(exec, orderedVars, fullSolvedEnv, algebra, false);
    }

    public static BadJavaArrayTypeArg checkJavaExecutableArrayTypeArgs(
            Executable exec,
            List<TypeVariable<?>> orderedVars,
            Map<TypeVariable<?>, Type> fullSolvedEnv,
            TypeAlgebra algebra,
            boolean varArgs) {
        if (fullSolvedEnv.isEmpty()
                || fullSolvedEnv.values().stream().noneMatch(Type::isPrimitiveScalar)) {
            return null;
        }
        Map<TypeVariable<?>, Type> synEnv = new HashMap<>(fullSolvedEnv);
        Map<TypeVar, Type> subEnv = new HashMap<>();
        List<TypeVar> synVars = new ArrayList<>(orderedVars.size());
        for (int i = 0; i < orderedVars.size(); i++) {
            TypeVariable<?> tp = orderedVars.get(i);
            TypeVar tv = new TypeVar(null, tp.getName(), i);
            synVars.add(tv);
            synEnv.put(tp, tv);
            subEnv.put(tv, fullSolvedEnv.get(tp));
        }
        TypeAlgebra.BadArraySubstitution bad =
                scanExecutableWithEnv(exec, synEnv, subEnv, algebra, varArgs);
        if (bad == null && exec instanceof Constructor<?>) {
            Class<?> cls = exec.getDeclaringClass();
            TypeVariable<?>[] clsTps = cls.getTypeParameters();
            if (clsTps.length > 0) {
                List<Type> clsArgs = new ArrayList<>(clsTps.length);
                for (TypeVariable<?> tp : clsTps) {
                    clsArgs.add(fullSolvedEnv.get(tp));
                }
                return checkJavaClassArrayTypeArgs(cls, clsArgs, algebra);
            }
        }
        if (bad == null) {
            return null;
        }
        int idx = bad.cause() != null ? synVars.indexOf(bad.cause()) : 0;
        return new BadJavaArrayTypeArg(Math.max(0, idx), bad.message());
    }

    public static Type javaMethodResult(
            Method method, Map<TypeVariable<?>, Type> env, TypeAlgebra algebra) {
        Type raw =
                fromJavaType(
                        method.getGenericReturnType(),
                        method.getAnnotatedReturnType(),
                        env,
                        true,
                        false,
                        JavaInteropPort.current().returnNullness(method),
                        JavaInteropPort.current().isNullMarked(method));
        Type accessible =
                makeAccessible(
                        withArrayElementNullness(
                                raw, JavaInteropPort.current().returnElementNullness(method)),
                        algebra);
        return applyAxiomScalarBounds(
                accessible, pk -> JavaInteropPort.current().returnScalarBounds(method, pk));
    }

    private static Type applyAxiomScalarBounds(
            Type type,
            java.util.function.Function<
                            org.babblelang.analysis.model.PrimitiveKind,
                            org.babblelang.analysis.model.IntBounds>
                    lookup) {
        boolean nullable = Type.containsNull(type);
        Type base = Type.withoutNull(type);
        if (base instanceof Type.Simple simple) {
            org.babblelang.analysis.model.PrimitiveKind pk =
                    org.babblelang.analysis.model.PrimitiveKind.of(simple);
            if (org.babblelang.analysis.model.IntBounds.isDiscreteIntegral(pk)) {
                org.babblelang.analysis.model.IntBounds bounds = lookup.apply(pk);
                if (bounds != null && !bounds.isFull(pk)) {
                    Type refined = Type.bounded(simple, bounds);
                    return nullable ? Type.nullable(refined) : refined;
                }
            }
        }
        return type;
    }

    /**
     * {@code type} (an array, or a nullable array) with its reference elements made nullable or
     * non-null as an axiom states; other types, primitive elements and {@code null} unchanged.
     */
    public static Type withArrayElementNullness(Type type, Nullness elementNullness) {
        if (elementNullness != Nullness.NULLABLE && elementNullness != Nullness.NON_NULL) {
            return type;
        }
        boolean nullable = Type.containsNull(type);
        if (!(Type.withoutNull(type) instanceof Type.Array array)
                || Type.isPrimitiveScalar(array.element())) {
            return type;
        }
        Type element =
                elementNullness == Nullness.NULLABLE
                        ? Type.nullable(array.element())
                        : Type.withoutNull(array.element());
        Type result = new Type.Array(element);
        return nullable ? Type.nullable(result) : result;
    }

    public static Type javaExecutableParamType(
            Executable exec, int index, Map<TypeVariable<?>, Type> env) {
        java.lang.reflect.Type[] genericParams = exec.getGenericParameterTypes();
        AnnotatedType[] annParams = exec.getAnnotatedParameterTypes();
        AnnotatedType ann = index < annParams.length ? annParams[index] : null;
        Type param =
                fromJavaType(
                        genericParams[index],
                        ann,
                        env,
                        false,
                        true,
                        JavaInteropPort.current().parameterNullness(exec, index),
                        JavaInteropPort.current().isNullMarked(exec));
        Nullness elemNullness = JavaInteropPort.current().parameterElementNullness(exec, index);
        if (elemNullness != null
                && elemNullness != Nullness.UNSPECIFIED
                && Type.withoutNull(param) instanceof Type.Array arr
                && !Type.isPrimitiveScalar(arr.element())) {
            Type nextElem =
                    elemNullness == Nullness.NULLABLE
                            ? Type.nullable(arr.element())
                            : Type.withoutNull(arr.element());
            if (!nextElem.equals(arr.element())) {
                Type rebuilt = new Type.Array(nextElem);
                param = Type.containsNull(param) ? Type.nullable(rebuilt) : rebuilt;
            }
        }
        return applyAxiomScalarBounds(
                param, pk -> JavaInteropPort.current().parameterScalarBounds(exec, index, pk));
    }

    /**
     * Parameter type for argument {@code argIndex} in a Phase 3 variable-arity Java call ({@code
     * BIP021-D8}): fixed parameters use {@link #javaExecutableParamType}, trailing arguments use
     * the varargs array's component type.
     */
    public static Type javaVarArgParamType(
            Executable exec, int argIndex, Map<TypeVariable<?>, Type> env) {
        int fixed = exec.getParameterCount() - 1;
        if (argIndex < fixed) {
            return javaExecutableParamType(exec, argIndex, env);
        }
        java.lang.reflect.Type[] genericParams = exec.getGenericParameterTypes();
        java.lang.reflect.Type varParam = genericParams[fixed];
        AnnotatedType[] annParams = exec.getAnnotatedParameterTypes();
        AnnotatedType varAnn = fixed < annParams.length ? annParams[fixed] : null;
        AnnotatedType compAnn =
                varAnn instanceof AnnotatedArrayType aat
                        ? aat.getAnnotatedGenericComponentType()
                        : null;
        java.lang.reflect.Type compGeneric;
        if (varParam instanceof GenericArrayType gat) {
            compGeneric = gat.getGenericComponentType();
        } else if (varParam instanceof Class<?> cls && cls.isArray()) {
            compGeneric = cls.getComponentType();
        } else {
            return Type.ANY;
        }
        boolean nullMarked = JavaInteropPort.current().isNullMarked(exec);
        Nullness compNullness;
        if (compGeneric instanceof Class<?> c && c.isPrimitive()) {
            compNullness = Nullness.NON_NULL;
        } else if (compGeneric instanceof TypeVariable<?>) {
            compNullness = Nullness.PARAMETRIC;
        } else {
            Nullness elemNullness = JavaInteropPort.current().parameterElementNullness(exec, fixed);
            if (elemNullness != null && elemNullness != Nullness.UNSPECIFIED) {
                compNullness = elemNullness;
            } else {
                Nullness paramNullness = JavaInteropPort.current().parameterNullness(exec, fixed);
                compNullness =
                        paramNullness == Nullness.NULLABLE
                                ? Nullness.NULLABLE
                                : (nullMarked ? Nullness.NON_NULL : Nullness.UNSPECIFIED);
            }
        }
        return fromJavaType(compGeneric, compAnn, env, false, true, compNullness, nullMarked);
    }

    public static Type makeAccessible(Type type, TypeAlgebra algebra) {
        if (type instanceof Type.Union union) {
            return Type.union(
                    union.members().stream().map(m -> makeAccessible(m, algebra)).toList());
        }
        if (type instanceof JavaInstanceType ji
                && !ji.type().isInterface()
                && !JavaTypes.isAccessible(ji.type())) {
            Class<?> accessible = accessibleType(ji.type());
            if (accessible == null) {
                return Type.ANY;
            }
            Type projected = algebra.projectToJava(ji, accessible);
            return projected != null ? projected : fromJava(accessible);
        }
        return type;
    }

    public static Class<?> accessibleType(Class<?> type) {
        ArrayDeque<Class<?>> queue = new ArrayDeque<>();
        Set<Class<?>> seen = new HashSet<>();
        queue.add(type);
        while (!queue.isEmpty()) {
            Class<?> current = queue.poll();
            if (!seen.add(current)) {
                continue;
            }
            if (current != type && current != Object.class && JavaTypes.isAccessible(current)) {
                return current;
            }
            if (current.getSuperclass() != null && current.getSuperclass() != Object.class) {
                queue.add(current.getSuperclass());
            }
            queue.addAll(Arrays.asList(current.getInterfaces()));
        }
        return null;
    }

    public sealed interface JavaSamResolution
            permits JavaSamResolution.Valid,
                    JavaSamResolution.NotFunctional,
                    JavaSamResolution.None {
        record Valid(JavaInstanceType samType, Method samMethod, List<Class<?>> markers)
                implements JavaSamResolution {
            public LoweringTargets.JavaSamTarget toTarget() {
                FunctionType samFn = samFunctionType(samType, null);
                String[] paramDescs = null;
                if (samFn != null && !samFn.parameters().isEmpty()) {
                    java.lang.reflect.Type[] genericParams = samMethod.getGenericParameterTypes();
                    String[] descs = new String[samFn.parameters().size()];
                    boolean any = false;
                    for (int i = 0; i < descs.length; i++) {
                        Type pt = samFn.parameters().get(i).type();
                        String d;
                        if (pt == null || pt == Type.ERROR || pt == Type.NULLABLE_ANY) {
                            d = null;
                        } else if (i < genericParams.length
                                && genericParams[i] instanceof java.lang.reflect.GenericArrayType) {
                            // Generic array parameters (`T[]`) erase to `Object[]` at the JVM
                            // boundary (e.g. generic varargs `T...`), so only check non-null array.
                            d =
                                    Type.containsNull(pt)
                                            ? null
                                            : PureOperatorRules.runtimeDescriptor(
                                                    new Type.Array(Type.NULLABLE_ANY));
                        } else {
                            d = PureOperatorRules.runtimeDescriptor(pt);
                        }
                        if (d != null) {
                            descs[i] = d;
                            any = true;
                        } else {
                            descs[i] = "";
                        }
                    }
                    if (any) {
                        paramDescs = descs;
                    }
                }
                return new LoweringTargets.JavaSamTarget(
                        samType.type(), markers.toArray(Class<?>[]::new), paramDescs);
            }
        }

        record NotFunctional(IntersectionType intersection) implements JavaSamResolution {}

        record None() implements JavaSamResolution {}

        JavaSamResolution NONE = new None();
    }

    public static JavaSamResolution resolveJavaSam(Type type) {
        if (type == null || type == Type.ERROR || type == Type.NOTHING) {
            return JavaSamResolution.NONE;
        }
        Type base = Type.withoutNull(type);
        if (base instanceof JavaInstanceType ji) {
            Method m = JavaTypes.functionalMethod(ji.type());
            return m != null
                    ? new JavaSamResolution.Valid(ji, m, List.of())
                    : JavaSamResolution.NONE;
        }
        if (!(base instanceof IntersectionType inter)) {
            return JavaSamResolution.NONE;
        }
        int abstractCount = 0;
        boolean allJava = true;
        JavaInstanceType primary = null;
        Method primaryMethod = null;
        List<Class<?>> extraInterfaces = new ArrayList<>();
        for (Type member : inter.members()) {
            if (member instanceof JavaInstanceType ji && ji.type().isInterface()) {
                List<Method> abs = JavaTypes.abstractMethods(ji.type());
                if (abs.isEmpty()) {
                    extraInterfaces.add(ji.type());
                    continue;
                }
                Method m = JavaTypes.functionalMethod(ji.type());
                if (m == null) {
                    abstractCount += abs.size();
                    if (abstractCount >= 2) {
                        return new JavaSamResolution.NotFunctional(inter);
                    }
                    allJava = false;
                    continue;
                }
                if (primary == null) {
                    primary = ji;
                    primaryMethod = m;
                    abstractCount++;
                } else if (sameSamSignature(primaryMethod, m)) {
                    extraInterfaces.add(ji.type());
                } else {
                    abstractCount++;
                    return new JavaSamResolution.NotFunctional(inter);
                }
            } else if (member instanceof InstanceType inst && inst.descriptor().isInterface()) {
                allJava = false;
                abstractCount +=
                        countBabbleInterfaceAbstractMethods(
                                inst.descriptor(),
                                Collections.newSetFromMap(new IdentityHashMap<>()));
                if (abstractCount >= 2) {
                    return new JavaSamResolution.NotFunctional(inter);
                }
            } else {
                allJava = false;
            }
        }
        if (abstractCount >= 2) {
            return new JavaSamResolution.NotFunctional(inter);
        }
        if (allJava && primary != null) {
            return new JavaSamResolution.Valid(
                    primary, primaryMethod, List.copyOf(extraInterfaces));
        }
        return JavaSamResolution.NONE;
    }

    public static boolean sameSamSignature(Method a, Method b) {
        return a.getName().equals(b.getName())
                && Arrays.equals(a.getParameterTypes(), b.getParameterTypes())
                && a.getReturnType().equals(b.getReturnType());
    }

    private static int countBabbleInterfaceAbstractMethods(
            TypeDescriptor node, Set<TypeDescriptor> visited) {
        if (!visited.add(node)) {
            return 0;
        }
        int count = 0;
        for (TypeDescriptor.Member m : node.members.values()) {
            if (!m.hasFunction) {
                TypeDescriptor.DefaultProvider def =
                        node.defaults != null ? node.defaults.get(m.name) : null;
                if (def == null || !def.hasFunction()) {
                    count++;
                }
            }
        }
        for (Object parent : node.parents) {
            if (parent instanceof TypeDescriptor pNode && pNode.isInterface()) {
                count += countBabbleInterfaceAbstractMethods(pNode, visited);
            } else if (parent instanceof Class<?> javaParent) {
                for (Method jm : JavaTypes.abstractMethods(javaParent)) {
                    TypeDescriptor.DefaultProvider def =
                            node.defaults != null ? node.defaults.get(jm.getName()) : null;
                    if (def == null || !def.hasFunction()) {
                        count++;
                    }
                }
            }
        }
        return count;
    }

    @FunctionalInterface
    public interface SamEffectAdapter {
        FunctionType apply(Method sam, FunctionType raw);
    }

    public static FunctionType samFunctionType(
            JavaInstanceType java, SamEffectAdapter effectAdapter) {
        Method sam = JavaTypes.functionalMethod(java.type());
        if (sam == null) {
            return null;
        }
        Map<TypeVariable<?>, Type> env = javaTypeEnv(java.type(), java.typeArguments());
        FunctionType raw = javaMethodFunctionType(sam, env);
        return effectAdapter != null ? effectAdapter.apply(sam, raw) : raw;
    }

    /**
     * The Babble function type of a Java method under a type-variable environment: its parameters
     * and the Java return type. A Java caller keeps the references it passes, so an implementation
     * may borrow or retain them but never demand their ownership ({@code unique}).
     */
    public static FunctionType javaMethodFunctionType(
            Method method, Map<TypeVariable<?>, Type> env) {
        java.lang.reflect.Type[] genericParams = method.getGenericParameterTypes();
        List<CallableParam> params = new ArrayList<>(genericParams.length);
        for (int i = 0; i < genericParams.length; i++) {
            params.add(new CallableParam("p" + i, javaExecutableParamType(method, i, env), false));
        }
        Type returnType =
                applyAxiomScalarBounds(
                        fromJavaType(
                                method.getGenericReturnType(),
                                method.getAnnotatedReturnType(),
                                env,
                                false,
                                false,
                                JavaInteropPort.current().returnNullness(method),
                                JavaInteropPort.current().isNullMarked(method)),
                        pk -> JavaInteropPort.current().returnScalarBounds(method, pk));
        return new FunctionType(params, returnType);
    }

    public static boolean hasJavaMethod(Class<?> iface, String name) {
        for (Method method : iface.getMethods()) {
            if (method.getName().equals(name)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isBytecodeAccessible(Class<?> type) {
        while (type.isArray()) {
            type = type.getComponentType();
        }
        return type.isPrimitive() || JavaTypes.isAccessible(type);
    }

    public static boolean supportedStaticJavaArg(Class<?> paramType, Type argType) {
        argType = Type.unrefined(argType);
        if (paramType.isPrimitive()) {
            if (paramType == int.class) {
                return argType == Type.INT;
            }
            if (paramType == boolean.class) {
                return argType == Type.BOOL;
            }
            if (paramType == double.class) {
                return argType == Type.INT || argType == Type.DOUBLE;
            }
            if (paramType == long.class) {
                return argType == Type.INT || argType == Type.LONG;
            }
            if (paramType == float.class) {
                return argType == Type.INT || argType == Type.FLOAT;
            }
            return false;
        }
        return isBytecodeAccessible(paramType);
    }

    /** A public field Babble can reach, static or not, or null. */
    public static Field javaField(Class<?> java, String name) {
        try {
            Field field = java.getField(name);
            return JavaTypes.isAccessible(field.getDeclaringClass()) ? field : null;
        } catch (NoSuchFieldException e) {
            return null;
        }
    }

    /**
     * A class by its qualified name, trying each trailing dot as a nested class ({@code a.B.C} as
     * {@code a.B$C}); null if none.
     */
    public static Class<?> loadClass(String name) {
        return loadClass(name, null);
    }

    public static Class<?> loadClass(String name, ClassLoader loader) {
        String candidate = name;
        while (true) {
            Class<?> found = loadTopLevel(candidate, loader);
            if (found != null) {
                return found;
            }
            int dot = candidate.lastIndexOf('.');
            if (dot < 0) {
                return null;
            }
            candidate = candidate.substring(0, dot) + "$" + candidate.substring(dot + 1);
        }
    }

    /** As {@code JavaPackage} finds them: a class with that exact name, or null. */
    public static Class<?> loadTopLevel(String name) {
        return loadTopLevel(name, null);
    }

    public static Class<?> loadTopLevel(String name, ClassLoader loader) {
        ClassLoader cl = loader != null ? loader : JavaTypeBridge.class.getClassLoader();
        try {
            return Class.forName(name, false, cl);
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    /** The public member class of {@code enclosing} with that simple name, or null. */
    public static Class<?> publicMemberClass(Class<?> enclosing, String simpleName) {
        for (Class<?> c : enclosing.getClasses()) {
            if (c.getSimpleName().equals(simpleName) && Modifier.isPublic(c.getModifiers())) {
                return c;
            }
        }
        return null;
    }

    public static int typeParameterCount(Class<?> java) {
        return java.getTypeParameters().length;
    }

    public static String typeParameterName(Class<?> java, int index) {
        return java.getTypeParameters()[index].getName();
    }

    /**
     * A Java member read through a class or an instance: its {@code type}, or the {@code error} to
     * report; {@code checked} when it is a field whose generic type needs a runtime check ({@code
     * T9}), and the static {@code fieldTarget} of a public, accessible field.
     */
    public record JavaMember(
            Type type,
            String error,
            boolean checked,
            LoweringTargets.JavaFieldTarget fieldTarget) {}

    /**
     * A method or a public field of a Java class, as {@code JavaClass} looks them up: through the
     * class itself, only a static field.
     */
    public static JavaMember javaMember(
            Class<?> java, List<Type> typeArgs, String name, boolean onClass, TypeAlgebra algebra) {
        if (hasJavaMethod(java, name)) {
            return new JavaMember(
                    new JavaMethodType(java, onClass ? List.of() : typeArgs, name),
                    null,
                    false,
                    null);
        }
        if (java.isInterface() && !onClass && hasJavaMethod(Object.class, name)) {
            return new JavaMember(
                    new JavaMethodType(Object.class, List.of(), name), null, false, null);
        }
        Field field = javaField(java, name);
        if (field == null) {
            return new JavaMember(
                    Type.ERROR,
                    "No such name in " + java.getCanonicalName() + ": " + name,
                    false,
                    null);
        }
        boolean isStatic = Modifier.isStatic(field.getModifiers());
        if (onClass && !isStatic) {
            return new JavaMember(
                    Type.ERROR,
                    "Not a static field: " + java.getCanonicalName() + "." + name,
                    false,
                    null);
        }
        Map<TypeVariable<?>, Type> env = onClass ? Map.of() : javaTypeEnv(java, typeArgs);
        java.lang.reflect.Type genericType = field.getGenericType();
        Type fieldType =
                makeAccessible(
                        fromJavaType(
                                genericType,
                                field.getAnnotatedType(),
                                env,
                                true,
                                false,
                                JavaInteropPort.current().fieldNullness(field),
                                false),
                        algebra);
        boolean checked = !field.getType().isPrimitive() && !Type.containsNull(fieldType);
        LoweringTargets.JavaFieldTarget target =
                Modifier.isPublic(field.getModifiers())
                                && JavaTypes.isAccessible(field.getDeclaringClass())
                        ? new LoweringTargets.JavaFieldTarget(field, isStatic, !isStatic)
                        : null;
        return new JavaMember(fieldType, null, checked, target);
    }

    /** A Java field an assignment writes. */
    public record AssignedField(Field field) {
        /**
         * Its type read through {@code receiver}; {@code widenTopTypeVar} for the value read before
         * a compound assignment.
         */
        public Type type(Type receiver, boolean widenTopTypeVar, TypeAlgebra algebra) {
            return javaFieldType(receiver, field, widenTopTypeVar, algebra);
        }

        /**
         * The error assigning a function to a functional-interface field, which needs an explicit
         * conversion; null otherwise.
         */
        public String functionError(Type value, String name) {
            if (TypeAlgebra.isCallable(value) && JavaTypes.isFunctionalInterface(field.getType())) {
                return "Cannot assign a function to "
                        + field.getDeclaringClass().getCanonicalName()
                        + "."
                        + name
                        + ": convert it first, as "
                        + field.getType().getSimpleName()
                        + "(f)";
            }
            return null;
        }

        /**
         * The static write target for a value of that type, or null when it must go through {@code
         * JavaClass.assign}.
         */
        public LoweringTargets.JavaFieldTarget target(Type value) {
            if (Modifier.isFinal(field.getModifiers())
                    || !Modifier.isPublic(field.getModifiers())
                    || !JavaTypes.isAccessible(field.getDeclaringClass())
                    || !JavaApplicability.guaranteedApplicable(field.getType(), value)
                    || !supportedStaticJavaArg(field.getType(), value)) {
                return null;
            }
            boolean isStatic = Modifier.isStatic(field.getModifiers());
            return new LoweringTargets.JavaFieldTarget(field, isStatic, !isStatic);
        }
    }

    /**
     * The field {@code receiver.name = value} assigns when the receiver is a Java class, object or
     * array: the field, or the error {@code JavaClass.assign} would report (as {@code [error]}).
     * Null when the receiver isn't Java.
     */
    public static Object assignedField(Type receiver, String name) {
        if (receiver instanceof Type.Array array) {
            String owner = array.toString();
            return "length".equals(name)
                    ? "No such field in " + owner + ": length (use size())"
                    : "No such field in " + owner + ": " + name;
        }
        boolean onClass = receiver instanceof Type.JavaClassValue;
        Class<?> java =
                onClass
                        ? ((Type.JavaClassValue) receiver).type()
                        : receiver instanceof JavaInstanceType instance ? instance.type() : null;
        if (java == null) {
            return null;
        }
        Field field = javaField(java, name);
        String description = java.getCanonicalName() + "." + name;
        if (field == null) {
            return "No such field in " + java.getCanonicalName() + ": " + name;
        }
        if (onClass && !Modifier.isStatic(field.getModifiers())) {
            return "Not a static field: " + description;
        }
        if (Modifier.isFinal(field.getModifiers())) {
            return "Cannot assign final field: " + description;
        }
        return new AssignedField(field);
    }

    public static Type javaFieldType(
            Type receiver, Field field, boolean widenTopTypeVar, TypeAlgebra algebra) {
        Map<TypeVariable<?>, Type> env =
                receiver instanceof JavaInstanceType ji
                        ? javaTypeEnv(ji.type(), ji.typeArguments())
                        : Map.of();
        return makeAccessible(
                fromJavaType(
                        field.getGenericType(),
                        field.getAnnotatedType(),
                        env,
                        widenTopTypeVar,
                        false,
                        JavaInteropPort.current().fieldNullness(field),
                        false),
                algebra);
    }

    /**
     * The JVM array class checked at runtime for {@code array} ({@code BIP020-D5}, {@code
     * BIP020-D9}): primitive arrays, boxed arrays for nullable primitives, {@code C[]} for core
     * scalars and Java classes, and {@code Object[]} for Babble-defined elements, intersections,
     * unions, functions, {@code any} and type variables.
     */
    public static Class<?> checkedArrayClass(Type.Array array) {
        return checkedArrayClassForElement(array.element());
    }

    private static Class<?> checkedArrayClassForElement(Type elem) {
        elem = Type.unrefined(elem);
        if (elem == Type.BYTE) return byte[].class;
        if (elem == Type.SHORT) return short[].class;
        if (elem == Type.INT) return int[].class;
        if (elem == Type.LONG) return long[].class;
        if (elem == Type.FLOAT16) return org.babblelang.runtime.jvm.Float16[].class;
        if (elem == Type.BFLOAT16) return org.babblelang.runtime.jvm.BFloat16[].class;
        if (elem == Type.FLOAT) return float[].class;
        if (elem == Type.DOUBLE) return double[].class;
        if (elem == Type.BOOL) return boolean[].class;
        if (elem == Type.CHAR) return char[].class;
        Type base = Type.unrefined(Type.withoutNull(elem));
        if (base == Type.BYTE) return Byte[].class;
        if (base == Type.SHORT) return Short[].class;
        if (base == Type.INT) return Integer[].class;
        if (base == Type.LONG) return Long[].class;
        if (base == Type.FLOAT16) return org.babblelang.runtime.jvm.Float16[].class;
        if (base == Type.BFLOAT16) return org.babblelang.runtime.jvm.BFloat16[].class;
        if (base == Type.FLOAT) return Float[].class;
        if (base == Type.DOUBLE) return Double[].class;
        if (base == Type.BOOL) return Boolean[].class;
        if (base == Type.CHAR) return Character[].class;
        if (base == Type.STRING) return String[].class;
        if (base instanceof JavaInstanceType ji) {
            return Array.newInstance(ji.type(), 0).getClass();
        }
        if (base instanceof Type.Array inner) {
            if (!inner.isRank1()) {
                return inner.shape().isFixedRank()
                        ? org.babblelang.runtime.jvm.NdArray[].class
                        : Object[].class;
            }
            return Array.newInstance(checkedArrayClass(inner), 0).getClass();
        }
        if (base instanceof Type.Slice innerSlice) {
            if (innerSlice.isRank1()) {
                return org.babblelang.runtime.jvm.Slice[].class;
            }
            return innerSlice.shape().isFixedRank()
                    ? org.babblelang.runtime.jvm.NdSlice[].class
                    : Object[].class;
        }
        if (base instanceof Type.FlagSet) {
            return org.babblelang.runtime.jvm.BabbleFlagSet[].class;
        }
        return Object[].class;
    }

    public static Class<?> javaClassOf(Type type) {
        type = Type.unrefined(type);
        if (type instanceof Type.Simple simple) {
            return simple.javaClass();
        }
        if (type instanceof Type.Array array) {
            if (array.isRank1()) {
                return checkedArrayClass(array);
            }
            return array.shape().isFixedRank() ? org.babblelang.runtime.jvm.NdArray.class : null;
        }
        if (type instanceof Type.Slice sl) {
            if (sl.isRank1()) {
                return org.babblelang.runtime.jvm.Slice.class;
            }
            return sl.shape().isFixedRank() ? org.babblelang.runtime.jvm.NdSlice.class : null;
        }
        if (type instanceof Type.FlagSet) {
            return org.babblelang.runtime.jvm.BabbleFlagSet.class;
        }
        if (type instanceof TupleType) {
            return org.babblelang.runtime.jvm.Tuple.class;
        }
        return type instanceof JavaInstanceType instance ? instance.type() : null;
    }

    public static Map<TypeVariable<?>, org.babblelang.analysis.model.Capability> javaCapEnv(
            Class<?> cls, List<org.babblelang.analysis.model.Capability> argCaps) {
        Map<TypeVariable<?>, org.babblelang.analysis.model.Capability> env = new HashMap<>();
        if (cls == null || argCaps.isEmpty()) {
            return env;
        }
        TypeVariable<?>[] ownParams = cls.getTypeParameters();
        for (int i = 0; i < Math.min(ownParams.length, argCaps.size()); i++) {
            env.put(ownParams[i], argCaps.get(i));
        }
        java.util.ArrayDeque<Class<?>> queue = new java.util.ArrayDeque<>();
        Set<Class<?>> visited = new HashSet<>();
        queue.add(cls);
        visited.add(cls);
        while (!queue.isEmpty()) {
            Class<?> current = queue.poll();
            List<java.lang.reflect.Type> supers = new ArrayList<>();
            if (current.getGenericSuperclass() != null) {
                supers.add(current.getGenericSuperclass());
            }
            java.util.Collections.addAll(supers, current.getGenericInterfaces());
            for (java.lang.reflect.Type sup : supers) {
                if (sup instanceof java.lang.reflect.ParameterizedType pt
                        && pt.getRawType() instanceof Class<?> raw) {
                    TypeVariable<?>[] rawParams = raw.getTypeParameters();
                    java.lang.reflect.Type[] rawArgs = pt.getActualTypeArguments();
                    for (int i = 0; i < Math.min(rawParams.length, rawArgs.length); i++) {
                        if (rawArgs[i] instanceof TypeVariable<?> tv && env.containsKey(tv)) {
                            env.putIfAbsent(rawParams[i], env.get(tv));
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

    private static Class<?> jvmRefElemClass(Type base) {
        base = Type.unrefined(base);
        if (base instanceof Type.Simple simple) {
            return simple.javaClass();
        }
        if (base instanceof JavaInstanceType ji) {
            return ji.type();
        }
        return null;
    }

    public static boolean jvmArrayAssignable(TypeAlgebra algebra, Type srcElem, Type tgtElem) {
        if (Type.isPrimitiveScalar(srcElem) || Type.isPrimitiveScalar(tgtElem)) {
            return srcElem.equals(tgtElem);
        }
        Type sBase = Type.withoutNull(srcElem);
        Type tBase = Type.withoutNull(tgtElem);
        if (sBase == Type.NOTHING || TypeAlgebra.isErasedToObjectArray(tBase)) {
            return true;
        }
        if (TypeAlgebra.isErasedToObjectArray(sBase)) {
            return false;
        }
        if (tBase instanceof Type.Array tInner) {
            return sBase instanceof Type.Array sInner
                    && tInner.isRank1()
                    && sInner.isRank1()
                    && jvmArrayAssignable(algebra, sInner.element(), tInner.element());
        }
        if (sBase instanceof Type.Array sInner && sInner.isRank1()) {
            return tBase instanceof JavaInstanceType tj
                    && (tj.type() == Cloneable.class || tj.type() == java.io.Serializable.class);
        }
        if (tBase instanceof InstanceType tInst) {
            return sBase instanceof InstanceType sInst
                    && TypeAlgebra.isSubtype(sInst.descriptor(), tInst.descriptor());
        }
        if (tBase instanceof JavaInstanceType tJava) {
            if (sBase instanceof InstanceType sInst) {
                return TypeAlgebra.implementsJava(sInst.descriptor(), tJava.type());
            }
            Class<?> sc = jvmRefElemClass(sBase);
            return sc != null && tJava.type().isAssignableFrom(sc);
        }
        if (Type.unrefined(tBase) instanceof Type.Simple tSimple && tSimple.javaClass() != null) {
            Class<?> sc = jvmRefElemClass(sBase);
            return sc != null && tSimple.javaClass().isAssignableFrom(sc);
        }
        return false;
    }
}
