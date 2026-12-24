package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.analysis.model.Type;
import org.babblelang.parser.BabbleParser;
import org.babblelang.parser.NumericLiterals;

/**
 * Parses {@code tensor of (...)}, kinded {@code dim}/{@code shape} type parameters, algebraic
 * dimension expressions, and {@code dim} equality constraints ({@code BIP033-D2}, {@code D3},
 * {@code D5}, {@code D6}).
 */
final class TensorTypeAnnotations {
    private TensorTypeAnnotations() {}

    /** Builds kinded {@link Type.TypeVar}s for a {@code typeParameters} clause. */
    static List<Type.TypeVar> buildTypeVars(
            Type.SymbolId id, BabbleParser.TypeParametersContext tpCtx) {
        List<org.antlr.v4.runtime.tree.TerminalNode> ids = ScopeAnalysis.typeParamIds(tpCtx);
        List<Type.TypeVar> list = new ArrayList<>(ids.size());
        for (int i = 0; i < ids.size(); i++) {
            boolean variadic = ScopeAnalysis.isTypeParamVariadic(tpCtx, i);
            Type.TypeVar.Kind kind = typeParamKind(tpCtx, i);
            list.add(new Type.TypeVar(id, ids.get(i).getText(), i, null, variadic, kind));
        }
        return List.copyOf(list);
    }

