package org.babblelang.lsp;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.ScopeAnalysis;
import org.babblelang.analysis.TypeDisplay;
import org.babblelang.analysis.model.Capability;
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
 * Extracts narrowest-span type, effect, {@code BIP053} capability, and Java-interop metadata from a
 * {@link TypedProgramTree} for IDE hover and completion queries, sorted for binary-search lookup
 * ({@code BIP086-D5}, {@code BIP086-I11}).
 */
final class TypedTreeOffsetIndex {
    record HoverHit(String typeText, String effectText, String capabilityText, String detail) {}

    record JavaTypeHit(Class<?> javaClass, boolean isStaticClass) {}

    private record Entry(
            SourceSpan span,
            int startLine,
            int startCol,
            int endLine,
            int endCol,
            int size,
            String bindingName,
            Type rawType,
            String typeText,
            String effectText,
            String capabilityText,
            String detail) {}

    private static final Comparator<Entry> ENTRY_ORDER =
            Comparator.comparingInt(Entry::startLine)
                    .thenComparingInt(Entry::startCol)
                    .thenComparingInt(Entry::size);

    private final List<Entry> entries = new ArrayList<>();
    private final List<Entry> multilineEntries = new ArrayList<>();

    private TypedTreeOffsetIndex() {}

    static TypedTreeOffsetIndex build(ScopeAnalysis analysis) {
        TypedTreeOffsetIndex index = new TypedTreeOffsetIndex();
        if (analysis == null || analysis.typedTree() == null) {
            return index;
        }
        TypedProgramTree tree = analysis.typedTree();
        Set<BindingId> seenBindings = new HashSet<>();
        Map<BindingId, Capability> bindingCaps = new HashMap<>();
        for (TypedTypeDecl td : tree.types()) {
            for (TypedFieldDecl f : td.fields()) {
                if (f.capability() != null) {
                    bindingCaps.put(f.binding(), f.capability());
                }
            }
            for (TypedFieldDecl sf : td.staticFields()) {
                if (sf.capability() != null) {
                    bindingCaps.put(sf.binding(), sf.capability());
                }
            }
        }
        for (TypedCallable c : tree.callables()) {
            for (TypedParam p : c.params()) {
                if (p.capability() != null) {
                    bindingCaps.put(p.binding(), p.capability());
                }
            }
        }
        for (BindingId bid : tree.topLevelDeclaredBindings()) {
            if (seenBindings.add(bid)) {
                index.addBinding(tree.bindingInfo(bid), bindingCaps.get(bid));
            }
        }
        for (TypedTypeDecl td : tree.types()) {
            if (td.span() != null && td.span().hasLocation()) {
                String kindStr = td.kind().name().toLowerCase(Locale.ROOT);
                index.addEntry(
                        td.span(), td.name(), null, td.name(), "", "", kindStr + " " + td.name());
            }
            for (TypedFieldDecl f : td.fields()) {
                if (seenBindings.add(f.binding())) {
                    index.addBinding(tree.bindingInfo(f.binding()), f.capability());
                }
            }
            for (TypedFieldDecl sf : td.staticFields()) {
                if (seenBindings.add(sf.binding())) {
                    index.addBinding(tree.bindingInfo(sf.binding()), sf.capability());
                }
            }
        }
        for (TypedCallable c : tree.callables()) {
            String sigText = c.signature() != null ? TypeDisplay.display(c.signature()) : "";
            String effText =
                    c.signature() != null && c.signature().effects() != null
                            ? c.signature().effects().toString()
                            : "";
            if (c.span() != null && c.span().hasLocation() && !sigText.isEmpty()) {
                index.addEntry(c.span(), null, c.signature(), sigText, effText, "", "");
            }
            for (TypedParam p : c.params()) {
                if (seenBindings.add(p.binding())) {
                    index.addBinding(tree.bindingInfo(p.binding()), p.capability());
                }
            }
            for (BindingId bid : c.declaredFrameBindings()) {
                if (seenBindings.add(bid)) {
                    index.addBinding(tree.bindingInfo(bid), bindingCaps.get(bid));
                }
            }
            if (c.body() != null) {
                index.walkExpr(c.body());
            }
        }
        for (TypedExpr stmt : tree.topLevelStatements()) {
            index.walkExpr(stmt);
        }
        index.entries.sort(ENTRY_ORDER);
        return index;
    }

    private void addEntry(
            SourceSpan sp,
            String bindingName,
            Type rawType,
            String typeText,
            String effectText,
            String capabilityText,
            String detail) {
        if (sp == null || !sp.hasLocation()) {
            return;
        }
        int sl = sp.line();
        int sc = sp.hasColumn() ? sp.column() : 1;
        int el = sp.endLine() > 0 ? sp.endLine() : sl;
        int ec =
                sp.hasColumn() ? (sp.endColumn() > 0 ? sp.endColumn() : sc + 1) : Integer.MAX_VALUE;
        Entry e =
                new Entry(
                        sp,
                        sl,
                        sc,
                        el,
                        ec,
                        spanSize(sp),
                        bindingName,
                        rawType,
                        typeText,
                        effectText,
                        capabilityText,
                        detail);
        if (el > sl) {
            multilineEntries.add(e);
        } else {
            entries.add(e);
        }
    }

