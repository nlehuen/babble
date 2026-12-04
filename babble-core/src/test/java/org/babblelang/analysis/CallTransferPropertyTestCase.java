package org.babblelang.analysis;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.Type;
import org.babblelang.effects.Effect;
import org.junit.jupiter.api.Test;

/**
 * Direct algebraic Tier-3 property tests verifying Soundness Laws L1–L6 over {@link CallContract},
 * {@link CallTransfer}, {@link EffectFlowState}, and {@link EffectEscapeRules} without an AST or
 * Java reflection ({@code BIP052-D10}, {@code BIP052-I2}).
 */
class CallTransferPropertyTestCase {

    private static final Type MUTABLE_BOX = new Type.JavaInstance(ArrayList.class, List.of());
    private static final Type FROZEN_BOX = Type.frozen(MUTABLE_BOX);

    private static final EffectSet PURE =
            EffectSet.ofInferred(
                    EnumSet.of(Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC, Effect.NOTHROW),
                    false,
                    true,
                    false,
                    true);

    private static final EffectSet MUT_PURE =
            EffectSet.ofInferred(
                    EnumSet.of(Effect.HERMETIC, Effect.DETERMINISTIC, Effect.NOTHROW),
                    true,
                    true,
                    false,
                    true);

    private static final EffectSet THROWING_PURE =
            EffectSet.ofInferred(
                    EnumSet.of(Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC),
                    false,
                    true,
                    false,
                    true);

    private static final class RecordingPort implements EffectDiagnosticPort {
        final List<String> diagnostics = new ArrayList<>();

        @Override
        public void report(String message, Object siteKey) {
            diagnostics.add(message);
        }

        @Override
        public boolean isDeeplyImmutable(Type type) {
            return Type.isCoreScalar(type)
                    || type instanceof Type.Frozen
                    || type == Type.NULL
                    || type == Type.NOTHING;
        }
    }

    private static EffectFlowState freshState(int paramCount, boolean inferMut) {
        List<Object> keys = new ArrayList<>(paramCount);
        Map<Object, Integer> pIdx = new java.util.IdentityHashMap<>();
        String[] names = new String[paramCount];
        boolean[] muts = new boolean[paramCount];
        boolean[] borrows = new boolean[paramCount];
        boolean[] uniques = new boolean[paramCount];
        for (int i = 0; i < paramCount; i++) {
            Object k = new Object();
            keys.add(k);
            pIdx.put(k, i);
            names[i] = "p" + i;
            borrows[i] = true;
        }
        EffectFlowState.CallableConfig cfg =
                new EffectFlowState.CallableConfig(
                        new Object(),
                        keys,
                        pIdx,
                        names,
                        new boolean[paramCount],
                        new boolean[paramCount],
                        new boolean[paramCount],
                        inferMut,
                        true,
                        true,
                        false,
                        false,
                        false,
                        !inferMut,
                        Set.of(),
                        Map.of(),
                        Map.of(),
                        Set.of(),
                        Set.of(),
                        false,
                        true,
                        false);
        return new EffectFlowState(cfg, muts, borrows, uniques, false, true, true);
    }

    /** Law L1: SlotMode.join is commutative, associative, idempotent, and bounded by UNKNOWN. */
    @Test
    void lawL1_slotModeSemilattice() {
        List<CallContract.SlotMode> all = new ArrayList<>();
        for (boolean m : new boolean[] {false, true}) {
            for (boolean s : new boolean[] {false, true}) {
                for (boolean b : new boolean[] {false, true}) {
                    for (boolean u : new boolean[] {false, true}) {
                        for (boolean r : new boolean[] {false, true}) {
                            all.add(new CallContract.SlotMode(m, s, b, u, r));
                        }
                    }
                }
            }
        }
        for (CallContract.SlotMode a : all) {
            assertEquals(a, a.join(a), "idempotent: " + a);
            if (!a.unique()) {
                assertEquals(
                        CallContract.SlotMode.UNKNOWN,
                        a.join(CallContract.SlotMode.UNKNOWN),
                        "non-unique slot subsumed by UNKNOWN: " + a);
            }
            for (CallContract.SlotMode b : all) {
                assertEquals(a.join(b), b.join(a), "commutative: " + a + " vs " + b);
                assertEquals(a.join(b), a.join(a.join(b)));
                assertEquals(a.join(b), b.join(a.join(b)));
                for (CallContract.SlotMode c : all) {
                    assertEquals(
                            a.join(b).join(c),
                            a.join(b.join(c)),
                            "associative: " + a + ", " + b + ", " + c);
                }
            }
        }
    }

    /** Law L1: CaptureInfo.join is commutative, associative, idempotent; widen has <= 3 slots. */
    @Test
    void lawL1_captureInfoSemilatticeAndBoundedWiden() {
        Object k1 = new Object();
        Object k2 = new Object();
        Object k3 = new Object();
        Object k4 = new Object();
        Reachability.Origin o1 = Reachability.Origin.ofParam(0, k1, false);
        Reachability.Origin o2 = Reachability.Origin.ofParam(1, k2, false);
        Reachability.Origin o3 = Reachability.Origin.ofParam(2, k3, false);
        Reachability.Origin o4 = Reachability.Origin.ofParam(3, k4, false);

        Reachability.CaptureInfo c1 =
                Reachability.CaptureInfo.of(
                        List.of(
                                new Reachability.CapturedSlot(o1, false, false, false),
                                new Reachability.CapturedSlot(o2, true, true, false)),
                        Set.of(k1),
                        Set.of());
        Reachability.CaptureInfo c2 =
                Reachability.CaptureInfo.of(
                        List.of(
                                new Reachability.CapturedSlot(o2, true, false, true),
                                new Reachability.CapturedSlot(o3, true, true, false)),
                        Set.of(),
                        Set.of(k2));
        Reachability.CaptureInfo c3 =
                Reachability.CaptureInfo.of(
                        List.of(
                                new Reachability.CapturedSlot(o1, true, true, false),
                                new Reachability.CapturedSlot(o4, false, false, false)),
                        Set.of(k3),
                        Set.of(k4));

        assertEquals(c1, Reachability.CaptureInfo.join(c1, c1));
        assertEquals(Reachability.CaptureInfo.join(c1, c2), Reachability.CaptureInfo.join(c2, c1));
        assertEquals(
                Reachability.CaptureInfo.join(Reachability.CaptureInfo.join(c1, c2), c3),
                Reachability.CaptureInfo.join(c1, Reachability.CaptureInfo.join(c2, c3)));

        Reachability.CaptureInfo widened =
                Reachability.CaptureInfo.widen(Reachability.CaptureInfo.widen(c1, c2), c3);
        assertTrue(widened.slots().size() <= 3, "widen collapses into <= 3 buckets: " + widened);
    }

