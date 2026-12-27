package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.types.ConstraintStore;
import org.babblelang.analysis.types.DimAlgebra;
import org.babblelang.analysis.types.TensorTypeAlgebra;
import org.babblelang.analysis.types.TuplePackAlgebra;
import org.babblelang.analysis.types.TypeAlgebra;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstText;
import org.babblelang.ast.AstType;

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
        return TensorTypeAlgebra.relateTensor(algebra, store, sub, target, mode);
    }

    static boolean relateDimArg(
            TypeAlgebra algebra, ConstraintStore store, Type sub, Type.DimArg target) {
        return TensorTypeAlgebra.relateDimArg(algebra, store, sub, target);
    }

    static boolean relateShapeArg(
            TypeAlgebra algebra, ConstraintStore store, Type sub, Type.ShapeArg target) {
        return TensorTypeAlgebra.relateShapeArg(algebra, store, sub, target);
    }

    static boolean resolveDeferredDimEqs(ConstraintStore store, List<DimConstraint> constraints) {
        return TensorTypeAlgebra.resolveDeferredDimEqs(store, constraints);
    }

    /**
     * Checks all explicit {@link DimConstraint}s on a generic function or type after solving its
     * type/dim arguments ({@code BIP033-D3}).
     */
    static boolean checkDimConstraints(
            TypeChecker checker,
            List<DimConstraint> constraints,
            Map<TypeVar, Type> env,
            ConstraintStore store,
            AstNode site) {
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
            List<TypeVar> vars,
            List<Type> args,
            AstType.TypeArgs typeArgsCtx,
            AstNode fallbackSite) {
        for (int i = 0; i < vars.size() && i < args.size(); i++) {
            TypeVar tv = vars.get(i);
            Type arg = args.get(i);
            AstNode errNode =
                    typeArgsCtx != null
                            ? TypeAnnotations.typeArgumentNode(typeArgsCtx, i)
                            : fallbackSite;
            if (tv.isDim()) {
                if (arg instanceof Type.DimArg) {
                    continue;
                }
                if (arg instanceof TypeVar av && av.isDim()) {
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
                if (arg instanceof TypeVar av && av.isShape()) {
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

    /** Applies explicit type/dim/shape arguments to a generic {@link FunctionType}. */
    static Type applyFunctionTypes(
            CallSolver solver,
            TypeChecker checker,
            AstExpr.TypeApply ctx,
            FunctionType fn,
            List<Type> explicitTypeArgs) {
        if (fn.typeParameters().isEmpty()) {
            checker.warn(AstText.compact(ctx.target()) + " is not generic", ctx.typeArgs());
            return Type.ERROR;
        }
        if (fn.typeParameters().size() != explicitTypeArgs.size()) {
            checker.warn(
                    "Wrong number of type arguments: expected "
                            + fn.typeParameters().size()
                            + ", got "
                            + explicitTypeArgs.size(),
                    ctx.typeArgs());
            return Type.ERROR;
        }
        List<Type> mutableArgs = new ArrayList<>(explicitTypeArgs);
        if (!validateAndNormalizeKindedArgs(
                checker, fn.typeParameters(), mutableArgs, ctx.typeArgs(), ctx)) {
            return Type.ERROR;
        }
        Map<TypeVar, Type> env = new HashMap<>();
        for (int i = 0; i < mutableArgs.size(); i++) {
            env.put(fn.typeParameters().get(i), mutableArgs.get(i));
        }
        if (!solver.checkBabbleBoundsPublic(fn.typeParameters(), env, ctx, ctx.typeArgs())) {
            return Type.ERROR;
        }
        if (!checkDimConstraints(checker, fn.dimConstraints(), env, null, ctx)) {
            return Type.ERROR;
        }
        TypeAlgebra.BadArraySubstitution badFnArr = null;
        for (CallableParam p : fn.parameters()) {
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
                    TypeAnnotations.typeArgumentNode(ctx.typeArgs(), Math.max(0, idx)));
            return Type.ERROR;
        }
        List<CallableParam> substitutedParams =
                TuplePackAlgebra.substituteFunctionParams(checker.algebra, fn, env);
        Type substitutedResult = checker.algebra.substitute(fn.result(), env);
        FunctionType specialized =
                new FunctionType(
                        List.of(),
                        substitutedParams,
                        substitutedResult,
                        fn.returnCapability(),
                        fn.effects(),
                        fn.forwardedEffectParams(),
                        fn.capturedCallings());
        AstExpr.Fn lit = checker.walk.functionLiterals.get(fn);
        if (lit != null) {
            checker.walk.functionLiterals.put(specialized, lit);
        }
        return specialized;
    }
}
