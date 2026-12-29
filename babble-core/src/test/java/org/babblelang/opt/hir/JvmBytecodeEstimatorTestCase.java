package org.babblelang.opt.hir;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirPattern;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirPass;
import org.babblelang.opt.PassContext;
import org.babblelang.opt.hir.JvmBytecodeEstimator.EstimateEnv;
import org.babblelang.opt.hir.JvmBytecodeEstimator.SiteAssessment;
import org.babblelang.opt.hir.JvmBytecodeEstimator.SynergyKind;
import org.babblelang.opt.hir.JvmInlinePlanner.CandidateSite;
import org.babblelang.opt.hir.JvmInlinePlanner.OwnerKind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

/**
 * Direct HIR-level unit tests for {@link JvmBytecodeEstimator}, {@link JvmInlinePlanner}, and
 * {@link InlinePass} JVM C2 cost-model target gating and cliff regimes ({@code BIP063-I1}, {@code
 * BIP063-I2}).
 */
class JvmBytecodeEstimatorTestCase {
    private static final ExprMeta INT_META = ExprMeta.of(1, PrimitiveKind.INT);
    private static final ExprMeta LONG_META = ExprMeta.of(1, PrimitiveKind.LONG);
    private static final ExprMeta DOUBLE_META = ExprMeta.of(1, PrimitiveKind.DOUBLE);
    private static final ExprMeta BYTE_META = ExprMeta.of(1, PrimitiveKind.BYTE);
    private static final ExprMeta BOOL_META = ExprMeta.of(1, PrimitiveKind.BOOL);
    private static final ExprMeta OBJ_META = ExprMeta.of(1, PrimitiveKind.NONE);
    private static final ExprMeta NONNULL_OBJ = OBJ_META.withNonNull(true);

    private static HirVar localVar(int id, String name, PrimitiveKind kind, boolean cell) {
        return new HirVar(
                id, name, VariableKind.DEFINITION, 0, kind, cell, true, false, true, true);
    }

    private static HirModule buildModule(
            List<HirExpr> topLevel, Map<Integer, HirFunction> fns, Map<Integer, HirClass> classes) {
        return new HirModule(
                "test.ba",
                "test",
                0,
                new String[0],
                new String[0],
                new boolean[0],
                topLevel,
                fns,
                classes,
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                100,
                10,
                List.of());
    }

    private static HirFunction simpleFn(
            int id, String name, List<HirParam> params, PrimitiveKind ret, List<HirExpr> body) {
        return new HirFunction(
                id,
                name,
                name,
                -1,
                null,
                false,
                new String[0],
                List.of(),
                List.of(),
                params,
                params.size(),
                params.size(),
                -1,
                -1,
                ret,
                -1,
                EffectSet.EMPTY,
                body,
                1,
                "test",
                null,
                false,
                -1,
                null,
                false);
    }