    /** Law L2: Monotonicity — weakening a contract never hides effects, escapes, or diagnostics. */
    @Test
    void lawL2_transferMonotonicity() {
        CallContract weak =
                new CallContract(
                        PURE,
                        false,
                        false,
                        false,
                        false,
                        Set.of(),
                        Set.of(),
                        null,
                        new CallContract.SlotMode[] {CallContract.SlotMode.CONST_BORROW},
                        false,
                        List.of(),
                        CallContract.ReturnRecipe.IMMUTABLE,
                        false);
        CallContract strong = CallContract.unknown(false, 1);
        EffectLatticePropertyTestCase.assertContractsEqual(strong, weak.join(strong));

        EffectFlowState sWeak = freshState(1, true);
        RecordingPort pWeak = new RecordingPort();
        Reachability.Origin arg =
                Reachability.Origin.ofParam(0, sWeak.config.paramKeys().get(0), false);
        CallTransfer.CallSiteInput inWeak =
                CallTransfer.CallSiteInput.receiverless(
                        new Object(),
                        "f",
                        MUTABLE_BOX,
                        Reachability.Origin.IMMUTABLE,
                        List.of(
                                CallTransfer.CallArg.simple(
                                        0, "p0", "p0", new Object(), MUTABLE_BOX, arg)));
        CallTransfer.apply(weak, inWeak, sWeak, pWeak);

        EffectFlowState sStrong = freshState(1, true);
        RecordingPort pStrong = new RecordingPort();
        Reachability.Origin arg2 =
                Reachability.Origin.ofParam(0, sStrong.config.paramKeys().get(0), false);
        CallTransfer.CallSiteInput inStrong =
                CallTransfer.CallSiteInput.receiverless(
                        new Object(),
                        "f",
                        MUTABLE_BOX,
                        Reachability.Origin.IMMUTABLE,
                        List.of(
                                CallTransfer.CallArg.simple(
                                        0, "p0", "p0", new Object(), MUTABLE_BOX, arg2)));
        CallTransfer.apply(strong, inStrong, sStrong, pStrong);

        // Strong (UNKNOWN) loses hermetic/deterministic/nothrow, mutates p0, and escapes p0.
        assertTrue(sWeak.accum.hermetic && !sStrong.accum.hermetic);
        assertTrue(sWeak.accum.borrowParams[0] && !sStrong.accum.borrowParams[0]);
        assertFalse(sWeak.accum.mutParams[0]);
        assertTrue(sStrong.accum.mutParams[0]);
    }

    /** Law L3: Any slot with !allowsFrozen() always rejects a frozen argument/receiver/capture. */
    @Test
    void lawL3_frozenDeepImmutability() {
        List<CallContract.SlotMode> forbidden =
                List.of(
                        CallContract.SlotMode.MUT_BORROW,
                        CallContract.SlotMode.SHALLOW_MUT,
                        CallContract.SlotMode.UNIQUE_CONSUME,
                        CallContract.SlotMode.SHARED_READ,
                        CallContract.SlotMode.UNKNOWN);
        for (CallContract.SlotMode mode : forbidden) {
            assertFalse(mode.allowsFrozen(), "expected !allowsFrozen for " + mode);
            CallContract contract =
                    new CallContract(
                            PURE,
                            false,
                            false,
                            false,
                            true,
                            Set.of(),
                            Set.of(),
                            null,
                            new CallContract.SlotMode[] {mode},
                            false,
                            List.of(),
                            CallContract.ReturnRecipe.IMMUTABLE,
                            false);
            EffectFlowState state = freshState(1, false);
            RecordingPort port = new RecordingPort();
            Reachability.Origin arg =
                    Reachability.Origin.ofParam(0, state.config.paramKeys().get(0), false);
            CallTransfer.CallSiteInput input =
                    CallTransfer.CallSiteInput.receiverless(
                            new Object(),
                            "g",
                            Type.INT,
                            Reachability.Origin.IMMUTABLE,
                            List.of(
                                    CallTransfer.CallArg.simple(
                                            0, "p0", "p0", new Object(), FROZEN_BOX, arg)));
            CallTransfer.apply(contract, input, state, port);
            assertFalse(
                    port.diagnostics.isEmpty(),
                    "frozen value must be rejected for slot mode " + mode);
        }

        // Frozen captured slot on mut bound method must also be rejected in Step 1.
        Object k = new Object();
        Reachability.Origin capTarget = Reachability.Origin.ofParam(0, k, false);
        Reachability.CaptureInfo cap =
                Reachability.CaptureInfo.of(
                        List.of(new Reachability.CapturedSlot(capTarget, true, false, true)),
                        Set.of(),
                        Set.of());
        Reachability.Origin callee = Reachability.Origin.IMMUTABLE.withCapture(cap);
        EffectFlowState state = freshState(1, true);
        RecordingPort port = new RecordingPort();
        CallContract contract =
                new CallContract(
                        MUT_PURE,
                        false,
                        false,
                        false,
                        false,
                        Set.of(),
                        Set.of(),
                        CallContract.SlotMode.MUT_BORROW,
                        new CallContract.SlotMode[0],
                        false,
                        List.of(),
                        CallContract.ReturnRecipe.IMMUTABLE,
                        false);
        CallTransfer.apply(
                contract,
                CallTransfer.CallSiteInput.receiverless(
                        new Object(), "f", Type.INT, callee, List.of()),
                state,
                port);
        assertTrue(
                port.diagnostics.stream().anyMatch(d -> d.contains("frozen")),
                "Expected frozen diagnostic on mut capture, got: " + port.diagnostics);
    }

