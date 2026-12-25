package org.babblelang.crib;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.babblelang.common.TestOnly;

/**
 * Manages a bounded pool of warm {@link CribWorkerMain} JVM subprocesses ({@code BIP041-D1}).
 *
 * <p>Guarantees that user Babble code never runs inside the coordinator JVM: normal trials execute
 * in-process inside a warm pre-JITted worker (~10–50 ms), while hung, crashed, OOM'd, {@code
 * System.exit}'d, or poison-flagged workers are forcibly killed ({@link Process#destroyForcibly()})
 * and transparently replaced.
 *
 * <p>Each worker talks to the coordinator over its own loopback socket, authenticated by a token
 * the coordinator hands it on its standard input; the worker's standard output and error go
 * nowhere, so a trial writing to {@code FileDescriptor.out}, or a child process it starts with
 * inherited I/O, cannot reach the protocol. Every frame carries a sequence number the other side
 * checks, so a desynchronized worker is killed instead of answering the wrong request ({@code
 * BIP041-D7}).
 *
 * <p>The pool keeps {@code workers} slots, each idle, busy, or being respawned. A respawn that
 * fails is retried in the background with backoff, so a worker that can't start for a while (its
 * jar being rebuilt, say) never loses its slot; a request that finds no worker idle, none busy, and
 * a respawn failing gets {@code 503} instead of waiting forever.
 */
public final class CribWorkerPool implements Closeable {

    private static final long WORKER_START_TIMEOUT_MS = 30_000L;
    private static final long DEBUGGER_ACCEPT_TIMEOUT_MS = 20_000L;
    private static final long FRAME_TIMEOUT_MS = 30_000L;
    private static final long WINDOW_SLACK_MS = 10_000L;
    private static final long BORROW_POLL_MS = 100L;
    private static final long RESPAWN_BACKOFF_MIN_MS = 200L;
    private static final long RESPAWN_BACKOFF_MAX_MS = 5_000L;
    private static final int TOKEN_BYTES = 32;
    private static final SecureRandom RANDOM = new SecureRandom();

    public record HealthStats(
            int configuredWorkers,
            int idleWorkers,
            int busyWorkers,
            int respawningWorkers,
            String lastSpawnError,
            boolean wasmAvailable,
            boolean asmVerifyAvailable,
            boolean probesAvailable,
            long trialsServed,
            long workersRecycled,
            long uptimeMs) {

        /** Whether a worker slot is waiting on a respawn that keeps failing. */
        public boolean degraded() {
            return respawningWorkers > 0 && lastSpawnError != null;
        }
    }

    private static final class WorkerHandle {
        final Process process;
        final Socket socket;
        final BufferedWriter in;
        final BufferedReader out;
        final boolean asmVerifyAvailable;
        final boolean wasmAvailable;
        final CribDebugSession debug;
        final long generation;
        int requestsServed;
        long seq;
        boolean destroyed;

        private WorkerHandle(
                Process process,
                Socket socket,
                BufferedReader out,
                boolean asmVerifyAvailable,
                boolean wasmAvailable,
                CribDebugSession debug,
                long generation)
                throws IOException {
            this.process = process;
            this.socket = socket;
            this.in =
                    new BufferedWriter(
                            new OutputStreamWriter(
                                    socket.getOutputStream(), StandardCharsets.UTF_8));
            this.out = out;
            this.asmVerifyAvailable = asmVerifyAvailable;
            this.wasmAvailable = wasmAvailable;
            this.debug = debug;
            this.generation = generation;
        }

