package org.babblelang.analysis;

import java.util.BitSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.babblelang.analysis.AliasHeap.NodeId;
import org.babblelang.analysis.AliasHeap.Ownership;
import org.babblelang.analysis.AliasHeap.RootSummary;
import org.babblelang.analysis.AliasHeap.ValueRef;
import org.babblelang.analysis.model.Type;

/**
 * AST-free, reflection-free abstract ownership, mutation, escape, and branch-join transitions over
 * {@link EffectFlowState} and {@link AliasHeap} ({@code BIP052-D5}, {@code BIP053-I2}).
 */
final class EffectEscapeRules {
    private EffectEscapeRules() {}

    static boolean containsFrozen(Type type) {
        if (type == null) {
            return false;
        }
        if (type instanceof Type.Frozen) {
            return true;
        }
        if (type instanceof Type.Union u) {
            for (Type m : u.members()) {
                if (m instanceof Type.Frozen) {
                    return true;
                }
            }
        }
        return false;
    }

    static boolean isUnattachedUniqueOrImmutable(
            EffectFlowState state,
            ValueRef ref,
            Type type,
            Object siteKey,
            EffectDiagnosticPort port) {
        if (ref == null || ref.isEmpty() || port.isDeeplyImmutable(type)) {
            return true;
        }
        return ref.sourceBinding() == null
                && state.flow.heap.isDeeplyUnique(ref, port.pinnedNodesAt(siteKey));
    }

    /**
     * Records a read of mutable state from {@code ref} (BIP019 §4.1): deterministic if frozen,
     * deeply immutable, or unrooted owned local; composed into {@code readParams}/{@code readsThis}
     * when owned by a parameter or {@code this}; volatile when reaching external state.
     */
    static void recordTargetRead(
            EffectFlowState state, ValueRef ref, Type targetType, EffectDiagnosticPort port) {
        if (targetType == Type.ERROR || targetType == Type.NOTHING || targetType == Type.NULL) {
            return;
        }
        if (containsFrozen(targetType) || port.isDeeplyImmutable(targetType)) {
            return;
        }
        if (ref == null || ref.isEmpty()) {
            return;
        }
        RootSummary own = state.flow.heap.owners(ref.nodes(), true);
        if (onlyConsumedUniqueParams(state, own) && state.flow.heap.isOwnedShell(ref)) {
            return;
        }
        for (int p = own.params().nextSetBit(0); p >= 0; p = own.params().nextSetBit(p + 1)) {
            if (p < state.accum.readParams.length && !isConsumedUniqueParam(state, p)) {
                state.accum.readParams[p] = true;
            }
        }
        if (own.hasThis() && !state.flow.constructingSelf) {
            state.accum.readsThis = true;
        }
        if (own.hasExternalOrOuter()) {
            state.accum.deterministic = false;
        }
    }

    static void demoteToShared(EffectFlowState state, ValueRef ref) {
        if (ref != null && !ref.nodes().isEmpty()) {
            state.flow.heap = state.flow.heap.demoteReachable(ref.nodes(), Ownership.SHARED);
        }
    }

    static void demoteKeepLocalFresh(EffectFlowState state, ValueRef ref) {
        if (ref != null && !ref.nodes().isEmpty()) {
            state.flow.heap = state.flow.heap.demoteShallow(ref.nodes(), Ownership.LOCAL_FRESH);
        }
    }

    /**
     * Binds {@code rhs} to local declaration {@code declKey} (§5.3 rule 11): an unmoved live local
     * alias demotes {@code UNIQUE -> SHARED}, whereas a fresh or moved rvalue keeps its ownership.
     */
    static ValueRef bindLocalRef(
            EffectFlowState state,
            Object declKey,
            ValueRef rhs,
            Type localType,
            EffectDiagnosticPort port) {
        if (rhs == null || rhs.isEmpty()) {
            return ValueRef.EMPTY;
        }
        if (port.isDeeplyImmutable(localType) && state.flow.heap.captureOf(rhs) == null) {
            return ValueRef.EMPTY;
        }
        if (rhs.moved()) {
            return ValueRef.MOVED;
        }
        if (rhs.sourceBinding() != null && !Objects.equals(rhs.sourceBinding(), declKey)) {
            // Local aliasing without move(...) demotes UNIQUE -> SHARED (§5.3 rule 11).
            if (state.flow.heap.isOwnedShell(rhs)) {
                state.flow.heap = state.flow.heap.demoteReachable(rhs.nodes(), Ownership.SHARED);
            }
        }
        return rhs.withoutSourceBinding();
    }

