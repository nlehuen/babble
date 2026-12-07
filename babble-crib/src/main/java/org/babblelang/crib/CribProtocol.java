package org.babblelang.crib;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.jr.ob.JSON;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Framed NDJSON protocol records and their JSON encoding (Jackson jr) shared by {@link CribServer},
 * {@link CribWorkerPool}, and {@link CribWorkerMain} ({@code BIP041-D3}, {@code BIP041-D7}).
 */
public final class CribProtocol {

    public static final String STATUS_PASS = "PASS";
    public static final String STATUS_FAIL = "FAIL";
    public static final String STATUS_INTERNAL_CRASH = "INTERNAL_CRASH";
    public static final String STATUS_TIMEOUT = "TIMEOUT";
    public static final String STATUS_WORKER_CRASHED = "WORKER_CRASHED";
    public static final String STATUS_SKIPPED_NON_PORTABLE = "SKIPPED_NON_PORTABLE";

    public record TrialRequest(
            String batestContent,
            String sourceName,
            List<CribMode> modes,
            boolean verify,
            boolean parity,
            boolean strict,
            boolean checkIr,
            long timeoutMs,
            String filter,
            boolean fresh,
            boolean forcePortable) {
        public TrialRequest {
            batestContent = batestContent != null ? batestContent : "";
            sourceName =
                    sourceName != null && !sourceName.isBlank() ? sourceName : "crib.batest.md";
            modes = modes != null ? List.copyOf(modes) : CribMode.DEFAULT_JVM_MODES;
            filter = filter != null ? filter : "";
        }

        public TrialRequest(
                String batestContent,
                String sourceName,
                List<CribMode> modes,
                boolean verify,
                boolean parity,
                boolean strict,
                boolean checkIr,
                long timeoutMs,
                String filter,
                boolean fresh) {
            this(
                    batestContent,
                    sourceName,
                    modes,
                    verify,
                    parity,
                    strict,
                    checkIr,
                    timeoutMs,
                    filter,
                    fresh,
                    false);
        }
    }

    public record ModeVerdict(
            String status,
            String kind,
            String stdout,
            String stderr,
            String error,
            String behavioralError,
            List<String> irErrors,
            String crash,
            long elapsedMs) {
        public ModeVerdict {
            stdout = stdout != null ? stdout : "";
            stderr = stderr != null ? stderr : "";
            irErrors = irErrors != null ? List.copyOf(irErrors) : List.of();
        }
    }

    public record CaseVerdict(
            String name,
            int index,
            int line,
            boolean passed,
            boolean parityOk,
            String parityDiff,
            Map<String, ModeVerdict> modes) {
        public CaseVerdict {
            name = name != null ? name : "";
            modes = modes != null ? new LinkedHashMap<>(modes) : new LinkedHashMap<>();
        }
    }

    public record TrialSummary(
            int cases,
            int passed,
            int failed,
            int parityDivergences,
            int internalCrashes,
            int timeouts) {}

    public record TrialResponse(
            boolean ok,
            long elapsedMs,
            List<String> requestedModes,
            boolean verify,
            boolean parity,
            boolean strict,
            boolean workerRecycled,
            String poisonReason,
            String parseError,
            TrialSummary summary,
            List<CaseVerdict> cases,
            ProbeReport probes) {
        public TrialResponse {
            requestedModes = requestedModes != null ? List.copyOf(requestedModes) : List.of();
            cases = cases != null ? List.copyOf(cases) : List.of();
        }

        public TrialResponse(
                boolean ok,
                long elapsedMs,
                List<String> requestedModes,
                boolean verify,
                boolean parity,
                boolean strict,
                boolean workerRecycled,
                String poisonReason,
                String parseError,
                TrialSummary summary,
                List<CaseVerdict> cases) {
            this(
                    ok,
                    elapsedMs,
                    requestedModes,
                    verify,
                    parity,
                    strict,
                    workerRecycled,
                    poisonReason,
                    parseError,
                    summary,
                    cases,
                    null);
        }

        public TrialResponse withWorkerStatus(
                boolean recycled, String reason, long totalElapsedMs) {
            return new TrialResponse(
                    ok,
                    totalElapsedMs,
                    requestedModes,
                    verify,
                    parity,
                    strict,
                    recycled,
                    reason,
                    parseError,
                    summary,
                    cases,
                    probes);
        }

        public TrialResponse withProbes(ProbeReport report) {
            return new TrialResponse(
                    ok,
                    elapsedMs,
                    requestedModes,
                    verify,
                    parity,
                    strict,
                    workerRecycled,
                    poisonReason,
                    parseError,
                    summary,
                    cases,
                    report);
        }
    }

