package org.babblelang.opt.hir.ad;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.AutogradPlan;
import org.babblelang.analysis.model.AutogradPlan.ParamTreeNode;
import org.babblelang.analysis.model.LoweringTargets.ArrayCreationKind;
import org.babblelang.analysis.model.LoweringTargets.ArrayOpKind;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirVar;

/**
 * Forward-mode JVP {@link HirFunction} transformer ({@code BIP107-I4}).
 *
 * <p>Lowers {@code std/autograd.jvp(f, x, v)} into a direct call to a synthesized {@code
 * $ad_jvp$<f>(x, v, ...captures) -> tuple(y, dy)} function propagating primal and tangent values in
 * lockstep across straight-line ops, tensors, parameter trees, helper calls, and structured control
 * flow.
 */
final class HirAdJvpTransform {

    private record Dual(HirExpr primal, HirExpr tangent) {}

    private HirAdJvpTransform() {}

    static HirExpr lowerJvpCall(
            HirAdContext ctx,
            int ownerId,
            List<HirVar> ownerVars,
            AutogradPlan plan,
            List<HirExpr> args,
            int line) {
        HirFunction targetFn = ctx.requireCallback(args.get(0), 1);
        List<HirExpr> stmts = new ArrayList<>();
        HirVar xVar =
                ctx.freshVar(ownerId, "$jvpX", plan.paramTree().storageKind(), false, ownerVars);
        HirVar vVar =
                ctx.freshVar(ownerId, "$jvpV", plan.paramTree().storageKind(), false, ownerVars);
        stmts.add(HirAdContext.def(xVar, args.get(1), line));
        stmts.add(HirAdContext.def(vVar, args.get(2), line));

        JvpTarget synth =
                ensureJvpFunction(ctx, targetFn, Set.of(0), Map.of(0, plan.paramTree()), line);
        List<HirExpr> callArgs = new ArrayList<>(2 + synth.liftedCaptures().size());
        callArgs.add(HirAdContext.varRead(xVar, line));
        callArgs.add(HirAdContext.varRead(vVar, line));
        for (HirVar cap : synth.liftedCaptures()) {
            callArgs.add(HirAdContext.varRead(cap, line));
        }
        stmts.add(HirAdContext.callDirectFn(synth.jvpFn(), callArgs, line));
        return HirAdContext.block(stmts, List.of(), PrimitiveKind.NONE, line);
    }

    record JvpTarget(HirFunction jvpFn, List<HirVar> liftedCaptures) {}

    static JvpTarget ensureJvpFunction(
            HirAdContext ctx,
            HirFunction rawFn,
            Set<Integer> activeOrigParams,
            Map<Integer, ParamTreeNode> paramTrees,
            int callLine) {
        String cacheKey =
                rawFn.id()
                        + ":"
                        + activeOrigParams
                        + ":"
                        + HirAdTreeInferer.treeMapSignature(paramTrees);
        boolean cacheable = rawFn.capturedVars().isEmpty();
        if (cacheable) {
            Integer hit = ctx.jvpFnCache.get(cacheKey);
            if (hit != null) {
                return new JvpTarget(ctx.functions.get(hit), List.of());
            }
        }
        HirAdLoopDesugarer.PreparedFunction prep = HirAdLoopDesugarer.prepare(ctx, rawFn);
        HirFunction fn = prep.fn();
        int jvpFnId = fn.id();
        if (cacheable) {
            ctx.jvpFnCache.put(cacheKey, jvpFnId);
        }

        HirAdActivityAnalysis activity = HirAdActivityAnalysis.analyze(fn, activeOrigParams);
        HirAdTreeInferer trees = HirAdTreeInferer.infer(ctx, fn, paramTrees);

        List<HirVar> declVars = new ArrayList<>(fn.declaredVars());
        Map<Integer, HirVar> tangentVars = new HashMap<>();
        List<HirParam> jvpParams = new ArrayList<>();
        int origArity = rawFn.params().size();
        for (int i = 0; i < fn.params().size(); i++) {
            HirParam p = fn.params().get(i);
            jvpParams.add(p);
            if (i < origArity && activeOrigParams.contains(i)) {
                HirParam dp = ctx.freshParam(jvpFnId, "$d_" + p.name(), p.kind(), false, fn.line());
                jvpParams.add(dp);
                tangentVars.put(p.var().id(), dp.var());
            }
        }

        String jvpName = HirAdContext.derivativeName(rawFn, "jvp");
        if (cacheable) {
            // Recursive calls find the function while its body is being generated
            ctx.registerFunctionWithId(
                    jvpFnId,
                    jvpName,
                    jvpParams,
                    declVars,
                    List.of(),
                    PrimitiveKind.NONE,
                    null,
                    List.of(),
                    fn.line());
        }

        JvpWorker worker = new JvpWorker(ctx, jvpFnId, declVars, activity, trees, tangentVars);
        List<HirExpr> jvpBody = new ArrayList<>();
        Dual last = worker.transformStmtList(fn.body(), jvpBody, callLine);
        jvpBody.add(HirAdContext.tupleCreate(List.of(last.primal(), last.tangent()), callLine));

        HirFunction jvpFn =
                ctx.registerFunctionWithId(
                        jvpFnId,
                        jvpName,
                        jvpParams,
                        declVars,
                        List.of(),
                        PrimitiveKind.NONE,
                        null,
                        jvpBody,
                        fn.line());
        return new JvpTarget(jvpFn, prep.liftedCaptures());
    }

