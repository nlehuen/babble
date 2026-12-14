package org.babblelang.tests.batest;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.script.SimpleScriptContext;
import org.babblelang.backend.nativecpp.CosmoToolchain;
import org.babblelang.backend.nativecpp.CppModuleModel;
import org.babblelang.backend.nativecpp.CppProgramLinker;
import org.babblelang.backend.nativecpp.NativeAotCompiler;
import org.babblelang.backend.nativecpp.NativeCompileOptions;
import org.babblelang.batest.BatestBlockParsers;
import org.babblelang.batest.BatestEngine;
import org.babblelang.batest.BatestFile;
import org.babblelang.batest.BatestFilter;
import org.babblelang.batest.BatestOutcomeWriter;
import org.babblelang.batest.BatestParser;
import org.babblelang.batest.BatestRunner;
import org.babblelang.batest.BatestShard;
import org.babblelang.batest.IrAssertionChecker;
import org.babblelang.common.BabbleFrame;
import org.babblelang.compiler.BabbleCompiler;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.DiagnosticRenderer;
import org.babblelang.diagnostics.SourceLookup;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.DiagnosticScriptException;
import org.babblelang.engine.EngineDiagnostics;
import org.babblelang.ir.IrSnapshot;
import org.babblelang.ir.IrTier;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DynamicContainer;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/**
 * Native C++17 / Cosmopolitan corpus runner for <code>
 * babble-tests/src/test/batest/**&#47;*.batest.md</code> ({@code BIP050-I3}, {@code BIP067-D1}).
 *
 * <p>Judges every {@code .batest.md} case under {@code compiler-native-o1} ({@code compiled-tests})
 * and {@code compiler-native-o2} ({@code compiled-tests-O2}). Front-end compile-error and
 * non-portable JVM-interop cases finish directly in Java; positive portable cases are packed across
 * {@code .batest.md} files into balanced multi-namespace C++17 executables compiled against a
 * JVM-cached precompiled {@code babble_rt.hpp.gch} header, then executed in isolated per-case
 * subprocesses ({@code BABBLE_BATCH_CASE=<K>}) to verify exact behavioral parity, {@code BIP062}
 * stack traces, and {@code ```cpp} IR assertions.
 */
public class NativeBatestTestCase {

    private static final long CASE_EXEC_TIMEOUT_MS = 15_000L;
    private static final int MAX_GROUP_CASES = 40;
    private static final int MAX_BATCH_CPP_CHARS = 400_000;
    private static final int MAX_BATCH_CASES = 25;
    private static final int PREPARE_CONCURRENCY = computePrepareConcurrency();
    private static final int MAX_LOOKAHEAD_BATCHES = PREPARE_CONCURRENCY * 2;
    private static final Semaphore PREPARE_PERMITS = new Semaphore(PREPARE_CONCURRENCY);
    private static final String CXX_OVERRIDE = resolveCxxOverride();
    private static final Pattern FRAME_LINE =
            Pattern.compile("^    at (.+) \\(([^:()]+)(?::(\\d+))?\\)( \\[inlined\\])?$");
    private static final Map<String, Path> PCH_DIRS = new ConcurrentHashMap<>();
    private static final Set<Path> ACTIVE_BATCH_DIRS = ConcurrentHashMap.newKeySet();

    static {
        // Ensure forward-declared record_thread_stack_top is ready before PCH build
        Runtime.getRuntime()
                .addShutdownHook(
                        new Thread(
                                () -> {
                                    for (Path dir : ACTIVE_BATCH_DIRS) {
                                        deleteRecursivelyBestEffort(dir);
                                    }
                                    for (Path dir : PCH_DIRS.values()) {
                                        deleteRecursivelyBestEffort(dir);
                                    }
                                },
                                "babble-native-pch-cleanup"));
    }

    private static int computePrepareConcurrency() {
        Integer explicit = Integer.getInteger("babble.native.jobs");
        if (explicit != null && explicit > 0) {
            return explicit;
        }
        int cpus = Runtime.getRuntime().availableProcessors();
        if (cpus <= 4) {
            return Math.max(2, cpus);
        }
        return Math.min(12, cpus / 2);
    }

    private static String resolveCxxOverride() {
        String raw = System.getProperty("babble.native.cxx");
        return raw == null || raw.isBlank() ? null : raw.trim();
    }

