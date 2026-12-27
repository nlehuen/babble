package org.babblelang.analysis.effects;

import java.util.List;
import java.util.Set;
import org.babblelang.analysis.effects.AliasHeapModel.ReadResult;
import org.babblelang.analysis.effects.AliasHeapModel.RootSummary;
import org.babblelang.analysis.effects.AliasHeapModel.ValueRef;
import org.babblelang.analysis.model.CallContract;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.Type;

/**
 * AST-free, reflection-free unified callback transfer engine executed during Step 5 of {@link
 * CallTransfer#apply} ({@code BIP052-D3}, {@code BIP052-D13}, {@code BIP052-D14}, {@code
 * BIP053-I2}).
 */
final class CallbackTransfer {
    private CallbackTransfer() {}

    static ValueRef applyCallbacks(
            CallContract contract,
            CallTransfer.CallSiteInput input,
            ValueRef recvRef,
            boolean effectiveMutRecv,
            EffectFlowState state,
            EffectDiagnosticPort port,
            List<CallTransfer.ExclusivityParticipant> participants,
            int nextOrder) {
        ValueRef cbReturned = ValueRef.EMPTY;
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
                forwardSymbolicCallback(cb, matched, input, recvRef, state);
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
                    ValueRef candRet =
                            applySynchronousCandidate(
                                    contract,
                                    cb,
                                    matched,
                                    argIndex,
                                    cand,
                                    input,
                                    recvRef,
                                    effectiveMutRecv,
                                    state,
                                    port,
                                    participants,
                                    nextOrder++);
                    if (!candRet.isEmpty()) {
                        cbReturned =
                                cbReturned.isEmpty() ? candRet : ValueRef.join(cbReturned, candRet);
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
            ValueRef recvRef,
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
                        state.symbolic.recordCallbackArgFlow(
                                ownerIdx, m, state.flow.heap, a.effectiveRef());
                    }
                }
            }
            if (input.hasReceiver() && m < flow.thisFlow().length && flow.thisFlow()[m]) {
                state.symbolic.recordCallbackArgFlow(ownerIdx, m, state.flow.heap, recvRef);
            }
            if (m < flow.extFlow().length && flow.extFlow()[m]) {
                state.symbolic.recordCallbackArgFlow(
                        ownerIdx, m, state.flow.heap, ValueRef.EXTERNAL);
            }
            if (input.hasReceiver() && m < flow.recvElemFlow().length && flow.recvElemFlow()[m]) {
                state.symbolic.recordCallbackArgFlow(ownerIdx, m, state.flow.heap, recvRef);
            }
        }
    }

    private static ValueRef applySynchronousCandidate(
            CallContract contract,
            CallContract.CallbackClause cb,
            CallTransfer.CallArg arg,
            int argIndex,
            CallTransfer.CallbackCandidate cand,
            CallTransfer.CallSiteInput input,
            ValueRef recvRef,
            boolean effectiveMutRecv,
            EffectFlowState state,
            EffectDiagnosticPort port,
            List<CallTransfer.ExclusivityParticipant> participants,
            int orderKey) {
        CaptureInfo argCapture = state.flow.heap.captureOf(arg.effectiveRef());
        if (cand.unknown()) {
            state.accum.applyEffects(EffectSet.IO_DECLARED);
            state.accum.throwsJavaError = true;
            state.accum.stmtHasSideEffect = true;
            if (argCapture != null) {
                applyArgCaptureSlots(
                        contract.effects().isThreadsafe(),
                        argCapture,
                        arg,
                        argIndex,
                        input,
                        state,
                        port,
                        participants,
                        orderKey);
            }
            return ValueRef.EMPTY;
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
                if (!arg.capability().isMut() && !port.isDeeplyImmutable(arg.type())) {
                    port.report(
                            "Cannot call mut method on " + arg.capability().display() + " value",
                            input.callKey());
                }
                EffectEscapeRules.recordTargetMutation(
                        state,
                        arg.effectiveRef(),
                        false,
                        "SAM callback " + cand.samMethodName(),
                        input.callKey(),
                        cand.receiverMode().shallow(),
                        cand.receiverMode().mayWriteRef(),
                        port);
                participants.add(
                        new CallTransfer.ExclusivityParticipant(
                                arg.effectiveRef(),
                                true,
                                cand.receiverMode().shallow(),
                                arg.siteKey(),
                                arg.label(),
                                argIndex,
                                orderKey));
            }
            if (cand.receiverMode() != null && !cand.receiverMode().borrow()) {
                EffectEscapeRules.markStoredRef(
                        state,
                        arg.effectiveRef(),
                        "SAM callback " + cand.samMethodName(),
                        input.callKey(),
                        false,
                        port);
            }
        } else if (argCapture != null) {
            applyArgCaptureSlots(
                    contract.effects().isThreadsafe(),
                    argCapture,
                    arg,
                    argIndex,
                    input,
                    state,
                    port,
                    participants,
                    orderKey);
        } else if (cand.effects().mutThis()) {
            if (cand.lexicallyEnclosed()) {
                boolean shallow = cand.receiverMode() == null || cand.receiverMode().shallow();
                boolean writesRef =
                        cand.receiverMode() == null || cand.receiverMode().mayWriteRef();
                EffectEscapeRules.recordTargetMutation(
                        state,
                        ValueRef.THIS,
                        false,
                        "mut callback " + arg.label(),
                        input.callKey(),
                        shallow,
                        writesRef,
                        port);
            } else {
                state.accum.hermetic = false;
                state.accum.deterministic = false;
                state.accum.stmtHasSideEffect = true;
            }
        }

        ValueRef effectiveCbRet = cand.returnRef() != null ? cand.returnRef() : ValueRef.EMPTY;
        if (cb.argFlow() != null) {
            ValueRef flowedRet =
                    applyCallbackArgFlow(
                            cb.argFlow(),
                            cand,
                            input,
                            recvRef,
                            arg,
                            state,
                            port,
                            participants,
                            orderKey);
            if (!flowedRet.isEmpty()) {
                effectiveCbRet =
                        effectiveCbRet.isEmpty()
                                ? flowedRet
                                : ValueRef.join(effectiveCbRet, flowedRet);
            }
        }
        return applyCallbackReturnSink(
                cb.returnSink(),
                effectiveCbRet,
                input,
                recvRef,
                effectiveMutRecv,
                arg,
                state,
                port);
    }

    private static void applyArgCaptureSlots(
            boolean isThreadsafeCall,
            CaptureInfo cap,
            CallTransfer.CallArg arg,
            int argIndex,
            CallTransfer.CallSiteInput input,
            EffectFlowState state,
            EffectDiagnosticPort port,
            List<CallTransfer.ExclusivityParticipant> participants,
            int orderKey) {
        state.accum.applyFrameOwners(
                state.config, cap.frameReadOwners(), cap.frameWriteOwners(), port);
        for (CaptureInfo.CapturedSlot slot : cap.slots()) {
            ValueRef slotRef =
                    ValueRef.of(AliasHeap.resolveCapturedSlotNodes(slot, state.flow.env));
            if (slot.mut()) {
                var cursorCap = slot.shallow() ? null : state.flow.constBackedCursorCap(slotRef);
                if (!slot.capability().isMut()) {
                    port.report(
                            "Cannot call mut method on " + slot.capability().display() + " value",
                            input.callKey());
                } else if (cursorCap != null && !cursorCap.isMut()) {
                    port.report(
                            "Cannot call mut method on " + cursorCap.display() + " value",
                            input.callKey());
                } else {
                    EffectEscapeRules.recordTargetMutation(
                            state,
                            slotRef,
                            false,
                            "forwarded mut callback " + arg.label(),
                            input.callKey(),
                            slot.shallow(),
                            true,
                            port);
                }
                participants.add(
                        new CallTransfer.ExclusivityParticipant(
                                slotRef,
                                true,
                                slot.shallow(),
                                arg.siteKey(),
                                slot.label() != null ? slot.label() : arg.label(),
                                argIndex,
                                orderKey));
            } else {
                EffectEscapeRules.recordTargetRead(state, slotRef, Type.ANY, port);
                boolean parallelCap =
                        isThreadsafeCall
                                && Type.withoutNull(arg.type()) instanceof FunctionType tf
                                && tf.effects().isThreadsafe();
                participants.add(
                        new CallTransfer.ExclusivityParticipant(
                                slotRef,
                                false,
                                false,
                                false,
                                parallelCap,
                                arg.siteKey(),
                                slot.label() != null ? slot.label() : arg.label(),
                                argIndex,
                                orderKey));
            }
        }
        CallTransfer.applyAssignedVars(cap.assignedVars(), input, state);
    }

    private static ValueRef applyCallbackArgFlow(
            CallContract.CallbackArgFlow flow,
            CallTransfer.CallbackCandidate cand,
            CallTransfer.CallSiteInput input,
            ValueRef recvRef,
            CallTransfer.CallArg cbArg,
            EffectFlowState state,
            EffectDiagnosticPort port,
            List<CallTransfer.ExclusivityParticipant> participants,
            int orderKey) {
        ValueRef returnedFromArgs = ValueRef.EMPTY;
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
                        applySlotToFlowRef(
                                cbPm,
                                src.effectiveRef(),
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
                        if (returnedM && !src.effectiveRef().isEmpty()) {
                            returnedFromArgs =
                                    returnedFromArgs.isEmpty()
                                            ? src.effectiveRef().withoutSourceBinding()
                                            : ValueRef.join(returnedFromArgs, src.effectiveRef());
                        }
                    }
                }
            }
            if (input.hasReceiver() && m < flow.thisFlow().length && flow.thisFlow()[m]) {
                applySlotToFlowRef(
                        cbPm,
                        recvRef,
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
                if (returnedM && !recvRef.isEmpty()) {
                    returnedFromArgs =
                            returnedFromArgs.isEmpty()
                                    ? recvRef.withoutSourceBinding()
                                    : ValueRef.join(returnedFromArgs, recvRef);
                }
            }
            if (input.hasReceiver() && m < flow.recvElemFlow().length && flow.recvElemFlow()[m]) {
                ReadResult rr = state.flow.heap.readElement(recvRef, null, Set.of());
                state.flow.heap = rr.heap();
                ValueRef elemRef = rr.value();
                if (cbPm.read()) {
                    EffectEscapeRules.recordTargetRead(state, elemRef, Type.ANY, port);
                }
                if (cbPm.mut()) {
                    if (!input.receiverCap().isMut()) {
                        port.report(
                                "Cannot pass "
                                        + input.receiverCap().display()
                                        + " value to mut parameter",
                                cbArg.siteKey());
                    }
                    EffectEscapeRules.recordTargetMutation(
                            state,
                            elemRef,
                            false,
                            "callback element parameter",
                            cbArg.siteKey(),
                            cbPm.shallow(),
                            cbPm.mayWriteRef(),
                            port);
                }
                if (!cbPm.borrow()) {
                    EffectEscapeRules.markStoredRef(
                            state, elemRef, "callback argument", cbArg.siteKey(), false, port);
                }
                if (returnedM && !elemRef.isEmpty()) {
                    returnedFromArgs =
                            returnedFromArgs.isEmpty()
                                    ? elemRef.withoutSourceBinding()
                                    : ValueRef.join(returnedFromArgs, elemRef);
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

    private static boolean refContainedIn(AliasHeap heap, ValueRef value, ValueRef container) {
        if (value == null || value.isEmpty()) {
            return true;
        }
        if (container == null || container.isEmpty()) {
            return false;
        }
        RootSummary valExp = heap.exposes(value);
        RootSummary dstExp = heap.exposes(container);
        if (valExp.hasExternalOrOuter() && !dstExp.hasExternalOrOuter()) {
            return false;
        }
        if (valExp.hasThis() && !dstExp.hasThis()) {
            return false;
        }
        for (int p = valExp.params().nextSetBit(0); p >= 0; p = valExp.params().nextSetBit(p + 1)) {
            if (!dstExp.params().get(p)) {
                return false;
            }
        }
        return true;
    }

    private static void applySlotToFlowRef(
            CallContract.SlotMode cbPm,
            ValueRef srcRef,
            Type srcType,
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
            EffectEscapeRules.recordTargetRead(state, srcRef, srcType, port);
        }
        boolean effectiveMut = cbPm.mut() && srcType != Type.STRING;
        if (effectiveMut) {
            EffectEscapeRules.recordTargetMutation(
                    state,
                    srcRef,
                    srcType == Type.ERROR,
                    mutReason,
                    siteKey,
                    cbPm.shallow(),
                    cbPm.mayWriteRef(),
                    port);
        }
        if (!cbPm.borrow()) {
            if (srcRef.sourceBinding() != null && state.flow.heap.isOwnedShell(srcRef)) {
                EffectEscapeRules.demoteToShared(state, srcRef);
            }
            EffectEscapeRules.markStoredRef(state, srcRef, escapeDest, siteKey, false, port);
        }
        if (effectiveMut || cbPm.unique()) {
            ValueRef excl = srcType == Type.STRING ? ValueRef.EMPTY : srcRef;
            participants.add(
                    new CallTransfer.ExclusivityParticipant(
                            excl, true, cbPm.shallow(), siteKey, label, sourceSlot, orderKey));
        }
    }

    private static ValueRef applyCallbackReturnSink(
            CallContract.CallbackReturnSink sink,
            ValueRef cbRet,
            CallTransfer.CallSiteInput input,
            ValueRef recvRef,
            boolean effectiveMutRecv,
            CallTransfer.CallArg cbArg,
            EffectFlowState state,
            EffectDiagnosticPort port) {
        if (cbRet == null
                || cbRet.isEmpty()
                || sink == null
                || sink instanceof CallContract.CallbackReturnSink.Discarded) {
            return ValueRef.EMPTY;
        }
        return switch (sink) {
            case CallContract.CallbackReturnSink.Discarded ignored -> ValueRef.EMPTY;
            case CallContract.CallbackReturnSink.Returned ignored -> cbRet;
            case CallContract.CallbackReturnSink.StoredIntoReceiver ignored -> {
                boolean alreadyContained = refContainedIn(state.flow.heap, cbRet, recvRef);
                if (effectiveMutRecv && !recvRef.isEmpty()) {
                    state.flow.heap =
                            state.flow.heap.writeElement(recvRef, null, cbRet, false, Set.of());
                }
                RootSummary recvOwners =
                        !recvRef.isEmpty()
                                ? state.flow.heap.owners(recvRef.nodes(), true)
                                : RootSummary.EMPTY;
                boolean localFreshRecvOnly =
                        effectiveMutRecv
                                && state.flow.heap.isOwnedShell(recvRef)
                                && recvOwners.isEmpty();
                if (!localFreshRecvOnly && !alreadyContained) {
                    EffectEscapeRules.markStoredRef(
                            state, cbRet, "callback return", cbArg.siteKey(), false, port);
                }
                yield ValueRef.EMPTY;
            }
            case CallContract.CallbackReturnSink.StoredIntoParams sp -> {
                boolean anyNonLocal = false;
                for (CallTransfer.CallArg a : input.args()) {
                    int fi = a.formalIndex();
                    if (fi >= 0 && sp.paramIndices().get(fi)) {
                        ValueRef dst = a.effectiveRef();
                        boolean alreadyContained = refContainedIn(state.flow.heap, cbRet, dst);
                        if (!dst.isEmpty()) {
                            state.flow.heap =
                                    state.flow.heap.writeElement(dst, null, cbRet, false, Set.of());
                        }
                        RootSummary dstOwners =
                                !dst.isEmpty()
                                        ? state.flow.heap.owners(dst.nodes(), true)
                                        : RootSummary.EMPTY;
                        boolean dstLocalFresh =
                                state.flow.heap.isOwnedShell(dst) && dstOwners.isEmpty();
                        if (!dstLocalFresh && !alreadyContained) {
                            anyNonLocal = true;
                        }
                    }
                }
                if (anyNonLocal) {
                    EffectEscapeRules.markStoredRef(
                            state, cbRet, "callback return", cbArg.siteKey(), false, port);
                }
                yield ValueRef.EMPTY;
            }
            case CallContract.CallbackReturnSink.Escaped ignored -> {
                EffectEscapeRules.markStoredRef(
                        state, cbRet, "callback return", cbArg.siteKey(), false, port);
                yield ValueRef.EMPTY;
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
