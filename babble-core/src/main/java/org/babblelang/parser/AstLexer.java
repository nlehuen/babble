package org.babblelang.parser;

import java.util.ArrayList;
import java.util.List;

/**
 * Hand-written fail-fast lexical scanner for Babble ({@code BIP015-D1}), ported from {@code
 * babble-syntax/lexer.ba} and matching {@code Babble.g4} and {@code BIP062} lexical diagnostics
 * byte-for-byte.
 */
public final class AstLexer {
    private final String source;
    private final int len;
    private int pos;
    private int line = 1;
    private int col;

    private AstLexer(String source) {
        this.source = source;
        this.len = source.length();
    }

    /**
     * Tokenizes {@code source} into an immutable list of default-channel tokens terminated by
     * {@link TokenKind#EOF}.
     *
     * @throws ParseException on any lexical error ({@code E0001}–{@code E0003}, {@code E0005},
     *     {@code E0007}, {@code E0008})
     */
    public static List<LexToken> lex(String source) {
        ParserDiagnostics.checkUnicodeDirectionality(source);
        return new AstLexer(source).scanAll();
    }

    private int peekAt(int offset) {
        int idx = pos + offset;
        return idx < len ? source.charAt(idx) : -1;
    }

    private char advance() {
        char c = source.charAt(pos++);
        if (c == '\n') {
            line++;
            col = 0;
        } else {
            col++;
        }
        return c;
    }

    private List<LexToken> scanAll() {
        List<LexToken> tokens = new ArrayList<>(Math.max(16, len / 4));
        while (pos < len) {
            char c = source.charAt(pos);
            if (c == ' ' || c == '\t') {
                advance();
                continue;
            }
            int startPos = pos;
            int startLine = line;
            int startCol = col;

            if (c == '\r') {
                if (peekAt(1) == '\n') {
                    pos += 2;
                    line++;
                    col = 0;
                    tokens.add(
                            new LexToken(
                                    TokenKind.NL, "\r\n", startLine, startCol, startPos, pos - 1));
                    continue;
                }
                throw ParserDiagnostics.lexicalError(
                        startLine, startCol, "token recognition error at: '\\r'", false, false);
            }
            if (c == '\n') {
                advance();
                tokens.add(
                        new LexToken(TokenKind.NL, "\n", startLine, startCol, startPos, startPos));
                continue;
            }

            // Comments: #( ... #) or # ...
            if (c == '#') {
                if (peekAt(1) == '(') {
                    pos += 2;
                    col += 2;
                    boolean closed = false;
                    while (pos < len) {
                        if (source.charAt(pos) == '#' && peekAt(1) == ')') {
                            pos += 2;
                            col += 2;
                            closed = true;
                            break;
                        }
                        advance();
                    }
                    if (!closed) {
                        throw ParserDiagnostics.unterminatedCommentError(startLine, startCol);
                    }
                    continue;
                }
                pos++;
                col++;
                while (pos < len) {
                    char ch = source.charAt(pos);
                    if (ch == '\r' || ch == '\n') {
                        break;
                    }
                    advance();
                }
                continue;
            }

            // Raw strings: r"""...""" or r"..."
            if (c == 'r' && peekAt(1) == '"') {
                if (peekAt(2) == '"' && peekAt(3) == '"') {
                    tokens.add(scanMultilineString(true, startPos, startLine, startCol));
                    continue;
                }
                LexToken raw = tryScanRawString(startPos, startLine, startCol);
                if (raw != null) {
                    tokens.add(raw);
                    continue;
                }
                // ANTLR maximal-munch parity: an unclosed single-line r"..." falls back to ID 'r'
                // so the following '"' reports the unterminated string error at its own column.
            }

            // Regular or multiline strings
            if (c == '"') {
                if (peekAt(1) == '"' && peekAt(2) == '"') {
                    tokens.add(scanMultilineString(false, startPos, startLine, startCol));
                    continue;
                }
                tokens.add(scanString(startPos, startLine, startCol));
                continue;
            }

            // Character literal
            if (c == '\'') {
                tokens.add(scanChar(startPos, startLine, startCol));
                continue;
            }

            // Numbers
            if (isAsciiDigit(c)) {
                tokens.add(scanNumber(startPos, startLine, startCol));
                continue;
            }

            // Identifiers & keywords
            if (isIdentStart(c)) {
                advance();
                while (pos < len && isIdentPart(source.charAt(pos))) {
                    advance();
                }
                String word = source.substring(startPos, pos);
                TokenKind kind = TokenKind.lookupKeyword(word);
                tokens.add(new LexToken(kind, word, startLine, startCol, startPos, pos - 1));
                continue;
            }

            // Operators & punctuation
            LexToken op = tryScanOperator(c, startPos, startLine, startCol);
            if (op != null) {
                tokens.add(op);
                continue;
            }

            throw ParserDiagnostics.lexicalError(
                    startLine,
                    startCol,
                    "token recognition error at: '" + escapeForError(String.valueOf(c)) + "'",
                    false,
                    false);
        }
        tokens.add(new LexToken(TokenKind.EOF, "", line, col, pos, pos));
        return tokens;
    }

