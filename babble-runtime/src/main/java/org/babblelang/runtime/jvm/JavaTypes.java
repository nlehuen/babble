package org.babblelang.runtime.jvm;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Facts about Java types that the interop needs. */
public final class JavaTypes {
    private static final Map<Class<?>, Class<?>> BOXES =
            Map.of(
                    boolean.class, Boolean.class,
                    byte.class, Byte.class,
                    char.class, Character.class,
                    short.class, Short.class,
                    int.class, Integer.class,
                    long.class, Long.class,
                    float.class, Float.class,
                    double.class, Double.class,
                    void.class, Void.class);

    /** Widening numeric primitive conversions (BIP011-D4: char is strictly non-numeric). */
    private static final Map<Class<?>, List<Class<?>>> WIDENINGS =
            Map.of(
                    Byte.class,
                            List.of(
                                    Short.class,
                                    Integer.class,
                                    Long.class,
                                    Float.class,
                                    Double.class),
                    Short.class, List.of(Integer.class, Long.class, Float.class, Double.class),
                    Integer.class, List.of(Long.class, Float.class, Double.class),
                    Long.class, List.of(Float.class, Double.class),
                    Float16.class, List.of(Float.class, Double.class),
                    BFloat16.class, List.of(Float.class, Double.class),
                    Float.class, List.of(Double.class));

    private static final ClassValue<Method> FUNCTIONAL_METHODS =
            new ClassValue<>() {
                @Override
                protected Method computeValue(Class<?> type) {
                    List<Method> methods = abstractMethods(type);
                    // The same method can be inherited through several superinterfaces.
                    Method single = null;
                    for (Method m : methods) {
                        if (single == null) {
                            single = m;
                        } else if (!(single.getName().equals(m.getName())
                                && single.getParameterCount() == m.getParameterCount())) {
                            return NONE;
                        } else if (isMoreSpecific(m, single)) {
                            single = m;
                        }
                    }
                    return single == null ? NONE : single;
                }
            };
    private static final Method NONE;

    static {
        try {
            NONE = Object.class.getMethod("toString");
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException(e);
        }
    }

    private JavaTypes() {}

    /**
     * Whether code outside a class's module can call its public members: the class and every class
     * enclosing it are public, and its package is exported. Objects Java returns are often of
     * classes that aren't, as {@code List.of()}'s are.
     */
    public static boolean isAccessible(Class<?> type) {
        for (Class<?> c = type; c != null; c = c.getEnclosingClass()) {
            if (!Modifier.isPublic(c.getModifiers())) {
                return false;
            }
        }
        return type.getModule().isExported(type.getPackageName());
    }

    /**
     * A method that can be invoked from Babble: the method itself when its class is accessible,
     * else the method it implements or overrides in an accessible superclass or interface, which
     * dispatches to it. Null when there is none.
     */
    public static Method accessible(Method method) {
        if (isAccessible(method.getDeclaringClass())) {
            return method;
        }
        java.util.ArrayDeque<Class<?>> types = new java.util.ArrayDeque<>();
        java.util.Set<Class<?>> seen = new java.util.HashSet<>();
        types.add(method.getDeclaringClass());
        while (!types.isEmpty()) {
            Class<?> type = types.poll();
            if (!seen.add(type)) {
                continue;
            }
            if (type != method.getDeclaringClass() && isAccessible(type)) {
                try {
                    return type.getMethod(method.getName(), method.getParameterTypes());
                } catch (NoSuchMethodException e) {
                    // Not one of this type's: look further up.
                }
            }
            if (type.getSuperclass() != null) {
                types.add(type.getSuperclass());
            }
            types.addAll(java.util.Arrays.asList(type.getInterfaces()));
        }
        return null;
    }

    /**
     * The methods of that name a call may resolve to. Bridge and synthetic methods duplicate a real
     * one with erased parameters, and would only ever add spurious ambiguity, except a bridge that
     * makes public a method a non-public superclass declares ({@code StringBuilder.length()}, from
     * {@code AbstractStringBuilder}): it is the method's only accessible form, and no real method
     * of that name has its arity.
     */
    public static List<Method> methods(Class<?> type, String name) {
        List<Method> real = new ArrayList<>();
        List<Method> bridges = new ArrayList<>();
        for (Method method : type.getMethods()) {
            if (method.getName().equals(name)) {
                (method.isBridge() || method.isSynthetic() ? bridges : real).add(method);
            }
        }
        for (Method bridge : bridges) {
            if (real.stream().noneMatch(m -> m.getParameterCount() == bridge.getParameterCount())) {
                real.add(bridge);
            }
        }
        return real;
    }

    public static Class<?> box(Class<?> type) {
        return type.isPrimitive() ? BOXES.get(type) : type;
    }

