package org.babblelang.opt.hir.ad;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.AutogradPlan;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.LoweringTargets.ForKind;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirArrayElementType;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirPattern;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirRewriter;
import org.babblelang.runtime.jvm.BabbleException;

/**
 * Normalizes a {@link HirFunction} prior to forward- or reverse-mode AD ({@code BIP107-I4}):
 *
 * <ul>
 *   <li>Alpha-clones all local {@link HirVar}s with fresh IDs and lifts any closure {@code
 *       capturedVars} to explicit trailing parameters so synthesized AD functions are 100%
 *       capture-free static targets across JVM and WasmGC.
 *   <li>Desugars compound {@link HirExpr.VarAssign} operators ({@code +=}, {@code -=}, {@code *=},
 *       {@code /=}) into plain {@code v = v op rhs} assignments.
 *   <li>Desugars {@link HirExpr.For} loops (counted ranges, {@code range} intrinsics, {@code list},
 *       and {@code array}) into explicit {@link HirExpr.While} loops so JVP and VJP share a single
 *       unified loop rule.
 * </ul>
 */
final class HirAdLoopDesugarer extends HirAdCloner {

    record PreparedFunction(HirFunction fn, List<HirVar> liftedCaptures) {}

    /** All variables of the function, including those of its blocks. */
    private final List<HirVar> declared;

    private HirAdLoopDesugarer(HirAdContext ctx, int ownerId) {
        super(ctx, null, ownerId, Map.of());
        this.declared = new ArrayList<>();
    }

    static PreparedFunction prepare(HirAdContext ctx, HirFunction src) {
        return prepare(ctx, src, false);
    }

    private static PreparedFunction prepare(HirAdContext ctx, HirFunction src, boolean register) {
        int id = ctx.nextOwnerId++;
        HirAdLoopDesugarer body = new HirAdLoopDesugarer(ctx, id);
        List<HirParam> params = new ArrayList<>(src.params().size() + src.capturedVars().size());
        for (HirParam p : src.params()) {
            HirVar nv =
                    new HirVar(
                            ctx.nextVarId++,
                            p.name(),
                            p.var().kind(),
                            id,
                            p.kind(),
                            p.var().cell(),
                            true,
                            false,
                            true,
                            p.var().mutable(),
                            p.var().capturedByValue());
            body.vars.put(p.var().id(), nv);
            params.add(
                    new HirParam(
                            p.name(),
                            nv,
                            p.kind(),
                            p.wideningRank(),
                            p.checkedType(),
                            p.memberIndex(),
                            null,
                            p.samTarget(),
                            p.ownership(),
                            p.mutable(),
                            p.line(),
                            p.nominalDescriptor()));
        }
        List<HirVar> lifted = allCaptures(ctx, src);
        for (HirVar cap : lifted) {
            HirParam base =
                    ctx.freshParam(
                            id, "$cap_" + cap.name(), cap.primitiveKind(), false, src.line());
            HirVar nv =
                    new HirVar(
                            base.var().id(),
                            base.var().name(),
                            base.var().kind(),
                            id,
                            cap.primitiveKind(),
                            cap.cell(),
                            true,
                            false,
                            true,
                            false,
                            cap.capturedByValue());
            body.vars.put(cap.id(), nv);
            ctx.aliasVar(cap, nv);
            params.add(
                    new HirParam(
                            base.name(),
                            nv,
                            base.kind(),
                            base.wideningRank(),
                            base.checkedType(),
                            base.memberIndex(),
                            null,
                            base.samTarget(),
                            base.ownership(),
                            false,
                            src.line(),
                            base.nominalDescriptor()));
        }
        src.declaredVars().forEach(body::var);
        if (register) {
            // Recursive calls find the function while its body is being prepared
            ctx.liftedFunctions.put(
                    src.id(),
                    new PreparedFunction(
                            registerPrimal(ctx, id, src, params, body.declared, List.of()),
                            lifted));
        }
        List<HirExpr> newBody = new ArrayList<>(src.body().size());
        for (HirExpr st : src.body()) {
            newBody.add(body.expr(st));
        }
        // Unwrap trailing explicit Return so expression-bodied and return-bodied fns unify
        if (!newBody.isEmpty() && newBody.get(newBody.size() - 1) instanceof HirExpr.Return ret) {
            newBody.set(newBody.size() - 1, ret.value());
        }
        if (register) {
            PreparedFunction done =
                    new PreparedFunction(
                            registerPrimal(ctx, id, src, params, body.declared, newBody), lifted);
            ctx.liftedFunctions.put(src.id(), done);
            return done;
        }
        HirFunction prepared =
                new HirFunction(
                        id,
                        src.name(),
                        "fn$" + id + "$prep",
                        -1,
                        null,
                        false,
                        new String[0],
                        body.declared,
                        List.of(),
                        params,
                        params.size(),
                        params.size(),
                        -1,
                        -1,
                        src.returnKind(),
                        src.bodyWideningRank(),
                        src.effects(),
                        newBody,
                        src.line(),
                        src.sourceModule(),
                        src.returnNominalDescriptor(),
                        false);
        return new PreparedFunction(prepared, lifted);
    }

