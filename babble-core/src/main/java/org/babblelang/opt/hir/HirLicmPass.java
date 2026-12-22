package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.ir.hir.IrEffect;
import org.babblelang.opt.HirEffectAnalysis;
import org.babblelang.opt.HirPass;
import org.babblelang.opt.HirPurity;
import org.babblelang.opt.HirRewriter;
import org.babblelang.opt.PassContext;

/**
 * {@code O6} — Full Loop-Invariant Code Motion over {@code while} (both header condition and body)
 * and {@code for} loops inside frame-scoped functions ({@code BIP014-I2}, {@code BIP039-I2}).
 *
 * <p>Uses {@link HirEffectAnalysis} and {@link IrEffect} to hoist:
 *
 * <ul>
 *   <li>Loop-invariant {@code PURE} ({@code nothrow @TERMINATING deterministic}) calls, arithmetic,
 *       conversions, {@code NameRead}s, and {@code ModuleExportGet}s.
 *   <li>Loop-invariant {@code READ}s ({@code ThisFieldGet}, {@code JavaFieldGet}, {@code
 *       ArrayOp.SIZE}) whenever no write or impure barrier inside the loop overlaps their {@link
 *       IrEffect.AliasClass} ({@code FROZEN}, disjoint {@code UniqueParam(k)}, or un-clobbered
 *       {@code Shared}).
 *   <li>Expressions from both {@code While.cond()} and {@code While.body()} (as well as {@code
 *       For.body()}), while blocking motion of reads anchored to loop-internal {@link
 *       HirExpr.Narrow} guards.
 * </ul>
 */
public final class HirLicmPass implements HirPass {
    @Override
    public String name() {
        return "HirLicm";
    }

    @Override
    public Result run(HirModule module, PassContext context) {
        int[] nextVarId = {module.nextVarId()};
        int[] rewrites = {0};
        boolean changed = false;

        Map<Integer, HirFunction> newFns = new LinkedHashMap<>();
        for (Map.Entry<Integer, HirFunction> e : module.functions().entrySet()) {
            HirFunction fn = e.getValue();
            if (!fn.namespaceScope()) {
                int fnId = fn.id();
                HirEffectAnalysis fx = HirEffectAnalysis.forFunction(fn, module);
                HirTensorLicmHelper.FunctionTensorContext fnCtx =
                        HirTensorLicmHelper.FunctionTensorContext.analyze(fn);
                List<HirExpr> nb =
                        HirRewriter.rewriteList(
                                fn.body(),
                                stmt ->
                                        hoistInExpr(
                                                stmt, List.of(), fnCtx, fnId, module, fx, nextVarId,
                                                rewrites));
                if (nb != fn.body()) {
                    changed = true;
                    fn = fn.withBody(nb);
                }
            }
            newFns.put(e.getKey(), fn);
        }

        if (!changed) {
            return Result.unchanged(module);
        }
        return new Result(
                module.withUpdates(
                        module.topLevelStatements(),
                        newFns,
                        module.classes(),
                        module.interfaces(),
                        nextVarId[0],
                        module.nextOwnerId()),
                rewrites[0]);
    }

    private HirExpr hoistInExpr(
            HirExpr expr,
            List<HirExpr.For> enclosingCountedFors,
            HirTensorLicmHelper.FunctionTensorContext fnCtx,
            int ownerFnId,
            HirModule module,
            HirEffectAnalysis fx,
            int[] nextVarId,
            int[] rewrites) {
        if (expr instanceof HirExpr.Literally) {
            return expr; // BIP048-D5: loops inside keep their -O0 HIR
        }
        if (expr instanceof HirExpr.For f) {
            HirExpr iter =
                    f.iterable() != null
                            ? hoistInExpr(
                                    f.iterable(),
                                    enclosingCountedFors,
                                    fnCtx,
                                    ownerFnId,
                                    module,
                                    fx,
                                    nextVarId,
                                    rewrites)
                            : null;
            HirExpr.CountedRangeLoop cr = f.countedRange();
            if (cr != null) {
                HirExpr s =
                        hoistInExpr(
                                cr.start(),
                                enclosingCountedFors,
                                fnCtx,
                                ownerFnId,
                                module,
                                fx,
                                nextVarId,
                                rewrites);
                HirExpr e =
                        hoistInExpr(
                                cr.end(),
                                enclosingCountedFors,
                                fnCtx,
                                ownerFnId,
                                module,
                                fx,
                                nextVarId,
                                rewrites);
                HirExpr st =
                        cr.step() != null
                                ? hoistInExpr(
                                        cr.step(),
                                        enclosingCountedFors,
                                        fnCtx,
                                        ownerFnId,
                                        module,
                                        fx,
                                        nextVarId,
                                        rewrites)
                                : null;
                if (s != cr.start() || e != cr.end() || st != cr.step()) {
                    cr =
                            new HirExpr.CountedRangeLoop(
                                    s, e, st, cr.inclusive(), cr.descending(), cr.elemKind());
                }
            }
            List<HirExpr.For> bodyFors = enclosingCountedFors;
            if (cr != null) {
                bodyFors = new ArrayList<>(enclosingCountedFors.size() + 1);
                bodyFors.addAll(enclosingCountedFors);
                bodyFors.add(f);
            }
            List<HirExpr.For> finalBodyFors = bodyFors;
            List<HirExpr> nb =
                    HirRewriter.rewriteList(
                            f.body(),
                            stmt ->
                                    hoistInExpr(
                                            stmt,
                                            finalBodyFors,
                                            fnCtx,
                                            ownerFnId,
                                            module,
                                            fx,
                                            nextVarId,
                                            rewrites));
            HirExpr.For curFor =
                    (iter == f.iterable() && cr == f.countedRange() && nb == f.body())
                            ? f
                            : new HirExpr.For(
                                    iter,
                                    f.target(),
                                    f.loopVar(),
                                    f.bodyDeclaredVars(),
                                    nb,
                                    f.bodyWideningRank(),
                                    f.elemSamTarget(),
                                    cr,
                                    f.meta());
            return hoistFromFor(
                    curFor,
                    enclosingCountedFors,
                    fnCtx,
                    ownerFnId,
                    module,
                    fx,
                    nextVarId,
                    rewrites);
        }
        // Recurse inner loops first (bottom-up), then hoist out of this loop.
        HirExpr cur =
                HirRewriter.rewriteChildren(
                        expr,
                        child ->
                                hoistInExpr(
                                        child,
                                        enclosingCountedFors,
                                        fnCtx,
                                        ownerFnId,
                                        module,
                                        fx,
                                        nextVarId,
                                        rewrites));

        if (cur instanceof HirExpr.While w) {
            return hoistFromWhile(w, ownerFnId, module, fx, nextVarId, rewrites);
        }
        return cur;
    }

