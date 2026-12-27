package org.babblelang.opt.hir;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorCallPlan.OpKind;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.DimRoot;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.types.DimAlgebra;
import org.babblelang.ir.egraph.TensorInfo;
import org.babblelang.ir.egraph.TensorSymbolicShape;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirTensorSymMeta;

/**
 * Per-segment symbolic dimension binding table for {@link HirTensorLifter} and {@link
 * HirTensorLowerer} ({@code BIP087-D3}, {@code BIP087-D5}):
 *
 * <ul>
 *   <li>Maps canonical {@link DimExpr}s to pure, {@code nothrow} runtime {@link HirExpr}s so
 *       synthesized or commuted symbolic views/factories can be lowered cleanly.
 *   <li>Unifies inlined generic {@link DimExpr.Var}s with caller symbolic paths via {@code
 *       META_DIM(x, ax)} or {@code VarRead} runtime dim args without coupling {@code InlinePass}.
 *   <li>Tracks strictly positive ({@code >= 1}) dim atoms from {@link IntBounds} ({@code int(> 0)}
 *       and {@code HirSccpPass} bounds) to prove symbolic {@code nonEmpty}.
 * </ul>
 */
final class HirDimBindingTable {
    private final Map<DimExpr, HirExpr> exprForDim = new HashMap<>();
    private final Map<TypeVar, DimExpr> inlinedVarSubst = new HashMap<>();
    private final Set<DimExpr> positiveAtoms = new HashSet<>();
    private final Map<Integer, DimExpr> dimForVarId = new HashMap<>();
    private final List<DimConstraint> constraints;

    HirDimBindingTable(HirModule module) {
        HirTensorSymMeta symMeta = module != null ? module.tensorSymMeta() : HirTensorSymMeta.EMPTY;
        this.constraints = symMeta.dimConstraints();
    }

    List<DimConstraint> constraints() {
        return constraints;
    }

    /**
     * Records any runtime dim bindings and {@link IntBounds} positivity facts visible on a
     * non-tensor local {@code def} or {@code HirExpr.TensorOp} dim argument.
     */
    void observeRuntimeDim(
            DimExpr dim, HirExpr runtimeExpr, HirModule module, Map<Integer, TensorInfo> varInfos) {
        if (dim == null || dim.hasDyn() || runtimeExpr == null) {
            return;
        }
        DimExpr canon = TensorSymbolicShape.canonicalizeDim(dim, constraints);
        if (TensorOptPass.isPureNothrowDims(List.of(runtimeExpr), module)) {
            HirExpr prev = exprForDim.get(canon);
            if (prev == null || (isMetaDimExpr(prev) && !isMetaDimExpr(runtimeExpr))) {
                exprForDim.put(canon, runtimeExpr);
            }
        }
        if (runtimeExpr instanceof HirExpr.VarRead vr && vr.var() != null) {
            dimForVarId.putIfAbsent(vr.var().id(), canon);
            if (module != null
                    && HirTensorSymMeta.isStrictlyPositive(
                            module.tensorSymMeta().varBounds(vr.var().id()))) {
                positiveAtoms.add(canon);
            }
        }
        if (runtimeExpr.meta() != null
                && HirTensorSymMeta.isStrictlyPositive(runtimeExpr.meta().bounds())) {
            positiveAtoms.add(canon);
        }
        if (runtimeExpr instanceof HirExpr.FieldGet fg
                && fg.target() instanceof HirFieldTarget.ThisField tf
                && tf.immutableField()
                && module != null) {
            String typeId =
                    tf.classId() >= 0
                            ? module.tensorSymMeta().classTypeId(tf.classId())
                            : HirTensorInfoInference.resolveNominalTypeId(
                                    fg.receiver(), module.tensorSymMeta());
            IntBounds fb = module.tensorSymMeta().fieldBounds(typeId, tf.memberName());
            if (HirTensorSymMeta.isStrictlyPositive(fb)) {
                positiveAtoms.add(canon);
            }
        }
        if (runtimeExpr instanceof HirExpr.FieldGet fg
                && fg.target() instanceof HirFieldTarget.DynamicMember dm
                && !dm.safe()
                && module != null) {
            String typeId =
                    HirTensorInfoInference.resolveNominalTypeId(
                            fg.receiver(), module.tensorSymMeta());
            IntBounds fb = module.tensorSymMeta().fieldBounds(typeId, dm.memberName());
            if (HirTensorSymMeta.isStrictlyPositive(fb)) {
                positiveAtoms.add(canon);
            }
        }
        if (runtimeExpr instanceof HirExpr.Intrinsic in
                && in.op() instanceof org.babblelang.ir.hir.HirIntrinsic.TensorOp to
                && to.plan() != null
                && to.plan().kind() == OpKind.META_DIM
                && in.receiver() != null
                && to.plan().resolvedAxes() != null
                && to.plan().resolvedAxes().length == 1) {
            TensorInfo ti = HirTensorInfoInference.inferTensorInfo(in.receiver(), varInfos, module);
            if (ti != null && ti.nonEmpty()) {
                positiveAtoms.add(canon);
            }
        }
    }

