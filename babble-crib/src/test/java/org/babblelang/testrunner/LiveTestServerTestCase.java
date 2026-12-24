package org.babblelang.testrunner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.jr.ob.JSON;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Integration & security tests for {@link LiveTestServer} and {@link DirectoryWatcher}. */
class LiveTestServerTestCase {

    private static final Pattern TOKEN_META =
            Pattern.compile("<meta name=\"babble-test-token\" content=\"([0-9a-f]+)\">");

    @Test
    void servesHtmlJsonSseWatchesEditsAndEnforcesCsrf(@TempDir Path dir) throws Exception {
        Path testFile = dir.resolve("live_test.ba");
        Files.writeString(
                testFile,
                """
                def test = import("std/test")
                export def suite = test.suite("live", fn (s: mut test.SuiteBuilder): void -> (
                    s.test("passes initially", fn (t: mut test.Context): void -> (
                        t.assertEq(1 + 1, 2)
                    ))
                ))
                """,
                StandardCharsets.UTF_8);

        TestConfig.Builder b = new TestConfig.Builder(dir);
        b.port = 0;
        b.debounceMs = 50L;
        TestConfig cfg = b.build();

        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        try (LiveTestServer server = new LiveTestServer(cfg)) {
            server.start();
            String base = "http://127.0.0.1:" + server.port();

            // Wait for initial startup run to finish.
            waitForRunId(server, 1L, 15_000L);

            // 1. HTML dashboard serves strict CSP and session token.
            HttpResponse<String> htmlResp =
                    client.send(
                            HttpRequest.newBuilder(URI.create(base + "/")).GET().build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(200, htmlResp.statusCode());
            String csp = htmlResp.headers().firstValue("Content-Security-Policy").orElse("");
            assertTrue(csp.contains("default-src 'self'"), "Missing strict CSP: " + csp);
            Matcher tm = TOKEN_META.matcher(htmlResp.body());
            assertTrue(tm.find(), "Missing meta babble-test-token in index.html");
            String token = tm.group(1);

            // 2. JSON endpoints (/api/results and /results.json) report passing run.
            for (String ep : new String[] {"/api/results", "/results.json"}) {
                HttpResponse<String> res =
                        client.send(
                                HttpRequest.newBuilder(URI.create(base + ep)).GET().build(),
                                HttpResponse.BodyHandlers.ofString());
                assertEquals(200, res.statusCode());
                Map<String, Object> map = JSON.std.mapFrom(res.body());
                assertEquals(true, map.get("ok"), ep + " should report ok=true");
            }

            // 3. CSRF defense: missing token on POST /api/rerun is refused (403).
            HttpResponse<String> noTok =
                    client.send(
                            HttpRequest.newBuilder(URI.create(base + "/api/rerun"))
                                    .POST(HttpRequest.BodyPublishers.ofString("{}"))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(403, noTok.statusCode());

            // 4. CSRF defense: valid token queues rerun (202).
            HttpResponse<String> validRerun =
                    client.send(
                            HttpRequest.newBuilder(URI.create(base + "/api/rerun"))
                                    .header("X-Babble-Test-Token", token)
                                    .POST(
                                            HttpRequest.BodyPublishers.ofString(
                                                    "{\"scope\":\"all\"}"))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(202, validRerun.statusCode());
            waitForRunId(server, 2L, 15_000L);

            // 5. Path confinement check for /api/snapshots/update.
            assertFalse(
                    LiveTestServer.isConfinedSnapshotPath(
                            dir, dir.resolve("../escape/__snapshots__/a.snap")));
            assertFalse(
                    LiveTestServer.isConfinedSnapshotPath(dir, dir.resolve("not_a_snap/a.snap")));
            assertTrue(
                    LiveTestServer.isConfinedSnapshotPath(
                            dir, dir.resolve("__snapshots__/live_test/a.snap")));

            // 6. Snapshot update endpoint refuses arbitrary unrecorded path even with valid token.
            HttpResponse<String> badSnap =
                    client.send(
                            HttpRequest.newBuilder(URI.create(base + "/api/snapshots/update"))
                                    .header("X-Babble-Test-Token", token)
                                    .POST(
                                            HttpRequest.BodyPublishers.ofString(
                                                    "{\"snapshotPath\":\""
                                                            + dir.resolve(
                                                                            "__snapshots__/live_test/fake.snap")
                                                                    .toString()
                                                                    .replace("\\", "\\\\")
                                                            + "\"}"))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(403, badSnap.statusCode());

            // 7. File watcher detects an edit and triggers runId >= 3 with failing status.
            long beforeEdit = server.latestSnapshot().runId();
            Files.writeString(
                    testFile,
                    """
                    def test = import("std/test")
                    export def suite = test.suite("live", fn (s: mut test.SuiteBuilder): void -> (
                        s.test("fails after edit", fn (t: mut test.Context): void -> (
                            t.assertEq(1 + 1, 3)
                        ))
                    ))
                    """,
                    StandardCharsets.UTF_8);
            waitForRunId(server, beforeEdit + 1L, 15_000L);
            assertFalse(server.latestSnapshot().ok(), "Edited failing test should fail");
        }
    }

    private static void waitForRunId(LiveTestServer server, long minRunId, long timeoutMs)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            TestResultModel.RunSnapshot snap = server.latestSnapshot();
            if (snap.runId() >= minRunId && "idle".equals(snap.state())) {
                return;
            }
            Thread.sleep(50L);
        }
        throw new AssertionError(
                "Timed out waiting for runId >= "
                        + minRunId
                        + " (current="
                        + server.latestSnapshot().runId()
                        + ", state="
                        + server.latestSnapshot().state()
                        + ")");
    }
}