    private HirExpr hoistFromWhile(
            HirExpr.While w,
            int ownerFnId,
            HirModule module,
            HirEffectAnalysis fx,
            int[] nextVarId,
            int[] rewrites) {
        Set<Integer> modified = new HashSet<>();
        HirPurity.collectModifiedVars(w.cond(), modified);
        HirPurity.collectModifiedVars(w.body(), modified);

        List<IrEffect> barriers = new ArrayList<>();
        collectLoopBarriers(w.cond(), fx, barriers);
        collectLoopBarriers(w.body(), fx, barriers);

        Set<Integer> localGuardVars = new HashSet<>();
        Set<Integer> localBoundsGuardVars = new HashSet<>();
        collectGuardTestedVarsInTree(w.cond(), localGuardVars, localBoundsGuardVars);
        collectGuardTestedVarsInTree(w.body(), localGuardVars, localBoundsGuardVars);
        // Any guard inside cond itself only guards cond's own RHS (e.g. s != null && s.length() >
        // i)
        Set<Integer> condGuardVars = new HashSet<>();
        Set<Integer> condBoundsGuardVars = new HashSet<>();
        collectGuardTestedVarsInTree(w.cond(), condGuardVars, condBoundsGuardVars);

        List<HirVar> hoistedVars = new ArrayList<>();
        List<HirExpr> hoistedDefs = new ArrayList<>();

        HirExpr newCond =
                extractInvariants(
                        w.cond(),
                        true,
                        modified,
                        barriers,
                        condGuardVars,
                        condBoundsGuardVars,
                        ownerFnId,
                        module,
                        fx,
                        nextVarId,
                        hoistedVars,
                        hoistedDefs);
        HirExpr newBody =
                extractInvariants(
                        w.body(),
                        false,
                        modified,
                        barriers,
                        localGuardVars,
                        localBoundsGuardVars,
                        ownerFnId,
                        module,
                        fx,
                        nextVarId,
                        hoistedVars,
                        hoistedDefs);
        if (hoistedDefs.isEmpty()) {
            return w;
        }
        rewrites[0] += hoistedDefs.size();
        List<HirExpr> blockStmts = new ArrayList<>(hoistedDefs.size() + 1);
        blockStmts.addAll(hoistedDefs);
        blockStmts.add(new HirExpr.While(newCond, newBody, w.meta()));
        return new HirExpr.Block(blockStmts, false, new String[0], hoistedVars, -1, w.meta());
    }

