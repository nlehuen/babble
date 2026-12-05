package org.babblelang.analysis.typed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.Type;
import org.junit.jupiter.api.Test;

/** Unit tests for backward {@link Liveness} over {@link TypedExpr} ({@code BIP053-P2}). */
class LivenessTestCase {

    private static BindingId local(int id, String name) {
        return new BindingId(id, name, BindingId.BindingKind.LOCAL_VAR);
    }

    private static BindingId param(int id, String name) {
        return new BindingId(id, name, BindingId.BindingKind.PARAM);
    }

    private static TypedExpr.Literal litInt(int id, int v) {
        return new TypedExpr.Literal(
                id,
                TypedExpr.LiteralKind.INT,
                v,
                Integer.toString(v),
                Type.INT,
                SourceSpan.UNKNOWN,
                null);
    }

    private static TypedExpr.VarRef varRef(int id, BindingId b) {
        return new TypedExpr.VarRef(
                id,
                b,
                b.name(),
                TypedExpr.VarRefKind.LOCAL,
                true,
                false,
                false,
                Type.INT,
                SourceSpan.UNKNOWN,
                null);
    }

    private static TypedExpr.Block block(int id, List<TypedExpr> stmts, BindingId... declared) {
        return new TypedExpr.Block(
                id,
                stmts,
                false,
                false,
                List.of(declared),
                List.of(),
                new boolean[0],
                false,
                Type.INT,
                SourceSpan.UNKNOWN,
                null);
    }

    private static TypedExpr.LocalDecl decl(int id, BindingId b, TypedExpr init) {
        return new TypedExpr.LocalDecl(
                id,
                b,
                b.name(),
                null,
                -1,
                -1,
                Type.INT,
                true,
                false,
                false,
                init,
                SourceSpan.UNKNOWN,
                Type.INT,
                SourceSpan.UNKNOWN,
                null);
    }

    private static TypedExpr.Assign assign(int id, BindingId b, String compoundOp, TypedExpr rhs) {
        return new TypedExpr.Assign(
                id,
                b,
                b.name(),
                compoundOp,
                null,
                rhs,
                SourceSpan.UNKNOWN,
                Type.INT,
                SourceSpan.UNKNOWN,
                null);
    }

    private static TypedExpr.CallArg arg(TypedExpr expr) {
        return new TypedExpr.CallArg(null, false, expr, SourceSpan.UNKNOWN, null, null, null, null);
    }

    private static TypedExpr.CallBabble call(int id, int targetCallableId, TypedExpr... args) {
        return new TypedExpr.CallBabble(
                id,
                targetCallableId,
                null,
                SourceSpan.UNKNOWN,
                false,
                false,
                -1,
                -1,
                java.util.Arrays.stream(args).map(LivenessTestCase::arg).toList(),
                null,
                List.of(),
                Type.INT,
                SourceSpan.UNKNOWN,
                null);
    }

    @Test
    void testSequentialUseKillDeadAfterLastUseAndCompoundAssign() {
        BindingId x = local(1, "x");
        BindingId y = local(2, "y");
        // def x = 1; def y = x; x += 2; x = 10; y
        TypedExpr s1 = decl(10, x, litInt(11, 1));
        TypedExpr s2 = decl(20, y, varRef(21, x));
        TypedExpr s3 = assign(30, x, "+", litInt(31, 2)); // compound reads x; after s3 x is killed
        TypedExpr s4 = assign(40, x, null, litInt(41, 10)); // plain assign kills x
        TypedExpr s5 = varRef(50, y);

        Liveness.Result res = Liveness.analyzeExpr(null, block(1, List.of(s1, s2, s3, s4, s5)));
        assertTrue(res.isLiveAfter(10, x));
        assertFalse(res.isLiveAfter(10, y));
        // After s2, y is live (for s5) and x is live (for compound s3)
        assertEquals(Set.of(x, y), res.liveBindingsAfter(20));
        // After s3, x is killed by plain assign s4, only y remains live
        assertFalse(res.isLiveAfter(30, x));
        assertTrue(res.isLiveAfter(30, y));
        // After s5, nothing is live
        assertEquals(Set.of(), res.liveBindingsAfter(50));
        assertEquals(Set.of(), res.entryLiveBindings());

        Set<BindingId> visited = new LinkedHashSet<>();
        res.forEachLiveAfter(20, visited::add);
        assertEquals(Set.of(x, y), visited);
    }

