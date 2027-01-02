package org.babblelang.analysis.effects;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.effects.AliasHeapModel.Ownership;
import org.babblelang.analysis.effects.AliasHeapModel.ValueRef;
import org.babblelang.analysis.effects.EffectFlowState.FlowSnapshot;
import org.babblelang.analysis.interop.AxiomRegistry;
import org.babblelang.analysis.model.CallContract;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.CallableSummary;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.SymbolicEffectSummary;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.typed.ArgumentBinder;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.ResolvedTarget;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedOverloadResolution;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.analysis.types.PureOperatorRules;

/**
 * AST-free resolver that lowers Babble call targets (functions, methods, overloads, split
 * overloads, {@code recurse}, builtins, and {@code init}/{@code this(...)} constructors) into
 * {@link CallContract} + {@link CallTransfer.CallSiteInput} bundles and executes {@link
 * CallTransfer#apply} over {@link AliasHeap} ({@code BIP052-D1}, {@code BIP053-I2}).
 */
final class CallTargetResolver {
    private final EffectChecker ec;
    private final CoreEffectAnalyzer w;
    final BabbleCallContracts contracts;

    CallTargetResolver(EffectChecker ec, CoreEffectAnalyzer w) {
        this.ec = ec;
        this.w = w;
        this.contracts = new BabbleCallContracts(ec, w);
    }

    EvalResult evalCall(TypedExpr call) {
        return switch (call) {
            case TypedExpr.CollectionNew cn ->
                    CollectionEffectAnalyzer.evalCoreCollectionCall(
                            ec, w, cn.spec().kind, cn, cn.args(), cn.initFn());
            case TypedExpr.ArrayNew an ->
                    an.isArrayOfFactory()
                            ? CollectionEffectAnalyzer.evalArrayOfCall(ec, w, an, an.args())
                            : CollectionEffectAnalyzer.evalCoreCollectionCall(
                                    ec, w, "array", an, an.args());
            case TypedExpr.CallJava cj -> evalCallJava(cj);
            case TypedExpr.CallCollection cc -> evalCallCollection(cc);
            case TypedExpr.CallSuper cs -> evalCallSuper(cs);
            case TypedExpr.CallMethod cm -> evalCallMethod(cm);
            case TypedExpr.NewBabble nb -> evalNewBabble(nb);
            case TypedExpr.CallBabble cb -> evalCallBabble(cb);
            case TypedExpr.InvokeValue iv -> evalInvokeValue(iv);
            default -> EvalResult.EMPTY_CONST_BORROWED;
        };
    }

    private EvalResult evalCallJava(TypedExpr.CallJava cj) {
        ValueRef recvRef = ValueRef.EMPTY;
        ValueRef calleeRef = ValueRef.EMPTY;
        TypedExpr receiverExpr = null;
        if (cj.hasReceiverSelector() && cj.receiver() != null) {
            receiverExpr = cj.receiver();
            Type recvType = w.effectiveType(receiverExpr);
            if (!(recvType instanceof Type.JavaPackage || recvType instanceof Type.Module)) {
                recvRef = w.eval(receiverExpr).ref();
            }
        } else if (cj.receiver() != null) {
            TypedExpr unwrapped = unwrapParensAndTypeApply(cj.receiver());
            TypedExpr splitRecv = selectorReceiver(unwrapped);
            if (splitRecv != null && JavaCallLowering.hasResolvedMethod(cj)) {
                receiverExpr = splitRecv;
                Type recvType = w.effectiveType(receiverExpr);
                if (!(recvType instanceof Type.JavaPackage || recvType instanceof Type.Module)) {
                    recvRef = w.eval(receiverExpr).ref();
                }
            } else {
                calleeRef = w.eval(cj.receiver()).ref();
            }
        }
        w.flow.pushOperand(!recvRef.isEmpty() ? recvRef : calleeRef);
        try (EvalArgs ev = evalArgs(cj.args())) {
            if (receiverExpr != null && cj.member() != null) {
                Type rangeElem = Type.rangeElement(Type.withoutNull(w.effectiveType(receiverExpr)));
                if (rangeElem != null) {
                    return CollectionEffectAnalyzer.evalRangeMethodCall(
                            ec,
                            w,
                            cj,
                            receiverExpr,
                            recvRef,
                            rangeElem,
                            cj.member().name(),
                            ev.exprs,
                            cj.type());
                }
            }
            if (receiverExpr != null
                    && cj.member() != null
                    && "toArray".equals(cj.member().name())
                    && cj.args().isEmpty()
                    && cj.type() instanceof Type.Array resArr
                    && w.effectiveType(receiverExpr) instanceof JavaInstanceType ji
                    && java.util.List.class.isAssignableFrom(ji.type())) {
                return SpecialFormEffectAnalyzer.evalListToArrayCall(
                        ec, w, cj, receiverExpr, recvRef, resArr);
            }
            EvalResult out =
                    JavaCallLowering.tryEvalJavaCall(
                            ec,
                            w,
                            this,
                            cj,
                            w.tree.textOf(cj.calleeSpan(), ""),
                            cj.calleeType(),
                            receiverExpr,
                            recvRef,
                            calleeRef,
                            ev.exprs,
                            ev.labels,
                            ev.refs,
                            cj.type());
            return out != null ? out : EvalResult.EMPTY_CONST_BORROWED;
        } finally {
            w.flow.popOperand();
        }
    }

    private EvalResult evalCallCollection(TypedExpr.CallCollection cc) {
        ValueRef recvRef = cc.receiver() != null ? w.eval(cc.receiver()).ref() : ValueRef.EMPTY;
        w.flow.pushOperand(recvRef);
        try (EvalArgs ev = evalArgs(cc.args())) {
            if (cc.receiverKind() == TypedExpr.CollectionReceiverKind.LIST
                    && "toArray".equals(cc.methodName())
                    && cc.args().isEmpty()
                    && cc.receiver() != null
                    && cc.type() instanceof Type.Array resArr) {
                return SpecialFormEffectAnalyzer.evalListToArrayCall(
                        ec, w, cc, cc.receiver(), recvRef, resArr);
            }
            return CollectionEffectAnalyzer.evalCollectionMethodCall(
                    ec, w, this, cc, recvRef, ev.exprs, ev.labels, ev.refs);
        } finally {
            w.flow.popOperand();
        }
    }