    private void addBinding(BindingInfo info, Capability explicitCap) {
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
        String capText = formatCapability(explicitCap, info.isVar());
        String bName = info.id() != null ? info.id().name() : null;
        addEntry(info.span(), bName, t, typeStr, eff, capText, "");
    }

    private static String formatCapability(Capability cap, boolean isVar) {
        if (cap == null) {
            return isVar ? "var" : "def";
        }
        String mut = cap.isMut() ? "mut" : "const";
        String own =
                switch (cap.ownership()) {
                    case UNIQUE -> "unique";
                    case BORROWED -> "borrowed";
                    case SHARED -> "shared";
                };
        return mut + " " + own;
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
            addEntry(sp, null, t, typeStr, eff, "", "");
        }
        TypedTreeWalk.forEachChild(expr, this::walkExpr);
    }

    /**
     * Looks up the narrowest typed entry containing 1-based {@code (line, col)} via binary search.
     */
    HoverHit hoverAt(int line, int col) {
        Entry best = findBestEntry(line, col);
        if (best == null) {
            return null;
        }
        return new HoverHit(
                best.typeText(), best.effectText(), best.capabilityText(), best.detail());
    }

    /**
     * Looks up a Java interop receiver type at 1-based {@code (line, col)} (either an instance
     * {@link Type.JavaInstance} or class value {@link Type.JavaClassValue}).
     */
    JavaTypeHit javaTypeAt(int line, int col) {
        Entry best = findBestEntry(line, col);
        if (best == null || best.rawType() == null) {
            return null;
        }
        Type t = unwrapNullable(best.rawType());
        if (t instanceof Type.JavaInstance ji) {
            return new JavaTypeHit(ji.type(), false);
        }
        if (t instanceof Type.JavaClassValue jc) {
            return new JavaTypeHit(jc.type(), true);
        }
        return null;
    }

    /**
     * Looks up a Java interop type by identifier name in recorded entries (for receiver
     * completions).
     */
    JavaTypeHit javaTypeByBindingName(String name, int line, int col) {
        // First check narrowest entry just before the dot at (line, col - 1)
        JavaTypeHit direct = javaTypeAt(line, Math.max(1, col - 1));
        if (direct != null) {
            return direct;
        }
        if (name == null || name.isBlank()) {
            return null;
        }
        // Fallback: scan entries matching `name` on or before `line` with a Java type
        Entry best = null;
        for (Entry e : entries) {
            if (e.startLine() <= line && name.equals(e.bindingName()) && e.rawType() != null) {
                Type t = unwrapNullable(e.rawType());
                if (t instanceof Type.JavaInstance || t instanceof Type.JavaClassValue) {
                    if (best == null || e.startLine() >= best.startLine()) {
                        best = e;
                    }
                }
            }
        }
        if (best != null) {
            Type t = unwrapNullable(best.rawType());
            if (t instanceof Type.JavaInstance ji) {
                return new JavaTypeHit(ji.type(), false);
            }
            if (t instanceof Type.JavaClassValue jc) {
                return new JavaTypeHit(jc.type(), true);
            }
        }
        return null;
    }

    private static Type unwrapNullable(Type t) {
        if (t instanceof Type.Union u) {
            Type nonNull = null;
            for (Type m : u.members()) {
                if (m != Type.NULL) {
                    if (nonNull != null) {
                        return t;
                    }
                    nonNull = m;
                }
            }
            return nonNull != null ? nonNull : t;
        }
        return t;
    }

    private Entry findBestEntry(int line, int col) {
        Entry best = null;
        int bestScore = Integer.MAX_VALUE;
        // Binary search single-line entries for the range with startLine == line
        int lo = lowerBoundLine(line);
        for (int i = lo; i < entries.size(); i++) {
            Entry e = entries.get(i);
            if (e.startLine() > line || e.startCol() > col) {
                break;
            }
            if (col <= e.endCol() && isBetter(e, best, bestScore)) {
                bestScore = e.size();
                best = e;
            }
        }
        for (Entry e : multilineEntries) {
            if (contains(e, line, col) && isBetter(e, best, bestScore)) {
                bestScore = e.size();
                best = e;
            }
        }
        return best;
    }

    private static boolean isBetter(Entry candidate, Entry current, int currentSize) {
        if (current == null || candidate.size() < currentSize) {
            return true;
        }
        if (candidate.size() > currentSize) {
            return false;
        }
        boolean candHasCap =
                candidate.capabilityText() != null && !candidate.capabilityText().isEmpty();
        boolean currHasCap =
                current.capabilityText() != null && !current.capabilityText().isEmpty();
        if (candHasCap != currHasCap) {
            return candHasCap;
        }
        boolean candHasDetail = candidate.detail() != null && !candidate.detail().isEmpty();
        boolean currHasDetail = current.detail() != null && !current.detail().isEmpty();
        return candHasDetail && !currHasDetail;
    }

    private int lowerBoundLine(int line) {
        int lo = 0;
        int hi = entries.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (entries.get(mid).startLine() < line) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    private static boolean contains(Entry e, int line, int col) {
        if (line < e.startLine() || line > e.endLine()) {
            return false;
        }
        if (line == e.startLine() && col < e.startCol()) {
            return false;
        }
        return line != e.endLine() || col <= e.endCol();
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