    private static final class JvpWorker {
        final HirAdContext ctx;
        final int fnId;
        final List<HirVar> declVars;
        final HirAdActivityAnalysis activity;
        final HirAdTreeInferer trees;
        final Map<Integer, HirVar> tangentVars;

        JvpWorker(
                HirAdContext ctx,
                int fnId,
                List<HirVar> declVars,
                HirAdActivityAnalysis activity,
                HirAdTreeInferer trees,
                Map<Integer, HirVar> tangentVars) {
            this.ctx = ctx;
            this.fnId = fnId;
            this.declVars = declVars;
            this.activity = activity;
            this.trees = trees;
            this.tangentVars = tangentVars;
        }

        HirVar ensureTangentVar(HirVar v) {
            return tangentVars.computeIfAbsent(
                    v.id(),
                    ignored ->
                            ctx.freshVar(
                                    fnId,
                                    "$d_" + v.name(),
                                    v.primitiveKind(),
                                    v.mutable(),
                                    declVars));
        }

        HirExpr zeroForExpr(HirExpr sourceExpr, HirExpr primalRef, int line) {
            return HirAdTreeInferer.buildZero(
                    ctx,
                    fnId,
                    declVars,
                    trees.treeOfExpr(sourceExpr),
                    primalRef,
                    sourceExpr.meta().kind(),
                    line);
        }

        HirExpr zeroForVar(HirVar v, HirExpr primalRef, int line) {
            return HirAdTreeInferer.buildZero(
                    ctx, fnId, declVars, trees.treeOfVar(v), primalRef, v.primitiveKind(), line);
        }

        Dual transformStmtList(List<HirExpr> stmts, List<HirExpr> out, int fallbackLine) {
            if (stmts.isEmpty()) {
                HirExpr n = HirAdContext.constNull(fallbackLine);
                return new Dual(n, n);
            }
            for (int i = 0; i < stmts.size() - 1; i++) {
                Dual d = transform(stmts.get(i), out);
                if (!(d.primal() instanceof HirExpr.VarRead)
                        && !(d.primal() instanceof HirExpr.Const)) {
                    out.add(d.primal());
                }
            }
            return transform(stmts.get(stmts.size() - 1), out);
        }

        Dual bindDual(HirExpr sourceExpr, Dual d, List<HirExpr> out) {
            int line = sourceExpr.meta().line();
            PrimitiveKind pk = sourceExpr.meta().kind();
            HirExpr p = d.primal();
            if (!(p instanceof HirExpr.VarRead || p instanceof HirExpr.Const)) {
                HirVar pv = ctx.freshVar(fnId, "$jp", pk, false, declVars);
                out.add(HirAdContext.def(pv, p, line));
                p = HirAdContext.varRead(pv, line);
            }
            HirExpr t = d.tangent();
            if (t == null) {
                t = zeroForExpr(sourceExpr, p, line);
            } else if (!(t instanceof HirExpr.VarRead || t instanceof HirExpr.Const)) {
                HirVar tv = ctx.freshVar(fnId, "$jt", pk, false, declVars);
                out.add(HirAdContext.def(tv, t, line));
                t = HirAdContext.varRead(tv, line);
            }
            return new Dual(p, t);
        }

