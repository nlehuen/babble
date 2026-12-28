package org.babblelang.tests;

import com.fasterxml.jackson.jr.ob.JSON;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.babblelang.runtime.wasm.WasmJsGlueGen;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Static ES module and strict-CSP HTML hygiene checks ({@code BIP035}, {@code BIP025}) powered by
 * Acorn AST analysis: verifies {@code no-undef} (with isolated browser/worker/node global scopes),
 * {@code no-use-before-define}, transitive hoisted-function call-graph TDZ safety, strict-CSP
 * external-only scripts/styles in HTML entrypoints, and HTML-to-JS DOM ID / preset {@code <option>}
 * parity across every handwritten frontend file and {@link WasmJsGlueGen} output.
 */
public class FrontendJsHygieneTestCase {
    private static final String ACORN_RESOURCE =
            "/META-INF/resources/webjars/acorn/8.14.0/dist/acorn.mjs";
    private static final String LINTER_RESOURCE = "/js-hygiene-linter.mjs";
    private static final Set<String> IGNORED_DIRS =
            Set.of(".git", "target", "node_modules", ".venv", ".mvn", "dist", "vendor");

    @Test
    public void repositoryFrontendFilesAndGeneratedGluePassStaticHygiene(@TempDir Path tmp)
            throws Exception {
        Assumptions.assumeTrue(
                NodeWasmRunner.isNodeAvailable(), "Node.js required for JS static hygiene check");

        List<Path> jsFiles = new ArrayList<>();
        List<Path> htmlFiles = new ArrayList<>();
        collectFrontendFiles(RepoPaths.root(), jsFiles, htmlFiles);

        Assertions.assertFalse(
                jsFiles.isEmpty(), "Expected handwritten JS/MJS files in repository");
        Assertions.assertFalse(htmlFiles.isEmpty(), "Expected HTML entrypoints under examples/");

        List<Map<String, Object>> fileSpecs = new ArrayList<>();
        for (Path jsFile : jsFiles) {
            String rel = RepoPaths.root().relativize(jsFile).toString().replace('\\', '/');
            String lower = rel.toLowerCase(Locale.ROOT);
            String env;
            if (lower.endsWith("-worker.js") || lower.endsWith("-worker.mjs")) {
                env = "worker";
            } else if (lower.endsWith(".mjs")) {
                env = "node";
            } else {
                env = "browser";
            }
            fileSpecs.add(Map.of("path", jsFile.toAbsolutePath().toString(), "env", env));
        }
        fileSpecs.add(
                Map.of(
                        "path",
                        "WasmJsGlueGen.generate.mjs",
                        "env",
                        "universal",
                        "code",
                        WasmJsGlueGen.generate("sample.wasm")));

        List<Map<String, Object>> htmlSpecs = new ArrayList<>();
        for (Path htmlFile : htmlFiles) {
            htmlSpecs.add(Map.of("path", htmlFile.toAbsolutePath().toString()));
        }

        List<Map<String, Object>> htmlPairs =
                List.of(
                        Map.of(
                                "htmlPath",
                                RepoPaths.resolve("examples/babblebabble/playground.html")
                                        .toAbsolutePath()
                                        .toString(),
                                "jsPath",
                                RepoPaths.resolve("examples/babblebabble/playground.js")
                                        .toAbsolutePath()
                                        .toString()),
                        Map.of(
                                "htmlPath",
                                RepoPaths.resolve("examples/raytracer/wasm_canvas.html")
                                        .toAbsolutePath()
                                        .toString(),
                                "jsPath",
                                RepoPaths.resolve("examples/raytracer/wasm_canvas.js")
                                        .toAbsolutePath()
                                        .toString(),
                                "selectId",
                                "scene"),
                        Map.of(
                                "htmlPath",
                                RepoPaths.resolve("examples/doom/index.html")
                                        .toAbsolutePath()
                                        .toString(),
                                "jsPath",
                                RepoPaths.resolve("examples/doom/doom.js")
                                        .toAbsolutePath()
                                        .toString()),
                        Map.of(
                                "htmlPath",
                                RepoPaths.resolve("babble-llm/web/index.html")
                                        .toAbsolutePath()
                                        .toString(),
                                "jsPath",
                                RepoPaths.resolve("babble-llm/web/app.js")
                                        .toAbsolutePath()
                                        .toString()));

        List<Map<String, Object>> diagnostics = runLinter(tmp, fileSpecs, htmlSpecs, htmlPairs);
        if (!diagnostics.isEmpty()) {
            StringBuilder msg =
                    new StringBuilder("Frontend JS/HTML static hygiene violations found:\n");
            for (Map<String, Object> d : diagnostics) {
                msg.append("  ")
                        .append(d.get("file"))
                        .append(':')
                        .append(d.get("line"))
                        .append(':')
                        .append(d.get("column"))
                        .append(" [")
                        .append(d.get("rule"))
                        .append("] ")
                        .append(d.get("message"))
                        .append('\n');
            }
            Assertions.fail(msg.toString());
        }
    }

