package org.babblelang.backend.jvm;

import static java.lang.classfile.ClassFile.*;
import static org.babblelang.backend.jvm.JvmPrimitives.*;

import java.lang.classfile.Opcode;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.common.ClassShape;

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
        if (org.babblelang.runtime.jvm.CollectionEquality.isByContents(gen.javaInterfaces)) {
            emitContentsEqualsAndHashCode(gen);
            return;
        }
        emitEqualsMethod(gen);
        if (gen.shape.isValue()) {
            emitRecordHashCode(gen);
        }
    }

    static void emitCompiledObjectFieldGetters(
            JvmClassBuilder writer,
            String className,
            boolean singletonBabbleClass,
            boolean hasRtField) {
        emitCompiledObjectFieldGetters(writer, className, singletonBabbleClass, false, hasRtField);
    }

    static void emitCompiledObjectFieldGetters(
            JvmClassBuilder writer,
            String className,
            boolean singletonBabbleClass,
            boolean perEvalEnum,
            boolean hasRtField) {
        if (perEvalEnum) {
            JvmCodeWriter mv =
                    writer.beginMethod(
                            ACC_PUBLIC | ACC_SYNTHETIC,
                            "$babble$class",
                            "()L" + BABBLE_CLASS + ";");
            markGenerated(mv);
            ClassGen.emitLoadStaticBabbleClass(mv, className, true);
            mv.areturn();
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
            JvmClassBuilder writer,
            String className,
            String methodName,
            String methodDesc,
            String fieldName,
            String fieldDesc) {
        JvmCodeWriter mv = writer.beginMethod(ACC_PUBLIC | ACC_SYNTHETIC, methodName, methodDesc);
        markGenerated(mv);
        mv.getstatic(className, fieldName, fieldDesc);
        mv.areturn();
    }

    private static void emitFieldGetter(
            JvmClassBuilder writer,
            String className,
            String methodName,
            String methodDesc,
            String fieldName,
            String fieldDesc) {
        JvmCodeWriter mv = writer.beginMethod(ACC_PUBLIC | ACC_SYNTHETIC, methodName, methodDesc);
        markGenerated(mv);
        mv.aload(0);
        mv.getfield(className, fieldName, fieldDesc);
        mv.areturn();
    }

    private static void isMemberDefinedMethod(ClassGen gen) {
        JvmClassBuilder writer = gen.writer;
        ClassShape shape = gen.shape;
        int[] primDefBits = gen.primDefBits;
        String name = gen.name;
        JvmCodeWriter m =
                writer.beginMethod(ACC_PUBLIC | ACC_SYNTHETIC, "$babble$isDefined", "(I)Z");
        JvmLabel fallback = new JvmLabel();
        if (shape.memberCount() > 0) {
            JvmLabel[] cases = new JvmLabel[shape.memberCount()];
            for (int i = 0; i < cases.length; i++) {
                cases[i] = new JvmLabel();
            }
            m.iload(1);
            m.tableswitch(0, cases.length - 1, fallback, cases);
            for (int i = 0; i < cases.length; i++) {
                m.labelBinding(cases[i]);
                int bit = primDefBits[i];
                if (bit >= 0) {
                    JvmLabel undef = new JvmLabel();
                    m.aload(0);
                    m.getfield(name, "$defined$" + (bit / 32), "I");
                    ConstantPool.pushInt(m, 1 << (bit % 32));
                    m.insn(Opcode.IAND);
                    m.ifeq(undef);
                    m.iconst_1();
                    m.ireturn();
                    m.labelBinding(undef);
                    m.iconst_0();
                    m.ireturn();
                } else {
                    m.iconst_1();
                    m.ireturn();
                }
            }
        }
        m.labelBinding(fallback);
        m.iconst_1();
        m.ireturn();
    }

    private static void memberTable(ClassGen gen, String method, String descriptor, boolean set) {
        JvmClassBuilder writer = gen.writer;
        ClassShape shape = gen.shape;
        String name = gen.name;
        PrimitiveKind[] memberKinds = gen.memberKinds;
        int[] primDefBits = gen.primDefBits;
        JvmCodeWriter m = writer.beginMethod(ACC_PUBLIC | ACC_SYNTHETIC, method, descriptor);
        JvmLabel fallback = new JvmLabel();
        if (shape.memberCount() > 0) {
            JvmLabel[] cases = new JvmLabel[shape.memberCount()];
            for (int i = 0; i < cases.length; i++) {
                cases[i] =
                        (set && (gen.isFinalField(i) || gen.isStaticMethodMember(i)))
                                ? fallback
                                : new JvmLabel();
            }
            m.iload(1);
            m.tableswitch(0, cases.length - 1, fallback, cases);
            for (int i = 0; i < cases.length; i++) {
                if (set && (gen.isFinalField(i) || gen.isStaticMethodMember(i))) {
                    continue;
                }
                m.labelBinding(cases[i]);
                if (!set && gen.isStaticMethodMember(i)) {
                    gen.loadStaticMethodMember(m, i);
                    m.areturn();
                    continue;
                }
                PrimitiveKind mk = memberKinds[i];
                org.babblelang.ir.hir.HirFlagSetMeta fs = gen.cls.memberFlagSet(i);
                String desc = gen.fieldDescriptor(i);
                if (set) {
                    m.aload(0);
                    m.aload(2);
                    if (fs != null) {
                        JvmFlagSetEmitter.emitUnboxOnStack(m, fs);
                    } else {
                        switch (mk) {
                            case BYTE -> {
                                m.checkcast("java/lang/Number");
                                m.invokevirtual("java/lang/Number", "byteValue", "()B");
                            }
                            case SHORT -> {
                                m.checkcast("java/lang/Number");
                                m.invokevirtual("java/lang/Number", "shortValue", "()S");
                            }
                            case INT -> {
                                m.checkcast("java/lang/Integer");
                                m.invokevirtual("java/lang/Integer", "intValue", "()I");
                            }
                            case LONG -> {
                                m.checkcast("java/lang/Number");
                                m.invokevirtual("java/lang/Number", "longValue", "()J");
                            }
                            case FLOAT16 -> unboxOn(m, PrimitiveKind.FLOAT16);
                            case BFLOAT16 -> unboxOn(m, PrimitiveKind.BFLOAT16);
                            case FLOAT -> {
                                m.checkcast("java/lang/Number");
                                m.invokevirtual("java/lang/Number", "floatValue", "()F");
                            }
                            case DOUBLE -> {
                                m.checkcast("java/lang/Number");
                                m.invokevirtual("java/lang/Number", "doubleValue", "()D");
                            }
                            case BOOL -> {
                                m.checkcast("java/lang/Boolean");
                                m.invokevirtual("java/lang/Boolean", "booleanValue", "()Z");
                            }
                            case CHAR -> {
                                m.checkcast("java/lang/Character");
                                m.invokevirtual("java/lang/Character", "charValue", "()C");
                            }
                            case NONE -> JvmNominalTypes.emitCastFromObjectIfNominal(m, desc);
                        }
                    }
                    m.putfield(name, shape.member(i), desc);
                    gen.emitMarkDefined(m, 0, i);
                    m.return_();
                } else {
                    if (primDefBits[i] >= 0) {
                        JvmLabel undef = new JvmLabel();
                        m.aload(0);
                        m.getfield(name, "$defined$" + (primDefBits[i] / 32), "I");
                        ConstantPool.pushInt(m, 1 << (primDefBits[i] % 32));
                        m.insn(Opcode.IAND);
                        m.ifeq(undef);
                        m.aload(0);
                        m.getfield(name, shape.member(i), desc);
                        if (fs != null) {
                            JvmFlagSetEmitter.emitBoxOnStackRaw(
                                    m, gen.emitter.resolveEnumJvmName(fs.enumTypeId()), fs, 2);
                        } else {
                            boxOn(m, mk);
                        }
                        m.areturn();
                        m.labelBinding(undef);
                        m.getstatic(
                                RUNTIME + "Undefined", "UNDEFINED", "L" + RUNTIME + "Undefined;");
                        m.areturn();
                    } else {
                        m.aload(0);
                        m.getfield(name, shape.member(i), desc);
                        if (fs != null) {
                            JvmFlagSetEmitter.emitBoxOnStackRaw(
                                    m, gen.emitter.resolveEnumJvmName(fs.enumTypeId()), fs, 2);
                        } else {
                            boxOn(m, mk);
                        }
                        m.areturn();
                    }
                }
            }
        }
        m.labelBinding(fallback);
        if (set) {
            m.return_();
        } else {
            m.aconst_null();
            m.areturn();
        }
    }

    /** A class implementing a Java collection or map entry is compared by contents. */
    private static void emitContentsEqualsAndHashCode(ClassGen gen) {
        JvmCodeWriter eq = gen.writer.beginMethod(ACC_PUBLIC, "equals", "(Ljava/lang/Object;)Z");
        markGenerated(eq);
        eq.aload(0);
        eq.aload(1);
        eq.invokestatic(RUNTIME + "Values", "fromJava", "(Ljava/lang/Object;)Ljava/lang/Object;");
        eq.invokestatic(
                RUNTIME + "CollectionEquality", "equal", "(Ljava/lang/Object;Ljava/lang/Object;)Z");
        eq.ireturn();
        JvmCodeWriter hash = gen.writer.beginMethod(ACC_PUBLIC, "hashCode", "()I");
        markGenerated(hash);
        hash.aload(0);
        hash.invokestatic(RUNTIME + "CollectionEquality", "hash", "(Ljava/lang/Object;)I");
        hash.ireturn();
    }

    private static void emitEqualsMethod(ClassGen gen) {
        JvmClassBuilder writer = gen.writer;
        ClassShape shape = gen.shape;
        String name = gen.name;
        PrimitiveKind[] memberKinds = gen.memberKinds;
        int[] primDefBits = gen.primDefBits;
        JvmCodeWriter m = writer.beginMethod(ACC_PUBLIC, "equals", "(Ljava/lang/Object;)Z");
        markGenerated(m);
        m.aload(1);
        m.invokestatic(RUNTIME + "Values", "fromJava", "(Ljava/lang/Object;)Ljava/lang/Object;");
        m.astore(1);
        if (!shape.isValue()) {
            JvmLabel same = new JvmLabel();
            m.aload(0);
            m.aload(1);
            m.if_acmpeq(same);
            m.iconst_0();
            m.ireturn();
            m.labelBinding(same);
            m.iconst_1();
            m.ireturn();
            return;
        }
        JvmLabel notSelf = new JvmLabel();
        m.aload(0);
        m.aload(1);
        m.if_acmpne(notSelf);
        m.iconst_1();
        m.ireturn();
        m.labelBinding(notSelf);

        JvmLabel falseLabel = new JvmLabel();
        m.aload(1);
        m.instanceof_(name);
        m.ifeq(falseLabel);
        m.aload(1);
        m.checkcast(name);
        m.astore(2);

        if (!gen.singletonBabbleClass) {
            m.aload(0);
            m.getfield(name, "$babble$class", "L" + BABBLE_CLASS + ";");
            m.aload(2);
            m.getfield(name, "$babble$class", "L" + BABBLE_CLASS + ";");
            m.if_acmpne(falseLabel);
        }

        for (int i = 0; i < shape.memberCount(); i++) {
            if (shape.isMethod(i)) {
                continue;
            }
            if (primDefBits[i] >= 0) {
                m.aload(0);
                ConstantPool.pushInt(m, i);
                m.invokevirtual(name, "$babble$field", "(I)Ljava/lang/Object;");
                m.aload(2);
                ConstantPool.pushInt(m, i);
                m.invokevirtual(name, "$babble$field", "(I)Ljava/lang/Object;");
                m.invokestatic(
                        RUNTIME + "Operators",
                        "structuralEqual",
                        "(Ljava/lang/Object;Ljava/lang/Object;)Z");
                m.ifeq(falseLabel);
                continue;
            }
            String member = shape.member(i);
            PrimitiveKind mk = memberKinds[i];
            String desc = gen.fieldDescriptor(i);
            m.aload(0);
            m.getfield(name, member, desc);
            m.aload(2);
            m.getfield(name, member, desc);
            switch (mk) {
                case BYTE, SHORT, INT, BOOL, CHAR -> m.if_icmpne(falseLabel);
                case LONG -> {
                    m.insn(Opcode.LCMP);
                    m.ifne(falseLabel);
                }
                case FLOAT16 -> {
                    m.invokestatic(FLOAT16, "compareBits", "(SS)I");
                    m.ifne(falseLabel);
                }
                case BFLOAT16 -> {
                    m.invokestatic(BFLOAT16, "compareBits", "(SS)I");
                    m.ifne(falseLabel);
                }
                case FLOAT -> {
                    m.invokestatic("java/lang/Float", "compare", "(FF)I");
                    m.ifne(falseLabel);
                }
                case DOUBLE -> {
                    m.invokestatic("java/lang/Double", "compare", "(DD)I");
                    m.ifne(falseLabel);
                }
                case NONE -> {
                    m.invokestatic(
                            RUNTIME + "Operators",
                            "structuralEqual",
                            "(Ljava/lang/Object;Ljava/lang/Object;)Z");
                    m.ifeq(falseLabel);
                }
            }
        }
        m.iconst_1();
        m.ireturn();

        m.labelBinding(falseLabel);
        m.iconst_0();
        m.ireturn();
    }

    private static void emitRecordHashCode(ClassGen gen) {
        JvmClassBuilder writer = gen.writer;
        ClassShape shape = gen.shape;
        String name = gen.name;
        PrimitiveKind[] memberKinds = gen.memberKinds;
        int[] primDefBits = gen.primDefBits;
        JvmCodeWriter m = writer.beginMethod(ACC_PUBLIC, "hashCode", "()I");
        markGenerated(m);
        m.iconst_1();
        for (int i = 0; i < shape.memberCount(); i++) {
            if (shape.isMethod(i)) {
                continue;
            }
            ConstantPool.pushInt(m, 31);
            m.insn(Opcode.IMUL);
            if (primDefBits[i] >= 0) {
                m.aload(0);
                ConstantPool.pushInt(m, i);
                m.invokevirtual(name, "$babble$field", "(I)Ljava/lang/Object;");
                m.invokestatic(RUNTIME + "Values", "hash", "(Ljava/lang/Object;)I");
                m.insn(Opcode.IADD);
                continue;
            }
            PrimitiveKind mk = memberKinds[i];
            m.aload(0);
            m.getfield(name, shape.member(i), gen.fieldDescriptor(i));
            if (gen.cls.memberFlagSet(i) != null && mk == PrimitiveKind.INT) {
                // 32-bit BabbleFlagSet.hashCode() is Integer.hashCode(int) == int itself.
            } else {
                switch (mk) {
                    case BYTE, SHORT, INT -> {
                        m.insn(Opcode.I2L);
                        m.invokestatic("java/lang/Long", "hashCode", "(J)I");
                    }
                    case LONG -> m.invokestatic("java/lang/Long", "hashCode", "(J)I");
                    case BOOL -> m.invokestatic("java/lang/Boolean", "hashCode", "(Z)I");
                    case CHAR -> m.invokestatic("java/lang/Character", "hashCode", "(C)I");
                    case FLOAT16 -> {
                        m.invokestatic(FLOAT16, "toDouble", "(S)D");
                        m.invokestatic(RUNTIME + "Values", "hash", "(D)I");
                    }
                    case BFLOAT16 -> {
                        m.invokestatic(BFLOAT16, "toDouble", "(S)D");
                        m.invokestatic(RUNTIME + "Values", "hash", "(D)I");
                    }
                    case FLOAT -> {
                        m.insn(Opcode.F2D);
                        m.invokestatic(RUNTIME + "Values", "hash", "(D)I");
                    }
                    case DOUBLE -> m.invokestatic(RUNTIME + "Values", "hash", "(D)I");
                    case NONE ->
                            m.invokestatic(RUNTIME + "Values", "hash", "(Ljava/lang/Object;)I");
                }
            }
            m.insn(Opcode.IADD);
        }
        m.ireturn();
    }

    static void emitToStringMethod(JvmClassBuilder writer, String name) {
        JvmCodeWriter m = writer.beginMethod(ACC_PUBLIC, "toString", "()Ljava/lang/String;");
        markGenerated(m);
        m.aload(0);
        m.invokestatic(BABBLE_OBJECTS, "toString", "(Ljava/lang/Object;)Ljava/lang/String;");
        m.areturn();
    }
}