    @TestFactory
    public Stream<DynamicNode> nativeBatestSuite() throws IOException {
        BabbleScriptEngine probe =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        if (probe.getMode() != BabbleScriptEngine.Mode.COMPILE) {
            return Stream.empty();
        }
        int activeOpt = BabbleCompiler.resolveOptLevel(probe);
        if (activeOpt != 1 && activeOpt != 2) {
            // BIP050-I3 registers compiler-native-o1 and compiler-native-o2 in the BIP067 matrix.
            return Stream.empty();
        }

        NativeCompileOptions probeOpts =
                new NativeCompileOptions(
                        false,
                        false,
                        true,
                        activeOpt,
                        "host",
                        "baseline",
                        "rc",
                        CXX_OVERRIDE,
                        null);
        try {
            CosmoToolchain.resolveCompiler(probeOpts);
        } catch (IOException e) {
            return Stream.of(
                    DynamicTest.dynamicTest(
                            "C++17 toolchain required for Native batest parity",
                            () -> Assumptions.assumeTrue(false, e.getMessage())));
        }

        String filterRaw = System.getProperty("batest.filter");
        BatestFilter filter = BatestFilter.parse(filterRaw);
        BatestShard shard = BatestShard.parse(System.getProperty("batest.shard"));
        BatestEngine batestEngine = BatestEngine.forNative(activeOpt);
        BatestOutcomeWriter writer =
                BatestOutcomeWriter.open(System.getProperty("batest.record"), batestEngine.id());
        Path root = BatestTestCase.BATEST_ROOT;
        if (!Files.isDirectory(root)) {
            return Stream.empty();
        }

        List<Path> files;
        try (Stream<Path> walk = Files.walk(root)) {
            files =
                    walk.filter(Files::isRegularFile)
                            .filter(BatestTestCase::isBatestFile)
                            .sorted(
                                    Comparator.comparing(
                                            p -> root.relativize(p).toString().replace('\\', '/')))
                            .toList();
        }

        BatchScheduler scheduler = new BatchScheduler();
        CrossFileBatch currentNormal = null;
        CrossFileBatch currentDebug = null;
        List<DynamicNode> containers = new ArrayList<>();
        for (Path path : files) {
            String rel = root.relativize(path).toString().replace('\\', '/');
            if (!filter.matchesFile(rel)) {
                continue;
            }
            String fileSkip = rel.startsWith("std/jvm/") ? "JVM-only std/jvm spec" : null;
            BatestFile batestFile = BatestParser.parse(path, rel);
            List<BatestFile.BatestCase> matchedCases = new ArrayList<>();
            for (BatestFile.BatestCase testCase : batestFile.cases()) {
                if (shard.matchesCase(rel, testCase.index())
                        && filter.matches(batestFile, testCase)) {
                    matchedCases.add(testCase);
                }
            }
            if (matchedCases.isEmpty()) {
                continue;
            }
            List<DynamicTest> caseTests = new ArrayList<>(matchedCases.size());
            for (BatestFile.BatestCase tc : matchedCases) {
                if (fileSkip != null) {
                    caseTests.add(
                            DynamicTest.dynamicTest(
                                    tc.displayName(),
                                    path.toUri(),
                                    () ->
                                            recordImmediateSkip(
                                                    batestFile,
                                                    tc,
                                                    fileSkip,
                                                    batestEngine,
                                                    writer)));
                    continue;
                }
                if (tc.session()) {
                    caseTests.add(
                            DynamicTest.dynamicTest(
                                    tc.displayName(),
                                    path.toUri(),
                                    () ->
                                            recordImmediateSkip(
                                                    batestFile,
                                                    tc,
                                                    "session case (no native REPL)",
                                                    batestEngine,
                                                    writer)));
                    continue;
                }
                boolean needsDebug = caseNeedsDebug(tc);
                CrossFileBatch targetBatch;
                if (needsDebug) {
                    if (currentDebug == null || currentDebug.size() >= MAX_GROUP_CASES) {
                        currentDebug = scheduler.newBatch(activeOpt, true);
                    }
                    targetBatch = currentDebug;
                } else {
                    if (currentNormal == null || currentNormal.size() >= MAX_GROUP_CASES) {
                        currentNormal = scheduler.newBatch(activeOpt, false);
                    }
                    targetBatch = currentNormal;
                }
                final CrossFileBatch boundBatch = targetBatch;
                final int slot = boundBatch.addCase(new CaseEntry(batestFile, tc));
                caseTests.add(
                        DynamicTest.dynamicTest(
                                tc.displayName(),
                                path.toUri(),
                                () -> runAndRecord(boundBatch, slot, batestEngine, writer)));
            }
            containers.add(
                    DynamicContainer.dynamicContainer(rel, path.toUri(), caseTests.stream()));
        }
        scheduler.sealAll();
        return containers.stream();
    }

    private static boolean caseNeedsDebug(BatestFile.BatestCase tc) {
        return !tc.stacktraceExpectations().isEmpty() || tc.expectedDiagnostic() != null;
    }

    private static void recordImmediateSkip(
            BatestFile file,
            BatestFile.BatestCase testCase,
            String skipReason,
            BatestEngine engine,
            BatestOutcomeWriter writer) {
        String declared = file.skipReason(testCase, engine);
        if (writer != null) {
            writer.write(
                    engine,
                    file.relativePath(),
                    testCase,
                    BatestOutcomeWriter.Status.SKIP,
                    skipReason,
                    0.0,
                    Map.of());
        }
        String problem =
                BatestOutcomeWriter.skipProblem(
                        engine, declared, BatestOutcomeWriter.Status.SKIP, skipReason);
        if (problem != null && !BatestOutcomeWriter.isUpdateSkipsEnabled()) {
            Assertions.fail(file.relativePath() + " :: " + testCase.displayName() + ": " + problem);
        }
        Assumptions.abort(skipReason);
    }

    private static void runAndRecord(
            CrossFileBatch batch, int slot, BatestEngine engine, BatestOutcomeWriter writer) {
        long start = System.nanoTime();
        CaseEntry entry = batch.entries.get(slot);
        BatestFile file = entry.file();
        BatestFile.BatestCase testCase = entry.testCase();
        String declared = file.skipReason(testCase, engine);
        String skip;
        try {
            skip = batch.executeSlot(slot);
        } catch (AssertionError | RuntimeException e) {
            if (writer != null) {
                writer.write(
                        engine,
                        file.relativePath(),
                        testCase,
                        BatestOutcomeWriter.Status.FAIL,
                        firstLine(String.valueOf(e.getMessage())),
                        (System.nanoTime() - start) / 1_000_000.0,
                        Map.of());
            }
            if (declared != null) {
                Assumptions.abort(engine.id() + " is declared to skip this case: " + declared);
            }
            throw e;
        }
        BatestOutcomeWriter.Status status =
                skip == null ? BatestOutcomeWriter.Status.PASS : BatestOutcomeWriter.Status.SKIP;
        if (writer != null) {
            writer.write(
                    engine,
                    file.relativePath(),
                    testCase,
                    status,
                    skip,
                    (System.nanoTime() - start) / 1_000_000.0,
                    Map.of());
        }
        String problem = BatestOutcomeWriter.skipProblem(engine, declared, status, skip);
        if (problem != null && !BatestOutcomeWriter.isUpdateSkipsEnabled()) {
            Assertions.fail(file.relativePath() + " :: " + testCase.displayName() + ": " + problem);
        }
        if (skip != null) {
            Assumptions.abort(skip);
        }
    }

