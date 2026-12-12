package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirPattern;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirPurity;
import org.babblelang.opt.HirRewriter;

/**
 * Parameter-substitution safety checks and alpha-renaming helpers for {@link InlinePass} ({@code
 * BIP014-I2}, {@code BIP061-I2}).
 */
final class InlineSubstHelper {
    private InlineSubstHelper() {}

    static boolean isNoOpWidening(PrimitiveKind kind, int rank) {
        return rank >= 0 && kind.numericRank() == rank;
    }

    static boolean isSafeDirectFieldReceiver(
            HirExpr receiver, Set<Integer> assignedInCallArgs, Set<Integer> assignedInCallee) {
        HirExpr u = HirRewriter.unwrapTransparent(receiver);
        if (u instanceof HirExpr.ThisRef) {
            return true;
        }
        return u instanceof HirExpr.VarRead vr
                && !vr.var().cell()
                && (!vr.var().mayBeUndefined() || vr.var().definitelyDefined())
                && !assignedInCallArgs.contains(vr.var().id())
                && !assignedInCallee.contains(vr.var().id());
    }

    /**
     * Counts reads of {@code varId} in {@code stmts}, returning {@code 2} immediately if any read
     * occurs inside a loop ({@code while}/{@code for}) or more than once.
     */
    static int countParamUsesOutsideLoops(List<HirExpr> stmts, int varId) {
        int[] count = {0};
        for (HirExpr s : stmts) {
            countParamUses(s, varId, false, count);
            if (count[0] > 1) {
                return 2;
            }
        }
        return count[0];
    }

