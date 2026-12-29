package org.babblelang.lsp.build;

import com.fasterxml.jackson.jr.ob.JSON;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import javax.script.SimpleScriptContext;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.backend.jvm.JvmAotCompiler;
import org.babblelang.backend.wasm.WasmAotCompiler;
import org.babblelang.compiler.AotRequest;
import org.babblelang.compiler.AotResult;
import org.babblelang.diagnostics.ExplainLoader;

/**
 * Build-time driver executed during {@code babble-lsp} {@code process-classes} ({@code BIP086-D4},
 * {@code BIP086-I7}): compiles {@code babblelsp/jvm_main.ba} (-O2 JVM), {@code
 * babblelsp/wasm_main.ba} (-O2 WasmGC), and {@code std-bundle.json}, skipping unchanged steps via
 * SHA-256 input fingerprints.
 */
public final class BabbleLspBuildTool {
    private static final String JVM_STAMP = ".babble-lsp-jvm.sha256";
    private static final String WASM_STAMP = ".babble-lsp-wasm.sha256";

    private BabbleLspBuildTool() {}

    public static void main(String[] args) throws Exception {
        if (args.length < 4) {
            throw new IllegalArgumentException(
                    "Usage: BabbleLspBuildTool <babbleSrcDir> <classesDir> <wasmOutDir> <stdDir>"
                            + " [skipWasm]");
        }
        Path babbleSrcDir = Path.of(args[0]).toAbsolutePath().normalize();
        Path classesDir = Path.of(args[1]).toAbsolutePath().normalize();
        Path wasmOutDir = Path.of(args[2]).toAbsolutePath().normalize();
        Path stdDir = Path.of(args[3]).toAbsolutePath().normalize();
        boolean skipWasm = args.length >= 5 && Boolean.parseBoolean(args[4]);

        Files.createDirectories(classesDir);
        Files.createDirectories(wasmOutDir);

        Path syntaxSrcDir =
                babbleSrcDir.resolve("../../../../babble-syntax/src/main/babble").normalize();
        String inputHash = hashDirs(babbleSrcDir, syntaxSrcDir);

        SimpleScriptContext ctx = new SimpleScriptContext();
        StringWriter err = new StringWriter();
        ctx.setErrorWriter(err);

        try {
            // 1. Precompile JVM entrypoint + transitive pure-Babble modules at -O2
            Path jvmStamp = classesDir.resolve(JVM_STAMP);
            Path jvmIndex = classesDir.resolve("babble/modules.index");
            if (Files.isRegularFile(jvmIndex)
                    && Files.isRegularFile(jvmStamp)
                    && inputHash.equals(
                            Files.readString(jvmStamp, StandardCharsets.UTF_8).trim())) {
                System.out.println(
                        "[babble-lsp] Pure-Babble JVM classes up-to-date (SHA-256 skip)");
            } else {
                AotRequest jvmReq =
                        AotRequest.classDirectory(
                                babbleSrcDir,
                                classesDir,
                                List.of("babblelsp/jvm_main.ba"),
                                "babblelsp/jvm_main.ba",
                                ctx,
                                2,
                                false,
                                false,
                                List.of(babbleSrcDir),
                                true,
                                BabbleLspBuildTool.class.getClassLoader(),
                                null);
                AotResult jvmRes = JvmAotCompiler.compileDirectory(jvmReq);
                Files.writeString(jvmStamp, inputHash + "\n", StandardCharsets.UTF_8);
                System.out.println(
                        "[babble-lsp] Precompiled "
                                + jvmRes.moduleCount()
                                + " pure-Babble JVM modules (-O2) -> "
                                + classesDir);
            }

            // 2. Compile WebAssembly 3.0 (WasmGC) bundle at -O2
            if (!skipWasm) {
                Path wasmOut = wasmOutDir.resolve("babble-lsp.wasm");
                Path wasmStamp = wasmOutDir.resolve(WASM_STAMP);
                if (Files.isRegularFile(wasmOut)
                        && Files.isRegularFile(wasmStamp)
                        && inputHash.equals(
                                Files.readString(wasmStamp, StandardCharsets.UTF_8).trim())) {
                    System.out.println("[babble-lsp] WasmGC bundle up-to-date (SHA-256 skip)");
                } else {
                    int wasmMods =
                            WasmAotCompiler.compile(
                                    babbleSrcDir.resolve("babblelsp/wasm_main.ba"),
                                    babbleSrcDir,
                                    wasmOut,
                                    CompilationTarget.WASM_JS,
                                    ctx,
                                    2,
                                    false,
                                    true,
                                    false,
                                    List.of(babbleSrcDir),
                                    true,
                                    BabbleLspBuildTool.class.getClassLoader());
                    Files.writeString(wasmStamp, inputHash + "\n", StandardCharsets.UTF_8);
                    System.out.println(
                            "[babble-lsp] Compiled "
                                    + wasmMods
                                    + " pure-Babble WasmGC modules (-O2) -> "
                                    + wasmOut
                                    + " ("
                                    + Files.size(wasmOut)
                                    + " bytes)");
                }
            }
        } catch (Exception e) {
            String diagOut = err.toString();
            if (!diagOut.isEmpty()) {
                System.err.println(diagOut);
            }
            throw e;
        }

        // 3. Generate out-of-band std-bundle.json and explain-bundle.json for Wasm VFS & JVM
        // resource classpath (BIP086-I12)
        Path wasmStdBundle = wasmOutDir.resolve("std-bundle.json");
        Path clsStdBundle = classesDir.resolve("babble-lsp/std-bundle.json");
        writeStdBundle(stdDir, wasmStdBundle, clsStdBundle);

        Path wasmExplainBundle = wasmOutDir.resolve("explain-bundle.json");
        Path clsExplainBundle = classesDir.resolve("babble-lsp/explain-bundle.json");
        writeExplainBundle(wasmExplainBundle, clsExplainBundle);
    }

