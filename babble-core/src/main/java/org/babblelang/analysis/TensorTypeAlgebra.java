package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.analysis.model.Type;

/**
 * AST-free subtyping, directional axis-label rules, {@code dyn} one-way widening, join/meet, and
 * disjointness checks for {@link Type.Tensor} ({@code BIP033-D2}, {@code D4}, {@code D6}).
 */
final class TensorTypeAlgebra {
    private TensorTypeAlgebra() {}

    /**
     * Detailed shape-compatibility result used for rich {@code E0240}/{@code E0241} diagnostics.
     */
    record ShapeCheck(boolean ok, String reason) {
        static final ShapeCheck OK = new ShapeCheck(true, null);

        static ShapeCheck fail(String reason) {
            return new ShapeCheck(false, reason);
        }
    }

    /**
     * Checks whether {@code sub} is a subtype of {@code sup} under active {@code constraints}:
     *
     * <ul>
     *   <li>Exact dtype equality (or TypeVar matching when solving).
     *   <li>One-way {@code dyn} widening: static dim {@code d <: dyn}, fixed/spread {@code <:
     *       (dyn...)}; {@code dyn} never silently narrows to a static dim.
     *   <li>Directional nominal axis labels: {@code batch: B <: batch: B}, {@code batch: B <: B}
     *       (covariant label erasure), {@code batch: B} never matches {@code seq: B}, and unlabeled
     *       {@code B} never silently enters labeled {@code batch: B}.
     * </ul>
     */
    static boolean isTensorSubtype(
            Type.Tensor sub, Type.Tensor sup, List<DimConstraint> constraints) {
        if (!sub.element().equals(sup.element())) {
            return false;
        }
        return checkShapeSubtype(sub.shape(), sup.shape(), constraints).ok();
    }

    /** Detailed shape subtype check returning a specific diagnostic reason on failure. */
    static ShapeCheck checkShapeSubtype(
            TensorShape sub, TensorShape sup, List<DimConstraint> constraints) {
        if (sub.equals(sup)) {
            return ShapeCheck.OK;
        }
        // Any shape widens to (dyn...).
        if (sup.isDynRank()) {
            return ShapeCheck.OK;
        }
        // (dyn...) never narrows to a non-(dyn...) target.
        if (sub.isDynRank()) {
            return ShapeCheck.fail(
                    "Tensor rank mismatch: cannot narrow dynamic rank dyn... to " + sup);
        }
        int subSpread = sub.spreadIndex();
        int supSpread = sup.spreadIndex();
        if (subSpread < 0 && supSpread < 0) {
            if (sub.items().size() != sup.items().size()) {
                return ShapeCheck.fail(
                        "Tensor rank mismatch: expected rank "
                                + sup.items().size()
                                + " "
                                + sup
                                + ", got rank "
                                + sub.items().size()
                                + " "
                                + sub);
            }
            for (int i = 0; i < sub.items().size(); i++) {
                ShapeCheck itemCheck =
                        checkAxisSubtype(
                                (ShapeItem.Axis) sub.items().get(i),
                                (ShapeItem.Axis) sup.items().get(i),
                                constraints);
                if (!itemCheck.ok()) {
                    return itemCheck;
                }
            }
            return ShapeCheck.OK;
        }
        if (supSpread >= 0 && subSpread < 0) {
            // Fixed-rank source into spread target: only allowed if spread is dyn... and
            // prefix/suffix match.
            ShapeItem.Spread ss = (ShapeItem.Spread) sup.items().get(supSpread);
            if (!ss.isDynSpread()) {
                return ShapeCheck.fail("Tensor shape mismatch: expected " + sup + ", got " + sub);
            }
            int prefixLen = supSpread;
            int suffixLen = sup.items().size() - supSpread - 1;
            if (sub.items().size() < prefixLen + suffixLen) {
                return ShapeCheck.fail(
                        "Tensor rank mismatch: expected at least rank "
                                + (prefixLen + suffixLen)
                                + " "
                                + sup
                                + ", got rank "
                                + sub.items().size()
                                + " "
                                + sub);
            }
            for (int i = 0; i < prefixLen; i++) {
                ShapeCheck c =
                        checkAxisSubtype(
                                (ShapeItem.Axis) sub.items().get(i),
                                (ShapeItem.Axis) sup.items().get(i),
                                constraints);
                if (!c.ok()) return c;
            }
            for (int i = 0; i < suffixLen; i++) {
                ShapeCheck c =
                        checkAxisSubtype(
                                (ShapeItem.Axis)
                                        sub.items().get(sub.items().size() - suffixLen + i),
                                (ShapeItem.Axis) sup.items().get(supSpread + 1 + i),
                                constraints);
                if (!c.ok()) return c;
            }
            return ShapeCheck.OK;
        }
        if (subSpread >= 0 && supSpread >= 0) {
            ShapeItem.Spread subs = (ShapeItem.Spread) sub.items().get(subSpread);
            ShapeItem.Spread sups = (ShapeItem.Spread) sup.items().get(supSpread);
            if (!sups.isDynSpread() && !Objects.equals(subs.var(), sups.var())) {
                return ShapeCheck.fail("Tensor shape mismatch: expected " + sup + ", got " + sub);
            }
            if (subSpread != supSpread
                    || (sub.items().size() - subSpread) != (sup.items().size() - supSpread)) {
                return ShapeCheck.fail("Tensor shape mismatch: expected " + sup + ", got " + sub);
            }
            for (int i = 0; i < sub.items().size(); i++) {
                if (i == subSpread) continue;
                ShapeCheck c =
                        checkAxisSubtype(
                                (ShapeItem.Axis) sub.items().get(i),
                                (ShapeItem.Axis) sup.items().get(i),
                                constraints);
                if (!c.ok()) return c;
            }
            return ShapeCheck.OK;
        }
        return ShapeCheck.fail("Tensor shape mismatch: expected " + sup + ", got " + sub);
    }

