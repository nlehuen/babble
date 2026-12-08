package org.babblelang.backend.jvm;

import static org.babblelang.backend.jvm.JvmPrimitives.*;
import static org.objectweb.asm.Opcodes.*;

import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.common.ClassShape;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;

/**
 * Generates {@link org.babblelang.runtime.jvm.BabbleCompiledObject} hooks, member dispatch tables,
 * and structural {@code equals}/{@code hashCode}/{@code toString} methods for {@link ClassGen}.
 */
final class ClassRuntimeHooksGen {
    private ClassRuntimeHooksGen() {}

    static void emitAll(ClassGen gen) {
        emitCompiledObjectFieldGetters(
                gen.writer, gen.name, gen.singletonBabbleClass, !gen.javaInterfaces.isEmpty());
        if (gen.shape.memberCount() > 0) {
            memberTable(gen, "$babble$field", "(I)Ljava/lang/Object;", false);
        }
        if (gen.hasAnyWritableInstanceField()) {
            memberTable(gen, "$babble$setField", "(ILjava/lang/Object;)V", true);
        }
        if (gen.primDefCount > 0) {
            isMemberDefinedMethod(gen);
        }
        emitEqualsMethod(gen);
        if (gen.shape.isValue()) {
            emitRecordHashCode(gen);
        }
    }

    static void emitCompiledObjectFieldGetters(
            ClassWriter writer,
            String className,
            boolean singletonBabbleClass,
            boolean hasRtField) {
        emitCompiledObjectFieldGetters(writer, className, singletonBabbleClass, false, hasRtField);
    }

    static void emitCompiledObjectFieldGetters(
            ClassWriter writer,
            String className,
            boolean singletonBabbleClass,
            boolean perEvalEnum,
            boolean hasRtField) {
        if (perEvalEnum) {
            MethodVisitor mv =
                    writer.visitMethod(
                            ACC_PUBLIC | ACC_SYNTHETIC,
                            "$babble$class",
                            "()L" + BABBLE_CLASS + ";",
                            null,
                            null);
            markGenerated(mv);
            mv.visitCode();
            ClassGen.emitLoadStaticBabbleClass(mv, className, true);
            mv.visitInsn(ARETURN);
            mv.visitMaxs(0, 0);
            mv.visitEnd();
        } else if (singletonBabbleClass) {
            emitStaticFieldGetter(
                    writer,
                    className,
                    "$babble$class",
                    "()L" + BABBLE_CLASS + ";",
                    "$babble$class$static",
                    "L" + BABBLE_CLASS + ";");
        } else {
            emitFieldGetter(
                    writer,
                    className,
                    "$babble$class",
                    "()L" + BABBLE_CLASS + ";",
                    "$babble$class",
                    "L" + BABBLE_CLASS + ";");
        }
        if (hasRtField) {
            emitFieldGetter(
                    writer,
                    className,
                    "$babble$rt",
                    "()L" + SCRIPT_RUNTIME + ";",
                    "$babble$rt",
                    "L" + SCRIPT_RUNTIME + ";");
        }
    }

