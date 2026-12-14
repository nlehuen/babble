package org.babblelang.tests;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.script.ScriptContext;
import javax.script.SimpleScriptContext;
import org.babblelang.Main;
import org.babblelang.analysis.CompilationTarget;
import org.babblelang.backend.nativecpp.CppProgramLinker;
import org.babblelang.backend.nativecpp.NativeAotCompiler;
import org.babblelang.backend.nativecpp.NativeCompileOptions;
import org.babblelang.backend.wasm.WasmCompiler;
import org.babblelang.backend.wasm.WasmProgramLinker;
import org.babblelang.compiler.Babblec;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.MapModuleSource;
import org.babblelang.engine.ModuleId;
import org.babblelang.engine.StdModuleSource;
import org.babblelang.runtime.jvm.BabbleException;
import org.babblelang.runtime.jvm.Module;
import org.babblelang.runtime.jvm.ProgramIndex;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Contract, layering, target-overlay resolution, {@code babble.path} override, and AOT bundling
 * verification for {@code std/...} ({@code BIP051-D1}, {@code BIP051-D3}, {@code BIP051-D4}, {@code
 * BIP051-D5}, {@code BIP051-D14}).
 */
public class StdContractTestCase {
    private static final Path STD_ROOT =
            RepoPaths.resolve("babble-core/src/main/resources/org/babblelang/std");

    /** Allowed direct {@code std/...} dependency graph per {@code BIP051-D1}. */
    private static final Map<String, Set<String>> ALLOWED_DEPS =
            Map.ofEntries(
                    Map.entry("std/atoms", Set.of()),
                    Map.entry("std/math", Set.of("std/atoms")),
                    Map.entry("std/text", Set.of("std/atoms")),
                    Map.entry("std/collections", Set.of("std/atoms")),
                    Map.entry("std/func", Set.of("std/atoms", "std/collections")),
                    Map.entry("std/ffi", Set.of("std/atoms", "std/text")),
                    Map.entry("std/ffi/c", Set.of("std/atoms", "std/text", "std/ffi")),
                    Map.entry("std/ffi/jvm", Set.of("std/atoms", "std/text", "std/ffi")),
                    Map.entry("std/ffi/js", Set.of("std/atoms", "std/text", "std/ffi")),
                    Map.entry("std/ffi/wasi", Set.of("std/atoms", "std/text", "std/ffi")),
                    Map.entry(
                            "std/sys",
                            Set.of("std/atoms", "std/collections", "std/text", "std/ffi")),
                    Map.entry("std/time", Set.of("std/atoms", "std/sys")),
                    Map.entry(
                            "std/io",
                            Set.of("std/atoms", "std/collections", "std/text", "std/sys")),
                    Map.entry(
                            "std/net",
                            Set.of(
                                    "std/atoms",
                                    "std/collections",
                                    "std/text",
                                    "std/time",
                                    "std/io",
                                    "std/sys")),
                    Map.entry(
                            "std/parallel",
                            Set.of("std/atoms", "std/collections", "std/func", "std/sys")));

    private static final Set<String> LAYER0_AND_1 =
            Set.of("std/atoms", "std/math", "std/text", "std/collections", "std/func");

    private static final Pattern STD_IMPORT_PATTERN =
            Pattern.compile("import\\s*\\(\\s*\"(std/[a-zA-Z0-9_/-]+)\"\\s*\\)");

    @Test
    public void testModulePathClassification() {
        Assertions.assertTrue(Module.isStdPath("std/atoms"));
        Assertions.assertTrue(Module.isStdPath("std/ffi/c"));
        Assertions.assertFalse(Module.isStdPath("std/"));
        Assertions.assertFalse(Module.isStdPath("std/atoms.ba"));
        Assertions.assertFalse(Module.isStdPath("java.lang"));

        Assertions.assertTrue(Module.isStdWithBaExtension("std/atoms.ba"));
        Assertions.assertFalse(Module.isStdWithBaExtension("std/atoms"));
        Assertions.assertFalse(Module.isStdWithBaExtension("foo.ba"));

        Assertions.assertTrue(Module.isBabbleModulePath("std/math"));
        Assertions.assertTrue(Module.isBabbleModulePath("lib/foo.ba"));
        Assertions.assertFalse(Module.isBabbleModulePath("java.util"));
    }

