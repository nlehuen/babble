package org.babblelang.analysis;

import java.util.List;
import java.util.Set;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.FlagSetLayout;
import org.babblelang.analysis.model.Type;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;

/**
 * Built-in static and instance member types, operator rules, and effect signatures for {@code
 * flagset of E} ({@code BIP082-D2}, {@code BIP082-D3}, {@code BIP082-D4}, {@code BIP015-I4}).
 */
final class FlagSetMemberTypes {
    private FlagSetMemberTypes() {}

    static final EffectSet PURE_NOTHROW_TERMINATING = EnumChecker.PURE_NOTHROW_TERMINATING;

    /**
     * Members of {@code (flagset of E)} factory values: {@code empty}, {@code all}, {@code of},
     * {@code fromBits}, {@code fromBitsTruncating}.
     */
    static Type coreFlagSetMember(
            Type.CoreFlagSet cf, String name, TypeChecker checker, AstNode at) {
        if (cf.enumType() == null) {
            checker.warn(
                    "flagset requires an enum type argument: write (flagset of E)." + name, at);
            return Type.ERROR;
        }
        Type.Instance enumType = cf.enumType();
        Type.FlagSet fsType = new Type.FlagSet(enumType);
        FlagSetLayout layout = fsType.layout();
        Type bitsType = layout != null ? layout.bitsType() : Type.INT;
        return switch (name) {
            case "empty", "all" -> fsType;
            case "of" ->
                    new Type.Function(
                            List.of(),
                            List.of(
                                    new Type.Parameter(
                                            "flags",
                                            enumType,
                                            false,
                                            false,
                                            true,
                                            false,
                                            Capability.CONST_SHARED)),
                            fsType,
                            Capability.CONST_SHARED,
                            PURE_NOTHROW_TERMINATING,
                            Set.of(),
                            Set.of());
            case "fromBits" ->
                    new Type.Function(
                            List.of(),
                            List.of(
                                    new Type.Parameter(
                                            "bits",
                                            bitsType,
                                            false,
                                            false,
                                            false,
                                            false,
                                            Capability.CONST_SHARED)),
                            Type.union(fsType, Type.NULL),
                            Capability.CONST_SHARED,
                            PURE_NOTHROW_TERMINATING,
                            Set.of(),
                            Set.of());
            case "fromBitsTruncating" ->
                    new Type.Function(
                            List.of(),
                            List.of(
                                    new Type.Parameter(
                                            "bits",
                                            bitsType,
                                            false,
                                            false,
                                            false,
                                            false,
                                            Capability.CONST_SHARED)),
                            fsType,
                            Capability.CONST_SHARED,
                            PURE_NOTHROW_TERMINATING,
                            Set.of(),
                            Set.of());
            default -> {
                checker.warn("No such member in " + cf + ": " + name, at);
                yield Type.ERROR;
            }
        };
    }