    private EvalResult evalCallSuper(TypedExpr.CallSuper cs) {
        try (EvalArgs ev = evalArgs(cs.args())) {
            Type calleeType = cs.calleeType();
            String calleeLabel = w.tree.textOf(cs.calleeSpan(), "super." + cs.methodName());
            ValueRef recvRef = ValueRef.THIS;
            if (calleeType instanceof FunctionType sf
                    && sf.effects().mutThis()
                    && !w.thisCap.isMut()) {
                // super.m() runs m on this, as this.m() does (BIP032 round 29).
                w.reportOnce("Cannot call mut method on " + w.thisCap.display() + " value", cs);
            }
            EvalResult javaOut =
                    JavaCallLowering.tryEvalJavaCall(
                            ec,
                            w,
                            this,
                            cs,
                            calleeLabel,
                            calleeType,
                            cs.superRef(),
                            recvRef,
                            ValueRef.EMPTY,
                            ev.exprs,
                            ev.labels,
                            ev.refs,
                            cs.type());
            if (javaOut != null) {
                return javaOut;
            }
            if (calleeType instanceof Type.Overloaded) {
                TypedOverloadResolution resolved = TypedExpr.overloadResolutionOf(cs);
                if (resolved != null) {
                    return evalBabbleOverload(
                            cs,
                            null,
                            calleeLabel,
                            ValueRef.EMPTY,
                            resolved,
                            cs.superRef(),
                            recvRef,
                            true,
                            false,
                            cs.args(),
                            ev.exprs,
                            ev.labels,
                            ev.refs,
                            cs.type());
                }
            }
            if (calleeType instanceof FunctionType || calleeType instanceof Type.Union) {
                return evalBabbleCallableType(
                        cs,
                        null,
                        calleeLabel,
                        ValueRef.EMPTY,
                        calleeType,
                        cs.superRef(),
                        recvRef,
                        true,
                        false,
                        cs.args(),
                        ev.exprs,
                        ev.labels,
                        ev.refs,
                        cs.type());
            }
            return EvalResult.EMPTY_CONST_BORROWED;
        }
    }

    private EvalResult evalCallMethod(TypedExpr.CallMethod cm) {
        TypedExpr receiverExpr = cm.receiver();
        ValueRef recvRef = ValueRef.EMPTY;
        Type recvType = receiverExpr != null ? w.effectiveType(receiverExpr) : null;
        if (receiverExpr != null
                && !(recvType instanceof Type.JavaPackage || recvType instanceof Type.Module)) {
            recvRef = w.eval(receiverExpr).ref();
        }
        if (receiverExpr != null
                && MemberReadEffectAnalyzer.mayThrowMethodTdz(w, recvType, cm.methodName())) {
            w.accum.nothrow = false;
            w.flow.recordActiveTryUnwinds();
        }
        w.flow.pushOperand(recvRef);
        try (EvalArgs ev = evalArgs(cm.args())) {
            Type calleeType = cm.calleeType();
            String calleeLabel = w.tree.textOf(cm.calleeSpan(), cm.methodName());
            boolean isFieldFn =
                    receiverExpr != null && isFunctionFieldAccess(recvType, cm.methodName());
            if (calleeType instanceof Type.Overloaded) {
                TypedOverloadResolution resolved = TypedExpr.overloadResolutionOf(cm);
                if (resolved != null) {
                    return evalBabbleOverload(
                            cm,
                            null,
                            calleeLabel,
                            ValueRef.EMPTY,
                            resolved,
                            receiverExpr,
                            recvRef,
                            false,
                            isFieldFn,
                            cm.args(),
                            ev.exprs,
                            ev.labels,
                            ev.refs,
                            cm.type());
                }
            }
            if (calleeType instanceof FunctionType || calleeType instanceof Type.Union) {
                return evalBabbleCallableType(
                        cm,
                        null,
                        calleeLabel,
                        ValueRef.EMPTY,
                        calleeType,
                        receiverExpr,
                        recvRef,
                        false,
                        isFieldFn,
                        cm.args(),
                        ev.exprs,
                        ev.labels,
                        ev.refs,
                        cm.type());
            }
            return EvalResult.EMPTY_CONST_BORROWED;
        } finally {
            w.flow.popOperand();
        }
    }

    private EvalResult evalNewBabble(TypedExpr.NewBabble nb) {
        if (nb.classExpr() != null) {
            TypedExpr unwrapped = unwrapParensAndTypeApply(nb.classExpr());
            TypedExpr splitRecv = selectorReceiver(unwrapped);
            if (splitRecv != null) {
                Type rt = w.effectiveType(splitRecv);
                if (!(rt instanceof Type.JavaPackage || rt instanceof Type.Module)) {
                    w.evalIgnored(splitRecv);
                }
            } else {
                w.evalIgnored(nb.classExpr());
            }
        }
        try (EvalArgs ev = evalArgs(nb.args())) {
            if (nb.typeDescriptor() != null && !nb.typeDescriptor().isInterface()) {
                return evalClassConstructorCall(
                        nb.typeDescriptor(),
                        nb.ctorIndex(),
                        nb,
                        w.tree.textOf(nb.calleeSpan(), nb.typeDescriptor().name),
                        nb.args(),
                        ev.exprs,
                        ev.labels,
                        ev.refs,
                        nb.type());
            }
            return EvalResult.EMPTY_CONST_BORROWED;
        }
    }

    private EvalResult evalCallBabble(TypedExpr.CallBabble cb) {
        if (cb.isDelegatingThis()) {
            w.evalIgnored(cb.calleeExpr());
            try (EvalArgs ev = evalArgs(cb.args())) {
                return evalDelegatingThisCall(
                        cb,
                        cb.delegatedCtorIndex(),
                        w.tree.textOf(cb.calleeSpan(), "this"),
                        cb.args(),
                        ev.exprs,
                        ev.labels,
                        ev.refs);
            }
        }
        return evalGenericCall(
                cb,
                cb.calleeExpr(),
                w.tree.textOf(cb.calleeSpan(), w.tree.exprLabel(cb.calleeExpr())),
                cb.args(),
                cb.type());
    }

    private EvalResult evalInvokeValue(TypedExpr.InvokeValue iv) {
        if (OwnedFieldEffects.isTake(iv)) {
            return OwnedFieldEffects.evalTake(w, iv);
        }
        return evalGenericCall(
                iv,
                iv.calleeExpr(),
                w.tree.textOf(iv.calleeSpan(), w.tree.exprLabel(iv.calleeExpr())),
                iv.args(),
                iv.type());
    }

