package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorCallPlan.OpKind;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.analysis.types.DimAlgebra;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.ir.hir.IrEffect;
import org.babblelang.opt.HirEffectAnalysis;
import org.babblelang.opt.HirRewriter;

/**
 * Counted-loop contiguous {@code float} tensor LICM hoisting helper ({@code BIP076-D5}, {@code
 * BIP076-I4}).
 *
 * <p>Inside any counted {@code for} loop ({@code f.countedRange() != null}) in a frame-scoped
 * function, detects loop-invariant 1-D and 2-D {@link OpKind#OP_GET} reads of {@code float}
 * tensors, hoists {@link OpKind#OP_HOIST_CONTIG_FLOAT} and {@link OpKind#META_DIM} bindings before
 * the loop, and rewrites the inner reads to {@link OpKind#OP_GET_HOISTED_FLOAT}.
 */
final class HirTensorLicmHelper {
    private static final String STRING = "Ljava/lang/String;";

    private HirTensorLicmHelper() {}

    record DimAlias(int tensorVarId, int axis) {}

    record FunctionTensorContext(
            Set<Integer> assignedVars,
            Map<Integer, DimAlias> dimAliases,
            Map<Integer, TensorShape> knownShapes) {
        static final FunctionTensorContext EMPTY =
                new FunctionTensorContext(Set.of(), Map.of(), Map.of());

        static FunctionTensorContext analyze(HirFunction fn) {
            if (fn == null || fn.namespaceScope()) {
                return EMPTY;
            }
            Set<Integer> assigned = new HashSet<>();
            for (HirExpr s : fn.body()) {
                collectAssignedVars(s, assigned);
            }
            Map<Integer, DimAlias> aliases = new HashMap<>();
            Map<Integer, TensorShape> shapes = new HashMap<>();
            for (HirExpr s : fn.body()) {
                collectDefs(s, assigned, aliases, shapes);
            }
            return new FunctionTensorContext(assigned, aliases, shapes);
        }

        private static void collectAssignedVars(HirExpr expr, Set<Integer> out) {
            if (expr == null) {
                return;
            }
            if (expr instanceof HirExpr.VarAssign a) {
                out.add(a.var().id());
            } else if (expr instanceof HirExpr.Def d && d.var() != null && d.var().cell()) {
                out.add(d.var().id());
            }
            expr.forEachChild(child -> collectAssignedVars(child, out));
        }

        private static void collectDefs(
                HirExpr expr,
                Set<Integer> assigned,
                Map<Integer, DimAlias> aliases,
                Map<Integer, TensorShape> shapes) {
            if (expr == null || expr instanceof HirExpr.Literally) {
                return;
            }
            if (expr instanceof HirExpr.Def d
                    && d.var() != null
                    && !d.var().cell()
                    && !assigned.contains(d.var().id())
                    && d.value() != null) {
                HirExpr rhs = HirLicmPass.unwrapNarrow(d.value());
                if (rhs instanceof HirExpr.Intrinsic in
                        && in.op() instanceof org.babblelang.ir.hir.HirIntrinsic.TensorOp to
                        && to.plan() != null) {
                    if (to.plan().kind() == OpKind.META_DIM
                            && to.plan().resolvedAxes() != null
                            && to.plan().resolvedAxes().length == 1
                            && to.plan().resolvedAxes()[0] >= 0
                            && HirLicmPass.unwrapNarrow(in.receiver())
                                    instanceof HirExpr.VarRead tvr
                            && !tvr.var().cell()
                            && !assigned.contains(tvr.var().id())) {
                        aliases.put(
                                d.var().id(),
                                new DimAlias(tvr.var().id(), to.plan().resolvedAxes()[0]));
                    } else if (to.plan().targetShape() != null) {
                        shapes.put(d.var().id(), to.plan().targetShape());
                    }
                }
            }
            expr.forEachChild(child -> collectDefs(child, assigned, aliases, shapes));
        }
    }

    private record HoistKey(Object targetKey, int arity) {}

    private record HoistedTensor(
            HirExpr targetRef, HirVar arrVar, HirVar dim0Var, HirVar dim1Var) {}

    /**
     * Rewrites loop-invariant 1-D and 2-D {@code float} {@link OpKind#OP_GET} operations inside a
     * counted {@code for} loop to {@link OpKind#OP_GET_HOISTED_FLOAT}, appending hoisted {@link
     * OpKind#OP_HOIST_CONTIG_FLOAT} and {@link OpKind#META_DIM} definitions into {@code
     * hoistedVars}/{@code hoistedDefs}.
     */
    static List<HirExpr> hoistContiguousTensorGets(
            HirExpr.For f,
            List<HirExpr> body,
            List<HirExpr.For> enclosingCountedFors,
            FunctionTensorContext fnCtx,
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
        if (f.countedRange() == null || body.isEmpty()) {
            return body;
        }
        Map<HoistKey, HoistedTensor> hoistedMap = new LinkedHashMap<>();
        boolean[] anyChanged = {false};
        List<HirExpr> out =
                HirRewriter.rewriteList(
                        body,
                        stmt ->
                                rewriteExpr(
                                        stmt,
                                        f,
                                        body,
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
                                        hoistedDefs,
                                        hoistedMap,
                                        anyChanged));
        return anyChanged[0] ? out : body;
    }