    @Test
    void approvalRegimesAndCandidateOrdering() {
        HirExpr dummy = new HirExpr.Const(1, INT_META);
        CandidateSite shrinking = new CandidateSite(dummy, SynergyKind.TRIVIAL, false, 0, 0, -3, 0);
        assertTrue(
                JvmInlinePlanner.isApproved(shrinking, 4500, OwnerKind.CALLABLE, 300, 325, 4000));

        CandidateSite overCeiling =
                new CandidateSite(dummy, SynergyKind.TRIVIAL, false, 0, 0, 5, 1);
        assertFalse(
                JvmInlinePlanner.isApproved(overCeiling, 3998, OwnerKind.ONE_SHOT, 300, 325, 4000));
        assertTrue(
                JvmInlinePlanner.isApproved(
                        new CandidateSite(dummy, SynergyKind.ORDINARY, false, 3, 0, 500, 2),
                        1000,
                        OwnerKind.ONE_SHOT,
                        300,
                        325,
                        4000));

        // Unlocks $u0 unboxed interface companion parameter across 300 B cliff
        CandidateSite unlocksU0 =
                new CandidateSite(dummy, SynergyKind.SROA_RECORD, true, 1, 0, 45, 3);
        assertTrue(JvmInlinePlanner.isApproved(unlocksU0, 290, OwnerKind.CALLABLE, 300, 325, 4000));

        // Crossing cliff (callerBytes <= 300 < projected)
        assertTrue(
                JvmInlinePlanner.isApproved(
                        new CandidateSite(dummy, SynergyKind.TRIVIAL, false, 0, 0, 6, 4),
                        300,
                        OwnerKind.CALLABLE,
                        300,
                        325,
                        4000));
        assertFalse(
                JvmInlinePlanner.isApproved(
                        new CandidateSite(dummy, SynergyKind.TRIVIAL, false, 0, 0, 8, 5),
                        299,
                        OwnerKind.CALLABLE,
                        300,
                        325,
                        4000));
        assertTrue(
                JvmInlinePlanner.isApproved(
                        new CandidateSite(dummy, SynergyKind.BORROW_LAMBDA, false, 0, 0, 20, 6),
                        300,
                        OwnerKind.CALLABLE,
                        300,
                        325,
                        4000));
        assertFalse(
                JvmInlinePlanner.isApproved(
                        new CandidateSite(dummy, SynergyKind.BORROW_LAMBDA, false, 0, 0, 30, 7),
                        300,
                        OwnerKind.CALLABLE,
                        300,
                        325,
                        4000));
        assertTrue(
                JvmInlinePlanner.isApproved(
                        new CandidateSite(dummy, SynergyKind.SROA_RECORD, false, 1, 0, 20, 8),
                        295,
                        OwnerKind.CALLABLE,
                        300,
                        325,
                        4000));
        assertFalse(
                JvmInlinePlanner.isApproved(
                        new CandidateSite(dummy, SynergyKind.SROA_RECORD, false, 1, 0, 35, 9),
                        295,
                        OwnerKind.CALLABLE,
                        300,
                        325,
                        4000));
        assertFalse(
                JvmInlinePlanner.isApproved(
                        new CandidateSite(dummy, SynergyKind.CONST_FOLD, false, 1, 0, 15, 10),
                        295,
                        OwnerKind.CALLABLE,
                        300,
                        325,
                        4000));
        assertFalse(
                JvmInlinePlanner.isApproved(
                        new CandidateSite(dummy, SynergyKind.ORDINARY, false, 2, 1, 15, 11),
                        295,
                        OwnerKind.CALLABLE,
                        300,
                        325,
                        4000));

        // Already above cliff (callerBytes > 300)
        assertTrue(
                JvmInlinePlanner.isApproved(
                        new CandidateSite(dummy, SynergyKind.CONST_FOLD, false, 1, 0, 25, 12),
                        350,
                        OwnerKind.CALLABLE,
                        300,
                        325,
                        4000));
        assertFalse(
                JvmInlinePlanner.isApproved(
                        new CandidateSite(dummy, SynergyKind.ORDINARY, false, 2, 2, 10, 13),
                        350,
                        OwnerKind.CALLABLE,
                        300,
                        325,
                        4000));

        // CandidateSite.compareTo tie-breakers
        CandidateSite a = new CandidateSite(dummy, SynergyKind.SROA_RECORD, true, 1, 2, 10, 1);
        CandidateSite b = new CandidateSite(dummy, SynergyKind.SROA_RECORD, false, 1, 2, 10, 1);
        CandidateSite c = new CandidateSite(dummy, SynergyKind.SROA_RECORD, false, 1, 1, 10, 1);
        CandidateSite d = new CandidateSite(dummy, SynergyKind.SROA_RECORD, false, 1, 1, 15, 1);
        CandidateSite e = new CandidateSite(dummy, SynergyKind.SROA_RECORD, false, 1, 1, 15, 2);
        assertTrue(a.compareTo(b) < 0);
        assertTrue(b.compareTo(c) < 0);
        assertTrue(c.compareTo(d) < 0);
        assertTrue(d.compareTo(e) < 0);
        CandidateSite e2 = new CandidateSite(dummy, SynergyKind.SROA_RECORD, false, 1, 1, 15, 2);
        assertEquals(0, e.compareTo(e2));
    }

