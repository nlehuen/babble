package org.babblelang.opt.hir;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirPattern;
import org.junit.jupiter.api.Test;

/** Direct HIR-level unit tests for defensive guards in {@link HirEnumOpt} ({@code BIP056-D13}). */
class HirEnumOptTestCase {
    private static final ExprMeta OBJ_META = ExprMeta.of(1, PrimitiveKind.NONE);
    private static final ExprMeta BOOL_META = ExprMeta.of(1, PrimitiveKind.BOOL);
    private static final ExprMeta CHECKED_META = OBJ_META.withCheckedType("T1");
    private static final ExprMeta WIDENED_META =
            ExprMeta.of(1, PrimitiveKind.INT).withWideningRank(3);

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
                1,
                List.of());
    }

    @Test
    void defensiveGuardsReturnNullOrUnknown() {
        HirModule mod = emptyModule();
        HirExpr.EnumConstRef refA = new HirExpr.EnumConstRef(null, 1, "T_A", "A", "X", 0, OBJ_META);
        HirExpr.EnumConstRef refB = new HirExpr.EnumConstRef(null, 2, "T_B", "B", "Y", 0, OBJ_META);

        // checkedType guard on EnumOp and Binary
        HirExpr.Intrinsic checkedOp =
                HirExpr.Intrinsic.enumOp(
                        HirExpr.EnumOpKind.ORDINAL,
                        refA,
                        null,
                        "T_A",
                        "A",
                        PrimitiveKind.INT,
                        "I",
                        true,
                        CHECKED_META);
        assertNull(HirEnumOpt.tryFoldEnumOp(checkedOp, (HirIntrinsic.EnumOp) checkedOp.op(), mod));

        HirExpr.Binary checkedBin =
                new HirExpr.Binary(HirExpr.BinaryOp.EQ, refA, refA, "a", "a", CHECKED_META);
        assertNull(HirEnumOpt.tryFoldEnumBinary(checkedBin, mod));
        HirExpr.Binary widenedBin =
                new HirExpr.Binary(HirExpr.BinaryOp.EQ, refA, refA, "a", "a", WIDENED_META);
        assertNull(HirEnumOpt.tryFoldEnumBinary(widenedBin, mod));

        // Cross-enum typeId mismatches
        HirExpr.Binary crossEq =
                new HirExpr.Binary(HirExpr.BinaryOp.EQ, refA, refB, "a", "b", BOOL_META);
        assertNull(HirEnumOpt.tryFoldEnumBinary(crossEq, mod));
        HirExpr.Intrinsic crossCmp =
                HirExpr.Intrinsic.enumOp(
                        HirExpr.EnumOpKind.COMPARE_TO,
                        refA,
                        refB,
                        "T_A",
                        "A",
                        PrimitiveKind.INT,
                        "I",
                        true,
                        ExprMeta.of(1, PrimitiveKind.INT));
        assertNull(HirEnumOpt.tryFoldEnumOp(crossCmp, (HirIntrinsic.EnumOp) crossCmp.op(), mod));

        // Missing enum class in module (e.g. cross-module enum)
        HirExpr.Intrinsic valOp =
                HirExpr.Intrinsic.enumOp(
                        HirExpr.EnumOpKind.VALUE,
                        refA,
                        null,
                        "T_A",
                        "A",
                        PrimitiveKind.INT,
                        "I",
                        true,
                        ExprMeta.of(1, PrimitiveKind.INT));
        assertNull(HirEnumOpt.tryFoldEnumOp(valOp, (HirIntrinsic.EnumOp) valOp.op(), mod));
        HirExpr.Intrinsic valOfOp =
                HirExpr.Intrinsic.enumOp(
                        HirExpr.EnumOpKind.VALUE_OF,
                        new HirExpr.Const("cls", OBJ_META),
                        new HirExpr.Const(123, ExprMeta.of(1, PrimitiveKind.INT)),
                        "T_A",
                        "A",
                        PrimitiveKind.NONE,
                        "Ljava/lang/Object;",
                        true,
                        OBJ_META);
        assertNull(HirEnumOpt.tryFoldEnumOp(valOfOp, (HirIntrinsic.EnumOp) valOfOp.op(), mod));

        // Cross-enum VALUE binary ops and checked VALUE ops
        HirExpr.Intrinsic valOpB =
                HirExpr.Intrinsic.enumOp(
                        HirExpr.EnumOpKind.VALUE,
                        refB,
                        null,
                        "T_B",
                        "B",
                        PrimitiveKind.INT,
                        "I",
                        true,
                        ExprMeta.of(1, PrimitiveKind.INT));
        assertNull(
                HirEnumOpt.tryFoldEnumBinary(
                        new HirExpr.Binary(HirExpr.BinaryOp.EQ, valOp, valOpB, "a", "b", BOOL_META),
                        mod));
        assertNull(
                HirEnumOpt.tryFoldEnumBinary(
                        new HirExpr.Binary(HirExpr.BinaryOp.LT, valOp, valOp, "a", "a", BOOL_META),
                        mod));

        // Non-enum RangeTest and cross-enum Relational in tryFoldEnumMatch
        HirPattern.RangeTest nonEnumRange =
                new HirPattern.RangeTest(
                        new HirExpr.Const(0, ExprMeta.of(1, PrimitiveKind.INT)),
                        new HirExpr.Const(5, ExprMeta.of(1, PrimitiveKind.INT)),
                        null,
                        true,
                        PrimitiveKind.INT,
                        false,
                        null,
                        1);
        HirPattern.Relational crossRel =
                new HirPattern.Relational(HirExpr.BinaryOp.LT, refB, PrimitiveKind.NONE, 1);
        HirPattern.Or unknownThenYes =
                new HirPattern.Or(
                        List.of(crossRel, new HirPattern.BabbleEnumConst("T_A", "A", "X", 0, 1)),
                        1);
        HirPattern.Or unknownOnly = new HirPattern.Or(List.of(crossRel), 1);
        HirExpr.Match m =
                new HirExpr.Match(
                        refA,
                        null,
                        List.of(
                                new HirExpr.MatchArm(
                                        nonEnumRange,
                                        List.of(),
                                        null,
                                        new HirExpr.Const(1, ExprMeta.of(1, PrimitiveKind.INT)),
                                        -1,
                                        1),
                                new HirExpr.MatchArm(
                                        unknownThenYes,
                                        List.of(),
                                        null,
                                        new HirExpr.Const(2, ExprMeta.of(1, PrimitiveKind.INT)),
                                        -1,
                                        1),
                                new HirExpr.MatchArm(
                                        unknownOnly,
                                        List.of(),
                                        null,
                                        new HirExpr.Const(3, ExprMeta.of(1, PrimitiveKind.INT)),
                                        -1,
                                        1)),
                        null,
                        false,
                        ExprMeta.of(1, PrimitiveKind.INT));
        assertNull(HirEnumOpt.tryFoldEnumMatch(refA, m, mod));
    }
}
