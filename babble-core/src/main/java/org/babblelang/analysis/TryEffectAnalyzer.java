package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.SourceSpan;
import org.babblelang.analysis.typed.StructuredFlow;
import org.babblelang.analysis.typed.TypedExpr;

/**
 * AST-free exception-handling ({@code throw} / {@code try} / {@code catch} / {@code finally})
 * effect, {@code nothrow}-restoration, and local-catch provenance analysis ({@code BIP028-D7}–
 * {@code D8}, {@code BIP032}, {@code BIP053-I1}).
 */
final class TryEffectAnalyzer {
    private TryEffectAnalyzer() {}

    static Reachability.Origin evalThrow(CoreEffectAnalyzer w, TypedExpr.Throw ctx) {
        w.accum.stmtHasSideEffect = true;
        Reachability.Origin orig = w.eval(ctx.value());
        Type exprType = w.effectiveType(ctx.value());
        boolean locallyCaught = false;
        if (exprType != null && exprType != Type.ERROR && exprType != Type.NOTHING) {
            for (EffectFlowState.TryFrame frame : w.flow.activeTryStack) {
                @SuppressWarnings("unchecked")
                List<TypedExpr.TypedCatch> catches =
                        (List<TypedExpr.TypedCatch>) frame.catchClauses;
                for (int i = 0; i < catches.size(); i++) {
                    TypedExpr.TypedCatch cc = catches.get(i);
                    Type catchType = cc.targetType();
                    boolean matches;
                    if (!cc.hasExplicitType()) {
                        matches = !ExceptionTyper.mayBeJavaError(exprType);
                    } else if (catchType != null && catchType != Type.ERROR) {
                        matches = w.ec.host.isCatchSubtype(exprType, catchType);
                    } else {
                        matches = false;
                    }
                    if (matches) {
                        frame.hadLocalThrow = true;
                        w.flow.deepestThrowEscapeLevel =
                                Math.min(w.flow.deepestThrowEscapeLevel, frame.level);
                        if (orig != Reachability.Origin.IMMUTABLE) {
                            Reachability.Origin routed = orig.flattenElements();
                            if (orig.unique && orig.uniqueOwner != null) {
                                w.demoteUniqueOwner(
                                        orig.uniqueOwner, Reachability.Origin.IMMUTABLE);
                                routed = routed.demoteAlias(Reachability.Origin.IMMUTABLE);
                            }
                            frame.caughtOrigins[i] =
                                    frame.caughtOrigins[i] == null
                                            ? routed
                                            : frame.caughtOrigins[i].join(routed);
                        }
                        locallyCaught = true;
                        break;
                    }
                }
                if (locallyCaught) {
                    break;
                }
                frame.hadEscapingThrow = true;
                if (ExceptionTyper.mayBeJavaError(exprType)) {
                    frame.hadEscapingJavaError = true;
                }
            }
        }
        if (!locallyCaught) {
            w.accum.nothrow = false;
            if (exprType != null
                    && exprType != Type.ERROR
                    && exprType != Type.NOTHING
                    && ExceptionTyper.mayBeJavaError(exprType)) {
                w.accum.throwsJavaError = true;
            }
            w.flow.deepestThrowEscapeLevel = -1;
            if (orig != Reachability.Origin.IMMUTABLE) {
                if (orig.unique && orig.uniqueOwner != null) {
                    w.demoteUniqueOwner(orig.uniqueOwner, Reachability.Origin.IMMUTABLE);
                }
                w.markStoredOrigin(orig, "throw", ctx);
            }
        }
        return Reachability.Origin.IMMUTABLE;
    }

