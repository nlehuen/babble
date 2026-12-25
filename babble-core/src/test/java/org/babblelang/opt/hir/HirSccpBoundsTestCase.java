package org.babblelang.opt.hir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.IntBounds.CmpOp;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.hir.SccpFlowState.Flow;
import org.babblelang.opt.hir.SccpLattice.Lat;
import org.babblelang.opt.hir.SccpLattice.LatState;
import org.junit.jupiter.api.Test;

/**
 * Direct unit tests of the decomposed CVRP lattice ({@link SccpLattice}), flow state ({@link
 * SccpFlowState}), condition refiner ({@link SccpConditionRefiner}), and bounds transfer ({@link
 * HirBoundsTransfer}; {@code BIP047-I2}, {@code BIP047-I3}, {@code BIP091-D5}). {@code BIP047-I3}):
 * the lattice's meet and constant identity, the flow state's join, loop-header widening and fact
 * invalidation, and condition refinement on hand-built HIR. The end-to-end effect of these facts on
 * optimized programs is specified by the {@code .batest.md} corpus; these tests pin the lattice
 * laws that the corpus can only observe indirectly.
 */
public class HirSccpBoundsTestCase {

    private static final ExprMeta INT = ExprMeta.of(1, PrimitiveKind.INT);
    private static final ExprMeta BOOL = ExprMeta.of(1, PrimitiveKind.BOOL);

    private static HirVar var(int id, PrimitiveKind kind) {
        return new HirVar(
                id, "v" + id, VariableKind.DEFINITION, 0, kind, false, true, false, true, true);
    }

    private static HirVar capturedVar(int id) {
        return new HirVar(
                id,
                "c" + id,
                VariableKind.DEFINITION,
                0,
                PrimitiveKind.INT,
                false,
                true,
                false,
                true,
                true,
                true);
    }

    private static HirExpr read(HirVar v) {
        return new HirExpr.VarRead(v, INT);
    }

    private static HirExpr intConst(int value) {
        return new HirExpr.Const(value, INT);
    }

    private static HirExpr cmp(HirExpr.BinaryOp op, HirExpr left, HirExpr right) {
        return new HirExpr.Binary(op, left, right, "l", "r", BOOL);
    }

    private static Lat range(long min, long max) {
        return Lat.ofBounds(IntBounds.of(min, max), PrimitiveKind.INT);
    }

    private static void assertOneOrFive(IntBounds b) {
        assertEquals(1, b.min());
        assertEquals(5, b.max());
        assertTrue(b.contains(1) && b.contains(5), b.toString());
        assertFalse(b.contains(3), b.toString());
    }

    // ---------------------------------------------------------------- Lat

    @Test
    public void testLatFactoriesNormalizeBounds() {
        assertSame(Lat.TOP, Lat.ofBounds(null, PrimitiveKind.INT));
        assertSame(Lat.BOTTOM, Lat.ofBounds(IntBounds.of(0, 5), PrimitiveKind.DOUBLE));
        assertSame(Lat.BOTTOM, Lat.ofBounds(IntBounds.full(PrimitiveKind.INT), PrimitiveKind.INT));
        assertSame(Lat.BOTTOM, Lat.ofRange(null));

        // A single-value range collapses to a boxed constant of the right kind.
        Lat seven = Lat.ofBounds(IntBounds.exact(7), PrimitiveKind.LONG);
        assertTrue(seven.isConst());
        assertEquals(7L, seven.value());
        assertEquals(IntBounds.exact(7), seven.bounds());

        Lat r = range(0, 9);
        assertEquals(LatState.INT_RANGE, r.state());
        assertTrue(r.hasIntBounds());
        assertEquals(IntBounds.of(0, 9), r.boundsFor(PrimitiveKind.INT));
        assertEquals(IntBounds.full(PrimitiveKind.INT), Lat.BOTTOM.boundsFor(PrimitiveKind.INT));
        assertNull(Lat.BOTTOM.boundsFor(PrimitiveKind.DOUBLE));
    }

