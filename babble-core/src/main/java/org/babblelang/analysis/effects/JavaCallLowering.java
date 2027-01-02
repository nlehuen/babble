package org.babblelang.analysis.effects;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.effects.AliasHeapModel.ValueRef;
import org.babblelang.analysis.interop.JavaCapabilityEnv;
import org.babblelang.analysis.interop.JavaEffectResolver;
import org.babblelang.analysis.model.CallContract;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.JavaCallProfile;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.JavaMethodType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.types.RuntimeTypeOps;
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

    static JavaCallProfile resolveCallJavaProfile(EffectChecker ec, TypedExpr.CallJava cj) {
        if (!hasResolvedMethod(cj)) {
            return null;
        }
        Method m = cj.member().method();
        return ec.javaResolver.resolveJavaMethodProfile(m.getDeclaringClass(), m.getName(), m);
    }

    private static boolean runsExactly(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            Method m,
            TypedExpr receiverExpr,
            ValueRef receiver) {
        Class<?> exact = exactJavaClassOf(ec, w, receiverExpr, receiver);
        if (exact != null) {
            return m.equals(
                    JavaEffectResolver.lookupPublicMethod(
                            exact, m.getName(), m.getParameterTypes()));
        }
        return runsExactly(ec, m, receiver);
    }

    /** Whether calling {@code m} on {@code receiver} runs that very body ({@code BIP054-D8}). */
    private static boolean runsExactly(EffectChecker ec, Method m, ValueRef receiver) {
        if (receiver == null || receiver.nodes().isEmpty()) {
            return false;
        }
        for (AliasHeapModel.NodeId node : receiver.nodes()) {
            Class<?> built =
                    node instanceof AliasHeapModel.NodeId.AllocSite site
                            ? ec.constructedJavaClasses.get(site.typedNodeId())
                            : null;
            if (built == null
                    || !m.equals(
                            JavaEffectResolver.lookupPublicMethod(
                                    built, m.getName(), m.getParameterTypes()))) {
                return false;
            }
        }
        return true;
    }

    /** Whether the call may run an override of the method it names, in a class unknown here. */
    private static boolean mayRunOverride(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            Class<?> owner,
            String methodName,
            Class<?>[] paramTypes,
            TypedExpr receiverExpr,
            ValueRef receiver) {
        if (owner == null || paramTypes == null || "<init>".equals(methodName)) {
            return false;
        }
        Method m = JavaEffectResolver.lookupPublicMethod(owner, methodName, paramTypes);
        return m != null
                && !JavaEffectResolver.isClosed(m)
                && !runsExactly(ec, w, m, receiverExpr, receiver);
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
                ec.javaResolver.resolveJavaMethodProfile(
                        m.getDeclaringClass(),
                        m.getName(),
                        m,
                        runsExactly(ec, w, m, receiverExpr, recvRef));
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
        if (calleeType instanceof JavaMethodType jm) {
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

    static Class<?> exactJavaClassOf(
            EffectChecker ec, CoreEffectAnalyzer w, TypedExpr expr, ValueRef ref) {
        Class<?> byHeap = singleExactClassOf(ec, ref);
        if (byHeap != null) {
            return byHeap;
        }
        if (expr != null) {
            TypedExpr u = CoreEffectAnalyzer.unwrapParens(expr);
            Class<?> byExpr = ec.exactJavaReturnClasses.get(u.nodeId());
            if (byExpr != null) {
                return byExpr;
            }
            if (u instanceof TypedExpr.VarRef vr && vr.binding() != null && w != null) {
                var bi = w.tree.bindingInfo(vr.binding());
                if (bi != null && !bi.isReassigned()) {
                    return ec.exactBindingJavaClasses.get(vr.binding());
                }
            }
        }
        return null;
    }

    private static Class<?> singleExactClassOf(EffectChecker ec, ValueRef ref) {
        if (ref == null || ref.nodes().isEmpty()) {
            return null;
        }
        Class<?> common = null;
        for (AliasHeapModel.NodeId node : ref.nodes()) {
            Class<?> built =
                    node instanceof AliasHeapModel.NodeId.AllocSite site
                            ? ec.constructedJavaClasses.get(site.typedNodeId())
                            : null;
            if (built == null) {
                return null;
            }
            if (common == null) {
                common = built;
            } else if (common != built) {
                return null;
            }
        }
        return common;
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
        boolean exactRecv = runsExactly(ec, w, rm, receiverExpr, recvRef);
        JavaCallProfile profile =
                ec.javaResolver.resolveJavaMethodProfile(
                        rm.getDeclaringClass(), rm.getName(), rm, exactRecv);
        TypedExpr instanceRecv = Modifier.isStatic(rm.getModifiers()) ? null : receiverExpr;
        if (ec.javaResolver.bytecodeEffectAnalysis()
                && !rm.getReturnType().isPrimitive()
                && rm.getReturnType() != void.class
                && !Modifier.isFinal(rm.getReturnType().getModifiers())
                && (exactRecv || JavaEffectResolver.isClosed(rm))) {
            Class<?> knownRecvClass =
                    instanceRecv != null ? exactJavaClassOf(ec, w, instanceRecv, recvRef) : null;
            Class<?>[] knownArgClasses = new Class<?>[argRefs.length];
            for (int i = 0; i < argRefs.length; i++) {
                knownArgClasses[i] = exactJavaClassOf(ec, w, argExprs[i], argRefs[i]);
            }
            Class<?> exactRet =
                    org.babblelang.analysis.interop.JavaExactReturnAnalyzer.exactReturnClass(
                            rm,
                            exactRecv,
                            knownRecvClass,
                            knownArgClasses,
                            ec.javaResolver.classLoader());
            if (exactRet != null) {
                ec.constructedJavaClasses.put(call.nodeId(), exactRet);
                ec.exactJavaReturnClasses.put(call.nodeId(), exactRet);
            }
        }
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
            JavaMethodType jm,
            TypedExpr receiverExpr,
            ValueRef recvRef,
            ValueRef calleeRef,
            TypedExpr[] argExprs,
            String[] argLabels,
            ValueRef[] argRefs,
            Type resType) {
        Method uniqueMethod = findUniqueMethodByArity(jm.owner(), jm.name(), argExprs.length);
        boolean isClassRecv =
                receiverExpr != null && receiverExpr.type() instanceof Type.JavaClassValue;
        TypedExpr instanceRecv = isClassRecv ? null : receiverExpr;
        boolean exactRecv =
                uniqueMethod != null
                        && (call instanceof TypedExpr.CallSuper
                                || runsExactly(ec, w, uniqueMethod, instanceRecv, recvRef));
        JavaCallProfile profile =
                ec.javaResolver.resolveJavaMethodProfile(
                        jm.owner(), jm.name(), uniqueMethod, exactRecv);
        Class<?>[] samTypes =
                uniqueMethod != null
                        ? uniqueMethod.getParameterTypes()
                        : JavaSamLowering.findOverloadSamTypes(
                                jm.owner(), jm.name(), argExprs.length);
        java.lang.reflect.Type[] genericParams =
                uniqueMethod != null ? uniqueMethod.getGenericParameterTypes() : samTypes;
        java.lang.reflect.Type genericRet =
                uniqueMethod != null ? uniqueMethod.getGenericReturnType() : null;
        if (genericRet == null
                && jm.typeArgCapabilities() != null
                && !jm.typeArgCapabilities().isEmpty()) {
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
                genericParams,
                genericRet,
                uniqueMethod != null && uniqueMethod.isVarArgs(),
                false,
                instanceRecv,
                recvRef,
                calleeRef,
                argExprs,
                argLabels,
                argRefs,
                resType);
    }

    private static Method findUniqueMethodByArity(Class<?> owner, String name, int arity) {
        Method found = null;
        for (Method m : owner.getMethods()) {
            if (!m.isBridge() && m.getName().equals(name) && m.getParameterCount() == arity) {
                if (found != null) {
                    return null;
                }
                found = m;
            }
        }
        if (found != null) {
            return found;
        }
        for (Method m : owner.getDeclaredMethods()) {
            if (!m.isBridge() && m.getName().equals(name) && m.getParameterCount() == arity) {
                if (found != null) {
                    return null;
                }
                found = m;
            }
        }
        return found;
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
        ec.constructedJavaClasses.put(call.nodeId(), rc.getDeclaringClass());
        if (w.thrownJavaConstructors.contains(call.nodeId())) {
            profile = profile.asTerminating();
        }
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
                    JavaSamLowering.resolveRetainedContract(ec, jcv.type(), "<init>", resType);
            if (rc != null) {
                Type argType = w.effectiveType(argExprs[0]);
                List<CallTransfer.CallbackCandidate> candidates =
                        JavaSamLowering.buildRetainedCandidates(ec, argType, jcv.type());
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
            ValueRef fresh = w.flow.allocate(call.nodeId(), AliasHeapModel.Ownership.UNIQUE, null);
            if (!argRefs[0].isEmpty()) {
                w.flow.heap =
                        w.flow.heap.writeField(fresh, "$sam", argRefs[0], false, false, Set.of());
            }
            ec.adaptedSamSources.put(
                    call.nodeId(),
                    new EffectChecker.AdaptedSamSource(
                            Type.withoutNull(w.effectiveType(argExprs[0])),
                            JavaSamLowering.resolveBoundCallableId(w, argExprs[0])));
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
                        && (ec.javaResolver.throwsJavaError(owner, methodName, javaParamTypes)
                                || (profile.effects().isUnconstrained()
                                        && mayRunOverride(
                                                ec,
                                                w,
                                                owner,
                                                methodName,
                                                javaParamTypes,
                                                receiverExpr,
                                                recvRef)));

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
                    JavaSamLowering.resolveJavaParamSamClass(
                            javaParamTypes, genericParamTypes, varArgs, fixed, i, pIdx);
            List<CallTransfer.CallbackCandidate> candidates = List.of();
            if (samClass != null) {
                boolean unforwardedEnclosingCalling =
                        JavaSamLowering.isUnforwardedEnclosingCalling(w, resolver, argExprs[i]);
                if (unforwardedEnclosingCalling) {
                    candidates = List.of(CallTransfer.CallbackCandidate.UNKNOWN);
                } else {
                    candidates =
                            JavaSamLowering.buildSamCandidates(
                                    ec, w, argType, argRefs[i], samClass);
                }
                CallContract.RetainedContract rc =
                        !pm.borrow()
                                ? JavaSamLowering.resolveRetainedContract(
                                        ec, owner, methodName, resType)
                                : null;
                CallContract.CallbackInvocation inv =
                        rc != null
                                ? CallContract.CallbackInvocation.SYNCHRONOUS_AND_RETAINED
                                : CallContract.CallbackInvocation.SYNCHRONOUS;
                boolean curatedCalling = profile.callingParams().contains(pIdx);
                boolean inferredCalling = profile.inferredCallingParams().contains(pIdx);
                boolean explicitThreadsafeCalling =
                        profile.effects().hasExplicitAnnotations()
                                && profile.effects().declared().contains(Effect.THREADSAFE)
                                && curatedCalling;
                boolean exemptFromThreadsafe =
                        (pm.borrow() || profile.isDuringCall(pIdx)) && !explicitThreadsafeCalling;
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
                    } else if (!pm.borrow() || (inferredCalling && returnsNonPrim)) {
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
                if (!exemptFromThreadsafe) {
                    JavaSamLowering.checkJavaCallbackThreadsafety(
                            ec,
                            w,
                            owner,
                            methodName,
                            samClass,
                            argType,
                            w.capOf(argExprs[i]),
                            argRefs[i],
                            argExprs[i]);
                }
                if (sink == CallContract.CallbackReturnSink.STORED_INTO_RECEIVER
                        && recvType != null
                        && genericParamTypes != null
                        && pIdx < genericParamTypes.length
                        && samMethod != null) {
                    JavaSamLowering.checkStoredCallbackReturnCapability(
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
            if (samClass != null && JavaSamLowering.isSamCallableArg(argType, ec)) {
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
                                ? JavaSamLowering.resolveJavaReceiverTypeVarCap(tvHost, gpt)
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
            Type formalJavaType = null;
            if (javaParamTypes != null && pIdx < javaParamTypes.length) {
                Class<?> rawParam = javaParamTypes[pIdx];
                if (varArgs && pIdx == fixed && rawParam != null && rawParam.isArray()) {
                    rawParam = rawParam.getComponentType();
                }
                if (rawParam != null && !rawParam.isPrimitive()) {
                    formalJavaType = new JavaInstanceType(rawParam);
                }
            }
            if (formalJavaType != null
                    && genericParamTypes != null
                    && pIdx < genericParamTypes.length
                    && genericParamTypes[pIdx] instanceof java.lang.reflect.TypeVariable<?> tv) {
                Type tvHost =
                        recvType != null
                                ? recvType
                                : ("<init>".equals(methodName) ? resType : null);
                if (tvHost instanceof JavaInstanceType jiHost) {
                    java.lang.reflect.TypeVariable<?>[] hostVars =
                            jiHost.type().getTypeParameters();
                    for (int vi = 0;
                            vi < hostVars.length && vi < jiHost.typeArguments().size();
                            vi++) {
                        if (hostVars[vi].getName().equals(tv.getName())) {
                            formalJavaType = jiHost.typeArguments().get(vi);
                            break;
                        }
                    }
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
                            formalJavaType,
                            false,
                            -1,
                            candidates));
        }

        CallContract.ReturnRecipe recipe =
                buildJavaReturnRecipe(
                        ec, profile, owner, methodName, receiverExpr != null, argExprs, resType);
        boolean hasCallCheck = TypedExpr.checkedTypeOf(call) != null;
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
                && calleeType instanceof JavaMethodType jm
                && !jm.typeArgCapabilities().isEmpty()) {
            capHasReceiver = true;
            capRecvType =
                    new JavaInstanceType(jm.owner(), jm.typeArguments(), jm.typeArgCapabilities());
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
                        javaParamTypes,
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
            Set<AliasHeapModel.NodeId> exclude =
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

    private static Capability computeJavaCallReturnCap(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            JavaCallProfile profile,
            String methodName,
            Class<?>[] javaParamTypes,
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
            Capability elemCap =
                    JavaSamLowering.resolveJavaReceiverTypeVarCap(recvType, genericReturnType);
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
                constPassThroughCap(
                        ec,
                        w,
                        javaParamTypes,
                        genericParamTypes,
                        genericReturnType,
                        hasReceiver,
                        argExprs);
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
            EffectChecker ec,
            CoreEffectAnalyzer w,
            Class<?>[] javaParamTypes,
            java.lang.reflect.Type[] genericParamTypes,
            java.lang.reflect.Type genericReturnType,
            boolean hasReceiver,
            TypedExpr[] argExprs) {
        if (!(genericReturnType instanceof java.lang.reflect.TypeVariable<?>)
                || genericParamTypes == null
                || argExprs == null) {
            return null;
        }
        Capability out = null;
        int n = Math.min(argExprs.length, genericParamTypes.length);
        for (int i = 0; i < n; i++) {
            if (!hasReceiver && genericReturnType.equals(genericParamTypes[i])) {
                Capability ac = w.capOf(argExprs[i]);
                if (!ac.isMut()) {
                    out =
                            ac.isBorrowed() || out == Capability.CONST_BORROWED
                                    ? Capability.CONST_BORROWED
                                    : Capability.CONST_SHARED;
                }
            }
            if (javaParamTypes != null
                    && i < javaParamTypes.length
                    && javaParamTypes[i] != null
                    && JavaTypes.isFunctionalInterface(javaParamTypes[i])) {
                Method sam = JavaTypes.functionalMethod(javaParamTypes[i]);
                java.lang.reflect.Type samRet =
                        sam != null
                                ? JavaSamLowering.resolveSamReturnTypeInParam(
                                        sam, genericParamTypes[i])
                                : null;
                if (genericReturnType.equals(samRet)) {
                    for (Type m : Type.membersOf(Type.withoutNull(w.effectiveType(argExprs[i])))) {
                        if (m instanceof FunctionType fn
                                && !ec.javaResolver.isDeeplyImmutable(fn.result())) {
                            int cid = ec.callableIdOf(fn);
                            org.babblelang.analysis.model.CallableSummary sum =
                                    cid > 0 ? ec.summaries.get(cid) : null;
                            org.babblelang.analysis.typed.TypedCallable tc =
                                    cid > 0 ? w.tree.callable(cid) : null;
                            Capability cbRet =
                                    (tc != null && tc.declaredReturnType() == null && sum != null)
                                            ? sum.returnCapability()
                                            : fn.returnCapability();
                            if (cbRet != null && !cbRet.isMut()) {
                                out =
                                        cbRet.isBorrowed() || out == Capability.CONST_BORROWED
                                                ? Capability.CONST_BORROWED
                                                : Capability.CONST_SHARED;
                            }
                        }
                    }
                }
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
                && Type.withoutNull(argType) instanceof FunctionType fn
                && Type.withoutNull(fn.result()) instanceof Type.Array a) {
            arr = a;
        }
        return arr != null && RuntimeTypeOps.isArrayTypeErasedAtRuntime(arr) ? arr : null;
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
        Capability c =
                host != null ? JavaSamLowering.resolveJavaReceiverTypeVarCap(host, comp) : null;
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
        } else if (t instanceof JavaInstanceType ji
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
            Capability hostCap = JavaSamLowering.resolveJavaReceiverTypeVarCap(host, tv);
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
        if (type instanceof JavaInstanceType ji) {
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
            } else if (baseType instanceof JavaInstanceType ji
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
}
