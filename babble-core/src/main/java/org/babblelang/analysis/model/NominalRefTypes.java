package org.babblelang.analysis.model;

/**
 * Target-neutral nominal JVM reference descriptor tokens ({@code BIP061-I3}, {@code BIP061-D7}).
 *
 * <p>Uses {@code L@C:<typeId>;} / {@code L@I:<typeId>;} placeholders for static/enum Babble classes
 * and interfaces so {@code analysis.model} stays independent of generated JVM class names until
 * {@code babble-backend-jvm} resolves them against {@code allClassJvmNames} / {@code
 * allInterfaceJvmNames}.
 */
public final class NominalRefTypes {
    public static final String OBJECT_DESC = "Ljava/lang/Object;";
    public static final String STRING_DESC = "Ljava/lang/String;";
    public static final String CLASS_PREFIX = "L@C:";
    public static final String INTERFACE_PREFIX = "L@I:";

    private NominalRefTypes() {}

    public static String encodeRefDescriptor(Type type) {
        return encodeRefDescriptor(type, 0);
    }

    private static String encodeRefDescriptor(Type type, int depth) {
        if (type == null || depth > 16) {
            return OBJECT_DESC;
        }
        Type base = unwrapAliasesAndNull(type);
        if (base == Type.STRING) {
            return STRING_DESC;
        }
        if (base instanceof Type.Tensor) {
            return "Lorg/babblelang/runtime/tensor/Tensor;";
        }
        if (base instanceof Type.TensorBuilder) {
            return "Lorg/babblelang/runtime/tensor/TensorBuilder;";
        }
        if (base instanceof Type.Slice sl) {
            if (!sl.shape().isFixedRank()) {
                return OBJECT_DESC;
            }
            return sl.shape().fixedRank() == 1
                    ? "Lorg/babblelang/runtime/jvm/Slice;"
                    : "Lorg/babblelang/runtime/jvm/NdSlice;";
        }
        if (base instanceof Type.FlagSet) {
            return "Lorg/babblelang/runtime/jvm/BabbleFlagSet;";
        }
        if (base instanceof InstanceType inst) {
            TypeDescriptor desc = inst.descriptor();
            if (desc != null) {
                if (desc.isInterface() && desc.isStaticTopLevel()) {
                    return INTERFACE_PREFIX + desc.id + ";";
                }
                if (!desc.isInterface() && (desc.isStaticTopLevel() || desc.isEnum())) {
                    return CLASS_PREFIX + desc.id + ";";
                }
            }
            return OBJECT_DESC;
        }
        if (base instanceof Type.Array arr) {
            if (!arr.shape().isFixedRank()) {
                return OBJECT_DESC;
            }
            if (arr.shape().fixedRank() >= 2) {
                return "Lorg/babblelang/runtime/jvm/NdArray;";
            }
            if (unwrapAliasesAndNull(arr.element()) instanceof TypeVar) {
                return OBJECT_DESC;
            }
            String elemDesc = encodeArrayElemDescriptor(arr.element(), depth + 1);
            return elemDesc != null ? "[" + elemDesc : "[Ljava/lang/Object;";
        }
        return OBJECT_DESC;
    }

    private static String encodeArrayElemDescriptor(Type elem, int depth) {
        if (elem == null || depth > 16) {
            return OBJECT_DESC;
        }
        Type unwrapped = Type.unrefined(unwrapAliasesOnly(elem));
        if (unwrapped instanceof Type.Simple s && Type.isPrimitiveScalar(s)) {
            return switch (s.name()) {
                case "byte" -> "B";
                case "short" -> "S";
                case "int" -> "I";
                case "long" -> "J";
                case "float16" -> "Lorg/babblelang/runtime/jvm/Float16;";
                case "bfloat16" -> "Lorg/babblelang/runtime/jvm/BFloat16;";
                case "float" -> "F";
                case "double" -> "D";
                case "bool" -> "Z";
                case "char" -> "C";
                default -> OBJECT_DESC;
            };
        }
        // Nullable element arrays (e.g. array of string?) can receive array.of(null) (Object[])
        // via jvmArrayAssignable; keep Object[] so no ClassCastException occurs on Object[].
        if (Type.containsNull(unwrapped)) {
            return OBJECT_DESC;
        }
        return encodeRefDescriptor(unwrapped, depth);
    }

    private static Type unwrapAliasesOnly(Type type) {
        Type cur = type;
        int guard = 0;
        while (cur instanceof Type.TypeAlias ta && guard++ < 16) {
            cur = ta.aliased();
        }
        return cur;
    }

    private static Type unwrapAliasesAndNull(Type type) {
        Type cur = type;
        int guard = 0;
        while (guard++ < 16) {
            Type next = Type.withoutNull(unwrapAliasesOnly(cur));
            if (next == cur) {
                return cur;
            }
            cur = next;
        }
        return cur;
    }

    public static String encodeArrayComponentDescriptor(Type elem) {
        if (elem == null) {
            return OBJECT_DESC;
        }
        Type unwrapped = Type.unrefined(unwrapAliasesOnly(elem));
        if (unwrapped instanceof Type.Simple s && Type.isPrimitiveScalar(s)) {
            if (s == Type.FLOAT16) {
                return "Lorg/babblelang/runtime/jvm/Float16;";
            }
            if (s == Type.BFLOAT16) {
                return "Lorg/babblelang/runtime/jvm/BFloat16;";
            }
            return OBJECT_DESC;
        }
        if (Type.containsNull(unwrapped) || unwrapAliasesAndNull(unwrapped) instanceof TypeVar) {
            return OBJECT_DESC;
        }
        return encodeRefDescriptor(unwrapped);
    }

    public static String encodeParamOrReturn(Type type, PrimitiveKind kind) {
        if (kind != null && kind.isPrimitive()) {
            return primitiveDesc(kind);
        }
        return encodeRefDescriptor(type);
    }

    public static String primitiveDesc(PrimitiveKind kind) {
        if (kind == null) {
            return OBJECT_DESC;
        }
        return switch (kind) {
            case BYTE -> "B";
            case SHORT -> "S";
            case INT -> "I";
            case LONG -> "J";
            case FLOAT16, BFLOAT16 -> "S";
            case FLOAT -> "F";
            case DOUBLE -> "D";
            case BOOL -> "Z";
            case CHAR -> "C";
            case NONE -> OBJECT_DESC;
        };
    }

    public static String[] defaultRefDescs(PrimitiveKind[] kinds) {
        if (kinds == null || kinds.length == 0) {
            return new String[0];
        }
        String[] out = new String[kinds.length];
        for (int i = 0; i < kinds.length; i++) {
            out[i] = primitiveDesc(kinds[i]);
        }
        return out;
    }
}
