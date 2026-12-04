package org.babblelang.tests;

import com.sun.net.httpserver.SimpleFileServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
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
 * WebAssembly 3.0 self-hosting tests for {@code babblebabble} ({@code BIP035-P5} / M5): compiles
 * {@code src/main/babble/babblebabble/wasm_playground.ba} with {@code -target wasm-js} at both
 * {@code -O1} and {@code -O2} (passing {@code WasmVerifier}), executes guest Babble scripts inside
 * Node.js (V8), and verifies the static browser playground HTML is served by {@link DevServer}.
 */
public class BabbleBabbleWasmTestCase {
    private static final Path PLAYGROUND_ENTRY =
            Path.of("src/main/babble/babblebabble/wasm_playground.ba");

    private static final Path PLAYGROUND_HTML_DIR = Path.of("examples/babblebabble");

    @Test
    public void compilesAndExecutesGuestBabbleInWasmAtO1AndO2(@TempDir Path tmp) throws Exception {
        Assumptions.assumeTrue(NodeWasmRunner.isNodeAvailable(), "Node.js with Wasm 3.0 required");
        // Only run once per mvn test (in compile -O1 or when -Pbabblebabble is active)
        boolean runHere =
                Boolean.getBoolean("babblebabble.fullParity")
                        || ("compile".equals(System.getProperty("babble.mode", "compile"))
                                && "1".equals(System.getProperty("babble.opt", "1")));
        Assumptions.assumeTrue(runHere, "Run once per test suite invocation");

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

            byte[] wasmBytes = Files.readAllBytes(outWasm);
            String mjsSource = Files.readString(outMjs);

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
            String hostJs =
                    "(() => {\n"
                            + "  const src = "
                            + toJsString(guestSrc)
                            + ";\n"
                            + "  return {\n"
                            + "    playground: {\n"
                            + "      getSource: () => src,\n"
                            + "      writeOut: (s) => stdoutChunks.push(String(s)),\n"
                            + "      writeResult: (s) => stdoutChunks.push('RES:' + String(s) + '\\n'),\n"
                            + "      writeError: (s) => stdoutChunks.push('ERR:' + String(s) + '\\n')\n"
                            + "    }\n"
                            + "  };\n"
                            + "})()";
            NodeWasmRunner.RunOutcome okRun =
                    NodeWasmRunner.runJs(wasmBytes, mjsSource, List.of(), hostJs);
            Assertions.assertTrue(
                    okRun.ok(), "Wasm -O" + opt + " execution failed: " + okRun.error());
            Assertions.assertEquals(
                    "wasm:554049\nRES:102\n",
                    okRun.stdout(),
                    "Unexpected Wasm -O" + opt + " output");

            // 2. Guest error reporting inside Wasm playground
            String errHostJs =
                    "(() => ({\n"
                            + "  playground: {\n"
                            + "    getSource: () => 'throw exception(\"wasm-boom\")',\n"
                            + "    writeOut: (s) => stdoutChunks.push(String(s)),\n"
                            + "    writeResult: (s) => stdoutChunks.push('RES:' + String(s)),\n"
                            + "    writeError: (s) => stdoutChunks.push('ERR:' + String(s))\n"
                            + "  }\n"
                            + "}))()";
            NodeWasmRunner.RunOutcome errRun =
                    NodeWasmRunner.runJs(wasmBytes, mjsSource, List.of(), errHostJs);
            Assertions.assertTrue(errRun.ok(), "Guest error should be caught by playground");
            Assertions.assertTrue(
                    errRun.stdout().contains("ERR:wasm-boom"),
                    "Expected caught guest error, got: " + errRun.stdout());
        }
    }

    @Test
    public void devServerServesPlaygroundHtml() throws Exception {
        Assertions.assertTrue(
                Files.exists(PLAYGROUND_HTML_DIR.resolve("playground.html")),
                "Missing examples/babblebabble/playground.html");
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
}
