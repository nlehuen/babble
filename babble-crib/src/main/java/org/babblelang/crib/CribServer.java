package org.babblelang.crib;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import org.babblelang.testrunner.LiveTestServer;
import org.babblelang.testrunner.TestConfig;

/**
 * Lightweight loopback HTTP server serving {@code POST /crib?<options>}, {@code GET /health}, and
 * {@code POST /recycle} over JDK's built-in {@code jdk.httpserver} ({@code BIP041-D1}–{@code D5}).
 *
 * <p>A trial runs arbitrary code, so the server refuses what a web page could send it ({@code
 * BIP041-D5}): any request carrying an {@code Origin} header (browsers send one with every {@code
 * POST}) or a cross-site {@code Sec-Fetch-Site}, and any request whose {@code Host} header names
 * neither {@code localhost}, an IP address, nor the bound host, with the server's port (which
 * defeats DNS rebinding).
 */
public final class CribServer implements Closeable {

    private final CribConfig config;
    private final CribWorkerPool pool;
    private final HttpServer httpServer;
    private final ExecutorService httpExecutor;
    private final Semaphore pendingPermits;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final CribProbeResolver probeResolver = new CribProbeResolver();
    private final CribProbeBaseline probeBaseline;
    private final LiveTestServer liveTestServer;

    public CribServer(CribConfig config) throws IOException {
        this.config = config;
        this.pool = new CribWorkerPool(config);
        this.probeBaseline = new CribProbeBaseline(config, pool);
        this.pendingPermits = new Semaphore(config.maxPendingRequests(), true);
        int threads = Math.max(4, config.workers() * 2 + 2);
        this.httpExecutor =
                Executors.newFixedThreadPool(
                        threads,
                        r -> {
                            Thread t = new Thread(r, "crib-http");
                            t.setDaemon(true);
                            return t;
                        });
        try {
            this.httpServer =
                    HttpServer.create(new InetSocketAddress(config.host(), config.port()), 0);
            this.httpServer.setExecutor(httpExecutor);
            this.httpServer.createContext("/crib", this::handleCrib);
            this.httpServer.createContext("/health", this::handleHealth);
            this.httpServer.createContext("/recycle", this::handleRecycle);
            if (config.watchDir() != null) {
                TestConfig testCfg = TestConfig.loadDefaults(config.watchDir()).build();
                this.liveTestServer =
                        new LiveTestServer(
                                testCfg,
                                this.httpServer,
                                config.host(),
                                this.httpServer.getAddress().getPort());
            } else {
                this.liveTestServer = null;
            }
        } catch (IOException e) {
            pool.close();
            httpExecutor.shutdownNow();
            throw e;
        }
    }

    public void start() {
        httpServer.start();
        if (liveTestServer != null) {
            liveTestServer.start();
        }
    }

    public LiveTestServer liveTestServer() {
        return liveTestServer;
    }

    public String host() {
        return config.host();
    }

    public int port() {
        return httpServer.getAddress().getPort();
    }

    public CribWorkerPool pool() {
        return pool;
    }

    public boolean isWasmAvailable() {
        return pool.isWasmAvailable();
    }

    public boolean isProbesAvailable() {
        return pool.isProbesAvailable();
    }

    // ------------------------------------------------------------------ Request guard

    private static final Pattern IPV4 = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");
    private static final Pattern BRACKETED_IPV6 = Pattern.compile("\\[[0-9a-f:.]+\\]");

    /**
     * Answers {@code 403} and returns {@code true} when {@code exchange} may come from a web page:
     * it carries an {@code Origin} header or a cross-site {@code Sec-Fetch-Site}, or its {@code
     * Host} header fails {@link #hostRejection}.
     */
    private boolean refuseUntrusted(HttpExchange exchange) throws IOException {
        String origin = exchange.getRequestHeaders().getFirst("Origin");
        if (origin != null) {
            sendError(
                    exchange,
                    403,
                    "Requests from web pages are refused (Origin: " + origin + ")",
                    false);
            return true;
        }
        String fetchSite = exchange.getRequestHeaders().getFirst("Sec-Fetch-Site");
        if (fetchSite != null && !"none".equalsIgnoreCase(fetchSite.trim())) {
            sendError(
                    exchange,
                    403,
                    "Requests from web pages are refused (Sec-Fetch-Site: " + fetchSite + ")",
                    false);
            return true;
        }
        String hostProblem =
                hostRejection(exchange.getRequestHeaders().getFirst("Host"), config.host(), port());
        if (hostProblem != null) {
            sendError(exchange, 403, hostProblem, false);
            return true;
        }
        return false;
    }

