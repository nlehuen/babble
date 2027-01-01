package org.babblelang.analysis.effects;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.effects.AliasHeapModel.NodeId;
import org.babblelang.analysis.effects.AliasHeapModel.Ownership;
import org.babblelang.analysis.effects.AliasHeapModel.ReadResult;
import org.babblelang.analysis.effects.AliasHeapModel.RootSummary;
import org.babblelang.analysis.effects.AliasHeapModel.ValueRef;
import org.babblelang.analysis.model.CallContract;
import org.babblelang.analysis.model.CallableSummary;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.types.OpenCollectionCapRules;
import org.babblelang.analysis.types.PureOperatorRules;

/**
 * AST-free, reflection-free unified 8-step call transfer function over {@link AliasHeap} ({@code
 * BIP052-D1}, {@code BIP052-D3}, {@code BIP052-D4}, {@code BIP053-I2} §5.3–§5.4).
 */
final class CallTransfer {
    private CallTransfer() {}

    /** A single evaluated candidate member of a callback argument (from {@code Type.membersOf}). */
    record CallbackCandidate(
            boolean unknown,
            EffectSet effects,
            boolean throwsJavaError,
            CallContract.SlotMode receiverMode,
            CallContract.SlotMode[] paramModes,
            Set<Object> frameReadOwners,
            Set<Object> frameWriteOwners,
            boolean samInstance,
            String samMethodName,
            boolean lexicallyEnclosed,
            ValueRef returnRef,
            boolean returnKnown,
            BitSet returnParams) {

        CallbackCandidate(
                boolean unknown,
                EffectSet effects,
                boolean throwsJavaError,
                CallContract.SlotMode receiverMode,
                CallContract.SlotMode[] paramModes,
                Set<Object> frameReadOwners,
                Set<Object> frameWriteOwners,
                boolean samInstance,
                String samMethodName,
                boolean lexicallyEnclosed,
                ValueRef returnRef) {
            this(
                    unknown,
                    effects,
                    throwsJavaError,
                    receiverMode,
                    paramModes,
                    frameReadOwners,
                    frameWriteOwners,
                    samInstance,
                    samMethodName,
                    lexicallyEnclosed,
                    returnRef,
                    true,
                    CallableSummary.EMPTY_BITS);
        }

        static final CallbackCandidate UNKNOWN =
                new CallbackCandidate(
                        true,
                        EffectSet.IO_DECLARED,
                        true,
                        CallContract.SlotMode.UNKNOWN,
                        new CallContract.SlotMode[0],
                        Set.of(),
                        Set.of(),
                        false,
                        null,
                        false,
                        ValueRef.EXTERNAL,
                        false,
                        CallableSummary.EMPTY_BITS);
    }

    /** Evaluated actual argument bound to a call site. */
    record CallArg(
            int formalIndex,
            String paramName,
            String label,
            Object siteKey,
            Type type,
            ValueRef rawRef,
            ValueRef effectiveRef,
            boolean copiedSpread,
            boolean mutableCopiedSpread,
            boolean directThis,
            Capability capability,
            Capability expectedCap,
            Type expectedType,
            boolean forwardedCallbackParam,
            int ownerSymbolicCallbackIdx,
            List<CallbackCandidate> callbackCandidates) {

        CallArg {
            capability = capability != null ? capability : Capability.CONST_BORROWED;
        }

        CallArg(
                int formalIndex,
                String paramName,
                String label,
                Object siteKey,
                Type type,
                ValueRef rawRef,
                ValueRef effectiveRef,
                boolean copiedSpread,
                boolean mutableCopiedSpread,
                boolean directThis,
                Capability capability,
                Capability expectedCap,
                boolean forwardedCallbackParam,
                int ownerSymbolicCallbackIdx,
                List<CallbackCandidate> callbackCandidates) {
            this(
                    formalIndex,
                    paramName,
                    label,
                    siteKey,
                    type,
                    rawRef,
                    effectiveRef,
                    copiedSpread,
                    mutableCopiedSpread,
                    directThis,
                    capability,
                    expectedCap,
                    null,
                    forwardedCallbackParam,
                    ownerSymbolicCallbackIdx,
                    callbackCandidates);
        }

        CallArg(
                int formalIndex,
                String paramName,
                String label,
                Object siteKey,
                Type type,
                ValueRef rawRef,
                ValueRef effectiveRef,
                boolean copiedSpread,
                boolean mutableCopiedSpread,
                boolean directThis,
                Capability capability,
                boolean forwardedCallbackParam,
                int ownerSymbolicCallbackIdx,
                List<CallbackCandidate> callbackCandidates) {
            this(
                    formalIndex,
                    paramName,
                    label,
                    siteKey,
                    type,
                    rawRef,
                    effectiveRef,
                    copiedSpread,
                    mutableCopiedSpread,
                    directThis,
                    capability,
                    null,
                    null,
                    forwardedCallbackParam,
                    ownerSymbolicCallbackIdx,
                    callbackCandidates);
        }

        static CallArg simple(
                int formalIndex,
                String paramName,
                String label,
                Object siteKey,
                Type type,
                ValueRef ref) {
            return new CallArg(
                    formalIndex,
                    paramName,
                    label,
                    siteKey,
                    type,
                    ref,
                    ref,
                    false,
                    false,
                    false,
                    Capability.MUT_SHARED,
                    null,
                    null,
                    false,
                    -1,
                    List.of());
        }
    }

    /** AST-free bundle of call-site inputs supplied to {@link #apply}. */
    record CallSiteInput(
            Object callKey,
            String callLabel,
            String methodName,
            Type resultType,
            boolean hasReceiver,
            boolean implicitThisReceiver,
            Object receiverSiteKey,
            String receiverLabel,
            Type receiverType,
            Capability receiverCap,
            ValueRef receiverRef,
            ValueRef calleeRef,
            boolean calleeLexicallyEnclosed,
            List<CallArg> args,
            Map<Integer, List<CallbackCandidate>> omittedCallbackDefaults) {

        CallSiteInput {
            receiverCap = receiverCap != null ? receiverCap : Capability.MUT_SHARED;
        }

        CallSiteInput(
                Object callKey,
                String callLabel,
                String methodName,
                Type resultType,
                boolean hasReceiver,
                boolean implicitThisReceiver,
                Object receiverSiteKey,
                String receiverLabel,
                Type receiverType,
                ValueRef receiverRef,
                ValueRef calleeRef,
                boolean calleeLexicallyEnclosed,
                List<CallArg> args,
                Map<Integer, List<CallbackCandidate>> omittedCallbackDefaults) {
            this(
                    callKey,
                    callLabel,
                    methodName,
                    resultType,
                    hasReceiver,
                    implicitThisReceiver,
                    receiverSiteKey,
                    receiverLabel,
                    receiverType,
                    Capability.MUT_SHARED,
                    receiverRef,
                    calleeRef,
                    calleeLexicallyEnclosed,
                    args,
                    omittedCallbackDefaults);
        }

        static CallSiteInput receiverless(
                Object callKey,
                String callLabel,
                Type resultType,
                ValueRef calleeRef,
                List<CallArg> args) {
            return new CallSiteInput(
                    callKey,
                    callLabel,
                    null,
                    resultType,
                    false,
                    false,
                    null,
                    null,
                    null,
                    ValueRef.EMPTY,
                    calleeRef,
                    false,
                    args,
                    Map.of());
        }

        static CallSiteInput methodCall(
                Object callKey,
                String callLabel,
                String methodName,
                Type resultType,
                Object receiverSiteKey,
                String receiverLabel,
                Type receiverType,
                Capability receiverCap,
                ValueRef receiverRef,
                List<CallArg> args) {
            return new CallSiteInput(
                    callKey,
                    callLabel,
                    methodName,
                    resultType,
                    true,
                    false,
                    receiverSiteKey,
                    receiverLabel,
                    receiverType,
                    receiverCap,
                    receiverRef,
                    ValueRef.EMPTY,
                    false,
                    args,
                    Map.of());
        }

        static CallSiteInput methodCall(
                Object callKey,
                String callLabel,
                String methodName,
                Type resultType,
                Object receiverSiteKey,
                String receiverLabel,
                Type receiverType,
                ValueRef receiverRef,
                List<CallArg> args) {
            return methodCall(
                    callKey,
                    callLabel,
                    methodName,
                    resultType,
                    receiverSiteKey,
                    receiverLabel,
                    receiverType,
                    Capability.MUT_SHARED,
                    receiverRef,
                    args);
        }

        int callSiteId(EffectFlowState state) {
            if (callKey instanceof TypedExpr te && te.nodeId() > 0) {
                return te.nodeId();
            }
            return state.flow.syntheticSiteId(callKey);
        }
    }

