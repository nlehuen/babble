package org.babblelang.analysis.typed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.BitSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.babblelang.analysis.Capability;
import org.babblelang.analysis.Type;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link StructuredFlow} branch joins, loops, and try/catch/finally ({@code
 * BIP053-I1}).
 */
class StructuredFlowTestCase {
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

                @Override
                public boolean equivalent(BitSet a, BitSet b) {
                    return a.equals(b);
                }
            };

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

                @Override
                public boolean equivalent(BitSet a, BitSet b) {
                    return a.equals(b);
                }
            };

    private static BitSet bits(int... indices) {
        BitSet b = new BitSet();
        for (int i : indices) {
            b.set(i);
        }
        return b;
    }

    private static TypedExpr lit(int id) {
        return new TypedExpr.Literal(
                id,
                TypedExpr.LiteralKind.INT,
                id,
                Type.INT,
                Capability.DEFAULT,
                SourceSpan.UNKNOWN,
                null);
    }

    @Test
    void mergeBranchesHandlesUnreachableAndNormalPaths() {
        StructuredFlow<BitSet> flow = new StructuredFlow<>(INTERSECT_DOMAIN);
        StructuredFlow.Outcome<BitSet> a = StructuredFlow.Outcome.normal(bits(0, 1));
        StructuredFlow.Outcome<BitSet> b = StructuredFlow.Outcome.normal(bits(1, 2));
        StructuredFlow.Outcome<BitSet> merged = flow.mergeBranches(a, b);
        assertEquals(bits(1), merged.normal());

        StructuredFlow.Outcome<BitSet> unreach = StructuredFlow.Outcome.onReturn(bits(0));
        StructuredFlow.Outcome<BitSet> withRet = flow.mergeBranches(a, unreach);
        assertEquals(bits(0, 1), withRet.normal());
        assertEquals(1, withRet.returns().size());

        StructuredFlow.Outcome<BitSet> bothDead = flow.mergeBranches(unreach, unreach);
        assertTrue(bothDead.isUnreachable());
        assertEquals(2, bothDead.returns().size());
    }

    @Test
    void runSequenceStopsNormalFlowAfterJumpAndOptionallyWalksDeadCode() {
        StructuredFlow<BitSet> flow = new StructuredFlow<>(UNION_DOMAIN);
        AtomicInteger visits = new AtomicInteger();
        List<TypedExpr> stmts = List.of(lit(1), lit(2), lit(3));

        StructuredFlow.Outcome<BitSet> skipDead =
                flow.runSequence(
                        stmts,
                        bits(),
                        false,
                        (stmt, s) -> {
                            visits.incrementAndGet();
                            if (stmt.nodeId() == 2) {
                                return StructuredFlow.Outcome.onReturn(s);
                            }
                            BitSet next = (BitSet) s.clone();
                            next.set(stmt.nodeId());
                            return StructuredFlow.Outcome.normal(next);
                        });
        assertTrue(skipDead.isUnreachable());
        assertEquals(2, visits.get());
        assertEquals(bits(1), skipDead.returns().get(0));

        visits.set(0);
        StructuredFlow.Outcome<BitSet> walkDead =
                flow.runSequence(
                        stmts,
                        bits(),
                        true,
                        (stmt, s) -> {
                            visits.incrementAndGet();
                            if (s == null) {
                                return StructuredFlow.Outcome.unreachable();
                            }
                            if (stmt.nodeId() == 1) {
                                return StructuredFlow.Outcome.onThrow(s);
                            }
                            return StructuredFlow.Outcome.normal(s);
                        });
        assertTrue(walkDead.isUnreachable());
        assertEquals(3, visits.get());
        assertEquals(1, walkDead.throws_().size());
    }

    @Test
    void runWhileAndRunForConvergeWithBreakAndContinueAndOuterLoopPropagation() {
        StructuredFlow<BitSet> flow = new StructuredFlow<>(UNION_DOMAIN);
        LoopId outer = new LoopId(1);
        LoopId inner = new LoopId(2);

        StructuredFlow.Outcome<BitSet> whileRes =
                flow.runWhile(
                        inner,
                        bits(0),
                        head -> {
                            BitSet bodyState = (BitSet) head.clone();
                            bodyState.set(1);
                            StructuredFlow.Outcome<BitSet> cont =
                                    StructuredFlow.Outcome.onContinue(inner, bodyState);
                            StructuredFlow.Outcome<BitSet> brkInner =
                                    StructuredFlow.Outcome.onBreak(inner, bits(2));
                            StructuredFlow.Outcome<BitSet> brkOuter =
                                    StructuredFlow.Outcome.onBreak(outer, bits(3));
                            return new StructuredFlow.WhileIteration<>(
                                    head,
                                    flow.mergeBranches(
                                            flow.mergeBranches(cont, brkInner), brkOuter));
                        });
        assertEquals(bits(0, 1, 2), whileRes.normal());
        assertNull(whileRes.breaks().get(inner));
        assertNull(whileRes.continues().get(inner));
        assertEquals(List.of(bits(3)), whileRes.breaks().get(outer));

        StructuredFlow.Outcome<BitSet> forRes =
                flow.runFor(
                        outer,
                        bits(0),
                        head -> {
                            BitSet next = (BitSet) head.clone();
                            next.set(4);
                            return StructuredFlow.Outcome.normal(next);
                        });
        assertEquals(bits(0, 4), forRes.normal());
    }

    @Test
    void runTryMergesCatchesAndRunsFinallyOnNormalAndAbnormalExits() {
        StructuredFlow<BitSet> flow = new StructuredFlow<>(UNION_DOMAIN);
        LoopId loop = new LoopId(7);

        StructuredFlow.Outcome<BitSet> tryBody =
                flow.mergeBranches(
                        StructuredFlow.Outcome.normal(bits(1)).withThrow(bits(2)),
                        flow.mergeBranches(
                                StructuredFlow.Outcome.onBreak(loop, bits(3)),
                                flow.mergeBranches(
                                        StructuredFlow.Outcome.onContinue(loop, bits(4)),
                                        StructuredFlow.Outcome.onReturn(bits(5)))));

        StructuredFlow.Outcome<BitSet> out =
                flow.runTry(
                        bits(0),
                        tryBody,
                        List.of(caught -> {
                            BitSet c = (BitSet) caught.clone();
                            c.set(6);
                            return StructuredFlow.Outcome.normal(c);
                        }),
                        true,
                        finIn -> {
                            BitSet f = (BitSet) finIn.clone();
                            f.set(9);
                            return StructuredFlow.Outcome.normal(f);
                        });

        assertEquals(bits(0, 1, 2, 6, 9), out.normal());
        assertEquals(List.of(bits(3, 9)), out.breaks().get(loop));
        assertEquals(List.of(bits(4, 9)), out.continues().get(loop));
        assertEquals(List.of(bits(5, 9)), out.returns());
        assertTrue(out.throws_().isEmpty());
    }
}
