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
                      raytracer: new Proxy({}, { get: () => () => { throw new Error('no raytracer'); } }),
                      playground: {
                        getSource: () => src,
                        loadModule: () => null,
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
        Process p =
                nodeProcess("-e", runnerJs)
                        .redirectErrorStream(false)
                        .start();
        String stdout = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String stderr = new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        int exit = p.waitFor();
        Assertions.assertEquals(
                0, exit, label + " failed (exit=" + exit + "): " + stderr + " stdout=" + stdout);
        return stdout;
    }

    /**
     * The raytracer demo: links the playground's {@code wasm.raytracer.*} imports to the exports
     * of {@code raytracer.wasm} ({@code examples/raytracer/raytracer_link.ba}), interprets {@code
     * guest/spheres.ba} through {@code guest/raytracer.ba}, and checks that the same scene compiled
     * to Wasm and linked to the same exports renders the same pixels, then orbits the camera.
     */
    @Test
    public void rendersGuestSceneThroughLinkedRaytracerWasm(@TempDir Path tmp) throws Exception {
        Assumptions.assumeTrue(isNodeAvailable(), "Node.js with Wasm 3.0 required");
        Path raytracerEntry = BabbleBabblePaths.resolve("examples/raytracer/raytracer_link.ba");
        Path guestDir = BabbleBabblePaths.resolve("examples/babblebabble/guest");
        Path bbWasm = compileWasm(PLAYGROUND_ENTRY, tmp.resolve("bb.wasm"));
        Path rtWasm = compileWasm(raytracerEntry, tmp.resolve("raytracer.wasm"));
        String scene =
                Files.readString(guestDir.resolve("spheres.ba"), StandardCharsets.UTF_8)
                        .replace("width: 320", "width: 48")
                        .replace("samples: 16", "samples: 2");
        Files.writeString(tmp.resolve("scene.ba"), scene, StandardCharsets.UTF_8);
        Files.copy(guestDir.resolve("raytracer.ba"), tmp.resolve("raytracer.ba"));
        Path sceneWasm = compileWasm(tmp.resolve("scene.ba"), tmp.resolve("scene.wasm"));

        String runnerJs =
                """
                const fs = require('fs');
                const [bbWasm, rtWasm, sceneWasm, facadePath, scenePath] = process.argv.slice(1);
                const mjs = (wasm) => require('url').pathToFileURL(wasm.replace(/\\.wasm$/, '.mjs')).href;
                (async () => {
                  const rtMod = await import(mjs(rtWasm));
                  let pixels = null, width = 0;
                  const image = {
                    begin(w, h) { width = w; pixels = new Uint8Array(w * h * 3); },
                    setPixel(x, y, r, g, b) { pixels.set([r, g, b], (y * width + x) * 3); },
                    endRow() {},
                  };
                  const hash = () => {
                    let h = 2166136261;
                    for (const v of pixels) h = Math.imul(h ^ v, 16777619) >>> 0;
                    return h.toString(16);
                  };
                  const link = async () => {
                    const rt = await rtMod.instantiateBabble(fs.readFileSync(rtWasm), { imports: { image } });
                    rt.exports._start();
                    return rt.exports;
                  };
                  const out = [];
                  const interpreted = await link();
                  await (await import(mjs(bbWasm))).runWasmBytes(fs.readFileSync(bbWasm), {
                    host: {
                      raytracer: interpreted,
                      playground: {
                        getSource: () => fs.readFileSync(scenePath, 'utf8'),
                        loadModule: (spec) => spec === 'raytracer.ba' ? fs.readFileSync(facadePath, 'utf8') : null,
                        writeOut: (s) => out.push(s),
                        writeResult: (s) => out.push('RES:' + s),
                        writeError: (s) => out.push('ERR:' + s),
                      },
                    },
                  });
                  const interpretedHash = hash();
                  await (await import(mjs(sceneWasm))).runWasmBytes(fs.readFileSync(sceneWasm), {
                    host: { raytracer: await link() },
                  });
                  out.push(interpretedHash === hash() ? 'SAME' : 'DIFFERENT');
                  interpreted.orbit(90.0, 10.0);
                  out.push('H:' + interpreted.rerender(1));
                  out.push(hash() === interpretedHash ? 'UNMOVED' : 'ORBITED');
                  out.push('NONE:' + (await link()).rerender(1));
                  process.stdout.write(out.join('\\n'));
                })().catch((e) => { console.error(e); process.exit(1); });
                """;
        Process p =
                nodeProcess(
                                "-e",
                                runnerJs,
                                bbWasm.toString(),
                                rtWasm.toString(),
                                sceneWasm.toString(),
                                guestDir.resolve("raytracer.ba").toString(),
                                tmp.resolve("scene.ba").toString())
                        .start();
        String stdout = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String stderr = new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        Assertions.assertEquals(0, p.waitFor(), "raytracer demo failed: " + stderr + stdout);
        Assertions.assertEquals(
                "RES:48x27\nSAME\nH:27\nORBITED\nNONE:-1", stdout, "stderr: " + stderr);
    }

    private static Path compileWasm(Path entry, Path outWasm) throws Exception {
        Babblec.compileWasm(
                entry,
                entry.getParent(),
                outWasm,
                CompilationTarget.WASM_JS,
                new SimpleScriptContext(),
                2,
                false,
                List.of(),
                null);
        Assertions.assertTrue(Files.exists(outWasm), "Missing " + outWasm);
        return outWasm;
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

    /**
     * {@code playground.js} embeds every {@code guest/*.ba} file between its {@code BEGIN
     * GUEST_SOURCES} and {@code END GUEST_SOURCES} markers, so a flat copy of the playground files
     * (a hosting deploy without the {@code guest/} folder) still has the raytracer presets. Pass
     * {@code -Dbabblebabble.updatePlayground=true} to regenerate the block after editing a guest
     * file.
     */
    @Test
    public void playgroundEmbedsGuestSources() throws Exception {
        Path guestDir = PLAYGROUND_HTML_DIR.resolve("guest");
        List<Path> guestFiles;
        try (var files = Files.list(guestDir)) {
            guestFiles =
                    files.filter(f -> f.getFileName().toString().endsWith(".ba")).sorted().toList();
        }
        StringBuilder block = new StringBuilder();
        block.append("// BEGIN GUEST_SOURCES\n")
                .append("// Generated from guest/*.ba by BabbleBabbleWasmTestCase")
                .append(" (-Dbabblebabble.updatePlayground=true): do not edit.\n")
                .append("const GUEST_SOURCES = {\n");
        for (Path f : guestFiles) {
            String src = Files.readString(f, StandardCharsets.UTF_8);
            String literal =
                    src.replace("\\", "\\\\").replace("`", "\\`").replace("${", "\\${");
            block.append("  '")
                    .append(f.getFileName())
                    .append("': `")
                    .append(literal)
                    .append("`,\n");
        }
        block.append("};\n// END GUEST_SOURCES\n");

        Path js = PLAYGROUND_HTML_DIR.resolve("playground.js");
        String content = Files.readString(js, StandardCharsets.UTF_8);
        int begin = content.indexOf("// BEGIN GUEST_SOURCES\n");
        String endMarker = "// END GUEST_SOURCES\n";
        int end = content.indexOf(endMarker);
        Assertions.assertTrue(
                begin >= 0 && end > begin, "playground.js lacks the GUEST_SOURCES markers");
        String current = content.substring(begin, end + endMarker.length());
        if (!current.contentEquals(block)
                && Boolean.getBoolean("babblebabble.updatePlayground")) {
            Files.writeString(
                    js,
                    content.substring(0, begin)
                            + block
                            + content.substring(end + endMarker.length()),
                    StandardCharsets.UTF_8);
            return;
        }
        Assertions.assertEquals(
                block.toString(),
                current,
                "playground.js is out of date with guest/*.ba: rerun this test with"
                        + " -Dbabblebabble.updatePlayground=true");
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
        return nodeMajorVersion() >= 24;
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
