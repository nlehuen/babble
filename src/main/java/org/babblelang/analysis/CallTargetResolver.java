package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.effects.Effect;
import org.babblelang.parser.BabbleParser;

/**
 * AST adapter that lowers Babble call targets (functions, methods, overloads, split overloads,
 * {@code recurse}, builtins, and {@code init}/{@code this(...)} constructors) into ANTLR-free
 * {@link CallContract} + {@link CallTransfer.CallSiteInput} bundles and executes {@link
 * CallTransfer#apply} ({@code BIP052-D1}, {@code BIP052-D15}, {@code BIP052-P2}).
 */
final class CallTargetResolver {
    private final EffectChecker ec;
    private final EffectBodyWalker w;
    private final TypingResults typing;

    CallTargetResolver(EffectChecker ec, EffectBodyWalker w) {
        this.ec = ec;
        this.w = w;
        this.typing = ec.checker.results();
    }

    Reachability.Origin evalCall(BabbleParser.CallContext call) {
        return evalCallLike(call, call.expression(), call.callParameters().callParameter());
    }

    private Reachability.Origin evalCallLike(
            ParserRuleContext call,
            BabbleParser.ExpressionContext calleeExpr,
            List<BabbleParser.CallParameterContext> args) {
        if (w.effectiveType(calleeExpr) instanceof Type.CoreCollection cc) {
            return CollectionEffectAnalyzer.evalCoreCollectionCall(ec, w, cc.kind(), call, args);
        }
        if (w.effectiveType(calleeExpr) instanceof Type.ArrayOfFactory) {
            return CollectionEffectAnalyzer.evalArrayOfCall(ec, w, call, args);
        }
        BabbleParser.ExpressionContext unwrappedCallee = EffectBodyWalker.unwrapParens(calleeExpr);
        if (unwrappedCallee instanceof BabbleParser.TypeApplyContext ta) {
            unwrappedCallee = EffectBodyWalker.unwrapParens(ta.expression());
        }
        Reachability.Origin recvOrig = Reachability.Origin.IMMUTABLE;
        Reachability.Origin calleeOrig = Reachability.Origin.IMMUTABLE;
        BabbleParser.ExpressionContext receiverExpr = null;
        Type arrayRecvType = null;
        Type.Array arrayRecv = null;
        String arrayMethodName = null;
        Type rangeElemType = null;
        String rangeMethodName = null;
        if (unwrappedCallee instanceof BabbleParser.SelectorContext sel
                && sel.expression() != null) {
            receiverExpr = sel.expression();
            Type recvType = w.effectiveType(receiverExpr);
            Type unwrappedRecv = TypeAlgebra.unwrapFrozen(recvType);
            if (unwrappedRecv instanceof Type.Array arr) {
                String mName = ScopeAnalysis.selectorName(sel);
                if (CollectionEffectAnalyzer.isArrayProtocolMethod(mName)) {
                    arrayRecvType = recvType;
                    arrayRecv = arr;
                    arrayMethodName = mName;
                }
            } else if (Type.rangeElement(unwrappedRecv) != null) {
                rangeElemType = Type.rangeElement(unwrappedRecv);
                rangeMethodName = ScopeAnalysis.selectorName(sel);
            }
            if (!(recvType instanceof Type.JavaPackage || recvType instanceof Type.Module)) {
                boolean preserveSizeDet =
                        "size".equals(arrayMethodName)
                                && CollectionEffectAnalyzer.isNonReassignedBareBinding(
                                        ec, receiverExpr);
                boolean detBefore = w.accum.deterministic;
                recvOrig = w.eval(receiverExpr);
                if (preserveSizeDet) {
                    w.accum.deterministic = detBefore;
                }
            }
        } else {
            calleeOrig = w.eval(calleeExpr);
        }

        Reachability.Origin[] argOrigins = new Reachability.Origin[args.size()];
        BabbleParser.ExpressionContext[] argExprs = new BabbleParser.ExpressionContext[args.size()];
        for (int i = 0; i < args.size(); i++) {
            argExprs[i] = args.get(i).expression();
            argOrigins[i] = w.eval(argExprs[i]);
            Type argType = w.effectiveType(argExprs[i]);
            for (Type m : Type.membersOf(argType)) {
                if (m instanceof Type.Function fn) {
                    BabbleParser.FunctionLiteralContext lit = ec.checker.literalOf(fn);
                    EffectChecker.CallableSummary innerSum =
                            lit != null ? ec.summaries.get(lit) : null;
                    if (innerSum != null && !innerSum.frameWriteOwners().isEmpty()) {
                        w.accum.stmtHasSideEffect = true;
                        MatchEffectAnalyzer.checkCaseFrameWrite(w, argExprs[i]);
                    }
                }
            }
        }

        Type resType = ec.checker.rawTypeOf(call);
        if (arrayMethodName != null) {
            return CollectionEffectAnalyzer.evalArrayMethodCall(
                    ec,
                    w,
                    call,
                    receiverExpr,
                    recvOrig,
                    arrayRecvType,
                    arrayRecv,
                    arrayMethodName,
                    args,
                    argExprs,
                    argOrigins,
                    resType);
        }
        if (rangeMethodName != null) {
            return CollectionEffectAnalyzer.evalRangeMethodCall(
                    ec, w, call, rangeElemType, rangeMethodName, argExprs, resType);
        }
        Type calleeType = ec.checker.rawTypeOf(calleeExpr);

        // 1. Non-call linguistic special forms (`import`, `discard`, `move`, `freeze`, scalar cast)
        if (calleeExpr instanceof BabbleParser.CoreScalarRefContext) {
            return evalCoreConversionCall(resType, argExprs);
        }
        if (isImportCall(calleeExpr)) {
            return evalImportCall(call, resType);
        }
        if (calleeType == OperatorTypes.DISCARD_FUNCTION) {
            if (w.flow.constructingSelf
                    && argExprs.length == 1
                    && InitEffectAnalyzer.isDirectThisExpr(argExprs[0])) {
                w.reportOnce("Cannot move or consume this inside init", argExprs[0]);
            }
            w.accum.stmtHasSideEffect = true;
            return Reachability.Origin.IMMUTABLE;
        }
        if (calleeType == OperatorTypes.MOVE_FUNCTION) {
            return evalMoveCall(call, argExprs, argOrigins, resType);
        }
        if (calleeType == OperatorTypes.FREEZE_FUNCTION) {
            return evalFreezeCall(argExprs, argOrigins);
        }

        // 2 & 3. Java methods, constructors, and functional-interface SAM wrappers
        Reachability.Origin javaOut =
                JavaCallLowering.tryEvalJavaCall(
                        ec,
                        w,
                        this,
                        call,
                        calleeExpr,
                        calleeType,
                        receiverExpr,
                        recvOrig,
                        calleeOrig,
                        argExprs,
                        argOrigins,
                        resType);
        if (javaOut != null) {
            return javaOut;
        }

        // 4a. Delegating constructor call `this(...)` inside `init` (BIP040-D5)
        if (call instanceof BabbleParser.CallContext cc
                && ec.pass.analysis.calls().isDelegatingThisCall(cc)) {
            return evalDelegatingThisCall(cc, calleeExpr, args, argExprs, argOrigins);
        }

        // 4. Babble class constructor call `Point(1, 2)`
        if (calleeType instanceof Type.ClassValue cv && !cv.node().isInterface()) {
            return evalClassConstructorCall(
                    cv, call, calleeExpr, args, argExprs, argOrigins, resType);
        }

        // 5. Babble `recurse(...)`
        if (calleeExpr instanceof BabbleParser.RecurseContext
                && w.owner instanceof BabbleParser.FunctionLiteralContext selfFn) {
            return evalBabbleRecurse(call, calleeExpr, selfFn, args, argExprs, argOrigins, resType);
        }

        // 6. Babble function / method / overload set / union of functions
        if (calleeType instanceof Type.Overloaded) {
            TypeChecker.ResolvedOverloadCall resolved =
                    call instanceof BabbleParser.CallContext cc
                            ? typing.resolvedOverloadCall(cc)
                            : null;
            if (resolved != null) {
                return evalBabbleOverload(
                        call,
                        calleeExpr,
                        calleeOrig,
                        resolved,
                        receiverExpr,
                        recvOrig,
                        args,
                        argExprs,
                        argOrigins,
                        resType);
            }
        }
        if (calleeType instanceof Type.Function || calleeType instanceof Type.Union) {
            return evalBabbleCallableType(
                    call,
                    calleeExpr,
                    calleeOrig,
                    calleeType,
                    receiverExpr,
                    recvOrig,
                    args,
                    argExprs,
                    argOrigins,
                    resType);
        }
        return Reachability.Origin.IMMUTABLE;
    }

