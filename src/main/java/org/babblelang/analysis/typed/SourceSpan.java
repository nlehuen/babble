package org.babblelang.analysis.typed;

/**
 * Source location of a {@link TypedExpr}, declaration, or pattern (1-based line and column, plus
 * 0-based character offsets when known).
 */
public record SourceSpan(
        int line, int column, int endLine, int endColumn, int startIndex, int stopIndex) {
    public static final SourceSpan UNKNOWN = new SourceSpan(0, 0, 0, 0, -1, -1);

    public SourceSpan(int line, int column, int endLine, int endColumn) {
        this(line, column, endLine, endColumn, -1, -1);
    }

    public boolean hasLocation() {
        return line > 0;
    }

    public boolean hasOffsets() {
        return startIndex >= 0 && stopIndex >= 0;
    }

    public boolean contains(SourceSpan inner) {
        if (inner == null || !hasOffsets() || !inner.hasOffsets()) {
            return false;
        }
        return startIndex <= inner.startIndex && inner.stopIndex <= stopIndex;
    }
}
