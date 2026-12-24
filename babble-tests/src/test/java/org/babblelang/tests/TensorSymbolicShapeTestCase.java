package org.babblelang.tests;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.DimRoot;
import org.babblelang.analysis.model.Type;
import org.babblelang.ir.egraph.EGraph;
import org.babblelang.ir.egraph.EGraphDagExtractor;
import org.babblelang.ir.egraph.ENode;
import org.babblelang.ir.egraph.TensorInfo;
import org.babblelang.ir.egraph.TensorRules;
import org.babblelang.ir.egraph.TensorSymbolicShape;
import org.junit.jupiter.api.Test;

/**
 * Pure Java-value unit tests for {@link TensorSymbolicShape}, {@link TensorInfo#symDims()},
 * symbolic {@link EGraph} constraints, and symbolic {@link TensorRules} cost model ({@code
 * BIP087}).
 */
public class TensorSymbolicShapeTestCase {

    private static DimExpr sym(String name) {
        return new DimExpr.Path(new DimRoot.This("TestCfg"), List.of(name));
    }

    @Test
    void symbolicShapeTransformationsAndPredicates() {
        DimExpr d = sym("D");
        DimExpr h = sym("H");
        DimExpr k = sym("K");
        DimExpr b = sym("B");
        List<DimConstraint> cons = List.of(new DimConstraint(d, new DimExpr.Mul(h, k)));

        List<DimExpr> db = List.of(d, b);
        List<DimExpr> hkb = List.of(h, k, b);
        assertTrue(TensorSymbolicShape.hasKnownNonDynDims(db));
        assertTrue(TensorSymbolicShape.hasSymbolicAxis(db));
        assertFalse(
                TensorSymbolicShape.hasSymbolicAxis(
                        List.of(new DimExpr.Const(2), new DimExpr.Const(3))));
        assertFalse(TensorSymbolicShape.hasKnownNonDynDims(List.of(d, new DimExpr.Dyn())));
        assertFalse(TensorSymbolicShape.hasKnownNonDynDims(null));
        assertFalse(TensorSymbolicShape.hasKnownNonDynDims(List.of()));

        assertEquals(List.of(-1, -1), TensorSymbolicShape.toStaticDims(db));
        assertEquals(
                List.of(2, -1), TensorSymbolicShape.toStaticDims(List.of(new DimExpr.Const(2), b)));

        TensorShape ts = TensorSymbolicShape.toTensorShape(db);
        assertNotNull(ts);
        assertEquals(db, TensorSymbolicShape.fromShape(ts));
        assertNull(TensorSymbolicShape.fromShape(null));

        assertTrue(TensorSymbolicShape.sameShape(db, List.of(new DimExpr.Mul(h, k), b), cons));
        assertFalse(TensorSymbolicShape.sameShape(db, hkb, cons));
        assertTrue(TensorSymbolicShape.sameElementCount(db, hkb, cons));
        assertFalse(TensorSymbolicShape.sameElementCount(db, List.of(h, b), cons));

        assertTrue(
                TensorSymbolicShape.isBroadcastCompatible(
                        List.of(new DimExpr.Const(1), b), db, cons));
        assertTrue(TensorSymbolicShape.isBroadcastCompatible(List.of(b), db, cons));
        assertFalse(TensorSymbolicShape.isBroadcastCompatible(List.of(h, b), db, cons));
        assertFalse(TensorSymbolicShape.isBroadcastCompatible(hkb, db, cons));

        assertEquals(List.of(b, h, k), TensorSymbolicShape.permute(hkb, List.of(2, 0, 1)));
        assertNull(TensorSymbolicShape.permute(hkb, List.of(0, 1)));

        assertEquals(List.of(new DimExpr.Const(1), b), TensorSymbolicShape.reduce(db, 0, true));
        assertEquals(List.of(b), TensorSymbolicShape.reduce(db, 0, false));
        assertNull(TensorSymbolicShape.reduce(db, 5, false));
        assertNull(TensorSymbolicShape.reduce(null, 0, false));
    }

