package org.babblelang.analysis;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.AliasHeap.NodeId;
import org.babblelang.analysis.AliasHeap.ValueRef;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.effects.Effect;
import org.babblelang.runtime.jvm.JavaTypes;

/**
 * AST-free, reflection-aware adapter lowering Java methods, constructors, and functional interface
 * SAM wrappers into {@link CallContract} + {@link CallTransfer.CallSiteInput} bundles for {@link
 * CallTransfer#apply} ({@code BIP052-D1}, {@code BIP052-I3}, {@code BIP053-I1}).
 */
final class JavaCallLowering {
    private static final java.util.Set<String> HASH_ORDER_METHODS =
            java.util.Set.of(
                    "iterator",
                    "keySet",
                    "values",
                    "entrySet",
                    "forEach",
                    "toArray",
                    "stream",
                    "parallelStream",
                    "spliterator",
                    "keys",
                    "elements");

    private JavaCallLowering() {}

    static boolean hasResolvedMethod(TypedExpr.CallJava cj) {
        return cj != null && cj.member() != null && cj.member().method() != null;
    }

    static EvalResult evalResolvedCollectionMethod(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            CallTargetResolver resolver,
            TypedExpr.CallCollection call,
            String calleeLabel,
            Method m,
            boolean varArgs,
            boolean opaqueSlotStore,
            TypedExpr receiverExpr,
            ValueRef recvRef,
            TypedExpr[] argExprs,
            String[] argLabels,
            ValueRef[] argRefs,
            Type resType) {
        JavaCallProfile profile =
                ec.javaResolver.resolveJavaMethodProfile(m.getDeclaringClass(), m.getName(), m);
        return applyJavaCall(
                ec,
                w,
                resolver,
                call,
                calleeLabel,
                profile,
                m.getDeclaringClass(),
                m.getName(),
                m.getParameterTypes(),
                m.getGenericParameterTypes(),
                m.getGenericReturnType(),
                varArgs,
                opaqueSlotStore && profile.shallow(),
                receiverExpr,
                recvRef,
                ValueRef.EMPTY,
                argExprs,
                argLabels,
                argRefs,
                resType);
    }

    static EvalResult tryEvalJavaCall(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            CallTargetResolver resolver,
            TypedExpr call,
            String calleeLabel,
            Type calleeType,
            TypedExpr receiverExpr,
            ValueRef recvRef,
            ValueRef calleeRef,
            TypedExpr[] argExprs,
            String[] argLabels,
            ValueRef[] argRefs,
            Type resType) {
        if (call instanceof TypedExpr.CallJava cj && cj.member() != null) {
            if (cj.member().method() != null) {
                return evalResolvedMethod(
                        ec,
                        w,
                        resolver,
                        cj,
                        calleeLabel,
                        calleeType,
                        cj.member().method(),
                        cj.isVarArgs(),
                        receiverExpr,
                        recvRef,
                        calleeRef,
                        argExprs,
                        argLabels,
                        argRefs,
                        resType);
            }
            if (cj.member().constructor() != null) {
                return evalResolvedConstructor(
                        ec,
                        w,
                        resolver,
                        cj,
                        calleeLabel,
                        cj.member().constructor(),
                        cj.isVarArgs(),
                        argExprs,
                        argLabels,
                        argRefs,
                        resType);
            }
        }
        if (calleeType instanceof Type.JavaMethod jm) {
            return evalDynamicMethod(
                    ec,
                    w,
                    resolver,
                    call,
                    calleeLabel,
                    jm,
                    receiverExpr,
                    recvRef,
                    calleeRef,
                    argExprs,
                    argLabels,
                    argRefs,
                    resType);
        }
        if (calleeType instanceof Type.JavaClassValue jcv) {
            return evalClassValueCall(
                    ec, w, resolver, call, calleeLabel, jcv, argExprs, argLabels, argRefs, resType);
        }
        return null;
    }

    static EvalResult evalResolvedMethod(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            CallTargetResolver resolver,
            TypedExpr call,
            String calleeLabel,
            Type calleeType,
            Method rm,
            boolean varArgs,
            TypedExpr receiverExpr,
            ValueRef recvRef,
            ValueRef calleeRef,
            TypedExpr[] argExprs,
            String[] argLabels,
            ValueRef[] argRefs,
            Type resType) {
        JavaCallProfile profile =
                ec.javaResolver.resolveJavaMethodProfile(rm.getDeclaringClass(), rm.getName(), rm);
        TypedExpr instanceRecv = Modifier.isStatic(rm.getModifiers()) ? null : receiverExpr;
        return applyJavaCall(
                ec,
                w,
                resolver,
                call,
                calleeLabel,
                calleeType,
                profile,
                rm.getDeclaringClass(),
                rm.getName(),
                rm.getParameterTypes(),
                rm.getGenericParameterTypes(),
                rm.getGenericReturnType(),
                varArgs,
                false,
                instanceRecv,
                recvRef,
                calleeRef,
                argExprs,
                argLabels,
                argRefs,
                resType);
    }

    static EvalResult evalDynamicMethod(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            CallTargetResolver resolver,
            TypedExpr call,
            String calleeLabel,
            Type.JavaMethod jm,
            TypedExpr receiverExpr,
            ValueRef recvRef,
            ValueRef calleeRef,
            TypedExpr[] argExprs,
            String[] argLabels,
            ValueRef[] argRefs,
            Type resType) {
        JavaCallProfile profile =
                ec.javaResolver.resolveJavaMethodProfile(jm.owner(), jm.name(), null);
        Class<?>[] samTypes = findOverloadSamTypes(jm.owner(), jm.name(), argExprs.length);
        boolean isClassRecv =
                receiverExpr != null && receiverExpr.type() instanceof Type.JavaClassValue;
        java.lang.reflect.Type genericRet = null;
        if (jm.typeArgCapabilities() != null && !jm.typeArgCapabilities().isEmpty()) {
            for (Method m : org.babblelang.runtime.jvm.JavaTypes.methods(jm.owner(), jm.name())) {
                if (m.getParameterCount() == argExprs.length
                        && m.getGenericReturnType() instanceof java.lang.reflect.TypeVariable<?>) {
                    genericRet = m.getGenericReturnType();
                    break;
                }
            }
        }
        return applyJavaCall(
                ec,
                w,
                resolver,
                call,
                calleeLabel,
                jm,
                profile,
                jm.owner(),
                jm.name(),
                samTypes,
                samTypes,
                genericRet,
                false,
                false,
                isClassRecv ? null : receiverExpr,
                recvRef,
                calleeRef,
                argExprs,
                argLabels,
                argRefs,
                resType);
    }

    static EvalResult evalResolvedConstructor(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            CallTargetResolver resolver,
            TypedExpr call,
            String calleeLabel,
            Constructor<?> rc,
            boolean varArgs,
            TypedExpr[] argExprs,
            String[] argLabels,
            ValueRef[] argRefs,
            Type resType) {
        JavaCallProfile profile =
                ec.javaResolver.resolveJavaConstructorProfile(rc.getDeclaringClass(), rc);
        return applyJavaCall(
                ec,
                w,
                resolver,
                call,
                calleeLabel,
                profile,
                rc.getDeclaringClass(),
                "<init>",
                rc.getParameterTypes(),
                rc.getGenericParameterTypes(),
                null,
                varArgs,
                false,
                null,
                ValueRef.EMPTY,
                ValueRef.EMPTY,
                argExprs,
                argLabels,
                argRefs,
                resType);
    }

