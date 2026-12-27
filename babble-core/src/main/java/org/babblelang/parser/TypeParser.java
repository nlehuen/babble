package org.babblelang.parser;

import java.util.ArrayList;
import java.util.List;
import org.babblelang.ast.AstAxiom;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstType;
import org.babblelang.common.SourceSpan;

/**
 * Recursive-descent parser for Babble type expressions, capability prefixes, effect prefixes,
 * bounded scalar constraints, dimension expressions, and {@code axiom} declarations ({@code
 * BIP015-D1}).
 */
final class TypeParser {
    private final AstParser p;

    TypeParser(AstParser parser) {
        this.p = parser;
    }

    AstType.CapPrefix tryParseCapPrefix() {
        TokenKind k = p.curKind();
        if (!k.isCapPrefixStarter()) {
            return null;
        }
        LexToken first = p.advance();
        if (k == TokenKind.CONST || k == TokenKind.MUT) {
            AstExpr.WordToken mut = new AstExpr.WordToken(first.text(), first.span());
            TokenKind k2 = p.curKind();
            if (k2 == TokenKind.UNIQUE || k2 == TokenKind.BORROWED || k2 == TokenKind.SHARED) {
                LexToken second = p.advance();
                AstExpr.WordToken sh = new AstExpr.WordToken(second.text(), second.span());
                return new AstType.CapPrefix(mut, sh, LexToken.spanBetween(first, second));
            }
            return new AstType.CapPrefix(mut, null, first.span());
        }
        AstExpr.WordToken sh = new AstExpr.WordToken(first.text(), first.span());
        return new AstType.CapPrefix(null, sh, first.span());
    }

    AstType parseType() {
        p.enterNest();
        try {
            LexToken start = p.cur();
            AstType.CapPrefix cap = tryParseCapPrefix();
            AstType inner = parseUnionType();
            if (cap != null) {
                return new AstType.Qualified(cap, inner, start.span().merge(inner.span()));
            }
            return inner;
        } finally {
            p.exitNest();
        }
    }

    private AstType parseUnionType() {
        AstType first = parseIntersectionType();
        if (p.curKind() != TokenKind.PIPE) {
            return first;
        }
        List<AstType> members = new ArrayList<>();
        members.add(first);
        SourceSpan endSpan = first.span();
        while (p.curKind() == TokenKind.PIPE) {
            p.advance();
            p.skipNls();
            AstType member = parseQualifiedIntersectionType();
            members.add(member);
            endSpan = member.span();
        }
        return new AstType.Union(List.copyOf(members), first.span().merge(endSpan));
    }

    private AstType parseQualifiedIntersectionType() {
        LexToken start = p.cur();
        AstType.CapPrefix cap = tryParseCapPrefix();
        AstType inner = parseIntersectionType();
        if (cap != null) {
            return new AstType.Qualified(cap, inner, start.span().merge(inner.span()));
        }
        return inner;
    }

    private AstType parseIntersectionType() {
        AstType first = parseNullableType();
        if (p.curKind() != TokenKind.AMP) {
            return first;
        }
        List<AstType> members = new ArrayList<>();
        members.add(first);
        SourceSpan endSpan = first.span();
        while (p.curKind() == TokenKind.AMP) {
            p.advance();
            p.skipNls();
            AstType member = parseQualifiedNullableType();
            members.add(member);
            endSpan = member.span();
        }
        return new AstType.Intersection(List.copyOf(members), first.span().merge(endSpan));
    }

    private AstType parseQualifiedNullableType() {
        LexToken start = p.cur();
        AstType.CapPrefix cap = tryParseCapPrefix();
        AstType inner = parseNullableType();
        if (cap != null) {
            return new AstType.Qualified(cap, inner, start.span().merge(inner.span()));
        }
        return inner;
    }

    AstType parseNullableType() {
        if (p.curKind() == TokenKind.LPAREN) {
            return parseParenType();
        }
        return parseNonParenNullableType();
    }

    private AstType.Paren parseParenType() {
        LexToken open = p.expect(TokenKind.LPAREN);
        p.skipNls();
        AstType inner = parseType();
        p.skipNls();
        LexToken close = p.expect(TokenKind.RPAREN);
        LexToken endTok = close;
        AstType.NullMod nullMod = AstType.NullMod.NONE;
        if (p.curKind() == TokenKind.QUESTION) {
            endTok = p.advance();
            nullMod = AstType.NullMod.NULLABLE;
        } else if (p.curKind() == TokenKind.BANG) {
            endTok = p.advance();
            nullMod = AstType.NullMod.NONNULL;
        }
        return new AstType.Paren(inner, nullMod, LexToken.spanBetween(open, endTok));
    }