    /**
     * Pre-scans a segment or expression so inlined generic {@link DimExpr.Var}s are unified with
     * caller dims from {@code to.dims()} ({@code META_DIM}, {@code VarRead}, {@code ThisFieldGet})
     * BEFORE earlier expressions in the same segment are lifted ({@code BIP087-D3}).
     */
    void preScan(List<HirExpr> stmts, int start, Map<Integer, TensorInfo> varInfos, HirModule mod) {
        for (int i = start; i < stmts.size(); i++) {
            preScanExpr(stmts.get(i), varInfos, mod);
        }
    }

    void preScanExpr(HirExpr expr, Map<Integer, TensorInfo> varInfos, HirModule mod) {
        if (expr == null) {
            return;
        }
        switch (expr) {
            case HirExpr.Intrinsic in
                    when in.op() instanceof org.babblelang.ir.hir.HirIntrinsic.TensorOp to -> {
                List<HirExpr> dims = to.dims(in.args());
                if (to.plan() != null && to.plan().targetShape() != null && !dims.isEmpty()) {
                    normalizeShape(to.plan().targetShape(), dims, varInfos, mod);
                }
                preScanExpr(in.receiver(), varInfos, mod);
                for (HirExpr a : in.args()) {
                    preScanExpr(a, varInfos, mod);
                }
            }
            case HirExpr.Def d -> {
                if (d.var() != null && d.value() != null) {
                    observeLocalDef(d.var().id(), d.value(), varInfos, mod);
                    preScanExpr(d.value(), varInfos, mod);
                }
            }
            case HirExpr.Return r -> preScanExpr(r.value(), varInfos, mod);
            case HirExpr.Block b -> {
                for (HirExpr s : b.statements()) {
                    preScanExpr(s, varInfos, mod);
                }
            }
            default -> {}
        }
    }

    /**
     * Normalizes a {@link TensorShape} into canonical symbolic {@link DimExpr}s, unifying inlined
     * generic {@link DimExpr.Var}s with caller dims via {@code runtimeDims} and recording
     * materializable {@code DimExpr -> HirExpr} bindings.
     */
    List<DimExpr> normalizeShape(
            TensorShape shape,
            List<HirExpr> runtimeDims,
            Map<Integer, TensorInfo> varInfos,
            HirModule module) {
        List<DimExpr> raw = TensorSymbolicShape.fromShape(shape);
        if (raw == null) {
            return null;
        }
        if (runtimeDims != null && runtimeDims.size() == raw.size()) {
            for (int i = 0; i < raw.size(); i++) {
                DimExpr d = raw.get(i);
                HirExpr rt = runtimeDims.get(i);
                if (d instanceof DimExpr.Var v && !inlinedVarSubst.containsKey(v.var())) {
                    DimExpr unified = inferDimFromRuntimeExpr(rt, varInfos, module);
                    if (unified != null && !unified.hasDyn() && !unified.equals(d)) {
                        inlinedVarSubst.put(v.var(), unified);
                    }
                }
            }
        }
        List<DimExpr> out = new ArrayList<>(raw.size());
        for (int i = 0; i < raw.size(); i++) {
            DimExpr d = applyInlinedSubst(raw.get(i));
            DimExpr canon = TensorSymbolicShape.canonicalizeDim(d, constraints);
            out.add(canon);
            if (runtimeDims != null && i < runtimeDims.size()) {
                observeRuntimeDim(canon, runtimeDims.get(i), module, varInfos);
            }
        }
        return List.copyOf(out);
    }

