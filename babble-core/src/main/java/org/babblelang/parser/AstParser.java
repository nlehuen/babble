package org.babblelang.parser;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstFile;
import org.babblelang.ast.AstPattern;
import org.babblelang.ast.AstType;
import org.babblelang.common.SourceSpan;

/**
 * Pure-Java 25 hand-written LL(1)/LL(2) recursive-descent and 18-level Pratt parser for Babble
 * ({@code BIP015-D1}), producing an immutable sealed-record {@link AstFile} with exact {@code
 * BIP062} diagnostics and bounded recursion depth.
 */
public final class AstParser {
    private static final int MAX_NESTING_DEPTH = 512;

    private final String source;
    private final List<LexToken> tokens;
    private final int count;
    private int pos;
    private int depth;
    private final TypeParser types;
    private final PatternParser patterns;

    private AstParser(String source, List<LexToken> tokens) {
        this.source = source != null ? source : "";
        this.tokens = tokens;
        this.count = tokens.size();
        this.types = new TypeParser(this);
        this.patterns = new PatternParser(this, this.types);
    }

    /** Lexes and parses {@code source} into an {@link AstFile}. */
    public static AstFile parse(String source) {
        return new AstParser(source, AstLexer.lex(source)).parseFile();
    }

    /** Parses a pre-lexed token stream into an {@link AstFile}. */
    public static AstFile parse(List<LexToken> tokens) {
        return new AstParser("", tokens).parseFile();
    }

    // --- Cursor helpers (package-private for TypeParser & PatternParser) ---

    int pos() {
        return pos;
    }

    int size() {
        return count;
    }

    void restore(int savedPos) {
        this.pos = savedPos;
    }

    LexToken at(int index) {
        return index < count ? tokens.get(index) : tokens.get(count - 1);
    }

    LexToken cur() {
        return at(pos);
    }

    TokenKind curKind() {
        return cur().kind();
    }

    LexToken prev() {
        return tokens.get(Math.max(0, pos - 1));
    }

    LexToken peek(int offset) {
        return at(pos + offset);
    }

    LexToken peekAfterNls() {
        int i = pos;
        while (i < count && tokens.get(i).kind() == TokenKind.NL) {
            i++;
        }
        return at(i);
    }

    LexToken advance() {
        LexToken t = cur();
        if (pos < count - 1) {
            pos++;
        }
        return t;
    }

    void skipNls() {
        while (curKind() == TokenKind.NL) {
            pos++;
        }
    }

    void skipSeps() {
        while (curKind().isSep()) {
            pos++;
        }
    }

    void enterNest() {
        if (++depth > MAX_NESTING_DEPTH) {
            throw ParserDiagnostics.nestingTooDeep(cur());
        }
    }

    void exitNest() {
        depth--;
    }

    ParseException fail(String expectedHint) {
        return ParserDiagnostics.syntaxError(tokens, pos, expectedHint);
    }

    LexToken expect(TokenKind kind) {
        if (curKind() == kind) {
            return advance();
        }
        throw fail(kind.friendlyName());
    }

    LexToken expectIdent() {
        if (curKind().isIdent()) {
            return advance();
        }
        throw fail("identifier or 'io'");
    }

    LexToken expectMemberName() {
        if (curKind().isMemberName()) {
            return advance();
        }
        throw fail(null);
    }

    // --- File & Block ---

    private AstFile parseFile() {
        LexToken first = cur();
        skipSeps();
        List<AstExpr> exprs = new ArrayList<>();
        exprs.add(parseExpr());
        while (curKind().isSep()) {
            skipSeps();
            if (curKind() == TokenKind.EOF) {
                break;
            }
            if (!curKind().canStartExpression()) {
                throw fail("end of input, ';', or newline");
            }
            exprs.add(parseExpr());
        }
        if (curKind() != TokenKind.EOF) {
            throw fail("end of input, ';', or newline");
        }
        LexToken end = prev();
        return new AstFile(List.copyOf(exprs), LexToken.spanBetween(first, end), source);
    }

    private AstExpr.Block parseBlock() {
        enterNest();
        try {
            LexToken open = expect(TokenKind.LPAREN);
            skipSeps();
            List<AstExpr> exprs = new ArrayList<>();
            if (curKind() != TokenKind.RPAREN) {
                exprs.add(parseExpr());
                while (curKind().isSep()) {
                    skipSeps();
                    if (curKind() == TokenKind.RPAREN) {
                        break;
                    }
                    exprs.add(parseExpr());
                }
                if (curKind() != TokenKind.RPAREN) {
                    throw fail("';', ')', or newline");
                }
            }
            LexToken close = expect(TokenKind.RPAREN);
            return new AstExpr.Block(List.copyOf(exprs), LexToken.spanBetween(open, close));
        } finally {
            exitNest();
        }
    }

