package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedOverloadResolution;
import org.babblelang.analysis.typed.TypedTypeDecl;

/**
 * ANTLR-free resolver that lowers Babble call targets (functions, methods, overloads, split
 * overloads, {@code recurse}, builtins, and {@code init}/{@code this(...)} constructors) into
 * {@link CallContract} + {@link CallTransfer.CallSiteInput} bundles and executes {@link
 * CallTransfer#apply} ({@code BIP052-D1}, {@code BIP052-D15}, {@code BIP052-I2}, {@code
 * BIP053-I1}).
 */
final class CallTargetResolver {
    private final EffectChecker ec;
    private final CoreEffectAnalyzer w;
    private final BabbleCallContracts contracts;

    CallTargetResolver(EffectChecker ec, CoreEffectAnalyzer w) {
        this.ec = ec;
        this.w = w;
        this.contracts = new BabbleCallContracts(ec, w);
    }

    Reachability.Origin evalCall(TypedExpr call) {
        return switch (call) {
            case TypedExpr.CollectionNew cn ->
                    CollectionEffectAnalyzer.evalCoreCollectionCall(
                            ec, w, cn.spec().kind, cn, cn.args());
            case TypedExpr.ArrayNew an ->
                    an.isArrayOfFactory()
                            ? CollectionEffectAnalyzer.evalArrayOfCall(ec, w, an, an.args())
                            : CollectionEffectAnalyzer.evalCoreCollectionCall(
                                    ec, w, "array", an, an.args());
            case TypedExpr.CallCollection cc -> evalCallCollection(cc);
            case TypedExpr.CallJava cj -> evalCallJava(cj);
            case TypedExpr.CallSuper cs -> evalCallSuper(cs);
            case TypedExpr.CallMethod cm -> evalCallMethod(cm);
            case TypedExpr.NewBabble nb -> evalNewBabble(nb);
            case TypedExpr.CallBabble cb -> evalCallBabble(cb);
            case TypedExpr.InvokeValue iv -> evalInvokeValue(iv);
            default -> Reachability.Origin.IMMUTABLE;
        };
    }

    private Reachability.Origin evalCallCollection(TypedExpr.CallCollection cc) {
        Reachability.Origin recvOrig = Reachability.Origin.IMMUTABLE;
        if (cc.receiver() != null) {
            Type recvType = w.effectiveType(cc.receiver());
            if (!(recvType instanceof Type.JavaPackage || recvType instanceof Type.Module)) {
                boolean preserveSizeDet =
                        "size".equals(cc.methodName())
                                && CollectionEffectAnalyzer.isNonReassignedBareBinding(
                                        w, cc.receiver());
                boolean detBefore = w.accum.deterministic;
                recvOrig = w.eval(cc.receiver());
                if (preserveSizeDet) {
                    w.accum.deterministic = detBefore;
                }
            }
        }
        EvalArgs ev = evalArgs(cc.args());
        Type recvType = cc.receiver() != null ? w.effectiveType(cc.receiver()) : null;
        Type unwrappedRecv = recvType != null ? TypeAlgebra.unwrapFrozen(recvType) : null;
        if (unwrappedRecv instanceof Type.Array arr
                && CollectionEffectAnalyzer.isArrayProtocolMethod(cc.methodName())) {
            return CollectionEffectAnalyzer.evalArrayMethodCall(
                    ec,
                    w,
                    cc,
                    cc.receiver(),
                    recvOrig,
                    recvType,
                    arr,
                    cc.methodName(),
                    cc.args(),
                    ev.exprs,
                    ev.origins,
                    cc.type());
        }
        if (unwrappedRecv != null && Type.rangeElement(unwrappedRecv) != null) {
            return CollectionEffectAnalyzer.evalRangeMethodCall(
                    ec,
                    w,
                    cc,
                    cc.receiver(),
                    recvOrig,
                    Type.rangeElement(unwrappedRecv),
                    cc.methodName(),
                    ev.exprs,
                    cc.type());
        }
        return Reachability.Origin.IMMUTABLE;
    }

    private Reachability.Origin evalCallJava(TypedExpr.CallJava cj) {
        Reachability.Origin recvOrig = Reachability.Origin.IMMUTABLE;
        Reachability.Origin calleeOrig = Reachability.Origin.IMMUTABLE;
        TypedExpr receiverExpr = null;
        if (cj.hasReceiverSelector() && cj.receiver() != null) {
            receiverExpr = cj.receiver();
            Type recvType = w.effectiveType(receiverExpr);
            if (!(recvType instanceof Type.JavaPackage || recvType instanceof Type.Module)) {
                recvOrig = w.eval(receiverExpr);
            }
        } else if (cj.receiver() != null) {
            TypedExpr unwrapped = unwrapParensAndTypeApply(cj.receiver());
            TypedExpr splitRecv = selectorReceiver(unwrapped);
            if (splitRecv != null && JavaCallLowering.hasResolvedMethod(cj)) {
                receiverExpr = splitRecv;
                Type recvType = w.effectiveType(receiverExpr);
                if (!(recvType instanceof Type.JavaPackage || recvType instanceof Type.Module)) {
                    recvOrig = w.eval(receiverExpr);
                }
            } else {
                calleeOrig = w.eval(cj.receiver());
            }
        }
        EvalArgs ev = evalArgs(cj.args());
        Reachability.Origin out =
                JavaCallLowering.tryEvalJavaCall(
                        ec,
                        w,
                        this,
                        cj,
                        cj.calleeText() != null ? cj.calleeText() : "",
                        cj.calleeType(),
                        receiverExpr,
                        recvOrig,
                        calleeOrig,
                        ev.exprs,
                        ev.labels,
                        ev.origins,
                        cj.type());
        return out != null ? out : Reachability.Origin.IMMUTABLE;
    }

