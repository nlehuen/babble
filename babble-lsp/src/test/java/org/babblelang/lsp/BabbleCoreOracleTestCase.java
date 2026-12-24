package org.babblelang.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.jr.ob.JSON;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests the JVM {@link BabbleCoreOracle} enrichment layer: authoritative {@code E02xx}/{@code
 * W00xx} diagnostics, {@code --explain} documentation, inferred types/effects, and Java interop
 * member completions ({@code BIP086-D5}).
 */
class BabbleCoreOracleTestCase {

    @Test
    @SuppressWarnings("unchecked")
    void oracleReportsTypeErrorsAndWarningsAndExplain(@TempDir Path tmp) throws Exception {
        Path badFile = tmp.resolve("bad.ba");
        String badSrc = "def x: int = \"not an int\"\n";
        Files.writeString(badFile, badSrc, StandardCharsets.UTF_8);

        WorkspaceDiscovery.WorkspaceLayout layout =
                WorkspaceDiscovery.discover(tmp, List.of(), List.of());
        BabbleLspHost host = new BabbleLspHost(layout, true, false);
        String uri = badFile.toUri().toString();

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
                                                        uri,
                                                        "languageId",
                                                        "babble",
                                                        "version",
                                                        1,
                                                        "text",
                                                        badSrc)))));
        host.drainNotifications();

        String diagsJson = host.oracle().analyzeDocumentJson(uri);
        List<Object> diags = JSON.std.listFrom(diagsJson);
        assertFalse(diags.isEmpty(), "Expected babble-core type diagnostic for int = string");
        Map<String, Object> first = (Map<String, Object>) diags.get(0);
        assertTrue(
                String.valueOf(first.get("code")).startsWith("E02"),
                "Expected E02xx type error code, got: " + first);

        // Merge oracle diagnostics into the pure-Babble server and verify publishDiagnostics
        boolean merged = host.mergeOracleDiagnosticsJson(uri, 1, diagsJson);
        assertTrue(merged);
        List<String> notes = host.drainNotifications();
        assertEquals(1, notes.size());
        assertTrue(
                notes.get(0).contains("E02"),
                "Merged publishDiagnostics should include E02xx: " + notes.get(0));

        // --explain lookup
        String explained = host.oracle().explainCode("E0201");
        assertNotNull(explained);
        assertTrue(explained.contains("E0201"), "Expected E0201 explanation, got: " + explained);
    }

    @Test
    @SuppressWarnings("unchecked")
    void oracleProvidesJavaInteropCompletions(@TempDir Path tmp) throws Exception {
        Path file = tmp.resolve("interop.ba");
        String src = "def m = java.lang.Math.\n";
        Files.writeString(file, src, StandardCharsets.UTF_8);

        WorkspaceDiscovery.WorkspaceLayout layout =
                WorkspaceDiscovery.discover(tmp, List.of(), List.of());
        BabbleLspHost host = new BabbleLspHost(layout, true, false);
        String uri = file.toUri().toString();

        String membersJson = host.oracle().completionsAtJson(uri, 1, 24, "java.lang.Math");
        List<Object> members = JSON.std.listFrom(membersJson);
        assertFalse(members.isEmpty(), "Expected java.lang.Math completions");
        boolean foundSqrt =
                members.stream()
                        .map(m -> String.valueOf(((Map<String, Object>) m).get("name")))
                        .anyMatch("sqrt"::equals);
        assertTrue(foundSqrt, "Expected java.lang.Math.sqrt in oracle completions: " + members);
    }
}
