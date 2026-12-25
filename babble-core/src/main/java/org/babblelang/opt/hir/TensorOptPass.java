package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import org.babblelang.analysis.DimAlgebra;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorCallPlan.OpKind;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.ir.egraph.TensorInfo;
import org.babblelang.ir.egraph.TensorSymbolicShape;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.opt.HirPass;
import org.babblelang.opt.HirPurity;
import org.babblelang.opt.HirRewriter;
import org.babblelang.opt.PassContext;

/**
 * {@code BIP033-I5} &amp; {@code BIP076-I3} HIR tensor optimization pass:
 *
 * <ol>
 *   <li><b>{@code -O1} &amp; {@code -O2} view, metadata, and elementwise fusion</b>: cancels {@code
 *       transpose(transpose)}, composes {@code permute(permute)}, collapses {@code
 *       reshape(reshape)}, eliminates {@code relabel}, no-op {@code cast}, redundant {@code
 *       contiguous()}, static {@code rank()}/{@code size()}/{@code dim(i)}/{@code dtype()},
 *       redundant {@code as tensor of (...)}, and fuses elementwise chains into {@link
 *       HirExpr.TensorFusedKernel}.
 *   <li><b>{@code -O2} E-graph tensor algebra &amp; normalization/softmax fusion</b>: runs {@link
 *       HirTensorLifter} → {@link EGraph#saturate} ({@link TensorRules#allRules()}, {@value
 *       #TENSOR_MAX_ITERS} iters, {@value #TENSOR_MAX_NODES} e-nodes) → {@link EGraph#extractDag} →
 *       {@link HirTensorLowerer} only on blocks/expressions containing {@link HirExpr.TensorOp}.
 *   <li><b>{@code -O2} Sibling {@code MATMUL_MULTI} fusion</b>: coalesces straight-line {@code
 *       w_i.matmul(x)} projections sharing {@code VarRead(x)} and {@code accumDtypeName} into a
 *       single {@link OpKind#OP_MATMUL_MULTI} + {@link OpKind#OP_MATMUL_MULTI_GET} dispatch.
 * </ol>
 */
public final class TensorOptPass implements HirPass {
    public static final int TENSOR_MAX_ITERS = 8;
    public static final int TENSOR_MAX_NODES =
            org.babblelang.ir.egraph.TensorRules.DEFAULT_MAX_NODES;

    @Override
    public String name() {
        return "TensorOpt";
    }

    @Override
    public Result run(HirModule module, PassContext context) {
        boolean isO2 = context.optLevel() >= 2;
        int[] nextVarId = {module.nextVarId()};
        int[] rewrites = {0};
        HirModule updated =
                HirRewriter.rewriteModule(
                        module,
                        (ownerId, fnId, stmts) -> {
                            HirFunction fn = fnId >= 0 ? module.function(fnId) : null;
                            return rewriteStatements(
                                    module, fn, ownerId, stmts, isO2, nextVarId, rewrites);
                        },
                        e -> optStandaloneExpr(e, module, null, -1, isO2, nextVarId, rewrites),
                        () -> nextVarId[0]);
        return updated == module || rewrites[0] == 0
                ? Result.unchanged(module)
                : new Result(updated, rewrites[0]);
    }

    private List<HirExpr> rewriteStatements(
            HirModule module,
            HirFunction fn,
            int ownerId,
            List<HirExpr> stmts,
            boolean isO2,
            int[] nextVarId,
            int[] rewrites) {
        if (stmts.isEmpty()) {
            return stmts;
        }
        // 1. Recursively rewrite nested blocks/control-flow first
        List<HirExpr> rec = null;
        for (int i = 0; i < stmts.size(); i++) {
            HirExpr old = stmts.get(i);
            HirExpr nw = rewriteNestedExpr(old, module, fn, ownerId, isO2, nextVarId, rewrites);
            if (nw != old) {
                if (rec == null) {
                    rec = new ArrayList<>(stmts);
                }
                rec.set(i, nw);
            }
        }
        List<HirExpr> current = rec != null ? rec : stmts;

        // Fast skip when no TensorOp exists in this statement list
        if (!containsAnyTensorOp(current)) {
            return current;
        }

        // 2. -O2 E-graph tensor rewrite pass on segments + standalone tensor expressions
        if (isO2) {
            current =
                    TensorO2Optimizer.runEGraphOnStatements(
                            current, module, fn, ownerId, nextVarId, rewrites);
        }

        // 3. Direct view/metadata algebra + elementwise TensorFusedKernel fusion (incl. CLAMP &
        // single-block dead-after-consumer multi-use def DAGs, BIP090-I2)
        Map<Integer, TensorInfo> varInfos =
                HirTensorInfoInference.collectFunctionVarInfos(fn, module);
        List<HirExpr> afterDirect =
                HirRewriter.rewriteList(current, s -> optExpr(s, module, varInfos, rewrites));
        if (fn != null) {
            afterDirect = fuseMultiUseDefs(afterDirect, module, rewrites);
        }

        // 4. -O2 Post-extraction dual-output residual+norm & sibling MATMUL_MULTI fusion
        if (isO2) {
            afterDirect =
                    TensorO2Optimizer.fuseResidualNorms(
                            afterDirect, module, fn, ownerId, nextVarId, rewrites);
            afterDirect =
                    TensorO2Optimizer.fuseSiblingMatmuls(
                            afterDirect, module, ownerId, nextVarId, rewrites);
        }
        return afterDirect;
    }