    AstType parseNonParenNullableType() {
        return switch (p.curKind()) {
            case FN -> parseFnType();
            case OVERLOAD -> parseOverloadType();
            case NULL -> new AstType.Null(p.advance().span());
            default -> parseSimpleType();
        };
    }

    private AstType.Function parseFnType() {
        LexToken start = p.expect(TokenKind.FN);
        List<AstType.TypeParam> tparams = List.of();
        if (p.curKind() == TokenKind.OF) {
            p.advance();
            tparams = parseTypeParameters();
        }
        AstExpr.EffectPrefix effects = tryParseEffectPrefix();
        AstType.FnTypeParams params = parseFnTypeParams();
        SourceSpan endSpan = params.span();
        AstType returnType = null;
        if (p.curKind() == TokenKind.COLON) {
            p.advance();
            p.skipNls();
            returnType = parseType();
            endSpan = returnType.span();
        }
        return new AstType.Function(
                tparams, effects, params, returnType, start.span().merge(endSpan));
    }

    private AstType.Overload parseOverloadType() {
        LexToken start = p.expect(TokenKind.OVERLOAD);
        p.expect(TokenKind.LPAREN);
        p.skipNls();
        List<AstType> alts = new ArrayList<>();
        alts.add(parseType());
        p.skipNls();
        while (p.curKind() == TokenKind.COMMA) {
            p.advance();
            p.skipNls();
            if (p.curKind() == TokenKind.RPAREN) {
                break;
            }
            alts.add(parseType());
            p.skipNls();
        }
        LexToken close = p.expect(TokenKind.RPAREN);
        return new AstType.Overload(List.copyOf(alts), LexToken.spanBetween(start, close));
    }

    private AstType.Simple parseSimpleType() {
        LexToken start = p.cur();
        boolean isScalar = start.kind().isCoreScalarKeyword();
        List<String> path;
        SourceSpan endSpan;
        if (isScalar || start.kind().isCoreTypeKeyword()) {
            p.advance();
            path = List.of(start.text());
            endSpan = start.span();
        } else if (start.kind().isIdent()) {
            p.advance();
            List<String> segs = new ArrayList<>(2);
            segs.add(start.text());
            LexToken last = start;
            while (p.curKind() == TokenKind.DOT) {
                p.advance();
                last = p.expectMemberName();
                segs.add(last.text());
            }
            path = List.copyOf(segs);
            endSpan = last.span();
        } else {
            throw p.fail(null);
        }

        AstType.ScalarBounds bounds = null;
        if (isScalar && startsScalarBounds()) {
            bounds = parseScalarBounds();
            endSpan = bounds.span();
        }
        AstType.NullMod nullMod = AstType.NullMod.NONE;
        if (p.curKind() == TokenKind.QUESTION) {
            endSpan = p.advance().span();
            nullMod = AstType.NullMod.NULLABLE;
        } else if (p.curKind() == TokenKind.BANG) {
            endSpan = p.advance().span();
            nullMod = AstType.NullMod.NONNULL;
        }
        AstType.TypeArgs typeArgs = null;
        if (p.curKind() == TokenKind.OF) {
            p.advance();
            typeArgs = parseTypeArguments();
            endSpan = typeArgs.span();
        }
        return new AstType.Simple(
                path, isScalar, bounds, nullMod, typeArgs, start.span().merge(endSpan));
    }

    /**
     * Distinguishes scalar bounds ({@code int(> 0)}, {@code char('a'..'z')}) from a trailing call
     * ({@code array of byte (len)}): bounds open with a relational operator or a literal range.
     */
    private boolean startsScalarBounds() {
        if (p.curKind() != TokenKind.LPAREN) {
            return false;
        }
        int i = p.pos() + 1;
        while (i < p.size() && p.at(i).kind() == TokenKind.NL) {
            i++;
        }
        if (i >= p.size()) {
            return false;
        }
        TokenKind k1 = p.at(i).kind();
        if (k1.isRelOp()) {
            return true;
        }
        if (k1 == TokenKind.INT || k1 == TokenKind.LONG_LIT || k1 == TokenKind.CHAR_LIT) {
            return i + 1 < p.size() && p.at(i + 1).kind().isRangeOp();
        }
        return k1 == TokenKind.MINUS
                && i + 2 < p.size()
                && (p.at(i + 1).kind() == TokenKind.INT || p.at(i + 1).kind() == TokenKind.LONG_LIT)
                && p.at(i + 2).kind().isRangeOp();
    }