    @Test
    void throwTerminationNameAccessAndRecordProjectionGuards() {
        HirExpr thr = new HirExpr.Throw(new HirExpr.Const("boom", NONNULL_OBJ), true, OBJ_META);
        HirExpr ok = new HirExpr.Const(42, INT_META);
        assertFalse(JvmBytecodeEstimator.terminatesInThrow(null));
        assertTrue(JvmBytecodeEstimator.terminatesInThrow(thr));
        assertFalse(JvmBytecodeEstimator.terminatesInThrow(ok));

        HirExpr.MatchArm throwArm =
                new HirExpr.MatchArm(new HirPattern.Wildcard(1), List.of(), null, thr, -1, 1);
        HirExpr.MatchArm okArm =
                new HirExpr.MatchArm(new HirPattern.Wildcard(1), List.of(), null, ok, -1, 1);
        assertFalse(
                JvmBytecodeEstimator.terminatesInThrow(
                        new HirExpr.Match(ok, null, List.of(), null, true, INT_META)));
        assertFalse(
                JvmBytecodeEstimator.terminatesInThrow(
                        new HirExpr.Match(ok, null, List.of(throwArm), null, false, INT_META)));
        assertTrue(
                JvmBytecodeEstimator.terminatesInThrow(
                        new HirExpr.Match(ok, null, List.of(throwArm), null, true, INT_META)));
        assertFalse(
                JvmBytecodeEstimator.terminatesInThrow(
                        new HirExpr.Match(
                                ok,
                                null,
                                List.of(okArm),
                                new HirExpr.MatchElse(null, thr, -1, 1),
                                true,
                                INT_META)));
        assertFalse(
                JvmBytecodeEstimator.terminatesInThrow(
                        new HirExpr.Match(
                                ok,
                                null,
                                List.of(throwArm),
                                new HirExpr.MatchElse(null, ok, -1, 1),
                                false,
                                INT_META)));

        // containsNameAccess
        HirExpr nsDef =
                new HirExpr.Def(
                        "x",
                        new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1),
                        null,
                        ok,
                        INT_META);
        HirExpr memberDef =
                new HirExpr.Def(
                        "m",
                        new LoweringTargets.DefTarget(LoweringTargets.DefKind.MEMBER, 0),
                        null,
                        ok,
                        INT_META);
        assertTrue(JvmBytecodeEstimator.containsNameAccess(List.of(nsDef)));
        assertFalse(JvmBytecodeEstimator.containsNameAccess(List.of(memberDef)));
        assertTrue(
                JvmBytecodeEstimator.containsNameAccess(
                        List.of(
                                new HirExpr.Literally(
                                        new HirExpr.NameRead("g", false, true, OBJ_META),
                                        OBJ_META))));

        // fastRecordNewFieldCount & field-only projection scanners
        EstimateEnv env =
                EstimateEnv.create(
                        buildModule(List.of(), Map.of(), Map.of()),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        Set.of());
        assertEquals(0, JvmBytecodeEstimator.fastRecordNewFieldCount(null, env));
        assertEquals(
                0,
                JvmBytecodeEstimator.fastRecordNewFieldCount(
                        simpleFn(1, "empty", List.of(), PrimitiveKind.NONE, List.of()), env));
        assertEquals(
                0,
                JvmBytecodeEstimator.fastRecordNewFieldCount(
                        simpleFn(
                                2,
                                "retNull",
                                List.of(),
                                PrimitiveKind.NONE,
                                List.of(new HirExpr.Return(null, OBJ_META))),
                        env));

        HirExpr.ThisRef this0 = new HirExpr.ThisRef(null, 0, NONNULL_OBJ);
        HirExpr.FieldGet thisGet =
                HirExpr.FieldGet.thisField(
                        this0, "this", 0, null, 0, "x", PrimitiveKind.INT, true, true, INT_META);
        assertEquals(
                1,
                JvmBytecodeEstimator.countOnlyThisFieldProjections(
                        List.of(new HirExpr.Literally(thisGet, INT_META)), 0));
        assertEquals(
                0, JvmBytecodeEstimator.countOnlyThisFieldProjections(List.of(this0, thisGet), 0));