    // --- Statement-level expressions (expression vs assignOrExpr) ---

    AstExpr parseExpr() {
        enterNest();
        try {
            LexToken start = cur();
            return switch (start.kind()) {
                case AXIOM -> types.parseAxiomExpr(false, start);
                case BREAK -> {
                    advance();
                    if (curKind().canStartExpression()) {
                        AstExpr val = parseExpr();
                        yield new AstExpr.Break(val, start.span().merge(val.span()));
                    }
                    yield new AstExpr.Break(null, start.span());
                }
                case CONTINUE -> {
                    advance();
                    yield new AstExpr.Continue(start.span());
                }
                case DEF -> {
                    TokenKind n1 = peek(1).kind();
                    TokenKind n2 = peek(2).kind();
                    if (n1 == TokenKind.LPAREN
                            || (n1.isIdent() && (n2 == TokenKind.LPAREN || n2 == TokenKind.DOT))) {
                        yield parseDefDestructure(start);
                    }
                    yield parseDef(AstExpr.Visibility.LOCAL, start);
                }
                case EXPORT -> {
                    advance();
                    if (curKind() == TokenKind.AXIOM) {
                        yield types.parseAxiomExpr(true, start);
                    }
                    yield parseDef(AstExpr.Visibility.EXPORT, start);
                }
                case INIT -> parseInit(false, start);
                case PRIVATE -> {
                    advance();
                    if (curKind() == TokenKind.INIT) {
                        yield parseInit(true, start);
                    }
                    yield parseDef(AstExpr.Visibility.PRIVATE, start);
                }
                case RETURN -> {
                    advance();
                    if (curKind().canStartExpression()) {
                        AstExpr val = parseExpr();
                        yield new AstExpr.Return(val, start.span().merge(val.span()));
                    }
                    yield new AstExpr.Return(null, start.span());
                }
                case THROW -> {
                    advance();
                    AstExpr val = parseExpr();
                    yield new AstExpr.Throw(val, start.span().merge(val.span()));
                }
                case TYPE -> {
                    advance();
                    skipNls();
                    AstType aliased = types.parseType();
                    yield new AstExpr.TypeAlias(aliased, start.span().merge(aliased.span()));
                }
                case VAR -> parseDef(AstExpr.Visibility.LOCAL, start);
                default -> parsePratt(0);
            };
        } finally {
            exitNest();
        }
    }

    AstExpr parseNonOrExpr() {
        return parsePratt(6);
    }

    private AstExpr.DefDestructure parseDefDestructure(LexToken start) {
        expect(TokenKind.DEF);
        AstPattern.DefDestrPattern pat = patterns.parseDefDestrPattern();
        expect(TokenKind.ASSIGN);
        skipNls();
        AstExpr val = parseExpr();
        return new AstExpr.DefDestructure(pat, val, start.span().merge(val.span()));
    }

    private AstExpr.Def parseDef(AstExpr.Visibility vis, LexToken start) {
        boolean isVar = curKind() == TokenKind.VAR;
        LexToken kwTok;
        if (isVar) {
            kwTok = advance();
        } else if (curKind() == TokenKind.DEF) {
            kwTok = advance();
        } else {
            throw fail(null);
        }
        LexToken name = expectMemberName();
        SourceSpan endSpan = name.span();
        List<AstType.TypeParam> tparams = List.of();
        if (!isVar && curKind() == TokenKind.OF) {
            advance();
            tparams = types.parseTypeParameters();
            endSpan = prev().span();
        }
        AstType typeAnn = null;
        if (curKind() == TokenKind.COLON) {
            advance();
            typeAnn = types.parseType();
            endSpan = typeAnn.span();
        }
        AstExpr value = null;
        if (curKind() == TokenKind.ASSIGN) {
            advance();
            skipNls();
            value = parseExpr();
            endSpan = value.span();
        }
        SourceSpan visSpan =
                (vis == AstExpr.Visibility.EXPORT || vis == AstExpr.Visibility.PRIVATE)
                        ? start.span()
                        : null;
        return new AstExpr.Def(
                vis,
                visSpan,
                isVar,
                kwTok.span(),
                name.text(),
                name.span(),
                tparams,
                typeAnn,
                value,
                start.span().merge(endSpan));
    }

    private AstExpr.Init parseInit(boolean isPrivate, LexToken start) {
        expect(TokenKind.INIT);
        AstExpr.EffectPrefix effects = types.tryParseEffectPrefix();
        boolean hasParams = false;
        List<AstExpr.Param> params = List.of();
        int kwOnlyStart = -1;
        if (isParenFollowedByArrow()) {
            hasParams = true;
            ParamListResult<AstExpr.Param> fp = parseParamList(this::parseFnParam);
            params = fp.params();
            kwOnlyStart = fp.kwOnlyStart();
            expect(TokenKind.ARROW);
        }
        skipNls();
        AstExpr.Block body = parseBlock();
        return new AstExpr.Init(
                isPrivate,
                effects,
                hasParams,
                params,
                kwOnlyStart,
                body,
                start.span().merge(body.span()));
    }

