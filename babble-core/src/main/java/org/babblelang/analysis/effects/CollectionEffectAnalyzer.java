package org.babblelang.analysis.effects;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.babblelang.analysis.effects.AliasHeapModel.ValueRef;
import org.babblelang.analysis.interop.JavaEffectResolver;
import org.babblelang.analysis.model.CallContract;
import org.babblelang.analysis.model.CallableSummary;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.CoreCollectionSpec;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.JavaCallProfile;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.ThrowSite;
import org.babblelang.analysis.model.ThrowSite.ThrowReason;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.effects.Effect;

/**
 * AST-free core collection, array, and range call-site lowering onto {@link CallContract} + {@link
 * CallTransfer#apply} ({@code BIP052-D1}, {@code BIP052-I3}, {@code BIP053-I1}).
 */
final class CollectionEffectAnalyzer {
    private CollectionEffectAnalyzer() {}

    private static final EffectSet PURE_NOTHROW =
            EffectSet.ofInferred(
                    EnumSet.of(
                            Effect.PURE,
                            Effect.HERMETIC,
                            Effect.DETERMINISTIC,
                            Effect.NOTHROW,
                            Effect.THREADSAFE),
                    false,
                    true,
                    false,
                    true);

    private static final EffectSet ALLOC_NOTHROW =
            EffectSet.ofInferred(
                    EnumSet.of(
                            Effect.HERMETIC,
                            Effect.DETERMINISTIC,
                            Effect.NOTHROW,
                            Effect.THREADSAFE),
                    false,
                    true,
                    false,
                    true);

    private static final EffectSet ALLOC_THROWING =
            EffectSet.ofInferred(
                    EnumSet.of(Effect.HERMETIC, Effect.DETERMINISTIC, Effect.THREADSAFE),
                    false,
                    true,
                    false,
                    true);

    static EvalResult evalCoreCollectionCall(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            String kind,
            TypedExpr call,
            List<TypedExpr.CallArg> paramsList) {
        return evalCoreCollectionCall(ec, w, kind, call, paramsList, false);
    }

    static EvalResult evalCoreCollectionCall(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            String kind,
            TypedExpr call,
            List<TypedExpr.CallArg> paramsList,
            boolean listInitFn) {
        TypedExpr[] argExprs = new TypedExpr[paramsList.size()];
        ValueRef[] argRefs = new ValueRef[paramsList.size()];
        for (int i = 0; i < paramsList.size(); i++) {
            argExprs[i] = paramsList.get(i).expr();
            argRefs[i] = w.eval(argExprs[i]).ref();
            w.flow.pushOperand(argRefs[i]);
        }
        try {
            if ("array".equals(kind)) {
                return evalArrayFactoryCall(ec, w, call, paramsList, argExprs, argRefs);
            }
            CoreCollectionSpec spec = CoreCollectionSpec.of(kind);
            if (spec == CoreCollectionSpec.TUPLE) {
                return TupleEffectAnalyzer.evalTupleCall(
                        ec, w, call, paramsList, argExprs, argRefs);
            }
            if (spec == CoreCollectionSpec.ENTRY) {
                return evalEntryCall(ec, w, call, paramsList, argExprs, argRefs);
            }
            return evalMutableCollectionFactoryCall(
                    ec, w, spec, call, paramsList, argExprs, argRefs, listInitFn);
        } finally {
            w.flow.popOperands(paramsList.size());
        }
    }

    private static EvalResult evalEntryCall(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            TypedExpr call,
            List<TypedExpr.CallArg> paramsList,
            TypedExpr[] argExprs,
            ValueRef[] argRefs) {
        boolean immutableEntry = true;
        CallContract.SlotMode[] modes = new CallContract.SlotMode[argExprs.length];
        List<CallTransfer.CallArg> callArgs = new ArrayList<>(argExprs.length);
        BitSet absorbed = new BitSet(argExprs.length);
        for (int i = 0; i < argExprs.length; i++) {
            Type argType = w.effectiveType(argExprs[i]);
            boolean imm = ec.javaResolver.isDeeplyImmutable(argType);
            if (!imm) {
                immutableEntry = false;
                absorbed.set(i);
            }
            modes[i] =
                    imm
                            ? CallContract.SlotMode.IMMUTABLE_BORROW
                            : new CallContract.SlotMode(false, false, false, false, false);
            Capability entryCap =
                    call.type() instanceof JavaInstanceType ji
                                    && i < ji.typeArgCapabilities().size()
                            ? ji.typeArgCapabilities().get(i)
                            : null;
            callArgs.add(
                    simplePreservingArg(
                            w,
                            i,
                            w.tree.textOf(paramsList.get(i).argSpan()),
                            argExprs[i],
                            argType,
                            argRefs[i],
                            entryCap,
                            List.of()));
        }
        CallContract contract =
                new CallContract(
                        immutableEntry ? PURE_NOTHROW : ALLOC_NOTHROW,
                        false,
                        true,
                        false,
                        false,
                        Set.of(),
                        Set.of(),
                        null,
                        modes,
                        false,
                        List.of(),
                        immutableEntry
                                ? CallContract.ReturnRecipe.IMMUTABLE
                                : new CallContract.ReturnRecipe.Fresh(absorbed, false, false),
                        false);
        ValueRef out =
                CallTransfer.apply(
                        contract,
                        CallTransfer.CallSiteInput.receiverless(
                                call,
                                "entry",
                                immutableEntry ? Type.INT : Type.ANY,
                                ValueRef.EMPTY,
                                callArgs),
                        w.state,
                        w);
        return EvalResult.of(out, immutableEntry ? Capability.CONST_SHARED : Capability.MUT_UNIQUE);
    }