    private static HirExpr rewriteExpr(
            HirExpr expr,
            HirExpr.For currentFor,
            List<HirExpr> loopBody,
            List<HirExpr.For> enclosingCountedFors,
            FunctionTensorContext fnCtx,
            Set<Integer> modified,
            List<IrEffect> barriers,
            Set<Integer> localGuardVars,
            Set<Integer> localBoundsGuardVars,
            int ownerFnId,
            HirModule module,
            HirEffectAnalysis fx,
            int[] nextVarId,
            List<HirVar> hoistedVars,
            List<HirExpr> hoistedDefs,
            Map<HoistKey, HoistedTensor> hoistedMap,
            boolean[] anyChanged) {
        if (expr == null || expr instanceof HirExpr.Literally) {
            return expr; // BIP048-D5
        }
        HirExpr cur =
                HirRewriter.rewriteChildren(
                        expr,
                        child ->
                                rewriteExpr(
                                        child,
                                        currentFor,
                                        loopBody,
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
                                        hoistedDefs,
                                        hoistedMap,
                                        anyChanged));
        if (!(cur instanceof HirExpr.Intrinsic in
                        && in.op() instanceof org.babblelang.ir.hir.HirIntrinsic.TensorOp to)
                || to.plan() == null
                || to.plan().kind() != OpKind.OP_GET
                || in.meta().checkedType() != null
                || in.meta().kind() != PrimitiveKind.FLOAT
                || in.receiver() == null) {
            return cur;
        }
        List<HirExpr> callArgs = to.callArgs(in.args());
        int arity = callArgs.size();
        if (arity != 1 && arity != 2) {
            return cur;
        }
        TensorShape targetShape = to.plan().targetShape();
        if (targetShape == null || !targetShape.isFixedRank() || targetShape.fixedRank() != arity) {
            return cur;
        }
        HirExpr target = in.receiver();
        if (!HirLicmPass.isInvariantTensorExpr(
                target, modified, barriers, localGuardVars, localBoundsGuardVars, module, fx)) {
            return cur;
        }
        if (hasReuseBarrierInBody(loopBody, target)) {
            return cur;
        }

        HoistKey key = new HoistKey(targetKey(target), arity);
        HoistedTensor entry =
                hoistedMap.computeIfAbsent(
                        key,
                        ignored ->
                                emitHoistedDefs(
                                        target,
                                        targetShape,
                                        arity,
                                        in.meta().line(),
                                        fnCtx,
                                        ownerFnId,
                                        nextVarId,
                                        hoistedVars,
                                        hoistedDefs));

        int line = in.meta().line();
        int inBoundsMask =
                computeInBoundsMask(
                        currentFor,
                        enclosingCountedFors,
                        target,
                        targetShape,
                        callArgs,
                        fnCtx,
                        module,
                        fx);
        List<HirExpr> newArgs = new ArrayList<>(arity == 1 ? 3 : 5);
        newArgs.add(entry.targetRef);
        newArgs.addAll(callArgs);
        newArgs.add(new HirExpr.VarRead(entry.dim0Var, intReadMeta(line)));
        if (arity == 2) {
            newArgs.add(new HirExpr.VarRead(entry.dim1Var, intReadMeta(line)));
        }

        TensorCallPlan getPlan =
                new TensorCallPlan(
                        OpKind.OP_GET_HOISTED_FLOAT,
                        null,
                        "float",
                        null,
                        null,
                        new int[] {arity, inBoundsMask},
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false);
        anyChanged[0] = true;
        return HirExpr.Intrinsic.tensorOp(
                getPlan,
                new HirExpr.VarRead(entry.arrVar, objReadMeta(line)),
                List.of(),
                newArgs,
                false,
                in.meta());
    }

    private static HoistedTensor emitHoistedDefs(
            HirExpr target,
            TensorShape targetShape,
            int arity,
            int line,
            FunctionTensorContext fnCtx,
            int ownerFnId,
            int[] nextVarId,
            List<HirVar> hoistedVars,
            List<HirExpr> hoistedDefs) {
        HirExpr targetRef = target;
        if (!isCheapReusableTarget(target)) {
            HirVar valVar = newLicmVar(nextVarId, ownerFnId, PrimitiveKind.NONE);
            hoistedVars.add(valVar);
            hoistedDefs.add(
                    new HirExpr.Def(
                            valVar.name(),
                            new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1),
                            valVar,
                            target,
                            objDefMeta(line)));
            targetRef = new HirExpr.VarRead(valVar, objReadMeta(line));
        }

