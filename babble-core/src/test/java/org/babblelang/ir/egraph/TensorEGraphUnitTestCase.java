package org.babblelang.ir.egraph;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.runtime.jvm.BFloat16;
import org.babblelang.runtime.jvm.Float16;
import org.junit.jupiter.api.Test;

/**
 * Direct Java-value unit tests for {@link TensorRuleSupport}, {@link TensorInfo}, {@link
 * TensorCostModel}, and {@link EGraph#saturateStaged} edge cases ({@code BIP085}).
 */
class TensorEGraphUnitTestCase {

    @Test
    void tensorRuleSupportScalarAndShapeEdgeCases() {
        EGraph g = new EGraph();
        int i1 = g.add(ENode.constVal(1, PrimitiveKind.INT));
        int l1 = g.add(ENode.constVal(1L, PrimitiveKind.LONG));
        int f1 = g.add(ENode.constVal(1.0f, PrimitiveKind.FLOAT));
        int d1 = g.add(ENode.constVal(1.0d, PrimitiveKind.DOUBLE));
        int h1 = g.add(ENode.constVal(Float16.fromFloat(1.0f), PrimitiveKind.FLOAT16));
        int bf1 = g.add(ENode.constVal(BFloat16.fromFloat(1.0f), PrimitiveKind.BFLOAT16));
        int str = g.add(ENode.constVal("one", PrimitiveKind.NONE));
        int nullLit = g.add(ENode.constVal(null, PrimitiveKind.NONE));

        for (int id : new int[] {i1, l1, f1, d1, h1, bf1}) {
            assertTrue(TensorRuleSupport.isOneScalar(g, id));
            assertFalse(TensorRuleSupport.isNegOneScalar(g, id));
            assertFalse(TensorRuleSupport.isTwoScalar(g, id));
        }
        assertFalse(TensorRuleSupport.isOneScalar(g, str));
        assertFalse(TensorRuleSupport.isOneScalar(g, nullLit));

        int i0 = g.add(ENode.constVal(0, PrimitiveKind.INT));
        int l0 = g.add(ENode.constVal(0L, PrimitiveKind.LONG));
        assertTrue(TensorRuleSupport.isIntegralZeroScalar(g, i0));
        assertTrue(TensorRuleSupport.isIntegralZeroScalar(g, l0));
        assertFalse(TensorRuleSupport.isIntegralZeroScalar(g, i1));
        assertFalse(TensorRuleSupport.isIntegralZeroScalar(g, nullLit));

        int fNeg0 = g.add(ENode.constVal(-0.0f, PrimitiveKind.FLOAT));
        int fPos0 = g.add(ENode.constVal(0.0f, PrimitiveKind.FLOAT));
        int dNeg0 = g.add(ENode.constVal(-0.0d, PrimitiveKind.DOUBLE));
        int dPos0 = g.add(ENode.constVal(0.0d, PrimitiveKind.DOUBLE));
        int hNeg0 = g.add(ENode.constVal(Float16.NEGATIVE_ZERO, PrimitiveKind.FLOAT16));
        int hPos0 = g.add(ENode.constVal(Float16.ZERO, PrimitiveKind.FLOAT16));
        int bfNeg0 = g.add(ENode.constVal(BFloat16.fromFloat(-0.0f), PrimitiveKind.BFLOAT16));
        int bfPos0 = g.add(ENode.constVal(BFloat16.fromFloat(0.0f), PrimitiveKind.BFLOAT16));

        assertTrue(TensorRuleSupport.isNegZeroFloatScalar(g, fNeg0));
        assertFalse(TensorRuleSupport.isNegZeroFloatScalar(g, fPos0));
        assertTrue(TensorRuleSupport.isNegZeroFloatScalar(g, dNeg0));
        assertFalse(TensorRuleSupport.isNegZeroFloatScalar(g, dPos0));
        assertTrue(TensorRuleSupport.isNegZeroFloatScalar(g, hNeg0));
        assertFalse(TensorRuleSupport.isNegZeroFloatScalar(g, hPos0));
        assertTrue(TensorRuleSupport.isNegZeroFloatScalar(g, bfNeg0));
        assertFalse(TensorRuleSupport.isNegZeroFloatScalar(g, bfPos0));
        assertFalse(TensorRuleSupport.isNegZeroFloatScalar(g, str));
        assertFalse(TensorRuleSupport.isNegZeroFloatScalar(g, nullLit));

        assertTrue(TensorRuleSupport.isIntegralScalar(g, i1, "int"));
        assertFalse(TensorRuleSupport.isIntegralScalar(g, l1, "int"));
        assertTrue(TensorRuleSupport.isIntegralScalar(g, i1, "long"));
        assertTrue(TensorRuleSupport.isIntegralScalar(g, l1, "long"));
        assertFalse(TensorRuleSupport.isIntegralScalar(g, f1, "long"));
        assertFalse(TensorRuleSupport.isIntegralScalar(g, i1, "float"));

        int opqNoDims =
                g.add(
                        ENode.opaqueWithLiteral(
                                "nd", PrimitiveKind.NONE, TensorInfo.leaf("float", null)));
        int opqThrows =
                g.add(
                        ENode.opaqueWithLiteral(
                                "th",
                                PrimitiveKind.NONE,
                                TensorInfo.leaf("float", List.of(2, 3))
                                        .withFacts(false, true, true)));
        int opqNothrow =
                g.add(
                        ENode.opaqueWithLiteral(
                                "nt",
                                PrimitiveKind.NONE,
                                TensorInfo.leaf("float", List.of(2, 3))
                                        .withFacts(true, true, true)));
        assertNotNull(TensorRuleSupport.findTensorInfo(g, opqNoDims));
        assertNull(TensorRuleSupport.findTensorInfo(g, i1));
        assertTrue(TensorRuleSupport.isClassNothrow(g, i1));
        assertTrue(TensorRuleSupport.isClassNothrow(g, opqNothrow));
        assertFalse(TensorRuleSupport.isClassNothrow(g, opqNoDims));
        assertFalse(TensorRuleSupport.isClassNothrow(g, opqThrows));
        assertNull(TensorRuleSupport.static2D(g, opqNoDims));
        assertNull(
                TensorRuleSupport.static2D(
                        g,
                        g.add(
                                ENode.opaqueWithLiteral(
                                        "d",
                                        PrimitiveKind.NONE,
                                        TensorInfo.leaf("float", List.of(-1, 3))))));
        assertNull(
                TensorRuleSupport.static2D(
                        g,
                        g.add(
                                ENode.opaqueWithLiteral(
                                        "d2",
                                        PrimitiveKind.NONE,
                                        TensorInfo.leaf("float", List.of(3, -1))))));
        assertFalse(TensorRuleSupport.has2DShapeUnitAxis(g, opqNoDims, 0));
        assertFalse(TensorRuleSupport.has2DShapeUnitAxis(g, opqThrows, 0));
        assertNull(TensorRuleSupport.infoOf(null));
    }