    private static EvalResult evalArrayFactoryCall(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            TypedExpr call,
            List<TypedExpr.CallArg> paramsList,
            TypedExpr[] argExprs,
            ValueRef[] argRefs) {
        EffectSet eff =
                (paramsList.size() == 1
                                        || (paramsList.size() == 2
                                                && "init".equals(paramsList.get(1).namedParam())))
                                && paramsList.get(0).namedParam() == null
                                && EffectEscapeRules.isNonNegativeIntegerExpr(
                                        argExprs[0], w.effectiveType(argExprs[0]))
                        ? ALLOC_NOTHROW
                        : ALLOC_THROWING;
        boolean terminating = true;
        CallContract.SlotMode[] modes = new CallContract.SlotMode[paramsList.size()];
        List<CallTransfer.CallArg> callArgs = new ArrayList<>(paramsList.size());
        List<CallContract.CallbackClause> callbacks = new ArrayList<>();
        BitSet absorbed = new BitSet(paramsList.size());
        Capability arrElemCap =
                call.type() instanceof Type.Array resArr ? resArr.elementCapability() : null;
        Type arrElemType = call.type() instanceof Type.Array resArr ? resArr.element() : null;
        for (int i = 0; i < paramsList.size(); i++) {
            TypedExpr.CallArg p = paramsList.get(i);
            String name = p.namedParam();
            Type rawType = w.effectiveType(argExprs[i]);
            List<CallTransfer.CallbackCandidate> candidates = List.of();
            Capability expectedCap = null;
            Type expectedType = null;
            if ("from".equals(name)) {
                modes[i] = CallContract.SlotMode.CONST_BORROW;
                Type fromType = rawType;
                boolean staysUnique = true;
                if (fromType instanceof Type.Array arr) {
                    staysUnique = ec.javaResolver.isDeeplyImmutable(arr.element());
                } else if (fromType instanceof JavaInstanceType ji) {
                    if (java.lang.Iterable.class.isAssignableFrom(ji.type())) {
                        JavaCallProfile iterProf =
                                ec.javaResolver.resolveJavaMethodProfile(
                                        ji.type(),
                                        "iterator",
                                        JavaEffectResolver.lookupPublicMethod(
                                                ji.type(), "iterator"));
                        eff = CallContract.joinEffects(eff, iterProf.effects());
                        if (!iterProf.effects().isHermetic()) {
                            terminating = false;
                        }
                    }
                    if (!ji.typeArguments().isEmpty()) {
                        for (Type ta : ji.typeArguments()) {
                            if (!ec.javaResolver.isDeeplyImmutable(ta)) {
                                staysUnique = false;
                            }
                        }
                    } else {
                        staysUnique = false;
                    }
                } else if (fromType instanceof InstanceType inst) {
                    applyBabbleIteratorFromEffects(ec, w, inst, argRefs[i], argExprs[i]);
                    staysUnique = false;
                    terminating = false;
                } else {
                    staysUnique = false;
                    terminating = false;
                }
                if (!staysUnique) {
                    absorbed.set(i);
                }
            } else if ("init".equals(name)) {
                boolean imm = ec.javaResolver.isDeeplyImmutable(rawType);
                modes[i] =
                        imm
                                ? CallContract.SlotMode.IMMUTABLE_BORROW
                                : new CallContract.SlotMode(false, false, false, false, false);
                if (!imm) {
                    absorbed.set(i);
                    expectedCap =
                            arrElemCap != null && !arrElemCap.isUnique()
                                    ? arrElemCap
                                    : Capability.CONST_SHARED;
                    expectedType = arrElemType;
                }
            } else if (i == paramsList.size() - 1
                    && name == null
                    && !Type.isIntegralScalar(rawType)) {
                modes[i] = CallContract.SlotMode.CONST_BORROW;
                candidates = w.calls.contracts.buildBabbleCallbackCandidates(rawType, argRefs[i]);
                callbacks.add(
                        new CallContract.CallbackClause(
                                i,
                                CallContract.CallbackInvocation.SYNCHRONOUS,
                                true,
                                null,
                                CallContract.CallbackReturnSink.RETURNED,
                                null));
            } else {
                modes[i] = CallContract.SlotMode.IMMUTABLE_BORROW;
            }
            callArgs.add(
                    simplePreservingArg(
                            w,
                            i,
                            w.tree.textOf(p.argSpan()),
                            argExprs[i],
                            rawType,
                            argRefs[i],
                            expectedCap,
                            expectedType,
                            candidates));
        }
        if (!terminating) {
            eff =
                    EffectSet.ofInferred(
                            EffectSet.copySet(eff.effects()),
                            eff.mutThis(),
                            eff.borrowThis(),
                            eff.uniqueResult(),
                            false);
        }
        CallContract contract =
                new CallContract(
                        eff,
                        false,
                        false,
                        false,
                        false,
                        Set.of(),
                        Set.of(),
                        null,
                        modes,
                        false,
                        callbacks,
                        new CallContract.ReturnRecipe.Fresh(absorbed, false, false),
                        false);
        ValueRef out =
                CallTransfer.apply(
                        contract,
                        CallTransfer.CallSiteInput.receiverless(
                                call, "array", Type.ANY, ValueRef.EMPTY, callArgs),
                        w.state,
                        w);
        Capability outCap = Capability.MUT_UNIQUE;
        if (call.type() instanceof Type.Array outArr
                && outArr.elementCapability().isMut()
                && !ec.javaResolver.isDeeplyImmutable(outArr.element())) {
            for (int i = 0; i < paramsList.size(); i++) {
                if ("from".equals(paramsList.get(i).namedParam())
                        && !w.capOf(argExprs[i]).isMut()) {
                    outCap = Capability.CONST_UNIQUE;
                    break;
                }
            }
        }
        return EvalResult.of(out, outCap);
    }

