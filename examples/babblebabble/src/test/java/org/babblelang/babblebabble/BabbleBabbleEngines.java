package org.babblelang.babblebabble;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.babblelang.batest.BatestBlockParsers;
import org.babblelang.batest.BatestEngine;
import org.babblelang.batest.BatestFile;
import org.babblelang.batest.BatestOutcomeWriter;
import org.babblelang.batest.BatestOutcomeWriter.Status;
import org.babblelang.batest.BatestParser;
import org.babblelang.batest.BatestRunner;
import org.babblelang.batest.BatestShard;
import org.babblelang.engine.BabbleScriptEngine;

/**
 * What the two babblebabble engines ({@code interpreter-babble-jvm-o2} and {@code
 * interpreter-babble-wasm-o2}, {@code BIP067-I4}, {@code BIP095}) share: the corpus, the cases they
 * cannot judge and why, and how an outcome becomes a record.
 *
 * <p>babblebabble runs the portable {@code babble-syntax} front-end checker ({@code BIP095}) for
 * all in-scope static errors and warnings ({@code W0001}–{@code W0023}) under exact golden parity,
 * skipping only explicitly out-of-scope / {@code BIP095-D1}-deferred codes ({@code E0233}, {@code
 * E0309}, {@code E0310}, {@code E0502}–{@code E0510}) and cases that use Java interop or host-only
 * standard modules.
 */
final class BabbleBabbleEngines {
    static final Path BATEST_ROOT = BabbleBabblePaths.resolve("babble-tests/src/test/batest");

    /** Spec directories that are not part of the corpus ({@code BIP032} quarantine). */
    private static final String JAILBREAKS_DIR = "jailbreaks";

    /** Source fragments that need the JVM host or a host-only standard module. */
    private static final List<String> NON_PORTABLE =
            List.of(
                    "java.",
                    "javax.",
                    "org.babblelang.",
                    "axiom wasm.",
                    "import(\"std/fs\")",
                    "import(\"std/io\")",
                    "import(\"std/env\")",
                    "import(\"std/time\")",
                    "import(\"std/process\")",
                    "import(\"std/net\")",
                    "import(\"std/path\")",
                    "import(\"std/jvm");

    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private BabbleBabbleEngines() {}

    /** One case of the corpus. */
    record Entry(String relativePath, BatestFile file, BatestFile.BatestCase testCase) {}

    /**
     * The corpus cases of {@code -Dbatest.shard} (all of them by default) in files matching one of
     * the comma-separated {@code -Dbatest.filter} patterns, in file order.
     */
    static List<Entry> corpus() throws IOException {
        BatestShard shard = BatestShard.parse(System.getProperty("batest.shard", ""));
        String filter = System.getProperty("batest.filter", "");
        List<Path> files;
        try (Stream<Path> stream = Files.walk(BATEST_ROOT)) {
            files =
                    stream.filter(p -> p.toString().endsWith(".batest.md"))
                            .filter(p -> !BATEST_ROOT.relativize(p).startsWith(JAILBREAKS_DIR))
                            .sorted()
                            .toList();
        }
        List<Entry> entries = new ArrayList<>();
        for (Path p : files) {
            String rel = BATEST_ROOT.relativize(p).toString().replace('\\', '/');
            if (!filter.isEmpty() && Stream.of(filter.split(",")).noneMatch(rel::contains)) {
                continue;
            }
            BatestFile bf = BatestParser.parse(p, rel);
            for (BatestFile.BatestCase c : bf.cases()) {
                if (shard.matchesCase(rel, c.index())) {
                    entries.add(new Entry(rel, bf, c));
                }
            }
        }
        return entries;
    }

