package org.babblelang.opt.hir.ad;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.AutogradPlan;
import org.babblelang.analysis.model.AutogradPlan.Kind;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.AnnotationOp;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirRewriter;
import org.babblelang.runtime.jvm.BabbleException;

/**
 * Compile-time AOT automatic-differentiation lowering pass over {@link HirModule} ({@code
 * BIP107-I3}, {@code BIP107-I4}).
 *
 * <p>Runs immediately before {@code PassManager} so all synthesized primal, tangent, and adjoint
 * {@link HirExpr} and {@link HirIntrinsic.TensorOp} nodes flow directly into {@code InlinePass},
 * {@code TensorOptPass} ({@code OP_MATMUL_NT}/{@code TN}), {@code -O2} {@code TensorFusedKernel},
 * {@code ScalarReplacePass}, and {@code FbipReusePass} across both JVM and WebAssembly 3.0.
 */
public final class HirAdPass {

    private HirAdPass() {}

    public static HirModule transform(HirModule module, Map<String, HirModule> importedRawHirs) {
        if (!containsAutogradOp(module)) {
            return module;
        }
        HirAdContext ctx = new HirAdContext(module, importedRawHirs);
        // Innermost first: a derivative is lowered once neither its operands nor any function that
        // its callable operand calls contain another one.
        HirModule current = module;
        boolean[] progressed = {true};
        while (progressed[0]) {
            progressed[0] = false;
            current = rewriteAll(ctx, current, progressed, false);
        }
        // What is left outside of derivatives: checkpoint, customVjp and stopGradient.
        current = rewriteAll(ctx, current, progressed, true);
        ctx.functions.replaceAll((_, fn) -> withoutTemplate(fn));
        return ctx.finishModule(current);
    }

    /**
     * A function over a tree whose type is a type parameter is a template: each caller compiles its
     * own copy of it for the type of its tree. The function itself cannot run.
     */
    private static HirFunction withoutTemplate(HirFunction fn) {
        if (fn.body().stream().noneMatch(HirAdPass::hasTreeOfUnknownType)) {
            return fn;
        }
        String message =
                "Call "
                        + fn.name()
                        + " by its name: compiled code has to know the type of the tree";
        return fn.withBody(List.of(HirAdContext.throwMsg(message, fn.returnKind(), fn.line())));
    }

    private static boolean isTreeOfUnknownType(AutogradPlan plan) {
        return plan.kind() != Kind.STOP_GRADIENT
                && plan.paramTree() instanceof AutogradPlan.ParamTreeNode.DynamicTreeNode;
    }

    private static boolean hasTreeOfUnknownType(HirExpr expr) {
        if (expr instanceof HirExpr.Intrinsic in
                && in.op() instanceof HirIntrinsic.AutogradOp ao
                && isTreeOfUnknownType(ao.plan())) {
            return true;
        }
        boolean[] hit = {false};
        expr.forEachChild(c -> hit[0] = hit[0] || hasTreeOfUnknownType(c));
        return hit[0];
    }

    private static HirModule rewriteAll(
            HirAdContext ctx, HirModule module, boolean[] progressed, boolean lowerPrimalHooks) {
        HirModule next =
                HirRewriter.rewriteModule(
                        module,
                        (ownerId, fnId, statements) -> {
                            List<HirExpr> body =
                                    HirRewriter.rewriteList(
                                            statements,
                                            s ->
                                                    rewriteReady(
                                                            ctx,
                                                            s,
                                                            ownerId,
                                                            progressed,
                                                            lowerPrimalHooks));
                            // The derivatives of this round already see the new body.
                            if (body != statements && fnId >= 0) {
                                ctx.functions.put(fnId, ctx.functions.get(fnId).withBody(body));
                            }
                            return body;
                        },
                        d -> rewriteReady(ctx, d, -1, progressed, lowerPrimalHooks),
                        () -> ctx.nextVarId);
        for (HirFunction fn : next.functions().values()) {
            ctx.functions.put(fn.id(), fn);
        }
        return next.withUpdates(
                next.topLevelStatements(),
                new LinkedHashMap<>(ctx.functions),
                next.classes(),
                next.interfaces(),
                ctx.nextVarId,
                ctx.nextOwnerId);
    }