    @Test
    public void detectsPr387TransitiveHoistedFunctionTdzAndOtherHazards(@TempDir Path tmp)
            throws Exception {
        Assumptions.assumeTrue(
                NodeWasmRunner.isNodeAvailable(), "Node.js required for JS static hygiene check");

        List<Map<String, Object>> fileSpecs =
                List.of(
                        // 1. Exact PR #387 pattern: top-level loadPreset() -> resetOrbit() ->
                        // orbitYaw declared below, even when resetOrbit is below orbitYaw.
                        Map.of(
                                "path",
                                "pr387_transitive_tdz.js",
                                "env",
                                "browser",
                                "code",
                                """
                                async function loadPreset() {
                                  resetOrbit();
                                  await fetch('/x');
                                }
                                const initPreset = loadPreset();
                                let orbitYaw = 0;
                                function resetOrbit() {
                                  orbitYaw = 0;
                                }
                                console.log(initPreset, orbitYaw);
                                """),
                        // 2. Direct variable use-before-define & self-referential initializer.
                        Map.of(
                                "path",
                                "direct_use_before_define.js",
                                "env",
                                "browser",
                                "code",
                                """
                                function readLater() {
                                  return laterVar;
                                }
                                let laterVar = 1;
                                const selfRef = selfRef + 1;
                                console.log(readLater(), selfRef);
                                """),
                        // 3. Undeclared typo and browser-only DOM globals inside a worker.
                        Map.of(
                                "path",
                                "bad-worker.js",
                                "env",
                                "worker",
                                "code",
                                """
                                orbiYaw = 0;
                                self.addEventListener('message', () => {
                                  window.document.title = 'nope';
                                });
                                """));

        List<Map<String, Object>> htmlSpecs =
                List.of(
                        Map.of(
                                "path",
                                "inline_csp_violation.html",
                                "code",
                                """
                                <!doctype html>
                                <html>
                                <head><style>body { color: red; }</style></head>
                                <body><script>window.x = 1;</script></body>
                                </html>
                                """));

        List<Map<String, Object>> htmlPairs =
                List.of(
                        Map.of(
                                "htmlPath",
                                "pair.html",
                                "jsPath",
                                "pair.js",
                                "selectId",
                                "preset",
                                "htmlCode",
                                """
                                <!doctype html>
                                <select id="preset">
                                  <option value="alpha">Alpha</option>
                                  <option value="unwired">Unwired</option>
                                </select>
                                """,
                                "jsCode",
                                """
                                const missing = document.getElementById('missingBtn');
                                const PRESETS = { alpha: '1', extra: '2' };
                                console.log(missing, PRESETS);
                                """));

        List<Map<String, Object>> diagnostics = runLinter(tmp, fileSpecs, htmlSpecs, htmlPairs);

        assertHasDiagnostic(
                diagnostics,
                "pr387_transitive_tdz.js",
                "no-transitive-tdz",
                "loadPreset -> resetOrbit -> orbitYaw");
        assertHasDiagnostic(
                diagnostics,
                "direct_use_before_define.js",
                "no-use-before-define",
                "'laterVar' was used before it was defined");
        assertHasDiagnostic(
                diagnostics,
                "direct_use_before_define.js",
                "no-use-before-define",
                "'selfRef' was used before initialization completed");
        assertHasDiagnostic(diagnostics, "bad-worker.js", "no-undef", "'orbiYaw' is not defined");
        assertHasDiagnostic(
                diagnostics,
                "bad-worker.js",
                "no-undef",
                "'window' is not defined in worker scope");
        assertHasDiagnostic(
                diagnostics, "inline_csp_violation.html", "csp-no-inline-style", "inline <style>");
        assertHasDiagnostic(
                diagnostics,
                "inline_csp_violation.html",
                "csp-no-inline-script",
                "<script src=\"...\">");
        assertHasDiagnostic(diagnostics, "pair.js", "html-js-id-mismatch", "missingBtn");
        assertHasDiagnostic(diagnostics, "pair.html", "html-js-preset-mismatch", "unwired");
        assertHasDiagnostic(diagnostics, "pair.js", "html-js-preset-mismatch", "extra");
    }

