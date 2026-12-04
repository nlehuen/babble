package org.babblelang.analysis;

import java.util.BitSet;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.babblelang.analysis.model.Type;

/**
 * AST-free, reflection-free abstract ownership, mutation, escape, and branch-join transitions over
 * {@link EffectFlowState} and {@link Reachability.Origin} ({@code BIP052-D5}, {@code BIP052-I1}).
 *
 * <p>Unifies {@code StoredValueEscapes}, {@code BranchValueJoins}, and the escape/mutation/move
 * transitions formerly embedded in {@link EffectBodyWalker} so they can be verified algebraically
 * in unit/property tests without an AST.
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
            Reachability.Origin orig, Type type, EffectDiagnosticPort port) {
        return orig == Reachability.Origin.IMMUTABLE
                || port.isDeeplyImmutable(type)
                || (orig.unique && orig.uniqueOwner == null);
    }

    /**
     * Records a read of mutable state from {@code orig} (BIP019 §4.1): deterministic if frozen,
     * deeply immutable, or exclusively owned; composed into {@code readParams}/{@code readsThis}
     * when reached via a parameter or {@code this}; volatile where provenance runs out.
     */
    static void recordTargetRead(
            EffectFlowState state,
            Reachability.Origin orig,
            Type targetType,
            EffectDiagnosticPort port) {
        if (targetType == Type.ERROR || targetType == Type.NOTHING || targetType == Type.NULL) {
            return;
        }
        if (containsFrozen(targetType) || port.isDeeplyImmutable(targetType)) {
            return;
        }
        if (orig == null || orig == Reachability.Origin.IMMUTABLE) {
            return;
        }
        if (orig.owned() && !orig.external && orig.params.isEmpty() && !orig.aliasesThis) {
            return;
        }
        for (int p = orig.params.nextSetBit(0); p >= 0; p = orig.params.nextSetBit(p + 1)) {
            if (p < state.accum.readParams.length) {
                state.accum.readParams[p] = true;
            }
        }
        if (orig.aliasesThis && !state.flow.constructingSelf) {
            state.accum.readsThis = true;
        }
        if (orig.external) {
            state.accum.deterministic = false;
        }
    }

    static void demoteUniqueOwner(
            EffectFlowState state, Object ownerKey, Reachability.Origin taint) {
        if (ownerKey != null) {
            Reachability.Origin cur = state.flow.env.get(ownerKey);
            if (cur != null && cur.owned()) {
                state.flow.env.put(ownerKey, cur.demoteAlias(taint));
            }
        }
    }

    static void dropUniqueKeepFresh(EffectFlowState state, Object ownerKey) {
        if (ownerKey != null) {
            Reachability.Origin cur = state.flow.env.get(ownerKey);
            if (cur != null && cur.unique) {
                state.flow.env.put(ownerKey, cur.dropUniqueKeepFresh());
            }
        }
    }

    static void absorbElementIntoLocalContainer(
            EffectFlowState state, Object ownerKey, Reachability.Origin taint) {
        if (ownerKey != null) {
            Reachability.Origin cur = state.flow.env.get(ownerKey);
            if (cur != null
                    && cur.owned()
                    && !cur.external
                    && !cur.aliasesThis
                    && cur.params.isEmpty()) {
                state.flow.env.put(ownerKey, cur.absorbElement(taint));
            }
        }
    }

    static void absorbFieldIntoLocalContainer(
            EffectFlowState state, Object ownerKey, String fieldName, Reachability.Origin taint) {
        if (ownerKey != null) {
            Reachability.Origin cur = state.flow.env.get(ownerKey);
            if (cur != null
                    && cur.owned()
                    && !cur.external
                    && !cur.aliasesThis
                    && cur.params.isEmpty()) {
                state.flow.env.put(ownerKey, cur.absorbField(fieldName, taint));
            }
        }
    }

    static Reachability.Origin withLocalAliasKey(
            Reachability.Origin base, Object localKey, Type type, EffectDiagnosticPort port) {
        if (port.isDeeplyImmutable(type) && base.capture == null) {
            return Reachability.Origin.IMMUTABLE;
        }
        Set<Object> keys = new HashSet<>(base.directKeys);
        keys.add(localKey);
        Set<Reachability.PathKey> nextPaths =
                base.paths.isEmpty()
                        ? Set.of(new Reachability.PathKey(localKey, List.of()))
                        : base.paths;
        return new Reachability.Origin(
                (BitSet) base.params.clone(),
                base.aliasesThis,
                base.external,
                false,
                null,
                false,
                null,
                Set.copyOf(keys),
                nextPaths,
                base.elementPaths,
                base.fieldPaths,
                base.capture);
    }

    static Reachability.Origin bindLocalOrigin(
            EffectFlowState state,
            Object declKey,
            Reachability.Origin rhs,
            Type localType,
            EffectDiagnosticPort port) {
        if (port.isDeeplyImmutable(localType) && rhs.capture == null) {
            return Reachability.Origin.IMMUTABLE;
        }
        if (touchesReadOnlyNarrowed(state, rhs)) {
            state.flow.readOnlyNarrowedKeys.add(declKey);
        }
        if (rhs.unique && rhs.uniqueOwner == null) {
            return Reachability.Origin.ofUnique(declKey, declKey, false).withCapture(rhs.capture);
        }
        if (rhs.localFresh() && rhs.uniqueOwner == null) {
            return new Reachability.Origin(
                    (BitSet) rhs.params.clone(),
                    rhs.aliasesThis,
                    rhs.external,
                    false,
                    rhs.elements(),
                    false,
                    declKey,
                    Set.of(declKey),
                    Set.of(new Reachability.PathKey(declKey, List.of())),
                    rhs.elementPaths,
                    rhs.fieldPaths,
                    rhs.capture);
        }
        if (rhs.owned() && rhs.uniqueOwner != null) {
            // Aliasing a live unique/localFresh local without move(...) drops uniqueness while
            // preserving provenance.
            demoteUniqueOwner(state, rhs.uniqueOwner, Reachability.Origin.IMMUTABLE);
            return withLocalAliasKey(
                    rhs.demoteAlias(Reachability.Origin.IMMUTABLE), declKey, localType, port);
        }
        return withLocalAliasKey(rhs, declKey, localType, port);
    }

    static boolean touchesReadOnlyNarrowed(EffectFlowState state, Reachability.Origin origin) {
        if (origin == null || state.flow.readOnlyNarrowedKeys.isEmpty()) {
            return false;
        }
        for (Object k : origin.directKeys) {
            if (state.flow.readOnlyNarrowedKeys.contains(k)) {
                return true;
            }
        }
        for (Reachability.PathKey pk : origin.paths) {
            if (state.flow.readOnlyNarrowedKeys.contains(pk.root())) {
                return true;
            }
        }
        return false;
    }

    static boolean mayOverlapIteratedCollection(
            Reachability.Origin iterOrig, Reachability.Origin target) {
        if (iterOrig == null || target == null) {
            return false;
        }
        for (Object k : target.directKeys) {
            if (iterOrig.directKeys.contains(k)) {
                return true;
            }
        }
        if (target.owned() && !target.external && target.params.isEmpty() && !target.aliasesThis) {
            return false;
        }
        if (iterOrig.owned()
                && !iterOrig.external
                && iterOrig.params.isEmpty()
                && !iterOrig.aliasesThis) {
            return false;
        }
        return iterOrig.params.intersects(target.params)
                || (iterOrig.aliasesThis && target.aliasesThis)
                || (iterOrig.external && target.external);
    }

    static void recordTargetMutation(
            EffectFlowState state,
            Reachability.Origin target,
            boolean targetIsErrorType,
            String reason,
            Object atKey,
            boolean shallow,
            EffectDiagnosticPort port) {
        state.accum.stmtHasSideEffect = true;
        if (targetIsErrorType || target.moved) {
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
                if (mayOverlapIteratedCollection(loop.iterableOrigin, target)) {
                    loop.mutated = true;
                }
                if (!reported
                        && state.config.constrainedPureOrHermetic()
                        && !target.directKeys.isEmpty()) {
                    for (Object k : target.directKeys) {
                        if (loop.iterableOrigin.directKeys.contains(k)) {
                            port.report("Cannot mutate collection while iterating over it", atKey);
                            reported = true;
                            break;
                        }
                    }
                }
            }
        }
        // In BIP007-I2 & BIP016-D9, shallow mutation of a fresh local container (or any mutation of
        // a unique local/param) stays confined (hermetic/pure) without tainting stored elements.
        if ((target.unique || (target.localFresh() && shallow))
                && !target.external
                && target.params.isEmpty()
                && !target.aliasesThis) {
            return;
        }
        Reachability.Origin effectiveTarget =
                (!shallow && target.hasElementTaint()) ? target.flattenElements() : target;
        recordMutatedOuterKeys(state, effectiveTarget, shallow);
        boolean hitParamOrThis = false;
        if (effectiveTarget.aliasesThis) {
            hitParamOrThis = true;
            if (!shallow
                    || (!effectiveTarget.directKeys.contains(Reachability.THIS_KEY)
                            && !isEncapsulatedPrivateFieldTarget(effectiveTarget, port))) {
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
        for (int p = effectiveTarget.params.nextSetBit(0);
                p >= 0;
                p = effectiveTarget.params.nextSetBit(p + 1)) {
            if (p >= pCount) {
                continue; // a captured callback (pseudo-parameter): outer state
            }
            hitParamOrThis = true;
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
        if (effectiveTarget.external || !hitParamOrThis) {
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

    private static boolean isEncapsulatedPrivateFieldTarget(
            Reachability.Origin target, EffectDiagnosticPort port) {
        if (target.external || !target.params.isEmpty() || target.paths.isEmpty()) {
            return false;
        }
        for (Reachability.PathKey pk : target.paths) {
            if (pk.root() != Reachability.THIS_KEY
                    || pk.segments().size() != 1
                    || pk.truncated()
                    || !port.isEncapsulatedPrivateField(pk.segments().get(0))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Taints every frame local {@code value} reaches with {@code target}'s provenance, when {@code
     * value} is stored into {@code target} whose provenance is a parameter, {@code this} or
     * external state (replaces {@code StoredValueEscapes}, {@code BIP032} round 10).
     */
    static void taintReachableLocals(
            EffectFlowState state, Reachability.Origin value, Reachability.Origin target) {
        if (value == null
                || value == Reachability.Origin.IMMUTABLE
                || target == null
                || target == Reachability.Origin.IMMUTABLE
                || (target.params.isEmpty() && !target.aliasesThis && !target.external)) {
            return;
        }
        Set<Object> roots = new HashSet<>(value.directKeys);
        for (Reachability.PathKey pk : value.allReachablePaths()) {
            roots.add(pk.root());
        }
        for (Object root : roots) {
            if (root != null && !state.config.paramIndex().containsKey(root)) {
                Reachability.Origin cur = state.flow.env.get(root);
                if (cur != null
                        && cur != Reachability.Origin.IMMUTABLE
                        && cur != Reachability.Origin.MOVED
                        && cur.params.isEmpty()
                        && !cur.aliasesThis
                        && !cur.external) {
                    state.flow.env.put(root, cur.demoteAlias(target));
                }
            }
        }
    }

    static void markStoredIntoTarget(
            EffectFlowState state,
            Reachability.Origin target,
            Reachability.Origin value,
            Type valueType,
            String fieldName,
            Object atKey,
            EffectDiagnosticPort port) {
        if (value == Reachability.Origin.IMMUTABLE) {
            return;
        }
        if (touchesReadOnlyNarrowed(state, value)) {
            port.report(
                    "Type error: cannot escape erased narrowed value via field ." + fieldName,
                    atKey);
        }
        if (target.owned() && !target.external && target.params.isEmpty() && !target.aliasesThis) {
            if (!isUnattachedUniqueOrImmutable(value, valueType, port)) {
                String absorbField =
                        target.directKeys.isEmpty() ? Reachability.ANY_FIELD : fieldName;
                absorbFieldIntoLocalContainer(state, target.uniqueOwner, absorbField, value);
                if (value.owned() && value.uniqueOwner != null) {
                    demoteUniqueOwner(state, value.uniqueOwner, Reachability.Origin.IMMUTABLE);
                }
            }
            return;
        }
        recordCallbackReturnStoreSink(state, target, value);
        if (fieldName != null && !isUnattachedUniqueOrImmutable(value, valueType, port)) {
            if (!target.directKeys.isEmpty()) {
                for (Object key : target.directKeys) {
                    Reachability.Origin cur = state.flow.env.get(key);
                    if (cur != null) {
                        state.flow.env.put(key, cur.withFieldPaths(fieldName, value));
                    }
                }
            } else {
                for (Reachability.PathKey pk : target.paths) {
                    Reachability.Origin cur = state.flow.env.get(pk.root());
                    if (cur != null) {
                        state.flow.env.put(
                                pk.root(), cur.withFieldPaths(Reachability.ANY_FIELD, value));
                    }
                }
            }
        }
        if (state.flow.constructingSelf
                && target.aliasesThis
                && target.params.isEmpty()
                && !target.external) {
            Reachability.Origin flat = value.flattenElements();
            state.accum.ctorStoredParams.or(flat.params);
            if (value.owned() && value.uniqueOwner != null) {
                demoteUniqueOwner(state, value.uniqueOwner, Reachability.Origin.IMMUTABLE);
            }
            return;
        }
        if (value.owned() && value.uniqueOwner != null) {
            demoteUniqueOwner(state, value.uniqueOwner, target);
        }
        taintReachableLocals(state, value, target);
        boolean storingIntoSelfThis =
                target.aliasesThis && target.params.isEmpty() && !target.external;
        markStoredOrigin(
                state, value, "field ." + fieldName, atKey, storingIntoSelfThis, false, port);
    }

    static boolean recordCallbackReturnStoreSink(
            EffectFlowState state, Reachability.Origin target, Reachability.Origin value) {
        if (state.symbolic.callbackReturnKeys.isEmpty()
                || value == null
                || value == Reachability.Origin.IMMUTABLE) {
            return false;
        }
        if (target != null
                && target.owned()
                && !target.external
                && target.params.isEmpty()
                && !target.aliasesThis) {
            return false;
        }
        CallContract.CallbackReturnSink sink = null;
        if (target != null) {
            if (target.aliasesThis) {
                sink =
                        CallContract.CallbackReturnSink.join(
                                sink, CallContract.CallbackReturnSink.STORED_INTO_RECEIVER);
            }
            if (!target.params.isEmpty()) {
                sink =
                        CallContract.CallbackReturnSink.join(
                                sink,
                                new CallContract.CallbackReturnSink.StoredIntoParams(
                                        (BitSet) target.params.clone()));
            }
            if (target.external) {
                sink =
                        CallContract.CallbackReturnSink.join(
                                sink, CallContract.CallbackReturnSink.ESCAPED);
            }
        }
        if (sink == null) {
            sink = CallContract.CallbackReturnSink.ESCAPED;
        }
        return state.symbolic.recordOriginSink(value, sink);
    }

    static void markStoredOrigin(
            EffectFlowState state,
            Reachability.Origin value,
            String destination,
            Object atKey,
            boolean ignoreThis,
            EffectDiagnosticPort port) {
        markStoredOrigin(state, value, destination, atKey, ignoreThis, true, port);
    }

    static void markStoredOrigin(
            EffectFlowState state,
            Reachability.Origin value,
            String destination,
            Object atKey,
            boolean ignoreThis,
            boolean recordCallbackEscape,
            EffectDiagnosticPort port) {
        if (value == Reachability.Origin.IMMUTABLE) {
            return;
        }
        if (touchesReadOnlyNarrowed(state, value)) {
            port.report(
                    "Type error: cannot escape erased narrowed value via " + destination, atKey);
        }
        port.recordPrivateFieldEscape(value);
        if (recordCallbackEscape) {
            state.symbolic.recordOriginSink(value, CallContract.CallbackReturnSink.ESCAPED);
        }
        Reachability.Origin flat = value.flattenElements();
        recordEscapedOuterKeys(state, flat);
        state.flow.recordStoredInActiveTry(flat);
        if (flat.aliasesThis && !ignoreThis) {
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
        for (int p = flat.params.nextSetBit(0); p >= 0; p = flat.params.nextSetBit(p + 1)) {
            markParamEscaped(state, p, destination, atKey, port);
        }
    }

    private static void recordMutatedOuterKeys(
            EffectFlowState state, Reachability.Origin orig, boolean shallow) {
        if (orig == null || orig == Reachability.Origin.IMMUTABLE) {
            return;
        }
        for (Object k : orig.directKeys) {
            if (isOuterKey(state, k)) {
                state.accum.mutatedOuterDecls.merge(k, shallow, (a, b) -> a && b);
            }
        }
        for (Reachability.PathKey pk : orig.allReachablePaths()) {
            if (pk.root() != null && isOuterKey(state, pk.root())) {
                state.accum.mutatedOuterDecls.merge(pk.root(), shallow, (a, b) -> a && b);
            }
        }
    }

    private static void recordEscapedOuterKeys(EffectFlowState state, Reachability.Origin orig) {
        if (orig == null || orig == Reachability.Origin.IMMUTABLE) {
            return;
        }
        for (Object k : orig.directKeys) {
            if (isOuterKey(state, k)) {
                state.accum.escapedOuterDecls.add(k);
            }
        }
        for (Reachability.PathKey pk : orig.allReachablePaths()) {
            if (pk.root() != null && isOuterKey(state, pk.root())) {
                state.accum.escapedOuterDecls.add(pk.root());
            }
        }
    }

    private static boolean isOuterKey(EffectFlowState state, Object key) {
        return key != null
                && key != Reachability.THIS_KEY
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

    /** Pairwise branch value join (replaces {@code BranchValueJoins.join}, {@code BIP032} R8). */
    static Reachability.Origin joinBranchValues(
            EffectFlowState state, Reachability.Origin a, Reachability.Origin b) {
        return settleBranchValues(state, List.of(a, b), a.join(b));
    }

    static Reachability.Origin settleBranchValues(
            EffectFlowState state, List<Reachability.Origin> parts, Reachability.Origin joined) {
        boolean dropped = false;
        for (Reachability.Origin part : parts) {
            if (part != null
                    && part.owned()
                    && part.uniqueOwner != null
                    && !Objects.equals(part.uniqueOwner, joined.uniqueOwner)) {
                demoteUniqueOwner(state, part.uniqueOwner, Reachability.Origin.IMMUTABLE);
                dropped = true;
            }
        }
        if (!dropped || !joined.owned()) {
            return joined;
        }
        Reachability.Origin demoted = joined.demoteAlias(Reachability.Origin.IMMUTABLE);
        if (joined.unique) {
            state.flow.uniqueBranchJoins.put(demoted, joined);
        }
        return demoted;
    }

    static Reachability.Origin atReturn(EffectFlowState state, Reachability.Origin value) {
        Reachability.Origin unique = state.flow.uniqueBranchJoins.get(value);
        return unique != null ? unique : value;
    }

    static void recordReturnOrigin(
            EffectFlowState state,
            Reachability.Origin value,
            boolean isExplicitReturn,
            Object atKey,
            EffectDiagnosticPort port) {
        Reachability.Origin retOrigin = atReturn(state, value);
        if (retOrigin == Reachability.Origin.IMMUTABLE) {
            return;
        }
        if (touchesReadOnlyNarrowed(state, retOrigin)) {
            port.report("Type error: cannot escape erased narrowed value via return", atKey);
        }
        port.recordPrivateFieldEscape(retOrigin);
        state.symbolic.recordOriginSink(retOrigin, CallContract.CallbackReturnSink.RETURNED);
        Reachability.Origin flat = retOrigin.flattenElements();
        if (flat.external) {
            port.recordReturnedFrameLocals(retOrigin);
        }
        if (!retOrigin.unique || !flat.params.isEmpty() || flat.aliasesThis || flat.external) {
            state.accum.uniqueResult = false;
        } else if (isExplicitReturn && retOrigin.uniqueOwner != null) {
            state.flow.env.put(retOrigin.uniqueOwner, Reachability.Origin.MOVED);
        }
        int pCount = state.config.paramCount();
        if (!state.config.inferMut()) {
            for (int p = flat.params.nextSetBit(0); p >= 0; p = flat.params.nextSetBit(p + 1)) {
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
        BitSet returned = flat.params;
        if (returned.length() > pCount) {
            returned = (BitSet) returned.clone();
            returned.clear(pCount, returned.length());
        }
        state.accum.returnParams.or(returned);
        if (flat.aliasesThis) {
            state.accum.returnThis = true;
        }
        if (flat.external) {
            state.accum.returnExternal = true;
        }
    }
}