    /** A capture-free version of {@code fn} that takes its captured variables as arguments. */
    static PreparedFunction lift(HirAdContext ctx, HirFunction fn) {
        PreparedFunction known = ctx.liftedFunctions.get(fn.id());
        return known != null ? known : prepare(ctx, fn, true);
    }

    private static HirFunction registerPrimal(
            HirAdContext ctx,
            int id,
            HirFunction src,
            List<HirParam> params,
            List<HirVar> declared,
            List<HirExpr> body) {
        return ctx.registerFunctionWithId(
                id,
                HirAdContext.isCheckpoint(src)
                        ? src.name()
                        : "$ad_primal$" + (src.name() != null ? src.name() : "fn" + src.id()),
                params,
                declared,
                List.of(),
                src.returnKind(),
                src.returnNominalDescriptor(),
                body,
                src.line());
    }

    /** The captures of {@code fn} and those of the functions that it captures. */
    private static List<HirVar> allCaptures(HirAdContext ctx, HirFunction fn) {
        Map<Integer, HirVar> all = new LinkedHashMap<>();
        addCaptures(ctx, fn, all);
        return List.copyOf(all.values());
    }

    private static void addCaptures(HirAdContext ctx, HirFunction fn, Map<Integer, HirVar> all) {
        for (HirVar cap : fn.capturedVars()) {
            HirFunction inner = ctx.functionOf(cap);
            if (all.putIfAbsent(cap.id(), cap) == null && inner != null) {
                addCaptures(ctx, inner, all);
            }
        }
    }

    @Override
    HirVar freshVar(HirVar v) {
        HirVar fresh =
                new HirVar(
                        ctx.nextVarId++,
                        v.name(),
                        v.kind(),
                        ownerId,
                        v.primitiveKind(),
                        v.cell(),
                        true,
                        v.mayBeUndefined(),
                        v.definitelyDefined(),
                        v.mutable(),
                        v.capturedByValue());
        ctx.aliasVar(v, fresh);
        declared.add(fresh);
        return fresh;
    }

    @Override
    HirExpr expr(HirExpr e) {
        return switch (e) {
            case HirExpr.Call c -> call(c);
            case HirExpr.Match m -> desugarMatch(m);
            case HirExpr.Intrinsic in when in.op() instanceof HirIntrinsic.AutogradOp ao ->
                    autogradOp(in, ao.plan());
            case HirExpr.Intrinsic in
                    when in.op() instanceof HirIntrinsic.TensorOp to
                            && to.plan().kind() == TensorCallPlan.OpKind.FACTORY_OF
                            && to.plan().nestedOf() ->
                    super.expr(stack(in, to));
            case HirExpr.Def d when isAlias(d) -> {
                // Both names have one derivative, which a write through either of them changes
                HirVar source = var(((HirExpr.VarRead) d.value()).var());
                vars.put(d.var().id(), source);
                yield HirAdContext.varRead(source, d.meta().line());
            }
            case HirExpr.VarAssign va when va.operator() != null -> {
                HirVar target = var(va.var());
                HirExpr.BinaryOp op = HirExpr.BinaryOp.ofSymbol(va.operator());
                HirExpr old = HirAdContext.varRead(target, va.meta().line());
                HirExpr value =
                        new HirExpr.Binary(
                                op,
                                old,
                                expr(va.value()),
                                null,
                                null,
                                HirAdContext.meta(va.meta().line(), target.primitiveKind()));
                yield new HirExpr.VarAssign(target, null, value, va.targetText(), null, va.meta());
            }
            case HirExpr.While w -> {
                HirExpr cond = expr(w.cond());
                HirExpr body = expr(w.body());
                yield structuredWhile(
                        cond,
                        body instanceof HirExpr.Block b ? b.statements() : List.of(body),
                        null,
                        w.meta().line());
            }
            case HirExpr.For f -> desugarFor(f);
            case null, default -> super.expr(e);
        };
    }