    @Test
    void testIfAndMatchWithGuardAndPatternBindings() {
        BindingId cond = param(1, "c");
        BindingId a = param(2, "a");
        BindingId b = param(3, "b");
        BindingId patVar = local(4, "p");

        TypedExpr ifExpr =
                new TypedExpr.If(
                        10,
                        varRef(11, cond),
                        varRef(12, a),
                        varRef(13, b),
                        Type.INT,
                        SourceSpan.UNKNOWN,
                        null);
        Liveness.Result ifRes = Liveness.analyzeExpr(null, ifExpr);
        assertEquals(Set.of(a, b), ifRes.liveBindingsAfter(11));
        assertEquals(Set.of(cond, a, b), ifRes.entryLiveBindings());

        TypedPattern bindPat =
                new TypedPattern.Bind(
                        1,
                        patVar,
                        "p",
                        Type.INT,
                        false,
                        null,
                        false,
                        null,
                        SourceSpan.UNKNOWN,
                        null);
        TypedExpr.TypedMatchArm arm =
                new TypedExpr.TypedMatchArm(
                        bindPat,
                        List.of(patVar),
                        varRef(22, a),
                        varRef(23, patVar),
                        SourceSpan.UNKNOWN,
                        null);
        TypedExpr.TypedMatchElse elseArm =
                new TypedExpr.TypedMatchElse(null, varRef(24, b), SourceSpan.UNKNOWN, null);
        TypedExpr matchExpr =
                new TypedExpr.Match(
                        20,
                        varRef(21, cond),
                        List.of(arm),
                        elseArm,
                        true,
                        Type.INT,
                        SourceSpan.UNKNOWN,
                        null);
        Liveness.Result matchRes = Liveness.analyzeExpr(null, matchExpr);
        // After scrutinee (21), a and b are live, while patVar is killed by pattern binding
        assertEquals(Set.of(a, b), matchRes.liveBindingsAfter(21));
        assertFalse(matchRes.isLiveAfter(21, patVar));
        assertEquals(Set.of(cond, a, b), matchRes.entryLiveBindings());
    }

    @Test
    void testWhileForAndNestedLoopIdBreakContinue() {
        LoopId outerLoop = new LoopId(1);
        LoopId innerLoop = new LoopId(2);
        BindingId a = param(1, "a");
        BindingId b = param(2, "b");
        BindingId afterVar = param(3, "afterVar");
        BindingId item = local(4, "item");

        // Outer while (a) { inner for (item in b) { if (item) break outerLoop else continue
        // outerLoop } }; afterVar
        TypedExpr brkOuter =
                new TypedExpr.Break(30, outerLoop, null, Type.NULL, SourceSpan.UNKNOWN, null);
        TypedExpr contOuter =
                new TypedExpr.Continue(31, outerLoop, Type.NULL, SourceSpan.UNKNOWN, null);
        TypedExpr innerIf =
                new TypedExpr.If(
                        32,
                        varRef(33, item),
                        brkOuter,
                        contOuter,
                        Type.NULL,
                        SourceSpan.UNKNOWN,
                        null);
        TypedExpr innerFor =
                new TypedExpr.For(
                        20,
                        innerLoop,
                        item,
                        "item",
                        Type.INT,
                        varRef(21, b),
                        TypedExpr.ForProtocol.RANGE,
                        null,
                        Type.INT,
                        0,
                        null,
                        null,
                        innerIf,
                        Type.NULL,
                        SourceSpan.UNKNOWN,
                        null);
        TypedExpr outerWhile =
                new TypedExpr.While(
                        10,
                        outerLoop,
                        varRef(11, a),
                        innerFor,
                        false,
                        Type.NULL,
                        SourceSpan.UNKNOWN,
                        null);
        TypedExpr prog = block(1, List.of(outerWhile, varRef(40, afterVar)));

        Liveness.Result res = Liveness.analyzeExpr(null, prog);
        // break outerLoop targets post-outerWhile where afterVar is live (and a, b are dead)
        assertEquals(Set.of(afterVar), res.liveBindingsAfter(30));
        // continue outerLoop targets outer header where a, b, and afterVar are live
        assertTrue(res.isLiveAfter(31, a));
        assertTrue(res.isLiveAfter(31, b));
        assertTrue(res.isLiveAfter(31, afterVar));
        // For loop binding item does not leak before innerFor
        assertFalse(res.isLiveAfter(21, item));
    }

