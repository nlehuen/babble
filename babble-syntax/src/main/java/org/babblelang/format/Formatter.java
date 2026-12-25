package org.babblelang.format;

import javax.script.ScriptException;

/**
 * Thin Java facade over the pure-Babble code formatter ({@code babble/format/formatter.ba}),
 * precompiled to {@code -O2} JVM bytecode in {@code babble-syntax}.
 */
public final class Formatter {
    private Formatter() {}

    /** Formats {@code source} using {@code "<input>"} as the diagnostic source name. */
    public static String format(String source) throws ScriptException {
        return format(source, "<input>");
    }

    /**
     * Formats Babble source code, enforcing {@code BIP084} {@code #@} directives and {@code
     * BIP084-D7} semantic self-verification.
     *
     * @param sourceName the name of the text in error messages
     * @throws ScriptException on a lexical, syntax, or {@code #@} formatter-directive error
     * @throws IllegalStateException if self-verification detects that formatting would alter code
     *     semantics
     */
    public static String format(String source, String sourceName) throws ScriptException {
        String name = sourceName != null ? sourceName : "<input>";
        BabbleFormatHost.FormatOutcome outcome = BabbleFormatHost.formatDetailed(source, name);
        if (outcome.internalBug()) {
            throw new IllegalStateException(outcome.errorMessage());
        }
        if (outcome.formatted() == null) {
            throw new ScriptException(
                    outcome.errorMessage(), name, outcome.errorLine(), outcome.errorColumn());
        }
        return outcome.formatted();
    }

    /**
     * Formats only lines {@code [startLine..endLine]} (0-based inclusive) while preserving the rest
     * of the file ({@code BIP086-P8}).
     */
    public static String formatRange(String source, int startLine, int endLine) {
        return BabbleFormatHost.formatRangePureBabble(source, startLine, endLine);
    }
}
