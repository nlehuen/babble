package org.babblelang.analysis.effects;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.babblelang.analysis.effects.AliasHeapModel.Ownership;
import org.babblelang.analysis.effects.AliasHeapModel.ValueRef;
import org.babblelang.analysis.effects.EffectFlowState.FlowSnapshot;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.ThrowSite;
import org.babblelang.analysis.model.ThrowSite.ThrowReason;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.StructuredFlow;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.types.RuntimeTypeOps;
import org.babblelang.common.SourceSpan;
import org.babblelang.runtime.jvm.BabbleException;

/**
 * AST-free exception-handling ({@code throw} / {@code try} / {@code catch} / {@code finally})
 * effect, {@code nothrow}-restoration, and local-catch provenance analysis over {@link AliasHeap}
 * ({@code BIP028-D7}–{@code D8}, {@code BIP032}, {@code BIP053-I2} §5.3 rule 8).
 */
final class TryEffectAnalyzer {
    private TryEffectAnalyzer() {}

    static EvalResult evalThrow(CoreEffectAnalyzer w, TypedExpr.Throw ctx) {
        w.accum.stmtHasSideEffect = true;
        boolean outerTerminating = w.accum.terminating;
        ValueRef ref = w.eval(ctx.value()).ref();
        if (isTextOnlyException(ctx.value())) {
            w.accum.terminating = outerTerminating;
        }
        Type exprType = w.effectiveType(ctx.value());
        Capability thrownCap = w.capOf(ctx.value());
        boolean locallyCaught = false;
        if (exprType != null && exprType != Type.ERROR && exprType != Type.NOTHING) {
            for (EffectFlowState.TryFrame frame : w.flow.activeTryStack) {
                @SuppressWarnings("unchecked")
                List<TypedExpr.TypedCatch> catches =
                        (List<TypedExpr.TypedCatch>) frame.catchClauses;
                for (int i = 0; i < catches.size(); i++) {
                    TypedExpr.TypedCatch cc = catches.get(i);
                    Type catchType = cc.targetType();
                    boolean definitelyMatches;
                    boolean mayMatch;
                    if (!cc.hasExplicitType()) {
                        definitelyMatches = !RuntimeTypeOps.mayBeJavaError(exprType);
                        mayMatch = true;
                    } else if (catchType != null && catchType != Type.ERROR) {
                        definitelyMatches = w.ec.host.isCatchSubtype(exprType, catchType);
                        mayMatch =
                                definitelyMatches
                                        || w.ec.host.catchesMayOverlap(exprType, catchType);
                    } else {
                        definitelyMatches = false;
                        mayMatch = false;
                    }
                    if (mayMatch) {
                        frame.hadLocalThrow = true;
                        w.flow.deepestThrowEscapeLevel =
                                Math.min(w.flow.deepestThrowEscapeLevel, frame.level);
                        Capability routedCap =
                                w.ec.javaResolver.isDeeplyImmutable(exprType)
                                        ? Capability.CONST_SHARED
                                        : (thrownCap.isUnique()
                                                ? (thrownCap.isConst()
                                                        ? Capability.CONST_SHARED
                                                        : Capability.MUT_SHARED)
                                                : thrownCap);
                        frame.caughtCaps[i] =
                                frame.caughtCaps[i] == null
                                        ? routedCap
                                        : Capability.join(frame.caughtCaps[i], routedCap);
                        if (!ref.isEmpty()) {
                            if (ref.sourceBinding() != null && w.flow.heap.isOwnedShell(ref)) {
                                EffectEscapeRules.demoteToShared(w.state, ref);
                            }
                            ValueRef routed = ref.withoutSourceBinding();
                            frame.caughtRefs[i] =
                                    frame.caughtRefs[i] == null
                                            ? routed
                                            : ValueRef.join(frame.caughtRefs[i], routed);
                        }
                        if (definitelyMatches) {
                            locallyCaught = true;
                            break;
                        }
                    }
                }
                if (locallyCaught) {
                    break;
                }
                frame.hadEscapingThrow = true;
                if (RuntimeTypeOps.mayBeJavaError(exprType)) {
                    frame.hadEscapingJavaError = true;
                }
            }
        }
        w.flow.recordActiveTryUnwinds();
        if (!locallyCaught) {
            w.accum.markMayThrow(new ThrowSite(ctx.span(), ThrowReason.EXPLICIT_THROW, ""));
            if (exprType != null
                    && exprType != Type.ERROR
                    && exprType != Type.NOTHING
                    && RuntimeTypeOps.mayBeJavaError(exprType)) {
                w.accum.throwsJavaError = true;
            }
            w.flow.deepestThrowEscapeLevel = -1;
            if (!ref.isEmpty()) {
                if (ref.sourceBinding() != null && w.flow.heap.isOwnedShell(ref)) {
                    EffectEscapeRules.demoteToShared(w.state, ref);
                }
                EffectEscapeRules.markStoredRef(w.state, ref, "throw", ctx, false, true, false, w);
            }
        }
        return EvalResult.EMPTY_CONST_SHARED;
    }