    static boolean touchesReadOnlyNarrowed(EffectFlowState state, ValueRef ref) {
        if (ref == null || ref.isEmpty() || state.flow.readOnlyNarrowedNodes.isEmpty()) {
            return false;
        }
        for (NodeId n : ref.nodes()) {
            if (state.flow.readOnlyNarrowedNodes.contains(n)) {
                return true;
            }
        }
        return false;
    }

    static void recordTargetMutation(
            EffectFlowState state,
            ValueRef target,
            boolean targetIsErrorType,
            String reason,
            Object atKey,
            boolean shallow,
            EffectDiagnosticPort port) {
        recordTargetMutation(state, target, targetIsErrorType, reason, atKey, shallow, false, port);
    }

    static void recordTargetMutation(
            EffectFlowState state,
            ValueRef target,
            boolean targetIsErrorType,
            String reason,
            Object atKey,
            boolean shallow,
            boolean writesRef,
            EffectDiagnosticPort port) {
        state.accum.stmtHasSideEffect = true;
        if (targetIsErrorType || target == null || target.moved()) {
            return;
        }
        if (touchesReadOnlyNarrowed(state, target)) {
            port.report("Type error: cannot mutate erased narrowed value (" + reason + ")", atKey);
            return;
        }
        port.checkCaseTargetMutation(target, reason, atKey, shallow);
        if (!state.flow.activeForIterables.isEmpty()) {
            boolean reported = false;
            for (EffectFlowState.ActiveForLoop loop : state.flow.activeForIterables) {
                if (state.flow.heap.mayAlias(loop.iterableRef, target)) {
                    loop.mutated = true;
                }
                if (!reported
                        && state.config.constrainedPureOrHermetic()
                        && state.flow.heap.staticallyAliases(
                                loop.iterableRef, true, target, true)) {
                    port.report("Cannot mutate collection while iterating over it", atKey);
                    reported = true;
                }
            }
        }
        if (target.nodes().isEmpty()) {
            // Empty target (null literal, unreachable code, or pre-assignment loop iteration):
            // dereferencing null throws at runtime and cannot mutate external state.
            return;
        }
        RootSummary own = state.flow.heap.owners(target.nodes(), shallow);
        // Confined mutation of an unrooted owned local (or consumed unique param) stays
        // pure/hermetic.
        if (onlyConsumedUniqueParams(state, own)
                && own.callbackReturns().isEmpty()
                && state.flow.heap.isOwnedShell(target)) {
            return;
        }
        recordMutatedOuterDecls(state, own, shallow);
        boolean hitParamOrThis = false;
        if (own.hasThis()) {
            hitParamOrThis = true;
            if (writesRef) {
                state.accum.mutThisWritesRef = true;
            }
            if (!state.flow.heap.isConfinedToEncapsulatedThis(
                    target.nodes(), shallow, port::isEncapsulatedPrivateField)) {
                state.accum.deepMutThis = true;
            }
            if (state.flow.constructingSelf) {
                // Allowed: initializing `this` inside constructor.
            } else if (state.accum.mutThis) {
                // Explicitly declared or already inferred mutThis.
            } else if (state.config.inferMut()) {
                state.accum.mutThis = true;
            } else {
                port.report(
                        "Cannot mutate this (" + reason + "): function is not declared mut", atKey);
            }
        }
        int pCount = state.config.paramCount();
        for (int p = own.params().nextSetBit(0); p >= 0; p = own.params().nextSetBit(p + 1)) {
            if (p >= pCount) {
                continue; // captured callback (pseudo-parameter): outer state
            }
            hitParamOrThis = true;
            if (isConsumedUniqueParam(state, p)) {
                continue; // consumed unique parameter: caller transferred sole ownership
            }
            if (writesRef) {
                state.accum.mutParamWritesRef[p] = true;
            }
            if (state.accum.mutParams[p]) {
                // Explicitly declared or already inferred mut parameter.
            } else if (state.config.inferMut()) {
                state.accum.mutParams[p] = true;
            } else {
                String pName = state.config.paramName(p);
                port.report(
                        "Cannot mutate parameter "
                                + pName
                                + " ("
                                + reason
                                + "): mark parameter as mut "
                                + pName,
                        atKey);
            }
        }
        if (own.hasExternalOrOuter() || !hitParamOrThis) {
            state.accum.hermetic = false;
            if (state.config.constrainedPureOrHermetic()) {
                port.report(
                        "Cannot mutate external object in "
                                + (state.config.explicitVolatile() ? "volatile" : "pure")
                                + " function ("
                                + reason
                                + "): mark function as io",
                        atKey);
            }
        }
    }