        Dual transform(HirExpr expr, List<HirExpr> out) {
            int line = expr.meta().line();
            PrimitiveKind kind = expr.meta().kind();
            if (expr instanceof HirExpr.Const c) {
                return new Dual(
                        c,
                        HirAdScalarRules.isFloatKind(kind)
                                ? HirAdContext.constFloatScalar(0.0, kind, line)
                                : c);
            }
            if (!activity.needsTransform(expr)) {
                HirVar pv = ctx.freshVar(fnId, "$ji", kind, false, declVars);
                out.add(HirAdContext.def(pv, expr, line));
                HirExpr pRef = HirAdContext.varRead(pv, line);
                HirExpr tRef =
                        HirAdScalarRules.isFloatKind(kind)
                                ? HirAdContext.constFloatScalar(0.0, kind, line)
                                : pRef;
                return new Dual(pRef, tRef);
            }

            return switch (expr) {
                case HirExpr.VarRead vr -> {
                    HirVar v = vr.var();
                    if (activity.isVarActive(v) && tangentVars.containsKey(v.id())) {
                        yield new Dual(vr, HirAdContext.varRead(tangentVars.get(v.id()), line));
                    }
                    yield new Dual(vr, zeroForVar(v, vr, line));
                }
                case HirExpr.Def d -> {
                    Dual val = bindDual(d.value(), transform(d.value(), out), out);
                    out.add(HirAdContext.def(d.var(), val.primal(), line));
                    if (activity.isVarActive(d.var())) {
                        HirVar dv = ensureTangentVar(d.var());
                        HirExpr tan =
                                activity.isActive(d.value())
                                        ? val.tangent()
                                        : zeroForVar(
                                                d.var(), HirAdContext.varRead(d.var(), line), line);
                        out.add(HirAdContext.def(dv, tan, line));
                        yield new Dual(
                                HirAdContext.varRead(d.var(), line),
                                HirAdContext.varRead(dv, line));
                    }
                    yield new Dual(HirAdContext.varRead(d.var(), line), val.tangent());
                }
                case HirExpr.VarAssign va -> {
                    Dual val = bindDual(va.value(), transform(va.value(), out), out);
                    HirVar v = va.var();
                    if (activity.isVarActive(v)) {
                        HirVar dv = ensureTangentVar(v);
                        HirExpr tan =
                                activity.isActive(va.value())
                                        ? val.tangent()
                                        : zeroForVar(v, val.primal(), line);
                        HirVar tmpT =
                                ctx.freshVar(fnId, "$jat", v.primitiveKind(), false, declVars);
                        out.add(HirAdContext.def(tmpT, tan, line));
                        out.add(HirAdContext.assign(v, val.primal(), line));
                        out.add(HirAdContext.assign(dv, HirAdContext.varRead(tmpT, line), line));
                        yield new Dual(
                                HirAdContext.varRead(v, line), HirAdContext.varRead(dv, line));
                    }
                    out.add(HirAdContext.assign(v, val.primal(), line));
                    yield new Dual(HirAdContext.varRead(v, line), val.tangent());
                }
                case HirExpr.Unary u -> {
                    Dual op = bindDual(u.operand(), transform(u.operand(), out), out);
                    HirExpr p = new HirExpr.Unary(u.op(), op.primal(), u.operandText(), u.meta());
                    HirExpr t =
                            u.op() == HirExpr.UnaryOp.NEGATE && HirAdScalarRules.isFloatKind(kind)
                                    ? HirAdContext.scalarNeg(op.tangent(), kind, line)
                                    : zeroForExpr(u, p, line);
                    yield bindDual(u, new Dual(p, t), out);
                }
                case HirExpr.Binary b -> {
                    Dual l = bindDual(b.left(), transform(b.left(), out), out);
                    Dual r = bindDual(b.right(), transform(b.right(), out), out);
                    HirExpr p =
                            new HirExpr.Binary(
                                    b.op(),
                                    l.primal(),
                                    r.primal(),
                                    b.leftText(),
                                    b.rightText(),
                                    b.meta());
                    if (HirAdScalarRules.isFloatKind(kind) && !b.op().isComparison()) {
                        HirExpr da =
                                activity.isActive(b.left())
                                        ? l.tangent()
                                        : HirAdContext.constFloatScalar(0.0, kind, line);
                        HirExpr db =
                                activity.isActive(b.right())
                                        ? r.tangent()
                                        : HirAdContext.constFloatScalar(0.0, kind, line);
                        HirExpr t =
                                HirAdScalarRules.binaryJvp(
                                        b.op(), l.primal(), da, r.primal(), db, kind, line);
                        yield bindDual(b, new Dual(p, t), out);
                    }
                    yield bindDual(b, new Dual(p, p), out);
                }
                case HirExpr.Coerce c -> {
                    Dual op = bindDual(c.operand(), transform(c.operand(), out), out);
                    HirExpr p = c.withOperand(op.primal());
                    HirExpr t =
                            HirAdScalarRules.isFloatKind(kind) || kind == PrimitiveKind.NONE
                                    ? HirAdContext.coerceToKind(op.tangent(), kind, line)
                                    : p;
                    yield new Dual(p, t);
                }
                case HirExpr.As a -> {
                    Dual op = bindDual(a.left(), transform(a.left(), out), out);
                    HirExpr p =
                            new HirExpr.As(
                                    op.primal(),
                                    a.target(),
                                    a.samTarget(),
                                    a.targetDescriptor(),
                                    a.meta());
                    HirExpr t =
                            HirAdScalarRules.isFloatKind(kind) || kind == PrimitiveKind.NONE
                                    ? HirAdContext.coerceToKind(op.tangent(), kind, line)
                                    : p;
                    yield new Dual(p, t);
                }
                case HirExpr.Annotation a -> {
                    Dual op = transform(a.operand(), out);
                    yield new Dual(a.withOperand(op.primal()), op.tangent());
                }
                case HirExpr.FieldGet fg when fg.target() instanceof HirFieldTarget.ThisField -> {
                    Dual recv = bindDual(fg.receiver(), transform(fg.receiver(), out), out);
                    HirExpr p = fg.withReceiver(recv.primal());
                    HirExpr t =
                            activity.isActive(fg)
                                    ? fg.withReceiver(recv.tangent())
                                    : zeroForExpr(fg, p, line);
                    yield bindDual(fg, new Dual(p, t), out);
                }
                case HirExpr.DirectNew dn -> {
                    HirExpr clsRef = dn.classRef();
                    List<HirExpr> pArgs = new ArrayList<>(dn.args().size());
                    List<HirExpr> tArgs = new ArrayList<>(dn.args().size());
                    for (int i = 0; i < dn.args().size(); i++) {
                        HirExpr a = dn.args().get(i);
                        Dual d = bindDual(a, transform(a, out), out);
                        pArgs.add(d.primal());
                        tArgs.add(
                                activity.isActive(a)
                                        ? d.tangent()
                                        : zeroForExpr(a, d.primal(), line));
                    }
                    HirExpr p = dn.withRefAndArgs(clsRef, pArgs);
                    HirVar pv = ctx.freshVar(fnId, "$jrecP", PrimitiveKind.NONE, false, declVars);
                    out.add(HirAdContext.def(pv, p, line));
                    HirExpr tClsRef =
                            dn.classRefIsInstance() ? HirAdContext.varRead(pv, line) : clsRef;
                    HirExpr t = dn.withRefAndArgs(tClsRef, tArgs);
                    yield bindDual(dn, new Dual(HirAdContext.varRead(pv, line), t), out);
                }
                case HirExpr.Intrinsic in when in.op() instanceof HirIntrinsic.TensorOp to ->
                        transformTensorOp(in, to, out);
                case HirExpr.Intrinsic in when in.op() instanceof HirIntrinsic.AutogradOp ao ->
                        transformAutogradIntrinsic(in, ao, out);
                case HirExpr.Intrinsic in when in.op() instanceof HirIntrinsic.ArrayCreate ac -> {
                    if (ac.kind() == ArrayCreationKind.OF) {
                        List<HirExpr> pArgs = new ArrayList<>(in.args().size());
                        List<HirExpr> tArgs = new ArrayList<>(in.args().size());
                        for (HirExpr a : in.args()) {
                            Dual d = bindDual(a, transform(a, out), out);
                            pArgs.add(d.primal());
                            tArgs.add(
                                    activity.isActive(a)
                                            ? d.tangent()
                                            : zeroForExpr(a, d.primal(), line));
                        }
                        yield bindDual(in, new Dual(in.withArgs(pArgs), in.withArgs(tArgs)), out);
                    }
                    throw HirAdContext.unsupported(in);
                }
                case HirExpr.Intrinsic in when in.op() instanceof HirIntrinsic.ArrayOp ao -> {
                    Dual recv = bindDual(in.receiver(), transform(in.receiver(), out), out);
                    if (ao.kind() == ArrayOpKind.GET) {
                        Dual idx =
                                bindDual(in.args().get(0), transform(in.args().get(0), out), out);
                        HirExpr p = in.withReceiverAndArgs(recv.primal(), List.of(idx.primal()));
                        HirExpr t = in.withReceiverAndArgs(recv.tangent(), List.of(idx.primal()));
                        yield bindDual(in, new Dual(p, t), out);
                    }
                    if (ao.kind() == ArrayOpKind.SET) {
                        Dual idx =
                                bindDual(in.args().get(0), transform(in.args().get(0), out), out);
                        Dual val =
                                bindDual(in.args().get(1), transform(in.args().get(1), out), out);
                        out.add(
                                in.withReceiverAndArgs(
                                        recv.primal(), List.of(idx.primal(), val.primal())));
                        out.add(
                                in.withReceiverAndArgs(
                                        recv.tangent(), List.of(idx.primal(), val.tangent())));
                        yield new Dual(val.primal(), val.tangent());
                    }
                    throw HirAdContext.unsupported(in);
                }
                case HirExpr.Call c -> transformCall(c, out);
                case HirExpr.Block b -> transformStmtList(b.statements(), out, line);
                case HirExpr.If iff -> {
                    Dual cond = bindDual(iff.cond(), transform(iff.cond(), out), out);
                    HirExpr elseBranch =
                            iff.elseBranch() != null
                                    ? iff.elseBranch()
                                    : HirAdContext.constNull(line);
                    yield bindBranches(
                            iff,
                            new HirExpr.If(
                                    cond.primal(),
                                    transformBranch(iff, iff.thenBranch(), new ArrayList<>(), line),
                                    transformBranch(iff, elseBranch, new ArrayList<>(), line),
                                    HirAdContext.meta(line, branchKind(iff))),
                            out);
                }
                case HirExpr.While w -> {
                    List<HirExpr> condPre = new ArrayList<>();
                    Dual c0 = transform(w.cond(), condPre);
                    HirExpr fullCond;
                    if (condPre.isEmpty()) {
                        fullCond = c0.primal();
                    } else {
                        List<HirExpr> cs = new ArrayList<>(condPre.size() + 1);
                        cs.addAll(condPre);
                        cs.add(c0.primal());
                        fullCond = HirAdContext.block(cs, List.of(), PrimitiveKind.BOOL, line);
                    }
                    List<HirExpr> bodyS = new ArrayList<>();
                    transform(w.body(), bodyS);
                    out.add(
                            new HirExpr.While(
                                    fullCond,
                                    HirAdContext.block(bodyS, List.of(), PrimitiveKind.NONE, line),
                                    HirAdContext.meta(line, PrimitiveKind.NONE)));
                    HirExpr n = HirAdContext.constNull(line);
                    yield new Dual(n, n);
                }
                case HirExpr.Try tr -> transformTry(tr, out);
                case HirExpr.Return r -> {
                    Dual val = bindDual(r.value(), transform(r.value(), out), out);
                    HirExpr retTup =
                            HirAdContext.tupleCreate(List.of(val.primal(), val.tangent()), line);
                    out.add(
                            new HirExpr.Return(
                                    retTup, HirAdContext.meta(line, PrimitiveKind.NONE)));
                    HirExpr n = HirAdContext.constNull(line);
                    yield new Dual(n, n);
                }
                default -> throw HirAdContext.unsupported(expr);
            };
        }

