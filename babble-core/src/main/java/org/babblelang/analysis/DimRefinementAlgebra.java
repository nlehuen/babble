package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.QualType;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.types.ConstraintStore;
import org.babblelang.analysis.types.DimAlgebra;
import org.babblelang.analysis.types.JavaTypeBridge;
import org.babblelang.analysis.types.TensorTypeAlgebra;
import org.babblelang.analysis.types.TypeAlgebra;
import org.babblelang.ast.AstType;

/**
 * Parses and checks named {@code dim}-field type refinements ({@code ModelConfig of (hiddenDim =
 * 4096)}, {@code Box of (float, D = 4096)}) across annotations, subtyping, and runtime {@code
 * is}/{@code as} narrowing ({@code BIP079-D3}), plus dependent function type resolution ({@code
 * BIP079-D4}, {@code BIP015-I4}).
 */
final class DimRefinementAlgebra {
    private DimRefinementAlgebra() {}

    /** Resolves an {@link AstType.Function} with dependent parameter paths in scope. */
    static FunctionType resolveFunctionType(
            TypeAnnotations ann, AstType.Function function, ScopeNode scope) {
        List<TypeVar> tparams = ann.typeVarsOf(function, scope);
        boolean interfaceMethod = ann.isDirectInterfaceMethodType(function, scope);
        EffectSet effs =
                ann.checker.effectModifiers != null
                        ? ann.checker
                                .effectModifiers
                                .parseFunctionTypePrefix(
                                        function, interfaceMethod, ann.checker.checkingEffects)
                                .toEffectSet()
                        : EffectSet.EMPTY;
        ann.checker.pathDims.pushDepFnParams();
        List<CallableParam> fnParams;
        QualType retQt;
        try {
            fnParams = ann.functionTypeParameters(function.params(), scope);
            retQt =
                    function.returnType() != null
                            ? ann.qualAnnotation(
                                    function.returnType(), scope, Capability.Position.RETURN)
                            : new QualType(Type.NULLABLE_ANY, Capability.CONST_BORROWED);
        } finally {
            ann.checker.pathDims.popDepFnParams();
        }
        return new FunctionType(
                tparams,
                fnParams,
                retQt.type(),
                retQt.capability(),
                effs,
                TypeAnnotations.resolveForwardedParams(function.effects(), fnParams),
                ann.resolveCapturedCallings(function.effects(), fnParams).keySet(),
                ann.dimConstraintsOf(function));
    }

    /**
     * Whether {@code simple} has an {@code of (...)} clause containing only named dim refinements.
     */
    static boolean isPureDimRefinement(AstType.Simple simple) {
        AstType.TypeArgs ta = simple.typeArgs();
        if (ta == null || ta.args().isEmpty()) {
            return false;
        }
        for (AstType.TypeArg arg : ta.args()) {
            if (!(arg instanceof AstType.TypeArg.NamedDimRefinement)) {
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
            AstType.Simple simple,
            ScopeNode scope,
            boolean allowRaw) {
        AstType.TypeArgs ta = simple.typeArgs();
        if (ta == null || ta.args().isEmpty()) {
            return null; // Caller handles standard non-refinement path
        }
        boolean hasRefinement = false;
        for (AstType.TypeArg arg : ta.args()) {
            if (arg instanceof AstType.TypeArg.NamedDimRefinement) {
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
        for (AstType.TypeArg arg : ta.args()) {
            if (arg instanceof AstType.TypeArg.NamedDimRefinement refArg) {
                sawRefinement = true;
                String fieldName = refArg.name();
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
                        TensorTypeAnnotations.resolveDimExpr(ann, refArg.dim(), scope, List.of());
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
                return TypeAnnotations.rawInstance(node).withDimRefinements(refinements);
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
        return new InstanceType(node, posArgs, posCaps, refinements);
    }

    private static Capability resolveArgCap(
            TypeAnnotations ann, AstType.TypeArg arg, ScopeNode scope) {
        AstType tc = arg instanceof AstType.TypeArg.TypeOrDimRef tr ? tr.type() : null;
        return tc != null
                ? ann.resolvePrefixOrAliasCap(
                        ScopeAnalysis.capPrefixOf(tc),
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
            TypeAlgebra algebra, ConstraintStore store, InstanceType sub, InstanceType target) {
        return TensorTypeAlgebra.refinementsSatisfy(algebra, store, sub, target);
    }

    static InstanceType joinInstanceRefinements(
            TypeAlgebra algebra, InstanceType a, InstanceType b) {
        return TensorTypeAlgebra.joinInstanceRefinements(algebra, a, b);
    }

    static Type stripRefinementsForMutableVar(Type type) {
        return TensorTypeAlgebra.stripRefinementsForMutableVar(type);
    }
}
