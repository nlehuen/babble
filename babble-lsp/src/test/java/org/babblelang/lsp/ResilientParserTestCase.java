package org.babblelang.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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
        String summary = BabbleLspHost.parseResilientSummary(src);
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
                String summary = BabbleLspHost.parseResilientSummary(prefix);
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
        String summary = BabbleLspHost.parseResilientSummary(broken);
        String[] parts = summary.split(":");
        int exprs = Integer.parseInt(parts[0]);
        int errors = Integer.parseInt(parts[1]);
        assertTrue(exprs >= 2, "Expected partial AST expressions preserved, got: " + summary);
        assertTrue(errors >= 1, "Expected at least 1 syntax error reported, got: " + summary);
    }

    @Test
    void destructurePatternWithNestedDefParsesCleanly() {
        String valid =
                """
                def Point = record (x: int, y: int)
                def p = Point(3, 4)
                def tag = match p
                    case is Point(3, def y) then ("y=" + y)
                    else ("other")
                """;
        String summary = BabbleLspHost.parseResilientSummary(valid);
        assertEquals("3:0:0", summary, "Expected 0 parse errors on destructuring pattern with def");
    }

    @Test
    void incompleteCallProvidesLiveSignatureHelpWithoutClosingParen(@TempDir Path dir) {
        String uri = dir.resolve("sig.ba").toUri().toString();
        String src =
                """
                def add = fn (a: int, b: string): int -> (a)
                def r = add(1, \
                """;
        WorkspaceDiscovery.WorkspaceLayout layout =
                WorkspaceDiscovery.discover(dir, List.of(), List.of());
        BabbleLspHost host = new BabbleLspHost(layout, false, false);
        host.handleLspMessage(
                """
                {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"rootUri":null,"capabilities":{}}}
                """);
        host.handleLspMessage(
                """
                {"jsonrpc":"2.0","method":"textDocument/didOpen","params":{"textDocument":{"uri":"%s","languageId":"babble","version":1,"text":%s}}}
                """
                        .formatted(uri, toJsonString(src)));
        String resp =
                host.handleLspMessage(
                        """
                        {"jsonrpc":"2.0","id":2,"method":"textDocument/signatureHelp","params":{"textDocument":{"uri":"%s"},"position":{"line":1,"character":15}}}
                        """
                                .formatted(uri));
        assertNotNull(resp);
        assertFalse(resp.isEmpty());
        assertTrue(resp.contains("a: int"), "Expected parameter a: int in signatureHelp: " + resp);
        assertTrue(
                resp.contains("b: string"),
                "Expected parameter b: string in signatureHelp: " + resp);
        assertTrue(
                resp.contains("\"activeParameter\":1"),
                "Expected activeParameter=1 after comma: " + resp);
    }

    @Test
    void recoversMalformedFnClassMatchAndTypeHeadersPreservingSymbols(@TempDir Path dir) {
        String uri = dir.resolve("recover.ba").toUri().toString();
        String src =
                """
                def Point = record (x: int, y: ) (
                    def getX = fn (): int -> (this.x)
                )
                def brokenFn = fn (a: int, b: ): int -> (a)
                def m = fn (n: int): string -> (
                    match n
                        case + then ("bad")
                        case 1 then ("one")
                        else ("other")
                )
                def after: int = 99
                """;
        String summary = BabbleLspHost.parseResilientSummary(src);
        String[] parts = summary.split(":");
        int exprs = Integer.parseInt(parts[0]);
        int errors = Integer.parseInt(parts[1]);
        assertEquals(
                4, exprs, "Expected all 4 top-level defs preserved across errors, got: " + summary);
        assertTrue(errors >= 3, "Expected >=3 syntax errors recorded, got: " + summary);

        WorkspaceDiscovery.WorkspaceLayout layout =
                WorkspaceDiscovery.discover(dir, List.of(), List.of());
        BabbleLspHost host = new BabbleLspHost(layout, false, false);
        host.handleLspMessage(
                """
                {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"rootUri":null,"capabilities":{}}}
                """);
        host.handleLspMessage(
                """
                {"jsonrpc":"2.0","method":"textDocument/didOpen","params":{"textDocument":{"uri":"%s","languageId":"babble","version":1,"text":%s}}}
                """
                        .formatted(uri, toJsonString(src)));
        String resp =
                host.handleLspMessage(
                        """
                        {"jsonrpc":"2.0","id":2,"method":"textDocument/documentSymbol","params":{"textDocument":{"uri":"%s"}}}
                        """
                                .formatted(uri));
        assertNotNull(resp);
        assertTrue(resp.contains("\"Point\""), "Expected Point symbol preserved: " + resp);
        assertTrue(resp.contains("\"getX\""), "Expected getX method preserved: " + resp);
        assertTrue(resp.contains("\"brokenFn\""), "Expected brokenFn preserved: " + resp);
        assertTrue(resp.contains("\"after\""), "Expected trailing symbol after preserved: " + resp);
    }

    private static String toJsonString(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') sb.append("\\\\");
            else if (c == '"') sb.append("\\\"");
            else if (c == '\n') sb.append("\\n");
            else if (c == '\r') sb.append("\\r");
            else if (c == '\t') sb.append("\\t");
            else sb.append(c);
        }
        return sb.append('"').toString();
    }
}