    // ------------------------------------------------------------------ Coverage probes

    /** One branch arm of a {@code :br} probe ({@code BIP041} §9.6, §9.10). */
    public record ArmResult(
            String arm,
            long site,
            long bci,
            Map<Integer, List<String>> reachedIn,
            boolean credited,
            boolean budgetExhausted,
            boolean baselineReached) {

        public ArmResult(
                String arm,
                long site,
                long bci,
                Map<Integer, List<String>> reachedIn,
                boolean credited,
                boolean budgetExhausted) {
            this(arm, site, bci, reachedIn, credited, budgetExhausted, false);
        }
    }

    /**
     * One probe's answer ({@code BIP041-D14}, {@code BIP041-D16}, §9.10): {@code credited} is
     * {@code true} / {@code false} for lines and methods and {@code "all"} / {@code "partial"} /
     * {@code "none"} for branches.
     */
    public record ProbeResult(
            String location,
            String scope,
            Object credited,
            Map<Integer, List<String>> reachedIn,
            boolean onceOnly,
            List<ArmResult> arms,
            int armsCredited,
            int armsTotal,
            boolean baselineReached) {

        public ProbeResult(
                String location,
                String scope,
                Object credited,
                Map<Integer, List<String>> reachedIn,
                boolean onceOnly,
                List<ArmResult> arms) {
            this(
                    location,
                    scope,
                    credited,
                    reachedIn,
                    onceOnly,
                    arms,
                    (int) arms.stream().filter(ArmResult::credited).count(),
                    arms.size(),
                    false);
        }

        /** Whether the probe earns the gate everything it can: {@code true} or {@code "all"}. */
        public boolean fullyCredited() {
            return Boolean.TRUE.equals(credited) || "all".equals(credited);
        }

        public boolean partiallyCredited() {
            return "partial".equals(credited);
        }
    }

    /** The probe part of a {@code POST /crib} answer ({@code BIP041} §9.4, §9.10). */
    public record ProbeReport(
            boolean commitReady,
            List<String> budgetViolations,
            boolean probesFailed,
            String probesFailedReason,
            boolean confirmedFresh,
            List<ProbeResult> probes,
            String probeBaseline,
            int baselineFiles,
            long baselineElapsedMs,
            boolean baselineCached) {

        public ProbeReport(
                boolean commitReady,
                List<String> budgetViolations,
                boolean probesFailed,
                String probesFailedReason,
                boolean confirmedFresh,
                List<ProbeResult> probes) {
            this(
                    commitReady,
                    budgetViolations,
                    probesFailed,
                    probesFailedReason,
                    confirmedFresh,
                    probes,
                    null,
                    0,
                    0L,
                    false);
        }

        public int credited() {
            return (int) probes.stream().filter(ProbeResult::fullyCredited).count();
        }

        public int partial() {
            return (int) probes.stream().filter(ProbeResult::partiallyCredited).count();
        }

        public int alreadyCovered() {
            return (int) probes.stream().filter(ProbeResult::baselineReached).count();
        }

        public int notCovered() {
            return probes.size() - credited() - partial() - alreadyCovered();
        }
    }

    // ------------------------------------------------------------------ Window frames

