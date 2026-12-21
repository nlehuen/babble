package org.babblelang.backend.jvm;

import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.constant.MethodHandleDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.LambdaMetafactory;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.List;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.runtime.jvm.Arguments;
import org.babblelang.runtime.jvm.JavaTypes;

/**
 * Centralized JVM internal names, invokedynamic bootstrap handles, primitive/descriptor mappings,
 * box/unbox/widening/adaptation opcodes, and interface/Java bridge helpers shared across {@link
 * HirEmitter}, {@link ClassGen}, {@link InterfaceGen}, and the specialized emitters (BIP027-I2,
 * BIP018).
 */
final class JvmPrimitives {
    private JvmPrimitives() {}

    static final String OBJECT = "java/lang/Object";
    static final String STRING = "java/lang/String";
    static final String RUNTIME = "org/babblelang/runtime/jvm/";
    static final String COMMON = "org/babblelang/common/";
    static final String NAMESPACE = RUNTIME + "Namespace";
    static final String SCRIPT_RUNTIME = RUNTIME + "ScriptRuntime";
    static final String CALL_SITE = COMMON + "CallSite";
    static final String OP_SITE = COMMON + "OpSite";
    static final String CALLABLE = RUNTIME + "Callable";
    static final String CALLABLE_HANDLES = RUNTIME + "CallableHandles";
    static final String CALLABLE_HANDLES_META = RUNTIME + "CallableHandles$Meta";
    static final String COMPILED_FUNCTION = RUNTIME + "CompiledFunction";
    static final String ARGUMENTS = RUNTIME + "Arguments";
    static final String BINDER = RUNTIME + "Arguments$Binder";
    static final String ARGUMENTS_VIEW = RUNTIME + "ArgumentsView";
    static final String SPREADS = RUNTIME + "Spreads";
    static final String OVERLOAD_SET = RUNTIME + "OverloadSet";
    static final String BABBLE_EXCEPTION = RUNTIME + "BabbleException";
    static final String FRAMES = RUNTIME + "Frames";
    static final String CELL = RUNTIME + "Cell";
    static final String BYTE_CELL = RUNTIME + "ByteCell";
    static final String SHORT_CELL = RUNTIME + "ShortCell";
    static final String INT_CELL = RUNTIME + "IntCell";
    static final String LONG_CELL = RUNTIME + "LongCell";
    static final String FLOAT16_CELL = RUNTIME + "Float16Cell";
    static final String BFLOAT16_CELL = RUNTIME + "BFloat16Cell";
    static final String FLOAT_CELL = RUNTIME + "FloatCell";
    static final String FLOAT16 = RUNTIME + "Float16";
    static final String BFLOAT16 = RUNTIME + "BFloat16";
    static final String DOUBLE_CELL = RUNTIME + "DoubleCell";
    static final String BOOL_CELL = RUNTIME + "BoolCell";
    static final String CHAR_CELL = RUNTIME + "CharCell";
    static final String CLASS_SHAPE = COMMON + "ClassShape";
    static final String BABBLE_CLASS = RUNTIME + "BabbleClass";
    static final String BABBLE_INTERFACE = RUNTIME + "BabbleInterface";
    static final String BABBLE_OBJECTS = RUNTIME + "BabbleObjects";
    static final String BABBLE_COMPILED_OBJECT = RUNTIME + "BabbleCompiledObject";
    static final String CLASS_BODY = RUNTIME + "ClassBody";
    static final String CLASSES = RUNTIME + "Classes";
    static final String INSTANCE_FACTORY = RUNTIME + "InstanceFactory";
    static final String COMPILED_METHOD = RUNTIME + "CompiledMethod";
    static final String TYPES = RUNTIME + "Types";
    static final String TYPES_TYPE = RUNTIME + "Types$Type";
    static final String VALUES = RUNTIME + "Values";
    static final String JAVA_TYPES = RUNTIME + "JavaTypes";
    static final String BABBLE_GENERATED_DESC = "L" + RUNTIME + "BabbleGenerated;";
    static final String JAVA_OBJECT = "org/babblelang/runtime/jvm/natives/java/JavaObject";

    static String internalName(Class<?> cls) {
        return cls.getName().replace('.', '/');
    }

    static String descriptor(Class<?> cls) {
        return cls.descriptorString();
    }

    static ClassDesc classDesc(Class<?> cls) {
        return ClassDesc.ofDescriptor(cls.descriptorString());
    }

    static String methodDescriptor(Method method) {
        StringBuilder sb = new StringBuilder("(");
        for (Class<?> pt : method.getParameterTypes()) {
            sb.append(pt.descriptorString());
        }
        sb.append(')').append(method.getReturnType().descriptorString());
        return sb.toString();
    }

    static String constructorDescriptor(Constructor<?> ctor) {
        StringBuilder sb = new StringBuilder("(");
        for (Class<?> pt : ctor.getParameterTypes()) {
            sb.append(pt.descriptorString());
        }
        sb.append(")V");
        return sb.toString();
    }

