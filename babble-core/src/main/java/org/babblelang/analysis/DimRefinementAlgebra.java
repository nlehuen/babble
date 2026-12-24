package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.QualType;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.parser.BabbleParser;

/**
 * Parses and checks named {@code dim}-field type refinements ({@code ModelConfig of (hiddenDim =
 * 4096)}, {@code Box of (float, D = 4096)}) across annotations, subtyping, and runtime {@code
 * is}/{@code as} narrowing ({@code BIP079-D3}), plus dependent function type resolution ({@code
 * BIP079-D4}).
 */
final class DimRefinementAlgebra {
    private DimRefinementAlgebra() {}

    /** Resolves a {@code FunctionTypeContext} with dependent parameter paths in scope. */
    static Type.Function resolveFunctionType(
            TypeAnnotations ann, BabbleParser.FunctionTypeContext function, ScopeNode scope) {
        List<Type.TypeVar> tparams = ann.typeVarsOf(function, scope);
        boolean interfaceMethod = TypeAnnotations.isDirectInterfaceMethodType(function, scope);
        EffectSet effs =
                ann.checker.effectModifiers != null
                        ? ann.checker
                                .effectModifiers
                                .parseFunctionTypePrefix(
                                        function, interfaceMethod, ann.checker.checkingEffects)
                                .toEffectSet()
                        : EffectSet.EMPTY;
        ann.checker.pathDims.pushDepFnParams();
        List<Type.Parameter> fnParams;
        QualType retQt;
        try {
            fnParams = ann.functionTypeParameters(function.fnTypeParameters(), scope);
            retQt =
                    function.type() != null
                            ? ann.qualAnnotation(function.type(), scope, Capability.Position.RETURN)
                            : new QualType(Type.NULLABLE_ANY, Capability.CONST_BORROWED);
        } finally {
            ann.checker.pathDims.popDepFnParams();
        }
        return new Type.Function(
                tparams,
                fnParams,
                retQt.type(),
                retQt.capability(),
                effs,
                TypeAnnotations.resolveForwardedParams(function.effectPrefix(), fnParams),
                TypeAnnotations.resolveCapturedCallings(function.effectPrefix(), fnParams).keySet(),
                ann.dimConstraintsOf(function));
    }

