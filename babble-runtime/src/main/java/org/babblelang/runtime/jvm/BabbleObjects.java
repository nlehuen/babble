package org.babblelang.runtime.jvm;

import java.lang.invoke.MethodHandles;
import org.babblelang.common.CallSite;
import org.babblelang.common.ClassShape;

/**
 * Runtime view of Babble instances across both modes: {@link InterpretedInstance} for the
 * interpreter, and plain compiled classes implementing {@link BabbleCompiledObject} ({@code
 * BIP020-D18}, {@code BIP061-I6}).
 */
public final class BabbleObjects {
    private static final CallSite TO_STRING =
            new CallSite("<toString>", -1, "toString", new String[0]);

    private BabbleObjects() {}

    /** Whether {@code value} is an instance of a Babble class, record, or object (either mode). */
    public static boolean isInstance(Object value) {
        return value instanceof DynamicInstance || value instanceof BabbleCompiledObject;
    }

    /**
     * {@code java.lang.Object}'s {@code equals}, {@code hashCode} or {@code toString} of an
     * interpreted instance whose class implements Java interfaces, as a method: a Java interface
     * type exposes them, and compiled instances have them (BIP032 round 28). Null for other names
     * or classes.
     */
    static BoundMethod objectMethod(DynamicInstance instance, String name) {
        if (instance.babbleClass().javaInterfaces().length == 0) {
            return null;
        }
        return switch (name) {
            case "equals" ->
                    new BoundMethod(
                            (thiz, rt, args, names, site) -> thiz.equals(args[0]), instance);
            case "hashCode" ->
                    new BoundMethod((thiz, rt, args, names, site) -> thiz.hashCode(), instance);
            case "toString" ->
                    new BoundMethod((thiz, rt, args, names, site) -> thiz.toString(), instance);
            default -> null;
        };
    }

    /** Whether {@code value} is a plain compiled Babble instance. */
    public static boolean isCompiledInstance(Object value) {
        return value instanceof BabbleCompiledObject;
    }

    /** Whether {@code cls} is a plain compiled Babble class. */
    static boolean isCompiledClass(Class<?> cls) {
        return cls != null
                && !cls.isInterface()
                && BabbleCompiledObject.class.isAssignableFrom(cls);
    }

    /**
     * The {@link BabbleClass} that created {@code value}, or null if {@code value} is not a Babble
     * instance.
     */
    public static BabbleClass babbleClass(Object value) {
        if (value instanceof DynamicInstance interpreted) {
            return interpreted.babbleClass();
        }
        if (value instanceof BabbleCompiledObject compiled) {
            return compiled.$babble$class();
        }
        return null;
    }

    /** The {@link ScriptRuntime} of the eval that created {@code value}, or null. */
    public static ScriptRuntime runtime(Object value) {
        if (value instanceof DynamicInstance interpreted) {
            return interpreted.runtime();
        }
        if (value instanceof BabbleCompiledObject compiled) {
            ScriptRuntime rt = compiled.$babble$rt();
            return rt != null ? rt : ScriptRuntime.current();
        }
        return null;
    }

    public static Object getMember(Object instance, String name, boolean own) {
        if (instance instanceof DynamicInstance interpreted) {
            return interpreted.getMember(name, own);
        }
        if (!(instance instanceof BabbleCompiledObject compiled)) {
            throw Members.noSuchMember(name);
        }
        BabbleClass babbleClass = compiled.$babble$class();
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
            Callable synthetic = Members.syntheticCollectionMember(instance, name);
            if (synthetic != null) {
                return synthetic;
            }
            throw Members.noSuchMember(name);
        }
        if (shape.isPrivate(index) && !own) {
            throw Members.isPrivate(name);
        }
        Object value = compiled.$babble$field(index);
        if (value == Undefined.UNDEFINED) {
            throw Members.usedBeforeDefinition(name);
        }
        if (shape.isMethod(index)) {
            value = babbleClass.augmentOpenMethod(name, value);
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
        if (!(instance instanceof BabbleCompiledObject compiled)) {
            throw Members.noSuchMember(name);
        }
        BabbleClass babbleClass = compiled.$babble$class();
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
        if (compiled.$babble$field(index) == Undefined.UNDEFINED) {
            throw Members.usedBeforeDefinition(name);
        }
        compiled.$babble$setField(index, Types.check(value, shape.memberType(index)));
    }

