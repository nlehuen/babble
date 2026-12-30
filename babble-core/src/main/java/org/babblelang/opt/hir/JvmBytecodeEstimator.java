package org.babblelang.opt.hir;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirCaptureFreeAnalysis;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirPattern;
import org.babblelang.opt.HirRewriter;

/**
 * Pure, target-neutral-input HIR-to-JVM-bytecode size estimator and per-call-site {@code
 * rawNetDelta} / {@code effectiveDelta} synergy evaluator calibrated against {@code
 * babble-backend-jvm} post-{@code BIP064} and post-{@code BIP065} ({@code BIP063-D1}–{@code
 * BIP063-D3}).
 */
final class JvmBytecodeEstimator {
    /** HotSpot {@code MaxTrivialSize} threshold ({@code <= 6 B}). */
    static final int TRIVIAL_DELTA_BYTES = 6;

    private JvmBytecodeEstimator() {}

    enum SynergyKind {
        BORROW_LAMBDA,
        TRIVIAL,
        SROA_RECORD,
        CONST_FOLD,
        ORDINARY
    }

    record SiteAssessment(SynergyKind kind, int rawNetDelta, int effectiveDelta) {}

    record EstimateEnv(
            HirModule module,
            Set<Integer> captureFreeFns,
            Set<String> fastRecordTypeIds,
            Map<Integer, HirFunction> inlineableFns,
            Map<Integer, HirFunction> inlineableMethods,
            Map<Integer, InlinePass.StaticMethodInlineInfo> inlineableStaticMethods,
            Map<String, HirFunction> crossModule,
            Set<String> defInitTopFns) {
        static EstimateEnv create(
                HirModule module,
                Map<Integer, HirFunction> inlineableFns,
                Map<Integer, HirFunction> inlineableMethods,
                Map<Integer, InlinePass.StaticMethodInlineInfo> inlineableStaticMethods,
                Map<String, HirFunction> crossModule,
                Set<String> defInitTopFns) {
            Set<Integer> captureFree = HirCaptureFreeAnalysis.compute(module);
            Set<String> fastRecords = new HashSet<>();
            for (HirClass cls : module.classes().values()) {
                if (cls.fastRecord() && cls.shape() != null) {
                    fastRecords.add(cls.shape().id());
                }
            }
            return new EstimateEnv(
                    module,
                    captureFree,
                    fastRecords,
                    inlineableFns,
                    inlineableMethods,
                    inlineableStaticMethods,
                    crossModule,
                    defInitTopFns);
        }
    }

    static int estimateStatements(List<HirExpr> stmts, boolean unwrapTailReturn, EstimateEnv env) {
        int total = 0;
        int last = stmts.size() - 1;
        for (int i = 0; i <= last; i++) {
            HirExpr s = stmts.get(i);
            if (unwrapTailReturn && i == last && s instanceof HirExpr.Return r) {
                total += estimateOpt(r.value(), false, env);
            } else {
                total += estimateExpr(s, false, env);
            }
        }
        return total;
    }

    static boolean terminatesInThrow(HirExpr expr) {
        if (expr == null) {
            return false;
        }
        HirExpr u = HirRewriter.unwrapTransparent(expr);
        return switch (u) {
            case HirExpr.Throw ignored -> true;
            case HirExpr.Block b -> {
                for (HirExpr s : b.statements()) {
                    if (terminatesInThrow(s)) {
                        yield true;
                    }
                }
                yield false;
            }
            case HirExpr.If i ->
                    i.elseBranch() != null
                            && terminatesInThrow(i.thenBranch())
                            && terminatesInThrow(i.elseBranch());
            case HirExpr.Match m -> {
                if ((m.elseArm() == null && !m.exhaustive()) || m.arms().isEmpty()) {
                    yield false;
                }
                for (HirExpr.MatchArm arm : m.arms()) {
                    if (!terminatesInThrow(arm.body())) {
                        yield false;
                    }
                }
                yield m.elseArm() == null || terminatesInThrow(m.elseArm().body());
            }
            default -> false;
        };
    }

    static boolean containsNameAccess(List<HirExpr> stmts) {
        boolean[] found = {false};
        for (HirExpr s : stmts) {
            scanNameAccess(s, found);
            if (found[0]) return true;
        }
        return false;
    }

    private static void scanNameAccess(HirExpr expr, boolean[] found) {
        if (expr == null || found[0]) return;
        if (expr instanceof HirExpr.NameRead
                || expr instanceof HirExpr.NameAssign
                || (expr instanceof HirExpr.Def d
                        && d.target().kind() == LoweringTargets.DefKind.LEXICAL
                        && d.var() == null)) {
            found[0] = true;
            return;
        }
        if (expr instanceof HirExpr.Literally lit) {
            scanNameAccess(lit.body(), found);
            return;
        }
        expr.forEachChild(child -> scanNameAccess(child, found));
    }

    // ---------------------------------------------------------------- rawNetDelta & synergy

