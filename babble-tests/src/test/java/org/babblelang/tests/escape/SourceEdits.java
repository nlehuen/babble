package org.babblelang.tests.escape;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import javax.script.ScriptException;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstFile;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstWalk;
import org.babblelang.engine.BabbleScriptEngine;

/** Span-based edits of Babble source text, shared by the mutators and the minimizer. */
final class SourceEdits {
    private SourceEdits() {}

    /** Replaces {@code [start, end)} by {@code text}. */
    record Edit(int start, int end, String text) {
        String applyTo(String source) {
            return source.substring(0, start) + text + source.substring(end);
        }

        /** How many characters this edit saves. */
        int saved() {
            return end - start - text.length();
        }
    }

    /** The parsed {@code source}, or {@code null} when it does not parse. */
    static AstFile parse(String source) {
        try {
            return BabbleScriptEngine.parseSource(source, "<input>");
        } catch (ScriptException | RuntimeException e) {
            return null;
        }
    }

    static int start(AstNode node) {
        return node.span().startIndex();
    }

    /** The exclusive end offset of {@code node}. */
    static int end(AstNode node) {
        return node.span().stopIndex() + 1;
    }

    static boolean hasSpan(AstNode node) {
        return node != null
                && node.span() != null
                && node.span().startIndex() >= 0
                && node.span().stopIndex() >= node.span().startIndex();
    }

    static String text(String source, AstNode node) {
        return source.substring(start(node), end(node));
    }

    static Edit replace(AstNode node, String text) {
        return new Edit(start(node), end(node), text);
    }

    /** Every node below {@code root}, parents first. */
    static List<AstNode> nodes(AstNode root) {
        List<AstNode> out = new ArrayList<>();
        collect(root, out);
        return out;
    }

    private static void collect(AstNode node, List<AstNode> out) {
        out.add(node);
        AstWalk.forEachChild(node, child -> collect(child, out));
    }

    static boolean contains(AstNode node, Predicate<AstNode> test) {
        if (test.test(node)) {
            return true;
        }
        boolean[] found = {false};
        AstWalk.forEachChild(node, child -> found[0] |= contains(child, test));
        return found[0];
    }

    /**
     * The expressions of {@code file} that compute a value and may be replaced by another
     * expression of the same value: not declarations, callees, assignment targets, or the arguments
     * of {@code import}.
     */
    static List<AstExpr> valueExpressions(AstFile file) {
        Map<AstNode, AstNode> parents = new IdentityHashMap<>(AstWalk.indexParents(file));
        List<AstExpr> out = new ArrayList<>();
        for (AstNode node : nodes(file)) {
            if (node instanceof AstExpr e && hasSpan(e) && isValue(e, parents)) {
                out.add(e);
            }
        }
        return out;
    }

    private static boolean isValue(AstExpr e, Map<AstNode, AstNode> parents) {
        boolean computes =
                switch (e) {
                    case AstExpr.Ident ignored -> true;
                    case AstExpr.Select ignored -> true;
                    case AstExpr.NonNull ignored -> true;
                    case AstExpr.Call ignored -> true;
                    case AstExpr.Negate ignored -> true;
                    case AstExpr.BitNot ignored -> true;
                    case AstExpr.Not ignored -> true;
                    case AstExpr.As ignored -> true;
                    case AstExpr.Binary ignored -> true;
                    case AstExpr.BoolOpExpr ignored -> true;
                    case AstExpr.NullCoalesce ignored -> true;
                    case AstExpr.Is ignored -> true;
                    case AstExpr.In ignored -> true;
                    case AstExpr.If ignored -> true;
                    case AstExpr.Match ignored -> true;
                    case AstExpr.IntLit ignored -> true;
                    case AstExpr.LongLit ignored -> true;
                    case AstExpr.DoubleLit ignored -> true;
                    case AstExpr.BoolLit ignored -> true;
                    case AstExpr.StringLit ignored -> true;
                    default -> false;
                };
        if (!computes || contains(e, SourceEdits::isImport)) {
            return false;
        }
        AstNode parent = parents.get(e);
        return switch (parent) {
            case AstExpr.Call ignored -> false; // The callee; arguments sit in a CallArg.
            case AstExpr.Assign a -> a.lhs() != e;
            case AstExpr.Select ignored -> false; // May name a module, a class or a package.
            case AstExpr.Def d -> !d.isExport();
            case AstExpr.CallArg ignored -> true;
            case AstExpr.Return ignored -> true;
            case AstExpr.If ignored -> true;
            case AstExpr.Binary ignored -> true;
            case AstExpr.BoolOpExpr ignored -> true;
            case AstExpr.NullCoalesce ignored -> true;
            case AstExpr.Not ignored -> true;
            case AstExpr.Negate ignored ->
                    !(e instanceof AstExpr.IntLit || e instanceof AstExpr.LongLit);
            case AstExpr.Block b -> b.expressions().getLast() == e;
            case AstExpr.Is ignored -> true;
            case AstExpr.In ignored -> true;
            case AstExpr.Match ignored -> true;
            case null, default -> false;
        };
    }

    private static boolean isImport(AstNode node) {
        return node instanceof AstExpr.Ident i && i.name().equals("import");
    }

    /** Whether moving {@code node} into another function or loop could change what it means. */
    static boolean isContextual(AstNode node) {
        return contains(
                node,
                n ->
                        n instanceof AstExpr.Return
                                || n instanceof AstExpr.Break
                                || n instanceof AstExpr.Continue
                                || n instanceof AstExpr.Recurse
                                || n instanceof AstExpr.Super);
    }
}