    private Reachability.Origin evalCoreConversionCall(
            Type target, BabbleParser.ExpressionContext[] argExprs) {
        if (argExprs.length != 1) {
            return Reachability.Origin.IMMUTABLE;
        }
        Type src = w.effectiveType(argExprs[0]);
        if (target == Type.STRING) {
            w.applyEffects(ec.javaResolver.toStringProfile(src));
            return Reachability.Origin.IMMUTABLE;
        }
        boolean isTotalNumericWidening =
                Type.isNumericScalar(src)
                        && Type.isNumericScalar(target)
                        && Type.numericRank(src) <= Type.numericRank(target);
        boolean isTotalCharWidening =
                src == Type.CHAR
                        && (target == Type.INT
                                || target == Type.LONG
                                || target == Type.FLOAT
                                || target == Type.DOUBLE);
        if (target != src && !isTotalNumericWidening && !isTotalCharWidening) {
            w.accum.nothrow = false;
        }
        return Reachability.Origin.IMMUTABLE;
    }

    private boolean isImportCall(BabbleParser.ExpressionContext calleeExpr) {
        if (calleeExpr.getParent() instanceof BabbleParser.CallContext cc
                && BlockScopes.staticImport(cc) != null) {
            return true;
        }
        if (calleeExpr instanceof BabbleParser.SelectorContext sel && sel.expression() == null) {
            String name = sel.ID().getText();
            if (("import".equals(name) || "importe".equals(name))
                    && ec.checker.resolveNameForEffects(name, ec.checker.occurrenceScopeOf(sel))
                            == null) {
                return true;
            }
        }
        return false;
    }

    private Reachability.Origin evalImportCall(ParserRuleContext call, Type resType) {
        boolean staticTopLevelHermeticImport = false;
        if (w.owner instanceof BabbleParser.FileContext) {
            ModuleInterface imported = ec.pass.modules.get(call);
            if (imported != null && imported.isInitHermetic()) {
                staticTopLevelHermeticImport = true;
            }
        }
        if (!staticTopLevelHermeticImport) {
            w.accum.hermetic = false;
        }
        w.accum.deterministic = false;
        w.accum.nothrow = false;
        w.accum.terminating = false;
        return Reachability.Origin.ofExternal(call, ec.javaResolver.isDeeplyImmutable(resType));
    }

    private Reachability.Origin evalMoveCall(
            ParserRuleContext call,
            BabbleParser.ExpressionContext[] argExprs,
            Reachability.Origin[] argOrigins,
            Type resType) {
        if (argExprs.length != 1) {
            return Reachability.Origin.IMMUTABLE;
        }
        if (w.flow.constructingSelf && InitEffectAnalyzer.isDirectThisExpr(argExprs[0])) {
            w.reportOnce("Cannot move or consume this inside init", argExprs[0]);
            return Reachability.Origin.IMMUTABLE;
        }
        ParserRuleContext decl = w.resolveOwnedLocalDecl(argExprs[0]);
        Reachability.Origin orig = argOrigins[0];
        if (decl == null) {
            w.reportOnce(
                    "Cannot move expression: target must be a unique local variable", argExprs[0]);
            return Reachability.Origin.ofExternal(call, ec.javaResolver.isDeeplyImmutable(resType));
        }
        MatchEffectAnalyzer.checkCaseConsume(w, decl, "move", argExprs[0]);
        if (orig.moved) {
            return Reachability.Origin.ofUnique(
                    call, null, ec.javaResolver.isDeeplyImmutable(resType));
        }
        if (w.config.paramIndex().containsKey(decl)
                && w.accum.borrowParams[w.config.paramIndex().get(decl)]) {
            w.reportOnce("Cannot move borrowed parameter " + argExprs[0].getText(), argExprs[0]);
            return Reachability.Origin.ofExternal(call, ec.javaResolver.isDeeplyImmutable(resType));
        }
        if (!orig.unique) {
            w.reportOnce(
                    "Cannot move " + argExprs[0].getText() + ": variable is not unique",
                    argExprs[0]);
            return Reachability.Origin.ofExternal(call, ec.javaResolver.isDeeplyImmutable(resType));
        }
        w.flow.env.put(decl, Reachability.Origin.MOVED);
        return Reachability.Origin.ofUnique(call, null, ec.javaResolver.isDeeplyImmutable(resType));
    }

    private Reachability.Origin evalFreezeCall(
            BabbleParser.ExpressionContext[] argExprs, Reachability.Origin[] argOrigins) {
        if (argExprs.length != 1) {
            return Reachability.Origin.IMMUTABLE;
        }
        if (w.flow.constructingSelf && InitEffectAnalyzer.isDirectThisExpr(argExprs[0])) {
            w.reportOnce("Cannot move or consume this inside init", argExprs[0]);
            return Reachability.Origin.IMMUTABLE;
        }
        Reachability.Origin orig = argOrigins[0];
        Type argType = w.effectiveType(argExprs[0]);
        if (!orig.moved) {
            if (orig.unique) {
                if (orig.uniqueOwner instanceof ParserRuleContext decl) {
                    MatchEffectAnalyzer.checkCaseConsume(w, decl, "freeze", argExprs[0]);
                    if (w.config.paramIndex().containsKey(decl)
                            && w.accum.borrowParams[w.config.paramIndex().get(decl)]) {
                        w.reportOnce(
                                "Cannot freeze borrowed parameter " + argExprs[0].getText(),
                                argExprs[0]);
                    } else {
                        w.flow.env.put(decl, Reachability.Origin.MOVED);
                    }
                }
            } else if (!ec.javaResolver.isDeeplyImmutable(argType)
                    && orig != Reachability.Origin.IMMUTABLE
                    && argType != Type.ERROR) {
                w.reportOnce(
                        "Cannot freeze expression: value is not unique or deeply immutable",
                        argExprs[0]);
            }
        }
        return Reachability.Origin.IMMUTABLE;
    }