    private AstType.ScalarBounds parseScalarBounds() {
        LexToken open = p.expect(TokenKind.LPAREN);
        p.skipNls();
        List<AstType.ScalarConstraint> constraints = new ArrayList<>();
        constraints.add(parseScalarConstraint());
        p.skipNls();
        while (p.curKind() == TokenKind.COMMA) {
            p.advance();
            p.skipNls();
            if (p.curKind() == TokenKind.RPAREN) {
                break;
            }
            constraints.add(parseScalarConstraint());
            p.skipNls();
        }
        LexToken close = p.expect(TokenKind.RPAREN);
        return new AstType.ScalarBounds(
                List.copyOf(constraints), LexToken.spanBetween(open, close));
    }

    private AstType.ScalarConstraint parseScalarConstraint() {
        LexToken start = p.cur();
        TokenKind k = start.kind();
        if (k == TokenKind.NEQ) {
            p.advance();
            p.skipNls();
            AstType.ConstScalarLit lo = parseConstScalarLit();
            if (p.curKind().isRangeOp()) {
                boolean incl = p.advance().kind() == TokenKind.RANGE;
                p.skipNls();
                AstType.ConstScalarLit hi = parseConstScalarLit();
                return new AstType.ScalarConstraint.Neq(
                        lo, incl, hi, start.span().merge(hi.span()));
            }
            return new AstType.ScalarConstraint.Neq(lo, null, null, start.span().merge(lo.span()));
        }
        if (k.isRelOp()) {
            p.advance();
            p.skipNls();
            AstType.ConstScalarLit bound = parseConstScalarLit();
            return new AstType.ScalarConstraint.Rel(
                    k.toRelOp(), bound, start.span().merge(bound.span()));
        }
        AstType.ConstScalarLit lo = parseConstScalarLit();
        TokenKind rk = p.curKind();
        if (!rk.isRangeOp()) {
            throw p.fail("'..' or '..<'");
        }
        boolean incl = p.advance().kind() == TokenKind.RANGE;
        p.skipNls();
        AstType.ConstScalarLit hi = parseConstScalarLit();
        return new AstType.ScalarConstraint.Range(lo, incl, hi, lo.span().merge(hi.span()));
    }

    private AstType.ConstScalarLit parseConstScalarLit() {
        LexToken start = p.cur();
        if (start.kind() == TokenKind.CHAR_LIT) {
            p.advance();
            return new AstType.ConstScalarLit(false, false, true, start.text(), start.span());
        }
        boolean neg = false;
        if (start.kind() == TokenKind.MINUS) {
            p.advance();
            neg = true;
        }
        LexToken lit = p.cur();
        if (lit.kind() != TokenKind.INT && lit.kind() != TokenKind.LONG_LIT) {
            throw p.fail("integer literal");
        }
        p.advance();
        return new AstType.ConstScalarLit(
                neg,
                lit.kind() == TokenKind.LONG_LIT,
                false,
                lit.text(),
                LexToken.spanBetween(start, lit));
    }

    List<AstType> parseTypeList() {
        List<AstType> result = new ArrayList<>();
        result.add(parseType());
        while (p.peekAfterNls().kind() == TokenKind.COMMA) {
            p.skipNls();
            p.advance();
            p.skipNls();
            result.add(parseType());
        }
        return List.copyOf(result);
    }

    List<AstType.TypeParam> parseTypeParameters() {
        if (p.curKind() == TokenKind.LPAREN) {
            p.advance();
            p.skipNls();
            List<AstType.TypeParam> params = new ArrayList<>();
            params.add(parseTypeParam());
            p.skipNls();
            while (p.curKind() == TokenKind.COMMA) {
                p.advance();
                p.skipNls();
                if (p.curKind() == TokenKind.RPAREN) {
                    break;
                }
                params.add(parseTypeParam());
                p.skipNls();
            }
            p.expect(TokenKind.RPAREN);
            return List.copyOf(params);
        }
        LexToken id = p.expect(TokenKind.ID);
        return List.of(
                new AstType.TypeParam.Named(id.text(), id.span(), false, null, null, id.span()));
    }

