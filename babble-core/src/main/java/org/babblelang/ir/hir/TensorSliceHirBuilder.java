package org.babblelang.ir.hir;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorCallPlan.OpKind;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.types.DimAlgebra;

/**
 * Lowers {@code t.slice(...)} and {@code t.sliceAxis(...)} whose selectors are known to be in
 * bounds into one {@link OpKind#VIEW_SLICE} or {@link OpKind#VIEW_INDEX} per axis ({@code
 * BIP108-D12}).
 *
 * <p>These cannot throw, and they are the slices that the e-graph and the fusion passes know. The
 * others keep their checks, as {@code VIEW_SLICE_MULTI} and {@code VIEW_SLICE_AXIS}.
 */
final class TensorSliceHirBuilder {
    /**
     * What one selector keeps of {@code axis}: the element at {@code start} if {@code end} is null.
     */
    private record Cut(int axis, HirExpr start, HirExpr end, int step) {}

    private TensorSliceHirBuilder() {}

    /**
     * The slice as simpler views of {@code target}, or null if a selector could be out of bounds.
     */
    static HirExpr lower(HirBuilder b, TypedExpr.TensorOp op, HirExpr target, List<HirExpr> args) {
        TensorCallPlan plan = op.plan();
        boolean oneAxis = plan.kind() == OpKind.VIEW_SLICE_AXIS;
        if ((!oneAxis && plan.kind() != OpKind.VIEW_SLICE_MULTI)
                || !(op.receiver().type() instanceof Type.Tensor t)
                || !t.shape().isFixedRank()
                || !plan.targetShape().isFixedRank()) {
            return null;
        }
        List<ShapeItem> items = new ArrayList<>(t.shape().items());
        List<ShapeItem> kept = plan.targetShape().items();
        List<Cut> cuts = new ArrayList<>();
        int out = 0;
        for (int axis = 0; axis < items.size(); axis++) {
            if (oneAxis && axis != plan.resolvedAxes()[0]) {
                continue;
            }
            HirExpr sel = args.get(oneAxis ? 1 : axis);
            boolean isIndex = sel.meta().kind() == PrimitiveKind.INT;
            DimExpr outDim = isIndex ? null : dim(kept.get(oneAxis ? axis : out++));
            if (sel instanceof HirExpr.Const c && c.value() == null) {
                continue;
            }
            Cut cut = isIndex ? index(axis, sel, items) : range(axis, sel, items, outDim);
            if (cut == null) {
                return null;
            }
            cuts.add(cut);
        }
        HirExpr view = target;
        ExprMeta meta = b.metaOf(op);
        ExprMeta intMeta = meta.withKind(PrimitiveKind.INT);
        // From the last axis to the first, so that an index does not renumber the axes to come.
        for (Cut cut : cuts.reversed()) {
            List<HirExpr> viewArgs = new ArrayList<>();
            viewArgs.add(new HirExpr.Const(cut.axis(), intMeta));
            viewArgs.add(cut.start());
            if (cut.end() == null) {
                items.remove(cut.axis());
            } else {
                viewArgs.add(cut.end());
                viewArgs.add(new HirExpr.Const(cut.step(), intMeta));
                items.set(cut.axis(), kept.get(oneAxis ? cut.axis() : keptIndex(cuts, cut.axis())));
            }
            TensorCallPlan step =
                    new TensorCallPlan(
                            cut.end() == null ? OpKind.VIEW_INDEX : OpKind.VIEW_SLICE,
                            null,
                            plan.dtypeName(),
                            null,
                            new TensorShape(List.copyOf(items)),
                            new int[] {cut.axis()},
                            null,
                            null,
                            false,
                            true,
                            false,
                            false,
                            false);
            view = HirExpr.Intrinsic.tensorOp(step, view, List.of(), viewArgs, false, meta);
        }
        return view == target ? null : view;
    }

    private static DimExpr dim(ShapeItem item) {
        return ((ShapeItem.Axis) item).dim();
    }

    /** Where {@code axis} ends up once the indexed axes are gone. */
    private static int keptIndex(List<Cut> cuts, int axis) {
        int before = (int) cuts.stream().filter(c -> c.end() == null && c.axis() < axis).count();
        return axis - before;
    }

    private static Cut index(int axis, HirExpr sel, List<ShapeItem> items) {
        OptionalLong extent = DimAlgebra.tryConstEval(dim(items.get(axis)));
        return sel instanceof HirExpr.Const c
                        && c.value() instanceof Integer i
                        && i >= 0
                        && extent.isPresent()
                        && i < extent.getAsLong()
                ? new Cut(axis, sel, null, 1)
                : null;
    }

    private static Cut range(int axis, HirExpr sel, List<ShapeItem> items, DimExpr outDim) {
        int step = 1;
        HirExpr written = sel;
        if (sel instanceof HirExpr.Call c
                && c.target() instanceof HirCallTarget.JavaMethod jm
                && jm.target().method().getName().equals("step")
                && c.args().size() == 1
                && c.args().get(0).value() instanceof HirExpr.Const k
                && k.value() instanceof Integer n
                && n > 0) {
            step = n;
            written = c.receiver();
        }
        if (!(written instanceof HirExpr.Intrinsic in
                && in.op() instanceof HirIntrinsic.Range r
                && r.elemKind() == PrimitiveKind.INT
                && !r.inclusive()
                && in.args().get(0) instanceof HirExpr.Const from
                && from.value() instanceof Integer lo)) {
            return null;
        }
        HirExpr end = in.args().get(1);
        DimExpr extent = dim(items.get(axis));
        boolean inBounds;
        if (end instanceof HirExpr.Const to && to.value() instanceof Integer hi) {
            OptionalLong size = DimAlgebra.tryConstEval(extent);
            inBounds = lo >= 0 && lo <= hi && size.isPresent() && hi <= size.getAsLong();
        } else {
            inBounds =
                    lo == 0
                            && step == 1
                            && !extent.hasDyn()
                            && !outDim.hasDyn()
                            && DimAlgebra.areEquivalent(outDim, extent, List.of());
        }
        return inBounds ? new Cut(axis, from, end, step) : null;
    }
}
