package org.babblelang.analysis.effects;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.CallContract;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.CallableSummary;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.ForIterableInfo;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.IntersectionType;
import org.babblelang.analysis.model.JavaCallProfile;
import org.babblelang.analysis.model.JavaMethodType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.ModuleSummary;
import org.babblelang.analysis.model.Purity;
import org.babblelang.analysis.model.SymbolicEffectSummary;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.typed.ArgumentBinder;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.ParsedEffectPrefix;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.analysis.types.PureOperatorRules;
import org.babblelang.effects.Effect;

/**
 * AST-free Babble call-contract builder and symbolic target resolver ({@code BIP052-D1}, {@code
 * BIP053-I1}), extracted from {@link CallTargetResolver}.
 */
final class BabbleCallContracts {
    record ResolvedBabbleTarget(
            CallableSummary summary, SymbolicEffectSummary symbolic, int invokedCbParamIdx) {}

    private final EffectChecker ec;
    private final CoreEffectAnalyzer w;

    BabbleCallContracts(EffectChecker ec, CoreEffectAnalyzer w) {
        this.ec = ec;
        this.w = w;
    }

    CallContract buildBabbleContract(
            CallableSummary summary,
            boolean isMethodCall,
            Type resType,
            Set<Integer> forwardedEffectParams,
            SymbolicEffectSummary symbolic,
            int targetCid) {
        return buildBabbleContract(
                summary, isMethodCall, resType, forwardedEffectParams, symbolic, targetCid, null);
    }

    CallContract buildBabbleContract(
            CallableSummary summary,
            boolean isMethodCall,
            Type resType,
            Set<Integer> forwardedEffectParams,
            SymbolicEffectSummary symbolic,
            int targetCid,
            List<CallableParam> substitutedParams) {
        boolean effectiveBorrowRecv =
                !isMethodCall
                        || summary.effects().borrowThis()
                        || (!summary.effects().explicitSharedThis()
                                && summary.purity().mutatesNothing()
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
                                summary.readsThis(),
                                summary.receiverMode().mayWriteRef())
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
        if (targetCid > 0) {
            Set<BindingId> raw = ec.returnedFrameLocals.get(targetCid);
            if (raw != null && !raw.isEmpty()) {
                retLocals = Set.copyOf(raw);
            }
        }
        boolean purePreserveFresh =
                summary.returnKnown()
                        && summary.purity() == Purity.PURE
                        && !(isMethodCall && summary.effects().mutThis())
                        && summary.frameWriteOwners().isEmpty();
        Capability retConstCursor =
                targetCid > 0 ? ec.returnedConstBackedCursors.get(targetCid) : null;
        CallContract.ReturnRecipe recipe =
                new CallContract.ReturnRecipe.SummaryFlow(
                        summary.returnKnown(),
                        summary.returnThis(),
                        summary.returnParams(),
                        summary.returnExternal(),
                        retLocals,
                        purePreserveFresh,
                        retConstCursor);
        boolean localFreshRecvConfined =
                summary.effects().isHermetic()
                        && effectiveBorrowRecv
                        && summary.purity().mutatesNothing();
        CallableSummary.ThisFieldFootprint concreteThisFootprint = null;
        if (isMethodCall && targetCid > 0 && ec.currentTree != null) {
            TypedCallable targetCallable = ec.currentTree.callable(targetCid);
            if (targetCallable != null && !targetCallable.isInterfaceMember()) {
                concreteThisFootprint = summary.thisFootprint();
            }
        }
        return new CallContract(
                summary.effects(),
                summary.throwsJavaError(),
                false,
                false,
                false,
                summary.frameReadOwners(),
                summary.frameWriteOwners(),
                recvMode,
                applySubstitutedParamCaps(summary.paramModes(), substitutedParams),
                false,
                cbs,
                recipe,
                localFreshRecvConfined,
                false,
                false,
                concreteThisFootprint);
    }

    CallContract buildConstructorContract(
            CallableSummary cs, Set<Integer> forwarded, CallContract.ReturnRecipe recipe) {
        return buildConstructorContract(cs, forwarded, recipe, null, null, null);
    }

    CallContract buildConstructorContract(
            CallableSummary cs,
            Set<Integer> forwarded,
            CallContract.ReturnRecipe recipe,
            TypeDescriptor node,
            List<CallableParam> ctorParams,
            Type resType) {
        boolean ctorFresh = cs.effects().isHermetic() && cs.effects().borrowThis();
        CallContract.SlotMode[] modes =
                applyGenericCtorParamCaps(cs.paramModes(), node, ctorParams, resType);
        return new CallContract(
                cs.effects(),
                cs.throwsJavaError(),
                false,
                false,
                false,
                cs.frameReadOwners(),
                cs.frameWriteOwners(),
                null,
                modes,
                false,
                buildForwardedCallbackClauses(forwarded, null),
                recipe,
                ctorFresh);
    }