    /**
     * Normalizes a shape that has no explicit runtime dim expressions (e.g. a leaf or unary op).
     */
    List<DimExpr> normalizeLeafShape(List<DimExpr> raw) {
        if (raw == null) {
            return null;
        }
        List<DimExpr> out = new ArrayList<>(raw.size());
        for (DimExpr d : raw) {
            out.add(TensorSymbolicShape.canonicalizeDim(applyInlinedSubst(d), constraints));
        }
        return List.copyOf(out);
    }

    /**
     * Records a {@code META_DIM(leafExpr, ax)} fallback runtime expression for every symbolic axis
     * of a lifted tensor leaf so downstream synthesized views can always materialize its dims.
     */
    void observeTensorLeaf(HirExpr leafExpr, List<DimExpr> symDims, HirModule module) {
        if (leafExpr == null
                || symDims == null
                || !TensorOptPass.isPureNothrowDims(List.of(leafExpr), module)) {
            return;
        }
        int line = leafExpr.meta().line();
        for (int i = 0; i < symDims.size(); i++) {
            DimExpr d = symDims.get(i);
            if (d == null || d.hasDyn() || d instanceof DimExpr.Const) {
                continue;
            }
            if (!exprForDim.containsKey(d)) {
                org.babblelang.analysis.model.TensorCallPlan dimPlan =
                        new org.babblelang.analysis.model.TensorCallPlan(
                                OpKind.META_DIM,
                                null,
                                null,
                                null,
                                TensorSymbolicShape.toTensorShape(symDims),
                                new int[] {i},
                                null,
                                null,
                                false,
                                false,
                                false,
                                false,
                                false,
                                false);
                HirExpr dimCall =
                        HirExpr.Intrinsic.tensorOp(
                                dimPlan,
                                leafExpr,
                                List.of(),
                                List.of(
                                        new HirExpr.Const(
                                                i,
                                                ExprMeta.of(line, PrimitiveKind.INT, true, false))),
                                false,
                                ExprMeta.of(line, PrimitiveKind.INT, true, false));
                exprForDim.put(d, dimCall);
            }
        }
    }

    /**
     * Attempts to resolve a runtime dim {@link HirExpr} (e.g. a slice end) to a canonical {@link
     * DimExpr}.
     */
    DimExpr inferDimFromRuntimeExpr(
            HirExpr rt, Map<Integer, TensorInfo> varInfos, HirModule module) {
        if (rt == null) {
            return null;
        }
        Integer c = HirTensorInfoInference.constInt(rt);
        if (c != null && c >= 0) {
            return new DimExpr.Const(c);
        }
        if (rt instanceof HirExpr.Intrinsic in
                && in.op() instanceof org.babblelang.ir.hir.HirIntrinsic.TensorOp to
                && to.plan() != null
                && to.plan().kind() == OpKind.META_DIM
                && in.receiver() != null
                && to.plan().resolvedAxes() != null
                && to.plan().resolvedAxes().length == 1) {
            TensorInfo ti = HirTensorInfoInference.inferTensorInfo(in.receiver(), varInfos, module);
            List<DimExpr> sym = ti != null ? ti.effectiveSymDims() : null;
            if (sym != null && !sym.isEmpty()) {
                int ax = to.plan().resolvedAxes()[0];
                if (ax < 0) {
                    ax += sym.size();
                }
                if (ax >= 0 && ax < sym.size()) {
                    DimExpr d = sym.get(ax);
                    if (d != null && !d.hasDyn()) {
                        return TensorSymbolicShape.canonicalizeDim(
                                applyInlinedSubst(d), constraints);
                    }
                }
            }
        }
        if (rt instanceof HirExpr.VarRead vr && vr.var() != null) {
            DimExpr known = dimForVarId.get(vr.var().id());
            if (known != null) {
                return known;
            }
            if (module != null) {
                DimRoot root = module.tensorSymMeta().varDimRoot(vr.var().id());
                if (root != null) {
                    return TensorSymbolicShape.canonicalizeDim(
                            new DimExpr.Path(root, List.of()), constraints);
                }
            }
            for (Map.Entry<DimExpr, HirExpr> e : exprForDim.entrySet()) {
                if (e.getValue() instanceof HirExpr.VarRead ev
                        && ev.var() != null
                        && ev.var().id() == vr.var().id()) {
                    return e.getKey();
                }
            }
        }
        if (rt instanceof HirExpr.FieldGet fg
                && (fg.target() instanceof HirFieldTarget.ThisField
                        || fg.target() instanceof HirFieldTarget.DynamicMember)) {
            DimExpr pathDim = extractFieldChainDim(rt, module);
            if (pathDim != null) {
                return TensorSymbolicShape.canonicalizeDim(pathDim, constraints);
            }
        }
        return null;
    }