    static EvalResult evalClassValueCall(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            CallTargetResolver resolver,
            TypedExpr call,
            String calleeLabel,
            Type.JavaClassValue jcv,
            TypedExpr[] argExprs,
            String[] argLabels,
            ValueRef[] argRefs,
            Type resType) {
        if (jcv.type().isInterface()
                && argExprs.length == 1
                && JavaTypes.isFunctionalInterface(jcv.type())) {
            CallContract.RetainedContract rc =
                    resolveRetainedContract(ec, jcv.type(), "<init>", resType);
            if (rc != null) {
                Type argType = w.effectiveType(argExprs[0]);
                List<CallTransfer.CallbackCandidate> candidates =
                        buildRetainedCandidates(ec, argType, jcv.type());
                CallContract contract =
                        new CallContract(
                                EffectSet.ofInferred(
                                        EnumSet.of(
                                                Effect.PURE,
                                                Effect.HERMETIC,
                                                Effect.DETERMINISTIC,
                                                Effect.NOTHROW),
                                        false,
                                        true,
                                        false,
                                        true),
                                false,
                                true,
                                false,
                                true,
                                Set.of(),
                                Set.of(),
                                null,
                                new CallContract.SlotMode[] {
                                    CallContract.SlotMode.IMMUTABLE_BORROW
                                },
                                false,
                                List.of(
                                        new CallContract.CallbackClause(
                                                0,
                                                CallContract.CallbackInvocation.RETAINED,
                                                false,
                                                null,
                                                CallContract.CallbackReturnSink.DISCARDED,
                                                rc)),
                                CallContract.ReturnRecipe.IMMUTABLE,
                                false);
                CallTransfer.CallArg arg =
                        new CallTransfer.CallArg(
                                0,
                                "#0",
                                argLabels[0],
                                argExprs[0],
                                argType,
                                argRefs[0],
                                argRefs[0],
                                false,
                                false,
                                false,
                                w.capOf(argExprs[0]),
                                false,
                                -1,
                                candidates);
                CallTransfer.apply(
                        contract,
                        CallTransfer.CallSiteInput.receiverless(
                                call, calleeLabel, Type.NULL, ValueRef.EMPTY, List.of(arg)),
                        w.state,
                        w);
            }
            boolean deepImm = ec.javaResolver.isDeeplyImmutable(resType);
            if (deepImm) {
                return EvalResult.EMPTY_CONST_SHARED;
            }
            Capability samArgCap =
                    argExprs.length > 0 ? w.capOf(argExprs[0]) : Capability.CONST_SHARED;
            boolean samArgBorrowed =
                    samArgCap.isBorrowed()
                            && argRefs.length > 0
                            && InitEffectAnalyzer.hasBorrowedCaptureOrOwner(w, argRefs[0]);
            ValueRef fresh = w.flow.allocate(call.nodeId(), AliasHeap.Ownership.UNIQUE, null);
            if (!argRefs[0].isEmpty()) {
                w.flow.heap =
                        w.flow.heap.writeField(fresh, "$sam", argRefs[0], false, false, Set.of());
            }
            return EvalResult.of(
                    fresh, samArgBorrowed ? Capability.MUT_BORROWED : Capability.MUT_UNIQUE);
        }
        JavaCallProfile profile = ec.javaResolver.resolveJavaConstructorProfile(jcv.type(), null);
        return applyJavaCall(
                ec,
                w,
                resolver,
                call,
                calleeLabel,
                profile,
                jcv.type(),
                "<init>",
                null,
                null,
                null,
                false,
                false,
                null,
                ValueRef.EMPTY,
                ValueRef.EMPTY,
                argExprs,
                argLabels,
                argRefs,
                resType);
    }

    private static EvalResult applyJavaCall(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            CallTargetResolver resolver,
            TypedExpr call,
            String calleeLabel,
            JavaCallProfile profile,
            Class<?> owner,
            String methodName,
            Class<?>[] javaParamTypes,
            java.lang.reflect.Type[] genericParamTypes,
            java.lang.reflect.Type genericReturnType,
            boolean varArgs,
            boolean opaqueSlotStore,
            TypedExpr receiverExpr,
            ValueRef recvRef,
            ValueRef calleeRef,
            TypedExpr[] argExprs,
            String[] argLabels,
            ValueRef[] argRefs,
            Type resType) {
        return applyJavaCall(
                ec,
                w,
                resolver,
                call,
                calleeLabel,
                null,
                profile,
                owner,
                methodName,
                javaParamTypes,
                genericParamTypes,
                genericReturnType,
                varArgs,
                opaqueSlotStore,
                receiverExpr,
                recvRef,
                calleeRef,
                argExprs,
                argLabels,
                argRefs,
                resType);
    }