    private static void emitStaticFieldGetter(
            ClassWriter writer,
            String className,
            String methodName,
            String methodDesc,
            String fieldName,
            String fieldDesc) {
        MethodVisitor mv =
                writer.visitMethod(ACC_PUBLIC | ACC_SYNTHETIC, methodName, methodDesc, null, null);
        markGenerated(mv);
        mv.visitCode();
        mv.visitFieldInsn(GETSTATIC, className, fieldName, fieldDesc);
        mv.visitInsn(ARETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitFieldGetter(
            ClassWriter writer,
            String className,
            String methodName,
            String methodDesc,
            String fieldName,
            String fieldDesc) {
        MethodVisitor mv =
                writer.visitMethod(ACC_PUBLIC | ACC_SYNTHETIC, methodName, methodDesc, null, null);
        markGenerated(mv);
        mv.visitCode();
        mv.visitVarInsn(ALOAD, 0);
        mv.visitFieldInsn(GETFIELD, className, fieldName, fieldDesc);
        mv.visitInsn(ARETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void isMemberDefinedMethod(ClassGen gen) {
        ClassWriter writer = gen.writer;
        ClassShape shape = gen.shape;
        int[] primDefBits = gen.primDefBits;
        String name = gen.name;
        MethodVisitor m =
                writer.visitMethod(
                        ACC_PUBLIC | ACC_SYNTHETIC, "$babble$isDefined", "(I)Z", null, null);
        m.visitCode();
        Label fallback = new Label();
        if (shape.memberCount() > 0) {
            Label[] cases = new Label[shape.memberCount()];
            for (int i = 0; i < cases.length; i++) {
                cases[i] = new Label();
            }
            m.visitVarInsn(ILOAD, 1);
            m.visitTableSwitchInsn(0, cases.length - 1, fallback, cases);
            for (int i = 0; i < cases.length; i++) {
                m.visitLabel(cases[i]);
                int bit = primDefBits[i];
                if (bit >= 0) {
                    Label undef = new Label();
                    m.visitVarInsn(ALOAD, 0);
                    m.visitFieldInsn(GETFIELD, name, "$defined$" + (bit / 32), "I");
                    ConstantPool.pushInt(m, 1 << (bit % 32));
                    m.visitInsn(IAND);
                    m.visitJumpInsn(IFEQ, undef);
                    m.visitInsn(ICONST_1);
                    m.visitInsn(IRETURN);
                    m.visitLabel(undef);
                    m.visitInsn(ICONST_0);
                    m.visitInsn(IRETURN);
                } else {
                    m.visitInsn(ICONST_1);
                    m.visitInsn(IRETURN);
                }
            }
        }
        m.visitLabel(fallback);
        m.visitInsn(ICONST_1);
        m.visitInsn(IRETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();
    }

    private static void memberTable(ClassGen gen, String method, String descriptor, boolean set) {
        ClassWriter writer = gen.writer;
        ClassShape shape = gen.shape;
        String name = gen.name;
        PrimitiveKind[] memberKinds = gen.memberKinds;
        int[] primDefBits = gen.primDefBits;
        MethodVisitor m =
                writer.visitMethod(ACC_PUBLIC | ACC_SYNTHETIC, method, descriptor, null, null);
        m.visitCode();
        Label fallback = new Label();
        if (shape.memberCount() > 0) {
            Label[] cases = new Label[shape.memberCount()];
            for (int i = 0; i < cases.length; i++) {
                cases[i] =
                        (set && (gen.isFinalField(i) || gen.isStaticMethodMember(i)))
                                ? fallback
                                : new Label();
            }
            m.visitVarInsn(ILOAD, 1);
            m.visitTableSwitchInsn(0, cases.length - 1, fallback, cases);
            for (int i = 0; i < cases.length; i++) {
                if (set && (gen.isFinalField(i) || gen.isStaticMethodMember(i))) {
                    continue;
                }
                m.visitLabel(cases[i]);
                if (!set && gen.isStaticMethodMember(i)) {
                    gen.loadStaticMethodMember(m, i);
                    m.visitInsn(ARETURN);
                    continue;
                }
                PrimitiveKind mk = memberKinds[i];
                String desc = gen.fieldDescriptor(i);
                if (set) {
                    m.visitVarInsn(ALOAD, 0);
                    m.visitVarInsn(ALOAD, 2);
                    switch (mk) {
                        case BYTE -> {
                            m.visitTypeInsn(CHECKCAST, "java/lang/Number");
                            m.visitMethodInsn(
                                    INVOKEVIRTUAL, "java/lang/Number", "byteValue", "()B", false);
                        }
                        case SHORT -> {
                            m.visitTypeInsn(CHECKCAST, "java/lang/Number");
                            m.visitMethodInsn(
                                    INVOKEVIRTUAL, "java/lang/Number", "shortValue", "()S", false);
                        }
                        case INT -> {
                            m.visitTypeInsn(CHECKCAST, "java/lang/Integer");
                            m.visitMethodInsn(
                                    INVOKEVIRTUAL, "java/lang/Integer", "intValue", "()I", false);
                        }
                        case LONG -> {
                            m.visitTypeInsn(CHECKCAST, "java/lang/Number");
                            m.visitMethodInsn(
                                    INVOKEVIRTUAL, "java/lang/Number", "longValue", "()J", false);
                        }
                        case FLOAT -> {
                            m.visitTypeInsn(CHECKCAST, "java/lang/Number");
                            m.visitMethodInsn(
                                    INVOKEVIRTUAL, "java/lang/Number", "floatValue", "()F", false);
                        }
                        case DOUBLE -> {
                            m.visitTypeInsn(CHECKCAST, "java/lang/Number");
                            m.visitMethodInsn(
                                    INVOKEVIRTUAL, "java/lang/Number", "doubleValue", "()D", false);
                        }
                        case BOOL -> {
                            m.visitTypeInsn(CHECKCAST, "java/lang/Boolean");
                            m.visitMethodInsn(
                                    INVOKEVIRTUAL,
                                    "java/lang/Boolean",
                                    "booleanValue",
                                    "()Z",
                                    false);
                        }
                        case CHAR -> {
                            m.visitTypeInsn(CHECKCAST, "java/lang/Character");
                            m.visitMethodInsn(
                                    INVOKEVIRTUAL,
                                    "java/lang/Character",
                                    "charValue",
                                    "()C",
                                    false);
                        }
                        case NONE -> JvmNominalTypes.emitCastFromObjectIfNominal(m, desc);
                    }
                    m.visitFieldInsn(PUTFIELD, name, shape.member(i), desc);
                    gen.emitMarkDefined(m, 0, i);
                    m.visitInsn(RETURN);
                } else {
                    if (primDefBits[i] >= 0) {
                        Label undef = new Label();
                        m.visitVarInsn(ALOAD, 0);
                        m.visitFieldInsn(GETFIELD, name, "$defined$" + (primDefBits[i] / 32), "I");
                        ConstantPool.pushInt(m, 1 << (primDefBits[i] % 32));
                        m.visitInsn(IAND);
                        m.visitJumpInsn(IFEQ, undef);
                        m.visitVarInsn(ALOAD, 0);
                        m.visitFieldInsn(GETFIELD, name, shape.member(i), desc);
                        boxOn(m, mk);
                        m.visitInsn(ARETURN);
                        m.visitLabel(undef);
                        m.visitFieldInsn(
                                GETSTATIC,
                                RUNTIME + "Undefined",
                                "UNDEFINED",
                                "L" + RUNTIME + "Undefined;");
                        m.visitInsn(ARETURN);
                    } else {
                        m.visitVarInsn(ALOAD, 0);
                        m.visitFieldInsn(GETFIELD, name, shape.member(i), desc);
                        boxOn(m, mk);
                        m.visitInsn(ARETURN);
                    }
                }
            }
        }
        m.visitLabel(fallback);
        if (set) {
            m.visitInsn(RETURN);
        } else {
            m.visitInsn(ACONST_NULL);
            m.visitInsn(ARETURN);
        }
        m.visitMaxs(0, 0);
        m.visitEnd();
    }

    private static void emitEqualsMethod(ClassGen gen) {
        ClassWriter writer = gen.writer;
        ClassShape shape = gen.shape;
        String name = gen.name;
        PrimitiveKind[] memberKinds = gen.memberKinds;
        int[] primDefBits = gen.primDefBits;
        MethodVisitor m =
                writer.visitMethod(ACC_PUBLIC, "equals", "(Ljava/lang/Object;)Z", null, null);
        markGenerated(m);
        m.visitCode();
        m.visitVarInsn(ALOAD, 1);
        m.visitMethodInsn(
                INVOKESTATIC,
                RUNTIME + "Values",
                "fromJava",
                "(Ljava/lang/Object;)Ljava/lang/Object;",
                false);
        m.visitVarInsn(ASTORE, 1);
        if (!shape.isValue()) {
            Label same = new Label();
            m.visitVarInsn(ALOAD, 0);
            m.visitVarInsn(ALOAD, 1);
            m.visitJumpInsn(IF_ACMPEQ, same);
            m.visitInsn(ICONST_0);
            m.visitInsn(IRETURN);
            m.visitLabel(same);
            m.visitInsn(ICONST_1);
            m.visitInsn(IRETURN);
            m.visitMaxs(0, 0);
            m.visitEnd();
            return;
        }
        Label notSelf = new Label();
        m.visitVarInsn(ALOAD, 0);
        m.visitVarInsn(ALOAD, 1);
        m.visitJumpInsn(IF_ACMPNE, notSelf);
        m.visitInsn(ICONST_1);
        m.visitInsn(IRETURN);
        m.visitLabel(notSelf);

        Label falseLabel = new Label();
        m.visitVarInsn(ALOAD, 1);
        m.visitTypeInsn(INSTANCEOF, name);
        m.visitJumpInsn(IFEQ, falseLabel);
        m.visitVarInsn(ALOAD, 1);
        m.visitTypeInsn(CHECKCAST, name);
        m.visitVarInsn(ASTORE, 2);

        if (!gen.singletonBabbleClass) {
            m.visitVarInsn(ALOAD, 0);
            m.visitFieldInsn(GETFIELD, name, "$babble$class", "L" + BABBLE_CLASS + ";");
            m.visitVarInsn(ALOAD, 2);
            m.visitFieldInsn(GETFIELD, name, "$babble$class", "L" + BABBLE_CLASS + ";");
            m.visitJumpInsn(IF_ACMPNE, falseLabel);
        }

        for (int i = 0; i < shape.memberCount(); i++) {
            if (shape.isMethod(i)) {
                continue;
            }
            if (primDefBits[i] >= 0) {
                m.visitVarInsn(ALOAD, 0);
                ConstantPool.pushInt(m, i);
                m.visitMethodInsn(
                        INVOKEVIRTUAL, name, "$babble$field", "(I)Ljava/lang/Object;", false);
                m.visitVarInsn(ALOAD, 2);
                ConstantPool.pushInt(m, i);
                m.visitMethodInsn(
                        INVOKEVIRTUAL, name, "$babble$field", "(I)Ljava/lang/Object;", false);
                m.visitMethodInsn(
                        INVOKESTATIC,
                        RUNTIME + "Operators",
                        "structuralEqual",
                        "(Ljava/lang/Object;Ljava/lang/Object;)Z",
                        false);
                m.visitJumpInsn(IFEQ, falseLabel);
                continue;
            }
            String member = shape.member(i);
            PrimitiveKind mk = memberKinds[i];
            String desc = gen.fieldDescriptor(i);
            m.visitVarInsn(ALOAD, 0);
            m.visitFieldInsn(GETFIELD, name, member, desc);
            m.visitVarInsn(ALOAD, 2);
            m.visitFieldInsn(GETFIELD, name, member, desc);
            switch (mk) {
                case BYTE, SHORT, INT, BOOL, CHAR -> m.visitJumpInsn(IF_ICMPNE, falseLabel);
                case LONG -> {
                    m.visitInsn(LCMP);
                    m.visitJumpInsn(IFNE, falseLabel);
                }
                case FLOAT -> {
                    m.visitMethodInsn(INVOKESTATIC, "java/lang/Float", "compare", "(FF)I", false);
                    m.visitJumpInsn(IFNE, falseLabel);
                }
                case DOUBLE -> {
                    m.visitMethodInsn(INVOKESTATIC, "java/lang/Double", "compare", "(DD)I", false);
                    m.visitJumpInsn(IFNE, falseLabel);
                }
                case NONE -> {
                    m.visitMethodInsn(
                            INVOKESTATIC,
                            RUNTIME + "Operators",
                            "structuralEqual",
                            "(Ljava/lang/Object;Ljava/lang/Object;)Z",
                            false);
                    m.visitJumpInsn(IFEQ, falseLabel);
                }
            }
        }
        m.visitInsn(ICONST_1);
        m.visitInsn(IRETURN);

        m.visitLabel(falseLabel);
        m.visitInsn(ICONST_0);
        m.visitInsn(IRETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();
    }

    private static void emitRecordHashCode(ClassGen gen) {
        ClassWriter writer = gen.writer;
        ClassShape shape = gen.shape;
        String name = gen.name;
        PrimitiveKind[] memberKinds = gen.memberKinds;
        int[] primDefBits = gen.primDefBits;
        MethodVisitor m = writer.visitMethod(ACC_PUBLIC, "hashCode", "()I", null, null);
        markGenerated(m);
        m.visitCode();
        m.visitInsn(ICONST_1);
        for (int i = 0; i < shape.memberCount(); i++) {
            if (shape.isMethod(i)) {
                continue;
            }
            ConstantPool.pushInt(m, 31);
            m.visitInsn(IMUL);
            if (primDefBits[i] >= 0) {
                m.visitVarInsn(ALOAD, 0);
                ConstantPool.pushInt(m, i);
                m.visitMethodInsn(
                        INVOKEVIRTUAL, name, "$babble$field", "(I)Ljava/lang/Object;", false);
                m.visitMethodInsn(
                        INVOKESTATIC, RUNTIME + "Values", "hash", "(Ljava/lang/Object;)I", false);
                m.visitInsn(IADD);
                continue;
            }
            PrimitiveKind mk = memberKinds[i];
            m.visitVarInsn(ALOAD, 0);
            m.visitFieldInsn(GETFIELD, name, shape.member(i), gen.fieldDescriptor(i));
            switch (mk) {
                case BYTE, SHORT, INT -> {
                    m.visitInsn(I2L);
                    m.visitMethodInsn(INVOKESTATIC, "java/lang/Long", "hashCode", "(J)I", false);
                }
                case LONG ->
                        m.visitMethodInsn(
                                INVOKESTATIC, "java/lang/Long", "hashCode", "(J)I", false);
                case BOOL ->
                        m.visitMethodInsn(
                                INVOKESTATIC, "java/lang/Boolean", "hashCode", "(Z)I", false);
                case CHAR ->
                        m.visitMethodInsn(
                                INVOKESTATIC, "java/lang/Character", "hashCode", "(C)I", false);
                case FLOAT -> {
                    m.visitInsn(F2D);
                    m.visitMethodInsn(INVOKESTATIC, RUNTIME + "Values", "hash", "(D)I", false);
                }
                case DOUBLE ->
                        m.visitMethodInsn(INVOKESTATIC, RUNTIME + "Values", "hash", "(D)I", false);
                case NONE ->
                        m.visitMethodInsn(
                                INVOKESTATIC,
                                RUNTIME + "Values",
                                "hash",
                                "(Ljava/lang/Object;)I",
                                false);
            }
            m.visitInsn(IADD);
        }
        m.visitInsn(IRETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();
    }

    static void emitToStringMethod(ClassWriter writer, String name) {
        MethodVisitor m =
                writer.visitMethod(ACC_PUBLIC, "toString", "()Ljava/lang/String;", null, null);
        markGenerated(m);
        m.visitCode();
        m.visitVarInsn(ALOAD, 0);
        m.visitMethodInsn(
                INVOKESTATIC,
                BABBLE_OBJECTS,
                "toString",
                "(Ljava/lang/Object;)Ljava/lang/String;",
                false);
        m.visitInsn(ARETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();
    }
}
