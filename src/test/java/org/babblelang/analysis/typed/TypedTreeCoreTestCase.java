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
    }
}
