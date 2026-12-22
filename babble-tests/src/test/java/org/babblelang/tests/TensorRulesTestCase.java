package org.babblelang.tests;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.egraph.EGraph;
import org.babblelang.ir.egraph.ENode;
import org.babblelang.ir.egraph.TensorRules;
import org.babblelang.ir.egraph.TensorRules.TensorInfo;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link TensorRules}, {@link EGraph#extractDag}, integral-only FP safety guards,
 * and cost model ({@code BIP076-D3}, {@code BIP076-P3}).
 */
public class TensorRulesTestCase {

    @Test
    void viewAlgebraRulesCancelAndCompose() {
        EGraph g = new EGraph();
        int x =
                g.add(
                        ENode.opaqueWithLiteral(
                                "x", PrimitiveKind.NONE, TensorInfo.leaf("float", List.of(2, 3))));
        int t1 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_TRANSPOSE,
                                TensorInfo.view("float", List.of(3, 2), List.of(0, 1)),
                                x));
        int t2 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_TRANSPOSE,
                                TensorInfo.view("float", List.of(2, 3), List.of(1, 0)),
                                t1));

        int p1 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_PERMUTE,
                                TensorInfo.view("float", List.of(3, 2), List.of(1, 0)),
                                x));
        int p2 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_PERMUTE,
                                TensorInfo.view("float", List.of(2, 3), List.of(1, 0)),
                                p1));

        int r1 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_RESHAPE,
                                TensorInfo.view("float", List.of(6), List.of()),
                                x));
        int r2 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_RESHAPE,
                                TensorInfo.view("float", List.of(3, 2), List.of()),
                                r1));

        int u1 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_UNSQUEEZE,
                                TensorInfo.view("float", List.of(2, 1, 3), List.of(1)),
                                x));
        int s1 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_SQUEEZE,
                                TensorInfo.view("float", List.of(2, 3), List.of(1)),
                                u1));

        int col =
                g.add(
                        ENode.opaqueWithLiteral(
                                "col",
                                PrimitiveKind.NONE,
                                TensorInfo.leaf("float", List.of(2, 1))));
        int sCol =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_SQUEEZE,
                                TensorInfo.view("float", List.of(2), List.of(1)),
                                col));
        int uCol =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_UNSQUEEZE,
                                TensorInfo.view("float", List.of(2, 1), List.of(1)),
                                sCol));

        // Non-unit axis squeeze->unsqueeze must NOT cancel (must preserve TensorShapeException)
        int sBad =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_SQUEEZE,
                                TensorInfo.view("float", List.of(2), List.of(1)),
                                x));
        int uBad =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_UNSQUEEZE,
                                TensorInfo.view("float", List.of(2, 1), List.of(1)),
                                sBad));

        g.saturate(TensorRules.allRules(), 8, 256);

        assertTrue(g.areEquivalent(t2, x));
        assertTrue(g.areEquivalent(p2, x));
        assertTrue(g.areEquivalent(s1, x));
        assertTrue(g.areEquivalent(uCol, col));
        assertFalse(g.areEquivalent(uBad, x), "Cannot cancel squeeze->unsqueeze when dim != 1");

        EGraph.ExtractedDag rDag = g.extractDag(r2, TensorRules.costModel());
        assertEquals(ENode.Op.TENSOR_RESHAPE, rDag.node().op());
        assertEquals("x", rDag.children().get(0).node().symbol());
    }

    @Test
    void integralOnlyMatmulReassociationAndScalarCommutation() {
        // Integral (int): (A @ B) @ C -> A @ (B @ C) when FLOPs drop
        EGraph gInt = new EGraph();
        int a =
                gInt.add(
                        ENode.opaqueWithLiteral(
                                "A",
                                PrimitiveKind.NONE,
                                TensorInfo.leaf("int", List.of(100, 100))));
        int b =
                gInt.add(
                        ENode.opaqueWithLiteral(
                                "B", PrimitiveKind.NONE, TensorInfo.leaf("int", List.of(100, 10))));
        int c =
                gInt.add(
                        ENode.opaqueWithLiteral(
                                "C", PrimitiveKind.NONE, TensorInfo.leaf("int", List.of(10, 1))));
        int ab =
                gInt.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MATMUL,
                                TensorInfo.matmul("int", List.of(100, 10), null, 100),
                                a,
                                b));
        int abc =
                gInt.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MATMUL,
                                TensorInfo.matmul("int", List.of(100, 1), null, 10),
                                ab,
                                c));

        // Integral scalar-matmul: (X * k) @ Y -> (X @ Y) * k when output [2, 2] < [2, 100]
        int x =
                gInt.add(
                        ENode.opaqueWithLiteral(
                                "X", PrimitiveKind.NONE, TensorInfo.leaf("int", List.of(2, 100))));
        int y =
                gInt.add(
                        ENode.opaqueWithLiteral(
                                "Y", PrimitiveKind.NONE, TensorInfo.leaf("int", List.of(100, 2))));
        int k = gInt.add(ENode.constVal(3, PrimitiveKind.INT));
        int xk =
                gInt.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MUL,
                                TensorInfo.elementwise("int", List.of(2, 100), false),
                                x,
                                k));
        int xkY =
                gInt.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MATMUL,
                                TensorInfo.matmul("int", List.of(2, 2), null, 100),
                                xk,
                                y));

        gInt.saturate(TensorRules.allRules(), 8, 256);

        EGraph.ExtractedDag bestAbc = gInt.extractDag(abc, TensorRules.costModel());
        assertEquals(ENode.Op.TENSOR_MATMUL, bestAbc.node().op());
        assertEquals("A", bestAbc.children().get(0).node().symbol());
        assertEquals(ENode.Op.TENSOR_MATMUL, bestAbc.children().get(1).node().op());

        EGraph.ExtractedDag bestXkY = gInt.extractDag(xkY, TensorRules.costModel());
        assertEquals(ENode.Op.TENSOR_MUL, bestXkY.node().op());
        assertEquals(ENode.Op.TENSOR_MATMUL, bestXkY.children().get(0).node().op());
        assertEquals(3, bestXkY.children().get(1).node().literal());

        // Floating-point safety guard: NEVER reassociate float or double matmuls/scalars!
        for (String fp : List.of("float", "double", "float16", "bfloat16")) {
            EGraph gFp = new EGraph();
            int fa =
                    gFp.add(
                            ENode.opaqueWithLiteral(
                                    "A",
                                    PrimitiveKind.NONE,
                                    TensorInfo.leaf(fp, List.of(100, 100))));
            int fb =
                    gFp.add(
                            ENode.opaqueWithLiteral(
                                    "B",
                                    PrimitiveKind.NONE,
                                    TensorInfo.leaf(fp, List.of(100, 10))));
            int fc =
                    gFp.add(
                            ENode.opaqueWithLiteral(
                                    "C", PrimitiveKind.NONE, TensorInfo.leaf(fp, List.of(10, 1))));
            int fab =
                    gFp.add(
                            ENode.tensor(
                                    ENode.Op.TENSOR_MATMUL,
                                    TensorInfo.matmul(fp, List.of(100, 10), null, 100),
                                    fa,
                                    fb));
            int fabc =
                    gFp.add(
                            ENode.tensor(
                                    ENode.Op.TENSOR_MATMUL,
                                    TensorInfo.matmul(fp, List.of(100, 1), null, 10),
                                    fab,
                                    fc));

            int sc = gFp.add(ENode.constVal(0.5f, PrimitiveKind.FLOAT));
            int fAsc =
                    gFp.add(
                            ENode.tensor(
                                    ENode.Op.TENSOR_MUL,
                                    TensorInfo.elementwise(fp, List.of(100, 100), false),
                                    fa,
                                    sc));
            int fAscB =
                    gFp.add(
                            ENode.tensor(
                                    ENode.Op.TENSOR_MATMUL,
                                    TensorInfo.matmul(fp, List.of(100, 10), null, 100),
                                    fAsc,
                                    fb));

            gFp.saturate(TensorRules.allRules(), 8, 256);

            EGraph.ExtractedDag fpAssoc = gFp.extractDag(fabc, TensorRules.costModel());
            assertEquals(ENode.Op.TENSOR_MATMUL, fpAssoc.node().op());
            assertEquals(
                    ENode.Op.TENSOR_MATMUL,
                    fpAssoc.children().get(0).node().op(),
                    "FP matmul chain must not reassociate for " + fp);
            assertEquals("C", fpAssoc.children().get(1).node().symbol());

            EGraph.ExtractedDag fpSc = gFp.extractDag(fAscB, TensorRules.costModel());
            assertEquals(
                    ENode.Op.TENSOR_MATMUL,
                    fpSc.node().op(),
                    "FP scalar-matmul must not commute for " + fp);
        }
    }

    @Test
    void rmsNormAndRmsNormDivAndGemmaVariants() {
        EGraph g = new EGraph();
        int x =
                g.add(
                        ENode.opaqueWithLiteral(
                                "x",
                                PrimitiveKind.NONE,
                                TensorInfo.leaf("float", List.of(-1, -1))));
        int w =
                g.add(
                        ENode.opaqueWithLiteral(
                                "w", PrimitiveKind.NONE, TensorInfo.leaf("float", List.of(-1))));
        int eps = g.add(ENode.constVal(1.0e-5f, PrimitiveKind.FLOAT));
        int one = g.add(ENode.constVal(1.0f, PrimitiveKind.FLOAT));

        int sq =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MUL,
                                TensorInfo.elementwise("float", List.of(-1, -1), false),
                                x,
                                x));
        int mean =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MEAN,
                                TensorInfo.reduction("float", List.of(1, -1), List.of(0), true),
                                sq));
        int addEps =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_ADD,
                                TensorInfo.elementwise("float", List.of(1, -1), false),
                                eps,
                                mean));
        int inv =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_RSQRT,
                                TensorInfo.elementwise("float", List.of(1, -1), false),
                                addEps));
        int norm =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MUL,
                                TensorInfo.elementwise("float", List.of(-1, -1), false),
                                inv,
                                x));

        int wPlus1 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_ADD,
                                TensorInfo.elementwise("float", List.of(-1), false),
                                one,
                                w));
        int wUn =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_UNSQUEEZE,
                                TensorInfo.view("float", List.of(-1, 1), List.of(1)),
                                wPlus1));
        int gemmaRms =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MUL,
                                TensorInfo.elementwise("float", List.of(-1, -1), false),
                                wUn,
                                norm));

        int denom =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_SQRT,
                                TensorInfo.elementwise("float", List.of(1, -1), false),
                                addEps));
        int normDiv =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_DIV,
                                TensorInfo.elementwise("float", List.of(-1, -1), false),
                                x,
                                denom));
        int wBareUn =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_UNSQUEEZE,
                                TensorInfo.view("float", List.of(-1, 1), List.of(1)),
                                w));
        int rmsDiv =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MUL,
                                TensorInfo.elementwise("float", List.of(-1, -1), false),
                                normDiv,
                                wBareUn));

        // Negative guard: bare 1-D weight on 2-D axis-0 RMSNorm must NOT fuse (different broadcast
        // axis!)
        int badBareW =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MUL,
                                TensorInfo.elementwise("float", List.of(-1, -1), false),
                                norm,
                                w));

        g.saturate(TensorRules.allRules(), 8, 256);

        EGraph.ExtractedDag gemmaDag = g.extractDag(gemmaRms, TensorRules.costModel());
        assertEquals(ENode.Op.TENSOR_RMS_NORM, gemmaDag.node().op());
        assertTrue(TensorRules.infoOf(gemmaDag.node()).addsOne());
        assertEquals("w", gemmaDag.children().get(1).node().symbol());

        EGraph.ExtractedDag divDag = g.extractDag(rmsDiv, TensorRules.costModel());
        assertEquals(ENode.Op.TENSOR_RMS_NORM_DIV, divDag.node().op());
        assertFalse(TensorRules.infoOf(divDag.node()).addsOne());
        assertEquals("w", divDag.children().get(1).node().symbol());

        EGraph.ExtractedDag badDag = g.extractDag(badBareW, TensorRules.costModel());
        assertEquals(ENode.Op.TENSOR_MUL, badDag.node().op());

        // Negative guard: DYN_RANK (dims == null) with w.unsqueeze(1) on axis 0 must NOT fuse!
        EGraph gDyn = new EGraph();
        int dx =
                gDyn.add(
                        ENode.opaqueWithLiteral(
                                "dx", PrimitiveKind.NONE, TensorInfo.leaf("float", null)));
        int dw =
                gDyn.add(
                        ENode.opaqueWithLiteral(
                                "dw", PrimitiveKind.NONE, TensorInfo.leaf("float", List.of(4))));
        int dEps = gDyn.add(ENode.constVal(1.0e-5f, PrimitiveKind.FLOAT));
        int dSq =
                gDyn.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MUL,
                                TensorInfo.elementwise("float", null, false),
                                dx,
                                dx));
        int dMean =
                gDyn.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MEAN,
                                TensorInfo.reduction("float", null, List.of(0), true),
                                dSq));
        int dAddEps =
                gDyn.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_ADD,
                                TensorInfo.elementwise("float", null, false),
                                dMean,
                                dEps));
        int dInv =
                gDyn.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_RSQRT,
                                TensorInfo.elementwise("float", null, false),
                                dAddEps));
        int dNorm =
                gDyn.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MUL,
                                TensorInfo.elementwise("float", null, false),
                                dx,
                                dInv));
        int dWUn =
                gDyn.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_UNSQUEEZE,
                                TensorInfo.view("float", List.of(4, 1), List.of(1)),
                                dw));
        int dOut =
                gDyn.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MUL,
                                TensorInfo.elementwise("float", null, false),
                                dNorm,
                                dWUn));
        gDyn.saturate(TensorRules.allRules(), 8, 256);
        EGraph.ExtractedDag dynDag = gDyn.extractDag(dOut, TensorRules.costModel());
        assertEquals(ENode.Op.TENSOR_MUL, dynDag.node().op());

        // Negative guard: 2-D static dim0 mismatch ([2, -1] + [4].unsqueeze(1)) must NOT fuse!
        EGraph gMis = new EGraph();
        int mx =
                gMis.add(
                        ENode.opaqueWithLiteral(
                                "mx",
                                PrimitiveKind.NONE,
                                TensorInfo.leaf("float", List.of(2, -1))));
        int mw =
                gMis.add(
                        ENode.opaqueWithLiteral(
                                "mw", PrimitiveKind.NONE, TensorInfo.leaf("float", List.of(4))));
        int mEps = gMis.add(ENode.constVal(1.0e-5f, PrimitiveKind.FLOAT));
        int mSq =
                gMis.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MUL,
                                TensorInfo.elementwise("float", List.of(2, -1), false),
                                mx,
                                mx));
        int mMean =
                gMis.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MEAN,
                                TensorInfo.reduction("float", List.of(1, -1), List.of(0), true),
                                mSq));
        int mAddEps =
                gMis.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_ADD,
                                TensorInfo.elementwise("float", List.of(1, -1), false),
                                mMean,
                                mEps));
        int mInv =
                gMis.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_RSQRT,
                                TensorInfo.elementwise("float", List.of(1, -1), false),
                                mAddEps));
        int mNorm =
                gMis.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MUL,
                                TensorInfo.elementwise("float", List.of(2, -1), false),
                                mx,
                                mInv));
        int mWUn =
                gMis.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_UNSQUEEZE,
                                TensorInfo.view("float", List.of(4, 1), List.of(1)),
                                mw));
        int mOut =
                gMis.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MUL,
                                TensorInfo.elementwise("float", List.of(2, -1), false),
                                mNorm,
                                mWUn));
        gMis.saturate(TensorRules.allRules(), 8, 256);
        EGraph.ExtractedDag misDag = gMis.extractDag(mOut, TensorRules.costModel());
        assertEquals(ENode.Op.TENSOR_MUL, misDag.node().op());
    }

    @Test
    void layerNormSoftmaxAndDagSharing() {
        EGraph g = new EGraph();
        int x =
                g.add(
                        ENode.opaqueWithLiteral(
                                "x", PrimitiveKind.NONE, TensorInfo.leaf("float", List.of(4, 8))));
        int w =
                g.add(
                        ENode.opaqueWithLiteral(
                                "w", PrimitiveKind.NONE, TensorInfo.leaf("float", List.of(8))));
        int b =
                g.add(
                        ENode.opaqueWithLiteral(
                                "b", PrimitiveKind.NONE, TensorInfo.leaf("float", List.of(8))));
        int eps = g.add(ENode.constVal(1.0e-5f, PrimitiveKind.FLOAT));

        // LayerNorm on axis 1
        int mean =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MEAN,
                                TensorInfo.reduction("float", List.of(4, 1), List.of(1), true),
                                x));
        int diff =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_SUB,
                                TensorInfo.elementwise("float", List.of(4, 8), false),
                                x,
                                mean));
        int sq =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MUL,
                                TensorInfo.elementwise("float", List.of(4, 8), false),
                                diff,
                                diff));
        int var =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MEAN,
                                TensorInfo.reduction("float", List.of(4, 1), List.of(1), true),
                                sq));
        int denom =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_ADD,
                                TensorInfo.elementwise("float", List.of(4, 8), false),
                                var,
                                eps));
        int inv =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_RSQRT,
                                TensorInfo.elementwise("float", List.of(4, 1), false),
                                denom));
        int ln =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MUL,
                                TensorInfo.elementwise("float", List.of(4, 8), false),
                                diff,
                                inv));
        int scaled =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MUL,
                                TensorInfo.elementwise("float", List.of(4, 8), false),
                                ln,
                                w));
        int lnFull =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_ADD,
                                TensorInfo.elementwise("float", List.of(4, 8), false),
                                scaled,
                                b));

        // Softmax on axis 1
        int mx =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_RMAX,
                                TensorInfo.reduction("float", List.of(4, 1), List.of(1), true),
                                x));
        int shifted =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_SUB,
                                TensorInfo.elementwise("float", List.of(4, 8), false),
                                x,
                                mx));
        int exps =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_EXP,
                                TensorInfo.elementwise("float", List.of(4, 8), false),
                                shifted));
        int sum =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_SUM,
                                TensorInfo.reduction("float", List.of(4, 1), List.of(1), true),
                                exps));
        int sm =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_DIV,
                                TensorInfo.elementwise("float", List.of(4, 8), false),
                                exps,
                                sum));

        // Shared DAG expression: (x + x) * (x + x)
        int shared =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_ADD,
                                TensorInfo.elementwise("float", List.of(4, 8), false),
                                x,
                                x));
        int dagRoot =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MUL,
                                TensorInfo.elementwise("float", List.of(4, 8), false),
                                shared,
                                shared));

        g.saturate(TensorRules.allRules(), 8, 256);

        EGraph.ExtractedDag lnDag = g.extractDag(lnFull, TensorRules.costModel());
        assertEquals(ENode.Op.TENSOR_LAYER_NORM, lnDag.node().op());
        assertEquals("w", lnDag.children().get(1).node().symbol());
        assertEquals("b", lnDag.children().get(2).node().symbol());

        EGraph.ExtractedDag smDag = g.extractDag(sm, TensorRules.costModel());
        assertEquals(ENode.Op.TENSOR_SOFTMAX, smDag.node().op());
        assertEquals(List.of(1), TensorRules.infoOf(smDag.node()).axes());

        EGraph.ExtractedDag dag = g.extractDag(dagRoot, TensorRules.costModel());
        assertSame(
                dag.children().get(0),
                dag.children().get(1),
                "extractDag must preserve DAG object/classId sharing");
        assertEquals(dag.children().get(0).classId(), dag.children().get(1).classId());
    }
}