    @Test
    public void testCompilationTargetOverlaySuffixes() {
        Assertions.assertEquals("jvm", CompilationTarget.JVM.cliName());
        Assertions.assertEquals(List.of(".jvm.ba", ".ba"), CompilationTarget.JVM.overlaySuffixes());
        Assertions.assertEquals("wasm-js", CompilationTarget.WASM_JS.cliName());
        Assertions.assertEquals(
                List.of(".wasm-js.ba", ".wasm.ba", ".ba"),
                CompilationTarget.WASM_JS.overlaySuffixes());
        Assertions.assertEquals("wasm-bare", CompilationTarget.WASM_BARE.cliName());
        Assertions.assertEquals(
                List.of(".wasm-bare.ba", ".wasm.ba", ".ba"),
                CompilationTarget.WASM_BARE.overlaySuffixes());
        Assertions.assertEquals("native", CompilationTarget.NATIVE.cliName());
        Assertions.assertEquals(
                List.of(".native.ba", ".ba"), CompilationTarget.NATIVE.overlaySuffixes());
        Assertions.assertEquals("native-nogc", CompilationTarget.NATIVE_NOGC.cliName());
        Assertions.assertEquals(
                List.of(".native-nogc.ba", ".native.ba", ".ba"),
                CompilationTarget.NATIVE_NOGC.overlaySuffixes());
    }

    @Test
    public void testFourLayerDependencyDagAndNoCycles() throws IOException {
        Assertions.assertTrue(Files.isDirectory(STD_ROOT), "Missing std root: " + STD_ROOT);
        List<Path> files;
        try (Stream<Path> walk = Files.walk(STD_ROOT)) {
            files = walk.filter(p -> p.toString().endsWith(".ba")).sorted().toList();
        }
        Assertions.assertFalse(files.isEmpty(), "Expected at least std/atoms.ba");

        for (Path file : files) {
            String rel = STD_ROOT.relativize(file).toString().replace('\\', '/');
            if (rel.startsWith("internal/")) {
                continue;
            }
            String logical = logicalStdName(rel);
            Assertions.assertTrue(
                    ALLOWED_DEPS.containsKey(logical),
                    "Undeclared std module in BIP051-D1 DAG: " + logical + " (" + rel + ")");
            Set<String> allowed = ALLOWED_DEPS.get(logical);
            String src = Files.readString(file);
            Matcher m = STD_IMPORT_PATTERN.matcher(src);
            while (m.find()) {
                String dep = m.group(1);
                Assertions.assertTrue(
                        allowed.contains(dep),
                        "Layering violation: "
                                + rel
                                + " ("
                                + logical
                                + ") imports "
                                + dep
                                + " (allowed: "
                                + allowed
                                + ")");
            }
        }
    }