    private LexToken scanMultilineString(boolean raw, int startPos, int startLine, int startCol) {
        int openLen = raw ? 4 : 3;
        pos += openLen;
        col += openLen;
        boolean closed = false;
        while (pos < len) {
            char c = source.charAt(pos);
            if (!raw && c == '\\') {
                advance();
                if (pos < len) {
                    advance();
                }
            } else if (c == '"' && peekAt(1) == '"' && peekAt(2) == '"') {
                pos += 3;
                col += 3;
                closed = true;
                break;
            } else {
                advance();
            }
        }
        String lit = source.substring(startPos, pos);
        if (!closed) {
            StringLiterals.LexicalError err =
                    StringLiterals.validateUnterminated(lit, startLine, startCol, raw);
            throw ParserDiagnostics.stringLiteralError(
                    err.line(),
                    err.charPositionInLine(),
                    err.formattedMessage(),
                    err.message(),
                    true,
                    err.atEnd(),
                    err.invalidCodePoint());
        }
        StringLiterals.LexicalError err =
                StringLiterals.validateMultiline(lit, startLine, startCol, raw);
        if (err != null) {
            throw ParserDiagnostics.stringLiteralError(
                    err.line(),
                    err.charPositionInLine(),
                    err.formattedMessage(),
                    err.message(),
                    false,
                    false,
                    err.invalidCodePoint());
        }
        TokenKind kind = raw ? TokenKind.RAW_MULTILINE_STRING : TokenKind.MULTILINE_STRING;
        return new LexToken(kind, lit, startLine, startCol, startPos, pos - 1);
    }

    private LexToken tryScanRawString(int startPos, int startLine, int startCol) {
        int scan = startPos + 2;
        while (scan < len) {
            char c = source.charAt(scan);
            if (c == '"') {
                int end = scan + 1;
                col += (end - pos);
                pos = end;
                String lit = source.substring(startPos, pos);
                return new LexToken(
                        TokenKind.RAW_STRING, lit, startLine, startCol, startPos, pos - 1);
            }
            if (c == '\r' || c == '\n') {
                return null;
            }
            scan++;
        }
        return null;
    }

