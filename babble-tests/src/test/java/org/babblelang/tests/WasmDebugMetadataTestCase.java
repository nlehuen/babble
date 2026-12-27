package org.babblelang.tests;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.Main;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.backend.wasm.WasmCompiler;
import org.babblelang.backend.wasm.WasmProgramLinker;
import org.babblelang.backend.wasm.WasmSourceMapBuilder;
import org.babblelang.common.SourceSpan;
import org.babblelang.compiler.BabbleCompiler;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.FileModuleSource;
import org.babblelang.runtime.wasm.WasmExecWorker;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Verifies {@code BIP062-I5} WebAssembly 3.0 debug-profile metadata: {@code name} section modes,
 * pure-Java Source Map v3 ({@code .wasm.map}) VLQ round-trip, {@code --no-embed-sources}, {@code
 * wasm-bare} zero-import invariant, {@code _babble_error_site}, and live Node.js cold stack capture
 * + demangling.
 */
public class WasmDebugMetadataTestCase {

    @TempDir Path tempDir;

    @Test
    public void sourceMapVlqRoundTripAndEmbedSourcesToggle() {
        List<WasmSourceMapBuilder.CodeMapping> mappings =
                List.of(
                        new WasmSourceMapBuilder.CodeMapping(
                                120, new SourceSpan("main.ba", 3, 5, 3, 12)),
                        new WasmSourceMapBuilder.CodeMapping(
                                145, new SourceSpan("main.ba", 7, 1, 7, 9)),
                        new WasmSourceMapBuilder.CodeMapping(
                                210, new SourceSpan("math.ba", 2, 10, 2, 18)));
        Map<String, String> texts =
                Map.of("main.ba", "def a = 1\n", "math.ba", "export def x = 2\n");

        String withSources = WasmSourceMapBuilder.buildJson(mappings, texts, true);
        Assertions.assertTrue(withSources.contains("\"version\":3"), withSources);
        Assertions.assertTrue(withSources.contains("\"sourcesContent\":["), withSources);
        Assertions.assertTrue(withSources.contains("def a = 1"), withSources);

        String withoutSources = WasmSourceMapBuilder.buildJson(mappings, texts, false);
        Assertions.assertFalse(withoutSources.contains("sourcesContent"), withoutSources);

        // Extract mappings value and verify exact VLQ round-trip.
        int mStart = withSources.indexOf("\"mappings\":\"") + "\"mappings\":\"".length();
        int mEnd = withSources.indexOf('"', mStart);
        String vlq = withSources.substring(mStart, mEnd);
        List<WasmSourceMapBuilder.DecodedEntry> decoded = WasmSourceMapBuilder.decodeMappings(vlq);
        Assertions.assertEquals(3, decoded.size(), vlq);
        Assertions.assertEquals(
                new WasmSourceMapBuilder.DecodedEntry(120, 0, 2, 4), decoded.get(0));
        Assertions.assertEquals(
                new WasmSourceMapBuilder.DecodedEntry(145, 0, 6, 0), decoded.get(1));
        Assertions.assertEquals(
                new WasmSourceMapBuilder.DecodedEntry(210, 1, 1, 9), decoded.get(2));
    }

