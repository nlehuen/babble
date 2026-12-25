package org.babblelang.opt.hir;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.ModuleDescriptor;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorCallPlan.OpKind;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirEffectAnalysis;
import org.junit.jupiter.api.Test;

/**
 * Direct HIR-level unit tests for {@link ModuleConstFolder} and {@link HirTensorLicmHelper}
 * defensive guards and {@code -O2}-gated/edge branches ({@code BIP076-I1}, {@code BIP076-I4}).
 */
class ModuleConstFolderAndTensorLicmTestCase {
    private static final ExprMeta OBJ_META = ExprMeta.of(1, PrimitiveKind.NONE);
    private static final ExprMeta INT_META = ExprMeta.of(1, PrimitiveKind.INT, true, false);
    private static final ExprMeta FLOAT_META = ExprMeta.of(1, PrimitiveKind.FLOAT, true, false);
    private static final ExprMeta CHECKED_OBJ = OBJ_META.withCheckedType("T1");
    private static final ExprMeta WIDENED_OBJ = OBJ_META.withWideningRank(2);
    private static final LoweringTargets.DefTarget LEX_DEF =
            new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1);

    private static LoweringTargets.ModuleExportTarget exportTarget(boolean defInit, Object val) {
        return new LoweringTargets.ModuleExportTarget(0, "m", "m", "K", defInit, val);
    }

    private static HirModule moduleWith(
            String[] topNames,
            boolean[] topFinals,
            List<HirExpr> topStmts,
            Map<String, String> allClassJvmNames) {
        return new HirModule(
                "test.ba",
                "test",
                0,
                new String[0],
                topNames,
                topFinals,
                topStmts,
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                allClassJvmNames,
                Map.of(),
                Map.of(),
                Map.of(),
                0,
                10,
                List.of());
    }

    @Test
    void moduleConstFolderTrustedPrefixesAndExportGetBranches() {
        assertFalse(ModuleConstFolder.isTrustedJavaPackagePrefix(null));
        assertTrue(ModuleConstFolder.isTrustedJavaPackagePrefix("java"));
        assertTrue(ModuleConstFolder.isTrustedJavaPackagePrefix("java.lang"));
        assertTrue(ModuleConstFolder.isTrustedJavaPackagePrefix("javax"));
        assertTrue(ModuleConstFolder.isTrustedJavaPackagePrefix("javax.crypto"));
        assertTrue(ModuleConstFolder.isTrustedJavaPackagePrefix("org.babblelang.runtime"));
        assertTrue(ModuleConstFolder.isTrustedJavaPackagePrefix("org.babblelang.runtime.jvm"));
        assertFalse(ModuleConstFolder.isTrustedJavaPackagePrefix("com.example"));

        HirModule mod = moduleWith(new String[0], new boolean[0], List.of(), Map.of());
        HirExpr recv = new HirExpr.NameRead("m", true, true, OBJ_META);

        // Null sentinel: blocked at -O1, widened, or non-NONE kind; folded at -O2
        var nullTarget = exportTarget(true, ModuleDescriptor.ExportedNullConstant.INSTANCE);
        assertNull(
                ModuleConstFolder.tryFoldModuleExportGet(
                        HirExpr.FieldGet.moduleExport(recv, nullTarget, OBJ_META), mod, 1));
        assertNull(
                ModuleConstFolder.tryFoldModuleExportGet(
                        HirExpr.FieldGet.moduleExport(recv, nullTarget, WIDENED_OBJ), mod, 2));
        assertNull(
                ModuleConstFolder.tryFoldModuleExportGet(
                        HirExpr.FieldGet.moduleExport(recv, nullTarget, INT_META), mod, 2));
        assertInstanceOf(
                HirExpr.Const.class,
                ModuleConstFolder.tryFoldModuleExportGet(
                        HirExpr.FieldGet.moduleExport(recv, nullTarget, OBJ_META), mod, 2));

        // Enum constant: blocked at -O1, widened, or non-NONE kind; folded at -O2
        var enumConst =
                new ModuleDescriptor.ExportedEnumConstant("T_C", "Color", "pkg/Color", "RED", 0);
        var enumTarget = exportTarget(true, enumConst);
        assertNull(
                ModuleConstFolder.tryFoldModuleExportGet(
                        HirExpr.FieldGet.moduleExport(recv, enumTarget, OBJ_META), mod, 1));
        assertNull(
                ModuleConstFolder.tryFoldModuleExportGet(
                        HirExpr.FieldGet.moduleExport(recv, enumTarget, WIDENED_OBJ), mod, 2));
        assertNull(
                ModuleConstFolder.tryFoldModuleExportGet(
                        HirExpr.FieldGet.moduleExport(recv, enumTarget, INT_META), mod, 2));
        assertInstanceOf(
                HirExpr.EnumConstRef.class,
                ModuleConstFolder.tryFoldModuleExportGet(
                        HirExpr.FieldGet.moduleExport(recv, enumTarget, OBJ_META), mod, 2));

        // String constant: folded normally; rejected when too long, widened, or primitive kind
        var okStr = exportTarget(true, "hi");
        assertInstanceOf(
                HirExpr.Const.class,
                ModuleConstFolder.tryFoldModuleExportGet(
                        HirExpr.FieldGet.moduleExport(recv, okStr, OBJ_META), mod, 1));
        assertNull(
                ModuleConstFolder.tryFoldModuleExportGet(
                        HirExpr.FieldGet.moduleExport(recv, okStr, WIDENED_OBJ), mod, 1));
        assertNull(
                ModuleConstFolder.tryFoldModuleExportGet(
                        HirExpr.FieldGet.moduleExport(recv, okStr, INT_META), mod, 1));
        var longStr = exportTarget(true, "x".repeat(5000));
        assertNull(
                ModuleConstFolder.tryFoldModuleExportGet(
                        HirExpr.FieldGet.moduleExport(recv, longStr, OBJ_META), mod, 1));

        // Guard branches: null value, uninitialized, checkedType, kind mismatch, unknown object
        assertNull(
                ModuleConstFolder.tryFoldModuleExportGet(
                        HirExpr.FieldGet.moduleExport(recv, exportTarget(true, null), OBJ_META),
                        mod,
                        2));
        assertNull(
                ModuleConstFolder.tryFoldModuleExportGet(
                        HirExpr.FieldGet.moduleExport(recv, exportTarget(false, 7), INT_META),
                        mod,
                        2));
        assertNull(
                ModuleConstFolder.tryFoldModuleExportGet(
                        HirExpr.FieldGet.moduleExport(recv, exportTarget(true, 7), CHECKED_OBJ),
                        mod,
                        2));
        assertNull(
                ModuleConstFolder.tryFoldModuleExportGet(
                        HirExpr.FieldGet.moduleExport(recv, exportTarget(true, 7), FLOAT_META),
                        mod,
                        2));
        assertNull(
                ModuleConstFolder.tryFoldModuleExportGet(
                        HirExpr.FieldGet.moduleExport(
                                recv, exportTarget(true, new Object()), OBJ_META),
                        mod,
                        2));
    }

    @Test
    void moduleConstFolderLocalDefsAndEnumCollectionGuards() {
        HirExpr.EnumConstRef extEnum =
                new HirExpr.EnumConstRef(null, -1, "pkg/E", "T_E", "E", "A", 0, OBJ_META);
        HirExpr.EnumConstRef mapEnum =
                new HirExpr.EnumConstRef(null, -1, null, "T_M", "M", "B", 1, OBJ_META);
        HirExpr.EnumConstRef badEnumNoId =
                new HirExpr.EnumConstRef(null, -1, "pkg/E", null, "E", "A", 0, OBJ_META);
        HirExpr.EnumConstRef badEnumMissingCls =
                new HirExpr.EnumConstRef(null, 99, null, "T_X", "X", "C", 0, OBJ_META);
        HirExpr.EnumConstRef badEnumNoJvm =
                new HirExpr.EnumConstRef(null, -1, null, "T_NONE", "N", "D", 0, OBJ_META);

        List<HirExpr> stmts =
                List.of(
                        new HirExpr.Def(
                                "K_NULL",
                                LEX_DEF,
                                null,
                                new HirExpr.Const(null, OBJ_META),
                                OBJ_META),
                        new HirExpr.Def(
                                "K_STR",
                                LEX_DEF,
                                null,
                                new HirExpr.Const("abc", OBJ_META),
                                OBJ_META),
                        new HirExpr.Def(
                                "K_LONGSTR",
                                LEX_DEF,
                                null,
                                new HirExpr.Const("z".repeat(5000), OBJ_META),
                                OBJ_META),
                        new HirExpr.Def("K_EXT_E", LEX_DEF, null, extEnum, OBJ_META),
                        new HirExpr.Def("K_MAP_E", LEX_DEF, null, mapEnum, OBJ_META),
                        new HirExpr.Def("K_BAD1", LEX_DEF, null, badEnumNoId, OBJ_META),
                        new HirExpr.Def("K_BAD2", LEX_DEF, null, badEnumMissingCls, OBJ_META),
                        new HirExpr.Def("K_BAD3", LEX_DEF, null, badEnumNoJvm, OBJ_META),
                        new HirExpr.Def(
                                "K_INT", LEX_DEF, null, new HirExpr.Const(42, INT_META), INT_META));
        String[] names = {
            "K_NULL",
            "K_STR",
            "K_LONGSTR",
            "K_EXT_E",
            "K_MAP_E",
            "K_BAD1",
            "K_BAD2",
            "K_BAD3",
            "K_INT"
        };
        boolean[] finals = {true, true, true, true, true, true, true, true, true};
        HirModule mod = moduleWith(names, finals, stmts, Map.of("T_M", "pkg/M"));

        Map<String, Object> topDefs = ModuleConstFolder.collectTopLevelConstDefs(mod, stmts);
        assertEquals(ModuleDescriptor.ExportedNullConstant.INSTANCE, topDefs.get("K_NULL"));
        assertEquals("abc", topDefs.get("K_STR"));
        assertNull(topDefs.get("K_LONGSTR"));
        assertInstanceOf(ModuleDescriptor.ExportedEnumConstant.class, topDefs.get("K_EXT_E"));
        assertInstanceOf(ModuleDescriptor.ExportedEnumConstant.class, topDefs.get("K_MAP_E"));
        assertNull(topDefs.get("K_BAD1"));
        assertNull(topDefs.get("K_BAD2"));
        assertNull(topDefs.get("K_BAD3"));

        ModuleConstFolder.LocalConstScope scope = ModuleConstFolder.collectLocalConstScope(mod);
        ModuleConstFolder.LocalConstScope fnScope = scope.forBody(1, 1);
        assertNull(
                ModuleConstFolder.tryFoldLocalNameRead(
                        new HirExpr.NameRead("K_NULL", true, true, WIDENED_OBJ), fnScope, mod));
        assertNull(
                ModuleConstFolder.tryFoldLocalNameRead(
                        new HirExpr.NameRead("K_EXT_E", true, true, WIDENED_OBJ), fnScope, mod));
        assertNull(
                ModuleConstFolder.tryFoldLocalNameRead(
                        new HirExpr.NameRead("K_STR", true, true, WIDENED_OBJ), fnScope, mod));
        assertNull(
                ModuleConstFolder.tryFoldLocalNameRead(
                        new HirExpr.NameRead("K_INT", false, true, INT_META), fnScope, mod));
        assertNull(
                ModuleConstFolder.tryFoldLocalNameRead(
                        new HirExpr.NameRead("K_INT", true, true, CHECKED_OBJ), fnScope, mod));
        assertNull(
                ModuleConstFolder.tryFoldLocalNameRead(
                        new HirExpr.NameRead("K_INT", true, true, FLOAT_META), fnScope, mod));
        assertInstanceOf(
                HirExpr.EnumConstRef.class,
                ModuleConstFolder.tryFoldLocalNameRead(
                        new HirExpr.NameRead("K_EXT_E", true, true, OBJ_META), fnScope, mod));
    }

    @Test
    void tensorLicmHelperReuseBarrierAndLoopGuards() {
        HirVar tVar =
                new HirVar(
                        1,
                        "t",
                        VariableKind.PARAMETER,
                        1,
                        PrimitiveKind.NONE,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false);
        HirVar iVar =
                new HirVar(
                        2,
                        "i",
                        VariableKind.DEFINITION,
                        1,
                        PrimitiveKind.INT,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false);
        HirVar capLoopVar =
                new HirVar(
                        3,
                        "j",
                        VariableKind.DEFINITION,
                        1,
                        PrimitiveKind.INT,
                        true,
                        false,
                        false,
                        false,
                        false,
                        false);
        HirModule mod = moduleWith(new String[0], new boolean[0], List.of(), Map.of());
        HirEffectAnalysis fx = HirEffectAnalysis.forModule(mod);
        HirTensorLicmHelper.FunctionTensorContext fnCtx =
                HirTensorLicmHelper.FunctionTensorContext.analyze(null);

        TensorCallPlan getPlan =
                new TensorCallPlan(
                        OpKind.OP_GET,
                        null,
                        "float",
                        null,
                        new TensorShape(
                                List.of(
                                        new TensorShape.ShapeItem.Axis(
                                                null, new TensorShape.DimExpr.Dyn()))),
                        null,
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false);
        HirExpr tRead = new HirExpr.VarRead(tVar, OBJ_META);
        HirExpr iRead = new HirExpr.VarRead(iVar, INT_META);
        HirExpr getOp =
                HirExpr.Intrinsic.tensorOp(
                        getPlan, tRead, List.of(), List.of(iRead), false, FLOAT_META);

        // Reuse barrier via TensorOp(reuseFirstUnique=true) mentioning t blocks hoisting
        TensorCallPlan unaryPlan = TensorCallPlan.simple(OpKind.OP_UNARY, "float", false);
        HirExpr reuseOp =
                HirExpr.Intrinsic.tensorOp(unaryPlan, tRead, List.of(), List.of(), true, OBJ_META);
        HirExpr.CountedRangeLoop cr =
                new HirExpr.CountedRangeLoop(
                        new HirExpr.Const(0, INT_META),
                        new HirExpr.Const(4, INT_META),
                        null,
                        false,
                        false,
                        PrimitiveKind.INT);
        HirExpr.For forWithReuse =
                new HirExpr.For(
                        null,
                        null,
                        iVar,
                        List.of(),
                        List.of(reuseOp, getOp),
                        -1,
                        null,
                        cr,
                        OBJ_META);
        List<HirExpr> hoisted = new ArrayList<>();
        List<HirVar> hoistedVars = new ArrayList<>();
        int[] nextId = {10};
        List<HirExpr> resReuse =
                HirTensorLicmHelper.hoistContiguousTensorGets(
                        forWithReuse,
                        forWithReuse.body(),
                        List.of(),
                        fnCtx,
                        Set.of(iVar.id()),
                        List.of(),
                        Set.of(),
                        Set.of(),
                        1,
                        mod,
                        fx,
                        nextId,
                        hoistedVars,
                        hoisted);
        assertSame(forWithReuse.body(), resReuse);
        assertTrue(hoisted.isEmpty());

        // Reuse barrier via TensorFusedKernel(reuseFirstUnique=true) mentioning t blocks hoisting
        HirExpr reuseFused =
                new HirExpr.TensorFusedKernel(
                        "float",
                        List.of(new HirExpr.FusedTensorStep("ABS", 0, -1, true)),
                        List.of(tRead),
                        true,
                        OBJ_META);
        HirExpr.For forWithFusedReuse =
                new HirExpr.For(
                        null,
                        null,
                        iVar,
                        List.of(),
                        List.of(reuseFused, getOp),
                        -1,
                        null,
                        cr,
                        OBJ_META);
        List<HirExpr> resFused =
                HirTensorLicmHelper.hoistContiguousTensorGets(
                        forWithFusedReuse,
                        forWithFusedReuse.body(),
                        List.of(),
                        fnCtx,
                        Set.of(iVar.id()),
                        List.of(),
                        Set.of(),
                        Set.of(),
                        1,
                        mod,
                        fx,
                        nextId,
                        hoistedVars,
                        hoisted);
        assertSame(forWithFusedReuse.body(), resFused);

        // Captured loop var prevents bounds proof, still hoists safely with mask=0
        HirExpr capRead = new HirExpr.VarRead(capLoopVar, INT_META);
        HirExpr capGet =
                HirExpr.Intrinsic.tensorOp(
                        getPlan, tRead, List.of(), List.of(capRead), false, FLOAT_META);
        HirExpr.For forCap =
                new HirExpr.For(
                        null, null, capLoopVar, List.of(), List.of(capGet), -1, null, cr, OBJ_META);
        List<HirExpr> resCap =
                HirTensorLicmHelper.hoistContiguousTensorGets(
                        forCap,
                        forCap.body(),
                        List.of(),
                        fnCtx,
                        Set.of(capLoopVar.id()),
                        List.of(),
                        Set.of(),
                        Set.of(),
                        1,
                        mod,
                        fx,
                        nextId,
                        hoistedVars,
                        hoisted);
        assertNotSame(forCap.body(), resCap);
        assertFalse(hoisted.isEmpty());
    }

    @Test
    void tensorLicmHelperTargetAndLoopBoundsEdgeBranches() {
        HirVar tVar =
                new HirVar(
                        1,
                        "t",
                        VariableKind.PARAMETER,
                        1,
                        PrimitiveKind.NONE,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false);
        HirVar iVar =
                new HirVar(
                        2,
                        "i",
                        VariableKind.DEFINITION,
                        1,
                        PrimitiveKind.INT,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false);
        HirVar otherVar =
                new HirVar(
                        3,
                        "u",
                        VariableKind.DEFINITION,
                        1,
                        PrimitiveKind.NONE,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false);
        HirModule mod = moduleWith(new String[0], new boolean[0], List.of(), Map.of());
        HirEffectAnalysis fx = HirEffectAnalysis.forModule(mod);
        HirTensorLicmHelper.FunctionTensorContext fnCtx =
                HirTensorLicmHelper.FunctionTensorContext.analyze(null);

        TensorCallPlan getPlan =
                new TensorCallPlan(
                        OpKind.OP_GET,
                        null,
                        "float",
                        null,
                        new TensorShape(
                                List.of(
                                        new TensorShape.ShapeItem.Axis(
                                                null, new TensorShape.DimExpr.Dyn()))),
                        null,
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false);
        TensorCallPlan dimPlan0 =
                new TensorCallPlan(
                        OpKind.META_DIM,
                        null,
                        "float",
                        null,
                        null,
                        new int[] {0},
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false);
        TensorCallPlan dimPlan1 =
                new TensorCallPlan(
                        OpKind.META_DIM,
                        null,
                        "float",
                        null,
                        null,
                        new int[] {1},
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false);

        HirExpr tRead = new HirExpr.VarRead(tVar, OBJ_META);
        HirExpr uRead = new HirExpr.VarRead(otherVar, OBJ_META);
        HirExpr iRead = new HirExpr.VarRead(iVar, INT_META);

        // Cheap target forms: NameRead, ModuleExportGet (init + uninit), ThisFieldGet (ThisRef +
        // VarRead + non-cheap)
        HirExpr nameT = new HirExpr.NameRead("T", true, true, OBJ_META);
        HirExpr megInit = HirExpr.FieldGet.moduleExport(nameT, exportTarget(true, null), OBJ_META);
        HirExpr megUninit =
                HirExpr.FieldGet.moduleExport(nameT, exportTarget(false, null), OBJ_META);
        HirExpr fldThis =
                HirExpr.FieldGet.thisField(
                        new HirExpr.ThisRef(null, 1, OBJ_META),
                        "this",
                        1,
                        "T1",
                        0,
                        "t",
                        PrimitiveKind.NONE,
                        false,
                        false,
                        OBJ_META);
        HirExpr fldVar =
                HirExpr.FieldGet.thisField(
                        tRead, "t", 1, "T1", 0, "t", PrimitiveKind.NONE, false, false, OBJ_META);
        HirExpr fldComplex =
                HirExpr.FieldGet.thisField(
                        megInit,
                        "m.t",
                        1,
                        "T1",
                        0,
                        "t",
                        PrimitiveKind.NONE,
                        false,
                        false,
                        OBJ_META);
        HirExpr.CountedRangeLoop crBasic =
                new HirExpr.CountedRangeLoop(
                        new HirExpr.Const(0, INT_META),
                        HirExpr.Intrinsic.tensorOp(
                                dimPlan0, tRead, List.of(), List.of(), false, INT_META),
                        null,
                        false,
                        false,
                        PrimitiveKind.INT);
        for (HirExpr tgt : List.of(nameT, megInit, megUninit, fldThis, fldVar, fldComplex)) {
            HirExpr get =
                    HirExpr.Intrinsic.tensorOp(
                            getPlan, tgt, List.of(), List.of(iRead), false, FLOAT_META);
            HirExpr.For f =
                    new HirExpr.For(
                            null, null, iVar, List.of(), List.of(get), -1, null, crBasic, OBJ_META);
            HirTensorLicmHelper.hoistContiguousTensorGets(
                    f,
                    f.body(),
                    List.of(),
                    fnCtx,
                    Set.of(iVar.id()),
                    List.of(),
                    Set.of(),
                    Set.of(),
                    1,
                    mod,
                    fx,
                    new int[] {40},
                    new ArrayList<>(),
                    new ArrayList<>());
        }

        // Inclusive range without `- 1`, negative step, wrong axis dim, wrong target dim, modified
        // loop var
        HirExpr.CountedRangeLoop crIncBad =
                new HirExpr.CountedRangeLoop(
                        new HirExpr.Const(0, INT_META),
                        HirExpr.Intrinsic.tensorOp(
                                dimPlan0, tRead, List.of(), List.of(), false, INT_META),
                        null,
                        true,
                        false,
                        PrimitiveKind.INT);
        HirExpr.CountedRangeLoop crNegStep =
                new HirExpr.CountedRangeLoop(
                        new HirExpr.Const(0, INT_META),
                        HirExpr.Intrinsic.tensorOp(
                                dimPlan0, tRead, List.of(), List.of(), false, INT_META),
                        new HirExpr.Const(-1, INT_META),
                        false,
                        false,
                        PrimitiveKind.INT);
        HirExpr.CountedRangeLoop crWrongAxis =
                new HirExpr.CountedRangeLoop(
                        new HirExpr.Const(0, INT_META),
                        HirExpr.Intrinsic.tensorOp(
                                dimPlan1, tRead, List.of(), List.of(), false, INT_META),
                        null,
                        false,
                        false,
                        PrimitiveKind.INT);
        HirExpr.CountedRangeLoop crWrongTgt =
                new HirExpr.CountedRangeLoop(
                        new HirExpr.Const(0, INT_META),
                        HirExpr.Intrinsic.tensorOp(
                                dimPlan0, uRead, List.of(), List.of(), false, INT_META),
                        null,
                        false,
                        false,
                        PrimitiveKind.INT);
        HirExpr getT =
                HirExpr.Intrinsic.tensorOp(
                        getPlan, tRead, List.of(), List.of(iRead), false, FLOAT_META);
        for (HirExpr.CountedRangeLoop cr : List.of(crIncBad, crNegStep, crWrongAxis, crWrongTgt)) {
            HirExpr.For f =
                    new HirExpr.For(
                            null, null, iVar, List.of(), List.of(getT), -1, null, cr, OBJ_META);
            List<HirExpr> h = new ArrayList<>();
            HirTensorLicmHelper.hoistContiguousTensorGets(
                    f,
                    f.body(),
                    List.of(),
                    fnCtx,
                    Set.of(iVar.id()),
                    List.of(),
                    Set.of(),
                    Set.of(),
                    1,
                    mod,
                    fx,
                    new int[] {50},
                    new ArrayList<>(),
                    h);
            assertFalse(h.isEmpty());
        }
        // Loop var reassigned inside body -> isVarModifiedIn returns true
        HirExpr assignI =
                new HirExpr.VarAssign(
                        iVar, "=", new HirExpr.Const(0, INT_META), "i", "0", INT_META);
        HirExpr.For fMod =
                new HirExpr.For(
                        null,
                        null,
                        iVar,
                        List.of(),
                        List.of(assignI, getT),
                        -1,
                        null,
                        crBasic,
                        OBJ_META);
        List<HirExpr> hMod = new ArrayList<>();
        HirTensorLicmHelper.hoistContiguousTensorGets(
                fMod,
                fMod.body(),
                List.of(),
                fnCtx,
                Set.of(iVar.id()),
                List.of(),
                Set.of(),
                Set.of(),
                1,
                mod,
                fx,
                new int[] {60},
                new ArrayList<>(),
                hMod);
        assertFalse(hMod.isEmpty());
    }

    @Test
    void tensorOptPassSimplifyAndFusionEdgeBranches() {
        HirVar xVar =
                new HirVar(
                        1,
                        "x",
                        VariableKind.PARAMETER,
                        1,
                        PrimitiveKind.NONE,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false);
        HirExpr xRead = new HirExpr.VarRead(xVar, OBJ_META);
        HirExpr impure = new HirExpr.NameRead("impure", false, false, OBJ_META);
        TensorShape sh22 =
                new TensorShape(
                        List.of(
                                new TensorShape.ShapeItem.Axis(new TensorShape.DimExpr.Const(2)),
                                new TensorShape.ShapeItem.Axis(new TensorShape.DimExpr.Const(2))));
        TensorShape shDyn =
                new TensorShape(
                        List.of(
                                new TensorShape.ShapeItem.Axis(TensorShape.DYN_DIM),
                                new TensorShape.ShapeItem.Axis(TensorShape.DYN_DIM)));

        TensorCallPlan relabel = TensorCallPlan.simple(OpKind.VIEW_RELABEL, "float", true);
        TensorCallPlan tr01 =
                new TensorCallPlan(
                        OpKind.VIEW_TRANSPOSE,
                        null,
                        "float",
                        null,
                        sh22,
                        new int[] {0, 1},
                        null,
                        null,
                        false,
                        true,
                        false,
                        false,
                        false,
                        false);
        TensorCallPlan tr10 =
                new TensorCallPlan(
                        OpKind.VIEW_TRANSPOSE,
                        null,
                        "float",
                        null,
                        sh22,
                        new int[] {1, 0},
                        null,
                        null,
                        false,
                        true,
                        false,
                        false,
                        false,
                        false);
        TensorCallPlan tr02 =
                new TensorCallPlan(
                        OpKind.VIEW_TRANSPOSE,
                        null,
                        "float",
                        null,
                        sh22,
                        new int[] {0, 2},
                        null,
                        null,
                        false,
                        true,
                        false,
                        false,
                        false,
                        false);
        TensorCallPlan trBad =
                new TensorCallPlan(
                        OpKind.VIEW_TRANSPOSE,
                        null,
                        "float",
                        null,
                        sh22,
                        new int[] {0},
                        null,
                        null,
                        false,
                        true,
                        false,
                        false,
                        false,
                        false);
        TensorCallPlan permId =
                new TensorCallPlan(
                        OpKind.VIEW_PERMUTE,
                        null,
                        "float",
                        null,
                        sh22,
                        new int[] {0, 1},
                        null,
                        null,
                        false,
                        true,
                        false,
                        false,
                        false,
                        false);
        TensorCallPlan permSwap =
                new TensorCallPlan(
                        OpKind.VIEW_PERMUTE,
                        null,
                        "float",
                        null,
                        sh22,
                        new int[] {1, 0},
                        null,
                        null,
                        false,
                        true,
                        false,
                        false,
                        false,
                        false);
        TensorCallPlan permNeg =
                new TensorCallPlan(
                        OpKind.VIEW_PERMUTE,
                        null,
                        "float",
                        null,
                        sh22,
                        new int[] {-1, 0},
                        null,
                        null,
                        false,
                        true,
                        false,
                        false,
                        false,
                        false);
        TensorCallPlan permOob =
                new TensorCallPlan(
                        OpKind.VIEW_PERMUTE,
                        null,
                        "float",
                        null,
                        sh22,
                        new int[] {5, 0},
                        null,
                        null,
                        false,
                        true,
                        false,
                        false,
                        false,
                        false);
        TensorCallPlan perm3a =
                new TensorCallPlan(
                        OpKind.VIEW_PERMUTE,
                        null,
                        "float",
                        null,
                        null,
                        new int[] {1, 2, 0},
                        null,
                        null,
                        false,
                        true,
                        false,
                        false,
                        false,
                        false);
        TensorCallPlan rshStatic =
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
                        false);
        TensorCallPlan rshDyn =
                new TensorCallPlan(
                        OpKind.VIEW_RESHAPE,
                        null,
                        "float",
                        null,
                        shDyn,
                        null,
                        null,
                        null,
                        false,
                        true,
                        false,
                        false,
                        false,
                        false);
        TensorCallPlan castSame =
                new TensorCallPlan(
                        OpKind.OP_CAST,
                        "float",
                        "float",
                        null,
                        sh22,
                        null,
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false);
        TensorCallPlan castDiff =
                new TensorCallPlan(
                        OpKind.OP_CAST,
                        "double",
                        "float",
                        null,
                        sh22,
                        null,
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false);
        TensorCallPlan contig = TensorCallPlan.simple(OpKind.OP_CONTIGUOUS, "float", false);
        TensorCallPlan ones = TensorCallPlan.simple(OpKind.FACTORY_ONES, "float", false);
        TensorCallPlan metaRank =
                new TensorCallPlan(
                        OpKind.META_RANK,
                        null,
                        "float",
                        null,
                        sh22,
                        null,
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false);
        TensorCallPlan metaSizeDyn =
                new TensorCallPlan(
                        OpKind.META_SIZE,
                        null,
                        "float",
                        null,
                        shDyn,
                        null,
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false);
        TensorCallPlan metaDimNeg =
                new TensorCallPlan(
                        OpKind.META_DIM,
                        null,
                        "float",
                        null,
                        sh22,
                        new int[] {-1},
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false);
        TensorCallPlan metaDimOob =
                new TensorCallPlan(
                        OpKind.META_DIM,
                        null,
                        "float",
                        null,
                        sh22,
                        new int[] {9},
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false);
        TensorCallPlan metaDimDyn =
                new TensorCallPlan(
                        OpKind.META_DIM,
                        null,
                        "float",
                        null,
                        shDyn,
                        new int[] {0},
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false);
        TensorCallPlan metaDtypeNull = TensorCallPlan.simple(OpKind.META_DTYPE, null, false);
        TensorCallPlan boolNeg =
                new TensorCallPlan(
                        OpKind.OP_UNARY,
                        "neg",
                        "bool",
                        null,
                        sh22,
                        null,
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false);
        TensorCallPlan floatNeg =
                new TensorCallPlan(
                        OpKind.OP_UNARY,
                        "neg",
                        "float",
                        null,
                        sh22,
                        null,
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false);

        // Chain > 16 unary ops to hit tryFuse step limit (> 16)
        HirExpr deepChain = xRead;
        for (int i = 0; i < 18; i++) {
            deepChain =
                    HirExpr.Intrinsic.tensorOp(
                            floatNeg, deepChain, List.of(), List.of(), false, OBJ_META);
        }

        List<HirExpr> stmts =
                List.of(
                        HirExpr.Intrinsic.tensorOp(
                                relabel, null, List.of(), List.of(), false, OBJ_META),
                        HirExpr.Intrinsic.tensorOp(
                                relabel, xRead, List.of(), List.of(), false, OBJ_META),
                        HirExpr.Intrinsic.tensorOp(
                                tr10,
                                HirExpr.Intrinsic.tensorOp(
                                        tr01, xRead, List.of(), List.of(), false, OBJ_META),
                                List.of(),
                                List.of(),
                                false,
                                OBJ_META),
                        HirExpr.Intrinsic.tensorOp(
                                tr02,
                                HirExpr.Intrinsic.tensorOp(
                                        tr01, xRead, List.of(), List.of(), false, OBJ_META),
                                List.of(),
                                List.of(),
                                false,
                                OBJ_META),
                        HirExpr.Intrinsic.tensorOp(
                                trBad,
                                HirExpr.Intrinsic.tensorOp(
                                        tr01, xRead, List.of(), List.of(), false, OBJ_META),
                                List.of(),
                                List.of(),
                                false,
                                OBJ_META),
                        HirExpr.Intrinsic.tensorOp(
                                permId, xRead, List.of(), List.of(), false, OBJ_META),
                        HirExpr.Intrinsic.tensorOp(
                                permSwap,
                                HirExpr.Intrinsic.tensorOp(
                                        permNeg, xRead, List.of(), List.of(), false, OBJ_META),
                                List.of(),
                                List.of(),
                                false,
                                OBJ_META),
                        HirExpr.Intrinsic.tensorOp(
                                permOob,
                                HirExpr.Intrinsic.tensorOp(
                                        permSwap, xRead, List.of(), List.of(), false, OBJ_META),
                                List.of(),
                                List.of(),
                                false,
                                OBJ_META),
                        HirExpr.Intrinsic.tensorOp(
                                perm3a,
                                HirExpr.Intrinsic.tensorOp(
                                        perm3a, xRead, List.of(), List.of(), false, OBJ_META),
                                List.of(),
                                List.of(),
                                false,
                                OBJ_META),
                        HirExpr.Intrinsic.tensorOp(
                                rshStatic,
                                HirExpr.Intrinsic.tensorOp(
                                        rshDyn, xRead, List.of(), List.of(), false, OBJ_META),
                                List.of(),
                                List.of(),
                                false,
                                OBJ_META),
                        HirExpr.Intrinsic.tensorOp(
                                rshStatic,
                                HirExpr.Intrinsic.tensorOp(
                                        rshStatic, xRead, List.of(), List.of(), false, OBJ_META),
                                List.of(),
                                List.of(),
                                false,
                                OBJ_META),
                        HirExpr.Intrinsic.tensorOp(
                                castSame, xRead, List.of(), List.of(), false, OBJ_META),
                        HirExpr.Intrinsic.tensorOp(
                                castDiff, xRead, List.of(), List.of(), false, OBJ_META),
                        HirExpr.Intrinsic.tensorOp(
                                contig,
                                HirExpr.Intrinsic.tensorOp(
                                        ones, null, List.of(), List.of(), false, OBJ_META),
                                List.of(),
                                List.of(),
                                false,
                                OBJ_META),
                        HirExpr.Intrinsic.tensorOp(
                                contig, xRead, List.of(), List.of(), false, OBJ_META),
                        HirExpr.Intrinsic.tensorOp(
                                metaRank, impure, List.of(), List.of(), false, INT_META),
                        HirExpr.Intrinsic.tensorOp(
                                metaSizeDyn, xRead, List.of(), List.of(), false, OBJ_META),
                        HirExpr.Intrinsic.tensorOp(
                                metaDimNeg, xRead, List.of(), List.of(), false, INT_META),
                        HirExpr.Intrinsic.tensorOp(
                                metaDimOob, xRead, List.of(), List.of(), false, INT_META),
                        HirExpr.Intrinsic.tensorOp(
                                metaDimDyn, xRead, List.of(), List.of(), false, INT_META),
                        HirExpr.Intrinsic.tensorOp(
                                metaDtypeNull, xRead, List.of(), List.of(), false, OBJ_META),
                        HirExpr.Intrinsic.tensorOp(
                                boolNeg,
                                HirExpr.Intrinsic.tensorOp(
                                        boolNeg, xRead, List.of(), List.of(), false, OBJ_META),
                                List.of(),
                                List.of(),
                                false,
                                OBJ_META),
                        deepChain);

        HirModule mod = moduleWith(new String[0], new boolean[0], stmts, Map.of());
        HirModule out =
                new TensorOptPass()
                        .run(mod, org.babblelang.opt.PassContext.of(1, false, null))
                        .module();
        assertNotNull(out);
        assertEquals(stmts.size(), out.topLevelStatements().size());

        // Exercise ModuleConstFolder transparent block and alias extraction edge branches
        HirVar lv =
                new HirVar(
                        2,
                        "lv",
                        VariableKind.DEFINITION,
                        1,
                        PrimitiveKind.INT,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false);
        List<HirExpr> mStmts =
                List.of(
                        new HirExpr.Block(List.of(), true, new String[0], List.of(), -1, OBJ_META),
                        new HirExpr.Block(
                                List.of(), false, new String[0], List.of(lv), -1, OBJ_META),
                        new HirExpr.Block(List.of(), false, new String[0], List.of(), 1, OBJ_META),
                        new HirExpr.Block(
                                List.of(), false, new String[0], List.of(), -1, CHECKED_OBJ),
                        new HirExpr.Def(
                                "BAD_NULL",
                                LEX_DEF,
                                null,
                                new HirExpr.Const(null, INT_META),
                                INT_META),
                        new HirExpr.Def(
                                "BAD_STR",
                                LEX_DEF,
                                null,
                                new HirExpr.Const("ok", INT_META),
                                INT_META),
                        new HirExpr.Def(
                                "BAD_PRIM",
                                LEX_DEF,
                                null,
                                new HirExpr.Const(1, FLOAT_META),
                                FLOAT_META),
                        new HirExpr.Def(
                                "GOOD_I", LEX_DEF, null, new HirExpr.Const(7, INT_META), INT_META),
                        new HirExpr.Def(
                                "ALIAS_OK",
                                LEX_DEF,
                                null,
                                new HirExpr.NameRead("GOOD_I", true, true, INT_META),
                                INT_META),
                        new HirExpr.Def(
                                "ALIAS_BAD_KIND",
                                LEX_DEF,
                                null,
                                new HirExpr.NameRead("GOOD_I", true, true, FLOAT_META),
                                FLOAT_META),
                        new HirExpr.Def(
                                "ALIAS_MISSING",
                                LEX_DEF,
                                null,
                                new HirExpr.NameRead("NO_SUCH", true, true, INT_META),
                                INT_META),
                        new HirExpr.Def(
                                "ALIAS_NONFINAL",
                                LEX_DEF,
                                null,
                                new HirExpr.NameRead("GOOD_I", false, true, INT_META),
                                INT_META));
        HirModule m2 =
                moduleWith(
                        new String[] {
                            "BAD_NULL",
                            "BAD_STR",
                            "BAD_PRIM",
                            "GOOD_I",
                            "ALIAS_OK",
                            "ALIAS_BAD_KIND",
                            "ALIAS_MISSING",
                            "ALIAS_NONFINAL"
                        },
                        new boolean[] {true, true, true, true, true, true, true, true},
                        mStmts,
                        Map.of());
        Map<String, Object> extracted = ModuleConstFolder.collectTopLevelConstDefs(m2, mStmts);
        assertEquals(7, extracted.get("ALIAS_OK"));
        assertNull(extracted.get("BAD_NULL"));
        assertNull(extracted.get("ALIAS_BAD_KIND"));
    }
}
