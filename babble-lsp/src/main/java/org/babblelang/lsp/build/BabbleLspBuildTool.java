package org.babblelang.lsp.build;

import com.fasterxml.jackson.jr.ob.JSON;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import javax.script.SimpleScriptContext;
import org.babblelang.analysis.CompilationTarget;
import org.babblelang.backend.jvm.JvmAotCompiler;
import org.babblelang.backend.wasm.WasmAotCompiler;
import org.babblelang.compiler.AotRequest;
import org.babblelang.compiler.AotResult;

/**
 * Build-time driver executed during {@code babble-lsp} {@code process-classes} ({@code BIP086-D4}):
 *
 * <ol>
 *   <li>Compiles {@code babblelsp/jvm_main.ba} (and all imported pure-Babble modules) at {@code
 *       -O2} into loose JVM {@code .class} files + {@code babble/modules.index}.
 *   <li>Compiles {@code babblelsp/wasm_main.ba} at {@code -O2} ({@code -target wasm-js}) into
 *       {@code babble-lsp.wasm} + {@code babble-lsp.mjs}.
 *   <li>Generates {@code std-bundle.json} containing the embedded standard library {@code .ba}
 *       sources for out-of-band Wasm VFS mounting ({@code BIP086-D10}).
 * </ol>
 */
public final class BabbleLspBuildTool {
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

        SimpleScriptContext ctx = new SimpleScriptContext();
        StringWriter err = new StringWriter();
        ctx.setErrorWriter(err);

        try {
            // 1. Precompile JVM entrypoint + transitive pure-Babble modules at -O2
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
            System.out.println(
                    "[babble-lsp] Precompiled "
                            + jvmRes.moduleCount()
                            + " pure-Babble JVM modules (-O2) -> "
                            + classesDir);

            // 2. Compile WebAssembly 3.0 (WasmGC) bundle at -O2
            if (!skipWasm) {
                Path wasmOut = wasmOutDir.resolve("babble-lsp.wasm");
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
                System.out.println(
                        "[babble-lsp] Compiled "
                                + wasmMods
                                + " pure-Babble WasmGC modules (-O2) -> "
                                + wasmOut
                                + " ("
                                + Files.size(wasmOut)
                                + " bytes)");
            }
        } catch (Exception e) {
            String diagOut = err.toString();
            if (!diagOut.isEmpty()) {
                System.err.println(diagOut);
            }
            throw e;
        }

        // 3. Generate out-of-band std-bundle.json for Wasm VFS
        writeStdBundle(stdDir, wasmOutDir.resolve("std-bundle.json"));
    }

    private static void writeStdBundle(Path stdDir, Path outJson) throws IOException {
        Map<String, String> entries = new TreeMap<>();
        if (Files.isDirectory(stdDir)) {
            try (Stream<Path> walk = Files.walk(stdDir)) {
                List<Path> files =
                        walk.filter(Files::isRegularFile)
                                .filter(p -> p.toString().endsWith(".ba"))
                                .filter(p -> !p.getFileName().toString().contains(".jvm."))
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
        System.out.println(
                "[babble-lsp] Generated std-bundle.json ("
                        + entries.size()
                        + " modules, "
                        + json.length()
                        + " chars)");
    }
}
