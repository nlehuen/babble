package org.babblelang.backend.wasm;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.analysis.model.LoweringTargets.WasmImportSpec;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirVar;
import org.junit.jupiter.api.Test;

/**
 * Structural tests of the closed-world {@link WasmProgramLinker} ({@code BIP025-I1}, {@code
 * BIP025-D9}) built from hand-made {@link HirModule}s rather than Babble source, for what {@code
 * .batest.md} cannot reach: {@code wasm-bare} output (the Wasm parity runs use {@code wasm-js}),
 * host imports (an {@code axiom wasm.*} program runs neither on the JVM nor without a host), and
 * degenerate programs. Linking of real programs (module init guards, function labels, generic
 * entries) is specified in {@code babble-tests/src/test/batest/compiler/wasm_linking.batest.md}.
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

    private static final WasmImportSpec ADD =
            new WasmImportSpec(
                    "host",
                    "add",
                    new PrimitiveKind[] {PrimitiveKind.INT, PrimitiveKind.INT},
                    new boolean[] {false, false},
                    PrimitiveKind.INT,
                    false,
                    false,
                    1);

    private static final WasmImportSpec LOG =
            new WasmImportSpec(
                    "host",
                    "log-line",
                    new PrimitiveKind[] {PrimitiveKind.NONE, PrimitiveKind.DOUBLE},
                    new boolean[] {true, false},
                    PrimitiveKind.NONE,
                    false,
                    true,
                    2);

    /** A module with no statements, functions, or types, declaring {@code imports}. */
    private static WasmProgramLinker.ModuleInput module(String name, WasmImportSpec... imports) {
        HirModule hir =
                new HirModule(
                        "babble/" + name,
                        name,
                        1,
                        null,
                        null,
                        null,
                        List.of(),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        null,
                        0,
                        0,
                        List.of(imports));
        return new WasmProgramLinker.ModuleInput(name, name, hir, Map.of());
    }

    private static Set<String> exportNames(WasmModule mod) {
        return mod.exports().stream().map(WasmModule.ExportDef::name).collect(Collectors.toSet());
    }

    private static Set<String> funcNames(WasmModule mod) {
        return mod.definedFuncs().stream()
                .map(WasmModule.FuncDef::name)
                .collect(Collectors.toSet());
    }

    private static List<WasmModule.FuncImport> hostImports(WasmModule mod) {
        return mod.funcImports().stream().filter(i -> "host".equals(i.module())).toList();
    }

    private static WasmTypeDef.FuncType signature(WasmModule mod, WasmModule.FuncImport imp) {
        return (WasmTypeDef.FuncType) mod.typeAt(imp.typeIndex()).body();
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
                        VariableKind.DEFINITION,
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
                        VariableKind.DEFINITION,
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
        Map<String, String> imports = new HashMap<>();
        imports.put("lib", "lib.ba");
        WasmProgramLinker.ModuleInput in =
                new WasmProgramLinker.ModuleInput("k", "main.ba", null, imports);
        imports.clear();
        assertEquals(Map.of("lib", "lib.ba"), in.staticImports());
        assertEquals(
                Map.of(),
                new WasmProgramLinker.ModuleInput("k", "main.ba", null, null).staticImports());
    }

    // ---------------------------------------------------------------- linked module shape

    @Test
    public void testEntryPointExportsDependOnTarget() {
        WasmModule bare =
                WasmProgramLinker.link(List.of(module("main.ba")), CompilationTarget.WASM_BARE);
        Set<String> bareExports = exportNames(bare);
        assertTrue(bareExports.containsAll(COMMON_EXPORTS), bareExports.toString());
        assertTrue(
                bareExports.stream().noneMatch(JS_EXPORTS::contains),
                "wasm-bare has no JS result marshalling: " + bareExports);

        WasmModule js =
                WasmProgramLinker.link(List.of(module("main.ba")), CompilationTarget.WASM_JS);
        Set<String> jsExports = exportNames(js);
        assertTrue(jsExports.containsAll(COMMON_EXPORTS), jsExports.toString());
        assertTrue(jsExports.containsAll(JS_EXPORTS), jsExports.toString());

        // Every exported function index names a real function of the module.
        for (WasmModule.ExportDef e : js.exports()) {
            if (e.kind() == WasmModule.ExportKind.FUNC) {
                assertTrue(e.index() < js.totalFuncCount(), e.toString());
            }
        }
    }

    @Test
    public void testModuleNameComesFromTheFirstInput() {
        WasmModule mod =
                WasmProgramLinker.link(
                        List.of(module("dir/app.ba"), module("lib.ba")),
                        CompilationTarget.WASM_BARE);
        assertEquals("dir_app_ba", mod.moduleName());
        Set<String> funcs = funcNames(mod);
        assertTrue(funcs.containsAll(Set.of("M0_init", "M1_init")), funcs.toString());
    }

    @Test
    public void testEmptyProgramStillLinks() {
        WasmModule mod = WasmProgramLinker.link(List.of(), CompilationTarget.WASM_BARE);
        assertEquals("babble", mod.moduleName());
        assertTrue(exportNames(mod).containsAll(COMMON_EXPORTS));
        assertTrue(
                funcNames(mod).stream().noneMatch(n -> n.endsWith("_init") && n.startsWith("M")));
    }

    @Test
    public void testHostImportsAreDeclaredOncePerProgram() {
        WasmModule js =
                WasmProgramLinker.link(
                        List.of(module("main.ba", ADD), module("lib.ba", ADD, LOG)),
                        CompilationTarget.WASM_JS);
        List<WasmModule.FuncImport> imports = hostImports(js);
        assertEquals(
                List.of("add", "log-line"),
                imports.stream().map(WasmModule.FuncImport::field).toList(),
                "one import per module.name, in first-declaration order");

        WasmModule.FuncImport add = imports.get(0);
        assertEquals("wasm_host_add", add.debugName());
        assertEquals(List.of(WasmValType.I32, WasmValType.I32), signature(js, add).params());
        assertEquals(List.of(WasmValType.I32), signature(js, add).results());

        // Strings cross as externref, a void result has none, and the label is sanitized.
        WasmModule.FuncImport log = imports.get(1);
        assertEquals("wasm_host_log_line", log.debugName());
        assertEquals(List.of(WasmValType.EXTERNREF, WasmValType.F64), signature(js, log).params());
        assertEquals(List.of(), signature(js, log).results());
    }

    @Test
    public void testBareTargetDeclaresNoHostImports() {
        WasmModule bare =
                WasmProgramLinker.link(
                        List.of(module("main.ba", ADD, LOG)), CompilationTarget.WASM_BARE);
        assertEquals(List.of(), hostImports(bare));
    }

    @Test
    public void testLinkedModuleEncodes() {
        WasmModule mod =
                WasmProgramLinker.link(
                        List.of(module("main.ba", ADD), module("lib.ba")),
                        CompilationTarget.WASM_JS);
        byte[] bytes = WasmWriter.encode(mod);
        assertArrayEquals(
                new byte[] {0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00},
                Arrays.copyOf(bytes, 8),
                "Wasm magic and version 1");
    }

    @Test
    public void testLinkTimePruningDropsUnusedRuntimeHelpersAndImports() {
        WasmModule bare =
                WasmProgramLinker.link(List.of(module("main.ba")), CompilationTarget.WASM_BARE);
        assertEquals(0, bare.funcImports().size());
        Set<String> bareFuncs = funcNames(bare);
        assertTrue(
                bareFuncs.size() < 40,
                "Expected minimal wasm-bare module to prune unused runtime helpers, got "
                        + bareFuncs.size()
                        + ": "
                        + bareFuncs);
        for (String pruned :
                List.of(
                        "arr_deep_eq",
                        "col_eq",
                        "range_eq",
                        "tuple_eq",
                        "list_new",
                        "map_new",
                        "double_to_str",
                        "init_args",
                        "init_array_types")) {
            assertFalse(bareFuncs.contains(pruned), "Expected " + pruned + " to be pruned");
        }

        WasmModule js =
                WasmProgramLinker.link(List.of(module("main.ba")), CompilationTarget.WASM_JS);
        assertEquals(
                1,
                js.funcImports().size(),
                "Minimal wasm-js module should only import wasm:js-string.fromCharCodeArray, got: "
                        + js.funcImports());
        assertEquals("wasm:js-string", js.funcImports().get(0).module());
        assertEquals("fromCharCodeArray", js.funcImports().get(0).field());
        assertFalse(
                exportNames(js).contains("_babble_bytes_new"),
                "Byte-array bridge exports must be omitted when no byte-array host import exists");
        assertEquals(
                0,
                js.totalMemoryCount(),
                "Minimal pure-GC wasm-js module must emit zero linear memories (BIP089-D1)");
    }

    @Test
    public void testByteArrayHostImportAbiAndBridgeExports() {
        WasmImportSpec ioRead =
                new WasmImportSpec(
                        "host",
                        "read_bytes",
                        new PrimitiveKind[] {PrimitiveKind.NONE, PrimitiveKind.NONE},
                        new boolean[] {true, false},
                        new boolean[] {false, true},
                        PrimitiveKind.NONE,
                        false,
                        true,
                        false,
                        1);
        WasmModule js =
                WasmProgramLinker.link(List.of(module("io.ba", ioRead)), CompilationTarget.WASM_JS);
        List<WasmModule.FuncImport> imports = hostImports(js);
        assertEquals(1, imports.size());
        WasmTypeDef.FuncType sig = signature(js, imports.get(0));
        assertEquals(WasmValType.EXTERNREF, sig.params().get(0));
        assertTrue(sig.params().get(1) instanceof WasmValType.Ref, sig.params().toString());
        assertEquals(1, sig.results().size());
        assertTrue(sig.results().get(0) instanceof WasmValType.Ref, sig.results().toString());
        assertTrue(
                exportNames(js)
                        .containsAll(
                                Set.of(
                                        "_babble_mem",
                                        "_babble_io_alloc",
                                        "_babble_io_free",
                                        "_babble_bytes_copy_from_mem",
                                        "_babble_bytes_copy_to_mem",
                                        "_babble_bytes_new",
                                        "_babble_bytes_len",
                                        "_babble_bytes_get_u8",
                                        "_babble_bytes_get_i32",
                                        "_babble_bytes_set_u8",
                                        "_babble_bytes_set_i32x4")));
        assertEquals(1, js.totalMemoryCount());
        WasmVerifier.verify(js);
        // Module encodes cleanly with valid Wasm magic
        byte[] bytes = WasmWriter.encode(js);
        assertArrayEquals(
                new byte[] {0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00},
                Arrays.copyOf(bytes, 8));
    }

    @Test
    public void testTensorNormGenAndFastExpVerifyAndEncode() {
        WasmModule mod = new WasmModule("tensor_norm_verify");
        WasmTypeSystem ts = new WasmTypeSystem(mod, CompilationTarget.WASM_JS);
        var rt = new org.babblelang.runtime.wasm.WasmRuntimeGen(mod, ts, CompilationTarget.WASM_JS);
        var ops =
                new org.babblelang.runtime.wasm.WasmRuntimeOpsGen(
                        mod, ts, rt, CompilationTarget.WASM_JS);
        var arrOps = new org.babblelang.runtime.wasm.WasmArrayOpsGen(mod, ts, rt, ops);
        var tensorCore = new org.babblelang.runtime.wasm.WasmTensorCoreGen(mod, ts, rt, arrOps);
        var tensorViews =
                new org.babblelang.runtime.wasm.WasmTensorViewGen(mod, ts, rt, tensorCore);
        var tensorOps =
                new org.babblelang.runtime.wasm.WasmTensorOpsGen(
                        mod, ts, rt, tensorCore, tensorViews);
        assertTrue(tensorOps.norm.fnFastExpFloat >= 0);
        assertTrue(tensorOps.norm.fnFastTanhFloat >= 0);
        assertTrue(tensorOps.norm.fnUnaryFloatFast >= 0);
        assertTrue(tensorOps.norm.fnRmsNorm >= 0);
        assertTrue(tensorOps.norm.fnLayerNorm >= 0);
        assertTrue(tensorOps.norm.fnSoftmax >= 0);
        assertTrue(tensorOps.norm.fnMatmulMulti >= 0);
        rt.finalizeStrings();

        WasmVerifier.verify(mod);
        byte[] bytes = WasmWriter.encode(mod);
        assertArrayEquals(
                new byte[] {0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00},
                Arrays.copyOf(bytes, 8));
    }
}
