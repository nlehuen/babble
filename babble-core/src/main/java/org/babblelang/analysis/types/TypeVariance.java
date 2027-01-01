package org.babblelang.analysis.types;

import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.IntersectionType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.TupleElem;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.common.ClassShape;

/**
 * Soundness-preserving per-parameter covariance analysis for Babble generic types ({@code record},
 * {@code class}, {@code interface}) and Java generic classes/interfaces ({@code BIP011-D8}, {@code
 * BIP032}).
 *
 * <p>A type parameter {@code T_i} of a generic type {@code G} is covariant in a given access mode
 * ({@code readOnly = false} for owned/shared references, {@code readOnly = true} for {@code
 * borrow}-covariant non-{@code mut} parameters and {@code frozen} values) only if every callable
 * operation on {@code G} in that mode uses {@code T_i} strictly in covariant (positive) positions:
 *
 * <ul>
 *   <li>Under {@code readOnly = false}: mutable ({@code var}) fields, non-{@code record} classes
 *       and interfaces, mutable containers ({@code list}/{@code map}/{@code array}), and
 *       contravariant function/method parameters all inhibit covariance.
 *   <li>Under {@code readOnly = true}: {@code var} field writes and {@code mut} methods are
 *       statically forbidden by {@code EffectChecker}, so mutable containers become read-only
 *       covariant, while non-{@code mut} methods and function-typed fields with contravariant
 *       parameters remain invariant (closing {@code T1} contravariant-method escapes).
 * </ul>
 */
public final class TypeVariance {
    public interface Lookup {
        List<TypeVar> typeParameters(TypeDescriptor node);

        Type parentType(TypeDescriptor node, int index);

        Type memberType(TypeDescriptor owner, TypeDescriptor.Member member);

        boolean isJavaMethodMut(Class<?> owner, Method method);
    }

    private record Key(Object owner, int paramIndex, boolean readOnly) {}

    private static final Set<Class<?>> OWNED_COVARIANT_JAVA =
            Set.of(java.util.Optional.class, org.babblelang.runtime.jvm.Range.class);

    /**
     * Core JDK collection protocols and standard concrete collections whose read-only ({@code
     * borrow} / {@code frozen}) projection is covariant by design ({@code BIP011-D8}), where
     * mutation requires {@code mut}.
     */
    private static final Set<Class<?>> READ_ONLY_COVARIANT_JAVA_COLLECTIONS =
            Set.of(
                    Iterable.class,
                    java.util.Iterator.class,
                    java.util.ListIterator.class,
                    java.util.Collection.class,
                    java.util.List.class,
                    java.util.Set.class,
                    java.util.Queue.class,
                    java.util.Deque.class,
                    java.util.SequencedCollection.class,
                    java.util.SequencedSet.class,
                    java.util.SortedSet.class,
                    java.util.NavigableSet.class,
                    java.util.Map.class,
                    java.util.Map.Entry.class,
                    java.util.SequencedMap.class,
                    java.util.SortedMap.class,
                    java.util.NavigableMap.class,
                    java.util.ArrayList.class,
                    java.util.LinkedList.class,
                    java.util.HashSet.class,
                    java.util.LinkedHashSet.class,
                    java.util.TreeSet.class,
                    java.util.HashMap.class,
                    java.util.LinkedHashMap.class,
                    java.util.TreeMap.class,
                    java.util.ArrayDeque.class,
                    java.util.AbstractCollection.class,
                    java.util.AbstractList.class,
                    java.util.AbstractSet.class,
                    java.util.AbstractMap.class);

    private final Lookup lookup;
    private final Map<Key, Boolean> cache = new HashMap<>();

    public TypeVariance(Lookup lookup) {
        this.lookup = lookup;
    }

    public boolean isBabbleParamCovariant(TypeDescriptor node, int paramIndex, boolean readOnly) {
        return isBabbleParamCovariant(node, paramIndex, readOnly, new HashSet<>(), new boolean[1]);
    }

    public boolean isJavaParamCovariant(Class<?> raw, int paramIndex, boolean readOnly) {
        return isJavaParamCovariant(raw, paramIndex, readOnly, new HashSet<>(), new boolean[1]);
    }