    static BabbleFunction method(Object instance, String name) {
        Object m = methodOrOverload(instance, name);
        return m instanceof BabbleFunction bf ? bf : null;
    }

    static Object methodOrOverload(Object instance, String name) {
        if (instance instanceof DynamicInstance interpreted) {
            return interpreted.methodOrOverload(name);
        }
        if (!(instance instanceof BabbleCompiledObject compiled)) {
            return null;
        }
        BabbleClass babbleClass = compiled.$babble$class();
        int index = babbleClass.shape().memberIndex(name);
        if (index >= 0) {
            return babbleClass.shape().isMethod(index)
                    ? babbleClass.augmentOpenMethod(name, compiled.$babble$field(index))
                    : null;
        }
        return babbleClass.defaultMethod(name);
    }

    /** Whether a compiled primitive member has been defined. */
    public static boolean isMemberDefined(Object instance, int index) {
        return !(instance instanceof BabbleCompiledObject compiled)
                || compiled.$babble$isDefined(index);
    }

    static MethodHandles.Lookup javaDefaultLookup(Object instance) {
        return instance instanceof BabbleCompiledObject compiled ? compiled.$babble$lookup() : null;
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
        if (a.getClass() != b.getClass()
                || !(a instanceof BabbleCompiledObject ca)
                || !(b instanceof BabbleCompiledObject cb)) {
            return false;
        }
        BabbleClass cls = ca.$babble$class();
        if (cls != cb.$babble$class() || !cls.shape().isValue()) {
            return false;
        }
        ClassShape shape = cls.shape();
        for (int i = 0; i < shape.memberCount(); i++) {
            if (!shape.isMethod(i) && !Values.same(ca.$babble$field(i), cb.$babble$field(i))) {
                return false;
            }
        }
        return true;
    }

    private static int enumCompareToArg(Enum<?> en, BabbleClass babbleClass, Object[] args) {
        if (args.length != 1) {
            throw new BabbleException("compareTo expects 1 argument");
        }
        if (args[0] == null || args[0].getClass() != en.getDeclaringClass()) {
            throw new BabbleException(
                    "Cannot compare " + babbleClass.name() + " and " + Types.describe(args[0]));
        }
        return en.ordinal() - ((Enum<?>) args[0]).ordinal();
    }

    /** Generated {@code toString()} target for plain compiled classes. */
    public static String toString(Object instance) {
        if (instance instanceof DynamicInstance interpreted) {
            return interpreted.toString();
        }
        if (!(instance instanceof BabbleCompiledObject compiled)) {
            return String.valueOf(instance);
        }
        BabbleClass babbleClass = compiled.$babble$class();
        Object ts = methodOrOverload(instance, "toString");
        if (ts instanceof BabbleFunction toString && toString.minArity() == 0) {
            ScriptRuntime rt = compiled.$babble$rt();
            return ScriptRuntime.withIfAbsent(
                    rt,
                    () ->
                            String.valueOf(
                                    toString.invoke(
                                            instance,
                                            rt != null ? rt : ScriptRuntime.current(),
                                            Arguments.NONE,
                                            null,
                                            TO_STRING)));
        }
        if (ts instanceof OverloadSet ov && ov.acceptsZeroArgs()) {
            ScriptRuntime rt = compiled.$babble$rt();
            return ScriptRuntime.withIfAbsent(
                    rt,
                    () ->
                            String.valueOf(
                                    ov.bind(instance)
                                            .call(
                                                    rt != null ? rt : ScriptRuntime.current(),
                                                    Arguments.NONE,
                                                    null,
                                                    TO_STRING)));
        }
        if (instance instanceof Enum<?> en) {
            return en.name();
        }
        if (babbleClass.comparedByContents()) {
            return CollectionEquality.format(instance);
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
                        .append(ErrorFormat.format(compiled.$babble$field(i)));
                first = false;
            }
        }
        return result.append(')').toString();
    }
}