        /** Starts a worker JVM, waits for its authenticated connection, then for its warmup. */
        static WorkerHandle start(
                CribConfig config, Set<Process> liveProcesses, boolean withProbes, long generation)
                throws IOException {
            String token = HexFormat.of().formatHex(randomBytes(TOKEN_BYTES));
            Process process = null;
            Socket socket = null;
            CribDebugSession session = null;
            boolean started = false;
            try (ServerSocket ipc = new ServerSocket(0, 4, InetAddress.getLoopbackAddress())) {
                CribDebugSession.Listener listener = withProbes ? CribDebugSession.listen() : null;
                try {
                    List<String> cmd = new ArrayList<>();
                    cmd.add(resolveJavaBinary());
                    if (listener != null) {
                        // The worker's JDWP agent connects out to this single-use listener
                        // (BIP041-D10). Disable shared std/* caching on probed workers so each
                        // trial compiles and prepares fresh stdlib classes for JDWP breakpoints.
                        cmd.add(listener.agentOption());
                        cmd.add("-Dbabble.std.cache=false");
                    }
                    cmd.add("-Xmx" + config.workerXmx());
                    cmd.add("-XX:MaxMetaspaceSize=" + config.workerMetaspace());
                    // A warm worker would otherwise throw message-less preallocated exceptions
                    // from hot sites, a spurious difference for cross-mode error parity.
                    cmd.add("-XX:-OmitStackTraceInFastThrow");
                    cmd.add("-Djava.awt.headless=true");
                    cmd.add("-cp");
                    cmd.add(System.getProperty("java.class.path"));
                    cmd.add(CribWorkerMain.class.getName());
                    cmd.add(CribWorkerMain.IPC_PORT_OPTION);
                    cmd.add(String.valueOf(ipc.getLocalPort()));
                    if (!config.wasmEnabled()) {
                        cmd.add("--no-wasm");
                    }
                    ProcessBuilder pb = new ProcessBuilder(cmd);
                    // Nothing a trial writes to the worker's standard streams reaches anyone.
                    pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
                    pb.redirectError(ProcessBuilder.Redirect.DISCARD);
                    process = pb.start();
                    liveProcesses.add(process);
                    if (listener != null) {
                        session = listener.accept(DEBUGGER_ACCEPT_TIMEOUT_MS);
                    }
                } finally {
                    if (listener != null) {
                        listener.close();
                    }
                }
                try (OutputStream stdin = process.getOutputStream()) {
                    stdin.write((token + "\n").getBytes(StandardCharsets.US_ASCII));
                }
                socket = acceptWorker(ipc, token, process);
                socket.setTcpNoDelay(true);
                socket.setSoTimeout((int) WORKER_START_TIMEOUT_MS);
                BufferedReader out =
                        new BufferedReader(
                                new InputStreamReader(
                                        socket.getInputStream(), StandardCharsets.UTF_8));
                String readyLine;
                try {
                    readyLine = out.readLine();
                } catch (SocketTimeoutException e) {
                    throw new IOException(
                            "Worker JVM did not signal ready within "
                                    + WORKER_START_TIMEOUT_MS
                                    + "ms");
                }
                if (readyLine == null) {
                    throw new IOException(
                            "Worker JVM exited before signaling ready (exit="
                                    + safeExitCode(process)
                                    + ")");
                }
                Map<String, Object> ready = CribProtocol.parseObject(readyLine);
                if (!Boolean.TRUE.equals(ready.get("ready"))) {
                    throw new IOException("Unexpected worker ready payload: " + readyLine);
                }
                WorkerHandle worker =
                        new WorkerHandle(
                                process,
                                socket,
                                out,
                                Boolean.TRUE.equals(ready.get("asmVerifyAvailable")),
                                Boolean.TRUE.equals(ready.get("wasmAvailable")),
                                session,
                                generation);
                started = true;
                return worker;
            } catch (RuntimeException e) {
                throw new IOException("Failed to initialize worker JVM: " + e.getMessage(), e);
            } finally {
                if (!started) {
                    closeQuietly(socket);
                    if (process != null) {
                        liveProcesses.remove(process);
                        process.destroyForcibly();
                    }
                    if (session != null) {
                        session.close();
                    }
                }
            }
        }

        boolean isAlive() {
            return !destroyed && process.isAlive();
        }

        void destroy(Set<Process> liveProcesses) {
            if (destroyed) {
                return;
            }
            destroyed = true;
            liveProcesses.remove(process);
            if (process.isAlive()) {
                process.destroyForcibly();
            }
            closeQuietly(socket);
            if (debug != null) {
                debug.close();
            }
        }

        /** Sends the next frame, numbered for the worker to echo back. */
        void send(String message) throws WorkerFailure {
            seq++;
            try {
                in.write(CribProtocol.withSeq(seq, message));
                in.write('\n');
                in.flush();
            } catch (IOException e) {
                throw new WorkerFailure(
                        CribProtocol.STATUS_WORKER_CRASHED, "Worker I/O failure: " + e);
            }
        }
    }

    /**
     * Accepts the worker's protocol connection: the first one that presents {@code token}, so
     * another local process connecting first is turned away.
     */
    private static Socket acceptWorker(ServerSocket ipc, String token, Process process)
            throws IOException {
        byte[] expected = token.getBytes(StandardCharsets.US_ASCII);
        long deadline = System.nanoTime() + WORKER_START_TIMEOUT_MS * 1_000_000L;
        while (true) {
            long remainingMs = (deadline - System.nanoTime()) / 1_000_000L;
            if (remainingMs <= 0) {
                throw new IOException(
                        "Worker JVM did not connect within " + WORKER_START_TIMEOUT_MS + "ms");
            }
            if (!process.isAlive()) {
                throw new IOException(
                        "Worker JVM exited before connecting (exit=" + safeExitCode(process) + ")");
            }
            ipc.setSoTimeout((int) Math.min(remainingMs, 250L));
            Socket candidate;
            try {
                candidate = ipc.accept();
            } catch (SocketTimeoutException e) {
                continue;
            }
            try {
                candidate.setSoTimeout((int) Math.min(Math.max(remainingMs, 1L), 5_000L));
                byte[] presented = readTokenLine(candidate.getInputStream(), expected.length);
                if (presented != null && MessageDigest.isEqual(presented, expected)) {
                    candidate.setSoTimeout(0);
                    return candidate;
                }
            } catch (IOException e) {
                // Not the worker: fall through and keep listening.
            }
            closeQuietly(candidate);
        }
    }

