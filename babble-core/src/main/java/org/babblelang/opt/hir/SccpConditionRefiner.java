package org.babblelang.opt.hir;

import static org.babblelang.opt.HirEffectAnalysis.isPureNothrowTerminating;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.IntBounds.CmpOp;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.ir.hir.HirMatchers;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.opt.HirRewriter;
import org.babblelang.opt.hir.HirSccpPass.Eval;
import org.babblelang.opt.hir.SccpFlowState.Flow;
import org.babblelang.opt.hir.SccpLattice.Lat;
import org.babblelang.runtime.jvm.Truth;

/**
 * Branch condition narrowing, short-circuit {@code and}/{@code or} refinement, and {@code if}
 * evaluation/folding for {@link HirSccpPass} CVRP ({@code BIP047-D2}, {@code BIP047-D4}, {@code
 * BIP047-D7}, {@code BIP091-D5}).
 */
final class SccpConditionRefiner {
    private SccpConditionRefiner() {}

    static CmpOp toCmpOp(HirExpr.BinaryOp op) {
        return switch (op) {
            case LT -> CmpOp.LT;
            case LTE -> CmpOp.LTE;
            case EQ -> CmpOp.EQ;
            case NEQ -> CmpOp.NEQ;
            case GTE -> CmpOp.GTE;
            case GT -> CmpOp.GT;
            default -> null;
        };
    }

    /**
     * Refines {@code flow} assuming {@code cond} evaluated to {@code truth} (handles comparisons,
     * {@code not}, {@code and}/{@code or}, and {@code r.contains(x)}), skipping any variable or
     * sub-expression invalidated by a mutation occurring later in {@code cond}.
     */
    static void refineByCondition(HirExpr cond, boolean truth, Flow flow, int guardId) {
        refineByCondition(cond, truth, flow, guardId, Set.of());
    }

    private static void refineByCondition(
            HirExpr cond, boolean truth, Flow flow, int guardId, Set<Integer> clobbered) {
        if (cond == null || !flow.reachable) {
            return;
        }
        HirExpr cur = HirRangeBounds.unwrap(cond);
        if (cur instanceof HirExpr.Unary u && u.op() == HirExpr.UnaryOp.NOT) {
            refineByCondition(u.operand(), !truth, flow, guardId, clobbered);
            return;
        }
        if (cur instanceof HirExpr.Logic l) {
            // (a and b) == true => a == true and b == true
            // (a or b) == false => a == false and b == false
            if ((l.op() == HirExpr.LogicOp.AND && truth)
                    || (l.op() == HirExpr.LogicOp.OR && !truth)) {
                Set<Integer> rhsMod = new HashSet<>();
                SccpFlowState.collectModifiedVarsExpr(l.right(), rhsMod);
                Set<Integer> leftClobbered = unionVars(clobbered, rhsMod);
                refineByCondition(l.left(), truth, flow, guardId, leftClobbered);
                refineByCondition(l.right(), truth, flow, guardId, clobbered);
            }
            return;
        }
        if (cur instanceof HirExpr.Binary b && b.op().isComparison()) {
            refineByComparison(b, truth, flow, guardId, clobbered);
            return;
        }
        if (!truth && HirBoundsTransferStrings.isStringIsEmptyCall(cur)) {
            if (HirRangeBounds.unwrap(((HirExpr.Call) cur).receiver()) instanceof HirExpr.VarRead vr
                    && SccpFlowState.isTrackable(vr.var())
                    && !clobbered.contains(vr.var().id())) {
                flow.addMinArrayLen(vr.var().id(), 1, guardId);
                return;
            }
        }
        if (cur instanceof HirExpr.Call c && c.args().size() == 1) {
            boolean isContains =
                    switch (c.target()) {
                        case HirCallTarget.CoreMethod cm -> "contains".equals(cm.memberName());
                        case HirCallTarget.JavaMethod jm ->
                                jm.target().method().getName().startsWith("contains");
                        default -> false;
                    };
            if (isContains) {
                refineByRangeContains(c.receiver(), c.argExpr(0), truth, flow, guardId, clobbered);
            }
        }
    }