    private AstType.TypeParam parseTypeParam() {
        LexToken start = p.cur();
        TokenKind k = start.kind();
        boolean startsDimConstraint =
                k == TokenKind.INT
                        || k == TokenKind.THIS
                        || k == TokenKind.LPAREN
                        || (k == TokenKind.ID
                                && (p.peek(1).kind() == TokenKind.DOT
                                        || isDimOp(p.peek(1).kind())
                                        || p.peek(1).kind() == TokenKind.EQ));
        if (startsDimConstraint) {
            AstType.DimExpr left = parseDimExpr();
            p.expect(TokenKind.EQ);
            p.skipNls();
            AstType.DimExpr right = parseDimExpr();
            return new AstType.TypeParam.Constraint(left, right, left.span().merge(right.span()));
        }
        LexToken id = p.expect(TokenKind.ID);
        SourceSpan endSpan = id.span();
        boolean variadic = false;
        if (p.curKind() == TokenKind.ELLIPSIS) {
            endSpan = p.advance().span();
            variadic = true;
        }
        AstType bound = null;
        AstType.DimExpr boundEqDim = null;
        if (p.curKind() == TokenKind.COLON) {
            p.advance();
            bound = parseType();
            endSpan = bound.span();
            if (p.curKind() == TokenKind.EQ) {
                p.advance();
                p.skipNls();
                boundEqDim = parseDimExpr();
                endSpan = boundEqDim.span();
            }
        }
        return new AstType.TypeParam.Named(
                id.text(), id.span(), variadic, bound, boundEqDim, id.span().merge(endSpan));
    }

    AstType.TypeArgs parseTypeArguments() {
        if (p.curKind() == TokenKind.LPAREN) {
            LexToken open = p.advance();
            p.skipNls();
            List<AstType.TypeArg> args = new ArrayList<>();
            if (p.curKind() != TokenKind.RPAREN) {
                args.add(parseTypeArg());
                p.skipNls();
                while (p.curKind() == TokenKind.COMMA) {
                    p.advance();
                    p.skipNls();
                    if (p.curKind() == TokenKind.RPAREN) {
                        break;
                    }
                    args.add(parseTypeArg());
                    p.skipNls();
                }
            }
            LexToken close = p.expect(TokenKind.RPAREN);
            return new AstType.TypeArgs(List.copyOf(args), true, LexToken.spanBetween(open, close));
        }
        if (p.curKind() == TokenKind.INT) {
            LexToken intTok = p.advance();
            AstType.DimExpr dim = new AstType.DimExpr.IntConst(intTok.text(), intTok.span());
            return new AstType.TypeArgs(
                    List.of(new AstType.TypeArg.DimExprArg(dim, intTok.span())),
                    false,
                    intTok.span());
        }
        LexToken start = p.cur();
        AstType.CapPrefix cap = tryParseCapPrefix();
        AstType inner = parseNonParenNullableType();
        AstType argType =
                cap != null
                        ? new AstType.Qualified(cap, inner, start.span().merge(inner.span()))
                        : inner;
        return new AstType.TypeArgs(
                List.of(new AstType.TypeArg.TypeOrDimRef(argType, false, argType.span())),
                false,
                argType.span());
    }

    private AstType.TypeArg parseTypeArg() {
        LexToken t = p.cur();
        if (t.kind() == TokenKind.ID && p.peek(1).kind() == TokenKind.COLON) {
            p.advance();
            p.advance();
            p.skipNls();
            AstType.DimExpr dim = parseDimExpr();
            return new AstType.TypeArg.LabeledDim(
                    t.text(), t.span(), dim, t.span().merge(dim.span()));
        }
        if (t.kind() == TokenKind.ID && p.peek(1).kind() == TokenKind.ASSIGN) {
            p.advance();
            p.advance();
            p.skipNls();
            AstType.DimExpr dim = parseDimExpr();
            return new AstType.TypeArg.NamedDimRefinement(
                    t.text(), t.span(), dim, t.span().merge(dim.span()));
        }
        AstType.DimExpr nonTypeDim = tryParseDimExprNonType();
        if (nonTypeDim != null) {
            return new AstType.TypeArg.DimExprArg(nonTypeDim, nonTypeDim.span());
        }
        AstType ty = parseType();
        SourceSpan endSpan = ty.span();
        boolean pack = false;
        if (p.curKind() == TokenKind.ELLIPSIS) {
            endSpan = p.advance().span();
            pack = true;
        }
        return new AstType.TypeArg.TypeOrDimRef(ty, pack, ty.span().merge(endSpan));
    }