    private static EvalResult evalMutableCollectionFactoryCall(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            CoreCollectionSpec spec,
            TypedExpr call,
            List<TypedExpr.CallArg> paramsList,
            TypedExpr[] argExprs,
            ValueRef[] argRefs,
            boolean listInitFn) {
        EffectSet eff = ALLOC_NOTHROW;
        boolean throwsJavaError = false;
        boolean terminating = true;
        boolean hasCapacity = false;
        boolean hasFrom = false;
        boolean hasElements = false;
        boolean hasListInit =
                spec == CoreCollectionSpec.LIST
                        && paramsList.size() == 2
                        && "init".equals(paramsList.get(1).namedParam());
        boolean hasNonNullComparator = false;
        for (int i = 0; i < paramsList.size(); i++) {
            TypedExpr.CallArg p = paramsList.get(i);
            if ("comparator".equals(p.namedParam())
                    && !Type.containsNull(w.effectiveType(argExprs[i]))) {
                hasNonNullComparator = true;
                break;
            }
        }
        CallContract.SlotMode[] modes = new CallContract.SlotMode[paramsList.size()];
        List<CallTransfer.CallArg> callArgs = new ArrayList<>(paramsList.size());
        List<CallContract.CallbackClause> callbacks = new ArrayList<>();
        BitSet absorbed = new BitSet(paramsList.size());
        for (int i = 0; i < paramsList.size(); i++) {
            TypedExpr.CallArg p = paramsList.get(i);
            String name = p.namedParam();
            Type rawType = w.effectiveType(argExprs[i]);
            List<CallTransfer.CallbackCandidate> candidates = List.of();
            if ("capacity".equals(name)) {
                hasCapacity = true;
                modes[i] = CallContract.SlotMode.IMMUTABLE_BORROW;
            } else if (hasListInit && i == 0) {
                hasCapacity = true;
                modes[i] = CallContract.SlotMode.IMMUTABLE_BORROW;
            } else if (hasListInit && "init".equals(name)) {
                boolean imm = ec.javaResolver.isDeeplyImmutable(rawType);
                modes[i] =
                        imm
                                ? CallContract.SlotMode.IMMUTABLE_BORROW
                                : new CallContract.SlotMode(false, false, false, false, false);
                if (!imm) {
                    absorbed.set(i);
                }
            } else if (listInitFn && i == 0) {
                hasCapacity = true;
                modes[i] = CallContract.SlotMode.IMMUTABLE_BORROW;
            } else if (listInitFn && i == 1) {
                modes[i] = CallContract.SlotMode.CONST_BORROW;
                candidates = w.calls.contracts.buildBabbleCallbackCandidates(rawType, argRefs[i]);
                callbacks.add(
                        new CallContract.CallbackClause(
                                i,
                                CallContract.CallbackInvocation.SYNCHRONOUS,
                                true,
                                null,
                                CallContract.CallbackReturnSink.RETURNED,
                                null));
            } else if ("from".equals(name)) {
                hasFrom = true;
                modes[i] = CallContract.SlotMode.CONST_BORROW;
                Type fromType = rawType;
                if (fromType instanceof JavaInstanceType ji) {
                    if (java.lang.Iterable.class.isAssignableFrom(ji.type())) {
                        JavaCallProfile iterProf =
                                ec.javaResolver.resolveJavaMethodProfile(
                                        ji.type(),
                                        "iterator",
                                        JavaEffectResolver.lookupPublicMethod(
                                                ji.type(), "iterator"));
                        eff = CallContract.joinEffects(eff, iterProf.effects());
                        if (iterProf.mutReceiver()) {
                            if (!w.capOf(argExprs[i]).isMut()) {
                                w.reportOnce(
                                        "Cannot mutate "
                                                + w.capOf(argExprs[i]).display()
                                                + " value via "
                                                + spec.kind,
                                        argExprs[i]);
                            }
                            w.recordTargetMutation(
                                    argRefs[i], argExprs[i], "iterator", argExprs[i], false);
                        }
                        if (!iterProf.effects().isNothrow()) {
                            throwsJavaError = true;
                        }
                        if (!iterProf.effects().isHermetic() || !iterProf.effects().terminating()) {
                            terminating = false;
                        }
                    } else if (java.util.Map.class.isAssignableFrom(ji.type())) {
                        JavaCallProfile entryProf =
                                ec.javaResolver.resolveJavaMethodProfile(
                                        ji.type(),
                                        "entrySet",
                                        JavaEffectResolver.lookupPublicMethod(
                                                ji.type(), "entrySet"));
                        eff = CallContract.joinEffects(eff, entryProf.effects());
                        if (!entryProf.effects().isNothrow()) {
                            throwsJavaError = true;
                        }
                        if (!entryProf.effects().isHermetic()
                                || !entryProf.effects().terminating()) {
                            terminating = false;
                        }
                    }
                } else if (fromType instanceof InstanceType inst) {
                    applyBabbleIteratorFromEffects(ec, w, inst, argRefs[i], argExprs[i]);
                    eff = stripNothrow(eff);
                    throwsJavaError = true;
                    terminating = false;
                }
                eff =
                        applyKeyProtocol(
                                ec,
                                spec,
                                extractFromKeyType(ec, spec, fromType),
                                hasNonNullComparator,
                                eff);
                boolean fromImm = true;
                Type projFrom =
                        fromType instanceof JavaInstanceType
                                ? fromType
                                : (spec.isMap
                                        ? ec.host.projectToJava(fromType, java.util.Map.class)
                                        : ec.host.projectToJava(
                                                fromType, java.lang.Iterable.class));
                if (projFrom instanceof JavaInstanceType ji && !ji.typeArguments().isEmpty()) {
                    for (Type ta : ji.typeArguments()) {
                        if (!ec.javaResolver.isDeeplyImmutable(ta)) {
                            fromImm = false;
                        }
                    }
                } else {
                    fromImm = false;
                }
                if (!fromImm) {
                    absorbed.set(i);
                }
            } else if ("comparator".equals(name)) {
                modes[i] = new CallContract.SlotMode(false, false, false, false, false);
                candidates =
                        JavaSamLowering.buildSamCandidates(ec, rawType, java.util.Comparator.class);
                CallContract.RetainedContract rc =
                        JavaSamLowering.resolveRetainedContract(
                                ec,
                                spec.backingInterface,
                                spec.kind,
                                new JavaInstanceType(
                                        java.util.Comparator.class, List.of(Type.ANY)));
                callbacks.add(
                        new CallContract.CallbackClause(
                                i,
                                rc != null
                                        ? CallContract.CallbackInvocation.SYNCHRONOUS_AND_RETAINED
                                        : CallContract.CallbackInvocation.SYNCHRONOUS,
                                false,
                                null,
                                CallContract.CallbackReturnSink.DISCARDED,
                                rc));
                if (!(rawType instanceof FunctionType cmpFn)
                        || !cmpFn.effects().isPure()
                        || !cmpFn.effects().isDeterministic()) {
                    absorbed.set(i);
                }
            } else {
                hasElements = true;
                boolean imm = ec.javaResolver.isDeeplyImmutable(rawType);
                modes[i] =
                        imm
                                ? CallContract.SlotMode.IMMUTABLE_BORROW
                                : new CallContract.SlotMode(false, false, false, false, false);
                if (!imm) {
                    absorbed.set(i);
                }
                if (spec.isMap && !isDirectEntryFactoryCall(argExprs[i])) {
                    eff = applyMapEntryAccessEffects(ec, rawType, eff);
                }
                eff =
                        applyKeyProtocol(
                                ec,
                                spec,
                                extractElementKeyType(ec, spec, rawType),
                                hasNonNullComparator,
                                eff);
            }
            Capability expectedCap = null;
            Type expectedType = null;
            if ("comparator".equals(name)) {
                Capability c = w.capOf(argExprs[i]);
                expectedCap = c.isMut() ? Capability.MUT_SHARED : Capability.CONST_SHARED;
            } else if (hasListInit
                    && "init".equals(name)
                    && !ec.javaResolver.isDeeplyImmutable(rawType)
                    && call.type() instanceof JavaInstanceType ji) {
                Capability elemCap =
                        !ji.typeArgCapabilities().isEmpty()
                                ? ji.typeArgCapabilities().get(0)
                                : null;
                expectedCap =
                        elemCap != null && !elemCap.isUnique() ? elemCap : Capability.CONST_SHARED;
                if (!ji.typeArguments().isEmpty()) {
                    expectedType = ji.typeArguments().get(0);
                }
            } else if (name == null
                    && !listInitFn
                    && !hasListInit
                    && !spec.isMap
                    && call.type() instanceof JavaInstanceType ji
                    && !ji.typeArgCapabilities().isEmpty()) {
                expectedCap = ji.typeArgCapabilities().get(0);
                if (!ji.typeArguments().isEmpty()) {
                    expectedType = ji.typeArguments().get(0);
                }
            }
            callArgs.add(
                    simplePreservingArg(
                            w,
                            i,
                            w.tree.textOf(p.argSpan()),
                            argExprs[i],
                            rawType,
                            argRefs[i],
                            expectedCap,
                            expectedType,
                            candidates));
        }
        if (hasCapacity
                && (!hasListInit
                        || !EffectEscapeRules.isNonNegativeIntegerExpr(
                                argExprs[0], w.effectiveType(argExprs[0])))) {
            eff = stripNothrow(eff);
        } else if ((hasFrom || hasElements) && spec.throwsOnElements) {
            eff = stripNothrow(eff);
        }
        if (!terminating) {
            eff =
                    EffectSet.ofInferred(
                            EffectSet.copySet(eff.effects()),
                            eff.mutThis(),
                            eff.borrowThis(),
                            eff.uniqueResult(),
                            false);
        }
        CallContract contract =
                new CallContract(
                        eff,
                        throwsJavaError,
                        false,
                        false,
                        false,
                        Set.of(),
                        Set.of(),
                        null,
                        modes,
                        false,
                        callbacks,
                        new CallContract.ReturnRecipe.Fresh(absorbed, false, false),
                        false);
        ValueRef out =
                CallTransfer.apply(
                        contract,
                        CallTransfer.CallSiteInput.receiverless(
                                call, spec.kind, Type.ANY, ValueRef.EMPTY, callArgs),
                        w.state,
                        w);
        Capability outCap = Capability.MUT_UNIQUE;
        if (hasFrom && call.type() instanceof JavaInstanceType outJi) {
            boolean hasMutArg = false;
            List<Capability> outCaps = outJi.typeArgCapabilities();
            List<Type> outArgs = outJi.typeArguments();
            int cnt = Math.min(outCaps.size(), outArgs.size());
            for (int k = 0; k < cnt; k++) {
                if (outCaps.get(k).isMut() && !ec.javaResolver.isDeeplyImmutable(outArgs.get(k))) {
                    hasMutArg = true;
                    break;
                }
            }
            if (hasMutArg) {
                for (int i = 0; i < paramsList.size(); i++) {
                    if ("from".equals(paramsList.get(i).namedParam())
                            && !w.capOf(argExprs[i]).isMut()) {
                        outCap = Capability.CONST_UNIQUE;
                        break;
                    }
                }
            }
        }
        return EvalResult.of(out, outCap);
    }

