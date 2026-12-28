package org.babblelang.opt.hir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.IntBounds.CmpOp;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.effects.Effect;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirArrayElementType;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirTensorSymMeta;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.ir.hir.IrEffect;
import org.babblelang.opt.HirPass;
import org.babblelang.opt.PassContext;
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

    // ---------------------------------------------------------------- BIP096-I2 multi-byte &
    // SliceOp

    @Test
    public void testMultiByteAndFillInBoundsAreOverflowFreeInLong() {
        HirVar buf = var(10, PrimitiveKind.NONE);
        HirVar idx = var(11, PrimitiveKind.INT);
        HirExpr bufRead = new HirExpr.VarRead(buf, ExprMeta.of(1, PrimitiveKind.NONE));
        HirExpr idxRead = read(idx);

        Flow flow = new Flow();
        flow.recordConstArrayLen(buf.id(), 8);
        assertTrue(
                SccpFlowState.isProvenMultiByteInBounds(
                        bufRead, idxRead, IntBounds.of(0, 4), 4, flow));
        assertFalse(
                SccpFlowState.isProvenMultiByteInBounds(
                        bufRead, idxRead, IntBounds.of(0, 5), 4, flow));
        assertTrue(
                SccpFlowState.isProvenMultiByteInBounds(
                        bufRead, idxRead, IntBounds.of(0, 0), 8, flow));
        assertFalse(
                SccpFlowState.isProvenMultiByteInBounds(
                        bufRead, idxRead, IntBounds.of(0, 1), 8, flow));
        // 32-bit overflow hazard: Integer.MAX_VALUE - 1 + 4 wraps negative in int, must stay false.
        assertFalse(
                SccpFlowState.isProvenMultiByteInBounds(
                        bufRead,
                        idxRead,
                        IntBounds.of(Integer.MAX_VALUE - 1, Integer.MAX_VALUE),
                        4,
                        flow));

        // Symbolic margin & v + k checks.
        Flow sym = new Flow();
        sym.addArrLenMargin(idx.id(), buf.id(), 8L, 0);
        sym.putLat(idx.id(), range(0, 100));
        HirExpr plus4 =
                new HirExpr.Binary(HirExpr.BinaryOp.ADD, idxRead, intConst(4), "i", "4", INT);
        assertTrue(
                SccpFlowState.isProvenMultiByteInBounds(
                        bufRead, plus4, IntBounds.of(4, 104), 4, sym));
        assertFalse(
                SccpFlowState.isProvenMultiByteInBounds(
                        bufRead, plus4, IntBounds.of(4, 104), 8, sym));

        // If `idx` may reach Integer.MAX_VALUE, `idx + 4` may wrap around in 32-bit int.
        sym.putLat(idx.id(), range(0, Integer.MAX_VALUE));
        assertFalse(
                SccpFlowState.isProvenMultiByteInBounds(
                        bufRead, plus4, IntBounds.of(0, Integer.MAX_VALUE), 4, sym));

        // ArrayOp.FILL bounds in 64-bit long arithmetic.
        HirSccpPass.Eval valEval =
                new HirSccpPass.Eval(intConst(0), Lat.ofConst(0, PrimitiveKind.INT));
        assertTrue(
                SccpFlowState.isProvenFillInBounds(
                        bufRead,
                        new HirSccpPass.Eval(
                                intConst(2), Lat.ofBounds(IntBounds.of(0, 4), PrimitiveKind.INT)),
                        new HirSccpPass.Eval(
                                intConst(4), Lat.ofBounds(IntBounds.of(0, 4), PrimitiveKind.INT)),
                        List.of(intConst(2), intConst(4), intConst(0)),
                        flow,
                        flow));
        assertFalse(
                SccpFlowState.isProvenFillInBounds(
                        bufRead,
                        new HirSccpPass.Eval(
                                idxRead,
                                Lat.ofBounds(
                                        IntBounds.exact(Integer.MAX_VALUE), PrimitiveKind.INT)),
                        new HirSccpPass.Eval(
                                intConst(2), Lat.ofBounds(IntBounds.exact(2), PrimitiveKind.INT)),
                        List.of(idxRead, intConst(2), valEval.expr()),
                        flow,
                        flow));
    }

    @Test
    public void testSliceSizeAndSymbolicMarginRefinement() {
        HirVar sl = var(20, PrimitiveKind.NONE);
        HirVar idx = var(21, PrimitiveKind.INT);
        ExprMeta refMeta = ExprMeta.of(1, PrimitiveKind.NONE).withNonNull(true);
        HirExpr slRead = new HirExpr.VarRead(sl, refMeta);
        HirExpr slSize =
                HirExpr.Intrinsic.sliceOp(
                        LoweringTargets.SliceOpKind.SIZE,
                        slRead,
                        "sl",
                        PrimitiveKind.BYTE,
                        HirArrayElementType.from(PrimitiveKind.BYTE, null, false, 0, byte.class),
                        byte[].class,
                        byte.class,
                        List.of(),
                        INT);

        assertEquals(sl.id(), HirRangeBounds.detectArraySizeExpr(slSize, Map.of()));
        HirExpr sizeMinus3 =
                new HirExpr.Binary(HirExpr.BinaryOp.SUB, slSize, intConst(3), "sz", "3", INT);
        HirRangeBounds.ArrayEndMargin m =
                HirRangeBounds.detectSymbolicArrayEndMargin(sizeMinus3, false, Map.of());
        assertEquals(sl.id(), m.arrVarId());
        assertEquals(4L, m.margin());

        // `i + 4 <= sl.size()` refines margin ONLY when `i + 4` cannot overflow 32-bit int.
        HirExpr iPlus4 =
                new HirExpr.Binary(HirExpr.BinaryOp.ADD, read(idx), intConst(4), "i", "4", INT);
        Flow unbounded = new Flow();
        unbounded.putLat(idx.id(), range(0, Integer.MAX_VALUE));
        SccpConditionRefiner.refineByCondition(
                cmp(HirExpr.BinaryOp.LTE, iPlus4, slSize), true, unbounded, 1);
        assertEquals(0L, unbounded.marginBelowLengthOf(idx.id(), sl.id()));

        Flow bounded = new Flow();
        bounded.putLat(idx.id(), range(0, 1000));
        SccpConditionRefiner.refineByCondition(
                cmp(HirExpr.BinaryOp.LTE, iPlus4, slSize), true, bounded, 2);
        assertEquals(4L, bounded.marginBelowLengthOf(idx.id(), sl.id()));
    }

    @Test
    public void testSliceAndArrayOpShallowEffects() {
        HirVar recv = var(30, PrimitiveKind.NONE);
        ExprMeta frozenRef =
                new ExprMeta(
                        1,
                        PrimitiveKind.NONE,
                        -1,
                        null,
                        EffectSet.EMPTY,
                        false,
                        false,
                        true,
                        false,
                        null,
                        false,
                        true);
        HirExpr recvRead = new HirExpr.VarRead(recv, frozenRef);
        HirArrayElementType byteElem =
                HirArrayElementType.from(PrimitiveKind.BYTE, null, false, 0, byte.class);
        HirArrayElementType strElem =
                HirArrayElementType.from(PrimitiveKind.NONE, null, false, 0, String.class);

        HirIntrinsic.SliceOp getInBounds =
                new HirIntrinsic.SliceOp(
                        LoweringTargets.SliceOpKind.GET,
                        "s",
                        PrimitiveKind.BYTE,
                        byteElem,
                        byte[].class,
                        byte.class,
                        true);
        IrEffect readEff =
                getInBounds.shallowEffect(
                        recvRead,
                        List.of(intConst(0)),
                        false,
                        e -> IrEffect.AliasClass.FROZEN,
                        e -> true,
                        e -> true,
                        e -> true);
        assertEquals(IrEffect.Kind.READ, readEff.kind());
        assertEquals(IrEffect.AliasClass.FROZEN, readEff.alias());
        assertTrue(readEff.nothrow());

        HirIntrinsic.SliceOp setPrimInBounds =
                new HirIntrinsic.SliceOp(
                        LoweringTargets.SliceOpKind.SET,
                        "s",
                        PrimitiveKind.BYTE,
                        byteElem,
                        byte[].class,
                        byte.class,
                        true);
        assertTrue(
                setPrimInBounds
                        .shallowEffect(
                                recvRead,
                                List.of(intConst(0), intConst(1)),
                                false,
                                e -> IrEffect.AliasClass.SHARED,
                                e -> true,
                                e -> true,
                                e -> true)
                        .nothrow());

        // Reference array/slice SET must remain !nothrow even when inBounds == true
        // (ArrayStoreException).
        HirIntrinsic.SliceOp setRefInBounds =
                new HirIntrinsic.SliceOp(
                        LoweringTargets.SliceOpKind.SET,
                        "s",
                        PrimitiveKind.NONE,
                        strElem,
                        String[].class,
                        String.class,
                        true);
        assertFalse(
                setRefInBounds
                        .shallowEffect(
                                recvRead,
                                List.of(
                                        intConst(0),
                                        new HirExpr.Const("a", ExprMeta.of(1, PrimitiveKind.NONE))),
                                false,
                                e -> IrEffect.AliasClass.SHARED,
                                e -> true,
                                e -> true,
                                e -> true)
                        .nothrow());
    }

    @Test
    public void testHirEffectRefinePassAcyclicAndCyclicScc() {
        HirVar x =
                new HirVar(
                        1,
                        "x",
                        VariableKind.PARAMETER,
                        1,
                        PrimitiveKind.INT,
                        false,
                        true,
                        false,
                        true,
                        true);
        HirParam px =
                new HirParam(
                        "x",
                        x,
                        PrimitiveKind.INT,
                        -1,
                        null,
                        -1,
                        null,
                        null,
                        LoweringTargets.ParamOwnership.DEFAULT,
                        false,
                        1);
        HirVar arr =
                new HirVar(
                        2,
                        "a",
                        VariableKind.PARAMETER,
                        1,
                        PrimitiveKind.NONE,
                        false,
                        true,
                        false,
                        true,
                        true);
        HirParam pa =
                new HirParam(
                        "a",
                        arr,
                        PrimitiveKind.NONE,
                        -1,
                        null,
                        -1,
                        null,
                        null,
                        LoweringTargets.ParamOwnership.DEFAULT,
                        false,
                        1);
        HirExpr arrRead =
                new HirExpr.VarRead(arr, ExprMeta.of(1, PrimitiveKind.NONE).withNonNull(true));
        HirExpr inBoundsGet =
                HirExpr.Intrinsic.arrayOp(
                        LoweringTargets.ArrayOpKind.GET,
                        arrRead,
                        "a",
                        PrimitiveKind.INT,
                        HirArrayElementType.from(PrimitiveKind.INT, null, false, 0, int.class),
                        int[].class,
                        int.class,
                        List.of(intConst(0)),
                        true,
                        INT);
        EffectSet pureThrow =
                EffectSet.ofInferred(
                        EnumSet.of(Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC),
                        false,
                        true,
                        false,
                        false);
        HirFunction leaf =
                new HirFunction(
                        1,
                        "leaf",
                        "leaf",
                        -1,
                        null,
                        false,
                        new String[0],
                        List.of(),
                        List.of(),
                        List.of(pa),
                        1,
                        1,
                        -1,
                        -1,
                        PrimitiveKind.INT,
                        -1,
                        pureThrow,
                        List.of(inBoundsGet),
                        1,
                        "test",
                        "I",
                        false);

        // Cyclic self-recursive function that performs pure nothrow arithmetic:
        // must tighten `nothrow`, `pure`, and NEVER optimistically upgrade `terminating`.
        HirExpr selfCall =
                HirExpr.Call.directBabble(
                        new HirExpr.NameRead(
                                "loop", true, true, ExprMeta.of(2, PrimitiveKind.NONE)),
                        2,
                        null,
                        List.of(read(x)),
                        null,
                        ExprMeta.of(2, PrimitiveKind.INT).withEffects(pureThrow));
        HirFunction rec =
                new HirFunction(
                        2,
                        "loop",
                        "loop",
                        -1,
                        null,
                        false,
                        new String[0],
                        List.of(),
                        List.of(),
                        List.of(px),
                        1,
                        1,
                        -1,
                        -1,
                        PrimitiveKind.INT,
                        -1,
                        pureThrow,
                        List.of(
                                new HirExpr.If(
                                        cmp(HirExpr.BinaryOp.LTE, read(x), intConst(0)),
                                        intConst(0),
                                        selfCall,
                                        INT)),
                        2,
                        "test",
                        "I",
                        false);

        // Caller invoking leaf inside a try/finally whose finally is now nothrow.
        HirExpr callLeaf =
                HirExpr.Call.directBabble(
                        new HirExpr.NameRead(
                                "leaf", true, true, ExprMeta.of(3, PrimitiveKind.NONE)),
                        1,
                        null,
                        List.of(arrRead),
                        null,
                        ExprMeta.of(3, PrimitiveKind.INT).withEffects(pureThrow));
        HirExpr tryNode =
                new HirExpr.Try(
                        List.of(callLeaf),
                        List.of(),
                        false,
                        new String[0],
                        -1,
                        List.of(),
                        List.of(intConst(1)),
                        List.of(),
                        false,
                        new String[0],
                        false,
                        true,
                        INT);
        HirFunction caller =
                new HirFunction(
                        3,
                        "caller",
                        "caller",
                        -1,
                        null,
                        false,
                        new String[0],
                        List.of(),
                        List.of(),
                        List.of(pa),
                        1,
                        1,
                        -1,
                        -1,
                        PrimitiveKind.INT,
                        -1,
                        pureThrow,
                        List.of(tryNode),
                        3,
                        "test",
                        "I",
                        false);

        LoweringTargets.ExportedFunctionTarget expLeaf =
                new LoweringTargets.ExportedFunctionTarget(
                        "m",
                        "m",
                        "leaf",
                        "TestMod",
                        false,
                        "leaf",
                        new LoweringTargets.FunctionSignature(
                                new PrimitiveKind[] {PrimitiveKind.NONE}, PrimitiveKind.INT),
                        false,
                        pureThrow,
                        null,
                        null,
                        null,
                        -1,
                        -1,
                        true,
                        1,
                        null);

        HirModule mod =
                new HirModule(
                        "TestMod",
                        "test.ba",
                        1,
                        new String[] {"leaf"},
                        new String[0],
                        new boolean[0],
                        List.of(),
                        Map.of(1, leaf, 2, rec, 3, caller),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        Map.of("m#leaf", expLeaf),
                        10,
                        1,
                        List.of(),
                        HirTensorSymMeta.EMPTY);

        HirPass.Result res = new HirEffectRefinePass().run(mod, PassContext.of(2, false, null));
        HirModule out = res.module();
        assertTrue(res.rewrites() > 0);
        assertTrue(out.function(1).effects().isNothrow());
        assertTrue(out.function(1).effects().terminating());
        assertTrue(out.function(2).effects().isNothrow());
        assertFalse(
                out.function(2).effects().terminating(),
                "cyclic SCC must never optimistically upgrade terminating");
        assertTrue(out.function(3).effects().isNothrow());
        assertTrue(out.function(3).effects().terminating());
        HirExpr.Try outTry = (HirExpr.Try) out.function(3).body().get(0);
        assertTrue(outTry.finallyNothrow());
        assertTrue(((HirExpr.Call) outTry.tryBody().get(0)).meta().effects().isNothrow());
        assertTrue(out.ownExportedFunctions().get("m#leaf").effects().isNothrow());
    }

    @Test
    public void testFlowJoinAndWidenDefensiveEdgeCases() {
        Flow unreachA = Flow.unreachable();
        Flow unreachB = Flow.unreachable();
        assertFalse(Flow.join(unreachA, unreachB).reachable);

        Flow a = new Flow();
        Flow b = new Flow();
        a.putLat(1, Lat.TOP); // sets reachable=false defensively via putLat
        assertFalse(a.reachable);
        assertTrue(Flow.join(a, b).reachable);
        assertTrue(Flow.join(b, a).reachable);

        Flow fa = new Flow();
        Flow fb = new Flow();
        fa.env.put(10, Lat.TOP);
        fb.env.put(10, Lat.TOP); // Lat.meet(TOP, TOP) == TOP -> omitted in mergedEnv
        fa.env.put(11, Lat.ofConst(1, PrimitiveKind.INT));
        fb.env.put(11, Lat.ofConst(2, PrimitiveKind.INT)); // meet -> [1, 2]
        fa.env.put(12, Lat.ofConst(1, PrimitiveKind.INT));
        fb.env.put(12, Lat.ofConst(1.0, PrimitiveKind.DOUBLE)); // meet -> BOTTOM -> omitted
        fa.sameLenArr.put(20, 21);
        fb.sameLenArr.put(20, 22);
        fa.minArrayLen.put(20, 3);
        fb.minArrayLen.put(20, 2);
        fa.guardedVars.put(20, 99);
        fa.arrLenMargin.put(20, new java.util.HashMap<>(Map.of(30, 5L, 31, 4L)));
        fb.arrLenMargin.put(20, new java.util.HashMap<>(Map.of(30, 2L)));
        fa.arrLenMargin.put(25, new java.util.HashMap<>(Map.of(30, 1L)));

        Flow joined = Flow.join(fa, fb);
        assertFalse(joined.env.containsKey(10));
        assertTrue(joined.env.containsKey(11));
        assertFalse(joined.env.containsKey(12));
        assertFalse(joined.sameLenArr.containsKey(20));
        assertEquals(2, joined.minArrayLen.get(20));
        assertEquals(2L, joined.arrLenMargin.get(20).get(30));
        assertFalse(joined.arrLenMargin.containsKey(25));

        Flow header = new Flow();
        Flow backedge = new Flow();
        header.env.put(1, range(0, 2));
        header.env.put(2, Lat.TOP);
        backedge.env.put(2, Lat.TOP);
        header.constArrayLen.put(20, 5);
        backedge.constArrayLen.put(20, 4);
        header.sameLenArr.put(20, 21);
        backedge.sameLenArr.put(20, 22);
        header.ltArrayLen.put(40, new java.util.HashSet<>(Set.of(20, 21)));
        backedge.ltArrayLen.put(40, new java.util.HashSet<>(Set.of(20)));
        header.ltArrayLen.put(41, new java.util.HashSet<>(Set.of(20)));
        backedge.ltArrayLen.put(41, new java.util.HashSet<>(Set.of(99)));
        header.ltArrayLen.put(42, new java.util.HashSet<>(Set.of(20)));
        header.arrLenMargin.put(20, new java.util.HashMap<>(Map.of(30, 5L, 31, 2L)));
        backedge.arrLenMargin.put(20, new java.util.HashMap<>(Map.of(30, 2L, 31, 3L)));
        header.arrLenMargin.put(21, new java.util.HashMap<>(Map.of(30, 2L)));
        backedge.arrLenMargin.put(21, new java.util.HashMap<>(Map.of(31, 2L)));
        header.arrLenMargin.put(22, new java.util.HashMap<>(Map.of(30, 1L)));
        header.minArrayLen.put(20, 5);
        backedge.minArrayLen.put(20, 2);
        header.minArrayLen.put(21, 3);

        assertTrue(Flow.widenHeader(header, backedge));
        assertFalse(header.env.containsKey(1));
        assertFalse(header.constArrayLen.containsKey(20));
        assertFalse(header.sameLenArr.containsKey(20));
        assertFalse(header.ltArrayLen.containsKey(41));
        assertFalse(header.ltArrayLen.containsKey(42));
        assertEquals(2L, header.arrLenMargin.get(20).get(30));
        assertEquals(2L, header.arrLenMargin.get(20).get(31));
        assertFalse(header.arrLenMargin.containsKey(21));
        assertFalse(header.arrLenMargin.containsKey(22));
        assertEquals(2, header.minArrayLen.get(20));
        assertFalse(header.minArrayLen.containsKey(21));
    }

    @Test
    public void testExprBoundsFillInBoundsAndStoreVarFactDefensiveBranches() {
        Flow flow = new Flow();
        HirVar arr = var(50, PrimitiveKind.NONE);
        HirVar otherArr = var(51, PrimitiveKind.NONE);
        HirVar idx = var(52, PrimitiveKind.INT);
        HirVar dst = var(53, PrimitiveKind.INT);
        flow.recordConstArrayLen(arr.id(), 8);
        flow.recordSameLength(arr.id(), otherArr.id());
        flow.addMinArrayLen(otherArr.id(), 8, 5);
        flow.addLtArrayLen(idx.id(), arr.id(), 5);
        flow.addArrLenMargin(idx.id(), arr.id(), 2L, 5);

        // exprBounds defensive paths
        assertNull(SccpFlowState.exprBounds(null, flow));
        assertNull(
                SccpFlowState.exprBounds(
                        new HirExpr.Const(1.5, ExprMeta.of(1, PrimitiveKind.DOUBLE)), flow));
        ExprMeta boundedMeta = INT.withBounds(IntBounds.of(1, 3));
        assertEquals(
                IntBounds.of(1, 3),
                SccpFlowState.exprBounds(new HirExpr.VarRead(idx, boundedMeta), flow));

        HirExpr arrRead = new HirExpr.VarRead(arr, ExprMeta.of(1, PrimitiveKind.NONE));
        HirExpr arrSize =
                HirExpr.Intrinsic.arrayOp(
                        LoweringTargets.ArrayOpKind.SIZE,
                        arrRead,
                        "a",
                        PrimitiveKind.INT,
                        int[].class,
                        int.class,
                        List.of(),
                        INT);
        assertEquals(IntBounds.exact(8), SccpFlowState.exprBounds(arrSize, flow));
        HirExpr nonVarSize =
                HirExpr.Intrinsic.arrayOp(
                        LoweringTargets.ArrayOpKind.SIZE,
                        intConst(0),
                        "a",
                        PrimitiveKind.INT,
                        int[].class,
                        int.class,
                        List.of(),
                        INT);
        assertEquals(IntBounds.NON_NEGATIVE_INT, SccpFlowState.exprBounds(nonVarSize, flow));

        HirExpr sliceSize =
                HirExpr.Intrinsic.sliceOp(
                        LoweringTargets.SliceOpKind.SIZE,
                        arrRead,
                        "s",
                        PrimitiveKind.INT,
                        HirArrayElementType.from(PrimitiveKind.INT, null, false, 0, int.class),
                        int[].class,
                        int.class,
                        List.of(),
                        INT);
        assertEquals(IntBounds.exact(8), SccpFlowState.exprBounds(sliceSize, flow));
        HirExpr sliceLenNonVar =
                HirExpr.Intrinsic.sliceOp(
                        LoweringTargets.SliceOpKind.SIZE,
                        intConst(0),
                        "s",
                        PrimitiveKind.INT,
                        HirArrayElementType.from(PrimitiveKind.INT, null, false, 0, int.class),
                        int[].class,
                        int.class,
                        List.of(),
                        INT);
        assertEquals(IntBounds.NON_NEGATIVE_INT, SccpFlowState.exprBounds(sliceLenNonVar, flow));

        HirExpr deep = intConst(1);
        for (int i = 0; i < 18; i++) {
            deep = new HirExpr.Binary(HirExpr.BinaryOp.ADD, deep, intConst(1), "l", "r", INT);
        }
        assertEquals(IntBounds.full(PrimitiveKind.INT), SccpFlowState.exprBounds(deep, flow));

        // isProvenMultiByteInBounds defensive paths (null, negative, width<=0, non-var, add
        // overflow)
        assertFalse(SccpFlowState.isProvenMultiByteInBounds(arrRead, read(idx), null, 1, flow));
        assertFalse(
                SccpFlowState.isProvenMultiByteInBounds(
                        arrRead, read(idx), IntBounds.of(-1, 2), 1, flow));
        assertFalse(
                SccpFlowState.isProvenMultiByteInBounds(
                        arrRead, read(idx), IntBounds.of(0, 2), 0, flow));
        assertFalse(
                SccpFlowState.isProvenMultiByteInBounds(
                        intConst(0), read(idx), IntBounds.of(0, 2), 1, flow));
        HirExpr addIdx =
                new HirExpr.Binary(HirExpr.BinaryOp.ADD, read(idx), intConst(1), "l", "r", INT);
        assertFalse(
                SccpFlowState.isProvenMultiByteInBounds(
                        arrRead, addIdx, IntBounds.of(0, 10), 1, flow));
        flow.env.put(idx.id(), Lat.ofBounds(IntBounds.of(0, Integer.MAX_VALUE), PrimitiveKind.INT));
        assertFalse(
                SccpFlowState.isProvenMultiByteInBounds(
                        arrRead, addIdx, IntBounds.of(0, 10), 1, flow));
        flow.env.put(idx.id(), Lat.ofBounds(IntBounds.of(0, 5), PrimitiveKind.INT));
        assertTrue(
                SccpFlowState.isProvenMultiByteInBounds(
                        arrRead, addIdx, IntBounds.of(0, 10), 1, flow));
        HirExpr modSameLen =
                new HirExpr.Binary(
                        HirExpr.BinaryOp.MOD,
                        read(idx),
                        HirExpr.Intrinsic.arrayOp(
                                LoweringTargets.ArrayOpKind.SIZE,
                                new HirExpr.VarRead(otherArr, ExprMeta.of(1, PrimitiveKind.NONE)),
                                "o",
                                PrimitiveKind.INT,
                                int[].class,
                                int.class,
                                List.of(),
                                INT),
                        "l",
                        "r",
                        INT);
        assertTrue(
                SccpFlowState.isProvenMultiByteInBounds(
                        arrRead, modSameLen, IntBounds.of(0, 10), 1, flow));
        assertFalse(
                SccpFlowState.isProvenMultiByteInBounds(
                        arrRead, modSameLen, IntBounds.of(0, 10), 4, flow));

        // isProvenFillInBounds defensive branches
        HirSccpPass.Eval zeroEval =
                new HirSccpPass.Eval(intConst(0), Lat.ofConst(0, PrimitiveKind.INT));
        HirSccpPass.Eval sizeEval =
                new HirSccpPass.Eval(arrSize, Lat.ofBounds(IntBounds.of(0, 4), PrimitiveKind.INT));
        HirSccpPass.Eval negEval =
                new HirSccpPass.Eval(intConst(-1), Lat.ofConst(-1, PrimitiveKind.INT));
        assertFalse(
                SccpFlowState.isProvenFillInBounds(
                        arrRead, zeroEval, sizeEval, List.of(intConst(0)), flow, flow));
        assertFalse(
                SccpFlowState.isProvenFillInBounds(
                        intConst(0),
                        zeroEval,
                        sizeEval,
                        List.of(intConst(0), intConst(0), intConst(0)),
                        flow,
                        flow));
        assertFalse(
                SccpFlowState.isProvenFillInBounds(
                        arrRead,
                        negEval,
                        sizeEval,
                        List.of(intConst(-1), intConst(1), intConst(0)),
                        flow,
                        flow));
        assertTrue(
                SccpFlowState.isProvenFillInBounds(
                        arrRead,
                        zeroEval,
                        sizeEval,
                        List.of(intConst(0), arrSize, intConst(0)),
                        flow,
                        flow));

        // storeVarFact defensive branches (const coerce, RANGE_VAL, ArrayCreate.OF/SIZE, VarRead
        // copy)
        Flow storeFlow = new Flow();
        storeFlow.recordArrayLenAlias(dst.id(), arr.id());
        HirExpr arrOf =
                HirExpr.Intrinsic.arrayCreate(
                        LoweringTargets.ArrayCreationKind.OF,
                        PrimitiveKind.INT,
                        null,
                        false,
                        int.class,
                        List.of(intConst(1), intConst(2)),
                        ExprMeta.of(1, PrimitiveKind.NONE));
        SccpFlowState.storeVarFact(arr, new HirSccpPass.Eval(arrOf, Lat.BOTTOM), -1, 1, storeFlow);
        assertEquals(2, storeFlow.constArrayLen.get(arr.id()));
        HirExpr arrSized =
                HirExpr.Intrinsic.arrayCreate(
                        LoweringTargets.ArrayCreationKind.SIZE,
                        PrimitiveKind.INT,
                        null,
                        false,
                        int.class,
                        List.of(arrSize),
                        ExprMeta.of(1, PrimitiveKind.NONE));
        SccpFlowState.storeVarFact(
                otherArr, new HirSccpPass.Eval(arrSized, Lat.BOTTOM), -1, 1, storeFlow);
        assertEquals(2, storeFlow.constArrayLen.get(otherArr.id()));
        SccpFlowState.storeVarFact(
                dst,
                new HirSccpPass.Eval(
                        intConst(1), Lat.ofBounds(IntBounds.of(1, 3), PrimitiveKind.INT)),
                0,
                1,
                storeFlow);
        SccpFlowState.storeVarFact(
                dst,
                new HirSccpPass.Eval(
                        read(idx), Lat.ofBounds(IntBounds.of(1, 3), PrimitiveKind.INT)),
                -1,
                1,
                storeFlow);
        assertTrue(storeFlow.env.containsKey(dst.id()));
    }
}
