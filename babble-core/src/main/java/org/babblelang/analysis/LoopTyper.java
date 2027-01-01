package org.babblelang.analysis;

import org.babblelang.analysis.model.ForIterableInfo;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.types.JavaTypeBridge;
import org.babblelang.analysis.types.TypeAlgebra;
import org.babblelang.analysis.types.TypeDisplay;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;

/**
 * Loop expression ({@code while} and {@code for}) typing rules extracted from {@link
 * ExpressionTyper} ({@code BIP098-D4}).
 */
final class LoopTyper {
    private LoopTyper() {}

    static Type visitWhileExpression(
            TypeChecker checker,
            AstExpr.While ctx,
            Type expected,
            TypeChecker.Role role,
            boolean borrowExpected) {
        checker.walk.env = checker.narrowing.evictMutatedBy(checker.walk.env, ctx);
        checker.synth(ctx.test());
        TypeEnv afterTest = checker.walk.env;
        TypeEnv.Refinement refinement = checker.narrowing.extractRefinement(ctx.test());
        Type blockExpected =
                (expected == Type.ANY || expected == Type.NULLABLE_ANY) ? expected : null;
        checker.walk.env = afterTest.apply(refinement.whenTrue(), refinement.whenTrueDims());
        TypeChecker.LoopContext loop =
                new TypeChecker.LoopContext(
                        expected != null && expected != Type.ERROR && role.isUsed()
                                ? expected
                                : null);
        checker.walk.loopStack.push(loop);
        Type bodyType;
        try {
            bodyType = checker.type(ctx.body(), blockExpected, role, borrowExpected);
        } finally {
            checker.walk.loopStack.pop();
        }
        checker.walk.env =
                TypeEnv.joinBranches(afterTest, checker.walk.env, afterTest, checker.algebra);
        return finishLoop(
                checker, ctx, ctx.body(), "while", bodyType, loop, expected, role, borrowExpected);
    }

    static Type visitForExpression(
            TypeChecker checker,
            AstExpr.For ctx,
            Type expected,
            TypeChecker.Role role,
            boolean borrowExpected) {
        Type iterType = checker.synth(ctx.iterable());
        ForIterableInfo info = resolveIterableInfo(checker, iterType, ctx);
        if (info != null) {
            checker.walk.forInfos.put(ctx, info);
        }
        Type elemType = info != null ? info.elemType() : Type.ERROR;
        Type loopVarType = elemType;
        if (ctx.varType() != null) {
            Type declared = checker.annotator.annotation(ctx.varType(), checker.scopeOf(ctx));
            if (declared != Type.ERROR) {
                if (elemType != Type.ERROR && !checker.algebra.assignable(elemType, declared)) {
                    checker.reportTypeMismatch(elemType, declared, ctx.varType());
                }
                int targetRank = checker.algebra.wideningRank(elemType, declared);
                if (targetRank >= 0) {
                    checker.walk.widened.merge(ctx, targetRank, Math::max);
                }
                if (TypeAlgebra.mayContainBabbleCallable(elemType)) {
                    JavaTypeBridge.JavaSamResolution.Valid valid =
                            checker.callableTyper.resolveSamTargetForFlow(elemType, declared);
                    if (valid != null) {
                        checker.walk.forElemSamTargets.put(ctx, valid.toTarget());
                    }
                }
                Type.Tensor elemTensor =
                        checker.callableTyper.tensorCoercionTarget(elemType, declared);
                if (elemTensor != null) {
                    checker.walk.forElemTensorCoercions.put(ctx, elemTensor);
                }
                loopVarType = declared;
            } else {
                loopVarType = Type.ERROR;
            }
        }
        checker.walk.declarationTypes.put(ctx, loopVarType);
        checker.walk.env = checker.narrowing.evictMutatedBy(checker.walk.env, ctx);
        TypeEnv beforeLoop = checker.walk.env;
        Type blockExpected =
                (expected == Type.ANY || expected == Type.NULLABLE_ANY) ? expected : null;
        TypeChecker.LoopContext loop =
                new TypeChecker.LoopContext(
                        expected != null && expected != Type.ERROR && role.isUsed()
                                ? expected
                                : null);
        checker.walk.loopStack.push(loop);
        Type bodyType;
        try {
            bodyType = checker.type(ctx.body(), blockExpected, role, borrowExpected);
        } finally {
            checker.walk.loopStack.pop();
        }
        checker.walk.env =
                TypeEnv.joinBranches(beforeLoop, checker.walk.env, beforeLoop, checker.algebra);
        return finishLoop(
                checker, ctx, ctx.body(), "for", bodyType, loop, expected, role, borrowExpected);
    }

    private static Type finishLoop(
            TypeChecker checker,
            AstNode loopCtx,
            AstExpr.Block loopBlock,
            String loopName,
            Type bodyType,
            TypeChecker.LoopContext loop,
            Type expected,
            TypeChecker.Role role,
            boolean borrowExpected) {
        boolean used = role.isUsed();
        if (expected != null && expected != Type.ERROR && used) {
            if (bodyType != Type.NOTHING) {
                if (borrowExpected) {
                    checker.subsumesBorrow(loopBlock, bodyType, expected);
                } else {
                    checker.subsumes(loopBlock, bodyType, expected);
                }
            }
            for (int i = 0; i < loop.breaks.size(); i++) {
                if (borrowExpected) {
                    checker.subsumesBorrow(
                            loop.breaks.get(i).value(), loop.breakTypes.get(i), expected);
                } else {
                    checker.subsumes(loop.breaks.get(i).value(), loop.breakTypes.get(i), expected);
                }
            }
            if (!checker.algebra.assignable(Type.NULL, expected)) {
                checker.warn("Type error: expected " + expected + ", got null", loopCtx);
            }
            return expected;
        }
        Type joined = Type.NULL;
        if (bodyType != Type.NOTHING) {
            joined = checker.algebra.join(bodyType, joined);
        }
        if (joined != null) {
            for (Type bt : loop.breakTypes) {
                joined = checker.algebra.join(bt, joined);
                if (joined == null) {
                    break;
                }
            }
        }
        if (joined == null) {
            if (!used) {
                return Type.NULL;
            }
            if (!Type.isUnresolved(bodyType)) {
                checker.warn(
                        "Type error: the branches of "
                                + loopName
                                + " have different checker.walk.types: "
                                + bodyType
                                + " and null",
                        loopCtx);
            }
            return Type.ERROR;
        }
        if (bodyType != Type.NOTHING) {
            checker.coerce(loopBlock, bodyType, joined);
        }
        for (int i = 0; i < loop.breaks.size(); i++) {
            checker.coerce(loop.breaks.get(i).value(), loop.breakTypes.get(i), joined);
        }
        return joined;
    }

    private static ForIterableInfo resolveIterableInfo(
            TypeChecker checker, Type iterType, AstExpr.For ctx) {
        if (iterType == null || iterType == Type.ERROR || iterType == Type.NOTHING) {
            return null;
        }
        if (Type.containsNull(iterType)) {
            checker.warn(
                    "Type error: cannot iterate over nullable type " + iterType, ctx.iterable());
            return null;
        }
        ForIterableInfo resolved = checker.members.resolveNonNullIterable(iterType);
        if (resolved == null) {
            if (Type.rangeElement(iterType) != null) {
                checker.warn(
                        "Not iterable: " + TypeDisplay.display(iterType) + " is not discrete",
                        ctx.iterable());
            } else {
                checker.warn("Not iterable: " + iterType, ctx.iterable());
            }
        }
        return resolved;
    }
}
