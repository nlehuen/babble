package org.babblelang.opt.hir;

import static org.babblelang.opt.HirEffectAnalysis.isPureNothrowTerminating;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirMatchers;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.opt.HirEffectAnalysis;
import org.babblelang.opt.hir.HirSccpPass.Eval;
import org.babblelang.opt.hir.SccpFlowState.Flow;
import org.babblelang.opt.hir.SccpLattice.Lat;

/**
 * {@code -O2} CVRP bounds transfer and {@code nothrow} promotion for {@code java.lang.String}
 * indexing/slicing ({@code length}, {@code isEmpty}, {@code charAt}, 1- and 2-argument {@code
 * substring}; {@code BIP096-I6}) and integral {@code java.lang.Math} calls.
 *
 * <p>Registered in {@code CoverageScopes.O2_OPTIMIZER_CLASSES} so {@code -O2}-only range transfer
 * rules are credited exclusively by {@code -O2}.
 */
final class HirBoundsTransferStrings {
    private HirBoundsTransferStrings() {}

    static boolean isStringBoundsCall(HirCallTarget.JavaMethod jt, int argCount) {
        if (jt.target().isStatic()) {
            return false;
        }
        Method m = jt.target().method();
        if (m.getDeclaringClass() != String.class) {
            return false;
        }
        String name = m.getName();
        return ("charAt".equals(name) && argCount == 1)
                || ("substring".equals(name) && (argCount == 1 || argCount == 2));
    }

    static boolean isStringLengthCall(HirExpr expr) {
        return expr instanceof HirExpr.Call c
                && c.args().isEmpty()
                && c.target() instanceof HirCallTarget.JavaMethod jm
                && !jm.target().isStatic()
                && jm.target().method().getDeclaringClass() == String.class
                && "length".equals(jm.target().method().getName())
                && HirEffectAnalysis.isNonNull(c.receiver());
    }

    static boolean isStringIsEmptyCall(HirExpr expr) {
        return expr instanceof HirExpr.Call c
                && c.args().isEmpty()
                && c.target() instanceof HirCallTarget.JavaMethod jm
                && !jm.target().isStatic()
                && jm.target().method().getDeclaringClass() == String.class
                && "isEmpty".equals(jm.target().method().getName())
                && HirEffectAnalysis.isNonNull(c.receiver());
    }

    static boolean isStringSubstring2Call(HirExpr expr) {
        if (!(expr instanceof HirExpr.Call c)
                || c.args().size() != 2
                || c.args().get(0).spread()
                || c.args().get(1).spread()
                || !(c.target() instanceof HirCallTarget.JavaMethod jm)
                || jm.target().isStatic()) {
            return false;
        }
        Method m = jm.target().method();
        return m.getDeclaringClass() == String.class
                && "substring".equals(m.getName())
                && m.getParameterCount() == 2
                && HirEffectAnalysis.isNonNull(c.receiver());
    }

    static Eval evalStringMethodCall(
            HirSccpPass.Runner r,
            HirExpr.Call origCall,
            HirExpr.Call call,
            HirCallTarget.JavaMethod jt,
            Eval recvEval,
            List<Eval> argEvals,
            Flow preArgsFlow,
            Flow flow,
            boolean rewriting) {
        if (jt.target().isStatic()) {
            return null;
        }
        Method m = jt.target().method();
        if (m.getDeclaringClass() != String.class
                || !HirEffectAnalysis.isNonNull(call.receiver())) {
            return null;
        }
        for (HirCallArg arg : call.args()) {
            if (arg.spread()) {
                return null;
            }
        }
        String name = m.getName();
        int paramCount = m.getParameterCount();
        if ("length".equals(name) && paramCount == 0) {
            return evalStringLength(r, call, flow, rewriting);
        }
        if ("isEmpty".equals(name) && paramCount == 0) {
            return evalStringIsEmpty(r, call, flow, rewriting);
        }
        if ("charAt".equals(name) && paramCount == 1) {
            return evalStringCharAt(
                    r, origCall, call, recvEval, argEvals.get(0), preArgsFlow, flow, rewriting);
        }
        if ("substring".equals(name) && paramCount == 1) {
            return evalStringSubstring1(
                    r, origCall, call, recvEval, argEvals.get(0), preArgsFlow, flow, rewriting);
        }
        if ("substring".equals(name) && paramCount == 2) {
            return evalStringSubstring2(
                    r, origCall, call, recvEval, argEvals, preArgsFlow, flow, rewriting);
        }
        return null;
    }

