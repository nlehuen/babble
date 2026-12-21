package org.babblelang.analysis;

import java.util.List;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.analysis.model.Type;
import org.babblelang.effects.Effect;
import org.babblelang.parser.BabbleParser;

/**
 * Type-level member signatures and compile-time shape transforms for {@link Type.Tensor} and {@link
 * Type.CoreTensor} ({@code BIP033-P2} front end, extended with runtime factories/ops in {@code
 * P3}–{@code P4}).
 */
final class TensorTypes {
    private static final EffectSet PURE_NOTHROW =
            EffectSet.ofInferred(
                    java.util.EnumSet.of(
                            Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC, Effect.NOTHROW),
                    false,
                    true,
                    false,
                    true);

    private static final EffectSet PURE_MAY_THROW =
            EffectSet.ofInferred(
                    java.util.EnumSet.of(Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC),
                    false,
                    true,
                    false,
                    true);

    private TensorTypes() {}

    /** Resolves member access on a {@link Type.Tensor} value (non-generic members and metadata). */
    static Type tensorMember(Type.Tensor tensor, String name) {
        return switch (name) {
            case "rank" -> new Type.Function(List.of(), Type.INT, PURE_NOTHROW);
            case "size" -> new Type.Function(List.of(), Type.LONG, PURE_NOTHROW);
            case "shape" ->
                    new Type.Function(
                            List.of(),
                            List.of(),
                            new Type.Array(Type.INT),
                            Capability.CONST_UNIQUE,
                            PURE_NOTHROW,
                            java.util.Set.of(),
                            java.util.Set.of(),
                            List.of());
            case "dim" ->
                    new Type.Function(
                            List.of(
                                    new Type.Parameter(
                                            "axis",
                                            Type.union(List.of(Type.INT, Type.STRING)),
                                            false)),
                            Type.INT,
                            PURE_MAY_THROW);
            case "contiguous" ->
                    new Type.Function(
                            List.of(),
                            List.of(),
                            tensor,
                            Capability.CONST_SHARED,
                            PURE_NOTHROW,
                            java.util.Set.of(),
                            java.util.Set.of(),
                            List.of());
            case "item" ->
                    new Type.Function(
                            List.of(),
                            List.of(),
                            tensor.element(),
                            Capability.CONST_SHARED,
                            PURE_MAY_THROW,
                            java.util.Set.of(),
                            java.util.Set.of(),
                            List.of());
            case "toString" -> new Type.Function(List.of(), Type.STRING, PURE_NOTHROW);
            case "hashCode" -> new Type.Function(List.of(), Type.INT, PURE_NOTHROW);
            case "equals" ->
                    new Type.Function(
                            List.of(new Type.Parameter("other", Type.NULLABLE_ANY, false)),
                            Type.BOOL,
                            PURE_NOTHROW);
            default -> null;
        };
    }