    /**
     * The first frame of a probed trial ({@code BIP041-D11}): the request, plus the classes the
     * worker loads and links before any window so their breakpoints can be set in advance.
     */
    public static String encodeBegin(TrialRequest req, List<String> preload) {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("frame", "begin");
        json.put("preload", preload);
        json.putAll(requestJson(req));
        return toJson(json);
    }

    /** The worker's answer to a {@code begin} frame. */
    public record Begun(
            List<CribEvaluator.Window> windows,
            boolean commitReady,
            List<String> budgetViolations,
            List<String> preloadFailures) {}

    public static String encodeBegun(Begun begun) {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("frame", "begun");
        List<Object> windows = new ArrayList<>(begun.windows().size());
        for (CribEvaluator.Window w : begun.windows()) {
            Map<String, Object> window = new LinkedHashMap<>();
            window.put("case", w.caseIndex());
            window.put("name", w.caseName());
            window.put("mode", w.mode().label());
            windows.add(window);
        }
        json.put("windows", windows);
        json.put("commitReady", begun.commitReady());
        json.put("budgetViolations", begun.budgetViolations());
        json.put("preloadFailures", begun.preloadFailures());
        return toJson(json);
    }

    @SuppressWarnings("unchecked")
    public static Begun decodeBegun(Map<String, Object> map) {
        List<CribEvaluator.Window> windows = new ArrayList<>();
        if (map.get("windows") instanceof List<?> raw) {
            for (Object item : raw) {
                Map<String, Object> w = (Map<String, Object>) item;
                windows.add(
                        new CribEvaluator.Window(
                                (int) asLong(w.get("case"), 0),
                                asString(w.get("name"), ""),
                                CribMode.parseOne(asString(w.get("mode"), "O1"))));
            }
        }
        return new Begun(
                windows,
                asBool(map.get("commitReady"), true),
                asStringList((List<Object>) map.get("budgetViolations")),
                asStringList((List<Object>) map.get("preloadFailures")));
    }

    public static String encodeWindow(int index) {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("frame", "window");
        json.put("index", index);
        return toJson(json);
    }

    public static String encodeWindowDone(int index, String status, String poisonReason) {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("frame", "windowDone");
        json.put("index", index);
        json.put("status", status);
        json.put("poisonReason", poisonReason);
        return toJson(json);
    }

    public static String encodeEnd() {
        return toJson(Map.of("frame", "end"));
    }

    // ------------------------------------------------------------------ Baseline frames

    public static String encodeBaselineBegin(List<String> preload) {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("frame", "baselineBegin");
        json.put("preload", preload);
        return toJson(json);
    }

    public static String encodeBaselineBegun(List<String> preloadFailures) {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("frame", "baselineBegun");
        json.put("preloadFailures", preloadFailures);
        return toJson(json);
    }

    public static String encodeBaselineFile(
            String batestContent,
            String sourceName,
            CribMode mode,
            boolean verify,
            long timeoutMs,
            boolean forcePortable) {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("frame", "baselineFile");
        json.put("batestContent", batestContent);
        json.put("sourceName", sourceName);
        json.put("mode", mode.label());
        json.put("verify", verify);
        json.put("timeoutMs", timeoutMs);
        json.put("forcePortable", forcePortable);
        return toJson(json);
    }

    public static String encodeBaselineFileDone(
            int casesRun, String parseError, String poisonReason) {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("frame", "baselineFileDone");
        json.put("casesRun", casesRun);
        json.put("parseError", parseError);
        json.put("poisonReason", poisonReason);
        return toJson(json);
    }

    public static String encodeBaselineEnd() {
        return toJson(Map.of("frame", "baselineEnd"));
    }

    public static String encodeBaselineEnded() {
        return toJson(Map.of("frame", "baselineEnded"));
    }

    public static boolean boolField(Map<String, Object> map, String key, boolean fallback) {
        return asBool(map.get(key), fallback);
    }

    public static long longField(Map<String, Object> map, String key, long fallback) {
        return asLong(map.get(key), fallback);
    }