    record ExclusivityParticipant(
            ValueRef ref,
            boolean exclusive,
            boolean shallow,
            boolean shallowAsOther,
            boolean parallelCapture,
            Object siteKey,
            String label,
            int sourceSlot,
            int orderKey) {

        ExclusivityParticipant(
                ValueRef ref,
                boolean exclusive,
                boolean shallow,
                boolean shallowAsOther,
                Object siteKey,
                String label,
                int sourceSlot,
                int orderKey) {
            this(
                    ref,
                    exclusive,
                    shallow,
                    shallowAsOther,
                    false,
                    siteKey,
                    label,
                    sourceSlot,
                    orderKey);
        }

        ExclusivityParticipant(
                ValueRef ref,
                boolean exclusive,
                boolean shallow,
                Object siteKey,
                String label,
                int sourceSlot,
                int orderKey) {
            this(ref, exclusive, shallow, false, false, siteKey, label, sourceSlot, orderKey);
        }
    }

    /** Executes the 8-step formal call transfer over {@code state} and returns the result ref. */
    static ValueRef apply(
            CallContract contract,
            CallSiteInput input,
            EffectFlowState state,
            EffectDiagnosticPort port) {
        // Snapshot the pre-call heap for Step 6 exclusivity so edges written by Step 4
        // (storing this call's own arguments into receiver/mut params) do not self-conflict.
        AliasHeap preCallHeap = state.flow.heap;
        List<ExclusivityParticipant> participants = new ArrayList<>();
        int nextOrder = 0;

        // Step 1: Callee capture check (for receiverless calls to closures or bound methods).
        if (!input.hasReceiver()) {
            nextOrder = applyCalleeCaptures(contract, input, state, port, participants, nextOrder);
        }

        // Step 2: Base effects, runtime call checks, Java error propagation, and frame owners.
        if (ParallelEffectAnalyzer.isLocalMutCallThreadsafe(contract, input, state, port)) {
            state.accum.applyLocallyOwnedMutEffects(contract.effects());
        } else {
            state.accum.applyEffects(contract.effects());
        }
        if (contract.throwsJavaError()) {
            state.accum.throwsJavaError = true;
        }
        if (contract.hasRuntimeCallCheck() && !contract.explicitNothrow()) {
            state.accum.nothrow = false;
        }
        state.accum.applyFrameOwners(
                state.config, contract.frameReadOwners(), contract.frameWriteOwners(), port);

        // Step 3: Receiver slot transfer.
        ValueRef recvRef = input.receiverRef() != null ? input.receiverRef() : ValueRef.EMPTY;
        boolean effectiveMutRecv = false;
        boolean keepFreshRecv = false;
        if (input.hasReceiver() && contract.receiverMode() != null) {
            CallContract.SlotMode rm = contract.receiverMode();
            boolean useConcreteThisFootprint =
                    contract.thisFootprint() != null
                            && recvRef.nodes().size() == 1
                            && recvRef.nodes().contains(NodeId.This.INSTANCE);
            if (useConcreteThisFootprint && !state.flow.constructingSelf) {
                state.accum.mergeThisFootprint(contract.thisFootprint());
            }
            if (rm.read()) {
                EffectEscapeRules.recordTargetRead(
                        state,
                        recvRef,
                        input.receiverType(),
                        input.receiverCap(),
                        useConcreteThisFootprint,
                        port);
            }
            effectiveMutRecv =
                    rm.mut()
                            && input.receiverType() != Type.STRING
                            && (!input.implicitThisReceiver() || !recvRef.isEmpty());
            boolean recvMutCapError = false;
            if (!input.implicitThisReceiver()
                    && input.receiverType() != Type.ERROR
                    && !port.isDeeplyImmutable(input.receiverType())) {
                Capability srcCap = input.receiverCap();
                Capability dstCap = rm.toCapability();
                boolean isTempRecv = recvRef.sourceBinding() == null;
                Capability.TransferKind tk =
                        isTempRecv
                                ? Capability.transfer(srcCap, dstCap)
                                : Capability.implicitTransfer(srcCap, dstCap);
                if (tk == null) {
                    if (effectiveMutRecv && !srcCap.isMut()) {
                        recvMutCapError = true;
                        if (recvRef.nodes().isEmpty() || !state.config.emitDiagnostics()) {
                            state.accum.hermetic = false;
                        }
                        String msg =
                                input.methodName() != null
                                        ? "Cannot call mut method "
                                                + input.methodName()
                                                + " on "
                                                + srcCap.display()
                                                + " value"
                                        : "Cannot call mut method on "
                                                + srcCap.display()
                                                + " value";
                        port.report(msg, input.callKey());
                    } else if (srcCap == Capability.MUT_UNIQUE
                            && dstCap.isConst()
                            && !dstCap.isBorrowed()) {
                        String lbl =
                                input.receiverLabel() != null ? input.receiverLabel() : "value";
                        port.report(
                                "Cannot implicitly freeze named binding "
                                        + lbl
                                        + "; use freeze("
                                        + lbl
                                        + ")",
                                input.callKey());
                    } else if (!rm.borrow() && srcCap.isBorrowed()) {
                        String msg =
                                contract.isJavaCall() && input.methodName() != null
                                        ? "Cannot call non-borrow method "
                                                + input.methodName()
                                                + " on "
                                                + srcCap.display()
                                                + " value"
                                        : "Cannot call shared method on "
                                                + srcCap.display()
                                                + " value";
                        port.report(msg, input.callKey());
                    } else {
                        String msg =
                                input.methodName() != null
                                        ? "Cannot call "
                                                + dstCap.display()
                                                + " method "
                                                + input.methodName()
                                                + " on "
                                                + srcCap.display()
                                                + " value"
                                        : "Cannot call "
                                                + dstCap.display()
                                                + " method on "
                                                + srcCap.display()
                                                + " value";
                        port.report(msg, input.callKey());
                    }
                } else if (tk == Capability.TransferKind.FREEZE && !recvRef.isEmpty()) {
                    checkDeepFreezeGate(recvRef, input.callKey(), state, port);
                } else if (tk == Capability.TransferKind.DEMOTE
                        && recvRef.sourceBinding() != null) {
                    state.flow.setBindingCap(
                            recvRef.sourceBinding(),
                            srcCap.isConst() ? Capability.CONST_SHARED : Capability.MUT_SHARED);
                }
            }
            if (effectiveMutRecv && !recvMutCapError && !rm.shallow()) {
                Capability backedCap = state.flow.constBackedCursorCap(recvRef);
                if (backedCap != null) {
                    port.report(
                            "Cannot call mut method "
                                    + input.callLabel()
                                    + " on iterator over "
                                    + backedCap.display()
                                    + " value",
                            input.callKey());
                    recvMutCapError = true;
                }
            }
            if (effectiveMutRecv && !recvMutCapError) {
                String reason =
                        (contract.isJavaCall() ? "mut Java method " : "mut method ")
                                + input.callLabel();
                boolean prevTs = state.activeThreadsafeCall;
                state.activeThreadsafeCall = contract.effects().isThreadsafe();
                try {
                    EffectEscapeRules.recordTargetMutation(
                            state,
                            recvRef,
                            input.receiverType() == Type.ERROR,
                            reason,
                            input.callKey(),
                            rm.shallow(),
                            rm.mayWriteRef(),
                            input.receiverType(),
                            useConcreteThisFootprint,
                            port);
                } finally {
                    state.activeThreadsafeCall = prevTs;
                }
            }
            if (!rm.borrow()) {
                // Hermetic non-borrow Java methods (e.g. Map.put, List.set, keySet/iterator)
                // cannot leak the receiver to global state: keep a locally allocated shell
                // LOCAL_FRESH (demoted out of UNIQUE so freeze/move rejects it, while allowing
                // further pure/hermetic mutations on the local container).
                RootSummary recvShellOwners = state.flow.heap.owners(recvRef.nodes(), true);
                keepFreshRecv =
                        contract.keepFreshRecvOnEscape()
                                && contract.effects().isHermetic()
                                && state.flow.heap.isOwnedShell(recvRef)
                                && recvShellOwners.isEmpty();
                boolean confinedHermeticRecv =
                        contract.isJavaCall()
                                && contract.effects().isHermetic()
                                && rm.shallow()
                                && !(contract.returnRecipe()
                                                instanceof CallContract.ReturnRecipe.BorrowView
                                        || contract.returnRecipe()
                                                instanceof CallContract.ReturnRecipe.CursorView)
                                && state.flow.heap.isConfinedToEncapsulatedThis(
                                        recvRef.nodes(), true, port::isEncapsulatedPrivateField);
                if (keepFreshRecv || confinedHermeticRecv) {
                    EffectEscapeRules.demoteKeepLocalFresh(state, recvRef);
                } else if (state.flow.heap.isOwnedShell(recvRef)) {
                    EffectEscapeRules.demoteToShared(state, recvRef);
                }
                String dest =
                        contract.isJavaCall()
                                ? "Java method call"
                                : "method call " + input.callLabel();
                boolean escapeRecvToExternal = !keepFreshRecv && !contract.effects().isHermetic();
                EffectEscapeRules.markStoredRef(
                        state,
                        recvRef,
                        dest,
                        input.callKey(),
                        confinedHermeticRecv,
                        !confinedHermeticRecv,
                        true,
                        escapeRecvToExternal,
                        port);
            }
            ValueRef exclRecv =
                    (input.receiverType() == Type.STRING
                                    || ("copyTo".equals(input.methodName())
                                            && !rm.read()
                                            && !rm.mut()
                                            && !rm.unique()))
                            ? ValueRef.EMPTY
                            : recvRef;
            CallableSummary.ThisFieldFootprint recvFp =
                    useConcreteThisFootprint ? contract.thisFootprint() : null;
            Object recvSite =
                    input.receiverSiteKey() != null ? input.receiverSiteKey() : input.callKey();
            if (recvFp != null
                    && !exclRecv.isEmpty()
                    && !rm.unique()
                    && !recvFp.wholeThisMutated()
                    && !recvFp.wholeThisRead()) {
                boolean mutExcl = effectiveMutRecv && rm.borrow();
                for (String f : recvFp.mutatedFields()) {
                    ReadResult rr =
                            preCallHeap.readField(
                                    ValueRef.THIS, f, port.isEncapsulatedPrivateField(f));
                    preCallHeap = rr.heap();
                    participants.add(
                            new ExclusivityParticipant(
                                    rr.value(),
                                    mutExcl,
                                    rm.shallow(),
                                    recvSite,
                                    "this." + f,
                                    -1,
                                    nextOrder++));
                }
                for (String f : recvFp.readFields()) {
                    if (recvFp.mutatedFields().contains(f)) {
                        continue;
                    }
                    ReadResult rr =
                            preCallHeap.readField(
                                    ValueRef.THIS, f, port.isEncapsulatedPrivateField(f));
                    preCallHeap = rr.heap();
                    participants.add(
                            new ExclusivityParticipant(
                                    rr.value(),
                                    false,
                                    false,
                                    recvSite,
                                    "this." + f,
                                    -1,
                                    nextOrder++));
                }
            } else {
                participants.add(
                        new ExclusivityParticipant(
                                exclRecv,
                                (effectiveMutRecv && rm.borrow()) || rm.unique(),
                                rm.shallow(),
                                recvSite,
                                input.receiverLabel() != null ? input.receiverLabel() : "this",
                                -1,
                                nextOrder++));
            }
        }

        // Step 4: Argument slot transfers.
        RootSummary recvOwners =
                !recvRef.isEmpty()
                        ? state.flow.heap.owners(recvRef.nodes(), true)
                        : RootSummary.EMPTY;
        boolean localFreshRecvOnly =
                contract.localFreshRecvConfined()
                        && effectiveMutRecv
                        && state.flow.heap.isOwnedShell(recvRef)
                        && recvOwners.isEmpty();
        List<CallArg> args = input.args();
        Set<NodeId> nonBorrowArgNodes = new LinkedHashSet<>();
        for (int i = 0; i < args.size(); i++) {
            CallArg arg = args.get(i);
            CallContract.SlotMode pm =
                    arg.formalIndex() >= 0
                            ? contract.paramModeFor(arg.formalIndex())
                            : CallContract.SlotMode.SHARED_READ;
            if (pm.read()) {
                EffectEscapeRules.recordTargetRead(
                        state, arg.rawRef(), arg.type(), arg.capability(), port);
            }
            Capability dstCap =
                    arg.expectedCap() != null
                            ? arg.expectedCap()
                            : (contract.isJavaCall()
                                            && !pm.mut()
                                            && !pm.borrow()
                                            && !pm.unique()
                                            && arg.capability().isMut()
                                    ? Capability.MUT_SHARED
                                    : pm.toCapability());
            boolean effectiveMutP =
                    pm.mut()
                            && arg.type() != Type.STRING
                            && (arg.expectedCap() == null || arg.expectedCap().isMut());
            boolean uniqueP = pm.unique();
            boolean borrowP = pm.borrow();

            boolean reportedCapError = false;
            if (!arg.copiedSpread() && arg.expectedType() != null) {
                OpenCollectionCapRules.MissingMutConversion roArg =
                        OpenCollectionCapRules.checkMutTransfer(
                                arg.type(), dstCap, arg.expectedType());
                if (roArg != null) {
                    reportedCapError = true;
                    port.report(roArg.formatConversionError(), arg.siteKey());
                }
            }
            boolean checkUniqueRef =
                    uniqueP
                            && !Type.isCoreScalar(arg.type())
                            && arg.type() != Type.STRING
                            && arg.type() != Type.NULL;
            if (!reportedCapError
                    && !arg.copiedSpread()
                    && arg.effectiveRef() == arg.rawRef()
                    && arg.type() != Type.ERROR
                    && arg.type() != Type.NOTHING
                    && (!port.isDeeplyImmutable(arg.type()) || checkUniqueRef)) {
                Capability srcCap = arg.capability();
                boolean isTempArg =
                        arg.effectiveRef() == null || arg.effectiveRef().sourceBinding() == null;
                Capability.TransferKind tk =
                        isTempArg
                                ? Capability.transfer(srcCap, dstCap)
                                : Capability.implicitTransfer(srcCap, dstCap);
                if (tk == null) {
                    reportedCapError = true;
                    if (dstCap.isMut() && !srcCap.isMut()) {
                        if (uniqueP
                                && !contract.isJavaCall()
                                && state.flow.constructingSelf
                                && arg.directThis()) {
                            port.report("Cannot move or consume this inside init", arg.siteKey());
                        } else {
                            port.report(
                                    "Cannot pass "
                                            + srcCap.display()
                                            + " value to "
                                            + dstCap.display()
                                            + " parameter",
                                    arg.siteKey());
                        }
                    } else if (srcCap == Capability.MUT_UNIQUE
                            && dstCap.isConst()
                            && !dstCap.isBorrowed()) {
                        port.report(
                                "Cannot implicitly freeze named binding "
                                        + arg.label()
                                        + "; use freeze("
                                        + arg.label()
                                        + ")",
                                arg.siteKey());
                    } else if (!dstCap.isBorrowed() && srcCap.isBorrowed()) {
                        String msg =
                                contract.isJavaCall()
                                        ? "Cannot pass "
                                                + srcCap.display()
                                                + " value to non-borrow Java parameter"
                                        : "Cannot pass "
                                                + srcCap.display()
                                                + " value to "
                                                + dstCap.display()
                                                + " parameter";
                        port.report(msg, arg.siteKey());
                    } else if (dstCap.isUnique() && !srcCap.isUnique()) {
                        String msg =
                                contract.isJavaCall()
                                        ? "Argument for "
                                                + dstCap.display()
                                                + " parameter must be unique, got "
                                                + srcCap.display()
                                        : "Argument for "
                                                + dstCap.display()
                                                + " parameter "
                                                + arg.paramName()
                                                + " must be unique, got "
                                                + srcCap.display();
                        port.report(msg, arg.siteKey());
                    } else {
                        port.report(
                                "Cannot pass "
                                        + srcCap.display()
                                        + " value to "
                                        + dstCap.display()
                                        + " parameter",
                                arg.siteKey());
                    }
                } else if (tk == Capability.TransferKind.FREEZE && !arg.effectiveRef().isEmpty()) {
                    checkDeepFreezeGate(arg.effectiveRef(), arg.siteKey(), state, port);
                    state.flow.heap =
                            state.flow.heap.markFrozen(arg.effectiveRef().nodes(), Set.of());
                } else if (tk == Capability.TransferKind.DEMOTE
                        && arg.effectiveRef().sourceBinding() != null) {
                    state.flow.setBindingCap(
                            arg.effectiveRef().sourceBinding(),
                            srcCap.isConst() ? Capability.CONST_SHARED : Capability.MUT_SHARED);
                }
            }
            if (uniqueP && !arg.effectiveRef().moved()) {
                applyUniqueParamCheck(contract, arg, pm, reportedCapError, state, port);
            }
            boolean argShallow = pm.shallow() || isImmutableElementArray(arg.type(), port);
            if (effectiveMutP && !uniqueP && !reportedCapError && !argShallow) {
                Capability backedCap = state.flow.constBackedCursorCap(arg.effectiveRef());
                if (backedCap != null) {
                    port.report(
                            "Cannot pass iterator over "
                                    + backedCap.display()
                                    + " value to mut parameter",
                            arg.siteKey());
                    reportedCapError = true;
                }
            }
            if (effectiveMutP && !uniqueP && !reportedCapError) {
                String reason =
                        contract.isJavaCall()
                                ? "mut Java parameter"
                                : "mut parameter " + arg.paramName();
                EffectEscapeRules.recordTargetMutation(
                        state,
                        arg.effectiveRef(),
                        arg.type() == Type.ERROR,
                        reason,
                        arg.siteKey(),
                        argShallow,
                        pm.mayWriteRef(),
                        arg.type(),
                        port);
            }
            if (!borrowP) {
                if (!port.isDeeplyImmutable(arg.type())
                        && !(arg.capability() != null
                                && arg.capability().guaranteesDeepImmutability())
                        && !arg.effectiveRef().isEmpty()) {
                    nonBorrowArgNodes.addAll(arg.effectiveRef().nodes());
                }
                applyNonBorrowArgEscape(
                        contract,
                        input,
                        arg,
                        uniqueP,
                        recvRef,
                        effectiveMutRecv,
                        localFreshRecvOnly,
                        state,
                        port);
            }
            boolean opaqueArrayStoreVal =
                    (!contract.isJavaCall()
                                    && "set".equals(input.methodName())
                                    && !pm.read()
                                    && !effectiveMutP
                                    && !uniqueP)
                            || (contract.opaqueSlotStore() && !effectiveMutP && !uniqueP);
            if (!opaqueArrayStoreVal) {
                ValueRef exclArg = arg.type() == Type.STRING ? ValueRef.EMPTY : arg.rawRef();
                boolean immArr = isImmutableElementArray(arg.type(), port);
                boolean shallowOther =
                        immArr
                                || (contract.isJavaCall()
                                        && "put".equals(input.methodName())
                                        && i == 1
                                        && !effectiveMutP
                                        && !uniqueP
                                        && state.flow.heap.captureOf(exclArg) == null);
                participants.add(
                        new ExclusivityParticipant(
                                exclArg,
                                (effectiveMutP && borrowP) || uniqueP,
                                argShallow,
                                shallowOther,
                                arg.siteKey(),
                                arg.label(),
                                i,
                                nextOrder++));
            }
        }

        // Step 5: Unified callback transfer (calling f, SymbolicEffectSummary, Java SAMs).
        ValueRef callbackReturnedRef = ValueRef.EMPTY;
        Set<Integer> handledCallbackFormals = Set.of();
        if (!contract.callbacks().isEmpty()) {
            handledCallbackFormals = new LinkedHashSet<>();
            for (CallContract.CallbackClause cb : contract.callbacks()) {
                handledCallbackFormals.add(cb.paramIndex());
            }
            callbackReturnedRef =
                    CallbackTransfer.applyCallbacks(
                            contract,
                            input,
                            recvRef,
                            effectiveMutRecv,
                            state,
                            port,
                            participants,
                            nextOrder);
        }
        // BIP078-D1: Any non-escaping `borrowed` function argument whose captures were not already
        // registered by CallbackTransfer (e.g., an external/opaque HOF taking `borrowed fn
        // threadsafe` without `calling`) must still contribute its captured slots to Step 6
        // exclusivity so aliased mutable arguments are rejected statically.
        if (contract.effects().isThreadsafe()) {
            for (int i = 0; i < input.args().size(); i++) {
                CallArg arg = input.args().get(i);
                int fi = arg.formalIndex();
                if (handledCallbackFormals.contains(fi)) {
                    continue;
                }
                CallContract.SlotMode pm = contract.paramModeFor(fi);
                if (pm != null
                        && pm.borrow()
                        && Type.withoutNull(arg.type()) instanceof FunctionType) {
                    CaptureInfo cap = state.flow.heap.captureOf(arg.effectiveRef());
                    if (cap != null) {
                        state.accum.applyFrameOwners(
                                state.config, cap.frameReadOwners(), cap.frameWriteOwners(), port);
                        for (CaptureInfo.CapturedSlot slot : cap.slots()) {
                            ValueRef slotRef =
                                    ValueRef.of(
                                            AliasHeap.resolveCapturedSlotNodes(
                                                    slot, state.flow.env));
                            participants.add(
                                    new ExclusivityParticipant(
                                            slotRef,
                                            slot.mut(),
                                            slot.shallow(),
                                            false,
                                            true,
                                            arg.siteKey(),
                                            slot.label() != null ? slot.label() : arg.label(),
                                            i,
                                            nextOrder++));
                        }
                    }
                }
            }
        }

        // Step 6: Unified exclusivity check across receiver, captures, callbacks, and arguments
        // against preCallHeap (before Step 4 writes and havoc add this call's synthetic edges).
        checkExclusivity(preCallHeap, participants, port);

        // §5.3 rule 10: Havoc mut receiver and mut argument graphs after exclusivity check.
        boolean isHermetic = contract.effects().isHermetic();
        if (effectiveMutRecv && !recvRef.isEmpty() && contract.receiverMode() != null) {
            boolean recvImmutableElemContainer =
                    (input.receiverType() instanceof Type.Array arr
                                    && port.isDeeplyImmutable(arr.element()))
                            || (input.receiverType() instanceof Type.Slice sl
                                    && port.isDeeplyImmutable(sl.element()));
            boolean recvMayWriteRef =
                    contract.receiverMode().mayWriteRef()
                            && !recvImmutableElemContainer
                            && !port.hasOnlyImmutableInterfaceSurface(input.receiverType());
            state.flow.heap =
                    state.flow.heap.havocMutGraph(
                            preCallHeap,
                            recvRef,
                            recvImmutableElemContainer ? Set.of() : nonBorrowArgNodes,
                            contract.receiverMode().shallow(),
                            recvMayWriteRef,
                            isHermetic);
        }
        for (CallArg arg : args) {
            CallContract.SlotMode pm =
                    arg.formalIndex() >= 0
                            ? contract.paramModeFor(arg.formalIndex())
                            : CallContract.SlotMode.SHARED_READ;
            if (pm.mut()
                    && arg.type() != Type.STRING
                    && (arg.expectedCap() == null || arg.expectedCap().isMut())
                    && !arg.effectiveRef().isEmpty()) {
                boolean argImmutableElemContainer =
                        (arg.type() instanceof Type.Array arr
                                        && port.isDeeplyImmutable(arr.element()))
                                || (arg.type() instanceof Type.Slice sl
                                        && port.isDeeplyImmutable(sl.element()));
                boolean argMayWriteRef = pm.mayWriteRef() && !argImmutableElemContainer;
                Set<NodeId> storedIntoArg =
                        argImmutableElemContainer ? Set.of() : nonBorrowArgNodes;
                if (!argImmutableElemContainer && !argMayWriteRef && !nonBorrowArgNodes.isEmpty()) {
                    // Exclude self nodes when the callee does not introduce internal aliasing.
                    Set<NodeId> others = new LinkedHashSet<>(nonBorrowArgNodes);
                    others.removeAll(arg.effectiveRef().nodes());
                    storedIntoArg = others;
                }
                state.flow.heap =
                        state.flow.heap.havocMutGraph(
                                preCallHeap,
                                arg.effectiveRef(),
                                storedIntoArg,
                                pm.shallow(),
                                argMayWriteRef,
                                isHermetic);
            }
        }

        // Step 7: Return ref evaluation.
        ValueRef result =
                evaluateReturnRecipe(contract, input, recvRef, callbackReturnedRef, state, port);

        // Step 8: Active try-frame unwind snapshot when the call may throw (§5.3 rule 8).
        if (!contract.effects().isNothrow()
                || (contract.hasRuntimeCallCheck() && !contract.explicitNothrow())) {
            state.flow.recordActiveTryUnwinds();
        }
        return result;
    }