    private static DimExpr extractFieldChainDim(HirExpr expr, HirModule module) {
        if (module == null) {
            return null;
        }
        List<String> fields = new ArrayList<>();
        HirExpr cur = expr;
        while (true) {
            if (cur instanceof HirExpr.FieldGet fg
                    && fg.target() instanceof HirFieldTarget.ThisField tf
                    && tf.immutableField()) {
                fields.add(tf.memberName());
                cur = fg.receiver();
            } else if (cur instanceof HirExpr.FieldGet fg
                    && fg.target() instanceof HirFieldTarget.DynamicMember dm
                    && !dm.safe()) {
                fields.add(dm.memberName());
                cur = fg.receiver();
            } else {
                break;
            }
        }
        if (fields.isEmpty()) {
            return null;
        }
        java.util.Collections.reverse(fields);
        if (cur instanceof HirExpr.VarRead vr && vr.var() != null) {
            DimRoot root = module.tensorSymMeta().varDimRoot(vr.var().id());
            if (root != null) {
                return new DimExpr.Path(root, List.copyOf(fields));
            }
        } else if (cur instanceof HirExpr.ThisRef tr) {
            String typeId = module.tensorSymMeta().classTypeId(tr.enclosingClassId());
            if (typeId != null) {
                return new DimExpr.Path(new DimRoot.This(typeId), List.copyOf(fields));
            }
        }
        return null;
    }