    /**
     * The start of every frame numbered {@code seq} ({@code BIP041-D7}): the coordinator numbers
     * the frames it sends, the worker answers each with the same number, and an answer that doesn't
     * start with it means the two are out of step.
     */
    public static String seqPrefix(long seq) {
        return "{\"seq\":" + seq + ",";
    }

    /** {@code frame}, a non-empty JSON object, numbered {@code seq}. */
    public static String withSeq(long seq, String frame) {
        if (frame.length() < 2 || frame.charAt(0) != '{' || frame.charAt(1) == '}') {
            throw new IllegalArgumentException("Not a non-empty JSON object frame: " + frame);
        }
        return seqPrefix(seq) + frame.substring(1);
    }

    /** The sequence number of a parsed frame, or {@code -1}. */
    public static long seqOf(Map<String, Object> map) {
        return asLong(map.get("seq"), -1L);
    }

    /** The frame type of a message, or {@code null} for a plain request or response. */
    public static String frameOf(Map<String, Object> map) {
        return asNullableString(map.get("frame"));
    }

    public static int intField(Map<String, Object> map, String key) {
        return (int) asLong(map.get(key), -1);
    }

    public static String stringField(Map<String, Object> map, String key) {
        return asNullableString(map.get(key));
    }

    private CribProtocol() {}

    // ------------------------------------------------------------------ Request JSON

    public static String encodeRequest(TrialRequest req) {
        return toJson(requestJson(req));
    }

    private static Map<String, Object> requestJson(TrialRequest req) {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("batestContent", req.batestContent());
        json.put("sourceName", req.sourceName());
        json.put("modes", req.modes().stream().map(CribMode::label).toList());
        json.put("verify", req.verify());
        json.put("parity", req.parity());
        json.put("strict", req.strict());
        json.put("checkIr", req.checkIr());
        json.put("timeoutMs", req.timeoutMs());
        json.put("filter", req.filter());
        json.put("fresh", req.fresh());
        json.put("forcePortable", req.forcePortable());
        return json;
    }

    @SuppressWarnings("unchecked")
    public static TrialRequest decodeRequest(String json) {
        Map<String, Object> map = parseObject(json);
        String content = asString(map.get("batestContent"), "");
        String sourceName = asString(map.get("sourceName"), "crib.batest.md");
        List<Object> rawModes = (List<Object>) map.get("modes");
        List<CribMode> modes = new ArrayList<>();
        if (rawModes != null) {
            for (Object item : rawModes) {
                modes.add(CribMode.parseOne(String.valueOf(item)));
            }
        }
        boolean verify = asBool(map.get("verify"), true);
        boolean parity = asBool(map.get("parity"), true);
        boolean strict = asBool(map.get("strict"), false);
        boolean checkIr = asBool(map.get("checkIr"), true);
        long timeoutMs = asLong(map.get("timeoutMs"), CribConfig.DEFAULT_TIMEOUT_MS);
        String filter = asString(map.get("filter"), "");
        boolean fresh = asBool(map.get("fresh"), false);
        boolean forcePortable = asBool(map.get("forcePortable"), false);
        return new TrialRequest(
                content,
                sourceName,
                modes,
                verify,
                parity,
                strict,
                checkIr,
                timeoutMs,
                filter,
                fresh,
                forcePortable);
    }

    // ------------------------------------------------------------------ Response JSON