    private LexToken scanString(int startPos, int startLine, int startCol) {
        advance(); // opening '"'
        while (pos < len) {
            char c = source.charAt(pos);
            if (c == '"') {
                advance();
                String lit = source.substring(startPos, pos);
                StringLiterals.LexicalError err =
                        StringLiterals.validateSingleLine(lit, startLine, startCol, false);
                if (err != null) {
                    throw ParserDiagnostics.stringLiteralError(
                            err.line(),
                            err.charPositionInLine(),
                            err.formattedMessage(),
                            err.message(),
                            false,
                            false,
                            err.invalidCodePoint());
                }
                return new LexToken(TokenKind.STRING, lit, startLine, startCol, startPos, pos - 1);
            }
            if (c == '\r' || c == '\n') {
                String snippet = source.substring(startPos, pos + 1);
                throw ParserDiagnostics.lexicalError(
                        startLine,
                        startCol,
                        "token recognition error at: '" + escapeForError(snippet) + "'",
                        true,
                        false);
            }
            if (c == '\\') {
                advance();
                if (!scanEscape()) {
                    String snippet = source.substring(startPos, Math.min(len, pos + 1));
                    throw ParserDiagnostics.lexicalError(
                            startLine,
                            startCol,
                            "token recognition error at: '" + escapeForError(snippet) + "'",
                            false,
                            false);
                }
            } else {
                advance();
            }
        }
        String snippet = source.substring(startPos, pos);
        throw ParserDiagnostics.lexicalError(
                startLine,
                startCol,
                "token recognition error at: '" + escapeForError(snippet) + "'",
                true,
                false);
    }

    private LexToken scanChar(int startPos, int startLine, int startCol) {
        advance(); // opening '\''
        if (pos >= len) {
            throw ParserDiagnostics.lexicalError(
                    startLine, startCol, "token recognition error at: '''", true, false);
        }
        char c = source.charAt(pos);
        if (c == '\'' || c == '\r' || c == '\n') {
            String snippet = source.substring(startPos, pos + 1);
            throw ParserDiagnostics.lexicalError(
                    startLine,
                    startCol,
                    "token recognition error at: '" + escapeForError(snippet) + "'",
                    false,
                    false);
        }
        if (c == '\\') {
            advance();
            if (!scanEscape()) {
                String snippet = source.substring(startPos, Math.min(len, pos + 1));
                throw ParserDiagnostics.lexicalError(
                        startLine,
                        startCol,
                        "token recognition error at: '" + escapeForError(snippet) + "'",
                        false,
                        false);
            }
        } else {
            advance();
        }
        if (pos >= len) {
            String snippet = source.substring(startPos, pos);
            throw ParserDiagnostics.lexicalError(
                    startLine,
                    startCol,
                    "token recognition error at: '" + escapeForError(snippet) + "'",
                    true,
                    false);
        }
        if (source.charAt(pos) != '\'') {
            String snippet = source.substring(startPos, pos + 1);
            throw ParserDiagnostics.lexicalError(
                    startLine,
                    startCol,
                    "token recognition error at: '" + escapeForError(snippet) + "'",
                    false,
                    false);
        }
        advance();
        String lit = source.substring(startPos, pos);
        StringLiterals.LexicalError err =
                StringLiterals.validateSingleLine(lit, startLine, startCol, true);
        if (err != null) {
            throw ParserDiagnostics.stringLiteralError(
                    err.line(),
                    err.charPositionInLine(),
                    err.formattedMessage(),
                    err.message(),
                    false,
                    false,
                    err.invalidCodePoint());
        }
        return new LexToken(TokenKind.CHAR_LIT, lit, startLine, startCol, startPos, pos - 1);
    }

