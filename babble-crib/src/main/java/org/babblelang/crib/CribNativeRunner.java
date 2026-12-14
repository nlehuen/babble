package org.babblelang.crib;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.script.SimpleScriptContext;
import org.babblelang.backend.nativecpp.CosmoToolchain;
import org.babblelang.backend.nativecpp.CppProgramLinker;
import org.babblelang.backend.nativecpp.NativeAotCompiler;
import org.babblelang.backend.nativecpp.NativeCompileOptions;
import org.babblelang.batest.BatestFile;
import org.babblelang.batest.BatestRunner;
import org.babblelang.batest.IrAssertionChecker;
import org.babblelang.common.BabbleFrame;
import org.babblelang.ir.IrSnapshot;
import org.babblelang.ir.IrTier;

/**
 * Compiles and executes {@code .batest.md} trials on the Native C++17 backend ({@code native-O1},
 * {@code native-O2}) inside {@code -crib} with subprocess timeout enforcement and {@code ```cpp} IR
 * checking ({@code BIP041}, {@code BIP050-I3}).
 */
final class CribNativeRunner {
    private static final Pattern FRAME_LINE =
            Pattern.compile("^    at (.+) \\(([^:()]+)(?::(\\d+))?\\)( \\[inlined\\])?$");

    private CribNativeRunner() {}

    static CribEvaluator.ModeExecution execute(
            BatestFile file,
            BatestFile.BatestCase testCase,
            CribMode mode,
            CribProtocol.TrialRequest req,
            long startNanos) {
        if (testCase.session()) {
            long ms = CribEvaluator.nanosToMs(System.nanoTime() - startNanos);
            return new CribEvaluator.ModeExecution(
                    new CribProtocol.ModeVerdict(
                            CribProtocol.STATUS_SKIPPED_NON_PORTABLE,
                            null,
                            "",
                            "",
                            null,
                            null,
                            List.of(),
                            null,
                            ms),
                    null);
        }

        try {
            Map<String, String> effectiveModules = new LinkedHashMap<>(file.modules());
            effectiveModules.putAll(testCase.caseModules());
            String source =
                    file.preamble().isEmpty()
                            ? testCase.code()
                            : file.preamble() + "\n" + testCase.code();

            SimpleScriptContext ctx = new SimpleScriptContext();
            StringWriter errSw = new StringWriter();
            ctx.setErrorWriter(new PrintWriter(errSw));
            boolean needsDebug =
                    !testCase.stacktraceExpectations().isEmpty()
                            || testCase.expectedDiagnostic() != null;
            NativeCompileOptions options =
                    new NativeCompileOptions(
                            false,
                            needsDebug,
                            true,
                            mode.optLevel(),
                            "host",
                            "baseline",
                            "rc",
                            null,
                            null);

            CppProgramLinker.LinkResult linked;
            try {
                linked =
                        NativeAotCompiler.compileInMemory(
                                source, "case.ba", effectiveModules, ctx, options);
            } catch (Throwable t) {
                List<String> warnings = BatestRunner.extractNormalizedWarnings(errSw.toString());
                BatestRunner.CaseOutcome outcome = BatestRunner.classifyFailure(t, warnings, "");
                return new CribEvaluator.ModeExecution(
                        CribEvaluator.toModeVerdict(testCase, outcome, List.of(), startNanos),
                        null);
            }

            if (!linked.ok()) {
                boolean expectsCpp =
                        testCase.irExpectations().stream().anyMatch(e -> e.tier() == IrTier.CPP);
                long ms = CribEvaluator.nanosToMs(System.nanoTime() - startNanos);
                if (expectsCpp) {
                    String err =
                            "Case declares cpp expectations but failed Native portability: "
                                    + linked.errors();
                    return new CribEvaluator.ModeExecution(
                            new CribProtocol.ModeVerdict(
                                    CribProtocol.STATUS_FAIL,
                                    null,
                                    "",
                                    "",
                                    err,
                                    err,
                                    List.of(),
                                    null,
                                    ms),
                            null);
                }
                return new CribEvaluator.ModeExecution(
                        new CribProtocol.ModeVerdict(
                                CribProtocol.STATUS_SKIPPED_NON_PORTABLE,
                                null,
                                "",
                                "",
                                null,
                                null,
                                List.of(),
                                null,
                                ms),
                        null);
            }

            List<String> warnings = BatestRunner.extractNormalizedWarnings(errSw.toString());
            Path tmpExe = Files.createTempFile("babble-crib-native-", ".bin");
            try {
                CosmoToolchain.compileToExecutable(
                        linked.model().fullTranslationUnit(), tmpExe, options);
                ProcessBuilder pb = new ProcessBuilder(tmpExe.toAbsolutePath().toString());
                pb.environment().put("BABBLE_STACK_KB", "1024");
                Process proc = pb.start();
                StringBuilder outBuf = new StringBuilder();
                StringBuilder errBuf = new StringBuilder();
                Thread tOut =
                        Thread.ofVirtual()
                                .start(() -> {
                                    try (InputStream outIn = proc.getInputStream()) {
                                        outBuf.append(
                                                new String(
                                                        outIn.readAllBytes(),
                                                        StandardCharsets.UTF_8));
                                    } catch (IOException ignored) {
                                        // Best-effort pipe drain on early process exit.
                                    }
                                });
                Thread tErr =
                        Thread.ofVirtual()
                                .start(() -> {
                                    try (InputStream errIn = proc.getErrorStream()) {
                                        errBuf.append(
                                                new String(
                                                        errIn.readAllBytes(),
                                                        StandardCharsets.UTF_8));
                                    } catch (IOException ignored) {
                                        // Best-effort pipe drain on early process exit.
                                    }
                                });
                boolean finished = proc.waitFor(req.timeoutMs(), TimeUnit.MILLISECONDS);
                if (!finished) {
                    proc.destroyForcibly();
                    proc.waitFor(250, TimeUnit.MILLISECONDS);
                    tOut.join(250);
                    tErr.join(250);
                    long ms = CribEvaluator.nanosToMs(System.nanoTime() - startNanos);
                    return new CribEvaluator.ModeExecution(
                            new CribProtocol.ModeVerdict(
                                    CribProtocol.STATUS_TIMEOUT,
                                    null,
                                    "",
                                    "",
                                    "Timed out after " + req.timeoutMs() + "ms",
                                    null,
                                    List.of(),
                                    null,
                                    ms),
                            null);
                }
                tOut.join(1000);
                tErr.join(1000);
                String rawOut = outBuf.toString();
                String rawErr = errBuf.toString();
                BatestRunner.CaseOutcome outcome =
                        parseNativeOutcome(proc.exitValue(), rawOut, rawErr, warnings);
                List<String> irErrors = new ArrayList<>();
                String behavioralErr =
                        BatestRunner.evaluateBehavioral(testCase, outcome, BatestFile.Backend.WASM);
                if (behavioralErr == null && req.checkIr()) {
                    List<BatestFile.IrExpectation> cppExps =
                            testCase.irExpectations().stream()
                                    .filter(e -> e.tier() == IrTier.CPP)
                                    .toList();
                    if (!cppExps.isEmpty()) {
                        IrSnapshot cppSnap =
                                new IrSnapshot(
                                        IrTier.CPP,
                                        null,
                                        "case.cpp",
                                        mode.optLevel(),
                                        IrSnapshot.STAGE_FINAL,
                                        linked.model());
                        for (IrAssertionChecker.IrMismatch m :
                                IrAssertionChecker.checkAll(
                                        cppExps, List.of(cppSnap), mode.optLevel(), 0)) {
                            irErrors.add(m.message());
                        }
                    }
                }
                return new CribEvaluator.ModeExecution(
                        CribEvaluator.toModeVerdict(testCase, outcome, irErrors, startNanos), null);
            } finally {
                Files.deleteIfExists(tmpExe);
            }
        } catch (OutOfMemoryError oom) {
            long ms = CribEvaluator.nanosToMs(System.nanoTime() - startNanos);
            return new CribEvaluator.ModeExecution(
                    new CribProtocol.ModeVerdict(
                            CribProtocol.STATUS_INTERNAL_CRASH,
                            BatestRunner.Kind.INTERNAL_CRASH.name(),
                            "",
                            "",
                            null,
                            "INTERNAL_CRASH",
                            List.of(),
                            CribEvaluator.stackTrace(oom),
                            ms),
                    "OutOfMemoryError during Native compilation");
        } catch (Throwable t) {
            long ms = CribEvaluator.nanosToMs(System.nanoTime() - startNanos);
            return new CribEvaluator.ModeExecution(
                    new CribProtocol.ModeVerdict(
                            CribProtocol.STATUS_INTERNAL_CRASH,
                            BatestRunner.Kind.INTERNAL_CRASH.name(),
                            "",
                            "",
                            null,
                            "INTERNAL_CRASH",
                            List.of(),
                            CribEvaluator.stackTrace(t),
                            ms),
                    null);
        }
    }