    static SiteAssessment evaluateCallSite(
            InlinePass.ResolvedCallSite site,
            boolean nonEscaping,
            boolean receiverScalarizable,
            long argScalarizableMask,
            EstimateEnv env) {
        HirFunction calleeFn = site.calleeFn();
        List<HirExpr> args = site.args();

        int calleeBodyBytes = estimateStatements(calleeFn.body(), true, env);
        int callFrameBytes = estimateEliminatedCallFrame(site, env);

        Set<Integer> assignedInCallee = new HashSet<>();
        Set<Integer> readInLiterally = new HashSet<>();
        for (HirExpr s : calleeFn.body()) {
            InlineSubstHelper.collectAssignedVars(s, assignedInCallee);
            InlineSubstHelper.collectVarReadsInLiterally(s, false, readInLiterally);
        }
        Set<Integer> assignedInArgs = new HashSet<>();
        for (HirExpr a : args) {
            InlineSubstHelper.collectAssignedVars(a, assignedInArgs);
        }

        int bindingAndSubstDelta = 0;
        if (site.receiverExpr() != null) {
            int thisUses = countThisReads(calleeFn.body(), site.targetThisClassId());
            if (canSubstituteReceiver(
                    site.receiverExpr(),
                    calleeFn,
                    site.targetThisClassId(),
                    assignedInArgs,
                    assignedInCallee)) {
                int recvBytes = estimateExpr(site.receiverExpr(), false, env);
                bindingAndSubstDelta += (thisUses - 1) * recvBytes - thisUses;
            } else {
                bindingAndSubstDelta += 2 + thisUses;
            }
        }

        boolean isBorrowLambda = false;
        int borrowLambdaDiscount = 0;
        int constFoldDiscount = 0;
        boolean hasConstBranchFold = false;
        int sroaDiscount = 0;
        boolean hasSroaSynergy = false;

        if (receiverScalarizable && site.receiverExpr() != null) {
            int proj = countOnlyThisFieldProjections(calleeFn.body(), site.targetThisClassId());
            if (proj > 0) {
                hasSroaSynergy = true;
                sroaDiscount += 4 + 3 * Math.min(proj, 8);
            }
        }

        for (int i = 0; i < calleeFn.params().size(); i++) {
            HirParam p = calleeFn.params().get(i);
            HirExpr arg = HirRewriter.unwrapTransparent(args.get(i));
            int paramId = p.var() != null ? p.var().id() : -1;
            int uses = paramId >= 0 ? countVarReads(calleeFn.body(), paramId) : 0;

            if (i < 64
                    && (argScalarizableMask & (1L << i)) != 0L
                    && paramId >= 0
                    && !assignedInCallee.contains(paramId)) {
                int proj = countOnlyVarFieldProjections(calleeFn.body(), paramId);
                if (proj > 0) {
                    hasSroaSynergy = true;
                    sroaDiscount += 4 + 3 * Math.min(proj, 8);
                }
            }

            if (canSubstituteParam(
                    calleeFn,
                    p,
                    arg,
                    args,
                    i,
                    assignedInArgs,
                    assignedInCallee,
                    readInLiterally,
                    env.module)) {
                int argBytes = estimateExpr(arg, false, env);
                bindingAndSubstDelta += (uses - 1) * argBytes - 2 * uses;
                if (p.isBorrow() && arg instanceof HirExpr.FunctionRef) {
                    isBorrowLambda = true;
                    int devirt = Math.max(1, countDynamicCallsOnVar(calleeFn.body(), paramId));
                    borrowLambdaDiscount += 8 * devirt + 3;
                } else if (arg instanceof HirExpr.Const cArg) {
                    int foldCredit = estimateConstBranchCredit(calleeFn.body(), paramId, cArg, env);
                    if (foldCredit > 0) {
                        hasConstBranchFold = true;
                        constFoldDiscount += foldCredit;
                    }
                }
            } else {
                bindingAndSubstDelta += 2;
            }
        }

        int keepCalleeBytes =
                (site.keepCallee() && site.calleeExpr() != null)
                        ? estimateExpr(site.calleeExpr(), false, env)
                        : 0;
        int rawNetDelta = calleeBodyBytes + bindingAndSubstDelta + keepCalleeBytes - callFrameBytes;
        int effectiveDelta = rawNetDelta;

        if (isBorrowLambda) {
            effectiveDelta -= borrowLambdaDiscount;
        }
        if (nonEscaping) {
            int sroaFields = fastRecordNewFieldCount(calleeFn, env);
            if (sroaFields > 0) {
                hasSroaSynergy = true;
                sroaDiscount += 7 + 3 * sroaFields;
            }
        }
        if (hasSroaSynergy) {
            effectiveDelta -= sroaDiscount;
        }
        if (hasConstBranchFold) {
            effectiveDelta -= constFoldDiscount;
        }

        SynergyKind kind;
        if (isBorrowLambda) {
            kind = SynergyKind.BORROW_LAMBDA;
        } else if (effectiveDelta <= TRIVIAL_DELTA_BYTES) {
            kind = SynergyKind.TRIVIAL;
        } else if (hasSroaSynergy) {
            kind = SynergyKind.SROA_RECORD;
        } else if (hasConstBranchFold) {
            kind = SynergyKind.CONST_FOLD;
        } else {
            kind = SynergyKind.ORDINARY;
        }
        return new SiteAssessment(kind, rawNetDelta, effectiveDelta);
    }

    private static int estimateEliminatedCallFrame(
            InlinePass.ResolvedCallSite site, EstimateEnv env) {
        if (!(site.callExpr() instanceof HirExpr.Call c)) {
            return 3;
        }
        return switch (c.target()) {
            case HirCallTarget.DirectBabble db -> {
                boolean capFree = isCaptureFreeDirectCall(db, env);
                int disp = capFree ? 3 : 9;
                int calleeBytes =
                        (capFree && HirCaptureFreeAnalysis.isPureDefinedStaticCallee(c.receiver()))
                                ? 0
                                : estimateOpt(c.receiver(), false, env);
                yield disp + calleeBytes;
            }
            case HirCallTarget.DirectThisMethod _ -> 3 + (c.receiver().meta().nonNull() ? 0 : 5);
            case HirCallTarget.DirectStaticMethod ds -> {
                boolean capFree = isCaptureFreeDirectStaticCall(ds, env);
                boolean pureRecv =
                        capFree && HirCaptureFreeAnalysis.isPureDefinedStaticCallee(c.receiver());
                int disp = capFree ? (pureRecv || ds.externalTarget() != null ? 3 : 11) : 15;
                int recvBytes = pureRecv ? 0 : estimateOpt(c.receiver(), false, env);
                yield disp + recvBytes;
            }
            case HirCallTarget.Dynamic _ -> 12 + estimateExpr(c.receiver(), false, env);
            default -> 3;
        };
    }