    private static HirExpr.Call ensureTotalZeroArgStringMeta(
            HirSccpPass.Runner r, HirExpr.Call call, boolean rewriting) {
        if (!rewriting || call.meta().checkedType() != null) {
            return call;
        }
        EffectSet oldFx = call.meta().effects();
        EffectSet newFx = oldFx.withInferredNothrowAndTerminating();
        if (newFx.equals(oldFx)) {
            return call;
        }
        r.rewrites()[0]++;
        return call.withMeta(call.meta().withEffects(newFx));
    }

    private static Eval evalStringLength(
            HirSccpPass.Runner r, HirExpr.Call call, Flow flow, boolean rewriting) {
        HirExpr.Call cur = ensureTotalZeroArgStringMeta(r, call, rewriting);
        HirExpr ru = HirRangeBounds.unwrap(cur.receiver());
        int minLen = 0;
        if (ru instanceof HirExpr.VarRead vr && SccpFlowState.isTrackable(vr.var())) {
            Integer cl = flow.constArrayLen.get(vr.var().id());
            if (cl != null) {
                Lat cLat = Lat.ofConst(cl, PrimitiveKind.INT);
                if (rewriting
                        && cur.meta().checkedType() == null
                        && cur.meta().wideningRank() < 0
                        && isPureNothrowTerminating(cur.receiver(), r.module())) {
                    HirExpr.Const folded =
                            new HirExpr.Const(
                                    cl, ExprMeta.of(cur.meta().line(), PrimitiveKind.INT));
                    return r.commitFold(cur, folded, true);
                }
                return new Eval(cur, cLat);
            }
            minLen = flow.minLengthOf(vr.var().id());
        }
        HirExpr annotated =
                SccpFlowState.attachBounds(
                        cur, IntBounds.NON_NEGATIVE_INT, PrimitiveKind.INT, rewriting);
        IntBounds latBounds =
                minLen > 0 ? IntBounds.of(minLen, Integer.MAX_VALUE) : IntBounds.NON_NEGATIVE_INT;
        return new Eval(annotated, Lat.ofBounds(latBounds, PrimitiveKind.INT));
    }

    private static Eval evalStringIsEmpty(
            HirSccpPass.Runner r, HirExpr.Call call, Flow flow, boolean rewriting) {
        HirExpr.Call cur = ensureTotalZeroArgStringMeta(r, call, rewriting);
        HirExpr ru = HirRangeBounds.unwrap(cur.receiver());
        if (ru instanceof HirExpr.VarRead vr && SccpFlowState.isTrackable(vr.var())) {
            Integer cl = flow.constArrayLen.get(vr.var().id());
            Boolean known =
                    cl != null
                            ? Boolean.valueOf(cl == 0)
                            : (flow.minLengthOf(vr.var().id()) > 0 ? Boolean.FALSE : null);
            if (known != null) {
                Lat cLat = Lat.ofConst(known, PrimitiveKind.BOOL);
                if (rewriting
                        && cur.meta().checkedType() == null
                        && cur.meta().wideningRank() < 0
                        && flow.guardedVars.get(vr.var().id()) == null
                        && isPureNothrowTerminating(cur.receiver(), r.module())) {
                    HirExpr.Const folded =
                            new HirExpr.Const(
                                    known, ExprMeta.of(cur.meta().line(), PrimitiveKind.BOOL));
                    return r.commitFold(cur, folded, true);
                }
                return new Eval(cur, cLat);
            }
        }
        return cur != call ? new Eval(cur, Lat.BOTTOM) : null;
    }

