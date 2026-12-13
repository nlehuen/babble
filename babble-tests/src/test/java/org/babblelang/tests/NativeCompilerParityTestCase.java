package org.babblelang.tests;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.babblelang.Main;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * End-to-end JVM vs. Native ({@code BIP050-I2}) dogfood parity suite: verifies {@code
 * examples/raytracer/selftest.ba}, byte-for-byte PPM output across all four {@code
 * examples/raytracer/raytracer_ppm.ba} mini scenes, and {@code babble-zstd}'s RFC 8878 {@code
 * wasm_selftest.ba}.
 */
public class NativeCompilerParityTestCase {

    private record ProcOutcome(int exitCode, String stdout, String stderr) {}

    private static void assumePrimaryCompileLeg() {
        String mode = System.getProperty("babble.mode", "compile");
        String opt = System.getProperty("babble.opt", "1");
        Assumptions.assumeTrue(
                "compile".equals(mode) && "1".equals(opt),
                "Run heavy native AOT parity suite once on the primary compile (-O1) Surefire leg");
    }

    private static void compileNativeBinary(Path entryBa, Path outBin) throws Exception {
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        int status =
                Main.run(
                        new String[] {
                            "-compile",
                            "-O2",
                            "-target",
                            "native",
                            "-arch",
                            "host",
                            entryBa.toString(),
                            "-o",
                            outBin.toString()
                        },
                        new BufferedReader(new StringReader("")),
                        new PrintWriter(out),
                        new PrintWriter(err),
                        false);
        Assertions.assertEquals(
                0, status, () -> "Native compile failed for " + entryBa + ":\n" + err);
    }

    private static ProcOutcome runNativeBinary(Path bin, String... args) throws Exception {
        List<String> cmd = new ArrayList<>(args.length + 1);
        cmd.add(bin.toAbsolutePath().toString());
        cmd.addAll(List.of(args));
        Process p = new ProcessBuilder(cmd).start();
        String stdout;
        String stderr;
        try (InputStream out = p.getInputStream();
                InputStream err = p.getErrorStream()) {
            stdout = new String(out.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
            stderr = new String(err.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        }
        return new ProcOutcome(p.waitFor(), stdout, stderr);
    }

    @Test
    public void unifiedRayTracerSelftestAndMiniScenesMatchJvmAndNativeByteForByte(@TempDir Path dir)
            throws Exception {
        assumePrimaryCompileLeg();
        Path rtRoot = RepoPaths.resolve("examples/raytracer").toAbsolutePath().normalize();

        // 1. Pure-Babble raytracer self-verification suite (selftest.ba)
        Path selftestBin = dir.resolve("raytracer_selftest");
        compileNativeBinary(rtRoot.resolve("selftest.ba"), selftestBin);
        ProcOutcome stRun = runNativeBinary(selftestBin);
        Assertions.assertEquals(
                0, stRun.exitCode(), () -> "Native raytracer selftest failed:\n" + stRun.stderr());

        // 2. Compile raytracer_ppm.ba once to native and verify byte-for-byte PPM parity against
        // JVM across cover, triceratops, cornell-box & sdf-cube
        Path ppmEntry = rtRoot.resolve("raytracer_ppm.ba");
        Path ppmBin = dir.resolve("raytracer_ppm");
        compileNativeBinary(ppmEntry, ppmBin);

        String[][] cases = {
            {"cover", "16", "2", "6", "2", "P3\n16 9\n255\n"},
            {"triceratops", "16", "4", "4", "1", "P3\n16 16\n255\n"},
            {"cornell-box", "16", "4", "6", "1", "P3\n16 16\n255\n"},
            {"sdf-cube", "16", "2", "6", "1", "P3\n16 9\n255\n"}
        };
        for (String[] c : cases) {
            String scene = c[0];
            String w = c[1];
            String spp = c[2];
            String depth = c[3];
            String grid = c[4];
            String expectedHeader = c[5];

            StringWriter jvmOut = new StringWriter();
            StringWriter jvmErr = new StringWriter();
            int jvmStatus =
                    Main.run(
                            new String[] {ppmEntry.toString(), scene, w, spp, depth, grid},
                            new BufferedReader(new StringReader("")),
                            new PrintWriter(jvmOut),
                            new PrintWriter(jvmErr),
                            false);
            Assertions.assertEquals(
                    0, jvmStatus, () -> "JVM " + scene + " mini render failed: " + jvmErr);

            ProcOutcome natRun = runNativeBinary(ppmBin, scene, w, spp, depth, grid);
            Assertions.assertEquals(
                    0,
                    natRun.exitCode(),
                    () -> "Native " + scene + " mini render failed: " + natRun.stderr());
            Assertions.assertTrue(
                    natRun.stdout().startsWith(expectedHeader),
                    () -> "Expected PPM header for " + scene + ": " + expectedHeader);
            Assertions.assertEquals(
                    jvmOut.toString().replace("\r\n", "\n"),
                    natRun.stdout(),
                    () -> "JVM and Native PPM output diverged on scene '" + scene + "'");
        }
    }

    @Test
    public void zstdRfc8878SelftestPassesNatively(@TempDir Path dir) throws Exception {
        assumePrimaryCompileLeg();
        Path zstdEntry =
                RepoPaths.resolve("babble-zstd/src/main/babble/zstd/wasm_selftest.ba")
                        .toAbsolutePath()
                        .normalize();
        Path zstdBin = dir.resolve("zstd_selftest");
        compileNativeBinary(zstdEntry, zstdBin);
        ProcOutcome run = runNativeBinary(zstdBin);
        Assertions.assertEquals(
                0, run.exitCode(), () -> "Native zstd selftest failed:\n" + run.stderr());
        Assertions.assertEquals("ZSTD_WASM_SELFTEST_OK\n", run.stdout());
    }
}