    private static boolean canSubstituteReceiver(
            HirExpr receiverExpr,
            HirFunction calleeFn,
            int targetThisClassId,
            Set<Integer> assignedInArgs,
            Set<Integer> assignedInCallee) {
        HirExpr u = HirRewriter.unwrapTransparent(receiverExpr);
        if (u instanceof HirExpr.ThisRef) {
            return true;
        }
        if (u instanceof HirExpr.NameRead nr && nr.finalBinding() && nr.definitelyDefined()) {
            return true;
        }
        if (u instanceof HirExpr.VarRead vr
                && !vr.var().cell()
                && (!vr.var().mayBeUndefined() || vr.var().definitelyDefined())
                && !assignedInArgs.contains(vr.var().id())
                && !assignedInCallee.contains(vr.var().id())) {
            return true;
        }
        return calleeFn.effects().isPure()
                && u instanceof HirExpr.FieldGet g
                && g.target() instanceof HirFieldTarget.ThisField tf
                && g.meta().checkedType() == null
                && tf.immutableField()
                && tf.definitelyDefined()
                && InlineSubstHelper.isSafeDirectFieldReceiver(
                        g.receiver(), assignedInArgs, assignedInCallee)
                && InlineSubstHelper.countThisUsesOutsideLoops(calleeFn.body(), targetThisClassId)
                        <= 1;
    }

    private static boolean canSubstituteParam(
            HirFunction calleeFn,
            HirParam p,
            HirExpr arg,
            List<HirExpr> args,
            int argIndex,
            Set<Integer> assignedInArgs,
            Set<Integer> assignedInCallee,
            Set<Integer> readInLiterally,
            HirModule module) {
        boolean noOpParamWiden =
                p.wideningRank() < 0
                        || InlineSubstHelper.isNoOpWidening(p.kind(), p.wideningRank());
        boolean noOpArgWiden =
                arg.meta().wideningRank() < 0
                        || InlineSubstHelper.isNoOpWidening(
                                arg.meta().kind(), arg.meta().wideningRank());
        if (p.var() == null
                || assignedInCallee.contains(p.var().id())
                || readInLiterally.contains(p.var().id())
                || !noOpParamWiden
                || !noOpArgWiden
                || arg.meta().kind() != p.kind()) {
            return false;
        }
        if (arg.meta().checkedType() == null && arg instanceof HirExpr.Const) {
            return true;
        }
        if (arg.meta().checkedType() == null
                && arg instanceof HirExpr.VarRead vr
                && !vr.var().cell()
                && (!vr.var().mayBeUndefined() || vr.var().definitelyDefined())
                && !assignedInArgs.contains(vr.var().id())) {
            return true;
        }
        if (arg.meta().checkedType() == null
                && arg instanceof HirExpr.FieldGet g
                && g.target() instanceof HirFieldTarget.ThisField tf
                && tf.immutableField()
                && tf.definitelyDefined()
                && InlineSubstHelper.isSafeDirectFieldReceiver(
                        g.receiver(), assignedInArgs, assignedInCallee)
                && InlineSubstHelper.countParamUsesOutsideLoops(calleeFn.body(), p.var().id())
                        <= 1) {
            return true;
        }
        if (p.isBorrow() && arg instanceof HirExpr.FunctionRef fref) {
            HirFunction lambda = module.function(fref.functionId());
            return lambda != null
                    && !lambda.isCompiledClassMethod()
                    && lambda.capturedVars().isEmpty();
        }
        return InlineSubstHelper.isSafeSingleUsePureArg(
                calleeFn, p, arg, args, argIndex, assignedInArgs, assignedInCallee, module);
    }

    static int fastRecordNewFieldCount(HirFunction calleeFn, EstimateEnv env) {
        if (calleeFn == null || calleeFn.body().isEmpty()) {
            return 0;
        }
        HirExpr tail = calleeFn.body().get(calleeFn.body().size() - 1);
        if (tail instanceof HirExpr.Return r) {
            tail = r.value();
        }
        return extractFastRecordFields(tail, env);
    }

    private static int extractFastRecordFields(HirExpr expr, EstimateEnv env) {
        if (expr == null) {
            return 0;
        }
        HirExpr u = HirRewriter.unwrapTransparent(expr);
        if (u instanceof HirExpr.Block b && !b.statements().isEmpty()) {
            return extractFastRecordFields(b.statements().get(b.statements().size() - 1), env);
        }
        if (u instanceof HirExpr.If i) {
            int t = extractFastRecordFields(i.thenBranch(), env);
            if (t > 0) return t;
            return i.elseBranch() != null ? extractFastRecordFields(i.elseBranch(), env) : 0;
        }
        if (u instanceof HirExpr.DirectNew r
                && r.plainRecord()
                && r.ctorIndex() == 0
                && r.paramKinds().length > 0
                && (r.binding() == null || r.binding().isIdentityPositional())
                && (r.classId() < 0 || env.fastRecordTypeIds.contains(r.classTypeId()))) {
            return r.paramKinds().length;
        }
        return 0;
    }

    static int countOnlyThisFieldProjections(List<HirExpr> stmts, int clsId) {
        int[] state = {0, 0}; // [0] = projection count, [1] = 1 if escaped
        for (HirExpr s : stmts) {
            scanOnlyThisFieldProjections(s, clsId, state);
            if (state[1] != 0) return 0;
        }
        return state[0];
    }

    private static void scanOnlyThisFieldProjections(HirExpr expr, int clsId, int[] state) {
        if (expr == null || state[1] != 0) return;
        if (expr instanceof HirExpr.FieldGet g
                && g.target() instanceof HirFieldTarget.ThisField
                && HirRewriter.unwrapTransparent(g.receiver()) instanceof HirExpr.ThisRef tr
                && tr.enclosingClassId() == clsId) {
            state[0]++;
            return;
        }
        if (expr instanceof HirExpr.DirectNew rn
                && rn.classRefIsInstance()
                && HirRewriter.unwrapTransparent(rn.classRef()) instanceof HirExpr.ThisRef tr
                && tr.enclosingClassId() == clsId) {
            for (HirExpr arg : rn.args()) {
                scanOnlyThisFieldProjections(arg, clsId, state);
            }
            return;
        }
        if (expr instanceof HirExpr.ThisRef tr && tr.enclosingClassId() == clsId) {
            state[1] = 1;
            return;
        }
        if (expr instanceof HirExpr.Literally lit) {
            scanOnlyThisFieldProjections(lit.body(), clsId, state);
            return;
        }
        expr.forEachChild(child -> scanOnlyThisFieldProjections(child, clsId, state));
    }

