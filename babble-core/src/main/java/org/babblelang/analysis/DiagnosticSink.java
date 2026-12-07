package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.NavigableSet;
import java.util.Set;
import java.util.TreeSet;
import org.antlr.v4.runtime.ParserRuleContext;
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
    private static final Comparator<TypeChecker.Diagnostic> ORDER =
            Comparator.comparingInt(TypeChecker.Diagnostic::line)
                    .thenComparingInt(TypeChecker.Diagnostic::column)
                    .thenComparing(TypeChecker.Diagnostic::message);

    final NavigableSet<TypeChecker.Diagnostic> diagnostics = new TreeSet<>(ORDER);
    final Set<TypeChecker.Diagnostic> effectDiagnostics = new TreeSet<>(ORDER);
    final Set<TypeChecker.Diagnostic> warnings = new TreeSet<>(ORDER);
    final Set<TypeChecker.Diagnostic> postTypingWarnings = new TreeSet<>(ORDER);
    final List<TypeChecker.Diagnostic> demoteDiagnostics = new ArrayList<>();

    void clearWalkDiagnostics() {
        diagnostics.clear();
        warnings.clear();
        postTypingWarnings.clear();
    }

    void addDiagnostic(int line, int column, String message) {
        diagnostics.add(new TypeChecker.Diagnostic(line, column, message, null));
    }

    void addDiagnostic(Diagnostic structured) {
        SourceSpan sp = structured.primarySpan();
        diagnostics.add(
                new TypeChecker.Diagnostic(
                        sp.line(), sp.column(), structured.message(), structured));
    }

    void addEffectDiagnostic(int line, int column, String message) {
        effectDiagnostics.add(new TypeChecker.Diagnostic(line, column, message, null));
    }

    void addEffectDiagnostic(Diagnostic structured) {
        SourceSpan sp = structured.primarySpan();
        effectDiagnostics.add(
                new TypeChecker.Diagnostic(
                        sp.line(), sp.column(), structured.message(), structured));
    }

    void addWarning(int line, int column, String message) {
        warnings.add(new TypeChecker.Diagnostic(line, column, message, null));
    }

    void addWarning(Diagnostic structured) {
        SourceSpan sp = structured.primarySpan();
        warnings.add(
                new TypeChecker.Diagnostic(
                        sp.line(), sp.column(), structured.message(), structured));
    }

    void addPostTypingWarning(Diagnostic structured) {
        SourceSpan sp = structured.primarySpan();
        postTypingWarnings.add(
                new TypeChecker.Diagnostic(
                        sp.line(), sp.column(), structured.message(), structured));
    }

    void addDemoteDiagnostic(int line, int column, String message) {
        demoteDiagnostics.add(new TypeChecker.Diagnostic(line, column, message, null));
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
        for (TypeChecker.Diagnostic warning : warnings) {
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
        for (TypeChecker.Diagnostic diagnostic : diagnostics) {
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
        for (TypeChecker.Diagnostic warning : postTypingWarnings) {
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

    boolean hasDiagnosticIn(ParserRuleContext stmt) {
        if (stmt == null || stmt.getStart() == null || stmt.getStop() == null) {
            return false;
        }
        int startLine = stmt.getStart().getLine();
        int startCol = stmt.getStart().getCharPositionInLine() + 1;
        int endLine = stmt.getStop().getLine();
        int endCol =
                stmt.getStop().getCharPositionInLine()
                        + Math.max(1, stmt.getStop().getText().length());
        return hasDiagnosticInRange(startLine, startCol, endLine, endCol);
    }

    boolean hasDiagnosticIn(SourceSpan span) {
        if (span == null || !span.hasLocation()) {
            return false;
        }
        return hasDiagnosticInRange(span.line(), span.column(), span.endLine(), span.endColumn());
    }

    private boolean hasDiagnosticInRange(int startLine, int startCol, int endLine, int endCol) {
        TypeChecker.Diagnostic first =
                diagnostics.ceiling(new TypeChecker.Diagnostic(startLine, startCol, "", null));
        return first != null
                && (first.line() < endLine
                        || (first.line() == endLine && first.column() <= endCol));
    }
}
