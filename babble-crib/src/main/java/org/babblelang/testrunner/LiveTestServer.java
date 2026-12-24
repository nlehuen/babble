package org.babblelang.testrunner;

import com.fasterxml.jackson.jr.ob.JSON;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import org.babblelang.crib.CribMode;
import org.babblelang.testrunner.TestResultModel.FailureInfo;
import org.babblelang.testrunner.TestResultModel.FileReport;
import org.babblelang.testrunner.TestResultModel.RunSnapshot;
import org.babblelang.testrunner.TestResultModel.RunSummary;
import org.babblelang.testrunner.TestResultModel.SuiteResult;
import org.babblelang.testrunner.TestResultModel.TestCaseResult;

/**
 * Live-watch HTTP + SSE server for {@code babble -test --watch} and {@code babble-crib --watch}
 * ({@code BIP088-D8}, {@code BIP088-D9}).
 *
 * <p>Serves a self-contained, strict-CSP HTML dashboard ({@code GET /}, {@code /app.js}, {@code
 * /app.css}), polled JSON ({@code GET /api/results}, {@code /results.json}), live Server-Sent
 * Events ({@code GET /api/events}), and CSRF-guarded mutation endpoints ({@code POST /api/rerun},
 * {@code POST /api/snapshots/update}).
 */
public final class LiveTestServer implements Closeable {

    private static final String CSP_HEADER =
            "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:;"
                    + " object-src 'none'; frame-ancestors 'none'";
    private static final int MAX_BODY_BYTES = 65_536;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Pattern IPV4 = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");
    private static final Pattern BRACKETED_IPV6 = Pattern.compile("\\[[0-9a-f:.]+\\]");

    private final TestConfig baseConfig;
    private final String sessionToken;
    private final UnitTestRunner runner;
    private final DirectoryWatcher watcher;
    private final HttpServer httpServer;
    private final boolean ownsHttpServer;
    private final ExecutorService httpExecutor;
    private final ExecutorService runExecutor;
    private final ScheduledExecutorService keepaliveExecutor;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicLong activeRunSeq = new AtomicLong(0L);
    private final CopyOnWriteArrayList<SseClient> sseClients = new CopyOnWriteArrayList<>();

    private final String indexHtmlTemplate;
    private final byte[] appJsBytes;
    private final byte[] appCssBytes;

    private volatile RunSnapshot latestSnapshot;
    private final String boundHost;
    private volatile int boundPort;

    private static final class SseClient {
        final HttpExchange exchange;
        final OutputStream out;
        final AtomicBoolean open = new AtomicBoolean(true);

        SseClient(HttpExchange exchange, OutputStream out) {
            this.exchange = exchange;
            this.out = out;
        }

        synchronized boolean send(String eventName, String data) {
            if (!open.get()) {
                return false;
            }
            try {
                StringBuilder frame = new StringBuilder();
                if (eventName != null) {
                    frame.append("event: ").append(eventName).append('\n');
                }
                for (String line : data.split("\r?\n", -1)) {
                    frame.append("data: ").append(line).append('\n');
                }
                frame.append('\n');
                out.write(frame.toString().getBytes(StandardCharsets.UTF_8));
                out.flush();
                return true;
            } catch (IOException e) {
                close();
                return false;
            }
        }