    private record CaseEntry(BatestFile file, BatestFile.BatestCase testCase) {}

    private static final class PreparedCase {
        String skipReason;
        AssertionError earlyFailure;
        boolean frontendCompleted;
        String fullTu;
        CppModuleModel model;
        List<String> warnings = List.of();
        List<Diagnostic> capturedDiags = List.of();
        SourceLookup lookup;
        int batchSubIndex = -1;
        Path chunkExe;
    }

    private static String firstNonBlankLine(String s) {
        if (s == null) return "failed";
        for (String line : s.split("\n")) {
            String trimmed = line.strip();
            if (!trimmed.isEmpty()) return trimmed;
        }
        return "failed";
    }

    /**
     * Coordinates cross-file batch preparation so JUnit worker threads waiting on an in-flight
     * {@code g++} compile cooperatively prepare upcoming batches instead of idling.
     */
    private static final class BatchScheduler {
        private final List<CrossFileBatch> batches = new ArrayList<>();

        CrossFileBatch newBatch(int activeOpt, boolean needsDebug) {
            CrossFileBatch batch = new CrossFileBatch(this, batches.size(), activeOpt, needsDebug);
            batches.add(batch);
            return batch;
        }

        void sealAll() {
            for (CrossFileBatch batch : batches) {
                batch.seal();
            }
        }

        boolean tryHelpPrepareNext(int callerBatchIndex) {
            if (!PREPARE_PERMITS.tryAcquire()) {
                return false;
            }
            try {
                int limit = Math.min(batches.size(), callerBatchIndex + 1 + MAX_LOOKAHEAD_BATCHES);
                for (int i = 0; i < limit; i++) {
                    CrossFileBatch candidate = batches.get(i);
                    if (candidate.readyLatch.getCount() > 0
                            && candidate.claimed.compareAndSet(false, true)) {
                        candidate.prepareWithAcquiredPermit();
                        return true;
                    }
                }
                return false;
            } finally {
                PREPARE_PERMITS.release();
            }
        }
    }

    private static final class CrossFileBatch {
        final BatchScheduler scheduler;
        final int batchIndex;
        final List<CaseEntry> entries = new ArrayList<>(MAX_GROUP_CASES);
        final int activeOpt;
        final boolean needsDebug;
        final AtomicInteger remainingSlots = new AtomicInteger();
        final AtomicBoolean claimed = new AtomicBoolean(false);
        final CountDownLatch readyLatch = new CountDownLatch(1);

        private volatile PreparedCase[] slots;
        private volatile Path batchDir;
        private volatile Throwable prepareFailure;

        CrossFileBatch(
                BatchScheduler scheduler, int batchIndex, int activeOpt, boolean needsDebug) {
            this.scheduler = scheduler;
            this.batchIndex = batchIndex;
            this.activeOpt = activeOpt;
            this.needsDebug = needsDebug;
        }

        int addCase(CaseEntry entry) {
            int idx = entries.size();
            entries.add(entry);
            return idx;
        }

        int size() {
            return entries.size();
        }

        void seal() {
            remainingSlots.set(entries.size());
        }

        String executeSlot(int slot) {
            ensurePrepared();
            try {
                PreparedCase[] curSlots = slots;
                PreparedCase pc = curSlots[slot];
                if (pc.skipReason != null) {
                    return pc.skipReason;
                }
                if (pc.earlyFailure != null) {
                    throw pc.earlyFailure;
                }
                if (pc.frontendCompleted) {
                    return null;
                }
                CaseEntry entry = entries.get(slot);
                BatestFile file = entry.file();
                BatestFile.BatestCase tc = entry.testCase();
                Path exeToRun = pc.chunkExe;
                if (exeToRun == null) {
                    Assertions.fail(
                            "missing compiled native binary ["
                                    + file.relativePath()
                                    + " :: "
                                    + tc.displayName()
                                    + "]");
                }
                ExecOutcome run = runSubprocess(exeToRun, pc.batchSubIndex);
                if (run.timedOut()) {
                    Assertions.fail(
                            "timed out after "
                                    + CASE_EXEC_TIMEOUT_MS
                                    + " ms ["
                                    + file.relativePath()
                                    + " :: "
                                    + tc.displayName()
                                    + "]");
                }
                BatestRunner.CaseOutcome outcome =
                        toNativeCaseOutcome(run, pc.warnings, pc.capturedDiags, pc.lookup);
                String behavioralErr =
                        BatestRunner.evaluateBehavioral(tc, outcome, BatestFile.Backend.WASM);
                if (behavioralErr != null) {
                    Assertions.fail(
                            firstNonBlankLine(behavioralErr)
                                    + " ["
                                    + file.relativePath()
                                    + " :: "
                                    + tc.displayName()
                                    + "]\n"
                                    + behavioralErr
                                    + (run.rawStderr().isBlank()
                                            ? ""
                                            : "\n--- raw stderr ---\n" + run.rawStderr()));
                }
                checkNativeGoldens(file, tc, outcome, activeOpt);
                checkCppIrExpectations(file, tc, pc.model, activeOpt);
                return null;
            } finally {
                if (remainingSlots.decrementAndGet() == 0) {
                    slots = null;
                    Path dir = batchDir;
                    if (dir != null) {
                        ACTIVE_BATCH_DIRS.remove(dir);
                        deleteRecursivelyBestEffort(dir);
                    }
                }
            }
        }

