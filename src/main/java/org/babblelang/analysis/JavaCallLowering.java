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
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.effects.Effect;
import org.babblelang.parser.BabbleParser;
import org.babblelang.runtime.jvm.JavaTypes;

/**
 * Reflection-aware adapter lowering Java methods, constructors, and functional interface SAM
 * wrappers into ANTLR-free {@link CallContract} + {@link CallTransfer.CallSiteInput} bundles for
 * {@link CallTransfer#apply} ({@code BIP052-D1}, {@code BIP052-I3}).
 *
 * <p>Absorbs {@code CallEffectAnalyzer.applyJavaCall}, {@code propagateSamCallbackEffects}, and
 * {@code JavaCallResultOrigins}.
 */
final class JavaCallLowering {
    private JavaCallLowering() {}

    /**
     * Lowers any Java method, constructor, or SAM wrapper call to {@link CallContract} + {@link
     * CallTransfer#apply}, or returns {@code null} if {@code call} is not a Java call.
     */
    static Reachability.Origin tryEvalJavaCall(
            EffectChecker ec,
            EffectBodyWalker w,
            CallTargetResolver resolver,
            ParserRuleContext call,
            BabbleParser.ExpressionContext calleeExpr,
            Type calleeType,
            BabbleParser.ExpressionContext receiverExpr,
            Reachability.Origin recvOrig,
            Reachability.Origin calleeOrig,
            BabbleParser.ExpressionContext[] argExprs,
            Reachability.Origin[] argOrigins,
            Type resType) {
        Method rm = ec.checker.resolvedJavaMethodOf(call);
        if (rm != null) {
            return evalResolvedMethod(
                    ec,
                    w,
                    resolver,
                    call,
                    calleeExpr,
                    rm,
                    receiverExpr,
                    recvOrig,
                    calleeOrig,
                    argExprs,
                    argOrigins,
                    resType);
        }
        if (calleeType instanceof Type.JavaMethod jm) {
            return evalDynamicMethod(
                    ec,
                    w,
                    resolver,
                    call,
                    calleeExpr,
                    jm,
                    receiverExpr,
                    recvOrig,
                    calleeOrig,
                    argExprs,
                    argOrigins,
                    resType);
        }
        Constructor<?> rc = ec.checker.resolvedJavaConstructorOf(call);
        if (rc != null) {
            return evalResolvedConstructor(
                    ec, w, resolver, call, calleeExpr, rc, argExprs, argOrigins, resType);
        }
        if (calleeType instanceof Type.JavaClassValue jcv) {
            return evalClassValueCall(
                    ec, w, resolver, call, calleeExpr, jcv, argExprs, argOrigins, resType);
        }
        return null;
    }

    static Reachability.Origin evalResolvedMethod(
            EffectChecker ec,
            EffectBodyWalker w,
            CallTargetResolver resolver,
            ParserRuleContext call,
            BabbleParser.ExpressionContext calleeExpr,
            Method rm,
            BabbleParser.ExpressionContext receiverExpr,
            Reachability.Origin recvOrig,
            Reachability.Origin calleeOrig,
            BabbleParser.ExpressionContext[] argExprs,
            Reachability.Origin[] argOrigins,
            Type resType) {
        EffectChecker.JavaCallProfile profile =
                ec.javaResolver.resolveJavaMethodProfile(rm.getDeclaringClass(), rm.getName(), rm);
        BabbleParser.ExpressionContext instanceRecv =
                Modifier.isStatic(rm.getModifiers()) ? null : receiverExpr;
        return applyJavaCall(
                ec,
                w,
                resolver,
                call,
                calleeExpr,
                profile,
                rm.getDeclaringClass(),
                rm.getName(),
                rm.getParameterTypes(),
                rm.getGenericParameterTypes(),
                ec.checker.isResolvedJavaVarArgs(call),
                instanceRecv,
                recvOrig,
                calleeOrig,
                argExprs,
                argOrigins,
                resType);
    }

