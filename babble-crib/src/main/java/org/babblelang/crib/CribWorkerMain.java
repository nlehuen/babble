package org.babblelang.crib;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.TimeZone;
import java.util.TreeMap;
import org.babblelang.runtime.wasm.WasmExecWorker;

/**
 * Isolated warm worker JVM entrypoint managed by {@link CribWorkerPool} ({@code BIP041-D1}, {@code
 * BIP041-D7}).
 *
 * <p>Speaks its NDJSON protocol over a loopback socket to the coordinator ({@value
 * #IPC_PORT_OPTION}), authenticated by the token the coordinator writes on its standard input, and
 * keeps that socket in local variables only: a trial can't reach it, and what it writes to {@code
 * System.out}, {@link FileDescriptor#out}, or a child process with inherited I/O goes nowhere (the
 * coordinator discards the worker's standard streams). Every answer echoes the sequence number of
 * the frame it answers. Pre-warms ANTLR, {@code BuiltinAxioms}, and the HIR compiler, captures a
 * JVM-global baseline snapshot, and audits post-trial invariants ({@code System.getProperties()},
 * {@code Locale}, {@code TimeZone}, {@code System.out}/{@code System.err} identities, heap
 * headroom) after every trial.
 */
public final class CribWorkerMain {

    private static final String WARMUP_BATEST =
            """
            ## Warmup
            ```babble
            def f = fn (x: int): int -> ( x + 1 )
            assert(f(1) == 2)
            ```
            """;

    /** The option naming the coordinator's loopback port for the protocol socket. */
    static final String IPC_PORT_OPTION = "--ipc-port";

    private static final int MAX_TOKEN_LENGTH = 256;

    private CribWorkerMain() {}

