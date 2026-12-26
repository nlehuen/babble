package org.babblelang.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.jr.ob.JSON;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Verifies {@code BIP086-I11} runtime hardening and {@link BabbleCoreOracle} upgrades:
 *
 * <ul>
 *   <li>Per-server {@code fnHeap} cleanup via {@link BabbleLspHost#close()}
 *   <li>LSP 3.17 pull diagnostic {@code resultId} and {@code "unchanged"} cache hits
 *   <li>Batched incremental {@code didChange} edits &amp; direct {@code semanticTokens}
 *   <li>Last-good {@link TypedTreeOffsetIndex}, real {@code BIP053} capabilities on hover, and Java
 *       instance member completions
 * </ul>
 */
class LspHardeningAndOracleP11TestCase {

    @Test
    void closingHostReleasesFnHeapSlots(@TempDir Path tmp) {
        WorkspaceDiscovery.WorkspaceLayout layout =
                WorkspaceDiscovery.discover(tmp, List.of(), List.of());
        int before = BabbleLspHost.fnHeapSize();
        try (BabbleLspHost host = new BabbleLspHost(layout, false, true)) {
            assertTrue(BabbleLspHost.fnHeapSize() > before);
        }
        assertEquals(before, BabbleLspHost.fnHeapSize(), "fnHeap entries must be freed on close()");
    }

    @Test
    @SuppressWarnings("unchecked")
    void pullDiagnosticsReturnResultIdAndUnchangedOnCacheHit(@TempDir Path tmp) throws Exception {
        WorkspaceDiscovery.WorkspaceLayout layout =
                WorkspaceDiscovery.discover(tmp, List.of(), List.of());
        try (BabbleLspHost host = new BabbleLspHost(layout, false, true)) {
            host.handleLspMessage(
                    """
                    {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"capabilities":{}}}
                    """);
            String uri = tmp.resolve("pull.ba").toUri().toString();
            host.handleLspMessage(
                    JSON.std.asString(
                            Map.of(
                                    "jsonrpc",
                                    "2.0",
                                    "method",
                                    "textDocument/didOpen",
                                    "params",
                                    Map.of(
                                            "textDocument",
                                            Map.of(
                                                    "uri",
                                                    uri,
                                                    "languageId",
                                                    "babble",
                                                    "version",
                                                    1,
                                                    "text",
                                                    "def a = 1 + 2\n")))));
            String firstResp =
                    host.handleLspMessage(
                            JSON.std.asString(
                                    Map.of(
                                            "jsonrpc",
                                            "2.0",
                                            "id",
                                            2,
                                            "method",
                                            "textDocument/diagnostic",
                                            "params",
                                            Map.of("textDocument", Map.of("uri", uri)))));
            Map<String, Object> r1 =
                    (Map<String, Object>) JSON.std.mapFrom(firstResp).get("result");
            assertEquals("full", r1.get("kind"));
            String resultId = String.valueOf(r1.get("resultId"));
            assertNotNull(resultId);

            String secondResp =
                    host.handleLspMessage(
                            JSON.std.asString(
                                    Map.of(
                                            "jsonrpc",
                                            "2.0",
                                            "id",
                                            3,
                                            "method",
                                            "textDocument/diagnostic",
                                            "params",
                                            Map.of(
                                                    "textDocument",
                                                    Map.of("uri", uri),
                                                    "previousResultId",
                                                    resultId))));
            Map<String, Object> r2 =
                    (Map<String, Object>) JSON.std.mapFrom(secondResp).get("result");
            assertEquals("unchanged", r2.get("kind"));
            assertEquals(resultId, r2.get("resultId"));

            // Batched incremental edits on same line + semantic tokens raw JSON
            host.handleLspMessage(
                    JSON.std.asString(
                            Map.of(
                                    "jsonrpc",
                                    "2.0",
                                    "method",
                                    "textDocument/didChange",
                                    "params",
                                    Map.of(
                                            "textDocument",
                                            Map.of("uri", uri, "version", 2),
                                            "contentChanges",
                                            List.of(
                                                    Map.of(
                                                            "range",
                                                            Map.of(
                                                                    "start",
                                                                    Map.of(
                                                                            "line",
                                                                            0,
                                                                            "character",
                                                                            8),
                                                                    "end",
                                                                    Map.of(
                                                                            "line",
                                                                            0,
                                                                            "character",
                                                                            9)),
                                                            "text",
                                                            "10"),
                                                    Map.of(
                                                            "range",
                                                            Map.of(
                                                                    "start",
                                                                    Map.of(
                                                                            "line",
                                                                            0,
                                                                            "character",
                                                                            13),
                                                                    "end",
                                                                    Map.of(
                                                                            "line",
                                                                            0,
                                                                            "character",
                                                                            14)),
                                                            "text",
                                                            "20"))))));
            String tokResp =
                    host.handleLspMessage(
                            JSON.std.asString(
                                    Map.of(
                                            "jsonrpc",
                                            "2.0",
                                            "id",
                                            4,
                                            "method",
                                            "textDocument/semanticTokens/full",
                                            "params",
                                            Map.of("textDocument", Map.of("uri", uri)))));
            Map<String, Object> tokRes =
                    (Map<String, Object>) JSON.std.mapFrom(tokResp).get("result");
            List<Object> data = (List<Object>) tokRes.get("data");
            assertTrue(data.size() >= 10 && data.size() % 5 == 0);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void oracleRetainsLastGoodIndexReportsCapabilitiesAndJavaInstanceMembers(@TempDir Path tmp)
            throws Exception {
        WorkspaceDiscovery.WorkspaceLayout layout =
                WorkspaceDiscovery.discover(tmp, List.of(), List.of());
        try (BabbleLspHost host = new BabbleLspHost(layout, true, true)) {
            host.handleLspMessage(
                    """
                    {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"capabilities":{}}}
                    """);
            String uri = tmp.resolve("oracle_p11.ba").toUri().toString();
            String validSrc =
                    """
                    def sb = java.lang.StringBuilder()
                    println(sb.length())
                    def f = fn (xs: mut unique list of int): int -> (xs.size())
                    """;
            host.handleLspMessage(
                    JSON.std.asString(
                            Map.of(
                                    "jsonrpc",
                                    "2.0",
                                    "method",
                                    "textDocument/didOpen",
                                    "params",
                                    Map.of(
                                            "textDocument",
                                            Map.of(
                                                    "uri",
                                                    uri,
                                                    "languageId",
                                                    "babble",
                                                    "version",
                                                    1,
                                                    "text",
                                                    validSrc)))));
            // Trigger oracle analysis once to populate last-good index
            String hoverJson = host.oracle().hoverAtJson(uri, 3, 13);
            assertNotNull(hoverJson);
            Map<String, Object> hoverMap = JSON.std.mapFrom(hoverJson);
            assertEquals("mut unique", hoverMap.get("capability"));

            // Java instance completions on `sb` (java.lang.StringBuilder)
            String compJson = host.oracle().completionsAtJson(uri, 2, 12, "sb");
            List<?> items = JSON.std.listFrom(compJson);
            assertTrue(
                    items.stream()
                            .anyMatch(o ->
                                    o instanceof Map<?, ?> m && "append".equals(m.get("name"))),
                    "Expected Java instance method 'append' on StringBuilder, got: "
                            + items.size());

            // Now introduce a transient syntax error: last-good index still serves hover
            host.handleLspMessage(
                    JSON.std.asString(
                            Map.of(
                                    "jsonrpc",
                                    "2.0",
                                    "method",
                                    "textDocument/didChange",
                                    "params",
                                    Map.of(
                                            "textDocument",
                                            Map.of("uri", uri, "version", 2),
                                            "contentChanges",
                                            List.of(
                                                    Map.of(
                                                            "text",
                                                            validSrc + "def broken = ("))))));
            assertNotNull(
                    host.oracle().hoverAtJson(uri, 2, 13),
                    "Expected last-good TypedTreeOffsetIndex to survive transient syntax error");
        }
    }
}