        private Dual transformTensorOp(
                HirExpr.Intrinsic in, HirIntrinsic.TensorOp to, List<HirExpr> out) {
            int line = in.meta().line();
            HirExpr recvP = null;
            HirExpr recvT = null;
            if (in.receiver() != null) {
                Dual rd = bindDual(in.receiver(), transform(in.receiver(), out), out);
                recvP = rd.primal();
                recvT =
                        activity.isActive(in.receiver())
                                ? rd.tangent()
                                : zeroForExpr(in.receiver(), recvP, line);
            }
            int dc = to.dimCount();
            List<HirExpr> pDims = new ArrayList<>(dc);
            for (int i = 0; i < dc; i++) {
                pDims.add(
                        bindDual(in.args().get(i), transform(in.args().get(i), out), out).primal());
            }
            List<HirExpr> rawArgs = to.callArgs(in.args());
            List<HirExpr> pArgs = new ArrayList<>(rawArgs.size());
            List<HirExpr> tArgs = new ArrayList<>(rawArgs.size());
            for (HirExpr a : rawArgs) {
                Dual d = bindDual(a, transform(a, out), out);
                pArgs.add(d.primal());
                tArgs.add(activity.isActive(a) ? d.tangent() : zeroForExpr(a, d.primal(), line));
            }
            HirExpr primalCall =
                    HirExpr.Intrinsic.tensorOp(to.plan(), recvP, pDims, pArgs, false, in.meta());
            HirVar pv = ctx.freshVar(fnId, "$jtp", in.meta().kind(), false, declVars);
            out.add(HirAdContext.def(pv, primalCall, line));
            HirExpr pRef = HirAdContext.varRead(pv, line);
            HirExpr tanExpr =
                    HirAdTensorRules.tensorOpJvp(
                            ctx, fnId, declVars, to, recvP, recvT, pDims, pArgs, tArgs, pRef, line);
            return bindDual(in, new Dual(pRef, tanExpr), out);
        }