    /**
     * True iff every axis in {@code symDims} is proved strictly positive ({@code >= 1}, {@code
     * BIP087-D5}).
     */
    boolean isShapeNonEmpty(List<DimExpr> symDims) {
        if (symDims == null || symDims.isEmpty()) {
            return false;
        }
        for (DimExpr d : symDims) {
            if (!HirTensorSymMeta.isDimStrictlyPositive(d, positiveAtoms, constraints)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Materializes {@code symDims} into runtime {@code int} {@link HirExpr}s for {@link
     * HirTensorLowerer} ({@code BIP087-D3}). Returns {@code null} if any axis cannot be lowered.
     */
    List<HirExpr> materializeDims(List<DimExpr> symDims, int line) {
        if (symDims == null || symDims.isEmpty()) {
            return null;
        }
        List<HirExpr> out = new ArrayList<>(symDims.size());
        for (DimExpr d : symDims) {
            HirExpr e = materializeDim(d, line);
            if (e == null) {
                return null;
            }
            out.add(e);
        }
        return out;
    }

    /**
     * Materializes a single {@link DimExpr} into a runtime {@code int} {@link HirExpr}, or {@code
     * null}.
     */
    HirExpr materializeDim(DimExpr dim, int line) {
        if (dim == null || dim.hasDyn()) {
            return null;
        }
        OptionalLong c = DimAlgebra.tryConstEval(dim);
        if (c.isPresent() && c.getAsLong() >= 0 && c.getAsLong() <= Integer.MAX_VALUE) {
            return new HirExpr.Const(
                    (int) c.getAsLong(), ExprMeta.of(line, PrimitiveKind.INT, true, false));
        }
        HirExpr direct = exprForDim.get(dim);
        if (direct != null) {
            return direct;
        }
        DimExpr canon = TensorSymbolicShape.canonicalizeDim(dim, constraints);
        direct = exprForDim.get(canon);
        if (direct != null) {
            return direct;
        }
        // Check equivalent dims recorded in exprForDim under active `where` constraints
        for (Map.Entry<DimExpr, HirExpr> e : exprForDim.entrySet()) {
            if (DimAlgebra.areEquivalent(canon, e.getKey(), constraints)) {
                return e.getValue();
            }
        }
        ExprMeta intMeta = ExprMeta.of(line, PrimitiveKind.INT, true, false);
        return switch (canon) {
            case DimExpr.Add a ->
                    binaryDim(HirExpr.BinaryOp.ADD, a.left(), a.right(), line, intMeta);
            case DimExpr.Sub s ->
                    binaryDim(HirExpr.BinaryOp.SUB, s.left(), s.right(), line, intMeta);
            case DimExpr.Mul m ->
                    binaryDim(HirExpr.BinaryOp.MUL, m.left(), m.right(), line, intMeta);
            case DimExpr.Div d ->
                    binaryDim(HirExpr.BinaryOp.FLOOR_DIV, d.left(), d.right(), line, intMeta);
            default -> null;
        };
    }

    private HirExpr binaryDim(
            HirExpr.BinaryOp op, DimExpr left, DimExpr right, int line, ExprMeta intMeta) {
        HirExpr l = materializeDim(left, line);
        HirExpr r = materializeDim(right, line);
        if (l == null || r == null) {
            return null;
        }
        return new HirExpr.Binary(op, l, r, left.format(), right.format(), intMeta);
    }

    private DimExpr applyInlinedSubst(DimExpr d) {
        if (d == null || inlinedVarSubst.isEmpty()) {
            return d;
        }
        return switch (d) {
            case DimExpr.Var v -> inlinedVarSubst.getOrDefault(v.var(), v);
            case DimExpr.Add a -> {
                DimExpr nl = applyInlinedSubst(a.left());
                DimExpr nr = applyInlinedSubst(a.right());
                yield nl == a.left() && nr == a.right() ? a : new DimExpr.Add(nl, nr);
            }
            case DimExpr.Sub s -> {
                DimExpr nl = applyInlinedSubst(s.left());
                DimExpr nr = applyInlinedSubst(s.right());
                yield nl == s.left() && nr == s.right() ? s : new DimExpr.Sub(nl, nr);
            }
            case DimExpr.Mul m -> {
                DimExpr nl = applyInlinedSubst(m.left());
                DimExpr nr = applyInlinedSubst(m.right());
                yield nl == m.left() && nr == m.right() ? m : new DimExpr.Mul(nl, nr);
            }
            case DimExpr.Div v -> {
                DimExpr nl = applyInlinedSubst(v.left());
                DimExpr nr = applyInlinedSubst(v.right());
                yield nl == v.left() && nr == v.right() ? v : new DimExpr.Div(nl, nr);
            }
            case DimExpr.Const c -> c;
            case DimExpr.Dyn dy -> dy;
            case DimExpr.Path p -> p;
        };
    }

    /** Records a preserved non-tensor local {@code def d = rhs} that represents a symbolic dim. */
    void observeLocalDef(
            int varId, HirExpr rhs, Map<Integer, TensorInfo> varInfos, HirModule module) {
        DimExpr d = inferDimFromRuntimeExpr(rhs, varInfos, module);
        if (d != null && !d.hasDyn()) {
            DimExpr canon = TensorSymbolicShape.canonicalizeDim(d, constraints);
            dimForVarId.putIfAbsent(varId, canon);
            if (rhs != null
                    && rhs.meta() != null
                    && HirTensorSymMeta.isStrictlyPositive(rhs.meta().bounds())) {
                positiveAtoms.add(canon);
            }
            if (module != null
                    && HirTensorSymMeta.isStrictlyPositive(
                            module.tensorSymMeta().varBounds(varId))) {
                positiveAtoms.add(canon);
            }
        }
    }

    private static boolean isMetaDimExpr(HirExpr expr) {
        return expr instanceof HirExpr.Intrinsic in
                && in.op() instanceof org.babblelang.ir.hir.HirIntrinsic.TensorOp to
                && to.plan() != null
                && to.plan().kind() == OpKind.META_DIM;
    }
}
