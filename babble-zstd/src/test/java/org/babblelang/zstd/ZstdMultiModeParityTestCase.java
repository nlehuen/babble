package org.babblelang.zstd;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.script.SimpleScriptContext;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.FileModuleSource;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * 6-mode parity tests for {@code babble-zstd} ({@code BIP060-D10}, {@code BIP060-P7}): verifies
 * identical execution across {@code interpret}, {@code -O0}, {@code -O1}, {@code -O2}, {@code
 * wasm-bare} (zero host imports), and Node.js {@code wasm-js}.
 */
public class ZstdMultiModeParityTestCase {

    private static final Path MODULE_ROOT = Path.of("src/main/babble").toAbsolutePath().normalize();
    private static final Path SELFTEST_SCRIPT = MODULE_ROOT.resolve("zstd/wasm_selftest.ba");

    @Test
    public void fourJvmModesProduceIdenticalSelftestOutput() throws Exception {
        String source = Files.readString(SELFTEST_SCRIPT, StandardCharsets.UTF_8);

        // 1. Interpreter
        String interpOut = runInEngine(source, BabbleScriptEngine.Mode.INTERPRET, 1);
        assertEquals("ZSTD_WASM_SELFTEST_OK\n", interpOut, "interpret mode mismatch");

        // 2..4. Compiled -O0, -O1, -O2
        for (int opt : new int[] {0, 1, 2}) {
            String compOut = runInEngine(source, BabbleScriptEngine.Mode.COMPILE, opt);
            assertEquals("ZSTD_WASM_SELFTEST_OK\n", compOut, "compile -O" + opt + " mode mismatch");
        }
    }

    @Test
    public void wasmBareHasZeroHostImportsAndNodeWasmJsPassesSelftest() throws Exception {
        Path bareWasm = Path.of("target/zstd-core-bare.wasm").toAbsolutePath();
        Path selftestWasm = Path.of("target/zstd-selftest.wasm").toAbsolutePath();
        Path selftestMjs = Path.of("target/zstd-selftest.mjs").toAbsolutePath();

        // When running during `mvn test` (before `package`), wasm outputs may not yet be built;
        // build them if absent so both `mvn test` and `mvn verify` exercise Wasm 3.0 parity.
        if (!Files.exists(bareWasm)) {
            compileWasmDirect(
                    MODULE_ROOT.resolve("zstd/zstd.ba"),
                    bareWasm,
                    org.babblelang.analysis.CompilationTarget.WASM_BARE);
        }
        if (!Files.exists(selftestWasm) || !Files.exists(selftestMjs)) {
            compileWasmDirect(
                    SELFTEST_SCRIPT,
                    selftestWasm,
                    org.babblelang.analysis.CompilationTarget.WASM_JS);
        }

        // Verify zstd-core-bare.wasm has ZERO Wasm imports (section ID 2 absent or count == 0)
        byte[] wasmBytes = Files.readAllBytes(bareWasm);
        assertEquals(
                0,
                countWasmImports(wasmBytes),
                "zstd-core-bare.wasm must contain zero host imports (BIP060-D2)");

        // Execute zstd-selftest.mjs in Node.js (requires Node >= 22)
        Assumptions.assumeTrue(nodeMajorVersion() >= 22, "Node.js >= 22 required for Wasm 3.0");
        List<String> cmd = new ArrayList<>();
        cmd.add("node");
        if (hasExnrefFlag()) {
            cmd.add("--experimental-wasm-exnref");
        }
        if (nodeMajorVersion() < 24) {
            cmd.add("--no-wasm-opt");
        }
        cmd.add(selftestMjs.toString());
        Process p = new ProcessBuilder(cmd).redirectErrorStream(false).start();
        String stdout = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String stderr = new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        int exit = p.waitFor();
        assertEquals(0, exit, "Node wasm-js selftest failed: " + stderr + " stdout=" + stdout);
        assertEquals("ZSTD_WASM_SELFTEST_OK\n", stdout);
    }

    private static String runInEngine(String source, BabbleScriptEngine.Mode mode, int optLevel)
            throws Exception {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, mode);
        engine.put("babble.opt", optLevel);
        engine.put(
                BabbleScriptEngine.MODULE_SOURCE,
                FileModuleSource.rooted(MODULE_ROOT.resolve("zstd")));
        engine.put(javax.script.ScriptEngine.FILENAME, "wasm_selftest.ba");
        StringWriter out = new StringWriter();
        SimpleScriptContext ctx = new SimpleScriptContext();
        ctx.setWriter(out);
        engine.eval(source, ctx);
        return out.toString();
    }

    private static void compileWasmDirect(
            Path entry, Path outWasm, org.babblelang.analysis.CompilationTarget target)
            throws Exception {
        Files.createDirectories(outWasm.getParent());
        org.babblelang.compiler.Babblec.compileWasm(
                entry,
                MODULE_ROOT,
                outWasm,
                target,
                new SimpleScriptContext(),
                2,
                false,
                List.of(),
                null);
    }

    /**
     * Parses a WebAssembly binary module and returns the number of declarations in the Import
     * section (section ID 2). Throws if the binary header is invalid.
     */
    private static int countWasmImports(byte[] wasm) throws IOException {
        assertTrue(wasm.length >= 8, "Wasm binary too short");
        assertEquals(0x00, wasm[0] & 0xFF);
        assertEquals('a', wasm[1] & 0xFF);
        assertEquals('s', wasm[2] & 0xFF);
        assertEquals('m', wasm[3] & 0xFF);
        int pos = 8;
        while (pos < wasm.length) {
            int sectionId = wasm[pos++] & 0xFF;
            int[] sizeAndNext = readLebU32(wasm, pos);
            int size = sizeAndNext[0];
            pos = sizeAndNext[1];
            if (sectionId == 2) {
                return readLebU32(wasm, pos)[0];
            }
            pos += size;
        }
        return 0;
    }

    private static int[] readLebU32(byte[] buf, int pos) {
        int result = 0;
        int shift = 0;
        while (true) {
            int b = buf[pos++] & 0xFF;
            result |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                return new int[] {result, pos};
            }
            shift += 7;
        }
    }

    private static int nodeMajorVersion() {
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

    private static boolean hasExnrefFlag() {
        try {
            Process p =
                    new ProcessBuilder("node", "--experimental-wasm-exnref", "-e", "")
                            .redirectErrorStream(true)
                            .start();
            return p.waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }
}
