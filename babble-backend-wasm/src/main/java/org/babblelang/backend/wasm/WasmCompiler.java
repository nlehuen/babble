package org.babblelang.backend.wasm;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.compiler.GpuMode;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.runtime.wasm.WasmJsGlueGen;

/**
 * Orchestrates WebAssembly 3.0 compilation from target-neutral {@link HirModule}s: portability
 * checking ({@link WasmPortabilityChecker}), closed-world linking ({@link WasmProgramLinker}),
 * structural verification ({@link WasmVerifier}), WAT rendering ({@link WatPrinter}), binary
 * encoding ({@link WasmWriter}), Source Map v3 emission ({@link WasmSourceMapBuilder}), and JS ES
 * module glue emission ({@link WasmJsGlueGen}) ({@code BIP025-I1}, {@code BIP062-D9}).
 */
public final class WasmCompiler {
    private static final Set<String> VERIFIED_RUNTIME_KEYS = ConcurrentHashMap.newKeySet();

    public record Options(
            CompilationTarget target,
            boolean verify,
            boolean debugNames,
            boolean dumpWat,
            boolean wasmOpt,
            boolean debug,
            boolean embedSourcesContent,
            int optLevel,
            boolean emitJsGlue,
            boolean omitNameSection,
            boolean verifyUserOnly,
            GpuMode gpuMode) {
        public Options {
            gpuMode = gpuMode != null ? gpuMode : GpuMode.NONE;
        }

        public Options(
                CompilationTarget target,
                boolean verify,
                boolean debugNames,
                boolean dumpWat,
                boolean wasmOpt,
                boolean debug,
                boolean embedSourcesContent,
                int optLevel,
                boolean emitJsGlue,
                boolean omitNameSection,
                boolean verifyUserOnly) {
            this(
                    target,
                    verify,
                    debugNames,
                    dumpWat,
                    wasmOpt,
                    debug,
                    embedSourcesContent,
                    optLevel,
                    emitJsGlue,
                    omitNameSection,
                    verifyUserOnly,
                    GpuMode.NONE);
        }

        public Options(
                CompilationTarget target,
                boolean verify,
                boolean debugNames,
                boolean dumpWat,
                boolean wasmOpt,
                boolean debug,
                boolean embedSourcesContent,
                int optLevel) {
            this(
                    target,
                    verify,
                    debugNames,
                    dumpWat,
                    wasmOpt,
                    debug,
                    embedSourcesContent,
                    optLevel,
                    true,
                    false,
                    false);
        }

        public Options(
                CompilationTarget target,
                boolean verify,
                boolean debugNames,
                boolean dumpWat,
                boolean wasmOpt,
                boolean debug,
                boolean embedSourcesContent) {
            this(
                    target,
                    verify,
                    debugNames,
                    dumpWat,
                    wasmOpt,
                    debug,
                    embedSourcesContent,
                    1,
                    true,
                    false,
                    false);
        }

        public Options(
                CompilationTarget target,
                boolean verify,
                boolean debugNames,
                boolean dumpWat,
                boolean wasmOpt) {
            this(target, verify, debugNames, dumpWat, wasmOpt, false, true, 1, true, false, false);
        }

        public Options withEmitJsGlue(boolean emitJsGlue) {
            return new Options(
                    target,
                    verify,
                    debugNames,
                    dumpWat,
                    wasmOpt,
                    debug,
                    embedSourcesContent,
                    optLevel,
                    emitJsGlue,
                    omitNameSection,
                    verifyUserOnly,
                    gpuMode);
        }

        public Options withOmitNameSection(boolean omitNameSection) {
            return new Options(
                    target,
                    verify,
                    debugNames,
                    dumpWat,
                    wasmOpt,
                    debug,
                    embedSourcesContent,
                    optLevel,
                    emitJsGlue,
                    omitNameSection,
                    verifyUserOnly,
                    gpuMode);
        }

        public Options withVerifyUserOnly(boolean verifyUserOnly) {
            return new Options(
                    target,
                    verify,
                    debugNames,
                    dumpWat,
                    wasmOpt,
                    debug,
                    embedSourcesContent,
                    optLevel,
                    emitJsGlue,
                    omitNameSection,
                    verifyUserOnly,
                    gpuMode);
        }

        public Options withGpuMode(GpuMode gpuMode) {
            return new Options(
                    target,
                    verify,
                    debugNames,
                    dumpWat,
                    wasmOpt,
                    debug,
                    embedSourcesContent,
                    optLevel,
                    emitJsGlue,
                    omitNameSection,
                    verifyUserOnly,
                    gpuMode);
        }

        public static Options defaults(CompilationTarget target) {
            boolean verify = Boolean.getBoolean("babble.verify");
            boolean debugNames = Boolean.getBoolean("babble.wasmDebugNames");
            String dumpWasm = System.getProperty("babble.dumpWasm", "");
            boolean dumpWat = "wat".equalsIgnoreCase(dumpWasm) || "true".equalsIgnoreCase(dumpWasm);
            return new Options(
                    target, verify, debugNames, dumpWat, false, false, true, 1, true, false, false);
        }
    }

