package org.babblelang.backend.jvm;

import static org.objectweb.asm.Opcodes.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.common.CallSite;
import org.babblelang.common.ClassShape;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.runtime.jvm.CallableHandles;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Type;

/**
 * Manages constant materialization for a generated script class and its compiled member classes:
 * data constants ({@code CallSite}, {@code OpSite}, {@code ClassShape}, {@code Types.Type}, arrays,
 * enum switch maps) are emitted lazily via {@code CONSTANT_Dynamic} ({@code condy}) with automatic
 * {@code <clinit>} fallback for oversized strings, while {@code CompiledMethod} and {@code
 * OverloadSet} holders use chunked {@code <clinit>} helpers (BIP014-I0, BIP001).
 */
final class ConstantPool {
    private static final String STRING = "java/lang/String";
    private static final String RUNTIME = "org/babblelang/runtime/jvm/";
    private static final String COMMON = "org/babblelang/common/";
    private static final String BABBLE_CONSTANTS = RUNTIME + "BabbleConstants";
    private static final String SITE_CONSTANTS = RUNTIME + "SiteConstants";
    private static final String CALL_SITE = COMMON + "CallSite";
    private static final String OP_SITE = COMMON + "OpSite";
    private static final String CLASS_SHAPE = COMMON + "ClassShape";
    private static final String TYPES = RUNTIME + "Types";
    private static final String TYPES_TYPE = RUNTIME + "Types$Type";
    private static final String MATCH_SUPPORT = RUNTIME + "MatchSupport";
    private static final String CALLABLE_META = RUNTIME + "CallableHandles$Meta";
    private static final String COMPILED_METHOD = RUNTIME + "CompiledMethod";
    private static final String OVERLOAD_SET = RUNTIME + "OverloadSet";
    private static final String CLASS_BODY = RUNTIME + "ClassBody";
    private static final String INSTANCE_FACTORY = RUNTIME + "InstanceFactory";

