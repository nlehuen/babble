package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import org.babblelang.analysis.DimAlgebra;
import org.babblelang.analysis.model.TensorCallPlan.OpKind;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.ir.egraph.EGraph;
import org.babblelang.ir.egraph.ENode;
import org.babblelang.ir.egraph.TensorInfo;
import org.babblelang.ir.egraph.TensorRules;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.opt.HirPurity;
import org.babblelang.opt.HirRewriter;

/**
 * Tensor shape, dtype, contiguity, and op-mapping helpers shared by {@link HirTensorLifter} ({@code
 * BIP085-D6}).
 */
final class HirTensorInfoInference {
    private HirTensorInfoInference() {}

    /**
     * Collects sound {@link TensorInfo} bindings for all function parameters and local {@code
     * def}/{@code var} tensors across {@code fn}, intersecting shapes across every {@code
     * VarAssign} of a mutable local so inner loops and inlined blocks retain outer tensor ranks and
     * dtypes.
     */
    static Map<Integer, TensorInfo> collectFunctionVarInfos(HirFunction fn) {
        Map<Integer, TensorInfo> infos = new HashMap<>();
        if (fn == null) {
            return infos;
        }
        for (HirParam p : fn.params()) {
            if (p.var() != null && p.checkedType() != null) {
                TensorInfo ti = parseTensorDescriptor(p.checkedType());
                if (ti != null) {
                    infos.put(p.var().id(), ti);
                }
            }
        }
        if (fn.body() == null) {
            return infos;
        }
        // Two passes settle simple chains like `var x = x0; x = x + r` without iterating forever.
        Set<Integer> poisoned = new HashSet<>();
        for (int pass = 0; pass < 2; pass++) {
            Map<Integer, TensorInfo> discovered = new HashMap<>();
            for (HirExpr stmt : fn.body()) {
                walkBindings(stmt, infos, discovered, poisoned);
            }
            for (Map.Entry<Integer, TensorInfo> e : discovered.entrySet()) {
                int vid = e.getKey();
                if (poisoned.contains(vid)) {
                    infos.remove(vid);
                } else if (!infos.containsKey(vid)) {
                    infos.put(vid, e.getValue());
                } else {
                    TensorInfo merged = mergeTensorInfo(infos.get(vid), e.getValue());
                    if (merged == null) {
                        poisoned.add(vid);
                        infos.remove(vid);
                    } else {
                        infos.put(vid, merged);
                    }
                }
            }
        }
        return infos;
    }

    private static void walkBindings(
            HirExpr expr,
            Map<Integer, TensorInfo> known,
            Map<Integer, TensorInfo> discovered,
            Set<Integer> poisoned) {
        if (expr == null) {
            return;
        }
        if (expr instanceof HirExpr.Def d && d.var() != null && d.value() != null) {
            int vid = d.var().id();
            TensorInfo ti = inferTensorInfo(d.value(), known, discovered);
            recordBinding(vid, ti, discovered, poisoned);
        } else if (expr instanceof HirExpr.VarAssign va
                && va.var() != null
                && va.operator() == null
                && va.value() != null) {
            int vid = va.var().id();
            TensorInfo ti = inferTensorInfo(va.value(), known, discovered);
            if (ti == null) {
                // Unknown assignment rhs may change rank/dtype: conservatively drop info.
                poisoned.add(vid);
            } else {
                recordBinding(vid, ti, discovered, poisoned);
            }
        }
        HirRewriter.rewriteChildren(
                expr,
                c -> {
                    walkBindings(c, known, discovered, poisoned);
                    return c;
                });
    }

    private static void recordBinding(
            int vid, TensorInfo ti, Map<Integer, TensorInfo> discovered, Set<Integer> poisoned) {
        if (ti == null || poisoned.contains(vid)) {
            return;
        }
        TensorInfo prev = discovered.get(vid);
        if (prev == null) {
            discovered.put(vid, ti);
        } else {
            TensorInfo merged = mergeTensorInfo(prev, ti);
            if (merged == null) {
                poisoned.add(vid);
                discovered.remove(vid);
            } else {
                discovered.put(vid, merged);
            }
        }
    }

