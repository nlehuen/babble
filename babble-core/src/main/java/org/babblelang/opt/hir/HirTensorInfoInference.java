package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import org.babblelang.analysis.model.TensorCallPlan.OpKind;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.analysis.types.DimAlgebra;
import org.babblelang.ir.egraph.EGraph;
import org.babblelang.ir.egraph.ENode;
import org.babblelang.ir.egraph.TensorInfo;
import org.babblelang.ir.egraph.TensorRules;
import org.babblelang.ir.egraph.TensorSymbolicShape;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.ir.hir.HirMatchers;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirTensorSymMeta;
import org.babblelang.opt.HirEffectAnalysis;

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
        return collectFunctionVarInfos(fn, null);
    }

    static Map<Integer, TensorInfo> collectFunctionVarInfos(HirFunction fn, HirModule module) {
        Map<Integer, TensorInfo> infos = new HashMap<>();
        if (fn == null) {
            return infos;
        }
        HirTensorSymMeta symMeta = module != null ? module.tensorSymMeta() : HirTensorSymMeta.EMPTY;
        List<DimConstraint> constraints = symMeta.dimConstraints();
        for (HirParam p : fn.params()) {
            if (p.var() == null) {
                continue;
            }
            HirTensorSymMeta.TensorTypeMeta tm = symMeta.varTensor(p.var().id());
            if (tm != null && tm.shape() != null && tm.shape().isFixedRank()) {
                List<DimExpr> sym = TensorSymbolicShape.fromShape(tm.shape());
                infos.put(
                        p.var().id(),
                        TensorInfo.leaf(tm.dtype(), extractStaticDims(tm.shape()))
                                .withSymDims(sym));
            } else if (p.checkedType() != null) {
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
                walkBindings(stmt, infos, discovered, poisoned, module, constraints);
            }
            for (Map.Entry<Integer, TensorInfo> e : discovered.entrySet()) {
                int vid = e.getKey();
                if (poisoned.contains(vid)) {
                    infos.remove(vid);
                } else if (!infos.containsKey(vid)) {
                    infos.put(vid, e.getValue());
                } else {
                    TensorInfo merged = mergeTensorInfo(infos.get(vid), e.getValue(), constraints);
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
            Set<Integer> poisoned,
            HirModule module,
            List<DimConstraint> constraints) {
        if (expr == null) {
            return;
        }
        if (expr instanceof HirExpr.Def d && d.var() != null && d.value() != null) {
            int vid = d.var().id();
            TensorInfo ti = inferTensorInfo(d.value(), known, discovered, module);
            if (ti == null && module != null) {
                HirTensorSymMeta.TensorTypeMeta tm = module.tensorSymMeta().varTensor(vid);
                if (tm != null && tm.shape() != null && tm.shape().isFixedRank()) {
                    ti =
                            TensorInfo.leaf(tm.dtype(), extractStaticDims(tm.shape()))
                                    .withSymDims(TensorSymbolicShape.fromShape(tm.shape()));
                }
            }
            recordBinding(vid, ti, discovered, poisoned, constraints);
        } else if (expr instanceof HirExpr.VarAssign va
                && va.var() != null
                && va.operator() == null
                && va.value() != null) {
            int vid = va.var().id();
            TensorInfo ti = inferTensorInfo(va.value(), known, discovered, module);
            if (ti == null) {
                // Unknown assignment rhs may change rank/dtype: conservatively drop info.
                poisoned.add(vid);
            } else {
                recordBinding(vid, ti, discovered, poisoned, constraints);
            }
        }
        expr.forEachChild(c -> walkBindings(c, known, discovered, poisoned, module, constraints));
    }

    private static void recordBinding(
            int vid,
            TensorInfo ti,
            Map<Integer, TensorInfo> discovered,
            Set<Integer> poisoned,
            List<DimConstraint> constraints) {
        if (ti == null || poisoned.contains(vid)) {
            return;
        }
        TensorInfo prev = discovered.get(vid);
        if (prev == null) {
            discovered.put(vid, ti);
        } else {
            TensorInfo merged = mergeTensorInfo(prev, ti, constraints);
            if (merged == null) {
                poisoned.add(vid);
                discovered.remove(vid);
            } else {
                discovered.put(vid, merged);
            }
        }
    }

    private static TensorInfo mergeTensorInfo(
            TensorInfo a, TensorInfo b, List<DimConstraint> constraints) {
        if (a == null || b == null) {
            return null;
        }
        String dt = a.dtype() != null && a.dtype().equals(b.dtype()) ? a.dtype() : null;
        List<Integer> da = a.dims();
        List<Integer> db = b.dims();
        List<Integer> dims;
        List<DimExpr> symDims = null;
        if (da != null && db != null && da.size() == db.size()) {
            dims = new ArrayList<>(da.size());
            for (int i = 0; i < da.size(); i++) {
                int x = da.get(i);
                int y = db.get(i);
                dims.add(x == y ? x : -1);
            }
            List<DimExpr> sa = a.effectiveSymDims();
            List<DimExpr> sb = b.effectiveSymDims();
            if (sa != null && sb != null && sa.size() == sb.size()) {
                List<DimExpr> mergedSym = new ArrayList<>(sa.size());
                boolean anySym = false;
                for (int i = 0; i < sa.size(); i++) {
                    DimExpr xa = sa.get(i);
                    DimExpr yb = sb.get(i);
                    if (xa != null
                            && yb != null
                            && !xa.hasDyn()
                            && !yb.hasDyn()
                            && DimAlgebra.areEquivalent(xa, yb, constraints)) {
                        mergedSym.add(xa);
                        anySym |= DimAlgebra.tryConstEval(xa).isEmpty();
                    } else {
                        mergedSym.add(TensorShape.DYN_DIM);
                    }
                }
                if (anySym) {
                    symDims = List.copyOf(mergedSym);
                }
            }
        } else {
            dims = null;
        }
        if (dt == null && dims == null) {
            return null;
        }
        TensorInfo leaf = TensorInfo.leaf(dt, dims, false, a.contiguous() && b.contiguous());
        return symDims != null ? leaf.withSymDims(symDims) : leaf;
    }

    private static TensorInfo inferTensorInfo(
            HirExpr expr,
            Map<Integer, TensorInfo> known,
            Map<Integer, TensorInfo> discovered,
            HirModule module) {
        if (expr instanceof HirExpr.VarRead vr) {
            TensorInfo ti = discovered.get(vr.var().id());
            return ti != null ? ti : known.get(vr.var().id());
        }
        return inferTensorInfo(expr, known, module);
    }

    static TensorInfo inferTensorInfo(HirExpr expr, Map<Integer, TensorInfo> varInfos) {
        return inferTensorInfo(expr, varInfos, null);
    }

    static TensorInfo inferTensorInfo(
            HirExpr expr, Map<Integer, TensorInfo> varInfos, HirModule module) {
        if (expr == null) {
            return null;
        }
        if (expr instanceof HirExpr.VarRead vr) {
            TensorInfo ti = varInfos.get(vr.var().id());
            if (ti != null) {
                return ti;
            }
            return null;
        }
        HirExpr.Intrinsic toIn = HirMatchers.asTensorOp(expr);
        if (toIn != null) {
            HirIntrinsic.TensorOp to = HirMatchers.tensorOp(toIn);
            if (to.plan() != null) {
                List<DimExpr> sym = TensorSymbolicShape.fromShape(to.plan().targetShape());
                TensorInfo leaf =
                        TensorInfo.leaf(
                                to.plan().dtypeName(),
                                extractStaticDims(to.plan().targetShape()),
                                false,
                                TensorOptPass.isKnownContiguousProducer(toIn));
                return sym != null ? leaf.withSymDims(sym) : leaf;
            }
        }
        HirExpr.FieldGet fg = HirMatchers.asThisFieldGet(expr);
        if (fg != null && module != null) {
            HirFieldTarget.ThisField tf = HirMatchers.thisField(fg);
            if (tf.immutableField()) {
                String recvTypeId =
                        tf.classId() >= 0
                                ? module.tensorSymMeta().classTypeId(tf.classId())
                                : resolveNominalTypeId(fg.receiver(), module.tensorSymMeta());
                if (recvTypeId != null) {
                    HirTensorSymMeta.TensorTypeMeta tm =
                            module.tensorSymMeta().fieldTensor(recvTypeId, tf.memberName());
                    if (tm != null && tm.shape() != null && tm.shape().isFixedRank()) {
                        List<DimExpr> sym = TensorSymbolicShape.fromShape(tm.shape());
                        // Only attach symbolic `This`-rooted field shapes when receiver is `this`
                        // so unrelated instances never conflate `this.D`.
                        boolean attachSym =
                                sym != null
                                        && (fg.receiver() instanceof HirExpr.ThisRef
                                                || !TensorSymbolicShape.hasSymbolicAxis(sym));
                        TensorInfo leaf =
                                TensorInfo.leaf(tm.dtype(), extractStaticDims(tm.shape()));
                        return attachSym ? leaf.withSymDims(sym) : leaf;
                    }
                }
            }
        }
        if (expr instanceof HirExpr.If iff) {
            TensorInfo t = inferTensorInfo(iff.thenBranch(), varInfos, module);
            if (t != null) {
                return t;
            }
            return inferTensorInfo(iff.elseBranch(), varInfos, module);
        }
        if (expr instanceof HirExpr.Block blk && !blk.statements().isEmpty()) {
            return inferTensorInfo(
                    blk.statements().get(blk.statements().size() - 1), varInfos, module);
        }
        return null;
    }

    static String resolveNominalTypeId(HirExpr expr, HirTensorSymMeta symMeta) {
        if (expr == null || symMeta == null || symMeta.isEmpty()) {
            return null;
        }
        if (expr instanceof HirExpr.ThisRef tr) {
            return symMeta.classTypeId(tr.enclosingClassId());
        }
        if (expr instanceof HirExpr.VarRead vr && vr.var() != null) {
            return symMeta.varTypeId(vr.var().id());
        }
        if (expr instanceof HirExpr.FieldGet fg) {
            return switch (fg.target()) {
                case HirFieldTarget.ThisField tf when tf.immutableField() -> {
                    String parent =
                            tf.classId() >= 0
                                    ? symMeta.classTypeId(tf.classId())
                                    : resolveNominalTypeId(fg.receiver(), symMeta);
                    yield symMeta.fieldTypeId(parent, tf.memberName());
                }
                case HirFieldTarget.DynamicMember dm when !dm.safe() ->
                        symMeta.fieldTypeId(
                                resolveNominalTypeId(fg.receiver(), symMeta), dm.memberName());
                default -> null;
            };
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
        expr.forEachChild(c -> walkReads(c, counts));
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
        expr.forEachChild(c -> walkMutated(c, mutated));
    }

    static boolean containsLiterally(HirExpr expr) {
        if (expr == null) {
            return false;
        }
        if (expr instanceof HirExpr.Literally) {
            return true;
        }
        boolean[] found = {false};
        expr.forEachChild(c -> {
            if (!found[0] && containsLiterally(c)) {
                found[0] = true;
            }
        });
        return found[0];
    }

    static boolean isPureNothrowTensorExpr(HirExpr expr, HirModule module) {
        if (expr == null || HirEffectAnalysis.isPureNothrowTerminating(expr, module)) {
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
        HirExpr.Intrinsic in = HirMatchers.asTensorOp(expr);
        if (in != null) {
            HirIntrinsic.TensorOp to = HirMatchers.tensorOp(in);
            if (to.plan() != null
                    && to.plan().kind() == OpKind.VIEW_UNSQUEEZE
                    && isPureNothrowTensorExpr(in.receiver(), module)) {
                List<HirExpr> callArgs = to.callArgs(in.args());
                return callArgs.isEmpty()
                        || (callArgs.size() == 1 && callArgs.get(0) instanceof HirExpr.Const);
            }
            if (to.plan() != null
                    && to.plan().kind() == OpKind.OP_BINARY
                    && (to.plan().scalarOnLeft() || to.plan().scalarOnRight())) {
                String dt = to.plan().dtypeName();
                String op = to.plan().opDetail();
                List<HirExpr> callArgs = to.callArgs(in.args());
                return ("float".equals(dt) || "double".equals(dt))
                        && ("ADD".equals(op) || "SUB".equals(op) || "MUL".equals(op))
                        && isPureNothrowTensorExpr(in.receiver(), module)
                        && callArgs.size() == 1
                        && isPureNothrowTensorExpr(callArgs.get(0), module);
            }
        }
        return false;
    }
}