    @Test
    void tensorRuleSupportPermutationsAndProducts() {
        assertFalse(TensorRuleSupport.isIdentityPerm(null));
        assertTrue(TensorRuleSupport.isIdentityPerm(List.of(0, 1, 2)));
        assertFalse(TensorRuleSupport.isIdentityPerm(List.of(1, 0, 2)));

        assertFalse(TensorRuleSupport.isStaticPositiveShape(null));
        assertFalse(TensorRuleSupport.isStaticPositiveShape(List.of()));
        assertFalse(TensorRuleSupport.isStaticPositiveShape(List.of(2, 0)));
        assertTrue(TensorRuleSupport.isStaticPositiveShape(List.of(2, 3)));

        assertEquals(-1L, TensorRuleSupport.staticProduct(null));
        assertEquals(-1L, TensorRuleSupport.staticProduct(List.of()));
        assertEquals(-1L, TensorRuleSupport.staticProduct(List.of(2, -1)));
        assertEquals(6L, TensorRuleSupport.staticProduct(List.of(2, 3)));

        assertEquals(-1L, TensorRuleSupport.staticElementCount(null, 100L));
        assertEquals(
                -1L,
                TensorRuleSupport.staticElementCount(TensorInfo.leaf("float", List.of()), 100L));
        assertEquals(
                -1L,
                TensorRuleSupport.staticElementCount(
                        TensorInfo.leaf("float", List.of(2, -1)), 100L));
        assertEquals(
                100L,
                TensorRuleSupport.staticElementCount(
                        TensorInfo.leaf("float", List.of(50, 50)), 100L));

        assertEquals(-1, TensorRuleSupport.normalizeAxis(0, 0));
        assertEquals(-1, TensorRuleSupport.normalizeAxis(3, 2));
        assertEquals(-1, TensorRuleSupport.normalizeAxis(-3, 2));
        assertEquals(1, TensorRuleSupport.normalizeAxis(-1, 2));

        assertNull(TensorRuleSupport.composePerm(null, List.of(0)));
        assertNull(TensorRuleSupport.composePerm(List.of(0), null));
        assertNull(TensorRuleSupport.composePerm(List.of(0, 1), List.of(0)));
        assertNull(TensorRuleSupport.composePerm(List.of(0, 1), List.of(2, 0)));
        assertNull(TensorRuleSupport.composePerm(List.of(0, 1), List.of(-5, 0)));
        assertNull(TensorRuleSupport.composePerm(List.of(5, 0), List.of(0, 1)));
        assertNull(TensorRuleSupport.composePerm(List.of(-5, 0), List.of(0, 1)));
        assertEquals(
                List.of(0, 1), TensorRuleSupport.composePerm(List.of(-1, -2), List.of(-1, -2)));

        int[] swap = new int[2];
        assertFalse(TensorRuleSupport.isSingleSwapPerm(List.of(0, 1, 2), swap));
        assertFalse(TensorRuleSupport.isSingleSwapPerm(List.of(1, 2, 0), swap));
        assertFalse(
                TensorRuleSupport.isSingleSwapPerm(List.of(1, 0, 2, 3), new int[] {0, 0}) == false);
        assertTrue(TensorRuleSupport.isSingleSwapPerm(List.of(0, 2, 1), swap));
        assertEquals(1, swap[0]);
        assertEquals(2, swap[1]);

        ENode nonTr = ENode.constVal(1, PrimitiveKind.INT);
        assertFalse(TensorRuleSupport.isLastTwoTranspose(nonTr, 2));
        ENode badAxesTr =
                ENode.tensor(
                        ENode.Op.TENSOR_TRANSPOSE,
                        TensorInfo.view("float", List.of(2, 3), List.of(0)),
                        0);
        assertFalse(TensorRuleSupport.isLastTwoTranspose(badAxesTr, 2));
        ENode noInfoTr = ENode.tensor(ENode.Op.TENSOR_TRANSPOSE, null, 0);
        assertFalse(TensorRuleSupport.isLastTwoTranspose(noInfoTr, 2));
        assertFalse(TensorRuleSupport.hasSingleAxis(noInfoTr, 0));
        assertNull(TensorRuleSupport.infoWithStaticExtra(noInfoTr));
        assertNull(TensorRuleSupport.infoNoBroadcast(noInfoTr));
        assertNull(TensorRuleSupport.infoMatchingDtype(noInfoTr, "float", true));

        TensorInfo base = TensorInfo.leaf("float", List.of(2, 3));
        assertSame(base, base.withContiguous(false));
        assertTrue(base.withContiguous(true).contiguous());
    }

