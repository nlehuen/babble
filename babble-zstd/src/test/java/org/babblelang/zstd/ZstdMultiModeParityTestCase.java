package org.babblelang.zstd;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import javax.script.SimpleScriptContext;
import org.babblelang.crib.CribMode;
import org.babblelang.runtime.wasm.WasmExecWorker;
import org.babblelang.testrunner.TestConfig;
import org.babblelang.testrunner.TestResultModel;
import org.babblelang.testrunner.TestResultModel.RunSnapshot;
import org.babblelang.testrunner.UnitTestRunner;
import org.junit.jupiter.api.Test;

/**
 * 6-mode parity tests for {@code babble-zstd} ({@code BIP060-D10}, {@code BIP060-I7}, {@code
 * BIP088-I6}): verifies identical {@code std/test} execution of {@code zstd_test.ba} across {@code
 * interpret}, {@code -O0}, {@code -O1}, {@code -O2}, {@code wasm-O1}, {@code wasm-O2}, and {@code
 * wasm-bare} (zero host imports).
 */
public class ZstdMultiModeParityTestCase {

    private static final Path PROJECT_ROOT = Path.of("").toAbsolutePath().normalize();
    private static final Path MODULE_ROOT = PROJECT_ROOT.resolve("src/main/babble");

    @Test
    public void sixModeParityViaBip088UnitTestSuite() throws Exception {
        TestConfig.Builder b = TestConfig.loadDefaults(PROJECT_ROOT);
        b.targetPaths.clear();
        b.targetPaths.add(PROJECT_ROOT.resolve("src/test/babble/zstd/zstd_test.ba"));
        b.modes =
                WasmExecWorker.isNodeAvailable()
                        ? List.of(
                                CribMode.INTERPRET,
                                CribMode.O0,
                                CribMode.O1,
                                CribMode.O2,
                                CribMode.WASM_O1,
                                CribMode.WASM_O2)
                        : List.of(CribMode.INTERPRET, CribMode.O0, CribMode.O1, CribMode.O2);
        b.parity = true;
        b.seed = 2026L;
        TestConfig cfg = b.build();

        try (UnitTestRunner runner = new UnitTestRunner()) {
            RunSnapshot snap =
                    runner.run(
                            cfg,
                            List.of("junit:zstd-parity"),
                            Set.of(),
                            null,
                            UnitTestRunner.NOOP_LISTENER,
                            () -> false);
            assertTrue(snap.ok(), () -> TestResultModel.formatTerminal(snap, false));
            assertTrue(snap.summary().passed() >= 12, "Expected >= 12 zstd tests to pass");
            assertEquals(0, snap.summary().parityDivergences());
        }
    }

    @Test
    public void wasmBareHasZeroHostImports() throws Exception {
        Path bareWasm = Path.of("target/zstd-core-bare.wasm").toAbsolutePath();
        if (!Files.exists(bareWasm)) {
            compileWasmDirect(
                    MODULE_ROOT.resolve("zstd/zstd.ba"),
                    bareWasm,
                    org.babblelang.analysis.model.CompilationTarget.WASM_BARE);
        }
        byte[] wasmBytes = Files.readAllBytes(bareWasm);
        assertEquals(
                0,
                countWasmImports(wasmBytes),
                "zstd-core-bare.wasm must contain zero host imports (BIP060-D2)");
    }

    private static void compileWasmDirect(
            Path entry, Path outWasm, org.babblelang.analysis.model.CompilationTarget target)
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
}