    /** {@code tensor.of} of tensors, as the stack that it is. */
    private static HirExpr stack(HirExpr.Intrinsic in, HirIntrinsic.TensorOp of) {
        List<HirExpr> args = new ArrayList<>();
        args.add(HirAdContext.constInt(0, in.meta().line()));
        args.addAll(of.callArgs(in.args()));
        TensorCallPlan plan =
                new TensorCallPlan(
                        TensorCallPlan.OpKind.FACTORY_STACK,
                        null,
                        of.plan().dtypeName(),
                        null,
                        of.plan().targetShape(),
                        new int[] {0},
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false);
        return HirExpr.Intrinsic.tensorOp(plan, null, List.of(), args, false, in.meta());
    }

    /** Whether {@code d} only gives another name to an object. */
    private static boolean isAlias(HirExpr.Def d) {
        return d.var() != null
                && !d.var().mutable()
                && d.var().primitiveKind() == PrimitiveKind.NONE
                && d.value() instanceof HirExpr.VarRead source
                && source.meta().checkedType() == null
                && (!source.var().mutable() || d.var().name().startsWith("$atRecv"));
    }

    /**
     * Operations on trees become the code that they stand for and a checkpoint becomes a call of a
     * function that is not inlined: its gradient computes the function again.
     */
    private HirExpr autogradOp(HirExpr.Intrinsic in, AutogradPlan plan) {
        int line = in.meta().line();
        List<HirExpr> args = in.args();
        return switch (plan.kind()) {
            case STOP_GRADIENT -> super.expr(in);
            case CUSTOM_VJP -> {
                PreparedFunction forward = withoutCaptures(ctx.requireCallback(args.get(1), 1));
                HirFunction backward = ctx.requireCallback(args.get(2), 2);
                ExprMeta meta = ExprMeta.of(line, PrimitiveKind.NONE);
                List<HirExpr> prepared = new ArrayList<>();
                prepared.add(expr(args.get(0)));
                prepared.add(new HirExpr.FunctionRef(forward.fn().id(), meta));
                prepared.add(expr(new HirExpr.FunctionRef(backward.id(), meta)));
                // The arguments of the forward function after the first one
                addCaptures(forward, prepared, line);
                yield in.withArgs(prepared);
            }
            case CHECKPOINT -> {
                HirFunction fn = ctx.ensureCheckpointPrimalFn(ctx.requireCallback(args.get(0), 1));
                yield callLifted(
                        withoutCaptures(fn),
                        new ArrayList<>(List.of(expr(args.get(1)))),
                        in.meta());
            }
            default ->
                    expr(
                            HirTreeIntrinsicLowerer.lowerTreeOp(
                                    ctx,
                                    ownerId,
                                    new ArrayList<>(),
                                    plan,
                                    args,
                                    in.meta().kind(),
                                    line));
        };
    }

    private PreparedFunction withoutCaptures(HirFunction fn) {
        return fn.capturedVars().isEmpty() ? new PreparedFunction(fn, List.of()) : lift(ctx, fn);
    }

    private HirExpr callLifted(PreparedFunction lifted, List<HirExpr> args, ExprMeta meta) {
        addCaptures(lifted, args, meta.line());
        return HirAdContext.callDirectFnWithMeta(lifted.fn(), args, meta);
    }

    private void addCaptures(PreparedFunction lifted, List<HirExpr> args, int line) {
        for (HirVar cap : lifted.liftedCaptures()) {
            args.add(HirAdContext.varRead(var(cap), line));
        }
    }

    /**
     * Captured values become arguments, so that they get derivatives like the others, and a call
     * has one argument for each parameter.
     */
    private HirExpr call(HirExpr.Call c) {
        HirFunction callee = ctx.resolveDirectCallee(c);
        int[] argOf = callee != null ? HirAdContext.argumentsOf(c, callee) : null;
        if (argOf == null) {
            return super.expr(c);
        }
        int[] supplied = Arrays.stream(argOf).filter(a -> a >= 0).toArray();
        boolean reordered = !Arrays.equals(supplied, Arrays.stream(supplied).sorted().toArray());
        if (callee.capturedVars().isEmpty() && !reordered && supplied.length == argOf.length) {
            return super.expr(c);
        }
        int line = c.meta().line();
        List<HirExpr> before = new ArrayList<>();
        List<HirExpr> values = HirRewriter.rewriteList(c.argExprs(), this::expr);
        if (reordered) {
            // The arguments keep the order in which the call has them
            values =
                    values.stream()
                            .map(a -> {
                                HirVar v =
                                        ctx.freshVar(
                                                ownerId, "$arg", a.meta().kind(), false, declared);
                                before.add(HirAdContext.def(v, a, line));
                                return HirAdContext.varRead(v, line);
                            })
                            .toList();
        }
        List<HirExpr> args = new ArrayList<>();
        for (int a : supplied) {
            args.add(values.get(a));
        }
        HirFunction called = ctx.withDefaults(callee, p -> argOf[p] >= 0);
        before.add(callLifted(withoutCaptures(called), args, c.meta()));
        return HirAdContext.block(before, List.of(), c.meta().kind(), line);
    }