    private EvalResult evalGenericCall(
            TypedExpr call,
            TypedExpr calleeExpr,
            String calleeLabel,
            List<TypedExpr.CallArg> args,
            Type resType) {
        Type effCalleeType = w.effectiveType(calleeExpr);
        if (effCalleeType instanceof Type.CoreCollection cc && !"tensor".equals(cc.kind())) {
            w.eval(calleeExpr);
            boolean initFn =
                    call instanceof TypedExpr.InvokeValue iv
                            && iv.resolvedTarget()
                                    instanceof ResolvedTarget.Call.CollectionFactory factory
                            && factory.initFn();
            return CollectionEffectAnalyzer.evalCoreCollectionCall(
                    ec, w, cc.kind(), call, args, initFn);
        }
        if (effCalleeType instanceof Type.ArrayOfFactory) {
            return CollectionEffectAnalyzer.evalArrayOfCall(ec, w, call, args);
        }
        TypedExpr unwrappedCallee = unwrapParensAndTypeApply(calleeExpr);
        ValueRef recvRef = ValueRef.EMPTY;
        ValueRef calleeRef = ValueRef.EMPTY;
        TypedExpr receiverExpr = selectorReceiver(unwrappedCallee);
        String memberName = selectorMemberName(unwrappedCallee);
        org.babblelang.analysis.model.CoreOpSpec arrayOrSliceSpec = null;
        Type coreRecvType = null;
        Type coreElemType = null;
        Capability coreElemCap = null;
        Type tupleRecvType = null;
        TupleType tupleRecv = null;
        String tupleMethodName = null;
        boolean isListSlice = false;
        Type listSliceRecvType = null;
        boolean isMapLookupHelper = false;
        Type mapLookupRecvType = null;
        if (receiverExpr != null) {
            Type recvType = w.effectiveType(receiverExpr);
            if ("copy".equals(memberName)
                    && args.isEmpty()
                    && PureOperatorRules.collectionCopyKind(recvType) != null) {
                recvRef = w.eval(receiverExpr).ref();
                return MapLookupEffectAnalyzer.evalCollectionCopy(
                        ec, w, call, receiverExpr, recvRef, recvType, resType);
            }
            if (recvType instanceof Type.Array arr) {
                arrayOrSliceSpec =
                        org.babblelang.analysis.model.CoreMemberRegistry.lookup(arr, memberName);
                if (arrayOrSliceSpec != null) {
                    coreRecvType = recvType;
                    coreElemType = arr.element();
                    coreElemCap = arr.elementCapability();
                }
            } else if (recvType instanceof Type.Slice sl) {
                arrayOrSliceSpec =
                        org.babblelang.analysis.model.CoreMemberRegistry.lookup(sl, memberName);
                if (arrayOrSliceSpec != null) {
                    coreRecvType = recvType;
                    coreElemType = sl.element();
                    coreElemCap = sl.elementCapability();
                }
            } else if (recvType instanceof TupleType tup
                    && TupleEffectAnalyzer.isTupleProtocolMethod(memberName)) {
                tupleRecvType = recvType;
                tupleRecv = tup;
                tupleMethodName = memberName;
            } else if ("slice".equals(memberName)
                    && PureOperatorRules.isListSliceReceiver(recvType)) {
                isListSlice = true;
                listSliceRecvType = recvType;
            } else if (args.size() == 2
                    && PureOperatorRules.isMapLookupHelperReceiver(
                            Type.withoutNull(recvType), memberName)) {
                isMapLookupHelper = true;
                mapLookupRecvType = recvType;
            }
            if (!(recvType instanceof Type.JavaPackage || recvType instanceof Type.Module)) {
                boolean preserveSizeDet =
                        ((arrayOrSliceSpec != null && arrayOrSliceSpec.isSizeQuery())
                                        || "size".equals(tupleMethodName))
                                && CollectionEffectAnalyzer.isNonReassignedBareBinding(
                                        w, receiverExpr);
                boolean detBefore = w.accum.deterministic;
                recvRef = w.eval(receiverExpr).ref();
                if (preserveSizeDet) {
                    w.accum.deterministic = detBefore;
                }
            }
        } else {
            calleeRef = w.eval(calleeExpr).ref();
        }

        w.flow.pushOperand(!recvRef.isEmpty() ? recvRef : calleeRef);
        try (EvalArgs ev = evalArgs(args)) {
            if (arrayOrSliceSpec != null) {
                return CoreOpEffectEvaluator.eval(
                        ec,
                        w,
                        arrayOrSliceSpec,
                        call,
                        receiverExpr,
                        recvRef,
                        coreRecvType,
                        coreElemType,
                        coreElemCap,
                        args,
                        ev.exprs,
                        ev.refs,
                        resType);
            }
            if (isMapLookupHelper) {
                return MapLookupEffectAnalyzer.evalMapLookupCall(
                        ec,
                        w,
                        call,
                        receiverExpr,
                        recvRef,
                        mapLookupRecvType,
                        memberName,
                        args,
                        ev.exprs,
                        ev.refs,
                        resType);
            }
            if (isListSlice) {
                return MapLookupEffectAnalyzer.evalListSlice(
                        ec,
                        w,
                        call,
                        receiverExpr,
                        recvRef,
                        listSliceRecvType,
                        args,
                        ev.exprs,
                        ev.refs,
                        resType);
            }
            if (tupleMethodName != null) {
                return TupleEffectAnalyzer.evalTupleMethodCall(
                        ec,
                        w,
                        call,
                        receiverExpr,
                        recvRef,
                        tupleRecvType,
                        tupleRecv,
                        tupleMethodName,
                        args,
                        ev.exprs,
                        ev.refs,
                        resType);
            }

            Type calleeType = calleeExpr.type();
            if (calleeType == Type.ERROR
                    || (receiverExpr != null && w.effectiveType(receiverExpr) == Type.ERROR)) {
                return EvalResult.EMPTY_CONST_SHARED;
            }
            if (unwrappedCallee instanceof TypedExpr.CoreTypeRef ctr
                    && ctr.refKind() == TypedExpr.CoreRefKind.SCALAR
                    && "string".equals(ctr.name())
                    && calleeType == AxiomRegistry.current().builtins().get("string")) {
                return SpecialFormEffectAnalyzer.evalStringConversionCall(ec, w, ev.exprs);
            }
            if (SpecialFormEffectAnalyzer.isImportCall(w, call, unwrappedCallee)) {
                return SpecialFormEffectAnalyzer.evalImportCall(ec, w, call, resType);
            }
            if (calleeType == PureOperatorRules.DISCARD_FUNCTION) {
                if (w.flow.constructingSelf
                        && ev.exprs.length == 1
                        && InitEffectAnalyzer.isDirectThisExpr(ev.exprs[0])) {
                    w.reportOnce("Cannot move or consume this inside init", ev.exprs[0]);
                }
                w.accum.stmtHasSideEffect = true;
                return EvalResult.EMPTY_CONST_SHARED;
            }
            if (calleeType == PureOperatorRules.MOVE_FUNCTION) {
                return SpecialFormEffectAnalyzer.evalMoveCall(
                        ec, w, call, ev.exprs, ev.labels, ev.refs, resType);
            }
            if (calleeType == PureOperatorRules.FREEZE_FUNCTION) {
                return SpecialFormEffectAnalyzer.evalFreezeCall(
                        ec, w, call, ev.exprs, ev.labels, ev.refs);
            }

            EvalResult javaOut =
                    JavaCallLowering.tryEvalJavaCall(
                            ec,
                            w,
                            this,
                            call,
                            calleeLabel,
                            calleeType,
                            receiverExpr,
                            recvRef,
                            calleeRef,
                            ev.exprs,
                            ev.labels,
                            ev.refs,
                            resType);
            if (javaOut != null) {
                return javaOut;
            }

            if (calleeType instanceof Type.ClassValue cv && !cv.descriptor().isInterface()) {
                return evalClassConstructorCall(
                        cv.descriptor(),
                        0,
                        call,
                        calleeLabel,
                        args,
                        ev.exprs,
                        ev.labels,
                        ev.refs,
                        resType);
            }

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
                        ev.refs,
                        resType);
            }