    public record CompileResult(
            WasmModule module,
            byte[] wasmBytes,
            String wat,
            String jsGlue,
            String sourceMapJson,
            List<WasmSpanTableGen.SiteEntry> siteEntries,
            List<WasmPortabilityChecker.Diagnostic> portabilityErrors,
            WasmJsGlueGen.DebugMetadata debugMetadata) {
        public CompileResult(
                WasmModule module,
                byte[] wasmBytes,
                String wat,
                String jsGlue,
                String sourceMapJson,
                List<WasmSpanTableGen.SiteEntry> siteEntries,
                List<WasmPortabilityChecker.Diagnostic> portabilityErrors) {
            this(
                    module,
                    wasmBytes,
                    wat,
                    jsGlue,
                    sourceMapJson,
                    siteEntries,
                    portabilityErrors,
                    WasmJsGlueGen.DebugMetadata.EMPTY);
        }

        public CompileResult(
                WasmModule module,
                byte[] wasmBytes,
                String wat,
                String jsGlue,
                List<WasmPortabilityChecker.Diagnostic> portabilityErrors) {
            this(
                    module,
                    wasmBytes,
                    wat,
                    jsGlue,
                    null,
                    List.of(),
                    portabilityErrors,
                    WasmJsGlueGen.DebugMetadata.EMPTY);
        }

        public boolean ok() {
            return portabilityErrors.isEmpty();
        }
    }

    private WasmCompiler() {}

    /**
     * Compiles linked HIR modules into a verified WebAssembly 3.0 binary (plus optional Source Map
     * v3 and JS glue).
     */
    public static CompileResult compile(
            List<WasmProgramLinker.ModuleInput> modules, Options options, String wasmFileName) {
        if (options.target() == CompilationTarget.JVM) {
            throw new IllegalArgumentException(
                    "WasmCompiler requires a WebAssembly target, got: jvm");
        }
        if (options.target() == CompilationTarget.WASM_BARE
                && options.gpuMode() == GpuMode.WEBGPU) {
            throw new IllegalArgumentException(
                    "-target wasm-bare does not support --gpu=webgpu (wasm-bare emits zero host"
                            + " imports)");
        }
        List<WasmPortabilityChecker.Diagnostic> diags =
                WasmPortabilityChecker.checkInputs(modules, options.target());
        if (!diags.isEmpty()) {
            return new CompileResult(null, null, null, null, null, List.of(), diags);
        }

        WasmProgramLinker.LinkResult linked =
                WasmProgramLinker.linkWithMetadata(
                        modules,
                        options.target(),
                        options.debug(),
                        options.optLevel(),
                        options.gpuMode());
        WasmModule wasmMod = linked.module();
        if (options.verify()) {
            boolean skipRuntime = false;
            if (options.verifyUserOnly()
                    && !WasmOpenCollectionGen.Flags.analyze(modules).hasAny()) {
                String rtKey =
                        options.target().cliName()
                                + ":O"
                                + options.optLevel()
                                + ":gpu="
                                + options.gpuMode().cliName();
                skipRuntime = !VERIFIED_RUNTIME_KEYS.add(rtKey);
            }
            WasmVerifier.verify(wasmMod, skipRuntime);
        }

        String wat = options.dumpWat() ? WatPrinter.print(wasmMod) : null;
        if (options.dumpWat() && wat != null) {
            System.err.println(wat);
        }

        String effectiveWasmName = wasmFileName != null ? wasmFileName : "app.wasm";
        String sourceMapFile = options.debug() ? effectiveWasmName + ".map" : null;
        WasmWriter.NameSectionMode nameMode =
                (options.debug() || options.debugNames())
                        ? WasmWriter.NameSectionMode.FULL
                        : options.omitNameSection()
                                ? WasmWriter.NameSectionMode.NONE
                                : WasmWriter.NameSectionMode.FUNCTIONS_ONLY;
        WasmWriter.EncodedBinary encoded =
                WasmWriter.encodeWithMetadata(wasmMod, nameMode, sourceMapFile);

        String sourceMapJson = null;
        if (options.debug()) {
            Map<String, String> sourceTexts = new LinkedHashMap<>();
            for (WasmProgramLinker.ModuleInput mi : modules) {
                if (mi.sourceText() != null && mi.displayName() != null) {
                    sourceTexts.put(mi.displayName(), mi.sourceText());
                }
            }
            sourceMapJson =
                    WasmSourceMapBuilder.buildJson(
                            encoded.codeMappings(), sourceTexts, options.embedSourcesContent());
        }

        String jsGlue = null;
        WasmJsGlueGen.DebugMetadata debugMeta = WasmJsGlueGen.DebugMetadata.EMPTY;
        if (options.target() == CompilationTarget.WASM_JS) {
            debugMeta =
                    new WasmJsGlueGen.DebugMetadata(
                            linked.spanTable().toJson(),
                            encodeFuncSymbolsJson(linked.userFuncSymbols()),
                            sourceMapFile,
                            WasmHostExports.toJson(linked.hostExports()),
                            options.gpuMode().cliName());
            if (options.emitJsGlue()) {
                jsGlue = WasmJsGlueGen.generate(effectiveWasmName, debugMeta);
            }
        }
        return new CompileResult(
                wasmMod,
                encoded.wasmBytes(),
                wat,
                jsGlue,
                sourceMapJson,
                linked.spanTable().entries(),
                List.of(),
                debugMeta);
    }

