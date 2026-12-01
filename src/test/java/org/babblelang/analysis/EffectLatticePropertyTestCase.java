package org.babblelang.analysis;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.babblelang.effects.Effect;
import org.junit.jupiter.api.Test;

/**
 * Exhaustive Tier-3 algebraic lattice property tests for {@link CallContract}, {@link
 * Reachability}, and {@link EffectFlowState} verifying Soundness Law L1 (commutativity,
 * associativity, idempotence, top-bounding, and finite-height loop widening) without ANTLR parse
 * trees ({@code BIP052-D10}, {@code BIP052-P6}).
 */
class EffectLatticePropertyTestCase {

    private static BitSet bits(int... idxs) {
        BitSet bs = new BitSet();
        for (int i : idxs) {
            bs.set(i);
        }
        return bs;
    }

    @Test
    void lawL1_callbackInvocationSemilattice() {
        CallContract.CallbackInvocation[] all = CallContract.CallbackInvocation.values();
        for (var a : all) {
            assertEquals(a, a.join(a));
            for (var b : all) {
                assertEquals(a.join(b), b.join(a));
                for (var c : all) {
                    assertEquals(a.join(b).join(c), a.join(b.join(c)));
                }
            }
        }
        assertTrue(CallContract.CallbackInvocation.SYNCHRONOUS.isSynchronous());
        assertFalse(CallContract.CallbackInvocation.SYNCHRONOUS.isRetained());
        assertFalse(CallContract.CallbackInvocation.RETAINED.isSynchronous());
        assertTrue(CallContract.CallbackInvocation.RETAINED.isRetained());
        assertTrue(CallContract.CallbackInvocation.SYNCHRONOUS_AND_RETAINED.isSynchronous());
        assertTrue(CallContract.CallbackInvocation.SYNCHRONOUS_AND_RETAINED.isRetained());
    }

    @Test
    void lawL1_callbackReturnSinkSemilattice() {
        List<CallContract.CallbackReturnSink> sinks =
                List.of(
                        CallContract.CallbackReturnSink.DISCARDED,
                        CallContract.CallbackReturnSink.RETURNED,
                        CallContract.CallbackReturnSink.STORED_INTO_RECEIVER,
                        new CallContract.CallbackReturnSink.StoredIntoParams(bits(0)),
                        new CallContract.CallbackReturnSink.StoredIntoParams(bits(1)),
                        new CallContract.CallbackReturnSink.StoredIntoParams(bits(0, 1)),
                        CallContract.CallbackReturnSink.ESCAPED);
        for (var a : sinks) {
            assertEquals(a, CallContract.CallbackReturnSink.join(a, a));
            assertEquals(
                    CallContract.CallbackReturnSink.ESCAPED,
                    CallContract.CallbackReturnSink.join(
                            a, CallContract.CallbackReturnSink.ESCAPED));
            for (var b : sinks) {
                assertEquals(
                        CallContract.CallbackReturnSink.join(a, b),
                        CallContract.CallbackReturnSink.join(b, a));
                for (var c : sinks) {
                    assertEquals(
                            CallContract.CallbackReturnSink.join(
                                    CallContract.CallbackReturnSink.join(a, b), c),
                            CallContract.CallbackReturnSink.join(
                                    a, CallContract.CallbackReturnSink.join(b, c)));
                }
            }
        }
    }

    @Test
    void lawL1_callbackArgFlowSemilattice() {
        List<CallContract.CallbackArgFlow> flows =
                List.of(
                        CallContract.CallbackArgFlow.NONE,
                        CallContract.CallbackArgFlow.recvElements(1),
                        CallContract.CallbackArgFlow.recvElements(2),
                        new CallContract.CallbackArgFlow(
                                new long[] {1L},
                                new boolean[] {true},
                                new boolean[] {false},
                                new boolean[] {false}),
                        new CallContract.CallbackArgFlow(
                                new long[] {2L, 4L},
                                new boolean[] {false, true},
                                new boolean[] {true, false},
                                new boolean[] {false, true}));
        for (var a : flows) {
            assertEquals(a, a.join(a));
            for (var b : flows) {
                assertEquals(a.join(b), b.join(a));
                for (var c : flows) {
                    assertEquals(a.join(b).join(c), a.join(b.join(c)));
                }
            }
        }
    }