    /** Law L4: Unified exclusivity catches aliasing across receiver, args, and CaptureInfo. */
    @Test
    void lawL4_unifiedExclusivityAcrossReceiverArgsAndCaptures() {
        EffectFlowState state = freshState(1, true);
        RecordingPort port = new RecordingPort();
        Object k = state.config.paramKeys().get(0);
        Reachability.Origin box = Reachability.Origin.ofParam(0, k, false);

        // Case 1: callee captures `mut box`, and `box` is also passed as an argument (`f(box)`).
        Reachability.CaptureInfo cap =
                Reachability.CaptureInfo.of(
                        List.of(new Reachability.CapturedSlot(box, true, false, false)),
                        Set.of(),
                        Set.of());
        Reachability.Origin callee = Reachability.Origin.IMMUTABLE.withCapture(cap);
        CallContract c =
                new CallContract(
                        PURE,
                        false,
                        false,
                        false,
                        false,
                        Set.of(),
                        Set.of(),
                        null,
                        new CallContract.SlotMode[] {CallContract.SlotMode.CONST_BORROW},
                        false,
                        List.of(),
                        CallContract.ReturnRecipe.IMMUTABLE,
                        false);
        CallTransfer.apply(
                c,
                CallTransfer.CallSiteInput.receiverless(
                        new Object(),
                        "f",
                        Type.INT,
                        callee,
                        List.of(
                                CallTransfer.CallArg.simple(
                                        0, "x", "box", new Object(), MUTABLE_BOX, box))),
                state,
                port);
        assertTrue(
                port.diagnostics.stream().anyMatch(d -> d.startsWith("Exclusivity error")),
                "Expected exclusivity error for f(box) where f captures mut box: "
                        + port.diagnostics);
    }

    /** Law L5 & L8: Unique consumption sets MOVED and snapshots active TryFrame unwindEnv. */
    @Test
    void lawL5AndL8_uniqueConsumptionAndTryUnwind() {
        EffectFlowState state = freshState(0, true);
        RecordingPort port = new RecordingPort();
        Object localKey = new Object();
        Reachability.Origin uniq = Reachability.Origin.ofUnique(localKey, localKey, false);
        state.flow.env.put(localKey, uniq);

        EffectFlowState.TryFrame frame =
                new EffectFlowState.TryFrame(
                        0, null, 0, state.flow.structured.enterTry(state.flow.snapshot()));
        state.flow.activeTryStack.push(frame);

        CallContract consumeAndThrow =
                new CallContract(
                        THROWING_PURE,
                        false,
                        false,
                        false,
                        false,
                        Set.of(),
                        Set.of(),
                        null,
                        new CallContract.SlotMode[] {CallContract.SlotMode.UNIQUE_CONSUME},
                        false,
                        List.of(),
                        CallContract.ReturnRecipe.IMMUTABLE,
                        false);
        CallTransfer.apply(
                consumeAndThrow,
                CallTransfer.CallSiteInput.receiverless(
                        new Object(),
                        "consume",
                        Type.INT,
                        Reachability.Origin.IMMUTABLE,
                        List.of(
                                CallTransfer.CallArg.simple(
                                        0, "u", "u", new Object(), MUTABLE_BOX, uniq))),
                state,
                port);

        assertEquals(Reachability.Origin.MOVED, state.flow.env.get(localKey));
        assertEquals(
                Reachability.Origin.MOVED,
                frame.scope.thrownState().get(localKey),
                "Law L8: throwing call must propagate MOVED into active TryFrame unwindEnv");
    }

    /** Law L6: Passing a borrowed parameter into a !borrow slot clears borrow & reports escape. */
    @Test
    void lawL6_borrowedNonEscape() {
        EffectFlowState state = freshState(1, false);
        RecordingPort port = new RecordingPort();
        Reachability.Origin p0 =
                Reachability.Origin.ofParam(0, state.config.paramKeys().get(0), false);
        CallContract store =
                new CallContract(
                        PURE,
                        false,
                        false,
                        false,
                        false,
                        Set.of(),
                        Set.of(),
                        null,
                        new CallContract.SlotMode[] {CallContract.SlotMode.SHARED_READ},
                        false,
                        List.of(),
                        CallContract.ReturnRecipe.IMMUTABLE,
                        false);
        CallTransfer.apply(
                store,
                CallTransfer.CallSiteInput.receiverless(
                        new Object(),
                        "store",
                        Type.INT,
                        Reachability.Origin.IMMUTABLE,
                        List.of(
                                CallTransfer.CallArg.simple(
                                        0, "x", "p0", new Object(), MUTABLE_BOX, p0))),
                state,
                port);
        assertFalse(state.accum.borrowParams[0]);
        assertTrue(
                port.diagnostics.stream().anyMatch(d -> d.contains("escapes")),
                "Expected borrow escape diagnostic, got: " + port.diagnostics);
    }