    private static int applyCalleeCaptures(
            CallContract contract,
            CallSiteInput input,
            EffectFlowState state,
            EffectDiagnosticPort port,
            List<ExclusivityParticipant> participants,
            int nextOrder) {
        ValueRef calleeRef = input.calleeRef();
        CaptureInfo cap = state.flow.heap.captureOf(calleeRef);
        if (cap != null) {
            state.accum.applyFrameOwners(
                    state.config, cap.frameReadOwners(), cap.frameWriteOwners(), port);
            for (CaptureInfo.CapturedSlot slot : cap.slots()) {
                // §5.3 rule 9: resolve captured `var` against current FlowEnv at call time.
                ValueRef slotRef =
                        ValueRef.of(AliasHeap.resolveCapturedSlotNodes(slot, state.flow.env));
                if (slot.mut()) {
                    if (!slot.capability().isMut()) {
                        port.report(
                                "Cannot call mut method on "
                                        + slot.capability().display()
                                        + " value",
                                input.callKey());
                    } else if (!slot.shallow()) {
                        Capability backedCap = state.flow.constBackedCursorCap(slotRef);
                        if (backedCap != null) {
                            port.report(
                                    "Cannot call mut method on iterator over "
                                            + backedCap.display()
                                            + " value",
                                    input.callKey());
                        }
                    }
                    EffectEscapeRules.recordTargetMutation(
                            state,
                            slotRef,
                            false,
                            "bound mut method " + input.callLabel(),
                            input.callKey(),
                            slot.shallow(),
                            true,
                            port);
                    participants.add(
                            new ExclusivityParticipant(
                                    slotRef,
                                    true,
                                    slot.shallow(),
                                    input.callKey(),
                                    slot.label() != null ? slot.label() : input.callLabel(),
                                    -2,
                                    nextOrder++));
                } else {
                    EffectEscapeRules.recordTargetRead(state, slotRef, Type.ANY, port);
                    participants.add(
                            new ExclusivityParticipant(
                                    slotRef,
                                    false,
                                    false,
                                    input.callKey(),
                                    slot.label() != null ? slot.label() : input.callLabel(),
                                    -2,
                                    nextOrder++));
                }
            }
            applyAssignedVars(cap.assignedVars(), input, state);
            return nextOrder;
        }
        if (contract.effects().mutThis()) {
            boolean shallow = contract.receiverMode() == null || contract.receiverMode().shallow();
            boolean writesRef =
                    contract.receiverMode() == null || contract.receiverMode().mayWriteRef();
            if (input.calleeLexicallyEnclosed()) {
                EffectEscapeRules.recordTargetMutation(
                        state,
                        ValueRef.THIS,
                        false,
                        "mut closure " + input.callLabel(),
                        input.callKey(),
                        shallow,
                        writesRef,
                        port);
            } else if (calleeRef != null && state.flow.heap.exposes(calleeRef).hasThis()) {
                EffectEscapeRules.recordTargetMutation(
                        state,
                        calleeRef,
                        false,
                        "bound mut method " + input.callLabel(),
                        input.callKey(),
                        shallow,
                        writesRef,
                        port);
            } else {
                state.accum.hermetic = false;
                state.accum.stmtHasSideEffect = true;
            }
        }
        return nextOrder;
    }