    public static String encodeResponse(TrialResponse resp) {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("ok", resp.ok());
        json.put("elapsedMs", resp.elapsedMs());
        json.put("requestedModes", resp.requestedModes());
        json.put("verify", resp.verify());
        json.put("parity", resp.parity());
        json.put("strict", resp.strict());
        json.put("workerRecycled", resp.workerRecycled());
        json.put("poisonReason", resp.poisonReason());
        if (resp.parseError() != null) {
            json.put("parseError", resp.parseError());
        }
        if (resp.summary() != null) {
            TrialSummary s = resp.summary();
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("cases", s.cases());
            summary.put("passed", s.passed());
            summary.put("failed", s.failed());
            summary.put("parityDivergences", s.parityDivergences());
            summary.put("internalCrashes", s.internalCrashes());
            summary.put("timeouts", s.timeouts());
            if (resp.probes() != null) {
                ProbeReport p = resp.probes();
                summary.put("probes", p.probes().size());
                summary.put("probesCredited", p.credited());
                summary.put("probesPartial", p.partial());
                if (p.probeBaseline() != null) {
                    summary.put("probesAlreadyCovered", p.alreadyCovered());
                }
                summary.put("probesNotCovered", p.notCovered());
            }
            json.put("summary", summary);
        }
        if (resp.probes() != null) {
            putProbeReport(json, resp.probes());
        }
        List<Object> cases = new ArrayList<>(resp.cases().size());
        for (CaseVerdict c : resp.cases()) {
            cases.add(caseVerdictJson(c));
        }
        json.put("cases", cases);
        return toJson(json);
    }

    private static void putProbeReport(Map<String, Object> json, ProbeReport p) {
        json.put("commitReady", p.commitReady());
        json.put("budgetViolations", p.budgetViolations());
        json.put("probesFailed", p.probesFailed());
        if (p.probesFailedReason() != null) {
            json.put("probesFailedReason", p.probesFailedReason());
        }
        json.put("confirmedFresh", p.confirmedFresh());
        if (p.probeBaseline() != null) {
            json.put("probeBaseline", p.probeBaseline());
            json.put("baselineFiles", p.baselineFiles());
            json.put("baselineElapsedMs", p.baselineElapsedMs());
            json.put("baselineCached", p.baselineCached());
        }
        List<Object> probes = new ArrayList<>(p.probes().size());
        for (ProbeResult r : p.probes()) {
            Map<String, Object> probe = new LinkedHashMap<>();
            probe.put("location", r.location());
            probe.put("scope", r.scope());
            probe.put("credited", r.credited());
            boolean branch = r.credited() instanceof String;
            if (branch) {
                probe.put("armsCredited", r.armsCredited());
                probe.put("armsTotal", r.armsTotal());
            }
            if (r.baselineReached()) {
                probe.put("baselineReached", true);
            }
            if (r.onceOnly()) {
                probe.put("onceOnly", true);
            }
            probe.put("reachedIn", reachJson(r.reachedIn()));
            if (branch) {
                List<Object> arms = new ArrayList<>(r.arms().size());
                for (ArmResult arm : r.arms()) {
                    Map<String, Object> a = new LinkedHashMap<>();
                    a.put("arm", arm.arm());
                    a.put("site", arm.site());
                    a.put("bci", arm.bci());
                    if (arm.baselineReached()) {
                        a.put("baselineReached", true);
                    }
                    a.put("reachedIn", reachJson(arm.reachedIn()));
                    if (arm.budgetExhausted()) {
                        a.put("budgetExhausted", true);
                    }
                    arms.add(a);
                }
                probe.put("arms", arms);
            }
            probes.add(probe);
        }
        json.put("probes", probes);
    }

    /** Case index to mode labels, with the index as a string key. */
    private static Map<String, Object> reachJson(Map<Integer, List<String>> reach) {
        Map<String, Object> json = new LinkedHashMap<>();
        for (Map.Entry<Integer, List<String>> e : reach.entrySet()) {
            json.put(String.valueOf(e.getKey()), e.getValue());
        }
        return json;
    }

    private static Map<String, Object> caseVerdictJson(CaseVerdict c) {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("name", c.name());
        json.put("index", c.index());
        json.put("line", c.line());
        json.put("passed", c.passed());
        json.put("parityOk", c.parityOk());
        json.put("parityDiff", c.parityDiff());
        Map<String, Object> modes = new LinkedHashMap<>();
        for (Map.Entry<String, ModeVerdict> e : c.modes().entrySet()) {
            modes.put(e.getKey(), modeVerdictJson(e.getValue()));
        }
        json.put("modes", modes);
        return json;
    }