    static Reachability.Origin evalTry(CoreEffectAnalyzer w, TypedExpr.Try ctx) {
        Map<Object, Reachability.Origin> preEnv = new HashMap<>(w.flow.env);
        List<TypedExpr.TypedCatch> catches = ctx.catches();
        int outerFloor = w.flow.activeTryStack.size();
        StructuredFlow.TryScope<Map<Object, Reachability.Origin>> tryScope =
                w.flow.structured.enterTry(preEnv);
        EffectFlowState.TryFrame frame =
                new EffectFlowState.TryFrame(outerFloor, catches, catches.size(), tryScope);

        boolean outerNothrow = w.accum.nothrow;
        boolean outerThrowsJavaError = w.accum.throwsJavaError;
        boolean outerHermetic = w.accum.hermetic;
        boolean outerDeterministic = w.accum.deterministic;
        int outerEscape = w.flow.deepestThrowEscapeLevel;
        w.accum.nothrow = true;
        w.accum.throwsJavaError = false;
        w.accum.hermetic = true;
        w.accum.deterministic = true;
        w.flow.deepestThrowEscapeLevel = Integer.MAX_VALUE;
        w.flow.activeTryStack.push(frame);
        Reachability.Origin tryOrig;
        Map<Object, Reachability.Origin> catchEntryEnv;
        try {
            tryOrig = w.evalBlockExpr(ctx.tryBody(), false);
            w.flow.structured.mayThrow(w.flow.env);
        } finally {
            w.flow.activeTryStack.pop();
            catchEntryEnv = w.flow.structured.exitTry(tryScope);
        }
        int tryEscape = w.flow.deepestThrowEscapeLevel;
        boolean tryThrowsJavaError = w.accum.throwsJavaError;
        boolean tryHermetic = w.accum.hermetic;
        boolean tryDeterministic = w.accum.deterministic;
        w.accum.hermetic = outerHermetic && tryHermetic;
        w.accum.deterministic = outerDeterministic && tryDeterministic;
        Map<Object, Reachability.Origin> afterTry = w.flow.env;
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

        Map<Object, Reachability.Origin> finallyEntryEnv = w.mergeEnvs(catchEntryEnv, afterTry);
        Type tryType = ctx.tryBody() != null ? ctx.tryBody().type() : Type.NULL;
        Map<Object, Reachability.Origin> normalExitEnv = tryType != Type.NOTHING ? afterTry : null;
        Reachability.Origin resultOrig =
                tryType != Type.NOTHING ? tryOrig : Reachability.Origin.IMMUTABLE;
        List<Reachability.Origin> resultParts = new ArrayList<>(List.of(resultOrig));

        boolean catchesAllNonError = false;
        boolean catchesAllErrors = false;
        boolean allCatchesNothrow = true;
        boolean anyCatchThrowsJavaError = false;
        int propagatedEscape = (tryEscape < outerFloor) ? tryEscape : Integer.MAX_VALUE;

        for (int i = 0; i < catches.size(); i++) {
            TypedExpr.TypedCatch cc = catches.get(i);
            Type catchType = cc.targetType();
            if (!cc.hasExplicitType() || catchesJavaThrowable(catchType)) {
                catchesAllNonError = true;
            }
            if (catchesJavaThrowable(catchType) || catchesJavaError(catchType)) {
                catchesAllErrors = true;
            }
            w.flow.env = new HashMap<>(catchEntryEnv);
            BindingId bindKey = cc.binding();
            BindingInfo bindInfo = bindKey != null ? w.tree.bindingInfo(bindKey) : null;
            Type boundType = bindInfo != null ? bindInfo.type() : catchType;
            Object envKey = bindKey != null ? bindKey : cc;
            Reachability.Origin eOrig;
            if (boundType != null && w.ec.javaResolver.isDeeplyImmutable(boundType)) {
                eOrig = Reachability.Origin.IMMUTABLE;
            } else {
                Reachability.Origin localRouted = frame.caughtOrigins[i];
                if (tryHadNonLocalThrow || localRouted == null) {
                    Reachability.Origin nonLocal =
                            (!tryHermetic || !tryDeterministic)
                                    ? Reachability.Origin.ofExternal(envKey, false)
                                    : new Reachability.Origin(
                                            Reachability.Origin.EMPTY_BITS,
                                            false,
                                            false,
                                            java.util.Set.of(envKey),
                                            new Reachability.PathKey(envKey, List.of()));
                    if (frame.nonLocalStoredOrigins != null) {
                        nonLocal =
                                nonLocal.join(
                                        frame.nonLocalStoredOrigins.demoteAlias(
                                                Reachability.Origin.IMMUTABLE));
                    }
                    eOrig =
                            localRouted == null
                                    ? nonLocal
                                    : w.withLocalAliasKey(
                                            localRouted.join(nonLocal), envKey, boundType);
                } else {
                    eOrig = w.withLocalAliasKey(localRouted, envKey, boundType);
                }
            }
            w.flow.env.put(envKey, eOrig);
            w.accum.nothrow = true;
            w.accum.throwsJavaError = false;
            w.flow.deepestThrowEscapeLevel = Integer.MAX_VALUE;
            Reachability.Origin catchOrig = w.evalBlockExpr(cc.body(), false);
            int catchEscape = w.flow.deepestThrowEscapeLevel;
            allCatchesNothrow &= w.accum.nothrow && catchEscape >= outerFloor;
            anyCatchThrowsJavaError |= w.accum.throwsJavaError;
            if (catchEscape < outerFloor) {
                propagatedEscape = Math.min(propagatedEscape, catchEscape);
            }
            w.flow.env.remove(envKey);
            Map<Object, Reachability.Origin> afterCatch = w.flow.env;
            finallyEntryEnv = w.mergeEnvs(finallyEntryEnv, afterCatch);
            Type catchBlockType = cc.body() != null ? cc.body().type() : Type.NULL;
            if (catchBlockType != Type.NOTHING) {
                normalExitEnv =
                        normalExitEnv == null ? afterCatch : w.mergeEnvs(normalExitEnv, afterCatch);
                resultParts.add(catchOrig);
                resultOrig =
                        resultOrig == Reachability.Origin.IMMUTABLE
                                ? catchOrig
                                : resultOrig.join(catchOrig);
            }
        }

        boolean finallyNothrow = true;
        boolean finallyThrowsJavaError = false;
        if (ctx.finallyBody() != null) {
            w.flow.env = new HashMap<>(finallyEntryEnv);
            w.accum.nothrow = true;
            w.accum.throwsJavaError = false;
            w.flow.deepestThrowEscapeLevel = Integer.MAX_VALUE;
            w.evalBlockExpr(ctx.finallyBody(), true);
            int finEscape = w.flow.deepestThrowEscapeLevel;
            finallyNothrow = w.accum.nothrow && finEscape >= outerFloor;
            finallyThrowsJavaError = w.accum.throwsJavaError;
            if (finEscape < outerFloor) {
                propagatedEscape = Math.min(propagatedEscape, finEscape);
            }
            if (finallyNothrow) {
                w.tree.lowering().markTryFinallyNothrow(ctx.nodeId());
            }
            w.ec.host.loweringSink().onTryFinallyNothrow(ctx.astOrigin(), finallyNothrow);
            // Refresh pre-finally result origins against post-finally variable provenance so a
            // local stored or moved in `finally` cannot be returned with a stale `@UNIQUE` origin.
            resultOrig = Reachability.Origin.IMMUTABLE;
            for (int i = 0; i < resultParts.size(); i++) {
                Reachability.Origin refreshed = refreshAfterFinally(resultParts.get(i), w.flow.env);
                resultParts.set(i, refreshed);
                resultOrig =
                        resultOrig == Reachability.Origin.IMMUTABLE
                                ? refreshed
                                : resultOrig.join(refreshed);
            }
        } else {
            w.flow.env = normalExitEnv != null ? normalExitEnv : preEnv;
        }

        // Untyped catch excludes java.lang.Error (BIP028-D4), so any escaping throw or call that
        // may throw java.lang.Error prevents nothrow restoration unless Error/Throwable is caught.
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
        w.accum.throwsJavaError =
                outerThrowsJavaError
                        || tryPropagatesError
                        || anyCatchThrowsJavaError
                        || finallyThrowsJavaError;
        w.flow.deepestThrowEscapeLevel = Math.min(outerEscape, propagatedEscape);

        return EffectEscapeRules.settleBranchValues(w.state, resultParts, resultOrig);
    }

