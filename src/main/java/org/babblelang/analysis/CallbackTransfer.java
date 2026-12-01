package org.babblelang.analysis;

import java.util.List;

/**
 * ANTLR-free, reflection-free unified callback transfer engine executed during Step 5 of {@link
 * CallTransfer#apply} ({@code BIP052-D3}, {@code BIP052-D13}, {@code BIP052-D14}).
 *
 * <p>Handles explicit {@code fn calling f} forwarding, implicit parametric {@link
 * SymbolicEffectSummary} higher-order calls, and Java SAM callbacks (synchronous + retained) in one
 * place, iterating every member of {@code Type.membersOf(argType)} with a strict {@code ⊤}-default
 * on unknown members ({@code BIP052-D4}).
 */
final class CallbackTransfer {
    private CallbackTransfer() {}

    static Reachability.Origin applyCallbacks(
            CallContract contract,
            CallTransfer.CallSiteInput input,
            Reachability.Origin recvOrig,
            boolean effectiveMutRecv,
            EffectFlowState state,
            EffectDiagnosticPort port,
            List<CallTransfer.ExclusivityParticipant> participants,
            int nextOrder) {
        Reachability.Origin cbReturned = Reachability.Origin.IMMUTABLE;
        List<CallTransfer.CallArg> args = input.args();
        for (CallContract.CallbackClause cb : contract.callbacks()) {
            int argIndex = -1;
            CallTransfer.CallArg matched = null;
            for (int i = 0; i < args.size(); i++) {
                if (args.get(i).formalIndex() == cb.paramIndex()) {
                    argIndex = i;
                    matched = args.get(i);
                    break;
                }
            }
            if (matched == null) {
                // Omitted callback parameter uses its static default value (BIP032 E2).
                List<CallTransfer.CallbackCandidate> defs =
                        input.omittedCallbackDefaults().getOrDefault(cb.paramIndex(), List.of());
                for (CallTransfer.CallbackCandidate cand : defs) {
                    applyOmittedDefaultCallback(cand, state);
                }
                continue;
            }
            if (matched.forwardedCallbackParam()) {
                state.accum.stmtHasSideEffect = true;
                port.checkCaseForwardedCallback(matched.siteKey());
                continue;
            }
            if (matched.ownerSymbolicCallbackIdx() >= 0 && !cb.explicitForwarding()) {
                forwardSymbolicCallback(cb, matched, input, recvOrig, state);
                if (cb.invocation().isRetained() && cb.retainedContract() != null) {
                    checkRetainedCallbackCandidates(matched, cb.retainedContract(), port);
                }
                continue;
            }
            if (matched.callbackCandidates().isEmpty()
                    && (matched.type() == Type.NULL || matched.type() == Type.ERROR)) {
                continue;
            }
            List<CallTransfer.CallbackCandidate> candidates =
                    matched.callbackCandidates().isEmpty()
                            ? List.of(CallTransfer.CallbackCandidate.UNKNOWN)
                            : matched.callbackCandidates();
            if (cb.invocation().isSynchronous()) {
                for (CallTransfer.CallbackCandidate cand : candidates) {
                    Reachability.Origin candRet =
                            applySynchronousCandidate(
                                    cb,
                                    matched,
                                    argIndex,
                                    cand,
                                    input,
                                    recvOrig,
                                    effectiveMutRecv,
                                    state,
                                    port,
                                    participants,
                                    nextOrder++);
                    if (candRet != Reachability.Origin.IMMUTABLE) {
                        cbReturned =
                                cbReturned == Reachability.Origin.IMMUTABLE
                                        ? candRet
                                        : cbReturned.join(candRet);
                    }
                }
            }
            if (cb.invocation().isRetained() && cb.retainedContract() != null) {
                checkRetainedCallbackCandidates(matched, cb.retainedContract(), port);
            }
        }
        return cbReturned;
    }