    private static String encodeFuncSymbolsJson(Map<Integer, String[]> symbols) {
        if (symbols == null || symbols.isEmpty()) {
            return "{}";
        }
        StringBuilder sb = new StringBuilder();
        sb.append('{');
        boolean first = true;
        for (Map.Entry<Integer, String[]> e : symbols.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append('"').append(e.getKey()).append("\":[");
            WasmSourceMapBuilder.appendJsonString(sb, e.getValue()[0]);
            sb.append(',');
            WasmSourceMapBuilder.appendJsonString(sb, e.getValue()[1]);
            sb.append(']');
        }
        sb.append('}');
        return sb.toString();
    }

    /**
     * Writes {@code outWasm} (plus sibling {@code .wasm.map} under {@code -dbg} and {@code .mjs} on
     * {@code wasm-js}), running optional {@code wasm-opt}.
     */
    public static void writeOutputs(CompileResult result, Path outWasm, Options options)
            throws IOException {
        Path normalized = outWasm.toAbsolutePath().normalize();
        if (normalized.getParent() != null) {
            Files.createDirectories(normalized.getParent());
        }
        Files.write(normalized, result.wasmBytes());
        if (options.wasmOpt()) {
            runWasmOpt(normalized);
        }
        if (result.sourceMapJson() != null) {
            Path outMap =
                    normalized.getParent().resolve(normalized.getFileName().toString() + ".map");
            Files.writeString(outMap, result.sourceMapJson(), StandardCharsets.UTF_8);
        }
        if (result.jsGlue() != null) {
            String base = normalized.getFileName().toString();
            String mjsName =
                    (base.endsWith(".wasm") ? base.substring(0, base.length() - 5) : base) + ".mjs";
            Path outMjs = normalized.getParent().resolve(mjsName);
            Files.writeString(outMjs, result.jsGlue(), StandardCharsets.UTF_8);
        }
    }

    private static void runWasmOpt(Path wasmPath) throws IOException {
        Path normalized = wasmPath.toAbsolutePath().normalize();
        Path parent = normalized.getParent();
        Path tmp = Files.createTempFile(parent, ".babble-opt-", ".wasm");
        ProcessBuilder pb =
                new ProcessBuilder(
                        "wasm-opt",
                        "-O3",
                        "--enable-gc",
                        "--enable-reference-types",
                        "--enable-exception-handling",
                        "--enable-tail-call",
                        "--enable-multivalue",
                        "--enable-bulk-memory",
                        "--enable-simd",
                        normalized.toString(),
                        "-o",
                        tmp.toString());
        pb.redirectErrorStream(true);
        try {
            Process p = pb.start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int code = p.waitFor();
            if (code != 0) {
                throw new IOException("wasm-opt failed (exit " + code + "): " + out.trim());
            }
            Files.move(tmp, normalized, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("wasm-opt interrupted", e);
        } catch (IOException e) {
            if (e.getMessage() != null && e.getMessage().startsWith("wasm-opt ")) {
                throw e;
            }
            throw new IOException("Cannot run wasm-opt: install Binaryen (wasm-opt) on PATH", e);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
