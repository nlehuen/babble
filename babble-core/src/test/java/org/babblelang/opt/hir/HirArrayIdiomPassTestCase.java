package org.babblelang.opt.hir;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.LoweringTargets.ArrayOpKind;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirArrayElementType;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirExpr.BinaryOp;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.PassContext;
import org.junit.jupiter.api.Test;

/**
 * Direct HIR-level unit tests for defensive guards and Babble-unreachable IR shapes in {@link
 * HirArrayIdiomPass} and {@link HirLittleEndianFusion} ({@code BIP064-I4}).
 */
class HirArrayIdiomPassTestCase {
    private static final ExprMeta INT_META = ExprMeta.of(1, PrimitiveKind.INT);
    private static final ExprMeta LONG_META = ExprMeta.of(1, PrimitiveKind.LONG);
    private static final ExprMeta SHORT_META = ExprMeta.of(1, PrimitiveKind.SHORT);
    private static final ExprMeta BYTE_META = ExprMeta.of(1, PrimitiveKind.BYTE);
    private static final ExprMeta BOOL_META = ExprMeta.of(1, PrimitiveKind.BOOL);
    private static final ExprMeta OBJ_META = ExprMeta.of(1, PrimitiveKind.NONE).withNonNull(true);
    private static final ExprMeta CHECKED_INT = INT_META.withCheckedType("T1");
    private static final ExprMeta WIDENED_INT = INT_META.withWideningRank(3);

    private static HirModule moduleWithTopLevel(List<HirExpr> stmts) {
        return new HirModule(
                "test.ba",
                "test",
                0,
                new String[0],
                new String[0],
                new boolean[0],
                stmts,
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                100,
                1,
                List.of());
    }

    private static HirVar localVar(int id, String name, PrimitiveKind kind, boolean cell) {
        return new HirVar(
                id, name, VariableKind.DEFINITION, 0, kind, cell, true, false, true, true);
    }

    private static HirExpr.Intrinsic byteGet(HirExpr recv, HirExpr idx, boolean inBounds) {
        return HirExpr.Intrinsic.arrayOp(
                ArrayOpKind.GET,
                recv,
                "b",
                PrimitiveKind.BYTE,
                HirArrayElementType.from(PrimitiveKind.BYTE, null, false, 0, byte.class),
                byte[].class,
                byte.class,
                List.of(idx),
                inBounds,
                BYTE_META);
    }

    private static HirExpr.Intrinsic byteSet(HirExpr recv, HirExpr idx, HirExpr val) {
        return HirExpr.Intrinsic.arrayOp(
                ArrayOpKind.SET,
                recv,
                "b",
                PrimitiveKind.BYTE,
                HirArrayElementType.from(PrimitiveKind.BYTE, null, false, 0, byte.class),
                byte[].class,
                byte.class,
                List.of(idx, val),
                false,
                OBJ_META);
    }