    private Reachability.Origin evalCallSuper(TypedExpr.CallSuper cs) {
        EvalArgs ev = evalArgs(cs.args());
        Type calleeType = cs.calleeType();
        String calleeLabel =
                cs.calleeText() != null ? cs.calleeText() : ("super." + cs.methodName());
        Reachability.Origin recvOrig = Reachability.Origin.ofThis(Reachability.THIS_KEY, false);
        Reachability.Origin javaOut =
                JavaCallLowering.tryEvalJavaCall(
                        ec,
                        w,
                        this,
                        cs,
                        calleeLabel,
                        calleeType,
                        cs.superRef(),
                        recvOrig,
                        Reachability.Origin.IMMUTABLE,
                        ev.exprs,
                        ev.labels,
                        ev.origins,
                        cs.type());
        if (javaOut != null) {
            return javaOut;
        }
        if (calleeType instanceof Type.Overloaded) {
            TypedOverloadResolution resolved =
                    w.tree.typingFacts().resolvedOverloadCall(cs.nodeId());
            if (resolved != null) {
                return evalBabbleOverload(
                        cs,
                        null,
                        calleeLabel,
                        Reachability.Origin.IMMUTABLE,
                        resolved,
                        cs.superRef(),
                        recvOrig,
                        true,
                        false,
                        cs.args(),
                        ev.exprs,
                        ev.labels,
                        ev.origins,
                        cs.type());
            }
        }
        if (calleeType instanceof Type.Function || calleeType instanceof Type.Union) {
            return evalBabbleCallableType(
                    cs,
                    null,
                    calleeLabel,
                    Reachability.Origin.IMMUTABLE,
                    calleeType,
                    cs.superRef(),
                    recvOrig,
                    true,
                    false,
                    cs.args(),
                    ev.exprs,
                    ev.labels,
                    ev.origins,
                    cs.type());
        }
        return Reachability.Origin.IMMUTABLE;
    }

    private Reachability.Origin evalCallMethod(TypedExpr.CallMethod cm) {
        TypedExpr receiverExpr = cm.receiver();
        Reachability.Origin recvOrig = Reachability.Origin.IMMUTABLE;
        Type recvType = receiverExpr != null ? w.effectiveType(receiverExpr) : null;
        if (receiverExpr != null
                && !(recvType instanceof Type.JavaPackage || recvType instanceof Type.Module)) {
            recvOrig = w.eval(receiverExpr);
        }
        EvalArgs ev = evalArgs(cm.args());
        Type calleeType = cm.calleeType();
        String calleeLabel = cm.calleeText() != null ? cm.calleeText() : cm.methodName();
        boolean isFieldFn =
                receiverExpr != null && isFunctionFieldAccess(recvType, cm.methodName());
        if (calleeType instanceof Type.Overloaded) {
            TypedOverloadResolution resolved =
                    w.tree.typingFacts().resolvedOverloadCall(cm.nodeId());
            if (resolved != null) {
                return evalBabbleOverload(
                        cm,
                        null,
                        calleeLabel,
                        Reachability.Origin.IMMUTABLE,
                        resolved,
                        receiverExpr,
                        recvOrig,
                        false,
                        isFieldFn,
                        cm.args(),
                        ev.exprs,
                        ev.labels,
                        ev.origins,
                        cm.type());
            }
        }
        if (calleeType instanceof Type.Function || calleeType instanceof Type.Union) {
            return evalBabbleCallableType(
                    cm,
                    null,
                    calleeLabel,
                    Reachability.Origin.IMMUTABLE,
                    calleeType,
                    receiverExpr,
                    recvOrig,
                    false,
                    isFieldFn,
                    cm.args(),
                    ev.exprs,
                    ev.labels,
                    ev.origins,
                    cm.type());
        }
        return Reachability.Origin.IMMUTABLE;
    }