    public static int unboxInt(Object value) {
        if (value == null) {
            throw new BabbleException("Type error: expected int, got null");
        }
        return ((Integer) value).intValue();
    }

    public static double unboxDouble(Object value) {
        if (value == null) {
            throw new BabbleException("Type error: expected double, got null");
        }
        return ((Double) value).doubleValue();
    }

    public static boolean unboxBool(Object value) {
        if (value == null) {
            throw new BabbleException("Type error: expected bool, got null");
        }
        return ((Boolean) value).booleanValue();
    }

    public static byte unboxByte(Object value) {
        if (value == null) {
            throw new BabbleException("Type error: expected byte, got null");
        }
        return ((Byte) value).byteValue();
    }

    public static short unboxShort(Object value) {
        if (value == null) {
            throw new BabbleException("Type error: expected short, got null");
        }
        return ((Short) value).shortValue();
    }

    public static long unboxLong(Object value) {
        if (value == null) {
            throw new BabbleException("Type error: expected long, got null");
        }
        return ((Long) value).longValue();
    }

    public static float unboxFloat(Object value) {
        if (value == null) {
            throw new BabbleException("Type error: expected float, got null");
        }
        return ((Float) value).floatValue();
    }

    public static short unboxFloat16(Object value) {
        if (value == null) {
            throw new BabbleException("Type error: expected float16, got null");
        }
        if (!(value instanceof Float16 f16)) {
            throw new BabbleException("Type error: expected float16, got " + Types.describe(value));
        }
        return f16.rawBits();
    }

    public static short unboxBFloat16(Object value) {
        if (value == null) {
            throw new BabbleException("Type error: expected bfloat16, got null");
        }
        if (!(value instanceof BFloat16 bf16)) {
            throw new BabbleException(
                    "Type error: expected bfloat16, got " + Types.describe(value));
        }
        return bf16.rawBits();
    }

    public static char unboxChar(Object value) {
        if (value == null) {
            throw new BabbleException("Type error: expected char, got null");
        }
        return ((Character) value).charValue();
    }

    public static boolean isWidening(Class<?> from, Class<?> to) {
        return WIDENINGS.getOrDefault(from, List.of()).contains(to);
    }

    public static String describe(Object value) {
        if (value instanceof JavaValue wrapper) {
            value = wrapper.javaValue();
        }
        // An instance by its Babble class: its JVM class depends on the mode.
        BabbleClass cls = BabbleObjects.babbleClass(value);
        if (cls != null) {
            return cls.name();
        }
        return value.getClass().getCanonicalName();
    }

    /**
     * The public methods of Object, which an interface may redeclare without them being abstract
     * methods an implementation has to provide.
     */
    public static boolean isObjectMethod(Method method) {
        try {
            Object.class.getMethod(method.getName(), method.getParameterTypes());
            return true;
        } catch (NoSuchMethodException e) {
            return false;
        }
    }

    /**
     * The abstract methods of an interface that an implementation has to provide: neither default,
     * nor static, nor a public method of Object.
     */
    public static List<Method> abstractMethods(Class<?> type) {
        List<Method> result = new ArrayList<>();
        for (Method method : type.getMethods()) {
            if (Modifier.isAbstract(method.getModifiers()) && !isObjectMethod(method)) {
                result.add(method);
            }
        }
        return result;
    }

    /** The single abstract method of a functional interface, or null. */
    public static Method functionalMethod(Class<?> type) {
        if (!type.isInterface()) {
            return null;
        }
        Method method = FUNCTIONAL_METHODS.get(type);
        return method == NONE ? null : method;
    }

    private static boolean isMoreSpecific(Method candidate, Method current) {
        Class<?>[] cp = candidate.getParameterTypes();
        Class<?>[] cur = current.getParameterTypes();
        boolean strictlyMore = false;
        for (int i = 0; i < cp.length; i++) {
            if (!cur[i].isAssignableFrom(cp[i])) {
                return false;
            }
            if (!cp[i].equals(cur[i])) {
                strictlyMore = true;
            }
        }
        if (!current.getReturnType().isAssignableFrom(candidate.getReturnType())) {
            return false;
        }
        if (!candidate.getReturnType().equals(current.getReturnType())) {
            strictlyMore = true;
        }
        return strictlyMore;
    }

    public static boolean isFunctionalInterface(Class<?> type) {
        return functionalMethod(type) != null;
    }

    /**
     * Converts a value returned by Babble code to what a Java method declares it returns.
     *
     * @param description what is being returned from, for the error message
     */
    public static Object convertResult(Object result, Class<?> type, String description) {
        return convertResult(result, type, description, ScriptRuntime.current());
    }

