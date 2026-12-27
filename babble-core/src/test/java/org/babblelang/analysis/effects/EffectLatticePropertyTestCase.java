package org.babblelang.analysis.effects;

import static org.junit.jupiter.api.Assertions.*;

import java.util.BitSet;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.babblelang.analysis.model.CallContract;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.effects.Effect;
import org.junit.jupiter.api.Test;

/**
 * Exhaustive Tier-3 algebraic lattice property tests for {@link CallContract}, {@link AliasHeap},
 * {@link CaptureInfo}, and {@link EffectFlowState} verifying Soundness Law L1 (commutativity,
 * associativity, idempotence, top-bounding, and finite-height loop widening) without an AST ({@code
 * BIP052-D10}, {@code BIP052-I6}).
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
            assertArgFlowsEqual(a, a.join(a));
            for (var b : flows) {
                assertArgFlowsEqual(a.join(b), b.join(a));
                for (var c : flows) {
                    assertArgFlowsEqual(a.join(b).join(c), a.join(b.join(c)));
                }
            }
        }
    }

    private static void assertArgFlowsEqual(
            CallContract.CallbackArgFlow a, CallContract.CallbackArgFlow b) {
        if (a == null || b == null) {
            assertEquals(a, b);
            return;
        }
        org.junit.jupiter.api.Assertions.assertArrayEquals(a.paramMasks(), b.paramMasks());
        org.junit.jupiter.api.Assertions.assertArrayEquals(a.thisFlow(), b.thisFlow());
        org.junit.jupiter.api.Assertions.assertArrayEquals(a.extFlow(), b.extFlow());
        org.junit.jupiter.api.Assertions.assertArrayEquals(a.recvElemFlow(), b.recvElemFlow());
    }

    private static void assertClausesEqual(
            CallContract.CallbackClause a, CallContract.CallbackClause b) {
        assertEquals(a.paramIndex(), b.paramIndex());
        assertEquals(a.invocation(), b.invocation());
        assertEquals(a.explicitForwarding(), b.explicitForwarding());
        assertArgFlowsEqual(a.argFlow(), b.argFlow());
        assertEquals(a.returnSink(), b.returnSink());
        assertEquals(a.retainedContract(), b.retainedContract());
    }

    static void assertContractsEqual(CallContract a, CallContract b) {
        assertEquals(a.effects(), b.effects());
        assertEquals(a.throwsJavaError(), b.throwsJavaError());
        assertEquals(a.explicitNothrow(), b.explicitNothrow());
        assertEquals(a.hasRuntimeCallCheck(), b.hasRuntimeCallCheck());
        assertEquals(a.isJavaCall(), b.isJavaCall());
        assertEquals(a.frameReadOwners(), b.frameReadOwners());
        assertEquals(a.frameWriteOwners(), b.frameWriteOwners());
        assertEquals(a.receiverMode(), b.receiverMode());
        org.junit.jupiter.api.Assertions.assertArrayEquals(a.paramModes(), b.paramModes());
        assertEquals(a.varArgs(), b.varArgs());
        assertEquals(a.callbacks().size(), b.callbacks().size());
        for (int i = 0; i < a.callbacks().size(); i++) {
            assertClausesEqual(a.callbacks().get(i), b.callbacks().get(i));
        }
        assertEquals(a.returnRecipe(), b.returnRecipe());
        assertEquals(a.localFreshRecvConfined(), b.localFreshRecvConfined());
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
            assertContractsEqual(a, a.join(a));
            for (var b : list) {
                assertContractsEqual(a.join(b), b.join(a));
                for (var c : list) {
                    assertContractsEqual(a.join(b).join(c), a.join(b.join(c)));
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
        assertContractsEqual(top, simple.join(top));
    }

    @Test
    void lawL1_aliasHeapAndCaptureInfoWidenFiniteHeight() {
        AliasHeap cur = AliasHeap.EMPTY.seedParam(0, false);
        AliasHeapModel.ValueRef ref =
                AliasHeapModel.ValueRef.of(new AliasHeapModel.NodeId.Param(0));
        CaptureInfo curCap = null;
        int stepsToFixpoint = 0;
        for (int i = 0; i < 16; i++) {
            AliasHeapModel.ReadResult rr = cur.readField(ref, "f" + i, false);
            AliasHeap nextHeap = rr.heap();
            ref = rr.value();
            CaptureInfo nextCap =
                    CaptureInfo.of(
                            List.of(
                                    new CaptureInfo.CapturedSlot(
                                            ref.nodes(),
                                            null,
                                            (i % 3) != 0,
                                            (i % 3) == 1,
                                            i == 5
                                                    ? Capability.CONST_SHARED
                                                    : Capability.MUT_SHARED,
                                            "f" + i)),
                            Set.of(),
                            Set.of(),
                            java.util.Map.of());
            CaptureInfo widenedCap = CaptureInfo.widen(curCap, nextCap);
            AliasHeap widenedHeap = AliasHeap.widen(cur, nextHeap);
            if (widenedHeap.equals(cur) && java.util.Objects.equals(widenedCap, curCap)) {
                break;
            }
            cur = widenedHeap;
            curCap = widenedCap;
            stepsToFixpoint++;
        }
        assertNotNull(curCap);
        assertTrue(
                curCap.slots().size() <= 3,
                "CaptureInfo.widen must bound slot count to <= 3 buckets: " + curCap);
        assertTrue(
                stepsToFixpoint < 12, "widen must stabilize in bounded height: " + stepsToFixpoint);
    }
}