    /**
     * Exact match for {@code Babble.g4}'s {@code dimExprNonType}: succeeds only when the argument
     * parses as a dimension expression that is NOT a plain {@code dimAtomId} (i.e. contains an
     * integer constant, {@code this.field}, or arithmetic operator) and ends at a type-arg
     * boundary.
     */
    private AstType.DimExpr tryParseDimExprNonType() {
        TokenKind k = p.curKind();
        if (k != TokenKind.INT
                && k != TokenKind.THIS
                && k != TokenKind.ID
                && k != TokenKind.LPAREN) {
            return null;
        }
        int saved = p.pos();
        try {
            AstType.DimExpr dim = parseDimExpr();
            TokenKind after = p.peekAfterNls().kind();
            if (isNonTypeDim(dim) && (after == TokenKind.COMMA || after == TokenKind.RPAREN)) {
                return dim;
            }
        } catch (ParseException ignored) {
            // Fall through to parseType().
        }
        p.restore(saved);
        return null;
    }

    private static boolean isNonTypeDim(AstType.DimExpr dim) {
        return switch (dim) {
            case AstType.DimExpr.IntConst ignored -> true;
            case AstType.DimExpr.Binary ignored -> true;
            case AstType.DimExpr.Path path -> path.isThisRooted() && path.segments().size() >= 2;
            case AstType.DimExpr.Paren paren -> isNonTypeDim(paren.inner());
        };
    }

    List<AstType.DimConstraint> parseWhereClause() {
        p.expect(TokenKind.WHERE);
        p.skipNls();
        List<AstType.DimConstraint> constraints = new ArrayList<>();
        if (p.curKind() == TokenKind.LPAREN) {
            p.advance();
            p.skipNls();
            constraints.add(parseDimConstraint());
            p.skipNls();
            while (p.curKind() == TokenKind.COMMA) {
                p.advance();
                p.skipNls();
                if (p.curKind() == TokenKind.RPAREN) {
                    break;
                }
                constraints.add(parseDimConstraint());
                p.skipNls();
            }
            p.expect(TokenKind.RPAREN);
        } else {
            constraints.add(parseDimConstraint());
        }
        return List.copyOf(constraints);
    }

    private AstType.DimConstraint parseDimConstraint() {
        AstType.DimExpr left = parseDimExpr();
        p.expect(TokenKind.EQ);
        p.skipNls();
        AstType.DimExpr right = parseDimExpr();
        return new AstType.DimConstraint(left, right, left.span().merge(right.span()));
    }

    private AstType.DimExpr parseDimExpr() {
        AstType.DimExpr cur = parseDimMul();
        while (p.curKind() == TokenKind.PLUS || p.curKind() == TokenKind.MINUS) {
            AstType.DimOp op =
                    p.advance().kind() == TokenKind.PLUS ? AstType.DimOp.ADD : AstType.DimOp.SUB;
            p.skipNls();
            AstType.DimExpr rhs = parseDimMul();
            cur = new AstType.DimExpr.Binary(op, cur, rhs, cur.span().merge(rhs.span()));
        }
        return cur;
    }

    private AstType.DimExpr parseDimMul() {
        AstType.DimExpr cur = parseDimAtom();
        while (p.curKind() == TokenKind.MUL || p.curKind() == TokenKind.DIV) {
            AstType.DimOp op =
                    p.advance().kind() == TokenKind.MUL ? AstType.DimOp.MUL : AstType.DimOp.DIV;
            p.skipNls();
            AstType.DimExpr rhs = parseDimAtom();
            cur = new AstType.DimExpr.Binary(op, cur, rhs, cur.span().merge(rhs.span()));
        }
        return cur;
    }

    private AstType.DimExpr parseDimAtom() {
        LexToken t = p.cur();
        if (t.kind() == TokenKind.INT) {
            p.advance();
            return new AstType.DimExpr.IntConst(t.text(), t.span());
        }
        if (t.kind() == TokenKind.THIS || t.kind() == TokenKind.ID) {
            p.advance();
            List<String> segs = new ArrayList<>(2);
            segs.add(t.text());
            LexToken last = t;
            while (p.curKind() == TokenKind.DOT) {
                p.advance();
                last = p.expectMemberName();
                segs.add(last.text());
            }
            return new AstType.DimExpr.Path(List.copyOf(segs), LexToken.spanBetween(t, last));
        }
        if (t.kind() == TokenKind.LPAREN) {
            LexToken open = p.advance();
            p.skipNls();
            AstType.DimExpr inner = parseDimExpr();
            p.skipNls();
            LexToken close = p.expect(TokenKind.RPAREN);
            return new AstType.DimExpr.Paren(inner, LexToken.spanBetween(open, close));
        }
        throw p.fail(null);
    }

