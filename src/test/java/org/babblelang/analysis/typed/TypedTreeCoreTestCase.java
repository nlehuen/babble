package org.babblelang.analysis.typed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.Capability;
import org.babblelang.analysis.EffectSet;
import org.babblelang.analysis.Type;
import org.babblelang.effects.Effect;
import org.junit.jupiter.api.Test;

/**
 * Direct Java-value unit tests for {@code org.babblelang.analysis.typed} core records and helpers.
 */
class TypedTreeCoreTestCase {

    @Test
    void sourceSpanChecksLocationOffsetsAndContainment() {
        assertFalse(SourceSpan.UNKNOWN.hasLocation());
        assertFalse(SourceSpan.UNKNOWN.hasOffsets());
        assertFalse(SourceSpan.UNKNOWN.contains(SourceSpan.UNKNOWN));

        SourceSpan noOffsets = new SourceSpan(1, 1, 1, 10);
        assertTrue(noOffsets.hasLocation());
        assertFalse(noOffsets.hasOffsets());

        SourceSpan outer = new SourceSpan(1, 1, 3, 5, 0, 20);
        SourceSpan inner = new SourceSpan(2, 1, 2, 5, 5, 15);
        SourceSpan outside = new SourceSpan(3, 6, 4, 1, 21, 30);

        assertTrue(outer.hasOffsets());
        assertTrue(outer.contains(inner));
        assertTrue(outer.contains(outer));
        assertFalse(inner.contains(outer));
        assertFalse(outer.contains(outside));
        assertFalse(outer.contains(noOffsets));
        assertFalse(outer.contains(null));
    }

    @Test
    void compactSourceTextStripsWhitespaceAndBabbleCommentsPreservingFloorDivAndStrings() {
        String src =
                "a // b ;; line comment\n"
                        + "+ \"a // ;; \\\"x\\\"\" + 'c' ;;( block\n"
                        + "comment ;;) + d";
        TypedProgramTree tree =
                new TypedProgramTree(
                        1,
                        src,
                        null,
                        List.of(),
                        null,
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        new boolean[0],
                        List.of(),
                        Map.of(),
                        Map.of(),
                        TypedTypingFacts.EMPTY);

        assertNull(tree.compactSourceText(null));
        assertNull(tree.compactSourceText(SourceSpan.UNKNOWN));
        assertEquals(
                "a//b+\"a // ;; \\\"x\\\"\"+'c'+d",
                tree.compactSourceText(new SourceSpan(1, 1, 3, 15, 0, src.length() - 1)));
        assertNull(tree.compactSourceText(new SourceSpan(1, 1, 1, 1, 10, 5)));

        TypedExpr varRef =
                new TypedExpr.VarRef(
                        1,
                        null,
                        "foo",
                        TypedExpr.VarRefKind.LOCAL,
                        false,
                        false,
                        false,
                        Type.INT,
                        Capability.DEFAULT,
                        SourceSpan.UNKNOWN,
                        null);
        assertEquals("foo", tree.exprLabel(varRef));
        assertEquals("", tree.exprLabel(null));
        assertEquals(
                "this",
                tree.exprLabel(
                        new TypedExpr.ThisRef(
                                2,
                                1,
                                null,
                                false,
                                Type.ANY,
                                Capability.DEFAULT,
                                SourceSpan.UNKNOWN,
                                null)));
        assertEquals(
                "super",
                tree.exprLabel(
                        new TypedExpr.SuperRef(
                                3,
                                null,
                                null,
                                null,
                                -1,
                                null,
                                null,
                                Type.ANY,
                                Capability.DEFAULT,
                                SourceSpan.UNKNOWN,
                                null)));
        assertEquals(
                "recurse",
                tree.exprLabel(
                        new TypedExpr.RecurseRef(
                                4,
                                1,
                                null,
                                Type.ANY,
                                Capability.DEFAULT,
                                SourceSpan.UNKNOWN,
                                null)));
        assertEquals(
                "42",
                tree.exprLabel(
                        new TypedExpr.Literal(
                                5,
                                TypedExpr.LiteralKind.INT,
                                42,
                                "42",
                                Type.INT,
                                Capability.DEFAULT,
                                SourceSpan.UNKNOWN,
                                null)));
    }

    @Test
    void parsedEffectPrefixConvertsToEffectSet() {
        assertEquals(EffectSet.EMPTY, ParsedEffectPrefix.EMPTY.toEffectSet());

        ParsedEffectPrefix pureUnique =
                new ParsedEffectPrefix(
                        EnumSet.of(Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC),
                        true,
                        true,
                        false,
                        true,
                        true,
                        false,
                        false,
                        true,
                        Set.of("f"),
                        Set.of(0));
        EffectSet fx = pureUnique.toEffectSet();
        assertFalse(fx.isPure());
        assertTrue(fx.isHermetic());
        assertTrue(fx.isDeterministic());
        assertTrue(fx.mutThis());
        assertTrue(fx.uniqueResult());
        assertTrue(fx.axiomatic());
    }