    static int countOnlyVarFieldProjections(List<HirExpr> stmts, int varId) {
        int[] state = {0, 0}; // [0] = projection count, [1] = 1 if escaped
        for (HirExpr s : stmts) {
            scanOnlyVarFieldProjections(s, varId, state);
            if (state[1] != 0) return 0;
        }
        return state[0];
    }

    private static void scanOnlyVarFieldProjections(HirExpr expr, int varId, int[] state) {
        if (expr == null || state[1] != 0) return;
        if (expr instanceof HirExpr.FieldGet g
                && g.target() instanceof HirFieldTarget.ThisField
                && isVarReadOf(g.receiver(), varId)) {
            state[0]++;
            return;
        }
        if (expr instanceof HirExpr.DirectNew rn
                && rn.classRefIsInstance()
                && isVarReadOf(rn.classRef(), varId)) {
            for (HirExpr arg : rn.args()) {
                scanOnlyVarFieldProjections(arg, varId, state);
            }
            return;
        }
        if (expr instanceof HirExpr.VarRead vr && vr.var().id() == varId) {
            state[1] = 1;
            return;
        }
        if (expr instanceof HirExpr.Literally lit) {
            scanOnlyVarFieldProjections(lit.body(), varId, state);
            return;
        }
        expr.forEachChild(child -> scanOnlyVarFieldProjections(child, varId, state));
    }

    private static int estimateConstBranchCredit(
            List<HirExpr> stmts, int paramId, HirExpr.Const cArg, EstimateEnv env) {
        int[] credit = {0};
        for (HirExpr s : stmts) {
            scanConstBranchCredit(s, paramId, cArg, env, credit);
        }
        return credit[0];
    }

    private static void scanConstBranchCredit(
            HirExpr expr, int paramId, HirExpr.Const cArg, EstimateEnv env, int[] credit) {
        if (expr == null || expr instanceof HirExpr.Literally) {
            return;
        }
        if (expr instanceof HirExpr.If i) {
            Boolean condVal = tryEvalConstParamCond(i.cond(), paramId, cArg);
            if (condVal != null) {
                HirExpr deadArm = condVal ? i.elseBranch() : i.thenBranch();
                credit[0] += 4 + estimateOpt(deadArm, false, env);
            } else if (referencesParamInGuard(i.cond(), paramId)) {
                credit[0] += 6;
            }
        } else if (expr instanceof HirExpr.Match m
                && isVarReadOf(m.scrutinee(), paramId)
                && m.arms().size() >= 2) {
            int armsBytes = 0;
            for (HirExpr.MatchArm arm : m.arms()) {
                armsBytes +=
                        3
                                + estimatePattern(arm.pattern(), env)
                                + estimateExpr(arm.body(), false, env);
            }
            credit[0] += 4 + (armsBytes * (m.arms().size() - 1)) / m.arms().size();
        }
        expr.forEachChild(child -> scanConstBranchCredit(child, paramId, cArg, env, credit));
    }

    private static Boolean tryEvalConstParamCond(HirExpr cond, int paramId, HirExpr.Const cArg) {
        HirExpr u = HirRewriter.unwrapTransparent(cond);
        if (isVarReadOf(u, paramId) && cArg.value() instanceof Boolean bv) {
            return bv;
        }
        if (u instanceof HirExpr.Unary un
                && un.op() == HirExpr.UnaryOp.NOT
                && isVarReadOf(un.operand(), paramId)
                && cArg.value() instanceof Boolean bv) {
            return !bv;
        }
        if (u instanceof HirExpr.Binary b) {
            HirExpr.Const other = null;
            boolean paramOnLeft = false;
            if (isVarReadOf(b.left(), paramId)
                    && HirRewriter.unwrapTransparent(b.right()) instanceof HirExpr.Const rc) {
                other = rc;
                paramOnLeft = true;
            } else if (isVarReadOf(b.right(), paramId)
                    && HirRewriter.unwrapTransparent(b.left()) instanceof HirExpr.Const lc) {
                other = lc;
            }
            if (other != null) {
                Object lv = paramOnLeft ? cArg.value() : other.value();
                Object rv = paramOnLeft ? other.value() : cArg.value();
                return evalSimpleComparison(b.op(), lv, rv);
            }
        }
        return null;
    }

    private static Boolean evalSimpleComparison(HirExpr.BinaryOp op, Object lv, Object rv) {
        if (op == HirExpr.BinaryOp.EQ || op == HirExpr.BinaryOp.NEQ) {
            boolean eq =
                    (lv instanceof Number ln && rv instanceof Number rn)
                            ? Double.compare(ln.doubleValue(), rn.doubleValue()) == 0
                                    && ln.longValue() == rn.longValue()
                            : Objects.equals(lv, rv);
            return op == HirExpr.BinaryOp.EQ ? eq : !eq;
        }
        if (lv instanceof Number ln && rv instanceof Number rn) {
            double ld = ln.doubleValue();
            double rd = rn.doubleValue();
            return switch (op) {
                case LT -> ld < rd;
                case LTE -> ld <= rd;
                case GT -> ld > rd;
                case GTE -> ld >= rd;
                default -> null;
            };
        }
        return null;
    }

    private static boolean referencesParamInGuard(HirExpr cond, int paramId) {
        HirExpr u = HirRewriter.unwrapTransparent(cond);
        if (isVarReadOf(u, paramId)) {
            return true;
        }
        if (u instanceof HirExpr.Is is && isVarReadOf(is.left(), paramId)) {
            return true;
        }
        if (u instanceof HirExpr.Logic l) {
            return referencesParamInGuard(l.left(), paramId)
                    || referencesParamInGuard(l.right(), paramId);
        }
        return false;
    }