    private static boolean isDimOp(TokenKind k) {
        return k == TokenKind.PLUS
                || k == TokenKind.MINUS
                || k == TokenKind.MUL
                || k == TokenKind.DIV;
    }

    // --- Effect & calling clauses ---

    AstExpr.EffectPrefix tryParseEffectPrefix() {
        if (!p.curKind().isEffectPrefixStarter()) {
            return null;
        }
        LexToken start = p.cur();
        SourceSpan endSpan = start.span();

        AstExpr.WordToken axiomTok = null;
        if (p.curKind() == TokenKind.AXIOM) {
            LexToken t = p.advance();
            axiomTok = new AstExpr.WordToken(t.text(), t.span());
            endSpan = t.span();
        }
        AstExpr.WordToken mutTok = null;
        AstExpr.WordToken sharingTok = null;
        if (p.curKind() == TokenKind.CONST || p.curKind() == TokenKind.MUT) {
            LexToken t = p.advance();
            mutTok = new AstExpr.WordToken(t.text(), t.span());
            endSpan = t.span();
            if (p.curKind() == TokenKind.BORROWED || p.curKind() == TokenKind.SHARED) {
                LexToken t2 = p.advance();
                sharingTok = new AstExpr.WordToken(t2.text(), t2.span());
                endSpan = t2.span();
            }
        } else if (p.curKind() == TokenKind.BORROWED || p.curKind() == TokenKind.SHARED) {
            LexToken t = p.advance();
            sharingTok = new AstExpr.WordToken(t.text(), t.span());
            endSpan = t.span();
        }
        AstExpr.WordToken purityTok = null;
        if (p.curKind() == TokenKind.PURE
                || p.curKind() == TokenKind.VOLATILE
                || p.curKind() == TokenKind.IO) {
            LexToken t = p.advance();
            purityTok = new AstExpr.WordToken(t.text(), t.span());
            endSpan = t.span();
        }
        AstExpr.WordToken nothrowTok = null;
        if (p.curKind() == TokenKind.NOTHROW) {
            LexToken t = p.advance();
            nothrowTok = new AstExpr.WordToken(t.text(), t.span());
            endSpan = t.span();
        }
        AstExpr.WordToken threadsafeTok = null;
        if (p.curKind() == TokenKind.THREADSAFE) {
            LexToken t = p.advance();
            threadsafeTok = new AstExpr.WordToken(t.text(), t.span());
            endSpan = t.span();
        }
        List<AstExpr.WordToken> algebraic = new ArrayList<>();
        while (p.curKind().isAlgebraicMod()) {
            LexToken t = p.advance();
            algebraic.add(new AstExpr.WordToken(t.text(), t.span()));
            endSpan = t.span();
        }
        AstExpr.CallingClause calling = null;
        if (p.curKind() == TokenKind.CALLING) {
            calling = parseCallingClause();
            endSpan = calling.span();
        }
        return new AstExpr.EffectPrefix(
                axiomTok,
                mutTok,
                sharingTok,
                purityTok,
                nothrowTok,
                threadsafeTok,
                List.copyOf(algebraic),
                calling,
                start.span().merge(endSpan));
    }

    private AstExpr.CallingClause parseCallingClause() {
        LexToken start = p.expect(TokenKind.CALLING);
        List<AstExpr.WordToken> names = new ArrayList<>();
        SourceSpan endSpan;
        if (p.curKind() == TokenKind.LPAREN) {
            p.advance();
            p.skipNls();
            LexToken first = p.expectIdent();
            names.add(new AstExpr.WordToken(first.text(), first.span()));
            p.skipNls();
            while (p.curKind() == TokenKind.COMMA) {
                p.advance();
                p.skipNls();
                if (p.curKind() == TokenKind.RPAREN) {
                    break;
                }
                LexToken next = p.expectIdent();
                names.add(new AstExpr.WordToken(next.text(), next.span()));
                p.skipNls();
            }
            endSpan = p.expect(TokenKind.RPAREN).span();
        } else {
            LexToken id = p.expectIdent();
            names.add(new AstExpr.WordToken(id.text(), id.span()));
            endSpan = id.span();
        }
        return new AstExpr.CallingClause(List.copyOf(names), start.span().merge(endSpan));
    }

    // --- Function type parameters ---

    AstType.FnTypeParams parseFnTypeParams() {
        AstParser.ParamListResult<AstType.FnTypeParam> res =
                p.parseParamList(this::parseFnTypeParam);
        return new AstType.FnTypeParams(res.params(), res.kwOnlyStart(), res.span());
    }