    @Test
    public void testSameConstComparesFloatingPointBitPatterns() {
        Lat nan = Lat.ofConst(Double.NaN, PrimitiveKind.DOUBLE);
        assertTrue(Lat.sameConst(nan, Lat.ofConst(Double.NaN, PrimitiveKind.DOUBLE)));
        // 0.0 == -0.0 numerically, but folding one for the other would change 1 / x.
        assertFalse(
                Lat.sameConst(
                        Lat.ofConst(0.0, PrimitiveKind.DOUBLE),
                        Lat.ofConst(-0.0, PrimitiveKind.DOUBLE)));
        assertFalse(
                Lat.sameConst(
                        Lat.ofConst(0.0f, PrimitiveKind.FLOAT),
                        Lat.ofConst(-0.0f, PrimitiveKind.FLOAT)));
        // Same value, different kinds: not interchangeable.
        assertFalse(
                Lat.sameConst(
                        Lat.ofConst(1, PrimitiveKind.INT), Lat.ofConst(1L, PrimitiveKind.LONG)));
        assertFalse(Lat.sameConst(Lat.ofConst(1, PrimitiveKind.INT), range(0, 1)));
        assertTrue(
                Lat.sameConst(
                        Lat.ofConst(null, PrimitiveKind.NONE),
                        Lat.ofConst(null, PrimitiveKind.NONE)));
    }

    @Test
    public void testMeetIsTheSoundJoinAcrossBranches() {
        Lat one = Lat.ofConst(1, PrimitiveKind.INT);
        Lat five = Lat.ofConst(5, PrimitiveKind.INT);
        assertSame(one, Lat.meet(Lat.TOP, one));
        assertSame(one, Lat.meet(one, Lat.TOP));
        assertSame(Lat.BOTTOM, Lat.meet(null, one));
        assertSame(one, Lat.meet(one, Lat.ofConst(1, PrimitiveKind.INT)));

        // Two different constants join to exactly those two values, not their hull.
        Lat both = Lat.meet(one, five);
        assertEquals(LatState.INT_RANGE, both.state());
        assertOneOrFive(both.bounds());
        assertTrue(Lat.sameLat(both, Lat.meet(five, one)));
        // Joining with an interval that covers the hole fills it.
        assertEquals(IntBounds.of(1, 5), Lat.meet(both, range(2, 4)).bounds());

        // Mismatched kinds or non-integral constants lose everything.
        assertSame(Lat.BOTTOM, Lat.meet(one, Lat.ofConst(5L, PrimitiveKind.LONG)));
        assertSame(
                Lat.BOTTOM,
                Lat.meet(
                        Lat.ofConst(1.0, PrimitiveKind.DOUBLE),
                        Lat.ofConst(2.0, PrimitiveKind.DOUBLE)));
    }

    @Test
    public void testScalarBoxingHelpers() {
        assertEquals(IntBounds.exact('a'), SccpLattice.constToBounds('a', PrimitiveKind.CHAR));
        assertEquals(
                IntBounds.exact(1L << 40), SccpLattice.constToBounds(1L << 40, PrimitiveKind.LONG));
        assertNull(SccpLattice.constToBounds("x", PrimitiveKind.INT));
        assertNull(SccpLattice.constToBounds(1.5, PrimitiveKind.DOUBLE));
        assertNull(SccpLattice.constToBounds(null, PrimitiveKind.INT));

        assertEquals((byte) -1, SccpLattice.boxedScalar(255, PrimitiveKind.BYTE));
        assertEquals((short) 3, SccpLattice.boxedScalar(3, PrimitiveKind.SHORT));
        assertEquals('A', SccpLattice.boxedScalar(65, PrimitiveKind.CHAR));
        assertEquals(-1, SccpLattice.boxedScalar(0xFFFF_FFFFL, PrimitiveKind.INT));
        assertEquals(Long.MAX_VALUE, SccpLattice.boxedScalar(Long.MAX_VALUE, PrimitiveKind.LONG));
        assertThrows(
                IllegalArgumentException.class,
                () -> SccpLattice.boxedScalar(1, PrimitiveKind.DOUBLE));
    }

