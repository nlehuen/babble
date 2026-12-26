package org.babblelang.analysis;

/** An error found before the script runs, with the line it was found at. */
public class AnalysisException extends RuntimeException {
    private final int line;
    private final boolean alreadyReported;

    public AnalysisException(String message, int line) {
        this(message, line, false);
    }

    public AnalysisException(String message, int line, boolean alreadyReported) {
        super(message);
        this.line = line;
        this.alreadyReported = alreadyReported;
    }

    public int getLine() {
        return line;
    }

    /**
     * Whether the underlying imported module already emitted its diagnostics ({@code BIP099-D9}).
     */
    public boolean isAlreadyReported() {
        return alreadyReported;
    }
}