    private static void applyOmittedDefaultCallback(
            CallTransfer.CallbackCandidate cand, EffectFlowState state) {
        if (cand.unknown()) {
            state.accum.applyEffects(EffectSet.IO_DECLARED);
            state.accum.throwsJavaError = true;
            state.accum.stmtHasSideEffect = true;
            return;
        }
        state.accum.applyEffects(cand.effects());
        if (!cand.effects().isNothrow()) {
            state.accum.throwsJavaError = true;
        }
        if (!cand.effects().isHermetic() || !cand.effects().isDeterministic()) {
            state.accum.stmtHasSideEffect = true;
        }
    }

    private static void forwardSymbolicCallback(
            CallContract.CallbackClause cb,
            CallTransfer.CallArg matched,
            CallTransfer.CallSiteInput input,
            Reachability.Origin recvOrig,
            EffectFlowState state) {
        int ownerIdx = matched.ownerSymbolicCallbackIdx();
        state.symbolic.calledCallbacks.set(ownerIdx);
        CallContract.CallbackArgFlow flow = cb.argFlow();
        if (flow == null) {
            return;
        }
        int arity = flow.arity();
        for (int m = 0; m < arity; m++) {
            long mask = m < flow.paramMasks().length ? flow.paramMasks()[m] : 0L;
            if (mask != 0L) {
                for (CallTransfer.CallArg a : input.args()) {
                    int fi = a.formalIndex();
                    if (fi >= 0 && fi < 64 && (mask & (1L << fi)) != 0L) {
                        state.symbolic.recordCallbackArgFlow(ownerIdx, m, a.effectiveOrigin());
                    }
                }
            }
            if (input.hasReceiver() && m < flow.thisFlow().length && flow.thisFlow()[m]) {
                state.symbolic.recordCallbackArgFlow(ownerIdx, m, recvOrig);
            }
            if (m < flow.extFlow().length && flow.extFlow()[m]) {
                state.symbolic.recordCallbackArgFlow(
                        ownerIdx, m, Reachability.Origin.ofExternal(null, false));
            }
            if (input.hasReceiver() && m < flow.recvElemFlow().length && flow.recvElemFlow()[m]) {
                state.symbolic.recordCallbackArgFlow(ownerIdx, m, recvOrig.flattenElements());
            }
        }
    }

    private static Reachability.Origin applySynchronousCandidate(
            CallContract.CallbackClause cb,
            CallTransfer.CallArg arg,
            int argIndex,
            CallTransfer.CallbackCandidate cand,
            CallTransfer.CallSiteInput input,
            Reachability.Origin recvOrig,
            boolean effectiveMutRecv,
            EffectFlowState state,
            EffectDiagnosticPort port,
            List<CallTransfer.ExclusivityParticipant> participants,
            int orderKey) {
        if (cand.unknown()) {
            state.accum.applyEffects(EffectSet.IO_DECLARED);
            state.accum.throwsJavaError = true;
            state.accum.stmtHasSideEffect = true;
            if (arg.effectiveOrigin().capture != null) {
                applyArgCaptureSlots(arg, argIndex, input, state, port, participants, orderKey);
            }
            return Reachability.Origin.IMMUTABLE;
        }
        state.accum.applyEffects(cand.effects());
        if (cand.throwsJavaError() || (!cand.effects().isNothrow() && cb.explicitForwarding())) {
            state.accum.throwsJavaError = true;
        }
        state.accum.applyFrameOwners(
                state.config, cand.frameReadOwners(), cand.frameWriteOwners(), port);
        if (!cand.effects().isHermetic() || !cand.effects().isDeterministic()) {
            state.accum.stmtHasSideEffect = true;
        }
        if (cand.samInstance()) {
            if (cand.receiverMode() != null && cand.receiverMode().mut()) {
                if (EffectEscapeRules.containsFrozen(arg.type())) {
                    port.report("Cannot call mut method on frozen value", input.callKey());
                }
                EffectEscapeRules.recordTargetMutation(
                        state,
                        arg.effectiveOrigin(),
                        false,
                        "SAM callback " + cand.samMethodName(),
                        input.callKey(),
                        cand.receiverMode().shallow(),
                        port);
                participants.add(
                        new CallTransfer.ExclusivityParticipant(
                                arg.effectiveOrigin(),
                                true,
                                cand.receiverMode().shallow(),
                                arg.siteKey(),
                                arg.label(),
                                argIndex,
                                orderKey));
            }
            if (cand.receiverMode() != null && !cand.receiverMode().borrow()) {
                EffectEscapeRules.markStoredOrigin(
                        state,
                        arg.effectiveOrigin(),
                        "SAM callback " + cand.samMethodName(),
                        input.callKey(),
                        false,
                        port);
            }
        } else if (arg.effectiveOrigin().capture != null) {
            applyArgCaptureSlots(arg, argIndex, input, state, port, participants, orderKey);
        } else if (cand.effects().mutThis()) {
            if (cand.lexicallyEnclosed()) {
                boolean shallow = cand.receiverMode() == null || cand.receiverMode().shallow();
                EffectEscapeRules.recordTargetMutation(
                        state,
                        Reachability.Origin.ofThis(Reachability.THIS_KEY, false),
                        false,
                        "mut callback " + arg.label(),
                        input.callKey(),
                        shallow,
                        port);
            } else {
                state.accum.hermetic = false;
                state.accum.deterministic = false;
                state.accum.stmtHasSideEffect = true;
            }
        }

        Reachability.Origin effectiveCbRet = cand.returnOrigin();
        if (cb.argFlow() != null) {
            Reachability.Origin flowedRet =
                    applyCallbackArgFlow(
                            cb.argFlow(),
                            cand,
                            input,
                            recvOrig,
                            arg,
                            state,
                            port,
                            participants,
                            orderKey);
            if (flowedRet != Reachability.Origin.IMMUTABLE) {
                effectiveCbRet =
                        effectiveCbRet == Reachability.Origin.IMMUTABLE
                                ? flowedRet
                                : effectiveCbRet.join(flowedRet);
            }
        }
        return applyCallbackReturnSink(
                cb.returnSink(),
                effectiveCbRet,
                input,
                recvOrig,
                effectiveMutRecv,
                arg,
                state,
                port);
    }