    static ShapeCheck checkAxisSubtype(
            ShapeItem.Axis sub, ShapeItem.Axis sup, List<DimConstraint> constraints) {
        // Directional nominal axis labels (BIP033-D6).
        if (sup.label() != null) {
            if (sub.label() == null) {
                return ShapeCheck.fail(
                        "Missing axis label: expected "
                                + sup.format()
                                + ", got unlabeled "
                                + sub.format()
                                + " — use .relabel of (...) ()");
            }
            if (!sup.label().equals(sub.label())) {
                return ShapeCheck.fail(
                        "Axis label mismatch: expected " + sup.label() + ", got " + sub.label());
            }
        }
        // One-way dyn subtyping (BIP033-D4): static d <: dyn; dyn <: dyn; dyn </: static d.
        if (sup.dim() instanceof DimExpr.Dyn) {
            return ShapeCheck.OK;
        }
        if (sub.dim() instanceof DimExpr.Dyn) {
            return ShapeCheck.fail(
                    "Dimension mismatch: expected "
                            + sup.dim().format()
                            + ", got dyn — narrow with 'is' or 'as'");
        }
        if (DimAlgebra.areEquivalent(sub.dim(), sup.dim(), constraints)) {
            return ShapeCheck.OK;
        }
        return ShapeCheck.fail(
                "Dimension mismatch: expected "
                        + sup.dim().format()
                        + ", got "
                        + sub.dim().format());
    }