    private Reachability.Origin evalNewBabble(TypedExpr.NewBabble nb) {
        if (nb.classExpr() != null) {
            TypedExpr unwrapped = unwrapParensAndTypeApply(nb.classExpr());
            TypedExpr splitRecv = selectorReceiver(unwrapped);
            if (splitRecv != null) {
                Type rt = w.effectiveType(splitRecv);
                if (!(rt instanceof Type.JavaPackage || rt instanceof Type.Module)) {
                    w.eval(splitRecv);
                }
            } else {
                w.eval(nb.classExpr());
            }
        }
        EvalArgs ev = evalArgs(nb.args());
        if (nb.typeNode() != null && !nb.typeNode().isInterface()) {
            return evalClassConstructorCall(
                    nb.typeNode(),
                    nb.ctorIndex(),
                    nb,
                    nb.calleeText() != null ? nb.calleeText() : nb.typeNode().name,
                    nb.args(),
                    ev.exprs,
                    ev.labels,
                    ev.origins,
                    nb.type());
        }
        return Reachability.Origin.IMMUTABLE;
    }

    private Reachability.Origin evalCallBabble(TypedExpr.CallBabble cb) {
        if (cb.isDelegatingThis()) {
            w.eval(cb.calleeExpr());
            EvalArgs ev = evalArgs(cb.args());
            return evalDelegatingThisCall(
                    cb,
                    cb.delegatedCtorIndex(),
                    cb.calleeText() != null ? cb.calleeText() : "this",
                    cb.args(),
                    ev.exprs,
                    ev.labels,
                    ev.origins);
        }
        return evalGenericCall(
                cb,
                cb.calleeExpr(),
                cb.calleeText() != null ? cb.calleeText() : w.tree.exprLabel(cb.calleeExpr()),
                cb.args(),
                cb.type());
    }

    private Reachability.Origin evalInvokeValue(TypedExpr.InvokeValue iv) {
        return evalGenericCall(
                iv,
                iv.calleeExpr(),
                iv.calleeText() != null ? iv.calleeText() : w.tree.exprLabel(iv.calleeExpr()),
                iv.args(),
                iv.type());
    }