    private static EvalResult applyJavaCall(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            CallTargetResolver resolver,
            TypedExpr call,
            String calleeLabel,
            Type calleeType,
            JavaCallProfile profile,
            Class<?> owner,
            String methodName,
            Class<?>[] javaParamTypes,
            java.lang.reflect.Type[] genericParamTypes,
            java.lang.reflect.Type genericReturnType,
            boolean varArgs,
            boolean opaqueSlotStore,
            TypedExpr receiverExpr,
            ValueRef recvRef,
            ValueRef calleeRef,
            TypedExpr[] argExprs,
            String[] argLabels,
            ValueRef[] argRefs,
            Type resType) {
        if (resType == Type.ERROR) {
            return EvalResult.EMPTY_CONST_SHARED;
        }
        Type recvType = receiverExpr != null ? w.effectiveType(receiverExpr) : null;
        EffectSet effects = profile.effects();
        if (recvType != null
                && argExprs.length == 0
                && ("hashCode".equals(methodName) || "toString".equals(methodName))) {
            effects =
                    CallContract.joinEffects(
                            effects,
                            ec.javaResolver.containerElementsProfile(recvType, methodName));
        }
        Type unorderedKey =
                recvType != null ? ec.javaResolver.unorderedHashKeyType(recvType) : null;
        if (unorderedKey != null && HASH_ORDER_METHODS.contains(methodName)) {
            // These expose hash-bucket order, as a for loop over the container does (BIP032 J2).
            effects =
                    CallContract.joinEffects(
                            effects, ec.javaResolver.hashCodeProfile(unorderedKey));
        }
        effects = applyStringCharSequenceEffects(ec, w, owner, methodName, argExprs, effects);
        boolean throwsJavaError =
                !profile.effects().isNothrow()
                        && ec.javaResolver.throwsJavaError(owner, methodName, javaParamTypes);

        boolean borrowRecv = profile.borrowReceiver() || profile.effects().isPure();
        boolean recvCanEscape =
                !borrowRecv
                        && !(profile.purity().mutatesNothing()
                                && ec.javaResolver.isDeeplyImmutable(resType)
                                && (owner == null || !Throwable.class.isAssignableFrom(owner)));
        boolean effectiveBorrowRecv = !recvCanEscape;
        boolean topContractRecv = !profile.effects().isHermetic() && !effectiveBorrowRecv;
        CallContract.SlotMode recvMode =
                new CallContract.SlotMode(
                        profile.mutReceiver() || topContractRecv,
                        profile.shallow() && !topContractRecv,
                        effectiveBorrowRecv,
                        false,
                        profile.readsReceiver(),
                        (profile.mutReceiver() || topContractRecv) && !profile.shallow());
        if (profile.mutReceiver() && receiverExpr == null && !effects.mutThis()) {
            effects =
                    EffectSet.ofInferred(
                            EffectSet.copySet(effects.effects()),
                            true,
                            effects.borrowThis(),
                            effects.uniqueResult(),
                            effects.terminating());
        }

        CallContract.SlotMode[] effectiveParamModes = profile.paramModes().clone();
        if (!profile.effects().isHermetic()) {
            for (int k = 0; k < effectiveParamModes.length; k++) {
                CallContract.SlotMode origPm = effectiveParamModes[k];
                if (!origPm.borrow() && !origPm.mut() && !origPm.unique()) {
                    effectiveParamModes[k] = CallContract.SlotMode.UNKNOWN;
                }
            }
        }
        Map<java.lang.reflect.TypeVariable<?>, Capability> methodTvCaps =
                buildMethodTypeVarCapEnv(
                        w,
                        genericParamTypes,
                        genericReturnType,
                        effectiveParamModes,
                        argExprs,
                        resType);
        int fixed = varArgs && javaParamTypes != null ? javaParamTypes.length - 1 : -1;
        List<CallTransfer.CallArg> callArgs = new ArrayList<>(argExprs.length);
        List<CallContract.CallbackClause> callbacks = new ArrayList<>();
        for (int i = 0; i < argExprs.length; i++) {
            Type argType = w.effectiveType(argExprs[i]);
            int pIdx = varArgs && fixed >= 0 ? Math.min(i, fixed) : i;
            CallContract.SlotMode pm =
                    pIdx < effectiveParamModes.length
                            ? effectiveParamModes[pIdx]
                            : (!profile.effects().isHermetic()
                                    ? CallContract.SlotMode.UNKNOWN
                                    : CallContract.SlotMode.SHARED_READ);
            Class<?> samClass =
                    resolveJavaParamSamClass(
                            javaParamTypes, genericParamTypes, varArgs, fixed, i, pIdx);
            List<CallTransfer.CallbackCandidate> candidates = List.of();
            if (samClass != null) {
                boolean unforwardedEnclosingCalling =
                        isUnforwardedEnclosingCalling(w, resolver, argExprs[i]);
                if (unforwardedEnclosingCalling) {
                    candidates = List.of(CallTransfer.CallbackCandidate.UNKNOWN);
                } else {
                    candidates = buildSamCandidates(ec, w, argType, argRefs[i], samClass);
                }
                CallContract.RetainedContract rc =
                        !pm.borrow()
                                ? resolveRetainedContract(ec, owner, methodName, resType)
                                : null;
                CallContract.CallbackInvocation inv =
                        rc != null
                                ? CallContract.CallbackInvocation.SYNCHRONOUS_AND_RETAINED
                                : CallContract.CallbackInvocation.SYNCHRONOUS;
                boolean curatedCalling = profile.callingParams().contains(pIdx);
                Method samMethod = JavaTypes.functionalMethod(samClass);
                int samArity = samMethod != null ? samMethod.getParameterCount() : 0;
                CallContract.CallbackArgFlow argFlow = null;
                CallContract.CallbackReturnSink sink = CallContract.CallbackReturnSink.DISCARDED;
                boolean returnsNonPrim =
                        samMethod != null
                                && samMethod.getReturnType() != void.class
                                && !samMethod.getReturnType().isPrimitive();
                if (curatedCalling) {
                    if (samArity > 0) {
                        argFlow = CallContract.CallbackArgFlow.recvElements(samArity);
                    }
                    if (profile.storesCallback()
                            || (receiverExpr != null && recvMode.mut() && returnsNonPrim)) {
                        sink = CallContract.CallbackReturnSink.STORED_INTO_RECEIVER;
                    }
                } else {
                    if (receiverExpr != null && recvMode.mut() && returnsNonPrim) {
                        sink = CallContract.CallbackReturnSink.STORED_INTO_RECEIVER;
                    } else if (!pm.borrow()) {
                        sink = CallContract.CallbackReturnSink.ESCAPED;
                    }
                    if (anyCandidateHasMutParam(candidates)) {
                        if (receiverExpr != null && samArity > 0) {
                            argFlow = CallContract.CallbackArgFlow.recvElements(samArity);
                        } else if (receiverExpr == null) {
                            effects = CallContract.joinEffects(effects, EffectSet.IO_DECLARED);
                        }
                    }
                }
                if (sink == CallContract.CallbackReturnSink.STORED_INTO_RECEIVER
                        && recvType != null
                        && genericParamTypes != null
                        && pIdx < genericParamTypes.length
                        && samMethod != null) {
                    checkStoredCallbackReturnCapability(
                            ec,
                            w,
                            recvType,
                            samMethod,
                            genericParamTypes[pIdx],
                            argType,
                            argExprs[i]);
                }
                callbacks.add(new CallContract.CallbackClause(pIdx, inv, false, argFlow, sink, rc));
            }
            Capability argCap = w.capOf(argExprs[i]);
            Capability expectedCap;
            if (samClass != null && isSamCallableArg(argType, ec)) {
                expectedCap =
                        pm.borrow()
                                ? (argCap.isMut()
                                        ? Capability.MUT_BORROWED
                                        : Capability.CONST_BORROWED)
                                : (argCap.isMut()
                                        ? Capability.MUT_SHARED
                                        : Capability.CONST_SHARED);
            } else {
                // A constructor has no receiver: its class type variables take the capabilities
                // of the type arguments of the instance it builds (BIP032 round 28).
                Type tvHost =
                        recvType != null
                                ? recvType
                                : ("<init>".equals(methodName) ? resType : null);
                java.lang.reflect.Type gpt =
                        genericParamTypes != null && pIdx < genericParamTypes.length
                                ? genericParamTypes[pIdx]
                                : null;
                expectedCap =
                        !pm.borrow() && gpt != null && tvHost != null
                                ? resolveJavaReceiverTypeVarCap(tvHost, gpt)
                                : null;
                // A constructor copying a const container instead yields a const instance
                // (computeJavaCallReturnCap), as java.util.ArrayList(freeze(xs)) does.
                if (recvType != null
                        && gpt != null
                        && copiesConstElementsIntoMutHost(ec, recvType, gpt, argType, argCap)) {
                    w.report(
                            "Cannot copy the elements of a "
                                    + argCap.display()
                                    + " container into a container of mut elements",
                            argExprs[i]);
                }
                if (expectedCap == null
                        && !methodTvCaps.isEmpty()
                        && genericParamTypes != null
                        && pIdx < genericParamTypes.length) {
                    java.lang.reflect.Type gp = genericParamTypes[pIdx];
                    if (varArgs
                            && pIdx == fixed
                            && gp instanceof java.lang.reflect.GenericArrayType gat) {
                        gp = gat.getGenericComponentType();
                    }
                    expectedCap = JavaCapabilityEnv.capOf(gp, methodTvCaps);
                }
            }
            // A callee that only stores what its declared callbacks return (ParallelSupport's
            // fillArray) writes elements of the callbacks' checked types.
            boolean declaredMut =
                    profile.callingParams().isEmpty()
                            && pIdx < profile.paramModes().length
                            && profile.paramModes()[pIdx].mut();
            Type.Array uncheckedSink =
                    uncheckedArraySink(
                            argType,
                            declaredMut,
                            samClass,
                            javaParamTypes,
                            genericParamTypes,
                            pIdx);
            if (uncheckedSink != null) {
                w.report(
                        "Cannot pass "
                                + uncheckedSink
                                + " to a Java parameter that stores elements unchecked",
                        argExprs[i]);
            }
            if (isSpreadArg(call, argExprs[i])) {
                Capability elemExpected =
                        spreadTargetElementCap(
                                genericParamTypes,
                                pIdx,
                                recvType,
                                resType,
                                methodName,
                                methodTvCaps);
                Capability elemCap = spreadElementCap(ec, argType, argCap);
                if (elemExpected != null
                        && elemExpected.isMut()
                        && elemCap != null
                        && !elemCap.isMut()) {
                    w.report(
                            "Cannot pass "
                                    + elemCap.display()
                                    + " spread elements to "
                                    + elemExpected.display()
                                    + " parameter",
                            argExprs[i]);
                }
            }
            callArgs.add(
                    new CallTransfer.CallArg(
                            pIdx,
                            "#" + pIdx,
                            argLabels[i],
                            argExprs[i],
                            argType,
                            argRefs[i],
                            argRefs[i],
                            false,
                            false,
                            false,
                            argCap,
                            expectedCap,
                            false,
                            -1,
                            candidates));
        }

        CallContract.ReturnRecipe recipe =
                buildJavaReturnRecipe(
                        ec, profile, owner, methodName, receiverExpr != null, argExprs, resType);
        boolean hasCallCheck = w.tree.typingFacts().exprCallChecks().containsKey(call.nodeId());
        boolean keepFreshRecvOnEscape =
                profile.purity().mutatesNothing()
                        && (owner == null || !Throwable.class.isAssignableFrom(owner));
        CallContract contract =
                new CallContract(
                        effects,
                        throwsJavaError,
                        profile.explicitNothrow(),
                        hasCallCheck,
                        true,
                        Set.of(),
                        Set.of(),
                        recvMode,
                        effectiveParamModes,
                        varArgs,
                        callbacks,
                        recipe,
                        false,
                        keepFreshRecvOnEscape,
                        opaqueSlotStore);
        Capability recvCap =
                receiverExpr != null ? w.capOf(receiverExpr) : Capability.CONST_BORROWED;
        CallTransfer.CallSiteInput input =
                new CallTransfer.CallSiteInput(
                        call,
                        calleeLabel,
                        methodName,
                        resType,
                        receiverExpr != null,
                        false,
                        receiverExpr,
                        receiverExpr != null ? w.tree.exprLabel(receiverExpr) : null,
                        recvType,
                        recvCap,
                        recvRef,
                        calleeRef != null ? calleeRef : ValueRef.EMPTY,
                        false,
                        callArgs,
                        Map.of());
        ValueRef out = CallTransfer.apply(contract, input, w.state, w);
        boolean capHasReceiver = receiverExpr != null;
        Type capRecvType = recvType;
        Capability capRecvCap = recvCap;
        ValueRef capRecvRef = recvRef;
        if (!capHasReceiver
                && calleeType instanceof Type.JavaMethod jm
                && !jm.typeArgCapabilities().isEmpty()) {
            capHasReceiver = true;
            capRecvType =
                    new Type.JavaInstance(jm.owner(), jm.typeArguments(), jm.typeArgCapabilities());
            capRecvCap = Capability.CONST_SHARED;
            if (calleeRef != null && !calleeRef.isEmpty()) {
                CaptureInfo ci = w.flow.heap.captureOf(calleeRef);
                if (ci != null && !ci.slots().isEmpty()) {
                    CaptureInfo.CapturedSlot slot = ci.slots().iterator().next();
                    if (slot.capability() != null) {
                        capRecvCap = slot.capability();
                    }
                    capRecvRef = ValueRef.of(AliasHeap.resolveCapturedSlotNodes(slot, w.flow.env));
                }
            }
        }
        Capability retCap =
                computeJavaCallReturnCap(
                        ec,
                        w,
                        profile,
                        methodName,
                        genericParamTypes,
                        effectiveParamModes,
                        genericReturnType,
                        capHasReceiver,
                        capRecvType,
                        capRecvCap,
                        capRecvRef,
                        argExprs,
                        resType);
        if (retCap.guaranteesDeepImmutability()
                && !out.isEmpty()
                && w.flow.heap.captureOf(out) == null) {
            Set<AliasHeap.NodeId> exclude =
                    (capHasReceiver && !capRecvCap.guaranteesDeepImmutability() && recvRef != null)
                            ? recvRef.nodes()
                            : Set.of();
            w.flow.heap = w.flow.heap.markFrozen(out.nodes(), exclude);
        }
        return EvalResult.of(out, retCap);
    }

