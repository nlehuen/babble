package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.analysis.model.Type;
import org.babblelang.parser.BabbleParser;

/**
 * Call-site shape/dim unification, label-preserving generic instantiation, monomial dim solving,
 * single-{@code dyn} existential capture, and {@link DimConstraint} verification for {@link
 * Type.Tensor} ({@code BIP033-D2}, {@code D3}, {@code D4}, {@code D6}).
 *
 * <p>AST-free except for error-location reporting in {@link #checkDimConstraints}.
 */
final class TensorCallSolver {
    private TensorCallSolver() {}

    /**
     * Relates {@code sub} against {@code target} ({@link Type.Tensor}), performing call-site
     * unification when {@code store != null} or static subtyping when {@code store == null}.
     */
    static boolean relateTensor(
            TypeAlgebra algebra,
            ConstraintStore store,
            Type sub,
            Type.Tensor target,
            TypeAlgebra.RelateMode mode) {
        if (!(sub instanceof Type.Tensor src)) {
            return false;
        }
        List<DimConstraint> constraints = algebra.activeDimConstraints();
        if (store == null) {
            if (!src.element().equals(target.element())) {
                return false;
            }
            return TensorTypeAlgebra.checkShapeSubtype(src.shape(), target.shape(), constraints)
                    .ok();
        }
        // Element dtype unification / exact match (tensor dtypes are strictly invariant!).
        Type se = src.element();
        Type te = target.element();
        if (store.isSolving(te)) {
            Type.TypeVar tv = (Type.TypeVar) te;
            Type prev = store.lower(tv);
            if (prev != null && !prev.equals(se)) {
                return false;
            }
            if (!store.addLower(tv, se)) {
                return false;
            }
        } else if (store.isSolving(se)) {
            Type.TypeVar tv = (Type.TypeVar) se;
            if (!store.addUpper(tv, te)) {
                return false;
            }
        } else if (!se.equals(te)) {
            return false;
        }
        return unifyShapes(store, src.shape(), target.shape(), constraints);
    }

    static boolean relateDimArg(
            TypeAlgebra algebra, ConstraintStore store, Type sub, Type.DimArg target) {
        if (!(sub instanceof Type.DimArg src)) {
            return false;
        }
        if (store == null) {
            return TensorTypeAlgebra.checkAxisSubtype(
                            new ShapeItem.Axis(src.label(), src.dim()),
                            new ShapeItem.Axis(target.label(), target.dim()),
                            algebra.activeDimConstraints())
                    .ok();
        }
        return unifyAxis(
                store,
                new ShapeItem.Axis(src.label(), src.dim()),
                new ShapeItem.Axis(target.label(), target.dim()),
                algebra.activeDimConstraints());
    }

    static boolean relateShapeArg(
            TypeAlgebra algebra, ConstraintStore store, Type sub, Type.ShapeArg target) {
        if (!(sub instanceof Type.ShapeArg src)) {
            return false;
        }
        if (store == null) {
            return TensorTypeAlgebra.checkShapeSubtype(
                            src.shape(), target.shape(), algebra.activeDimConstraints())
                    .ok();
        }
        return unifyShapes(store, src.shape(), target.shape(), algebra.activeDimConstraints());
    }