    /** Resolves upper bounds on TYPE params and records {@link DimConstraint}s on dim params. */
    static List<DimConstraint> resolveBoundsAndConstraints(
            TypeAnnotations ann,
            BabbleParser.TypeParametersContext tpCtx,
            List<Type.TypeVar> vars,
            ScopeNode scope) {
        for (int i = 0; i < vars.size(); i++) {
            Type.TypeVar tv = vars.get(i);
            if (tv.isDim() || tv.isShape()) {
                tv.setBound(null);
                continue;
            }
            BabbleParser.TypeContext boundCtx = ScopeAnalysis.typeParamBound(tpCtx, i);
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
        return resolveDimConstraints(ann, tpCtx, vars, scope);
    }

    /**
     * Rejects {@code mut} capability prefixes on immutable {@link Type.Tensor} types ({@code
     * BIP033-D8}).
     */
    static void checkTensorCapability(
            TypeAnnotations ann, BabbleParser.CapPrefixContext prefix, Type resolvedData) {
        if (prefix != null
                && prefix.MUT() != null
                && Type.withoutNull(resolvedData) instanceof Type.Tensor) {
            ann.checker.warn("Tensor is immutable and cannot be mut: " + resolvedData, prefix);
        }
    }

    /**
     * Classifies the {@code index}-th named type parameter as {@code TYPE}, {@code DIM}, or {@code
     * SHAPE}.
     */
    static Type.TypeVar.Kind typeParamKind(BabbleParser.TypeParametersContext tpCtx, int index) {
        BabbleParser.TypeContext boundCtx = ScopeAnalysis.typeParamBound(tpCtx, index);
        String bare = bareUnqualifiedId(boundCtx);
        if ("dim".equals(bare)) {
            return Type.TypeVar.Kind.DIM;
        }
        if ("shape".equals(bare)) {
            return Type.TypeVar.Kind.SHAPE;
        }
        return Type.TypeVar.Kind.TYPE;
    }

    /** Returns the bare identifier text if {@code ctx} is a plain unqualified {@code ID} type. */
    static String bareUnqualifiedId(BabbleParser.TypeContext ctx) {
        if (ctx == null || ctx.capPrefix() != null) {
            return null;
        }
        BabbleParser.UnionTypeContext u = ctx.unionType();
        if (u == null || u.intersectionType().size() != 1) {
            return null;
        }
        BabbleParser.IntersectionTypeContext inter = u.intersectionType(0);
        if (inter.nullableType().size() != 1) {
            return null;
        }
        BabbleParser.NullableTypeContext nt = inter.nullableType(0);
        if (!(nt instanceof BabbleParser.NonParenTypeContext npt)) {
            return null;
        }
        if (!(npt.nonParenNullableType() instanceof BabbleParser.NonParenSimpleContext nps)) {
            return null;
        }
        BabbleParser.SimpleTypeContext st = nps.simpleType();
        if (st.nullMod != null || st.OF() != null || st.scalarBounds() != null) {
            return null;
        }
        List<String> path = ScopeAnalysis.simpleTypePath(st);
        return path.size() == 1 ? path.get(0) : null;
    }

    /** Resolves inline (`D: dim == H * K`) and standalone (`M * N == P * Q`) dim constraints. */
    static List<DimConstraint> resolveDimConstraints(
            TypeAnnotations ann,
            BabbleParser.TypeParametersContext tpCtx,
            List<Type.TypeVar> vars,
            ScopeNode scope) {
        if (tpCtx == null || tpCtx.ID() != null) {
            return List.of();
        }
        List<DimConstraint> out = new ArrayList<>();
        List<BabbleParser.NamedTypeParamContext> named = ScopeAnalysis.namedTypeParams(tpCtx);
        for (int i = 0; i < named.size() && i < vars.size(); i++) {
            BabbleParser.NamedTypeParamContext ntp = named.get(i);
            Type.TypeVar tv = vars.get(i);
            if (ntp.dimExpr() != null) {
                if (!tv.isDim()) {
                    ann.checker.warn(
                            "Dimension equality constraint '==' requires a ': dim' parameter: "
                                    + tv.name(),
                            ntp);
                    continue;
                }
                DimExpr rhs = resolveDimExpr(ann, ntp.dimExpr(), scope, vars);
                if (rhs != null) {
                    out.add(new DimConstraint(new DimExpr.Var(tv), rhs));
                }
            }
        }
        for (BabbleParser.DimConstraintParamContext dcp :
                ScopeAnalysis.dimConstraintParams(tpCtx)) {
            DimExpr lhs = resolveDimExpr(ann, dcp.dimExpr(0), scope, vars);
            DimExpr rhs = resolveDimExpr(ann, dcp.dimExpr(1), scope, vars);
            if (lhs != null && rhs != null) {
                out.add(new DimConstraint(lhs, rhs));
            }
        }
        return out.isEmpty() ? List.of() : List.copyOf(out);
    }

    /** Resolves a single-integer type argument (`SquareMatrix of 4`). */
    static Type resolveSingleIntTypeArg(TypeAnnotations ann, BabbleParser.TypeArgumentsContext ta) {
        String raw = ta.INT().getText();
        try {
            long val = NumericLiterals.parseExactInteger(raw, false, false).longValueExact();
            if (val < 0) {
                ann.checker.warn("Negative tensor dimension: " + val, ta);
                return Type.ERROR;
            }
            return new Type.DimArg(new DimExpr.Const(val), null);
        } catch (ArithmeticException | NumberFormatException e) {
            ann.checker.warn("Invalid tensor dimension literal: " + raw, ta);
            return Type.ERROR;
        }
    }

    /** Resolves a `labeledDimArg` or `dimExprArg` in general `of (...)` positions. */
    static Type resolveDimOrLabelTypeArg(
            TypeAnnotations ann, BabbleParser.TypeArgContext ta, ScopeNode scope) {
        if (ta instanceof BabbleParser.LabeledDimArgContext lda) {
            DimExpr d = resolveDimExpr(ann, lda.dimExpr(), scope, List.of());
            return d == null ? Type.ERROR : new Type.DimArg(d, lda.label.getText());
        }
        if (ta instanceof BabbleParser.DimExprArgContext dea) {
            DimExpr d = resolveDimExprNonType(ann, dea.dimExprNonType(), scope, List.of());
            return d == null ? Type.ERROR : new Type.DimArg(d, null);
        }
        return Type.ERROR;
    }

    /** Resolves contextual {@code dim} type synonym to {@code int(>= 0)} ({@code BIP079-D1}). */
    static Type resolveDimTypeSynonym(TypeAnnotations ann, BabbleParser.SimpleTypeContext simple) {
        if (simple.OF() != null) {
            ann.checker.warn("dim does not accept type arguments", simple);
            return Type.ERROR;
        }
        return Type.NONNEG_INT;
    }

    /** Resolves `tensor of (T, ...)` or `tensor of T` in type-annotation position. */
    static Type instantiateTensorType(
            TypeAnnotations ann, BabbleParser.SimpleTypeContext simple, ScopeNode scope) {
        if (simple.OF() == null) {
            ann.checker.warn(
                    "tensor requires at least a dtype argument: tensor of (T, ...)", simple);
            return Type.ERROR;
        }
        return instantiateTensorArgs(ann, simple.typeArguments(), simple, scope, false);
    }

    /** Resolves `tensor of (...)` in expression position (`TypeApplyContext`). */
    static Type applyTypesForTensor(TypeChecker checker, BabbleParser.TypeApplyContext ctx) {
        ScopeNode scope = checker.scopeOf(ctx);
        return instantiateTensorArgs(checker.annotator, ctx.typeArguments(), ctx, scope, true);
    }

    private static Type instantiateTensorArgs(
            TypeAnnotations ann,
            BabbleParser.TypeArgumentsContext ta,
            ParserRuleContext site,
            ScopeNode scope,
            boolean asFactory) {
        if (ta == null) {
            ann.checker.warn("tensor requires at least a dtype argument: tensor of (T, ...)", site);
            return Type.ERROR;
        }
        if (ta.INT() != null) {
            ann.checker.warn(
                    "Invalid tensor dtype: expected scalar dtype as first argument of tensor of (...)",
                    ta);
            return Type.ERROR;
        }
        if (ta.nonParenNullableType() != null) {
            Type elem = ann.nonParenAnnotation(ta.nonParenNullableType(), scope, false);
            if (elem == Type.ERROR) {
                return Type.ERROR;
            }
            if (!TensorShape.isValidTensorDType(elem)) {
                ann.checker.warn(
                        "Invalid tensor dtype: "
                                + elem
                                + " (expected byte, short, int, long, float16, bfloat16, float, double, or bool)",
                        ta.nonParenNullableType());
                return Type.ERROR;
            }
            return asFactory
                    ? new Type.CoreTensor(elem, TensorShape.SCALAR)
                    : new Type.Tensor(elem, TensorShape.SCALAR);
        }
        List<BabbleParser.TypeArgContext> args = ta.typeArg();
        if (args.isEmpty()) {
            ann.checker.warn("tensor requires at least a dtype argument: tensor of (T, ...)", site);
            return Type.ERROR;
        }
        BabbleParser.TypeContext elemCtx = ScopeAnalysis.typeArgType(args.get(0));
        if (elemCtx == null || ScopeAnalysis.isTypeArgPack(args.get(0))) {
            ann.checker.warn(
                    "Invalid tensor dtype: expected scalar dtype as first argument of tensor of (...)",
                    args.get(0));
            return Type.ERROR;
        }
        Type elem = ann.annotation(elemCtx, scope, false);
        if (elem == Type.ERROR) {
            return Type.ERROR;
        }
        if (!TensorShape.isValidTensorDType(elem)) {
            ann.checker.warn(
                    "Invalid tensor dtype: "
                            + elem
                            + " (expected byte, short, int, long, float16, bfloat16, float, double, or bool)",
                    args.get(0));
            return Type.ERROR;
        }
        TensorShape shape = parseShapeArgs(ann, args.subList(1, args.size()), scope, site);
        if (shape == null) {
            return Type.ERROR;
        }
        return asFactory ? new Type.CoreTensor(elem, shape) : new Type.Tensor(elem, shape);
    }

    /**
     * Parses a list of shape arguments (used by `tensor of (T, ...)`, `reshape of (...)`, `relabel
     * of (...)`, `broadcast of (...)`).
     */
    static TensorShape parseShapeArgs(
            TypeAnnotations ann,
            List<BabbleParser.TypeArgContext> shapeArgs,
            ScopeNode scope,
            ParserRuleContext site) {
        if (shapeArgs.isEmpty()) {
            return TensorShape.SCALAR;
        }
        List<ShapeItem> items = new ArrayList<>(shapeArgs.size());
        Set<String> seenLabels = new HashSet<>();
        boolean seenSpread = false;
        for (BabbleParser.TypeArgContext arg : shapeArgs) {
            if (arg instanceof BabbleParser.LabeledDimArgContext lda) {
                String label = lda.label.getText();
                if (!seenLabels.add(label)) {
                    ann.checker.warn("Duplicate axis label in tensor shape: " + label, lda);
                    return null;
                }
                DimExpr d = resolveDimExpr(ann, lda.dimExpr(), scope, List.of());
                if (d == null) {
                    return null;
                }
                items.add(new ShapeItem.Axis(label, d));
            } else if (arg instanceof BabbleParser.DimExprArgContext dea) {
                DimExpr d = resolveDimExprNonType(ann, dea.dimExprNonType(), scope, List.of());
                if (d == null) {
                    return null;
                }
                items.add(new ShapeItem.Axis(null, d));
            } else if (arg instanceof BabbleParser.TypeOrDimRefArgContext ref) {
                String bare = bareUnqualifiedId(ref.type());
                if (ref.pack != null) {
                    if (seenSpread) {
                        ann.checker.warn(
                                "At most one shape spread (...) is allowed in a tensor shape", ref);
                        return null;
                    }
                    seenSpread = true;
                    if ("dyn".equals(bare)) {
                        items.add(new ShapeItem.Spread(null));
                        continue;
                    }
                    Type.TypeVar sv = bare != null ? ann.resolveTypeVar(bare, ref, scope) : null;
                    if (sv != null && sv.isShape()) {
                        items.add(new ShapeItem.Spread(sv));
                        continue;
                    }
                    ann.checker.warn(
                            "Expected shape parameter or 'dyn' before '...' in tensor shape, got "
                                    + ref.getText(),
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
                                    pathParts.get(0),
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
                ann.checker.warn("Unknown dimension in tensor shape: " + ref.getText(), ref);
                return null;
            }
        }
        return new TensorShape(items);
    }

    static List<String> extractSimpleDimPath(BabbleParser.TypeContext type) {
        if (type == null || type.capPrefix() != null) {
            return null;
        }
        BabbleParser.SimpleTypeContext simple = TypeAnnotations.singleSimpleType(type);
        if (simple == null
                || simple.OF() != null
                || simple.nullMod != null
                || simple.typeName() == null
                || simple.typeName().ident().isEmpty()) {
            return null;
        }
        return ScopeAnalysis.simpleTypePath(simple);
    }

    /** Parses a `dimExpr` grammar node into an AST-free validated {@link DimExpr}. */
    static DimExpr resolveDimExpr(
            TypeAnnotations ann,
            BabbleParser.DimExprContext ctx,
            ScopeNode scope,
            List<Type.TypeVar> localVars) {
        DimExpr cur = resolveDimMul(ann, ctx.dimMul(0), scope, localVars);
        if (cur == null) {
            return null;
        }
        for (int i = 1; i < ctx.dimMul().size(); i++) {
            DimExpr rhs = resolveDimMul(ann, ctx.dimMul(i), scope, localVars);
            if (rhs == null) {
                return null;
            }
            String op = ctx.getChild(2 * i - 1).getText();
            cur = "+".equals(op) ? new DimExpr.Add(cur, rhs) : new DimExpr.Sub(cur, rhs);
        }
        return validateAndSimplify(ann, cur, ctx);
    }

    private static DimExpr resolveDimMul(
            TypeAnnotations ann,
            BabbleParser.DimMulContext ctx,
            ScopeNode scope,
            List<Type.TypeVar> localVars) {
        DimExpr cur = resolveDimAtom(ann, ctx.dimAtom(0), scope, localVars);
        if (cur == null) {
            return null;
        }
        for (int i = 1; i < ctx.dimAtom().size(); i++) {
            DimExpr rhs = resolveDimAtom(ann, ctx.dimAtom(i), scope, localVars);
            if (rhs == null) {
                return null;
            }
            String op = ctx.getChild(2 * i - 1).getText();
            cur = "*".equals(op) ? new DimExpr.Mul(cur, rhs) : new DimExpr.Div(cur, rhs);
        }
        return cur;
    }

    private static DimExpr resolveDimAtom(
            TypeAnnotations ann,
            BabbleParser.DimAtomContext ctx,
            ScopeNode scope,
            List<Type.TypeVar> localVars) {
        if (ctx.INT() != null) {
            return parseIntDim(ann, ctx.INT().getText(), ctx);
        }
        if (ctx.dimPath() != null) {
            return resolveDimPathCtx(ann, ctx.dimPath(), scope, localVars);
        }
        return resolveDimExpr(ann, ctx.dimExpr(), scope, localVars);
    }

    static DimExpr resolveDimExprNonType(
            TypeAnnotations ann,
            BabbleParser.DimExprNonTypeContext ctx,
            ScopeNode scope,
            List<Type.TypeVar> localVars) {
        DimExpr cur =
                ctx.dimMulNonType() != null
                        ? resolveDimMulNonType(ann, ctx.dimMulNonType(), scope, localVars)
                        : resolveDimAtomId(ann, ctx.dimAtomId(), scope, localVars);
        if (cur == null) {
            return null;
        }
        for (int i = 0; i < ctx.dimMul().size(); i++) {
            DimExpr rhs = resolveDimMul(ann, ctx.dimMul(i), scope, localVars);
            if (rhs == null) {
                return null;
            }
            String op = ctx.getChild(2 * i + 1).getText();
            cur = "+".equals(op) ? new DimExpr.Add(cur, rhs) : new DimExpr.Sub(cur, rhs);
        }
        return validateAndSimplify(ann, cur, ctx);
    }

    private static DimExpr resolveDimMulNonType(
            TypeAnnotations ann,
            BabbleParser.DimMulNonTypeContext ctx,
            ScopeNode scope,
            List<Type.TypeVar> localVars) {
        DimExpr cur =
                ctx.dimAtomNonType() != null
                        ? resolveDimAtomNonType(ann, ctx.dimAtomNonType(), scope, localVars)
                        : resolveDimAtomId(ann, ctx.dimAtomId(), scope, localVars);
        if (cur == null) {
            return null;
        }
        for (int i = 0; i < ctx.dimAtom().size(); i++) {
            DimExpr rhs = resolveDimAtom(ann, ctx.dimAtom(i), scope, localVars);
            if (rhs == null) {
                return null;
            }
            String op = ctx.getChild(2 * i + 1).getText();
            cur = "*".equals(op) ? new DimExpr.Mul(cur, rhs) : new DimExpr.Div(cur, rhs);
        }
        return cur;
    }

    private static DimExpr resolveDimAtomNonType(
            TypeAnnotations ann,
            BabbleParser.DimAtomNonTypeContext ctx,
            ScopeNode scope,
            List<Type.TypeVar> localVars) {
        if (ctx.INT() != null) {
            return parseIntDim(ann, ctx.INT().getText(), ctx);
        }
        if (ctx.THIS() != null) {
            List<String> fields = new ArrayList<>(ctx.memberName().size());
            for (BabbleParser.MemberNameContext m : ctx.memberName()) {
                fields.add(m.getText());
            }
            return resolveDimPathParts(ann, "this", fields, ctx, scope, localVars);
        }
        return resolveDimExprNonType(ann, ctx.dimExprNonType(), scope, localVars);
    }

    private static DimExpr resolveDimAtomId(
            TypeAnnotations ann,
            BabbleParser.DimAtomIdContext ctx,
            ScopeNode scope,
            List<Type.TypeVar> localVars) {
        if (ctx.dimPath() != null) {
            return resolveDimPathCtx(ann, ctx.dimPath(), scope, localVars);
        }
        return resolveDimAtomId(ann, ctx.dimAtomId(), scope, localVars);
    }

    static DimExpr resolveDimPathCtx(
            TypeAnnotations ann,
            BabbleParser.DimPathContext ctx,
            ScopeNode scope,
            List<Type.TypeVar> localVars) {
        String root = ctx.THIS() != null ? "this" : ctx.ID().getText();
        List<String> fields = new ArrayList<>(ctx.memberName().size());
        for (BabbleParser.MemberNameContext m : ctx.memberName()) {
            fields.add(m.getText());
        }
        return resolveDimPathParts(ann, root, fields, ctx, scope, localVars);
    }

    static DimExpr resolveDimPathParts(
            TypeAnnotations ann,
            String root,
            List<String> fields,
            ParserRuleContext site,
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

    private static DimExpr parseIntDim(TypeAnnotations ann, String raw, ParserRuleContext site) {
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

    private static DimExpr validateAndSimplify(
            TypeAnnotations ann, DimExpr expr, ParserRuleContext site) {
        DimAlgebra.ValidationResult res = DimAlgebra.validate(expr);
        if (!res.isOk()) {
            ann.checker.warn(res.errorMessage(), site);
            return null;
        }
        return DimAlgebra.simplify(expr);
    }
}
