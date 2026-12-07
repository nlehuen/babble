package org.babblelang.babblebabble;

import com.sun.net.httpserver.SimpleFileServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.script.SimpleScriptContext;
import org.babblelang.analysis.CompilationTarget;
import org.babblelang.compiler.Babblec;
import org.babblelang.devserver.DevServer;
import org.babblelang.devserver.DevServerConfig;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * WebAssembly 3.0 self-hosting tests for {@code babblebabble} ({@code BIP035-I5} / M5): compiles
 * {@code examples/babblebabble/src/main/babble/babblebabble/wasm_playground.ba} with {@code -target
 * wasm-js} at both {@code -O1} and {@code -O2} (passing {@code WasmVerifier}), executes guest
 * Babble scripts inside Node.js (V8), and verifies the static browser playground HTML is served by
 * {@link DevServer}.
 */
public class BabbleBabbleWasmTestCase {
    private static final Path PLAYGROUND_ENTRY =
            BabbleBabblePaths.resolve(
                    "examples/babblebabble/src/main/babble/babblebabble/wasm_playground.ba");

    private static final Path PLAYGROUND_HTML_DIR =
            BabbleBabblePaths.resolve("examples/babblebabble");

    @Test
    public void compilesAndExecutesGuestBabbleInWasmAtO1AndO2(@TempDir Path tmp) throws Exception {
        Assumptions.assumeTrue(isNodeAvailable(), "Node.js with Wasm 3.0 required");

        for (int opt : new int[] {1, 2}) {
            Path outWasm = tmp.resolve("bb_o" + opt + ".wasm");
            Path outMjs = tmp.resolve("bb_o" + opt + ".mjs");
            int modules =
                    Babblec.compileWasm(
                            PLAYGROUND_ENTRY,
                            PLAYGROUND_ENTRY.getParent(),
                            outWasm,
                            CompilationTarget.WASM_JS,
                            new SimpleScriptContext(),
                            opt,
                            false,
                            List.of(),
                            null);
            Assertions.assertTrue(modules >= 20, "Expected >=20 modules compiled to Wasm");
            Assertions.assertTrue(Files.exists(outWasm), "Missing .wasm output");
            Assertions.assertTrue(Files.exists(outMjs), "Missing .mjs loader");

            // 1. Positive guest program: recursion, records, bitwise, match, try/catch
            String guestSrc =
                    """
                    def Point = record (x: int, y: int) (
                        def sum = fn (): int -> (this.x + this.y)
                    )
                    def fib = fn (n: int): int -> (
                        if n <= 1 then (n) else (recurse(n - 1) + recurse(n - 2))
                    )
                    def m = match Point(3, 4)
                        case is Point(3, def y) then (y * 10)
                        else (0)
                    println("wasm:", fib(10), m, (240 & 60) | 1)
                    fib(10) + m + Point(3, 4).sum()
                    """;
            String okOut = runPlaygroundInNode(outWasm, outMjs, guestSrc, "Wasm -O" + opt);
            Assertions.assertEquals(
                    "wasm:554049\nRES:102\n", okOut, "Unexpected Wasm -O" + opt + " output");

            // 2. Guest error reporting inside Wasm playground
            String errOut =
                    runPlaygroundInNode(
                            outWasm,
                            outMjs,
                            "throw exception(\"wasm-boom\")",
                            "Wasm -O" + opt + " error case");
            Assertions.assertTrue(
                    errOut.contains("error[E0606]: wasm-boom")
                            && errOut.contains("--> <playground>:1:1"),
                    "Expected rich caught guest error, got: " + errOut);
        }
    }

    private static String runPlaygroundInNode(
            Path wasmPath, Path mjsPath, String guestSrc, String label) throws Exception {
        String runnerJs =
                """
                const fs = require('fs');
                (async () => {
                  const mod = await import(%s);
                  const bytes = fs.readFileSync(%s);
                  const out = [];
                  const src = %s;
                  await mod.runWasmBytes(bytes, {
                    args: [],
                    stdout: (s) => out.push(String(s)),
                    stderr: (s) => out.push(String(s)),
                    host: {
                      playground: {
                        getSource: () => src,
                        writeOut: (s) => out.push(String(s)),
                        writeResult: (s) => out.push('RES:' + String(s) + '\\n'),
                        writeError: (s) => out.push('ERR:' + String(s) + '\\n'),
                      },
                    },
                  });
                  process.stdout.write(out.join(''));
                })().catch((e) => {
                  console.error(e);
                  process.exit(1);
                });
                """
                        .formatted(
                                toJsString(mjsPath.toUri().toString()),
                                toJsString(wasmPath.toAbsolutePath().toString()),
                                toJsString(guestSrc));
        List<String> nodeArgs = new ArrayList<>();
        // Node 22 (V8 12.4) has a TurboFan --wasm-opt SIGSEGV on large multi-module WasmGC
        // modules (fixed in Node 24 / V8 13.6); disable only --wasm-opt on Node < 24.
        int major = nodeMajorVersion();
        if (major > 0 && major < 24) {
            nodeArgs.add("--no-wasm-opt");
        }
        nodeArgs.add("-e");
        nodeArgs.add(runnerJs);
        Process p =
                nodeProcess(nodeArgs.toArray(String[]::new))
                        .redirectErrorStream(false)
                        .start();
        String stdout = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String stderr = new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        int exit = p.waitFor();
        Assertions.assertEquals(
                0, exit, label + " failed (exit=" + exit + "): " + stderr + " stdout=" + stdout);
        return stdout;
    }