    private static Map<java.lang.reflect.TypeVariable<?>, Capability> buildMethodTypeVarCapEnv(
            CoreEffectAnalyzer w,
            java.lang.reflect.Type[] genericParamTypes,
            java.lang.reflect.Type genericReturnType,
            CallContract.SlotMode[] effectiveParamModes,
            TypedExpr[] argExprs,
            Type resType) {
        Map<java.lang.reflect.TypeVariable<?>, Capability> map = new HashMap<>();
        if (genericReturnType instanceof java.lang.reflect.ParameterizedType pt) {
            Map<java.lang.reflect.TypeVariable<?>, Capability> resEnv =
                    JavaCapabilityEnv.buildForBabbleType(resType);
            if (!resEnv.isEmpty()) {
                Class<?> raw = (Class<?>) pt.getRawType();
                java.lang.reflect.TypeVariable<?>[] rawParams = raw.getTypeParameters();
                java.lang.reflect.Type[] ptArgs = pt.getActualTypeArguments();
                for (int k = 0; k < Math.min(rawParams.length, ptArgs.length); k++) {
                    java.lang.reflect.TypeVariable<?> tv =
                            JavaCapabilityEnv.unwrapTypeVar(ptArgs[k]);
                    if (tv != null && !(tv.getGenericDeclaration() instanceof Class<?>)) {
                        Capability c = resEnv.get(rawParams[k]);
                        if (c != null) {
                            map.put(tv, c);
                        }
                    }
                }
            }
        }
        if (genericParamTypes != null) {
            for (int j = 0; j < Math.min(genericParamTypes.length, argExprs.length); j++) {
                if (!(genericParamTypes[j] instanceof java.lang.reflect.ParameterizedType pt)) {
                    continue;
                }
                Map<java.lang.reflect.TypeVariable<?>, Capability> argEnv =
                        JavaCapabilityEnv.buildForBabbleType(w.effectiveType(argExprs[j]));
                if (argEnv.isEmpty()) {
                    continue;
                }
                Class<?> raw = (Class<?>) pt.getRawType();
                boolean mutParam = j < effectiveParamModes.length && effectiveParamModes[j].mut();
                java.lang.reflect.TypeVariable<?>[] rawParams = raw.getTypeParameters();
                java.lang.reflect.Type[] ptArgs = pt.getActualTypeArguments();
                for (int k = 0; k < Math.min(rawParams.length, ptArgs.length); k++) {
                    java.lang.reflect.Type ptArg = ptArgs[k];
                    java.lang.reflect.TypeVariable<?> tv = null;
                    if (ptArg instanceof java.lang.reflect.WildcardType wt
                            && wt.getLowerBounds().length > 0
                            && wt.getLowerBounds()[0]
                                    instanceof java.lang.reflect.TypeVariable<?> ltv) {
                        tv = ltv;
                    } else if (mutParam && ptArg instanceof java.lang.reflect.TypeVariable<?> itv) {
                        tv = itv;
                    }
                    if (tv != null && !(tv.getGenericDeclaration() instanceof Class<?>)) {
                        Capability c = argEnv.get(rawParams[k]);
                        if (c != null) {
                            map.putIfAbsent(tv, c);
                        }
                    }
                }
            }
        }
        return map;
    }

    private static void checkStoredCallbackReturnCapability(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            Type recvType,
            Method samMethod,
            java.lang.reflect.Type paramGenericType,
            Type argType,
            TypedExpr argExpr) {
        java.lang.reflect.Type resolvedRet =
                resolveSamReturnTypeInParam(samMethod, paramGenericType);
        Capability targetElemCap = resolveJavaReceiverTypeVarCap(recvType, resolvedRet);
        if (targetElemCap == null) {
            return;
        }
        for (Type m : Type.membersOf(Type.withoutNull(argType))) {
            if (m instanceof Type.Function fn && !ec.javaResolver.isDeeplyImmutable(fn.result())) {
                int cid = ec.callableIdOf(fn);
                CallableSummary sum = cid > 0 ? ec.summaries.get(cid) : null;
                org.babblelang.analysis.typed.TypedCallable tc =
                        cid > 0 ? w.tree.callable(cid) : null;
                Capability cbRetCap =
                        (tc != null && tc.declaredReturnType() == null && sum != null)
                                ? sum.returnCapability()
                                : (fn.returnCapability() != null
                                        ? fn.returnCapability()
                                        : Capability.CONST_BORROWED);
                boolean returnsOwnParamOnly =
                        cbRetCap == Capability.CONST_BORROWED
                                && sum != null
                                && sum.returnKnown()
                                && !sum.returnThis()
                                && !sum.returnExternal()
                                && !sum.returnParams().isEmpty();
                if (!returnsOwnParamOnly && Capability.transfer(cbRetCap, targetElemCap) == null) {
                    w.reportOnce(
                            "Cannot store "
                                    + cbRetCap.display()
                                    + " callback return value into "
                                    + targetElemCap.display()
                                    + " element",
                            argExpr);
                }
            }
        }
    }

    private static java.lang.reflect.Type resolveSamReturnTypeInParam(
            Method samMethod, java.lang.reflect.Type paramGenericType) {
        if (!(paramGenericType instanceof java.lang.reflect.ParameterizedType pt)) {
            return null;
        }
        Class<?> raw = (Class<?>) pt.getRawType();
        Map<java.lang.reflect.TypeVariable<?>, java.lang.reflect.Type> env = new HashMap<>();
        java.lang.reflect.TypeVariable<?>[] rawParams = raw.getTypeParameters();
        java.lang.reflect.Type[] actuals = pt.getActualTypeArguments();
        for (int i = 0; i < Math.min(rawParams.length, actuals.length); i++) {
            env.put(rawParams[i], actuals[i]);
        }
        java.util.ArrayDeque<Class<?>> queue = new java.util.ArrayDeque<>();
        Set<Class<?>> visited = new HashSet<>();
        queue.add(raw);
        visited.add(raw);
        while (!queue.isEmpty()) {
            Class<?> cur = queue.poll();
            for (java.lang.reflect.Type sup : cur.getGenericInterfaces()) {
                if (sup instanceof java.lang.reflect.ParameterizedType spt) {
                    Class<?> sraw = (Class<?>) spt.getRawType();
                    java.lang.reflect.TypeVariable<?>[] sparams = sraw.getTypeParameters();
                    java.lang.reflect.Type[] sargs = spt.getActualTypeArguments();
                    for (int i = 0; i < Math.min(sparams.length, sargs.length); i++) {
                        java.lang.reflect.Type resolved =
                                sargs[i] instanceof java.lang.reflect.TypeVariable<?> tv
                                        ? env.getOrDefault(tv, sargs[i])
                                        : sargs[i];
                        env.putIfAbsent(sparams[i], resolved);
                    }
                    if (visited.add(sraw)) {
                        queue.add(sraw);
                    }
                }
            }
        }
        java.lang.reflect.Type ret = samMethod.getGenericReturnType();
        if (ret instanceof java.lang.reflect.TypeVariable<?> tv) {
            ret = env.getOrDefault(tv, ret);
        }
        return JavaCapabilityEnv.unwrapTypeVar(ret);
    }