    private HirExpr rewriteNestedExpr(
            HirExpr expr,
            HirModule module,
            HirFunction fn,
            int ownerId,
            boolean isO2,
            int[] nextVarId,
            int[] rewrites) {
        if (expr == null || expr instanceof HirExpr.Literally) {
            return expr; // BIP048-D5
        }
        if (expr instanceof HirExpr.Block b) {
            List<HirExpr> nb =
                    rewriteStatements(
                            module, fn, ownerId, b.statements(), isO2, nextVarId, rewrites);
            return nb == b.statements()
                    ? b
                    : new HirExpr.Block(
                            nb,
                            b.opensNamespaceScope(),
                            b.declaredNames(),
                            b.declaredVars(),
                            b.innerWideningRank(),
                            b.meta());
        }
        if (expr instanceof HirExpr.For f) {
            HirExpr iter =
                    rewriteNestedExpr(f.iterable(), module, fn, ownerId, isO2, nextVarId, rewrites);
            HirExpr.CountedRangeLoop cr = f.countedRange();
            if (cr != null) {
                HirExpr s =
                        rewriteNestedExpr(
                                cr.start(), module, fn, ownerId, isO2, nextVarId, rewrites);
                HirExpr e =
                        rewriteNestedExpr(cr.end(), module, fn, ownerId, isO2, nextVarId, rewrites);
                HirExpr st =
                        rewriteNestedExpr(
                                cr.step(), module, fn, ownerId, isO2, nextVarId, rewrites);
                if (s != cr.start() || e != cr.end() || st != cr.step()) {
                    cr =
                            new HirExpr.CountedRangeLoop(
                                    s, e, st, cr.inclusive(), cr.descending(), cr.elemKind());
                }
            }
            List<HirExpr> nb =
                    rewriteStatements(module, fn, ownerId, f.body(), isO2, nextVarId, rewrites);
            return (iter == f.iterable() && cr == f.countedRange() && nb == f.body())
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
        }
        if (expr instanceof HirExpr.Try t) {
            List<HirExpr> tb =
                    rewriteStatements(module, fn, ownerId, t.tryBody(), isO2, nextVarId, rewrites);
            List<HirExpr.HirCatch> nc = null;
            for (int i = 0; i < t.catches().size(); i++) {
                HirExpr.HirCatch cc = t.catches().get(i);
                List<HirExpr> cb =
                        rewriteStatements(
                                module, fn, ownerId, cc.body(), isO2, nextVarId, rewrites);
                if (cb != cc.body()) {
                    if (nc == null) nc = new ArrayList<>(t.catches());
                    nc.set(
                            i,
                            new HirExpr.HirCatch(
                                    cc.var(),
                                    cc.target(),
                                    cb,
                                    cc.declaredVars(),
                                    cc.opensNamespaceScope(),
                                    cc.declaredNames(),
                                    cc.wideningRank(),
                                    cc.line()));
                }
            }
            List<HirExpr> fb =
                    rewriteStatements(
                            module, fn, ownerId, t.finallyBody(), isO2, nextVarId, rewrites);
            if (tb == t.tryBody() && nc == null && fb == t.finallyBody()) {
                return t;
            }
            return new HirExpr.Try(
                    tb,
                    t.tryDeclaredVars(),
                    t.tryOpensNamespaceScope(),
                    t.tryDeclaredNames(),
                    t.tryWideningRank(),
                    nc != null ? nc : t.catches(),
                    fb,
                    t.finallyDeclaredVars(),
                    t.finallyOpensNamespaceScope(),
                    t.finallyDeclaredNames(),
                    t.finallyNothrow(),
                    t.hasFinally(),
                    t.meta());
        }
        return HirRewriter.rewriteChildren(
                expr, c -> rewriteNestedExpr(c, module, fn, ownerId, isO2, nextVarId, rewrites));
    }

    private HirExpr optStandaloneExpr(
            HirExpr expr,
            HirModule module,
            HirFunction fn,
            int ownerId,
            boolean isO2,
            int[] nextVarId,
            int[] rewrites) {
        HirExpr cur = expr;
        if (isO2 && containsAnyTensorOp(List.of(cur))) {
            HirTensorLifter lifter = new HirTensorLifter(module, fn);
            cur = TensorO2Optimizer.optEGraphInsideExpr(cur, lifter, ownerId, nextVarId, rewrites);
        }
        Map<Integer, TensorInfo> varInfos =
                HirTensorInfoInference.collectFunctionVarInfos(fn, module);
        return optExpr(cur, module, varInfos, rewrites);
    }