    private static Type extractFromKeyType(
            EffectChecker ec, CoreCollectionSpec spec, Type fromType) {
        if (spec.isMap) {
            Type proj =
                    fromType instanceof JavaInstanceType
                            ? fromType
                            : ec.host.projectToJava(fromType, java.util.Map.class);
            return proj instanceof JavaInstanceType ji
                            && java.util.Map.class.isAssignableFrom(ji.type())
                            && !ji.typeArguments().isEmpty()
                    ? ji.typeArguments().get(0)
                    : null;
        }
        return ec.host.extractSequenceElement(fromType);
    }

    private static boolean isDirectEntryFactoryCall(TypedExpr expr) {
        TypedExpr u = CoreEffectAnalyzer.unwrapParens(expr);
        return u instanceof TypedExpr.CollectionNew cn && cn.spec() == CoreCollectionSpec.ENTRY;
    }

    private static EffectSet applyMapEntryAccessEffects(
            EffectChecker ec, Type rawType, EffectSet eff) {
        Type unwrapped = Type.withoutNull(rawType);
        for (Type m : Type.membersOf(unwrapped)) {
            if (m instanceof InstanceType inst) {
                for (String method : new String[] {"getKey", "getValue"}) {
                    TypeDescriptor.Member mem = ec.host.findMember(inst.descriptor(), method);
                    if (mem != null && mem.hasFunction) {
                        int mcid = ec.host.memberCallableId(mem);
                        CallableSummary cs = mcid > 0 ? ec.summaries.get(mcid) : null;
                        if (cs != null) {
                            eff = CallContract.joinEffects(eff, cs.effects());
                            continue;
                        }
                        Type mt = ec.host.memberType(inst.descriptor(), mem);
                        if (mt instanceof FunctionType tf) {
                            eff = CallContract.joinEffects(eff, tf.effects());
                            continue;
                        }
                    }
                    eff = stripNothrow(eff);
                }
            } else {
                eff =
                        CallContract.joinEffects(
                                eff,
                                ec.javaResolver
                                        .resolveJavaMethodProfile(
                                                java.util.Map.Entry.class,
                                                "getKey",
                                                JavaEffectResolver.lookupPublicMethod(
                                                        java.util.Map.Entry.class, "getKey"))
                                        .effects());
                eff =
                        CallContract.joinEffects(
                                eff,
                                ec.javaResolver
                                        .resolveJavaMethodProfile(
                                                java.util.Map.Entry.class,
                                                "getValue",
                                                JavaEffectResolver.lookupPublicMethod(
                                                        java.util.Map.Entry.class, "getValue"))
                                        .effects());
            }
        }
        return eff;
    }