    /**
     * Law L6: CallbackReturnSink (StoredIntoReceiver / StoredIntoParams / Escaped) enforces
     * non-escape.
     */
    @Test
    void lawL6_callbackReturnSinksAndSelfContainedReceiver() {
        // 1. Escaping borrowed p1 into receiver p0 via StoredIntoReceiver must report escape.
        EffectFlowState s1 = freshState(2, false);
        RecordingPort p1 = new RecordingPort();
        Reachability.Origin recv =
                Reachability.Origin.ofParam(0, s1.config.paramKeys().get(0), false);
        Reachability.Origin borrowed =
                Reachability.Origin.ofParam(1, s1.config.paramKeys().get(1), false);
        CallTransfer.CallbackCandidate returningBorrowed =
                new CallTransfer.CallbackCandidate(
                        false,
                        PURE,
                        false,
                        CallContract.SlotMode.CONST_BORROW,
                        new CallContract.SlotMode[] {CallContract.SlotMode.CONST_BORROW},
                        Set.of(),
                        Set.of(),
                        false,
                        null,
                        false,
                        borrowed);
        CallContract replaceAll =
                new CallContract(
                        MUT_PURE,
                        false,
                        false,
                        false,
                        true,
                        Set.of(),
                        Set.of(),
                        CallContract.SlotMode.SHALLOW_MUT,
                        new CallContract.SlotMode[] {CallContract.SlotMode.CONST_BORROW},
                        false,
                        List.of(
                                new CallContract.CallbackClause(
                                        0,
                                        CallContract.CallbackInvocation.SYNCHRONOUS,
                                        false,
                                        CallContract.CallbackArgFlow.recvElements(1),
                                        CallContract.CallbackReturnSink.STORED_INTO_RECEIVER,
                                        null)),
                        CallContract.ReturnRecipe.IMMUTABLE,
                        false);
        CallTransfer.CallArg cbArg =
                new CallTransfer.CallArg(
                        0,
                        "op",
                        "op",
                        new Object(),
                        MUTABLE_BOX,
                        Reachability.Origin.IMMUTABLE,
                        Reachability.Origin.IMMUTABLE,
                        false,
                        false,
                        false,
                        false,
                        false,
                        -1,
                        List.of(returningBorrowed));
        CallTransfer.apply(
                replaceAll,
                CallTransfer.CallSiteInput.methodCall(
                        new Object(),
                        "xs.replaceAll",
                        "replaceAll",
                        Type.NULL,
                        new Object(),
                        "xs",
                        MUTABLE_BOX,
                        recv,
                        List.of(cbArg)),
                s1,
                p1);
        assertFalse(s1.accum.borrowParams[1]);
        assertTrue(
                p1.diagnostics.stream().anyMatch(d -> d.contains("escapes via callback return")),
                "Expected callback return escape, got: " + p1.diagnostics);

        // 2. Identity callback returning its own receiver element stays borrowed (no false escape).
        EffectFlowState s2 = freshState(1, false);
        RecordingPort p2 = new RecordingPort();
        Reachability.Origin recv2 =
                Reachability.Origin.ofParam(0, s2.config.paramKeys().get(0), false);
        BitSet retParam0 = new BitSet();
        retParam0.set(0);
        CallTransfer.CallbackCandidate identity =
                new CallTransfer.CallbackCandidate(
                        false,
                        PURE,
                        false,
                        CallContract.SlotMode.CONST_BORROW,
                        new CallContract.SlotMode[] {CallContract.SlotMode.CONST_BORROW},
                        Set.of(),
                        Set.of(),
                        false,
                        null,
                        false,
                        Reachability.Origin.IMMUTABLE,
                        true,
                        retParam0);
        CallTransfer.CallArg idArg =
                new CallTransfer.CallArg(
                        0,
                        "op",
                        "op",
                        new Object(),
                        MUTABLE_BOX,
                        Reachability.Origin.IMMUTABLE,
                        Reachability.Origin.IMMUTABLE,
                        false,
                        false,
                        false,
                        false,
                        false,
                        -1,
                        List.of(identity));
        CallTransfer.apply(
                replaceAll,
                CallTransfer.CallSiteInput.methodCall(
                        new Object(),
                        "xs.replaceAll",
                        "replaceAll",
                        Type.NULL,
                        new Object(),
                        "xs",
                        MUTABLE_BOX,
                        recv2,
                        List.of(idArg)),
                s2,
                p2);
        assertTrue(s2.accum.borrowParams[0], "Self-contained element return must stay borrowed");
        assertTrue(
                p2.diagnostics.stream().noneMatch(d -> d.contains("escapes")),
                "Unexpected escape diagnostic: " + p2.diagnostics);
    }