    /** Reads one line of at most {@code max} bytes without buffering past it, else null. */
    private static byte[] readTokenLine(InputStream in, int max) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream(max);
        while (true) {
            int b = in.read();
            if (b < 0) {
                return null;
            }
            if (b == '\n') {
                return line.toByteArray();
            }
            if (line.size() >= max) {
                return null;
            }
            line.write(b);
        }
    }

    private static byte[] randomBytes(int n) {
        byte[] bytes = new byte[n];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    private static void closeQuietly(Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (IOException ignored) {
                // Already closed.
            }
        }
    }

    private final CribConfig config;
    private final ArrayBlockingQueue<WorkerHandle> idlePool;
    private final Set<Process> liveProcesses = ConcurrentHashMap.newKeySet();
    private final ExecutorService respawnExec =
            Executors.newCachedThreadPool(r -> {
                Thread t = new Thread(r, "crib-worker-respawn");
                t.setDaemon(true);
                return t;
            });
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicInteger busyCount = new AtomicInteger(0);
    private final AtomicInteger respawning = new AtomicInteger(0);
    private final AtomicLong spawnFailures = new AtomicLong(0);
    private final AtomicLong generation = new AtomicLong(0);
    private final AtomicLong trialsServed = new AtomicLong(0);
    private final AtomicLong workersRecycled = new AtomicLong(0);
    private final AtomicInteger injectedSpawnFailures = new AtomicInteger(0);
    private final long startedAtNanos = System.nanoTime();
    private final Thread shutdownHook;

    private volatile boolean asmVerifyAvailable;
    private volatile boolean wasmAvailable;
    private volatile boolean probesAvailable;
    private volatile String lastSpawnError;

    public CribWorkerPool(CribConfig config) throws IOException {
        this.config = config;
        this.idlePool = new ArrayBlockingQueue<>(config.workers());
        this.shutdownHook =
                new Thread(
                        () -> {
                            for (Process p : liveProcesses) {
                                if (p.isAlive()) {
                                    p.destroyForcibly();
                                }
                            }
                        },
                        "crib-shutdown-hook");
        Runtime.getRuntime().addShutdownHook(shutdownHook);

        this.probesAvailable = config.probesEnabled() && CribDebugSession.isAvailable();
        try {
            for (int i = 0; i < config.workers(); i++) {
                WorkerHandle w = spawn();
                this.asmVerifyAvailable = w.asmVerifyAvailable;
                this.wasmAvailable = w.wasmAvailable;
                idlePool.add(w);
            }
        } catch (IOException e) {
            close();
            throw e;
        }
    }

    public boolean isWasmAvailable() {
        return config.wasmEnabled() && wasmAvailable;
    }

    public boolean isAsmVerifyAvailable() {
        return asmVerifyAvailable;
    }

    /** Whether workers run the JDWP agent, so requests may carry probes ({@code BIP041-I5}). */
    public boolean isProbesAvailable() {
        return probesAvailable;
    }

    /** Makes the next {@code count} worker spawns fail, as if the worker JVM couldn't start. */
    @TestOnly
    void failSpawnsForTest(int count) {
        injectedSpawnFailures.set(count);
    }

    /**
     * Spawns a worker, with the JDWP agent while probes are available. Probes become unavailable
     * for the pool only when a worker can't start with the agent but starts without it (a runtime
     * without {@code jdk.jdwp.agent}, say); a worker that can't start at all leaves them be.
     */
    private WorkerHandle spawn() throws IOException {
        try {
            if (injectedSpawnFailures.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
                throw new IOException("injected spawn failure");
            }
            long gen = generation.get();
            WorkerHandle worker;
            if (probesAvailable) {
                try {
                    worker = WorkerHandle.start(config, liveProcesses, true, gen);
                } catch (IOException withAgent) {
                    worker = WorkerHandle.start(config, liveProcesses, false, gen);
                    probesAvailable = false;
                }
            } else {
                worker = WorkerHandle.start(config, liveProcesses, false, gen);
            }
            lastSpawnError = null;
            return worker;
        } catch (IOException e) {
            lastSpawnError = e.getMessage();
            spawnFailures.incrementAndGet();
            throw e;
        }
    }

    public HealthStats health() {
        return new HealthStats(
                config.workers(),
                idlePool.size(),
                busyCount.get(),
                respawning.get(),
                lastSpawnError,
                isWasmAvailable(),
                asmVerifyAvailable,
                probesAvailable,
                trialsServed.get(),
                workersRecycled.get(),
                Math.max(0L, (System.nanoTime() - startedAtNanos) / 1_000_000L));
    }

    /** Executes one trial on an isolated warm worker JVM with hard timeout and poison recovery. */
    public CribProtocol.TrialResponse evaluate(CribProtocol.TrialRequest req)
            throws InterruptedException {
        long startNanos = System.nanoTime();
        WorkerHandle worker = borrowWorker(req.fresh());
        boolean healthy = false;
        try {
            Finished finished = evaluateOn(worker, req, startNanos);
            healthy = finished.healthy();
            return finished.response();
        } finally {
            release(worker, healthy);
        }
    }

    /** A probed trial's response, its windows and what its probes observed. */
    public record ProbedOutcome(
            CribProtocol.TrialResponse response,
            CribProtocol.Begun begun,
            List<CribDebugSession.WindowKey> windows,
            CribDebugSession.ProbeRun run) {}

    /** A worker that stopped answering: its synthetic status and reason. */
    private static final class WorkerFailure extends Exception {
        final String status;

        WorkerFailure(String status, String reason) {
            super(reason, null, false, false);
            this.status = status;
        }
    }

    /**
     * Reads the worker's answer to the last frame sent: a frame numbered like it, within {@code
     * deadlineMs}. Anything else means the worker is out of step, and it is killed.
     */
    private static String readFrame(WorkerHandle worker, long deadlineMs) throws WorkerFailure {
        String line;
        try {
            worker.socket.setSoTimeout((int) Math.min(Integer.MAX_VALUE, Math.max(1L, deadlineMs)));
            line = worker.out.readLine();
        } catch (SocketTimeoutException te) {
            throw new WorkerFailure(
                    CribProtocol.STATUS_TIMEOUT,
                    "Coordinator watchdog timed out after " + deadlineMs + "ms");
        } catch (IOException e) {
            throw new WorkerFailure(CribProtocol.STATUS_WORKER_CRASHED, "Worker I/O failure: " + e);
        }
        if (line == null) {
            throw new WorkerFailure(
                    CribProtocol.STATUS_WORKER_CRASHED,
                    "Worker JVM terminated unexpectedly (exit="
                            + safeExitCode(worker.process)
                            + ")");
        }
        if (!line.startsWith(CribProtocol.seqPrefix(worker.seq))) {
            throw new WorkerFailure(
                    CribProtocol.STATUS_WORKER_CRASHED,
                    "Worker protocol desynchronized: expected the answer to frame "
                            + worker.seq
                            + ", got "
                            + abbreviate(line));
        }
        return line;
    }

    private static String abbreviate(String line) {
        return line.length() <= 120 ? line : line.substring(0, 120) + "...";
    }

    /** One suite file to run during a baseline pass ({@code BIP041-I6}). */
    public record BaselineFile(String relativePath, String content) {}

    /**
     * Runs {@code probes} over {@code files} in {@code mode} inside a warm worker JVM using the
     * file-batched baseline protocol ({@code BIP041-I6}). Early-exits as soon as every probe and
     * branch arm has been reached; recovers transparently from mid-baseline worker crashes/poison.
     */
    public CribDebugSession.ProbeRun evaluateBaseline(
            CribMode mode,
            List<BaselineFile> files,
            List<CribProbeResolver.ResolvedProbe> probes,
            boolean verify,
            long timeoutMs,
            boolean forcePortable)
            throws InterruptedException {
        if (files.isEmpty() || probes.isEmpty()) {
            return new CribDebugSession.ProbeRun(List.of(), List.of(), null);
        }
        List<String> preload = collectPreloadClasses(probes);
        long fileFrameTimeoutMs = Math.max(60_000L, timeoutMs * 10L);
        CribDebugSession.ProbeRun accumulated = null;
        int nextFile = 0;
        int consecutiveFailures = 0;

        while (nextFile < files.size()) {
            WorkerHandle worker = borrowWorker(false);
            boolean returnHealthy = false;
            boolean trialStarted = false;
            CribDebugSession debug = worker.debug;
            try {
                if (debug == null || !debug.isConnected()) {
                    return new CribDebugSession.ProbeRun(
                            List.of(), List.of(), "worker has no debugger connection");
                }
                debug.startBarrier();
                worker.send(CribProtocol.encodeBaselineBegin(preload));
                readFrame(worker, FRAME_TIMEOUT_MS);
                debug.beginBaseline(probes, config.probeEventBudget());
                trialStarted = true;

                boolean poisoned = false;
                String parseFailure = null;
                while (nextFile < files.size()) {
                    int idx = nextFile;
                    BaselineFile bf = files.get(idx);
                    debug.armBaselineWindow(idx, mode.label());
                    worker.send(
                            CribProtocol.encodeBaselineFile(
                                    bf.content(),
                                    bf.relativePath(),
                                    mode,
                                    verify,
                                    timeoutMs,
                                    forcePortable));
                    Map<String, Object> done =
                            CribProtocol.parseObject(readFrame(worker, fileFrameTimeoutMs));
                    debug.closeWindow(idx);
                    nextFile++;
                    consecutiveFailures = 0;

                    String parseErr = CribProtocol.stringField(done, "parseError");
                    if (parseErr != null) {
                        parseFailure = parseErr;
                        break;
                    }
                    String poison = CribProtocol.stringField(done, "poisonReason");
                    if (poison != null) {
                        poisoned = true;
                        if (poison.startsWith("Uninterruptible")) {
                            debug.abandon("a timed-out baseline thread is still running");
                        }
                        break;
                    }
                    if (debug.allBaselineTargetsReached()) {
                        nextFile = files.size();
                        break;
                    }
                }

                if (!poisoned) {
                    worker.send(CribProtocol.encodeBaselineEnd());
                    readFrame(worker, FRAME_TIMEOUT_MS);
                }
                CribDebugSession.ProbeRun run = debug.endTrial();
                trialStarted = false;
                if (parseFailure != null) {
                    run = new CribDebugSession.ProbeRun(run.reachedIn(), run.arms(), parseFailure);
                }
                accumulated = CribProbeReport.merge(accumulated, run);
                if (!poisoned) {
                    worker.requestsServed++;
                    boolean recycle =
                            !worker.isAlive()
                                    || (config.maxRequestsPerWorker() > 0
                                            && worker.requestsServed
                                                    >= config.maxRequestsPerWorker());
                    if (recycle) {
                        workersRecycled.incrementAndGet();
                    }
                    returnHealthy = !recycle;
                } else {
                    workersRecycled.incrementAndGet();
                }
                if (parseFailure != null
                        || (accumulated != null && accumulated.failure() != null)) {
                    return accumulated;
                }
            } catch (WorkerFailure failure) {
                worker.process.destroyForcibly();
                if (trialStarted && debug != null) {
                    debug.awaitDisconnect(CribDebugSession.CLOSE_WAIT_MS);
                    accumulated = CribProbeReport.merge(accumulated, debug.endTrial());
                    trialStarted = false;
                }
                workersRecycled.incrementAndGet();
                nextFile++;
                if (++consecutiveFailures >= 3) {
                    return new CribDebugSession.ProbeRun(
                            accumulated != null ? accumulated.reachedIn() : List.of(),
                            accumulated != null ? accumulated.arms() : List.of(),
                            "Baseline aborted after repeated worker failures: "
                                    + failure.getMessage());
                }
            } finally {
                if (trialStarted && debug != null) {
                    debug.endTrial();
                }
                release(worker, returnHealthy);
            }
        }
        return accumulated != null
                ? accumulated
                : new CribDebugSession.ProbeRun(List.of(), List.of(), null);
    }

    private static List<String> collectPreloadClasses(
            List<CribProbeResolver.ResolvedProbe> probes) {
        List<String> preload = new ArrayList<>();
        for (CribProbeResolver.ResolvedProbe probe : probes) {
            if (probe.dynamic()) {
                continue;
            }
            for (String cls : probe.classes()) {
                if (!preload.contains(cls)) {
                    preload.add(cls);
                }
            }
        }
        return preload;
    }

    /**
     * Executes a trial with coverage probes ({@code BIP041-D11}): the worker receives a {@code
     * begin} frame, then one {@code window} frame per {@code (case, mode)}, then {@code end}. Each
     * window's probes are armed while the worker waits for its frame, so no worker thread ever
     * waits for the debugger.
     */
    public ProbedOutcome evaluateProbed(
            CribProtocol.TrialRequest req, List<CribProbeResolver.ResolvedProbe> probes)
            throws InterruptedException {
        long startNanos = System.nanoTime();
        WorkerHandle worker = borrowWorker(req.fresh());
        boolean returnHealthy = false;
        boolean recycled = req.fresh();
        String recycleReason = req.fresh() ? "fresh worker requested" : null;
        CribProtocol.Begun begun = null;
        List<CribDebugSession.WindowKey> keys = List.of();
        boolean trialStarted = false;
        try {
            CribDebugSession debug = worker.debug;
            if (debug == null || !debug.isConnected()) {
                Finished finished = evaluateOn(worker, req, startNanos);
                returnHealthy = finished.healthy();
                return new ProbedOutcome(
                        finished.response(),
                        null,
                        List.of(),
                        new CribDebugSession.ProbeRun(
                                List.of(), List.of(), "worker has no debugger connection"));
            }
            try {
                List<String> preload = new ArrayList<>();
                for (CribProbeResolver.ResolvedProbe probe : probes) {
                    if (probe.dynamic()) {
                        continue;
                    }
                    for (String cls : probe.classes()) {
                        if (!preload.contains(cls)) {
                            preload.add(cls);
                        }
                    }
                }
                debug.startBarrier();
                worker.send(CribProtocol.encodeBegin(req, preload));
                String line = readFrame(worker, FRAME_TIMEOUT_MS);
                Map<String, Object> frame = CribProtocol.parseObject(line);
                if (!"begun".equals(CribProtocol.frameOf(frame))) {
                    CribProtocol.TrialResponse resp = CribProtocol.decodeResponse(line);
                    worker.requestsServed++;
                    trialsServed.incrementAndGet();
                    boolean recycle = mustRecycle(worker, resp);
                    CribProtocol.TrialResponse finished =
                            finishResponse(worker, resp, recycled, recycleReason, startNanos);
                    returnHealthy = !recycle;
                    return new ProbedOutcome(finished, null, List.of(), null);
                }
                begun = CribProtocol.decodeBegun(frame);
                keys = new ArrayList<>();
                for (CribEvaluator.Window w : begun.windows()) {
                    keys.add(new CribDebugSession.WindowKey(w.caseIndex(), w.mode().label()));
                }
                debug.beginTrial(probes, keys, config.probeEventBudget());
                trialStarted = true;
                for (int i = 0; i < keys.size(); i++) {
                    debug.armWindow(i);
                    worker.send(CribProtocol.encodeWindow(i));
                    Map<String, Object> done =
                            CribProtocol.parseObject(
                                    readFrame(worker, req.timeoutMs() + WINDOW_SLACK_MS));
                    debug.closeWindow(i);
                    String poison = CribProtocol.stringField(done, "poisonReason");
                    if (poison != null && poison.startsWith("Uninterruptible")) {
                        debug.abandon("a timed-out window's thread is still running");
                    }
                }
                worker.send(CribProtocol.encodeEnd());
                CribProtocol.TrialResponse resp =
                        CribProtocol.decodeResponse(readFrame(worker, FRAME_TIMEOUT_MS));
                CribDebugSession.ProbeRun run = debug.endTrial();
                trialStarted = false;
                worker.requestsServed++;
                trialsServed.incrementAndGet();
                boolean recycle = mustRecycle(worker, resp);
                CribProtocol.TrialResponse finished =
                        finishResponse(worker, resp, recycled, recycleReason, startNanos);
                returnHealthy = !recycle;
                return new ProbedOutcome(finished, begun, keys, run);
            } catch (WorkerFailure failure) {
                // The worker hung or died: kill it, drain the events it already sent, and keep
                // what its probes recorded (BIP041-D18).
                worker.process.destroyForcibly();
                CribDebugSession.ProbeRun run = null;
                if (trialStarted) {
                    debug.awaitDisconnect(CribDebugSession.CLOSE_WAIT_MS);
                    run = debug.endTrial();
                    trialStarted = false;
                }
                workersRecycled.incrementAndGet();
                trialsServed.incrementAndGet();
                long elapsedMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
                return new ProbedOutcome(
                        syntheticFailure(req, failure.status, failure.getMessage(), elapsedMs),
                        begun,
                        keys,
                        run);
            } finally {
                if (trialStarted) {
                    debug.endTrial();
                }
            }
        } finally {
            release(worker, returnHealthy);
        }
    }

    private boolean mustRecycle(WorkerHandle worker, CribProtocol.TrialResponse resp) {
        return resp.workerRecycled()
                || resp.poisonReason() != null
                || !worker.isAlive()
                || (config.maxRequestsPerWorker() > 0
                        && worker.requestsServed >= config.maxRequestsPerWorker());
    }

    private CribProtocol.TrialResponse finishResponse(
            WorkerHandle worker,
            CribProtocol.TrialResponse resp,
            boolean recycled,
            String recycleReason,
            long startNanos) {
        long elapsedMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
        if (mustRecycle(worker, resp)) {
            String finalReason =
                    resp.poisonReason() != null
                            ? resp.poisonReason()
                            : (config.maxRequestsPerWorker() > 0
                                            && worker.requestsServed
                                                    >= config.maxRequestsPerWorker()
                                    ? "maxRequestsPerWorker ("
                                            + config.maxRequestsPerWorker()
                                            + ") reached"
                                    : recycleReason);
            workersRecycled.incrementAndGet();
            return resp.withWorkerStatus(true, finalReason, elapsedMs);
        }
        return resp.withWorkerStatus(recycled, recycleReason, elapsedMs);
    }

    /** A plain trial's response, and whether its worker may serve again. */
    private record Finished(CribProtocol.TrialResponse response, boolean healthy) {}

    /** Runs a plain trial on {@code worker}, outside the pool's borrowing. */
    private Finished evaluateOn(
            WorkerHandle worker, CribProtocol.TrialRequest req, long startNanos) {
        String line;
        try {
            worker.send(CribProtocol.encodeRequest(req));
            line = readFrame(worker, computeOuterDeadlineMs(req));
        } catch (WorkerFailure failure) {
            workersRecycled.incrementAndGet();
            trialsServed.incrementAndGet();
            long elapsedMs = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
            return new Finished(
                    syntheticFailure(req, failure.status, failure.getMessage(), elapsedMs), false);
        }
        CribProtocol.TrialResponse resp = CribProtocol.decodeResponse(line);
        worker.requestsServed++;
        trialsServed.incrementAndGet();
        boolean healthy = !mustRecycle(worker, resp);
        String reason = req.fresh() ? "fresh worker requested" : null;
        return new Finished(finishResponse(worker, resp, req.fresh(), reason, startNanos), healthy);
    }

    /**
     * Returns a borrowed worker: to the idle pool when it may serve again, else kills it and
     * respawns its slot. A worker spawned before the last {@link #recycleAll()} is replaced.
     */
    private void release(WorkerHandle worker, boolean healthy) {
        busyCount.decrementAndGet();
        boolean current = worker.generation == generation.get();
        if (healthy && current && !closed.get() && worker.isAlive()) {
            if (!idlePool.offer(worker)) {
                worker.destroy(liveProcesses);
            }
            return;
        }
        if (healthy && !current) {
            workersRecycled.incrementAndGet();
        }
        worker.destroy(liveProcesses);
        scheduleReplacement();
    }

    /**
     * Replaces every worker with a fresh warm worker JVM: idle ones now, busy ones once their trial
     * ends (after a rebuild, say). A replacement that can't start is retried in the background, and
     * the first failure is rethrown.
     *
     * @return the number of idle workers replaced now
     */
    public int recycleAll() throws IOException {
        generation.incrementAndGet();
        List<WorkerHandle> drained = new ArrayList<>();
        idlePool.drainTo(drained);
        for (WorkerHandle w : drained) {
            w.destroy(liveProcesses);
            workersRecycled.incrementAndGet();
        }
        IOException failure = null;
        for (int i = 0; i < drained.size() && !closed.get(); i++) {
            if (failure == null) {
                try {
                    WorkerHandle w = spawn();
                    if (!idlePool.offer(w)) {
                        w.destroy(liveProcesses);
                    }
                    continue;
                } catch (IOException e) {
                    failure = e;
                }
            }
            scheduleReplacement();
        }
        if (failure != null) {
            throw failure;
        }
        return drained.size();
    }

    /**
     * Takes an idle worker, waiting while the others are busy or respawning. Gives up with {@link
     * IllegalStateException} (HTTP {@code 503}) when no worker is busy and a respawn has failed
     * since the wait began: no worker is coming back soon.
     */
    private WorkerHandle borrowWorker(boolean fresh) throws InterruptedException {
        long failuresAtStart = spawnFailures.get();
        while (true) {
            if (closed.get()) {
                throw new IllegalStateException("CribWorkerPool is closed");
            }
            WorkerHandle w = idlePool.poll(BORROW_POLL_MS, TimeUnit.MILLISECONDS);
            if (w != null) {
                busyCount.incrementAndGet();
                return prepare(w, fresh);
            }
            if (busyCount.get() == 0
                    && idlePool.isEmpty()
                    && spawnFailures.get() != failuresAtStart) {
                throw new IllegalStateException(
                        "No worker JVM available: "
                                + lastSpawnError
                                + " (respawn retried in the background)");
            }
        }
    }

    /** Swaps a borrowed worker for a new one when it is dead, stale, or {@code fresh} is asked. */
    private WorkerHandle prepare(WorkerHandle w, boolean fresh) {
        boolean stale = w.generation != generation.get();
        if (!(fresh && w.requestsServed > 0) && !stale && w.isAlive()) {
            return w;
        }
        w.destroy(liveProcesses);
        workersRecycled.incrementAndGet();
        try {
            return spawn();
        } catch (IOException e) {
            busyCount.decrementAndGet();
            scheduleReplacement();
            throw new IllegalStateException(
                    "No worker JVM available: "
                            + e.getMessage()
                            + " (respawn retried in the background)");
        }
    }

    /** Respawns one slot in the background, retrying with backoff until it starts. */
    private void scheduleReplacement() {
        if (closed.get()) {
            return;
        }
        respawning.incrementAndGet();
        try {
            respawnExec.execute(() -> {
                long backoff = RESPAWN_BACKOFF_MIN_MS;
                try {
                    while (!closed.get()) {
                        try {
                            WorkerHandle replacement = spawn();
                            if (closed.get() || !idlePool.offer(replacement)) {
                                replacement.destroy(liveProcesses);
                            }
                            return;
                        } catch (IOException e) {
                            // Recorded by spawn(); retried below.
                        }
                        Thread.sleep(backoff);
                        backoff = Math.min(backoff * 2, RESPAWN_BACKOFF_MAX_MS);
                    }
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                } finally {
                    respawning.decrementAndGet();
                }
            });
        } catch (RejectedExecutionException e) {
            respawning.decrementAndGet();
        }
    }

    private long computeOuterDeadlineMs(CribProtocol.TrialRequest req) {
        int estimatedCases = countCaseHeadings(req.batestContent());
        int modeCount = Math.max(1, req.modes().size());
        long perCaseBudget = req.timeoutMs() * modeCount;
        long total = perCaseBudget * Math.max(1, estimatedCases) + 5_000L;
        long cap = Math.max(config.maxTimeoutMs() * modeCount + 10_000L, perCaseBudget + 5_000L);
        return Math.min(total, cap);
    }

    private static int countCaseHeadings(String content) {
        if (content == null || content.isEmpty()) {
            return 1;
        }
        int count = 0;
        int idx = 0;
        while (idx < content.length()) {
            if (content.startsWith("## ", idx) || content.startsWith("##\t", idx)) {
                count++;
            }
            int nl = content.indexOf('\n', idx);
            if (nl < 0) {
                break;
            }
            idx = nl + 1;
        }
        return Math.max(1, count);
    }

    private static CribProtocol.TrialResponse syntheticFailure(
            CribProtocol.TrialRequest req, String status, String reason, long elapsedMs) {
        List<String> labels = req.modes().stream().map(CribMode::label).toList();
        Map<String, CribProtocol.ModeVerdict> modes = new LinkedHashMap<>();
        for (String label : labels) {
            modes.put(
                    label,
                    new CribProtocol.ModeVerdict(
                            status, null, "", "", reason, reason, List.of(), null, elapsedMs));
        }
        boolean isTimeout = CribProtocol.STATUS_TIMEOUT.equals(status);
        CribProtocol.CaseVerdict syntheticCase =
                new CribProtocol.CaseVerdict("<worker>", 0, 0, false, true, null, modes);
        CribProtocol.TrialSummary summary =
                new CribProtocol.TrialSummary(1, 0, 1, 0, isTimeout ? 0 : 1, isTimeout ? 1 : 0);
        return new CribProtocol.TrialResponse(
                false,
                elapsedMs,
                labels,
                req.verify(),
                req.parity(),
                req.strict(),
                true,
                reason,
                null,
                summary,
                List.of(syntheticCase));
    }

    private static int safeExitCode(Process p) {
        try {
            if (!p.waitFor(200, TimeUnit.MILLISECONDS)) {
                return -1;
            }
            return p.exitValue();
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return -1;
        }
    }

    private static String resolveJavaBinary() {
        return ProcessHandle.current()
                .info()
                .command()
                .orElseGet(() -> {
                    boolean isWindows =
                            System.getProperty("os.name", "")
                                    .toLowerCase(java.util.Locale.ROOT)
                                    .contains("win");
                    return Path.of(
                                    System.getProperty("java.home"),
                                    "bin",
                                    isWindows ? "java.exe" : "java")
                            .toString();
                });
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        try {
            Runtime.getRuntime().removeShutdownHook(shutdownHook);
        } catch (IllegalStateException ignored) {
            // JVM already shutting down.
        }
        respawnExec.shutdownNow();
        List<WorkerHandle> drained = new ArrayList<>();
        idlePool.drainTo(drained);
        for (WorkerHandle w : drained) {
            w.destroy(liveProcesses);
        }
        for (Process p : liveProcesses) {
            if (p.isAlive()) {
                p.destroyForcibly();
            }
        }
        liveProcesses.clear();
    }
}