    private static Set<Integer> unionVars(Set<Integer> a, Set<Integer> b) {
        if (b.isEmpty()) return a;
        if (a.isEmpty()) return b;
        Set<Integer> out = new HashSet<>(a);
        out.addAll(b);
        return out;
    }

    private static boolean mentionsAnyVar(HirExpr expr, Set<Integer> vars) {
        if (expr == null || vars.isEmpty()) {
            return false;
        }
        boolean[] found = new boolean[1];
        scanMentionsVar(expr, vars, found);
        return found[0];
    }

    private static void scanMentionsVar(HirExpr expr, Set<Integer> vars, boolean[] found) {
        if (expr == null || found[0]) {
            return;
        }
        if (expr instanceof HirExpr.VarRead vr && vars.contains(vr.var().id())) {
            found[0] = true;
            return;
        }
        expr.forEachChild(c -> scanMentionsVar(c, vars, found));
    }

    private static void refineByComparison(
            HirExpr.Binary b, boolean truth, Flow flow, int guardId, Set<Integer> clobbered) {
        CmpOp cmp = toCmpOp(b.op());
        if (cmp == null) {
            return;
        }
        PrimitiveKind lk = b.left().meta().kind();
        PrimitiveKind rk = b.right().meta().kind();
        if (!IntBounds.isDiscreteIntegral(lk) || !IntBounds.isDiscreteIntegral(rk)) {
            return;
        }
        // Only refine integral-to-integral (never char vs non-char).
        if ((lk == PrimitiveKind.CHAR) != (rk == PrimitiveKind.CHAR)) {
            return;
        }
        Set<Integer> rhsMod = new HashSet<>();
        SccpFlowState.collectModifiedVarsExpr(b.right(), rhsMod);
        Set<Integer> leftBad = unionVars(clobbered, rhsMod);
        if (mentionsAnyVar(b.left(), leftBad) || mentionsAnyVar(b.right(), clobbered)) {
            return;
        }
        IntBounds lb = SccpFlowState.exprBounds(b.left(), flow);
        IntBounds rb = SccpFlowState.exprBounds(b.right(), flow);
        if (lb == null || rb == null) {
            return;
        }
        HirExpr lu = HirRangeBounds.unwrap(b.left());
        HirExpr ru = HirRangeBounds.unwrap(b.right());

        if (lu instanceof HirExpr.VarRead lv
                && SccpFlowState.isTrackable(lv.var())
                && IntBounds.isDiscreteIntegral(lv.var().primitiveKind())) {
            IntBounds refined = IntBounds.refineLeft(cmp, lb, rb, truth, lv.var().primitiveKind());
            flow.putGuardedBounds(lv.var().id(), refined, lv.var().primitiveKind(), guardId);
            if (!flow.reachable) {
                return;
            }
            // Symbolic array-length upper bound: i < arr.size() or i <= arr.size() - K
            CmpOp eff = truth ? cmp : cmp.negate();
            if (eff == CmpOp.LT || eff == CmpOp.LTE) {
                HirRangeBounds.ArrayEndMargin endM =
                        HirRangeBounds.detectSymbolicArrayEndMargin(
                                ru, eff == CmpOp.LTE, flow.arrayLenVar);
                if (endM != null && !clobbered.contains(endM.arrVarId())) {
                    flow.addArrLenMargin(lv.var().id(), endM.arrVarId(), endM.margin(), guardId);
                }
            }
        } else if (lu instanceof HirExpr.Binary addBin
                && addBin.op() == HirExpr.BinaryOp.ADD
                && addBin.meta().kind() == PrimitiveKind.INT) {
            CmpOp eff = truth ? cmp : cmp.negate();
            if (eff == CmpOp.LT || eff == CmpOp.LTE) {
                refineAddMargin(addBin, ru, eff, flow, guardId, clobbered);
            }
        }
        if (ru instanceof HirExpr.VarRead rv
                && SccpFlowState.isTrackable(rv.var())
                && IntBounds.isDiscreteIntegral(rv.var().primitiveKind())) {
            IntBounds refined =
                    IntBounds.refineLeft(cmp.swap(), rb, lb, truth, rv.var().primitiveKind());
            flow.putGuardedBounds(rv.var().id(), refined, rv.var().primitiveKind(), guardId);
            if (!flow.reachable) {
                return;
            }
            CmpOp eff = (truth ? cmp : cmp.negate()).swap();
            if (eff == CmpOp.LT || eff == CmpOp.LTE) {
                HirRangeBounds.ArrayEndMargin endM =
                        HirRangeBounds.detectSymbolicArrayEndMargin(
                                lu, eff == CmpOp.LTE, flow.arrayLenVar);
                if (endM != null && !leftBad.contains(endM.arrVarId())) {
                    flow.addArrLenMargin(rv.var().id(), endM.arrVarId(), endM.margin(), guardId);
                }
            }
        } else if (ru instanceof HirExpr.Binary addBin
                && addBin.op() == HirExpr.BinaryOp.ADD
                && addBin.meta().kind() == PrimitiveKind.INT) {
            CmpOp eff = (truth ? cmp : cmp.negate()).swap();
            if (eff == CmpOp.LT || eff == CmpOp.LTE) {
                refineAddMargin(addBin, lu, eff, flow, guardId, leftBad);
            }
        }
        Integer leftArrId = HirRangeBounds.detectArraySizeExpr(lu, flow.arrayLenVar);
        if (leftArrId != null && !leftBad.contains(leftArrId)) {
            CmpOp eff = truth ? cmp : cmp.negate();
            refineMinArrayLen(leftArrId, eff, rb, flow, guardId);
        }
        Integer rightArrId = HirRangeBounds.detectArraySizeExpr(ru, flow.arrayLenVar);
        if (rightArrId != null && !clobbered.contains(rightArrId)) {
            CmpOp eff = (truth ? cmp : cmp.negate()).swap();
            refineMinArrayLen(rightArrId, eff, lb, flow, guardId);
        }
    }

