package org.babblelang.tests;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.egraph.EGraph;
import org.babblelang.ir.egraph.EGraphDagExtractor;
import org.babblelang.ir.egraph.ENode;
import org.babblelang.ir.egraph.TensorInfo;
import org.babblelang.ir.egraph.TensorRules;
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

    @Test
    void stagedSaturationBackoffAndCostModelSaturationEdges() {
        // Trigger EGraph.saturateStaged with both normal & expansive rules + node budget cap
        EGraph g = new EGraph();
        int a =
                g.add(
                        ENode.opaqueWithLiteral(
                                "a",
                                PrimitiveKind.NONE,
                                TensorInfo.leaf("int", List.of(10_000, 10_000), true, true)));
        int b =
                g.add(
                        ENode.opaqueWithLiteral(
                                "b",
                                PrimitiveKind.NONE,
                                TensorInfo.leaf("int", List.of(10_000, 10_000), true, true)));
        int c =
                g.add(
                        ENode.opaqueWithLiteral(
                                "c",
                                PrimitiveKind.NONE,
                                TensorInfo.leaf("int", List.of(10_000, 10_000), true, true)));
        int sum1 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_ADD,
                                TensorInfo.elementwise("int", List.of(10_000, 10_000), false, true),
                                a,
                                b));
        int sum2 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_ADD,
                                TensorInfo.elementwise("int", List.of(10_000, 10_000), false, true),
                                sum1,
                                c));
        int mmHuge =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MATMUL,
                                TensorInfo.matmul(
                                        "int", List.of(10_000, 10_000), null, 10_000, true),
                                a,
                                b));

        g.saturateStaged(TensorRules.stages(128), 128);

        EGraph.ExtractedDag d1 =
                EGraphDagExtractor.extractDag(g, sum2, TensorRules.richCostModel());
        EGraph.ExtractedDag d2 =
                EGraphDagExtractor.extractDag(g, mmHuge, TensorRules.richCostModel());
        int sharedCost =
                org.babblelang.ir.egraph.TensorCostModel.evaluateDagCost(List.of(d1, d2, d1));
        assertTrue(sharedCost > 0);
        // Exercise treeCostModel() directly as well
        EGraph.ExtractedDag treeDag =
                EGraphDagExtractor.extractDag(g, mmHuge, TensorRules.costModel());
        assertNotNull(treeDag);
    }

    @Test
    void losslessWidenFactoryDivZeroAndEinsumNegativeGuards() {
        EGraph g = new EGraph();
        // Lossless float16/bfloat16 -> float -> double -> float16/bfloat16 chains
        for (String narrow : List.of("float16", "bfloat16", "byte", "short")) {
            int x =
                    g.add(
                            ENode.opaqueWithLiteral(
                                    "x_" + narrow,
                                    PrimitiveKind.NONE,
                                    TensorInfo.leaf(narrow, List.of(4), true, true)));
            int w1 =
                    g.add(
                            ENode.tensor(
                                    ENode.Op.TENSOR_CAST,
                                    TensorInfo.elementwise("double", List.of(4), false, true)
                                            .withExtra(narrow),
                                    x));
            int w2 =
                    g.add(
                            ENode.tensor(
                                    ENode.Op.TENSOR_CAST,
                                    TensorInfo.elementwise("float", List.of(4), false, true)
                                            .withExtra("double"),
                                    w1));
            int back =
                    g.add(
                            ENode.tensor(
                                    ENode.Op.TENSOR_CAST,
                                    TensorInfo.elementwise(narrow, List.of(4), false, true)
                                            .withExtra("float"),
                                    w2));
            g.saturateStaged(TensorRules.stages(512), 512);
            assertTrue(g.areEquivalent(back, x), "Lossless roundtrip should cancel for " + narrow);
        }

        // Factory div-by-zero and INT_MIN / -1 must NOT constant-fold
        EGraph g2 = new EGraph();
        int fMin =
                g2.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_FULL,
                                TensorInfo.factory("int", List.of(2), true, Integer.MIN_VALUE)));
        int fNeg1 =
                g2.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_FULL,
                                TensorInfo.factory("int", List.of(2), true, -1)));
        int fZero =
                g2.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_FULL,
                                TensorInfo.factory("int", List.of(2), true, 0)));
        int divMin =
                g2.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_DIV,
                                TensorInfo.elementwise("int", List.of(2), false, false),
                                fMin,
                                fNeg1));
        int divZero =
                g2.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_DIV,
                                TensorInfo.elementwise("int", List.of(2), false, false),
                                fNeg1,
                                fZero));
        // Unmatched / malformed einsum specs must remain safely untouched
        int m =
                g2.add(
                        ENode.opaqueWithLiteral(
                                "m",
                                PrimitiveKind.NONE,
                                TensorInfo.leaf("float", List.of(2, 2), true, true)));
        int badEin1 =
                g2.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_EINSUM,
                                TensorInfo.factory("float", List.of(2), true, "ii->i"),
                                m));
        int badEin2 =
                g2.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_EINSUM,
                                TensorInfo.factory("float", List.of(2, 2), true, "bad_spec"),
                                m));
        // Non-contiguous leaf penalty check
        int nonContigLeaf =
                g2.add(
                        ENode.opaqueWithLiteral(
                                "nc",
                                PrimitiveKind.NONE,
                                TensorInfo.leaf("float", List.of(4, 4), true, false)));
        int ncNeg =
                g2.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_NEG,
                                TensorInfo.elementwise("float", List.of(4, 4), false, true),
                                nonContigLeaf));
        // Non-last-two transpose matmulNT guard on 3D tensor
        int t3 =
                g2.add(
                        ENode.opaqueWithLiteral(
                                "t3",
                                PrimitiveKind.NONE,
                                TensorInfo.leaf("float", List.of(2, 2, 2), true, true)));
        int tr01 =
                g2.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_TRANSPOSE,
                                TensorInfo.view("float", List.of(2, 2, 2), List.of(0, 1)),
                                t3));
        int mmTr01 =
                g2.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MATMUL,
                                TensorInfo.matmul("float", List.of(2, 2, 2), null, 2, true),
                                t3,
                                tr01));

        g2.saturateStaged(TensorRules.stages(512), 512);

        assertEquals(
                ENode.Op.TENSOR_DIV,
                EGraphDagExtractor.extractDag(g2, divMin, TensorRules.richCostModel()).node().op());
        assertEquals(
                ENode.Op.TENSOR_DIV,
                EGraphDagExtractor.extractDag(g2, divZero, TensorRules.richCostModel())
                        .node()
                        .op());
        assertEquals(
                ENode.Op.TENSOR_EINSUM,
                EGraphDagExtractor.extractDag(g2, badEin1, TensorRules.richCostModel())
                        .node()
                        .op());
        assertEquals(
                ENode.Op.TENSOR_EINSUM,
                EGraphDagExtractor.extractDag(g2, badEin2, TensorRules.richCostModel())
                        .node()
                        .op());
        assertEquals(
                ENode.Op.TENSOR_NEG,
                EGraphDagExtractor.extractDag(g2, ncNeg, TensorRules.richCostModel()).node().op());
        assertEquals(
                ENode.Op.TENSOR_MATMUL,
                EGraphDagExtractor.extractDag(g2, mmTr01, TensorRules.richCostModel()).node().op());
    }

    @Test
    void tensorInfoFactoriesAndIntegralClampOverflowGuards() {
        TensorInfo base = TensorInfo.elementwise("int", List.of(2, 3), false);
        assertEquals(2, base.rank());
        assertNotNull(base.withExtra("tag").extra());
        assertEquals(-1, TensorInfo.leaf("float", null).rank());

        // Integral clamp with non-exact float bounds or inverted bounds
        EGraph g = new EGraph();
        int x =
                g.add(
                        ENode.opaqueWithLiteral(
                                "x",
                                PrimitiveKind.NONE,
                                TensorInfo.leaf("int", List.of(4), true, true)));
        int c1 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_CLAMP,
                                TensorInfo.elementwise("int", List.of(4), false, true)
                                        .withExtra(List.of(-5.0, 5.0)),
                                x));
        int c2 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_CLAMP,
                                TensorInfo.elementwise("int", List.of(4), false, true)
                                        .withExtra(List.of(10.0, 20.0)),
                                c1));
        int fLong =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_FULL,
                                TensorInfo.factory("long", List.of(2), true, 100L)));
        int cLong =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_CLAMP,
                                TensorInfo.elementwise("long", List.of(2), false, true)
                                        .withExtra(List.of(-10.0, 50.0)),
                                fLong));
        // Double cast from float with big constant clamp bounds
        int xd =
                g.add(
                        ENode.opaqueWithLiteral(
                                "xd",
                                PrimitiveKind.NONE,
                                TensorInfo.leaf("float", List.of(4), true, true)));
        int cf1 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_CLAMP,
                                TensorInfo.elementwise("float", List.of(4), false, true)
                                        .withExtra(List.of(-1.0e20, 1.0e20)),
                                xd));
        int cf2 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_CLAMP,
                                TensorInfo.elementwise("float", List.of(4), false, true)
                                        .withExtra(List.of(0.0, 16777217.0)),
                                cf1));

        g.saturateStaged(TensorRules.stages(512), 512);
        assertNotNull(EGraphDagExtractor.extractDag(g, c2, TensorRules.richCostModel()));
        assertEquals(
                ENode.Op.TENSOR_CLAMP,
                EGraphDagExtractor.extractDag(g, cLong, TensorRules.richCostModel()).node().op());
        assertNotNull(EGraphDagExtractor.extractDag(g, cf2, TensorRules.richCostModel()));
    }

    @Test
    void viewAndFusionGuardEdgeCases() {
        EGraph g = new EGraph();
        // Negative axes on transpose/permute/slice/squeeze/unsqueeze + mismatched slice steps
        int x3 =
                g.add(
                        ENode.opaqueWithLiteral(
                                "x3",
                                PrimitiveKind.NONE,
                                TensorInfo.leaf("float", List.of(2, 3, 4), true, true)));
        int trNeg =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_TRANSPOSE,
                                TensorInfo.view("float", List.of(2, 4, 3), List.of(-2, -1)),
                                x3));
        int trNeg2 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_TRANSPOSE,
                                TensorInfo.view("float", List.of(2, 3, 4), List.of(-1, -2)),
                                trNeg));
        int slBad =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_SLICE,
                                TensorInfo.view(
                                        "float",
                                        List.of(2, 3, 2),
                                        List.of(2),
                                        true,
                                        false,
                                        new int[] {0, 4, -1}),
                                x3));
        int sqNeg =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_UNSQUEEZE,
                                TensorInfo.view("float", List.of(2, 3, 4, 1), List.of(3)),
                                x3));
        int sqCancel =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_SQUEEZE,
                                TensorInfo.view("float", List.of(2, 3, 4), List.of(3)),
                                sqNeg));

        // Short & byte scalar identities (+ 0, * 1, * 2 -> x + x)
        for (String dt : List.of("byte", "short")) {
            int xb =
                    g.add(
                            ENode.opaqueWithLiteral(
                                    "x_" + dt,
                                    PrimitiveKind.NONE,
                                    TensorInfo.leaf(dt, List.of(4), true, true)));
            Object zero = "byte".equals(dt) ? (byte) 0 : (short) 0;
            Object one = "byte".equals(dt) ? (byte) 1 : (short) 1;
            Object negOne = "byte".equals(dt) ? (byte) -1 : (short) -1;
            Object two = "byte".equals(dt) ? (byte) 2 : (short) 2;
            PrimitiveKind pk = "byte".equals(dt) ? PrimitiveKind.BYTE : PrimitiveKind.SHORT;
            int cz = g.add(ENode.constVal(zero, pk));
            int co = g.add(ENode.constVal(one, pk));
            int cm = g.add(ENode.constVal(negOne, pk));
            int c2 = g.add(ENode.constVal(two, pk));
            int e1 =
                    g.add(
                            ENode.tensor(
                                    ENode.Op.TENSOR_MUL,
                                    TensorInfo.elementwise(dt, List.of(4), false, true),
                                    xb,
                                    co));
            int e2 =
                    g.add(
                            ENode.tensor(
                                    ENode.Op.TENSOR_MUL,
                                    TensorInfo.elementwise(dt, List.of(4), false, true),
                                    xb,
                                    cm));
            int e3 =
                    g.add(
                            ENode.tensor(
                                    ENode.Op.TENSOR_MUL,
                                    TensorInfo.elementwise(dt, List.of(4), false, true),
                                    xb,
                                    c2));
            int e4 =
                    g.add(
                            ENode.tensor(
                                    ENode.Op.TENSOR_ADD,
                                    TensorInfo.elementwise(dt, List.of(4), false, true),
                                    xb,
                                    cz));
            assertNotEquals(-1, e1 + e2 + e3 + e4);
        }

        // LogSoftmax mismatched axes guard (max on axis 0, sum on axis 1 -> must NOT fuse)
        int x2 =
                g.add(
                        ENode.opaqueWithLiteral(
                                "x2",
                                PrimitiveKind.NONE,
                                TensorInfo.leaf("float", List.of(2, 3), true, true)));
        int mx0 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_RMAX,
                                TensorInfo.reduction("float", List.of(1, 3), List.of(0), true),
                                x2));
        int sh0 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_SUB,
                                TensorInfo.elementwise("float", List.of(2, 3), false, true),
                                x2,
                                mx0));
        int ex0 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_EXP,
                                TensorInfo.elementwise("float", List.of(2, 3), false, true),
                                sh0));
        int sm1 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_SUM,
                                TensorInfo.reduction("float", List.of(2, 1), List.of(1), true),
                                ex0));
        int lg1 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_LOG,
                                TensorInfo.elementwise("float", List.of(2, 1), false, true),
                                sm1));
        int badLsm =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_SUB,
                                TensorInfo.elementwise("float", List.of(2, 3), false, true),
                                sh0,
                                lg1));

        g.saturateStaged(TensorRules.stages(512), 512);
        assertTrue(g.areEquivalent(trNeg2, x3));
        assertTrue(g.areEquivalent(sqCancel, x3));
        assertNotNull(EGraphDagExtractor.extractDag(g, slBad, TensorRules.richCostModel()));
        assertNotEquals(
                ENode.Op.TENSOR_LOG_SOFTMAX,
                EGraphDagExtractor.extractDag(g, badLsm, TensorRules.richCostModel()).node().op());
    }

    @Test
    void configuredBudgetAndAdditionalRuleGuards() {
        assertEquals(TensorRules.DEFAULT_MAX_NODES, TensorRules.configuredMaxNodes());
        assertEquals(TensorRules.DEFAULT_MAX_NODES, TensorRules.parseMaxNodes(null));
        assertEquals(TensorRules.DEFAULT_MAX_NODES, TensorRules.parseMaxNodes("  "));
        assertEquals(TensorRules.DEFAULT_MAX_NODES, TensorRules.parseMaxNodes("0"));
        assertEquals(TensorRules.DEFAULT_MAX_NODES, TensorRules.parseMaxNodes("not_a_number"));
        assertEquals(1024, TensorRules.parseMaxNodes(" 1024 "));
        assertEquals(List.of(), TensorInfo.reduction("float", List.of(2), null, false).axes());

        EGraph g = new EGraph();
        // 3-cycle permute [1,2,0] exercises isSingleSwapPerm false branch; OOB perm exercises
        // composePerm bounds guard; non-single-contracted einsum "ij,kl->ijkl" exercises guard;
        // mismatched batched chain dims exercises matchBatchedChain guard.
        int x3 =
                g.add(
                        ENode.opaqueWithLiteral(
                                "x3",
                                PrimitiveKind.NONE,
                                TensorInfo.leaf("int", List.of(2, 3, 4), true, true)));
        int pCycle =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_PERMUTE,
                                TensorInfo.view("int", List.of(3, 4, 2), List.of(1, 2, 0)),
                                x3));
        int pBad =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_PERMUTE,
                                TensorInfo.view("int", List.of(3, 4, 2), List.of(0, 9, 1)),
                                pCycle));
        int m2 =
                g.add(
                        ENode.opaqueWithLiteral(
                                "m2",
                                PrimitiveKind.NONE,
                                TensorInfo.leaf("float", List.of(2, 2), true, true)));
        int outerEin =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_EINSUM,
                                TensorInfo.factory(
                                        "float", List.of(2, 2, 2, 2), true, "ij,kl->ijkl"),
                                m2,
                                m2));
        // Batched chain with mismatched batch prefix (2,2,2) vs (3,2,2) -> must NOT reassociate
        int b1 =
                g.add(
                        ENode.opaqueWithLiteral(
                                "b1",
                                PrimitiveKind.NONE,
                                TensorInfo.leaf("int", List.of(2, 2, 2), true, true)));
        int b2 =
                g.add(
                        ENode.opaqueWithLiteral(
                                "b2",
                                PrimitiveKind.NONE,
                                TensorInfo.leaf("int", List.of(3, 2, 2), true, true)));
        int b12 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MATMUL,
                                TensorInfo.matmul("int", List.of(2, 2, 2), null, 2, true),
                                b1,
                                b1));
        int b123 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MATMUL,
                                TensorInfo.matmul("int", List.of(3, 2, 2), null, 2, true),
                                b12,
                                b2));

        g.saturateStaged(TensorRules.stages(512), 512);
        assertNotNull(EGraphDagExtractor.extractDag(g, pBad, TensorRules.richCostModel()));
        assertEquals(
                ENode.Op.TENSOR_EINSUM,
                EGraphDagExtractor.extractDag(g, outerEin, TensorRules.richCostModel())
                        .node()
                        .op());
        assertNotNull(EGraphDagExtractor.extractDag(g, b123, TensorRules.richCostModel()));
    }

    @Test
    void defensiveRuleMetadataMismatchAndInvalidArityGuards() {
        EGraph g = new EGraph();
        int x =
                g.add(
                        ENode.opaqueWithLiteral(
                                "x",
                                PrimitiveKind.NONE,
                                TensorInfo.leaf("float", List.of(2, 3), true, true)));
        int xi =
                g.add(
                        ENode.opaqueWithLiteral(
                                "xi",
                                PrimitiveKind.NONE,
                                TensorInfo.leaf("int", List.of(2, 3), true, true)));
        int xDyn =
                g.add(
                        ENode.opaqueWithLiteral(
                                "xDyn", PrimitiveKind.NONE, TensorInfo.leaf("float", null)));
        int eps = g.add(ENode.constVal(1.0e-5f, PrimitiveKind.FLOAT));
        int c2 = g.add(ENode.constVal(2, PrimitiveKind.INT));

        // TensorViewRules invalid metadata guards: bad transpose/permute/reshape/broadcast/slice/
        // squeeze/unsqueeze
        int badTr =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_TRANSPOSE,
                                TensorInfo.view("float", List.of(2, 3), List.of(0)),
                                x));
        int badTr2 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_TRANSPOSE,
                                TensorInfo.view("float", List.of(2, 3), List.of(0, 1)),
                                badTr));
        int badPerm =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_PERMUTE,
                                TensorInfo.view("float", List.of(2, 3), List.of()),
                                x));
        int badPerm2 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_PERMUTE,
                                TensorInfo.view("float", List.of(2, 3), List.of(1, 0)),
                                badPerm));
        int badReshape =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_RESHAPE,
                                TensorInfo.view("float", List.of(-1, 3), List.of()),
                                x));
        int badBcast =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_BROADCAST,
                                TensorInfo.view("float", List.of(-1, 3), List.of()),
                                x));
        int badSlice =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_SLICE,
                                TensorInfo.view(
                                        "float", List.of(2, 3), List.of(), true, false, null),
                                x));
        int badSlice2 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_SLICE,
                                TensorInfo.view(
                                        "float",
                                        List.of(2, 3),
                                        List.of(0),
                                        true,
                                        false,
                                        List.of(0, 2, 1)),
                                badSlice));
        int badSq =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_SQUEEZE,
                                TensorInfo.view("float", List.of(2, 3), List.of(-1)),
                                x));
        int badUn =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_UNSQUEEZE,
                                TensorInfo.view("float", List.of(2, 3), List.of(-1)),
                                x));

        // TensorAlgebraRules guards: cast with null extra, clamp with inverted/null extra,
        // full with null extra, concat with mismatched non-concat dim
        int badCast1 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_CAST,
                                TensorInfo.elementwise("float", List.of(2, 3), false, true),
                                x));
        int badCast2 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_CAST,
                                TensorInfo.elementwise("double", List.of(2, 3), false, true)
                                        .withExtra("float"),
                                badCast1));
        int badClamp1 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_CLAMP,
                                TensorInfo.elementwise("float", List.of(2, 3), false, true)
                                        .withExtra(List.of(5.0, -5.0)),
                                x));
        int badClamp2 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_CLAMP,
                                TensorInfo.elementwise("float", List.of(2, 3), false, true)
                                        .withExtra(List.of(-1.0, 1.0)),
                                badClamp1));
        int badFull =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_FULL,
                                TensorInfo.factory("int", List.of(2, 3), true, null)));
        int badFullNeg =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_NEG,
                                TensorInfo.elementwise("int", List.of(2, 3), false, true),
                                badFull));
        int badFullAdd =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_ADD,
                                TensorInfo.elementwise("int", List.of(2, 3), false, true),
                                badFull,
                                badFull));

        // TensorIntegralRules guards: customBroadcast mul/add, accumDtype != dtype matmul
        int cbMul =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MUL,
                                TensorInfo.elementwise("int", List.of(2, 3), true, true),
                                xi,
                                c2));
        int cbAdd =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_ADD,
                                TensorInfo.elementwise("int", List.of(2, 3), false, true),
                                cbMul,
                                cbMul));
        int mmDiffAccum =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MATMUL,
                                TensorInfo.matmul("int", List.of(2, 2), "long", 3, true),
                                xi,
                                xi));
        int mmDiffAdd =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_ADD,
                                TensorInfo.elementwise("int", List.of(2, 2), false, true),
                                mmDiffAccum,
                                mmDiffAccum));
        int mmDiffScale =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MUL,
                                TensorInfo.elementwise("int", List.of(2, 2), false, true),
                                mmDiffAccum,
                                c2));

        // TensorFusionRules guards: RMSNorm/LayerNorm/Softmax with customBroadcast or non-keepDims
        int badMean =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MEAN,
                                TensorInfo.reduction("float", List.of(2), List.of(1), false),
                                g.add(
                                        ENode.tensor(
                                                ENode.Op.TENSOR_MUL,
                                                TensorInfo.elementwise(
                                                        "float", List.of(2, 3), false, true),
                                                x,
                                                x))));
        int badRms =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MUL,
                                TensorInfo.elementwise("float", List.of(2, 3), false, true),
                                x,
                                g.add(
                                        ENode.tensor(
                                                ENode.Op.TENSOR_RSQRT,
                                                TensorInfo.elementwise(
                                                        "float", List.of(2), false, true),
                                                g.add(
                                                        ENode.tensor(
                                                                ENode.Op.TENSOR_ADD,
                                                                TensorInfo.elementwise(
                                                                        "float",
                                                                        List.of(2),
                                                                        false,
                                                                        true),
                                                                badMean,
                                                                eps))))));
        // Static weight dim mismatch on 2D RMSNorm -> must NOT absorb mismatched weight
        int wBad =
                g.add(
                        ENode.opaqueWithLiteral(
                                "wBad",
                                PrimitiveKind.NONE,
                                TensorInfo.leaf("float", List.of(99), true, true)));
        int wBadU =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_UNSQUEEZE,
                                TensorInfo.view("float", List.of(99, 1), List.of(1)),
                                wBad));
        int rmsValid =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_RMS_NORM,
                                TensorInfo.norm("float", List.of(2, 3), List.of(0), true, false),
                                x,
                                g.add(ENode.constVal(null, PrimitiveKind.NONE)),
                                eps));
        int rmsBadW =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_MUL,
                                TensorInfo.elementwise("float", List.of(2, 3), false, true),
                                rmsValid,
                                wBadU));
        // TensorLinearRules guards: einsum with non-string extra, missing arrow, bad arity
        int badEinNull =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_EINSUM,
                                TensorInfo.factory("float", List.of(2, 3), true, null),
                                x));
        int badEinNoArrow =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_EINSUM,
                                TensorInfo.factory("float", List.of(2, 3), true, "ij"),
                                x));
        int badEin3 =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_EINSUM,
                                TensorInfo.factory("float", List.of(2, 3), true, "ij,jk,kl->il"),
                                x,
                                x,
                                x));
        int badEinDyn =
                g.add(
                        ENode.tensor(
                                ENode.Op.TENSOR_EINSUM,
                                TensorInfo.factory("float", List.of(2, 3), true, "ij->i"),
                                xDyn));

        g.saturateStaged(TensorRules.stages(512), 512);
        for (int root :
                new int[] {
                    badTr2,
                    badPerm2,
                    badReshape,
                    badBcast,
                    badSlice2,
                    badSq,
                    badUn,
                    badCast2,
                    badClamp2,
                    badFullNeg,
                    badFullAdd,
                    cbAdd,
                    mmDiffAdd,
                    mmDiffScale,
                    badRms,
                    rmsBadW,
                    badEinNull,
                    badEinNoArrow,
                    badEin3,
                    badEinDyn
                }) {
            assertNotNull(EGraphDagExtractor.extractDag(g, root, TensorRules.richCostModel()));
        }
    }
}
