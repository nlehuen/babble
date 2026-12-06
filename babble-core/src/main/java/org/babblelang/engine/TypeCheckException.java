package org.babblelang.engine;

import java.util.List;
import org.babblelang.diagnostics.Diagnostic;

/**
 * A script the static analyzer rejected. It carries the first diagnostic for JSR-223 callers and
 * all structured {@link Diagnostic} entries via {@link #diagnostics()} ({@code BIP062-D11}).
 */
public class TypeCheckException extends DiagnosticScriptException {
    public TypeCheckException(String message, String fileName, int lineNumber, int columnNumber) {
        this(message, fileName, lineNumber, columnNumber, List.of());
    }

    public TypeCheckException(
            String message,
            String fileName,
            int lineNumber,
            int columnNumber,
            List<Diagnostic> diagnostics) {
        super(message, fileName, lineNumber, columnNumber, diagnostics, List.of());
    }
}