    /**
     * The match only finds the number of its arm. The arms become branches that read what the
     * pattern binds from the scrutinee, so that derivatives flow through those reads.
     */
    private HirExpr desugarMatch(HirExpr.Match m) {
        List<HirExpr> bodies = new ArrayList<>(m.arms().stream().map(a -> a.body()).toList());
        if (m.elseArm() != null) {
            bodies.add(m.elseArm().body());
        }
        if (bodies.stream().allMatch(HirExpr.Const.class::isInstance)) {
            return super.expr(m);
        }
        int line = m.meta().line();
        PrimitiveKind scrutineeKind = m.scrutinee().meta().kind();
        HirVar scrutinee = ctx.freshVar(ownerId, "$scr", scrutineeKind, false, declared);
        HirExpr read = HirAdContext.varRead(scrutinee, line);
        List<HirExpr.MatchArm> arms = new ArrayList<>();
        for (int i = 0; i < m.arms().size(); i++) {
            HirExpr.MatchArm arm = m.arms().get(i);
            arms.add(
                    new HirExpr.MatchArm(
                            arm.pattern(),
                            arm.boundVars(),
                            arm.guard(),
                            HirAdContext.constInt(i, line),
                            -1,
                            arm.line()));
        }
        HirExpr.MatchElse other = m.elseArm();
        if (other != null) {
            other =
                    new HirExpr.MatchElse(
                            null, HirAdContext.constInt(arms.size(), line), -1, other.line());
        }
        HirVar number = ctx.freshVar(ownerId, "$arm", PrimitiveKind.INT, false, declared);
        HirExpr find =
                super.expr(
                        new HirExpr.Match(
                                m.scrutinee(),
                                m.scrutineeVar(),
                                arms,
                                other,
                                m.exhaustive(),
                                HirAdContext.meta(line, PrimitiveKind.INT)));
        List<HirExpr> out = new ArrayList<>();
        out.add(HirAdContext.def(scrutinee, ((HirExpr.Match) find).scrutinee(), line));
        out.add(HirAdContext.def(number, withScrutinee((HirExpr.Match) find, read), line));
        HirExpr chain = null;
        for (int i = bodies.size() - 1; i >= 0; i--) {
            List<HirExpr> branch = new ArrayList<>();
            if (i < m.arms().size()) {
                HirExpr.MatchArm arm = m.arms().get(i);
                // The body has its own copies of the variables that the guard reads
                arm.boundVars().forEach(v -> vars.remove(v.id()));
                bind(arm.pattern(), read, branch);
            } else if (m.elseArm().var() != null) {
                branch.add(HirAdContext.def(var(m.elseArm().var()), read, line));
            }
            branch.add(expr(bodies.get(i)));
            HirExpr body = HirAdContext.block(branch, List.of(), m.meta().kind(), line);
            chain =
                    chain == null
                            ? body
                            : new HirExpr.If(
                                    jumpIs(HirExpr.BinaryOp.EQ, number, i, line),
                                    body,
                                    chain,
                                    m.meta());
        }
        out.add(chain);
        return HirAdContext.block(out, List.of(), m.meta().kind(), line);
    }

    private static HirExpr withScrutinee(HirExpr.Match m, HirExpr scrutinee) {
        return new HirExpr.Match(
                scrutinee, m.scrutineeVar(), m.arms(), m.elseArm(), m.exhaustive(), m.meta());
    }