    private static void refineMinArrayLen(
            int arrId, CmpOp eff, IntBounds rhsBounds, Flow flow, int guardId) {
        if (eff == CmpOp.GTE || eff == CmpOp.EQ) {
            if (rhsBounds.min() > 0L) {
                flow.addMinArrayLen(
                        arrId, (int) Math.min(rhsBounds.min(), Integer.MAX_VALUE), guardId);
            }
        } else if (eff == CmpOp.GT) {
            if (rhsBounds.min() >= 0L && rhsBounds.min() < Integer.MAX_VALUE) {
                flow.addMinArrayLen(arrId, (int) (rhsBounds.min() + 1L), guardId);
            }
        } else if (eff == CmpOp.NEQ && rhsBounds.isConstant() && rhsBounds.min() == 0L) {
            flow.addMinArrayLen(arrId, 1, guardId);
        }
    }

    private static void refineAddMargin(
            HirExpr.Binary addBin,
            HirExpr boundExpr,
            CmpOp eff,
            Flow flow,
            int guardId,
            Set<Integer> clobbered) {
        if (!tryRefineAddMarginSide(
                addBin.left(), addBin.right(), boundExpr, eff, flow, guardId, clobbered)) {
            tryRefineAddMarginSide(
                    addBin.right(), addBin.left(), boundExpr, eff, flow, guardId, clobbered);
        }
    }