    @Test
    public void testPortableStdModulesCompileAcrossTargetsAndWasmBareZeroImports()
            throws Exception {
        Set<String> presentModules = discoverTopLevelStdModules();
        Assertions.assertTrue(presentModules.contains("std/atoms"));

        for (String mod : presentModules) {
            if (!LAYER0_AND_1.contains(mod)) {
                continue;
            }
            Map<CompilationTarget, Set<String>> exportsByTarget = new LinkedHashMap<>();
            for (CompilationTarget target : CompilationTarget.values()) {
                BabbleScriptEngine engine = newCompileEngine();
                List<BabbleScriptEngine.HirProgramModule> hirMods =
                        engine.compileProgramToHir(new MapModuleSource(), mod, target);
                Assertions.assertFalse(hirMods.isEmpty(), mod + " on " + target);
                BabbleScriptEngine.HirProgramModule main = hirMods.get(0);
                Assertions.assertEquals(mod, main.id().displayName());
                exportsByTarget.put(target, new LinkedHashSet<>(List.of(main.exports())));

                if (target == CompilationTarget.WASM_BARE) {
                    List<WasmProgramLinker.ModuleInput> inputs =
                            hirMods.stream()
                                    .map(hm ->
                                            new WasmProgramLinker.ModuleInput(
                                                    hm.id().key(),
                                                    hm.id().displayName(),
                                                    hm.hir(),
                                                    hm.staticImportKeys()))
                                    .toList();
                    WasmCompiler.CompileResult res =
                            WasmCompiler.compile(
                                    inputs,
                                    new WasmCompiler.Options(
                                            CompilationTarget.WASM_BARE, true, true, true, false),
                                    "std_check.wasm");
                    Assertions.assertTrue(
                            res.ok(),
                            mod + " failed wasm-bare compilation: " + res.portabilityErrors());
                    Assertions.assertTrue(
                            res.wasmBytes() != null && res.wasmBytes().length > 0,
                            mod + " produced empty wasm-bare binary");
                    Assertions.assertNotNull(res.wat());
                    Assertions.assertFalse(
                            res.wat().contains("(import "),
                            mod + " must have zero host imports on wasm-bare");
                }
            }
            // All targets must expose the same canonical export surface for Layer 0-1 modules.
            Set<String> jvmExports = exportsByTarget.get(CompilationTarget.JVM);
            for (Map.Entry<CompilationTarget, Set<String>> e : exportsByTarget.entrySet()) {
                Assertions.assertEquals(
                        jvmExports,
                        e.getValue(),
                        "Export parity mismatch for " + mod + " on " + e.getKey());
            }
        }
    }

    @Test
    public void testOverlayPrecedenceAndForcePortable() throws Exception {
        MapModuleSource fakeStd =
                new MapModuleSource()
                        .put("demo.ba", "export def tag = \"portable\"")
                        .put("demo.jvm.ba", "export def tag = \"jvm\"")
                        .put("demo.wasm.ba", "export def tag = \"wasm\"")
                        .put("demo.wasm-js.ba", "export def tag = \"wasm-js\"")
                        .put("jvm_only.jvm.ba", "export def ok = true");

        StdModuleSource jvm =
                new StdModuleSource(
                        new MapModuleSource(),
                        List.of(),
                        fakeStd,
                        CompilationTarget.JVM,
                        true,
                        false);
        ModuleId jvmId = jvm.resolve("std/demo", null);
        Assertions.assertEquals("std/demo", jvmId.displayName());
        Assertions.assertTrue(jvm.read(jvmId).text().contains("\"jvm\""));

        StdModuleSource jvmPortable =
                new StdModuleSource(
                        new MapModuleSource(),
                        List.of(),
                        fakeStd,
                        CompilationTarget.JVM,
                        true,
                        true);
        ModuleId portId = jvmPortable.resolve("std/demo", null);
        Assertions.assertTrue(jvmPortable.read(portId).text().contains("\"portable\""));

        StdModuleSource wasmJs =
                new StdModuleSource(
                        new MapModuleSource(),
                        List.of(),
                        fakeStd,
                        CompilationTarget.WASM_JS,
                        true,
                        false);
        Assertions.assertTrue(
                wasmJs.read(wasmJs.resolve("std/demo", null)).text().contains("\"wasm-js\""));

        StdModuleSource wasmBare =
                new StdModuleSource(
                        new MapModuleSource(),
                        List.of(),
                        fakeStd,
                        CompilationTarget.WASM_BARE,
                        true,
                        false);
        Assertions.assertTrue(
                wasmBare.read(wasmBare.resolve("std/demo", null)).text().contains("\"wasm\""));

        BabbleException gated =
                Assertions.assertThrows(
                        BabbleException.class, () -> wasmJs.resolve("std/jvm_only", null));
        Assertions.assertEquals(
                "Module std/jvm_only is not available on target wasm-js", gated.getMessage());

        BabbleException baHint =
                Assertions.assertThrows(
                        BabbleException.class, () -> jvm.resolve("std/demo.ba", null));
        Assertions.assertEquals(
                "Use import(\"std/demo\") without the .ba suffix for standard library modules",
                baHint.getMessage());
    }