    private static CallContract.SlotMode[] applySubstitutedParamCaps(
            CallContract.SlotMode[] base, List<CallableParam> substitutedParams) {
        if (substitutedParams == null || substitutedParams.isEmpty() || base.length == 0) {
            return base;
        }
        CallContract.SlotMode[] out = null;
        int n = Math.min(base.length, substitutedParams.size());
        for (int i = 0; i < n; i++) {
            CallContract.SlotMode pm = base[i];
            if (!pm.mut()
                    && !pm.borrow()
                    && !pm.unique()
                    && substitutedParams.get(i).capability() == Capability.MUT_SHARED) {
                if (out == null) {
                    out = base.clone();
                }
                out[i] = new CallContract.SlotMode(true, false, false, false, pm.read(), true);
            }
        }
        return out != null ? out : base;
    }

    static List<CallableParam> substituteGenericCtorParams(
            List<CallableParam> ctorParams, TypeDescriptor node, Type resType) {
        if (node == null
                || ctorParams == null
                || ctorParams.isEmpty()
                || !(resType instanceof InstanceType inst)
                || inst.typeArgCapabilities().isEmpty()
                || node.typeParameters.isEmpty()) {
            return ctorParams;
        }
        Map<String, Capability> capEnv = new HashMap<>();
        int count = Math.min(node.typeParameters.size(), inst.typeArgCapabilities().size());
        for (int i = 0; i < count; i++) {
            capEnv.put(node.typeParameters.get(i), inst.typeArgCapabilities().get(i));
        }
        List<CallableParam> out = null;
        for (int i = 0; i < ctorParams.size(); i++) {
            CallableParam p = ctorParams.get(i);
            if (p.capability() == Capability.CONST_SHARED
                    && Type.withoutNull(p.type()) instanceof TypeVar tv) {
                Capability concreteCap = capEnv.get(tv.name());
                if (concreteCap != null && concreteCap != p.capability()) {
                    if (out == null) {
                        out = new ArrayList<>(ctorParams);
                    }
                    out.set(
                            i,
                            new CallableParam(
                                    p.name(),
                                    p.type(),
                                    p.optional(),
                                    p.keywordOnly(),
                                    p.rest(),
                                    concreteCap));
                }
            }
        }
        return out != null ? out : ctorParams;
    }

