package org.babblelang.testrunner;

import com.fasterxml.jackson.jr.ob.JSON;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.script.SimpleScriptContext;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.backend.wasm.WasmCompiler;
import org.babblelang.backend.wasm.WasmProgramLinker;
import org.babblelang.crib.CribMode;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.FileModuleSource;
import org.babblelang.engine.ModuleSource;
import org.babblelang.engine.TypeCheckException;
import org.babblelang.runtime.jvm.BabbleStackTrace;
import org.babblelang.runtime.wasm.WasmExecWorker;
import org.babblelang.testrunner.TestResultModel.CompileErrorInfo;
import org.babblelang.testrunner.TestResultModel.FailureInfo;
import org.babblelang.testrunner.TestResultModel.FileReport;
import org.babblelang.testrunner.TestResultModel.ModeOutcome;
import org.babblelang.testrunner.TestResultModel.PropertyInfo;
import org.babblelang.testrunner.TestResultModel.StackFrameInfo;
import org.babblelang.testrunner.TestResultModel.SuiteResult;
import org.babblelang.testrunner.TestResultModel.TestCaseResult;

/**
 * Evaluates a single {@code *_test.ba} file across one or more {@link CribMode}s (JVM {@code
 * interpret}/{@code -O0}/{@code -O1}/{@code -O2} and WebAssembly 3.0 {@code wasm-O1}/{@code
 * wasm-O2}) using the synthesized {@code std/test} harness ({@code BIP088-D2}, {@code BIP088-D5}).
 */
public final class UnitTestEvaluator {

    private final WasmExecWorker wasmWorker;
    private final ClassLoader userClassLoader;

    public UnitTestEvaluator(WasmExecWorker wasmWorker) {
        this(wasmWorker, null);
    }

    public UnitTestEvaluator(WasmExecWorker wasmWorker, ClassLoader userClassLoader) {
        this.wasmWorker = wasmWorker;
        this.userClassLoader = userClassLoader;
    }