    @Test
    public void releaseVsDbgNameSubsectionsAndSourceMappingUrl() throws Exception {
        Path main = tempDir.resolve("app.ba");
        String src =
                """
                def helper = fn (x: int): int -> (
                    def doubled = x * 2
                    doubled + 1
                )
                helper(21)
                """;
        Files.writeString(main, src, StandardCharsets.UTF_8);

        Path relWasm = tempDir.resolve("rel.wasm");
        Path dbgWasm = tempDir.resolve("dbg.wasm");
        Path noEmbedWasm = tempDir.resolve("noembed.wasm");

        compileWasm(main, relWasm, "wasm-js", false, true);
        compileWasm(main, dbgWasm, "wasm-js", true, true);
        compileWasm(main, noEmbedWasm, "wasm-js", true, false);

        // Release: name subsection 1 only, no sourceMappingURL, no .wasm.map file.
        byte[] relBytes = Files.readAllBytes(relWasm);
        Set<Integer> relNameSubs = readNameSubsections(relBytes);
        Assertions.assertEquals(
                Set.of(1), relNameSubs, "Release Wasm must emit name subsection 1 only");
        Assertions.assertNull(
                readSourceMappingUrl(relBytes), "Release Wasm must omit sourceMappingURL");
        Assertions.assertFalse(
                Files.exists(tempDir.resolve("rel.wasm.map")),
                "Release Wasm must not write .wasm.map");

        // -dbg: full name subsections (0, 1, 2, 4, 7, 10), sourceMappingURL, and .wasm.map with
        // sourcesContent.
        byte[] dbgBytes = Files.readAllBytes(dbgWasm);
        Set<Integer> dbgNameSubs = readNameSubsections(dbgBytes);
        Assertions.assertTrue(
                dbgNameSubs.contains(0), "Expected module name sub 0: " + dbgNameSubs);
        Assertions.assertTrue(dbgNameSubs.contains(1), "Expected func name sub 1: " + dbgNameSubs);
        Assertions.assertTrue(dbgNameSubs.contains(2), "Expected local name sub 2: " + dbgNameSubs);
        Assertions.assertTrue(dbgNameSubs.contains(4), "Expected type name sub 4: " + dbgNameSubs);
        Assertions.assertTrue(
                dbgNameSubs.contains(7), "Expected global name sub 7: " + dbgNameSubs);
        Assertions.assertEquals("dbg.wasm.map", readSourceMappingUrl(dbgBytes));

        Path dbgMap = tempDir.resolve("dbg.wasm.map");
        Assertions.assertTrue(Files.exists(dbgMap), "-dbg must write sibling .wasm.map");
        String dbgMapJson = Files.readString(dbgMap, StandardCharsets.UTF_8);
        Assertions.assertTrue(dbgMapJson.contains("\"sourcesContent\":["), dbgMapJson);
        Assertions.assertTrue(dbgMapJson.contains("def doubled = x * 2"), dbgMapJson);

        // --no-embed-sources: still writes .wasm.map, omits sourcesContent.
        String noEmbedMapJson =
                Files.readString(tempDir.resolve("noembed.wasm.map"), StandardCharsets.UTF_8);
        Assertions.assertFalse(noEmbedMapJson.contains("sourcesContent"), noEmbedMapJson);
    }