    static void markStoredIntoField(
            EffectFlowState state,
            ValueRef target,
            ValueRef value,
            Type valueType,
            String fieldName,
            boolean encapsulatedThisField,
            Object atKey,
            EffectDiagnosticPort port) {
        if (value == null || value.isEmpty()) {
            // Still perform strong update clearing the field when storing null/immutable!
            if (target != null && !target.nodes().isEmpty() && fieldName != null) {
                state.flow.heap =
                        state.flow.heap.writeField(
                                target,
                                fieldName,
                                ValueRef.EMPTY,
                                true,
                                encapsulatedThisField,
                                port.pinnedNodesAt(atKey));
            }
            return;
        }
        if (touchesReadOnlyNarrowed(state, value)) {
            port.report(
                    "Type error: cannot escape erased narrowed value via field ." + fieldName,
                    atKey);
        }
        Set<NodeId> pinned = port.pinnedNodesAt(atKey);
        boolean rhsDeeplyUniqueOrImm =
                isUnattachedUniqueOrImmutable(state, value, valueType, atKey, port);
        // If storing a live local alias without move(...), demote the alias out of UNIQUE first.
        if (!rhsDeeplyUniqueOrImm
                && value.sourceBinding() != null
                && state.flow.heap.isOwnedShell(value)) {
            state.flow.heap = state.flow.heap.demoteReachable(value.nodes(), Ownership.SHARED);
        }
        // Check private-field escape BEFORE writing into H[This].fields[fieldName] so updating an
        // encapsulated private field does not self-disqualify that field.
        RootSummary targetOwners =
                target != null ? state.flow.heap.owners(target.nodes(), true) : RootSummary.EMPTY;
        boolean confinedToLocal =
                target != null
                        && !target.nodes().isEmpty()
                        && onlyConsumedUniqueParams(state, targetOwners)
                        && state.flow.heap.isOwnedShell(target);
        boolean storingIntoConstructingThis =
                state.flow.constructingSelf
                        && targetOwners.hasThis()
                        && targetOwners.params().isEmpty()
                        && !targetOwners.hasExternalOrOuter();
        boolean storingIntoSelfThis =
                targetOwners.hasThis()
                        && targetOwners.params().isEmpty()
                        && !targetOwners.hasExternalOrOuter();
        if (!confinedToLocal && !storingIntoConstructingThis) {
            markStoredRef(
                    state,
                    value,
                    "field ." + fieldName,
                    atKey,
                    storingIntoSelfThis,
                    !(storingIntoSelfThis && encapsulatedThisField),
                    false,
                    false,
                    port);
        }
        state.flow.heap =
                state.flow.heap.writeField(
                        target,
                        fieldName,
                        value,
                        rhsDeeplyUniqueOrImm,
                        encapsulatedThisField,
                        pinned);
        if (confinedToLocal) {
            return;
        }
        recordCallbackReturnStoreSink(state, target, value);
        if (storingIntoConstructingThis) {
            RootSummary exp = state.flow.heap.exposes(value);
            state.accum.ctorStoredParams.or(exp.params());
        }
    }

    static boolean recordCallbackReturnStoreSink(
            EffectFlowState state, ValueRef target, ValueRef value) {
        if (state.symbolic.activeCallbackReturns.isEmpty() || value == null || value.isEmpty()) {
            return false;
        }
        RootSummary targetOwners =
                target != null ? state.flow.heap.owners(target.nodes(), true) : RootSummary.EMPTY;
        if (target != null
                && !target.nodes().isEmpty()
                && onlyConsumedUniqueParams(state, targetOwners)
                && state.flow.heap.isOwnedShell(target)) {
            return false;
        }
        CallContract.CallbackReturnSink sink = null;
        if (targetOwners.hasThis()) {
            sink =
                    CallContract.CallbackReturnSink.join(
                            sink, CallContract.CallbackReturnSink.STORED_INTO_RECEIVER);
        }
        if (!targetOwners.params().isEmpty()) {
            sink =
                    CallContract.CallbackReturnSink.join(
                            sink,
                            new CallContract.CallbackReturnSink.StoredIntoParams(
                                    (BitSet) targetOwners.params().clone()));
        }
        if (targetOwners.hasExternalOrOuter()) {
            sink =
                    CallContract.CallbackReturnSink.join(
                            sink, CallContract.CallbackReturnSink.ESCAPED);
        }
        if (sink == null) {
            sink = CallContract.CallbackReturnSink.ESCAPED;
        }
        return state.symbolic.recordRefSink(state.flow.heap, value, sink);
    }

