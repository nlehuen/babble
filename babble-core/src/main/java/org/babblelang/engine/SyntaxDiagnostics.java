package org.babblelang.engine;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import org.antlr.v4.runtime.CharStream;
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

    /**
     * Rejects Trojan Source bidirectional Unicode override and isolate control characters ({@code
     * U+202A}–{@code U+202E}, {@code U+2066}–{@code U+2069}) anywhere in raw source text ({@code
     * BIP066-I2}, {@code E0005}).
     */
    static void checkUnicodeDirectionality(CharStream input) {
        int n = input.size();
        int line = 1;
        int charPosInLine = 0;
        for (int i = 1; i <= n; i++) {
            int cp = input.LA(i);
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
                throw new ParseFailure(msg, line, charPosInLine + 1, true, false, diag);
            }
            if (cp == '\n') {
                line++;
                charPosInLine = 0;
            } else {
                charPosInLine++;
            }
        }
    }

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
        } else {
            b.primaryLabel("unexpected character");
            if (msg.contains("'{'") || msg.contains("'}'")) {
                b.help("Babble uses '( ... )' instead of '{ ... }' for blocks");
            }
        }
        return b.build();
    }

    /** Builds a structured lexical {@link Diagnostic} for multiline or scalar-escape errors. */
    static Diagnostic multilineLexicalDiagnostic(
            Token token,
            String formattedMessage,
            String rawMessage,
            boolean unterminated,
            boolean invalidCodePoint) {
        SourceSpan openSpan =
                SourceSpan.point(null, token.getLine(), token.getCharPositionInLine() + 1);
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
        return b.build();
    }

    /** Builds a structured lexical {@link Diagnostic} for an unterminated `#( ... #)` comment. */
    static Diagnostic unterminatedCommentDiagnostic(Token token, String formattedMessage) {
        SourceSpan openSpan =
                SourceSpan.point(null, token.getLine(), token.getCharPositionInLine() + 1);
        return Diagnostic.error(DiagnosticCode.E0002, formattedMessage, openSpan)
                .primaryLabel("unterminated multiline comment starting here")
                .help("close the multiline comment with '#)'")
                .build();
    }

    /**
     * Enforces {@code BIP069-D7} non-associativity on range operators ({@code ..}, {@code ..<}) and
     * predicate operators ({@code <}, {@code <=}, {@code ==}, {@code !=}, {@code >=}, {@code >},
     * {@code is}, {@code in}, {@code not in}), throwing {@link ParseFailure} ({@code E0006}) on
     * unparenthesized direct chaining.
     */
    static void checkNonAssociativeOperators(org.antlr.v4.runtime.tree.ParseTree node) {
        for (int i = 0; i < node.getChildCount(); i++) {
            checkNonAssociativeOperators(node.getChild(i));
        }
        if (node instanceof BabbleParser.RangeExpressionContext r) {
            if (r.left instanceof BabbleParser.RangeExpressionContext leftR) {
                throw nonAssocFailure(leftR.op, r.op, leftR.op.getText(), r.op.getText(), true);
            }
        } else if (isPredicateNode(node)) {
            org.antlr.v4.runtime.ParserRuleContext prc =
                    (org.antlr.v4.runtime.ParserRuleContext) node;
            org.antlr.v4.runtime.ParserRuleContext left = predicateLeft(prc);
            if (isPredicateNode(left)) {
                throw nonAssocFailure(
                        predicateOpToken(left),
                        predicateOpToken(prc),
                        predicateOpText(left),
                        predicateOpText(prc),
                        false);
            }
            org.antlr.v4.runtime.ParserRuleContext right = predicateRight(prc);
            if (isPredicateNode(right)) {
                throw nonAssocFailure(
                        predicateOpToken(prc),
                        predicateOpToken(right),
                        predicateOpText(prc),
                        predicateOpText(right),
                        false);
            }
        }
    }

    private static boolean isPredicateNode(org.antlr.v4.runtime.tree.ParseTree node) {
        if (node instanceof BabbleParser.IsExpressionContext
                || node instanceof BabbleParser.InExpressionContext) {
            return true;
        }
        if (node instanceof BabbleParser.BinaryOpContext bin) {
            int t = bin.op.getType();
            return t == BabbleLexer.LT
                    || t == BabbleLexer.LTE
                    || t == BabbleLexer.EQ
                    || t == BabbleLexer.NEQ
                    || t == BabbleLexer.GTE
                    || t == BabbleLexer.GT;
        }
        return false;
    }

    private static org.antlr.v4.runtime.ParserRuleContext predicateLeft(
            org.antlr.v4.runtime.ParserRuleContext node) {
        if (node instanceof BabbleParser.IsExpressionContext isCtx) {
            return isCtx.left;
        }
        if (node instanceof BabbleParser.InExpressionContext inCtx) {
            return inCtx.left;
        }
        return ((BabbleParser.BinaryOpContext) node).left;
    }

    private static org.antlr.v4.runtime.ParserRuleContext predicateRight(
            org.antlr.v4.runtime.ParserRuleContext node) {
        if (node instanceof BabbleParser.InExpressionContext inCtx) {
            return inCtx.right;
        }
        if (node instanceof BabbleParser.BinaryOpContext bin) {
            return bin.right;
        }
        return null;
    }

    private static Token predicateOpToken(org.antlr.v4.runtime.ParserRuleContext node) {
        if (node instanceof BabbleParser.IsExpressionContext isCtx) {
            return isCtx.IS().getSymbol();
        }
        if (node instanceof BabbleParser.InExpressionContext inCtx) {
            return inCtx.negated != null ? inCtx.negated : inCtx.IN().getSymbol();
        }
        return ((BabbleParser.BinaryOpContext) node).op;
    }

    private static String predicateOpText(org.antlr.v4.runtime.ParserRuleContext node) {
        if (node instanceof BabbleParser.IsExpressionContext) {
            return "is";
        }
        if (node instanceof BabbleParser.InExpressionContext inCtx) {
            return inCtx.negated != null ? "not in" : "in";
        }
        return ((BabbleParser.BinaryOpContext) node).op.getText();
    }

    private static ParseFailure nonAssocFailure(
            Token op1, Token op2, String op1Text, String op2Text, boolean isRange) {
        String msg =
                "Syntax error: operators '"
                        + op1Text
                        + "' and '"
                        + op2Text
                        + "' cannot be chained without parentheses";
        Diagnostic.Builder b =
                Diagnostic.error(DiagnosticCode.E0006, msg, AstSpans.of(op2))
                        .primaryLabel(
                                "cannot chain '" + op2Text + "' directly after '" + op1Text + "'")
                        .secondary(AstSpans.of(op1), "first operator '" + op1Text + "' here");
        if (!isRange) {
            b.help(
                    "combine conditions with 'and' / 'or' (e.g. 'a < b and b < c'), or add parentheses");
        } else {
            b.help("parenthesize range endpoints explicitly");
        }
        return new ParseFailure(
                msg, op2.getLine(), op2.getCharPositionInLine() + 1, false, false, b.build());
    }

    /** Builds a structured lexical {@link Diagnostic} for leading-zero decimal literals (E0007). */
    static Diagnostic leadingZeroDiagnostic(
            Token token, String formattedMessage, String rawMessage) {
        SourceSpan span = AstSpans.of(token);
        return Diagnostic.error(DiagnosticCode.E0007, formattedMessage, span)
                .primaryLabel("leading zero on decimal literal")
                .help(rawMessage)
                .build();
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
        SourceSpan primarySpan = AstSpans.of(offending);

        // Check for an unclosed '(' on the token stream before the offending token.
        Token unclosedParen = findUnclosedParen(tokens, offending);
        boolean isUnclosed =
                unclosedParen != null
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
            code = classifySyntaxCode(tokens, offending);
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
        String lower = msg.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("unterminated") || lower.contains("token recognition error at: '\"")) {
            return DiagnosticCode.E0002;
        }
        if (lower.contains("escape")) {
            return DiagnosticCode.E0003;
        }
        return DiagnosticCode.E0001;
    }

    private static DiagnosticCode classifySyntaxCode(CommonTokenStream tokens, Token offending) {
        Token prev = prevDefaultToken(tokens, offending.getTokenIndex());
        if (prev != null) {
            if ((prev.getType() == BabbleLexer.INT
                            || prev.getType() == BabbleLexer.LONG_LIT
                            || prev.getType() == BabbleLexer.FLOAT16_LIT
                            || prev.getType() == BabbleLexer.BFLOAT16_LIT
                            || prev.getType() == BabbleLexer.FLOAT_LIT
                            || prev.getType() == BabbleLexer.DOUBLE_LIT)
                    && offending.getType() == BabbleLexer.ID
                    && prev.getStopIndex() + 1 == offending.getStartIndex()) {
                return DiagnosticCode.E0004;
            }
            if (prev.getType() == BabbleLexer.COLON) {
                return DiagnosticCode.E0013;
            }
            if (prev.getType() == BabbleLexer.ASSIGN
                    || "+".equals(prev.getText())
                    || "-".equals(prev.getText())
                    || "*".equals(prev.getText())
                    || "/".equals(prev.getText())) {
                return DiagnosticCode.E0012;
            }
        }
        return DiagnosticCode.E0010;
    }

    private static String expectedHint(RecognitionException recognition, BabbleParser parser) {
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
            case BabbleLexer.FLOAT16_LIT,
                    BabbleLexer.BFLOAT16_LIT,
                    BabbleLexer.FLOAT_LIT,
                    BabbleLexer.DOUBLE_LIT ->
                    "floating-point literal";
            case BabbleLexer.STRING,
                    BabbleLexer.RAW_STRING,
                    BabbleLexer.MULTILINE_STRING,
                    BabbleLexer.RAW_MULTILINE_STRING ->
                    "string literal";
            case BabbleLexer.CHAR_LIT -> "character literal";
            default -> {
                String literal = vocab.getLiteralName(tokenType);
                if (literal != null) {
                    yield literal;
                }
                String sym = vocab.getSymbolicName(tokenType);
                yield sym != null ? sym.toLowerCase(java.util.Locale.ROOT) : null;
            }
        };
    }

    static String friendlyToken(Token token) {
        return switch (token.getType()) {
            case Token.EOF -> "end of input";
            case BabbleLexer.NL -> "end of line";
            default -> "'" + token.getText() + "'";
        };
    }

    private static Token findUnclosedParen(CommonTokenStream tokens, Token offending) {
        int limit = offending.getTokenIndex();
        if (limit <= 0) {
            return null;
        }
        Deque<Token> stack = new ArrayDeque<>();
        int count = Math.min(limit, tokens.size());
        for (int i = 0; i < count; i++) {
            Token t = tokens.get(i);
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
        int idx = offending.getTokenIndex();
        // `def x == 1` or `var x == 1`
        if (offending.getType() == BabbleLexer.EQ) {
            Token prev1 = prevDefaultToken(tokens, idx);
            Token prev2 = prev1 != null ? prevDefaultToken(tokens, prev1.getTokenIndex()) : null;
            if (prev1 != null
                    && prev1.getType() == BabbleLexer.ID
                    && prev2 != null
                    && (prev2.getType() == BabbleLexer.DEF || prev2.getType() == BabbleLexer.VAR)) {
                builder.help("use '=' for definitions, not '==' (comparison)");
            }
        } else if (offending.getType() == BabbleLexer.AXIOM
                || isFnEffectModifier(offending.getType())) {
            Token prev1 = prevDefaultToken(tokens, idx);
            if (prev1 != null
                    && (prev1.getType() == BabbleLexer.AXIOM
                            || isFnEffectModifier(prev1.getType()))) {
                builder.help(
                        "write function/init modifiers in canonical BIP044 order: [axiom] [const|mut] [borrowed|shared] [pure|volatile|io] [nothrow] [threadsafe] [algebraic...] [calling ...]");
            }
        } else if (offending.getType() == BabbleLexer.THEN) {
            if (isAfterLoopHeader(tokens, idx)) {
                builder.help(
                        "use 'do' before a 'while' or 'for' loop body: 'while <cond> do ( ... )'");
            }
        }
    }

    private static boolean isFnEffectModifier(int type) {
        return switch (type) {
            case BabbleLexer.CONST,
                    BabbleLexer.MUT,
                    BabbleLexer.BORROWED,
                    BabbleLexer.SHARED,
                    BabbleLexer.PURE,
                    BabbleLexer.VOLATILE,
                    BabbleLexer.IO,
                    BabbleLexer.NOTHROW,
                    BabbleLexer.THREADSAFE,
                    BabbleLexer.IDEMPOTENT,
                    BabbleLexer.COMMUTATIVE,
                    BabbleLexer.ASSOCIATIVE,
                    BabbleLexer.MONOTONE,
                    BabbleLexer.INJECTIVE ->
                    true;
            default -> false;
        };
    }

    private static boolean isAfterLoopHeader(CommonTokenStream tokens, int beforeIdx) {
        int depth = 0;
        for (int i = beforeIdx - 1; i >= 0; i--) {
            Token t = tokens.get(i);
            if (t.getChannel() != Token.DEFAULT_CHANNEL) {
                continue;
            }
            int type = t.getType();
            if (type == BabbleLexer.RPAREN) {
                depth++;
            } else if (type == BabbleLexer.LPAREN) {
                if (depth == 0) {
                    return false;
                }
                depth--;
            } else if (depth == 0) {
                if (type == BabbleLexer.WHILE || type == BabbleLexer.FOR) {
                    return true;
                }
                if (type == BabbleLexer.IF
                        || type == BabbleLexer.CASE
                        || type == BabbleLexer.PARALLEL
                        || type == BabbleLexer.DO
                        || type == BabbleLexer.SEMICOLON) {
                    return false;
                }
            }
        }
        return false;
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