    private static Type extractElementKeyType(
            EffectChecker ec, CoreCollectionSpec spec, Type rawType) {
        if (!spec.isMap) {
            return rawType;
        }
        Type unwrapped = rawType;
        if (unwrapped instanceof JavaInstanceType ji
                && java.util.Map.Entry.class.isAssignableFrom(ji.type())
                && !ji.typeArguments().isEmpty()) {
            return ji.typeArguments().get(0);
        }
        Type projected = ec.host.projectToJava(unwrapped, java.util.Map.Entry.class);
        if (projected instanceof JavaInstanceType ji && !ji.typeArguments().isEmpty()) {
            return ji.typeArguments().get(0);
        }
        return null;
    }

    private static EffectSet applyKeyProtocol(
            EffectChecker ec,
            CoreCollectionSpec spec,
            Type keyType,
            boolean hasComparator,
            EffectSet eff) {
        if (keyType == null) {
            return eff;
        }
        return switch (spec.keyProtocol) {
            case NONE -> eff;
            case HASH_EQ -> {
                EffectSet withEq =
                        CallContract.joinEffects(
                                eff, ec.javaResolver.equalityProfile(keyType, keyType));
                yield CallContract.joinEffects(withEq, ec.javaResolver.hashCodeProfile(keyType));
            }
            case COMPARE ->
                    hasComparator
                            ? eff
                            : CallContract.joinEffects(
                                    eff, ec.javaResolver.comparisonProfile(keyType, keyType));
        };
    }

    private static EffectSet stripNothrow(EffectSet eff) {
        if (!eff.isNothrow()) {
            return eff;
        }
        EnumSet<Effect> copy = EffectSet.copySet(eff.effects());
        copy.remove(Effect.NOTHROW);
        return EffectSet.ofInferred(
                copy, eff.mutThis(), eff.borrowThis(), eff.uniqueResult(), eff.terminating());
    }

    static CallTransfer.CallArg simplePreservingArg(
            CoreEffectAnalyzer w,
            int idx,
            String argText,
            TypedExpr expr,
            Type type,
            ValueRef ref,
            List<CallTransfer.CallbackCandidate> candidates) {
        return simplePreservingArg(w, idx, argText, expr, type, ref, null, candidates);
    }