        HirVar pv = localVar(7, "p", PrimitiveKind.NONE, false);
        HirExpr.VarRead pvr = new HirExpr.VarRead(pv, NONNULL_OBJ);
        HirExpr.FieldGet varGet =
                HirExpr.FieldGet.thisField(
                        pvr, "p", 0, null, 0, "x", PrimitiveKind.INT, true, true, INT_META);
        assertEquals(
                1,
                JvmBytecodeEstimator.countOnlyVarFieldProjections(
                        List.of(new HirExpr.Literally(varGet, INT_META)), 7));
        assertEquals(0, JvmBytecodeEstimator.countOnlyVarFieldProjections(List.of(pvr, varGet), 7));

        HirExpr.DirectNew thisWitnessNew =
                new HirExpr.DirectNew(
                        -1,
                        "Pt#1",
                        "babble/Pt",
                        0,
                        true,
                        this0,
                        true,
                        new PrimitiveKind[] {PrimitiveKind.INT},
                        0,
                        List.of(thisGet),
                        null,
                        NONNULL_OBJ,
                        new String[] {"I"},
                        true,
                        true,
                        false);
        assertEquals(
                1, JvmBytecodeEstimator.countOnlyThisFieldProjections(List.of(thisWitnessNew), 0));
        HirExpr.DirectNew varWitnessNew =
                new HirExpr.DirectNew(
                        -1,
                        "Pt#1",
                        "babble/Pt",
                        0,
                        true,
                        pvr,
                        true,
                        new PrimitiveKind[] {PrimitiveKind.INT},
                        0,
                        List.of(varGet),
                        null,
                        NONNULL_OBJ,
                        new String[] {"I"},
                        true,
                        true,
                        false);
        assertEquals(
                1, JvmBytecodeEstimator.countOnlyVarFieldProjections(List.of(varWitnessNew), 7));