    private static Eval evalStringCharAt(
            HirSccpPass.Runner r,
            HirExpr.Call origCall,
            HirExpr.Call call,
            Eval recvEval,
            Eval idxEval,
            Flow preArgsFlow,
            Flow flow,
            boolean rewriting) {
        if (call.meta().checkedType() != null) {
            return null;
        }
        IntBounds idxB = idxEval.lat().boundsFor(PrimitiveKind.INT);
        HirExpr origIdx = origCall.argExpr(0);
        boolean proven =
                isConstStringIndexInBounds(recvEval.expr(), idxB)
                        || SccpFlowState.isProvenArrayIndexInBounds(
                                recvEval.expr(), idxEval.expr(), origIdx, idxB, preArgsFlow, flow);
        HirExpr.Call out =
                promoteNothrowIfProven(r, origCall, call, recvEval.expr(), proven, flow, rewriting);
        return new Eval(out, Lat.ofBounds(IntBounds.full(PrimitiveKind.CHAR), PrimitiveKind.CHAR));
    }

    private static Eval evalStringSubstring1(
            HirSccpPass.Runner r,
            HirExpr.Call origCall,
            HirExpr.Call call,
            Eval recvEval,
            Eval startEval,
            Flow preArgsFlow,
            Flow flow,
            boolean rewriting) {
        String chk = call.meta().checkedType();
        if (chk != null && !"string|string|".equals(chk)) {
            return null;
        }
        IntBounds startB = startEval.lat().boundsFor(PrimitiveKind.INT);
        HirExpr origStart = origCall.argExpr(0);
        Set<Integer> argsMod = new HashSet<>();
        HirEffectAnalysis.collectModifiedVars(origStart, argsMod);
        boolean proven =
                isProvenZeroToStringLen(
                        recvEval.expr(),
                        startEval.expr(),
                        origStart,
                        startB,
                        argsMod,
                        preArgsFlow,
                        flow);
        HirExpr.Call out =
                promoteNothrowIfProven(r, origCall, call, recvEval.expr(), proven, flow, rewriting);
        return new Eval(out, Lat.BOTTOM);
    }

    private static Eval evalStringSubstring2(
            HirSccpPass.Runner r,
            HirExpr.Call origCall,
            HirExpr.Call call,
            Eval recvEval,
            List<Eval> argEvals,
            Flow preArgsFlow,
            Flow flow,
            boolean rewriting) {
        String chk = call.meta().checkedType();
        if (chk != null && !"string|string|".equals(chk)) {
            return null;
        }
        Eval startEval = argEvals.get(0);
        Eval endEval = argEvals.get(1);
        IntBounds startB = startEval.lat().boundsFor(PrimitiveKind.INT);
        IntBounds endB = endEval.lat().boundsFor(PrimitiveKind.INT);
        HirExpr origStart = origCall.argExpr(0);
        HirExpr origEnd = origCall.argExpr(1);
        Set<Integer> arg1Mod = new HashSet<>();
        HirEffectAnalysis.collectModifiedVars(origEnd, arg1Mod);
        Set<Integer> argsMod = new HashSet<>(arg1Mod);
        HirEffectAnalysis.collectModifiedVars(origStart, argsMod);
        boolean proven =
                isProvenSubstringRangeInBounds(
                        recvEval.expr(),
                        startEval.expr(),
                        origStart,
                        startB,
                        endEval.expr(),
                        origEnd,
                        endB,
                        arg1Mod,
                        argsMod,
                        preArgsFlow,
                        flow);
        HirExpr.Call out =
                promoteNothrowIfProven(r, origCall, call, recvEval.expr(), proven, flow, rewriting);
        return new Eval(out, Lat.BOTTOM);
    }

    private static boolean isConstStringIndexInBounds(HirExpr recvExpr, IntBounds idxB) {
        if (idxB == null || !idxB.isNonNegative()) {
            return false;
        }
        HirExpr ru = HirRangeBounds.unwrap(recvExpr);
        return ru instanceof HirExpr.Const c
                && c.value() instanceof String s
                && idxB.max() < (long) s.length();
    }