    @Test
    public void testOperatorTables() {
        assertEquals(CmpOp.LT, SccpConditionRefiner.toCmpOp(HirExpr.BinaryOp.LT));
        assertEquals(CmpOp.NEQ, SccpConditionRefiner.toCmpOp(HirExpr.BinaryOp.NEQ));
        assertNull(SccpConditionRefiner.toCmpOp(HirExpr.BinaryOp.ADD));

        assertEquals(HirExpr.BinaryOp.ADD, HirBoundsTransfer.compoundBinaryOp("+="));
        assertEquals(HirExpr.BinaryOp.FLOOR_DIV, HirBoundsTransfer.compoundBinaryOp("//"));
        assertEquals(HirExpr.BinaryOp.MOD, HirBoundsTransfer.compoundBinaryOp("%="));
        assertEquals(HirExpr.BinaryOp.BIT_AND, HirBoundsTransfer.compoundBinaryOp("&="));
        assertEquals(HirExpr.BinaryOp.BIT_OR, HirBoundsTransfer.compoundBinaryOp("|="));
        assertEquals(HirExpr.BinaryOp.BIT_XOR, HirBoundsTransfer.compoundBinaryOp("^="));
        assertEquals(HirExpr.BinaryOp.SHL, HirBoundsTransfer.compoundBinaryOp("<<="));
        assertEquals(HirExpr.BinaryOp.SHR, HirBoundsTransfer.compoundBinaryOp(">>="));
        assertEquals(HirExpr.BinaryOp.USHR, HirBoundsTransfer.compoundBinaryOp(">>>="));
        assertNull(HirBoundsTransfer.compoundBinaryOp("**="));
        assertNull(HirBoundsTransfer.compoundBinaryOp(null));

        IntBounds a = IntBounds.of(1, 3);
        IntBounds b = IntBounds.of(10, 20);
        assertEquals(
                IntBounds.of(11, 23),
                HirBoundsTransfer.evalArithBounds(HirExpr.BinaryOp.ADD, a, b, PrimitiveKind.INT));
        assertEquals(
                IntBounds.of(10, 60),
                HirBoundsTransfer.evalArithBounds(HirExpr.BinaryOp.MUL, a, b, PrimitiveKind.INT));
        assertEquals(
                IntBounds.of(0, 3),
                HirBoundsTransfer.evalArithBounds(
                        HirExpr.BinaryOp.BIT_AND, a, b, PrimitiveKind.INT));
        assertEquals(
                IntBounds.of(10, 31),
                HirBoundsTransfer.evalArithBounds(
                        HirExpr.BinaryOp.BIT_OR, a, b, PrimitiveKind.INT));
        assertEquals(
                IntBounds.of(0, 31),
                HirBoundsTransfer.evalArithBounds(
                        HirExpr.BinaryOp.BIT_XOR, a, b, PrimitiveKind.INT));
        assertEquals(
                IntBounds.of(4, 12),
                HirBoundsTransfer.evalArithBounds(
                        HirExpr.BinaryOp.SHL, a, IntBounds.exact(2), PrimitiveKind.INT));
        assertEquals(
                IntBounds.of(2, 5),
                HirBoundsTransfer.evalArithBounds(
                        HirExpr.BinaryOp.SHR, b, IntBounds.exact(2), PrimitiveKind.INT));
        assertEquals(
                IntBounds.of(2, 5),
                HirBoundsTransfer.evalArithBounds(
                        HirExpr.BinaryOp.USHR, b, IntBounds.exact(2), PrimitiveKind.INT));
        // Comparisons produce no integral bounds of their own.
        assertEquals(
                IntBounds.full(PrimitiveKind.INT),
                HirBoundsTransfer.evalArithBounds(HirExpr.BinaryOp.LT, a, b, PrimitiveKind.INT));
    }

    // ---------------------------------------------------------------- Flow

