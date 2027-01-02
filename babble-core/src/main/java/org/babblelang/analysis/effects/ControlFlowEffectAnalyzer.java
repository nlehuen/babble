package org.babblelang.analysis.effects;

import java.util.List;
import java.util.Set;
import org.babblelang.analysis.effects.AliasHeapModel.Ownership;
import org.babblelang.analysis.effects.AliasHeapModel.ValueRef;
import org.babblelang.analysis.model.CallContract;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.ThrowSite;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.StructuredFlow;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.analysis.types.JavaTypeBridge;
import org.babblelang.analysis.types.OpenCollectionCapRules;
import org.babblelang.analysis.types.TypeAlgebra;
import org.babblelang.runtime.jvm.Operators;

/**
 * Statement-block, discarded-pure-expression, branch/short-circuit ({@code if}, {@code ??}, {@code
 * &&}/{@code ||}), transfer-contextual evaluation, type-declaration, unary-operator, and {@code as}
 * cast effect analysis extracted from {@link CoreEffectAnalyzer} ({@code BIP098-D4}).
 */
final class ControlFlowEffectAnalyzer {
    private ControlFlowEffectAnalyzer() {}

    static EvalResult evalForTransfer(
            CoreEffectAnalyzer w, TypedExpr expr, CoreEffectAnalyzer.TransferTarget target) {
        if (expr == null) {
            return EvalResult.EMPTY_CONST_SHARED;
        }
        if (target == null) {
            return w.eval(expr);
        }
        if (expr.type() == Type.ERROR) {
            w.accum.stmtHasError = true;
        }
        if (expr.nodeId() > 0 && expr.span() != null) {
            w.allocSpans.putIfAbsent(expr.nodeId(), expr.span());
        }
        int prevNodeId = w.currentExprNodeId;
        w.currentExprNodeId = expr.nodeId();
        NothrowGuardAnalysis.applyPendingMatchArmGuard(w, expr);
        try {
            return switch (expr) {
                case TypedExpr.Block b -> w.recordCap(expr, evalBlockForTransfer(w, b, target));
                case TypedExpr.Literally lit ->
                        w.recordCap(expr, w.evalForTransfer(lit.body(), target));
                case TypedExpr.If ifExpr -> w.recordCap(expr, w.evalIf(ifExpr, target));
                case TypedExpr.NullCoalesce nc -> w.recordCap(expr, w.evalNullCoalesce(nc, target));
                case TypedExpr.Match matchExpr ->
                        w.recordCap(expr, w.evalMatchWithGuards(matchExpr, target));
                default -> {
                    EvalResult res = w.eval(expr);
                    Type srcType = w.effectiveType(expr);
                    Capability srcCap =
                            EffectEscapeRules.adaptSamBranchCap(
                                    res.cap(), srcType, target.expectedType());
                    w.checkTransfer(
                            res.ref(),
                            srcCap,
                            target.cap(),
                            srcType,
                            target.expectedType(),
                            target.desc(),
                            target.siteKey());
                    if (EffectEscapeRules.isImplicitSamAdaptation(srcType, target.expectedType())
                            && !w.ec.javaResolver.isDeeplyImmutable(target.expectedType())) {
                        ValueRef adapted = w.flow.allocate(expr.nodeId(), Ownership.UNIQUE, null);
                        if (!res.ref().isEmpty()) {
                            w.flow.heap =
                                    w.flow.heap.writeField(
                                            adapted, "$sam", res.ref(), false, false, Set.of());
                        }
                        w.ec.adaptedSamSources.put(
                                expr.nodeId(),
                                new EffectChecker.AdaptedSamSource(
                                        Type.withoutNull(srcType),
                                        JavaSamLowering.resolveBoundCallableId(w, expr)));
                        yield EvalResult.of(adapted, target.cap());
                    }
                    yield EvalResult.of(res.ref(), target.cap());
                }
            };
        } finally {
            w.currentExprNodeId = prevNodeId;
        }
    }