    private static boolean tryRefineAddMarginSide(
            HirExpr varSide,
            HirExpr constSide,
            HirExpr boundExpr,
            CmpOp eff,
            Flow flow,
            int guardId,
            Set<Integer> clobbered) {
        HirExpr vu = HirRangeBounds.unwrap(varSide);
        if (!(vu instanceof HirExpr.VarRead lv)
                || !SccpFlowState.isTrackable(lv.var())
                || lv.var().primitiveKind() != PrimitiveKind.INT) {
            return false;
        }
        IntBounds kb = SccpFlowState.exprBounds(constSide, flow);
        if (kb == null || !kb.isConstant() || kb.min() < 1L || kb.min() > Integer.MAX_VALUE) {
            return false;
        }
        long k = kb.min();
        IntBounds lvB = flow.boundsOfVar(lv.var());
        // Require `lv + k` to be strictly overflow-free in 32-bit `int` arithmetic.
        if (lvB == null || (long) lvB.max() + k > (long) Integer.MAX_VALUE) {
            return false;
        }
        Integer arrId;
        long endMargin;
        if (eff == CmpOp.LTE) {
            Integer direct = HirRangeBounds.detectArraySizeExpr(boundExpr, flow.arrayLenVar);
            if (direct != null) {
                arrId = direct;
                endMargin = 0L;
            } else {
                HirRangeBounds.ArrayEndMargin m =
                        HirRangeBounds.detectSymbolicArrayEndMargin(
                                boundExpr, true, flow.arrayLenVar);
                if (m == null) {
                    return false;
                }
                arrId = m.arrVarId();
                endMargin = m.margin();
            }
        } else {
            HirRangeBounds.ArrayEndMargin m =
                    HirRangeBounds.detectSymbolicArrayEndMargin(boundExpr, false, flow.arrayLenVar);
            if (m == null) {
                return false;
            }
            arrId = m.arrVarId();
            endMargin = m.margin();
        }
        if (clobbered.contains(arrId)) {
            return false;
        }
        long totalMargin = k + endMargin;
        if (totalMargin >= 1L) {
            flow.addArrLenMargin(lv.var().id(), arrId, totalMargin, guardId);
            return true;
        }
        return false;
    }

    private static void refineByRangeContains(
            HirExpr recv,
            HirExpr arg,
            boolean truth,
            Flow flow,
            int guardId,
            Set<Integer> clobbered) {
        Set<Integer> argMod = new HashSet<>();
        SccpFlowState.collectModifiedVarsExpr(arg, argMod);
        Set<Integer> recvBad = unionVars(clobbered, argMod);
        if (mentionsAnyVar(recv, recvBad) || mentionsAnyVar(arg, clobbered)) {
            return;
        }
        HirRangeBounds rb = rangeBoundsOfExpr(recv, flow);
        if (rb == null) {
            return;
        }
        HirExpr au = HirRangeBounds.unwrap(arg);
        if (!(au instanceof HirExpr.VarRead av) || !SccpFlowState.isTrackable(av.var())) {
            return;
        }
        if (!IntBounds.isDiscreteIntegral(av.var().primitiveKind())) {
            return;
        }
        IntBounds cur = flow.boundsOfVar(av.var());
        IntBounds refined = rb.refineContains(cur, truth);
        flow.putGuardedBounds(av.var().id(), refined, av.var().primitiveKind(), guardId);
        if (flow.reachable
                && truth
                && rb.symbolicArrVarId() != null
                && !recvBad.contains(rb.symbolicArrVarId())) {
            flow.addArrLenMargin(
                    av.var().id(), rb.symbolicArrVarId(), rb.symbolicArrMargin(), guardId);
        }
    }