    private boolean isParenFollowedByArrow() {
        if (curKind() != TokenKind.LPAREN) {
            return false;
        }
        int depthCount = 0;
        for (int i = pos; i < count; i++) {
            TokenKind k = tokens.get(i).kind();
            if (k == TokenKind.LPAREN) {
                depthCount++;
            } else if (k == TokenKind.RPAREN) {
                if (--depthCount == 0) {
                    return i + 1 < count && tokens.get(i + 1).kind() == TokenKind.ARROW;
                }
            }
        }
        return false;
    }

    // --- 18-level Pratt Expression AstParser ---

    private int infixPrec() {
        TokenKind k = curKind();
        if (k == TokenKind.NL) {
            TokenKind after = peekAfterNls().kind();
            if (after == TokenKind.DOT || after == TokenKind.SAFE_DOT) {
                return 19;
            }
            if (after == TokenKind.OTHERWISE) {
                return 10;
            }
            return -1;
        }
        return switch (k) {
            case DOT, SAFE_DOT, BANG, OF, LPAREN -> 19;
            case AS -> 17;
            case MUL, DIV, FLOOR_DIV, REM -> 16;
            case PLUS, MINUS -> 15;
            case SHL, SHR, USHR -> 14;
            case AMP -> 13;
            case CARET -> 12;
            case PIPE -> 11;
            case OTHERWISE -> 10;
            case RANGE, RANGE_EXCL -> 9;
            case IS, IN, LT, LTE, EQ, NEQ, GTE, GT -> 8;
            case NOT -> peek(1).kind() == TokenKind.IN ? 8 : -1;
            case AND -> 6;
            case OR -> 3;
            case ASSIGN,
                    PLUS_ASSIGN,
                    MINUS_ASSIGN,
                    MUL_ASSIGN,
                    DIV_ASSIGN,
                    FLOOR_DIV_ASSIGN,
                    REM_ASSIGN,
                    AMP_ASSIGN,
                    PIPE_ASSIGN,
                    CARET_ASSIGN,
                    SHL_ASSIGN,
                    SHR_ASSIGN,
                    USHR_ASSIGN ->
                    2;
            default -> -1;
        };
    }

