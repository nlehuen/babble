package org.babblelang.opt.hir;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorCallPlan.OpKind;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.ir.egraph.EGraph;
import org.babblelang.ir.egraph.EGraphDagExtractor;
import org.babblelang.ir.egraph.ENode;
import org.babblelang.ir.egraph.TensorInfo;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirVar;
import org.junit.jupiter.api.Test;

/**
 * Direct HIR-level unit tests for {@code -O2} tensor optimization classes ({@link
 * HirTensorLowerer}, {@link TensorO2Optimizer}, {@link HirTensorLifter}, {@link
 * EGraphDagExtractor}; {@code BIP076-I3}).
 */
class TensorO2UnitTestCase {
    private static final ExprMeta OBJ_META = ExprMeta.of(1, PrimitiveKind.NONE);
    private static final ExprMeta INT_META = ExprMeta.of(1, PrimitiveKind.INT, true, false);
    private static final ExprMeta FLOAT_META = ExprMeta.of(1, PrimitiveKind.FLOAT, true, false);
    private static final LoweringTargets.DefTarget LEX_DEF =
            new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1);

    private static HirModule emptyModule() {
        return new HirModule(
                "test.ba",
                "test",
                0,
                new String[0],
                new String[0],
                new boolean[0],
                List.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                0,
                10,
                List.of());
    }

    private static HirVar varOf(int id, String name, boolean cell) {
        return new HirVar(
                id,
                name,
                VariableKind.DEFINITION,
                1,
                PrimitiveKind.NONE,
                cell,
                false,
                false,
                false,
                false,
                false);
    }

    @Test
    void hirTensorLowererCoversAllTensorOpsAndCseMemoization() {
        HirVar xVar = varOf(1, "x", false);
        HirExpr xRead = new HirExpr.VarRead(xVar, OBJ_META);
        HirExpr nameLeaf = new HirExpr.NameRead("G", true, true, OBJ_META);
        HirExpr thisLeaf = new HirExpr.ThisRef(null, 1, OBJ_META);
        HirExpr constLeaf = new HirExpr.Const(1.0f, FLOAT_META);
        HirExpr compLeaf =
                HirExpr.Intrinsic.tensorOp(
                        TensorCallPlan.simple(OpKind.FACTORY_ONES, "float", false),
                        null,
                        List.of(),
                        List.of(),
                        false,
                        OBJ_META);

        Map<String, HirExpr> leaves =
                Map.of(
                        "x", xRead,
                        "g", nameLeaf,
                        "th", thisLeaf,
                        "k", constLeaf,
                        "cmp", compLeaf);

        TensorInfo f22 = TensorInfo.elementwise("float", List.of(2, 2), false);
        TensorInfo fDyn = TensorInfo.elementwise("float", List.of(-1, 2), false);
        TensorInfo fNullDims = TensorInfo.elementwise("float", null, false);

        ENode.Op[] unaries = {
            ENode.Op.TENSOR_NEG,
            ENode.Op.TENSOR_EXP,
            ENode.Op.TENSOR_LOG,
            ENode.Op.TENSOR_SQRT,
            ENode.Op.TENSOR_RSQRT,
            ENode.Op.TENSOR_ABS,
            ENode.Op.TENSOR_SILU,
            ENode.Op.TENSOR_SIGMOID,
            ENode.Op.TENSOR_GELU
        };
        ENode.Op[] binaries = {
            ENode.Op.TENSOR_ADD,
            ENode.Op.TENSOR_SUB,
            ENode.Op.TENSOR_MUL,
            ENode.Op.TENSOR_DIV,
            ENode.Op.TENSOR_MAX,
            ENode.Op.TENSOR_MIN
        };
        ENode.Op[] reduces = {ENode.Op.TENSOR_SUM, ENode.Op.TENSOR_MEAN, ENode.Op.TENSOR_RMAX};

        // Lower every unary, binary, reduce, view, and matmul op with shared CSE subexpressions
        int[] nextId = {10};
        HirTensorLowerer lowerer = newLowerer(leaves, Map.of(), 1, nextId);
        EGraph.ExtractedDag xDag =
                new EGraph.ExtractedDag(
                        0, ENode.opaqueWithLiteral("x", PrimitiveKind.NONE, f22), List.of());
        EGraph.ExtractedDag gDag =
                new EGraph.ExtractedDag(
                        1, ENode.opaqueWithLiteral("g", PrimitiveKind.NONE, f22), List.of());
        EGraph.ExtractedDag thDag =
                new EGraph.ExtractedDag(
                        2, ENode.opaqueWithLiteral("th", PrimitiveKind.NONE, f22), List.of());
        EGraph.ExtractedDag kDag =
                new EGraph.ExtractedDag(3, ENode.constVal(1.0f, PrimitiveKind.FLOAT), List.of());
        EGraph.ExtractedDag cmpDag =
                new EGraph.ExtractedDag(
                        4, ENode.opaqueWithLiteral("cmp", PrimitiveKind.NONE, f22), List.of());

        // Shared opaque non-trivial leaf (cmpDag) -> memoized as CSE def in Block
        EGraph.ExtractedDag sharedAdd =
                new EGraph.ExtractedDag(
                        5, ENode.tensor(ENode.Op.TENSOR_ADD, f22, 4, 4), List.of(cmpDag, cmpDag));
        HirExpr loweredCse = lowerer.lowerStandalone(sharedAdd, xRead);
        assertInstanceOf(HirExpr.Block.class, loweredCse);

        // Shared trivial leaves (VarRead, NameRead, ThisRef, Const) are NOT memoized
        for (EGraph.ExtractedDag leaf : List.of(xDag, gDag, thDag, kDag)) {
            HirTensorLowerer l2 = newLowerer(leaves, Map.of(), 1, new int[] {20});
            EGraph.ExtractedDag dup =
                    new EGraph.ExtractedDag(
                            6,
                            ENode.tensor(ENode.Op.TENSOR_MUL, fDyn, leaf.classId(), leaf.classId()),
                            List.of(leaf, leaf));
            assertInstanceOf(HirExpr.Intrinsic.class, l2.lowerStandalone(dup, xRead));
        }

        // All unaries
        for (ENode.Op u : unaries) {
            HirTensorLowerer lu = newLowerer(leaves, Map.of(), 1, new int[] {30});
            EGraph.ExtractedDag d =
                    new EGraph.ExtractedDag(10, ENode.tensor(u, fNullDims, 0), List.of(xDag));
            assertInstanceOf(HirExpr.Intrinsic.class, lu.lowerStandalone(d, xRead));
        }
        // All binaries (tensor-tensor, scalar-left, scalar-right)
        for (ENode.Op b : binaries) {
            HirTensorLowerer lb = newLowerer(leaves, Map.of(), 1, new int[] {40});
            EGraph.ExtractedDag d1 =
                    new EGraph.ExtractedDag(11, ENode.tensor(b, f22, 0, 0), List.of(xDag, xDag));
            assertInstanceOf(HirExpr.Intrinsic.class, lb.lowerStandalone(d1, xRead));
            EGraph.ExtractedDag d2 =
                    new EGraph.ExtractedDag(12, ENode.tensor(b, f22, 3, 0), List.of(kDag, xDag));
            assertInstanceOf(HirExpr.Intrinsic.class, lb.lowerStandalone(d2, xRead));
            EGraph.ExtractedDag d3 =
                    new EGraph.ExtractedDag(13, ENode.tensor(b, f22, 0, 3), List.of(xDag, kDag));
            assertInstanceOf(HirExpr.Intrinsic.class, lb.lowerStandalone(d3, xRead));
        }
        // All reductions (axes + empty axes)
        for (ENode.Op r : reduces) {
            HirTensorLowerer lr = newLowerer(leaves, Map.of(), 1, new int[] {50});
            TensorInfo ri = TensorInfo.reduction("float", List.of(2), List.of(0), false);
            EGraph.ExtractedDag d =
                    new EGraph.ExtractedDag(14, ENode.tensor(r, ri, 0), List.of(xDag));
            assertInstanceOf(HirExpr.Intrinsic.class, lr.lowerStandalone(d, xRead));
            TensorInfo riEmpty = TensorInfo.reduction("float", List.of(), List.of(), false);
            EGraph.ExtractedDag dEmpty =
                    new EGraph.ExtractedDag(15, ENode.tensor(r, riEmpty, 0), List.of(xDag));
            assertInstanceOf(HirExpr.Intrinsic.class, lr.lowerStandalone(dEmpty, xRead));
        }
        // Views: transpose, permute, reshape, unsqueeze, squeeze, matmul, rmsNorm, layerNorm,
        // softmax
        HirTensorLowerer lv = newLowerer(leaves, Map.of(), 1, new int[] {60});
        assertNotNull(
                lv.lowerStandalone(
                        new EGraph.ExtractedDag(
                                20,
                                ENode.tensor(
                                        ENode.Op.TENSOR_TRANSPOSE,
                                        TensorInfo.view("float", List.of(2, 2), List.of(0, 1)),
                                        0),
                                List.of(xDag)),
                        xRead));
        assertNotNull(
                lv.lowerStandalone(
                        new EGraph.ExtractedDag(
                                21,
                                ENode.tensor(
                                        ENode.Op.TENSOR_PERMUTE,
                                        TensorInfo.view("float", List.of(2, 2), List.of(1, 0)),
                                        0),
                                List.of(xDag)),
                        xRead));
        assertNotNull(
                lv.lowerStandalone(
                        new EGraph.ExtractedDag(
                                22,
                                ENode.tensor(
                                        ENode.Op.TENSOR_RESHAPE,
                                        TensorInfo.view("float", List.of(4), List.of()),
                                        0),
                                List.of(xDag)),
                        xRead));
        assertNotNull(
                lv.lowerStandalone(
                        new EGraph.ExtractedDag(
                                23,
                                ENode.tensor(
                                        ENode.Op.TENSOR_UNSQUEEZE,
                                        TensorInfo.view("float", List.of(1, 2, 2), List.of(0)),
                                        0),
                                List.of(xDag)),
                        xRead));
        assertNotNull(
                lv.lowerStandalone(
                        new EGraph.ExtractedDag(
                                24,
                                ENode.tensor(
                                        ENode.Op.TENSOR_SQUEEZE,
                                        TensorInfo.view("float", List.of(2), List.of(0)),
                                        0),
                                List.of(xDag)),
                        xRead));
        assertNotNull(
                lv.lowerStandalone(
                        new EGraph.ExtractedDag(
                                25,
                                ENode.tensor(
                                        ENode.Op.TENSOR_MATMUL,
                                        TensorInfo.matmul("float", List.of(2, 2), "double", 2),
                                        0,
                                        0),
                                List.of(xDag, xDag)),
                        xRead));
        // Null info returns null cleanly
        assertNull(
                lv.lowerStandalone(
                        new EGraph.ExtractedDag(
                                26, ENode.tensor(ENode.Op.TENSOR_NEG, null, 0), List.of(xDag)),
                        xRead));
    }

    @Test
    void tensorO2OptimizerSiblingMatmulGuardsAndEGraphDagExtractorErrors() {
        HirModule mod = emptyModule();
        HirVar xVar = varOf(1, "x", false);
        HirVar xCell = varOf(2, "xc", true);
        HirVar w1Var = varOf(3, "w1", false);
        HirVar w2Var = varOf(4, "w2", false);
        HirVar qVar = varOf(5, "q", false);
        HirVar kVar = varOf(6, "k", false);
        HirVar cellDefVar = varOf(7, "qc", true);
        HirVar midVar = varOf(8, "mid", false);

        TensorCallPlan mmPlan = TensorCallPlan.simple(OpKind.OP_MATMUL, "float", false);
        TensorCallPlan mmAccumPlan =
                new TensorCallPlan(
                        OpKind.OP_MATMUL_ACCUM,
                        null,
                        "float",
                        "double",
                        null,
                        null,
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false);

        HirExpr xRead = new HirExpr.VarRead(xVar, OBJ_META);
        HirExpr w1Read = new HirExpr.VarRead(w1Var, OBJ_META);
        HirExpr w2Read = new HirExpr.VarRead(w2Var, OBJ_META);

        // Single statement -> unchanged
        List<HirExpr> single = List.of(xRead);
        assertSame(
                single,
                TensorO2Optimizer.fuseSiblingMatmuls(
                        single, mod, 1, new int[] {20}, new int[] {0}));

        // Guard rejections: cell target, checkedType, cell rhs, mismatched accumDtype, intervening
        // dep
        HirExpr mmQ =
                new HirExpr.Def(
                        "q",
                        LEX_DEF,
                        qVar,
                        HirExpr.Intrinsic.tensorOp(
                                mmPlan, w1Read, List.of(), List.of(xRead), false, OBJ_META),
                        OBJ_META);
        HirExpr mmCellDef =
                new HirExpr.Def(
                        "qc",
                        LEX_DEF,
                        cellDefVar,
                        HirExpr.Intrinsic.tensorOp(
                                mmPlan, w2Read, List.of(), List.of(xRead), false, OBJ_META),
                        OBJ_META);
        HirExpr mmChecked =
                new HirExpr.Def(
                        "k",
                        LEX_DEF,
                        kVar,
                        HirExpr.Intrinsic.tensorOp(
                                mmPlan,
                                w2Read,
                                List.of(),
                                List.of(xRead),
                                false,
                                OBJ_META.withCheckedType("T1")),
                        OBJ_META);
        HirExpr mmCellX =
                new HirExpr.Def(
                        "k",
                        LEX_DEF,
                        kVar,
                        HirExpr.Intrinsic.tensorOp(
                                mmPlan,
                                w2Read,
                                List.of(),
                                List.of(new HirExpr.VarRead(xCell, OBJ_META)),
                                false,
                                OBJ_META),
                        OBJ_META);
        HirExpr mmDiffAccum =
                new HirExpr.Def(
                        "k",
                        LEX_DEF,
                        kVar,
                        HirExpr.Intrinsic.tensorOp(
                                mmAccumPlan, w2Read, List.of(), List.of(xRead), false, OBJ_META),
                        OBJ_META);
        HirExpr midPure =
                new HirExpr.Def("mid", LEX_DEF, midVar, new HirExpr.Const(1, INT_META), INT_META);
        HirExpr mmUsesMid =
                new HirExpr.Def(
                        "k",
                        LEX_DEF,
                        kVar,
                        HirExpr.Intrinsic.tensorOp(
                                mmPlan,
                                new HirExpr.VarRead(midVar, OBJ_META),
                                List.of(),
                                List.of(xRead),
                                false,
                                OBJ_META),
                        OBJ_META);
        HirExpr mmUsesQ =
                new HirExpr.Def(
                        "k",
                        LEX_DEF,
                        kVar,
                        HirExpr.Intrinsic.tensorOp(
                                mmPlan,
                                new HirExpr.Binary(
                                        HirExpr.BinaryOp.ADD,
                                        new HirExpr.VarRead(qVar, OBJ_META),
                                        w2Read,
                                        "q",
                                        "w2",
                                        OBJ_META),
                                List.of(),
                                List.of(xRead),
                                false,
                                OBJ_META),
                        OBJ_META);
        HirExpr mmSelfX =
                new HirExpr.Def(
                        "x",
                        LEX_DEF,
                        xVar,
                        HirExpr.Intrinsic.tensorOp(
                                mmPlan, w1Read, List.of(), List.of(xRead), false, OBJ_META),
                        OBJ_META);

        for (List<HirExpr> stmts :
                List.of(
                        List.of(mmQ, mmCellDef),
                        List.of(mmQ, mmChecked),
                        List.of(mmQ, mmCellX),
                        List.of(mmQ, mmDiffAccum),
                        List.of(mmQ, midPure, mmUsesMid),
                        List.of(mmQ, mmUsesQ),
                        List.of(mmSelfX, mmQ))) {
            int[] rewrites = {0};
            List<HirExpr> out =
                    TensorO2Optimizer.fuseSiblingMatmuls(stmts, mod, 1, new int[] {30}, rewrites);
            assertEquals(0, rewrites[0]);
            assertSame(stmts, out);
        }

        // EGraphDagExtractor valid DAG extraction
        EGraph g = new EGraph();
        int a = g.add(ENode.opaque("a", PrimitiveKind.INT));
        int add = g.add(ENode.binary(ENode.Op.ADD, PrimitiveKind.INT, a, a));
        EGraph.ExtractedDag dag = EGraphDagExtractor.extractDag(g, add, (node, childCosts) -> 1);
        assertSame(dag.children().get(0), dag.children().get(1));
    }

    @Test
    void hirTensorLifterAllOpsAndFallbackBranches() {
        HirVar xVar = varOf(1, "x", false);
        HirExpr xRead = new HirExpr.VarRead(xVar, OBJ_META);
        HirExpr checkedX = new HirExpr.VarRead(xVar, OBJ_META.withCheckedType("T1"));
        HirTensorLifter lifter = new HirTensorLifter(new HirTensorFacts(emptyModule()), null, null);

        assertNull(lifter.tryLiftExpr(null));
        assertNull(lifter.tryLiftExpr(xRead));

        // Lift every unary, binary (including custom broadcast), reduce, matmul, and view op
        String[] unaries = {
            "NEG", "EXP", "LOG", "SQRT", "RSQRT", "ABS", "SILU", "SIGMOID", "GELU", "UNKNOWN"
        };
        for (String u : unaries) {
            TensorCallPlan p =
                    new TensorCallPlan(
                            OpKind.OP_UNARY,
                            u,
                            "float",
                            null,
                            null,
                            null,
                            null,
                            null,
                            false,
                            false,
                            false,
                            false,
                            false,
                            false);
            HirExpr op =
                    HirExpr.Intrinsic.tensorOp(p, xRead, List.of(), List.of(), false, OBJ_META);
            var lifted = lifter.tryLiftExpr(op);
            if ("UNKNOWN".equals(u)) assertNull(lifted);
            else assertNotNull(lifted);
        }
        String[] binaries = {"ADD", "SUB", "MUL", "DIV", "MAX", "MIN", "UNKNOWN"};
        for (String b : binaries) {
            TensorCallPlan p =
                    new TensorCallPlan(
                            OpKind.OP_BINARY,
                            b,
                            "float",
                            null,
                            null,
                            null,
                            new int[] {0, 1},
                            null,
                            false,
                            false,
                            false,
                            false,
                            false,
                            false);
            HirExpr op =
                    HirExpr.Intrinsic.tensorOp(
                            p, xRead, List.of(), List.of(checkedX), false, OBJ_META);
            var lifted = lifter.tryLiftExpr(op);
            if ("UNKNOWN".equals(b)) assertNull(lifted);
            else assertNotNull(lifted);
        }
        String[] reduces = {"SUM", "MEAN", "MAX", "MIN", "PROD", "ARGMAX"};
        for (String r : reduces) {
            TensorCallPlan p =
                    new TensorCallPlan(
                            OpKind.OP_REDUCE,
                            r,
                            "float",
                            null,
                            null,
                            new int[] {0},
                            null,
                            null,
                            true,
                            false,
                            false,
                            false,
                            false,
                            false);
            HirExpr op =
                    HirExpr.Intrinsic.tensorOp(p, xRead, List.of(), List.of(), false, OBJ_META);
            var lifted = lifter.tryLiftExpr(op);
            if ("ARGMAX".equals(r)) assertNull(lifted);
            else assertNotNull(lifted);
        }
        org.babblelang.analysis.model.TensorShape sh22 =
                new org.babblelang.analysis.model.TensorShape(
                        List.of(
                                new org.babblelang.analysis.model.TensorShape.ShapeItem.Axis(
                                        new org.babblelang.analysis.model.TensorShape.DimExpr.Const(
                                                2)),
                                new org.babblelang.analysis.model.TensorShape.ShapeItem.Axis(
                                        new org.babblelang.analysis.model.TensorShape.DimExpr.Const(
                                                2))));
        // Views: transpose (valid & invalid), permute, reshape, squeeze, unsqueeze, matmul,
        // non-liftable factory
        for (TensorCallPlan vp :
                List.of(
                        new TensorCallPlan(
                                OpKind.VIEW_TRANSPOSE,
                                null,
                                "float",
                                null,
                                null,
                                new int[] {0, 1},
                                null,
                                null,
                                false,
                                true,
                                false,
                                false,
                                false,
                                false),
                        new TensorCallPlan(
                                OpKind.VIEW_PERMUTE,
                                null,
                                "float",
                                null,
                                null,
                                new int[] {1, 0},
                                null,
                                null,
                                false,
                                true,
                                false,
                                false,
                                false,
                                false),
                        new TensorCallPlan(
                                OpKind.VIEW_RESHAPE,
                                null,
                                "float",
                                null,
                                sh22,
                                null,
                                null,
                                null,
                                false,
                                true,
                                false,
                                false,
                                false,
                                false),
                        new TensorCallPlan(
                                OpKind.VIEW_SQUEEZE,
                                null,
                                "float",
                                null,
                                null,
                                new int[] {0},
                                null,
                                null,
                                false,
                                true,
                                false,
                                false,
                                false,
                                false),
                        new TensorCallPlan(
                                OpKind.VIEW_UNSQUEEZE,
                                null,
                                "float",
                                null,
                                null,
                                new int[] {0},
                                null,
                                null,
                                false,
                                true,
                                false,
                                false,
                                false,
                                false))) {
            assertNotNull(
                    lifter.tryLiftExpr(
                            HirExpr.Intrinsic.tensorOp(
                                    vp, xRead, List.of(), List.of(), false, OBJ_META)));
        }
        // Invalid transpose (1 axis) and null target
        assertNull(
                lifter.tryLiftExpr(
                        HirExpr.Intrinsic.tensorOp(
                                new TensorCallPlan(
                                        OpKind.VIEW_TRANSPOSE,
                                        null,
                                        "float",
                                        null,
                                        null,
                                        new int[] {0},
                                        null,
                                        null,
                                        false,
                                        true,
                                        false,
                                        false,
                                        false,
                                        false),
                                xRead,
                                List.of(),
                                List.of(),
                                false,
                                OBJ_META)));
        assertNotNull(
                lifter.tryLiftExpr(
                        HirExpr.Intrinsic.tensorOp(
                                TensorCallPlan.simple(OpKind.OP_MATMUL, "float", false),
                                xRead,
                                List.of(),
                                List.of(new HirExpr.Const(null, OBJ_META)),
                                false,
                                OBJ_META)));
    }

    @Test
    void hirTensorLifterSegmentsLowererSegmentsAndO2MatmulInterveningBranches() {
        HirModule mod = emptyModule();
        HirVar p0 = varOf(1, "p0", false);
        HirVar p1 = varOf(2, "p1", false);
        HirVar p2 = varOf(3, "p2", false);
        HirVar p3 = varOf(4, "p3", false);
        HirVar p4 = varOf(5, "p4", false);
        HirVar p5 = varOf(6, "p5", false);

        // Exercise parseTensorDescriptor on null, non-tensor, malformed, wildcard, dyn-rank, static
        var params =
                List.of(
                        new org.babblelang.ir.hir.HirParam(
                                "p0",
                                p0,
                                PrimitiveKind.NONE,
                                -1,
                                null,
                                -1,
                                null,
                                null,
                                null,
                                false,
                                1),
                        new org.babblelang.ir.hir.HirParam(
                                "p1",
                                p1,
                                PrimitiveKind.NONE,
                                -1,
                                "int",
                                -1,
                                null,
                                null,
                                null,
                                false,
                                1),
                        new org.babblelang.ir.hir.HirParam(
                                "p2",
                                p2,
                                PrimitiveKind.NONE,
                                -1,
                                "tensor|bad",
                                -1,
                                null,
                                null,
                                null,
                                false,
                                1),
                        new org.babblelang.ir.hir.HirParam(
                                "p3",
                                p3,
                                PrimitiveKind.NONE,
                                -1,
                                "tensor|*:2",
                                -1,
                                null,
                                null,
                                null,
                                false,
                                1),
                        new org.babblelang.ir.hir.HirParam(
                                "p4",
                                p4,
                                PrimitiveKind.NONE,
                                -1,
                                "tensor|float:-1",
                                -1,
                                null,
                                null,
                                null,
                                false,
                                1),
                        new org.babblelang.ir.hir.HirParam(
                                "p5",
                                p5,
                                PrimitiveKind.NONE,
                                -1,
                                "tensor|float:2:4,8",
                                -1,
                                null,
                                null,
                                null,
                                false,
                                1));
        org.babblelang.ir.hir.HirFunction fn =
                new org.babblelang.ir.hir.HirFunction(
                        0,
                        "f",
                        "f",
                        -1,
                        null,
                        false,
                        new String[0],
                        List.of(),
                        List.of(),
                        params,
                        params.size(),
                        -1,
                        -1,
                        -1,
                        PrimitiveKind.NONE,
                        -1,
                        org.babblelang.analysis.model.EffectSet.EMPTY,
                        List.of(),
                        1,
                        null,
                        null,
                        false,
                        -1,
                        null,
                        false);
        HirTensorLifter lifter = new HirTensorLifter(new HirTensorFacts(mod), fn, null);

        HirVar vA = varOf(10, "a", false);
        HirVar vB = varOf(11, "b", false);
        HirVar vC = varOf(12, "c", false);
        HirVar vCap =
                new HirVar(
                        13,
                        "cap",
                        VariableKind.DEFINITION,
                        1,
                        PrimitiveKind.NONE,
                        false,
                        false,
                        false,
                        false,
                        false,
                        true);
        HirVar vMut = varOf(14, "mut", false);

        HirExpr p5Read = new HirExpr.VarRead(p5, OBJ_META);
        HirExpr aRead = new HirExpr.VarRead(vA, OBJ_META);
        TensorCallPlan negPlan =
                new TensorCallPlan(
                        OpKind.OP_UNARY,
                        "NEG",
                        "float",
                        null,
                        null,
                        null,
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false);
        TensorCallPlan addScalarPlan =
                new TensorCallPlan(
                        OpKind.OP_BINARY,
                        "ADD",
                        "float",
                        null,
                        null,
                        null,
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        true,
                        false);
        TensorCallPlan subScalarDouble =
                new TensorCallPlan(
                        OpKind.OP_BINARY,
                        "SUB",
                        "double",
                        null,
                        null,
                        null,
                        null,
                        null,
                        false,
                        false,
                        false,
                        true,
                        false,
                        false);
        TensorCallPlan mmPlan = TensorCallPlan.simple(OpKind.OP_MATMUL, "float", false);

        // Segment with: intervening pure If(float scalar-add, double scalar-sub), lifted def,
        // trailing preserved opaque def trimmed, TAIL_RETURN
        HirExpr ifInterv =
                new HirExpr.If(
                        new HirExpr.Const(true, ExprMeta.of(1, PrimitiveKind.BOOL, true, false)),
                        HirExpr.Intrinsic.tensorOp(
                                addScalarPlan,
                                p5Read,
                                List.of(),
                                List.of(new HirExpr.Const(1.0f, FLOAT_META)),
                                false,
                                OBJ_META),
                        HirExpr.Intrinsic.tensorOp(
                                subScalarDouble,
                                new HirExpr.Const(
                                        1.0, ExprMeta.of(1, PrimitiveKind.DOUBLE, true, false)),
                                List.of(),
                                List.of(p5Read),
                                false,
                                OBJ_META),
                        OBJ_META);
        HirExpr blkInterv =
                new HirExpr.Block(
                        List.of(new HirExpr.Const(1, INT_META)),
                        false,
                        new String[0],
                        List.of(),
                        -1,
                        INT_META);
        HirExpr defInterv = new HirExpr.Def("b", LEX_DEF, vB, ifInterv, OBJ_META);
        HirExpr defBlk = new HirExpr.Def("c", LEX_DEF, vC, blkInterv, INT_META);
        HirExpr defNeg =
                new HirExpr.Def(
                        "a",
                        LEX_DEF,
                        vA,
                        HirExpr.Intrinsic.tensorOp(
                                negPlan, p5Read, List.of(), List.of(), false, OBJ_META),
                        OBJ_META);
        HirExpr retNeg =
                new HirExpr.Return(
                        HirExpr.Intrinsic.tensorOp(
                                negPlan, aRead, List.of(), List.of(), false, OBJ_META),
                        OBJ_META);

        HirTensorLifter.LiftedSegment seg1 =
                lifter.tryLiftSegment(List.of(defInterv, defNeg, retNeg), 0);
        assertNotNull(seg1);

        // Trailing preserved opaque def trimmed + unused lifted def kept live
        HirTensorLifter.LiftedSegment segTrim = lifter.tryLiftSegment(List.of(defNeg, defBlk), 0);
        assertNotNull(segTrim);

        // Matmul safe inline via next matmul def AND via TAIL_RETURN; unsafe multi-use & impure
        HirExpr defMm =
                new HirExpr.Def(
                        "a",
                        LEX_DEF,
                        vA,
                        HirExpr.Intrinsic.tensorOp(
                                mmPlan, p5Read, List.of(), List.of(p5Read), false, OBJ_META),
                        OBJ_META);
        HirExpr defMm2 =
                new HirExpr.Def(
                        "b",
                        LEX_DEF,
                        vB,
                        HirExpr.Intrinsic.tensorOp(
                                mmPlan, aRead, List.of(), List.of(p5Read), false, OBJ_META),
                        OBJ_META);
        HirExpr retMm2 =
                new HirExpr.Return(
                        HirExpr.Intrinsic.tensorOp(
                                mmPlan, aRead, List.of(), List.of(p5Read), false, OBJ_META),
                        OBJ_META);
        assertNotNull(lifter.tryLiftSegment(List.of(defMm, defBlk, defMm2), 0));
        assertNotNull(lifter.tryLiftSegment(List.of(defMm, retMm2), 0));
        // Multi-use heavy matmul -> not inlineable
        assertNull(lifter.tryLiftSegment(List.of(defMm, defMm2, retMm2), 0));
        // Captured, mutated, Literally, checkedType intervening -> rejected/break
        HirExpr defCap =
                new HirExpr.Def(
                        "cap",
                        LEX_DEF,
                        vCap,
                        HirExpr.Intrinsic.tensorOp(
                                negPlan, p5Read, List.of(), List.of(), false, OBJ_META),
                        OBJ_META);
        HirExpr defMut =
                new HirExpr.Def(
                        "mut",
                        LEX_DEF,
                        vMut,
                        HirExpr.Intrinsic.tensorOp(
                                negPlan, p5Read, List.of(), List.of(), false, OBJ_META),
                        OBJ_META);
        HirExpr assignMut = new HirExpr.VarAssign(vMut, "=", p5Read, "mut", "p5", OBJ_META);
        HirExpr lit = new HirExpr.Literally(p5Read, OBJ_META);
        assertNull(lifter.tryLiftSegment(List.of(defCap), 0));
        assertNull(lifter.tryLiftSegment(List.of(defMut, assignMut), 0));
        assertNull(lifter.tryLiftSegment(List.of(lit), 0));

        // Lower segments with CSE vars ending in Return, Def, and Expr + null-child failure paths
        TensorInfo f22 = TensorInfo.elementwise("float", List.of(2, 2), false);
        TensorInfo normI = TensorInfo.norm("float", List.of(2, 2), List.of(1), true, true);
        TensorInfo smI = TensorInfo.softmax("float", List.of(2, 2), List.of(1), true);
        HirExpr compLeaf =
                HirExpr.Intrinsic.tensorOp(
                        TensorCallPlan.simple(OpKind.FACTORY_ONES, "float", false),
                        null,
                        List.of(),
                        List.of(),
                        false,
                        OBJ_META);
        Map<String, HirExpr> leaves = Map.of("cmp", compLeaf, "x", p5Read);
        EGraph.ExtractedDag cmpDag =
                new EGraph.ExtractedDag(
                        1, ENode.opaqueWithLiteral("cmp", PrimitiveKind.NONE, f22), List.of());
        EGraph.ExtractedDag xDag =
                new EGraph.ExtractedDag(
                        2, ENode.opaqueWithLiteral("x", PrimitiveKind.NONE, f22), List.of());
        EGraph.ExtractedDag badDag =
                new EGraph.ExtractedDag(
                        3, ENode.tensor(ENode.Op.TENSOR_NEG, null, 2), List.of(xDag));
        EGraph.ExtractedDag sharedDag =
                new EGraph.ExtractedDag(
                        4, ENode.tensor(ENode.Op.TENSOR_ADD, f22, 1, 1), List.of(cmpDag, cmpDag));

        // lowerSegment with CSE + TAIL_RETURN, LIFTED_DEF, TAIL_EXPR
        HirTensorLowerer lowSeg1 = newLowerer(leaves, Map.of(), 1, new int[] {70});
        List<HirExpr> outSeg1 = lowSeg1.lowerSegment(seg1, List.of(sharedDag));
        assertNotNull(outSeg1);
        assertInstanceOf(HirExpr.Block.class, outSeg1.get(0));

        HirTensorLowerer lowSegDef = newLowerer(leaves, Map.of(), 1, new int[] {80});
        List<HirExpr> outSegDef = lowSegDef.lowerSegment(segTrim, List.of(sharedDag));
        assertNotNull(outSegDef);
        assertInstanceOf(HirExpr.Block.class, outSegDef.get(0));

        // lowerSegment returns null when any step fails to lower
        HirTensorLowerer lowFail = newLowerer(leaves, Map.of(), 1, new int[] {90});
        assertNull(lowFail.lowerSegment(seg1, List.of(badDag)));
        assertNull(lowFail.lowerSegment(segTrim, List.of(badDag)));

        // Lower RMS_NORM (addsOne=true), RMS_NORM_DIV, LAYER_NORM, SOFTMAX + null-child failure
        HirTensorLowerer lowNorms = newLowerer(leaves, Map.of(), 1, new int[] {100});
        EGraph.ExtractedDag epsDag =
                new EGraph.ExtractedDag(5, ENode.constVal(1e-5f, PrimitiveKind.FLOAT), List.of());
        assertNotNull(
                lowNorms.lowerStandalone(
                        new EGraph.ExtractedDag(
                                10,
                                ENode.tensor(ENode.Op.TENSOR_RMS_NORM, normI, 2, 2, 5),
                                List.of(xDag, xDag, epsDag)),
                        p5Read));
        assertNotNull(
                lowNorms.lowerStandalone(
                        new EGraph.ExtractedDag(
                                11,
                                ENode.tensor(ENode.Op.TENSOR_RMS_NORM_DIV, normI, 2, 2, 5),
                                List.of(xDag, xDag, epsDag)),
                        p5Read));
        assertNotNull(
                lowNorms.lowerStandalone(
                        new EGraph.ExtractedDag(
                                12,
                                ENode.tensor(ENode.Op.TENSOR_LAYER_NORM, normI, 2, 2, 2, 5),
                                List.of(xDag, xDag, xDag, epsDag)),
                        p5Read));
        assertNotNull(
                lowNorms.lowerStandalone(
                        new EGraph.ExtractedDag(
                                13, ENode.tensor(ENode.Op.TENSOR_SOFTMAX, smI, 2), List.of(xDag)),
                        p5Read));
        assertNull(
                lowNorms.lowerStandalone(
                        new EGraph.ExtractedDag(
                                14,
                                ENode.tensor(ENode.Op.TENSOR_RMS_NORM, normI, 3, 2, 5),
                                List.of(badDag, xDag, epsDag)),
                        p5Read));
        assertNull(
                lowNorms.lowerStandalone(
                        new EGraph.ExtractedDag(
                                15,
                                ENode.tensor(ENode.Op.TENSOR_LAYER_NORM, normI, 2, 2, 2, 3),
                                List.of(xDag, xDag, xDag, badDag)),
                        p5Read));
        assertNull(
                lowNorms.lowerStandalone(
                        new EGraph.ExtractedDag(
                                16, ENode.tensor(ENode.Op.TENSOR_SOFTMAX, smI, 3), List.of(badDag)),
                        p5Read));
        // Cover all remaining null-child failure branches and custom-broadcast origOp path in
        // HirTensorLowerer
        assertNull(
                lowNorms.lowerStandalone(
                        new EGraph.ExtractedDag(
                                17,
                                ENode.tensor(ENode.Op.TENSOR_RMS_NORM, normI, 2, 3, 5),
                                List.of(xDag, badDag, epsDag)),
                        p5Read));
        assertNull(
                lowNorms.lowerStandalone(
                        new EGraph.ExtractedDag(
                                18,
                                ENode.tensor(ENode.Op.TENSOR_RMS_NORM, normI, 2, 2, 3),
                                List.of(xDag, xDag, badDag)),
                        p5Read));
        assertNull(
                lowNorms.lowerStandalone(
                        new EGraph.ExtractedDag(
                                19,
                                ENode.tensor(ENode.Op.TENSOR_LAYER_NORM, normI, 3, 2, 2, 5),
                                List.of(badDag, xDag, xDag, epsDag)),
                        p5Read));
        assertNull(
                lowNorms.lowerStandalone(
                        new EGraph.ExtractedDag(
                                20,
                                ENode.tensor(ENode.Op.TENSOR_LAYER_NORM, normI, 2, 3, 2, 5),
                                List.of(xDag, badDag, xDag, epsDag)),
                        p5Read));
        assertNull(
                lowNorms.lowerStandalone(
                        new EGraph.ExtractedDag(
                                21,
                                ENode.tensor(ENode.Op.TENSOR_LAYER_NORM, normI, 2, 2, 3, 5),
                                List.of(xDag, xDag, badDag, epsDag)),
                        p5Read));
        assertNull(
                lowNorms.lowerStandalone(
                        new EGraph.ExtractedDag(
                                22,
                                ENode.tensor(
                                        ENode.Op.TENSOR_MATMUL,
                                        TensorInfo.matmul("float", List.of(2, 2), null, 2),
                                        3,
                                        2),
                                List.of(badDag, xDag)),
                        p5Read));
        assertNull(
                lowNorms.lowerStandalone(
                        new EGraph.ExtractedDag(
                                23,
                                ENode.tensor(
                                        ENode.Op.TENSOR_MATMUL,
                                        TensorInfo.matmul("float", List.of(2, 2), null, 2),
                                        2,
                                        3),
                                List.of(xDag, badDag)),
                        p5Read));
        assertNull(
                lowNorms.lowerStandalone(
                        new EGraph.ExtractedDag(
                                24, ENode.tensor(ENode.Op.TENSOR_NEG, f22, 3), List.of(badDag)),
                        p5Read));
        assertNull(
                lowNorms.lowerStandalone(
                        new EGraph.ExtractedDag(
                                25,
                                ENode.tensor(ENode.Op.TENSOR_ADD, f22, 3, 2),
                                List.of(badDag, xDag)),
                        p5Read));
        assertNull(
                lowNorms.lowerStandalone(
                        new EGraph.ExtractedDag(
                                26,
                                ENode.tensor(ENode.Op.TENSOR_ADD, f22, 2, 3),
                                List.of(xDag, badDag)),
                        p5Read));
        assertNull(
                lowNorms.lowerStandalone(
                        new EGraph.ExtractedDag(
                                27,
                                ENode.tensor(
                                        ENode.Op.TENSOR_SUM,
                                        TensorInfo.reduction(
                                                "float", List.of(2), List.of(0), false),
                                        3),
                                List.of(badDag)),
                        p5Read));
        for (ENode.Op vw :
                new ENode.Op[] {
                    ENode.Op.TENSOR_TRANSPOSE,
                    ENode.Op.TENSOR_PERMUTE,
                    ENode.Op.TENSOR_RESHAPE,
                    ENode.Op.TENSOR_UNSQUEEZE,
                    ENode.Op.TENSOR_SQUEEZE
                }) {
            assertNull(
                    lowNorms.lowerStandalone(
                            new EGraph.ExtractedDag(
                                    28,
                                    ENode.tensor(
                                            vw,
                                            TensorInfo.view("float", List.of(2, 2), List.of(0, 1)),
                                            3),
                                    List.of(badDag)),
                            p5Read));
        }
        // Binary with orig custom broadcast maps (left, right, and scalar override)
        ENode bcAddNode = ENode.tensor(ENode.Op.TENSOR_ADD, f22, 2, 2);
        HirExpr.Intrinsic origLeftBc =
                HirExpr.Intrinsic.tensorOp(
                        new TensorCallPlan(
                                OpKind.OP_BINARY,
                                "ADD",
                                "float",
                                null,
                                null,
                                null,
                                new int[] {0, 1},
                                null,
                                false,
                                false,
                                false,
                                false,
                                false,
                                false),
                        p5Read,
                        List.of(),
                        List.of(p5Read),
                        false,
                        OBJ_META);
        HirExpr.Intrinsic origRightBc =
                HirExpr.Intrinsic.tensorOp(
                        new TensorCallPlan(
                                OpKind.OP_BINARY,
                                "ADD",
                                "float",
                                null,
                                null,
                                null,
                                null,
                                new int[] {0, 1},
                                false,
                                false,
                                false,
                                false,
                                false,
                                false),
                        p5Read,
                        List.of(),
                        List.of(p5Read),
                        false,
                        OBJ_META);
        assertNotNull(
                newLowerer(leaves, Map.of(bcAddNode, origLeftBc), 1, new int[] {110})
                        .lowerStandalone(
                                new EGraph.ExtractedDag(30, bcAddNode, List.of(xDag, xDag)),
                                p5Read));
        assertNotNull(
                newLowerer(leaves, Map.of(bcAddNode, origRightBc), 1, new int[] {112})
                        .lowerStandalone(
                                new EGraph.ExtractedDag(31, bcAddNode, List.of(xDag, xDag)),
                                p5Read));
        assertNotNull(
                newLowerer(leaves, Map.of(bcAddNode, origLeftBc), 1, new int[] {114})
                        .lowerStandalone(
                                new EGraph.ExtractedDag(32, bcAddNode, List.of(epsDag, xDag)),
                                p5Read));
        assertNotNull(
                newLowerer(leaves, Map.of(bcAddNode, origLeftBc), 1, new int[] {116})
                        .lowerStandalone(
                                new EGraph.ExtractedDag(33, bcAddNode, List.of(xDag, epsDag)),
                                p5Read));
        // TAIL_EXPR segment lowering with CSE and with null-lowering failure
        HirTensorLifter.LiftedSegment segTailExpr =
                lifter.tryLiftSegment(
                        List.of(
                                HirExpr.Intrinsic.tensorOp(
                                        negPlan, p5Read, List.of(), List.of(), false, OBJ_META)),
                        0);
        assertNotNull(segTailExpr);
        assertNotNull(
                newLowerer(leaves, Map.of(), 1, new int[] {118})
                        .lowerSegment(segTailExpr, List.of(sharedDag)));
        assertNull(
                newLowerer(leaves, Map.of(), 1, new int[] {119})
                        .lowerSegment(segTailExpr, List.of(badDag)));

        // TensorO2Optimizer: successful sibling MATMUL_MULTI with intervening pure def + trailing
        // stmt, plus self-recursive target guard (readsVar true inside Binary)
        HirExpr mm1 =
                new HirExpr.Def(
                        "a",
                        LEX_DEF,
                        vA,
                        HirExpr.Intrinsic.tensorOp(
                                mmPlan, p5Read, List.of(), List.of(p5Read), false, OBJ_META),
                        OBJ_META);
        HirExpr mm2 =
                new HirExpr.Def(
                        "b",
                        LEX_DEF,
                        vB,
                        HirExpr.Intrinsic.tensorOp(
                                mmPlan, p5Read, List.of(), List.of(p5Read), false, OBJ_META),
                        OBJ_META);
        int[] rewrites = {0};
        List<HirExpr> fused =
                TensorO2Optimizer.fuseSiblingMatmuls(
                        List.of(defBlk, mm1, defBlk, mm2, p5Read),
                        mod,
                        1,
                        new int[] {120},
                        rewrites);
        assertEquals(1, rewrites[0]);
        assertEquals(3, fused.size());

        // Self-reading target in first matmul -> readsVar true -> skipped
        HirExpr selfTargetMm =
                new HirExpr.Def(
                        "a",
                        LEX_DEF,
                        vA,
                        HirExpr.Intrinsic.tensorOp(
                                mmPlan,
                                new HirExpr.Binary(
                                        HirExpr.BinaryOp.ADD, aRead, p5Read, "a", "p5", OBJ_META),
                                List.of(),
                                List.of(p5Read),
                                false,
                                OBJ_META),
                        OBJ_META);
        int[] r2 = {0};
        TensorO2Optimizer.fuseSiblingMatmuls(
                List.of(selfTargetMm, mm2), mod, 1, new int[] {140}, r2);
        assertEquals(0, r2[0]);
    }

    @Test
    void hirTensorInfoInferenceAndLowererBip085Edges() {
        // parseTensorDescriptor edges (null, invalid, wildcard dtype, dyn rank, empty dims)
        assertNull(HirTensorInfoInference.parseTensorDescriptor(null));
        assertNull(HirTensorInfoInference.parseTensorDescriptor("int"));
        assertNull(HirTensorInfoInference.parseTensorDescriptor("tensor|bad"));
        TensorInfo dynRank =
                HirTensorInfoInference.parseTensorDescriptor("tensor|*: -1".replace(" ", ""));
        assertNotNull(dynRank);
        assertNull(dynRank.dtype());
        assertNull(dynRank.dims());
        TensorInfo rank2NoDims = HirTensorInfoInference.parseTensorDescriptor("tensor|float:2");
        assertNotNull(rank2NoDims);
        assertEquals(List.of(-1, -1), rank2NoDims.dims());
        TensorInfo staticDims = HirTensorInfoInference.parseTensorDescriptor("tensor|int:2:3,4");
        assertEquals(List.of(3, 4), staticDims.dims());

        // isBroadcastCompatible edges
        assertFalse(
                org.babblelang.ir.egraph.TensorSymbolicShape.isBroadcastCompatible(
                        null,
                        List.of(new org.babblelang.analysis.model.TensorShape.DimExpr.Const(2)),
                        List.of()));

        // extractConstFill edges across ZEROS/ONES/FULL & dtypes
        assertNull(HirTensorInfoInference.extractConstFill(OpKind.FACTORY_ZEROS, null, List.of()));
        assertEquals(
                0, HirTensorInfoInference.extractConstFill(OpKind.FACTORY_ZEROS, "int", List.of()));
        assertEquals(
                0L,
                HirTensorInfoInference.extractConstFill(OpKind.FACTORY_ZEROS, "long", List.of()));
        assertEquals(
                0.0f,
                HirTensorInfoInference.extractConstFill(OpKind.FACTORY_ZEROS, "float", List.of()));
        assertEquals(
                0.0d,
                HirTensorInfoInference.extractConstFill(OpKind.FACTORY_ZEROS, "double", List.of()));
        assertNull(
                HirTensorInfoInference.extractConstFill(OpKind.FACTORY_ZEROS, "bool", List.of()));
        assertEquals(
                1, HirTensorInfoInference.extractConstFill(OpKind.FACTORY_ONES, "int", List.of()));
        assertEquals(
                1L,
                HirTensorInfoInference.extractConstFill(OpKind.FACTORY_ONES, "long", List.of()));
        assertEquals(
                1.0f,
                HirTensorInfoInference.extractConstFill(OpKind.FACTORY_ONES, "float", List.of()));
        assertEquals(
                1.0d,
                HirTensorInfoInference.extractConstFill(OpKind.FACTORY_ONES, "double", List.of()));
        assertNull(HirTensorInfoInference.extractConstFill(OpKind.FACTORY_ONES, "bool", List.of()));
        HirExpr c5 = new HirExpr.Const(5, INT_META);
        assertEquals(
                5L,
                HirTensorInfoInference.extractConstFill(OpKind.FACTORY_FULL, "long", List.of(c5)));
        assertEquals(
                5.0f,
                HirTensorInfoInference.extractConstFill(OpKind.FACTORY_FULL, "float", List.of(c5)));
        assertEquals(
                5.0d,
                HirTensorInfoInference.extractConstFill(
                        OpKind.FACTORY_FULL, "double", List.of(c5)));
        assertNull(
                HirTensorInfoInference.extractConstFill(OpKind.FACTORY_FULL, "bool", List.of(c5)));
        assertNull(HirTensorInfoInference.extractConstFill(OpKind.FACTORY_EYE, "int", List.of()));

        // mapUnaryOp / mapBinaryOp / mapReduceOp null & unknown details
        assertNull(HirTensorInfoInference.mapUnaryOp(null));
        assertNull(HirTensorInfoInference.mapUnaryOp("UNKNOWN"));
        assertNull(HirTensorInfoInference.mapBinaryOp(null));
        assertNull(HirTensorInfoInference.mapBinaryOp("UNKNOWN"));
        assertNull(HirTensorInfoInference.mapReduceOp(null));
        assertNull(HirTensorInfoInference.mapReduceOp("UNKNOWN"));
        assertEquals(List.of(), HirTensorInfoInference.toAxisList(null));
        assertEquals(List.of(), HirTensorInfoInference.toAxisList(new int[0]));

        // collectFunctionVarInfos with null fn & inferTensorInfo on null/If/Block
        assertTrue(HirTensorInfoInference.collectFunctionVarInfos(null).isEmpty());
        assertNull(HirTensorInfoInference.inferTensorInfo(null, Map.of()));
        assertNull(
                HirTensorInfoInference.inferTensorInfo(
                        new HirExpr.If(c5, c5, c5, OBJ_META), Map.of()));
        assertNull(
                HirTensorInfoInference.inferTensorInfo(
                        new HirExpr.Block(List.of(), false, new String[0], List.of(), 0, OBJ_META),
                        Map.of()));

        // Exercise HirTensorLowerer on BIP085 fused ops directly (ADD_RMS_NORM_DIV, ADD_LAYER_NORM,
        // MATMUL_NT/TN/BIAS/SCALE, LOG_SOFTMAX, FLATTEN, EYE, FULL with 0/1/other)
        HirVar vX = varOf(60, "x", false);
        HirVar vR = varOf(61, "r", false);
        HirVar vW = varOf(62, "w", false);
        HirExpr xRead = new HirExpr.VarRead(vX, OBJ_META);
        HirExpr rRead = new HirExpr.VarRead(vR, OBJ_META);
        HirExpr wRead = new HirExpr.VarRead(vW, OBJ_META);
        Map<String, HirExpr> leaves = Map.of("x", xRead, "r", rRead, "w", wRead);
        EGraph.ExtractedDag xDag =
                new EGraph.ExtractedDag(
                        1,
                        ENode.opaqueWithLiteral(
                                "x", PrimitiveKind.NONE, TensorInfo.leaf("float", List.of(2, 3))),
                        List.of());
        EGraph.ExtractedDag rDag =
                new EGraph.ExtractedDag(
                        2,
                        ENode.opaqueWithLiteral(
                                "r", PrimitiveKind.NONE, TensorInfo.leaf("float", List.of(2, 3))),
                        List.of());
        EGraph.ExtractedDag wDag =
                new EGraph.ExtractedDag(
                        3,
                        ENode.opaqueWithLiteral(
                                "w", PrimitiveKind.NONE, TensorInfo.leaf("float", List.of(3))),
                        List.of());
        EGraph.ExtractedDag nullDag =
                new EGraph.ExtractedDag(4, ENode.constVal(null, PrimitiveKind.NONE), List.of());
        EGraph.ExtractedDag epsDag =
                new EGraph.ExtractedDag(5, ENode.constVal(1.0e-5f, PrimitiveKind.FLOAT), List.of());

        HirTensorLowerer low = newLowerer(leaves, Map.of(), 1, new int[] {200});
        assertNotNull(
                low.lowerStandalone(
                        new EGraph.ExtractedDag(
                                10,
                                ENode.tensor(
                                        ENode.Op.TENSOR_ADD_RMS_NORM_DIV,
                                        TensorInfo.norm(
                                                "float", List.of(2, 3), List.of(1), true, true),
                                        1,
                                        2,
                                        3,
                                        5),
                                List.of(xDag, rDag, wDag, epsDag)),
                        xRead));
        assertNotNull(
                low.lowerStandalone(
                        new EGraph.ExtractedDag(
                                11,
                                ENode.tensor(
                                        ENode.Op.TENSOR_ADD_LAYER_NORM,
                                        TensorInfo.norm(
                                                        "float",
                                                        List.of(2, 3),
                                                        List.of(1),
                                                        true,
                                                        false)
                                                .withExtra(Boolean.TRUE),
                                        1,
                                        2,
                                        4,
                                        4,
                                        5),
                                List.of(xDag, rDag, nullDag, nullDag, epsDag)),
                        xRead));
        assertNotNull(
                low.lowerStandalone(
                        new EGraph.ExtractedDag(
                                12,
                                ENode.tensor(
                                        ENode.Op.TENSOR_EYE,
                                        TensorInfo.factory("int", List.of(2, 2), true, null)),
                                List.of()),
                        xRead));
        assertNotNull(
                low.lowerStandalone(
                        new EGraph.ExtractedDag(
                                13,
                                ENode.tensor(
                                        ENode.Op.TENSOR_FULL,
                                        TensorInfo.factory("double", List.of(2, 2), true, 1.0d)),
                                List.of()),
                        xRead));
        assertNotNull(
                low.lowerStandalone(
                        new EGraph.ExtractedDag(
                                14,
                                ENode.tensor(
                                        ENode.Op.TENSOR_FULL,
                                        TensorInfo.factory("long", List.of(2), true, 0L)),
                                List.of()),
                        xRead));
        assertNotNull(
                low.lowerStandalone(
                        new EGraph.ExtractedDag(
                                15,
                                ENode.tensor(
                                        ENode.Op.TENSOR_FLATTEN,
                                        TensorInfo.view("float", List.of(6), List.of(0, 1)),
                                        1),
                                List.of(xDag)),
                        xRead));
        assertNotNull(
                low.lowerStandalone(
                        new EGraph.ExtractedDag(
                                16,
                                ENode.tensor(
                                        ENode.Op.TENSOR_CONTIGUOUS,
                                        TensorInfo.leaf("float", List.of(2, 3), true, true),
                                        1),
                                List.of(xDag)),
                        xRead));
    }

    private static HirTensorLowerer newLowerer(
            Map<String, HirExpr> leaves,
            Map<ENode, HirExpr.Intrinsic> origOps,
            int ownerMethodId,
            int[] nextVarId) {
        return new HirTensorLowerer(
                leaves,
                origOps,
                new HirDimBindingTable(new HirTensorFacts(null)),
                ownerMethodId,
                nextVarId);
    }

    @Test
    void dimBindingTableMaterializationAndPositivity() {
        HirDimBindingTable db = new HirDimBindingTable(new HirTensorFacts(null));
        org.babblelang.analysis.model.TensorShape.DimExpr d =
                new org.babblelang.analysis.model.TensorShape.DimExpr.Path(
                        new org.babblelang.analysis.model.TensorShape.DimRoot.This("C"),
                        List.of("D"));
        org.babblelang.analysis.model.TensorShape.DimExpr b =
                new org.babblelang.analysis.model.TensorShape.DimExpr.Path(
                        new org.babblelang.analysis.model.TensorShape.DimRoot.This("C"),
                        List.of("B"));
        HirVar dv = varOf(901, "d", false);
        HirVar bv = varOf(902, "b", false);
        ExprMeta posMeta =
                new ExprMeta(
                        org.babblelang.common.SourceSpan.UNKNOWN,
                        null,
                        PrimitiveKind.INT,
                        0,
                        null,
                        org.babblelang.analysis.model.EffectSet.EMPTY,
                        true,
                        false,
                        false,
                        false,
                        org.babblelang.analysis.model.IntBounds.of(1L, 100L),
                        true,
                        true,
                        false);
        HirExpr dRead = new HirExpr.VarRead(dv, posMeta);
        HirExpr bRead = new HirExpr.VarRead(bv, posMeta);
        db.observeRuntimeDim(d, dRead, null, Map.of());
        db.observeRuntimeDim(b, bRead, null, Map.of());

        assertTrue(db.isShapeNonEmpty(List.of(d, b)));
        assertFalse(db.isShapeNonEmpty(List.of()));
        assertNotNull(
                db.materializeDims(
                        List.of(
                                new org.babblelang.analysis.model.TensorShape.DimExpr.Add(d, b),
                                new org.babblelang.analysis.model.TensorShape.DimExpr.Sub(d, b),
                                new org.babblelang.analysis.model.TensorShape.DimExpr.Mul(d, b),
                                new org.babblelang.analysis.model.TensorShape.DimExpr.Div(d, b)),
                        1));
        assertNull(db.materializeDim(null, 1));
        assertNull(
                db.materializeDim(new org.babblelang.analysis.model.TensorShape.DimExpr.Dyn(), 1));
        assertEquals(d, db.inferDimFromRuntimeExpr(dRead, Map.of(), null));
    }
}
