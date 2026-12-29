package org.babblelang.backend.jvm;

import static java.lang.classfile.ClassFile.ACC_PRIVATE;
import static java.lang.classfile.ClassFile.ACC_STATIC;
import static java.lang.classfile.ClassFile.ACC_SYNTHETIC;
import static org.babblelang.backend.jvm.JvmPrimitives.classDesc;
import static org.babblelang.backend.jvm.JvmPrimitives.interfaceVirtualHandle;
import static org.babblelang.backend.jvm.JvmPrimitives.staticHandle;
import static org.babblelang.backend.jvm.JvmPrimitives.virtualHandle;

import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDesc;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.constant.DynamicConstantDesc;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.common.CallSite;
import org.babblelang.common.ClassShape;
import org.babblelang.ir.hir.HirFlagSetMeta;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.runtime.jvm.CallableHandles;

/**
 * Manages constant materialization for a generated script class and its compiled member classes:
 * data constants ({@code CallSite}, {@code OpSite}, {@code ClassShape}, {@code Types.Type}, arrays,
 * enum switch maps) are emitted lazily via {@code CONSTANT_Dynamic} ({@code condy}) with automatic
 * {@code <clinit>} fallback for oversized strings, while {@code CompiledMethod} and {@code
 * OverloadSet} holders use chunked {@code <clinit>} helpers (BIP014-I0, BIP001, BIP018).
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

    private static final DirectMethodHandleDesc STRING_ARRAY_BSM =
            staticHandle(
                    BABBLE_CONSTANTS,
                    "stringArray",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;)[Ljava/lang/String;");
    private static final DirectMethodHandleDesc BOOLEAN_ARRAY_BSM =
            staticHandle(
                    BABBLE_CONSTANTS,
                    "booleanArray",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;)[Z");
    private static final DirectMethodHandleDesc CLASS_ARRAY_BSM =
            staticHandle(
                    BABBLE_CONSTANTS,
                    "classArray",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;[Ljava/lang/Class;)[Ljava/lang/Class;");
    private static final DirectMethodHandleDesc CALL_SITE_BSM =
            staticHandle(
                    SITE_CONSTANTS,
                    "callSite",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;ILjava/lang/String;Ljava/lang/String;)L"
                            + CALL_SITE
                            + ";");
    private static final DirectMethodHandleDesc OP_SITE_BSM =
            staticHandle(
                    SITE_CONSTANTS,
                    "opSite",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)L"
                            + OP_SITE
                            + ";");
    private static final DirectMethodHandleDesc CLASS_SHAPE_BSM =
            staticHandle(
                    SITE_CONSTANTS,
                    "classShape",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;)L"
                            + CLASS_SHAPE
                            + ";");
    private static final DirectMethodHandleDesc TYPE_BSM =
            staticHandle(
                    TYPES,
                    "constant",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;)L"
                            + TYPES_TYPE
                            + ";");
    private static final DirectMethodHandleDesc ENUM_SWITCH_MAP_BSM =
            staticHandle(
                    MATCH_SUPPORT,
                    "constantEnumSwitchMap",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/Class;Ljava/lang/String;)[I");
    private static final DirectMethodHandleDesc FUNCTION_META_BSM =
            staticHandle(
                    SITE_CONSTANTS,
                    "functionMeta",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/invoke/MethodHandle;IIIILjava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)L"
                            + CALLABLE_META
                            + ";");
    private static final DirectMethodHandleDesc COMPILED_METHOD_BSM =
            staticHandle(
                    SITE_CONSTANTS,
                    "compiledMethod",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/invoke/MethodHandle;IIIILjava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)L"
                            + COMPILED_METHOD
                            + ";");
    private static final DirectMethodHandleDesc INTERFACE_DEFAULT_METHOD_BSM =
            staticHandle(
                    SITE_CONSTANTS,
                    "interfaceDefaultMethod",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/invoke/MethodHandle;Ljava/lang/Class;IIIILjava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)L"
                            + COMPILED_METHOD
                            + ";");
    private static final DirectMethodHandleDesc OVERLOAD_SET_BSM =
            staticHandle(
                    SITE_CONSTANTS,
                    "overloadSet",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;[Ljava/lang/Object;)L"
                            + OVERLOAD_SET
                            + ";");
    private static final DirectMethodHandleDesc CONSTRUCTOR_BODY_BSM =
            staticHandle(
                    SITE_CONSTANTS,
                    "constructorBody",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/invoke/MethodHandle;IIIILjava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)L"
                            + CLASS_BODY
                            + ";");
    private static final DirectMethodHandleDesc CLASS_BODY_BSM =
            staticHandle(
                    SITE_CONSTANTS,
                    "classBody",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/invoke/MethodHandle;)L"
                            + CLASS_BODY
                            + ";");
    private static final DirectMethodHandleDesc INSTANCE_FACTORY_BSM =
            staticHandle(
                    SITE_CONSTANTS,
                    "instanceFactory",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;Ljava/lang/invoke/MethodHandle;)L"
                            + INSTANCE_FACTORY
                            + ";");

    // Constant pool strings are limited to 65535 bytes of modified UTF-8, at most three
    // per character; longer strings are rebuilt from pieces.
    static final int MAX_STRING_CONSTANT = 20000;
    // Estimated bytecode size of the constants built by one <clinit> helper.
    private static final int MAX_CONSTANT_BYTES_PER_HELPER = 30000;

    private record Entry(
            String field, String descriptor, int estimatedSize, Consumer<JvmCodeWriter> builder) {}

    private final String className;
    private final String sourceName;
    private final List<Entry> entries = new ArrayList<>();
    private final Map<List<String>, String> stringArrays = new HashMap<>();

    /** Resolves the JVM internal name of an enum class from its type id. */
    private final UnaryOperator<String> enumJvmNames;

    ConstantPool(String className, String sourceName, UnaryOperator<String> enumJvmNames) {
        this.className = className;
        this.sourceName = sourceName;
        this.enumJvmNames = enumJvmNames;
    }

    private static DynamicConstantDesc<?> condy(
            String descriptor, DirectMethodHandleDesc bsm, ConstantDesc... args) {
        return DynamicConstantDesc.ofNamed(bsm, "_", ClassDesc.ofDescriptor(descriptor), args);
    }

    boolean isEmpty() {
        return entries.isEmpty();
    }

    String add(
            String prefix, String descriptor, int estimatedSize, Consumer<JvmCodeWriter> builder) {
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

    void emitStringArray(JvmCodeWriter mv, String[] values) {
        if (values == null || values.length == 0) {
            mv.getstatic(BABBLE_CONSTANTS, "EMPTY_STRINGS", "[Ljava/lang/String;");
            return;
        }
        String packed = packStrings(values);
        if (packed.length() <= MAX_STRING_CONSTANT) {
            mv.ldc(condy("[Ljava/lang/String;", STRING_ARRAY_BSM, packed));
            return;
        }
        String field = stringArrayField(values);
        mv.getstatic(className, field, "[Ljava/lang/String;");
    }

    void emitBooleanArray(JvmCodeWriter mv, boolean[] values) {
        if (values == null || values.length == 0) {
            mv.getstatic(BABBLE_CONSTANTS, "EMPTY_BOOLEANS", "[Z");
            return;
        }
        StringBuilder bits = new StringBuilder(values.length);
        for (boolean b : values) {
            bits.append(b ? '1' : '0');
        }
        mv.ldc(condy("[Z", BOOLEAN_ARRAY_BSM, bits.toString()));
    }

    void emitClassArray(JvmCodeWriter mv, Class<?>[] classes) {
        if (classes == null || classes.length == 0) {
            mv.getstatic(BABBLE_CONSTANTS, "EMPTY_CLASSES", "[Ljava/lang/Class;");
            return;
        }
        ConstantDesc[] bsmArgs = new ConstantDesc[classes.length];
        for (int i = 0; i < classes.length; i++) {
            bsmArgs[i] = classDesc(classes[i]);
        }
        mv.ldc(condy("[Ljava/lang/Class;", CLASS_ARRAY_BSM, bsmArgs));
    }

    void emitOpSite(JvmCodeWriter mv, String left, String right) {
        String l = left != null ? left : "";
        String r = right != null ? right : "";
        if (l.length() <= MAX_STRING_CONSTANT && r.length() <= MAX_STRING_CONSTANT) {
            mv.ldc(condy("L" + OP_SITE + ";", OP_SITE_BSM, l, r));
            return;
        }
        String field =
                add(
                        "OP",
                        "L" + OP_SITE + ";",
                        16,
                        m -> {
                            m.new_(OP_SITE);
                            m.dup();
                            pushString(m, l);
                            pushString(m, r);
                            m.invokespecial(
                                    OP_SITE, "<init>", "(Ljava/lang/String;Ljava/lang/String;)V");
                        });
        mv.getstatic(className, field, "L" + OP_SITE + ";");
    }

    void emitCallSite(JvmCodeWriter mv, CallSite site, boolean keepArgTexts) {
        String src = site.sourceName() != null ? site.sourceName() : "";
        String callee = site.calleeText() != null ? site.calleeText() : "";
        String packedArgs = keepArgTexts ? packStrings(site.argTexts()) : "";
        if (src.length() <= MAX_STRING_CONSTANT
                && callee.length() <= MAX_STRING_CONSTANT
                && packedArgs.length() <= MAX_STRING_CONSTANT) {
            mv.ldc(
                    condy(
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
                            m.new_(CALL_SITE);
                            m.dup();
                            pushString(m, src);
                            pushInt(m, site.line());
                            pushString(m, callee);
                            pushStringArray(m, argTexts);
                            m.invokespecial(
                                    CALL_SITE,
                                    "<init>",
                                    "(Ljava/lang/String;ILjava/lang/String;[Ljava/lang/String;)V");
                        });
        mv.getstatic(className, field, "L" + CALL_SITE + ";");
    }

    void emitSyntheticCallSite(JvmCodeWriter mv, String calleeText, int arity) {
        String packed = arity <= 0 ? "" : "0:".repeat(arity);
        String src = sourceName != null ? sourceName : "";
        String callee = calleeText != null ? calleeText : "";
        mv.ldc(condy("L" + CALL_SITE + ";", CALL_SITE_BSM, src, 0, callee, packed));
    }

    void emitJavaCallSite(JvmCodeWriter mv, String calleeText, int arity) {
        String[] argTexts = new String[arity];
        for (int i = 0; i < arity; i++) {
            argTexts[i] = "<argument " + i + ">";
        }
        mv.ldc(
                condy(
                        "L" + CALL_SITE + ";",
                        CALL_SITE_BSM,
                        "<java>",
                        -1,
                        calleeText != null ? calleeText : "",
                        packStrings(argTexts)));
    }

    void emitClassShape(JvmCodeWriter mv, ClassShape shape) {
        String encoded = shape.encode();
        if (encoded.length() <= MAX_STRING_CONSTANT) {
            mv.ldc(condy("L" + CLASS_SHAPE + ";", CLASS_SHAPE_BSM, encoded));
            return;
        }
        String field =
                add(
                        "SHAPE",
                        "L" + CLASS_SHAPE + ";",
                        16 + encoded.length() / MAX_STRING_CONSTANT * 6,
                        m -> {
                            pushString(m, encoded);
                            m.invokestatic(
                                    CLASS_SHAPE,
                                    "decode",
                                    "(Ljava/lang/String;)L" + CLASS_SHAPE + ";");
                        });
        mv.getstatic(className, field, "L" + CLASS_SHAPE + ";");
    }

    void emitType(JvmCodeWriter mv, String descriptor) {
        mv.ldc(condy("L" + TYPES_TYPE + ";", TYPE_BSM, descriptor));
    }

    void emitEnumSwitchMap(JvmCodeWriter mv, Class<?> enumClass, String[] constantNames) {
        mv.ldc(condy("[I", ENUM_SWITCH_MAP_BSM, classDesc(enumClass), packStrings(constantNames)));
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
            if (p.wideningRank() >= 0 || p.kind().isHalfFloat()) {
                any = true;
                break;
            }
        }
        if (!any) {
            return "";
        }
        StringBuilder sb = new StringBuilder(params.size());
        for (HirParam p : params) {
            int r;
            if (p.kind() == PrimitiveKind.FLOAT16) {
                r = CallableHandles.WIDEN_FLOAT16;
            } else if (p.kind() == PrimitiveKind.BFLOAT16) {
                r = CallableHandles.WIDEN_BFLOAT16;
            } else {
                r = Math.max(-1, p.wideningRank());
            }
            sb.append((char) ('1' + r));
        }
        return sb.toString();
    }

    private static int retHalfFlags(PrimitiveKind retKind) {
        if (retKind == PrimitiveKind.FLOAT16) {
            return CallableHandles.FLAG_RET_FLOAT16;
        }
        if (retKind == PrimitiveKind.BFLOAT16) {
            return CallableHandles.FLAG_RET_BFLOAT16;
        }
        return 0;
    }

    static String packWidenRanks(HirFunction fn) {
        return packWidenRanks(fn.params());
    }

    /**
     * Describes the unboxed {@code flagset of E} parameters and return ({@code BIP082}) for {@code
     * CallableHandles.unpackFlagSets}: dynamic calls box and unbox them as {@code BabbleFlagSet}.
     */
    private String packFlagSets(
            List<HirParam> params, PrimitiveKind returnKind, HirFlagSetMeta returnFlagSet) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < params.size(); i++) {
            HirParam p = params.get(i);
            addFlagSet(out, i, p.kind(), p.flagSet());
        }
        addFlagSet(out, params.size(), returnKind, returnFlagSet);
        return packStrings(out.toArray(new String[0]));
    }

    private String packFlagSets(HirFunction fn) {
        return packFlagSets(fn.params(), fn.returnKind(), fn.returnFlagSet());
    }

    /** Describes the flagset arguments and result of a typed call for {@code typedCallFlagSets}. */
    String packFlagSets(LoweringTargets.FunctionSignature sig) {
        if (sig.flagSets() == null) {
            return "";
        }
        List<String> out = new ArrayList<>();
        PrimitiveKind[] kinds = sig.parameterKinds();
        for (int i = 0; i <= kinds.length; i++) {
            addFlagSet(
                    out,
                    i,
                    i < kinds.length ? kinds[i] : sig.returnKind(),
                    HirFlagSetMeta.from(sig.flagSet(i), -1));
        }
        return packStrings(out.toArray(new String[0]));
    }

    private void addFlagSet(List<String> out, int index, PrimitiveKind kind, HirFlagSetMeta fs) {
        if (fs == null || kind != fs.storageKind()) {
            return;
        }
        out.add(Integer.toString(index));
        out.add(enumJvmNames.apply(fs.enumTypeId()));
        out.add(fs.enumTypeId());
        out.add(fs.enumName());
        out.add(fs.isSparse() ? "sparse" : "");
    }

    DynamicConstantDesc<?> functionMetaCondy(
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
        flags |= retHalfFlags(fn.returnKind());
        DirectMethodHandleDesc targetHandle =
                staticHandle(ownerClass, fn.jvmMethodName(), targetDesc, ownerIsInterface);
        String[] paramChecks = HirEmitter.paramChecks(fn);
        return condy(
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
                paramChecks != null ? packStrings(paramChecks) : "",
                packFlagSets(fn));
    }

    void emitFunctionMeta(
            JvmCodeWriter mv,
            HirFunction fn,
            String ownerClass,
            boolean ownerIsInterface,
            String targetDesc,
            boolean captureFreeStatic) {
        mv.ldc(functionMetaCondy(fn, ownerClass, ownerIsInterface, targetDesc, captureFreeStatic));
    }

    void emitInterfaceDefaultMethod(
            JvmCodeWriter mv,
            HirFunction fn,
            String ifaceJvmName,
            String jvmMethodName,
            String targetDesc) {
        int flags = CallableHandles.FLAG_HAS_SPEC | retHalfFlags(fn.returnKind());
        if (fn.packRestIndex() >= 0) {
            flags |= CallableHandles.FLAG_PACK_REST;
        }
        DirectMethodHandleDesc targetHandle =
                interfaceVirtualHandle(ifaceJvmName, jvmMethodName, targetDesc);
        String[] paramChecks = HirEmitter.paramChecks(fn);
        mv.ldc(
                condy(
                        "L" + COMPILED_METHOD + ";",
                        INTERFACE_DEFAULT_METHOD_BSM,
                        targetHandle,
                        ClassDesc.ofInternalName(ifaceJvmName),
                        flags,
                        fn.requiredParams(),
                        fn.keywordOnlyStart(),
                        fn.effectiveRestIndex(),
                        fn.memberName() != null ? fn.memberName() : "",
                        packStrings(fn.paramNames()),
                        packBooleans(fn.optionalFlags()),
                        packWidenRanks(fn),
                        paramChecks != null ? packStrings(paramChecks) : "",
                        packFlagSets(fn)));
    }

    DynamicConstantDesc<?> compiledMethodCondy(
            HirFunction fn, String ownerClass, String targetDesc) {
        int flags = 0;
        if (fn.hasSpec()) {
            flags |= CallableHandles.FLAG_HAS_SPEC;
        }
        if (fn.packRestIndex() >= 0) {
            flags |= CallableHandles.FLAG_PACK_REST;
        }
        flags |= retHalfFlags(fn.returnKind());
        DirectMethodHandleDesc targetHandle =
                virtualHandle(ownerClass, fn.jvmMethodName(), targetDesc);
        String[] paramChecks = HirEmitter.paramChecks(fn);
        return condy(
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
                paramChecks != null ? packStrings(paramChecks) : "",
                packFlagSets(fn));
    }

    void emitCompiledMethod(
            JvmCodeWriter mv, HirFunction fn, String ownerClass, String targetDesc) {
        mv.ldc(compiledMethodCondy(fn, ownerClass, targetDesc));
    }

    void emitMethodOverloadSet(
            JvmCodeWriter mv,
            List<LoweringTargets.OverloadAltMetaInfo> metas,
            DynamicConstantDesc<?>[] methodCondies) {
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
        ConstantDesc[] bsmArgs = new ConstantDesc[4 + methodCondies.length];
        bsmArgs[0] = packStrings(sigKeys);
        bsmArgs[1] = packStrings(displays);
        bsmArgs[2] = packStrings(arities);
        bsmArgs[3] = packStrings(packedPerAlt);
        System.arraycopy(methodCondies, 0, bsmArgs, 4, methodCondies.length);
        mv.ldc(condy("L" + OVERLOAD_SET + ";", OVERLOAD_SET_BSM, bsmArgs));
    }

    void emitConstructorBody(
            JvmCodeWriter mv,
            String classDisplayName,
            List<HirParam> params,
            int requiredParams,
            int keywordOnlyStart,
            int restIndex,
            DirectMethodHandleDesc targetHandle,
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
        mv.ldc(
                condy(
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
                        paramChecks != null ? packStrings(paramChecks) : "",
                        packFlagSets(params, PrimitiveKind.NONE, null)));
    }

    void emitClassBody(JvmCodeWriter mv, DirectMethodHandleDesc clsMethodHandle) {
        mv.ldc(condy("L" + CLASS_BODY + ";", CLASS_BODY_BSM, clsMethodHandle));
    }

    void emitInstanceFactory(JvmCodeWriter mv, DirectMethodHandleDesc initHandle) {
        mv.ldc(condy("L" + INSTANCE_FACTORY + ";", INSTANCE_FACTORY_BSM, initHandle));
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
    void emitClinit(JvmClassBuilder classWriter) {
        if (entries.isEmpty()) {
            return;
        }
        JvmCodeWriter clinit = classWriter.beginMethod(ACC_STATIC, "<clinit>", "()V");
        JvmCodeWriter helper = null;
        int size = 0;
        int helpers = 0;
        for (Entry constant : entries) {
            classWriter.addField(
                    ACC_STATIC | ACC_SYNTHETIC, constant.field(), constant.descriptor());
            if (helper != null && size + constant.estimatedSize() > MAX_CONSTANT_BYTES_PER_HELPER) {
                helper.return_();
                helper = null;
            }
            if (helper == null) {
                String name = "constants$" + (helpers++);
                clinit.invokestatic(className, name, "()V");
                helper =
                        classWriter.beginMethod(
                                ACC_PRIVATE | ACC_STATIC | ACC_SYNTHETIC, name, "()V");
                size = 0;
            }
            constant.builder().accept(helper);
            helper.putstatic(className, constant.field(), constant.descriptor());
            size += constant.estimatedSize();
        }
        if (helper != null) {
            helper.return_();
        }
        clinit.return_();
    }

    static void pushString(JvmCodeWriter mv, String value) {
        if (value.length() <= MAX_STRING_CONSTANT) {
            mv.ldc(value);
            return;
        }
        mv.ldc(value.substring(0, MAX_STRING_CONSTANT));
        for (int start = MAX_STRING_CONSTANT;
                start < value.length();
                start += MAX_STRING_CONSTANT) {
            mv.ldc(value.substring(start, Math.min(value.length(), start + MAX_STRING_CONSTANT)));
            mv.invokevirtual(STRING, "concat", "(Ljava/lang/String;)Ljava/lang/String;");
        }
    }

    static void pushStringArray(JvmCodeWriter mv, String[] values) {
        pushInt(mv, values.length);
        mv.anewarray(STRING);
        for (int i = 0; i < values.length; i++) {
            if (values[i] != null) {
                mv.dup();
                pushInt(mv, i);
                pushString(mv, values[i]);
                mv.aastore();
            }
        }
    }

    static void pushInt(JvmCodeWriter mv, int value) {
        mv.loadConstant(value);
    }

    static void pushLong(JvmCodeWriter mv, long value) {
        if (value == 0L) {
            mv.lconst_0();
        } else if (value == 1L) {
            mv.lconst_1();
        } else {
            mv.ldc(value);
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
