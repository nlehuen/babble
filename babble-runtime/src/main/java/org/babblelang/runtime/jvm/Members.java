package org.babblelang.runtime.jvm;

import org.babblelang.runtime.jvm.natives.java.JavaClass;
import org.babblelang.runtime.jvm.natives.java.JavaObject;

/**
 * Member selection, {@code target.name}, and member assignment, {@code target.name = v}.
 *
 * <p>{@code this.name} takes a separate path, {@link #selectOwn} and {@link #assignOwn}, which is
 * the only one that may reach a private member.
 */
public final class Members {
    private Members() {}

    /**
     * Objects, class and interface values, namespaces, Java scopes and Java objects have members.
     * Babble's own values (null, numbers, booleans, strings, functions) have none: selecting on
     * them is a language-level error, not a ClassCastException escaping the runtime.
     */
    public static Object select(Object target, String name, String targetText) {
        if (target instanceof HasMembers members) {
            return members.getMember(name, false);
        }
        if (BabbleObjects.isCompiledInstance(target)) {
            return BabbleObjects.getMember(target, name, false);
        }
        Object unwrapped = Values.unwrap(target);
        // Synthetic map.getOrBuild(key, builder) and map.getOrFill(key, builder) on any
        // java.util.Map (wrapped in JavaObject or raw) that does not declare its own method.
        if (("getOrBuild".equals(name) || "getOrFill".equals(name))
                && unwrapped instanceof java.util.Map<?, ?> map
                && !JavaClass.of(unwrapped.getClass()).isDeclared(name)) {
            return mapLookupHelperMethod(map, "getOrFill".equals(name));
        }
        if (target instanceof Scope<?> scope) {
            return scope.get(name).get();
        }
        if (unwrapped instanceof Slice slice) {
            return SliceMembers.member(slice, name);
        }
        if (unwrapped instanceof NdSlice ndSlice) {
            return SliceMembers.ndSliceMember(ndSlice, name);
        }
        if (unwrapped instanceof NdArray ndArray) {
            return SliceMembers.ndArrayMember(ndArray, name);
        }
        if (unwrapped instanceof BabbleFlagSet fs) {
            return BabbleFlagSet.member(fs, name);
        }
        if (unwrapped instanceof BabbleFlagSet.Factory factory) {
            return BabbleFlagSet.factoryMember(factory, name);
        }
        if (unwrapped != null && unwrapped.getClass().isArray()) {
            return ArraySupport.member(unwrapped, name);
        }
        if (isJavaObject(target)) {
            // BIP077-D6: synthetic xs.copy() on core collections (list, set, map) when the concrete
            // Java class does not declare its own copy() method.
            if ("copy".equals(name) && !JavaClass.of(target.getClass()).isDeclared("copy")) {
                if (target instanceof java.util.List<?> list) {
                    return collectionCopyMethod(list, 0);
                }
                if (target instanceof java.util.SortedSet<?> set) {
                    return collectionCopyMethod(set, 1);
                }
                if (target instanceof java.util.Set<?> set) {
                    return collectionCopyMethod(set, 2);
                }
                if (target instanceof java.util.SortedMap<?, ?> map) {
                    return collectionCopyMethod(map, 3);
                }
                if (target instanceof java.util.Map<?, ?> map) {
                    return collectionCopyMethod(map, 4);
                }
            }
            // BIP077-D4: synthetic xs.at(i) on core list when concrete Java class does not declare
            // its own at() method.
            if ("at".equals(name)
                    && target instanceof java.util.List<?>
                    && !JavaClass.of(target.getClass()).isDeclared("at")) {
                return JavaObject.member(target, "get");
            }
            // BIP106-D3: synthetic xs.removeAt(i) on core list.
            if ("removeAt".equals(name)
                    && target instanceof java.util.List<?> list
                    && !JavaClass.of(target.getClass()).isDeclared("removeAt")) {
                return listRemoveAtMethod(list);
            }
            // BIP077-D6: synthetic xs.slice(start, end = xs.size()) on core list.
            if ("slice".equals(name)
                    && target instanceof java.util.List<?> list
                    && !JavaClass.of(target.getClass()).isDeclared("slice")) {
                return listSliceMethod(list);
            }
            // As Java calls return them: not wrapped, but their methods are as callable.
            return JavaObject.member(target, name);
        }
        if ("toUnsignedInt".equals(name)) {
            if (target instanceof Byte b) {
                int unsigned = Byte.toUnsignedInt(b);
                return (Callable)
                        (rt, args, names, site) -> {
                            if (args.length != 0) {
                                throw new BabbleException(
                                        "toUnsignedInt() takes 0 arguments, "
                                                + args.length
                                                + " given");
                            }
                            return unsigned;
                        };
            }
            if (target instanceof Short s) {
                int unsigned = Short.toUnsignedInt(s);
                return (Callable)
                        (rt, args, names, site) -> {
                            if (args.length != 0) {
                                throw new BabbleException(
                                        "toUnsignedInt() takes 0 arguments, "
                                                + args.length
                                                + " given");
                            }
                            return unsigned;
                        };
            }
        }
        if ("toUnsignedLong".equals(name) && target instanceof Integer iv) {
            long unsigned = Integer.toUnsignedLong(iv);
            return (Callable)
                    (rt, args, names, site) -> {
                        if (args.length != 0) {
                            throw new BabbleException(
                                    "toUnsignedLong() takes 0 arguments, "
                                            + args.length
                                            + " given");
                        }
                        return unsigned;
                    };
        }
        if (isBoxedPrimitive(target) && JavaClass.of(target.getClass()).isDeclared(name)) {
            return JavaObject.member(target, name);
        }
        throw new BabbleException("Not a scope: " + targetText);
    }