    private static EvalResult evalBlockForTransfer(
            CoreEffectAnalyzer w, TypedExpr.Block blk, CoreEffectAnalyzer.TransferTarget target) {
        List<TypedExpr> stmts = blk.statements();
        if (stmts == null || stmts.isEmpty()) {
            return EvalResult.EMPTY_CONST_SHARED;
        }
        EvalResult last = EvalResult.EMPTY_CONST_SHARED;
        for (int i = 0; i < stmts.size(); i++) {
            TypedExpr stmt = stmts.get(i);
            if (i < stmts.size() - 1) {
                w.evalDiscarded(stmt);
                last = EvalResult.EMPTY_CONST_SHARED;
            } else {
                last = w.evalForTransfer(stmt, target);
            }
            w.flow.recordActiveTryUnwinds();
        }
        return last;
    }

    static EvalResult evalBlockExpr(CoreEffectAnalyzer w, TypedExpr expr, boolean discardLast) {
        if (expr == null) {
            return EvalResult.EMPTY_CONST_SHARED;
        }
        if (expr instanceof TypedExpr.Block blk) {
            EvalResult out = w.evalStatements(blk.statements(), discardLast);
            return w.recordCap(blk, discardLast ? EvalResult.EMPTY_CONST_SHARED : out);
        }
        if (discardLast) {
            w.evalDiscarded(expr);
            w.flow.recordActiveTryUnwinds();
            return EvalResult.EMPTY_CONST_SHARED;
        }
        EvalResult last = w.eval(expr);
        w.flow.recordActiveTryUnwinds();
        return last;
    }

    static EvalResult evalStatements(
            CoreEffectAnalyzer w, List<TypedExpr> stmts, boolean discardLast) {
        if (stmts == null || stmts.isEmpty()) {
            return EvalResult.EMPTY_CONST_SHARED;
        }
        EvalResult last = EvalResult.EMPTY_CONST_SHARED;
        for (int i = 0; i < stmts.size(); i++) {
            TypedExpr stmt = stmts.get(i);
            if (i < stmts.size() - 1 || discardLast) {
                w.evalDiscarded(stmt);
                last = EvalResult.EMPTY_CONST_SHARED;
            } else {
                last = w.eval(stmt);
            }
            w.flow.recordActiveTryUnwinds();
        }
        return last;
    }

    static void evalIgnored(CoreEffectAnalyzer w, TypedExpr expr) {
        var _ = w.eval(expr);
    }

    static void evalDiscarded(CoreEffectAnalyzer w, TypedExpr stmt) {
        if (stmt == null) {
            return;
        }
        if (stmt instanceof TypedExpr.LocalDecl
                || stmt instanceof TypedExpr.NoOp
                || stmt instanceof TypedExpr.Assign
                || stmt instanceof TypedExpr.FieldWrite
                || stmt instanceof TypedExpr.IndexWrite
                || stmt instanceof TypedExpr.JavaFieldWrite
                || stmt instanceof TypedExpr.Return
                || stmt instanceof TypedExpr.While
                || stmt instanceof TypedExpr.Break
                || stmt instanceof TypedExpr.Continue
                || stmt instanceof TypedExpr.Throw) {
            w.evalIgnored(stmt);
            return;
        }
        if (stmt instanceof TypedExpr.Block blk) {
            var unusedBlk = w.recordCap(blk, w.evalStatements(blk.statements(), true));
            return;
        }
        boolean prevHermetic = w.accum.hermetic;
        boolean prevNothrow = w.accum.nothrow;
        boolean prevTerminating = w.accum.terminating;
        boolean prevSideEffect = w.accum.stmtHasSideEffect;
        boolean prevError = w.accum.stmtHasError;
        w.accum.hermetic = true;
        w.accum.nothrow = true;
        w.accum.terminating = true;
        w.accum.stmtHasSideEffect = false;
        w.accum.stmtHasError = false;
        Object prevDiscarded = w.flow.discardedExprKey;
        TypedExpr unwrapped = CoreEffectAnalyzer.unwrapParens(stmt);
        w.flow.discardedExprKey = unwrapped;
        try {
            w.evalIgnored(stmt);
        } finally {
            w.flow.discardedExprKey = prevDiscarded;
        }
        boolean stmtPure = w.accum.hermetic && !w.accum.stmtHasSideEffect;
        boolean stmtNothrow = w.accum.nothrow;
        boolean stmtTerminating = w.accum.terminating;
        boolean hadError = w.accum.stmtHasError;
        w.accum.hermetic = prevHermetic && w.accum.hermetic;
        w.accum.nothrow = prevNothrow && w.accum.nothrow;
        w.accum.terminating = prevTerminating && w.accum.terminating;
        w.accum.stmtHasSideEffect = prevSideEffect || w.accum.stmtHasSideEffect || !stmtPure;
        w.accum.stmtHasError = prevError || hadError;
        if (stmtPure
                && stmtNothrow
                && stmtTerminating
                && !hadError
                && !w.hasPriorDiagnostic(stmt)
                && !(unwrapped instanceof TypedExpr.CallBabble cb && cb.isDelegatingThis())
                // literally (...) asks for its body to run even when its value is unused
                // (BIP048-D5).
                && !(unwrapped instanceof TypedExpr.Literally)) {
            Type stmtType = stmt.type();
            if (stmtType != Type.ERROR) {
                w.reportOnce(
                        "Unused pure expression",
                        stmt,
                        () ->
                                JavaTrustNotes.callsIn(
                                        w.ec, unwrapped, JavaTrustNotes.NO_SIDE_EFFECT));
            }
        }
    }

