package org.babblelang.ir.hir;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.common.ClassShape;
import org.babblelang.opt.HirPass;
import org.babblelang.opt.PassContext;
import org.babblelang.opt.PassManager;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for semantic invariant checks in {@link HirVerifier} and unconditional post-rewrite
 * verification in {@link PassManager}.
 */
class HirVerifierTestCase {

    private static final ExprMeta INT_META =
            new ExprMeta(
                    1,
                    PrimitiveKind.INT,
                    -1,
                    null,
                    EffectSet.EMPTY,
                    true,
                    false,
                    true,
                    false,
                    null);
    private static final ExprMeta OBJ_META =
            new ExprMeta(
                    1,
                    PrimitiveKind.NONE,
                    -1,
                    null,
                    EffectSet.EMPTY,
                    false,
                    false,
                    false,
                    false,
                    null);

    private static HirModule emptyModule(
            Map<Integer, HirFunction> fns, Map<Integer, HirClass> classes) {
        return new HirModule(
                "TestMod",
                "test.ba",
                1,
                new String[0],
                new String[0],
                new boolean[0],
                List.of(),
                fns,
                classes,
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                10,
                10,
                List.of());
    }

    private static HirFunction simpleFn(int id, String name, List<HirExpr> body) {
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
                List.of(),
                0,
                -1,
                -1,
                -1,
                PrimitiveKind.INT,
                0,
                EffectSet.EMPTY,
                body,
                1,
                null,
                "I",
                false);
    }

    @Test
    void rejectsImmutableFlagOnMutableClassField() {
        ClassShape shape =
                new ClassShape(
                        ClassShape.Kind.CLASS,
                        "Box",
                        new String[] {"v"},
                        new int[] {ClassShape.MUTABLE},
                        new String[] {"v"},
                        new int[] {0},
                        1,
                        -1,
                        new String[0],
                        new int[0],
                        "Box#1",
                        new String[] {"int"},
                        new String[0],
                        null);
        HirClass cls =
                new HirClass(
                        1,
                        false,
                        shape,
                        "Box",
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        new PrimitiveKind[] {PrimitiveKind.INT},
                        new int[0],
                        0,
                        Map.of(),
                        Map.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        false,
                        null,
                        false,
                        0,
                        1);
        HirExpr.ThisFieldGet badGet =
                new HirExpr.ThisFieldGet(
                        new HirExpr.Const(null, OBJ_META),
                        "b",
                        1,
                        null,
                        0,
                        "v",
                        PrimitiveKind.INT,
                        true,
                        true,
                        INT_META);
        HirModule mod =
                emptyModule(Map.of(1, simpleFn(1, "read", List.of(badGet))), Map.of(1, cls));
        IllegalStateException ex =
                assertThrows(IllegalStateException.class, () -> HirVerifier.verify(mod));
        assertTrue(ex.getMessage().contains("marks mutable field Box.v as immutableField"));
    }

    @Test
    void rejectsSelfTailCallTargetingDifferentFunction() {
        HirExpr.SelfTailCall badTail = new HirExpr.SelfTailCall(2, List.of(), null, INT_META);
        HirFunction fn1 = simpleFn(1, "f1", List.of(badTail));
        HirFunction fn2 = simpleFn(2, "f2", List.of(new HirExpr.Const(0, INT_META)));
        HirModule mod = emptyModule(Map.of(1, fn1, 2, fn2), Map.of());
        IllegalStateException ex =
                assertThrows(IllegalStateException.class, () -> HirVerifier.verify(mod));
        assertTrue(
                ex.getMessage().contains("SelfTailCall outside of its function #2 (enclosing #1)"));
    }

    @Test
    void rejectsUndefinedLocalInConstructorDelegateArgsAndFunctionBody() {
        HirVar deletedLocal =
                new HirVar(
                        1,
                        "x",
                        VariableKind.DEFINITION,
                        5,
                        PrimitiveKind.INT,
                        false,
                        true,
                        false,
                        true);
        ClassShape shape =
                new ClassShape(
                        ClassShape.Kind.CLASS,
                        "Foo",
                        new String[] {"val"},
                        new int[] {0},
                        new String[] {"val"},
                        new int[] {0},
                        1,
                        -1,
                        new String[0],
                        new int[0],
                        "Foo#1",
                        new String[] {"int"},
                        new String[0],
                        null);
        HirConstructor ctor =
                new HirConstructor(
                        1,
                        5,
                        false,
                        false,
                        List.of(deletedLocal),
                        List.of(),
                        0,
                        -1,
                        -1,
                        0,
                        List.of(),
                        List.of(new HirCallArg(null, new HirExpr.VarRead(deletedLocal, INT_META))),
                        null,
                        List.of(),
                        true,
                        1);
        HirClass cls =
                new HirClass(
                        1,
                        false,
                        shape,
                        "Foo",
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        new PrimitiveKind[] {PrimitiveKind.INT},
                        new int[0],
                        0,
                        Map.of(),
                        Map.of(),
                        List.of(),
                        List.of(),
                        List.of(ctor),
                        true,
                        null,
                        false,
                        0,
                        1);
        HirModule ctorMod = emptyModule(Map.of(), Map.of(1, cls));
        IllegalStateException ctorEx =
                assertThrows(IllegalStateException.class, () -> HirVerifier.verify(ctorMod));
        assertTrue(ctorEx.getMessage().contains("VarRead of undefined local x#1"));

        HirVar missingFnVar =
                new HirVar(
                        2,
                        "y",
                        VariableKind.DEFINITION,
                        1,
                        PrimitiveKind.INT,
                        false,
                        true,
                        false,
                        true);
        HirModule fnMod =
                emptyModule(
                        Map.of(
                                1,
                                simpleFn(
                                        1,
                                        "f",
                                        List.of(new HirExpr.VarRead(missingFnVar, INT_META)))),
                        Map.of());
        IllegalStateException fnEx =
                assertThrows(IllegalStateException.class, () -> HirVerifier.verify(fnMod));
        assertTrue(fnEx.getMessage().contains("VarRead of undefined local y#2"));
    }

    @Test
    void passManagerVerifiesNewModuleEvenWhenPassReportsZeroRewrites() {
        HirModule valid =
                emptyModule(
                        Map.of(1, simpleFn(1, "ok", List.of(new HirExpr.Const(1, INT_META)))),
                        Map.of());
        HirVar missing =
                new HirVar(
                        3,
                        "z",
                        VariableKind.DEFINITION,
                        1,
                        PrimitiveKind.INT,
                        false,
                        true,
                        false,
                        true);
        HirModule broken =
                emptyModule(
                        Map.of(
                                1,
                                simpleFn(1, "ok", List.of(new HirExpr.VarRead(missing, INT_META)))),
                        Map.of());
        HirPass sneakyPass =
                new HirPass() {
                    @Override
                    public String name() {
                        return "sneaky";
                    }

                    @Override
                    public Result run(HirModule module, PassContext context) {
                        return new Result(broken, 0);
                    }
                };
        PassManager pm = new PassManager(List.of(sneakyPass));
        PassContext ctx = PassContext.of(1, true, null);
        IllegalStateException ex =
                assertThrows(IllegalStateException.class, () -> pm.optimize(valid, ctx));
        assertTrue(ex.getMessage().contains("VarRead of undefined local z#3"));
    }
}