    private static boolean unifyShapes(
            ConstraintStore store,
            TensorShape src,
            TensorShape target,
            List<DimConstraint> constraints) {
        if (target.isDynRank()) {
            return true;
        }
        int tgtSpread = target.spreadIndex();
        int srcSpread = src.spreadIndex();
        if (tgtSpread < 0 && srcSpread < 0) {
            if (src.items().size() != target.items().size()) {
                return false;
            }
            for (int i = 0; i < src.items().size(); i++) {
                if (!unifyAxis(
                        store,
                        (ShapeItem.Axis) src.items().get(i),
                        (ShapeItem.Axis) target.items().get(i),
                        constraints)) {
                    return false;
                }
            }
            return true;
        }
        if (tgtSpread >= 0) {
            ShapeItem.Spread ts = (ShapeItem.Spread) target.items().get(tgtSpread);
            int prefixLen = tgtSpread;
            int suffixLen = target.items().size() - tgtSpread - 1;
            if (srcSpread < 0) {
                if (src.items().size() < prefixLen + suffixLen) {
                    return false;
                }
                for (int i = 0; i < prefixLen; i++) {
                    if (!unifyAxis(
                            store,
                            (ShapeItem.Axis) src.items().get(i),
                            (ShapeItem.Axis) target.items().get(i),
                            constraints)) {
                        return false;
                    }
                }
                for (int i = 0; i < suffixLen; i++) {
                    if (!unifyAxis(
                            store,
                            (ShapeItem.Axis) src.items().get(src.items().size() - suffixLen + i),
                            (ShapeItem.Axis) target.items().get(tgtSpread + 1 + i),
                            constraints)) {
                        return false;
                    }
                }
                if (ts.var() != null && store.isSolving(ts.var())) {
                    List<ShapeItem> middle =
                            src.items().subList(prefixLen, src.items().size() - suffixLen);
                    return bindShapeVar(store, ts.var(), new TensorShape(middle), constraints);
                }
                return ts.isDynSpread();
            }
            // Both have spreads: match prefix/suffix around spread.
            if (srcSpread < prefixLen || (src.items().size() - srcSpread - 1) < suffixLen) {
                return false;
            }
            for (int i = 0; i < prefixLen; i++) {
                if (!unifyAxis(
                        store,
                        (ShapeItem.Axis) src.items().get(i),
                        (ShapeItem.Axis) target.items().get(i),
                        constraints)) {
                    return false;
                }
            }
            for (int i = 0; i < suffixLen; i++) {
                if (!unifyAxis(
                        store,
                        (ShapeItem.Axis) src.items().get(src.items().size() - suffixLen + i),
                        (ShapeItem.Axis) target.items().get(tgtSpread + 1 + i),
                        constraints)) {
                    return false;
                }
            }
            if (ts.var() != null && store.isSolving(ts.var())) {
                List<ShapeItem> middle =
                        src.items().subList(prefixLen, src.items().size() - suffixLen);
                return bindShapeVar(store, ts.var(), new TensorShape(middle), constraints);
            }
            return ts.isDynSpread()
                    || Objects.equals(
                            ts.var(), ((ShapeItem.Spread) src.items().get(srcSpread)).var());
        }
        return false;
    }

    private static boolean bindShapeVar(
            ConstraintStore store,
            Type.TypeVar sv,
            TensorShape actual,
            List<DimConstraint> constraints) {
        Type prev = store.lower(sv);
        if (prev instanceof Type.ShapeArg prevSa) {
            if (!TensorTypeAlgebra.checkShapeSubtype(actual, prevSa.shape(), constraints).ok()
                    || !TensorTypeAlgebra.checkShapeSubtype(prevSa.shape(), actual, constraints)
                            .ok()) {
                return false;
            }
            return true;
        }
        return store.setExact(sv, new Type.ShapeArg(actual));
    }

    private static boolean unifyAxis(
            ConstraintStore store,
            ShapeItem.Axis src,
            ShapeItem.Axis target,
            List<DimConstraint> constraints) {
        // Explicit target label must match source label (directional labels, BIP033-D6).
        if (target.label() != null) {
            if (src.label() == null || !target.label().equals(src.label())) {
                return false;
            }
        }
        if (target.dim() instanceof DimExpr.Dyn) {
            return true;
        }
        // Single-variable target dim: direct binding + single-dyn existential capture (BIP033-D4).
        if (target.dim() instanceof DimExpr.Var tv && store.isSolving(tv.var())) {
            return bindDimVar(store, tv.var(), src.dim(), src.label(), constraints);
        }
        // Compound target dim expression containing solving dim vars (e.g., H * 64 vs 768).
        if (mentionsSolvingDim(store, target.dim())) {
            if (src.dim() instanceof DimExpr.Dyn) {
                return false;
            }
            Map<Type.TypeVar, DimExpr> dimMap = new LinkedHashMap<>();
            for (Type.TypeVar sv : store.solving()) {
                if (sv.isDim() && store.lower(sv) instanceof Type.DimArg da) {
                    dimMap.put(sv, da.dim());
                }
            }
            if (!DimAlgebra.unify(target.dim(), src.dim(), dimMap, constraints)) {
                // Defer multi-variable compound equations (e.g. H * D == 12) until later
                // parameters bind one of the factors.
                if (countUnboundSolvingDims(store, target.dim()) > 1) {
                    store.addDeferredDimEq(target.dim(), src.dim());
                    return true;
                }
                return false;
            }
            for (Map.Entry<Type.TypeVar, DimExpr> e : dimMap.entrySet()) {
                if (store.isSolving(e.getKey()) && store.lower(e.getKey()) == null) {
                    if (!store.setExact(e.getKey(), new Type.DimArg(e.getValue(), null))) {
                        return false;
                    }
                }
            }
            return true;
        }
        return TensorTypeAlgebra.checkAxisSubtype(src, target, constraints).ok();
    }