    @Test
    void lawL1_returnRecipeSemilattice() {
        Object local = new Object();
        List<CallContract.ReturnRecipe> recipes =
                List.of(
                        CallContract.ReturnRecipe.IMMUTABLE,
                        new CallContract.ReturnRecipe.Fresh(bits(0), false, true),
                        new CallContract.ReturnRecipe.Fresh(bits(1), true, false),
                        CallContract.ReturnRecipe.CURSOR_VIEW,
                        new CallContract.ReturnRecipe.Projection(true, bits(), "[lit:i:0]", true),
                        new CallContract.ReturnRecipe.Projection(true, bits(1), "[lit:i:0]", false),
                        new CallContract.ReturnRecipe.SummaryFlow(
                                true, true, bits(0), false, Set.of(local), true),
                        new CallContract.ReturnRecipe.SummaryFlow(
                                false, false, bits(1), true, Set.of(), false),
                        new CallContract.ReturnRecipe.External(true, bits(0, 1)));
        for (var a : recipes) {
            assertEquals(a, CallContract.ReturnRecipe.join(a, a));
            for (var b : recipes) {
                assertEquals(
                        CallContract.ReturnRecipe.join(a, b),
                        CallContract.ReturnRecipe.join(b, a),
                        "commutative: " + a + " vs " + b);
                for (var c : recipes) {
                    assertEquals(
                            CallContract.ReturnRecipe.join(CallContract.ReturnRecipe.join(a, b), c),
                            CallContract.ReturnRecipe.join(a, CallContract.ReturnRecipe.join(b, c)),
                            "associative: " + a + ", " + b + ", " + c);
                }
            }
        }
    }

    @Test
    void lawL1_callContractSemilatticeAndTopBound() {
        EffectSet pure =
                EffectSet.ofInferred(
                        EnumSet.of(
                                Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC, Effect.NOTHROW),
                        false,
                        true,
                        false,
                        true);
        EffectSet mutVolatile =
                EffectSet.ofInferred(EnumSet.of(Effect.HERMETIC), true, false, false, false);
        Object owner1 = new Object();
        Object owner2 = new Object();
        CallContract c1 =
                new CallContract(
                        pure,
                        false,
                        true,
                        false,
                        true,
                        Set.of(owner1),
                        Set.of(),
                        CallContract.SlotMode.CONST_BORROW,
                        new CallContract.SlotMode[] {CallContract.SlotMode.CONST_BORROW},
                        false,
                        List.of(
                                new CallContract.CallbackClause(
                                        0,
                                        CallContract.CallbackInvocation.SYNCHRONOUS,
                                        false,
                                        CallContract.CallbackArgFlow.recvElements(1),
                                        CallContract.CallbackReturnSink.DISCARDED,
                                        null)),
                        new CallContract.ReturnRecipe.Projection(true, bits(), null, true),
                        true);
        CallContract c2 =
                new CallContract(
                        mutVolatile,
                        true,
                        false,
                        true,
                        false,
                        Set.of(),
                        Set.of(owner2),
                        CallContract.SlotMode.SHALLOW_MUT,
                        new CallContract.SlotMode[] {CallContract.SlotMode.MUT_BORROW},
                        true,
                        List.of(
                                new CallContract.CallbackClause(
                                        0,
                                        CallContract.CallbackInvocation.RETAINED,
                                        true,
                                        null,
                                        CallContract.CallbackReturnSink.STORED_INTO_RECEIVER,
                                        new CallContract.RetainedContract(
                                                "k", "O", "m", pure, false))),
                        new CallContract.ReturnRecipe.Fresh(bits(0), true, false),
                        false);
        CallContract top = CallContract.unknown(true, 1);

        List<CallContract> list = List.of(c1, c2, top);
        for (var a : list) {
            assertEquals(a, a.join(a));
            for (var b : list) {
                assertEquals(a.join(b), b.join(a));
                for (var c : list) {
                    assertEquals(a.join(b).join(c), a.join(b.join(c)));
                }
            }
        }
        // Any concrete non-unique contract without extra frame owners/callbacks is <= UNKNOWN on
        // effects, receiverMode, and paramModes.
        CallContract simple =
                new CallContract(
                        pure,
                        false,
                        true,
                        false,
                        false,
                        Set.of(),
                        Set.of(),
                        CallContract.SlotMode.SHALLOW_MUT,
                        new CallContract.SlotMode[] {CallContract.SlotMode.CONST_BORROW},
                        false,
                        List.of(),
                        CallContract.ReturnRecipe.IMMUTABLE,
                        true);
        assertEquals(top, simple.join(top));
    }

    @Test
    void lawL1_originAndCaptureInfoWidenFiniteHeight() {
        Object root = new Object();
        Reachability.Origin cur = Reachability.Origin.ofParam(0, root, false);
        List<Reachability.CapturedSlot> slots = new ArrayList<>();
        // Repeatedly widen deeper paths and distinct captured origins: must converge quickly.
        int stepsToFixpoint = 0;
        for (int i = 0; i < 16; i++) {
            Reachability.Origin derived = cur.deriveMember("f" + i, false);
            slots.add(new Reachability.CapturedSlot(derived, (i % 3) != 0, (i % 3) == 1, i == 5));
            Reachability.CaptureInfo cap = Reachability.CaptureInfo.of(slots, Set.of(), Set.of());
            Reachability.Origin next = cur.widen(derived.withCapture(cap));
            if (next.equals(cur)) {
                break;
            }
            cur = next;
            stepsToFixpoint++;
        }
        assertNotNull(cur.capture);
        assertTrue(
                cur.capture.slots().size() <= 3,
                "CaptureInfo.widen must bound slot count to <= 3 buckets: " + cur.capture);
        assertTrue(
                stepsToFixpoint < 12, "widen must stabilize in bounded height: " + stepsToFixpoint);
    }
}