        private Dual transformAutogradIntrinsic(
                HirExpr.Intrinsic in, HirIntrinsic.AutogradOp ao, List<HirExpr> out) {
            int line = in.meta().line();
            AutogradPlan plan = ao.plan();
            return switch (plan.kind()) {
                case STOP_GRADIENT -> {
                    Dual d = bindDual(in.args().get(0), transform(in.args().get(0), out), out);
                    yield new Dual(d.primal(), zeroForExpr(in, d.primal(), line));
                }
                case CUSTOM_VJP -> {
                    // Forwards, the derivative is that of the forward function
                    HirFunction fwdFn = ctx.resolveCallableExpr(in.args().get(1));
                    List<HirExpr> fwdArgs = new ArrayList<>(in.args().subList(2, in.args().size()));
                    fwdArgs.set(0, in.args().get(0));
                    HirVar outerPair = jvpCall(fwdFn, fwdArgs, out, line);
                    HirExpr fwdPair =
                            HirAdContext.tupleGet(
                                    HirAdContext.varRead(outerPair, line),
                                    0,
                                    PrimitiveKind.NONE,
                                    line);
                    HirExpr dFwdPair =
                            HirAdContext.tupleGet(
                                    HirAdContext.varRead(outerPair, line),
                                    1,
                                    PrimitiveKind.NONE,
                                    line);
                    PrimitiveKind ok = plan.outputTree().storageKind();
                    yield bindDual(
                            in,
                            new Dual(
                                    HirAdContext.tupleGet(fwdPair, 0, ok, line),
                                    HirAdContext.tupleGet(dFwdPair, 0, ok, line)),
                            out);
                }
                default -> throw new IllegalStateException("Not lowered: " + plan.kind());
            };
        }