    private static CallContract.SlotMode[] applyGenericCtorParamCaps(
            CallContract.SlotMode[] base,
            TypeDescriptor node,
            List<CallableParam> ctorParams,
            Type resType) {
        if (node == null
                || ctorParams == null
                || !(resType instanceof InstanceType inst)
                || inst.typeArgCapabilities().isEmpty()
                || node.typeParameters.isEmpty()) {
            return base;
        }
        Map<String, Capability> capEnv = new HashMap<>();
        int count = Math.min(node.typeParameters.size(), inst.typeArgCapabilities().size());
        for (int i = 0; i < count; i++) {
            capEnv.put(node.typeParameters.get(i), inst.typeArgCapabilities().get(i));
        }
        CallContract.SlotMode[] out = null;
        int n = Math.min(base.length, ctorParams.size());
        for (int i = 0; i < n; i++) {
            CallContract.SlotMode pm = base[i];
            if (!pm.mut()
                    && !pm.borrow()
                    && !pm.unique()
                    && Type.withoutNull(ctorParams.get(i).type()) instanceof TypeVar tv
                    && capEnv.get(tv.name()) == Capability.MUT_SHARED) {
                if (out == null) {
                    out = base.clone();
                }
                out[i] = new CallContract.SlotMode(true, false, false, false, pm.read(), true);
            }
        }
        return out != null ? out : base;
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

    List<CallTransfer.CallArg> buildBabbleArgs(
            TypedExpr call,
            List<CallableParam> calleeParams,
            Set<Integer> forwardedEffectParams,
            SymbolicEffectSummary parametricSym,
            List<TypedExpr.CallArg> args,
            TypedExpr[] argExprs,
            String[] argLabels,
            AliasHeapModel.ValueRef[] argRefs,
            LoweringTargets.SpreadAdapt[] explicitAdapts) {
        LoweringTargets.SpreadAdapt[] callAdapts =
                explicitAdapts != null ? explicitAdapts : TypedExpr.spreadAdaptsOf(call);
        List<CallTransfer.CallArg> out = new ArrayList<>(args.size());
        for (int i = 0; i < args.size(); i++) {
            int pIdx = ArgumentBinder.parameterIndexForArg(calleeParams, args, i);
            Type argType = w.effectiveType(argExprs[i]);
            AliasHeapModel.ValueRef effectiveRef = argRefs[i];
            boolean copiedSpread = false;
            boolean mutCopiedSpread = false;
            if (args.get(i).isSpread()) {
                w.recordTargetRead(argRefs[i], argType, w.capOf(argExprs[i]));
                LoweringTargets.SpreadAdapt adapt =
                        callAdapts != null && i < callAdapts.length
                                ? callAdapts[i]
                                : args.get(i).spreadAdapt();
                if (adapt != null
                        && (adapt.kind() == LoweringTargets.SpreadKind.TO_LIST_COPY
                                || adapt.kind() == LoweringTargets.SpreadKind.TO_ARRAY)) {
                    copiedSpread = true;
                    Type unwrappedArg = Type.withoutNull(argType);
                    if (!(unwrappedArg instanceof Type.Array)) {
                        ForIterableInfo iterInfo = ec.host.resolveForIterableInfo(argType);
                        if (iterInfo != null) {
                            OperatorAndLoopEffectAnalyzer.applyForIterableEffects(
                                    w, argType, iterInfo, argRefs[i], argExprs[i], new boolean[3]);
                        } else {
                            w.accum.nothrow = false;
                        }
                    }
                    Type elemType = ec.host.extractSequenceElement(argType);
                    int spreadSite =
                            argExprs[i] != null
                                    ? argExprs[i].nodeId()
                                    : w.flow.syntheticSiteId(argExprs[i]);
                    if ((elemType != null && ec.javaResolver.isDeeplyImmutable(elemType))
                            || w.isUnattachedUniqueOrImmutable(argRefs[i], argType, argExprs[i])) {
                        effectiveRef =
                                w.flow.allocate(spreadSite, AliasHeapModel.Ownership.UNIQUE, null);
                    } else {
                        mutCopiedSpread = true;
                        effectiveRef =
                                w.flow.allocate(
                                        spreadSite, AliasHeapModel.Ownership.LOCAL_FRESH, null);
                        w.flow.heap =
                                w.flow.heap.writeElement(
                                        effectiveRef,
                                        null,
                                        argRefs[i],
                                        false,
                                        w.pinnedNodesAt(argExprs[i]));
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
                candidates = buildBabbleCallbackCandidates(argType, effectiveRef);
            }
            org.babblelang.analysis.model.Capability expectedCap =
                    pIdx >= 0 && pIdx < calleeParams.size()
                            ? calleeParams.get(pIdx).capability()
                            : null;
            Type formalParamType =
                    pIdx >= 0 && pIdx < calleeParams.size() ? calleeParams.get(pIdx).type() : null;
            org.babblelang.analysis.model.Capability argCap = w.capOf(argExprs[i]);
            if (EffectEscapeRules.isImplicitSamAdaptation(argType, formalParamType)) {
                argCap =
                        argCap.isBorrowed()
                                ? org.babblelang.analysis.model.Capability.MUT_BORROWED
                                : org.babblelang.analysis.model.Capability.MUT_UNIQUE;
            }
            out.add(
                    new CallTransfer.CallArg(
                            pIdx,
                            pName,
                            argLabels[i],
                            argExprs[i],
                            argType,
                            argRefs[i],
                            effectiveRef,
                            copiedSpread,
                            mutCopiedSpread,
                            InitEffectAnalyzer.isDirectThisExpr(argExprs[i]),
                            argCap,
                            expectedCap,
                            formalParamType,
                            forwardedParam,
                            ownerSymIdx,
                            candidates));
            if (args.get(i).isSpread() && argType instanceof TupleType tup && pIdx >= 0) {
                checkTupleSpreadExclusivity(calleeParams, pIdx, tup, argRefs[i], argExprs[i]);
                addTupleSpreadComponentArgs(
                        out,
                        calleeParams,
                        forwardedEffectParams,
                        parametricSym,
                        pIdx,
                        tup,
                        i,
                        argExprs,
                        argLabels,
                        argRefs);
            }
        }
        return out;
    }

    /**
     * A tuple spread binds one tuple to several fixed parameters, but it is a single call argument,
     * so the pairwise exclusivity check never compares its components. Two components bound to
     * parameters of which one is {@code mut} or {@code unique} must not alias ({@code
     * addInto(...tuple of (mut shared Box, mut shared Box) (b, b))}); a component whose target is
     * not tracked exactly may alias any other (BIP032 round 28).
     */
    private void checkTupleSpreadExclusivity(
            List<CallableParam> calleeParams,
            int firstParam,
            TupleType tup,
            AliasHeapModel.ValueRef tupleRef,
            TypedExpr argExpr) {
        if (!tup.isConcrete() || tupleRef == null || tupleRef.isEmpty()) {
            return;
        }
        int n = Math.min(tup.size(), calleeParams.size() - firstParam);
        Set<AliasHeapModel.NodeId> pinned = w.pinnedNodesAt(argExpr);
        for (int x = 0; x < n; x++) {
            for (int y = x + 1; y < n; y++) {
                if (!exclusiveParam(calleeParams.get(firstParam + x))
                        && !exclusiveParam(calleeParams.get(firstParam + y))) {
                    continue;
                }
                if (ec.javaResolver.isDeeplyImmutable(tup.elements().get(x).type())
                        || ec.javaResolver.isDeeplyImmutable(tup.elements().get(y).type())) {
                    continue;
                }
                Set<AliasHeapModel.NodeId> ex =
                        w.flow.heap.exactIndexedElements(tupleRef, "[lit:i:" + x + "]", pinned);
                Set<AliasHeapModel.NodeId> ey =
                        w.flow.heap.exactIndexedElements(tupleRef, "[lit:i:" + y + "]", pinned);
                if (ex == null
                        || ey == null
                        || w.flow.heap.staticallyAliases(
                                AliasHeapModel.ValueRef.of(ex),
                                false,
                                AliasHeapModel.ValueRef.of(ey),
                                false)) {
                    String label = w.tree.exprLabel(argExpr);
                    w.report(
                            "Exclusivity error: mut target " + label + " aliases argument " + label,
                            argExpr);
                    return;
                }
            }
        }
    }

    /**
     * A tuple spread is one call argument bound to several parameters: the components after the
     * first get their own argument, so a {@code calling} callback or a {@code mut} / {@code unique}
     * parameter they bind is checked like a direct argument (BIP032 round 29).
     */
    private void addTupleSpreadComponentArgs(
            List<CallTransfer.CallArg> out,
            List<CallableParam> calleeParams,
            Set<Integer> forwardedEffectParams,
            SymbolicEffectSummary parametricSym,
            int firstParam,
            TupleType tup,
            int i,
            TypedExpr[] argExprs,
            String[] argLabels,
            AliasHeapModel.ValueRef[] argRefs) {
        if (!tup.isConcrete()) {
            return;
        }
        int n = Math.min(tup.size(), calleeParams.size() - firstParam);
        Set<AliasHeapModel.NodeId> pinned = w.pinnedNodesAt(argExprs[i]);
        for (int k = 1; k < n; k++) {
            int pIdx = firstParam + k;
            CallableParam param = calleeParams.get(pIdx);
            boolean cbSlot =
                    forwardedEffectParams.contains(pIdx)
                            || (parametricSym != null && parametricSym.calledCallbacks.get(pIdx));
            if (!cbSlot && !exclusiveParam(param)) {
                continue;
            }
            Type elemType = tup.elements().get(k).type();
            Set<AliasHeapModel.NodeId> exact =
                    argRefs[i] == null || argRefs[i].isEmpty()
                            ? null
                            : w.flow.heap.exactIndexedElements(
                                    argRefs[i], "[lit:i:" + k + "]", pinned);
            AliasHeapModel.ValueRef ref =
                    exact != null
                            ? AliasHeapModel.ValueRef.of(exact)
                            : AliasHeapModel.ValueRef.EMPTY;
            out.add(
                    new CallTransfer.CallArg(
                            pIdx,
                            param.name(),
                            argLabels[i],
                            argExprs[i],
                            elemType,
                            ref,
                            ref,
                            false,
                            false,
                            false,
                            w.capOf(argExprs[i]),
                            param.capability(),
                            param.type(),
                            false,
                            -1,
                            cbSlot ? buildBabbleCallbackCandidates(elemType, ref) : List.of()));
        }
    }

    /**
     * The value of an omitted defaulted parameter is an argument of the call too, so it takes part
     * in the shallow {@code mut} disjointness check ({@code BIP007-D9}). Follows defaults that name
     * an outer binding, an earlier parameter, {@code this}, or a field of one of these; any other
     * default yields a value the call site cannot name.
     */
    void checkOmittedDefaultExclusivity(
            TypedExpr call,
            CallContract contract,
            int targetCid,
            List<TypedExpr.CallArg> args,
            List<CallTransfer.CallArg> callArgs,
            CallTransfer.CallSiteInput input) {
        TypedCallable target =
                targetCid > 0 && ec.currentTree != null ? ec.currentTree.callable(targetCid) : null;
        if (target == null || args.stream().anyMatch(TypedExpr.CallArg::isSpread)) {
            return;
        }
        Map<Integer, CallTransfer.CallArg> supplied = new HashMap<>();
        for (CallTransfer.CallArg a : callArgs) {
            supplied.putIfAbsent(a.formalIndex(), a);
        }
        CallContract.SlotMode recvMode = input.hasReceiver() ? contract.receiverMode() : null;
        for (int i = 0; i < target.params().size(); i++) {
            TypedParam p = target.params().get(i);
            if (p.defaultValue() == null
                    || p.isMut() // bindDefaultParam already requires a fresh unique value
                    || supplied.containsKey(i)
                    || ec.javaResolver.isDeeplyImmutable(p.type())) {
                continue;
            }
            AliasHeapModel.ValueRef ref =
                    omittedDefaultRef(p.defaultValue(), target, supplied, input.receiverRef());
            if (ref.isEmpty()) {
                continue;
            }
            if (recvMode != null
                    && isExclusiveSlot(recvMode)
                    && w.flow.heap.staticallyAliases(
                            input.receiverRef(), recvMode.shallow(), ref, false)) {
                reportDefaultAlias(input.receiverLabel(), p, call);
                return;
            }
            for (CallTransfer.CallArg a : supplied.values()) {
                CallContract.SlotMode pm = contract.paramModeFor(a.formalIndex());
                if (pm != null
                        && isExclusiveSlot(pm)
                        && w.flow.heap.staticallyAliases(a.rawRef(), pm.shallow(), ref, false)) {
                    reportDefaultAlias(a.label(), p, a.siteKey());
                    return;
                }
            }
        }
    }

    private static boolean isExclusiveSlot(CallContract.SlotMode pm) {
        return (pm.mut() && pm.borrow()) || pm.unique();
    }

    private void reportDefaultAlias(String label, TypedParam param, Object site) {
        w.report(
                "Exclusivity error: mut target "
                        + label
                        + " aliases default value of parameter "
                        + param.name(),
                site);
    }

    private AliasHeapModel.ValueRef omittedDefaultRef(
            TypedExpr expr,
            TypedCallable target,
            Map<Integer, CallTransfer.CallArg> supplied,
            AliasHeapModel.ValueRef recvRef) {
        TypedExpr inner = CoreEffectAnalyzer.unwrapParens(expr);
        if (inner instanceof TypedExpr.ThisRef) {
            return recvRef;
        }
        if (inner instanceof TypedExpr.FieldRead fr && !fr.isStatic()) {
            AliasHeapModel.ValueRef base =
                    omittedDefaultRef(fr.receiver(), target, supplied, recvRef);
            return base.isEmpty()
                    ? base
                    : w.flow.heap.readField(base, fr.fieldName(), false).value();
        }
        if (!(inner instanceof TypedExpr.VarRef var) || var.binding() == null) {
            return AliasHeapModel.ValueRef.EMPTY;
        }
        for (int i = 0; i < target.params().size(); i++) {
            if (var.binding().equals(target.params().get(i).binding())) {
                CallTransfer.CallArg arg = supplied.get(i);
                return arg != null ? arg.rawRef() : AliasHeapModel.ValueRef.EMPTY;
            }
        }
        AliasHeapModel.ValueRef bound = w.flow.env.get(var.binding());
        if (bound != null) {
            return bound.moved() ? AliasHeapModel.ValueRef.EMPTY : bound;
        }
        w.flow.heap = w.flow.heap.ensureOuterBinding(var.binding());
        return AliasHeapModel.ValueRef.of(new AliasHeapModel.NodeId.OuterBinding(var.binding()));
    }

    private static boolean exclusiveParam(CallableParam p) {
        org.babblelang.analysis.model.Capability c = p.capability();
        return c != null && (c.isMut() || c.isUnique());
    }

    List<CallTransfer.CallbackCandidate> buildBabbleCallbackCandidates(
            Type argType, AliasHeapModel.ValueRef argRef) {
        List<CallTransfer.CallbackCandidate> out = new ArrayList<>();
        for (Type m : Type.membersOf(argType)) {
            if (m instanceof FunctionType f) {
                out.add(candidateForFunction(f, argRef));
            } else if (m instanceof Type.Overloaded ov) {
                for (FunctionType f : ov.alternatives()) {
                    out.add(candidateForFunction(f, argRef));
                }
            } else if (m instanceof JavaMethodType jm) {
                JavaCallProfile prof =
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
                                argRef != null
                                        ? argRef.withoutSourceBinding()
                                        : AliasHeapModel.ValueRef.EMPTY,
                                false,
                                CallableSummary.EMPTY_BITS));
            } else if (m instanceof Type.ClassValue cv && !cv.descriptor().isInterface()) {
                int ctorCount = Math.max(1, cv.descriptor().constructors.size());
                boolean added = false;
                for (int ci = 0; ci < ctorCount; ci++) {
                    CallableSummary cs = ec.constructorSummary(cv.descriptor(), ci);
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
                                    argRef != null
                                            ? argRef.withoutSourceBinding()
                                            : AliasHeapModel.ValueRef.EMPTY,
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
            FunctionType fn, AliasHeapModel.ValueRef argRef) {
        int cid = w.tree.typingFacts().functionLiteralId(fn);
        boolean immRet = ec.javaResolver.isDeeplyImmutable(fn.result());
        if (cid > 0 && ec.summaries.containsKey(cid)) {
            CallableSummary base = ec.summaries.get(cid);
            TypedCallable target = w.tree.callable(cid);
            CallableSummary sum =
                    target != null
                                    && (target.isInterfaceDefault()
                                            || target.declaredEffects().io()
                                            || target.declaredEffects().explicitVolatile())
                            ? visibleOrBuilt(ec, target, base)
                            : ec.visibleSummaries.getOrDefault(cid, base);
            AliasHeapModel.ValueRef retRef =
                    immRet
                            ? AliasHeapModel.ValueRef.EMPTY
                            : JavaSamLowering.computeCandidateReturnRef(ec, w, cid, sum, argRef);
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
                    isLexicallyEnclosedInWalker(cid),
                    retRef,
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
                immRet || argRef == null
                        ? AliasHeapModel.ValueRef.EMPTY
                        : argRef.withoutSourceBinding(),
                immRet,
                CallableSummary.EMPTY_BITS);
    }

    Map<Integer, List<CallTransfer.CallbackCandidate>> buildOmittedSymbolicDefaults(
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
                                    AliasHeapModel.ValueRef.EMPTY)));
        }
        return out;
    }

