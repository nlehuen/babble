package org.babblelang.diagnostics;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.babblelang.common.BabbleFrame;
import org.babblelang.common.SourceSpan;
import org.babblelang.runtime.jvm.BabbleStackTrace;
import org.babblelang.runtime.jvm.RuntimeDiagnosticFormat;

/**
 * Rust-style multi-span source-excerpt, plain, and NDJSON diagnostic renderer ({@code BIP062-D11},
 * {@code BIP062-D12}).
 */
public final class DiagnosticRenderer {
    private static final String ANSI_RESET = "\u001B[0m";
    private static final String ANSI_BOLD_RED = "\u001B[1;31m";
    private static final String ANSI_BOLD_YELLOW = "\u001B[1;33m";
    private static final String ANSI_BOLD_BLUE = "\u001B[1;34m";
    private static final String ANSI_BOLD_CYAN = "\u001B[1;36m";
    private static final String ANSI_BOLD = "\u001B[1m";

    private static final int MAX_BRIDGE_GAP = 3;
    private static final int MAX_MULTILINE_UNELIDED = 6;

    /** Rendering knobs for {@link DiagnosticRenderer}. */
    public record Options(
            DiagnosticFormat format,
            boolean ansiColor,
            boolean showExplainHint,
            boolean showInlinedTag) {

        public static final Options RICH_PLAIN =
                new Options(DiagnosticFormat.RICH, false, false, true);
        public static final Options PLAIN = new Options(DiagnosticFormat.PLAIN, false, false, true);
        public static final Options JSON = new Options(DiagnosticFormat.JSON, false, false, true);

        public Options {
            format = format != null ? format : DiagnosticFormat.RICH;
        }
    }

    private DiagnosticRenderer() {}

    /** Renders a single diagnostic with optional stack frames. */
    public static String render(
            Diagnostic diag, SourceLookup sources, List<BabbleFrame> frames, Options options) {
        Objects.requireNonNull(diag, "diag");
        Options opts = options != null ? options : Options.RICH_PLAIN;
        SourceLookup lookup = sources != null ? sources : SourceLookup.EMPTY;
        return switch (opts.format()) {
            case PLAIN -> renderPlain(diag, frames, opts.showInlinedTag());
            case JSON -> renderJson(diag, frames);
            case RICH -> renderRich(diag, lookup, frames, opts, opts.showExplainHint());
        };
    }