        TensorShape knownShape = targetShape;
        if (HirLicmPass.unwrapNarrow(target) instanceof HirExpr.VarRead tvr) {
            TensorShape defShape = fnCtx.knownShapes.get(tvr.var().id());
            if (defShape != null
                    && defShape.isFixedRank()
                    && defShape.fixedRank() == arity
                    && (knownShape == null || !defShape.hasDyn())) {
                knownShape = defShape;
            }
        }

        HirVar arrVar = newLicmVar(nextVarId, ownerFnId, PrimitiveKind.NONE);
        hoistedVars.add(arrVar);
        TensorCallPlan hoistPlan =
                new TensorCallPlan(
                        OpKind.OP_HOIST_CONTIG_FLOAT,
                        null,
                        "float",
                        null,
                        knownShape,
                        new int[] {arity},
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false);
        HirExpr hoistExpr =
                HirExpr.Intrinsic.tensorOp(
                        hoistPlan, targetRef, List.of(), List.of(), false, objReadMeta(line));
        hoistedDefs.add(
                new HirExpr.Def(
                        arrVar.name(),
                        new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1),
                        arrVar,
                        hoistExpr,
                        objDefMeta(line)));

        HirVar dim0Var =
                emitDimDef(
                        targetRef,
                        0,
                        knownShape,
                        line,
                        ownerFnId,
                        nextVarId,
                        hoistedVars,
                        hoistedDefs);
        HirVar dim1Var =
                arity == 2
                        ? emitDimDef(
                                targetRef,
                                1,
                                knownShape,
                                line,
                                ownerFnId,
                                nextVarId,
                                hoistedVars,
                                hoistedDefs)
                        : null;
        return new HoistedTensor(targetRef, arrVar, dim0Var, dim1Var);
    }

    private static HirVar emitDimDef(
            HirExpr targetRef,
            int axis,
            TensorShape knownShape,
            int line,
            int ownerFnId,
            int[] nextVarId,
            List<HirVar> hoistedVars,
            List<HirExpr> hoistedDefs) {
        HirVar dimVar = newLicmVar(nextVarId, ownerFnId, PrimitiveKind.INT);
        hoistedVars.add(dimVar);
        TensorCallPlan dimPlan =
                new TensorCallPlan(
                        OpKind.META_DIM,
                        null,
                        "float",
                        null,
                        knownShape,
                        new int[] {axis},
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false);
        HirExpr axConst =
                new HirExpr.Const(axis, ExprMeta.of(line, PrimitiveKind.INT, true, false));
        HirExpr dimExpr =
                HirExpr.Intrinsic.tensorOp(
                        dimPlan, targetRef, List.of(), List.of(axConst), false, intReadMeta(line));
        hoistedDefs.add(
                new HirExpr.Def(
                        dimVar.name(),
                        new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1),
                        dimVar,
                        dimExpr,
                        intDefMeta(line)));
        return dimVar;
    }

    private static int computeInBoundsMask(
            HirExpr.For currentFor,
            List<HirExpr.For> enclosingCountedFors,
            HirExpr target,
            TensorShape targetShape,
            List<HirExpr> idxArgs,
            FunctionTensorContext fnCtx,
            HirModule module,
            HirEffectAnalysis fx) {
        int mask = 0;
        for (int axis = 0; axis < idxArgs.size(); axis++) {
            if (isArgProvenInBounds(
                    idxArgs.get(axis),
                    axis,
                    target,
                    targetShape,
                    currentFor,
                    enclosingCountedFors,
                    fnCtx,
                    module,
                    fx)) {
                mask |= (1 << axis);
            }
        }
        return mask;
    }

    private static boolean isArgProvenInBounds(
            HirExpr idxExpr,
            int axis,
            HirExpr target,
            TensorShape targetShape,
            HirExpr.For currentFor,
            List<HirExpr.For> enclosingCountedFors,
            FunctionTensorContext fnCtx,
            HirModule module,
            HirEffectAnalysis fx) {
        TensorShape shape = targetShape;
        if (HirLicmPass.unwrapNarrow(target) instanceof HirExpr.VarRead tvr) {
            TensorShape defShape = fnCtx.knownShapes.get(tvr.var().id());
            if (defShape != null
                    && defShape.isFixedRank()
                    && (shape == null || !defShape.hasDyn())) {
                shape = defShape;
            }
        }
        if (shape != null && shape.isFixedRank() && axis < shape.fixedRank()) {
            ShapeItem.Axis ax = (ShapeItem.Axis) shape.items().get(axis);
            OptionalLong dimConst = DimAlgebra.tryConstEval(ax.dim());
            IntBounds bounds = HirEffectAnalysis.boundsOf(idxExpr);
            if (dimConst.isPresent()
                    && bounds != null
                    && bounds.isNonNegative()
                    && bounds.max() < dimConst.getAsLong()) {
                return true;
            }
        }
        if (!(HirLicmPass.unwrapNarrow(idxExpr) instanceof HirExpr.VarRead vr)) {
            return false;
        }
        int varId = vr.var().id();
        if (isLoopVarInDimRange(currentFor, varId, axis, target, fnCtx, module, fx, false)) {
            return true;
        }
        for (int i = enclosingCountedFors.size() - 1; i >= 0; i--) {
            HirExpr.For outer = enclosingCountedFors.get(i);
            if (isLoopVarInDimRange(outer, varId, axis, target, fnCtx, module, fx, true)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isLoopVarInDimRange(
            HirExpr.For lf,
            int varId,
            int axis,
            HirExpr target,
            FunctionTensorContext fnCtx,
            HirModule module,
            HirEffectAnalysis fx,
            boolean enclosingLoop) {
        if (lf == null
                || lf.countedRange() == null
                || lf.loopVar() == null
                || lf.loopVar().id() != varId
                || lf.loopVar().isCaptured()
                || lf.loopVar().cell()) {
            return false;
        }
        if (enclosingLoop && !isTargetInvariantInFor(lf, target, fnCtx, module, fx)) {
            return false;
        }
        if (isVarModifiedIn(lf.body(), varId)) {
            return false;
        }
        HirExpr.CountedRangeLoop cr = lf.countedRange();
        if (cr.elemKind() != PrimitiveKind.INT) {
            return false;
        }
        if (!isNonNegativeExpr(cr.start())) {
            return false;
        }
        if (cr.step() != null && !HirEffectAnalysis.isProvenPositiveInteger(cr.step())) {
            return false;
        }
        HirExpr endExpr = cr.end();
        if (cr.inclusive()) {
            HirExpr unwrappedEnd = HirLicmPass.unwrapNarrow(endExpr);
            if (unwrappedEnd instanceof HirExpr.Binary b
                    && b.op() == HirExpr.BinaryOp.SUB
                    && HirLicmPass.unwrapNarrow(b.right()) instanceof HirExpr.Const rc
                    && rc.value() instanceof Number n
                    && n.longValue() == 1L) {
                endExpr = b.left();
            } else {
                return false;
            }
        }
        return matchesTensorDim(endExpr, target, axis, lf, enclosingLoop, fnCtx, module, fx);
    }

    private static boolean matchesTensorDim(
            HirExpr expr,
            HirExpr target,
            int axis,
            HirExpr.For lf,
            boolean enclosingLoop,
            FunctionTensorContext fnCtx,
            HirModule module,
            HirEffectAnalysis fx) {
        HirExpr cur = HirLicmPass.unwrapNarrow(expr);
        if (cur instanceof HirExpr.Intrinsic in
                && in.op() instanceof org.babblelang.ir.hir.HirIntrinsic.TensorOp to
                && to.plan() != null
                && to.plan().kind() == OpKind.META_DIM
                && to.plan().resolvedAxes() != null
                && to.plan().resolvedAxes().length == 1
                && to.plan().resolvedAxes()[0] == axis) {
            if (!targetKey(in.receiver()).equals(targetKey(target))) {
                return false;
            }
            if (enclosingLoop && !isTargetInvariantInFor(lf, in.receiver(), fnCtx, module, fx)) {
                return false;
            }
            return true;
        }
        if (cur instanceof HirExpr.VarRead vr && !vr.var().cell()) {
            DimAlias da = fnCtx.dimAliases.get(vr.var().id());
            if (da != null
                    && da.axis() == axis
                    && HirLicmPass.unwrapNarrow(target) instanceof HirExpr.VarRead tvr
                    && tvr.var().id() == da.tensorVarId()
                    && !fnCtx.assignedVars.contains(tvr.var().id())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isTargetInvariantInFor(
            HirExpr.For lf,
            HirExpr target,
            FunctionTensorContext fnCtx,
            HirModule module,
            HirEffectAnalysis fx) {
        if (HirLicmPass.unwrapNarrow(target) instanceof HirExpr.VarRead tvr
                && (tvr.var().cell() || fnCtx.assignedVars.contains(tvr.var().id()))) {
            return false;
        }
        if (hasReuseBarrierInBody(lf.body(), target)) {
            return false;
        }
        Set<Integer> outerModified = new HashSet<>();
        if (lf.loopVar() != null) {
            outerModified.add(lf.loopVar().id());
        }
        for (HirVar v : lf.bodyDeclaredVars()) {
            outerModified.add(v.id());
        }
        if (lf.iterable() != null) {
            HirEffectAnalysis.collectModifiedVars(lf.iterable(), outerModified);
        }
        if (lf.countedRange() != null) {
            HirEffectAnalysis.collectModifiedVars(lf.countedRange().start(), outerModified);
            HirEffectAnalysis.collectModifiedVars(lf.countedRange().end(), outerModified);
            HirEffectAnalysis.collectModifiedVars(lf.countedRange().step(), outerModified);
        }
        for (HirExpr s : lf.body()) {
            HirEffectAnalysis.collectModifiedVars(s, outerModified);
        }
        List<IrEffect> outerBarriers = new ArrayList<>();
        if (lf.iterable() != null) {
            HirLicmPass.collectLoopBarriers(lf.iterable(), fx, outerBarriers);
        }
        if (lf.countedRange() != null) {
            HirLicmPass.collectLoopBarriers(lf.countedRange().start(), fx, outerBarriers);
            HirLicmPass.collectLoopBarriers(lf.countedRange().end(), fx, outerBarriers);
            HirLicmPass.collectLoopBarriers(lf.countedRange().step(), fx, outerBarriers);
        }
        for (HirExpr s : lf.body()) {
            HirLicmPass.collectLoopBarriers(s, fx, outerBarriers);
        }
        Set<Integer> outerNullGuards = new HashSet<>();
        Set<Integer> outerBoundsGuards = new HashSet<>();
        if (lf.countedRange() != null) {
            collectGuardTestedVarsInTree(
                    lf.countedRange().start(), outerNullGuards, outerBoundsGuards);
            collectGuardTestedVarsInTree(
                    lf.countedRange().end(), outerNullGuards, outerBoundsGuards);
            collectGuardTestedVarsInTree(
                    lf.countedRange().step(), outerNullGuards, outerBoundsGuards);
        }
        for (HirExpr s : lf.body()) {
            collectGuardTestedVarsInTree(s, outerNullGuards, outerBoundsGuards);
        }
        return HirLicmPass.isInvariantTensorExpr(
                target,
                outerModified,
                outerBarriers,
                outerNullGuards,
                outerBoundsGuards,
                module,
                fx);
    }

    private static boolean isNonNegativeExpr(HirExpr expr) {
        if (HirEffectAnalysis.isProvenNonNegativeInt(expr)) {
            return true;
        }
        HirExpr cur = HirLicmPass.unwrapNarrow(expr);
        return cur instanceof HirExpr.Const c
                && c.value() instanceof Number n
                && n.longValue() >= 0L;
    }

    private static boolean isVarModifiedIn(List<HirExpr> stmts, int varId) {
        boolean[] found = {false};
        for (HirExpr s : stmts) {
            scanVarModified(s, varId, found);
            if (found[0]) {
                return true;
            }
        }
        return false;
    }

    private static void scanVarModified(HirExpr expr, int varId, boolean[] found) {
        if (expr == null || found[0]) {
            return;
        }
        if (expr instanceof HirExpr.VarAssign a && a.var().id() == varId) {
            found[0] = true;
            return;
        }
        expr.forEachChild(child -> scanVarModified(child, varId, found));
    }

    private static boolean hasReuseBarrierInBody(List<HirExpr> stmts, HirExpr target) {
        int targetVarId =
                HirLicmPass.unwrapNarrow(target) instanceof HirExpr.VarRead vr ? vr.var().id() : -1;
        boolean[] found = {false};
        for (HirExpr s : stmts) {
            scanReuseBarrier(s, targetVarId, found);
            if (found[0]) {
                return true;
            }
        }
        return false;
    }

    private static void scanReuseBarrier(HirExpr expr, int targetVarId, boolean[] found) {
        if (expr == null || found[0] || expr instanceof HirExpr.Literally) {
            return;
        }
        if (expr instanceof HirExpr.Intrinsic in
                && in.op() instanceof org.babblelang.ir.hir.HirIntrinsic.TensorOp to) {
            if (to.reuseFirstUnique()
                    && (targetVarId < 0 || mentionsVar(in.receiver(), targetVarId))) {
                found[0] = true;
                return;
            }
            List<HirExpr> callArgs = to.callArgs(in.args());
            if (to.plan() != null
                    && org.babblelang.analysis.model.TensorCallPlan.hasDetailFlag(
                            to.plan().opDetail(), "reuseB")
                    && !callArgs.isEmpty()
                    && (targetVarId < 0 || mentionsVar(callArgs.get(0), targetVarId))) {
                found[0] = true;
                return;
            }
        } else if (expr instanceof HirExpr.TensorFusedKernel fk && fk.reuseFirstUnique()) {
            if (targetVarId < 0
                    || (!fk.inputs().isEmpty() && mentionsVar(fk.inputs().get(0), targetVarId))) {
                found[0] = true;
                return;
            }
        }
        expr.forEachChild(child -> scanReuseBarrier(child, targetVarId, found));
    }

    private static boolean mentionsVar(HirExpr expr, int varId) {
        if (expr == null) {
            return false;
        }
        if (expr instanceof HirExpr.VarRead vr && vr.var().id() == varId) {
            return true;
        }
        boolean[] found = {false};
        expr.forEachChild(child -> {
            if (!found[0] && mentionsVar(child, varId)) {
                found[0] = true;
            }
        });
        return found[0];
    }

    private static boolean isCheapReusableTarget(HirExpr target) {
        HirExpr cur = HirLicmPass.unwrapNarrow(target);
        if (cur instanceof HirExpr.VarRead || cur instanceof HirExpr.NameRead) {
            return true;
        }
        if (cur instanceof HirExpr.FieldGet fg) {
            if (fg.target() instanceof HirFieldTarget.ModuleExport me) {
                return me.target().definitelyInitialized();
            }
            if (fg.target() instanceof HirFieldTarget.ThisField) {
                HirExpr recv = HirLicmPass.unwrapNarrow(fg.receiver());
                return recv instanceof HirExpr.VarRead || recv instanceof HirExpr.ThisRef;
            }
        }
        return false;
    }

    private static Object targetKey(HirExpr target) {
        HirExpr cur = HirLicmPass.unwrapNarrow(target);
        if (cur instanceof HirExpr.VarRead vr) {
            return "var#" + vr.var().id();
        }
        return cur;
    }

    private static HirVar newLicmVar(int[] nextVarId, int ownerFnId, PrimitiveKind kind) {
        int id = nextVarId[0]++;
        return new HirVar(
                id,
                "$licm" + id,
                VariableKind.DEFINITION,
                ownerFnId,
                kind,
                false,
                true,
                false,
                true);
    }

    private static ExprMeta objDefMeta(int line) {
        return new ExprMeta(
                line,
                PrimitiveKind.NONE,
                -1,
                null,
                EffectSet.EMPTY,
                false,
                false,
                false,
                false,
                null,
                false,
                false);
    }

    private static ExprMeta objReadMeta(int line) {
        return ExprMeta.of(line, PrimitiveKind.NONE);
    }

    private static ExprMeta intDefMeta(int line) {
        return new ExprMeta(
                line,
                PrimitiveKind.INT,
                -1,
                null,
                EffectSet.EMPTY,
                true,
                false,
                false,
                false,
                null,
                true,
                false);
    }

    private static ExprMeta intReadMeta(int line) {
        return ExprMeta.of(line, PrimitiveKind.INT, true, false);
    }

    /**
     * Collects single-assignment, non-cell local {@link HirExpr.Def} initializers in {@code stmts}
     * so {@link HirLicmPass} resolves CSE-hoisted boolean conditions (such as {@code def $cse0 =
     * (each != null)}) back to the underlying narrowed variables.
     */
    static Map<Integer, HirExpr> collectSingleDefs(List<HirExpr> stmts) {
        Map<Integer, HirExpr> defs = new HashMap<>();
        Set<Integer> multiOrReassigned = new HashSet<>();
        for (HirExpr s : stmts) {
            scanSingleDefs(s, defs, multiOrReassigned);
        }
        return defs;
    }

    private static void scanSingleDefs(
            HirExpr expr, Map<Integer, HirExpr> defs, Set<Integer> multiOrReassigned) {
        if (expr == null) {
            return;
        }
        if (expr instanceof HirExpr.Def d && d.var() != null) {
            int id = d.var().id();
            if (d.var().cell() || d.value() == null || multiOrReassigned.contains(id)) {
                defs.remove(id);
            } else if (defs.containsKey(id)) {
                defs.remove(id);
                multiOrReassigned.add(id);
            } else {
                defs.put(id, d.value());
            }
        } else if (expr instanceof HirExpr.VarAssign a) {
            int id = a.var().id();
            defs.remove(id);
            multiOrReassigned.add(id);
        }
        expr.forEachChild(c -> scanSingleDefs(c, defs, multiOrReassigned));
    }

    static boolean containsControlExit(HirExpr expr) {
        if (expr == null) {
            return false;
        }
        if (expr instanceof HirExpr.Return
                || expr instanceof HirExpr.Break
                || expr instanceof HirExpr.Continue
                || expr instanceof HirExpr.Throw) {
            return true;
        }
        boolean[] found = {false};
        expr.forEachChild(c -> {
            if (!found[0] && containsControlExit(c)) {
                found[0] = true;
            }
        });
        return found[0];
    }

    static boolean containsNonTrivialNarrow(HirExpr expr) {
        if (expr == null) {
            return false;
        }
        if (expr instanceof HirExpr.Annotation a
                && a.op() instanceof org.babblelang.ir.hir.AnnotationOp.Narrow n
                && (n.narrowKind() == HirExpr.NarrowKind.BOUNDS
                        || n.narrowKind() == HirExpr.NarrowKind.IS_TYPE
                        || !HirEffectAnalysis.isNonNull(a.operand()))) {
            return true;
        }
        boolean[] found = {false};
        expr.forEachChild(c -> {
            if (!found[0] && containsNonTrivialNarrow(c)) {
                found[0] = true;
            }
        });
        return found[0];
    }

    /**
     * Whether {@code expr} uses the value of a field as a narrower type than the field has, which
     * only a type test makes safe: {@code e.callee.name} after {@code e.callee is Ident}. No {@link
     * AnnotationOp.Narrow} marks such a read.
     */
    static boolean readsNarrowedField(HirExpr expr, HirModule module) {
        if (expr == null) {
            return false;
        }
        if (narrowedReceiver(expr, module) != null) {
            return true;
        }
        boolean[] found = {false};
        expr.forEachChild(c -> found[0] = found[0] || readsNarrowedField(c, module));
        return found[0];
    }

    /** The receiver of {@code expr} if {@code expr} narrows it, else null. */
    static HirExpr narrowedReceiver(HirExpr expr, HirModule module) {
        return switch (expr) {
            case HirExpr.FieldGet g when needsCast(g.receiver(), ownerOf(g, module)) ->
                    g.receiver();
            case HirExpr.Call c when needsCast(c.receiver(), null) -> c.receiver();
            case HirExpr.Intrinsic in when needsCast(in.receiver(), null) -> in.receiver();
            default -> null;
        };
    }

    /** The descriptor of the class that has the field which {@code g} reads, if it is known. */
    private static String ownerOf(HirExpr.FieldGet g, HirModule module) {
        return switch (g.target()) {
            case HirFieldTarget.ThisField f when f.externalClassJvmName() != null ->
                    "L" + f.externalClassJvmName() + ";";
            case HirFieldTarget.ThisField f when module.classes().get(f.classId()) != null ->
                    "L" + module.classes().get(f.classId()).jvmName() + ";";
            case HirFieldTarget.JavaField f ->
                    f.target().field().getDeclaringClass().descriptorString();
            default -> null;
        };
    }

    /**
     * Whether {@code receiver} is a field whose declared type is not {@code wanted}, or may be a
     * wider one when {@code wanted} is not known.
     */
    private static boolean needsCast(HirExpr receiver, String wanted) {
        if (!(receiver instanceof HirExpr.FieldGet g)) {
            return false;
        }
        String declared =
                switch (g.target()) {
                    case HirFieldTarget.ThisField f -> f.fieldNominalDescriptor();
                    case HirFieldTarget.JavaField f ->
                            f.target().field().getType().descriptorString();
                    default -> wanted;
                };
        return wanted != null
                ? !wanted.equals(declared)
                : declared != null && declared.startsWith("L") && !declared.equals(STRING);
    }

    static void collectGuardTestedVarsInTree(
            HirExpr expr, Set<Integer> nullTypeOut, Set<Integer> boundsOut) {
        collectGuardTestedVarsInTree(expr, Map.of(), nullTypeOut, boundsOut);
    }

    static void collectGuardTestedVarsInTree(
            HirExpr expr,
            Map<Integer, HirExpr> singleDefs,
            Set<Integer> nullTypeOut,
            Set<Integer> boundsOut) {
        if (expr == null) {
            return;
        }
        switch (expr) {
            case HirExpr.If i ->
                    collectGuardTestedVars(i.cond(), singleDefs, nullTypeOut, boundsOut, 0);
            case HirExpr.Logic l ->
                    collectGuardTestedVars(l.left(), singleDefs, nullTypeOut, boundsOut, 0);
            case HirExpr.While w ->
                    collectGuardTestedVars(w.cond(), singleDefs, nullTypeOut, boundsOut, 0);
            case HirExpr.Match m -> {
                if (HirLicmPass.unwrapNarrow(m.scrutinee()) instanceof HirExpr.VarRead vr) {
                    nullTypeOut.add(vr.var().id());
                    boundsOut.add(vr.var().id());
                }
                for (HirExpr.MatchArm arm : m.arms()) {
                    if (arm.guard() != null) {
                        collectGuardTestedVars(arm.guard(), singleDefs, nullTypeOut, boundsOut, 0);
                    }
                }
            }
            case HirExpr.Binary b -> {
                if ((b.op() == HirExpr.BinaryOp.FLOOR_DIV || b.op() == HirExpr.BinaryOp.MOD)
                        && !HirEffectAnalysis.isProvenNonZeroInteger(b.right())
                        && HirLicmPass.unwrapNarrow(b.right()) instanceof HirExpr.VarRead vr) {
                    boundsOut.add(vr.var().id());
                }
            }
            case HirExpr.Intrinsic in
                    when in.op() instanceof org.babblelang.ir.hir.HirIntrinsic.ArrayCreate ac -> {
                if (ac.kind() == LoweringTargets.ArrayCreationKind.SIZE
                        && in.args().size() == 1
                        && !HirEffectAnalysis.isProvenNonNegativeInt(in.args().get(0))
                        && HirLicmPass.unwrapNarrow(in.args().get(0))
                                instanceof HirExpr.VarRead vr) {
                    boundsOut.add(vr.var().id());
                }
            }
            case HirExpr.Call c -> {
                boolean isStep =
                        c.args().size() == 1
                                && switch (c.target()) {
                                    case HirCallTarget.CoreMethod cm ->
                                            "step".equals(cm.memberName());
                                    case HirCallTarget.JavaMethod jm ->
                                            "step".equals(jm.target().method().getName());
                                    default -> false;
                                };
                if (isStep
                        && HirLicmPass.unwrapNarrow(c.argExpr(0)) instanceof HirExpr.VarRead vr) {
                    boundsOut.add(vr.var().id());
                }
            }
            default -> {}
        }
        expr.forEachChild(c -> collectGuardTestedVarsInTree(c, singleDefs, nullTypeOut, boundsOut));
    }

    private static void collectGuardTestedVars(
            HirExpr cond,
            Map<Integer, HirExpr> singleDefs,
            Set<Integer> nullTypeOut,
            Set<Integer> boundsOut,
            int depth) {
        HirExpr cur = HirRewriter.unwrapTransparent(cond);
        while (cur instanceof HirExpr.Unary u && u.op() == HirExpr.UnaryOp.NOT) {
            cur = HirRewriter.unwrapTransparent(u.operand());
        }
        if (depth < 8 && cur instanceof HirExpr.VarRead vr) {
            HirExpr defVal = singleDefs.get(vr.var().id());
            if (defVal != null) {
                collectGuardTestedVars(defVal, singleDefs, nullTypeOut, boundsOut, depth + 1);
            }
            return;
        }
        if (cur instanceof HirExpr.Logic l) {
            collectGuardTestedVars(l.left(), singleDefs, nullTypeOut, boundsOut, depth + 1);
            collectGuardTestedVars(l.right(), singleDefs, nullTypeOut, boundsOut, depth + 1);
            return;
        }
        if (cur instanceof HirExpr.Binary b && b.op().isComparison()) {
            HirExpr l = HirLicmPass.unwrapNarrow(b.left());
            HirExpr r = HirLicmPass.unwrapNarrow(b.right());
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
            recordBoundsOperand(l, singleDefs, boundsOut);
            recordBoundsOperand(r, singleDefs, boundsOut);
            return;
        }
        if (cur instanceof HirExpr.Is isExpr) {
            HirExpr l = HirLicmPass.unwrapNarrow(isExpr.left());
            if (l instanceof HirExpr.VarRead vr) {
                nullTypeOut.add(vr.var().id());
            }
            return;
        }
        if (cur instanceof HirExpr.Call c && c.args().isEmpty() && c.receiver() != null) {
            boolean isEmptyCall =
                    switch (c.target()) {
                        case HirCallTarget.CoreMethod cm -> "isEmpty".equals(cm.memberName());
                        case HirCallTarget.JavaMethod jm ->
                                "isEmpty".equals(jm.target().method().getName());
                        default -> false;
                    };
            if (isEmptyCall
                    && HirLicmPass.unwrapNarrow(c.receiver()) instanceof HirExpr.VarRead vr) {
                boundsOut.add(vr.var().id());
            }
            return;
        }
        if (cur instanceof HirExpr.Call c && c.args().size() == 1) {
            boolean isContains =
                    switch (c.target()) {
                        case HirCallTarget.CoreMethod cm -> "contains".equals(cm.memberName());
                        case HirCallTarget.JavaMethod jm ->
                                jm.target().method().getName().startsWith("contains");
                        default -> false;
                    };
            if (isContains
                    && HirLicmPass.unwrapNarrow(c.argExpr(0)) instanceof HirExpr.VarRead vr) {
                boundsOut.add(vr.var().id());
            }
        }
    }

    private static void recordBoundsOperand(
            HirExpr operand, Map<Integer, HirExpr> singleDefs, Set<Integer> boundsOut) {
        if (operand instanceof HirExpr.VarRead vr) {
            boundsOut.add(vr.var().id());
            HirExpr defVal = singleDefs.get(vr.var().id());
            if (defVal != null) {
                Integer arrId = HirRangeBounds.detectArraySizeExpr(defVal, Map.of());
                if (arrId != null) {
                    boundsOut.add(arrId);
                }
            }
        } else {
            Integer arrId = HirRangeBounds.detectArraySizeExpr(operand, Map.of());
            if (arrId != null) {
                boundsOut.add(arrId);
            }
        }
    }
}