    /** Defines the variables that {@code pattern} binds, for a value that matches it. */
    private void bind(HirPattern pattern, HirExpr value, List<HirExpr> out) {
        int line = value.meta().line();
        switch (pattern) {
            case HirPattern.Bind b -> {
                if (b.inner() != null) {
                    bind(b.inner(), value, out);
                }
                out.add(HirAdContext.def(var(b.var()), value, line));
            }
            case HirPattern.SequenceDestructure sd -> {
                for (int i = 0; i < sd.elemPatterns().size(); i++) {
                    bind(sd.elemPatterns().get(i), elementOf(sd, value, i), out);
                }
                if (sd.restVar() != null) {
                    bindSequenceRest(sd, value, out);
                }
            }
            case HirPattern.RecordDestructure rd -> {
                if (rd.isJavaRecord()) {
                    throw new BabbleException(
                            "Cannot differentiate a match on a Java record at line " + rd.line());
                }
                for (int i = 0; i < rd.fieldPatterns().size(); i++) {
                    PrimitiveKind kind = rd.fieldKinds().get(i);
                    HirExpr field =
                            HirExpr.FieldGet.thisField(
                                    value,
                                    null,
                                    rd.babbleClassId(),
                                    rd.babbleClassId() < 0 ? rd.babbleJvmName() : null,
                                    rd.babbleMemberIndices()[i],
                                    rd.fieldNames().get(i),
                                    kind,
                                    true,
                                    true,
                                    HirAdContext.meta(line, kind),
                                    rd.fieldNominalDescriptors().get(i));
                    bind(rd.fieldPatterns().get(i), field, out);
                }
            }
            default -> {}
        }
    }

    private void bindSequenceRest(
            HirPattern.SequenceDestructure sd, HirExpr value, List<HirExpr> out) {
        int line = value.meta().line();
        int fixed = sd.elemPatterns().size();
        HirVar rest = var(sd.restVar());
        if (sd.isTuple()) {
            List<HirExpr> restElems = new ArrayList<>();
            for (int i = fixed; i < sd.elemKinds().size(); i++) {
                restElems.add(elementOf(sd, value, i));
            }
            out.add(HirAdContext.def(rest, HirAdContext.tupleCreate(restElems, line), line));
            return;
        }
        HirVar idx = ctx.freshVar(ownerId, "$rstI", PrimitiveKind.INT, true, declared);
        HirVar len = ctx.freshVar(ownerId, "$rstN", PrimitiveKind.INT, false, declared);
        HirExpr step =
                HirAdContext.assign(
                        idx,
                        HirAdContext.intBin(
                                HirExpr.BinaryOp.ADD,
                                HirAdContext.varRead(idx, line),
                                HirAdContext.constInt(1, line),
                                line),
                        line);
        if (!sd.isArray()) {
            out.add(HirAdContext.def(rest, HirAdContext.listNewEmpty(line), line));
            out.add(HirAdContext.def(idx, HirAdContext.constInt(fixed, line), line));
            out.add(HirAdContext.def(len, HirAdContext.listSize(value, line), line));
            HirExpr elem =
                    HirAdContext.listGet(
                            value, HirAdContext.varRead(idx, line), sd.elemKind(), line);
            out.add(
                    structuredWhile(
                            HirAdContext.intBin(
                                    HirExpr.BinaryOp.LT,
                                    HirAdContext.varRead(idx, line),
                                    HirAdContext.varRead(len, line),
                                    line),
                            List.of(
                                    HirAdContext.listAdd(
                                            HirAdContext.varRead(rest, line), elem, line)),
                            step,
                            line));
            return;
        }
        PrimitiveKind ek = sd.elemKind();
        Class<?> arrCls =
                sd.arrayClass() != null ? sd.arrayClass() : HirAdContext.primArrayJavaClass(ek);
        Class<?> compCls = HirAdContext.primJavaClass(ek);
        HirExpr srcLen =
                HirExpr.Intrinsic.arrayOp(
                        LoweringTargets.ArrayOpKind.SIZE,
                        value,
                        "arr",
                        ek,
                        arrCls,
                        compCls,
                        List.of(),
                        HirAdContext.meta(line, PrimitiveKind.INT));
        out.add(
                HirAdContext.def(
                        len,
                        HirAdContext.intBin(
                                HirExpr.BinaryOp.SUB,
                                srcLen,
                                HirAdContext.constInt(fixed, line),
                                line),
                        line));
        Class<?> elemCompCls = ek.isPrimitive() ? null : Object.class;
        out.add(
                HirAdContext.def(
                        rest,
                        HirExpr.Intrinsic.arrayCreate(
                                LoweringTargets.ArrayCreationKind.SIZE,
                                ek,
                                HirArrayElementType.from(ek, null, false, 0, elemCompCls),
                                ek.isPrimitive() ? null : "java/lang/Object",
                                false,
                                elemCompCls,
                                List.of(HirAdContext.varRead(len, line)),
                                HirAdContext.meta(line, PrimitiveKind.NONE)),
                        line));
        out.add(HirAdContext.def(idx, HirAdContext.constInt(0, line), line));
        HirExpr getSrc =
                HirExpr.Intrinsic.arrayOp(
                        LoweringTargets.ArrayOpKind.GET,
                        value,
                        "arr",
                        ek,
                        arrCls,
                        compCls,
                        List.of(
                                HirAdContext.intBin(
                                        HirExpr.BinaryOp.ADD,
                                        HirAdContext.constInt(fixed, line),
                                        HirAdContext.varRead(idx, line),
                                        line)),
                        HirAdContext.meta(line, ek));
        HirExpr setDst =
                HirExpr.Intrinsic.arrayOp(
                        LoweringTargets.ArrayOpKind.SET,
                        HirAdContext.varRead(rest, line),
                        "arr",
                        ek,
                        arrCls,
                        compCls,
                        List.of(HirAdContext.varRead(idx, line), getSrc),
                        HirAdContext.meta(line, ek));
        out.add(
                structuredWhile(
                        HirAdContext.intBin(
                                HirExpr.BinaryOp.LT,
                                HirAdContext.varRead(idx, line),
                                HirAdContext.varRead(len, line),
                                line),
                        List.of(setDst),
                        step,
                        line));
    }

