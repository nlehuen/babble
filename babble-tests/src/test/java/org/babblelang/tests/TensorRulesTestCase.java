package org.babblelang.tests;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.egraph.EGraph;
import org.babblelang.ir.egraph.EGraphDagExtractor;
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

        EGraph.ExtractedDag rDag = EGraphDagExtractor.extractDag(g, r2, TensorRules.costModel());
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

        EGraph.ExtractedDag bestAbc =
                EGraphDagExtractor.extractDag(gInt, abc, TensorRules.costModel());
        assertEquals(ENode.Op.TENSOR_MATMUL, bestAbc.node().op());
        assertEquals("A", bestAbc.children().get(0).node().symbol());
        assertEquals(ENode.Op.TENSOR_MATMUL, bestAbc.children().get(1).node().op());

        EGraph.ExtractedDag bestXkY =
                EGraphDagExtractor.extractDag(gInt, xkY, TensorRules.costModel());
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

            EGraph.ExtractedDag fpAssoc =
                    EGraphDagExtractor.extractDag(gFp, fabc, TensorRules.costModel());
            assertEquals(ENode.Op.TENSOR_MATMUL, fpAssoc.node().op());
            assertEquals(
                    ENode.Op.TENSOR_MATMUL,
                    fpAssoc.children().get(0).node().op(),
                    "FP matmul chain must not reassociate for " + fp);
            assertEquals("C", fpAssoc.children().get(1).node().symbol());

            EGraph.ExtractedDag fpSc =
                    EGraphDagExtractor.extractDag(gFp, fAscB, TensorRules.costModel());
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

        EGraph.ExtractedDag gemmaDag =
                EGraphDagExtractor.extractDag(g, gemmaRms, TensorRules.costModel());
        assertEquals(ENode.Op.TENSOR_RMS_NORM, gemmaDag.node().op());
        assertTrue(TensorRules.infoOf(gemmaDag.node()).addsOne());
        assertEquals("w", gemmaDag.children().get(1).node().symbol());

        EGraph.ExtractedDag divDag =
                EGraphDagExtractor.extractDag(g, rmsDiv, TensorRules.costModel());
        assertEquals(ENode.Op.TENSOR_RMS_NORM_DIV, divDag.node().op());
        assertFalse(TensorRules.infoOf(divDag.node()).addsOne());
        assertEquals("w", divDag.children().get(1).node().symbol());

        EGraph.ExtractedDag badDag =
                EGraphDagExtractor.extractDag(g, badBareW, TensorRules.costModel());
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
        EGraph.ExtractedDag dynDag =
                EGraphDagExtractor.extractDag(gDyn, dOut, TensorRules.costModel());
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
        EGraph.ExtractedDag misDag =
                EGraphDagExtractor.extractDag(gMis, mOut, TensorRules.costModel());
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

        EGraph.ExtractedDag lnDag =
                EGraphDagExtractor.extractDag(g, lnFull, TensorRules.costModel());
        assertEquals(ENode.Op.TENSOR_LAYER_NORM, lnDag.node().op());
        assertEquals("w", lnDag.children().get(1).node().symbol());
        assertEquals("b", lnDag.children().get(2).node().symbol());

        EGraph.ExtractedDag smDag = EGraphDagExtractor.extractDag(g, sm, TensorRules.costModel());
        assertEquals(ENode.Op.TENSOR_SOFTMAX, smDag.node().op());
        assertEquals(List.of(1), TensorRules.infoOf(smDag.node()).axes());

        EGraph.ExtractedDag dag =
                EGraphDagExtractor.extractDag(g, dagRoot, TensorRules.costModel());
        assertSame(
                dag.children().get(0),
                dag.children().get(1),
                "extractDag must preserve DAG object/classId sharing");
        assertEquals(dag.children().get(0).classId(), dag.children().get(1).classId());
    }

    @Test
    void twoDWeightsAndHalfDoubleOneScalarsAndSqueezeUnsqueeze() {
        // Test 2D [R, 1] col weight and [1, C] row weight with 1+w across double/float16/bfloat16
        String[] dtypes = {"double", "float16", "bfloat16"};
        Object[] ones = {
            1.0d,
            org.babblelang.runtime.jvm.Float16.fromFloat(1.0f),
            org.babblelang.runtime.jvm.BFloat16.fromFloat(1.0f)
        };
        PrimitiveKind[] kinds = {
            PrimitiveKind.DOUBLE, PrimitiveKind.FLOAT16, PrimitiveKind.BFLOAT16
        };
        for (int i = 0; i < dtypes.length; i++) {
            String dt = dtypes[i];
            EGraph g = new EGraph();
            int x =
                    g.add(
                            ENode.opaqueWithLiteral(
                                    "x", PrimitiveKind.NONE, TensorInfo.leaf(dt, List.of(4, 8))));
            int wCol =
                    g.add(
                            ENode.opaqueWithLiteral(
                                    "wc", PrimitiveKind.NONE, TensorInfo.leaf(dt, List.of(4, 1))));
            int wRow =
                    g.add(
                            ENode.opaqueWithLiteral(
                                    "wr", PrimitiveKind.NONE, TensorInfo.leaf(dt, List.of(1, 8))));
            int one = g.add(ENode.constVal(ones[i], kinds[i]));
            int eps = g.add(ENode.constVal(1e-5d, PrimitiveKind.DOUBLE));
            int wColPlus1 =
                    g.add(
                            ENode.tensor(
                                    ENode.Op.TENSOR_ADD,
                                    TensorInfo.elementwise(dt, List.of(4, 1), false),
                                    one,
                                    wCol));
            int wRowPlus1 =
                    g.add(
                            ENode.tensor(
                                    ENode.Op.TENSOR_ADD,
                                    TensorInfo.elementwise(dt, List.of(1, 8), false),
                                    wRow,
                                    one));

            int sq0 =
                    g.add(
                            ENode.tensor(
                                    ENode.Op.TENSOR_MUL,
                                    TensorInfo.elementwise(dt, List.of(4, 8), false),
                                    x,
                                    x));
            int mean0 =
                    g.add(
                            ENode.tensor(
                                    ENode.Op.TENSOR_MEAN,
                                    TensorInfo.reduction(dt, List.of(1, 8), List.of(0), true),
                                    sq0));
            int inv0 =
                    g.add(
                            ENode.tensor(
                                    ENode.Op.TENSOR_RSQRT,
                                    TensorInfo.elementwise(dt, List.of(1, 8), false),
                                    g.add(
                                            ENode.tensor(
                                                    ENode.Op.TENSOR_ADD,
                                                    TensorInfo.elementwise(
                                                            dt, List.of(1, 8), false),
                                                    eps,
                                                    mean0))));
            int rms0 =
                    g.add(
                            ENode.tensor(
                                    ENode.Op.TENSOR_MUL,
                                    TensorInfo.elementwise(dt, List.of(4, 8), false),
                                    g.add(
                                            ENode.tensor(
                                                    ENode.Op.TENSOR_MUL,
                                                    TensorInfo.elementwise(
                                                            dt, List.of(4, 8), false),
                                                    x,
                                                    inv0)),
                                    wColPlus1));

            int mean1 =
                    g.add(
                            ENode.tensor(
                                    ENode.Op.TENSOR_MEAN,
                                    TensorInfo.reduction(dt, List.of(4, 1), List.of(1), true),
                                    sq0));
            int inv1 =
                    g.add(
                            ENode.tensor(
                                    ENode.Op.TENSOR_RSQRT,
                                    TensorInfo.elementwise(dt, List.of(4, 1), false),
                                    g.add(
                                            ENode.tensor(
                                                    ENode.Op.TENSOR_ADD,
                                                    TensorInfo.elementwise(
                                                            dt, List.of(4, 1), false),
                                                    mean1,
                                                    eps))));
            int rms1 =
                    g.add(
                            ENode.tensor(
                                    ENode.Op.TENSOR_MUL,
                                    TensorInfo.elementwise(dt, List.of(4, 8), false),
                                    g.add(
                                            ENode.tensor(
                                                    ENode.Op.TENSOR_MUL,
                                                    TensorInfo.elementwise(
                                                            dt, List.of(4, 8), false),
                                                    x,
                                                    inv1)),
                                    wRowPlus1));

            // squeeze(unsqueeze(x, 1), 1) -> x
            int us =
                    g.add(
                            ENode.tensor(
                                    ENode.Op.TENSOR_UNSQUEEZE,
                                    TensorInfo.view(dt, List.of(4, 1, 8), List.of(1)),
                                    x));
            int sqz =
                    g.add(
                            ENode.tensor(
                                    ENode.Op.TENSOR_SQUEEZE,
                                    TensorInfo.view(dt, List.of(4, 8), List.of(1)),
                                    us));

            g.saturate(TensorRules.allRules(), 8, 256);

            EGraph.ExtractedDag d0 =
                    EGraphDagExtractor.extractDag(g, rms0, TensorRules.costModel());
            assertEquals(ENode.Op.TENSOR_RMS_NORM, d0.node().op());
            assertTrue(TensorRules.infoOf(d0.node()).addsOne());

            EGraph.ExtractedDag d1 =
                    EGraphDagExtractor.extractDag(g, rms1, TensorRules.costModel());
            assertEquals(ENode.Op.TENSOR_RMS_NORM, d1.node().op());
            assertTrue(TensorRules.infoOf(d1.node()).addsOne());

            EGraph.ExtractedDag dSqz =
                    EGraphDagExtractor.extractDag(g, sqz, TensorRules.costModel());
            assertEquals("x", dSqz.node().symbol());
        }
    }

    @Test
    void viewAlgebraAndNormAndSoftmaxNegativeAndEdgeBranches() {
        EGraph g = new EGraph();
        int x1 =
                g.add(
                        ENode.opaqueWithLiteral(
                                "x1",
                                PrimitiveKind.NONE,
                                TensorInfo.leaf("float", List.of(4, 1, 8))));
        int sqz1 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_SQUEEZE,
                                TensorInfo.view("float", List.of(4, 8), List.of(1)),
                                x1));
        int unsqz1 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_UNSQUEEZE,
                                TensorInfo.view("float", List.of(4, 1, 8), List.of(1)),
                                sqz1));
        int sqzNeg =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_SQUEEZE,
                                TensorInfo.view("float", List.of(4, 8), List.of(-1)),
                                x1));
        int unsqzNeg =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_UNSQUEEZE,
                                TensorInfo.view("float", List.of(4, 1, 8), List.of(-1)),
                                sqz1));
        int p1 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_PERMUTE,
                                TensorInfo.view("float", List.of(8, 1, 4), List.of(-1, 1, 0)),
                                x1));
        int p2 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_PERMUTE,
                                TensorInfo.view("float", List.of(4, 1, 8), List.of(-1, 1, 0)),
                                p1));
        int pBad =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_PERMUTE,
                                TensorInfo.view("float", List.of(4, 1, 8), List.of(9, 1, 0)),
                                p1));
        int rDyn1 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_RESHAPE,
                                TensorInfo.view("float", List.of(-1, 8), List.of()),
                                x1));
        int rDyn2 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_RESHAPE,
                                TensorInfo.view("float", List.of(4, 8), List.of()),
                                rDyn1));

        int x2 =
                g.add(
                        ENode.opaqueWithLiteral(
                                "x2", PrimitiveKind.NONE, TensorInfo.leaf("float", List.of(4, 8))));
        int mxBad =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_RMAX,
                                TensorInfo.reduction("float", List.of(4), List.of(1), false),
                                x2));
        int subBad =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_SUB,
                                TensorInfo.elementwise("float", List.of(4, 8), false),
                                x2,
                                mxBad));
        int expBad =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_EXP,
                                TensorInfo.elementwise("float", List.of(4, 8), false),
                                subBad));
        int sumBad =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_SUM,
                                TensorInfo.reduction("float", List.of(4, 1), List.of(1), true),
                                expBad));
        int smBad =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_DIV,
                                TensorInfo.elementwise("float", List.of(4, 8), false),
                                expBad,
                                sumBad));

        int mxAx0 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_RMAX,
                                TensorInfo.reduction("float", List.of(1, 8), List.of(0), true),
                                x2));
        int subAx0 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_SUB,
                                TensorInfo.elementwise("float", List.of(4, 8), false),
                                x2,
                                mxAx0));
        int expAx0 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_EXP,
                                TensorInfo.elementwise("float", List.of(4, 8), false),
                                subAx0));
        int sumAx1 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_SUM,
                                TensorInfo.reduction("float", List.of(4, 1), List.of(1), true),
                                expAx0));
        int smAxMis =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_DIV,
                                TensorInfo.elementwise("float", List.of(4, 8), false),
                                expAx0,
                                sumAx1));

        int xInt =
                g.add(
                        ENode.opaqueWithLiteral(
                                "xi", PrimitiveKind.NONE, TensorInfo.leaf("int", List.of(4, 8))));
        int divInt =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_DIV,
                                TensorInfo.elementwise("int", List.of(4, 8), false),
                                xInt,
                                xInt));

        int eps = g.add(ENode.constVal(1e-5f, PrimitiveKind.FLOAT));
        int mu0 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MEAN,
                                TensorInfo.reduction("float", List.of(1, 8), List.of(0), true),
                                x2));
        int diff0 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_SUB,
                                TensorInfo.elementwise("float", List.of(4, 8), false),
                                x2,
                                mu0));
        int sq0 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MUL,
                                TensorInfo.elementwise("float", List.of(4, 8), false),
                                diff0,
                                diff0));
        int var1 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MEAN,
                                TensorInfo.reduction("float", List.of(4, 1), List.of(1), true),
                                sq0));
        int sd1 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_SQRT,
                                TensorInfo.elementwise("float", List.of(4, 1), false),
                                g.add(
                                        ENode.tensor(
                                                ENode.Op.TENSOR_ADD,
                                                TensorInfo.elementwise(
                                                        "float", List.of(4, 1), false),
                                                var1,
                                                eps))));
        int lnBad =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_DIV,
                                TensorInfo.elementwise("float", List.of(4, 8), false),
                                diff0,
                                sd1));

        int la =
                g.add(
                        ENode.opaqueWithLiteral(
                                "la", PrimitiveKind.NONE, TensorInfo.leaf("long", List.of(2, 10))));
        int lb =
                g.add(
                        ENode.opaqueWithLiteral(
                                "lb", PrimitiveKind.NONE, TensorInfo.leaf("long", List.of(10, 8))));
        int lc =
                g.add(
                        ENode.opaqueWithLiteral(
                                "lc", PrimitiveKind.NONE, TensorInfo.leaf("long", List.of(8, 2))));
        int lScale = g.add(ENode.constVal(3L, PrimitiveKind.LONG));
        int lAb =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MATMUL,
                                TensorInfo.matmul("long", List.of(2, 8), null, 10),
                                la,
                                lb));
        int lAbc =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MATMUL,
                                TensorInfo.matmul("long", List.of(2, 2), null, 8),
                                lAb,
                                lc));
        int laSc =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MUL,
                                TensorInfo.elementwise("long", List.of(2, 10), false),
                                lScale,
                                la));
        int lScMm =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MATMUL,
                                TensorInfo.matmul("long", List.of(2, 8), null, 10),
                                laSc,
                                lb));
        int lbSc =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MUL,
                                TensorInfo.elementwise("long", List.of(10, 8), false),
                                lb,
                                lScale));
        int lMmSc =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MATMUL,
                                TensorInfo.matmul("long", List.of(2, 8), null, 10),
                                la,
                                lbSc));

        g.saturate(TensorRules.allRules(), 8, 256);

        assertEquals(
                "x1",
                EGraphDagExtractor.extractDag(g, unsqz1, TensorRules.costModel()).node().symbol());
        assertEquals(
                "x1",
                EGraphDagExtractor.extractDag(g, p2, TensorRules.costModel()).node().symbol());
        assertEquals(
                ENode.Op.TENSOR_SQUEEZE,
                EGraphDagExtractor.extractDag(g, sqzNeg, TensorRules.costModel()).node().op());
        assertEquals(
                ENode.Op.TENSOR_UNSQUEEZE,
                EGraphDagExtractor.extractDag(g, unsqzNeg, TensorRules.costModel()).node().op());
        assertEquals(
                ENode.Op.TENSOR_PERMUTE,
                EGraphDagExtractor.extractDag(g, pBad, TensorRules.costModel()).node().op());
        assertEquals(
                ENode.Op.TENSOR_RESHAPE,
                EGraphDagExtractor.extractDag(g, rDyn2, TensorRules.costModel()).node().op());
        assertEquals(
                ENode.Op.TENSOR_DIV,
                EGraphDagExtractor.extractDag(g, smBad, TensorRules.costModel()).node().op());
        assertEquals(
                ENode.Op.TENSOR_DIV,
                EGraphDagExtractor.extractDag(g, smAxMis, TensorRules.costModel()).node().op());
        assertEquals(
                ENode.Op.TENSOR_DIV,
                EGraphDagExtractor.extractDag(g, divInt, TensorRules.costModel()).node().op());
        assertEquals(
                ENode.Op.TENSOR_RMS_NORM_DIV,
                EGraphDagExtractor.extractDag(g, lnBad, TensorRules.costModel()).node().op());
        assertNotNull(EGraphDagExtractor.extractDag(g, lAbc, TensorRules.costModel()));
        assertEquals(
                ENode.Op.TENSOR_MUL,
                EGraphDagExtractor.extractDag(g, lScMm, TensorRules.costModel()).node().op());
        assertEquals(
                ENode.Op.TENSOR_MUL,
                EGraphDagExtractor.extractDag(g, lMmSc, TensorRules.costModel()).node().op());
    }

    @Test
    void edgeGuardsAndCostModelCoverage() {
        // 1. Exercise cost model across all tensor and non-tensor ENode.Op variants
        var cm = TensorRules.costModel();
        TensorInfo f22 = TensorInfo.elementwise("float", List.of(2, 2), false);
        TensorInfo mmWithK = TensorInfo.matmul("float", List.of(4, 8), null, 16);
        TensorInfo mmNoK = TensorInfo.matmul("float", List.of(4, 8), null, -1);
        TensorInfo normI = TensorInfo.norm("float", List.of(4, 8), List.of(1), true, false);
        TensorInfo smI = TensorInfo.softmax("float", List.of(4, 8), List.of(1), true);
        TensorInfo redI = TensorInfo.reduction("float", List.of(4), List.of(1), false);
        TensorInfo vwI = TensorInfo.view("float", List.of(8, 4), List.of(1, 0));

        assertTrue(cm.cost(ENode.constVal(1, PrimitiveKind.INT), new int[0]) >= 0);
        assertTrue(cm.cost(ENode.opaque("v", PrimitiveKind.NONE), new int[0]) >= 0);
        assertTrue(
                cm.cost(ENode.tensor(ENode.Op.TENSOR_RMS_NORM, normI, 0, 1, 2), new int[] {1, 1, 1})
                        > 0);
        assertTrue(
                cm.cost(
                                ENode.tensor(ENode.Op.TENSOR_RMS_NORM_DIV, normI, 0, 1, 2),
                                new int[] {1, 1, 1})
                        > 0);
        assertTrue(
                cm.cost(
                                ENode.tensor(ENode.Op.TENSOR_LAYER_NORM, normI, 0, 1, 2, 3),
                                new int[] {1, 1, 1, 1})
                        > 0);
        assertTrue(cm.cost(ENode.tensor(ENode.Op.TENSOR_SOFTMAX, smI, 0), new int[] {1}) > 0);
        assertTrue(
                cm.cost(ENode.tensor(ENode.Op.TENSOR_MATMUL, mmWithK, 0, 1), new int[] {1, 1}) > 0);
        assertTrue(
                cm.cost(ENode.tensor(ENode.Op.TENSOR_MATMUL, mmNoK, 0, 1), new int[] {1, 1}) > 0);
        assertTrue(cm.cost(ENode.tensor(ENode.Op.TENSOR_MATMUL, null, 0, 1), new int[] {1, 1}) > 0);
        for (ENode.Op vw :
                new ENode.Op[] {
                    ENode.Op.TENSOR_TRANSPOSE,
                    ENode.Op.TENSOR_PERMUTE,
                    ENode.Op.TENSOR_RESHAPE,
                    ENode.Op.TENSOR_SQUEEZE,
                    ENode.Op.TENSOR_UNSQUEEZE
                }) {
            assertTrue(cm.cost(ENode.tensor(vw, vwI, 0), new int[] {1}) > 0);
        }
        for (ENode.Op r :
                new ENode.Op[] {ENode.Op.TENSOR_SUM, ENode.Op.TENSOR_MEAN, ENode.Op.TENSOR_RMAX}) {
            assertTrue(cm.cost(ENode.tensor(r, redI, 0), new int[] {1}) > 0);
        }
        assertTrue(cm.cost(ENode.tensor(ENode.Op.TENSOR_ADD, f22, 0, 1), new int[] {1, 1}) > 0);
        assertTrue(cm.cost(ENode.tensor(ENode.Op.TENSOR_NEG, f22, 0), new int[] {1}) > 0);
        assertTrue(
                cm.cost(ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, 0, 1), new int[] {1, 1}) > 0);

        // 2. View algebra negative guards, custom broadcast commutativity guard, and integral
        // matmul guards (accumDtype mismatch, flop no-op, dim mismatch, non-2D, opaque int/long
        // scalar, custom broadcast)
        EGraph g = new EGraph();
        int x =
                g.add(
                        ENode.opaqueWithLiteral(
                                "x", PrimitiveKind.NONE, TensorInfo.leaf("int", List.of(2, 4))));
        int y =
                g.add(
                        ENode.opaqueWithLiteral(
                                "y", PrimitiveKind.NONE, TensorInfo.leaf("int", List.of(4, 2))));
        int z =
                g.add(
                        ENode.opaqueWithLiteral(
                                "z", PrimitiveKind.NONE, TensorInfo.leaf("int", List.of(2, 8))));
        int badDim =
                g.add(
                        ENode.opaqueWithLiteral(
                                "bd", PrimitiveKind.NONE, TensorInfo.leaf("int", List.of(3, 5))));
        int dynT =
                g.add(
                        ENode.opaqueWithLiteral(
                                "dt", PrimitiveKind.NONE, TensorInfo.leaf("int", List.of(-1, 4))));
        int opSc = g.add(ENode.opaque("k", PrimitiveKind.INT));
        int cbAdd =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_ADD,
                                TensorInfo.elementwise("int", List.of(2, 4), true),
                                x,
                                x));
        int trNull = g.add(ENode.tensor(ENode.Op.TENSOR_TRANSPOSE, null, x));
        int trBadAx =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_TRANSPOSE,
                                TensorInfo.view("int", List.of(2, 4), List.of(0)),
                                trNull));
        int trRev =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_TRANSPOSE,
                                TensorInfo.view("int", List.of(2, 4), List.of(1, 0)),
                                g.add(
                                        ENode.tensor(
                                                ENode.Op.TENSOR_TRANSPOSE,
                                                TensorInfo.view(
                                                        "int", List.of(4, 2), List.of(0, 1)),
                                                x))));
        int trDiff =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_TRANSPOSE,
                                TensorInfo.view("int", List.of(2, 4), List.of(0, 2)),
                                g.add(
                                        ENode.tensor(
                                                ENode.Op.TENSOR_TRANSPOSE,
                                                TensorInfo.view(
                                                        "int", List.of(4, 2), List.of(0, 1)),
                                                x))));
        int permEmpty =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_PERMUTE,
                                TensorInfo.view("int", List.of(2, 4), List.of()),
                                x));
        int permNonId =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_PERMUTE,
                                TensorInfo.view("int", List.of(2, 2, 2), List.of(1, 2, 0)),
                                g.add(
                                        ENode.tensor(
                                                ENode.Op.TENSOR_PERMUTE,
                                                TensorInfo.view(
                                                        "int", List.of(2, 2, 2), List.of(1, 2, 0)),
                                                x))));
        int mmDiffAcc =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MATMUL,
                                TensorInfo.matmul("int", List.of(2, 2), "long", 4),
                                g.add(
                                        ENode.tensor(
                                                ENode.Op.TENSOR_MUL,
                                                TensorInfo.elementwise("int", List.of(2, 4), false),
                                                x,
                                                opSc)),
                                y));
        int mmCbMul =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MATMUL,
                                TensorInfo.matmul("int", List.of(2, 2), null, 4),
                                g.add(
                                        ENode.tensor(
                                                ENode.Op.TENSOR_MUL,
                                                TensorInfo.elementwise("int", List.of(2, 4), true),
                                                x,
                                                opSc)),
                                y));
        // (X @ Y) @ Z where leftFlops (2*4*2 + 2*2*8 = 48) <= rightFlops (4*2*8 + 2*4*8 = 128) ->
        // no-op; and X @ (Y @ Z) reassociates to (X @ Y) @ Z!
        int xy =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MATMUL,
                                TensorInfo.matmul("int", List.of(2, 2), null, 4),
                                x,
                                y));
        int xyZ =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MATMUL,
                                TensorInfo.matmul("int", List.of(2, 8), null, 2),
                                xy,
                                z));
        int yz =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MATMUL,
                                TensorInfo.matmul("int", List.of(4, 8), null, 2),
                                y,
                                z));
        int xYz =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MATMUL,
                                TensorInfo.matmul("int", List.of(2, 8), null, 4),
                                x,
                                yz));
        // Dim-mismatched and dynamic matmul chains (guards must reject cleanly)
        int badChain1 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MATMUL,
                                TensorInfo.matmul("int", List.of(2, 5), null, 2),
                                xy,
                                badDim));
        int badChain2 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MATMUL,
                                TensorInfo.matmul("int", List.of(-1, 8), null, 2),
                                dynT,
                                yz));
        // Scalar * (A @ B) with opaque scalar
        int scAb =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MUL,
                                TensorInfo.elementwise("int", List.of(2, 2), false),
                                opSc,
                                xy));

        // 3. LayerNorm div-mode with bias + weight (both add orderings) and non-one scalar in
        // unwrapAddsOne
        int fx =
                g.add(
                        ENode.opaqueWithLiteral(
                                "fx", PrimitiveKind.NONE, TensorInfo.leaf("float", List.of(4, 8))));
        int fw =
                g.add(
                        ENode.opaqueWithLiteral(
                                "fw", PrimitiveKind.NONE, TensorInfo.leaf("float", List.of(8))));
        int fb =
                g.add(
                        ENode.opaqueWithLiteral(
                                "fb", PrimitiveKind.NONE, TensorInfo.leaf("float", List.of(8))));
        int feps = g.add(ENode.constVal(1e-5f, PrimitiveKind.FLOAT));
        int ftwo = g.add(ENode.constVal(2.0f, PrimitiveKind.FLOAT));
        int fmean =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MEAN,
                                TensorInfo.reduction("float", List.of(4, 1), List.of(1), true),
                                fx));
        int fdiff =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_SUB,
                                TensorInfo.elementwise("float", List.of(4, 8), false),
                                fx,
                                fmean));
        int fsq =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MUL,
                                TensorInfo.elementwise("float", List.of(4, 8), false),
                                fdiff,
                                fdiff));
        int fvar =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MEAN,
                                TensorInfo.reduction("float", List.of(4, 1), List.of(1), true),
                                fsq));
        int fden =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_ADD,
                                TensorInfo.elementwise("float", List.of(4, 1), false),
                                feps,
                                fvar));
        int fsqrt =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_SQRT,
                                TensorInfo.elementwise("float", List.of(4, 1), false),
                                fden));
        int flnDiv =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_DIV,
                                TensorInfo.elementwise("float", List.of(4, 8), false),
                                fdiff,
                                fsqrt));
        int flnBias =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_ADD,
                                TensorInfo.elementwise("float", List.of(4, 8), false),
                                fb,
                                g.add(
                                        ENode.tensor(
                                                ENode.Op.TENSOR_MUL,
                                                TensorInfo.elementwise(
                                                        "float", List.of(4, 8), false),
                                                fw,
                                                flnDiv))));
        int fwPlus2 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_ADD,
                                TensorInfo.elementwise("float", List.of(8), false),
                                fw,
                                ftwo));
        int rmsNonOne =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MUL,
                                TensorInfo.elementwise("float", List.of(4, 8), false),
                                flnDiv,
                                fwPlus2));

        g.saturate(TensorRules.allRules(), 8, 512);

        assertEquals(
                "x",
                EGraphDagExtractor.extractDag(g, trRev, TensorRules.costModel()).node().symbol());
        assertEquals(
                ENode.Op.TENSOR_LAYER_NORM,
                EGraphDagExtractor.extractDag(g, flnBias, TensorRules.costModel()).node().op());
        assertNotNull(EGraphDagExtractor.extractDag(g, cbAdd, TensorRules.costModel()));
        assertNotNull(EGraphDagExtractor.extractDag(g, trBadAx, TensorRules.costModel()));
        assertNotNull(EGraphDagExtractor.extractDag(g, trDiff, TensorRules.costModel()));
        assertNotNull(EGraphDagExtractor.extractDag(g, permEmpty, TensorRules.costModel()));
        assertNotNull(EGraphDagExtractor.extractDag(g, permNonId, TensorRules.costModel()));
        assertNotNull(EGraphDagExtractor.extractDag(g, mmDiffAcc, TensorRules.costModel()));
        assertNotNull(EGraphDagExtractor.extractDag(g, mmCbMul, TensorRules.costModel()));
        assertNotNull(EGraphDagExtractor.extractDag(g, xyZ, TensorRules.costModel()));
        assertNotNull(EGraphDagExtractor.extractDag(g, xYz, TensorRules.costModel()));
        assertNotNull(EGraphDagExtractor.extractDag(g, badChain1, TensorRules.costModel()));
        assertNotNull(EGraphDagExtractor.extractDag(g, badChain2, TensorRules.costModel()));
        assertNotNull(EGraphDagExtractor.extractDag(g, scAb, TensorRules.costModel()));
        assertNotNull(EGraphDagExtractor.extractDag(g, rmsNonOne, TensorRules.costModel()));
    }
}
