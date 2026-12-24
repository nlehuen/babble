package org.babblelang.lsp;

import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.ScopeAnalysis;
import org.babblelang.analysis.TypeDisplay;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedFieldDecl;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.typed.TypedTreeWalk;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.common.SourceSpan;

/**
 * Extracts narrowest-span type, effect, and declaration metadata from a {@link TypedProgramTree}
 * for IDE hover queries ({@code BIP086-D5}).
 */
final class TypedTreeOffsetIndex {
    record HoverHit(String typeText, String effectText, String capabilityText, String detail) {}

    private record Entry(
            SourceSpan span,
            String typeText,
            String effectText,
            String capabilityText,
            String detail) {}

    private final List<Entry> entries = new ArrayList<>();

    private TypedTreeOffsetIndex() {}

    static TypedTreeOffsetIndex build(ScopeAnalysis analysis) {
        TypedTreeOffsetIndex index = new TypedTreeOffsetIndex();
        if (analysis == null || analysis.typedTree() == null) {
            return index;
        }
        TypedProgramTree tree = analysis.typedTree();
        for (BindingId bid : tree.topLevelDeclaredBindings()) {
            index.addBinding(tree.bindingInfo(bid));
        }
        for (TypedTypeDecl td : tree.types()) {
            if (td.span() != null && td.span().hasLocation()) {
                String kindStr = td.kind().name().toLowerCase(java.util.Locale.ROOT);
                index.entries.add(
                        new Entry(td.span(), td.name(), "", "", kindStr + " " + td.name()));
            }
            for (TypedFieldDecl f : td.fields()) {
                index.addBinding(tree.bindingInfo(f.binding()));
            }
            for (TypedFieldDecl sf : td.staticFields()) {
                index.addBinding(tree.bindingInfo(sf.binding()));
            }
        }
        for (TypedCallable c : tree.callables()) {
            String sigText = c.signature() != null ? TypeDisplay.display(c.signature()) : "";
            String effText =
                    c.signature() != null && c.signature().effects() != null
                            ? c.signature().effects().toString()
                            : "";
            if (c.span() != null && c.span().hasLocation() && !sigText.isEmpty()) {
                index.entries.add(new Entry(c.span(), sigText, effText, "", ""));
            }
            for (TypedParam p : c.params()) {
                index.addBinding(tree.bindingInfo(p.binding()));
            }
            for (BindingId bid : c.declaredFrameBindings()) {
                index.addBinding(tree.bindingInfo(bid));
            }
            if (c.body() != null) {
                index.walkExpr(c.body());
            }
        }
        for (TypedExpr stmt : tree.topLevelStatements()) {
            index.walkExpr(stmt);
        }
        return index;
    }

    private void addBinding(BindingInfo info) {
        if (info == null || info.span() == null || !info.span().hasLocation()) {
            return;
        }
        Type t = info.type() != null ? info.type() : info.declaredType();
        if (t == null) {
            return;
        }
        String typeStr = TypeDisplay.display(t);
        String eff = "";
        if (t instanceof Type.Function fn && fn.effects() != null) {
            eff = fn.effects().toString();
        }
        entries.add(new Entry(info.span(), typeStr, eff, info.isVar() ? "var" : "def", ""));
    }

    private void walkExpr(TypedExpr expr) {
        if (expr == null) {
            return;
        }
        SourceSpan sp = expr.span();
        Type t = expr.type();
        if (sp != null && sp.hasLocation() && t != null) {
            String typeStr = TypeDisplay.display(t);
            String eff = "";
            if (t instanceof Type.Function fn && fn.effects() != null) {
                eff = fn.effects().toString();
            }
            entries.add(new Entry(sp, typeStr, eff, "", ""));
        }
        TypedTreeWalk.forEachChild(expr, this::walkExpr);
    }

    /** Looks up the narrowest typed entry containing 1-based {@code (line, col)}. */
    HoverHit hoverAt(int line, int col) {
        Entry best = null;
        int bestScore = Integer.MAX_VALUE;
        for (Entry e : entries) {
            if (!contains(e.span(), line, col)) {
                continue;
            }
            int score = spanSize(e.span());
            if (score <= bestScore) {
                bestScore = score;
                best = e;
            }
        }
        if (best == null) {
            return null;
        }
        return new HoverHit(
                best.typeText(), best.effectText(), best.capabilityText(), best.detail());
    }

    private static boolean contains(SourceSpan sp, int line, int col) {
        if (!sp.hasLocation()) {
            return false;
        }
        int endLine = sp.endLine() > 0 ? sp.endLine() : sp.line();
        if (line < sp.line() || line > endLine) {
            return false;
        }
        if (sp.hasColumn()) {
            if (line == sp.line() && col < sp.column()) {
                return false;
            }
            int endCol = sp.endColumn() > 0 ? sp.endColumn() : sp.column() + 1;
            if (line == endLine && col > endCol) {
                return false;
            }
        }
        return true;
    }

    private static int spanSize(SourceSpan sp) {
        if (sp.hasOffsets()) {
            return Math.max(0, sp.stopIndex() - sp.startIndex());
        }
        int lines = Math.max(0, (sp.endLine() > 0 ? sp.endLine() : sp.line()) - sp.line());
        int cols =
                Math.max(1, (sp.endColumn() > 0 ? sp.endColumn() : sp.column() + 1) - sp.column());
        return lines * 1000 + cols;
    }
}
