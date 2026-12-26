package org.babblelang.parser;

import java.util.ArrayList;
import java.util.List;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstPattern;
import org.babblelang.ast.AstType;
import org.babblelang.common.SourceSpan;

/**
 * Recursive-descent parser for {@code match} patterns ({@code BIP038}) and irrefutable {@code
 * def}-level destructuring patterns ({@code BIP077-D3}) ({@code BIP015-D1}).
 */
final class PatternParser {
    private final AstParser p;
    private final TypeParser types;

    PatternParser(AstParser parser, TypeParser types) {
        this.p = parser;
        this.types = types;
    }

    AstPattern parsePattern() {
        p.enterNest();
        try {
            AstPattern first = parseAtomicPattern();
            if (p.curKind() != TokenKind.OR) {
                return first;
            }
            List<AstPattern> alts = new ArrayList<>();
            alts.add(first);
            SourceSpan endSpan = first.span();
            while (p.curKind() == TokenKind.OR) {
                p.advance();
                p.skipNls();
                AstPattern next = parseAtomicPattern();
                alts.add(next);
                endSpan = next.span();
            }
            return new AstPattern.Or(List.copyOf(alts), first.span().merge(endSpan));
        } finally {
            p.exitNest();
        }
    }

    private AstPattern parseAtomicPattern() {
        LexToken start = p.cur();
        TokenKind k = start.kind();
        if (k == TokenKind.DEF) {
            p.advance();
            LexToken name = p.expectIdent();
            SourceSpan endSpan = name.span();
            AstType btype = null;
            AstPattern.PatternArgs args = null;
            if (p.curKind() == TokenKind.COLON) {
                p.advance();
                btype = types.parseType();
                endSpan = btype.span();
                if (p.curKind() == TokenKind.LPAREN) {
                    args = parsePatternArgs();
                    endSpan = args.span();
                }
            }
            return new AstPattern.Binding(
                    name.text(), name.span(), btype, args, start.span().merge(endSpan));
        }
        if (k == TokenKind.IS) {
            p.advance();
            p.skipNls();
            AstType ptype = types.parseType();
            SourceSpan endSpan = ptype.span();
            AstPattern.PatternArgs args = null;
            if (p.curKind() == TokenKind.LPAREN) {
                args = parsePatternArgs();
                endSpan = args.span();
            }
            return new AstPattern.TypeOrDestructure(ptype, args, start.span().merge(endSpan));
        }
        if (k.isRelOp()) {
            LexToken op = p.advance();
            p.skipNls();
            AstExpr rhs = p.parseNonOrExpr();
            return new AstPattern.Relational(
                    k.toRelOp(), op.span(), rhs, op.span().merge(rhs.span()));
        }
        if (k == TokenKind.IN) {
            p.advance();
            p.skipNls();
            AstExpr container = p.parseNonOrExpr();
            return new AstPattern.Membership(container, start.span().merge(container.span()));
        }
        AstExpr expr = p.parseNonOrExpr();
        return new AstPattern.Value(expr, expr.span());
    }

    private AstPattern.PatternArgs parsePatternArgs() {
        LexToken open = p.expect(TokenKind.LPAREN);
        p.skipNls();
        List<AstPattern.PatternArg> args = new ArrayList<>();
        AstPattern.RestPattern rest = null;
        if (p.curKind() == TokenKind.ELLIPSIS) {
            rest = parseRestPattern();
            p.skipNls();
            if (p.curKind() == TokenKind.COMMA) {
                p.advance();
                p.skipNls();
            }
        } else if (p.curKind() != TokenKind.RPAREN) {
            args.add(parsePatternArg());
            p.skipNls();
            while (p.curKind() == TokenKind.COMMA) {
                p.advance();
                p.skipNls();
                if (p.curKind() == TokenKind.RPAREN) {
                    break;
                }
                if (p.curKind() == TokenKind.ELLIPSIS) {
                    rest = parseRestPattern();
                    p.skipNls();
                    if (p.curKind() == TokenKind.COMMA) {
                        p.advance();
                        p.skipNls();
                    }
                    break;
                }
                args.add(parsePatternArg());
                p.skipNls();
            }
        }
        LexToken close = p.expect(TokenKind.RPAREN);
        return new AstPattern.PatternArgs(
                List.copyOf(args), rest, LexToken.spanBetween(open, close));
    }

    private AstPattern.PatternArg parsePatternArg() {
        LexToken start = p.cur();
        String label = null;
        SourceSpan labelSpan = null;
        if (start.kind().isMemberName() && p.peek(1).kind() == TokenKind.COLON) {
            p.advance();
            p.advance();
            label = start.text();
            labelSpan = start.span();
        }
        AstPattern pat = parsePattern();
        return new AstPattern.PatternArg(label, labelSpan, pat, start.span().merge(pat.span()));
    }

