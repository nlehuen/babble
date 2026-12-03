package org.babblelang.crib;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

/**
 * End-to-end tests of {@code -crib}'s JDWP coverage probes ({@code BIP041-I5}): probe forms, gate
 * credit per scope, branch arms, event budgets, per-window attribution, preloading, fresh
 * confirmation, commit readiness, failure handling and invalid probes.
 *
 * <p>Probed lines live in {@code org.babblelang.tests.ProbeFixture}, found by their {@code probe:}
 * marker comments; gate credit is checked on methods of real coverage scopes.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Execution(ExecutionMode.SAME_THREAD)
public class CribProbeTestCase {

    private static final String FIXTURE = "org.babblelang.tests.ProbeFixture";
    private static final Path FIXTURE_SOURCE =
            Path.of("src/test/java/org/babblelang/tests/ProbeFixture.java");
    private static final int EVENT_BUDGET = 50;

    private CribServer server;
    private HttpClient client;
    private String baseUrl;
    private List<String> fixtureLines;

    @BeforeAll
    void startServer() throws IOException {
        CribConfig config =
                new CribConfig(
                        "127.0.0.1",
                        0,
                        1,
                        5_000L,
                        30_000L,
                        100,
                        65_536,
                        "384m",
                        "192m",
                        true,
                        16,
                        true,
                        8,
                        EVENT_BUDGET);
        server = new CribServer(config);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.port();
        client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        fixtureLines = Files.readAllLines(FIXTURE_SOURCE);
        Assumptions.assumeTrue(server.isProbesAvailable(), "JDWP probes unavailable");
    }

    @AfterAll
    void stopServer() {
        if (server != null) {
            server.close();
        }
    }

    // ------------------------------------------------------------------ Helpers

    private int line(String marker) {
        for (int i = 0; i < fixtureLines.size(); i++) {
            if (fixtureLines.get(i).contains("// probe:" + marker)) {
                return i + 1;
            }
        }
        throw new AssertionError("No probe:" + marker + " marker in " + FIXTURE_SOURCE);
    }

    private String at(String marker) {
        return FIXTURE + ":" + line(marker);
    }

    private HttpResponse<String> post(String query, String body) throws Exception {
        HttpRequest req =
                HttpRequest.newBuilder(URI.create(baseUrl + "/crib?" + query))
                        .timeout(Duration.ofSeconds(60))
                        .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                        .build();
        return client.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static String probes(String... locations) {
        StringBuilder sb = new StringBuilder();
        for (String location : locations) {
            sb.append("&probe=").append(URLEncoder.encode(location, StandardCharsets.UTF_8));
        }
        return sb.toString();
    }

    private Map<String, Object> probed(String query, String body) throws Exception {
        HttpResponse<String> resp = post(query, body);
        Assertions.assertEquals(200, resp.statusCode(), resp.body());
        Map<String, Object> json = CribProtocol.parseObject(resp.body());
        Assertions.assertEquals(Boolean.FALSE, json.get("probesFailed"), resp.body());
        return json;
    }

    private static long num(Object value) {
        return ((Number) value).longValue();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> probe(Map<String, Object> json, int i) {
        return ((List<Map<String, Object>>) json.get("probes")).get(i);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> reachedIn(Map<String, Object> probe) {
        return (Map<String, Object>) probe.get("reachedIn");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> arm(Map<String, Object> probe, String name) {
        for (Map<String, Object> arm : (List<Map<String, Object>>) probe.get("arms")) {
            if (name.equals(arm.get("arm"))) {
                return arm;
            }
        }
        throw new AssertionError("No arm " + name + " in " + probe);
    }

    private static String batest(String... cases) {
        StringBuilder sb = new StringBuilder("# Probe trial\n\n");
        sb.append("```babble\n;; babble preamble\n");
        sb.append("def tests = import(\"org.babblelang.tests\")\n");
        sb.append("def F = tests.ProbeFixture\n```\n");
        for (int i = 0; i < cases.length; i++) {
            sb.append("\n## Case ").append(i + 1).append("\n\n```babble\n");
            sb.append(cases[i]).append("\n```\n");
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ Probe forms

    @Test
    public void lineFileAndMethodFormsReportWhereTheyWereReached() throws Exception {
        String classifyDesc = "(I)I";
        Map<String, Object> json =
                probed(
                        "modes=interpret,O1"
                                + probes(
                                        at("classify-then"),
                                        "ProbeFixture.java:" + line("classify-start"),
                                        FIXTURE + "::classify",
                                        FIXTURE + "::classify" + classifyDesc,
                                        FIXTURE + "::name"),
                        batest("assert(F.classify(5) == 1)"));
        for (int i = 0; i < 4; i++) {
            Map<String, Object> p = probe(json, i);
            Assertions.assertEquals(
                    List.of("O1", "interpret"), reachedIn(p).get("1"), p.toString());
            Assertions.assertEquals("Excluded", p.get("scope"));
            Assertions.assertEquals(Boolean.FALSE, p.get("credited"));
        }
        Assertions.assertTrue(reachedIn(probe(json, 4)).isEmpty(), json.toString());
        @SuppressWarnings("unchecked")
        Map<String, Object> summary = (Map<String, Object>) json.get("summary");
        Assertions.assertEquals(5L, num(summary.get("probes")));
        Assertions.assertEquals(5L, num(summary.get("probesNotCredited")));
    }

    @Test
    public void textFormatListsEveryProbe() throws Exception {
        HttpResponse<String> resp =
                post(
                        "format=text&modes=interpret" + probes(at("classify-then")),
                        batest("assert(F.classify(1) == 1)"));
        Assertions.assertEquals(200, resp.statusCode(), resp.body());
        Assertions.assertTrue(
                resp.body().contains("PROBES: 0/1 credited (0 partial, 1 not credited)"),
                resp.body());
        Assertions.assertTrue(
                resp.body().contains("[NOT CREDITED] " + at("classify-then") + " [Excluded]"),
                resp.body());
        Assertions.assertTrue(resp.body().contains("case 1 (interpret)"), resp.body());
    }

    // ------------------------------------------------------------------ Gate credit

    @Test
    public void creditFollowsTheModeAScopeIsMeasuredFrom() throws Exception {
        String emit = "org.babblelang.backend.jvm.HirEmitter::emitExpr";
        String check = "org.babblelang.analysis.TypeChecker::check";
        String body = batest("println(1 + 2)");

        Map<String, Object> optimized = probed("modes=interpret,O1,O2" + probes(emit, check), body);
        Map<String, Object> notAtO0 = probe(optimized, 0);
        Assertions.assertEquals("Compiler (-O0)", notAtO0.get("scope"));
        Assertions.assertEquals(List.of("O1", "O2"), reachedIn(notAtO0).get("1"));
        Assertions.assertEquals(Boolean.FALSE, notAtO0.get("credited"), notAtO0.toString());
        Assertions.assertEquals(Boolean.TRUE, probe(optimized, 1).get("credited"));

        Map<String, Object> interpreted = probed("modes=interpret,O0" + probes(emit, check), body);
        Assertions.assertEquals(Boolean.TRUE, probe(interpreted, 0).get("credited"));
        Map<String, Object> frontEnd = probe(interpreted, 1);
        Assertions.assertEquals("Shared Front-End (analysis)", frontEnd.get("scope"));
        Assertions.assertEquals(List.of("O0", "interpret"), reachedIn(frontEnd).get("1"));
        Assertions.assertEquals(Boolean.FALSE, frontEnd.get("credited"), frontEnd.toString());
    }

    @Test
    public void wasmHitsAreNeverCredited() throws Exception {
        Assumptions.assumeTrue(server.isWasmAvailable(), "Node.js unavailable");
        String check = "org.babblelang.analysis.TypeChecker::check";
        Map<String, Object> json =
                probed(
                        "modes=wasm-O1" + probes(check),
                        "# Portable\n\n## Sum\n\n```babble\nprintln(1 + 2)\n```\n");
        Map<String, Object> p = probe(json, 0);
        Assertions.assertEquals(List.of("wasm-O1"), reachedIn(p).get("1"), p.toString());
        Assertions.assertEquals(Boolean.FALSE, p.get("credited"));
    }

    // ------------------------------------------------------------------ Branch arms

    @Test
    public void branchArmsAreReadFromEventOrder() throws Exception {
        // classify-if's jump arm targets the join point that its then arm also falls into.
        String body =
                batest(
                        "assert(F.classify(1) == 1)",
                        "assert(F.classify(-1) == 0)",
                        "assert(F.name(1) == \"one\" and F.name(9) == \"many\")");
        Map<String, Object> json =
                probed(
                        "modes=interpret"
                                + probes(at("classify-if") + ":br", at("name-switch") + ":br"),
                        body);
        Map<String, Object> ifProbe = probe(json, 0);
        Assertions.assertEquals(2L, num(ifProbe.get("armsTotal")), ifProbe.toString());
        Map<String, Object> thenArm = arm(ifProbe, "next");
        Map<String, Object> elseArm = arm(ifProbe, "jump");
        Assertions.assertEquals(
                Map.of("1", List.of("interpret")), thenArm.get("reachedIn"), ifProbe.toString());
        Assertions.assertEquals(
                Map.of("2", List.of("interpret")), elseArm.get("reachedIn"), ifProbe.toString());
        Assertions.assertEquals("none", ifProbe.get("credited"));

        Map<String, Object> switchProbe = probe(json, 1);
        Assertions.assertEquals(3L, num(switchProbe.get("armsTotal")), switchProbe.toString());
        Assertions.assertEquals(
                Map.of("3", List.of("interpret")), arm(switchProbe, "case 1").get("reachedIn"));
        Assertions.assertEquals(
                Map.of("3", List.of("interpret")), arm(switchProbe, "default").get("reachedIn"));
        Assertions.assertEquals(Map.of(), arm(switchProbe, "case 2").get("reachedIn"));
    }

    @Test
    public void aHotBranchExhaustsItsEventBudget() throws Exception {
        Map<String, Object> json =
                probed(
                        "modes=interpret" + probes(at("count-never") + ":br", at("count-body")),
                        batest("assert(F.count(1000) == 1000)"));
        Map<String, Object> branch = probe(json, 0);
        Map<String, Object> taken = arm(branch, "jump");
        Map<String, Object> never = arm(branch, "next");
        Assertions.assertEquals(Map.of("1", List.of("interpret")), taken.get("reachedIn"));
        Assertions.assertEquals(Map.of(), never.get("reachedIn"), branch.toString());
        Assertions.assertEquals(Boolean.TRUE, never.get("budgetExhausted"), branch.toString());
        // A line inside the hot loop still reports, through a single count-filtered event.
        Assertions.assertEquals(
                Map.of("1", List.of("interpret")), reachedIn(probe(json, 1)), json.toString());
    }

    // ------------------------------------------------------------------ Attribution

    @Test
    public void hitsAreAttributedToTheirWindowAcrossManyWindows() throws Exception {
        String[] cases = new String[6];
        for (int i = 0; i < cases.length; i++) {
            cases[i] = "assert(F.classify(" + (i == 3 ? 1 : -1) + ") >= 0)";
        }
        Map<String, Object> json =
                probed(
                        "modes=interpret,O0,O1,O2"
                                + probes(at("classify-then"), at("classify-start")),
                        batest(cases));
        Assertions.assertEquals(
                Map.of("4", List.of("O0", "O1", "O2", "interpret")),
                reachedIn(probe(json, 0)),
                json.toString());
        Map<String, Object> everywhere = reachedIn(probe(json, 1));
        Assertions.assertEquals(6, everywhere.size(), everywhere.toString());
        for (Object modes : everywhere.values()) {
            Assertions.assertEquals(List.of("O0", "O1", "O2", "interpret"), modes);
        }

        // Probes stay armed across trials: the same request answers the same way again.
        Map<String, Object> again =
                probed(
                        "modes=interpret,O0,O1,O2"
                                + probes(at("classify-then"), at("classify-start")),
                        batest(cases));
        Assertions.assertEquals(reachedIn(probe(json, 0)), reachedIn(probe(again, 0)));
        Assertions.assertEquals(everywhere, reachedIn(probe(again, 1)));
    }

    @Test
    public void codeOnThreadsTheCaseSpawnsCounts() throws Exception {
        Map<String, Object> json =
                probed("modes=O1" + probes(at("on-thread")), batest("assert(F.onThread() == 42)"));
        Assertions.assertEquals(
                Map.of("1", List.of("O1")), reachedIn(probe(json, 0)), json.toString());
    }

    @Test
    public void probedClassesArePreloadedWithoutInitialization() throws Exception {
        Map<String, Object> json =
                probed(
                        "modes=interpret,O1" + probes(at("lazy-value"), at("lazy-clinit")),
                        batest("assert(tests.ProbeFixture.Lazy.value() == 7)"));
        Assertions.assertEquals(Boolean.TRUE, json.get("ok"), json.toString());
        Map<String, Object> value = probe(json, 0);
        Assertions.assertEquals(List.of("O1", "interpret"), reachedIn(value).get("1"));
        Map<String, Object> clinit = probe(json, 1);
        Assertions.assertEquals(Boolean.TRUE, clinit.get("onceOnly"), clinit.toString());
    }

    // ------------------------------------------------------------------ Warm state, readiness

    @Test
    public void freshConfirmationRechecksWarmStateMisses() throws Exception {
        String body = batest("assert(F.firstCall() >= 0)");
        // Warm the worker: the first call per JVM has now happened.
        probed("modes=interpret" + probes(at("classify-start")), body);
        Map<String, Object> warm = probed("modes=interpret" + probes(at("first-call")), body);
        Assertions.assertTrue(reachedIn(probe(warm, 0)).isEmpty(), warm.toString());
        Assertions.assertEquals(Boolean.FALSE, warm.get("confirmedFresh"));

        Map<String, Object> fresh =
                probed("modes=interpret&probeConfirm=fresh" + probes(at("first-call")), body);
        Assertions.assertEquals(Boolean.TRUE, fresh.get("confirmedFresh"), fresh.toString());
        Assertions.assertEquals(
                Map.of("1", List.of("interpret")), reachedIn(probe(fresh, 0)), fresh.toString());
    }

    @Test
    public void commitReadinessReportsExceededBudgets() throws Exception {
        String longCase = "assert(F.classify(1) == 1)\n" + "println(\"padding\")\n".repeat(30);
        Map<String, Object> over =
                probed("modes=interpret" + probes(at("classify-then")), batest(longCase));
        Assertions.assertEquals(Boolean.FALSE, over.get("commitReady"), over.toString());
        Assertions.assertFalse(((List<?>) over.get("budgetViolations")).isEmpty());

        Map<String, Object> ok =
                probed(
                        "modes=interpret" + probes(at("classify-then")),
                        batest("assert(F.classify(1) == 1)"));
        Assertions.assertEquals(Boolean.TRUE, ok.get("commitReady"), ok.toString());
    }

    // ------------------------------------------------------------------ Failures

    @Test
    public void hitsSurviveAWorkerKill() throws Exception {
        HttpResponse<String> resp =
                post(
                        "modes=interpret" + probes(at("classify-then")),
                        batest("assert(F.classify(1) == 1)", "java.lang.System.exit(3)"));
        Assertions.assertEquals(200, resp.statusCode(), resp.body());
        Map<String, Object> json = CribProtocol.parseObject(resp.body());
        Assertions.assertEquals(Boolean.TRUE, json.get("workerRecycled"), resp.body());
        Assertions.assertEquals(
                Map.of("1", List.of("interpret")), reachedIn(probe(json, 0)), resp.body());
    }

    @Test
    public void anUninterruptibleWindowStopsProbingWithoutBlamingTheCase() throws Exception {
        HttpResponse<String> resp =
                post(
                        "modes=O1,O2&timeout=200" + probes(at("classify-then")),
                        batest(
                                "assert(F.classify(1) == 1)\nvar x = 0\nforever (while true then (x += 1))"));
        Assertions.assertEquals(200, resp.statusCode(), resp.body());
        Map<String, Object> json = CribProtocol.parseObject(resp.body());
        Assertions.assertEquals(Boolean.TRUE, json.get("probesFailed"), resp.body());
        Assertions.assertEquals(Map.of("1", List.of("O1")), reachedIn(probe(json, 0)), resp.body());
        String body = resp.body();
        Assertions.assertTrue(body.contains("\"status\":\"TIMEOUT\""), body);
    }

    @Test
    public void invalidProbesAreRejectedUpFront() throws Exception {
        String body = batest("assert(F.classify(1) == 1)");
        String[][] cases = {
            {"org.babblelang.NoSuchClass:3", "Unknown class org.babblelang.NoSuchClass"},
            {FIXTURE + ":1", "No executable code at line 1"},
            {at("classify-then") + ":br", "No branch at line"},
            {FIXTURE + "::nope", "No method nope"},
            {"java.lang.String:100", "is not on the worker class path"},
            {"NoSuchFile.java:3", "No class compiled from NoSuchFile.java"},
            {"Type.java:3", "Ambiguous source file Type.java"},
            {"Bad Class:3", "Invalid"},
            {FIXTURE + ":zero", "Invalid line number"},
        };
        for (String[] c : cases) {
            HttpResponse<String> resp = post("modes=interpret" + probes(c[0]), body);
            Assertions.assertEquals(400, resp.statusCode(), c[0] + ": " + resp.body());
            Assertions.assertTrue(resp.body().contains(c[1]), c[0] + ": " + resp.body());
        }
        HttpResponse<String> dup =
                post("modes=interpret" + probes(at("classify-then"), at("classify-then")), body);
        Assertions.assertEquals(400, dup.statusCode(), dup.body());
        Assertions.assertTrue(dup.body().contains("Duplicate probe"), dup.body());

        String[] many = new String[9];
        for (int i = 0; i < many.length; i++) {
            many[i] = FIXTURE + "::classify(" + "I".repeat(i + 1) + ")I";
        }
        HttpResponse<String> tooMany = post("modes=interpret" + probes(many), body);
        Assertions.assertEquals(400, tooMany.statusCode(), tooMany.body());
        Assertions.assertTrue(tooMany.body().contains("Too many probes"), tooMany.body());
    }

    @Test
    public void healthReportsProbes() throws Exception {
        HttpResponse<String> resp =
                client.send(
                        HttpRequest.newBuilder(URI.create(baseUrl + "/health")).GET().build(),
                        HttpResponse.BodyHandlers.ofString());
        Assertions.assertEquals(
                Boolean.TRUE, CribProtocol.parseObject(resp.body()).get("probesAvailable"));
    }

    @Test
    public void noProbesWorkersRejectProbes() throws Exception {
        CribConfig config =
                new CribConfig(
                        "127.0.0.1",
                        0,
                        1,
                        5_000L,
                        30_000L,
                        100,
                        65_536,
                        "256m",
                        "128m",
                        false,
                        4,
                        false,
                        8,
                        EVENT_BUDGET);
        try (CribServer plain = new CribServer(config)) {
            plain.start();
            Assertions.assertFalse(plain.isProbesAvailable());
            HttpRequest req =
                    HttpRequest.newBuilder(
                                    URI.create(
                                            "http://127.0.0.1:"
                                                    + plain.port()
                                                    + "/crib?modes=interpret"
                                                    + probes(at("classify-then"))))
                            .POST(HttpRequest.BodyPublishers.ofString(batest("println(1)")))
                            .build();
            HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
            Assertions.assertEquals(400, resp.statusCode(), resp.body());
            Assertions.assertTrue(resp.body().contains("--no-probes"), resp.body());
        }
    }

    @Test
    public void stdlibDynamicLineBranchAndForcePortableProbes() throws Exception {
        String textBody =
                batest(
                        "def text = import(\"std/text\")\n"
                                + "def sb = text.StringBuilder()\n"
                                + "assert(sb.isEmpty())\n"
                                + "sb.append(\"hi\")\n"
                                + "assert(not sb.isEmpty() and sb.length() == 2)");
        Map<String, Object> parsed =
                probed(
                        "modes=O0,O1&timeout=20000"
                                + probes("babble.std.text.ba:30", "text.ba:31:br"),
                        textBody);
        Assertions.assertEquals(Boolean.TRUE, probe(parsed, 0).get("credited"), parsed.toString());
        Assertions.assertEquals("all", probe(parsed, 1).get("credited"), parsed.toString());

        // Portable fallback probe: unreached without forcePortable, credited with forcePortable.
        String mathBody =
                batest("def math = import(\"std/math\")\n" + "assert(math.exp(1.5) > 4.0)");
        Map<String, Object> jvmOnly =
                probed(
                        "modes=O1&timeout=20000" + probes("babble.std.internal.fdlibm_exp.ba:46"),
                        mathBody);
        Assertions.assertEquals(
                Boolean.FALSE, probe(jvmOnly, 0).get("credited"), jvmOnly.toString());

        Map<String, Object> portable =
                probed(
                        "modes=O1&forcePortable=true&timeout=20000"
                                + probes("babble.std.internal.fdlibm_exp.ba:46"),
                        mathBody);
        Assertions.assertEquals(
                Boolean.TRUE, probe(portable, 0).get("credited"), portable.toString());
    }
}