    /**
     * Joins each closure's {@link CaptureInfo.AssignedVarEffect} into the enclosing frame's {@code
     * flow.env} (§5.3 rules 2 & 9).
     */
    static void applyAssignedVars(
            Map<Object, CaptureInfo.AssignedVarEffect> assignedVars,
            CallSiteInput input,
            EffectFlowState state) {
        if (assignedVars == null || assignedVars.isEmpty()) {
            return;
        }
        int siteId = input.callSiteId(state);
        for (CaptureInfo.AssignedVarEffect eff : assignedVars.values()) {
            Object varKey = eff.varBinding();
            if (!state.flow.env.containsKey(varKey)) {
                continue;
            }
            ValueRef joined = ValueRef.EMPTY;
            for (int p = eff.closureParamIndices().nextSetBit(0);
                    p >= 0;
                    p = eff.closureParamIndices().nextSetBit(p + 1)) {
                for (CallArg arg : input.args()) {
                    if (arg.formalIndex() == p && !arg.effectiveRef().isEmpty()) {
                        joined = ValueRef.join(joined, arg.effectiveRef().withoutSourceBinding());
                    }
                }
            }
            for (Object outer : eff.outerBindings()) {
                ValueRef outerRef = state.flow.env.get(outer);
                if (outerRef != null && !outerRef.isEmpty()) {
                    joined = ValueRef.join(joined, outerRef.withoutSourceBinding());
                } else {
                    state.flow.heap = state.flow.heap.ensureOuterBinding(outer);
                    joined = ValueRef.join(joined, ValueRef.of(new NodeId.OuterBinding(outer)));
                }
            }
            if (eff.assignsThis()) {
                joined = ValueRef.join(joined, ValueRef.THIS);
            }
            if (eff.assignsExternal()) {
                joined = ValueRef.join(joined, ValueRef.EXTERNAL);
            }
            if (eff.assignsFresh()) {
                // Fresh allocation inside a closure that may run multiple times is summarized (§5.3
                // rule 2).
                state.flow.heap =
                        state.flow.heap.ensureSummarizedAlloc(siteId, Ownership.LOCAL_FRESH);
                joined = ValueRef.join(joined, ValueRef.of(new NodeId.AllocSite(siteId, false)));
            }
            if (!joined.isEmpty()) {
                ValueRef cur = state.flow.env.get(varKey);
                state.flow.env.put(
                        varKey,
                        cur == null || cur.isEmpty()
                                ? joined.withoutSourceBinding()
                                : ValueRef.join(cur, joined).withoutSourceBinding());
            }
        }
    }

