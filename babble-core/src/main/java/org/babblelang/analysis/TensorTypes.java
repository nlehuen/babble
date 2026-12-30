package org.babblelang.analysis;

import java.util.List;
import java.util.Set;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.types.DimAlgebra;
import org.babblelang.analysis.types.TensorTypeAlgebra;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstText;
import org.babblelang.ast.AstType;
import org.babblelang.effects.Effect;

/**
 * Member lookup and explicit {@code of (...)} method type application for {@link Type.Tensor},
 * {@link Type.CoreTensor}, unapplied {@code tensor}, and {@link Type.TensorBuilder} ({@code
 * BIP033-I2}–{@code P4}, {@code BIP015-I4}).
 */
final class TensorTypes {
    static final EffectSet PURE_NOTHROW =
            EffectSet.ofInferred(
                    java.util.EnumSet.of(
                            Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC, Effect.NOTHROW),
                    false,
                    true,
                    false,
                    true);

    static final EffectSet PURE_MAY_THROW =
            EffectSet.ofInferred(
                    java.util.EnumSet.of(Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC),
                    false,
                    true,
                    false,
                    true);

    private static final Set<String> TENSOR_INSTANCE_METHODS =
            Set.of(
                    // Metadata
                    "rank",
                    "size",
                    "shape",
                    "dim",
                    "dtype",
                    "isContiguous",
                    // Views
                    "flatten",
                    "transpose",
                    "permute",
                    "unsqueeze",
                    "squeeze",
                    "slice",
                    "sliceAxis",
                    "select",
                    "index",
                    "unfold",
                    // Readout & structural updates
                    "at",
                    "get",
                    "item",
                    "contiguous",
                    "asSlice",
                    "toArray",
                    "toList",
                    "copyTo",
                    "repeatInterleave",
                    "sliceUpdate",
                    "withDims",
                    // Math ufuncs
                    "exp",
                    "log",
                    "sqrt",
                    "rsqrt",
                    "abs",
                    "sin",
                    "cos",
                    "tanh",
                    "gelu",
                    "sigmoid",
                    "silu",
                    "sign",
                    "clamp",
                    // Elementwise comparisons & binary methods
                    "eq",
                    "ne",
                    "lt",
                    "le",
                    "gt",
                    "ge",
                    "pow",
                    // Reductions & selection
                    "sum",
                    "mean",
                    "max",
                    "min",
                    "prod",
                    "argmax",
                    "topk",
                    "gather",
                    "scatterAdd",
                    // Contractions
                    "matmul",
                    "matmulIndexed",
                    "dot",
                    "dotScalar");

    private static final Set<String> CORE_TENSOR_FACTORIES =
            Set.of(
                    "zeros",
                    "ones",
                    "eye",
                    "full",
                    "of",
                    "rand",
                    "fromArray",
                    "fromUnique",
                    "fromMmap",
                    "builder");

    private static final Set<String> UNAPPLIED_TENSOR_STATICS =
            Set.of(
                    "zeros",
                    "ones",
                    "eye",
                    "full",
                    "of",
                    "arange",
                    "rand",
                    "fromArray",
                    "fromUnique",
                    "fromMmap",
                    "builder",
                    "concat",
                    "stack",
                    "where",
                    "einsum",
                    "contract");

    private static final Set<String> BUILDER_METHODS = Set.of("set", "fill", "build", "shape");

    private TensorTypes() {}

    /** Resolves member access on a {@link Type.Tensor} value. */
    static Type tensorMember(Type.Tensor tensor, String name) {
        if ("toString".equals(name)) {
            return new FunctionType(List.of(), Type.STRING, PURE_NOTHROW);
        }
        if ("hashCode".equals(name)) {
            return new FunctionType(List.of(), Type.INT, PURE_NOTHROW);
        }
        if ("equals".equals(name)) {
            return new FunctionType(
                    List.of(new CallableParam("other", Type.NULLABLE_ANY, false)),
                    Type.BOOL,
                    PURE_NOTHROW);
        }
        if (TENSOR_INSTANCE_METHODS.contains(name)) {
            return new Type.TensorMethod(tensor, name, null, null);
        }
        return null;
    }

