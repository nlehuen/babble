package org.babblelang.opt.hir;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.effects.Effect;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirTensorSymMeta;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirEffectAnalysis;
import org.babblelang.opt.HirPass;
import org.babblelang.opt.PassContext;
import org.junit.jupiter.api.Test;

/**
 * Direct unit tests of {@link HirEffectRefinePass} and {@link HirEffectAnalysis} edge cases built
 * from hand-crafted HIR structures ({@code BIP096-I3}).
 */
public class HirEffectRefinePassTestCase {

    private static final ExprMeta INT = ExprMeta.of(1, PrimitiveKind.INT);
    private static final ExprMeta INT_CHECK = INT.withCheckedType("int");
    private static final ExprMeta OBJ = ExprMeta.of(1, PrimitiveKind.NONE);

    private static HirVar localVar(int id, boolean cell, boolean mayBeUndefined) {
        return new HirVar(
                id,
                "v" + id,
                VariableKind.DEFINITION,
                0,
                PrimitiveKind.INT,
                false,
                true,
                mayBeUndefined,
                !mayBeUndefined,
                true,
                cell);
    }

    private static HirParam param(HirVar var, boolean mut, boolean callable) {
        return new HirParam(
                var.name(),
                var,
                var.primitiveKind(),
                -1,
                null,
                -1,
                null,
                null,
                mut
                        ? new LoweringTargets.ParamOwnership(true, false, false, null)
                        : LoweringTargets.ParamOwnership.DEFAULT,
                mut,
                1,
                null,
                null,
                callable);
    }

    private static HirFunction fn(
            int id,
            String name,
            String jvmName,
            List<HirParam> params,
            EffectSet fx,
            List<HirExpr> body) {
        return new HirFunction(
                id,
                name,
                jvmName,
                -1,
                null,
                false,
                new String[0],
                List.of(),
                List.of(),
                params,
                1,
                1,
                -1,
                -1,
                PrimitiveKind.INT,
                -1,
                fx,
                body,
                1,
                "TestMod",
                "()I",
                false);
    }