    Reachability.Origin evalBabbleRecurse(
            ParserRuleContext call,
            BabbleParser.ExpressionContext calleeExpr,
            BabbleParser.FunctionLiteralContext selfFn,
            List<BabbleParser.CallParameterContext> args,
            BabbleParser.ExpressionContext[] argExprs,
            Reachability.Origin[] argOrigins,
            Type resType) {
        EffectChecker.CallableSummary selfSum =
                ec.summaries.getOrDefault(selfFn, ec.initialSummary(selfFn));
        Type selfRaw = typing.typeOf(selfFn);
        List<Type.Parameter> fParams =
                selfRaw instanceof Type.Function tf ? tf.parameters() : List.of();
        boolean hasRecv = EffectModifiers.canReferenceThis(w.ownerScope);
        Reachability.Origin selfRecv =
                hasRecv
                        ? Reachability.Origin.ofThis(Reachability.THIS_KEY, false)
                        : Reachability.Origin.IMMUTABLE;
        CallContract contract = buildBabbleContract(selfSum, hasRecv, resType, Set.of(), null);
        List<CallTransfer.CallArg> callArgs =
                buildBabbleArgs(call, fParams, Set.of(), args, argExprs, argOrigins, null);
        CallTransfer.CallSiteInput input =
                new CallTransfer.CallSiteInput(
                        call,
                        calleeExpr.getText(),
                        null,
                        resType,
                        hasRecv,
                        hasRecv,
                        call,
                        "this",
                        Type.ANY,
                        selfRecv,
                        Reachability.Origin.IMMUTABLE,
                        false,
                        callArgs,
                        Map.of());
        return CallTransfer.apply(contract, input, w.state, w);
    }

    Reachability.Origin evalBabbleOverload(
            ParserRuleContext call,
            BabbleParser.ExpressionContext calleeExpr,
            Reachability.Origin calleeOrig,
            TypeChecker.ResolvedOverloadCall resolved,
            BabbleParser.ExpressionContext receiverExpr,
            Reachability.Origin recvOrig,
            List<BabbleParser.CallParameterContext> args,
            BabbleParser.ExpressionContext[] argExprs,
            Reachability.Origin[] argOrigins,
            Type resType) {
        if (!resolved.isSplit() && resolved.altType() != null) {
            return evalBabbleCallableType(
                    call,
                    calleeExpr,
                    calleeOrig,
                    resolved.altType(),
                    receiverExpr,
                    recvOrig,
                    args,
                    argExprs,
                    argOrigins,
                    resType);
        }
        Reachability.Origin combinedOut = Reachability.Origin.IMMUTABLE;
        Map<Object, Reachability.Origin> initialEnv = w.flow.snapshot();
        Map<Object, Reachability.Origin> mergedEnv = null;
        for (TypeChecker.ResolvedSplitBranch b : resolved.splitBranches()) {
            w.flow.restore(initialEnv);
            Reachability.Origin branchOut =
                    evalBabbleCallableMember(
                            call,
                            calleeExpr,
                            calleeOrig,
                            b.altType(),
                            b.spreadAdapts(),
                            receiverExpr,
                            recvOrig,
                            args,
                            argExprs,
                            argOrigins,
                            resType);
            combinedOut =
                    combinedOut == Reachability.Origin.IMMUTABLE
                            ? branchOut
                            : combinedOut.join(branchOut);
            mergedEnv =
                    mergedEnv == null
                            ? w.flow.snapshot()
                            : EffectFlowState.FlowEnv.mergeEnvs(mergedEnv, w.flow.env);
        }
        if (mergedEnv != null) {
            w.flow.env = mergedEnv;
        }
        return combinedOut;
    }

    Reachability.Origin evalBabbleCallableType(
            ParserRuleContext call,
            BabbleParser.ExpressionContext calleeExpr,
            Reachability.Origin calleeOrig,
            Type calleeType,
            BabbleParser.ExpressionContext receiverExpr,
            Reachability.Origin recvOrig,
            List<BabbleParser.CallParameterContext> args,
            BabbleParser.ExpressionContext[] argExprs,
            Reachability.Origin[] argOrigins,
            Type resType) {
        List<Type> members = Type.membersOf(calleeType);
        Reachability.Origin combinedOut = Reachability.Origin.IMMUTABLE;
        for (Type member : members) {
            if (!(member instanceof Type.Function fn)) {
                continue;
            }
            Reachability.Origin memberOut =
                    evalBabbleCallableMember(
                            call,
                            calleeExpr,
                            calleeOrig,
                            fn,
                            null,
                            receiverExpr,
                            recvOrig,
                            args,
                            argExprs,
                            argOrigins,
                            resType);
            combinedOut =
                    combinedOut == Reachability.Origin.IMMUTABLE
                            ? memberOut
                            : combinedOut.join(memberOut);
        }
        return combinedOut;
    }

    Reachability.Origin evalBabbleCallableMember(
            ParserRuleContext call,
            BabbleParser.ExpressionContext calleeExpr,
            Reachability.Origin calleeOrig,
            Type.Function fn,
            LoweringTargets.SpreadAdapt[] explicitAdapts,
            BabbleParser.ExpressionContext receiverExpr,
            Reachability.Origin recvOrig,
            List<BabbleParser.CallParameterContext> args,
            BabbleParser.ExpressionContext[] argExprs,
            Reachability.Origin[] argOrigins,
            Type resType) {
        EffectChecker.CallableSummary summary =
                resolveBabbleCallSummary(
                        fn, calleeExpr, receiverExpr, recvOrig, args, argExprs, argOrigins);
        boolean isSuperSel =
                calleeExpr instanceof BabbleParser.SelectorContext s
                        && s.expression() instanceof BabbleParser.SuperExpressionContext;
        boolean isMethodCall =
                receiverExpr != null
                        || calleeExpr instanceof BabbleParser.SuperExpressionContext
                        || isSuperSel;
        Reachability.Origin effectiveRecvOrig =
                isSuperSel ? Reachability.Origin.ofThis(Reachability.THIS_KEY, false) : recvOrig;
        BabbleParser.FunctionLiteralContext lit = ec.checker.literalOf(fn);
        CallContract contract =
                buildBabbleContract(
                        summary, isMethodCall, resType, fn.forwardedEffectParams(), lit);
        List<CallTransfer.CallArg> callArgs =
                buildBabbleArgs(
                        call,
                        fn.parameters(),
                        fn.forwardedEffectParams(),
                        args,
                        argExprs,
                        argOrigins,
                        explicitAdapts);
        Map<Integer, List<CallTransfer.CallbackCandidate>> omittedDefaults =
                buildOmittedCallbackDefaults(fn, callArgs);
        boolean lexicallyEnclosed =
                !isMethodCall && lit != null && isLexicallyEnclosedInWalker(lit);
        Type recvType =
                isMethodCall
                        ? (receiverExpr != null ? w.effectiveType(receiverExpr) : Type.ANY)
                        : null;
        CallTransfer.CallSiteInput input =
                new CallTransfer.CallSiteInput(
                        call,
                        calleeExpr.getText(),
                        null,
                        resType,
                        isMethodCall,
                        isMethodCall && receiverExpr == null,
                        receiverExpr != null ? receiverExpr : call,
                        receiverExpr != null ? receiverExpr.getText() : "this",
                        recvType,
                        effectiveRecvOrig,
                        calleeOrig != null ? calleeOrig : Reachability.Origin.IMMUTABLE,
                        lexicallyEnclosed,
                        callArgs,
                        omittedDefaults);
        return CallTransfer.apply(contract, input, w.state, w);
    }