    /**
     * Resolves shape/type-parameterized method application on a {@link Type.Tensor}, such as {@code
     * x.relabel of (...) ()}, {@code x.reshape of (...) ()}, {@code x.broadcast of (...) ()}, and
     * {@code x.cast of U ()}.
     */
    static Type applyTensorMethodTypes(
            TypeChecker checker,
            Type.Tensor receiver,
            String methodName,
            BabbleParser.TypeArgumentsContext ta,
            ParserRuleContext site) {
        ScopeNode scope = checker.scopeOf(site);
        List<DimConstraint> constraints = checker.activeDimConstraints();
        if ("cast".equals(methodName)) {
            List<Type> args = checker.annotator.resolveTypeArguments(ta, scope);
            if (args.size() != 1) {
                checker.warn(
                        "Wrong number of type arguments for cast: expected 1, got " + args.size(),
                        ta);
                return Type.ERROR;
            }
            Type targetDType = args.get(0);
            if (targetDType == Type.ERROR) {
                return Type.ERROR;
            }
            if (!TensorShape.isValidTensorDType(targetDType)) {
                checker.warn("Invalid tensor dtype: " + targetDType, ta);
                return Type.ERROR;
            }
            return new Type.Function(
                    List.of(),
                    List.of(),
                    new Type.Tensor(targetDType, receiver.shape()),
                    Capability.CONST_UNIQUE,
                    PURE_NOTHROW,
                    java.util.Set.of(),
                    java.util.Set.of(),
                    List.of());
        }
        if ("relabel".equals(methodName)) {
            TensorShape targetShape = parseMethodShapeArgs(checker.annotator, ta, scope, site);
            if (targetShape == null) {
                return Type.ERROR;
            }
            // relabel requires same rank and algebraically equivalent dims (labels may change
            // freely).
            TensorTypeAlgebra.ShapeCheck check =
                    TensorTypeAlgebra.checkShapeSubtype(
                            receiver.shape().stripLabels(), targetShape.stripLabels(), constraints);
            if (!check.ok()) {
                checker.warn("Invalid relabel: " + check.reason(), site);
                return Type.ERROR;
            }
            return new Type.Function(
                    List.of(),
                    List.of(),
                    new Type.Tensor(receiver.element(), targetShape),
                    Capability.CONST_SHARED,
                    PURE_NOTHROW,
                    java.util.Set.of(),
                    java.util.Set.of(),
                    List.of());
        }
        if ("reshape".equals(methodName)) {
            TensorShape targetShape = parseMethodShapeArgs(checker.annotator, ta, scope, site);
            if (targetShape == null) {
                return Type.ERROR;
            }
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
            EffectSet eff =
                    (receiver.shape().hasDyn() || targetShape.hasDyn())
                            ? PURE_MAY_THROW
                            : PURE_NOTHROW;
            return new Type.Function(
                    List.of(),
                    List.of(),
                    new Type.Tensor(receiver.element(), targetShape),
                    Capability.CONST_SHARED,
                    eff,
                    java.util.Set.of(),
                    java.util.Set.of(),
                    List.of());
        }
        if ("broadcast".equals(methodName)) {
            TensorShape targetShape = parseMethodShapeArgs(checker.annotator, ta, scope, site);
            if (targetShape == null) {
                return Type.ERROR;
            }
            if (!canBroadcast(receiver.shape(), targetShape, constraints)) {
                checker.warn(
                        "Cannot broadcast tensor shape " + receiver.shape() + " to " + targetShape,
                        site);
                return Type.ERROR;
            }
            EffectSet eff =
                    (receiver.shape().hasDyn() || targetShape.hasDyn())
                            ? PURE_MAY_THROW
                            : PURE_NOTHROW;
            return new Type.Function(
                    List.of(),
                    List.of(),
                    new Type.Tensor(receiver.element(), targetShape),
                    Capability.CONST_SHARED,
                    eff,
                    java.util.Set.of(),
                    java.util.Set.of(),
                    List.of());
        }
        return null;
    }

    private static TensorShape parseMethodShapeArgs(
            TypeAnnotations ann,
            BabbleParser.TypeArgumentsContext ta,
            ScopeNode scope,
            ParserRuleContext site) {
        if (ta.INT() != null) {
            Type single = TensorTypeAnnotations.resolveSingleIntTypeArg(ann, ta);
            if (single instanceof Type.DimArg da) {
                return new TensorShape(List.of(new ShapeItem.Axis(null, da.dim())));
            }
            return null;
        }
        if (ta.nonParenNullableType() != null) {
            // Single bare dim name like `reshape of N ()` or `reshape of dyn ()`.
            String bare =
                    ta.nonParenNullableType() instanceof BabbleParser.NonParenSimpleContext nps
                            ? nps.simpleType().getText()
                            : null;
            if ("dyn".equals(bare)) {
                return new TensorShape(List.of(new ShapeItem.Axis(null, TensorShape.DYN_DIM)));
            }
            if (bare != null) {
                Type.TypeVar dv = ann.resolveTypeVar(bare, ta, scope);
                if (dv != null && dv.isDim()) {
                    return new TensorShape(List.of(new ShapeItem.Axis(null, new DimExpr.Var(dv))));
                }
            }
            ann.checker.warn("Unknown dimension in tensor shape: " + ta.getText(), ta);
            return null;
        }
        return TensorTypeAnnotations.parseShapeArgs(ann, ta.typeArg(), scope, site);
    }

    private static boolean canBroadcast(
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

    /** Resolves factory methods on {@code (tensor of (T, ...))} ({@link Type.CoreTensor}). */
    static Type coreTensorMember(Type.CoreTensor ct, String name) {
        Type.Tensor result = new Type.Tensor(ct.element(), ct.shape());
        return switch (name) {
            case "zeros", "ones", "eye" ->
                    new Type.Function(
                            List.of(),
                            List.of(),
                            result,
                            Capability.CONST_UNIQUE,
                            ct.shape().hasDyn() ? PURE_MAY_THROW : PURE_NOTHROW,
                            java.util.Set.of(),
                            java.util.Set.of(),
                            List.of());
            case "full" ->
                    new Type.Function(
                            List.of(),
                            List.of(new Type.Parameter("value", ct.element(), false)),
                            result,
                            Capability.CONST_UNIQUE,
                            ct.shape().hasDyn() ? PURE_MAY_THROW : PURE_NOTHROW,
                            java.util.Set.of(),
                            java.util.Set.of(),
                            List.of());
            default -> null;
        };
    }
}