    @Test
    void transparentUnwrapAndScalarHelperGuards() {
        HirVar v = localVar(1, "x", PrimitiveKind.INT, false);
        HirExpr.VarRead vr = new HirExpr.VarRead(v, INT_META);
        HirExpr wrapped =
                new HirExpr.Block(
                        List.of(
                                HirExpr.Annotation.narrow(
                                        HirExpr.Annotation.move(
                                                v,
                                                HirExpr.Annotation.freeze(vr, INT_META),
                                                INT_META),
                                        HirExpr.NarrowKind.NON_NULL,
                                        1,
                                        null,
                                        INT_META)),
                        false,
                        new String[0],
                        List.of(),
                        -1,
                        INT_META);
        assertSame(vr, HirArrayIdiomPass.unwrapTransparent(wrapped));
        assertNull(HirArrayIdiomPass.unwrapTransparent(null));
        assertTrue(HirArrayIdiomPass.isVarReadOf(wrapped, 1));
        assertFalse(HirArrayIdiomPass.isVarReadOf(wrapped, 2));

        assertFalse(HirArrayIdiomPass.isIntConst(new HirExpr.Const("s", OBJ_META), 0));
        assertFalse(HirArrayIdiomPass.isLongConst(new HirExpr.Const(0, INT_META), 0L));
        assertNull(
                HirArrayIdiomPass.extractConstLong(
                        new HirExpr.Const(1.5, ExprMeta.of(1, PrimitiveKind.DOUBLE))));

        // Division / modulo purity guards
        HirExpr c0 = new HirExpr.Const(0, INT_META);
        HirExpr c2 = new HirExpr.Const(2, INT_META);
        assertFalse(
                HirArrayIdiomPass.isPureNothrowScalarBinary(
                        new HirExpr.Binary(BinaryOp.DIV, vr, c0, "x", "0", INT_META)));
        assertTrue(
                HirArrayIdiomPass.isPureNothrowScalarBinary(
                        new HirExpr.Binary(BinaryOp.MOD, vr, c2, "x", "2", INT_META)));
        assertTrue(
                HirArrayIdiomPass.isPureNothrowScalarBinary(
                        new HirExpr.Binary(
                                BinaryOp.DIV,
                                new HirExpr.Const(1.0, ExprMeta.of(1, PrimitiveKind.DOUBLE)),
                                new HirExpr.Const(0.0, ExprMeta.of(1, PrimitiveKind.DOUBLE)),
                                "1",
                                "0",
                                ExprMeta.of(1, PrimitiveKind.DOUBLE))));
        assertFalse(
                HirArrayIdiomPass.isPureNothrowScalarBinary(
                        new HirExpr.Binary(BinaryOp.ADD, vr, vr, "x", "x", OBJ_META)));

        // Liveness checks across ClassExpr, InterfaceExpr, Def, null
        assertFalse(HirArrayIdiomPass.isVarReferencedInExpr(1, null));
        assertTrue(
                HirArrayIdiomPass.isVarReferencedInExpr(
                        1,
                        new HirExpr.Def(
                                "x",
                                new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1),
                                v,
                                c0,
                                INT_META)));
        assertTrue(
                HirArrayIdiomPass.isVarReferencedInExpr(
                        1, new HirExpr.ClassExpr(10, List.of(v), OBJ_META)));
        assertFalse(
                HirArrayIdiomPass.isVarReferencedInExpr(
                        2, new HirExpr.ClassExpr(10, List.of(v), OBJ_META)));
        assertTrue(
                HirArrayIdiomPass.isVarReferencedInExpr(
                        1, new HirExpr.InterfaceExpr(11, List.of(v), OBJ_META)));
        assertFalse(
                HirArrayIdiomPass.isVarReferencedInExpr(
                        2, new HirExpr.InterfaceExpr(11, List.of(v), OBJ_META)));
    }

    @Test
    void littleEndianReadAndStoreDefensiveGuards() {
        HirVar bufVar = localVar(1, "b", PrimitiveKind.NONE, false);
        HirVar cellBuf = localVar(2, "cb", PrimitiveKind.NONE, true);
        HirExpr.VarRead buf = new HirExpr.VarRead(bufVar, OBJ_META);
        HirExpr.VarRead cellRead = new HirExpr.VarRead(cellBuf, OBJ_META);

        // checked / widened / non-integral binary rejected immediately
        HirExpr c0 = new HirExpr.Const(0, INT_META);
        HirExpr c1 = new HirExpr.Const(1, INT_META);
        assertNull(
                HirLittleEndianFusion.tryFuseLittleEndianRead(
                        new HirExpr.Binary(BinaryOp.BIT_OR, c0, c1, "0", "1", CHECKED_INT),
                        Map.of()));
        assertNull(
                HirLittleEndianFusion.tryFuseLittleEndianRead(
                        new HirExpr.Binary(BinaryOp.BIT_OR, c0, c1, "0", "1", WIDENED_INT),
                        Map.of()));
        assertNull(
                HirLittleEndianFusion.tryFuseLittleEndianRead(
                        new HirExpr.Binary(BinaryOp.BIT_OR, c0, c1, "0", "1", OBJ_META), Map.of()));

        // Short value stored into 2-byte LE store promotes to ProvenConvert[INT]
        HirVar shortValVar = localVar(3, "sv", PrimitiveKind.SHORT, false);
        HirExpr.VarRead sv = new HirExpr.VarRead(shortValVar, SHORT_META);
        HirExpr lane0 = HirExpr.Coerce.provenConvert(sv, PrimitiveKind.BYTE, BYTE_META);
        HirExpr lane1 =
                HirExpr.Coerce.provenConvert(
                        new HirExpr.Binary(
                                BinaryOp.USHR,
                                sv,
                                new HirExpr.Const(8, INT_META),
                                "sv",
                                "8",
                                INT_META),
                        PrimitiveKind.BYTE,
                        BYTE_META);
        // Wait: USHR on short has INT kind in Babble; test short variable masked directly:
        HirExpr shortShift =
                HirExpr.Coerce.provenConvert(
                        new HirExpr.Binary(
                                BinaryOp.SHR,
                                HirExpr.Coerce.provenConvert(sv, PrimitiveKind.INT, INT_META),
                                new HirExpr.Const(8, INT_META),
                                "sv",
                                "8",
                                INT_META),
                        PrimitiveKind.BYTE,
                        BYTE_META);
        assertNull(
                HirLittleEndianFusion.tryFuseLittleEndianStores(
                        List.of(byteSet(cellRead, c0, lane0), byteSet(cellRead, c1, shortShift)),
                        0,
                        2,
                        Map.of()));
        // Negative constant offset rejected
        HirExpr negIdx = new HirExpr.Const(-1, INT_META);
        assertNull(
                HirLittleEndianFusion.tryFuseLittleEndianStores(
                        List.of(byteSet(buf, negIdx, lane0), byteSet(buf, c0, lane1)),
                        0,
                        2,
                        Map.of()));

        // Descending U16 pair order fuses ONLY when allInBounds == true
        HirExpr.Intrinsic u16LoIn =
                HirExpr.Intrinsic.arrayOp(
                        ArrayOpKind.GET_U16_LE,
                        buf,
                        "b",
                        PrimitiveKind.BYTE,
                        HirArrayElementType.from(PrimitiveKind.BYTE, null, false, 0, byte.class),
                        byte[].class,
                        byte.class,
                        List.of(c0),
                        true,
                        INT_META);
        HirExpr.Intrinsic u16HiIn =
                HirExpr.Intrinsic.arrayOp(
                        ArrayOpKind.GET_U16_LE,
                        buf,
                        "b",
                        PrimitiveKind.BYTE,
                        HirArrayElementType.from(PrimitiveKind.BYTE, null, false, 0, byte.class),
                        byte[].class,
                        byte.class,
                        List.of(new HirExpr.Const(2, INT_META)),
                        true,
                        INT_META);
        HirExpr shiftedHiIn =
                new HirExpr.Binary(
                        BinaryOp.SHL,
                        u16HiIn,
                        new HirExpr.Const(16, INT_META),
                        "hi",
                        "16",
                        INT_META);
        HirExpr.Binary revInBounds =
                new HirExpr.Binary(BinaryOp.BIT_OR, shiftedHiIn, u16LoIn, "hi", "lo", INT_META);
        HirExpr fusedRev = HirLittleEndianFusion.tryFuseLittleEndianRead(revInBounds, Map.of());
        assertNotNull(fusedRev);
        assertEquals(
                ArrayOpKind.GET_I32_LE,
                ((HirIntrinsic.ArrayOp) ((HirExpr.Intrinsic) fusedRev).op()).kind());

        HirExpr.Binary revUnchecked =
                new HirExpr.Binary(
                        BinaryOp.BIT_OR,
                        new HirExpr.Binary(
                                BinaryOp.SHL,
                                u16HiIn.withOp(
                                        ((HirIntrinsic.ArrayOp) u16HiIn.op()).withInBounds(false)),
                                new HirExpr.Const(16, INT_META),
                                "hi",
                                "16",
                                INT_META),
                        u16LoIn.withOp(((HirIntrinsic.ArrayOp) u16LoIn.op()).withInBounds(false)),
                        "hi",
                        "lo",
                        INT_META);
        assertNull(HirLittleEndianFusion.tryFuseLittleEndianRead(revUnchecked, Map.of()));

        // Direct 8-lane descending 64-bit read fuses when inBounds == true, rejects when false
        HirExpr rev64In = null;
        HirExpr rev64Out = null;
        for (int k = 7; k >= 0; k--) {
            HirExpr gIn =
                    HirExpr.Coerce.provenConvert(
                            byteGet(buf, new HirExpr.Const(k, INT_META), true),
                            PrimitiveKind.LONG,
                            LONG_META);
            HirExpr gOut =
                    HirExpr.Coerce.provenConvert(
                            byteGet(buf, new HirExpr.Const(k, INT_META), false),
                            PrimitiveKind.LONG,
                            LONG_META);
            HirExpr tIn =
                    k == 7
                            ? new HirExpr.Binary(
                                    BinaryOp.SHL,
                                    gIn,
                                    new HirExpr.Const(56, INT_META),
                                    "g",
                                    "56",
                                    LONG_META)
                            : addShift(
                                    new HirExpr.Binary(
                                            BinaryOp.BIT_AND,
                                            gIn,
                                            new HirExpr.Const(255L, LONG_META),
                                            "g",
                                            "255",
                                            LONG_META),
                                    k * 8);
            HirExpr tOut =
                    k == 7
                            ? new HirExpr.Binary(
                                    BinaryOp.SHL,
                                    gOut,
                                    new HirExpr.Const(56, INT_META),
                                    "g",
                                    "56",
                                    LONG_META)
                            : addShift(
                                    new HirExpr.Binary(
                                            BinaryOp.BIT_AND,
                                            gOut,
                                            new HirExpr.Const(255L, LONG_META),
                                            "g",
                                            "255",
                                            LONG_META),
                                    k * 8);
            rev64In =
                    rev64In == null
                            ? tIn
                            : new HirExpr.Binary(
                                    BinaryOp.BIT_OR, rev64In, tIn, "a", "b", LONG_META);
            rev64Out =
                    rev64Out == null
                            ? tOut
                            : new HirExpr.Binary(
                                    BinaryOp.BIT_OR, rev64Out, tOut, "a", "b", LONG_META);
        }
        assertNotNull(
                HirLittleEndianFusion.tryFuseLittleEndianRead((HirExpr.Binary) rev64In, Map.of()));
        assertNull(
                HirLittleEndianFusion.tryFuseLittleEndianRead((HirExpr.Binary) rev64Out, Map.of()));
    }

    private static HirExpr addShift(HirExpr masked, int bits) {
        if (bits == 0) {
            return masked;
        }
        return new HirExpr.Binary(
                BinaryOp.SHL,
                masked,
                new HirExpr.Const(bits, INT_META),
                "m",
                Integer.toString(bits),
                LONG_META);
    }

    @Test
    void passUnchangedAndWhileCommutedIncrementAndCheckedBailouts() {
        HirArrayIdiomPass pass = new HirArrayIdiomPass();
        assertEquals("HirArrayIdiom", pass.name());
        HirModule empty = moduleWithTopLevel(List.of());
        assertEquals(0, pass.run(empty, PassContext.of(2, false, null)).rewrites());

        // Counted while loop with commuted `i = 1 + i` and `1 + i` offset fuses to FILL
        HirVar arrVar = localVar(1, "a", PrimitiveKind.NONE, false);
        HirVar idxVar = localVar(2, "i", PrimitiveKind.INT, false);
        HirExpr.VarRead arrRead = new HirExpr.VarRead(arrVar, OBJ_META);
        HirExpr.VarRead idxRead = new HirExpr.VarRead(idxVar, INT_META);
        HirExpr init =
                new HirExpr.Def(
                        "i",
                        new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1),
                        idxVar,
                        new HirExpr.Const(0, INT_META),
                        INT_META);
        HirExpr plusOneOffset =
                new HirExpr.Binary(
                        BinaryOp.ADD, new HirExpr.Const(1, INT_META), idxRead, "1", "i", INT_META);
        HirExpr setStmt = byteSet(arrRead, plusOneOffset, new HirExpr.Const((byte) 7, BYTE_META));
        HirExpr incStmt =
                new HirExpr.VarAssign(idxVar, null, plusOneOffset, "i", "1 + i", INT_META);
        HirExpr.While loop =
                new HirExpr.While(
                        new HirExpr.Binary(
                                BinaryOp.LT,
                                idxRead,
                                new HirExpr.Const(4, INT_META),
                                "i",
                                "4",
                                BOOL_META),
                        new HirExpr.Block(
                                List.of(setStmt, incStmt),
                                false,
                                new String[0],
                                List.of(),
                                -1,
                                OBJ_META),
                        OBJ_META);
        // Wrap in a single-result Block so block-unwrapping of single ArrayOp is exercised too
        HirExpr outerBlock =
                new HirExpr.Block(
                        List.of(init, loop), false, new String[0], List.of(), -1, OBJ_META);
        var res =
                pass.run(
                        moduleWithTopLevel(List.of(outerBlock, new HirExpr.Const(0, INT_META))),
                        PassContext.of(2, false, null));
        assertTrue(res.rewrites() > 0);
        assertInstanceOf(HirExpr.Intrinsic.class, res.module().topLevelStatements().get(0));
        assertEquals(
                ArrayOpKind.FILL,
                ((HirIntrinsic.ArrayOp)
                                ((HirExpr.Intrinsic) res.module().topLevelStatements().get(0)).op())
                        .kind());

        // Checked while / init bailouts remain unchanged
        HirExpr checkedInit =
                new HirExpr.Def(
                        "i",
                        new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1),
                        idxVar,
                        new HirExpr.Const(0, INT_META),
                        CHECKED_INT);
        assertEquals(
                0,
                pass.run(
                                moduleWithTopLevel(List.of(checkedInit, loop)),
                                PassContext.of(2, false, null))
                        .rewrites());
    }
}
