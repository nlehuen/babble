package org.babblelang.crib;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.backend.wasm.WasmCompiler;
import org.babblelang.backend.wasm.WasmProgramLinker;
import org.babblelang.backend.wasm.WatPrinter;
import org.babblelang.batest.BatestBlockParsers;
import org.babblelang.batest.BatestFile;
import org.babblelang.batest.BatestFilter;
import org.babblelang.batest.BatestParser;
import org.babblelang.batest.BatestRunner;
import org.babblelang.batest.HirEquivalenceChecker;
import org.babblelang.batest.IrAssertionChecker;
import org.babblelang.common.TestOnly;
import org.babblelang.compiler.BabbleCompiler;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.SourceLookup;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.EngineDiagnostics;
import org.babblelang.engine.ExecutionInterruptedError;
import org.babblelang.engine.MapModuleSource;
import org.babblelang.ir.IrSnapshot;
import org.babblelang.ir.IrTier;
import org.babblelang.runtime.wasm.WasmExecWorker;

/**
 * Evaluates a parsed {@link BatestFile} across requested {@link CribMode}s with per-(case, mode)
 * thread-group isolation, timeout watchdogs, IR assertion checks, and automatic cross-mode
 * differential parity diffing ({@code BIP041-D2}, {@code BIP041-D7}, {@code BIP041-D8}).
 */
public final class CribEvaluator {

    private static final AtomicInteger TRIAL_GROUP_SEQ = new AtomicInteger();
    private static final long INTERRUPT_GRACE_MS = 250L;
    private static final long STRAY_THREAD_GRACE_MS = 50L;

    public record EvalResult(CribProtocol.TrialResponse response, String poisonReason) {}

    private final WasmExecWorker wasmWorker;

    public CribEvaluator(WasmExecWorker wasmWorker) {
        this.wasmWorker = wasmWorker;
    }

    public static boolean isAsmVerifyAvailable() {
        // JDK 25 java.lang.classfile.ClassFile.verify is always built into java.base (BIP018).
        return true;
    }

    /** Evaluates a {@link CribProtocol.TrialRequest} inside the current worker JVM. */
    public EvalResult evaluate(CribProtocol.TrialRequest req) {
        Trial trial = begin(req);
        if (trial.early() != null) {
            return trial.early();
        }
        for (int i = 0; i < trial.windows().size(); i++) {
            trial.runWindow(i);
        }
        return trial.finish();
    }

    /**
     * Result of running one suite {@code .batest.md} file during a baseline pass ({@code
     * BIP041-I6}).
     */
    public record BaselineFileResult(int casesRun, String parseError, String poisonReason) {}

