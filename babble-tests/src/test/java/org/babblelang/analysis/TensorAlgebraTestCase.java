package org.babblelang.analysis;

import static org.junit.jupiter.api.Assertions.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.analysis.model.Type;
import org.junit.jupiter.api.Test;

/**
 * Direct Java-value law tests for {@link DimAlgebra}, {@link TensorShape}, {@link TensorBroadcast},
 * and {@link EinsumChecker} ({@code BIP033}).
 */
public class TensorAlgebraTestCase {

    private static final Type.SymbolId OWNER = new Type.SymbolId("tensor_algebra_test.ba");

    private static Type.TypeVar dimVar(String name, int idx) {
        return new Type.TypeVar(OWNER, name, idx, null, false, Type.TypeVar.Kind.DIM);
    }

    private static DimExpr v(Type.TypeVar tv) {
        return new DimExpr.Var(tv);
    }

    private static DimExpr c(long n) {
        return new DimExpr.Const(n);
    }

    private static ShapeItem.Axis ax(String label, DimExpr d) {
        return new ShapeItem.Axis(label, d);
    }

    private static ShapeItem.Axis ax(DimExpr d) {
        return new ShapeItem.Axis(null, d);
    }

    @Test
    public void dimAlgebraValidateSimplifyAndEquivalence() {
        Type.TypeVar n = dimVar("N", 0);
        Type.TypeVar m = dimVar("M", 1);
        Type.TypeVar d = dimVar("D", 2);
        Type.TypeVar h = dimVar("H", 3);
        Type.TypeVar k = dimVar("K", 4);

        assertTrue(DimAlgebra.validate(c(4)).isOk());
        assertFalse(DimAlgebra.validate(c(-1)).isOk());
        assertFalse(DimAlgebra.validate(new DimExpr.Div(v(n), c(0))).isOk());
        assertFalse(DimAlgebra.validate(new DimExpr.Div(c(4), c(-2))).isOk());
        assertTrue(DimAlgebra.validate(TensorShape.DYN_DIM).isOk());

        // Polynomial cancellation, floorDiv, and E-graph equivalence
        DimExpr conv =
                new DimExpr.Add(
                        new DimExpr.Sub(new DimExpr.Add(v(n), new DimExpr.Mul(c(2), c(1))), c(3)),
                        c(1));
        assertTrue(DimAlgebra.areEquivalent(conv, v(n), List.of()));
        assertTrue(
                DimAlgebra.areEquivalent(
                        new DimExpr.Div(new DimExpr.Mul(c(4), v(n)), c(2)),
                        new DimExpr.Mul(c(2), v(n)),
                        List.of()));
        assertTrue(
                DimAlgebra.areEquivalent(
                        new DimExpr.Div(new DimExpr.Mul(v(n), v(m)), v(n)), v(m), List.of()));
        assertTrue(DimAlgebra.areEquivalent(new DimExpr.Div(v(n), c(1)), v(n), List.of()));
        assertEquals(3L, DimAlgebra.tryConstEval(new DimExpr.Div(c(7), c(2))).orElseThrow());
        assertTrue(
                DimAlgebra.areEquivalent(
                        new DimExpr.Div(new DimExpr.Add(new DimExpr.Mul(c(2), v(n)), c(4)), c(2)),
                        new DimExpr.Add(v(n), c(2)),
                        List.of()));
        assertFalse(
                DimAlgebra.areEquivalent(
                        new DimExpr.Div(v(n), c(2)), new DimExpr.Div(v(m), c(2)), List.of()));
        assertFalse(DimAlgebra.areEquivalent(TensorShape.DYN_DIM, v(n), List.of()));

        // Constraint-backed equivalence through E-graph & substitutions
        List<DimConstraint> cs = List.of(new DimConstraint(v(d), new DimExpr.Mul(v(h), v(k))));
        assertTrue(DimAlgebra.areEquivalent(v(d), new DimExpr.Mul(v(k), v(h)), cs));
        assertTrue(
                DimAlgebra.areEquivalent(
                        new DimExpr.Mul(c(2), v(d)),
                        new DimExpr.Mul(new DimExpr.Mul(v(h), c(2)), v(k)),
                        cs));
        assertTrue(DimAlgebra.areEquivalent(new DimExpr.Div(v(d), v(h)), v(k), cs));

        // productsEqual on shapes
        TensorShape s1 = new TensorShape(List.of(ax(v(n)), ax(v(d))));
        TensorShape s2 = new TensorShape(List.of(ax(v(n)), ax(v(h)), ax(v(k))));
        TensorShape s3 = new TensorShape(List.of(ax(v(n)), ax(v(m))));
        assertTrue(DimAlgebra.productsEqual(s1, s2, cs));
        assertFalse(DimAlgebra.productsEqual(s1, s3, cs));
        assertFalse(DimAlgebra.productsEqual(TensorShape.DYN_RANK, s1, cs));
        assertTrue(
                DimAlgebra.productsEqual(
                        new TensorShape(List.of()), new TensorShape(List.of(ax(c(1)))), List.of()));
    }

