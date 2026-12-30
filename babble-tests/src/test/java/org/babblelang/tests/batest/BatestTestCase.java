package org.babblelang.tests.batest;

import com.fasterxml.jackson.jr.ob.JSON;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import org.babblelang.batest.BatestBlockParsers;
import org.babblelang.batest.BatestEngine;
import org.babblelang.batest.BatestFile;
import org.babblelang.batest.BatestFilter;
import org.babblelang.batest.BatestOutcomeWriter;
import org.babblelang.batest.BatestParser;
import org.babblelang.batest.BatestRunner;
import org.babblelang.batest.BatestShard;
import org.babblelang.batest.HirEquivalenceChecker;
import org.babblelang.batest.IrAssertionChecker;
import org.babblelang.compiler.BabbleCompiler;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DynamicContainer;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.opentest4j.AssertionFailedError;

/**
 * Discovers and executes all <code>babble-tests/src/test/batest/**&#47;*.batest</code> (v1, {@code
 * BIP009}) and <code>babble-tests/src/test/batest/**&#47;*.batest.md</code> (v2, {@code BIP029})
 * specification files in JUnit 5. Automatically runs in {@code interpret}, {@code compile -O1}, and
 * {@code compile -O0} Surefire executions.
 */
public class BatestTestCase {
    public static final Path BATEST_ROOT =
            org.babblelang.tests.RepoPaths.resolve("babble-tests/src/test/batest");

    private static final BatestIrUpdater IR_UPDATER = new BatestIrUpdater();

    @TestFactory
    public Stream<DynamicNode> batestSuite() throws IOException {
        String filterRaw = System.getProperty("batest.filter");
        BatestFilter filter = BatestFilter.parse(filterRaw);
        BatestShard shard = BatestShard.parse(System.getProperty("batest.shard"));
        String recordDir = System.getProperty("batest.record");

        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        String mode = engine.getMode().name().toLowerCase(Locale.ROOT);
        if ("compile".equals(mode)) {
            String opt = System.getProperty("babble.opt");
            if ("0".equals(opt)) {
                mode = "compile-O0";
            } else if ("2".equals(opt)) {
                mode = "compile-O2";
            }
        }
        BatestEngine batestEngine =
                BatestEngine.forJvm(
                        engine.getMode() == BabbleScriptEngine.Mode.INTERPRET,
                        BabbleCompiler.resolveOptLevel(engine));
        BatestOutcomeWriter recordFile = BatestOutcomeWriter.open(recordDir, mode);

        if (!Files.isDirectory(BATEST_ROOT)) {
            if (filter.isActive()) {
                Assertions.fail(
                        "-Dbatest.filter matched no files (directory missing: "
                                + BATEST_ROOT
                                + "): "
                                + filterRaw);
            }
            return Stream.empty();
        }

        List<Path> files;
        try (Stream<Path> walk = Files.walk(BATEST_ROOT)) {
            files =
                    walk.filter(Files::isRegularFile)
                            .filter(BatestTestCase::isBatestFile)
                            .sorted(
                                    Comparator.comparing(p ->
                                            BATEST_ROOT
                                                    .relativize(p)
                                                    .toString()
                                                    .replace('\\', '/')))
                            .toList();
        }

        List<DynamicNode> containers = new ArrayList<>();
        int matchedCases = 0;

        for (Path path : files) {
            String rel = BATEST_ROOT.relativize(path).toString().replace('\\', '/');
            if (!filter.matchesFile(rel)) {
                continue;
            }
            BatestFile batestFile = BatestParser.parse(path, rel);
            boolean dualPortable = isPortableStdFile(rel);
            List<DynamicTest> caseTests = new ArrayList<>();
            List<DynamicTest> portableTests = dualPortable ? new ArrayList<>() : null;
            for (BatestFile.BatestCase testCase : batestFile.cases()) {
                if (!shard.matchesCase(rel, testCase.index())
                        || !filter.matches(batestFile, testCase)) {
                    continue;
                }
                matchedCases++;
                caseTests.add(
                        DynamicTest.dynamicTest(
                                testCase.displayName(),
                                path.toUri(),
                                () ->
                                        executeCase(
                                                path,
                                                batestFile,
                                                testCase,
                                                batestEngine,
                                                recordFile,
                                                false)));
                if (dualPortable && !testCase.session()) {
                    portableTests.add(
                            DynamicTest.dynamicTest(
                                    testCase.displayName() + " [portable]",
                                    path.toUri(),
                                    () ->
                                            executeCase(
                                                    path,
                                                    batestFile,
                                                    testCase,
                                                    batestEngine,
                                                    recordFile,
                                                    true)));
                }
            }
            if (!caseTests.isEmpty()) {
                containers.add(
                        DynamicContainer.dynamicContainer(rel, path.toUri(), caseTests.stream()));
            }
            if (portableTests != null && !portableTests.isEmpty()) {
                containers.add(
                        DynamicContainer.dynamicContainer(
                                rel + " [portable]", path.toUri(), portableTests.stream()));
            }
        }

        if (filter.isActive() && !shard.isActive() && matchedCases == 0) {
            Assertions.fail(
                    "-Dbatest.filter matched zero .batest / .batest.md cases: " + filterRaw);
        }
        return containers.stream();
    }

