package org.babblelang.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.jr.ob.JSON;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Verifies exact response parity between the JVM-compiled {@code babblelsp} core ({@code
 * oracleEnabled=false}) and the WebAssembly 3.0 (WasmGC) {@code babble-lsp.wasm} core running in
 * Node.js 24 ({@code BIP086-D1}).
 */
class LspWasmParityTestCase {

    private static Path repoRoot() {
        Path cur = Path.of("").toAbsolutePath().normalize();
        while (cur != null) {
            if (Files.isDirectory(cur.resolve("babble-lsp"))
                    && Files.isDirectory(cur.resolve("babble-core"))) {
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
    void jvmAndWasmProduceIdenticalLspAndMcpTranscripts(@TempDir Path tmp) throws Exception {
        Assumptions.assumeFalse(Boolean.getBoolean("babble.skipWasm"), "Wasm parity tests skipped");
        Assumptions.assumeTrue(isNode24Available(), "Node.js 24+ required for WasmGC parity test");

        Path root = repoRoot();
        Path wasmRunner = root.resolve("babble-lsp/wasm/babble-lsp-node.mjs");
        assertTrue(Files.isRegularFile(wasmRunner), "Missing " + wasmRunner);

        Path utilFile = tmp.resolve("util.ba");
        Path mainFile = tmp.resolve("main.ba");
        String utilSrc =
                """
                # Utility geometry module.

                # Utility point type.
                export def Point = record (
                    x: int, # X coordinate.
                    y: int  # Y coordinate.
                ) (
                    def sum = fn (): int -> (this.x + this.y)
                )
                # Adds two numbers.
                # @deprecated Use Point.sum instead.
                export def add = fn (
                    # First operand.
                    a: int,
                    b: int # Second operand.
                ):
                    # Sum of a and b.
                    int -> (a + b)
                """;
        String mainSrc =
                """
                def u = import("util.ba")
                def p = u.Point(3, 4)
                def s = u.add(p.sum(), 5)
                # Counts down recursively.
                def down = fn (n: int, acc: int = 0): int -> (
                    if n <= 0 then (acc) else (recurse(n - 1, acc + n))
                )
                """;
        Files.writeString(utilFile, utilSrc, StandardCharsets.UTF_8);
        Files.writeString(mainFile, mainSrc, StandardCharsets.UTF_8);

        String rootUri = tmp.toUri().toString();
        String mainUri = mainFile.toUri().toString();
        String utilUri = utilFile.toUri().toString();

        List<String> lspMessages =
                List.of(
                        JSON.std.asString(
                                Map.of(
                                        "jsonrpc",
                                        "2.0",
                                        "id",
                                        1,
                                        "method",
                                        "initialize",
                                        "params",
                                        Map.of("rootUri", rootUri))),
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
                                                                mainSrc)))),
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
                                                "position", Map.of("line", 2, "character", 11)))),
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
                                                "position", Map.of("line", 2, "character", 11)))),
                        JSON.std.asString(
                                Map.of(
                                        "jsonrpc",
                                        "2.0",
                                        "id",
                                        4,
                                        "method",
                                        "textDocument/documentSymbol",
                                        "params",
                                        Map.of("textDocument", Map.of("uri", utilUri)))),
                        JSON.std.asString(
                                Map.of(
                                        "jsonrpc",
                                        "2.0",
                                        "id",
                                        5,
                                        "method",
                                        "textDocument/formatting",
                                        "params",
                                        Map.of("textDocument", Map.of("uri", mainUri)))),
                        JSON.std.asString(
                                Map.of(
                                        "jsonrpc",
                                        "2.0",
                                        "id",
                                        6,
                                        "method",
                                        "textDocument/hover",
                                        "params",
                                        Map.of(
                                                "textDocument", Map.of("uri", mainUri),
                                                "position", Map.of("line", 5, "character", 34)))),
                        JSON.std.asString(
                                Map.of(
                                        "jsonrpc",
                                        "2.0",
                                        "id",
                                        7,
                                        "method",
                                        "textDocument/signatureHelp",
                                        "params",
                                        Map.of(
                                                "textDocument", Map.of("uri", mainUri),
                                                "position", Map.of("line", 5, "character", 47)))));

        List<String> mcpMessages =
                List.of(
                        JSON.std.asString(
                                Map.of(
                                        "jsonrpc",
                                        "2.0",
                                        "id",
                                        10,
                                        "method",
                                        "tools/list",
                                        "params",
                                        Map.of())),
                        JSON.std.asString(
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
                                                "babble_symbols",
                                                "arguments",
                                                Map.of("uri", utilUri)))));

        // 1. Run on JVM pure-Babble host (oracleEnabled=false)
        WorkspaceDiscovery.WorkspaceLayout layout =
                WorkspaceDiscovery.discover(tmp, List.of(), List.of());
        BabbleLspHost jvmHost = new BabbleLspHost(layout, false, false);
        List<Object> jvmTranscript = new ArrayList<>();
        for (String msg : lspMessages) {
            String resp = jvmHost.handleLspMessage(msg);
            if (resp != null) {
                jvmTranscript.add(JSON.std.anyFrom(resp));
            }
            for (String note : jvmHost.drainNotifications()) {
                jvmTranscript.add(JSON.std.anyFrom(note));
            }
        }
        for (String msg : mcpMessages) {
            String resp = jvmHost.handleMcpMessage(msg);
            if (resp != null) {
                jvmTranscript.add(JSON.std.anyFrom(resp));
            }
        }

        // 2. Run on WasmGC via Node.js 24
        Path payloadFile = tmp.resolve("transcript-input.json");
        Files.writeString(
                payloadFile,
                JSON.std.asString(
                        Map.of(
                                "rootDir", tmp.toString(),
                                "lsp", lspMessages,
                                "mcp", mcpMessages)),
                StandardCharsets.UTF_8);

        String driver =
                """
                import fs from 'node:fs';
                import { pathToFileURL } from 'node:url';
                const [runnerPath, payloadPath] = process.argv.slice(2);
                const { createWasmLspRuntime } = await import(pathToFileURL(runnerPath).href);
                const payload = JSON.parse(fs.readFileSync(payloadPath, 'utf8'));
                const rt = await createWasmLspRuntime({ rootDir: payload.rootDir });
                const out = [];
                for (const m of payload.lsp) {
                  const r = rt.handleLspMessage(m);
                  if (r !== null) out.push(JSON.parse(r));
                  for (const n of rt.drainNotifications()) out.push(JSON.parse(n));
                }
                for (const m of payload.mcp) {
                  const r = rt.handleMcpMessage(m);
                  if (r !== null) out.push(JSON.parse(r));
                }
                process.stdout.write(JSON.stringify(out));
                """;
        Process p =
                new ProcessBuilder(
                                "node",
                                "--experimental-wasm-exnref",
                                "--input-type=module",
                                "-e",
                                driver,
                                "wasm-parity-driver",
                                wasmRunner.toString(),
                                payloadFile.toString())
                        .redirectErrorStream(false)
                        .start();
        String stdout = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String stderr = new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        int exit = p.waitFor();
        assertEquals(0, exit, "WasmGC Node runner failed: " + stderr);

        List<Object> wasmTranscript = JSON.std.listFrom(stdout);
        assertEquals(
                jvmTranscript, wasmTranscript, "JVM vs WasmGC babble-lsp transcript mismatch!");
    }
}