    @Test
    public void testBabblePathOverridesUserLibsAndNoStdOverride(@TempDir Path tmp)
            throws Exception {
        Path overrideRoot = tmp.resolve("override");
        Path stdDir = overrideRoot.resolve("std");
        Files.createDirectories(stdDir);
        Files.writeString(
                stdDir.resolve("custom_mod.ba"), "export def answer = fn (): int -> (42)\n");
        Files.writeString(
                stdDir.resolve("atoms.ba"),
                """
                export def Closer = interface (
                    def close: fn io (): null
                )
                export def overrideMarker = 99
                """);
        Files.writeString(
                overrideRoot.resolve("helper_lib.ba"),
                "export def triple = fn (x: int): int -> (x * 3)\n");

        // 1. babble.path overrides std/atoms AND provides custom std/ + user .ba library
        BabbleScriptEngine engine = newCompileEngine();
        engine.put(BabbleScriptEngine.MODULE_PATH, List.of(overrideRoot));
        Object res =
                engine.eval(
                        """
                        def a = import("std/atoms")
                        def c = import("std/custom_mod")
                        def h = import("helper_lib.ba")
                        a.overrideMarker + c.answer() + h.triple(2)
                        """);
        Assertions.assertEquals(99 + 42 + 6, res);

        // 2. Explicitly relative ./helper_lib.ba must NOT fall back to babble.path (BIP051-D14)
        Assertions.assertThrows(
                Exception.class, () -> engine.eval("def h = import(\"./helper_lib.ba\")"));

        // 3. --no-std-override locks std/... to embedded resources while keeping user .ba search
        BabbleScriptEngine locked = newCompileEngine();
        locked.put(BabbleScriptEngine.MODULE_PATH, List.of(overrideRoot));
        locked.put(BabbleScriptEngine.ALLOW_STD_OVERRIDE, false);
        Assertions.assertEquals(15, locked.eval("def h = import(\"helper_lib.ba\"); h.triple(5)"));
        Assertions.assertThrows(
                Exception.class,
                () -> locked.eval("def a = import(\"std/atoms\"); a.overrideMarker"));

        // 4. Cache invalidation when override file changes on disk
        Files.writeString(
                stdDir.resolve("custom_mod.ba"), "export def answer = fn (): int -> (100)\n");
        Assertions.assertEquals(100, engine.eval("def c = import(\"std/custom_mod\"); c.answer()"));
    }

    @Test
    public void testCliAndBabblecWithStdAndSearchPath(@TempDir Path tmp) throws Exception {
        Path pathRoot = tmp.resolve("libs");
        Files.createDirectories(pathRoot.resolve("std"));
        Files.writeString(
                pathRoot.resolve("std/greet.ba"),
                "export def hello = fn (who: string): string -> (\"hi \" + who)\n");
        Path appDir = tmp.resolve("app");
        Files.createDirectories(appDir);
        Path mainBa = appDir.resolve("main.ba");
        Files.writeString(
                mainBa,
                """
                def atoms = import("std/atoms")
                def g = import("std/greet")
                def C = class () implements atoms.Closer (
                    def close = fn mut io (): null -> (null)
                )
                def c: mut atoms.Closer = C()
                c.close()
                println(g.hello("babble"))
                """);

        // Run via Main CLI with -I
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        int status =
                Main.run(
                        new String[] {"-I", pathRoot.toString(), mainBa.toString()},
                        new java.io.BufferedReader(new java.io.StringReader("")),
                        new PrintWriter(out, true),
                        new PrintWriter(err, true),
                        false);
        Assertions.assertEquals(0, status, "stderr: " + err);
        Assertions.assertEquals("hi babble\n", out.toString().replace("\r\n", "\n"));

        // Compile AOT JVM jar with Babblec + searchPath and verify std modules are bundled
        Path jar = tmp.resolve("app.jar");
        ScriptContext ctx = new SimpleScriptContext();
        ctx.setWriter(new StringWriter());
        ctx.setErrorWriter(new StringWriter());
        ProgramIndex index =
                Babblec.compile(
                        mainBa, appDir, jar, ctx, 1, false, List.of(pathRoot), Boolean.TRUE);
        Assertions.assertTrue(
                index.modules().values().stream()
                        .anyMatch(e -> "std/atoms".equals(e.displayName())),
                "std/atoms should be bundled in AOT jar");
        Assertions.assertTrue(
                index.modules().values().stream()
                        .anyMatch(e -> "std/greet".equals(e.displayName())),
                "std/greet override should be bundled in AOT jar");

        // Run the standalone jar on a plain JRE
        Process p =
                new ProcessBuilder(
                                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                                "-jar",
                                jar.toString())
                        .redirectErrorStream(true)
                        .start();
        String jarOut =
                new String(
                                p.getInputStream().readAllBytes(),
                                java.nio.charset.StandardCharsets.UTF_8)
                        .replace("\r\n", "\n");
        Assertions.assertEquals(0, p.waitFor(), "jar output: " + jarOut);
        Assertions.assertEquals("hi babble\n", jarOut);
    }