    private static void applyArgCaptureSlots(
            CallTransfer.CallArg arg,
            int argIndex,
            CallTransfer.CallSiteInput input,
            EffectFlowState state,
            EffectDiagnosticPort port,
            List<CallTransfer.ExclusivityParticipant> participants,
            int orderKey) {
        Reachability.CaptureInfo cap = arg.effectiveOrigin().capture;
        state.accum.applyFrameOwners(
                state.config, cap.frameReadOwners(), cap.frameWriteOwners(), port);
        for (Reachability.CapturedSlot slot : cap.slots()) {
            if (slot.mut()) {
                if (slot.frozen()) {
                    port.report("Cannot call mut method on frozen value", input.callKey());
                } else {
                    EffectEscapeRules.recordTargetMutation(
                            state,
                            slot.origin(),
                            false,
                            "forwarded mut callback " + arg.label(),
                            input.callKey(),
                            slot.shallow(),
                            port);
                }
                participants.add(
                        new CallTransfer.ExclusivityParticipant(
                                slot.origin(),
                                true,
                                slot.shallow(),
                                arg.siteKey(),
                                slot.label() != null ? slot.label() : arg.label(),
                                argIndex,
                                orderKey));
            } else {
                EffectEscapeRules.recordTargetRead(state, slot.origin(), Type.ANY, port);
                participants.add(
                        new CallTransfer.ExclusivityParticipant(
                                slot.origin(),
                                false,
                                false,
                                arg.siteKey(),
                                slot.label() != null ? slot.label() : arg.label(),
                                argIndex,
                                orderKey));
            }
        }
    }