    private static final Handle STRING_ARRAY_BSM =
            new Handle(
                    H_INVOKESTATIC,
                    BABBLE_CONSTANTS,
                    "stringArray",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;)[Ljava/lang/String;",
                    false);
    private static final Handle BOOLEAN_ARRAY_BSM =
            new Handle(
                    H_INVOKESTATIC,
                    BABBLE_CONSTANTS,
                    "booleanArray",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;)[Z",
                    false);
    private static final Handle CLASS_ARRAY_BSM =
            new Handle(
                    H_INVOKESTATIC,
                    BABBLE_CONSTANTS,
                    "classArray",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;[Ljava/lang/Class;)[Ljava/lang/Class;",
                    false);
    private static final Handle CALL_SITE_BSM =
            new Handle(
                    H_INVOKESTATIC,
                    SITE_CONSTANTS,
                    "callSite",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;ILjava/lang/String;Ljava/lang/String;)L"
                            + CALL_SITE
                            + ";",
                    false);
    private static final Handle OP_SITE_BSM =
            new Handle(
                    H_INVOKESTATIC,
                    SITE_CONSTANTS,
                    "opSite",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)L"
                            + OP_SITE
                            + ";",
                    false);
    private static final Handle CLASS_SHAPE_BSM =
            new Handle(
                    H_INVOKESTATIC,
                    SITE_CONSTANTS,
                    "classShape",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;)L"
                            + CLASS_SHAPE
                            + ";",
                    false);
    private static final Handle TYPE_BSM =
            new Handle(
                    H_INVOKESTATIC,
                    TYPES,
                    "constant",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;)L"
                            + TYPES_TYPE
                            + ";",
                    false);
    private static final Handle ENUM_SWITCH_MAP_BSM =
            new Handle(
                    H_INVOKESTATIC,
                    MATCH_SUPPORT,
                    "constantEnumSwitchMap",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/Class;Ljava/lang/String;)[I",
                    false);
    private static final Handle FUNCTION_META_BSM =
            new Handle(
                    H_INVOKESTATIC,
                    SITE_CONSTANTS,
                    "functionMeta",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/invoke/MethodHandle;IIIILjava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)L"
                            + CALLABLE_META
                            + ";",
                    false);
    private static final Handle COMPILED_METHOD_BSM =
            new Handle(
                    H_INVOKESTATIC,
                    SITE_CONSTANTS,
                    "compiledMethod",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/invoke/MethodHandle;IIIILjava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)L"
                            + COMPILED_METHOD
                            + ";",
                    false);
    private static final Handle INTERFACE_DEFAULT_METHOD_BSM =
            new Handle(
                    H_INVOKESTATIC,
                    SITE_CONSTANTS,
                    "interfaceDefaultMethod",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/invoke/MethodHandle;Ljava/lang/Class;IIIILjava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)L"
                            + COMPILED_METHOD
                            + ";",
                    false);
    private static final Handle OVERLOAD_SET_BSM =
            new Handle(
                    H_INVOKESTATIC,
                    SITE_CONSTANTS,
                    "overloadSet",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;[Ljava/lang/Object;)L"
                            + OVERLOAD_SET
                            + ";",
                    false);
    private static final Handle CONSTRUCTOR_BODY_BSM =
            new Handle(
                    H_INVOKESTATIC,
                    SITE_CONSTANTS,
                    "constructorBody",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/invoke/MethodHandle;IIIILjava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)L"
                            + CLASS_BODY
                            + ";",
                    false);
    private static final Handle CLASS_BODY_BSM =
            new Handle(
                    H_INVOKESTATIC,
                    SITE_CONSTANTS,
                    "classBody",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/invoke/MethodHandle;)L"
                            + CLASS_BODY
                            + ";",
                    false);
    private static final Handle INSTANCE_FACTORY_BSM =
            new Handle(
                    H_INVOKESTATIC,
                    SITE_CONSTANTS,
                    "instanceFactory",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/invoke/MethodHandle;)L"
                            + INSTANCE_FACTORY
                            + ";",
                    false);

    // Constant pool strings are limited to 65535 bytes of modified UTF-8, at most three
    // per character; longer strings are rebuilt from pieces.
    static final int MAX_STRING_CONSTANT = 20000;
    // Estimated bytecode size of the constants built by one <clinit> helper.
    private static final int MAX_CONSTANT_BYTES_PER_HELPER = 30000;

    private record Entry(
            String field, String descriptor, int estimatedSize, Consumer<MethodVisitor> builder) {}

    private final String className;
    private final String sourceName;
    private final List<Entry> entries = new ArrayList<>();
    private final Map<List<String>, String> stringArrays = new HashMap<>();

    ConstantPool(String className, String sourceName) {
        this.className = className;
        this.sourceName = sourceName;
    }

    boolean isEmpty() {
        return entries.isEmpty();
    }

    String add(
            String prefix, String descriptor, int estimatedSize, Consumer<MethodVisitor> builder) {
        String field = prefix + entries.size();
        entries.add(new Entry(field, descriptor, estimatedSize, builder));
        return field;
    }

    /** Encodes a {@code String[]} losslessly for {@code BabbleConstants.unpackStrings}. */
    static String packStrings(String[] values) {
        if (values == null || values.length == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String v : values) {
            if (v == null) {
                sb.append('n');
            } else {
                sb.append(v.length()).append(':').append(v);
            }
        }
        return sb.toString();
    }

    void emitStringArray(MethodVisitor mv, String[] values) {
        if (values == null || values.length == 0) {
            mv.visitFieldInsn(GETSTATIC, BABBLE_CONSTANTS, "EMPTY_STRINGS", "[Ljava/lang/String;");
            return;
        }
        String packed = packStrings(values);
        if (packed.length() <= MAX_STRING_CONSTANT) {
            mv.visitLdcInsn(
                    new ConstantDynamic("_", "[Ljava/lang/String;", STRING_ARRAY_BSM, packed));
            return;
        }
        String field = stringArrayField(values);
        mv.visitFieldInsn(GETSTATIC, className, field, "[Ljava/lang/String;");
    }

    void emitBooleanArray(MethodVisitor mv, boolean[] values) {
        if (values == null || values.length == 0) {
            mv.visitFieldInsn(GETSTATIC, BABBLE_CONSTANTS, "EMPTY_BOOLEANS", "[Z");
            return;
        }
        StringBuilder bits = new StringBuilder(values.length);
        for (boolean b : values) {
            bits.append(b ? '1' : '0');
        }
        mv.visitLdcInsn(new ConstantDynamic("_", "[Z", BOOLEAN_ARRAY_BSM, bits.toString()));
    }

    void emitClassArray(MethodVisitor mv, Class<?>[] classes) {
        if (classes == null || classes.length == 0) {
            mv.visitFieldInsn(GETSTATIC, BABBLE_CONSTANTS, "EMPTY_CLASSES", "[Ljava/lang/Class;");
            return;
        }
        Object[] bsmArgs = new Object[classes.length];
        for (int i = 0; i < classes.length; i++) {
            bsmArgs[i] = Type.getType(classes[i]);
        }
        mv.visitLdcInsn(new ConstantDynamic("_", "[Ljava/lang/Class;", CLASS_ARRAY_BSM, bsmArgs));
    }

    void emitOpSite(MethodVisitor mv, String left, String right) {
        if (left.length() <= MAX_STRING_CONSTANT && right.length() <= MAX_STRING_CONSTANT) {
            mv.visitLdcInsn(
                    new ConstantDynamic("_", "L" + OP_SITE + ";", OP_SITE_BSM, left, right));
            return;
        }
        String field =
                add(
                        "OP",
                        "L" + OP_SITE + ";",
                        16,
                        m -> {
                            m.visitTypeInsn(NEW, OP_SITE);
                            m.visitInsn(DUP);
                            pushString(m, left);
                            pushString(m, right);
                            m.visitMethodInsn(
                                    INVOKESPECIAL,
                                    OP_SITE,
                                    "<init>",
                                    "(Ljava/lang/String;Ljava/lang/String;)V",
                                    false);
                        });
        mv.visitFieldInsn(GETSTATIC, className, field, "L" + OP_SITE + ";");
    }

    void emitCallSite(MethodVisitor mv, CallSite site, boolean keepArgTexts) {
        String src = site.sourceName() != null ? site.sourceName() : "";
        String callee = site.calleeText() != null ? site.calleeText() : "";
        String packedArgs = keepArgTexts ? packStrings(site.argTexts()) : "";
        if (src.length() <= MAX_STRING_CONSTANT
                && callee.length() <= MAX_STRING_CONSTANT
                && packedArgs.length() <= MAX_STRING_CONSTANT) {
            mv.visitLdcInsn(
                    new ConstantDynamic(
                            "_",
                            "L" + CALL_SITE + ";",
                            CALL_SITE_BSM,
                            src,
                            site.line(),
                            callee,
                            packedArgs));
            return;
        }
        String[] argTexts = keepArgTexts ? site.argTexts() : new String[0];
        String field =
                add(
                        "CS",
                        "L" + CALL_SITE + ";",
                        24 + estimateSize(argTexts),
                        m -> {
                            m.visitTypeInsn(NEW, CALL_SITE);
                            m.visitInsn(DUP);
                            pushString(m, src);
                            pushInt(m, site.line());
                            pushString(m, callee);
                            pushStringArray(m, argTexts);
                            m.visitMethodInsn(
                                    INVOKESPECIAL,
                                    CALL_SITE,
                                    "<init>",
                                    "(Ljava/lang/String;ILjava/lang/String;[Ljava/lang/String;)V",
                                    false);
                        });
        mv.visitFieldInsn(GETSTATIC, className, field, "L" + CALL_SITE + ";");
    }

    void emitSyntheticCallSite(MethodVisitor mv, String calleeText, int arity) {
        String packed = arity <= 0 ? "" : "0:".repeat(arity);
        String src = sourceName != null ? sourceName : "";
        String callee = calleeText != null ? calleeText : "";
        mv.visitLdcInsn(
                new ConstantDynamic(
                        "_", "L" + CALL_SITE + ";", CALL_SITE_BSM, src, 0, callee, packed));
    }

    void emitJavaCallSite(MethodVisitor mv, String calleeText, int arity) {
        String[] argTexts = new String[arity];
        for (int i = 0; i < arity; i++) {
            argTexts[i] = "<argument " + i + ">";
        }
        mv.visitLdcInsn(
                new ConstantDynamic(
                        "_",
                        "L" + CALL_SITE + ";",
                        CALL_SITE_BSM,
                        "<java>",
                        -1,
                        calleeText != null ? calleeText : "",
                        packStrings(argTexts)));
    }

    void emitClassShape(MethodVisitor mv, ClassShape shape) {
        String encoded = shape.encode();
        if (encoded.length() <= MAX_STRING_CONSTANT) {
            mv.visitLdcInsn(
                    new ConstantDynamic("_", "L" + CLASS_SHAPE + ";", CLASS_SHAPE_BSM, encoded));
            return;
        }
        String field =
                add(
                        "SHAPE",
                        "L" + CLASS_SHAPE + ";",
                        16 + encoded.length() / MAX_STRING_CONSTANT * 6,
                        m -> {
                            pushString(m, encoded);
                            m.visitMethodInsn(
                                    INVOKESTATIC,
                                    CLASS_SHAPE,
                                    "decode",
                                    "(Ljava/lang/String;)L" + CLASS_SHAPE + ";",
                                    false);
                        });
        mv.visitFieldInsn(GETSTATIC, className, field, "L" + CLASS_SHAPE + ";");
    }

    void emitType(MethodVisitor mv, String descriptor) {
        mv.visitLdcInsn(new ConstantDynamic("_", "L" + TYPES_TYPE + ";", TYPE_BSM, descriptor));
    }

    void emitEnumSwitchMap(MethodVisitor mv, Class<?> enumClass, String[] constantNames) {
        mv.visitLdcInsn(
                new ConstantDynamic(
                        "_",
                        "[I",
                        ENUM_SWITCH_MAP_BSM,
                        Type.getType(enumClass),
                        packStrings(constantNames)));
    }

    static String packBooleans(boolean[] values) {
        if (values == null || values.length == 0) {
            return "";
        }
        StringBuilder bits = new StringBuilder(values.length);
        for (boolean b : values) {
            bits.append(b ? '1' : '0');
        }
        return bits.toString();
    }

    static String packWidenRanks(List<HirParam> params) {
        boolean any = false;
        for (HirParam p : params) {
            if (p.wideningRank() >= 0) {
                any = true;
                break;
            }
        }
        if (!any) {
            return "";
        }
        StringBuilder sb = new StringBuilder(params.size());
        for (HirParam p : params) {
            int r = Math.max(-1, p.wideningRank());
            sb.append((char) ('1' + r));
        }
        return sb.toString();
    }

    static String packWidenRanks(HirFunction fn) {
        return packWidenRanks(fn.params());
    }

    ConstantDynamic functionMetaCondy(
            HirFunction fn,
            String ownerClass,
            boolean ownerIsInterface,
            String targetDesc,
            boolean captureFreeStatic) {
        int flags = 0;
        if (fn.hasSpec()) {
            flags |= CallableHandles.FLAG_HAS_SPEC;
        }
        if (fn.packRestIndex() >= 0) {
            flags |= CallableHandles.FLAG_PACK_REST;
        }
        if (captureFreeStatic) {
            flags |= CallableHandles.FLAG_CAPTURE_FREE_STATIC;
        }
        Handle targetHandle =
                new Handle(
                        H_INVOKESTATIC,
                        ownerClass,
                        fn.jvmMethodName(),
                        targetDesc,
                        ownerIsInterface);
        String[] paramChecks = HirEmitter.paramChecks(fn);
        return new ConstantDynamic(
                "_",
                "L" + CALLABLE_META + ";",
                FUNCTION_META_BSM,
                targetHandle,
                flags,
                fn.requiredParams(),
                fn.keywordOnlyStart(),
                fn.effectiveRestIndex(),
                fn.name() != null ? fn.name() : "",
                packStrings(fn.paramNames()),
                packBooleans(fn.optionalFlags()),
                packWidenRanks(fn),
                paramChecks != null ? packStrings(paramChecks) : "");
    }

    void emitFunctionMeta(
            MethodVisitor mv,
            HirFunction fn,
            String ownerClass,
            boolean ownerIsInterface,
            String targetDesc,
            boolean captureFreeStatic) {
        mv.visitLdcInsn(
                functionMetaCondy(fn, ownerClass, ownerIsInterface, targetDesc, captureFreeStatic));
    }

    void emitInterfaceDefaultMethod(
            MethodVisitor mv,
            HirFunction fn,
            String ifaceJvmName,
            String jvmMethodName,
            String targetDesc) {
        int flags = CallableHandles.FLAG_HAS_SPEC;
        if (fn.packRestIndex() >= 0) {
            flags |= CallableHandles.FLAG_PACK_REST;
        }
        Handle targetHandle =
                new Handle(H_INVOKEINTERFACE, ifaceJvmName, jvmMethodName, targetDesc, true);
        String[] paramChecks = HirEmitter.paramChecks(fn);
        mv.visitLdcInsn(
                new ConstantDynamic(
                        "_",
                        "L" + COMPILED_METHOD + ";",
                        INTERFACE_DEFAULT_METHOD_BSM,
                        targetHandle,
                        Type.getObjectType(ifaceJvmName),
                        flags,
                        fn.requiredParams(),
                        fn.keywordOnlyStart(),
                        fn.effectiveRestIndex(),
                        fn.memberName() != null ? fn.memberName() : "",
                        packStrings(fn.paramNames()),
                        packBooleans(fn.optionalFlags()),
                        packWidenRanks(fn),
                        paramChecks != null ? packStrings(paramChecks) : ""));
    }

    ConstantDynamic compiledMethodCondy(HirFunction fn, String ownerClass, String targetDesc) {
        int flags = 0;
        if (fn.hasSpec()) {
            flags |= CallableHandles.FLAG_HAS_SPEC;
        }
        if (fn.packRestIndex() >= 0) {
            flags |= CallableHandles.FLAG_PACK_REST;
        }
        Handle targetHandle =
                new Handle(H_INVOKEVIRTUAL, ownerClass, fn.jvmMethodName(), targetDesc, false);
        String[] paramChecks = HirEmitter.paramChecks(fn);
        return new ConstantDynamic(
                "_",
                "L" + COMPILED_METHOD + ";",
                COMPILED_METHOD_BSM,
                targetHandle,
                flags,
                fn.requiredParams(),
                fn.keywordOnlyStart(),
                fn.effectiveRestIndex(),
                fn.memberName() != null ? fn.memberName() : "",
                packStrings(fn.paramNames()),
                packBooleans(fn.optionalFlags()),
                packWidenRanks(fn),
                paramChecks != null ? packStrings(paramChecks) : "");
    }

    void emitCompiledMethod(
            MethodVisitor mv, HirFunction fn, String ownerClass, String targetDesc) {
        mv.visitLdcInsn(compiledMethodCondy(fn, ownerClass, targetDesc));
    }

    void emitMethodOverloadSet(
            MethodVisitor mv,
            List<LoweringTargets.OverloadAltMetaInfo> metas,
            ConstantDynamic[] methodCondies) {
        int n = metas.size();
        String[] sigKeys = new String[n];
        String[] displays = new String[n];
        String[] arities = new String[n * 3];
        String[] packedPerAlt = new String[n];
        for (int i = 0; i < n; i++) {
            LoweringTargets.OverloadAltMetaInfo meta = metas.get(i);
            sigKeys[i] = meta.signatureKey();
            displays[i] = meta.display();
            arities[i * 3] = Integer.toString(meta.minArity());
            arities[i * 3 + 1] = Integer.toString(meta.maxArity());
            arities[i * 3 + 2] = Integer.toString(meta.restIndex());
            packedPerAlt[i] = packStrings(meta.paramDescriptors());
        }
        Object[] bsmArgs = new Object[4 + methodCondies.length];
        bsmArgs[0] = packStrings(sigKeys);
        bsmArgs[1] = packStrings(displays);
        bsmArgs[2] = packStrings(arities);
        bsmArgs[3] = packStrings(packedPerAlt);
        System.arraycopy(methodCondies, 0, bsmArgs, 4, methodCondies.length);
        mv.visitLdcInsn(
                new ConstantDynamic("_", "L" + OVERLOAD_SET + ";", OVERLOAD_SET_BSM, bsmArgs));
    }

    void emitConstructorBody(
            MethodVisitor mv,
            String classDisplayName,
            List<HirParam> params,
            int requiredParams,
            int keywordOnlyStart,
            int restIndex,
            Handle targetHandle,
            boolean singletonBabbleClass) {
        int flags = CallableHandles.FLAG_HAS_SPEC;
        if (singletonBabbleClass) {
            flags |= CallableHandles.FLAG_CAPTURE_FREE_STATIC;
        }
        String[] paramNames = new String[params.size()];
        boolean[] optFlags = new boolean[params.size()];
        String[] paramChecks = null;
        for (int i = 0; i < params.size(); i++) {
            HirParam p = params.get(i);
            paramNames[i] = p.name() != null ? p.name() : ("p" + i);
            optFlags[i] = p.defaultValue() != null;
            if (p.checkedType() != null) {
                if (paramChecks == null) {
                    paramChecks = new String[params.size()];
                }
                paramChecks[i] = p.checkedType();
            }
        }
        mv.visitLdcInsn(
                new ConstantDynamic(
                        "_",
                        "L" + CLASS_BODY + ";",
                        CONSTRUCTOR_BODY_BSM,
                        targetHandle,
                        flags,
                        requiredParams,
                        keywordOnlyStart,
                        restIndex,
                        classDisplayName != null ? classDisplayName : "",
                        packStrings(paramNames),
                        packBooleans(optFlags),
                        packWidenRanks(params),
                        paramChecks != null ? packStrings(paramChecks) : ""));
    }

    void emitClassBody(MethodVisitor mv, Handle clsMethodHandle) {
        mv.visitLdcInsn(
                new ConstantDynamic("_", "L" + CLASS_BODY + ";", CLASS_BODY_BSM, clsMethodHandle));
    }

    void emitInstanceFactory(MethodVisitor mv, Handle initHandle) {
        mv.visitLdcInsn(
                new ConstantDynamic(
                        "_", "L" + INSTANCE_FACTORY + ";", INSTANCE_FACTORY_BSM, initHandle));
    }

    private String stringArrayField(String[] values) {
        return stringArrays.computeIfAbsent(
                Arrays.asList(values),
                key ->
                        add(
                                "NAMES",
                                "[Ljava/lang/String;",
                                estimateSize(values),
                                m -> pushStringArray(m, values)));
    }

    /**
     * Declares a static field per remaining non-{@code condy} constant, set in {@code <clinit>} by
     * helper methods of a bounded size. Emits no {@code <clinit>} when {@link #entries} is empty.
     */
    void emitClinit(ClassWriter classWriter) {
        if (entries.isEmpty()) {
            return;
        }
        MethodVisitor clinit = classWriter.visitMethod(ACC_STATIC, "<clinit>", "()V", null, null);
        clinit.visitCode();
        MethodVisitor helper = null;
        int size = 0;
        int helpers = 0;
        for (Entry constant : entries) {
            classWriter
                    .visitField(
                            ACC_STATIC | ACC_SYNTHETIC,
                            constant.field(),
                            constant.descriptor(),
                            null,
                            null)
                    .visitEnd();
            if (helper != null && size + constant.estimatedSize() > MAX_CONSTANT_BYTES_PER_HELPER) {
                endHelper(helper);
                helper = null;
            }
            if (helper == null) {
                String name = "constants$" + (helpers++);
                clinit.visitMethodInsn(INVOKESTATIC, className, name, "()V", false);
                helper =
                        classWriter.visitMethod(
                                ACC_PRIVATE | ACC_STATIC | ACC_SYNTHETIC, name, "()V", null, null);
                helper.visitCode();
                size = 0;
            }
            constant.builder().accept(helper);
            helper.visitFieldInsn(PUTSTATIC, className, constant.field(), constant.descriptor());
            size += constant.estimatedSize();
        }
        if (helper != null) {
            endHelper(helper);
        }
        clinit.visitInsn(RETURN);
        clinit.visitMaxs(0, 0);
        clinit.visitEnd();
    }

    private static void endHelper(MethodVisitor helper) {
        helper.visitInsn(RETURN);
        helper.visitMaxs(0, 0);
        helper.visitEnd();
    }

    static void pushString(MethodVisitor mv, String value) {
        if (value.length() <= MAX_STRING_CONSTANT) {
            mv.visitLdcInsn(value);
            return;
        }
        mv.visitLdcInsn(value.substring(0, MAX_STRING_CONSTANT));
        for (int start = MAX_STRING_CONSTANT;
                start < value.length();
                start += MAX_STRING_CONSTANT) {
            mv.visitLdcInsn(
                    value.substring(start, Math.min(value.length(), start + MAX_STRING_CONSTANT)));
            mv.visitMethodInsn(
                    INVOKEVIRTUAL,
                    STRING,
                    "concat",
                    "(Ljava/lang/String;)Ljava/lang/String;",
                    false);
        }
    }

    static void pushStringArray(MethodVisitor mv, String[] values) {
        pushInt(mv, values.length);
        mv.visitTypeInsn(ANEWARRAY, STRING);
        for (int i = 0; i < values.length; i++) {
            if (values[i] != null) {
                mv.visitInsn(DUP);
                pushInt(mv, i);
                pushString(mv, values[i]);
                mv.visitInsn(AASTORE);
            }
        }
    }

    static void pushInt(MethodVisitor mv, int value) {
        if (value >= -1 && value <= 5) {
            mv.visitInsn(ICONST_0 + value);
        } else if (value >= Byte.MIN_VALUE && value <= Byte.MAX_VALUE) {
            mv.visitIntInsn(BIPUSH, value);
        } else if (value >= Short.MIN_VALUE && value <= Short.MAX_VALUE) {
            mv.visitIntInsn(SIPUSH, value);
        } else {
            mv.visitLdcInsn(value);
        }
    }

    static void pushLong(MethodVisitor mv, long value) {
        if (value == 0L) {
            mv.visitInsn(LCONST_0);
        } else if (value == 1L) {
            mv.visitInsn(LCONST_1);
        } else {
            mv.visitLdcInsn(value);
        }
    }

    static int estimateSize(String[] values) {
        int size = 8;
        for (String value : values) {
            size += 8 + (value == null ? 0 : 6 * (value.length() / MAX_STRING_CONSTANT));
        }
        return size;
    }
}