    private boolean scanEscape() {
        if (pos >= len) {
            return false;
        }
        char c = source.charAt(pos);
        switch (c) {
            case 'b', 't', 'n', 'f', 'r', '"', '\'', '\\', '0' -> {
                advance();
                return true;
            }
            case 'x' -> {
                if (pos + 2 >= len
                        || !isHexDigit(source.charAt(pos + 1))
                        || !isHexDigit(source.charAt(pos + 2))) {
                    return false;
                }
                pos += 3;
                col += 3;
                return true;
            }
            case 'u' -> {
                if (peekAt(1) == '{') {
                    int j = pos + 2;
                    while (j < len && isHexDigit(source.charAt(j))) {
                        j++;
                    }
                    if (j >= len || source.charAt(j) != '}') {
                        return false;
                    }
                    int delta = j - pos + 1;
                    pos += delta;
                    col += delta;
                    return true;
                }
                if (pos + 4 >= len) {
                    return false;
                }
                for (int k = 1; k <= 4; k++) {
                    if (!isHexDigit(source.charAt(pos + k))) {
                        return false;
                    }
                }
                pos += 5;
                col += 5;
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    private LexToken scanNumber(int startPos, int startLine, int startCol) {
        if (source.charAt(pos) == '0' && pos + 2 < len) {
            char p = source.charAt(pos + 1);
            int radix =
                    switch (p) {
                        case 'x', 'X' -> 16;
                        case 'b', 'B' -> 2;
                        case 'o', 'O' -> 8;
                        default -> 10;
                    };
            if (radix != 10 && isRadixDigit(source.charAt(pos + 2), radix)) {
                pos += 2;
                col += 2;
                consumeDigitsWithSep(radix);
                if (radix == 16) {
                    int savedPos = pos;
                    int savedCol = col;
                    boolean hasHexFrac = false;
                    if (pos + 1 < len
                            && source.charAt(pos) == '.'
                            && isHexDigit(source.charAt(pos + 1))) {
                        advance();
                        consumeDigitsWithSep(16);
                        hasHexFrac = true;
                    }
                    if (tryConsumeExponent('p', 'P')) {
                        TokenKind hKind = consumeFloatSuffix(TokenKind.DOUBLE_LIT);
                        return new LexToken(
                                hKind,
                                source.substring(startPos, pos),
                                startLine,
                                startCol,
                                startPos,
                                pos - 1);
                    }
                    if (hasHexFrac) {
                        pos = savedPos;
                        col = savedCol;
                    }
                }
                TokenKind rKind = TokenKind.INT;
                if (pos < len && source.charAt(pos) == 'L') {
                    advance();
                    rKind = TokenKind.LONG_LIT;
                }
                return new LexToken(
                        rKind,
                        source.substring(startPos, pos),
                        startLine,
                        startCol,
                        startPos,
                        pos - 1);
            }
        }

        consumeDigitsWithSep(10);
        boolean isFrac = false;
        if (pos + 1 < len && source.charAt(pos) == '.' && isAsciiDigit(source.charAt(pos + 1))) {
            isFrac = true;
            advance();
            consumeDigitsWithSep(10);
        }
        boolean hasExp = tryConsumeExponent('e', 'E');
        TokenKind kind = (isFrac || hasExp) ? TokenKind.DOUBLE_LIT : TokenKind.INT;
        if (pos < len) {
            TokenKind floatKind = tryConsumeFloatSuffix();
            if (floatKind != null) {
                kind = floatKind;
            } else if (!isFrac && !hasExp && source.charAt(pos) == 'L') {
                advance();
                kind = TokenKind.LONG_LIT;
            }
        }
        String raw = source.substring(startPos, pos);
        LexToken tok = new LexToken(kind, raw, startLine, startCol, startPos, pos - 1);
        if (kind == TokenKind.INT || kind == TokenKind.LONG_LIT) {
            String err = NumericLiterals.leadingZeroError(raw);
            if (err != null) {
                throw ParserDiagnostics.leadingZeroError(tok, err);
            }
        }
        return tok;
    }

    private TokenKind consumeFloatSuffix(TokenKind defaultKind) {
        TokenKind suf = tryConsumeFloatSuffix();
        return suf != null ? suf : defaultKind;
    }

    private TokenKind tryConsumeFloatSuffix() {
        if (pos >= len) {
            return null;
        }
        char s = source.charAt(pos);
        if ((s == 'b' || s == 'B')
                && pos + 3 < len
                && (source.charAt(pos + 1) == 'f' || source.charAt(pos + 1) == 'F')
                && source.charAt(pos + 2) == '1'
                && source.charAt(pos + 3) == '6') {
            pos += 4;
            col += 4;
            return TokenKind.BFLOAT16_LIT;
        }
        if ((s == 'f' || s == 'F')
                && pos + 2 < len
                && source.charAt(pos + 1) == '1'
                && source.charAt(pos + 2) == '6') {
            pos += 3;
            col += 3;
            return TokenKind.FLOAT16_LIT;
        }
        if (s == 'f' || s == 'F') {
            advance();
            return TokenKind.FLOAT_LIT;
        }
        if (s == 'd' || s == 'D') {
            advance();
            return TokenKind.DOUBLE_LIT;
        }
        return null;
    }

    private boolean hasFollowingRadixDigit(int fromPos, int radix) {
        int k = fromPos;
        while (k < len && source.charAt(k) == '_') {
            k++;
        }
        return k < len && isRadixDigit(source.charAt(k), radix);
    }

    private void consumeDigitsWithSep(int radix) {
        advance();
        while (pos < len) {
            char ch = source.charAt(pos);
            if (isRadixDigit(ch, radix)) {
                advance();
            } else if (ch == '_' && hasFollowingRadixDigit(pos + 1, radix)) {
                advance();
            } else {
                break;
            }
        }
    }

    private boolean tryConsumeExponent(char eLo, char eHi) {
        if (pos >= len) {
            return false;
        }
        char e = source.charAt(pos);
        if (e != eLo && e != eHi) {
            return false;
        }
        int expPos = pos + 1;
        if (expPos < len) {
            char sgn = source.charAt(expPos);
            if (sgn == '+' || sgn == '-') {
                expPos++;
            }
        }
        if (expPos >= len || !isAsciiDigit(source.charAt(expPos))) {
            return false;
        }
        col += (expPos - pos);
        pos = expPos;
        consumeDigitsWithSep(10);
        return true;
    }

    private LexToken tryScanOperator(char c, int startPos, int startLine, int startCol) {
        int next1 = peekAt(1);
        int next2 = peekAt(2);
        int next3 = peekAt(3);
        TokenKind kind;
        int matchedLen = 1;
        switch (c) {
            case '!' -> {
                if (next1 == '=') {
                    kind = TokenKind.NEQ;
                    matchedLen = 2;
                } else {
                    kind = TokenKind.BANG;
                }
            }
            case '%' -> {
                if (next1 == '=') {
                    kind = TokenKind.REM_ASSIGN;
                    matchedLen = 2;
                } else {
                    kind = TokenKind.REM;
                }
            }
            case '&' -> {
                if (next1 == '=') {
                    kind = TokenKind.AMP_ASSIGN;
                    matchedLen = 2;
                } else {
                    kind = TokenKind.AMP;
                }
            }
            case '(' -> kind = TokenKind.LPAREN;
            case ')' -> kind = TokenKind.RPAREN;
            case '*' -> {
                if (next1 == '=') {
                    kind = TokenKind.MUL_ASSIGN;
                    matchedLen = 2;
                } else {
                    kind = TokenKind.MUL;
                }
            }
            case '+' -> {
                if (next1 == '=') {
                    kind = TokenKind.PLUS_ASSIGN;
                    matchedLen = 2;
                } else {
                    kind = TokenKind.PLUS;
                }
            }
            case ',' -> kind = TokenKind.COMMA;
            case '-' -> {
                if (next1 == '>') {
                    kind = TokenKind.ARROW;
                    matchedLen = 2;
                } else if (next1 == '=') {
                    kind = TokenKind.MINUS_ASSIGN;
                    matchedLen = 2;
                } else {
                    kind = TokenKind.MINUS;
                }
            }
            case '.' -> {
                if (next1 == '.' && next2 == '.') {
                    kind = TokenKind.ELLIPSIS;
                    matchedLen = 3;
                } else if (next1 == '.' && next2 == '<') {
                    kind = TokenKind.RANGE_EXCL;
                    matchedLen = 3;
                } else if (next1 == '.') {
                    kind = TokenKind.RANGE;
                    matchedLen = 2;
                } else {
                    kind = TokenKind.DOT;
                }
            }
            case '/' -> {
                if (next1 == '/' && next2 == '=') {
                    kind = TokenKind.FLOOR_DIV_ASSIGN;
                    matchedLen = 3;
                } else if (next1 == '/') {
                    kind = TokenKind.FLOOR_DIV;
                    matchedLen = 2;
                } else if (next1 == '=') {
                    kind = TokenKind.DIV_ASSIGN;
                    matchedLen = 2;
                } else {
                    kind = TokenKind.DIV;
                }
            }
            case ':' -> kind = TokenKind.COLON;
            case ';' -> kind = TokenKind.SEMICOLON;
            case '<' -> {
                if (next1 == '<' && next2 == '=') {
                    kind = TokenKind.SHL_ASSIGN;
                    matchedLen = 3;
                } else if (next1 == '<') {
                    kind = TokenKind.SHL;
                    matchedLen = 2;
                } else if (next1 == '=') {
                    kind = TokenKind.LTE;
                    matchedLen = 2;
                } else {
                    kind = TokenKind.LT;
                }
            }
            case '=' -> {
                if (next1 == '=') {
                    kind = TokenKind.EQ;
                    matchedLen = 2;
                } else {
                    kind = TokenKind.ASSIGN;
                }
            }
            case '>' -> {
                if (next1 == '>' && next2 == '>' && next3 == '=') {
                    kind = TokenKind.USHR_ASSIGN;
                    matchedLen = 4;
                } else if (next1 == '>' && next2 == '>') {
                    kind = TokenKind.USHR;
                    matchedLen = 3;
                } else if (next1 == '>' && next2 == '=') {
                    kind = TokenKind.SHR_ASSIGN;
                    matchedLen = 3;
                } else if (next1 == '>') {
                    kind = TokenKind.SHR;
                    matchedLen = 2;
                } else if (next1 == '=') {
                    kind = TokenKind.GTE;
                    matchedLen = 2;
                } else {
                    kind = TokenKind.GT;
                }
            }
            case '?' -> {
                if (next1 == '.' && next2 == '.' && next3 == '.') {
                    kind = TokenKind.Q_ELLIPSIS;
                    matchedLen = 4;
                } else if (next1 == '.') {
                    kind = TokenKind.SAFE_DOT;
                    matchedLen = 2;
                } else {
                    kind = TokenKind.QUESTION;
                }
            }
            case '^' -> {
                if (next1 == '=') {
                    kind = TokenKind.CARET_ASSIGN;
                    matchedLen = 2;
                } else {
                    kind = TokenKind.CARET;
                }
            }
            case '|' -> {
                if (next1 == '=') {
                    kind = TokenKind.PIPE_ASSIGN;
                    matchedLen = 2;
                } else {
                    kind = TokenKind.PIPE;
                }
            }
            case '~' -> kind = TokenKind.TILDE;
            default -> {
                return null;
            }
        }
        pos += matchedLen;
        col += matchedLen;
        return new LexToken(
                kind, source.substring(startPos, pos), startLine, startCol, startPos, pos - 1);
    }

    private static boolean isIdentStart(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_';
    }

    private static boolean isIdentPart(char c) {
        return isIdentStart(c) || isAsciiDigit(c);
    }

    private static boolean isAsciiDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isHexDigit(char c) {
        return isAsciiDigit(c) || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static boolean isRadixDigit(char c, int radix) {
        return switch (radix) {
            case 2 -> c == '0' || c == '1';
            case 8 -> c >= '0' && c <= '7';
            case 10 -> isAsciiDigit(c);
            default -> isHexDigit(c);
        };
    }

    private static String escapeForError(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }
}