    /** Instance properties and methods on {@code flagset of E}. */
    static Type flagSetMember(Type.FlagSet fs, String name) {
        Type.Instance enumType = fs.enumType();
        FlagSetLayout layout = fs.layout();
        return switch (name) {
            case "bits" -> layout != null ? layout.boundedBitsType() : Type.INT;
            case "has" ->
                    new Type.Function(
                            List.of(),
                            List.of(
                                    new Type.Parameter(
                                            "flag",
                                            enumType,
                                            false,
                                            false,
                                            false,
                                            false,
                                            Capability.CONST_SHARED)),
                            Type.BOOL,
                            Capability.CONST_SHARED,
                            PURE_NOTHROW_TERMINATING,
                            Set.of(),
                            Set.of());
            case "hasAll", "hasAny" ->
                    new Type.Function(
                            List.of(),
                            List.of(
                                    new Type.Parameter(
                                            "other",
                                            fs,
                                            false,
                                            false,
                                            false,
                                            false,
                                            Capability.CONST_SHARED)),
                            Type.BOOL,
                            Capability.CONST_SHARED,
                            PURE_NOTHROW_TERMINATING,
                            Set.of(),
                            Set.of());
            case "with", "without" ->
                    new Type.Function(
                            List.of(),
                            List.of(
                                    new Type.Parameter(
                                            "flag",
                                            enumType,
                                            false,
                                            false,
                                            false,
                                            false,
                                            Capability.CONST_SHARED)),
                            fs,
                            Capability.CONST_SHARED,
                            PURE_NOTHROW_TERMINATING,
                            Set.of(),
                            Set.of());
            case "isEmpty" ->
                    new Type.Function(
                            List.of(),
                            List.of(),
                            Type.BOOL,
                            Capability.CONST_SHARED,
                            PURE_NOTHROW_TERMINATING,
                            Set.of(),
                            Set.of());
            case "size" ->
                    new Type.Function(
                            List.of(),
                            List.of(),
                            layout != null ? layout.sizeType() : Type.NONNEG_INT,
                            Capability.CONST_SHARED,
                            PURE_NOTHROW_TERMINATING,
                            Set.of(),
                            Set.of());
            case "toString" ->
                    new Type.Function(
                            List.of(),
                            List.of(),
                            Type.STRING,
                            Capability.CONST_SHARED,
                            PURE_NOTHROW_TERMINATING,
                            Set.of(),
                            Set.of());
            case "hashCode" ->
                    new Type.Function(
                            List.of(),
                            List.of(),
                            Type.INT,
                            Capability.CONST_SHARED,
                            PURE_NOTHROW_TERMINATING,
                            Set.of(),
                            Set.of());
            case "equals" ->
                    new Type.Function(
                            List.of(),
                            List.of(
                                    new Type.Parameter(
                                            "other",
                                            Type.NULLABLE_ANY,
                                            false,
                                            false,
                                            false,
                                            false,
                                            Capability.CONST_BORROWED)),
                            Type.BOOL,
                            Capability.CONST_SHARED,
                            PURE_NOTHROW_TERMINATING,
                            Set.of(),
                            Set.of());
            default -> null;
        };
    }

    /**
     * Checks {@code |}, {@code &}, {@code ^} when either operand is a {@link Type.FlagSet} (or when
     * both operands are bare Babble enums, providing a clear {@code BIP082-Q3} diagnostic). Returns
     * {@code null} when neither operand involves flagsets or bare enums.
     */
    static Type binaryBitwiseResult(
            TypeChecker checker, AstExpr.BinaryOp op, Type left, Type right, AstNode ctx) {
        if (op != AstExpr.BinaryOp.BIT_OR
                && op != AstExpr.BinaryOp.BIT_AND
                && op != AstExpr.BinaryOp.BIT_XOR) {
            return null;
        }
        if (left instanceof Type.FlagSet lf) {
            if (right == Type.ERROR || right == Type.NOTHING) {
                return right == Type.NOTHING ? lf : Type.ERROR;
            }
            if (right instanceof Type.FlagSet rf) {
                if (lf.enumDescriptor() == rf.enumDescriptor()) {
                    return lf;
                }
                checker.warn("Cannot combine " + lf + " and " + rf, ctx);
                return Type.ERROR;
            }
            if (right instanceof Type.Instance ri && ri.descriptor() == lf.enumDescriptor()) {
                return lf;
            }
            checker.warn("Cannot combine " + lf + " with " + TypeDisplay.display(right), ctx);
            return Type.ERROR;
        }
        if (right instanceof Type.FlagSet rf) {
            if (left == Type.ERROR || left == Type.NOTHING) {
                return left == Type.NOTHING ? rf : Type.ERROR;
            }
            if (left instanceof Type.Instance li && li.descriptor() == rf.enumDescriptor()) {
                return rf;
            }
            checker.warn("Cannot combine " + TypeDisplay.display(left) + " with " + rf, ctx);
            return Type.ERROR;
        }
        // BIP082-Q3: explicit rejection of bitwise ops on bare enum constants with helpful
        // guidance.
        if (left instanceof Type.Instance li
                && li.descriptor().isEnum()
                && right instanceof Type.Instance ri
                && ri.descriptor().isEnum()) {
            checker.warn(
                    "Bitwise operators cannot be applied to bare enum constants; use flagset(...) instead",
                    ctx);
            return Type.ERROR;
        }
        return null;
    }
}