    public FileReport evaluateFile(Path testFile, TestConfig config, String priority) {
        long startNs = System.nanoTime();
        Path normFile = testFile.toAbsolutePath().normalize();
        String relPath =
                TestDiscovery.safeRelativize(config.rootDir(), normFile)
                        .toString()
                        .replace('\\', '/');
        String source;
        try {
            source = Files.readString(normFile, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return errorFile(
                    relPath,
                    priority,
                    elapsedMs(startNs),
                    "Failed to read test file: " + e.getMessage());
        }

        List<String> suiteExports = TestDiscovery.findExportedSuiteNames(source);
        if (suiteExports.isEmpty()) {
            return errorFile(
                    relPath,
                    priority,
                    elapsedMs(startNs),
                    "No exported std/test.Suite found in "
                            + relPath
                            + " (expected `export def suite = test.suite(...)`)");
        }

        String stem = stripExtension(normFile.getFileName().toString());
        String snapBaseDir =
                normFile.getParent() != null
                        ? normFile.getParent().toAbsolutePath().normalize().toString()
                        : config.rootDir().toString();
        String importPath = relPath.startsWith("/") ? relPath : "/" + relPath;

        Map<String, SingleModeRun> perMode = new LinkedHashMap<>();
        List<CompileErrorInfo> compileErrors = new ArrayList<>();
        StringBuilder aggStdout = new StringBuilder();
        StringBuilder aggStderr = new StringBuilder();

        for (CribMode mode : config.modes()) {
            SingleModeRun run =
                    runModeWithTimeout(importPath, suiteExports, config, snapBaseDir, stem, mode);
            perMode.put(mode.label(), run);
            if (run.compileError() != null) {
                compileErrors.add(
                        new CompileErrorInfo(
                                relPath, "[" + mode.label() + "] " + run.compileError()));
            }
            if (!run.userStdout().isEmpty()) {
                if (!aggStdout.isEmpty()) {
                    aggStdout.append('\n');
                }
                aggStdout.append(run.userStdout());
            }
            if (!run.stderr().isEmpty()) {
                if (!aggStderr.isEmpty()) {
                    aggStderr.append('\n');
                }
                aggStderr.append(run.stderr());
            }
        }

        if (!compileErrors.isEmpty()
                && perMode.values().stream().allMatch(r -> r.parsedReport() == null)) {
            return new FileReport(
                    relPath,
                    priority,
                    "ERRORED",
                    elapsedMs(startNs),
                    compileErrors,
                    List.of(),
                    aggStdout.toString(),
                    aggStderr.toString());
        }

        // Merge per-mode suite/test verdicts and check cross-mode parity when enabled
        List<SuiteResult> mergedSuites = mergeSuites(relPath, perMode, config.parity());
        String fileStatus = deriveFileStatus(mergedSuites, compileErrors, perMode);
        return new FileReport(
                relPath,
                priority,
                fileStatus,
                elapsedMs(startNs),
                compileErrors,
                mergedSuites,
                aggStdout.toString(),
                aggStderr.toString());
    }

    private record SingleModeRun(
            String modeLabel,
            long durationMs,
            String compileError,
            String runtimeError,
            List<StackFrameInfo> runtimeStack,
            boolean timedOut,
            String userStdout,
            String stderr,
            Map<String, Object> parsedReport) {}

    private SingleModeRun runModeWithTimeout(
            String importPath,
            List<String> suiteExports,
            TestConfig config,
            String snapBaseDir,
            String stem,
            CribMode mode) {
        long startNs = System.nanoTime();
        ExecutorService exec =
                Executors.newSingleThreadExecutor(r -> {
                    Thread t = new Thread(r, "babble-test-" + mode.label());
                    t.setDaemon(true);
                    return t;
                });
        Future<SingleModeRun> fut =
                exec.submit(() ->
                        runMode(
                                importPath,
                                suiteExports,
                                config,
                                snapBaseDir,
                                stem,
                                mode,
                                startNs));
        try {
            return fut.get(config.timeoutMs(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException te) {
            fut.cancel(true);
            return new SingleModeRun(
                    mode.label(),
                    elapsedMs(startNs),
                    null,
                    "Test file timed out after " + config.timeoutMs() + " ms",
                    List.of(),
                    true,
                    "",
                    "",
                    null);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            fut.cancel(true);
            return new SingleModeRun(
                    mode.label(),
                    elapsedMs(startNs),
                    null,
                    "Test execution interrupted",
                    List.of(),
                    false,
                    "",
                    "",
                    null);
        } catch (ExecutionException ee) {
            Throwable cause = ee.getCause() != null ? ee.getCause() : ee;
            return new SingleModeRun(
                    mode.label(),
                    elapsedMs(startNs),
                    null,
                    cause.getMessage() != null ? cause.getMessage() : cause.toString(),
                    extractFilteredStack(cause),
                    false,
                    "",
                    "",
                    null);
        } finally {
            exec.shutdownNow();
        }
    }

    private SingleModeRun runMode(
            String importPath,
            List<String> suiteExports,
            TestConfig config,
            String snapBaseDir,
            String stem,
            CribMode mode,
            long startNs) {
        if (mode.isWasm()) {
            return runWasmMode(importPath, suiteExports, config, snapBaseDir, stem, mode, startNs);
        }
        return runJvmMode(importPath, suiteExports, config, snapBaseDir, stem, mode, startNs);
    }

    private SingleModeRun runJvmMode(
            String importPath,
            List<String> suiteExports,
            TestConfig config,
            String snapBaseDir,
            String stem,
            CribMode mode,
            long startNs) {
        String harness =
                TestDiscovery.synthesizeHarness(
                        importPath, suiteExports, config, snapBaseDir, stem, true);
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(
                BabbleScriptEngine.MODE,
                mode == CribMode.INTERPRET
                        ? BabbleScriptEngine.Mode.INTERPRET
                        : BabbleScriptEngine.Mode.COMPILE);
        if (mode != CribMode.INTERPRET) {
            engine.put("babble.opt", mode.optLevel());
        }
        engine.put("babble.verify", Boolean.TRUE);
        if (userClassLoader != null) {
            engine.put(BabbleScriptEngine.CLASS_LOADER, userClassLoader);
        }
        if (!config.searchPaths().isEmpty()) {
            engine.put(BabbleScriptEngine.MODULE_PATH, config.searchPaths());
        }
        try {
            ModuleSource rootSrc = FileModuleSource.rooted(config.rootDir());
            engine.put(BabbleScriptEngine.MODULE_SOURCE, rootSrc);
            engine.put(javax.script.ScriptEngine.FILENAME, "$babble_test_harness.ba");
        } catch (IOException e) {
            return new SingleModeRun(
                    mode.label(),
                    elapsedMs(startNs),
                    "Failed to open root " + config.rootDir() + ": " + e.getMessage(),
                    null,
                    List.of(),
                    false,
                    "",
                    "",
                    null);
        }

        StringWriter outSw = new StringWriter();
        StringWriter errSw = new StringWriter();
        SimpleScriptContext ctx = new SimpleScriptContext();
        ctx.setWriter(new PrintWriter(outSw, true));
        ctx.setErrorWriter(new PrintWriter(errSw, true));

        try {
            engine.eval(harness, ctx);
        } catch (TypeCheckException tce) {
            String err = errSw.toString().trim();
            if (err.isEmpty()) {
                err = tce.getMessage();
            }
            return new SingleModeRun(
                    mode.label(),
                    elapsedMs(startNs),
                    err,
                    null,
                    List.of(),
                    false,
                    outSw.toString(),
                    errSw.toString(),
                    null);
        } catch (Throwable t) {
            String errText = errSw.toString().trim();
            if (t instanceof javax.script.ScriptException se
                    && (se.getCause() instanceof TypeCheckException || !errText.isEmpty())
                    && outSw.toString().isEmpty()) {
                return new SingleModeRun(
                        mode.label(),
                        elapsedMs(startNs),
                        !errText.isEmpty() ? errText : se.getMessage(),
                        null,
                        List.of(),
                        false,
                        "",
                        errSw.toString(),
                        null);
            }
            return new SingleModeRun(
                    mode.label(),
                    elapsedMs(startNs),
                    null,
                    t.getMessage() != null ? t.getMessage() : t.toString(),
                    extractFilteredStack(t),
                    false,
                    outSw.toString(),
                    errSw.toString(),
                    null);
        }
        return parseHarnessOutput(
                mode.label(), elapsedMs(startNs), outSw.toString(), errSw.toString());
    }

    private SingleModeRun runWasmMode(
            String importPath,
            List<String> suiteExports,
            TestConfig config,
            String snapBaseDir,
            String stem,
            CribMode mode,
            long startNs) {
        if (wasmWorker == null) {
            return new SingleModeRun(
                    mode.label(),
                    elapsedMs(startNs),
                    "WebAssembly execution unavailable (Node.js 24+ not detected)",
                    null,
                    List.of(),
                    false,
                    "",
                    "",
                    null);
        }
        String harness =
                TestDiscovery.synthesizeHarness(
                        importPath, suiteExports, config, snapBaseDir, stem, true);
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        StringWriter errSw = new StringWriter();
        engine.getContext().setErrorWriter(new PrintWriter(errSw, true));
        engine.put(BabbleScriptEngine.MODE, BabbleScriptEngine.Mode.COMPILE);
        engine.put("babble.opt", mode.optLevel());
        if (!config.searchPaths().isEmpty()) {
            engine.put(BabbleScriptEngine.MODULE_PATH, config.searchPaths());
        }
        try {
            ModuleSource rootSrc = FileModuleSource.rooted(config.rootDir());
            org.babblelang.engine.MapModuleSource overlay =
                    new org.babblelang.engine.MapModuleSource()
                            .put("$babble_test_harness.ba", harness);
            ModuleSource combined = new CompositeOverlaySource(overlay, rootSrc);
            List<BabbleScriptEngine.HirProgramModule> hirMods =
                    engine.compileProgramToHir(
                            combined, "$babble_test_harness.ba", CompilationTarget.WASM_JS);
            List<WasmProgramLinker.ModuleInput> inputs =
                    hirMods.stream()
                            .map(hm ->
                                    new WasmProgramLinker.ModuleInput(
                                            hm.id().key(),
                                            hm.id().displayName(),
                                            hm.hir(),
                                            hm.staticImportKeys()))
                            .toList();
            WasmCompiler.CompileResult compiled =
                    WasmCompiler.compile(
                            inputs,
                            new WasmCompiler.Options(
                                            CompilationTarget.WASM_JS,
                                            true,
                                            false,
                                            false,
                                            false,
                                            false,
                                            true,
                                            mode.optLevel())
                                    .withEmitJsGlue(false)
                                    .withOmitNameSection(true)
                                    .withVerifyUserOnly(true),
                            "$babble_test_harness.wasm");
            if (!compiled.ok()) {
                return new SingleModeRun(
                        mode.label(),
                        elapsedMs(startNs),
                        "Wasm compilation failed: " + compiled.portabilityErrors(),
                        null,
                        List.of(),
                        false,
                        "",
                        errSw.toString(),
                        null);
            }
            WasmExecWorker.RunOutcome res =
                    wasmWorker.runJs(
                            compiled.wasmBytes(),
                            compiled.debugMetadata(),
                            List.of(),
                            config.timeoutMs());
            if (res.timedOut()) {
                return new SingleModeRun(
                        mode.label(),
                        elapsedMs(startNs),
                        null,
                        "Wasm test timed out after " + config.timeoutMs() + " ms",
                        List.of(),
                        true,
                        res.stdout(),
                        res.stderr(),
                        null);
            }
            if (!res.ok() || (res.error() != null && !res.error().isEmpty())) {
                return new SingleModeRun(
                        mode.label(),
                        elapsedMs(startNs),
                        null,
                        res.error() != null ? res.error() : "Wasm test failed",
                        List.of(),
                        false,
                        res.stdout(),
                        res.stderr(),
                        null);
            }
            return parseHarnessOutput(mode.label(), elapsedMs(startNs), res.stdout(), res.stderr());
        } catch (Throwable t) {
            String err = errSw.toString().trim();
            return new SingleModeRun(
                    mode.label(),
                    elapsedMs(startNs),
                    !err.isEmpty() ? err : (t.getMessage() != null ? t.getMessage() : t.toString()),
                    null,
                    List.of(),
                    false,
                    "",
                    errSw.toString(),
                    null);
        }
    }

    @SuppressWarnings("unchecked")
    private SingleModeRun parseHarnessOutput(
            String modeLabel, long durationMs, String rawStdout, String stderr) {
        StringBuilder userOut = new StringBuilder();
        String jsonLine = null;
        for (String line : rawStdout.split("\r?\n")) {
            if (line.startsWith(TestDiscovery.JSON_MARKER)) {
                jsonLine = line.substring(TestDiscovery.JSON_MARKER.length());
            } else if (!line.isEmpty()) {
                if (!userOut.isEmpty()) {
                    userOut.append('\n');
                }
                userOut.append(line);
            }
        }
        if (jsonLine == null) {
            return new SingleModeRun(
                    modeLabel,
                    durationMs,
                    null,
                    "Test harness produced no structured report (stdout: " + rawStdout + ")",
                    List.of(),
                    false,
                    userOut.toString(),
                    stderr,
                    null);
        }
        try {
            Map<String, Object> report = JSON.std.mapFrom(jsonLine);
            return new SingleModeRun(
                    modeLabel,
                    durationMs,
                    null,
                    null,
                    List.of(),
                    false,
                    userOut.toString(),
                    stderr,
                    report);
        } catch (IOException e) {
            return new SingleModeRun(
                    modeLabel,
                    durationMs,
                    null,
                    "Malformed JSON report from harness: " + e.getMessage(),
                    List.of(),
                    false,
                    userOut.toString(),
                    stderr,
                    null);
        }
    }

    @SuppressWarnings("unchecked")
    private List<SuiteResult> mergeSuites(
            String relPath, Map<String, SingleModeRun> perMode, boolean checkParity) {
        SingleModeRun primary = null;
        for (SingleModeRun r : perMode.values()) {
            if (r.parsedReport() != null) {
                primary = r;
                break;
            }
        }
        if (primary == null) {
            // Runtime crash / timeout with no parsed report
            List<TestCaseResult> errTests = new ArrayList<>();
            Map<String, ModeOutcome> modeMap = new LinkedHashMap<>();
            List<FailureInfo> fails = new ArrayList<>();
            String status = "ERRORED";
            for (SingleModeRun r : perMode.values()) {
                String st = r.timedOut() ? "TIMED_OUT" : "ERRORED";
                if (r.timedOut()) {
                    status = "TIMED_OUT";
                }
                String msg = r.runtimeError() != null ? r.runtimeError() : r.compileError();
                modeMap.put(r.modeLabel(), new ModeOutcome(st, r.durationMs(), msg));
                if (msg != null) {
                    fails.add(
                            new FailureInfo(
                                    r.timedOut() ? "TIMEOUT" : "ERROR",
                                    "[" + r.modeLabel() + "] " + msg,
                                    "",
                                    msg,
                                    "",
                                    null,
                                    null,
                                    r.runtimeStack()));
                }
            }
            if (!fails.isEmpty()) {
                errTests.add(
                        new TestCaseResult(
                                relPath + "::<file>",
                                "<file>",
                                List.of(),
                                relPath,
                                1,
                                List.of(),
                                status,
                                primaryDuration(perMode),
                                0,
                                0,
                                modeMap,
                                fails,
                                List.of(),
                                "",
                                "",
                                ""));
                return List.of(
                        new SuiteResult(relPath, 1, status, primaryDuration(perMode), errTests));
            }
            return List.of();
        }

        // Index other modes' test results by test ID for parity comparison
        Map<String, Map<String, Map<String, Object>>> testsByMode = new LinkedHashMap<>();
        for (SingleModeRun r : perMode.values()) {
            Map<String, Map<String, Object>> byId = new LinkedHashMap<>();
            if (r.parsedReport() != null
                    && r.parsedReport().get("suites") instanceof List<?> rawSuites) {
                for (Object sObj : rawSuites) {
                    Map<String, Object> sm = (Map<String, Object>) sObj;
                    if (sm.get("tests") instanceof List<?> rawTests) {
                        for (Object tObj : rawTests) {
                            Map<String, Object> tm = (Map<String, Object>) tObj;
                            byId.put(String.valueOf(tm.get("id")), tm);
                        }
                    }
                }
            }
            testsByMode.put(r.modeLabel(), byId);
        }

        List<SuiteResult> outSuites = new ArrayList<>();
        if (primary.parsedReport().get("suites") instanceof List<?> rawSuites) {
            for (Object sObj : rawSuites) {
                Map<String, Object> sm = (Map<String, Object>) sObj;
                String suiteName = String.valueOf(sm.get("name"));
                long sDur = asLong(sm.get("durationMs"), 0L);
                List<TestCaseResult> outTests = new ArrayList<>();
                boolean suiteFailed = false;
                boolean suiteErrored = false;
                boolean anyPassed = false;
                boolean anySkipped = false;
                if (sm.get("tests") instanceof List<?> rawTests) {
                    for (Object tObj : rawTests) {
                        Map<String, Object> tm = (Map<String, Object>) tObj;
                        String rawId = String.valueOf(tm.get("id"));
                        String fullId = relPath + "::" + rawId;
                        String name = String.valueOf(tm.get("name"));
                        List<String> suitePath = asStringList(tm.get("suitePath"));
                        List<String> tags = asStringList(tm.get("tags"));
                        String baseStatus = String.valueOf(tm.get("status"));
                        long tDur = asLong(tm.get("durationMs"), 0L);
                        int aPass = (int) asLong(tm.get("assertionsPassed"), 0L);
                        int aFail = (int) asLong(tm.get("assertionsFailed"), 0L);
                        String skipReason = asString(tm.get("skipReason"), "");
                        List<String> logs = asStringList(tm.get("logs"));
                        List<FailureInfo> failures = parseFailures(tm.get("failures"));

                        Map<String, ModeOutcome> modeOutcomes = new LinkedHashMap<>();
                        String finalStatus = baseStatus;
                        for (SingleModeRun r : perMode.values()) {
                            Map<String, Object> other = testsByMode.get(r.modeLabel()).get(rawId);
                            if (other != null) {
                                String ost = String.valueOf(other.get("status"));
                                long odur = asLong(other.get("durationMs"), 0L);
                                modeOutcomes.put(r.modeLabel(), new ModeOutcome(ost, odur, null));
                                if (checkParity && !ost.equals(baseStatus)) {
                                    finalStatus = "PARITY_DIVERGENCE";
                                    failures.add(
                                            new FailureInfo(
                                                    "PARITY_DIVERGENCE",
                                                    "Mode "
                                                            + r.modeLabel()
                                                            + " returned "
                                                            + ost
                                                            + " while "
                                                            + primary.modeLabel()
                                                            + " returned "
                                                            + baseStatus,
                                                    baseStatus,
                                                    ost,
                                                    "- "
                                                            + primary.modeLabel()
                                                            + ": "
                                                            + baseStatus
                                                            + "\n+ "
                                                            + r.modeLabel()
                                                            + ": "
                                                            + ost,
                                                    null,
                                                    null,
                                                    List.of()));
                                } else if (!"PASSED".equals(ost) && "PASSED".equals(finalStatus)) {
                                    finalStatus = ost;
                                    failures.addAll(parseFailures(other.get("failures")));
                                }
                            } else {
                                String err =
                                        r.compileError() != null
                                                ? r.compileError()
                                                : r.runtimeError();
                                String ost = r.timedOut() ? "TIMED_OUT" : "ERRORED";
                                modeOutcomes.put(
                                        r.modeLabel(), new ModeOutcome(ost, r.durationMs(), err));
                                finalStatus = checkParity ? "PARITY_DIVERGENCE" : ost;
                                if (err != null) {
                                    failures.add(
                                            new FailureInfo(
                                                    ost,
                                                    "[" + r.modeLabel() + "] " + err,
                                                    "",
                                                    err,
                                                    "",
                                                    null,
                                                    null,
                                                    r.runtimeStack()));
                                }
                            }
                        }

                        switch (finalStatus) {
                            case "PASSED" -> anyPassed = true;
                            case "SKIPPED" -> anySkipped = true;
                            case "FAILED", "PARITY_DIVERGENCE" -> suiteFailed = true;
                            default -> suiteErrored = true;
                        }
                        outTests.add(
                                new TestCaseResult(
                                        fullId,
                                        name,
                                        suitePath,
                                        relPath,
                                        1,
                                        tags,
                                        finalStatus,
                                        tDur,
                                        aPass,
                                        aFail,
                                        modeOutcomes,
                                        failures,
                                        logs,
                                        "",
                                        "",
                                        skipReason));
                    }
                }
                String sStatus =
                        suiteErrored
                                ? "ERRORED"
                                : suiteFailed
                                        ? "FAILED"
                                        : (!anyPassed && anySkipped ? "SKIPPED" : "PASSED");
                outSuites.add(new SuiteResult(suiteName, 1, sStatus, sDur, outTests));
            }
        }
        return outSuites;
    }

    private static String deriveFileStatus(
            List<SuiteResult> suites,
            List<CompileErrorInfo> compileErrors,
            Map<String, SingleModeRun> perMode) {
        if (!compileErrors.isEmpty()) {
            return "ERRORED";
        }
        for (SingleModeRun r : perMode.values()) {
            if (r.timedOut()) {
                return "TIMED_OUT";
            }
        }
        boolean anyFail = false;
        boolean anyErr = false;
        boolean anyPass = false;
        boolean anySkip = false;
        for (SuiteResult sr : suites) {
            switch (sr.status()) {
                case "PASSED" -> anyPass = true;
                case "SKIPPED" -> anySkip = true;
                case "FAILED" -> anyFail = true;
                default -> anyErr = true;
            }
        }
        if (anyErr) {
            return "ERRORED";
        }
        if (anyFail) {
            return "FAILED";
        }
        if (!anyPass && anySkip) {
            return "SKIPPED";
        }
        return "PASSED";
    }

    @SuppressWarnings("unchecked")
    private static List<FailureInfo> parseFailures(Object raw) {
        List<FailureInfo> out = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> fmRaw) {
                    Map<String, Object> fm = (Map<String, Object>) fmRaw;
                    PropertyInfo prop = null;
                    if (fm.get("property") instanceof Map<?, ?> pmRaw) {
                        Map<String, Object> pm = (Map<String, Object>) pmRaw;
                        prop =
                                new PropertyInfo(
                                        asLong(pm.get("seed"), 0L),
                                        (int) asLong(pm.get("trial"), 0L),
                                        (int) asLong(pm.get("shrinkSteps"), 0L),
                                        asString(pm.get("shrunkInput"), ""));
                    }
                    out.add(
                            new FailureInfo(
                                    asString(fm.get("kind"), "FAIL"),
                                    asString(fm.get("message"), ""),
                                    asString(fm.get("expected"), ""),
                                    asString(fm.get("actual"), ""),
                                    asString(fm.get("diff"), ""),
                                    fm.get("snapshotPath") == null
                                            ? null
                                            : String.valueOf(fm.get("snapshotPath")),
                                    prop,
                                    List.of()));
                }
            }
        }
        return out;
    }

