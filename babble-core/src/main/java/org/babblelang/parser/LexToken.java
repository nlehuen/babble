package org.babblelang.parser;

import org.babblelang.common.SourceSpan;

/**
 * Immutable lexical token emitted by {@link AstLexer} ({@code BIP015-D1}).
 *
 * @param kind token category
 * @param text raw source slice (empty for {@link TokenKind#EOF})
 * @param line 1-based start line
 * @param charPositionInLine 0-based start column
 * @param startIndex 0-based inclusive start character offset
 * @param stopIndex 0-based inclusive end character offset ({@code >= startIndex})
 */
public record LexToken(
        TokenKind kind,
        String text,
        int line,
        int charPositionInLine,
        int startIndex,
        int stopIndex) {

    /** 1-based start column. */
    public int column() {
        return charPositionInLine + 1;
    }

    /** Computes the {@link SourceSpan} for this single token, matching {@code AstSpans.of}. */
    public SourceSpan span() {
        return spanBetween(this, this);
    }

    /** Computes the {@link SourceSpan} from {@code start} through {@code stop} (inclusive). */
    public static SourceSpan spanBetween(LexToken start, LexToken stop) {
        LexToken end = stop != null ? stop : start;
        int startLine = start.line;
        int startCol = start.charPositionInLine + 1;
        int endLine = end.line;
        int endCol;
        String stopText = end.text;
        if (stopText == null || stopText.isEmpty() || end.kind == TokenKind.EOF) {
            endCol = end.charPositionInLine + 1;
        } else {
            int lastNl = stopText.lastIndexOf('\n');
            if (lastNl < 0) {
                endCol = end.charPositionInLine + stopText.length();
            } else {
                int newlines = 0;
                for (int i = 0; i < stopText.length(); i++) {
                    if (stopText.charAt(i) == '\n') {
                        newlines++;
                    }
                }
                endLine = end.line + newlines;
                int tail = stopText.length() - lastNl - 1;
                endCol = Math.max(1, tail);
            }
        }
        if (endLine < startLine || (endLine == startLine && endCol < startCol)) {
            endLine = startLine;
            endCol = startCol;
        }
        int sIdx = start.startIndex;
        int eIdx = Math.max(sIdx, end.stopIndex);
        return new SourceSpan(null, startLine, startCol, endLine, endCol, sIdx, eIdx);
    }

    /** Friendly display text for diagnostic messages ({@code BIP062}). */
    public String friendlyText() {
        return switch (kind) {
            case EOF -> "end of input";
            case NL -> "end of line";
            default -> "'" + text + "'";
        };
    }
}