        synchronized boolean sendComment(String text) {
            if (!open.get()) {
                return false;
            }
            try {
                out.write((": " + text + "\n\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
                return true;
            } catch (IOException e) {
                close();
                return false;
            }
        }

        void close() {
            if (open.compareAndSet(true, false)) {
                try {
                    out.close();
                } catch (IOException ignored) {
                    // Already closed.
                }
                try {
                    exchange.close();
                } catch (RuntimeException ignored) {
                    // Already closed.
                }
            }
        }
    }

    /** Creates a standalone live test server with its own loopback {@link HttpServer}. */
    public LiveTestServer(TestConfig config) throws IOException {
        this(config, null, config.host(), config.port());
    }

    /**
     * Creates a live test server mounted onto an existing {@code sharedServer} (e.g. {@link
     * org.babblelang.crib.CribServer}).
     */
    public LiveTestServer(TestConfig config, HttpServer sharedServer, String host, int port)
            throws IOException {
        this.baseConfig = config;
        byte[] tok = new byte[32];
        RANDOM.nextBytes(tok);
        this.sessionToken = HexFormat.of().formatHex(tok);
        this.runner = new UnitTestRunner();
        this.indexHtmlTemplate = loadResourceString("ui/index.html");
        this.appJsBytes = loadResourceBytes("ui/app.js");
        this.appCssBytes = loadResourceBytes("ui/app.css");
        this.latestSnapshot = initialSnapshot(config);

        this.runExecutor =
                Executors.newSingleThreadExecutor(r -> {
                    Thread t = new Thread(r, "babble-test-runner");
                    t.setDaemon(true);
                    return t;
                });
        this.keepaliveExecutor =
                Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread t = new Thread(r, "babble-test-sse-keepalive");
                    t.setDaemon(true);
                    return t;
                });

        if (sharedServer == null) {
            this.ownsHttpServer = true;
            this.httpExecutor =
                    Executors.newCachedThreadPool(r -> {
                        Thread t = new Thread(r, "babble-test-http");
                        t.setDaemon(true);
                        return t;
                    });
            this.httpServer = HttpServer.create(new InetSocketAddress(host, port), 0);
            this.httpServer.setExecutor(httpExecutor);
            this.boundHost = host;
            this.boundPort = this.httpServer.getAddress().getPort();
            this.httpServer.createContext("/health", this::handleHealth);
        } else {
            this.ownsHttpServer = false;
            this.httpExecutor = null;
            this.httpServer = sharedServer;
            this.boundHost = host;
            this.boundPort = sharedServer.getAddress().getPort();
        }

        mountRoutes(this.httpServer);
        this.watcher =
                new DirectoryWatcher(
                        config.rootDir(),
                        config.debounceMs(),
                        (changed, overflow) -> {
                            List<String> rels =
                                    changed.stream()
                                            .map(p ->
                                                    TestDiscovery.safeRelativize(
                                                                    config.rootDir(), p)
                                                            .toString()
                                                            .replace('\\', '/'))
                                            .toList();
                            broadcastWatcherStatus(overflow ? "overflow" : "change-detected", rels);
                            List<String> trig = new ArrayList<>();
                            trig.add(overflow ? "watch-overflow" : "watch");
                            trig.addAll(rels);
                            triggerRun(trig, changed, null, config);
                        });
    }

    private void mountRoutes(HttpServer server) {
        server.createContext("/api/results", this::handleResults);
        server.createContext("/results.json", this::handleResults);
        server.createContext("/api/events", this::handleEvents);
        server.createContext("/api/rerun", this::handleRerun);
        server.createContext("/api/snapshots/update", this::handleSnapshotUpdate);
        server.createContext("/app.js", this::handleAppJs);
        server.createContext("/app.css", this::handleAppCss);
        server.createContext("/", this::handleRoot);
    }

    public void start() {
        if (ownsHttpServer) {
            httpServer.start();
            this.boundPort = httpServer.getAddress().getPort();
        }
        watcher.start();
        var _ =
                keepaliveExecutor.scheduleAtFixedRate(
                        this::sendKeepalives, 15, 15, TimeUnit.SECONDS);
        triggerRun(List.of("startup"), Set.of(), null, baseConfig);
    }

    public String host() {
        return boundHost;
    }

    public int port() {
        return ownsHttpServer ? httpServer.getAddress().getPort() : boundPort;
    }

    public String sessionToken() {
        return sessionToken;
    }

    public RunSnapshot latestSnapshot() {
        return latestSnapshot;
    }

    public int watchedDirectoryCount() {
        return watcher.watchedDirectoryCount();
    }

