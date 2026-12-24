package org.babblelang.testrunner;

import com.fasterxml.jackson.jr.ob.JSON;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Structured result model, RFC 8259 JSON encoder ({@code schemaVersion: 1}), JUnit XML writer, and
 * terminal formatter for {@code BIP088} §7.1.
 */
public final class TestResultModel {

    public static final int SCHEMA_VERSION = 1;

    private TestResultModel() {}

    public record PropertyInfo(long seed, int trial, int shrinkSteps, String shrunkInput) {}

    public record StackFrameInfo(String file, int line, String function) {}

    public record FailureInfo(
            String kind,
            String message,
            String expected,
            String actual,
            String diff,
            String snapshotPath,
            PropertyInfo property,
            List<StackFrameInfo> stackTrace) {
        public FailureInfo {
            message = message != null ? message : "";
            expected = expected != null ? expected : "";
            actual = actual != null ? actual : "";
            diff = diff != null ? diff : "";
            stackTrace = stackTrace != null ? List.copyOf(stackTrace) : List.of();
        }
    }

    public record ModeOutcome(String status, long durationMs, String error) {}

    public record TestCaseResult(
            String id,
            String name,
            List<String> suitePath,
            String file,
            int line,
            List<String> tags,
            String status,
            long durationMs,
            int assertionsPassed,
            int assertionsFailed,
            Map<String, ModeOutcome> modes,
            List<FailureInfo> failures,
            List<String> logs,
            String stdout,
            String stderr,
            String skipReason) {
        public TestCaseResult {
            suitePath = suitePath != null ? List.copyOf(suitePath) : List.of();
            tags = tags != null ? List.copyOf(tags) : List.of();
            modes = modes != null ? new LinkedHashMap<>(modes) : new LinkedHashMap<>();
            failures = failures != null ? List.copyOf(failures) : List.of();
            logs = logs != null ? List.copyOf(logs) : List.of();
            stdout = stdout != null ? stdout : "";
            stderr = stderr != null ? stderr : "";
            skipReason = skipReason != null ? skipReason : "";
        }
    }

    public record SuiteResult(
            String name, int line, String status, long durationMs, List<TestCaseResult> tests) {
        public SuiteResult {
            tests = tests != null ? List.copyOf(tests) : List.of();
        }
    }

    public record CompileErrorInfo(String file, String message) {}

    public record FileReport(
            String path,
            String priority,
            String status,
            long durationMs,
            List<CompileErrorInfo> compileErrors,
            List<SuiteResult> suites,
            String stdout,
            String stderr) {
        public FileReport {
            priority = priority != null ? priority : "normal";
            compileErrors = compileErrors != null ? List.copyOf(compileErrors) : List.of();
            suites = suites != null ? List.copyOf(suites) : List.of();
            stdout = stdout != null ? stdout : "";
            stderr = stderr != null ? stderr : "";
        }
    }

    public record RunSummary(
            int files,
            int suites,
            int tests,
            int passed,
            int failed,
            int skipped,
            int errored,
            int timedOut,
            int parityDivergences,
            int assertionsPassed,
            int assertionsFailed) {
        public boolean ok() {
            return failed == 0 && errored == 0 && timedOut == 0 && parityDivergences == 0;
        }
    }

    public record FileCoverage(
            String path,
            int linesCovered,
            int linesTotal,
            double linePct,
            int branchesCovered,
            int branchesTotal,
            double branchPct,
            List<Integer> uncoveredLines) {}

    public record CoverageReport(
            int linesCovered,
            int linesTotal,
            double linePct,
            int branchesCovered,
            int branchesTotal,
            double branchPct,
            List<FileCoverage> files) {}

    public record RunSnapshot(
            int schemaVersion,
            long runId,
            String state,
            String rootDir,
            List<String> modes,
            boolean parity,
            boolean affectedOnly,
            List<String> triggeredBy,
            String startedAt,
            String finishedAt,
            long durationMs,
            RunSummary summary,
            List<CompileErrorInfo> compileErrors,
            List<FileReport> files,
            CoverageReport coverage) {
        public boolean ok() {
            return summary.ok() && compileErrors.isEmpty();
        }
    }

