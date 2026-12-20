package org.babblelang.analysis;

import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.List;

/**
 * Lightweight JVM type and method descriptor helpers built directly on JDK 25 {@link Class} and
 * {@link java.lang.constant} APIs ({@code BIP018}).
 */
final class JvmDescriptors {
    private JvmDescriptors() {}

    /**
     * Returns the JVM internal name for {@code cls} (e.g. {@code java/lang/String}, {@code [I}).
     */
    static String internalName(Class<?> cls) {
        return cls.getName().replace('.', '/');
    }

    /**
     * Returns the JVM field descriptor for {@code cls} (e.g. {@code I}, {@code
     * Ljava/lang/String;}).
     */
    static String descriptor(Class<?> cls) {
        return cls.descriptorString();
    }

    /** Returns the JVM method descriptor for {@code method}. */
    static String methodDescriptor(Method method) {
        StringBuilder sb = new StringBuilder("(");
        for (Class<?> pt : method.getParameterTypes()) {
            sb.append(pt.descriptorString());
        }
        sb.append(')').append(method.getReturnType().descriptorString());
        return sb.toString();
    }

    /** Returns the JVM constructor descriptor for {@code ctor}. */
    static String constructorDescriptor(Constructor<?> ctor) {
        StringBuilder sb = new StringBuilder("(");
        for (Class<?> pt : ctor.getParameterTypes()) {
            sb.append(pt.descriptorString());
        }
        sb.append(")V");
        return sb.toString();
    }

    /** Returns the parameter types parsed from a JVM method descriptor. */
    static List<ClassDesc> parameterTypes(String methodDescriptor) {
        return MethodTypeDesc.ofDescriptor(methodDescriptor).parameterList();
    }

    /** Returns the return type parsed from a JVM method descriptor. */
    static ClassDesc returnType(String methodDescriptor) {
        return MethodTypeDesc.ofDescriptor(methodDescriptor).returnType();
    }

    /**
     * Returns the JVM slot width of {@code type} ({@code 0} for void, {@code 2} for long/double).
     */
    static int slotSize(ClassDesc type) {
        if (ConstantDescs.CD_void.equals(type)) {
            return 0;
        }
        return (ConstantDescs.CD_long.equals(type) || ConstantDescs.CD_double.equals(type)) ? 2 : 1;
    }

    /**
     * Returns the internal JVM name for a reference {@link ClassDesc} (e.g. {@code
     * java/lang/String} or {@code [Ljava/lang/String;}), or {@code null} for primitives/void.
     */
    static String internalNameOf(ClassDesc type) {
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
