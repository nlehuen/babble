package org.babblelang.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.analysis.model.Type;
import org.junit.jupiter.api.Test;

/**
 * Exhaustive Java-value law tests for {@link DimAlgebra}, {@link TensorShape}, and {@link
 * TensorTypeAlgebra} ({@code BIP033-D2}, {@code D3}, {@code D4}, {@code D6}).
 */
class DimAlgebraTestCase {

    private static Type.TypeVar dimVar(String name, int idx) {
        return new Type.TypeVar(
                new Type.SymbolId("test"), name, idx, null, false, Type.TypeVar.Kind.DIM);
    }

    private static Type.TypeVar shapeVar(String name, int idx) {
        return new Type.TypeVar(
                new Type.SymbolId("test"), name, idx, null, false, Type.TypeVar.Kind.SHAPE);
    }

    @Test
    void polynomialIdentitiesAndConvFormulas() {
        Type.TypeVar h = dimVar("H", 0);
        Type.TypeVar a = dimVar("A", 1);
        Type.TypeVar b = dimVar("B", 2);
        Type.TypeVar k = dimVar("K", 3);

        // (T - 1) + 1 == T
        DimExpr tMinus1Plus1 =
                new DimExpr.Add(
                        new DimExpr.Sub(new DimExpr.Var(h), new DimExpr.Const(1)),
                        new DimExpr.Const(1));
        assertTrue(DimAlgebra.areEquivalent(tMinus1Plus1, new DimExpr.Var(h), List.of()));

        // Commutativity and associativity: A + B == B + A; (H * K) * B == B * H * K
        assertTrue(
                DimAlgebra.areEquivalent(
                        new DimExpr.Add(new DimExpr.Var(a), new DimExpr.Var(b)),
                        new DimExpr.Add(new DimExpr.Var(b), new DimExpr.Var(a)),
                        List.of()));
        assertTrue(
                DimAlgebra.areEquivalent(
                        new DimExpr.Mul(
                                new DimExpr.Mul(new DimExpr.Var(h), new DimExpr.Var(k)),
                                new DimExpr.Var(b)),
                        new DimExpr.Mul(
                                new DimExpr.Var(b),
                                new DimExpr.Mul(new DimExpr.Var(h), new DimExpr.Var(k))),
                        List.of()));

        // ResNet same-padding Conv2d: ((H + 2 * 1 - 3) / 1) + 1 == H
        DimExpr convSame =
                new DimExpr.Add(
                        new DimExpr.Div(
                                new DimExpr.Sub(
                                        new DimExpr.Add(
                                                new DimExpr.Var(h),
                                                new DimExpr.Mul(
                                                        new DimExpr.Const(2),
                                                        new DimExpr.Const(1))),
                                        new DimExpr.Const(3)),
                                new DimExpr.Const(1)),
                        new DimExpr.Const(1));
        assertTrue(DimAlgebra.areEquivalent(convSame, new DimExpr.Var(h), List.of()));

        // Stride-2 conv: ((H + 2 * 2 - 4) / 2) + 1 == H / 2 + 1
        DimExpr convS2 =
                new DimExpr.Add(
                        new DimExpr.Div(
                                new DimExpr.Sub(
                                        new DimExpr.Add(
                                                new DimExpr.Var(h),
                                                new DimExpr.Mul(
                                                        new DimExpr.Const(2),
                                                        new DimExpr.Const(2))),
                                        new DimExpr.Const(4)),
                                new DimExpr.Const(2)),
                        new DimExpr.Const(1));
        DimExpr expectedS2 =
                new DimExpr.Add(
                        new DimExpr.Div(new DimExpr.Var(h), new DimExpr.Const(2)),
                        new DimExpr.Const(1));
        assertTrue(DimAlgebra.areEquivalent(convS2, expectedS2, List.of()));

        // (2 * H + 4) / 2 == H + 2
        DimExpr divExact =
                new DimExpr.Div(
                        new DimExpr.Add(
                                new DimExpr.Mul(new DimExpr.Const(2), new DimExpr.Var(h)),
                                new DimExpr.Const(4)),
                        new DimExpr.Const(2));
        assertTrue(
                DimAlgebra.areEquivalent(
                        divExact,
                        new DimExpr.Add(new DimExpr.Var(h), new DimExpr.Const(2)),
                        List.of()));
    }

