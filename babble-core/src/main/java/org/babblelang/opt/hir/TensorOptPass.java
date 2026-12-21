package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import org.babblelang.analysis.DimAlgebra;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorCallPlan.OpKind;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.opt.HirPass;
import org.babblelang.opt.HirPurity;
import org.babblelang.opt.HirRewriter;
import org.babblelang.opt.PassContext;

/**
 * {@code BIP033-I5} HIR tensor optimization pass (active at {@code -O1} and {@code -O2}):
 *
 * <ol>
 *   <li><b>View &amp; metadata algebra</b>: cancels {@code transpose(transpose)}, composes {@code
 *       permute(permute)} and drops identity permutations, collapses {@code reshape(reshape)} when
 *       shapes are statically validated, eliminates {@code relabel}, no-op {@code cast}, and
 *       redundant {@code contiguous()} on known-contiguous producers, and constant-folds static
 *       {@code rank()}/{@code size()}/{@code dim(i)}/{@code dtype()}.
 *   <li><b>Static shape-check elimination</b>: drops redundant runtime {@code as tensor of (...)}
 *       casts when the operand's static tensor plan already satisfies the target descriptor.
 *   <li><b>Elementwise kernel fusion</b>: fuses multi-step elementwise unary/binary tensor chains
 *       into a single {@link HirExpr.TensorFusedKernel} loop with zero intermediate allocations,
 *       preserving exact per-step IEEE-754 rounding.
 * </ol>
 */
public final class TensorOptPass implements HirPass {
    @Override
    public String name() {
        return "TensorOpt";
    }

    @Override
    public Result run(HirModule module, PassContext context) {
        int[] rewrites = {0};
        HirModule updated =
                HirRewriter.rewriteModule(
                        module,
                        (ownerId, fnId, stmts) ->
                                HirRewriter.rewriteList(stmts, s -> optExpr(s, module, rewrites)),
                        e -> optExpr(e, module, rewrites),
                        module::nextVarId);
        return updated == module || rewrites[0] == 0
                ? Result.unchanged(module)
                : new Result(updated, rewrites[0]);
    }

    private HirExpr optExpr(HirExpr expr, HirModule module, int[] rewrites) {
        if (expr instanceof HirExpr.Literally) {
            return expr; // BIP048-D5: literally (...) is opaque to all optimizations
        }
        HirExpr cur = HirRewriter.rewriteChildren(expr, c -> optExpr(c, module, rewrites));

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
        HirExpr simplified = simplifyTensorOp(op, plan, module, rewrites);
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
            HirExpr.TensorOp op, TensorCallPlan plan, HirModule module, int[] rewrites) {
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
                if (op.target() instanceof HirExpr.TensorOp inner
                        && inner.plan().kind() == OpKind.VIEW_RESHAPE
                        && hasStaticSize(inner.plan().targetShape())
                        && hasStaticSize(plan.targetShape())) {
                    rewrites[0]++;
                    return new HirExpr.TensorOp(
                            plan, inner.target(), op.dims(), op.args(), false, op.meta());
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

    private HirExpr tryFuse(HirExpr.TensorOp op, int[] rewrites) {
        if (!isFusableOp(op)) {
            return op;
        }
        String dtype = op.plan().dtypeName();
        if (dtype == null || "bool".equals(dtype)) {
            return op;
        }
        // Only fuse when at least one child is also a fusable TensorOp or TensorFusedKernel
        boolean childFusable = isFusableChild(op.target(), dtype);
        if (!childFusable && op.plan().kind() == OpKind.OP_BINARY && !op.args().isEmpty()) {
            childFusable = isFusableChild(op.args().get(0), dtype);
        }
        if (!childFusable) {
            return op;
        }

        List<HirExpr> inputs = new ArrayList<>();
        List<HirExpr.FusedTensorStep> rawSteps = new ArrayList<>();
        collectFused(op, dtype, inputs, rawSteps);
        if (rawSteps.size() < 2 || rawSteps.size() > 16 || inputs.size() > 8) {
            return op;
        }
        rewrites[0]++;
        return finalizeFused(dtype, inputs, rawSteps, op.meta());
    }

    private int collectFused(
            HirExpr expr, String dtype, List<HirExpr> inputs, List<HirExpr.FusedTensorStep> steps) {
        if (expr instanceof HirExpr.TensorFusedKernel fk && dtype.equals(fk.dtypeName())) {
            int[] map = new int[fk.inputs().size() + fk.steps().size()];
            for (int i = 0; i < fk.inputs().size(); i++) {
                map[i] = inputs.size();
                inputs.add(fk.inputs().get(i));
            }
            for (int s = 0; s < fk.steps().size(); s++) {
                HirExpr.FusedTensorStep st = fk.steps().get(s);
                int lRef = map[st.leftRef()];
                int rRef = st.isUnary() ? -1 : map[st.rightRef()];
                int newStepIdx = steps.size();
                steps.add(new HirExpr.FusedTensorStep(st.op(), lRef, rRef, st.isUnary()));
                map[fk.inputs().size() + s] = -1 - newStepIdx; // negative encodes step index
            }
            return map[fk.inputs().size() + fk.steps().size() - 1];
        }
        if (expr instanceof HirExpr.TensorOp to
                && isFusableOp(to)
                && dtype.equals(to.plan().dtypeName())) {
            if (to.plan().kind() == OpKind.OP_UNARY) {
                int lRef = collectFused(to.target(), dtype, inputs, steps);
                if (lRef < -1000) return lRef;
                int stepIdx = steps.size();
                steps.add(new HirExpr.FusedTensorStep(to.plan().opDetail(), lRef, -1, true));
                return -1 - stepIdx;
            }
            if (to.plan().kind() == OpKind.OP_BINARY) {
                int lRef = collectFused(to.target(), dtype, inputs, steps);
                int rRef = collectFused(to.args().get(0), dtype, inputs, steps);
                if (lRef < -1000 || rRef < -1000) return -2000;
                int stepIdx = steps.size();
                steps.add(new HirExpr.FusedTensorStep(to.plan().opDetail(), lRef, rRef, false));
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
                    st.isUnary()
                            ? -1
                            : (st.rightRef() < 0 ? nIn + (-1 - st.rightRef()) : st.rightRef());
            fixed.add(new HirExpr.FusedTensorStep(st.op(), l, r, st.isUnary()));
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
                    OP_DOT,
                    BUILDER_BUILD ->
                    true;
            default -> false;
        };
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
}