    private static Map<String, Object> modeVerdictJson(ModeVerdict m) {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("status", m.status());
        json.put("kind", m.kind());
        json.put("stdout", m.stdout());
        json.put("stderr", m.stderr());
        json.put("error", m.error());
        json.put("behavioralError", m.behavioralError());
        json.put("irErrors", m.irErrors());
        json.put("crash", m.crash());
        json.put("elapsedMs", m.elapsedMs());
        return json;
    }

    @SuppressWarnings("unchecked")
    public static TrialResponse decodeResponse(String json) {
        Map<String, Object> map = parseObject(json);
        boolean ok = asBool(map.get("ok"), false);
        long elapsedMs = asLong(map.get("elapsedMs"), 0L);
        List<String> requestedModes = asStringList((List<Object>) map.get("requestedModes"));
        boolean verify = asBool(map.get("verify"), true);
        boolean parity = asBool(map.get("parity"), true);
        boolean strict = asBool(map.get("strict"), false);
        boolean workerRecycled = asBool(map.get("workerRecycled"), false);
        String poisonReason = asNullableString(map.get("poisonReason"));
        String parseError = asNullableString(map.get("parseError"));
        TrialSummary summary = null;
        if (map.get("summary") instanceof Map<?, ?> sm) {
            Map<String, Object> s = (Map<String, Object>) sm;
            summary =
                    new TrialSummary(
                            (int) asLong(s.get("cases"), 0),
                            (int) asLong(s.get("passed"), 0),
                            (int) asLong(s.get("failed"), 0),
                            (int) asLong(s.get("parityDivergences"), 0),
                            (int) asLong(s.get("internalCrashes"), 0),
                            (int) asLong(s.get("timeouts"), 0));
        }
        List<CaseVerdict> cases = new ArrayList<>();
        if (map.get("cases") instanceof List<?> rawCases) {
            for (Object item : rawCases) {
                Map<String, Object> cm = (Map<String, Object>) item;
                Map<String, ModeVerdict> modeMap = new LinkedHashMap<>();
                if (cm.get("modes") instanceof Map<?, ?> rawModes) {
                    for (Map.Entry<?, ?> entry : rawModes.entrySet()) {
                        Map<String, Object> mm = (Map<String, Object>) entry.getValue();
                        modeMap.put(
                                String.valueOf(entry.getKey()),
                                new ModeVerdict(
                                        asString(mm.get("status"), STATUS_FAIL),
                                        asNullableString(mm.get("kind")),
                                        asString(mm.get("stdout"), ""),
                                        asString(mm.get("stderr"), ""),
                                        asNullableString(mm.get("error")),
                                        asNullableString(mm.get("behavioralError")),
                                        asStringList((List<Object>) mm.get("irErrors")),
                                        asNullableString(mm.get("crash")),
                                        asLong(mm.get("elapsedMs"), 0L)));
                    }
                }
                cases.add(
                        new CaseVerdict(
                                asString(cm.get("name"), ""),
                                (int) asLong(cm.get("index"), 0),
                                (int) asLong(cm.get("line"), 0),
                                asBool(cm.get("passed"), false),
                                asBool(cm.get("parityOk"), true),
                                asNullableString(cm.get("parityDiff")),
                                modeMap));
            }
        }
        return new TrialResponse(
                ok,
                elapsedMs,
                requestedModes,
                verify,
                parity,
                strict,
                workerRecycled,
                poisonReason,
                parseError,
                summary,
                cases);
    }

