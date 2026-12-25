package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorCallPlan.OpKind;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.ir.egraph.EGraph;
import org.babblelang.ir.egraph.ENode;
import org.babblelang.ir.egraph.TensorInfo;
import org.babblelang.ir.egraph.TensorRules;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.ir.hir.HirVar;

/**
 * Lowers extracted tensor {@link EGraph.ExtractedDag}s back into verified, Wasm-portable {@link
 * HirExpr.TensorOp} trees while memoizing shared e-classes via {@code $cse} {@link HirExpr.Def}
 * bindings so multi-use subgraphs are never duplicated ({@code BIP076-D3}, {@code BIP076-P3}).
 */
final class HirTensorLowerer {
    private final Map<String, HirExpr> leaves;
    private final Map<ENode, HirExpr.Intrinsic> origOps;
    private final HirDimBindingTable dimBindings;
    private final int ownerMethodId;
    private final int[] nextVarId;
    private final Map<Integer, HirVar> emittedClasses = new HashMap<>();
    private final List<HirVar> cseVars = new ArrayList<>();
    private int nextTempIdx = 0;

    HirTensorLowerer(
            Map<String, HirExpr> leaves,
            Map<ENode, HirExpr.Intrinsic> origOps,
            HirDimBindingTable dimBindings,
            int ownerMethodId,
            int[] nextVarId) {
        this.leaves = leaves;
        this.origOps = origOps;
        this.dimBindings = dimBindings;
        this.ownerMethodId = ownerMethodId;
        this.nextVarId = nextVarId;
    }

    /**
     * Lowers a lifted segment's live roots and preserved opaque defs into replacement statements.
     * Returns {@code null} if lowering fails or produces no improvement.
     */
    List<HirExpr> lowerSegment(
            HirTensorLifter.LiftedSegment seg, List<EGraph.ExtractedDag> bestDags) {
        Map<Integer, Integer> refCounts = countDagReferences(bestDags);
        List<HirExpr> stmts = new ArrayList<>();
        int rootIdx = 0;
        for (HirTensorLifter.SegmentStep step : seg.steps) {
            switch (step.kind()) {
                case PRESERVED_OPAQUE_DEF -> stmts.add(step.originalStmt());
                case LIFTED_DEF -> {
                    if (!step.liveRoot()) {
                        continue;
                    }
                    EGraph.ExtractedDag dag = bestDags.get(rootIdx++);
                    List<HirExpr> pendingCse = new ArrayList<>();
                    int line = step.defNode().meta().line();
                    HirExpr rhs = lowerDag(dag, refCounts, pendingCse, line, true);
                    if (rhs == null) {
                        return null;
                    }
                    stmts.addAll(pendingCse);
                    HirExpr.Def oldDef = step.defNode();
                    stmts.add(
                            new HirExpr.Def(
                                    oldDef.name(),
                                    oldDef.target(),
                                    oldDef.var(),
                                    rhs,
                                    oldDef.meta()));
                    if (oldDef.var() != null) {
                        emittedClasses.putIfAbsent(dag.classId(), oldDef.var());
                    }
                }
                case TAIL_EXPR -> {
                    EGraph.ExtractedDag dag = bestDags.get(rootIdx++);
                    List<HirExpr> pendingCse = new ArrayList<>();
                    int line = step.originalStmt().meta().line();
                    HirExpr expr = lowerDag(dag, refCounts, pendingCse, line, false);
                    if (expr == null) {
                        return null;
                    }
                    stmts.addAll(pendingCse);
                    stmts.add(expr);
                }
                case TAIL_RETURN -> {
                    EGraph.ExtractedDag dag = bestDags.get(rootIdx++);
                    HirExpr.Return ret = (HirExpr.Return) step.originalStmt();
                    List<HirExpr> pendingCse = new ArrayList<>();
                    int line = ret.meta().line();
                    HirExpr val = lowerDag(dag, refCounts, pendingCse, line, false);
                    if (val == null) {
                        return null;
                    }
                    stmts.addAll(pendingCse);
                    stmts.add(new HirExpr.Return(val, ret.meta()));
                }
            }
        }
        if (cseVars.isEmpty()) {
            return stmts;
        }
        int line = stmts.get(0).meta().line();
        HirExpr last = stmts.get(stmts.size() - 1);
        ExprMeta blockMeta =
                last instanceof HirExpr.Def || last instanceof HirExpr.Return
                        ? ExprMeta.of(line, PrimitiveKind.NONE)
                        : last.meta().withWideningRank(-1);
        return List.of(
                new HirExpr.Block(
                        stmts, false, new String[0], List.copyOf(cseVars), -1, blockMeta));
    }

    /** Lowers a single standalone extracted DAG expression. */
    HirExpr lowerStandalone(EGraph.ExtractedDag bestDag, HirExpr origExpr) {
        Map<Integer, Integer> refCounts = countDagReferences(List.of(bestDag));
        List<HirExpr> pendingCse = new ArrayList<>();
        int line = origExpr.meta().line();
        HirExpr lowered = lowerDag(bestDag, refCounts, pendingCse, line, false);
        if (lowered == null) {
            return null;
        }
        if (cseVars.isEmpty() && pendingCse.isEmpty()) {
            return lowered;
        }
        List<HirExpr> stmts = new ArrayList<>(pendingCse.size() + 1);
        stmts.addAll(pendingCse);
        stmts.add(lowered);
        return new HirExpr.Block(
                stmts,
                false,
                new String[0],
                List.copyOf(cseVars),
                origExpr.meta().wideningRank(),
                origExpr.meta());
    }

