package org.babblelang.analysis.interop;

import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.List;

/**
 * Lightweight JVM type and method descriptor helpers built directly on JDK 25 {@link Class} and
 * {@link java.lang.constant} APIs ({@code BIP018}, {@code BIP098-D1}).
 */
public final class JvmDescriptors {
    private JvmDescriptors() {}

    /**
     * Returns the JVM internal name for {@code cls} (e.g. {@code java/lang/String}, {@code [I}).
     */
    public static String internalName(Class<?> cls) {
        return cls.getName().replace('.', '/');
    }

    /**
     * Returns the JVM field descriptor for {@code cls} (e.g. {@code I}, {@code
     * Ljava/lang/String;}).
     */
    public static String descriptor(Class<?> cls) {
        if (cls.isPrimitive()) {
            return String.valueOf(primitiveDescriptorChar(cls));
        }
        StringBuilder sb = new StringBuilder(32);
        appendDescriptor(sb, cls);
        return sb.toString();
    }

    /**
     * Appends the JVM field descriptor of {@code cls} directly to {@code sb} without extra strings.
     */
    public static void appendDescriptor(StringBuilder sb, Class<?> cls) {
        Class<?> c = cls;
        while (c.isArray()) {
            sb.append('[');
            c = c.getComponentType();
        }
        if (c.isPrimitive()) {
            sb.append(primitiveDescriptorChar(c));
        } else {
            sb.append('L');
            String name = c.getName();
            int len = name.length();
            for (int i = 0; i < len; i++) {
                char ch = name.charAt(i);
                sb.append(ch == '.' ? '/' : ch);
            }
            sb.append(';');
        }
    }

    private static char primitiveDescriptorChar(Class<?> cls) {
        if (cls == int.class) return 'I';
        if (cls == void.class) return 'V';
        if (cls == boolean.class) return 'Z';
        if (cls == long.class) return 'J';
        if (cls == double.class) return 'D';
        if (cls == byte.class) return 'B';
        if (cls == char.class) return 'C';
        if (cls == short.class) return 'S';
        return 'F';
    }

    /** Returns the JVM method descriptor for {@code method}. */
    public static String methodDescriptor(Method method) {
        StringBuilder sb = new StringBuilder(64);
        sb.append('(');
        for (Class<?> pt : method.getParameterTypes()) {
            appendDescriptor(sb, pt);
        }
        sb.append(')');
        appendDescriptor(sb, method.getReturnType());
        return sb.toString();
    }

    /** Returns the JVM constructor descriptor for {@code ctor}. */
    public static String constructorDescriptor(Constructor<?> ctor) {
        StringBuilder sb = new StringBuilder(64);
        sb.append('(');
        for (Class<?> pt : ctor.getParameterTypes()) {
            appendDescriptor(sb, pt);
        }
        sb.append(")V");
        return sb.toString();
    }

    /** Counts parameters in a JVM method descriptor without allocating {@link MethodTypeDesc}. */
    public static int parameterCount(String methodDescriptor) {
        int count = 0;
        int i = 1; // skip '('
        int len = methodDescriptor.length();
        while (i < len) {
            char ch = methodDescriptor.charAt(i);
            if (ch == ')') {
                break;
            }
            while (ch == '[') {
                ch = methodDescriptor.charAt(++i);
            }
            if (ch == 'L') {
                int semi = methodDescriptor.indexOf(';', i + 1);
                if (semi < 0) {
                    break;
                }
                i = semi + 1;
            } else {
                i++;
            }
            count++;
        }
        return count;
    }

    /** Returns the parameter types parsed from a JVM method descriptor. */
    public static List<ClassDesc> parameterTypes(String methodDescriptor) {
        return MethodTypeDesc.ofDescriptor(methodDescriptor).parameterList();
    }

    /** Returns the return type parsed from a JVM method descriptor. */
    public static ClassDesc returnType(String methodDescriptor) {
        return MethodTypeDesc.ofDescriptor(methodDescriptor).returnType();
    }

    /**
     * Returns the JVM slot width of {@code type} ({@code 0} for void, {@code 2} for long/double).
     */
    public static int slotSize(ClassDesc type) {
        if (ConstantDescs.CD_void.equals(type)) {
            return 0;
        }
        return (ConstantDescs.CD_long.equals(type) || ConstantDescs.CD_double.equals(type)) ? 2 : 1;
    }

    /**
     * Returns the internal JVM name for a reference {@link ClassDesc} (e.g. {@code
     * java/lang/String} or {@code [Ljava/lang/String;}), or {@code null} for primitives/void.
     */
    public static String internalNameOf(ClassDesc type) {
        if (type == null || type.isPrimitive()) {
            return null;
        }
        String desc = type.descriptorString();
        if (desc.startsWith("L") && desc.endsWith(";")) {
            return desc.substring(1, desc.length() - 1);
        }
        return desc;
    }
}