    private static String hashDirs(Path... dirs) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update("babble-lsp-v2\n".getBytes(StandardCharsets.UTF_8));
            for (Path dir : dirs) {
                if (dir == null || !Files.isDirectory(dir)) {
                    continue;
                }
                try (Stream<Path> walk = Files.walk(dir)) {
                    List<Path> files =
                            walk.filter(Files::isRegularFile)
                                    .filter(p -> p.toString().endsWith(".ba"))
                                    .sorted()
                                    .toList();
                    for (Path f : files) {
                        String rel = dir.relativize(f).toString().replace('\\', '/');
                        md.update(rel.getBytes(StandardCharsets.UTF_8));
                        md.update((byte) 0);
                        md.update(Files.readAllBytes(f));
                        md.update((byte) 0);
                    }
                }
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /**
     * Bundles the portable std modules and their JVM overlays, which export everything that the
     * Wasm overlays do.
     */
    private static void writeStdBundle(Path stdDir, Path outJson, Path clsOutJson)
            throws IOException {
        Map<String, String> entries = new TreeMap<>();
        if (Files.isDirectory(stdDir)) {
            try (Stream<Path> walk = Files.walk(stdDir)) {
                List<Path> files =
                        walk.filter(Files::isRegularFile)
                                .filter(p -> p.toString().endsWith(".ba"))
                                .filter(p -> !p.getFileName().toString().contains(".wasm-"))
                                .sorted()
                                .toList();
                for (Path f : files) {
                    String rel = stdDir.relativize(f).toString().replace('\\', '/');
                    entries.put("std/" + rel, Files.readString(f, StandardCharsets.UTF_8));
                }
            }
        }
        String json = JSON.std.asString(entries);
        Files.writeString(outJson, json, StandardCharsets.UTF_8);
        Files.createDirectories(clsOutJson.getParent());
        Files.writeString(clsOutJson, json, StandardCharsets.UTF_8);
        System.out.println(
                "[babble-lsp] Generated std-bundle.json ("
                        + entries.size()
                        + " modules, "
                        + json.length()
                        + " chars)");
    }

    private static void writeExplainBundle(Path outJson, Path clsOutJson) throws IOException {
        Map<String, String> entries = new TreeMap<>(ExplainLoader.allExplanations());
        String json = JSON.std.asString(entries);
        Files.writeString(outJson, json, StandardCharsets.UTF_8);
        Files.createDirectories(clsOutJson.getParent());
        Files.writeString(clsOutJson, json, StandardCharsets.UTF_8);
        System.out.println(
                "[babble-lsp] Generated explain-bundle.json ("
                        + entries.size()
                        + " codes, "
                        + json.length()
                        + " chars)");
    }
}