        private Dual transformCall(HirExpr.Call c, List<HirExpr> out) {
            int line = c.meta().line();
            PrimitiveKind kind = c.meta().kind();

            // 1. Core tuple(...) / list(...) construction
            if (c.target() instanceof HirCallTarget.CoreCollection cc) {
                List<HirExpr> pArgs = new ArrayList<>(c.args().size());
                List<HirExpr> tArgs = new ArrayList<>(c.args().size());
                for (HirCallArg ca : c.args()) {
                    HirExpr a = ca.value();
                    Dual d = bindDual(a, transform(a, out), out);
                    pArgs.add(d.primal());
                    tArgs.add(
                            activity.isActive(a) ? d.tangent() : zeroForExpr(a, d.primal(), line));
                }
                if ("tuple".equals(cc.collectionKind())) {
                    return bindDual(
                            c,
                            new Dual(
                                    HirAdContext.tupleCreate(pArgs, line),
                                    HirAdContext.tupleCreate(tArgs, line)),
                            out);
                }
                if ("list".equals(cc.collectionKind())) {
                    List<HirCallArg> pca = new ArrayList<>(pArgs.size());
                    List<HirCallArg> tca = new ArrayList<>(tArgs.size());
                    for (int i = 0; i < pArgs.size(); i++) {
                        pca.add(
                                HirCallArg.positional(
                                        HirAdContext.coerceToKind(
                                                pArgs.get(i), PrimitiveKind.NONE, line)));
                        tca.add(
                                HirCallArg.positional(
                                        HirAdContext.coerceToKind(
                                                tArgs.get(i), PrimitiveKind.NONE, line)));
                    }
                    return bindDual(
                            c,
                            new Dual(
                                    HirExpr.Call.coreCollection("list", pca, c.meta()),
                                    HirExpr.Call.coreCollection("list", tca, c.meta())),
                            out);
                }
            }

            // 2. Tuple projection tuple.get(i)
            if (c.target() instanceof HirCallTarget.CoreMethod cm
                    && "tuple".equals(cm.coreKind())
                    && "get".equals(cm.memberName())) {
                Dual recv = bindDual(c.receiver(), transform(c.receiver(), out), out);
                Dual idx = bindDual(c.argExpr(0), transform(c.argExpr(0), out), out);
                HirExpr p = c.withReceiverAndArgExprs(recv.primal(), List.of(idx.primal()));
                HirExpr t = c.withReceiverAndArgExprs(recv.tangent(), List.of(idx.primal()));
                return bindDual(c, new Dual(p, t), out);
            }

            // 3. Elementary std/math.* or java.lang.Math.*
            String mathOp = HirAdScalarRules.resolveMathOpName(c);
            if (mathOp != null) {
                List<HirExpr> pArgs = new ArrayList<>(c.args().size());
                List<HirExpr> tArgs = new ArrayList<>(c.args().size());
                for (HirCallArg ca : c.args()) {
                    HirExpr a = ca.value();
                    Dual d = bindDual(a, transform(a, out), out);
                    pArgs.add(d.primal());
                    tArgs.add(
                            activity.isActive(a)
                                    ? d.tangent()
                                    : HirAdContext.constFloatScalar(0.0, a.meta().kind(), line));
                }
                HirVar yVar = ctx.freshVar(fnId, "$jmY", kind, false, declVars);
                out.add(HirAdContext.def(yVar, c.withArgExprs(pArgs), line));
                HirExpr yRef = HirAdContext.varRead(yVar, line);
                HirExpr dy =
                        HirAdScalarRules.mathJvp(ctx, c, mathOp, pArgs, tArgs, yRef, kind, line);
                return bindDual(c, new Dual(yRef, dy), out);
            }

            // 4. List methods (get / add / set / size)
            if (c.target() instanceof HirCallTarget.JavaMethod jm
                    && List.class.isAssignableFrom(jm.target().method().getDeclaringClass())) {
                String mName = jm.target().method().getName();
                Dual recv = bindDual(c.receiver(), transform(c.receiver(), out), out);
                if ("get".equals(mName)) {
                    Dual idx = bindDual(c.argExpr(0), transform(c.argExpr(0), out), out);
                    HirExpr p = HirAdContext.listGet(recv.primal(), idx.primal(), kind, line);
                    HirExpr t = HirAdContext.listGet(recv.tangent(), idx.primal(), kind, line);
                    return bindDual(c, new Dual(p, t), out);
                }
                if ("add".equals(mName) && c.args().size() == 1) {
                    HirExpr a = c.argExpr(0);
                    Dual elem = bindDual(a, transform(a, out), out);
                    HirExpr elemT =
                            activity.isActive(a)
                                    ? elem.tangent()
                                    : zeroForExpr(a, elem.primal(), line);
                    HirExpr p = HirAdContext.listAdd(recv.primal(), elem.primal(), line);
                    out.add(p);
                    out.add(HirAdContext.listAdd(recv.tangent(), elemT, line));
                    return new Dual(
                            HirAdContext.constBool(true, line), HirAdContext.constBool(true, line));
                }
                if ("set".equals(mName) && c.args().size() == 2) {
                    Dual idx = bindDual(c.argExpr(0), transform(c.argExpr(0), out), out);
                    HirExpr a = c.argExpr(1);
                    Dual elem = bindDual(a, transform(a, out), out);
                    HirExpr elemT =
                            activity.isActive(a)
                                    ? elem.tangent()
                                    : zeroForExpr(a, elem.primal(), line);
                    out.add(HirAdContext.listSet(recv.primal(), idx.primal(), elem.primal(), line));
                    out.add(HirAdContext.listSet(recv.tangent(), idx.primal(), elemT, line));
                    return new Dual(elem.primal(), elemT);
                }
            }

            if (c.target() instanceof HirCallTarget.Dynamic
                    && HirAdContext.unwrapAnnotations(c.receiver()) instanceof HirExpr.NameRead nr
                    && "discard".equals(nr.name())) {
                for (HirCallArg ca : c.args()) {
                    bindDual(ca.value(), transform(ca.value(), out), out);
                }
                HirExpr nul = HirAdContext.constNull(line);
                return new Dual(nul, nul);
            }

            // 5. Direct or imported Babble helper function call
            HirFunction callee = ctx.resolveDirectCallee(c);
            if (callee != null && HirAdContext.argumentsOf(c, callee) != null) {
                HirVar pair = jvpCall(callee, c.argExprs(), out, line);
                HirExpr pRef = HirAdContext.varRead(pair, line);
                return new Dual(
                        HirAdContext.tupleGet(pRef, 0, kind, line),
                        HirAdContext.tupleGet(pRef, 1, kind, line));
            }

            throw HirAdContext.unsupported(c);
        }