    private static Capability resolveJavaReceiverTypeVarCap(
            Type recvType, java.lang.reflect.Type genericType) {
        if (!(genericType instanceof java.lang.reflect.TypeVariable<?> tv)) {
            return null;
        }
        if (!(tv.getGenericDeclaration() instanceof Class<?> tvOwner)) {
            return null;
        }
        java.lang.reflect.TypeVariable<?>[] tvParams = tvOwner.getTypeParameters();
        int tvIdx = -1;
        for (int i = 0; i < tvParams.length; i++) {
            if (tvParams[i].equals(tv)) {
                tvIdx = i;
                break;
            }
        }
        if (tvIdx < 0) {
            return null;
        }
        Capability joined = null;
        for (Type m : Type.membersOf(Type.withoutNull(recvType))) {
            if (m instanceof Type.JavaInstance ji && !ji.typeArgCapabilities().isEmpty()) {
                // Match type parameter index directly when same or single-param collection/map
                // hierarchy.
                int mappedIdx = mapJavaTypeParamIndex(ji.type(), tvOwner, tvIdx);
                if (mappedIdx >= 0 && mappedIdx < ji.typeArgCapabilities().size()) {
                    Capability c = ji.typeArgCapabilities().get(mappedIdx);
                    joined = joined == null ? c : Capability.join(joined, c);
                }
            } else if (m instanceof Type.CoreCollection cc && !cc.typeArgCapabilities().isEmpty()) {
                org.babblelang.analysis.model.CoreCollectionSpec spec =
                        org.babblelang.analysis.model.CoreCollectionSpec.of(cc.kind());
                Class<?> ccClass = spec != null ? spec.backingInterface : null;
                int mappedIdx =
                        ccClass != null ? mapJavaTypeParamIndex(ccClass, tvOwner, tvIdx) : -1;
                if (mappedIdx >= 0 && mappedIdx < cc.typeArgCapabilities().size()) {
                    Capability c = cc.typeArgCapabilities().get(mappedIdx);
                    joined = joined == null ? c : Capability.join(joined, c);
                }
            }
        }
        return joined;
    }

    private static int mapJavaTypeParamIndex(Class<?> sub, Class<?> sup, int supIdx) {
        if (sub == sup) {
            return supIdx;
        }
        if (sub.getTypeParameters().length == sup.getTypeParameters().length
                && sup.isAssignableFrom(sub)) {
            return supIdx;
        }
        return -1;
    }

    private static Capability computeJavaCallReturnCap(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            JavaCallProfile profile,
            String methodName,
            java.lang.reflect.Type[] genericParamTypes,
            CallContract.SlotMode[] effectiveParamModes,
            java.lang.reflect.Type genericReturnType,
            boolean hasReceiver,
            Type recvType,
            Capability recvCap,
            ValueRef recvRef,
            TypedExpr[] argExprs,
            Type resType) {
        if (resType == null
                || resType == Type.ERROR
                || ec.javaResolver.isDeeplyImmutable(resType)) {
            return Capability.CONST_SHARED;
        }
        if (profile.view()
                && ("iterator".equals(methodName) || "listIterator".equals(methodName))) {
            return Capability.MUT_BORROWED;
        }
        if (hasReceiver && recvType != null && genericReturnType != null) {
            Capability elemCap = resolveJavaReceiverTypeVarCap(recvType, genericReturnType);
            if (elemCap != null) {
                Capability cursorBackingCap = w.flow.constBackedCursorCap(recvRef);
                Capability effectiveRecvCap = cursorBackingCap != null ? cursorBackingCap : recvCap;
                Capability retCap =
                        elemCap.isBorrowed()
                                ? (effectiveRecvCap.isConst() ? Capability.CONST_BORROWED : elemCap)
                                : Capability.adapt(effectiveRecvCap, elemCap);
                if (genericParamTypes != null && argExprs != null) {
                    int n = Math.min(argExprs.length, genericParamTypes.length);
                    for (int i = 0; i < n; i++) {
                        boolean borrowArg =
                                i < effectiveParamModes.length && effectiveParamModes[i].borrow();
                        if (borrowArg && genericReturnType.equals(genericParamTypes[i])) {
                            retCap = Capability.join(retCap, w.capOf(argExprs[i]));
                        }
                    }
                }
                return retCap;
            }
        }
        Capability passThrough =
                constPassThroughCap(w, genericParamTypes, genericReturnType, hasReceiver, argExprs);
        if (passThrough != null) {
            return passThrough;
        }
        if (profile.view()) {
            if (hasReceiver
                    && ("subList".equals(methodName)
                            || "entrySet".equals(methodName)
                            || "keySet".equals(methodName)
                            || "values".equals(methodName)
                            || "headSet".equals(methodName)
                            || "tailSet".equals(methodName)
                            || "subSet".equals(methodName)
                            || "headMap".equals(methodName)
                            || "tailMap".equals(methodName)
                            || "subMap".equals(methodName)
                            || "reversed".equals(methodName))) {
                if (recvCap.isMut()) {
                    return Capability.MUT_BORROWED;
                }
                // BIP101-D3: a read-only view over a const shared container is itself deeply
                // immutable (const shared); const unique and const borrowed keep const borrowed.
                return recvCap == Capability.CONST_SHARED
                        ? Capability.CONST_SHARED
                        : Capability.CONST_BORROWED;
            }
            Capability base = null;
            if (hasReceiver) {
                base =
                        recvCap.isUnique()
                                ? (recvCap.isMut()
                                        ? Capability.MUT_BORROWED
                                        : Capability.CONST_BORROWED)
                                : recvCap;
            }
            if (argExprs != null) {
                for (TypedExpr argExpr : argExprs) {
                    Type at = w.effectiveType(argExpr);
                    if (at != null && !ec.javaResolver.isDeeplyImmutable(at)) {
                        Capability ac = w.capOf(argExpr);
                        if (ac.isUnique()) {
                            ac = ac.isMut() ? Capability.MUT_BORROWED : Capability.CONST_BORROWED;
                        }
                        base = base == null ? ac : Capability.join(base, ac);
                    }
                }
            }
            return base != null ? base : Capability.CONST_SHARED;
        }
        if (profile.fresh()
                || profile.effects().uniqueResult()
                || ("<init>".equals(methodName) && profile.effects().isHermetic())) {
            return copiesConstContainerWithMutElements(ec, w, argExprs, resType)
                    ? Capability.CONST_UNIQUE
                    : Capability.MUT_UNIQUE;
        }
        Capability outCap =
                hasReceiver && (recvType == null || !ec.javaResolver.isDeeplyImmutable(recvType))
                        ? Capability.adapt(recvCap, Capability.MUT_SHARED)
                        : Capability.MUT_SHARED;
        if (outCap.isMut() && copiesConstContainerWithMutElements(ec, w, argExprs, resType)) {
            return Capability.CONST_SHARED;
        }
        return outCap;
    }

    /**
     * A receiverless call returning a type variable that is also the declared type of a parameter
     * ({@code Objects.requireNonNull(T)}, {@code requireNonNullElse(T, T)}) may return that very
     * argument, so a const argument keeps the result const (BIP032 round 28). Returns null when no
     * such argument is const.
     */
    private static Capability constPassThroughCap(
            CoreEffectAnalyzer w,
            java.lang.reflect.Type[] genericParamTypes,
            java.lang.reflect.Type genericReturnType,
            boolean hasReceiver,
            TypedExpr[] argExprs) {
        if (hasReceiver
                || !(genericReturnType instanceof java.lang.reflect.TypeVariable<?>)
                || genericParamTypes == null
                || argExprs == null) {
            return null;
        }
        Capability out = null;
        int n = Math.min(argExprs.length, genericParamTypes.length);
        for (int i = 0; i < n; i++) {
            if (!genericReturnType.equals(genericParamTypes[i])) {
                continue;
            }
            Capability ac = w.capOf(argExprs[i]);
            if (!ac.isMut()) {
                out =
                        ac.isBorrowed() || out == Capability.CONST_BORROWED
                                ? Capability.CONST_BORROWED
                                : Capability.CONST_SHARED;
            }
        }
        return out;
    }

