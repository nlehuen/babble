package org.babblelang.analysis.model;

import org.babblelang.diagnostics.Diagnostic;

/** AST-free diagnostic entry recorded during static analysis ({@code BIP098-D3}). */
public record AnalysisDiagnostic(int line, int column, String message, Diagnostic structured) {
    public AnalysisDiagnostic(int line, int column, String message) {
        this(line, column, message, null);
    }
}