    @Test
    void egraphEqualitySaturationUnderConstraints() {
        Type.TypeVar b = dimVar("B", 0);
        Type.TypeVar h = dimVar("H", 1);
        Type.TypeVar k = dimVar("K", 2);
        Type.TypeVar d = dimVar("D", 3);
        Type.TypeVar m = dimVar("M", 4);
        Type.TypeVar n = dimVar("N", 5);
        Type.TypeVar p = dimVar("P", 6);
        Type.TypeVar q = dimVar("Q", 7);

        // D == H * K => B * D == B * H * K
        DimConstraint c1 =
                new DimConstraint(
                        new DimExpr.Var(d),
                        new DimExpr.Mul(new DimExpr.Var(h), new DimExpr.Var(k)));
        assertTrue(
                DimAlgebra.areEquivalent(
                        new DimExpr.Mul(new DimExpr.Var(b), new DimExpr.Var(d)),
                        new DimExpr.Mul(
                                new DimExpr.Mul(new DimExpr.Var(b), new DimExpr.Var(h)),
                                new DimExpr.Var(k)),
                        List.of(c1)));
        // Without the constraint, B * D != B * H * K
        assertFalse(
                DimAlgebra.areEquivalent(
                        new DimExpr.Mul(new DimExpr.Var(b), new DimExpr.Var(d)),
                        new DimExpr.Mul(
                                new DimExpr.Mul(new DimExpr.Var(b), new DimExpr.Var(h)),
                                new DimExpr.Var(k)),
                        List.of()));

        // M * N == P * Q => (M, N) reshape to (P, Q) succeeds
        DimConstraint c2 =
                new DimConstraint(
                        new DimExpr.Mul(new DimExpr.Var(m), new DimExpr.Var(n)),
                        new DimExpr.Mul(new DimExpr.Var(p), new DimExpr.Var(q)));
        TensorShape mn =
                new TensorShape(
                        List.of(
                                new ShapeItem.Axis(new DimExpr.Var(m)),
                                new ShapeItem.Axis(new DimExpr.Var(n))));
        TensorShape pq =
                new TensorShape(
                        List.of(
                                new ShapeItem.Axis(new DimExpr.Var(p)),
                                new ShapeItem.Axis(new DimExpr.Var(q))));
        assertTrue(DimAlgebra.productsEqual(mn, pq, List.of(c2)));
        assertFalse(DimAlgebra.productsEqual(mn, pq, List.of()));

        // Batch... prefix cancels on both sides of reshape
        Type.TypeVar batch = shapeVar("Batch", 8);
        TensorShape sOld =
                new TensorShape(
                        List.of(
                                new ShapeItem.Spread(batch),
                                new ShapeItem.Axis(new DimExpr.Var(d))));
        TensorShape sNew =
                new TensorShape(
                        List.of(
                                new ShapeItem.Spread(batch),
                                new ShapeItem.Axis(new DimExpr.Var(h)),
                                new ShapeItem.Axis(new DimExpr.Var(k))));
        assertTrue(DimAlgebra.productsEqual(sOld, sNew, List.of(c1)));
    }

    @Test
    void monomialUnificationAndValidationAndDynNeverSelfEqual() {
        Type.TypeVar h = dimVar("H", 0);
        Map<Type.TypeVar, DimExpr> bindings = new LinkedHashMap<>();
        // H * 64 == 768 => H = 12
        assertTrue(
                DimAlgebra.unify(
                        new DimExpr.Mul(new DimExpr.Var(h), new DimExpr.Const(64)),
                        new DimExpr.Const(768),
                        bindings,
                        List.of()));
        assertEquals(OptionalLong.of(12), DimAlgebra.tryConstEval(bindings.get(h)));

        // Non-divisible: H * 64 == 700 fails
        Map<Type.TypeVar, DimExpr> bad = new LinkedHashMap<>();
        assertFalse(
                DimAlgebra.unify(
                        new DimExpr.Mul(new DimExpr.Var(h), new DimExpr.Const(64)),
                        new DimExpr.Const(700),
                        bad,
                        List.of()));

        // dyn is NEVER statically equivalent to dyn (BIP033-D4)
        assertFalse(DimAlgebra.areEquivalent(TensorShape.DYN_DIM, TensorShape.DYN_DIM, List.of()));

        // Negative constant and div-by-zero validation
        assertFalse(
                DimAlgebra.validate(new DimExpr.Sub(new DimExpr.Const(2), new DimExpr.Const(5)))
                        .isOk());
        assertFalse(
                DimAlgebra.validate(new DimExpr.Div(new DimExpr.Var(h), new DimExpr.Const(0)))
                        .isOk());
        assertTrue(DimAlgebra.validate(new DimExpr.Const(0)).isOk());
    }

    @Test
    void directionalAxisLabelsAndOneWayDynSubtyping() {
        Type.TypeVar b = dimVar("B", 0);
        ShapeItem.Axis batchB = new ShapeItem.Axis("batch", new DimExpr.Var(b));
        ShapeItem.Axis seqB = new ShapeItem.Axis("seq", new DimExpr.Var(b));
        ShapeItem.Axis unlabB = new ShapeItem.Axis(null, new DimExpr.Var(b));
        ShapeItem.Axis batchDyn = new ShapeItem.Axis("batch", TensorShape.DYN_DIM);
        ShapeItem.Axis unlabDyn = new ShapeItem.Axis(null, TensorShape.DYN_DIM);

        assertTrue(TensorTypeAlgebra.checkAxisSubtype(batchB, batchB, List.of()).ok());
        assertTrue(TensorTypeAlgebra.checkAxisSubtype(batchB, unlabB, List.of()).ok());
        assertTrue(TensorTypeAlgebra.checkAxisSubtype(batchB, batchDyn, List.of()).ok());
        assertTrue(TensorTypeAlgebra.checkAxisSubtype(batchB, unlabDyn, List.of()).ok());
        assertFalse(TensorTypeAlgebra.checkAxisSubtype(batchB, seqB, List.of()).ok());
        assertFalse(TensorTypeAlgebra.checkAxisSubtype(unlabB, batchB, List.of()).ok());
        assertFalse(TensorTypeAlgebra.checkAxisSubtype(batchDyn, batchB, List.of()).ok());
        assertFalse(TensorTypeAlgebra.checkAxisSubtype(unlabDyn, unlabB, List.of()).ok());
    }
}