    private AstExpr parsePratt(int minPrec) {
        enterNest();
        try {
            AstExpr left = parseNonOrPrefix();
            while (true) {
                int prec = infixPrec();
                if (prec < minPrec || prec < 0) {
                    break;
                }
                if (prec == 19) {
                    if (curKind() == TokenKind.NL) {
                        skipNls();
                    }
                    TokenKind k = curKind();
                    if (k == TokenKind.DOT || k == TokenKind.SAFE_DOT) {
                        boolean safe = k == TokenKind.SAFE_DOT;
                        advance();
                        LexToken member = expectMemberName();
                        left =
                                new AstExpr.Select(
                                        left,
                                        member.text(),
                                        member.span(),
                                        safe,
                                        left.span().merge(member.span()));
                    } else if (k == TokenKind.BANG) {
                        LexToken bang = advance();
                        left = new AstExpr.NonNull(left, left.span().merge(bang.span()));
                    } else if (k == TokenKind.OF) {
                        advance();
                        AstType.TypeArgs ta = types.parseTypeArguments();
                        left = new AstExpr.TypeApply(left, ta, left.span().merge(ta.span()));
                    } else {
                        CallParamsResult cp = parseCallParameters();
                        left = new AstExpr.Call(left, cp.args(), left.span().merge(cp.endSpan()));
                    }
                    continue;
                }
                if (prec == 17) {
                    advance();
                    skipNls();
                    AstType target = types.parseType();
                    left = new AstExpr.As(left, target, left.span().merge(target.span()));
                    continue;
                }
                if (prec == 10) {
                    if (curKind() == TokenKind.NL) {
                        skipNls();
                    }
                    advance();
                    skipNls();
                    AstExpr right = parsePratt(10);
                    left = new AstExpr.NullCoalesce(left, right, left.span().merge(right.span()));
                    continue;
                }
                if (prec == 9) {
                    LexToken op = advance();
                    skipNls();
                    AstExpr right = parsePratt(10);
                    left =
                            new AstExpr.Range(
                                    left,
                                    right,
                                    op.kind() == TokenKind.RANGE,
                                    op.span(),
                                    left.span().merge(right.span()));
                    if (infixPrec() == 9) {
                        LexToken next = cur();
                        throw ParserDiagnostics.nonAssociativeError(
                                op.span(), next.span(), op.text(), next.text(), true);
                    }
                    continue;
                }
                if (prec == 8) {
                    LexToken opTok = cur();
                    String firstOpText = opTok.text();
                    SourceSpan firstOpSpan = opTok.span();
                    if (opTok.kind() == TokenKind.IS) {
                        advance();
                        skipNls();
                        AstType target = types.parseType();
                        left =
                                new AstExpr.Is(
                                        left,
                                        target,
                                        firstOpSpan,
                                        left.span().merge(target.span()));
                    } else if (opTok.kind() == TokenKind.IN || opTok.kind() == TokenKind.NOT) {
                        boolean negated = false;
                        if (opTok.kind() == TokenKind.NOT) {
                            advance();
                            negated = true;
                            firstOpText = "not in";
                        }
                        expect(TokenKind.IN);
                        skipNls();
                        AstExpr right = parsePratt(9);
                        left =
                                new AstExpr.In(
                                        left,
                                        right,
                                        negated,
                                        firstOpSpan,
                                        left.span().merge(right.span()));
                    } else {
                        advance();
                        skipNls();
                        AstExpr right = parsePratt(9);
                        left =
                                new AstExpr.Binary(
                                        opTok.kind().toBinaryOp(),
                                        firstOpSpan,
                                        left,
                                        right,
                                        left.span().merge(right.span()));
                    }
                    if (infixPrec() == 8) {
                        LexToken next = cur();
                        String nextText = next.kind() == TokenKind.NOT ? "not in" : next.text();
                        throw ParserDiagnostics.nonAssociativeError(
                                firstOpSpan, next.span(), firstOpText, nextText, false);
                    }
                    continue;
                }
                if (prec == 2) {
                    LexToken op = advance();
                    skipNls();
                    AstExpr right = parsePratt(2);
                    left =
                            new AstExpr.Assign(
                                    op.kind().toAssignOp(),
                                    op.span(),
                                    left,
                                    right,
                                    left.span().merge(right.span()));
                    continue;
                }
                LexToken op = advance();
                skipNls();
                AstExpr right = parsePratt(prec + 1);
                if (prec == 6 || prec == 3) {
                    AstExpr.BoolOp bop =
                            op.kind() == TokenKind.AND ? AstExpr.BoolOp.AND : AstExpr.BoolOp.OR;
                    left =
                            new AstExpr.BoolOpExpr(
                                    bop, op.span(), left, right, left.span().merge(right.span()));
                } else {
                    left =
                            new AstExpr.Binary(
                                    op.kind().toBinaryOp(),
                                    op.span(),
                                    left,
                                    right,
                                    left.span().merge(right.span()));
                }
            }
            return left;
        } finally {
            exitNest();
        }
    }