    private HirExpr hoistFromFor(
            HirExpr.For f,
            List<HirExpr.For> enclosingCountedFors,
            HirTensorLicmHelper.FunctionTensorContext fnCtx,
            int ownerFnId,
            HirModule module,
            HirEffectAnalysis fx,
            int[] nextVarId,
            int[] rewrites) {
        // Hoisted defs are placed BEFORE the For expression, so any variable mutation, memory
        // barrier, or narrowing guard inside the iterable / counted-range setup must block motion.
        Set<Integer> modified = new HashSet<>();
        if (f.loopVar() != null) modified.add(f.loopVar().id());
        for (HirVar v : f.bodyDeclaredVars()) modified.add(v.id());
        if (f.iterable() != null) HirPurity.collectModifiedVars(f.iterable(), modified);
        if (f.countedRange() != null) {
            HirPurity.collectModifiedVars(f.countedRange().start(), modified);
            HirPurity.collectModifiedVars(f.countedRange().end(), modified);
            HirPurity.collectModifiedVars(f.countedRange().step(), modified);
        }
        for (HirExpr s : f.body()) HirPurity.collectModifiedVars(s, modified);

        List<IrEffect> barriers = new ArrayList<>();
        if (f.iterable() != null) collectLoopBarriers(f.iterable(), fx, barriers);
        if (f.countedRange() != null) {
            collectLoopBarriers(f.countedRange().start(), fx, barriers);
            collectLoopBarriers(f.countedRange().end(), fx, barriers);
            collectLoopBarriers(f.countedRange().step(), fx, barriers);
        } else if (f.target() != null
                && f.target().kind() != LoweringTargets.ForKind.ARRAY
                && f.target().kind() != LoweringTargets.ForKind.COUNTED_RANGE
                && (!f.meta().effects().isHermetic()
                        || f.target().kind() != LoweringTargets.ForKind.JAVA_ITERABLE)) {
            barriers.add(IrEffect.IMPURE_THROW);
        }
        for (HirExpr s : f.body()) {
            collectLoopBarriers(s, fx, barriers);
        }

        Set<Integer> localGuardVars = new HashSet<>();
        Set<Integer> localBoundsGuardVars = new HashSet<>();
        if (f.iterable() != null) {
            collectGuardTestedVarsInTree(f.iterable(), localGuardVars, localBoundsGuardVars);
        }
        if (f.countedRange() != null) {
            collectGuardTestedVarsInTree(
                    f.countedRange().start(), localGuardVars, localBoundsGuardVars);
            collectGuardTestedVarsInTree(
                    f.countedRange().end(), localGuardVars, localBoundsGuardVars);
            collectGuardTestedVarsInTree(
                    f.countedRange().step(), localGuardVars, localBoundsGuardVars);
        }
        for (HirExpr s : f.body()) {
            collectGuardTestedVarsInTree(s, localGuardVars, localBoundsGuardVars);
        }

        List<HirVar> hoistedVars = new ArrayList<>();
        List<HirExpr> hoistedDefs = new ArrayList<>();

        List<HirExpr> tensorBody =
                f.countedRange() != null
                        ? HirTensorLicmHelper.hoistContiguousTensorGets(
                                f,
                                f.body(),
                                enclosingCountedFors,
                                fnCtx,
                                modified,
                                barriers,
                                localGuardVars,
                                localBoundsGuardVars,
                                ownerFnId,
                                module,
                                fx,
                                nextVarId,
                                hoistedVars,
                                hoistedDefs)
                        : f.body();

        List<HirExpr> newBody =
                HirRewriter.rewriteList(
                        tensorBody,
                        s ->
                                extractInvariants(
                                        s,
                                        false,
                                        modified,
                                        barriers,
                                        localGuardVars,
                                        localBoundsGuardVars,
                                        ownerFnId,
                                        module,
                                        fx,
                                        nextVarId,
                                        hoistedVars,
                                        hoistedDefs));
        if (hoistedDefs.isEmpty() && tensorBody == f.body()) {
            return f;
        }
        rewrites[0] += Math.max(1, hoistedDefs.size());
        List<HirExpr> blockStmts = new ArrayList<>(hoistedDefs.size() + 1);
        blockStmts.addAll(hoistedDefs);
        blockStmts.add(
                new HirExpr.For(
                        f.iterable(),
                        f.target(),
                        f.loopVar(),
                        f.bodyDeclaredVars(),
                        newBody,
                        f.bodyWideningRank(),
                        f.elemSamTarget(),
                        f.countedRange(),
                        f.meta()));
        return new HirExpr.Block(blockStmts, false, new String[0], hoistedVars, -1, f.meta());
    }

    private HirExpr extractInvariants(
            HirExpr expr,
            boolean inHeader,
            Set<Integer> modified,
            List<IrEffect> barriers,
            Set<Integer> localGuardVars,
            Set<Integer> localBoundsGuardVars,
            int ownerFnId,
            HirModule module,
            HirEffectAnalysis fx,
            int[] nextVarId,
            List<HirVar> hoistedVars,
            List<HirExpr> hoistedDefs) {
        if (expr == null) {
            return null;
        }
        if (expr instanceof HirExpr.Literally) {
            return expr; // BIP048-D5: neither it nor anything inside it is hoisted
        }
        if (isWorthHoisting(expr, inHeader, fx)
                && isLoopInvariant(
                        expr,
                        modified,
                        barriers,
                        localGuardVars,
                        localBoundsGuardVars,
                        module,
                        fx)) {
            PrimitiveKind varKind = effectiveKind(expr.meta());
            int id = nextVarId[0]++;
            String name = "$licm" + id;
            HirVar var =
                    new HirVar(
                            id,
                            name,
                            VariableKind.DEFINITION,
                            ownerFnId,
                            varKind,
                            false,
                            true,
                            false,
                            true);
            hoistedVars.add(var);
            ExprMeta defMeta =
                    new ExprMeta(
                            expr.meta().line(),
                            varKind,
                            expr.meta().wideningRank(),
                            null,
                            EffectSet.EMPTY,
                            expr.meta().deeplyImmutable(),
                            expr.meta().stringType(),
                            expr.meta().frozen(),
                            expr.meta().unique(),
                            null,
                            expr.meta().valueIdentity(),
                            expr.meta().nonNull());
            hoistedDefs.add(
                    new HirExpr.Def(
                            name,
                            new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1),
                            var,
                            expr,
                            defMeta));
            ExprMeta readMeta =
                    new ExprMeta(
                            expr.meta().line(),
                            varKind,
                            -1,
                            null,
                            EffectSet.EMPTY,
                            expr.meta().deeplyImmutable(),
                            expr.meta().stringType(),
                            expr.meta().frozen(),
                            expr.meta().unique(),
                            null,
                            expr.meta().valueIdentity(),
                            expr.meta().nonNull());
            return new HirExpr.VarRead(var, readMeta);
        }