    private static TensorInfo mergeTensorInfo(TensorInfo a, TensorInfo b) {
        if (a == null || b == null) {
            return null;
        }
        String dt = a.dtype() != null && a.dtype().equals(b.dtype()) ? a.dtype() : null;
        List<Integer> da = a.dims();
        List<Integer> db = b.dims();
        List<Integer> dims;
        if (da != null && db != null && da.size() == db.size()) {
            dims = new ArrayList<>(da.size());
            for (int i = 0; i < da.size(); i++) {
                int x = da.get(i);
                int y = db.get(i);
                dims.add(x == y ? x : -1);
            }
        } else {
            dims = null;
        }
        if (dt == null && dims == null) {
            return null;
        }
        return TensorInfo.leaf(dt, dims, false, a.contiguous() && b.contiguous());
    }

    private static TensorInfo inferTensorInfo(
            HirExpr expr, Map<Integer, TensorInfo> known, Map<Integer, TensorInfo> discovered) {
        if (expr instanceof HirExpr.VarRead vr) {
            TensorInfo ti = discovered.get(vr.var().id());
            return ti != null ? ti : known.get(vr.var().id());
        }
        return inferTensorInfo(expr, known);
    }

    static TensorInfo inferTensorInfo(HirExpr expr, Map<Integer, TensorInfo> varInfos) {
        if (expr == null) {
            return null;
        }
        if (expr instanceof HirExpr.VarRead vr) {
            return varInfos.get(vr.var().id());
        }
        if (expr instanceof HirExpr.TensorOp to && to.plan() != null) {
            return TensorInfo.leaf(
                    to.plan().dtypeName(),
                    extractStaticDims(to.plan().targetShape()),
                    false,
                    TensorOptPass.isKnownContiguousProducer(to));
        }
        if (expr instanceof HirExpr.If iff) {
            TensorInfo t = inferTensorInfo(iff.thenBranch(), varInfos);
            if (t != null) {
                return t;
            }
            return inferTensorInfo(iff.elseBranch(), varInfos);
        }
        if (expr instanceof HirExpr.Block blk && !blk.statements().isEmpty()) {
            return inferTensorInfo(blk.statements().get(blk.statements().size() - 1), varInfos);
        }
        return null;
    }

    static TensorInfo parseTensorDescriptor(String desc) {
        if (desc == null || !desc.startsWith("tensor|")) {
            return null;
        }
        int lastPipe = desc.lastIndexOf('|');
        if (lastPipe < 0) {
            return null;
        }
        String payload = desc.substring(lastPipe + 1);
        String[] parts = payload.split(":", -1);
        if (parts.length < 2) {
            return null;
        }
        String dt = "*".equals(parts[0]) ? null : parts[0];
        int rank = Integer.parseInt(parts[1]);
        if (rank < 0) {
            return TensorInfo.leaf(dt, null);
        }
        List<Integer> dims = new ArrayList<>(rank);
        if (parts.length >= 3 && !parts[2].isEmpty()) {
            for (String ds : parts[2].split(",", -1)) {
                dims.add(Integer.parseInt(ds));
            }
        } else {
            for (int i = 0; i < rank; i++) {
                dims.add(-1);
            }
        }
        return TensorInfo.leaf(dt, dims);
    }

    static List<Integer> extractStaticDims(TensorShape shape) {
        if (shape == null || !shape.isFixedRank()) {
            return null;
        }
        List<Integer> dims = new ArrayList<>(shape.fixedRank());
        for (ShapeItem item : shape.items()) {
            if (item instanceof ShapeItem.Axis ax) {
                OptionalLong c = DimAlgebra.tryConstEval(ax.dim());
                dims.add(c.isPresent() && c.getAsLong() >= 0 ? (int) c.getAsLong() : -1);
            } else {
                return null;
            }
        }
        return dims;
    }