    private AstType.FnTypeParam parseFnTypeParam() {
        LexToken start = p.cur();
        String name = null;
        SourceSpan nameSpan = null;
        if (start.kind().isIdent() && p.peek(1).kind() == TokenKind.COLON) {
            p.advance();
            p.advance();
            name = start.text();
            nameSpan = start.span();
        }
        AstType paramType = parseType();
        SourceSpan endSpan = paramType.span();
        AstType.RestKind restKind = AstType.RestKind.NONE;
        if (p.curKind() == TokenKind.ELLIPSIS) {
            endSpan = p.advance().span();
            restKind = AstType.RestKind.VARIADIC;
        } else if (p.curKind() == TokenKind.Q_ELLIPSIS) {
            endSpan = p.advance().span();
            restKind = AstType.RestKind.OPTIONAL_VARIADIC;
        }
        boolean optional = false;
        if (p.curKind() == TokenKind.ASSIGN) {
            p.advance();
            p.skipNls();
            endSpan = p.expect(TokenKind.ELLIPSIS).span();
            optional = true;
        }
        return new AstType.FnTypeParam(
                name, nameSpan, paramType, restKind, optional, start.span().merge(endSpan));
    }

    // --- Axiom declarations ---

    AstExpr.Axiom parseAxiomExpr(boolean isExport, LexToken start) {
        p.expect(TokenKind.AXIOM);
        LexToken first = p.cur();
        if (!first.kind().isIdent() && !first.kind().isCoreScalarKeyword()) {
            throw p.fail(null);
        }
        p.advance();
        List<String> segs = new ArrayList<>();
        segs.add(first.text());
        LexToken last = first;
        while (p.curKind() == TokenKind.DOT) {
            p.advance();
            last = p.expectMemberName();
            segs.add(last.text());
        }
        AstAxiom.Target target =
                new AstAxiom.Target(List.copyOf(segs), LexToken.spanBetween(first, last));
        List<AstType.TypeParam> tparams = List.of();
        if (p.curKind() == TokenKind.OF) {
            p.advance();
            tparams = parseTypeParameters();
        }
        p.expect(TokenKind.COLON);
        AstAxiom.AxiomType axiomType = parseAxiomType();
        return new AstExpr.Axiom(
                isExport, target, tparams, axiomType, start.span().merge(axiomType.span()));
    }

    private AstAxiom.AxiomType parseAxiomType() {
        TokenKind k = p.curKind();
        if (k == TokenKind.FN) {
            return parseFnAxiomType();
        }
        if (k == TokenKind.CLASS) {
            return parseClassAxiomType();
        }
        AstType valType = parseAxiomValueType();
        return new AstAxiom.AxiomType.Value(valType, valType.span());
    }

    private AstAxiom.AxiomType.Fn parseFnAxiomType() {
        LexToken start = p.expect(TokenKind.FN);
        SourceSpan endSpan = start.span();
        List<AstType.TypeParam> tparams = List.of();
        if (p.curKind() == TokenKind.OF) {
            p.advance();
            tparams = parseTypeParameters();
            endSpan = p.prev().span();
        }
        AstAxiom.AxiomEffectPrefix effectPrefix = tryParseAxiomEffectPrefix();
        if (effectPrefix != null) {
            endSpan = effectPrefix.span();
        }
        AstType.FnTypeParams params = null;
        if (p.curKind() == TokenKind.LPAREN) {
            params = parseFnTypeParams();
            endSpan = params.span();
        }
        AstType returnType = null;
        if (p.curKind() == TokenKind.COLON) {
            p.advance();
            p.skipNls();
            returnType = parseType();
            endSpan = returnType.span();
        }
        return new AstAxiom.AxiomType.Fn(
                tparams, effectPrefix, params, returnType, start.span().merge(endSpan));
    }

    private AstAxiom.AxiomEffectPrefix tryParseAxiomEffectPrefix() {
        if (!p.curKind().isAxiomEffectWord() && p.curKind() != TokenKind.CALLING) {
            return null;
        }
        LexToken start = p.cur();
        SourceSpan endSpan = start.span();
        List<AstExpr.WordToken> words = new ArrayList<>();
        while (p.curKind().isAxiomEffectWord()) {
            LexToken w = p.advance();
            words.add(new AstExpr.WordToken(w.text(), w.span()));
            endSpan = w.span();
        }
        AstExpr.CallingClause calling = null;
        if (p.curKind() == TokenKind.CALLING) {
            calling = parseCallingClause();
            endSpan = calling.span();
        }
        return new AstAxiom.AxiomEffectPrefix(
                List.copyOf(words), calling, start.span().merge(endSpan));
    }