    public static void main(String[] args) throws Exception {
        boolean wasmEnabled = true;
        int ipcPort = -1;
        for (int i = 0; i < args.length; i++) {
            if ("--no-wasm".equals(args[i])) {
                wasmEnabled = false;
            } else if (IPC_PORT_OPTION.equals(args[i]) && i + 1 < args.length) {
                ipcPort = Integer.parseInt(args[++i]);
            }
        }
        if (ipcPort <= 0) {
            throw new IllegalArgumentException(
                    "CribWorkerMain is started by CribWorkerPool with " + IPC_PORT_OPTION);
        }

        // The protocol socket lives in this frame's locals only, out of reach of trial code;
        // standard output and error are discarded by the coordinator.
        String token = readToken(new FileInputStream(FileDescriptor.in));
        Socket socket = new Socket(InetAddress.getLoopbackAddress(), ipcPort);
        socket.setTcpNoDelay(true);
        OutputStream socketOut = socket.getOutputStream();
        socketOut.write((token + "\n").getBytes(StandardCharsets.US_ASCII));
        socketOut.flush();
        BufferedReader protocolIn =
                new BufferedReader(
                        new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        BufferedWriter protocolOut =
                new BufferedWriter(new OutputStreamWriter(socketOut, StandardCharsets.UTF_8));

        PrintStream sinkOut =
                new PrintStream(OutputStream.nullOutputStream(), true, StandardCharsets.UTF_8);
        PrintStream sinkErr =
                new PrintStream(OutputStream.nullOutputStream(), true, StandardCharsets.UTF_8);
        System.setIn(InputStream.nullInputStream());
        System.setOut(sinkOut);
        System.setErr(sinkErr);

        WasmExecWorker wasmWorker =
                wasmEnabled && WasmExecWorker.isNodeAvailable() ? new WasmExecWorker() : null;
        CribEvaluator evaluator = new CribEvaluator(wasmWorker);

        try {
            // Pre-warm parser, axioms, and all 4 JVM execution modes before signaling ready.
            evaluator.evaluate(
                    new CribProtocol.TrialRequest(
                            WARMUP_BATEST,
                            "warmup.batest.md",
                            CribMode.DEFAULT_JVM_MODES,
                            CribEvaluator.isAsmVerifyAvailable(),
                            true,
                            false,
                            false,
                            5_000L,
                            "",
                            false));

            Baseline baseline = Baseline.capture(sinkOut, sinkErr);

            // Signal readiness to CribWorkerPool.
            Map<String, Object> ready = new LinkedHashMap<>();
            ready.put("ready", true);
            ready.put("asmVerifyAvailable", CribEvaluator.isAsmVerifyAvailable());
            ready.put("wasmAvailable", wasmWorker != null);
            protocolOut.write(CribProtocol.toJson(ready));
            protocolOut.write('\n');
            protocolOut.flush();

            String line;
            CribEvaluator.Trial trial = null;
            while ((line = protocolIn.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                CribProtocol.TrialResponse response;
                String poisonReason = null;
                // An unnumbered or unreadable frame is answered as -1, which the coordinator
                // takes for a desynchronized worker.
                long seq = -1;
                try {
                    Map<String, Object> frame = CribProtocol.parseObject(line);
                    seq = CribProtocol.seqOf(frame);
                    String kind = CribProtocol.frameOf(frame);
                    if ("begin".equals(kind)) {
                        CribProtocol.TrialRequest req = CribProtocol.decodeRequest(line);
                        List<String> failures = CribEvaluator.preload(stringList(frame));
                        trial = evaluator.begin(req);
                        // A barrier for the coordinator's debugger: every event before this one
                        // has been handled once it sees this marker outside a window.
                        CribEvaluator.probeWindowClose();
                        if (trial.early() == null) {
                            List<String> violations =
                                    req.strict()
                                            ? List.of()
                                            : CribEvaluator.budgetViolations(
                                                    req.batestContent(), req.sourceName());
                            send(
                                    protocolOut,
                                    seq,
                                    CribProtocol.encodeBegun(
                                            new CribProtocol.Begun(
                                                    trial.windows(),
                                                    violations.isEmpty(),
                                                    violations,
                                                    failures)));
                            continue;
                        }
                        CribEvaluator.EvalResult early = trial.early();
                        trial = null;
                        response = early.response();
                        poisonReason = early.poisonReason();
                    } else if ("window".equals(kind)) {
                        int index = CribProtocol.intField(frame, "index");
                        CribProtocol.ModeVerdict verdict = trial.runWindow(index);
                        // Ends the window for the coordinator's debugger, once its trial thread is
                        // done (BIP041-D11).
                        CribEvaluator.probeWindowClose();
                        send(
                                protocolOut,
                                seq,
                                CribProtocol.encodeWindowDone(
                                        index, verdict.status(), trial.poisonReason()));
                        continue;
                    } else if ("end".equals(kind)) {
                        CribEvaluator.EvalResult eval = trial.finish();
                        trial = null;
                        response = eval.response();
                        poisonReason = eval.poisonReason();
                    } else if ("baselineBegin".equals(kind)) {
                        List<String> failures = CribEvaluator.preload(stringList(frame));
                        CribEvaluator.probeWindowClose();
                        send(protocolOut, seq, CribProtocol.encodeBaselineBegun(failures));
                        continue;
                    } else if ("baselineFile".equals(kind)) {
                        String content = CribProtocol.stringField(frame, "batestContent");
                        String sourceName = CribProtocol.stringField(frame, "sourceName");
                        CribMode mode = CribMode.parseOne(CribProtocol.stringField(frame, "mode"));
                        boolean verify = CribProtocol.boolField(frame, "verify", true);
                        long timeoutMs =
                                CribProtocol.longField(
                                        frame, "timeoutMs", CribConfig.DEFAULT_TIMEOUT_MS);
                        boolean forcePortable =
                                CribProtocol.boolField(frame, "forcePortable", false);
                        CribEvaluator.BaselineFileResult res =
                                evaluator.runBaselineFile(
                                        content != null ? content : "",
                                        sourceName != null ? sourceName : "baseline.batest.md",
                                        mode,
                                        verify,
                                        timeoutMs,
                                        forcePortable);
                        CribEvaluator.probeWindowClose();
                        String filePoison = res.poisonReason();
                        String envPoison = baseline.audit();
                        if (filePoison == null && envPoison != null) {
                            filePoison = envPoison;
                        }
                        send(
                                protocolOut,
                                seq,
                                CribProtocol.encodeBaselineFileDone(
                                        res.casesRun(), res.parseError(), filePoison));
                        if (filePoison != null) {
                            break;
                        }
                        continue;
                    } else if ("baselineEnd".equals(kind)) {
                        send(protocolOut, seq, CribProtocol.encodeBaselineEnded());
                        continue;
                    } else {
                        CribProtocol.TrialRequest req = CribProtocol.decodeRequest(line);
                        CribEvaluator.EvalResult eval = evaluator.evaluate(req);
                        response = eval.response();
                        poisonReason = eval.poisonReason();
                    }
                    String envPoison = baseline.audit();
                    if (poisonReason == null && envPoison != null) {
                        poisonReason = envPoison;
                    }
                    if (poisonReason != null) {
                        response =
                                response.withWorkerStatus(true, poisonReason, response.elapsedMs());
                    }
                } catch (Throwable t) {
                    poisonReason = "Worker exception: " + t;
                    response =
                            new CribProtocol.TrialResponse(
                                    false,
                                    0L,
                                    List.of(),
                                    true,
                                    true,
                                    false,
                                    true,
                                    poisonReason,
                                    null,
                                    new CribProtocol.TrialSummary(0, 0, 1, 0, 1, 0),
                                    List.of());
                }

                send(protocolOut, seq, CribProtocol.encodeResponse(response));

                if (poisonReason != null) {
                    // Exit promptly after delivering the response so the coordinator spawns a fresh
                    // worker and any uninterruptible spinning thread is terminated cleanly.
                    break;
                }
            }
        } finally {
            if (wasmWorker != null) {
                wasmWorker.close();
            }
            // Force exit so any daemon or leaked user thread cannot linger after IPC closes,
            // or after the coordinator's socket breaks.
            Runtime.getRuntime().halt(0);
        }
    }

    private static void send(BufferedWriter out, long seq, String message) throws IOException {
        out.write(CribProtocol.withSeq(seq, message));
        out.write('\n');
        out.flush();
    }

    /** Reads the coordinator's token: the first line of standard input. */
    private static String readToken(InputStream in) throws IOException {
        ByteArrayOutputStream token = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) >= 0 && b != '\n') {
            if (token.size() >= MAX_TOKEN_LENGTH) {
                throw new IOException("Coordinator token too long");
            }
            token.write(b);
        }
        return token.toString(StandardCharsets.US_ASCII);
    }