        private void ensurePrepared() {
            if (readyLatch.getCount() > 0) {
                if (claimed.compareAndSet(false, true)) {
                    acquirePermitAndPrepare();
                } else {
                    while (readyLatch.getCount() > 0) {
                        if (!scheduler.tryHelpPrepareNext(batchIndex)) {
                            awaitReady();
                            break;
                        }
                    }
                }
            }
            Throwable failure = prepareFailure;
            if (failure != null) {
                if (failure instanceof Error err) {
                    throw err;
                }
                if (failure instanceof RuntimeException re) {
                    throw re;
                }
                throw new RuntimeException(failure);
            }
        }

        private void awaitReady() {
            try {
                readyLatch.await();
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new RuntimeException(ie);
            }
        }

        private void acquirePermitAndPrepare() {
            try {
                PREPARE_PERMITS.acquire();
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                prepareFailure = new RuntimeException(ie);
                readyLatch.countDown();
                return;
            }
            try {
                prepareWithAcquiredPermit();
            } finally {
                PREPARE_PERMITS.release();
            }
        }

        void prepareWithAcquiredPermit() {
            try {
                prepareUnderPermit();
            } catch (Throwable t) {
                prepareFailure = t;
            } finally {
                readyLatch.countDown();
            }
        }

        private void prepareUnderPermit() {
            PreparedCase[] curSlots = new PreparedCase[entries.size()];
            NativeCompileOptions options =
                    new NativeCompileOptions(
                            false,
                            needsDebug,
                            true,
                            activeOpt,
                            "host",
                            "baseline",
                            "rc",
                            CXX_OVERRIDE,
                            null);

            List<Integer> runtimeSlots = new ArrayList<>();
            int totalChars = 0;
            for (int i = 0; i < entries.size(); i++) {
                CaseEntry entry = entries.get(i);
                PreparedCase pc = new PreparedCase();
                curSlots[i] = pc;
                prepareSingleCaseHirAndCpp(entry, options, pc);
                if (pc.skipReason == null && pc.earlyFailure == null && !pc.frontendCompleted) {
                    runtimeSlots.add(i);
                    totalChars += pc.fullTu.length();
                }
            }
            slots = curSlots;

            if (runtimeSlots.isEmpty()) {
                return;
            }

            try {
                Path dir = Files.createTempDirectory("babble-nbatch-");
                ACTIVE_BATCH_DIRS.add(dir);
                batchDir = dir;
                Path pchIncludeDir = ensurePrecompiledHeaderDir(options);
                // Partition runtimeSlots across .batest.md files into balanced C++ chunks so no
                // single translation unit exceeds ~400 KB and tail 1-case links are avoided.
                List<List<Integer>> chunks = new ArrayList<>();
                int pos = 0;
                int remChars = totalChars;
                int r = runtimeSlots.size();
                while (pos < r) {
                    int remCases = r - pos;
                    int estRemChunks =
                            Math.max(
                                    (remCases + MAX_BATCH_CASES - 1) / MAX_BATCH_CASES,
                                    Math.max(
                                            1,
                                            (remChars + MAX_BATCH_CPP_CHARS - 1)
                                                    / MAX_BATCH_CPP_CHARS));
                    int targetCases =
                            Math.min(MAX_BATCH_CASES, (remCases + estRemChunks - 1) / estRemChunks);
                    List<Integer> chunk = new ArrayList<>(targetCases);
                    int chars = 0;
                    while (pos < r && chunk.size() < targetCases) {
                        int sIdx = runtimeSlots.get(pos);
                        int len = curSlots[sIdx].fullTu.length();
                        if (!chunk.isEmpty() && chars + len > MAX_BATCH_CPP_CHARS) {
                            break;
                        }
                        chunk.add(sIdx);
                        chars += len;
                        remChars -= len;
                        pos++;
                    }
                    chunks.add(chunk);
                }
                compileChunksConcurrently(curSlots, dir, chunks, pchIncludeDir, options);
            } catch (IOException ioEx) {
                throw new RuntimeException("Failed to prepare native batch directory", ioEx);
            }
        }

        private void compileChunksConcurrently(
                PreparedCase[] curSlots,
                Path dir,
                List<List<Integer>> chunks,
                Path pchIncludeDir,
                NativeCompileOptions options) {
            if (chunks.size() == 1) {
                List<Integer> only = chunks.get(0);
                compileChunk(curSlots, dir, only, 0, pchIncludeDir, options);
                for (int sIdx : only) {
                    curSlots[sIdx].fullTu = null;
                }
                return;
            }
            AtomicInteger nextChunk = new AtomicInteger(0);
            AtomicReference<Throwable> firstError = new AtomicReference<>();
            int helperCount = Math.min(chunks.size() - 1, Math.max(0, PREPARE_CONCURRENCY - 1));
            List<Thread> helpers = new ArrayList<>(helperCount);
            for (int h = 0; h < helperCount; h++) {
                helpers.add(
                        Thread.ofVirtual()
                                .start(() -> {
                                    while (nextChunk.get() < chunks.size()
                                            && firstError.get() == null) {
                                        boolean acquired;
                                        try {
                                            acquired =
                                                    PREPARE_PERMITS.tryAcquire(
                                                            25, TimeUnit.MILLISECONDS);
                                        } catch (InterruptedException ie) {
                                            Thread.currentThread().interrupt();
                                            return;
                                        }
                                        if (!acquired) {
                                            continue;
                                        }
                                        try {
                                            int cIdx = nextChunk.getAndIncrement();
                                            if (cIdx >= chunks.size()) {
                                                break;
                                            }
                                            List<Integer> c = chunks.get(cIdx);
                                            compileChunk(
                                                    curSlots, dir, c, cIdx, pchIncludeDir, options);
                                            for (int sIdx : c) {
                                                curSlots[sIdx].fullTu = null;
                                            }
                                        } catch (Throwable t) {
                                            firstError.compareAndSet(null, t);
                                            break;
                                        } finally {
                                            PREPARE_PERMITS.release();
                                        }
                                    }
                                }));
            }
            while (firstError.get() == null) {
                int cIdx = nextChunk.getAndIncrement();
                if (cIdx >= chunks.size()) {
                    break;
                }
                List<Integer> c = chunks.get(cIdx);
                compileChunk(curSlots, dir, c, cIdx, pchIncludeDir, options);
                for (int sIdx : c) {
                    curSlots[sIdx].fullTu = null;
                }
            }
            for (Thread helper : helpers) {
                try {
                    helper.join();
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException(ie);
                }
            }
            Throwable err = firstError.get();
            if (err != null) {
                if (err instanceof Error e) {
                    throw e;
                }
                if (err instanceof RuntimeException re) {
                    throw re;
                }
                throw new RuntimeException(err);
            }
        }