    /** Extracts demangled Babble frames, filtering internal {@code std/test} and harness frames. */
    static List<StackFrameInfo> extractFilteredStack(Throwable t) {
        List<StackFrameInfo> out = new ArrayList<>();
        try {
            List<org.babblelang.common.BabbleFrame> frames =
                    BabbleStackTrace.extractFrames(t, null, null);
            for (org.babblelang.common.BabbleFrame f : frames) {
                String src = f.moduleName() != null ? f.moduleName() : "";
                if (src.startsWith("std/test")
                        || src.startsWith("std/internal/test_")
                        || src.contains("$babble_test_harness")) {
                    continue;
                }
                out.add(
                        new StackFrameInfo(
                                src, f.line(), f.symbolName() != null ? f.symbolName() : ""));
            }
        } catch (Throwable ignored) {
            // Fall back to empty frame list if stack extraction fails.
        }
        return out;
    }

    private static FileReport errorFile(
            String relPath, String priority, long durationMs, String message) {
        return new FileReport(
                relPath,
                priority,
                "ERRORED",
                durationMs,
                List.of(new CompileErrorInfo(relPath, message)),
                List.of(),
                "",
                "");
    }

    private static long primaryDuration(Map<String, SingleModeRun> perMode) {
        long total = 0L;
        for (SingleModeRun r : perMode.values()) {
            total += r.durationMs();
        }
        return total;
    }