    /**
     * Runs every case of one baseline {@code .batest.md} file in {@code mode} inside isolated
     * thread groups with per-case timeouts, skipping behavioral/IR diffing ({@code BIP041-I6}).
     */
    public BaselineFileResult runBaselineFile(
            String batestContent,
            String sourceName,
            CribMode mode,
            boolean verify,
            long timeoutMs,
            boolean forcePortable) {
        BatestFile file;
        try {
            file =
                    BatestParser.parseString(
                            batestContent, sourceName, BatestParser.ParseOptions.RELAXED);
        } catch (IllegalArgumentException e) {
            return new BaselineFileResult(
                    0, "Baseline file " + sourceName + " failed to parse: " + e.getMessage(), null);
        }
        String poison = null;
        List<BatestFile.BatestCase> cases = file.cases();
        int parallelism =
                mode == CribMode.INTERPRET || cases.size() <= 1
                        ? 1
                        : Math.min(4, Math.max(1, Runtime.getRuntime().availableProcessors()));
        if (parallelism <= 1) {
            int casesRun = 0;
            for (BatestFile.BatestCase testCase : cases) {
                if (poison != null && poison.startsWith("Uninterruptible")) {
                    break;
                }
                String casePoison =
                        executeBaselineCase(file, testCase, mode, verify, timeoutMs, forcePortable);
                casesRun++;
                if (casePoison != null && poison == null) {
                    poison = casePoison;
                }
            }
            return new BaselineFileResult(casesRun, null, poison);
        }

        // Compiled modes (O0/O1/O2) are thread-safe (matching Surefire's concurrent
        // BatestTestCase);
        // run a file's cases concurrently on a small bounded pool and join all before returning.
        AtomicInteger next = new AtomicInteger(0);
        AtomicInteger ran = new AtomicInteger(0);
        AtomicReference<String> sharedPoison = new AtomicReference<>();
        Thread[] workers = new Thread[Math.min(parallelism, cases.size())];
        for (int t = 0; t < workers.length; t++) {
            workers[t] =
                    new Thread(
                            () -> {
                                while (true) {
                                    String p = sharedPoison.get();
                                    if (p != null && p.startsWith("Uninterruptible")) {
                                        return;
                                    }
                                    int idx = next.getAndIncrement();
                                    if (idx >= cases.size()) {
                                        return;
                                    }
                                    String casePoison =
                                            executeBaselineCase(
                                                    file,
                                                    cases.get(idx),
                                                    mode,
                                                    verify,
                                                    timeoutMs,
                                                    forcePortable);
                                    ran.incrementAndGet();
                                    if (casePoison != null) {
                                        sharedPoison.compareAndSet(null, casePoison);
                                    }
                                }
                            },
                            "crib-base-pool-" + t);
            workers[t].setDaemon(true);
            workers[t].start();
        }
        for (Thread w : workers) {
            try {
                w.join();
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
        }
        return new BaselineFileResult(ran.get(), null, sharedPoison.get());
    }

    private String executeBaselineCase(
            BatestFile file,
            BatestFile.BatestCase testCase,
            CribMode mode,
            boolean verify,
            long timeoutMs,
            boolean forcePortable) {
        ThreadGroup group = new ThreadGroup("crib-base-" + TRIAL_GROUP_SEQ.incrementAndGet());
        AtomicReference<String> poisonRef = new AtomicReference<>();
        ClassLoader baseTccl = CribEvaluator.class.getClassLoader();
        Boolean verifyOverride =
                (mode == CribMode.INTERPRET || mode == CribMode.BABBLEBABBLE) ? null : verify;

        Thread execThread =
                new Thread(
                        group,
                        () -> {
                            Thread.currentThread().setContextClassLoader(baseTccl);
                            try {
                                BatestRunner.runWithIr(
                                        file,
                                        testCase,
                                        mode.engineMode(),
                                        mode.optLevelOrNull(),
                                        verifyOverride,
                                        forcePortable);
                            } catch (ExecutionInterruptedError ignored) {
                                // Handled by timeout below.
                            } catch (OutOfMemoryError oom) {
                                poisonRef.compareAndSet(null, "OutOfMemoryError during baseline");
                            } catch (Throwable ignored) {
                                // Baseline only observes coverage; runtime errors don't abort it.
                            } finally {
                                Thread.currentThread().setContextClassLoader(baseTccl);
                                Thread.interrupted();
                            }
                        },
                        "crib-base-" + mode.label());
        execThread.setDaemon(true);
        execThread.start();

        try {
            execThread.join(timeoutMs);
            if (execThread.isAlive()) {
                execThread.interrupt();
                execThread.join(INTERRUPT_GRACE_MS);
                if (execThread.isAlive()) {
                    poisonRef.compareAndSet(
                            null,
                            "Uninterruptible timed-out thread in baseline "
                                    + mode.label()
                                    + " after "
                                    + timeoutMs
                                    + "ms");
                }
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            execThread.interrupt();
        }

        String strayPoison = auditAndCleanThreadGroup(group, execThread);
        if (strayPoison != null) {
            poisonRef.compareAndSet(null, strayPoison);
        }
        return poisonRef.get();
    }

    /**
     * Marks the end of a probed {@code (case, mode)} window ({@code BIP041-D11}). The coordinator's
     * debugger keeps a non-suspending breakpoint here: the worker calls it on the evaluator thread
     * once the window's trial thread is done, so the agent queues its event after every hit of the
     * window. Without a debugger, it is a plain empty call.
     */
    public static void probeWindowClose() {
        // Intentionally empty: only its breakpoint matters.
    }

    /**
     * Loads and links {@code classNames} without initializing them, so the debugger can set
     * breakpoints in classes the trial hasn't used yet while static initializers still run at first
     * use ({@code BIP041-D11}). HotSpot links a class to answer {@code getDeclaredMethods()}.
     *
     * @return the classes that could not be loaded
     */
    public static List<String> preload(List<String> classNames) {
        List<String> failed = new ArrayList<>();
        ClassLoader loader = CribEvaluator.class.getClassLoader();
        for (String name : classNames) {
            try {
                var unused = Class.forName(name, false, loader).getDeclaredMethods();
            } catch (Throwable t) {
                failed.add(name);
            }
        }
        return failed;
    }

    /** One {@code (case, mode)} window of a trial. */
    public record Window(int caseIndex, String caseName, CribMode mode) {}

    /**
     * Starts a trial: parses the payload and lists its windows, or returns the early response
     * (parse error, empty filter match, missing {@code asm-util}) as {@link Trial#early()}.
     */
    public Trial begin(CribProtocol.TrialRequest req) {
        long startNanos = System.nanoTime();
        List<String> requestedLabels = req.modes().stream().map(CribMode::label).toList();

        BatestFile file;
        try {
            BatestParser.ParseOptions parseOpts =
                    req.strict()
                            ? BatestParser.ParseOptions.STRICT
                            : BatestParser.ParseOptions.RELAXED;
            file = BatestParser.parseString(req.batestContent(), req.sourceName(), parseOpts);
        } catch (IllegalArgumentException e) {
            return Trial.early(earlyFailure(req, requestedLabels, startNanos, e.getMessage()));
        }

        BatestFilter filter = BatestFilter.parse(req.filter());
        List<BatestFile.BatestCase> matchedCases = new ArrayList<>();
        for (BatestFile.BatestCase tc : file.cases()) {
            if (filter.matches(file, tc)) {
                matchedCases.add(tc);
            }
        }
        if (filter.isActive() && matchedCases.isEmpty()) {
            return Trial.early(
                    earlyFailure(
                            req,
                            requestedLabels,
                            startNanos,
                            "Filter matched zero cases: " + req.filter()));
        }

        return new Trial(this, req, file, matchedCases, requestedLabels, startNanos);
    }

    private static EvalResult earlyFailure(
            CribProtocol.TrialRequest req,
            List<String> requestedLabels,
            long startNanos,
            String message) {
        long elapsedMs = nanosToMs(System.nanoTime() - startNanos);
        return new EvalResult(
                new CribProtocol.TrialResponse(
                        false,
                        elapsedMs,
                        requestedLabels,
                        req.verify(),
                        req.parity(),
                        req.strict(),
                        false,
                        null,
                        message,
                        null,
                        List.of()),
                null);
    }

    /**
     * The budgets of {@code BatestParser}'s strict mode that {@code content} exceeds, empty when it
     * can be committed as is ({@code BIP041-D17}).
     */
    public static List<String> budgetViolations(String content, String sourceName) {
        try {
            BatestParser.parseString(content, sourceName, BatestParser.ParseOptions.STRICT);
            return List.of();
        } catch (IllegalArgumentException e) {
            return List.of(String.valueOf(e.getMessage()));
        }
    }

    /** A trial in progress, evaluated one window at a time. */
    public static final class Trial {
        private final CribEvaluator evaluator;
        private final CribProtocol.TrialRequest req;
        private final BatestFile file;
        private final List<BatestFile.BatestCase> cases;
        private final List<String> requestedLabels;
        private final long startNanos;
        private final List<Window> windows = new ArrayList<>();
        private final List<Map<String, CribProtocol.ModeVerdict>> verdicts = new ArrayList<>();
        private final EvalResult early;
        private String poisonReason;

        private Trial(EvalResult early) {
            this.evaluator = null;
            this.req = null;
            this.file = null;
            this.cases = List.of();
            this.requestedLabels = List.of();
            this.startNanos = 0L;
            this.early = early;
        }

        private Trial(
                CribEvaluator evaluator,
                CribProtocol.TrialRequest req,
                BatestFile file,
                List<BatestFile.BatestCase> cases,
                List<String> requestedLabels,
                long startNanos) {
            this.evaluator = evaluator;
            this.req = req;
            this.file = file;
            this.cases = cases;
            this.requestedLabels = requestedLabels;
            this.startNanos = startNanos;
            this.early = null;
            for (BatestFile.BatestCase tc : cases) {
                verdicts.add(new LinkedHashMap<>());
                for (CribMode mode : req.modes()) {
                    windows.add(new Window(tc.index(), tc.name(), mode));
                }
            }
        }

        static Trial early(EvalResult early) {
            return new Trial(early);
        }

        /** The early response when the trial could not start, else {@code null}. */
        public EvalResult early() {
            return early;
        }

        /** The trial's windows, cases in file order and modes in request order. */
        public List<Window> windows() {
            return windows;
        }

        /** The poison reason recorded so far, or {@code null}. */
        public String poisonReason() {
            return poisonReason;
        }

        /** Runs window {@code i} and records its verdict. */
        public CribProtocol.ModeVerdict runWindow(int i) {
            int modeCount = req.modes().size();
            BatestFile.BatestCase testCase = cases.get(i / modeCount);
            CribMode mode = req.modes().get(i % modeCount);
            Map<String, CribProtocol.ModeVerdict> modeVerdicts = verdicts.get(i / modeCount);
            CribProtocol.ModeVerdict verdict;
            if (poisonReason != null && poisonReason.startsWith("Uninterruptible")) {
                // An uninterruptible infinite loop is already spinning in this worker JVM;
                // abort remaining modes promptly so the coordinator can destroyForcibly().
                verdict =
                        new CribProtocol.ModeVerdict(
                                CribProtocol.STATUS_WORKER_CRASHED,
                                null,
                                "",
                                "",
                                "Skipped because an earlier mode left an uninterruptible timed-out"
                                        + " thread",
                                null,
                                List.of(),
                                null,
                                0L);
            } else {
                ModeExecution exec = evaluator.executeSingleMode(file, testCase, mode, req);
                verdict = exec.verdict();
                if (exec.poisonReason() != null && poisonReason == null) {
                    poisonReason = exec.poisonReason();
                }
            }
            modeVerdicts.put(mode.label(), verdict);
            return verdict;
        }

        /** Compares the modes of every case and builds the trial's response. */
        public EvalResult finish() {
            if (early != null) {
                return early;
            }
            List<CribProtocol.CaseVerdict> caseVerdicts = new ArrayList<>(cases.size());
            int passedCases = 0;
            int failedCases = 0;
            int parityDivergences = 0;
            int internalCrashes = 0;
            int timeouts = 0;

            for (int c = 0; c < cases.size(); c++) {
                BatestFile.BatestCase testCase = cases.get(c);
                Map<String, CribProtocol.ModeVerdict> modeVerdicts = verdicts.get(c);
                boolean casePassed = modeVerdicts.size() == req.modes().size();
                for (CribProtocol.ModeVerdict verdict : modeVerdicts.values()) {
                    switch (verdict.status()) {
                        case CribProtocol.STATUS_PASS,
                                CribProtocol.STATUS_SKIPPED_NON_PORTABLE -> {}
                        case CribProtocol.STATUS_INTERNAL_CRASH -> {
                            casePassed = false;
                            internalCrashes++;
                        }
                        case CribProtocol.STATUS_TIMEOUT -> {
                            casePassed = false;
                            timeouts++;
                        }
                        default -> casePassed = false;
                    }
                }

                boolean parityOk = true;
                String parityDiff = null;
                if (req.parity()) {
                    parityDiff =
                            computeParityDiff(
                                    acceptDeclaredErrors(modeVerdicts, testCase.expectedError()),
                                    testCase.backendScopedChannels());
                    if (parityDiff != null) {
                        parityOk = false;
                        casePassed = false;
                        parityDivergences++;
                    }
                }

                if (casePassed) {
                    passedCases++;
                } else {
                    failedCases++;
                }
                caseVerdicts.add(
                        new CribProtocol.CaseVerdict(
                                testCase.name(),
                                testCase.index(),
                                testCase.line(),
                                casePassed,
                                parityOk,
                                parityDiff,
                                modeVerdicts));
            }

            long elapsedMs = nanosToMs(System.nanoTime() - startNanos);
            boolean allOk = failedCases == 0;
            CribProtocol.TrialSummary summary =
                    new CribProtocol.TrialSummary(
                            cases.size(),
                            passedCases,
                            failedCases,
                            parityDivergences,
                            internalCrashes,
                            timeouts);
            CribProtocol.TrialResponse response =
                    new CribProtocol.TrialResponse(
                            allOk,
                            elapsedMs,
                            requestedLabels,
                            req.verify(),
                            req.parity(),
                            req.strict(),
                            poisonReason != null,
                            poisonReason,
                            null,
                            summary,
                            caseVerdicts);
            return new EvalResult(response, poisonReason);
        }
    }

    record ModeExecution(CribProtocol.ModeVerdict verdict, String poisonReason) {}

    ModeExecution executeSingleMode(
            BatestFile file,
            BatestFile.BatestCase testCase,
            CribMode mode,
            CribProtocol.TrialRequest req) {
        long startNanos = System.nanoTime();
        if (mode.isWasm()) {
            return executeWasmMode(file, testCase, mode, req, startNanos);
        }

        ThreadGroup group = new ThreadGroup("crib-trial-" + TRIAL_GROUP_SEQ.incrementAndGet());
        AtomicReference<CribProtocol.ModeVerdict> verdictRef = new AtomicReference<>();
        AtomicReference<String> poisonRef = new AtomicReference<>();
        ClassLoader baseTccl = CribEvaluator.class.getClassLoader();

        Thread execThread =
                new Thread(
                        group,
                        () -> {
                            Thread.currentThread().setContextClassLoader(baseTccl);
                            try {
                                verdictRef.set(runJvmMode(file, testCase, mode, req, startNanos));
                            } catch (ExecutionInterruptedError interrupted) {
                                long ms = nanosToMs(System.nanoTime() - startNanos);
                                verdictRef.set(
                                        new CribProtocol.ModeVerdict(
                                                CribProtocol.STATUS_TIMEOUT,
                                                null,
                                                "",
                                                "",
                                                "Timed out after " + req.timeoutMs() + "ms",
                                                null,
                                                List.of(),
                                                null,
                                                ms));
                            } catch (OutOfMemoryError oom) {
                                long ms = nanosToMs(System.nanoTime() - startNanos);
                                poisonRef.compareAndSet(null, "OutOfMemoryError during evaluation");
                                verdictRef.set(
                                        new CribProtocol.ModeVerdict(
                                                CribProtocol.STATUS_INTERNAL_CRASH,
                                                BatestRunner.Kind.INTERNAL_CRASH.name(),
                                                "",
                                                "",
                                                null,
                                                "INTERNAL_CRASH",
                                                List.of(),
                                                stackTrace(oom),
                                                ms));
                            } catch (Throwable t) {
                                long ms = nanosToMs(System.nanoTime() - startNanos);
                                verdictRef.set(
                                        new CribProtocol.ModeVerdict(
                                                CribProtocol.STATUS_INTERNAL_CRASH,
                                                BatestRunner.Kind.INTERNAL_CRASH.name(),
                                                "",
                                                "",
                                                null,
                                                "INTERNAL_CRASH",
                                                List.of(),
                                                stackTrace(t),
                                                ms));
                            } finally {
                                Thread.currentThread().setContextClassLoader(baseTccl);
                                // Clear interrupt status on the worker thread before exiting.
                                Thread.interrupted();
                            }
                        },
                        "crib-exec-" + mode.label());
        execThread.setDaemon(true);
        execThread.start();

        boolean timedOut = false;
        try {
            execThread.join(req.timeoutMs());
            if (execThread.isAlive()) {
                timedOut = true;
                execThread.interrupt();
                execThread.join(INTERRUPT_GRACE_MS);
                if (execThread.isAlive()) {
                    poisonRef.compareAndSet(
                            null,
                            "Uninterruptible timed-out thread in "
                                    + mode.label()
                                    + " after "
                                    + req.timeoutMs()
                                    + "ms");
                }
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            execThread.interrupt();
            timedOut = true;
        }

        // Audit any stray threads spawned inside the trial's ThreadGroup.
        String strayPoison = auditAndCleanThreadGroup(group, execThread);
        if (strayPoison != null) {
            poisonRef.compareAndSet(null, strayPoison);
        }

        CribProtocol.ModeVerdict verdict = verdictRef.get();
        if (verdict == null
                || (timedOut && !CribProtocol.STATUS_TIMEOUT.equals(verdict.status()))) {
            long ms = nanosToMs(System.nanoTime() - startNanos);
            verdict =
                    new CribProtocol.ModeVerdict(
                            CribProtocol.STATUS_TIMEOUT,
                            null,
                            "",
                            "",
                            "Timed out after " + req.timeoutMs() + "ms",
                            null,
                            List.of(),
                            null,
                            ms);
        }
        return new ModeExecution(verdict, poisonRef.get());
    }

    private static String auditAndCleanThreadGroup(ThreadGroup group, Thread execThread) {
        int active = group.activeCount();
        if (active == 0) {
            return null;
        }
        Thread[] snapshot = new Thread[active + 8];
        int count = group.enumerate(snapshot, true);
        boolean foundStray = false;
        for (int i = 0; i < count; i++) {
            Thread t = snapshot[i];
            if (t != null && t != execThread && t.isAlive()) {
                foundStray = true;
                t.interrupt();
            }
        }
        if (!foundStray) {
            return null;
        }
        long deadline = System.nanoTime() + STRAY_THREAD_GRACE_MS * 1_000_000L;
        while (System.nanoTime() < deadline) {
            boolean anyAlive = false;
            for (int i = 0; i < count; i++) {
                Thread t = snapshot[i];
                if (t != null && t != execThread && t.isAlive()) {
                    anyAlive = true;
                    break;
                }
            }
            if (!anyAlive) {
                break;
            }
            try {
                Thread.sleep(5);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return "Trial spawned stray background thread(s) in " + group.getName();
    }

    private CribProtocol.ModeVerdict runJvmMode(
            BatestFile file,
            BatestFile.BatestCase testCase,
            CribMode mode,
            CribProtocol.TrialRequest req,
            long startNanos) {
        BatestRunner.RunResult run =
                BatestRunner.runWithIr(
                        file,
                        testCase,
                        mode.engineMode(),
                        mode.optLevelOrNull(),
                        (mode == CribMode.INTERPRET || mode == CribMode.BABBLEBABBLE)
                                ? null
                                : req.verify(),
                        req.forcePortable());
        BatestRunner.CaseOutcome outcome = run.outcome();
        long elapsedMs = nanosToMs(System.nanoTime() - startNanos);

        if (outcome.kind() == BatestRunner.Kind.INTERNAL_CRASH) {
            return new CribProtocol.ModeVerdict(
                    CribProtocol.STATUS_INTERNAL_CRASH,
                    outcome.kind().name(),
                    outcome.stdout(),
                    outcome.stderr(),
                    outcome.error(),
                    "INTERNAL_CRASH",
                    List.of(),
                    stackTrace(outcome.crash()),
                    elapsedMs);
        }

        String behavioralError = BatestRunner.evaluateBehavioral(testCase, outcome);
        List<String> irErrors = new ArrayList<>();
        if (behavioralError == null
                && req.checkIr()
                && run.compiledMode()
                && !testCase.irExpectations().isEmpty()) {
            List<IrAssertionChecker.IrMismatch> mismatches =
                    IrAssertionChecker.checkAll(
                            testCase.irExpectations(), run.capturedIr(), run.activeOptLevel());
            for (IrAssertionChecker.IrMismatch m : mismatches) {
                irErrors.add(m.message());
            }
        }
        if (behavioralError == null && req.checkIr()) {
            irErrors.addAll(HirEquivalenceChecker.checkAll(run));
        }
        if (behavioralError == null
                && (testCase.expectedDiagnostic() != null
                        || !testCase.stacktraceExpectations().isEmpty())) {
            for (BatestBlockParsers.GoldenMismatch m :
                    BatestBlockParsers.checkDiagnosticsAndStacktraces(
                            testCase, outcome, run.activeOptLevel(), run.compiledMode())) {
                irErrors.add(m.message());
            }
        }

        boolean passed = behavioralError == null && irErrors.isEmpty();
        return new CribProtocol.ModeVerdict(
                passed ? CribProtocol.STATUS_PASS : CribProtocol.STATUS_FAIL,
                outcome.kind().name(),
                outcome.stdout(),
                outcome.stderr(),
                outcome.error(),
                behavioralError,
                irErrors,
                null,
                elapsedMs);
    }

    private ModeExecution executeWasmMode(
            BatestFile file,
            BatestFile.BatestCase testCase,
            CribMode mode,
            CribProtocol.TrialRequest req,
            long startNanos) {
        if (wasmWorker == null || !WasmExecWorker.isNodeAvailable()) {
            long ms = nanosToMs(System.nanoTime() - startNanos);
            return new ModeExecution(
                    new CribProtocol.ModeVerdict(
                            CribProtocol.STATUS_FAIL,
                            null,
                            "",
                            "",
                            "Node.js runtime unavailable for " + mode.label(),
                            "Node.js runtime unavailable for " + mode.label(),
                            List.of(),
                            null,
                            ms),
                    null);
        }
        if (testCase.session()) {
            long ms = nanosToMs(System.nanoTime() - startNanos);
            return new ModeExecution(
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
            BabbleScriptEngine engine =
                    (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
            engine.put(BabbleScriptEngine.MODE, "compile");
            engine.put(BabbleCompiler.OPT_LEVEL, mode.optLevel());
            engine.put(BabbleCompiler.VERIFY, req.verify());

            Map<String, String> effectiveModules = file.modules();
            if (!testCase.caseModules().isEmpty()) {
                Map<String, String> merged = new LinkedHashMap<>(file.modules());
                merged.putAll(testCase.caseModules());
                effectiveModules = merged;
            }
            engine.put(BabbleScriptEngine.MODULE_SOURCE, new MapModuleSource(effectiveModules));

            StringWriter errWriter = new StringWriter();
            engine.getContext().setErrorWriter(errWriter);

            String source =
                    file.preamble().isEmpty()
                            ? testCase.code()
                            : file.preamble() + "\n" + testCase.code();
            Map<String, String> sourceTexts = new LinkedHashMap<>(effectiveModules);
            sourceTexts.put("<input>", source);
            SourceLookup lookup =
                    SourceLookup.ofMap(sourceTexts)
                            .orElse(
                                    EngineDiagnostics.standardLibrarySourceLookup(
                                            CompilationTarget.WASM_JS));
            List<Diagnostic> capturedDiags = new ArrayList<>();
            List<String> suppressedSummaries = new ArrayList<>();
            engine.getContext()
                    .setAttribute(
                            EngineDiagnostics.SOURCE_LOOKUP,
                            lookup,
                            javax.script.ScriptContext.ENGINE_SCOPE);
            engine.getContext()
                    .setAttribute(
                            EngineDiagnostics.DIAGNOSTIC_CAPTURE,
                            capturedDiags,
                            javax.script.ScriptContext.ENGINE_SCOPE);
            engine.getContext()
                    .setAttribute(
                            EngineDiagnostics.SUPPRESS_ERROR_WRITER,
                            Boolean.TRUE,
                            javax.script.ScriptContext.ENGINE_SCOPE);
            engine.getContext()
                    .setAttribute(
                            EngineDiagnostics.SUPPRESSED_SUMMARY_CAPTURE,
                            suppressedSummaries,
                            javax.script.ScriptContext.ENGINE_SCOPE);

            List<BabbleScriptEngine.HirProgramModule> hirMods;
            try {
                hirMods = engine.compileSourceToHir(source, "<input>", CompilationTarget.WASM_JS);
            } catch (Throwable t) {
                boolean hasWarnings = BatestBlockParsers.hasCompilerWarnings(capturedDiags);
                List<Diagnostic> diags =
                        BatestBlockParsers.combineCompileDiagnostics(capturedDiags, t);
                String renderedDiag =
                        BatestBlockParsers.renderRichPlain(diags, lookup, suppressedSummaries);
                BatestRunner.CaseOutcome base = BatestRunner.classifyFailure(t, List.of(), "");
                BatestRunner.CaseOutcome outcome =
                        new BatestRunner.CaseOutcome(
                                base.kind(),
                                base.text(),
                                base.stdout(),
                                BatestRunner.normalizeStdout(errWriter.toString()),
                                base.error(),
                                base.crash(),
                                renderedDiag,
                                List.of(),
                                true,
                                hasWarnings);
                List<String> diagErrors = new ArrayList<>();
                if (BatestRunner.evaluateBehavioral(testCase, outcome, BatestFile.Backend.WASM)
                        == null) {
                    for (BatestBlockParsers.GoldenMismatch m :
                            BatestBlockParsers.checkWasmDiagnosticsAndStacktraces(
                                    testCase, outcome, mode.optLevel(), false)) {
                        diagErrors.add(m.message());
                    }
                }
                return new ModeExecution(
                        toModeVerdict(testCase, outcome, diagErrors, startNanos), null);
            }

            boolean hasWarnings = BatestBlockParsers.hasCompilerWarnings(capturedDiags);
            List<WasmProgramLinker.ModuleInput> inputs =
                    hirMods.stream()
                            .map(m ->
                                    new WasmProgramLinker.ModuleInput(
                                            m.id().key(),
                                            m.id().displayName(),
                                            m.hir(),
                                            m.staticImportKeys()))
                            .toList();
            WasmCompiler.Options opts =
                    new WasmCompiler.Options(
                                    CompilationTarget.WASM_JS,
                                    req.verify(),
                                    false,
                                    false,
                                    false,
                                    false,
                                    true,
                                    mode.optLevel())
                            .withEmitJsGlue(false)
                            .withOmitNameSection(true)
                            .withVerifyUserOnly(true);
            WasmCompiler.CompileResult compiled = WasmCompiler.compile(inputs, opts, "case.wasm");
            if (!compiled.ok()) {
                boolean expectsWat =
                        testCase.irExpectations().stream().anyMatch(e -> e.tier() == IrTier.WAT);
                boolean expectsWasmOutcome = !testCase.wasmOnly().isEmpty();
                long ms = nanosToMs(System.nanoTime() - startNanos);
                if (expectsWat || expectsWasmOutcome) {
                    String err =
                            "Case declares "
                                    + (expectsWat ? "wat expectations" : "backend:wasm blocks")
                                    + " but failed Wasm portability: "
                                    + compiled.portabilityErrors();
                    return new ModeExecution(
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
                return new ModeExecution(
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

            WasmExecWorker.RunOutcome run =
                    wasmWorker.runJs(
                            compiled.wasmBytes(),
                            compiled.debugMetadata(),
                            List.of(),
                            req.timeoutMs());
            if (run.timedOut()) {
                long ms = nanosToMs(System.nanoTime() - startNanos);
                return new ModeExecution(
                        new CribProtocol.ModeVerdict(
                                CribProtocol.STATUS_TIMEOUT,
                                null,
                                BatestRunner.normalizeStdout(run.stdout()),
                                run.stderr(),
                                run.error(),
                                null,
                                List.of(),
                                null,
                                ms),
                        null);
            }

            BatestRunner.CaseOutcome outcome =
                    toWasmCaseOutcome(run, capturedDiags, suppressedSummaries, lookup, hasWarnings);
            List<String> irErrors = new ArrayList<>();
            String behavioralError =
                    BatestRunner.evaluateBehavioral(testCase, outcome, BatestFile.Backend.WASM);
            if (behavioralError == null) {
                for (BatestBlockParsers.GoldenMismatch m :
                        BatestBlockParsers.checkWasmDiagnosticsAndStacktraces(
                                testCase, outcome, mode.optLevel(), false)) {
                    irErrors.add(m.message());
                }
            }
            if (behavioralError == null && req.checkIr()) {
                List<BatestFile.IrExpectation> watExps =
                        testCase.irExpectations().stream()
                                .filter(e -> e.tier() == IrTier.WAT)
                                .toList();
                if (!watExps.isEmpty()) {
                    IrSnapshot watSnap =
                            new IrSnapshot(
                                    IrTier.WAT,
                                    null,
                                    "case.wasm",
                                    mode.optLevel(),
                                    IrSnapshot.STAGE_FINAL,
                                    WatPrinter.asDumpable(compiled.module()));
                    for (IrAssertionChecker.IrMismatch m :
                            IrAssertionChecker.checkAll(
                                    watExps, List.of(watSnap), mode.optLevel())) {
                        irErrors.add(m.message());
                    }
                }
            }
            return new ModeExecution(toModeVerdict(testCase, outcome, irErrors, startNanos), null);
        } catch (OutOfMemoryError oom) {
            long ms = nanosToMs(System.nanoTime() - startNanos);
            return new ModeExecution(
                    new CribProtocol.ModeVerdict(
                            CribProtocol.STATUS_INTERNAL_CRASH,
                            BatestRunner.Kind.INTERNAL_CRASH.name(),
                            "",
                            "",
                            null,
                            "INTERNAL_CRASH",
                            List.of(),
                            stackTrace(oom),
                            ms),
                    "OutOfMemoryError during Wasm compilation");
        } catch (Throwable t) {
            long ms = nanosToMs(System.nanoTime() - startNanos);
            return new ModeExecution(
                    new CribProtocol.ModeVerdict(
                            CribProtocol.STATUS_INTERNAL_CRASH,
                            BatestRunner.Kind.INTERNAL_CRASH.name(),
                            "",
                            "",
                            null,
                            "INTERNAL_CRASH",
                            List.of(),
                            stackTrace(t),
                            ms),
                    null);
        }
    }

    static CribProtocol.ModeVerdict toModeVerdict(
            BatestFile.BatestCase testCase,
            BatestRunner.CaseOutcome outcome,
            List<String> irErrors,
            long startNanos) {
        long ms = nanosToMs(System.nanoTime() - startNanos);
        if (outcome.kind() == BatestRunner.Kind.INTERNAL_CRASH) {
            return new CribProtocol.ModeVerdict(
                    CribProtocol.STATUS_INTERNAL_CRASH,
                    outcome.kind().name(),
                    outcome.stdout(),
                    outcome.stderr(),
                    outcome.error(),
                    "INTERNAL_CRASH",
                    List.of(),
                    stackTrace(outcome.crash()),
                    ms);
        }
        String behavioralError =
                BatestRunner.evaluateBehavioral(testCase, outcome, BatestFile.Backend.WASM);
        boolean passed = behavioralError == null && irErrors.isEmpty();
        return new CribProtocol.ModeVerdict(
                passed ? CribProtocol.STATUS_PASS : CribProtocol.STATUS_FAIL,
                outcome.kind().name(),
                outcome.stdout(),
                outcome.stderr(),
                outcome.error(),
                behavioralError,
                irErrors,
                null,
                ms);
    }

    private static BatestRunner.CaseOutcome toWasmCaseOutcome(
            WasmExecWorker.RunOutcome run,
            List<Diagnostic> capturedDiags,
            List<String> suppressedSummaries,
            SourceLookup lookup,
            boolean hasWarnings) {
        String normOut = BatestRunner.normalizeStdout(run.stdout());
        String normErr = BatestRunner.normalizeStdout(run.stderr());
        String renderedDiag =
                BatestBlockParsers.renderRichPlain(capturedDiags, lookup, suppressedSummaries);
        if (run.ok()) {
            return new BatestRunner.CaseOutcome(
                    BatestRunner.Kind.OK,
                    normOut,
                    normOut,
                    normErr,
                    null,
                    null,
                    renderedDiag,
                    List.of(),
                    false,
                    hasWarnings);
        }
        String rawErr = run.error() != null ? run.error() : "Uncaught Babble exception";
        String normalizedErr;
        if (rawErr.contains("Maximum call stack size exceeded")) {
            normalizedErr = "Stack overflow";
        } else {
            normalizedErr =
                    BatestRunner.normalizeMessage(
                            rawErr.replaceAll("mem:(?:case\\.ba|<input>)#[^, )]+", "T#"));
        }
        List<org.babblelang.common.BabbleFrame> frames =
                run.frames() != null ? run.frames() : List.of();
        return new BatestRunner.CaseOutcome(
                BatestRunner.Kind.USER_ERROR,
                normalizedErr,
                normOut,
                normErr,
                normalizedErr,
                null,
                renderedDiag,
                frames,
                false,
                hasWarnings);
    }

    /**
     * Compares normalized behavioral outcomes across all non-skipped, non-timed-out modes. Returns
     * {@code null} when every executed mode agrees, or a concise diff description otherwise.
     */
    @TestOnly
    static String computeParityDiff(Map<String, CribProtocol.ModeVerdict> verdicts) {
        return computeParityDiff(verdicts, Set.of());
    }

    /**
     * The parity divergence across {@code verdicts}, or {@code null}. Channels a case gives
     * backend-scoped blocks ({@code BIP029-D11}) are expected to differ between the JVM and Wasm:
     * each backend's modes must still agree among themselves on every channel, while JVM-vs-Wasm
     * agreement is checked on the other channels only.
     */
    static String computeParityDiff(
            Map<String, CribProtocol.ModeVerdict> verdicts, Set<String> backendScopedChannels) {
        if (backendScopedChannels.isEmpty()) {
            return diffOutcomes(verdicts, Set.of());
        }
        Map<String, CribProtocol.ModeVerdict> jvm = new LinkedHashMap<>();
        Map<String, CribProtocol.ModeVerdict> wasm = new LinkedHashMap<>();
        for (Map.Entry<String, CribProtocol.ModeVerdict> e : verdicts.entrySet()) {
            (e.getKey().startsWith("wasm") ? wasm : jvm).put(e.getKey(), e.getValue());
        }
        String diff = diffOutcomes(jvm, Set.of());
        if (diff == null) {
            diff = diffOutcomes(wasm, Set.of());
        }
        return diff != null ? diff : diffOutcomes(verdicts, backendScopedChannels);
    }

    /**
     * {@code verdicts} for the parity check of a case with an {@code error-any} block ({@code
     * BIP096-D7}): modes that end with different errors agree when the block declares every one of
     * them. An undeclared error keeps its text, and still diverges.
     */
    static Map<String, CribProtocol.ModeVerdict> acceptDeclaredErrors(
            Map<String, CribProtocol.ModeVerdict> verdicts, BatestFile.TextExpectation expected) {
        if (expected == null || !expected.anyOf()) {
            return verdicts;
        }
        Map<String, CribProtocol.ModeVerdict> out = new LinkedHashMap<>();
        for (Map.Entry<String, CribProtocol.ModeVerdict> e : verdicts.entrySet()) {
            CribProtocol.ModeVerdict v = e.getValue();
            boolean declared = v.error() != null && expected.matches(v.error());
            out.put(
                    e.getKey(),
                    !declared
                            ? v
                            : new CribProtocol.ModeVerdict(
                                    v.status(),
                                    v.kind(),
                                    v.stdout(),
                                    v.stderr(),
                                    "any of <" + expected.text() + ">",
                                    v.behavioralError(),
                                    v.irErrors(),
                                    v.crash(),
                                    v.elapsedMs()));
        }
        return out;
    }

    private static String diffOutcomes(
            Map<String, CribProtocol.ModeVerdict> verdicts, Set<String> ignoredChannels) {
        record OutcomeKey(String kind, String stdout, String stderr, String error) {}

        Map<OutcomeKey, List<String>> groups = new LinkedHashMap<>();
        for (Map.Entry<String, CribProtocol.ModeVerdict> e : verdicts.entrySet()) {
            CribProtocol.ModeVerdict v = e.getValue();
            if (CribProtocol.STATUS_SKIPPED_NON_PORTABLE.equals(v.status())
                    || CribProtocol.STATUS_TIMEOUT.equals(v.status())
                    || CribProtocol.STATUS_WORKER_CRASHED.equals(v.status())
                    || v.kind() == null) {
                continue;
            }
            boolean ignoreError = ignoredChannels.contains("error");
            OutcomeKey key =
                    new OutcomeKey(
                            ignoreError ? null : v.kind(),
                            ignoredChannels.contains("stdout") ? null : v.stdout(),
                            ignoredChannels.contains("stderr") ? null : v.stderr(),
                            ignoreError ? null : v.error());
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(e.getKey());
        }
        if (groups.size() <= 1) {
            return null;
        }
        List<Map.Entry<OutcomeKey, List<String>>> entries = new ArrayList<>(groups.entrySet());
        OutcomeKey first = entries.get(0).getKey();
        OutcomeKey second = entries.get(1).getKey();

        List<String> diffFields = new ArrayList<>();
        if (!Objects.equals(first.kind(), second.kind())) diffFields.add("kind");
        if (!Objects.equals(first.stdout(), second.stdout())) diffFields.add("stdout");
        if (!Objects.equals(first.stderr(), second.stderr())) diffFields.add("stderr");
        if (!Objects.equals(first.error(), second.error())) diffFields.add("error");
        String channel = diffFields.isEmpty() ? "outcome" : String.join("/", diffFields);

        StringBuilder sb = new StringBuilder();
        sb.append(channel).append(" differs: ");
        for (int i = 0; i < entries.size(); i++) {
            if (i > 0) sb.append(" vs ");
            OutcomeKey k = entries.get(i).getKey();
            sb.append(String.join(",", entries.get(i).getValue())).append(" produced <");
            if (diffFields.size() == 1) {
                sb.append(
                        switch (diffFields.get(0)) {
                            case "kind" -> k.kind();
                            case "stdout" -> k.stdout();
                            case "stderr" -> k.stderr();
                            case "error" -> String.valueOf(k.error());
                            default -> k.toString();
                        });
            } else {
                sb.append("kind=")
                        .append(k.kind())
                        .append(", stdout=")
                        .append(k.stdout())
                        .append(", stderr=")
                        .append(k.stderr())
                        .append(", error=")
                        .append(k.error());
            }
            sb.append('>');
        }
        return sb.toString();
    }

    static long nanosToMs(long nanos) {
        return Math.max(0L, nanos / 1_000_000L);
    }

    static String stackTrace(Throwable t) {
        if (t == null) {
            return "";
        }
        StringWriter sw = new StringWriter();
        t.printStackTrace(new PrintWriter(sw));
        return sw.toString();
    }
}