    private static void checkDeepFreezeGate(
            ValueRef ref, Object siteKey, EffectFlowState state, EffectDiagnosticPort port) {
        BorrowLiveness.BorrowConflict conflict =
                BorrowLiveness.checkNotBorrowed(
                        state.flow.heap,
                        ref,
                        ref.sourceBinding(),
                        port.liveBindingsAt(siteKey),
                        state.flow.env,
                        state.flow.bindingCaps,
                        state.flow.inFlightOperands);
        if (conflict != null) {
            String who =
                    conflict.inFlightOperand()
                            ? "an in-flight expression operand"
                            : port.bindingDisplayName(conflict.conflictingBinding());
            port.report("Cannot freeze: value is borrowed by " + who, siteKey);
            return;
        }
        Set<NodeId> pinned = port.pinnedNodesAt(siteKey);
        if (!state.flow.heap.isDeeplyUnique(ref, pinned)) {
            String reason = state.flow.heap.deepUniquenessFailureReason(ref, pinned);
            port.report(
                    "Cannot freeze"
                            + (reason != null ? ": " + reason : ": value is not deeply unique"),
                    siteKey);
        }
    }

    private static void applyUniqueParamCheck(
            CallContract contract,
            CallArg arg,
            CallContract.SlotMode pm,
            boolean alreadyReported,
            EffectFlowState state,
            EffectDiagnosticPort port) {
        if (!contract.isJavaCall() && state.flow.constructingSelf && arg.directThis()) {
            port.report("Cannot move or consume this inside init", arg.siteKey());
            return;
        }
        if (alreadyReported) {
            return;
        }
        ValueRef effRef = arg.effectiveRef();
        Object owner = effRef.sourceBinding();
        if (owner != null && state.flow.env.get(owner) == ValueRef.MOVED) {
            port.report("Use of moved variable " + arg.label(), arg.siteKey());
            return;
        }
        if (!effRef.isEmpty() && !port.isDeeplyImmutable(arg.type()) && arg.type() != Type.ERROR) {
            BorrowLiveness.BorrowConflict conflict =
                    BorrowLiveness.checkNotBorrowed(
                            state.flow.heap,
                            effRef,
                            owner,
                            port.liveBindingsAt(arg.siteKey()),
                            state.flow.env,
                            state.flow.bindingCaps,
                            state.flow.inFlightOperands);
            if (conflict != null) {
                String who =
                        conflict.inFlightOperand()
                                ? "an in-flight expression operand"
                                : port.bindingDisplayName(conflict.conflictingBinding());
                port.report("Cannot move: value is borrowed by " + who, arg.siteKey());
                return;
            }
        }
        Set<NodeId> pinned = port.pinnedNodesAt(arg.siteKey());
        boolean deeplyUnique =
                owner != AliasHeapModel.ATTACHED_PROJECTION
                        && state.flow.heap.isDeeplyUnique(effRef, pinned);
        boolean checkUniqueRef =
                !Type.isCoreScalar(arg.type())
                        && arg.type() != Type.STRING
                        && arg.type() != Type.NULL;
        if (!deeplyUnique
                && !effRef.isEmpty()
                && (!port.isDeeplyImmutable(arg.type()) || checkUniqueRef)
                && arg.type() != Type.ERROR) {
            String reason = state.flow.heap.deepUniquenessFailureReason(effRef, pinned);
            String msg =
                    contract.isJavaCall()
                            ? "Argument for unique parameter must be unique"
                            : "Argument for unique parameter "
                                    + arg.paramName()
                                    + " must be unique";
            if (reason != null) {
                msg += ": " + reason;
            }
            port.report(msg, arg.siteKey());
        } else if (pm.consumesUnique()
                && deeplyUnique
                && owner != null
                && owner != AliasHeapModel.ATTACHED_PROJECTION) {
            port.checkCaseConsume(owner, "consume", arg.siteKey());
            Integer pIdx = state.config.paramIndex().get(owner);
            if (pIdx != null && state.accum.borrowParams[pIdx]) {
                port.report("Cannot move borrowed parameter " + arg.label(), arg.siteKey());
            } else {
                state.flow.env.put(owner, ValueRef.MOVED);
            }
        }
    }

