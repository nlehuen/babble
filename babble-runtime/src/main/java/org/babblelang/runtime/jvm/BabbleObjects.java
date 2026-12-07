package org.babblelang.runtime.jvm;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import org.babblelang.common.CallSite;
import org.babblelang.common.ClassShape;

/**
 * Runtime view of Babble instances across both modes: {@link InterpretedInstance} for the
 * interpreter, and plain compiled classes whose {@code $babble$*} metadata hooks are cached once
 * per class via {@link ClassValue} (BIP020-D18).
 */
public final class BabbleObjects {
    private static final CallSite TO_STRING =
            new CallSite("<toString>", -1, "toString", new String[0]);

    private record CompiledInfo(
            MethodHandle babbleClass,
            MethodHandle runtime,
            MethodHandle field,
            MethodHandle setField,
            MethodHandle isDefined,
            MethodHandle lookup) {}

    private static final ClassValue<CompiledInfo> COMPILED =
            new ClassValue<>() {
                @Override
                protected CompiledInfo computeValue(Class<?> type) {
                    if (type.isPrimitive()
                            || type.isArray()
                            || type.isInterface()
                            || !Modifier.isPublic(type.getModifiers())) {
                        return null;
                    }
                    Field clsField;
                    try {
                        clsField = type.getDeclaredField("$babble$class");
                    } catch (NoSuchFieldException e) {
                        return null;
                    }
                    if (!Modifier.isPublic(clsField.getModifiers())
                            || clsField.getType() != BabbleClass.class) {
                        return null;
                    }
                    MethodHandles.Lookup publicLookup = MethodHandles.publicLookup();
                    try {
                        MethodHandle babbleClass =
                                publicLookup
                                        .findGetter(type, "$babble$class", BabbleClass.class)
                                        .asType(
                                                MethodType.methodType(
                                                        BabbleClass.class, Object.class));
                        MethodHandle runtime =
                                publicLookup
                                        .findGetter(type, "$babble$rt", ScriptRuntime.class)
                                        .asType(
                                                MethodType.methodType(
                                                        ScriptRuntime.class, Object.class));
                        MethodHandle field =
                                publicLookup
                                        .findVirtual(
                                                type,
                                                "$babble$field",
                                                MethodType.methodType(Object.class, int.class))
                                        .asType(
                                                MethodType.methodType(
                                                        Object.class, Object.class, int.class));
                        MethodHandle setField =
                                publicLookup
                                        .findVirtual(
                                                type,
                                                "$babble$setField",
                                                MethodType.methodType(
                                                        void.class, int.class, Object.class))
                                        .asType(
                                                MethodType.methodType(
                                                        void.class,
                                                        Object.class,
                                                        int.class,
                                                        Object.class));
                        MethodHandle isDefined =
                                findOptionalVirtual(
                                        publicLookup,
                                        type,
                                        "$babble$isDefined",
                                        MethodType.methodType(boolean.class, int.class),
                                        MethodType.methodType(
                                                boolean.class, Object.class, int.class));
                        MethodHandle lookup =
                                findOptionalVirtual(
                                        publicLookup,
                                        type,
                                        "$babble$lookup",
                                        MethodType.methodType(MethodHandles.Lookup.class),
                                        MethodType.methodType(
                                                MethodHandles.Lookup.class, Object.class));
                        return new CompiledInfo(
                                babbleClass, runtime, field, setField, isDefined, lookup);
                    } catch (ReflectiveOperationException e) {
                        throw new IllegalStateException(
                                "Malformed compiled Babble class: " + type.getName(), e);
                    }
                }
            };

    private BabbleObjects() {}