    static HirRangeBounds rangeBoundsOfExpr(HirExpr expr, Flow flow) {
        if (expr == null) {
            return null;
        }
        HirExpr cur = HirRangeBounds.unwrap(expr);
        if (cur instanceof HirExpr.VarRead vr && SccpFlowState.isTrackable(vr.var())) {
            Lat lat = flow.env.get(vr.var().id());
            return lat != null ? lat.rangeBounds() : null;
        }
        HirExpr.Intrinsic rngIn = HirMatchers.asRange(cur);
        if (rngIn != null) {
            HirIntrinsic.Range r = HirMatchers.range(rngIn);
            if (IntBounds.isDiscreteIntegral(r.elemKind())) {
                HirExpr start = r.start(rngIn.args());
                HirExpr end = r.end(rngIn.args());
                IntBounds lo = SccpFlowState.exprBounds(start, flow);
                IntBounds hi = SccpFlowState.exprBounds(end, flow);
                HirRangeBounds.ArrayEndMargin endM =
                        HirRangeBounds.detectSymbolicArrayEndMargin(
                                end, r.inclusive(), flow.arrayLenVar);
                return HirRangeBounds.of(
                        lo,
                        hi,
                        r.inclusive(),
                        null,
                        r.elemKind(),
                        endM != null ? endM.arrVarId() : null,
                        endM != null ? endM.margin() : 0L);
            }
        }
        HirExpr.Call c = HirMatchers.asCoreMethod(cur);
        if (c != null) {
            HirCallTarget.CoreMethod cm = HirMatchers.coreMethod(c);
            HirRangeBounds inner = rangeBoundsOfExpr(c.receiver(), flow);
            if (inner == null) return null;
            if ("reversed".equals(cm.memberName()) && c.args().isEmpty()) {
                return inner.reversed();
            }
            if ("step".equals(cm.memberName()) && c.args().size() == 1) {
                return inner.withStep(SccpFlowState.exprBounds(c.argExpr(0), flow));
            }
        }
        return null;
    }

    static boolean endsInThrow(HirExpr expr) {
        if (expr instanceof HirExpr.Throw) return true;
        return expr instanceof HirExpr.Block b
                && !b.statements().isEmpty()
                && b.statements().get(b.statements().size() - 1) instanceof HirExpr.Throw;
    }

    static HirExpr unwrapPure(HirExpr expr) {
        return HirRewriter.unwrapTransparent(expr);
    }

    static Eval evalIf(HirSccpPass.Runner r, HirExpr.If i, Flow flow, boolean rewriting) {
        Eval cond = r.eval(i.cond(), flow, rewriting);
        if (!flow.reachable) {
            return new Eval(
                    rewriting && cond.expr() != i.cond()
                            ? new HirExpr.If(cond.expr(), i.thenBranch(), i.elseBranch(), i.meta())
                            : i,
                    Lat.TOP);
        }
        if (cond.lat().isConst()) {
            return foldKnownIf(r, i, cond, Truth.test(cond.lat().value()), flow, rewriting);
        }

        int guardId = r.allocGuardId();
        Flow thenFlow = flow.copy();
        Flow elseFlow = flow.copy();
        refineByCondition(cond.expr(), true, thenFlow, guardId);
        refineByCondition(cond.expr(), false, elseFlow, guardId);
        if (!thenFlow.reachable && elseFlow.reachable) {
            return foldKnownIf(r, i, cond, false, flow, rewriting);
        }
        if (thenFlow.reachable && !elseFlow.reachable) {
            return foldKnownIf(r, i, cond, true, flow, rewriting);
        }

        Eval thenRes = r.eval(i.thenBranch(), thenFlow, rewriting);
        Eval elseRes =
                i.elseBranch() != null
                        ? r.eval(i.elseBranch(), elseFlow, rewriting)
                        : new Eval(null, Lat.ofConst(null, PrimitiveKind.NONE));
        flow.copyFrom(Flow.join(thenFlow, elseFlow));
        Lat thenLat =
                thenFlow.reachable
                        ? SccpLattice.coerceResultLat(thenRes.lat(), -1, i.meta())
                        : Lat.TOP;
        Lat elseLat =
                elseFlow.reachable
                        ? SccpLattice.coerceResultLat(elseRes.lat(), -1, i.meta())
                        : Lat.TOP;
        Lat resLat = Lat.meet(thenLat, elseLat);
        if (!rewriting) return new Eval(i, resLat);
        HirExpr.If rebuilt =
                (cond.expr() == i.cond()
                                && thenRes.expr() == i.thenBranch()
                                && elseRes.expr() == i.elseBranch())
                        ? i
                        : new HirExpr.If(cond.expr(), thenRes.expr(), elseRes.expr(), i.meta());
        if (resLat.isConst()
                && i.meta().checkedType() == null
                && isPureNothrowTerminating(rebuilt, r.module())) {
            HirExpr.Const folded =
                    HirConstFolder.convertConstToKind(
                            resLat.value(), resLat.kind(), i.meta().kind(), i.meta());
            if (folded != null) {
                r.rewrites()[0]++;
                return new Eval(folded, HirSccpPass.Runner.latOfConst(folded));
            }
        }
        PrimitiveKind ik = rebuilt.meta().kind();
        HirExpr annotated = SccpFlowState.attachBounds(rebuilt, resLat.boundsFor(ik), ik, true);
        return new Eval(annotated, resLat);
    }