    private static BatestRunner.CaseOutcome parseNativeOutcome(
            int exitCode, String rawStdout, String rawStderr, List<String> compileWarnings) {
        String normOut = BatestRunner.normalizeStdout(rawStdout);
        String cleanStderr = rawStderr.replace("\r\n", "\n").replace('\r', '\n').stripTrailing();
        if (exitCode == 0) {
            List<String> errs = new ArrayList<>(compileWarnings);
            if (!cleanStderr.isBlank()) {
                errs.add(cleanStderr.strip());
            }
            return new BatestRunner.CaseOutcome(
                    BatestRunner.Kind.OK,
                    normOut,
                    normOut,
                    String.join("\n", errs),
                    null,
                    null,
                    "",
                    List.of());
        }
        String[] lines = cleanStderr.split("\n", -1);
        String errorMsg = "Uncaught exception";
        List<BabbleFrame> frames = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (i == 0 && line.startsWith("Error: ")) {
                errorMsg = line.substring("Error: ".length());
                continue;
            }
            Matcher fm = FRAME_LINE.matcher(line);
            if (fm.matches()) {
                frames.add(
                        new BabbleFrame(
                                fm.group(2),
                                fm.group(1),
                                fm.group(3) != null ? Integer.parseInt(fm.group(3)) : 0,
                                fm.group(4) != null));
            }
        }
        String normMsg =
                BatestRunner.normalizeMessage(errorMsg.replaceAll("mem:case\\.ba#[^, )]+", "T#"));
        return new BatestRunner.CaseOutcome(
                BatestRunner.Kind.USER_ERROR,
                normMsg,
                normOut,
                String.join("\n", compileWarnings),
                normMsg,
                null,
                "",
                List.copyOf(frames));
    }
}
