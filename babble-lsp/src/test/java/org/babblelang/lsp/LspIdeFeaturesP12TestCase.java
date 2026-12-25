package org.babblelang.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.jr.ob.JSON;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests {@code BIP086-I12} IDE features, offline {@code explain-bundle.json}, multi-root workspace
 * discovery, hardened read-only MCP, and CM6 playground keyword parity.
 */
final class LspIdeFeaturesP12TestCase {

    @Test
    @SuppressWarnings("unchecked")
    void explainCodeDescriptionRichCodeActionsAndTestCodeLens(@TempDir Path tmp) throws Exception {
        WorkspaceDiscovery.WorkspaceLayout layout =
                WorkspaceDiscovery.discover(tmp, List.of(), List.of());
        // Oracle disabled to prove offline explain-bundle.json parity without babble-core oracle
        try (BabbleLspHost host = new BabbleLspHost(layout, false, true)) {
            String initResp =
                    host.handleLspMessage(
                            """
                            {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"capabilities":{}}}
                            """);
            Map<String, Object> initMap = JSON.std.mapFrom(initResp);
            Map<String, Object> caps =
                    (Map<String, Object>)
                            ((Map<String, Object>) initMap.get("result")).get("capabilities");
            assertEquals(Boolean.TRUE, caps.get("callHierarchyProvider"));
            assertEquals(Boolean.TRUE, caps.get("typeHierarchyProvider"));
            assertNotNull(caps.get("codeLensProvider"));
            assertNotNull(caps.get("workspace"));

            // 1. Offline babble/explain request works without oracle
            String expResp =
                    host.handleLspMessage(
                            """
                            {"jsonrpc":"2.0","id":2,"method":"babble/explain","params":{"code":"e0201"}}
                            """);
            Map<String, Object> expRes =
                    (Map<String, Object>) JSON.std.mapFrom(expResp).get("result");
            assertEquals("E0201", expRes.get("code"));
            assertTrue(
                    expRes.get("markdown") instanceof String md && md.contains("E0201"),
                    "Expected offline explain Markdown for E0201, got: " + expRes);

            // 2. Diagnostic codeDescription + rich quick fixes (E0101 std import, E0103 def->var,
            // E0301 io modifier, E0410 match arms, W0016 unused _)
            String uri = tmp.resolve("actions.ba").toUri().toString();
            String src =
                    """
                    def Color = enum (
                        def Red
                        def Blue
                    )
                    def x = 1
                    x = 2
                    def f = fn (c: Color): int -> (
                        def y = math.abs(-1)
                        match c
                            case Color.Red then (1)
                    )
                    """;
            host.handleLspMessage(didOpen(uri, 1, src));
            List<String> notes = host.drainNotifications();
            assertFalse(notes.isEmpty());
            Map<String, Object> pub = JSON.std.mapFrom(notes.getLast());
            List<Map<String, Object>> diags =
                    (List<Map<String, Object>>)
                            ((Map<String, Object>) pub.get("params")).get("diagnostics");
            assertTrue(
                    diags.stream()
                            .anyMatch(d ->
                                    d.get("codeDescription") instanceof Map<?, ?> cd
                                            && cd.get("href") instanceof String href
                                            && href.startsWith("babble-explain://")),
                    "Expected codeDescription babble-explain:// href on diagnostics: " + diags);

            // Request code actions with synthetic + real diagnostics covering all P12 quick fixes
            List<Map<String, Object>> reqDiags =
                    List.of(
                            Map.of(
                                    "code",
                                    "E0101",
                                    "message",
                                    "Undefined identifier: math",
                                    "range",
                                    lineRange(7, 12, 7, 16)),
                            Map.of(
                                    "code",
                                    "E0103",
                                    "message",
                                    "Cannot assign to immutable variable 'x'",
                                    "range",
                                    lineRange(5, 0, 5, 1)),
                            Map.of(
                                    "code",
                                    "E0301",
                                    "message",
                                    "Pure function cannot perform io",
                                    "range",
                                    lineRange(7, 4, 7, 10)),
                            Map.of(
                                    "code",
                                    "E0410",
                                    "message",
                                    "Non-exhaustive match on Color: missing Blue",
                                    "range",
                                    lineRange(8, 4, 9, 31)),
                            Map.of(
                                    "code",
                                    "W0016",
                                    "message",
                                    "Unused variable 'y'",
                                    "range",
                                    lineRange(7, 8, 7, 9)));
            String caResp =
                    host.handleLspMessage(
                            JSON.std.asString(
                                    Map.of(
                                            "jsonrpc",
                                            "2.0",
                                            "id",
                                            3,
                                            "method",
                                            "textDocument/codeAction",
                                            "params",
                                            Map.of(
                                                    "textDocument",
                                                    Map.of("uri", uri),
                                                    "range",
                                                    lineRange(0, 0, 10, 0),
                                                    "context",
                                                    Map.of("diagnostics", reqDiags)))));
            List<Map<String, Object>> actions =
                    (List<Map<String, Object>>) JSON.std.mapFrom(caResp).get("result");
            List<String> titles =
                    actions.stream().map(a -> String.valueOf(a.get("title"))).toList();
            assertTrue(
                    titles.stream().anyMatch(t -> t.contains("import(\"std/math\")")),
                    "Missing std/math import fix: " + titles);
            assertTrue(
                    titles.stream().anyMatch(t -> t.contains("Change 'def x' to 'var x'")),
                    "Missing def->var fix: " + titles);
            assertTrue(
                    titles.stream().anyMatch(t -> t.contains("Add 'io' modifier")),
                    "Missing io modifier fix: " + titles);
            assertTrue(
                    titles.stream().anyMatch(t -> t.contains("Add missing match case arm")),
                    "Missing match arm fix: " + titles);
            assertTrue(
                    titles.stream().anyMatch(t -> t.contains("Prefix unused binding")),
                    "Missing unused _ fix: " + titles);

            // 3. BIP088 Test CodeLens on *_test.ba
            String testUri = tmp.resolve("math_test.ba").toUri().toString();
            String testSrc =
                    """
                    def test = import("std/test")
                    export def suite = test.suite("arithmetic", fn (s) -> (
                        s.test("addition works", fn (t) -> (
                            t.eq(1 + 1, 2)
                        ))
                    ))
                    """;
            host.handleLspMessage(didOpen(testUri, 1, testSrc));
            String lensResp =
                    host.handleLspMessage(
                            JSON.std.asString(
                                    Map.of(
                                            "jsonrpc",
                                            "2.0",
                                            "id",
                                            4,
                                            "method",
                                            "textDocument/codeLens",
                                            "params",
                                            Map.of("textDocument", Map.of("uri", testUri)))));
            List<Map<String, Object>> lenses =
                    (List<Map<String, Object>>) JSON.std.mapFrom(lensResp).get("result");
            assertEquals(2, lenses.size(), "Expected suite + test CodeLens, got: " + lenses);
            List<String> cmdIds =
                    lenses.stream()
                            .map(l ->
                                    String.valueOf(
                                            ((Map<String, Object>) l.get("command"))
                                                    .get("command")))
                            .toList();
            assertTrue(cmdIds.contains("babble.runTestSuite"));
            assertTrue(cmdIds.contains("babble.runTest"));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void callHierarchyAndTypeHierarchy(@TempDir Path tmp) throws Exception {
        WorkspaceDiscovery.WorkspaceLayout layout =
                WorkspaceDiscovery.discover(tmp, List.of(), List.of());
        try (BabbleLspHost host = new BabbleLspHost(layout, false, true)) {
            host.handleLspMessage(
                    """
                    {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"capabilities":{}}}
                    """);
            String uri = tmp.resolve("hier.ba").toUri().toString();
            String src =
                    """
                    def Shape = interface (
                        def area: fn (): int
                    )
                    def Circle = record (r: int) implements Shape (
                        def area = fn (): int -> (this.r * this.r)
                    )
                    def leaf = fn (x: int): int -> (x + 1)
                    def middle = fn (x: int): int -> (leaf(x) * 2)
                    def caller = fn (): int -> (middle(5))
                    """;
            host.handleLspMessage(didOpen(uri, 1, src));

            // Call Hierarchy centered on `middle` (line 7, col 5)
            String prepCallResp =
                    host.handleLspMessage(
                            JSON.std.asString(
                                    Map.of(
                                            "jsonrpc",
                                            "2.0",
                                            "id",
                                            2,
                                            "method",
                                            "textDocument/prepareCallHierarchy",
                                            "params",
                                            Map.of(
                                                    "textDocument",
                                                    Map.of("uri", uri),
                                                    "position",
                                                    Map.of("line", 7, "character", 5)))));
            List<Map<String, Object>> callItems =
                    (List<Map<String, Object>>) JSON.std.mapFrom(prepCallResp).get("result");
            assertEquals(1, callItems.size());
            assertEquals("middle", callItems.get(0).get("name"));

            String inResp =
                    host.handleLspMessage(
                            JSON.std.asString(
                                    Map.of(
                                            "jsonrpc",
                                            "2.0",
                                            "id",
                                            3,
                                            "method",
                                            "callHierarchy/incomingCalls",
                                            "params",
                                            Map.of("item", callItems.get(0)))));
            List<Map<String, Object>> incoming =
                    (List<Map<String, Object>>) JSON.std.mapFrom(inResp).get("result");
            assertTrue(
                    incoming.stream()
                            .anyMatch(c ->
                                    "caller"
                                            .equals(
                                                    ((Map<String, Object>) c.get("from"))
                                                            .get("name"))),
                    "Expected incoming call from 'caller': " + incoming);

            String outResp =
                    host.handleLspMessage(
                            JSON.std.asString(
                                    Map.of(
                                            "jsonrpc",
                                            "2.0",
                                            "id",
                                            4,
                                            "method",
                                            "callHierarchy/outgoingCalls",
                                            "params",
                                            Map.of("item", callItems.get(0)))));
            List<Map<String, Object>> outgoing =
                    (List<Map<String, Object>>) JSON.std.mapFrom(outResp).get("result");
            assertTrue(
                    outgoing.stream()
                            .anyMatch(c ->
                                    "leaf".equals(((Map<String, Object>) c.get("to")).get("name"))),
                    "Expected outgoing call to 'leaf': " + outgoing);

            // Type Hierarchy centered on `Circle` (line 3, col 5) and `Shape` (line 0, col 5)
            String prepCircleResp =
                    host.handleLspMessage(
                            JSON.std.asString(
                                    Map.of(
                                            "jsonrpc",
                                            "2.0",
                                            "id",
                                            5,
                                            "method",
                                            "textDocument/prepareTypeHierarchy",
                                            "params",
                                            Map.of(
                                                    "textDocument",
                                                    Map.of("uri", uri),
                                                    "position",
                                                    Map.of("line", 3, "character", 5)))));
            List<Map<String, Object>> circleItems =
                    (List<Map<String, Object>>) JSON.std.mapFrom(prepCircleResp).get("result");
            assertEquals(1, circleItems.size());
            assertEquals("Circle", circleItems.get(0).get("name"));

            String superResp =
                    host.handleLspMessage(
                            JSON.std.asString(
                                    Map.of(
                                            "jsonrpc",
                                            "2.0",
                                            "id",
                                            6,
                                            "method",
                                            "typeHierarchy/supertypes",
                                            "params",
                                            Map.of("item", circleItems.get(0)))));
            List<Map<String, Object>> supers =
                    (List<Map<String, Object>>) JSON.std.mapFrom(superResp).get("result");
            assertTrue(
                    supers.stream().anyMatch(s -> "Shape".equals(s.get("name"))),
                    "Expected supertype 'Shape': " + supers);

            String subResp =
                    host.handleLspMessage(
                            JSON.std.asString(
                                    Map.of(
                                            "jsonrpc",
                                            "2.0",
                                            "id",
                                            7,
                                            "method",
                                            "typeHierarchy/subtypes",
                                            "params",
                                            Map.of("item", supers.get(0)))));
            List<Map<String, Object>> subs =
                    (List<Map<String, Object>>) JSON.std.mapFrom(subResp).get("result");
            assertTrue(
                    subs.stream().anyMatch(s -> "Circle".equals(s.get("name"))),
                    "Expected subtype 'Circle': " + subs);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void hardenedMcpEphemeralSourceWorkspaceDiagsSymbolFiltersAndOfflineExplain(@TempDir Path tmp)
            throws Exception {
        Path wsFile = tmp.resolve("lib.ba");
        Files.writeString(
                wsFile,
                """
                export def pubFn = fn (x: int): int -> (x + 1)
                def privFn = fn (x: int): int -> (x - 1)
                export def Box = record (v: int)
                """,
                StandardCharsets.UTF_8);

        WorkspaceDiscovery.WorkspaceLayout layout =
                WorkspaceDiscovery.discover(tmp, List.of(), List.of());
        try (BabbleLspHost host = new BabbleLspHost(layout, false, true)) {
            String snippetUri = tmp.resolve("ephemeral.ba").toUri().toString();
            String snippetSrc = "def greet = fn (name: string): string -> (\"hi \" + name)\n";

            // 1. Inline `source` on babble_hover does NOT pollute openDocs
            String hoverResp =
                    host.handleMcpMessage(
                            JSON.std.asString(
                                    Map.of(
                                            "jsonrpc",
                                            "2.0",
                                            "id",
                                            1,
                                            "method",
                                            "tools/call",
                                            "params",
                                            Map.of(
                                                    "name",
                                                    "babble_hover",
                                                    "arguments",
                                                    Map.of(
                                                            "uri",
                                                            snippetUri,
                                                            "source",
                                                            snippetSrc,
                                                            "line",
                                                            0,
                                                            "character",
                                                            5)))));
            String hoverText = extractMcpText(hoverResp);
            assertTrue(
                    hoverText.contains("greet"), "Expected hover on inline source: " + hoverText);
            assertFalse(
                    host.isDocumentOpen(snippetUri), "Inline source must not leak into openDocs");

            // 2. Workspace-wide babble_diagnostics (neither uri nor source passed)
            String wsDiagResp =
                    host.handleMcpMessage(
                            """
                            {"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"babble_diagnostics","arguments":{}}}
                            """);
            List<?> wsDiags = JSON.std.listFrom(extractMcpText(wsDiagResp));
            assertTrue(
                    wsDiags.stream()
                            .anyMatch(o ->
                                    o instanceof Map<?, ?> e
                                            && String.valueOf(e.get("uri")).endsWith("lib.ba")),
                    "Expected workspace diagnostics to include lib.ba: " + wsDiags);

            // 3. Filtered babble_symbols (kind="function", exportedOnly=true)
            String symResp =
                    host.handleMcpMessage(
                            JSON.std.asString(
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
                                                    "babble_symbols",
                                                    "arguments",
                                                    Map.of(
                                                            "kind",
                                                            "function",
                                                            "exportedOnly",
                                                            true)))));
            List<?> syms = JSON.std.listFrom(extractMcpText(symResp));
            List<String> symNames =
                    syms.stream()
                            .filter(Map.class::isInstance)
                            .map(o -> String.valueOf(((Map<?, ?>) o).get("name")))
                            .toList();
            assertEquals(List.of("pubFn"), symNames, "Expected only exported function pubFn");

            // 4. Offline babble_explain works even with oracle disabled
            String expResp =
                    host.handleMcpMessage(
                            """
                            {"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"babble_explain","arguments":{"code":"E0101"}}}
                            """);
            String expText = extractMcpText(expResp);
            assertTrue(
                    expText.contains("E0101") && !expText.contains("run on JVM"),
                    "Expected full offline explain doc for E0101, got: " + expText);
        }
    }

    @Test
    void multiModulePomAndBabbleTestJsonDiscovery(@TempDir Path tmp) throws Exception {
        Path modA = tmp.resolve("mod-a/src/main/babble");
        Path extraRoot = tmp.resolve("custom-tests");
        Files.createDirectories(modA);
        Files.createDirectories(extraRoot);
        Files.writeString(
                tmp.resolve("pom.xml"),
                """
                <project>
                  <modules>
                    <module>mod-a</module>
                  </modules>
                </project>
                """,
                StandardCharsets.UTF_8);
        Files.writeString(
                tmp.resolve("babble-test.json"),
                """
                {"searchPaths": ["custom-tests"]}
                """,
                StandardCharsets.UTF_8);

        WorkspaceDiscovery.WorkspaceLayout layout =
                WorkspaceDiscovery.discover(tmp, List.of(), List.of());
        assertTrue(
                layout.searchRoots().contains(modA.toAbsolutePath().normalize()),
                "Expected multi-module src/main/babble in searchRoots: " + layout.searchRoots());
        assertTrue(
                layout.searchRoots().contains(extraRoot.toAbsolutePath().normalize()),
                "Expected babble-test.json searchPath in searchRoots: " + layout.searchRoots());
    }

    @Test
    void playgroundCm6KeywordsMatchTokenBa() throws Exception {
        Path repoRoot = Path.of("").toAbsolutePath().normalize();
        if (repoRoot.endsWith("babble-lsp")) {
            repoRoot = repoRoot.getParent();
        }
        String tokenBa =
                Files.readString(
                        repoRoot.resolve("babble-syntax/src/main/babble/babble/syntax/token.ba"),
                        StandardCharsets.UTF_8);
        String lspClientJs =
                Files.readString(
                        repoRoot.resolve("examples/babblebabble/lsp-client.js"),
                        StandardCharsets.UTF_8);

        // Extract every keyword string literal in `lookupKeyword` of token.ba
        int fnStart = tokenBa.indexOf("export def lookupKeyword");
        int fnEnd = tokenBa.indexOf("else (TokenKind.TK_ID)", fnStart);
        assertTrue(fnStart >= 0 && fnEnd > fnStart, "Could not locate lookupKeyword in token.ba");
        String lookupBody = tokenBa.substring(fnStart, fnEnd);
        Set<String> tokenKeywords = new HashSet<>();
        Matcher km = Pattern.compile("\"([a-z0-9_]+)\"").matcher(lookupBody);
        while (km.find()) {
            tokenKeywords.add(km.group(1));
        }
        assertFalse(tokenKeywords.isEmpty());

        // Extract all string literals in BABBLE_KEYWORDS, BABBLE_MODIFIERS, BABBLE_TYPES,
        // BABBLE_ATOMS
        int jsEnd = lspClientJs.indexOf("function createBabbleStreamMode");
        assertTrue(jsEnd > 0);
        String jsHeader = lspClientJs.substring(0, jsEnd);
        Set<String> jsWords = new HashSet<>();
        Matcher jm = Pattern.compile("\"([A-Za-z0-9_]+)\"").matcher(jsHeader);
        while (jm.find()) {
            jsWords.add(jm.group(1));
        }

        List<String> missing =
                tokenKeywords.stream().filter(kw -> !jsWords.contains(kw)).sorted().toList();
        assertEquals(
                List.of(),
                missing,
                "examples/babblebabble/lsp-client.js is missing keywords from token.ba: "
                        + missing);
    }

    @SuppressWarnings("unchecked")
    private static String extractMcpText(String rawJson) throws Exception {
        Map<String, Object> root = JSON.std.mapFrom(rawJson);
        Map<String, Object> result = (Map<String, Object>) root.get("result");
        List<Map<String, Object>> content = (List<Map<String, Object>>) result.get("content");
        return String.valueOf(content.get(0).get("text"));
    }

    private static String didOpen(String uri, int version, String text) throws Exception {
        return JSON.std.asString(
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
                                        version,
                                        "text",
                                        text))));
    }

    private static Map<String, Object> lineRange(int sl, int sc, int el, int ec) {
        return Map.of(
                "start",
                Map.of("line", sl, "character", sc),
                "end",
                Map.of("line", el, "character", ec));
    }
}
