package org.babblelang.engine;

import java.util.List;
import javax.script.ScriptException;
import org.babblelang.common.SourceSpan;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.DiagnosticCode;
import org.babblelang.parser.ParseException;
import org.babblelang.runtime.jvm.BabbleException;

/** A source text the lexer or the parser rejected, carrying a structured {@link Diagnostic}. */
final class ParseFailure extends RuntimeException {
    private final int line;
    private final int column;
    private final boolean lexical;
    private final boolean atEnd;
    private final Diagnostic diagnostic;

    /**
     * @param column from 1
     * @param atEnd whether the text only fails for stopping where it does: more text could complete
     *     it
     */
    ParseFailure(String message, int line, int column, boolean lexical, boolean atEnd) {
        this(message, line, column, lexical, atEnd, null);
    }

    ParseFailure(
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

    static ParseFailure from(ParseException e) {
        return new ParseFailure(
                e.getMessage(), e.line(), e.column(), e.lexical(), e.atEnd(), e.diagnostic());
    }

    boolean atEnd() {
        return atEnd;
    }

    Diagnostic diagnostic(String sourceName) {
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

    ScriptException toScriptException(String sourceName) {
        BabbleException error = new BabbleException(getMessage());
        Diagnostic diag = diagnostic(sourceName);
        if (lexical) {
            // Preserve legacy JSR-223 ScriptException message (which already contains line:col).
            return new DiagnosticScriptException(
                    error.toString(), null, -1, -1, List.of(diag), List.of());
        }
        return new DiagnosticScriptException(
                error.toString(), sourceName, line, column, List.of(diag), List.of());
    }
}