    private static Eval foldKnownIf(
            HirSccpPass.Runner r,
            HirExpr.If i,
            Eval cond,
            boolean takeThen,
            Flow flow,
            boolean rewriting) {
        HirExpr rawChosen = takeThen ? i.thenBranch() : i.elseBranch();
        Eval chosen =
                rawChosen != null
                        ? r.eval(rawChosen, flow, rewriting)
                        : new Eval(null, Lat.ofConst(null, PrimitiveKind.NONE));
        Lat resLat = SccpLattice.coerceResultLat(chosen.lat(), -1, i.meta());
        if (!rewriting) return new Eval(i, resLat);
        return rebuildKnownIf(i, cond, chosen, takeThen, resLat, r.module(), r.rewrites());
    }

    /** Rewrites an {@code if} whose condition is known, once its chosen branch is evaluated. */
    static Eval rebuildKnownIf(
            HirExpr.If i,
            Eval cond,
            Eval chosen,
            boolean takeThen,
            Lat resLat,
            HirModule module,
            int[] rewrites) {
        HirExpr adapted = HirConstFolder.adaptIfBranch(chosen.expr(), i.meta());
        if (adapted != null) {
            if (cond.expr() instanceof HirExpr.Const
                    || isPureNothrowTerminating(cond.expr(), module)) {
                rewrites[0]++;
                return new Eval(adapted, resLat);
            }
            if (adapted.meta().kind() == i.meta().kind()
                    && adapted.meta().wideningRank() < 0
                    && i.meta().wideningRank() < 0) {
                rewrites[0]++;
                return new Eval(
                        new HirExpr.Block(
                                List.of(cond.expr(), adapted),
                                false,
                                new String[0],
                                List.of(),
                                -1,
                                i.meta()),
                        resLat);
            }
        }
        HirExpr nt = takeThen ? chosen.expr() : i.thenBranch();
        HirExpr ne = takeThen ? i.elseBranch() : chosen.expr();
        HirExpr.If rebuilt =
                (cond.expr() == i.cond() && nt == i.thenBranch() && ne == i.elseBranch())
                        ? i
                        : new HirExpr.If(cond.expr(), nt, ne, i.meta());
        PrimitiveKind ik = rebuilt.meta().kind();
        HirExpr annotated = SccpFlowState.attachBounds(rebuilt, resLat.boundsFor(ik), ik, true);
        return new Eval(annotated, resLat);
    }