    private AstExpr parseNonOrPrefix() {
        LexToken t = cur();
        return switch (t.kind()) {
            case IF -> parseIf();
            case MATCH -> parseMatch();
            case WHILE -> {
                advance();
                AstExpr test = parseExpr();
                expect(TokenKind.DO);
                skipNls();
                AstExpr.Block body = parseBlock();
                yield new AstExpr.While(test, body, t.span().merge(body.span()));
            }
            case FOR -> {
                advance();
                LexToken name = expectIdent();
                AstType varType = null;
                if (curKind() == TokenKind.COLON) {
                    advance();
                    varType = types.parseType();
                }
                expect(TokenKind.IN);
                skipNls();
                AstExpr iterable = parseExpr();
                expect(TokenKind.DO);
                skipNls();
                AstExpr.Block body = parseBlock();
                yield new AstExpr.For(
                        name.text(),
                        name.span(),
                        varType,
                        iterable,
                        body,
                        t.span().merge(body.span()));
            }
            case FOREVER -> {
                advance();
                skipNls();
                AstExpr.Block body = parseBlock();
                yield new AstExpr.Forever(body, t.span().merge(body.span()));
            }
            case LITERALLY -> {
                advance();
                skipNls();
                AstExpr.Block body = parseBlock();
                yield new AstExpr.Literally(body, t.span().merge(body.span()));
            }
            case PARALLEL -> {
                advance();
                skipNls();
                AstExpr.Block parBlock = parseBlock();
                AstExpr.Block joinBlock = null;
                SourceSpan endSpan = parBlock.span();
                if (peekAfterNls().kind() == TokenKind.THEN) {
                    skipNls();
                    advance();
                    skipNls();
                    joinBlock = parseBlock();
                    endSpan = joinBlock.span();
                }
                yield new AstExpr.Parallel(parBlock, joinBlock, t.span().merge(endSpan));
            }
            case TRY -> parseTry();
            case CLASS, RECORD -> parseClassDef();
            case INTERFACE -> parseInterfaceDef(false);
            case ENUM -> parseEnumDef();
            case FN -> parseFn();
            case OVERLOAD -> parseOverload();
            case THIS -> {
                advance();
                yield new AstExpr.This(t.span());
            }
            case SUPER -> {
                advance();
                AstType qual = null;
                SourceSpan endSpan = t.span();
                if (curKind() == TokenKind.LPAREN) {
                    advance();
                    skipNls();
                    qual = types.parseType();
                    skipNls();
                    endSpan = expect(TokenKind.RPAREN).span();
                }
                yield new AstExpr.Super(qual, t.span().merge(endSpan));
            }
            case ID, IO -> {
                if (t.kind() == TokenKind.ID
                        && "sealed".equals(t.text())
                        && peek(1).kind() == TokenKind.INTERFACE) {
                    yield parseInterfaceDef(true);
                }
                advance();
                yield new AstExpr.Ident(t.text(), t.span());
            }
            case EXCEPTION -> {
                advance();
                yield new AstExpr.CoreException(t.span());
            }
            case LPAREN -> parseBlock();
            case MINUS -> {
                advance();
                AstExpr operand = parsePratt(18);
                yield new AstExpr.Negate(operand, t.span().merge(operand.span()));
            }
            case TILDE -> {
                advance();
                AstExpr operand = parsePratt(18);
                yield new AstExpr.BitNot(operand, t.span().merge(operand.span()));
            }
            case NOT -> {
                advance();
                AstExpr operand = parsePratt(7);
                yield new AstExpr.Not(operand, t.span().merge(operand.span()));
            }
            case NULL -> {
                advance();
                yield new AstExpr.NullLit(t.span());
            }
            case BOOLEAN -> {
                advance();
                yield new AstExpr.BoolLit("true".equals(t.text()), t.span());
            }
            case RECURSE -> {
                advance();
                yield new AstExpr.Recurse(t.span());
            }
            case INT -> {
                advance();
                yield makeIntLit(t);
            }
            case LONG_LIT -> {
                advance();
                yield makeLongLit(t);
            }
            case FLOAT16_LIT -> {
                advance();
                yield new AstExpr.Float16Lit(
                        t.text(), NumericLiterals.parseFloat16Bits(t.text(), false), t.span());
            }
            case BFLOAT16_LIT -> {
                advance();
                yield new AstExpr.BFloat16Lit(
                        t.text(), NumericLiterals.parseBFloat16Bits(t.text(), false), t.span());
            }
            case FLOAT_LIT -> {
                advance();
                yield new AstExpr.FloatLit(
                        t.text(), NumericLiterals.parseFloat(t.text(), false), t.span());
            }
            case DOUBLE_LIT -> {
                advance();
                yield new AstExpr.DoubleLit(
                        t.text(), NumericLiterals.parseDouble(t.text(), false), t.span());
            }
            case CHAR_LIT -> {
                advance();
                yield new AstExpr.CharLit(t.text(), StringLiterals.decodeChar(t.text()), t.span());
            }
            case STRING, RAW_STRING, MULTILINE_STRING, RAW_MULTILINE_STRING -> {
                advance();
                yield new AstExpr.StringLit(t.text(), StringLiterals.decode(t), t.span());
            }
            default -> {
                if (t.kind().isCoreCollectionKeyword()) {
                    advance();
                    yield new AstExpr.CoreCollection(t.kind().toCoreCollectionKind(), t.span());
                }
                if (t.kind().isCoreScalarKeyword()) {
                    advance();
                    yield new AstExpr.CoreScalar(t.kind().toCoreScalarKind(), t.span());
                }
                throw fail(null);
            }
        };
    }

    private static AstExpr.IntLit makeIntLit(LexToken t) {
        try {
            int val = NumericLiterals.parseInt(t.text(), false);
            return new AstExpr.IntLit(t.text(), val, true, t.span());
        } catch (NumberFormatException e) {
            return new AstExpr.IntLit(t.text(), 0, false, t.span());
        }
    }

    private static AstExpr.LongLit makeLongLit(LexToken t) {
        try {
            long val = NumericLiterals.parseLong(t.text(), false);
            return new AstExpr.LongLit(t.text(), val, true, t.span());
        } catch (NumberFormatException e) {
            return new AstExpr.LongLit(t.text(), 0L, false, t.span());
        }
    }

    // --- Control flow & compound forms ---

    private AstExpr.If parseIf() {
        LexToken start = expect(TokenKind.IF);
        AstExpr test = parseExpr();
        expect(TokenKind.THEN);
        skipNls();
        AstExpr.Block thenBlock = parseBlock();
        AstExpr elseBranch = null;
        SourceSpan endSpan = thenBlock.span();
        if (peekAfterNls().kind() == TokenKind.ELSE) {
            skipNls();
            advance();
            skipNls();
            if (curKind() == TokenKind.IF) {
                elseBranch = parseIf();
            } else {
                elseBranch = parseBlock();
            }
            endSpan = elseBranch.span();
        }
        return new AstExpr.If(test, thenBlock, elseBranch, start.span().merge(endSpan));
    }

