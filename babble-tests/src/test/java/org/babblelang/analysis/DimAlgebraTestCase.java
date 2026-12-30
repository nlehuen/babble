package org.babblelang.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.SymbolId;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.analysis.model.TupleElem;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.types.DimAlgebra;
import org.babblelang.analysis.types.TensorTypeAlgebra;
import org.babblelang.common.ClassShape;
import org.junit.jupiter.api.Test;

/**
 * Exhaustive Java-value law tests for {@link DimAlgebra}, {@link TensorShape}, and {@link
 * TensorTypeAlgebra} ({@code BIP033-D2}, {@code D3}, {@code D4}, {@code D6}).
 */
class DimAlgebraTestCase {

    private static TypeVar dimVar(String name, int idx) {
        return new TypeVar(new SymbolId("test"), name, idx, null, false, TypeVar.Kind.DIM);
    }

    private static TypeVar shapeVar(String name, int idx) {
        return new TypeVar(new SymbolId("test"), name, idx, null, false, TypeVar.Kind.SHAPE);
    }

    /** Single variables, paths, and constants take a shortcut: same answers as normalizing. */
    @Test
    void atomsAgreeWithTheirNormalizedForm() {
        TypeVar h = dimVar("H", 0);
        DimExpr path =
                new DimExpr.Path(
                        new TensorShape.DimRoot.Local(new SymbolId("m"), "m"), List.of("n"));
        for (DimExpr atom : List.of(new DimExpr.Var(h), path, new DimExpr.Const(7))) {
            DimExpr plusZero = new DimExpr.Add(atom, new DimExpr.Const(0));
            assertEquals(atom, DimAlgebra.simplify(atom));
            assertEquals(atom, DimAlgebra.simplify(plusZero));
            assertEquals(DimAlgebra.tryConstEval(plusZero), DimAlgebra.tryConstEval(atom));
            assertTrue(DimAlgebra.areEquivalent(atom, atom, List.of()));
            assertTrue(DimAlgebra.areEquivalent(atom, plusZero, List.of()));
        }
        assertFalse(DimAlgebra.areEquivalent(path, new DimExpr.Var(h), List.of()));
        assertEquals(
                new DimExpr.Sub(new DimExpr.Const(0), new DimExpr.Const(3)),
                DimAlgebra.simplify(new DimExpr.Const(-3)));
        // Two different atoms can still be equal under a constraint.
        assertTrue(
                DimAlgebra.areEquivalent(
                        path,
                        new DimExpr.Var(h),
                        List.of(new DimConstraint(new DimExpr.Var(h), path))));
    }