    private static void countParamUses(HirExpr expr, int varId, boolean inLoop, int[] count) {
        if (expr == null || count[0] > 1) {
            return;
        }
        if (expr instanceof HirExpr.VarRead vr && vr.var().id() == varId) {
            count[0] = inLoop ? 2 : count[0] + 1;
            return;
        }
        boolean childInLoop =
                inLoop || expr instanceof HirExpr.While || expr instanceof HirExpr.For;
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    countParamUses(child, varId, childInLoop, count);
                    return child;
                });
    }

    /**
     * Counts {@link HirExpr.ThisRef} occurrences for {@code clsId} in {@code stmts}, returning
     * {@code 2} if inside any loop or seen more than once.
     */
    static int countThisUsesOutsideLoops(List<HirExpr> stmts, int clsId) {
        int[] count = {0};
        for (HirExpr s : stmts) {
            countThisUses(s, clsId, false, count);
            if (count[0] > 1) {
                return 2;
            }
        }
        return count[0];
    }

    private static void countThisUses(HirExpr expr, int clsId, boolean inLoop, int[] count) {
        if (expr == null || count[0] > 1) {
            return;
        }
        if (expr instanceof HirExpr.ThisRef tr && tr.enclosingClassId() == clsId) {
            count[0] = inLoop ? 2 : count[0] + 1;
            return;
        }
        boolean childInLoop =
                inLoop || expr instanceof HirExpr.While || expr instanceof HirExpr.For;
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    countThisUses(child, clsId, childInLoop, count);
                    return child;
                });
    }

    private static final class SingleUseState {
        int count;
        boolean aborted;
        boolean sawSideEffectOrThrow;
    }

    /**
     * Returns true when primitive argument {@code arg} is pure/nothrow/terminating, reads no
     * variable or state mutated by later call arguments or {@code calleeFn}, and its corresponding
     * parameter {@code p} is read at most once and unconditionally in {@code calleeFn.body()}
     * before any impure/throwing operation ({@code BIP061-I2}).
     */
    static boolean isSafeSingleUsePureArg(
            HirFunction calleeFn,
            HirParam p,
            HirExpr arg,
            List<HirExpr> allArgs,
            int argIndex,
            Set<Integer> assignedInCallArgs,
            Set<Integer> assignedInCallee,
            HirModule module) {
        if (!(arg instanceof HirExpr.JavaMethodCall)
                || !calleeFn.effects().isPure()
                || !p.kind().isPrimitive()
                || arg.meta().checkedType() != null
                || arg.meta().kind() != p.kind()
                || !HirPurity.isPureNothrowTerminating(arg, module)) {
            return false;
        }
        for (int j = argIndex + 1; j < allArgs.size(); j++) {
            if (!HirPurity.isPureNothrowTerminating(allArgs.get(j), module)) {
                return false;
            }
        }
        boolean[] argVarsOk = {true};
        checkArgVarsSafe(arg, assignedInCallArgs, assignedInCallee, argVarsOk);
        if (!argVarsOk[0]) {
            return false;
        }
        SingleUseState st = new SingleUseState();
        for (HirExpr stmt : calleeFn.body()) {
            scanSingleUse(stmt, p.var().id(), false, module, st);
            if (st.aborted) {
                return false;
            }
        }
        return st.count == 1 && !st.aborted;
    }

    private static void checkArgVarsSafe(
            HirExpr expr,
            Set<Integer> assignedInCallArgs,
            Set<Integer> assignedInCallee,
            boolean[] ok) {
        if (expr == null || !ok[0]) {
            return;
        }
        if (expr instanceof HirExpr.VarRead vr) {
            HirVar v = vr.var();
            if (v == null
                    || v.cell()
                    || v.isCaptured()
                    || (v.mayBeUndefined() && !v.definitelyDefined())
                    || assignedInCallArgs.contains(v.id())
                    || assignedInCallee.contains(v.id())) {
                ok[0] = false;
                return;
            }
        }
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    checkArgVarsSafe(child, assignedInCallArgs, assignedInCallee, ok);
                    return child;
                });
    }

    private static void scanSingleUse(
            HirExpr expr, int varId, boolean inConditional, HirModule module, SingleUseState st) {
        if (expr == null || st.aborted) {
            return;
        }
        if (expr instanceof HirExpr.VarRead vr && vr.var().id() == varId) {
            if (inConditional
                    || st.sawSideEffectOrThrow
                    || st.count >= 1
                    || vr.meta().checkedType() != null
                    || (vr.meta().wideningRank() >= 0
                            && !isNoOpWidening(vr.meta().kind(), vr.meta().wideningRank()))) {
                st.aborted = true;
                return;
            }
            st.count++;
            return;
        }
        switch (expr) {
            case HirExpr.If i -> {
                scanSingleUse(i.cond(), varId, inConditional, module, st);
                if (!HirPurity.isPureNothrowTerminating(i.cond(), module)) {
                    st.sawSideEffectOrThrow = true;
                }
                scanSingleUse(i.thenBranch(), varId, true, module, st);
                scanSingleUse(i.elseBranch(), varId, true, module, st);
                st.sawSideEffectOrThrow = true;
            }
            case HirExpr.Match m -> {
                scanSingleUse(m.scrutinee(), varId, inConditional, module, st);
                if (!HirPurity.isPureNothrowTerminating(m.scrutinee(), module)) {
                    st.sawSideEffectOrThrow = true;
                }
                for (HirExpr.MatchArm arm : m.arms()) {
                    scanPatternSingleUse(arm.pattern(), varId, module, st);
                    scanSingleUse(arm.guard(), varId, true, module, st);
                    scanSingleUse(arm.body(), varId, true, module, st);
                }
                if (m.elseArm() != null) {
                    scanSingleUse(m.elseArm().body(), varId, true, module, st);
                }
                st.sawSideEffectOrThrow = true;
            }
            case HirExpr.Logic l -> {
                scanSingleUse(l.left(), varId, inConditional, module, st);
                if (!HirPurity.isPureNothrowTerminating(l.left(), module)) {
                    st.sawSideEffectOrThrow = true;
                }
                scanSingleUse(l.right(), varId, true, module, st);
                st.sawSideEffectOrThrow = true;
            }
            case HirExpr.SafeCall sc -> {
                scanSingleUse(sc.receiver(), varId, inConditional, module, st);
                st.sawSideEffectOrThrow = true;
                for (HirCallArg ca : sc.args()) {
                    scanSingleUse(ca.value(), varId, true, module, st);
                }
            }
            case HirExpr.JavaMethodCall jm -> {
                if (jm.receiver() != null
                        && (!jm.target().isStatic() || !jm.pureStaticReceiver())) {
                    scanSingleUse(jm.receiver(), varId, inConditional, module, st);
                    if (!HirPurity.isPureNothrowTerminating(jm.receiver(), module)) {
                        st.sawSideEffectOrThrow = true;
                    }
                }
                for (HirExpr arg : jm.args()) {
                    scanSingleUse(arg, varId, inConditional, module, st);
                    if (!HirPurity.isPureNothrowTerminating(arg, module)) {
                        st.sawSideEffectOrThrow = true;
                    }
                }
                if (!HirPurity.isPureNothrowTerminating(jm, module)) {
                    st.sawSideEffectOrThrow = true;
                }
            }
            case HirExpr.Block b -> {
                boolean subCond = inConditional || b.opensNamespaceScope();
                for (HirExpr stmt : b.statements()) {
                    scanSingleUse(stmt, varId, subCond, module, st);
                    if (st.aborted) {
                        return;
                    }
                    if (!HirPurity.isPureNothrowTerminating(stmt, module)) {
                        st.sawSideEffectOrThrow = true;
                    }
                }
            }
            case HirExpr.While w -> {
                scanSingleUse(w.cond(), varId, true, module, st);
                scanSingleUse(w.body(), varId, true, module, st);
                st.sawSideEffectOrThrow = true;
            }
            case HirExpr.For f -> {
                if (f.iterable() != null) {
                    scanSingleUse(f.iterable(), varId, true, module, st);
                }
                if (f.countedRange() != null) {
                    scanSingleUse(f.countedRange().start(), varId, true, module, st);
                    scanSingleUse(f.countedRange().end(), varId, true, module, st);
                    scanSingleUse(f.countedRange().step(), varId, true, module, st);
                }
                for (HirExpr s : f.body()) {
                    scanSingleUse(s, varId, true, module, st);
                }
                st.sawSideEffectOrThrow = true;
            }
            case HirExpr.Try t -> {
                for (HirExpr s : t.tryBody()) {
                    scanSingleUse(s, varId, true, module, st);
                }
                for (HirExpr.HirCatch cc : t.catches()) {
                    for (HirExpr s : cc.body()) {
                        scanSingleUse(s, varId, true, module, st);
                    }
                }
                for (HirExpr s : t.finallyBody()) {
                    scanSingleUse(s, varId, true, module, st);
                }
                st.sawSideEffectOrThrow = true;
            }
            case HirExpr.Literally ignored -> st.aborted = true;
            default -> {
                HirRewriter.rewriteChildren(
                        expr,
                        child -> {
                            scanSingleUse(child, varId, inConditional, module, st);
                            if (!HirPurity.isPureNothrowTerminating(child, module)) {
                                st.sawSideEffectOrThrow = true;
                            }
                            return child;
                        });
                if (!HirPurity.isPureNothrowTerminating(expr, module)) {
                    st.sawSideEffectOrThrow = true;
                }
            }
        }
    }

    private static void scanPatternSingleUse(
            HirPattern pat, int varId, HirModule module, SingleUseState st) {
        if (pat == null || st.aborted) {
            return;
        }
        switch (pat) {
            case HirPattern.ValueExpr v -> scanSingleUse(v.expr(), varId, true, module, st);
            case HirPattern.Bind b -> scanPatternSingleUse(b.inner(), varId, module, st);
            case HirPattern.Or o -> {
                for (HirPattern a : o.alternatives()) {
                    scanPatternSingleUse(a, varId, module, st);
                }
            }
            case HirPattern.Relational r -> scanSingleUse(r.rhs(), varId, true, module, st);
            case HirPattern.RangeTest r -> {
                scanSingleUse(r.lo(), varId, true, module, st);
                scanSingleUse(r.hi(), varId, true, module, st);
                scanSingleUse(r.step(), varId, true, module, st);
            }
            case HirPattern.Membership m -> scanSingleUse(m.container(), varId, true, module, st);
            case HirPattern.RecordDestructure rd -> {
                for (HirPattern fp : rd.fieldPatterns()) {
                    scanPatternSingleUse(fp, varId, module, st);
                }
            }
            case HirPattern.SequenceDestructure sd -> {
                for (HirPattern ep : sd.elemPatterns()) {
                    scanPatternSingleUse(ep, varId, module, st);
                }
            }
            default -> {}
        }
    }

    static void collectVarReadsInLiterally(HirExpr expr, boolean inLiterally, Set<Integer> out) {
        if (expr == null) {
            return;
        }
        if (inLiterally && expr instanceof HirExpr.VarRead vr) {
            out.add(vr.var().id());
        }
        boolean childIn = inLiterally || expr instanceof HirExpr.Literally;
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    collectVarReadsInLiterally(child, childIn, out);
                    return child;
                });
    }

    static void collectAssignedVars(HirExpr expr, Set<Integer> out) {
        if (expr == null) return;
        if (expr instanceof HirExpr.VarAssign a) {
            out.add(a.var().id());
        } else if (expr instanceof HirExpr.UnpackCall uc) {
            for (HirVar t : uc.targets()) {
                out.add(t.id());
            }
        }
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    collectAssignedVars(child, out);
                    return child;
                });
    }

    static boolean allPositionalArgs(List<HirCallArg> args) {
        for (HirCallArg a : args) {
            if (a.name() != null || a.spread()) {
                return false;
            }
        }
        return true;
    }

    static int patternNodeCost(HirPattern pat) {
        if (pat == null) {
            return 0;
        }
        return switch (pat) {
            case HirPattern.Const ignored -> 1;
            case HirPattern.BabbleEnumConst ignored -> 1;
            case HirPattern.Wildcard ignored -> 0;
            case HirPattern.TypeTest ignored -> 1;
            case HirPattern.ValueExpr ignored -> 1;
            case HirPattern.Bind b -> 1 + patternNodeCost(b.inner());
            case HirPattern.Or o -> {
                int sum = 0;
                for (HirPattern a : o.alternatives()) {
                    sum += patternNodeCost(a);
                }
                yield sum;
            }
            case HirPattern.Relational ignored -> 1;
            case HirPattern.RangeTest ignored -> 2;
            case HirPattern.Membership ignored -> 2;
            case HirPattern.RecordDestructure rd -> {
                int sum = 1;
                for (HirPattern fp : rd.fieldPatterns()) {
                    sum += patternNodeCost(fp);
                }
                yield sum;
            }
            case HirPattern.SequenceDestructure sd -> {
                int sum = 2;
                for (HirPattern ep : sd.elemPatterns()) {
                    sum += patternNodeCost(ep);
                }
                yield sum;
            }
        };
    }

    static HirExpr alphaRename(
            HirExpr expr,
            Map<Integer, HirVar> varMap,
            Map<Integer, HirExpr> substExprs,
            HirExpr thisSubst,
            String receiverText,
            HirClass receiverCls,
            int calleeOwnerClsId,
            HirModule module,
            int ownerMethodId,
            int[] nextVarId) {
        if (expr == null) {
            return null;
        }
        return switch (expr) {
            case HirExpr.ThisRef t -> {
                if (thisSubst != null && t.enclosingClassId() == calleeOwnerClsId) {
                    yield thisSubst;
                }
                yield t;
            }
            case HirExpr.ThisFieldGet g -> {
                HirExpr nr =
                        alphaRename(
                                g.receiver(),
                                varMap,
                                substExprs,
                                thisSubst,
                                receiverText,
                                receiverCls,
                                calleeOwnerClsId,
                                module,
                                ownerMethodId,
                                nextVarId);
                if (thisSubst != null
                        && g.receiver() instanceof HirExpr.ThisRef tr
                        && tr.enclosingClassId() == calleeOwnerClsId) {
                    if (g.externalClassJvmName() != null) {
                        String rt = receiverText != null ? receiverText : g.receiverText();
                        yield new HirExpr.ThisFieldGet(
                                nr,
                                rt,
                                -1,
                                g.externalClassJvmName(),
                                g.memberIndex(),
                                g.memberName(),
                                g.fieldKind(),
                                g.immutableField(),
                                g.definitelyDefined(),
                                g.meta(),
                                g.fieldNominalDescriptor());
                    }
                    if (receiverCls != null
                            && g.classId() == receiverCls.id()
                            && g.memberIndex() >= 0) {
                        PrimitiveKind fk = receiverCls.memberKinds()[g.memberIndex()];
                        boolean isImm =
                                receiverCls.shape().isValue()
                                        || !receiverCls.shape().isMutable(g.memberIndex());
                        boolean isDef =
                                receiverCls.shape().isHeaderParameterMember(g.memberIndex())
                                        || receiverCls.allDefFieldsFinalSafe();
                        String rt = receiverText != null ? receiverText : g.receiverText();
                        yield new HirExpr.ThisFieldGet(
                                nr,
                                rt,
                                g.classId(),
                                null,
                                g.memberIndex(),
                                g.memberName(),
                                fk,
                                isImm,
                                isDef,
                                g.meta(),
                                receiverCls.memberNominalDescriptor(g.memberIndex()));
                    }
                }
                yield nr == g.receiver()
                        ? g
                        : new HirExpr.ThisFieldGet(
                                nr,
                                g.receiverText(),
                                g.classId(),
                                g.externalClassJvmName(),
                                g.memberIndex(),
                                g.memberName(),
                                g.fieldKind(),
                                g.immutableField(),
                                g.definitelyDefined(),
                                g.meta(),
                                g.fieldNominalDescriptor());
            }
            case HirExpr.ThisFieldAssign a -> {
                HirExpr nr =
                        alphaRename(
                                a.receiver(),
                                varMap,
                                substExprs,
                                thisSubst,
                                receiverText,
                                receiverCls,
                                calleeOwnerClsId,
                                module,
                                ownerMethodId,
                                nextVarId);
                HirExpr nv =
                        alphaRename(
                                a.value(),
                                varMap,
                                substExprs,
                                thisSubst,
                                receiverText,
                                receiverCls,
                                calleeOwnerClsId,
                                module,
                                ownerMethodId,
                                nextVarId);
                if (thisSubst != null
                        && a.receiver() instanceof HirExpr.ThisRef tr
                        && tr.enclosingClassId() == calleeOwnerClsId) {
                    if (a.externalClassJvmName() != null) {
                        String rt = receiverText != null ? receiverText : a.receiverText();
                        yield new HirExpr.ThisFieldAssign(
                                nr,
                                rt,
                                -1,
                                a.externalClassJvmName(),
                                a.memberIndex(),
                                a.memberName(),
                                a.operator(),
                                nv,
                                a.targetText(),
                                a.valueText(),
                                a.fieldKind(),
                                a.fieldNominalDescriptor(),
                                a.definitelyDefined(),
                                a.meta());
                    }
                    if (receiverCls != null
                            && a.classId() == receiverCls.id()
                            && a.memberIndex() >= 0
                            && a.memberIndex() < receiverCls.memberKinds().length) {
                        PrimitiveKind fk = receiverCls.memberKinds()[a.memberIndex()];
                        boolean isDef =
                                a.definitelyDefined()
                                        || receiverCls
                                                .shape()
                                                .isHeaderParameterMember(a.memberIndex())
                                        || receiverCls.allDefFieldsFinalSafe();
                        String rt = receiverText != null ? receiverText : a.receiverText();
                        yield new HirExpr.ThisFieldAssign(
                                nr,
                                rt,
                                a.classId(),
                                null,
                                a.memberIndex(),
                                a.memberName(),
                                a.operator(),
                                nv,
                                a.targetText(),
                                a.valueText(),
                                fk,
                                receiverCls.memberNominalDescriptor(a.memberIndex()),
                                isDef,
                                a.meta());
                    }
                }
                yield (nr == a.receiver() && nv == a.value()) ? a : a.withReceiverAndValue(nr, nv);
            }
            case HirExpr.VarRead v -> {
                HirExpr subst = substExprs.get(v.var().id());
                if (subst != null) {
                    if (v.meta().wideningRank() >= 0) {
                        if (subst instanceof HirExpr.Const c) {
                            yield new HirExpr.Const(
                                    c.value(), c.meta().withWideningRank(v.meta().wideningRank()));
                        }
                        if (subst instanceof HirExpr.VarRead vr) {
                            yield new HirExpr.VarRead(
                                    vr.var(), vr.meta().withWideningRank(v.meta().wideningRank()));
                        }
                    }
                    yield subst;
                }
                HirVar mapped = varMap.get(v.var().id());
                yield mapped == null ? v : new HirExpr.VarRead(mapped, v.meta());
            }
            case HirExpr.Move m -> {
                HirExpr no =
                        alphaRename(
                                m.operand(),
                                varMap,
                                substExprs,
                                thisSubst,
                                receiverText,
                                receiverCls,
                                calleeOwnerClsId,
                                module,
                                ownerMethodId,
                                nextVarId);
                HirVar mv =
                        no instanceof HirExpr.VarRead vr
                                ? vr.var()
                                : (m.var() != null
                                        ? varMap.getOrDefault(m.var().id(), m.var())
                                        : null);
                yield new HirExpr.Move(mv, no, m.meta());
            }
            case HirExpr.DynamicCall dc -> {
                HirExpr nc =
                        alphaRename(
                                dc.callee(),
                                varMap,
                                substExprs,
                                thisSubst,
                                receiverText,
                                receiverCls,
                                calleeOwnerClsId,
                                module,
                                ownerMethodId,
                                nextVarId);
                List<HirCallArg> na =
                        HirRewriter.rewriteCallArgs(
                                dc.args(),
                                c ->
                                        alphaRename(
                                                c,
                                                varMap,
                                                substExprs,
                                                thisSubst,
                                                receiverText,
                                                receiverCls,
                                                calleeOwnerClsId,
                                                module,
                                                ownerMethodId,
                                                nextVarId));
                if (nc instanceof HirExpr.FunctionRef fref
                        && dc.meta().checkedType() == null
                        && (dc.binding() == null || dc.binding().isIdentityPositional())) {
                    HirFunction lambda = module.function(fref.functionId());
                    if (lambda != null
                            && !lambda.isCompiledClassMethod()
                            && lambda.effectiveRestIndex() < 0
                            && lambda.params().size() == na.size()
                            && allPositionalArgs(na)
                            && (lambda.hasSpec() || lambda.isSpread())) {
                        List<HirExpr> posArgs = new ArrayList<>(na.size());
                        for (HirCallArg a : na) {
                            posArgs.add(a.value());
                        }
                        yield new HirExpr.DirectBabbleCall(
                                fref, fref.functionId(), posArgs, dc.binding(), dc.meta());
                    }
                }
                yield (nc == dc.callee() && na == dc.args())
                        ? dc
                        : new HirExpr.DynamicCall(
                                nc,
                                na,
                                dc.binding(),
                                dc.babbleSig(),
                                dc.callSite(),
                                dc.constructorIndex(),
                                dc.meta());
            }
            case HirExpr.Def d -> {
                HirVar mapped = d.var() != null ? varMap.get(d.var().id()) : null;
                HirExpr nv =
                        alphaRename(
                                d.value(),
                                varMap,
                                substExprs,
                                thisSubst,
                                receiverText,
                                receiverCls,
                                calleeOwnerClsId,
                                module,
                                ownerMethodId,
                                nextVarId);
                yield (mapped == null && nv == d.value())
                        ? d
                        : new HirExpr.Def(
                                d.name(),
                                d.target(),
                                mapped != null ? mapped : d.var(),
                                nv,
                                d.meta());
            }
            case HirExpr.VarAssign a -> {
                HirVar mapped = varMap.get(a.var().id());
                HirExpr nv =
                        alphaRename(
                                a.value(),
                                varMap,
                                substExprs,
                                thisSubst,
                                receiverText,
                                receiverCls,
                                calleeOwnerClsId,
                                module,
                                ownerMethodId,
                                nextVarId);
                yield (mapped == null && nv == a.value())
                        ? a
                        : new HirExpr.VarAssign(
                                mapped != null ? mapped : a.var(),
                                a.operator(),
                                nv,
                                a.targetText(),
                                a.valueText(),
                                a.meta());
            }
            case HirExpr.UnpackCall uc -> {
                boolean targetsChanged = false;
                List<HirVar> newTargets = new ArrayList<>(uc.targets().size());
                for (HirVar t : uc.targets()) {
                    HirVar mapped = varMap.get(t.id());
                    if (mapped != null) {
                        targetsChanged = true;
                        newTargets.add(mapped);
                    } else {
                        newTargets.add(t);
                    }
                }
                HirExpr nc =
                        alphaRename(
                                uc.call(),
                                varMap,
                                substExprs,
                                thisSubst,
                                receiverText,
                                receiverCls,
                                calleeOwnerClsId,
                                module,
                                ownerMethodId,
                                nextVarId);
                yield (!targetsChanged && nc == uc.call())
                        ? uc
                        : new HirExpr.UnpackCall(newTargets, nc, uc.meta());
            }
            case HirExpr.Block b -> {
                Map<Integer, HirVar> innerMap = new HashMap<>(varMap);
                List<HirVar> freshDecls = new ArrayList<>(b.declaredVars().size());
                for (HirVar dv : b.declaredVars()) {
                    HirVar fresh = dv.withIdAndOwner(nextVarId[0]++, ownerMethodId);
                    innerMap.put(dv.id(), fresh);
                    freshDecls.add(fresh);
                }
                List<HirExpr> ns = new ArrayList<>(b.statements().size());
                for (HirExpr s : b.statements()) {
                    ns.add(
                            alphaRename(
                                    s,
                                    innerMap,
                                    substExprs,
                                    thisSubst,
                                    receiverText,
                                    receiverCls,
                                    calleeOwnerClsId,
                                    module,
                                    ownerMethodId,
                                    nextVarId));
                }
                yield new HirExpr.Block(
                        ns,
                        b.opensNamespaceScope(),
                        b.declaredNames(),
                        freshDecls,
                        b.innerWideningRank(),
                        b.meta());
            }
            case HirExpr.For f -> {
                HirExpr ni =
                        f.iterable() != null
                                ? alphaRename(
                                        f.iterable(),
                                        varMap,
                                        substExprs,
                                        thisSubst,
                                        receiverText,
                                        receiverCls,
                                        calleeOwnerClsId,
                                        module,
                                        ownerMethodId,
                                        nextVarId)
                                : null;
                HirExpr.CountedRangeLoop cr = f.countedRange();
                if (cr != null) {
                    cr =
                            new HirExpr.CountedRangeLoop(
                                    alphaRename(
                                            cr.start(),
                                            varMap,
                                            substExprs,
                                            thisSubst,
                                            receiverText,
                                            receiverCls,
                                            calleeOwnerClsId,
                                            module,
                                            ownerMethodId,
                                            nextVarId),
                                    alphaRename(
                                            cr.end(),
                                            varMap,
                                            substExprs,
                                            thisSubst,
                                            receiverText,
                                            receiverCls,
                                            calleeOwnerClsId,
                                            module,
                                            ownerMethodId,
                                            nextVarId),
                                    cr.step() != null
                                            ? alphaRename(
                                                    cr.step(),
                                                    varMap,
                                                    substExprs,
                                                    thisSubst,
                                                    receiverText,
                                                    receiverCls,
                                                    calleeOwnerClsId,
                                                    module,
                                                    ownerMethodId,
                                                    nextVarId)
                                            : null,
                                    cr.inclusive(),
                                    cr.descending(),
                                    cr.elemKind());
                }
                Map<Integer, HirVar> innerMap = new HashMap<>(varMap);
                HirVar freshLoop =
                        f.loopVar() != null
                                ? f.loopVar().withIdAndOwner(nextVarId[0]++, ownerMethodId)
                                : null;
                if (freshLoop != null) {
                    innerMap.put(f.loopVar().id(), freshLoop);
                }
                List<HirVar> freshDecls = new ArrayList<>(f.bodyDeclaredVars().size());
                for (HirVar dv : f.bodyDeclaredVars()) {
                    HirVar fresh =
                            innerMap.computeIfAbsent(
                                    dv.id(), k -> dv.withIdAndOwner(nextVarId[0]++, ownerMethodId));
                    freshDecls.add(fresh);
                }
                List<HirExpr> nb = new ArrayList<>(f.body().size());
                for (HirExpr s : f.body()) {
                    nb.add(
                            alphaRename(
                                    s,
                                    innerMap,
                                    substExprs,
                                    thisSubst,
                                    receiverText,
                                    receiverCls,
                                    calleeOwnerClsId,
                                    module,
                                    ownerMethodId,
                                    nextVarId));
                }
                yield new HirExpr.For(
                        ni,
                        f.target(),
                        freshLoop,
                        freshDecls,
                        nb,
                        f.bodyWideningRank(),
                        f.elemSamTarget(),
                        cr,
                        f.meta());
            }
            case HirExpr.Match m -> {
                HirExpr ns =
                        alphaRename(
                                m.scrutinee(),
                                varMap,
                                substExprs,
                                thisSubst,
                                receiverText,
                                receiverCls,
                                calleeOwnerClsId,
                                module,
                                ownerMethodId,
                                nextVarId);
                HirVar freshScrut =
                        m.scrutineeVar() != null
                                ? m.scrutineeVar().withIdAndOwner(nextVarId[0]++, ownerMethodId)
                                : null;
                List<HirExpr.MatchArm> narms = new ArrayList<>(m.arms().size());
                for (HirExpr.MatchArm arm : m.arms()) {
                    Map<Integer, HirVar> armMap = new HashMap<>(varMap);
                    List<HirVar> freshBound = new ArrayList<>(arm.boundVars().size());
                    for (HirVar bv : arm.boundVars()) {
                        HirVar fb = bv.withIdAndOwner(nextVarId[0]++, ownerMethodId);
                        armMap.put(bv.id(), fb);
                        freshBound.add(fb);
                    }
                    HirPattern np =
                            alphaRenamePattern(
                                    arm.pattern(),
                                    armMap,
                                    substExprs,
                                    thisSubst,
                                    receiverText,
                                    receiverCls,
                                    calleeOwnerClsId,
                                    module,
                                    ownerMethodId,
                                    nextVarId);
                    HirExpr ng =
                            arm.guard() != null
                                    ? alphaRename(
                                            arm.guard(),
                                            armMap,
                                            substExprs,
                                            thisSubst,
                                            receiverText,
                                            receiverCls,
                                            calleeOwnerClsId,
                                            module,
                                            ownerMethodId,
                                            nextVarId)
                                    : null;
                    HirExpr nb =
                            alphaRename(
                                    arm.body(),
                                    armMap,
                                    substExprs,
                                    thisSubst,
                                    receiverText,
                                    receiverCls,
                                    calleeOwnerClsId,
                                    module,
                                    ownerMethodId,
                                    nextVarId);
                    narms.add(
                            new HirExpr.MatchArm(
                                    np, freshBound, ng, nb, arm.bodyWideningRank(), arm.line()));
                }
                HirExpr.MatchElse ne = null;
                if (m.elseArm() != null) {
                    Map<Integer, HirVar> elseMap = new HashMap<>(varMap);
                    HirVar freshElse =
                            m.elseArm().var() != null
                                    ? m.elseArm()
                                            .var()
                                            .withIdAndOwner(nextVarId[0]++, ownerMethodId)
                                    : null;
                    if (freshElse != null) {
                        elseMap.put(m.elseArm().var().id(), freshElse);
                    }
                    HirExpr neb =
                            alphaRename(
                                    m.elseArm().body(),
                                    elseMap,
                                    substExprs,
                                    thisSubst,
                                    receiverText,
                                    receiverCls,
                                    calleeOwnerClsId,
                                    module,
                                    ownerMethodId,
                                    nextVarId);
                    ne =
                            new HirExpr.MatchElse(
                                    freshElse,
                                    neb,
                                    m.elseArm().bodyWideningRank(),
                                    m.elseArm().line());
                }
                yield new HirExpr.Match(ns, freshScrut, narms, ne, m.exhaustive(), m.meta());
            }
            default ->
                    HirRewriter.rewriteChildren(
                            expr,
                            child ->
                                    alphaRename(
                                            child,
                                            varMap,
                                            substExprs,
                                            thisSubst,
                                            receiverText,
                                            receiverCls,
                                            calleeOwnerClsId,
                                            module,
                                            ownerMethodId,
                                            nextVarId));
        };
    }

    private static HirPattern alphaRenamePattern(
            HirPattern pat,
            Map<Integer, HirVar> varMap,
            Map<Integer, HirExpr> substExprs,
            HirExpr thisSubst,
            String receiverText,
            HirClass receiverCls,
            int calleeOwnerClsId,
            HirModule module,
            int ownerMethodId,
            int[] nextVarId) {
        if (pat == null) {
            return null;
        }
        return switch (pat) {
            case HirPattern.Const c -> c;
            case HirPattern.BabbleEnumConst e -> e;
            case HirPattern.Wildcard w -> w;
            case HirPattern.TypeTest t -> t;
            case HirPattern.ValueExpr v ->
                    new HirPattern.ValueExpr(
                            alphaRename(
                                    v.expr(),
                                    varMap,
                                    substExprs,
                                    thisSubst,
                                    receiverText,
                                    receiverCls,
                                    calleeOwnerClsId,
                                    module,
                                    ownerMethodId,
                                    nextVarId),
                            v.line());
            case HirPattern.Bind b -> {
                HirVar mapped = varMap.getOrDefault(b.var().id(), b.var());
                HirPattern ni =
                        alphaRenamePattern(
                                b.inner(),
                                varMap,
                                substExprs,
                                thisSubst,
                                receiverText,
                                receiverCls,
                                calleeOwnerClsId,
                                module,
                                ownerMethodId,
                                nextVarId);
                yield new HirPattern.Bind(mapped, ni, b.line());
            }
            case HirPattern.Or o -> {
                List<HirPattern> nalts = new ArrayList<>(o.alternatives().size());
                for (HirPattern a : o.alternatives()) {
                    nalts.add(
                            alphaRenamePattern(
                                    a,
                                    varMap,
                                    substExprs,
                                    thisSubst,
                                    receiverText,
                                    receiverCls,
                                    calleeOwnerClsId,
                                    module,
                                    ownerMethodId,
                                    nextVarId));
                }
                yield new HirPattern.Or(nalts, o.line());
            }
            case HirPattern.Relational r ->
                    new HirPattern.Relational(
                            r.op(),
                            alphaRename(
                                    r.rhs(),
                                    varMap,
                                    substExprs,
                                    thisSubst,
                                    receiverText,
                                    receiverCls,
                                    calleeOwnerClsId,
                                    module,
                                    ownerMethodId,
                                    nextVarId),
                            r.scrutineeKind(),
                            r.line());
            case HirPattern.RangeTest r ->
                    new HirPattern.RangeTest(
                            alphaRename(
                                    r.lo(),
                                    varMap,
                                    substExprs,
                                    thisSubst,
                                    receiverText,
                                    receiverCls,
                                    calleeOwnerClsId,
                                    module,
                                    ownerMethodId,
                                    nextVarId),
                            alphaRename(
                                    r.hi(),
                                    varMap,
                                    substExprs,
                                    thisSubst,
                                    receiverText,
                                    receiverCls,
                                    calleeOwnerClsId,
                                    module,
                                    ownerMethodId,
                                    nextVarId),
                            r.step() != null
                                    ? alphaRename(
                                            r.step(),
                                            varMap,
                                            substExprs,
                                            thisSubst,
                                            receiverText,
                                            receiverCls,
                                            calleeOwnerClsId,
                                            module,
                                            ownerMethodId,
                                            nextVarId)
                                    : null,
                            r.inclusive(),
                            r.elemKind(),
                            r.stringElement(),
                            r.enumTypeId(),
                            r.line());
            case HirPattern.Membership m ->
                    new HirPattern.Membership(
                            alphaRename(
                                    m.container(),
                                    varMap,
                                    substExprs,
                                    thisSubst,
                                    receiverText,
                                    receiverCls,
                                    calleeOwnerClsId,
                                    module,
                                    ownerMethodId,
                                    nextVarId),
                            m.kind(),
                            m.elemKind(),
                            m.line());
            case HirPattern.RecordDestructure rd -> {
                List<HirPattern> nfps = new ArrayList<>(rd.fieldPatterns().size());
                for (HirPattern fp : rd.fieldPatterns()) {
                    nfps.add(
                            alphaRenamePattern(
                                    fp,
                                    varMap,
                                    substExprs,
                                    thisSubst,
                                    receiverText,
                                    receiverCls,
                                    calleeOwnerClsId,
                                    module,
                                    ownerMethodId,
                                    nextVarId));
                }
                yield new HirPattern.RecordDestructure(
                        rd.typeTest(),
                        rd.isJavaRecord(),
                        rd.babbleClassId(),
                        rd.babbleTypeId(),
                        rd.babbleJvmName(),
                        rd.javaRecordClass(),
                        rd.fieldNames(),
                        rd.babbleMemberIndices(),
                        rd.fieldKinds(),
                        rd.javaAccessors(),
                        nfps,
                        rd.line());
            }
            case HirPattern.SequenceDestructure sd -> {
                List<HirPattern> neps = new ArrayList<>(sd.elemPatterns().size());
                for (HirPattern ep : sd.elemPatterns()) {
                    neps.add(
                            alphaRenamePattern(
                                    ep,
                                    varMap,
                                    substExprs,
                                    thisSubst,
                                    receiverText,
                                    receiverCls,
                                    calleeOwnerClsId,
                                    module,
                                    ownerMethodId,
                                    nextVarId));
                }
                HirVar mappedRest =
                        sd.restVar() != null
                                ? varMap.getOrDefault(sd.restVar().id(), sd.restVar())
                                : null;
                yield new HirPattern.SequenceDestructure(
                        sd.typeTest(),
                        sd.isArray(),
                        sd.isTuple(),
                        sd.arrayClass(),
                        sd.elemKind(),
                        sd.elemKinds(),
                        neps,
                        sd.hasRest(),
                        mappedRest,
                        sd.line());
            }
        };
    }
}
