package org.babblelang.backend.nativecpp;

import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirVar;

/**
 * Restricted C++17 static type representation for {@code BIP050-I1}.
 *
 * <p>Covers all 8 unboxed scalar primitives, {@code babble::Opt<T>} for nullable scalars, {@code
 * babble::RcStr} for {@code string}/{@code string?}, {@code babble::RcExc} for {@code
 * exception}/{@code exception?}, and {@code babble::Unit} for void/null-only expressions. Reports
 * {@link CppType.Unsupported} cleanly when encountering {@code BIP050-P2+} heap/collection/dynamic
 * constructs so callers surface an actionable diagnostic.
 */
public final class CppTypes {
    private CppTypes() {}

    public sealed interface CppType
            permits CppType.Scalar,
                    CppType.OptScalar,
                    CppType.Str,
                    CppType.Exc,
                    CppType.UnitType,
                    CppType.Unsupported {
        String cppName();

        boolean isTriviallyDestructible();

        String defaultInitExpr();

        record Scalar(PrimitiveKind kind) implements CppType {
            @Override
            public String cppName() {
                return primitiveCppName(kind);
            }

            @Override
            public boolean isTriviallyDestructible() {
                return true;
            }

            @Override
            public String defaultInitExpr() {
                return switch (kind) {
                    case BOOL -> "false";
                    case FLOAT -> "0.0f";
                    case DOUBLE -> "0.0";
                    case CHAR -> "u'\\0'";
                    case LONG -> "static_cast<int64_t>(0)";
                    case BYTE, SHORT, INT -> "0";
                    case NONE -> "babble::Unit{}";
                };
            }
        }

        record OptScalar(PrimitiveKind kind) implements CppType {
            @Override
            public String cppName() {
                return "babble::Opt<" + primitiveCppName(kind) + ">";
            }

            @Override
            public boolean isTriviallyDestructible() {
                return true;
            }

            @Override
            public String defaultInitExpr() {
                return cppName() + "::none()";
            }
        }

        record Str(boolean nullable) implements CppType {
            @Override
            public String cppName() {
                return "babble::RcStr";
            }

            @Override
            public boolean isTriviallyDestructible() {
                return false;
            }

            @Override
            public String defaultInitExpr() {
                return "babble::RcStr()";
            }
        }

        record Exc(boolean nullable) implements CppType {
            @Override
            public String cppName() {
                return "babble::RcExc";
            }

            @Override
            public boolean isTriviallyDestructible() {
                return false;
            }

            @Override
            public String defaultInitExpr() {
                return "babble::RcExc()";
            }
        }

        record UnitType() implements CppType {
            @Override
            public String cppName() {
                return "babble::Unit";
            }

            @Override
            public boolean isTriviallyDestructible() {
                return true;
            }

            @Override
            public String defaultInitExpr() {
                return "babble::Unit{}";
            }
        }

        record Unsupported(String reason) implements CppType {
            @Override
            public String cppName() {
                return "/* unsupported */ babble::Unit";
            }

            @Override
            public boolean isTriviallyDestructible() {
                return true;
            }

            @Override
            public String defaultInitExpr() {
                return "babble::Unit{}";
            }
        }
    }

    public static final CppType UNIT = new CppType.UnitType();
    public static final CppType STR = new CppType.Str(false);
    public static final CppType STR_NULLABLE = new CppType.Str(true);
    public static final CppType EXC = new CppType.Exc(false);

    public static String primitiveCppName(PrimitiveKind kind) {
        return switch (kind) {
            case BYTE -> "int8_t";
            case SHORT -> "int16_t";
            case INT -> "int32_t";
            case LONG -> "int64_t";
            case FLOAT -> "float";
            case DOUBLE -> "double";
            case BOOL -> "bool";
            case CHAR -> "char16_t";
            case NONE -> "babble::Unit";
        };
    }

    public static CppType fromMeta(ExprMeta meta) {
        if (meta == null) {
            return UNIT;
        }
        if (meta.kind() != PrimitiveKind.NONE) {
            return new CppType.Scalar(meta.kind());
        }
        if (meta.stringType()) {
            return meta.nonNull() ? STR : STR_NULLABLE;
        }
        return fromDescriptorAndChecked(meta.checkedType(), null, !meta.nonNull());
    }

