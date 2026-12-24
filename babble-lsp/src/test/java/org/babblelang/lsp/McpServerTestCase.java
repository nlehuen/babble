package org.babblelang.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.jr.ob.JSON;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests the strictly read-only MCP server ({@code babble -mcp}, {@code BIP086-D9}): verifies all 9
 * tools over newline-delimited JSON-RPC stdio and confirms zero disk mutations.
 */
class McpServerTestCase {

    @Test
    @SuppressWarnings("unchecked")
    void allNineReadOnlyMcpToolsWorkAndNeverMutateDisk(@TempDir Path tmp) throws Exception {
        Path file = tmp.resolve("sample.ba");
        String originalSrc =
                """
                # Greets a user.
                export def greet = fn (name: string): string -> ("hi " + name)
                def msg = greet("world")
                """;
        Files.writeString(file, originalSrc, StandardCharsets.UTF_8);
        String uri = file.toUri().toString();

        WorkspaceDiscovery.WorkspaceLayout layout =
                WorkspaceDiscovery.discover(tmp, List.of(), List.of());
        BabbleLspHost host = new BabbleLspHost(layout, true, false);

        List<Map<String, Object>> reqs =
                List.of(
                        Map.of(
                                "jsonrpc",
                                "2.0",
                                "id",
                                1,
                                "method",
                                "initialize",
                                "params",
                                Map.of()),
                        Map.of(
                                "jsonrpc",
                                "2.0",
                                "id",
                                2,
                                "method",
                                "tools/list",
                                "params",
                                Map.of()),
                        Map.of(
                                "jsonrpc",
                                "2.0",
                                "id",
                                3,
                                "method",
                                "tools/call",
                                "params",
                                Map.of(
                                        "name",
                                        "babble_diagnostics",
                                        "arguments",
                                        Map.of("uri", uri))),
                        Map.of(
                                "jsonrpc",
                                "2.0",
                                "id",
                                4,
                                "method",
                                "tools/call",
                                "params",
                                Map.of(
                                        "name",
                                        "babble_hover",
                                        "arguments",
                                        Map.of("uri", uri, "line", 2, "character", 12))),
                        Map.of(
                                "jsonrpc",
                                "2.0",
                                "id",
                                5,
                                "method",
                                "tools/call",
                                "params",
                                Map.of(
                                        "name",
                                        "babble_definition",
                                        "arguments",
                                        Map.of("uri", uri, "line", 2, "character", 12))),
                        Map.of(
                                "jsonrpc",
                                "2.0",
                                "id",
                                6,
                                "method",
                                "tools/call",
                                "params",
                                Map.of(
                                        "name",
                                        "babble_references",
                                        "arguments",
                                        Map.of("uri", uri, "line", 1, "character", 12))),
                        Map.of(
                                "jsonrpc",
                                "2.0",
                                "id",
                                7,
                                "method",
                                "tools/call",
                                "params",
                                Map.of("name", "babble_symbols", "arguments", Map.of("uri", uri))),
                        Map.of(
                                "jsonrpc",
                                "2.0",
                                "id",
                                8,
                                "method",
                                "tools/call",
                                "params",
                                Map.of(
                                        "name",
                                        "babble_completions",
                                        "arguments",
                                        Map.of("uri", uri, "line", 2, "character", 12))),
                        Map.of(
                                "jsonrpc",
                                "2.0",
                                "id",
                                9,
                                "method",
                                "tools/call",
                                "params",
                                Map.of(
                                        "name",
                                        "babble_explain",
                                        "arguments",
                                        Map.of("code", "E0201"))),
                        Map.of(
                                "jsonrpc",
                                "2.0",
                                "id",
                                10,
                                "method",
                                "tools/call",
                                "params",
                                Map.of(
                                        "name",
                                        "babble_format",
                                        "arguments",
                                        Map.of("source", "def  x=1+2\n"))),
                        Map.of(
                                "jsonrpc",
                                "2.0",
                                "id",
                                11,
                                "method",
                                "tools/call",
                                "params",
                                Map.of(
                                        "name",
                                        "babble_rename_preview",
                                        "arguments",
                                        Map.of(
                                                "uri",
                                                uri,
                                                "line",
                                                1,
                                                "character",
                                                12,
                                                "newName",
                                                "hello"))));

        StringBuilder ndjson = new StringBuilder();
        for (Map<String, Object> req : reqs) {
            ndjson.append(JSON.std.asString(req)).append('\n');
        }

        ByteArrayInputStream in =
                new ByteArrayInputStream(ndjson.toString().getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        JsonRpcTransport transport = new JsonRpcTransport(host, tmp, true);
        transport.serveMcp(in, out);

        String[] lines = out.toString(StandardCharsets.UTF_8).trim().split("\n");
        assertEquals(reqs.size(), lines.length, "Expected one response per MCP request");

        // Verify tools/list exposes all 9 tools
        Map<String, Object> listResp = JSON.std.mapFrom(lines[1]);
        List<Object> tools =
                (List<Object>) ((Map<String, Object>) listResp.get("result")).get("tools");
        assertEquals(9, tools.size());

        // Verify babble_explain returned real E0201 docs
        Map<String, Object> explainResp = JSON.std.mapFrom(lines[8]);
        String explainText = extractToolText(explainResp);
        assertTrue(
                explainText.contains("E0201"), "Expected E0201 explanation, got: " + explainText);

        // Verify babble_format returned pure formatted string
        Map<String, Object> formatResp = JSON.std.mapFrom(lines[9]);
        assertEquals("def x = 1 + 2\n", extractToolText(formatResp));

        // Verify babble_rename_preview returned a WorkspaceEdit JSON preview
        Map<String, Object> renameResp = JSON.std.mapFrom(lines[10]);
        assertTrue(extractToolText(renameResp).contains("hello"));

        // Verify strict read-only guarantee: disk file is untouched byte-for-byte
        assertEquals(originalSrc, Files.readString(file, StandardCharsets.UTF_8));
    }

    @SuppressWarnings("unchecked")
    private static String extractToolText(Map<String, Object> resp) {
        Map<String, Object> result = (Map<String, Object>) resp.get("result");
        assertNotNull(result, "Expected result in MCP response: " + resp);
        List<Object> content = (List<Object>) result.get("content");
        Map<String, Object> item = (Map<String, Object>) content.get(0);
        return String.valueOf(item.get("text"));
    }
}