    @Test
    void typedLoweringDataStoresAndQueriesAllEffectAndNarrowingFlags() {
        TypedLoweringData data = new TypedLoweringData();
        assertFalse(data.isTryFinallyNothrow(7));
        data.markTryFinallyNothrow(7);
        assertTrue(data.isTryFinallyNothrow(7));

        assertFalse(data.isLogicRightNarrowed(9));
        data.markLogicRightNarrowed(9);
        assertTrue(data.isLogicRightNarrowed(9));

        assertFalse(data.isExprUnique(11));
        data.markExprUnique(11);
        assertTrue(data.isExprUnique(11));

        data.setCallableEffects(3, EffectSet.IO_DECLARED);
        assertEquals(EffectSet.IO_DECLARED, data.callableEffects(3));

        data.setCallEffects(5, EffectSet.IO_DECLARED);
        assertEquals(EffectSet.IO_DECLARED, data.callEffects(5));

        data.setForEffects(8, EffectSet.IO_DECLARED);
        assertEquals(EffectSet.IO_DECLARED, data.forEffects(8));

        data.setExprKind(1, org.babblelang.analysis.PrimitiveKind.INT);
        data.setExprKind(2, org.babblelang.analysis.PrimitiveKind.NONE);
        data.setExprKind(3, null);
        assertEquals(org.babblelang.analysis.PrimitiveKind.INT, data.exprKind(1));
        assertEquals(org.babblelang.analysis.PrimitiveKind.NONE, data.exprKind(2));

        data.setNumericWidening(1, 0);
        data.setNumericWidening(1, 6);
        data.setNumericWidening(1, 2);
        data.setNumericWidening(1, 5);
        assertEquals(5, data.numericWidening(1));

        data.setWasmImports(null);
        assertTrue(data.wasmImports().isEmpty());
        data.setIsIntersectionTargets(1, null);
        data.setIsIntersectionTargets(1, List.of());
        assertTrue(data.isIntersectionTargets(1).isEmpty());
        data.setJavaInterfaces(1, null);
        data.setJavaInterfaces(1, List.of());
        data.setJavaInterfaces(1, List.of(Runnable.class));
        assertEquals(List.of(Runnable.class), data.javaInterfaces(1));

        BindingId bid = new BindingId(1, "x", BindingId.BindingKind.LOCAL_DEF);
        data.markDefinitelyDefinedBinding(null);
        data.markDefinitelyDefinedBinding(bid);
        assertFalse(data.isDefinitelyDefinedBinding(null));
        assertTrue(data.isDefinitelyDefinedBinding(bid));
        data.setBindingKind(null, org.babblelang.analysis.PrimitiveKind.INT);
        data.setBindingKind(bid, org.babblelang.analysis.PrimitiveKind.INT);
        assertEquals(org.babblelang.analysis.PrimitiveKind.INT, data.bindingKind(bid));
        data.setBindingWidenRank(null, 3);
        data.setBindingWidenRank(bid, 3);
        assertEquals(3, data.bindingWidenRank(bid));
        data.setDirectMethodCallableId(4, 0);
        data.setDirectMethodCallableId(4, 9);
        assertEquals(9, data.directMethodCallableId(4));
        data.setBabbleCallTarget(4, 0, null);
        data.setBabbleCallTarget(4, 12, null);
        assertEquals(12, data.babbleCallTarget(4));

        assertTrue(TypedTreeWalk.copyList(null).isEmpty());
        assertTrue(TypedTreeWalk.copySet(null).isEmpty());
        assertTrue(TypedTreeWalk.copyMap(null).isEmpty());
        assertEquals(0, TypedTreeWalk.copyBools(null).length);
        assertEquals(1, TypedTreeWalk.copyBools(new boolean[] {true}).length);
        TypedTreeWalk.forEachChild(null, e -> {});
        TypedTreeWalk.forEachPatternExpr(null, e -> {});

        assertTrue(Capability.CONST_UNIQUE.isConst());
        assertTrue(Capability.CONST_UNIQUE.isUnique());
        assertTrue(Capability.MUT_BORROWED.isMut());
        assertTrue(Capability.MUT_BORROWED.isBorrowed());
        assertTrue(Capability.CONST_SHARED.isShared());
        assertEquals(Capability.MUT_UNIQUE, Capability.ofParamModifiers(false, false, true));
        assertEquals(Capability.MUT_SHARED, Capability.ofParamModifiers(true, true, false));
        assertEquals(Capability.CONST_SHARED, Capability.ofParamModifiers(false, true, false));
        assertEquals(Capability.MUT_BORROWED, Capability.ofParamModifiers(true, false, false));
        assertEquals(Capability.CONST_BORROWED, Capability.ofParamModifiers(false, false, false));
    }
}