    // ---------------------------------------------------------------- -O1/-O2 direct expression
    // optimization

    private HirExpr optExpr(
            HirExpr expr, HirModule module, Map<Integer, TensorInfo> varInfos, int[] rewrites) {
        if (expr instanceof HirExpr.Literally
                || expr instanceof HirExpr.Block
                || expr instanceof HirExpr.For
                || expr instanceof HirExpr.Try) {
            return expr; // BIP048-D5 & avoid re-traversing already-processed child statement blocks
        }
        HirExpr cur =
                HirRewriter.rewriteChildren(expr, c -> optExpr(c, module, varInfos, rewrites));

        // 1. Static shape-check elimination on `x as tensor of (...)`
        if (cur instanceof HirExpr.As a
                && a.targetDescriptor() != null
                && a.targetDescriptor().startsWith("tensor|")) {
            if (staticallySatisfiesTensorDesc(a.left(), a.targetDescriptor())) {
                rewrites[0]++;
                return a.left();
            }
            return cur;
        }

        if (!(cur instanceof HirExpr.TensorOp op)) {
            return cur;
        }
        TensorCallPlan plan = op.plan();

        // 2. Algebraic view & metadata simplifications
        HirExpr simplified = simplifyTensorOp(op, plan, module, varInfos, rewrites);
        if (simplified != op) {
            return simplified;
        }

        // 3. Elementwise kernel fusion
        HirExpr fused = tryFuse(op, rewrites);
        if (fused != op) {
            return fused;
        }
        return op;
    }