    // ---------------------------------------------------------------- DAG lowering + CSE

    private Map<Integer, Integer> countDagReferences(List<EGraph.ExtractedDag> roots) {
        Map<Integer, Integer> counts = new HashMap<>();
        Set<Integer> expanded = new HashSet<>();
        for (EGraph.ExtractedDag r : roots) {
            countRec(r, counts, expanded);
        }
        return counts;
    }

    private void countRec(
            EGraph.ExtractedDag dag, Map<Integer, Integer> counts, Set<Integer> expanded) {
        counts.merge(dag.classId(), 1, Integer::sum);
        if (!expanded.add(dag.classId())) {
            return;
        }
        for (EGraph.ExtractedDag child : dag.children()) {
            countRec(child, counts, expanded);
        }
    }

    private HirExpr lowerDag(
            EGraph.ExtractedDag dag,
            Map<Integer, Integer> refCounts,
            List<HirExpr> pendingCse,
            int line,
            boolean isDirectDefRoot) {
        HirVar existing = emittedClasses.get(dag.classId());
        if (existing != null) {
            return new HirExpr.VarRead(
                    existing, ExprMeta.of(line, existing.primitiveKind(), false, false));
        }

        ENode n = dag.node();
        HirExpr built = buildHirExpr(dag, refCounts, pendingCse, line);
        if (built == null) {
            return null;
        }

        int refs = refCounts.getOrDefault(dag.classId(), 0);
        if (!isDirectDefRoot && refs > 1 && shouldMemoizeNode(n, built)) {
            HirVar cse = freshDefVar("$cse", built.meta().kind());
            cseVars.add(cse);
            pendingCse.add(
                    new HirExpr.Def(
                            cse.name(),
                            new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1),
                            cse,
                            built,
                            ExprMeta.of(line, PrimitiveKind.NONE)));
            emittedClasses.put(dag.classId(), cse);
            return new HirExpr.VarRead(cse, ExprMeta.of(line, cse.primitiveKind(), false, false));
        }
        return built;
    }

    private boolean shouldMemoizeNode(ENode n, HirExpr built) {
        if (n.op() == ENode.Op.CONST) {
            return false;
        }
        if (n.op() == ENode.Op.OPAQUE) {
            return !(built instanceof HirExpr.VarRead
                    || built instanceof HirExpr.Const
                    || built instanceof HirExpr.NameRead
                    || built instanceof HirExpr.ThisRef);
        }
        return true;
    }

    private HirExpr buildHirExpr(
            EGraph.ExtractedDag dag,
            Map<Integer, Integer> refCounts,
            List<HirExpr> pendingCse,
            int line) {
        ENode n = dag.node();
        if (n.op() == ENode.Op.CONST) {
            boolean isStr = n.literal() instanceof String;
            boolean prim = n.kind().isPrimitive() || isStr;
            return new HirExpr.Const(n.literal(), ExprMeta.of(line, n.kind(), prim, isStr));
        }
        if (n.op() == ENode.Op.OPAQUE) {
            return leaves.get(n.symbol());
        }

        TensorInfo info = TensorRules.infoOf(n);
        if (info == null) {
            return null;
        }
        HirExpr.Intrinsic orig = origOps.get(n);
        int effLine = orig != null ? orig.meta().line() : line;
        ExprMeta meta = orig != null ? orig.meta() : ExprMeta.of(effLine, PrimitiveKind.NONE);

        return switch (n.op()) {
            case TENSOR_RMS_NORM, TENSOR_RMS_NORM_DIV -> {
                HirExpr x = lowerChild(dag, 0, refCounts, pendingCse, effLine);
                HirExpr w = lowerChild(dag, 1, refCounts, pendingCse, effLine);
                HirExpr eps = lowerChild(dag, 2, refCounts, pendingCse, effLine);
                if (anyNull(x, w, eps)) yield null;
                OpKind kind =
                        n.op() == ENode.Op.TENSOR_RMS_NORM_DIV
                                ? OpKind.OP_RMS_NORM_DIV
                                : OpKind.OP_RMS_NORM;
                TensorCallPlan plan =
                        new TensorCallPlan(
                                kind,
                                info.addsOne() ? "addsOne" : null,
                                info.dtype(),
                                null,
                                shapeFromInfo(info, orig),
                                toIntArray(info.axes()),
                                null,
                                null,
                                true,
                                false,
                                false,
                                false,
                                false,
                                false);
                yield HirExpr.Intrinsic.tensorOp(plan, x, List.of(), List.of(w, eps), false, meta);
            }
            case TENSOR_LAYER_NORM -> {
                HirExpr x = lowerChild(dag, 0, refCounts, pendingCse, effLine);
                HirExpr w = lowerChild(dag, 1, refCounts, pendingCse, effLine);
                HirExpr b = lowerChild(dag, 2, refCounts, pendingCse, effLine);
                HirExpr eps = lowerChild(dag, 3, refCounts, pendingCse, effLine);
                if (anyNull(x, w, b, eps)) yield null;
                TensorCallPlan plan =
                        new TensorCallPlan(
                                OpKind.OP_LAYER_NORM,
                                info.accumDtype(),
                                info.dtype(),
                                null,
                                shapeFromInfo(info, orig),
                                toIntArray(info.axes()),
                                null,
                                null,
                                true,
                                false,
                                false,
                                false,
                                false,
                                false);
                yield HirExpr.Intrinsic.tensorOp(
                        plan, x, List.of(), List.of(w, b, eps), false, meta);
            }
            case TENSOR_SOFTMAX -> {
                HirExpr x = lowerChild(dag, 0, refCounts, pendingCse, effLine);
                if (x == null) yield null;
                TensorCallPlan plan =
                        new TensorCallPlan(
                                OpKind.OP_SOFTMAX,
                                null,
                                info.dtype(),
                                null,
                                shapeFromInfo(info, orig),
                                toIntArray(info.axes()),
                                null,
                                null,
                                true,
                                false,
                                false,
                                false,
                                false,
                                false);
                yield HirExpr.Intrinsic.tensorOp(plan, x, List.of(), List.of(), false, meta);
            }
            case TENSOR_ADD_RMS_NORM, TENSOR_ADD_RMS_NORM_DIV -> {
                HirExpr x = lowerChild(dag, 0, refCounts, pendingCse, effLine);
                HirExpr r = lowerChild(dag, 1, refCounts, pendingCse, effLine);
                HirExpr w = lowerChild(dag, 2, refCounts, pendingCse, effLine);
                HirExpr eps = lowerChild(dag, 3, refCounts, pendingCse, effLine);
                if (anyNull(x, r, w, eps)) yield null;
                OpKind kind =
                        n.op() == ENode.Op.TENSOR_ADD_RMS_NORM_DIV
                                ? OpKind.OP_ADD_RMS_NORM_DIV
                                : OpKind.OP_ADD_RMS_NORM;
                TensorCallPlan plan =
                        new TensorCallPlan(
                                kind,
                                info.addsOne() ? "addsOne" : null,
                                info.dtype(),
                                null,
                                shapeFromInfo(info, orig),
                                toIntArray(info.axes()),
                                null,
                                null,
                                true,
                                false,
                                false,
                                false,
                                false,
                                false);
                yield HirExpr.Intrinsic.tensorOp(
                        plan, x, List.of(), List.of(r, w, eps), false, meta);
            }
            case TENSOR_ADD_LAYER_NORM -> {
                HirExpr x = lowerChild(dag, 0, refCounts, pendingCse, effLine);
                HirExpr r = lowerChild(dag, 1, refCounts, pendingCse, effLine);
                HirExpr w = lowerChild(dag, 2, refCounts, pendingCse, effLine);
                HirExpr b = lowerChild(dag, 3, refCounts, pendingCse, effLine);
                HirExpr eps = lowerChild(dag, 4, refCounts, pendingCse, effLine);
                if (anyNull(x, r, w, b, eps)) yield null;
                TensorCallPlan plan =
                        new TensorCallPlan(
                                OpKind.OP_ADD_LAYER_NORM,
                                info.accumDtype(),
                                info.dtype(),
                                null,
                                shapeFromInfo(info, orig),
                                toIntArray(info.axes()),
                                null,
                                null,
                                true,
                                false,
                                false,
                                false,
                                false,
                                false);
                yield HirExpr.Intrinsic.tensorOp(
                        plan, x, List.of(), List.of(r, w, b, eps), false, meta);
            }
            case TENSOR_MATMUL_NT, TENSOR_MATMUL_TN -> {
                HirExpr lhs = lowerChild(dag, 0, refCounts, pendingCse, effLine);
                HirExpr rhs = lowerChild(dag, 1, refCounts, pendingCse, effLine);
                if (anyNull(lhs, rhs)) yield null;
                OpKind k =
                        n.op() == ENode.Op.TENSOR_MATMUL_NT
                                ? OpKind.OP_MATMUL_NT
                                : OpKind.OP_MATMUL_TN;
                TensorCallPlan plan =
                        new TensorCallPlan(
                                k,
                                null,
                                info.dtype(),
                                info.accumDtype(),
                                shapeFromInfo(info, orig),
                                null,
                                null,
                                null,
                                false,
                                false,
                                false,
                                false,
                                false,
                                false);
                yield HirExpr.Intrinsic.tensorOp(plan, lhs, List.of(), List.of(rhs), false, meta);
            }
            case TENSOR_MATMUL_BIAS -> {
                HirExpr lhs = lowerChild(dag, 0, refCounts, pendingCse, effLine);
                HirExpr rhs = lowerChild(dag, 1, refCounts, pendingCse, effLine);
                HirExpr bias = lowerChild(dag, 2, refCounts, pendingCse, effLine);
                if (anyNull(lhs, rhs, bias)) yield null;
                TensorCallPlan plan =
                        new TensorCallPlan(
                                OpKind.OP_MATMUL_BIAS,
                                null,
                                info.dtype(),
                                info.accumDtype(),
                                shapeFromInfo(info, orig),
                                null,
                                null,
                                null,
                                false,
                                false,
                                false,
                                false,
                                false,
                                false);
                yield HirExpr.Intrinsic.tensorOp(
                        plan, lhs, List.of(), List.of(rhs, bias), false, meta);
            }
            case TENSOR_MATMUL_SCALE -> {
                HirExpr lhs = lowerChild(dag, 0, refCounts, pendingCse, effLine);
                HirExpr rhs = lowerChild(dag, 1, refCounts, pendingCse, effLine);
                HirExpr sc = lowerChild(dag, 2, refCounts, pendingCse, effLine);
                if (anyNull(lhs, rhs, sc)) yield null;
                TensorCallPlan plan =
                        new TensorCallPlan(
                                OpKind.OP_MATMUL_SCALE,
                                null,
                                info.dtype(),
                                info.accumDtype(),
                                shapeFromInfo(info, orig),
                                null,
                                null,
                                null,
                                false,
                                false,
                                false,
                                false,
                                false,
                                false);
                yield HirExpr.Intrinsic.tensorOp(
                        plan, lhs, List.of(), List.of(rhs, sc), false, meta);
            }
            case TENSOR_LOG_SOFTMAX -> {
                HirExpr x = lowerChild(dag, 0, refCounts, pendingCse, effLine);
                if (x == null) yield null;
                String mode = info.extra() instanceof String s ? s : "direct";
                TensorCallPlan plan =
                        new TensorCallPlan(
                                OpKind.OP_LOG_SOFTMAX,
                                mode,
                                info.dtype(),
                                null,
                                shapeFromInfo(info, orig),
                                toIntArray(info.axes()),
                                null,
                                null,
                                true,
                                false,
                                false,
                                false,
                                false,
                                false);
                yield HirExpr.Intrinsic.tensorOp(plan, x, List.of(), List.of(), false, meta);
            }
            case TENSOR_MATMUL -> {
                HirExpr lhs = lowerChild(dag, 0, refCounts, pendingCse, effLine);
                HirExpr rhs = lowerChild(dag, 1, refCounts, pendingCse, effLine);
                if (anyNull(lhs, rhs)) yield null;
                OpKind k = info.accumDtype() != null ? OpKind.OP_MATMUL_ACCUM : OpKind.OP_MATMUL;
                TensorCallPlan plan =
                        new TensorCallPlan(
                                k,
                                null,
                                info.dtype(),
                                info.accumDtype(),
                                shapeFromInfo(info, orig),
                                null,
                                null,
                                null,
                                false,
                                false,
                                false,
                                false,
                                false,
                                false);
                yield HirExpr.Intrinsic.tensorOp(plan, lhs, List.of(), List.of(rhs), false, meta);
            }
            case TENSOR_NEG,
                    TENSOR_EXP,
                    TENSOR_LOG,
                    TENSOR_SQRT,
                    TENSOR_RSQRT,
                    TENSOR_ABS,
                    TENSOR_SIN,
                    TENSOR_COS,
                    TENSOR_TANH,
                    TENSOR_SILU,
                    TENSOR_SIGMOID,
                    TENSOR_GELU -> {
                HirExpr x = lowerChild(dag, 0, refCounts, pendingCse, effLine);
                if (x == null) yield null;
                String opName = unaryDetail(n.op());
                TensorCallPlan plan =
                        orig != null
                                ? origPlan(orig)
                                : new TensorCallPlan(
                                        OpKind.OP_UNARY,
                                        opName,
                                        info.dtype(),
                                        null,
                                        shapeFromInfo(info, null),
                                        null,
                                        null,
                                        null,
                                        false,
                                        false,
                                        false,
                                        false,
                                        false,
                                        false);
                yield HirExpr.Intrinsic.tensorOp(plan, x, List.of(), List.of(), false, meta);
            }
            case TENSOR_ADD,
                    TENSOR_SUB,
                    TENSOR_MUL,
                    TENSOR_DIV,
                    TENSOR_MAX,
                    TENSOR_MIN,
                    TENSOR_POW -> {
                HirExpr l = lowerChild(dag, 0, refCounts, pendingCse, effLine);
                HirExpr r = lowerChild(dag, 1, refCounts, pendingCse, effLine);
                if (anyNull(l, r)) yield null;
                boolean lScalar = isScalarExpr(l);
                boolean rScalar = !lScalar && isScalarExpr(r);
                TensorCallPlan plan;
                if (orig != null
                        && (origPlan(orig).leftBroadcastMap() != null
                                || origPlan(orig).rightBroadcastMap() != null)
                        && !lScalar
                        && !rScalar) {
                    plan = origPlan(orig);
                } else {
                    plan =
                            new TensorCallPlan(
                                    OpKind.OP_BINARY,
                                    binaryDetail(n.op()),
                                    info.dtype(),
                                    null,
                                    shapeFromInfo(info, orig),
                                    null,
                                    null,
                                    null,
                                    false,
                                    false,
                                    false,
                                    lScalar,
                                    rScalar,
                                    false);
                }
                yield HirExpr.Intrinsic.tensorOp(plan, l, List.of(), List.of(r), false, meta);
            }
            case TENSOR_SUM, TENSOR_MEAN, TENSOR_RMAX, TENSOR_RMIN, TENSOR_PROD -> {
                HirExpr x = lowerChild(dag, 0, refCounts, pendingCse, effLine);
                if (x == null) yield null;
                TensorCallPlan plan =
                        orig != null
                                ? origPlan(orig)
                                : new TensorCallPlan(
                                        OpKind.OP_REDUCE,
                                        reduceDetail(n.op()),
                                        info.dtype(),
                                        null,
                                        shapeFromInfo(info, null),
                                        toIntArray(info.axes()),
                                        null,
                                        null,
                                        info.keepDims(),
                                        false,
                                        false,
                                        false,
                                        false,
                                        false);
                yield HirExpr.Intrinsic.tensorOp(plan, x, List.of(), List.of(), false, meta);
            }
            case TENSOR_TRANSPOSE -> {
                HirExpr x = lowerChild(dag, 0, refCounts, pendingCse, effLine);
                if (x == null) yield null;
                int[] axes = toIntArray(info.axes());
                TensorCallPlan plan =
                        orig != null
                                ? origPlan(orig)
                                : new TensorCallPlan(
                                        OpKind.VIEW_TRANSPOSE,
                                        null,
                                        info.dtype(),
                                        null,
                                        shapeFromInfo(info, null),
                                        axes,
                                        null,
                                        null,
                                        false,
                                        true,
                                        false,
                                        false,
                                        false,
                                        false);
                List<HirExpr> args =
                        List.of(intConst(axes[0], effLine), intConst(axes[1], effLine));
                yield HirExpr.Intrinsic.tensorOp(plan, x, List.of(), args, false, meta);
            }
            case TENSOR_PERMUTE -> {
                HirExpr x = lowerChild(dag, 0, refCounts, pendingCse, effLine);
                if (x == null) yield null;
                int[] axes = toIntArray(info.axes());
                TensorCallPlan plan =
                        new TensorCallPlan(
                                OpKind.VIEW_PERMUTE,
                                null,
                                info.dtype(),
                                null,
                                shapeFromInfo(info, orig),
                                axes,
                                null,
                                null,
                                false,
                                true,
                                false,
                                false,
                                false,
                                false);
                List<HirExpr> args = new ArrayList<>(axes.length);
                for (int ax : axes) {
                    args.add(intConst(ax, effLine));
                }
                yield HirExpr.Intrinsic.tensorOp(plan, x, List.of(), args, false, meta);
            }
            case TENSOR_RESHAPE -> {
                HirExpr x = lowerChild(dag, 0, refCounts, pendingCse, effLine);
                if (x == null) yield null;
                List<HirExpr> dims = lowerShapeDims(info, orig, effLine);
                if (dims == null) yield null;
                TensorShape sh = shapeFromInfo(info, orig);
                TensorCallPlan plan =
                        new TensorCallPlan(
                                OpKind.VIEW_RESHAPE,
                                null,
                                info.dtype(),
                                null,
                                sh,
                                null,
                                null,
                                null,
                                false,
                                true,
                                false,
                                false,
                                false,
                                false);
                yield HirExpr.Intrinsic.tensorOp(plan, x, dims, List.of(), false, meta);
            }
            case TENSOR_BROADCAST -> {
                HirExpr x = lowerChild(dag, 0, refCounts, pendingCse, effLine);
                if (x == null || info.dims() == null) yield null;
                List<HirExpr> dims = lowerShapeDims(info, orig, effLine);
                if (dims == null) yield null;
                if (!HirTensorInfoInference.isStaticPositiveShape(info.dims()) && orig != null) {
                    yield HirExpr.Intrinsic.tensorOp(
                            origPlan(orig), x, dims, List.of(), false, meta);
                }
                TensorShape sh = shapeFromInfo(info, orig);
                String staticTag =
                        HirTensorInfoInference.isStaticPositiveShape(info.dims()) ? null : "static";
                TensorCallPlan plan =
                        new TensorCallPlan(
                                OpKind.VIEW_BROADCAST,
                                null,
                                info.dtype(),
                                staticTag,
                                sh,
                                null,
                                null,
                                null,
                                false,
                                true,
                                false,
                                false,
                                false,
                                false);
                yield HirExpr.Intrinsic.tensorOp(plan, x, dims, List.of(), false, meta);
            }
            case TENSOR_FLATTEN -> {
                HirExpr x = lowerChild(dag, 0, refCounts, pendingCse, effLine);
                if (x == null) yield null;
                int[] axes = toIntArray(info.axes());
                TensorCallPlan plan =
                        orig != null
                                ? origPlan(orig)
                                : new TensorCallPlan(
                                        OpKind.VIEW_FLATTEN,
                                        null,
                                        info.dtype(),
                                        null,
                                        shapeFromInfo(info, null),
                                        axes,
                                        null,
                                        null,
                                        false,
                                        true,
                                        false,
                                        false,
                                        false,
                                        false);
                yield HirExpr.Intrinsic.tensorOp(plan, x, List.of(), List.of(), false, meta);
            }
            case TENSOR_CONTIGUOUS -> {
                HirExpr x = lowerChild(dag, 0, refCounts, pendingCse, effLine);
                if (x == null) yield null;
                TensorCallPlan plan =
                        orig != null
                                ? origPlan(orig)
                                : TensorCallPlan.simple(OpKind.OP_CONTIGUOUS, info.dtype(), false);
                yield HirExpr.Intrinsic.tensorOp(plan, x, List.of(), List.of(), false, meta);
            }
            case TENSOR_SLICE -> {
                HirExpr x = lowerChild(dag, 0, refCounts, pendingCse, effLine);
                if (x == null || !(info.extra() instanceof List<?> raw) || raw.size() != 3) {
                    yield null;
                }
                int[] axes = toIntArray(info.axes());
                if (axes.length != 1) yield null;
                int s = (Integer) raw.get(0);
                HirExpr endExpr;
                if (raw.get(1) instanceof Integer ei) {
                    endExpr = intConst(ei, effLine);
                } else if (raw.get(1) instanceof DimExpr de) {
                    endExpr = dimBindings.materializeDim(de, effLine);
                    if (endExpr == null && orig != null && origCallArgs(orig).size() >= 3) {
                        endExpr = origCallArgs(orig).get(2);
                    }
                    if (endExpr == null) yield null;
                } else {
                    yield null;
                }
                int st = (Integer) raw.get(2);
                TensorCallPlan plan =
                        new TensorCallPlan(
                                OpKind.VIEW_SLICE,
                                null,
                                info.dtype(),
                                null,
                                shapeFromInfo(info, orig),
                                axes,
                                null,
                                null,
                                false,
                                true,
                                false,
                                false,
                                false,
                                false);
                List<HirExpr> args =
                        List.of(
                                intConst(axes[0], effLine),
                                intConst(s, effLine),
                                endExpr,
                                intConst(st, effLine));
                yield HirExpr.Intrinsic.tensorOp(plan, x, List.of(), args, false, meta);
            }
            case TENSOR_CAST -> {
                HirExpr x = lowerChild(dag, 0, refCounts, pendingCse, effLine);
                if (x == null) yield null;
                String srcDt = info.extra() instanceof String s ? s : null;
                TensorCallPlan plan =
                        new TensorCallPlan(
                                OpKind.OP_CAST,
                                srcDt,
                                info.dtype(),
                                null,
                                shapeFromInfo(info, orig),
                                null,
                                null,
                                null,
                                false,
                                false,
                                false,
                                false,
                                false,
                                false);
                yield HirExpr.Intrinsic.tensorOp(plan, x, List.of(), List.of(), false, meta);
            }
            case TENSOR_CLAMP -> {
                HirExpr x = lowerChild(dag, 0, refCounts, pendingCse, effLine);
                if (x == null || !(info.extra() instanceof List<?> raw) || raw.size() != 2) {
                    yield null;
                }
                double lo = (Double) raw.get(0);
                double hi = (Double) raw.get(1);
                TensorCallPlan plan =
                        orig != null
                                ? origPlan(orig)
                                : new TensorCallPlan(
                                        OpKind.OP_CLAMP,
                                        null,
                                        info.dtype(),
                                        null,
                                        shapeFromInfo(info, null),
                                        null,
                                        null,
                                        null,
                                        false,
                                        false,
                                        false,
                                        false,
                                        false,
                                        false);
                List<HirExpr> args =
                        List.of(
                                scalarConstForDtype(info.dtype(), lo, effLine),
                                scalarConstForDtype(info.dtype(), hi, effLine));
                yield HirExpr.Intrinsic.tensorOp(plan, x, List.of(), args, false, meta);
            }
            case TENSOR_DOT -> {
                HirExpr l = lowerChild(dag, 0, refCounts, pendingCse, effLine);
                HirExpr r = lowerChild(dag, 1, refCounts, pendingCse, effLine);
                if (anyNull(l, r)) yield null;
                TensorCallPlan plan =
                        orig != null
                                ? origPlan(orig)
                                : new TensorCallPlan(
                                        OpKind.OP_DOT,
                                        null,
                                        info.dtype(),
                                        null,
                                        TensorShape.SCALAR,
                                        null,
                                        null,
                                        null,
                                        false,
                                        false,
                                        false,
                                        false,
                                        false,
                                        false);
                yield HirExpr.Intrinsic.tensorOp(plan, l, List.of(), List.of(r), false, meta);
            }
            case TENSOR_EINSUM -> {
                if (!(info.extra() instanceof String spec)) yield null;
                List<HirExpr> args = new ArrayList<>(dag.children().size());
                for (int i = 0; i < dag.children().size(); i++) {
                    HirExpr ch = lowerChild(dag, i, refCounts, pendingCse, effLine);
                    if (ch == null) yield null;
                    args.add(ch);
                }
                TensorCallPlan plan =
                        orig != null
                                ? origPlan(orig)
                                : new TensorCallPlan(
                                        OpKind.FACTORY_EINSUM,
                                        spec,
                                        info.dtype(),
                                        null,
                                        shapeFromInfo(info, null),
                                        null,
                                        null,
                                        null,
                                        false,
                                        false,
                                        false,
                                        false,
                                        false,
                                        false);
                yield HirExpr.Intrinsic.tensorOp(plan, null, List.of(), args, false, meta);
            }
            case TENSOR_WHERE -> {
                HirExpr c = lowerChild(dag, 0, refCounts, pendingCse, effLine);
                HirExpr a = lowerChild(dag, 1, refCounts, pendingCse, effLine);
                HirExpr b = lowerChild(dag, 2, refCounts, pendingCse, effLine);
                if (anyNull(c, a, b)) yield null;
                TensorCallPlan plan =
                        orig != null
                                ? origPlan(orig)
                                : new TensorCallPlan(
                                        OpKind.FACTORY_WHERE,
                                        null,
                                        info.dtype(),
                                        null,
                                        shapeFromInfo(info, null),
                                        null,
                                        null,
                                        null,
                                        false,
                                        false,
                                        false,
                                        false,
                                        false,
                                        false);
                yield HirExpr.Intrinsic.tensorOp(
                        plan, null, List.of(), List.of(c, a, b), false, meta);
            }
            case TENSOR_CONCAT -> {
                int[] axes = toIntArray(info.axes());
                if (axes.length != 1) yield null;
                List<HirExpr> args = new ArrayList<>(dag.children().size() + 1);
                args.add(intConst(axes[0], effLine));
                for (int i = 0; i < dag.children().size(); i++) {
                    HirExpr ch = lowerChild(dag, i, refCounts, pendingCse, effLine);
                    if (ch == null) yield null;
                    args.add(ch);
                }
                TensorCallPlan plan =
                        orig != null
                                ? origPlan(orig)
                                : new TensorCallPlan(
                                        OpKind.FACTORY_CONCAT,
                                        null,
                                        info.dtype(),
                                        null,
                                        shapeFromInfo(info, null),
                                        axes,
                                        null,
                                        null,
                                        false,
                                        false,
                                        false,
                                        false,
                                        false,
                                        false);
                yield HirExpr.Intrinsic.tensorOp(plan, null, List.of(), args, false, meta);
            }
            case TENSOR_FULL -> {
                if (info.dims() == null || info.extra() == null) yield null;
                List<HirExpr> dims = lowerShapeDims(info, orig, effLine);
                if (dims == null) yield null;
                TensorShape sh = shapeFromInfo(info, orig);
                if (isExactZero(info.extra())) {
                    TensorCallPlan plan =
                            TensorCallPlan.factory(OpKind.FACTORY_ZEROS, info.dtype(), sh);
                    yield HirExpr.Intrinsic.tensorOp(plan, null, dims, List.of(), false, meta);
                }
                if (isExactOne(info.extra())) {
                    TensorCallPlan plan =
                            TensorCallPlan.factory(OpKind.FACTORY_ONES, info.dtype(), sh);
                    yield HirExpr.Intrinsic.tensorOp(plan, null, dims, List.of(), false, meta);
                }
                TensorCallPlan plan = TensorCallPlan.factory(OpKind.FACTORY_FULL, info.dtype(), sh);
                HirExpr fillExpr = constExprForFill(info.extra(), effLine);
                yield HirExpr.Intrinsic.tensorOp(plan, null, dims, List.of(fillExpr), false, meta);
            }
            case TENSOR_EYE -> {
                if (info.dims() == null || info.dims().size() != 2) yield null;
                List<HirExpr> dims = lowerShapeDims(info, orig, effLine);
                if (dims == null) yield null;
                TensorCallPlan plan =
                        TensorCallPlan.factory(
                                OpKind.FACTORY_EYE, info.dtype(), shapeFromInfo(info, orig));
                yield HirExpr.Intrinsic.tensorOp(plan, null, dims, List.of(), false, meta);
            }
            case TENSOR_UNSQUEEZE, TENSOR_SQUEEZE -> {
                HirExpr x = lowerChild(dag, 0, refCounts, pendingCse, effLine);
                if (x == null) yield null;
                int[] axes = toIntArray(info.axes());
                OpKind kind =
                        n.op() == ENode.Op.TENSOR_UNSQUEEZE
                                ? OpKind.VIEW_UNSQUEEZE
                                : OpKind.VIEW_SQUEEZE;
                TensorCallPlan plan =
                        orig != null
                                ? origPlan(orig)
                                : new TensorCallPlan(
                                        kind,
                                        null,
                                        info.dtype(),
                                        null,
                                        shapeFromInfo(info, null),
                                        axes,
                                        null,
                                        null,
                                        false,
                                        true,
                                        false,
                                        false,
                                        false,
                                        false);
                List<HirExpr> args =
                        orig != null
                                ? origCallArgs(orig)
                                : (axes.length == 1 && axes[0] != -999
                                        ? List.of(intConst(axes[0], effLine))
                                        : List.of());
                yield HirExpr.Intrinsic.tensorOp(plan, x, List.of(), args, false, meta);
            }
            default -> null;
        };
    }

    private HirExpr lowerChild(
            EGraph.ExtractedDag parent,
            int idx,
            Map<Integer, Integer> refCounts,
            List<HirExpr> pendingCse,
            int line) {
        return lowerDag(parent.children().get(idx), refCounts, pendingCse, line, false);
    }

    private HirVar freshDefVar(String baseName, PrimitiveKind kind) {
        int id = nextVarId[0]++;
        return new HirVar(
                id,
                baseName + "#" + (nextTempIdx++),
                VariableKind.DEFINITION,
                ownerMethodId,
                kind,
                false,
                true,
                false,
                true,
                false,
                false);
    }

    private static boolean isScalarExpr(HirExpr e) {
        return e.meta().kind().isNumeric();
    }

    private static HirExpr scalarConstForDtype(String dtype, double v, int line) {
        if ("float".equals(dtype)) {
            return new HirExpr.Const(
                    (float) v, ExprMeta.of(line, PrimitiveKind.FLOAT, true, false));
        }
        if ("int".equals(dtype)) {
            return new HirExpr.Const((int) v, ExprMeta.of(line, PrimitiveKind.INT, true, false));
        }
        if ("long".equals(dtype)) {
            return new HirExpr.Const((long) v, ExprMeta.of(line, PrimitiveKind.LONG, true, false));
        }
        return new HirExpr.Const(v, ExprMeta.of(line, PrimitiveKind.DOUBLE, true, false));
    }

    private static HirExpr constExprForFill(Object val, int line) {
        if (val instanceof Integer i) {
            return new HirExpr.Const(i, ExprMeta.of(line, PrimitiveKind.INT, true, false));
        }
        if (val instanceof Long l) {
            return new HirExpr.Const(l, ExprMeta.of(line, PrimitiveKind.LONG, true, false));
        }
        if (val instanceof Float f) {
            return new HirExpr.Const(f, ExprMeta.of(line, PrimitiveKind.FLOAT, true, false));
        }
        if (val instanceof Double d) {
            return new HirExpr.Const(d, ExprMeta.of(line, PrimitiveKind.DOUBLE, true, false));
        }
        return new HirExpr.Const(val, ExprMeta.of(line, PrimitiveKind.NONE, false, false));
    }

    private static boolean isExactZero(Object v) {
        if (v instanceof Integer i) return i == 0;
        if (v instanceof Long l) return l == 0L;
        if (v instanceof Float f) return Float.floatToRawIntBits(f) == 0;
        if (v instanceof Double d) return Double.doubleToRawLongBits(d) == 0L;
        return false;
    }

    private static boolean isExactOne(Object v) {
        if (v instanceof Integer i) return i == 1;
        if (v instanceof Long l) return l == 1L;
        if (v instanceof Float f)
            return Float.floatToRawIntBits(f) == Float.floatToRawIntBits(1.0f);
        if (v instanceof Double d)
            return Double.doubleToRawLongBits(d) == Double.doubleToRawLongBits(1.0d);
        return false;
    }

    private static HirExpr intConst(int val, int line) {
        return new HirExpr.Const(val, ExprMeta.of(line, PrimitiveKind.INT, true, false));
    }

    private List<HirExpr> lowerShapeDims(TensorInfo info, HirExpr.Intrinsic orig, int effLine) {
        if (info != null && HirTensorInfoInference.isStaticPositiveShape(info.dims())) {
            List<HirExpr> out = new ArrayList<>(info.dims().size());
            for (int d : info.dims()) {
                out.add(intConst(d, effLine));
            }
            return out;
        }
        if (orig != null && origDims(orig) != null && !origDims(orig).isEmpty()) {
            return origDims(orig);
        }
        if (info != null && info.symDims() != null) {
            return dimBindings.materializeDims(info.symDims(), effLine);
        }
        return null;
    }

    private static TensorShape shapeFromInfo(TensorInfo info, HirExpr.Intrinsic orig) {
        if (orig != null && origPlan(orig) != null && origPlan(orig).targetShape() != null) {
            return origPlan(orig).targetShape();
        }
        if (info != null && info.symDims() != null) {
            return org.babblelang.ir.egraph.TensorSymbolicShape.toTensorShape(info.symDims());
        }
        if (info == null || info.dims() == null) {
            return TensorShape.DYN_RANK;
        }
        List<ShapeItem> items = new ArrayList<>(info.dims().size());
        for (int d : info.dims()) {
            items.add(
                    new ShapeItem.Axis(null, d >= 0 ? new DimExpr.Const(d) : TensorShape.DYN_DIM));
        }
        return new TensorShape(items);
    }

    private static boolean anyNull(HirExpr... exprs) {
        for (HirExpr e : exprs) {
            if (e == null) {
                return true;
            }
        }
        return false;
    }

    private static int[] toIntArray(List<Integer> list) {
        if (list == null || list.isEmpty()) {
            return new int[0];
        }
        int[] arr = new int[list.size()];
        for (int i = 0; i < list.size(); i++) {
            arr[i] = list.get(i);
        }
        return arr;
    }

    private static String unaryDetail(ENode.Op op) {
        return switch (op) {
            case TENSOR_NEG -> "NEG";
            case TENSOR_EXP -> "EXP";
            case TENSOR_LOG -> "LOG";
            case TENSOR_SQRT -> "SQRT";
            case TENSOR_RSQRT -> "RSQRT";
            case TENSOR_ABS -> "ABS";
            case TENSOR_SIN -> "SIN";
            case TENSOR_COS -> "COS";
            case TENSOR_TANH -> "TANH";
            case TENSOR_SILU -> "SILU";
            case TENSOR_SIGMOID -> "SIGMOID";
            case TENSOR_GELU -> "GELU";
            default -> throw new IllegalArgumentException("Unexpected unary tensor op: " + op);
        };
    }

    private static String binaryDetail(ENode.Op op) {
        return switch (op) {
            case TENSOR_ADD -> "ADD";
            case TENSOR_SUB -> "SUB";
            case TENSOR_MUL -> "MUL";
            case TENSOR_DIV -> "DIV";
            case TENSOR_MAX -> "MAX";
            case TENSOR_MIN -> "MIN";
            case TENSOR_POW -> "POW";
            default -> throw new IllegalArgumentException("Unexpected binary tensor op: " + op);
        };
    }

    private static String reduceDetail(ENode.Op op) {
        return switch (op) {
            case TENSOR_SUM -> "SUM";
            case TENSOR_MEAN -> "MEAN";
            case TENSOR_RMAX -> "MAX";
            case TENSOR_RMIN -> "MIN";
            case TENSOR_PROD -> "PROD";
            default -> throw new IllegalArgumentException("Unexpected reduce tensor op: " + op);
        };
    }

    private static TensorCallPlan origPlan(HirExpr.Intrinsic orig) {
        return orig != null ? ((HirIntrinsic.TensorOp) orig.op()).plan() : null;
    }

    private static List<HirExpr> origDims(HirExpr.Intrinsic orig) {
        return orig != null ? ((HirIntrinsic.TensorOp) orig.op()).dims(orig.args()) : List.of();
    }

    private static List<HirExpr> origCallArgs(HirExpr.Intrinsic orig) {
        return orig != null ? ((HirIntrinsic.TensorOp) orig.op()).callArgs(orig.args()) : List.of();
    }
}