    private static boolean isVarReadOf(HirExpr expr, int varId) {
        HirExpr u = HirRewriter.unwrapTransparent(expr);
        return u instanceof HirExpr.VarRead vr && vr.var().id() == varId;
    }

    private static int countVarReads(List<HirExpr> stmts, int varId) {
        int[] count = {0};
        for (HirExpr s : stmts) {
            scanVarReads(s, varId, count);
        }
        return count[0];
    }

    private static void scanVarReads(HirExpr expr, int varId, int[] count) {
        if (expr == null) return;
        if (expr instanceof HirExpr.VarRead vr && vr.var().id() == varId) {
            count[0]++;
            return;
        }
        if (expr instanceof HirExpr.Literally lit) {
            scanVarReads(lit.body(), varId, count);
            return;
        }
        expr.forEachChild(child -> scanVarReads(child, varId, count));
    }

    private static int countThisReads(List<HirExpr> stmts, int clsId) {
        int[] count = {0};
        for (HirExpr s : stmts) {
            scanThisReads(s, clsId, count);
        }
        return count[0];
    }

    private static void scanThisReads(HirExpr expr, int clsId, int[] count) {
        if (expr == null) return;
        if (expr instanceof HirExpr.ThisRef tr && tr.enclosingClassId() == clsId) {
            count[0]++;
            return;
        }
        expr.forEachChild(child -> scanThisReads(child, clsId, count));
    }

    private static int countDynamicCallsOnVar(List<HirExpr> stmts, int varId) {
        int[] count = {0};
        for (HirExpr s : stmts) {
            scanDynamicCallsOnVar(s, varId, count);
        }
        return count[0];
    }

    private static void scanDynamicCallsOnVar(HirExpr expr, int varId, int[] count) {
        if (expr == null || expr instanceof HirExpr.Literally) return;
        if (expr instanceof HirExpr.Call dc
                && dc.target() instanceof HirCallTarget.Dynamic
                && isVarReadOf(dc.receiver(), varId)) {
            count[0]++;
        }
        expr.forEachChild(child -> scanDynamicCallsOnVar(child, varId, count));
    }

    // ---------------------------------------------------------------- calibrated HIR byte weights

    static int estimateOpt(HirExpr expr, boolean inBranchTest, EstimateEnv env) {
        return expr != null ? estimateExpr(expr, inBranchTest, env) : 0;
    }

    private static int sumExprs(List<HirExpr> exprs, EstimateEnv env) {
        int sum = 0;
        for (HirExpr e : exprs) {
            sum += estimateExpr(e, false, env);
        }
        return sum;
    }

    private static int sumCallArgs(List<HirCallArg> args, EstimateEnv env) {
        int sum = 0;
        for (HirCallArg a : args) {
            sum += estimateExpr(a.value(), false, env);
        }
        return sum;
    }

