package org.babblelang.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.jr.ob.JSON;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.babblelang.format.Formatter;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Verifies pure-Babble formatter idempotence, {@code BIP084} directive diagnostics in LSP/MCP, and
 * JVM ↔ WasmGC parity ({@code BIP086-D6}, {@code BIP084}).
 */
class LspFormatterParityTestCase {

    private static Path repoRoot() {
        Path cur = Path.of("").toAbsolutePath().normalize();
        while (cur != null) {
            if (Files.isDirectory(cur.resolve("babble-syntax"))
                    && Files.isDirectory(cur.resolve("babble-lsp"))) {
                return cur;
            }
            cur = cur.getParent();
        }
        return Path.of("").toAbsolutePath().normalize();
    }

    private static boolean isNode24Available() {
        try {
            Process p = new ProcessBuilder("node", "--version").redirectErrorStream(true).start();
            String v = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            if (p.waitFor() != 0 || !v.startsWith("v")) {
                return false;
            }
            int major = Integer.parseInt(v.substring(1).split("\\.")[0]);
            return major >= 24;
        } catch (Exception e) {
            return false;
        }
    }

    @Test
    void formatsSnippetsIncludingBip084DirectivesIdempotently() throws Exception {
        List<String> snippets =
                List.of(
                        "def  x=1+2\n",
                        """
                        def f = fn (a: int, b: int): int -> (
                        def c = a + b
                        c * 2
                        )
                        """,
                        """
                        #@ keep-sorted:on
                        def z = 3
                        def a = 1
                        def m = 2
                        #@ keep-sorted:off
                        """,
                        """
                        def f = fn () -> (
                        #@ formatter:off
                            def m = array.of(
                                1,   2,   3,
                               10,  20,  30
                            )
                        #@ formatter:on
                        def after=1+2
                        )
                        """);

        for (String src : snippets) {
            String formatted = Formatter.format(src);
            assertNotNull(formatted);
            assertEquals(formatted, Formatter.format(formatted), "Not idempotent:\n" + src);
            assertEquals(formatted, BabbleLspHost.formatPureBabble(src));
        }
        assertNull(BabbleLspHost.formatPureBabble("#@ bad:on\ndef x = 1\n"));
        String multi = "def  a=1+2\ndef  b=3+4\ndef  c=5+6\n";
        assertEquals("def  a=1+2\ndef b = 3 + 4\ndef  c=5+6\n", Formatter.formatRange(multi, 1, 1));
    }

    @Test
    void surfacesBip084DirectiveErrorsInLspDiagnosticsAndMcpFormat(@TempDir Path tmp)
            throws Exception {
        WorkspaceDiscovery.WorkspaceLayout layout =
                WorkspaceDiscovery.discover(tmp, List.of(), List.of());
        BabbleLspHost host = new BabbleLspHost(layout, false, true);
        String rootUri = tmp.toUri().toString();
        String uri = tmp.resolve("bad_dir.ba").toUri().toString();
        String badSrc = "#@ formater:off\ndef x = 1\n";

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
                                Map.of("rootUri", rootUri))));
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
        List<String> notes = host.drainNotifications();
        assertTrue(
                notes.stream()
                        .anyMatch(n ->
                                n.contains("\"source\":\"babble-fmt\"")
                                        && n.contains("Unknown or invalid formatter directive")),
                "Expected live BIP084 LSP diagnostic, got: " + notes);

        String mcpResp =
                host.handleMcpMessage(
                        JSON.std.asString(
                                Map.of(
                                        "jsonrpc",
                                        "2.0",
                                        "id",
                                        2,
                                        "method",
                                        "tools/call",
                                        "params",
                                        Map.of(
                                                "name",
                                                "babble_format",
                                                "arguments",
                                                Map.of("source", badSrc)))));
        assertNotNull(mcpResp);
        assertTrue(
                mcpResp.contains("Unknown or invalid formatter directive")
                        && mcpResp.contains("line 1, col 1"),
                "Expected detailed MCP format error, got: " + mcpResp);
    }

    @Test
    void jvmAndWasmFormatIdenticallyIncludingBip084() throws Exception {
        Assumptions.assumeFalse(Boolean.getBoolean("babble.skipWasm"), "Wasm parity tests skipped");
        Assumptions.assumeTrue(isNode24Available(), "Node.js 24+ required for WasmGC parity test");

        Path root = repoRoot();
        Path wasmRunner = root.resolve("babble-lsp/wasm/babble-lsp-node.mjs");
        assertTrue(Files.isRegularFile(wasmRunner), "Missing " + wasmRunner);

        String src =
                """
                #@ keep-sorted:on
                def b = 2
                def a = 1
                #@ keep-sorted:off
                #@ formatter:off
                def   kept   =   42
                #@ formatter:on
                def c=a+b
                """;
        String expected = Formatter.format(src);

        String script =
                """
                import { createWasmLspRuntime } from '%s';
                const rt = await createWasmLspRuntime();
                const out = rt.formatSource(%s);
                process.stdout.write(out ?? '');
                """
                        .formatted(wasmRunner.toUri().toString(), JSON.std.asString(src));
        Process p =
                new ProcessBuilder(
                                "node",
                                "--experimental-wasm-exnref",
                                "--input-type=module",
                                "-e",
                                script)
                        .redirectErrorStream(false)
                        .start();
        String actual = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String stderr = new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, p.waitFor(), "Node WasmGC format failed:\n" + stderr);
        assertEquals(expected, actual, "WasmGC formatter diverged from JVM formatter");
    }
}
