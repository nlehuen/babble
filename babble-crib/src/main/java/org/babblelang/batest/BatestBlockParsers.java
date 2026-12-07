package org.babblelang.batest;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import org.babblelang.common.BabbleFrame;

/**
 * Parses and evaluates {@code diagnostic} and {@code stacktrace} fenced golden blocks in {@code
 * .batest.md} specifications ({@code BIP062-D15}, {@code BIP062-P8}).
 */
public final class BatestBlockParsers {
    private static final Pattern OPT_LEVEL_TOKEN = Pattern.compile("^-O[012](?:,-O[012])*$");

    private BatestBlockParsers() {}

    /** Parses a {@code diagnostic} block body and optional {@code # diagnostic regex} directive. */
    static BatestFile.DiagnosticExpectation parseDiagnosticBlock(
            List<String> tokens,
            String rawBody,
            String sourceName,
            int headerLine,
            int optionsLine,
            int bodyStartLine,
            int closeLine) {
        boolean regex = false;
        for (String tok : tokens) {
            if ("regex".equals(tok) && !regex) {
                regex = true;
            } else {
                throw new IllegalArgumentException(
                        sourceName
                                + ":"
                                + optionsLine
                                + ": unexpected attribute '"
                                + tok
                                + "' on 'diagnostic' block (only 'regex' is supported)");
            }
        }
        String body = rawBody.strip();
        if (regex) {
            try {
                Pattern.compile(body, Pattern.MULTILINE | Pattern.DOTALL);
            } catch (PatternSyntaxException e) {
                throw new IllegalArgumentException(
                        sourceName
                                + ":"
                                + headerLine
                                + ": invalid regex in 'diagnostic' block: "
                                + e.getMessage(),
                        e);
            }
        }
        return new BatestFile.DiagnosticExpectation(
                body, regex, headerLine, bodyStartLine, closeLine);
    }

    /**
     * Parses a {@code stacktrace} block body and optional {@code # stacktrace -O1|-O2} directive.
     * An unqualified block compares logical frames (stripping {@code [inlined]}) across all modes;
     * an opt-level-qualified block compares exact frames including {@code [inlined]} markers.
     */
    static BatestFile.StacktraceExpectation parseStacktraceBlock(
            List<String> tokens,
            String rawBody,
            String sourceName,
            int headerLine,
            int optionsLine,
            int bodyStartLine,
            int closeLine) {
        Set<Integer> optLevels = new LinkedHashSet<>();
        for (String tok : tokens) {
            if (OPT_LEVEL_TOKEN.matcher(tok).matches() && optLevels.isEmpty()) {
                for (String part : tok.split(",")) {
                    if (!optLevels.add(Integer.parseInt(part.substring(2)))) {
                        throw new IllegalArgumentException(
                                sourceName
                                        + ":"
                                        + optionsLine
                                        + ": duplicate optimization level in '"
                                        + tok
                                        + "'");
                    }
                }
            } else {
                throw new IllegalArgumentException(
                        sourceName
                                + ":"
                                + optionsLine
                                + ": unexpected attribute '"
                                + tok
                                + "' on 'stacktrace' block (only '-O0|-O1|-O2' is supported)");
            }
        }
        return new BatestFile.StacktraceExpectation(
                optLevels, rawBody.strip(), headerLine, bodyStartLine, closeLine);
    }

    /** Formats {@code frames} as newline-separated {@code at <symbol> (<file>:<line>)} lines. */
    public static String formatStacktrace(List<BabbleFrame> frames, boolean includeInlinedTag) {
        if (frames == null || frames.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < frames.size(); i++) {
            if (i > 0) {
                sb.append('\n');
            }
            sb.append(frames.get(i).format(includeInlinedTag));
        }
        return sb.toString();
    }

    /** A golden mismatch for a {@code diagnostic} or {@code stacktrace} block. */
    public record GoldenMismatch(
            boolean isDiagnostic,
            int bodyStartLine,
            int bodyEndLine,
            boolean exact,
            String actual,
            String message) {}

    /**
     * Checks {@code diagnostic} and {@code stacktrace} expectations on {@code testCase} against
     * {@code outcome}.
     */
    public static List<GoldenMismatch> checkDiagnosticsAndStacktraces(
            BatestFile.BatestCase testCase,
            BatestRunner.CaseOutcome outcome,
            int activeOptLevel,
            boolean compiledMode) {
        List<GoldenMismatch> mismatches = new ArrayList<>();
        BatestFile.DiagnosticExpectation diagExp = testCase.expectedDiagnostic();
        if (diagExp != null) {
            String actual =
                    outcome.renderedDiagnostic() != null
                            ? outcome.renderedDiagnostic().strip()
                            : "";
            if (!diagExp.matches(actual)) {
                mismatches.add(
                        new GoldenMismatch(
                                true,
                                diagExp.bodyStartLine(),
                                diagExp.bodyEndLine(),
                                !diagExp.regex(),
                                actual,
                                "diagnostic mismatch (line "
                                        + diagExp.headerLine()
                                        + ") ==> expected:\n"
                                        + diagExp.expected()
                                        + "\n--- actual ---\n"
                                        + actual));
            }
        }
        for (BatestFile.StacktraceExpectation stExp : testCase.stacktraceExpectations()) {
            if (!stExp.appliesTo(activeOptLevel, compiledMode)) {
                continue;
            }
            String actual = formatStacktrace(outcome.frames(), stExp.isExactInlined());
            if (!stExp.expected().equals(actual)) {
                mismatches.add(
                        new GoldenMismatch(
                                false,
                                stExp.bodyStartLine(),
                                stExp.bodyEndLine(),
                                true,
                                actual,
                                "stacktrace mismatch ("
                                        + stExp.describe()
                                        + ", line "
                                        + stExp.headerLine()
                                        + ") ==> expected:\n"
                                        + stExp.expected()
                                        + "\n--- actual ---\n"
                                        + actual));
            }
        }
        return mismatches;
    }
}