    /** Proves {@code 0 <= idx <= s.length()} for 1-arg {@code substring(idx)} and {@code end}. */
    private static boolean isProvenZeroToStringLen(
            HirExpr recvExpr,
            HirExpr idxExpr,
            HirExpr origIdxExpr,
            IntBounds idxB,
            Set<Integer> argsMod,
            Flow preArgsFlow,
            Flow flow) {
        if (idxB == null || !idxB.isNonNegative()) {
            return false;
        }
        HirExpr ru = HirRangeBounds.unwrap(recvExpr);
        if (ru instanceof HirExpr.Const c && c.value() instanceof String s) {
            return idxB.max() <= (long) s.length();
        }
        if (!(ru instanceof HirExpr.VarRead recvRead)
                || !SccpFlowState.isTrackable(recvRead.var())) {
            return false;
        }
        int recvId = recvRead.var().id();
        if (argsMod.contains(recvId)) {
            return idxB.max() <= (long) (preArgsFlow != null ? preArgsFlow.minLengthOf(recvId) : 0);
        }
        if (idxB.max() <= (long) flow.minLengthOf(recvId)) {
            return true;
        }
        HirExpr iu = HirRangeBounds.unwrap(idxExpr);
        if (isSameLengthExpr(iu, recvId, flow)) {
            return true;
        }
        if (SccpFlowState.isProvenArrayIndexInBounds(
                recvExpr, idxExpr, origIdxExpr, idxB, preArgsFlow, flow)) {
            return true;
        }
        // `v + k <= s.length()` when `v >= 0`, `k >= 1`, `v + k` is overflow-free, and
        // `marginBelowLengthOf(v, s) >= k` (e.g. `s.substring(i + 1)` inside `0..<s.length()`).
        if (iu instanceof HirExpr.Binary bin
                && bin.op() == HirExpr.BinaryOp.ADD
                && bin.meta().kind() == PrimitiveKind.INT) {
            if (checkInclusiveOffsetAdd(bin.left(), bin.right(), recvId, flow)
                    || checkInclusiveOffsetAdd(bin.right(), bin.left(), recvId, flow)) {
                return true;
            }
        }
        // `s.length() - k` when `k >= 1` and `idxB.isNonNegative()` already proved `>= 0`.
        if (iu instanceof HirExpr.Binary bin
                && bin.op() == HirExpr.BinaryOp.SUB
                && bin.meta().kind() == PrimitiveKind.INT
                && isSameLengthExpr(bin.left(), recvId, flow)) {
            IntBounds kb = SccpFlowState.exprBounds(bin.right(), flow);
            if (kb != null && kb.min() >= 1L && kb.max() <= Integer.MAX_VALUE) {
                return true;
            }
        }
        return false;
    }

    private static boolean checkInclusiveOffsetAdd(
            HirExpr varSide, HirExpr constSide, int recvId, Flow flow) {
        HirExpr vu = HirRangeBounds.unwrap(varSide);
        if (!(vu instanceof HirExpr.VarRead vr)
                || !SccpFlowState.isTrackable(vr.var())
                || vr.var().primitiveKind() != PrimitiveKind.INT) {
            return false;
        }
        IntBounds kb = SccpFlowState.exprBounds(constSide, flow);
        if (kb == null || !kb.isConstant() || kb.min() < 1L || kb.min() > Integer.MAX_VALUE) {
            return false;
        }
        IntBounds vb = SccpFlowState.exprBounds(vr, flow);
        if (vb == null || !vb.isNonNegative()) {
            return false;
        }
        if ((long) vb.max() + kb.min() > (long) Integer.MAX_VALUE) {
            return false;
        }
        return flow.marginBelowLengthOf(vr.var().id(), recvId) >= kb.min();
    }