    static DirectMethodHandleDesc staticHandle(String owner, String name, String desc) {
        return MethodHandleDesc.ofMethod(
                DirectMethodHandleDesc.Kind.STATIC,
                ClassDesc.ofInternalName(owner),
                name,
                MethodTypeDesc.ofDescriptor(desc));
    }

    static DirectMethodHandleDesc staticHandle(
            String owner, String name, String desc, boolean isInterface) {
        return MethodHandleDesc.ofMethod(
                isInterface
                        ? DirectMethodHandleDesc.Kind.INTERFACE_STATIC
                        : DirectMethodHandleDesc.Kind.STATIC,
                ClassDesc.ofInternalName(owner),
                name,
                MethodTypeDesc.ofDescriptor(desc));
    }

    static DirectMethodHandleDesc virtualHandle(String owner, String name, String desc) {
        return MethodHandleDesc.ofMethod(
                DirectMethodHandleDesc.Kind.VIRTUAL,
                ClassDesc.ofInternalName(owner),
                name,
                MethodTypeDesc.ofDescriptor(desc));
    }

    static DirectMethodHandleDesc specialHandle(String owner, String name, String desc) {
        return MethodHandleDesc.ofMethod(
                DirectMethodHandleDesc.Kind.SPECIAL,
                ClassDesc.ofInternalName(owner),
                name,
                MethodTypeDesc.ofDescriptor(desc));
    }

    static DirectMethodHandleDesc interfaceVirtualHandle(String owner, String name, String desc) {
        return MethodHandleDesc.ofMethod(
                DirectMethodHandleDesc.Kind.INTERFACE_VIRTUAL,
                ClassDesc.ofInternalName(owner),
                name,
                MethodTypeDesc.ofDescriptor(desc));
    }

    static DirectMethodHandleDesc constructorHandle(String owner, String desc) {
        return MethodHandleDesc.ofConstructor(
                ClassDesc.ofInternalName(owner),
                MethodTypeDesc.ofDescriptor(desc).parameterArray());
    }

    /**
     * Annotates a compiler-generated public JVM member with {@code @BabbleGenerated} ({@code
     * RetentionPolicy.CLASS}) so coverage tools such as JaCoCo exclude it automatically.
     */
    static void markGenerated(JvmCodeWriter mv) {
        mv.markGenerated();
    }

    /**
     * Returns the JVMS §4.7.10 basename for a {@code SourceFile} attribute (stripping any leading
     * directory path). Preserves {@code "<input>"} and plain file names unchanged.
     */
    static String sourceFileName(String sourceName) {
        if (sourceName == null || sourceName.isEmpty()) {
            return "<input>";
        }
        int slash = Math.max(sourceName.lastIndexOf('/'), sourceName.lastIndexOf('\\'));
        if (slash >= 0 && slash + 1 < sourceName.length()) {
            return sourceName.substring(slash + 1);
        }
        return sourceName;
    }

    static final String RUN_DESCRIPTOR =
            "(L" + SCRIPT_RUNTIME + ";L" + NAMESPACE + ";)Ljava/lang/Object;";
    static final String BODY_DESCRIPTOR =
            "(L"
                    + COMPILED_FUNCTION
                    + ";Ljava/lang/Object;[Ljava/lang/Object;[Ljava/lang/String;L"
                    + CALL_SITE
                    + ";)Ljava/lang/Object;";
    static final String CLASS_BODY_DESCRIPTOR =
            "(L"
                    + BABBLE_CLASS
                    + ";Ljava/lang/Object;[Ljava/lang/Object;[Ljava/lang/String;L"
                    + CALL_SITE
                    + ";)Ljava/lang/Object;";
    static final String METHOD_DESCRIPTOR =
            "([Ljava/lang/Object;[Ljava/lang/String;L" + CALL_SITE + ";)Ljava/lang/Object;";

    static final DirectMethodHandleDesc METAFACTORY =
            staticHandle(
                    internalName(LambdaMetafactory.class),
                    "metafactory",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;"
                            + "Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;");

