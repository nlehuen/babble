package org.babblelang.analysis.interop;

import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ConstantDescs;
import java.lang.invoke.MethodType;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Proves from its structure that a Java class is deeply immutable ({@code BIP054-I4}).
 *
 * <p>The class is {@code final}, every instance field of it and of its superclasses is {@code
 * final} and has a deeply immutable type, and no constructor lets {@code this} out before the
 * fields are set. Such a field holds a primitive, an object of an {@code immutable} class or one of
 * another class proved here; the name and ordinal of an enum constant are final too. An array can
 * change, and an interface or a class that is not final can have a mutable implementation.
 *
 * <p>A class without instance fields, such as {@code Math}, is not worth a proof.
 *
 * <p>A {@code long} may be the address of memory outside the Java heap, so a class is not proved
 * when one of its methods is native, passes a {@code long} to a native method or calls {@code
 * Unsafe}.
 */
final class StructuralImmutability {
    private final Predicate<Class<?>> immutable;
    private final Set<Class<?>> visiting = new HashSet<>();

    private StructuralImmutability(Predicate<Class<?>> immutable) {
        this.immutable = immutable;
    }

    /** Whether {@code cls} is proved, given the classes that are already {@code immutable}. */
    static boolean proves(Class<?> cls, Predicate<Class<?>> immutable) {
        try {
            return new StructuralImmutability(immutable).proves(cls);
        } catch (LinkageError | SecurityException e) {
            return false;
        }
    }

    private boolean proves(Class<?> cls) {
        int mods = cls.getModifiers();
        if (cls.isPrimitive()
                || cls.isArray()
                || cls.isInterface()
                || !Modifier.isFinal(mods)
                || !visiting.add(cls)) {
            return false;
        }
        boolean hasState = cls.isEnum();
        for (Class<?> c = cls;
                c != Object.class && c != Enum.class && c != Record.class;
                c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers())) {
                    if (!Modifier.isFinal(f.getModifiers()) || !holdsImmutable(f.getType())) {
                        return false;
                    }
                    hasState = true;
                }
            }
            for (Constructor<?> ctor : c.getDeclaredConstructors()) {
                if (!CallbackLifetimes.keepsThisInside(ctor)) {
                    return false;
                }
            }
            for (Method m : c.getDeclaredMethods()) {
                if (Modifier.isNative(m.getModifiers()) || usesNativeMemory(c, m)) {
                    return false;
                }
            }
        }
        visiting.remove(cls);
        return hasState;
    }

    private boolean holdsImmutable(Class<?> type) {
        return type.isPrimitive()
                || type == String.class
                || MethodType.methodType(type).unwrap().returnType().isPrimitive()
                || (type.getTypeParameters().length == 0 && (immutable.test(type) || proves(type)));
    }

    private static boolean usesNativeMemory(Class<?> owner, Method m) {
        ClassLoader loader = owner.getClassLoader();
        BytecodeEffectAnalyzer.DeclaredMethod declared =
                BytecodeEffectAnalyzer.findDeclaredMethod(
                        JvmDescriptors.internalName(owner),
                        m.getName(),
                        JvmDescriptors.methodDescriptor(m),
                        loader);
        if (declared == null) {
            return !m.isSynthetic(); // an agent such as JaCoCo adds synthetic methods
        }
        MethodModel model = declared.model();
        return model.code().stream()
                .flatMap(code -> code.elementStream())
                .anyMatch(element ->
                        element instanceof InvokeInstruction call
                                && reachesNativeMemory(call, loader));
    }

    private static boolean reachesNativeMemory(InvokeInstruction call, ClassLoader loader) {
        String owner = call.owner().asInternalName();
        if (owner.endsWith("/Unsafe")) {
            return true;
        }
        if (!call.typeSymbol().parameterList().contains(ConstantDescs.CD_long)) {
            return false;
        }
        Class<?> cls = BytecodeEffectAnalyzer.loadClass(owner, loader);
        Method target =
                cls == null
                        ? null
                        : BytecodeEffectAnalyzer.findReflectedMethod(
                                cls, call.name().stringValue(), call.type().stringValue());
        return target == null
                ? !call.name().equalsString("<init>")
                : Modifier.isNative(target.getModifiers())
                        && target.getDeclaringClass() != Double.class;
    }
}
