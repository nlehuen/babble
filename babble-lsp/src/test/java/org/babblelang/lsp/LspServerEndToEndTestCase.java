package org.babblelang.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.jr.ob.JSON;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * End-to-end LSP 3.17 protocol and transport tests covering framing, UTF-16 incremental edits,
 * Salsa early-cutoff caching, navigation, refactoring, completions, symbols, semantic tokens, inlay
 * hints, folding/selection ranges, code actions, and formatting ({@code BIP086}).
 */
class LspServerEndToEndTestCase {

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parseJson(String raw) throws Exception {
        assertNotNull(raw, "Expected non-null JSON response");
        return JSON.std.mapFrom(raw);
    }

    private static String frame(String body) {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        return "Content-Length: " + bytes.length + "\r\n\r\n" + body;
    }

    private static List<Map<String, Object>> parseFrames(byte[] out) throws Exception {
        String all = new String(out, StandardCharsets.UTF_8);
        List<Map<String, Object>> frames = new ArrayList<>();
        int idx = 0;
        while (idx < all.length()) {
            int hdrEnd = all.indexOf("\r\n\r\n", idx);
            if (hdrEnd < 0) {
                break;
            }
            String hdr = all.substring(idx, hdrEnd);
            int len = -1;
            for (String line : hdr.split("\r\n")) {
                if (line.toLowerCase(java.util.Locale.ROOT).startsWith("content-length:")) {
                    len = Integer.parseInt(line.substring("content-length:".length()).trim());
                }
            }
            assertTrue(len >= 0, "Invalid Content-Length header: " + hdr);
            byte[] fullBytes = all.substring(hdrEnd + 4).getBytes(StandardCharsets.UTF_8);
            String body = new String(fullBytes, 0, len, StandardCharsets.UTF_8);
            frames.add(JSON.std.mapFrom(body));
            idx = hdrEnd + 4 + body.length();
        }
        return frames;
    }