    /** Resolves member access on an applied {@code (tensor of (T, ...))} factory value. */
    static Type coreTensorMember(Type.CoreTensor ct, String name) {
        if (CORE_TENSOR_FACTORIES.contains(name)) {
            return new Type.TensorMethod(ct, name, ct.shape(), ct.element());
        }
        return null;
    }

    /** Resolves static member access on unapplied {@code tensor}. */
    static Type unappliedTensorMember(Type.CoreCollection cc, String name) {
        if (UNAPPLIED_TENSOR_STATICS.contains(name)) {
            return new Type.TensorMethod(cc, name, null, null);
        }
        return null;
    }

    /** Resolves member access on a {@link Type.TensorBuilder} value. */
    static Type builderMember(Type.TensorBuilder tb, String name) {
        if ("toString".equals(name)) {
            return new FunctionType(List.of(), Type.STRING, PURE_NOTHROW);
        }
        if (BUILDER_METHODS.contains(name)) {
            return new Type.TensorMethod(tb, name, tb.shape(), tb.element());
        }
        return null;
    }

    /**
     * Resolves shape/type-parameterized method application on a {@link Type.Tensor}: {@code
     * x.relabel of (...) ()}, {@code x.reshape of (...) ()}, {@code x.broadcast of (...) ()},
     * {@code x.cast of U ()}, and {@code x.matmulAccum of Acc (w)}.
     */
    static Type applyTensorMethodTypes(
            TypeChecker checker,
            Type.Tensor receiver,
            String methodName,
            AstType.TypeArgs ta,
            AstNode site) {
        ScopeNode scope = checker.scopeOf(site);
        if ("cast".equals(methodName)
                || "matmulAccum".equals(methodName)
                || "matmulIndexed".equals(methodName)) {
            List<Type> args = checker.annotator.resolveTypeArguments(ta, scope);
            if (args.size() != 1) {
                checker.warn(
                        "Wrong number of type arguments for "
                                + methodName
                                + ": expected 1, got "
                                + args.size(),
                        ta);
                return Type.ERROR;
            }
            Type targetDType = args.getFirst();
            if (targetDType == Type.ERROR) {
                return Type.ERROR;
            }
            if (!TensorShape.isValidTensorDType(targetDType)) {
                checker.warn("Invalid tensor dtype: " + targetDType, ta);
                return Type.ERROR;
            }
            return new Type.TensorMethod(receiver, methodName, null, targetDType);
        }
        if ("relabel".equals(methodName)) {
            TensorShape targetShape = parseMethodShapeArgs(checker.annotator, ta, scope, site);
            if (targetShape == null) {
                return Type.ERROR;
            }
            List<DimConstraint> constraints = checker.activeDimConstraints();
            TensorTypeAlgebra.ShapeCheck check =
                    TensorTypeAlgebra.checkShapeSubtype(
                            receiver.shape().stripLabels(), targetShape.stripLabels(), constraints);
            if (!check.ok()) {
                checker.warn("Invalid relabel: " + check.reason(), site);
                return Type.ERROR;
            }
            return new Type.TensorMethod(receiver, "relabel", targetShape, receiver.element());
        }
        if ("reshape".equals(methodName)) {
            TensorShape targetShape = parseMethodShapeArgs(checker.annotator, ta, scope, site);
            if (targetShape == null) {
                return Type.ERROR;
            }
            List<DimConstraint> constraints = checker.activeDimConstraints();
            if (!receiver.shape().hasDyn() && !targetShape.hasDyn()) {
                if (!DimAlgebra.productsEqual(receiver.shape(), targetShape, constraints)) {
                    checker.warn(
                            "Tensor reshape element-count mismatch: cannot reshape "
                                    + receiver.shape()
                                    + " to "
                                    + targetShape,
                            site);
                    return Type.ERROR;
                }
            }
            return new Type.TensorMethod(receiver, "reshape", targetShape, receiver.element());
        }
        if ("broadcast".equals(methodName)) {
            TensorShape targetShape = parseMethodShapeArgs(checker.annotator, ta, scope, site);
            if (targetShape == null) {
                return Type.ERROR;
            }
            List<DimConstraint> constraints = checker.activeDimConstraints();
            if (!canBroadcast(receiver.shape(), targetShape, constraints)) {
                checker.warn(
                        "Cannot broadcast tensor shape " + receiver.shape() + " to " + targetShape,
                        site);
                return Type.ERROR;
            }
            return new Type.TensorMethod(receiver, "broadcast", targetShape, receiver.element());
        }
        return null;
    }