        /** The result of {@code callee} together with its tangent. */
        private HirVar jvpCall(
                HirFunction callee, List<HirExpr> args, List<HirExpr> out, int line) {
            Set<Integer> actSet = new HashSet<>();
            Map<Integer, ParamTreeNode> subTrees = new HashMap<>();
            List<HirExpr> callArgs = new ArrayList<>();
            for (int p = 0; p < args.size(); p++) {
                HirExpr a = args.get(p);
                Dual dual = bindDual(a, transform(a, out), out);
                callArgs.add(dual.primal());
                if (activity.isActive(a)) {
                    actSet.add(p);
                    callArgs.add(dual.tangent());
                }
                ParamTreeNode at = trees.treeOfExpr(a);
                if (at != null) {
                    subTrees.put(p, at);
                }
            }
            if (!actSet.isEmpty()) {
                HirAdContext.requireNoWrites(callee, line);
            }
            JvpTarget sub = ensureJvpFunction(ctx, callee, actSet, subTrees, line);
            HirVar pair = ctx.freshVar(fnId, "$jcall", PrimitiveKind.NONE, false, declVars);
            out.add(
                    HirAdContext.def(
                            pair, HirAdContext.callDirectFn(sub.jvpFn(), callArgs, line), line));
            return pair;
        }