    static int estimateExpr(HirExpr expr, boolean inBranchTest, EstimateEnv env) {
        int checkPenalty = expr.meta().checkedType() != null ? 6 : 0;
        int body =
                switch (expr) {
                    case HirExpr.Annotation a -> estimateExpr(a.operand(), inBranchTest, env);
                    case HirExpr.Literally l -> estimateExpr(l.body(), inBranchTest, env);
                    case HirExpr.Block b ->
                            (b.opensNamespaceScope() ? 14 : 0) + sumExprs(b.statements(), env);
                    case HirExpr.Const c -> estimateConstBytes(c);
                    case HirExpr.CoreCollectionRef ignored -> 3;
                    case HirExpr.CoreExceptionRef ignored -> 3;
                    case HirExpr.FunctionRef ignored -> 3;
                    case HirExpr.ClassExpr ignored -> 12;
                    case HirExpr.InterfaceExpr ignored -> 12;
                    case HirExpr.VarRead v -> v.var().cell() ? 5 : 2;
                    case HirExpr.ThisRef ignored -> 1;
                    case HirExpr.RecurseRef ignored -> 2;
                    case HirExpr.NameRead ignored -> 7;
                    case HirExpr.EnumConstRef e ->
                            3
                                    + (e.receiver() != null
                                                    && !HirCaptureFreeAnalysis
                                                            .isPureDefinedStaticCallee(e.receiver())
                                            ? estimateExpr(e.receiver(), false, env)
                                            : 0);
                    case HirExpr.Def d ->
                            (d.target().kind() == LoweringTargets.DefKind.LEXICAL && d.var() != null
                                            ? (d.var().cell() ? 6 : 2)
                                            : 8)
                                    + estimateOpt(d.value(), false, env);
                    case HirExpr.VarAssign a ->
                            (a.operator() != null ? 5 : 2)
                                    + (a.var().cell() ? 3 : 0)
                                    + estimateExpr(a.value(), false, env);
                    case HirExpr.NameAssign a -> 9 + estimateExpr(a.value(), false, env);
                    case HirExpr.FieldGet g ->
                            switch (g.target()) {
                                case HirFieldTarget.ModuleExport ignored ->
                                        5 + estimateExpr(g.receiver(), false, env);
                                case HirFieldTarget.ThisField tf ->
                                        3
                                                + (tf.definitelyDefined() ? 0 : 6)
                                                + (g.receiver().meta().nonNull() ? 0 : 5)
                                                + estimateExpr(g.receiver(), false, env);
                                case HirFieldTarget.JavaField jf ->
                                        3
                                                + (jf.pureStaticReceiver()
                                                        ? 0
                                                        : estimateOpt(g.receiver(), false, env));
                                case HirFieldTarget.DynamicMember ignored ->
                                        7 + estimateExpr(g.receiver(), false, env);
                                case HirFieldTarget.ThisFieldInit ignored -> 3;
                            };
                    case HirExpr.FieldSet a ->
                            switch (a.target()) {
                                case HirFieldTarget.ThisFieldInit ignored ->
                                        4 + estimateExpr(a.value(), false, env);
                                case HirFieldTarget.ThisField ignored ->
                                        (a.operator() != null ? 7 : 3)
                                                + (a.receiver().meta().nonNull() ? 0 : 5)
                                                + estimateExpr(a.receiver(), false, env)
                                                + estimateExpr(a.value(), false, env);
                                case HirFieldTarget.JavaField jf ->
                                        (a.operator() != null ? 7 : 3)
                                                + (jf.pureStaticReceiver()
                                                        ? 0
                                                        : estimateOpt(a.receiver(), false, env))
                                                + estimateExpr(a.value(), false, env);
                                case HirFieldTarget.DynamicMember ignored ->
                                        9
                                                + estimateExpr(a.receiver(), false, env)
                                                + estimateExpr(a.value(), false, env);
                                case HirFieldTarget.ModuleExport ignored ->
                                        9 + estimateExpr(a.value(), false, env);
                            };
                    case HirExpr.Intrinsic in ->
                            switch (in.op()) {
                                case org.babblelang.ir.hir.HirIntrinsic.IntParseFallback ignored ->
                                        6;
                                case org.babblelang.ir.hir.HirIntrinsic.ArrayCreate c ->
                                        (c.kind() == LoweringTargets.ArrayCreationKind.SIZE
                                                        ? 3
                                                        : 6 + 4 * in.args().size())
                                                + sumExprs(in.args(), env);
                                case org.babblelang.ir.hir.HirIntrinsic.ArrayOp op ->
                                        estimateArrayOpBytes(in, op, env);
                                case org.babblelang.ir.hir.HirIntrinsic.SliceOp op ->
                                        (op.kind() == LoweringTargets.SliceOpKind.SIZE ? 3 : 6)
                                                + estimateExpr(in.receiver(), false, env)
                                                + sumExprs(in.args(), env);
                                case org.babblelang.ir.hir.HirIntrinsic.TensorOp ignored ->
                                        12
                                                + (in.receiver() != null
                                                        ? estimateExpr(in.receiver(), false, env)
                                                        : 0)
                                                + sumExprs(in.args(), env);
                                case org.babblelang.ir.hir.HirIntrinsic.NdSeqOp ignored ->
                                        10
                                                + estimateOpt(in.receiver(), false, env)
                                                + sumExprs(in.args(), env);
                                case org.babblelang.ir.hir.HirIntrinsic.AutogradOp ignored ->
                                        16
                                                + estimateOpt(in.receiver(), false, env)
                                                + sumExprs(in.args(), env);
                                case org.babblelang.ir.hir.HirIntrinsic.Range r ->
                                        8
                                                + estimateExpr(r.start(in.args()), false, env)
                                                + estimateExpr(r.end(in.args()), false, env);
                                case org.babblelang.ir.hir.HirIntrinsic.EnumOp e ->
                                        4
                                                + estimateOpt(in.receiver(), false, env)
                                                + estimateOpt(e.arg(in.args()), false, env);
                                case org.babblelang.ir.hir.HirIntrinsic.FlagSetOp fs ->
                                        (switch (fs.kind()) {
                                                    case BITS -> 0;
                                                    case SIZE, FROM_BITS_TRUNCATING -> 3;
                                                    default -> 5;
                                                })
                                                + estimateOpt(in.receiver(), false, env)
                                                + sumExprs(in.args(), env);
                            };
                    case HirExpr.TensorFusedKernel fk -> 24 + sumExprs(fk.inputs(), env);
                    case HirExpr.Unary u ->
                            (u.meta().kind().isPrimitive()
                                            ? (u.op() == HirExpr.UnaryOp.NEGATE ? 1 : 3)
                                            : 5)
                                    + estimateExpr(u.operand(), false, env);
                    case HirExpr.Binary b -> estimateBinaryBytes(b, inBranchTest, env);
                    case HirExpr.Logic l ->
                            4
                                    + estimateExpr(l.left(), true, env)
                                    + estimateExpr(l.right(), inBranchTest, env);
                    case HirExpr.Coerce c ->
                            switch (c.op()) {
                                case org.babblelang.ir.hir.CoerceOp.ProvenConvert pc ->
                                        estimateProvenConvertOp(
                                                        c.operand().meta().kind(), pc.targetKind())
                                                + estimateExpr(c.operand(), false, env);
                                case org.babblelang.ir.hir.CoerceOp.Widen ignored ->
                                        1 + estimateExpr(c.operand(), false, env);
                                case org.babblelang.ir.hir.CoerceOp.Convert cv ->
                                        (cv.isChecked() ? 5 : 3)
                                                + estimateExpr(c.operand(), false, env);
                                case org.babblelang.ir.hir.CoerceOp.BoxFlagSet ignored ->
                                        4 + estimateExpr(c.operand(), false, env);
                                case org.babblelang.ir.hir.CoerceOp.UnboxFlagSet ignored ->
                                        3 + estimateExpr(c.operand(), false, env);
                                case org.babblelang.ir.hir.CoerceOp.NonNull ignored ->
                                        (c.operand().meta().nonNull() ? 0 : 5)
                                                + estimateExpr(c.operand(), false, env);
                                case org.babblelang.ir.hir.CoerceOp.SpreadAdapt ignored ->
                                        8 + estimateExpr(c.operand(), false, env);
                                case org.babblelang.ir.hir.CoerceOp.JavaSamAdapt ignored ->
                                        8 + estimateExpr(c.operand(), false, env);
                            };
                    case HirExpr.Is is ->
                            4 * Math.max(1, is.intersectionTargets().size())
                                    + estimateExpr(is.left(), false, env);
                    case HirExpr.As as -> 4 + estimateExpr(as.left(), false, env);
                    case HirExpr.If i ->
                            (i.elseBranch() != null ? 6 : 4)
                                    + estimateExpr(i.cond(), true, env)
                                    + estimateExpr(i.thenBranch(), false, env)
                                    + estimateOpt(i.elseBranch(), false, env);
                    case HirExpr.While w ->
                            6
                                    + estimateExpr(w.cond(), true, env)
                                    + estimateExpr(w.body(), false, env);
                    case HirExpr.For f -> {
                        if (f.countedRange() != null) {
                            HirExpr.CountedRangeLoop cr = f.countedRange();
                            yield 12
                                    + estimateExpr(cr.start(), false, env)
                                    + estimateExpr(cr.end(), false, env)
                                    + estimateOpt(cr.step(), false, env)
                                    + sumExprs(f.body(), env);
                        }
                        yield 22 + estimateExpr(f.iterable(), false, env) + sumExprs(f.body(), env);
                    }
                    case HirExpr.Match m -> estimateMatchBytes(m, env);
                    case HirExpr.Try t -> {
                        int total =
                                12 + sumExprs(t.tryBody(), env) + sumExprs(t.finallyBody(), env);
                        for (HirExpr.HirCatch cc : t.catches()) {
                            total += 6 + sumExprs(cc.body(), env);
                        }
                        yield total;
                    }
                    case HirExpr.Parallel p -> {
                        int total = 24 + sumExprs(p.joinBody(), env);
                        for (HirExpr.ParallelBranch br : p.branches()) {
                            total += estimateExpr(br.value(), false, env);
                        }
                        yield total;
                    }
                    case HirExpr.Break b -> 3 + estimateOpt(b.value(), false, env);
                    case HirExpr.Continue ignored -> 3;
                    case HirExpr.Return r -> 1 + estimateOpt(r.value(), false, env);
                    case HirExpr.Throw t ->
                            (t.isJavaThrowable() ? 1 : 4) + estimateExpr(t.value(), false, env);
                    case HirExpr.DirectNew d ->
                            (d.hasOptionalMask() ? 5 : 7)
                                    + (HirCaptureFreeAnalysis.canElideSingletonClassRef(d)
                                            ? 0
                                            : estimateOpt(d.classRef(), false, env))
                                    + sumExprs(d.args(), env);
                    case HirExpr.RecordReuse r ->
                            1
                                    + 3 * r.args().size()
                                    + estimateExpr(r.target(), false, env)
                                    + sumExprs(r.args(), env);
                    case HirExpr.Call c ->
                            switch (c.target()) {
                                case HirCallTarget.DirectBabble db -> {
                                    boolean capFree = isCaptureFreeDirectCall(db, env);
                                    int disp = capFree ? 3 : 9;
                                    int callee =
                                            (capFree
                                                            && HirCaptureFreeAnalysis
                                                                    .isPureDefinedStaticCallee(
                                                                            c.receiver()))
                                                    ? 0
                                                    : estimateOpt(c.receiver(), false, env);
                                    yield disp + callee + sumCallArgs(c.args(), env);
                                }
                                case HirCallTarget.DirectThisMethod _ ->
                                        3
                                                + (c.receiver().meta().nonNull() ? 0 : 5)
                                                + estimateExpr(c.receiver(), false, env)
                                                + sumCallArgs(c.args(), env);
                                case HirCallTarget.DirectStaticMethod ds -> {
                                    boolean capFree = isCaptureFreeDirectStaticCall(ds, env);
                                    boolean pureRecv =
                                            capFree
                                                    && HirCaptureFreeAnalysis
                                                            .isPureDefinedStaticCallee(
                                                                    c.receiver());
                                    int disp =
                                            capFree
                                                    ? (pureRecv || ds.externalTarget() != null
                                                            ? 3
                                                            : 11)
                                                    : 15;
                                    int recv = pureRecv ? 0 : estimateOpt(c.receiver(), false, env);
                                    yield disp + recv + sumCallArgs(c.args(), env);
                                }
                                case HirCallTarget.Interface _ ->
                                        5
                                                + (c.receiver().meta().nonNull() ? 0 : 5)
                                                + estimateExpr(c.receiver(), false, env)
                                                + sumCallArgs(c.args(), env);
                                case HirCallTarget.JavaMethod jm ->
                                        (jm.target().method().getDeclaringClass().isInterface()
                                                        ? 5
                                                        : 3)
                                                + (jm.pureStaticReceiver()
                                                        ? 0
                                                        : estimateOpt(c.receiver(), false, env))
                                                + sumCallArgs(c.args(), env);
                                case HirCallTarget.JavaConstructor jc ->
                                        7
                                                + (jc.pureStaticCallee()
                                                        ? 0
                                                        : estimateOpt(c.receiver(), false, env))
                                                + sumCallArgs(c.args(), env);
                                case HirCallTarget.CoreCollection _ ->
                                        6 + sumCallArgs(c.args(), env);
                                case HirCallTarget.CoreMethod _ ->
                                        5
                                                + estimateExpr(c.receiver(), false, env)
                                                + sumCallArgs(c.args(), env);
                                case HirCallTarget.SelfRecurse _ -> 5 + sumCallArgs(c.args(), env);
                                case HirCallTarget.Dynamic _ ->
                                        12
                                                + estimateExpr(c.receiver(), false, env)
                                                + sumCallArgs(c.args(), env);
                                case HirCallTarget.Safe _ ->
                                        14
                                                + estimateExpr(c.receiver(), false, env)
                                                + sumCallArgs(c.args(), env);
                                case HirCallTarget.Super _ -> 14 + sumCallArgs(c.args(), env);
                                case HirCallTarget.OverloadDispatch od ->
                                        10
                                                + estimateOpt(c.receiver(), false, env)
                                                + sumCallArgs(c.args(), env)
                                                + 6 * od.branches().size();
                            };
                    case HirExpr.SelfTailCall c ->
                            3 + 2 * c.args().size() + sumCallArgs(c.args(), env);
                    case HirExpr.MakeOverloadSet c -> 10 + sumExprs(c.operands(), env);
                    case HirExpr.OverloadSelect c -> 4 + estimateExpr(c.set(), false, env);
                };
        return body + checkPenalty;
    }