    /**
     * Why a request with this {@code Host} header is refused, or {@code null}: it must name {@code
     * localhost}, an IP address, or {@code boundHost}, and {@code port}. A DNS name that a web page
     * rebinds to the loopback address fails it.
     */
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
        return "Host header "
                + value
                + " is refused: only localhost, an IP address, or the bound host "
                + boundHost
                + " are accepted";
    }

    // ------------------------------------------------------------------ Handlers

    private void handleHealth(HttpExchange exchange) throws IOException {
        try {
            if (refuseUntrusted(exchange)) {
                return;
            }
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendError(exchange, 405, "Method not allowed: expected GET", false);
                return;
            }
            CribWorkerPool.HealthStats stats = pool.health();
            Map<String, Object> workers = new LinkedHashMap<>();
            workers.put("configured", stats.configuredWorkers());
            workers.put("idle", stats.idleWorkers());
            workers.put("busy", stats.busyWorkers());
            workers.put("respawning", stats.respawningWorkers());
            workers.put("lastSpawnError", stats.lastSpawnError());
            Map<String, Object> json = new LinkedHashMap<>();
            json.put("status", stats.degraded() ? "degraded" : "ok");
            json.put("host", config.host());
            json.put("port", port());
            json.put("workers", workers);
            json.put("wasmAvailable", stats.wasmAvailable());
            json.put("asmVerifyAvailable", stats.asmVerifyAvailable());
            json.put("probesAvailable", stats.probesAvailable());
            json.put("root", config.root().toString());
            json.put("baselineCacheEntries", probeBaseline.cacheSize());
            json.put("trialsServed", stats.trialsServed());
            json.put("workersRecycled", stats.workersRecycled());
            json.put("uptimeMs", stats.uptimeMs());
            if (liveTestServer != null) {
                json.put("watchedDir", liveTestServer.watchedDir().toString());
                json.put("watchedDirs", liveTestServer.watchedDirectoryCount());
                json.put("runId", liveTestServer.latestSnapshot().runId());
                json.put("watchState", liveTestServer.latestSnapshot().state());
            }
            sendBody(exchange, 200, "application/json; charset=utf-8", CribProtocol.toJson(json));
        } finally {
            exchange.close();
        }
    }

    private void handleRecycle(HttpExchange exchange) throws IOException {
        try {
            if (refuseUntrusted(exchange)) {
                return;
            }
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendError(exchange, 405, "Method not allowed: expected POST", false);
                return;
            }
            if (closed.get()) {
                sendError(exchange, 503, "Server is shutting down", false);
                return;
            }
            probeBaseline.clear();
            int recycled = pool.recycleAll();
            sendBody(
                    exchange,
                    200,
                    "application/json; charset=utf-8",
                    CribProtocol.toJson(Map.of("ok", true, "recycled", recycled)));
        } catch (IOException e) {
            sendError(exchange, 500, "Recycle failed: " + e.getMessage(), false);
        } finally {
            exchange.close();
        }
    }

    private void handleCrib(HttpExchange exchange) {
        boolean textFormat = false;
        try {
            if (refuseUntrusted(exchange)) {
                return;
            }
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                sendError(exchange, 405, "Method not allowed: expected POST", false);
                return;
            }
            if (closed.get()) {
                sendError(exchange, 503, "Server is shutting down", false);
                return;
            }

            ParsedQuery query;
            try {
                query = parseQuery(exchange.getRequestURI().getRawQuery());
                textFormat = query.textFormat();
            } catch (IllegalArgumentException e) {
                sendError(exchange, 400, e.getMessage(), textFormat);
                return;
            }

            if (query.modes().stream().anyMatch(CribMode::isWasm) && !pool.isWasmAvailable()) {
                sendError(
                        exchange,
                        400,
                        "Wasm execution is unavailable (disabled via --no-wasm or Node.js not found)",
                        textFormat);
                return;
            }

            List<CribProbeResolver.ResolvedProbe> probes = List.of();
            CribProbeBaseline.FileMatch baselineMatch = null;
            if (query.probeBaseline() != null && query.probes().isEmpty()) {
                sendError(
                        exchange,
                        400,
                        "probeBaseline requires at least one probe= parameter",
                        textFormat);
                return;
            }
            if (!query.probes().isEmpty()) {
                if (!pool.isProbesAvailable()) {
                    sendError(
                            exchange,
                            400,
                            "Coverage probes are unavailable (disabled via --no-probes, or the"
                                    + " runtime lacks jdk.jdi / jdk.jdwp.agent)",
                            textFormat);
                    return;
                }
                if (query.probes().size() > config.maxProbes()) {
                    sendError(
                            exchange,
                            400,
                            "Too many probes: "
                                    + query.probes().size()
                                    + " (--max-probes is "
                                    + config.maxProbes()
                                    + ")",
                            textFormat);
                    return;
                }
                try {
                    probes = probeResolver.resolveAll(query.probes());
                    if (query.probeBaseline() != null) {
                        baselineMatch = probeBaseline.matchFiles(query.probeBaseline());
                    }
                } catch (IllegalArgumentException e) {
                    sendError(exchange, 400, e.getMessage(), textFormat);
                    return;
                }
            }

            String payload;
            try {
                payload = readBodyCapped(exchange.getRequestBody(), config.maxBodyBytes());
            } catch (PayloadTooLargeException e) {
                sendError(exchange, 413, e.getMessage(), textFormat);
                return;
            }
            if (payload.isBlank()) {
                sendError(
                        exchange,
                        400,
                        "Request body must contain a .batest.md payload",
                        textFormat);
                return;
            }

            if (!pendingPermits.tryAcquire()) {
                sendError(exchange, 503, "Server busy: request queue saturated", textFormat);
                return;
            }
            try {
                if (closed.get()) {
                    sendError(exchange, 503, "Server is shutting down", textFormat);
                    return;
                }
                CribProtocol.TrialRequest req =
                        new CribProtocol.TrialRequest(
                                payload,
                                query.sourceName(),
                                query.modes(),
                                query.verify(),
                                query.parity(),
                                query.strict(),
                                query.checkIr(),
                                query.timeoutMs(),
                                query.filter(),
                                query.fresh(),
                                query.forcePortable());
                CribProtocol.TrialResponse resp =
                        probes.isEmpty()
                                ? pool.evaluate(req)
                                : evaluateProbed(
                                        req,
                                        probes,
                                        query.confirmFresh(),
                                        query.probeBaseline(),
                                        baselineMatch);
                int status = resp.parseError() != null ? 400 : 200;
                if (textFormat) {
                    sendBody(
                            exchange,
                            status,
                            "text/plain; charset=utf-8",
                            CribProtocol.formatText(resp));
                } else {
                    sendBody(
                            exchange,
                            status,
                            "application/json; charset=utf-8",
                            CribProtocol.encodeResponse(resp));
                }
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                sendError(exchange, 503, "Request interrupted", textFormat);
            } catch (IllegalStateException ise) {
                sendError(exchange, 503, ise.getMessage(), textFormat);
            } finally {
                pendingPermits.release();
            }
        } catch (IOException e) {
            try {
                sendError(exchange, 500, "Internal server error: " + e.getMessage(), textFormat);
            } catch (IOException ignored) {
                // Client may have disconnected.
            }
        } finally {
            exchange.close();
        }
    }

    /**
     * Runs a probed trial (measuring or reading a cached suite baseline first when {@code
     * probeBaseline} is supplied) and credits its probes; with {@code probeConfirm=fresh}, a
     * request whose probes aren't all fully credited or already covered runs again on a fresh
     * worker ({@code BIP041-D15}, {@code BIP041-I6}).
     */
    private CribProtocol.TrialResponse evaluateProbed(
            CribProtocol.TrialRequest req,
            List<CribProbeResolver.ResolvedProbe> probes,
            boolean confirmFresh,
            String rawBaselineGlob,
            CribProbeBaseline.FileMatch baselineMatch)
            throws IOException, InterruptedException {
        CribProbeBaseline.BaselineSnapshot baseline = null;
        if (baselineMatch != null) {
            baseline =
                    probeBaseline.measure(
                            rawBaselineGlob,
                            baselineMatch,
                            probes,
                            req.verify(),
                            req.timeoutMs(),
                            req.forcePortable());
        }
        CribWorkerPool.ProbedOutcome outcome = pool.evaluateProbed(req, probes);
        CribProtocol.TrialResponse resp = outcome.response();
        if (resp.parseError() != null) {
            return resp;
        }
        CribDebugSession.ProbeRun run = outcome.run();
        CribProtocol.ProbeReport report =
                CribProbeReport.build(probes, outcome, run, baseline, false);
        boolean complete =
                report.probes().stream().allMatch(r -> r.fullyCredited() || r.baselineReached());
        if (confirmFresh && !complete) {
            CribProtocol.TrialRequest freshReq =
                    new CribProtocol.TrialRequest(
                            req.batestContent(),
                            req.sourceName(),
                            req.modes(),
                            req.verify(),
                            req.parity(),
                            req.strict(),
                            req.checkIr(),
                            req.timeoutMs(),
                            req.filter(),
                            true,
                            req.forcePortable());
            CribWorkerPool.ProbedOutcome again = pool.evaluateProbed(freshReq, probes);
            report =
                    CribProbeReport.build(
                            probes,
                            outcome,
                            CribProbeReport.merge(run, again.run()),
                            baseline,
                            true);
        }
        return resp.withProbes(report);
    }

    // ------------------------------------------------------------------ Query & body parsing

    private record ParsedQuery(
            List<CribMode> modes,
            boolean verify,
            boolean parity,
            boolean strict,
            boolean checkIr,
            long timeoutMs,
            String filter,
            boolean fresh,
            boolean forcePortable,
            boolean textFormat,
            String sourceName,
            List<String> probes,
            boolean confirmFresh,
            String probeBaseline) {}

    private ParsedQuery parseQuery(String rawQuery) {
        String modesRaw = null;
        boolean verify = true;
        boolean parity = true;
        boolean strict = false;
        boolean checkIr = true;
        long timeoutMs = config.defaultTimeoutMs();
        String filter = "";
        boolean fresh = false;
        boolean forcePortable = false;
        boolean textFormat = false;
        String sourceName = "crib.batest.md";
        List<String> probes = new ArrayList<>();
        boolean confirmFresh = false;
        String baselineGlob = null;

        if (rawQuery != null && !rawQuery.isBlank()) {
            for (String pair : rawQuery.split("&")) {
                if (pair.isEmpty()) {
                    continue;
                }
                int eq = pair.indexOf('=');
                String key = decodeUrl(eq >= 0 ? pair.substring(0, eq) : pair).trim();
                String val = eq >= 0 ? decodeUrl(pair.substring(eq + 1)).trim() : null;

                if (val == null) {
                    // Support bare mode shorthands like POST /crib?O1 or POST /crib?interpret,O2
                    modesRaw = modesRaw == null ? key : modesRaw + "," + key;
                    continue;
                }

                switch (key.toLowerCase(Locale.ROOT)) {
                    case "modes", "mode" ->
                            modesRaw = modesRaw == null ? val : modesRaw + "," + val;
                    case "verify" -> verify = parseBooleanStrict("verify", val);
                    case "parity" -> parity = parseBooleanStrict("parity", val);
                    case "strict" -> strict = parseBooleanStrict("strict", val);
                    case "ir" -> checkIr = parseBooleanStrict("ir", val);
                    case "fresh" -> fresh = parseBooleanStrict("fresh", val);
                    case "forceportable", "portable" ->
                            forcePortable = parseBooleanStrict(key, val);
                    case "timeout" -> {
                        long parsed;
                        try {
                            parsed = Long.parseLong(val);
                        } catch (NumberFormatException e) {
                            throw new IllegalArgumentException("Invalid timeout: '" + val + "'");
                        }
                        if (parsed <= 0) {
                            throw new IllegalArgumentException("timeout must be > 0 ms: " + parsed);
                        }
                        timeoutMs = Math.max(50L, Math.min(config.maxTimeoutMs(), parsed));
                    }
                    case "filter" -> filter = val;
                    case "probe" -> {
                        for (String location : val.split(",")) {
                            if (!location.isBlank()) {
                                probes.add(location.trim());
                            }
                        }
                    }
                    case "probeconfirm" -> {
                        String how = val.toLowerCase(Locale.ROOT);
                        if ("fresh".equals(how)) {
                            confirmFresh = true;
                        } else if ("none".equals(how)) {
                            confirmFresh = false;
                        } else {
                            throw new IllegalArgumentException(
                                    "Unknown probeConfirm: '" + val + "' (expected fresh or none)");
                        }
                    }
                    case "probebaseline" -> {
                        if (val.isBlank()) {
                            throw new IllegalArgumentException("probeBaseline must not be blank");
                        }
                        if (baselineGlob != null) {
                            throw new IllegalArgumentException(
                                    "Duplicate probeBaseline parameter (use a single glob such as"
                                            + " babble-tests/src/test/batest/{a,b}/**)");
                        }
                        baselineGlob = val;
                    }
                    case "name" -> {
                        if (!val.isBlank()) {
                            sourceName = val;
                        }
                    }
                    case "format" -> {
                        String fmt = val.toLowerCase(Locale.ROOT);
                        if ("json".equals(fmt)) {
                            textFormat = false;
                        } else if ("text".equals(fmt)) {
                            textFormat = true;
                        } else {
                            throw new IllegalArgumentException(
                                    "Unknown format: '" + val + "' (expected json or text)");
                        }
                    }
                    default ->
                            throw new IllegalArgumentException(
                                    "Unknown query parameter: '" + key + "'");
                }
            }
        }

        List<CribMode> modes = CribMode.parseList(modesRaw, pool.isWasmAvailable());
        return new ParsedQuery(
                modes,
                verify,
                parity,
                strict,
                checkIr,
                timeoutMs,
                filter,
                fresh,
                forcePortable,
                textFormat,
                sourceName,
                List.copyOf(probes),
                confirmFresh,
                baselineGlob);
    }

    private static boolean parseBooleanStrict(String name, String value) {
        if ("true".equalsIgnoreCase(value) || "1".equals(value)) {
            return true;
        }
        if ("false".equalsIgnoreCase(value) || "0".equals(value)) {
            return false;
        }
        throw new IllegalArgumentException(
                "Invalid boolean for '" + name + "': '" + value + "' (expected true or false)");
    }

    private static String decodeUrl(String raw) {
        return URLDecoder.decode(raw, StandardCharsets.UTF_8);
    }

    private static final class PayloadTooLargeException extends IOException {
        PayloadTooLargeException(String msg) {
            super(msg);
        }
    }

    private static String readBodyCapped(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(maxBytes, 8192));
        byte[] buf = new byte[4096];
        int total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > maxBytes) {
                throw new PayloadTooLargeException(
                        "Payload exceeds maximum body size (" + maxBytes + " bytes)");
            }
            out.write(buf, 0, n);
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    private static void sendError(HttpExchange exchange, int status, String message, boolean text)
            throws IOException {
        if (text) {
            sendBody(
                    exchange, status, "text/plain; charset=utf-8", "CRIB ERROR: " + message + "\n");
        } else {
            Map<String, Object> json = new LinkedHashMap<>();
            json.put("ok", false);
            json.put("parseError", message);
            sendBody(
                    exchange, status, "application/json; charset=utf-8", CribProtocol.toJson(json));
        }
    }

    private static void sendBody(HttpExchange exchange, int status, String contentType, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        if (liveTestServer != null) {
            liveTestServer.close();
        }
        httpServer.stop(0);
        httpExecutor.shutdownNow();
        pool.close();
    }
}
