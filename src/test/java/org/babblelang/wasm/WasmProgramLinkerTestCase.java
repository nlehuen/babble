package org.babblelang.wasm;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.babblelang.analysis.CompilationTarget;
import org.babblelang.analysis.PrimitiveKind;
import org.babblelang.analysis.Resolution;
import org.babblelang.compiler.BabbleCompiler;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.MapModuleSource;
import org.babblelang.ir.hir.HirVar;
import org.junit.jupiter.api.Test;

/**
 * Structural tests of the closed-world {@link WasmProgramLinker} ({@code BIP025-I1}, {@code
 * BIP025-I2}): the shape of the linked {@link WasmModule} (entry-point exports per target,
 * per-module state globals and init functions, function labels, deduplicated host imports), which
 * {@code .batest.md} Wasm parity runs only observe through program output. They need no Node.js.
 */
public class WasmProgramLinkerTestCase {

    private static final Set<String> COMMON_EXPORTS =
            Set.of(
                    "_start",
                    "_babble_run",
                    "_babble_result_len",
                    "_babble_result_char",
                    "_babble_error_len",
                    "_babble_error_char");

    private static final Set<String> JS_EXPORTS = Set.of("_babble_result_js", "_babble_error_js");

    private static BabbleScriptEngine engine() {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) new BabbleScriptEngineFactory().getScriptEngine();
        engine.put(BabbleCompiler.OPT_LEVEL, 0);
        return engine;
    }

    private static List<WasmProgramLinker.ModuleInput> inputs(
            List<BabbleScriptEngine.HirProgramModule> mods) {
        return mods.stream()
                .map(m ->
                        new WasmProgramLinker.ModuleInput(
                                m.id().key(), m.id().displayName(), m.hir(), m.staticImportKeys()))
                .toList();
    }

    private static List<WasmProgramLinker.ModuleInput> single(
            String source, CompilationTarget target) throws Exception {
        return inputs(engine().compileSourceToHir(source, "test.ba", target));
    }

    private static List<WasmProgramLinker.ModuleInput> program(
            MapModuleSource src, String entry, CompilationTarget target) throws Exception {
        return inputs(engine().compileProgramToHir(src, entry, target));
    }

    private static Set<String> exportNames(WasmModule mod) {
        return mod.exports().stream().map(WasmModule.ExportDef::name).collect(Collectors.toSet());
    }

    private static Set<String> funcNames(WasmModule mod) {
        return mod.definedFuncs().stream()
                .map(WasmModule.FuncDef::name)
                .collect(Collectors.toSet());
    }

    private static WasmModule.GlobalDef global(WasmModule mod, String name) {
        return mod.globals().stream()
                .filter(g -> name.equals(g.name()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No global " + name));
    }

    // ---------------------------------------------------------------- helpers

    @Test
    public void testSanitizeName() {
        assertEquals("anon", WasmProgramLinker.sanitizeName(null));
        assertEquals("anon", WasmProgramLinker.sanitizeName(""));
        assertEquals("main_ba", WasmProgramLinker.sanitizeName("main.ba"));
        assertEquals("dir_sub_mod_ba", WasmProgramLinker.sanitizeName("dir/sub-mod.ba"));
        assertEquals("caf__x", WasmProgramLinker.sanitizeName("café x"));
        assertEquals("Ok_09", WasmProgramLinker.sanitizeName("Ok_09"));
    }

    @Test
    public void testValueCaptureNeedsNoCell() {
        HirVar byValue =
                new HirVar(
                        1,
                        "x",
                        Resolution.Variable.Kind.DEFINITION,
                        0,
                        PrimitiveKind.INT,
                        false,
                        true,
                        false,
                        true,
                        false,
                        true);
        HirVar inCell =
                new HirVar(
                        2,
                        "y",
                        Resolution.Variable.Kind.DEFINITION,
                        0,
                        PrimitiveKind.INT,
                        true,
                        true,
                        false,
                        true,
                        true,
                        true);
        assertTrue(WasmProgramLinker.isValueCapture(byValue));
        assertFalse(WasmProgramLinker.isValueCapture(inCell));
        assertFalse(WasmProgramLinker.isValueCapture(null));
    }

    @Test
    public void testModuleInputCopiesStaticImports() {
        java.util.Map<String, String> imports = new java.util.HashMap<>();
        imports.put("lib", "lib.ba");
        WasmProgramLinker.ModuleInput in =
                new WasmProgramLinker.ModuleInput("k", "main.ba", null, imports);
        imports.clear();
        assertEquals(java.util.Map.of("lib", "lib.ba"), in.staticImports());
        assertEquals(
                java.util.Map.of(),
                new WasmProgramLinker.ModuleInput("k", "main.ba", null, null).staticImports());
    }

    // ---------------------------------------------------------------- linked module shape

    @Test
    public void testEntryPointExportsDependOnTarget() throws Exception {
        String code = "def x = 40\nx + 2\n";
        WasmModule bare =
                WasmProgramLinker.link(
                        single(code, CompilationTarget.WASM_BARE), CompilationTarget.WASM_BARE);
        Set<String> bareExports = exportNames(bare);
        assertTrue(bareExports.containsAll(COMMON_EXPORTS), bareExports.toString());
        assertTrue(
                bareExports.stream().noneMatch(JS_EXPORTS::contains),
                "wasm-bare has no JS result marshalling: " + bareExports);

        WasmModule js =
                WasmProgramLinker.link(
                        single(code, CompilationTarget.WASM_JS), CompilationTarget.WASM_JS);
        Set<String> jsExports = exportNames(js);
        assertTrue(jsExports.containsAll(COMMON_EXPORTS), jsExports.toString());
        assertTrue(jsExports.containsAll(JS_EXPORTS), jsExports.toString());

        // Every export names a real function of the module.
        for (WasmModule.ExportDef e : js.exports()) {
            if (e.kind() == WasmModule.ExportKind.FUNC) {
                assertTrue(e.index() < js.totalFuncCount(), e.toString());
            }
        }
    }

    @Test
    public void testModuleNameComesFromTheFirstInput() throws Exception {
        List<WasmProgramLinker.ModuleInput> in = single("1\n", CompilationTarget.WASM_BARE);
        WasmModule mod = WasmProgramLinker.link(in, CompilationTarget.WASM_BARE);
        assertEquals(WasmProgramLinker.sanitizeName(in.get(0).displayName()), mod.moduleName());
    }

    @Test
    public void testEveryModuleGetsStateGlobalsAndAnInitFunction() throws Exception {
        MapModuleSource src =
                new MapModuleSource()
                        .put("lib.ba", "export def twice = fn (x: int): int -> (x * 2)\n")
                        .put("main.ba", "def lib = import(\"lib.ba\")\nlib.twice(21)\n");
        List<WasmProgramLinker.ModuleInput> in =
                program(src, "main.ba", CompilationTarget.WASM_BARE);
        assertEquals(2, in.size(), in.toString());

        WasmModule mod = WasmProgramLinker.link(in, CompilationTarget.WASM_BARE);
        Set<String> funcs = funcNames(mod);
        for (int m = 0; m < in.size(); m++) {
            WasmModule.GlobalDef state = global(mod, "M" + m + "_state");
            assertEquals(WasmValType.I32, state.type());
            assertTrue(state.mutable(), "init guard: 0 = uninit, 1 = initing, 2 = done");
            assertEquals(List.of(new WasmInstr.I32Const(0)), state.init());
            assertTrue(global(mod, "M" + m + "_mod").mutable());
            assertTrue(funcs.contains("M" + m + "_init"), funcs.toString());
        }

        // The library's exported function is labelled after its module and name, with a generic
        // (boxed) entry for first-class calls.
        int libIndex = 0;
        while (!in.get(libIndex).displayName().endsWith("lib.ba")) {
            libIndex++;
        }
        String prefix = "M" + libIndex + "_fn";
        List<String> twice =
                funcs.stream().filter(n -> n.startsWith(prefix) && n.endsWith("_twice")).toList();
        assertEquals(1, twice.size(), funcs.toString());
        assertTrue(funcs.contains(twice.get(0) + "$generic"), funcs.toString());
    }

    @Test
    public void testHostImportsAreDeclaredOncePerProgram() throws Exception {
        String axiom = "axiom wasm.host.add: fn pure nothrow (a: int, b: int): int\n";
        MapModuleSource src =
                new MapModuleSource()
                        .put(
                                "lib.ba",
                                axiom
                                        + "export def inc = fn (x: int): int -> (wasm.host.add(x, 1))\n")
                        .put(
                                "main.ba",
                                axiom
                                        + "def lib = import(\"lib.ba\")\n"
                                        + "wasm.host.add(lib.inc(1), 40)\n");
        WasmModule js =
                WasmProgramLinker.link(
                        program(src, "main.ba", CompilationTarget.WASM_JS),
                        CompilationTarget.WASM_JS);
        List<WasmModule.FuncImport> adds =
                js.funcImports().stream()
                        .filter(i -> "host".equals(i.module()) && "add".equals(i.field()))
                        .toList();
        assertEquals(1, adds.size(), js.funcImports().toString());
        WasmModule.FuncImport add = adds.get(0);
        assertEquals("wasm_host_add", add.debugName());
        WasmTypeDef.FuncType sig = (WasmTypeDef.FuncType) js.typeAt(add.typeIndex()).body();
        assertEquals(List.of(WasmValType.I32, WasmValType.I32), sig.params());
        assertEquals(List.of(WasmValType.I32), sig.results());
    }

    @Test
    public void testLinkedModuleEncodes() throws Exception {
        WasmModule mod =
                WasmProgramLinker.link(
                        single(
                                "def square = fn (x: int): int -> (x * x)\nsquare(7)\n",
                                CompilationTarget.WASM_BARE),
                        CompilationTarget.WASM_BARE);
        byte[] bytes = WasmWriter.encode(mod);
        assertArrayEquals(
                new byte[] {0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00},
                Arrays.copyOf(bytes, 8),
                "Wasm magic and version 1");
    }
}
