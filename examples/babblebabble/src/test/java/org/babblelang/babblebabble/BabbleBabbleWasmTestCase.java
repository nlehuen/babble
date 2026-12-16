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
    static final Path PLAYGROUND_ENTRY =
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
     * of {@code raytracer.wasm} ({@code examples/raytracer/raytracer_link.ba}), interprets all six
     * shared scenes from {@code examples/raytracer/scenes/} through {@code guest/raytracer.ba},
     * verifies that each scene compiled directly to Wasm and linked to the same exports renders the
     * exact same pixels, and checks camera orbiting.
     */
    @Test
    public void rendersGuestSceneThroughLinkedRaytracerWasm(@TempDir Path tmp) throws Exception {
        Assumptions.assumeTrue(isNodeAvailable(), "Node.js with Wasm 3.0 required");
        Path raytracerEntry = BabbleBabblePaths.resolve("examples/raytracer/raytracer_link.ba");
        Path scenesDir = BabbleBabblePaths.resolve("examples/raytracer/scenes");
        Path guestFacade = BabbleBabblePaths.resolve("examples/babblebabble/guest/raytracer.ba");
        Path bbWasm = compileWasm(PLAYGROUND_ENTRY, tmp.resolve("bb.wasm"));
        Path rtWasm = compileWasm(raytracerEntry, tmp.resolve("raytracer.wasm"));
        Files.copy(guestFacade, tmp.resolve("raytracer.ba"));

        String[][] cases = {
            {
                "three_spheres",
                "rt.render(build(imageWidth: 48, samplesPerPixel: 20))",
                "48x27"
            },
            {
                "weekend_cover",
                "rt.render(build(imageWidth: 32, samplesPerPixel: 4, maxDepth: 6, gridRadius: 2))",
                "32x18"
            },
            {
                "triceratops",
                "rt.render(build(imageWidth: 24, samplesPerPixel: 2, maxDepth: 4))",
                "24x24"
            },
            {
                "cornell_box",
                "rt.render(build(imageWidth: 24, samplesPerPixel: 4, maxDepth: 6))",
                "24x24"
            },
            {
                "sdf_cube",
                "rt.render(build(imageWidth: 24, samplesPerPixel: 2, maxDepth: 4))",
                "24x13"
            },
            {
                "sdf_sculpture",
                "rt.render(build(imageWidth: 32, samplesPerPixel: 4, maxDepth: 6))",
                "32x18"
            },
        };

        List<String> nodeArgs = new ArrayList<>();
        nodeArgs.add("-e");
        String runnerJs =
                """
                const fs = require('fs');
                const [bbWasm, rtWasm, facadePath, ...triples] = process.argv.slice(1);
                const mjs = (wasm) => require('url').pathToFileURL(wasm.replace(/\\.wasm$/, '.mjs')).href;
                (async () => {
                  const bbMod = await import(mjs(bbWasm));
                  const bbBytes = fs.readFileSync(bbWasm);
                  const rtMod = await import(mjs(rtWasm));
                  const rtBytes = fs.readFileSync(rtWasm);
                  const facadeSrc = fs.readFileSync(facadePath, 'utf8');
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
                    const rt = await rtMod.instantiateBabble(rtBytes, { imports: { image } });
                    rt.exports._start();
                    return rt.exports;
                  };
                  const out = [];
                  let firstInterpreted = null;
                  let firstHash = null;
                  for (let i = 0; i < triples.length; i += 3) {
                    const name = triples[i];
                    const scenePath = triples[i + 1];
                    const sceneWasm = triples[i + 2];
                    const interpreted = await link();
                    let res = '';
                    await bbMod.runWasmBytes(bbBytes, {
                      host: {
                        raytracer: interpreted,
                        playground: {
                          getSource: () => fs.readFileSync(scenePath, 'utf8'),
                          loadModule: (spec) => spec === 'raytracer.ba' ? facadeSrc : null,
                          writeOut: (s) => out.push('OUT:' + s),
                          writeResult: (s) => { res = s; },
                          writeError: (s) => { throw new Error(name + ': ' + s); },
                        },
                      },
                    });
                    const interpretedHash = hash();
                    if (firstInterpreted === null) {
                      firstInterpreted = interpreted;
                      firstHash = interpretedHash;
                    }
                    await (await import(mjs(sceneWasm))).runWasmBytes(fs.readFileSync(sceneWasm), {
                      host: { raytracer: await link() },
                    });
                    out.push(name + ':' + res + ':' + (interpretedHash === hash() ? 'SAME' : 'DIFFERENT'));
                  }
                  firstInterpreted.orbit(90.0, 10.0);
                  out.push('H:' + firstInterpreted.rerender(1));
                  out.push(hash() === firstHash ? 'UNMOVED' : 'ORBITED');
                  out.push('NONE:' + (await link()).rerender(1));
                  process.stdout.write(out.join('\\n'));
                })().catch((e) => { console.error(e); process.exit(1); });
                """;
        nodeArgs.add(runnerJs);
        nodeArgs.add(bbWasm.toString());
        nodeArgs.add(rtWasm.toString());
        nodeArgs.add(guestFacade.toString());

        List<String> expectedLines = new ArrayList<>();
        for (String[] c : cases) {
            String name = c[0];
            String call = c[1];
            String expectedSize = c[2];
            String sceneSrc =
                    Files.readString(scenesDir.resolve(name + ".ba"), StandardCharsets.UTF_8)
                            + "\n"
                            + call
                            + "\n";
            Path sceneBa = tmp.resolve(name + "_guest.ba");
            Path sceneWasm = tmp.resolve(name + "_guest.wasm");
            Files.writeString(sceneBa, sceneSrc, StandardCharsets.UTF_8);
            compileWasm(sceneBa, sceneWasm);
            nodeArgs.add(name);
            nodeArgs.add(sceneBa.toString());
            nodeArgs.add(sceneWasm.toString());
            expectedLines.add(name + ":" + expectedSize + ":SAME");
        }
        expectedLines.add("H:27");
        expectedLines.add("ORBITED");
        expectedLines.add("NONE:-1");

        Process p = nodeProcess(nodeArgs.toArray(String[]::new)).start();
        String stdout = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String stderr = new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        Assertions.assertEquals(0, p.waitFor(), "raytracer demo failed: " + stderr + stdout);
        Assertions.assertEquals(
                String.join("\n", expectedLines), stdout, "stderr: " + stderr);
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

            HttpResponse<String> facadeResp =
                    client.send(
                            HttpRequest.newBuilder(URI.create(server.url() + "guest/raytracer.ba"))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            Assertions.assertEquals(200, facadeResp.statusCode());
            Assertions.assertTrue(facadeResp.body().contains("export def render"));

            int raytracerGroup =
                    resp.body().indexOf("<optgroup label=\"Raytracer (linked raytracer.wasm)\">");
            int languageTourGroup = resp.body().indexOf("<optgroup label=\"Language tour\">");
            Assertions.assertTrue(
                    raytracerGroup >= 0 && raytracerGroup < languageTourGroup,
                    "Raytracer optgroup should appear above Language tour in playground.html");
            int firstOption = resp.body().indexOf("<option ", raytracerGroup);
            Assertions.assertTrue(
                    firstOption > raytracerGroup
                            && resp.body()
                                    .regionMatches(
                                            firstOption,
                                            "<option value=\"weekend_cover\"",
                                            0,
                                            "<option value=\"weekend_cover\"".length()),
                    "First example selector option should be weekend_cover");

            Path sharedScenesDir = BabbleBabblePaths.resolve("examples/raytracer/scenes");
            Path copiedScenesDir = PLAYGROUND_HTML_DIR.resolve("target/scenes");
            for (String sceneName :
                    List.of(
                            "weekend_cover",
                            "three_spheres",
                            "triceratops",
                            "cornell_box",
                            "sdf_cube",
                            "sdf_sculpture")) {
                Assertions.assertTrue(
                        resp.body().contains("value=\"" + sceneName + "\""),
                        "playground.html should list preset " + sceneName);
                Assertions.assertTrue(
                        Files.exists(sharedScenesDir.resolve(sceneName + ".ba")),
                        "Missing shared scene " + sceneName + ".ba");
                if (Files.isDirectory(copiedScenesDir)) {
                    HttpResponse<String> sceneResp =
                            client.send(
                                    HttpRequest.newBuilder(
                                                    URI.create(
                                                            server.url()
                                                                    + "target/scenes/"
                                                                    + sceneName
                                                                    + ".ba"))
                                            .GET()
                                            .build(),
                                    HttpResponse.BodyHandlers.ofString());
                    Assertions.assertEquals(200, sceneResp.statusCode());
                    Assertions.assertTrue(sceneResp.body().contains("import(\"raytracer.ba\")"));
                }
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

    static boolean isNodeAvailable() {
        return nodeMajorVersion() >= 24;
    }

    static int nodeMajorVersion() {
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

    static ProcessBuilder nodeProcess(String... args) {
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