    @Test
    void testTryCatchFinallyLiveAcrossThrowAndReturnThroughFinally() {
        BindingId c = param(1, "c");
        BindingId d = param(2, "d");
        BindingId x = local(3, "x");
        BindingId err = local(4, "e");

        // try { x = 1; mayThrow(); return 0 } catch (e) { c } finally { d }
        TypedExpr s1 = assign(10, x, null, litInt(11, 1));
        TypedExpr mayThrow = call(12, 99);
        TypedExpr ret =
                new TypedExpr.Return(13, 0, litInt(14, 0), Type.INT, SourceSpan.UNKNOWN, null);
        TypedExpr tryBody = block(15, List.of(s1, mayThrow, ret));
        TypedExpr.TypedCatch catchClause =
                new TypedExpr.TypedCatch(
                        1, err, "e", false, Type.ANY, varRef(20, c), SourceSpan.UNKNOWN, null);
        TypedExpr tryExpr =
                new TypedExpr.Try(
                        1,
                        tryBody,
                        List.of(catchClause),
                        varRef(30, d),
                        Type.INT,
                        SourceSpan.UNKNOWN,
                        null);

        Liveness.Result res = Liveness.analyzeExpr(null, tryExpr);
        // After return (13), finally (d) still runs, so d is live (c is not)
        assertTrue(res.isLiveAfter(13, d));
        assertFalse(res.isLiveAfter(13, c));
        // At mayThrow (12), both catch (c) and finally (d) can run
        assertTrue(res.isLiveAfter(12, c));
        assertTrue(res.isLiveAfter(12, d));
        // After s1 (10), both c and d are live because mayThrow follows
        assertTrue(res.isLiveAfter(10, c));
        assertTrue(res.isLiveAfter(10, d));
        // Catch binding err is killed before catch
        assertFalse(res.entryLiveBindings().contains(err));
    }

    @Test
    void testLambdaAndLocalTypeCapturesAndLiterallyAndTopLevel() {
        BindingId cap = param(1, "cap");
        TypedCallable lamCallable =
                new TypedCallable(
                        7,
                        TypedCallable.CallableKind.FUNCTION,
                        "lam",
                        null,
                        Type.INT,
                        false,
                        List.of(),
                        0,
                        -1,
                        -1,
                        false,
                        -1,
                        0,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false,
                        -1,
                        1,
                        SourceSpan.UNKNOWN,
                        List.of(),
                        null,
                        Set.of(),
                        Map.of(),
                        Map.of(),
                        List.of(),
                        List.of(cap),
                        false,
                        List.of(),
                        new boolean[0],
                        varRef(50, cap),
                        SourceSpan.UNKNOWN,
                        null);
        TypedExpr lam = new TypedExpr.Lambda(10, 7, Type.ANY, SourceSpan.UNKNOWN, null);
        TypedExpr litWrap = new TypedExpr.Literally(11, lam, Type.ANY, SourceSpan.UNKNOWN, null);
        TypedExpr before = litInt(9, 42);
        TypedProgramTree tree =
                new TypedProgramTree(
                        List.of(),
                        List.of(lamCallable),
                        List.of(before, litWrap),
                        List.of(),
                        List.of(),
                        new boolean[0],
                        List.of(),
                        Map.of());

        Liveness.Result topRes = Liveness.analyzeTopLevel(tree);
        assertTrue(topRes.isLiveAfter(9, cap));
        assertFalse(topRes.isLiveAfter(10, cap));
        assertEquals(Set.of(cap), topRes.entryLiveBindings());
    }
}