        LoweringTargets.FunctionSignature oneIntSig =
                new LoweringTargets.FunctionSignature(
                                new PrimitiveKind[] {PrimitiveKind.INT},
                                PrimitiveKind.INT,
                                0,
                                -1,
                                new String[] {"I"},
                                "I",
                                new boolean[] {false})
                        .withJvmMethodName("mk");
        LoweringTargets.ExportedFunctionTarget cfExt =
                new LoweringTargets.ExportedFunctionTarget(
                        "m",
                        "m.ba",
                        "C.mk",
                        "babble/m/MBa",
                        "mk",
                        oneIntSig,
                        false,
                        EffectSet.EMPTY,
                        null,
                        "C#1",
                        "mk",
                        0,
                        -1,
                        true,
                        -1);
        LoweringTargets.ExportedFunctionTarget nonCfExt = cfExt.withCaptureFreeStatic(false);
        HirExpr pureRecv = new HirExpr.NameRead("C", true, true, NONNULL_OBJ);
        HirExpr impureRecv = new HirExpr.NameRead("C", false, false, NONNULL_OBJ);
        HirExpr arg1 = new HirExpr.Const(1, INT_META);
        assertEquals(
                4,
                JvmBytecodeEstimator.estimateExpr(
                        HirExpr.Call.directStaticMethod(
                                pureRecv, "mk", -1, -1, cfExt, List.of(arg1), null, INT_META),
                        false,
                        env));
        assertEquals(
                11,
                JvmBytecodeEstimator.estimateExpr(
                        HirExpr.Call.directStaticMethod(
                                impureRecv, "mk", -1, -1, cfExt, List.of(arg1), null, INT_META),
                        false,
                        env));
        assertEquals(
                23,
                JvmBytecodeEstimator.estimateExpr(
                        HirExpr.Call.directStaticMethod(
                                impureRecv, "mk", -1, -1, nonCfExt, List.of(arg1), null, INT_META),
                        false,
                        env));
    }

    @Test
    void defensiveExpressionWeightsAndCallSiteAssessment() throws Exception {
        EstimateEnv env =
                EstimateEnv.create(
                        buildModule(List.of(), Map.of(), Map.of()),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        Set.of());
        assertEquals(
                6,
                JvmBytecodeEstimator.estimateExpr(
                        HirExpr.Intrinsic.intParseFallback("999", OBJ_META), false, env));
        assertEquals(
                14,
                JvmBytecodeEstimator.estimateExpr(
                        new HirExpr.Block(List.of(), true, new String[0], List.of(), -1, OBJ_META),
                        false,
                        env));

        java.lang.reflect.Field maxValField = Integer.class.getField("MAX_VALUE");
        HirExpr.FieldSet staticAssign =
                HirExpr.FieldSet.javaField(
                        null,
                        "Integer",
                        true,
                        new LoweringTargets.JavaFieldTarget(maxValField, true, true),
                        null,
                        new HirExpr.Const(1, INT_META),
                        "1",
                        "MAX_VALUE",
                        INT_META);
        assertEquals(4, JvmBytecodeEstimator.estimateExpr(staticAssign, false, env));

        // Const weights across long, double, int, bool, null, string
        assertEquals(
                1,
                JvmBytecodeEstimator.estimateExpr(new HirExpr.Const(null, OBJ_META), false, env));
        assertEquals(
                1,
                JvmBytecodeEstimator.estimateExpr(new HirExpr.Const(true, BOOL_META), false, env));
        assertEquals(
                1, JvmBytecodeEstimator.estimateExpr(new HirExpr.Const(0L, LONG_META), false, env));
        assertEquals(
                3, JvmBytecodeEstimator.estimateExpr(new HirExpr.Const(9L, LONG_META), false, env));
        assertEquals(
                1,
                JvmBytecodeEstimator.estimateExpr(
                        new HirExpr.Const(1.0d, DOUBLE_META), false, env));
        assertEquals(
                3,
                JvmBytecodeEstimator.estimateExpr(
                        new HirExpr.Const(2.5d, DOUBLE_META), false, env));
        assertEquals(
                2, JvmBytecodeEstimator.estimateExpr(new HirExpr.Const(42, INT_META), false, env));
        assertEquals(
                2,
                JvmBytecodeEstimator.estimateExpr(
                        new HirExpr.Const("hi", NONNULL_OBJ), false, env));

        // ProvenConvert carrier combinations
        assertEquals(
                1,
                JvmBytecodeEstimator.estimateExpr(
                        HirExpr.Coerce.provenConvert(
                                new HirExpr.Const((byte) 1, BYTE_META),
                                PrimitiveKind.INT,
                                INT_META),
                        false,
                        env));
        assertEquals(
                2,
                JvmBytecodeEstimator.estimateExpr(
                        HirExpr.Coerce.provenConvert(
                                new HirExpr.Const(1, INT_META), PrimitiveKind.LONG, LONG_META),
                        false,
                        env));

        // evaluateCallSite with non-relational Binary in If cond & InterfaceCall frame fallback
        HirVar pVar = localVar(1, "p", PrimitiveKind.INT, false);
        HirParam param =
                new HirParam(
                        "p",
                        pVar,
                        PrimitiveKind.INT,
                        -1,
                        null,
                        -1,
                        null,
                        null,
                        LoweringTargets.ParamOwnership.DEFAULT,
                        false,
                        1);
        HirExpr addCond =
                new HirExpr.Binary(
                        HirExpr.BinaryOp.ADD,
                        new HirExpr.VarRead(pVar, INT_META),
                        new HirExpr.Const(1, INT_META),
                        "p",
                        "1",
                        BOOL_META);
        HirFunction callee =
                simpleFn(
                        10,
                        "f",
                        List.of(param),
                        PrimitiveKind.INT,
                        List.of(
                                new HirExpr.If(
                                        addCond,
                                        new HirExpr.Const(10, INT_META),
                                        new HirExpr.Const(20, INT_META),
                                        INT_META)));
        HirExpr.Call ifaceCall =
                HirExpr.Call.interfaceCall(
                        new HirExpr.Const("r", OBJ_META), // nullable receiver -> +5 B
                        "r",
                        1,
                        "I#1",
                        "f",
                        new LoweringTargets.FunctionSignature(
                                        new PrimitiveKind[] {PrimitiveKind.INT},
                                        PrimitiveKind.INT,
                                        0,
                                        -1,
                                        new String[] {"I"},
                                        "I",
                                        new boolean[] {false})
                                .withJvmMethodName("f"),
                        List.of(new HirExpr.Const(3, INT_META)),
                        null,
                        INT_META);
        assertTrue(JvmBytecodeEstimator.estimateExpr(ifaceCall, false, env) >= 10);
        InlinePass.ResolvedCallSite site =
                new InlinePass.ResolvedCallSite(
                        ifaceCall,
                        null,
                        false,
                        null,
                        null,
                        null,
                        List.of(new HirExpr.Const(3, INT_META)),
                        INT_META,
                        callee,
                        -1);
        SiteAssessment sa = JvmBytecodeEstimator.evaluateCallSite(site, false, false, 0L, env);
        assertNotNull(sa);
    }

    @Test
    @ResourceLock(Resources.GLOBAL)
    void wasmTargetAndNegativeJvmInlineBytesUseUnlimitedPath() {
        HirVar xVar = localVar(1, "x", PrimitiveKind.INT, false);
        HirParam xParam =
                new HirParam(
                        "x",
                        xVar,
                        PrimitiveKind.INT,
                        -1,
                        null,
                        -1,
                        null,
                        null,
                        LoweringTargets.ParamOwnership.DEFAULT,
                        false,
                        1);
        HirFunction helper =
                simpleFn(
                        1,
                        "inc",
                        List.of(xParam),
                        PrimitiveKind.INT,
                        List.of(
                                new HirExpr.Return(
                                        new HirExpr.Binary(
                                                HirExpr.BinaryOp.ADD,
                                                new HirExpr.VarRead(xVar, INT_META),
                                                new HirExpr.Const(1, INT_META),
                                                "x",
                                                "1",
                                                INT_META),
                                        INT_META)));
        HirExpr.Call call =
                HirExpr.Call.directBabble(
                        new HirExpr.FunctionRef(1, NONNULL_OBJ),
                        1,
                        null,
                        List.of(new HirExpr.Const(41, INT_META)),
                        null,
                        INT_META);
        HirClass ctorlessCls =
                new HirClass(
                        5,
                        null,
                        "babble/TestObj",
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        new PrimitiveKind[0],
                        new int[0],
                        0,
                        Map.of(),
                        Map.of(),
                        List.of(),
                        List.of(call),
                        List.of(),
                        true,
                        null,
                        false,
                        0,
                        null,
                        1,
                        new String[0],
                        Map.of(),
                        0,
                        false);
        HirModule mod = buildModule(List.of(call), Map.of(1, helper), Map.of(5, ctorlessCls));
        InlinePass pass = new InlinePass();

        // 1. WASM_JS & WASM_BARE bypass JVM byte-cost planner
        HirPass.Result wasmRes =
                pass.run(
                        mod,
                        new PassContext(
                                1, false, null, false, Map.of(), CompilationTarget.WASM_JS));
        assertTrue(wasmRes.rewrites() >= 2);

        // 2. JVM default (300 B) exercises constructor-less class body in JvmInlinePlanner
        HirPass.Result jvmDefaultRes =
                pass.run(
                        mod,
                        new PassContext(1, false, null, false, Map.of(), CompilationTarget.JVM));
        assertTrue(jvmDefaultRes.rewrites() >= 2);

        // 3. -Dbabble.jvmInlineBytes=-1 disables JVM caller-byte cap
        String prev = System.getProperty(InlinePass.JVM_INLINE_BYTES_PROPERTY);
        try {
            System.setProperty(InlinePass.JVM_INLINE_BYTES_PROPERTY, "-1");
            HirPass.Result unlimRes =
                    pass.run(
                            mod,
                            new PassContext(
                                    1, false, null, false, Map.of(), CompilationTarget.JVM));
            assertTrue(unlimRes.rewrites() >= 2);
        } finally {
            if (prev == null) {
                System.clearProperty(InlinePass.JVM_INLINE_BYTES_PROPERTY);
            } else {
                System.setProperty(InlinePass.JVM_INLINE_BYTES_PROPERTY, prev);
            }
        }
    }
}
