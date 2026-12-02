package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.NavigableSet;
import java.util.Set;
import java.util.TreeSet;
import org.antlr.v4.runtime.ParserRuleContext;

/**
 * Unified diagnostic and warning accumulator for {@link TypeChecker} and {@link EffectChecker}
 * ({@code BIP036-I1}). Separates per-walk type diagnostics/warnings from persistent effect and
 * SAM-demotion diagnostics, and publishes them in deterministic source order to {@link
 * ScopeAnalysis}.
 */
final class DiagnosticSink {
    private static final Comparator<TypeChecker.Diagnostic> ORDER =
            Comparator.comparingInt(TypeChecker.Diagnostic::line)
                    .thenComparingInt(TypeChecker.Diagnostic::column)
                    .thenComparing(TypeChecker.Diagnostic::message);

    final NavigableSet<TypeChecker.Diagnostic> diagnostics = new TreeSet<>(ORDER);
    final Set<TypeChecker.Diagnostic> effectDiagnostics = new TreeSet<>(ORDER);
    final Set<TypeChecker.Diagnostic> warnings = new TreeSet<>(ORDER);
    final List<TypeChecker.Diagnostic> demoteDiagnostics = new ArrayList<>();

    void clearWalkDiagnostics() {
        diagnostics.clear();
        warnings.clear();
    }

    void addDiagnostic(int line, int column, String message) {
        diagnostics.add(new TypeChecker.Diagnostic(line, column, message));
    }

    void addEffectDiagnostic(int line, int column, String message) {
        effectDiagnostics.add(new TypeChecker.Diagnostic(line, column, message));
    }

    void addWarning(int line, int column, String message) {
        warnings.add(new TypeChecker.Diagnostic(line, column, message));
    }

    void addDemoteDiagnostic(int line, int column, String message) {
        demoteDiagnostics.add(new TypeChecker.Diagnostic(line, column, message));
    }

    void flushDemoteDiagnostics() {
        diagnostics.addAll(demoteDiagnostics);
        demoteDiagnostics.clear();
    }

    void mergeEffectDiagnostics() {
        diagnostics.addAll(effectDiagnostics);
    }

    void publishTo(ScopeAnalysis analysis) {
        for (TypeChecker.Diagnostic warning : warnings) {
            analysis.warn(warning.message(), warning.line(), warning.column());
        }
        for (TypeChecker.Diagnostic diagnostic : diagnostics) {
            analysis.typeDiagnostic(diagnostic.message(), diagnostic.line(), diagnostic.column());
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

    boolean hasDiagnosticIn(org.babblelang.analysis.typed.SourceSpan span) {
        if (span == null || !span.hasLocation()) {
            return false;
        }
        return hasDiagnosticInRange(span.line(), span.column(), span.endLine(), span.endColumn());
    }

    private boolean hasDiagnosticInRange(int startLine, int startCol, int endLine, int endCol) {
        TypeChecker.Diagnostic first =
                diagnostics.ceiling(new TypeChecker.Diagnostic(startLine, startCol, ""));
        return first != null
                && (first.line() < endLine
                        || (first.line() == endLine && first.column() <= endCol));
    }
}
