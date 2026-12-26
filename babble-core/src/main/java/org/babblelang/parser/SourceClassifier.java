package org.babblelang.parser;

import java.util.List;

/**
 * Single-pass REPL input classifier ({@code BIP015-D7}): lexes once, checks for non-trivial tokens
 * without a second lexer scan, and parses once to classify empty, incomplete, or complete inputs.
 */
public final class SourceClassifier {
    public enum Status {
        EMPTY,
        INCOMPLETE,
        COMPLETE
    }

    private SourceClassifier() {}

    public static Status classify(String source) {
        List<LexToken> tokens;
        try {
            tokens = AstLexer.lex(source);
        } catch (ParseException e) {
            return e.atEnd() ? Status.INCOMPLETE : Status.COMPLETE;
        }
        boolean hasNonTrivial = false;
        for (LexToken tok : tokens) {
            TokenKind k = tok.kind();
            if (k != TokenKind.EOF && k != TokenKind.NL && k != TokenKind.SEMICOLON) {
                hasNonTrivial = true;
                break;
            }
        }
        if (!hasNonTrivial) {
            return Status.EMPTY;
        }
        try {
            AstParser.parse(tokens);
            return Status.COMPLETE;
        } catch (ParseException e) {
            return e.atEnd() ? Status.INCOMPLETE : Status.COMPLETE;
        }
    }
}