    private static HirExpr rewriteReady(
            HirAdContext ctx,
            HirExpr expr,
            int ownerId,
            boolean[] progressed,
            boolean lowerPrimalHooks) {
        if (expr == null) {
            return null;
        }
        HirExpr childrenDone =
                expr.mapChildren(c -> rewriteReady(ctx, c, ownerId, progressed, lowerPrimalHooks));
        if (!(childrenDone instanceof HirExpr.Intrinsic in)
                || !(in.op() instanceof HirIntrinsic.AutogradOp ao)
                || isTreeOfUnknownType(ao.plan())) {
            return childrenDone;
        }
        if (isPrimalHook(ao.plan().kind())
                ? !lowerPrimalHooks
                : exprListHasTransformAutograd(in.args())
                        || functionHasTransformAutograd(ctx, ao.plan().kind(), in)) {
            if (lowerPrimalHooks) {
                throw new BabbleException(
                        "Cannot differentiate a function that calls its own derivative at line "
                                + in.meta().line());
            }
            return childrenDone;
        }
        progressed[0] = true;
        List<HirVar> vars = new ArrayList<>();
        HirExpr lowered = lower(ctx, ownerId, vars, ao.plan(), in);
        if (ao.plan().kind() != Kind.SPECIALIZED_TREE_CALL
                && in.receiver() != null
                && !(in.receiver() instanceof HirExpr.NameRead)) {
            // The module is evaluated for its effects, as in import("std/autograd").grad(f, x)
            lowered =
                    new HirExpr.Block(
                            List.of(in.receiver(), lowered),
                            false,
                            new String[0],
                            List.of(),
                            -1,
                            lowered.meta());
        }
        return vars.isEmpty()
                ? lowered
                : new HirExpr.Block(
                        List.of(lowered), false, new String[0], vars, -1, lowered.meta());
    }

    /** What a derivative around it needs to see, so that it stays until none is left. */
    private static boolean isPrimalHook(Kind kind) {
        return kind == Kind.CHECKPOINT || kind == Kind.CUSTOM_VJP || kind == Kind.STOP_GRADIENT;
    }

    /** Whether the function that {@code in} differentiates contains a derivative itself. */
    private static boolean functionHasTransformAutograd(
            HirAdContext ctx, Kind kind, HirExpr.Intrinsic in) {
        return (kind == Kind.JVP
                        || HirAdVjpTransform.isVjpIntrinsic(kind)
                        || kind == Kind.CHECK_GRAD)
                && functionGraphHasTransformAutograd(
                        ctx, ctx.resolveCallback(in.args().get(0), 1), new HashSet<>());
    }

    private static HirExpr lower(
            HirAdContext ctx,
            int ownerId,
            List<HirVar> ownerVars,
            AutogradPlan plan,
            HirExpr.Intrinsic in) {
        Kind kind = plan.kind();
        int line = in.meta().line();
        PrimitiveKind retKind = in.meta().kind();
        if (isPrimalHook(kind)) {
            return lowerPrimalHook(ctx, ownerId, ownerVars, plan, in.args(), retKind, line);
        }
        if (kind == Kind.SPECIALIZED_TREE_CALL) {
            return lowerSpecializedTreeCall(ctx, ownerId, ownerVars, plan, in, line);
        }
        if (kind == Kind.JVP) {
            return HirAdJvpTransform.lowerJvpCall(ctx, ownerId, ownerVars, plan, in.args(), line);
        }
        if (HirAdVjpTransform.isVjpIntrinsic(kind)) {
            return HirAdVjpTransform.lowerVjpOp(ctx, ownerId, ownerVars, plan, in.args(), line);
        }
        if (kind == Kind.CHECK_GRAD) {
            AutogradPlan gradPlan =
                    new AutogradPlan(Kind.GRAD, plan.paramTree(), plan.outputTree());
            HirExpr analyticalGrad =
                    HirAdVjpTransform.lowerVjpOp(
                            ctx,
                            ownerId,
                            ownerVars,
                            gradPlan,
                            List.of(in.args().get(0), in.args().get(1)),
                            line);
            return HirCheckGradLowerer.lowerCheckGrad(
                    ctx, ownerId, ownerVars, plan, in.args(), analyticalGrad, line);
        }
        return HirTreeIntrinsicLowerer.lowerTreeOp(
                ctx, ownerId, ownerVars, plan, in.args(), retKind, line);
    }

    private static HirExpr lowerSpecializedTreeCall(
            HirAdContext ctx,
            int ownerId,
            List<HirVar> ownerVars,
            AutogradPlan plan,
            HirExpr.Intrinsic in,
            int line) {
        HirExpr.Call call = (HirExpr.Call) in.receiver();
        HirFunction callee = ctx.resolveDirectCallee(call);
        if (callee == null) {
            throw new BabbleException(
                    "Cannot tell which function over a parameter tree is called at line " + line);
        }
        int[] argOf = HirAdContext.argumentsOf(call, callee);
        HirFunction specFn =
                HirAdModuleImporter.specializeTreeFunction(
                        ctx, ctx.withDefaults(callee, p -> argOf[p] >= 0), plan.paramTree());
        List<HirExpr> stmts = new ArrayList<>();
        List<HirExpr> supplied = new ArrayList<>(call.args().size());
        for (HirExpr a : call.argExprs()) {
            HirVar sv = ctx.freshVar(ownerId, "$stc", a.meta().kind(), false, ownerVars);
            stmts.add(HirAdContext.def(sv, a, line));
            HirExpr read = HirAdContext.varRead(sv, line);
            supplied.add(
                    a instanceof HirExpr.Annotation ann && ann.op() instanceof AnnotationOp.Move
                            ? HirExpr.Annotation.move(sv, read, read.meta().withUnique(true))
                            : read);
        }
        List<HirExpr> boundArgs = new ArrayList<>(supplied.size());
        for (int a : argOf) {
            if (a >= 0) {
                boundArgs.add(supplied.get(a));
            }
        }
        stmts.add(HirAdContext.callDirectFnWithMeta(specFn, boundArgs, in.meta()));
        return new HirExpr.Block(stmts, false, new String[0], List.of(), -1, in.meta());
    }