    private HirExpr simplifyTensorOp(
            HirExpr.TensorOp op,
            TensorCallPlan plan,
            HirModule module,
            Map<Integer, TensorInfo> varInfos,
            int[] rewrites) {
        switch (plan.kind()) {
            case VIEW_RELABEL -> {
                if (op.target() != null) {
                    rewrites[0]++;
                    return op.target();
                }
            }
            case VIEW_TRANSPOSE -> {
                if (op.target() instanceof HirExpr.TensorOp inner
                        && inner.plan().kind() == OpKind.VIEW_TRANSPOSE) {
                    int[] o = plan.resolvedAxes();
                    int[] i = inner.plan().resolvedAxes();
                    if (o != null
                            && i != null
                            && o.length == 2
                            && i.length == 2
                            && ((o[0] == i[0] && o[1] == i[1]) || (o[0] == i[1] && o[1] == i[0]))) {
                        rewrites[0]++;
                        return inner.target();
                    }
                }
            }
            case VIEW_PERMUTE -> {
                int[] p2 = plan.resolvedAxes();
                if (p2 != null && isIdentityPerm(p2)) {
                    rewrites[0]++;
                    return op.target();
                }
                if (p2 != null
                        && op.target() instanceof HirExpr.TensorOp inner
                        && inner.plan().kind() == OpKind.VIEW_PERMUTE
                        && inner.plan().resolvedAxes() != null
                        && inner.plan().resolvedAxes().length == p2.length) {
                    int[] p1 = inner.plan().resolvedAxes();
                    int[] composed = new int[p2.length];
                    boolean valid = true;
                    for (int k = 0; k < p2.length; k++) {
                        int idx = p2[k] < 0 ? p2[k] + p1.length : p2[k];
                        if (idx < 0 || idx >= p1.length) {
                            valid = false;
                            break;
                        }
                        composed[k] = p1[idx] < 0 ? p1[idx] + p1.length : p1[idx];
                    }
                    if (valid) {
                        rewrites[0]++;
                        if (isIdentityPerm(composed)) {
                            return inner.target();
                        }
                        TensorCallPlan merged =
                                new TensorCallPlan(
                                        OpKind.VIEW_PERMUTE,
                                        plan.opDetail(),
                                        plan.dtypeName(),
                                        plan.accumDtypeName(),
                                        plan.targetShape(),
                                        composed,
                                        null,
                                        null,
                                        false,
                                        true,
                                        false,
                                        false,
                                        false,
                                        false);
                        return new HirExpr.TensorOp(
                                merged, inner.target(), List.of(), List.of(), false, op.meta());
                    }
                }
            }
            case VIEW_RESHAPE -> {
                List<DimConstraint> constraints = module.tensorSymMeta().dimConstraints();
                List<DimExpr> dstSym = TensorSymbolicShape.fromShape(plan.targetShape());
                if (op.target() != null
                        && op.meta().checkedType() == null
                        && isPureNothrowDims(op.dims(), module)) {
                    TensorInfo srcInfo =
                            HirTensorInfoInference.inferTensorInfo(op.target(), varInfos, module);
                    if (srcInfo != null
                            && TensorSymbolicShape.sameShape(
                                    srcInfo.effectiveSymDims(), dstSym, constraints)) {
                        rewrites[0]++;
                        return op.target();
                    }
                }
                if (op.target() instanceof HirExpr.TensorOp inner
                        && inner.plan().kind() == OpKind.VIEW_RESHAPE
                        && inner.meta().checkedType() == null
                        && isPureNothrowDims(inner.dims(), module)) {
                    List<DimExpr> innerSym =
                            TensorSymbolicShape.fromShape(inner.plan().targetShape());
                    boolean sameCount =
                            (hasStaticSize(inner.plan().targetShape())
                                            && hasStaticSize(plan.targetShape()))
                                    || TensorSymbolicShape.sameElementCount(
                                            innerSym, dstSym, constraints);
                    if (sameCount) {
                        rewrites[0]++;
                        if (op.meta().checkedType() == null
                                && isPureNothrowDims(op.dims(), module)
                                && inner.target() != null) {
                            TensorInfo rootInfo =
                                    HirTensorInfoInference.inferTensorInfo(
                                            inner.target(), varInfos, module);
                            if (rootInfo != null
                                    && TensorSymbolicShape.sameShape(
                                            rootInfo.effectiveSymDims(), dstSym, constraints)) {
                                return inner.target();
                            }
                        }
                        return new HirExpr.TensorOp(
                                plan, inner.target(), op.dims(), op.args(), false, op.meta());
                    }
                }
            }
            case VIEW_BROADCAST -> {
                if (op.target() != null
                        && op.meta().checkedType() == null
                        && isPureNothrowDims(op.dims(), module)) {
                    List<DimConstraint> constraints = module.tensorSymMeta().dimConstraints();
                    List<DimExpr> dstSym = TensorSymbolicShape.fromShape(plan.targetShape());
                    TensorInfo srcInfo =
                            HirTensorInfoInference.inferTensorInfo(op.target(), varInfos, module);
                    if (srcInfo != null
                            && TensorSymbolicShape.sameShape(
                                    srcInfo.effectiveSymDims(), dstSym, constraints)) {
                        rewrites[0]++;
                        return op.target();
                    }
                }
            }
            case OP_CAST -> {
                if (plan.opDetail() != null && plan.opDetail().equals(plan.dtypeName())) {
                    rewrites[0]++;
                    return op.target();
                }
            }
            case OP_CONTIGUOUS -> {
                if (isKnownContiguousProducer(op.target())) {
                    rewrites[0]++;
                    return op.target();
                }
            }
            case META_RANK -> {
                if (plan.targetShape() != null
                        && plan.targetShape().isFixedRank()
                        && isSideEffectFreeTarget(op.target(), module)) {
                    rewrites[0]++;
                    return new HirExpr.Const(
                            plan.targetShape().fixedRank(),
                            ExprMeta.of(op.meta().line(), PrimitiveKind.INT, true, false));
                }
            }
            case META_SIZE -> {
                OptionalLong sz = staticSize(plan.targetShape());
                if (sz.isPresent() && isSideEffectFreeTarget(op.target(), module)) {
                    rewrites[0]++;
                    return new HirExpr.Const(
                            sz.getAsLong(),
                            ExprMeta.of(op.meta().line(), PrimitiveKind.LONG, true, false));
                }
            }
            case META_DIM -> {
                if (plan.targetShape() != null
                        && plan.targetShape().isFixedRank()
                        && plan.resolvedAxes() != null
                        && plan.resolvedAxes().length == 1
                        && isSideEffectFreeTarget(op.target(), module)) {
                    int ax = plan.resolvedAxes()[0];
                    int rank = plan.targetShape().fixedRank();
                    if (ax < 0) ax += rank;
                    if (ax >= 0 && ax < rank) {
                        ShapeItem.Axis item = (ShapeItem.Axis) plan.targetShape().items().get(ax);
                        OptionalLong d = DimAlgebra.tryConstEval(item.dim());
                        if (d.isPresent()) {
                            rewrites[0]++;
                            return new HirExpr.Const(
                                    (int) d.getAsLong(),
                                    ExprMeta.of(op.meta().line(), PrimitiveKind.INT, true, false));
                        }
                    }
                }
            }
            case META_DTYPE -> {
                if (plan.dtypeName() != null && isSideEffectFreeTarget(op.target(), module)) {
                    rewrites[0]++;
                    return new HirExpr.Const(
                            plan.dtypeName(),
                            ExprMeta.of(op.meta().line(), PrimitiveKind.NONE, true, false));
                }
            }
            default -> {}
        }
        return op;
    }

    // ---------------------------------------------------------------- elementwise kernel fusion

    private static final int NO_REF = Integer.MIN_VALUE;

    private HirExpr tryFuse(HirExpr.TensorOp op, int[] rewrites) {
        if (!isFusableOp(op)) {
            return op;
        }
        String dtype = op.plan().dtypeName();
        if (dtype == null || "bool".equals(dtype)) {
            return op;
        }
        boolean childFusable = isFusableChild(op.target(), dtype);
        if (!childFusable && op.plan().kind() == OpKind.OP_BINARY && !op.args().isEmpty()) {
            childFusable = isFusableChild(op.args().get(0), dtype);
        }
        if (!childFusable) {
            return op;
        }

        List<HirExpr> inputs = new ArrayList<>();
        List<HirExpr.FusedTensorStep> rawSteps = new ArrayList<>();
        collectFused(op, dtype, inputs, rawSteps, Map.of());
        if (rawSteps.size() < 2 || rawSteps.size() > 16 || inputs.size() > 8) {
            return op;
        }
        rewrites[0]++;
        return finalizeFused(dtype, inputs, rawSteps, op.meta());
    }