    public static CppType fromParam(HirParam param) {
        if (param.kind() != PrimitiveKind.NONE) {
            return new CppType.Scalar(param.kind());
        }
        return fromDescriptorAndChecked(param.checkedType(), param.nominalDescriptor(), true);
    }

    public static CppType fromFunctionReturn(HirFunction fn) {
        if (fn.returnKind() != PrimitiveKind.NONE) {
            return new CppType.Scalar(fn.returnKind());
        }
        String desc = fn.returnNominalDescriptor();
        if (desc == null || desc.isEmpty() || "Ljava/lang/Object;".equals(desc)) {
            // Check return expression meta if available
            if (!fn.body().isEmpty()) {
                ExprMeta lastMeta = fn.body().get(fn.body().size() - 1).meta();
                if (lastMeta != null) {
                    CppType inferred = fromMeta(lastMeta);
                    if (!(inferred instanceof CppType.Unsupported)) {
                        return inferred;
                    }
                }
            }
            return UNIT;
        }
        return fromDescriptorAndChecked(null, desc, true);
    }

    public static CppType fromVar(HirVar v, CppType initType) {
        if (v.primitiveKind() != PrimitiveKind.NONE) {
            return new CppType.Scalar(v.primitiveKind());
        }
        if (initType != null && !(initType instanceof CppType.Unsupported)) {
            return initType;
        }
        return UNIT;
    }

    public static CppType fromDescriptorAndChecked(
            String checkedType, String nominalDesc, boolean allowNull) {
        if (nominalDesc != null && !nominalDesc.isEmpty()) {
            switch (nominalDesc) {
                case "B" -> {
                    return new CppType.Scalar(PrimitiveKind.BYTE);
                }
                case "S" -> {
                    return new CppType.Scalar(PrimitiveKind.SHORT);
                }
                case "I" -> {
                    return new CppType.Scalar(PrimitiveKind.INT);
                }
                case "J" -> {
                    return new CppType.Scalar(PrimitiveKind.LONG);
                }
                case "F" -> {
                    return new CppType.Scalar(PrimitiveKind.FLOAT);
                }
                case "D" -> {
                    return new CppType.Scalar(PrimitiveKind.DOUBLE);
                }
                case "Z" -> {
                    return new CppType.Scalar(PrimitiveKind.BOOL);
                }
                case "C" -> {
                    return new CppType.Scalar(PrimitiveKind.CHAR);
                }
                case "V" -> {
                    return UNIT;
                }
                case "Ljava/lang/String;" -> {
                    return allowNull ? STR_NULLABLE : STR;
                }
                case "Ljava/lang/Byte;" -> {
                    return new CppType.OptScalar(PrimitiveKind.BYTE);
                }
                case "Ljava/lang/Short;" -> {
                    return new CppType.OptScalar(PrimitiveKind.SHORT);
                }
                case "Ljava/lang/Integer;" -> {
                    return new CppType.OptScalar(PrimitiveKind.INT);
                }
                case "Ljava/lang/Long;" -> {
                    return new CppType.OptScalar(PrimitiveKind.LONG);
                }
                case "Ljava/lang/Float;" -> {
                    return new CppType.OptScalar(PrimitiveKind.FLOAT);
                }
                case "Ljava/lang/Double;" -> {
                    return new CppType.OptScalar(PrimitiveKind.DOUBLE);
                }
                case "Ljava/lang/Boolean;" -> {
                    return new CppType.OptScalar(PrimitiveKind.BOOL);
                }
                case "Ljava/lang/Character;" -> {
                    return new CppType.OptScalar(PrimitiveKind.CHAR);
                }
                case "Lorg/babblelang/runtime/jvm/BabbleException;",
                        "Ljava/lang/Throwable;",
                        "Ljava/lang/Exception;",
                        "Ljava/lang/RuntimeException;" -> {
                    return new CppType.Exc(allowNull);
                }
                default -> {}
            }
        }
        if (checkedType != null && !checkedType.isEmpty()) {
            CppType parsed = parseRuntimeTypeDescriptor(checkedType);
            if (parsed != null) {
                return parsed;
            }
        }
        if ("Ljava/lang/Object;".equals(nominalDesc) || nominalDesc == null) {
            return UNIT;
        }
        return new CppType.Unsupported("heap/object descriptor " + nominalDesc + " (BIP050-P2)");
    }