    /**
     * Why babblebabble cannot judge {@code entry}, given the reference interpreter's outcome, or
     * {@code null} when it can.
     */
    static String skipReason(Entry entry, BatestRunner.CaseOutcome reference) {
        BatestFile.BatestCase c = entry.testCase();
        boolean expectsError =
                c.expectedError() != null
                        || (c.expectedDiagnostic() != null
                                && !c.expectedDiagnostic().expectsWarningOnly())
                        || !c.stacktraceExpectations().isEmpty();
        if (reference.kind() == BatestRunner.Kind.INTERNAL_CRASH) {
            return "the reference interpreter crashes";
        }
        if (expectsError
                && reference.kind() == BatestRunner.Kind.USER_ERROR
                && reference.frames().isEmpty()) {
            if (!isPortableStaticError(reference.renderedDiagnostic())) {
                return "expects an error outside the portable checker's scope";
            }
        }
        String token = nonPortableToken(entry);
        return token == null ? null : nonPortableReason(token);
    }

    private static final Pattern DIAG_CODE = Pattern.compile("error\\[(E\\d{4})]");

    /**
     * Whether every error code in {@code renderedDiagnostic} is an in-scope portable static error
     * ({@code BIP095}): unlocks all {@code E00xx}–{@code E0501} except explicitly deferred/host
     * codes ({@code E0233}, {@code E0309}, {@code E0310}, {@code E0502}–{@code E0510}).
     */
    private static boolean isPortableStaticError(String renderedDiagnostic) {
        if (renderedDiagnostic == null || renderedDiagnostic.isEmpty()) {
            return false;
        }
        var m = DIAG_CODE.matcher(renderedDiagnostic);
        boolean found = false;
        while (m.find()) {
            found = true;
            String code = m.group(1);
            boolean deferred =
                    switch (code) {
                        case "E0233",
                                "E0309",
                                "E0310",
                                "E0502",
                                "E0503",
                                "E0504",
                                "E0505",
                                "E0506",
                                "E0507",
                                "E0508",
                                "E0509",
                                "E0510" ->
                                true;
                        default -> code.startsWith("E06");
                    };
            if (deferred) {
                return false;
            }
        }
        return found;
    }

    /** The skip reason of a case whose sources contain {@code token} ({@link #NON_PORTABLE}). */
    static String nonPortableReason(String token) {
        return switch (token) {
            case "java.", "javax." -> "uses Java classes";
            case "org.babblelang." -> "uses Babble's own Java classes";
            case "axiom wasm." -> "declares Wasm axioms";
            default -> "imports " + token;
        };
    }

    private static String nonPortableToken(Entry entry) {
        StringBuilder combined = new StringBuilder(entry.file().preamble());
        entry.testCase().inputs().forEach(s -> combined.append('\n').append(s));
        for (Map<String, String> modules :
                List.of(entry.file().modules(), entry.testCase().caseModules())) {
            modules.values().forEach(s -> combined.append('\n').append(s));
        }
        String text = combined.toString();
        for (String token : NON_PORTABLE) {
            if (text.contains(token)) {
                return token.startsWith("import(") ? token.substring(8, token.length() - 2) : token;
            }
        }
        return null;
    }

    /** The reference interpreter's outcome of {@code entry}. */
    static BatestRunner.CaseOutcome reference(Entry entry) {
        return BatestRunner.run(entry.file(), entry.testCase(), BabbleScriptEngine.Mode.INTERPRET);
    }

    /** Evaluates behavioral + exact static golden diagnostic parity ({@code BIP095-D8}). */
    static String evaluate(Entry entry, BatestRunner.CaseOutcome outcome) {
        String mismatch = BatestRunner.evaluateBehavioral(entry.testCase(), outcome);
        if (mismatch != null) {
            return mismatch;
        }
        var expDiag = entry.testCase().expectedDiagnostic();
        if (expDiag != null && isStaticDiagnosticCheck(expDiag, outcome)) {
            for (BatestBlockParsers.GoldenMismatch gm :
                    BatestBlockParsers.checkDiagnosticsAndStacktraces(
                            entry.testCase(), outcome, -1, false)) {
                if (gm.isDiagnostic()) {
                    return gm.message();
                }
            }
        }
        return null;
    }

    private static boolean isStaticDiagnosticCheck(
            BatestFile.DiagnosticExpectation expDiag, BatestRunner.CaseOutcome outcome) {
        if (outcome.compileTimeError() || outcome.hasCompilerWarnings() || expDiag.hasWarnings()) {
            return true;
        }
        String raw = expDiag.expected();
        return raw == null || !raw.contains("error[E06");
    }

