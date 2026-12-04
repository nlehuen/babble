package org.babblelang.analysis.typed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.BitSet;
import java.util.List;
import org.babblelang.analysis.model.Type;
import org.junit.jupiter.api.Test;

/** Unit tests for {@link StructuredFlow} ({@code BIP053-I1}, {@code BIP053-P2}). */
class StructuredFlowTestCase {
    private static final StructuredFlow.Domain<BitSet> UNION_DOMAIN =
            new StructuredFlow.Domain<>() {
                @Override
                public BitSet join(BitSet a, BitSet b) {
                    BitSet out = (BitSet) a.clone();
                    out.or(b);
                    return out;
                }

                @Override
                public BitSet copy(BitSet s) {
                    return (BitSet) s.clone();
                }
            };

    private static final StructuredFlow.Domain<BitSet> INTERSECT_DOMAIN =
            new StructuredFlow.Domain<>() {
                @Override
                public BitSet join(BitSet a, BitSet b) {
                    BitSet out = (BitSet) a.clone();
                    out.and(b);
                    return out;
                }

                @Override
                public BitSet copy(BitSet s) {
                    return (BitSet) s.clone();
                }
            };

    private static BitSet bits(int... indices) {
        BitSet bs = new BitSet();
        for (int i : indices) {
            bs.set(i);
        }
        return bs;
    }

    private static TypedExpr.Literal litInt(int id, int v) {
        return new TypedExpr.Literal(
                id,
                TypedExpr.LiteralKind.INT,
                v,
                Integer.toString(v),
                Type.INT,
                SourceSpan.UNKNOWN,
                null);
    }

    @Test
    void testJoinNullableAndJoinAll() {
        StructuredFlow<BitSet> flow = new StructuredFlow<>(INTERSECT_DOMAIN);
        assertNull(flow.joinNullable(null, null));
        assertEquals(bits(0, 1), flow.joinNullable(null, bits(0, 1)));
        assertEquals(bits(0, 1), flow.joinNullable(bits(0, 1), null));
        assertEquals(bits(1), flow.joinNullable(bits(0, 1), bits(1, 2)));
        assertNull(flow.joinAll(List.of()));
        assertEquals(bits(1), flow.joinAll(List.of(bits(0, 1), bits(1, 2), bits(1, 3))));
        assertNull(flow.copyNullable(null));
        assertTrue(flow.sameNullable(null, null));
        assertFalse(flow.sameNullable(null, bits(1)));
        assertFalse(flow.sameNullable(bits(1), null));
    }

    @Test
    void testRunSequenceShortCircuitsOnBottomAndUnwrapsLiterally() {
        StructuredFlow<BitSet> flow = new StructuredFlow<>(UNION_DOMAIN);
        TypedExpr s1 = litInt(1, 1);
        TypedExpr s2 = new TypedExpr.Literally(2, litInt(3, 2), Type.INT, SourceSpan.UNKNOWN, null);
        TypedExpr s3 = litInt(4, 3);
        int[] visited = {0};
        BitSet out =
                flow.runSequence(
                        List.of(s1, s2, s3),
                        bits(0),
                        (expr, st) -> {
                            visited[0]++;
                            if (expr.nodeId() == 3) {
                                return null; // jump
                            }
                            BitSet next = (BitSet) st.clone();
                            next.set(expr.nodeId());
                            return next;
                        });
        assertNull(out);
        assertEquals(2, visited[0]);
    }

    @Test
    void testLoopFixpointNestedLoopIdBreakContinueAndSanitizer() {
        StructuredFlow<BitSet> flow = new StructuredFlow<>(UNION_DOMAIN);
        LoopId outer = new LoopId(1);
        LoopId inner = new LoopId(2);
        BitSet exit =
                flow.runLoopFixpoint(
                        outer,
                        bits(0),
                        s -> {
                            s.clear(99);
                            return s;
                        },
                        outerState -> {
                            outerState.set(99);
                            BitSet afterInner =
                                    flow.runLoopFixpoint(
                                            inner,
                                            outerState,
                                            null,
                                            innerState -> {
                                                if (!innerState.get(1)) {
                                                    BitSet cont = (BitSet) innerState.clone();
                                                    cont.set(1);
                                                    flow.recordContinue(inner, cont);
                                                    BitSet brkOuter = (BitSet) innerState.clone();
                                                    brkOuter.set(5);
                                                    flow.recordBreak(outer, brkOuter);
                                                    return null;
                                                }
                                                BitSet done = (BitSet) innerState.clone();
                                                done.set(2);
                                                return done;
                                            });
                            return afterInner;
                        });
        assertEquals(bits(0, 1, 2, 5), exit);
    }

    @Test
    void testTryScopeAndMayThrowPropagatesToAllEnclosingTries() {
        StructuredFlow<BitSet> flow = new StructuredFlow<>(UNION_DOMAIN);
        assertFalse(flow.inTry());
        StructuredFlow.TryScope<BitSet> outer = flow.enterTry(bits(0));
        StructuredFlow.TryScope<BitSet> inner = flow.enterTry(null);
        assertTrue(flow.inTry());
        assertSame(inner, flow.currentTry());

        flow.mayThrow(bits(1));
        assertNull(flow.recordThrow(bits(2)));
        assertEquals(bits(1, 2), flow.exitTry(inner));
        assertEquals(bits(0, 1, 2), flow.exitTry(outer));
        assertFalse(flow.inTry());
    }

    @Test
    void testUnwrapTransparentAndAlwaysExits() {
        TypedExpr inner = litInt(1, 42);
        TypedExpr wrapped =
                new TypedExpr.Literally(
                        2,
                        new TypedExpr.Block(
                                3,
                                List.of(inner),
                                true,
                                false,
                                List.of(),
                                List.of(),
                                new boolean[0],
                                false,
                                Type.INT,
                                SourceSpan.UNKNOWN,
                                null),
                        Type.INT,
                        SourceSpan.UNKNOWN,
                        null);
        assertSame(inner, StructuredFlow.unwrapTransparent(wrapped));

        TypedExpr ret = new TypedExpr.Return(4, 1, inner, Type.NOTHING, SourceSpan.UNKNOWN, null);
        TypedExpr th = new TypedExpr.Throw(5, inner, Type.NOTHING, SourceSpan.UNKNOWN, null);
        TypedExpr brk =
                new TypedExpr.Break(6, new LoopId(1), null, Type.NOTHING, SourceSpan.UNKNOWN, null);
        TypedExpr cont =
                new TypedExpr.Continue(7, new LoopId(1), Type.NOTHING, SourceSpan.UNKNOWN, null);
        assertTrue(StructuredFlow.alwaysExits(ret));
        assertTrue(StructuredFlow.alwaysExits(th));
        assertTrue(StructuredFlow.alwaysExits(brk));
        assertTrue(StructuredFlow.alwaysExits(cont));
        assertFalse(StructuredFlow.alwaysExits(inner));
        assertTrue(
                StructuredFlow.alwaysExits(
                        new TypedExpr.If(
                                8, inner, ret, th, Type.NOTHING, SourceSpan.UNKNOWN, null)));
        assertFalse(
                StructuredFlow.alwaysExits(
                        new TypedExpr.If(
                                9, inner, ret, null, Type.NULL, SourceSpan.UNKNOWN, null)));
        assertTrue(
                StructuredFlow.alwaysExits(
                        new TypedExpr.Try(
                                10,
                                inner,
                                List.of(),
                                ret,
                                Type.NOTHING,
                                SourceSpan.UNKNOWN,
                                null)));
    }
}
