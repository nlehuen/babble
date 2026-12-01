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
 * CallTransfer#apply} ({@code BIP052-D1}, {@code BIP052-D15}, {@code BIP052-I2}).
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
                    ec,
                    w,
                    call,
                    receiverExpr,
                    recvOrig,
                    rangeElemType,
                    rangeMethodName,
                    argExprs,
                    resType);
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
        Set<Integer> forwarded =
                selfRaw instanceof Type.Function tf ? tf.forwardedEffectParams() : Set.of();
        CallContract contract =
                buildBabbleContract(selfSum, hasRecv, resType, forwarded, null, null);
        List<CallTransfer.CallArg> callArgs =
                buildBabbleArgs(call, fParams, forwarded, null, args, argExprs, argOrigins, null);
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
                        buildOmittedCallbackDefaults(fParams, forwarded, callArgs));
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
        List<Type.Function> fns = new ArrayList<>();
        for (Type member : Type.membersOf(calleeType)) {
            if (member instanceof Type.Function fn) {
                fns.add(fn);
            }
        }
        if (fns.isEmpty()) {
            return Reachability.Origin.IMMUTABLE;
        }
        if (fns.size() == 1) {
            return evalBabbleCallableMember(
                    call,
                    calleeExpr,
                    calleeOrig,
                    fns.get(0),
                    null,
                    receiverExpr,
                    recvOrig,
                    args,
                    argExprs,
                    argOrigins,
                    resType);
        }
        Reachability.Origin joinedOut =
                tryEvalJoinedBabbleUnion(
                        call,
                        calleeExpr,
                        calleeOrig,
                        fns,
                        receiverExpr,
                        recvOrig,
                        args,
                        argExprs,
                        argOrigins,
                        resType);
        if (joinedOut != null) {
            return joinedOut;
        }
        Map<Object, Reachability.Origin> baseEnv = w.flow.snapshot();
        Map<Object, Reachability.Origin> mergedEnv = null;
        Reachability.Origin combinedOut = Reachability.Origin.IMMUTABLE;
        for (Type.Function fn : fns) {
            w.flow.restore(baseEnv);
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

    private Reachability.Origin tryEvalJoinedBabbleUnion(
            ParserRuleContext call,
            BabbleParser.ExpressionContext calleeExpr,
            Reachability.Origin calleeOrig,
            List<Type.Function> fns,
            BabbleParser.ExpressionContext receiverExpr,
            Reachability.Origin recvOrig,
            List<BabbleParser.CallParameterContext> args,
            BabbleParser.ExpressionContext[] argExprs,
            Reachability.Origin[] argOrigins,
            Type resType) {
        boolean isSuperSel =
                calleeExpr instanceof BabbleParser.SelectorContext s
                        && s.expression() instanceof BabbleParser.SuperExpressionContext;
        boolean isFieldFunctionCall =
                receiverExpr != null
                        && calleeExpr instanceof BabbleParser.SelectorContext sel
                        && isFunctionFieldAccess(
                                w.effectiveType(receiverExpr), ScopeAnalysis.selectorName(sel));
        boolean isMethodCall =
                (receiverExpr != null && !isFieldFunctionCall)
                        || calleeExpr instanceof BabbleParser.SuperExpressionContext
                        || isSuperSel;
        if (isFieldFunctionCall) {
            w.recordTargetRead(recvOrig, w.effectiveType(receiverExpr));
        }
        CallContract joinedContract = null;
        List<CallTransfer.CallArg> joinedArgs = null;
        Map<Integer, List<CallTransfer.CallbackCandidate>> joinedOmitted = new HashMap<>();
        boolean lexicallyEnclosed = true;
        for (Type.Function fn : fns) {
            ResolvedBabbleTarget target =
                    resolveBabbleCallTarget(fn, calleeExpr, receiverExpr, args, argOrigins);
            if (target.invokedCbParamIdx() >= 0) {
                return null;
            }
            SymbolicEffectSummary symbolic = target.symbolic();
            BabbleParser.FunctionLiteralContext lit = ec.checker.literalOf(fn);
            boolean parametricSymbolic =
                    symbolic != null
                            && symbolic.isParametric()
                            && fn.forwardedEffectParams().isEmpty();
            CallContract contract =
                    buildBabbleContract(
                            target.summary(),
                            isMethodCall,
                            resType,
                            fn.forwardedEffectParams(),
                            symbolic,
                            lit);
            List<CallTransfer.CallArg> memberArgs =
                    buildBabbleArgs(
                            call,
                            fn.parameters(),
                            fn.forwardedEffectParams(),
                            parametricSymbolic ? symbolic : null,
                            args,
                            argExprs,
                            argOrigins,
                            null);
            if (joinedArgs == null) {
                joinedArgs = new ArrayList<>(memberArgs);
            } else {
                if (joinedArgs.size() != memberArgs.size()) {
                    return null;
                }
                for (int i = 0; i < joinedArgs.size(); i++) {
                    CallTransfer.CallArg a = joinedArgs.get(i);
                    CallTransfer.CallArg b = memberArgs.get(i);
                    if (a.formalIndex() != b.formalIndex()) {
                        return null;
                    }
                    if (!b.callbackCandidates().isEmpty()
                            || b.forwardedCallbackParam() != a.forwardedCallbackParam()
                            || b.copiedSpread() != a.copiedSpread()
                            || b.mutableCopiedSpread() != a.mutableCopiedSpread()) {
                        List<CallTransfer.CallbackCandidate> mergedCands =
                                new ArrayList<>(a.callbackCandidates());
                        mergedCands.addAll(b.callbackCandidates());
                        joinedArgs.set(
                                i,
                                new CallTransfer.CallArg(
                                        a.formalIndex(),
                                        a.paramName(),
                                        a.label(),
                                        a.siteKey(),
                                        a.type(),
                                        a.rawOrigin(),
                                        a.effectiveOrigin().join(b.effectiveOrigin()),
                                        a.copiedSpread() && b.copiedSpread(),
                                        a.mutableCopiedSpread() || b.mutableCopiedSpread(),
                                        a.directThis(),
                                        a.paramPreservesFrozen() && b.paramPreservesFrozen(),
                                        a.forwardedCallbackParam() || b.forwardedCallbackParam(),
                                        a.ownerSymbolicCallbackIdx() >= 0
                                                ? a.ownerSymbolicCallbackIdx()
                                                : b.ownerSymbolicCallbackIdx(),
                                        List.copyOf(mergedCands)));
                    }
                }
            }
            Map<Integer, List<CallTransfer.CallbackCandidate>> memberOmitted =
                    parametricSymbolic
                            ? buildOmittedSymbolicDefaults(symbolic, memberArgs)
                            : buildOmittedCallbackDefaults(fn, memberArgs);
            for (Map.Entry<Integer, List<CallTransfer.CallbackCandidate>> e :
                    memberOmitted.entrySet()) {
                joinedOmitted
                        .computeIfAbsent(e.getKey(), k -> new ArrayList<>())
                        .addAll(e.getValue());
            }
            joinedContract = joinedContract == null ? contract : joinedContract.join(contract);
            lexicallyEnclosed &= (!isMethodCall && lit != null && isLexicallyEnclosedInWalker(lit));
        }
        Reachability.Origin effectiveRecvOrig =
                isSuperSel ? Reachability.Origin.ofThis(Reachability.THIS_KEY, false) : recvOrig;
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
                        joinedArgs,
                        joinedOmitted);
        return CallTransfer.apply(joinedContract, input, w.state, w);
    }

    private record ResolvedBabbleTarget(
            EffectChecker.CallableSummary summary,
            SymbolicEffectSummary symbolic,
            int invokedCbParamIdx) {}

    private boolean isFunctionFieldAccess(Type recvType, String memberName) {
        if (recvType == null || memberName == null) {
            return false;
        }
        boolean foundField = false;
        for (Type m : Type.membersOf(TypeAlgebra.unwrapFrozen(Type.withoutNull(recvType)))) {
            if (m instanceof Type.Instance inst) {
                TypeNode.Member mem = ec.checker.findMemberOnNode(inst.node(), memberName);
                if (mem != null) {
                    if (mem.isMethod() || (inst.node().isInterface() && !mem.isMutable())) {
                        return false;
                    }
                    foundField = true;
                }
            }
        }
        return foundField;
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
        ResolvedBabbleTarget target =
                resolveBabbleCallTarget(fn, calleeExpr, receiverExpr, args, argOrigins);
        EffectChecker.CallableSummary summary = target.summary();
        SymbolicEffectSummary symbolic = target.symbolic();
        boolean isSuperSel =
                calleeExpr instanceof BabbleParser.SelectorContext s
                        && s.expression() instanceof BabbleParser.SuperExpressionContext;
        boolean isFieldFunctionCall =
                receiverExpr != null
                        && calleeExpr instanceof BabbleParser.SelectorContext sel
                        && isFunctionFieldAccess(
                                w.effectiveType(receiverExpr), ScopeAnalysis.selectorName(sel));
        boolean isMethodCall =
                (receiverExpr != null && !isFieldFunctionCall)
                        || calleeExpr instanceof BabbleParser.SuperExpressionContext
                        || isSuperSel;
        if (isFieldFunctionCall) {
            w.recordTargetRead(recvOrig, w.effectiveType(receiverExpr));
        }
        Reachability.Origin effectiveRecvOrig =
                isSuperSel ? Reachability.Origin.ofThis(Reachability.THIS_KEY, false) : recvOrig;
        BabbleParser.FunctionLiteralContext lit = ec.checker.literalOf(fn);
        boolean parametricSymbolic =
                symbolic != null && symbolic.isParametric() && fn.forwardedEffectParams().isEmpty();
        CallContract contract =
                buildBabbleContract(
                        summary, isMethodCall, resType, fn.forwardedEffectParams(), symbolic, lit);
        List<CallTransfer.CallArg> callArgs =
                buildBabbleArgs(
                        call,
                        fn.parameters(),
                        fn.forwardedEffectParams(),
                        parametricSymbolic ? symbolic : null,
                        args,
                        argExprs,
                        argOrigins,
                        explicitAdapts);
        Map<Integer, List<CallTransfer.CallbackCandidate>> omittedDefaults =
                parametricSymbolic
                        ? buildOmittedSymbolicDefaults(symbolic, callArgs)
                        : buildOmittedCallbackDefaults(fn, callArgs);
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
        Reachability.Origin out = CallTransfer.apply(contract, input, w.state, w);
        if (target.invokedCbParamIdx() >= 0) {
            return w.symbolic.freshCallbackReturnOrigin(
                    target.invokedCbParamIdx(),
                    fn.effects().uniqueResult(),
                    ec.javaResolver.isDeeplyImmutable(resType));
        }
        return out;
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
                        buildBabbleArgs(
                                cc, cParams, forwarded, null, args, argExprs, argOrigins, null);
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
                    buildBabbleArgs(
                            call, cParams, forwarded, null, args, argExprs, argOrigins, null);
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
            SymbolicEffectSummary symbolic,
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
        List<CallContract.CallbackClause> cbs;
        if (!forwardedEffectParams.isEmpty()) {
            cbs = buildForwardedCallbackClauses(forwardedEffectParams, symbolic);
        } else if (symbolic != null && symbolic.isParametric()) {
            cbs = buildSymbolicCallbackClauses(symbolic);
        } else {
            cbs = List.of();
        }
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
                buildForwardedCallbackClauses(forwarded, null),
                recipe,
                false);
    }

    private List<CallContract.CallbackClause> buildForwardedCallbackClauses(
            Set<Integer> forwarded, SymbolicEffectSummary concreteSym) {
        if (forwarded.isEmpty()) {
            return List.of();
        }
        List<CallContract.CallbackClause> cbs = new ArrayList<>(forwarded.size());
        for (int pIdx : forwarded) {
            CallContract.CallbackReturnSink sink =
                    concreteSym != null
                            ? concreteSym.returnSinkFor(pIdx)
                            : CallContract.CallbackReturnSink.ESCAPED;
            cbs.add(
                    new CallContract.CallbackClause(
                            pIdx,
                            CallContract.CallbackInvocation.SYNCHRONOUS,
                            true,
                            null,
                            sink,
                            null));
        }
        return List.copyOf(cbs);
    }

    private List<CallContract.CallbackClause> buildSymbolicCallbackClauses(
            SymbolicEffectSummary sym) {
        List<CallContract.CallbackClause> cbs = new ArrayList<>();
        for (int cbIdx = sym.calledCallbacks.nextSetBit(0);
                cbIdx >= 0;
                cbIdx = sym.calledCallbacks.nextSetBit(cbIdx + 1)) {
            long[] pm =
                    (cbIdx < sym.paramFlow.length && sym.paramFlow[cbIdx] != null)
                            ? sym.paramFlow[cbIdx]
                            : new long[0];
            boolean[] tf =
                    (cbIdx < sym.thisFlow.length && sym.thisFlow[cbIdx] != null)
                            ? sym.thisFlow[cbIdx]
                            : new boolean[0];
            boolean[] ef =
                    (cbIdx < sym.extFlow.length && sym.extFlow[cbIdx] != null)
                            ? sym.extFlow[cbIdx]
                            : new boolean[0];
            CallContract.CallbackArgFlow flow =
                    new CallContract.CallbackArgFlow(pm, tf, ef, new boolean[0]);
            cbs.add(
                    new CallContract.CallbackClause(
                            cbIdx,
                            CallContract.CallbackInvocation.SYNCHRONOUS,
                            false,
                            flow,
                            sym.returnSinkFor(cbIdx),
                            null));
        }
        return List.copyOf(cbs);
    }

    private List<CallTransfer.CallArg> buildBabbleArgs(
            ParserRuleContext call,
            List<Type.Parameter> calleeParams,
            Set<Integer> forwardedEffectParams,
            SymbolicEffectSummary parametricSym,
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
                    Type unwrappedArg = TypeAlgebra.unwrapFrozen(Type.withoutNull(argType));
                    if (!(unwrappedArg instanceof Type.Array)) {
                        // Spreading a non-array Iterable eagerly iterates it via
                        // iterator()/hasNext()/next() (which may throw CME or perform io/volatile).
                        TypeChecker.ForIterableInfo iterInfo =
                                ec.checker.resolveForIterableInfoForEffects(argType);
                        if (iterInfo != null) {
                            OperatorAndLoopEffectAnalyzer.applyForIterableEffects(
                                    w,
                                    argType,
                                    iterInfo,
                                    argOrigins[i],
                                    argExprs[i],
                                    new boolean[3]);
                        } else {
                            w.accum.nothrow = false;
                        }
                    }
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
            boolean isSymbolicCbSlot =
                    parametricSym != null && pIdx >= 0 && parametricSym.calledCallbacks.get(pIdx);
            boolean forwardedParam =
                    (isForwardedSlot || isSymbolicCbSlot) && isForwardedParamExpr(argExprs[i]);
            int ownerSymIdx =
                    isSymbolicCbSlot && !forwardedParam
                            ? w.resolveParamCallbackIndex(argExprs[i])
                            : -1;
            List<CallTransfer.CallbackCandidate> candidates = List.of();
            if ((isForwardedSlot || isSymbolicCbSlot) && !forwardedParam && ownerSymIdx < 0) {
                candidates = buildBabbleCallbackCandidates(argType, effectiveOrig);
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
                            ownerSymIdx,
                            candidates));
        }
        return out;
    }

    private List<CallTransfer.CallbackCandidate> buildBabbleCallbackCandidates(
            Type argType, Reachability.Origin argOrig) {
        List<CallTransfer.CallbackCandidate> out = new ArrayList<>();
        for (Type m : Type.membersOf(argType)) {
            if (m instanceof Type.Function f) {
                out.add(candidateForFunction(f, argOrig));
            } else if (m instanceof Type.Overloaded ov) {
                for (Type.Function f : ov.alternatives()) {
                    out.add(candidateForFunction(f, argOrig));
                }
            } else if (m instanceof Type.JavaMethod jm) {
                EffectChecker.JavaCallProfile prof =
                        ec.javaResolver.resolveJavaMethodProfile(jm.owner(), jm.name());
                out.add(
                        new CallTransfer.CallbackCandidate(
                                false,
                                prof.effects(),
                                !prof.effects().isNothrow(),
                                prof.receiverMode(),
                                prof.paramModes(),
                                Set.of(),
                                Set.of(),
                                false,
                                jm.name(),
                                false,
                                argOrig != null
                                        ? argOrig.flattenElements()
                                        : Reachability.Origin.IMMUTABLE,
                                false,
                                EffectChecker.EMPTY_SUMMARY_BITS));
            } else if (m instanceof Type.ClassValue cv && !cv.node().isInterface()) {
                int ctorCount = Math.max(1, cv.node().constructors.size());
                boolean added = false;
                for (int ci = 0; ci < ctorCount; ci++) {
                    EffectChecker.CallableSummary cs = ec.constructorSummary(cv.node(), ci);
                    if (cs == null) {
                        continue;
                    }
                    added = true;
                    out.add(
                            new CallTransfer.CallbackCandidate(
                                    false,
                                    cs.effects(),
                                    cs.throwsJavaError(),
                                    CallContract.SlotMode.CONST_BORROW,
                                    cs.paramModes(),
                                    cs.frameReadOwners(),
                                    cs.frameWriteOwners(),
                                    false,
                                    null,
                                    false,
                                    argOrig != null
                                            ? argOrig.flattenElements()
                                            : Reachability.Origin.IMMUTABLE,
                                    false,
                                    cs.ctorStoredParams()));
                }
                if (!added) {
                    out.add(CallTransfer.CallbackCandidate.UNKNOWN);
                }
            } else if (m != Type.ERROR && m != Type.NULL) {
                out.add(CallTransfer.CallbackCandidate.UNKNOWN);
            }
        }
        return out;
    }

    private CallTransfer.CallbackCandidate candidateForFunction(
            Type.Function fn, Reachability.Origin argOrig) {
        BabbleParser.FunctionLiteralContext lit = ec.checker.literalOf(fn);
        boolean immRet = ec.javaResolver.isDeeplyImmutable(fn.result());
        if (lit != null && ec.summaries.containsKey(lit)) {
            EffectChecker.CallableSummary sum = ec.summaries.get(lit);
            Reachability.Origin retOrig =
                    immRet
                            ? Reachability.Origin.IMMUTABLE
                            : JavaCallLowering.computeCandidateReturnOrigin(
                                    ec, w, lit, sum, argOrig);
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
                    retOrig,
                    sum.returnKnown(),
                    sum.returnParams());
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
                immRet || argOrig == null
                        ? Reachability.Origin.IMMUTABLE
                        : argOrig.flattenElements(),
                immRet,
                EffectChecker.EMPTY_SUMMARY_BITS);
    }

    private Map<Integer, List<CallTransfer.CallbackCandidate>> buildOmittedSymbolicDefaults(
            SymbolicEffectSummary sym, List<CallTransfer.CallArg> callArgs) {
        Set<Integer> supplied = new HashSet<>();
        for (CallTransfer.CallArg a : callArgs) {
            if (a.formalIndex() >= 0) {
                supplied.add(a.formalIndex());
            }
        }
        Map<Integer, List<CallTransfer.CallbackCandidate>> out = new HashMap<>();
        for (int cbIdx = sym.calledCallbacks.nextSetBit(0);
                cbIdx >= 0;
                cbIdx = sym.calledCallbacks.nextSetBit(cbIdx + 1)) {
            if (supplied.contains(cbIdx)) {
                continue;
            }
            EffectSet defEff =
                    cbIdx < sym.defaultCallbackEffects.length
                                    && sym.defaultCallbackEffects[cbIdx] != null
                            ? sym.defaultCallbackEffects[cbIdx]
                            : EffectSet.EMPTY;
            out.put(
                    cbIdx,
                    List.of(
                            new CallTransfer.CallbackCandidate(
                                    false,
                                    defEff,
                                    !defEff.isNothrow(),
                                    CallContract.SlotMode.CONST_BORROW,
                                    new CallContract.SlotMode[0],
                                    Set.of(),
                                    Set.of(),
                                    false,
                                    null,
                                    false,
                                    Reachability.Origin.IMMUTABLE)));
        }
        return out;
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

    private int resolveDirectForwardedParamIndex(BabbleParser.ExpressionContext expr) {
        BabbleParser.ExpressionContext unwrapped = EffectBodyWalker.unwrapParens(expr);
        if (!(unwrapped instanceof BabbleParser.SelectorContext s) || s.expression() != null) {
            return -1;
        }
        Object resolved =
                ec.checker.resolveNameForEffects(s.ID().getText(), ec.checker.occurrenceScopeOf(s));
        if (!(resolved instanceof ParserRuleContext decl)) {
            return -1;
        }
        Integer idx = w.config.paramIndex().get(decl);
        return (idx != null && w.config.forwardedParams().contains(idx)) ? idx : -1;
    }

    private ResolvedBabbleTarget resolveBabbleCallTarget(
            Type.Function fn,
            BabbleParser.ExpressionContext calleeExpr,
            BabbleParser.ExpressionContext receiverExpr,
            List<BabbleParser.CallParameterContext> args,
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
            return new ResolvedBabbleTarget(
                    new EffectChecker.CallableSummary(pureModForward, mp, bp, up),
                    null,
                    resolveDirectForwardedParamIndex(calleeExpr));
        }

        EffectChecker.CallableSummary unforwarded =
                EffectModifiers.unforwardedEnclosingCallingSummary(ec, w, fn, calleeExpr);
        if (unforwarded != null) {
            return new ResolvedBabbleTarget(unforwarded, null, -1);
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
            return new ResolvedBabbleTarget(
                    new EffectChecker.CallableSummary(pureResidual, mp, bp, up), null, cbParamIdx);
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
            return new ResolvedBabbleTarget(
                    new EffectChecker.CallableSummary(fn.effects(), mp, bp, up), null, -1);
        }

        BabbleParser.FunctionLiteralContext targetLit =
                resolveConcreteBabbleTarget(fn, receiverExpr);
        if (targetLit != null && EffectModifiers.capturesCallbacks(targetLit)) {
            targetLit = null;
        } else if (targetLit != null) {
            EffectChecker.ParsedPrefix targetPrefix =
                    ec.modifiers.parseFunctionPrefix(targetLit, false);
            SymbolicEffectSummary sym = ec.symbolicSummaries.get(targetLit);
            if (!targetPrefix.axiom()
                    && !targetPrefix.explicitVolatile()
                    && !targetPrefix.io()
                    && fn.forwardedEffectParams().isEmpty()
                    && sym != null
                    && sym.isParametric()) {
                return new ResolvedBabbleTarget(residualSummaryOf(sym), sym, -1);
            }
            EffectChecker.CallableSummary base = ec.summaries.get(targetLit);
            if (base != null) {
                EffectChecker.CallableSummary resolved;
                if (targetLit != w.owner
                        && (targetPrefix.io() || targetPrefix.explicitVolatile())) {
                    EffectChecker.CallableSummary vis = ec.visibleSummaries.get(targetLit);
                    resolved = vis != null ? vis : ec.buildVisibleSummary(targetLit, base);
                } else {
                    resolved = ec.visibleSummaries.getOrDefault(targetLit, base);
                }
                return new ResolvedBabbleTarget(resolved, sym, -1);
            }
        } else if (!(receiverExpr != null
                && w.effectiveType(receiverExpr) instanceof Type.Instance inst
                && inst.node().isInterface())) {
            TypedModuleSummary.CallableEffectTemplate template =
                    ec.checker.remoteCallableTemplate(fn);
            if (template != null) {
                SymbolicEffectSummary sym = template.summary();
                if (sym.isParametric() && fn.forwardedEffectParams().isEmpty()) {
                    return new ResolvedBabbleTarget(residualSummaryOf(sym), sym, -1);
                }
                return new ResolvedBabbleTarget(template.base(), sym, -1);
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
        EffectChecker.CallableSummary sigSum =
                new EffectChecker.CallableSummary(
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
        return new ResolvedBabbleTarget(sigSum, null, -1);
    }

    private static EffectChecker.CallableSummary residualSummaryOf(SymbolicEffectSummary sym) {
        return new EffectChecker.CallableSummary(
                sym.residualEffects,
                sym.residualMutParams,
                sym.residualBorrowParams,
                sym.base.uniqueParams(),
                sym.base.frameReadOwners(),
                sym.base.frameWriteOwners(),
                sym.base.deepMutThis(),
                sym.base.returnParams(),
                sym.base.returnThis(),
                sym.base.returnExternal(),
                sym.base.returnKnown(),
                sym.base.ctorStoredParams(),
                sym.residualReadParams,
                sym.residualReadsThis,
                sym.base.throwsJavaError());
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
}