            boolean isSuperSel = receiverExpr instanceof TypedExpr.SuperRef;
            boolean isFieldFn =
                    receiverExpr != null
                            && memberName != null
                            && isFunctionFieldAccess(w.effectiveType(receiverExpr), memberName);
            if (calleeType instanceof Type.Overloaded) {
                TypedOverloadResolution resolved = TypedExpr.overloadResolutionOf(call);
                if (resolved != null) {
                    return evalBabbleOverload(
                            call,
                            calleeExpr,
                            calleeLabel,
                            calleeRef,
                            resolved,
                            receiverExpr,
                            recvRef,
                            isSuperSel,
                            isFieldFn,
                            args,
                            ev.exprs,
                            ev.labels,
                            ev.refs,
                            resType);
                }
            }
            if (calleeType instanceof FunctionType || calleeType instanceof Type.Union) {
                return evalBabbleCallableType(
                        call,
                        calleeExpr,
                        calleeLabel,
                        calleeRef,
                        calleeType,
                        receiverExpr,
                        recvRef,
                        isSuperSel,
                        isFieldFn,
                        args,
                        ev.exprs,
                        ev.labels,
                        ev.refs,
                        resType);
            }
            return EvalResult.EMPTY_CONST_BORROWED;
        } finally {
            w.flow.popOperand();
        }
    }

    private final class EvalArgs implements AutoCloseable {
        final TypedExpr[] exprs;
        final String[] labels;
        final ValueRef[] refs;
        final int pushed;

        EvalArgs(TypedExpr[] exprs, String[] labels, ValueRef[] refs, int pushed) {
            this.exprs = exprs;
            this.labels = labels;
            this.refs = refs;
            this.pushed = pushed;
        }

        @Override
        public void close() {
            w.flow.popOperands(pushed);
        }
    }

    private EvalArgs evalArgs(List<TypedExpr.CallArg> args) {
        int n = args.size();
        TypedExpr[] argExprs = new TypedExpr[n];
        String[] argLabels = new String[n];
        ValueRef[] argRefs = new ValueRef[n];
        int pushed = 0;
        try {
            for (int i = 0; i < n; i++) {
                TypedExpr.CallArg arg = args.get(i);
                argExprs[i] = arg.expr();
                argLabels[i] = w.tree.textOf(arg.argSpan(), w.tree.exprLabel(arg.expr()));
                EvalResult argEval = w.eval(argExprs[i]);
                argRefs[i] = argEval.ref();
                Type argType = w.effectiveType(argExprs[i]);
                w.flow.pushOperand(
                        argRefs[i], SeqEffectAnalyzer.isBorrowedTensor(argEval.cap(), argType));
                pushed++;
                for (Type m : Type.membersOf(argType)) {
                    if (m instanceof FunctionType fn) {
                        int cid = w.tree.typingFacts().functionLiteralId(fn);
                        CallableSummary innerSum = cid > 0 ? ec.summaries.get(cid) : null;
                        if (innerSum != null && !innerSum.frameWriteOwners().isEmpty()) {
                            w.accum.stmtHasSideEffect = true;
                            MatchEffectAnalyzer.checkCaseFrameWrite(w, argExprs[i].span());
                        }
                    }
                }
            }
            return new EvalArgs(argExprs, argLabels, argRefs, pushed);
        } catch (RuntimeException ex) {
            w.flow.popOperands(pushed);
            throw ex;
        }
    }

    static TypedExpr unwrapParensAndTypeApply(TypedExpr expr) {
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

    private EvalResult evalBabbleRecurse(
            TypedExpr call,
            String calleeLabel,
            TypedCallable selfFn,
            List<TypedExpr.CallArg> args,
            TypedExpr[] argExprs,
            String[] argLabels,
            ValueRef[] argRefs,
            Type resType) {
        CallableSummary selfSum =
                ec.summaries.getOrDefault(selfFn.id(), ec.initialSummary(w.tree, selfFn));
        FunctionType tf = selfFn.signature();
        List<CallableParam> fParams = tf != null ? tf.parameters() : List.of();
        boolean hasRecv = w.ownerHasThis;
        ValueRef selfRecv = hasRecv ? ValueRef.THIS : ValueRef.EMPTY;
        Set<Integer> forwarded = tf != null ? tf.forwardedEffectParams() : Set.of();
        CallContract contract =
                contracts.buildBabbleContract(selfSum, hasRecv, resType, forwarded, null, -1);
        List<CallTransfer.CallArg> callArgs =
                contracts.buildBabbleArgs(
                        call, fParams, forwarded, null, args, argExprs, argLabels, argRefs, null);
        Capability recvCap = hasRecv ? w.thisCap : Capability.CONST_BORROWED;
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
                        recvCap,
                        selfRecv,
                        ValueRef.EMPTY,
                        false,
                        callArgs,
                        contracts.buildOmittedCallbackDefaults(fParams, forwarded, callArgs));
        ValueRef out = CallTransfer.apply(contract, input, w.state, w);
        return EvalResult.of(
                out, resolveBabbleReturnCap(call, tf, selfSum, resType, hasRecv, recvCap, null));
    }

    private EvalResult evalBabbleOverload(
            TypedExpr call,
            TypedExpr calleeExpr,
            String calleeLabel,
            ValueRef calleeRef,
            TypedOverloadResolution resolved,
            TypedExpr receiverExpr,
            ValueRef recvRef,
            boolean isSuperSel,
            boolean isFieldFn,
            List<TypedExpr.CallArg> args,
            TypedExpr[] argExprs,
            String[] argLabels,
            ValueRef[] argRefs,
            Type resType) {
        if (!resolved.isSplit() && resolved.altType() != null) {
            return evalBabbleCallableType(
                    call,
                    calleeExpr,
                    calleeLabel,
                    calleeRef,
                    resolved.altType(),
                    receiverExpr,
                    recvRef,
                    isSuperSel,
                    isFieldFn,
                    args,
                    argExprs,
                    argLabels,
                    argRefs,
                    resType);
        }
        ValueRef combinedOut = ValueRef.EMPTY;
        Capability combinedCap = null;
        FlowSnapshot initialSnap = w.flow.snapshot();
        FlowSnapshot mergedSnap = null;
        for (TypedOverloadResolution.SplitBranch b : resolved.splitBranches()) {
            w.flow.restore(initialSnap);
            EvalResult branchRes =
                    evalBabbleCallableMember(
                            call,
                            calleeExpr,
                            calleeLabel,
                            calleeRef,
                            b.altType(),
                            b.spreadAdapts(),
                            receiverExpr,
                            recvRef,
                            isSuperSel,
                            isFieldFn,
                            args,
                            argExprs,
                            argLabels,
                            argRefs,
                            resType);
            ValueRef branchOut = branchRes.ref();
            Capability branchCap = branchRes.cap();
            combinedCap =
                    EffectEscapeRules.joinBranchCap(
                            combinedCap, branchCap, b.altType().result(), resType, w);
            combinedOut = combinedOut.isEmpty() ? branchOut : ValueRef.join(combinedOut, branchOut);
            FlowSnapshot postBranch = w.flow.snapshot();
            mergedSnap =
                    mergedSnap == null
                            ? postBranch
                            : FlowSnapshot.join(mergedSnap, postBranch, false);
        }
        if (mergedSnap != null) {
            w.flow.restore(mergedSnap);
        }
        return EvalResult.of(
                combinedOut, combinedCap != null ? combinedCap : Capability.CONST_BORROWED);
    }

    private EvalResult evalBabbleCallableType(
            TypedExpr call,
            TypedExpr calleeExpr,
            String calleeLabel,
            ValueRef calleeRef,
            Type calleeType,
            TypedExpr receiverExpr,
            ValueRef recvRef,
            boolean isSuperSel,
            boolean isFieldFn,
            List<TypedExpr.CallArg> args,
            TypedExpr[] argExprs,
            String[] argLabels,
            ValueRef[] argRefs,
            Type resType) {
        List<FunctionType> fns = new ArrayList<>();
        for (Type member : Type.membersOf(calleeType)) {
            if (member instanceof FunctionType fn) {
                fns.add(fn);
            }
        }
        if (fns.isEmpty()) {
            return EvalResult.EMPTY_CONST_BORROWED;
        }
        if (fns.size() == 1) {
            return evalBabbleCallableMember(
                    call,
                    calleeExpr,
                    calleeLabel,
                    calleeRef,
                    fns.get(0),
                    null,
                    receiverExpr,
                    recvRef,
                    isSuperSel,
                    isFieldFn,
                    args,
                    argExprs,
                    argLabels,
                    argRefs,
                    resType);
        }
        EvalResult joinedOut =
                tryEvalJoinedBabbleUnion(
                        call,
                        calleeExpr,
                        calleeLabel,
                        calleeRef,
                        fns,
                        receiverExpr,
                        recvRef,
                        isSuperSel,
                        isFieldFn,
                        args,
                        argExprs,
                        argLabels,
                        argRefs,
                        resType);
        if (joinedOut != null) {
            return joinedOut;
        }
        FlowSnapshot baseSnap = w.flow.snapshot();
        FlowSnapshot mergedSnap = null;
        ValueRef combinedOut = ValueRef.EMPTY;
        Capability combinedCap = null;
        for (FunctionType fn : fns) {
            w.flow.restore(baseSnap);
            EvalResult memberRes =
                    evalBabbleCallableMember(
                            call,
                            calleeExpr,
                            calleeLabel,
                            calleeRef,
                            fn,
                            null,
                            receiverExpr,
                            recvRef,
                            isSuperSel,
                            isFieldFn,
                            args,
                            argExprs,
                            argLabels,
                            argRefs,
                            resType);
            ValueRef memberOut = memberRes.ref();
            Capability branchCap = memberRes.cap();
            combinedCap =
                    EffectEscapeRules.joinBranchCap(
                            combinedCap, branchCap, fn.result(), resType, w);
            combinedOut = combinedOut.isEmpty() ? memberOut : ValueRef.join(combinedOut, memberOut);
            FlowSnapshot postMember = w.flow.snapshot();
            mergedSnap =
                    mergedSnap == null
                            ? postMember
                            : FlowSnapshot.join(mergedSnap, postMember, false);
        }
        if (mergedSnap != null) {
            w.flow.restore(mergedSnap);
        }
        return EvalResult.of(
                combinedOut, combinedCap != null ? combinedCap : Capability.CONST_BORROWED);
    }

    private EvalResult tryEvalJoinedBabbleUnion(
            TypedExpr call,
            TypedExpr calleeExpr,
            String calleeLabel,
            ValueRef calleeRef,
            List<FunctionType> fns,
            TypedExpr receiverExpr,
            ValueRef recvRef,
            boolean isSuperSel,
            boolean isFieldFunctionCall,
            List<TypedExpr.CallArg> args,
            TypedExpr[] argExprs,
            String[] argLabels,
            ValueRef[] argRefs,
            Type resType) {
        boolean isMethodCall =
                (receiverExpr != null && !isFieldFunctionCall)
                        || calleeExpr instanceof TypedExpr.SuperRef
                        || isSuperSel;
        if (isFieldFunctionCall && receiverExpr != null) {
            recordFieldFunctionReceiverRead(call, calleeExpr, receiverExpr, recvRef);
        }
        CallContract joinedContract = null;
        List<CallTransfer.CallArg> joinedArgs = null;
        Map<Integer, List<CallTransfer.CallbackCandidate>> joinedOmitted = new HashMap<>();
        boolean lexicallyEnclosed = true;
        for (FunctionType fn : fns) {
            BabbleCallContracts.ResolvedBabbleTarget target =
                    contracts.resolveBabbleCallTarget(
                            call, fn, calleeExpr, receiverExpr, args, argRefs);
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
                            targetCid,
                            fn.parameters());
            List<CallTransfer.CallArg> memberArgs =
                    contracts.buildBabbleArgs(
                            call,
                            fn.parameters(),
                            fn.forwardedEffectParams(),
                            parametricSymbolic ? symbolic : null,
                            args,
                            argExprs,
                            argLabels,
                            argRefs,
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
                                        a.rawRef(),
                                        ValueRef.join(a.effectiveRef(), b.effectiveRef()),
                                        a.copiedSpread() && b.copiedSpread(),
                                        a.mutableCopiedSpread() || b.mutableCopiedSpread(),
                                        a.directThis(),
                                        org.babblelang.analysis.model.Capability.join(
                                                a.capability(), b.capability()),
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
        ValueRef effectiveRecvRef = isSuperSel ? ValueRef.THIS : recvRef;
        Type recvType =
                isMethodCall
                        ? (receiverExpr != null ? w.effectiveType(receiverExpr) : Type.ANY)
                        : null;
        Capability recvCap =
                isMethodCall
                        ? (receiverExpr != null ? w.capOf(receiverExpr) : w.thisCap)
                        : Capability.CONST_BORROWED;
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
                        recvCap,
                        effectiveRecvRef,
                        calleeRef != null ? calleeRef : ValueRef.EMPTY,
                        lexicallyEnclosed,
                        joinedArgs,
                        joinedOmitted);
        ValueRef out = CallTransfer.apply(joinedContract, input, w.state, w);
        Capability joinedRetCap = null;
        for (FunctionType fn : fns) {
            BabbleCallContracts.ResolvedBabbleTarget t =
                    contracts.resolveBabbleCallTarget(
                            call, fn, calleeExpr, receiverExpr, args, argRefs);
            Capability c =
                    resolveBabbleReturnCap(
                            call, fn, t.summary(), resType, isMethodCall, recvCap, recvType);
            joinedRetCap =
                    EffectEscapeRules.joinBranchCap(joinedRetCap, c, fn.result(), resType, w);
        }
        return EvalResult.of(out, joinedRetCap != null ? joinedRetCap : Capability.CONST_BORROWED);
    }

    private boolean isFunctionFieldAccess(Type recvType, String memberName) {
        if (recvType == null || memberName == null) {
            return false;
        }
        boolean foundField = false;
        for (Type m : Type.membersOf(Type.withoutNull(recvType))) {
            if (m instanceof InstanceType inst) {
                TypeDescriptor.Member mem = ec.host.findMember(inst.descriptor(), memberName);
                if (mem != null) {
                    if (mem.isMethod() || (inst.descriptor().isInterface() && !mem.isMutable())) {
                        return false;
                    }
                    foundField = true;
                }
            }
        }
        return foundField;
    }

    private void recordFieldFunctionReceiverRead(
            TypedExpr call, TypedExpr calleeExpr, TypedExpr receiverExpr, ValueRef recvRef) {
        String fieldName =
                call instanceof TypedExpr.CallMethod cm
                        ? cm.methodName()
                        : (calleeExpr != null
                                ? selectorMemberName(unwrapParensAndTypeApply(calleeExpr))
                                : null);
        boolean directThisFieldFn =
                fieldName != null && InitEffectAnalyzer.isDirectThisExpr(receiverExpr);
        if (directThisFieldFn && !w.flow.constructingSelf) {
            w.accum.recordThisFieldRead(fieldName);
        }
        EffectEscapeRules.recordTargetRead(
                w.state,
                recvRef,
                w.effectiveType(receiverExpr),
                w.capOf(receiverExpr),
                directThisFieldFn,
                w);
    }

    private EvalResult evalBabbleCallableMember(
            TypedExpr call,
            TypedExpr calleeExpr,
            String calleeLabel,
            ValueRef calleeRef,
            FunctionType fn,
            LoweringTargets.SpreadAdapt[] explicitAdapts,
            TypedExpr receiverExpr,
            ValueRef recvRef,
            boolean isSuperSel,
            boolean isFieldFunctionCall,
            List<TypedExpr.CallArg> args,
            TypedExpr[] argExprs,
            String[] argLabels,
            ValueRef[] argRefs,
            Type resType) {
        BabbleCallContracts.ResolvedBabbleTarget target =
                contracts.resolveBabbleCallTarget(
                        call, fn, calleeExpr, receiverExpr, args, argRefs);
        CallableSummary summary = target.summary();
        SymbolicEffectSummary symbolic = target.symbolic();
        boolean isMethodCall =
                (receiverExpr != null && !isFieldFunctionCall)
                        || calleeExpr instanceof TypedExpr.SuperRef
                        || isSuperSel;
        if (isFieldFunctionCall && receiverExpr != null) {
            recordFieldFunctionReceiverRead(call, calleeExpr, receiverExpr, recvRef);
        }
        ValueRef effectiveRecvRef = isSuperSel ? ValueRef.THIS : recvRef;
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
                        targetCid,
                        fn.parameters());
        List<CallTransfer.CallArg> callArgs =
                contracts.buildBabbleArgs(
                        call,
                        fn.parameters(),
                        fn.forwardedEffectParams(),
                        parametricSymbolic ? symbolic : null,
                        args,
                        argExprs,
                        argLabels,
                        argRefs,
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
        Capability recvCap =
                isMethodCall
                        ? (receiverExpr != null ? w.capOf(receiverExpr) : w.thisCap)
                        : Capability.CONST_BORROWED;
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
                        recvCap,
                        effectiveRecvRef,
                        calleeRef != null ? calleeRef : ValueRef.EMPTY,
                        lexicallyEnclosed,
                        callArgs,
                        omittedDefaults);
        contracts.checkOmittedDefaultExclusivity(call, contract, targetCid, args, callArgs, input);
        ValueRef out = CallTransfer.apply(contract, input, w.state, w);
        Capability retCap =
                resolveBabbleReturnCap(call, fn, summary, resType, isMethodCall, recvCap, recvType);
        if (target.invokedCbParamIdx() >= 0) {
            ValueRef cbRef =
                    w.symbolic.freshCallbackReturnRef(
                            w.flow,
                            target.invokedCbParamIdx(),
                            fn.effects().uniqueResult(),
                            ec.javaResolver.isDeeplyImmutable(resType));
            return EvalResult.of(cbRef, retCap);
        }
        return EvalResult.of(out, retCap);
    }

    private EvalResult evalDelegatingThisCall(
            TypedExpr.CallBabble cc,
            int ctorIdx,
            String calleeLabel,
            List<TypedExpr.CallArg> args,
            TypedExpr[] argExprs,
            String[] argLabels,
            ValueRef[] argRefs) {
        TypedTypeDecl td = w.ownerTypeDecl;
        if (td == null && cc.ownerTypeDeclId() > 0) {
            td = w.tree.typeDecl(cc.ownerTypeDeclId());
        }
        TypeDescriptor node = td != null ? td.typeDescriptor() : null;
        if (node != null) {
            CallableSummary cs = ec.constructorSummary(node, ctorIdx);
            if (cs != null) {
                if (!cs.effects().borrowThis()) {
                    w.accum.borrowThis = false;
                }
                List<CallableParam> cParams = ec.host.constructorParameters(node, ctorIdx);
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
                                    argRefs[i], w.effectiveType(argExprs[i]), argExprs[i])) {
                        w.accum.ctorStoredParams.or(w.flow.heap.exposes(argRefs[i]).params());
                    } else if (pIdx >= 0 && cs.returnParams().get(pIdx)) {
                        w.accum.returnParams.or(w.flow.heap.exposes(argRefs[i]).params());
                    }
                }
                Set<Integer> forwarded = contracts.constructorForwardedParams(td, ctorIdx);
                CallContract contract =
                        contracts.buildConstructorContract(
                                cs, forwarded, CallContract.ReturnRecipe.IMMUTABLE);
                List<CallTransfer.CallArg> callArgs =
                        contracts.buildBabbleArgs(
                                cc, cParams, forwarded, null, args, argExprs, argLabels, argRefs,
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
                                ValueRef.EMPTY,
                                ValueRef.EMPTY,
                                false,
                                callArgs,
                                contracts.buildOmittedCallbackDefaults(
                                        cParams, forwarded, callArgs));
                CallTransfer.apply(contract, input, w.state, w);
            }
        }
        return EvalResult.EMPTY_CONST_SHARED;
    }

    private EvalResult evalClassConstructorCall(
            TypeDescriptor node,
            int ctorIdx,
            TypedExpr call,
            String calleeLabel,
            List<TypedExpr.CallArg> args,
            TypedExpr[] argExprs,
            String[] argLabels,
            ValueRef[] argRefs,
            Type resType) {
        CallableSummary cs = ec.constructorSummary(node, ctorIdx);
        boolean imm = ec.javaResolver.isDeeplyImmutable(resType);
        boolean ctorHermetic = cs != null && cs.effects().isHermetic();
        boolean ctorFresh = ctorHermetic && cs.effects().borrowThis();
        ValueRef ctorRef =
                (imm && ctorFresh)
                        ? ValueRef.EMPTY
                        : (ctorFresh
                                ? w.flow.allocate(call.nodeId(), Ownership.UNIQUE, null)
                                : ValueRef.EXTERNAL);
        if (resType instanceof InstanceType inst
                && !ctorRef.isEmpty()
                && !ctorRef.equals(ValueRef.EXTERNAL)) {
            ec.constructedBabbleInstances.put(call.nodeId(), inst);
        }
        if (!ctorRef.isEmpty()
                && !ctorRef.equals(ValueRef.EXTERNAL)
                && !node.allOpenCollectionSpecs().isEmpty()) {
            // User open-collection get(0) and get(1) are not guaranteed disjoint slots (BIP106-D5).
            ValueRef openSlot =
                    w.flow.allocate(w.flow.syntheticSiteId(call), Ownership.UNIQUE, null);
            w.flow.heap = w.flow.heap.writeField(ctorRef, "$open", openSlot, true, false, Set.of());
        }
        TypedTypeDecl clsDecl = w.tree.typeDeclByNodeId(node.id);
        if (clsDecl != null && !clsDecl.capturedBindings().isEmpty()) {
            ValueRef clsCaptured =
                    InitEffectAnalyzer.collectCapturedRef(
                            ec, w, clsDecl.capturedBindings(), 0, clsDecl, "captured class", call);
            if (!clsCaptured.isEmpty()) {
                if (ctorRef.isEmpty()) {
                    ctorRef = w.flow.allocate(call.nodeId(), Ownership.LOCAL_FRESH, null);
                }
                w.flow.heap =
                        w.flow.heap.writeElement(
                                ctorRef, null, clsCaptured, false, w.pinnedNodesAt(call));
            }
        }
        if (cs != null) {
            List<CallableParam> cParams =
                    BabbleCallContracts.substituteGenericCtorParams(
                            ec.host.constructorParameters(node, ctorIdx), node, resType);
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
                Type argType = w.effectiveType(argExprs[i]);
                boolean unattachedUnique =
                        w.isUnattachedUniqueOrImmutable(argRefs[i], argType, argExprs[i]);
                if (!imm
                        && !argRefs[i].isEmpty()
                        && !w.capOf(argExprs[i]).guaranteesDeepImmutability()
                        && (storedInSelf || !borrowed || uniqueP)) {
                    if (!uniqueP
                            && !unattachedUnique
                            && argRefs[i].sourceBinding() != null
                            && w.flow.heap.isOwnedShell(argRefs[i])) {
                        EffectEscapeRules.demoteToShared(w.state, argRefs[i]);
                    }
                    boolean fieldUnique = uniqueP || unattachedUnique;
                    if (directPrimaryFields && pIdx >= 0 && pIdx < cParams.size()) {
                        String fieldName = cParams.get(pIdx).name();
                        w.flow.heap =
                                w.flow.heap.writeField(
                                        ctorRef,
                                        fieldName,
                                        argRefs[i],
                                        fieldUnique,
                                        false,
                                        Set.of());
                    } else if (!uniqueP && !unattachedUnique) {
                        w.flow.heap =
                                w.flow.heap.writeElement(
                                        ctorRef, null, argRefs[i], false, Set.of());
                    }
                } else if (!imm
                        && !argRefs[i].isEmpty()
                        && pIdx >= 0
                        && cs.returnParams().get(pIdx)
                        && !w.capOf(argExprs[i]).guaranteesDeepImmutability()) {
                    // The instance keeps the argument, as a closure keeps what it captures.
                    w.flow.heap =
                            w.flow.heap.writeElement(
                                    ctorRef, null, argRefs[i], false, w.pinnedNodesAt(call));
                }
            }
            Set<Integer> forwarded = contracts.constructorForwardedParams(clsDecl, ctorIdx);
            CallContract contract =
                    contracts.buildConstructorContract(
                            cs,
                            forwarded,
                            CallContract.ReturnRecipe.IMMUTABLE,
                            node,
                            cParams,
                            resType);
            List<CallTransfer.CallArg> callArgs =
                    contracts.buildBabbleArgs(
                            call, cParams, forwarded, null, args, argExprs, argLabels, argRefs,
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
                            ValueRef.EMPTY,
                            ValueRef.EMPTY,
                            false,
                            callArgs,
                            contracts.buildOmittedCallbackDefaults(cParams, forwarded, callArgs));
            CallTransfer.apply(contract, input, w.state, w);
        }
        if (call instanceof TypedExpr.NewBabble nb && !nb.runtimeWhereChecks().isEmpty()) {
            w.accum.nothrow = false;
            w.flow.recordActiveTryUnwinds();
        }
        return EvalResult.of(
                ctorRef, computeCtorCapability(node, clsDecl, resType, imm, ctorFresh));
    }

    Capability resolveBabbleReturnCap(
            TypedExpr call,
            FunctionType fn,
            CallableSummary summary,
            Type resType,
            boolean isMethodCall,
            Capability recvCap,
            Type recvType) {
        if (resType == null
                || resType == Type.ERROR
                || ec.javaResolver.isDeeplyImmutable(resType)) {
            return Capability.CONST_SHARED;
        }
        // BIP053-D11: method on generic InstanceType returning bare class TypeVar T adapts
        // cap(this) ▷ cap(T).
        if (isMethodCall
                && recvType != null
                && call instanceof TypedExpr.CallMethod cm
                && cm.methodName() != null) {
            Capability adapted = adaptGenericMethodReturn(recvType, recvCap, cm.methodName());
            if (adapted != null) {
                return adapted;
            }
        }
        if (summary != null && summary.returnCapability() != null) {
            // For explicitly annotated functions, fn.returnCapability() matches declared cap;
            // for unannotated functions, summary.returnCapability() holds the inferred return cap.
            int cid =
                    (call instanceof TypedExpr.CallBabble cb && cb.targetCallableId() > 0)
                            ? cb.targetCallableId()
                            : (fn != null ? w.tree.typingFacts().functionLiteralId(fn) : 0);
            TypedCallable tc = cid > 0 ? w.tree.callable(cid) : null;
            if (tc != null && tc.declaredReturnType() == null) {
                return summary.returnCapability();
            }
        }
        if (fn != null && fn.returnCapability() != null) {
            return fn.returnCapability();
        }
        return summary != null && summary.returnCapability() != null
                ? summary.returnCapability()
                : Capability.CONST_BORROWED;
    }

    private Capability adaptGenericMethodReturn(
            Type recvType, Capability recvCap, String methodName) {
        Capability joined = null;
        for (Type m : Type.membersOf(Type.withoutNull(recvType))) {
            if (m instanceof InstanceType inst && !inst.typeArguments().isEmpty()) {
                TypeDescriptor.Member mem = ec.host.findMember(inst.descriptor(), methodName);
                if (mem == null) {
                    continue;
                }
                Type rawMemberType = ec.host.memberType(inst.descriptor(), mem);
                if (rawMemberType instanceof FunctionType rawFn
                        && (rawFn.returnCapability() == Capability.CONST_BORROWED
                                || rawFn.returnCapability() == Capability.CONST_SHARED)) {
                    Type baseRet = Type.withoutNull(rawFn.result());
                    if (baseRet instanceof TypeVar tv) {
                        int idx = inst.descriptor().typeParameters.indexOf(tv.name());
                        if (idx >= 0 && idx < inst.typeArgCapabilities().size()) {
                            Capability adapted =
                                    Capability.adapt(recvCap, inst.typeArgCapabilities().get(idx));
                            joined = joined == null ? adapted : Capability.join(joined, adapted);
                        }
                    }
                }
            }
        }
        return joined;
    }

    private Capability computeCtorCapability(
            TypeDescriptor node,
            TypedTypeDecl clsDecl,
            Type resType,
            boolean imm,
            boolean ctorFresh) {
        if (imm) {
            return ctorFresh ? Capability.CONST_UNIQUE : Capability.CONST_SHARED;
        }
        boolean capturesBorrowed = false;
        boolean capturesMutOrVar = false;
        if (clsDecl != null) {
            List<BindingId> allCaps = new ArrayList<>(clsDecl.capturedBindings());
            for (TypedCallable m : clsDecl.methods()) {
                allCaps.addAll(m.capturedBindings());
            }
            for (BindingId bid : allCaps) {
                org.babblelang.analysis.typed.BindingInfo bi = w.tree.bindingInfo(bid);
                if (bi != null && bi.isVar()) {
                    capturesMutOrVar = true;
                }
                Capability cap = InitEffectAnalyzer.resolveBindingCap(w, bid);
                if (cap != null) {
                    if (cap.isBorrowed()) {
                        capturesBorrowed = true;
                    }
                    if (cap.isMut()) {
                        capturesMutOrVar = true;
                    }
                }
            }
        }
        boolean hasMutField = false;
        if (resType instanceof InstanceType resInst) {
            for (Capability c : resInst.typeArgCapabilities()) {
                if (c.isMut()) {
                    hasMutField = true;
                    break;
                }
            }
        }
        if (node != null && !hasMutField) {
            for (TypeDescriptor.Member mem : node.members.values()) {
                if (!mem.isMethod() && (mem.isMutable() || mem.capability.isMut())) {
                    hasMutField = true;
                    break;
                }
                if (mem.isMethod()) {
                    Type mt = ec.host.memberType(node, mem);
                    if (mt instanceof FunctionType tf && tf.effects().mutThis()) {
                        hasMutField = true;
                        break;
                    }
                    if (mt instanceof Type.Overloaded ov
                            && ov.alternatives().stream().anyMatch(f -> f.effects().mutThis())) {
                        hasMutField = true;
                        break;
                    }
                }
            }
        }
        boolean isMut = hasMutField || capturesMutOrVar;
        Capability.Mutability mut = isMut ? Capability.Mutability.MUT : Capability.Mutability.CONST;
        Capability.Ownership own =
                capturesBorrowed
                        ? Capability.Ownership.BORROWED
                        : ((ctorFresh && !capturesMutOrVar)
                                ? Capability.Ownership.UNIQUE
                                : Capability.Ownership.SHARED);
        return Capability.of(mut, own);
    }

    boolean isForwardedParamExpr(TypedExpr expr) {
        return contracts.isForwardedParamExpr(expr);
    }
}
