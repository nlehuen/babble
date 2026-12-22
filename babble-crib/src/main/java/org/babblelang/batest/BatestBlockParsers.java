package org.babblelang.batest;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.babblelang.common.BabbleFrame;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.DiagnosticRenderer;
import org.babblelang.diagnostics.Severity;
import org.babblelang.diagnostics.SourceLookup;
import org.babblelang.engine.DiagnosticScriptException;
import org.babblelang.engine.TypeCheckException;

/**
 * Parses and evaluates {@code diagnostic} and {@code stacktrace} fenced golden blocks in {@code
 * .batest.md} specifications ({@code BIP062-D15}, {@code BIP062-I8}).
 */
public final class BatestBlockParsers {
    private static final Pattern OPT_LEVEL_TOKEN = Pattern.compile("^-O[012](?:,-O[012])*$");

    private BatestBlockParsers() {}

    /**
     * Parses a {@code diagnostic} block body. Options (such as {@code # diagnostic regex}) are not
     * supported; {@code diagnostic} expectations are always exact {@code RICH_PLAIN} goldens.
     */
    static BatestFile.DiagnosticExpectation parseDiagnosticBlock(
            List<String> tokens,
            String rawBody,
            String sourceName,
            int headerLine,
            int optionsLine,
            int bodyStartLine,
            int closeLine) {
        if (!tokens.isEmpty()) {
            throw new IllegalArgumentException(
                    sourceName
                            + ":"
                            + optionsLine
                            + ": unexpected attribute '"
                            + tokens.get(0)
                            + "' on 'diagnostic' block (options are not supported on 'diagnostic'"
                            + " blocks)");
        }
        return new BatestFile.DiagnosticExpectation(
                rawBody.strip(), headerLine, bodyStartLine, closeLine);
    }

    /**
     * Computes the effective line count for {@code BatestParser.MAX_FILE_LINES} by excluding {@code
     * # skip ...} lines inside {@code babble} fences, entire {@code skip} blocks (plus one optional
     * trailing blank line), and {@code diagnostic} block bodies (keeping their fences counted).
     */
    static int countEffectiveFileLines(
            String[] lines,
            int initialLineCount,
            boolean hasTrailingEmpty,
            Pattern fenceOpen,
            Pattern skipLine) {
        int lineCount = initialLineCount;
        int effectiveLen = hasTrailingEmpty ? lines.length - 1 : lines.length;
        for (int i = 0; i < effectiveLen; i++) {
            Matcher open = fenceOpen.matcher(lines[i]);
            if (!open.matches()) {
                continue;
            }
            int fenceLen = open.group(1).length();
            String kind = open.group(2);
            int closeIdx = -1;
            for (int j = i + 1; j < effectiveLen; j++) {
                if (isClosingFence(lines[j], fenceLen)) {
                    closeIdx = j;
                    break;
                }
            }
            if (closeIdx < 0) {
                break;
            }
            if ("babble".equals(kind)) {
                for (int k = i + 1; k < closeIdx; k++) {
                    if (skipLine.matcher(lines[k]).matches()) {
                        lineCount--;
                    }
                }
                i = closeIdx;
            } else if ("skip".equals(kind)) {
                int endIdx = closeIdx;
                if (endIdx + 1 < effectiveLen && lines[endIdx + 1].isBlank()) {
                    endIdx++;
                }
                lineCount -= endIdx - i + 1;
                i = endIdx;
            } else if ("diagnostic".equals(kind)) {
                lineCount -= Math.max(0, closeIdx - i - 1);
                i = closeIdx;
            } else {
                i = closeIdx;
            }
        }
        return lineCount;
    }

    static boolean isClosingFence(String line, int minBackticks) {
        int i = 0;
        while (i < line.length() && i < 3 && line.charAt(i) == ' ') {
            i++;
        }
        int ticks = 0;
        while (i < line.length() && line.charAt(i) == '`') {
            ticks++;
            i++;
        }
        if (ticks < minBackticks) {
            return false;
        }
        while (i < line.length()) {
            char c = line.charAt(i);
            if (c != ' ' && c != '\t') {
                return false;
            }
            i++;
        }
        return true;
    }

    /** Returns {@code true} if any diagnostic in {@code diags} has {@link Severity#WARNING}. */
    public static boolean hasCompilerWarnings(List<Diagnostic> diags) {
        if (diags == null || diags.isEmpty()) {
            return false;
        }
        for (Diagnostic d : diags) {
            if (d.severity() == Severity.WARNING) {
                return true;
            }
        }
        return false;
    }