    private static void applyNonBorrowArgEscape(
            CallContract contract,
            CallSiteInput input,
            CallArg arg,
            boolean uniqueP,
            ValueRef recvRef,
            boolean effectiveMutRecv,
            boolean localFreshRecvOnly,
            EffectFlowState state,
            EffectDiagnosticPort port) {
        ValueRef effRef = arg.effectiveRef();
        if (arg.capability() != null
                && arg.capability().guaranteesDeepImmutability()
                && !(state.flow.constructingSelf && arg.directThis())) {
            return;
        }
        RootSummary recvShellOwners =
                !recvRef.isEmpty()
                        ? state.flow.heap.owners(recvRef.nodes(), true)
                        : RootSummary.EMPTY;
        boolean storedIntoLocalShell =
                effectiveMutRecv
                        && contract.effects().isHermetic()
                        && state.flow.heap.isOwnedShell(recvRef)
                        && recvShellOwners.isEmpty();
        boolean soleLastUseUnique =
                contract.returnRecipe() instanceof CallContract.ReturnRecipe.Fresh f
                        && !f.aliasesElements()
                        && isSoleLastUseUniqueArg(input, arg, state, port);
        if (!uniqueP
                && !soleLastUseUnique
                && (effRef.sourceBinding() != null || arg.capability() == Capability.MUT_SHARED)
                && state.flow.heap.isOwnedShell(effRef)) {
            if (storedIntoLocalShell) {
                EffectEscapeRules.demoteKeepLocalFresh(state, effRef);
            } else {
                EffectEscapeRules.demoteToShared(state, effRef);
            }
        }
        if (arg.mutableCopiedSpread() && state.flow.heap.isOwnedShell(arg.rawRef())) {
            EffectEscapeRules.demoteToShared(state, arg.rawRef());
        }
        boolean classifiedIntoRecv = false;
        if (effectiveMutRecv) {
            classifiedIntoRecv =
                    EffectEscapeRules.recordCallbackReturnStoreSink(state, recvRef, effRef);
        }
        if (!localFreshRecvOnly) {
            RootSummary recvOwners =
                    !recvRef.isEmpty()
                            ? state.flow.heap.owners(recvRef.nodes(), true)
                            : RootSummary.EMPTY;
            boolean recvIsSelfThisOnly =
                    effectiveMutRecv
                            && recvOwners.hasThis()
                            && recvOwners.params().isEmpty()
                            && !recvOwners.hasExternalOrOuter();
            if (!contract.isJavaCall()
                    && state.flow.constructingSelf
                    && recvIsSelfThisOnly
                    && "set".equals(input.methodName())) {
                state.accum.ctorStoredParams.or(state.flow.heap.exposes(effRef).params());
                return;
            }
            boolean storingIntoSelfThis =
                    !contract.isJavaCall()
                            && "set".equals(input.methodName())
                            && recvIsSelfThisOnly;
            boolean storedOnlyIntoFreshReturn =
                    contract.effects().isHermetic()
                            && (contract.returnRecipe() instanceof CallContract.ReturnRecipe.Fresh
                                    || (!input.hasReceiver() && contract.localFreshRecvConfined()));
            boolean escapeToExternal =
                    !storedOnlyIntoFreshReturn
                            && (!contract.effects().isHermetic()
                                    || (effectiveMutRecv && recvOwners.hasExternalOrOuter()));
            String dest =
                    contract.isJavaCall() ? "Java call argument" : "call to " + input.callLabel();
            EffectEscapeRules.markStoredRef(
                    state,
                    effRef,
                    dest,
                    arg.siteKey(),
                    storingIntoSelfThis,
                    !classifiedIntoRecv,
                    escapeToExternal,
                    port);
        }
    }

    private static void checkExclusivity(
            AliasHeap heap, List<ExclusivityParticipant> participants, EffectDiagnosticPort port) {
        int n = participants.size();
        if (n < 2) {
            return;
        }
        for (int i = 0; i < n; i++) {
            ExclusivityParticipant a = participants.get(i);
            if (!a.exclusive()) {
                continue;
            }
            for (int j = 0; j < n; j++) {
                ExclusivityParticipant b = participants.get(j);
                if (a.sourceSlot() == b.sourceSlot()) {
                    continue;
                }
                boolean aliases =
                        (a.parallelCapture() || b.parallelCapture())
                                ? heap.mayAlias(a.ref(), b.ref())
                                : heap.staticallyAliases(
                                        a.ref(), a.shallow(), b.ref(), b.shallowAsOther());
                if (aliases) {
                    Object site = a.orderKey() >= b.orderKey() ? a.siteKey() : b.siteKey();
                    port.report(
                            "Exclusivity error: mut target "
                                    + a.label()
                                    + " aliases argument "
                                    + b.label(),
                            site);
                    return;
                }
            }
        }
    }

    private static ValueRef evaluateReturnRecipe(
            CallContract contract,
            CallSiteInput input,
            ValueRef recvRef,
            ValueRef cbReturned,
            EffectFlowState state,
            EffectDiagnosticPort port) {
        if (port.isDeeplyImmutable(input.resultType())) {
            return ValueRef.EMPTY;
        }
        int siteId = input.callSiteId(state);
        if (contract.effects().uniqueResult()
                && !(contract.returnRecipe() instanceof CallContract.ReturnRecipe.Fresh)) {
            return state.flow.allocate(siteId, Ownership.UNIQUE, null);
        }
        boolean resultDiscarded =
                input.callKey() != null && input.callKey() == state.flow.discardedExprKey;
        CallContract.ReturnRecipe recipe = contract.returnRecipe();
        ValueRef out =
                switch (recipe) {
                    case CallContract.ReturnRecipe.Immutable ignored -> ValueRef.EMPTY;
                    case CallContract.ReturnRecipe.Fresh f ->
                            evaluateFresh(contract, input, siteId, recvRef, f, state, port);
                    case CallContract.ReturnRecipe.CursorView ignored ->
                            evaluateCursorView(siteId, recvRef, input.receiverCap(), state);
                    case CallContract.ReturnRecipe.BorrowView ignored ->
                            resultDiscarded || recvRef.isEmpty()
                                    ? ValueRef.EMPTY
                                    : recvRef.withoutSourceBinding();
                    case CallContract.ReturnRecipe.Projection p ->
                            evaluateProjection(
                                    input, siteId, recvRef, p, resultDiscarded, state, port);
                    case CallContract.ReturnRecipe.SummaryFlow sf ->
                            evaluateSummaryFlow(
                                    contract, input, siteId, recvRef, sf, resultDiscarded, state);
                    case CallContract.ReturnRecipe.External ext ->
                            evaluateExternal(input, siteId, recvRef, ext, resultDiscarded, state);
                };
        if (cbReturned != null && !cbReturned.isEmpty()) {
            if (!resultDiscarded
                    && cbReturned.sourceBinding() != null
                    && state.flow.heap.isOwnedShell(cbReturned)) {
                EffectEscapeRules.demoteToShared(state, cbReturned);
            }
            boolean outIsFreshOnly =
                    !out.isEmpty()
                            && state.flow.heap.isDeeplyUnique(out, Set.of())
                            && state.flow.heap.exposes(out).isEmpty();
            if (out.isEmpty() || outIsFreshOnly) {
                out = cbReturned.withoutSourceBinding();
            } else {
                out = ValueRef.join(out, cbReturned).withoutSourceBinding();
            }
            if (state.flow.heap.isOwnedShell(out)) {
                EffectEscapeRules.demoteKeepLocalFresh(state, out);
            }
        }
        Capability propagatedCursorCap = null;
        if (recipe instanceof CallContract.ReturnRecipe.SummaryFlow sf) {
            if (sf.constBackedCursorCap() != null) {
                propagatedCursorCap = sf.constBackedCursorCap();
            } else if (!sf.known()
                    && !contract.isJavaCall()
                    && mayBeJavaIterator(input.resultType())) {
                propagatedCursorCap = Capability.CONST_BORROWED;
            }
        } else if (recipe instanceof CallContract.ReturnRecipe.External
                && !contract.isJavaCall()
                && mayBeJavaIterator(input.resultType())) {
            propagatedCursorCap = Capability.CONST_BORROWED;
        }
        if (propagatedCursorCap != null) {
            state.flow.constBackedCursors.merge(siteId, propagatedCursorCap, Capability::join);
            ValueRef freshIter = state.flow.allocate(siteId, Ownership.LOCAL_FRESH, null);
            if (!out.isEmpty()) {
                state.flow.heap =
                        state.flow.heap.writeElement(freshIter, null, out, false, Set.of());
            }
            return freshIter;
        }
        return out;
    }

