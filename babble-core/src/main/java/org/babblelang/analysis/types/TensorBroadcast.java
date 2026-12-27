package org.babblelang.analysis.types;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.ShapeItem;

/**
 * Compile-time tensor broadcasting rules ({@code BIP033-D9}):
 *
 * <ol>
 *   <li>0-D scalar tensor broadcasts to the other operand's exact shape (preserving all labels).
 *   <li>Identical rank & algebraically equivalent dims with compatible labels combine directly.
 *   <li>Fully labeled shapes where one label-set is a subset of the other (and every shared label
 *       has equal dim or static {@code 1} on one side) align implicitly by label.
 *   <li>Unlabeled rank or size-1 mismatches are rejected statically ({@code E0240}).
 * </ol>
 */
public final class TensorBroadcast {
    private TensorBroadcast() {}

    public record Result(
            boolean ok, TensorShape shape, int[] leftMap, int[] rightMap, String error) {
        public static Result fail(String msg) {
            return new Result(false, null, null, null, msg);
        }
    }

    public static Result broadcast(
            TensorShape left, TensorShape right, List<DimConstraint> constraints) {
        // 1. 0-D scalar broadcast
        if (left.isScalar()) {
            return new Result(true, right, null, null, null);
        }
        if (right.isScalar()) {
            return new Result(true, left, null, null, null);
        }
        // Dynamic rank fallback (runtime-checked)
        if (left.isDynRank() || right.isDynRank()) {
            return new Result(true, TensorShape.DYN_RANK, null, null, null);
        }
        // 2. Direct identical shape (same rank, compatible labels, algebraically equal dims)
        TensorShape direct = tryDirectMatch(left, right, constraints);
        if (direct != null) {
            return new Result(true, direct, null, null, null);
        }
        // 3. Fully labeled subset (+ same-label static-1) broadcast
        if (isFullyLabeledFixed(left) && isFullyLabeledFixed(right)) {
            return tryLabeledBroadcast(left, right, constraints);
        }
        return Result.fail(
                "Tensor shape mismatch: cannot broadcast "
                        + left
                        + " and "
                        + right
                        + " (use .broadcast of (...) () explicitly)");
    }

    private static TensorShape tryDirectMatch(
            TensorShape left, TensorShape right, List<DimConstraint> constraints) {
        if (left.items().size() != right.items().size()) {
            return null;
        }
        List<ShapeItem> out = new ArrayList<>(left.items().size());
        for (int i = 0; i < left.items().size(); i++) {
            ShapeItem li = left.items().get(i);
            ShapeItem ri = right.items().get(i);
            if (li instanceof ShapeItem.Spread ls && ri instanceof ShapeItem.Spread rs) {
                if (ls.var() == null || rs.var() == null || !ls.var().equals(rs.var())) {
                    return null;
                }
                out.add(ls);
            } else if (li instanceof ShapeItem.Axis la && ri instanceof ShapeItem.Axis ra) {
                if (la.label() != null && ra.label() != null && !la.label().equals(ra.label())) {
                    return null;
                }
                if (la.dim() instanceof DimExpr.Dyn || ra.dim() instanceof DimExpr.Dyn) {
                    String lbl = la.label() != null ? la.label() : ra.label();
                    DimExpr dyn = la.dim() instanceof DimExpr.Dyn ? la.dim() : ra.dim();
                    DimExpr other = la.dim() instanceof DimExpr.Dyn ? ra.dim() : la.dim();
                    out.add(new ShapeItem.Axis(lbl, mergeWithDyn(dyn, other)));
                    continue;
                }
                if (!DimAlgebra.areEquivalent(la.dim(), ra.dim(), constraints)) {
                    return null;
                }
                String lbl = la.label() != null ? la.label() : ra.label();
                out.add(new ShapeItem.Axis(lbl, la.dim()));
            } else {
                return null;
            }
        }
        return new TensorShape(out);
    }