    @Test
    void polynomialIdentitiesAndConvFormulas() {
        TypeVar h = dimVar("H", 0);
        TypeVar a = dimVar("A", 1);
        TypeVar b = dimVar("B", 2);
        TypeVar k = dimVar("K", 3);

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
        TypeVar b = dimVar("B", 0);
        TypeVar h = dimVar("H", 1);
        TypeVar k = dimVar("K", 2);
        TypeVar d = dimVar("D", 3);
        TypeVar m = dimVar("M", 4);
        TypeVar n = dimVar("N", 5);
        TypeVar p = dimVar("P", 6);
        TypeVar q = dimVar("Q", 7);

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
        TypeVar batch = shapeVar("Batch", 8);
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
        TypeVar h = dimVar("H", 0);
        Map<TypeVar, DimExpr> bindings = new LinkedHashMap<>();
        // H * 64 == 768 => H = 12
        assertTrue(
                DimAlgebra.unify(
                        new DimExpr.Mul(new DimExpr.Var(h), new DimExpr.Const(64)),
                        new DimExpr.Const(768),
                        bindings,
                        List.of()));
        assertEquals(OptionalLong.of(12), DimAlgebra.tryConstEval(bindings.get(h)));

        // Non-divisible: H * 64 == 700 fails
        Map<TypeVar, DimExpr> bad = new LinkedHashMap<>();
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
        TypeVar b = dimVar("B", 0);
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

    @Test
    void pathDependentDimsAlphaEquivalenceAndConstraintSaturation() {
        // Param roots are alpha-equivalent by index regardless of display name.
        DimExpr.Path p0a = new DimExpr.Path(new TensorShape.DimRoot.Param(0, "cfg"), List.of("D"));
        DimExpr.Path p0b =
                new DimExpr.Path(new TensorShape.DimRoot.Param(0, "config"), List.of("D"));
        DimExpr.Path p1 = new DimExpr.Path(new TensorShape.DimRoot.Param(1, "cfg"), List.of("D"));
        assertTrue(DimAlgebra.areEquivalent(p0a, p0b, List.of()));
        assertFalse(DimAlgebra.areEquivalent(p0a, p1, List.of()));

        // Distinct Local symbols with the same display name never unify.
        DimExpr.Path locA =
                new DimExpr.Path(
                        new TensorShape.DimRoot.Local(new SymbolId("c@1"), "c"), List.of("D"));
        DimExpr.Path locB =
                new DimExpr.Path(
                        new TensorShape.DimRoot.Local(new SymbolId("c@2"), "c"), List.of("D"));
        assertFalse(DimAlgebra.areEquivalent(locA, locB, List.of()));

        // Path-dependent E-graph constraint saturation:
        // given c.H == c.Hkv * c.G and c.D == c.H * c.K => c.D == c.Hkv * c.G * c.K.
        TensorShape.DimRoot root = new TensorShape.DimRoot.This("ModelConfig#1");
        DimExpr.Path h = new DimExpr.Path(root, List.of("H"));
        DimExpr.Path hkv = new DimExpr.Path(root, List.of("Hkv"));
        DimExpr.Path g = new DimExpr.Path(root, List.of("G"));
        DimExpr.Path k = new DimExpr.Path(root, List.of("K"));
        DimExpr.Path d = new DimExpr.Path(root, List.of("D"));
        DimConstraint c1 = new DimConstraint(h, new DimExpr.Mul(hkv, g));
        DimConstraint c2 = new DimConstraint(d, new DimExpr.Mul(h, k));
        DimExpr triple = new DimExpr.Mul(new DimExpr.Mul(hkv, g), k);
        assertTrue(DimAlgebra.areEquivalent(d, triple, List.of(c1, c2)));
        assertFalse(DimAlgebra.areEquivalent(d, new DimExpr.Mul(hkv, k), List.of(c1, c2)));
    }

    @Test
    void pathDimTransformsLawTests() {
        TensorShape.DimRoot.This th = new TensorShape.DimRoot.This("Rec#1");
        TensorShape.DimRoot.Param p0 = new TensorShape.DimRoot.Param(0, "cfg");
        TensorShape.DimRoot.Local loc = new TensorShape.DimRoot.Local(new SymbolId("x@1"), "x");
        DimExpr.Path thisD = new DimExpr.Path(th, List.of("D"));
        DimExpr.Path paramD = new DimExpr.Path(p0, List.of("D"));
        DimExpr.Path locPath = new DimExpr.Path(loc, List.of());

        Type.Tensor tenThis =
                new Type.Tensor(
                        Type.FLOAT, new TensorShape(List.of(new ShapeItem.Axis("a", thisD))));
        Type.Tensor tenParam =
                new Type.Tensor(
                        Type.FLOAT, new TensorShape(List.of(new ShapeItem.Axis(null, paramD))));
        TypeDescriptor td =
                new TypeDescriptor("Rec#1", ClassShape.Kind.VALUE_CLASS, "Rec", List.of("T"), true);
        InstanceType refined =
                new InstanceType(
                        td,
                        List.of(tenThis),
                        List.of(org.babblelang.analysis.model.Capability.CONST_SHARED),
                        java.util.Map.of("D", thisD));
        TupleType tup =
                new TupleType(
                        List.of(
                                new TupleElem(
                                        tenParam,
                                        org.babblelang.analysis.model.Capability.CONST_SHARED)));
        Type.Array arr =
                new Type.Array(tenParam, org.babblelang.analysis.model.Capability.CONST_SHARED);
        Type.Slice sl =
                new Type.Slice(tenParam, org.babblelang.analysis.model.Capability.CONST_SHARED);
        Type.Union un = (Type.Union) Type.union(List.of(tenParam, Type.NULL));
        JavaInstanceType ji =
                new JavaInstanceType(
                        List.class,
                        List.of(tenParam),
                        List.of(org.babblelang.analysis.model.Capability.CONST_SHARED));
        FunctionType fn =
                new FunctionType(
                        List.of(),
                        List.of(new CallableParam("t", tenParam, false, false, false, true)),
                        tenParam);

        assertFalse(PathDimTransforms.hasAnyPath(null));
        assertFalse(PathDimTransforms.hasAnyPath(Type.INT));
        assertTrue(PathDimTransforms.hasAnyPath(refined));
        assertTrue(PathDimTransforms.hasAnyPath(tup));
        assertTrue(PathDimTransforms.hasAnyPath(arr));
        assertTrue(PathDimTransforms.hasAnyPath(sl));
        assertTrue(PathDimTransforms.hasAnyPath(un));
        assertTrue(PathDimTransforms.hasAnyPath(ji));
        assertTrue(PathDimTransforms.hasAnyPath(fn));
        assertEquals(java.util.Set.of(0), PathDimTransforms.collectParamIndices(fn));
        assertEquals(java.util.Set.of(), PathDimTransforms.collectParamIndices(null));

        // substituteThisInType + applyRefinementsToThis + substituteThisPath + substituteThisTypeId
        assertNull(PathDimTransforms.substituteThisInType(null, "Rec#1", locPath, null));
        assertEquals(
                Type.INT, PathDimTransforms.substituteThisInType(Type.INT, "Rec#1", locPath, null));
        Type sub1 =
                PathDimTransforms.substituteThisInType(
                        refined, "Rec#1", locPath, java.util.Map.of("D", new DimExpr.Const(4)));
        assertTrue(
                sub1 instanceof InstanceType si
                        && si.dimRefinements().get("D").equals(new DimExpr.Const(4)));
        Type sub2 =
                PathDimTransforms.substituteThisInType(
                        refined, "Rec#1", locPath, java.util.Map.of());
        assertTrue(sub2 instanceof InstanceType);
        assertEquals(
                refined,
                PathDimTransforms.applyRefinementsToThis(refined, "Rec#1", java.util.Map.of()));
        Type refApplied =
                PathDimTransforms.applyRefinementsToThis(
                        refined, "Rec#1", java.util.Map.of("D", new DimExpr.Const(8)));
        assertTrue(
                refApplied instanceof InstanceType si
                        && si.dimRefinements().get("D").equals(new DimExpr.Const(8)));
        assertEquals(
                new DimExpr.Path(loc, List.of("D")),
                PathDimTransforms.substituteThisPath(thisD, "Rec#1", locPath));
        assertEquals(
                new DimExpr.Const(5),
                PathDimTransforms.substituteThisPath(new DimExpr.Const(5), "Rec#1", locPath));
        assertEquals(thisD, PathDimTransforms.substituteThisTypeId(thisD, "Rec#1", "Rec#1"));
        assertEquals(
                new DimExpr.Path(new TensorShape.DimRoot.This("Sub#2"), List.of("D")),
                PathDimTransforms.substituteThisTypeId(thisD, "Rec#1", "Sub#2"));

        // substituteParamPaths with present path, missing path (widen to dyn), and dim arg
        Type subFn =
                PathDimTransforms.substituteParamPaths(
                        fn, java.util.Map.of(0, locPath), java.util.Map.of(), false);
        assertFalse(PathDimTransforms.hasAnyParamPath(subFn));
        Type widenedFn =
                PathDimTransforms.substituteParamPaths(
                        fn, java.util.Map.of(), java.util.Map.of(), true);
        assertFalse(PathDimTransforms.hasAnyPath(widenedFn));
        Type unchanged =
                PathDimTransforms.substituteParamPaths(
                        tenParam, java.util.Map.of(), java.util.Map.of(), false);
        assertEquals(tenParam, unchanged);
        Type directDim =
                PathDimTransforms.substituteParamPaths(
                        new Type.Tensor(
                                Type.FLOAT,
                                new TensorShape(
                                        List.of(
                                                new ShapeItem.Axis(
                                                        null, new DimExpr.Path(p0, List.of()))))),
                        java.util.Map.of(),
                        java.util.Map.of(0, new DimExpr.Const(16)),
                        false);
        assertTrue(directDim instanceof Type.Tensor tt && tt.shape().toString().contains("16"));

        // mapDimsInType drops Dyn refinements cleanly
        Type dropped = PathDimTransforms.mapDimsInType(refined, d -> TensorShape.DYN_DIM);
        assertTrue(dropped instanceof InstanceType di && di.dimRefinements().isEmpty());
        assertNull(PathDimTransforms.mapDimsInType(null, d -> d));
    }
}