    private static HirExpr elementOf(HirPattern.SequenceDestructure sd, HirExpr value, int i) {
        int line = value.meta().line();
        PrimitiveKind kind = sd.elemKindAt(i);
        if (sd.isTuple()) {
            return HirAdContext.tupleGet(value, i, kind, line);
        }
        HirExpr index = HirAdContext.constInt(i, line);
        return sd.isArray()
                ? HirExpr.Intrinsic.arrayOp(
                        LoweringTargets.ArrayOpKind.GET,
                        value,
                        "arr",
                        kind,
                        sd.arrayClass() != null
                                ? sd.arrayClass()
                                : HirAdContext.primArrayJavaClass(kind),
                        HirAdContext.primJavaClass(kind),
                        List.of(index),
                        HirAdContext.meta(line, kind))
                : HirAdContext.listGet(value, index, kind, line);
    }

    private HirExpr desugarFor(HirExpr.For f) {
        int line = f.meta().line();
        HirVar loopVar = var(f.loopVar());
        List<HirExpr> normBody = HirRewriter.rewriteList(f.body(), this::expr);

        // 1. Counted range loop (or inline Range intrinsic)
        if (f.countedRange() != null) {
            HirExpr.CountedRangeLoop cr = f.countedRange();
            HirExpr start = expr(cr.start());
            HirExpr end = expr(cr.end());
            HirExpr step =
                    cr.step() != null
                            ? expr(cr.step())
                            : HirAdContext.constInt(cr.descending() ? -1 : 1, line);
            return buildCountedWhile(
                    loopVar, start, end, step, cr.inclusive(), cr.descending(), normBody, line);
        }
        HirExpr iter = expr(f.iterable());
        if (iter instanceof HirExpr.Intrinsic in && in.op() instanceof HirIntrinsic.Range rng) {
            return buildCountedWhile(
                    loopVar,
                    in.args().get(0),
                    in.args().get(1),
                    HirAdContext.constInt(1, line),
                    rng.inclusive(),
                    false,
                    normBody,
                    line);
        }

        // 2. Indexed array or list loop
        List<HirExpr> stmts = new ArrayList<>();
        HirVar seqVar = ctx.freshVar(ownerId, "$forSeq", PrimitiveKind.NONE, false, declared);
        HirVar lenVar = ctx.freshVar(ownerId, "$forLen", PrimitiveKind.INT, false, declared);
        HirVar idxVar = ctx.freshVar(ownerId, "$forIdx", PrimitiveKind.INT, true, declared);
        stmts.add(HirAdContext.def(seqVar, iter, line));

        LoweringTargets.ForLoopTarget tgt = f.target();
        HirExpr lenExpr;
        HirExpr elemExpr;
        if (tgt != null && tgt.kind() == ForKind.ARRAY) {
            PrimitiveKind ek = tgt.elemKind() != null ? tgt.elemKind() : loopVar.primitiveKind();
            Class<?> arrCls =
                    tgt.arrayClass() != null
                            ? tgt.arrayClass()
                            : HirAdContext.primArrayJavaClass(ek);
            Class<?> compCls = HirAdContext.primJavaClass(ek);
            lenExpr =
                    HirExpr.Intrinsic.arrayOp(
                            LoweringTargets.ArrayOpKind.SIZE,
                            HirAdContext.varRead(seqVar, line),
                            "arr",
                            ek,
                            arrCls,
                            compCls,
                            List.of(),
                            HirAdContext.meta(line, PrimitiveKind.INT));
            elemExpr =
                    HirExpr.Intrinsic.arrayOp(
                            LoweringTargets.ArrayOpKind.GET,
                            HirAdContext.varRead(seqVar, line),
                            "arr",
                            ek,
                            arrCls,
                            compCls,
                            List.of(HirAdContext.varRead(idxVar, line)),
                            HirAdContext.meta(line, ek));
        } else {
            lenExpr = HirAdContext.listSize(HirAdContext.varRead(seqVar, line), line);
            elemExpr =
                    HirAdContext.listGet(
                            HirAdContext.varRead(seqVar, line),
                            HirAdContext.varRead(idxVar, line),
                            loopVar.primitiveKind(),
                            line);
        }
        stmts.add(HirAdContext.def(lenVar, lenExpr, line));
        stmts.add(HirAdContext.def(idxVar, HirAdContext.constInt(0, line), line));
        HirExpr incStmt =
                HirAdContext.assign(
                        idxVar,
                        HirAdContext.intBin(
                                HirExpr.BinaryOp.ADD,
                                HirAdContext.varRead(idxVar, line),
                                HirAdContext.constInt(1, line),
                                line),
                        line);
        List<HirExpr> whileBody = new ArrayList<>(normBody.size() + 2);
        whileBody.add(HirAdContext.def(loopVar, elemExpr, line));
        whileBody.addAll(normBody);
        stmts.add(
                structuredWhile(
                        HirAdContext.intBin(
                                HirExpr.BinaryOp.LT,
                                HirAdContext.varRead(idxVar, line),
                                HirAdContext.varRead(lenVar, line),
                                line),
                        whileBody,
                        incStmt,
                        line));
        return HirAdContext.block(stmts, List.of(), PrimitiveKind.NONE, line);
    }