    @Test
    public void dimAlgebraUnifyLinearAndSymbolicPatterns() {
        Type.TypeVar n = dimVar("N", 0);
        Type.TypeVar h = dimVar("H", 1);
        Type.TypeVar k = dimVar("K", 2);

        Map<Type.TypeVar, DimExpr> b1 = new LinkedHashMap<>();
        assertTrue(DimAlgebra.unify(new DimExpr.Mul(v(n), c(4)), c(12), b1, List.of()));
        assertEquals(c(3), b1.get(n));

        Map<Type.TypeVar, DimExpr> b2 = new LinkedHashMap<>();
        assertTrue(DimAlgebra.unify(new DimExpr.Mul(c(4), v(n)), c(12), b2, List.of()));
        assertEquals(c(3), b2.get(n));
        assertFalse(
                DimAlgebra.unify(
                        new DimExpr.Mul(c(4), v(n)), c(13), new LinkedHashMap<>(), List.of()));

        Map<Type.TypeVar, DimExpr> b3 = new LinkedHashMap<>();
        assertTrue(DimAlgebra.unify(new DimExpr.Add(v(n), c(2)), c(7), b3, List.of()));
        assertEquals(c(5), b3.get(n));

        Map<Type.TypeVar, DimExpr> b4 = new LinkedHashMap<>();
        assertTrue(DimAlgebra.unify(new DimExpr.Add(c(2), v(n)), c(7), b4, List.of()));
        assertEquals(c(5), b4.get(n));
        assertFalse(
                DimAlgebra.unify(
                        new DimExpr.Add(v(n), c(8)), c(5), new LinkedHashMap<>(), List.of()));

        Map<Type.TypeVar, DimExpr> b5 = new LinkedHashMap<>();
        assertTrue(DimAlgebra.unify(new DimExpr.Sub(v(n), c(3)), c(4), b5, List.of()));
        assertEquals(c(7), b5.get(n));

        // Symbolic linear unify + product unify with prebound factor
        Map<Type.TypeVar, DimExpr> b6 = new LinkedHashMap<>();
        b6.put(h, c(3));
        assertTrue(DimAlgebra.unify(new DimExpr.Mul(v(h), v(k)), c(12), b6, List.of()));
        assertEquals(c(4), b6.get(k));

        Map<Type.TypeVar, DimExpr> b7 = new LinkedHashMap<>();
        assertTrue(DimAlgebra.unify(TensorShape.DYN_DIM, c(4), b7, List.of()));
        assertFalse(DimAlgebra.unify(c(4), TensorShape.DYN_DIM, b7, List.of()));
        assertFalse(DimAlgebra.unify(null, c(4), b7, List.of()));
        assertTrue(
                DimAlgebra.unify(
                        new DimExpr.Add(v(n), c(1)), new DimExpr.Add(v(h), c(1)), b7, List.of()));
        assertEquals(v(h), b7.get(n));
    }