    private static Reachability.Origin refreshAfterFinally(
            Reachability.Origin orig, Map<Object, Reachability.Origin> postFinallyEnv) {
        if (orig == null || orig == Reachability.Origin.IMMUTABLE || orig.moved) {
            return orig;
        }
        Reachability.Origin refreshed = orig;
        if (orig.uniqueOwner instanceof BindingId ownerDecl) {
            Reachability.Origin now = postFinallyEnv.get(ownerDecl);
            if (now != null) {
                if (now.moved) {
                    return Reachability.Origin.MOVED;
                }
                if (!now.unique) {
                    refreshed = now;
                }
            }
        }
        for (Object key : orig.directKeys) {
            if (key instanceof BindingId decl) {
                Reachability.Origin now = postFinallyEnv.get(decl);
                if (now != null && !now.equals(refreshed)) {
                    if (now.moved && Objects.equals(refreshed.uniqueOwner, decl)) {
                        return Reachability.Origin.MOVED;
                    }
                    boolean keepUnique = refreshed.unique && now.unique;
                    refreshed = refreshed.join(now);
                    if (!keepUnique && refreshed.owned()) {
                        refreshed = refreshed.withoutUnique();
                    }
                }
            }
        }
        return refreshed;
    }

    private static boolean catchesJavaThrowable(Type catchType) {
        if (catchType == null || catchType == Type.ERROR) {
            return false;
        }
        for (Type m : ExceptionTyper.flattenCatchUnion(catchType)) {
            if (m instanceof Type.JavaInstance ji && ji.type() == Throwable.class) {
                return true;
            }
        }
        return false;
    }

    private static boolean catchesJavaError(Type catchType) {
        if (catchType == null || catchType == Type.ERROR) {
            return false;
        }
        for (Type m : ExceptionTyper.flattenCatchUnion(catchType)) {
            if (m instanceof Type.JavaInstance ji && ji.type() == Error.class) {
                return true;
            }
        }
        return false;
    }
}
