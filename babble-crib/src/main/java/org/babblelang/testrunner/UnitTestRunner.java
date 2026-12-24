package org.babblelang.testrunner;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import org.babblelang.crib.CribMode;
import org.babblelang.runtime.wasm.WasmExecWorker;
import org.babblelang.testrunner.TestResultModel.CompileErrorInfo;
import org.babblelang.testrunner.TestResultModel.FileReport;
import org.babblelang.testrunner.TestResultModel.RunSnapshot;
import org.babblelang.testrunner.TestResultModel.RunSummary;
import org.babblelang.testrunner.TestResultModel.SuiteResult;
import org.babblelang.testrunner.TestResultModel.TestCaseResult;

/**
 * Orchestrates static discovery, dependency-prioritized scheduling, parallel file execution,
 * streaming progress events, and multi-format reporting ({@code BIP088-D2}, {@code BIP088-D5},
 * {@code BIP088-D8}).
 */
public final class UnitTestRunner implements AutoCloseable {

    /** Streaming progress callbacks delivered during a test run. */
    public interface RunListener {
        default void onRunStarted(
                long runId, List<String> triggeredBy, List<String> orderedFiles) {}

        default void onFileStarted(long runId, String relPath, String priority) {}

        default void onFileFinished(long runId, FileReport report) {}

        default void onRunFinished(long runId, RunSnapshot snapshot) {}
    }

    public static final RunListener NOOP_LISTENER = new RunListener() {};

    private final AtomicLong runIdCounter = new AtomicLong(0L);
    private final List<WasmExecWorker> wasmPool = Collections.synchronizedList(new ArrayList<>());
    private volatile ClassLoader userClassLoader;

    /** Sets an optional target project {@link ClassLoader} exposed to Babble JVM tests. */
    public void setUserClassLoader(ClassLoader classLoader) {
        this.userClassLoader = classLoader;
    }