    private static boolean mayBeJavaIterator(Type type) {
        if (type == null || type == Type.ERROR || type == Type.NOTHING) {
            return false;
        }
        for (Type m : Type.membersOf(Type.withoutNull(type))) {
            if (m instanceof JavaInstanceType ji
                    && java.util.Iterator.class.isAssignableFrom(ji.type())) {
                return true;
            }
            if (m instanceof InstanceType inst
                    && descriptorImplementsJavaIterator(inst.descriptor())) {
                return true;
            }
        }
        return false;
    }

    private static boolean descriptorImplementsJavaIterator(TypeDescriptor td) {
        if (td == null) {
            return false;
        }
        for (Object p : td.parents) {
            if (p instanceof Class<?> c && java.util.Iterator.class.isAssignableFrom(c)) {
                return true;
            }
            if (p instanceof TypeDescriptor ptd && descriptorImplementsJavaIterator(ptd)) {
                return true;
            }
        }
        return false;
    }

    private static ValueRef evaluateFresh(
            CallContract contract,
            CallSiteInput input,
            int siteId,
            ValueRef recvRef,
            CallContract.ReturnRecipe.Fresh f,
            EffectFlowState state,
            EffectDiagnosticPort port) {
        ValueRef fresh = state.flow.allocate(siteId, Ownership.UNIQUE, null);
        Set<NodeId> pinned = port.pinnedNodesAt(input.callKey());
        if (f.absorbRecv() && input.hasReceiver() && !recvRef.isEmpty()) {
            state.flow.heap = state.flow.heap.writeElement(fresh, null, recvRef, false, pinned);
        }
        List<CallArg> args = input.args();
        boolean positionalIndexed =
                !f.aliasesElements()
                        && !f.absorbRecv()
                        && ("array".equals(input.callLabel()) || "list".equals(input.callLabel()))
                        && allPositionalElementArgs(args);
        for (int i = 0; i < args.size(); i++) {
            CallArg arg = args.get(i);
            int idx = arg.formalIndex() >= 0 ? arg.formalIndex() : i;
            if (!f.absorbedArgs().get(i) && !f.absorbedArgs().get(idx)) {
                continue;
            }
            CallContract.SlotMode pm =
                    arg.formalIndex() >= 0
                            ? contract.paramModeFor(arg.formalIndex())
                            : CallContract.SlotMode.SHARED_READ;
            boolean borrowed = pm.borrow();
            boolean unattachedUnique =
                    EffectEscapeRules.isUnattachedUniqueOrImmutable(
                                    state, arg.effectiveRef(), arg.type(), arg.siteKey(), port)
                            || (!f.aliasesElements()
                                    && isSoleLastUseUniqueArg(input, arg, state, port));
            if (!port.isDeeplyImmutable(arg.type())
                    && !(arg.capability() != null && arg.capability().guaranteesDeepImmutability())
                    && !arg.effectiveRef().isEmpty()
                    && (f.aliasesElements()
                            || !(f.skipBorrowedImmutableElemContainers()
                                    && borrowed
                                    && holdsOnlyImmutable(arg.type(), port)))) {
                Object indexKey = positionalIndexed ? "[lit:i:" + i + "]" : null;
                state.flow.heap =
                        state.flow.heap.writeElement(
                                fresh,
                                indexKey,
                                arg.effectiveRef(),
                                !f.aliasesElements() && unattachedUnique,
                                pinned);
            }
        }
        return fresh;
    }

    private static boolean allPositionalElementArgs(List<CallArg> args) {
        for (CallArg a : args) {
            if (a.copiedSpread()) {
                return false;
            }
            String pn = a.paramName();
            if ("from".equals(pn) || "capacity".equals(pn) || "comparator".equals(pn)) {
                return false;
            }
        }
        return !args.isEmpty();
    }

    private static boolean isSoleLastUseUniqueArg(
            CallSiteInput input, CallArg arg, EffectFlowState state, EffectDiagnosticPort port) {
        ValueRef effRef = arg.effectiveRef();
        if (effRef == null || effRef.isEmpty() || effRef.moved()) {
            return false;
        }
        Object binding = effRef.sourceBinding();
        if (binding == null || binding == AliasHeapModel.ATTACHED_PROJECTION) {
            return false;
        }
        int occurrences = 0;
        for (CallArg other : input.args()) {
            ValueRef r = other.effectiveRef();
            if (r != null && binding.equals(r.sourceBinding())) {
                occurrences++;
                if (occurrences > 1) {
                    return false;
                }
            }
        }
        return port.isDeadAfterExpr(input.callKey(), binding)
                && state.flow.heap.isDeeplyUnique(effRef, port.pinnedNodesAt(input.callKey()));
    }

    private static boolean isImmutableElementArray(Type type, EffectDiagnosticPort port) {
        if (type == null) {
            return false;
        }
        Type u = Type.withoutNull(type);
        if (u instanceof Type.Array a) {
            return Type.isPrimitiveScalar(a.element()) || port.isDeeplyImmutable(a.element());
        }
        return u instanceof Type.Slice s
                && (Type.isPrimitiveScalar(s.element()) || port.isDeeplyImmutable(s.element()));
    }

    private static boolean holdsOnlyImmutable(Type type, EffectDiagnosticPort port) {
        List<Type> elements =
                switch (Type.withoutNull(type)) {
                    case Type.Array a -> List.of(a.element());
                    case Type.Slice s -> List.of(s.element());
                    case JavaInstanceType ji -> ji.typeArguments();
                    case Type.CoreCollection cc -> cc.typeArguments();
                    default -> null;
                };
        return elements != null
                && !elements.isEmpty()
                && elements.stream()
                        .allMatch(e -> Type.isPrimitiveScalar(e) || port.isDeeplyImmutable(e));
    }

    private static ValueRef evaluateCursorView(
            int siteId, ValueRef recvRef, Capability recvCap, EffectFlowState state) {
        if (recvCap != null && !recvCap.isMut()) {
            state.flow.constBackedCursors.merge(siteId, recvCap, Capability::join);
        }
        if (!recvRef.isEmpty() && state.flow.heap.isOwnedShell(recvRef)) {
            EffectEscapeRules.demoteKeepLocalFresh(state, recvRef);
        }
        ValueRef freshIter = state.flow.allocate(siteId, Ownership.LOCAL_FRESH, null);
        if (!recvRef.isEmpty()) {
            boolean allEncapThisField = true;
            for (NodeId id : recvRef.nodes()) {
                if (!(id instanceof NodeId.FieldProj fp && fp.parent() instanceof NodeId.This)) {
                    allEncapThisField = false;
                    break;
                }
            }
            if (allEncapThisField) {
                ReadResult elems = state.flow.heap.readElement(recvRef, null, Set.of());
                state.flow.heap = elems.heap();
                ValueRef viewTarget =
                        elems.value().isEmpty()
                                ? ValueRef.THIS
                                : ValueRef.join(ValueRef.THIS, elems.value());
                state.flow.heap =
                        state.flow.heap.writeElement(freshIter, null, viewTarget, false, Set.of());
            } else {
                state.flow.heap =
                        state.flow.heap.writeElement(freshIter, null, recvRef, false, Set.of());
            }
        }
        return freshIter;
    }

    /**
     * Whether a call on a core collection hands out one of its {@code const shared} elements
     * ({@code BIP100-D1}): {@code m.get(k)}, or the previous value returned by {@code m.put(k, v)}.
     *
     * <p>Such a value is deeply immutable for good, so it is a plain shared value and not a part of
     * the container that aliases it: storing {@code const shared} values records no edge from the
     * container, and reading one back must not cost the container its deep uniqueness either. The
     * result has to be the element type itself. A {@code Map.Entry}, an iterator, or a view writes
     * through to the container and stays tied to it.
     */
    private static boolean readsFrozenElement(
            Type receiverType, Type resultType, EffectDiagnosticPort port) {
        if (!(Type.withoutNull(receiverType) instanceof JavaInstanceType ji)
                || !ji.type().getName().startsWith("java.util.")
                || PureOperatorRules.collectionCopyKind(ji) == null) {
            return false;
        }
        boolean isElement = false;
        for (int i = 0; i < ji.typeArguments().size(); i++) {
            Type element = ji.typeArguments().get(i);
            if (ji.typeArgCapability(i) != Capability.CONST_SHARED
                    && !port.isDeeplyImmutable(element)) {
                return false;
            }
            isElement |= Type.withoutNull(element).equals(Type.withoutNull(resultType));
        }
        return isElement;
    }

