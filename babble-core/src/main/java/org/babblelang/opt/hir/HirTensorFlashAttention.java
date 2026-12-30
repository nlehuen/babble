package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorCallPlan.OpKind;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.ir.hir.HirMatchers;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.opt.HirEffectAnalysis;
import org.babblelang.opt.HirRewriter;

/**
 * {@code -O2} post-e-graph Scaled Dot-Product / Grouped-Query FlashAttention fusion ({@code
 * BIP092-D13}, {@code BIP092-I6}).
 *
 * <p>Recognizes canonical {@code float32} attention subgraphs {@code softmax((Q @ K^T) * scale [+
 * mask], axis = -1) @ V} (both single-expression and multi-{@code def} straight-line chains whose
 * intermediate score/probability {@code def}s are single-use and dead afterwards) and lowers them
 * to {@link OpKind#OP_FLASH_ATTENTION}. On CPU engines, {@code OP_FLASH_ATTENTION} executes
 * bit-identically ({@code 0} ULP) to the unfused sequence; on compute GPU backends ({@code
 * WgpuTensorBackend} and WebAssembly WebGPU), it dispatches the single-pass online-softmax {@code
 * FLASH_GQA_SUBGROUP_F32} / {@code FLASH_GQA_F32} WGSL kernel with zero {@code O(N^2)} score-matrix
 * VRAM allocation.
 */
final class HirTensorFlashAttention {

    private record QkScaleMatch(HirExpr q, HirExpr k, HirExpr scale, int scaleMode) {}

    private record FullMatch(
            HirExpr q, HirExpr k, HirExpr v, HirExpr mask, HirExpr scale, int scaleMode) {}

    private HirTensorFlashAttention() {}

    static List<HirExpr> fuseStatements(
            List<HirExpr> stmts,
            HirModule module,
            HirFunction fn,
            Map<Integer, Integer> extReads,
            int[] rewrites) {
        if (stmts.isEmpty()) {
            return stmts;
        }
        List<HirExpr> updated = new ArrayList<>(stmts);
        Map<Integer, Integer> readCounts = fn != null ? countVarReadsInList(updated) : Map.of();
        if (fn != null && extReads != null && !extReads.isEmpty()) {
            readCounts = new HashMap<>(readCounts);
            for (Map.Entry<Integer, Integer> e : extReads.entrySet()) {
                readCounts.merge(e.getKey(), e.getValue(), Integer::sum);
            }
        }
        Map<Integer, HirExpr> singleUseDefs = new HashMap<>();
        boolean changed = false;

        for (int i = 0; i < updated.size(); i++) {
            HirExpr stmt = updated.get(i);
            HirExpr rewritten = tryRewriteInExpr(stmt, singleUseDefs, module, rewrites);
            if (rewritten != stmt) {
                updated.set(i, rewritten);
                stmt = rewritten;
                changed = true;
            }
            if (fn != null && stmt instanceof HirExpr.Def d && !d.var().cell()) {
                int vid = d.var().id();
                if (readCounts.getOrDefault(vid, 0) == 1
                        && isCandidateChainProducer(d.value(), module)) {
                    if (!singleUseDefs.isEmpty()
                            && !isNothrowViewChain(d.value(), module)
                            && !readsAnyVar(d.value(), singleUseDefs.keySet())) {
                        // A new independent may-throw def acts as an exception-order barrier for
                        // any earlier unfused may-throw chain steps.
                        singleUseDefs.clear();
                    }
                    singleUseDefs.put(vid, d.value());
                    continue;
                }
                if (isNothrowViewChain(d.value(), module)) {
                    continue;
                }
            }
            // Any potentially side-effecting/throwing non-chain statement acts as a barrier so we
            // never move tensor shape validation across observable effects.
            singleUseDefs.clear();
        }

        if (!changed) {
            return stmts;
        }
        if (fn == null) {
            return updated;
        }

        // Drop single-use intermediate chain defs whose variable now has 0 remaining reads.
        Map<Integer, Integer> postReads = countVarReadsInList(updated);
        List<HirExpr> compact = new ArrayList<>(updated.size());
        for (HirExpr s : updated) {
            if (s instanceof HirExpr.Def d
                    && !d.var().cell()
                    && readCounts.getOrDefault(d.var().id(), 0) == 1
                    && postReads.getOrDefault(d.var().id(), 0) == 0
                    && isCandidateChainProducer(d.value(), module)) {
                continue;
            }
            compact.add(s);
        }
        return compact;
    }