    /**
     * The Babble array a Java callee writes elements into while its runtime check sees only their
     * erased class ({@code System.arraycopy(src, 0, dst, 0, n)} copying a {@code Box of int} into
     * an {@code array of Box of string}, {@code Collection.toArray(a)} writing a null into an
     * {@code array of string}): a {@code mut} parameter typed {@code Object}, {@code T} or {@code
     * T[]}, or the array a generator returns to it. Only an array whose elements the runtime fully
     * checks ({@code array of string?}, {@code array of any?}, primitives) may go there (BIP032
     * round 28). Returns null when the argument is safe.
     */
    private static Type.Array uncheckedArraySink(
            Type argType,
            boolean declaredMut,
            Class<?> samClass,
            Class<?>[] javaParamTypes,
            java.lang.reflect.Type[] genericParamTypes,
            int pIdx) {
        if (genericParamTypes == null || pIdx < 0 || pIdx >= genericParamTypes.length) {
            return null;
        }
        java.lang.reflect.Type gp = genericParamTypes[pIdx];
        Type.Array arr = null;
        if (samClass == null && declaredMut) {
            boolean erasedParam =
                    gp instanceof java.lang.reflect.TypeVariable<?>
                            || gp instanceof java.lang.reflect.GenericArrayType
                            || (javaParamTypes != null
                                    && pIdx < javaParamTypes.length
                                    && javaParamTypes[pIdx] == Object.class);
            if (erasedParam && Type.withoutNull(argType) instanceof Type.Array a) {
                arr = a;
            }
        } else if (samClass != null
                && gp instanceof java.lang.reflect.ParameterizedType pt
                && pt.getActualTypeArguments().length > 0
                && pt.getActualTypeArguments()[pt.getActualTypeArguments().length - 1]
                        instanceof java.lang.reflect.GenericArrayType
                && Type.withoutNull(argType) instanceof Type.Function fn
                && Type.withoutNull(fn.result()) instanceof Type.Array a) {
            arr = a;
        }
        return arr != null && TypeCheckDiagnostics.isArrayTypeErasedAtRuntime(arr) ? arr : null;
    }

    private static boolean isSpreadArg(TypedExpr call, TypedExpr argExpr) {
        List<TypedExpr.CallArg> args =
                call instanceof TypedExpr.CallJava cj
                        ? cj.args()
                        : (call instanceof TypedExpr.CallCollection cc ? cc.args() : null);
        if (args != null) {
            for (TypedExpr.CallArg a : args) {
                if (a.expr() == argExpr) {
                    return a.isSpread();
                }
            }
        }
        return false;
    }

    /**
     * The capability a Java varargs parameter {@code T...} expects of each element a spread hands
     * it: {@code T}'s, from the receiver (or the constructed instance) or the method's own type
     * variables.
     */
    private static Capability spreadTargetElementCap(
            java.lang.reflect.Type[] genericParamTypes,
            int pIdx,
            Type recvType,
            Type resType,
            String methodName,
            Map<java.lang.reflect.TypeVariable<?>, Capability> methodTvCaps) {
        if (genericParamTypes == null
                || pIdx < 0
                || pIdx >= genericParamTypes.length
                || !(genericParamTypes[pIdx] instanceof java.lang.reflect.GenericArrayType gat)) {
            return null;
        }
        java.lang.reflect.Type comp = gat.getGenericComponentType();
        Type host = recvType != null ? recvType : ("<init>".equals(methodName) ? resType : null);
        Capability c = host != null ? resolveJavaReceiverTypeVarCap(host, comp) : null;
        if (c == null && !methodTvCaps.isEmpty()) {
            c = JavaCapabilityEnv.capOf(comp, methodTvCaps);
        }
        return c;
    }

    /**
     * The capability of the elements a spread argument hands to a Java varargs parameter: its
     * element capability seen through the argument's own ({@code ...freeze(xs)} yields const
     * elements), or null when the elements are deeply immutable or untracked (BIP032 round 28).
     */
    private static Capability spreadElementCap(EffectChecker ec, Type argType, Capability argCap) {
        Type t = Type.withoutNull(argType);
        Capability elemCap = null;
        Type elem = null;
        if (t instanceof Type.Array arr) {
            elemCap = arr.elementCapability();
            elem = arr.element();
        } else if (t instanceof Type.CoreCollection cc
                && cc.typeArgCapabilities().size() == 1
                && cc.typeArguments().size() == 1) {
            elemCap = cc.typeArgCapabilities().get(0);
            elem = cc.typeArguments().get(0);
        } else if (t instanceof Type.JavaInstance ji
                && ji.typeArgCapabilities().size() == 1
                && ji.typeArguments().size() == 1) {
            elemCap = ji.typeArgCapabilities().get(0);
            elem = ji.typeArguments().get(0);
        }
        if (elemCap == null || ec.javaResolver.isDeeplyImmutable(elem)) {
            return null;
        }
        return elemCap.isMut() ? Capability.adapt(argCap, Capability.MUT_SHARED) : elemCap;
    }

    /**
     * True when a bulk parameter ({@code Collection<? extends E>}, {@code Map<? extends K, ?
     * extends V>}) copies the elements of a const argument whose element type argument is {@code
     * mut} into a host ({@code ys.addAll(freeze(xs))}) whose matching type variable is {@code mut}:
     * the copied elements would become mutable through the host (BIP032 round 28).
     */
    private static boolean copiesConstElementsIntoMutHost(
            EffectChecker ec,
            Type host,
            java.lang.reflect.Type genericParamType,
            Type argType,
            Capability argCap) {
        if (argCap.isMut()
                || !(genericParamType instanceof java.lang.reflect.ParameterizedType pt)
                || !hasMutableElementCap(ec, Type.withoutNull(argType))) {
            return false;
        }
        for (java.lang.reflect.Type ta : pt.getActualTypeArguments()) {
            java.lang.reflect.Type tv = ta;
            if (ta instanceof java.lang.reflect.WildcardType wt
                    && wt.getUpperBounds().length == 1) {
                tv = wt.getUpperBounds()[0];
            }
            Capability hostCap = resolveJavaReceiverTypeVarCap(host, tv);
            if (hostCap != null && hostCap.isMut()) {
                return true;
            }
        }
        return false;
    }

