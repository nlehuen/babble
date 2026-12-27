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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.script.SimpleScriptContext;
import org.babblelang.analysis.model.CompilationTarget;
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

    static final Path PLAYGROUND_HTML_DIR = BabbleBabblePaths.resolve("examples/babblebabble");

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
                            List.of(BabbleBabblePaths.resolve("babble-syntax/src/main/babble")),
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
                            "<playground>",
                            "Wasm -O" + opt + " error case");
            Assertions.assertTrue(
                    errOut.contains("error[E0606]: wasm-boom")
                            && errOut.contains("--> <playground>:1:1"),
                    "Expected rich caught guest error, got: " + errOut);

            // 3. Real /workspace sourcePath + compiler hygiene warning routing via writeWarning
            String warnOut =
                    runPlaygroundInNode(
                            outWasm,
                            outMjs,
                            "def calc = fn (): int -> (\n    var neverMutated = 41\n    neverMutated + 1\n)\ncalc()\n",
                            "/workspace/app.ba",
                            "Wasm -O" + opt + " warning case");
            Assertions.assertTrue(
                    warnOut.contains("WARN:warning[W0018]")
                            && warnOut.contains("--> /workspace/app.ba:2:9")
                            && warnOut.contains("DIAGS:")
                            && warnOut.contains("\"code\":\"W0018\"")
                            && warnOut.contains("\"file\":\"/workspace/app.ba\"")
                            && warnOut.contains("RES:42\n"),
                    "Expected W0018 warning + structured JSON diagnostics + RES:42, got: "
                            + warnOut);
        }
    }

    private static String runPlaygroundInNode(
            Path wasmPath, Path mjsPath, String guestSrc, String label) throws Exception {
        return runPlaygroundInNode(wasmPath, mjsPath, guestSrc, "<playground>", label);
    }

    private static String runPlaygroundInNode(
            Path wasmPath, Path mjsPath, String guestSrc, String sourcePath, String label)
            throws Exception {
        String runnerJs =
                """
                const fs = require('fs');
                (async () => {
                  const mod = await import(%s);
                  const bytes = fs.readFileSync(%s);
                  const out = [];
                  const src = %s;
                  const srcPath = %s;
                  await mod.runWasmBytes(bytes, {
                    args: [],
                    stdout: (s) => out.push(String(s)),
                    stderr: (s) => out.push(String(s)),
                    host: {
                      raytracer: new Proxy({}, { get: () => () => { throw new Error('no raytracer'); } }),
                      doom: new Proxy({}, { get: () => () => { throw new Error('no doom'); } }),
                      playground: {
                        getSource: () => src,
                        getSourcePath: () => srcPath,
                        loadModule: () => null,
                        writeOut: (s) => out.push(String(s)),
                        writeWarning: (s) => out.push('WARN:' + String(s) + '\\n'),
                        writeResult: (s) => out.push('RES:' + String(s) + '\\n'),
                        writeError: (s) => out.push('ERR:' + String(s) + '\\n'),
                        writeDiagnosticsJson: (s) => out.push('DIAGS:' + String(s) + '\\n'),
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
                                toJsString(guestSrc),
                                toJsString(sourcePath));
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
     * of {@code raytracer.wasm} ({@code examples/raytracer/raytracer_link.ba}), interprets all
     * seven shared scenes from {@code examples/raytracer/scenes/} through {@code guest/raytracer.ba},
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
            {
                "fractal_terrain",
                "rt.render(build(imageWidth: 32, samplesPerPixel: 4, maxDepth: 6, gridRes: 20, erosionSteps: 5000))",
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
                        doom: new Proxy({}, { get: () => () => { throw new Error('no doom'); } }),
                        playground: {
                          getSource: () => fs.readFileSync(scenePath, 'utf8'),
                          getSourcePath: () => scenePath,
                          loadModule: (spec) => spec === 'raytracer.ba' ? facadeSrc : null,
                          writeOut: (s) => out.push('OUT:' + s),
                          writeWarning: () => {},
                          writeResult: (s) => { res = s; },
                          writeError: (s) => { throw new Error(name + ': ' + s); },
                          writeDiagnosticsJson: () => {},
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
                  const orbitedHash = hash();
                  out.push(orbitedHash === firstHash ? 'UNMOVED' : 'ORBITED');
                  firstInterpreted.pan(0.35, -0.20);
                  out.push('HPAN:' + firstInterpreted.rerender(1));
                  const pannedHash = hash();
                  out.push(pannedHash === orbitedHash ? 'UNPANNED' : 'PANNED');
                  firstInterpreted.zoom(0.5);
                  out.push('HZOOM:' + firstInterpreted.rerender(1));
                  const zoomedHash = hash();
                  out.push(zoomedHash === pannedHash ? 'UNZOOMED' : 'ZOOMED');
                  firstInterpreted.resetView();
                  out.push('HRESET:' + firstInterpreted.rerender(0));
                  out.push(hash() === firstHash ? 'RESET_SAME' : 'RESET_DIFF');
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
        expectedLines.add("HPAN:27");
        expectedLines.add("PANNED");
        expectedLines.add("HZOOM:27");
        expectedLines.add("ZOOMED");
        expectedLines.add("HRESET:27");
        expectedLines.add("RESET_SAME");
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
                List.of(BabbleBabblePaths.resolve("babble-syntax/src/main/babble")),
                null);
        Assertions.assertTrue(Files.exists(outWasm), "Missing " + outWasm);
        return outWasm;
    }

    @Test
    public void interpretsDoomLauncherGuestModuleInPlaygroundWasm(@TempDir Path tmp)
            throws Exception {
        Assumptions.assumeTrue(isNodeAvailable(), "Node.js with Wasm 3.0 required");
        Path bbWasm = compileWasm(PLAYGROUND_ENTRY, tmp.resolve("bb.wasm"));
        Path doomFacade = BabbleBabblePaths.resolve("examples/babblebabble/guest/doom.ba");

        String runnerJs =
                """
                const fs = require('fs');
                const [bbWasm, facadePath] = process.argv.slice(1);
                const mjs = require('url').pathToFileURL(bbWasm.replace(/\\.wasm$/, '.mjs')).href;
                (async () => {
                  const bbMod = await import(mjs);
                  const bbBytes = fs.readFileSync(bbWasm);
                  const facadeSrc = fs.readFileSync(facadePath, 'utf8');
                  const calls = [];
                  let res = '';
                  const guestSrc = `
                    def doom = import("doom.ba")
                    doom.launch(
                        wad: "freedoom1.wad",
                        episode: 1,
                        mission: 3,
                        skill: doom.Skill.ULTRA_VIOLENCE,
                        width: 640,
                        height: 400,
                        godMode: true,
                        allWeapons: true,
                        mouseSensitivity: 1.5
                    )
                  `;
                  await bbMod.runWasmBytes(bbBytes, {
                    host: {
                      raytracer: new Proxy({}, { get: () => () => { throw new Error('no raytracer'); } }),
                      doom: {
                        setWad(name) { calls.push('wad:' + name); return 1; },
                        configure(ep, mp, sk, w, h, fl, sens) {
                          calls.push('cfg:' + [ep, mp, sk, w, h, fl, sens].join(','));
                          return 1;
                        },
                        launch() { calls.push('launch'); return 1; },
                      },
                      playground: {
                        getSource: () => guestSrc,
                        getSourcePath: () => '/workspace/examples/doom_launcher.ba',
                        loadModule: (spec) => spec === 'doom.ba' ? facadeSrc : null,
                        writeOut: () => {},
                        writeWarning: () => {},
                        writeResult: (s) => { res = s; },
                        writeError: (s) => { throw new Error('guest error: ' + s); },
                        writeDiagnosticsJson: () => {},
                      },
                    },
                  });
                  process.stdout.write(calls.join('|') + '=>' + res);
                })().catch((e) => { console.error(e); process.exit(1); });
                """;
        Process p =
                nodeProcess("-e", runnerJs, bbWasm.toString(), doomFacade.toString())
                        .redirectErrorStream(false)
                        .start();
        String stdout = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String stderr = new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        Assertions.assertEquals(0, p.waitFor(), "doom launcher test failed: " + stderr + stdout);
        // flags = 1 (startImmediately) | 2 (godMode) | 4 (allWeapons) = 7
        Assertions.assertEquals(
                "wad:freedoom1.wad|cfg:1,3,4,640,400,7,1.5|launch=>Doom E1M3 (640x400, freedoom1.wad)",
                stdout);
    }

    @Test
    public void devServerServesPlaygroundHtml() throws Exception {
        for (String file :
                List.of(
                        "playground.html",
                        "playground.css",
                        "playground.js",
                        "playground-io.js",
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

            for (String jsFile : List.of("playground.js", "playground-io.js", "playground-worker.js")) {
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

            HttpResponse<String> doomFacadeResp =
                    client.send(
                            HttpRequest.newBuilder(URI.create(server.url() + "guest/doom.ba"))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            Assertions.assertEquals(200, doomFacadeResp.statusCode());
            Assertions.assertTrue(doomFacadeResp.body().contains("export def launch"));

            for (String requiredId :
                    List.of(
                            "id=\"githubLink\"",
                            "https://github.com/nlehuen/babble",
                            "id=\"shareBtn\"",
                            "id=\"workspaceGrid\"",
                            "id=\"navPanel\"",
                            "id=\"newFileBtn\"",
                            "id=\"importFileBtn\"",
                            "id=\"exportZipBtn\"",
                            "id=\"examplesList\"",
                            "id=\"userFilesList\"",
                            "id=\"systemToggleBtn\"",
                            "id=\"inlayHintsBtn\"",
                            "id=\"readOnlyBanner\"",
                            "id=\"resetBtn\"",
                            "id=\"maximizeEditorBtn\"",
                            "id=\"consoleTabBtn\"",
                            "id=\"explainPane\"",
                            "id=\"maximizeConsoleBtn\"",
                            "id=\"screenPanel\"",
                            "id=\"savePngBtn\"",
                            "id=\"fullscreenScreenBtn\"",
                            "id=\"maximizeScreenBtn\"",
                            "/workspace/examples/weekend_cover.ba")) {
                Assertions.assertTrue(
                        resp.body().contains(requiredId),
                        "Missing expected playground element in playground.html: " + requiredId);
            }

            String playgroundJs =
                    Files.readString(
                            PLAYGROUND_HTML_DIR.resolve("playground.js"), StandardCharsets.UTF_8);
            Path sharedScenesDir = BabbleBabblePaths.resolve("examples/raytracer/scenes");
            Path copiedScenesDir = PLAYGROUND_HTML_DIR.resolve("target/scenes");
            List<String> sceneNames = extractRaytracerSceneOptions(playgroundJs);
            Assertions.assertTrue(
                    sceneNames.size() >= 6,
                    "Expected >= 6 raytracer scene presets in playground.js, got: " + sceneNames);
            Assertions.assertEquals(
                    "weekend_cover",
                    sceneNames.get(0),
                    "First raytracer example should be weekend_cover");
            for (String sceneName : sceneNames) {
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

    static List<String> extractRaytracerSceneOptions(String playgroundJs) {
        Matcher sceneMatcher =
                Pattern.compile("sceneFile:\\s*'([^']+)\\.ba'").matcher(playgroundJs);
        List<String> scenes = new ArrayList<>();
        while (sceneMatcher.find()) {
            scenes.add(sceneMatcher.group(1));
        }
        return scenes;
    }

    @Test
    public void playgroundScriptsInitializeRunAndOrbitInNode(@TempDir Path tmp) throws Exception {
        Assumptions.assumeTrue(isNodeAvailable(), "Node.js with Wasm 3.0 required");

        String playgroundJs =
                Files.readString(
                        PLAYGROUND_HTML_DIR.resolve("playground.js"), StandardCharsets.UTF_8);
        List<String> sceneNames = extractRaytracerSceneOptions(playgroundJs);
        for (String file :
                List.of(
                        "playground.html",
                        "playground.css",
                        "playground.js",
                        "playground-io.js",
                        "playground-worker.js")) {
            Files.copy(PLAYGROUND_HTML_DIR.resolve(file), tmp.resolve(file));
        }
        Files.createDirectories(tmp.resolve("guest"));
        Files.copy(
                PLAYGROUND_HTML_DIR.resolve("guest/raytracer.ba"),
                tmp.resolve("guest/raytracer.ba"));
        Path scenesDir = BabbleBabblePaths.resolve("examples/raytracer/scenes");
        Files.createDirectories(tmp.resolve("scenes"));
        for (String scene : sceneNames) {
            Files.copy(scenesDir.resolve(scene + ".ba"), tmp.resolve("scenes/" + scene + ".ba"));
        }

        Path prebuiltCoreWasm = PLAYGROUND_HTML_DIR.resolve("target/playground-core.wasm");
        Path prebuiltCoreMjs = PLAYGROUND_HTML_DIR.resolve("target/playground-core.mjs");
        if (Files.isRegularFile(prebuiltCoreWasm) && Files.isRegularFile(prebuiltCoreMjs)) {
            Files.copy(prebuiltCoreWasm, tmp.resolve("playground-core.wasm"));
            Files.copy(prebuiltCoreMjs, tmp.resolve("playground-core.mjs"));
        } else {
            Path coreEntry =
                    BabbleBabblePaths.resolve(
                            "examples/babblebabble/src/main/babble/playground/wasm_core.ba");
            Babblec.compileWasm(
                    coreEntry,
                    coreEntry.getParent(),
                    tmp.resolve("playground-core.wasm"),
                    CompilationTarget.WASM_JS,
                    new SimpleScriptContext(),
                    2,
                    false,
                    List.of(),
                    null);
        }

        byte[] dummyWasm = new byte[] {0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00};
        Files.write(tmp.resolve("babblebabble.wasm"), dummyWasm);
        Files.write(tmp.resolve("raytracer.wasm"), dummyWasm);
        Files.writeString(
                tmp.resolve("raytracer.mjs"),
                """
                export async function instantiateBabble(_bytes, { imports }) {
                  let yaw = 0;
                  let pitch = 0;
                  let zoomScale = 1;
                  let panX = 0;
                  let panY = 0;
                  let hasScene = false;
                  const trace = () => {
                    imports.image.begin(4, 2);
                    for (let y = 0; y < 2; y++) {
                      for (let x = 0; x < 4; x++) {
                        imports.image.setPixel(
                          x, y,
                          (Math.round(yaw) + Math.round(panX * 100)) & 255,
                          (Math.round(pitch) + Math.round(panY * 100)) & 255,
                          (x + y + Math.round(100 / zoomScale)) & 255);
                      }
                      imports.image.endRow(y);
                    }
                    return 2;
                  };
                  return {
                    exports: {
                      _start() {},
                      orbit(y, p) {
                        yaw = y;
                        pitch = p;
                      },
                      zoom(z) {
                        zoomScale = z;
                      },
                      pan(dx, dy) {
                        panX += dx;
                        panY += dy;
                      },
                      resetView() {
                        yaw = 0;
                        pitch = 0;
                        zoomScale = 1;
                        panX = 0;
                        panY = 0;
                      },
                      renderScene() {
                        hasScene = true;
                        return trace();
                      },
                      rerender(_samples) {
                        return hasScene ? trace() : -1;
                      },
                    },
                  };
                }
                """,
                StandardCharsets.UTF_8);
        Files.writeString(
                tmp.resolve("babblebabble.mjs"),
                """
                export async function runWasmBytes(_bytes, { host }) {
                  const src = host.playground.getSource();
                  const srcPath = host.playground.getSourcePath();
                  if (src.includes('SLOW_STOP_PROBE')) {
                    host.playground.writeOut('streamed-before-hang-1\\n');
                    await new Promise((r) => setTimeout(r, 45));
                    host.playground.writeOut('streamed-before-hang-2\\n');
                    await new Promise((r) => setTimeout(r, 10000));
                    return;
                  }
                  if (src.includes('DIAG_PROBE')) {
                    host.playground.writeWarning('warning[W0018]: unused mutability\\n --> ' + srcPath + ':1:1');
                    host.playground.writeError('error[E0101]: unknown identifier\\n --> /workspace/helper.ba:1:8');
                    return;
                  }
                  if (src.includes('import("helper.ba")')) {
                    const helper = host.playground.loadModule('helper.ba');
                    if (!helper || !helper.includes('fortyTwo')) {
                      throw new Error('Missing virtual helper.ba: ' + helper);
                    }
                    host.playground.writeResult('42');
                    return;
                  }
                  if (src.includes('rt.render(')) {
                    const facade = host.playground.loadModule('raytracer.ba');
                    if (!facade || !facade.includes('export def render')) {
                      throw new Error('Missing raytracer.ba facade');
                    }
                    host.raytracer.renderScene();
                    host.playground.writeResult('4x2');
                    return;
                  }
                  host.playground.writeOut('Point=Point(3, 4)\\n');
                  host.playground.writeResult('80');
                }
                """,
                StandardCharsets.UTF_8);

        String runnerJs =
                """
                const assert = require('node:assert/strict');
                const fs = require('node:fs');
                const path = require('node:path');
                const { pathToFileURL } = require('node:url');
                const { Worker: NodeWorker } = require('node:worker_threads');

                const [dir, serverUrl] = process.argv.slice(1);
                const html = fs.readFileSync(path.join(dir, 'playground.html'), 'utf8');

                const makeEl = (extra = {}) => {
                  const classes = new Set();
                  return {
                    value: '',
                    textContent: '',
                    disabled: false,
                    hidden: false,
                    width: 320,
                    height: 180,
                    style: {},
                    dataset: {},
                    attrs: {},
                    children: [],
                    listeners: {},
                    classList: {
                      add(c) { classes.add(c); },
                      remove(c) { classes.delete(c); },
                      contains(c) { return classes.has(c); },
                    },
                    setAttribute(k, v) {
                      this.attrs[k] = String(v);
                    },
                    addEventListener(type, fn) {
                      (this.listeners[type] ||= []).push(fn);
                    },
                    dispatch(type, event = {}) {
                      for (const fn of this.listeners[type] || []) fn(event);
                    },
                    appendChild(node) {
                      this.children.push(node);
                      this.textContent += node.textContent || '';
                    },
                    replaceChildren(...nodes) {
                      this.children = [...nodes];
                      this.textContent = nodes.map((n) => n.textContent || '').join('');
                    },
                    getContext() {
                      return {
                        createImageData: (w, h) => ({
                          width: w,
                          height: h,
                          data: new Uint8ClampedArray(w * h * 4),
                        }),
                        putImageData() {},
                      };
                    },
                    setPointerCapture() {},
                    ...extra,
                  };
                };

                const findTreeButton = (root, targetPath) => {
                  for (const child of root.children || []) {
                    if (child.dataset && child.dataset.path === targetPath) return child;
                    const found = findTreeButton(child, targetPath);
                    if (found) return found;
                  }
                  return null;
                };

                const els = {};
                const idRe = /<([a-z0-9]+)\\b([^>]*\\bid="([^"]+)"[^>]*)>/gi;
                let idMatch;
                while ((idMatch = idRe.exec(html)) !== null) {
                  const attrs = idMatch[2];
                  const id = idMatch[3];
                  const widthMatch = /\\bwidth="(\\d+)"/i.exec(attrs);
                  const heightMatch = /\\bheight="(\\d+)"/i.exec(attrs);
                  const extra = {
                    disabled: /\\bdisabled\\b/i.test(attrs),
                    hidden: /\\bhidden\\b/i.test(attrs),
                  };
                  if (widthMatch) extra.width = Number(widthMatch[1]);
                  if (heightMatch) extra.height = Number(heightMatch[1]);
                  if (id === 'status') {
                    const textMatch = /<span\\b[^>]*\\bid="status"[^>]*>([^<]*)<\\/span>/i.exec(html);
                    if (textMatch) extra.textContent = textMatch[1];
                  }
                  els[id] = makeEl(extra);
                }

                globalThis.window = {
                  location: { href: pathToFileURL(path.join(dir, 'playground.html')).href },
                };
                globalThis.document = {
                  getElementById: (id) => (Object.hasOwn(els, id) ? els[id] : null),
                  createTextNode: (text) => ({ textContent: String(text) }),
                  createElement: () => makeEl(),
                };
                const origFetch = globalThis.fetch;
                globalThis.fetch = (input, init) => {
                  const url = typeof input === 'string'
                    ? new URL(input, serverUrl + 'playground.html').href
                    : input;
                  return origFetch(url, init);
                };

                const workerBootstrap = `
                  const { parentPort, workerData } = require('node:worker_threads');
                  const queue = [];
                  let ready = false;
                  const listeners = {};
                  globalThis.self = {
                    addEventListener(type, fn) {
                      (listeners[type] ||= []).push(fn);
                    },
                    postMessage(data, transfer) {
                      parentPort.postMessage(data, transfer);
                    },
                  };
                  parentPort.on('message', (data) => {
                    if (!ready) { queue.push(data); return; }
                    for (const fn of listeners.message || []) fn({ data });
                  });
                  import(workerData.workerUrl).then(() => {
                    ready = true;
                    for (const data of queue.splice(0)) {
                      for (const fn of listeners.message || []) fn({ data });
                    }
                  }).catch((err) => {
                    parentPort.postMessage({ __workerInitError: err && err.stack ? err.stack : String(err) });
                  });
                `;

                globalThis.Worker = class {
                  constructor(url) {
                    this.pageListeners = {};
                    this.terminated = false;
                    const workerUrl = pathToFileURL(path.resolve(dir, url)).href;
                    this.inner = new NodeWorker(workerBootstrap, {
                      eval: true,
                      workerData: { workerUrl },
                    });
                    this.inner.on('message', (data) => {
                      if (this.terminated) return;
                      if (data && data.__workerInitError) {
                        for (const fn of this.pageListeners.error || []) {
                          fn({ message: data.__workerInitError });
                        }
                        return;
                      }
                      for (const fn of this.pageListeners.message || []) fn({ data });
                    });
                    this.inner.on('error', (err) => {
                      if (this.terminated) return;
                      for (const fn of this.pageListeners.error || []) {
                        fn({ message: err && err.message ? err.message : String(err) });
                      }
                    });
                  }
                  addEventListener(type, fn) {
                    (this.pageListeners[type] ||= []).push(fn);
                  }
                  postMessage(data) {
                    if (!this.terminated) this.inner.postMessage(data);
                  }
                  terminate() {
                    this.terminated = true;
                    return this.inner.terminate();
                  }
                };

                const waitFor = async (cond, desc, failFast = () => '') => {
                  const deadline = Date.now() + 5000;
                  while (Date.now() < deadline) {
                    const err = failFast();
                    if (err) throw new Error(desc + ' aborted: ' + err);
                    if (cond()) return;
                    await new Promise((r) => setTimeout(r, 10));
                  }
                  throw new Error(
                    'Timed out waiting for ' + desc + ' (status=' + els.status.textContent
                    + ', output=' + els.output.textContent + ')',
                  );
                };

                (async () => {
                  await import(pathToFileURL(path.join(dir, 'playground.js')).href);
                  await waitFor(
                    () => !els.runBtn.disabled,
                    'playground init',
                    () => els.output.textContent,
                  );
                  assert.equal(els.output.textContent, '');
                  assert.ok(els.status.textContent.startsWith('Ready ('), els.status.textContent);
                  assert.ok(
                    els.status.textContent.includes('raytracer.wasm'),
                    els.status.textContent,
                  );
                  assert.equal(els.activeFilePath.textContent, '/workspace/examples/weekend_cover.ba');
                  assert.equal(els.screenPanel.hidden, true);
                  assert.equal(els.canvas.hidden, true);
                  assert.ok(els.editor.value.includes('import("raytracer.ba")'));
                  assert.ok(els.editor.value.includes('rt.render(build('));

                  // Collapsible navigation toggles cleanly
                  els.collapseNavBtn.dispatch('click');
                  assert.equal(els.workspaceGrid.classList.contains('nav-collapsed'), true);
                  assert.equal(els.navContent.hidden, true);
                  assert.equal(els.navRail.hidden, false);
                  els.expandNavBtn.dispatch('click');
                  assert.equal(els.workspaceGrid.classList.contains('nav-collapsed'), false);
                  assert.equal(els.navContent.hidden, false);
                  assert.equal(els.navRail.hidden, true);

                  // Maximize / restore editor and console panes
                  els.maximizeEditorBtn.dispatch('click');
                  assert.equal(els.workspaceGrid.classList.contains('maximized-editor'), true);
                  assert.equal(els.maximizeEditorBtn.attrs['aria-pressed'], 'true');
                  els.maximizeEditorBtn.dispatch('click');
                  assert.equal(els.workspaceGrid.classList.contains('maximized-editor'), false);
                  assert.equal(els.maximizeEditorBtn.attrs['aria-pressed'], 'false');

                  els.maximizeConsoleBtn.dispatch('click');
                  assert.equal(els.workspaceGrid.classList.contains('maximized-console'), true);
                  assert.equal(els.maximizeConsoleBtn.attrs['aria-pressed'], 'true');
                  els.maximizeConsoleBtn.dispatch('click');
                  assert.equal(els.workspaceGrid.classList.contains('maximized-console'), false);
                  assert.equal(els.maximizeConsoleBtn.attrs['aria-pressed'], 'false');

                  // Maximizing screen while screen is hidden is a no-op
                  els.maximizeScreenBtn.dispatch('click');
                  assert.equal(els.workspaceGrid.classList.contains('maximized-screen'), false);

                  els.runBtn.dispatch('click');
                  await waitFor(
                    () => !els.runBtn.disabled,
                    'weekend_cover run',
                    () => (
                      els.status.textContent === 'Worker failed' ? els.output.textContent : ''
                    ),
                  );
                  assert.equal(els.screenPanel.hidden, false);
                  assert.equal(els.splitterConsole.hidden, false);
                  assert.equal(els.canvas.hidden, false);
                  assert.equal(els.canvas.width, 4);
                  assert.equal(els.canvas.height, 2);
                  assert.equal(els.canvas.style['--canvas-aspect'], '2');
                  assert.ok(els.output.textContent.includes('=> 4x2'), els.output.textContent);

                  // Screen maximize & fullscreen toggle
                  els.maximizeScreenBtn.dispatch('click');
                  assert.equal(els.workspaceGrid.classList.contains('maximized-screen'), true);
                  assert.equal(els.maximizeScreenBtn.attrs['aria-pressed'], 'true');

                  let fsRequests = 0;
                  let fsExits = 0;
                  els.canvas.requestFullscreen = () => {
                    fsRequests++;
                    globalThis.document.fullscreenElement = els.canvas;
                    return Promise.resolve();
                  };
                  globalThis.document.exitFullscreen = () => {
                    fsExits++;
                    globalThis.document.fullscreenElement = null;
                    return Promise.resolve();
                  };
                  els.fullscreenScreenBtn.dispatch('click');
                  assert.equal(fsRequests, 1);
                  els.fullscreenScreenBtn.dispatch('click');
                  assert.equal(fsExits, 1);

                  els.maximizeScreenBtn.dispatch('click');
                  assert.equal(els.workspaceGrid.classList.contains('maximized-screen'), false);
                  assert.equal(els.maximizeScreenBtn.attrs['aria-pressed'], 'false');
                  assert.ok(
                    els.status.textContent.includes('drag the image to orbit, Shift+drag to pan, wheel to zoom'),
                    els.status.textContent,
                  );

                  // Column and console resize splitters update CSS custom properties and double-click resets
                  els.splitterLeft.dispatch('pointerdown', { button: 0, clientX: 200, pointerId: 3 });
                  els.splitterLeft.dispatch('pointermove', { clientX: 260 });
                  els.splitterLeft.dispatch('pointerup', {});
                  assert.notEqual(els.workspaceGrid.style['--col-left'], '1.0000fr');
                  els.splitterLeft.dispatch('dblclick', {});
                  assert.equal(els.workspaceGrid.style['--col-left'], '1.0000fr');
                  assert.equal(els.workspaceGrid.style['--col-mid'], '2.0000fr');
                  assert.equal(els.workspaceGrid.style['--col-right'], '3.0000fr');

                  els.splitterConsole.dispatch('pointerdown', { button: 0, clientY: 300, pointerId: 4 });
                  els.splitterConsole.dispatch('pointermove', { clientY: 380 });
                  els.splitterConsole.dispatch('pointerup', {});
                  assert.notEqual(els.rightCol.style['--row-console'], '1.0000');
                  els.splitterConsole.dispatch('dblclick', {});
                  assert.equal(els.rightCol.style['--row-console'], '1.0000');
                  assert.equal(els.rightCol.style['--row-screen'], '1.3500');

                  els.canvas.dispatch('pointerdown', { clientX: 100, clientY: 100, pointerId: 1 });
                  els.canvas.dispatch('pointermove', { clientX: 60, clientY: 120 });
                  els.canvas.dispatch('pointerup', {});
                  await waitFor(
                    () => els.status.textContent.includes('(yaw 20°, pitch 8°)'),
                    'orbit drag render',
                    () => (
                      els.status.textContent === 'Orbit failed'
                        || els.status.textContent === 'Worker failed'
                        ? els.output.textContent
                        : ''
                    ),
                  );

                  els.canvas.dispatch('pointerdown', { clientX: 80, clientY: 90, pointerId: 2, shiftKey: true });
                  els.canvas.dispatch('pointermove', { clientX: 100, clientY: 100, shiftKey: true });
                  els.canvas.dispatch('pointerup', { shiftKey: true });
                  await waitFor(
                    () => els.status.textContent.includes('(yaw 20°, pitch 8°, panned)'),
                    'shift+drag pan render',
                    () => (
                      els.status.textContent === 'Orbit failed'
                        || els.status.textContent === 'Worker failed'
                        ? els.output.textContent
                        : ''
                    ),
                  );

                  let prevented = false;
                  els.canvas.dispatch('wheel', {
                    deltaY: -120,
                    deltaMode: 0,
                    preventDefault() { prevented = true; },
                  });
                  assert.equal(prevented, true);
                  await waitFor(
                    () => els.status.textContent.includes('(yaw 20°, pitch 8°, zoom 120%, panned)'),
                    'wheel zoom render',
                    () => (
                      els.status.textContent === 'Orbit failed'
                        || els.status.textContent === 'Worker failed'
                        ? els.output.textContent
                        : ''
                    ),
                  );

                  els.canvas.dispatch('dblclick', {});
                  await waitFor(
                    () => els.status.textContent.includes('(yaw 0°, pitch 0°)'),
                    'orbit reset render',
                    () => (
                      els.status.textContent === 'Orbit failed'
                        || els.status.textContent === 'Worker failed'
                        ? els.output.textContent
                        : ''
                    ),
                  );
                  assert.ok(!els.status.textContent.includes('panned'), els.status.textContent);
                  assert.ok(!els.status.textContent.includes('zoom'), els.status.textContent);

                  const threeSpheresBtn = findTreeButton(els.examplesList, 'examples/three_spheres.ba');
                  assert.ok(threeSpheresBtn, 'Missing examples/three_spheres.ba nav button');
                  threeSpheresBtn.dispatch('click');
                  await waitFor(
                    () => els.editor.value.includes('Book 1 Chapter 13 scene'),
                    'three_spheres example load',
                  );
                  assert.ok(els.editor.value.includes('import("raytracer.ba")'));

                  // Switching to console-only script while screen is maximized auto-restores layout
                  els.maximizeScreenBtn.dispatch('click');
                  assert.equal(els.workspaceGrid.classList.contains('maximized-screen'), true);

                  const helloBtn = findTreeButton(els.examplesList, 'examples/hello.ba');
                  assert.ok(helloBtn, 'Missing examples/hello.ba nav button');
                  helloBtn.dispatch('click');
                  await waitFor(
                    () => els.editor.value.startsWith('def Point = record'),
                    'hello example load',
                  );

                  els.runBtn.dispatch('click');
                  await waitFor(
                    () => !els.runBtn.disabled,
                    'hello example run',
                    () => (
                      els.status.textContent === 'Worker failed' ? els.output.textContent : ''
                    ),
                  );
                  assert.equal(els.screenPanel.hidden, true);
                  assert.equal(els.canvas.hidden, true);
                  assert.equal(els.workspaceGrid.classList.contains('maximized-screen'), false);
                  assert.equal(els.maximizeScreenBtn.attrs['aria-pressed'], 'false');
                  assert.ok(
                    els.output.textContent.includes('Point=Point(3, 4)'),
                    els.output.textContent,
                  );
                  assert.ok(els.output.textContent.includes('=> 80'), els.output.textContent);

                  // Modify built-in example, then create custom virtual files & cross-import
                  els.editor.value = '# edited hello example\\n1 + 1\\n';
                  els.editor.dispatch('input');
                  assert.ok(els.activeFilePath.textContent.includes('(modified)'), els.activeFilePath.textContent);

                  els.newFileBtn.dispatch('click');
                  els.fileNameInput.value = 'helper.ba';
                  els.fileFormOkBtn.dispatch('click');
                  await waitFor(
                    () => els.activeFilePath.textContent === '/workspace/helper.ba',
                    'create helper.ba virtual file',
                  );
                  els.editor.value = 'export def fortyTwo = 42\\n';
                  els.editor.dispatch('input');

                  els.newFileBtn.dispatch('click');
                  els.fileNameInput.value = 'app';
                  els.fileFormOkBtn.dispatch('click');
                  await waitFor(
                    () => els.activeFilePath.textContent === '/workspace/app.ba',
                    'create app.ba virtual file',
                  );
                  assert.equal(els.resetBtn.hidden, true);
                  els.editor.value = 'def h = import("helper.ba")\\nh.fortyTwo\\n';
                  els.editor.dispatch('input');
                  els.runBtn.dispatch('click');
                  await waitFor(
                    () => !els.runBtn.disabled,
                    'virtual module cross-import run',
                    () => (els.status.textContent === 'Worker failed' ? els.output.textContent : ''),
                  );
                  assert.ok(els.output.textContent.includes('=> 42'), els.output.textContent);

                  // Also modify bitwise.ba so we can verify per-example Reset leaves other modified examples intact
                  findTreeButton(els.examplesList, 'examples/bitwise.ba').dispatch('click');
                  await waitFor(
                    () => els.activeFilePath.textContent.includes('examples/bitwise.ba'),
                    'load bitwise.ba',
                  );
                  els.editor.value = '# edited bitwise example\\n99\\n';
                  els.editor.dispatch('input');
                  assert.equal(els.resetAllExamplesBtn.hidden, false);

                  // Switch back to modified hello.ba and test per-example Reset confirmation
                  findTreeButton(els.examplesList, 'examples/hello.ba').dispatch('click');
                  await waitFor(
                    () => els.activeFilePath.textContent.includes('examples/hello.ba'),
                    'return to edited hello.ba',
                  );
                  assert.equal(els.resetBtn.hidden, false);
                  assert.ok(els.editor.value.includes('# edited hello example'), els.editor.value);
                  els.resetBtn.dispatch('click');
                  assert.equal(els.confirmModal.hidden, false);
                  els.confirmOkBtn.dispatch('click');
                  await waitFor(
                    () => els.editor.value.startsWith('def Point = record'),
                    'reset example restores pristine hello.ba',
                  );
                  assert.ok(!els.activeFilePath.textContent.includes('(modified)'));
                  assert.ok(
                    findTreeButton(els.userFilesList, 'helper.ba'),
                    'Resetting example must preserve custom virtual files',
                  );
                  assert.equal(els.resetAllExamplesBtn.hidden, true);
                  findTreeButton(els.examplesList, 'examples/bitwise.ba').dispatch('click');
                  await waitFor(
                    () => els.editor.value.includes('# edited bitwise example'),
                    'per-example reset preserves edits in other modified examples',
                  );

                  // Browse read-only system/raytracer.ba and verify Run re-runs lastEditablePath
                  els.systemToggleBtn.dispatch('click');
                  assert.equal(els.systemList.hidden, false);
                  findTreeButton(els.systemList, 'system/raytracer.ba').dispatch('click');
                  await waitFor(
                    () => els.readOnlyBanner.hidden === false && els.editor.value.includes('export def render'),
                    'open read-only system/raytracer.ba preview',
                  );
                  els.readOnlyBackBtn.dispatch('click');
                  await waitFor(
                    () => els.readOnlyBanner.hidden === true && els.activeFilePath.textContent.includes('examples/bitwise.ba'),
                    'return from read-only preview to lastEditablePath',
                  );

                  // Verify linked warnings & errors + Explain tab + auto-return to Console on Run
                  els.editor.value = '// DIAG_PROBE';
                  els.runBtn.dispatch('click');
                  await waitFor(
                    () => !els.runBtn.disabled && els.output.textContent.includes('error[E0101]'),
                    'diagnostic probe run',
                  );
                  assert.ok(els.output.textContent.includes('warning[W0018]'), els.output.textContent);
                  const findByAttr = (root, key, val) => {
                    for (const ch of root.children || []) {
                      if (ch.attrs && ch.attrs[key] === val) return ch;
                      const nested = findByAttr(ch, key, val);
                      if (nested) return nested;
                    }
                    return null;
                  };
                  const codeBtn = findByAttr(els.output, 'data-code', 'E0101');
                  assert.ok(codeBtn, 'Expected clickable [E0101] button in console');
                  codeBtn.dispatch('click');
                  await waitFor(
                    () => els.explainTabGroup.hidden === false && els.explainPane.hidden === false,
                    'open Explain E0101 tab',
                  );
                  assert.equal(els.output.hidden, true);

                  const locBtn = findByAttr(els.output, 'data-loc-path', '/workspace/helper.ba');
                  assert.ok(locBtn, 'Expected clickable /workspace/helper.ba span in console');
                  locBtn.dispatch('click');
                  await waitFor(
                    () => els.activeFilePath.textContent === '/workspace/helper.ba',
                    'jump to /workspace/helper.ba from console diagnostic link',
                  );

                  // Share multi-file workspace (#ws=) from app.ba and verify permalink generation
                  findTreeButton(els.userFilesList, 'app.ba').dispatch('click');
                  await waitFor(
                    () => els.activeFilePath.textContent === '/workspace/app.ba',
                    'select app.ba for sharing',
                  );
                  els.shareBtn.dispatch('click');
                  await waitFor(
                    () => els.status.textContent.includes('#ws='),
                    'generate transitive multi-file #ws= share link',
                  );

                  // Live streaming stdout survives Stop on hanging script & auto-switches back to Console tab
                  els.editor.value = '// SLOW_STOP_PROBE';
                  els.runBtn.dispatch('click');
                  await waitFor(
                    () =>
                      els.runBtn.disabled &&
                      !els.stopBtn.disabled &&
                      els.output.hidden === false &&
                      els.output.textContent.includes('streamed-before-hang-2'),
                    'live streamed stdout arrives before Stop',
                  );
                  assert.equal(els.explainTabGroup.hidden, false, 'Explain tab stays open in background on Run');
                  els.stopBtn.dispatch('click');
                  assert.equal(els.runBtn.disabled, false);
                  assert.equal(els.stopBtn.disabled, true);
                  assert.equal(els.status.textContent, 'Stopped');
                  assert.ok(els.output.textContent.includes('streamed-before-hang-1'));
                  assert.ok(els.output.textContent.includes('streamed-before-hang-2'));
                  assert.ok(els.output.textContent.includes('Execution stopped by user.'));
                })()
                  .then(() => process.exit(0))
                  .catch((err) => {
                    console.error(err);
                    process.exit(1);
                  });
                """;

        try (DevServer server =
                new DevServer(
                        new DevServerConfig(
                                "127.0.0.1", 0, tmp, SimpleFileServer.OutputLevel.NONE))) {
            server.start();
            Process p =
                    nodeProcess("-e", runnerJs, tmp.toString(), server.url())
                            .redirectErrorStream(false)
                            .start();
            String stdout =
                    new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            String stderr =
                    new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
            int exit = p.waitFor();
            Assertions.assertEquals(
                    0, exit, "playground Node test failed: " + stderr + " stdout=" + stdout);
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
