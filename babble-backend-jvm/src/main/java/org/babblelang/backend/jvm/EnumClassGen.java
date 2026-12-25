package org.babblelang.backend.jvm;

import static java.lang.classfile.ClassFile.*;
import static org.babblelang.backend.jvm.JvmPrimitives.*;

import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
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
        JvmClassBuilder writer = gen.writer;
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

        writer.header(
                JAVA_25_VERSION,
                ACC_PUBLIC | ACC_FINAL | ACC_SUPER | ACC_ENUM,
                name,
                JAVA_ENUM,
                ifaces);
        writer.signature(sig.toString());
        writer.nestHost(emitter.className);
        emitter.registerLocalInnerClassIfNeeded(writer, name, ACC_PUBLIC | ACC_FINAL | ACC_ENUM);
        writer.source(emitter.sourceFile, emitter.debugEmitter.smap());
        writer.babbleTypeId(shape.id());

        boolean hasRtField = !gen.javaInterfaces.isEmpty();
        // Singleton BabbleClass cache (+ $babble$rt only when implementing Java interfaces).
        if (hasRtField) {
            writer.addField(ACC_PUBLIC | ACC_SYNTHETIC, "$babble$rt", "L" + SCRIPT_RUNTIME + ";");
        }
        writer.addField(
                ACC_PUBLIC | ACC_STATIC | ACC_VOLATILE | ACC_SYNTHETIC,
                "$babble$class$static",
                "L" + BABBLE_CLASS + ";");
        writer.addField(
                ACC_PUBLIC | ACC_STATIC | ACC_VOLATILE | ACC_SYNTHETIC,
                "$babble$enum$ready",
                "L" + BABBLE_CLASS + ";");

        if (hasValue) {
            int valAccess = allConst ? (ACC_PUBLIC | ACC_FINAL) : ACC_PUBLIC;
            writer.addField(valAccess, "f$value", valDesc);
        }

        String selfDesc = "L" + name + ";";
        for (HirEnumInfo.HirEnumConstant c : info.constants()) {
            writer.addField(ACC_PUBLIC | ACC_STATIC | ACC_FINAL | ACC_ENUM, c.name(), selfDesc);
        }
        for (String alias : info.aliases().keySet()) {
            writer.addField(ACC_PUBLIC | ACC_STATIC | ACC_FINAL, alias, selfDesc);
        }
        writer.addField(
                ACC_PRIVATE | ACC_STATIC | ACC_FINAL | ACC_SYNTHETIC, "$VALUES", "[" + selfDesc);
        writer.addField(
                ACC_PUBLIC | ACC_STATIC | ACC_FINAL | ACC_SYNTHETIC,
                "$VALUES_LIST",
                "Ljava/util/List;");

        boolean constInitVal = hasValue && allConst;
        String ctorDesc =
                constInitVal ? "(Ljava/lang/String;I" + valDesc + ")V" : "(Ljava/lang/String;I)V";
        emitCtor(writer, name, ctorDesc, constInitVal, valKind, valDesc);
        emitClinit(writer, name, selfDesc, ctorDesc, info, constInitVal, valKind);
        emitJavaValuesAndValueOf(writer, name, selfDesc);
        emitEnumFlagBit(writer, name, info);
        emitBabbleValuesAndValueOf(writer, name, selfDesc, info);
        if (hasValue) {
            emitFromValue(writer, name, selfDesc, info, allConst, valKind, valDesc);
        }
        if (hasValue) {
            emitValueAccessor(writer, name, info, valKind, valDesc);
        }
        emitBindRuntime(writer, name, selfDesc, info, hasValue, hasRtField);

        if (hasRtField) {
            JvmCodeWriter lookupMv =
                    writer.beginMethod(
                            ACC_PUBLIC | ACC_SYNTHETIC,
                            "$babble$lookup",
                            "()Ljava/lang/invoke/MethodHandles$Lookup;");
            lookupMv.invokestatic(
                    "java/lang/invoke/MethodHandles",
                    "lookup",
                    "()Ljava/lang/invoke/MethodHandles$Lookup;");
            lookupMv.areturn();
        }

        emitBabbleFieldHooks(gen, writer, name, shape, hasValue, valKind, valDesc);
        ClassRuntimeHooksGen.emitCompiledObjectFieldGetters(
                writer, name, true, gen.perEvalEnum, hasRtField);
        gen.scheduleOwnMethods();
    }

    private static void emitCtor(
            JvmClassBuilder writer,
            String name,
            String ctorDesc,
            boolean constInitVal,
            PrimitiveKind valKind,
            String valDesc) {
        JvmCodeWriter m = writer.beginMethod(ACC_PRIVATE, "<init>", ctorDesc);
        m.aload(0);
        m.aload(1);
        m.iload(2);
        m.invokespecial(JAVA_ENUM, "<init>", "(Ljava/lang/String;I)V");
        if (constInitVal) {
            m.aload(0);
            loadKindOn(m, valKind, 3);
            m.putfield(name, "f$value", valDesc);
        }
        m.return_();
    }

    private static void emitClinit(
            JvmClassBuilder writer,
            String name,
            String selfDesc,
            String ctorDesc,
            HirEnumInfo info,
            boolean constInitVal,
            PrimitiveKind valKind) {
        JvmCodeWriter m = writer.beginMethod(ACC_STATIC, "<clinit>", "()V");
        List<HirEnumInfo.HirEnumConstant> consts = info.constants();
        for (HirEnumInfo.HirEnumConstant c : consts) {
            m.new_(name);
            m.dup();
            ConstantPool.pushString(m, c.name());
            ConstantPool.pushInt(m, c.ordinal());
            if (constInitVal) {
                pushConstEnumValue(m, c, valKind);
            }
            m.invokespecial(name, "<init>", ctorDesc);
            m.putstatic(name, c.name(), selfDesc);
        }
        for (Map.Entry<String, Integer> a : info.aliases().entrySet()) {
            String targetName = consts.get(a.getValue()).name();
            m.getstatic(name, targetName, selfDesc);
            m.putstatic(name, a.getKey(), selfDesc);
        }
        ConstantPool.pushInt(m, consts.size());
        m.anewarray(name);
        for (int i = 0; i < consts.size(); i++) {
            m.dup();
            ConstantPool.pushInt(m, i);
            m.getstatic(name, consts.get(i).name(), selfDesc);
            m.aastore();
        }
        m.dup();
        m.putstatic(name, "$VALUES", "[" + selfDesc);
        m.invokestatic("java/util/List", "of", "([Ljava/lang/Object;)Ljava/util/List;", true);
        m.putstatic(name, "$VALUES_LIST", "Ljava/util/List;");
        m.return_();
    }

    private static void pushConstEnumValue(
            JvmCodeWriter m, HirEnumInfo.HirEnumConstant c, PrimitiveKind targetKind) {
        if (c.hasConstNull() || c.constScalarValue() == null) {
            m.aconst_null();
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
            case LONG -> m.ldc(((Number) v).longValue());
            case FLOAT16 ->
                    ConstantPool.pushInt(m, ((org.babblelang.runtime.jvm.Float16) v).rawBits());
            case BFLOAT16 ->
                    ConstantPool.pushInt(m, ((org.babblelang.runtime.jvm.BFloat16) v).rawBits());
            case FLOAT -> m.ldc(((Number) v).floatValue());
            case DOUBLE -> m.ldc(((Number) v).doubleValue());
            case NONE -> {
                if (v instanceof String s) {
                    ConstantPool.pushString(m, s);
                } else if (v instanceof Boolean b) {
                    ConstantPool.pushInt(m, b ? 1 : 0);
                    m.invokestatic("java/lang/Boolean", "valueOf", "(Z)Ljava/lang/Boolean;");
                } else if (v instanceof Byte b) {
                    ConstantPool.pushInt(m, b);
                    m.invokestatic("java/lang/Byte", "valueOf", "(B)Ljava/lang/Byte;");
                } else if (v instanceof Short s) {
                    ConstantPool.pushInt(m, s);
                    m.invokestatic("java/lang/Short", "valueOf", "(S)Ljava/lang/Short;");
                } else if (v instanceof Integer i) {
                    ConstantPool.pushInt(m, i);
                    m.invokestatic("java/lang/Integer", "valueOf", "(I)Ljava/lang/Integer;");
                } else if (v instanceof Long l) {
                    m.ldc(l);
                    m.invokestatic("java/lang/Long", "valueOf", "(J)Ljava/lang/Long;");
                } else if (v instanceof Character ch) {
                    ConstantPool.pushInt(m, ch);
                    m.invokestatic("java/lang/Character", "valueOf", "(C)Ljava/lang/Character;");
                } else {
                    m.aconst_null();
                }
            }
        }
    }

    private static void emitJavaValuesAndValueOf(
            JvmClassBuilder writer, String name, String selfDesc) {
        JvmCodeWriter values =
                writer.beginMethod(ACC_PUBLIC | ACC_STATIC, "values", "()[" + selfDesc);
        values.getstatic(name, "$VALUES", "[" + selfDesc);
        values.invokevirtual("[" + selfDesc, "clone", "()Ljava/lang/Object;");
        values.checkcast("[" + selfDesc);
        values.areturn();

        JvmCodeWriter valueOf =
                writer.beginMethod(
                        ACC_PUBLIC | ACC_STATIC, "valueOf", "(Ljava/lang/String;)" + selfDesc);
        valueOf.ldc(JvmClassHierarchy.classDescOf(name));
        valueOf.aload(0);
        valueOf.invokestatic(
                JAVA_ENUM, "valueOf", "(Ljava/lang/Class;Ljava/lang/String;)Ljava/lang/Enum;");
        valueOf.checkcast(name);
        valueOf.areturn();

        JvmCodeWriter enumValues =
                writer.beginMethod(ACC_PUBLIC, "enumValues", "()Ljava/util/List;");
        enumValues.getstatic(name, "$VALUES_LIST", "Ljava/util/List;");
        enumValues.areturn();
    }

    private static void emitEnumFlagBit(JvmClassBuilder writer, String name, HirEnumInfo info) {
        if (!info.hasValue()) {
            return;
        }
        if (info.valueKind() == PrimitiveKind.INT) {
            JvmCodeWriter fb = writer.beginMethod(ACC_PUBLIC, "enumFlagBit", "()J");
            fb.aload(0);
            fb.getfield(name, "f$value", "I");
            fb.invokestatic("java/lang/Integer", "toUnsignedLong", "(I)J");
            fb.insn(Opcode.LRETURN);
        } else if (info.valueKind() == PrimitiveKind.LONG) {
            JvmCodeWriter fb = writer.beginMethod(ACC_PUBLIC, "enumFlagBit", "()J");
            fb.aload(0);
            fb.getfield(name, "f$value", "J");
            fb.insn(Opcode.LRETURN);
        }
    }

    private static void emitBabbleValuesAndValueOf(
            JvmClassBuilder writer, String name, String selfDesc, HirEnumInfo info) {
        JvmCodeWriter mv =
                writer.beginMethod(ACC_PUBLIC | ACC_STATIC, "m$values", "()Ljava/util/List;");
        mv.getstatic(name, "$VALUES_LIST", "Ljava/util/List;");
        mv.areturn();

        JvmCodeWriter vo =
                writer.beginMethod(
                        ACC_PUBLIC | ACC_STATIC, "m$valueOf", "(Ljava/lang/String;)" + selfDesc);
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
        emitStringLookupSwitch(vo, name, selfDesc, buckets, null, false);
    }

    private static void emitStringLookupSwitch(
            JvmCodeWriter mv,
            String name,
            String selfDesc,
            TreeMap<Integer, List<Map.Entry<String, String>>> buckets,
            String nullConstName,
            boolean checkInstanceOf) {
        JvmLabel notFound = new JvmLabel();
        if (nullConstName != null) {
            JvmLabel nonNull = new JvmLabel();
            mv.aload(0);
            mv.ifnonnull(nonNull);
            mv.getstatic(name, nullConstName, selfDesc);
            mv.areturn();
            mv.labelBinding(nonNull);
        } else {
            mv.aload(0);
            mv.ifnull(notFound);
        }
        if (checkInstanceOf) {
            mv.aload(0);
            mv.instanceof_("java/lang/String");
            mv.ifeq(notFound);
        }

        int bCount = buckets.size();
        int[] hashes = new int[bCount];
        JvmLabel[] labels = new JvmLabel[bCount];
        List<List<Map.Entry<String, String>>> entries = new ArrayList<>(bCount);
        int idx = 0;
        for (Map.Entry<Integer, List<Map.Entry<String, String>>> b : buckets.entrySet()) {
            hashes[idx] = b.getKey();
            labels[idx] = new JvmLabel();
            entries.add(b.getValue());
            idx++;
        }
        mv.aload(0);
        if (checkInstanceOf) {
            mv.checkcast("java/lang/String");
        }
        mv.invokevirtual("java/lang/String", "hashCode", "()I");
        mv.lookupswitch(notFound, hashes, labels);
        for (int b = 0; b < bCount; b++) {
            mv.labelBinding(labels[b]);
            for (Map.Entry<String, String> e : entries.get(b)) {
                JvmLabel next = new JvmLabel();
                ConstantPool.pushString(mv, e.getKey());
                mv.aload(0);
                mv.invokevirtual("java/lang/String", "equals", "(Ljava/lang/Object;)Z");
                mv.ifeq(next);
                mv.getstatic(name, e.getValue(), selfDesc);
                mv.areturn();
                mv.labelBinding(next);
            }
            mv.goto_(notFound);
        }
        mv.labelBinding(notFound);
        mv.aconst_null();
        mv.areturn();
    }

    private static boolean allConstStrings(List<HirEnumInfo.HirEnumConstant> consts) {
        boolean sawString = false;
        for (HirEnumInfo.HirEnumConstant c : consts) {
            if (!c.hasConstValue()) {
                return false;
            }
            if (c.hasConstNull()) {
                continue;
            }
            if (!(c.constScalarValue() instanceof String)) {
                return false;
            }
            sawString = true;
        }
        return sawString;
    }

    private static void emitFromValue(
            JvmClassBuilder writer,
            String name,
            String selfDesc,
            HirEnumInfo info,
            boolean allConst,
            PrimitiveKind valKind,
            String valDesc) {
        // 1. Boxed scan helper m$fromValueBoxed(Object) -> E (handles dynamic calls, unions,
        // records, and runtime-initialized enums via Operators.equal).
        JvmCodeWriter boxed =
                writer.beginMethod(
                        ACC_PUBLIC | ACC_STATIC,
                        "m$fromValueBoxed",
                        "(Ljava/lang/Object;)" + selfDesc);
        boxed.getstatic(name, "$VALUES", "[" + selfDesc);
        boxed.astore(1);
        boxed.iconst_0();
        boxed.istore(2);
        JvmLabel loop = new JvmLabel();
        JvmLabel done = new JvmLabel();
        boxed.labelBinding(loop);
        boxed.iload(2);
        boxed.aload(1);
        boxed.arraylength();
        boxed.if_icmpge(done);
        boxed.aload(1);
        boxed.iload(2);
        boxed.aaload();
        boxed.astore(3);
        boxed.aload(3);
        emitReadValue(boxed, name, valDesc, info.perEvalValues());
        if (valKind.isPrimitive()) {
            boxPrimitive(boxed, valKind);
        }
        boxed.aload(0);
        boxed.invokestatic(
                RUNTIME + "Operators",
                "structuralEqual",
                "(Ljava/lang/Object;Ljava/lang/Object;)Z");
        JvmLabel next = new JvmLabel();
        boxed.ifeq(next);
        boxed.aload(3);
        boxed.areturn();
        boxed.labelBinding(next);
        boxed.iinc(2, 1);
        boxed.goto_(loop);
        boxed.labelBinding(done);
        boxed.aconst_null();
        boxed.areturn();

        // 2. Typed m$fromValue(<valDesc>) -> E.
        JvmCodeWriter mv =
                writer.beginMethod(
                        ACC_PUBLIC | ACC_STATIC, "m$fromValue", "(" + valDesc + ")" + selfDesc);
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
            JvmLabel[] labels = new JvmLabel[map.size()];
            String[] names = new String[map.size()];
            int i = 0;
            for (Map.Entry<Integer, String> e : map.entrySet()) {
                keys[i] = e.getKey();
                labels[i] = new JvmLabel();
                names[i] = e.getValue();
                i++;
            }
            JvmLabel notFound = new JvmLabel();
            mv.iload(0);
            MatchEmitter.emitIntSwitch(mv, keys, labels, notFound);
            for (int k = 0; k < keys.length; k++) {
                mv.labelBinding(labels[k]);
                mv.getstatic(name, names[k], selfDesc);
                mv.areturn();
            }
            mv.labelBinding(notFound);
            mv.aconst_null();
            mv.areturn();
        } else if (allConst && valKind == PrimitiveKind.LONG) {
            for (HirEnumInfo.HirEnumConstant c : consts) {
                JvmLabel nextC = new JvmLabel();
                mv.lload(0);
                mv.ldc(((Number) c.constScalarValue()).longValue());
                mv.insn(Opcode.LCMP);
                mv.ifne(nextC);
                mv.getstatic(name, c.name(), selfDesc);
                mv.areturn();
                mv.labelBinding(nextC);
            }
            mv.aconst_null();
            mv.areturn();
        } else if (allConst && valKind == PrimitiveKind.BOOL) {
            for (HirEnumInfo.HirEnumConstant c : consts) {
                JvmLabel nextC = new JvmLabel();
                mv.iload(0);
                ConstantPool.pushInt(mv, ((Boolean) c.constScalarValue()) ? 1 : 0);
                mv.if_icmpne(nextC);
                mv.getstatic(name, c.name(), selfDesc);
                mv.areturn();
                mv.labelBinding(nextC);
            }
            mv.aconst_null();
            mv.areturn();
        } else if (allConst && valKind == PrimitiveKind.NONE && allConstStrings(consts)) {
            TreeMap<Integer, List<Map.Entry<String, String>>> buckets = new TreeMap<>();
            String nullConstName = null;
            for (HirEnumInfo.HirEnumConstant c : consts) {
                if (c.hasConstNull()) {
                    nullConstName = c.name();
                } else {
                    String s = (String) c.constScalarValue();
                    buckets.computeIfAbsent(s.hashCode(), h -> new ArrayList<>())
                            .add(Map.entry(s, c.name()));
                }
            }
            emitStringLookupSwitch(
                    mv,
                    name,
                    selfDesc,
                    buckets,
                    nullConstName,
                    !"Ljava/lang/String;".equals(valDesc));
        } else {
            loadKindOn(mv, valKind, 0);
            if (valKind.isPrimitive()) {
                boxPrimitive(mv, valKind);
            }
            mv.invokestatic(name, "m$fromValueBoxed", "(Ljava/lang/Object;)" + selfDesc);
            mv.areturn();
        }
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
        JvmCodeWriter mv = emitter.ctx.mv;
        PrimitiveKind valKind = info.valueKind();
        String valDesc = jvmDescriptor(valKind);
        String selfDesc = "L" + enumJvm + ";";
        List<HirEnumInfo.HirEnumConstant> consts = info.constants();
        for (HirEnumInfo.HirEnumConstant c : consts) {
            if (c.initExpr() != null) {
                mv.getstatic(enumJvm, c.name(), selfDesc);
                emitter.emitAs(c.initExpr(), valKind);
                mv.putfield(enumJvm, "f$value", valDesc);
            }
        }
        if (info.needsRuntimeDuplicateCheck()) {
            ConstantPool.pushInt(mv, consts.size());
            mv.anewarray("java/lang/Object");
            for (int i = 0; i < consts.size(); i++) {
                mv.dup();
                ConstantPool.pushInt(mv, i);
                mv.getstatic(enumJvm, consts.get(i).name(), selfDesc);
                mv.getfield(enumJvm, "f$value", valDesc);
                if (valKind.isPrimitive()) {
                    boxOn(mv, valKind);
                }
                mv.aastore();
            }
            emitter.ctx.line(expr.meta().line());
            mv.invokestatic(ENUM_RUNTIME, "checkUniqueValues", "([Ljava/lang/Object;)V");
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
        JvmCodeWriter mv = ctx.mv;
        String enumJvm = gen.name;
        HirEnumInfo info = cls.enumInfo();
        String bcDesc = "L" + BABBLE_CLASS + ";";

        // 1. This evaluation's BabbleClass, registered in its runtime before anything can call
        // the enum's methods or read its per-evaluation values.
        emitter.constantPool.emitClassShape(mv, cls.shape());
        emitter.loadCurrentNamespace();
        mv.getstatic(ARGUMENTS, "NONE", "[Ljava/lang/Object;");
        mv.getstatic(ENUM_RUNTIME, "CANNOT_INSTANTIATE", "L" + CLASS_BODY + ";");
        emitter.emitTypeRefs(cls.implementedTypes());
        mv.aconst_null();
        mv.invokestatic(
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
                        + bcDesc);
        mv.dup();
        mv.putstatic(enumJvm, "$babble$class$static", bcDesc);
        emitter.registerCompiledClassInRuntime(gen);

        // 2. The first evaluation binds the shared constants (and their invariant values); every
        // later one only registers the static members on its own BabbleClass.
        JvmLabel notFirst = new JvmLabel();
        JvmLabel statics = new JvmLabel();
        mv.getstatic(enumJvm, "$babble$enum$ready", bcDesc);
        mv.ifnonnull(notFirst);
        mv.dup();
        mv.invokestatic(enumJvm, "$bindRuntime", "(" + bcDesc + ")V");
        if (!info.perEvalValues()) {
            emitSharedValueInits(emitter, expr, info, enumJvm);
        }
        mv.goto_(statics);
        mv.labelBinding(notFirst);
        mv.dup();
        mv.invokestatic(enumJvm, "$registerStatics", "(" + bcDesc + ")V");
        mv.labelBinding(statics);

        // 3. Per-evaluation backing values, bound before they are computed so an initializer can
        // read an earlier constant's value.
        if (info.perEvalValues()) {
            emitPerEvalValueInits(emitter, expr, info, enumJvm);
        }

        // 4. The static block, then mark the shared constants bound.
        emitter.emitStaticBlock(cls.staticBlock());
        mv.dup();
        mv.putstatic(enumJvm, "$babble$enum$ready", bcDesc);
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private static void emitPerEvalValueInits(
            HirEmitter emitter, HirExpr.ClassExpr expr, HirEnumInfo info, String enumJvm) {
        MethodEmitContext ctx = emitter.ctx;
        JvmCodeWriter mv = ctx.mv;
        PrimitiveKind valKind = info.valueKind();
        String valDesc = jvmDescriptor(valKind);
        String selfDesc = "L" + enumJvm + ";";
        List<HirEnumInfo.HirEnumConstant> consts = info.constants();
        int values = ctx.newLocal();
        ConstantPool.pushInt(mv, consts.size());
        mv.anewarray("java/lang/Object");
        mv.astore(values);
        mv.dup();
        mv.aload(values);
        mv.invokevirtual(BABBLE_CLASS, "bindPerEvalEnumValues", "([Ljava/lang/Object;)V");
        for (int i = 0; i < consts.size(); i++) {
            HirEnumInfo.HirEnumConstant c = consts.get(i);
            mv.aload(values);
            ConstantPool.pushInt(mv, i);
            if (c.initExpr() != null) {
                emitter.emitAs(c.initExpr(), valKind);
            } else {
                mv.getstatic(enumJvm, c.name(), selfDesc);
                mv.getfield(enumJvm, "f$value", valDesc);
            }
            if (valKind.isPrimitive()) {
                boxOn(mv, valKind);
            }
            mv.aastore();
        }
        if (info.needsRuntimeDuplicateCheck()) {
            ctx.line(expr.meta().line());
            mv.aload(values);
            mv.invokestatic(ENUM_RUNTIME, "checkUniqueValues", "([Ljava/lang/Object;)V");
        }
    }

    /**
     * Reads the backing value of the enum constant on the stack: its {@code f$value} field, or for
     * a per-evaluation-values enum, the current evaluation's value through {@code $value()}.
     */
    static void emitReadValue(JvmCodeWriter mv, String name, String valDesc, boolean perEval) {
        if (perEval) {
            mv.invokevirtual(name, "$value", "()" + valDesc);
        } else {
            mv.getfield(name, "f$value", valDesc);
        }
    }

    /**
     * {@code $value()}: this constant's backing value, so code outside the declaring module reads
     * it without knowing whether the values are per evaluation. A per-evaluation-values enum takes
     * it from the current evaluation's {@code BabbleClass} (falling back to the latest one outside
     * any evaluation, then to {@code f$value} before any evaluation computed them) (BIP065-D5).
     */
    private static void emitValueAccessor(
            JvmClassBuilder writer,
            String name,
            HirEnumInfo info,
            PrimitiveKind valKind,
            String valDesc) {
        JvmCodeWriter m =
                writer.beginMethod(
                        ACC_PUBLIC | ACC_FINAL | ACC_SYNTHETIC, "$value", "()" + valDesc);
        if (info.perEvalValues()) {
            JvmLabel fallback = new JvmLabel();
            m.ldc(JvmClassHierarchy.classDescOf(name));
            m.getstatic(name, "$babble$class$static", "L" + BABBLE_CLASS + ";");
            m.invokestatic(
                    ENUM_RUNTIME,
                    "perEvalValues",
                    "(Ljava/lang/Class;L" + BABBLE_CLASS + ";)[Ljava/lang/Object;");
            m.dup();
            m.ifnull(fallback);
            m.aload(0);
            m.invokevirtual(JAVA_ENUM, "ordinal", "()I");
            m.aaload();
            if (valKind.isPrimitive()) {
                unboxOn(m, valKind);
            } else {
                String internal = JvmNominalTypes.internalNameOfDescriptor(valDesc);
                if (internal != null) {
                    m.checkcast(internal);
                }
            }
            m.insn(returnInsn(valKind));
            m.labelBinding(fallback);
            m.pop();
        }
        m.aload(0);
        m.getfield(name, "f$value", valDesc);
        m.insn(returnInsn(valKind));
    }

    private static void emitBindRuntime(
            JvmClassBuilder writer,
            String name,
            String selfDesc,
            HirEnumInfo info,
            boolean hasValue,
            boolean hasRtField) {
        JvmCodeWriter m =
                writer.beginMethod(
                        ACC_PUBLIC | ACC_STATIC | ACC_SYNTHETIC,
                        "$bindRuntime",
                        "(L" + BABBLE_CLASS + ";)V");
        if (hasRtField) {
            int arrSlot = 1;
            int idxSlot = 2;
            int rtSlot = 3;
            m.invokestatic(SCRIPT_RUNTIME, "current", "()L" + SCRIPT_RUNTIME + ";");
            m.astore(rtSlot);
            // Attach $babble$rt when implementing Java interfaces.
            m.getstatic(name, "$VALUES", "[" + selfDesc);
            m.astore(arrSlot);
            m.iconst_0();
            m.istore(idxSlot);
            JvmLabel loop = new JvmLabel();
            JvmLabel done = new JvmLabel();
            m.labelBinding(loop);
            m.iload(idxSlot);
            m.aload(arrSlot);
            m.arraylength();
            m.if_icmpge(done);
            m.aload(arrSlot);
            m.iload(idxSlot);
            m.aaload();
            m.aload(rtSlot);
            m.putfield(name, "$babble$rt", "L" + SCRIPT_RUNTIME + ";");
            m.iinc(idxSlot, 1);
            m.goto_(loop);
            m.labelBinding(done);
        }

        m.aload(0);
        m.invokestatic(name, "$registerStatics", "(L" + BABBLE_CLASS + ";)V");
        m.return_();

        // Register static members on a BabbleClass: once per BabbleClass, so once per evaluation
        // for a per-evaluation enum (BIP065-D5).
        m =
                writer.beginMethod(
                        ACC_PUBLIC | ACC_STATIC | ACC_SYNTHETIC,
                        "$registerStatics",
                        "(L" + BABBLE_CLASS + ";)V");
        List<HirEnumInfo.HirEnumConstant> consts = info.constants();
        List<Map.Entry<String, Integer>> aliases = new ArrayList<>(info.aliases().entrySet());
        m.aload(0);
        m.getstatic(name, "$VALUES_LIST", "Ljava/util/List;");
        ConstantPool.pushInt(m, consts.size());
        m.anewarray("java/lang/String");
        for (int i = 0; i < consts.size(); i++) {
            m.dup();
            ConstantPool.pushInt(m, i);
            ConstantPool.pushString(m, consts.get(i).name());
            m.aastore();
        }
        ConstantPool.pushInt(m, aliases.size());
        m.anewarray("java/lang/String");
        for (int i = 0; i < aliases.size(); i++) {
            m.dup();
            ConstantPool.pushInt(m, i);
            ConstantPool.pushString(m, aliases.get(i).getKey());
            m.aastore();
        }
        ConstantPool.pushInt(m, aliases.size());
        m.newarray(TypeKind.INT);
        for (int i = 0; i < aliases.size(); i++) {
            m.dup();
            ConstantPool.pushInt(m, i);
            ConstantPool.pushInt(m, aliases.get(i).getValue());
            m.insn(Opcode.IASTORE);
        }
        m.ldc(staticHandle(name, "m$valueOf", "(Ljava/lang/String;)" + selfDesc));
        if (hasValue) {
            m.ldc(staticHandle(name, "m$fromValueBoxed", "(Ljava/lang/Object;)" + selfDesc));
        } else {
            m.aconst_null();
        }
        m.invokestatic(
                ENUM_RUNTIME,
                "registerEnumStatics",
                "(L"
                        + BABBLE_CLASS
                        + ";Ljava/util/List;[Ljava/lang/String;[Ljava/lang/String;[I"
                        + "Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodHandle;)V");
        m.return_();
    }

    private static void emitBabbleFieldHooks(
            ClassGen gen,
            JvmClassBuilder writer,
            String name,
            ClassShape shape,
            boolean hasValue,
            PrimitiveKind valKind,
            String valDesc) {
        JvmCodeWriter gf =
                writer.beginMethod(
                        ACC_PUBLIC | ACC_SYNTHETIC, "$babble$field", "(I)Ljava/lang/Object;");
        JvmLabel fallback = new JvmLabel();
        int count = shape.memberCount();
        if (count > 0) {
            JvmLabel[] cases = new JvmLabel[count];
            for (int i = 0; i < count; i++) {
                cases[i] = new JvmLabel();
            }
            gf.iload(1);
            gf.tableswitch(0, count - 1, fallback, cases);
            for (int i = 0; i < count; i++) {
                gf.labelBinding(cases[i]);
                String mName = shape.member(i);
                if ("name".equals(mName)) {
                    gf.aload(0);
                    gf.invokevirtual(JAVA_ENUM, "name", "()Ljava/lang/String;");
                    gf.areturn();
                } else if ("ordinal".equals(mName)) {
                    gf.aload(0);
                    gf.invokevirtual(JAVA_ENUM, "ordinal", "()I");
                    gf.invokestatic("java/lang/Integer", "valueOf", "(I)Ljava/lang/Integer;");
                    gf.areturn();
                } else if (hasValue && "value".equals(mName)) {
                    gf.aload(0);
                    emitReadValue(gf, name, valDesc, gen.cls.enumInfo().perEvalValues());
                    if (valKind.isPrimitive()) {
                        boxPrimitive(gf, valKind);
                    }
                    gf.areturn();
                } else if (gen.isStaticMethodMember(i)) {
                    gen.loadStaticMethodMember(gf, i);
                    gf.areturn();
                } else {
                    gf.aconst_null();
                    gf.areturn();
                }
            }
        }
        gf.labelBinding(fallback);
        gf.aconst_null();
        gf.areturn();
    }

    private static void boxPrimitive(JvmCodeWriter mv, PrimitiveKind kind) {
        switch (kind) {
            case BOOL -> mv.invokestatic("java/lang/Boolean", "valueOf", "(Z)Ljava/lang/Boolean;");
            case BYTE -> mv.invokestatic("java/lang/Byte", "valueOf", "(B)Ljava/lang/Byte;");
            case SHORT -> mv.invokestatic("java/lang/Short", "valueOf", "(S)Ljava/lang/Short;");
            case INT -> mv.invokestatic("java/lang/Integer", "valueOf", "(I)Ljava/lang/Integer;");
            case LONG -> mv.invokestatic("java/lang/Long", "valueOf", "(J)Ljava/lang/Long;");
            case CHAR ->
                    mv.invokestatic("java/lang/Character", "valueOf", "(C)Ljava/lang/Character;");
            case FLOAT16 -> mv.invokestatic(FLOAT16, "fromBits", "(S)L" + FLOAT16 + ";");
            case BFLOAT16 -> mv.invokestatic(BFLOAT16, "fromBits", "(S)L" + BFLOAT16 + ";");
            case FLOAT -> mv.invokestatic("java/lang/Float", "valueOf", "(F)Ljava/lang/Float;");
            case DOUBLE -> mv.invokestatic("java/lang/Double", "valueOf", "(D)Ljava/lang/Double;");
            case NONE -> {}
        }
    }
}
