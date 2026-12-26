package org.babblelang.parser;

import org.babblelang.common.SourceSpan;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.DiagnosticCode;

/**
 * Structured lexical or syntax error thrown by {@link AstLexer} and {@link AstParser} ({@code
 * BIP015-D7}, {@code BIP062}).
 */
public final class ParseException extends RuntimeException {
    private final int line;
    private final int column;
    private final boolean lexical;
    private final boolean atEnd;
    private final Diagnostic diagnostic;

    public ParseException(
            String message,
            int line,
            int column,
            boolean lexical,
            boolean atEnd,
            Diagnostic diagnostic) {
        super(message);
        this.line = line;
        this.column = column;
        this.lexical = lexical;
        this.atEnd = atEnd;
        this.diagnostic = diagnostic;
    }

    public int line() {
        return line;
    }

    /** 1-based start column. */
    public int column() {
        return column;
    }

    public boolean lexical() {
        return lexical;
    }

    /**
     * Whether the input only failed because it ended early (used by single-pass REPL input
     * classification).
     */
    public boolean atEnd() {
        return atEnd;
    }

    public Diagnostic diagnostic() {
        return diagnostic;
    }

    public Diagnostic diagnostic(String sourceName) {
        if (diagnostic != null) {
            return diagnostic.withDefaultSourceName(sourceName);
        }
        SourceSpan span =
                line > 0
                        ? (column > 0
                                ? SourceSpan.point(sourceName, line, column)
                                : SourceSpan.lineOnly(sourceName, line))
                        : new SourceSpan(sourceName, 0, 0, 0, 0, -1, -1);
        DiagnosticCode code = lexical ? DiagnosticCode.E0001 : DiagnosticCode.E0010;
        return Diagnostic.error(code, getMessage(), span).build();
    }
}