    Reachability.Origin evalDelegatingThisCall(
            BabbleParser.CallContext cc,
            BabbleParser.ExpressionContext calleeExpr,
            List<BabbleParser.CallParameterContext> args,
            BabbleParser.ExpressionContext[] argExprs,
            Reachability.Origin[] argOrigins) {
        ScopeNode ts = BlockScopes.thisScope(w.ownerScope);
        TypeNode node = ts != null ? ts.type : null;
        if (node != null) {
            int ctorIdx = ec.checker.resolvedConstructorIndexForEffects(cc);
            EffectChecker.CallableSummary cs = ec.constructorSummary(node, ctorIdx);
            if (cs != null) {
                if (!cs.effects().borrowThis()) {
                    w.accum.borrowThis = false;
                }
                List<Type.Parameter> cParams =
                        ec.checker.constructorParamsForEffects(node, ctorIdx);
                for (int i = 0; i < args.size(); i++) {
                    int pIdx = ec.checker.parameterIndexForArg(cParams, args, args.get(i));
                    boolean storedInSelf = pIdx >= 0 && cs.ctorStoredParams().get(pIdx);
                    boolean uniqueP =
                            pIdx >= 0
                                    && pIdx < cs.paramModes().length
                                    && cs.paramModes()[pIdx].unique();
                    if (storedInSelf
                            && !uniqueP
                            && !w.isUnattachedUniqueOrImmutable(
                                    argOrigins[i], w.effectiveType(argExprs[i]))) {
                        w.accum.ctorStoredParams.or(argOrigins[i].flattenElements().params);
                    }
                }
                Set<Integer> forwarded = constructorForwardedParams(node, ctorIdx, cParams);
                CallContract contract =
                        buildConstructorContract(
                                cs, forwarded, CallContract.ReturnRecipe.IMMUTABLE);
                List<CallTransfer.CallArg> callArgs =
                        buildBabbleArgs(cc, cParams, forwarded, args, argExprs, argOrigins, null);
                CallTransfer.CallSiteInput input =
                        new CallTransfer.CallSiteInput(
                                cc,
                                calleeExpr.getText(),
                                null,
                                Type.NULL,
                                false,
                                false,
                                null,
                                null,
                                null,
                                Reachability.Origin.IMMUTABLE,
                                Reachability.Origin.IMMUTABLE,
                                false,
                                callArgs,
                                buildOmittedCallbackDefaults(cParams, forwarded, callArgs));
                CallTransfer.apply(contract, input, w.state, w);
            }
        }
        return Reachability.Origin.IMMUTABLE;
    }

    Reachability.Origin evalClassConstructorCall(
            Type.ClassValue cv,
            ParserRuleContext call,
            BabbleParser.ExpressionContext calleeExpr,
            List<BabbleParser.CallParameterContext> args,
            BabbleParser.ExpressionContext[] argExprs,
            Reachability.Origin[] argOrigins,
            Type resType) {
        int ctorIdx =
                call instanceof BabbleParser.CallContext cc
                        ? ec.checker.resolvedConstructorIndexForEffects(cc)
                        : 0;
        EffectChecker.CallableSummary cs = ec.constructorSummary(cv.node(), ctorIdx);
        boolean imm = ec.javaResolver.isDeeplyImmutable(resType);
        boolean ctorHermetic = cs != null && cs.effects().isHermetic();
        boolean ctorFresh = ctorHermetic && cs.effects().borrowThis();
        Reachability.Origin ctorOrigin =
                ctorFresh
                        ? Reachability.Origin.ofUnique(call, null, imm)
                        : Reachability.Origin.ofExternal(call, imm);
        if (cv.node().ctx instanceof BabbleParser.ClassExpressionContext clsCtx) {
            Reachability.Origin clsCaptured =
                    InitEffectAnalyzer.collectCapturedOrigin(ec, w, clsCtx, "captured class", call);
            if (clsCaptured != Reachability.Origin.IMMUTABLE) {
                ctorOrigin =
                        ctorOrigin == Reachability.Origin.IMMUTABLE
                                ? Reachability.Origin.ofUnique(call, null, false)
                                        .absorbElement(clsCaptured)
                                : ctorOrigin.absorbElement(clsCaptured);
            }
        }
        if (cs != null) {
            List<Type.Parameter> cParams =
                    ec.checker.constructorParamsForEffects(cv.node(), ctorIdx);
            boolean directPrimaryFields =
                    InitEffectAnalyzer.isDirectPrimaryFieldConstructor(cv.node(), ctorIdx);
            for (int i = 0; i < args.size(); i++) {
                int pIdx = ec.checker.parameterIndexForArg(cParams, args, args.get(i));
                boolean storedInSelf = pIdx >= 0 && cs.ctorStoredParams().get(pIdx);
                CallContract.SlotMode pm =
                        pIdx >= 0 && pIdx < cs.paramModes().length
                                ? cs.paramModes()[pIdx]
                                : CallContract.SlotMode.SHARED_READ;
                boolean borrowed = pIdx >= 0 && pm.borrow();
                boolean uniqueP = pIdx >= 0 && pm.unique();
                if ((storedInSelf || !borrowed)
                        && !uniqueP
                        && !w.isUnattachedUniqueOrImmutable(
                                argOrigins[i], w.effectiveType(argExprs[i]))) {
                    if (argOrigins[i].owned() && argOrigins[i].uniqueOwner != null) {
                        w.demoteUniqueOwner(
                                argOrigins[i].uniqueOwner, Reachability.Origin.IMMUTABLE);
                    }
                    if (!imm) {
                        String fieldName =
                                (directPrimaryFields && pIdx >= 0 && pIdx < cParams.size())
                                        ? cParams.get(pIdx).name()
                                        : Reachability.ANY_FIELD;
                        ctorOrigin =
                                ctorFresh
                                        ? ctorOrigin.absorbField(fieldName, argOrigins[i])
                                        : ctorOrigin.withFieldPaths(fieldName, argOrigins[i]);
                    }
                }
            }
            Set<Integer> forwarded = constructorForwardedParams(cv.node(), ctorIdx, cParams);
            CallContract contract =
                    buildConstructorContract(cs, forwarded, CallContract.ReturnRecipe.IMMUTABLE);
            List<CallTransfer.CallArg> callArgs =
                    buildBabbleArgs(call, cParams, forwarded, args, argExprs, argOrigins, null);
            CallTransfer.CallSiteInput input =
                    new CallTransfer.CallSiteInput(
                            call,
                            calleeExpr.getText(),
                            null,
                            Type.NULL,
                            false,
                            false,
                            null,
                            null,
                            null,
                            Reachability.Origin.IMMUTABLE,
                            Reachability.Origin.IMMUTABLE,
                            false,
                            callArgs,
                            buildOmittedCallbackDefaults(cParams, forwarded, callArgs));
            CallTransfer.apply(contract, input, w.state, w);
        }
        return ctorOrigin;
    }