        // Do not hoist a loop-local guard's condition expression into a parent if it's a Logic
        // short-circuit where the RHS relies on the LHS narrowing; descending into children
        // naturally respects localGuardVars.
        return HirRewriter.rewriteChildren(
                expr,
                child ->
                        extractInvariants(
                                child,
                                inHeader,
                                modified,
                                barriers,
                                localGuardVars,
                                localBoundsGuardVars,
                                ownerFnId,
                                module,
                                fx,
                                nextVarId,
                                hoistedVars,
                                hoistedDefs));
    }

    private static boolean isWorthHoisting(HirExpr expr, boolean inHeader, HirEffectAnalysis fx) {
        if (expr instanceof HirExpr.DirectBabbleCall
                || expr instanceof HirExpr.DirectStaticMethodCall
                || expr instanceof HirExpr.DirectThisMethodCall
                || expr instanceof HirExpr.InterfaceCall
                || expr instanceof HirExpr.CoreMethodCall
                || expr instanceof HirExpr.JavaMethodCall) {
            return true;
        }
        if (expr instanceof HirExpr.ThisFieldGet || expr instanceof HirExpr.JavaFieldGet) {
            IrEffect efx = fx.shallowEffectOf(expr);
            return efx.isPureFloatable() || efx.isReadFloatable();
        }
        if (expr instanceof HirExpr.ArrayOp op) {
            if (op.kind() == LoweringTargets.ArrayOpKind.SIZE) {
                return true;
            }
            if (op.kind() == LoweringTargets.ArrayOpKind.GET && op.inBounds()) {
                IrEffect efx = fx.shallowEffectOf(op);
                return efx.isPureFloatable() || efx.isReadFloatable();
            }
            return false;
        }
        if (expr instanceof HirExpr.TensorOp to && to.plan() != null) {
            TensorCallPlan.OpKind k = to.plan().kind();
            if (k == TensorCallPlan.OpKind.OP_HOIST_CONTIG_FLOAT
                    || k == TensorCallPlan.OpKind.META_DIM) {
                return true;
            }
        }
        if (expr instanceof HirExpr.ModuleExportGet) {
            return true;
        }
        if (expr instanceof HirExpr.Binary b) {
            if (inHeader && !b.op().isComparison()) {
                return true;
            }
            return containsCallOrNestedOp(b);
        }
        if (expr instanceof HirExpr.Unary u) {
            return containsCallOrNestedOp(u);
        }
        if (expr instanceof HirExpr.Block b
                && !b.opensNamespaceScope()
                && !b.statements().isEmpty()) {
            HirExpr last = b.statements().get(b.statements().size() - 1);
            return isWorthHoisting(last, inHeader, fx) || containsCallOrNestedOp(last);
        }
        return false;
    }

    private static boolean containsCallOrNestedOp(HirExpr expr) {
        return switch (expr) {
            case HirExpr.DirectBabbleCall ignored -> true;
            case HirExpr.DirectStaticMethodCall ignored -> true;
            case HirExpr.DirectThisMethodCall ignored -> true;
            case HirExpr.InterfaceCall ignored -> true;
            case HirExpr.JavaMethodCall ignored -> true;
            case HirExpr.CoreMethodCall ignored -> true;
            case HirExpr.ThisFieldGet ignored -> true;
            case HirExpr.JavaFieldGet ignored -> true;
            case HirExpr.ArrayOp op ->
                    op.kind() == LoweringTargets.ArrayOpKind.SIZE
                            || (op.kind() == LoweringTargets.ArrayOpKind.GET && op.inBounds());
            case HirExpr.Binary b ->
                    containsCallOrNestedOp(b.left())
                            || containsCallOrNestedOp(b.right())
                            || b.left() instanceof HirExpr.Binary
                            || b.right() instanceof HirExpr.Binary
                            || b.op() == HirExpr.BinaryOp.DIV
                            || b.op() == HirExpr.BinaryOp.FLOOR_DIV
                            || b.op() == HirExpr.BinaryOp.MOD;
            case HirExpr.Unary u -> containsCallOrNestedOp(u.operand());
            case HirExpr.Convert cv -> cv.isChecked() || containsCallOrNestedOp(cv.operand());
            case HirExpr.ProvenConvert pv -> containsCallOrNestedOp(pv.operand());
            case HirExpr.Widen w -> containsCallOrNestedOp(w.operand());
            case HirExpr.Narrow n -> containsCallOrNestedOp(n.operand());
            default -> false;
        };
    }

    private static boolean isLoopInvariant(
            HirExpr expr,
            Set<Integer> modified,
            List<IrEffect> barriers,
            Set<Integer> localGuardVars,
            Set<Integer> localBoundsGuardVars,
            HirModule module,
            HirEffectAnalysis fx) {
        if (expr.meta().checkedType() != null) {
            return false;
        }
        // Never hoist fresh mutable allocations or calls returning mutable objects.
        boolean isFieldOrLen =
                expr instanceof HirExpr.ThisFieldGet
                        || expr instanceof HirExpr.JavaFieldGet
                        || (expr instanceof HirExpr.ArrayOp op
                                && (op.kind() == LoweringTargets.ArrayOpKind.SIZE
                                        || (op.kind() == LoweringTargets.ArrayOpKind.GET
                                                && op.inBounds())))
                        || (expr instanceof HirExpr.TensorOp to
                                && to.plan() != null
                                && (to.plan().kind() == TensorCallPlan.OpKind.OP_HOIST_CONTIG_FLOAT
                                        || to.plan().kind() == TensorCallPlan.OpKind.META_DIM))
                        || expr instanceof HirExpr.ModuleExportGet;
        // Never hoist fresh allocations or calls returning reference objects whose identity
        // `same()` can observe (mutable objects, frozen collections, or records holding them —
        // align with AeGraphExtractor.isCseReturnable; BIP032 round 20).
        boolean isValueType =
                expr.meta().kind().isPrimitive()
                        || expr.meta().stringType()
                        || expr.meta().valueIdentity();
        if (!isFieldOrLen && !isValueType) {
            return false;
        }
        IrEffect efx = fx.effectOf(expr);
        if (!efx.isPureFloatable()) {
            if (!efx.isReadFloatable()) {
                return false;
            }
            for (IrEffect barrier : barriers) {
                if (barrier.isMemoryBarrierFor(efx.alias())) {
                    return false;
                }
            }
        }
        // Keep full HirPurity verification for calls (and blocks that may contain calls or local
        // defs) whose body might read mutable state or throw.
        if ((expr instanceof HirExpr.DirectBabbleCall
                        || expr instanceof HirExpr.DirectStaticMethodCall
                        || expr instanceof HirExpr.DirectThisMethodCall
                        || expr instanceof HirExpr.InterfaceCall
                        || expr instanceof HirExpr.CoreMethodCall
                        || expr instanceof HirExpr.JavaMethodCall
                        || expr instanceof HirExpr.Block)
                && (!HirPurity.isPureNothrowTerminating(expr, module)
                        || !HirPurity.isDeterministic(expr, module))) {
            return false;
        }
        boolean[] ok = {true};
        checkOperandsInvariant(
                expr, modified, localGuardVars, localBoundsGuardVars, Set.of(), false, ok);
        return ok[0];
    }

    static boolean isInvariantTensorExpr(
            HirExpr expr,
            Set<Integer> modified,
            List<IrEffect> barriers,
            Set<Integer> localGuardVars,
            Set<Integer> localBoundsGuardVars,
            HirModule module,
            HirEffectAnalysis fx) {
        if (expr == null
                || expr.meta().checkedType() != null
                || expr instanceof HirExpr.Literally
                || (expr instanceof HirExpr.Const c && c.value() == null)) {
            return false;
        }
        IrEffect efx = fx.effectOf(expr);
        if (!efx.isPureFloatable()) {
            if (!efx.isReadFloatable()) {
                return false;
            }
            for (IrEffect barrier : barriers) {
                if (barrier.isMemoryBarrierFor(efx.alias())) {
                    return false;
                }
            }
        }
        if ((expr instanceof HirExpr.DirectBabbleCall
                        || expr instanceof HirExpr.DirectStaticMethodCall
                        || expr instanceof HirExpr.DirectThisMethodCall
                        || expr instanceof HirExpr.InterfaceCall
                        || expr instanceof HirExpr.CoreMethodCall
                        || expr instanceof HirExpr.JavaMethodCall
                        || expr instanceof HirExpr.Block)
                && (!HirPurity.isPureNothrowTerminating(expr, module)
                        || !HirPurity.isDeterministic(expr, module))) {
            return false;
        }
        boolean[] ok = {true};
        checkOperandsInvariant(
                expr, modified, localGuardVars, localBoundsGuardVars, Set.of(), false, ok);
        return ok[0];
    }

    static void checkOperandsInvariant(
            HirExpr expr,
            Set<Integer> modified,
            Set<Integer> localGuardVars,
            Set<Integer> localBoundsGuardVars,
            Set<Integer> blockDefinedVars,
            boolean boundsDependent,
            boolean[] ok) {
        if (expr == null || !ok[0]) return;
        switch (expr) {
            case HirExpr.VarRead v -> {
                if (blockDefinedVars.contains(v.var().id())) {
                    return;
                }
                if (v.var().cell()
                        || modified.contains(v.var().id())
                        || localGuardVars.contains(v.var().id())
                        || (boundsDependent && localBoundsGuardVars.contains(v.var().id()))
                        || (v.var().mayBeUndefined() && !v.var().definitelyDefined())) {
                    ok[0] = false;
                }
            }
            case HirExpr.NameRead n -> {
                if (!(n.finalBinding() && n.definitelyDefined())) {
                    ok[0] = false;
                }
            }
            case HirExpr.ThisRef t -> {
                if (t.var() == null || t.var().cell() || modified.contains(t.var().id())) {
                    ok[0] = false;
                }
            }
            case HirExpr.Narrow n ->
                    checkOperandsInvariant(
                            n.operand(),
                            modified,
                            localGuardVars,
                            localBoundsGuardVars,
                            blockDefinedVars,
                            boundsDependent || n.narrowKind() == HirExpr.NarrowKind.BOUNDS,
                            ok);
            case HirExpr.DirectBabbleCall c -> {
                if (!(c.callee() instanceof HirExpr.NameRead
                        || c.callee() instanceof HirExpr.FunctionRef)) {
                    checkOperandsInvariant(
                            c.callee(),
                            modified,
                            localGuardVars,
                            localBoundsGuardVars,
                            blockDefinedVars,
                            boundsDependent,
                            ok);
                }
                for (HirExpr arg : c.args()) {
                    checkOperandsInvariant(
                            arg,
                            modified,
                            localGuardVars,
                            localBoundsGuardVars,
                            blockDefinedVars,
                            boundsDependent,
                            ok);
                }
            }
            case HirExpr.DirectStaticMethodCall c -> {
                checkOperandsInvariant(
                        c.receiver(),
                        modified,
                        localGuardVars,
                        localBoundsGuardVars,
                        blockDefinedVars,
                        boundsDependent,
                        ok);
                for (HirExpr arg : c.args()) {
                    checkOperandsInvariant(
                            arg,
                            modified,
                            localGuardVars,
                            localBoundsGuardVars,
                            blockDefinedVars,
                            boundsDependent,
                            ok);
                }
            }
            case HirExpr.DirectThisMethodCall c -> {
                if (!c.receiver().meta().deeplyImmutable() && !c.receiver().meta().frozen()) {
                    ok[0] = false;
                    return;
                }
                checkOperandsInvariant(
                        c.receiver(),
                        modified,
                        localGuardVars,
                        localBoundsGuardVars,
                        blockDefinedVars,
                        boundsDependent,
                        ok);
                for (HirCallArg arg : c.args()) {
                    checkOperandsInvariant(
                            arg.value(),
                            modified,
                            localGuardVars,
                            localBoundsGuardVars,
                            blockDefinedVars,
                            boundsDependent,
                            ok);
                }
            }
            case HirExpr.InterfaceCall c -> {
                if (!c.receiver().meta().deeplyImmutable() && !c.receiver().meta().frozen()) {
                    ok[0] = false;
                    return;
                }
                checkOperandsInvariant(
                        c.receiver(),
                        modified,
                        localGuardVars,
                        localBoundsGuardVars,
                        blockDefinedVars,
                        boundsDependent,
                        ok);
                for (HirExpr arg : c.args()) {
                    checkOperandsInvariant(
                            arg,
                            modified,
                            localGuardVars,
                            localBoundsGuardVars,
                            blockDefinedVars,
                            boundsDependent,
                            ok);
                }
            }
            case HirExpr.JavaMethodCall c -> {
                if (!c.target().isStatic() || !c.pureStaticReceiver()) {
                    checkOperandsInvariant(
                            c.receiver(),
                            modified,
                            localGuardVars,
                            localBoundsGuardVars,
                            blockDefinedVars,
                            boundsDependent,
                            ok);
                }
                for (HirExpr arg : c.args()) {
                    checkOperandsInvariant(
                            arg,
                            modified,
                            localGuardVars,
                            localBoundsGuardVars,
                            blockDefinedVars,
                            boundsDependent,
                            ok);
                }
            }
            case HirExpr.CoreMethodCall c -> {
                checkOperandsInvariant(
                        c.receiver(),
                        modified,
                        localGuardVars,
                        localBoundsGuardVars,
                        blockDefinedVars,
                        boundsDependent,
                        ok);
                for (HirExpr arg : c.args()) {
                    checkOperandsInvariant(
                            arg,
                            modified,
                            localGuardVars,
                            localBoundsGuardVars,
                            blockDefinedVars,
                            boundsDependent,
                            ok);
                }
            }
            case HirExpr.Const ignored -> {}
            case HirExpr.Unary u ->
                    checkOperandsInvariant(
                            u.operand(),
                            modified,
                            localGuardVars,
                            localBoundsGuardVars,
                            blockDefinedVars,
                            boundsDependent,
                            ok);
            case HirExpr.Binary b -> {
                checkOperandsInvariant(
                        b.left(),
                        modified,
                        localGuardVars,
                        localBoundsGuardVars,
                        blockDefinedVars,
                        boundsDependent,
                        ok);
                boolean rhsBoundsDep =
                        boundsDependent
                                || b.op() == HirExpr.BinaryOp.FLOOR_DIV
                                || b.op() == HirExpr.BinaryOp.MOD;
                checkOperandsInvariant(
                        b.right(),
                        modified,
                        localGuardVars,
                        localBoundsGuardVars,
                        blockDefinedVars,
                        rhsBoundsDep,
                        ok);
            }
            case HirExpr.Logic l -> {
                checkOperandsInvariant(
                        l.left(),
                        modified,
                        localGuardVars,
                        localBoundsGuardVars,
                        blockDefinedVars,
                        boundsDependent,
                        ok);
                checkOperandsInvariant(
                        l.right(),
                        modified,
                        localGuardVars,
                        localBoundsGuardVars,
                        blockDefinedVars,
                        boundsDependent,
                        ok);
            }
            case HirExpr.ThisFieldGet g ->
                    checkOperandsInvariant(
                            g.receiver(),
                            modified,
                            localGuardVars,
                            localBoundsGuardVars,
                            blockDefinedVars,
                            boundsDependent,
                            ok);
            case HirExpr.JavaFieldGet g -> {
                if (!g.target().isStatic() || !g.pureStaticReceiver()) {
                    checkOperandsInvariant(
                            g.receiver(),
                            modified,
                            localGuardVars,
                            localBoundsGuardVars,
                            blockDefinedVars,
                            boundsDependent,
                            ok);
                }
            }
            case HirExpr.ArrayOp op -> {
                if (op.kind() == LoweringTargets.ArrayOpKind.SIZE) {
                    checkOperandsInvariant(
                            op.receiver(),
                            modified,
                            localGuardVars,
                            localBoundsGuardVars,
                            blockDefinedVars,
                            boundsDependent,
                            ok);
                } else if (op.kind() == LoweringTargets.ArrayOpKind.GET && op.inBounds()) {
                    checkOperandsInvariant(
                            op.receiver(),
                            modified,
                            localGuardVars,
                            localBoundsGuardVars,
                            blockDefinedVars,
                            boundsDependent,
                            ok);
                    for (HirExpr arg : op.args()) {
                        checkOperandsInvariant(
                                arg,
                                modified,
                                localGuardVars,
                                localBoundsGuardVars,
                                blockDefinedVars,
                                true,
                                ok);
                    }
                } else {
                    ok[0] = false;
                }
            }
            case HirExpr.ModuleExportGet g -> {
                if (!g.target().definitelyInitialized()) {
                    ok[0] = false;
                    return;
                }
                checkOperandsInvariant(
                        g.receiver(),
                        modified,
                        localGuardVars,
                        localBoundsGuardVars,
                        blockDefinedVars,
                        boundsDependent,
                        ok);
            }
            case HirExpr.Move m ->
                    checkOperandsInvariant(
                            m.operand(),
                            modified,
                            localGuardVars,
                            localBoundsGuardVars,
                            blockDefinedVars,
                            boundsDependent,
                            ok);
            case HirExpr.Freeze f ->
                    checkOperandsInvariant(
                            f.operand(),
                            modified,
                            localGuardVars,
                            localBoundsGuardVars,
                            blockDefinedVars,
                            boundsDependent,
                            ok);
            case HirExpr.Convert cv ->
                    checkOperandsInvariant(
                            cv.operand(),
                            modified,
                            localGuardVars,
                            localBoundsGuardVars,
                            blockDefinedVars,
                            boundsDependent,
                            ok);
            case HirExpr.ProvenConvert pv ->
                    checkOperandsInvariant(
                            pv.operand(),
                            modified,
                            localGuardVars,
                            localBoundsGuardVars,
                            blockDefinedVars,
                            boundsDependent,
                            ok);
            case HirExpr.Widen w ->
                    checkOperandsInvariant(
                            w.operand(),
                            modified,
                            localGuardVars,
                            localBoundsGuardVars,
                            blockDefinedVars,
                            boundsDependent,
                            ok);
            case HirExpr.Block b -> {
                if (b.opensNamespaceScope()) {
                    ok[0] = false;
                    return;
                }
                if (b.declaredVars().isEmpty()) {
                    for (HirExpr s : b.statements()) {
                        checkOperandsInvariant(
                                s,
                                modified,
                                localGuardVars,
                                localBoundsGuardVars,
                                blockDefinedVars,
                                boundsDependent,
                                ok);
                    }
                    return;
                }
                Set<Integer> declared = new HashSet<>();
                for (HirVar v : b.declaredVars()) {
                    if (v.isCaptured()
                            || v.cell()
                            || localGuardVars.contains(v.id())
                            || localBoundsGuardVars.contains(v.id())) {
                        ok[0] = false;
                        return;
                    }
                    declared.add(v.id());
                }
                Set<Integer> innerDefined = new HashSet<>(blockDefinedVars);
                for (HirExpr s : b.statements()) {
                    if (!ok[0]) return;
                    if (s instanceof HirExpr.Def d) {
                        if (d.var() == null
                                || !declared.contains(d.var().id())
                                || innerDefined.contains(d.var().id())
                                || d.var().isCaptured()
                                || d.var().cell()) {
                            ok[0] = false;
                            return;
                        }
                        checkOperandsInvariant(
                                d.value(),
                                modified,
                                localGuardVars,
                                localBoundsGuardVars,
                                innerDefined,
                                boundsDependent,
                                ok);
                        innerDefined.add(d.var().id());
                    } else {
                        checkOperandsInvariant(
                                s,
                                modified,
                                localGuardVars,
                                localBoundsGuardVars,
                                innerDefined,
                                boundsDependent,
                                ok);
                    }
                }
            }
            case HirExpr.As a -> {
                if (a.targetDescriptor() != null || a.samTarget() != null) {
                    ok[0] = false;
                    return;
                }
                checkOperandsInvariant(
                        a.left(),
                        modified,
                        localGuardVars,
                        localBoundsGuardVars,
                        blockDefinedVars,
                        boundsDependent,
                        ok);
            }
            case HirExpr.TensorOp to -> {
                if (to.plan() != null
                        && (to.plan().kind() == TensorCallPlan.OpKind.OP_HOIST_CONTIG_FLOAT
                                || to.plan().kind() == TensorCallPlan.OpKind.META_DIM)) {
                    if (to.target() != null) {
                        checkOperandsInvariant(
                                to.target(),
                                modified,
                                localGuardVars,
                                localBoundsGuardVars,
                                blockDefinedVars,
                                boundsDependent,
                                ok);
                    }
                    for (HirExpr d : to.dims()) {
                        checkOperandsInvariant(
                                d,
                                modified,
                                localGuardVars,
                                localBoundsGuardVars,
                                blockDefinedVars,
                                boundsDependent,
                                ok);
                    }
                    for (HirExpr a : to.args()) {
                        checkOperandsInvariant(
                                a,
                                modified,
                                localGuardVars,
                                localBoundsGuardVars,
                                blockDefinedVars,
                                boundsDependent,
                                ok);
                    }
                } else {
                    ok[0] = false;
                }
            }
            default -> ok[0] = false;
        }
    }

    static void collectLoopBarriers(HirExpr expr, HirEffectAnalysis fx, List<IrEffect> barriers) {
        if (expr == null) {
            return;
        }
        IrEffect own = fx.shallowEffectOf(expr);
        if (own.kind() == IrEffect.Kind.WRITE || own.kind() == IrEffect.Kind.IMPURE) {
            barriers.add(own);
        }
        HirRewriter.rewriteChildren(
                expr,
                c -> {
                    collectLoopBarriers(c, fx, barriers);
                    return c;
                });
    }

    static void collectGuardTestedVarsInTree(
            HirExpr expr, Set<Integer> nullTypeOut, Set<Integer> boundsOut) {
        if (expr == null) {
            return;
        }
        switch (expr) {
            case HirExpr.If i -> collectGuardTestedVars(i.cond(), nullTypeOut, boundsOut);
            case HirExpr.Logic l -> collectGuardTestedVars(l.left(), nullTypeOut, boundsOut);
            case HirExpr.While w -> collectGuardTestedVars(w.cond(), nullTypeOut, boundsOut);
            case HirExpr.Match m -> {
                if (unwrapNarrow(m.scrutinee()) instanceof HirExpr.VarRead vr) {
                    nullTypeOut.add(vr.var().id());
                    boundsOut.add(vr.var().id());
                }
                for (HirExpr.MatchArm arm : m.arms()) {
                    if (arm.guard() != null) {
                        collectGuardTestedVars(arm.guard(), nullTypeOut, boundsOut);
                    }
                }
            }
            case HirExpr.Binary b -> {
                if ((b.op() == HirExpr.BinaryOp.FLOOR_DIV || b.op() == HirExpr.BinaryOp.MOD)
                        && !HirEffectAnalysis.isProvenNonZeroInteger(b.right())
                        && unwrapNarrow(b.right()) instanceof HirExpr.VarRead vr) {
                    boundsOut.add(vr.var().id());
                }
            }
            case HirExpr.ArrayCreate ac -> {
                if (ac.kind() == LoweringTargets.ArrayCreationKind.SIZE
                        && ac.args().size() == 1
                        && !HirEffectAnalysis.isProvenNonNegativeInt(ac.args().get(0))
                        && unwrapNarrow(ac.args().get(0)) instanceof HirExpr.VarRead vr) {
                    boundsOut.add(vr.var().id());
                }
            }
            case HirExpr.CoreMethodCall cm -> {
                if ("step".equals(cm.memberName())
                        && cm.args().size() == 1
                        && unwrapNarrow(cm.args().get(0)) instanceof HirExpr.VarRead vr) {
                    boundsOut.add(vr.var().id());
                }
            }
            case HirExpr.JavaMethodCall jm -> {
                if ("step".equals(jm.target().method().getName())
                        && jm.args().size() == 1
                        && unwrapNarrow(jm.args().get(0)) instanceof HirExpr.VarRead vr) {
                    boundsOut.add(vr.var().id());
                }
            }
            default -> {}
        }
        HirRewriter.rewriteChildren(
                expr,
                c -> {
                    collectGuardTestedVarsInTree(c, nullTypeOut, boundsOut);
                    return c;
                });
    }

    private static void collectGuardTestedVars(
            HirExpr cond, Set<Integer> nullTypeOut, Set<Integer> boundsOut) {
        HirExpr cur = HirRewriter.unwrapTransparent(cond);
        while (cur instanceof HirExpr.Unary u && u.op() == HirExpr.UnaryOp.NOT) {
            cur = HirRewriter.unwrapTransparent(u.operand());
        }
        if (cur instanceof HirExpr.Logic l) {
            collectGuardTestedVars(l.left(), nullTypeOut, boundsOut);
            collectGuardTestedVars(l.right(), nullTypeOut, boundsOut);
            return;
        }
        if (cur instanceof HirExpr.Binary b && b.op().isComparison()) {
            HirExpr l = unwrapNarrow(b.left());
            HirExpr r = unwrapNarrow(b.right());
            if ((b.op() == HirExpr.BinaryOp.EQ || b.op() == HirExpr.BinaryOp.NEQ)) {
                if (l instanceof HirExpr.VarRead vr
                        && r instanceof HirExpr.Const c
                        && c.value() == null) {
                    nullTypeOut.add(vr.var().id());
                } else if (r instanceof HirExpr.VarRead vr
                        && l instanceof HirExpr.Const c
                        && c.value() == null) {
                    nullTypeOut.add(vr.var().id());
                }
            }
            if (l instanceof HirExpr.VarRead vr) {
                boundsOut.add(vr.var().id());
            }
            if (r instanceof HirExpr.VarRead vr) {
                boundsOut.add(vr.var().id());
            }
            return;
        }
        if (cur instanceof HirExpr.Is isExpr) {
            HirExpr l = unwrapNarrow(isExpr.left());
            if (l instanceof HirExpr.VarRead vr) {
                nullTypeOut.add(vr.var().id());
            }
            return;
        }
        if (cur instanceof HirExpr.CoreMethodCall cm
                && "contains".equals(cm.memberName())
                && cm.args().size() == 1) {
            if (unwrapNarrow(cm.args().get(0)) instanceof HirExpr.VarRead vr) {
                boundsOut.add(vr.var().id());
            }
            return;
        }
        if (cur instanceof HirExpr.JavaMethodCall jm
                && jm.target().method().getName().startsWith("contains")
                && jm.args().size() == 1) {
            if (unwrapNarrow(jm.args().get(0)) instanceof HirExpr.VarRead vr) {
                boundsOut.add(vr.var().id());
            }
        }
    }

    static HirExpr unwrapNarrow(HirExpr expr) {
        HirExpr cur = HirRewriter.unwrapTransparent(expr);
        while (cur instanceof HirExpr.Narrow n) {
            cur = HirRewriter.unwrapTransparent(n.operand());
        }
        return cur;
    }

    private static PrimitiveKind effectiveKind(ExprMeta meta) {
        if (meta.wideningRank() < 0) {
            return meta.kind();
        }
        return switch (meta.wideningRank()) {
            case 1 -> PrimitiveKind.SHORT;
            case 2 -> PrimitiveKind.INT;
            case 3 -> PrimitiveKind.LONG;
            case 4 -> PrimitiveKind.FLOAT;
            case 5 -> PrimitiveKind.DOUBLE;
            default -> meta.kind();
        };
    }
}