    private Reachability.Origin evalGenericCall(
            TypedExpr call,
            TypedExpr calleeExpr,
            String calleeLabel,
            List<TypedExpr.CallArg> args,
            Type resType) {
        Type effCalleeType = w.effectiveType(calleeExpr);
        if (effCalleeType instanceof Type.CoreCollection cc) {
            return CollectionEffectAnalyzer.evalCoreCollectionCall(ec, w, cc.kind(), call, args);
        }
        if (effCalleeType instanceof Type.ArrayOfFactory) {
            return CollectionEffectAnalyzer.evalArrayOfCall(ec, w, call, args);
        }
        TypedExpr unwrappedCallee = unwrapParensAndTypeApply(calleeExpr);
        Reachability.Origin recvOrig = Reachability.Origin.IMMUTABLE;
        Reachability.Origin calleeOrig = Reachability.Origin.IMMUTABLE;
        TypedExpr receiverExpr = selectorReceiver(unwrappedCallee);
        String memberName = selectorMemberName(unwrappedCallee);
        Type arrayRecvType = null;
        Type.Array arrayRecv = null;
        String arrayMethodName = null;
        Type rangeElemType = null;
        String rangeMethodName = null;
        if (receiverExpr != null) {
            Type recvType = w.effectiveType(receiverExpr);
            Type unwrappedRecv = TypeAlgebra.unwrapFrozen(recvType);
            if (unwrappedRecv instanceof Type.Array arr
                    && CollectionEffectAnalyzer.isArrayProtocolMethod(memberName)) {
                arrayRecvType = recvType;
                arrayRecv = arr;
                arrayMethodName = memberName;
            } else if (Type.rangeElement(unwrappedRecv) != null) {
                rangeElemType = Type.rangeElement(unwrappedRecv);
                rangeMethodName = memberName;
            }
            if (!(recvType instanceof Type.JavaPackage || recvType instanceof Type.Module)) {
                boolean preserveSizeDet =
                        "size".equals(arrayMethodName)
                                && CollectionEffectAnalyzer.isNonReassignedBareBinding(
                                        w, receiverExpr);
                boolean detBefore = w.accum.deterministic;
                recvOrig = w.eval(receiverExpr);
                if (preserveSizeDet) {
                    w.accum.deterministic = detBefore;
                }
            }
        } else {
            calleeOrig = w.eval(calleeExpr);
        }

        EvalArgs ev = evalArgs(args);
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
                    ev.exprs,
                    ev.origins,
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
                    ev.exprs,
                    resType);
        }

        Type calleeType = calleeExpr.type();
        // 1. Non-call linguistic special forms (`import`, `discard`, `move`, `freeze`, scalar cast)
        if (unwrappedCallee instanceof TypedExpr.CoreTypeRef ctr
                && ctr.refKind() == TypedExpr.CoreRefKind.SCALAR) {
            return evalCoreConversionCall(resType, ev.exprs);
        }
        if (isImportCall(call, unwrappedCallee)) {
            return evalImportCall(call, resType);
        }
        if (calleeType == OperatorTypes.DISCARD_FUNCTION) {
            if (w.flow.constructingSelf
                    && ev.exprs.length == 1
                    && InitEffectAnalyzer.isDirectThisExpr(ev.exprs[0])) {
                w.reportOnce("Cannot move or consume this inside init", ev.exprs[0]);
            }
            w.accum.stmtHasSideEffect = true;
            return Reachability.Origin.IMMUTABLE;
        }
        if (calleeType == OperatorTypes.MOVE_FUNCTION) {
            return evalMoveCall(call, ev.exprs, ev.labels, ev.origins, resType);
        }
        if (calleeType == OperatorTypes.FREEZE_FUNCTION) {
            return evalFreezeCall(ev.exprs, ev.labels, ev.origins);
        }

        // 2 & 3. Java methods, constructors, and functional-interface SAM wrappers
        Reachability.Origin javaOut =
                JavaCallLowering.tryEvalJavaCall(
                        ec,
                        w,
                        this,
                        call,
                        calleeLabel,
                        calleeType,
                        receiverExpr,
                        recvOrig,
                        calleeOrig,
                        ev.exprs,
                        ev.labels,
                        ev.origins,
                        resType);
        if (javaOut != null) {
            return javaOut;
        }

        // 4. Babble class constructor call via dynamic ClassValue
        if (calleeType instanceof Type.ClassValue cv && !cv.node().isInterface()) {
            return evalClassConstructorCall(
                    cv.node(),
                    0,
                    call,
                    calleeLabel,
                    args,
                    ev.exprs,
                    ev.labels,
                    ev.origins,
                    resType);
        }

        // 5. Babble `recurse(...)`
        if (unwrappedCallee instanceof TypedExpr.RecurseRef
                && w.ownerKind == CoreEffectAnalyzer.OwnerKind.FUNCTION
                && w.ownerCallable != null) {
            return evalBabbleRecurse(
                    call,
                    calleeLabel,
                    w.ownerCallable,
                    args,
                    ev.exprs,
                    ev.labels,
                    ev.origins,
                    resType);
        }

        // 6. Babble function / method / overload set / union of functions
        boolean isSuperSel = receiverExpr instanceof TypedExpr.SuperRef;
        boolean isFieldFn =
                receiverExpr != null
                        && memberName != null
                        && isFunctionFieldAccess(w.effectiveType(receiverExpr), memberName);
        if (calleeType instanceof Type.Overloaded) {
            TypedOverloadResolution resolved =
                    w.tree.typingFacts().resolvedOverloadCall(call.nodeId());
            if (resolved != null) {
                return evalBabbleOverload(
                        call,
                        calleeExpr,
                        calleeLabel,
                        calleeOrig,
                        resolved,
                        receiverExpr,
                        recvOrig,
                        isSuperSel,
                        isFieldFn,
                        args,
                        ev.exprs,
                        ev.labels,
                        ev.origins,
                        resType);
            }
        }
        if (calleeType instanceof Type.Function || calleeType instanceof Type.Union) {
            return evalBabbleCallableType(
                    call,
                    calleeExpr,
                    calleeLabel,
                    calleeOrig,
                    calleeType,
                    receiverExpr,
                    recvOrig,
                    isSuperSel,
                    isFieldFn,
                    args,
                    ev.exprs,
                    ev.labels,
                    ev.origins,
                    resType);
        }
        return Reachability.Origin.IMMUTABLE;
    }

    private record EvalArgs(TypedExpr[] exprs, String[] labels, Reachability.Origin[] origins) {}

    private EvalArgs evalArgs(List<TypedExpr.CallArg> args) {
        int n = args.size();
        TypedExpr[] argExprs = new TypedExpr[n];
        String[] argLabels = new String[n];
        Reachability.Origin[] argOrigins = new Reachability.Origin[n];
        for (int i = 0; i < n; i++) {
            TypedExpr.CallArg arg = args.get(i);
            argExprs[i] = arg.expr();
            argLabels[i] = arg.argText() != null ? arg.argText() : w.tree.exprLabel(arg.expr());
            argOrigins[i] = w.eval(argExprs[i]);
            Type argType = w.effectiveType(argExprs[i]);
            for (Type m : Type.membersOf(argType)) {
                if (m instanceof Type.Function fn) {
                    int cid = w.tree.typingFacts().functionLiteralId(fn);
                    EffectChecker.CallableSummary innerSum = cid > 0 ? ec.summaries.get(cid) : null;
                    if (innerSum != null && !innerSum.frameWriteOwners().isEmpty()) {
                        w.accum.stmtHasSideEffect = true;
                        MatchEffectAnalyzer.checkCaseFrameWrite(w, argExprs[i].span());
                    }
                }
            }
        }
        return new EvalArgs(argExprs, argLabels, argOrigins);
    }

    private static TypedExpr unwrapParensAndTypeApply(TypedExpr expr) {
        TypedExpr cur = CoreEffectAnalyzer.unwrapParens(expr);
        while (cur instanceof TypedExpr.TypeApplyExpr ta) {
            cur = CoreEffectAnalyzer.unwrapParens(ta.target());
        }
        return cur;
    }

    private static TypedExpr selectorReceiver(TypedExpr expr) {
        if (expr instanceof TypedExpr.FieldRead fr) {
            return fr.receiver();
        }
        if (expr instanceof TypedExpr.JavaFieldRead jfr) {
            return jfr.receiver();
        }
        if (expr instanceof TypedExpr.BoundMethod bm) {
            return bm.receiver();
        }
        return null;
    }

    private static String selectorMemberName(TypedExpr expr) {
        if (expr instanceof TypedExpr.FieldRead fr) {
            return fr.fieldName();
        }
        if (expr instanceof TypedExpr.JavaFieldRead jfr) {
            return jfr.fieldName();
        }
        if (expr instanceof TypedExpr.BoundMethod bm) {
            return bm.methodName();
        }
        return null;
    }

    private Reachability.Origin evalCoreConversionCall(Type target, TypedExpr[] argExprs) {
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

    private boolean isImportCall(TypedExpr call, TypedExpr unwrappedCallee) {
        if (w.tree.typingFacts().isModuleImportCall(call.nodeId())) {
            return true;
        }
        if (unwrappedCallee instanceof TypedExpr.VarRef ref && ref.binding() == null) {
            return "import".equals(ref.name()) || "importe".equals(ref.name());
        }
        return false;
    }

    private Reachability.Origin evalImportCall(TypedExpr call, Type resType) {
        boolean staticTopLevelHermeticImport = false;
        if (w.ownerKind == CoreEffectAnalyzer.OwnerKind.TOP_LEVEL) {
            ModuleInterface imported = w.tree.typingFacts().staticImportedModule(call.nodeId());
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
            TypedExpr call,
            TypedExpr[] argExprs,
            String[] argLabels,
            Reachability.Origin[] argOrigins,
            Type resType) {
        if (argExprs.length != 1) {
            return Reachability.Origin.IMMUTABLE;
        }
        if (w.flow.constructingSelf && InitEffectAnalyzer.isDirectThisExpr(argExprs[0])) {
            w.reportOnce("Cannot move or consume this inside init", argExprs[0]);
            return Reachability.Origin.IMMUTABLE;
        }
        BindingId decl = w.resolveOwnedLocalDecl(argExprs[0]);
        Reachability.Origin orig = argOrigins[0];
        if (decl == null) {
            w.reportOnce(
                    "Cannot move expression: target must be a unique local variable", argExprs[0]);
            return Reachability.Origin.ofExternal(call, ec.javaResolver.isDeeplyImmutable(resType));
        }
        MatchEffectAnalyzer.checkCaseConsume(w, decl, "move", argLabels[0], argExprs[0].span());
        if (orig.moved) {
            return Reachability.Origin.ofUnique(
                    call, null, ec.javaResolver.isDeeplyImmutable(resType));
        }
        if (w.config.paramIndex().containsKey(decl)
                && w.accum.borrowParams[w.config.paramIndex().get(decl)]) {
            w.reportOnce("Cannot move borrowed parameter " + argLabels[0], argExprs[0]);
            return Reachability.Origin.ofExternal(call, ec.javaResolver.isDeeplyImmutable(resType));
        }
        if (!orig.unique) {
            w.reportOnce("Cannot move " + argLabels[0] + ": variable is not unique", argExprs[0]);
            return Reachability.Origin.ofExternal(call, ec.javaResolver.isDeeplyImmutable(resType));
        }
        w.flow.env.put(decl, Reachability.Origin.MOVED);
        return Reachability.Origin.ofUnique(call, null, ec.javaResolver.isDeeplyImmutable(resType));
    }

    private Reachability.Origin evalFreezeCall(
            TypedExpr[] argExprs, String[] argLabels, Reachability.Origin[] argOrigins) {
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
                if (orig.uniqueOwner instanceof BindingId decl) {
                    MatchEffectAnalyzer.checkCaseConsume(
                            w, decl, "freeze", argLabels[0], argExprs[0].span());
                    if (w.config.paramIndex().containsKey(decl)
                            && w.accum.borrowParams[w.config.paramIndex().get(decl)]) {
                        w.reportOnce(
                                "Cannot freeze borrowed parameter " + argLabels[0], argExprs[0]);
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

    private Reachability.Origin evalBabbleRecurse(
            TypedExpr call,
            String calleeLabel,
            TypedCallable selfFn,
            List<TypedExpr.CallArg> args,
            TypedExpr[] argExprs,
            String[] argLabels,
            Reachability.Origin[] argOrigins,
            Type resType) {
        EffectChecker.CallableSummary selfSum =
                ec.summaries.getOrDefault(selfFn.id(), ec.initialSummary(w.tree, selfFn));
        Type.Function tf = selfFn.signature();
        List<Type.Parameter> fParams = tf != null ? tf.parameters() : List.of();
        boolean hasRecv = w.ownerHasThis;
        Reachability.Origin selfRecv =
                hasRecv
                        ? Reachability.Origin.ofThis(Reachability.THIS_KEY, false)
                        : Reachability.Origin.IMMUTABLE;
        Set<Integer> forwarded = tf != null ? tf.forwardedEffectParams() : Set.of();
        CallContract contract =
                contracts.buildBabbleContract(selfSum, hasRecv, resType, forwarded, null, -1);
        List<CallTransfer.CallArg> callArgs =
                contracts.buildBabbleArgs(
                        call,
                        fParams,
                        forwarded,
                        null,
                        args,
                        argExprs,
                        argLabels,
                        argOrigins,
                        null);
        CallTransfer.CallSiteInput input =
                new CallTransfer.CallSiteInput(
                        call,
                        calleeLabel,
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
                        contracts.buildOmittedCallbackDefaults(fParams, forwarded, callArgs));
        return CallTransfer.apply(contract, input, w.state, w);
    }

    private Reachability.Origin evalBabbleOverload(
            TypedExpr call,
            TypedExpr calleeExpr,
            String calleeLabel,
            Reachability.Origin calleeOrig,
            TypedOverloadResolution resolved,
            TypedExpr receiverExpr,
            Reachability.Origin recvOrig,
            boolean isSuperSel,
            boolean isFieldFn,
            List<TypedExpr.CallArg> args,
            TypedExpr[] argExprs,
            String[] argLabels,
            Reachability.Origin[] argOrigins,
            Type resType) {
        if (!resolved.isSplit() && resolved.altType() != null) {
            return evalBabbleCallableType(
                    call,
                    calleeExpr,
                    calleeLabel,
                    calleeOrig,
                    resolved.altType(),
                    receiverExpr,
                    recvOrig,
                    isSuperSel,
                    isFieldFn,
                    args,
                    argExprs,
                    argLabels,
                    argOrigins,
                    resType);
        }
        Reachability.Origin combinedOut = Reachability.Origin.IMMUTABLE;
        Map<Object, Reachability.Origin> initialEnv = w.flow.snapshot();
        Map<Object, Reachability.Origin> mergedEnv = null;
        for (TypedOverloadResolution.SplitBranch b : resolved.splitBranches()) {
            w.flow.restore(initialEnv);
            Reachability.Origin branchOut =
                    evalBabbleCallableMember(
                            call,
                            calleeExpr,
                            calleeLabel,
                            calleeOrig,
                            b.altType(),
                            b.spreadAdapts(),
                            receiverExpr,
                            recvOrig,
                            isSuperSel,
                            isFieldFn,
                            args,
                            argExprs,
                            argLabels,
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

    private Reachability.Origin evalBabbleCallableType(
            TypedExpr call,
            TypedExpr calleeExpr,
            String calleeLabel,
            Reachability.Origin calleeOrig,
            Type calleeType,
            TypedExpr receiverExpr,
            Reachability.Origin recvOrig,
            boolean isSuperSel,
            boolean isFieldFn,
            List<TypedExpr.CallArg> args,
            TypedExpr[] argExprs,
            String[] argLabels,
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
                    calleeLabel,
                    calleeOrig,
                    fns.get(0),
                    null,
                    receiverExpr,
                    recvOrig,
                    isSuperSel,
                    isFieldFn,
                    args,
                    argExprs,
                    argLabels,
                    argOrigins,
                    resType);
        }
        Reachability.Origin joinedOut =
                tryEvalJoinedBabbleUnion(
                        call,
                        calleeExpr,
                        calleeLabel,
                        calleeOrig,
                        fns,
                        receiverExpr,
                        recvOrig,
                        isSuperSel,
                        isFieldFn,
                        args,
                        argExprs,
                        argLabels,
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
                            calleeLabel,
                            calleeOrig,
                            fn,
                            null,
                            receiverExpr,
                            recvOrig,
                            isSuperSel,
                            isFieldFn,
                            args,
                            argExprs,
                            argLabels,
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
            TypedExpr call,
            TypedExpr calleeExpr,
            String calleeLabel,
            Reachability.Origin calleeOrig,
            List<Type.Function> fns,
            TypedExpr receiverExpr,
            Reachability.Origin recvOrig,
            boolean isSuperSel,
            boolean isFieldFunctionCall,
            List<TypedExpr.CallArg> args,
            TypedExpr[] argExprs,
            String[] argLabels,
            Reachability.Origin[] argOrigins,
            Type resType) {
        boolean isMethodCall =
                (receiverExpr != null && !isFieldFunctionCall)
                        || calleeExpr instanceof TypedExpr.SuperRef
                        || isSuperSel;
        if (isFieldFunctionCall && receiverExpr != null) {
            w.recordTargetRead(recvOrig, w.effectiveType(receiverExpr));
        }
        CallContract joinedContract = null;
        List<CallTransfer.CallArg> joinedArgs = null;
        Map<Integer, List<CallTransfer.CallbackCandidate>> joinedOmitted = new HashMap<>();
        boolean lexicallyEnclosed = true;
        for (Type.Function fn : fns) {
            BabbleCallContracts.ResolvedBabbleTarget target =
                    contracts.resolveBabbleCallTarget(
                            fn, calleeExpr, receiverExpr, args, argOrigins);
            if (target.invokedCbParamIdx() >= 0) {
                return null;
            }
            SymbolicEffectSummary symbolic = target.symbolic();
            int targetCid = w.tree.typingFacts().functionLiteralId(fn);
            boolean parametricSymbolic =
                    symbolic != null
                            && symbolic.isParametric()
                            && fn.forwardedEffectParams().isEmpty();
            CallContract contract =
                    contracts.buildBabbleContract(
                            target.summary(),
                            isMethodCall,
                            resType,
                            fn.forwardedEffectParams(),
                            symbolic,
                            targetCid);
            List<CallTransfer.CallArg> memberArgs =
                    contracts.buildBabbleArgs(
                            call,
                            fn.parameters(),
                            fn.forwardedEffectParams(),
                            parametricSymbolic ? symbolic : null,
                            args,
                            argExprs,
                            argLabels,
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
                            ? contracts.buildOmittedSymbolicDefaults(symbolic, memberArgs)
                            : contracts.buildOmittedCallbackDefaults(fn, memberArgs);
            for (Map.Entry<Integer, List<CallTransfer.CallbackCandidate>> e :
                    memberOmitted.entrySet()) {
                joinedOmitted
                        .computeIfAbsent(e.getKey(), k -> new ArrayList<>())
                        .addAll(e.getValue());
            }
            joinedContract = joinedContract == null ? contract : joinedContract.join(contract);
            lexicallyEnclosed &=
                    (!isMethodCall
                            && targetCid > 0
                            && contracts.isLexicallyEnclosedInWalker(targetCid));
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
                        calleeLabel,
                        null,
                        resType,
                        isMethodCall,
                        isMethodCall && receiverExpr == null,
                        receiverExpr != null ? receiverExpr : call,
                        receiverExpr != null ? w.tree.exprLabel(receiverExpr) : "this",
                        recvType,
                        effectiveRecvOrig,
                        calleeOrig != null ? calleeOrig : Reachability.Origin.IMMUTABLE,
                        lexicallyEnclosed,
                        joinedArgs,
                        joinedOmitted);
        return CallTransfer.apply(joinedContract, input, w.state, w);
    }

    private boolean isFunctionFieldAccess(Type recvType, String memberName) {
        if (recvType == null || memberName == null) {
            return false;
        }
        boolean foundField = false;
        for (Type m : Type.membersOf(TypeAlgebra.unwrapFrozen(Type.withoutNull(recvType)))) {
            if (m instanceof Type.Instance inst) {
                TypeNode.Member mem = ec.host.findMember(inst.node(), memberName);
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

    private Reachability.Origin evalBabbleCallableMember(
            TypedExpr call,
            TypedExpr calleeExpr,
            String calleeLabel,
            Reachability.Origin calleeOrig,
            Type.Function fn,
            LoweringTargets.SpreadAdapt[] explicitAdapts,
            TypedExpr receiverExpr,
            Reachability.Origin recvOrig,
            boolean isSuperSel,
            boolean isFieldFunctionCall,
            List<TypedExpr.CallArg> args,
            TypedExpr[] argExprs,
            String[] argLabels,
            Reachability.Origin[] argOrigins,
            Type resType) {
        BabbleCallContracts.ResolvedBabbleTarget target =
                contracts.resolveBabbleCallTarget(fn, calleeExpr, receiverExpr, args, argOrigins);
        EffectChecker.CallableSummary summary = target.summary();
        SymbolicEffectSummary symbolic = target.symbolic();
        boolean isMethodCall =
                (receiverExpr != null && !isFieldFunctionCall)
                        || calleeExpr instanceof TypedExpr.SuperRef
                        || isSuperSel;
        if (isFieldFunctionCall && receiverExpr != null) {
            w.recordTargetRead(recvOrig, w.effectiveType(receiverExpr));
        }
        Reachability.Origin effectiveRecvOrig =
                isSuperSel ? Reachability.Origin.ofThis(Reachability.THIS_KEY, false) : recvOrig;
        int targetCid = w.tree.typingFacts().functionLiteralId(fn);
        boolean parametricSymbolic =
                symbolic != null && symbolic.isParametric() && fn.forwardedEffectParams().isEmpty();
        CallContract contract =
                contracts.buildBabbleContract(
                        summary,
                        isMethodCall,
                        resType,
                        fn.forwardedEffectParams(),
                        symbolic,
                        targetCid);
        List<CallTransfer.CallArg> callArgs =
                contracts.buildBabbleArgs(
                        call,
                        fn.parameters(),
                        fn.forwardedEffectParams(),
                        parametricSymbolic ? symbolic : null,
                        args,
                        argExprs,
                        argLabels,
                        argOrigins,
                        explicitAdapts);
        Map<Integer, List<CallTransfer.CallbackCandidate>> omittedDefaults =
                parametricSymbolic
                        ? contracts.buildOmittedSymbolicDefaults(symbolic, callArgs)
                        : contracts.buildOmittedCallbackDefaults(fn, callArgs);
        boolean lexicallyEnclosed =
                !isMethodCall && targetCid > 0 && contracts.isLexicallyEnclosedInWalker(targetCid);
        Type recvType =
                isMethodCall
                        ? (receiverExpr != null ? w.effectiveType(receiverExpr) : Type.ANY)
                        : null;
        CallTransfer.CallSiteInput input =
                new CallTransfer.CallSiteInput(
                        call,
                        calleeLabel,
                        null,
                        resType,
                        isMethodCall,
                        isMethodCall && receiverExpr == null,
                        receiverExpr != null ? receiverExpr : call,
                        receiverExpr != null ? w.tree.exprLabel(receiverExpr) : "this",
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

    private Reachability.Origin evalDelegatingThisCall(
            TypedExpr.CallBabble cc,
            int ctorIdx,
            String calleeLabel,
            List<TypedExpr.CallArg> args,
            TypedExpr[] argExprs,
            String[] argLabels,
            Reachability.Origin[] argOrigins) {
        TypedTypeDecl td = w.ownerTypeDecl;
        if (td == null && cc.ownerTypeDeclId() > 0) {
            td = w.tree.typeDecl(cc.ownerTypeDeclId());
        }
        TypeNode node = td != null ? td.typeNode() : null;
        if (node != null) {
            EffectChecker.CallableSummary cs = ec.constructorSummary(node, ctorIdx);
            if (cs != null) {
                if (!cs.effects().borrowThis()) {
                    w.accum.borrowThis = false;
                }
                List<Type.Parameter> cParams = ec.host.constructorParameters(node, ctorIdx);
                for (int i = 0; i < args.size(); i++) {
                    int pIdx = ArgumentBinder.parameterIndexForArg(cParams, args, i);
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
                Set<Integer> forwarded = contracts.constructorForwardedParams(td, ctorIdx);
                CallContract contract =
                        contracts.buildConstructorContract(
                                cs, forwarded, CallContract.ReturnRecipe.IMMUTABLE);
                List<CallTransfer.CallArg> callArgs =
                        contracts.buildBabbleArgs(
                                cc,
                                cParams,
                                forwarded,
                                null,
                                args,
                                argExprs,
                                argLabels,
                                argOrigins,
                                null);
                CallTransfer.CallSiteInput input =
                        new CallTransfer.CallSiteInput(
                                cc,
                                calleeLabel,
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
                                contracts.buildOmittedCallbackDefaults(
                                        cParams, forwarded, callArgs));
                CallTransfer.apply(contract, input, w.state, w);
            }
        }
        return Reachability.Origin.IMMUTABLE;
    }

    private Reachability.Origin evalClassConstructorCall(
            TypeNode node,
            int ctorIdx,
            TypedExpr call,
            String calleeLabel,
            List<TypedExpr.CallArg> args,
            TypedExpr[] argExprs,
            String[] argLabels,
            Reachability.Origin[] argOrigins,
            Type resType) {
        EffectChecker.CallableSummary cs = ec.constructorSummary(node, ctorIdx);
        boolean imm = ec.javaResolver.isDeeplyImmutable(resType);
        boolean ctorHermetic = cs != null && cs.effects().isHermetic();
        boolean ctorFresh = ctorHermetic && cs.effects().borrowThis();
        Reachability.Origin ctorOrigin =
                ctorFresh
                        ? Reachability.Origin.ofUnique(call, null, imm)
                        : Reachability.Origin.ofExternal(call, imm);
        TypedTypeDecl clsDecl = w.tree.typeDeclByNodeId(node.id);
        if (clsDecl != null && !clsDecl.capturedBindings().isEmpty()) {
            Reachability.Origin clsCaptured =
                    InitEffectAnalyzer.collectCapturedOrigin(
                            ec, w, clsDecl.capturedBindings(), 0, clsDecl, "captured class", call);
            if (clsCaptured != Reachability.Origin.IMMUTABLE) {
                ctorOrigin =
                        ctorOrigin == Reachability.Origin.IMMUTABLE
                                ? Reachability.Origin.ofUnique(call, null, false)
                                        .absorbElement(clsCaptured)
                                : ctorOrigin.absorbElement(clsCaptured);
            }
        }
        if (cs != null) {
            List<Type.Parameter> cParams = ec.host.constructorParameters(node, ctorIdx);
            boolean directPrimaryFields =
                    InitEffectAnalyzer.isDirectPrimaryFieldConstructor(w.tree, node, ctorIdx);
            for (int i = 0; i < args.size(); i++) {
                int pIdx = ArgumentBinder.parameterIndexForArg(cParams, args, i);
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
            Set<Integer> forwarded = contracts.constructorForwardedParams(clsDecl, ctorIdx);
            CallContract contract =
                    contracts.buildConstructorContract(
                            cs, forwarded, CallContract.ReturnRecipe.IMMUTABLE);
            List<CallTransfer.CallArg> callArgs =
                    contracts.buildBabbleArgs(
                            call,
                            cParams,
                            forwarded,
                            null,
                            args,
                            argExprs,
                            argLabels,
                            argOrigins,
                            null);
            CallTransfer.CallSiteInput input =
                    new CallTransfer.CallSiteInput(
                            call,
                            calleeLabel,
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
                            contracts.buildOmittedCallbackDefaults(cParams, forwarded, callArgs));
            CallTransfer.apply(contract, input, w.state, w);
        }
        return ctorOrigin;
    }

    boolean isForwardedParamExpr(TypedExpr expr) {
        return contracts.isForwardedParamExpr(expr);
    }
}