    /** Formats a {@link TrialResponse} into a compact human-readable plain-text report. */
    public static String formatText(TrialResponse resp) {
        StringBuilder sb = new StringBuilder(256);
        if (resp.parseError() != null) {
            sb.append("CRIB ERROR: ").append(resp.parseError()).append('\n');
            return sb.toString();
        }
        TrialSummary s = resp.summary();
        sb.append(resp.ok() ? "CRIB PASS: " : "CRIB FAIL: ");
        if (s != null) {
            sb.append(s.cases()).append(s.cases() == 1 ? " case (" : " cases (");
            sb.append(s.passed()).append(" passed, ").append(s.failed()).append(" failed");
            if (s.parityDivergences() > 0) {
                sb.append(", ")
                        .append(s.parityDivergences())
                        .append(
                                s.parityDivergences() == 1
                                        ? " parity divergence"
                                        : " parity divergences");
            }
            if (s.internalCrashes() > 0) {
                sb.append(", ").append(s.internalCrashes()).append(" internal crash(es)");
            }
            if (s.timeouts() > 0) {
                sb.append(", ").append(s.timeouts()).append(" timeout(s)");
            }
            sb.append(", ").append(resp.elapsedMs()).append("ms)");
        } else {
            sb.append(resp.elapsedMs()).append("ms");
        }
        if (resp.workerRecycled()) {
            sb.append(" [worker recycled");
            if (resp.poisonReason() != null) {
                sb.append(": ").append(resp.poisonReason());
            }
            sb.append(']');
        }
        sb.append('\n');
        for (CaseVerdict c : resp.cases()) {
            sb.append(c.passed() ? "[PASS] " : "[FAIL] ")
                    .append(c.name())
                    .append(" (line ")
                    .append(c.line())
                    .append(")\n");
            if (!c.parityOk() && c.parityDiff() != null) {
                sb.append("  PARITY DIVERGENCE: ").append(c.parityDiff()).append('\n');
            }
            for (Map.Entry<String, ModeVerdict> e : c.modes().entrySet()) {
                ModeVerdict m = e.getValue();
                sb.append(
                        String.format(
                                java.util.Locale.ROOT,
                                "  %-9s: %s (%dms)",
                                e.getKey(),
                                m.status(),
                                m.elapsedMs()));
                if (m.behavioralError() != null && !m.behavioralError().isEmpty()) {
                    sb.append(" — ").append(m.behavioralError().replace('\n', ' '));
                } else if (!m.irErrors().isEmpty()) {
                    sb.append(" — ").append(m.irErrors().get(0).replace('\n', ' '));
                } else if (m.crash() != null && !m.crash().isEmpty()) {
                    String firstLine = m.crash().split("\n", 2)[0];
                    sb.append(" — ").append(firstLine);
                }
                sb.append('\n');
            }
        }
        if (resp.probes() != null) {
            appendProbeText(sb, resp.probes());
        }
        return sb.toString();
    }