    /**
     * Law L7: Callback soundness — union members join effects, unknown widens to Top, retained
     * checks reject violations.
     */
    @Test
    void lawL7_callbackSoundnessAndRetainedContract() {
        // 1. Multi-member callback with an UNKNOWN member widens to IO + throwsJavaError.
        EffectFlowState s1 = freshState(0, true);
        RecordingPort p1 = new RecordingPort();
        CallContract hof =
                new CallContract(
                        PURE,
                        false,
                        false,
                        false,
                        false,
                        Set.of(),
                        Set.of(),
                        null,
                        new CallContract.SlotMode[] {CallContract.SlotMode.CONST_BORROW},
                        false,
                        List.of(
                                new CallContract.CallbackClause(
                                        0,
                                        CallContract.CallbackInvocation.SYNCHRONOUS,
                                        true,
                                        null,
                                        CallContract.CallbackReturnSink.DISCARDED,
                                        null)),
                        CallContract.ReturnRecipe.IMMUTABLE,
                        false);
        CallTransfer.CallbackCandidate pureCand =
                new CallTransfer.CallbackCandidate(
                        false,
                        PURE,
                        false,
                        CallContract.SlotMode.CONST_BORROW,
                        new CallContract.SlotMode[0],
                        Set.of(),
                        Set.of(),
                        false,
                        null,
                        false,
                        Reachability.Origin.IMMUTABLE);
        CallTransfer.CallArg unionArg =
                new CallTransfer.CallArg(
                        0,
                        "f",
                        "f",
                        new Object(),
                        MUTABLE_BOX,
                        Reachability.Origin.IMMUTABLE,
                        Reachability.Origin.IMMUTABLE,
                        false,
                        false,
                        false,
                        false,
                        false,
                        -1,
                        List.of(pureCand, CallTransfer.CallbackCandidate.UNKNOWN));
        CallTransfer.apply(
                hof,
                CallTransfer.CallSiteInput.receiverless(
                        new Object(),
                        "run",
                        Type.INT,
                        Reachability.Origin.IMMUTABLE,
                        List.of(unionArg)),
                s1,
                p1);
        assertFalse(s1.accum.hermetic, "UNKNOWN callback member must clear hermetic");
        assertFalse(s1.accum.deterministic, "UNKNOWN callback member must clear deterministic");
        assertTrue(s1.accum.throwsJavaError, "UNKNOWN callback member must set throwsJavaError");

        // 2. Retained callback contract rejects non-borrow or mut-param or impure candidates.
        CallContract.RetainedContract cmpContract =
                new CallContract.RetainedContract(
                        "java.util.Comparator.comparing",
                        "java.util.Comparator",
                        "compare",
                        PURE,
                        false);
        CallContract keeper =
                new CallContract(
                        PURE,
                        false,
                        false,
                        false,
                        true,
                        Set.of(),
                        Set.of(),
                        null,
                        new CallContract.SlotMode[] {CallContract.SlotMode.SHARED_READ},
                        false,
                        List.of(
                                new CallContract.CallbackClause(
                                        0,
                                        CallContract.CallbackInvocation.RETAINED,
                                        false,
                                        null,
                                        CallContract.CallbackReturnSink.DISCARDED,
                                        cmpContract)),
                        CallContract.ReturnRecipe.IMMUTABLE,
                        false);
        CallTransfer.CallbackCandidate sharedParamCand =
                new CallTransfer.CallbackCandidate(
                        false,
                        PURE,
                        false,
                        CallContract.SlotMode.CONST_BORROW,
                        new CallContract.SlotMode[] {CallContract.SlotMode.SHARED_READ},
                        Set.of(),
                        Set.of(),
                        false,
                        null,
                        false,
                        Reachability.Origin.IMMUTABLE);
        EffectFlowState s2 = freshState(0, true);
        RecordingPort p2 = new RecordingPort();
        CallTransfer.CallArg keptArg =
                new CallTransfer.CallArg(
                        0,
                        "key",
                        "key",
                        new Object(),
                        MUTABLE_BOX,
                        Reachability.Origin.IMMUTABLE,
                        Reachability.Origin.IMMUTABLE,
                        false,
                        false,
                        false,
                        false,
                        false,
                        -1,
                        List.of(sharedParamCand));
        CallTransfer.apply(
                keeper,
                CallTransfer.CallSiteInput.receiverless(
                        new Object(),
                        "comparing",
                        MUTABLE_BOX,
                        Reachability.Origin.IMMUTABLE,
                        List.of(keptArg)),
                s2,
                p2);
        assertTrue(
                p2.diagnostics.stream()
                        .anyMatch(d -> d.contains("violates pure guarantee of axiom")),
                "Retained callback with non-borrow param must be rejected: " + p2.diagnostics);
    }

    /**
     * Law L4: Same-slot capture does not self-conflict (run(box.inc) OK; run(box, box.inc) ERR).
     */
    @Test
    void lawL4_sameSlotCaptureDoesNotSelfConflict() {
        EffectFlowState s = freshState(1, true);
        RecordingPort port = new RecordingPort();
        Object k = s.config.paramKeys().get(0);
        Reachability.Origin box = Reachability.Origin.ofParam(0, k, false);
        Reachability.CaptureInfo cap =
                Reachability.CaptureInfo.of(
                        List.of(new Reachability.CapturedSlot(box, true, false, false, "box")),
                        Set.of(),
                        Set.of());
        Reachability.Origin boundMethod = box.deriveMember("inc", false).withCapture(cap);
        CallContract runOne =
                new CallContract(
                        PURE,
                        false,
                        false,
                        false,
                        false,
                        Set.of(),
                        Set.of(),
                        null,
                        new CallContract.SlotMode[] {CallContract.SlotMode.CONST_BORROW},
                        false,
                        List.of(
                                new CallContract.CallbackClause(
                                        0,
                                        CallContract.CallbackInvocation.SYNCHRONOUS,
                                        true,
                                        null,
                                        CallContract.CallbackReturnSink.DISCARDED,
                                        null)),
                        CallContract.ReturnRecipe.IMMUTABLE,
                        false);
        CallTransfer.CallbackCandidate mutCand =
                new CallTransfer.CallbackCandidate(
                        false,
                        MUT_PURE,
                        false,
                        CallContract.SlotMode.MUT_BORROW,
                        new CallContract.SlotMode[0],
                        Set.of(),
                        Set.of(),
                        false,
                        null,
                        false,
                        Reachability.Origin.IMMUTABLE);
        CallTransfer.CallArg cbArg =
                new CallTransfer.CallArg(
                        0,
                        "f",
                        "box.inc",
                        new Object(),
                        MUTABLE_BOX,
                        boundMethod,
                        boundMethod,
                        false,
                        false,
                        false,
                        false,
                        false,
                        -1,
                        List.of(mutCand));
        CallTransfer.apply(
                runOne,
                CallTransfer.CallSiteInput.receiverless(
                        new Object(),
                        "run",
                        Type.INT,
                        Reachability.Origin.IMMUTABLE,
                        List.of(cbArg)),
                s,
                port);
        assertTrue(
                port.diagnostics.isEmpty(),
                "run(box.inc) alone must not self-conflict: " + port.diagnostics);
        assertTrue(s.accum.mutParams[0], "run(box.inc) must still infer mut on box");
    }

