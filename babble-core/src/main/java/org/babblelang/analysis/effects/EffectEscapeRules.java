package org.babblelang.analysis.effects;

import java.util.BitSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.babblelang.analysis.effects.AliasHeapModel.NodeId;
import org.babblelang.analysis.effects.AliasHeapModel.Ownership;
import org.babblelang.analysis.effects.AliasHeapModel.RootSummary;
import org.babblelang.analysis.effects.AliasHeapModel.ValueRef;
import org.babblelang.analysis.model.CallContract;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.IntersectionType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.types.OpenCollectionCapRules;
import org.babblelang.analysis.types.TypeAlgebra;

/**
 * AST-free, reflection-free abstract ownership, mutation, escape, and branch-join transitions over
 * {@link EffectFlowState} and {@link AliasHeap} ({@code BIP052-D5}, {@code BIP053-I2}).
 */
final class EffectEscapeRules {
    private EffectEscapeRules() {}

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
        recordTargetRead(state, ref, targetType, null, port);
    }

    static void recordTargetRead(
            EffectFlowState state,
            ValueRef ref,
            Type targetType,
            Capability targetCap,
            EffectDiagnosticPort port) {
        recordTargetRead(state, ref, targetType, targetCap, false, port);
    }

    static void recordTargetRead(
            EffectFlowState state,
            ValueRef ref,
            Type targetType,
            Capability targetCap,
            boolean skipThisFootprint,
            EffectDiagnosticPort port) {
        if (targetType == Type.ERROR || targetType == Type.NOTHING || targetType == Type.NULL) {
            return;
        }
        if ((targetCap != null && targetCap.guaranteesDeepImmutability())
                || port.isDeeplyImmutable(targetType)) {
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
        boolean capturedOuter = hasCapturedClassOuter(own, port);
        if ((own.hasThis() || capturedOuter) && !state.flow.constructingSelf) {
            state.accum.readsThis = true;
            if (!skipThisFootprint) {
                recordThisFootprintForNodes(state, ref.nodes(), capturedOuter, false);
            }
        }
        if (hasNonCapturedOuter(own, port)) {
            state.accum.deterministic = false;
        }
    }

    private static void recordThisFootprintForNodes(
            EffectFlowState state, Set<NodeId> nodes, boolean capturedOuter, boolean mutated) {
        if (capturedOuter || nodes == null || nodes.isEmpty()) {
            if (mutated) {
                state.accum.markWholeThisMutated();
            } else {
                state.accum.markWholeThisRead();
            }
            return;
        }
        for (NodeId id : nodes) {
            if (!(id instanceof NodeId.FieldProj fp && fp.parent() instanceof NodeId.This)) {
                if (mutated) {
                    state.accum.markWholeThisMutated();
                } else {
                    state.accum.markWholeThisRead();
                }
                return;
            }
        }
        for (NodeId id : nodes) {
            NodeId.FieldProj fp = (NodeId.FieldProj) id;
            if (mutated) {
                state.accum.recordThisFieldMutated(fp.field());
            } else {
                state.accum.recordThisFieldRead(fp.field());
            }
        }
    }

    private static boolean hasCapturedClassOuter(RootSummary own, EffectDiagnosticPort port) {
        for (Object b : own.outerBindings()) {
            if (port.isCapturedClassDef(b)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasNonCapturedOuter(RootSummary own, EffectDiagnosticPort port) {
        if (own.hasExternal()) {
            return true;
        }
        for (Object b : own.outerBindings()) {
            if (!port.isCapturedClassDef(b) && !port.isScopedConstBorrowedOuter(b)) {
                return true;
            }
        }
        return false;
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
            Capability targetCap,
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
        boolean isBorrowedTarget = targetCap != null && targetCap.isBorrowed();
        if (!isBorrowedTarget
                && rhs.sourceBinding() != null
                && !Objects.equals(rhs.sourceBinding(), declKey)
                && state.flow.heap.isOwnedShell(rhs)) {
            // Local aliasing without move(...) demotes UNIQUE -> SHARED (§5.3 rule 11);
            // a borrowed local keeps the source UNIQUE while BorrowLiveness guards it.
            state.flow.heap = state.flow.heap.demoteReachable(rhs.nodes(), Ownership.SHARED);
        } else if (targetCap == Capability.MUT_SHARED && state.flow.heap.isOwnedShell(rhs)) {
            // Binding a mut shared projection or explicit mut shared local loses UNIQUE
            // (blocking move/freeze) while preserving LOCAL_FRESH for local hermeticity.
            state.flow.heap = state.flow.heap.demoteReachable(rhs.nodes(), Ownership.LOCAL_FRESH);
        }
        return rhs.withoutSourceBinding();
    }

    static void recordCapturedClassVarAssign(
            EffectFlowState state,
            ValueRef assignedVal,
            Capability rhsCap,
            Capability boundCap,
            Type rhsType,
            Type dType,
            String assignedName,
            Object atKey,
            EffectDiagnosticPort port) {
        if (boundCap != null) {
            checkTransfer(
                    state,
                    assignedVal,
                    rhsCap,
                    boundCap,
                    rhsType,
                    dType,
                    "variable " + assignedName,
                    atKey,
                    port);
        }
        if (!state.flow.constructingSelf && !state.accum.mutThis) {
            if (state.config.inferMut()) {
                state.accum.mutThis = true;
            } else {
                port.report(
                        "Cannot mutate this (variable "
                                + assignedName
                                + "): function is not declared mut",
                        atKey);
            }
        }
        if (!state.flow.constructingSelf) {
            state.accum.markWholeThisMutated();
        }
        if (!port.isDeeplyImmutable(dType)) {
            state.accum.mutThisWritesRef = true;
        }
    }

    static void recordFrameOuterVarAssign(
            EffectFlowState state,
            int targetDeclFn,
            String assignedName,
            ValueRef value,
            Object atKey,
            EffectDiagnosticPort port,
            java.util.function.ToIntFunction<Object> enclosingFnOf) {
        if (value == null || value.isEmpty()) {
            return;
        }
        port.recordPrivateFieldEscape(value);
        state.symbolic.recordRefSink(
                state.flow.heap, value, CallContract.CallbackReturnSink.ESCAPED);
        RootSummary exp = state.flow.heap.exposes(value);
        for (Object ob : exp.outerBindings()) {
            if (enclosingFnOf.applyAsInt(ob) != targetDeclFn) {
                state.accum.escapedOuterDecls.add(ob);
            }
        }
        state.flow.recordStoredInActiveTry(value);
        for (int p = exp.params().nextSetBit(0); p >= 0; p = exp.params().nextSetBit(p + 1)) {
            markParamEscaped(state, p, "outer variable " + assignedName, atKey, port);
        }
        if (value.sourceBinding() != null && state.flow.heap.isOwnedShell(value)) {
            demoteToShared(state, value);
        }
    }

    static void recordTargetMutation(
            EffectFlowState state,
            ValueRef target,
            boolean targetIsErrorType,
            String reason,
            Object atKey,
            boolean shallow,
            EffectDiagnosticPort port) {
        recordTargetMutation(
                state, target, targetIsErrorType, reason, atKey, shallow, false, null, port);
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
        recordTargetMutation(
                state, target, targetIsErrorType, reason, atKey, shallow, writesRef, null, port);
    }

    static void recordTargetMutation(
            EffectFlowState state,
            ValueRef target,
            boolean targetIsErrorType,
            String reason,
            Object atKey,
            boolean shallow,
            boolean writesRef,
            Type targetType,
            EffectDiagnosticPort port) {
        recordTargetMutation(
                state,
                target,
                targetIsErrorType,
                reason,
                atKey,
                shallow,
                writesRef,
                targetType,
                false,
                port);
    }

    static void recordTargetMutation(
            EffectFlowState state,
            ValueRef target,
            boolean targetIsErrorType,
            String reason,
            Object atKey,
            boolean shallow,
            boolean writesRef,
            Type targetType,
            boolean skipThisFootprint,
            EffectDiagnosticPort port) {
        state.accum.stmtHasSideEffect = true;
        if (targetIsErrorType || target == null || target.moved()) {
            return;
        }
        if (state.activeParallelBranch != null && !state.activeThreadsafeCall) {
            ParallelEffectAnalyzer.onBranchTargetMutation(state, target, null, port);
        }
        port.checkNoLiveTensorBorrow(target, reason, atKey);
        port.checkCaseTargetMutation(target, reason, atKey, shallow);
        if (!state.flow.activeForIterables.isEmpty()) {
            boolean reported = false;
            boolean mayMutList = mayMutateArrayList(targetType, shallow);
            for (EffectFlowState.ActiveForLoop loop : state.flow.activeForIterables) {
                if (state.flow.heap.mayAlias(loop.iterableRef, target)) {
                    loop.mutated = true;
                    if (mayMutList) {
                        loop.listMutated = true;
                    }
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
        boolean capturedOuter = hasCapturedClassOuter(own, port);
        if (own.hasThis() || capturedOuter) {
            hitParamOrThis = true;
            if (writesRef) {
                state.accum.mutThisWritesRef = true;
            }
            if (own.hasThis()
                    && !state.flow.heap.isConfinedToEncapsulatedThis(
                            target.nodes(), shallow, port::isEncapsulatedPrivateField)) {
                state.accum.deepMutThis = true;
            } else if (!own.hasThis() && !shallow) {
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
            if (!state.flow.constructingSelf && !skipThisFootprint) {
                recordThisFootprintForNodes(state, target.nodes(), capturedOuter, true);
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
        if (hasNonCapturedOuter(own, port) || !hitParamOrThis) {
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
        markStoredIntoField(
                state,
                target,
                value,
                null,
                valueType,
                fieldName,
                encapsulatedThisField,
                atKey,
                port);
    }

    static void markStoredIntoField(
            EffectFlowState state,
            ValueRef target,
            ValueRef value,
            Capability valueCap,
            Type valueType,
            String fieldName,
            boolean encapsulatedThisField,
            Object atKey,
            EffectDiagnosticPort port) {
        boolean rhsFrozen =
                valueCap != null
                        && valueCap.guaranteesDeepImmutability()
                        && (value == null || state.flow.heap.captureOf(value) == null);
        if (value == null || value.isEmpty() || rhsFrozen) {
            // Strong update clearing the field when storing null, deeply immutable, or const shared
            // values (BIP101-D1).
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

    static void markStoredRef(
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
            if (!state.flow.constructingSelf) {
                if (escapeToExternal) {
                    recordThisFootprintForNodes(state, value.nodes(), false, false);
                }
                recordThisFootprintForNodes(state, value.nodes(), false, true);
            }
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

    /**
     * Pairwise branch value join ({@code BIP032} R8, §5.3 rule 11): joins branch capabilities while
     * letting deeply-immutable / {@code null} / {@code nothing} branches cross modes without
     * degrading the live branch's capability ({@code BIP053} §4.9). {@code joinedType} is the type
     * of the joined value (see {@link #joinedViewCap}).
     */
    static Capability joinBranchCap(
            Capability acc,
            Capability branchCap,
            Type branchType,
            Type joinedType,
            EffectDiagnosticPort port) {
        if (branchType == null || branchType == Type.NOTHING || branchType == Type.NULL) {
            return acc;
        }
        if (OpenCollectionCapRules.requiresConstBranchJoin(branchType, joinedType)) {
            Capability roCap =
                    (port.isDeeplyImmutable(branchType)
                                    || (branchCap != null
                                            && branchCap.guaranteesDeepImmutability()))
                            ? Capability.CONST_SHARED
                            : Capability.CONST_BORROWED;
            Capability cap = joinedViewCap(roCap, branchType, joinedType, port);
            return acc == null ? cap : Capability.join(acc, cap);
        }
        if (port.isDeeplyImmutable(branchType)) {
            return acc;
        }
        Capability cap = joinedViewCap(branchCap, branchType, joinedType, port);
        return acc == null ? cap : Capability.join(acc, cap);
    }

    /**
     * The capability of a branch seen at the type of the join. A join that weakens the elements of
     * a container to {@code borrowed} ({@code list of Blob} and {@code list of mut Blob} give
     * {@code list of borrowed Blob}) is a read-only view: writing through it could store a {@code
     * const shared} element in the {@code mut} container ({@code BIP032-I1}).
     */
    static Capability joinedViewCap(
            Capability cap, Type branchType, Type joinedType, EffectDiagnosticPort port) {
        return joinedType != null
                        && !joinedType.equals(branchType)
                        && hasBorrowedElements(joinedType, port)
                ? Capability.CONST_BORROWED
                : cap;
    }

    /** Whether {@code type} may be a mutable container of mutable {@code borrowed} elements. */
    private static boolean hasBorrowedElements(Type type, EffectDiagnosticPort port) {
        return switch (type) {
            case Type.Union union ->
                    union.members().stream().anyMatch(m -> hasBorrowedElements(m, port));
            case Type.Array array ->
                    array.elementCapability() == Capability.CONST_BORROWED
                            && !port.isDeeplyImmutable(array.element());
            case Type.Slice slice ->
                    slice.elementCapability() == Capability.CONST_BORROWED
                            && !port.isDeeplyImmutable(slice.element());
            case InstanceType instance ->
                    hasBorrowedArgument(
                            instance.typeArguments(), instance.typeArgCapabilities(), port);
            case JavaInstanceType java ->
                    hasBorrowedArgument(java.typeArguments(), java.typeArgCapabilities(), port);
            case Type.CoreCollection core ->
                    hasBorrowedArgument(core.typeArguments(), core.typeArgCapabilities(), port);
            default -> false;
        };
    }

    private static boolean hasBorrowedArgument(
            List<Type> arguments, List<Capability> capabilities, EffectDiagnosticPort port) {
        for (int i = 0; i < Math.min(arguments.size(), capabilities.size()); i++) {
            if (capabilities.get(i) == Capability.CONST_BORROWED
                    && !port.isDeeplyImmutable(arguments.get(i))) {
                return true;
            }
        }
        return false;
    }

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
        port.recordPrivateFieldEscape(value);
        state.symbolic.recordRefSink(checkHeap, value, CallContract.CallbackReturnSink.RETURNED);
        RootSummary exp = checkHeap.exposes(value);
        if (exp.hasExternalOrOuter()) {
            port.recordReturnedFrameLocals(value);
        }
        Set<NodeId> pinned = port.pinnedNodesAt(atKey);
        if (value.sourceBinding() == AliasHeapModel.ATTACHED_PROJECTION
                || !checkHeap.isDeeplyUnique(value, pinned)
                || !onlyConsumedUniqueParams(state, exp)) {
            state.accum.uniqueResult = false;
        } else if (isExplicitReturn
                && value.sourceBinding() != null
                && value.sourceBinding() != AliasHeapModel.ATTACHED_PROJECTION) {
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
            if (!state.flow.constructingSelf) {
                state.accum.markWholeThisRead();
            }
        }
        if (exp.hasExternalOrOuter() || own.hasExternalOrOuter()) {
            state.accum.returnExternal = true;
        }
    }

    /**
     * Checks and applies a capability transfer ({@code BIP053} §4.3.1, §4.5, §4.6, §5.3 rule 11)
     * from {@code srcRef}/{@code srcCap} into a slot expecting {@code dstCap}.
     */
    static boolean checkTransfer(
            EffectFlowState state,
            ValueRef srcRef,
            Capability srcCap,
            Capability dstCap,
            Type srcType,
            Type dstType,
            String targetDesc,
            Object siteKey,
            EffectDiagnosticPort port) {
        if (srcCap == null
                || dstCap == null
                || srcType == Type.ERROR
                || dstType == Type.ERROR
                || srcType == Type.NOTHING) {
            return true;
        }
        OpenCollectionCapRules.MissingMutConversion roConv =
                OpenCollectionCapRules.checkMutTransfer(srcType, dstCap, dstType);
        if (roConv != null) {
            port.report(roConv.formatConversionError(), siteKey);
            return false;
        }
        if (port.isDeeplyImmutable(srcType) || port.isDeeplyImmutable(dstType)) {
            return true;
        }
        boolean isTemporary = srcRef == null || srcRef.sourceBinding() == null;
        if (isImplicitSamAdaptation(srcType, dstType)) {
            srcCap = srcCap.isBorrowed() ? Capability.MUT_BORROWED : Capability.MUT_UNIQUE;
            isTemporary = true;
        }
        Capability.TransferKind kind =
                isTemporary
                        ? Capability.transfer(srcCap, dstCap)
                        : Capability.implicitTransfer(srcCap, dstCap);
        if (kind == null) {
            if (srcCap == Capability.MUT_UNIQUE && dstCap.isConst() && !dstCap.isBorrowed()) {
                port.report(
                        "Cannot freeze named binding without freeze(...): expected "
                                + dstCap.display()
                                + ", got "
                                + srcCap.display(),
                        siteKey);
            } else {
                port.report(
                        "Cannot transfer "
                                + srcCap.display()
                                + " to "
                                + dstCap.display()
                                + " ("
                                + targetDesc
                                + ")",
                        siteKey);
            }
            return false;
        }
        if (kind == Capability.TransferKind.MOVE || kind == Capability.TransferKind.FREEZE) {
            if (srcRef != null && !srcRef.isEmpty()) {
                BorrowLiveness.BorrowConflict borrowConflict =
                        BorrowLiveness.checkNotBorrowed(
                                state.flow.heap,
                                srcRef,
                                srcRef.sourceBinding(),
                                port.liveBindingsAt(siteKey),
                                state.flow.env,
                                state.flow.bindingCaps,
                                state.flow.inFlightOperands);
                if (borrowConflict != null) {
                    String who =
                            borrowConflict.inFlightOperand()
                                    ? "an in-flight expression operand"
                                    : port.bindingDisplayName(borrowConflict.conflictingBinding());
                    port.report(
                            "Cannot "
                                    + (kind == Capability.TransferKind.MOVE ? "move" : "freeze")
                                    + ": value is borrowed by "
                                    + who,
                            siteKey);
                    return false;
                }
                Set<NodeId> pinned = port.pinnedNodesAt(siteKey);
                if (!state.flow.heap.isDeeplyUnique(srcRef, pinned)) {
                    String reason = state.flow.heap.deepUniquenessFailureReason(srcRef, pinned);
                    port.report(
                            "Cannot "
                                    + (kind == Capability.TransferKind.MOVE
                                            ? "transfer to unique"
                                            : "freeze")
                                    + (reason != null
                                            ? ": " + reason
                                            : ": value is not deeply unique"),
                            siteKey);
                    return false;
                }
                if (kind == Capability.TransferKind.FREEZE) {
                    state.flow.heap = state.flow.heap.markFrozen(srcRef.nodes(), Set.of());
                }
            }
        }
        if (kind == Capability.TransferKind.DEMOTE
                || (kind == Capability.TransferKind.FREEZE && dstCap.isShared())) {
            if (srcRef != null && srcRef.sourceBinding() != null) {
                Capability demoted =
                        srcCap.isConst() ? Capability.CONST_SHARED : Capability.MUT_SHARED;
                state.flow.setBindingCap(srcRef.sourceBinding(), demoted);
                demoteToShared(state, srcRef);
            }
        } else if (kind == Capability.TransferKind.COPY
                && dstCap == Capability.MUT_SHARED
                && srcRef != null
                && state.flow.heap.isOwnedShell(srcRef)) {
            state.flow.heap =
                    state.flow.heap.demoteReachable(srcRef.nodes(), Ownership.LOCAL_FRESH);
        }
        return true;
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

    /**
     * Whether transferring {@code srcType} to {@code dstType} performs an implicit Java SAM
     * adaptation (allocating a fresh SAM wrapper around a Babble callable).
     */
    static boolean isImplicitSamAdaptation(Type srcType, Type dstType) {
        if (srcType == null || dstType == null) {
            return false;
        }
        Type s = Type.withoutNull(srcType);
        Type d = Type.withoutNull(dstType);
        if (!TypeAlgebra.mayContainBabbleCallable(s) || TypeAlgebra.mayContainBabbleCallable(d)) {
            return false;
        }
        return containsNonObjectJavaTarget(d);
    }

    private static boolean containsNonObjectJavaTarget(Type t) {
        if (t == null) {
            return false;
        }
        Type base = Type.withoutNull(t);
        if (base instanceof JavaInstanceType ji) {
            return ji.type() != Object.class;
        }
        if (base instanceof TypeVar tv) {
            return containsNonObjectJavaTarget(tv.bound());
        }
        if (base instanceof IntersectionType inter) {
            for (Type m : inter.members()) {
                if (containsNonObjectJavaTarget(m)) {
                    return true;
                }
            }
            return false;
        }
        if (base instanceof Type.Union u) {
            for (Type m : u.members()) {
                if (containsNonObjectJavaTarget(m)) {
                    return true;
                }
            }
            return false;
        }
        return false;
    }

    static Capability adaptSamBranchCap(Capability branchCap, Type branchType, Type targetType) {
        if (branchCap != null && isImplicitSamAdaptation(branchType, targetType)) {
            return branchCap.isBorrowed() ? Capability.MUT_BORROWED : Capability.MUT_UNIQUE;
        }
        return branchCap;
    }

    static boolean canInferMutMemberAssign(EffectFlowState state, ValueRef recvRef) {
        if (!state.config.inferMut() || recvRef == null || recvRef.nodes().isEmpty()) {
            return false;
        }
        RootSummary own = state.flow.heap.owners(recvRef.nodes(), true);
        if (own.hasExternalOrOuter() || !own.callbackReturns().isEmpty()) {
            return false;
        }
        if (own.hasThis()) {
            return true;
        }
        int pCount = state.config.paramCount();
        for (int p = own.params().nextSetBit(0); p >= 0; p = own.params().nextSetBit(p + 1)) {
            if (p < pCount) {
                return true;
            }
        }
        return false;
    }

    static Long tryEvalIntegerConstant(org.babblelang.analysis.typed.TypedExpr expr) {
        org.babblelang.analysis.typed.TypedExpr cur = CoreEffectAnalyzer.unwrapParens(expr);
        if (cur instanceof org.babblelang.analysis.typed.TypedExpr.Literal lit) {
            if (lit.kind() == org.babblelang.analysis.typed.TypedExpr.LiteralKind.INT
                    || lit.kind() == org.babblelang.analysis.typed.TypedExpr.LiteralKind.LONG
                    || lit.kind() == org.babblelang.analysis.typed.TypedExpr.LiteralKind.BYTE
                    || lit.kind() == org.babblelang.analysis.typed.TypedExpr.LiteralKind.SHORT) {
                if (lit.value() instanceof Number num) {
                    return num.longValue();
                }
            }
            return null;
        }
        if (cur instanceof org.babblelang.analysis.typed.TypedExpr.UnaryOp un
                && un.op() == org.babblelang.analysis.typed.TypedExpr.UnaryKind.NEGATE) {
            Long inner = tryEvalIntegerConstant(un.operand());
            return inner != null && inner != Long.MIN_VALUE ? -inner : null;
        }
        if (cur instanceof org.babblelang.analysis.typed.TypedExpr.UnaryOp un
                && un.op() == org.babblelang.analysis.typed.TypedExpr.UnaryKind.BIT_NOT) {
            Long inner = tryEvalIntegerConstant(un.operand());
            return inner != null ? ~inner : null;
        }
        return null;
    }

    static boolean isNonZeroIntegerConstant(org.babblelang.analysis.typed.TypedExpr expr) {
        Long v = tryEvalIntegerConstant(expr);
        if (v != null && v != 0L) {
            return true;
        }
        org.babblelang.analysis.model.IntBounds b =
                expr != null ? Type.effectiveIntBounds(expr.type()) : null;
        return b != null && b.isNonZero();
    }

    static boolean isPositiveIntegerConstant(org.babblelang.analysis.typed.TypedExpr expr) {
        Long v = tryEvalIntegerConstant(expr);
        if (v != null && v > 0L) {
            return true;
        }
        org.babblelang.analysis.model.IntBounds b =
                expr != null ? Type.effectiveIntBounds(expr.type()) : null;
        return b != null && b.isPositive();
    }

    static boolean isNonNegativeIntegerExpr(
            org.babblelang.analysis.typed.TypedExpr expr, Type effectiveType) {
        Long v = tryEvalIntegerConstant(expr);
        if (v != null && v >= 0L) {
            return true;
        }
        org.babblelang.analysis.model.IntBounds b =
                effectiveType != null ? Type.effectiveIntBounds(effectiveType) : null;
        if (b == null && expr != null) {
            b = Type.effectiveIntBounds(expr.type());
        }
        return b != null && b.isNonNegative();
    }

    static boolean mayMutateArrayList(Type targetType, boolean shallow) {
        if (!shallow || targetType == null) {
            return true;
        }
        Type u = Type.withoutNull(targetType);
        if (u instanceof InstanceType || u instanceof Type.Array) {
            return false;
        }
        if (u instanceof JavaInstanceType ji) {
            Class<?> c = ji.type();
            if (!c.isInterface()) {
                return c.isAssignableFrom(java.util.ArrayList.class)
                        || java.util.ArrayList.class.isAssignableFrom(c);
            }
        }
        return true;
    }
}
