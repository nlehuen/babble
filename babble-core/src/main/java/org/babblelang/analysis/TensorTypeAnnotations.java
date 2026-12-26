package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.analysis.model.Type;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstText;
import org.babblelang.ast.AstType;
import org.babblelang.parser.NumericLiterals;

/**
 * Parses {@code tensor of (...)}, kinded {@code dim}/{@code shape} type parameters, algebraic
 * dimension expressions, and {@code dim} equality constraints ({@code BIP033-D2}, {@code D3},
 * {@code D5}, {@code D6}, {@code BIP015-I4}).
 */
final class TensorTypeAnnotations {
    private TensorTypeAnnotations() {}

    /** Builds kinded {@link Type.TypeVar}s for a {@code typeParameters} list. */
    static List<Type.TypeVar> buildTypeVars(Type.SymbolId id, List<AstType.TypeParam> tpList) {
        List<AstType.TypeParam.Named> named = ScopeAnalysis.namedTypeParams(tpList);
        List<Type.TypeVar> list = new ArrayList<>(named.size());
        for (int i = 0; i < named.size(); i++) {
            AstType.TypeParam.Named ntp = named.get(i);
            Type.TypeVar.Kind kind = typeParamKind(ntp);
            list.add(new Type.TypeVar(id, ntp.name(), i, null, ntp.variadic(), kind));
        }
        return List.copyOf(list);
    }

    /** Resolves upper bounds on TYPE params and records {@link DimConstraint}s on dim params. */
    static List<DimConstraint> resolveBoundsAndConstraints(
            TypeAnnotations ann,
            List<AstType.TypeParam> tpList,
            List<Type.TypeVar> vars,
            ScopeNode scope) {
        List<AstType.TypeParam.Named> named = ScopeAnalysis.namedTypeParams(tpList);
        for (int i = 0; i < vars.size() && i < named.size(); i++) {
            Type.TypeVar tv = vars.get(i);
            if (tv.isDim() || tv.isShape()) {
                tv.setBound(null);
                continue;
            }
            AstType boundCtx = named.get(i).bound();
            if (boundCtx != null) {
                Type bound = ann.annotation(boundCtx, scope);
                if (bound.equals(tv) || (tv.isVariadic() && Type.anyMatch(bound, tv::equals))) {
                    ann.checker.warn(
                            "Type error: cyclic bound for type parameter " + tv.name(), boundCtx);
                    tv.setBound(Type.ERROR);
                } else {
                    tv.setBound(bound);
                }
            } else {
                tv.setBound(null);
            }
        }
        return resolveDimConstraints(ann, tpList, vars, scope);
    }

    /**
     * Rejects {@code mut} capability prefixes on immutable {@link Type.Tensor} types ({@code
     * BIP033-D8}).
     */
    static void checkTensorCapability(
            TypeAnnotations ann, AstType.CapPrefix prefix, Type resolvedData) {
        if (prefix != null
                && prefix.isMut()
                && Type.withoutNull(resolvedData) instanceof Type.Tensor) {
            ann.checker.warn("Tensor is immutable and cannot be mut: " + resolvedData, prefix);
        }
    }

    /**
     * Classifies the {@code index}-th named type parameter as {@code TYPE}, {@code DIM}, or {@code
     * SHAPE}.
     */
    static Type.TypeVar.Kind typeParamKind(List<AstType.TypeParam> tpList, int index) {
        List<AstType.TypeParam.Named> named = ScopeAnalysis.namedTypeParams(tpList);
        return index >= 0 && index < named.size()
                ? typeParamKind(named.get(index))
                : Type.TypeVar.Kind.TYPE;
    }

    static Type.TypeVar.Kind typeParamKind(AstType.TypeParam.Named ntp) {
        String bare = bareUnqualifiedId(ntp.bound());
        if ("dim".equals(bare)) {
            return Type.TypeVar.Kind.DIM;
        }
        if ("shape".equals(bare)) {
            return Type.TypeVar.Kind.SHAPE;
        }
        return Type.TypeVar.Kind.TYPE;
    }

    /** Returns the bare identifier text if {@code ctx} is a plain unqualified {@code ID} type. */
    static String bareUnqualifiedId(AstType ctx) {
        if (ctx instanceof AstType.Simple st
                && st.nullMod() == AstType.NullMod.NONE
                && st.typeArgs() == null
                && st.bounds() == null
                && st.path().size() == 1) {
            return st.path().getFirst();
        }
        return null;
    }

