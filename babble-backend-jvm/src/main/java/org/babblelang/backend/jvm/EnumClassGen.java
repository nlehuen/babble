package org.babblelang.backend.jvm;

import static org.babblelang.backend.jvm.JvmPrimitives.*;
import static org.objectweb.asm.Opcodes.*;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.common.ClassShape;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirEnumInfo;
import org.babblelang.ir.hir.HirExpr;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Type;

/**
 * JVM bytecode generator for Babble {@code enum} declarations ({@code BIP056-D12}): emits a real
 * {@code ACC_ENUM} subclass of {@link Enum java.lang.Enum} implementing {@code BabbleEnumConstant}
 * plus any declared Babble/Java interfaces, with canonical {@code ACC_ENUM} fields, non-{@code
 * ACC_ENUM} alias fields, O(1) {@code m$valueOf}/{@code m$fromValue}, and runtime {@code
 * BabbleObjects} hooks.
 */
final class EnumClassGen {
    private static final String JAVA_ENUM = "java/lang/Enum";
    private static final String BABBLE_ENUM_CONSTANT = RUNTIME + "BabbleEnumConstant";
    private static final String ENUM_RUNTIME = RUNTIME + "EnumRuntime";

    private EnumClassGen() {}

    static boolean allConstInit(HirEnumInfo info) {
        if (info == null || !info.hasValue()) {
            return true;
        }
        for (HirEnumInfo.HirEnumConstant c : info.constants()) {
            if (!c.hasConstValue()) {
                return false;
            }
            if (!c.hasConstNull()) {
                Object v = c.constScalarValue();
                if (!(v instanceof Boolean
                        || v instanceof Byte
                        || v instanceof Short
                        || v instanceof Character
                        || v instanceof Integer
                        || v instanceof Long
                        || v instanceof String)) {
                    return false;
                }
            }
        }
        return true;
    }

    static void emitBegin(HirEmitter emitter, ClassGen gen) {
        HirClass cls = gen.cls;
        HirEnumInfo info = cls.enumInfo();
        ClassWriter writer = gen.writer;
        String name = gen.name;
        ClassShape shape = gen.shape;
        boolean hasValue = info.hasValue();
        boolean allConst = allConstInit(info);
        PrimitiveKind valKind = hasValue ? info.valueKind() : PrimitiveKind.NONE;
        String valDesc = jvmDescriptor(valKind);

        // Deduplicated interface list (java.lang.Enum already implements Comparable<E>).
        Set<String> ifaceSet = new LinkedHashSet<>();
        ifaceSet.add(BABBLE_ENUM_CONSTANT);
        for (String iface : gen.implementedInterfaces) {
            if (!"java/lang/Comparable".equals(iface)) {
                ifaceSet.add(iface);
            }
        }
        String[] ifaces = ifaceSet.toArray(new String[0]);
        StringBuilder sig = new StringBuilder("Ljava/lang/Enum<L").append(name).append(";>;");
        for (String iface : ifaces) {
            sig.append('L').append(iface).append(';');
        }

        writer.visit(
                V21,
                ACC_PUBLIC | ACC_FINAL | ACC_SUPER | ACC_ENUM,
                name,
                sig.toString(),
                JAVA_ENUM,
                ifaces);
        writer.visitNestHost(emitter.className);
        emitter.registerLocalInnerClassIfNeeded(writer, name, ACC_PUBLIC | ACC_FINAL | ACC_ENUM);
        writer.visitSource(emitter.sourceFile, emitter.debugEmitter.smap());
        emitter.writerClassNames.put(writer, name);
        var typeIdAnn = writer.visitAnnotation("Lorg/babblelang/runtime/jvm/BabbleTypeId;", true);
        typeIdAnn.visit("value", shape.id());
        typeIdAnn.visitEnd();

        boolean hasRtField = !gen.javaInterfaces.isEmpty();
        // Singleton BabbleClass cache (+ $babble$rt only when implementing Java interfaces).
        if (hasRtField) {
            writer.visitField(
                            ACC_PUBLIC | ACC_SYNTHETIC,
                            "$babble$rt",
                            "L" + SCRIPT_RUNTIME + ";",
                            null,
                            null)
                    .visitEnd();
        }
        writer.visitField(
                        ACC_PUBLIC | ACC_STATIC | ACC_VOLATILE | ACC_SYNTHETIC,
                        "$babble$class$static",
                        "L" + BABBLE_CLASS + ";",
                        null,
                        null)
                .visitEnd();
        writer.visitField(
                        ACC_PUBLIC | ACC_STATIC | ACC_VOLATILE | ACC_SYNTHETIC,
                        "$babble$enum$ready",
                        "L" + BABBLE_CLASS + ";",
                        null,
                        null)
                .visitEnd();

        if (hasValue) {
            int valAccess = allConst ? (ACC_PUBLIC | ACC_FINAL) : ACC_PUBLIC;
            writer.visitField(valAccess, "f$value", valDesc, null, null).visitEnd();
        }

        String selfDesc = "L" + name + ";";
        for (HirEnumInfo.HirEnumConstant c : info.constants()) {
            writer.visitField(
                            ACC_PUBLIC | ACC_STATIC | ACC_FINAL | ACC_ENUM,
                            c.name(),
                            selfDesc,
                            null,
                            null)
                    .visitEnd();
        }
        for (String alias : info.aliases().keySet()) {
            writer.visitField(ACC_PUBLIC | ACC_STATIC | ACC_FINAL, alias, selfDesc, null, null)
                    .visitEnd();
        }
        writer.visitField(
                        ACC_PRIVATE | ACC_STATIC | ACC_FINAL | ACC_SYNTHETIC,
                        "$VALUES",
                        "[" + selfDesc,
                        null,
                        null)
                .visitEnd();
        writer.visitField(
                        ACC_PUBLIC | ACC_STATIC | ACC_FINAL | ACC_SYNTHETIC,
                        "$VALUES_LIST",
                        "Ljava/util/List;",
                        null,
                        null)
                .visitEnd();

        boolean constInitVal = hasValue && allConst;
        String ctorDesc =
                constInitVal ? "(Ljava/lang/String;I" + valDesc + ")V" : "(Ljava/lang/String;I)V";
        emitCtor(writer, name, ctorDesc, constInitVal, valKind, valDesc);
        emitClinit(writer, name, selfDesc, ctorDesc, info, constInitVal, valKind);
        emitJavaValuesAndValueOf(writer, name, selfDesc);
        emitBabbleValuesAndValueOf(writer, name, selfDesc, info);
        if (hasValue) {
            emitFromValue(writer, name, selfDesc, info, allConst, valKind, valDesc);
        }
        if (hasValue) {
            emitValueAccessor(writer, name, info, valKind, valDesc);
        }
        emitBindRuntime(writer, name, selfDesc, info, hasValue, hasRtField);

        if (hasRtField) {
            MethodVisitor lookupMv =
                    writer.visitMethod(
                            ACC_PUBLIC | ACC_SYNTHETIC,
                            "$babble$lookup",
                            "()Ljava/lang/invoke/MethodHandles$Lookup;",
                            null,
                            null);
            lookupMv.visitCode();
            lookupMv.visitMethodInsn(
                    INVOKESTATIC,
                    "java/lang/invoke/MethodHandles",
                    "lookup",
                    "()Ljava/lang/invoke/MethodHandles$Lookup;",
                    false);
            lookupMv.visitInsn(ARETURN);
            lookupMv.visitMaxs(0, 0);
            lookupMv.visitEnd();
        }

        emitBabbleFieldHooks(gen, writer, name, shape, hasValue, valKind, valDesc);
        ClassRuntimeHooksGen.emitCompiledObjectFieldGetters(
                writer, name, true, gen.perEvalEnum, hasRtField);
        gen.scheduleOwnMethods();
    }

