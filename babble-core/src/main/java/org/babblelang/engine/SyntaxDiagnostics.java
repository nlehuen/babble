package org.babblelang.engine;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.Vocabulary;
import org.antlr.v4.runtime.misc.IntervalSet;
import org.babblelang.analysis.AstSpans;
import org.babblelang.common.SourceSpan;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.DiagnosticCode;
import org.babblelang.parser.BabbleLexer;
import org.babblelang.parser.BabbleParser;

/**
 * Rich fail-fast lexical and syntax diagnostic builder ({@code BIP062-D13}): friendly token names,
 * expected-token hints, unclosed-delimiter secondary spans ({@code (}, {@code "}, {@code """}), and
 * common-mistake {@code = help:} suggestions while preserving legacy {@code ParseFailure} messages.
 */
final class SyntaxDiagnostics {
    private static final int MAX_EXPECTED_HINTS = 4;

    private SyntaxDiagnostics() {}

    /** Builds a structured lexical {@link Diagnostic} for an ANTLR lexer error. */
    static Diagnostic lexicalDiagnostic(
            int line, int charPosInLine, String msg, boolean unterminated) {
        int col = Math.max(1, charPosInLine + 1);
        SourceSpan span = SourceSpan.point(null, line, col);
        DiagnosticCode code = classifyLexical(msg, unterminated);
        String fullMsg = "Lexical error at line " + line + ":" + charPosInLine + ": " + msg;
        Diagnostic.Builder b = Diagnostic.error(code, fullMsg, span);
        if (code == DiagnosticCode.E0002) {
            b.primaryLabel("unterminated string or character literal");
            b.help("close the literal with a matching delimiter");
        } else if (code == DiagnosticCode.E0003) {
            b.primaryLabel("invalid escape sequence");
            b.help(
                    "use a valid escape (\\n, \\t, \\r, \\\\, \\\", \\', \\uXXXX) or a raw string r\"...\"");
        } else if (code == DiagnosticCode.E0004) {
            b.primaryLabel("malformed numeric literal");
        } else {
            b.primaryLabel("unexpected character");
            if (msg != null && (msg.contains("'{'") || msg.contains("'}'"))) {
                b.help("Babble uses '( ... )' instead of '{ ... }' for blocks");
            }
        }
        return b.build();
    }

    /** Builds a structured lexical {@link Diagnostic} for multiline string validation errors. */
    static Diagnostic multilineLexicalDiagnostic(
            Token token, String formattedMessage, String rawMessage, boolean unterminated) {
        SourceSpan openSpan =
                token != null
                        ? SourceSpan.point(null, token.getLine(), token.getCharPositionInLine() + 1)
                        : SourceSpan.UNKNOWN;
        DiagnosticCode code = classifyLexical(rawMessage, unterminated);
        Diagnostic.Builder b = Diagnostic.error(code, formattedMessage, openSpan);
        if (code == DiagnosticCode.E0002) {
            b.primaryLabel("unterminated multiline string starting here");
            b.help("close the multiline string with '\"\"\"'");
        } else if (code == DiagnosticCode.E0003) {
            b.primaryLabel("invalid escape sequence in multiline string");
        } else {
            b.primaryLabel(rawMessage != null ? rawMessage : "invalid multiline string");
        }
        return b.build();
    }

    /**
     * Builds a structured parse {@link Diagnostic} for an ANTLR {@link
     * org.antlr.v4.runtime.misc.ParseCancellationException}.
     */
    static Diagnostic parseDiagnostic(
            CommonTokenStream tokens,
            BabbleParser parser,
            Token offending,
            RecognitionException recognition,
            String legacyMessage) {
        SourceSpan primarySpan = offending != null ? AstSpans.of(offending) : SourceSpan.UNKNOWN;

        // Check for an unclosed '(' on the token stream before the offending token.
        Token unclosedParen = findUnclosedParen(tokens, offending);
        boolean isUnclosed =
                unclosedParen != null
                        && offending != null
                        && (offending.getType() == Token.EOF || isTopLevelDeclStarter(offending));

        DiagnosticCode code;
        String message = legacyMessage;
        String primaryLabel;
        if (isUnclosed) {
            code = DiagnosticCode.E0011;
            primaryLabel =
                    offending.getType() == Token.EOF
                            ? "expected ')' before end of input"
                            : "expected ')' before " + friendlyToken(offending);
        } else {
            String expected = expectedHint(recognition, parser);
            code = classifySyntaxCode(recognition, parser, tokens, offending);
            primaryLabel =
                    expected != null
                            ? "expected " + expected
                            : "unexpected " + friendlyToken(offending);
        }

        Diagnostic.Builder b =
                Diagnostic.error(code, message, primarySpan).primaryLabel(primaryLabel);
        if (isUnclosed) {
            b.secondary(AstSpans.of(unclosedParen), "'(' opened here");
        }

        addCommonMistakeHelps(b, tokens, offending);
        return b.build();
    }

