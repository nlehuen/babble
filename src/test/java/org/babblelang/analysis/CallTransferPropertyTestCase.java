package org.babblelang.analysis;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.effects.Effect;
import org.junit.jupiter.api.Test;

/**
 * Direct algebraic Tier-3 property tests verifying Soundness Laws L1–L6 over {@link CallContract},
 * {@link CallTransfer}, {@link EffectFlowState}, and {@link EffectEscapeRules} without ANTLR parse
 * trees or Java reflection ({@code BIP052-D10}, {@code BIP052-P2}).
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
                assertTrue(
                        a.subsumedBy(CallContract.SlotMode.UNKNOWN),
                        "non-unique slot subsumed by UNKNOWN: " + a);
            }
            for (CallContract.SlotMode b : all) {
                assertEquals(a.join(b), b.join(a), "commutative: " + a + " vs " + b);
                assertTrue(a.subsumedBy(a.join(b)));
                assertTrue(b.subsumedBy(a.join(b)));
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
        assertEquals(strong, weak.join(strong));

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
                new EffectFlowState.TryFrame(0, null, 0, state.flow.snapshot());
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
                frame.unwindEnv.get(localKey),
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
}