    /**
     * Resolves deferred multi-variable dimension equations (e.g. {@code H * D == 12} after {@code H
     * = 3} is learned from another parameter) in a fixed-point loop.
     */
    static boolean resolveDeferredDimEqs(ConstraintStore store, List<DimConstraint> constraints) {
        List<ConstraintStore.DimEquation> eqs = store.deferredDimEqs();
        if (eqs.isEmpty()) {
            return true;
        }
        List<ConstraintStore.DimEquation> pending = new ArrayList<>(eqs);
        boolean progress = true;
        while (progress && !pending.isEmpty()) {
            progress = false;
            Map<Type.TypeVar, DimExpr> dimMap = new LinkedHashMap<>();
            for (Type.TypeVar sv : store.solving()) {
                if (sv.isDim() && store.lower(sv) instanceof Type.DimArg da) {
                    dimMap.put(sv, da.dim());
                }
            }
            List<ConstraintStore.DimEquation> remaining = new ArrayList<>();
            for (ConstraintStore.DimEquation eq : pending) {
                Map<Type.TypeVar, DimExpr> copy = new LinkedHashMap<>(dimMap);
                if (DimAlgebra.unify(eq.target(), eq.actual(), copy, constraints)) {
                    for (Map.Entry<Type.TypeVar, DimExpr> e : copy.entrySet()) {
                        if (store.isSolving(e.getKey()) && store.lower(e.getKey()) == null) {
                            if (!store.setExact(e.getKey(), new Type.DimArg(e.getValue(), null))) {
                                return false;
                            }
                            dimMap.put(e.getKey(), e.getValue());
                            progress = true;
                        }
                    }
                } else {
                    remaining.add(eq);
                }
            }
            pending = remaining;
        }
        return pending.isEmpty();
    }

    private static int countUnboundSolvingDims(ConstraintStore store, DimExpr expr) {
        java.util.Set<Type.TypeVar> vars = new java.util.HashSet<>();
        collectUnboundSolvingDims(store, expr, vars);
        return vars.size();
    }

    private static void collectUnboundSolvingDims(
            ConstraintStore store, DimExpr expr, java.util.Set<Type.TypeVar> out) {
        switch (expr) {
            case DimExpr.Var v -> {
                if (store.isSolving(v.var()) && store.lower(v.var()) == null) {
                    out.add(v.var());
                }
            }
            case DimExpr.Add a -> {
                collectUnboundSolvingDims(store, a.left(), out);
                collectUnboundSolvingDims(store, a.right(), out);
            }
            case DimExpr.Sub s -> {
                collectUnboundSolvingDims(store, s.left(), out);
                collectUnboundSolvingDims(store, s.right(), out);
            }
            case DimExpr.Mul m -> {
                collectUnboundSolvingDims(store, m.left(), out);
                collectUnboundSolvingDims(store, m.right(), out);
            }
            case DimExpr.Div d -> {
                collectUnboundSolvingDims(store, d.left(), out);
                collectUnboundSolvingDims(store, d.right(), out);
            }
            case DimExpr.Const ignored -> {}
            case DimExpr.Dyn ignored -> {}
            case DimExpr.Path ignored -> {}
        }
    }

    private static boolean bindDimVar(
            ConstraintStore store,
            Type.TypeVar dv,
            DimExpr actualDim,
            String actualLabel,
            List<DimConstraint> constraints) {
        Type prev = store.lower(dv);
        if (actualDim instanceof DimExpr.Dyn) {
            // Single-occurrence dyn existential capture (BIP033-D4): allowed ONLY if dv has not
            // been bound before! Second occurrence (dyn vs dyn or static vs dyn) is REJECTED.
            if (prev != null || store.isDynCaptured(dv)) {
                store.recordDynConflict(dv.name());
                return false;
            }
            store.markDynCaptured(dv);
            return store.setExact(dv, new Type.DimArg(TensorShape.DYN_DIM, actualLabel));
        }
        if (store.isDynCaptured(dv)) {
            store.recordDynConflict(dv.name());
            return false;
        }
        if (prev instanceof Type.DimArg prevDa) {
            if (!DimAlgebra.areEquivalent(prevDa.dim(), actualDim, constraints)) {
                return false;
            }
            // If two positions bind the same dim var with different labels, drop captured label.
            if (!Objects.equals(prevDa.label(), actualLabel) && prevDa.label() != null) {
                return store.setExact(dv, new Type.DimArg(prevDa.dim(), null));
            }
            return true;
        }
        return store.setExact(dv, new Type.DimArg(DimAlgebra.simplify(actualDim), actualLabel));
    }

