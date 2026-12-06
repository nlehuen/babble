package org.babblelang.zstd;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.luben.zstd.Zstd;
import com.github.luben.zstd.ZstdDictTrainer;
import java.io.File;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Verifies the {@code babble-runtime}-only Java facade isolation (no {@code babble-core} on the
 * runtime classpath) and the standalone {@code babble-zstd-cli.jar} CLI flags against {@code
 * zstd-jni} ({@code BIP060-D9}, {@code BIP060-P7}).
 */
public class ZstdJavaFacadeAndCliTestCase {

    @Test
    public void javaFacadeRunsWithBabbleRuntimeOnlyWithoutBabbleCore(@TempDir Path tmp)
            throws Exception {
        Path classesDir = Path.of("target/classes").toAbsolutePath();
        String runtimeJar = locateJarOnClasspath("babble-runtime");
        assertTrue(runtimeJar != null, "Could not locate babble-runtime jar on test classpath");

        // Compile a tiny Java driver that uses ONLY BabbleZstd + babble-runtime
        Path driverSrc = tmp.resolve("RuntimeOnlyDriver.java");
        Files.writeString(
                driverSrc,
                """
                import java.nio.charset.StandardCharsets;
                import java.util.Arrays;
                import org.babblelang.zstd.BabbleZstd;
                import org.babblelang.zstd.ZstdFrameInfo;

                public class RuntimeOnlyDriver {
                    public static void main(String[] args) {
                        try {
                            Class.forName("org.babblelang.engine.BabbleScriptEngine");
                            throw new AssertionError("babble-core must NOT be on runtime classpath!");
                        } catch (ClassNotFoundException expected) {
                            // Good: runtime-only isolation verified.
                        }
                        byte[] input = "babble-runtime-only zstd verification ".repeat(50)
                                .getBytes(StandardCharsets.UTF_8);
                        byte[] compressed = BabbleZstd.compress(input, 5, true, null);
                        ZstdFrameInfo info = BabbleZstd.inspectFrame(compressed);
                        if (!info.isStandard() || !info.hasChecksum()) {
                            throw new AssertionError("Unexpected FrameInfo: " + info);
                        }
                        byte[] restored = BabbleZstd.decompress(compressed);
                        if (!Arrays.equals(input, restored)) {
                            throw new AssertionError("Round-trip mismatch");
                        }
                        System.out.println("RUNTIME_ONLY_OK");
                    }
                }
                """,
                StandardCharsets.UTF_8);

        String cp = classesDir + File.pathSeparator + runtimeJar;
        Process javac =
                new ProcessBuilder("javac", "-cp", cp, driverSrc.toString())
                        .redirectErrorStream(true)
                        .start();
        String javacOut = new String(javac.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, javac.waitFor(), "javac failed: " + javacOut);

        Process java =
                new ProcessBuilder(
                                "java", "-cp", cp + File.pathSeparator + tmp, "RuntimeOnlyDriver")
                        .redirectErrorStream(false)
                        .start();
        String stdout = new String(java.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String stderr = new String(java.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, java.waitFor(), "Runtime-only JVM failed: " + stderr + " stdout=" + stdout);
        assertEquals("RUNTIME_ONLY_OK\n", stdout);
    }

    @Test
    public void standaloneCliJarSupportsFilesPipingDictionariesInspectAndTest(@TempDir Path tmp)
            throws Exception {
        Path cliJar = Path.of("target/babble-zstd-cli.jar").toAbsolutePath();
        assertTrue(Files.exists(cliJar), "Missing packaged CLI jar: " + cliJar);

        // 1. --help
        CliResult help = runCli(cliJar, null, "--help");
        assertEquals(0, help.exitCode, help.stderr);
        assertTrue(help.stdoutText().contains("Usage: babble-zstd"));

        // 2. Stdin -> stdout compress (-9 -C), verify with libzstd, then -d via stdin -> stdout
        byte[] sample =
                "CLI binary piping test with non-ASCII bytes \u00FF\u00FE\u0080 and repetition! "
                        .repeat(200)
                        .getBytes(StandardCharsets.ISO_8859_1);
        CliResult pipeComp = runCli(cliJar, sample, "-9", "-C");
        assertEquals(0, pipeComp.exitCode, pipeComp.stderr);
        assertArrayEquals(sample, Zstd.decompress(pipeComp.stdout, sample.length));

        CliResult pipeDec = runCli(cliJar, pipeComp.stdout, "-d");
        assertEquals(0, pipeDec.exitCode, pipeDec.stderr);
        assertArrayEquals(sample, pipeDec.stdout);

        // 3. File I/O: default .zst, -f overwrite check, -t integrity test, --inspect, -d
        Path inFile = tmp.resolve("data.bin");
        Path zstFile = tmp.resolve("data.bin.zst");
        Path outFile = tmp.resolve("restored.bin");
        Files.write(inFile, sample);

        CliResult fileComp = runCli(cliJar, null, "-5", "-C", inFile.toString());
        assertEquals(0, fileComp.exitCode, fileComp.stderr);
        assertTrue(Files.exists(zstFile));

        // Without -f, overwriting fails with exit 1
        CliResult noForce = runCli(cliJar, null, "-5", inFile.toString());
        assertEquals(1, noForce.exitCode);

        // With -f, overwriting succeeds
        CliResult withForce = runCli(cliJar, null, "-f", "-l", "7", "-C", inFile.toString());
        assertEquals(0, withForce.exitCode, withForce.stderr);

        // --inspect
        CliResult inspect = runCli(cliJar, null, "--inspect", zstFile.toString());
        assertEquals(0, inspect.exitCode, inspect.stderr);
        assertTrue(inspect.stdoutText().contains("kind=STANDARD"));
        assertTrue(inspect.stdoutText().contains("hasChecksum=true"));

        // -t integrity test (valid -> 0, corrupted -> 1)
        CliResult testOk = runCli(cliJar, null, "-t", zstFile.toString());
        assertEquals(0, testOk.exitCode, testOk.stderr);

        Path corruptFile = tmp.resolve("corrupt.zst");
        byte[] bad = Files.readAllBytes(zstFile);
        bad[bad.length - 1] ^= 1;
        Files.write(corruptFile, bad);
        CliResult testBad = runCli(cliJar, null, "-t", corruptFile.toString());
        assertEquals(1, testBad.exitCode);
        assertTrue(testBad.stderr.contains("CHECKSUM_MISMATCH"));

        // -d -o <outFile>
        CliResult fileDec =
                runCli(cliJar, null, "-d", "-o", outFile.toString(), zstFile.toString());
        assertEquals(0, fileDec.exitCode, fileDec.stderr);
        assertArrayEquals(sample, Files.readAllBytes(outFile));

        // 4. Dictionary (-D <file>) with ZstdDictTrainer formatted dict
        ZstdDictTrainer trainer = new ZstdDictTrainer(64 * 1024, 4096);
        for (int i = 0; i < 40; i++) {
            trainer.addSample(
                    ("dict sample entry number " + i + " common prefix payload")
                            .getBytes(StandardCharsets.UTF_8));
        }
        Path dictFile = tmp.resolve("trained.dict");
        Files.write(dictFile, trainer.trainSamples());
        Path dictZst = tmp.resolve("withdict.zst");

        CliResult dictComp =
                runCli(
                        cliJar,
                        null,
                        "-D",
                        dictFile.toString(),
                        "-C",
                        "-o",
                        dictZst.toString(),
                        inFile.toString());
        assertEquals(0, dictComp.exitCode, dictComp.stderr);

        CliResult dictDec =
                runCli(cliJar, null, "-d", "-c", "-D", dictFile.toString(), dictZst.toString());
        assertEquals(0, dictDec.exitCode, dictDec.stderr);
        assertArrayEquals(sample, dictDec.stdout);
    }

    private record CliResult(int exitCode, byte[] stdout, String stderr) {
        String stdoutText() {
            return new String(stdout, StandardCharsets.UTF_8);
        }
    }

    private static CliResult runCli(Path cliJar, byte[] stdin, String... args) throws Exception {
        List<String> cmd = new ArrayList<>();
        cmd.add("java");
        cmd.add("-jar");
        cmd.add(cliJar.toString());
        cmd.addAll(List.of(args));
        Process p = new ProcessBuilder(cmd).redirectErrorStream(false).start();
        if (stdin != null) {
            try (OutputStream os = p.getOutputStream()) {
                os.write(stdin);
            }
        } else {
            p.getOutputStream().close();
        }
        byte[] out = p.getInputStream().readAllBytes();
        String err = new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        int code = p.waitFor();
        return new CliResult(code, out, err);
    }

    private static String locateJarOnClasspath(String artifactPrefix) {
        String cp = System.getProperty("java.class.path", "");
        for (String entry : cp.split(File.pathSeparator)) {
            if (entry.contains(artifactPrefix) && entry.endsWith(".jar")) {
                return entry;
            }
        }
        return null;
    }
}