    private CallContract buildBabbleContract(
            EffectChecker.CallableSummary summary,
            boolean isMethodCall,
            Type resType,
            Set<Integer> forwardedEffectParams,
            BabbleParser.FunctionLiteralContext calleeLit) {
        boolean effectiveBorrowRecv =
                !isMethodCall
                        || summary.effects().borrowThis()
                        || (summary.purity().mutatesNothing()
                                && !summary.effects().mutThis()
                                && summary.effects().isNothrow()
                                && ec.javaResolver.isDeeplyImmutable(resType));
        CallContract.SlotMode recvMode =
                isMethodCall
                        ? new CallContract.SlotMode(
                                summary.effects().mutThis(),
                                summary.effects().mutThis() && !summary.deepMutThis(),
                                effectiveBorrowRecv,
                                false,
                                summary.readsThis())
                        : summary.receiverMode();
        List<CallContract.CallbackClause> cbs =
                buildForwardedCallbackClauses(forwardedEffectParams);
        Set<Object> retLocals = Set.of();
        if (calleeLit != null) {
            Set<ParserRuleContext> raw = ec.returnedFrameLocals.get(calleeLit);
            if (raw != null && !raw.isEmpty()) {
                Set<Object> copy = Collections.newSetFromMap(new IdentityHashMap<>());
                copy.addAll(raw);
                retLocals = copy;
            }
        }
        boolean purePreserveFresh =
                summary.returnKnown()
                        && summary.purity() == Purity.PURE
                        && !(isMethodCall && summary.effects().mutThis())
                        && summary.frameWriteOwners().isEmpty();
        CallContract.ReturnRecipe recipe =
                new CallContract.ReturnRecipe.SummaryFlow(
                        summary.returnKnown(),
                        summary.returnThis(),
                        summary.returnParams(),
                        summary.returnExternal(),
                        retLocals,
                        purePreserveFresh);
        boolean localFreshRecvConfined =
                summary.effects().isHermetic()
                        && effectiveBorrowRecv
                        && summary.purity().mutatesNothing();
        return new CallContract(
                summary.effects(),
                summary.throwsJavaError(),
                false,
                false,
                false,
                summary.frameReadOwners(),
                summary.frameWriteOwners(),
                recvMode,
                summary.paramModes(),
                false,
                cbs,
                recipe,
                localFreshRecvConfined);
    }

    private CallContract buildConstructorContract(
            EffectChecker.CallableSummary cs,
            Set<Integer> forwarded,
            CallContract.ReturnRecipe recipe) {
        // Note: constructors do not check readParams historically or read receiver; keep
        // summary's exact paramModes (including read flags) and frame owners.
        return new CallContract(
                cs.effects(),
                cs.throwsJavaError(),
                false,
                false,
                false,
                cs.frameReadOwners(),
                cs.frameWriteOwners(),
                null,
                cs.paramModes(),
                false,
                buildForwardedCallbackClauses(forwarded),
                recipe,
                false);
    }

    private List<CallContract.CallbackClause> buildForwardedCallbackClauses(
            Set<Integer> forwarded) {
        if (forwarded.isEmpty()) {
            return List.of();
        }
        List<CallContract.CallbackClause> cbs = new ArrayList<>(forwarded.size());
        for (int pIdx : forwarded) {
            cbs.add(
                    new CallContract.CallbackClause(
                            pIdx,
                            CallContract.CallbackInvocation.SYNCHRONOUS,
                            true,
                            null,
                            CallContract.CallbackReturnSink.DISCARDED,
                            null));
        }
        return List.copyOf(cbs);
    }

    private List<CallTransfer.CallArg> buildBabbleArgs(
            ParserRuleContext call,
            List<Type.Parameter> calleeParams,
            Set<Integer> forwardedEffectParams,
            List<BabbleParser.CallParameterContext> args,
            BabbleParser.ExpressionContext[] argExprs,
            Reachability.Origin[] argOrigins,
            LoweringTargets.SpreadAdapt[] explicitAdapts) {
        List<CallTransfer.CallArg> out = new ArrayList<>(args.size());
        for (int i = 0; i < args.size(); i++) {
            int pIdx = ec.checker.parameterIndexForArg(calleeParams, args, args.get(i));
            Type argType = w.effectiveType(argExprs[i]);
            Reachability.Origin effectiveOrig = argOrigins[i];
            boolean copiedSpread = false;
            boolean mutCopiedSpread = false;
            if (ScopeAnalysis.isSpread(args.get(i))) {
                w.recordTargetRead(argOrigins[i], argType);
                LoweringTargets.SpreadAdapt adapt =
                        explicitAdapts != null
                                ? (i < explicitAdapts.length ? explicitAdapts[i] : null)
                                : ec.checker.spreadAdapt(call, i);
                if (adapt != null
                        && (adapt.kind() == LoweringTargets.SpreadKind.TO_LIST_COPY
                                || adapt.kind() == LoweringTargets.SpreadKind.TO_ARRAY)) {
                    copiedSpread = true;
                    Type elemType = ec.checker.extractSequenceElement(argType);
                    if ((elemType != null && ec.javaResolver.isDeeplyImmutable(elemType))
                            || w.isUnattachedUniqueOrImmutable(argOrigins[i], argType)) {
                        effectiveOrig = Reachability.Origin.ofUnique(argExprs[i], null, false);
                    } else {
                        mutCopiedSpread = true;
                        effectiveOrig =
                                Reachability.Origin.ofUnique(argExprs[i], null, false)
                                        .absorbElement(argOrigins[i]);
                    }
                }
            }
            String pName =
                    pIdx >= 0 && pIdx < calleeParams.size()
                            ? calleeParams.get(pIdx).name()
                            : ("#" + i);
            boolean isForwardedSlot = forwardedEffectParams.contains(pIdx);
            boolean forwardedParam = isForwardedSlot && isForwardedParamExpr(argExprs[i]);
            List<CallTransfer.CallbackCandidate> candidates = List.of();
            if (isForwardedSlot && !forwardedParam) {
                candidates = buildBabbleCallbackCandidates(argType);
                // P2 bridge for boundMethodReceivers (retired when P4 attaches CaptureInfo at
                // evalSelector).
                boolean anyMutThis = false;
                for (CallTransfer.CallbackCandidate c : candidates) {
                    if (!c.unknown() && c.effects().mutThis()) {
                        anyMutThis = true;
                        break;
                    }
                }
                if (anyMutThis && effectiveOrig.capture == null) {
                    BabbleParser.ExpressionContext unwrapped =
                            EffectBodyWalker.unwrapParens(argExprs[i]);
                    if (unwrapped instanceof BabbleParser.SelectorContext s
                            && s.expression() != null) {
                        Reachability.Origin boundRecv = w.boundMethodReceivers.get(s);
                        if (boundRecv != null) {
                            boolean frozen = w.containsFrozen(w.effectiveType(s.expression()));
                            Reachability.CaptureInfo cap =
                                    Reachability.CaptureInfo.of(
                                            List.of(
                                                    new Reachability.CapturedSlot(
                                                            boundRecv,
                                                            true,
                                                            false,
                                                            frozen,
                                                            s.expression().getText())),
                                            Set.of(),
                                            Set.of());
                            effectiveOrig = effectiveOrig.withCapture(cap);
                        }
                    }
                }
            }
            out.add(
                    new CallTransfer.CallArg(
                            pIdx,
                            pName,
                            argExprs[i].getText(),
                            argExprs[i],
                            argType,
                            argOrigins[i],
                            effectiveOrig,
                            copiedSpread,
                            mutCopiedSpread,
                            InitEffectAnalyzer.isDirectThisExpr(argExprs[i]),
                            true,
                            forwardedParam,
                            -1,
                            candidates));
        }
        return out;
    }