    private static void appendProbeText(StringBuilder sb, ProbeReport p) {
        sb.append("PROBES: ")
                .append(p.credited())
                .append('/')
                .append(p.probes().size())
                .append(" credited (")
                .append(p.partial())
                .append(" partial");
        if (p.probeBaseline() != null) {
            sb.append(", ").append(p.alreadyCovered()).append(" already covered");
        }
        sb.append(", ").append(p.notCovered()).append(" not covered)");
        if (p.probeBaseline() != null) {
            sb.append("; baseline: ")
                    .append(p.probeBaseline())
                    .append(" (")
                    .append(p.baselineFiles())
                    .append(p.baselineFiles() == 1 ? " file, " : " files, ")
                    .append(p.baselineCached() ? "cached" : p.baselineElapsedMs() + "ms")
                    .append(')');
        }
        if (!p.commitReady()) {
            sb.append("; NOT COMMIT READY: ").append(String.join("; ", p.budgetViolations()));
        }
        if (p.probesFailed()) {
            sb.append("; PROBES FAILED: ").append(p.probesFailedReason());
        }
        if (p.confirmedFresh()) {
            sb.append("; confirmed on a fresh worker");
        }
        sb.append('\n');
        for (ProbeResult r : p.probes()) {
            String tag;
            if (r.baselineReached()) {
                tag = "ALREADY COVERED";
            } else if (r.credited() instanceof String) {
                tag =
                        r.fullyCredited()
                                ? "CREDITED"
                                : (r.partiallyCredited()
                                        ? "PARTIAL " + r.armsCredited() + "/" + r.armsTotal()
                                        : "NOT COVERED");
            } else {
                tag = r.fullyCredited() ? "CREDITED" : "NOT COVERED";
            }
            sb.append(String.format(Locale.ROOT, "  [%-12s] ", tag))
                    .append(r.location())
                    .append(" [")
                    .append(r.scope())
                    .append("]");
            if (r.baselineReached()) {
                sb.append(" (already covered by baseline)");
            }
            if (r.onceOnly()) {
                sb.append(" (static initializer: runs once per worker JVM)");
            }
            if (r.credited() instanceof String) {
                sb.append(": ");
                // A line holding several branch instructions names each arm with its site's
                // bytecode index.
                boolean sites = r.arms().stream().map(ArmResult::site).distinct().count() > 1;
                for (int a = 0; a < r.arms().size(); a++) {
                    ArmResult arm = r.arms().get(a);
                    if (a > 0) sb.append("; ");
                    sb.append(arm.arm());
                    if (sites) {
                        sb.append('@').append(arm.site());
                    }
                    if (arm.baselineReached()) {
                        sb.append(" (baseline)");
                    }
                    sb.append(": ").append(reachText(arm.reachedIn()));
                    if (arm.budgetExhausted() && arm.reachedIn().isEmpty()) {
                        sb.append(" (event budget exhausted)");
                    }
                }
            } else {
                sb.append(": ").append(reachText(r.reachedIn()));
            }
            sb.append('\n');
        }
    }

    private static String reachText(Map<Integer, List<String>> reach) {
        if (reach.isEmpty()) {
            return "unreached";
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<Integer, List<String>> e : reach.entrySet()) {
            if (sb.length() > 0) sb.append(", ");
            sb.append("case ")
                    .append(e.getKey())
                    .append(" (")
                    .append(String.join(", ", e.getValue()))
                    .append(')');
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ JSON helpers

    /** Writes nulls too: absent and {@code null} fields read alike, but clients see every key. */
    private static final JSON CODEC = JSON.std.with(JSON.Feature.WRITE_NULL_PROPERTIES);

    /** Renders a tree of maps, lists, strings, numbers, booleans and nulls as one line of JSON. */
    public static String toJson(Object tree) {
        try {
            return CODEC.asString(tree);
        } catch (IOException e) {
            throw new IllegalArgumentException("Cannot render JSON: " + e.getMessage(), e);
        }
    }

    /** Parses one JSON object, with nothing after it. */
    public static Map<String, Object> parseObject(String json) {
        try (JsonParser parser = CODEC.getStreamingFactory().createParser(json)) {
            Map<String, Object> map = CODEC.mapFrom(parser);
            if (parser.nextToken() != null) {
                throw new IllegalArgumentException(
                        "Trailing characters in JSON at "
                                + parser.currentTokenLocation().getCharOffset());
            }
            return map;
        } catch (IOException e) {
            throw new IllegalArgumentException(
                    "Invalid JSON: "
                            + String.valueOf(e.getMessage()).lines().findFirst().orElse(""),
                    e);
        }
    }

    private static String asString(Object o, String fallback) {
        return o instanceof String s ? s : fallback;
    }

    private static String asNullableString(Object o) {
        return o instanceof String s ? s : null;
    }

    private static boolean asBool(Object o, boolean fallback) {
        return o instanceof Boolean b ? b : fallback;
    }

    private static long asLong(Object o, long fallback) {
        return o instanceof Number n ? n.longValue() : fallback;
    }

    private static List<String> asStringList(List<Object> list) {
        if (list == null) {
            return List.of();
        }
        List<String> out = new ArrayList<>(list.size());
        for (Object item : list) {
            out.add(item == null ? "" : String.valueOf(item));
        }
        return out;
    }
}