    /**
     * Computes the least upper bound of two same-dtype tensors (widening mismatched dims to {@code
     * dyn}, stripping mismatched labels, or widening mismatched ranks to {@code dyn...}).
     */
    static Type.Tensor joinTensors(Type.Tensor a, Type.Tensor b, List<DimConstraint> constraints) {
        if (!a.element().equals(b.element())) {
            return null;
        }
        if (a.equals(b)) {
            return a;
        }
        TensorShape sa = a.shape();
        TensorShape sb = b.shape();
        if (sa.isDynRank()
                || sb.isDynRank()
                || !sa.isFixedRank()
                || !sb.isFixedRank()
                || sa.fixedRank() != sb.fixedRank()) {
            return new Type.Tensor(a.element(), TensorShape.DYN_RANK);
        }
        List<ShapeItem> items = new ArrayList<>(sa.fixedRank());
        for (int i = 0; i < sa.fixedRank(); i++) {
            ShapeItem.Axis aa = (ShapeItem.Axis) sa.items().get(i);
            ShapeItem.Axis ba = (ShapeItem.Axis) sb.items().get(i);
            String label = Objects.equals(aa.label(), ba.label()) ? aa.label() : null;
            DimExpr dim =
                    (!aa.dim().hasDyn()
                                    && !ba.dim().hasDyn()
                                    && DimAlgebra.areEquivalent(aa.dim(), ba.dim(), constraints))
                            ? aa.dim()
                            : TensorShape.DYN_DIM;
            items.add(new ShapeItem.Axis(label, dim));
        }
        return new Type.Tensor(a.element(), new TensorShape(items));
    }

    /**
     * Whether two tensor types are statically disjoint for {@code OverloadSolver} ({@code
     * BIP021-D10}, {@code BIP033} §6.4): differing concrete dtypes, differing fixed ranks, or
     * statically unequal concrete constant dims.
     */
    static boolean areDisjoint(Type.Tensor a, Type.Tensor b) {
        if (!(a.element() instanceof Type.TypeVar)
                && !(b.element() instanceof Type.TypeVar)
                && !a.element().equals(b.element())) {
            return true;
        }
        TensorShape sa = a.shape();
        TensorShape sb = b.shape();
        if (sa.isFixedRank() && sb.isFixedRank()) {
            if (sa.fixedRank() != sb.fixedRank()) {
                return true;
            }
            for (int i = 0; i < sa.fixedRank(); i++) {
                DimExpr da = ((ShapeItem.Axis) sa.items().get(i)).dim();
                DimExpr db = ((ShapeItem.Axis) sb.items().get(i)).dim();
                var ca = DimAlgebra.tryConstEval(da);
                var cb = DimAlgebra.tryConstEval(db);
                if (ca.isPresent() && cb.isPresent() && ca.getAsLong() != cb.getAsLong()) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Whether {@code is} or {@code as} targeting {@code target} introduces erased axis labels not
     * already present on {@code source} (requiring an {@code Unchecked cast} warning per {@code
     * BIP033} §6.4).
     */
    static boolean hasErasedTargetLabels(Type source, Type.Tensor target) {
        if (!target.shape().hasAnyLabel()) {
            return false;
        }
        Type base = Type.withoutNull(source);
        if (!(base instanceof Type.Tensor srcTensor)) {
            return true;
        }
        if (!srcTensor.shape().isFixedRank()
                || !target.shape().isFixedRank()
                || srcTensor.shape().fixedRank() != target.shape().fixedRank()) {
            return true;
        }
        for (int i = 0; i < target.shape().fixedRank(); i++) {
            String tgtLabel = ((ShapeItem.Axis) target.shape().items().get(i)).label();
            if (tgtLabel != null) {
                String srcLabel = ((ShapeItem.Axis) srcTensor.shape().items().get(i)).label();
                if (!tgtLabel.equals(srcLabel)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Substitutes solving/generic dim & shape bindings into a tensor shape. */
    static Type.Tensor substitute(Type.Tensor tensor, Map<Type.TypeVar, Type> env) {
        Type elem = Type.mapTypes(tensor.element(), t -> env.getOrDefault(t, null));
        TensorShape shape = tensor.shape().substitute(env);
        return (elem == tensor.element() && shape == tensor.shape())
                ? tensor
                : new Type.Tensor(elem, shape);
    }
}
