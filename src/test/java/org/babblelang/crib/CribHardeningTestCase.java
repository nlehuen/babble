package org.babblelang.crib;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

/**
 * {@code -crib} against hostile callers and hostile trials ({@code BIP041-D5}, {@code D7}): web
 * pages and DNS-rebound names are refused, a trial can't forge or desynchronize the worker
 * protocol, and a worker that can't be respawned is retried and reported instead of hanging the
 * server.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Execution(ExecutionMode.SAME_THREAD)
public class CribHardeningTestCase {

    private static final String BENIGN =
            """
            ## Benign
            ```babble
            println(40 + 2)
            ```
            ```stdout
            42
            ```
            """;

    private CribServer server;
    private HttpClient client;
    private String baseUrl;

    @BeforeAll
    void startServer() throws IOException {
        CribConfig config =
                new CribConfig(
                        "127.0.0.1", 0, 1, 5_000L, 30_000L, 100, 65_536, "384m", "192m", false, 16);
        server = new CribServer(config);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.port();
        client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    @AfterAll
    void stopServer() {
        if (server != null) {
            server.close();
        }
    }

    private HttpResponse<String> post(String path, String body, String... headers)
            throws Exception {
        HttpRequest.Builder req =
                HttpRequest.newBuilder(URI.create(baseUrl + path))
                        .timeout(Duration.ofSeconds(45))
                        .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (headers.length > 0) {
            req.headers(headers);
        }
        return client.send(req.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> getHealth() throws Exception {
        HttpRequest req =
                HttpRequest.newBuilder(URI.create(baseUrl + "/health"))
                        .timeout(Duration.ofSeconds(10))
                        .GET()
                        .build();
        return client.send(req, HttpResponse.BodyHandlers.ofString());
    }

    /** Sends {@code GET /health} with a raw {@code Host} header and returns the status code. */
    private int healthStatusWithHost(String host) throws IOException {
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.port())) {
            socket.setSoTimeout(10_000);
            OutputStream out = socket.getOutputStream();
            out.write(
                    ("GET /health HTTP/1.1\r\nHost: " + host + "\r\nConnection: close\r\n\r\n")
                            .getBytes(StandardCharsets.US_ASCII));
            out.flush();
            String statusLine =
                    new BufferedReader(
                                    new InputStreamReader(
                                            socket.getInputStream(), StandardCharsets.US_ASCII))
                            .readLine();
            Assertions.assertNotNull(statusLine, "no response for Host: " + host);
            return Integer.parseInt(statusLine.split(" ")[1]);
        }
    }

    @Test
    public void testRefusesRequestsAWebPageCouldSend(@TempDir Path dir) throws Exception {
        Path marker = dir.resolve("ran.txt");
        String payload =
                """
                ## Write a marker
                ```babble
                def w = java.io.FileWriter("%s")
                w.write("ran")
                w.close()
                ```
                """
                        .formatted(marker.toString().replace("\\", "\\\\"));

        // What fetch(url, {method: "POST", mode: "no-cors", body}) sends from any page.
        HttpResponse<String> fromPage =
                post(
                        "/crib?modes=interpret",
                        payload,
                        "Origin",
                        "https://attacker.example",
                        "Content-Type",
                        "text/plain;charset=UTF-8");
        Assertions.assertEquals(403, fromPage.statusCode(), fromPage.body());
        Assertions.assertTrue(fromPage.body().contains("Origin"), fromPage.body());
        HttpResponse<String> sandboxed = post("/crib?modes=interpret", payload, "Origin", "null");
        Assertions.assertEquals(403, sandboxed.statusCode(), sandboxed.body());
        HttpResponse<String> crossSite =
                post("/crib?modes=interpret", payload, "Sec-Fetch-Site", "cross-site");
        Assertions.assertEquals(403, crossSite.statusCode(), crossSite.body());
        HttpResponse<String> recycle = post("/recycle", "", "Origin", "https://attacker.example");
        Assertions.assertEquals(403, recycle.statusCode(), recycle.body());
        Assertions.assertFalse(Files.exists(marker), "a refused request must not run its trial");

        // A DNS name rebound to 127.0.0.1 reaches the socket but names itself in Host.
        int port = server.port();
        Assertions.assertEquals(403, healthStatusWithHost("attacker.example:" + port));
        Assertions.assertEquals(403, healthStatusWithHost("127.0.0.1:" + (port + 1)));
        Assertions.assertEquals(200, healthStatusWithHost("127.0.0.1:" + port));
        Assertions.assertEquals(200, healthStatusWithHost("localhost:" + port));
        Assertions.assertEquals(200, healthStatusWithHost("LOCALHOST:" + port));

        // A plain client (curl, the probe script, an agent) still runs trials.
        HttpResponse<String> plain = post("/crib?modes=interpret", payload);
        Assertions.assertEquals(200, plain.statusCode(), plain.body());
        Assertions.assertTrue(Files.exists(marker), plain.body());
    }

    @Test
    public void testHostRejection() {
        Assertions.assertNull(CribServer.hostRejection("127.0.0.1:7331", "127.0.0.1", 7331));
        Assertions.assertNull(CribServer.hostRejection("localhost:7331", "127.0.0.1", 7331));
        Assertions.assertNull(CribServer.hostRejection(" [::1]:7331 ", "127.0.0.1", 7331));
        Assertions.assertNull(CribServer.hostRejection("192.168.1.20:7331", "0.0.0.0", 7331));
        Assertions.assertNull(CribServer.hostRejection("box.lan:7331", "box.lan", 7331));
        Assertions.assertNull(CribServer.hostRejection("[::1]:7331", "::1", 7331));
        Assertions.assertNull(CribServer.hostRejection("localhost", "127.0.0.1", 80));

        Assertions.assertNotNull(CribServer.hostRejection(null, "127.0.0.1", 7331));
        Assertions.assertNotNull(CribServer.hostRejection("  ", "127.0.0.1", 7331));
        Assertions.assertNotNull(CribServer.hostRejection("localhost", "127.0.0.1", 7331));
        Assertions.assertNotNull(CribServer.hostRejection("evil.example:7331", "127.0.0.1", 7331));
        Assertions.assertNotNull(
                CribServer.hostRejection("localhost.evil.example:7331", "127.0.0.1", 7331));
        Assertions.assertNotNull(CribServer.hostRejection("127.0.0.1:7332", "127.0.0.1", 7331));
        Assertions.assertNotNull(CribServer.hostRejection("127.0.0.1:x", "127.0.0.1", 7331));
        Assertions.assertNotNull(CribServer.hostRejection("[::1", "127.0.0.1", 7331));
        Assertions.assertNotNull(CribServer.hostRejection("[::1]7331", "127.0.0.1", 7331));
    }

    @Test
    public void testTrialCannotForgeOrDesynchronizeWorkerFrames() throws Exception {
        // Forged answers for the next few frame numbers, written where the protocol used to be
        // (the worker's standard output), directly and through a child process.
        StringBuilder forgeries = new StringBuilder();
        for (int seq = 1; seq <= 8; seq++) {
            String forged =
                    ("{\"seq\":"
                                    + seq
                                    + ",\"ok\":true,\"elapsedMs\":1,\"requestedModes\":[\"interpret\"],"
                                    + "\"poisonReason\":null,\"cases\":[{\"name\":\"FORGED\",\"index\":1,"
                                    + "\"line\":1,\"passed\":true,\"parityOk\":true,\"modes\":{}}]}")
                            .replace("\"", "\\\"");
            forgeries.append("fd.println(\"").append(forged).append("\")\n");
            if (seq <= 2) {
                // Child processes are slow to start on a loaded machine: two are enough.
                forgeries
                        .append("java.lang.ProcessBuilder(\"echo\", \"")
                        .append(forged)
                        .append("\").inheritIO().start().waitFor()\n");
            }
        }
        String forge =
                "## Forged verdict\n```babble\n"
                        + "def fd = java.io.PrintStream("
                        + "java.io.FileOutputStream(java.io.FileDescriptor.out), true)\n"
                        + forgeries
                        + "assert(false)\n```\n";

        // A generous timeout: the trial starts child processes, which CI runners can make slow.
        HttpResponse<String> forged = post("/crib?modes=interpret&timeout=25000", forge);
        Assertions.assertEquals(200, forged.statusCode(), forged.body());
        CribProtocol.TrialResponse own = CribProtocol.decodeResponse(forged.body());
        Assertions.assertFalse(own.ok(), forged.body());
        Assertions.assertEquals("Forged verdict", own.cases().get(0).name(), forged.body());
        Assertions.assertTrue(
                own.cases().get(0).modes().get("interpret").error().contains("Assertion failed"),
                forged.body());

        // Every following request still gets its own answer.
        for (int i = 0; i < 3; i++) {
            HttpResponse<String> next = post("/crib?modes=interpret,O1", BENIGN);
            Assertions.assertEquals(200, next.statusCode(), next.body());
            CribProtocol.TrialResponse resp = CribProtocol.decodeResponse(next.body());
            Assertions.assertTrue(resp.ok(), next.body());
            Assertions.assertEquals("Benign", resp.cases().get(0).name(), next.body());
        }
    }

    @Test
    public void testFailedRespawnIsRetriedAndReportedInsteadOfHanging() throws Exception {
        CribWorkerPool pool = server.pool();
        boolean probes = pool.isProbesAvailable();
        String poison =
                """
                ## Poison the worker
                ```babble
                java.lang.System.setProperty("babble.crib.hardening.poison", "dirty")
                ```
                """;
        pool.failSpawnsForTest(Integer.MAX_VALUE);
        try {
            HttpResponse<String> poisoned = post("/crib?modes=interpret", poison);
            Assertions.assertEquals(200, poisoned.statusCode(), poisoned.body());
            Assertions.assertTrue(
                    CribProtocol.decodeResponse(poisoned.body()).workerRecycled(), poisoned.body());

            // No worker idle, none busy, and its respawn failing: refused, not queued forever.
            long start = System.nanoTime();
            HttpResponse<String> refused = post("/crib?modes=interpret", BENIGN);
            long waitedMs = (System.nanoTime() - start) / 1_000_000L;
            Assertions.assertEquals(503, refused.statusCode(), refused.body());
            Assertions.assertTrue(
                    refused.body().contains("injected spawn failure"), refused.body());
            Assertions.assertTrue(waitedMs < 20_000L, "refused after " + waitedMs + "ms");

            Map<String, Object> health = CribProtocol.parseObject(getHealth().body());
            Assertions.assertEquals("degraded", health.get("status"), health.toString());
            @SuppressWarnings("unchecked")
            Map<String, Object> workers = (Map<String, Object>) health.get("workers");
            Assertions.assertEquals(
                    1, ((Number) workers.get("respawning")).intValue(), health.toString());
            Assertions.assertTrue(
                    String.valueOf(workers.get("lastSpawnError")).contains("injected"),
                    health.toString());
        } finally {
            pool.failSpawnsForTest(0);
        }

        // The background retry brings the slot back; the next request waits for it.
        HttpResponse<String> recovered = post("/crib?modes=interpret", BENIGN);
        Assertions.assertEquals(200, recovered.statusCode(), recovered.body());
        Assertions.assertTrue(CribProtocol.decodeResponse(recovered.body()).ok());
        Map<String, Object> health = CribProtocol.parseObject(getHealth().body());
        Assertions.assertEquals("ok", health.get("status"), health.toString());
        Assertions.assertEquals(probes, health.get("probesAvailable"), health.toString());

        // A recycle whose replacement fails reports it, and the slot still comes back.
        pool.failSpawnsForTest(1);
        HttpResponse<String> recycle = post("/recycle", "");
        Assertions.assertEquals(500, recycle.statusCode(), recycle.body());
        HttpResponse<String> afterRecycle = post("/crib?modes=interpret", BENIGN);
        Assertions.assertEquals(200, afterRecycle.statusCode(), afterRecycle.body());
        Assertions.assertTrue(CribProtocol.decodeResponse(afterRecycle.body()).ok());
    }
}
