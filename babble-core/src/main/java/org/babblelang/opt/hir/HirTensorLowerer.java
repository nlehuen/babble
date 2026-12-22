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
import org.babblelang.ir.egraph.TensorRules;
import org.babblelang.ir.egraph.TensorRules.TensorInfo;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirVar;

/**
 * Lowers extracted tensor {@link EGraph.ExtractedDag}s back into verified, Wasm-portable {@link
 * HirExpr.TensorOp} trees while memoizing shared e-classes via {@code $cse} {@link HirExpr.Def}
 * bindings so multi-use subgraphs are never duplicated ({@code BIP076-D3}, {@code BIP076-P3}).
 */
final class HirTensorLowerer {
    private final Map<String, HirExpr> leaves;
    private final Map<ENode, HirExpr.TensorOp> origOps;
    private final int ownerMethodId;
    private final int[] nextVarId;
    private final Map<Integer, HirVar> emittedClasses = new HashMap<>();
    private final List<HirVar> cseVars = new ArrayList<>();
    private int nextTempIdx = 0;

    HirTensorLowerer(
            Map<String, HirExpr> leaves,
            Map<ENode, HirExpr.TensorOp> origOps,
            int ownerMethodId,
            int[] nextVarId) {
        this.leaves = leaves;
        this.origOps = origOps;
        this.ownerMethodId = ownerMethodId;
        this.nextVarId = nextVarId;
    }

    /** Computes DAG-shared cost across one or more roots (each canonical class counted once). */
    static int evaluateDagCost(List<EGraph.ExtractedDag> dags, EGraph.CostModel ignored) {
        Set<Integer> visited = new HashSet<>();
        int total = 0;
        for (EGraph.ExtractedDag dag : dags) {
            total = Math.min(1_000_000, total + sumUniqueDag(dag, visited));
        }
        return total;
    }