    private static HirExpr tryRewriteInExpr(
            HirExpr expr, Map<Integer, HirExpr> singleUseDefs, HirModule module, int[] rewrites) {
        if (expr == null
                || expr instanceof HirExpr.Literally
                || expr instanceof HirExpr.Block
                || expr instanceof HirExpr.For
                || expr instanceof HirExpr.Try) {
            return expr;
        }
        HirExpr cur =
                HirRewriter.rewriteChildren(
                        expr, c -> tryRewriteInExpr(c, singleUseDefs, module, rewrites));
        HirExpr.Intrinsic mmIn = HirMatchers.asTensorOp(cur);
        if (mmIn == null || mmIn.meta().checkedType() != null || mmIn.receiver() == null) {
            return cur;
        }
        HirIntrinsic.TensorOp mmOp = HirMatchers.tensorOp(mmIn);
        TensorCallPlan mmPlan = mmOp.plan();
        if (mmPlan.kind() != OpKind.OP_MATMUL
                || mmPlan.accumDtypeName() != null
                || !"float".equals(mmPlan.dtypeName())) {
            return cur;
        }
        HirExpr vArg = mmOp.callArgs(mmIn.args()).get(0);
        FullMatch fm = matchFlashChain(mmIn.receiver(), vArg, singleUseDefs);
        if (fm == null || !allOperandsPure(fm, module)) {
            return cur;
        }
        ExprMeta meta = mmIn.meta();
        HirExpr maskArg =
                fm.mask() != null
                        ? fm.mask()
                        : new HirExpr.Const(
                                null,
                                new ExprMeta(
                                        meta.line(),
                                        PrimitiveKind.NONE,
                                        -1,
                                        null,
                                        null,
                                        false,
                                        false));
        HirExpr scaleArg =
                fm.scale() != null
                        ? fm.scale()
                        : new HirExpr.Const(
                                1.0f,
                                new ExprMeta(
                                        meta.line(),
                                        PrimitiveKind.FLOAT,
                                        -1,
                                        null,
                                        null,
                                        true,
                                        false));
        String detail =
                fm.scaleMode() == 1
                        ? "preScaleQ"
                        : (fm.scaleMode() == 2 ? "unscaled" : "postScale");
        TensorCallPlan flashPlan =
                new TensorCallPlan(
                        OpKind.OP_FLASH_ATTENTION,
                        detail,
                        "float",
                        null,
                        mmPlan.targetShape(),
                        null,
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false);
        rewrites[0]++;
        return HirExpr.Intrinsic.tensorOp(
                flashPlan,
                fm.q(),
                List.of(),
                List.of(fm.k(), fm.v(), maskArg, scaleArg),
                false,
                meta);
    }

    private static boolean allOperandsPure(FullMatch fm, HirModule module) {
        return isNothrowViewChain(fm.q(), module)
                && isNothrowViewChain(fm.k(), module)
                && isNothrowViewChain(fm.v(), module)
                && (fm.mask() == null || isNothrowViewChain(fm.mask(), module))
                && (fm.scale() == null
                        || HirEffectAnalysis.isPureNothrowTerminating(fm.scale(), module));
    }

