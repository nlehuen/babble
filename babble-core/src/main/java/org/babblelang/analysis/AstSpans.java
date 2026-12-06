package org.babblelang.analysis;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.babblelang.common.SourceSpan;

/**
 * ANTLR4 parse-tree/token factories for {@link SourceSpan} ({@code BIP062-D2}). Isolated from
 * {@code org.babblelang.common} and {@code org.babblelang.diagnostics} so core metadata and
 * diagnostic rendering remain 100% AST-free.
 */
public final class AstSpans {
    private AstSpans() {}

    /** Builds a {@link SourceSpan} for {@code ctx} attributed to {@code sourceName}. */
    public static SourceSpan of(String sourceName, ParserRuleContext ctx) {
        if (ctx == null || ctx.getStart() == null) {
            return SourceSpan.UNKNOWN;
        }
        Token start = ctx.getStart();
        Token stop = ctx.getStop() != null ? ctx.getStop() : start;
        return of(sourceName, start, stop);
    }

    /** Builds a {@link SourceSpan} for {@code ctx} with an unspecified {@code sourceName}. */
    public static SourceSpan of(ParserRuleContext ctx) {
        return of((String) null, ctx);
    }

    /** Builds a {@link SourceSpan} covering a single {@link Token}. */
    public static SourceSpan of(String sourceName, Token token) {
        if (token == null) {
            return SourceSpan.UNKNOWN;
        }
        return of(sourceName, token, token);
    }

    /** Builds a {@link SourceSpan} covering a single {@link Token} with no {@code sourceName}. */
    public static SourceSpan of(Token token) {
        return of((String) null, token);
    }

    /** Builds a {@link SourceSpan} from {@code start} through {@code stop} (inclusive). */
    public static SourceSpan of(String sourceName, Token start, Token stop) {
        if (start == null) {
            return SourceSpan.UNKNOWN;
        }
        Token end = stop != null ? stop : start;
        int startLine = start.getLine();
        int startCol = start.getCharPositionInLine() + 1;
        int endLine = end.getLine();
        int endCol;
        String stopText = end.getText();
        if (stopText == null || stopText.isEmpty() || end.getType() == Token.EOF) {
            endCol = end.getCharPositionInLine() + 1;
        } else {
            int lastNl = stopText.lastIndexOf('\n');
            if (lastNl < 0) {
                endCol = end.getCharPositionInLine() + stopText.length();
            } else {
                int newlines = 0;
                for (int i = 0; i < stopText.length(); i++) {
                    if (stopText.charAt(i) == '\n') {
                        newlines++;
                    }
                }
                endLine = end.getLine() + newlines;
                int tail = stopText.length() - lastNl - 1;
                endCol = Math.max(1, tail);
            }
        }
        if (endLine < startLine || (endLine == startLine && endCol < startCol)) {
            endLine = startLine;
            endCol = startCol;
        }
        int startIndex = start.getStartIndex();
        int stopIndex = Math.max(startIndex, end.getStopIndex());
        return new SourceSpan(
                sourceName, startLine, startCol, endLine, endCol, startIndex, stopIndex);
    }
}