    /**
     * Parses a {@code kind|display|payload} runtime descriptor for P1 scalar/nullable/string types.
     */
    public static CppType parseRuntimeTypeDescriptor(String descriptor) {
        if (descriptor == null || descriptor.isEmpty()) {
            return null;
        }
        int first = descriptor.indexOf('|');
        int last = descriptor.lastIndexOf('|');
        String kind = first < 0 ? descriptor : descriptor.substring(0, first);
        String display =
                (first >= 0 && last > first) ? descriptor.substring(first + 1, last) : descriptor;
        String payload = (first >= 0 && last > first) ? descriptor.substring(last + 1) : "";
        return switch (kind) {
            case "null" -> UNIT;
            case "byte" -> new CppType.Scalar(PrimitiveKind.BYTE);
            case "short" -> new CppType.Scalar(PrimitiveKind.SHORT);
            case "int" -> new CppType.Scalar(PrimitiveKind.INT);
            case "long" -> new CppType.Scalar(PrimitiveKind.LONG);
            case "float" -> new CppType.Scalar(PrimitiveKind.FLOAT);
            case "double" -> new CppType.Scalar(PrimitiveKind.DOUBLE);
            case "bool" -> new CppType.Scalar(PrimitiveKind.BOOL);
            case "char" -> new CppType.Scalar(PrimitiveKind.CHAR);
            case "string" -> STR;
            case "exception" -> EXC;
            case "bounded" -> {
                int colon = payload.indexOf(':');
                String base = colon > 0 ? payload.substring(0, colon) : "int";
                yield parseRuntimeTypeDescriptor(base);
            }
            case "union" -> parseNullableUnion(display, payload);
            case "java" -> {
                if ("java.lang.String".equals(payload)) yield STR_NULLABLE;
                if ("org.babblelang.runtime.jvm.BabbleException".equals(payload)
                        || "java.lang.Throwable".equals(payload)
                        || "java.lang.ArithmeticException".equals(payload)) {
                    yield new CppType.Exc(true);
                }
                yield new CppType.Unsupported("type '" + display + "' (BIP050-P2)");
            }
            default -> new CppType.Unsupported("type '" + display + "' (BIP050-P2)");
        };
    }

    private static CppType parseNullableUnion(String display, String payload) {
        String[] parts = payload.split(",", -1);
        if (parts.length == 2) {
            String a = decodeDesc(parts[0]);
            String b = decodeDesc(parts[1]);
            String nonNullPart = null;
            if (a.startsWith("null|") || "null".equals(a)) {
                nonNullPart = b;
            } else if (b.startsWith("null|") || "null".equals(b)) {
                nonNullPart = a;
            }
            if (nonNullPart != null) {
                CppType inner = parseRuntimeTypeDescriptor(nonNullPart);
                if (inner instanceof CppType.Scalar sc) {
                    return new CppType.OptScalar(sc.kind());
                }
                if (inner instanceof CppType.Str) {
                    return STR_NULLABLE;
                }
                if (inner instanceof CppType.Exc) {
                    return new CppType.Exc(true);
                }
            }
        }
        return new CppType.Unsupported("union type '" + display + "' (BIP050-P2)");
    }

    private static String decodeDesc(String component) {
        StringBuilder sb = new StringBuilder(component.length());
        for (int i = 0; i < component.length(); i++) {
            char c = component.charAt(i);
            if (c == '%' && i + 2 < component.length()) {
                String hex = component.substring(i + 1, i + 3);
                switch (hex) {
                    case "25" -> {
                        sb.append('%');
                        i += 2;
                        continue;
                    }
                    case "2C" -> {
                        sb.append(',');
                        i += 2;
                        continue;
                    }
                    case "7C" -> {
                        sb.append('|');
                        i += 2;
                        continue;
                    }
                    default -> {}
                }
            }
            sb.append(c);
        }
        return sb.toString();
    }

    /**
     * Widens a scalar {@code CppType} to its nullable counterpart when joining with {@code null}.
     */
    public static CppType makeNullable(CppType type) {
        if (type instanceof CppType.Scalar sc) {
            return new CppType.OptScalar(sc.kind());
        }
        if (type instanceof CppType.Str) {
            return STR_NULLABLE;
        }
        if (type instanceof CppType.Exc) {
            return new CppType.Exc(true);
        }
        return type;
    }
}