    private HirExpr buildCountedWhile(
            HirVar loopVar,
            HirExpr start,
            HirExpr end,
            HirExpr step,
            boolean inclusive,
            boolean descending,
            List<HirExpr> normBody,
            int line) {
        List<HirExpr> stmts = new ArrayList<>();
        HirVar cur = ctx.freshVar(ownerId, "$rngCur", PrimitiveKind.INT, true, declared);
        HirVar lim = ctx.freshVar(ownerId, "$rngEnd", PrimitiveKind.INT, false, declared);
        HirVar stp = ctx.freshVar(ownerId, "$rngStp", PrimitiveKind.INT, false, declared);
        stmts.add(
                HirAdContext.def(
                        cur, HirAdContext.coerceToKind(start, PrimitiveKind.INT, line), line));
        stmts.add(
                HirAdContext.def(
                        lim, HirAdContext.coerceToKind(end, PrimitiveKind.INT, line), line));
        stmts.add(
                HirAdContext.def(
                        stp, HirAdContext.coerceToKind(step, PrimitiveKind.INT, line), line));
        HirExpr incStmt =
                HirAdContext.assign(
                        cur,
                        HirAdContext.intBin(
                                HirExpr.BinaryOp.ADD,
                                HirAdContext.varRead(cur, line),
                                HirAdContext.varRead(stp, line),
                                line),
                        line);
        List<HirExpr> whileBody = new ArrayList<>(normBody.size() + 2);
        whileBody.add(
                HirAdContext.def(
                        loopVar,
                        HirAdContext.coerceToKind(
                                HirAdContext.varRead(cur, line), loopVar.primitiveKind(), line),
                        line));
        whileBody.addAll(normBody);
        HirExpr.BinaryOp cmp =
                descending
                        ? (inclusive ? HirExpr.BinaryOp.GTE : HirExpr.BinaryOp.GT)
                        : (inclusive ? HirExpr.BinaryOp.LTE : HirExpr.BinaryOp.LT);
        stmts.add(
                structuredWhile(
                        HirAdContext.intBin(
                                cmp,
                                HirAdContext.varRead(cur, line),
                                HirAdContext.varRead(lim, line),
                                line),
                        whileBody,
                        incStmt,
                        line));
        return HirAdContext.block(stmts, List.of(), PrimitiveKind.NONE, line);
    }