    @Test
    public void testDefensiveExpressionNodesAndNamespaceTryCatches() {
        EffectSet pureThrow =
                EffectSet.ofInferred(
                        EnumSet.of(Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC),
                        false,
                        false,
                        false,
                        true);
        EffectSet ioExplicit = EffectSet.IO_DECLARED;
        EffectSet volatileMutThis =
                new EffectSet(
                        EnumSet.of(Effect.HERMETIC),
                        EnumSet.noneOf(Effect.class),
                        true,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false,
                        true,
                        false);

        HirVar cellVar = localVar(1, true, false);
        HirVar plainVar = localVar(2, false, false);
        HirVar undefVar = localVar(3, false, true);
        HirVar outerVar = localVar(4, false, false);
        HirVar mutParamVar = localVar(5, false, false);

        HirExpr.Const cCheck = new HirExpr.Const(7, INT_CHECK);
        HirExpr.CoreCollectionRef colRef = new HirExpr.CoreCollectionRef("list", OBJ);
        HirExpr.CoreExceptionRef excRef = new HirExpr.CoreExceptionRef(OBJ);
        HirExpr.EnumConstRef enumWithRecv =
                new HirExpr.EnumConstRef(cCheck, -1, "E", "E", "A", 0, INT_CHECK);
        HirExpr.ThisRef thisUndef = new HirExpr.ThisRef(undefVar, 0, INT_CHECK);
        HirExpr.ThisRef thisNull = new HirExpr.ThisRef(null, 0, INT);
        HirExpr.RecurseRef recNull = new HirExpr.RecurseRef(null, INT);
        HirExpr.RecurseRef recUndef = new HirExpr.RecurseRef(undefVar, INT_CHECK);

        HirExpr.Def defNull =
                new HirExpr.Def(
                        "d0",
                        new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1),
                        outerVar,
                        null,
                        INT_CHECK);
        HirExpr.Def defCell =
                new HirExpr.Def(
                        "dc",
                        new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1),
                        cellVar,
                        new HirExpr.Const(1, INT),
                        INT);
        HirExpr.VarAssign divNonZero =
                new HirExpr.VarAssign(plainVar, "//=", new HirExpr.Const(2, INT), "p", "2", INT);
        HirExpr.VarAssign divZero =
                new HirExpr.VarAssign(plainVar, "//", new HirExpr.Const(0, INT), "p", "0", INT);
        HirExpr.VarAssign assignCheck =
                new HirExpr.VarAssign(
                        plainVar, null, new HirExpr.Const(1, INT), "p", "1", INT_CHECK);
        HirExpr.Block nsBlock =
                new HirExpr.Block(
                        List.of(
                                new HirExpr.Return(new HirExpr.Const(1, INT), INT_CHECK),
                                new HirExpr.Break(null, INT),
                                new HirExpr.Break(new HirExpr.Const(2, INT), INT_CHECK),
                                new HirExpr.Continue(INT_CHECK),
                                new HirExpr.Literally(new HirExpr.Const(3, INT), INT_CHECK)),
                        true,
                        new String[] {"nsName"},
                        List.of(),
                        -1,
                        INT_CHECK);

        LoweringTargets.CatchTarget javaThrowableTarget =
                new LoweringTargets.CatchTarget(
                        "Ljava/lang/Throwable;",
                        List.of("java/lang/Throwable"),
                        false,
                        false,
                        true,
                        false,
                        List.of());
        LoweringTargets.CatchTarget nonErrTarget =
                new LoweringTargets.CatchTarget(
                        "Ljava/lang/Exception;",
                        List.of("java/lang/Exception"),
                        false,
                        true,
                        false,
                        false,
                        List.of());
        HirExpr.Try nsTry =
                new HirExpr.Try(
                        List.of(new HirExpr.Throw(new HirExpr.Const(1, INT), true, INT)),
                        List.of(),
                        true,
                        new String[] {"tns"},
                        -1,
                        List.of(
                                new HirExpr.HirCatch(
                                        null,
                                        javaThrowableTarget,
                                        List.of(new HirExpr.Const(1, INT)),
                                        List.of(),
                                        true,
                                        new String[] {"cns"},
                                        -1,
                                        1),
                                new HirExpr.HirCatch(
                                        plainVar,
                                        nonErrTarget,
                                        List.of(new HirExpr.Const(2, INT)),
                                        List.of(plainVar),
                                        false,
                                        new String[0],
                                        -1,
                                        2)),
                        List.of(new HirExpr.Const(0, INT)),
                        List.of(),
                        true,
                        new String[] {"fns"},
                        false,
                        true,
                        INT_CHECK);
        HirExpr.SelfTailCall missingTail =
                new HirExpr.SelfTailCall(999, List.of(), null, INT_CHECK);

        HirFunction fEdges =
                fn(
                        1,
                        "edges",
                        "edges",
                        List.of(),
                        pureThrow,
                        List.of(
                                cCheck,
                                colRef,
                                excRef,
                                enumWithRecv,
                                thisUndef,
                                thisNull,
                                recNull,
                                recUndef,
                                defNull,
                                defCell,
                                divNonZero,
                                divZero,
                                assignCheck,
                                nsBlock,
                                nsTry,
                                missingTail,
                                new HirExpr.While(
                                        new HirExpr.Const(
                                                false, ExprMeta.of(1, PrimitiveKind.BOOL)),
                                        new HirExpr.Const(0, INT),
                                        INT_CHECK),
                                new HirExpr.If(
                                        new HirExpr.Const(true, ExprMeta.of(1, PrimitiveKind.BOOL)),
                                        new HirExpr.Const(1, INT),
                                        null,
                                        INT_CHECK)));
        HirFunction fIo =
                fn(2, "ioFn", "ioFn", List.of(), ioExplicit, List.of(new HirExpr.Const(1, INT)));
        HirFunction fVolMut =
                fn(
                        3,
                        "volMut",
                        "volMut",
                        List.of(param(mutParamVar, true, false)),
                        volatileMutThis,
                        List.of(new HirExpr.Const(1, INT)));
        HirFunction fPureHelper =
                fn(
                        4,
                        "pureHelper",
                        "pureHelper",
                        List.of(),
                        pureThrow,
                        List.of(new HirExpr.Const(9, INT)));

        LoweringTargets.ExportedFunctionTarget expByJvm =
                new LoweringTargets.ExportedFunctionTarget(
                        "TestMod",
                        "TestMod",
                        "pureHelper",
                        "TestMod",
                        false,
                        "pureHelper",
                        new LoweringTargets.FunctionSignature(
                                new PrimitiveKind[0], PrimitiveKind.INT),
                        false,
                        pureThrow,
                        null,
                        null,
                        null,
                        -1,
                        -1,
                        true,
                        -1,
                        null);
        LoweringTargets.ExportedFunctionTarget expUnowned =
                new LoweringTargets.ExportedFunctionTarget(
                        "OtherMod",
                        "OtherMod",
                        "ext",
                        "OtherMod",
                        false,
                        "ext",
                        new LoweringTargets.FunctionSignature(
                                new PrimitiveKind[0], PrimitiveKind.INT),
                        false,
                        pureThrow,
                        null,
                        null,
                        null,
                        -1,
                        -1,
                        true,
                        -1,
                        null);

        HirModule mod =
                new HirModule(
                        "TestMod",
                        "test.ba",
                        1,
                        new String[0],
                        new String[0],
                        new boolean[0],
                        List.of(),
                        Map.of(1, fEdges, 2, fIo, 3, fVolMut, 4, fPureHelper),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        Map.of("TestMod#pureHelper", expByJvm, "OtherMod#ext", expUnowned),
                        10,
                        1,
                        List.of(),
                        HirTensorSymMeta.EMPTY);

        HirPass.Result res = new HirEffectRefinePass().run(mod, PassContext.of(1, false, null));
        HirModule out = res.module();

        assertTrue(out.function(2).effects().isIO());
        assertFalse(out.function(2).effects().isPure());
        assertTrue(out.function(3).effects().explicitVolatile());
        assertTrue(out.function(3).effects().mutThis());
        assertTrue(out.ownExportedFunctions().get("TestMod#pureHelper").effects().isNothrow());
        assertFalse(out.function(1).effects().isNothrow());
    }

    @Test
    public void testHirEffectAnalysisStaticThisExternalAndCallableBranches() {
        EffectSet pureNothrowTerm =
                EffectSet.ofInferred(
                        EnumSet.of(
                                Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC, Effect.NOTHROW),
                        false,
                        false,
                        false,
                        true);
        EffectSet pureThrow =
                EffectSet.ofInferred(
                        EnumSet.of(Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC),
                        false,
                        false,
                        false,
                        true);
        HirVar cbVar = localVar(1, false, false);
        HirFunction withCb =
                fn(
                        1,
                        "withCb",
                        "withCb",
                        List.of(param(cbVar, false, true)),
                        pureNothrowTerm,
                        List.of(new HirExpr.Const(1, INT)));
        HirFunction staticHelper =
                fn(
                        2,
                        "stat",
                        "stat",
                        List.of(),
                        pureNothrowTerm,
                        List.of(new HirExpr.Const(2, INT)));
        HirFunction thisHelper =
                fn(
                        3,
                        "meth",
                        "meth",
                        List.of(),
                        pureNothrowTerm,
                        List.of(new HirExpr.Const(3, INT)));

        LoweringTargets.ExportedFunctionTarget extCallable =
                new LoweringTargets.ExportedFunctionTarget(
                        "Ext",
                        "Ext",
                        "applyCb",
                        "Ext",
                        false,
                        "applyCb",
                        new LoweringTargets.FunctionSignature(
                                new PrimitiveKind[] {PrimitiveKind.NONE}, PrimitiveKind.INT),
                        false,
                        pureNothrowTerm,
                        null,
                        null,
                        null,
                        -1,
                        -1,
                        true,
                        -1,
                        null);
        LoweringTargets.ExportedFunctionTarget extPure =
                new LoweringTargets.ExportedFunctionTarget(
                        "Ext",
                        "Ext",
                        "extPure",
                        "Ext",
                        false,
                        "extPure",
                        new LoweringTargets.FunctionSignature(
                                new PrimitiveKind[] {PrimitiveKind.INT}, PrimitiveKind.INT),
                        false,
                        pureNothrowTerm,
                        null,
                        null,
                        null,
                        -1,
                        -1,
                        true,
                        -1,
                        null);

        HirModule mod =
                new HirModule(
                        "TestMod",
                        "test.ba",
                        1,
                        new String[] {"stat", "withCb"},
                        new String[0],
                        new boolean[0],
                        List.of(),
                        Map.of(1, withCb, 2, staticHelper, 3, thisHelper),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        10,
                        1,
                        List.of(),
                        HirTensorSymMeta.EMPTY);

        assertTrue(HirEffectAnalysis.isDeterministic(null, mod));
        assertTrue(HirEffectAnalysis.isPureNothrowTerminating(null, mod));

        HirExpr.NameRead uninitRecv = new HirExpr.NameRead("stat", true, false, OBJ);
        HirExpr.Call staticUninit =
                HirExpr.Call.directStaticMethod(
                        uninitRecv,
                        "stat",
                        0,
                        2,
                        null,
                        List.of(),
                        null,
                        INT.withEffects(pureNothrowTerm));
        assertFalse(HirEffectAnalysis.isPureNothrowTerminating(staticUninit, mod));
        assertTrue(HirEffectAnalysis.isDeterministic(staticUninit, mod));

        HirExpr.Call staticExt =
                HirExpr.Call.directStaticMethod(
                        new HirExpr.Const(1, OBJ),
                        "extPure",
                        0,
                        -1,
                        extPure,
                        List.of(new HirExpr.Const(1, INT)),
                        null,
                        INT.withEffects(pureThrow));
        assertTrue(HirEffectAnalysis.isPureNothrowTerminating(staticExt, mod));
        assertTrue(HirEffectAnalysis.isDeterministic(staticExt, mod));

        HirExpr.Call thisWithCb =
                HirExpr.Call.directThisMethod(
                        new HirExpr.Const(1, OBJ),
                        "r",
                        0,
                        "withCb",
                        0,
                        1,
                        List.of(new HirCallArg(null, new HirExpr.Const(1, OBJ))),
                        null,
                        null,
                        INT.withEffects(pureThrow));
        assertFalse(HirEffectAnalysis.isPureNothrowTerminating(thisWithCb, mod));
        assertTrue(HirEffectAnalysis.isDeterministic(thisWithCb, mod));

        HirExpr.Call babbleExtCb =
                HirExpr.Call.directBabble(
                        new HirExpr.NameRead("withCb", true, true, OBJ),
                        -1,
                        extCallable,
                        List.of(new HirExpr.FunctionRef(2, OBJ)),
                        null,
                        INT.withEffects(pureThrow));
        assertFalse(HirEffectAnalysis.isPureNothrowTerminating(babbleExtCb, mod));

        HirExpr.For forImpure =
                new HirExpr.For(
                        new HirExpr.Const(0, OBJ),
                        null,
                        localVar(9, false, false),
                        List.of(),
                        List.of(new HirExpr.Const(1, INT)),
                        -1,
                        null,
                        INT.withEffects(
                                EffectSet.ofInferred(
                                        EnumSet.of(Effect.HERMETIC), true, true, false, false)));
        assertFalse(HirEffectAnalysis.isDeterministic(forImpure, mod));
        assertNull(
                new HirEffectRefinePass()
                        .run(
                                new HirModule(
                                        "Empty",
                                        "e.ba",
                                        1,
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
                                        1,
                                        1,
                                        List.of(),
                                        HirTensorSymMeta.EMPTY),
                                PassContext.of(1, false, null))
                        .module()
                        .function(99));
    }
}