    /** Resolves inline (`D: dim == H * K`) and standalone (`M * N == P * Q`) dim constraints. */
    static List<DimConstraint> resolveDimConstraints(
            TypeAnnotations ann,
            List<AstType.TypeParam> tpList,
            List<Type.TypeVar> vars,
            ScopeNode scope) {
        if (tpList == null || tpList.isEmpty()) {
            return List.of();
        }
        List<DimConstraint> out = new ArrayList<>();
        List<AstType.TypeParam.Named> named = ScopeAnalysis.namedTypeParams(tpList);
        for (int i = 0; i < named.size() && i < vars.size(); i++) {
            AstType.TypeParam.Named ntp = named.get(i);
            Type.TypeVar tv = vars.get(i);
            if (ntp.boundEqDim() != null) {
                if (!tv.isDim()) {
                    ann.checker.warn(
                            "Dimension equality constraint '==' requires a ': dim' parameter: "
                                    + tv.name(),
                            ntp);
                    continue;
                }
                DimExpr rhs = resolveDimExpr(ann, ntp.boundEqDim(), scope, vars);
                if (rhs != null) {
                    out.add(new DimConstraint(new DimExpr.Var(tv), rhs));
                }
            }
        }
        for (AstType.TypeParam.Constraint dcp : ScopeAnalysis.dimConstraintParams(tpList)) {
            DimExpr lhs = resolveDimExpr(ann, dcp.left(), scope, vars);
            DimExpr rhs = resolveDimExpr(ann, dcp.right(), scope, vars);
            if (lhs != null && rhs != null) {
                out.add(new DimConstraint(lhs, rhs));
            }
        }
        return out.isEmpty() ? List.of() : List.copyOf(out);
    }

    /**
     * Resolves a {@code LabeledDim} or {@code DimExprArg} in general {@code of (...)} positions.
     */
    static Type resolveDimOrLabelTypeArg(TypeAnnotations ann, AstType.TypeArg ta, ScopeNode scope) {
        if (ta instanceof AstType.TypeArg.LabeledDim lda) {
            DimExpr d = resolveDimExpr(ann, lda.dim(), scope, List.of());
            return d == null ? Type.ERROR : new Type.DimArg(d, lda.label());
        }
        if (ta instanceof AstType.TypeArg.DimExprArg dea) {
            DimExpr d = resolveDimExpr(ann, dea.dim(), scope, List.of());
            return d == null ? Type.ERROR : new Type.DimArg(d, null);
        }
        return Type.ERROR;
    }

    /** Resolves contextual {@code dim} type synonym to {@code int(>= 0)} ({@code BIP079-D1}). */
    static Type resolveDimTypeSynonym(TypeAnnotations ann, AstType.Simple simple) {
        if (simple.typeArgs() != null) {
            ann.checker.warn("dim does not accept type arguments", simple);
            return Type.ERROR;
        }
        return Type.NONNEG_INT;
    }

    /** Resolves {@code tensor of (T, ...)} or {@code tensor of T} in type-annotation position. */
    static Type instantiateTensorType(TypeAnnotations ann, AstType.Simple simple, ScopeNode scope) {
        if (simple.typeArgs() == null) {
            ann.checker.warn(
                    "tensor requires at least a dtype argument: tensor of (T, ...)", simple);
            return Type.ERROR;
        }
        return instantiateTensorArgs(ann, simple.typeArgs(), simple, scope, false);
    }

    /** Resolves {@code tensor of (...)} in expression position ({@link AstExpr.TypeApply}). */
    static Type applyTypesForTensor(TypeChecker checker, AstExpr.TypeApply ctx) {
        ScopeNode scope = checker.scopeOf(ctx);
        return instantiateTensorArgs(checker.annotator, ctx.typeArgs(), ctx, scope, true);
    }

    private static Type instantiateTensorArgs(
            TypeAnnotations ann,
            AstType.TypeArgs ta,
            AstNode site,
            ScopeNode scope,
            boolean asFactory) {
        if (ta == null || ta.args().isEmpty()) {
            ann.checker.warn("tensor requires at least a dtype argument: tensor of (T, ...)", site);
            return Type.ERROR;
        }
        List<AstType.TypeArg> args = ta.args();
        AstType.TypeArg first = args.getFirst();
        AstType elemCtx = ScopeAnalysis.typeArgType(first);
        if (elemCtx == null || ScopeAnalysis.isTypeArgPack(first)) {
            ann.checker.warn(
                    "Invalid tensor dtype: expected scalar dtype as first argument of tensor of (...)",
                    ta.parenthesized() ? first : ta);
            return Type.ERROR;
        }
        AstType elemTypeNode = ta.parenthesized() ? elemCtx : ScopeAnalysis.stripCapPrefix(elemCtx);
        Type elem = ann.annotation(elemTypeNode, scope, false);
        if (elem == Type.ERROR) {
            return Type.ERROR;
        }
        if (!TensorShape.isValidTensorDType(elem)) {
            ann.checker.warn(
                    "Invalid tensor dtype: "
                            + elem
                            + " (expected byte, short, int, long, float16, bfloat16, float, double, or bool)",
                    ta.parenthesized() ? first : elemTypeNode);
            return Type.ERROR;
        }
        if (!ta.parenthesized() || args.size() == 1) {
            return asFactory
                    ? new Type.CoreTensor(elem, TensorShape.SCALAR)
                    : new Type.Tensor(elem, TensorShape.SCALAR);
        }
        TensorShape shape = parseShapeArgs(ann, args.subList(1, args.size()), scope, site);
        if (shape == null) {
            return Type.ERROR;
        }
        return asFactory ? new Type.CoreTensor(elem, shape) : new Type.Tensor(elem, shape);
    }