    private static void assertHasDiagnostic(
            List<Map<String, Object>> diagnostics,
            String fileSuffix,
            String expectedRule,
            String expectedMessagePart) {
        boolean found =
                diagnostics.stream()
                        .anyMatch(d ->
                                String.valueOf(d.get("file")).endsWith(fileSuffix)
                                        && expectedRule.equals(d.get("rule"))
                                        && String.valueOf(d.get("message"))
                                                .contains(expectedMessagePart));
        Assertions.assertTrue(
                found,
                "Expected diagnostic ("
                        + fileSuffix
                        + ", "
                        + expectedRule
                        + ", *"
                        + expectedMessagePart
                        + "*), got: "
                        + diagnostics);
    }

    private static void collectFrontendFiles(Path root, List<Path> jsFiles, List<Path> htmlFiles)
            throws IOException {
        Path examplesDir = root.resolve("examples").toAbsolutePath().normalize();
        Path llmWebDir = root.resolve("babble-llm/web").toAbsolutePath().normalize();
        Files.walkFileTree(
                root,
                new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                        Path namePath = dir.getFileName();
                        if (namePath != null && IGNORED_DIRS.contains(namePath.toString())) {
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
                        if (name.endsWith(".js") || name.endsWith(".mjs")) {
                            jsFiles.add(file);
                        } else if (name.endsWith(".html")
                                && (file.toAbsolutePath().normalize().startsWith(examplesDir)
                                        || file.toAbsolutePath()
                                                .normalize()
                                                .startsWith(llmWebDir))) {
                            htmlFiles.add(file);
                        }
                        return FileVisitResult.CONTINUE;
                    }
                });
        jsFiles.sort(Path::compareTo);
        htmlFiles.sort(Path::compareTo);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> runLinter(
            Path tmp,
            List<Map<String, Object>> files,
            List<Map<String, Object>> htmlFiles,
            List<Map<String, Object>> htmlPairs)
            throws Exception {
        Path acornFile = extractResource(ACORN_RESOURCE, tmp.resolve("acorn.mjs"));
        Path linterFile = extractResource(LINTER_RESOURCE, tmp.resolve("js-hygiene-linter.mjs"));

        Map<String, Object> req = new LinkedHashMap<>();
        req.put("acornPath", acornFile.toAbsolutePath().toString());
        req.put("files", files);
        req.put("htmlFiles", htmlFiles);
        req.put("htmlPairs", htmlPairs);

        Path reqFile = tmp.resolve("lint-request.json");
        Files.writeString(reqFile, JSON.std.asString(req), StandardCharsets.UTF_8);

        Process p =
                new ProcessBuilder("node", linterFile.toString(), reqFile.toString())
                        .redirectErrorStream(false)
                        .start();
        String stdout = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String stderr = new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        int exit = p.waitFor();
        Assertions.assertEquals(
                0, exit, "js-hygiene-linter.mjs failed: " + stderr + "\nstdout=" + stdout);
        Map<String, Object> resp = JSON.std.mapFrom(stdout);
        Object raw = resp.get("diagnostics");
        Assertions.assertInstanceOf(List.class, raw, "Expected diagnostics list: " + stdout);
        return (List<Map<String, Object>>) raw;
    }

    private static Path extractResource(String resourcePath, Path target) throws IOException {
        try (InputStream in = FrontendJsHygieneTestCase.class.getResourceAsStream(resourcePath)) {
            Assertions.assertNotNull(in, "Missing test resource: " + resourcePath);
            Files.write(target, in.readAllBytes());
            return target;
        }
    }
}