    static Reachability.Origin evalDynamicMethod(
            EffectChecker ec,
            EffectBodyWalker w,
            CallTargetResolver resolver,
            ParserRuleContext call,
            BabbleParser.ExpressionContext calleeExpr,
            Type.JavaMethod jm,
            BabbleParser.ExpressionContext receiverExpr,
            Reachability.Origin recvOrig,
            Reachability.Origin calleeOrig,
            BabbleParser.ExpressionContext[] argExprs,
            Reachability.Origin[] argOrigins,
            Type resType) {
        EffectChecker.JavaCallProfile profile =
                ec.javaResolver.resolveJavaMethodProfile(jm.owner(), jm.name(), null);
        Class<?>[] samTypes = findOverloadSamTypes(jm.owner(), jm.name(), argExprs.length);
        boolean isClassRecv =
                receiverExpr != null
                        && ec.checker.rawTypeOf(receiverExpr) instanceof Type.JavaClassValue;
        return applyJavaCall(
                ec,
                w,
                resolver,
                call,
                calleeExpr,
                profile,
                jm.owner(),
                jm.name(),
                samTypes,
                samTypes,
                false,
                isClassRecv ? null : receiverExpr,
                recvOrig,
                calleeOrig,
                argExprs,
                argOrigins,
                resType);
    }

    static Reachability.Origin evalResolvedConstructor(
            EffectChecker ec,
            EffectBodyWalker w,
            CallTargetResolver resolver,
            ParserRuleContext call,
            BabbleParser.ExpressionContext calleeExpr,
            Constructor<?> rc,
            BabbleParser.ExpressionContext[] argExprs,
            Reachability.Origin[] argOrigins,
            Type resType) {
        EffectChecker.JavaCallProfile profile =
                ec.javaResolver.resolveJavaConstructorProfile(rc.getDeclaringClass(), rc);
        return applyJavaCall(
                ec,
                w,
                resolver,
                call,
                calleeExpr,
                profile,
                rc.getDeclaringClass(),
                "<init>",
                rc.getParameterTypes(),
                rc.getGenericParameterTypes(),
                ec.checker.isResolvedJavaVarArgs(call),
                null,
                Reachability.Origin.IMMUTABLE,
                Reachability.Origin.IMMUTABLE,
                argExprs,
                argOrigins,
                resType);
    }

    static Reachability.Origin evalClassValueCall(
            EffectChecker ec,
            EffectBodyWalker w,
            CallTargetResolver resolver,
            ParserRuleContext call,
            BabbleParser.ExpressionContext calleeExpr,
            Type.JavaClassValue jcv,
            BabbleParser.ExpressionContext[] argExprs,
            Reachability.Origin[] argOrigins,
            Type resType) {
        if (jcv.type().isInterface()
                && argExprs.length == 1
                && JavaTypes.isFunctionalInterface(jcv.type())) {
            // Explicit SAM wrapper `Comparator(fn)`: pure to construct, checks retained contract.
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
                                argExprs[0].getText(),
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
                                calleeExpr.getText(),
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
                calleeExpr,
                profile,
                jcv.type(),
                "<init>",
                null,
                null,
                false,
                null,
                Reachability.Origin.IMMUTABLE,
                Reachability.Origin.IMMUTABLE,
                argExprs,
                argOrigins,
                resType);
    }