    static void markStoredRef(
            EffectFlowState state,
            ValueRef value,
            String destination,
            Object atKey,
            boolean ignoreThis,
            EffectDiagnosticPort port) {
        markStoredRef(state, value, destination, atKey, ignoreThis, true, true, port);
    }

    static void markStoredRef(
            EffectFlowState state,
            ValueRef value,
            String destination,
            Object atKey,
            boolean ignoreThis,
            boolean recordCallbackEscape,
            boolean escapeToExternal,
            EffectDiagnosticPort port) {
        markStoredRef(
                state,
                value,
                destination,
                atKey,
                ignoreThis,
                true,
                recordCallbackEscape,
                escapeToExternal,
                port);
    }

    private static void markStoredRef(
            EffectFlowState state,
            ValueRef value,
            String destination,
            Object atKey,
            boolean ignoreThis,
            boolean recordPrivateEscape,
            boolean recordCallbackEscape,
            boolean escapeToExternal,
            EffectDiagnosticPort port) {
        if (value == null || value.isEmpty()) {
            return;
        }
        if (touchesReadOnlyNarrowed(state, value)) {
            port.report(
                    "Type error: cannot escape erased narrowed value via " + destination, atKey);
        }
        if (recordPrivateEscape) {
            port.recordPrivateFieldEscape(value);
        }
        if (recordCallbackEscape) {
            state.symbolic.recordRefSink(
                    state.flow.heap, value, CallContract.CallbackReturnSink.ESCAPED);
        }
        RootSummary exp = state.flow.heap.exposes(value);
        recordEscapedOuterDecls(state, exp);
        state.flow.recordStoredInActiveTry(value);
        if (escapeToExternal) {
            state.flow.heap = state.flow.heap.escapeToExternal(value);
        }
        if (exp.hasThis() && !ignoreThis) {
            if (state.accum.borrowThis) {
                state.accum.borrowThis = false;
            }
            if (!state.config.inferMut()
                    && state.config.isFunctionLiteral()
                    && !state.config.explicitSharedThis()) {
                port.report(
                        "Borrowed this escapes via " + destination + ": mark function as shared",
                        atKey);
            }
        }
        for (int p = exp.params().nextSetBit(0); p >= 0; p = exp.params().nextSetBit(p + 1)) {
            markParamEscaped(state, p, destination, atKey, port);
        }
    }

    private static void recordMutatedOuterDecls(
            EffectFlowState state, RootSummary own, boolean shallow) {
        for (Object k : own.outerBindings()) {
            if (isOuterKey(state, k)) {
                state.accum.mutatedOuterDecls.merge(k, shallow, (a, b) -> a && b);
            }
        }
    }

    private static void recordEscapedOuterDecls(EffectFlowState state, RootSummary exp) {
        for (Object k : exp.outerBindings()) {
            if (isOuterKey(state, k)) {
                state.accum.escapedOuterDecls.add(k);
            }
        }
    }

    private static boolean isOuterKey(EffectFlowState state, Object key) {
        return key != null
                && !state.config.paramIndex().containsKey(key)
                && !state.config.pseudoForwarded().containsKey(key);
    }

    static void markParamEscaped(
            EffectFlowState state,
            int p,
            String destination,
            Object atKey,
            EffectDiagnosticPort port) {
        int pCount = state.config.paramCount();
        if (p >= pCount) {
            String name = state.config.pseudoForwardedName(p);
            if (name != null && !state.config.inferMut()) {
                port.report(
                        "Parameter in calling clause escapes via "
                                + destination
                                + ": remove "
                                + name
                                + " from calling and mark it as shared",
                        atKey);
            }
            return;
        }
        if (state.accum.borrowParams[p]) {
            state.accum.borrowParams[p] = false;
        }
        if (!state.config.inferMut() && state.config.isFunctionOrInit()) {
            if (!state.config.paramDeclaredShared()[p] && !state.config.paramDeclaredUnique()[p]) {
                String pName = state.config.paramName(p);
                if (state.config.paramInCalling()[p]) {
                    port.report(
                            "Parameter in calling clause escapes via "
                                    + destination
                                    + ": remove "
                                    + pName
                                    + " from calling and mark it as shared",
                            atKey);
                    return;
                }
                port.report(
                        "Borrowed parameter "
                                + pName
                                + " escapes via "
                                + destination
                                + ": mark parameter as shared "
                                + pName,
                        atKey);
            }
        }
    }