    @Test
    public void testStderrImplicitOutput() throws Exception {
        BabbleScriptEngine engine = newCompileEngine();
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        ScriptContext ctx = new SimpleScriptContext();
        ctx.setWriter(out);
        ctx.setErrorWriter(err);
        engine.setContext(ctx);
        engine.eval("println(\"to-out\"); println(\"to-err\", to: STDERR)");
        Assertions.assertEquals("to-out\n", out.toString().replace("\r\n", "\n"));
        Assertions.assertEquals("to-err\n", err.toString().replace("\r\n", "\n"));
    }

    @Test
    public void testNativeStdOverlaysExportParityAndLinkCleanly() throws Exception {
        List<String> overlaidModules =
                List.of("std/sys", "std/time", "std/io", "std/net", "std/parallel", "std/ffi/c");
        for (String mod : overlaidModules) {
            BabbleScriptEngine jvmEngine = newCompileEngine();
            List<BabbleScriptEngine.HirProgramModule> jvmMods =
                    jvmEngine.compileProgramToHir(
                            new MapModuleSource(), mod, CompilationTarget.JVM);
            Set<String> jvmExports = new LinkedHashSet<>(List.of(jvmMods.get(0).exports()));

            BabbleScriptEngine nativeEngine = newCompileEngine();
            List<BabbleScriptEngine.HirProgramModule> nativeMods =
                    nativeEngine.compileProgramToHir(
                            new MapModuleSource(), mod, CompilationTarget.NATIVE);
            Assertions.assertFalse(nativeMods.isEmpty(), mod + " on native");
            Set<String> nativeExports = new LinkedHashSet<>(List.of(nativeMods.get(0).exports()));

            Assertions.assertEquals(
                    jvmExports, nativeExports, "Native overlay export mismatch for " + mod);

            CppProgramLinker.LinkResult linked =
                    NativeAotCompiler.compileInMemory(
                            "def _m = import(\"" + mod + "\")\n",
                            "<input>",
                            Map.of(),
                            new SimpleScriptContext(),
                            NativeCompileOptions.defaults(1, false));
            Assertions.assertTrue(
                    linked.ok(), mod + " failed native C++ linking: " + linked.errors());
            Assertions.assertNotNull(linked.model());
            Assertions.assertTrue(
                    linked.model().fullTranslationUnit().contains("#include \"babble_rt.hpp\""));
        }
    }

    private static Set<String> discoverTopLevelStdModules() throws IOException {
        Set<String> mods = new LinkedHashSet<>();
        try (Stream<Path> walk = Files.walk(STD_ROOT)) {
            for (Path file : walk.filter(p -> p.toString().endsWith(".ba")).sorted().toList()) {
                String rel = STD_ROOT.relativize(file).toString().replace('\\', '/');
                if (!rel.startsWith("internal/")) {
                    mods.add(logicalStdName(rel));
                }
            }
        }
        return mods;
    }

    private static String logicalStdName(String rel) {
        String base = rel;
        for (String suffix :
                List.of(
                        ".wasm-bare.ba",
                        ".wasm-js.ba",
                        ".wasm-wasi.ba",
                        ".wasm.ba",
                        ".jvm.ba",
                        ".native-nogc.ba",
                        ".native.ba",
                        ".ba")) {
            if (base.endsWith(suffix)) {
                base = base.substring(0, base.length() - suffix.length());
                break;
            }
        }
        return "std/" + base;
    }

    private static BabbleScriptEngine newCompileEngine() {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, "compile");
        return engine;
    }
}