    static final String BOOTSTRAP = RUNTIME + "Bootstrap";
    static final DirectMethodHandleDesc SELECT_BOOTSTRAP =
            staticHandle(
                    BOOTSTRAP,
                    "select",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;"
                            + "Ljava/lang/String;Ljava/lang/String;)Ljava/lang/invoke/CallSite;");
    static final DirectMethodHandleDesc NAME_BOOTSTRAP =
            staticHandle(
                    BOOTSTRAP,
                    "name",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;"
                            + "Ljava/lang/String;)Ljava/lang/invoke/CallSite;");
    static final DirectMethodHandleDesc CALL_BOOTSTRAP =
            staticHandle(
                    BOOTSTRAP,
                    "call",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;");
    static final DirectMethodHandleDesc TYPED_CALL_BOOTSTRAP =
            staticHandle(
                    BOOTSTRAP,
                    "typedCall",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;");
    static final DirectMethodHandleDesc TYPED_CALL_OPT_BOOTSTRAP =
            staticHandle(
                    BOOTSTRAP,
                    "typedCallOpt",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;I)Ljava/lang/invoke/CallSite;");
    static final DirectMethodHandleDesc TYPED_CALL_TAGGED_BOOTSTRAP =
            staticHandle(
                    BOOTSTRAP,
                    "typedCallTagged",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;ILjava/lang/String;)Ljava/lang/invoke/CallSite;");

    /**
     * Returns the {@code typedCallTagged} tag string when any parameter or return is {@code
     * float16}/{@code bfloat16}, or {@code null} otherwise.
     */
    static String halfCallTags(PrimitiveKind[] paramKinds, PrimitiveKind returnKind) {
        boolean any = returnKind.isHalfFloat();
        if (!any) {
            for (PrimitiveKind pk : paramKinds) {
                if (pk.isHalfFloat()) {
                    any = true;
                    break;
                }
            }
        }
        if (!any) {
            return null;
        }
        StringBuilder sb = new StringBuilder(1 + paramKinds.length);
        sb.append(halfTagChar(returnKind));
        for (PrimitiveKind pk : paramKinds) {
            sb.append(halfTagChar(pk));
        }
        return sb.toString();
    }

    private static char halfTagChar(PrimitiveKind kind) {
        return switch (kind) {
            case FLOAT16 -> 'h';
            case BFLOAT16 -> 'b';
            default -> '.';
        };
    }

    // ---------------------------------------------------------------- descriptors

    static String jvmDescriptor(PrimitiveKind kind) {
        return switch (kind) {
            case BYTE -> "B";
            case SHORT, FLOAT16, BFLOAT16 -> "S";
            case INT -> "I";
            case LONG -> "J";
            case FLOAT -> "F";
            case DOUBLE -> "D";
            case BOOL -> "Z";
            case CHAR -> "C";
            case NONE -> "Ljava/lang/Object;";
        };
    }

    static TypeKind jvmTypeKind(PrimitiveKind kind) {
        return switch (kind) {
            case BYTE -> TypeKind.BYTE;
            case SHORT, FLOAT16, BFLOAT16 -> TypeKind.SHORT;
            case INT -> TypeKind.INT;
            case LONG -> TypeKind.LONG;
            case FLOAT -> TypeKind.FLOAT;
            case DOUBLE -> TypeKind.DOUBLE;
            case BOOL -> TypeKind.BOOLEAN;
            case CHAR -> TypeKind.CHAR;
            case NONE -> TypeKind.REFERENCE;
        };
    }

    static String cellClass(PrimitiveKind kind) {
        return switch (kind) {
            case BYTE -> BYTE_CELL;
            case SHORT -> SHORT_CELL;
            case INT -> INT_CELL;
            case LONG -> LONG_CELL;
            case FLOAT16 -> FLOAT16_CELL;
            case BFLOAT16 -> BFLOAT16_CELL;
            case FLOAT -> FLOAT_CELL;
            case DOUBLE -> DOUBLE_CELL;
            case BOOL -> BOOL_CELL;
            case CHAR -> CHAR_CELL;
            case NONE -> CELL;
        };
    }

    // ---------------------------------------------------------------- stack & local opcodes

    static void loadKindOn(JvmCodeWriter m, PrimitiveKind kind, int slot) {
        m.loadLocal(jvmTypeKind(kind), slot);
    }

    static void storeKindOn(JvmCodeWriter m, PrimitiveKind kind, int slot) {
        m.storeLocal(jvmTypeKind(kind), slot);
    }

    static void dupOn(JvmCodeWriter m, PrimitiveKind kind) {
        if (kind.slots() == 2) {
            m.dup2();
        } else {
            m.dup();
        }
    }

    static void popOn(JvmCodeWriter m, PrimitiveKind kind) {
        if (kind.slots() == 2) {
            m.pop2();
        } else {
            m.pop();
        }
    }

    static Opcode returnInsn(PrimitiveKind kind) {
        return switch (kind) {
            case BYTE, SHORT, FLOAT16, BFLOAT16, INT, BOOL, CHAR -> Opcode.IRETURN;
            case LONG -> Opcode.LRETURN;
            case FLOAT -> Opcode.FRETURN;
            case DOUBLE -> Opcode.DRETURN;
            case NONE -> Opcode.ARETURN;
        };
    }

    static void emitDefaultValueOn(JvmCodeWriter m, PrimitiveKind kind) {
        switch (kind) {
            case BYTE, SHORT, FLOAT16, BFLOAT16, INT, BOOL, CHAR -> m.iconst_0();
            case LONG -> m.lconst_0();
            case FLOAT -> m.fconst_0();
            case DOUBLE -> m.dconst_0();
            case NONE -> m.aconst_null();
        }
    }

    static void boxOn(JvmCodeWriter m, PrimitiveKind kind) {
        switch (kind) {
            case BYTE -> m.invokestatic("java/lang/Byte", "valueOf", "(B)Ljava/lang/Byte;");
            case SHORT -> m.invokestatic("java/lang/Short", "valueOf", "(S)Ljava/lang/Short;");
            case INT -> m.invokestatic("java/lang/Integer", "valueOf", "(I)Ljava/lang/Integer;");
            case LONG -> m.invokestatic("java/lang/Long", "valueOf", "(J)Ljava/lang/Long;");
            case FLOAT16 -> m.invokestatic(FLOAT16, "fromBits", "(S)L" + FLOAT16 + ";");
            case BFLOAT16 -> m.invokestatic(BFLOAT16, "fromBits", "(S)L" + BFLOAT16 + ";");
            case FLOAT -> m.invokestatic("java/lang/Float", "valueOf", "(F)Ljava/lang/Float;");
            case DOUBLE -> m.invokestatic("java/lang/Double", "valueOf", "(D)Ljava/lang/Double;");
            case BOOL -> m.invokestatic("java/lang/Boolean", "valueOf", "(Z)Ljava/lang/Boolean;");
            case CHAR ->
                    m.invokestatic("java/lang/Character", "valueOf", "(C)Ljava/lang/Character;");
            case NONE -> {}
        }
    }

    static void unboxOn(JvmCodeWriter m, PrimitiveKind kind) {
        switch (kind) {
            case BYTE -> m.invokestatic(JAVA_TYPES, "unboxByte", "(Ljava/lang/Object;)B");
            case SHORT -> m.invokestatic(JAVA_TYPES, "unboxShort", "(Ljava/lang/Object;)S");
            case INT -> m.invokestatic(JAVA_TYPES, "unboxInt", "(Ljava/lang/Object;)I");
            case LONG -> m.invokestatic(JAVA_TYPES, "unboxLong", "(Ljava/lang/Object;)J");
            case FLOAT16 -> m.invokestatic(JAVA_TYPES, "unboxFloat16", "(Ljava/lang/Object;)S");
            case BFLOAT16 -> m.invokestatic(JAVA_TYPES, "unboxBFloat16", "(Ljava/lang/Object;)S");
            case FLOAT -> m.invokestatic(JAVA_TYPES, "unboxFloat", "(Ljava/lang/Object;)F");
            case DOUBLE -> m.invokestatic(JAVA_TYPES, "unboxDouble", "(Ljava/lang/Object;)D");
            case BOOL -> m.invokestatic(JAVA_TYPES, "unboxBool", "(Ljava/lang/Object;)Z");
            case CHAR -> m.invokestatic(JAVA_TYPES, "unboxChar", "(Ljava/lang/Object;)C");
            case NONE -> {}
        }
    }

    static PrimitiveKind targetKindForRank(int rank) {
        return switch (rank) {
            case 1 -> PrimitiveKind.SHORT;
            case 2 -> PrimitiveKind.INT;
            case 3 -> PrimitiveKind.LONG;
            case 4 -> PrimitiveKind.FLOAT;
            case 5 -> PrimitiveKind.DOUBLE;
            default -> PrimitiveKind.NONE;
        };
    }

    static boolean isNumericKind(PrimitiveKind kind) {
        return kind.isNumeric();
    }

    static int numericOrder(PrimitiveKind kind) {
        return kind.numericRank();
    }

    static boolean emitPrimitiveWidening(JvmCodeWriter m, PrimitiveKind from, PrimitiveKind to) {
        if (from == to) {
            return true;
        }
        if (from == PrimitiveKind.FLOAT16) {
            if (to == PrimitiveKind.FLOAT) {
                m.invokestatic(FLOAT16, "toFloat", "(S)F");
                return true;
            }
            if (to == PrimitiveKind.DOUBLE) {
                m.invokestatic(FLOAT16, "toDouble", "(S)D");
                return true;
            }
            return false;
        }
        if (from == PrimitiveKind.BFLOAT16) {
            if (to == PrimitiveKind.FLOAT) {
                m.invokestatic(BFLOAT16, "toFloat", "(S)F");
                return true;
            }
            if (to == PrimitiveKind.DOUBLE) {
                m.invokestatic(BFLOAT16, "toDouble", "(S)D");
                return true;
            }
            return false;
        }
        if (from == PrimitiveKind.CHAR && isNumericKind(to) && numericOrder(to) >= 2) {
            return emitPrimitiveWidening(m, PrimitiveKind.INT, to);
        }
        int f = numericOrder(from);
        int t = numericOrder(to);
        if (f < 0 || t < 0 || f > t) {
            return false;
        }
        if (f <= 2) {
            switch (to) {
                case BYTE, SHORT, INT -> {}
                case LONG -> m.insn(Opcode.I2L);
                case FLOAT -> m.insn(Opcode.I2F);
                case DOUBLE -> m.insn(Opcode.I2D);
                default -> {
                    return false;
                }
            }
            return true;
        }
        if (from == PrimitiveKind.LONG) {
            switch (to) {
                case FLOAT -> m.insn(Opcode.L2F);
                case DOUBLE -> m.insn(Opcode.L2D);
                default -> {
                    return false;
                }
            }
            return true;
        }
        if (from == PrimitiveKind.FLOAT && to == PrimitiveKind.DOUBLE) {
            m.insn(Opcode.F2D);
            return true;
        }
        return false;
    }

    static void emitAdaptKind(JvmCodeWriter m, PrimitiveKind from, PrimitiveKind to) {
        if (from == to) {
            return;
        }
        if (to == PrimitiveKind.NONE) {
            boxOn(m, from);
            return;
        }
        if (emitPrimitiveWidening(m, from, to)) {
            return;
        }
        if (from == PrimitiveKind.NONE) {
            switch (to) {
                case BYTE -> {
                    m.checkcast("java/lang/Number");
                    m.invokevirtual("java/lang/Number", "byteValue", "()B");
                }
                case SHORT -> {
                    m.checkcast("java/lang/Number");
                    m.invokevirtual("java/lang/Number", "shortValue", "()S");
                }
                case INT -> {
                    m.checkcast("java/lang/Number");
                    m.invokevirtual("java/lang/Number", "intValue", "()I");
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
                case NONE -> {}
            }
            return;
        }
        boxOn(m, from);
        emitAdaptKind(m, PrimitiveKind.NONE, to);
    }

    static void emitWidenBoxed(JvmCodeWriter m, int widenRank) {
        if (widenRank == 5) {
            m.invokestatic(VALUES, "toDouble", "(Ljava/lang/Object;)Ljava/lang/Object;");
        } else if (widenRank >= 0) {
            ConstantPool.pushInt(m, widenRank);
            m.invokestatic(VALUES, "widenNumeric", "(Ljava/lang/Object;I)Ljava/lang/Object;");
        }
    }

    static PrimitiveKind javaPrimitiveKind(Class<?> cls) {
        if (cls == byte.class) return PrimitiveKind.BYTE;
        if (cls == short.class) return PrimitiveKind.SHORT;
        if (cls == int.class) return PrimitiveKind.INT;
        if (cls == long.class) return PrimitiveKind.LONG;
        if (cls == float.class) return PrimitiveKind.FLOAT;
        if (cls == double.class) return PrimitiveKind.DOUBLE;
        if (cls == boolean.class) return PrimitiveKind.BOOL;
        if (cls == char.class) return PrimitiveKind.CHAR;
        return PrimitiveKind.NONE;
    }

    static void emitPushClassConstant(JvmCodeWriter m, Class<?> cls) {
        if (cls.isPrimitive()) {
            String wrapper = internalName(JavaTypes.box(cls));
            m.getstatic(wrapper, "TYPE", "Ljava/lang/Class;");
        } else {
            m.ldc(classDesc(cls));
        }
    }

    // ---------------------------------------------------------------- bridge descriptors &
    // marshaling

    static int[] bridgeParamSlots(LoweringTargets.FunctionSignature sig) {
        PrimitiveKind[] kinds = sig.parameterKinds();
        int[] paramSlots = new int[kinds.length];
        int next = 1;
        for (int i = 0; i < kinds.length; i++) {
            paramSlots[i] = next;
            next += kinds[i].slots();
        }
        return paramSlots;
    }

    static int bridgeMaskSlot(LoweringTargets.FunctionSignature sig) {
        if (!sig.hasOptionalMask()) {
            return -1;
        }
        int next = 1;
        for (PrimitiveKind pk : sig.parameterKinds()) {
            next += pk.slots();
        }
        return next;
    }

    static boolean allOptionalFrom(HirFunction fn, int startIndex) {
        List<HirParam> params = fn.params();
        for (int i = startIndex; i < params.size(); i++) {
            if (params.get(i).defaultValue() == null) {
                return false;
            }
        }
        return true;
    }

    private static void emitJumpIfBridgeArgPresent(
            JvmCodeWriter m,
            LoweringTargets.FunctionSignature sig,
            int maskSlot,
            int optBit,
            JvmLabel present) {
        if (sig.isLongOptionalMask()) {
            m.lload(maskSlot);
            m.ldc(1L << optBit);
            m.insn(Opcode.LAND);
            m.lconst_0();
            m.insn(Opcode.LCMP);
            m.ifeq(present);
        } else {
            m.iload(maskSlot);
            ConstantPool.pushInt(m, 1 << optBit);
            m.insn(Opcode.IAND);
            m.ifeq(present);
        }
    }

    static void emitLoadBridgeArgBoxed(
            JvmCodeWriter m, LoweringTargets.FunctionSignature sig, int[] paramSlots, int index) {
        PrimitiveKind pk = sig.parameterKinds()[index];
        int optBit = sig.optionalOrdinal(index);
        if (optBit < 0) {
            loadKindOn(m, pk, paramSlots[index]);
            boxOn(m, pk);
            return;
        }
        int maskSlot = bridgeMaskSlot(sig);
        JvmLabel present = new JvmLabel();
        JvmLabel done = new JvmLabel();
        emitJumpIfBridgeArgPresent(m, sig, maskSlot, optBit, present);
        m.getstatic(ARGUMENTS, "MISSING", "Ljava/lang/Object;");
        m.goto_(done);
        m.labelBinding(present);
        loadKindOn(m, pk, paramSlots[index]);
        boxOn(m, pk);
        m.labelBinding(done);
    }

    static void emitRemapBridgeMask(
            JvmCodeWriter m,
            ConstantPool cp,
            LoweringTargets.FunctionSignature sig,
            HirFunction fn,
            int ifaceCount) {
        HirFunction.OptionalMaskKind targetMask = fn.optionalMaskKind();
        if (targetMask == HirFunction.OptionalMaskKind.NONE) {
            return;
        }
        emitRemapOrdinalMask(
                m,
                cp,
                sig.hasOptionalMask(),
                sig.isLongOptionalMask(),
                bridgeMaskSlot(sig),
                sig.optionalParams(),
                fn.optionalFlags(),
                targetMask == HirFunction.OptionalMaskKind.LONG,
                ifaceCount);
    }

    static void emitRemapSignatureMask(
            JvmCodeWriter m,
            ConstantPool cp,
            LoweringTargets.FunctionSignature fromSig,
            LoweringTargets.FunctionSignature toSig,
            int incomingCount) {
        if (!toSig.hasOptionalMask()) {
            return;
        }
        emitRemapOrdinalMask(
                m,
                cp,
                fromSig.hasOptionalMask(),
                fromSig.isLongOptionalMask(),
                bridgeMaskSlot(fromSig),
                fromSig.optionalParams(),
                toSig.optionalParams(),
                toSig.isLongOptionalMask(),
                incomingCount);
    }

    private static void emitRemapOrdinalMask(
            JvmCodeWriter m,
            ConstantPool cp,
            boolean fromHasMask,
            boolean fromIsLong,
            int fromMaskSlot,
            boolean[] fromOpt,
            boolean[] toOpt,
            boolean toIsLong,
            int incomingCount) {
        if (!fromHasMask) {
            long remapped = Arguments.remapOrdinalMask(0L, fromOpt, toOpt, incomingCount);
            if (toIsLong) {
                ConstantPool.pushLong(m, remapped);
            } else {
                ConstantPool.pushInt(m, (int) remapped);
            }
            return;
        }
        if (incomingCount == toOpt.length && java.util.Arrays.equals(fromOpt, toOpt)) {
            if (fromIsLong) {
                m.lload(fromMaskSlot);
            } else {
                m.iload(fromMaskSlot);
            }
            if (fromIsLong != toIsLong) {
                m.insn(fromIsLong ? Opcode.L2I : Opcode.I2L);
            }
            return;
        }
        if (fromIsLong) {
            m.lload(fromMaskSlot);
        } else {
            m.iload(fromMaskSlot);
            m.insn(Opcode.I2L);
        }
        cp.emitBooleanArray(m, fromOpt);
        cp.emitBooleanArray(m, toOpt);
        ConstantPool.pushInt(m, incomingCount);
        if (toIsLong) {
            m.invokestatic(ARGUMENTS, "remapOrdinalMask", "(J[Z[ZI)J");
        } else {
            m.invokestatic(ARGUMENTS, "remapOrdinalMaskInt", "(J[Z[ZI)I");
        }
    }

    static void emitAdaptBridgeArg(
            JvmCodeWriter m,
            LoweringTargets.FunctionSignature sig,
            int[] paramSlots,
            int index,
            PrimitiveKind toK,
            int widenRank) {
        PrimitiveKind fromK = sig.parameterKinds()[index];
        int optBit = sig.optionalOrdinal(index);
        boolean needsNullGuard =
                optBit >= 0
                        && fromK == PrimitiveKind.NONE
                        && (toK != PrimitiveKind.NONE || widenRank >= 0);
        if (!needsNullGuard) {
            loadKindOn(m, fromK, paramSlots[index]);
            emitAdaptKind(m, fromK, toK);
            if (toK == PrimitiveKind.NONE && widenRank >= 0) {
                emitWidenBoxed(m, widenRank);
            }
            return;
        }
        int maskSlot = bridgeMaskSlot(sig);
        JvmLabel present = new JvmLabel();
        JvmLabel done = new JvmLabel();
        emitJumpIfBridgeArgPresent(m, sig, maskSlot, optBit, present);
        emitDefaultValueOn(m, toK);
        m.goto_(done);
        m.labelBinding(present);
        loadKindOn(m, fromK, paramSlots[index]);
        emitAdaptKind(m, fromK, toK);
        if (toK == PrimitiveKind.NONE && widenRank >= 0) {
            emitWidenBoxed(m, widenRank);
        }
        m.labelBinding(done);
    }

    static void packBridgeArgsArray(
            JvmCodeWriter m, LoweringTargets.FunctionSignature sig, int[] paramSlots) {
        PrimitiveKind[] kinds = sig.parameterKinds();
        if (kinds.length == 0) {
            m.getstatic(ARGUMENTS, "NONE", "[Ljava/lang/Object;");
            return;
        }
        ConstantPool.pushInt(m, kinds.length);
        m.anewarray(OBJECT);
        for (int i = 0; i < kinds.length; i++) {
            m.dup();
            ConstantPool.pushInt(m, i);
            emitLoadBridgeArgBoxed(m, sig, paramSlots, i);
            m.aastore();
        }
    }

    private static void emitLoadPrimitiveBridgeArg(
            JvmCodeWriter m,
            PrimitiveKind fromKind,
            int slot,
            PrimitiveKind targetKind,
            int widenRank) {
        loadKindOn(m, fromKind, slot);
        if (targetKind == PrimitiveKind.NONE && widenRank >= 0) {
            boxOn(m, fromKind);
            emitWidenBoxed(m, widenRank);
        } else {
            emitAdaptKind(m, fromKind, targetKind);
        }
    }

    static void emitLoadJavaBridgeArg(
            JvmCodeWriter m,
            Class<?> pType,
            int slot,
            PrimitiveKind targetKind,
            int widenRank,
            String checkedDesc) {
        PrimitiveKind pk = javaPrimitiveKind(pType);
        if (pk != PrimitiveKind.NONE) {
            emitLoadPrimitiveBridgeArg(m, pk, slot, targetKind, widenRank);
            return;
        }
        m.aload(slot);
        if (pType != String.class
                && pType != Byte.class
                && pType != Short.class
                && pType != Integer.class
                && pType != Long.class
                && pType != Float.class
                && pType != Double.class
                && pType != Boolean.class
                && pType != Character.class) {
            m.invokestatic(VALUES, "fromJava", "(Ljava/lang/Object;)Ljava/lang/Object;");
        }
        if (checkedDesc != null) {
            m.ldc(checkedDesc);
            m.invokestatic(
                    TYPES, "check", "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;");
        }
        if (targetKind == PrimitiveKind.NONE && widenRank >= 0) {
            emitWidenBoxed(m, widenRank);
        } else {
            emitAdaptKind(m, PrimitiveKind.NONE, targetKind);
        }
    }

    static void emitPackJavaBridgeArgs(
            JvmCodeWriter m, Class<?>[] paramTypes, int[] javaParamSlots, String[] checkedDescs) {
        if (paramTypes.length == 0) {
            m.getstatic(ARGUMENTS, "NONE", "[Ljava/lang/Object;");
            return;
        }
        ConstantPool.pushInt(m, paramTypes.length);
        m.anewarray(OBJECT);
        for (int i = 0; i < paramTypes.length; i++) {
            m.dup();
            ConstantPool.pushInt(m, i);
            String checked =
                    checkedDescs != null && i < checkedDescs.length ? checkedDescs[i] : null;
            emitLoadJavaBridgeArg(
                    m, paramTypes[i], javaParamSlots[i], PrimitiveKind.NONE, -1, checked);
            m.aastore();
        }
    }

    /**
     * Emits the fast-path/cold-path ambient {@link org.babblelang.runtime.jvm.ScriptRuntime} guard
     * at the top of a generated Java-interface bridge method ({@code BIP074-I3}). When a runtime is
     * already bound on the current thread (the common in-Babble path), falls straight through with
     * zero allocation and no exception handler; when invoked from a foreign Java thread with no
     * bound runtime and a non-null {@code this.$babble$rt}, binds {@code this.$babble$rt} via
     * {@link java.lang.ScopedValue} and re-enters the bridge method.
     */
    static void emitBridgeScopedRuntimeGuard(
            JvmCodeWriter m,
            String ownerInternal,
            String methodName,
            String jvmDesc,
            Class<?>[] paramTypes,
            int[] javaParamSlots,
            Class<?> retType) {
        JvmLabel fastPath = new JvmLabel();
        JvmLabel popAndFastPath = new JvmLabel();
        m.invokestatic(SCRIPT_RUNTIME, "currentOrNull", "()L" + SCRIPT_RUNTIME + ";");
        m.ifnonnull(fastPath);
        m.aload(0);
        m.getfield(ownerInternal, "$babble$rt", "L" + SCRIPT_RUNTIME + ";");
        m.dup();
        m.ifnull(popAndFastPath);
        m.aload(0);
        StringBuilder captureDesc = new StringBuilder("(L").append(ownerInternal).append(';');
        for (int i = 0; i < paramTypes.length; i++) {
            Class<?> pt = paramTypes[i];
            loadKindOn(m, javaPrimitiveKind(pt), javaParamSlots[i]);
            captureDesc.append(descriptor(pt));
        }
        DirectMethodHandleDesc selfHandle = virtualHandle(ownerInternal, methodName, jvmDesc);
        if (retType == void.class) {
            captureDesc.append(")L").append(SCRIPT_RUNTIME).append("$ThrowingAction;");
            m.invokedynamic(
                    "run",
                    captureDesc.toString(),
                    METAFACTORY,
                    MethodTypeDesc.ofDescriptor("()V"),
                    selfHandle,
                    MethodTypeDesc.ofDescriptor("()V"));
            m.invokestatic(
                    SCRIPT_RUNTIME,
                    "runBridge",
                    "(L" + SCRIPT_RUNTIME + ";L" + SCRIPT_RUNTIME + "$ThrowingAction;)V");
            m.return_();
        } else {
            captureDesc.append(")Ljava/lang/ScopedValue$CallableOp;");
            m.invokedynamic(
                    "call",
                    captureDesc.toString(),
                    METAFACTORY,
                    MethodTypeDesc.ofDescriptor("()Ljava/lang/Object;"),
                    selfHandle,
                    MethodTypeDesc.ofDescriptor("()Ljava/lang/Object;"));
            m.invokestatic(
                    SCRIPT_RUNTIME,
                    "callBridge",
                    "(L"
                            + SCRIPT_RUNTIME
                            + ";Ljava/lang/ScopedValue$CallableOp;)Ljava/lang/Object;");
            PrimitiveKind retKind = javaPrimitiveKind(retType);
            if (retKind.isPrimitive()) {
                unboxWrapperOnStack(m, retKind);
                m.insn(returnInsn(retKind));
            } else {
                if (retType != Object.class) {
                    m.checkcast(internalName(retType));
                }
                m.areturn();
            }
        }
        m.labelBinding(popAndFastPath);
        m.pop();
        m.labelBinding(fastPath);
    }

    static void emitReturnToJava(
            JvmCodeWriter m, PrimitiveKind fromKind, Class<?> retType, String description) {
        if (retType == void.class) {
            popOn(m, fromKind);
            m.return_();
            return;
        }
        PrimitiveKind retKind = javaPrimitiveKind(retType);
        if (retKind.isPrimitive() && fromKind.isPrimitive()) {
            if (fromKind == retKind
                    || (isNumericKind(fromKind)
                            && isNumericKind(retKind)
                            && emitPrimitiveWidening(m, fromKind, retKind))) {
                m.insn(returnInsn(retKind));
                return;
            }
        }
        boxOn(m, fromKind);
        emitPushClassConstant(m, retType);
        ConstantPool.pushString(m, description);
        m.invokestatic(
                JAVA_TYPES,
                "convertResult",
                "(Ljava/lang/Object;Ljava/lang/Class;Ljava/lang/String;)Ljava/lang/Object;");
        if (retKind.isPrimitive()) {
            unboxWrapperOnStack(m, retKind);
            m.insn(returnInsn(retKind));
        } else {
            if (retType != Object.class) {
                m.checkcast(internalName(retType));
            }
            m.areturn();
        }
    }

    private static void unboxWrapperOnStack(JvmCodeWriter m, PrimitiveKind retKind) {
        switch (retKind) {
            case INT -> {
                m.checkcast("java/lang/Integer");
                m.invokevirtual("java/lang/Integer", "intValue", "()I");
            }
            case DOUBLE -> {
                m.checkcast("java/lang/Double");
                m.invokevirtual("java/lang/Double", "doubleValue", "()D");
            }
            case BOOL -> {
                m.checkcast("java/lang/Boolean");
                m.invokevirtual("java/lang/Boolean", "booleanValue", "()Z");
            }
            case LONG -> {
                m.checkcast("java/lang/Long");
                m.invokevirtual("java/lang/Long", "longValue", "()J");
            }
            case FLOAT16 -> {
                m.checkcast(FLOAT16);
                m.invokevirtual(FLOAT16, "rawBits", "()S");
            }
            case BFLOAT16 -> {
                m.checkcast(BFLOAT16);
                m.invokevirtual(BFLOAT16, "rawBits", "()S");
            }
            case FLOAT -> {
                m.checkcast("java/lang/Float");
                m.invokevirtual("java/lang/Float", "floatValue", "()F");
            }
            case SHORT -> {
                m.checkcast("java/lang/Short");
                m.invokevirtual("java/lang/Short", "shortValue", "()S");
            }
            case BYTE -> {
                m.checkcast("java/lang/Byte");
                m.invokevirtual("java/lang/Byte", "byteValue", "()B");
            }
            case CHAR -> {
                m.checkcast("java/lang/Character");
                m.invokevirtual("java/lang/Character", "charValue", "()C");
            }
            case NONE -> {}
        }
    }
}