    static Eval evalLogic(HirSccpPass.Runner r, HirExpr.Logic l, Flow flow, boolean rewriting) {
        HirModule module = r.module();
        int[] rewrites = r.rewrites();
        Eval left = r.eval(l.left(), flow, rewriting);
        if (!flow.reachable) return new Eval(l, Lat.TOP);
        if (left.lat().isConst()) {
            boolean lv = Truth.test(left.lat().value());
            boolean shortCircuit =
                    (l.op() == HirExpr.LogicOp.AND && !lv) || (l.op() == HirExpr.LogicOp.OR && lv);
            if (shortCircuit) {
                Lat resLat = Lat.ofConst(lv, PrimitiveKind.BOOL);
                if (rewriting) {
                    HirExpr bc =
                            new HirExpr.Const(
                                    lv, l.meta().withKind(PrimitiveKind.BOOL).withWideningRank(-1));
                    if (left.expr() instanceof HirExpr.Const
                            || isPureNothrowTerminating(left.expr(), module)) {
                        rewrites[0]++;
                        return new Eval(bc, resLat);
                    }
                    if (l.meta().wideningRank() < 0) {
                        rewrites[0]++;
                        return new Eval(
                                new HirExpr.Block(
                                        List.of(left.expr(), bc),
                                        false,
                                        new String[0],
                                        List.of(),
                                        -1,
                                        bc.meta()),
                                resLat);
                    }
                }
                return new Eval(l, resLat);
            }
            Eval right = r.eval(l.right(), flow, rewriting);
            Lat resLat =
                    right.lat().isConst()
                            ? Lat.ofConst(Truth.test(right.lat().value()), PrimitiveKind.BOOL)
                            : Lat.BOTTOM;
            if (rewriting
                    && (left.expr() instanceof HirExpr.Const
                            || isPureNothrowTerminating(left.expr(), module))
                    && right.expr().meta().kind() == PrimitiveKind.BOOL
                    && l.meta().wideningRank() < 0) {
                rewrites[0]++;
                return new Eval(right.expr(), resLat);
            }
            HirExpr.Logic rebuilt =
                    (rewriting && (left.expr() != l.left() || right.expr() != l.right()))
                            ? new HirExpr.Logic(
                                    l.op(), left.expr(), right.expr(), l.rightNarrowed(), l.meta())
                            : l;
            return new Eval(rebuilt, resLat);
        }
        int guardId = r.allocGuardId();
        Flow rightFlow = flow.copy();
        refineByCondition(left.expr(), l.op() == HirExpr.LogicOp.AND, rightFlow, guardId);
        Eval right = r.eval(l.right(), rightFlow, rewriting);
        flow.copyFrom(Flow.join(flow, rightFlow));
        if (right.lat().isConst()
                && l.meta().checkedType() == null
                && l.meta().wideningRank() < 0) {
            boolean rv = Truth.test(right.lat().value());
            boolean neutral =
                    (l.op() == HirExpr.LogicOp.AND && rv) || (l.op() == HirExpr.LogicOp.OR && !rv);
            boolean absorbing =
                    (l.op() == HirExpr.LogicOp.AND && !rv) || (l.op() == HirExpr.LogicOp.OR && rv);
            if (neutral
                    && left.expr().meta().kind() == PrimitiveKind.BOOL
                    && (right.expr() instanceof HirExpr.Const
                            || isPureNothrowTerminating(right.expr(), module))) {
                if (rewriting) {
                    rewrites[0]++;
                    return new Eval(left.expr(), left.lat());
                }
                return new Eval(l, left.lat());
            }
            if (absorbing
                    && (left.expr() instanceof HirExpr.Const
                            || isPureNothrowTerminating(left.expr(), module))
                    && (right.expr() instanceof HirExpr.Const
                            || isPureNothrowTerminating(right.expr(), module))) {
                Lat resLat = Lat.ofConst(rv, PrimitiveKind.BOOL);
                if (rewriting) {
                    rewrites[0]++;
                    return new Eval(
                            new HirExpr.Const(
                                    rv, l.meta().withKind(PrimitiveKind.BOOL).withWideningRank(-1)),
                            resLat);
                }
                return new Eval(l, resLat);
            }
        }
        HirExpr.Logic rebuilt =
                (rewriting && (left.expr() != l.left() || right.expr() != l.right()))
                        ? new HirExpr.Logic(
                                l.op(), left.expr(), right.expr(), l.rightNarrowed(), l.meta())
                        : l;
        return new Eval(rebuilt, Lat.BOTTOM);
    }
}