    private static Reachability.Origin applyJavaCall(
            EffectChecker ec,
            EffectBodyWalker w,
            CallTargetResolver resolver,
            ParserRuleContext call,
            BabbleParser.ExpressionContext calleeExpr,
            EffectChecker.JavaCallProfile profile,
            Class<?> owner,
            String methodName,
            Class<?>[] javaParamTypes,
            java.lang.reflect.Type[] genericParamTypes,
            boolean varArgs,
            BabbleParser.ExpressionContext receiverExpr,
            Reachability.Origin recvOrig,
            Reachability.Origin calleeOrig,
            BabbleParser.ExpressionContext[] argExprs,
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
            // A container's toString / hashCode runs its elements' (BIP032 J2).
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
        // Bound mut Java method called without receiver (e.g. `adder()("y")`): carry mutThis on
        // contract effects so Step 1 charges external/captured receiver mutation.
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
                        isUnforwardedEnclosingCalling(ec, w, resolver, argExprs[i]);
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
                            argExprs[i].getText(),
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
        CallContract contract =
                new CallContract(
                        effects,
                        throwsJavaError,
                        profile.explicitNothrow(),
                        ec.checker.hasCallCheck(call),
                        true,
                        Set.of(),
                        Set.of(),
                        recvMode,
                        profile.paramModes(),
                        varArgs,
                        callbacks,
                        recipe,
                        false);
        CallTransfer.CallSiteInput input =
                new CallTransfer.CallSiteInput(
                        call,
                        calleeExpr.getText(),
                        methodName,
                        resType,
                        receiverExpr != null,
                        false,
                        receiverExpr,
                        receiverExpr != null ? receiverExpr.getText() : null,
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

    /**
     * {@code String.contains(CharSequence)}, {@code String.replace(CharSequence, CharSequence)},
     * and {@code String.join(...)} invoke {@code toString()} on their {@code CharSequence}
     * arguments ({@code BIP032} `J2`).
     */
    private static EffectSet applyStringCharSequenceEffects(
            EffectChecker ec,
            EffectBodyWalker w,
            Class<?> owner,
            String methodName,
            BabbleParser.ExpressionContext[] argExprs,
            EffectSet base) {
        if (owner != String.class
                || (!"replace".equals(methodName)
                        && !"contains".equals(methodName)
                        && !"join".equals(methodName))) {
            return base;
        }
        EffectSet out = base;
        for (BabbleParser.ExpressionContext argExpr : argExprs) {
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
            BabbleParser.ExpressionContext[] argExprs,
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
            EffectBodyWalker w,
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
            EffectBodyWalker w,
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
            BabbleParser.FunctionLiteralContext lit = ec.checker.literalOf(fn);
            boolean immRet = ec.javaResolver.isDeeplyImmutable(fn.result());
            if (lit != null && ec.summaries.containsKey(lit)) {
                EffectChecker.CallableSummary sum = ec.summaries.get(lit);
                Reachability.Origin retOrig =
                        immRet
                                ? Reachability.Origin.IMMUTABLE
                                : computeCandidateReturnOrigin(ec, w, lit, sum, argOrig);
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
            TypeNode.Member impl = ec.checker.findMemberOnNode(inst.node(), sam.getName());
            if (impl != null && impl.function != null && ec.summaries.containsKey(impl.function)) {
                EffectChecker.CallableSummary sum = ec.summaries.get(impl.function);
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
                    && ec.checker.memberTypeForEffects(inst.node(), impl)
                            instanceof Type.Function tf) {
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
            EffectBodyWalker w,
            BabbleParser.FunctionLiteralContext lit,
            EffectChecker.CallableSummary sum,
            Reachability.Origin argOrig) {
        Reachability.Origin out = Reachability.Origin.IMMUTABLE;
        Set<ParserRuleContext> retLocals = lit != null ? ec.returnedFrameLocals.get(lit) : null;
        if (w != null && retLocals != null && !retLocals.isEmpty()) {
            for (ParserRuleContext decl : retLocals) {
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
            EffectChecker ec,
            EffectBodyWalker w,
            CallTargetResolver resolver,
            BabbleParser.ExpressionContext argExpr) {
        if (argExpr == null || resolver.isForwardedParamExpr(argExpr)) {
            return false;
        }
        BabbleParser.ExpressionContext unwrappedArg = EffectBodyWalker.unwrapParens(argExpr);
        if (unwrappedArg instanceof BabbleParser.SelectorContext s && s.expression() == null) {
            Object resolved =
                    ec.checker.resolveNameForEffects(
                            s.ID().getText(), ec.checker.occurrenceScopeOf(s));
            return resolved instanceof BabbleParser.FnParamContext param
                    && EffectModifiers.isEnclosingCallingParam(w.owner, param);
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