    @SuppressWarnings("unchecked")
    private static List<String> stringList(Map<String, Object> frame) {
        List<String> names = new java.util.ArrayList<>();
        if (frame.get("preload") instanceof List<?> raw) {
            for (Object o : raw) {
                names.add(String.valueOf(o));
            }
        }
        return names;
    }

    /**
     * Startup snapshot of JVM-global mutable state audited after every trial ({@code BIP041-D7}).
     */
    private record Baseline(
            Map<String, String> systemProperties,
            Locale defaultLocale,
            TimeZone defaultTimeZone,
            PrintStream expectedOut,
            PrintStream expectedErr) {

        static Baseline capture(PrintStream out, PrintStream err) {
            // Initialize Locale and TimeZone before snapshotting System properties:
            // OpenJDK's first TimeZone.getDefault() call lazily sets "user.timezone".
            Locale locale = Locale.getDefault();
            TimeZone tz = TimeZone.getDefault();
            return new Baseline(snapshotProperties(), locale, tz, out, err);
        }

        private static Map<String, String> snapshotProperties() {
            Properties props = System.getProperties();
            Map<String, String> copy = new TreeMap<>();
            synchronized (props) {
                for (Map.Entry<Object, Object> e : props.entrySet()) {
                    copy.put(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
                }
            }
            return copy;
        }

        String audit() {
            if (System.out != expectedOut) {
                return "System.out stream was replaced by trial";
            }
            if (System.err != expectedErr) {
                return "System.err stream was replaced by trial";
            }
            if (!defaultLocale.equals(Locale.getDefault())) {
                return "Locale.getDefault() was mutated to " + Locale.getDefault();
            }
            if (!defaultTimeZone.equals(TimeZone.getDefault())) {
                return "TimeZone.getDefault() was mutated to " + TimeZone.getDefault().getID();
            }
            Map<String, String> currentProps = snapshotProperties();
            if (!systemProperties.equals(currentProps)) {
                return "System properties were mutated (" + diffPropertyKey(currentProps) + ")";
            }
            Runtime rt = Runtime.getRuntime();
            long used = rt.totalMemory() - rt.freeMemory();
            long max = rt.maxMemory();
            if (max > 0 && used > (max * 9) / 10) {
                return "Worker heap usage exceeded 90% watermark";
            }
            return null;
        }

        private String diffPropertyKey(Map<String, String> current) {
            for (Map.Entry<String, String> e : current.entrySet()) {
                if (!systemProperties.containsKey(e.getKey())) {
                    return "added " + e.getKey();
                }
                if (!e.getValue().equals(systemProperties.get(e.getKey()))) {
                    return "modified " + e.getKey();
                }
            }
            for (String key : systemProperties.keySet()) {
                if (!current.containsKey(key)) {
                    return "removed " + key;
                }
            }
            return "changed";
        }
    }
}