    @Test
    public void testPutLatTopMeansUnreachableAndBottomForgets() {
        Flow flow = new Flow();
        flow.putLat(1, range(0, 9));
        assertEquals(IntBounds.of(0, 9), flow.boundsOfVar(var(1, PrimitiveKind.INT)));

        flow.putLat(1, Lat.BOTTOM);
        assertFalse(flow.env.containsKey(1));
        assertEquals(
                IntBounds.full(PrimitiveKind.INT), flow.boundsOfVar(var(1, PrimitiveKind.INT)));

        flow.putLat(2, range(0, 9));
        flow.putLat(3, Lat.TOP);
        assertFalse(flow.reachable);
        assertTrue(flow.env.isEmpty());
    }

    @Test
    public void testGuardedBoundsRecordTheGuardOnlyWhenTheyChange() {
        Flow flow = new Flow();
        flow.putGuardedBounds(1, IntBounds.of(0, 9), PrimitiveKind.INT, 7);
        assertEquals(7, flow.guardedVars.get(1));

        // Re-asserting the same fact under a later guard keeps the original anchor.
        flow.putGuardedBounds(1, IntBounds.of(0, 9), PrimitiveKind.INT, 8);
        assertEquals(7, flow.guardedVars.get(1));

        // An empty refinement (null bounds) proves the path is dead.
        flow.putGuardedBounds(1, null, PrimitiveKind.INT, 9);
        assertFalse(flow.reachable);
    }

    @Test
    public void testRemoveInvalidatesEveryFactMentioningTheVariable() {
        Flow flow = new Flow();
        flow.putLat(1, range(0, 9));
        flow.recordArrayLenAlias(2, 10);
        flow.recordConstArrayLen(10, 4);
        flow.addLtArrayLen(1, 10, 3);
        flow.addLtArrayLen(1, 11, 3);
        flow.recordSameLength(12, 10);
        assertTrue(flow.isLtLengthOf(1, 10));
        assertTrue(flow.isLtLengthOf(1, 12), "equal-length array inherits the bound");
        assertFalse(flow.isLtLengthOf(1, 13));

        flow.remove(10);
        assertFalse(flow.arrayLenVar.containsKey(2), "alias to the reassigned array dropped");
        assertFalse(flow.constArrayLen.containsKey(10));
        assertFalse(flow.isLtArrayLen(1, 10));
        assertTrue(flow.isLtArrayLen(1, 11), "unrelated array relation kept");
        assertFalse(flow.isLtLengthOf(1, 12));
        assertEquals(IntBounds.of(0, 9), flow.env.get(1).bounds());

        flow.recordConstArrayLen(11, -1);
        assertFalse(flow.constArrayLen.containsKey(11), "negative lengths are not facts");
        flow.removeAll(Set.of(1, 11));
        assertTrue(flow.env.isEmpty());
        assertTrue(flow.ltArrayLen.isEmpty());
        assertTrue(flow.guardedVars.isEmpty());
    }

    @Test
    public void testCopyIsDeep() {
        Flow flow = new Flow();
        flow.addLtArrayLen(1, 10, 0);
        Flow copy = flow.copy();
        copy.addLtArrayLen(1, 11, 0);
        assertFalse(flow.isLtArrayLen(1, 11));

        Flow target = Flow.unreachable();
        target.copyFrom(flow);
        assertTrue(target.reachable);
        target.addLtArrayLen(1, 12, 0);
        assertFalse(flow.isLtArrayLen(1, 12));
    }