    public Path watchedDir() {
        return baseConfig.rootDir();
    }

    /** Triggers a new asynchronous test run, cancelling any currently executing run. */
    public long triggerRun(
            List<String> triggeredBy, Set<Path> changedFiles, Set<Path> onlyFiles, TestConfig cfg) {
        long seq = activeRunSeq.incrementAndGet();
        runExecutor.execute(() -> {
            if (closed.get() || activeRunSeq.get() != seq) {
                return;
            }
            try {
                UnitTestRunner.RunListener listener =
                        new UnitTestRunner.RunListener() {
                            @Override
                            public void onRunStarted(
                                    long runId, List<String> trig, List<String> orderedFiles) {
                                Map<String, Object> ev = new LinkedHashMap<>();
                                ev.put("runId", runId);
                                ev.put("state", "running");
                                ev.put("triggeredBy", trig);
                                ev.put("totalFiles", orderedFiles.size());
                                ev.put("files", orderedFiles);
                                broadcast("run-started", toJsonQuiet(ev));
                            }

                            @Override
                            public void onFileStarted(long runId, String relPath, String priority) {
                                Map<String, Object> ev = new LinkedHashMap<>();
                                ev.put("runId", runId);
                                ev.put("path", relPath);
                                ev.put("priority", priority);
                                broadcast("file-started", toJsonQuiet(ev));
                            }

                            @Override
                            public void onFileFinished(long runId, FileReport report) {
                                Map<String, Object> ev = new LinkedHashMap<>();
                                ev.put("runId", runId);
                                ev.put("file", TestResultModel.fileToMap(report));
                                broadcast("file-finished", toJsonQuiet(ev));
                            }

                            @Override
                            public void onRunFinished(long runId, RunSnapshot snapshot) {
                                latestSnapshot = snapshot;
                                broadcast("run-finished", TestResultModel.toJson(snapshot));
                            }
                        };
                runner.run(
                        cfg,
                        triggeredBy,
                        changedFiles,
                        onlyFiles,
                        listener,
                        () -> closed.get() || activeRunSeq.get() != seq);
            } catch (Throwable t) {
                Map<String, Object> err = new LinkedHashMap<>();
                err.put("error", t.getMessage() != null ? t.getMessage() : t.toString());
                broadcast("watcher-status", toJsonQuiet(err));
            }
        });
        return seq;
    }

    // ------------------------------------------------------------------ HTTP Handlers