    private static boolean mentionsSolvingDim(ConstraintStore store, DimExpr expr) {
        return switch (expr) {
            case DimExpr.Var v -> store.isSolving(v.var());
            case DimExpr.Add a ->
                    mentionsSolvingDim(store, a.left()) || mentionsSolvingDim(store, a.right());
            case DimExpr.Sub s ->
                    mentionsSolvingDim(store, s.left()) || mentionsSolvingDim(store, s.right());
            case DimExpr.Mul m ->
                    mentionsSolvingDim(store, m.left()) || mentionsSolvingDim(store, m.right());
            case DimExpr.Div d ->
                    mentionsSolvingDim(store, d.left()) || mentionsSolvingDim(store, d.right());
            case DimExpr.Const ignored -> false;
            case DimExpr.Dyn ignored -> false;
            case DimExpr.Path ignored -> false;
        };
    }

    /**
     * Checks all explicit {@link DimConstraint}s on a generic function or type after solving its
     * type/dim arguments ({@code BIP033-D3}).
     */
    static boolean checkDimConstraints(
            TypeChecker checker,
            List<DimConstraint> constraints,
            Map<Type.TypeVar, Type> env,
            ConstraintStore store,
            ParserRuleContext site) {
        if (store != null && store.dynConflictName() != null) {
            checker.warn(
                    "Cannot unify distinct dyn dimensions for dim "
                            + store.dynConflictName()
                            + ": unpack with .withDims(...) and narrow with 'as'",
                    site);
            return false;
        }
        if (constraints == null || constraints.isEmpty()) {
            return true;
        }
        List<DimConstraint> active = checker.activeDimConstraints();
        for (DimConstraint c : constraints) {
            DimConstraint sub = c.substitute(env);
            if (sub.left().hasDyn() || sub.right().hasDyn()) {
                checker.warn(
                        "Cannot unify distinct dyn dimensions for constraint "
                                + c.format()
                                + ": unpack with .withDims(...) and narrow with 'as'",
                        site);
                return false;
            }
            if (!DimAlgebra.areEquivalent(sub.left(), sub.right(), active)) {
                checker.warn(
                        "Dimension constraint failed: expected "
                                + c.format()
                                + ", got "
                                + sub.left().format()
                                + " == "
                                + sub.right().format(),
                        site);
                return false;
            }
        }
        return true;
    }

    /**
     * Validates explicit type arguments against kinded {@code dim}/{@code shape} parameters and
     * normalizes bare {@code TypeVar} refs into {@link Type.DimArg}/{@link Type.ShapeArg}.
     */
    static boolean validateAndNormalizeKindedArgs(
            TypeChecker checker,
            List<Type.TypeVar> vars,
            List<Type> args,
            BabbleParser.TypeArgumentsContext typeArgsCtx,
            ParserRuleContext fallbackSite) {
        for (int i = 0; i < vars.size() && i < args.size(); i++) {
            Type.TypeVar tv = vars.get(i);
            Type arg = args.get(i);
            ParserRuleContext errNode =
                    typeArgsCtx != null
                            ? TypeAnnotations.typeArgumentNode(typeArgsCtx, i)
                            : fallbackSite;
            if (tv.isDim()) {
                if (arg instanceof Type.DimArg) {
                    continue;
                }
                if (arg instanceof Type.TypeVar av && av.isDim()) {
                    args.set(i, new Type.DimArg(new DimExpr.Var(av), null));
                    continue;
                }
                checker.warn(
                        "Expected dimension argument for dim parameter "
                                + tv.name()
                                + ", got "
                                + arg,
                        errNode);
                return false;
            }
            if (tv.isShape()) {
                if (arg instanceof Type.ShapeArg) {
                    continue;
                }
                if (arg instanceof Type.TypeVar av && av.isShape()) {
                    args.set(
                            i,
                            new Type.ShapeArg(new TensorShape(List.of(new ShapeItem.Spread(av)))));
                    continue;
                }
                checker.warn(
                        "Expected shape argument for shape parameter " + tv.name() + ", got " + arg,
                        errNode);
                return false;
            }
            if (arg instanceof Type.DimArg || arg instanceof Type.ShapeArg) {
                checker.warn(
                        "Expected type argument for type parameter " + tv.name() + ", got " + arg,
                        errNode);
                return false;
            }
        }
        return true;
    }