    /**
     * Whether {@code simple} has an {@code of (...)} clause containing only named dim refinements.
     */
    static boolean isPureDimRefinement(BabbleParser.SimpleTypeContext simple) {
        BabbleParser.TypeArgumentsContext ta = simple.typeArguments();
        if (ta == null || ta.typeArg().isEmpty()) {
            return false;
        }
        for (BabbleParser.TypeArgContext arg : ta.typeArg()) {
            if (!(arg instanceof BabbleParser.NamedDimRefinementArgContext)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Instantiates a Babble {@code record}, {@code class}, or {@code interface} type that may carry
     * named {@code field = dimExpr} refinements (optionally alongside positional type arguments).
     */
    static Type instantiateWithRefinements(
            TypeAnnotations ann,
            TypeDescriptor node,
            BabbleParser.SimpleTypeContext simple,
            ScopeNode scope,
            boolean allowRaw) {
        BabbleParser.TypeArgumentsContext ta = simple.typeArguments();
        if (ta == null || ta.typeArg().isEmpty()) {
            return null; // Caller handles standard non-refinement path
        }
        boolean hasRefinement = false;
        for (BabbleParser.TypeArgContext arg : ta.typeArg()) {
            if (arg instanceof BabbleParser.NamedDimRefinementArgContext) {
                hasRefinement = true;
                break;
            }
        }
        if (!hasRefinement) {
            return null; // Fast path: delegate to existing TypeAnnotations logic
        }
        List<Type> posArgs = new ArrayList<>();
        List<Capability> posCaps = new ArrayList<>();
        Map<String, DimExpr> refinements = new LinkedHashMap<>();
        boolean sawRefinement = false;
        for (BabbleParser.TypeArgContext arg : ta.typeArg()) {
            if (arg instanceof BabbleParser.NamedDimRefinementArgContext refArg) {
                sawRefinement = true;
                String fieldName = refArg.name.getText();
                if (refinements.containsKey(fieldName)) {
                    ann.checker.warn("Duplicate dim refinement for field: " + fieldName, refArg);
                    return Type.ERROR;
                }
                TypeDescriptor.Member m = MemberTypes.findDescriptorMember(node, fieldName);
                if (m == null) {
                    ann.checker.warn(
                            "No such field for dim refinement on " + node.name + ": " + fieldName,
                            refArg);
                    return Type.ERROR;
                }
                if (m.isMutable() || m.isMethod()) {
                    ann.checker.warn(
                            "Dim refinement requires an immutable def field of type dim: "
                                    + fieldName,
                            refArg);
                    return Type.ERROR;
                }
                Type fieldType = ann.checker.pathDims.memberDeclaredTypeQuick(node, m, Map.of());
                if (fieldType != null && !Type.isDimCompatible(fieldType)) {
                    ann.checker.warn(
                            "Dim refinement field '"
                                    + fieldName
                                    + "' must have dim (int(>= 0)) type, got "
                                    + fieldType,
                            refArg);
                    return Type.ERROR;
                }
                DimExpr dim =
                        TensorTypeAnnotations.resolveDimExpr(
                                ann, refArg.dimExpr(), scope, List.of());
                if (dim == null) {
                    return Type.ERROR;
                }
                refinements.put(fieldName, DimAlgebra.simplify(dim));
            } else {
                if (sawRefinement) {
                    ann.checker.warn(
                            "Positional type arguments must come before named dim refinements",
                            arg);
                    return Type.ERROR;
                }
                Type resolved = TupleTypeAnnotations.resolveTypeArg(ann, arg, scope);
                if (resolved == Type.ERROR) {
                    return Type.ERROR;
                }
                posArgs.add(resolved);
                posCaps.add(resolveArgCap(ann, arg, scope));
            }
        }
        int expected = node.typeParameters.size();
        if (posArgs.size() != expected) {
            if (allowRaw && posArgs.isEmpty() && expected > 0) {
                return ((Type.Instance) TypeAnnotations.rawInstance(node))
                        .withDimRefinements(refinements);
            }
            ann.checker.warn(
                    "Wrong number of type arguments: expected "
                            + expected
                            + ", got "
                            + posArgs.size(),
                    simple);
            return Type.ERROR;
        }
        if (!posArgs.isEmpty()) {
            if (!TupleTypeAnnotations.checkTypeParamBounds(
                    ann, ann.typeVarsOf(node), posArgs, simple)) {
                return Type.ERROR;
            }
            JavaTypeBridge.BadJavaArrayTypeArg badArr =
                    ann.checkBabbleNodeArrayTypeArgs(node, posArgs);
            if (badArr != null) {
                ann.checker.warn(badArr.message(), simple);
                return Type.ERROR;
            }
        }
        return new Type.Instance(node, posArgs, posCaps, refinements);
    }

    private static Capability resolveArgCap(
            TypeAnnotations ann, BabbleParser.TypeArgContext arg, ScopeNode scope) {
        BabbleParser.TypeContext tc =
                arg instanceof BabbleParser.TypeOrDimRefArgContext tr ? tr.type() : null;
        return tc != null
                ? ann.resolvePrefixOrAliasCap(
                        tc.capPrefix(),
                        TypeAnnotations.singleSimpleType(tc),
                        scope,
                        Capability.Position.STORED,
                        tc)
                : Capability.CONST_SHARED;
    }

    /**
     * Checks whether {@code sub}'s {@code dimRefinements} satisfy all {@code dimRefinements}
     * required by {@code target} ({@code BIP079-D3}).
     */
    static boolean refinementsSatisfy(
            TypeAlgebra algebra, ConstraintStore store, Type.Instance sub, Type.Instance target) {
        if (target.dimRefinements().isEmpty()) {
            return true;
        }
        List<DimConstraint> active = algebra.activeDimConstraints();
        for (Map.Entry<String, DimExpr> req : target.dimRefinements().entrySet()) {
            DimExpr targetDim = req.getValue();
            DimExpr actualDim = sub.dimRefinements().get(req.getKey());
            if (actualDim == null) {
                return false;
            }
            if (store != null) {
                if (!TensorCallSolver.relateDimArg(
                        algebra,
                        store,
                        new Type.DimArg(actualDim, null),
                        new Type.DimArg(targetDim, null))) {
                    return false;
                }
            } else if (!DimAlgebra.areEquivalent(actualDim, targetDim, active)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Joins two {@link Type.Instance}s with identical nominal type/args by intersecting
     * refinements.
     */
    static Type.Instance joinInstanceRefinements(
            TypeAlgebra algebra, Type.Instance a, Type.Instance b) {
        if (a.descriptor() != b.descriptor()
                || !a.typeArguments().equals(b.typeArguments())
                || !a.typeArgCapabilities().equals(b.typeArgCapabilities())) {
            return null;
        }
        if (a.dimRefinements().isEmpty() && b.dimRefinements().isEmpty()) {
            return null;
        }
        Map<String, DimExpr> common = new LinkedHashMap<>();
        List<DimConstraint> active = algebra.activeDimConstraints();
        for (Map.Entry<String, DimExpr> e : a.dimRefinements().entrySet()) {
            DimExpr other = b.dimRefinements().get(e.getKey());
            if (other != null && DimAlgebra.areEquivalent(e.getValue(), other, active)) {
                common.put(e.getKey(), e.getValue());
            }
        }
        return new Type.Instance(
                a.descriptor(), a.typeArguments(), a.typeArgCapabilities(), common);
    }

    /**
     * Strips refinements when widening an inferred constructor result into an unannotated mutable
     * {@code var} binding so subsequent assignments of other instances of the same class work
     * cleanly ({@code BIP079-D3}).
     */
    static Type stripRefinementsForMutableVar(Type type) {
        if (type instanceof Type.Instance inst && !inst.dimRefinements().isEmpty()) {
            return inst.withoutDimRefinements();
        }
        return type;
    }
}