    private static ValueRef evaluateProjection(
            CallSiteInput input,
            int siteId,
            ValueRef recvRef,
            CallContract.ReturnRecipe.Projection p,
            boolean resultDiscarded,
            EffectFlowState state,
            EffectDiagnosticPort port) {
        if (resultDiscarded) {
            return ValueRef.EMPTY;
        }
        ValueRef out = ValueRef.EMPTY;
        Set<NodeId> pinned = port.pinnedNodesAt(input.callKey());
        if (p.fromRecv() && input.hasReceiver() && !recvRef.isEmpty()) {
            if (readsFrozenElement(input.receiverType(), input.resultType(), port)) {
                out = state.flow.allocate(siteId, Ownership.SHARED, null);
            } else {
                ReadResult rr =
                        state.flow.heap.readElement(recvRef, p.literalIndexSegment(), pinned);
                state.flow.heap = rr.heap();
                out = rr.value();
            }
        }
        boolean joinedArg = false;
        List<CallArg> args = input.args();
        for (int i = 0; i < args.size(); i++) {
            if (!p.fromArgs().get(i)) {
                continue;
            }
            CallArg arg = args.get(i);
            if (!arg.effectiveRef().isEmpty() && !port.isDeeplyImmutable(arg.type())) {
                if (arg.effectiveRef().sourceBinding() != null
                        && state.flow.heap.isOwnedShell(arg.effectiveRef())) {
                    EffectEscapeRules.demoteToShared(state, arg.effectiveRef());
                }
                ValueRef contrib;
                if (p.preserveUniqueWhenNoArgs()) {
                    contrib = arg.effectiveRef().withoutSourceBinding();
                } else {
                    ReadResult rr = state.flow.heap.readElement(arg.effectiveRef(), null, pinned);
                    state.flow.heap = rr.heap();
                    contrib = rr.value();
                }
                out = out.isEmpty() ? contrib : ValueRef.join(out, contrib);
                joinedArg = true;
            }
        }
        if (out.isEmpty()) {
            return p.preserveUniqueWhenNoArgs()
                    ? ValueRef.EMPTY
                    : state.flow.allocate(siteId, Ownership.UNIQUE, null);
        }
        if (p.preserveUniqueWhenNoArgs()) {
            if (joinedArg && state.flow.heap.isOwnedShell(out)) {
                EffectEscapeRules.demoteKeepLocalFresh(state, out);
            }
            return out.withoutSourceBinding();
        }
        if (state.flow.heap.isOwnedShell(out)) {
            EffectEscapeRules.demoteKeepLocalFresh(state, out);
        }
        return out.withoutSourceBinding();
    }

    private static ValueRef evaluateSummaryFlow(
            CallContract contract,
            CallSiteInput input,
            int siteId,
            ValueRef recvRef,
            CallContract.ReturnRecipe.SummaryFlow sf,
            boolean resultDiscarded,
            EffectFlowState state) {
        boolean deterministicCallee =
                contract.effects().isHermetic() && contract.effects().isDeterministic();
        boolean includeExternal = sf.known() ? sf.returnExternal() : !deterministicCallee;
        ValueRef out = includeExternal ? ValueRef.EXTERNAL : ValueRef.EMPTY;
        if (includeExternal && !sf.returnedFrameLocals().isEmpty()) {
            for (Object decl : sf.returnedFrameLocals()) {
                ValueRef captured = state.flow.env.get(decl);
                if (captured != null && !captured.isEmpty()) {
                    // The caller's variable keeps its value, which the result now aliases.
                    if (!resultDiscarded && state.flow.heap.isOwnedShell(captured)) {
                        EffectEscapeRules.demoteToShared(state, captured);
                    }
                    out = ValueRef.join(out, captured.withoutSourceBinding());
                } else {
                    state.flow.heap = state.flow.heap.ensureOuterBinding(decl);
                    out = ValueRef.join(out, ValueRef.of(new NodeId.OuterBinding(decl)));
                }
            }
        }
        boolean borrowRecv = contract.receiverMode() != null && contract.receiverMode().borrow();
        boolean includeRecv =
                input.hasReceiver() && (!sf.known() || sf.returnThis() || !borrowRecv);
        if (includeRecv && !recvRef.isEmpty()) {
            if (!resultDiscarded
                    && recvRef.sourceBinding() != null
                    && state.flow.heap.isOwnedShell(recvRef)) {
                EffectEscapeRules.demoteToShared(state, recvRef);
            }
            out = out.isEmpty() ? recvRef.withoutSourceBinding() : ValueRef.join(out, recvRef);
        }
        for (CallArg arg : input.args()) {
            int pIdx = arg.formalIndex();
            boolean borrowP = pIdx >= 0 && contract.paramModeFor(pIdx).borrow();
            boolean returnedP =
                    !sf.known() || (pIdx >= 0 && sf.returnParams().get(pIdx)) || !borrowP;
            if (returnedP && !arg.effectiveRef().isEmpty()) {
                if (!resultDiscarded
                        && arg.effectiveRef().sourceBinding() != null
                        && state.flow.heap.isOwnedShell(arg.effectiveRef())) {
                    EffectEscapeRules.demoteToShared(state, arg.effectiveRef());
                }
                if (!resultDiscarded
                        && arg.mutableCopiedSpread()
                        && state.flow.heap.isOwnedShell(arg.rawRef())) {
                    EffectEscapeRules.demoteToShared(state, arg.rawRef());
                }
                out =
                        out.isEmpty()
                                ? arg.effectiveRef().withoutSourceBinding()
                                : ValueRef.join(out, arg.effectiveRef());
            }
        }
        if (out.isEmpty()) {
            if (sf.known() || contract.effects().uniqueResult()) {
                return state.flow.allocate(siteId, Ownership.UNIQUE, null);
            }
            if (deterministicCallee) {
                return state.flow.allocate(siteId, Ownership.LOCAL_FRESH, null);
            }
            return ValueRef.EXTERNAL;
        }
        if (sf.purePreserveFresh() && state.flow.heap.isLocalFreshShell(out)) {
            return out.withoutSourceBinding();
        }
        if (!resultDiscarded && state.flow.heap.isOwnedShell(out)) {
            EffectEscapeRules.demoteKeepLocalFresh(state, out);
        }
        return out.withoutSourceBinding();
    }

    private static ValueRef evaluateExternal(
            CallSiteInput input,
            int siteId,
            ValueRef recvRef,
            CallContract.ReturnRecipe.External ext,
            boolean resultDiscarded,
            EffectFlowState state) {
        ValueRef out = ValueRef.EXTERNAL;
        ValueRef elemPayload = ValueRef.EMPTY;
        if (ext.joinRecv() && input.hasReceiver() && !recvRef.isEmpty()) {
            if (!resultDiscarded
                    && recvRef.sourceBinding() != null
                    && state.flow.heap.isOwnedShell(recvRef)) {
                EffectEscapeRules.demoteToShared(state, recvRef);
            }
            ReadResult rr = state.flow.heap.readElement(recvRef, null, Set.of());
            state.flow.heap = rr.heap();
            ValueRef part = ValueRef.join(recvRef, rr.value()).withoutSourceBinding();
            out = ValueRef.join(out, part).withoutSourceBinding();
            elemPayload = ValueRef.join(elemPayload, part).withoutSourceBinding();
        }
        List<CallArg> args = input.args();
        for (int i = 0; i < args.size(); i++) {
            if (!ext.joinArgs().get(i)) {
                continue;
            }
            CallArg arg = args.get(i);
            if (!arg.effectiveRef().isEmpty()) {
                if (!resultDiscarded
                        && arg.effectiveRef().sourceBinding() != null
                        && state.flow.heap.isOwnedShell(arg.effectiveRef())) {
                    EffectEscapeRules.demoteToShared(state, arg.effectiveRef());
                }
                ReadResult rr = state.flow.heap.readElement(arg.effectiveRef(), null, Set.of());
                state.flow.heap = rr.heap();
                ValueRef part =
                        ValueRef.join(arg.effectiveRef(), rr.value()).withoutSourceBinding();
                out = ValueRef.join(out, part).withoutSourceBinding();
                elemPayload = ValueRef.join(elemPayload, part).withoutSourceBinding();
            }
        }
        if (!elemPayload.isEmpty()) {
            ValueRef shell = state.flow.allocate(siteId, Ownership.SHARED, null);
            state.flow.heap =
                    state.flow.heap.writeElement(shell, null, elemPayload, false, Set.of());
            out = ValueRef.join(out, shell).withoutSourceBinding();
        }
        return out;
    }
}