    @AfterAll
    static void flushIrUpdatesIfEnabled() throws IOException {
        if (BatestIrUpdater.isAnyUpdateEnabled() && IR_UPDATER.hasUpdates()) {
            String summary = IR_UPDATER.flushAll();
            Assertions.fail(summary);
        }
    }

    public static final String JAILBREAKS_DIR = "jailbreaks";

    /**
     * Returns {@code true} if {@code path} lives under {@code
     * babble-tests/src/test/batest/jailbreaks/} ({@code BIP032} quarantined unfixed jailbreaks,
     * explicitly excluded from normal CI {@code batest}, Wasm, formatter, and grammar runners).
     */
    public static boolean isQuarantinedJailbreak(Path path) {
        if (path == null) {
            return false;
        }
        Path normalized = path.toAbsolutePath().normalize();
        Path root = BATEST_ROOT.toAbsolutePath().normalize();
        if (!normalized.startsWith(root)) {
            return false;
        }
        Path rel = root.relativize(normalized);
        return rel.getNameCount() > 0 && JAILBREAKS_DIR.equals(rel.getName(0).toString());
    }

    public static boolean isBatestFile(Path p) {
        return p.getFileName().toString().endsWith(".batest.md") && !isQuarantinedJailbreak(p);
    }

    /**
     * Returns {@code true} for portable standard-library specs under {@code
     * babble-tests/src/test/batest/std/} (excluding JVM-only specs under {@code std/jvm/}), which
     * run under both default JVM overlays and {@code forcePortable = true} ({@code BIP051-D18}).
     */
    public static boolean isPortableStdFile(String relativePath) {
        return relativePath != null
                && relativePath.startsWith("std/")
                && !relativePath.startsWith("std/jvm/");
    }