    @Test
    void symbolicCostModelProxySizing() {
        DimExpr d = sym("D");
        DimExpr b = sym("B");
        long estD = TensorSymbolicShape.estimateDim(d, TensorSymbolicShape.SYM_DIM_ESTIMATE);
        assertEquals(TensorSymbolicShape.SYM_DIM_ESTIMATE, estD);
        assertEquals(
                4L,
                TensorSymbolicShape.estimateDim(
                        new DimExpr.Const(4), TensorSymbolicShape.SYM_DIM_ESTIMATE));
        assertEquals(
                TensorSymbolicShape.SYM_DIM_ESTIMATE,
                TensorSymbolicShape.estimateDim(
                        new DimExpr.Mul(d, new DimExpr.Const(4)),
                        TensorSymbolicShape.SYM_DIM_ESTIMATE));
        assertEquals(
                TensorSymbolicShape.SYM_DIM_ESTIMATE * TensorSymbolicShape.SYM_DIM_ESTIMATE,
                TensorSymbolicShape.estimatedElementCount(
                        TensorInfo.leaf("float", List.of(-1, -1)).withSymDims(List.of(d, b)),
                        1_000_000L));

        // Verify cost model prefers hoisting unary ops before symbolic broadcast
        EGraph g = new EGraph();
        List<DimExpr> s1 = List.of(new DimExpr.Const(1), b);
        List<DimExpr> s2 = List.of(d, b);
        int x =
                g.add(
                        ENode.opaqueWithLiteral(
                                "x",
                                PrimitiveKind.NONE,
                                TensorInfo.leaf("float", List.of(1, -1)).withSymDims(s1)));
        int bc =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_BROADCAST,
                                TensorInfo.view(
                                                "float",
                                                List.of(-1, -1),
                                                List.of(),
                                                true,
                                                false,
                                                null)
                                        .withSymDims(s2),
                                x));
        int neg =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_NEG,
                                TensorInfo.elementwise("float", List.of(-1, -1), false, true)
                                        .withSymDims(s2),
                                bc));
        g.saturate(TensorRules.allRules(), 8, 256);
        EGraph.ExtractedDag dag =
                EGraphDagExtractor.extractDag(g, neg, TensorRules.richCostModel());
        assertEquals(ENode.Op.TENSOR_BROADCAST, dag.node().op());
    }

    @Test
    void symbolicEGraphRespectsWhereConstraintsAndNonEmptyGuard() {
        DimExpr d = sym("D");
        DimExpr h = sym("H");
        DimExpr k = sym("K");
        DimExpr b = sym("B");
        List<DimConstraint> cons = List.of(new DimConstraint(d, new DimExpr.Mul(h, k)));

        EGraph g = new EGraph();
        g.setDimConstraints(cons);
        List<DimExpr> db = List.of(d, b);
        List<DimExpr> hkb = List.of(h, k, b);

        int x =
                g.add(
                        ENode.opaqueWithLiteral(
                                "x",
                                PrimitiveKind.NONE,
                                TensorInfo.leaf("float", List.of(-1, -1)).withSymDims(db)));
        int r1 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_RESHAPE,
                                TensorInfo.view(
                                                "float",
                                                List.of(-1, -1, -1),
                                                List.of(),
                                                true,
                                                true,
                                                null)
                                        .withSymDims(hkb),
                                x));
        int r2 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_RESHAPE,
                                TensorInfo.view(
                                                "float",
                                                List.of(-1, -1),
                                                List.of(),
                                                true,
                                                true,
                                                null)
                                        .withSymDims(db),
                                r1));

        // Empty-capable full(D, B, 3.0f).max(0) must NOT fold when nonEmpty == false
        int fMaybeEmpty =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_FULL,
                                TensorInfo.factory("float", List.of(-1, -1), true, 3.0f)
                                        .withSymDims(db)));
        int maxMaybeEmpty =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_RMAX,
                                TensorInfo.reduction("float", List.of(-1), List.of(0), false, false)
                                        .withSymDims(List.of(b)),
                                fMaybeEmpty));

        // Proved nonEmpty full(D, B, 3.0f).max(0) MUST fold to full(B, 3.0f)
        int fNonEmpty =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_FULL,
                                TensorInfo.factory("float", List.of(-1, -1), true, 3.0f)
                                        .withSymDims(db)
                                        .withFacts(true, true, true)));
        int maxNonEmpty =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_RMAX,
                                TensorInfo.reduction("float", List.of(-1), List.of(0), false, true)
                                        .withSymDims(List.of(b)),
                                fNonEmpty));

        g.saturate(TensorRules.allRules(), 8, 256);

        assertTrue(g.areEquivalent(r2, x), "reshape(H,K,B)->reshape(D,B) cancels under D == H * K");
        EGraph.ExtractedDag emptyDag =
                EGraphDagExtractor.extractDag(g, maxMaybeEmpty, TensorRules.richCostModel());
        assertEquals(
                ENode.Op.TENSOR_RMAX,
                emptyDag.node().op(),
                "Cannot fold max(full) without nonEmpty proof");

        EGraph.ExtractedDag nonEmptyDag =
                EGraphDagExtractor.extractDag(g, maxNonEmpty, TensorRules.richCostModel());
        assertEquals(
                ENode.Op.TENSOR_FULL,
                nonEmptyDag.node().op(),
                "Proved nonEmpty max(full) folds to full");

        // Also test TypeVar canonicalization edge cases
        DimExpr v = new DimExpr.Var(new Type.TypeVar(null, "D", 0));
        assertTrue(TensorSymbolicShape.hasSymbolicAxis(List.of(v)));
        assertEquals(
                v,
                TensorSymbolicShape.canonicalizeDim(
                        new DimExpr.Add(v, new DimExpr.Const(0)), List.of()));
        assertEquals(
                new DimExpr.Const(8),
                TensorSymbolicShape.canonicalizeDim(
                        v, List.of(new DimConstraint(v, new DimExpr.Const(8)))));
    }
}