    private List<CallTransfer.CallbackCandidate> buildBabbleCallbackCandidates(Type argType) {
        List<CallTransfer.CallbackCandidate> out = new ArrayList<>();
        for (Type m : Type.membersOf(argType)) {
            if (m instanceof Type.Function f) {
                out.add(candidateForFunction(f));
            } else if (m instanceof Type.Overloaded ov) {
                for (Type.Function f : ov.alternatives()) {
                    out.add(candidateForFunction(f));
                }
            } else if (m != Type.ERROR && m != Type.NULL) {
                out.add(CallTransfer.CallbackCandidate.UNKNOWN);
            }
        }
        return out;
    }

    private CallTransfer.CallbackCandidate candidateForFunction(Type.Function fn) {
        BabbleParser.FunctionLiteralContext lit = ec.checker.literalOf(fn);
        if (lit != null && ec.summaries.containsKey(lit)) {
            EffectChecker.CallableSummary sum = ec.summaries.get(lit);
            return new CallTransfer.CallbackCandidate(
                    false,
                    sum.effects(),
                    sum.throwsJavaError(),
                    sum.receiverMode(),
                    sum.paramModes(),
                    sum.frameReadOwners(),
                    sum.frameWriteOwners(),
                    false,
                    null,
                    isLexicallyEnclosedInWalker(lit),
                    Reachability.Origin.IMMUTABLE);
        }
        CallContract.SlotMode[] pModes = slotModesFromParameters(fn.parameters());
        return new CallTransfer.CallbackCandidate(
                false,
                fn.effects(),
                !fn.effects().isNothrow(),
                new CallContract.SlotMode(
                        fn.effects().mutThis(), false, fn.effects().borrowThis(), false, true),
                pModes,
                Set.of(),
                Set.of(),
                false,
                null,
                false,
                Reachability.Origin.IMMUTABLE);
    }

    private Map<Integer, List<CallTransfer.CallbackCandidate>> buildOmittedCallbackDefaults(
            Type.Function fn, List<CallTransfer.CallArg> callArgs) {
        return buildOmittedCallbackDefaults(fn.parameters(), fn.forwardedEffectParams(), callArgs);
    }

    private Map<Integer, List<CallTransfer.CallbackCandidate>> buildOmittedCallbackDefaults(
            List<Type.Parameter> params,
            Set<Integer> forwarded,
            List<CallTransfer.CallArg> callArgs) {
        if (forwarded.isEmpty()) {
            return Map.of();
        }
        Set<Integer> supplied = new HashSet<>();
        for (CallTransfer.CallArg a : callArgs) {
            if (a.formalIndex() >= 0) {
                supplied.add(a.formalIndex());
            }
        }
        Map<Integer, List<CallTransfer.CallbackCandidate>> out = new HashMap<>();
        for (int pIdx : forwarded) {
            if (supplied.contains(pIdx) || pIdx < 0 || pIdx >= params.size()) {
                continue;
            }
            Type paramType = params.get(pIdx).type();
            List<CallTransfer.CallbackCandidate> defs = new ArrayList<>();
            for (Type m : Type.membersOf(paramType)) {
                if (m instanceof Type.Function f) {
                    defs.add(candidateForStaticFunctionType(f));
                } else if (m instanceof Type.Overloaded ov) {
                    for (Type.Function f : ov.alternatives()) {
                        defs.add(candidateForStaticFunctionType(f));
                    }
                }
            }
            if (!defs.isEmpty()) {
                out.put(pIdx, defs);
            }
        }
        return out;
    }

    private CallTransfer.CallbackCandidate candidateForStaticFunctionType(Type.Function fn) {
        return new CallTransfer.CallbackCandidate(
                false,
                fn.effects(),
                !fn.effects().isNothrow(),
                new CallContract.SlotMode(
                        fn.effects().mutThis(), false, fn.effects().borrowThis(), false, true),
                slotModesFromParameters(fn.parameters()),
                Set.of(),
                Set.of(),
                false,
                null,
                false,
                Reachability.Origin.IMMUTABLE);
    }

    private CallContract.SlotMode[] slotModesFromParameters(List<Type.Parameter> params) {
        CallContract.SlotMode[] out = new CallContract.SlotMode[params.size()];
        for (int i = 0; i < params.size(); i++) {
            Type.Parameter p = params.get(i);
            out[i] =
                    new CallContract.SlotMode(
                            p.mut(),
                            false,
                            p.borrow(),
                            p.unique(),
                            !ec.javaResolver.isDeeplyImmutable(p.type()));
        }
        return out;
    }

    private Set<Integer> constructorForwardedParams(
            TypeNode node, int ctorIdx, List<Type.Parameter> cParams) {
        if (node == null || ctorIdx < 0 || ctorIdx >= node.constructors.size()) {
            return Set.of();
        }
        TypeNode.Constructor ctor = node.constructors.get(ctorIdx);
        if (ctor.initBlock == null || ctor.initBlock.effectPrefix() == null) {
            return Set.of();
        }
        return TypeAnnotations.resolveForwardedParams(ctor.initBlock.effectPrefix(), cParams);
    }