    static TensorShape parseMethodShapeArgs(
            TypeAnnotations ann, AstType.TypeArgs ta, ScopeNode scope, AstNode site) {
        if (!ta.parenthesized() && ta.args().size() == 1) {
            AstType.TypeArg only = ta.args().getFirst();
            if (only instanceof AstType.TypeArg.DimExprArg dea) {
                DimExpr d = TensorTypeAnnotations.resolveDimExpr(ann, dea.dim(), scope, List.of());
                return d != null ? new TensorShape(List.of(new ShapeItem.Axis(null, d))) : null;
            }
            if (only instanceof AstType.TypeArg.TypeOrDimRef ref) {
                AstType inner = ScopeAnalysis.stripCapPrefix(ref.type());
                if (inner instanceof AstType.Simple s
                        && s.typeArgs() == null
                        && s.nullMod() == AstType.NullMod.NONE
                        && !ScopeAnalysis.isCoreTypeKeyword(s)
                        && !s.path().isEmpty()) {
                    List<String> path = s.path();
                    String root = path.getFirst();
                    if (path.size() > 1
                            || "dyn".equals(root)
                            || ann.resolveTypeVar(root, ta, scope) != null
                            || TypeChecker.resolveName(null, root, scope) != null) {
                        DimExpr d =
                                TensorTypeAnnotations.resolveDimPathParts(
                                        ann,
                                        root,
                                        path.subList(1, path.size()),
                                        ta,
                                        scope,
                                        List.of());
                        if (d == null) {
                            return null;
                        }
                        return new TensorShape(List.of(new ShapeItem.Axis(null, d)));
                    }
                }
            }
            ann.checker.warn("Unknown dimension in tensor shape: " + AstText.compact(ta), ta);
            return null;
        }
        return TensorTypeAnnotations.parseShapeArgs(ann, ta.args(), scope, site);
    }

    static boolean canBroadcast(
            TensorShape src, TensorShape target, List<DimConstraint> constraints) {
        if (src.isDynRank() || target.isDynRank()) {
            return true;
        }
        if (!src.isFixedRank() || !target.isFixedRank()) {
            return true;
        }
        if (src.fixedRank() > target.fixedRank()) {
            return false;
        }
        int offset = target.fixedRank() - src.fixedRank();
        for (int i = 0; i < src.fixedRank(); i++) {
            ShapeItem.Axis sa = (ShapeItem.Axis) src.items().get(i);
            ShapeItem.Axis ta = (ShapeItem.Axis) target.items().get(offset + i);
            if (sa.dim() instanceof DimExpr.Dyn || ta.dim() instanceof DimExpr.Dyn) {
                continue;
            }
            var sc = DimAlgebra.tryConstEval(sa.dim());
            if (sc.isPresent() && sc.getAsLong() == 1L) {
                continue;
            }
            if (!DimAlgebra.areEquivalent(sa.dim(), ta.dim(), constraints)) {
                return false;
            }
        }
        return true;
    }

    /** Returns the Babble dtype name for a valid tensor scalar type, or null. */
    static String dtypeNameOf(Type elem) {
        return TensorTypeAlgebra.dtypeNameOf(elem);
    }

    /** Helper for expected-type extraction when an expression expects a {@link Type.Tensor}. */
    static Type.Tensor extractExpectedTensor(Type expected) {
        if (expected == null || expected == Type.ERROR) {
            return null;
        }
        Type base = Type.withoutNull(expected);
        return base instanceof Type.Tensor t ? t : null;
    }

    /** Capability helper for TensorBuilder (always mutable). */
    static Capability builderCap() {
        return Capability.MUT_UNIQUE;
    }
}
