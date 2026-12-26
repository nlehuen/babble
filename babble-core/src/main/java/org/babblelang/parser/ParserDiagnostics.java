package org.babblelang.parser;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import org.babblelang.common.SourceSpan;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.DiagnosticCode;

/**
 * Rich fail-fast lexical and syntax diagnostic builder ({@code BIP015-D7}, {@code BIP062-D13}):
 * preserves 100% byte-identical {@code E0001}–{@code E0013} diagnostics, expected-token hints,
 * unclosed-delimiter secondary spans, and common-mistake help notes.
 */
public final class ParserDiagnostics {
    private ParserDiagnostics() {}

    /**
     * Rejects Trojan Source bidirectional Unicode override and isolate control characters ({@code
     * U+202A}–{@code U+202E}, {@code U+2066}–{@code U+2069}) anywhere in raw source text ({@code
     * BIP066-I2}, {@code E0005}).
     */
    public static void checkUnicodeDirectionality(String source) {
        int n = source.length();
        int line = 1;
        int charPosInLine = 0;
        for (int i = 0; i < n; i++) {
            int cp = source.charAt(i);
            if (cp >= 0x202A && cp <= 0x2069 && (cp <= 0x202E || cp >= 0x2066)) {
                String hex = String.format(Locale.ROOT, "U+%04X", cp);
                String esc = String.format(Locale.ROOT, "\\u%04x", cp);
                String msg =
                        "Lexical error at line "
                                + line
                                + ":"
                                + charPosInLine
                                + ": bidirectional Unicode control character "
                                + hex
                                + " is disallowed (use '"
                                + esc
                                + "' inside string or char literals)";
                SourceSpan span = SourceSpan.point(null, line, charPosInLine + 1);
                Diagnostic diag =
                        Diagnostic.error(DiagnosticCode.E0005, msg, span)
                                .primaryLabel("bidirectional Unicode control character " + hex)
                                .help("escape as '" + esc + "' if intended inside a literal")
                                .build();
                throw new ParseException(msg, line, charPosInLine + 1, true, false, diag);
            }
            if (cp == '\n') {
                line++;
                charPosInLine = 0;
            } else {
                charPosInLine++;
            }
        }
    }

    /** Builds a lexical {@link ParseException} for an unrecognized token or character. */
    public static ParseException lexicalError(
            int line, int charPosInLine, String msg, boolean unterminated, boolean atEnd) {
        int col = Math.max(1, charPosInLine + 1);
        SourceSpan span = SourceSpan.point(null, line, col);
        DiagnosticCode code = classifyLexical(msg, unterminated);
        String fullMsg = "Lexical error at line " + line + ":" + charPosInLine + ": " + msg;
        Diagnostic.Builder b = Diagnostic.error(code, fullMsg, span);
        if (code == DiagnosticCode.E0002) {
            b.primaryLabel("unterminated string or character literal");
            b.help("close the literal with a matching delimiter");
        } else {
            b.primaryLabel("unexpected character");
            if (msg.contains("'{'") || msg.contains("'}'")) {
                b.help("Babble uses '( ... )' instead of '{ ... }' for blocks");
            }
        }
        return new ParseException(fullMsg, line, col, true, atEnd, b.build());
    }

    /** Builds a lexical {@link ParseException} for multiline or scalar-escape validation errors. */
    public static ParseException stringLiteralError(
            int line,
            int charPosInLine,
            String formattedMessage,
            String rawMessage,
            boolean unterminated,
            boolean atEnd,
            boolean invalidCodePoint) {
        SourceSpan openSpan = SourceSpan.point(null, line, charPosInLine + 1);
        DiagnosticCode code =
                invalidCodePoint ? DiagnosticCode.E0008 : classifyLexical(rawMessage, unterminated);
        Diagnostic.Builder b = Diagnostic.error(code, formattedMessage, openSpan);
        if (code == DiagnosticCode.E0002) {
            b.primaryLabel("unterminated multiline string starting here");
            b.help("close the multiline string with '\"\"\"'");
        } else if (code == DiagnosticCode.E0008) {
            b.primaryLabel(rawMessage);
            b.help(
                    "Unicode escapes '\\u{...}' take 1 to 6 hex digits in 0x0..0x10FFFF (non-surrogate, <= 0xFFFF for char)");
        } else if (code == DiagnosticCode.E0003) {
            b.primaryLabel("invalid escape sequence in multiline string");
        } else {
            b.primaryLabel(rawMessage);
        }
        return new ParseException(
                formattedMessage, line, charPosInLine + 1, true, atEnd, b.build());
    }