    private AstPattern.RestPattern parseRestPattern() {
        LexToken start = p.expect(TokenKind.ELLIPSIS);
        String bindingName = null;
        SourceSpan bindingSpan = null;
        SourceSpan endSpan = start.span();
        if (p.curKind() == TokenKind.DEF) {
            p.advance();
            LexToken id = p.expectIdent();
            bindingName = id.text();
            bindingSpan = id.span();
            endSpan = id.span();
        }
        return new AstPattern.RestPattern(bindingName, bindingSpan, start.span().merge(endSpan));
    }

    // --- Irrefutable def-level destructuring patterns (BIP077-D3) ---

    AstPattern.DefDestrPattern parseDefDestrPattern() {
        p.enterNest();
        try {
            LexToken start = p.cur();
            if (start.kind() == TokenKind.LPAREN) {
                p.advance();
                p.skipNls();
                List<AstPattern.DefTupleElem> elems = new ArrayList<>();
                elems.add(parseDefTupleElem());
                p.skipNls();
                while (p.curKind() == TokenKind.COMMA) {
                    p.advance();
                    p.skipNls();
                    if (p.curKind() == TokenKind.RPAREN) {
                        break;
                    }
                    elems.add(parseDefTupleElem());
                    p.skipNls();
                }
                LexToken close = p.expect(TokenKind.RPAREN);
                return new AstPattern.DefDestrPattern.DefTuple(
                        List.copyOf(elems), LexToken.spanBetween(start, close));
            }
            LexToken first = p.expectIdent();
            List<String> targetPath = new ArrayList<>();
            targetPath.add(first.text());
            LexToken lastTarget = first;
            while (p.curKind() == TokenKind.DOT) {
                p.advance();
                lastTarget = p.expectMemberName();
                targetPath.add(lastTarget.text());
            }
            SourceSpan targetSpan = LexToken.spanBetween(first, lastTarget);
            p.expect(TokenKind.LPAREN);
            p.skipNls();
            List<AstPattern.DefRecordArg> args = new ArrayList<>();
            args.add(parseDefRecordArg());
            p.skipNls();
            boolean hasRest = false;
            while (p.curKind() == TokenKind.COMMA) {
                p.advance();
                p.skipNls();
                if (p.curKind() == TokenKind.RPAREN) {
                    break;
                }
                if (p.curKind() == TokenKind.ELLIPSIS) {
                    p.advance();
                    hasRest = true;
                    p.skipNls();
                    if (p.curKind() == TokenKind.COMMA) {
                        p.advance();
                        p.skipNls();
                    }
                    break;
                }
                args.add(parseDefRecordArg());
                p.skipNls();
            }
            LexToken close = p.expect(TokenKind.RPAREN);
            return new AstPattern.DefDestrPattern.DefRecord(
                    List.copyOf(targetPath),
                    targetSpan,
                    List.copyOf(args),
                    hasRest,
                    LexToken.spanBetween(start, close));
        } finally {
            p.exitNest();
        }
    }

    private AstPattern.DefTupleElem parseDefTupleElem() {
        if (startsNestedDefDestr()) {
            return new AstPattern.DefTupleElem.Nested(parseDefDestrPattern());
        }
        LexToken id = p.expectIdent();
        SourceSpan endSpan = id.span();
        AstType type = null;
        if (p.curKind() == TokenKind.COLON) {
            p.advance();
            type = types.parseType();
            endSpan = type.span();
        }
        return new AstPattern.DefTupleElem.Bind(
                id.text(), id.span(), type, id.span().merge(endSpan));
    }

    private AstPattern.DefRecordArg parseDefRecordArg() {
        LexToken start = p.cur();
        String fieldName = null;
        SourceSpan fieldSpan = null;
        if (start.kind().isMemberName() && p.peek(1).kind() == TokenKind.COLON) {
            p.advance();
            p.advance();
            p.skipNls();
            fieldName = start.text();
            fieldSpan = start.span();
        }
        AstPattern.DefRecordElem elem;
        if (startsNestedDefDestr()) {
            elem = new AstPattern.DefRecordElem.Nested(parseDefDestrPattern());
        } else {
            LexToken id = p.expectIdent();
            elem = new AstPattern.DefRecordElem.Bind(id.text(), id.span(), id.span());
        }
        return new AstPattern.DefRecordArg(
                fieldName, fieldSpan, elem, start.span().merge(elem.span()));
    }

    private boolean startsNestedDefDestr() {
        TokenKind k0 = p.curKind();
        if (k0 == TokenKind.LPAREN) {
            return true;
        }
        if (k0.isIdent()) {
            TokenKind k1 = p.peek(1).kind();
            return k1 == TokenKind.LPAREN || k1 == TokenKind.DOT;
        }
        return false;
    }
}