    /**
     * Direct unit coverage for CallbackTransfer retained, forwarding, argFlow, and return sinks.
     */
    @Test
    void callbackTransfer_retainedForwardingArgFlowAndReturnSinks() {
        EffectSet hermeticOnly =
                EffectSet.ofInferred(EnumSet.of(Effect.HERMETIC), false, true, false, true);
        EffectSet ioEff = EffectSet.IO_DECLARED;

        // 1. Retained contract checks: non-hermetic contract skips; hermetic-only & mut-recv
        // reject.
        CallContract.RetainedContract nonHermeticRc =
                new CallContract.RetainedContract("K", "O", "m", ioEff, true);
        CallContract.RetainedContract hermeticRc =
                new CallContract.RetainedContract("K", "O", "m", hermeticOnly, false);
        CallTransfer.CallbackCandidate mutRecvCand =
                new CallTransfer.CallbackCandidate(
                        false,
                        MUT_PURE,
                        false,
                        CallContract.SlotMode.MUT_BORROW,
                        new CallContract.SlotMode[0],
                        Set.of(),
                        Set.of(),
                        true,
                        "apply",
                        false,
                        Reachability.Origin.IMMUTABLE);
        CallTransfer.CallArg emptyCandsArg =
                new CallTransfer.CallArg(
                        0,
                        "f",
                        "f",
                        new Object(),
                        MUTABLE_BOX,
                        Reachability.Origin.IMMUTABLE,
                        Reachability.Origin.IMMUTABLE,
                        false,
                        false,
                        false,
                        false,
                        false,
                        -1,
                        List.of());
        CallTransfer.CallArg mutRecvArg =
                new CallTransfer.CallArg(
                        0,
                        "f",
                        "f",
                        new Object(),
                        MUTABLE_BOX,
                        Reachability.Origin.IMMUTABLE,
                        Reachability.Origin.IMMUTABLE,
                        false,
                        false,
                        false,
                        false,
                        false,
                        -1,
                        List.of(mutRecvCand));
        RecordingPort p1 = new RecordingPort();
        CallbackTransfer.checkRetainedCallbackCandidates(emptyCandsArg, nonHermeticRc, p1);
        assertTrue(p1.diagnostics.isEmpty());
        CallbackTransfer.checkRetainedCallbackCandidates(emptyCandsArg, hermeticRc, p1);
        assertEquals(1, p1.diagnostics.size());
        assertTrue(p1.diagnostics.get(0).contains("hermetic"));
        CallbackTransfer.checkRetainedCallbackCandidates(mutRecvArg, hermeticRc, p1);
        assertEquals(2, p1.diagnostics.size());

        // 2. SYNCHRONOUS_AND_RETAINED + null callback + omitted explicit forwarding fallback.
        EffectFlowState s2 = freshState(1, true);
        RecordingPort p2 = new RecordingPort();
        CallContract syncAndRet =
                new CallContract(
                        PURE,
                        false,
                        false,
                        false,
                        false,
                        Set.of(),
                        Set.of(),
                        null,
                        new CallContract.SlotMode[] {
                            CallContract.SlotMode.CONST_BORROW, CallContract.SlotMode.CONST_BORROW
                        },
                        false,
                        List.of(
                                new CallContract.CallbackClause(
                                        0,
                                        CallContract.CallbackInvocation.SYNCHRONOUS_AND_RETAINED,
                                        false,
                                        null,
                                        CallContract.CallbackReturnSink.DISCARDED,
                                        hermeticRc),
                                new CallContract.CallbackClause(
                                        1,
                                        CallContract.CallbackInvocation.SYNCHRONOUS,
                                        true,
                                        null,
                                        CallContract.CallbackReturnSink.DISCARDED,
                                        null)),
                        CallContract.ReturnRecipe.IMMUTABLE,
                        false);
        CallTransfer.CallArg nullCb =
                CallTransfer.CallArg.simple(
                        0, "f", "null", new Object(), Type.NULL, Reachability.Origin.IMMUTABLE);
        CallTransfer.apply(
                syncAndRet,
                new CallTransfer.CallSiteInput(
                        new Object(),
                        "hof",
                        null,
                        Type.INT,
                        false,
                        false,
                        null,
                        null,
                        null,
                        Reachability.Origin.IMMUTABLE,
                        Reachability.Origin.IMMUTABLE,
                        false,
                        List.of(nullCb),
                        Map.of(1, List.of(CallTransfer.CallbackCandidate.UNKNOWN))),
                s2,
                p2);
        assertFalse(
                s2.accum.hermetic, "omitted explicit forwarding with no default falls back to IO");
        assertTrue(s2.accum.throwsJavaError);

        // 3. forwardSymbolicCallback with null argFlow, extFlow, and recvElemFlow.
        EffectFlowState s3 = freshState(2, true);
        RecordingPort p3 = new RecordingPort();
        CallContract symForward =
                new CallContract(
                        PURE,
                        false,
                        false,
                        false,
                        false,
                        Set.of(),
                        Set.of(),
                        CallContract.SlotMode.CONST_BORROW,
                        new CallContract.SlotMode[] {
                            CallContract.SlotMode.CONST_BORROW, CallContract.SlotMode.CONST_BORROW
                        },
                        false,
                        List.of(
                                new CallContract.CallbackClause(
                                        0,
                                        CallContract.CallbackInvocation.SYNCHRONOUS,
                                        false,
                                        null,
                                        CallContract.CallbackReturnSink.DISCARDED,
                                        null),
                                new CallContract.CallbackClause(
                                        1,
                                        CallContract.CallbackInvocation.SYNCHRONOUS,
                                        false,
                                        new CallContract.CallbackArgFlow(
                                                new long[] {0L},
                                                new boolean[] {true},
                                                new boolean[] {true},
                                                new boolean[] {true}),
                                        CallContract.CallbackReturnSink.DISCARDED,
                                        null)),
                        CallContract.ReturnRecipe.IMMUTABLE,
                        false);
        CallTransfer.CallArg fwd0 =
                new CallTransfer.CallArg(
                        0,
                        "f0",
                        "f0",
                        new Object(),
                        MUTABLE_BOX,
                        Reachability.Origin.IMMUTABLE,
                        Reachability.Origin.IMMUTABLE,
                        false,
                        false,
                        false,
                        false,
                        false,
                        0,
                        List.of());
        CallTransfer.CallArg fwd1 =
                new CallTransfer.CallArg(
                        1,
                        "f1",
                        "f1",
                        new Object(),
                        MUTABLE_BOX,
                        Reachability.Origin.IMMUTABLE,
                        Reachability.Origin.IMMUTABLE,
                        false,
                        false,
                        false,
                        false,
                        false,
                        1,
                        List.of());
        CallTransfer.apply(
                symForward,
                new CallTransfer.CallSiteInput(
                        new Object(),
                        "m",
                        "m",
                        Type.INT,
                        true,
                        false,
                        new Object(),
                        "r",
                        MUTABLE_BOX,
                        Reachability.Origin.ofThis(Reachability.THIS_KEY, false),
                        Reachability.Origin.IMMUTABLE,
                        false,
                        List.of(fwd0, fwd1),
                        Map.of()),
                s3,
                p3);
        assertTrue(s3.symbolic.calledCallbacks.get(0));
        assertTrue(s3.symbolic.calledCallbacks.get(1));

        // 4. Synchronous candidate: samInstance non-borrow escape, lexicallyEnclosed mutThis,
        //    thisFlow/recvElemFlow mutating frozen receiver, and StoredIntoReceiver containment.
        EffectFlowState s4 = freshState(1, true);
        RecordingPort p4 = new RecordingPort();
        Object param0Key = s4.config.paramKeys().get(0);
        Reachability.Origin param0Orig = Reachability.Origin.ofParam(0, param0Key, false);
        CallTransfer.CallbackCandidate samEscaping =
                new CallTransfer.CallbackCandidate(
                        false,
                        MUT_PURE,
                        false,
                        new CallContract.SlotMode(true, false, false, false, true),
                        new CallContract.SlotMode[] {
                            CallContract.SlotMode.MUT_BORROW,
                            CallContract.SlotMode.UNIQUE_CONSUME,
                            CallContract.SlotMode.SHARED_READ
                        },
                        Set.of(),
                        Set.of(),
                        true,
                        "run",
                        true,
                        Reachability.Origin.ofThis(Reachability.THIS_KEY, false),
                        false,
                        new BitSet());
        CallContract flowContract =
                new CallContract(
                        PURE,
                        false,
                        false,
                        false,
                        false,
                        Set.of(),
                        Set.of(),
                        CallContract.SlotMode.MUT_BORROW,
                        new CallContract.SlotMode[] {CallContract.SlotMode.CONST_BORROW},
                        false,
                        List.of(
                                new CallContract.CallbackClause(
                                        0,
                                        CallContract.CallbackInvocation.SYNCHRONOUS,
                                        false,
                                        new CallContract.CallbackArgFlow(
                                                new long[] {0L, 0L, 0L},
                                                new boolean[] {true, true, true},
                                                new boolean[] {false, false, false},
                                                new boolean[] {true, false, false}),
                                        CallContract.CallbackReturnSink.STORED_INTO_RECEIVER,
                                        null)),
                        CallContract.ReturnRecipe.IMMUTABLE,
                        false);
        CallTransfer.CallArg cbArg4 =
                new CallTransfer.CallArg(
                        0,
                        "cb",
                        "cb",
                        new Object(),
                        MUTABLE_BOX,
                        param0Orig,
                        param0Orig,
                        false,
                        false,
                        false,
                        false,
                        false,
                        -1,
                        List.of(samEscaping));
        CallTransfer.apply(
                flowContract,
                new CallTransfer.CallSiteInput(
                        new Object(),
                        "replaceAll",
                        "replaceAll",
                        Type.INT,
                        true,
                        false,
                        null,
                        null,
                        new Type.Frozen(MUTABLE_BOX),
                        Reachability.Origin.ofUnique(new Object(), null, false)
                                .absorbElement(Reachability.Origin.ofExternal(null, false)),
                        Reachability.Origin.IMMUTABLE,
                        false,
                        List.of(cbArg4),
                        Map.of()),
                s4,
                p4);
        assertFalse(p4.diagnostics.isEmpty(), "expected frozen + escape diagnostics");
    }