    /** Builds a lexical {@link ParseException} for an unterminated {@code #( ... #)} comment. */
    public static ParseException unterminatedCommentError(int line, int charPosInLine) {
        String formattedMessage =
                "Lexical error at line "
                        + line
                        + ":"
                        + charPosInLine
                        + ": unterminated multiline comment";
        SourceSpan openSpan = SourceSpan.point(null, line, charPosInLine + 1);
        Diagnostic diag =
                Diagnostic.error(DiagnosticCode.E0002, formattedMessage, openSpan)
                        .primaryLabel("unterminated multiline comment starting here")
                        .help("close the multiline comment with '#)'")
                        .build();
        return new ParseException(formattedMessage, line, charPosInLine + 1, true, true, diag);
    }

    /**
     * Builds a lexical {@link ParseException} for leading-zero decimal literals ({@code E0007}).
     */
    public static ParseException leadingZeroError(LexToken token, String rawMessage) {
        String formattedMessage =
                "Lexical error at line "
                        + token.line()
                        + ":"
                        + token.charPositionInLine()
                        + ": "
                        + rawMessage;
        Diagnostic diag =
                Diagnostic.error(DiagnosticCode.E0007, formattedMessage, token.span())
                        .primaryLabel("leading zero on decimal literal")
                        .help(rawMessage)
                        .build();
        return new ParseException(
                formattedMessage, token.line(), token.column(), true, false, diag);
    }

    /**
     * Builds a {@code BIP069-D7} non-associativity {@link ParseException} ({@code E0006}) with a
     * secondary span pointing at the first operator.
     */
    public static ParseException nonAssociativeError(
            SourceSpan op1Span,
            SourceSpan op2Span,
            String op1Text,
            String op2Text,
            boolean isRange) {
        String msg =
                "Syntax error: operators '"
                        + op1Text
                        + "' and '"
                        + op2Text
                        + "' cannot be chained without parentheses";
        Diagnostic.Builder b =
                Diagnostic.error(DiagnosticCode.E0006, msg, op2Span)
                        .primaryLabel(
                                "cannot chain '" + op2Text + "' directly after '" + op1Text + "'")
                        .secondary(op1Span, "first operator '" + op1Text + "' here");
        if (!isRange) {
            b.help(
                    "combine conditions with 'and' / 'or' (e.g. 'a < b and b < c'), or add parentheses");
        } else {
            b.help("parenthesize range endpoints explicitly");
        }
        return new ParseException(msg, op2Span.line(), op2Span.column(), false, false, b.build());
    }

    /** Builds a fail-fast syntax {@link ParseException} at token index {@code pos}. */
    public static ParseException syntaxError(List<LexToken> tokens, int pos, String expectedHint) {
        int clamped = Math.min(Math.max(0, pos), tokens.size() - 1);
        LexToken offending = tokens.get(clamped);
        String legacyMessage = "Syntax error: unexpected " + offending.friendlyText();
        SourceSpan primarySpan = offending.span();

        LexToken unclosedParen = findUnclosedParen(tokens, clamped);
        boolean isUnclosed =
                unclosedParen != null
                        && (offending.kind() == TokenKind.EOF || isTopLevelDeclStarter(offending));

        DiagnosticCode code;
        String primaryLabel;
        if (isUnclosed) {
            code = DiagnosticCode.E0011;
            primaryLabel =
                    offending.kind() == TokenKind.EOF
                            ? "expected ')' before end of input"
                            : "expected ')' before " + offending.friendlyText();
        } else {
            code = classifySyntaxCode(tokens, clamped, offending);
            primaryLabel =
                    expectedHint != null
                            ? "expected " + expectedHint
                            : "unexpected " + offending.friendlyText();
        }

        Diagnostic.Builder b =
                Diagnostic.error(code, legacyMessage, primarySpan).primaryLabel(primaryLabel);
        if (isUnclosed) {
            b.secondary(unclosedParen.span(), "'(' opened here");
        }
        addCommonMistakeHelps(b, tokens, clamped, offending);
        return new ParseException(
                legacyMessage,
                offending.line(),
                offending.column(),
                false,
                offending.kind() == TokenKind.EOF,
                b.build());
    }

    /** Builds a clean depth-limit {@link ParseException} to prevent {@link StackOverflowError}. */
    public static ParseException nestingTooDeep(LexToken offending) {
        String msg = "Syntax error: expression nesting exceeds maximum depth";
        Diagnostic diag =
                Diagnostic.error(DiagnosticCode.E0010, msg, offending.span())
                        .primaryLabel("nesting too deep")
                        .build();
        return new ParseException(msg, offending.line(), offending.column(), false, false, diag);
    }

    private static DiagnosticCode classifyLexical(String msg, boolean unterminated) {
        if (unterminated) {
            return DiagnosticCode.E0002;
        }
        String lower = msg.toLowerCase(Locale.ROOT);
        if (lower.contains("unterminated") || lower.contains("token recognition error at: '\"")) {
            return DiagnosticCode.E0002;
        }
        if (lower.contains("escape")) {
            return DiagnosticCode.E0003;
        }
        return DiagnosticCode.E0001;
    }