    @Test
    public void tensorShapeAxisInversionAndFormatting() {
        Type.TypeVar n = dimVar("N", 0);
        Type.TypeVar m = dimVar("M", 1);

        assertEquals(new TensorShape.AxisInversion.Linear("N", 1, 0), TensorShape.invertAxis(v(n)));
        assertEquals(
                new TensorShape.AxisInversion.Linear("N", 4, 0),
                TensorShape.invertAxis(new DimExpr.Mul(c(4), v(n))));
        assertEquals(
                new TensorShape.AxisInversion.Linear("N", 4, 0),
                TensorShape.invertAxis(new DimExpr.Mul(v(n), c(4))));
        assertEquals(
                new TensorShape.AxisInversion.Product("N", "M"),
                TensorShape.invertAxis(new DimExpr.Mul(v(n), v(m))));
        assertEquals(
                new TensorShape.AxisInversion.Linear("N", 1, 3),
                TensorShape.invertAxis(new DimExpr.Add(v(n), c(3))));
        assertEquals(
                new TensorShape.AxisInversion.Linear("N", 1, 3),
                TensorShape.invertAxis(new DimExpr.Add(c(3), v(n))));
        assertEquals(
                new TensorShape.AxisInversion.Linear("N", 1, -2),
                TensorShape.invertAxis(new DimExpr.Sub(v(n), c(2))));
        assertNull(TensorShape.invertAxis(c(5)));
        assertEquals(
                3,
                ((TensorShape.AxisInversion.Linear)
                                TensorShape.invertAxis(new DimExpr.Mul(c(4), v(n))))
                        .solve(12));
        assertEquals(
                6,
                ((TensorShape.AxisInversion.Linear)
                                TensorShape.invertAxis(new DimExpr.Sub(v(n), c(2))))
                        .solve(4));
    }

    @Test
    public void tensorBroadcastAndEinsumEdgeCases() {
        TensorShape r2c3 = new TensorShape(List.of(ax("r", c(2)), ax("c", c(3))));
        TensorShape c3 = new TensorShape(List.of(ax("c", c(3))));
        TensorShape c1 = new TensorShape(List.of(ax("c", c(1))));
        TensorShape c4 = new TensorShape(List.of(ax("c", c(4))));
        TensorShape cDyn = new TensorShape(List.of(ax("c", TensorShape.DYN_DIM)));
        TensorShape z3 = new TensorShape(List.of(ax("z", c(3))));

        assertTrue(TensorBroadcast.broadcast(r2c3, c3, List.of()).ok());
        assertTrue(TensorBroadcast.broadcast(c3, r2c3, List.of()).ok());
        assertTrue(TensorBroadcast.broadcast(r2c3, c1, List.of()).ok());
        assertTrue(TensorBroadcast.broadcast(r2c3, cDyn, List.of()).ok());
        assertTrue(TensorBroadcast.broadcast(cDyn, r2c3, List.of()).ok());
        assertFalse(TensorBroadcast.broadcast(r2c3, c4, List.of()).ok());
        assertFalse(TensorBroadcast.broadcast(r2c3, z3, List.of()).ok());
        assertTrue(TensorBroadcast.broadcast(TensorShape.DYN_RANK, r2c3, List.of()).ok());

        Type.Tensor t23 = new Type.Tensor(Type.FLOAT, new TensorShape(List.of(ax(c(2)), ax(c(3)))));
        Type.Tensor t34 = new Type.Tensor(Type.FLOAT, new TensorShape(List.of(ax(c(3)), ax(c(4)))));
        Type.Tensor tDyn = new Type.Tensor(Type.FLOAT, TensorShape.DYN_RANK);
        assertFalse(EinsumChecker.checkEinsum("", List.of(t23), List.of()).ok());
        assertFalse(EinsumChecker.checkEinsum("i->j->k", List.of(t23), List.of()).ok());
        assertFalse(EinsumChecker.checkEinsum("ij,jk->ik", List.of(t23), List.of()).ok());
        assertFalse(EinsumChecker.checkEinsum("i1->i", List.of(t23), List.of()).ok());
        assertFalse(EinsumChecker.checkEinsum("i..j->ij", List.of(t23), List.of()).ok());
        assertFalse(EinsumChecker.checkEinsum("ij->ii", List.of(t23), List.of()).ok());
        assertFalse(EinsumChecker.checkEinsum("ij->iz", List.of(t23), List.of()).ok());
        assertTrue(EinsumChecker.checkEinsum("ij,jk", List.of(t23, t34), List.of()).ok());
        assertTrue(
                EinsumChecker.checkEinsum("...ij,...jk->...ik", List.of(t23, t34), List.of()).ok());
        assertTrue(EinsumChecker.checkEinsum("ij,jk->ik", List.of(tDyn, t34), List.of()).ok());

        // tensor.contract edge cases
        Type.Tensor labA = new Type.Tensor(Type.FLOAT, r2c3);
        Type.Tensor labB =
                new Type.Tensor(Type.FLOAT, new TensorShape(List.of(ax("c", c(3)), ax("d", c(4)))));
        assertTrue(EinsumChecker.checkContract(labA, labB, List.of("c"), List.of()).ok());
        assertFalse(EinsumChecker.checkContract(labA, labB, List.of(), List.of()).ok());
        assertFalse(EinsumChecker.checkContract(tDyn, labB, List.of("c"), List.of()).ok());
        assertFalse(EinsumChecker.checkContract(t23, labB, List.of("c"), List.of()).ok());
        assertFalse(EinsumChecker.checkContract(labA, t34, List.of("c"), List.of()).ok());
        assertFalse(EinsumChecker.checkContract(labA, labB, List.of("missing"), List.of()).ok());
    }