    /**
     * Parses a list of shape arguments (used by {@code tensor of (T, ...)}, {@code reshape of
     * (...)}, {@code relabel of (...)}, {@code broadcast of (...)}).
     */
    static TensorShape parseShapeArgs(
            TypeAnnotations ann, List<AstType.TypeArg> shapeArgs, ScopeNode scope, AstNode site) {
        if (shapeArgs.isEmpty()) {
            return TensorShape.SCALAR;
        }
        List<ShapeItem> items = new ArrayList<>(shapeArgs.size());
        Set<String> seenLabels = new HashSet<>();
        boolean seenSpread = false;
        for (AstType.TypeArg arg : shapeArgs) {
            switch (arg) {
                case AstType.TypeArg.LabeledDim lda -> {
                    String label = lda.label();
                    if (!seenLabels.add(label)) {
                        ann.checker.warn("Duplicate axis label in tensor shape: " + label, lda);
                        return null;
                    }
                    DimExpr d = resolveDimExpr(ann, lda.dim(), scope, List.of());
                    if (d == null) {
                        return null;
                    }
                    items.add(new ShapeItem.Axis(label, d));
                }
                case AstType.TypeArg.DimExprArg dea -> {
                    DimExpr d = resolveDimExpr(ann, dea.dim(), scope, List.of());
                    if (d == null) {
                        return null;
                    }
                    items.add(new ShapeItem.Axis(null, d));
                }
                case AstType.TypeArg.TypeOrDimRef ref -> {
                    String bare = bareUnqualifiedId(ref.type());
                    if (ref.pack()) {
                        if (seenSpread) {
                            ann.checker.warn(
                                    "At most one shape spread (...) is allowed in a tensor shape",
                                    ref);
                            return null;
                        }
                        seenSpread = true;
                        if ("dyn".equals(bare)) {
                            items.add(new ShapeItem.Spread(null));
                            continue;
                        }
                        Type.TypeVar sv =
                                bare != null ? ann.resolveTypeVar(bare, ref, scope) : null;
                        if (sv != null && sv.isShape()) {
                            items.add(new ShapeItem.Spread(sv));
                            continue;
                        }
                        ann.checker.warn(
                                "Expected shape parameter or 'dyn' before '...' in tensor shape, got "
                                        + AstText.compact(ref),
                                ref);
                        return null;
                    }
                    if ("dyn".equals(bare)) {
                        items.add(new ShapeItem.Axis(null, TensorShape.DYN_DIM));
                        continue;
                    }
                    if (bare != null) {
                        Type.TypeVar dv = ann.resolveTypeVar(bare, ref, scope);
                        if (dv != null) {
                            if (dv.isDim()) {
                                items.add(new ShapeItem.Axis(null, new DimExpr.Var(dv)));
                                continue;
                            }
                            if (dv.isShape()) {
                                ann.checker.warn(
                                        "Shape parameter "
                                                + dv.name()
                                                + " must be spread with '...' in tensor shape",
                                        ref);
                                return null;
                            }
                            ann.checker.warn(
                                    "Expected dim parameter or integer constant in tensor shape, got type parameter "
                                            + dv.name(),
                                    ref);
                            return null;
                        }
                    }
                    List<String> pathParts = extractSimpleDimPath(ref.type());
                    if (pathParts != null && !pathParts.isEmpty()) {
                        DimExpr pd =
                                ann.checker.pathDims.resolveDimPath(
                                        pathParts.getFirst(),
                                        pathParts.subList(1, pathParts.size()),
                                        ref,
                                        scope,
                                        false);
                        if (pd == null) {
                            return null;
                        }
                        items.add(new ShapeItem.Axis(null, pd));
                        continue;
                    }
                    ann.checker.warn(
                            "Unknown dimension in tensor shape: " + AstText.compact(ref), ref);
                    return null;
                }
                case AstType.TypeArg.NamedDimRefinement nd -> {
                    ann.checker.warn(
                            "Unknown dimension in tensor shape: " + AstText.compact(nd), nd);
                    return null;
                }
            }
        }
        return new TensorShape(items);
    }

