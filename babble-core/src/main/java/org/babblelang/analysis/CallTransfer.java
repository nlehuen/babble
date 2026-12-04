package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.Type;

/**
 * AST-free, reflection-free unified 8-step call transfer function ({@code BIP052-D1}, {@code
 * BIP052-D3}, {@code BIP052-D4}, {@code BIP052-I2}).
 *
 * <p>Every call in Babble — Babble functions/methods/overloads/split-overloads, {@code recurse},
 * {@code init}/{@code this(...)}, core collections/arrays/ranges, builtins, and Java
 * methods/constructors/SAMs — lowers to a {@link CallContract} + {@link CallSiteInput} and executes
 * {@link #apply}.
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
            Reachability.Origin returnOrigin,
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
                Reachability.Origin returnOrigin) {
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
                    returnOrigin,
                    true,
                    EffectChecker.EMPTY_SUMMARY_BITS);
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
                        Reachability.Origin.ofExternal(null, false),
                        false,
                        EffectChecker.EMPTY_SUMMARY_BITS);
    }

    /** Evaluated actual argument bound to a call site. */
    record CallArg(
            int formalIndex,
            String paramName,
            String label,
            Object siteKey,
            Type type,
            Reachability.Origin rawOrigin,
            Reachability.Origin effectiveOrigin,
            boolean copiedSpread,
            boolean mutableCopiedSpread,
            boolean directThis,
            boolean paramPreservesFrozen,
            boolean forwardedCallbackParam,
            int ownerSymbolicCallbackIdx,
            List<CallbackCandidate> callbackCandidates) {

        static CallArg simple(
                int formalIndex,
                String paramName,
                String label,
                Object siteKey,
                Type type,
                Reachability.Origin origin) {
            return new CallArg(
                    formalIndex,
                    paramName,
                    label,
                    siteKey,
                    type,
                    origin,
                    origin,
                    false,
                    false,
                    false,
                    false,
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
            Reachability.Origin receiverOrigin,
            Reachability.Origin calleeOrigin,
            boolean calleeLexicallyEnclosed,
            List<CallArg> args,
            Map<Integer, List<CallbackCandidate>> omittedCallbackDefaults) {

        static CallSiteInput receiverless(
                Object callKey,
                String callLabel,
                Type resultType,
                Reachability.Origin calleeOrigin,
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
                    Reachability.Origin.IMMUTABLE,
                    calleeOrigin,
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
                Reachability.Origin receiverOrigin,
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
                    receiverOrigin,
                    Reachability.Origin.IMMUTABLE,
                    false,
                    args,
                    Map.of());
        }
    }

    record ExclusivityParticipant(
            Reachability.Origin origin,
            boolean exclusive,
            boolean shallow,
            Object siteKey,
            String label,
            int sourceSlot,
            int orderKey) {}

    /**
     * Executes the 8-step formal call transfer over {@code state} and returns the result origin.
     */
    static Reachability.Origin apply(
            CallContract contract,
            CallSiteInput input,
            EffectFlowState state,
            EffectDiagnosticPort port) {
        List<ExclusivityParticipant> participants = new ArrayList<>();
        int nextOrder = 0;

        // Step 1: Callee capture check (for receiverless calls to closures or bound methods).
        if (!input.hasReceiver()) {
            nextOrder = applyCalleeCaptures(contract, input, state, port, participants, nextOrder);
        }

        // Step 2: Base effects, runtime call checks, Java error propagation, and frame owners.
        state.accum.applyEffects(contract.effects());
        if (contract.throwsJavaError()) {
            state.accum.throwsJavaError = true;
        }
        if (contract.hasRuntimeCallCheck() && !contract.explicitNothrow()) {
            state.accum.nothrow = false;
        }
        state.accum.applyFrameOwners(
                state.config, contract.frameReadOwners(), contract.frameWriteOwners(), port);

        // Step 3: Receiver slot transfer.
        Reachability.Origin recvOrig =
                input.receiverOrigin() != null
                        ? input.receiverOrigin()
                        : Reachability.Origin.IMMUTABLE;
        boolean effectiveMutRecv = false;
        if (input.hasReceiver() && contract.receiverMode() != null) {
            CallContract.SlotMode rm = contract.receiverMode();
            if (rm.read()) {
                EffectEscapeRules.recordTargetRead(state, recvOrig, input.receiverType(), port);
            }
            effectiveMutRecv =
                    rm.mut()
                            && input.receiverType() != Type.STRING
                            && (!input.implicitThisReceiver() || !recvOrig.isEmpty());
            if (!input.implicitThisReceiver()
                    && EffectEscapeRules.containsFrozen(input.receiverType())
                    && !rm.allowsFrozen()) {
                if (effectiveMutRecv) {
                    String msg =
                            input.methodName() != null
                                    ? "Cannot call mut method "
                                            + input.methodName()
                                            + " on frozen value"
                                    : "Cannot call mut method on frozen value";
                    port.report(msg, input.callKey());
                } else if (!rm.borrow()) {
                    String msg =
                            contract.isJavaCall() && input.methodName() != null
                                    ? "Cannot call non-borrow method "
                                            + input.methodName()
                                            + " on frozen value"
                                    : "Cannot call shared method on frozen value";
                    port.report(msg, input.callKey());
                }
            }
            if (effectiveMutRecv) {
                String reason =
                        (contract.isJavaCall() ? "mut Java method " : "mut method ")
                                + input.callLabel();
                EffectEscapeRules.recordTargetMutation(
                        state,
                        recvOrig,
                        input.receiverType() == Type.ERROR,
                        reason,
                        input.callKey(),
                        rm.shallow(),
                        port);
            }
            if (!rm.borrow()) {
                if (recvOrig.owned() && recvOrig.uniqueOwner != null) {
                    if (contract.keepFreshRecvOnEscape()) {
                        EffectEscapeRules.dropUniqueKeepFresh(state, recvOrig.uniqueOwner);
                    } else {
                        EffectEscapeRules.demoteUniqueOwner(
                                state, recvOrig.uniqueOwner, Reachability.Origin.IMMUTABLE);
                    }
                }
                String dest =
                        contract.isJavaCall()
                                ? "Java method call"
                                : "method call " + input.callLabel();
                EffectEscapeRules.markStoredOrigin(
                        state, recvOrig, dest, input.callKey(), false, port);
            }
            Reachability.Origin exclRecv =
                    input.receiverType() == Type.STRING ? Reachability.Origin.IMMUTABLE : recvOrig;
            participants.add(
                    new ExclusivityParticipant(
                            exclRecv,
                            effectiveMutRecv || rm.unique(),
                            rm.shallow(),
                            input.receiverSiteKey() != null
                                    ? input.receiverSiteKey()
                                    : input.callKey(),
                            input.receiverLabel() != null ? input.receiverLabel() : "this",
                            -1,
                            nextOrder++));
        }

        // Step 4: Argument slot transfers.
        boolean localFreshRecvOnly =
                contract.localFreshRecvConfined()
                        && effectiveMutRecv
                        && recvOrig.owned()
                        && !recvOrig.external
                        && recvOrig.params.isEmpty()
                        && !recvOrig.aliasesThis;
        List<CallArg> args = input.args();
        for (int i = 0; i < args.size(); i++) {
            CallArg arg = args.get(i);
            CallContract.SlotMode pm =
                    arg.formalIndex() >= 0
                            ? contract.paramModeFor(arg.formalIndex())
                            : CallContract.SlotMode.SHARED_READ;
            if (pm.read()) {
                EffectEscapeRules.recordTargetRead(state, arg.rawOrigin(), arg.type(), port);
            }
            boolean effectiveMutP = pm.mut() && arg.type() != Type.STRING;
            boolean uniqueP = pm.unique();
            boolean borrowP = pm.borrow();
            boolean frozenArg =
                    !arg.copiedSpread()
                            && EffectEscapeRules.containsFrozen(arg.type())
                            && arg.effectiveOrigin() == arg.rawOrigin();
            if (frozenArg && !pm.allowsFrozen()) {
                if (effectiveMutP) {
                    port.report("Cannot pass frozen value to mut parameter", arg.siteKey());
                } else if (uniqueP) {
                    if (!contract.isJavaCall() && state.flow.constructingSelf && arg.directThis()) {
                        port.report("Cannot move or consume this inside init", arg.siteKey());
                    } else {
                        String msg =
                                contract.isJavaCall()
                                        ? "Argument for unique parameter cannot be frozen"
                                        : "Argument for unique parameter "
                                                + arg.paramName()
                                                + " cannot be frozen";
                        port.report(msg, arg.siteKey());
                    }
                } else if (!borrowP && (contract.isJavaCall() || !arg.paramPreservesFrozen())) {
                    String msg =
                            contract.isJavaCall()
                                    ? "Cannot pass frozen value to non-borrow Java parameter"
                                    : "Cannot pass frozen value to shared parameter";
                    port.report(msg, arg.siteKey());
                }
            }
            if (uniqueP && !arg.effectiveOrigin().moved) {
                applyUniqueParamCheck(contract, arg, pm, frozenArg, state, port);
            }
            if (effectiveMutP) {
                String reason =
                        contract.isJavaCall()
                                ? "mut Java parameter"
                                : "mut parameter " + arg.paramName();
                EffectEscapeRules.recordTargetMutation(
                        state,
                        arg.effectiveOrigin(),
                        arg.type() == Type.ERROR,
                        reason,
                        arg.siteKey(),
                        pm.shallow(),
                        port);
            }
            if (!borrowP) {
                applyNonBorrowArgEscape(
                        contract,
                        input,
                        arg,
                        uniqueP,
                        recvOrig,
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
                Reachability.Origin exclArg =
                        arg.type() == Type.STRING ? Reachability.Origin.IMMUTABLE : arg.rawOrigin();
                participants.add(
                        new ExclusivityParticipant(
                                exclArg,
                                effectiveMutP || uniqueP,
                                pm.shallow(),
                                arg.siteKey(),
                                arg.label(),
                                i,
                                nextOrder++));
            }
        }

        // Step 5: Unified callback transfer (calling f, SymbolicEffectSummary, Java SAMs).
        Reachability.Origin callbackReturnedOrigin = Reachability.Origin.IMMUTABLE;
        if (!contract.callbacks().isEmpty()) {
            callbackReturnedOrigin =
                    CallbackTransfer.applyCallbacks(
                            contract,
                            input,
                            recvOrig,
                            effectiveMutRecv,
                            state,
                            port,
                            participants,
                            nextOrder);
        }

        // Step 6: Unified exclusivity check across receiver, captures, callbacks, and arguments.
        checkExclusivity(participants, port);

        // Step 7: Return origin evaluation.
        Reachability.Origin result =
                evaluateReturnRecipe(
                        contract, input, recvOrig, callbackReturnedOrigin, state, port);

        // Step 8: Active try-frame unwind snapshot when the call may throw.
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
        Reachability.Origin calleeOrig = input.calleeOrigin();
        if (calleeOrig != null && calleeOrig.capture != null) {
            Reachability.CaptureInfo cap = calleeOrig.capture;
            state.accum.applyFrameOwners(
                    state.config, cap.frameReadOwners(), cap.frameWriteOwners(), port);
            for (Reachability.CapturedSlot slot : cap.slots()) {
                if (slot.mut()) {
                    if (slot.frozen()) {
                        port.report("Cannot call mut method on frozen value", input.callKey());
                    }
                    EffectEscapeRules.recordTargetMutation(
                            state,
                            slot.origin(),
                            false,
                            "bound mut method " + input.callLabel(),
                            input.callKey(),
                            slot.shallow(),
                            port);
                    participants.add(
                            new ExclusivityParticipant(
                                    slot.origin(),
                                    true,
                                    slot.shallow(),
                                    input.callKey(),
                                    slot.label() != null ? slot.label() : input.callLabel(),
                                    -2,
                                    nextOrder++));
                } else {
                    EffectEscapeRules.recordTargetRead(state, slot.origin(), Type.ANY, port);
                    participants.add(
                            new ExclusivityParticipant(
                                    slot.origin(),
                                    false,
                                    false,
                                    input.callKey(),
                                    slot.label() != null ? slot.label() : input.callLabel(),
                                    -2,
                                    nextOrder++));
                }
            }
            return nextOrder;
        }
        if (contract.effects().mutThis()) {
            boolean shallow = contract.receiverMode() == null || contract.receiverMode().shallow();
            if (input.calleeLexicallyEnclosed()) {
                EffectEscapeRules.recordTargetMutation(
                        state,
                        Reachability.Origin.ofThis(Reachability.THIS_KEY, false),
                        false,
                        "mut closure " + input.callLabel(),
                        input.callKey(),
                        shallow,
                        port);
            } else if (calleeOrig != null && calleeOrig.aliasesThis) {
                EffectEscapeRules.recordTargetMutation(
                        state,
                        calleeOrig,
                        false,
                        "bound mut method " + input.callLabel(),
                        input.callKey(),
                        shallow,
                        port);
            } else {
                state.accum.hermetic = false;
                state.accum.stmtHasSideEffect = true;
            }
        }
        return nextOrder;
    }

    private static void applyUniqueParamCheck(
            CallContract contract,
            CallArg arg,
            CallContract.SlotMode pm,
            boolean frozenArg,
            EffectFlowState state,
            EffectDiagnosticPort port) {
        if (!contract.isJavaCall() && state.flow.constructingSelf && arg.directThis()) {
            port.report("Cannot move or consume this inside init", arg.siteKey());
            return;
        }
        if (frozenArg) {
            return; // Already reported in frozen check above.
        }
        Reachability.Origin effOrig = arg.effectiveOrigin();
        if (effOrig.unique
                && effOrig.uniqueOwner != null
                && state.flow.env.get(effOrig.uniqueOwner) == Reachability.Origin.MOVED) {
            port.report("Use of moved variable " + arg.label(), arg.siteKey());
        } else if (!effOrig.unique
                && effOrig != Reachability.Origin.IMMUTABLE
                && !port.isDeeplyImmutable(arg.type())
                && arg.type() != Type.ERROR) {
            String msg =
                    contract.isJavaCall()
                            ? "Argument for unique parameter must be unique"
                            : "Argument for unique parameter "
                                    + arg.paramName()
                                    + " must be unique";
            port.report(msg, arg.siteKey());
        } else if (pm.consumesUnique() && effOrig.unique && effOrig.uniqueOwner != null) {
            Object owner = effOrig.uniqueOwner;
            port.checkCaseConsume(owner, "consume", arg.siteKey());
            Integer pIdx = state.config.paramIndex().get(owner);
            if (pIdx != null && state.accum.borrowParams[pIdx]) {
                port.report("Cannot move borrowed parameter " + arg.label(), arg.siteKey());
            } else {
                state.flow.env.put(owner, Reachability.Origin.MOVED);
            }
        }
    }

    private static void applyNonBorrowArgEscape(
            CallContract contract,
            CallSiteInput input,
            CallArg arg,
            boolean uniqueP,
            Reachability.Origin recvOrig,
            boolean effectiveMutRecv,
            boolean localFreshRecvOnly,
            EffectFlowState state,
            EffectDiagnosticPort port) {
        Reachability.Origin effOrig = arg.effectiveOrigin();
        if (recvOrig.owned()
                && effectiveMutRecv
                && !EffectEscapeRules.isUnattachedUniqueOrImmutable(effOrig, arg.type(), port)) {
            EffectEscapeRules.absorbElementIntoLocalContainer(state, recvOrig.uniqueOwner, effOrig);
        }
        if (!port.isDeeplyImmutable(arg.type())) {
            Reachability.Origin elemTaint = effOrig;
            if (elemTaint.allReachablePaths().isEmpty()) {
                elemTaint =
                        elemTaint.withAddedPaths(
                                Set.of(
                                        new Reachability.PathKey(
                                                input.callKey(), List.of("*"), true)));
            }
            for (CallArg other : input.args()) {
                if (other == arg || other.type() == Type.STRING) {
                    continue;
                }
                CallContract.SlotMode otherMode =
                        other.formalIndex() >= 0
                                ? contract.paramModeFor(other.formalIndex())
                                : CallContract.SlotMode.SHARED_READ;
                if (!otherMode.mut()) {
                    continue;
                }
                Reachability.Origin otherOrig = other.effectiveOrigin();
                Reachability.Origin liveOwner =
                        otherOrig.owned() && otherOrig.uniqueOwner != null
                                ? state.flow.env.get(otherOrig.uniqueOwner)
                                : null;
                if (liveOwner != null
                        && liveOwner.owned()
                        && !liveOwner.external
                        && !liveOwner.aliasesThis
                        && liveOwner.params.isEmpty()) {
                    EffectEscapeRules.absorbElementIntoLocalContainer(
                            state, otherOrig.uniqueOwner, elemTaint);
                } else if (!otherOrig.directKeys.isEmpty()) {
                    for (Object k : otherOrig.directKeys) {
                        Reachability.Origin cur = state.flow.env.get(k);
                        if (cur != null) {
                            state.flow.env.put(k, cur.withElementPaths(elemTaint));
                        }
                    }
                } else {
                    for (Reachability.PathKey pk : otherOrig.paths) {
                        Reachability.Origin cur = state.flow.env.get(pk.root());
                        if (cur != null) {
                            state.flow.env.put(
                                    pk.root(),
                                    cur.withElementPaths(elemTaint)
                                            .withFieldPaths(Reachability.ANY_FIELD, elemTaint));
                        }
                    }
                }
            }
        }
        if (!uniqueP && effOrig.owned() && effOrig.uniqueOwner != null) {
            EffectEscapeRules.demoteUniqueOwner(
                    state,
                    effOrig.uniqueOwner,
                    effectiveMutRecv ? recvOrig : Reachability.Origin.IMMUTABLE);
        }
        if (effectiveMutRecv) {
            EffectEscapeRules.taintReachableLocals(state, effOrig, recvOrig);
        }
        if (arg.mutableCopiedSpread()
                && arg.rawOrigin().owned()
                && arg.rawOrigin().uniqueOwner != null) {
            EffectEscapeRules.demoteUniqueOwner(
                    state, arg.rawOrigin().uniqueOwner, Reachability.Origin.IMMUTABLE);
        }
        boolean classifiedIntoRecv = false;
        if (effectiveMutRecv) {
            classifiedIntoRecv =
                    EffectEscapeRules.recordCallbackReturnStoreSink(state, recvOrig, effOrig);
        }
        if (!localFreshRecvOnly) {
            if (!contract.isJavaCall()
                    && state.flow.constructingSelf
                    && effectiveMutRecv
                    && recvOrig.aliasesThis
                    && recvOrig.params.isEmpty()
                    && !recvOrig.external
                    && "set".equals(input.methodName())) {
                state.accum.ctorStoredParams.or(effOrig.flattenElements().params);
                return;
            }
            boolean storingIntoSelfThis =
                    !contract.isJavaCall()
                            && "set".equals(input.methodName())
                            && effectiveMutRecv
                            && recvOrig.aliasesThis
                            && recvOrig.params.isEmpty()
                            && !recvOrig.external;
            String dest =
                    contract.isJavaCall() ? "Java call argument" : "call to " + input.callLabel();
            EffectEscapeRules.markStoredOrigin(
                    state,
                    effOrig,
                    dest,
                    arg.siteKey(),
                    storingIntoSelfThis,
                    !classifiedIntoRecv,
                    port);
        }
    }

    private static void checkExclusivity(
            List<ExclusivityParticipant> participants, EffectDiagnosticPort port) {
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
                if (Reachability.staticallyAliases(a.origin(), a.shallow(), b.origin(), false)) {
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

    private static Reachability.Origin evaluateReturnRecipe(
            CallContract contract,
            CallSiteInput input,
            Reachability.Origin recvOrig,
            Reachability.Origin cbReturned,
            EffectFlowState state,
            EffectDiagnosticPort port) {
        if (port.isDeeplyImmutable(input.resultType())) {
            return Reachability.Origin.IMMUTABLE;
        }
        if (contract.effects().uniqueResult()
                && !(contract.returnRecipe() instanceof CallContract.ReturnRecipe.Fresh)) {
            return Reachability.Origin.ofUnique(input.callKey(), null, false);
        }
        boolean resultDiscarded =
                input.callKey() != null && input.callKey() == state.flow.discardedExprKey;
        CallContract.ReturnRecipe recipe = contract.returnRecipe();
        Reachability.Origin out =
                switch (recipe) {
                    case CallContract.ReturnRecipe.Immutable ignored ->
                            Reachability.Origin.IMMUTABLE;
                    case CallContract.ReturnRecipe.Fresh f ->
                            evaluateFresh(contract, input, recvOrig, f, port);
                    case CallContract.ReturnRecipe.CursorView ignored ->
                            evaluateCursorView(input, recvOrig, state);
                    case CallContract.ReturnRecipe.Projection p ->
                            evaluateProjection(input, recvOrig, p, resultDiscarded, state, port);
                    case CallContract.ReturnRecipe.SummaryFlow sf ->
                            evaluateSummaryFlow(
                                    contract, input, recvOrig, sf, resultDiscarded, state);
                    case CallContract.ReturnRecipe.External ext ->
                            evaluateExternal(input, recvOrig, ext, resultDiscarded, state);
                };
        if (cbReturned != Reachability.Origin.IMMUTABLE) {
            if (!resultDiscarded && cbReturned.owned() && cbReturned.uniqueOwner != null) {
                EffectEscapeRules.demoteUniqueOwner(
                        state, cbReturned.uniqueOwner, Reachability.Origin.IMMUTABLE);
            }
            boolean outIsFreshPlaceholder =
                    out.unique
                            && out.uniqueOwner == null
                            && out.params.isEmpty()
                            && !out.aliasesThis
                            && !out.external;
            if (out == Reachability.Origin.IMMUTABLE || outIsFreshPlaceholder) {
                out = cbReturned;
            } else {
                out = out.join(cbReturned);
            }
            if (out.owned()) {
                out = out.withoutUnique();
            }
        }
        return out;
    }

    private static Reachability.Origin evaluateFresh(
            CallContract contract,
            CallSiteInput input,
            Reachability.Origin recvOrig,
            CallContract.ReturnRecipe.Fresh f,
            EffectDiagnosticPort port) {
        Reachability.Origin fresh = Reachability.Origin.ofUnique(input.callKey(), null, false);
        if (f.absorbRecv() && input.hasReceiver() && recvOrig != Reachability.Origin.IMMUTABLE) {
            fresh = fresh.absorbElement(recvOrig);
        }
        List<CallArg> args = input.args();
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
            if (!port.isDeeplyImmutable(arg.type())
                    && (f.aliasesElements()
                            || (!EffectEscapeRules.isUnattachedUniqueOrImmutable(
                                            arg.effectiveOrigin(), arg.type(), port)
                                    && !(f.skipBorrowedImmutableElemContainers()
                                            && borrowed
                                            && holdsOnlyImmutable(arg.type(), port))))) {
                Reachability.Origin elem = arg.effectiveOrigin();
                if (f.aliasesElements() && elem.allReachablePaths().isEmpty()) {
                    elem =
                            elem.withAddedPaths(
                                    Set.of(
                                            new Reachability.PathKey(
                                                    input.callKey(), List.of("*"), true)));
                }
                fresh = fresh.absorbElement(elem);
            }
        }
        return fresh;
    }

    private static boolean holdsOnlyImmutable(Type type, EffectDiagnosticPort port) {
        List<Type> elements =
                switch (Type.withoutNull(TypeAlgebra.unwrapFrozen(type))) {
                    case Type.Array a -> List.of(a.element());
                    case Type.JavaInstance ji -> ji.typeArguments();
                    case Type.CoreCollection cc -> cc.typeArguments();
                    default -> null;
                };
        return elements != null
                && !elements.isEmpty()
                && elements.stream()
                        .allMatch(e -> Type.isPrimitiveScalar(e) || port.isDeeplyImmutable(e));
    }

    private static Reachability.Origin evaluateCursorView(
            CallSiteInput input, Reachability.Origin recvOrig, EffectFlowState state) {
        if (recvOrig.owned() && recvOrig.uniqueOwner != null) {
            EffectEscapeRules.dropUniqueKeepFresh(state, recvOrig.uniqueOwner);
        }
        Reachability.Origin freshIter = Reachability.Origin.ofUnique(input.callKey(), null, false);
        if (recvOrig != Reachability.Origin.IMMUTABLE) {
            freshIter = freshIter.absorbElement(recvOrig);
        }
        return freshIter;
    }

    private static Reachability.Origin evaluateProjection(
            CallSiteInput input,
            Reachability.Origin recvOrig,
            CallContract.ReturnRecipe.Projection p,
            boolean resultDiscarded,
            EffectFlowState state,
            EffectDiagnosticPort port) {
        Reachability.Origin out = Reachability.Origin.IMMUTABLE;
        if (p.fromRecv() && input.hasReceiver() && recvOrig != Reachability.Origin.IMMUTABLE) {
            out =
                    p.literalIndexSegment() != null
                            ? recvOrig.deriveIndexedProjection(p.literalIndexSegment(), false)
                            : recvOrig.deriveProjection(false);
        }
        boolean joinedArg = false;
        List<CallArg> args = input.args();
        for (int i = 0; i < args.size(); i++) {
            if (!p.fromArgs().get(i)) {
                continue;
            }
            CallArg arg = args.get(i);
            if (arg.effectiveOrigin() != Reachability.Origin.IMMUTABLE
                    && !port.isDeeplyImmutable(arg.type())) {
                if (!resultDiscarded
                        && arg.effectiveOrigin().owned()
                        && arg.effectiveOrigin().uniqueOwner != null) {
                    EffectEscapeRules.demoteUniqueOwner(
                            state,
                            arg.effectiveOrigin().uniqueOwner,
                            Reachability.Origin.IMMUTABLE);
                }
                Reachability.Origin contrib =
                        p.preserveUniqueWhenNoArgs()
                                ? arg.effectiveOrigin()
                                : arg.effectiveOrigin().flattenElements().deriveProjection(false);
                out = out == Reachability.Origin.IMMUTABLE ? contrib : out.join(contrib);
                joinedArg = true;
            }
        }
        if (out == Reachability.Origin.IMMUTABLE) {
            return p.preserveUniqueWhenNoArgs()
                    ? Reachability.Origin.IMMUTABLE
                    : Reachability.Origin.ofUnique(input.callKey(), null, false);
        }
        if (p.preserveUniqueWhenNoArgs()) {
            return joinedArg && out.owned() ? out.withoutUnique() : out;
        }
        return out.owned() ? out.withoutUnique() : out;
    }

    private static Reachability.Origin evaluateSummaryFlow(
            CallContract contract,
            CallSiteInput input,
            Reachability.Origin recvOrig,
            CallContract.ReturnRecipe.SummaryFlow sf,
            boolean resultDiscarded,
            EffectFlowState state) {
        boolean deterministicCallee =
                contract.effects().isHermetic() && contract.effects().isDeterministic();
        boolean includeExternal = sf.known() ? sf.returnExternal() : !deterministicCallee;
        Reachability.Origin out =
                includeExternal
                        ? Reachability.Origin.ofExternal(null, false)
                        : Reachability.Origin.IMMUTABLE;
        if (includeExternal && !sf.returnedFrameLocals().isEmpty()) {
            for (Object decl : sf.returnedFrameLocals()) {
                Reachability.Origin captured =
                        state.flow.env.getOrDefault(
                                decl, Reachability.Origin.ofExternal(decl, false));
                if (captured != Reachability.Origin.IMMUTABLE) {
                    out = out.join(captured.flattenElements());
                }
            }
        }
        boolean borrowRecv = contract.receiverMode() != null && contract.receiverMode().borrow();
        boolean includeRecv =
                input.hasReceiver() && (!sf.known() || sf.returnThis() || !borrowRecv);
        if (includeRecv && recvOrig != Reachability.Origin.IMMUTABLE) {
            if (!resultDiscarded && recvOrig.owned() && recvOrig.uniqueOwner != null) {
                EffectEscapeRules.demoteUniqueOwner(
                        state, recvOrig.uniqueOwner, Reachability.Origin.IMMUTABLE);
            }
            Reachability.Origin flatRecv = recvOrig.flattenElements();
            out = out == Reachability.Origin.IMMUTABLE ? flatRecv : out.join(flatRecv);
        }
        for (CallArg arg : input.args()) {
            int pIdx = arg.formalIndex();
            boolean borrowP = pIdx >= 0 && contract.paramModeFor(pIdx).borrow();
            boolean returnedP =
                    !sf.known() || (pIdx >= 0 && sf.returnParams().get(pIdx)) || !borrowP;
            if (returnedP && arg.effectiveOrigin() != Reachability.Origin.IMMUTABLE) {
                if (!resultDiscarded
                        && arg.effectiveOrigin().owned()
                        && arg.effectiveOrigin().uniqueOwner != null) {
                    EffectEscapeRules.demoteUniqueOwner(
                            state,
                            arg.effectiveOrigin().uniqueOwner,
                            Reachability.Origin.IMMUTABLE);
                }
                if (!resultDiscarded
                        && arg.mutableCopiedSpread()
                        && arg.rawOrigin().owned()
                        && arg.rawOrigin().uniqueOwner != null) {
                    EffectEscapeRules.demoteUniqueOwner(
                            state, arg.rawOrigin().uniqueOwner, Reachability.Origin.IMMUTABLE);
                }
                Reachability.Origin flatArg = arg.effectiveOrigin().flattenElements();
                out = out == Reachability.Origin.IMMUTABLE ? flatArg : out.join(flatArg);
            }
        }
        if (out == Reachability.Origin.IMMUTABLE) {
            return (sf.known() || contract.effects().uniqueResult())
                    ? Reachability.Origin.ofUnique(input.callKey(), null, false)
                    : Reachability.Origin.ofExternal(input.callKey(), false);
        }
        if (sf.purePreserveFresh()
                && out.localFresh()
                && out.uniqueOwner == null
                && out.params.isEmpty()
                && !out.aliasesThis
                && !out.external) {
            return new Reachability.Origin(
                    new BitSet(0),
                    false,
                    false,
                    false,
                    out.elements(),
                    false,
                    null,
                    Set.of(),
                    out.paths,
                    out.elementPaths,
                    out.fieldPaths);
        }
        return out.owned() ? out.withoutUnique() : out;
    }

    private static Reachability.Origin evaluateExternal(
            CallSiteInput input,
            Reachability.Origin recvOrig,
            CallContract.ReturnRecipe.External ext,
            boolean resultDiscarded,
            EffectFlowState state) {
        Reachability.Origin out = Reachability.Origin.ofExternal(input.callKey(), false);
        if (ext.joinRecv() && input.hasReceiver() && recvOrig != Reachability.Origin.IMMUTABLE) {
            if (!resultDiscarded && recvOrig.owned() && recvOrig.uniqueOwner != null) {
                EffectEscapeRules.demoteUniqueOwner(
                        state, recvOrig.uniqueOwner, Reachability.Origin.IMMUTABLE);
            }
            out = out.join(recvOrig.deriveProjection(false));
        }
        List<CallArg> args = input.args();
        for (int i = 0; i < args.size(); i++) {
            if (!ext.joinArgs().get(i)) {
                continue;
            }
            CallArg arg = args.get(i);
            if (arg.effectiveOrigin() != Reachability.Origin.IMMUTABLE) {
                if (!resultDiscarded
                        && arg.effectiveOrigin().owned()
                        && arg.effectiveOrigin().uniqueOwner != null) {
                    EffectEscapeRules.demoteUniqueOwner(
                            state,
                            arg.effectiveOrigin().uniqueOwner,
                            Reachability.Origin.IMMUTABLE);
                }
                out = out.join(arg.effectiveOrigin().deriveProjection(false));
            }
        }
        return out.owned() ? out.withoutUnique() : out;
    }
}