    private static HirExpr lowerPrimalHook(
            HirAdContext ctx,
            int ownerId,
            List<HirVar> ownerVars,
            AutogradPlan plan,
            List<HirExpr> args,
            PrimitiveKind retKind,
            int line) {
        List<HirExpr> stmts = new ArrayList<>();
        if (plan.kind() == Kind.STOP_GRADIENT) {
            stmts.add(args.get(0));
            return HirAdContext.block(stmts, List.of(), retKind, line);
        }
        if (plan.kind() == Kind.CHECKPOINT) {
            stmts.add(
                    HirAdContext.callFunction(
                            ctx.resolveCallback(args.get(0), 1),
                            args.get(0),
                            List.of(args.get(1)),
                            retKind,
                            line));
            return HirAdContext.block(stmts, List.of(), retKind, line);
        }
        // Primal CUSTOM_VJP(x, fwd, bwd) -> fwd(x).get(0)
        HirVar xVar = ctx.freshVar(ownerId, "$cvX", args.get(0).meta().kind(), false, ownerVars);
        stmts.add(HirAdContext.def(xVar, args.get(0), line));
        List<HirExpr> fwdArgs = new ArrayList<>(args.subList(2, args.size()));
        fwdArgs.set(0, HirAdContext.varRead(xVar, line));
        HirExpr fwdCall =
                HirAdContext.callFunction(
                        ctx.resolveCallback(args.get(1), fwdArgs.size()),
                        args.get(1),
                        fwdArgs,
                        PrimitiveKind.NONE,
                        line);
        stmts.add(HirAdContext.tupleGet(fwdCall, 0, retKind, line));
        return HirAdContext.block(stmts, List.of(), retKind, line);
    }

    private static boolean containsAutogradOp(HirModule module) {
        boolean[] hit = {false};
        HirRewriter.rewriteModule(
                module,
                (_, _, statements) -> {
                    statements.forEach(s -> hit[0] |= exprHasAutograd(s));
                    return statements;
                },
                d -> {
                    hit[0] |= exprHasAutograd(d);
                    return d;
                },
                module::nextVarId);
        return hit[0];
    }

    private static boolean exprHasAutograd(HirExpr expr) {
        if (expr instanceof HirExpr.Intrinsic in && in.op() instanceof HirIntrinsic.AutogradOp) {
            return true;
        }
        boolean[] hit = {false};
        if (expr != null) {
            expr.forEachChild(c -> hit[0] = hit[0] || exprHasAutograd(c));
        }
        return hit[0];
    }

    private static boolean exprListHasTransformAutograd(List<HirExpr> list) {
        for (HirExpr e : list) {
            if (exprHasTransformAutograd(e)) {
                return true;
            }
        }
        return false;
    }

    private static boolean exprHasTransformAutograd(HirExpr expr) {
        if (expr == null) {
            return false;
        }
        if (expr instanceof HirExpr.Intrinsic in
                && in.op() instanceof HirIntrinsic.AutogradOp ao
                && !isPrimalHook(ao.plan().kind())) {
            return true;
        }
        boolean[] hit = {false};
        expr.forEachChild(c -> {
            if (!hit[0] && exprHasTransformAutograd(c)) {
                hit[0] = true;
            }
        });
        return hit[0];
    }

    private static boolean functionGraphHasTransformAutograd(
            HirAdContext ctx, HirFunction fn, Set<Integer> visited) {
        if (fn == null || !visited.add(fn.id())) {
            return false;
        }
        if (exprListHasTransformAutograd(fn.body())) {
            return true;
        }
        boolean[] nested = {false};
        for (HirExpr s : fn.body()) {
            scanCallees(ctx, s, visited, nested);
        }
        return nested[0];
    }

    private static void scanCallees(
            HirAdContext ctx, HirExpr expr, Set<Integer> visited, boolean[] out) {
        if (expr == null || out[0]) {
            return;
        }
        if (expr instanceof HirExpr.FunctionRef fr) {
            if (functionGraphHasTransformAutograd(
                    ctx, ctx.functions.get(fr.functionId()), visited)) {
                out[0] = true;
                return;
            }
        } else if (expr instanceof HirExpr.Call c) {
            HirFunction callee = ctx.resolveDirectCallee(c);
            if (callee != null && functionGraphHasTransformAutograd(ctx, callee, visited)) {
                out[0] = true;
                return;
            }
        }
        expr.forEachChild(ch -> scanCallees(ctx, ch, visited, out));
    }
}
