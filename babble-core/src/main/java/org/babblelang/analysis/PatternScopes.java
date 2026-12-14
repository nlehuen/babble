package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.List;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.babblelang.parser.BabbleParser;

/**
 * Pattern scope analysis for {@code match}/{@code case}/{@code else} ({@code BIP038}, extracted
 * from {@link BlockScopes} for {@code BIP066-I4} generalized {@code _} discard bindings).
 */
final class PatternScopes {
    private PatternScopes() {}

    private record PatternBinding(Token name, ParserRuleContext decl) {}

    static void visitMatchExpression(BlockScopes pass, BabbleParser.MatchExpressionContext ctx) {
        pass.visit(ctx.scrutinee);
        for (BabbleParser.CaseClauseContext clause : ctx.caseClause()) {
            List<PatternBinding> bindings = new ArrayList<>();
            collectPattern(pass, clause.pattern(), true, clause.guard != null, false, bindings);
            pass.inScope(
                    ScopeNode.Kind.BLOCK,
                    clause,
                    null,
                    () -> {
                        for (PatternBinding b : bindings) {
                            String bName = b.name().getText();
                            if (!"_".equals(bName) && pass.current().names.containsKey(bName)) {
                                throw BlockScopes.error(
                                        "Duplicate pattern variable: " + bName, b.name());
                            }
                            pass.declare(b.name(), b.decl(), false);
                        }
                        if (clause.guard != null) {
                            pass.visit(clause.guard);
                        }
                        pass.visit(clause.armBlock);
                    });
        }
        if (ctx.elseClause() != null) {
            BabbleParser.ElseClauseContext ec = ctx.elseClause();
            if (ec.name != null) {
                pass.inScope(
                        ScopeNode.Kind.BLOCK,
                        ec,
                        null,
                        () -> {
                            pass.declare(ec.name, ec, false);
                            pass.visit(ec.elseBlock);
                        });
            } else {
                pass.visit(ec.elseBlock);
            }
        }
    }

    private static void collectPattern(
            BlockScopes pass,
            BabbleParser.PatternContext pat,
            boolean topLevel,
            boolean hasGuard,
            boolean inOr,
            List<PatternBinding> bindings) {
        List<BabbleParser.AtomicPatternContext> atoms = pat.atomicPattern();
        boolean isOr = inOr || atoms.size() > 1;
        for (BabbleParser.AtomicPatternContext atom : atoms) {
            collectAtomicPattern(pass, atom, topLevel, hasGuard, isOr, bindings);
        }
    }

    private static void collectAtomicPattern(
            BlockScopes pass,
            BabbleParser.AtomicPatternContext atom,
            boolean topLevel,
            boolean hasGuard,
            boolean inOr,
            List<PatternBinding> bindings) {
        switch (atom) {
            case BabbleParser.BindingPatternContext bp -> {
                if (inOr && !"_".equals(bp.name.getText())) {
                    throw BlockScopes.error(
                            "Pattern binding not allowed in OR-pattern: " + bp.name.getText(),
                            bp.name);
                }
                if (topLevel && bp.patternBindingType() == null && !hasGuard) {
                    throw BlockScopes.error(
                            "Unconditional binding in case: use else def "
                                    + bp.name.getText()
                                    + " then (...) or add a type or guard",
                            bp);
                }
                if (bp.patternBindingType() != null) {
                    pass.visit(bp.patternBindingType());
                }
                if (!inOr) {
                    bindings.add(new PatternBinding(bp.name.getStart(), bp));
                }
                if (bp.patternArgs() != null) {
                    collectPatternArgs(pass, bp.patternArgs(), inOr, bindings);
                }
            }
            case BabbleParser.TypeOrDestructurePatternContext tp -> {
                pass.visit(tp.patternType());
                if (tp.patternArgs() != null) {
                    collectPatternArgs(pass, tp.patternArgs(), inOr, bindings);
                }
            }
            case BabbleParser.RelationalPatternContext rp -> {
                checkValuePatternExpression(rp.rhs);
                pass.visit(rp.rhs);
            }
            case BabbleParser.MembershipPatternContext mp -> {
                checkValuePatternExpression(mp.container);
                pass.visit(mp.container);
            }
            case BabbleParser.ValuePatternContext vp -> {
                if (isWildcardExpr(vp.expr)) {
                    if (topLevel) {
                        throw BlockScopes.error(
                                "Wildcard _ is not allowed as a top-level case: use else (...)",
                                vp);
                    }
                    return;
                }
                checkValuePatternExpression(vp.expr);
                pass.visit(vp.expr);
            }
            default -> {}
        }
    }

    private static void collectPatternArgs(
            BlockScopes pass,
            BabbleParser.PatternArgsContext args,
            boolean inOr,
            List<PatternBinding> bindings) {
        for (BabbleParser.PatternArgContext arg : args.patternArg()) {
            collectPattern(pass, arg.pattern(), false, false, inOr, bindings);
        }
        if (args.restPattern() != null && args.restPattern().name != null) {
            Token name = args.restPattern().name.getStart();
            if (inOr && !"_".equals(name.getText())) {
                throw BlockScopes.error(
                        "Pattern binding not allowed in OR-pattern: " + name.getText(), name);
            }
            if (!inOr) {
                bindings.add(new PatternBinding(name, args.restPattern()));
            }
        }
    }

    static boolean isWildcardExpr(ParserRuleContext expr) {
        return ScopeAnalysis.unwrap(expr) instanceof BabbleParser.SelectorContext sel
                && sel.nonOrExpr() == null
                && "_".equals(sel.ident().getText());
    }

    private static void checkValuePatternExpression(ParserRuleContext expr) {
        String form = disallowedValuePatternForm(expr);
        if (form != null) {
            throw BlockScopes.error(
                    "Not a value pattern: " + form + ". Parenthesize it or bind it with def first",
                    expr);
        }
    }

    private static String disallowedValuePatternForm(ParserRuleContext expr) {
        return switch (ScopeAnalysis.unwrap(expr)) {
            case BabbleParser.IfExpressionContext ignored -> "if";
            case BabbleParser.MatchExpressionContext ignored -> "match";
            case BabbleParser.WhileExpressionContext ignored -> "while";
            case BabbleParser.ForExpressionContext ignored -> "for";
            case BabbleParser.TryExpressionContext ignored -> "try";
            case BabbleParser.ParallelExpressionContext ignored -> "parallel";
            case BabbleParser.FunctionLiteralContext ignored -> "fn";
            case BabbleParser.ClassExpressionContext cls ->
                    cls.RECORD() != null ? "record" : "class";
            case BabbleParser.InterfaceExpressionContext ignored -> "interface";
            case BabbleParser.ObjectExpressionContext ignored -> "object";
            case BabbleParser.EnumExpressionContext ignored -> "enum";
            default -> null;
        };
    }
}
