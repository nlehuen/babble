package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstPattern;
import org.babblelang.common.SourceSpan;

/**
 * Pattern scope analysis for {@code match}/{@code case}/{@code else} ({@code BIP038}, extracted
 * from {@link BlockScopes} for {@code BIP066-I4} generalized {@code _} discard bindings).
 */
final class PatternScopes {
    private PatternScopes() {}

    private record PatternBinding(String name, SourceSpan nameSpan, AstNode decl) {}

    static void visitDefDestructureExpression(BlockScopes pass, AstExpr.DefDestructure ctx) {
        ScopeNode scope = pass.current();
        if (scope.whileTests > 0) {
            pass.recordError("Definition in a while test", ctx.pattern());
        }
        if (scope.kind == ScopeNode.Kind.CLASS_BODY
                || scope.kind == ScopeNode.Kind.STATIC_BODY
                || scope.kind == ScopeNode.Kind.INTERFACE_BODY) {
            pass.recordError("Destructuring def is not allowed as a type member", ctx);
            pass.visit(ctx.value());
            return;
        }
        Set<String> seen = new HashSet<>();
        registerDefDestructurePattern(pass, ctx.pattern(), seen);
        pass.visit(ctx.value());
    }

    private static void registerDefDestructurePattern(
            BlockScopes pass, AstPattern.DefDestrPattern pat, Set<String> seen) {
        switch (pat) {
            case AstPattern.DefDestrPattern.DefTuple tp -> {
                for (AstPattern.DefTupleElem elem : tp.elements()) {
                    switch (elem) {
                        case AstPattern.DefTupleElem.Nested nested ->
                                registerDefDestructurePattern(pass, nested.pattern(), seen);
                        case AstPattern.DefTupleElem.Bind bind -> {
                            if (bind.type() != null) {
                                pass.visit(bind.type());
                            }
                            String name = bind.name();
                            if (!"_".equals(name)) {
                                if (!seen.add(name)) {
                                    pass.recordError(
                                            "Duplicate binding in destructuring: " + name,
                                            bind.nameSpan());
                                } else {
                                    pass.declare(name, bind.nameSpan(), bind, true);
                                }
                            }
                        }
                    }
                }
            }
            case AstPattern.DefDestrPattern.DefRecord rp -> {
                pass.occurrences.add(
                        new BlockScopes.Occurrence(rp, rp.targetPath().getFirst(), pass.current()));
                for (AstPattern.DefRecordArg arg : rp.args()) {
                    switch (arg.elem()) {
                        case AstPattern.DefRecordElem.Nested nested ->
                                registerDefDestructurePattern(pass, nested.pattern(), seen);
                        case AstPattern.DefRecordElem.Bind bind -> {
                            String name = bind.name();
                            if (!"_".equals(name)) {
                                if (!seen.add(name)) {
                                    pass.recordError(
                                            "Duplicate binding in destructuring: " + name,
                                            bind.nameSpan());
                                } else {
                                    pass.declare(name, bind.nameSpan(), bind, true);
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    static void visitMatchExpression(BlockScopes pass, AstExpr.Match ctx) {
        pass.visit(ctx.scrutinee());
        for (AstExpr.CaseClause clause : ctx.cases()) {
            List<PatternBinding> bindings = new ArrayList<>();
            collectPattern(pass, clause.pattern(), true, clause.guard() != null, false, bindings);
            pass.inScope(
                    ScopeNode.Kind.BLOCK,
                    clause,
                    null,
                    () -> {
                        for (PatternBinding b : bindings) {
                            String bName = b.name();
                            if (!"_".equals(bName) && pass.current().names.containsKey(bName)) {
                                throw BlockScopes.error(
                                        "Duplicate pattern variable: " + bName, b.nameSpan());
                            }
                            pass.declare(bName, b.nameSpan(), b.decl(), false);
                        }
                        if (clause.guard() != null) {
                            pass.visit(clause.guard());
                        }
                        pass.visit(clause.body());
                    });
        }
        if (ctx.elseClause() != null) {
            AstExpr.ElseClause ec = ctx.elseClause();
            if (ec.bindingName() != null) {
                pass.inScope(
                        ScopeNode.Kind.BLOCK,
                        ec,
                        null,
                        () -> {
                            pass.declare(ec.bindingName(), ec.bindingSpan(), ec, false);
                            pass.visit(ec.body());
                        });
            } else {
                pass.visit(ec.body());
            }
        }
    }

    private static void collectPattern(
            BlockScopes pass,
            AstPattern pat,
            boolean topLevel,
            boolean hasGuard,
            boolean inOr,
            List<PatternBinding> bindings) {
        switch (pat) {
            case AstPattern.Or orPat -> {
                for (AstPattern alt : orPat.alternatives()) {
                    collectPattern(pass, alt, topLevel, hasGuard, true, bindings);
                }
            }
            case AstPattern.Binding bp -> {
                if (inOr && !"_".equals(bp.name())) {
                    throw BlockScopes.error(
                            "Pattern binding not allowed in OR-pattern: " + bp.name(),
                            bp.nameSpan());
                }
                if (topLevel && bp.type() == null && !hasGuard) {
                    throw BlockScopes.error(
                            "Unconditional binding in case: use else def "
                                    + bp.name()
                                    + " (...) or add a type or guard",
                            bp);
                }
                if (bp.type() != null) {
                    pass.visit(bp.type());
                }
                if (!inOr) {
                    bindings.add(new PatternBinding(bp.name(), bp.nameSpan(), bp));
                }
                if (bp.args() != null) {
                    collectPatternArgs(pass, bp.args(), inOr, bindings);
                }
            }
            case AstPattern.TypeOrDestructure tp -> {
                pass.visit(tp.type());
                if (tp.args() != null) {
                    collectPatternArgs(pass, tp.args(), inOr, bindings);
                }
            }
            case AstPattern.Relational rp -> {
                checkValuePatternExpression(rp.rhs());
                pass.visit(rp.rhs());
            }
            case AstPattern.Membership mp -> {
                checkValuePatternExpression(mp.container());
                pass.visit(mp.container());
            }
            case AstPattern.Value vp -> {
                if (isWildcardExpr(vp.expr())) {
                    if (topLevel) {
                        throw BlockScopes.error(
                                "Wildcard _ is not allowed as a top-level case: use else (...)",
                                vp);
                    }
                    return;
                }
                checkValuePatternExpression(vp.expr());
                pass.visit(vp.expr());
            }
        }
    }

    private static void collectPatternArgs(
            BlockScopes pass,
            AstPattern.PatternArgs args,
            boolean inOr,
            List<PatternBinding> bindings) {
        for (AstPattern.PatternArg arg : args.args()) {
            collectPattern(pass, arg.pattern(), false, false, inOr, bindings);
        }
        if (args.rest() != null && args.rest().bindingName() != null) {
            String name = args.rest().bindingName();
            SourceSpan span = args.rest().bindingSpan();
            if (inOr && !"_".equals(name)) {
                throw BlockScopes.error("Pattern binding not allowed in OR-pattern: " + name, span);
            }
            if (!inOr) {
                bindings.add(new PatternBinding(name, span, args.rest()));
            }
        }
    }

    static boolean isWildcardExpr(AstExpr expr) {
        return expr instanceof AstExpr.Ident id && "_".equals(id.name());
    }

    private static void checkValuePatternExpression(AstExpr expr) {
        String form = disallowedValuePatternForm(expr);
        if (form != null) {
            throw BlockScopes.error(
                    "Not a value pattern: " + form + ". Parenthesize it or bind it with def first",
                    expr);
        }
    }

    private static String disallowedValuePatternForm(AstExpr expr) {
        return switch (expr) {
            case AstExpr.If ignored -> "if";
            case AstExpr.Match ignored -> "match";
            case AstExpr.While ignored -> "while";
            case AstExpr.For ignored -> "for";
            case AstExpr.Try ignored -> "try";
            case AstExpr.Parallel ignored -> "parallel";
            case AstExpr.Fn ignored -> "fn";
            case AstExpr.ClassDef cls -> cls.isRecord() ? "record" : "class";
            case AstExpr.InterfaceDef ignored -> "interface";
            case AstExpr.EnumDef ignored -> "enum";
            default -> null;
        };
    }
}