    private static void emitCtor(
            ClassWriter writer,
            String name,
            String ctorDesc,
            boolean constInitVal,
            PrimitiveKind valKind,
            String valDesc) {
        MethodVisitor m = writer.visitMethod(ACC_PRIVATE, "<init>", ctorDesc, null, null);
        m.visitCode();
        m.visitVarInsn(ALOAD, 0);
        m.visitVarInsn(ALOAD, 1);
        m.visitVarInsn(ILOAD, 2);
        m.visitMethodInsn(INVOKESPECIAL, JAVA_ENUM, "<init>", "(Ljava/lang/String;I)V", false);
        if (constInitVal) {
            m.visitVarInsn(ALOAD, 0);
            loadKindOn(m, valKind, 3);
            m.visitFieldInsn(PUTFIELD, name, "f$value", valDesc);
        }
        m.visitInsn(RETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();
    }

    private static void emitClinit(
            ClassWriter writer,
            String name,
            String selfDesc,
            String ctorDesc,
            HirEnumInfo info,
            boolean constInitVal,
            PrimitiveKind valKind) {
        MethodVisitor m = writer.visitMethod(ACC_STATIC, "<clinit>", "()V", null, null);
        m.visitCode();
        List<HirEnumInfo.HirEnumConstant> consts = info.constants();
        for (HirEnumInfo.HirEnumConstant c : consts) {
            m.visitTypeInsn(NEW, name);
            m.visitInsn(DUP);
            ConstantPool.pushString(m, c.name());
            ConstantPool.pushInt(m, c.ordinal());
            if (constInitVal) {
                pushConstEnumValue(m, c, valKind);
            }
            m.visitMethodInsn(INVOKESPECIAL, name, "<init>", ctorDesc, false);
            m.visitFieldInsn(PUTSTATIC, name, c.name(), selfDesc);
        }
        for (Map.Entry<String, Integer> a : info.aliases().entrySet()) {
            String targetName = consts.get(a.getValue()).name();
            m.visitFieldInsn(GETSTATIC, name, targetName, selfDesc);
            m.visitFieldInsn(PUTSTATIC, name, a.getKey(), selfDesc);
        }
        ConstantPool.pushInt(m, consts.size());
        m.visitTypeInsn(ANEWARRAY, name);
        for (int i = 0; i < consts.size(); i++) {
            m.visitInsn(DUP);
            ConstantPool.pushInt(m, i);
            m.visitFieldInsn(GETSTATIC, name, consts.get(i).name(), selfDesc);
            m.visitInsn(AASTORE);
        }
        m.visitInsn(DUP);
        m.visitFieldInsn(PUTSTATIC, name, "$VALUES", "[" + selfDesc);
        m.visitMethodInsn(
                INVOKESTATIC,
                "java/util/List",
                "of",
                "([Ljava/lang/Object;)Ljava/util/List;",
                true);
        m.visitFieldInsn(PUTSTATIC, name, "$VALUES_LIST", "Ljava/util/List;");
        m.visitInsn(RETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();
    }

    private static void pushConstEnumValue(
            MethodVisitor m, HirEnumInfo.HirEnumConstant c, PrimitiveKind targetKind) {
        if (c.hasConstNull() || c.constScalarValue() == null) {
            m.visitInsn(ACONST_NULL);
            return;
        }
        Object v = c.constScalarValue();
        switch (targetKind) {
            case BOOL -> ConstantPool.pushInt(m, ((Boolean) v) ? 1 : 0);
            case BYTE -> ConstantPool.pushInt(m, ((Number) v).byteValue());
            case SHORT -> ConstantPool.pushInt(m, ((Number) v).shortValue());
            case INT -> ConstantPool.pushInt(m, ((Number) v).intValue());
            case CHAR ->
                    ConstantPool.pushInt(
                            m, v instanceof Character ch ? ch : ((Number) v).intValue());
            case LONG -> m.visitLdcInsn(((Number) v).longValue());
            case FLOAT -> m.visitLdcInsn(((Number) v).floatValue());
            case DOUBLE -> m.visitLdcInsn(((Number) v).doubleValue());
            case NONE -> {
                if (v instanceof String s) {
                    ConstantPool.pushString(m, s);
                } else if (v instanceof Boolean b) {
                    ConstantPool.pushInt(m, b ? 1 : 0);
                    m.visitMethodInsn(
                            INVOKESTATIC,
                            "java/lang/Boolean",
                            "valueOf",
                            "(Z)Ljava/lang/Boolean;",
                            false);
                } else if (v instanceof Byte b) {
                    ConstantPool.pushInt(m, b);
                    m.visitMethodInsn(
                            INVOKESTATIC,
                            "java/lang/Byte",
                            "valueOf",
                            "(B)Ljava/lang/Byte;",
                            false);
                } else if (v instanceof Short s) {
                    ConstantPool.pushInt(m, s);
                    m.visitMethodInsn(
                            INVOKESTATIC,
                            "java/lang/Short",
                            "valueOf",
                            "(S)Ljava/lang/Short;",
                            false);
                } else if (v instanceof Integer i) {
                    ConstantPool.pushInt(m, i);
                    m.visitMethodInsn(
                            INVOKESTATIC,
                            "java/lang/Integer",
                            "valueOf",
                            "(I)Ljava/lang/Integer;",
                            false);
                } else if (v instanceof Long l) {
                    m.visitLdcInsn(l);
                    m.visitMethodInsn(
                            INVOKESTATIC,
                            "java/lang/Long",
                            "valueOf",
                            "(J)Ljava/lang/Long;",
                            false);
                } else if (v instanceof Character ch) {
                    ConstantPool.pushInt(m, ch);
                    m.visitMethodInsn(
                            INVOKESTATIC,
                            "java/lang/Character",
                            "valueOf",
                            "(C)Ljava/lang/Character;",
                            false);
                } else {
                    m.visitInsn(ACONST_NULL);
                }
            }
        }
    }

    private static void emitJavaValuesAndValueOf(ClassWriter writer, String name, String selfDesc) {
        MethodVisitor values =
                writer.visitMethod(ACC_PUBLIC | ACC_STATIC, "values", "()[" + selfDesc, null, null);
        values.visitCode();
        values.visitFieldInsn(GETSTATIC, name, "$VALUES", "[" + selfDesc);
        values.visitMethodInsn(
                INVOKEVIRTUAL, "[" + selfDesc, "clone", "()Ljava/lang/Object;", false);
        values.visitTypeInsn(CHECKCAST, "[" + selfDesc);
        values.visitInsn(ARETURN);
        values.visitMaxs(0, 0);
        values.visitEnd();

        MethodVisitor valueOf =
                writer.visitMethod(
                        ACC_PUBLIC | ACC_STATIC,
                        "valueOf",
                        "(Ljava/lang/String;)" + selfDesc,
                        null,
                        null);
        valueOf.visitCode();
        valueOf.visitLdcInsn(Type.getObjectType(name));
        valueOf.visitVarInsn(ALOAD, 0);
        valueOf.visitMethodInsn(
                INVOKESTATIC,
                JAVA_ENUM,
                "valueOf",
                "(Ljava/lang/Class;Ljava/lang/String;)Ljava/lang/Enum;",
                false);
        valueOf.visitTypeInsn(CHECKCAST, name);
        valueOf.visitInsn(ARETURN);
        valueOf.visitMaxs(0, 0);
        valueOf.visitEnd();

        MethodVisitor enumValues =
                writer.visitMethod(ACC_PUBLIC, "enumValues", "()Ljava/util/List;", null, null);
        enumValues.visitCode();
        enumValues.visitFieldInsn(GETSTATIC, name, "$VALUES_LIST", "Ljava/util/List;");
        enumValues.visitInsn(ARETURN);
        enumValues.visitMaxs(0, 0);
        enumValues.visitEnd();
    }

    private static void emitBabbleValuesAndValueOf(
            ClassWriter writer, String name, String selfDesc, HirEnumInfo info) {
        MethodVisitor mv =
                writer.visitMethod(
                        ACC_PUBLIC | ACC_STATIC, "m$values", "()Ljava/util/List;", null, null);
        mv.visitCode();
        mv.visitFieldInsn(GETSTATIC, name, "$VALUES_LIST", "Ljava/util/List;");
        mv.visitInsn(ARETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();

        MethodVisitor vo =
                writer.visitMethod(
                        ACC_PUBLIC | ACC_STATIC,
                        "m$valueOf",
                        "(Ljava/lang/String;)" + selfDesc,
                        null,
                        null);
        vo.visitCode();
        Label notFound = new Label();
        vo.visitVarInsn(ALOAD, 0);
        vo.visitJumpInsn(IFNULL, notFound);

        TreeMap<Integer, List<Map.Entry<String, String>>> buckets = new TreeMap<>();
        List<HirEnumInfo.HirEnumConstant> consts = info.constants();
        for (HirEnumInfo.HirEnumConstant c : consts) {
            buckets.computeIfAbsent(c.name().hashCode(), h -> new ArrayList<>())
                    .add(Map.entry(c.name(), c.name()));
        }
        for (Map.Entry<String, Integer> a : info.aliases().entrySet()) {
            String targetName = consts.get(a.getValue()).name();
            buckets.computeIfAbsent(a.getKey().hashCode(), h -> new ArrayList<>())
                    .add(Map.entry(a.getKey(), targetName));
        }

        int bCount = buckets.size();
        int[] hashes = new int[bCount];
        Label[] labels = new Label[bCount];
        List<List<Map.Entry<String, String>>> entries = new ArrayList<>(bCount);
        int idx = 0;
        for (Map.Entry<Integer, List<Map.Entry<String, String>>> b : buckets.entrySet()) {
            hashes[idx] = b.getKey();
            labels[idx] = new Label();
            entries.add(b.getValue());
            idx++;
        }
        vo.visitVarInsn(ALOAD, 0);
        vo.visitMethodInsn(INVOKEVIRTUAL, "java/lang/String", "hashCode", "()I", false);
        vo.visitLookupSwitchInsn(notFound, hashes, labels);
        for (int b = 0; b < bCount; b++) {
            vo.visitLabel(labels[b]);
            for (Map.Entry<String, String> e : entries.get(b)) {
                Label next = new Label();
                ConstantPool.pushString(vo, e.getKey());
                vo.visitVarInsn(ALOAD, 0);
                vo.visitMethodInsn(
                        INVOKEVIRTUAL,
                        "java/lang/String",
                        "equals",
                        "(Ljava/lang/Object;)Z",
                        false);
                vo.visitJumpInsn(IFEQ, next);
                vo.visitFieldInsn(GETSTATIC, name, e.getValue(), selfDesc);
                vo.visitInsn(ARETURN);
                vo.visitLabel(next);
            }
            vo.visitJumpInsn(GOTO, notFound);
        }
        vo.visitLabel(notFound);
        vo.visitInsn(ACONST_NULL);
        vo.visitInsn(ARETURN);
        vo.visitMaxs(0, 0);
        vo.visitEnd();
    }

    private static void emitFromValue(
            ClassWriter writer,
            String name,
            String selfDesc,
            HirEnumInfo info,
            boolean allConst,
            PrimitiveKind valKind,
            String valDesc) {
        // 1. Boxed scan helper m$fromValueBoxed(Object) -> E (handles dynamic calls, unions,
        // records, and runtime-initialized enums via Operators.equal).
        MethodVisitor boxed =
                writer.visitMethod(
                        ACC_PUBLIC | ACC_STATIC,
                        "m$fromValueBoxed",
                        "(Ljava/lang/Object;)" + selfDesc,
                        null,
                        null);
        boxed.visitCode();
        boxed.visitFieldInsn(GETSTATIC, name, "$VALUES", "[" + selfDesc);
        boxed.visitVarInsn(ASTORE, 1);
        boxed.visitInsn(ICONST_0);
        boxed.visitVarInsn(ISTORE, 2);
        Label loop = new Label();
        Label done = new Label();
        boxed.visitLabel(loop);
        boxed.visitVarInsn(ILOAD, 2);
        boxed.visitVarInsn(ALOAD, 1);
        boxed.visitInsn(ARRAYLENGTH);
        boxed.visitJumpInsn(IF_ICMPGE, done);
        boxed.visitVarInsn(ALOAD, 1);
        boxed.visitVarInsn(ILOAD, 2);
        boxed.visitInsn(AALOAD);
        boxed.visitVarInsn(ASTORE, 3);
        boxed.visitVarInsn(ALOAD, 3);
        emitReadValue(boxed, name, valDesc, info.perEvalValues());
        if (valKind.isPrimitive()) {
            boxPrimitive(boxed, valKind);
        }
        boxed.visitVarInsn(ALOAD, 0);
        boxed.visitMethodInsn(
                INVOKESTATIC,
                RUNTIME + "Operators",
                "structuralEqual",
                "(Ljava/lang/Object;Ljava/lang/Object;)Z",
                false);
        Label next = new Label();
        boxed.visitJumpInsn(IFEQ, next);
        boxed.visitVarInsn(ALOAD, 3);
        boxed.visitInsn(ARETURN);
        boxed.visitLabel(next);
        boxed.visitIincInsn(2, 1);
        boxed.visitJumpInsn(GOTO, loop);
        boxed.visitLabel(done);
        boxed.visitInsn(ACONST_NULL);
        boxed.visitInsn(ARETURN);
        boxed.visitMaxs(0, 0);
        boxed.visitEnd();

        // 2. Typed m$fromValue(<valDesc>) -> E.
        MethodVisitor mv =
                writer.visitMethod(
                        ACC_PUBLIC | ACC_STATIC,
                        "m$fromValue",
                        "(" + valDesc + ")" + selfDesc,
                        null,
                        null);
        mv.visitCode();
        List<HirEnumInfo.HirEnumConstant> consts = info.constants();
        if (allConst
                && (valKind == PrimitiveKind.BYTE
                        || valKind == PrimitiveKind.SHORT
                        || valKind == PrimitiveKind.INT
                        || valKind == PrimitiveKind.CHAR)) {
            TreeMap<Integer, String> map = new TreeMap<>();
            for (HirEnumInfo.HirEnumConstant c : consts) {
                Object v = c.constScalarValue();
                int k = v instanceof Character ch ? ch : ((Number) v).intValue();
                map.put(k, c.name());
            }
            int[] keys = new int[map.size()];
            Label[] labels = new Label[map.size()];
            String[] names = new String[map.size()];
            int i = 0;
            for (Map.Entry<Integer, String> e : map.entrySet()) {
                keys[i] = e.getKey();
                labels[i] = new Label();
                names[i] = e.getValue();
                i++;
            }
            Label notFound = new Label();
            mv.visitVarInsn(ILOAD, 0);
            MatchEmitter.emitIntSwitch(mv, keys, labels, notFound);
            for (int k = 0; k < keys.length; k++) {
                mv.visitLabel(labels[k]);
                mv.visitFieldInsn(GETSTATIC, name, names[k], selfDesc);
                mv.visitInsn(ARETURN);
            }
            mv.visitLabel(notFound);
            mv.visitInsn(ACONST_NULL);
            mv.visitInsn(ARETURN);
        } else if (allConst && valKind == PrimitiveKind.LONG) {
            for (HirEnumInfo.HirEnumConstant c : consts) {
                Label nextC = new Label();
                mv.visitVarInsn(LLOAD, 0);
                mv.visitLdcInsn(((Number) c.constScalarValue()).longValue());
                mv.visitInsn(LCMP);
                mv.visitJumpInsn(IFNE, nextC);
                mv.visitFieldInsn(GETSTATIC, name, c.name(), selfDesc);
                mv.visitInsn(ARETURN);
                mv.visitLabel(nextC);
            }
            mv.visitInsn(ACONST_NULL);
            mv.visitInsn(ARETURN);
        } else if (allConst && valKind == PrimitiveKind.BOOL) {
            for (HirEnumInfo.HirEnumConstant c : consts) {
                Label nextC = new Label();
                mv.visitVarInsn(ILOAD, 0);
                ConstantPool.pushInt(mv, ((Boolean) c.constScalarValue()) ? 1 : 0);
                mv.visitJumpInsn(IF_ICMPNE, nextC);
                mv.visitFieldInsn(GETSTATIC, name, c.name(), selfDesc);
                mv.visitInsn(ARETURN);
                mv.visitLabel(nextC);
            }
            mv.visitInsn(ACONST_NULL);
            mv.visitInsn(ARETURN);
        } else {
            loadKindOn(mv, valKind, 0);
            if (valKind.isPrimitive()) {
                boxPrimitive(mv, valKind);
            }
            mv.visitMethodInsn(
                    INVOKESTATIC,
                    name,
                    "m$fromValueBoxed",
                    "(Ljava/lang/Object;)" + selfDesc,
                    false);
            mv.visitInsn(ARETURN);
        }
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    /**
     * Evaluates the runtime backing value initializers of an enum whose values are shared by every
     * evaluation (when not all compile-time scalar literals) into the constants' {@code f$value},
     * then checks them for duplicates when needed. Runs once, on the first evaluation.
     */
    static void emitSharedValueInits(
            HirEmitter emitter, HirExpr.ClassExpr expr, HirEnumInfo info, String enumJvm) {
        if (info == null || !info.hasValue() || allConstInit(info)) {
            return;
        }
        MethodVisitor mv = emitter.ctx.mv;
        PrimitiveKind valKind = info.valueKind();
        String valDesc = jvmDescriptor(valKind);
        String selfDesc = "L" + enumJvm + ";";
        List<HirEnumInfo.HirEnumConstant> consts = info.constants();
        for (HirEnumInfo.HirEnumConstant c : consts) {
            if (c.initExpr() != null) {
                mv.visitFieldInsn(GETSTATIC, enumJvm, c.name(), selfDesc);
                emitter.emitAs(c.initExpr(), valKind);
                mv.visitFieldInsn(PUTFIELD, enumJvm, "f$value", valDesc);
            }
        }
        if (info.needsRuntimeDuplicateCheck()) {
            ConstantPool.pushInt(mv, consts.size());
            mv.visitTypeInsn(ANEWARRAY, "java/lang/Object");
            for (int i = 0; i < consts.size(); i++) {
                mv.visitInsn(DUP);
                ConstantPool.pushInt(mv, i);
                mv.visitFieldInsn(GETSTATIC, enumJvm, consts.get(i).name(), selfDesc);
                mv.visitFieldInsn(GETFIELD, enumJvm, "f$value", valDesc);
                if (valKind.isPrimitive()) {
                    boxOn(mv, valKind);
                }
                mv.visitInsn(AASTORE);
            }
            emitter.ctx.line(expr.meta().line());
            mv.visitMethodInsn(
                    INVOKESTATIC,
                    ENUM_RUNTIME,
                    "checkUniqueValues",
                    "([Ljava/lang/Object;)V",
                    false);
        }
    }

    /**
     * Evaluates the class expression of a per-evaluation enum ({@code HirEnumInfo.perEval},
     * BIP065-D5), leaving its {@code BabbleClass} for this evaluation on the stack. The JVM enum
     * constants are shared by every evaluation of the compiled script, but each evaluation builds
     * its own {@code BabbleClass} over its own namespace and registers it in its {@code
     * ScriptRuntime} (where the enum's methods and {@code $babble$class()} find it), then computes
     * its own backing values when they are per evaluation too, and runs the static block. {@code
     * $babble$class$static} keeps the latest one, for code that runs outside any evaluation.
     */
    static void emitPerEvalClassExpr(
            HirEmitter emitter, HirExpr.ClassExpr expr, HirClass cls, ClassGen gen) {
        MethodEmitContext ctx = emitter.ctx;
        MethodVisitor mv = ctx.mv;
        String enumJvm = gen.name;
        HirEnumInfo info = cls.enumInfo();
        String bcDesc = "L" + BABBLE_CLASS + ";";

        // 1. This evaluation's BabbleClass, registered in its runtime before anything can call
        // the enum's methods or read its per-evaluation values.
        emitter.constantPool.emitClassShape(mv, cls.shape());
        emitter.loadCurrentNamespace();
        mv.visitFieldInsn(GETSTATIC, ARGUMENTS, "NONE", "[Ljava/lang/Object;");
        mv.visitFieldInsn(GETSTATIC, ENUM_RUNTIME, "CANNOT_INSTANTIATE", "L" + CLASS_BODY + ";");
        emitter.emitTypeRefs(cls.implementedTypes());
        mv.visitInsn(ACONST_NULL);
        mv.visitMethodInsn(
                INVOKESTATIC,
                CLASSES,
                "newClass",
                "(L"
                        + CLASS_SHAPE
                        + ";L"
                        + NAMESPACE
                        + ";[Ljava/lang/Object;L"
                        + CLASS_BODY
                        + ";[Ljava/lang/Object;L"
                        + INSTANCE_FACTORY
                        + ";)"
                        + bcDesc,
                false);
        mv.visitInsn(DUP);
        mv.visitFieldInsn(PUTSTATIC, enumJvm, "$babble$class$static", bcDesc);
        emitter.registerCompiledClassInRuntime(gen);

        // 2. The first evaluation binds the shared constants (and their invariant values); every
        // later one only registers the static members on its own BabbleClass.
        Label notFirst = new Label();
        Label statics = new Label();
        mv.visitFieldInsn(GETSTATIC, enumJvm, "$babble$enum$ready", bcDesc);
        mv.visitJumpInsn(IFNONNULL, notFirst);
        mv.visitInsn(DUP);
        mv.visitMethodInsn(INVOKESTATIC, enumJvm, "$bindRuntime", "(" + bcDesc + ")V", false);
        if (!info.perEvalValues()) {
            emitSharedValueInits(emitter, expr, info, enumJvm);
        }
        mv.visitJumpInsn(GOTO, statics);
        mv.visitLabel(notFirst);
        mv.visitInsn(DUP);
        mv.visitMethodInsn(INVOKESTATIC, enumJvm, "$registerStatics", "(" + bcDesc + ")V", false);
        mv.visitLabel(statics);

        // 3. Per-evaluation backing values, bound before they are computed so an initializer can
        // read an earlier constant's value.
        if (info.perEvalValues()) {
            emitPerEvalValueInits(emitter, expr, info, enumJvm);
        }

        // 4. The static block, then mark the shared constants bound.
        emitter.emitStaticBlock(cls.staticBlock());
        mv.visitInsn(DUP);
        mv.visitFieldInsn(PUTSTATIC, enumJvm, "$babble$enum$ready", bcDesc);
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private static void emitPerEvalValueInits(
            HirEmitter emitter, HirExpr.ClassExpr expr, HirEnumInfo info, String enumJvm) {
        MethodEmitContext ctx = emitter.ctx;
        MethodVisitor mv = ctx.mv;
        PrimitiveKind valKind = info.valueKind();
        String valDesc = jvmDescriptor(valKind);
        String selfDesc = "L" + enumJvm + ";";
        List<HirEnumInfo.HirEnumConstant> consts = info.constants();
        int values = ctx.newLocal();
        ConstantPool.pushInt(mv, consts.size());
        mv.visitTypeInsn(ANEWARRAY, "java/lang/Object");
        mv.visitVarInsn(ASTORE, values);
        mv.visitInsn(DUP);
        mv.visitVarInsn(ALOAD, values);
        mv.visitMethodInsn(
                INVOKEVIRTUAL,
                BABBLE_CLASS,
                "bindPerEvalEnumValues",
                "([Ljava/lang/Object;)V",
                false);
        for (int i = 0; i < consts.size(); i++) {
            HirEnumInfo.HirEnumConstant c = consts.get(i);
            mv.visitVarInsn(ALOAD, values);
            ConstantPool.pushInt(mv, i);
            if (c.initExpr() != null) {
                emitter.emitAs(c.initExpr(), valKind);
            } else {
                mv.visitFieldInsn(GETSTATIC, enumJvm, c.name(), selfDesc);
                mv.visitFieldInsn(GETFIELD, enumJvm, "f$value", valDesc);
            }
            if (valKind.isPrimitive()) {
                boxOn(mv, valKind);
            }
            mv.visitInsn(AASTORE);
        }
        if (info.needsRuntimeDuplicateCheck()) {
            ctx.line(expr.meta().line());
            mv.visitVarInsn(ALOAD, values);
            mv.visitMethodInsn(
                    INVOKESTATIC,
                    ENUM_RUNTIME,
                    "checkUniqueValues",
                    "([Ljava/lang/Object;)V",
                    false);
        }
    }

    /**
     * Reads the backing value of the enum constant on the stack: its {@code f$value} field, or for
     * a per-evaluation-values enum, the current evaluation's value through {@code $value()}.
     */
    static void emitReadValue(MethodVisitor mv, String name, String valDesc, boolean perEval) {
        if (perEval) {
            mv.visitMethodInsn(INVOKEVIRTUAL, name, "$value", "()" + valDesc, false);
        } else {
            mv.visitFieldInsn(GETFIELD, name, "f$value", valDesc);
        }
    }

    /**
     * {@code $value()}: this constant's backing value, so code outside the declaring module reads
     * it without knowing whether the values are per evaluation. A per-evaluation-values enum takes
     * it from the current evaluation's {@code BabbleClass} (falling back to the latest one outside
     * any evaluation, then to {@code f$value} before any evaluation computed them) (BIP065-D5).
     */
    private static void emitValueAccessor(
            ClassWriter writer,
            String name,
            HirEnumInfo info,
            PrimitiveKind valKind,
            String valDesc) {
        MethodVisitor m =
                writer.visitMethod(
                        ACC_PUBLIC | ACC_FINAL | ACC_SYNTHETIC,
                        "$value",
                        "()" + valDesc,
                        null,
                        null);
        m.visitCode();
        if (info.perEvalValues()) {
            Label fallback = new Label();
            m.visitLdcInsn(Type.getObjectType(name));
            m.visitFieldInsn(GETSTATIC, name, "$babble$class$static", "L" + BABBLE_CLASS + ";");
            m.visitMethodInsn(
                    INVOKESTATIC,
                    ENUM_RUNTIME,
                    "perEvalValues",
                    "(Ljava/lang/Class;L" + BABBLE_CLASS + ";)[Ljava/lang/Object;",
                    false);
            m.visitInsn(DUP);
            m.visitJumpInsn(IFNULL, fallback);
            m.visitVarInsn(ALOAD, 0);
            m.visitMethodInsn(INVOKEVIRTUAL, JAVA_ENUM, "ordinal", "()I", false);
            m.visitInsn(AALOAD);
            if (valKind.isPrimitive()) {
                unboxOn(m, valKind);
            } else {
                String internal = Type.getType(valDesc).getInternalName();
                if (!"java/lang/Object".equals(internal)) {
                    m.visitTypeInsn(CHECKCAST, internal);
                }
            }
            m.visitInsn(Type.getType(valDesc).getOpcode(IRETURN));
            m.visitLabel(fallback);
            m.visitInsn(POP);
        }
        m.visitVarInsn(ALOAD, 0);
        m.visitFieldInsn(GETFIELD, name, "f$value", valDesc);
        m.visitInsn(Type.getType(valDesc).getOpcode(IRETURN));
        m.visitMaxs(0, 0);
        m.visitEnd();
    }

    private static void emitBindRuntime(
            ClassWriter writer,
            String name,
            String selfDesc,
            HirEnumInfo info,
            boolean hasValue,
            boolean hasRtField) {
        MethodVisitor m =
                writer.visitMethod(
                        ACC_PUBLIC | ACC_STATIC | ACC_SYNTHETIC,
                        "$bindRuntime",
                        "(L" + BABBLE_CLASS + ";)V",
                        null,
                        null);
        m.visitCode();
        if (hasRtField) {
            int arrSlot = 1;
            int idxSlot = 2;
            int rtSlot = 3;
            m.visitMethodInsn(
                    INVOKESTATIC, SCRIPT_RUNTIME, "current", "()L" + SCRIPT_RUNTIME + ";", false);
            m.visitVarInsn(ASTORE, rtSlot);
            // Attach $babble$rt when implementing Java interfaces.
            m.visitFieldInsn(GETSTATIC, name, "$VALUES", "[" + selfDesc);
            m.visitVarInsn(ASTORE, arrSlot);
            m.visitInsn(ICONST_0);
            m.visitVarInsn(ISTORE, idxSlot);
            Label loop = new Label();
            Label done = new Label();
            m.visitLabel(loop);
            m.visitVarInsn(ILOAD, idxSlot);
            m.visitVarInsn(ALOAD, arrSlot);
            m.visitInsn(ARRAYLENGTH);
            m.visitJumpInsn(IF_ICMPGE, done);
            m.visitVarInsn(ALOAD, arrSlot);
            m.visitVarInsn(ILOAD, idxSlot);
            m.visitInsn(AALOAD);
            m.visitVarInsn(ALOAD, rtSlot);
            m.visitFieldInsn(PUTFIELD, name, "$babble$rt", "L" + SCRIPT_RUNTIME + ";");
            m.visitIincInsn(idxSlot, 1);
            m.visitJumpInsn(GOTO, loop);
            m.visitLabel(done);
        }

        m.visitVarInsn(ALOAD, 0);
        m.visitMethodInsn(
                INVOKESTATIC, name, "$registerStatics", "(L" + BABBLE_CLASS + ";)V", false);
        m.visitInsn(RETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();

        // Register static members on a BabbleClass: once per BabbleClass, so once per evaluation
        // for a per-evaluation enum (BIP065-D5).
        m =
                writer.visitMethod(
                        ACC_PUBLIC | ACC_STATIC | ACC_SYNTHETIC,
                        "$registerStatics",
                        "(L" + BABBLE_CLASS + ";)V",
                        null,
                        null);
        m.visitCode();
        List<HirEnumInfo.HirEnumConstant> consts = info.constants();
        List<Map.Entry<String, Integer>> aliases = new ArrayList<>(info.aliases().entrySet());
        m.visitVarInsn(ALOAD, 0);
        m.visitFieldInsn(GETSTATIC, name, "$VALUES_LIST", "Ljava/util/List;");
        ConstantPool.pushInt(m, consts.size());
        m.visitTypeInsn(ANEWARRAY, "java/lang/String");
        for (int i = 0; i < consts.size(); i++) {
            m.visitInsn(DUP);
            ConstantPool.pushInt(m, i);
            ConstantPool.pushString(m, consts.get(i).name());
            m.visitInsn(AASTORE);
        }
        ConstantPool.pushInt(m, aliases.size());
        m.visitTypeInsn(ANEWARRAY, "java/lang/String");
        for (int i = 0; i < aliases.size(); i++) {
            m.visitInsn(DUP);
            ConstantPool.pushInt(m, i);
            ConstantPool.pushString(m, aliases.get(i).getKey());
            m.visitInsn(AASTORE);
        }
        ConstantPool.pushInt(m, aliases.size());
        m.visitIntInsn(NEWARRAY, T_INT);
        for (int i = 0; i < aliases.size(); i++) {
            m.visitInsn(DUP);
            ConstantPool.pushInt(m, i);
            ConstantPool.pushInt(m, aliases.get(i).getValue());
            m.visitInsn(IASTORE);
        }
        m.visitLdcInsn(
                new Handle(
                        H_INVOKESTATIC,
                        name,
                        "m$valueOf",
                        "(Ljava/lang/String;)" + selfDesc,
                        false));
        if (hasValue) {
            m.visitLdcInsn(
                    new Handle(
                            H_INVOKESTATIC,
                            name,
                            "m$fromValueBoxed",
                            "(Ljava/lang/Object;)" + selfDesc,
                            false));
        } else {
            m.visitInsn(ACONST_NULL);
        }
        m.visitMethodInsn(
                INVOKESTATIC,
                ENUM_RUNTIME,
                "registerEnumStatics",
                "(L"
                        + BABBLE_CLASS
                        + ";Ljava/util/List;[Ljava/lang/String;[Ljava/lang/String;[I"
                        + "Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodHandle;)V",
                false);
        m.visitInsn(RETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();
    }

    private static void emitBabbleFieldHooks(
            ClassGen gen,
            ClassWriter writer,
            String name,
            ClassShape shape,
            boolean hasValue,
            PrimitiveKind valKind,
            String valDesc) {
        MethodVisitor gf =
                writer.visitMethod(
                        ACC_PUBLIC | ACC_SYNTHETIC,
                        "$babble$field",
                        "(I)Ljava/lang/Object;",
                        null,
                        null);
        gf.visitCode();
        Label fallback = new Label();
        int count = shape.memberCount();
        if (count > 0) {
            Label[] cases = new Label[count];
            for (int i = 0; i < count; i++) {
                cases[i] = new Label();
            }
            gf.visitVarInsn(ILOAD, 1);
            gf.visitTableSwitchInsn(0, count - 1, fallback, cases);
            for (int i = 0; i < count; i++) {
                gf.visitLabel(cases[i]);
                String mName = shape.member(i);
                if ("name".equals(mName)) {
                    gf.visitVarInsn(ALOAD, 0);
                    gf.visitMethodInsn(
                            INVOKEVIRTUAL, JAVA_ENUM, "name", "()Ljava/lang/String;", false);
                    gf.visitInsn(ARETURN);
                } else if ("ordinal".equals(mName)) {
                    gf.visitVarInsn(ALOAD, 0);
                    gf.visitMethodInsn(INVOKEVIRTUAL, JAVA_ENUM, "ordinal", "()I", false);
                    gf.visitMethodInsn(
                            INVOKESTATIC,
                            "java/lang/Integer",
                            "valueOf",
                            "(I)Ljava/lang/Integer;",
                            false);
                    gf.visitInsn(ARETURN);
                } else if (hasValue && "value".equals(mName)) {
                    gf.visitVarInsn(ALOAD, 0);
                    emitReadValue(gf, name, valDesc, gen.cls.enumInfo().perEvalValues());
                    if (valKind.isPrimitive()) {
                        boxPrimitive(gf, valKind);
                    }
                    gf.visitInsn(ARETURN);
                } else if (gen.isStaticMethodMember(i)) {
                    gen.loadStaticMethodMember(gf, i);
                    gf.visitInsn(ARETURN);
                } else {
                    gf.visitInsn(ACONST_NULL);
                    gf.visitInsn(ARETURN);
                }
            }
        }
        gf.visitLabel(fallback);
        gf.visitInsn(ACONST_NULL);
        gf.visitInsn(ARETURN);
        gf.visitMaxs(0, 0);
        gf.visitEnd();
    }

    private static void boxPrimitive(MethodVisitor mv, PrimitiveKind kind) {
        switch (kind) {
            case BOOL ->
                    mv.visitMethodInsn(
                            INVOKESTATIC,
                            "java/lang/Boolean",
                            "valueOf",
                            "(Z)Ljava/lang/Boolean;",
                            false);
            case BYTE ->
                    mv.visitMethodInsn(
                            INVOKESTATIC,
                            "java/lang/Byte",
                            "valueOf",
                            "(B)Ljava/lang/Byte;",
                            false);
            case SHORT ->
                    mv.visitMethodInsn(
                            INVOKESTATIC,
                            "java/lang/Short",
                            "valueOf",
                            "(S)Ljava/lang/Short;",
                            false);
            case INT ->
                    mv.visitMethodInsn(
                            INVOKESTATIC,
                            "java/lang/Integer",
                            "valueOf",
                            "(I)Ljava/lang/Integer;",
                            false);
            case LONG ->
                    mv.visitMethodInsn(
                            INVOKESTATIC,
                            "java/lang/Long",
                            "valueOf",
                            "(J)Ljava/lang/Long;",
                            false);
            case CHAR ->
                    mv.visitMethodInsn(
                            INVOKESTATIC,
                            "java/lang/Character",
                            "valueOf",
                            "(C)Ljava/lang/Character;",
                            false);
            case FLOAT ->
                    mv.visitMethodInsn(
                            INVOKESTATIC,
                            "java/lang/Float",
                            "valueOf",
                            "(F)Ljava/lang/Float;",
                            false);
            case DOUBLE ->
                    mv.visitMethodInsn(
                            INVOKESTATIC,
                            "java/lang/Double",
                            "valueOf",
                            "(D)Ljava/lang/Double;",
                            false);
            case NONE -> {}
        }
    }
}