    static boolean isCaptureFreeDirectCall(HirCallTarget.DirectBabble c, EstimateEnv env) {
        return c.externalTarget() != null
                ? c.externalTarget().captureFreeStatic()
                : env.captureFreeFns.contains(c.targetFunctionId());
    }

    static boolean isCaptureFreeDirectStaticCall(
            HirCallTarget.DirectStaticMethod c, EstimateEnv env) {
        return c.externalTarget() != null
                ? c.externalTarget().captureFreeStatic()
                : env.captureFreeFns.contains(c.targetFunctionId());
    }

    private static int estimateConstBytes(HirExpr.Const c) {
        Object v = c.value();
        if (v == null || v instanceof Boolean) {
            return 1;
        }
        PrimitiveKind k = c.meta().kind();
        if (k == PrimitiveKind.LONG && v instanceof Number n) {
            long lv = n.longValue();
            return (lv == 0L || lv == 1L) ? 1 : 3;
        }
        if (k == PrimitiveKind.DOUBLE && v instanceof Number n) {
            double dv = n.doubleValue();
            return (Double.compare(dv, 0.0d) == 0 || Double.compare(dv, 1.0d) == 0) ? 1 : 3;
        }
        if (v instanceof Number n && k.isPrimitive()) {
            int iv = n.intValue();
            if (iv >= -1 && iv <= 5) {
                return 1;
            }
        }
        return 2;
    }