    private static Reachability.Origin applyCallbackArgFlow(
            CallContract.CallbackArgFlow flow,
            CallTransfer.CallbackCandidate cand,
            CallTransfer.CallSiteInput input,
            Reachability.Origin recvOrig,
            CallTransfer.CallArg cbArg,
            EffectFlowState state,
            EffectDiagnosticPort port,
            List<CallTransfer.ExclusivityParticipant> participants,
            int orderKey) {
        Reachability.Origin returnedFromArgs = Reachability.Origin.IMMUTABLE;
        int arity = flow.arity();
        for (int m = 0; m < arity; m++) {
            CallContract.SlotMode cbPm =
                    m < cand.paramModes().length
                            ? cand.paramModes()[m]
                            : CallContract.SlotMode.SHARED_READ;
            boolean returnedM =
                    !cand.returnKnown()
                            || (cand.returnParams() != null && cand.returnParams().get(m));
            long mask = m < flow.paramMasks().length ? flow.paramMasks()[m] : 0L;
            if (mask != 0L) {
                for (int i = 0; i < input.args().size(); i++) {
                    CallTransfer.CallArg src = input.args().get(i);
                    int fi = src.formalIndex();
                    if (fi >= 0 && fi < 64 && (mask & (1L << fi)) != 0L) {
                        applySlotToFlowOrigin(
                                cbPm,
                                src.effectiveOrigin(),
                                src.type(),
                                src.siteKey(),
                                src.label(),
                                "mut parameter " + src.paramName(),
                                "call to " + input.callLabel(),
                                i,
                                state,
                                port,
                                participants,
                                orderKey);
                        if (returnedM && src.effectiveOrigin() != Reachability.Origin.IMMUTABLE) {
                            returnedFromArgs =
                                    returnedFromArgs == Reachability.Origin.IMMUTABLE
                                            ? src.effectiveOrigin().flattenElements()
                                            : returnedFromArgs.join(
                                                    src.effectiveOrigin().flattenElements());
                        }
                    }
                }
            }
            if (input.hasReceiver() && m < flow.thisFlow().length && flow.thisFlow()[m]) {
                applySlotToFlowOrigin(
                        cbPm,
                        recvOrig,
                        input.receiverType(),
                        input.receiverSiteKey() != null ? input.receiverSiteKey() : input.callKey(),
                        input.receiverLabel() != null ? input.receiverLabel() : "this",
                        "mut method " + input.callLabel(),
                        "method call " + input.callLabel(),
                        -1,
                        state,
                        port,
                        participants,
                        orderKey);
                if (returnedM && recvOrig != Reachability.Origin.IMMUTABLE) {
                    returnedFromArgs =
                            returnedFromArgs == Reachability.Origin.IMMUTABLE
                                    ? recvOrig.flattenElements()
                                    : returnedFromArgs.join(recvOrig.flattenElements());
                }
            }
            if (input.hasReceiver() && m < flow.recvElemFlow().length && flow.recvElemFlow()[m]) {
                Reachability.Origin elemOrig = recvOrig.deriveProjection(false);
                if (cbPm.read()) {
                    EffectEscapeRules.recordTargetRead(state, elemOrig, Type.ANY, port);
                }
                if (cbPm.mut()) {
                    if (EffectEscapeRules.containsFrozen(input.receiverType())) {
                        port.report("Cannot pass frozen value to mut parameter", cbArg.siteKey());
                    }
                    EffectEscapeRules.recordTargetMutation(
                            state,
                            elemOrig,
                            false,
                            "callback element parameter",
                            cbArg.siteKey(),
                            cbPm.shallow(),
                            port);
                }
                if (!cbPm.borrow()) {
                    EffectEscapeRules.markStoredOrigin(
                            state, elemOrig, "callback argument", cbArg.siteKey(), false, port);
                }
                if (returnedM && elemOrig != Reachability.Origin.IMMUTABLE) {
                    returnedFromArgs =
                            returnedFromArgs == Reachability.Origin.IMMUTABLE
                                    ? elemOrig.flattenElements()
                                    : returnedFromArgs.join(elemOrig.flattenElements());
                }
            }
            if (m < flow.extFlow().length && flow.extFlow()[m]) {
                if (cbPm.mut()) {
                    state.accum.hermetic = false;
                }
                if (cbPm.read()) {
                    state.accum.deterministic = false;
                }
            }
        }
        return returnedFromArgs;
    }