    private static final String[] LIST_SLICE_PARAMS = {"start", "end"};
    private static final String[] MAP_LOOKUP_PARAMS = {"key", "builder"};

    @SuppressWarnings("unchecked")
    private static Callable mapLookupHelperMethod(java.util.Map<?, ?> map, boolean fill) {
        return (rt, args, names, site) -> {
            Arguments.Binder b = Arguments.binder(MAP_LOOKUP_PARAMS, args, names);
            Object key = b.take(0);
            if (key == Arguments.MISSING) throw b.missing(0);
            Object builderObj = b.take(1);
            if (builderObj == Arguments.MISSING) throw b.missing(1);
            b.rejectLeftovers();
            Callable builder = Calls.callable(builderObj, site);
            if (fill) {
                return ((java.util.Map<Object, Object>) map)
                        .computeIfAbsent(key, k -> invokeMapBuilder(builder, k, rt, site));
            }
            Object existing = map.get(key);
            if (existing != null) {
                return existing;
            }
            return invokeMapBuilder(builder, key, rt, site);
        };
    }

    private static Object invokeMapBuilder(
            Callable builder, Object key, ScriptRuntime rt, org.babblelang.common.CallSite site) {
        BabbleFunction bf = null;
        if (builder instanceof BabbleFunction f) {
            bf = f;
        } else if (builder instanceof BoundMethod bm) {
            bf = bm.function();
        }
        if (bf != null) {
            boolean zeroOnly = bf.minArity() == 0 && bf.maxArity() == 0 && bf.restIndex() < 0;
            return builder.call(rt, zeroOnly ? Arguments.NONE : new Object[] {key}, null, site);
        }
        if (builder instanceof OverloadSet ov && ov.acceptsZeroArgs()) {
            return builder.call(rt, Arguments.NONE, null, site);
        }
        return builder.call(rt, new Object[] {key}, null, site);
    }

    private static Callable listRemoveAtMethod(java.util.List<?> list) {
        return (rt, args, names, site) -> {
            if (args.length != 1 || names != null) {
                throw new BabbleException(
                        "removeAt(index) takes 1 positional argument, " + args.length + " given");
            }
            if (!(args[0] instanceof Number n)) {
                throw new BabbleException("Not an integer: " + args[0]);
            }
            return list.remove(n.intValue());
        };
    }