    /**
     * Provably {@code nothrow}, terminating operands: either {@link
     * HirEffectAnalysis#isPureNothrowTerminating} or fixed-rank zero-copy view chains whose runtime
     * kernels cannot throw ({@code slice} with resolved axis and positive step, {@code transpose},
     * {@code permute}, {@code unsqueeze}, {@code flatten}, and {@code contiguous}).
     *
     * <p>Views that perform runtime shape validation on dynamic axes ({@code reshape}, {@code
     * squeeze}, {@code broadcast}) are intentionally excluded unless already proven {@code nothrow}
     * by {@link HirEffectAnalysis}, so fusing {@code OP_FLASH_ATTENTION} never hoists a throwing
     * {@code V} or {@code mask} shape check ahead of {@code Q @ K^T}.
     */
    static boolean isNothrowViewChain(HirExpr expr, HirModule module) {
        if (HirEffectAnalysis.isPureNothrowTerminating(expr, module)) {
            return true;
        }
        HirExpr.Intrinsic in = HirMatchers.asTensorOp(expr);
        if (in == null || in.meta().checkedType() != null || in.receiver() == null) {
            return false;
        }
        HirIntrinsic.TensorOp top = HirMatchers.tensorOp(in);
        TensorCallPlan plan = top.plan();
        if (plan == null) {
            return false;
        }
        if (plan.kind() == OpKind.OP_CONTIGUOUS) {
            return in.args().isEmpty() && isNothrowViewChain(in.receiver(), module);
        }
        if (plan.targetShape() == null || !plan.targetShape().isFixedRank()) {
            return false;
        }
        List<HirExpr> callArgs = top.callArgs(in.args());
        boolean viewNothrow =
                switch (plan.kind()) {
                    case VIEW_FLATTEN, VIEW_TRANSPOSE, VIEW_PERMUTE, VIEW_UNSQUEEZE ->
                            plan.resolvedAxes() != null;
                    case VIEW_SLICE ->
                            plan.resolvedAxes() != null
                                    && plan.resolvedAxes().length == 1
                                    && callArgs.size() >= 3
                                    && (callArgs.size() < 4 || isPositiveConstInt(callArgs.get(3)));
                    default -> false;
                };
        if (!viewNothrow || !isNothrowViewChain(in.receiver(), module)) {
            return false;
        }
        for (HirExpr arg : in.args()) {
            if (!isNothrowShapeArg(arg, module)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isPositiveConstInt(HirExpr expr) {
        Integer v = HirTensorInfoInference.constInt(expr);
        return v != null && v > 0;
    }

    /**
     * Provably {@code nothrow} view arguments: pure-nothrow scalars, in-range {@code META_DIM}
     * queries on fixed-rank {@code nothrow} tensors, and wrapping integer arithmetic ({@code +},
     * {@code -}, {@code *}) over them (excluding throwing {@code //}, {@code %}, and shifts).
     */
    private static boolean isNothrowShapeArg(HirExpr arg, HirModule module) {
        if (HirEffectAnalysis.isPureNothrowTerminating(arg, module)) {
            return true;
        }
        if (arg instanceof HirExpr.Binary bin && bin.meta().checkedType() == null) {
            HirExpr.BinaryOp op = bin.op();
            boolean wrapping =
                    (op == HirExpr.BinaryOp.ADD
                                    || op == HirExpr.BinaryOp.SUB
                                    || op == HirExpr.BinaryOp.MUL)
                            && bin.meta().kind() == PrimitiveKind.INT;
            return wrapping
                    && isNothrowShapeArg(bin.left(), module)
                    && isNothrowShapeArg(bin.right(), module);
        }
        HirExpr.Intrinsic in = HirMatchers.asTensorOp(arg);
        if (in == null || in.meta().checkedType() != null || in.receiver() == null) {
            return false;
        }
        TensorCallPlan p = HirMatchers.tensorOp(in).plan();
        return p != null
                && p.kind() == OpKind.META_DIM
                && p.targetShape() != null
                && p.targetShape().isFixedRank()
                && p.resolvedAxes() != null
                && isNothrowViewChain(in.receiver(), module);
    }

    private static FullMatch matchFlashChain(
            HirExpr probsCandidate, HirExpr vExpr, Map<Integer, HirExpr> singleUseDefs) {
        Set<Integer> usedDefs = new HashSet<>();
        HirExpr probsExpr = resolveExpr(probsCandidate, singleUseDefs, usedDefs);
        HirExpr.Intrinsic smIn = HirMatchers.asTensorOp(probsExpr);
        if (smIn == null || smIn.meta().checkedType() != null || smIn.receiver() == null) {
            return null;
        }
        TensorCallPlan smPlan = HirMatchers.tensorOp(smIn).plan();
        if (smPlan.kind() != OpKind.OP_SOFTMAX
                || !"float".equals(smPlan.dtypeName())
                || !isLastAxisRank2Or3Softmax(smPlan)) {
            return null;
        }

        HirExpr scoresExpr = resolveExpr(smIn.receiver(), singleUseDefs, usedDefs);
        HirExpr.Intrinsic scIn = HirMatchers.asTensorOp(scoresExpr);
        if (scIn == null || scIn.meta().checkedType() != null || scIn.receiver() == null) {
            return null;
        }
        HirIntrinsic.TensorOp scOp = HirMatchers.tensorOp(scIn);
        TensorCallPlan scPlan = scOp.plan();
        List<HirExpr> scArgs = scOp.callArgs(scIn.args());

        // 1. Optional additive mask: `scaledQk + mask` (either operand order) or `OP_MATMUL_BIAS`
        if (scPlan.kind() == OpKind.OP_BINARY
                && "ADD".equals(scPlan.opDetail())
                && !scPlan.scalarOnLeft()
                && !scPlan.scalarOnRight()
                && scPlan.leftBroadcastMap() == null
                && scPlan.rightBroadcastMap() == null) {
            HirExpr lhs = scIn.receiver();
            HirExpr rhs = scArgs.get(0);
            QkScaleMatch mLeft = matchScaledQk(lhs, singleUseDefs, new HashSet<>(usedDefs));
            if (mLeft != null) {
                return new FullMatch(
                        mLeft.q(), mLeft.k(), vExpr, rhs, mLeft.scale(), mLeft.scaleMode());
            }
            QkScaleMatch mRight = matchScaledQk(rhs, singleUseDefs, new HashSet<>(usedDefs));
            if (mRight != null) {
                return new FullMatch(
                        mRight.q(), mRight.k(), vExpr, lhs, mRight.scale(), mRight.scaleMode());
            }
            return null;
        }
        if (scPlan.kind() == OpKind.OP_MATMUL_BIAS
                && scPlan.accumDtypeName() == null
                && "float".equals(scPlan.dtypeName())) {
            HirExpr kUnwrapped = unwrapLastTwoTranspose(scArgs.get(0), singleUseDefs, usedDefs);
            if (kUnwrapped == null) {
                return null;
            }
            QkScaleMatch qm =
                    unwrapPreScaledQ(scIn.receiver(), kUnwrapped, singleUseDefs, usedDefs);
            return new FullMatch(qm.q(), qm.k(), vExpr, scArgs.get(1), qm.scale(), qm.scaleMode());
        }

        // 2. Unmasked scaled / unscaled `Q @ K^T`
        QkScaleMatch qk = matchScaledQk(scoresExpr, singleUseDefs, usedDefs);
        return qk != null
                ? new FullMatch(qk.q(), qk.k(), vExpr, null, qk.scale(), qk.scaleMode())
                : null;
    }

    private static QkScaleMatch matchScaledQk(
            HirExpr cand, Map<Integer, HirExpr> singleUseDefs, Set<Integer> usedDefs) {
        HirExpr resolved = resolveExpr(cand, singleUseDefs, usedDefs);
        HirExpr.Intrinsic in = HirMatchers.asTensorOp(resolved);
        if (in == null || in.meta().checkedType() != null || in.receiver() == null) {
            return null;
        }
        HirIntrinsic.TensorOp op = HirMatchers.tensorOp(in);
        TensorCallPlan p = op.plan();
        List<HirExpr> args = op.callArgs(in.args());

        // Pattern A: `OP_MATMUL_SCALE(q, k.transpose(-2, -1), scale)` (produced by
        // TensorO2Optimizer from `(Q @ K^T) * scale` or `scale * (Q @ K^T)`).
        if (p.kind() == OpKind.OP_MATMUL_SCALE
                && p.accumDtypeName() == null
                && "float".equals(p.dtypeName())) {
            HirExpr kExpr = unwrapLastTwoTranspose(args.get(0), singleUseDefs, usedDefs);
            return kExpr != null ? new QkScaleMatch(in.receiver(), kExpr, args.get(1), 0) : null;
        }

        // Pattern B: `OP_MATMUL(q_or_qScaled, k^T)` (unscaled or pre-scaled Q).
        HirExpr[] qk = matchRawQkTranspose(resolved, singleUseDefs, usedDefs);
        return qk != null ? unwrapPreScaledQ(qk[0], qk[1], singleUseDefs, usedDefs) : null;
    }

    private static QkScaleMatch unwrapPreScaledQ(
            HirExpr qCand,
            HirExpr kExpr,
            Map<Integer, HirExpr> singleUseDefs,
            Set<Integer> usedDefs) {
        HirExpr qRes = resolveExpr(qCand, singleUseDefs, new HashSet<>(usedDefs));
        HirExpr.Intrinsic qIn = HirMatchers.asTensorOp(qRes);
        if (qIn != null && qIn.meta().checkedType() == null && qIn.receiver() != null) {
            HirIntrinsic.TensorOp qOp = HirMatchers.tensorOp(qIn);
            TensorCallPlan qp = qOp.plan();
            if (qp.kind() == OpKind.OP_BINARY
                    && "MUL".equals(qp.opDetail())
                    && (qp.scalarOnRight() || qp.scalarOnLeft())) {
                HirExpr arg0 = qOp.callArgs(qIn.args()).get(0);
                HirExpr qInner = qp.scalarOnRight() ? qIn.receiver() : arg0;
                HirExpr scale = qp.scalarOnRight() ? arg0 : qIn.receiver();
                return new QkScaleMatch(qInner, kExpr, scale, 1);
            }
        }
        return new QkScaleMatch(qCand, kExpr, null, 2);
    }

    private static HirExpr[] matchRawQkTranspose(
            HirExpr expr, Map<Integer, HirExpr> singleUseDefs, Set<Integer> usedDefs) {
        HirExpr.Intrinsic in = HirMatchers.asTensorOp(expr);
        if (in == null || in.meta().checkedType() != null || in.receiver() == null) {
            return null;
        }
        HirIntrinsic.TensorOp op = HirMatchers.tensorOp(in);
        TensorCallPlan p = op.plan();
        if (p.kind() != OpKind.OP_MATMUL
                || p.accumDtypeName() != null
                || !"float".equals(p.dtypeName())) {
            return null;
        }
        HirExpr kExpr =
                unwrapLastTwoTranspose(op.callArgs(in.args()).get(0), singleUseDefs, usedDefs);
        return kExpr != null ? new HirExpr[] {in.receiver(), kExpr} : null;
    }

    private static HirExpr unwrapLastTwoTranspose(
            HirExpr cand, Map<Integer, HirExpr> singleUseDefs, Set<Integer> usedDefs) {
        HirExpr res = resolveExpr(cand, singleUseDefs, new HashSet<>(usedDefs));
        HirExpr.Intrinsic in = HirMatchers.asTensorOp(res);
        if (in == null || in.meta().checkedType() != null || in.receiver() == null) {
            return null;
        }
        TensorCallPlan p = HirMatchers.tensorOp(in).plan();
        int[] axes = p.resolvedAxes();
        int rank =
                p.targetShape() != null && p.targetShape().isFixedRank()
                        ? p.targetShape().fixedRank()
                        : -1;
        if (p.kind() != OpKind.VIEW_TRANSPOSE || axes == null || (rank != 2 && rank != 3)) {
            return null;
        }
        int a0 = axes[0] < 0 ? axes[0] + rank : axes[0];
        int a1 = axes[1] < 0 ? axes[1] + rank : axes[1];
        return ((a0 == rank - 2 && a1 == rank - 1) || (a0 == rank - 1 && a1 == rank - 2))
                ? in.receiver()
                : null;
    }

    private static boolean isLastAxisRank2Or3Softmax(TensorCallPlan smPlan) {
        int rank =
                smPlan.targetShape() != null && smPlan.targetShape().isFixedRank()
                        ? smPlan.targetShape().fixedRank()
                        : -1;
        int[] axes = smPlan.resolvedAxes();
        if ((rank != 2 && rank != 3) || axes == null || axes.length != 1) {
            return false;
        }
        int ax = axes[0] < 0 ? axes[0] + rank : axes[0];
        return ax == rank - 1;
    }

    private static HirExpr resolveExpr(
            HirExpr expr, Map<Integer, HirExpr> singleUseDefs, Set<Integer> usedDefs) {
        HirExpr cur = expr;
        while (cur instanceof HirExpr.VarRead vr) {
            int vid = vr.var().id();
            HirExpr rhs = singleUseDefs.get(vid);
            if (rhs == null || !usedDefs.add(vid)) {
                break;
            }
            cur = rhs;
        }
        return cur;
    }

    private static boolean isCandidateChainProducer(HirExpr expr, HirModule module) {
        HirExpr.Intrinsic in = HirMatchers.asTensorOp(expr);
        if (in == null || in.meta().checkedType() != null) {
            return false;
        }
        return switch (HirMatchers.tensorOp(in).plan().kind()) {
            case OP_SOFTMAX,
                    OP_MATMUL_NT,
                    OP_MATMUL,
                    OP_MATMUL_SCALE,
                    OP_MATMUL_BIAS,
                    OP_BINARY,
                    VIEW_TRANSPOSE -> {
                for (HirExpr arg : in.args()) {
                    if (!isPureChainOperand(arg, module)) {
                        yield false;
                    }
                }
                yield in.receiver() == null || isPureChainOperand(in.receiver(), module);
            }
            default -> false;
        };
    }

    private static boolean isPureChainOperand(HirExpr expr, HirModule module) {
        return HirEffectAnalysis.isPureNothrowTerminating(expr, module)
                || isCandidateChainProducer(expr, module)
                || isNothrowViewChain(expr, module);
    }

    private static boolean readsAnyVar(HirExpr expr, Set<Integer> varIds) {
        if (expr == null || varIds.isEmpty()) {
            return false;
        }
        if (expr instanceof HirExpr.VarRead vr) {
            return varIds.contains(vr.var().id());
        }
        boolean[] found = {false};
        expr.forEachChild(c -> {
            if (!found[0] && readsAnyVar(c, varIds)) {
                found[0] = true;
            }
        });
        return found[0];
    }

    private static Map<Integer, Integer> countVarReadsInList(List<HirExpr> stmts) {
        Map<Integer, Integer> counts = new HashMap<>();
        for (HirExpr s : stmts) {
            accumReads(s, counts);
        }
        return counts;
    }

    private static void accumReads(HirExpr expr, Map<Integer, Integer> counts) {
        if (expr == null) {
            return;
        }
        if (expr instanceof HirExpr.VarRead vr) {
            counts.merge(vr.var().id(), 1, Integer::sum);
            return;
        }
        if (expr instanceof HirExpr.VarAssign va) {
            counts.merge(va.var().id(), 2, Integer::sum);
        }
        expr.forEachChild(c -> accumReads(c, counts));
    }
}