    static CallTransfer.CallArg simplePreservingArg(
            CoreEffectAnalyzer w,
            int idx,
            String argText,
            TypedExpr expr,
            Type type,
            ValueRef ref,
            Capability expectedCap,
            List<CallTransfer.CallbackCandidate> candidates) {
        return simplePreservingArg(w, idx, argText, expr, type, ref, expectedCap, null, candidates);
    }

    static CallTransfer.CallArg simplePreservingArg(
            CoreEffectAnalyzer w,
            int idx,
            String argText,
            TypedExpr expr,
            Type type,
            ValueRef ref,
            Capability expectedCap,
            Type expectedType,
            List<CallTransfer.CallbackCandidate> candidates) {
        String label = argText != null ? argText : w.tree.exprLabel(expr);
        Capability argCap = EffectEscapeRules.adaptSamBranchCap(w.capOf(expr), type, expectedType);
        return new CallTransfer.CallArg(
                idx,
                "#" + idx,
                label,
                expr,
                type,
                ref,
                ref,
                false,
                false,
                false,
                argCap,
                expectedCap,
                expectedType,
                false,
                -1,
                candidates);
    }

    private static void applyBabbleIteratorFromEffects(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            InstanceType inst,
            ValueRef fromRef,
            TypedExpr fromExpr) {
        TypeDescriptor.Member iterMem = ec.host.findMember(inst.descriptor(), "iterator");
        if (iterMem == null) {
            TypeDescriptor.Member esMem = ec.host.findMember(inst.descriptor(), "entrySet");
            if (esMem != null
                    && ec.host.memberType(inst.descriptor(), esMem) instanceof FunctionType esFn) {
                int esCid = ec.host.memberCallableId(esMem);
                if (esCid <= 0) {
                    esCid = w.tree.typingFacts().functionLiteralId(esFn);
                }
                CallableSummary esSum = esCid > 0 ? ec.summaries.get(esCid) : null;
                if (esSum != null) {
                    w.applyCallableSummaryEffects(esSum);
                } else {
                    w.applyEffects(esFn.effects());
                }
            }
            return;
        }
        Type mt = ec.host.memberType(inst.descriptor(), iterMem);
        if (!(mt instanceof FunctionType tf)) {
            return;
        }
        int cid = ec.host.memberCallableId(iterMem);
        if (cid <= 0) {
            cid = w.tree.typingFacts().functionLiteralId(tf);
        }
        CallableSummary sum = cid > 0 ? ec.summaries.get(cid) : null;
        EffectSet iterEff = sum != null ? sum.effects() : tf.effects();
        boolean iterReturnsAlias;
        if (sum != null) {
            w.applyCallableSummaryEffects(sum);
            iterReturnsAlias =
                    !sum.returnKnown()
                            || sum.returnThis()
                            || !iterEff.borrowThis()
                            || !iterEff.uniqueResult();
        } else {
            w.applyEffects(iterEff);
            iterReturnsAlias = !iterEff.uniqueResult() || !iterEff.borrowThis();
        }
        if (!iterEff.borrowThis()) {
            w.markStoredRef(fromRef, "iterator", fromExpr);
        }
        boolean mutReceiver = iterEff.mutThis();
        boolean sharedIter = false;
        Type retType = Type.withoutNull(tf.result());
        if (retType instanceof InstanceType retInst) {
            boolean[] flags = applyBabbleIteratorStep(ec, w, retInst);
            if (iterReturnsAlias) {
                mutReceiver |= flags[0];
                sharedIter |= flags[1];
            }
        } else if (retType instanceof JavaInstanceType ji
                && java.util.Iterator.class.isAssignableFrom(ji.type())) {
            boolean[] flags = applyBabbleIteratorStep(ec, w, inst);
            if (iterReturnsAlias) {
                mutReceiver |= flags[0];
                sharedIter |= flags[1];
            }
        }
        if (sharedIter) {
            w.markStoredRef(fromRef, "collection from iterator", fromExpr);
        }
        if (mutReceiver) {
            if (!w.capOf(fromExpr).isMut()) {
                w.reportOnce(
                        "Cannot mutate " + w.capOf(fromExpr).display() + " value via iterator",
                        fromExpr);
            }
            w.recordTargetMutation(fromRef, fromExpr, "iterator", fromExpr, false);
        }
    }

    private static boolean[] applyBabbleIteratorStep(
            EffectChecker ec, CoreEffectAnalyzer w, InstanceType iterInst) {
        boolean mut = false;
        boolean shared = false;
        for (String step : new String[] {"hasNext", "next"}) {
            TypeDescriptor.Member m = ec.host.findMember(iterInst.descriptor(), step);
            if (m != null
                    && ec.host.memberType(iterInst.descriptor(), m) instanceof FunctionType fn) {
                int cid = ec.host.memberCallableId(m);
                if (cid <= 0) {
                    cid = w.tree.typingFacts().functionLiteralId(fn);
                }
                CallableSummary sum = cid > 0 ? ec.summaries.get(cid) : null;
                EffectSet eff = sum != null ? sum.effects() : fn.effects();
                if (sum != null) {
                    w.applyCallableSummaryEffects(sum);
                } else {
                    w.applyEffects(eff);
                }
                mut |= eff.mutThis();
                shared |= !eff.borrowThis();
            }
        }
        return new boolean[] {mut, shared};
    }

    static boolean isNonReassignedBareBinding(CoreEffectAnalyzer w, TypedExpr expr) {
        TypedExpr u = CoreEffectAnalyzer.unwrapParens(expr);
        if (u instanceof TypedExpr.VarRef ref && ref.binding() != null) {
            BindingInfo info = w.tree.bindingInfo(ref.binding());
            return info != null && !info.isReassigned();
        }
        return false;
    }