    private AstExpr.Match parseMatch() {
        LexToken start = expect(TokenKind.MATCH);
        skipNls();
        AstExpr scrutinee = parseExpr();
        List<AstExpr.CaseClause> cases = new ArrayList<>();
        skipNls();
        if (curKind() != TokenKind.CASE) {
            throw fail("'case'");
        }
        SourceSpan endSpan = scrutinee.span();
        while (peekAfterNls().kind() == TokenKind.CASE) {
            skipNls();
            AstExpr.CaseClause cc = parseCaseClause();
            cases.add(cc);
            endSpan = cc.span();
        }
        AstExpr.ElseClause elseClause = null;
        if (peekAfterNls().kind() == TokenKind.ELSE) {
            skipNls();
            elseClause = parseElseClause();
            endSpan = elseClause.span();
        }
        return new AstExpr.Match(
                scrutinee, List.copyOf(cases), elseClause, start.span().merge(endSpan));
    }

    private AstExpr.CaseClause parseCaseClause() {
        LexToken start = expect(TokenKind.CASE);
        skipNls();
        AstPattern pat = patterns.parsePattern();
        AstExpr guard = null;
        if (peekAfterNls().kind() == TokenKind.IF) {
            skipNls();
            advance();
            skipNls();
            guard = parseExpr();
        }
        skipNls();
        expect(TokenKind.THEN);
        skipNls();
        AstExpr.Block body = parseBlock();
        return new AstExpr.CaseClause(pat, guard, body, start.span().merge(body.span()));
    }

    private AstExpr.ElseClause parseElseClause() {
        LexToken start = expect(TokenKind.ELSE);
        String bindingName = null;
        SourceSpan bindingSpan = null;
        if (peekAfterNls().kind() == TokenKind.DEF) {
            skipNls();
            advance();
            LexToken id = expectIdent();
            bindingName = id.text();
            bindingSpan = id.span();
        }
        skipNls();
        AstExpr.Block body = parseBlock();
        return new AstExpr.ElseClause(
                bindingName, bindingSpan, body, start.span().merge(body.span()));
    }

    private AstExpr.Try parseTry() {
        LexToken start = expect(TokenKind.TRY);
        skipNls();
        AstExpr.Block tryBlock = parseBlock();
        List<AstExpr.CatchClause> catches = new ArrayList<>();
        AstExpr.Block finallyBlock = null;
        SourceSpan endSpan = tryBlock.span();
        while (peekAfterNls().kind() == TokenKind.CATCH) {
            skipNls();
            AstExpr.CatchClause cc = parseCatchClause();
            catches.add(cc);
            endSpan = cc.span();
        }
        if (peekAfterNls().kind() == TokenKind.FINALLY) {
            skipNls();
            advance();
            skipNls();
            finallyBlock = parseBlock();
            endSpan = finallyBlock.span();
        }
        if (catches.isEmpty() && finallyBlock == null) {
            throw fail("'catch' or 'finally'");
        }
        return new AstExpr.Try(
                tryBlock, List.copyOf(catches), finallyBlock, start.span().merge(endSpan));
    }

    private AstExpr.CatchClause parseCatchClause() {
        LexToken start = expect(TokenKind.CATCH);
        String name = null;
        SourceSpan nameSpan = null;
        if (peekAfterNls().kind().isIdent()) {
            skipNls();
            LexToken id = advance();
            name = id.text();
            nameSpan = id.span();
        }
        AstType catchType = null;
        if (curKind() == TokenKind.COLON) {
            advance();
            catchType = types.parseType();
        }
        skipNls();
        AstExpr.Block body = parseBlock();
        return new AstExpr.CatchClause(
                name, nameSpan, catchType, body, start.span().merge(body.span()));
    }

    private AstExpr.ClassDef parseClassDef() {
        LexToken kw = advance();
        boolean isRecord = kw.kind() == TokenKind.RECORD;
        ParamListResult<AstExpr.ClassParam> cp = parseParamList(this::parseClassParam);
        SourceSpan endSpan = cp.span();
        List<AstType> impls = List.of();
        if (curKind() == TokenKind.IMPLEMENTS) {
            advance();
            skipNls();
            impls = types.parseTypeList();
            endSpan = impls.getLast().span();
        }
        List<AstType.DimConstraint> whereCons = List.of();
        if (peekAfterNls().kind() == TokenKind.WHERE) {
            skipNls();
            whereCons = types.parseWhereClause();
            endSpan = prev().span();
        }
        AstExpr.Block body = null;
        if (curKind() == TokenKind.LPAREN) {
            body = parseBlock();
            endSpan = body.span();
        }
        AstExpr.Block staticBody = null;
        if (peekAfterNls().kind() == TokenKind.STATIC) {
            skipNls();
            advance();
            skipNls();
            staticBody = parseBlock();
            endSpan = staticBody.span();
        }
        return new AstExpr.ClassDef(
                isRecord,
                cp.params(),
                cp.kwOnlyStart(),
                impls,
                whereCons,
                body,
                staticBody,
                kw.span().merge(endSpan));
    }