    /** Pairwise branch value join ({@code BIP032} R8, §5.3 rule 11). */
    static ValueRef joinBranchValues(EffectFlowState state, ValueRef a, ValueRef b) {
        return settleBranchValues(state, List.of(a, b), ValueRef.join(a, b));
    }

    static ValueRef settleBranchValues(
            EffectFlowState state, List<ValueRef> parts, ValueRef joined) {
        AliasHeap preDemotionHeap = state.flow.heap;
        boolean dropped = false;
        for (ValueRef part : parts) {
            if (part != null
                    && part.sourceBinding() != null
                    && !Objects.equals(part.sourceBinding(), joined.sourceBinding())
                    && state.flow.heap.isOwnedShell(part)) {
                state.flow.heap = state.flow.heap.demoteReachable(part.nodes(), Ownership.SHARED);
                dropped = true;
            }
        }
        if (!dropped) {
            return joined;
        }
        ValueRef demoted = joined.withoutSourceBinding();
        if (preDemotionHeap.isDeeplyUnique(demoted, Set.of())) {
            state.flow.uniqueBranchHeaps.put(demoted, preDemotionHeap);
        }
        return demoted;
    }

    static void recordReturnRef(
            EffectFlowState state,
            ValueRef value,
            boolean isExplicitReturn,
            Object atKey,
            EffectDiagnosticPort port) {
        if (value == null || value.isEmpty()) {
            return;
        }
        AliasHeap checkHeap = state.flow.uniqueBranchHeaps.getOrDefault(value, state.flow.heap);
        if (touchesReadOnlyNarrowed(state, value)) {
            port.report("Type error: cannot escape erased narrowed value via return", atKey);
        }
        port.recordPrivateFieldEscape(value);
        state.symbolic.recordRefSink(checkHeap, value, CallContract.CallbackReturnSink.RETURNED);
        RootSummary exp = checkHeap.exposes(value);
        if (exp.hasExternalOrOuter()) {
            port.recordReturnedFrameLocals(value);
        }
        Set<NodeId> pinned = port.pinnedNodesAt(atKey);
        if (value.sourceBinding() == AliasHeap.ATTACHED_PROJECTION
                || !checkHeap.isDeeplyUnique(value, pinned)
                || !onlyConsumedUniqueParams(state, exp)) {
            state.accum.uniqueResult = false;
        } else if (isExplicitReturn
                && value.sourceBinding() != null
                && value.sourceBinding() != AliasHeap.ATTACHED_PROJECTION) {
            state.flow.env.put(value.sourceBinding(), ValueRef.MOVED);
        }
        int pCount = state.config.paramCount();
        if (!state.config.inferMut()) {
            for (int p = exp.params().nextSetBit(0); p >= 0; p = exp.params().nextSetBit(p + 1)) {
                String name =
                        p >= pCount
                                ? state.config.pseudoForwardedName(p)
                                : state.config.forwardedParams().contains(p)
                                        ? state.config.paramName(p)
                                        : null;
                if (name != null) {
                    port.report(
                            "Parameter in calling clause escapes via return: remove "
                                    + name
                                    + " from calling",
                            atKey);
                }
            }
        }
        RootSummary own = checkHeap.owners(value.nodes(), false);
        BitSet returned = (BitSet) exp.params().clone();
        returned.or(own.params());
        if (returned.length() > pCount) {
            returned.clear(pCount, returned.length());
        }
        for (int p = returned.nextSetBit(0); p >= 0; p = returned.nextSetBit(p + 1)) {
            if (isConsumedUniqueParam(state, p)) {
                returned.clear(p);
            }
        }
        state.accum.returnParams.or(returned);
        if (exp.hasThis() || own.hasThis()) {
            state.accum.returnThis = true;
        }
        if (exp.hasExternalOrOuter() || own.hasExternalOrOuter()) {
            state.accum.returnExternal = true;
        }
    }

    private static boolean isConsumedUniqueParam(EffectFlowState state, int p) {
        return p >= 0
                && p < state.accum.uniqueParams.length
                && state.accum.uniqueParams[p]
                && !state.accum.borrowParams[p];
    }

    private static boolean onlyConsumedUniqueParams(EffectFlowState state, RootSummary summary) {
        if (summary.hasThis() || summary.hasExternalOrOuter()) {
            return false;
        }
        for (int p = summary.params().nextSetBit(0);
                p >= 0;
                p = summary.params().nextSetBit(p + 1)) {
            if (!isConsumedUniqueParam(state, p)) {
                return false;
            }
        }
        return true;
    }
}