    /**
     * Fuses single-block dead-after-consumer {@code def} DAGs such as {@code def c = x.clamp(0.0f,
     * lim); c * c} into a single {@link HirExpr.TensorFusedKernel} sharing the producer step
     * without recomputation ({@code BIP090-I2}).
     */
    private List<HirExpr> fuseMultiUseDefs(List<HirExpr> stmts, HirModule module, int[] rewrites) {
        if (stmts.size() < 2) {
            return stmts;
        }
        List<HirExpr> cur = stmts;
        boolean changed = true;
        while (changed && cur.size() >= 2) {
            changed = false;
            for (int i = 0; i + 1 < cur.size(); i++) {
                if (!(cur.get(i) instanceof HirExpr.Def def)
                        || def.target() == null
                        || def.target().kind() != LoweringTargets.DefKind.LEXICAL
                        || def.var() == null
                        || def.var().cell()
                        || def.var().mutable()
                        || def.var().capturedByValue()
                        || def.var().kind() != VariableKind.DEFINITION
                        || def.value() == null) {
                    continue;
                }
                String dt = fusableDtype(def.value());
                if (dt == null) {
                    continue;
                }
                int varId = def.var().id();
                if (readsVarInRange(cur, i + 2, cur.size(), varId)) {
                    continue;
                }
                HirExpr nextStmt = cur.get(i + 1);
                HirExpr consumerExpr = extractConsumerExpr(nextStmt);
                if (consumerExpr == null || !dt.equals(fusableDtype(consumerExpr))) {
                    continue;
                }
                HirExpr merged =
                        tryMergeDefIntoConsumer(def.value(), varId, consumerExpr, dt, module);
                if (merged == null) {
                    continue;
                }
                List<HirExpr> next = new ArrayList<>(cur.size() - 1);
                for (int k = 0; k < i; k++) {
                    next.add(cur.get(k));
                }
                next.add(rebuildConsumerStmt(nextStmt, merged));
                for (int k = i + 2; k < cur.size(); k++) {
                    next.add(cur.get(k));
                }
                cur = next;
                rewrites[0]++;
                changed = true;
                break;
            }
        }
        return cur;
    }

    private HirExpr tryMergeDefIntoConsumer(
            HirExpr producer, int varId, HirExpr consumer, String dtype, HirModule module) {
        List<HirExpr> inputs = new ArrayList<>();
        List<HirExpr.FusedTensorStep> rawSteps = new ArrayList<>();
        int prodRef = collectFused(producer, dtype, inputs, rawSteps, Map.of());
        if (prodRef >= 0 || prodRef <= -1000) {
            return null;
        }
        int prodInputCount = inputs.size();
        Map<Integer, Integer> varRefMap = new HashMap<>();
        varRefMap.put(varId, prodRef);
        int[] usedCount = {0};
        int consRef =
                collectFusedCounting(
                        consumer, dtype, inputs, rawSteps, varRefMap, varId, usedCount);
        if (consRef >= 0 || consRef <= -1000 || usedCount[0] == 0) {
            return null;
        }
        if (rawSteps.size() < 2 || rawSteps.size() > 16 || inputs.size() > 8) {
            return null;
        }
        // Soundness: ensure varId does not escape into any opaque leaf input, and consumer's own
        // extra inputs are side-effect-free (no exception/effect reordering vs producer).
        for (int idx = prodInputCount; idx < inputs.size(); idx++) {
            HirExpr extra = inputs.get(idx);
            if (readsVar(extra, varId) || !isSideEffectFreeTarget(extra, module)) {
                return null;
            }
        }
        return finalizeFused(dtype, inputs, rawSteps, consumer.meta());
    }

    private static String fusableDtype(HirExpr e) {
        if (e instanceof HirExpr.TensorFusedKernel fk) {
            String dt = fk.dtypeName();
            return (dt != null && !"bool".equals(dt)) ? dt : null;
        }
        if (e instanceof HirExpr.TensorOp to && isFusableOp(to)) {
            String dt = to.plan().dtypeName();
            return (dt != null && !"bool".equals(dt)) ? dt : null;
        }
        return null;
    }

    private static HirExpr extractConsumerExpr(HirExpr stmt) {
        if (stmt instanceof HirExpr.Def d && d.value() != null) {
            return d.value();
        }
        if (stmt instanceof HirExpr.Return r && r.value() != null) {
            return r.value();
        }
        return stmt;
    }