    static boolean hasPriorDiagnostic(CoreEffectAnalyzer w, TypedExpr stmt) {
        if (stmt == null) {
            return false;
        }
        return w.ec.host.hasTypeDiagnosticIn(stmt.span());
    }

    static void evalClassBody(CoreEffectAnalyzer w, List<TypedExpr> bodyStatements) {
        if (bodyStatements == null) {
            return;
        }
        for (TypedExpr stmt : bodyStatements) {
            if (stmt instanceof TypedExpr.NoOp noOp && noOp.initCallableId() > 0) {
                continue;
            }
            if (stmt instanceof TypedExpr.LocalDecl def
                    && (def.init() instanceof TypedExpr.Lambda
                            || isPureLambdaOverload(def.init()))) {
                continue;
            }
            w.evalDiscarded(stmt);
        }
    }

    private static boolean isPureLambdaOverload(TypedExpr expr) {
        if (!(expr instanceof TypedExpr.OverloadLiteral ov) || ov.alternatives().isEmpty()) {
            return false;
        }
        for (TypedExpr alt : ov.alternatives()) {
            if (!(alt instanceof TypedExpr.Lambda)) {
                return false;
            }
        }
        return true;
    }

    static EvalResult evalTypeDeclExpr(CoreEffectAnalyzer w, TypedExpr.TypeDeclExpr tdExpr) {
        TypedTypeDecl td = w.tree.typeDecl(tdExpr.typeDeclId());
        if (td == null) {
            return EvalResult.EMPTY_CONST_SHARED;
        }
        return switch (td.kind()) {
            case INTERFACE -> InitEffectAnalyzer.evalInterfaceExpression(w.ec, w, tdExpr, td);
            case CLASS, VALUE_CLASS -> InitEffectAnalyzer.evalClassExpression(w.ec, w, tdExpr, td);
            case ENUM -> InitEffectAnalyzer.evalEnumExpression(w.ec, w, tdExpr, td);
        };
    }

    static EvalResult evalUnaryOp(CoreEffectAnalyzer w, TypedExpr.UnaryOp un) {
        if (un.op() == TypedExpr.UnaryKind.NOT) {
            w.evalIgnored(un.operand());
            return EvalResult.EMPTY_CONST_SHARED;
        }
        EvalResult opEval = w.eval(un.operand());
        Type opType = w.effectiveType(un.operand());
        if (opType instanceof Type.Tensor) {
            return TensorEffectAnalyzer.evalTensorOperator(w, un);
        }
        if (opType != Type.ERROR && !w.hasPriorDiagnostic(un)) {
            String opMethod =
                    un.op() == TypedExpr.UnaryKind.BIT_NOT ? Operators.BIT_NOT : Operators.NEGATE;
            EvalResult opRes =
                    OperatorAndLoopEffectAnalyzer.applyOperatorMethodEffects(
                            w,
                            un,
                            opMethod,
                            un.operand(),
                            opEval.ref(),
                            opEval.cap(),
                            opType,
                            null,
                            null,
                            null);
            if (opRes != null) {
                return opRes;
            }
        }
        return EvalResult.EMPTY_CONST_SHARED;
    }