    private AstAxiom.AxiomType.Class parseClassAxiomType() {
        LexToken start = p.expect(TokenKind.CLASS);
        List<AstExpr.WordToken> classWords = new ArrayList<>();
        while (p.curKind() == TokenKind.ID) {
            LexToken w = p.advance();
            classWords.add(new AstExpr.WordToken(w.text(), w.span()));
        }
        p.skipNls();
        List<AstAxiom.AxiomMember> instanceMembers = null;
        List<AstAxiom.AxiomMember> staticMembers = null;
        SourceSpan endSpan;
        if (p.curKind() == TokenKind.STATIC) {
            p.advance();
            p.skipNls();
            AxiomMembersSection sec = parseAxiomMembers();
            staticMembers = sec.members();
            endSpan = sec.span();
        } else {
            AxiomMembersSection instSec = parseAxiomMembers();
            instanceMembers = instSec.members();
            endSpan = instSec.span();
            if (p.peekAfterNls().kind() == TokenKind.STATIC) {
                p.skipNls();
                p.advance();
                p.skipNls();
                AxiomMembersSection staticSec = parseAxiomMembers();
                staticMembers = staticSec.members();
                endSpan = staticSec.span();
            }
        }
        return new AstAxiom.AxiomType.Class(
                List.copyOf(classWords),
                instanceMembers,
                staticMembers,
                start.span().merge(endSpan));
    }

    private record AxiomMembersSection(List<AstAxiom.AxiomMember> members, SourceSpan span) {}

    private AxiomMembersSection parseAxiomMembers() {
        LexToken open = p.expect(TokenKind.LPAREN);
        p.skipSeps();
        List<AstAxiom.AxiomMember> members = new ArrayList<>();
        if (p.curKind() != TokenKind.RPAREN) {
            members.add(parseAxiomMember());
            while (p.curKind().isSep()) {
                p.skipSeps();
                if (p.curKind() == TokenKind.RPAREN) {
                    break;
                }
                members.add(parseAxiomMember());
            }
        }
        LexToken close = p.expect(TokenKind.RPAREN);
        return new AxiomMembersSection(List.copyOf(members), LexToken.spanBetween(open, close));
    }

    private AstAxiom.AxiomMember parseAxiomMember() {
        LexToken start = p.expect(TokenKind.DEF);
        LexToken nameTok;
        if (p.curKind() == TokenKind.MUL) {
            nameTok = p.advance();
        } else {
            nameTok = p.expectMemberName();
        }
        p.expect(TokenKind.COLON);
        AstAxiom.AxiomType type = parseAxiomType();
        return new AstAxiom.AxiomMember(
                nameTok.text(), nameTok.span(), type, start.span().merge(type.span()));
    }

    private AstType parseAxiomValueType() {
        LexToken start = p.cur();
        AstType.CapPrefix cap = tryParseCapPrefix();
        AstType first = parseAxiomIntersectionType();
        AstType union;
        if (p.curKind() != TokenKind.PIPE) {
            union = first;
        } else {
            List<AstType> members = new ArrayList<>();
            members.add(first);
            SourceSpan endSpan = first.span();
            while (p.curKind() == TokenKind.PIPE) {
                p.advance();
                p.skipNls();
                AstType next = parseQualifiedIntersectionType();
                members.add(next);
                endSpan = next.span();
            }
            union = new AstType.Union(List.copyOf(members), first.span().merge(endSpan));
        }
        if (cap != null) {
            return new AstType.Qualified(cap, union, start.span().merge(union.span()));
        }
        return union;
    }

    private AstType parseAxiomIntersectionType() {
        AstType first = parseAxiomValueHead();
        if (p.curKind() != TokenKind.AMP) {
            return first;
        }
        List<AstType> members = new ArrayList<>();
        members.add(first);
        SourceSpan endSpan = first.span();
        while (p.curKind() == TokenKind.AMP) {
            p.advance();
            p.skipNls();
            AstType next = parseQualifiedNullableType();
            members.add(next);
            endSpan = next.span();
        }
        return new AstType.Intersection(List.copyOf(members), first.span().merge(endSpan));
    }

    private AstType parseAxiomValueHead() {
        return switch (p.curKind()) {
            case LPAREN -> parseParenType();
            case OVERLOAD -> parseOverloadType();
            case NULL -> new AstType.Null(p.advance().span());
            default -> parseSimpleType();
        };
    }
}
