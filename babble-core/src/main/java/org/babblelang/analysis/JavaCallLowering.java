package org.babblelang.analysis;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
    private JavaCallLowering() {}

    static boolean hasResolvedMethod(TypedExpr.CallJava cj) {
        return cj != null && cj.member() != null && cj.member().method() != null;
    }

    static Reachability.Origin evalResolvedCollectionMethod(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            CallTargetResolver resolver,
            TypedExpr.CallCollection call,
            String calleeLabel,
            Method m,
            boolean varArgs,
            boolean opaqueSlotStore,
            TypedExpr receiverExpr,
            Reachability.Origin recvOrig,
            TypedExpr[] argExprs,
            String[] argLabels,
            Reachability.Origin[] argOrigins,
            Type resType) {
        EffectChecker.JavaCallProfile profile =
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
                varArgs,
                opaqueSlotStore && profile.shallow(),
                receiverExpr,
                recvOrig,
                Reachability.Origin.IMMUTABLE,
                argExprs,
                argLabels,
                argOrigins,
                resType);
    }

    static Reachability.Origin tryEvalJavaCall(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            CallTargetResolver resolver,
            TypedExpr call,
            String calleeLabel,
            Type calleeType,
            TypedExpr receiverExpr,
            Reachability.Origin recvOrig,
            Reachability.Origin calleeOrig,
            TypedExpr[] argExprs,
            String[] argLabels,
            Reachability.Origin[] argOrigins,
            Type resType) {
        if (call instanceof TypedExpr.CallJava cj && cj.member() != null) {
            if (cj.member().method() != null) {
                return evalResolvedMethod(
                        ec,
                        w,
                        resolver,
                        cj,
                        calleeLabel,
                        cj.member().method(),
                        cj.isVarArgs(),
                        receiverExpr,
                        recvOrig,
                        calleeOrig,
                        argExprs,
                        argLabels,
                        argOrigins,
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
                        argOrigins,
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
                    recvOrig,
                    calleeOrig,
                    argExprs,
                    argLabels,
                    argOrigins,
                    resType);
        }
        if (calleeType instanceof Type.JavaClassValue jcv) {
            return evalClassValueCall(
                    ec,
                    w,
                    resolver,
                    call,
                    calleeLabel,
                    jcv,
                    argExprs,
                    argLabels,
                    argOrigins,
                    resType);
        }
        return null;
    }

    static Reachability.Origin evalResolvedMethod(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            CallTargetResolver resolver,
            TypedExpr call,
            String calleeLabel,
            Method rm,
            boolean varArgs,
            TypedExpr receiverExpr,
            Reachability.Origin recvOrig,
            Reachability.Origin calleeOrig,
            TypedExpr[] argExprs,
            String[] argLabels,
            Reachability.Origin[] argOrigins,
            Type resType) {
        EffectChecker.JavaCallProfile profile =
                ec.javaResolver.resolveJavaMethodProfile(rm.getDeclaringClass(), rm.getName(), rm);
        TypedExpr instanceRecv = Modifier.isStatic(rm.getModifiers()) ? null : receiverExpr;
        return applyJavaCall(
                ec,
                w,
                resolver,
                call,
                calleeLabel,
                profile,
                rm.getDeclaringClass(),
                rm.getName(),
                rm.getParameterTypes(),
                rm.getGenericParameterTypes(),
                varArgs,
                false,
                instanceRecv,
                recvOrig,
                calleeOrig,
                argExprs,
                argLabels,
                argOrigins,
                resType);
    }

    static Reachability.Origin evalDynamicMethod(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            CallTargetResolver resolver,
            TypedExpr call,
            String calleeLabel,
            Type.JavaMethod jm,
            TypedExpr receiverExpr,
            Reachability.Origin recvOrig,
            Reachability.Origin calleeOrig,
            TypedExpr[] argExprs,
            String[] argLabels,
            Reachability.Origin[] argOrigins,
            Type resType) {
        EffectChecker.JavaCallProfile profile =
                ec.javaResolver.resolveJavaMethodProfile(jm.owner(), jm.name(), null);
        Class<?>[] samTypes = findOverloadSamTypes(jm.owner(), jm.name(), argExprs.length);
        boolean isClassRecv =
                receiverExpr != null && receiverExpr.type() instanceof Type.JavaClassValue;
        return applyJavaCall(
                ec,
                w,
                resolver,
                call,
                calleeLabel,
                profile,
                jm.owner(),
                jm.name(),
                samTypes,
                samTypes,
                false,
                false,
                isClassRecv ? null : receiverExpr,
                recvOrig,
                calleeOrig,
                argExprs,
                argLabels,
                argOrigins,
                resType);
    }

    static Reachability.Origin evalResolvedConstructor(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            CallTargetResolver resolver,
            TypedExpr call,
            String calleeLabel,
            Constructor<?> rc,
            boolean varArgs,
            TypedExpr[] argExprs,
            String[] argLabels,
            Reachability.Origin[] argOrigins,
            Type resType) {
        EffectChecker.JavaCallProfile profile =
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
                varArgs,
                false,
                null,
                Reachability.Origin.IMMUTABLE,
                Reachability.Origin.IMMUTABLE,
                argExprs,
                argLabels,
                argOrigins,
                resType);
    }

    static Reachability.Origin evalClassValueCall(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            CallTargetResolver resolver,
            TypedExpr call,
            String calleeLabel,
            Type.JavaClassValue jcv,
            TypedExpr[] argExprs,
            String[] argLabels,
            Reachability.Origin[] argOrigins,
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
                                argOrigins[0],
                                argOrigins[0],
                                false,
                                false,
                                false,
                                true,
                                false,
                                -1,
                                candidates);
                CallTransfer.apply(
                        contract,
                        CallTransfer.CallSiteInput.receiverless(
                                call,
                                calleeLabel,
                                Type.NULL,
                                Reachability.Origin.IMMUTABLE,
                                List.of(arg)),
                        w.state,
                        w);
            }
            return argOrigins[0];
        }
        EffectChecker.JavaCallProfile profile =
                ec.javaResolver.resolveJavaConstructorProfile(jcv.type(), null);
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
                false,
                false,
                null,
                Reachability.Origin.IMMUTABLE,
                Reachability.Origin.IMMUTABLE,
                argExprs,
                argLabels,
                argOrigins,
                resType);
    }

    private static Reachability.Origin applyJavaCall(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            CallTargetResolver resolver,
            TypedExpr call,
            String calleeLabel,
            EffectChecker.JavaCallProfile profile,
            Class<?> owner,
            String methodName,
            Class<?>[] javaParamTypes,
            java.lang.reflect.Type[] genericParamTypes,
            boolean varArgs,
            boolean opaqueSlotStore,
            TypedExpr receiverExpr,
            Reachability.Origin recvOrig,
            Reachability.Origin calleeOrig,
            TypedExpr[] argExprs,
            String[] argLabels,
            Reachability.Origin[] argOrigins,
            Type resType) {
        if (resType == Type.ERROR) {
            return Reachability.Origin.IMMUTABLE;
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
        effects = applyStringCharSequenceEffects(ec, w, owner, methodName, argExprs, effects);
        boolean throwsJavaError =
                !profile.effects().isNothrow()
                        && owner != null
                        && (owner.isInterface()
                                || Modifier.isAbstract(owner.getModifiers())
                                || owner == java.util.Collections.class
                                || owner == java.util.Arrays.class
                                || java.util.Collection.class.isAssignableFrom(owner)
                                || java.util.Map.class.isAssignableFrom(owner)
                                || owner == java.util.Optional.class);

        boolean frozenBorrowRecv = profile.borrowReceiver() || profile.effects().isPure();
        boolean recvCanEscape =
                !frozenBorrowRecv
                        && !(profile.purity().mutatesNothing()
                                && ec.javaResolver.isDeeplyImmutable(resType)
                                && (owner == null || !Throwable.class.isAssignableFrom(owner)));
        boolean effectiveBorrowRecv =
                (recvType != null && EffectEscapeRules.containsFrozen(recvType))
                        ? frozenBorrowRecv
                        : !recvCanEscape;
        CallContract.SlotMode recvMode =
                new CallContract.SlotMode(
                        profile.mutReceiver(),
                        profile.shallow(),
                        effectiveBorrowRecv,
                        false,
                        profile.readsReceiver());
        if (profile.mutReceiver() && receiverExpr == null && !effects.mutThis()) {
            effects =
                    EffectSet.ofInferred(
                            EffectSet.copySet(effects.effects()),
                            true,
                            effects.borrowThis(),
                            effects.uniqueResult(),
                            effects.terminating());
        }

        int fixed = varArgs && javaParamTypes != null ? javaParamTypes.length - 1 : -1;
        List<CallTransfer.CallArg> callArgs = new ArrayList<>(argExprs.length);
        List<CallContract.CallbackClause> callbacks = new ArrayList<>();
        for (int i = 0; i < argExprs.length; i++) {
            Type argType = w.effectiveType(argExprs[i]);
            int pIdx = varArgs && fixed >= 0 ? Math.min(i, fixed) : i;
            CallContract.SlotMode pm =
                    pIdx < profile.paramModes().length
                            ? profile.paramModes()[pIdx]
                            : CallContract.SlotMode.SHARED_READ;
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
                    candidates = buildSamCandidates(ec, w, argType, argOrigins[i], samClass);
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
                if (curatedCalling) {
                    if (samArity > 0) {
                        argFlow = CallContract.CallbackArgFlow.recvElements(samArity);
                    }
                    if (profile.storesCallback()) {
                        sink = CallContract.CallbackReturnSink.STORED_INTO_RECEIVER;
                    }
                } else {
                    if (receiverExpr != null
                            && profile.mutReceiver()
                            && samMethod != null
                            && samMethod.getReturnType() != void.class
                            && !samMethod.getReturnType().isPrimitive()) {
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
                callbacks.add(new CallContract.CallbackClause(pIdx, inv, false, argFlow, sink, rc));
            }
            callArgs.add(
                    new CallTransfer.CallArg(
                            pIdx,
                            "#" + pIdx,
                            argLabels[i],
                            argExprs[i],
                            argType,
                            argOrigins[i],
                            argOrigins[i],
                            false,
                            false,
                            false,
                            false,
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
                        profile.paramModes(),
                        varArgs,
                        callbacks,
                        recipe,
                        false,
                        keepFreshRecvOnEscape,
                        opaqueSlotStore);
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
                        recvOrig,
                        calleeOrig != null ? calleeOrig : Reachability.Origin.IMMUTABLE,
                        false,
                        callArgs,
                        Map.of());
        return CallTransfer.apply(contract, input, w.state, w);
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
            Type baseType = Type.withoutNull(TypeAlgebra.unwrapFrozen(argType));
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
            EffectChecker.JavaCallProfile profile,
            Class<?> owner,
            String methodName,
            boolean hasReceiver,
            TypedExpr[] argExprs,
            Type resType) {
        if (ec.javaResolver.isDeeplyImmutable(resType)) {
            return CallContract.ReturnRecipe.IMMUTABLE;
        }
        BitSet allArgs = new BitSet(argExprs.length);
        if (argExprs.length > 0) {
            allArgs.set(0, argExprs.length);
        }
        boolean aliasesElements =
                owner == java.util.Collections.class && "nCopies".equals(methodName);
        if (profile.fresh() || profile.effects().uniqueResult()) {
            return new CallContract.ReturnRecipe.Fresh(
                    allArgs, hasReceiver, !aliasesElements, aliasesElements);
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
        if ("<init>".equals(methodName)
                || JavaEffectResolver.isCollectionFactoryMethod(owner, methodName)) {
            if (deterministicCall) {
                return new CallContract.ReturnRecipe.Fresh(
                        allArgs, false, !aliasesElements, aliasesElements);
            }
            return new CallContract.ReturnRecipe.External(false, new BitSet(0));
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
        for (Type r : Type.membersOf(TypeAlgebra.unwrapFrozen(Type.withoutNull(resType)))) {
            Class<?> rc = JavaTypeBridge.javaClassOf(TypeAlgebra.unwrapFrozen(r));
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
        EffectChecker.JavaCallProfile resolvedProfile =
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
        return buildSamCandidates(ec, null, argType, Reachability.Origin.IMMUTABLE, samClass);
    }

    static List<CallTransfer.CallbackCandidate> buildSamCandidates(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            Type argType,
            Reachability.Origin argOrig,
            Class<?> samClass) {
        List<CallTransfer.CallbackCandidate> out = new ArrayList<>();
        Method sam = JavaTypes.functionalMethod(samClass);
        for (Type m : Type.membersOf(argType)) {
            if (m == Type.ERROR || m == Type.NULL) {
                continue;
            }
            Type unwrapped = TypeAlgebra.unwrapFrozen(m);
            CallTransfer.CallbackCandidate cand =
                    buildSingleSamCandidate(ec, w, unwrapped, argOrig, sam);
            out.add(cand);
        }
        return out;
    }

    private static List<CallTransfer.CallbackCandidate> buildRetainedCandidates(
            EffectChecker ec, Type argType, Class<?> samClass) {
        return buildSamCandidates(ec, null, argType, Reachability.Origin.IMMUTABLE, samClass);
    }

    private static CallTransfer.CallbackCandidate buildSingleSamCandidate(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            Type unwrapped,
            Reachability.Origin argOrig,
            Method sam) {
        if (unwrapped instanceof Type.Intersection inter) {
            for (Type part : inter.members()) {
                CallTransfer.CallbackCandidate c =
                        buildSingleSamCandidate(
                                ec, w, TypeAlgebra.unwrapFrozen(part), argOrig, sam);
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
                EffectChecker.CallableSummary sum = ec.summaries.get(cid);
                Reachability.Origin retOrig =
                        immRet
                                ? Reachability.Origin.IMMUTABLE
                                : computeCandidateReturnOrigin(ec, w, cid, sum, argOrig);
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
                        retOrig,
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
                    immRet || argOrig == null
                            ? Reachability.Origin.IMMUTABLE
                            : argOrig.flattenElements(),
                    immRet,
                    EffectChecker.EMPTY_SUMMARY_BITS);
        }
        if (unwrapped instanceof Type.Instance inst && sam != null) {
            TypeDescriptor.Member impl = ec.host.findMember(inst.descriptor(), sam.getName());
            int implCid = impl != null ? ec.host.memberCallableId(impl) : 0;
            if (implCid > 0 && ec.summaries.containsKey(implCid)) {
                EffectChecker.CallableSummary sum = ec.summaries.get(implCid);
                Reachability.Origin retOrig =
                        (sum.returnThis() || sum.returnExternal()) && argOrig != null
                                ? argOrig.flattenElements()
                                : Reachability.Origin.IMMUTABLE;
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
                        retOrig,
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
                        immRet || argOrig == null
                                ? Reachability.Origin.IMMUTABLE
                                : argOrig.flattenElements(),
                        immRet,
                        EffectChecker.EMPTY_SUMMARY_BITS);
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
                        Reachability.Origin.IMMUTABLE);
            }
        }
        return CallTransfer.CallbackCandidate.UNKNOWN;
    }

    static Reachability.Origin computeCandidateReturnOrigin(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            int targetCid,
            EffectChecker.CallableSummary sum,
            Reachability.Origin argOrig) {
        Reachability.Origin out = Reachability.Origin.IMMUTABLE;
        Set<BindingId> retLocals = targetCid > 0 ? ec.returnedFrameLocals.get(targetCid) : null;
        if (w != null && retLocals != null && !retLocals.isEmpty()) {
            for (BindingId decl : retLocals) {
                Reachability.Origin cap =
                        w.flow.env.getOrDefault(decl, Reachability.Origin.ofExternal(decl, false));
                if (cap != Reachability.Origin.IMMUTABLE) {
                    out =
                            out == Reachability.Origin.IMMUTABLE
                                    ? cap.flattenElements()
                                    : out.join(cap.flattenElements());
                }
            }
        } else if (sum != null
                && sum.returnExternal()
                && argOrig != null
                && argOrig != Reachability.Origin.IMMUTABLE) {
            out = argOrig.flattenElements();
        }
        if (sum != null && sum.returnThis() && argOrig != null && argOrig.capture != null) {
            for (Reachability.CapturedSlot slot : argOrig.capture.slots()) {
                Reachability.Origin flat = slot.origin().flattenElements();
                out = out == Reachability.Origin.IMMUTABLE ? flat : out.join(flat);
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
}