    static EvalResult evalTypeCast(CoreEffectAnalyzer w, TypedExpr.TypeCast cast) {
        EvalResult leftEval = w.eval(cast.expr());
        ValueRef leftRef = leftEval.ref();
        Type src = w.effectiveType(cast.expr());
        Type dst = cast.type();
        Capability srcCap = leftEval.cap();
        Capability castCap =
                w.ec.javaResolver.isDeeplyImmutable(dst)
                        ? Capability.CONST_SHARED
                        : (w.ec.host.isErasedOrCovariantNarrow(src, dst)
                                ? Capability.CONST_BORROWED
                                : srcCap);
        if (cast.explicitTargetCapability() != null
                && !w.ec.javaResolver.isDeeplyImmutable(dst)
                && !Capability.view(castCap, cast.explicitTargetCapability())) {
            w.reportOnce(
                    "Cannot cast "
                            + castCap.display()
                            + " to "
                            + cast.explicitTargetCapability().display(),
                    cast);
        } else if (cast.explicitTargetCapability() != null
                && !w.ec.javaResolver.isDeeplyImmutable(dst)) {
            castCap = cast.explicitTargetCapability();
        }
        OpenCollectionCapRules.MissingMutConversion roCast =
                OpenCollectionCapRules.checkMutTransfer(src, castCap, dst);
        if (roCast != null) {
            if (cast.explicitTargetCapability() != null
                    && cast.explicitTargetCapability().isMut()) {
                w.reportOnce(roCast.formatConversionError(), cast);
            }
            castCap =
                    castCap.guaranteesDeepImmutability()
                            ? Capability.CONST_SHARED
                            : Capability.CONST_BORROWED;
        }
        if (cast.samTarget() != null
                && cast.explicitTargetCapability() == null
                && !w.ec.javaResolver.isDeeplyImmutable(dst)) {
            castCap =
                    (srcCap.isBorrowed()
                                    && InitEffectAnalyzer.hasBorrowedCaptureOrOwner(w, leftRef))
                            ? Capability.MUT_BORROWED
                            : Capability.MUT_UNIQUE;
        }
        if (!w.isRedundantCast(src, dst)) {
            w.accum.markMayThrow(new ThrowSite(cast.span(), ThrowSite.ThrowReason.CAST, ""));
            w.flow.recordActiveTryUnwinds();
        }
        if (cast.samTarget() != null) {
            CallContract.RetainedContract rc =
                    JavaSamLowering.resolveRetainedContract(w.ec, null, "as", dst);
            if (rc != null) {
                Type unwrappedSrc = Type.withoutNull(src);
                if (unwrappedSrc == Type.ANY
                        || unwrappedSrc == Type.ERROR
                        || !TypeAlgebra.isCallable(unwrappedSrc)) {
                    w.reportOnce(
                            "Cannot adapt " + src + " to " + dst + ": callback effects are unknown",
                            cast);
                } else {
                    Class<?> samCls = JavaTypeBridge.javaClassOf(Type.withoutNull(dst));
                    List<CallTransfer.CallbackCandidate> cands =
                            samCls != null
                                    ? JavaSamLowering.buildSamCandidates(w.ec, unwrappedSrc, samCls)
                                    : List.of();
                    CallTransfer.CallArg syntheticArg =
                            new CallTransfer.CallArg(
                                    0,
                                    "as",
                                    w.tree.exprLabel(cast.expr()),
                                    cast,
                                    unwrappedSrc,
                                    leftRef,
                                    leftRef,
                                    false,
                                    false,
                                    false,
                                    srcCap,
                                    false,
                                    -1,
                                    cands);
                    CallbackTransfer.checkRetainedCallbackCandidates(syntheticArg, rc, w);
                }
            }
            if (w.ec.javaResolver.isDeeplyImmutable(dst)) {
                return EvalResult.of(ValueRef.EMPTY, castCap);
            }
            ValueRef fresh = w.flow.allocate(cast.nodeId(), Ownership.UNIQUE, null);
            if (!leftRef.isEmpty()) {
                w.flow.heap =
                        w.flow.heap.writeField(fresh, "$sam", leftRef, false, false, Set.of());
            }
            w.ec.adaptedSamSources.put(
                    cast.nodeId(),
                    new EffectChecker.AdaptedSamSource(
                            Type.withoutNull(src),
                            JavaSamLowering.resolveBoundCallableId(w, cast.expr())));
            return EvalResult.of(fresh, castCap);
        }
        return EvalResult.of(
                w.ec.javaResolver.isDeeplyImmutable(dst) ? ValueRef.EMPTY : leftRef, castCap);
    }