        private void compileChunk(
                PreparedCase[] curSlots,
                Path dir,
                List<Integer> chunk,
                int chunkIdx,
                Path pchIncludeDir,
                NativeCompileOptions options) {
            if (chunk.size() == 1) {
                int slotIdx = chunk.get(0);
                PreparedCase single = curSlots[slotIdx];
                CaseEntry entry = entries.get(slotIdx);
                single.batchSubIndex = -1;
                Path out = dir.resolve("single_" + chunkIdx + "_bin");
                try {
                    compileWithCachedHeader(
                            single.fullTu,
                            dir.resolve("single_" + chunkIdx + ".cpp"),
                            out,
                            pchIncludeDir,
                            options);
                    single.chunkExe = out;
                } catch (IOException singleErr) {
                    single.earlyFailure =
                            new AssertionError(
                                    "CPP compile failed: "
                                            + extractCompilerErrorLine(singleErr.getMessage())
                                            + " ["
                                            + entry.file().relativePath()
                                            + " :: "
                                            + entry.testCase().displayName()
                                            + "]\n"
                                            + singleErr.getMessage(),
                                    singleErr);
                }
                return;
            }
            for (int k = 0; k < chunk.size(); k++) {
                curSlots[chunk.get(k)].batchSubIndex = k;
            }
            String batchedSource = assembleBatchedTranslationUnit(curSlots, chunk);
            Path out = dir.resolve("batch_" + chunkIdx + "_bin");
            try {
                compileWithCachedHeader(
                        batchedSource,
                        dir.resolve("batch_" + chunkIdx + ".cpp"),
                        out,
                        pchIncludeDir,
                        options);
                for (int slotIdx : chunk) {
                    curSlots[slotIdx].chunkExe = out;
                }
            } catch (IOException batchCompileErr) {
                // Isolate any single invalid C++ case without failing sibling cases across files
                for (int slotIdx : chunk) {
                    PreparedCase pc = curSlots[slotIdx];
                    CaseEntry entry = entries.get(slotIdx);
                    pc.batchSubIndex = -1;
                    Path fCpp = dir.resolve("case_" + slotIdx + ".cpp");
                    Path fExe = dir.resolve("case_" + slotIdx + "_bin");
                    try {
                        compileWithCachedHeader(pc.fullTu, fCpp, fExe, pchIncludeDir, options);
                        pc.chunkExe = fExe;
                    } catch (IOException singleErr) {
                        pc.earlyFailure =
                                new AssertionError(
                                        "CPP compile failed: "
                                                + extractCompilerErrorLine(singleErr.getMessage())
                                                + " ["
                                                + entry.file().relativePath()
                                                + " :: "
                                                + entry.testCase().displayName()
                                                + "]\n"
                                                + singleErr.getMessage(),
                                        singleErr);
                    }
                }
            }
        }

        private void prepareSingleCaseHirAndCpp(
                CaseEntry entry, NativeCompileOptions options, PreparedCase pc) {
            BatestFile file = entry.file();
            BatestFile.BatestCase testCase = entry.testCase();
            String source =
                    file.preamble().isEmpty()
                            ? testCase.code()
                            : file.preamble() + "\n" + testCase.code();
            Map<String, String> effectiveModules = file.modules();
            if (!testCase.caseModules().isEmpty()) {
                Map<String, String> merged = new LinkedHashMap<>(file.modules());
                merged.putAll(testCase.caseModules());
                effectiveModules = merged;
            }
            Map<String, String> sourceTexts = new LinkedHashMap<>(effectiveModules);
            sourceTexts.put("<input>", source);
            SourceLookup lookup =
                    SourceLookup.ofMap(sourceTexts)
                            .orElse(EngineDiagnostics.standardLibrarySourceLookup());
            pc.lookup = lookup;

            SimpleScriptContext ctx = new SimpleScriptContext();
            StringWriter errWriter = new StringWriter();
            ctx.setErrorWriter(new PrintWriter(errWriter));
            List<Diagnostic> capturedDiags = new ArrayList<>();
            ctx.setAttribute(
                    EngineDiagnostics.SOURCE_LOOKUP, lookup, SimpleScriptContext.ENGINE_SCOPE);
            ctx.setAttribute(
                    EngineDiagnostics.DIAGNOSTIC_CAPTURE,
                    capturedDiags,
                    SimpleScriptContext.ENGINE_SCOPE);

            CppProgramLinker.LinkResult linked;
            try {
                linked =
                        NativeAotCompiler.compileInMemory(
                                source, "<input>", effectiveModules, ctx, options);
            } catch (Throwable t) {
                List<String> warnings =
                        BatestRunner.extractNormalizedWarnings(errWriter.toString());
                BatestRunner.CaseOutcome base = BatestRunner.classifyFailure(t, warnings, "");
                List<Diagnostic> diags =
                        t instanceof DiagnosticScriptException dse && !dse.diagnostics().isEmpty()
                                ? dse.diagnostics()
                                : capturedDiags;
                String renderedDiag =
                        diags.isEmpty()
                                ? ""
                                : DiagnosticRenderer.renderAll(
                                        diags, lookup, DiagnosticRenderer.Options.RICH_PLAIN);
                BatestRunner.CaseOutcome outcome =
                        new BatestRunner.CaseOutcome(
                                base.kind(),
                                base.text(),
                                base.stdout(),
                                base.stderr(),
                                base.error(),
                                base.crash(),
                                renderedDiag,
                                List.of());
                String behavioralErr =
                        BatestRunner.evaluateBehavioral(testCase, outcome, BatestFile.Backend.WASM);
                if (behavioralErr != null) {
                    pc.earlyFailure =
                            new AssertionError(
                                    file.relativePath()
                                            + " :: "
                                            + testCase.displayName()
                                            + " [native-frontend]\n"
                                            + behavioralErr,
                                    t);
                    return;
                }
                try {
                    checkNativeGoldens(file, testCase, outcome, activeOpt);
                } catch (AssertionError ae) {
                    pc.earlyFailure = ae;
                    return;
                }
                pc.frontendCompleted = true;
                return;
            }

            if (!linked.ok()) {
                String detail = linked.errors().get(0).detail();
                if (detail != null && detail.startsWith("Not yet supported")) {
                    pc.earlyFailure =
                            new AssertionError(
                                    file.relativePath()
                                            + " :: "
                                            + testCase.displayName()
                                            + " portable HIR unsupported by Native backend: "
                                            + linked.errors());
                    return;
                }
                boolean expectsCpp =
                        testCase.irExpectations().stream().anyMatch(e -> e.tier() == IrTier.CPP);
                if (expectsCpp) {
                    pc.earlyFailure =
                            new AssertionError(
                                    file.relativePath()
                                            + " :: "
                                            + testCase.displayName()
                                            + " declares cpp expectations but failed Native"
                                            + " portability: "
                                            + linked.errors());
                    return;
                }
                pc.skipReason = "not portable: " + detail;
                return;
            }

            boolean hasCppExpectations =
                    testCase.irExpectations().stream().anyMatch(e -> e.tier() == IrTier.CPP);
            pc.fullTu = linked.model().fullTranslationUnit();
            pc.model = hasCppExpectations ? linked.model() : null;
            pc.warnings = BatestRunner.extractNormalizedWarnings(errWriter.toString());
            pc.capturedDiags = List.copyOf(capturedDiags);
        }