    private static int estimateProvenConvertOp(PrimitiveKind from, PrimitiveKind to) {
        if (from == to || (isJvmIntCarrier(from) && to == PrimitiveKind.INT)) {
            return 0;
        }
        return 1;
    }

    private static boolean isJvmIntCarrier(PrimitiveKind k) {
        return switch (k) {
            case BOOL, BYTE, SHORT, CHAR, INT -> true;
            default -> false;
        };
    }

    private static int estimateArrayOpBytes(
            HirExpr.Intrinsic in, org.babblelang.ir.hir.HirIntrinsic.ArrayOp op, EstimateEnv env) {
        int base =
                switch (op.kind()) {
                    case SIZE -> 1;
                    case GET, SET -> op.elemKind().isPrimitive() ? 1 : 4;
                    case COPY,
                            FILL,
                            FILL_ALL,
                            FILL_RANGE,
                            COPY_OF,
                            COPY_OF_STRICT,
                            COPY_TO,
                            GET_U8,
                            GET_I16_LE,
                            GET_I16_BE,
                            GET_U16_LE,
                            GET_U16_BE,
                            GET_I32_LE,
                            GET_I32_BE,
                            GET_I64_LE,
                            GET_I64_BE,
                            GET_F32_LE,
                            GET_F32_BE,
                            GET_F64_LE,
                            GET_F64_BE,
                            SET_I16_LE,
                            SET_I16_BE,
                            SET_I32_LE,
                            SET_I32_BE,
                            SET_I64_LE,
                            SET_I64_BE,
                            SET_F32_LE,
                            SET_F32_BE,
                            SET_F64_LE,
                            SET_F64_BE,
                            EQUALS,
                            MISMATCH,
                            HASH_CODE,
                            TO_STRING ->
                            3;
                };
        return base + estimateExpr(in.receiver(), false, env) + sumExprs(in.args(), env);
    }

    private static int estimateBinaryBytes(
            HirExpr.Binary b, boolean inBranchTest, EstimateEnv env) {
        int children = estimateExpr(b.left(), false, env) + estimateExpr(b.right(), false, env);
        if (b.op().isComparison()) {
            boolean primCmp =
                    b.left().meta().kind().isPrimitive() && b.right().meta().kind().isPrimitive();
            int opBytes = primCmp ? (inBranchTest ? 3 : 6) : 6;
            return opBytes + children;
        }
        if (!b.meta().kind().isPrimitive()) {
            return 6 + children;
        }
        int opBytes =
                switch (b.op()) {
                    case DIV, FLOOR_DIV, MOD -> 3;
                    default -> 1;
                };
        return opBytes + children;
    }

    private static int estimateMatchBytes(HirExpr.Match m, EstimateEnv env) {
        int total = 4 + estimateExpr(m.scrutinee(), false, env);
        for (HirExpr.MatchArm arm : m.arms()) {
            total +=
                    3
                            + estimatePattern(arm.pattern(), env)
                            + estimateOpt(arm.guard(), true, env)
                            + estimateExpr(arm.body(), false, env);
        }
        if (m.elseArm() != null) {
            total += estimateExpr(m.elseArm().body(), false, env);
        }
        return total;
    }

    static int estimatePattern(HirPattern pat, EstimateEnv env) {
        return switch (pat) {
            case HirPattern.Const ignored -> 4;
            case HirPattern.BabbleEnumConst ignored -> 4;
            case HirPattern.Wildcard ignored -> 0;
            case HirPattern.ValueExpr v -> 5 + estimateExpr(v.expr(), false, env);
            case HirPattern.TypeTest t -> 4 * Math.max(1, t.intersectionTargets().size());
            case HirPattern.Bind b -> 2 + (b.inner() != null ? estimatePattern(b.inner(), env) : 0);
            case HirPattern.Or o -> {
                int sum = 0;
                for (HirPattern alt : o.alternatives()) {
                    sum += estimatePattern(alt, env);
                }
                yield sum;
            }
            case HirPattern.Relational r -> 4 + estimateExpr(r.rhs(), false, env);
            case HirPattern.RangeTest r ->
                    8
                            + estimateExpr(r.lo(), false, env)
                            + estimateExpr(r.hi(), false, env)
                            + estimateOpt(r.step(), false, env);
            case HirPattern.Membership m -> 8 + estimateExpr(m.container(), false, env);
            case HirPattern.RecordDestructure rd -> {
                int sum = 6;
                for (HirPattern fp : rd.fieldPatterns()) {
                    sum += 3 + estimatePattern(fp, env);
                }
                yield sum;
            }
            case HirPattern.SequenceDestructure sd -> {
                int sum = 10;
                for (HirPattern ep : sd.elemPatterns()) {
                    sum += 4 + estimatePattern(ep, env);
                }
                yield sum;
            }
        };
    }
}