    private static long elapsedMs(long startNs) {
        return Math.max(0L, (System.nanoTime() - startNs) / 1_000_000L);
    }

    private static String stripExtension(String filename) {
        return filename.endsWith(".ba") ? filename.substring(0, filename.length() - 3) : filename;
    }

    private static long asLong(Object o, long def) {
        return o instanceof Number n ? n.longValue() : def;
    }

    private static String asString(Object o, String def) {
        return o == null ? def : String.valueOf(o);
    }

    private static List<String> asStringList(Object raw) {
        List<String> out = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                out.add(String.valueOf(item));
            }
        }
        return out;
    }

    /** ModuleSource delegating virtual harness reads to an in-memory map and all others to disk. */
    private static final class CompositeOverlaySource implements ModuleSource {
        private final ModuleSource overlay;
        private final ModuleSource base;

        CompositeOverlaySource(ModuleSource overlay, ModuleSource base) {
            this.overlay = overlay;
            this.base = base;
        }

        @Override
        public org.babblelang.engine.ModuleId resolve(
                String name, org.babblelang.engine.ModuleId importer) throws IOException {
            org.babblelang.engine.ModuleId id = overlay.resolve(name, importer);
            if (id != null) {
                return id;
            }
            return base.resolve(name, importer);
        }

        @Override
        public org.babblelang.engine.ModuleId identify(String sourceName) {
            org.babblelang.engine.ModuleId id = overlay.identify(sourceName);
            if (id != null && sourceName.contains("$babble_test_harness")) {
                return id;
            }
            return base.identify(sourceName);
        }

        @Override
        public org.babblelang.engine.ModuleText read(org.babblelang.engine.ModuleId id)
                throws IOException {
            if (id.displayName().contains("$babble_test_harness")) {
                return overlay.read(id);
            }
            return base.read(id);
        }
    }
}