    @Test
    public void tensorShapeDimAlgebraHalfFloatAndInterpreterUnreachableBranches() {
        Type.SymbolId sid = new Type.SymbolId("u");
        Type.TypeVar n = new Type.TypeVar(sid, "N", 0, null, false, Type.TypeVar.Kind.DIM);
        Type.TypeVar m = new Type.TypeVar(sid, "M", 1, null, false, Type.TypeVar.Kind.DIM);
        Type.TypeVar p = new Type.TypeVar(sid, "P", 2, null, false, Type.TypeVar.Kind.DIM);
        Type.TypeVar q = new Type.TypeVar(sid, "Q", 3, null, false, Type.TypeVar.Kind.DIM);
        Type.TypeVar s = new Type.TypeVar(sid, "S", 4, null, false, Type.TypeVar.Kind.SHAPE);

        // TensorShape formatting, toString, hasDyn, substitute, isFullyLabeled, DimConstraint
        DimExpr dyn = TensorShape.DYN_DIM;
        DimExpr addDyn = new DimExpr.Add(v(n), dyn);
        DimExpr subWrap = new DimExpr.Sub(v(n), new DimExpr.Add(v(m), c(1)));
        DimExpr subSub = new DimExpr.Sub(v(n), new DimExpr.Sub(v(m), c(1)));
        DimExpr divWrap = new DimExpr.Div(new DimExpr.Add(v(n), c(1)), new DimExpr.Mul(v(m), c(2)));
        DimExpr divPlain = new DimExpr.Div(v(n), c(2));
        assertTrue(addDyn.hasDyn());
        assertTrue(new DimExpr.Sub(dyn, c(1)).hasDyn());
        assertTrue(new DimExpr.Sub(c(1), dyn).hasDyn());
        assertTrue(new DimExpr.Mul(dyn, c(2)).hasDyn());
        assertTrue(new DimExpr.Mul(c(2), dyn).hasDyn());
        assertTrue(new DimExpr.Div(dyn, c(2)).hasDyn());
        assertTrue(new DimExpr.Div(c(2), dyn).hasDyn());
        assertFalse(subWrap.hasDyn());
        assertEquals("N - (M + 1)", subWrap.toString());
        assertEquals("N - (M - 1)", subSub.toString());
        assertEquals("(N + 1) / (M * 2)", divWrap.toString());
        assertEquals("N / 2", divPlain.toString());
        assertEquals("dyn", dyn.toString());
        assertEquals("N", v(n).toString());
        assertEquals("N + dyn", addDyn.toString());
        assertEquals("N * 2", new DimExpr.Mul(v(n), c(2)).toString());
        assertSame(subWrap, subWrap.substitute(null));
        assertSame(subWrap, subWrap.substitute(Map.of()));
        assertEquals(
                new DimExpr.Div(new DimExpr.Add(c(4), c(1)), new DimExpr.Mul(c(3), c(2))),
                divWrap.substitute(
                        Map.of(n, new Type.DimArg(c(4), null), m, new Type.DimArg(c(3), null))));

        TensorShape.DimConstraint dc = new TensorShape.DimConstraint(v(n), v(m));
        assertSame(dc, dc.substitute(null));
        assertSame(dc, dc.substitute(Map.of()));
        assertSame(dc, dc.substitute(Map.of(p, new Type.DimArg(c(1), null))));
        assertNotEquals(dc, dc.substitute(Map.of(n, new Type.DimArg(c(5), null))));
        java.util.Set<Type.TypeVar> vars = new java.util.HashSet<>();
        dc.collectVars(vars);
        assertTrue(vars.contains(n) && vars.contains(m));
        assertEquals("N == M", dc.toString());

        ShapeItem.Axis unlabeled = new ShapeItem.Axis(c(3));
        assertSame(unlabeled, unlabeled.unlabeled());
        assertSame(unlabeled, unlabeled.withLabel(null));
        assertEquals("r", unlabeled.withLabel("r").label());
        assertEquals(null, unlabeled.withLabel("r").unlabeled().label());

        TensorShape spreadShape = new TensorShape(List.of(new ShapeItem.Spread(s), ax("r", v(n))));
        assertFalse(spreadShape.isFullyLabeled());
        assertFalse(new TensorShape(List.of()).isFullyLabeled());
        assertTrue(new TensorShape(List.of(ax("r", c(2)))).isFullyLabeled());
        assertFalse(new TensorShape(List.of(ax(c(2)))).isFullyLabeled());
        assertSame(spreadShape, spreadShape.substitute(null));
        assertSame(spreadShape, spreadShape.substitute(Map.of()));
        TensorShape subSpread =
                spreadShape.substitute(
                        Map.of(
                                s,
                                new Type.ShapeArg(new TensorShape(List.of(ax(c(2)), ax(c(3))))),
                                n,
                                new Type.DimArg(c(4), "b")));
        assertEquals(3, subSpread.fixedRank());
        assertEquals("r", ((ShapeItem.Axis) subSpread.items().get(2)).label());

        // DimAlgebra edge cases: null, dyn, div0, E-graph identities & cancellations
        assertTrue(DimAlgebra.validate(null).isOk());
        assertTrue(DimAlgebra.validate(dyn).isOk());
        assertFalse(DimAlgebra.validate(new DimExpr.Div(c(1), c(0))).isOk());
        assertFalse(DimAlgebra.validate(new DimExpr.Sub(c(1), c(3))).isOk());
        assertTrue(DimAlgebra.tryConstEval(null).isEmpty());
        assertTrue(DimAlgebra.tryConstEval(dyn).isEmpty());
        assertTrue(DimAlgebra.tryConstEval(new DimExpr.Div(c(1), c(0))).isEmpty());
        assertNull(DimAlgebra.simplify(null));
        assertSame(dyn, DimAlgebra.simplify(dyn));
        assertNotNull(DimAlgebra.simplify(new DimExpr.Div(c(1), c(0))));
        assertFalse(DimAlgebra.areEquivalent(null, c(1), List.of()));
        assertFalse(DimAlgebra.areEquivalent(c(1), null, List.of()));
        assertFalse(DimAlgebra.areEquivalent(dyn, dyn, List.of()));
        assertFalse(DimAlgebra.productsEqual(null, spreadShape, List.of()));
        assertFalse(DimAlgebra.productsEqual(spreadShape, null, List.of()));

        // E-graph identities: +0, *1, *0, (a-b)+b=a, a-a=0, a/1=a, (a*b)/a=b
        List<TensorShape.DimConstraint> egCons =
                List.of(
                        new TensorShape.DimConstraint(
                                new DimExpr.Add(v(n), v(m)), new DimExpr.Add(v(p), v(q))),
                        new TensorShape.DimConstraint(
                                new DimExpr.Mul(v(n), v(m)), new DimExpr.Mul(v(p), v(q))));
        assertTrue(
                DimAlgebra.areEquivalent(
                        new DimExpr.Add(new DimExpr.Sub(new DimExpr.Add(v(n), v(m)), v(q)), v(q)),
                        new DimExpr.Add(v(p), v(q)),
                        egCons));
        assertTrue(
                DimAlgebra.areEquivalent(
                        new DimExpr.Sub(new DimExpr.Add(v(n), v(m)), new DimExpr.Add(v(p), v(q))),
                        c(0),
                        egCons));
        assertTrue(
                DimAlgebra.areEquivalent(
                        new DimExpr.Div(new DimExpr.Mul(v(n), v(m)), v(p)), v(q), egCons));
        assertTrue(
                DimAlgebra.areEquivalent(
                        new DimExpr.Div(new DimExpr.Mul(v(n), v(m)), c(1)),
                        new DimExpr.Mul(v(p), v(q)),
                        egCons));
        assertTrue(
                DimAlgebra.areEquivalent(
                        new DimExpr.Mul(new DimExpr.Add(v(n), v(m)), c(0)), c(0), egCons));
        assertTrue(
                DimAlgebra.areEquivalent(
                        new DimExpr.Mul(c(1), new DimExpr.Add(v(n), v(m))),
                        new DimExpr.Add(v(p), v(q)),
                        egCons));
        assertTrue(
                DimAlgebra.areEquivalent(
                        new DimExpr.Add(c(0), new DimExpr.Add(v(n), v(m))),
                        new DimExpr.Add(v(p), v(q)),
                        egCons));
        assertFalse(DimAlgebra.unify(null, c(1), new java.util.HashMap<>(), List.of()));
        assertFalse(DimAlgebra.unify(c(1), null, new java.util.HashMap<>(), List.of()));
        assertTrue(DimAlgebra.unify(dyn, c(1), new java.util.HashMap<>(), List.of()));
        assertFalse(DimAlgebra.unify(c(1), dyn, new java.util.HashMap<>(), List.of()));

        // HalfFloatTypes direct Java-value combinations
        assertEquals(Type.FLOAT16, HalfFloatTypes.numericMeet(Type.FLOAT16, Type.FLOAT16));
        assertEquals(Type.FLOAT16, HalfFloatTypes.numericMeet(Type.FLOAT16, Type.FLOAT));
        assertEquals(Type.FLOAT16, HalfFloatTypes.numericMeet(Type.FLOAT, Type.FLOAT16));
        assertEquals(Type.BFLOAT16, HalfFloatTypes.numericMeet(Type.BFLOAT16, Type.DOUBLE));
        assertNull(HalfFloatTypes.numericMeet(Type.FLOAT16, Type.BFLOAT16));
        assertNull(HalfFloatTypes.numericMeet(Type.STRING, Type.FLOAT16));
        assertEquals(Type.DOUBLE, HalfFloatTypes.promoteArithmetic(Type.FLOAT16, Type.STRING));
        assertEquals(Type.DOUBLE, HalfFloatTypes.promoteDivision(Type.FLOAT16, Type.STRING));
        assertEquals(Type.DOUBLE, HalfFloatTypes.promoteDivision(Type.STRING, Type.FLOAT16));
        assertNull(HalfFloatTypes.numericWideningJoin(Type.FLOAT16, Type.BFLOAT16));
        assertEquals(Type.FLOAT, HalfFloatTypes.commonRangeNumeric(Type.FLOAT16, Type.INT));
        assertEquals(Type.DOUBLE, HalfFloatTypes.commonRangeNumeric(Type.FLOAT16, Type.DOUBLE));
        assertTrue(HalfFloatTypes.isHalfKind(org.babblelang.analysis.model.PrimitiveKind.FLOAT16));
        assertTrue(HalfFloatTypes.isHalfKind(org.babblelang.analysis.model.PrimitiveKind.BFLOAT16));
        assertFalse(HalfFloatTypes.isHalfKind(org.babblelang.analysis.model.PrimitiveKind.FLOAT));
        assertTrue(HalfFloatTypes.mixesFloat16AndBFloat16(Type.FLOAT16, Type.BFLOAT16));
        assertTrue(HalfFloatTypes.mixesFloat16AndBFloat16(Type.BFLOAT16, Type.FLOAT16));
        assertFalse(HalfFloatTypes.mixesFloat16AndBFloat16(Type.FLOAT16, Type.FLOAT16));

        // Interpreter null-scopes fallback & getLast outside active evaluation
        var lexer =
                new org.babblelang.parser.BabbleLexer(
                        org.antlr.v4.runtime.CharStreams.fromString("1 + 2\n"));
        var parser =
                new org.babblelang.parser.BabbleParser(
                        new org.antlr.v4.runtime.CommonTokenStream(lexer));
        var fileCtx = parser.file();
        var interp =
                new org.babblelang.engine.impl.Interpreter(
                        new org.babblelang.runtime.jvm.Namespace());
        assertNull(interp.getLast());
        assertEquals(3, interp.visitFile(fileCtx));
    }
}
