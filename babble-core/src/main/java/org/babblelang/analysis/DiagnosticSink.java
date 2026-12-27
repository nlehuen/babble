package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.NavigableSet;
import java.util.Set;
import java.util.TreeSet;
import org.babblelang.analysis.model.AnalysisDiagnostic;
import org.babblelang.ast.AstNode;
import org.babblelang.common.SourceSpan;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.Severity;

/**
 * Unified diagnostic and warning accumulator for {@link TypeChecker} and {@link EffectChecker}
 * ({@code BIP036-I1}, {@code BIP062-D11}). Preserves full structured {@link Diagnostic} spans,
 * codes, secondary provenance spans, and helps while publishing both legacy {@link
 * ScopeAnalysis.Warning} and structured diagnostics to {@link ScopeAnalysis}.
 */
final class DiagnosticSink {
    private static final Comparator<AnalysisDiagnostic> ORDER =
            Comparator.comparingInt(AnalysisDiagnostic::line)
                    .thenComparingInt(AnalysisDiagnostic::column)
                    .thenComparing(AnalysisDiagnostic::message);

    final NavigableSet<AnalysisDiagnostic> diagnostics = new TreeSet<>(ORDER);
    final Set<AnalysisDiagnostic> effectDiagnostics = new TreeSet<>(ORDER);
    final Set<AnalysisDiagnostic> warnings = new TreeSet<>(ORDER);
    final Set<AnalysisDiagnostic> postTypingWarnings = new TreeSet<>(ORDER);
    final List<AnalysisDiagnostic> demoteDiagnostics = new ArrayList<>();

    void clearWalkDiagnostics() {
        diagnostics.clear();
        warnings.clear();
        postTypingWarnings.clear();
    }

    void addDiagnostic(int line, int column, String message) {
        diagnostics.add(new AnalysisDiagnostic(line, column, message, null));
    }

    void addDiagnostic(Diagnostic structured) {
        SourceSpan sp = structured.primarySpan();
        diagnostics.add(
                new AnalysisDiagnostic(sp.line(), sp.column(), structured.message(), structured));
    }

    void addEffectDiagnostic(int line, int column, String message) {
        effectDiagnostics.add(new AnalysisDiagnostic(line, column, message, null));
    }

    void addEffectDiagnostic(Diagnostic structured) {
        SourceSpan sp = structured.primarySpan();
        effectDiagnostics.add(
                new AnalysisDiagnostic(sp.line(), sp.column(), structured.message(), structured));
    }

    void addWarning(int line, int column, String message) {
        warnings.add(new AnalysisDiagnostic(line, column, message, null));
    }

    void addWarning(Diagnostic structured) {
        SourceSpan sp = structured.primarySpan();
        warnings.add(
                new AnalysisDiagnostic(sp.line(), sp.column(), structured.message(), structured));
    }

    void addPostTypingWarning(Diagnostic structured) {
        SourceSpan sp = structured.primarySpan();
        postTypingWarnings.add(
                new AnalysisDiagnostic(sp.line(), sp.column(), structured.message(), structured));
    }

    void addDemoteDiagnostic(int line, int column, String message) {
        demoteDiagnostics.add(new AnalysisDiagnostic(line, column, message, null));
    }

    void flushDemoteDiagnostics() {
        diagnostics.addAll(demoteDiagnostics);
        demoteDiagnostics.clear();
    }

    void mergeEffectDiagnostics() {
        diagnostics.addAll(effectDiagnostics);
    }

    void publishTo(ScopeAnalysis analysis) {
        String sourceName = analysis.sourceName();
        for (AnalysisDiagnostic warning : warnings) {
            analysis.warn(warning.message(), warning.line(), warning.column());
            Diagnostic structured =
                    warning.structured() != null
                            ? warning.structured()
                            : DiagnosticHints.spanDiagnostic(
                                    warning.message(),
                                    SourceSpan.point(sourceName, warning.line(), warning.column()),
                                    Severity.WARNING,
                                    sourceName);
            analysis.addStructuredDiagnostic(structured);
        }
        for (AnalysisDiagnostic diagnostic : diagnostics) {
            analysis.typeDiagnostic(diagnostic.message(), diagnostic.line(), diagnostic.column());
            Diagnostic structured =
                    diagnostic.structured() != null
                            ? diagnostic.structured()
                            : DiagnosticHints.spanDiagnostic(
                                    diagnostic.message(),
                                    SourceSpan.point(
                                            sourceName, diagnostic.line(), diagnostic.column()),
                                    Severity.ERROR,
                                    sourceName);
            analysis.addStructuredDiagnostic(structured);
        }
    }

    void publishPostTypingWarningsTo(ScopeAnalysis analysis) {
        if (postTypingWarnings.isEmpty()) {
            return;
        }
        boolean hadPriorWarnings = !analysis.warnings().isEmpty();
        String sourceName = analysis.sourceName();
        for (AnalysisDiagnostic warning : postTypingWarnings) {
            analysis.warn(warning.message(), warning.line(), warning.column());
            Diagnostic structured =
                    warning.structured() != null
                            ? warning.structured()
                            : DiagnosticHints.spanDiagnostic(
                                    warning.message(),
                                    SourceSpan.point(sourceName, warning.line(), warning.column()),
                                    Severity.WARNING,
                                    sourceName);
            analysis.addStructuredDiagnostic(structured);
        }
        if (hadPriorWarnings) {
            analysis.warnings()
                    .sort(
                            Comparator.comparingInt(ScopeAnalysis.Warning::line)
                                    .thenComparingInt(ScopeAnalysis.Warning::column)
                                    .thenComparing(ScopeAnalysis.Warning::message));
            analysis.structuredWarnings()
                    .sort(
                            Comparator.comparingInt((Diagnostic d) -> d.primarySpan().line())
                                    .thenComparingInt(d -> d.primarySpan().column())
                                    .thenComparing(Diagnostic::message));
        }
    }

    boolean hasDiagnosticIn(AstNode stmt) {
        return stmt != null && hasDiagnosticIn(stmt.span());
    }

    boolean hasDiagnosticIn(SourceSpan span) {
        if (span == null || !span.hasLocation()) {
            return false;
        }
        return hasDiagnosticInRange(span.line(), span.column(), span.endLine(), span.endColumn());
    }

    private boolean hasDiagnosticInRange(int startLine, int startCol, int endLine, int endCol) {
        AnalysisDiagnostic first =
                diagnostics.ceiling(new AnalysisDiagnostic(startLine, startCol, "", null));
        return first != null
                && (first.line() < endLine
                        || (first.line() == endLine && first.column() <= endCol));
    }
}