    /**
     * Combines front-end {@code captured} diagnostics with any diagnostics attached to {@code t}.
     * For {@link TypeCheckException}, {@code captured} already holds warnings followed by errors in
     * {@code EngineDiagnostics.report} order; for {@code ParseFailure}/{@code AnalysisException},
     * preserves {@code captured} and appends non-duplicate diagnostics from {@code t}.
     */
    public static List<Diagnostic> combineCompileDiagnostics(
            List<Diagnostic> captured, Throwable t) {
        List<Diagnostic> fromEx =
                t instanceof DiagnosticScriptException dse ? dse.diagnostics() : List.of();
        if (t instanceof TypeCheckException) {
            if (captured != null && !captured.isEmpty()) {
                return List.copyOf(captured);
            }
            return fromEx;
        }
        if ((captured == null || captured.isEmpty()) && fromEx.isEmpty()) {
            return List.of();
        }
        Set<Diagnostic> combined = new LinkedHashSet<>();
        if (captured != null) {
            combined.addAll(captured);
        }
        combined.addAll(fromEx);
        return List.copyOf(combined);
    }

    /**
     * Renders {@code diagnostics} with {@link DiagnosticRenderer.Options#RICH_PLAIN} and appends
     * any non-blank {@code suppressedSummaries} on new lines.
     */
    public static String renderRichPlain(
            List<Diagnostic> diagnostics, SourceLookup lookup, List<String> suppressedSummaries) {
        boolean hasDiags = diagnostics != null && !diagnostics.isEmpty();
        boolean hasSummaries =
                suppressedSummaries != null
                        && suppressedSummaries.stream().anyMatch(s -> s != null && !s.isBlank());
        if (!hasDiags && !hasSummaries) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        if (hasDiags) {
            sb.append(
                    DiagnosticRenderer.renderAll(
                            diagnostics, lookup, DiagnosticRenderer.Options.RICH_PLAIN));
        }
        if (suppressedSummaries != null) {
            for (String summary : suppressedSummaries) {
                if (summary != null && !summary.isBlank()) {
                    if (!sb.isEmpty()) {
                        sb.append('\n');
                    }
                    sb.append(summary.strip());
                }
            }
        }
        return sb.toString();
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
                                true,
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

    /**
     * Checks {@code diagnostic} and {@code stacktrace} expectations on Wasm, skipping {@code
     * diagnostic} checks only on Wasm runtime errors that carry no captured front-end diagnostic.
     */
    public static List<GoldenMismatch> checkWasmDiagnosticsAndStacktraces(
            BatestFile.BatestCase testCase, BatestRunner.CaseOutcome outcome, int activeOptLevel) {
        return checkWasmDiagnosticsAndStacktraces(testCase, outcome, activeOptLevel, true);
    }

    /**
     * Checks {@code diagnostic} and (when {@code checkStacktraces} is {@code true}) {@code
     * stacktrace} expectations on Wasm, skipping {@code diagnostic} checks only on Wasm runtime
     * errors that carry no captured front-end diagnostic.
     */
    public static List<GoldenMismatch> checkWasmDiagnosticsAndStacktraces(
            BatestFile.BatestCase testCase,
            BatestRunner.CaseOutcome outcome,
            int activeOptLevel,
            boolean checkStacktraces) {
        List<GoldenMismatch> mismatches = new ArrayList<>();
        BatestFile.DiagnosticExpectation diagExp = testCase.expectedDiagnostic();
        if (diagExp != null) {
            String actual =
                    outcome.renderedDiagnostic() != null
                            ? outcome.renderedDiagnostic().strip()
                            : "";
            boolean skipWasmRuntimeDiag =
                    !outcome.compileTimeError()
                            && outcome.kind() == BatestRunner.Kind.USER_ERROR
                            && actual.isEmpty()
                            && !diagExp.expectsWarningOnly();
            if (!skipWasmRuntimeDiag && !diagExp.matches(actual)) {
                mismatches.add(
                        new GoldenMismatch(
                                true,
                                diagExp.bodyStartLine(),
                                diagExp.bodyEndLine(),
                                true,
                                actual,
                                "diagnostic mismatch (line "
                                        + diagExp.headerLine()
                                        + ") ==> expected:\n"
                                        + diagExp.expected()
                                        + "\n--- actual ---\n"
                                        + actual));
            }
        }
        if (checkStacktraces) {
            for (BatestFile.StacktraceExpectation stExp : testCase.stacktraceExpectations()) {
                if (!stExp.appliesTo(activeOptLevel, true)) {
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
        }
        return mismatches;
    }
}