    public static RunSummary summarize(List<FileReport> files) {
        int suites = 0;
        int tests = 0;
        int passed = 0;
        int failed = 0;
        int skipped = 0;
        int errored = 0;
        int timedOut = 0;
        int parityDiv = 0;
        int aPass = 0;
        int aFail = 0;
        for (FileReport f : files) {
            if (!f.compileErrors().isEmpty()) {
                errored++;
            }
            if ("TIMED_OUT".equals(f.status()) && f.suites().isEmpty()) {
                timedOut++;
            } else if ("ERRORED".equals(f.status())
                    && f.suites().isEmpty()
                    && f.compileErrors().isEmpty()) {
                errored++;
            }
            for (SuiteResult sr : f.suites()) {
                suites++;
                for (TestCaseResult tc : sr.tests()) {
                    tests++;
                    aPass += tc.assertionsPassed();
                    aFail += tc.assertionsFailed();
                    switch (tc.status()) {
                        case "PASSED" -> passed++;
                        case "FAILED" -> failed++;
                        case "SKIPPED" -> skipped++;
                        case "TIMED_OUT" -> timedOut++;
                        case "PARITY_DIVERGENCE" -> {
                            parityDiv++;
                            failed++;
                        }
                        default -> errored++;
                    }
                }
            }
        }
        return new RunSummary(
                files.size(),
                suites,
                tests,
                passed,
                failed,
                skipped,
                errored,
                timedOut,
                parityDiv,
                aPass,
                aFail);
    }

    // ------------------------------------------------------------------ JSON serialization

    public static String toJson(RunSnapshot snap) {
        try {
            return JSON.std.asString(snapshotToMap(snap));
        } catch (IOException e) {
            throw new IllegalStateException("JSON encoding failed", e);
        }
    }

    public static String toJsonObject(Object obj) {
        try {
            return JSON.std.asString(obj);
        } catch (IOException e) {
            throw new IllegalStateException("JSON encoding failed", e);
        }
    }

    public static Map<String, Object> snapshotToMap(RunSnapshot s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("schemaVersion", s.schemaVersion());
        m.put("runId", s.runId());
        m.put("state", s.state());
        m.put("rootDir", s.rootDir());
        m.put("modes", s.modes());
        m.put("parity", s.parity());
        m.put("affectedOnly", s.affectedOnly());
        m.put("triggeredBy", s.triggeredBy());
        m.put("startedAt", s.startedAt());
        m.put("finishedAt", s.finishedAt());
        m.put("durationMs", s.durationMs());
        m.put("ok", s.ok());
        m.put("summary", summaryToMap(s.summary()));
        List<Object> errs = new ArrayList<>();
        for (CompileErrorInfo ce : s.compileErrors()) {
            errs.add(Map.of("file", ce.file(), "message", ce.message()));
        }
        m.put("compileErrors", errs);
        List<Object> fs = new ArrayList<>(s.files().size());
        for (FileReport f : s.files()) {
            fs.add(fileToMap(f));
        }
        m.put("files", fs);
        m.put("coverage", s.coverage() == null ? null : coverageToMap(s.coverage()));
        return m;
    }

    public static Map<String, Object> summaryToMap(RunSummary s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("files", s.files());
        m.put("suites", s.suites());
        m.put("tests", s.tests());
        m.put("passed", s.passed());
        m.put("failed", s.failed());
        m.put("skipped", s.skipped());
        m.put("errored", s.errored());
        m.put("timedOut", s.timedOut());
        m.put("parityDivergences", s.parityDivergences());
        m.put("assertionsPassed", s.assertionsPassed());
        m.put("assertionsFailed", s.assertionsFailed());
        return m;
    }