    @Test
    public void devServerServesPlaygroundHtml() throws Exception {
        for (String file :
                List.of(
                        "playground.html",
                        "playground.css",
                        "playground.js",
                        "playground-worker.js")) {
            Assertions.assertTrue(
                    Files.exists(PLAYGROUND_HTML_DIR.resolve(file)),
                    "Missing examples/babblebabble/" + file);
        }
        try (DevServer server =
                new DevServer(
                        new DevServerConfig(
                                "127.0.0.1",
                                0,
                                PLAYGROUND_HTML_DIR,
                                SimpleFileServer.OutputLevel.NONE))) {
            server.start();
            HttpClient client = HttpClient.newHttpClient();
            HttpResponse<String> resp =
                    client.send(
                            HttpRequest.newBuilder(URI.create(server.url() + "playground.html"))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            Assertions.assertEquals(200, resp.statusCode());
            Assertions.assertTrue(
                    resp.headers().firstValue("Content-Type").orElse("").contains("text/html"));
            Assertions.assertTrue(resp.body().contains("babblebabble"));
            Assertions.assertFalse(
                    resp.body().contains("<style"),
                    "playground.html should not contain inline <style> blocks");
            Assertions.assertFalse(
                    resp.body().contains("<script>\n")
                            || resp.body().contains("<script type=\"module\">"),
                    "playground.html should not contain inline <script> blocks");

            HttpResponse<String> cssResp =
                    client.send(
                            HttpRequest.newBuilder(URI.create(server.url() + "playground.css"))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            Assertions.assertEquals(200, cssResp.statusCode());
            Assertions.assertTrue(
                    cssResp.headers().firstValue("Content-Type").orElse("").contains("text/css"));

            for (String jsFile : List.of("playground.js", "playground-worker.js")) {
                HttpResponse<String> jsResp =
                        client.send(
                                HttpRequest.newBuilder(URI.create(server.url() + jsFile))
                                        .GET()
                                        .build(),
                                HttpResponse.BodyHandlers.ofString());
                Assertions.assertEquals(200, jsResp.statusCode());
                Assertions.assertTrue(
                        jsResp.headers()
                                .firstValue("Content-Type")
                                .orElse("")
                                .contains("javascript"),
                        "Expected JS Content-Type for " + jsFile);
            }
        }
    }

    private static String toJsString(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 16);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '"' -> sb.append("\\\"");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> sb.append(c);
            }
        }
        sb.append('"');
        return sb.toString();
    }

    private static boolean isNodeAvailable() {
        return nodeMajorVersion() >= 22;
    }

    private static int nodeMajorVersion() {
        try {
            Process p = new ProcessBuilder("node", "-v").redirectErrorStream(true).start();
            String v = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            if (p.waitFor() != 0 || !v.startsWith("v")) {
                return -1;
            }
            int dot = v.indexOf('.');
            return Integer.parseInt(dot > 1 ? v.substring(1, dot) : v.substring(1));
        } catch (Exception e) {
            return -1;
        }
    }

    private static volatile Boolean supportsExnrefFlag;

    private static boolean hasExnrefFlag() {
        Boolean cached = supportsExnrefFlag;
        if (cached != null) {
            return cached;
        }
        synchronized (BabbleBabbleWasmTestCase.class) {
            if (supportsExnrefFlag != null) {
                return supportsExnrefFlag;
            }
            try {
                Process p =
                        new ProcessBuilder("node", "--experimental-wasm-exnref", "-e", "")
                                .redirectErrorStream(true)
                                .start();
                supportsExnrefFlag = (p.waitFor() == 0);
            } catch (Exception e) {
                supportsExnrefFlag = false;
            }
            return supportsExnrefFlag;
        }
    }

    private static ProcessBuilder nodeProcess(String... args) {
        List<String> cmd = new ArrayList<>(args.length + 2);
        cmd.add("node");
        if (hasExnrefFlag()) {
            cmd.add("--experimental-wasm-exnref");
        }
        for (String arg : args) {
            cmd.add(arg);
        }
        return new ProcessBuilder(cmd);
    }
}