    private static HirExpr rebuildConsumerStmt(HirExpr stmt, HirExpr merged) {
        if (stmt instanceof HirExpr.Def d) {
            return new HirExpr.Def(d.name(), d.target(), d.var(), merged, d.meta());
        }
        if (stmt instanceof HirExpr.Return r) {
            return new HirExpr.Return(merged, r.meta());
        }
        return merged;
    }

    private static boolean readsVarInRange(List<HirExpr> stmts, int from, int to, int varId) {
        for (int i = from; i < to; i++) {
            if (readsVar(stmts.get(i), varId)) {
                return true;
            }
        }
        return false;
    }

    private static boolean readsVar(HirExpr expr, int varId) {
        if (expr == null) {
            return false;
        }
        if (expr instanceof HirExpr.VarRead vr) {
            return vr.var().id() == varId;
        }
        if (expr instanceof HirExpr.Literally lit) {
            return readsVar(lit.body(), varId);
        }
        boolean[] found = {false};
        HirRewriter.rewriteChildren(
                expr,
                c -> {
                    if (!found[0] && readsVar(c, varId)) {
                        found[0] = true;
                    }
                    return c;
                });
        return found[0];
    }

    private int collectFused(
            HirExpr expr,
            String dtype,
            List<HirExpr> inputs,
            List<HirExpr.FusedTensorStep> steps,
            Map<Integer, Integer> varRefMap) {
        return collectFusedCounting(expr, dtype, inputs, steps, varRefMap, -1, null);
    }

    private int collectFusedCounting(
            HirExpr expr,
            String dtype,
            List<HirExpr> inputs,
            List<HirExpr.FusedTensorStep> steps,
            Map<Integer, Integer> varRefMap,
            int trackedVarId,
            int[] usedCount) {
        if (expr instanceof HirExpr.VarRead vr && !varRefMap.isEmpty()) {
            Integer mapped = varRefMap.get(vr.var().id());
            if (mapped != null) {
                if (usedCount != null && vr.var().id() == trackedVarId) {
                    usedCount[0]++;
                }
                return mapped;
            }
        }
        if (expr instanceof HirExpr.TensorFusedKernel fk && dtype.equals(fk.dtypeName())) {
            int[] map = new int[fk.inputs().size() + fk.steps().size()];
            for (int i = 0; i < fk.inputs().size(); i++) {
                HirExpr inExpr = fk.inputs().get(i);
                if (inExpr instanceof HirExpr.VarRead vr && varRefMap.containsKey(vr.var().id())) {
                    if (usedCount != null && vr.var().id() == trackedVarId) {
                        usedCount[0]++;
                    }
                    map[i] = varRefMap.get(vr.var().id());
                } else {
                    map[i] = inputs.size();
                    inputs.add(inExpr);
                }
            }
            for (int s = 0; s < fk.steps().size(); s++) {
                HirExpr.FusedTensorStep st = fk.steps().get(s);
                int lRef = map[st.leftRef()];
                int rRef = st.isUnary() ? NO_REF : map[st.rightRef()];
                int tRef = st.isTernary() ? map[st.thirdRef()] : NO_REF;
                int newStepIdx = steps.size();
                steps.add(new HirExpr.FusedTensorStep(st.op(), lRef, rRef, tRef, st.isUnary()));
                map[fk.inputs().size() + s] = -1 - newStepIdx;
            }
            return map[fk.inputs().size() + fk.steps().size() - 1];
        }
        if (expr instanceof HirExpr.TensorOp to
                && isFusableOp(to)
                && dtype.equals(to.plan().dtypeName())) {
            if (to.plan().kind() == OpKind.OP_UNARY) {
                int lRef =
                        collectFusedCounting(
                                to.target(),
                                dtype,
                                inputs,
                                steps,
                                varRefMap,
                                trackedVarId,
                                usedCount);
                if (lRef <= -1000) return lRef;
                int stepIdx = steps.size();
                steps.add(
                        new HirExpr.FusedTensorStep(
                                to.plan().opDetail(), lRef, NO_REF, NO_REF, true));
                return -1 - stepIdx;
            }
            if (to.plan().kind() == OpKind.OP_BINARY) {
                int lRef =
                        collectFusedCounting(
                                to.target(),
                                dtype,
                                inputs,
                                steps,
                                varRefMap,
                                trackedVarId,
                                usedCount);
                int rRef =
                        collectFusedCounting(
                                to.args().get(0),
                                dtype,
                                inputs,
                                steps,
                                varRefMap,
                                trackedVarId,
                                usedCount);
                if (lRef <= -1000 || rRef <= -1000) return -2000;
                int stepIdx = steps.size();
                steps.add(
                        new HirExpr.FusedTensorStep(
                                to.plan().opDetail(), lRef, rRef, NO_REF, false));
                return -1 - stepIdx;
            }
            if (to.plan().kind() == OpKind.OP_CLAMP) {
                int vRef =
                        collectFusedCounting(
                                to.target(),
                                dtype,
                                inputs,
                                steps,
                                varRefMap,
                                trackedVarId,
                                usedCount);
                int loRef =
                        collectFusedCounting(
                                to.args().get(0),
                                dtype,
                                inputs,
                                steps,
                                varRefMap,
                                trackedVarId,
                                usedCount);
                int hiRef =
                        collectFusedCounting(
                                to.args().get(1),
                                dtype,
                                inputs,
                                steps,
                                varRefMap,
                                trackedVarId,
                                usedCount);
                if (vRef <= -1000 || loRef <= -1000 || hiRef <= -1000) return -2000;
                int stepIdx = steps.size();
                steps.add(new HirExpr.FusedTensorStep("CLAMP", vRef, loRef, hiRef, false));
                return -1 - stepIdx;
            }
        }
        int idx = inputs.size();
        inputs.add(expr);
        return idx;
    }