    /** Formats a specific diagnostic message when tensor subsumption fails. */
    static String mismatchMessage(
            Type.Tensor got, Type.Tensor expected, List<DimConstraint> constraints) {
        if (!got.element().equals(expected.element())) {
            return "Tensor dtype mismatch: expected "
                    + expected.element()
                    + ", got "
                    + got.element()
                    + " (use .cast of "
                    + expected.element()
                    + " ())";
        }
        TensorTypeAlgebra.ShapeCheck check =
                TensorTypeAlgebra.checkShapeSubtype(got.shape(), expected.shape(), constraints);
        if (!check.ok() && check.reason() != null) {
            return check.reason();
        }
        return "Type error: expected " + expected + ", got " + got;
    }

    /** Applies explicit type/dim/shape arguments to a generic {@link Type.Function}. */
    static Type applyFunctionTypes(
            CallSolver solver,
            TypeChecker checker,
            BabbleParser.TypeApplyContext ctx,
            Type.Function fn,
            List<Type> explicitTypeArgs) {
        if (fn.typeParameters().isEmpty()) {
            checker.warn(ctx.nonOrExpr().getText() + " is not generic", ctx.typeArguments());
            return Type.ERROR;
        }
        if (fn.typeParameters().size() != explicitTypeArgs.size()) {
            checker.warn(
                    "Wrong number of type arguments: expected "
                            + fn.typeParameters().size()
                            + ", got "
                            + explicitTypeArgs.size(),
                    ctx.typeArguments());
            return Type.ERROR;
        }
        List<Type> mutableArgs = new ArrayList<>(explicitTypeArgs);
        if (!validateAndNormalizeKindedArgs(
                checker, fn.typeParameters(), mutableArgs, ctx.typeArguments(), ctx)) {
            return Type.ERROR;
        }
        Map<Type.TypeVar, Type> env = new HashMap<>();
        for (int i = 0; i < mutableArgs.size(); i++) {
            env.put(fn.typeParameters().get(i), mutableArgs.get(i));
        }
        if (!solver.checkBabbleBoundsPublic(fn.typeParameters(), env, ctx, ctx.typeArguments())) {
            return Type.ERROR;
        }
        if (!checkDimConstraints(checker, fn.dimConstraints(), env, null, ctx)) {
            return Type.ERROR;
        }
        TypeAlgebra.BadArraySubstitution badFnArr = null;
        for (Type.Parameter p : fn.parameters()) {
            badFnArr = checker.algebra.findPrimitiveArraySubstitution(p.type(), env);
            if (badFnArr != null) {
                break;
            }
        }
        if (badFnArr == null) {
            badFnArr = checker.algebra.findPrimitiveArraySubstitution(fn.result(), env);
        }
        if (badFnArr != null) {
            int idx = badFnArr.cause() != null ? fn.typeParameters().indexOf(badFnArr.cause()) : 0;
            checker.warn(
                    badFnArr.message(),
                    TypeAnnotations.typeArgumentNode(ctx.typeArguments(), Math.max(0, idx)));
            return Type.ERROR;
        }
        List<Type.Parameter> substitutedParams =
                TuplePackAlgebra.substituteFunctionParams(checker.algebra, fn, env);
        Type substitutedResult = checker.algebra.substitute(fn.result(), env);
        Type.Function specialized =
                new Type.Function(
                        List.of(),
                        substitutedParams,
                        substitutedResult,
                        fn.returnCapability(),
                        fn.effects(),
                        fn.forwardedEffectParams(),
                        fn.capturedCallings());
        BabbleParser.FunctionLiteralContext lit = checker.walk.functionLiterals.get(fn);
        if (lit != null) {
            checker.walk.functionLiterals.put(specialized, lit);
        }
        return specialized;
    }
}