    private static DiagnosticCode classifySyntaxCode(
            List<LexToken> tokens, int idx, LexToken offending) {
        LexToken prev = prevNonNewlineToken(tokens, idx);
        if (prev != null) {
            if (prev.kind().isNumericLiteral()
                    && offending.kind() == TokenKind.ID
                    && prev.stopIndex() + 1 == offending.startIndex()) {
                return DiagnosticCode.E0004;
            }
            if (prev.kind() == TokenKind.COLON) {
                return DiagnosticCode.E0013;
            }
            if (prev.kind() == TokenKind.ASSIGN
                    || prev.kind() == TokenKind.PLUS
                    || prev.kind() == TokenKind.MINUS
                    || prev.kind() == TokenKind.MUL
                    || prev.kind() == TokenKind.DIV) {
                return DiagnosticCode.E0012;
            }
        }
        return DiagnosticCode.E0010;
    }

    private static LexToken findUnclosedParen(List<LexToken> tokens, int limit) {
        if (limit <= 0) {
            return null;
        }
        Deque<LexToken> stack = new ArrayDeque<>();
        int count = Math.min(limit, tokens.size());
        for (int i = 0; i < count; i++) {
            LexToken t = tokens.get(i);
            if (t.kind() == TokenKind.LPAREN) {
                stack.push(t);
            } else if (t.kind() == TokenKind.RPAREN && !stack.isEmpty()) {
                stack.pop();
            }
        }
        return stack.isEmpty() ? null : stack.peek();
    }

    private static boolean isTopLevelDeclStarter(LexToken token) {
        return token.charPositionInLine() == 0
                && (token.kind() == TokenKind.DEF
                        || token.kind() == TokenKind.VAR
                        || token.kind() == TokenKind.EXPORT);
    }

    private static void addCommonMistakeHelps(
            Diagnostic.Builder builder, List<LexToken> tokens, int idx, LexToken offending) {
        if (offending.kind() == TokenKind.EQ) {
            int prev1Idx = prevNonNewlineIndex(tokens, idx);
            if (prev1Idx >= 0 && tokens.get(prev1Idx).kind() == TokenKind.ID) {
                int prev2Idx = prevNonNewlineIndex(tokens, prev1Idx);
                if (prev2Idx >= 0
                        && (tokens.get(prev2Idx).kind() == TokenKind.DEF
                                || tokens.get(prev2Idx).kind() == TokenKind.VAR)) {
                    builder.help("use '=' for definitions, not '==' (comparison)");
                }
            }
        } else if (offending.kind() == TokenKind.AXIOM || offending.kind().isEffectModifier()) {
            LexToken prev1 = prevNonNewlineToken(tokens, idx);
            if (prev1 != null
                    && (prev1.kind() == TokenKind.AXIOM || prev1.kind().isEffectModifier())) {
                builder.help(
                        "write function/init modifiers in canonical BIP044 order: [axiom] [const|mut] [borrowed|shared] [pure|volatile|io] [nothrow] [threadsafe] [algebraic...] [calling ...]");
            }
        } else if (offending.kind() == TokenKind.THEN) {
            if (isAfterLoopHeader(tokens, idx)) {
                builder.help(
                        "use 'do' before a 'while' or 'for' loop body: 'while <cond> do ( ... )'");
            }
        }
    }

    private static boolean isAfterLoopHeader(List<LexToken> tokens, int beforeIdx) {
        int depth = 0;
        for (int i = beforeIdx - 1; i >= 0; i--) {
            TokenKind kind = tokens.get(i).kind();
            if (kind == TokenKind.RPAREN) {
                depth++;
            } else if (kind == TokenKind.LPAREN) {
                if (depth == 0) {
                    return false;
                }
                depth--;
            } else if (depth == 0) {
                if (kind == TokenKind.WHILE || kind == TokenKind.FOR) {
                    return true;
                }
                if (kind == TokenKind.IF
                        || kind == TokenKind.CASE
                        || kind == TokenKind.PARALLEL
                        || kind == TokenKind.DO
                        || kind == TokenKind.SEMICOLON) {
                    return false;
                }
            }
        }
        return false;
    }

    private static int prevNonNewlineIndex(List<LexToken> tokens, int beforeIdx) {
        for (int i = beforeIdx - 1; i >= 0; i--) {
            if (tokens.get(i).kind() != TokenKind.NL) {
                return i;
            }
        }
        return -1;
    }

    private static LexToken prevNonNewlineToken(List<LexToken> tokens, int beforeIdx) {
        int idx = prevNonNewlineIndex(tokens, beforeIdx);
        return idx >= 0 ? tokens.get(idx) : null;
    }
}