    static List<Integer> toAxisList(int[] axes) {
        if (axes == null || axes.length == 0) {
            return List.of();
        }
        List<Integer> list = new ArrayList<>(axes.length);
        for (int a : axes) {
            list.add(a);
        }
        return list;
    }

    static boolean isClassNothrow(EGraph graph, int classId) {
        for (ENode n : graph.nodesIn(classId)) {
            if (n.op() == ENode.Op.CONST) {
                return true;
            }
            TensorInfo ti = TensorRules.infoOf(n);
            if (ti != null && ti.nothrow()) {
                return true;
            }
        }
        return false;
    }

    static TensorInfo firstInfo(EGraph graph, int classId) {
        for (ENode n : graph.nodesIn(classId)) {
            TensorInfo ti = TensorRules.infoOf(n);
            if (ti != null) {
                return ti;
            }
        }
        return null;
    }

    static Double constDouble(HirExpr e) {
        return (e instanceof HirExpr.Const c && c.value() instanceof Number n)
                ? n.doubleValue()
                : null;
    }

    static Integer constInt(HirExpr e) {
        return (e instanceof HirExpr.Const c && c.value() instanceof Integer i) ? i : null;
    }

    static Object extractConstFill(OpKind kind, String dtype, List<HirExpr> args) {
        if (dtype == null) {
            return null;
        }
        if (kind == OpKind.FACTORY_ZEROS) {
            return switch (dtype) {
                case "int" -> 0;
                case "long" -> 0L;
                case "float" -> 0.0f;
                case "double" -> 0.0d;
                default -> null;
            };
        }
        if (kind == OpKind.FACTORY_ONES) {
            return switch (dtype) {
                case "int" -> 1;
                case "long" -> 1L;
                case "float" -> 1.0f;
                case "double" -> 1.0d;
                default -> null;
            };
        }
        if (kind == OpKind.FACTORY_FULL
                && args.size() == 1
                && args.get(0) instanceof HirExpr.Const c
                && c.value() instanceof Number n) {
            return switch (dtype) {
                case "int" -> n.intValue();
                case "long" -> n.longValue();
                case "float" -> n.floatValue();
                case "double" -> n.doubleValue();
                default -> null;
            };
        }
        return null;
    }

    static boolean isBroadcastCompatible(List<Integer> src, List<Integer> dst) {
        if (src == null || dst == null || src.size() > dst.size()) {
            return false;
        }
        int off = dst.size() - src.size();
        for (int i = 0; i < src.size(); i++) {
            int sd = src.get(i);
            int dd = dst.get(off + i);
            if (sd != dd && sd != 1) {
                return false;
            }
        }
        return true;
    }

    static long product(List<Integer> dims) {
        long p = 1L;
        for (int d : dims) {
            p *= d;
        }
        return p;
    }

    static boolean isStaticPositiveShape(List<Integer> dims) {
        if (dims == null || dims.isEmpty()) {
            return false;
        }
        for (int d : dims) {
            if (d <= 0) {
                return false;
            }
        }
        return true;
    }

    static ENode.Op mapUnaryOp(String detail) {
        if (detail == null) {
            return null;
        }
        return switch (detail) {
            case "NEG" -> ENode.Op.TENSOR_NEG;
            case "EXP" -> ENode.Op.TENSOR_EXP;
            case "LOG" -> ENode.Op.TENSOR_LOG;
            case "SQRT" -> ENode.Op.TENSOR_SQRT;
            case "RSQRT" -> ENode.Op.TENSOR_RSQRT;
            case "ABS" -> ENode.Op.TENSOR_ABS;
            case "SIN" -> ENode.Op.TENSOR_SIN;
            case "COS" -> ENode.Op.TENSOR_COS;
            case "TANH" -> ENode.Op.TENSOR_TANH;
            case "SILU" -> ENode.Op.TENSOR_SILU;
            case "SIGMOID" -> ENode.Op.TENSOR_SIGMOID;
            case "GELU" -> ENode.Op.TENSOR_GELU;
            default -> null;
        };
    }