    @Test
    public void testJoinKeepsOnlyFactsBothBranchesAgreeOn() {
        Flow a = new Flow();
        a.putLat(1, Lat.ofConst(1, PrimitiveKind.INT));
        a.putLat(2, range(0, 3));
        a.recordConstArrayLen(10, 4);
        a.recordArrayLenAlias(3, 10);
        a.addLtArrayLen(4, 10, 5);
        a.addLtArrayLen(4, 11, 5);
        a.recordSameLength(12, 10);

        Flow b = new Flow();
        b.putLat(1, Lat.ofConst(5, PrimitiveKind.INT));
        b.recordConstArrayLen(10, 8);
        b.recordArrayLenAlias(3, 10);
        b.addLtArrayLen(4, 11, 6);
        b.recordSameLength(12, 10);

        Flow j = Flow.join(a, b);
        assertTrue(j.reachable);
        assertOneOrFive(j.env.get(1).bounds());
        assertFalse(j.env.containsKey(2), "known on one branch only");
        assertFalse(j.constArrayLen.containsKey(10), "lengths disagree");
        assertEquals(10, j.arrayLenVar.get(3));
        assertEquals(Set.of(11), j.ltArrayLen.get(4));
        assertEquals(5, j.guardedVars.get(4), "left guard wins");
        assertEquals(10, j.sameLenArr.get(12));

        // An unreachable side contributes nothing.
        Flow dead = Flow.unreachable();
        assertEquals(IntBounds.of(0, 3), Flow.join(dead, a).env.get(2).bounds());
        assertEquals(IntBounds.of(0, 3), Flow.join(a, dead).env.get(2).bounds());
        assertFalse(Flow.join(dead, Flow.unreachable()).reachable);
    }

    @Test
    public void testWidenHeaderConvergesMonotonically() {
        Flow header = new Flow();
        header.putLat(1, Lat.ofConst(0, PrimitiveKind.INT));
        header.putLat(2, range(0, 9));
        header.putLat(3, Lat.ofConst(1.0, PrimitiveKind.DOUBLE));
        header.putLat(4, range(0, 1));
        header.addLtArrayLen(1, 10, 0);
        header.recordConstArrayLen(10, 3);

        Flow backedge = new Flow();
        backedge.putLat(1, range(0, 5)); // i grew: widen to the next threshold
        backedge.putLat(2, range(2, 4)); // already contained: stable
        backedge.putLat(3, Lat.ofConst(2.0, PrimitiveKind.DOUBLE)); // non-integral: dropped
        // var 4 unknown on the back edge: dropped
        backedge.recordConstArrayLen(10, 3);

        assertTrue(Flow.widenHeader(header, backedge));
        IntBounds widened = header.env.get(1).bounds();
        assertEquals(0, widened.min());
        assertEquals(Integer.MAX_VALUE, widened.max());
        assertEquals(IntBounds.of(0, 9), header.env.get(2).bounds());
        assertFalse(header.env.containsKey(3));
        assertFalse(header.env.containsKey(4));
        assertTrue(header.ltArrayLen.isEmpty(), "relation missing on the back edge");
        assertEquals(3, header.constArrayLen.get(10));

        // A second round with the same back edge reaches the fixpoint.
        backedge.putLat(1, header.env.get(1));
        assertFalse(Flow.widenHeader(header, backedge));
    }

    // ---------------------------------------------------------------- condition refinement

    @Test
    public void testRefineByComparisonOnBothBranches() {
        HirVar x = var(1, PrimitiveKind.INT);
        HirExpr lt10 = cmp(HirExpr.BinaryOp.LT, read(x), intConst(10));

        Flow thenFlow = new Flow();
        SccpConditionRefiner.refineByCondition(lt10, true, thenFlow, 1);
        assertEquals(Integer.MIN_VALUE, thenFlow.boundsOfVar(x).min());
        assertEquals(9, thenFlow.boundsOfVar(x).max());
        assertEquals(1, thenFlow.guardedVars.get(1));

        Flow elseFlow = new Flow();
        SccpConditionRefiner.refineByCondition(lt10, false, elseFlow, 2);
        assertEquals(10, elseFlow.boundsOfVar(x).min());
        assertEquals(Integer.MAX_VALUE, elseFlow.boundsOfVar(x).max());

        // Constant on the left refines the right-hand variable: 0 <= x.
        Flow swapped = new Flow();
        SccpConditionRefiner.refineByCondition(
                cmp(HirExpr.BinaryOp.LTE, intConst(0), read(x)), true, swapped, 3);
        assertTrue(swapped.boundsOfVar(x).isNonNegative());
    }