    private AstExpr.InterfaceDef parseInterfaceDef(boolean isSealed) {
        LexToken start = isSealed ? advance() : cur();
        LexToken ifaceTok = expect(TokenKind.INTERFACE);
        if (!isSealed) {
            start = ifaceTok;
        }
        List<AstType> exts = List.of();
        if (curKind() == TokenKind.EXTENDS) {
            advance();
            skipNls();
            exts = types.parseTypeList();
        }
        List<AstType.DimConstraint> whereCons = List.of();
        if (peekAfterNls().kind() == TokenKind.WHERE) {
            skipNls();
            whereCons = types.parseWhereClause();
        }
        skipNls();
        AstExpr.Block body = parseBlock();
        SourceSpan endSpan = body.span();
        AstExpr.Block staticBody = null;
        if (peekAfterNls().kind() == TokenKind.STATIC) {
            skipNls();
            advance();
            skipNls();
            staticBody = parseBlock();
            endSpan = staticBody.span();
        }
        return new AstExpr.InterfaceDef(
                isSealed, exts, whereCons, body, staticBody, start.span().merge(endSpan));
    }

    private AstExpr.EnumDef parseEnumDef() {
        LexToken start = expect(TokenKind.ENUM);
        AstType valueType = null;
        if (curKind() == TokenKind.OF) {
            advance();
            skipNls();
            valueType = types.parseType();
        }
        List<AstType> impls = List.of();
        if (curKind() == TokenKind.IMPLEMENTS) {
            advance();
            skipNls();
            impls = types.parseTypeList();
        }
        skipNls();
        AstExpr.Block body = parseBlock();
        SourceSpan endSpan = body.span();
        AstExpr.Block staticBody = null;
        if (peekAfterNls().kind() == TokenKind.STATIC) {
            skipNls();
            advance();
            skipNls();
            staticBody = parseBlock();
            endSpan = staticBody.span();
        }
        return new AstExpr.EnumDef(valueType, impls, body, staticBody, start.span().merge(endSpan));
    }

    private AstExpr.Fn parseFn() {
        LexToken start = expect(TokenKind.FN);
        List<AstType.TypeParam> tparams = List.of();
        if (curKind() == TokenKind.OF) {
            advance();
            tparams = types.parseTypeParameters();
        }
        AstExpr.EffectPrefix effects = types.tryParseEffectPrefix();
        ParamListResult<AstExpr.Param> fp = parseParamList(this::parseFnParam);
        AstType returnType = null;
        if (curKind() == TokenKind.COLON) {
            advance();
            skipNls();
            returnType = types.parseType();
        }
        if (peekAfterNls().kind() == TokenKind.ARROW) {
            skipNls();
        }
        expect(TokenKind.ARROW);
        skipNls();
        AstExpr.Block body = parseBlock();
        return new AstExpr.Fn(
                tparams,
                effects,
                fp.params(),
                fp.kwOnlyStart(),
                returnType,
                body,
                start.span().merge(body.span()));
    }

    private AstExpr.Overload parseOverload() {
        LexToken start = expect(TokenKind.OVERLOAD);
        expect(TokenKind.LPAREN);
        skipNls();
        List<AstExpr> alts = new ArrayList<>();
        alts.add(parseExpr());
        skipNls();
        while (curKind() == TokenKind.COMMA) {
            advance();
            skipNls();
            if (curKind() == TokenKind.RPAREN) {
                break;
            }
            alts.add(parseExpr());
            skipNls();
        }
        LexToken close = expect(TokenKind.RPAREN);
        return new AstExpr.Overload(List.copyOf(alts), LexToken.spanBetween(start, close));
    }

    // --- Parameter lists ---

    record ParamListResult<T>(List<T> params, int kwOnlyStart, SourceSpan span) {}