    /**
     * Synthetic Babble collection helpers ({@code copy}, {@code slice}, {@code toArray}, {@code
     * getOrBuild}, {@code getOrFill}, {@code equals}, {@code hashCode}, {@code toString}) on Babble
     * instances implementing open collections when the class itself does not override them.
     */
    static Callable syntheticCollectionMember(Object instance, String name) {
        Object viewed = Faces.face(instance);
        if ("copy".equals(name)) {
            if (viewed instanceof java.util.List<?> list) {
                return collectionCopyMethod(list, 0);
            }
            if (viewed instanceof java.util.SortedSet<?> set) {
                return collectionCopyMethod(set, 1);
            }
            if (viewed instanceof java.util.Set<?> set) {
                return collectionCopyMethod(set, 2);
            }
            if (viewed instanceof java.util.SortedMap<?, ?> map) {
                return collectionCopyMethod(map, 3);
            }
            if (viewed instanceof java.util.Map<?, ?> map) {
                return collectionCopyMethod(map, 4);
            }
        }
        if ("slice".equals(name) && viewed instanceof java.util.List<?> list) {
            return listSliceMethod(list);
        }
        if ("toArray".equals(name) && viewed instanceof java.util.List<?> list) {
            return (rt, args, names, site) -> {
                if (args.length != 0) {
                    throw new BabbleException(
                            "toArray() takes 0 arguments, " + args.length + " given");
                }
                return Spreads.asArray(list, Object.class, rt);
            };
        }
        if (("getOrBuild".equals(name) || "getOrFill".equals(name))
                && viewed instanceof java.util.Map<?, ?> map) {
            return mapLookupHelperMethod(map, "getOrFill".equals(name));
        }
        if (CollectionEquality.isByContents(viewed.getClass())) {
            switch (name) {
                case "equals" -> {
                    return (rt, args, names, site) -> {
                        if (args.length != 1 || names != null) {
                            throw new BabbleException(
                                    "equals(other) takes 1 positional argument, "
                                            + args.length
                                            + " given");
                        }
                        return CollectionEquality.equal(instance, args[0]);
                    };
                }
                case "hashCode" -> {
                    return (rt, args, names, site) -> {
                        if (args.length != 0) {
                            throw new BabbleException(
                                    "hashCode() takes 0 arguments, " + args.length + " given");
                        }
                        return CollectionEquality.hash(instance);
                    };
                }
                case "toString" -> {
                    return (rt, args, names, site) -> {
                        if (args.length != 0) {
                            throw new BabbleException(
                                    "toString() takes 0 arguments, " + args.length + " given");
                        }
                        return CollectionEquality.format(instance);
                    };
                }
                default -> {}
            }
        }
        return null;
    }

    private static Callable listSliceMethod(java.util.List<?> list) {
        return (rt, args, names, site) -> {
            Arguments.Binder b = Arguments.binder(LIST_SLICE_PARAMS, args, names);
            Object startObj = b.take(0);
            if (startObj == Arguments.MISSING) throw b.missing(0);
            Object endObj = b.take(1);
            b.rejectLeftovers();
            int start = ((Number) startObj).intValue();
            int end = endObj == Arguments.MISSING ? list.size() : ((Number) endObj).intValue();
            return CoreCollections.listSliceRange(list, start, end);
        };
    }

    private static Callable collectionCopyMethod(Object target, int kind) {
        return (rt, args, names, site) -> {
            if (args.length != 0) {
                throw new BabbleException("copy() takes 0 arguments, " + args.length + " given");
            }
            return switch (kind) {
                case 0 -> CoreCollections.listFrom((java.util.List<?>) target);
                case 1 -> CoreCollections.sortedSetFrom((java.util.SortedSet<?>) target, null, rt);
                case 2 -> CoreCollections.setFrom((java.util.Set<?>) target);
                case 3 ->
                        CoreCollections.sortedMapFrom((java.util.SortedMap<?, ?>) target, null, rt);
                default -> CoreCollections.mapFrom((java.util.Map<?, ?>) target);
            };
        };
    }

