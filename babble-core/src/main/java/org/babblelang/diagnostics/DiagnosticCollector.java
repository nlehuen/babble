package org.babblelang.diagnostics;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.babblelang.common.SourceSpan;

/**
 * Deterministic, deduplicating diagnostic collector sorted by {@code (sourceName, line, column,
 * code)} and capped at {@code maxErrors} (default {@value #DEFAULT_MAX_ERRORS}, {@code 0} =
 * unlimited) ({@code BIP062-D11}).
 */
public final class DiagnosticCollector {
    public static final int DEFAULT_MAX_ERRORS = 20;

    private static final Comparator<Diagnostic> ORDER =
            Comparator.comparing(
                            (Diagnostic d) -> {
                                String s = d.primarySpan().sourceName();
                                return s == null ? "" : s;
                            })
                    .thenComparingInt(d -> d.primarySpan().line())
                    .thenComparingInt(d -> d.primarySpan().column())
                    .thenComparing(d -> d.code() == null ? "" : d.code().code())
                    .thenComparing(Diagnostic::message);

    private record DedupKey(
            Severity severity,
            DiagnosticCode code,
            String sourceName,
            int line,
            int column,
            String message) {}

    private final int maxErrors;
    private final List<Diagnostic> warnings = new ArrayList<>();
    private final List<Diagnostic> errors = new ArrayList<>();
    private final Set<DedupKey> seen = new LinkedHashSet<>();
    private int suppressedErrors;

    public DiagnosticCollector() {
        this(DEFAULT_MAX_ERRORS);
    }

    public DiagnosticCollector(int maxErrors) {
        this.maxErrors = Math.max(0, maxErrors);
    }

    public void add(Diagnostic diagnostic) {
        if (diagnostic == null) {
            return;
        }
        SourceSpan sp = diagnostic.primarySpan();
        DedupKey key =
                new DedupKey(
                        diagnostic.severity(),
                        diagnostic.code(),
                        sp.sourceName(),
                        sp.line(),
                        sp.column(),
                        diagnostic.message());
        if (!seen.add(key)) {
            return;
        }
        if (diagnostic.severity() == Severity.WARNING) {
            warnings.add(diagnostic);
        } else {
            if (maxErrors > 0 && errors.size() >= maxErrors) {
                suppressedErrors++;
            } else {
                errors.add(diagnostic);
            }
        }
    }

    public void addAll(Iterable<Diagnostic> diagnostics) {
        if (diagnostics != null) {
            for (Diagnostic d : diagnostics) {
                add(d);
            }
        }
    }

    public boolean hasErrors() {
        return !errors.isEmpty();
    }

    public int suppressedErrors() {
        return suppressedErrors;
    }

    /** Returns collected warnings sorted deterministically. */
    public List<Diagnostic> warnings() {
        List<Diagnostic> copy = new ArrayList<>(warnings);
        copy.sort(ORDER);
        return List.copyOf(copy);
    }

    /** Returns collected errors sorted deterministically (capped at {@code maxErrors}). */
    public List<Diagnostic> errors() {
        List<Diagnostic> copy = new ArrayList<>(errors);
        copy.sort(ORDER);
        return List.copyOf(copy);
    }

    /** Returns warnings followed by errors, each sorted deterministically. */
    public List<Diagnostic> all() {
        List<Diagnostic> out = new ArrayList<>(warnings.size() + errors.size());
        out.addAll(warnings());
        out.addAll(errors());
        return List.copyOf(out);
    }

    /** Summary footer when errors were truncated by {@code maxErrors}, or {@code null} if none. */
    public String suppressedSummary() {
        if (suppressedErrors <= 0) {
            return null;
        }
        return "... and "
                + suppressedErrors
                + " more "
                + (suppressedErrors == 1 ? "error" : "errors")
                + " (use --max-errors=0 to show all)";
    }
}