    private HirExpr finalizeFused(
            String dtype,
            List<HirExpr> inputs,
            List<HirExpr.FusedTensorStep> rawSteps,
            ExprMeta meta) {
        int nIn = inputs.size();
        List<HirExpr.FusedTensorStep> fixed = new ArrayList<>(rawSteps.size());
        for (HirExpr.FusedTensorStep st : rawSteps) {
            int l = st.leftRef() < 0 ? nIn + (-1 - st.leftRef()) : st.leftRef();
            int r =
                    (st.isUnary() || st.rightRef() == NO_REF)
                            ? -1
                            : (st.rightRef() < 0 ? nIn + (-1 - st.rightRef()) : st.rightRef());
            int t =
                    st.thirdRef() == NO_REF
                            ? -1
                            : (st.thirdRef() < 0 ? nIn + (-1 - st.thirdRef()) : st.thirdRef());
            fixed.add(new HirExpr.FusedTensorStep(st.op(), l, r, t, st.isUnary()));
        }
        return new HirExpr.TensorFusedKernel(dtype, fixed, inputs, false, meta);
    }

    private static boolean isFusableChild(HirExpr e, String dtype) {
        if (e instanceof HirExpr.TensorFusedKernel fk) {
            return dtype.equals(fk.dtypeName());
        }
        return e instanceof HirExpr.TensorOp to
                && isFusableOp(to)
                && dtype.equals(to.plan().dtypeName());
    }

    private static boolean isFusableOp(HirExpr.TensorOp op) {
        TensorCallPlan p = op.plan();
        if (p.kind() == OpKind.OP_UNARY) {
            return p.opDetail() != null;
        }
        if (p.kind() == OpKind.OP_CLAMP) {
            return op.target() != null
                    && op.args().size() == 2
                    && isFusableScalar(op.args().get(0), p.dtypeName())
                    && isFusableScalar(op.args().get(1), p.dtypeName());
        }
        if (p.kind() == OpKind.OP_BINARY) {
            if (p.leftBroadcastMap() != null) {
                return false;
            }
            if (p.scalarOnLeft() && !isFusableScalar(op.target(), p.dtypeName())) {
                return false;
            }
            if (p.scalarOnRight()
                    && (op.args().isEmpty() || !isFusableScalar(op.args().get(0), p.dtypeName()))) {
                return false;
            }
            String d = p.opDetail();
            return "ADD".equals(d)
                    || "SUB".equals(d)
                    || "MUL".equals(d)
                    || "DIV".equals(d)
                    || "MAX".equals(d)
                    || "MIN".equals(d);
        }
        return false;
    }

    private static boolean isFusableScalar(HirExpr expr, String dtype) {
        return expr.meta().kind().isNumeric() && !"long".equals(dtype);
    }

    // ---------------------------------------------------------------- helpers

    static boolean isKnownContiguousProducer(HirExpr e) {
        if (e instanceof HirExpr.TensorFusedKernel) {
            return true;
        }
        if (!(e instanceof HirExpr.TensorOp to)) {
            return false;
        }
        return switch (to.plan().kind()) {
            case FACTORY_ZEROS,
                    FACTORY_ONES,
                    FACTORY_EYE,
                    FACTORY_FULL,
                    FACTORY_OF,
                    FACTORY_ARANGE,
                    FACTORY_RAND,
                    FACTORY_FROM_ARRAY,
                    FACTORY_FROM_UNIQUE,
                    FACTORY_CONCAT,
                    FACTORY_STACK,
                    FACTORY_WHERE,
                    FACTORY_EINSUM,
                    OP_CONTIGUOUS,
                    OP_REPEAT_INTERLEAVE,
                    OP_SLICE_UPDATE,
                    OP_UNARY,
                    OP_BINARY,
                    OP_CLAMP,
                    OP_CAST,
                    OP_REDUCE,
                    OP_GATHER,
                    OP_MATMUL,
                    OP_MATMUL_ACCUM,
                    OP_MATMUL_INDEXED,
                    OP_MATMUL_MULTI_GET,
                    OP_DOT,
                    OP_RMS_NORM,
                    OP_RMS_NORM_DIV,
                    OP_LAYER_NORM,
                    OP_SOFTMAX,
                    OP_ADD_RMS_NORM,
                    OP_ADD_RMS_NORM_DIV,
                    OP_ADD_LAYER_NORM,
                    OP_TENSOR_PAIR_GET,
                    OP_MATMUL_NT,
                    OP_MATMUL_TN,
                    OP_MATMUL_BIAS,
                    OP_MATMUL_SCALE,
                    OP_LOG_SOFTMAX,
                    BUILDER_BUILD ->
                    true;
            default -> false;
        };
    }