    <T> ParamListResult<T> parseParamList(Supplier<T> parseOne) {
        LexToken open = expect(TokenKind.LPAREN);
        skipNls();
        List<T> params = new ArrayList<>();
        int kwOnlyStart = -1;
        if (curKind() == TokenKind.ELLIPSIS) {
            advance();
            kwOnlyStart = 0;
            parseKwOnlyTail(params, parseOne);
        } else if (curKind() != TokenKind.RPAREN) {
            params.add(parseOne.get());
            skipNls();
            while (curKind() == TokenKind.COMMA) {
                advance();
                skipNls();
                if (curKind() == TokenKind.RPAREN) {
                    break;
                }
                if (curKind() == TokenKind.ELLIPSIS) {
                    advance();
                    kwOnlyStart = params.size();
                    parseKwOnlyTail(params, parseOne);
                    break;
                }
                params.add(parseOne.get());
                skipNls();
            }
        }
        LexToken close = expect(TokenKind.RPAREN);
        return new ParamListResult<>(
                List.copyOf(params), kwOnlyStart, LexToken.spanBetween(open, close));
    }

    private <T> void parseKwOnlyTail(List<T> params, Supplier<T> parseOne) {
        skipNls();
        if (curKind() != TokenKind.COMMA) {
            return;
        }
        advance();
        skipNls();
        params.add(parseOne.get());
        skipNls();
        while (curKind() == TokenKind.COMMA) {
            advance();
            skipNls();
            if (curKind() == TokenKind.RPAREN) {
                break;
            }
            params.add(parseOne.get());
            skipNls();
        }
    }

    private AstExpr.Param parseFnParam() {
        LexToken start = cur();
        boolean isVar = false;
        if (curKind() == TokenKind.VAR) {
            advance();
            isVar = true;
        }
        LexToken id = expectIdent();
        SourceSpan endSpan = id.span();
        AstType ptype = null;
        AstType.RestKind restKind = AstType.RestKind.NONE;
        if (curKind() == TokenKind.COLON) {
            advance();
            ptype = types.parseType();
            endSpan = ptype.span();
            if (curKind() == TokenKind.ELLIPSIS) {
                endSpan = advance().span();
                restKind = AstType.RestKind.VARIADIC;
            } else if (curKind() == TokenKind.Q_ELLIPSIS) {
                endSpan = advance().span();
                restKind = AstType.RestKind.OPTIONAL_VARIADIC;
            }
        }
        AstExpr defaultVal = null;
        if (curKind() == TokenKind.ASSIGN) {
            advance();
            skipNls();
            defaultVal = parseExpr();
            endSpan = defaultVal.span();
        }
        return new AstExpr.Param(
                isVar,
                id.text(),
                id.span(),
                ptype,
                restKind,
                defaultVal,
                start.span().merge(endSpan));
    }

    private AstExpr.ClassParam parseClassParam() {
        LexToken start = cur();
        boolean isPrivate = false;
        if (curKind() == TokenKind.PRIVATE) {
            advance();
            isPrivate = true;
        }
        boolean isDef = false;
        boolean isVar = false;
        if (curKind() == TokenKind.DEF) {
            advance();
            isDef = true;
        } else if (curKind() == TokenKind.VAR) {
            advance();
            isVar = true;
        }
        LexToken id = expectIdent();
        SourceSpan endSpan = id.span();
        AstType ptype = null;
        if (curKind() == TokenKind.COLON) {
            advance();
            ptype = types.parseType();
            endSpan = ptype.span();
        }
        AstExpr defaultVal = null;
        if (curKind() == TokenKind.ASSIGN) {
            advance();
            skipNls();
            defaultVal = parseExpr();
            endSpan = defaultVal.span();
        }
        return new AstExpr.ClassParam(
                isPrivate,
                isDef,
                isVar,
                id.text(),
                id.span(),
                ptype,
                defaultVal,
                start.span().merge(endSpan));
    }

    private record CallParamsResult(List<AstExpr.CallArg> args, SourceSpan endSpan) {}

    private CallParamsResult parseCallParameters() {
        expect(TokenKind.LPAREN);
        skipNls();
        List<AstExpr.CallArg> args = new ArrayList<>();
        if (curKind() != TokenKind.RPAREN) {
            args.add(parseCallArg());
            skipNls();
            while (curKind() == TokenKind.COMMA) {
                advance();
                skipNls();
                if (curKind() == TokenKind.RPAREN) {
                    break;
                }
                args.add(parseCallArg());
                skipNls();
            }
        }
        LexToken close = expect(TokenKind.RPAREN);
        return new CallParamsResult(List.copyOf(args), close.span());
    }

    private AstExpr.CallArg parseCallArg() {
        LexToken start = cur();
        String label = null;
        SourceSpan labelSpan = null;
        if (start.kind().isMemberName() && peek(1).kind() == TokenKind.COLON) {
            advance();
            advance();
            label = start.text();
            labelSpan = start.span();
        }
        boolean spread = false;
        if (curKind() == TokenKind.ELLIPSIS) {
            advance();
            spread = true;
        }
        AstExpr val = parseExpr();
        return new AstExpr.CallArg(label, labelSpan, spread, val, start.span().merge(val.span()));
    }
}