    static EvalResult evalIf(
            CoreEffectAnalyzer w, TypedExpr.If ctx, CoreEffectAnalyzer.TransferTarget target) {
        w.evalIgnored(ctx.condition());
        EffectFlowState.FlowSnapshot snapshot = w.flow.snapshot();
        InitEffectAnalyzer.applyErasedNarrowCaps(w, ctx.condition());
        NothrowGuardAnalysis.applyConditionGuards(w, ctx.condition(), false);
        boolean thenDead = InitEffectAnalyzer.endsWithReturn(ctx.thenBranch());
        boolean thenExits = StructuredFlow.alwaysExits(ctx.thenBranch());
        EvalResult thenRes =
                target != null && !thenDead
                        ? w.evalForTransfer(ctx.thenBranch(), target.at(ctx.thenBranch()))
                        : w.eval(ctx.thenBranch());
        ValueRef thenRef = thenRes.ref();
        Capability thenCap =
                target != null
                        ? thenRes.cap()
                        : EffectEscapeRules.adaptSamBranchCap(
                                thenRes.cap(), w.effectiveType(ctx.thenBranch()), ctx.type());
        EffectFlowState.FlowSnapshot afterThen = w.flow.snapshot();

        w.flow.restore(snapshot);
        InitEffectAnalyzer.applyErasedNarrowCapsNegated(w, ctx.condition());
        NothrowGuardAnalysis.applyConditionGuards(w, ctx.condition(), true);
        boolean elseDead =
                ctx.elseBranch() != null && InitEffectAnalyzer.endsWithReturn(ctx.elseBranch());
        boolean elseExits =
                ctx.elseBranch() != null && StructuredFlow.alwaysExits(ctx.elseBranch());
        EvalResult elseRes =
                ctx.elseBranch() == null
                        ? EvalResult.EMPTY_CONST_SHARED
                        : (target != null && !elseDead
                                ? w.evalForTransfer(ctx.elseBranch(), target.at(ctx.elseBranch()))
                                : w.eval(ctx.elseBranch()));
        ValueRef elseRef = elseRes.ref();
        Capability elseCap =
                ctx.elseBranch() != null
                        ? (target != null
                                ? elseRes.cap()
                                : EffectEscapeRules.adaptSamBranchCap(
                                        elseRes.cap(),
                                        w.effectiveType(ctx.elseBranch()),
                                        ctx.type()))
                        : Capability.CONST_SHARED;
        EffectFlowState.FlowSnapshot afterElse = w.flow.snapshot();

        if (thenDead && !elseDead) {
            w.flow.restore(afterElse);
            return EvalResult.of(elseRef, target != null ? target.cap() : elseCap);
        }
        if (elseDead && !thenDead) {
            w.flow.restore(afterThen);
            return EvalResult.of(thenRef, target != null ? target.cap() : thenCap);
        }
        EffectFlowState.FlowSnapshot joinedSnap =
                EffectFlowState.FlowSnapshot.join(afterThen, afterElse, false);
        if (thenExits && !elseExits) {
            joinedSnap = joinedSnap.withNothrowGuardsFrom(afterElse);
        } else if (elseExits && !thenExits) {
            joinedSnap = joinedSnap.withNothrowGuardsFrom(afterThen);
        }
        w.flow.restore(joinedSnap);
        if (target != null) {
            return EvalResult.of(
                    EffectEscapeRules.joinBranchValues(w.state, thenRef, elseRef), target.cap());
        }
        Capability joined =
                EffectEscapeRules.joinBranchCap(
                        null, thenCap, w.effectiveType(ctx.thenBranch()), ctx.type(), w);
        if (ctx.elseBranch() != null) {
            joined =
                    EffectEscapeRules.joinBranchCap(
                            joined, elseCap, w.effectiveType(ctx.elseBranch()), ctx.type(), w);
        }
        return EvalResult.of(
                EffectEscapeRules.joinBranchValues(w.state, thenRef, elseRef),
                joined != null ? joined : Capability.CONST_SHARED);
    }