    /** Proves {@code 0 <= start <= end <= s.length()} for 2-arg {@code substring(start, end)}. */
    private static boolean isProvenSubstringRangeInBounds(
            HirExpr recvExpr,
            HirExpr startExpr,
            HirExpr origStartExpr,
            IntBounds startB,
            HirExpr endExpr,
            HirExpr origEndExpr,
            IntBounds endB,
            Set<Integer> arg1Mod,
            Set<Integer> argsMod,
            Flow preArgsFlow,
            Flow flow) {
        if (startB == null
                || endB == null
                || !startB.isNonNegative()
                || !isProvenZeroToStringLen(
                        recvExpr, endExpr, origEndExpr, endB, argsMod, preArgsFlow, flow)) {
            return false;
        }
        // 1. Interval ordering (`start.max <= end.min`, evaluated at each argument's own program
        // point so side effects in `end` cannot spoof `startB`).
        if (startB.max() <= endB.min()) {
            return true;
        }
        // Symbolic relations require `end` not to clobber any variable mentioned by `start` or
        // `recv`.
        HirExpr ru = HirRangeBounds.unwrap(recvExpr);
        int recvId =
                (ru instanceof HirExpr.VarRead vr && SccpFlowState.isTrackable(vr.var()))
                        ? vr.var().id()
                        : -1;
        if ((recvId >= 0 && argsMod.contains(recvId)) || mentionsAnyVar(startExpr, arg1Mod)) {
            return false;
        }
        HirExpr su = HirRangeBounds.unwrap(startExpr);
        HirExpr eu = HirRangeBounds.unwrap(endExpr);
        // 2. `end` is `s.length()` (or an alias `n = s.length()`) and `0 <= start <= s.length()`.
        if (recvId >= 0
                && isSameLengthExpr(eu, recvId, flow)
                && isProvenZeroToStringLen(
                        recvExpr, startExpr, origStartExpr, startB, argsMod, preArgsFlow, flow)) {
            return true;
        }
        // 3. `start == v` and `end == v` or `end == v + k` (`k >= 0`, overflow-free).
        if (su instanceof HirExpr.VarRead sv
                && SccpFlowState.isTrackable(sv.var())
                && sv.var().primitiveKind() == PrimitiveKind.INT) {
            if (eu instanceof HirExpr.VarRead ev && ev.var().id() == sv.var().id()) {
                return true;
            }
            if (eu instanceof HirExpr.Binary bin
                    && bin.op() == HirExpr.BinaryOp.ADD
                    && bin.meta().kind() == PrimitiveKind.INT) {
                if (isVarPlusNonNegConst(bin.left(), bin.right(), sv.var().id(), startB, flow)
                        || isVarPlusNonNegConst(
                                bin.right(), bin.left(), sv.var().id(), startB, flow)) {
                    return true;
                }
            }
            // 4. `end == s.length() - k` (`k >= 1`) and `marginBelowLengthOf(start, s) >= k`.
            if (recvId >= 0
                    && eu instanceof HirExpr.Binary bin
                    && bin.op() == HirExpr.BinaryOp.SUB
                    && bin.meta().kind() == PrimitiveKind.INT
                    && isSameLengthExpr(bin.left(), recvId, flow)) {
                IntBounds kb = SccpFlowState.exprBounds(bin.right(), flow);
                if (kb != null
                        && kb.isConstant()
                        && kb.min() >= 1L
                        && flow.marginBelowLengthOf(sv.var().id(), recvId) >= kb.min()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isVarPlusNonNegConst(
            HirExpr varSide, HirExpr constSide, int varId, IntBounds startB, Flow flow) {
        HirExpr vu = HirRangeBounds.unwrap(varSide);
        if (!(vu instanceof HirExpr.VarRead vr) || vr.var().id() != varId) {
            return false;
        }
        IntBounds kb = SccpFlowState.exprBounds(constSide, flow);
        return kb != null
                && kb.isConstant()
                && kb.min() >= 0L
                && kb.min() <= Integer.MAX_VALUE
                && (long) startB.max() + kb.min() <= (long) Integer.MAX_VALUE;
    }

    private static boolean isSameLengthExpr(HirExpr expr, int recvId, Flow flow) {
        Integer lenId = HirRangeBounds.detectArraySizeExpr(expr, flow.arrayLenVar);
        return lenId != null
                && (lenId == recvId || Objects.equals(lenId, flow.sameLenArr.get(recvId)));
    }

    private static boolean mentionsAnyVar(HirExpr expr, Set<Integer> vars) {
        if (expr == null || vars.isEmpty()) {
            return false;
        }
        boolean[] found = {false};
        scanVars(expr, vars, found);
        return found[0];
    }

    private static void scanVars(HirExpr expr, Set<Integer> vars, boolean[] found) {
        if (expr == null || found[0]) {
            return;
        }
        if (expr instanceof HirExpr.VarRead vr && vars.contains(vr.var().id())) {
            found[0] = true;
            return;
        }
        expr.forEachChild(c -> scanVars(c, vars, found));
    }

    private static HirExpr.Call promoteNothrowIfProven(
            HirSccpPass.Runner r,
            HirExpr.Call origCall,
            HirExpr.Call call,
            HirExpr recvExpr,
            boolean proven,
            Flow flow,
            boolean rewriting) {
        if (!rewriting) {
            return call;
        }
        boolean alreadyNothrow = call.meta().effects().isNothrow();
        if (!proven && !alreadyNothrow) {
            return call;
        }
        HirExpr newRecv =
                proven
                        ? SccpFlowState.anchorIfGuarded(recvExpr, origCall.receiver(), flow, true)
                        : preservePriorBoundsAnchor(recvExpr, origCall.receiver());
        List<HirCallArg> newArgs = null;
        for (int i = 0; i < call.args().size(); i++) {
            HirCallArg curArg = call.args().get(i);
            HirExpr origArg = origCall.argExpr(i);
            HirExpr anchored =
                    proven
                            ? SccpFlowState.anchorIfGuarded(curArg.value(), origArg, flow, true)
                            : preservePriorBoundsAnchor(curArg.value(), origArg);
            if (anchored != curArg.value()) {
                if (newArgs == null) {
                    newArgs = new ArrayList<>(call.args());
                }
                newArgs.set(i, curArg.withValue(anchored));
            }
        }
        EffectSet oldFx = call.meta().effects();
        EffectSet newFx = oldFx.withInferredNothrowAndTerminating();
        boolean clearRedundantStringCheck = "string|string|".equals(call.meta().checkedType());
        boolean fxChanged = !newFx.equals(oldFx) || clearRedundantStringCheck;
        if (fxChanged) {
            r.rewrites()[0]++;
        }
        HirExpr.Call updated = call;
        if (newRecv != call.receiver() || newArgs != null) {
            updated =
                    updated.withReceiverAndArgs(
                            newRecv, newArgs != null ? newArgs : updated.args());
        }
        if (fxChanged) {
            ExprMeta nextMeta = updated.meta().withEffects(newFx);
            if (clearRedundantStringCheck) {
                nextMeta = nextMeta.withCheckedType(null);
            }
            updated = updated.withMeta(nextMeta);
        }
        return updated;
    }

    private static HirExpr preservePriorBoundsAnchor(HirExpr cur, HirExpr orig) {
        HirExpr.Annotation pa = HirMatchers.asNarrow(orig);
        if (pa != null && HirMatchers.narrow(pa).narrowKind() == HirExpr.NarrowKind.BOUNDS) {
            return cur == pa.operand() ? pa : pa.withOperand(cur);
        }
        return cur;
    }

    /**
     * Evaluates and optionally simplifies {@code java.lang.Math.abs}, {@code min}, and {@code max}
     * on integral scalars using inferred {@link IntBounds}.
     */
    static Eval evalIntegralMathCall(
            HirExpr.Call call,
            HirCallTarget.JavaMethod jm,
            List<Eval> argEvals,
            HirModule module,
            boolean rewriting,
            int[] rewrites) {
        Method m = jm.target().method();
        if (m.getDeclaringClass() != Math.class) {
            return null;
        }
        PrimitiveKind rk = call.meta().kind();
        if (rk != PrimitiveKind.INT && rk != PrimitiveKind.LONG) {
            return null;
        }
        String name = m.getName();
        boolean pureReceiver =
                jm.pureStaticReceiver()
                        || call.receiver() == null
                        || isPureNothrowTerminating(call.receiver(), module);
        if ("abs".equals(name) && argEvals.size() == 1) {
            IntBounds xb = argEvals.get(0).lat().boundsFor(rk);
            if (xb == null) return null;
            HirExpr arg0 = call.argExpr(0);
            if (pureReceiver
                    && xb.isNonNegative()
                    && call.meta().checkedType() == null
                    && call.meta().wideningRank() < 0
                    && arg0.meta().kind() == rk
                    && arg0.meta().wideningRank() < 0) {
                if (rewriting) {
                    rewrites[0]++;
                    return new Eval(arg0, Lat.ofBounds(xb, rk));
                }
                return new Eval(call, Lat.ofBounds(xb, rk));
            }
            IntBounds outBounds = IntBounds.abs(xb, rk);
            if (pureReceiver
                    && outBounds != null
                    && outBounds.isConstant()
                    && call.meta().checkedType() == null
                    && call.meta().wideningRank() < 0
                    && isPureNothrowTerminating(arg0, module)) {
                Object val =
                        rk == PrimitiveKind.LONG
                                ? (Object) outBounds.min()
                                : (Object) (int) outBounds.min();
                if (rewriting) {
                    rewrites[0]++;
                    return new Eval(
                            new HirExpr.Const(val, call.meta().withBounds(outBounds)),
                            Lat.ofConst(val, rk));
                }
                return new Eval(call, Lat.ofConst(val, rk));
            }
            HirExpr annotated = SccpFlowState.attachBounds(call, outBounds, rk, rewriting);
            return new Eval(annotated, Lat.ofBounds(outBounds, rk));
        }
        if (("min".equals(name) || "max".equals(name)) && argEvals.size() == 2) {
            IntBounds ab = argEvals.get(0).lat().boundsFor(rk);
            IntBounds bb = argEvals.get(1).lat().boundsFor(rk);
            if (ab == null || bb == null) return null;
            boolean isMin = "min".equals(name);
            boolean chooseA = isMin ? ab.max() <= bb.min() : ab.min() >= bb.max();
            boolean chooseB = isMin ? bb.max() <= ab.min() : bb.min() >= ab.max();
            HirExpr arg0 = call.argExpr(0);
            HirExpr arg1 = call.argExpr(1);
            if (pureReceiver
                    && call.meta().checkedType() == null
                    && call.meta().wideningRank() < 0) {
                if (chooseA
                        && arg0.meta().kind() == rk
                        && arg0.meta().wideningRank() < 0
                        && isPureNothrowTerminating(arg1, module)) {
                    if (rewriting) {
                        rewrites[0]++;
                        return new Eval(arg0, Lat.ofBounds(ab, rk));
                    }
                    return new Eval(call, Lat.ofBounds(ab, rk));
                }
                if (chooseB
                        && arg1.meta().kind() == rk
                        && arg1.meta().wideningRank() < 0
                        && isPureNothrowTerminating(arg0, module)) {
                    if (rewriting) {
                        rewrites[0]++;
                        return new Eval(arg1, Lat.ofBounds(bb, rk));
                    }
                    return new Eval(call, Lat.ofBounds(bb, rk));
                }
            }
            IntBounds outBounds =
                    isMin
                            ? IntBounds.of(
                                    Math.min(ab.min(), bb.min()), Math.min(ab.max(), bb.max()))
                            : IntBounds.of(
                                    Math.max(ab.min(), bb.min()), Math.max(ab.max(), bb.max()));
            HirExpr annotated = SccpFlowState.attachBounds(call, outBounds, rk, rewriting);
            return new Eval(annotated, Lat.ofBounds(outBounds, rk));
        }
        return null;
    }
}
