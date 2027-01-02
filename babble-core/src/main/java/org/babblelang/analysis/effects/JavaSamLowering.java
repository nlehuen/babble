package org.babblelang.analysis.effects;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.effects.AliasHeapModel.NodeId;
import org.babblelang.analysis.effects.AliasHeapModel.ValueRef;
import org.babblelang.analysis.interop.AxiomData;
import org.babblelang.analysis.interop.AxiomRegistry;
import org.babblelang.analysis.interop.JavaCapabilityEnv;
import org.babblelang.analysis.interop.JavaEffectResolver;
import org.babblelang.analysis.model.CallContract;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.CallableSummary;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.IntersectionType;
import org.babblelang.analysis.model.JavaCallProfile;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.types.JavaTypeBridge;
import org.babblelang.runtime.jvm.JavaTypes;

/**
 * Functional-interface SAM callback candidate lowering, retained-callback contract resolution, and
 * stored-callback return-capability verification extracted from {@link JavaCallLowering} ({@code
 * BIP098-D4}).
 */
final class JavaSamLowering {
    private JavaSamLowering() {}

    static void checkStoredCallbackReturnCapability(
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
            if (m instanceof FunctionType fn && !ec.javaResolver.isDeeplyImmutable(fn.result())) {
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

    static int resolveBoundCallableId(CoreEffectAnalyzer w, TypedExpr expr) {
        if (expr == null) {
            return -1;
        }
        TypedExpr unwrapped = CoreEffectAnalyzer.unwrapParens(expr);
        if (unwrapped instanceof TypedExpr.Lambda lam) {
            return lam.callableId();
        }
        if (unwrapped instanceof TypedExpr.VarRef vr && vr.binding() != null) {
            return w.tree.boundCallableId(vr.binding());
        }
        return -1;
    }

    static void checkJavaCallbackThreadsafety(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            Class<?> owner,
            String methodName,
            Class<?> samClass,
            Type argType,
            Capability argCap,
            ValueRef argRef,
            TypedExpr argExpr) {
        String keeper =
                (owner != null ? owner.getName() + "." : "")
                        + ("<init>".equals(methodName) ? "new" : methodName);
        checkCallbackThreadsafetyImpl(
                ec,
                w,
                "Callback passed to " + keeper + " must be threadsafe",
                samClass,
                argType,
                argCap,
                argRef,
                argExpr,
                resolveBoundCallableId(w, argExpr),
                true,
                new HashSet<>());
    }

    static void checkJavaFieldCallbackThreadsafety(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            Type recvType,
            String fieldName,
            Type rhsType,
            Capability rhsCap,
            ValueRef rhsRef,
            Object siteKey) {
        if (rhsType == null || rhsType == Type.ERROR || rhsType == Type.NULL) {
            return;
        }
        Class<?> owner =
                recvType instanceof Type.JavaClassValue jcv
                        ? jcv.type()
                        : JavaTypeBridge.javaClassOf(Type.withoutNull(recvType));
        String target = (owner != null ? owner.getName() + "." : "") + fieldName;
        int cidHint = siteKey instanceof TypedExpr te ? resolveBoundCallableId(w, te) : -1;
        String prefix = "Callback stored in " + target + " must be threadsafe";
        Set<NodeId> seenNodes = new HashSet<>();
        for (Type m : Type.membersOf(Type.withoutNull(rhsType))) {
            if (isCallbackCarrierType(m)) {
                Class<?> samCls = samClassOfType(m);
                checkCallbackThreadsafetyImpl(
                        ec, w, prefix, samCls, m, rhsCap, rhsRef, siteKey, cidHint, true,
                        seenNodes);
            }
        }
    }

    private static boolean isCallbackCarrierType(Type t) {
        if (t instanceof FunctionType || t instanceof Type.Overloaded) {
            return true;
        }
        if (t instanceof JavaInstanceType ji) {
            return JavaTypes.isFunctionalInterface(ji.type());
        }
        if (t instanceof IntersectionType inter) {
            for (Type part : inter.members()) {
                if (isCallbackCarrierType(part)) {
                    return true;
                }
            }
            return false;
        }
        if (t instanceof InstanceType inst) {
            return implementedJavaSam(inst.descriptor()) != null;
        }
        return false;
    }

    private static Class<?> samClassOfType(Type t) {
        if (t instanceof JavaInstanceType ji && JavaTypes.isFunctionalInterface(ji.type())) {
            return ji.type();
        }
        if (t instanceof IntersectionType inter) {
            for (Type part : inter.members()) {
                Class<?> c = samClassOfType(part);
                if (c != null) {
                    return c;
                }
            }
        }
        if (t instanceof InstanceType inst) {
            return implementedJavaSam(inst.descriptor());
        }
        return null;
    }

    private static Class<?> implementedJavaSam(TypeDescriptor desc) {
        if (desc == null || desc.parents == null) {
            return null;
        }
        for (Object p : desc.parents) {
            if (p instanceof Class<?> c && JavaTypes.isFunctionalInterface(c)) {
                return c;
            }
            if (p instanceof TypeDescriptor superTd) {
                Class<?> c = implementedJavaSam(superTd);
                if (c != null) {
                    return c;
                }
            }
        }
        return null;
    }

    private static void checkCallbackThreadsafetyImpl(
            EffectChecker ec,
            CoreEffectAnalyzer w,
            String prefix,
            Class<?> samClass,
            Type argType,
            Capability argCap,
            ValueRef argRef,
            Object siteKey,
            int boundCallableIdHint,
            boolean checkBabbleInstances,
            Set<NodeId> seenNodes) {
        if (argType == null || argType == Type.ERROR || argType == Type.NULL) {
            return;
        }
        Method sam = samClass != null ? JavaTypes.functionalMethod(samClass) : null;
        for (Type m : Type.membersOf(Type.withoutNull(argType))) {
            if (m == Type.ERROR || m == Type.NULL) {
                continue;
            }
            if (m instanceof IntersectionType inter) {
                for (Type part : inter.members()) {
                    if (part instanceof FunctionType
                            || part instanceof Type.Overloaded
                            || (part instanceof InstanceType)
                            || (part instanceof JavaInstanceType ji
                                    && JavaTypes.isFunctionalInterface(ji.type()))) {
                        checkCallbackThreadsafetyImpl(
                                ec,
                                w,
                                prefix,
                                samClass != null ? samClass : samClassOfType(part),
                                part,
                                argCap,
                                argRef,
                                siteKey,
                                boundCallableIdHint,
                                checkBabbleInstances,
                                seenNodes);
                        break;
                    }
                }
            } else if (m instanceof FunctionType fn) {
                int cid = ec.callableIdOf(fn);
                if (cid <= 0) {
                    cid = boundCallableIdHint;
                }
                CallableSummary sum = cid > 0 ? ec.summaries.get(cid) : null;
                boolean isThreadsafe =
                        sum != null ? sum.effects().isThreadsafe() : fn.effects().isThreadsafe();
                if (!isThreadsafe) {
                    String reason = cid > 0 ? ec.callableNonThreadsafeReasons.get(cid) : null;
                    w.reportOnce(reason != null ? prefix + ": " + reason : prefix, siteKey);
                    return;
                }
                if (argRef != null && !argRef.isEmpty()) {
                    CaptureInfo ci = w.flow.heap.captureOf(argRef);
                    if (ci != null) {
                        String reason = nonSyncCaptureReason(ec, ci);
                        if (reason != null) {
                            w.reportOnce(prefix + ": " + reason, siteKey);
                            return;
                        }
                    }
                }
            } else if (m instanceof Type.Overloaded ov) {
                for (FunctionType alt : ov.alternatives()) {
                    if (sam == null || alt.parameters().size() == sam.getParameterCount()) {
                        checkCallbackThreadsafetyImpl(
                                ec,
                                w,
                                prefix,
                                samClass,
                                alt,
                                argCap,
                                argRef,
                                siteKey,
                                -1,
                                checkBabbleInstances,
                                seenNodes);
                    }
                }
            } else if (checkBabbleInstances && m instanceof InstanceType inst) {
                Method effSam = sam;
                if (effSam == null) {
                    Class<?> implSam = implementedJavaSam(inst.descriptor());
                    effSam = implSam != null ? JavaTypes.functionalMethod(implSam) : null;
                }
                CallTransfer.CallbackCandidate cand =
                        buildSingleSamCandidate(ec, w, inst, argRef, effSam);
                if (cand.unknown() || !cand.effects().isThreadsafe()) {
                    w.reportOnce(prefix, siteKey);
                    return;
                }
                if (!ec.host.isQualSync(inst, argCap)) {
                    w.reportOnce(prefix + ": receiver type " + inst + " is not Sync", siteKey);
                    return;
                }
            } else if (checkBabbleInstances
                    && m instanceof JavaInstanceType ji
                    && argRef != null
                    && !argRef.isEmpty()) {
                Class<?> effSam =
                        samClass != null
                                ? samClass
                                : (JavaTypes.isFunctionalInterface(ji.type()) ? ji.type() : null);
                if (effSam == null || ec.host.isQualSync(ji, argCap)) {
                    continue;
                }
                for (NodeId node : argRef.nodes()) {
                    if (!seenNodes.add(node) || !(node instanceof NodeId.AllocSite site)) {
                        continue;
                    }
                    InstanceType built = ec.constructedBabbleInstances.get(site.typedNodeId());
                    EffectChecker.AdaptedSamSource adapted =
                            ec.adaptedSamSources.get(site.typedNodeId());
                    if (built != null) {
                        checkCallbackThreadsafetyImpl(
                                ec,
                                w,
                                prefix,
                                effSam,
                                built,
                                argCap,
                                ValueRef.of(node),
                                siteKey,
                                -1,
                                true,
                                seenNodes);
                    } else if (adapted != null) {
                        ValueRef samVal =
                                w.flow.heap.readField(ValueRef.of(node), "$sam", false).value();
                        checkCallbackThreadsafetyImpl(
                                ec,
                                w,
                                prefix,
                                effSam,
                                adapted.sourceType(),
                                argCap,
                                samVal != null ? samVal : ValueRef.EMPTY,
                                siteKey,
                                adapted.boundCallableId(),
                                true,
                                seenNodes);
                    }
                }
            }
        }
    }

    private static String nonSyncCaptureReason(EffectChecker ec, CaptureInfo ci) {
        for (CaptureInfo.CapturedSlot slot : ci.slots()) {
            String label = slot.label() != null ? " '" + slot.label() + "'" : "";
            if (slot.varBinding() != null) {
                return "captures mutable variable" + label;
            }
            Capability effectiveCap = slot.mut() ? Capability.MUT_SHARED : slot.capability();
            for (NodeId target : slot.targetNodes()) {
                if (target instanceof NodeId.AllocSite site) {
                    InstanceType built = ec.constructedBabbleInstances.get(site.typedNodeId());
                    if (built != null && !ec.host.isQualSync(built, effectiveCap)) {
                        return "captures non-Sync receiver" + label;
                    }
                    EffectChecker.AdaptedSamSource adapted =
                            ec.adaptedSamSources.get(site.typedNodeId());
                    if (adapted != null
                            && !ec.host.isQualSync(adapted.sourceType(), effectiveCap)) {
                        return "captures non-Sync receiver" + label;
                    }
                }
            }
        }
        return null;
    }

    static java.lang.reflect.Type resolveSamReturnTypeInParam(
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

    static Capability resolveJavaReceiverTypeVarCap(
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
            if (m instanceof JavaInstanceType ji && !ji.typeArgCapabilities().isEmpty()) {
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

    static CallContract.RetainedContract resolveRetainedContract(
            EffectChecker ec, Class<?> owner, String methodName, Type resType) {
        AxiomData.MemberAxiom contract = null;
        for (Type r : Type.membersOf(Type.withoutNull(resType))) {
            Class<?> rc = JavaTypeBridge.javaClassOf(r);
            AxiomData.MemberAxiom c = AxiomRegistry.current().retainedCallbackContract(rc);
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

    static List<CallTransfer.CallbackCandidate> buildRetainedCandidates(
            EffectChecker ec, Type argType, Class<?> samClass) {
        return buildSamCandidates(ec, null, argType, ValueRef.EMPTY, samClass);
    }

    private static CallTransfer.CallbackCandidate buildSingleSamCandidate(
            EffectChecker ec, CoreEffectAnalyzer w, Type unwrapped, ValueRef argRef, Method sam) {
        if (unwrapped instanceof IntersectionType inter) {
            for (Type part : inter.members()) {
                CallTransfer.CallbackCandidate c =
                        buildSingleSamCandidate(ec, w, part, argRef, sam);
                if (!c.unknown()) {
                    return c;
                }
            }
            return CallTransfer.CallbackCandidate.UNKNOWN;
        }
        if (unwrapped instanceof FunctionType fn) {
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
        if (unwrapped instanceof InstanceType inst && sam != null) {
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
                    && ec.host.memberType(inst.descriptor(), impl) instanceof FunctionType tf) {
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
        if (unwrapped instanceof JavaInstanceType java && sam != null) {
            AxiomData.MemberAxiom ax =
                    AxiomRegistry.current()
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
            EffectChecker ec, CallContract.SlotMode[] sumModes, List<CallableParam> params) {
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
            EffectChecker ec, List<CallableParam> params) {
        CallContract.SlotMode[] out = new CallContract.SlotMode[params.size()];
        for (int i = 0; i < params.size(); i++) {
            CallableParam p = params.get(i);
            if (ec.javaResolver.isDeeplyImmutable(p.type())) {
                out[i] = CallContract.SlotMode.IMMUTABLE_BORROW;
            } else {
                out[i] = new CallContract.SlotMode(p.mut(), false, p.borrow(), p.unique(), true);
            }
        }
        return out;
    }

    static boolean isUnforwardedEnclosingCalling(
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

    static Class<?> resolveJavaParamSamClass(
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

    static Class<?>[] findOverloadSamTypes(Class<?> cls, String name, int arity) {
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

    static boolean isSamCallableArg(Type argType, EffectChecker ec) {
        if (argType instanceof FunctionType || argType instanceof Type.Overloaded) {
            return true;
        }
        if (argType instanceof Type.Union u) {
            boolean hasCallable = false;
            for (Type m : u.members()) {
                if (m instanceof FunctionType || m instanceof Type.Overloaded) {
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
