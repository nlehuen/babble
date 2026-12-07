package org.babblelang.zstd;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.luben.zstd.Zstd;
import com.github.luben.zstd.ZstdDictTrainer;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Verifies the {@code babble-runtime}-only Java facade isolation (no {@code babble-core} on the
 * runtime classpath), full Java facade overloads, and the standalone {@code babble-zstd-cli.jar}
 * CLI flags against {@code zstd-jni} ({@code BIP060-D9}, {@code BIP060-I7}).
 */
public class ZstdJavaFacadeAndCliTestCase {

    private static String cliJacocoAgentArg;

    @BeforeAll
    static void detectJacocoAgent() throws Exception {
        for (String arg : ManagementFactory.getRuntimeMXBean().getInputArguments()) {
            if (arg.startsWith("-javaagent:") && arg.contains("jacoco")) {
                int eq = arg.indexOf('=');
                String agentJar =
                        eq >= 0
                                ? arg.substring("-javaagent:".length(), eq)
                                : arg.substring("-javaagent:".length());
                Path cliExec = Path.of("target/jacoco-cli.exec").toAbsolutePath();
                Files.deleteIfExists(cliExec);
                cliJacocoAgentArg =
                        "-javaagent:"
                                + agentJar
                                + "=destfile="
                                + cliExec
                                + ",append=true,includes=org.babblelang.zstd.*:babble.zstd.*";
                break;
            }
        }
    }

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
    public void javaFacadeOverloadsStreamingAndExceptionsWorkCorrectly() {
        byte[] payload =
                "Java facade overload and slice coverage payload! "
                        .repeat(40)
                        .getBytes(StandardCharsets.UTF_8);

        // One-shot convenience overloads
        byte[] compDefault = BabbleZstd.compress(payload);
        assertArrayEquals(payload, BabbleZstd.decompress(compDefault));
        byte[] compLevel = BabbleZstd.compress(payload, 7);
        assertArrayEquals(payload, BabbleZstd.decompress(compLevel));

        // Slice overloads with non-zero offsets and padding
        byte[] paddedIn = new byte[payload.length + 17];
        System.arraycopy(payload, 0, paddedIn, 7, payload.length);
        byte[] compSlice = BabbleZstd.compressSlice(paddedIn, 7, payload.length, 4, true, null);
        byte[] paddedComp = new byte[compSlice.length + 11];
        System.arraycopy(compSlice, 0, paddedComp, 5, compSlice.length);
        byte[] decSlice =
                BabbleZstd.decompressSlice(
                        paddedComp,
                        5,
                        compSlice.length,
                        null,
                        BabbleZstd.DEFAULT_MAX_OUTPUT_SIZE,
                        BabbleZstd.DEFAULT_MAX_WINDOW_SIZE);
        assertArrayEquals(payload, decSlice);

        // Skippable frame default variant overload + inspectFrame
        byte[] skippable =
                BabbleZstd.writeSkippableFrame("skip-meta".getBytes(StandardCharsets.UTF_8));
        ZstdFrameInfo skipInfo = BabbleZstd.inspectFrame(skippable);
        assertTrue(skipInfo.isSkippable());
        assertFalse(skipInfo.isStandard());
        assertEquals(9L, skipInfo.skippableSize());

        // Strategy mapping across tiers
        assertEquals("FAST", BabbleZstd.strategyForLevel(1));
        assertEquals("DFAST", BabbleZstd.strategyForLevel(3));
        assertEquals("GREEDY", BabbleZstd.strategyForLevel(6));
        assertEquals("LAZY", BabbleZstd.strategyForLevel(12));
        assertEquals("LAZY2", BabbleZstd.strategyForLevel(19));

        // Streaming encoder: default newEncoder(), flushStep(), reset()
        ZstdEncoder enc = BabbleZstd.newEncoder();
        byte[] dst = new byte[64];
        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        int inPos = 0;
        while (inPos < payload.length) {
            ZstdStepResult r = enc.step(payload, inPos, payload.length - inPos, dst, 0, dst.length);
            if (r.produced() > 0) {
                encoded.write(dst, 0, r.produced());
            }
            inPos += r.consumed();
        }
        while (true) {
            ZstdStepResult r = enc.flushStep(dst, 0, dst.length);
            if (r.produced() > 0) {
                encoded.write(dst, 0, r.produced());
            }
            if (r.done()) {
                break;
            }
        }
        while (true) {
            ZstdStepResult r = enc.finishStep(dst, 0, dst.length);
            if (r.produced() > 0) {
                encoded.write(dst, 0, r.produced());
            }
            if (r.done()) {
                break;
            }
        }
        byte[] streamedFrame = encoded.toByteArray();
        ZstdFrameInfo streamInfo = BabbleZstd.inspectFrame(streamedFrame);
        assertTrue(streamInfo.isStandard());
        assertNull(streamInfo.contentSize());

        // Decoder feed(byte[]) convenience overload
        ZstdDecoder dec = BabbleZstd.newDecoder();
        ByteArrayOutputStream decoded = new ByteArrayOutputStream();
        decoded.writeBytes(dec.feed(streamedFrame));
        decoded.writeBytes(dec.finish());
        assertArrayEquals(payload, decoded.toByteArray());

        // Encoder reset() without arguments
        enc.reset();
        assertEquals(0L, enc.bytesRead());
        byte[] second = enc.write("second frame".getBytes(StandardCharsets.UTF_8));
        byte[] secondTail = enc.finish();
        ByteArrayOutputStream secondFrame = new ByteArrayOutputStream();
        secondFrame.writeBytes(second);
        secondFrame.writeBytes(secondTail);
        assertArrayEquals(
                "second frame".getBytes(StandardCharsets.UTF_8),
                BabbleZstd.decompress(secondFrame.toByteArray()));

        // ZstdException constructors, null-kind fallback, and offset()
        ZstdException ex1 = new ZstdException("TRUNCATED", "short input", 12);
        assertEquals("TRUNCATED", ex1.kind());
        assertEquals(12, ex1.offset());
        ZstdException exNullKind = new ZstdException(null, "fallback", -1);
        assertEquals("CORRUPTION", exNullKind.kind());
        assertEquals(-1, exNullKind.offset());
        ZstdException exNullCause =
                new ZstdException(null, "fallback2", 4, new RuntimeException("boom"));
        assertEquals("CORRUPTION", exNullCause.kind());
        assertEquals(4, exNullCause.offset());

        ZstdException badMagic =
                assertThrows(
                        ZstdException.class, () -> BabbleZstd.decompress(new byte[] {1, 2, 3, 4}));
        assertEquals("CORRUPTION", badMagic.kind());
        assertEquals(-1, badMagic.offset());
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

        // 2. Stdin -> stdout compress (-9 -C) with explicit "-", verify with libzstd, then -d
        byte[] sample =
                "CLI binary piping test with non-ASCII bytes \u00FF\u00FE\u0080 and repetition! "
                        .repeat(200)
                        .getBytes(StandardCharsets.ISO_8859_1);
        CliResult pipeComp = runCli(cliJar, sample, "-9", "-C", "-");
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

        // --inspect (file, stdin, skippable frame, streaming frame without content size)
        CliResult inspect = runCli(cliJar, null, "--inspect", zstFile.toString());
        assertEquals(0, inspect.exitCode, inspect.stderr);
        assertTrue(inspect.stdoutText().contains("kind=STANDARD"));
        assertTrue(inspect.stdoutText().contains("hasChecksum=true"));

        CliResult inspectStdin = runCli(cliJar, pipeComp.stdout, "--inspect", "-");
        assertEquals(0, inspectStdin.exitCode, inspectStdin.stderr);
        assertTrue(inspectStdin.stdoutText().contains("kind=STANDARD"));
        assertTrue(inspectStdin.stdoutText().contains("contentSize=unknown"));

        byte[] skipBytes = BabbleZstd.writeSkippableFrame("meta".getBytes(StandardCharsets.UTF_8));
        CliResult inspectSkip = runCli(cliJar, skipBytes, "--inspect");
        assertEquals(0, inspectSkip.exitCode, inspectSkip.stderr);
        assertTrue(inspectSkip.stdoutText().contains("kind=SKIPPABLE"));
        assertTrue(inspectSkip.stdoutText().contains("skippableSize=4"));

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

        // -d -o <outFile> and -d default output name inference (.zst stripped, and non-.zst error)
        CliResult fileDec =
                runCli(cliJar, null, "-d", "-o", outFile.toString(), zstFile.toString());
        assertEquals(0, fileDec.exitCode, fileDec.stderr);
        assertArrayEquals(sample, Files.readAllBytes(outFile));

        Path autoZst = tmp.resolve("auto_out.bin.zst");
        Path autoOut = tmp.resolve("auto_out.bin");
        Files.copy(zstFile, autoZst);
        CliResult autoDec = runCli(cliJar, null, "-d", autoZst.toString());
        assertEquals(0, autoDec.exitCode, autoDec.stderr);
        assertArrayEquals(sample, Files.readAllBytes(autoOut));

        Path noExt = tmp.resolve("rawframe");
        Files.copy(zstFile, noExt);
        CliResult badInfer = runCli(cliJar, null, "-d", noExt.toString());
        assertEquals(1, badInfer.exitCode);
        assertTrue(badInfer.stderr.contains("cannot infer output name"));

        // 4. Multi-block (> 128 KiB) CLI streaming compression & decompression
        byte[] largeSample = new byte[180_000];
        for (int i = 0; i < largeSample.length; i++) {
            largeSample[i] = (byte) ((i * 7 + (i >>> 6)) & 0xFF);
        }
        CliResult largeComp = runCli(cliJar, largeSample, "-1", "-C");
        assertEquals(0, largeComp.exitCode, largeComp.stderr);
        CliResult largeDec = runCli(cliJar, largeComp.stdout, "-d");
        assertEquals(0, largeDec.exitCode, largeDec.stderr);
        assertArrayEquals(largeSample, largeDec.stdout);

        // 5. Dictionary (-D <file>) with ZstdDictTrainer formatted dict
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

        // 6. Long flag aliases (-h, --check, --force, --decompress, --stdout, --test)
        CliResult shortHelp = runCli(cliJar, null, "-h");
        assertEquals(0, shortHelp.exitCode, shortHelp.stderr);
        assertTrue(shortHelp.stdoutText().contains("Usage: babble-zstd"));

        Path longZst = tmp.resolve("long_flags.bin.zst");
        CliResult longComp =
                runCli(
                        cliJar,
                        null,
                        "--force",
                        "--check",
                        "-o",
                        longZst.toString(),
                        inFile.toString());
        assertEquals(0, longComp.exitCode, longComp.stderr);

        CliResult longTest = runCli(cliJar, null, "--test", "--stdout", longZst.toString());
        assertEquals(0, longTest.exitCode, longTest.stderr);

        CliResult longDec = runCli(cliJar, null, "--decompress", "--stdout", longZst.toString());
        assertEquals(0, longDec.exitCode, longDec.stderr);
        assertArrayEquals(sample, longDec.stdout);

        // 7. CLI argument validation, edge filenames, empty-stdin inspect, & I/O error paths
        assertEquals(1, runCli(cliJar, null, "-l").exitCode);
        assertEquals(1, runCli(cliJar, null, "-D").exitCode);
        assertEquals(1, runCli(cliJar, null, "-o").exitCode);
        assertEquals(1, runCli(cliJar, null, "--bogus-option").exitCode);
        assertEquals(1, runCli(cliJar, null, "-a").exitCode);
        assertEquals(1, runCli(cliJar, null, "-l", "notanint").exitCode);
        assertEquals(1, runCli(cliJar, null, "-l", "").exitCode);
        assertEquals(1, runCli(cliJar, new byte[0], "--inspect").exitCode);
        Path shortDotZst = tmp.resolve(".zst");
        Files.copy(zstFile, shortDotZst);
        assertEquals(1, runCli(cliJar, null, "-d", shortDotZst.toString()).exitCode);
        CliResult missingFile = runCli(cliJar, null, tmp.resolve("does_not_exist.bin").toString());
        assertEquals(1, missingFile.exitCode);
        assertTrue(missingFile.stderr.contains("I/O Error"));
    }

    private record CliResult(int exitCode, byte[] stdout, String stderr) {
        String stdoutText() {
            return new String(stdout, StandardCharsets.UTF_8);
        }
    }

    private static CliResult runCli(Path cliJar, byte[] stdin, String... args) throws Exception {
        List<String> cmd = new ArrayList<>();
        cmd.add("java");
        if (cliJacocoAgentArg != null) {
            cmd.add(cliJacocoAgentArg);
        }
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