    /**
     * Whether {@code value} constructs a Java exception from nothing but text and scalars, as
     * {@code exception("negative: " + x)} does. Java constructors are not known to terminate, since
     * one may call back into its arguments; this one has nothing to call.
     */
    private static boolean isTextOnlyException(TypedExpr value) {
        return CoreEffectAnalyzer.unwrapParens(value) instanceof TypedExpr.CallJava call
                && call.member() != null
                && call.member().isConstructor()
                && call.member().owner() == BabbleException.class
                && call.args().stream().allMatch(arg -> isPlainText(arg.expr()));
    }

    private static boolean isPlainText(TypedExpr expr) {
        return switch (CoreEffectAnalyzer.unwrapParens(expr)) {
            case TypedExpr.Literal _ -> true;
            case TypedExpr.VarRef ref ->
                    ref.type() == Type.STRING
                            || AlgebraicVerifier.primitiveKindOf(ref.type()).isPrimitive();
            case TypedExpr.BinaryOp op ->
                    op.methodDispatch() == null
                            && isPlainText(op.left())
                            && isPlainText(op.right());
            case TypedExpr.Widen widen -> isPlainText(widen.expr());
            default -> false;
        };
    }

    static EvalResult evalTry(CoreEffectAnalyzer w, TypedExpr.Try ctx) {
        FlowSnapshot preSnap = w.flow.snapshot();
        List<TypedExpr.TypedCatch> catches = ctx.catches();
        int outerFloor = w.flow.activeTryStack.size();
        StructuredFlow.TryScope<FlowSnapshot> tryScope = w.flow.structured.enterTry(preSnap);
        EffectFlowState.TryFrame frame =
                new EffectFlowState.TryFrame(outerFloor, catches, catches.size(), tryScope);

        boolean outerNothrow = w.accum.nothrow;
        boolean outerThrowsJavaError = w.accum.throwsJavaError;
        boolean outerHermetic = w.accum.hermetic;
        boolean outerDeterministic = w.accum.deterministic;
        int outerEscape = w.flow.deepestThrowEscapeLevel;
        List<ThrowSite> savedThrowSites = new ArrayList<>(w.accum.throwSites);
        w.accum.throwSites.clear();
        w.accum.nothrow = true;
        w.accum.throwsJavaError = false;
        w.accum.hermetic = true;
        w.accum.deterministic = true;
        w.flow.deepestThrowEscapeLevel = Integer.MAX_VALUE;
        w.flow.activeTryStack.push(frame);
        EvalResult tryRes;
        FlowSnapshot catchEntrySnap;
        try {
            tryRes = w.evalBlockExpr(ctx.tryBody(), false);
            w.flow.recordActiveTryUnwinds();
        } finally {
            w.flow.activeTryStack.pop();
            catchEntrySnap = w.flow.structured.exitTry(tryScope);
        }
        List<ThrowSite> tryThrowSites = new ArrayList<>(w.accum.throwSites);
        int tryEscape = w.flow.deepestThrowEscapeLevel;
        boolean tryThrowsJavaError = w.accum.throwsJavaError;
        boolean tryHermetic = w.accum.hermetic;
        boolean tryDeterministic = w.accum.deterministic;
        w.accum.hermetic = outerHermetic && tryHermetic;
        w.accum.deterministic = outerDeterministic && tryDeterministic;
        FlowSnapshot afterTry = w.flow.snapshot();
        boolean tryHadNonLocalThrow = !w.accum.nothrow || frame.hadEscapingThrow;
        boolean tryNothrow =
                w.accum.nothrow
                        && !frame.hadLocalThrow
                        && !frame.hadEscapingThrow
                        && tryEscape >= outerFloor;

        if (tryNothrow
                && !catches.isEmpty()
                && w.config.emitDiagnostics()
                && w.config.forwardedParams().isEmpty()
                && w.config.pseudoForwarded().isEmpty()
                && !w.hasPriorDiagnostic(ctx)) {
            TypedExpr.TypedCatch firstCatch = catches.get(0);
            SourceSpan sp = firstCatch.span();
            String warnMsg = "try block cannot throw; catch clause is unreachable";
            String warnKey = sp.line() + ":" + (sp.column() - 1) + ":WARN:" + warnMsg;
            if (w.reportedMessages.add(warnKey)) {
                w.ec.host.effectWarning(warnMsg, sp);
            }
        }

        FlowSnapshot finallyEntrySnap = FlowSnapshot.join(catchEntrySnap, afterTry, false);
        Type tryType = ctx.tryBody() != null ? ctx.tryBody().type() : Type.NULL;
        FlowSnapshot normalExitSnap = tryType != Type.NOTHING ? afterTry : null;
        ValueRef resultRef = tryType != Type.NOTHING ? tryRes.ref() : ValueRef.EMPTY;
        Capability joinedCap =
                (tryType != Type.NOTHING && ctx.tryBody() != null)
                        ? EffectEscapeRules.joinBranchCap(
                                null, tryRes.cap(), tryType, ctx.type(), w)
                        : null;
        List<ValueRef> resultParts = new ArrayList<>(List.of(resultRef));

        boolean catchesAllNonError = false;
        boolean catchesAllErrors = false;
        boolean allCatchesNothrow = true;
        boolean anyCatchThrowsJavaError = false;
        int propagatedEscape = (tryEscape < outerFloor) ? tryEscape : Integer.MAX_VALUE;
        List<ThrowSite> escapingCatchSites = new ArrayList<>();

        for (int i = 0; i < catches.size(); i++) {
            TypedExpr.TypedCatch cc = catches.get(i);
            Type catchType = cc.targetType();
            if (!cc.hasExplicitType() || catchesJavaThrowable(catchType)) {
                catchesAllNonError = true;
            }
            if (catchesJavaThrowable(catchType) || catchesJavaError(catchType)) {
                catchesAllErrors = true;
            }
            w.flow.restore(catchEntrySnap);
            BindingId bindKey = cc.binding();
            BindingInfo bindInfo = bindKey != null ? w.tree.bindingInfo(bindKey) : null;
            Type boundType = bindInfo != null ? bindInfo.type() : catchType;
            Object envKey = bindKey != null ? bindKey : cc;
            ValueRef eRef;
            if (boundType != null && w.ec.javaResolver.isDeeplyImmutable(boundType)) {
                eRef = ValueRef.EMPTY;
            } else {
                ValueRef localRouted = frame.caughtRefs[i];
                if (tryHadNonLocalThrow || localRouted == null) {
                    ValueRef nonLocal;
                    if (!tryHermetic || !tryDeterministic) {
                        nonLocal = ValueRef.EXTERNAL;
                    } else {
                        int catchSite = w.flow.syntheticSiteId(cc);
                        nonLocal = w.flow.allocate(catchSite, Ownership.SHARED, null);
                    }
                    if (frame.nonLocalStoredRefs != null) {
                        EffectEscapeRules.demoteToShared(w.state, frame.nonLocalStoredRefs);
                        ValueRef storedAndSelf = ValueRef.join(nonLocal, frame.nonLocalStoredRefs);
                        w.flow.heap =
                                w.flow.heap.writeElement(
                                        nonLocal, null, storedAndSelf, false, Set.of());
                        nonLocal = storedAndSelf;
                    }
                    eRef =
                            localRouted == null
                                    ? nonLocal.withoutSourceBinding()
                                    : ValueRef.join(localRouted, nonLocal).withoutSourceBinding();
                } else {
                    eRef = localRouted.withoutSourceBinding();
                }
            }
            w.flow.env.put(envKey, eRef);
            Capability catchCapBound;
            if (boundType != null && w.ec.javaResolver.isDeeplyImmutable(boundType)) {
                catchCapBound = Capability.CONST_SHARED;
            } else if (!tryHadNonLocalThrow && frame.caughtCaps[i] != null) {
                catchCapBound = frame.caughtCaps[i];
            } else {
                // Non-local throws may originate from either a const shared or mut shared
                // exception: only const borrowed (read-only, non-storable) is sound.
                catchCapBound = Capability.CONST_BORROWED;
            }
            w.flow.setBindingCap(envKey, catchCapBound);
            w.accum.nothrow = true;
            w.accum.throwsJavaError = false;
            w.accum.throwSites.clear();
            w.flow.deepestThrowEscapeLevel = Integer.MAX_VALUE;
            EvalResult catchRes = w.evalBlockExpr(cc.body(), false);
            ValueRef catchRef = catchRes.ref();
            int catchEscape = w.flow.deepestThrowEscapeLevel;
            if (!w.accum.nothrow || catchEscape < outerFloor) {
                escapingCatchSites.addAll(w.accum.throwSites);
            }
            allCatchesNothrow &= w.accum.nothrow && catchEscape >= outerFloor;
            anyCatchThrowsJavaError |= w.accum.throwsJavaError;
            if (catchEscape < outerFloor) {
                propagatedEscape = Math.min(propagatedEscape, catchEscape);
            }
            w.flow.env.remove(envKey);
            FlowSnapshot afterCatch = w.flow.snapshot();
            finallyEntrySnap = FlowSnapshot.join(finallyEntrySnap, afterCatch, false);
            Type catchBlockType = cc.body() != null ? cc.body().type() : Type.NULL;
            if (catchBlockType != Type.NOTHING) {
                normalExitSnap =
                        normalExitSnap == null
                                ? afterCatch
                                : FlowSnapshot.join(normalExitSnap, afterCatch, false);
                resultParts.add(catchRef);
                resultRef = resultRef.isEmpty() ? catchRef : ValueRef.join(resultRef, catchRef);
                Capability catchCap = cc.body() != null ? catchRes.cap() : Capability.CONST_SHARED;
                joinedCap =
                        EffectEscapeRules.joinBranchCap(
                                joinedCap, catchCap, catchBlockType, ctx.type(), w);
            }
        }

        boolean finallyNothrow = true;
        boolean finallyThrowsJavaError = false;
        List<ThrowSite> finallyThrowSites = List.of();
        if (ctx.finallyBody() != null) {
            w.flow.restore(finallyEntrySnap);
            w.accum.nothrow = true;
            w.accum.throwsJavaError = false;
            w.accum.throwSites.clear();
            w.flow.deepestThrowEscapeLevel = Integer.MAX_VALUE;
            var unusedFinally = w.evalBlockExpr(ctx.finallyBody(), true);
            int finEscape = w.flow.deepestThrowEscapeLevel;
            finallyNothrow = w.accum.nothrow && finEscape >= outerFloor;
            finallyThrowsJavaError = w.accum.throwsJavaError;
            if (!finallyNothrow) {
                finallyThrowSites = new ArrayList<>(w.accum.throwSites);
            }
            if (finEscape < outerFloor) {
                propagatedEscape = Math.min(propagatedEscape, finEscape);
            }
            if (finallyNothrow) {
                w.tree.lowering().markTryFinallyNothrow(ctx.nodeId());
            }
            w.ec.host.loweringSink().onTryFinallyNothrow(ctx.astOrigin(), finallyNothrow);
            // Refresh pre-finally result refs against post-finally env moves (heap demotions in
            // finally are already live in w.flow.heap).
            resultRef = ValueRef.EMPTY;
            for (int i = 0; i < resultParts.size(); i++) {
                ValueRef refreshed = refreshAfterFinally(resultParts.get(i), w.flow);
                resultParts.set(i, refreshed);
                resultRef = resultRef.isEmpty() ? refreshed : ValueRef.join(resultRef, refreshed);
            }
        } else {
            w.flow.restore(normalExitSnap != null ? normalExitSnap : preSnap);
        }

        boolean tryUncaughtByThis =
                frame.hadEscapingThrow || (tryThrowsJavaError && !catchesAllErrors);
        boolean tryPropagatesError =
                frame.hadEscapingJavaError || (tryThrowsJavaError && !catchesAllErrors);
        boolean tryExprNothrow =
                tryNothrow
                        ? finallyNothrow
                        : (catchesAllNonError
                                && !tryUncaughtByThis
                                && allCatchesNothrow
                                && finallyNothrow);
        w.accum.nothrow = outerNothrow && tryExprNothrow;
        w.accum.throwSites.clear();
        w.accum.throwSites.addAll(savedThrowSites);
        if (!tryExprNothrow) {
            if (!tryNothrow
                    && (frame.hadEscapingThrow
                            || !catchesAllNonError
                            || (tryThrowsJavaError && !catchesAllErrors))) {
                for (ThrowSite site : tryThrowSites) {
                    w.accum.recordThrowSite(site);
                }
            }
            for (ThrowSite site : escapingCatchSites) {
                w.accum.recordThrowSite(site);
            }
            for (ThrowSite site : finallyThrowSites) {
                w.accum.recordThrowSite(site);
            }
        }
        w.accum.throwsJavaError =
                outerThrowsJavaError
                        || tryPropagatesError
                        || anyCatchThrowsJavaError
                        || finallyThrowsJavaError;
        w.flow.deepestThrowEscapeLevel = Math.min(outerEscape, propagatedEscape);

        ValueRef settled = EffectEscapeRules.settleBranchValues(w.state, resultParts, resultRef);
        return EvalResult.of(settled, joinedCap != null ? joinedCap : Capability.CONST_SHARED);
    }

    private static ValueRef refreshAfterFinally(ValueRef ref, EffectFlowState.FlowEnv flow) {
        if (ref == null || ref.isEmpty() || ref.moved()) {
            return ref;
        }
        if (ref.sourceBinding() != null) {
            ValueRef now = flow.env.get(ref.sourceBinding());
            if (now != null && now.moved()) {
                return ValueRef.MOVED;
            }
        }
        return ref;
    }

    private static boolean catchesJavaThrowable(Type catchType) {
        if (catchType == null || catchType == Type.ERROR) {
            return false;
        }
        for (Type m : RuntimeTypeOps.flattenCatchUnion(catchType)) {
            if (m instanceof JavaInstanceType ji && ji.type() == Throwable.class) {
                return true;
            }
        }
        return false;
    }

    private static boolean catchesJavaError(Type catchType) {
        if (catchType == null || catchType == Type.ERROR) {
            return false;
        }
        for (Type m : RuntimeTypeOps.flattenCatchUnion(catchType)) {
            if (m instanceof JavaInstanceType ji && ji.type() == Error.class) {
                return true;
            }
        }
        return false;
    }
}