    /**
     * Executes a single test run synchronously for the given {@code config}.
     *
     * @param config resolved test configuration
     * @param triggeredBy human-readable list of trigger labels or changed relative paths
     * @param changedFiles recently modified files (empty for a fresh CLI run)
     * @param onlyFiles optional explicit subset of files to run (e.g. failed-only rerun); {@code
     *     null} discovers all matching test files
     * @param listener streaming progress listener
     * @param cancelled returns {@code true} if a newer run superseded this one
     * @return immutable run snapshot
     */
    public RunSnapshot run(
            TestConfig config,
            List<String> triggeredBy,
            Set<Path> changedFiles,
            Set<Path> onlyFiles,
            RunListener listener,
            BooleanSupplier cancelled)
            throws IOException {
        RunListener cb = listener != null ? listener : NOOP_LISTENER;
        BooleanSupplier isCancelled = cancelled != null ? cancelled : () -> false;
        long runId = runIdCounter.incrementAndGet();
        String startedAt = Instant.now().toString();
        long startNs = System.nanoTime();

        List<Path> discovered = TestDiscovery.discoverTestFiles(config);
        List<Path> selected;
        Map<Path, String> priorities = new LinkedHashMap<>();

        if (onlyFiles != null && !onlyFiles.isEmpty()) {
            selected = new ArrayList<>();
            for (Path p : discovered) {
                Path norm = p.toAbsolutePath().normalize();
                if (onlyFiles.contains(norm)) {
                    selected.add(norm);
                    priorities.put(norm, "affected");
                }
            }
        } else if (changedFiles != null && !changedFiles.isEmpty()) {
            TestDiscovery.ImportGraph graph =
                    new TestDiscovery.ImportGraph(config.rootDir(), config.searchPaths());
            graph.rebuild(TestDiscovery.discoverAllBabbleFiles(config.rootDir()));
            Set<Path> affected = new LinkedHashSet<>(graph.affectedTests(changedFiles, discovered));
            List<Path> affectedFirst = new ArrayList<>();
            List<Path> rest = new ArrayList<>();
            for (Path p : discovered) {
                Path norm = p.toAbsolutePath().normalize();
                if (affected.contains(norm)) {
                    affectedFirst.add(norm);
                    priorities.put(norm, "affected");
                } else {
                    rest.add(norm);
                    priorities.put(norm, "full");
                }
            }
            if (config.affectedOnly() && !affectedFirst.isEmpty()) {
                selected = affectedFirst;
            } else {
                selected = new ArrayList<>(affectedFirst.size() + rest.size());
                selected.addAll(affectedFirst);
                selected.addAll(rest);
            }
        } else {
            selected = new ArrayList<>(discovered.size());
            for (Path p : discovered) {
                Path norm = p.toAbsolutePath().normalize();
                selected.add(norm);
                priorities.put(norm, "full");
            }
        }

        List<String> relPaths =
                selected.stream()
                        .map(p ->
                                TestDiscovery.safeRelativize(config.rootDir(), p)
                                        .toString()
                                        .replace('\\', '/'))
                        .toList();
        List<String> trig = triggeredBy != null ? List.copyOf(triggeredBy) : List.of();
        cb.onRunStarted(runId, trig, relPaths);

        boolean needsWasm = config.modes().stream().anyMatch(CribMode::isWasm);
        int workerCount = Math.max(1, Math.min(config.workers(), Math.max(1, selected.size())));

        List<UnitTestEvaluator> evaluators = new ArrayList<>(workerCount);
        ClassLoader cl = this.userClassLoader;
        for (int i = 0; i < workerCount; i++) {
            WasmExecWorker ww = null;
            if (needsWasm && WasmExecWorker.isNodeAvailable()) {
                ww = new WasmExecWorker();
                wasmPool.add(ww);
            }
            evaluators.add(new UnitTestEvaluator(ww, cl));
        }

        Map<Integer, FileReport> resultsByIndex = new ConcurrentHashMap<>();
        AtomicInteger nextIndex = new AtomicInteger(0);
        ExecutorService exec =
                Executors.newFixedThreadPool(
                        workerCount,
                        r -> {
                            Thread t = new Thread(r, "babble-test-worker");
                            t.setDaemon(true);
                            return t;
                        });
        try {
            List<Callable<Void>> tasks = new ArrayList<>(workerCount);
            for (int w = 0; w < workerCount; w++) {
                final UnitTestEvaluator evaluator = evaluators.get(w);
                tasks.add(() -> {
                    while (!isCancelled.getAsBoolean()) {
                        int idx = nextIndex.getAndIncrement();
                        if (idx >= selected.size()) {
                            break;
                        }
                        Path file = selected.get(idx);
                        String rel = relPaths.get(idx);
                        String priority = priorities.getOrDefault(file, "full");
                        cb.onFileStarted(runId, rel, priority);
                        FileReport report = evaluator.evaluateFile(file, config, priority);
                        resultsByIndex.put(idx, report);
                        cb.onFileFinished(runId, report);
                    }
                    return null;
                });
            }
            List<Future<Void>> futures = exec.invokeAll(tasks);
            for (Future<Void> f : futures) {
                try {
                    f.get();
                } catch (ExecutionException ee) {
                    Throwable cause = ee.getCause();
                    throw new IOException(
                            "Test worker failed: "
                                    + (cause != null ? cause.getMessage() : ee.getMessage()),
                            cause);
                }
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        } finally {
            exec.shutdownNow();
            closeWasmWorkers();
        }

        List<FileReport> orderedReports = new ArrayList<>(selected.size());
        List<CompileErrorInfo> allCompileErrors = new ArrayList<>();
        for (int i = 0; i < selected.size(); i++) {
            FileReport r = resultsByIndex.get(i);
            if (r != null) {
                orderedReports.add(r);
                allCompileErrors.addAll(r.compileErrors());
            }
        }

        boolean wasCancelled = isCancelled.getAsBoolean();
        long durationMs = Math.max(0L, (System.nanoTime() - startNs) / 1_000_000L);
        String finishedAt = Instant.now().toString();
        RunSummary summary = TestResultModel.summarize(orderedReports);
        String state = wasCancelled ? "cancelled" : "idle";
        List<String> modeLabels = config.modes().stream().map(CribMode::label).toList();

        RunSnapshot snapshot =
                new RunSnapshot(
                        TestResultModel.SCHEMA_VERSION,
                        runId,
                        state,
                        config.rootDir().toString(),
                        modeLabels,
                        config.parity(),
                        config.affectedOnly(),
                        trig,
                        startedAt,
                        finishedAt,
                        durationMs,
                        summary,
                        allCompileErrors,
                        orderedReports,
                        null);

        cb.onRunFinished(runId, snapshot);
        return snapshot;
    }

    private void closeWasmWorkers() {
        synchronized (wasmPool) {
            for (WasmExecWorker ww : wasmPool) {
                try {
                    ww.close();
                } catch (Throwable ignored) {
                    // Best-effort cleanup.
                }
            }
            wasmPool.clear();
        }
    }

    @Override
    public void close() {
        closeWasmWorkers();
    }

    /** Collects the absolute paths of all files with failures or compile errors. */
    public static Set<Path> failedFiles(RunSnapshot snapshot, Path rootDir) {
        Set<Path> out = new LinkedHashSet<>();
        for (FileReport f : snapshot.files()) {
            if (!"PASSED".equals(f.status()) && !"SKIPPED".equals(f.status())) {
                out.add(rootDir.resolve(f.path()).toAbsolutePath().normalize());
            }
        }
        return out;
    }

    /** Renders TAP version 14 output. */
    public static String formatTap(RunSnapshot snapshot) {
        StringBuilder sb = new StringBuilder();
        sb.append("TAP version 14\n");
        int n = 0;
        for (FileReport f : snapshot.files()) {
            for (CompileErrorInfo ce : f.compileErrors()) {
                n++;
                sb.append("not ok ")
                        .append(n)
                        .append(" - ")
                        .append(f.path())
                        .append(" (compile error)\n");
                sb.append("  ---\n  message: ")
                        .append(ce.message().replace('\n', ' '))
                        .append("\n  ...\n");
            }
            for (SuiteResult s : f.suites()) {
                for (TestCaseResult tc : s.tests()) {
                    n++;
                    if ("PASSED".equals(tc.status())) {
                        sb.append("ok ").append(n).append(" - ").append(tc.id()).append('\n');
                    } else if ("SKIPPED".equals(tc.status())) {
                        sb.append("ok ")
                                .append(n)
                                .append(" - ")
                                .append(tc.id())
                                .append(" # SKIP ")
                                .append(tc.skipReason())
                                .append('\n');
                    } else {
                        sb.append("not ok ").append(n).append(" - ").append(tc.id()).append('\n');
                        if (!tc.failures().isEmpty()) {
                            sb.append("  ---\n  message: ")
                                    .append(tc.failures().getFirst().message().replace('\n', ' '))
                                    .append("\n  ...\n");
                        }
                    }
                }
            }
        }
        sb.append(String.format(Locale.ROOT, "1..%d%n", n));
        return sb.toString();
    }
}
