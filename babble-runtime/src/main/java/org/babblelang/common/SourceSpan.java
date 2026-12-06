package org.babblelang.common;

import java.util.Objects;

/**
 * Universal source location carrying a canonical relative {@code sourceName} alongside 1-based
 * start/end line and column coordinates and optional 0-based inclusive character offsets ({@code
 * BIP062-D2}).
 *
 * <p>Lives in {@code babble-runtime} ({@code java.base}-only) so front-end analysis, typed trees,
 * HIR, JVM/Wasm debug emitters, and standalone AOT launchers share one AST-free span value.
 */
public record SourceSpan(
        String sourceName,
        int line,
        int column,
        int endLine,
        int endColumn,
        int startIndex,
        int stopIndex) {

    public static final SourceSpan UNKNOWN = new SourceSpan(null, 0, 0, 0, 0, -1, -1);

    public SourceSpan(String sourceName, int line, int column, int endLine, int endColumn) {
        this(sourceName, line, column, endLine, endColumn, -1, -1);
    }

    public SourceSpan(
            int line, int column, int endLine, int endColumn, int startIndex, int stopIndex) {
        this(null, line, column, endLine, endColumn, startIndex, stopIndex);
    }

    public SourceSpan(int line, int column, int endLine, int endColumn) {
        this(null, line, column, endLine, endColumn, -1, -1);
    }

    /** Creates a line-only span with unknown columns and offsets. */
    public static SourceSpan lineOnly(String sourceName, int line) {
        int safeLine = Math.max(0, line);
        return new SourceSpan(sourceName, safeLine, 0, safeLine, 0, -1, -1);
    }

    /** Creates a single-character point span at {@code (line, column)}. */
    public static SourceSpan point(String sourceName, int line, int column) {
        int safeLine = Math.max(0, line);
        int safeCol = Math.max(0, column);
        return new SourceSpan(sourceName, safeLine, safeCol, safeLine, safeCol, -1, -1);
    }

    /** Returns a copy carrying {@code name}, or {@code this} if unchanged. */
    public SourceSpan withSourceName(String name) {
        if (Objects.equals(this.sourceName, name)) {
            return this;
        }
        return new SourceSpan(name, line, column, endLine, endColumn, startIndex, stopIndex);
    }

    /** Returns the union of {@code this} and {@code other} when both belong to the same source. */
    public SourceSpan merge(SourceSpan other) {
        if (other == null || !other.hasLocation()) {
            return this;
        }
        if (!hasLocation()) {
            return other;
        }
        if (sourceName != null
                && other.sourceName != null
                && !sourceName.equals(other.sourceName)) {
            return this;
        }
        String mergedSource = sourceName != null ? sourceName : other.sourceName;
        int sLine;
        int sCol;
        if (line < other.line
                || (line == other.line && compareColStart(column, other.column) <= 0)) {
            sLine = line;
            sCol = column;
        } else {
            sLine = other.line;
            sCol = other.column;
        }
        int eLine;
        int eCol;
        int myEndLine = endLine > 0 ? endLine : line;
        int otherEndLine = other.endLine > 0 ? other.endLine : other.line;
        if (myEndLine > otherEndLine
                || (myEndLine == otherEndLine && endColumn >= other.endColumn)) {
            eLine = myEndLine;
            eCol = endColumn;
        } else {
            eLine = otherEndLine;
            eCol = other.endColumn;
        }
        int mergedStart =
                hasOffsets() && other.hasOffsets()
                        ? Math.min(startIndex, other.startIndex)
                        : (hasOffsets() ? startIndex : other.startIndex);
        int mergedStop =
                hasOffsets() && other.hasOffsets()
                        ? Math.max(stopIndex, other.stopIndex)
                        : (hasOffsets() ? stopIndex : other.stopIndex);
        return new SourceSpan(mergedSource, sLine, sCol, eLine, eCol, mergedStart, mergedStop);
    }

    private static int compareColStart(int a, int b) {
        if (a <= 0 && b <= 0) {
            return 0;
        }
        if (a <= 0) {
            return 1;
        }
        if (b <= 0) {
            return -1;
        }
        return Integer.compare(a, b);
    }

    public boolean hasLocation() {
        return line > 0;
    }

    public boolean hasColumn() {
        return line > 0 && column > 0;
    }

    public boolean hasOffsets() {
        return startIndex >= 0 && stopIndex >= 0;
    }

    public boolean contains(SourceSpan inner) {
        if (inner == null || !hasOffsets() || !inner.hasOffsets()) {
            return false;
        }
        if (sourceName != null
                && inner.sourceName != null
                && !sourceName.equals(inner.sourceName)) {
            return false;
        }
        return startIndex <= inner.startIndex && inner.stopIndex <= stopIndex;
    }
}