    @Test
    void tensorCostModelAndStagedBackoffEdgeCases() {
        // Batched matmul with dynamic batch dim, huge batch dim, and zero contracted dim
        ENode dynBatch =
                ENode.tensor(
                        ENode.Op.TENSOR_MATMUL,
                        TensorInfo.matmul("float", List.of(-1, 4, 4), null, 4),
                        0,
                        1);
        assertEquals(50, TensorCostModel.nodeSelfCost(dynBatch));

        ENode hugeBatch =
                ENode.tensor(
                        ENode.Op.TENSOR_MATMUL,
                        TensorInfo.matmul("float", List.of(100_000, 100_000, 4, 4), null, 100),
                        0,
                        1);
        assertTrue(TensorCostModel.nodeSelfCost(hugeBatch) >= 450_000);

        ENode rank1Matmul =
                ENode.tensor(
                        ENode.Op.TENSOR_MATMUL,
                        TensorInfo.matmul("float", List.of(4), null, 4),
                        0,
                        1);
        assertEquals(50, TensorCostModel.nodeSelfCost(rank1Matmul));

        ENode dynMn =
                ENode.tensor(
                        ENode.Op.TENSOR_MATMUL,
                        TensorInfo.matmul("float", List.of(4, -1), null, 4),
                        0,
                        1);
        assertEquals(50, TensorCostModel.nodeSelfCost(dynMn));

        // Rich cost model with stridedPenalty on non-contiguous non-OPAQUE child vs OPAQUE vs null
        ENode addNode =
                ENode.tensor(
                        ENode.Op.TENSOR_ADD,
                        TensorInfo.elementwise("float", List.of(4, 4), false),
                        0,
                        1);
        ENode nonContigTensor =
                ENode.tensor(
                        ENode.Op.TENSOR_RESHAPE,
                        TensorInfo.view("float", List.of(4, 4), List.of()).withContiguous(false),
                        0);
        ENode nonContigOpaque =
                ENode.opaqueWithLiteral(
                        "s",
                        PrimitiveKind.NONE,
                        TensorInfo.leaf("float", List.of(4, 4)).withContiguous(false));
        int withNonContig =
                TensorCostModel.richCostModel()
                        .cost(
                                addNode,
                                new ENode[] {nonContigTensor, nonContigOpaque},
                                new int[] {1, 1});
        int withNullKids = TensorCostModel.richCostModel().cost(addNode, null, new int[0]);
        assertTrue(withNonContig > withNullKids);
        assertTrue(TensorCostModel.treeCostModel().cost(addNode, new int[] {1, 1}) > 0);

        // Evaluate DAG cost with shared child (hits visited.add == false)
        EGraph.ExtractedDag leaf = new EGraph.ExtractedDag(0, nonContigOpaque, List.of());
        EGraph.ExtractedDag root = new EGraph.ExtractedDag(1, addNode, List.of(leaf, leaf));
        assertTrue(TensorCostModel.evaluateDagCost(List.of(root, root)) > 0);

        // EGraph.saturateStaged with rule backoff (triggers ban & unban iterations)
        EGraph g = new EGraph();
        int x = g.add(ENode.opaque("x", PrimitiveKind.INT));
        int cur = x;
        for (int i = 0; i < 40; i++) {
            cur = g.add(ENode.unary(ENode.Op.NEG, PrimitiveKind.INT, cur));
        }
        EGraphView.RewriteRule chatty =
                (view, id, node, out) -> {
                    if (node.op() == ENode.Op.NEG) {
                        out.addAndUnion(
                                id,
                                ENode.unary(ENode.Op.BIT_NOT, PrimitiveKind.INT, node.child(0)));
                    }
                };
        g.saturateStaged(List.of(new EGraph.Stage(List.of(), List.of(chatty), 4, 256)), 256);
        assertNotNull(g.extract(cur, TensorCostModel.treeCostModel()));
        assertNotNull(g.extract(cur, TensorCostModel.richCostModel()));
    }
}