    private static boolean isBoxedPrimitive(Object target) {
        return target instanceof Byte
                || target instanceof Short
                || target instanceof Integer
                || target instanceof Long
                || target instanceof Float16
                || target instanceof BFloat16
                || target instanceof Float
                || target instanceof Double
                || target instanceof Boolean
                || target instanceof Character;
    }

    /**
     * A Java object with Java members (including {@code String}), as opposed to Babble's memberless
     * values: null, the 8 primitive scalars, and callables (BIP011-D5).
     */
    private static boolean isJavaObject(Object target) {
        return target != null && !isBoxedPrimitive(target) && !(target instanceof Callable);
    }

    /**
     * Whether {@code target} is a Babble instance or scope with a public member named {@code name}.
     */
    public static boolean hasMember(Object target, String name) {
        if (target instanceof HasMembers members) {
            try {
                members.getMember(name, false);
                return true;
            } catch (BabbleException e) {
                return false;
            }
        }
        if (BabbleObjects.isCompiledInstance(target)) {
            BabbleClass cls = BabbleObjects.babbleClass(target);
            return cls != null && cls.shape().memberIndex(name) >= 0;
        }
        return false;
    }

    /** {@code this.name} */
    public static Object selectOwn(Object thiz, String name) {
        if (thiz instanceof HasMembers members) {
            return members.getMember(name, true);
        }
        if (BabbleObjects.isCompiledInstance(thiz)) {
            return BabbleObjects.getMember(thiz, name, true);
        }
        return select(thiz, name, "this");
    }

    /**
     * Checks the target of a member assignment. This runs before the assigned value is evaluated,
     * as the target comes first in the source.
     */
    public static Object assignable(Object target, String targetText) {
        if (!(target instanceof HasMembers)
                && !BabbleObjects.isCompiledInstance(target)
                && !(target instanceof Scope<?>)
                && !isJavaObject(target)) {
            throw new BabbleException("Not an assignable scope: " + targetText);
        }
        return target;
    }

    @SuppressWarnings("unchecked")
    public static Object assign(Object target, Object value, String name) {
        if (target instanceof HasMembers members) {
            members.setMember(name, value, false);
        } else if (BabbleObjects.isCompiledInstance(target)) {
            BabbleObjects.setMember(target, name, value, false);
        } else if (target instanceof JavaClass
                || target instanceof JavaValue
                || isJavaObject(target)) {
            // A Java field: a class's static one, or an object's.
            JavaObject.assign(target, name, value);
        } else {
            ((Scope<Object>) target).get(name).assign(value);
        }
        return value;
    }

    /** {@code this.name = value} */
    public static Object assignOwn(Object thiz, Object value, String name) {
        if (thiz instanceof HasMembers members) {
            members.setMember(name, value, true);
            return value;
        }
        if (BabbleObjects.isCompiledInstance(thiz)) {
            BabbleObjects.setMember(thiz, name, value, true);
            return value;
        }
        return assign(assignable(thiz, "this"), value, name);
    }

    public static BabbleException notAScope(String targetText) {
        return new BabbleException("Not a scope: " + targetText);
    }

    public static BabbleException notAssignable(String targetText) {
        return new BabbleException("Not an assignable scope: " + targetText);
    }

    static BabbleException noSuchMember(String name) {
        return new BabbleException("No such member: " + name);
    }

    static BabbleException isPrivate(String name) {
        return new BabbleException(name + " is private");
    }

    public static BabbleException usedBeforeDefinition(String name) {
        return new BabbleException("Member used before definition: " + name);
    }

    static BabbleException cannotAssignMethod(String name) {
        return new BabbleException("Cannot assign method: " + name);
    }

    static BabbleException readOnly(String name) {
        return new BabbleException("Value members are read-only: " + name);
    }

    static BabbleException cannotAssignDef(String name) {
        return new BabbleException("Cannot assign to def member: " + name);
    }
}