    public static Map<String, Object> fileToMap(FileReport f) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("path", f.path());
        m.put("priority", f.priority());
        m.put("status", f.status());
        m.put("durationMs", f.durationMs());
        List<Object> errs = new ArrayList<>();
        for (CompileErrorInfo ce : f.compileErrors()) {
            errs.add(Map.of("file", ce.file(), "message", ce.message()));
        }
        m.put("compileErrors", errs);
        List<Object> suites = new ArrayList<>(f.suites().size());
        for (SuiteResult sr : f.suites()) {
            Map<String, Object> sm = new LinkedHashMap<>();
            sm.put("name", sr.name());
            sm.put("line", sr.line());
            sm.put("status", sr.status());
            sm.put("durationMs", sr.durationMs());
            List<Object> tests = new ArrayList<>(sr.tests().size());
            for (TestCaseResult tc : sr.tests()) {
                tests.add(testToMap(tc));
            }
            sm.put("tests", tests);
            suites.add(sm);
        }
        m.put("suites", suites);
        m.put("stdout", f.stdout());
        m.put("stderr", f.stderr());
        return m;
    }

    public static Map<String, Object> testToMap(TestCaseResult tc) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", tc.id());
        m.put("name", tc.name());
        m.put("suitePath", tc.suitePath());
        m.put("file", tc.file());
        m.put("line", tc.line());
        m.put("tags", tc.tags());
        m.put("status", tc.status());
        m.put("durationMs", tc.durationMs());
        m.put("assertionsPassed", tc.assertionsPassed());
        m.put("assertionsFailed", tc.assertionsFailed());
        Map<String, Object> modes = new LinkedHashMap<>();
        for (Map.Entry<String, ModeOutcome> e : tc.modes().entrySet()) {
            Map<String, Object> mo = new LinkedHashMap<>();
            mo.put("status", e.getValue().status());
            mo.put("durationMs", e.getValue().durationMs());
            if (e.getValue().error() != null) {
                mo.put("error", e.getValue().error());
            }
            modes.put(e.getKey(), mo);
        }
        m.put("modes", modes);
        List<Object> fails = new ArrayList<>(tc.failures().size());
        for (FailureInfo fi : tc.failures()) {
            Map<String, Object> fm = new LinkedHashMap<>();
            fm.put("kind", fi.kind());
            fm.put("message", fi.message());
            fm.put("expected", fi.expected());
            fm.put("actual", fi.actual());
            fm.put("diff", fi.diff());
            fm.put("snapshotPath", fi.snapshotPath());
            if (fi.property() != null) {
                Map<String, Object> pm = new LinkedHashMap<>();
                pm.put("seed", fi.property().seed());
                pm.put("trial", fi.property().trial());
                pm.put("shrinkSteps", fi.property().shrinkSteps());
                pm.put("shrunkInput", fi.property().shrunkInput());
                fm.put("property", pm);
            } else {
                fm.put("property", null);
            }
            List<Object> frames = new ArrayList<>(fi.stackTrace().size());
            for (StackFrameInfo sf : fi.stackTrace()) {
                frames.add(
                        Map.of(
                                "file", sf.file(),
                                "line", sf.line(),
                                "function", sf.function()));
            }
            fm.put("stackTrace", frames);
            fails.add(fm);
        }
        m.put("failures", fails);
        m.put("logs", tc.logs());
        m.put("stdout", tc.stdout());
        m.put("stderr", tc.stderr());
        m.put("skipReason", tc.skipReason());
        return m;
    }

    private static Map<String, Object> coverageToMap(CoverageReport c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("linesCovered", c.linesCovered());
        m.put("linesTotal", c.linesTotal());
        m.put("linePct", c.linePct());
        m.put("branchesCovered", c.branchesCovered());
        m.put("branchesTotal", c.branchesTotal());
        m.put("branchPct", c.branchPct());
        List<Object> files = new ArrayList<>(c.files().size());
        for (FileCoverage fc : c.files()) {
            Map<String, Object> fm = new LinkedHashMap<>();
            fm.put("path", fc.path());
            fm.put("linesCovered", fc.linesCovered());
            fm.put("linesTotal", fc.linesTotal());
            fm.put("linePct", fc.linePct());
            fm.put("branchesCovered", fc.branchesCovered());
            fm.put("branchesTotal", fc.branchesTotal());
            fm.put("branchPct", fc.branchPct());
            fm.put("uncoveredLines", fc.uncoveredLines());
            files.add(fm);
        }
        m.put("files", files);
        return m;
    }

    // ------------------------------------------------------------------ JUnit XML writer

    public static void writeJunitXml(RunSnapshot snap, Path outDir) throws IOException {
        Files.createDirectories(outDir);
        for (FileReport f : snap.files()) {
            String safeName =
                    f.path()
                            .replace('/', '.')
                            .replace('\\', '.')
                            .replaceAll("[^A-Za-z0-9._-]", "_");
            Path xmlFile = outDir.resolve("TEST-" + safeName + ".xml");
            StringBuilder sb = new StringBuilder(1024);
            sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
            int tests = 0;
            int failures = 0;
            int errors = f.compileErrors().size();
            int skipped = 0;
            for (SuiteResult sr : f.suites()) {
                for (TestCaseResult tc : sr.tests()) {
                    tests++;
                    if ("FAILED".equals(tc.status()) || "PARITY_DIVERGENCE".equals(tc.status())) {
                        failures++;
                    } else if ("SKIPPED".equals(tc.status())) {
                        skipped++;
                    } else if (!"PASSED".equals(tc.status())) {
                        errors++;
                    }
                }
            }
            if (tests == 0 && !f.compileErrors().isEmpty()) {
                tests = f.compileErrors().size();
            }
            sb.append("<testsuite name=\"")
                    .append(xmlEsc(f.path()))
                    .append("\" tests=\"")
                    .append(tests)
                    .append("\" failures=\"")
                    .append(failures)
                    .append("\" errors=\"")
                    .append(errors)
                    .append("\" skipped=\"")
                    .append(skipped)
                    .append("\" time=\"")
                    .append(String.format(java.util.Locale.ROOT, "%.3f", f.durationMs() / 1000.0))
                    .append("\">\n");
            for (CompileErrorInfo ce : f.compileErrors()) {
                sb.append("  <testcase classname=\"")
                        .append(xmlEsc(f.path()))
                        .append("\" name=\"compile\" time=\"0.000\">\n")
                        .append("    <error message=\"Compile error\">")
                        .append(xmlEsc(ce.message()))
                        .append("</error>\n  </testcase>\n");
            }
            for (SuiteResult sr : f.suites()) {
                for (TestCaseResult tc : sr.tests()) {
                    sb.append("  <testcase classname=\"")
                            .append(xmlEsc(f.path() + "::" + sr.name()))
                            .append("\" name=\"")
                            .append(xmlEsc(tc.name()))
                            .append("\" time=\"")
                            .append(
                                    String.format(
                                            java.util.Locale.ROOT,
                                            "%.3f",
                                            tc.durationMs() / 1000.0))
                            .append("\">\n");
                    if ("SKIPPED".equals(tc.status())) {
                        sb.append("    <skipped message=\"")
                                .append(xmlEsc(tc.skipReason()))
                                .append("\"/>\n");
                    } else if (!"PASSED".equals(tc.status())) {
                        String tag =
                                ("FAILED".equals(tc.status())
                                                || "PARITY_DIVERGENCE".equals(tc.status()))
                                        ? "failure"
                                        : "error";
                        String msg =
                                tc.failures().isEmpty()
                                        ? tc.status()
                                        : tc.failures().get(0).message();
                        StringBuilder body = new StringBuilder();
                        for (FailureInfo fi : tc.failures()) {
                            body.append(fi.kind()).append(": ").append(fi.message()).append('\n');
                            if (!fi.diff().isEmpty()) {
                                body.append(fi.diff()).append('\n');
                            }
                        }
                        sb.append("    <")
                                .append(tag)
                                .append(" message=\"")
                                .append(xmlEsc(msg))
                                .append("\">")
                                .append(xmlEsc(body.toString()))
                                .append("</")
                                .append(tag)
                                .append(">\n");
                    }
                    sb.append("  </testcase>\n");
                }
            }
            sb.append("</testsuite>\n");
            Files.writeString(xmlFile, sb.toString(), StandardCharsets.UTF_8);
        }
    }

    private static String xmlEsc(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&apos;");
    }

    // ------------------------------------------------------------------ Terminal formatting

    public static String formatTerminal(RunSnapshot snap, boolean compact) {
        StringBuilder sb = new StringBuilder(512);
        for (FileReport f : snap.files()) {
            String icon =
                    switch (f.status()) {
                        case "PASSED" -> "[PASS]";
                        case "SKIPPED" -> "[SKIP]";
                        default -> "[FAIL]";
                    };
            if (!compact || !"PASSED".equals(f.status())) {
                sb.append(icon)
                        .append(' ')
                        .append(f.path())
                        .append(" (")
                        .append(f.durationMs())
                        .append(" ms)\n");
            }
            for (CompileErrorInfo ce : f.compileErrors()) {
                sb.append("  COMPILE ERROR: ").append(ce.message()).append('\n');
            }
            for (SuiteResult sr : f.suites()) {
                for (TestCaseResult tc : sr.tests()) {
                    if (!"PASSED".equals(tc.status()) && !"SKIPPED".equals(tc.status())) {
                        sb.append("  FAIL ").append(tc.id()).append('\n');
                        for (FailureInfo fi : tc.failures()) {
                            sb.append("    ")
                                    .append(fi.kind())
                                    .append(": ")
                                    .append(fi.message())
                                    .append('\n');
                            if (!fi.diff().isEmpty()) {
                                for (String dl : fi.diff().split("\n")) {
                                    sb.append("      ").append(dl).append('\n');
                                }
                            }
                            if (fi.property() != null) {
                                sb.append("      shrunk input: ")
                                        .append(fi.property().shrunkInput())
                                        .append(" (replay with --seed=")
                                        .append(fi.property().seed())
                                        .append(")\n");
                            }
                        }
                    }
                }
            }
        }
        RunSummary s = snap.summary();
        sb.append(snap.ok() ? "PASS: " : "FAIL: ")
                .append(s.passed())
                .append(" passed, ")
                .append(s.failed() + s.errored() + s.timedOut())
                .append(" failed, ")
                .append(s.skipped())
                .append(" skipped (")
                .append(s.files())
                .append(" files, ")
                .append(s.suites())
                .append(" suites, ")
                .append(s.assertionsPassed())
                .append(" assertions, ")
                .append(snap.durationMs())
                .append(" ms)");
        if (s.parityDivergences() > 0) {
            sb.append(" [").append(s.parityDivergences()).append(" parity divergence(s)]");
        }
        sb.append('\n');
        return sb.toString();
    }
}