    private static void executeCase(
            Path filePath,
            BatestFile file,
            BatestFile.BatestCase testCase,
            BatestEngine batestEngine,
            BatestOutcomeWriter recordFile,
            boolean forcePortable) {
        long startNanos = System.nanoTime();
        BatestRunner.RunResult runResult = BatestRunner.runWithIr(file, testCase, forcePortable);
        BatestRunner.CaseOutcome outcome = runResult.outcome();
        String behavioralError = BatestRunner.evaluateBehavioral(testCase, outcome);
        boolean behavioralPassed =
                outcome.kind() != BatestRunner.Kind.INTERNAL_CRASH && behavioralError == null;

        String irError = null;
        if (!forcePortable
                && behavioralPassed
                && runResult.compiledMode()
                && !testCase.irExpectations().isEmpty()) {
            List<IrAssertionChecker.IrMismatch> mismatches =
                    IrAssertionChecker.checkAll(
                            testCase.irExpectations(),
                            runResult.capturedIr(),
                            runResult.activeOptLevel());
            if (!mismatches.isEmpty()) {
                List<String> unblessedMessages = new ArrayList<>();
                boolean updateMode = BatestIrUpdater.isEnabled();
                for (IrAssertionChecker.IrMismatch m : mismatches) {
                    if (updateMode && m.actualCanonical() != null) {
                        IR_UPDATER.record(filePath, m.expectation(), m.actualCanonical());
                    } else {
                        unblessedMessages.add(m.message());
                    }
                }
                if (!unblessedMessages.isEmpty()) {
                    irError = String.join("\n", unblessedMessages);
                }
            }
        }

        if (behavioralPassed && !runResult.equivalentRuns().isEmpty()) {
            List<String> equivalenceErrors = HirEquivalenceChecker.checkAll(runResult);
            if (!equivalenceErrors.isEmpty()) {
                String joined = String.join("\n", equivalenceErrors);
                irError = irError == null ? joined : irError + "\n" + joined;
            }
        }

        if (behavioralPassed
                && (testCase.expectedDiagnostic() != null
                        || (!forcePortable && !testCase.stacktraceExpectations().isEmpty()))) {
            List<BatestBlockParsers.GoldenMismatch> goldMismatches =
                    BatestBlockParsers.checkDiagnosticsAndStacktraces(
                            testCase,
                            outcome,
                            runResult.activeOptLevel(),
                            runResult.compiledMode());
            if (!goldMismatches.isEmpty()) {
                List<String> unblessed = new ArrayList<>();
                for (BatestBlockParsers.GoldenMismatch m : goldMismatches) {
                    if (forcePortable && !m.isDiagnostic()) {
                        continue;
                    }
                    boolean canBless =
                            !forcePortable
                                    && m.exact()
                                    && ((m.isDiagnostic()
                                                    && BatestIrUpdater.isUpdateDiagnosticsEnabled())
                                            || (!m.isDiagnostic()
                                                    && BatestIrUpdater
                                                            .isUpdateStacktracesEnabled()));
                    if (canBless) {
                        IR_UPDATER.recordSpan(
                                filePath, m.bodyStartLine(), m.bodyEndLine(), m.actual());
                    } else {
                        unblessed.add(m.message());
                    }
                }
                if (!unblessed.isEmpty()) {
                    String joined = String.join("\n", unblessed);
                    irError = irError == null ? joined : irError + "\n" + joined;
                }
            }
        }

        boolean passed = behavioralPassed && irError == null;
        double durationMs = (System.nanoTime() - startNanos) / 1_000_000.0;
        String recordedFile =
                forcePortable ? file.relativePath() + " [portable]" : file.relativePath();
        if (recordFile != null) {
            appendRecord(
                    recordFile,
                    batestEngine,
                    recordedFile,
                    testCase,
                    outcome,
                    passed,
                    behavioralError,
                    irError,
                    durationMs);
        }
        String declaredSkip = file.skipReason(testCase, batestEngine);
        if (declaredSkip != null && outcome.kind() != BatestRunner.Kind.INTERNAL_CRASH) {
            if (passed) {
                String stale =
                        BatestOutcomeWriter.skipProblem(
                                batestEngine, declaredSkip, BatestOutcomeWriter.Status.PASS, null);
                if (!BatestOutcomeWriter.isUpdateSkipsEnabled()) {
                    Assertions.fail(recordedFile + ":" + testCase.line() + " " + stale);
                }
                return;
            }
            Assumptions.abort(
                    batestEngine.id() + " is declared to skip this case: " + declaredSkip);
        }
        if (outcome.kind() == BatestRunner.Kind.INTERNAL_CRASH) {
            Assertions.fail(
                    "INTERNAL_CRASH in "
                            + recordedFile
                            + ":"
                            + testCase.line()
                            + " ("
                            + testCase.displayName()
                            + ")\n"
                            + stackTrace(outcome.crash()),
                    outcome.crash());
        }
        if (!behavioralPassed) {
            throw new AssertionFailedError(
                    recordedFile
                            + ":"
                            + testCase.line()
                            + " ("
                            + testCase.displayName()
                            + ", kind="
                            + outcome.kind()
                            + ") ==> "
                            + behavioralError,
                    testCase.expected(),
                    outcome.text());
        }
        if (irError != null) {
            Assertions.fail(
                    recordedFile
                            + ":"
                            + testCase.line()
                            + " ("
                            + testCase.displayName()
                            + ")\n"
                            + irError);
        }
    }

    private static void appendRecord(
            BatestOutcomeWriter recordFile,
            BatestEngine batestEngine,
            String recordedFile,
            BatestFile.BatestCase testCase,
            BatestRunner.CaseOutcome outcome,
            boolean passed,
            String behavioralError,
            String irError,
            double durationMs) {
        Map<String, Object> extras = new LinkedHashMap<>();
        extras.put("expected", nonNull(testCase.expected()));
        extras.put("kind", outcome.kind().name());
        extras.put("text", nonNull(outcome.text()));
        extras.put("passed", passed);
        if (behavioralError == null
                && testCase.expectedError() != null
                && testCase.expectedError().anyOf()) {
            extras.put("errorAny", true);
        }
        if (outcome.crash() != null) {
            extras.put("crash", stackTrace(outcome.crash()));
        }
        if (irError != null) {
            extras.put("irError", irError);
        }
        String reason =
                passed
                        ? null
                        : outcome.kind() == BatestRunner.Kind.INTERNAL_CRASH
                                ? "internal crash"
                                : behavioralError != null ? behavioralError : irError;
        recordFile.write(
                batestEngine,
                recordedFile,
                testCase,
                passed ? BatestOutcomeWriter.Status.PASS : BatestOutcomeWriter.Status.FAIL,
                reason,
                durationMs,
                extras);
    }

    private static String stackTrace(Throwable t) {
        if (t == null) {
            return "";
        }
        StringWriter sw = new StringWriter();
        t.printStackTrace(new PrintWriter(sw));
        return sw.toString();
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }

    /** {@code s} as a quoted JSON string, {@code ""} for null. */
    static String jsonString(String s) {
        try {
            return JSON.std.asString(nonNull(s));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