    static EvalResult evalArrayOfCall(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            TypedExpr call,
            List<TypedExpr.CallArg> paramsList) {
        TypedExpr[] argExprs = new TypedExpr[paramsList.size()];
        ValueRef[] argRefs = new ValueRef[paramsList.size()];
        CallContract.SlotMode[] modes = new CallContract.SlotMode[paramsList.size()];
        List<CallTransfer.CallArg> callArgs = new ArrayList<>(paramsList.size());
        BitSet absorbed = new BitSet(paramsList.size());
        for (int i = 0; i < paramsList.size(); i++) {
            argExprs[i] = paramsList.get(i).expr();
            argRefs[i] = w.eval(argExprs[i]).ref();
            w.flow.pushOperand(argRefs[i]);
            Type argType = w.effectiveType(argExprs[i]);
            boolean imm = ec.javaResolver.isDeeplyImmutable(argType);
            modes[i] =
                    imm
                            ? CallContract.SlotMode.IMMUTABLE_BORROW
                            : new CallContract.SlotMode(false, false, false, false, false);
            if (!imm) {
                absorbed.set(i);
            }
            Capability elemCap =
                    call.type() instanceof Type.Array resArr ? resArr.elementCapability() : null;
            Type elemType = call.type() instanceof Type.Array resArr ? resArr.element() : null;
            callArgs.add(
                    simplePreservingArg(
                            w,
                            i,
                            w.tree.textOf(paramsList.get(i).argSpan()),
                            argExprs[i],
                            argType,
                            argRefs[i],
                            elemCap,
                            elemType,
                            List.of()));
        }
        try {
            CallContract contract =
                    new CallContract(
                            ALLOC_NOTHROW,
                            false,
                            true,
                            false,
                            false,
                            Set.of(),
                            Set.of(),
                            null,
                            modes,
                            false,
                            List.of(),
                            new CallContract.ReturnRecipe.Fresh(absorbed, false, false),
                            false);
            ValueRef out =
                    CallTransfer.apply(
                            contract,
                            CallTransfer.CallSiteInput.receiverless(
                                    call, "array", Type.ANY, ValueRef.EMPTY, callArgs),
                            w.state,
                            w);
            return EvalResult.of(out, Capability.MUT_UNIQUE);
        } finally {
            w.flow.popOperands(paramsList.size());
        }
    }

    private static final Set<String> NON_MUTATING_LIST_METHODS =
            Set.of(
                    "get",
                    "at",
                    "size",
                    "isEmpty",
                    "contains",
                    "containsAll",
                    "indexOf",
                    "lastIndexOf",
                    "equals",
                    "hashCode",
                    "toString",
                    "set",
                    "getFirst",
                    "getLast");

    static EvalResult evalCollectionMethodCall(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            CallTargetResolver resolver,
            TypedExpr.CallCollection cc,
            ValueRef recvRef,
            TypedExpr[] argExprs,
            String[] argLabels,
            ValueRef[] argRefs) {
        java.lang.reflect.Method backing =
                cc.backingMethod() != null ? cc.backingMethod().method() : null;
        if (backing == null) {
            return EvalResult.EMPTY_CONST_SHARED;
        }
        boolean opaqueSlotStore =
                cc.receiverKind() == TypedExpr.CollectionReceiverKind.LIST
                        && ("set".equals(cc.methodName()) || "add".equals(cc.methodName()));
        boolean isList = cc.receiverKind() == TypedExpr.CollectionReceiverKind.LIST;
        boolean isListIndexRead =
                isList && ("get".equals(cc.methodName()) || "at".equals(cc.methodName()));
        boolean indexSafeCall =
                isListIndexRead
                        && !cc.safeNull()
                        && cc.calleeCheckedType() == null
                        && cc.args().size() == 1
                        && !cc.args().get(0).isSpread()
                        && cc.args().get(0).checkedType() == null
                        && argExprs.length == 1
                        // A list class of the program (BIP106) may throw at any index.
                        && NothrowGuardAnalysis.isNonViewListExpr(w, cc.receiver())
                        && NothrowGuardAnalysis.isProvenInBounds(w, cc.receiver(), argExprs[0]);
        boolean isCoreSizeQuery =
                isList
                        && ("size".equals(cc.methodName()) || "isEmpty".equals(cc.methodName()))
                        && !cc.safeNull()
                        && cc.calleeCheckedType() == null
                        && cc.args().isEmpty()
                        && NothrowGuardAnalysis.isNonViewListExpr(w, cc.receiver());
        boolean prevNothrow = w.accum.nothrow;
        boolean prevJavaErr = w.accum.throwsJavaError;
        boolean prevHermetic = w.accum.hermetic;
        boolean prevDeterministic = w.accum.deterministic;
        w.accum.nothrow = true;
        w.accum.throwsJavaError = false;
        w.accum.hermetic = true;
        w.accum.deterministic = true;
        EvalResult res =
                JavaCallLowering.evalResolvedCollectionMethod(
                        ec,
                        w,
                        resolver,
                        cc,
                        w.tree.textOf(cc.calleeSpan(), cc.methodName()),
                        backing,
                        cc.isVarArgs(),
                        opaqueSlotStore,
                        cc.receiver(),
                        recvRef,
                        argExprs,
                        argLabels,
                        argRefs,
                        cc.type());
        boolean callNothrow = w.accum.nothrow;
        boolean callJavaErr = w.accum.throwsJavaError;
        boolean callHermetic = w.accum.hermetic;
        boolean callDeterministic = w.accum.deterministic;
        w.accum.hermetic = prevHermetic && callHermetic;
        w.accum.deterministic = prevDeterministic && callDeterministic;
        if (indexSafeCall || (isCoreSizeQuery && callHermetic && callDeterministic)) {
            w.accum.nothrow = prevNothrow;
            w.accum.throwsJavaError = prevJavaErr;
        } else {
            w.accum.nothrow = prevNothrow && callNothrow;
            w.accum.throwsJavaError = prevJavaErr || callJavaErr;
            if (!callNothrow) {
                if (isListIndexRead || "set".equals(cc.methodName())) {
                    w.accum.recordThrowSite(
                            new ThrowSite(
                                    cc.span(),
                                    ThrowReason.BOUNDS_CHECK,
                                    NothrowGuardAnalysis.memberDetail(
                                            w, cc.receiver(), cc.methodName())));
                } else {
                    w.accum.recordThrowSite(
                            new ThrowSite(
                                    cc.span(),
                                    ThrowReason.JAVA_CALL,
                                    cc.methodName() != null ? cc.methodName() : ""));
                }
            }
        }
        if (isList && !NON_MUTATING_LIST_METHODS.contains(cc.methodName())) {
            NothrowGuardAnalysis.onListMutated(w, recvRef, cc.receiver());
        }
        return res;
    }