    static ENode.Op mapBinaryOp(String detail) {
        if (detail == null) {
            return null;
        }
        return switch (detail) {
            case "ADD" -> ENode.Op.TENSOR_ADD;
            case "SUB" -> ENode.Op.TENSOR_SUB;
            case "MUL" -> ENode.Op.TENSOR_MUL;
            case "DIV" -> ENode.Op.TENSOR_DIV;
            case "MAX" -> ENode.Op.TENSOR_MAX;
            case "MIN" -> ENode.Op.TENSOR_MIN;
            case "POW" -> ENode.Op.TENSOR_POW;
            default -> null;
        };
    }

    static ENode.Op mapReduceOp(String detail) {
        if (detail == null) {
            return null;
        }
        return switch (detail) {
            case "SUM" -> ENode.Op.TENSOR_SUM;
            case "MEAN" -> ENode.Op.TENSOR_MEAN;
            case "MAX" -> ENode.Op.TENSOR_RMAX;
            case "MIN" -> ENode.Op.TENSOR_RMIN;
            case "PROD" -> ENode.Op.TENSOR_PROD;
            default -> null;
        };
    }

    static Map<Integer, Integer> countVarReadsInList(List<HirExpr> stmts) {
        Map<Integer, Integer> counts = new HashMap<>();
        for (HirExpr s : stmts) {
            walkReads(s, counts);
        }
        return counts;
    }

    private static void walkReads(HirExpr expr, Map<Integer, Integer> counts) {
        if (expr == null) {
            return;
        }
        if (expr instanceof HirExpr.VarRead vr) {
            counts.merge(vr.var().id(), 1, Integer::sum);
            return;
        }
        HirRewriter.rewriteChildren(
                expr,
                c -> {
                    walkReads(c, counts);
                    return c;
                });
    }

    static Set<Integer> collectMutatedVars(List<HirExpr> stmts) {
        Set<Integer> mutated = new HashSet<>();
        for (HirExpr s : stmts) {
            walkMutated(s, mutated);
        }
        return mutated;
    }

    private static void walkMutated(HirExpr expr, Set<Integer> mutated) {
        if (expr == null) {
            return;
        }
        if (expr instanceof HirExpr.VarAssign va) {
            mutated.add(va.var().id());
        }
        HirRewriter.rewriteChildren(
                expr,
                c -> {
                    walkMutated(c, mutated);
                    return c;
                });
    }

    static boolean containsLiterally(HirExpr expr) {
        if (expr == null) {
            return false;
        }
        if (expr instanceof HirExpr.Literally) {
            return true;
        }
        boolean[] found = {false};
        HirRewriter.rewriteChildren(
                expr,
                c -> {
                    if (!found[0] && containsLiterally(c)) {
                        found[0] = true;
                    }
                    return c;
                });
        return found[0];
    }

    static boolean isPureNothrowTensorExpr(HirExpr expr, HirModule module) {
        if (expr == null || HirPurity.isPureNothrowTerminating(expr, module)) {
            return true;
        }
        if (expr.meta().checkedType() != null) {
            return false;
        }
        if (expr instanceof HirExpr.If cond) {
            return isPureNothrowTensorExpr(cond.cond(), module)
                    && isPureNothrowTensorExpr(cond.thenBranch(), module)
                    && isPureNothrowTensorExpr(cond.elseBranch(), module);
        }
        if (expr instanceof HirExpr.Block b && b.isTransparentSingleExpr()) {
            return isPureNothrowTensorExpr(b.statements().get(0), module);
        }
        if (expr instanceof HirExpr.TensorOp to
                && to.plan() != null
                && to.plan().kind() == OpKind.OP_BINARY
                && (to.plan().scalarOnLeft() || to.plan().scalarOnRight())) {
            String dt = to.plan().dtypeName();
            String op = to.plan().opDetail();
            return ("float".equals(dt) || "double".equals(dt))
                    && ("ADD".equals(op) || "SUB".equals(op) || "MUL".equals(op))
                    && isPureNothrowTensorExpr(to.target(), module)
                    && to.args().size() == 1
                    && isPureNothrowTensorExpr(to.args().get(0), module);
        }
        return false;
    }
}
