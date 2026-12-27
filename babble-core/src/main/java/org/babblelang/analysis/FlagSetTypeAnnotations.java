package org.babblelang.analysis;

import java.util.List;
import org.babblelang.analysis.model.FlagSetLayout;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.types.TypeDisplay;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstType;

/**
 * Type annotation, contextual {@code flagset of E} instantiation, capability checking, and
 * type-inferred {@code flagset(...)} call checking ({@code BIP082-D1}, {@code BIP082-D2}, {@code
 * BIP015-I4}).
 */
final class FlagSetTypeAnnotations {
    private FlagSetTypeAnnotations() {}

    /** Resolves {@code flagset of E} in a type annotation position. */
    static Type instantiateFlagSetType(TypeAnnotations ann, AstType.Simple type, ScopeNode scope) {
        if (type.typeArgs() == null) {
            ann.checker.warn("flagset requires an enum type argument: flagset of E", type);
            return Type.ERROR;
        }
        List<Type> args = ann.resolveTypeArguments(type.typeArgs(), scope);
        if (args.contains(Type.ERROR)) {
            return Type.ERROR;
        }
        if (args.size() != 1) {
            ann.checker.warn(
                    "Wrong number of type arguments for flagset: expected 1, got " + args.size(),
                    type);
            return Type.ERROR;
        }
        AstNode at = TypeAnnotations.typeArgumentNode(type.typeArgs(), 0);
        return validateFlagSetType(ann.checker, args.getFirst(), at);
    }

    /** Resolves {@code flagset of E} in expression position ({@link AstExpr.TypeApply}). */
    static Type applyFlagSetTypeArgs(TypeChecker checker, AstExpr.TypeApply ctx) {
        ScopeNode scope = checker.scopeOf(ctx);
        List<Type> args = checker.annotator.resolveTypeArguments(ctx.typeArgs(), scope);
        if (args.contains(Type.ERROR)) {
            return Type.ERROR;
        }
        if (args.size() != 1) {
            checker.warn(
                    "Wrong number of type arguments for flagset: expected 1, got " + args.size(),
                    ctx.typeArgs());
            return Type.ERROR;
        }
        AstNode at = TypeAnnotations.typeArgumentNode(ctx.typeArgs(), 0);
        Type validated = validateFlagSetType(checker, args.getFirst(), at);
        if (validated instanceof Type.FlagSet fs) {
            return new Type.CoreFlagSet(fs.enumType());
        }
        return Type.ERROR;
    }

    /**
     * Validates that {@code argType} is a concrete Babble enum eligible for {@code flagset of E}.
     */
    static Type validateFlagSetType(TypeChecker checker, Type argType, AstNode at) {
        if (Type.isUnresolved(argType)) {
            return Type.ERROR;
        }
        if (!(argType instanceof InstanceType inst) || !inst.descriptor().isEnum()) {
            checker.warn(
                    "flagset type argument must be a Babble enum: " + TypeDisplay.display(argType),
                    at);
            return Type.ERROR;
        }
        TypeDescriptor desc = inst.descriptor();
        EnumChecker.ensureEnumChecked(checker, desc);
        FlagSetLayout.Validation v = FlagSetLayout.validate(desc);
        if (!v.isValid()) {
            checker.warn(v.error(), at);
            return Type.ERROR;
        }
        return new Type.FlagSet(inst);
    }

    /** Rejects {@code mut} on strictly immutable {@code flagset of E} ({@code BIP082-D1}). */
    static void checkFlagSetCapability(
            TypeAnnotations ann, AstType.CapPrefix prefix, Type resolvedData) {
        if (prefix != null
                && prefix.isMut()
                && Type.withoutNull(resolvedData) instanceof Type.FlagSet) {
            ann.checker.warn("flagset is immutable and cannot be mut: " + resolvedData, prefix);
        }
    }

    /**
     * Checks {@code flagset(e1, e2, ...)} and {@code flagset of E (e1, e2, ...)} constructor calls
     * ({@code BIP082-D2}).
     */
    static Type callCoreFlagSet(
            TypeChecker checker, Type.CoreFlagSet callee, AstExpr.Call ctx, Type expected) {
        List<AstExpr.CallArg> params = ctx.args();
        for (AstExpr.CallArg p : params) {
            if (p.label() != null) {
                checker.warn("flagset does not accept named arguments", p);
                return Type.ERROR;
            }
            if (p.spread()) {
                checker.warn("flagset constructor does not support spread arguments", p);
                return Type.ERROR;
            }
        }
        InstanceType enumType = callee.enumType();
        if (enumType == null) {
            if (params.isEmpty()) {
                Type expUnwrapped = expected != null ? Type.withoutNull(expected) : null;
                if (expUnwrapped instanceof Type.FlagSet expFs) {
                    return expFs;
                }
                checker.warn(
                        "Cannot infer enum type for empty flagset(): write 'flagset of E ()' or '(flagset of E).empty'",
                        ctx);
                return Type.ERROR;
            }
            Type firstType = checker.synth(params.getFirst().value());
            if (Type.isUnresolved(firstType)) {
                for (int i = 1; i < params.size(); i++) {
                    checker.synth(params.get(i).value());
                }
                return Type.ERROR;
            }
            Type validated = validateFlagSetType(checker, firstType, params.getFirst().value());
            if (!(validated instanceof Type.FlagSet fs)) {
                for (int i = 1; i < params.size(); i++) {
                    checker.synth(params.get(i).value());
                }
                return Type.ERROR;
            }
            enumType = fs.enumType();
            for (int i = 1; i < params.size(); i++) {
                AstExpr argExpr = params.get(i).value();
                Type argType = checker.check(argExpr, enumType);
                if (!Type.isUnresolved(argType)) {
                    checker.subsumes(argExpr, argType, enumType);
                }
            }
            return fs;
        }
        // Explicit `flagset of E (...)`: check all args against E.
        for (AstExpr.CallArg p : params) {
            AstExpr argExpr = p.value();
            Type argType = checker.check(argExpr, enumType);
            if (!Type.isUnresolved(argType)) {
                checker.subsumes(argExpr, argType, enumType);
            }
        }
        return new Type.FlagSet(enumType);
    }
}