    boolean isForwardedParamExpr(BabbleParser.ExpressionContext expr) {
        BabbleParser.ExpressionContext unwrapped = EffectBodyWalker.unwrapParens(expr);
        if (!(unwrapped instanceof BabbleParser.SelectorContext s) || s.expression() != null) {
            return false;
        }
        Object resolved =
                ec.checker.resolveNameForEffects(s.ID().getText(), ec.checker.occurrenceScopeOf(s));
        if (!(resolved instanceof ParserRuleContext decl)) {
            return false;
        }
        Integer idx = w.config.paramIndex().get(decl);
        if (idx != null && w.config.forwardedParams().contains(idx)) {
            return true;
        }
        if (decl instanceof BabbleParser.FnParamContext param) {
            if (w.owner instanceof BabbleParser.FunctionLiteralContext ownerFn
                    && EffectModifiers.capturesCallback(ownerFn, param)) {
                return true;
            }
            for (BabbleParser.FunctionLiteralContext encFn : w.callingFrameChain) {
                List<BabbleParser.FnParamContext> encParams = encFn.fnParameters().fnParam();
                int encIdx = encParams.indexOf(decl);
                if (encIdx >= 0
                                && EffectModifiers.resolveForwardedParamIndices(encFn)
                                        .contains(encIdx)
                        || EffectModifiers.capturesCallback(encFn, param)) {
                    w.accum.nothrow = false;
                    w.accum.terminating = false;
                    return true;
                }
            }
        }
        return false;
    }

    private EffectSet withCapturedCallbackEffects(
            Type.Function fn, BabbleParser.ExpressionContext calleeExpr) {
        EffectSet effects = fn.effects();
        for (String name : fn.capturedCallings()) {
            Object resolved =
                    ec.checker.resolveNameForEffects(
                            name, ec.checker.occurrenceScopeOf(calleeExpr));
            if (resolved instanceof BabbleParser.FnParamContext param) {
                if (forwardsParameter(param)) {
                    w.accum.stmtHasSideEffect = true;
                    continue;
                }
                if (ec.checker.typeOfDeclarationForEffects(param) instanceof Type.Function cb) {
                    effects = effects.combineForwarded(cb.effects());
                    continue;
                }
            }
            effects = effects.combineForwarded(EffectSet.IO_DECLARED);
        }
        return effects;
    }

    private boolean forwardsParameter(BabbleParser.FnParamContext param) {
        Integer idx = w.config.paramIndex().get(param);
        if (idx != null && w.config.forwardedParams().contains(idx)) {
            return true;
        }
        if (w.owner instanceof BabbleParser.FunctionLiteralContext ownerFn
                && EffectModifiers.capturesCallback(ownerFn, param)) {
            return true;
        }
        for (BabbleParser.FunctionLiteralContext encFn : w.callingFrameChain) {
            int encIdx = encFn.fnParameters().fnParam().indexOf(param);
            if (encIdx >= 0 && EffectModifiers.resolveForwardedParamIndices(encFn).contains(encIdx)
                    || EffectModifiers.capturesCallback(encFn, param)) {
                w.accum.nothrow = false;
                w.accum.terminating = false;
                return true;
            }
        }
        return false;
    }

    private EffectChecker.CallableSummary resolveBabbleCallSummary(
            Type.Function fn,
            BabbleParser.ExpressionContext calleeExpr,
            BabbleParser.ExpressionContext receiverExpr,
            Reachability.Origin recvOrig,
            List<BabbleParser.CallParameterContext> args,
            BabbleParser.ExpressionContext[] argExprs,
            Reachability.Origin[] argOrigins) {
        if (isForwardedParamExpr(calleeExpr)) {
            w.accum.stmtHasSideEffect = true;
            MatchEffectAnalyzer.checkCaseForwardedCallback(w, calleeExpr);
            int n = fn.parameters().size();
            boolean[] mp = new boolean[n];
            boolean[] bp = new boolean[n];
            boolean[] up = new boolean[n];
            for (int i = 0; i < n; i++) {
                mp[i] = fn.parameters().get(i).mut();
                bp[i] = fn.parameters().get(i).borrow();
                up[i] = fn.parameters().get(i).unique();
            }
            EffectSet pureModForward =
                    EffectSet.ofInferred(
                            EnumSet.of(
                                    Effect.PURE,
                                    Effect.HERMETIC,
                                    Effect.DETERMINISTIC,
                                    Effect.NOTHROW),
                            false,
                            true,
                            fn.effects().uniqueResult(),
                            true);
            return new EffectChecker.CallableSummary(pureModForward, mp, bp, up);
        }

        EffectChecker.CallableSummary unforwarded =
                EffectModifiers.unforwardedEnclosingCallingSummary(ec, w, fn, calleeExpr);
        if (unforwarded != null) {
            return unforwarded;
        }

        int cbParamIdx = w.resolveParamCallbackIndex(calleeExpr);
        if (cbParamIdx >= 0) {
            w.accum.stmtHasSideEffect = true;
            w.symbolic.calledCallbacks.set(cbParamIdx);
            for (int i = 0; i < args.size(); i++) {
                int slotIdx = ec.checker.parameterIndexForArg(fn.parameters(), args, args.get(i));
                if (slotIdx >= 0) {
                    w.recordCallbackArgFlow(cbParamIdx, slotIdx, argOrigins[i]);
                }
            }
            int n = fn.parameters().size();
            boolean[] mp = new boolean[n];
            boolean[] bp = EffectChecker.allTrue(n);
            boolean[] up = new boolean[n];
            for (int i = 0; i < n; i++) {
                up[i] = fn.parameters().get(i).unique();
                if (up[i]) {
                    bp[i] = false;
                }
            }
            EffectSet pureResidual =
                    EffectSet.ofInferred(
                            EnumSet.of(
                                    Effect.PURE,
                                    Effect.HERMETIC,
                                    Effect.DETERMINISTIC,
                                    Effect.NOTHROW),
                            false,
                            true,
                            fn.effects().uniqueResult(),
                            true);
            return new EffectChecker.CallableSummary(pureResidual, mp, bp, up);
        }

        if (ec.checker.isBuiltinFunction(fn)) {
            int n = fn.parameters().size();
            boolean[] mp = new boolean[n];
            boolean[] bp = new boolean[n];
            boolean[] up = new boolean[n];
            for (int i = 0; i < n; i++) {
                mp[i] = fn.parameters().get(i).mut();
                bp[i] = fn.parameters().get(i).borrow();
                up[i] = fn.parameters().get(i).unique();
            }
            return new EffectChecker.CallableSummary(fn.effects(), mp, bp, up);
        }

        BabbleParser.FunctionLiteralContext targetLit =
                resolveConcreteBabbleTarget(fn, receiverExpr);
        if (targetLit != null && EffectModifiers.capturesCallbacks(targetLit)) {
            targetLit = null;
        } else if (targetLit != null) {
            EffectChecker.ParsedPrefix targetPrefix =
                    ec.modifiers.parseFunctionPrefix(targetLit, false);
            if (!targetPrefix.axiom()
                    && !targetPrefix.explicitVolatile()
                    && !targetPrefix.io()
                    && fn.forwardedEffectParams().isEmpty()) {
                SymbolicEffectSummary sym = ec.symbolicSummaries.get(targetLit);
                if (sym != null && sym.isParametric()) {
                    return instantiateSymbolicCall(
                            sym, fn.parameters(), recvOrig, args, argExprs, argOrigins);
                }
            }
            EffectChecker.CallableSummary base = ec.summaries.get(targetLit);
            if (base != null) {
                if (targetLit != w.owner
                        && (targetPrefix.io() || targetPrefix.explicitVolatile())) {
                    EffectChecker.CallableSummary vis = ec.visibleSummaries.get(targetLit);
                    return vis != null ? vis : ec.buildVisibleSummary(targetLit, base);
                }
                return ec.visibleSummaries.getOrDefault(targetLit, base);
            }
        } else if (!(receiverExpr != null
                && w.effectiveType(receiverExpr) instanceof Type.Instance inst
                && inst.node().isInterface())) {
            TypedModuleSummary.CallableEffectTemplate template =
                    ec.checker.remoteCallableTemplate(fn);
            if (template != null) {
                if (template.summary().isParametric()) {
                    return instantiateSymbolicCall(
                            template.summary(),
                            fn.parameters(),
                            recvOrig,
                            args,
                            argExprs,
                            argOrigins);
                }
                return template.base();
            }
        }

        int n = fn.parameters().size();
        boolean[] mp = new boolean[n];
        boolean[] bp = new boolean[n];
        boolean[] up = new boolean[n];
        boolean[] rp = new boolean[n];
        for (int i = 0; i < n; i++) {
            Type.Parameter p = fn.parameters().get(i);
            mp[i] = p.mut();
            bp[i] = p.borrow();
            up[i] = p.unique();
            rp[i] = !ec.javaResolver.isDeeplyImmutable(p.type());
        }
        EffectSet effects =
                fn.capturedCallings().isEmpty()
                        ? fn.effects()
                        : withCapturedCallbackEffects(fn, calleeExpr);
        return new EffectChecker.CallableSummary(
                effects,
                mp,
                bp,
                up,
                Set.of(),
                Set.of(),
                effects.mutThis(),
                EffectChecker.EMPTY_SUMMARY_BITS,
                false,
                false,
                false,
                EffectChecker.EMPTY_SUMMARY_BITS,
                rp,
                true,
                !effects.isNothrow());
    }

