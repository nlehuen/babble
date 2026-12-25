package org.babblelang.analysis;

import java.util.List;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.model.FlagSetLayout;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.parser.BabbleParser;

/**
 * Type annotation, contextual {@code flagset of E} instantiation, capability checking, and
 * type-inferred {@code flagset(...)} call checking ({@code BIP082-D1}, {@code BIP082-D2}).
 */
final class FlagSetTypeAnnotations {
    private FlagSetTypeAnnotations() {}

    /** Resolves {@code flagset of E} in a type annotation position. */
    static Type instantiateFlagSetType(
            TypeAnnotations ann, BabbleParser.SimpleTypeContext type, ScopeNode scope) {
        if (type.OF() == null) {
            ann.checker.warn("flagset requires an enum type argument: flagset of E", type);
            return Type.ERROR;
        }
        List<Type> args = ann.resolveTypeArguments(type.typeArguments(), scope);
        if (args.contains(Type.ERROR)) {
            return Type.ERROR;
        }
        if (args.size() != 1) {
            ann.checker.warn(
                    "Wrong number of type arguments for flagset: expected 1, got " + args.size(),
                    type);
            return Type.ERROR;
        }
        ParserRuleContext at = TypeAnnotations.typeArgumentNode(type.typeArguments(), 0);
        return validateFlagSetType(ann.checker, args.get(0), at);
    }

    /** Resolves {@code flagset of E} in expression position ({@code TypeApplyContext}). */
    static Type applyFlagSetTypeArgs(TypeChecker checker, BabbleParser.TypeApplyContext ctx) {
        ScopeNode scope = checker.scopeOf(ctx);
        List<Type> args = checker.annotator.resolveTypeArguments(ctx.typeArguments(), scope);
        if (args.contains(Type.ERROR)) {
            return Type.ERROR;
        }
        if (args.size() != 1) {
            checker.warn(
                    "Wrong number of type arguments for flagset: expected 1, got " + args.size(),
                    ctx.typeArguments());
            return Type.ERROR;
        }
        ParserRuleContext at = TypeAnnotations.typeArgumentNode(ctx.typeArguments(), 0);
        Type validated = validateFlagSetType(checker, args.get(0), at);
        if (validated instanceof Type.FlagSet fs) {
            return new Type.CoreFlagSet(fs.enumType());
        }
        return Type.ERROR;
    }

    /**
     * Validates that {@code argType} is a concrete Babble enum eligible for {@code flagset of E}.
     */
    static Type validateFlagSetType(TypeChecker checker, Type argType, ParserRuleContext at) {
        if (TypeChecker.isUnresolved(argType)) {
            return Type.ERROR;
        }
        if (!(argType instanceof Type.Instance inst) || !inst.descriptor().isEnum()) {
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
            TypeAnnotations ann, BabbleParser.CapPrefixContext prefix, Type resolvedData) {
        if (prefix != null
                && prefix.MUT() != null
                && Type.withoutNull(resolvedData) instanceof Type.FlagSet) {
            ann.checker.warn("flagset is immutable and cannot be mut: " + resolvedData, prefix);
        }
    }

    /**
     * Checks {@code flagset(e1, e2, ...)} and {@code flagset of E (e1, e2, ...)} constructor calls
     * ({@code BIP082-D2}).
     */
    static Type callCoreFlagSet(
            TypeChecker checker,
            Type.CoreFlagSet callee,
            BabbleParser.CallContext ctx,
            Type expected) {
        List<BabbleParser.CallParameterContext> params =
                ctx.callParameters() == null ? List.of() : ctx.callParameters().callParameter();
        for (BabbleParser.CallParameterContext p : params) {
            if (p.memberName() != null) {
                checker.warn("flagset does not accept named arguments", p);
                return Type.ERROR;
            }
            if (p.spread != null) {
                checker.warn("flagset constructor does not support spread arguments", p);
                return Type.ERROR;
            }
        }
        Type.Instance enumType = callee.enumType();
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
            Type firstType = checker.synth(params.get(0).expression());
            if (TypeChecker.isUnresolved(firstType)) {
                for (int i = 1; i < params.size(); i++) {
                    checker.synth(params.get(i).expression());
                }
                return Type.ERROR;
            }
            Type validated = validateFlagSetType(checker, firstType, params.get(0).expression());
            if (!(validated instanceof Type.FlagSet fs)) {
                for (int i = 1; i < params.size(); i++) {
                    checker.synth(params.get(i).expression());
                }
                return Type.ERROR;
            }
            enumType = fs.enumType();
            for (int i = 1; i < params.size(); i++) {
                BabbleParser.ExpressionContext argExpr = params.get(i).expression();
                Type argType = checker.check(argExpr, enumType);
                if (!TypeChecker.isUnresolved(argType)) {
                    checker.subsumes(argExpr, argType, enumType);
                }
            }
            return fs;
        }
        // Explicit `flagset of E (...)`: check all args against E.
        for (BabbleParser.CallParameterContext p : params) {
            BabbleParser.ExpressionContext argExpr = p.expression();
            Type argType = checker.check(argExpr, enumType);
            if (!TypeChecker.isUnresolved(argType)) {
                checker.subsumes(argExpr, argType, enumType);
            }
        }
        return new Type.FlagSet(enumType);
    }
}