    /** The record of {@code outcome} judged against {@code entry}'s expectations. */
    static void record(
            BatestOutcomeWriter writer,
            BatestEngine engine,
            Entry entry,
            BatestRunner.CaseOutcome outcome,
            double durationMs) {
        String mismatch = evaluate(entry, outcome);
        writer.write(
                engine,
                entry.relativePath(),
                entry.testCase(),
                mismatch == null ? Status.PASS : Status.FAIL,
                mismatch == null ? null : oneLine(mismatch),
                durationMs,
                mismatch == null ? null : cause(failureCause(entry, outcome, mismatch)));
    }

    /** The record field that lets the engine gate check a declared skip's reason. */
    private static Map<String, Object> cause(String cause) {
        return Map.of(BatestOutcomeWriter.CAUSE, cause);
    }

    /** A line of {@link BatestRunner#evaluateBehavioral} about something else than warnings. */
    private static final Pattern BEHAVIORAL_MISMATCH =
            Pattern.compile(
                    "(?m)^(expected (success|error|runtime error)|error (mismatch|block)"
                            + "|stdout mismatch|stderr mismatch|INTERNAL_CRASH)");

    /** The run-time errors of a program that needs the tensor runtime, which only Java has. */
    private static final Pattern NO_TENSOR_RUNTIME =
            Pattern.compile("^(Unknown core collection: tensor|No such member: \\w+ on tensor)$");

    /**
     * Why {@code entry} fails, in the words its {@code skip} declaration must use ({@code
     * BIP067-D3}). {@code mismatch} is what {@link #evaluate} says about it.
     */
    static String failureCause(Entry entry, BatestRunner.CaseOutcome outcome, String mismatch) {
        var expected = entry.testCase().expectedDiagnostic();
        boolean expectsStaticError =
                entry.testCase().expectedError() == null
                        && expected != null
                        && !expected.expectsWarningOnly()
                        && (expected.expected() == null
                                || !expected.expected().contains("error[E06"));
        if (outcome.compileTimeError()) {
            return expectsStaticError
                    ? "reports a different diagnostic"
                    : "rejects a valid program";
        }
        if (expectsStaticError) {
            return "accepts an invalid program";
        }
        if (outcome.error() != null && NO_TENSOR_RUNTIME.matcher(outcome.error()).find()) {
            return "has no tensor runtime";
        }
        return BEHAVIORAL_MISMATCH.matcher(mismatch).find()
                ? "behaves differently at run time"
                : "reports a different diagnostic";
    }

    /** The reason of a record of a case that did not run because of its own declared skip. */
    static final String DECLARED = "declared";

    /**
     * A record of {@code status} with {@code reason} for a case that has no outcome: it was not
     * run, outlived the timeout or crashed its host.
     */
    static void record(
            BatestOutcomeWriter writer,
            BatestEngine engine,
            Entry entry,
            Status status,
            String reason) {
        String cause =
                switch (status) {
                    case SKIP -> reason.equals(DECLARED) ? null : reason;
                    case FAIL -> reason.startsWith("timeout") ? "hangs" : "crashes the host";
                    case PASS -> null;
                };
        writer.write(
                engine,
                entry.relativePath(),
                entry.testCase(),
                status,
                reason,
                0.0,
                cause == null ? null : cause(cause));
    }

    /** The first line of {@code text}, whitespace collapsed, at most 200 characters. */
    static String oneLine(String text) {
        String first = text.strip().lines().findFirst().orElse("");
        String line = WHITESPACE.matcher(first).replaceAll(" ");
        return line.length() <= 200 ? line : line.substring(0, 197) + "...";
    }

    /**
     * Whether the declared skip of {@code engine} on {@code entry} says the case must not run (it
     * hangs or exhausts the host): the runner then reports {@code skip} with reason {@code
     * declared} without running it ({@code BIP067-D3}).
     */
    static boolean mustNotRun(Entry entry, BatestEngine engine) {
        String declared = entry.file().skipReason(entry.testCase(), engine);
        return declared != null && (declared.contains("timeout") || declared.contains("hangs"));
    }
}
