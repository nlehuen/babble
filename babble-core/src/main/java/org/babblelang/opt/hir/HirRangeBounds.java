package org.babblelang.opt.hir;

import java.util.Map;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.opt.HirRewriter;

/**
 * Discrete {@code BIP031} range-literal bound derivation and query helpers for {@link HirSccpPass}
 * CVRP ({@code BIP047-D4}, {@code BIP047-D5}).
 *
 * <p>Strictly separates {@link #elemBounds()} (governing {@code for}, {@code iterator().next()},
 * and {@code contains(x) == true}) from {@link #startBounds()} / {@link #endBounds()} (governing
 * {@code start()} and {@code end()}) so half-open ({@code 0..<10}) and potentially empty ({@code
 * 1..n}) ranges remain 100% sound.
 */
record HirRangeBounds(
        IntBounds elemBounds,
        IntBounds startBounds,
        IntBounds endBounds,
        PrimitiveKind elemKind,
        boolean inclusive,
        IntBounds stepBounds,
        Integer symbolicArrVarId,
        long symbolicArrMargin,
        boolean guaranteedEmpty,
        boolean guaranteedNonEmpty) {

    record ArrayEndMargin(int arrVarId, long margin) {}

    /**
     * Derives {@link HirRangeBounds} from discrete endpoint bounds, inclusivity, optional step
     * bounds, and optional symbolic array-length target variable ID.
     */
    static HirRangeBounds of(
            IntBounds lo,
            IntBounds hi,
            boolean inclusive,
            IntBounds step,
            PrimitiveKind elemKind,
            Integer symbolicArrVarId) {
        return of(
                lo,
                hi,
                inclusive,
                step,
                elemKind,
                symbolicArrVarId,
                symbolicArrVarId != null ? 1L : 0L);
    }

    /**
     * Derives {@link HirRangeBounds} with an explicit symbolic margin {@code idx <= arr.size() -
     * symbolicArrMargin}.
     */
    static HirRangeBounds of(
            IntBounds lo,
            IntBounds hi,
            boolean inclusive,
            IntBounds step,
            PrimitiveKind elemKind,
            Integer symbolicArrVarId,
            long symbolicArrMargin) {
        if (!IntBounds.isDiscreteIntegral(elemKind)) {
            return null;
        }
        IntBounds effLo = lo != null ? lo : IntBounds.full(elemKind);
        IntBounds effHi = hi != null ? hi : IntBounds.full(elemKind);
        long kMin = IntBounds.minValue(elemKind);

        boolean empty;
        if (inclusive) {
            empty = effLo.min() > effHi.max();
        } else {
            empty = effHi.max() <= kMin || effLo.min() >= effHi.max();
        }

        boolean nonEmpty;
        if (empty) {
            nonEmpty = false;
        } else if (inclusive) {
            nonEmpty = effLo.max() <= effHi.min();
        } else {
            nonEmpty = effLo.max() < effHi.min();
        }
        if (step != null && !step.isPositive()) {
            nonEmpty = false;
        }

        IntBounds elem =
                empty ? null : IntBounds.forDiscreteRange(effLo, effHi, inclusive, step, elemKind);
        boolean keepSym =
                effLo.isNonNegative() && symbolicArrVarId != null && symbolicArrMargin >= 1L;
        Integer symArr = keepSym ? symbolicArrVarId : null;
        long symMargin = keepSym ? symbolicArrMargin : 0L;
        return new HirRangeBounds(
                elem, effLo, effHi, elemKind, inclusive, step, symArr, symMargin, empty, nonEmpty);
    }

    /** Returns a new {@link HirRangeBounds} after applying {@code .step(k)} ({@code BIP031}). */
    HirRangeBounds withStep(IntBounds newStep) {
        return of(
                startBounds,
                endBounds,
                inclusive,
                newStep,
                elemKind,
                symbolicArrVarId,
                symbolicArrMargin);
    }

    /**
     * Returns the bounds of {@code this.reversed()}: identical element set, endpoints, emptiness,
     * and symbolic length relation ({@code BIP047-D4} Rule 4).
     */
    HirRangeBounds reversed() {
        return this;
    }

    /** Drops any symbolic array-length upper bound (used when the array var is mutated in loop). */
    HirRangeBounds withoutSymbolicArr() {
        if (symbolicArrVarId == null) {
            return this;
        }
        return new HirRangeBounds(
                elemBounds,
                startBounds,
                endBounds,
                elemKind,
                inclusive,
                stepBounds,
                null,
                0L,
                guaranteedEmpty,
                guaranteedNonEmpty);
    }

    boolean isUnstepped() {
        return stepBounds == null || (stepBounds.isConstant() && stepBounds.min() == 1L);
    }

    /**
     * Soundly evaluates {@code this.contains(x)}: returns {@link Boolean#TRUE}, {@link
     * Boolean#FALSE}, or {@code null} if undecided.
     */
    Boolean evalContains(IntBounds valBounds) {
        if (valBounds == null) {
            return null;
        }
        if (guaranteedEmpty || elemBounds == null) {
            return Boolean.FALSE;
        }
        if (IntBounds.meet(valBounds, elemBounds) == null) {
            return Boolean.FALSE;
        }
        if (isUnstepped()) {
            long kMin = IntBounds.minValue(elemKind);
            boolean aboveLo = startBounds.max() <= valBounds.min();
            boolean belowHi;
            if (inclusive) {
                belowHi = valBounds.max() <= endBounds.min();
            } else {
                belowHi = endBounds.min() > kMin && valBounds.max() <= endBounds.min() - 1L;
            }
            if (aboveLo && belowHi) {
                return Boolean.TRUE;
            }
        }
        return null;
    }

    /**
     * Refines {@code valBounds} assuming {@code this.contains(x) == truth}. Returns {@code null}
     * when the branch is unreachable.
     */
    IntBounds refineContains(IntBounds valBounds, boolean truth) {
        if (valBounds == null) {
            return null;
        }
        if (truth) {
            if (guaranteedEmpty || elemBounds == null) {
                return null;
            }
            return IntBounds.meet(valBounds, elemBounds);
        }
        if (guaranteedEmpty || elemBounds == null) {
            return valBounds;
        }
        if (isUnstepped() && startBounds.isConstant() && endBounds.isConstant()) {
            long lo = startBounds.min();
            long hi = inclusive ? endBounds.min() : endBounds.min() - 1L;
            if (lo <= hi) {
                return valBounds.excludingRange(lo, hi);
            }
        }
        return valBounds;
    }

    /**
     * Detects when {@code endExpr} represents {@code arr.size()} (for half-open {@code lo..<end})
     * or {@code arr.size() - 1} (for inclusive {@code lo..end}), returning the local array variable
     * ID or {@code null}.
     */
    static Integer detectSymbolicArrayEnd(
            HirExpr endExpr, boolean inclusive, Map<Integer, Integer> arrayLenVar) {
        ArrayEndMargin m = detectSymbolicArrayEndMargin(endExpr, inclusive, arrayLenVar);
        return m != null ? m.arrVarId() : null;
    }

    /**
     * Detects when {@code endExpr} represents {@code arr.size()} or {@code arr.size() - K} for a
     * positive integer constant {@code K >= 1}, returning {@code (arrVarId, margin)} such that
     * elements/indices strictly before (if {@code !inclusive}) or at most (if {@code inclusive})
     * {@code endExpr} satisfy {@code idx <= arr.size() - margin}. Because {@code arr.size() >= 0}
     * and {@code 1 <= K <= Integer.MAX_VALUE}, {@code arr.size() - K} never overflows {@code int}.
     */
    static ArrayEndMargin detectSymbolicArrayEndMargin(
            HirExpr endExpr, boolean inclusive, Map<Integer, Integer> arrayLenVar) {
        if (endExpr == null) {
            return null;
        }
        HirExpr cur = unwrap(endExpr);
        if (!inclusive) {
            Integer direct = detectArraySizeExpr(cur, arrayLenVar);
            if (direct != null) {
                return new ArrayEndMargin(direct, 1L);
            }
        }
        if (cur instanceof HirExpr.Binary b
                && b.op() == HirExpr.BinaryOp.SUB
                && b.meta().kind() == PrimitiveKind.INT
                && unwrap(b.right()) instanceof HirExpr.Const rc
                && rc.value() instanceof Number rn) {
            long k = rn.longValue();
            if (k >= 1L && k <= Integer.MAX_VALUE) {
                Integer arrId = detectArraySizeExpr(b.left(), arrayLenVar);
                if (arrId != null) {
                    return new ArrayEndMargin(arrId, inclusive ? k : k + 1L);
                }
            }
        }
        return null;
    }

    /**
     * Returns the non-captured local array/slice/string variable ID if {@code expr} is {@code
     * arr.size()}, {@code sl.size()}, or {@code s.length()} (or an alias thereof).
     */
    static Integer detectArraySizeExpr(HirExpr expr, Map<Integer, Integer> arrayLenVar) {
        if (expr == null) {
            return null;
        }
        HirExpr cur = unwrap(expr);
        if (cur instanceof HirExpr.Intrinsic in) {
            boolean isSize =
                    (in.op() instanceof org.babblelang.ir.hir.HirIntrinsic.ArrayOp aop
                                    && aop.kind() == LoweringTargets.ArrayOpKind.SIZE)
                            || (in.op() instanceof org.babblelang.ir.hir.HirIntrinsic.SliceOp sop
                                    && sop.kind() == LoweringTargets.SliceOpKind.SIZE);
            if (isSize
                    && unwrap(in.receiver()) instanceof HirExpr.VarRead vr
                    && !vr.var().isCaptured()
                    && !vr.var().cell()) {
                return vr.var().id();
            }
        }
        if (HirBoundsTransferStrings.isStringLengthCall(cur)
                && unwrap(((HirExpr.Call) cur).receiver()) instanceof HirExpr.VarRead vr
                && !vr.var().isCaptured()
                && !vr.var().cell()) {
            return vr.var().id();
        }
        if (cur instanceof HirExpr.VarRead vr
                && !vr.var().isCaptured()
                && !vr.var().cell()
                && arrayLenVar != null) {
            return arrayLenVar.get(vr.var().id());
        }
        return null;
    }

    static HirExpr unwrap(HirExpr expr) {
        HirExpr cur = HirRewriter.unwrapTransparent(expr);
        while (cur instanceof HirExpr.Annotation a
                && a.op() instanceof org.babblelang.ir.hir.AnnotationOp.Narrow) {
            cur = HirRewriter.unwrapTransparent(a.operand());
        }
        return cur;
    }

    /**
     * The length {@code n} of a range written {@code 0..<n} or {@code start..<start + n}, or null.
     *
     * <p>The sum may wrap: {@code end - start} is still {@code n} in {@code int} arithmetic.
     */
    static HirExpr spanOf(HirExpr start, HirExpr end) {
        if (unwrap(start) instanceof HirExpr.Const c && Integer.valueOf(0).equals(c.value())) {
            return end;
        }
        return unwrap(end) instanceof HirExpr.Binary b
                        && b.op() == HirExpr.BinaryOp.ADD
                        && b.meta().kind() == PrimitiveKind.INT
                        && b.meta().checkedType() == null
                        && AeGraphControlFlow.samePureExpr(unwrap(start), unwrap(b.left()))
                ? b.right()
                : null;
    }
}