    private EffectChecker.CallableSummary instantiateSymbolicCall(
            SymbolicEffectSummary sym,
            List<Type.Parameter> calleeParams,
            Reachability.Origin recvOrig,
            List<BabbleParser.CallParameterContext> args,
            BabbleParser.ExpressionContext[] argExprs,
            Reachability.Origin[] argOrigins) {
        int n = calleeParams.size();
        Type.Function[] boundCallbacks = new Type.Function[n];
        EffectChecker.CallableSummary[] boundSummaries = new EffectChecker.CallableSummary[n];
        Reachability.Origin[] originByParam = new Reachability.Origin[n];
        for (int i = 0; i < args.size(); i++) {
            int pIdx = ec.checker.parameterIndexForArg(calleeParams, args, args.get(i));
            if (pIdx >= 0 && pIdx < n) {
                originByParam[pIdx] = argOrigins[i];
            }
        }
        EffectSet purePlaceholder =
                EffectSet.ofInferred(
                        EnumSet.of(
                                Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC, Effect.NOTHROW),
                        false,
                        true,
                        false,
                        true);
        for (int i = 0; i < args.size(); i++) {
            int pIdx = ec.checker.parameterIndexForArg(calleeParams, args, args.get(i));
            if (pIdx < 0 || pIdx >= n || !sym.calledCallbacks.get(pIdx)) {
                continue;
            }
            int ownerCbIdx = w.resolveParamCallbackIndex(argExprs[i]);
            if (ownerCbIdx >= 0) {
                w.symbolic.calledCallbacks.set(ownerCbIdx);
                if (pIdx < sym.paramFlow.length && sym.paramFlow[pIdx] != null) {
                    long[] masks = sym.paramFlow[pIdx];
                    for (int m = 0; m < masks.length; m++) {
                        long mask = masks[m];
                        for (int j = 0; j < n && j < 64; j++) {
                            if ((mask & (1L << j)) != 0 && originByParam[j] != null) {
                                w.recordCallbackArgFlow(ownerCbIdx, m, originByParam[j]);
                            }
                        }
                    }
                }
                if (recvOrig != null && pIdx < sym.thisFlow.length && sym.thisFlow[pIdx] != null) {
                    boolean[] tf = sym.thisFlow[pIdx];
                    for (int m = 0; m < tf.length; m++) {
                        if (tf[m]) {
                            w.recordCallbackArgFlow(ownerCbIdx, m, recvOrig);
                        }
                    }
                }
                if (pIdx < sym.extFlow.length && sym.extFlow[pIdx] != null) {
                    boolean[] ef = sym.extFlow[pIdx];
                    for (int m = 0; m < ef.length; m++) {
                        if (ef[m]) {
                            w.recordCallbackArgFlow(
                                    ownerCbIdx, m, Reachability.Origin.ofExternal(null, false));
                        }
                    }
                }
                Type argType = typing.typeOf(argExprs[i]);
                if (argType instanceof Type.Function argFn) {
                    boundCallbacks[pIdx] =
                            argFn.withEffects(
                                    purePlaceholder,
                                    EffectChecker.allBorrowParams(argFn.parameters()));
                }
                continue;
            }
            Type argType = typing.typeOf(argExprs[i]);
            if (argType instanceof Type.Function argFn) {
                BabbleParser.FunctionLiteralContext argLit = ec.checker.literalOf(argFn);
                if (argLit != null) {
                    EffectChecker.CallableSummary argSum = ec.summaries.get(argLit);
                    if (argSum != null) {
                        argFn = enrichFunctionType(argFn, argSum);
                        boundSummaries[pIdx] = argSum;
                    }
                }
                boundCallbacks[pIdx] = argFn;
            }
        }
        return sym.instantiate(boundCallbacks, boundSummaries);
    }

    private BabbleParser.FunctionLiteralContext resolveConcreteBabbleTarget(
            Type.Function fn, BabbleParser.ExpressionContext receiverExpr) {
        if (receiverExpr != null) {
            Type recvType = w.effectiveType(receiverExpr);
            if (recvType instanceof Type.Instance inst && inst.node().isInterface()) {
                return null;
            }
        }
        return ec.checker.literalOf(fn);
    }

    private boolean isLexicallyEnclosedInWalker(BabbleParser.FunctionLiteralContext lit) {
        ParserRuleContext cur = lit.getParent();
        while (cur != null) {
            if (cur == w.owner || w.frameChain.contains(cur)) {
                return true;
            }
            if (cur instanceof BabbleParser.ClassExpressionContext
                    || cur instanceof BabbleParser.ObjectExpressionContext
                    || cur instanceof BabbleParser.InterfaceExpressionContext) {
                return false;
            }
            cur = cur.getParent();
        }
        return false;
    }

    private static Type.Function enrichFunctionType(
            Type.Function argFn, EffectChecker.CallableSummary argSum) {
        List<Type.Parameter> updatedParams = new ArrayList<>(argFn.parameters().size());
        for (int k = 0; k < argFn.parameters().size(); k++) {
            Type.Parameter p = argFn.parameters().get(k);
            CallContract.SlotMode pm =
                    k < argSum.paramModes().length
                            ? argSum.paramModes()[k]
                            : CallContract.SlotMode.SHARED_READ;
            updatedParams.add(p.withModifiers(pm.mut(), pm.borrow()));
        }
        return argFn.withEffects(argSum.effects(), updatedParams);
    }
}