    Map<Integer, List<CallTransfer.CallbackCandidate>> buildOmittedCallbackDefaults(
            FunctionType fn, List<CallTransfer.CallArg> callArgs) {
        return buildOmittedCallbackDefaults(fn.parameters(), fn.forwardedEffectParams(), callArgs);
    }

    Map<Integer, List<CallTransfer.CallbackCandidate>> buildOmittedCallbackDefaults(
            List<CallableParam> params,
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
                if (m instanceof FunctionType f) {
                    defs.add(candidateForStaticFunctionType(f));
                } else if (m instanceof Type.Overloaded ov) {
                    for (FunctionType f : ov.alternatives()) {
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

    private CallTransfer.CallbackCandidate candidateForStaticFunctionType(FunctionType fn) {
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
                AliasHeapModel.ValueRef.EMPTY);
    }

    private CallContract.SlotMode[] slotModesFromParameters(List<CallableParam> params) {
        CallContract.SlotMode[] out = new CallContract.SlotMode[params.size()];
        for (int i = 0; i < params.size(); i++) {
            CallableParam p = params.get(i);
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

    Set<Integer> constructorForwardedParams(TypedTypeDecl td, int ctorIdx) {
        if (td == null) {
            return Set.of();
        }
        for (TypedCallable init : td.inits()) {
            if (init.isConstructor() && init.ctorIndex() == ctorIdx) {
                return init.forwardedParams();
            }
        }
        return Set.of();
    }

    boolean isForwardedParamExpr(TypedExpr expr) {
        if (expr == null) {
            return false;
        }
        TypedExpr unwrapped = CoreEffectAnalyzer.unwrapParens(expr);
        if (!(unwrapped instanceof TypedExpr.VarRef ref) || ref.binding() == null) {
            return false;
        }
        BindingId decl = ref.binding();
        return forwardsParameter(decl);
    }

    private boolean forwardsParameter(BindingId decl) {
        Integer idx = w.config.paramIndex().get(decl);
        if (idx != null && w.config.forwardedParams().contains(idx)) {
            return true;
        }
        if (w.ownerCallable != null && w.ownerCallable.pseudoForwarded().containsKey(decl)) {
            return true;
        }
        if (decl.kind() == BindingId.BindingKind.PARAM) {
            for (int encCid : w.callingFrameChain) {
                TypedCallable encFn = w.tree.callable(encCid);
                if (encFn == null) {
                    continue;
                }
                if (encFn.pseudoForwarded().containsKey(decl)) {
                    w.accum.nothrow = false;
                    w.accum.terminating = false;
                    return true;
                }
                for (TypedParam tp : encFn.params()) {
                    if (decl.equals(tp.binding()) && encFn.forwardedParams().contains(tp.index())) {
                        w.accum.nothrow = false;
                        w.accum.terminating = false;
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private EffectSet withCapturedCallbackEffects(FunctionType fn) {
        EffectSet effects = fn.effects();
        for (String name : fn.capturedCallings()) {
            TypedParam found = resolveEnclosingParamByName(name);
            if (found != null && found.binding() != null) {
                if (forwardsParameter(found.binding())) {
                    w.accum.stmtHasSideEffect = true;
                    continue;
                }
                if (found.type() instanceof FunctionType cb) {
                    effects = effects.combineForwarded(cb.effects());
                    continue;
                }
            }
            effects = effects.combineForwarded(EffectSet.IO_DECLARED);
        }
        return effects;
    }

    private TypedParam resolveEnclosingParamByName(String name) {
        TypedCallable cur = w.ownerCallable;
        Set<Integer> visited = new HashSet<>();
        while (cur != null && visited.add(cur.id())) {
            for (TypedParam p : cur.params()) {
                if (name.equals(p.name())) {
                    return p;
                }
            }
            cur = cur.enclosingCallableId() > 0 ? w.tree.callable(cur.enclosingCallableId()) : null;
        }
        return null;
    }

    private int resolveDirectForwardedParamIndex(TypedExpr expr) {
        if (expr == null) {
            return -1;
        }
        TypedExpr unwrapped = CoreEffectAnalyzer.unwrapParens(expr);
        if (!(unwrapped instanceof TypedExpr.VarRef ref) || ref.binding() == null) {
            return -1;
        }
        Integer idx = w.config.paramIndex().get(ref.binding());
        return (idx != null && w.config.forwardedParams().contains(idx)) ? idx : -1;
    }

    private CallableSummary unforwardedEnclosingCallingSummary(
            FunctionType fn, TypedExpr calleeExpr) {
        if (calleeExpr == null) {
            return null;
        }
        TypedExpr unwrapped = CoreEffectAnalyzer.unwrapParens(calleeExpr);
        if (!(unwrapped instanceof TypedExpr.VarRef ref) || ref.binding() == null) {
            return null;
        }
        if (!InitEffectAnalyzer.isEnclosingCallingParam(w.tree, w.ownerCallableId, ref.binding())) {
            return null;
        }
        w.accum.stmtHasSideEffect = true;
        int n = fn.parameters().size();
        boolean[] mp = new boolean[n];
        boolean[] bp = new boolean[n];
        boolean[] up = new boolean[n];
        for (int i = 0; i < n; i++) {
            mp[i] = fn.parameters().get(i).mut();
            bp[i] = fn.parameters().get(i).borrow();
            up[i] = fn.parameters().get(i).unique();
        }
        return new CallableSummary(EffectSet.IO_DECLARED, mp, bp, up);
    }

    ResolvedBabbleTarget resolveBabbleCallTarget(
            TypedExpr call,
            FunctionType fn,
            TypedExpr calleeExpr,
            TypedExpr receiverExpr,
            List<TypedExpr.CallArg> args,
            AliasHeapModel.ValueRef[] argRefs) {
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
                                    Effect.NOTHROW,
                                    Effect.THREADSAFE),
                            false,
                            true,
                            fn.effects().uniqueResult(),
                            true);
            return new ResolvedBabbleTarget(
                    new CallableSummary(pureModForward, mp, bp, up),
                    null,
                    resolveDirectForwardedParamIndex(calleeExpr));
        }

        CallableSummary unforwarded = unforwardedEnclosingCallingSummary(fn, calleeExpr);
        if (unforwarded != null) {
            return new ResolvedBabbleTarget(unforwarded, null, -1);
        }

        int cbParamIdx = w.resolveParamCallbackIndex(calleeExpr);
        if (cbParamIdx >= 0) {
            w.accum.stmtHasSideEffect = true;
            w.symbolic.calledCallbacks.set(cbParamIdx);
            for (int i = 0; i < args.size(); i++) {
                int slotIdx = ArgumentBinder.parameterIndexForArg(fn.parameters(), args, i);
                if (slotIdx >= 0) {
                    w.recordCallbackArgFlow(cbParamIdx, slotIdx, argRefs[i]);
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
                                    Effect.NOTHROW,
                                    Effect.THREADSAFE),
                            false,
                            true,
                            fn.effects().uniqueResult(),
                            true);
            return new ResolvedBabbleTarget(
                    new CallableSummary(pureResidual, mp, bp, up), null, cbParamIdx);
        }

        if (PureOperatorRules.isBuiltinFunction(fn)) {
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
                    new CallableSummary(fn.effects(), mp, bp, up), null, -1);
        }

        boolean isSuperReceiver = receiverExpr instanceof TypedExpr.SuperRef;
        boolean interfaceDispatch =
                receiverExpr != null
                        && !isSuperReceiver
                        && isInterfaceReceiverType(w.effectiveType(receiverExpr));
        boolean hasConcreteReceiver = receiverExpr != null && !interfaceDispatch;
        ResolvedBabbleTarget known =
                resolveKnownBabbleTarget(
                        ec,
                        w.tree,
                        fn,
                        -1,
                        interfaceDispatch,
                        hasConcreteReceiver,
                        isSuperReceiver,
                        w.ownerCallableId);
        if (known != null) {
            return known;
        }

        int n = fn.parameters().size();
        boolean[] mp = new boolean[n];
        boolean[] bp = new boolean[n];
        boolean[] up = new boolean[n];
        boolean[] rp = new boolean[n];
        for (int i = 0; i < n; i++) {
            CallableParam p = fn.parameters().get(i);
            mp[i] = p.mut();
            bp[i] = p.borrow();
            up[i] = p.unique();
            rp[i] = !ec.javaResolver.isDeeplyImmutable(p.type());
        }
        EffectSet effects =
                fn.capturedCallings().isEmpty() ? fn.effects() : withCapturedCallbackEffects(fn);
        boolean isStaticReceiver =
                receiverExpr != null && w.effectiveType(receiverExpr) instanceof Type.ClassValue;
        String ifaceMethodName = extractCalledMemberName(call, calleeExpr);
        boolean deepMutThis =
                effects.mutThis()
                        && !(interfaceDispatch
                                && ifaceMethodName != null
                                && InheritedAxiomChecker.isGuaranteedShallowInterfaceCall(
                                        ec,
                                        w.effectiveType(receiverExpr),
                                        ifaceMethodName,
                                        args.size()));
        CallableSummary sigSum =
                new CallableSummary(
                        effects,
                        mp,
                        bp,
                        up,
                        Set.of(),
                        Set.of(),
                        deepMutThis,
                        CallableSummary.EMPTY_BITS,
                        false,
                        false,
                        false,
                        CallableSummary.EMPTY_BITS,
                        rp,
                        !isStaticReceiver,
                        !effects.isNothrow());
        return new ResolvedBabbleTarget(sigSum, null, -1);
    }

    private static String extractCalledMemberName(TypedExpr call, TypedExpr calleeExpr) {
        if (call instanceof TypedExpr.CallMethod cm) {
            return cm.methodName();
        }
        TypedExpr inner = CallTargetResolver.unwrapParensAndTypeApply(calleeExpr);
        if (inner instanceof TypedExpr.FieldRead fr) {
            return fr.fieldName();
        }
        if (inner instanceof TypedExpr.BoundMethod bm) {
            return bm.methodName();
        }
        return null;
    }

    /**
     * Single shared callee-target resolver for concrete Babble functions and methods ({@code
     * BIP053} §6.4 item 7). Returns {@code null} when the call must fall back to the declared
     * signature contract (interface dispatch, bound interface default methods without a concrete
     * receiver, pseudo-forwarded callables, or unknown dynamic function values).
     */
    static ResolvedBabbleTarget resolveKnownBabbleTarget(
            EffectChecker ec,
            TypedProgramTree tree,
            FunctionType fn,
            int targetCidHint,
            boolean interfaceDispatch,
            boolean hasConcreteReceiver,
            boolean isSuperCall,
            int ownerCallableId) {
        if (interfaceDispatch) {
            return null;
        }
        int targetCid =
                targetCidHint > 0 ? targetCidHint : tree.typingFacts().functionLiteralId(fn);
        TypedCallable targetCallable = targetCid > 0 ? tree.callable(targetCid) : null;
        if (targetCallable != null) {
            if (!targetCallable.pseudoForwarded().isEmpty()) {
                return null;
            }
            if (targetCallable.isInterfaceDefault() && !hasConcreteReceiver) {
                return null;
            }
            ParsedEffectPrefix targetPrefix = targetCallable.declaredEffects();
            SymbolicEffectSummary sym = ec.symbolicSummaries.get(targetCid);
            boolean canUseParametric =
                    !targetCallable.isInterfaceDefault()
                            && !targetPrefix.axiom()
                            && !targetPrefix.explicitVolatile()
                            && !targetPrefix.io()
                            && fn.forwardedEffectParams().isEmpty()
                            && sym != null
                            && sym.isParametric();
            if (canUseParametric) {
                return new ResolvedBabbleTarget(residualSummaryOf(sym), sym, -1);
            }
            CallableSummary base = ec.summaries.get(targetCid);
            if (base != null) {
                boolean maskIfaceDefault = targetCallable.isInterfaceDefault() && !isSuperCall;
                boolean maskVisibility =
                        ownerCallableId < 0
                                || maskIfaceDefault
                                || (targetCid != ownerCallableId
                                        && (targetPrefix.io() || targetPrefix.explicitVolatile()));
                CallableSummary resolved;
                if (isSuperCall
                        && targetCallable.isInterfaceDefault()
                        && !targetPrefix.io()
                        && !targetPrefix.explicitVolatile()) {
                    resolved = base;
                } else {
                    resolved =
                            maskVisibility
                                    ? visibleOrBuilt(ec, targetCallable, base)
                                    : ec.visibleSummaries.getOrDefault(targetCid, base);
                }
                return new ResolvedBabbleTarget(resolved, sym, -1);
            }
            return null;
        }
        CallableSummary sessionSum = ec.host.externalSummaryOf(fn);
        if (sessionSum != null) {
            return new ResolvedBabbleTarget(sessionSum, null, -1);
        }
        ModuleSummary.CallableEffectTemplate template = ec.host.remoteCallableTemplate(fn);
        if (template != null) {
            SharedCaptures.onImportedCall(ec, ownerCallableId, template);
            SymbolicEffectSummary sym = template.summary();
            if (sym.isParametric() && fn.forwardedEffectParams().isEmpty()) {
                return new ResolvedBabbleTarget(residualSummaryOf(sym), sym, -1);
            }
            return new ResolvedBabbleTarget(template.base(), sym, -1);
        }
        return null;
    }

    private static CallableSummary visibleOrBuilt(
            EffectChecker ec, TypedCallable target, CallableSummary base) {
        CallableSummary vis = ec.visibleSummaries.get(target.id());
        return vis != null ? vis : ec.buildVisibleSummary(target, base);
    }

    static boolean isInterfaceReceiverType(Type recvType) {
        Type unwrapped = Type.withoutNull(recvType);
        if (unwrapped instanceof InstanceType inst) {
            return inst.descriptor().isInterface();
        }
        if (unwrapped instanceof Type.Union u) {
            for (Type m : u.members()) {
                if (isInterfaceReceiverType(m)) {
                    return true;
                }
            }
            return false;
        }
        if (unwrapped instanceof IntersectionType inter) {
            boolean anyIface = false;
            for (Type m : inter.members()) {
                if (Type.withoutNull(m) instanceof InstanceType inst) {
                    if (!inst.descriptor().isInterface()) {
                        return false;
                    }
                    anyIface = true;
                }
            }
            return anyIface;
        }
        return false;
    }

    private static CallableSummary residualSummaryOf(SymbolicEffectSummary sym) {
        return new CallableSummary(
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

    boolean isLexicallyEnclosedInWalker(int targetCid) {
        TypedCallable cur = w.tree.callable(targetCid);
        if (cur == null || cur.ownerTypeDeclId() > 0) {
            return false;
        }
        int encCid = cur.enclosingCallableId();
        Set<Integer> visited = new HashSet<>();
        while (encCid > 0 && visited.add(encCid)) {
            if (encCid == w.ownerCallableId || w.frameChain.contains(encCid)) {
                return true;
            }
            TypedCallable enc = w.tree.callable(encCid);
            if (enc == null || enc.ownerTypeDeclId() > 0) {
                return false;
            }
            encCid = enc.enclosingCallableId();
        }
        return false;
    }
}