    @Test
    public void wasmBareRemainsZeroImportAndExportsErrorSite() throws Exception {
        Path main = tempDir.resolve("bare.ba");
        Files.writeString(
                main,
                """
                def fail = fn (x: int): int! -> ( 100 % x )
                fail(0)
                """,
                StandardCharsets.UTF_8);

        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, "compile");
        engine.put(BabbleCompiler.OPT_LEVEL, 1);
        FileModuleSource source = FileModuleSource.rooted(tempDir);
        List<BabbleScriptEngine.HirProgramModule> hirMods =
                engine.compileProgramToHir(source, main.toString(), CompilationTarget.WASM_BARE);
        List<WasmProgramLinker.ModuleInput> inputs =
                hirMods.stream()
                        .map(m ->
                                new WasmProgramLinker.ModuleInput(
                                        m.id().key(),
                                        m.id().displayName(),
                                        m.hir(),
                                        m.staticImportKeys()))
                        .toList();
        WasmCompiler.CompileResult res =
                WasmCompiler.compile(
                        inputs,
                        new WasmCompiler.Options(
                                CompilationTarget.WASM_BARE, true, true, false, false, true, true),
                        "bare.wasm");
        Assertions.assertTrue(res.ok(), res.portabilityErrors().toString());
        Assertions.assertTrue(
                res.module().funcImports().isEmpty(),
                "wasm-bare must have zero imports even under -dbg: " + res.module().funcImports());
        Assertions.assertTrue(
                res.module().exports().stream()
                        .anyMatch(e -> "_babble_error_site".equals(e.name())),
                "wasm-bare must export _babble_error_site");
    }

    @Test
    public void nodeExecutionDemanglesMultiFrameAndInlinedStackTraces() throws Exception {
        Assumptions.assumeTrue(
                WasmExecWorker.isNodeAvailable(), "Node.js required for live Wasm execution test");
        Path main = tempDir.resolve("trace.ba");
        Files.writeString(
                main,
                """
                def boom = fn (x: int): int! -> (
                    100 % x
                )
                def middle = fn (n: int): int! -> (
                    def y = n
                    boom(y)
                )
                def outer = fn (k: int): int! -> (
                    if k > 0 then ( outer(k - 1) ) else ( middle(0) )
                )
                outer(2)
                """,
                StandardCharsets.UTF_8);
        Path outWasm = tempDir.resolve("trace.wasm");
        compileWasm(main, outWasm, "wasm-js", true, true);
        Path outMjs = tempDir.resolve("trace.mjs");
        Assertions.assertTrue(Files.exists(outMjs));

        List<String> nodeCmd = new ArrayList<>();
        nodeCmd.add("node");
        if (supportsExnrefFlag()) {
            nodeCmd.add("--experimental-wasm-exnref");
        }
        nodeCmd.add(outMjs.toString());
        Process p = new ProcessBuilder(nodeCmd).start();
        String stderr;
        try (BufferedReader errR =
                new BufferedReader(
                        new InputStreamReader(p.getErrorStream(), StandardCharsets.UTF_8))) {
            stderr = errR.lines().reduce("", (a, b) -> a + b + "\n");
        }
        int exit = p.waitFor();
        Assertions.assertNotEquals(0, exit, "Expected failing exit code");
        Assertions.assertTrue(
                stderr.contains("error[E0601]:"), "Expected E0601 in Wasm stderr:\n" + stderr);
        Assertions.assertTrue(
                stderr.contains("trace.ba:2"), "Expected trace.ba:2 in Wasm stderr:\n" + stderr);
        Assertions.assertTrue(
                stderr.contains("at boom (trace.ba:2)"),
                "Expected demangled boom frame in Wasm stderr:\n" + stderr);
        Assertions.assertTrue(
                stderr.contains("at outer (trace.ba:"),
                "Expected demangled outer frame in Wasm stderr:\n" + stderr);
    }

    @Test
    public void staticLoaderOverridesDemangleFramesInNodeAndExecWorker() throws Exception {
        Assumptions.assumeTrue(
                WasmExecWorker.isNodeAvailable(), "Node.js required for live Wasm execution test");
        String src =
                """
                def boom = fn (x: int): int! -> (
                    100 % x
                )
                def outer = fn (k: int): int! -> (
                    if k > 0 then ( outer(k - 1) ) else ( boom(0) )
                )
                outer(2)
                """;
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, "compile");
        engine.put(BabbleCompiler.OPT_LEVEL, 1);
        List<BabbleScriptEngine.HirProgramModule> hirMods =
                engine.compileSourceToHir(src, "override.ba", CompilationTarget.WASM_JS);
        List<WasmProgramLinker.ModuleInput> inputs =
                hirMods.stream()
                        .map(m ->
                                new WasmProgramLinker.ModuleInput(
                                        m.id().key(),
                                        m.id().displayName(),
                                        m.hir(),
                                        m.staticImportKeys()))
                        .toList();
        WasmCompiler.CompileResult compiled =
                WasmCompiler.compile(
                        inputs,
                        new WasmCompiler.Options(
                                        CompilationTarget.WASM_JS,
                                        true,
                                        false,
                                        false,
                                        false,
                                        true,
                                        true,
                                        1)
                                .withEmitJsGlue(false)
                                .withVerifyUserOnly(true),
                        "override.wasm");
        Assertions.assertTrue(compiled.ok(), compiled.portabilityErrors().toString());
        Assertions.assertNull(compiled.jsGlue(), "Expected skipped JS glue when emitJsGlue=false");

        NodeWasmRunner.RunOutcome nodeOut =
                NodeWasmRunner.runJs(
                        compiled.wasmBytes(),
                        compiled.debugMetadata(),
                        List.of(),
                        null,
                        compiled.sourceMapJson());
        Assertions.assertFalse(nodeOut.ok());
        Assertions.assertTrue(
                nodeOut.frames().stream()
                        .anyMatch(f ->
                                "override.ba".equals(f.moduleName())
                                        && "boom".equals(f.symbolName())),
                "Expected demangled boom frame via staticLoader options: " + nodeOut.frames());

        try (WasmExecWorker worker = new WasmExecWorker()) {
            WasmExecWorker.RunOutcome execOut =
                    worker.runJs(compiled.wasmBytes(), compiled.debugMetadata(), List.of(), 5000);
            Assertions.assertFalse(execOut.ok());
            Assertions.assertEquals("E0601", execOut.errorCode());
            Assertions.assertTrue(
                    execOut.frames().stream()
                            .anyMatch(f ->
                                    "override.ba".equals(f.moduleName())
                                            && "boom".equals(f.symbolName())),
                    "Expected demangled boom frame via WasmExecWorker staticLoader: "
                            + execOut.frames());
        }
    }

    @Test
    public void omitNameSectionAndSkipRuntimePreludeStillVerifyUserFunctions() throws Exception {
        String src = "def f = fn (x: int): int -> ( x + 1 ); f(41)";
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, "compile");
        engine.put(BabbleCompiler.OPT_LEVEL, 1);
        List<BabbleScriptEngine.HirProgramModule> hirMods =
                engine.compileSourceToHir(src, "fast.ba", CompilationTarget.WASM_JS);
        List<WasmProgramLinker.ModuleInput> inputs =
                hirMods.stream()
                        .map(m ->
                                new WasmProgramLinker.ModuleInput(
                                        m.id().key(),
                                        m.id().displayName(),
                                        m.hir(),
                                        m.staticImportKeys()))
                        .toList();
        WasmCompiler.CompileResult compiled =
                WasmCompiler.compile(
                        inputs,
                        new WasmCompiler.Options(
                                        CompilationTarget.WASM_JS,
                                        true,
                                        false,
                                        false,
                                        false,
                                        false,
                                        true,
                                        1)
                                .withEmitJsGlue(false)
                                .withOmitNameSection(true)
                                .withVerifyUserOnly(true),
                        "fast.wasm");
        Assertions.assertTrue(compiled.ok(), compiled.portabilityErrors().toString());
        Assertions.assertTrue(
                readNameSubsections(compiled.wasmBytes()).isEmpty(),
                "Expected no name section when omitNameSection=true");

        // Verify WasmVerifier.verify(mod, true) still catches broken user functions.
        org.babblelang.backend.wasm.WasmModule broken =
                new org.babblelang.backend.wasm.WasmModule();
        int fnType = broken.addFuncType("t", List.of(), List.of());
        broken.addFunction("rt_ok", fnType);
        broken.markProgramStart();
        org.babblelang.backend.wasm.WasmModule.FuncDef badUser =
                broken.addFunction("user_bad", fnType);
        badUser.code()
                .add(
                        new org.babblelang.backend.wasm.WasmInstr.Idx(
                                org.babblelang.backend.wasm.WasmInstr.IdxOp.LOCAL_GET, 99));
        Assertions.assertThrows(
                IllegalStateException.class,
                () -> org.babblelang.backend.wasm.WasmVerifier.verify(broken, true));
    }

    private static boolean supportsExnrefFlag() {
        try {
            Process p =
                    new ProcessBuilder("node", "--experimental-wasm-exnref", "-e", "0")
                            .redirectErrorStream(true)
                            .start();
            return p.waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    private void compileWasm(
            Path main, Path outWasm, String target, boolean debug, boolean embedSources)
            throws Exception {
        List<String> args = new ArrayList<>();
        args.add("-compile");
        args.add("-O1");
        args.add("-target");
        args.add(target);
        if (debug) {
            args.add("-dbg");
        }
        if (!embedSources) {
            args.add("--no-embed-sources");
        }
        args.add(main.toString());
        args.add("-root");
        args.add(tempDir.toString());
        args.add("-o");
        args.add(outWasm.toString());
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        int status =
                Main.run(
                        args.toArray(String[]::new),
                        new BufferedReader(new StringReader("")),
                        new PrintWriter(out),
                        new PrintWriter(err),
                        false);
        Assertions.assertEquals(0, status, "babblec -target " + target + " failed: " + err);
    }

    private static Set<Integer> readNameSubsections(byte[] wasm) {
        Set<Integer> subs = new LinkedHashSet<>();
        int pos = 8; // skip magic + version
        while (pos < wasm.length) {
            int secId = wasm[pos++] & 0xFF;
            int[] p = {pos};
            int secLen = readU32(wasm, p);
            pos = p[0];
            int secEnd = pos + secLen;
            if (secId == 0) {
                String name = readName(wasm, p);
                if ("name".equals(name)) {
                    while (p[0] < secEnd) {
                        int subId = wasm[p[0]++] & 0xFF;
                        int subLen = readU32(wasm, p);
                        subs.add(subId);
                        p[0] += subLen;
                    }
                }
            }
            pos = secEnd;
        }
        return subs;
    }

    private static String readSourceMappingUrl(byte[] wasm) {
        int pos = 8;
        while (pos < wasm.length) {
            int secId = wasm[pos++] & 0xFF;
            int[] p = {pos};
            int secLen = readU32(wasm, p);
            pos = p[0];
            int secEnd = pos + secLen;
            if (secId == 0) {
                String name = readName(wasm, p);
                if ("sourceMappingURL".equals(name)) {
                    return readName(wasm, p);
                }
            }
            pos = secEnd;
        }
        return null;
    }

    private static int readU32(byte[] data, int[] posRef) {
        int result = 0;
        int shift = 0;
        while (true) {
            int b = data[posRef[0]++] & 0xFF;
            result |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                return result;
            }
            shift += 7;
        }
    }

    private static String readName(byte[] data, int[] posRef) {
        int len = readU32(data, posRef);
        String s = new String(data, posRef[0], len, StandardCharsets.UTF_8);
        posRef[0] += len;
        return s;
    }
}