    private static DiagnosticCode classifyLexical(String msg, boolean unterminated) {
        if (unterminated) {
            return DiagnosticCode.E0002;
        }
        if (msg == null) {
            return DiagnosticCode.E0001;
        }
        String lower = msg.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("unterminated") || lower.contains("token recognition error at: '\"")) {
            return DiagnosticCode.E0002;
        }
        if (lower.contains("escape") || lower.contains("\\u")) {
            return DiagnosticCode.E0003;
        }
        if (lower.contains("number")
                || lower.contains("numeric")
                || lower.contains("digit")
                || lower.contains("token recognition error at: '0x")
                || lower.contains("token recognition error at: '0b")) {
            return DiagnosticCode.E0004;
        }
        return DiagnosticCode.E0001;
    }

    private static DiagnosticCode classifySyntaxCode(
            RecognitionException recognition,
            BabbleParser parser,
            CommonTokenStream tokens,
            Token offending) {
        if (tokens != null && offending != null) {
            Token prev = prevDefaultToken(tokens, offending.getTokenIndex());
            if (prev != null
                    && (prev.getType() == BabbleLexer.INT
                            || prev.getType() == BabbleLexer.DOUBLE_LIT)
                    && offending.getType() == BabbleLexer.ID
                    && prev.getStopIndex() + 1 == offending.getStartIndex()) {
                return DiagnosticCode.E0004;
            }
            if (prev != null && prev.getType() == BabbleLexer.COLON) {
                return DiagnosticCode.E0013;
            }
            if (prev != null
                    && (prev.getType() == BabbleLexer.ASSIGN
                            || "+".equals(prev.getText())
                            || "-".equals(prev.getText())
                            || "*".equals(prev.getText())
                            || "/".equals(prev.getText()))) {
                return DiagnosticCode.E0012;
            }
        }
        if (recognition == null || parser == null) {
            return DiagnosticCode.E0010;
        }
        try {
            IntervalSet expected = recognition.getExpectedTokens();
            if (expected != null && !expected.isNil()) {
                boolean hasIdent = expected.contains(BabbleLexer.ID);
                boolean hasInt = expected.contains(BabbleLexer.INT);
                boolean hasColon = expected.contains(BabbleLexer.COLON);
                if (hasIdent && !hasInt && !hasColon && expected.size() <= 3) {
                    return DiagnosticCode.E0013;
                }
            }
        } catch (RuntimeException ignored) {
            // Fall through.
        }
        return DiagnosticCode.E0010;
    }

    private static String expectedHint(RecognitionException recognition, BabbleParser parser) {
        if (recognition == null || parser == null) {
            return null;
        }
        IntervalSet expected;
        try {
            expected = recognition.getExpectedTokens();
        } catch (RuntimeException e) {
            return null;
        }
        if (expected == null || expected.isNil()) {
            return null;
        }
        Vocabulary vocab = parser.getVocabulary();
        List<String> names = new ArrayList<>();
        for (int type : expected.toList()) {
            String friendly = friendlyTokenType(type, vocab);
            if (friendly != null && !names.contains(friendly)) {
                names.add(friendly);
                if (names.size() > MAX_EXPECTED_HINTS) {
                    return null;
                }
            }
        }
        if (names.isEmpty()) {
            return null;
        }
        if (names.size() == 1) {
            return names.get(0);
        }
        if (names.size() == 2) {
            return names.get(0) + " or " + names.get(1);
        }
        return String.join(", ", names.subList(0, names.size() - 1))
                + ", or "
                + names.get(names.size() - 1);
    }

    /** Friendly human-readable description of a token type. */
    static String friendlyTokenType(int tokenType, Vocabulary vocab) {
        return switch (tokenType) {
            case Token.EOF -> "end of input";
            case BabbleLexer.NL -> "newline";
            case BabbleLexer.ID -> "identifier";
            case BabbleLexer.INT, BabbleLexer.LONG_LIT -> "integer literal";
            case BabbleLexer.FLOAT_LIT, BabbleLexer.DOUBLE_LIT -> "floating-point literal";
            case BabbleLexer.STRING,
                    BabbleLexer.RAW_STRING,
                    BabbleLexer.MULTILINE_STRING,
                    BabbleLexer.RAW_MULTILINE_STRING ->
                    "string literal";
            case BabbleLexer.CHAR_LIT -> "character literal";
            case BabbleLexer.LPAREN -> "'('";
            case BabbleLexer.RPAREN -> "')'";
            case BabbleLexer.COMMA -> "','";
            case BabbleLexer.COLON -> "':'";
            case BabbleLexer.SEMICOLON -> "';'";
            case BabbleLexer.ASSIGN -> "'='";
            case BabbleLexer.ARROW -> "'->'";
            default -> {
                String literal = vocab != null ? vocab.getLiteralName(tokenType) : null;
                if (literal != null) {
                    yield literal;
                }
                String sym = vocab != null ? vocab.getSymbolicName(tokenType) : null;
                yield sym != null ? sym.toLowerCase(java.util.Locale.ROOT) : null;
            }
        };
    }

    static String friendlyToken(Token token) {
        if (token == null) {
            return "end of input";
        }
        return switch (token.getType()) {
            case Token.EOF -> "end of input";
            case BabbleLexer.NL -> "end of line";
            default -> "'" + token.getText() + "'";
        };
    }

    private static Token findUnclosedParen(CommonTokenStream tokens, Token offending) {
        if (tokens == null || offending == null) {
            return null;
        }
        int limit = offending.getTokenIndex();
        if (limit <= 0) {
            return null;
        }
        Deque<Token> stack = new ArrayDeque<>();
        int count = Math.min(limit, tokens.size());
        for (int i = 0; i < count; i++) {
            Token t = tokens.get(i);
            if (t.getChannel() != Token.DEFAULT_CHANNEL) {
                continue;
            }
            if (t.getType() == BabbleLexer.LPAREN) {
                stack.push(t);
            } else if (t.getType() == BabbleLexer.RPAREN && !stack.isEmpty()) {
                stack.pop();
            }
        }
        return stack.isEmpty() ? null : stack.peek();
    }

    private static boolean isTopLevelDeclStarter(Token token) {
        return token.getCharPositionInLine() == 0
                && (token.getType() == BabbleLexer.DEF
                        || token.getType() == BabbleLexer.VAR
                        || token.getType() == BabbleLexer.EXPORT);
    }

    private static void addCommonMistakeHelps(
            Diagnostic.Builder builder, CommonTokenStream tokens, Token offending) {
        if (tokens == null || offending == null) {
            return;
        }
        int idx = offending.getTokenIndex();
        // 1. `def x == 1` or `var x == 1`
        if (offending.getType() == BabbleLexer.EQ) {
            Token prev1 = prevDefaultToken(tokens, idx);
            Token prev2 = prev1 != null ? prevDefaultToken(tokens, prev1.getTokenIndex()) : null;
            if (prev1 != null
                    && prev1.getType() == BabbleLexer.ID
                    && prev2 != null
                    && (prev2.getType() == BabbleLexer.DEF || prev2.getType() == BabbleLexer.VAR)) {
                builder.help("use '=' for definitions, not '==' (comparison)");
                return;
            }
        }
        // 2. `if cond (...)` missing `then`
        if (offending.getType() == BabbleLexer.LPAREN) {
            int scan = idx - 1;
            int steps = 0;
            while (scan >= 0 && steps < 12) {
                Token t = tokens.get(scan--);
                if (t.getChannel() != Token.DEFAULT_CHANNEL) {
                    continue;
                }
                if (t.getType() == BabbleLexer.NL || t.getType() == BabbleLexer.THEN) {
                    break;
                }
                if (t.getType() == BabbleLexer.IF || t.getType() == BabbleLexer.WHILE) {
                    builder.help(
                            "Babble '"
                                    + t.getText()
                                    + "' requires 'then' before the body: "
                                    + t.getText()
                                    + " <cond> then ( ... )");
                    return;
                }
                steps++;
            }
        }
    }

    private static Token prevDefaultToken(CommonTokenStream tokens, int beforeIndex) {
        for (int i = beforeIndex - 1; i >= 0; i--) {
            Token t = tokens.get(i);
            if (t.getChannel() == Token.DEFAULT_CHANNEL && t.getType() != BabbleLexer.NL) {
                return t;
            }
        }
        return null;
    }
}