    private static int sumUniqueDag(EGraph.ExtractedDag dag, Set<Integer> visited) {
        if (!visited.add(dag.classId())) {
            return 0;
        }
        int cost = TensorRules.nodeSelfCost(dag.node());
        for (EGraph.ExtractedDag child : dag.children()) {
            cost = Math.min(1_000_000, cost + sumUniqueDag(child, visited));
        }
        return cost;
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
        HirExpr.TensorOp orig = origOps.get(n);
        int effLine = orig != null ? orig.meta().line() : line;
        ExprMeta meta = orig != null ? orig.meta() : ExprMeta.of(effLine, PrimitiveKind.NONE);

        return switch (n.op()) {
            case TENSOR_RMS_NORM, TENSOR_RMS_NORM_DIV -> {
                HirExpr x = lowerChild(dag, 0, refCounts, pendingCse, effLine);
                HirExpr w = lowerChild(dag, 1, refCounts, pendingCse, effLine);
                HirExpr eps = lowerChild(dag, 2, refCounts, pendingCse, effLine);
                if (x == null || w == null || eps == null) yield null;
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
                yield new HirExpr.TensorOp(plan, x, List.of(), List.of(w, eps), false, meta);
            }
            case TENSOR_LAYER_NORM -> {
                HirExpr x = lowerChild(dag, 0, refCounts, pendingCse, effLine);
                HirExpr w = lowerChild(dag, 1, refCounts, pendingCse, effLine);
                HirExpr b = lowerChild(dag, 2, refCounts, pendingCse, effLine);
                HirExpr eps = lowerChild(dag, 3, refCounts, pendingCse, effLine);
                if (x == null || w == null || b == null || eps == null) yield null;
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
                yield new HirExpr.TensorOp(plan, x, List.of(), List.of(w, b, eps), false, meta);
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
                yield new HirExpr.TensorOp(plan, x, List.of(), List.of(), false, meta);
            }
            case TENSOR_MATMUL -> {
                HirExpr lhs = lowerChild(dag, 0, refCounts, pendingCse, effLine);
                HirExpr rhs = lowerChild(dag, 1, refCounts, pendingCse, effLine);
                if (lhs == null || rhs == null) yield null;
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
                yield new HirExpr.TensorOp(plan, lhs, List.of(), List.of(rhs), false, meta);
            }
            case TENSOR_NEG,
                    TENSOR_EXP,
                    TENSOR_LOG,
                    TENSOR_SQRT,
                    TENSOR_RSQRT,
                    TENSOR_ABS,
                    TENSOR_SILU,
                    TENSOR_SIGMOID,
                    TENSOR_GELU -> {
                HirExpr x = lowerChild(dag, 0, refCounts, pendingCse, effLine);
                if (x == null) yield null;
                String opName = unaryDetail(n.op());
                TensorCallPlan plan =
                        orig != null
                                ? orig.plan()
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
                yield new HirExpr.TensorOp(plan, x, List.of(), List.of(), false, meta);
            }
            case TENSOR_ADD, TENSOR_SUB, TENSOR_MUL, TENSOR_DIV, TENSOR_MAX, TENSOR_MIN -> {
                HirExpr l = lowerChild(dag, 0, refCounts, pendingCse, effLine);
                HirExpr r = lowerChild(dag, 1, refCounts, pendingCse, effLine);
                if (l == null || r == null) yield null;
                boolean lScalar = isScalarExpr(l);
                boolean rScalar = !lScalar && isScalarExpr(r);
                TensorCallPlan plan;
                if (orig != null
                        && (orig.plan().leftBroadcastMap() != null
                                || orig.plan().rightBroadcastMap() != null)
                        && !lScalar
                        && !rScalar) {
                    plan = orig.plan();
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
                yield new HirExpr.TensorOp(plan, l, List.of(), List.of(r), false, meta);
            }
            case TENSOR_SUM, TENSOR_MEAN, TENSOR_RMAX -> {
                HirExpr x = lowerChild(dag, 0, refCounts, pendingCse, effLine);
                if (x == null) yield null;
                TensorCallPlan plan =
                        orig != null
                                ? orig.plan()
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
                yield new HirExpr.TensorOp(plan, x, List.of(), List.of(), false, meta);
            }
            case TENSOR_TRANSPOSE -> {
                HirExpr x = lowerChild(dag, 0, refCounts, pendingCse, effLine);
                if (x == null) yield null;
                int[] axes = toIntArray(info.axes());
                TensorCallPlan plan =
                        orig != null
                                ? orig.plan()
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
                yield new HirExpr.TensorOp(plan, x, List.of(), args, false, meta);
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
                yield new HirExpr.TensorOp(plan, x, List.of(), args, false, meta);
            }
            case TENSOR_RESHAPE -> {
                HirExpr x = lowerChild(dag, 0, refCounts, pendingCse, effLine);
                if (x == null) yield null;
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
                List<HirExpr> dims = new ArrayList<>();
                if (info.dims() != null) {
                    for (int d : info.dims()) {
                        dims.add(intConst(d, effLine));
                    }
                }
                yield new HirExpr.TensorOp(plan, x, dims, List.of(), false, meta);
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
                                ? orig.plan()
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
                                ? orig.args()
                                : (axes.length == 1 && axes[0] != -999
                                        ? List.of(intConst(axes[0], effLine))
                                        : List.of());
                yield new HirExpr.TensorOp(plan, x, List.of(), args, false, meta);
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

    private static HirExpr intConst(int val, int line) {
        return new HirExpr.Const(val, ExprMeta.of(line, PrimitiveKind.INT, true, false));
    }

    private static TensorShape shapeFromInfo(TensorInfo info, HirExpr.TensorOp orig) {
        if (orig != null && orig.plan() != null && orig.plan().targetShape() != null) {
            return orig.plan().targetShape();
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
            default -> throw new IllegalArgumentException("Unexpected binary tensor op: " + op);
        };
    }

    private static String reduceDetail(ENode.Op op) {
        return switch (op) {
            case TENSOR_SUM -> "SUM";
            case TENSOR_MEAN -> "MEAN";
            case TENSOR_RMAX -> "MAX";
            default -> throw new IllegalArgumentException("Unexpected reduce tensor op: " + op);
        };
    }
}