    @Test
    public void testRefineThroughNotAndLogic() {
        HirVar x = var(1, PrimitiveKind.INT);
        HirExpr ge0 = cmp(HirExpr.BinaryOp.GTE, read(x), intConst(0));
        HirExpr lt10 = cmp(HirExpr.BinaryOp.LT, read(x), intConst(10));

        Flow both = new Flow();
        SccpConditionRefiner.refineByCondition(
                new HirExpr.Logic(HirExpr.LogicOp.AND, ge0, lt10, BOOL), true, both, 1);
        assertEquals(IntBounds.of(0, 9), both.boundsOfVar(x));

        // not (x < 0 or x >= 10) refines like the conjunction above.
        HirExpr outside =
                new HirExpr.Logic(
                        HirExpr.LogicOp.OR,
                        cmp(HirExpr.BinaryOp.LT, read(x), intConst(0)),
                        cmp(HirExpr.BinaryOp.GTE, read(x), intConst(10)),
                        BOOL);
        Flow negated = new Flow();
        SccpConditionRefiner.refineByCondition(
                new HirExpr.Unary(HirExpr.UnaryOp.NOT, outside, "o", BOOL), true, negated, 1);
        assertEquals(IntBounds.of(0, 9), negated.boundsOfVar(x));

        // A true disjunction proves nothing about either side.
        Flow either = new Flow();
        SccpConditionRefiner.refineByCondition(outside, true, either, 1);
        assertTrue(either.env.isEmpty());
    }

    @Test
    public void testContradictionMakesTheBranchUnreachable() {
        HirVar x = var(1, PrimitiveKind.INT);
        Flow flow = new Flow();
        flow.putLat(1, range(0, 9));
        SccpConditionRefiner.refineByCondition(
                cmp(HirExpr.BinaryOp.GT, read(x), intConst(100)), true, flow, 1);
        assertFalse(flow.reachable);

        // Nothing more is learned on a dead path.
        SccpConditionRefiner.refineByCondition(
                cmp(HirExpr.BinaryOp.LT, read(x), intConst(5)), true, flow, 2);
        assertTrue(flow.env.isEmpty());
    }

    @Test
    public void testUntrackableOperandsAreNotRefined() {
        // Captured variables can change behind the analysis' back.
        HirVar captured = capturedVar(1);
        assertFalse(SccpFlowState.isTrackable(captured));
        assertFalse(SccpFlowState.isTrackable(null));
        Flow flow = new Flow();
        SccpConditionRefiner.refineByCondition(
                cmp(HirExpr.BinaryOp.LT, read(captured), intConst(10)), true, flow, 1);
        assertTrue(flow.env.isEmpty());

        // Doubles and char-vs-int comparisons are out of scope.
        HirVar d = var(2, PrimitiveKind.DOUBLE);
        SccpConditionRefiner.refineByCondition(
                cmp(
                        HirExpr.BinaryOp.LT,
                        new HirExpr.VarRead(d, ExprMeta.of(1, PrimitiveKind.DOUBLE)),
                        new HirExpr.Const(1.0, ExprMeta.of(1, PrimitiveKind.DOUBLE))),
                true,
                flow,
                1);
        HirVar c = var(3, PrimitiveKind.CHAR);
        SccpConditionRefiner.refineByCondition(
                cmp(
                        HirExpr.BinaryOp.LT,
                        new HirExpr.VarRead(c, ExprMeta.of(1, PrimitiveKind.CHAR)),
                        intConst(10)),
                true,
                flow,
                1);
        assertTrue(flow.env.isEmpty());
        assertTrue(flow.reachable);
    }

    @Test
    public void testExprBounds() {
        HirVar x = var(1, PrimitiveKind.INT);
        Flow flow = new Flow();
        assertNull(SccpFlowState.exprBounds(null, flow));
        assertEquals(IntBounds.exact(42), SccpFlowState.exprBounds(intConst(42), flow));
        assertEquals(IntBounds.full(PrimitiveKind.INT), SccpFlowState.exprBounds(read(x), flow));
        flow.putLat(1, range(3, 4));
        assertEquals(IntBounds.of(3, 4), SccpFlowState.exprBounds(read(x), flow));
        assertNull(
                SccpFlowState.exprBounds(
                        new HirExpr.Const(1.0, ExprMeta.of(1, PrimitiveKind.DOUBLE)), flow));
    }
}