    /**
     * Renders a list of diagnostics, deduplicating {@code --explain <CODE>} notes across
     * diagnostics that share the same error code.
     */
    public static String renderAll(
            List<Diagnostic> diagnostics, SourceLookup sources, Options options) {
        if (diagnostics == null || diagnostics.isEmpty()) {
            return "";
        }
        Options opts = options != null ? options : Options.RICH_PLAIN;
        SourceLookup lookup = sources != null ? sources : SourceLookup.EMPTY;
        Set<DiagnosticCode> explainedCodes = new HashSet<>();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < diagnostics.size(); i++) {
            Diagnostic d = diagnostics.get(i);
            if (i > 0) {
                sb.append(opts.format() == DiagnosticFormat.RICH ? "\n\n" : "\n");
            }
            boolean showExplain =
                    opts.showExplainHint() && d.code() != null && explainedCodes.add(d.code());
            String rendered =
                    switch (opts.format()) {
                        case PLAIN -> renderPlain(d, List.of(), opts.showInlinedTag());
                        case JSON -> renderJson(d, List.of());
                        case RICH -> renderRich(d, lookup, List.of(), opts, showExplain);
                    };
            sb.append(rendered);
        }
        return sb.toString();
    }

    private static String renderPlain(
            Diagnostic diag, List<BabbleFrame> frames, boolean showInlinedTag) {
        StringBuilder sb = new StringBuilder();
        sb.append(diag.plainLine());
        if (frames != null && !frames.isEmpty()) {
            sb.append('\n').append(BabbleStackTrace.formatFrames(frames, showInlinedTag));
        }
        return sb.toString();
    }

    private static String renderJson(Diagnostic diag, List<BabbleFrame> frames) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"code\":")
                .append(
                        RuntimeDiagnosticFormat.jsonStr(
                                diag.code() != null ? diag.code().code() : null));
        sb.append(",\"severity\":")
                .append(RuntimeDiagnosticFormat.jsonStr(diag.severity().richLabel()));
        sb.append(",\"category\":")
                .append(
                        RuntimeDiagnosticFormat.jsonStr(
                                diag.code() != null ? diag.code().category().jsonName() : "type"));
        sb.append(",\"message\":").append(RuntimeDiagnosticFormat.jsonStr(diag.message()));
        sb.append(",\"primary\":");
        appendJsonSpan(sb, diag.primary());
        sb.append(",\"secondary\":[");
        for (int i = 0; i < diag.secondary().size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            appendJsonSpan(sb, diag.secondary().get(i));
        }
        sb.append("],\"notes\":[");
        for (int i = 0; i < diag.notes().size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(RuntimeDiagnosticFormat.jsonStr(diag.notes().get(i)));
        }
        sb.append("],\"helps\":[");
        for (int i = 0; i < diag.helps().size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(RuntimeDiagnosticFormat.jsonStr(diag.helps().get(i)));
        }
        sb.append("],\"frames\":[");
        if (frames != null) {
            for (int i = 0; i < frames.size(); i++) {
                BabbleFrame f = frames.get(i);
                if (i > 0) {
                    sb.append(',');
                }
                sb.append("{\"module\":").append(RuntimeDiagnosticFormat.jsonStr(f.moduleName()));
                sb.append(",\"symbol\":").append(RuntimeDiagnosticFormat.jsonStr(f.symbolName()));
                sb.append(",\"line\":").append(f.line());
                sb.append(",\"inlined\":").append(f.inlined()).append('}');
            }
        }
        sb.append("]}");
        return sb.toString();
    }

    private static void appendJsonSpan(StringBuilder sb, LabeledSpan ls) {
        if (ls == null || !ls.span().hasLocation()) {
            sb.append("null");
            return;
        }
        SourceSpan sp = ls.span();
        sb.append("{\"file\":").append(RuntimeDiagnosticFormat.jsonStr(sp.sourceName()));
        sb.append(",\"line\":").append(sp.line());
        sb.append(",\"column\":").append(sp.column());
        sb.append(",\"endLine\":").append(sp.endLine() > 0 ? sp.endLine() : sp.line());
        sb.append(",\"endColumn\":").append(sp.endColumn());
        sb.append(",\"label\":").append(RuntimeDiagnosticFormat.jsonStr(ls.label()));
        sb.append('}');
    }

    private static String renderRich(
            Diagnostic diag,
            SourceLookup lookup,
            List<BabbleFrame> frames,
            Options opts,
            boolean showExplain) {
        boolean ansi = opts.ansiColor();
        String sevColor = diag.severity() == Severity.WARNING ? ANSI_BOLD_YELLOW : ANSI_BOLD_RED;
        StringBuilder sb = new StringBuilder();

        // Header: error[E0201]: message
        if (ansi) {
            sb.append(sevColor);
        }
        sb.append(diag.severity().richLabel());
        if (diag.code() != null) {
            sb.append('[').append(diag.code().code()).append(']');
        }
        if (ansi) {
            sb.append(ANSI_RESET).append(ANSI_BOLD);
        }
        sb.append(": ").append(diag.message());
        if (ansi) {
            sb.append(ANSI_RESET);
        }

        // Group spans by sourceName (primary file first, then cross-file secondaries in order).
        Map<String, List<LabeledSpan>> byFile = new LinkedHashMap<>();
        SourceSpan primarySpan = diag.primarySpan();
        int maxLine = 1;
        if (primarySpan.hasLocation() && primarySpan.sourceName() != null) {
            byFile.computeIfAbsent(primarySpan.sourceName(), k -> new ArrayList<>())
                    .add(diag.primary());
            maxLine = Math.max(maxLine, Math.max(primarySpan.line(), primarySpan.endLine()));
        }
        for (LabeledSpan sec : diag.secondary()) {
            SourceSpan sp = sec.span();
            if (sp.hasLocation() && sp.sourceName() != null) {
                byFile.computeIfAbsent(sp.sourceName(), k -> new ArrayList<>()).add(sec);
                maxLine = Math.max(maxLine, Math.max(sp.line(), sp.endLine()));
            }
        }

        int gutter = Math.max(2, Integer.toString(maxLine).length());
        String pad = " ".repeat(gutter);
        boolean renderedSourceBlock = false;
        boolean hasFooter = !diag.helps().isEmpty() || !diag.notes().isEmpty() || showExplain;

        int fileIdx = 0;
        for (Map.Entry<String, List<LabeledSpan>> entry : byFile.entrySet()) {
            String fileName = entry.getKey();
            List<LabeledSpan> spans = entry.getValue();
            LabeledSpan headerSpan = spans.get(0);
            SourceSpan hsp = headerSpan.span();

            if (fileIdx > 0 && renderedSourceBlock) {
                sb.append('\n').append(pad);
                appendGutterBar(sb, ansi);
            }
            sb.append('\n').append(pad);
            if (ansi) {
                sb.append(ANSI_BOLD_BLUE);
            }
            sb.append(fileIdx == 0 ? "--> " : "::: ");
            if (ansi) {
                sb.append(ANSI_RESET);
            }
            sb.append(fileName).append(':').append(hsp.line());
            if (hsp.hasColumn()) {
                sb.append(':').append(hsp.column());
            }

            Optional<String> textOpt = lookup.sourceText(fileName);
            if (textOpt.isPresent()) {
                String[] lines = splitLines(textOpt.get());
                if (renderFileSpans(sb, lines, spans, gutter, pad, sevColor, ansi)) {
                    renderedSourceBlock = true;
                }
            }
            fileIdx++;
        }

        if (hasFooter && renderedSourceBlock) {
            sb.append('\n').append(pad);
            appendGutterBar(sb, ansi);
        }

        for (String help : diag.helps()) {
            sb.append('\n').append(pad).append(' ');
            if (ansi) {
                sb.append(ANSI_BOLD_CYAN);
            }
            sb.append("= help:");
            if (ansi) {
                sb.append(ANSI_RESET);
            }
            sb.append(' ').append(help);
        }
        for (String note : diag.notes()) {
            sb.append('\n').append(pad).append(' ');
            if (ansi) {
                sb.append(ANSI_BOLD_BLUE);
            }
            sb.append("= note:");
            if (ansi) {
                sb.append(ANSI_RESET);
            }
            sb.append(' ').append(note);
        }
        if (showExplain && diag.code() != null) {
            sb.append('\n').append(pad).append(' ');
            if (ansi) {
                sb.append(ANSI_BOLD_BLUE);
            }
            sb.append("= note:");
            if (ansi) {
                sb.append(ANSI_RESET);
            }
            sb.append(" run 'babble --explain ")
                    .append(diag.code().code())
                    .append("' for more details");
        }

        if (frames != null && !frames.isEmpty()) {
            sb.append('\n').append(BabbleStackTrace.formatFrames(frames, opts.showInlinedTag()));
        }
        return sb.toString();
    }

    private static boolean renderFileSpans(
            StringBuilder sb,
            String[] lines,
            List<LabeledSpan> spans,
            int gutter,
            String pad,
            String sevColor,
            boolean ansi) {
        List<LabeledSpan> valid = new ArrayList<>();
        for (LabeledSpan ls : spans) {
            int ln = ls.span().line();
            if (ln >= 1 && ln <= lines.length) {
                valid.add(ls);
            }
        }
        if (valid.isEmpty()) {
            return false;
        }
        valid.sort(
                Comparator.comparingInt((LabeledSpan ls) -> ls.span().line())
                        .thenComparingInt(ls -> ls.span().column())
                        .thenComparingInt(ls -> ls.style() == LabelStyle.PRIMARY ? 0 : 1));

        sb.append('\n').append(pad);
        appendGutterBar(sb, ansi);

        int prevRenderedLine = -1;
        for (int i = 0; i < valid.size(); i++) {
            LabeledSpan ls = valid.get(i);
            SourceSpan sp = ls.span();
            int startLine = sp.line();
            int endLine =
                    sp.endLine() >= startLine && sp.endLine() <= lines.length
                            ? sp.endLine()
                            : startLine;

            if (prevRenderedLine > 0 && startLine > prevRenderedLine) {
                int gap = startLine - prevRenderedLine - 1;
                if (gap > 0 && gap <= MAX_BRIDGE_GAP) {
                    for (int l = prevRenderedLine + 1; l < startLine; l++) {
                        appendSourceLine(sb, l, lines[l - 1], gutter, ansi);
                    }
                } else if (gap > MAX_BRIDGE_GAP) {
                    sb.append('\n').append("...");
                }
            }

            if (endLine == startLine) {
                if (startLine != prevRenderedLine) {
                    appendSourceLine(sb, startLine, lines[startLine - 1], gutter, ansi);
                }
                appendSingleLineUnderline(sb, lines[startLine - 1], ls, pad, sevColor, ansi);
                prevRenderedLine = startLine;
            } else {
                renderMultiLineSpan(sb, lines, ls, startLine, endLine, gutter, pad, sevColor, ansi);
                prevRenderedLine = endLine;
            }
        }
        return true;
    }

    private static void renderMultiLineSpan(
            StringBuilder sb,
            String[] lines,
            LabeledSpan ls,
            int startLine,
            int endLine,
            int gutter,
            String pad,
            String sevColor,
            boolean ansi) {
        String accent = ls.style() == LabelStyle.PRIMARY ? sevColor : ANSI_BOLD_BLUE;
        char marker = ls.style() == LabelStyle.PRIMARY ? '^' : '-';
        int spanLines = endLine - startLine + 1;
        boolean elide = spanLines > MAX_MULTILINE_UNELIDED;
        int headEnd = elide ? startLine + 1 : endLine;
        int tailStart = elide ? endLine - 1 : endLine + 1;

        for (int l = startLine; l <= headEnd; l++) {
            appendMultiLineSourceRow(sb, l, lines[l - 1], gutter, accent, ansi);
        }
        if (elide) {
            sb.append('\n').append(pad);
            appendGutterBar(sb, ansi);
            sb.append(' ');
            if (ansi) {
                sb.append(accent);
            }
            sb.append("...");
            if (ansi) {
                sb.append(ANSI_RESET);
            }
            for (int l = tailStart; l <= endLine; l++) {
                appendMultiLineSourceRow(sb, l, lines[l - 1], gutter, accent, ansi);
            }
        }

        // Closing underline with label
        sb.append('\n').append(pad);
        appendGutterBar(sb, ansi);
        sb.append(' ');
        if (ansi) {
            sb.append(accent);
        }
        sb.append('|').append(marker);
        if (!ls.label().isEmpty()) {
            sb.append(' ').append(ls.label());
        }
        if (ansi) {
            sb.append(ANSI_RESET);
        }
    }

    private static void appendMultiLineSourceRow(
            StringBuilder sb,
            int lineNum,
            String rawLine,
            int gutter,
            String accent,
            boolean ansi) {
        sb.append('\n');
        if (ansi) {
            sb.append(ANSI_BOLD_BLUE);
        }
        sb.append(String.format("%" + gutter + "d", lineNum)).append(" | ");
        if (ansi) {
            sb.append(accent);
        }
        sb.append("| ");
        if (ansi) {
            sb.append(ANSI_RESET);
        }
        sb.append(RuntimeDiagnosticFormat.expandTabs(rawLine));
    }

    private static void appendSourceLine(
            StringBuilder sb, int lineNum, String rawLine, int gutter, boolean ansi) {
        sb.append('\n');
        if (ansi) {
            sb.append(ANSI_BOLD_BLUE);
        }
        sb.append(String.format("%" + gutter + "d", lineNum)).append(" | ");
        if (ansi) {
            sb.append(ANSI_RESET);
        }
        sb.append(RuntimeDiagnosticFormat.expandTabs(rawLine));
    }

    private static void appendSingleLineUnderline(
            StringBuilder sb,
            String rawLine,
            LabeledSpan ls,
            String pad,
            String sevColor,
            boolean ansi) {
        SourceSpan sp = ls.span();
        String expanded = RuntimeDiagnosticFormat.expandTabs(rawLine);
        int startDisp;
        int len;
        if (sp.hasColumn()) {
            startDisp = RuntimeDiagnosticFormat.displayCol(rawLine, sp.column());
            int endCol =
                    sp.endLine() == sp.line() && sp.endColumn() >= sp.column()
                            ? sp.endColumn()
                            : sp.column();
            int endDisp = RuntimeDiagnosticFormat.displayCol(rawLine, endCol);
            len = Math.max(1, endDisp - startDisp + 1);
        } else {
            int firstNonWs = 0;
            while (firstNonWs < expanded.length()
                    && Character.isWhitespace(expanded.charAt(firstNonWs))) {
                firstNonWs++;
            }
            int trimmedLen = expanded.stripTrailing().length();
            startDisp = firstNonWs;
            len = Math.max(1, trimmedLen - firstNonWs);
        }

        sb.append('\n').append(pad);
        appendGutterBar(sb, ansi);
        sb.append(' ').append(" ".repeat(startDisp));
        String accent = ls.style() == LabelStyle.PRIMARY ? sevColor : ANSI_BOLD_BLUE;
        char ch = ls.style() == LabelStyle.PRIMARY ? '^' : '-';
        if (ansi) {
            sb.append(accent);
        }
        sb.append(String.valueOf(ch).repeat(len));
        if (!ls.label().isEmpty()) {
            sb.append(' ').append(ls.label());
        }
        if (ansi) {
            sb.append(ANSI_RESET);
        }
    }

    private static void appendGutterBar(StringBuilder sb, boolean ansi) {
        if (ansi) {
            sb.append(ANSI_BOLD_BLUE);
        }
        sb.append(" |");
        if (ansi) {
            sb.append(ANSI_RESET);
        }
    }

    private static String[] splitLines(String text) {
        List<String> lines = new ArrayList<>();
        int start = 0;
        int len = text.length();
        for (int i = 0; i < len; i++) {
            if (text.charAt(i) == '\n') {
                int end = (i > start && text.charAt(i - 1) == '\r') ? i - 1 : i;
                lines.add(text.substring(start, end));
                start = i + 1;
            }
        }
        if (start <= len) {
            int end = (len > start && text.charAt(len - 1) == '\r') ? len - 1 : len;
            lines.add(text.substring(start, end));
        }
        return lines.toArray(String[]::new);
    }
}