    /**
     * Direct unit coverage for CallTransfer init/self-set, Fresh absorbRecv, and External demote.
     */
    @Test
    void callTransfer_initSelfSetFreshAbsorbRecvAndExternalReturn() {
        // 1. constructingSelf + directThis unique arg + frozen non-Java shared arg + array.set
        // ctor.
        EffectFlowState s1 = freshState(1, true);
        s1.flow.constructingSelf = true;
        RecordingPort p1 = new RecordingPort();
        Object p0Key = s1.config.paramKeys().get(0);
        Reachability.Origin p0Orig = Reachability.Origin.ofParam(0, p0Key, false);
        CallContract c1 =
                new CallContract(
                        PURE,
                        false,
                        false,
                        false,
                        false,
                        Set.of(),
                        Set.of(),
                        CallContract.SlotMode.MUT_BORROW,
                        new CallContract.SlotMode[] {
                            CallContract.SlotMode.UNIQUE_CONSUME,
                            CallContract.SlotMode.SHARED_READ,
                            new CallContract.SlotMode(false, false, false, false, false)
                        },
                        false,
                        List.of(),
                        new CallContract.ReturnRecipe.Fresh(new BitSet(), true, true),
                        false);
        CallTransfer.CallArg a0 =
                new CallTransfer.CallArg(
                        0,
                        "u",
                        "this",
                        new Object(),
                        new Type.Frozen(MUTABLE_BOX),
                        Reachability.Origin.ofThis(Reachability.THIS_KEY, false),
                        Reachability.Origin.ofThis(Reachability.THIS_KEY, false),
                        false,
                        false,
                        true,
                        false,
                        false,
                        -1,
                        List.of());
        CallTransfer.CallArg a1 =
                new CallTransfer.CallArg(
                        1,
                        "s",
                        "fb",
                        new Object(),
                        new Type.Frozen(MUTABLE_BOX),
                        Reachability.Origin.IMMUTABLE,
                        Reachability.Origin.IMMUTABLE,
                        false,
                        false,
                        false,
                        false,
                        false,
                        -1,
                        List.of());
        CallTransfer.CallArg a2 =
                CallTransfer.CallArg.simple(2, "v", "p0", new Object(), MUTABLE_BOX, p0Orig);
        CallTransfer.apply(
                c1,
                new CallTransfer.CallSiteInput(
                        new Object(),
                        "set",
                        "set",
                        MUTABLE_BOX,
                        true,
                        false,
                        null,
                        null,
                        MUTABLE_BOX,
                        Reachability.Origin.ofThis(Reachability.THIS_KEY, false),
                        Reachability.Origin.IMMUTABLE,
                        false,
                        List.of(a0, a1, a2),
                        Map.of()),
                s1,
                p1);
        assertTrue(
                p1.diagnostics.stream().anyMatch(m -> m.contains("Cannot move or consume this")),
                "expected init this move error: " + p1.diagnostics);
        assertTrue(
                p1.diagnostics.stream().anyMatch(m -> m.contains("shared parameter")),
                "expected frozen shared error: " + p1.diagnostics);
        assertTrue(s1.accum.ctorStoredParams.get(0), "array.set on this records ctorStoredParams");

        // 2. Callee capture with mutThis + lexicallyEnclosed vs calleeOrig.aliasesThis.
        EffectFlowState s2 = freshState(0, true);
        RecordingPort p2 = new RecordingPort();
        CallContract mutThisCallee =
                new CallContract(
                        MUT_PURE,
                        false,
                        false,
                        false,
                        false,
                        Set.of(),
                        Set.of(),
                        null,
                        new CallContract.SlotMode[0],
                        false,
                        List.of(),
                        CallContract.ReturnRecipe.IMMUTABLE,
                        false);
        CallTransfer.apply(
                mutThisCallee,
                new CallTransfer.CallSiteInput(
                        new Object(),
                        "m",
                        null,
                        Type.INT,
                        false,
                        false,
                        null,
                        null,
                        null,
                        Reachability.Origin.IMMUTABLE,
                        Reachability.Origin.IMMUTABLE,
                        true,
                        List.of(),
                        Map.of()),
                s2,
                p2);
        assertTrue(s2.accum.mutThis);

        EffectFlowState s3 = freshState(0, true);
        RecordingPort p3 = new RecordingPort();
        CallTransfer.apply(
                mutThisCallee,
                new CallTransfer.CallSiteInput(
                        new Object(),
                        "m",
                        null,
                        Type.INT,
                        false,
                        false,
                        null,
                        null,
                        null,
                        Reachability.Origin.IMMUTABLE,
                        Reachability.Origin.ofThis(Reachability.THIS_KEY, false),
                        false,
                        List.of(),
                        Map.of()),
                s3,
                p3);
        assertTrue(s3.accum.mutThis);

        // 3. External return recipe demotes unique arg and strips unique from return origin.
        EffectFlowState s4 = freshState(0, true);
        RecordingPort p4 = new RecordingPort();
        Object localKey = new Object();
        Reachability.Origin uniqueLocal = Reachability.Origin.ofUnique(localKey, localKey, false);
        s4.flow.env.put(localKey, uniqueLocal);
        BitSet join0 = new BitSet();
        join0.set(0);
        CallContract extRet =
                new CallContract(
                        PURE,
                        false,
                        false,
                        false,
                        false,
                        Set.of(),
                        Set.of(),
                        null,
                        new CallContract.SlotMode[] {CallContract.SlotMode.CONST_BORROW},
                        false,
                        List.of(),
                        new CallContract.ReturnRecipe.External(false, join0),
                        false);
        Reachability.Origin out =
                CallTransfer.apply(
                        extRet,
                        CallTransfer.CallSiteInput.receiverless(
                                new Object(),
                                "ext",
                                MUTABLE_BOX,
                                Reachability.Origin.IMMUTABLE,
                                List.of(
                                        CallTransfer.CallArg.simple(
                                                0,
                                                "x",
                                                "x",
                                                new Object(),
                                                MUTABLE_BOX,
                                                uniqueLocal))),
                        s4,
                        p4);
        assertFalse(out.owned(), "External return must not be owned/unique");
        assertFalse(s4.flow.env.get(localKey).owned(), "unique local arg must be demoted");
    }
}