        private Dual transformTry(HirExpr.Try tr, List<HirExpr> out) {
            int line = tr.meta().line();
            List<HirExpr> tryBody = List.of(transformStmtListBranch(tr, tr.tryBody(), line));
            List<HirExpr.HirCatch> catches = new ArrayList<>(tr.catches().size());
            for (HirExpr.HirCatch c : tr.catches()) {
                catches.add(
                        new HirExpr.HirCatch(
                                c.var(),
                                c.target(),
                                List.of(transformStmtListBranch(tr, c.body(), c.line())),
                                List.of(),
                                false,
                                new String[0],
                                -1,
                                c.line()));
            }
            List<HirExpr> finBody = new ArrayList<>();
            if (tr.hasFinally() && !tr.finallyBody().isEmpty()) {
                Dual fd = transformStmtList(tr.finallyBody(), finBody, line);
                if (!(fd.primal() instanceof HirExpr.VarRead
                        || fd.primal() instanceof HirExpr.Const)) {
                    finBody.add(fd.primal());
                }
            }
            return bindBranches(
                    tr,
                    new HirExpr.Try(
                            tryBody,
                            List.of(),
                            false,
                            new String[0],
                            -1,
                            catches,
                            finBody,
                            List.of(),
                            false,
                            new String[0],
                            tr.finallyNothrow(),
                            tr.hasFinally(),
                            HirAdContext.meta(line, branchKind(tr))),
                    out);
        }

        private HirExpr transformStmtListBranch(HirExpr owner, List<HirExpr> body, int line) {
            List<HirExpr> stmts = new ArrayList<>();
            Dual d = transformStmtList(body, stmts, line);
            HirExpr tail = body.isEmpty() ? HirAdContext.constNull(line) : body.getLast();
            PrimitiveKind kind = owner.meta().kind();
            if (activity.isActive(owner)) {
                d = bindDual(tail, d, stmts);
                HirExpr tangent =
                        !body.isEmpty() && activity.isActive(tail)
                                ? d.tangent()
                                : HirAdTreeInferer.buildZero(
                                        ctx,
                                        fnId,
                                        declVars,
                                        trees.treeOfExpr(owner),
                                        d.primal(),
                                        kind == PrimitiveKind.NONE ? tail.meta().kind() : kind,
                                        line);
                stmts.add(HirAdContext.tupleCreate(List.of(d.primal(), tangent), line));
            } else {
                stmts.add(HirAdContext.coerceToKind(d.primal(), kind, line));
            }
            return HirAdContext.block(stmts, List.of(), branchKind(owner), line);
        }

        /** The kind of a branching expression that also has to return a tangent if it is active. */
        private PrimitiveKind branchKind(HirExpr owner) {
            return activity.isActive(owner) ? PrimitiveKind.NONE : owner.meta().kind();
        }

        /** A branch of {@code owner}, as a pair with its tangent if {@code owner} is active. */
        private HirExpr transformBranch(
                HirExpr owner, HirExpr body, List<HirExpr> stmts, int line) {
            Dual d = transform(body, stmts);
            PrimitiveKind kind = owner.meta().kind();
            if (activity.isActive(owner)) {
                d = bindDual(body, d, stmts);
                HirExpr tangent =
                        activity.isActive(body)
                                ? d.tangent()
                                : HirAdTreeInferer.buildZero(
                                        ctx,
                                        fnId,
                                        declVars,
                                        trees.treeOfExpr(owner),
                                        d.primal(),
                                        kind == PrimitiveKind.NONE ? body.meta().kind() : kind,
                                        line);
                stmts.add(HirAdContext.tupleCreate(List.of(d.primal(), tangent), line));
            } else {
                stmts.add(HirAdContext.coerceToKind(d.primal(), kind, line));
            }
            return HirAdContext.block(stmts, List.of(), branchKind(owner), line);
        }

        private Dual bindBranches(HirExpr owner, HirExpr transformed, List<HirExpr> out) {
            int line = owner.meta().line();
            PrimitiveKind kind = owner.meta().kind();
            HirVar v = ctx.freshVar(fnId, "$jbr", branchKind(owner), false, declVars);
            out.add(HirAdContext.def(v, transformed, line));
            HirExpr ref = HirAdContext.varRead(v, line);
            if (activity.isActive(owner)) {
                return new Dual(
                        HirAdContext.tupleGet(ref, 0, kind, line),
                        HirAdContext.tupleGet(ref, 1, kind, line));
            }
            return new Dual(
                    ref,
                    HirAdScalarRules.isFloatKind(kind)
                            ? HirAdContext.constFloatScalar(0.0, kind, line)
                            : ref);
        }
    }
}