    /**
     * Whether a read-only {@code node} still hands out, through a {@code mut} result or callback
     * parameter, a value whose type mentions its type parameter: {@code class (def f: fn (): mut
     * T)}. Its arguments must then relate as owned types, since the caller may write to them
     * ({@code BIP046-I1}).
     */
    public boolean exposesMutableParam(TypeDescriptor node, int paramIndex) {
        return exposesMutableParam(node, paramIndex, new HashSet<>());
    }

    private boolean exposesMutableParam(TypeDescriptor node, int paramIndex, Set<Key> visited) {
        if (node == null || !visited.add(new Key(node, paramIndex, true))) {
            return false;
        }
        List<TypeVar> typeParams = lookup.typeParameters(node);
        if (paramIndex < 0 || paramIndex >= typeParams.size()) {
            return false;
        }
        TypeVar tv = typeParams.get(paramIndex);
        for (TypeDescriptor.Member m : node.members.values()) {
            Type mt = lookup.memberType(node, m);
            // A `mut` method cannot be called on a read-only receiver.
            boolean unreachable =
                    m.isMethod() && mt instanceof FunctionType fn && fn.effects().mutThis();
            if (mt != null && !unreachable && exposesMutably(mt, tv, visited)) {
                return true;
            }
        }
        for (int i = 0; i < node.parents.size(); i++) {
            Type parent = lookup.parentType(node, i);
            if (parent != null && exposesMutably(parent, tv, visited)) {
                return true;
            }
        }
        return false;
    }

    private boolean exposesMutably(Type t, TypeVar tv, Set<Key> visited) {
        if (!mentionsTypeVar(t, tv)) {
            return false;
        }
        return switch (t) {
            case FunctionType fn -> {
                Capability ret = fn.returnCapability();
                if ((ret != null && ret.isMut() && mentionsTypeVar(fn.result(), tv))
                        || exposesMutably(fn.result(), tv, visited)) {
                    yield true;
                }
                for (CallableParam p : fn.parameters()) {
                    if ((p.mut() && mentionsTypeVar(p.type(), tv))
                            || exposesMutably(p.type(), tv, visited)) {
                        yield true;
                    }
                }
                yield false;
            }
            case Type.Overloaded ov -> anyExposes(ov.alternatives(), tv, visited);
            case Type.Union u -> anyExposes(u.members(), tv, visited);
            case IntersectionType inter -> anyExposes(inter.members(), tv, visited);
            case Type.Array arr -> exposesMutably(arr.element(), tv, visited);
            case Type.Slice sl -> exposesMutably(sl.element(), tv, visited);
            case TupleType tup ->
                    anyExposes(tup.elements().stream().map(TupleElem::type).toList(), tv, visited);
            case JavaInstanceType ji -> anyExposes(ji.typeArguments(), tv, visited);
            case InstanceType inst -> {
                List<Type> args = inst.typeArguments();
                for (int i = 0; i < args.size(); i++) {
                    if (mentionsTypeVar(args.get(i), tv)
                            && (exposesMutably(args.get(i), tv, visited)
                                    || exposesMutableParam(inst.descriptor(), i, visited))) {
                        yield true;
                    }
                }
                yield false;
            }
            default -> false;
        };
    }

    private boolean anyExposes(List<? extends Type> types, TypeVar tv, Set<Key> visited) {
        for (Type t : types) {
            if (exposesMutably(t, tv, visited)) {
                return true;
            }
        }
        return false;
    }

    private boolean isBabbleParamCovariant(
            TypeDescriptor node,
            int paramIndex,
            boolean readOnly,
            Set<Key> active,
            boolean[] hitCycle) {
        if (node == null || paramIndex < 0) {
            return false;
        }
        if (!readOnly && node.kind != ClassShape.Kind.VALUE_CLASS) {
            return false;
        }
        return membersAllowCovariance(node, paramIndex, readOnly, active, hitCycle);
    }

