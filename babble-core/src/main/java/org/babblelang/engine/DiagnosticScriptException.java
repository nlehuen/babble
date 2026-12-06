package org.babblelang.engine;

import java.util.List;
import javax.script.ScriptException;
import org.babblelang.common.BabbleFrame;
import org.babblelang.diagnostics.Diagnostic;

/**
 * A {@link ScriptException} carrying structured {@link Diagnostic} entries and demangled {@link
 * BabbleFrame} stack frames while preserving JSR-223 {@link #getMessage()}, {@link #getFileName()},
 * {@link #getLineNumber()}, and {@link #getColumnNumber()} backwards compatibility ({@code
 * BIP062-D11}, {@code BIP062-D12}).
 */
public class DiagnosticScriptException extends ScriptException {
    private final List<Diagnostic> diagnostics;
    private final List<BabbleFrame> frames;

    public DiagnosticScriptException(
            String message,
            String fileName,
            int lineNumber,
            int columnNumber,
            List<Diagnostic> diagnostics,
            List<BabbleFrame> frames) {
        super(message, fileName, lineNumber, columnNumber);
        this.diagnostics = diagnostics != null ? List.copyOf(diagnostics) : List.of();
        this.frames = frames != null ? List.copyOf(frames) : List.of();
    }

    public DiagnosticScriptException(
            String message,
            String fileName,
            int lineNumber,
            List<Diagnostic> diagnostics,
            List<BabbleFrame> frames) {
        super(message, fileName, lineNumber);
        this.diagnostics = diagnostics != null ? List.copyOf(diagnostics) : List.of();
        this.frames = frames != null ? List.copyOf(frames) : List.of();
    }

    /** Structured compile-time or runtime diagnostics associated with this failure. */
    public List<Diagnostic> diagnostics() {
        return diagnostics;
    }

    /**
     * Demangled Babble call frames captured when this failure occurred (empty for compile errors).
     */
    public List<BabbleFrame> frames() {
        return frames;
    }
}