    static List<String> extractSimpleDimPath(AstType type) {
        if (type == null || type instanceof AstType.Qualified) {
            return null;
        }
        AstType.Simple simple = TypeAnnotations.singleSimpleType(type);
        if (simple == null
                || simple.typeArgs() != null
                || simple.nullMod() != AstType.NullMod.NONE
                || ScopeAnalysis.isCoreTypeKeyword(simple)
                || simple.path().isEmpty()) {
            return null;
        }
        return simple.path();
    }

    /** Parses an {@link AstType.DimExpr} node into an AST-free validated {@link DimExpr}. */
    static DimExpr resolveDimExpr(
            TypeAnnotations ann,
            AstType.DimExpr ctx,
            ScopeNode scope,
            List<Type.TypeVar> localVars) {
        DimExpr cur = resolveDimNode(ann, ctx, scope, localVars);
        if (cur == null) {
            return null;
        }
        return validateAndSimplify(ann, cur, ctx);
    }

    private static DimExpr resolveDimNode(
            TypeAnnotations ann,
            AstType.DimExpr ctx,
            ScopeNode scope,
            List<Type.TypeVar> localVars) {
        return switch (ctx) {
            case AstType.DimExpr.IntConst ic -> parseIntDim(ann, ic.rawText(), ic);
            case AstType.DimExpr.Path p -> {
                List<String> segs = p.segments();
                yield resolveDimPathParts(
                        ann, segs.getFirst(), segs.subList(1, segs.size()), p, scope, localVars);
            }
            case AstType.DimExpr.Binary b -> {
                DimExpr lhs = resolveDimNode(ann, b.left(), scope, localVars);
                if (lhs == null) {
                    yield null;
                }
                DimExpr rhs = resolveDimNode(ann, b.right(), scope, localVars);
                if (rhs == null) {
                    yield null;
                }
                yield switch (b.op()) {
                    case ADD -> new DimExpr.Add(lhs, rhs);
                    case SUB -> new DimExpr.Sub(lhs, rhs);
                    case MUL -> new DimExpr.Mul(lhs, rhs);
                    case DIV -> new DimExpr.Div(lhs, rhs);
                };
            }
            case AstType.DimExpr.Paren p -> resolveDimNode(ann, p.inner(), scope, localVars);
        };
    }

    static DimExpr resolveDimPathParts(
            TypeAnnotations ann,
            String root,
            List<String> fields,
            AstNode site,
            ScopeNode scope,
            List<Type.TypeVar> localVars) {
        if (fields.isEmpty() && !"this".equals(root)) {
            if ("dyn".equals(root)) {
                return TensorShape.DYN_DIM;
            }
            for (Type.TypeVar tv : localVars) {
                if (root.equals(tv.name())) {
                    if (tv.isDim()) {
                        return new DimExpr.Var(tv);
                    }
                    ann.checker.warn(
                            "Expected dim parameter in dimension expression, got " + root, site);
                    return null;
                }
            }
            Type.TypeVar tv = ann.resolveTypeVar(root, site, scope);
            if (tv != null) {
                if (tv.isDim()) {
                    return new DimExpr.Var(tv);
                }
                ann.checker.warn(
                        "Expected dim parameter in dimension expression, got " + root, site);
                return null;
            }
        }
        if (fields.isEmpty() && !"this".equals(root)) {
            DimExpr resolved = ann.checker.pathDims.resolveDimPath(root, fields, site, scope, true);
            if (resolved != null) {
                return resolved;
            }
            // Re-run non-silently if it resolved to a local/field with a specific BIP079 error,
            // otherwise keep the canonical "Unknown dimension parameter: <root>" message.
            if (TypeChecker.resolveName(null, root, scope) != null) {
                return ann.checker.pathDims.resolveDimPath(root, fields, site, scope, false);
            }
            ann.checker.warn("Unknown dimension parameter: " + root, site);
            return null;
        }
        return ann.checker.pathDims.resolveDimPath(root, fields, site, scope, false);
    }

    private static DimExpr parseIntDim(TypeAnnotations ann, String raw, AstNode site) {
        try {
            long val = NumericLiterals.parseExactInteger(raw, false, false).longValueExact();
            if (val < 0) {
                ann.checker.warn("Negative tensor dimension: " + val, site);
                return null;
            }
            return new DimExpr.Const(val);
        } catch (ArithmeticException | NumberFormatException e) {
            ann.checker.warn("Invalid tensor dimension literal: " + raw, site);
            return null;
        }
    }

    private static DimExpr validateAndSimplify(TypeAnnotations ann, DimExpr expr, AstNode site) {
        DimAlgebra.ValidationResult res = DimAlgebra.validate(expr);
        if (!res.isOk()) {
            ann.checker.warn(res.errorMessage(), site);
            return null;
        }
        return DimAlgebra.simplify(expr);
    }
}