    public static Object convertResult(
            Object result, Class<?> type, String description, ScriptRuntime rt) {
        if (type == void.class) {
            return null;
        }
        Object value = Faces.toJava(result, type, rt);
        if (type.isPrimitive()) {
            Class<?> boxed = box(type);
            if (boxed.isInstance(value)) {
                return value;
            }
            if (value != null && isWidening(value.getClass(), boxed)) {
                return widen(value, boxed);
            }
        } else if (value == null || type.isInstance(value)) {
            return value;
        }
        throw new org.babblelang.runtime.jvm.BabbleException(
                "Type error: "
                        + description
                        + " must return "
                        + type.getSimpleName()
                        + ", got "
                        + (value == null ? "null" : value.getClass().getSimpleName()));
    }

    /**
     * Checks that a value entering a non-nullable Babble type is non-null, throwing the standard
     * {@code Type error: expected <T>, got null} diagnostic if null.
     */
    public static Object checkNotNull(Object value, String expectedType) {
        if (value == null) {
            throw new BabbleException("Type error: expected " + expectedType + ", got null");
        }
        return value;
    }

    /**
     * Checks a value returned or read from Java against a boxed primitive type that Babble maps to
     * a non-nullable primitive ({@code int}, {@code double}, {@code bool}).
     */
    public static Object checkBoxed(Class<?> returnType, Object value) {
        if (value == null) {
            if (returnType == Integer.class) {
                throw new BabbleException("Type error: expected int, got null");
            }
            if (returnType == Double.class) {
                throw new BabbleException("Type error: expected double, got null");
            }
            if (returnType == Boolean.class) {
                throw new BabbleException("Type error: expected bool, got null");
            }
        }
        return value;
    }

    /**
     * Checks arguments entering Babble from Java through a {@link Faces} adapter against the Java
     * interface method's parameter types (raw Java calls or {@code null} boxed primitives).
     */
    public static Object[] checkParameters(Object[] args, Class<?>[] parameterTypes) {
        for (int i = 0; i < parameterTypes.length; i++) {
            args[i] = checkParameter(args[i], parameterTypes[i]);
        }
        return args;
    }

    static Object checkParameter(Object value, Class<?> type) {
        if (type == Object.class) {
            return value;
        }
        if (type == int.class || type == Integer.class) {
            if (value == null && type == Integer.class) {
                return null;
            }
            if (!(value instanceof Integer)) {
                throw new BabbleException("Type error: expected int, got " + Types.describe(value));
            }
            return value;
        }
        if (type == double.class || type == Double.class) {
            if (value == null && type == Double.class) {
                return null;
            }
            if (value instanceof Double) {
                return value;
            }
            if (value instanceof Integer n) {
                return n.doubleValue();
            }
            throw new BabbleException("Type error: expected double, got " + Types.describe(value));
        }
        if (type == boolean.class || type == Boolean.class) {
            if (value == null && type == Boolean.class) {
                return null;
            }
            if (!(value instanceof Boolean)) {
                throw new BabbleException(
                        "Type error: expected bool, got " + Types.describe(value));
            }
            return value;
        }
        if (type == String.class) {
            if (value != null && !(value instanceof String)) {
                throw new BabbleException(
                        "Type error: expected string, got " + Types.describe(value));
            }
            return value;
        }
        Class<?> expected = box(type);
        Object java = value instanceof JavaValue wrapper ? wrapper.javaValue() : value;
        BabbleClass cls = BabbleObjects.babbleClass(java);
        if (java == null
                || expected.isInstance(java)
                || (cls != null && cls.isJava(expected))
                || (Values.isBabbleCallable(java) && isFunctionalInterface(expected))) {
            return value;
        }
        throw new BabbleException(
                "Type error: expected "
                        + expected.getCanonicalName()
                        + ", got "
                        + Types.describe(value));
    }

    static Object widen(Object value, Class<?> to) {
        if (value instanceof Character c) {
            value = (int) c;
        }
        Number n = (Number) value;
        if (to == Short.class) {
            return n.shortValue();
        } else if (to == Integer.class) {
            return n.intValue();
        } else if (to == Long.class) {
            return n.longValue();
        } else if (to == Float.class) {
            return n.floatValue();
        } else {
            return n.doubleValue();
        }
    }

    /** {@code Appendable.append(CharSequence, int, int)} */
    public static String signature(Method method) {
        StringBuilder result =
                new StringBuilder(method.getDeclaringClass().getSimpleName())
                        .append('.')
                        .append(method.getName())
                        .append('(');
        Class<?>[] parameters = method.getParameterTypes();
        for (int i = 0; i < parameters.length; i++) {
            if (i > 0) {
                result.append(", ");
            }
            result.append(parameters[i].getSimpleName());
        }
        return result.append(')').toString();
    }
}