    /**
     * A while loop without jumps: {@code break} and {@code continue} set a flag that guards the
     * statements after them, so that each iteration ends where the reverse pass starts.
     */
    private HirExpr structuredWhile(HirExpr cond, List<HirExpr> body, HirExpr step, int line) {
        if (body.stream().noneMatch(HirAdLoopDesugarer::hasJump)) {
            List<HirExpr> all = new ArrayList<>(body);
            if (step != null) {
                all.add(step);
            }
            return new HirExpr.While(
                    cond,
                    HirAdContext.block(all, List.of(), PrimitiveKind.NONE, line),
                    HirAdContext.meta(line, PrimitiveKind.NONE));
        }
        // 0 while the iteration runs, 1 after continue and 2 after break
        HirVar jump = ctx.freshVar(ownerId, "$jump", PrimitiveKind.INT, true, declared);
        List<HirExpr> all = new ArrayList<>();
        all.add(HirAdContext.assign(jump, HirAdContext.constInt(0, line), line));
        all.addAll(guardAfterJumps(body, jump, line));
        if (step != null) {
            all.add(step);
        }
        HirExpr loop =
                new HirExpr.While(
                        new HirExpr.If(
                                jumpIs(HirExpr.BinaryOp.LT, jump, 2, line),
                                cond,
                                HirAdContext.constBool(false, line),
                                HirAdContext.meta(line, PrimitiveKind.BOOL)),
                        HirAdContext.block(all, List.of(), PrimitiveKind.NONE, line),
                        HirAdContext.meta(line, PrimitiveKind.NONE));
        return HirAdContext.block(
                List.of(HirAdContext.def(jump, HirAdContext.constInt(0, line), line), loop),
                List.of(),
                PrimitiveKind.NONE,
                line);
    }

    private static HirExpr jumpIs(HirExpr.BinaryOp op, HirVar jump, int value, int line) {
        return new HirExpr.Binary(
                op,
                HirAdContext.varRead(jump, line),
                HirAdContext.constInt(value, line),
                null,
                null,
                HirAdContext.meta(line, PrimitiveKind.BOOL));
    }

    private static boolean hasJump(HirExpr e) {
        if (e instanceof HirExpr.Continue || e instanceof HirExpr.Break) {
            return true;
        }
        if (e instanceof HirExpr.While || e instanceof HirExpr.For) {
            return false;
        }
        boolean[] found = {false};
        e.forEachChild(c -> found[0] |= hasJump(c));
        return found[0];
    }

    private static List<HirExpr> guardAfterJumps(List<HirExpr> stmts, HirVar jump, int line) {
        List<HirExpr> out = new ArrayList<>();
        for (int i = 0; i < stmts.size(); i++) {
            HirExpr s = stmts.get(i);
            if (!hasJump(s)) {
                out.add(s);
                continue;
            }
            out.add(replaceJumps(s, s.meta().kind(), jump, line));
            if (i + 1 < stmts.size()) {
                PrimitiveKind kind = stmts.get(stmts.size() - 1).meta().kind();
                out.add(
                        new HirExpr.If(
                                jumpIs(HirExpr.BinaryOp.EQ, jump, 0, line),
                                HirAdContext.block(
                                        guardAfterJumps(
                                                stmts.subList(i + 1, stmts.size()), jump, line),
                                        List.of(),
                                        kind,
                                        line),
                                HirAdVjpControlFlow.defaultInitValue(kind, line),
                                HirAdContext.meta(line, kind)));
            }
            break;
        }
        return out;
    }

    /** Replaces the jumps in {@code e}, whose value has the kind {@code kind}. */
    private static HirExpr replaceJumps(HirExpr e, PrimitiveKind kind, HirVar jump, int line) {
        if (!hasJump(e)) {
            return e;
        }
        return switch (e) {
            case HirExpr.Break b -> jumpValue(2, kind, jump, line);
            case HirExpr.Continue c -> jumpValue(1, kind, jump, line);
            case HirExpr.Block b ->
                    new HirExpr.Block(
                            guardAfterJumps(b.statements(), jump, line),
                            b.opensNamespaceScope(),
                            b.declaredNames(),
                            b.declaredVars(),
                            b.innerWideningRank(),
                            b.meta());
            case HirExpr.If f ->
                    new HirExpr.If(
                            f.cond(),
                            replaceJumps(f.thenBranch(), f.meta().kind(), jump, line),
                            f.elseBranch() == null
                                    ? null
                                    : replaceJumps(f.elseBranch(), f.meta().kind(), jump, line),
                            f.meta());
            default -> e.mapChildren(c -> replaceJumps(c, c.meta().kind(), jump, line));
        };
    }

    private static HirExpr jumpValue(int flag, PrimitiveKind kind, HirVar jump, int line) {
        return HirAdContext.block(
                List.of(
                        HirAdContext.assign(jump, HirAdContext.constInt(flag, line), line),
                        HirAdVjpControlFlow.defaultInitValue(kind, line)),
                List.of(),
                kind,
                line);
    }
}