    static EvalResult evalNullCoalesce(
            CoreEffectAnalyzer w,
            TypedExpr.NullCoalesce ctx,
            CoreEffectAnalyzer.TransferTarget target) {
        EvalResult leftRes = w.eval(ctx.left());
        Type leftType = w.effectiveType(ctx.left());
        Type nonNullLeftType = Type.withoutNull(leftType);
        boolean leftAlwaysNull = leftType == Type.NULL;
        boolean leftDead = InitEffectAnalyzer.endsWithReturn(ctx.left());
        ValueRef leftRef = leftRes.ref();
        Capability leftCap =
                EffectEscapeRules.adaptSamBranchCap(
                        leftRes.cap(),
                        nonNullLeftType,
                        target != null ? target.expectedType() : ctx.type());
        if (target != null && !leftAlwaysNull && !leftDead) {
            w.checkTransfer(
                    leftRef,
                    leftCap,
                    target.cap(),
                    nonNullLeftType,
                    target.expectedType(),
                    target.desc(),
                    ctx.left());
        }
        EffectFlowState.FlowSnapshot afterLeft = w.flow.snapshot();

        boolean rightDead = InitEffectAnalyzer.endsWithReturn(ctx.right());
        EvalResult rightRes =
                target != null && !rightDead
                        ? w.evalForTransfer(ctx.right(), target.at(ctx.right()))
                        : w.eval(ctx.right());
        ValueRef rightRef = rightRes.ref();
        Capability rightCap =
                target != null
                        ? rightRes.cap()
                        : EffectEscapeRules.adaptSamBranchCap(
                                rightRes.cap(), w.effectiveType(ctx.right()), ctx.type());
        EffectFlowState.FlowSnapshot afterRight = w.flow.snapshot();

        if (leftDead) {
            w.flow.restore(afterLeft);
            return EvalResult.of(leftRef, target != null ? target.cap() : leftCap);
        }
        if (leftAlwaysNull) {
            w.flow.restore(afterRight);
            return EvalResult.of(rightRef, target != null ? target.cap() : rightCap);
        }
        if (rightDead) {
            w.flow.restore(afterLeft);
            return EvalResult.of(leftRef, target != null ? target.cap() : leftCap);
        }
        w.flow.restore(EffectFlowState.FlowSnapshot.join(afterLeft, afterRight, false));
        if (target != null) {
            return EvalResult.of(
                    EffectEscapeRules.joinBranchValues(w.state, leftRef, rightRef), target.cap());
        }
        Capability joined =
                EffectEscapeRules.joinBranchCap(null, leftCap, nonNullLeftType, ctx.type(), w);
        joined =
                EffectEscapeRules.joinBranchCap(
                        joined, rightCap, w.effectiveType(ctx.right()), ctx.type(), w);
        return EvalResult.of(
                EffectEscapeRules.joinBranchValues(w.state, leftRef, rightRef),
                joined != null ? joined : Capability.CONST_SHARED);
    }

    static EvalResult evalBooleanOp(CoreEffectAnalyzer w, TypedExpr.BooleanOp ctx) {
        w.evalIgnored(ctx.left());
        EffectFlowState.FlowSnapshot before = w.flow.snapshot();
        if (ctx.isAnd()) {
            InitEffectAnalyzer.applyErasedNarrowCaps(w, ctx.left());
            NothrowGuardAnalysis.applyConditionGuards(w, ctx.left(), false);
        } else {
            InitEffectAnalyzer.applyErasedNarrowCapsNegated(w, ctx.left());
            NothrowGuardAnalysis.applyConditionGuards(w, ctx.left(), true);
        }
        w.evalIgnored(ctx.right());
        w.flow.restore(EffectFlowState.FlowSnapshot.join(before, w.flow.snapshot(), false));
        return EvalResult.EMPTY_CONST_SHARED;
    }
}