        private static String assembleBatchedTranslationUnit(
                PreparedCase[] curSlots, List<Integer> runtimeSlots) {
            StringBuilder sb = new StringBuilder(runtimeSlots.size() * 4096);
            sb.append("#include \"babble_rt.hpp\"\n\n");
            for (int k = 0; k < runtimeSlots.size(); k++) {
                PreparedCase pc = curSlots[runtimeSlots.get(k)];
                String stripped = stripHeaderAndRenameMain(pc.fullTu, k);
                sb.append("namespace bb_batch_case_").append(k).append(" {\n");
                sb.append(stripped);
                sb.append("\n} // namespace bb_batch_case_").append(k).append("\n\n");
            }
            sb.append("int main(int argc, char** argv) {\n");
            sb.append("    const char* raw = std::getenv(\"BABBLE_BATCH_CASE\");\n");
            sb.append("    int idx = raw ? std::atoi(raw) : 0;\n");
            sb.append("    switch (idx) {\n");
            for (int k = 0; k < runtimeSlots.size(); k++) {
                sb.append("        case ")
                        .append(k)
                        .append(": return bb_batch_case_")
                        .append(k)
                        .append("::case_main(argc, argv);\n");
            }
            sb.append("        default: return 2;\n");
            sb.append("    }\n");
            sb.append("}\n");
            return sb.toString();
        }
    }

    private static String stripHeaderAndRenameMain(String fullTu, int batchIdx) {
        String s = fullTu;
        int incIdx = s.indexOf("#include \"babble_rt.hpp\"");
        if (incIdx >= 0) {
            int nl = s.indexOf('\n', incIdx);
            s = nl >= 0 ? s.substring(nl + 1) : "";
        }
        // Disambiguate any extern "C" C++ alias identifiers across sibling namespaces
        s = s.replace("bb_c_ffi_", "bb_c_ffi_b" + batchIdx + "_");
        int mainIdx = s.lastIndexOf("int main(int argc, char** argv)");
        if (mainIdx < 0) {
            throw new IllegalStateException("Missing main() in generated translation unit");
        }
        return s.substring(0, mainIdx)
                + "int case_main(int argc, char** argv)"
                + s.substring(mainIdx + "int main(int argc, char** argv)".length());
    }

    private static String extractCompilerErrorLine(String msg) {
        if (msg == null) return "compile error";
        for (String line : msg.split("\n")) {
            if (line.contains("error:")) {
                int idx = line.indexOf("error:");
                return line.substring(idx).strip();
            }
        }
        return firstNonBlankLine(msg);
    }

    private static List<String> adjustBatchCxxOptFlag(
            List<String> baseCmd, NativeCompileOptions options) {
        List<String> out = new ArrayList<>(baseCmd.size());
        for (String arg : baseCmd) {
            if (options.optLevel() == 1 && "-O2".equals(arg)) {
                out.add("-O1");
            } else {
                out.add(arg);
            }
        }
        return out;
    }