    private static boolean isFullyLabeledFixed(TensorShape shape) {
        if (!shape.isFixedRank() || shape.fixedRank() == 0) {
            return false;
        }
        for (ShapeItem item : shape.items()) {
            if (!(item instanceof ShapeItem.Axis ax) || ax.label() == null) {
                return false;
            }
        }
        return true;
    }

    private static Result tryLabeledBroadcast(
            TensorShape left, TensorShape right, List<DimConstraint> constraints) {
        Map<String, Integer> leftIdx = indexLabels(left);
        Map<String, Integer> rightIdx = indexLabels(right);
        if (leftIdx == null || rightIdx == null) {
            return Result.fail("Duplicate axis label in broadcast: " + left + " and " + right);
        }
        boolean leftSubsetOfRight = rightIdx.keySet().containsAll(leftIdx.keySet());
        boolean rightSubsetOfLeft = leftIdx.keySet().containsAll(rightIdx.keySet());
        if (!leftSubsetOfRight && !rightSubsetOfLeft) {
            return Result.fail(
                    "Tensor shape mismatch: labeled shapes "
                            + left
                            + " and "
                            + right
                            + " are neither equal nor a label subset of the other");
        }
        TensorShape superShape = rightSubsetOfLeft ? left : right;
        int outRank = superShape.fixedRank();
        List<ShapeItem> outItems = new ArrayList<>(outRank);
        int[] leftMap = new int[outRank];
        int[] rightMap = new int[outRank];
        for (int i = 0; i < outRank; i++) {
            String lbl = ((ShapeItem.Axis) superShape.items().get(i)).label();
            Integer li = leftIdx.get(lbl);
            Integer ri = rightIdx.get(lbl);
            leftMap[i] = li != null ? li : -1;
            rightMap[i] = ri != null ? ri : -1;
            DimExpr outDim;
            if (li != null && ri != null) {
                DimExpr ld = ((ShapeItem.Axis) left.items().get(li)).dim();
                DimExpr rd = ((ShapeItem.Axis) right.items().get(ri)).dim();
                outDim = mergeLabeledDim(ld, rd, constraints);
                if (outDim == null) {
                    return Result.fail(
                            "Tensor dimension mismatch on labeled axis '"
                                    + lbl
                                    + "': "
                                    + ld
                                    + " vs "
                                    + rd);
                }
            } else if (li != null) {
                outDim = ((ShapeItem.Axis) left.items().get(li)).dim();
            } else {
                outDim = ((ShapeItem.Axis) right.items().get(ri)).dim();
            }
            outItems.add(new ShapeItem.Axis(lbl, outDim));
        }
        return new Result(true, new TensorShape(outItems), leftMap, rightMap, null);
    }

    private static DimExpr mergeWithDyn(DimExpr dyn, DimExpr other) {
        var c = DimAlgebra.tryConstEval(other);
        return (c.isPresent() && c.getAsLong() > 1L) ? other : dyn;
    }

    private static DimExpr mergeLabeledDim(
            DimExpr ld, DimExpr rd, List<DimConstraint> constraints) {
        if (ld instanceof DimExpr.Dyn) {
            return mergeWithDyn(ld, rd);
        }
        if (rd instanceof DimExpr.Dyn) {
            return mergeWithDyn(rd, ld);
        }
        if (DimAlgebra.areEquivalent(ld, rd, constraints)) {
            return ld;
        }
        var lc = DimAlgebra.tryConstEval(ld);
        if (lc.isPresent() && lc.getAsLong() == 1L) {
            return rd;
        }
        var rc = DimAlgebra.tryConstEval(rd);
        if (rc.isPresent() && rc.getAsLong() == 1L) {
            return ld;
        }
        return null;
    }

    private static Map<String, Integer> indexLabels(TensorShape shape) {
        Map<String, Integer> map = new LinkedHashMap<>();
        for (int i = 0; i < shape.items().size(); i++) {
            String lbl = ((ShapeItem.Axis) shape.items().get(i)).label();
            if (map.put(lbl, i) != null) {
                return null;
            }
        }
        return map;
    }
}