    /** {@code node} is a {@code record} or is seen read-only. */
    private boolean membersAllowCovariance(
            TypeDescriptor node,
            int paramIndex,
            boolean readOnly,
            Set<Key> active,
            boolean[] hitCycle) {
        Key key = new Key(node, paramIndex, readOnly);
        Boolean cached = cache.get(key);
        if (cached != null) {
            return cached;
        }
        if (!active.add(key)) {
            hitCycle[0] = true;
            return true;
        }
        boolean result = true;
        try {
            List<TypeVar> typeParams = lookup.typeParameters(node);
            if (paramIndex >= typeParams.size()) {
                result = false;
            } else {
                TypeVar tv = typeParams.get(paramIndex);
                for (TypeDescriptor.Member m : node.members.values()) {
                    if (!memberAllowsCovariance(node, m, tv, readOnly, active, hitCycle)) {
                        result = false;
                        break;
                    }
                }
                if (result) {
                    for (int i = 0; i < node.parents.size(); i++) {
                        Type pt = lookup.parentType(node, i);
                        // A record redeclares the `mut` methods that reach its state, and the
                        // loop above checks them; an inherited one holds nothing of type `tv`.
                        if (!isBabbleTypeCovariantIn(pt, tv, 1, true, active, hitCycle)) {
                            result = false;
                            break;
                        }
                    }
                }
            }
        } finally {
            active.remove(key);
        }
        if (!hitCycle[0]) {
            cache.put(key, result);
        }
        return result;
    }

    private boolean memberAllowsCovariance(
            TypeDescriptor node,
            TypeDescriptor.Member member,
            TypeVar tv,
            boolean readOnly,
            Set<Key> active,
            boolean[] hitCycle) {
        Type mt = lookup.memberType(node, member);
        if (mt == null) {
            hitCycle[0] = true;
            return false;
        }
        if (mt == Type.ERROR || !mentionsTypeVar(mt, tv)) {
            return true;
        }
        if (member.isMethod()) {
            return methodTypeAllowsCovariance(mt, tv, readOnly, active, hitCycle);
        }
        if (member.isMutable() && !readOnly) {
            return false;
        }
        // A `mut` record gives out its `mut` fields as mutable, so they are not read-only.
        boolean fieldReadOnly = readOnly || !member.capability.isMut();
        return isBabbleTypeCovariantIn(mt, tv, 1, fieldReadOnly, active, hitCycle);
    }

    private boolean methodTypeAllowsCovariance(
            Type mt, TypeVar tv, boolean readOnly, Set<Key> active, boolean[] hitCycle) {
        if (mt instanceof FunctionType fn) {
            // On a read-only (`borrow` non-`mut` or `frozen`) receiver, `mut` methods cannot be
            // called, so their parameters do not expose contravariant writes.
            if (readOnly && fn.effects().mutThis()) {
                return true;
            }
            for (CallableParam p : fn.parameters()) {
                boolean paramReadOnly = !p.mut() && p.borrow();
                if (!isBabbleTypeCovariantIn(p.type(), tv, -1, paramReadOnly, active, hitCycle)) {
                    return false;
                }
            }
            boolean retReadOnly = fn.returnCapability() == null || fn.returnCapability().isConst();
            return isBabbleTypeCovariantIn(fn.result(), tv, 1, retReadOnly, active, hitCycle);
        }
        if (mt instanceof Type.Overloaded ov) {
            for (FunctionType alt : ov.alternatives()) {
                if (!methodTypeAllowsCovariance(alt, tv, readOnly, active, hitCycle)) {
                    return false;
                }
            }
            return true;
        }
        return isBabbleTypeCovariantIn(mt, tv, 1, readOnly, active, hitCycle);
    }