    private static boolean containsAnyTensorOp(List<HirExpr> stmts) {
        for (HirExpr s : stmts) {
            if (containsTensorOpExpr(s)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsTensorOpExpr(HirExpr expr) {
        if (expr == null || expr instanceof HirExpr.Literally) {
            return false;
        }
        if (expr instanceof HirExpr.TensorOp || expr instanceof HirExpr.As) {
            return true;
        }
        boolean[] found = {false};
        HirRewriter.rewriteChildren(
                expr,
                c -> {
                    if (!found[0] && containsTensorOpExpr(c)) {
                        found[0] = true;
                    }
                    return c;
                });
        return found[0];
    }

    private static boolean isSideEffectFreeTarget(HirExpr e, HirModule module) {
        if (e == null) return false;
        return e instanceof HirExpr.VarRead
                || e instanceof HirExpr.NameRead
                || HirPurity.isPureNothrowTerminating(e, module);
    }

    private static boolean isIdentityPerm(int[] perm) {
        for (int i = 0; i < perm.length; i++) {
            if (perm[i] != i) return false;
        }
        return true;
    }

    private static boolean hasStaticSize(TensorShape shape) {
        return staticSize(shape).isPresent();
    }

    private static OptionalLong staticSize(TensorShape shape) {
        if (shape == null || !shape.isFixedRank()) {
            return OptionalLong.empty();
        }
        long total = 1;
        for (ShapeItem item : shape.items()) {
            OptionalLong d = DimAlgebra.tryConstEval(((ShapeItem.Axis) item).dim());
            if (d.isEmpty() || d.getAsLong() < 0) {
                return OptionalLong.empty();
            }
            total *= d.getAsLong();
        }
        return OptionalLong.of(total);
    }

    private static boolean staticallySatisfiesTensorDesc(HirExpr expr, String desc) {
        if (!(expr instanceof HirExpr.TensorOp to)) {
            return false;
        }
        TensorCallPlan plan = to.plan();
        if (plan.dtypeName() == null || plan.targetShape() == null) {
            return false;
        }
        int lastPipe = desc.lastIndexOf('|');
        if (lastPipe < 0) return false;
        String payload = desc.substring(lastPipe + 1);
        String[] parts = payload.split(":", -1);
        if (parts.length < 2) return false;
        if (!"*".equals(parts[0]) && !parts[0].equals(plan.dtypeName())) {
            return false;
        }
        int expRank = Integer.parseInt(parts[1]);
        if (expRank < 0) {
            return true;
        }
        if (!plan.targetShape().isFixedRank() || plan.targetShape().fixedRank() != expRank) {
            return false;
        }
        if (parts.length >= 3 && !parts[2].isEmpty()) {
            String[] dims = parts[2].split(",", -1);
            for (int i = 0; i < dims.length; i++) {
                int exp = Integer.parseInt(dims[i]);
                if (exp >= 0) {
                    ShapeItem.Axis ax = (ShapeItem.Axis) plan.targetShape().items().get(i);
                    OptionalLong actual = DimAlgebra.tryConstEval(ax.dim());
                    if (actual.isEmpty() || actual.getAsLong() != exp) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    static boolean isPureNothrowDims(List<HirExpr> dims, HirModule module) {
        if (dims == null || dims.isEmpty()) {
            return true;
        }
        for (HirExpr d : dims) {
            if (!isPureNothrowDimArg(d, module)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isPureNothrowDimArg(HirExpr d, HirModule module) {
        if (d == null) {
            return false;
        }
        if (HirPurity.isPureNothrowTerminating(d, module)) {
            return true;
        }
        if (d instanceof HirExpr.TensorOp to
                && to.plan() != null
                && to.plan().kind() == OpKind.META_DIM) {
            return isPureNothrowDimArg(to.target(), module);
        }
        if (d instanceof HirExpr.DynamicSelect ds && !ds.safe() && module != null) {
            String typeId =
                    HirTensorInfoInference.resolveNominalTypeId(
                            ds.receiver(), module.tensorSymMeta());
            return typeId != null
                    && module.tensorSymMeta().hasImmutableField(typeId, ds.memberName())
                    && isPureNothrowDimArg(ds.receiver(), module);
        }
        if (d instanceof HirExpr.Binary bin
                && (bin.op() == HirExpr.BinaryOp.ADD
                        || bin.op() == HirExpr.BinaryOp.SUB
                        || bin.op() == HirExpr.BinaryOp.MUL)) {
            return isPureNothrowDimArg(bin.left(), module)
                    && isPureNothrowDimArg(bin.right(), module);
        }
        return false;
    }
}
