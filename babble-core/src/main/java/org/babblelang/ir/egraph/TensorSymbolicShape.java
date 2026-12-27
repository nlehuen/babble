package org.babblelang.ir.egraph;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.analysis.types.DimAlgebra;

/**
 * Pure symbolic-shape algebra and proxy cost sizing for {@code BIP087} ({@code BIP087-D1}, {@code
 * BIP087-D6}).
 *
 * <p>Operates solely on AST-free {@link DimExpr} / {@link DimConstraint} values so both {@code -O1}
 * direct passes and {@code -O2} e-graph rules can prove symbolic shape equality, product
 * equivalence (under {@code where} constraints), and broadcast compatibility without AST or HIR
 * dependencies.
 */
public final class TensorSymbolicShape {
    /** Deterministic nominal proxy size per non-constant symbolic axis ({@code BIP087-D6}). */
    public static final long SYM_DIM_ESTIMATE = 16L;

    private TensorSymbolicShape() {}

    /**
     * Extracts a simplified fixed-rank symbolic dim list from {@code shape}, or {@code null} if
     * {@code shape} is null or variable-rank ({@code dyn...} / shape pack spread).
     */
    public static List<DimExpr> fromShape(TensorShape shape) {
        if (shape == null || !shape.isFixedRank()) {
            return null;
        }
        List<DimExpr> out = new ArrayList<>(shape.items().size());
        for (ShapeItem item : shape.items()) {
            DimExpr raw = ((ShapeItem.Axis) item).dim();
            out.add(raw.hasDyn() ? TensorShape.DYN_DIM : DimAlgebra.simplify(raw));
        }
        return List.copyOf(out);
    }

    /**
     * Converts a static {@code List<Integer>} shape (with {@code -1} for unknown) to {@link
     * DimExpr}s.
     */
    public static List<DimExpr> fromStaticDims(List<Integer> dims) {
        if (dims == null) {
            return null;
        }
        List<DimExpr> out = new ArrayList<>(dims.size());
        for (int d : dims) {
            out.add(d >= 0 ? new DimExpr.Const(d) : TensorShape.DYN_DIM);
        }
        return List.copyOf(out);
    }

    /** Projects a symbolic dim list to {@code List<Integer>} ({@code -1} for non-constant axes). */
    public static List<Integer> toStaticDims(List<DimExpr> symDims) {
        List<Integer> out = new ArrayList<>(symDims.size());
        for (DimExpr d : symDims) {
            OptionalLong c = DimAlgebra.tryConstEval(d);
            out.add(
                    c.isPresent() && c.getAsLong() >= 0 && c.getAsLong() <= Integer.MAX_VALUE
                            ? (int) c.getAsLong()
                            : -1);
        }
        return List.copyOf(out);
    }

    /** Reconstructs an unlabeled {@link TensorShape} from {@code symDims}. */
    public static TensorShape toTensorShape(List<DimExpr> symDims) {
        List<ShapeItem> items = new ArrayList<>(symDims.size());
        for (DimExpr d : symDims) {
            items.add(new ShapeItem.Axis(d));
        }
        return new TensorShape(items);
    }

    /** True iff {@code symDims} is a non-empty fixed-rank shape with zero {@code dyn} axes. */
    public static boolean hasKnownNonDynDims(List<DimExpr> symDims) {
        if (symDims == null || symDims.isEmpty()) {
            return false;
        }
        for (DimExpr d : symDims) {
            if (d.hasDyn()) {
                return false;
            }
        }
        return true;
    }