    private static boolean originContainedIn(
            Reachability.Origin value, Reachability.Origin container) {
        if (value == null || value == Reachability.Origin.IMMUTABLE) {
            return true;
        }
        if (container == null || container == Reachability.Origin.IMMUTABLE) {
            return false;
        }
        Reachability.Origin flatVal = value.flattenElements();
        Reachability.Origin flatDst = container.flattenElements();
        if (flatVal.external && !flatDst.external) {
            return false;
        }
        if (flatVal.aliasesThis && !flatDst.aliasesThis) {
            return false;
        }
        for (int p = flatVal.params.nextSetBit(0); p >= 0; p = flatVal.params.nextSetBit(p + 1)) {
            if (!flatDst.params.get(p)) {
                return false;
            }
        }
        return true;
    }

    private static void applySlotToFlowOrigin(
            CallContract.SlotMode cbPm,
            Reachability.Origin orig,
            Type type,
            Object siteKey,
            String label,
            String mutReason,
            String escapeDest,
            int sourceSlot,
            EffectFlowState state,
            EffectDiagnosticPort port,
            List<CallTransfer.ExclusivityParticipant> participants,
            int orderKey) {
        if (cbPm.read()) {
            EffectEscapeRules.recordTargetRead(state, orig, type, port);
        }
        boolean effMut = cbPm.mut() && type != Type.STRING;
        if (EffectEscapeRules.containsFrozen(type) && !cbPm.allowsFrozen()) {
            if (effMut) {
                port.report(
                        sourceSlot == -1
                                ? "Cannot call mut method on frozen value"
                                : "Cannot pass frozen value to mut parameter",
                        siteKey);
            } else if (cbPm.unique()) {
                port.report("Argument for unique parameter cannot be frozen", siteKey);
            } else if (!cbPm.borrow()) {
                port.report("Cannot pass frozen value to shared parameter", siteKey);
            }
        }
        if (effMut) {
            EffectEscapeRules.recordTargetMutation(
                    state, orig, type == Type.ERROR, mutReason, siteKey, cbPm.shallow(), port);
            participants.add(
                    new CallTransfer.ExclusivityParticipant(
                            orig, true, cbPm.shallow(), siteKey, label, sourceSlot, orderKey));
        }
        if (!cbPm.borrow()) {
            if (orig.owned() && orig.uniqueOwner != null) {
                EffectEscapeRules.demoteUniqueOwner(
                        state, orig.uniqueOwner, Reachability.Origin.IMMUTABLE);
            }
            EffectEscapeRules.markStoredOrigin(state, orig, escapeDest, siteKey, false, port);
        }
    }