    private static boolean copiesConstContainerWithMutElements(
            EffectChecker ec, CoreEffectAnalyzer w, TypedExpr[] argExprs, Type resType) {
        if (argExprs == null || !hasMutableElementCap(ec, resType)) {
            return false;
        }
        for (TypedExpr argExpr : argExprs) {
            Type at = w.effectiveType(argExpr);
            Capability ac = w.capOf(argExpr);
            if (!ac.isMut() && hasMutableElementCap(ec, at)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasMutableElementCap(EffectChecker ec, Type type) {
        if (type instanceof Type.Array arr) {
            return arr.elementCapability().isMut()
                    && !ec.javaResolver.isDeeplyImmutable(arr.element());
        }
        List<Capability> caps = null;
        List<Type> args = null;
        if (type instanceof Type.JavaInstance ji) {
            caps = ji.typeArgCapabilities();
            args = ji.typeArguments();
        } else if (type instanceof Type.CoreCollection cc) {
            caps = cc.typeArgCapabilities();
            args = cc.typeArguments();
        }
        if (caps != null) {
            int n = Math.min(caps.size(), args.size());
            for (int i = 0; i < n; i++) {
                if (caps.get(i).isMut() && !ec.javaResolver.isDeeplyImmutable(args.get(i))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean anyCandidateHasMutParam(
            List<CallTransfer.CallbackCandidate> candidates) {
        for (CallTransfer.CallbackCandidate c : candidates) {
            for (CallContract.SlotMode pm : c.paramModes()) {
                if (pm.mut()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static EffectSet applyStringCharSequenceEffects(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            Class<?> owner,
            String methodName,
            TypedExpr[] argExprs,
            EffectSet base) {
        if (owner != String.class
                || (!"replace".equals(methodName)
                        && !"contains".equals(methodName)
                        && !"join".equals(methodName))) {
            return base;
        }
        EffectSet out = base;
        for (TypedExpr argExpr : argExprs) {
            Type argType = w.effectiveType(argExpr);
            Type baseType = Type.withoutNull(argType);
            if (baseType == Type.STRING || Type.isCoreScalar(baseType)) {
                continue;
            }
            if (baseType instanceof Type.Array arr) {
                out = CallContract.joinEffects(out, ec.javaResolver.toStringProfile(arr.element()));
            } else if (baseType instanceof Type.JavaInstance ji
                    && Iterable.class.isAssignableFrom(ji.type())
                    && !ji.typeArguments().isEmpty()) {
                out =
                        CallContract.joinEffects(
                                out, ec.javaResolver.toStringProfile(ji.typeArguments().get(0)));
            } else {
                out = CallContract.joinEffects(out, ec.javaResolver.toStringProfile(argType));
            }
        }
        return out;
    }

    private static CallContract.ReturnRecipe buildJavaReturnRecipe(
            EffectChecker ec,
            JavaCallProfile profile,
            Class<?> owner,
            String methodName,
            boolean hasReceiver,
            TypedExpr[] argExprs,
            Type resType) {
        if (ec.javaResolver.isDeeplyImmutable(resType)) {
            return CallContract.ReturnRecipe.IMMUTABLE;
        }
        BitSet allArgs = new BitSet(argExprs.length);
        for (int i = 0; i < argExprs.length; i++) {
            if (profile.storesCallback() || !profile.callingParams().contains(i)) {
                allArgs.set(i);
            }
        }
        boolean aliasesElements =
                !"<init>".equals(methodName) && ec.javaResolver.aliasesElements(owner, methodName);
        if (profile.fresh() || profile.effects().uniqueResult()) {
            BitSet storedArgs = new BitSet(argExprs.length);
            for (int i = 0; i < argExprs.length; i++) {
                boolean isCallingCb = profile.callingParams().contains(i);
                boolean isBorrowed = i < profile.borrowParams().length && profile.borrowParams()[i];
                if (!isCallingCb && !isBorrowed) {
                    storedArgs.set(i);
                }
            }
            return new CallContract.ReturnRecipe.Fresh(
                    storedArgs,
                    hasReceiver && !profile.borrowReceiver(),
                    !aliasesElements,
                    aliasesElements);
        }
        if (hasReceiver && profile.view()) {
            if ("iterator".equals(methodName) || "listIterator".equals(methodName)) {
                return CallContract.ReturnRecipe.CURSOR_VIEW;
            }
            return new CallContract.ReturnRecipe.Projection(true, allArgs, null, true);
        }
        if (hasReceiver
                && argExprs.length >= 1
                && ("get".equals(methodName) || "getOrDefault".equals(methodName))
                && owner != null
                && (java.util.List.class.isAssignableFrom(owner)
                        || java.util.Map.class.isAssignableFrom(owner))) {
            BitSet fallbackArgs = new BitSet();
            if ("getOrDefault".equals(methodName) && argExprs.length >= 2) {
                fallbackArgs.set(1);
            }
            return new CallContract.ReturnRecipe.Projection(
                    true, fallbackArgs, InitEffectAnalyzer.literalIndexSegment(argExprs), false);
        }
        boolean deterministicCall =
                profile.effects().isHermetic() && profile.effects().isDeterministic();
        if ("<init>".equals(methodName) || aliasesElements) {
            if (deterministicCall) {
                return new CallContract.ReturnRecipe.Fresh(
                        allArgs, false, !aliasesElements, aliasesElements);
            }
            return new CallContract.ReturnRecipe.External(
                    false, aliasesElements ? allArgs : new BitSet(0));
        }
        if (deterministicCall) {
            return new CallContract.ReturnRecipe.Projection(hasReceiver, allArgs, null, false);
        }
        BitSet nonBorrowArgs = new BitSet(argExprs.length);
        for (int i = 0; i < argExprs.length; i++) {
            boolean borrowP = i < profile.paramModes().length && profile.paramModes()[i].borrow();
            if (!borrowP) {
                nonBorrowArgs.set(i);
            }
        }
        return new CallContract.ReturnRecipe.External(hasReceiver, nonBorrowArgs);
    }

    static CallContract.RetainedContract resolveRetainedContract(
            EffectChecker ec, Class<?> owner, String methodName, Type resType) {
        AxiomData.MemberAxiom contract = null;
        for (Type r : Type.membersOf(Type.withoutNull(resType))) {
            Class<?> rc = JavaTypeBridge.javaClassOf(r);
            AxiomData.MemberAxiom c = BuiltinAxioms.current().retainedCallbackContract(rc);
            if (contract == null
                    || (c != null
                            && c.effects().isDeterministic()
                            && !contract.effects().isDeterministic())) {
                contract = c;
            }
        }
        if (contract == null) {
            return null;
        }
        EffectSet contractEffects = contract.effects();
        Method contractMethod =
                JavaEffectResolver.lookupPublicMethod(contract.ownerClass(), contract.name());
        JavaCallProfile resolvedProfile =
                ec.javaResolver.resolveJavaMethodProfile(
                        contract.ownerClass(), contract.name(), contractMethod);
        if (resolvedProfile != null) {
            contractEffects = resolvedProfile.effects();
        }
        if (!contractEffects.isHermetic()) {
            return null;
        }
        String keeper =
                owner != null ? owner.getName() + "." + methodName : String.valueOf(methodName);
        return new CallContract.RetainedContract(
                keeper,
                contract.ownerClass().getName(),
                contract.name(),
                contractEffects,
                contract.mutReceiver());
    }

    static List<CallTransfer.CallbackCandidate> buildSamCandidates(
            EffectChecker ec, Type argType, Class<?> samClass) {
        return buildSamCandidates(ec, null, argType, ValueRef.EMPTY, samClass);
    }

    static List<CallTransfer.CallbackCandidate> buildSamCandidates(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            Type argType,
            ValueRef argRef,
            Class<?> samClass) {
        List<CallTransfer.CallbackCandidate> out = new ArrayList<>();
        Method sam = JavaTypes.functionalMethod(samClass);
        for (Type m : Type.membersOf(argType)) {
            if (m == Type.ERROR || m == Type.NULL) {
                continue;
            }
            CallTransfer.CallbackCandidate cand = buildSingleSamCandidate(ec, w, m, argRef, sam);
            out.add(cand);
        }
        return out;
    }

    private static List<CallTransfer.CallbackCandidate> buildRetainedCandidates(
            EffectChecker ec, Type argType, Class<?> samClass) {
        return buildSamCandidates(ec, null, argType, ValueRef.EMPTY, samClass);
    }

    private static CallTransfer.CallbackCandidate buildSingleSamCandidate(
            EffectChecker ec, CoreEffectAnalyzer w, Type unwrapped, ValueRef argRef, Method sam) {
        if (unwrapped instanceof Type.Intersection inter) {
            for (Type part : inter.members()) {
                CallTransfer.CallbackCandidate c =
                        buildSingleSamCandidate(ec, w, part, argRef, sam);
                if (!c.unknown()) {
                    return c;
                }
            }
            return CallTransfer.CallbackCandidate.UNKNOWN;
        }
        if (unwrapped instanceof Type.Function fn) {
            int cid = ec.callableIdOf(fn);
            boolean immRet = ec.javaResolver.isDeeplyImmutable(fn.result());
            if (cid > 0 && ec.summaries.containsKey(cid)) {
                CallableSummary sum = ec.summaries.get(cid);
                ValueRef retRef =
                        immRet
                                ? ValueRef.EMPTY
                                : computeCandidateReturnRef(ec, w, cid, sum, argRef);
                return new CallTransfer.CallbackCandidate(
                        false,
                        sum.effects(),
                        sum.throwsJavaError(),
                        sum.receiverMode(),
                        slotModesFromSummaryOrParams(ec, sum.paramModes(), fn.parameters()),
                        sum.frameReadOwners(),
                        sum.frameWriteOwners(),
                        false,
                        null,
                        false,
                        retRef,
                        sum.returnKnown(),
                        sum.returnParams());
            }
            return new CallTransfer.CallbackCandidate(
                    false,
                    fn.effects(),
                    false,
                    new CallContract.SlotMode(
                            fn.effects().mutThis(), false, fn.effects().borrowThis(), false, true),
                    slotModesFromParams(ec, fn.parameters()),
                    Set.of(),
                    Set.of(),
                    false,
                    null,
                    false,
                    immRet || argRef == null ? ValueRef.EMPTY : argRef.withoutSourceBinding(),
                    immRet,
                    CallableSummary.EMPTY_BITS);
        }
        if (unwrapped instanceof Type.Instance inst && sam != null) {
            TypeDescriptor.Member impl = ec.host.findMember(inst.descriptor(), sam.getName());
            int implCid = impl != null ? ec.host.memberCallableId(impl) : 0;
            if (implCid > 0 && ec.summaries.containsKey(implCid)) {
                CallableSummary sum = ec.summaries.get(implCid);
                ValueRef retRef =
                        (sum.returnThis() || sum.returnExternal()) && argRef != null
                                ? argRef.withoutSourceBinding()
                                : ValueRef.EMPTY;
                return new CallTransfer.CallbackCandidate(
                        false,
                        sum.effects(),
                        sum.throwsJavaError(),
                        sum.receiverMode(),
                        sum.paramModes(),
                        sum.frameReadOwners(),
                        sum.frameWriteOwners(),
                        true,
                        sam.getName(),
                        false,
                        retRef,
                        sum.returnKnown(),
                        sum.returnParams());
            }
            if (impl != null
                    && ec.host.memberType(inst.descriptor(), impl) instanceof Type.Function tf) {
                boolean immRet = ec.javaResolver.isDeeplyImmutable(tf.result());
                return new CallTransfer.CallbackCandidate(
                        false,
                        tf.effects(),
                        false,
                        new CallContract.SlotMode(
                                tf.effects().mutThis(),
                                false,
                                tf.effects().borrowThis(),
                                false,
                                true),
                        slotModesFromParams(ec, tf.parameters()),
                        Set.of(),
                        Set.of(),
                        true,
                        sam.getName(),
                        false,
                        immRet || argRef == null ? ValueRef.EMPTY : argRef.withoutSourceBinding(),
                        immRet,
                        CallableSummary.EMPTY_BITS);
            }
            return CallTransfer.CallbackCandidate.UNKNOWN;
        }
        if (unwrapped instanceof Type.JavaInstance java && sam != null) {
            AxiomData.MemberAxiom ax =
                    BuiltinAxioms.current()
                            .inheritedContract(
                                    List.of(java.type()), sam.getName(), sam.getParameterCount());
            if (ax != null && ax.curated() && !ax.inferredEffects()) {
                CallContract.SlotMode[] pModes =
                        CallContract.SlotMode.fromArrays(
                                ax.mutParams() != null
                                        ? ax.mutParams()
                                        : new boolean[sam.getParameterCount()],
                                ax.borrowParams() != null
                                        ? ax.borrowParams()
                                        : EffectChecker.allTrue(sam.getParameterCount()),
                                null,
                                null);
                return new CallTransfer.CallbackCandidate(
                        false,
                        ax.effects(),
                        false,
                        new CallContract.SlotMode(
                                ax.mutReceiver(), false, ax.borrowReceiver(), false, true),
                        pModes,
                        Set.of(),
                        Set.of(),
                        false,
                        sam.getName(),
                        false,
                        ValueRef.EMPTY);
            }
        }
        return CallTransfer.CallbackCandidate.UNKNOWN;
    }

    static ValueRef computeCandidateReturnRef(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            int targetCid,
            CallableSummary sum,
            ValueRef argRef) {
        ValueRef out = ValueRef.EMPTY;
        Set<BindingId> retLocals = targetCid > 0 ? ec.returnedFrameLocals.get(targetCid) : null;
        if (w != null && retLocals != null && !retLocals.isEmpty()) {
            for (BindingId decl : retLocals) {
                ValueRef cap = w.flow.env.get(decl);
                if (cap == null) {
                    w.flow.heap = w.flow.heap.ensureOuterBinding(decl);
                    cap = ValueRef.of(new NodeId.OuterBinding(decl));
                }
                if (!cap.isEmpty()) {
                    out =
                            out.isEmpty()
                                    ? cap.withoutSourceBinding()
                                    : ValueRef.join(out, cap).withoutSourceBinding();
                }
            }
        } else if (sum != null && sum.returnExternal() && argRef != null && !argRef.isEmpty()) {
            out = argRef.withoutSourceBinding();
        }
        if (w != null && sum != null && sum.returnThis() && argRef != null && !argRef.isEmpty()) {
            CaptureInfo ci = w.flow.heap.captureOf(argRef);
            if (ci != null) {
                for (CaptureInfo.CapturedSlot slot : ci.slots()) {
                    ValueRef slotRef =
                            ValueRef.of(AliasHeap.resolveCapturedSlotNodes(slot, w.flow.env));
                    if (!slotRef.isEmpty()) {
                        out = out.isEmpty() ? slotRef : ValueRef.join(out, slotRef);
                    }
                }
            }
        }
        return out;
    }

    private static CallContract.SlotMode[] slotModesFromSummaryOrParams(
            EffectChecker ec, CallContract.SlotMode[] sumModes, List<Type.Parameter> params) {
        CallContract.SlotMode[] out = new CallContract.SlotMode[sumModes.length];
        for (int i = 0; i < sumModes.length; i++) {
            if (i < params.size() && ec.javaResolver.isDeeplyImmutable(params.get(i).type())) {
                out[i] = CallContract.SlotMode.IMMUTABLE_BORROW;
            } else {
                out[i] = sumModes[i];
            }
        }
        return out;
    }

    private static CallContract.SlotMode[] slotModesFromParams(
            EffectChecker ec, List<Type.Parameter> params) {
        CallContract.SlotMode[] out = new CallContract.SlotMode[params.size()];
        for (int i = 0; i < params.size(); i++) {
            Type.Parameter p = params.get(i);
            if (ec.javaResolver.isDeeplyImmutable(p.type())) {
                out[i] = CallContract.SlotMode.IMMUTABLE_BORROW;
            } else {
                out[i] = new CallContract.SlotMode(p.mut(), false, p.borrow(), p.unique(), true);
            }
        }
        return out;
    }

    private static boolean isUnforwardedEnclosingCalling(
            CoreEffectAnalyzer w, CallTargetResolver resolver, TypedExpr argExpr) {
        if (argExpr == null || resolver.isForwardedParamExpr(argExpr)) {
            return false;
        }
        TypedExpr unwrappedArg = CoreEffectAnalyzer.unwrapParens(argExpr);
        if (unwrappedArg instanceof TypedExpr.VarRef ref && ref.binding() != null) {
            return InitEffectAnalyzer.isEnclosingCallingParam(
                    w.tree, w.ownerCallableId, ref.binding());
        }
        return false;
    }

    private static Class<?> resolveJavaParamSamClass(
            Class<?>[] javaParamTypes,
            java.lang.reflect.Type[] genericParamTypes,
            boolean varArgs,
            int fixed,
            int i,
            int pIdx) {
        Class<?> javaParamClass = null;
        if (genericParamTypes != null && pIdx < genericParamTypes.length) {
            java.lang.reflect.Type gp = genericParamTypes[pIdx];
            if (varArgs && i >= fixed) {
                if (gp instanceof java.lang.reflect.GenericArrayType gat) {
                    gp = gat.getGenericComponentType();
                } else if (gp instanceof Class<?> c && c.isArray()) {
                    gp = c.getComponentType();
                }
            }
            javaParamClass = samInterfaceForJavaType(gp);
        } else if (javaParamTypes != null && pIdx < javaParamTypes.length) {
            javaParamClass =
                    (varArgs
                                    && i >= fixed
                                    && javaParamTypes[fixed] != null
                                    && javaParamTypes[fixed].isArray())
                            ? javaParamTypes[fixed].getComponentType()
                            : javaParamTypes[pIdx];
        }
        return (javaParamClass != null && JavaTypes.isFunctionalInterface(javaParamClass))
                ? javaParamClass
                : null;
    }

    private static Class<?>[] findOverloadSamTypes(Class<?> cls, String name, int arity) {
        Class<?>[] res = new Class<?>[arity];
        for (Method m : cls.getMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == arity) {
                java.lang.reflect.Type[] pts = m.getGenericParameterTypes();
                for (int i = 0; i < arity; i++) {
                    Class<?> sam = samInterfaceForJavaType(pts[i]);
                    if (sam != null) {
                        res[i] = sam;
                    }
                }
            }
        }
        return res;
    }

    private static Class<?> samInterfaceForJavaType(java.lang.reflect.Type genericType) {
        if (genericType instanceof Class<?> cls) {
            return JavaTypes.isFunctionalInterface(cls) ? cls : null;
        }
        if (genericType instanceof java.lang.reflect.ParameterizedType pt
                && pt.getRawType() instanceof Class<?> raw) {
            return JavaTypes.isFunctionalInterface(raw) ? raw : null;
        }
        if (genericType instanceof java.lang.reflect.TypeVariable<?> tv) {
            Class<?> sam = null;
            Method samMethod = null;
            for (java.lang.reflect.Type bound : tv.getBounds()) {
                if (bound == Object.class) {
                    continue;
                }
                Class<?> bClass = null;
                if (bound instanceof Class<?> c) {
                    bClass = c;
                } else if (bound instanceof java.lang.reflect.ParameterizedType pt
                        && pt.getRawType() instanceof Class<?> raw) {
                    bClass = raw;
                }
                if (bClass == null || !bClass.isInterface()) {
                    return null;
                }
                if (JavaTypes.abstractMethods(bClass).isEmpty()) {
                    continue;
                }
                Method m = JavaTypes.functionalMethod(bClass);
                if (m == null) {
                    return null;
                }
                if (sam == null) {
                    sam = bClass;
                    samMethod = m;
                } else if (!JavaTypeBridge.sameSamSignature(samMethod, m)) {
                    return null;
                }
            }
            return sam;
        }
        return null;
    }

    private static boolean isSamCallableArg(Type argType, EffectChecker ec) {
        if (argType instanceof Type.Function || argType instanceof Type.Overloaded) {
            return true;
        }
        if (argType instanceof Type.Union u) {
            boolean hasCallable = false;
            for (Type m : u.members()) {
                if (m instanceof Type.Function || m instanceof Type.Overloaded) {
                    hasCallable = true;
                } else if (m != Type.NULL && !ec.javaResolver.isDeeplyImmutable(m)) {
                    return false;
                }
            }
            return hasCallable;
        }
        return false;
    }
}