    /** True iff {@code symDims} has at least one non-constant, non-dyn symbolic axis. */
    public static boolean hasSymbolicAxis(List<DimExpr> symDims) {
        for (DimExpr d : symDims) {
            if (!d.hasDyn() && DimAlgebra.tryConstEval(d).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Canonicalizes a single {@link DimExpr} using {@link DimAlgebra} and direct constraint
     * constants.
     */
    public static DimExpr canonicalizeDim(DimExpr d, List<DimConstraint> constraints) {
        if (d.hasDyn()) {
            return TensorShape.DYN_DIM;
        }
        DimExpr s = DimAlgebra.simplify(d);
        if (s instanceof DimExpr.Const || constraints.isEmpty()) {
            return s;
        }
        for (DimConstraint dc : constraints) {
            DimExpr l = DimAlgebra.simplify(dc.left());
            DimExpr r = DimAlgebra.simplify(dc.right());
            DimExpr other = l.equals(s) ? r : (r.equals(s) ? l : null);
            if (other instanceof DimExpr.Const c && c.value() >= 0) {
                return other;
            }
        }
        return s;
    }

    /**
     * True iff {@code a} and {@code b} have identical rank, contain zero {@code dyn} dims, and
     * every corresponding axis is proved equivalent under {@code constraints}.
     */
    public static boolean sameShape(
            List<DimExpr> a, List<DimExpr> b, List<DimConstraint> constraints) {
        if (a == null || b == null || a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            DimExpr da = a.get(i);
            DimExpr db = b.get(i);
            if (da.hasDyn() || db.hasDyn() || !DimAlgebra.areEquivalent(da, db, constraints)) {
                return false;
            }
        }
        return true;
    }

    /** True iff {@code a} and {@code b} are non-dyn and have proved-equal symbolic products. */
    public static boolean sameElementCount(
            List<DimExpr> a, List<DimExpr> b, List<DimConstraint> constraints) {
        if (!hasKnownNonDynDims(a) || !hasKnownNonDynDims(b)) {
            return false;
        }
        return DimAlgebra.areEquivalent(productExpr(a), productExpr(b), constraints);
    }

    /** Builds the simplified symbolic product of all axes in {@code dims}. */
    public static DimExpr productExpr(List<DimExpr> dims) {
        DimExpr prod = dims.get(0);
        for (int i = 1; i < dims.size(); i++) {
            prod = new DimExpr.Mul(prod, dims.get(i));
        }
        return DimAlgebra.simplify(prod);
    }

    /**
     * True iff {@code src} is right-aligned broadcast-compatible with {@code dst} under {@code
     * constraints} (every aligned axis of {@code src} is {@code 1} or equivalent to {@code dst}).
     */
    public static boolean isBroadcastCompatible(
            List<DimExpr> src, List<DimExpr> dst, List<DimConstraint> constraints) {
        if (src == null || !hasKnownNonDynDims(dst) || src.size() > dst.size()) {
            return false;
        }
        int off = dst.size() - src.size();
        for (int i = 0; i < src.size(); i++) {
            DimExpr sd = src.get(i);
            if (sd.hasDyn()) {
                return false;
            }
            OptionalLong sc = DimAlgebra.tryConstEval(sd);
            if (sc.isPresent() && sc.getAsLong() == 1L) {
                continue;
            }
            if (!DimAlgebra.areEquivalent(sd, dst.get(off + i), constraints)) {
                return false;
            }
        }
        return true;
    }

    /** Permutes {@code symDims} according to {@code perm}. */
    public static List<DimExpr> permute(List<DimExpr> symDims, List<Integer> perm) {
        if (symDims == null || symDims.size() != perm.size()) {
            return null;
        }
        List<DimExpr> out = new ArrayList<>(symDims.size());
        for (int p : perm) {
            out.add(symDims.get(p));
        }
        return List.copyOf(out);
    }

    /** Computes the reduced symbolic shape after reducing single axis {@code origAx}. */
    public static List<DimExpr> reduce(List<DimExpr> symDims, int origAx, boolean keepDims) {
        if (symDims == null || origAx < 0 || origAx >= symDims.size()) {
            return null;
        }
        List<DimExpr> out = new ArrayList<>(symDims.size());
        for (int i = 0; i < symDims.size(); i++) {
            if (i == origAx) {
                if (keepDims) {
                    out.add(new DimExpr.Const(1));
                }
            } else {
                out.add(symDims.get(i));
            }
        }
        return List.copyOf(out);
    }

    /**
     * Estimates element count for {@link TensorCostModel} ({@code BIP087-D6}): exact constants for
     * constant axes, {@link #SYM_DIM_ESTIMATE} per symbolic factor for symbolic axes (multiplying
     * across {@link DimExpr.Mul} terms), capped at {@code cap}. Returns {@code -1} if rank is
     * unknown or any axis is {@code dyn}.
     */
    public static long estimatedElementCount(TensorInfo info, long cap) {
        if (info == null) {
            return -1L;
        }
        List<DimExpr> sym = info.effectiveSymDims();
        if (sym == null || sym.isEmpty()) {
            return -1L;
        }
        long total = 1L;
        for (DimExpr d : sym) {
            long est = estimateDim(d, cap);
            if (est <= 0L) {
                return -1L;
            }
            if (total > cap / est) {
                return cap;
            }
            total *= est;
        }
        return total;
    }

    /** Estimates a single {@link DimExpr} axis size for cost modeling ({@code BIP087-D6}). */
    public static long estimateDim(DimExpr d, long cap) {
        if (d.hasDyn()) {
            return -1L;
        }
        OptionalLong c = DimAlgebra.tryConstEval(d);
        if (c.isPresent()) {
            long v = c.getAsLong();
            return v > 0 ? Math.min(v, cap) : -1L;
        }
        return SYM_DIM_ESTIMATE;
    }
}