    static EvalResult evalRangeMethodCall(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            TypedExpr.CallJava call,
            TypedExpr receiverExpr,
            ValueRef recvRef,
            Type elemType,
            String methodName,
            TypedExpr[] argExprs,
            Type resType) {
        if (resType == Type.ERROR) {
            return EvalResult.EMPTY_CONST_SHARED;
        }
        java.lang.reflect.Method resolvedMethod =
                call.member() != null ? call.member().method() : null;
        Class<?> ownerClass =
                resolvedMethod != null
                        ? resolvedMethod.getDeclaringClass()
                        : rangeRuntimeClass(elemType);
        JavaCallProfile prof =
                ec.javaResolver.resolveJavaMethodProfile(ownerClass, methodName, resolvedMethod);
        EffectSet eff = prof.effects();
        if ("step".equals(methodName)
                && argExprs.length == 1
                && EffectEscapeRules.isPositiveIntegerConstant(argExprs[0])
                && eff.isPure()
                && eff.isHermetic()
                && eff.isDeterministic()) {
            eff = PURE_NOTHROW;
        } else if (elemType == Type.STRING
                && ("contains".equals(methodName)
                        || "isEmpty".equals(methodName)
                        || "equals".equals(methodName)
                        || "hashCode".equals(methodName)
                        || "toString".equals(methodName))
                && eff.isPure()
                && eff.isHermetic()
                && eff.isDeterministic()) {
            EffectSet cmpEff = ec.javaResolver.comparisonProfile(Type.STRING, Type.STRING);
            if (cmpEff.isNothrow()) {
                eff = PURE_NOTHROW;
            }
        }
        boolean hasRecv = receiverExpr != null;
        CallContract.ReturnRecipe recipe =
                ec.javaResolver.isDeeplyImmutable(resType)
                        ? CallContract.ReturnRecipe.IMMUTABLE
                        : (hasRecv
                                ? new CallContract.ReturnRecipe.Projection(
                                        true, new BitSet(0), null, false)
                                : new CallContract.ReturnRecipe.Fresh(new BitSet(0), false, false));
        CallContract contract =
                new CallContract(
                        eff,
                        false,
                        false,
                        false,
                        false,
                        Set.of(),
                        Set.of(),
                        hasRecv ? CallContract.SlotMode.CONST_BORROW : null,
                        new CallContract.SlotMode[0],
                        false,
                        List.of(),
                        recipe,
                        false);
        CallTransfer.CallSiteInput input =
                hasRecv
                        ? CallTransfer.CallSiteInput.methodCall(
                                call,
                                methodName,
                                methodName,
                                resType,
                                receiverExpr,
                                w.tree.exprLabel(receiverExpr),
                                w.effectiveType(receiverExpr),
                                w.capOf(receiverExpr),
                                recvRef,
                                List.of())
                        : CallTransfer.CallSiteInput.receiverless(
                                call, methodName, resType, ValueRef.EMPTY, List.of());
        ValueRef out = CallTransfer.apply(contract, input, w.state, w);
        if (!eff.isNothrow()) {
            w.accum.recordThrowSite(new ThrowSite(call.span(), ThrowReason.JAVA_CALL, methodName));
        }
        return EvalResult.of(
                out,
                "iterator".equals(methodName) ? Capability.MUT_BORROWED : Capability.CONST_SHARED);
    }

    private static Class<?> rangeRuntimeClass(Type elemType) {
        elemType = Type.unrefined(elemType);
        if (elemType == Type.BYTE || elemType == Type.SHORT || elemType == Type.INT) {
            return org.babblelang.runtime.jvm.IntRange.class;
        }
        if (elemType == Type.LONG) {
            return org.babblelang.runtime.jvm.LongRange.class;
        }
        if (elemType == Type.CHAR) {
            return org.babblelang.runtime.jvm.CharRange.class;
        }
        if (elemType == Type.FLOAT || elemType == Type.DOUBLE) {
            return org.babblelang.runtime.jvm.DoubleRange.class;
        }
        if (elemType instanceof InstanceType inst && inst.descriptor().isEnum()) {
            return org.babblelang.runtime.jvm.EnumRange.class;
        }
        return org.babblelang.runtime.jvm.Range.class;
    }
}
