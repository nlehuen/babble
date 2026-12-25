package org.babblelang.syntax;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.babblelang.format.BabbleFormatHost;
import org.junit.jupiter.api.Test;

/**
 * Fuzz & recovery tests for the shared resilient pure-Babble Pratt parser ({@code
 * babble/syntax/parser_resilient.ba}, {@code BIP086-D3}).
 */
class ResilientParserTestCase {

    @Test
    void parsesValidBabbleWithZeroErrorsAndPreservesComments() {
        String src =
                """
                # Doc comment on Point
                export def Point = record (x: int, y: int) (
                    # Computes squared norm
                    def norm2 = fn (): int -> (this.x * this.x + this.y * this.y)
                )
                def p = Point(3, 4)
                """;
        String summary = BabbleFormatHost.parseResilientSummary(src);
        String[] parts = summary.split(":");
        assertEquals(3, parts.length);
        int exprs = Integer.parseInt(parts[0]);
        int errors = Integer.parseInt(parts[1]);
        int comments = Integer.parseInt(parts[2]);
        assertEquals(2, exprs, "Expected 2 top-level defs");
        assertEquals(0, errors, "Expected 0 parse errors on valid source");
        assertEquals(2, comments, "Expected 2 comments preserved in trivia");
    }

    @Test
    void recoversAcrossEveryPrefixTruncationWithoutCrashingOrHanging() {
        List<String> corpora =
                List.of(
                        """
                        # Helper class
                        export def Vec = record (x: double, y: double) (
                            def scale = fn (k: double): Vec -> (Vec(this.x * k, this.y * k))
                        )
                        def v = Vec(1.0, 2.0)
                        def w = v.scale(3.0)
                        """,
                        """
                        def classify = fn (n: int): string -> (
                            match n
                                case 0 then ("zero")
                                case < 0 then ("neg")
                                else ("pos")
                        )
                        def out = classify(42)
                        """,
                        """
                        def items = list of int (1, 2, 3)
                        for x in items do (
                            if x > 1 then (println(x))
                        )
                        """);

        for (String full : corpora) {
            for (int len = 0; len <= full.length(); len++) {
                String prefix = full.substring(0, len);
                String summary = BabbleFormatHost.parseResilientSummary(prefix);
                assertNotNull(summary, "Null summary at prefix len " + len);
                String[] parts = summary.split(":");
                assertEquals(3, parts.length, "Malformed summary: " + summary);
                assertTrue(Integer.parseInt(parts[0]) >= 0);
                assertTrue(Integer.parseInt(parts[1]) >= 0);
            }
        }
    }

    @Test
    void recoversAfterBrokenStatementAndIncompleteMemberAccess() {
        String broken =
                """
                def a = 1 +
                def b = a.
                def c: int = 42
                """;
        String summary = BabbleFormatHost.parseResilientSummary(broken);
        String[] parts = summary.split(":");
        int exprs = Integer.parseInt(parts[0]);
        int errors = Integer.parseInt(parts[1]);
        assertTrue(exprs >= 2, "Expected partial AST expressions preserved, got: " + summary);
        assertTrue(errors >= 1, "Expected at least 1 syntax error reported, got: " + summary);
    }
}