    private void handleRoot(HttpExchange exchange) throws IOException {
        try {
            if (refuseInvalidHost(exchange)) {
                return;
            }
            String path = exchange.getRequestURI().getPath();
            if (!"/".equals(path) && !"/index.html".equals(path)) {
                sendJsonError(exchange, 404, "Not found: " + path);
                return;
            }
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendJsonError(exchange, 405, "Method not allowed: expected GET");
                return;
            }
            String html = indexHtmlTemplate.replace("__BABBLE_TEST_TOKEN__", sessionToken);
            applySecurityHeaders(exchange);
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            sendBytes(
                    exchange,
                    200,
                    "text/html; charset=utf-8",
                    html.getBytes(StandardCharsets.UTF_8));
        } finally {
            exchange.close();
        }
    }

    private void handleAppJs(HttpExchange exchange) throws IOException {
        try {
            if (refuseInvalidHost(exchange)) {
                return;
            }
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendJsonError(exchange, 405, "Method not allowed: expected GET");
                return;
            }
            applySecurityHeaders(exchange);
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            sendBytes(exchange, 200, "application/javascript; charset=utf-8", appJsBytes);
        } finally {
            exchange.close();
        }
    }

    private void handleAppCss(HttpExchange exchange) throws IOException {
        try {
            if (refuseInvalidHost(exchange)) {
                return;
            }
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendJsonError(exchange, 405, "Method not allowed: expected GET");
                return;
            }
            applySecurityHeaders(exchange);
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            sendBytes(exchange, 200, "text/css; charset=utf-8", appCssBytes);
        } finally {
            exchange.close();
        }
    }

    private void handleResults(HttpExchange exchange) throws IOException {
        try {
            if (refuseInvalidHost(exchange)) {
                return;
            }
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendJsonError(exchange, 405, "Method not allowed: expected GET");
                return;
            }
            applySecurityHeaders(exchange);
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            String json = TestResultModel.toJson(latestSnapshot);
            sendBytes(
                    exchange,
                    200,
                    "application/json; charset=utf-8",
                    json.getBytes(StandardCharsets.UTF_8));
        } finally {
            exchange.close();
        }
    }

    private void handleEvents(HttpExchange exchange) {
        try {
            if (refuseInvalidHost(exchange)) {
                exchange.close();
                return;
            }
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendJsonError(exchange, 405, "Method not allowed: expected GET");
                exchange.close();
                return;
            }
            applySecurityHeaders(exchange);
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
            exchange.getResponseHeaders().set("Cache-Control", "no-cache");
            exchange.getResponseHeaders().set("Connection", "keep-alive");
            exchange.sendResponseHeaders(200, 0);
            SseClient client = new SseClient(exchange, exchange.getResponseBody());
            sseClients.add(client);
            if (!client.send("snapshot", TestResultModel.toJson(latestSnapshot))) {
                sseClients.remove(client);
            }
        } catch (IOException e) {
            exchange.close();
        }
    }

    private void handleRerun(HttpExchange exchange) throws IOException {
        try {
            if (refuseInvalidHost(exchange) || refuseCsrfMutation(exchange)) {
                return;
            }
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendJsonError(exchange, 405, "Method not allowed: expected POST");
                return;
            }
            String body = readBodyCapped(exchange.getRequestBody(), MAX_BODY_BYTES);
            String scope = "all";
            String filter = baseConfig.filter();
            boolean affectedOnly = baseConfig.affectedOnly();
            if (!body.isBlank()) {
                try {
                    Map<String, Object> req = JSON.std.mapFrom(body);
                    if (req.get("scope") instanceof String s && !s.isBlank()) {
                        scope = s.trim().toLowerCase(Locale.ROOT);
                    }
                    if (req.get("filter") instanceof String f) {
                        filter = f;
                    }
                    if (req.get("affectedOnly") instanceof Boolean b) {
                        affectedOnly = b;
                    }
                } catch (IOException e) {
                    sendJsonError(exchange, 400, "Invalid JSON payload: " + e.getMessage());
                    return;
                }
            }

            Set<Path> onlyFiles = null;
            if ("failed".equals(scope)) {
                onlyFiles = UnitTestRunner.failedFiles(latestSnapshot, baseConfig.rootDir());
                if (onlyFiles.isEmpty()) {
                    sendJson(
                            exchange,
                            200,
                            Map.of("ok", true, "queued", false, "reason", "no failed files"));
                    return;
                }
            }

            TestConfig cfg = withOverrides(baseConfig, filter, affectedOnly, false);
            long seq = triggerRun(List.of("manual:" + scope), Set.of(), onlyFiles, cfg);
            sendJson(exchange, 202, Map.of("ok", true, "queued", true, "runSeq", seq));
        } finally {
            exchange.close();
        }
    }

    private void handleSnapshotUpdate(HttpExchange exchange) throws IOException {
        try {
            if (refuseInvalidHost(exchange) || refuseCsrfMutation(exchange)) {
                return;
            }
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendJsonError(exchange, 405, "Method not allowed: expected POST");
                return;
            }
            String body = readBodyCapped(exchange.getRequestBody(), MAX_BODY_BYTES);
            Map<String, Object> req;
            try {
                req = JSON.std.mapFrom(body);
            } catch (IOException e) {
                sendJsonError(exchange, 400, "Invalid JSON payload: " + e.getMessage());
                return;
            }
            String snapshotPathStr = req.get("snapshotPath") instanceof String s ? s.trim() : "";
            String testFileStr = req.get("testFile") instanceof String s ? s.trim() : "";
            if (snapshotPathStr.isEmpty()) {
                sendJsonError(exchange, 400, "Missing required field: snapshotPath");
                return;
            }

            String matchedTestFile = findMatchingSnapshotTestFile(snapshotPathStr, testFileStr);
            if (matchedTestFile == null) {
                sendJsonError(
                        exchange,
                        403,
                        "Snapshot path does not match any recorded snapshot failure in the"
                                + " latest run");
                return;
            }

            Path targetPath = Path.of(snapshotPathStr).toAbsolutePath().normalize();
            if (!isConfinedSnapshotPath(baseConfig.rootDir(), targetPath)) {
                sendJsonError(
                        exchange,
                        403,
                        "Refused snapshot update outside confined <rootDir>/**/__snapshots__/**");
                return;
            }

            Path testFile =
                    baseConfig.rootDir().resolve(matchedTestFile).toAbsolutePath().normalize();
            if (!Files.isRegularFile(testFile)) {
                sendJsonError(exchange, 404, "Owning test file not found: " + matchedTestFile);
                return;
            }

            TestConfig updateCfg = withOverrides(baseConfig, "", false, true);
            long seq =
                    triggerRun(
                            List.of("snapshot-update", matchedTestFile),
                            Set.of(),
                            Set.of(testFile),
                            updateCfg);
            sendJson(
                    exchange,
                    202,
                    Map.of(
                            "ok",
                            true,
                            "updated",
                            true,
                            "testFile",
                            matchedTestFile,
                            "runSeq",
                            seq));
        } finally {
            exchange.close();
        }
    }

    private void handleHealth(HttpExchange exchange) throws IOException {
        try {
            if (refuseInvalidHost(exchange)) {
                return;
            }
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendJsonError(exchange, 405, "Method not allowed: expected GET");
                return;
            }
            Map<String, Object> json = new LinkedHashMap<>();
            json.put("status", "ok");
            json.put("host", host());
            json.put("port", port());
            json.put("watchedDir", baseConfig.rootDir().toString());
            json.put("watchedDirs", watcher.watchedDirectoryCount());
            json.put("runId", latestSnapshot.runId());
            json.put("state", latestSnapshot.state());
            sendJson(exchange, 200, json);
        } finally {
            exchange.close();
        }
    }

    // ------------------------------------------------------------------ Security helpers

    /** Package-visible for security unit tests. */
    static boolean isConfinedSnapshotPath(Path rootDir, Path candidate) {
        try {
            Path realRoot = rootDir.toAbsolutePath().normalize().toRealPath();
            Path normCand = candidate.toAbsolutePath().normalize();
            Path realParent = normCand.getParent();
            while (realParent != null && !Files.exists(realParent)) {
                realParent = realParent.getParent();
            }
            if (realParent == null) {
                return false;
            }
            Path resolvedAnchor = realParent.toRealPath();
            if (!resolvedAnchor.startsWith(realRoot) || !normCand.startsWith(realRoot)) {
                return false;
            }
            if (Files.exists(normCand)) {
                Path realCand = normCand.toRealPath();
                if (!realCand.startsWith(realRoot)) {
                    return false;
                }
            }
            Path rel = realRoot.relativize(normCand);
            for (int i = 0; i < rel.getNameCount() - 1; i++) {
                if ("__snapshots__".equals(rel.getName(i).toString())) {
                    return true;
                }
            }
            return false;
        } catch (IOException e) {
            return false;
        }
    }

    private String findMatchingSnapshotTestFile(String snapshotPathStr, String preferredTestFile) {
        RunSnapshot snap = latestSnapshot;
        Path want = Path.of(snapshotPathStr).toAbsolutePath().normalize();
        for (FileReport f : snap.files()) {
            if (!preferredTestFile.isEmpty() && !preferredTestFile.equals(f.path())) {
                continue;
            }
            for (SuiteResult s : f.suites()) {
                for (TestCaseResult tc : s.tests()) {
                    for (FailureInfo fi : tc.failures()) {
                        if ("SNAPSHOT_MISMATCH".equals(fi.kind())
                                && fi.snapshotPath() != null
                                && !fi.snapshotPath().isBlank()) {
                            Path recorded = Path.of(fi.snapshotPath()).toAbsolutePath().normalize();
                            if (recorded.equals(want)) {
                                return f.path();
                            }
                        }
                    }
                }
            }
        }
        return null;
    }

    private boolean refuseInvalidHost(HttpExchange exchange) throws IOException {
        String problem =
                hostRejection(exchange.getRequestHeaders().getFirst("Host"), boundHost, port());
        if (problem != null) {
            sendJsonError(exchange, 403, problem);
            return true;
        }
        return false;
    }

    private boolean refuseCsrfMutation(HttpExchange exchange) throws IOException {
        String fetchSite = exchange.getRequestHeaders().getFirst("Sec-Fetch-Site");
        if (fetchSite != null) {
            String fs = fetchSite.trim().toLowerCase(Locale.ROOT);
            if (!"same-origin".equals(fs) && !"none".equals(fs)) {
                sendJsonError(
                        exchange,
                        403,
                        "Cross-origin mutation refused (Sec-Fetch-Site: " + fetchSite + ")");
                return true;
            }
        }
        String presented = exchange.getRequestHeaders().getFirst("X-Babble-Test-Token");
        if (presented == null
                || !MessageDigest.isEqual(
                        presented.trim().getBytes(StandardCharsets.UTF_8),
                        sessionToken.getBytes(StandardCharsets.UTF_8))) {
            sendJsonError(exchange, 403, "Missing or invalid X-Babble-Test-Token header");
            return true;
        }
        return false;
    }

    static String hostRejection(String host, String boundHost, int port) {
        if (host == null || host.isBlank()) {
            return "Missing Host header";
        }
        String value = host.trim();
        String name;
        String portPart;
        if (value.startsWith("[")) {
            int close = value.indexOf(']');
            if (close < 0) {
                return "Malformed Host header: " + value;
            }
            name = value.substring(0, close + 1);
            portPart = value.substring(close + 1);
        } else {
            int colon = value.lastIndexOf(':');
            name = colon >= 0 ? value.substring(0, colon) : value;
            portPart = colon >= 0 ? value.substring(colon) : "";
        }
        int named = 80;
        if (!portPart.isEmpty()) {
            try {
                named = portPart.startsWith(":") ? Integer.parseInt(portPart.substring(1)) : -1;
            } catch (NumberFormatException e) {
                named = -1;
            }
            if (named < 0) {
                return "Malformed Host header: " + value;
            }
        }
        if (named != port) {
            return "Host header " + value + " doesn't name this server's port " + port;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        String bound = boundHost.trim().toLowerCase(Locale.ROOT);
        if (lower.equals("localhost")
                || IPV4.matcher(lower).matches()
                || BRACKETED_IPV6.matcher(lower).matches()
                || lower.equals(bound)
                || ("[" + bound + "]").equals(lower)) {
            return null;
        }
        return "Host header " + value + " is refused";
    }

    private static void applySecurityHeaders(HttpExchange exchange) {
        exchange.getResponseHeaders().set("Content-Security-Policy", CSP_HEADER);
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.getResponseHeaders().set("Referrer-Policy", "no-referrer");
    }

    // ------------------------------------------------------------------ SSE Broadcast

    private void broadcast(String eventName, String data) {
        List<SseClient> dead = null;
        for (SseClient c : sseClients) {
            if (!c.send(eventName, data)) {
                if (dead == null) {
                    dead = new ArrayList<>();
                }
                dead.add(c);
            }
        }
        if (dead != null) {
            sseClients.removeAll(dead);
        }
    }

    private void broadcastWatcherStatus(String status, List<String> changed) {
        Map<String, Object> ev = new LinkedHashMap<>();
        ev.put("status", status);
        ev.put("changedFiles", changed);
        ev.put("watchedDirs", watcher.watchedDirectoryCount());
        broadcast("watcher-status", toJsonQuiet(ev));
    }

    private void sendKeepalives() {
        List<SseClient> dead = null;
        for (SseClient c : sseClients) {
            if (!c.sendComment("keepalive")) {
                if (dead == null) {
                    dead = new ArrayList<>();
                }
                dead.add(c);
            }
        }
        if (dead != null) {
            sseClients.removeAll(dead);
        }
    }

    // ------------------------------------------------------------------ Utilities

    private static TestConfig withOverrides(
            TestConfig base, String filter, boolean affectedOnly, boolean updateSnapshots) {
        return new TestConfig(
                base.rootDir(),
                base.targetPaths(),
                base.searchPaths(),
                base.includes(),
                base.excludes(),
                base.modes(),
                base.parity(),
                filter,
                base.tag(),
                base.excludeTag(),
                base.seed(),
                updateSnapshots,
                base.ci(),
                base.coverage(),
                base.workers(),
                base.timeoutMs(),
                base.format(),
                base.reportJson(),
                base.reportJunitDir(),
                base.watch(),
                affectedOnly,
                base.debounceMs(),
                base.host(),
                base.port(),
                base.openBrowser());
    }

    private static RunSnapshot initialSnapshot(TestConfig cfg) {
        String now = Instant.now().toString();
        return new RunSnapshot(
                TestResultModel.SCHEMA_VERSION,
                0L,
                "running",
                cfg.rootDir().toString(),
                cfg.modes().stream().map(CribMode::label).toList(),
                cfg.parity(),
                cfg.affectedOnly(),
                List.of("startup"),
                now,
                now,
                0L,
                new RunSummary(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
                List.of(),
                List.of(),
                null);
    }

    private static String loadResourceString(String rel) throws IOException {
        return new String(loadResourceBytes(rel), StandardCharsets.UTF_8);
    }

    private static byte[] loadResourceBytes(String rel) throws IOException {
        String path = "/org/babblelang/testrunner/" + rel;
        try (InputStream is = LiveTestServer.class.getResourceAsStream(path)) {
            if (is == null) {
                throw new IOException("Missing UI resource: " + path);
            }
            return is.readAllBytes();
        }
    }

    private static String readBodyCapped(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(256);
        byte[] buf = new byte[1024];
        int total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > maxBytes) {
                throw new IOException("Request body too large");
            }
            out.write(buf, 0, n);
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    private static void sendJson(HttpExchange exchange, int status, Map<String, Object> body)
            throws IOException {
        applySecurityHeaders(exchange);
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        byte[] bytes = toJsonQuiet(body).getBytes(StandardCharsets.UTF_8);
        sendBytes(exchange, status, "application/json; charset=utf-8", bytes);
    }

    private static void sendJsonError(HttpExchange exchange, int status, String message)
            throws IOException {
        sendJson(exchange, status, Map.of("ok", false, "error", message));
    }

    private static void sendBytes(
            HttpExchange exchange, int status, String contentType, byte[] bytes)
            throws IOException {
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static String toJsonQuiet(Map<String, Object> map) {
        try {
            return JSON.std.asString(map);
        } catch (IOException e) {
            return "{\"error\":\"json encoding failed\"}";
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        watcher.close();
        keepaliveExecutor.shutdownNow();
        runExecutor.shutdownNow();
        for (SseClient c : sseClients) {
            c.close();
        }
        sseClients.clear();
        if (ownsHttpServer) {
            httpServer.stop(0);
            if (httpExecutor != null) {
                httpExecutor.shutdownNow();
            }
        }
        runner.close();
    }
}
