package org.babblelang.diagnostics;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.babblelang.common.SourceSpan;

/**
 * Immutable structured diagnostic carrying a semantic {@link DiagnosticCode}, severity, message,
 * primary span, optional cross-module secondary spans, notes, and actionable help suggestions
 * ({@code BIP062-D11}).
 */
public record Diagnostic(
        DiagnosticCode code,
        Severity severity,
        String message,
        LabeledSpan primary,
        List<LabeledSpan> secondary,
        List<String> notes,
        List<String> helps) {

    public Diagnostic {
        Objects.requireNonNull(code, "code");
        severity = severity != null ? severity : code.severity();
        message = message != null ? message : "";
        primary = primary != null ? primary : LabeledSpan.primary(SourceSpan.UNKNOWN);
        secondary = secondary != null ? List.copyOf(secondary) : List.of();
        notes = notes != null ? List.copyOf(notes) : List.of();
        helps = helps != null ? List.copyOf(helps) : List.of();
    }

    public SourceSpan primarySpan() {
        return primary.span();
    }

    /** Returns a copy whose primary span carries {@code sourceName} if it currently lacks one. */
    public Diagnostic withDefaultSourceName(String sourceName) {
        if (sourceName == null || primary.span().sourceName() != null) {
            return this;
        }
        LabeledSpan updatedPrimary =
                new LabeledSpan(
                        primary.span().withSourceName(sourceName),
                        primary.label(),
                        primary.style());
        List<LabeledSpan> updatedSecondary = secondary;
        if (!secondary.isEmpty()) {
            List<LabeledSpan> copy = new ArrayList<>(secondary.size());
            for (LabeledSpan ls : secondary) {
                copy.add(
                        ls.span().sourceName() == null
                                ? new LabeledSpan(
                                        ls.span().withSourceName(sourceName),
                                        ls.label(),
                                        ls.style())
                                : ls);
            }
            updatedSecondary = copy;
        }
        return new Diagnostic(
                code, severity, message, updatedPrimary, updatedSecondary, notes, helps);
    }

    /**
     * Formats the exact legacy single-line diagnostic: {@code Error: <msg> in <file> at line number
     * <L>[, column <C>]}.
     */
    public String plainLine() {
        return plainLine(primary.span().sourceName());
    }

    /** Formats the legacy single-line diagnostic with an explicit fallback {@code sourceName}. */
    public String plainLine(String fallbackSourceName) {
        SourceSpan span = primary.span();
        String file = span.sourceName() != null ? span.sourceName() : fallbackSourceName;
        StringBuilder sb = new StringBuilder();
        sb.append(severity.plainLabel()).append(": ").append(message);
        if (file != null && span.hasLocation()) {
            sb.append(" in ").append(file).append(" at line number ").append(span.line());
            if (span.hasColumn()) {
                sb.append(", column ").append(span.column());
            }
        } else if (file != null) {
            sb.append(" in ").append(file);
        }
        return sb.toString();
    }

    public static Builder error(DiagnosticCode code, String message, SourceSpan span) {
        return new Builder(code, Severity.ERROR, message, span);
    }

    public static Builder warning(DiagnosticCode code, String message, SourceSpan span) {
        return new Builder(code, Severity.WARNING, message, span);
    }

    public static final class Builder {
        private final DiagnosticCode code;
        private final Severity severity;
        private final String message;
        private final SourceSpan primarySpan;
        private String primaryLabel = "";
        private final List<LabeledSpan> secondary = new ArrayList<>();
        private final List<String> notes = new ArrayList<>();
        private final List<String> helps = new ArrayList<>();

        private Builder(
                DiagnosticCode code, Severity severity, String message, SourceSpan primarySpan) {
            this.code = code;
            this.severity = Objects.requireNonNull(severity, "severity");
            this.message = message != null ? message : "";
            this.primarySpan = primarySpan != null ? primarySpan : SourceSpan.UNKNOWN;
        }

        public Builder primaryLabel(String label) {
            this.primaryLabel = label != null ? label : "";
            return this;
        }

        public Builder secondary(SourceSpan span, String label) {
            if (span != null && span.hasLocation()) {
                this.secondary.add(LabeledSpan.secondary(span, label));
            }
            return this;
        }

        public Builder note(String note) {
            if (note != null && !note.isEmpty()) {
                this.notes.add(note);
            }
            return this;
        }

        public Builder help(String help) {
            if (help != null && !help.isEmpty()) {
                this.helps.add(help);
            }
            return this;
        }

        public Diagnostic build() {
            return new Diagnostic(
                    code,
                    severity,
                    message,
                    LabeledSpan.primary(primarySpan, primaryLabel),
                    secondary,
                    notes,
                    helps);
        }
    }
}
