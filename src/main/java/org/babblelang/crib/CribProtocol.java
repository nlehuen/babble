package org.babblelang.crib;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Framed NDJSON protocol records and zero-dependency JSON codec shared by {@link CribServer},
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

    /** One branch arm of a {@code :br} probe ({@code BIP041} §9.6). */
    public record ArmResult(
            String arm,
            long site,
            long bci,
            Map<Integer, List<String>> reachedIn,
            boolean credited,
            boolean budgetExhausted) {}

    /**
     * One probe's answer ({@code BIP041-D14}, {@code BIP041-D16}): {@code credited} is {@code true}
     * / {@code false} for lines and methods and {@code "all"} / {@code "partial"} / {@code "none"}
     * for branches.
     */
    public record ProbeResult(
            String location,
            String scope,
            Object credited,
            Map<Integer, List<String>> reachedIn,
            boolean onceOnly,
            List<ArmResult> arms) {

        /** Whether the probe earns the gate everything it can: {@code true} or {@code "all"}. */
        public boolean fullyCredited() {
            return Boolean.TRUE.equals(credited) || "all".equals(credited);
        }

        public boolean partiallyCredited() {
            return "partial".equals(credited);
        }
    }

    /** The probe part of a {@code POST /crib} answer ({@code BIP041} §9.4). */
    public record ProbeReport(
            boolean commitReady,
            List<String> budgetViolations,
            boolean probesFailed,
            String probesFailedReason,
            boolean confirmedFresh,
            List<ProbeResult> probes) {

        public int credited() {
            return (int) probes.stream().filter(ProbeResult::fullyCredited).count();
        }

        public int partial() {
            return (int) probes.stream().filter(ProbeResult::partiallyCredited).count();
        }

        public int notCredited() {
            return probes.size() - credited() - partial();
        }
    }

    // ------------------------------------------------------------------ Window frames

    /**
     * The first frame of a probed trial ({@code BIP041-D11}): the request, plus the classes the
     * worker loads and links before any window so their breakpoints can be set in advance.
     */
    public static String encodeBegin(TrialRequest req, List<String> preload) {
        StringBuilder sb = new StringBuilder("{\"frame\":\"begin\",\"preload\":");
        appendStringList(sb, preload);
        sb.append(',').append(encodeRequest(req).substring(1));
        return sb.toString();
    }

    /** The worker's answer to a {@code begin} frame. */
    public record Begun(
            List<CribEvaluator.Window> windows,
            boolean commitReady,
            List<String> budgetViolations,
            List<String> preloadFailures) {}

    public static String encodeBegun(Begun begun) {
        StringBuilder sb = new StringBuilder("{\"frame\":\"begun\",\"windows\":[");
        for (int i = 0; i < begun.windows().size(); i++) {
            CribEvaluator.Window w = begun.windows().get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"case\":").append(w.caseIndex()).append(",\"name\":");
            appendJsonString(sb, w.caseName());
            sb.append(",\"mode\":");
            appendJsonString(sb, w.mode().label());
            sb.append('}');
        }
        sb.append("],\"commitReady\":").append(begun.commitReady());
        sb.append(",\"budgetViolations\":");
        appendStringList(sb, begun.budgetViolations());
        sb.append(",\"preloadFailures\":");
        appendStringList(sb, begun.preloadFailures());
        sb.append('}');
        return sb.toString();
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
        return "{\"frame\":\"window\",\"index\":" + index + "}";
    }

    public static String encodeWindowDone(int index, String status, String poisonReason) {
        StringBuilder sb = new StringBuilder("{\"frame\":\"windowDone\",\"index\":");
        sb.append(index).append(",\"status\":");
        appendJsonString(sb, status);
        sb.append(",\"poisonReason\":");
        appendNullableString(sb, poisonReason);
        sb.append('}');
        return sb.toString();
    }

    public static String encodeEnd() {
        return "{\"frame\":\"end\"}";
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

    private static void appendStringList(StringBuilder sb, List<String> items) {
        sb.append('[');
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(',');
            appendJsonString(sb, items.get(i));
        }
        sb.append(']');
    }

    private CribProtocol() {}

    // ------------------------------------------------------------------ Request JSON

    public static String encodeRequest(TrialRequest req) {
        StringBuilder sb = new StringBuilder(req.batestContent().length() + 256);
        sb.append("{\"batestContent\":");
        appendJsonString(sb, req.batestContent());
        sb.append(",\"sourceName\":");
        appendJsonString(sb, req.sourceName());
        sb.append(",\"modes\":[");
        for (int i = 0; i < req.modes().size(); i++) {
            if (i > 0) sb.append(',');
            appendJsonString(sb, req.modes().get(i).label());
        }
        sb.append("],\"verify\":").append(req.verify());
        sb.append(",\"parity\":").append(req.parity());
        sb.append(",\"strict\":").append(req.strict());
        sb.append(",\"checkIr\":").append(req.checkIr());
        sb.append(",\"timeoutMs\":").append(req.timeoutMs());
        sb.append(",\"filter\":");
        appendJsonString(sb, req.filter());
        sb.append(",\"fresh\":").append(req.fresh());
        sb.append(",\"forcePortable\":").append(req.forcePortable());
        sb.append('}');
        return sb.toString();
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
        StringBuilder sb = new StringBuilder(512);
        sb.append("{\"ok\":").append(resp.ok());
        sb.append(",\"elapsedMs\":").append(resp.elapsedMs());
        sb.append(",\"requestedModes\":[");
        for (int i = 0; i < resp.requestedModes().size(); i++) {
            if (i > 0) sb.append(',');
            appendJsonString(sb, resp.requestedModes().get(i));
        }
        sb.append("],\"verify\":").append(resp.verify());
        sb.append(",\"parity\":").append(resp.parity());
        sb.append(",\"strict\":").append(resp.strict());
        sb.append(",\"workerRecycled\":").append(resp.workerRecycled());
        sb.append(",\"poisonReason\":");
        appendNullableString(sb, resp.poisonReason());
        if (resp.parseError() != null) {
            sb.append(",\"parseError\":");
            appendJsonString(sb, resp.parseError());
        }
        if (resp.summary() != null) {
            TrialSummary s = resp.summary();
            sb.append(",\"summary\":{\"cases\":").append(s.cases());
            sb.append(",\"passed\":").append(s.passed());
            sb.append(",\"failed\":").append(s.failed());
            sb.append(",\"parityDivergences\":").append(s.parityDivergences());
            sb.append(",\"internalCrashes\":").append(s.internalCrashes());
            sb.append(",\"timeouts\":").append(s.timeouts());
            if (resp.probes() != null) {
                ProbeReport p = resp.probes();
                sb.append(",\"probes\":").append(p.probes().size());
                sb.append(",\"probesCredited\":").append(p.credited());
                sb.append(",\"probesPartial\":").append(p.partial());
                sb.append(",\"probesNotCredited\":").append(p.notCredited());
            }
            sb.append('}');
        }
        if (resp.probes() != null) {
            appendProbeReport(sb, resp.probes());
        }
        sb.append(",\"cases\":[");
        for (int i = 0; i < resp.cases().size(); i++) {
            if (i > 0) sb.append(',');
            appendCaseVerdict(sb, resp.cases().get(i));
        }
        sb.append("]}");
        return sb.toString();
    }

    private static void appendProbeReport(StringBuilder sb, ProbeReport p) {
        sb.append(",\"commitReady\":").append(p.commitReady());
        sb.append(",\"budgetViolations\":");
        appendStringList(sb, p.budgetViolations());
        sb.append(",\"probesFailed\":").append(p.probesFailed());
        if (p.probesFailedReason() != null) {
            sb.append(",\"probesFailedReason\":");
            appendJsonString(sb, p.probesFailedReason());
        }
        sb.append(",\"confirmedFresh\":").append(p.confirmedFresh());
        sb.append(",\"probes\":[");
        for (int i = 0; i < p.probes().size(); i++) {
            ProbeResult r = p.probes().get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"location\":");
            appendJsonString(sb, r.location());
            sb.append(",\"scope\":");
            appendJsonString(sb, r.scope());
            sb.append(",\"credited\":");
            if (r.credited() instanceof String str) {
                appendJsonString(sb, str);
                long creditedArms = r.arms().stream().filter(ArmResult::credited).count();
                sb.append(",\"armsCredited\":").append(creditedArms);
                sb.append(",\"armsTotal\":").append(r.arms().size());
            } else {
                sb.append(r.credited());
            }
            if (r.onceOnly()) {
                sb.append(",\"onceOnly\":true");
            }
            sb.append(",\"reachedIn\":");
            appendReach(sb, r.reachedIn());
            if (r.credited() instanceof String) {
                sb.append(",\"arms\":[");
                for (int a = 0; a < r.arms().size(); a++) {
                    ArmResult arm = r.arms().get(a);
                    if (a > 0) sb.append(',');
                    sb.append("{\"arm\":");
                    appendJsonString(sb, arm.arm());
                    sb.append(",\"site\":").append(arm.site());
                    sb.append(",\"bci\":").append(arm.bci());
                    sb.append(",\"reachedIn\":");
                    appendReach(sb, arm.reachedIn());
                    if (arm.budgetExhausted()) {
                        sb.append(",\"budgetExhausted\":true");
                    }
                    sb.append('}');
                }
                sb.append(']');
            }
            sb.append('}');
        }
        sb.append(']');
    }

    private static void appendReach(StringBuilder sb, Map<Integer, List<String>> reach) {
        sb.append('{');
        int n = 0;
        for (Map.Entry<Integer, List<String>> e : reach.entrySet()) {
            if (n++ > 0) sb.append(',');
            appendJsonString(sb, String.valueOf(e.getKey()));
            sb.append(':');
            appendStringList(sb, e.getValue());
        }
        sb.append('}');
    }

    private static void appendCaseVerdict(StringBuilder sb, CaseVerdict c) {
        sb.append("{\"name\":");
        appendJsonString(sb, c.name());
        sb.append(",\"index\":").append(c.index());
        sb.append(",\"line\":").append(c.line());
        sb.append(",\"passed\":").append(c.passed());
        sb.append(",\"parityOk\":").append(c.parityOk());
        sb.append(",\"parityDiff\":");
        appendNullableString(sb, c.parityDiff());
        sb.append(",\"modes\":{");
        int idx = 0;
        for (Map.Entry<String, ModeVerdict> e : c.modes().entrySet()) {
            if (idx++ > 0) sb.append(',');
            appendJsonString(sb, e.getKey());
            sb.append(':');
            appendModeVerdict(sb, e.getValue());
        }
        sb.append("}}");
    }

    private static void appendModeVerdict(StringBuilder sb, ModeVerdict m) {
        sb.append("{\"status\":");
        appendJsonString(sb, m.status());
        sb.append(",\"kind\":");
        appendNullableString(sb, m.kind());
        sb.append(",\"stdout\":");
        appendJsonString(sb, m.stdout());
        sb.append(",\"stderr\":");
        appendJsonString(sb, m.stderr());
        sb.append(",\"error\":");
        appendNullableString(sb, m.error());
        sb.append(",\"behavioralError\":");
        appendNullableString(sb, m.behavioralError());
        sb.append(",\"irErrors\":[");
        for (int i = 0; i < m.irErrors().size(); i++) {
            if (i > 0) sb.append(',');
            appendJsonString(sb, m.irErrors().get(i));
        }
        sb.append("],\"crash\":");
        appendNullableString(sb, m.crash());
        sb.append(",\"elapsedMs\":").append(m.elapsedMs());
        sb.append('}');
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
                        String.format("  %-9s: %s (%dms)", e.getKey(), m.status(), m.elapsedMs()));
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
                .append(" partial, ")
                .append(p.notCredited())
                .append(" not credited)");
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
            if (r.credited() instanceof String) {
                long creditedArms = r.arms().stream().filter(ArmResult::credited).count();
                tag =
                        r.fullyCredited()
                                ? "CREDITED"
                                : (r.partiallyCredited()
                                        ? "PARTIAL " + creditedArms + "/" + r.arms().size()
                                        : "NOT CREDITED");
            } else {
                tag = r.fullyCredited() ? "CREDITED" : "NOT CREDITED";
            }
            sb.append(String.format(Locale.ROOT, "  [%-12s] ", tag))
                    .append(r.location())
                    .append(" [")
                    .append(r.scope())
                    .append("]");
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

    public static void appendNullableString(StringBuilder sb, String s) {
        if (s == null) {
            sb.append("null");
        } else {
            appendJsonString(sb, s);
        }
    }

    public static void appendJsonString(StringBuilder sb, String s) {
        sb.append('"');
        if (s != null) {
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                switch (c) {
                    case '"' -> sb.append("\\\"");
                    case '\\' -> sb.append("\\\\");
                    case '\b' -> sb.append("\\b");
                    case '\f' -> sb.append("\\f");
                    case '\n' -> sb.append("\\n");
                    case '\r' -> sb.append("\\r");
                    case '\t' -> sb.append("\\t");
                    default -> {
                        if (c < 0x20) {
                            sb.append(String.format("\\u%04x", (int) c));
                        } else {
                            sb.append(c);
                        }
                    }
                }
            }
        }
        sb.append('"');
    }

    public static Map<String, Object> parseObject(String json) {
        return new JsonParser(json).parseRootObject();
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

    /** Zero-dependency recursive-descent JSON parser. */
    private static final class JsonParser {
        private final String s;
        private int pos;

        JsonParser(String s) {
            this.s = s != null ? s : "";
        }

        Map<String, Object> parseRootObject() {
            skipWs();
            Map<String, Object> obj = readObject();
            skipWs();
            if (pos != s.length()) {
                throw new IllegalArgumentException("Trailing characters in JSON at pos " + pos);
            }
            return obj;
        }

        private Map<String, Object> readObject() {
            Map<String, Object> map = new LinkedHashMap<>();
            expect('{');
            skipWs();
            if (peek() == '}') {
                pos++;
                return map;
            }
            while (true) {
                skipWs();
                String key = readString();
                skipWs();
                expect(':');
                skipWs();
                map.put(key, readValue());
                skipWs();
                char c = peek();
                if (c == ',') {
                    pos++;
                } else if (c == '}') {
                    pos++;
                    return map;
                } else {
                    throw new IllegalArgumentException(
                            "Expected ',' or '}' in JSON at pos " + pos + ", got '" + c + "'");
                }
            }
        }

        private List<Object> readArray() {
            List<Object> list = new ArrayList<>();
            expect('[');
            skipWs();
            if (peek() == ']') {
                pos++;
                return list;
            }
            while (true) {
                skipWs();
                list.add(readValue());
                skipWs();
                char c = peek();
                if (c == ',') {
                    pos++;
                } else if (c == ']') {
                    pos++;
                    return list;
                } else {
                    throw new IllegalArgumentException(
                            "Expected ',' or ']' in JSON at pos " + pos + ", got '" + c + "'");
                }
            }
        }

        private Object readValue() {
            char c = peek();
            return switch (c) {
                case '{' -> readObject();
                case '[' -> readArray();
                case '"' -> readString();
                case 't' -> {
                    expectLiteral("true");
                    yield Boolean.TRUE;
                }
                case 'f' -> {
                    expectLiteral("false");
                    yield Boolean.FALSE;
                }
                case 'n' -> {
                    expectLiteral("null");
                    yield null;
                }
                default -> readNumber();
            };
        }

        private Number readNumber() {
            int start = pos;
            if (pos < s.length() && s.charAt(pos) == '-') {
                pos++;
            }
            boolean isFloat = false;
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c >= '0' && c <= '9') {
                    pos++;
                } else if (c == '.' || c == 'e' || c == 'E' || c == '+' || c == '-') {
                    isFloat = true;
                    pos++;
                } else {
                    break;
                }
            }
            String token = s.substring(start, pos);
            if (token.isEmpty()) {
                throw new IllegalArgumentException("Expected JSON value at pos " + start);
            }
            return isFloat ? Double.parseDouble(token) : Long.parseLong(token);
        }

        private String readString() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (pos >= s.length()) {
                        throw new IllegalArgumentException("Unterminated escape in JSON string");
                    }
                    char esc = s.charAt(pos++);
                    switch (esc) {
                        case '"', '\\', '/' -> sb.append(esc);
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'u' -> {
                            int cp = Integer.parseInt(s.substring(pos, pos + 4), 16);
                            pos += 4;
                            sb.append((char) cp);
                        }
                        default ->
                                throw new IllegalArgumentException(
                                        "Invalid JSON escape '\\" + esc + "'");
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("Unterminated JSON string");
        }

        private void expectLiteral(String lit) {
            if (!s.startsWith(lit, pos)) {
                throw new IllegalArgumentException("Expected '" + lit + "' in JSON at pos " + pos);
            }
            pos += lit.length();
        }

        private void skipWs() {
            while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) {
                pos++;
            }
        }

        private char peek() {
            if (pos >= s.length()) {
                throw new IllegalArgumentException("Unexpected end of JSON input");
            }
            return s.charAt(pos);
        }

        private void expect(char expected) {
            char actual = peek();
            if (actual != expected) {
                throw new IllegalArgumentException(
                        "Expected '"
                                + expected
                                + "' in JSON at pos "
                                + pos
                                + ", got '"
                                + actual
                                + "'");
            }
            pos++;
        }
    }
}
