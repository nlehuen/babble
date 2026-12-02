package org.babblelang.analysis.typed;

/** Source location of a {@link TypedExpr}, declaration, or pattern (1-based line and column). */
public record SourceSpan(int line, int column, int endLine, int endColumn) {
    public static final SourceSpan UNKNOWN = new SourceSpan(0, 0, 0, 0);

    public boolean hasLocation() {
        return line > 0;
    }
}