    private boolean isBabbleTypeCovariantIn(
            Type t,
            TypeVar tv,
            int polarity,
            boolean readOnly,
            Set<Key> active,
            boolean[] hitCycle) {
        if (t == null || t == Type.ERROR || !mentionsTypeVar(t, tv)) {
            return true;
        }
        if (t.equals(tv)) {
            return polarity > 0;
        }
        if (t instanceof Type.Union u) {
            for (Type m : u.members()) {
                if (!isBabbleTypeCovariantIn(m, tv, polarity, readOnly, active, hitCycle)) {
                    return false;
                }
            }
            return true;
        }
        if (t instanceof IntersectionType inter) {
            for (Type m : inter.members()) {
                if (!isBabbleTypeCovariantIn(m, tv, polarity, readOnly, active, hitCycle)) {
                    return false;
                }
            }
            return true;
        }
        if (t instanceof FunctionType fn) {
            if (polarity == 0) {
                return false;
            }
            for (CallableParam p : fn.parameters()) {
                boolean paramReadOnly = !p.mut() && p.borrow();
                if (!isBabbleTypeCovariantIn(
                        p.type(), tv, -polarity, paramReadOnly, active, hitCycle)) {
                    return false;
                }
            }
            boolean retReadOnly =
                    readOnly
                            && polarity > 0
                            && (fn.returnCapability() == null || fn.returnCapability().isConst());
            return isBabbleTypeCovariantIn(
                    fn.result(), tv, polarity, retReadOnly, active, hitCycle);
        }
        if (t instanceof Type.Overloaded ov) {
            for (FunctionType alt : ov.alternatives()) {
                if (!isBabbleTypeCovariantIn(alt, tv, polarity, readOnly, active, hitCycle)) {
                    return false;
                }
            }
            return true;
        }
        if (t instanceof Type.Array arr) {
            return readOnly
                    && polarity != 0
                    && isBabbleTypeCovariantIn(arr.element(), tv, polarity, true, active, hitCycle);
        }
        if (t instanceof Type.Slice sl) {
            return readOnly
                    && polarity != 0
                    && isBabbleTypeCovariantIn(sl.element(), tv, polarity, true, active, hitCycle);
        }
        if (t instanceof TupleType tup) {
            for (TupleElem elem : tup.elements()) {
                if (!mentionsTypeVar(elem.type(), tv)) {
                    continue;
                }
                boolean elemReadOnly = readOnly || elem.capability().isConst();
                if (!elemReadOnly) {
                    return false;
                }
                if (!isBabbleTypeCovariantIn(
                        elem.type(), tv, polarity, elemReadOnly, active, hitCycle)) {
                    return false;
                }
            }
            return true;
        }
        if (t instanceof InstanceType inst) {
            List<Type> args = inst.typeArguments();
            for (int i = 0; i < args.size(); i++) {
                Type arg = args.get(i);
                if (!mentionsTypeVar(arg, tv)) {
                    continue;
                }
                if (polarity == 0
                        || !isBabbleParamCovariant(
                                inst.descriptor(), i, readOnly, active, hitCycle)) {
                    return false;
                }
                boolean argReadOnly = readOnly && !exposesMutableParam(inst.descriptor(), i);
                if (!isBabbleTypeCovariantIn(arg, tv, polarity, argReadOnly, active, hitCycle)) {
                    return false;
                }
            }
            return true;
        }
        if (t instanceof JavaInstanceType ji) {
            List<Type> args = ji.typeArguments();
            for (int i = 0; i < args.size(); i++) {
                Type arg = args.get(i);
                if (!mentionsTypeVar(arg, tv)) {
                    continue;
                }
                if (polarity == 0
                        || !isJavaParamCovariant(ji.type(), i, readOnly, active, hitCycle)) {
                    return false;
                }
                if (!isBabbleTypeCovariantIn(arg, tv, polarity, readOnly, active, hitCycle)) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    private boolean isJavaParamCovariant(
            Class<?> raw, int paramIndex, boolean readOnly, Set<Key> active, boolean[] hitCycle) {
        if (raw == null || paramIndex < 0) {
            return false;
        }
        if (OWNED_COVARIANT_JAVA.contains(raw)) {
            return true;
        }
        if (!readOnly) {
            return false;
        }
        if (READ_ONLY_COVARIANT_JAVA_COLLECTIONS.contains(raw)) {
            return true;
        }
        Key key = new Key(raw, paramIndex, true);
        Boolean cached = cache.get(key);
        if (cached != null) {
            return cached;
        }
        if (!active.add(key)) {
            hitCycle[0] = true;
            return true;
        }
        boolean result = true;
        try {
            TypeVariable<?>[] typeParams = raw.getTypeParameters();
            if (paramIndex >= typeParams.length) {
                result = false;
            } else {
                TypeVariable<?> tv = typeParams[paramIndex];
                Map<TypeVariable<?>, java.lang.reflect.Type> superSubst = buildJavaSuperSubst(raw);
                for (Field f : raw.getFields()) {
                    if (Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    java.lang.reflect.Type fType =
                            substituteJavaType(f.getGenericType(), superSubst);
                    if (!isJavaTypeCovariantIn(fType, tv, 1, active, hitCycle)) {
                        result = false;
                        break;
                    }
                }
                if (result) {
                    for (Method m : raw.getMethods()) {
                        if (Modifier.isStatic(m.getModifiers())
                                || m.isSynthetic()
                                || m.isBridge()
                                || m.getDeclaringClass() == Object.class) {
                            continue;
                        }
                        if (lookup.isJavaMethodMut(raw, m)) {
                            continue;
                        }
                        for (java.lang.reflect.Type gp : m.getGenericParameterTypes()) {
                            java.lang.reflect.Type subGp = substituteJavaType(gp, superSubst);
                            if (!isJavaTypeCovariantIn(subGp, tv, -1, active, hitCycle)) {
                                result = false;
                                break;
                            }
                        }
                        if (!result) {
                            break;
                        }
                        java.lang.reflect.Type subRet =
                                substituteJavaType(m.getGenericReturnType(), superSubst);
                        if (!isJavaTypeCovariantIn(subRet, tv, 1, active, hitCycle)) {
                            result = false;
                            break;
                        }
                    }
                }
            }
        } finally {
            active.remove(key);
        }
        if (!hitCycle[0]) {
            cache.put(key, result);
        }
        return result;
    }

    private boolean isJavaTypeCovariantIn(
            java.lang.reflect.Type gt,
            TypeVariable<?> tv,
            int polarity,
            Set<Key> active,
            boolean[] hitCycle) {
        if (gt == null || gt instanceof Class<?>) {
            return true;
        }
        if (gt instanceof TypeVariable<?> v) {
            return !v.equals(tv) || polarity > 0;
        }
        if (gt instanceof GenericArrayType arr) {
            return isJavaTypeCovariantIn(
                    arr.getGenericComponentType(), tv, polarity, active, hitCycle);
        }
        if (gt instanceof WildcardType wt) {
            for (java.lang.reflect.Type upper : wt.getUpperBounds()) {
                if (!isJavaTypeCovariantIn(upper, tv, polarity, active, hitCycle)) {
                    return false;
                }
            }
            for (java.lang.reflect.Type lower : wt.getLowerBounds()) {
                if (!isJavaTypeCovariantIn(lower, tv, -polarity, active, hitCycle)) {
                    return false;
                }
            }
            return true;
        }
        if (gt instanceof ParameterizedType pt) {
            Class<?> raw = pt.getRawType() instanceof Class<?> c ? c : null;
            java.lang.reflect.Type[] args = pt.getActualTypeArguments();
            for (int i = 0; i < args.length; i++) {
                java.lang.reflect.Type arg = args[i];
                if (!javaTypeMentions(arg, tv)) {
                    continue;
                }
                if (arg instanceof WildcardType wt) {
                    if (!isJavaTypeCovariantIn(wt, tv, polarity, active, hitCycle)) {
                        return false;
                    }
                    continue;
                }
                if (raw == null || !isJavaParamCovariant(raw, i, true, active, hitCycle)) {
                    return false;
                }
                if (!isJavaTypeCovariantIn(arg, tv, polarity, active, hitCycle)) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    private static Map<TypeVariable<?>, java.lang.reflect.Type> buildJavaSuperSubst(Class<?> raw) {
        Map<TypeVariable<?>, java.lang.reflect.Type> env = new HashMap<>();
        java.util.ArrayDeque<Class<?>> queue = new java.util.ArrayDeque<>();
        Set<Class<?>> visited = new HashSet<>();
        queue.add(raw);
        visited.add(raw);
        while (!queue.isEmpty()) {
            Class<?> cur = queue.poll();
            List<java.lang.reflect.Type> supers = new java.util.ArrayList<>();
            if (cur.getGenericSuperclass() != null) {
                supers.add(cur.getGenericSuperclass());
            }
            java.util.Collections.addAll(supers, cur.getGenericInterfaces());
            for (java.lang.reflect.Type sup : supers) {
                if (sup instanceof ParameterizedType pt
                        && pt.getRawType() instanceof Class<?> supRaw) {
                    TypeVariable<?>[] supParams = supRaw.getTypeParameters();
                    java.lang.reflect.Type[] supArgs = pt.getActualTypeArguments();
                    for (int i = 0; i < Math.min(supParams.length, supArgs.length); i++) {
                        env.putIfAbsent(supParams[i], substituteJavaType(supArgs[i], env));
                    }
                    if (visited.add(supRaw)) {
                        queue.add(supRaw);
                    }
                } else if (sup instanceof Class<?> supRaw && visited.add(supRaw)) {
                    queue.add(supRaw);
                }
            }
        }
        return env;
    }

    private static java.lang.reflect.Type substituteJavaType(
            java.lang.reflect.Type gt, Map<TypeVariable<?>, java.lang.reflect.Type> env) {
        return substituteJavaType(gt, env, new HashSet<>());
    }

    private static java.lang.reflect.Type substituteJavaType(
            java.lang.reflect.Type gt,
            Map<TypeVariable<?>, java.lang.reflect.Type> env,
            Set<TypeVariable<?>> visiting) {
        if (gt == null || gt instanceof Class<?> || env.isEmpty()) {
            return gt;
        }
        if (gt instanceof TypeVariable<?> v) {
            java.lang.reflect.Type mapped = env.get(v);
            if (mapped == null || mapped.equals(v) || !visiting.add(v)) {
                return gt;
            }
            try {
                return substituteJavaType(mapped, env, visiting);
            } finally {
                visiting.remove(v);
            }
        }
        if (gt instanceof GenericArrayType arr) {
            java.lang.reflect.Type comp =
                    substituteJavaType(arr.getGenericComponentType(), env, visiting);
            return comp == arr.getGenericComponentType() ? arr : (GenericArrayType) () -> comp;
        }
        if (gt instanceof WildcardType wt) {
            java.lang.reflect.Type[] uppers = wt.getUpperBounds().clone();
            java.lang.reflect.Type[] lowers = wt.getLowerBounds().clone();
            boolean changed = false;
            for (int i = 0; i < uppers.length; i++) {
                java.lang.reflect.Type sub = substituteJavaType(uppers[i], env, visiting);
                if (sub != uppers[i]) {
                    uppers[i] = sub;
                    changed = true;
                }
            }
            for (int i = 0; i < lowers.length; i++) {
                java.lang.reflect.Type sub = substituteJavaType(lowers[i], env, visiting);
                if (sub != lowers[i]) {
                    lowers[i] = sub;
                    changed = true;
                }
            }
            if (!changed) {
                return wt;
            }
            return new WildcardType() {
                @Override
                public java.lang.reflect.Type[] getUpperBounds() {
                    return uppers.clone();
                }

                @Override
                public java.lang.reflect.Type[] getLowerBounds() {
                    return lowers.clone();
                }
            };
        }
        if (gt instanceof ParameterizedType pt) {
            java.lang.reflect.Type[] args = pt.getActualTypeArguments().clone();
            boolean changed = false;
            for (int i = 0; i < args.length; i++) {
                java.lang.reflect.Type sub = substituteJavaType(args[i], env, visiting);
                if (sub != args[i]) {
                    args[i] = sub;
                    changed = true;
                }
            }
            if (!changed) {
                return pt;
            }
            return new ParameterizedType() {
                @Override
                public java.lang.reflect.Type[] getActualTypeArguments() {
                    return args.clone();
                }

                @Override
                public java.lang.reflect.Type getRawType() {
                    return pt.getRawType();
                }

                @Override
                public java.lang.reflect.Type getOwnerType() {
                    return pt.getOwnerType();
                }
            };
        }
        return gt;
    }

    private static boolean mentionsTypeVar(Type t, TypeVar tv) {
        return Type.anyMatch(t, x -> x.equals(tv));
    }

    private static boolean javaTypeMentions(java.lang.reflect.Type gt, TypeVariable<?> tv) {
        if (gt == null || gt instanceof Class<?>) {
            return false;
        }
        if (gt instanceof TypeVariable<?> v) {
            return v.equals(tv);
        }
        if (gt instanceof GenericArrayType arr) {
            return javaTypeMentions(arr.getGenericComponentType(), tv);
        }
        if (gt instanceof WildcardType wt) {
            for (java.lang.reflect.Type u : wt.getUpperBounds()) {
                if (javaTypeMentions(u, tv)) {
                    return true;
                }
            }
            for (java.lang.reflect.Type l : wt.getLowerBounds()) {
                if (javaTypeMentions(l, tv)) {
                    return true;
                }
            }
            return false;
        }
        if (gt instanceof ParameterizedType pt) {
            for (java.lang.reflect.Type a : pt.getActualTypeArguments()) {
                if (javaTypeMentions(a, tv)) {
                    return true;
                }
            }
            return false;
        }
        return true;
    }
}