    private static Path ensurePrecompiledHeaderDir(NativeCompileOptions options)
            throws IOException {
        CosmoToolchain.ResolvedCompiler compiler = CosmoToolchain.resolveCompiler(options);
        String key =
                compiler.executable() + "|opt=" + options.optLevel() + "|dbg=" + options.debug();
        Path existing = PCH_DIRS.get(key);
        if (existing != null && Files.isRegularFile(existing.resolve("babble_rt.hpp"))) {
            return existing;
        }
        synchronized (PCH_DIRS) {
            existing = PCH_DIRS.get(key);
            if (existing != null && Files.isRegularFile(existing.resolve("babble_rt.hpp"))) {
                return existing;
            }
            Path dir = Files.createTempDirectory("babble-rt-pch-");
            Path hdr = dir.resolve("babble_rt.hpp");
            Files.writeString(hdr, CosmoToolchain.loadRuntimeHeader(), StandardCharsets.UTF_8);

            // Best-effort precompiled header build (.gch for GCC/cosmoc++, .pch skipped gracefully)
            Path gch = dir.resolve("babble_rt.hpp.gch");
            List<String> baseCmd =
                    adjustBatchCxxOptFlag(
                            CosmoToolchain.buildCompileCommand(compiler, options, hdr, dir, gch),
                            options);
            List<String> pchCmd = new ArrayList<>();
            for (int i = 0; i < baseCmd.size(); i++) {
                String arg = baseCmd.get(i);
                if (arg.equals(hdr.toAbsolutePath().toString())) {
                    pchCmd.add("-x");
                    pchCmd.add("c++-header");
                    pchCmd.add(arg);
                } else if (arg.equals("-ldl")) {
                    // Omit linker-only -ldl during header precompilation (keep -pthread so
                    // _REENTRANT matches translation-unit compilations and GCC accepts the .gch).
                } else {
                    pchCmd.add(arg);
                }
            }
            try {
                Process proc = new ProcessBuilder(pchCmd).redirectErrorStream(true).start();
                try (InputStream in = proc.getInputStream()) {
                    in.readAllBytes();
                }
                if (!proc.waitFor(30, TimeUnit.SECONDS) || proc.exitValue() != 0) {
                    Files.deleteIfExists(gch);
                }
            } catch (Exception ignored) {
                Files.deleteIfExists(gch);
            }
            PCH_DIRS.put(key, dir);
            return dir;
        }
    }