    private static Reachability.Origin applyCallbackReturnSink(
            CallContract.CallbackReturnSink sink,
            Reachability.Origin cbRet,
            CallTransfer.CallSiteInput input,
            Reachability.Origin recvOrig,
            boolean effectiveMutRecv,
            CallTransfer.CallArg cbArg,
            EffectFlowState state,
            EffectDiagnosticPort port) {
        if (sink == null
                || sink instanceof CallContract.CallbackReturnSink.Discarded
                || cbRet == null
                || cbRet == Reachability.Origin.IMMUTABLE) {
            return Reachability.Origin.IMMUTABLE;
        }
        return switch (sink) {
            case CallContract.CallbackReturnSink.Discarded ignored -> Reachability.Origin.IMMUTABLE;
            case CallContract.CallbackReturnSink.Returned ignored -> cbRet;
            case CallContract.CallbackReturnSink.StoredIntoReceiver ignored -> {
                if (input.hasReceiver()) {
                    boolean recvLocalFresh =
                            recvOrig.owned()
                                    && !recvOrig.external
                                    && recvOrig.params.isEmpty()
                                    && !recvOrig.aliasesThis;
                    if (recvOrig.owned() && effectiveMutRecv) {
                        EffectEscapeRules.absorbElementIntoLocalContainer(
                                state, recvOrig.uniqueOwner, cbRet);
                    }
                    if (cbRet.owned() && cbRet.uniqueOwner != null) {
                        EffectEscapeRules.demoteUniqueOwner(
                                state,
                                cbRet.uniqueOwner,
                                effectiveMutRecv ? recvOrig : Reachability.Origin.IMMUTABLE);
                    }
                    EffectEscapeRules.taintReachableLocals(state, cbRet, recvOrig);
                    if (!recvLocalFresh && !originContainedIn(cbRet, recvOrig)) {
                        EffectEscapeRules.markStoredOrigin(
                                state, cbRet, "callback return", cbArg.siteKey(), false, port);
                    }
                }
                yield Reachability.Origin.IMMUTABLE;
            }
            case CallContract.CallbackReturnSink.StoredIntoParams sp -> {
                boolean anyNonLocal = false;
                boolean allSelfContained = true;
                for (CallTransfer.CallArg dst : input.args()) {
                    if (dst.formalIndex() >= 0 && sp.paramIndices().get(dst.formalIndex())) {
                        Reachability.Origin dstOrig = dst.effectiveOrigin();
                        boolean dstLocalFresh =
                                dstOrig.owned()
                                        && !dstOrig.external
                                        && dstOrig.params.isEmpty()
                                        && !dstOrig.aliasesThis;
                        if (!dstLocalFresh) {
                            anyNonLocal = true;
                        }
                        if (!originContainedIn(cbRet, dstOrig)) {
                            allSelfContained = false;
                        }
                        if (dstOrig.owned()) {
                            EffectEscapeRules.absorbElementIntoLocalContainer(
                                    state, dstOrig.uniqueOwner, cbRet);
                        }
                        if (cbRet.owned() && cbRet.uniqueOwner != null) {
                            EffectEscapeRules.demoteUniqueOwner(state, cbRet.uniqueOwner, dstOrig);
                        }
                        EffectEscapeRules.taintReachableLocals(state, cbRet, dstOrig);
                    }
                }
                if (anyNonLocal && !allSelfContained) {
                    EffectEscapeRules.markStoredOrigin(
                            state, cbRet, "callback return", cbArg.siteKey(), false, port);
                }
                yield Reachability.Origin.IMMUTABLE;
            }
            case CallContract.CallbackReturnSink.Escaped ignored -> {
                if (cbRet.owned() && cbRet.uniqueOwner != null) {
                    EffectEscapeRules.demoteUniqueOwner(
                            state, cbRet.uniqueOwner, Reachability.Origin.IMMUTABLE);
                }
                EffectEscapeRules.markStoredOrigin(
                        state, cbRet, "callback return", cbArg.siteKey(), false, port);
                yield Reachability.Origin.IMMUTABLE;
            }
        };
    }

    static void checkRetainedCallbackCandidates(
            CallTransfer.CallArg arg, CallContract.RetainedContract rc, EffectDiagnosticPort port) {
        if (!rc.requiredEffects().isHermetic()) {
            return;
        }
        List<CallTransfer.CallbackCandidate> candidates =
                arg.callbackCandidates().isEmpty()
                        ? List.of(CallTransfer.CallbackCandidate.UNKNOWN)
                        : arg.callbackCandidates();
        for (CallTransfer.CallbackCandidate cand : candidates) {
            if (!retainedCandidateSatisfies(cand, rc)) {
                port.report(
                        "Callback kept by "
                                + rc.keeperLabel()
                                + " violates "
                                + (rc.requiredEffects().isDeterministic() ? "pure" : "hermetic")
                                + " guarantee of axiom "
                                + rc.contractOwnerName()
                                + "."
                                + rc.contractMethodName(),
                        arg.siteKey());
                return;
            }
        }
    }

    static boolean retainedCandidateSatisfies(
            CallTransfer.CallbackCandidate cand, CallContract.RetainedContract rc) {
        if (cand.unknown()) {
            return false;
        }
        EffectSet eff = cand.effects();
        EffectSet req = rc.requiredEffects();
        if (eff == null
                || !eff.isHermetic()
                || (req.isDeterministic() && !eff.isDeterministic())
                || (req.isNothrow() && !eff.isNothrow())) {
            return false;
        }
        boolean mutRecv =
                eff.mutThis() || (cand.receiverMode() != null && cand.receiverMode().mut());
        if (mutRecv && (!rc.allowMutReceiver() || req.isDeterministic())) {
            return false;
        }
        for (CallContract.SlotMode pm : cand.paramModes()) {
            if (!pm.allowsFrozen()) {
                return false;
            }
        }
        return true;
    }
}