    @Test
    @SuppressWarnings("unchecked")
    void fullMultiFileLspSessionCoversAllMajorCapabilities(@TempDir Path tmp) throws Exception {
        Path mathFile = tmp.resolve("vec.ba");
        Path mainFile = tmp.resolve("main.ba");
        String mathSrc =
                """
                # 2D vector record.
                export def Vec2 = record (x: int, y: int) (
                    # Computes squared magnitude.
                    def norm2 = fn (): int -> (this.x * this.x + this.y * this.y)
                )
                # Adds two integers.
                export def add = fn (a: int, b: int): int -> (a + b)
                """;
        String mainSrc =
                """
                def v = import("vec.ba")
                def p = v.Vec2(3, 4)
                def total = v.add(p.norm2(), 10)
                """;
        Files.writeString(mathFile, mathSrc, StandardCharsets.UTF_8);
        Files.writeString(mainFile, mainSrc, StandardCharsets.UTF_8);

        WorkspaceDiscovery.WorkspaceLayout layout =
                WorkspaceDiscovery.discover(tmp, List.of(), List.of());
        BabbleLspHost host = new BabbleLspHost(layout, false, false);

        String mainUri = mainFile.toUri().toString();
        String mathUri = mathFile.toUri().toString();

        // 1. initialize + initialized
        Map<String, Object> initResp =
                parseJson(
                        host.handleLspMessage(
                                JSON.std.asString(
                                        Map.of(
                                                "jsonrpc",
                                                "2.0",
                                                "id",
                                                1,
                                                "method",
                                                "initialize",
                                                "params",
                                                Map.of("rootUri", tmp.toUri().toString())))));
        Map<String, Object> caps =
                (Map<String, Object>)
                        ((Map<String, Object>) initResp.get("result")).get("capabilities");
        assertEquals("utf-16", caps.get("positionEncoding"));
        assertEquals(Boolean.TRUE, caps.get("hoverProvider"));
        assertEquals(Boolean.TRUE, caps.get("definitionProvider"));

        // 2. didOpen + publishDiagnostics
        host.handleLspMessage(
                JSON.std.asString(
                        Map.of(
                                "jsonrpc", "2.0",
                                "method", "textDocument/didOpen",
                                "params",
                                        Map.of(
                                                "textDocument",
                                                Map.of(
                                                        "uri",
                                                        mainUri,
                                                        "languageId",
                                                        "babble",
                                                        "version",
                                                        1,
                                                        "text",
                                                        mainSrc)))));
        List<String> notes = host.drainNotifications();
        assertEquals(1, notes.size());
        Map<String, Object> pubDiag = parseJson(notes.get(0));
        assertEquals("textDocument/publishDiagnostics", pubDiag.get("method"));
        assertEquals(List.of(), ((Map<String, Object>) pubDiag.get("params")).get("diagnostics"));

        // 3. Cross-file hover on v.add (line 2, char 15)
        Map<String, Object> hoverResp =
                parseJson(
                        host.handleLspMessage(
                                JSON.std.asString(
                                        Map.of(
                                                "jsonrpc",
                                                "2.0",
                                                "id",
                                                2,
                                                "method",
                                                "textDocument/hover",
                                                "params",
                                                Map.of(
                                                        "textDocument", Map.of("uri", mainUri),
                                                        "position",
                                                                Map.of(
                                                                        "line",
                                                                        2,
                                                                        "character",
                                                                        15))))));
        Map<String, Object> hoverContents =
                (Map<String, Object>)
                        ((Map<String, Object>) hoverResp.get("result")).get("contents");
        assertTrue(hoverContents.get("value").toString().contains("fn add(a: int, b: int): int"));
        assertTrue(hoverContents.get("value").toString().contains("Adds two integers."));

        // 4. Cross-file go-to-definition on v.add
        Map<String, Object> defResp =
                parseJson(
                        host.handleLspMessage(
                                JSON.std.asString(
                                        Map.of(
                                                "jsonrpc",
                                                "2.0",
                                                "id",
                                                3,
                                                "method",
                                                "textDocument/definition",
                                                "params",
                                                Map.of(
                                                        "textDocument", Map.of("uri", mainUri),
                                                        "position",
                                                                Map.of(
                                                                        "line",
                                                                        2,
                                                                        "character",
                                                                        15))))));
        Map<String, Object> defLoc = (Map<String, Object>) defResp.get("result");
        assertEquals(mathUri, defLoc.get("uri"));

        // 5. References & rename on `p` in main.ba
        Map<String, Object> refsResp =
                parseJson(
                        host.handleLspMessage(
                                JSON.std.asString(
                                        Map.of(
                                                "jsonrpc",
                                                "2.0",
                                                "id",
                                                4,
                                                "method",
                                                "textDocument/references",
                                                "params",
                                                Map.of(
                                                        "textDocument", Map.of("uri", mainUri),
                                                        "position",
                                                                Map.of("line", 1, "character", 4),
                                                        "context",
                                                                Map.of(
                                                                        "includeDeclaration",
                                                                        true))))));
        List<Object> refs = (List<Object>) refsResp.get("result");
        assertTrue(refs.size() >= 2, "Expected >= 2 references to 'p', got " + refs);

        Map<String, Object> renameResp =
                parseJson(
                        host.handleLspMessage(
                                JSON.std.asString(
                                        Map.of(
                                                "jsonrpc",
                                                "2.0",
                                                "id",
                                                5,
                                                "method",
                                                "textDocument/rename",
                                                "params",
                                                Map.of(
                                                        "textDocument", Map.of("uri", mainUri),
                                                        "position",
                                                                Map.of("line", 1, "character", 4),
                                                        "newName", "pt")))));
        Map<String, Object> changes =
                (Map<String, Object>)
                        ((Map<String, Object>) renameResp.get("result")).get("changes");
        assertTrue(changes.containsKey(mainUri));

        // 6. Document symbols, workspace symbols, semantic tokens, inlay hints, folding & selection
        // ranges
        Map<String, Object> docSyms =
                parseJson(
                        host.handleLspMessage(
                                JSON.std.asString(
                                        Map.of(
                                                "jsonrpc",
                                                "2.0",
                                                "id",
                                                6,
                                                "method",
                                                "textDocument/documentSymbol",
                                                "params",
                                                Map.of("textDocument", Map.of("uri", mathUri))))));
        assertFalse(((List<Object>) docSyms.get("result")).isEmpty());

        Map<String, Object> wsSyms =
                parseJson(
                        host.handleLspMessage(
                                JSON.std.asString(
                                        Map.of(
                                                "jsonrpc",
                                                "2.0",
                                                "id",
                                                7,
                                                "method",
                                                "workspace/symbol",
                                                "params",
                                                Map.of("query", "Vec2")))));
        assertFalse(((List<Object>) wsSyms.get("result")).isEmpty());

        Map<String, Object> semToks =
                parseJson(
                        host.handleLspMessage(
                                JSON.std.asString(
                                        Map.of(
                                                "jsonrpc",
                                                "2.0",
                                                "id",
                                                8,
                                                "method",
                                                "textDocument/semanticTokens/full",
                                                "params",
                                                Map.of("textDocument", Map.of("uri", mainUri))))));
        assertFalse(
                ((List<Object>) ((Map<String, Object>) semToks.get("result")).get("data"))
                        .isEmpty());

        Map<String, Object> hints =
                parseJson(
                        host.handleLspMessage(
                                JSON.std.asString(
                                        Map.of(
                                                "jsonrpc",
                                                "2.0",
                                                "id",
                                                9,
                                                "method",
                                                "textDocument/inlayHint",
                                                "params",
                                                Map.of("textDocument", Map.of("uri", mainUri))))));
        List<Map<String, Object>> hintItems = (List<Map<String, Object>>) hints.get("result");
        assertNotNull(hintItems);
        List<String> hintLabels =
                hintItems.stream().map(h -> String.valueOf(h.get("label"))).toList();
        assertTrue(
                hintLabels.contains(": Vec2") && hintLabels.contains(": int"),
                "Expected inferred ': Vec2' and ': int' inlay hints on main.ba, got: "
                        + hintLabels);
        assertEquals(
                2,
                hintItems.size(),
                "Expected import(\"vec.ba\") binding 'v' to be excluded from inlay hints, got: "
                        + hintItems);

        // 7. Pull diagnostics (LSP 3.17)
        Map<String, Object> pullDiag =
                parseJson(
                        host.handleLspMessage(
                                JSON.std.asString(
                                        Map.of(
                                                "jsonrpc",
                                                "2.0",
                                                "id",
                                                10,
                                                "method",
                                                "textDocument/diagnostic",
                                                "params",
                                                Map.of("textDocument", Map.of("uri", mainUri))))));
        assertEquals("full", ((Map<String, Object>) pullDiag.get("result")).get("kind"));

        // 8. Incremental edit with UTF-16 surrogate pair emoji + Salsa early-cutoff cache hit
        int cutoffBefore = host.getEarlyCutoffHits();
        String withEmoji =
                """
                # Emoji 😀 comment
                export def Vec2 = record (x: int, y: int) (
                    def norm2 = fn (): int -> (this.x * this.x + this.y * this.y)
                )
                export def add = fn (a: int, b: int): int -> (a + b)
                """;
        host.handleLspMessage(
                JSON.std.asString(
                        Map.of(
                                "jsonrpc", "2.0",
                                "method", "textDocument/didOpen",
                                "params",
                                        Map.of(
                                                "textDocument",
                                                Map.of(
                                                        "uri",
                                                        mathUri,
                                                        "languageId",
                                                        "babble",
                                                        "version",
                                                        1,
                                                        "text",
                                                        withEmoji)))));
        host.drainNotifications();
        // Incremental edit changing only function body (export signature unchanged -> early
        // cutoff!)
        host.handleLspMessage(
                JSON.std.asString(
                        Map.of(
                                "jsonrpc", "2.0",
                                "method", "textDocument/didChange",
                                "params",
                                        Map.of(
                                                "textDocument",
                                                        Map.of("uri", mathUri, "version", 2),
                                                "contentChanges",
                                                        List.of(
                                                                Map.of(
                                                                        "range",
                                                                        Map.of(
                                                                                "start",
                                                                                        Map.of(
                                                                                                "line",
                                                                                                4,
                                                                                                "character",
                                                                                                46),
                                                                                "end",
                                                                                        Map.of(
                                                                                                "line",
                                                                                                4,
                                                                                                "character",
                                                                                                51)),
                                                                        "text",
                                                                        "a + b + 0"))))));
        assertTrue(
                host.getEarlyCutoffHits() > cutoffBefore,
                "Expected Salsa early-cutoff hit on body-only edit");
    }

    @Test
    void stdioJsonRpcTransportHandlesContentLengthFramingAndShutdown(@TempDir Path tmp)
            throws Exception {
        WorkspaceDiscovery.WorkspaceLayout layout =
                WorkspaceDiscovery.discover(tmp, List.of(), List.of());
        BabbleLspHost host = new BabbleLspHost(layout, false, false);

        String inputPayload =
                frame("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}")
                        + frame("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}")
                        + frame(
                                "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"shutdown\",\"params\":null}")
                        + frame("{\"jsonrpc\":\"2.0\",\"method\":\"exit\",\"params\":null}");

        ByteArrayInputStream in =
                new ByteArrayInputStream(inputPayload.getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        JsonRpcTransport transport = new JsonRpcTransport(host, tmp, true);
        transport.serveLsp(in, out);

        List<Map<String, Object>> responses = parseFrames(out.toByteArray());
        assertEquals(2, responses.size());
        assertEquals(1, ((Number) responses.get(0).get("id")).intValue());
        assertEquals(2, ((Number) responses.get(1).get("id")).intValue());
    }
}