    private static void compileWithCachedHeader(
            String cppSource,
            Path cppFile,
            Path outExe,
            Path pchIncludeDir,
            NativeCompileOptions options)
            throws IOException {
        Files.writeString(cppFile, cppSource, StandardCharsets.UTF_8);
        CosmoToolchain.ResolvedCompiler compiler = CosmoToolchain.resolveCompiler(options);
        List<String> baseCmd =
                adjustBatchCxxOptFlag(
                        CosmoToolchain.buildCompileCommand(
                                compiler, options, cppFile, pchIncludeDir, outExe),
                        options);
        List<String> cmd;
        Path gch = pchIncludeDir.resolve("babble_rt.hpp.gch");
        if (compiler.isCosmo() && Files.isRegularFile(gch)) {
            // cosmoc++ injects -include libc/integral/normalize.inc ahead of the .cpp file; force
            // -include babble_rt.hpp right after -I so GCC loads babble_rt.hpp.gch.
            String cppAbs = cppFile.toAbsolutePath().toString();
            String hdrAbs = pchIncludeDir.resolve("babble_rt.hpp").toAbsolutePath().toString();
            cmd = new ArrayList<>(baseCmd.size() + 2);
            for (String arg : baseCmd) {
                if (arg.equals(cppAbs)) {
                    cmd.add("-include");
                    cmd.add(hdrAbs);
                }
                cmd.add(arg);
            }
        } else {
            cmd = baseCmd;
        }
        ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
        Process proc = pb.start();
        String out;
        try (InputStream in = proc.getInputStream()) {
            out = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        int exit;
        try {
            exit = proc.waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted during C++ compilation", e);
        }
        if (exit != 0) {
            throw new IOException(
                    "Native C++17 compilation failed ("
                            + compiler.executable()
                            + " exited with "
                            + exit
                            + "):\n"
                            + out);
        }
        Files.deleteIfExists(cppFile);
        boolean ignoredExec = outExe.toFile().setExecutable(true, false);
        if (!ignoredExec && !Files.isExecutable(outExe)) {
            throw new IOException("Compiled native binary is not executable: " + outExe);
        }
    }

    private record ExecOutcome(
            boolean timedOut, int exitCode, String rawStdout, String rawStderr) {}

    private static ExecOutcome runSubprocess(Path exe, int batchSubIndex) {
        try {
            ProcessBuilder pb = new ProcessBuilder(exe.toAbsolutePath().toString());
            pb.environment().put("BABBLE_STACK_KB", "1024");
            if (batchSubIndex >= 0) {
                pb.environment().put("BABBLE_BATCH_CASE", Integer.toString(batchSubIndex));
            }
            Process proc = pb.start();
            // Drain stdout & stderr concurrently on daemon threads to avoid pipe-buffer deadlocks
            StringBuilder outBuf = new StringBuilder();
            StringBuilder errBuf = new StringBuilder();
            Thread tOut =
                    Thread.ofVirtual()
                            .start(() -> {
                                try (InputStream in = proc.getInputStream()) {
                                    outBuf.append(
                                            new String(in.readAllBytes(), StandardCharsets.UTF_8));
                                } catch (IOException ignored) {
                                    // Best-effort pipe drain when process terminates early.
                                }
                            });
            Thread tErr =
                    Thread.ofVirtual()
                            .start(() -> {
                                try (InputStream in = proc.getErrorStream()) {
                                    errBuf.append(
                                            new String(in.readAllBytes(), StandardCharsets.UTF_8));
                                } catch (IOException ignored) {
                                    // Best-effort pipe drain when process terminates early.
                                }
                            });
            boolean finished = proc.waitFor(CASE_EXEC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (!finished) {
                proc.destroyForcibly();
                proc.waitFor(250, TimeUnit.MILLISECONDS);
                tOut.join(250);
                tErr.join(250);
                return new ExecOutcome(true, -1, outBuf.toString(), errBuf.toString());
            }
            tOut.join(1000);
            tErr.join(1000);
            return new ExecOutcome(false, proc.exitValue(), outBuf.toString(), errBuf.toString());
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(ie);
        } catch (IOException ioe) {
            throw new RuntimeException(ioe);
        }
    }

    private static BatestRunner.CaseOutcome toNativeCaseOutcome(
            ExecOutcome run,
            List<String> compileWarnings,
            List<Diagnostic> capturedDiags,
            SourceLookup lookup) {
        String normOut = BatestRunner.normalizeStdout(run.rawStdout());
        String cleanStderr =
                run.rawStderr().replace("\r\n", "\n").replace('\r', '\n').stripTrailing();
        String renderedDiag =
                capturedDiags.isEmpty()
                        ? ""
                        : DiagnosticRenderer.renderAll(
                                capturedDiags, lookup, DiagnosticRenderer.Options.RICH_PLAIN);

        if (run.exitCode() == 0) {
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
                    renderedDiag,
                    List.of());
        }

        String[] lines = cleanStderr.split("\n", -1);
        String errorMsg = null;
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
        if (errorMsg == null) {
            // Non-zero exit without Babble "Error: ..." prefix (e.g. crash signal or std::abort)
            String crashMsg =
                    "Native process exited with code "
                            + run.exitCode()
                            + (cleanStderr.isEmpty() ? "" : ": " + cleanStderr);
            return new BatestRunner.CaseOutcome(
                    BatestRunner.Kind.INTERNAL_CRASH,
                    crashMsg,
                    normOut,
                    String.join("\n", compileWarnings),
                    crashMsg,
                    new RuntimeException(crashMsg),
                    renderedDiag,
                    List.of());
        }

        String normMsg =
                BatestRunner.normalizeMessage(
                        errorMsg.replaceAll("mem:(?:case\\.ba|<input>)#[^, )]+", "T#"));
        return new BatestRunner.CaseOutcome(
                BatestRunner.Kind.USER_ERROR,
                normMsg,
                normOut,
                String.join("\n", compileWarnings),
                normMsg,
                null,
                renderedDiag,
                List.copyOf(frames));
    }

    private static void checkNativeGoldens(
            BatestFile file,
            BatestFile.BatestCase testCase,
            BatestRunner.CaseOutcome outcome,
            int activeOpt) {
        if (testCase.expectedDiagnostic() == null && testCase.stacktraceExpectations().isEmpty()) {
            return;
        }
        List<BatestBlockParsers.GoldenMismatch> mismatches = new ArrayList<>();
        if (testCase.expectedDiagnostic() != null && !outcome.renderedDiagnostic().isEmpty()) {
            String actual = outcome.renderedDiagnostic().strip();
            if (!testCase.expectedDiagnostic().matches(actual)) {
                mismatches.add(
                        new BatestBlockParsers.GoldenMismatch(
                                true,
                                testCase.expectedDiagnostic().bodyStartLine(),
                                testCase.expectedDiagnostic().bodyEndLine(),
                                false,
                                actual,
                                "diagnostic mismatch (line "
                                        + testCase.expectedDiagnostic().headerLine()
                                        + ") ==> expected:\n"
                                        + testCase.expectedDiagnostic().expected()
                                        + "\n--- actual ---\n"
                                        + actual));
            }
        }
        for (BatestFile.StacktraceExpectation stExp : testCase.stacktraceExpectations()) {
            if (!stExp.appliesTo(activeOpt, true)) {
                continue;
            }
            String actual =
                    BatestBlockParsers.formatStacktrace(outcome.frames(), stExp.isExactInlined());
            if (!stExp.expected().equals(actual)) {
                mismatches.add(
                        new BatestBlockParsers.GoldenMismatch(
                                false,
                                stExp.bodyStartLine(),
                                stExp.bodyEndLine(),
                                true,
                                actual,
                                "stacktrace mismatch ("
                                        + stExp.describe()
                                        + ", line "
                                        + stExp.headerLine()
                                        + ") ==> expected:\n"
                                        + stExp.expected()
                                        + "\n--- actual ---\n"
                                        + actual));
            }
        }
        if (!mismatches.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            sb.append(file.relativePath())
                    .append(" :: ")
                    .append(testCase.displayName())
                    .append(" [native -O")
                    .append(activeOpt)
                    .append("]\n");
            for (BatestBlockParsers.GoldenMismatch m : mismatches) {
                sb.append(m.message()).append('\n');
            }
            Assertions.fail(sb.toString());
        }
    }

    private static void checkCppIrExpectations(
            BatestFile file, BatestFile.BatestCase testCase, CppModuleModel model, int activeOpt) {
        List<BatestFile.IrExpectation> cppExps =
                testCase.irExpectations().stream().filter(e -> e.tier() == IrTier.CPP).toList();
        if (cppExps.isEmpty()) {
            return;
        }
        IrSnapshot cppSnap =
                new IrSnapshot(
                        IrTier.CPP, null, "case.cpp", activeOpt, IrSnapshot.STAGE_FINAL, model);
        List<IrAssertionChecker.IrMismatch> mismatches =
                IrAssertionChecker.checkAll(cppExps, List.of(cppSnap), activeOpt, 0);
        if (!mismatches.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            sb.append(file.relativePath())
                    .append(" :: ")
                    .append(testCase.displayName())
                    .append(" [cpp -O")
                    .append(activeOpt)
                    .append("]\n");
            for (IrAssertionChecker.IrMismatch m : mismatches) {
                sb.append(m.message()).append('\n');
            }
            Assertions.fail(sb.toString());
        }
    }

    private static String firstLine(String text) {
        String stripped = text.strip();
        int nl = stripped.indexOf('\n');
        String line = nl < 0 ? stripped : stripped.substring(0, nl);
        return line.length() > 200 ? line.substring(0, 200) + "..." : line;
    }

    private static void deleteRecursivelyBestEffort(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        } catch (IOException ignored) {
            // Best-effort cleanup of temporary batch directory.
        }
    }
}
