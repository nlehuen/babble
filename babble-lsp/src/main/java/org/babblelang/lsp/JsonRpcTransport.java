package org.babblelang.lsp;

import com.fasterxml.jackson.jr.ob.JSON;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;

/**
 * Zero-new-dependency JSON-RPC 2.0 transport for LSP 3.17 ({@code Content-Length} framing) and
 * read-only MCP (newline-delimited JSON) ({@code BIP086-D2}, {@code BIP086-D8}).
 *
 * <p>Schedules debounced async {@link BabbleCoreOracle} runs on JDK 25 virtual threads with
 * document-version staleness cancellation and {@code $/cancelRequest} tracking.
 */
public final class JsonRpcTransport {
    static final long DEFAULT_DEBOUNCE_MS = 80L;
    private static final int INTERNAL_ERROR = -32603;
    private static final int REQUEST_CANCELLED = -32800;
    private static final Frame END = new Frame(null, null);
    private static final int MAX_LOGGED_FRAMES = 20;

    private final BabbleLspHost host;
    private final Path workspaceRoot;
    private final long debounceMs;
    private final Object writeLock = new Object();
    // Ids of the requests that wait for their turn, and whether they were cancelled meanwhile.
    private final Map<Object, Boolean> waiting = new ConcurrentHashMap<>();
    private final Map<String, ScheduledFuture<?>> pendingOracle = new ConcurrentHashMap<>();
    private final ScheduledExecutorService debouncer =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "babble-lsp-debounce");
                t.setDaemon(true);
                return t;
            });
    private final ExecutorService oraclePool = Executors.newVirtualThreadPerTaskExecutor();

    public JsonRpcTransport(BabbleLspHost host, Path workspaceRoot, boolean noDebounce) {
        this(host, workspaceRoot, noDebounce ? 0L : DEFAULT_DEBOUNCE_MS);
    }

    public JsonRpcTransport(BabbleLspHost host, Path workspaceRoot, long debounceMs) {
        this.host = host;
        this.workspaceRoot = workspaceRoot;
        this.debounceMs = Math.max(0L, debounceMs);
    }

    /** Serves LSP 3.17 Content-Length framed messages until EOF or {@code exit}. */
    public void serveLsp(InputStream rawIn, OutputStream rawOut) throws IOException {
        BlockingQueue<Frame> frames = new LinkedBlockingQueue<>();
        Thread reader = new Thread(() -> readFrames(rawIn, frames), "babble-lsp-reader");
        reader.setDaemon(true);
        reader.start();
        BufferedOutputStream out = new BufferedOutputStream(rawOut);
        if (host.isOracleEnabled() && debounceMs > 0L) {
            host.oracle().setAnalyzedInBackground(true);
        }
        try {
            while (true) {
                Frame frame = frames.take();
                if (frame == END) {
                    break;
                }
                String payload = frame.payload();
                Map<String, Object> msg = frame.message();
                String method = methodOf(msg);
                Object idObj = msg != null ? msg.get("id") : null;
                if (idObj != null && Boolean.TRUE.equals(waiting.remove(idObj))) {
                    writeLspFrame(out, errorResponse(idObj, REQUEST_CANCELLED, "Cancelled"));
                    continue;
                }
                if ("exit".equals(method)) {
                    break;
                }
                // Opt-in custom command: babble/reloadClasspath (async on virtual thread with
                // $/progress notifications, BIP086-D8 / BIP086-I11)
                if ("babble/reloadClasspath".equals(method) && idObj != null) {
                    Object reqId = idObj;
                    oraclePool.execute(() -> handleReloadClasspathAsync(reqId, out));
                    continue;
                }

                // Track URI(s) on document & watched-file changes for async BabbleCoreOracle
                // enrichment
                String changedUri = extractChangedUri(method, msg);
                if (changedUri != null && host.isOracleEnabled()) {
                    host.oracle().invalidate(changedUri);
                }
                if ("workspace/didChangeWatchedFiles".equals(method) && host.isOracleEnabled()) {
                    for (String wu : extractWatchedUris(msg)) {
                        host.oracle().invalidate(wu);
                    }
                }

                String response = handleOrReportError(payload, idObj, host::handleLspMessage);
                List<String> notifications = host.drainNotifications();
                for (String n : notifications) {
                    writeLspFrame(out, n);
                }
                if (response != null) {
                    writeLspFrame(out, response);
                }

                List<String> affected = host.drainAffectedUris();
                if (host.isOracleEnabled()) {
                    Set<String> toSchedule = new java.util.LinkedHashSet<>();
                    if (changedUri != null
                            && affected.stream()
                                    .noneMatch(u -> BabbleLspHost.isSameUri(u, changedUri))) {
                        toSchedule.add(changedUri);
                    }
                    for (String au : affected) {
                        host.oracle().invalidate(au);
                        if (host.isDocumentOpen(au)) {
                            toSchedule.add(au);
                        }
                    }
                    for (String targetUri : toSchedule) {
                        scheduleOracleAnalysis(targetUri, out);
                    }
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            shutdown();
        }
    }

    /** A message as it was sent, and parsed. */
    private record Frame(String payload, Map<String, Object> message) {}

    /**
     * Queues messages while earlier ones are handled, so that {@code $/cancelRequest} can reach a
     * request before its turn. A request that already started runs to its end.
     */
    private void readFrames(InputStream rawIn, BlockingQueue<Frame> frames) {
        try {
            BufferedInputStream in = new BufferedInputStream(rawIn);
            for (String payload = readLspFrame(in); payload != null; payload = readLspFrame(in)) {
                Map<String, Object> msg = parseQuietly(payload);
                Object id = msg != null ? msg.get("id") : null;
                if ("$/cancelRequest".equals(methodOf(msg))) {
                    if (msg.get("params") instanceof Map<?, ?> p && p.get("id") != null) {
                        waiting.computeIfPresent(p.get("id"), (k, v) -> true);
                    }
                    continue;
                }
                if (id != null && methodOf(msg) != null) {
                    waiting.put(id, false);
                }
                frames.add(new Frame(payload, msg));
            }
        } catch (IOException | RuntimeException e) {
            logFailure("reading a message", e);
        } finally {
            frames.add(END);
        }
    }

    private static String methodOf(Map<String, Object> message) {
        return message != null && message.get("method") instanceof String s ? s : null;
    }

    /** Serves read-only MCP newline-delimited JSON-RPC 2.0 messages until EOF. */
    public void serveMcp(InputStream rawIn, OutputStream rawOut) throws IOException {
        BufferedReader reader =
                new BufferedReader(new InputStreamReader(rawIn, StandardCharsets.UTF_8));
        BufferedOutputStream out = new BufferedOutputStream(rawOut);
        try {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                Map<String, Object> msg = parseQuietly(trimmed);
                String response =
                        handleOrReportError(
                                trimmed,
                                msg != null ? msg.get("id") : null,
                                host::handleMcpMessage);
                if (response != null) {
                    synchronized (writeLock) {
                        out.write(response.getBytes(StandardCharsets.UTF_8));
                        out.write('\n');
                        out.flush();
                    }
                }
            }
        } finally {
            shutdown();
        }
    }

    /**
     * Runs one request, answering a failure of the server core with a JSON-RPC internal error: a
     * bug in one feature, or source nested deeper than the stack allows, must not end the session.
     */
    private static String handleOrReportError(
            String payload, Object id, UnaryOperator<String> handler) throws IOException {
        try {
            return handler.apply(payload);
        } catch (RuntimeException | StackOverflowError e) {
            logFailure("handling a request", e);
            if (id == null) {
                return null;
            }
            return errorResponse(id, INTERNAL_ERROR, "Internal error: " + e);
        }
    }

    private static String errorResponse(Object id, int code, String message) throws IOException {
        return JSON.std.asString(
                Map.of(
                        "jsonrpc",
                        "2.0",
                        "id",
                        id,
                        "error",
                        Map.of("code", code, "message", message)));
    }

    private static void logFailure(String action, Throwable e) {
        System.err.println("[babble-lsp] Error while " + action + ": " + e);
        StackTraceElement[] trace = e.getStackTrace();
        for (int i = 0; i < Math.min(trace.length, MAX_LOGGED_FRAMES); i++) {
            System.err.println("    at " + trace[i]);
        }
    }

    private void scheduleOracleAnalysis(String uri, BufferedOutputStream out) {
        int targetVersion = host.getDocumentVersion(uri);
        if (debounceMs <= 0L) {
            runOracleNow(uri, targetVersion, out);
            return;
        }
        ScheduledFuture<?> prev = pendingOracle.remove(uri);
        if (prev != null) {
            prev.cancel(false);
        }
        ScheduledFuture<?> next =
                debouncer.schedule(
                        () -> oraclePool.execute(() -> runOracleNow(uri, targetVersion, out)),
                        debounceMs,
                        TimeUnit.MILLISECONDS);
        pendingOracle.put(uri, next);
    }

    private void runOracleNow(String uri, int expectedVersion, BufferedOutputStream out) {
        if (!host.isOracleEnabled() || host.getDocumentVersion(uri) != expectedVersion) {
            return;
        }
        String diagsJson;
        try {
            diagsJson = host.oracle().analyzeDocumentJson(uri);
        } catch (RuntimeException | StackOverflowError e) {
            logFailure("analyzing " + uri, e);
            return;
        }
        if (diagsJson == null) {
            // The oracle could not analyze the document: keep the portable checker's diagnostics.
            return;
        }
        boolean merged = host.mergeOracleDiagnosticsJson(uri, expectedVersion, diagsJson);
        if (!merged) {
            return;
        }
        List<String> notes = host.drainNotifications();
        for (String n : notes) {
            try {
                writeLspFrame(out, n);
            } catch (IOException ignored) {
                // Client closed stream
            }
        }
    }

    private void handleReloadClasspathAsync(Object reqId, BufferedOutputStream out) {
        String token = "babble-reload-" + reqId;
        try {
            sendProgress(
                    out,
                    token,
                    Map.of(
                            "kind",
                            "begin",
                            "title",
                            "Babble: Reloading Maven classpath",
                            "message",
                            "Resolving project dependencies..."));
            Map<String, Object> result = host.reloadMavenClasspath(workspaceRoot);
            sendProgress(
                    out,
                    token,
                    Map.of(
                            "kind",
                            "end",
                            "message",
                            "Loaded " + result.getOrDefault("entries", 0) + " classpath entries"));
            String resp =
                    JSON.std.asString(Map.of("jsonrpc", "2.0", "id", reqId, "result", result));
            writeLspFrame(out, resp);
        } catch (IOException ignored) {
            // Client disconnected during background reload
        }
    }

    private void sendProgress(OutputStream out, String token, Map<String, Object> value)
            throws IOException {
        String note =
                JSON.std.asString(
                        Map.of(
                                "jsonrpc",
                                "2.0",
                                "method",
                                "$/progress",
                                "params",
                                Map.of("token", token, "value", value)));
        writeLspFrame(out, note);
    }

    private void shutdown() {
        debouncer.shutdownNow();
        oraclePool.shutdownNow();
    }

    private void writeLspFrame(OutputStream out, String json) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        String header = "Content-Length: " + body.length + "\r\n\r\n";
        synchronized (writeLock) {
            out.write(header.getBytes(StandardCharsets.US_ASCII));
            out.write(body);
            out.flush();
        }
    }

    /** Reads one {@code Content-Length}-framed JSON-RPC payload, or {@code null} on EOF. */
    public static String readLspFrame(InputStream in) throws IOException {
        int contentLength = -1;
        while (true) {
            String headerLine = readHeaderLine(in);
            if (headerLine == null) {
                return null;
            }
            if (headerLine.isEmpty()) {
                break;
            }
            int colon = headerLine.indexOf(':');
            if (colon > 0) {
                String name = headerLine.substring(0, colon).trim();
                if (name.equalsIgnoreCase("Content-Length")) {
                    contentLength = Integer.parseInt(headerLine.substring(colon + 1).trim());
                }
            }
        }
        if (contentLength < 0) {
            return null;
        }
        byte[] buf = in.readNBytes(contentLength);
        if (buf.length < contentLength) {
            return null;
        }
        return new String(buf, StandardCharsets.UTF_8);
    }

    private static String readHeaderLine(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(64);
        int prev = -1;
        while (true) {
            int b = in.read();
            if (b < 0) {
                return baos.size() == 0 ? null : baos.toString(StandardCharsets.US_ASCII);
            }
            if (b == '\n') {
                byte[] arr = baos.toByteArray();
                int len = arr.length;
                if (prev == '\r' && len > 0) {
                    len--;
                }
                return new String(arr, 0, len, StandardCharsets.US_ASCII);
            }
            baos.write(b);
            prev = b;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parseQuietly(String json) {
        try {
            return JSON.std.mapFrom(json);
        } catch (IOException e) {
            return null;
        }
    }

    private static String extractChangedUri(String method, Map<String, Object> msg) {
        if (method == null || msg == null) {
            return null;
        }
        if (!method.equals("textDocument/didOpen")
                && !method.equals("textDocument/didChange")
                && !method.equals("textDocument/didSave")) {
            return null;
        }
        if (msg.get("params") instanceof Map<?, ?> params
                && params.get("textDocument") instanceof Map<?, ?> td
                && td.get("uri") instanceof String uri) {
            return uri;
        }
        return null;
    }

    private static List<String> extractWatchedUris(Map<String, Object> msg) {
        if (msg == null || !(msg.get("params") instanceof Map<?, ?> params)) {
            return List.of();
        }
        if (!(params.get("changes") instanceof List<?> changes)) {
            return List.of();
        }
        List<String> out = new java.util.ArrayList<>(changes.size());
        for (Object item : changes) {
            if (item instanceof Map<?, ?> m && m.get("uri") instanceof String u) {
                out.add(u);
            }
        }
        return out;
    }
}