    private static MethodHandle findOptionalVirtual(
            MethodHandles.Lookup publicLookup,
            Class<?> type,
            String name,
            MethodType exactType,
            MethodType adaptedType)
            throws IllegalAccessException {
        try {
            return publicLookup.findVirtual(type, name, exactType).asType(adaptedType);
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    private static CompiledInfo compiledInfo(Object value) {
        return value != null && !(value instanceof DynamicInstance)
                ? COMPILED.get(value.getClass())
                : null;
    }

    private static BabbleClass babbleClass(Object instance, CompiledInfo info) {
        try {
            return (BabbleClass) info.babbleClass.invokeExact(instance);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    private static ScriptRuntime runtime(Object instance, CompiledInfo info) {
        try {
            return (ScriptRuntime) info.runtime.invokeExact(instance);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    private static Object field(CompiledInfo info, Object instance, int index) {
        try {
            return info.field.invokeExact(instance, index);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    private static void setField(CompiledInfo info, Object instance, int index, Object value) {
        try {
            info.setField.invokeExact(instance, index, value);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    @SuppressWarnings("UnusedMethod") // Invoked via MethodHandles.Lookup
    private static BabbleFunction method(
            Object instance, CompiledInfo info, BabbleClass babbleClass, String name) {
        ClassShape shape = babbleClass.shape();
        int index = shape.memberIndex(name);
        if (index >= 0) {
            return shape.isMethod(index)
                            && field(info, instance, index) instanceof BabbleFunction function
                    ? function
                    : null;
        }
        Callable def = babbleClass.defaultMethod(name);
        return def instanceof BabbleFunction bf ? bf : null;
    }

    /** Whether {@code value} is an instance of a Babble class, record, or object (either mode). */
    public static boolean isInstance(Object value) {
        return value instanceof DynamicInstance || isCompiledInstance(value);
    }

    /** Whether {@code value} is a plain compiled Babble instance. */
    public static boolean isCompiledInstance(Object value) {
        return compiledInfo(value) != null;
    }

    /** Whether {@code cls} is a plain compiled Babble class. */
    static boolean isCompiledClass(Class<?> cls) {
        return cls != null && COMPILED.get(cls) != null;
    }

    /**
     * The {@link BabbleClass} that created {@code value}, or null if {@code value} is not a Babble
     * instance.
     */
    public static BabbleClass babbleClass(Object value) {
        if (value instanceof DynamicInstance interpreted) {
            return interpreted.babbleClass();
        }
        CompiledInfo info = compiledInfo(value);
        return info != null ? babbleClass(value, info) : null;
    }

    /** The {@link ScriptRuntime} of the eval that created {@code value}, or null. */
    public static ScriptRuntime runtime(Object value) {
        if (value instanceof DynamicInstance interpreted) {
            return interpreted.runtime();
        }
        CompiledInfo info = compiledInfo(value);
        return info != null ? runtime(value, info) : null;
    }

    public static Object getMember(Object instance, String name, boolean own) {
        if (instance instanceof DynamicInstance interpreted) {
            return interpreted.getMember(name, own);
        }
        CompiledInfo info = compiledInfo(instance);
        if (info == null) {
            throw Members.noSuchMember(name);
        }
        BabbleClass babbleClass = babbleClass(instance, info);
        ClassShape shape = babbleClass.shape();
        int index = shape.memberIndex(name);
        if (index < 0) {
            Callable inherited = babbleClass.defaultMethod(name);
            if (inherited != null) {
                if (inherited instanceof OverloadSet ov) {
                    return ov.bind(instance);
                }
                return new BoundMethod((BabbleFunction) inherited, instance);
            }
            if (!babbleClass.javaDefaultMethods(name).isEmpty()) {
                return new JavaDefaultCall(
                        instance,
                        babbleClass.javaDefaultMethods(name),
                        babbleClass.name() + "." + name);
            }
            if (instance instanceof Enum<?> en) {
                if ("toString".equals(name)) {
                    return new BoundMethod((thiz, rt, args, names, site) -> en.toString(), en);
                }
                if ("compareTo".equals(name)) {
                    return new BoundMethod(
                            (thiz, rt, args, names, site) ->
                                    enumCompareToArg(en, babbleClass, args),
                            en);
                }
            }
            throw Members.noSuchMember(name);
        }
        if (shape.isPrivate(index) && !own) {
            throw Members.isPrivate(name);
        }
        Object value = field(info, instance, index);
        if (value == Undefined.UNDEFINED) {
            throw Members.usedBeforeDefinition(name);
        }
        if (shape.isMethod(index)) {
            if (value instanceof OverloadSet ov) {
                return ov.bind(instance);
            }
            return new BoundMethod((BabbleFunction) value, instance);
        }
        return value;
    }

    public static void setMember(Object instance, String name, Object value, boolean own) {
        if (instance instanceof DynamicInstance interpreted) {
            interpreted.setMember(name, value, own);
            return;
        }
        CompiledInfo info = compiledInfo(instance);
        if (info == null) {
            throw Members.noSuchMember(name);
        }
        BabbleClass babbleClass = babbleClass(instance, info);
        ClassShape shape = babbleClass.shape();
        int index = shape.memberIndex(name);
        if (index < 0) {
            if (babbleClass.defaultMethod(name) != null
                    || !babbleClass.javaDefaultMethods(name).isEmpty()) {
                throw Members.cannotAssignMethod(name);
            }
            throw Members.noSuchMember(name);
        }
        if (shape.isPrivate(index) && !own) {
            throw Members.isPrivate(name);
        }
        if (shape.isMethod(index)) {
            throw Members.cannotAssignMethod(name);
        }
        if (shape.isValue()) {
            throw Members.readOnly(name);
        }
        if (!shape.isMutable(index)) {
            throw Members.cannotAssignDef(name);
        }
        if (field(info, instance, index) == Undefined.UNDEFINED) {
            throw Members.usedBeforeDefinition(name);
        }
        setField(info, instance, index, Types.check(value, shape.memberType(index)));
    }

    static BabbleFunction method(Object instance, String name) {
        Object m = methodOrOverload(instance, name);
        return m instanceof BabbleFunction bf ? bf : null;
    }

    static Object methodOrOverload(Object instance, String name) {
        if (instance instanceof DynamicInstance interpreted) {
            return interpreted.methodOrOverload(name);
        }
        CompiledInfo info = compiledInfo(instance);
        if (info == null) {
            return null;
        }
        BabbleClass babbleClass = babbleClass(instance, info);
        int index = babbleClass.shape().memberIndex(name);
        if (index >= 0) {
            return babbleClass.shape().isMethod(index) ? field(info, instance, index) : null;
        }
        return babbleClass.defaultMethod(name);
    }

    /** Whether a compiled primitive member has been defined. */
    public static boolean isMemberDefined(Object instance, int index) {
        CompiledInfo info = compiledInfo(instance);
        if (info != null && info.isDefined != null) {
            try {
                return (boolean) info.isDefined.invokeExact(instance, index);
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Throwable t) {
                throw new IllegalStateException(t);
            }
        }
        return true;
    }

    static MethodHandles.Lookup javaDefaultLookup(Object instance) {
        CompiledInfo info = compiledInfo(instance);
        if (info != null && info.lookup != null) {
            try {
                return (MethodHandles.Lookup) info.lookup.invokeExact(instance);
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Throwable t) {
                throw new IllegalStateException(t);
            }
        }
        return null;
    }

    /**
     * Value-based structural identity for Babble {@code record}s ({@link Values#same}): same
     * runtime {@link BabbleClass} and all non-method fields pairwise {@link Values#same}.
     */
    static boolean sameRecord(Object a, Object b) {
        if (a instanceof DynamicInstance da) {
            if (!(b instanceof DynamicInstance db) || da.babbleClass() != db.babbleClass()) {
                return false;
            }
            ClassShape shape = da.babbleClass().shape();
            if (!shape.isValue()) {
                return false;
            }
            for (int i = 0; i < shape.memberCount(); i++) {
                if (!shape.isMethod(i) && !Values.same(da.rawField(i), db.rawField(i))) {
                    return false;
                }
            }
            return true;
        }
        if (a.getClass() != b.getClass()) {
            return false;
        }
        CompiledInfo info = compiledInfo(a);
        if (info == null) {
            return false;
        }
        BabbleClass cls = babbleClass(a, info);
        if (cls != babbleClass(b, info) || !cls.shape().isValue()) {
            return false;
        }
        ClassShape shape = cls.shape();
        for (int i = 0; i < shape.memberCount(); i++) {
            if (!shape.isMethod(i) && !Values.same(field(info, a, i), field(info, b, i))) {
                return false;
            }
        }
        return true;
    }

    private static int enumCompareToArg(Enum<?> en, BabbleClass babbleClass, Object[] args) {
        if (args.length != 1) {
            throw new BabbleException("compareTo expects 1 argument");
        }
        if (!(args[0] instanceof Enum<?> other)
                || other.getDeclaringClass() != en.getDeclaringClass()) {
            throw new BabbleException(
                    "Cannot compare " + babbleClass.name() + " and " + Types.describe(args[0]));
        }
        return en.ordinal() - other.ordinal();
    }

    /** Generated {@code toString()} target for plain compiled classes. */
    public static String toString(Object instance) {
        if (instance instanceof DynamicInstance interpreted) {
            return interpreted.toString();
        }
        CompiledInfo info = compiledInfo(instance);
        if (info == null) {
            return String.valueOf(instance);
        }
        BabbleClass babbleClass = babbleClass(instance, info);
        Object ts = methodOrOverload(instance, "toString");
        if (ts instanceof BabbleFunction toString && toString.minArity() == 0) {
            return String.valueOf(
                    toString.invoke(
                            instance, runtime(instance, info), Arguments.NONE, null, TO_STRING));
        }
        if (ts instanceof OverloadSet ov && ov.acceptsZeroArgs()) {
            return String.valueOf(
                    ov.bind(instance)
                            .call(runtime(instance, info), Arguments.NONE, null, TO_STRING));
        }
        if (instance instanceof Enum<?> en) {
            return en.name();
        }
        ClassShape shape = babbleClass.shape();
        if (!shape.isValue()) {
            return babbleClass.name()
                    + "@"
                    + Integer.toHexString(System.identityHashCode(instance));
        }
        StringBuilder result = new StringBuilder(babbleClass.name()).append('(');
        boolean first = true;
        for (int i = 0; i < shape.memberCount(); i++) {
            if (!shape.isMethod(i) && !shape.isPrivate(i)) {
                if (!first) {
                    result.append(", ");
                }
                result.append(shape.member(i))
                        .append(": ")
                        .append(ErrorFormat.format(field(info, instance, i)));
                first = false;
            }
        }
        return result.append(')').toString();
    }
}
