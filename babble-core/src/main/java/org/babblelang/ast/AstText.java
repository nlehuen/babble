package org.babblelang.ast;

import java.util.List;

/**
 * Compact AST-to-text formatting matching ANTLR's whitespace-stripped {@code getText()} for {@code
 * CallSite}, {@code OpSite}, and front-end diagnostic messages ({@code BIP015-D4}).
 */
public final class AstText {
    private AstText() {}

    public static String compact(AstNode node) {
        if (node == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        append(node, sb);
        return sb.toString();
    }

    private static void append(AstNode node, StringBuilder sb) {
        switch (node) {
            case AstExpr e -> appendExpr(e, sb);
            case AstType t -> appendType(t, sb);
            case AstType.DimExpr d -> appendDim(d, sb);
            case AstType.DimConstraint dc -> {
                appendDim(dc.left(), sb);
                sb.append("==");
                appendDim(dc.right(), sb);
            }
            case AstType.TypeArgs ta -> appendTypeArgs(ta, sb);
            case AstType.TypeArg arg -> appendTypeArg(arg, sb);
            case AstType.CapPrefix cp -> {
                if (cp.mutability() != null) {
                    sb.append(cp.mutability().text());
                }
                if (cp.sharing() != null) {
                    sb.append(cp.sharing().text());
                }
            }
            case AstExpr.WordToken wt -> sb.append(wt.text());
            default -> sb.append(node);
        }
    }

    private static void appendExpr(AstExpr expr, StringBuilder sb) {
        switch (expr) {
            case AstExpr.Ident id -> sb.append(id.name());
            case AstExpr.This ignored -> sb.append("this");
            case AstExpr.Super s -> {
                sb.append("super");
                if (s.qualifier() != null) {
                    sb.append('(');
                    appendType(s.qualifier(), sb);
                    sb.append(')');
                }
            }
            case AstExpr.Select s -> {
                appendExpr(s.target(), sb);
                sb.append(s.safe() ? "?." : ".");
                sb.append(s.member());
            }
            case AstExpr.NonNull n -> {
                appendExpr(n.target(), sb);
                sb.append('!');
            }
            case AstExpr.CoreScalar s -> sb.append(s.kind().keyword());
            case AstExpr.TypeApply ta -> {
                appendExpr(ta.target(), sb);
                sb.append("of");
                appendTypeArgs(ta.typeArgs(), sb);
            }
            case AstExpr.Call c -> {
                appendExpr(c.callee(), sb);
                sb.append('(');
                for (int i = 0; i < c.args().size(); i++) {
                    if (i > 0) {
                        sb.append(',');
                    }
                    AstExpr.CallArg a = c.args().get(i);
                    if (a.label() != null) {
                        sb.append(a.label()).append(':');
                    }
                    if (a.spread()) {
                        sb.append("...");
                    }
                    appendExpr(a.value(), sb);
                }
                sb.append(')');
            }
            case AstExpr.Block b -> {
                sb.append('(');
                for (int i = 0; i < b.expressions().size(); i++) {
                    if (i > 0) {
                        sb.append(';');
                    }
                    appendExpr(b.expressions().get(i), sb);
                }
                sb.append(')');
            }
            case AstExpr.Negate n -> {
                sb.append('-');
                appendExpr(n.operand(), sb);
            }
            case AstExpr.BitNot b -> {
                sb.append('~');
                appendExpr(b.operand(), sb);
            }
            case AstExpr.Not n -> {
                sb.append("not");
                appendExpr(n.operand(), sb);
            }
            case AstExpr.As a -> {
                appendExpr(a.expr(), sb);
                sb.append("as");
                appendType(a.targetType(), sb);
            }
            case AstExpr.Binary b -> {
                appendExpr(b.left(), sb);
                sb.append(b.op().symbol());
                appendExpr(b.right(), sb);
            }
            case AstExpr.BoolOpExpr b -> {
                appendExpr(b.left(), sb);
                sb.append(b.op().symbol());
                appendExpr(b.right(), sb);
            }
            case AstExpr.NullCoalesce n -> {
                appendExpr(n.left(), sb);
                sb.append("otherwise");
                appendExpr(n.right(), sb);
            }
            case AstExpr.Range r -> {
                appendExpr(r.left(), sb);
                sb.append(r.inclusive() ? ".." : "..<");
                appendExpr(r.right(), sb);
            }
            case AstExpr.Is i -> {
                appendExpr(i.expr(), sb);
                sb.append("is");
                appendType(i.targetType(), sb);
            }
            case AstExpr.In i -> {
                appendExpr(i.left(), sb);
                sb.append(i.negated() ? "notin" : "in");
                appendExpr(i.right(), sb);
            }
            case AstExpr.Assign a -> {
                appendExpr(a.lhs(), sb);
                sb.append(a.op().symbol());
                appendExpr(a.value(), sb);
            }
            case AstExpr.NullLit ignored -> sb.append("null");
            case AstExpr.BoolLit b -> sb.append(b.value() ? "true" : "false");
            case AstExpr.Recurse ignored -> sb.append("recurse");
            case AstExpr.IntLit i -> sb.append(i.rawText());
            case AstExpr.LongLit l -> sb.append(l.rawText());
            case AstExpr.Float16Lit f -> sb.append(f.rawText());
            case AstExpr.BFloat16Lit f -> sb.append(f.rawText());
            case AstExpr.FloatLit f -> sb.append(f.rawText());
            case AstExpr.DoubleLit d -> sb.append(d.rawText());
            case AstExpr.CharLit c -> sb.append(c.rawText());
            case AstExpr.StringLit s -> sb.append(s.rawText());
            case AstExpr.If i -> {
                sb.append("if");
                appendExpr(i.test(), sb);
                sb.append("then");
                appendExpr(i.thenBlock(), sb);
                if (i.elseBranch() != null) {
                    sb.append("else");
                    appendExpr(i.elseBranch(), sb);
                }
            }
            case AstExpr.Literally l -> {
                sb.append("literally");
                appendExpr(l.body(), sb);
            }
            case AstExpr.Throw t -> {
                sb.append("throw");
                appendExpr(t.value(), sb);
            }
            case AstExpr.Fn ignored -> sb.append("fn(...)");
            case AstExpr.Overload o -> {
                sb.append("overload(");
                for (int i = 0; i < o.alternatives().size(); i++) {
                    if (i > 0) {
                        sb.append(',');
                    }
                    appendExpr(o.alternatives().get(i), sb);
                }
                sb.append(')');
            }
            case AstExpr.ClassDef c -> sb.append(c.isRecord() ? "record(...)" : "class(...)");
            case AstExpr.InterfaceDef iface ->
                    sb.append(iface.isSealed() ? "sealed interface(...)" : "interface(...)");
            case AstExpr.EnumDef ignored -> sb.append("enum(...)");
            default -> sb.append(expr.getClass().getSimpleName());
        }
    }

    private static void appendType(AstType type, StringBuilder sb) {
        switch (type) {
            case AstType.Qualified q -> {
                append(q.cap(), sb);
                appendType(q.inner(), sb);
            }
            case AstType.Union u -> {
                for (int i = 0; i < u.members().size(); i++) {
                    if (i > 0) {
                        sb.append('|');
                    }
                    appendType(u.members().get(i), sb);
                }
            }
            case AstType.Intersection in -> {
                for (int i = 0; i < in.members().size(); i++) {
                    if (i > 0) {
                        sb.append('&');
                    }
                    appendType(in.members().get(i), sb);
                }
            }
            case AstType.Paren p -> {
                sb.append('(');
                appendType(p.inner(), sb);
                sb.append(')');
                appendNullMod(p.nullMod(), sb);
            }
            case AstType.Simple s -> {
                sb.append(s.name());
                if (s.bounds() != null) {
                    sb.append('(');
                    List<AstType.ScalarConstraint> cs = s.bounds().constraints();
                    for (int i = 0; i < cs.size(); i++) {
                        if (i > 0) {
                            sb.append(',');
                        }
                        appendConstraint(cs.get(i), sb);
                    }
                    sb.append(')');
                }
                appendNullMod(s.nullMod(), sb);
                if (s.typeArgs() != null) {
                    sb.append("of");
                    appendTypeArgs(s.typeArgs(), sb);
                }
            }
            case AstType.Function f -> {
                sb.append("fn(");
                List<AstType.FnTypeParam> ps = f.params().params();
                for (int i = 0; i < ps.size(); i++) {
                    if (i > 0) {
                        sb.append(',');
                    }
                    AstType.FnTypeParam p = ps.get(i);
                    if (p.name() != null) {
                        sb.append(p.name()).append(':');
                    }
                    appendType(p.type(), sb);
                }
                sb.append(')');
                if (f.returnType() != null) {
                    sb.append(':');
                    appendType(f.returnType(), sb);
                }
            }
            case AstType.Overload o -> {
                sb.append("overload(");
                for (int i = 0; i < o.alternatives().size(); i++) {
                    if (i > 0) {
                        sb.append(',');
                    }
                    appendType(o.alternatives().get(i), sb);
                }
                sb.append(')');
            }
            case AstType.Null ignored -> sb.append("null");
        }
    }

    private static void appendNullMod(AstType.NullMod mod, StringBuilder sb) {
        if (mod == AstType.NullMod.NULLABLE) {
            sb.append('?');
        } else if (mod == AstType.NullMod.NONNULL) {
            sb.append('!');
        }
    }

    private static void appendTypeArgs(AstType.TypeArgs ta, StringBuilder sb) {
        if (ta.parenthesized()) {
            sb.append('(');
            for (int i = 0; i < ta.args().size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                appendTypeArg(ta.args().get(i), sb);
            }
            sb.append(')');
        } else if (!ta.args().isEmpty()) {
            appendTypeArg(ta.args().getFirst(), sb);
        }
    }

    private static void appendTypeArg(AstType.TypeArg arg, StringBuilder sb) {
        switch (arg) {
            case AstType.TypeArg.LabeledDim ld -> {
                sb.append(ld.label()).append(':');
                appendDim(ld.dim(), sb);
            }
            case AstType.TypeArg.NamedDimRefinement nd -> {
                sb.append(nd.name()).append('=');
                appendDim(nd.dim(), sb);
            }
            case AstType.TypeArg.DimExprArg de -> appendDim(de.dim(), sb);
            case AstType.TypeArg.TypeOrDimRef td -> {
                appendType(td.type(), sb);
                if (td.pack()) {
                    sb.append("...");
                }
            }
        }
    }

    private static void appendDim(AstType.DimExpr dim, StringBuilder sb) {
        switch (dim) {
            case AstType.DimExpr.IntConst ic -> sb.append(ic.rawText());
            case AstType.DimExpr.Path p -> sb.append(String.join(".", p.segments()));
            case AstType.DimExpr.Binary b -> {
                appendDim(b.left(), sb);
                sb.append(b.op().symbol());
                appendDim(b.right(), sb);
            }
            case AstType.DimExpr.Paren p -> {
                sb.append('(');
                appendDim(p.inner(), sb);
                sb.append(')');
            }
        }
    }

    private static void appendConstraint(AstType.ScalarConstraint c, StringBuilder sb) {
        switch (c) {
            case AstType.ScalarConstraint.Neq n -> {
                sb.append("!=");
                appendConstScalar(n.lo(), sb);
                if (n.hi() != null) {
                    sb.append(Boolean.TRUE.equals(n.inclusive()) ? ".." : "..<");
                    appendConstScalar(n.hi(), sb);
                }
            }
            case AstType.ScalarConstraint.Rel r -> {
                sb.append(r.op().symbol());
                appendConstScalar(r.bound(), sb);
            }
            case AstType.ScalarConstraint.Range r -> {
                appendConstScalar(r.lo(), sb);
                sb.append(r.inclusive() ? ".." : "..<");
                appendConstScalar(r.hi(), sb);
            }
        }
    }

    private static void appendConstScalar(AstType.ConstScalarLit lit, StringBuilder sb) {
        if (lit.negated()) {
            sb.append('-');
        }
        sb.append(lit.rawText());
    }
}
