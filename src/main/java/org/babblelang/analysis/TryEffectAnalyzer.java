package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.parser.BabbleParser;

/**
 * Exception-handling ({@code throw} / {@code try} / {@code catch} / {@code finally}) effect, {@code
 * nothrow}-restoration, and local-catch provenance analysis extracted from {@link EffectBodyWalker}
 * ({@code BIP028-D7}–{@code D8}, {@code BIP032}).
 */
final class TryEffectAnalyzer {
    private TryEffectAnalyzer() {}

    static Reachability.Origin evalThrow(
            EffectBodyWalker w, BabbleParser.ThrowExpressionContext ctx) {
        w.accum.stmtHasSideEffect = true;
        Reachability.Origin orig = w.eval(ctx.expression());
        Type exprType = w.effectiveType(ctx.expression());
        boolean locallyCaught = false;
        if (exprType != null && exprType != Type.ERROR && exprType != Type.NOTHING) {
            for (EffectFlowState.TryFrame frame : w.flow.activeTryStack) {
                @SuppressWarnings("unchecked")
                List<BabbleParser.CatchClauseContext> catches =
                        (List<BabbleParser.CatchClauseContext>) frame.catchClauses;
                for (int i = 0; i < catches.size(); i++) {
                    BabbleParser.CatchClauseContext cc = catches.get(i);
                    Type catchType = w.ec.checker.catchTargetType(cc);
                    boolean matches;
                    if (cc.type() == null) {
                        matches = !ExceptionTyper.mayBeJavaError(exprType);
                    } else if (catchType != null && catchType != Type.ERROR) {
                        matches = w.ec.checker.isCatchSubtype(exprType, catchType);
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

    static Reachability.Origin evalTry(EffectBodyWalker w, BabbleParser.TryExpressionContext ctx) {
        Map<Object, Reachability.Origin> preEnv = new IdentityHashMap<>(w.flow.env);
        List<BabbleParser.CatchClauseContext> catches = ctx.catchClause();
        int outerFloor = w.flow.activeTryStack.size();
        EffectFlowState.TryFrame frame =
                new EffectFlowState.TryFrame(outerFloor, catches, catches.size(), preEnv);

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
        try {
            tryOrig = w.evalBlock(ctx.tryBlock, false);
        } finally {
            w.flow.activeTryStack.pop();
        }
        int tryEscape = w.flow.deepestThrowEscapeLevel;
        boolean tryThrowsJavaError = w.accum.throwsJavaError;
        boolean tryHermetic = w.accum.hermetic;
        boolean tryDeterministic = w.accum.deterministic;
        w.accum.hermetic = outerHermetic && tryHermetic;
        w.accum.deterministic = outerDeterministic && tryDeterministic;
        Map<Object, Reachability.Origin> afterTry = w.flow.env;
        frame.recordUnwindEnv(afterTry);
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
            BabbleParser.CatchClauseContext firstCatch = catches.get(0);
            String warnMsg = "try block cannot throw; catch clause is unreachable";
            String warnKey =
                    firstCatch.getStart().getLine()
                            + ":"
                            + firstCatch.getStart().getCharPositionInLine()
                            + ":WARN:"
                            + warnMsg;
            if (w.reportedMessages.add(warnKey)) {
                w.ec.checker.effectWarning(warnMsg, firstCatch);
            }
        }

        Map<Object, Reachability.Origin> catchEntryEnv = frame.unwindEnv;
        Map<Object, Reachability.Origin> finallyEntryEnv = w.mergeEnvs(catchEntryEnv, afterTry);
        Type tryType = w.ec.checker.rawTypeOf(ctx.tryBlock);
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
            BabbleParser.CatchClauseContext cc = catches.get(i);
            Type catchType = w.ec.checker.catchTargetType(cc);
            if (cc.type() == null || catchesJavaThrowable(catchType)) {
                catchesAllNonError = true;
            }
            if (catchesJavaThrowable(catchType) || catchesJavaError(catchType)) {
                catchesAllErrors = true;
            }
            w.flow.env = new IdentityHashMap<>(catchEntryEnv);
            Type boundType = w.ec.checker.typeOfDeclarationForEffects(cc);
            Reachability.Origin eOrig;
            if (boundType != null && w.ec.javaResolver.isDeeplyImmutable(boundType)) {
                eOrig = Reachability.Origin.IMMUTABLE;
            } else {
                Reachability.Origin localRouted = frame.caughtOrigins[i];
                if (tryHadNonLocalThrow || localRouted == null) {
                    Reachability.Origin nonLocal =
                            (!tryHermetic || !tryDeterministic)
                                    ? Reachability.Origin.ofExternal(cc, false)
                                    : new Reachability.Origin(
                                            Reachability.Origin.EMPTY_BITS,
                                            false,
                                            false,
                                            java.util.Set.of(cc),
                                            new Reachability.PathKey(cc, List.of()));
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
                                            localRouted.join(nonLocal), cc, boundType);
                } else {
                    eOrig = w.withLocalAliasKey(localRouted, cc, boundType);
                }
            }
            w.flow.env.put(cc, eOrig);
            w.accum.nothrow = true;
            w.accum.throwsJavaError = false;
            w.flow.deepestThrowEscapeLevel = Integer.MAX_VALUE;
            Reachability.Origin catchOrig = w.evalBlock(cc.catchBlock, false);
            int catchEscape = w.flow.deepestThrowEscapeLevel;
            allCatchesNothrow &= w.accum.nothrow && catchEscape >= outerFloor;
            anyCatchThrowsJavaError |= w.accum.throwsJavaError;
            if (catchEscape < outerFloor) {
                propagatedEscape = Math.min(propagatedEscape, catchEscape);
            }
            w.flow.env.remove(cc);
            Map<Object, Reachability.Origin> afterCatch = w.flow.env;
            finallyEntryEnv = w.mergeEnvs(finallyEntryEnv, afterCatch);
            Type catchBlockType = w.ec.checker.rawTypeOf(cc.catchBlock);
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
        if (ctx.finallyBlock != null) {
            w.flow.env = new IdentityHashMap<>(finallyEntryEnv);
            w.accum.nothrow = true;
            w.accum.throwsJavaError = false;
            w.flow.deepestThrowEscapeLevel = Integer.MAX_VALUE;
            w.evalBlock(ctx.finallyBlock, false, true);
            int finEscape = w.flow.deepestThrowEscapeLevel;
            finallyNothrow = w.accum.nothrow && finEscape >= outerFloor;
            finallyThrowsJavaError = w.accum.throwsJavaError;
            if (finEscape < outerFloor) {
                propagatedEscape = Math.min(propagatedEscape, finEscape);
            }
            w.ec.pass.analysis.effects().setTryFinallyNothrow(ctx, finallyNothrow);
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
        if (orig.uniqueOwner instanceof ParserRuleContext ownerDecl) {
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
            if (key instanceof ParserRuleContext decl) {
                Reachability.Origin now = postFinallyEnv.get(decl);
                if (now != null && !now.equals(refreshed)) {
                    if (now.moved && refreshed.uniqueOwner == decl) {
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
