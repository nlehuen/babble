package org.babblelang.lsp;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.babblelang.analysis.ScopeAnalysis;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.JavaInstanceType;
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
import org.babblelang.analysis.types.TypeDisplay;
import org.babblelang.common.SourceSpan;
import org.babblelang.parser.TokenKind;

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
            Type rawType,
            String typeText,
            String effectText,
            String capabilityText,
            String detail,
            String declaredName) {}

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
                        td.span(), null, td.name(), "", "", kindStr + " " + td.name(), td.name());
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
                index.addEntry(c.span(), c.signature(), sigText, effText, "", "", null);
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
            Type rawType,
            String typeText,
            String effectText,
            String capabilityText,
            String detail,
            String declaredName) {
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
                        rawType,
                        typeText,
                        effectText,
                        capabilityText,
                        detail,
                        declaredName);
        if (el > sl) {
            multilineEntries.add(e);
        } else {
            entries.add(e);
        }
    }

    private void addBinding(BindingInfo info, Capability explicitCap) {
        if (info == null
                || info.span() == null
                || !info.span().hasLocation()
                || info.id().name().startsWith("$")) {
            return;
        }
        Type t = info.type() != null ? info.type() : info.declaredType();
        if (t == null) {
            return;
        }
        String typeStr = TypeDisplay.display(t);
        String eff = "";
        if (t instanceof FunctionType fn && fn.effects() != null) {
            eff = fn.effects().toString();
        }
        String capText = formatCapability(explicitCap, info.isVar());
        addEntry(info.span(), t, typeStr, eff, capText, "", info.id().name());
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
        String declaredName = null;
        String capText = "";
        if (expr instanceof TypedExpr.LocalDecl decl) {
            declaredName = decl.name();
            t = decl.declaredType() != null ? decl.declaredType() : t;
            capText = formatCapability(decl.declaredCapability(), decl.isVar());
        } else if (expr instanceof TypedExpr.For loop) {
            declaredName = loop.varName();
            t = loop.varType() != null ? loop.varType() : loop.elemType();
        }
        if (sp != null && sp.hasLocation() && t != null) {
            String typeStr = TypeDisplay.display(t);
            String eff = "";
            if (t instanceof FunctionType fn && fn.effects() != null) {
                eff = fn.effects().toString();
            }
            addEntry(sp, t, typeStr, eff, capText, "", declaredName);
        }
        TypedTreeWalk.forEachChild(expr, this::walkExpr);
    }

    /**
     * What is known about the word at 1-based {@code (line, col)} of {@code text}, the source this
     * index was built from, or {@code null}. The narrowest entry around the word may be about
     * something larger, such as the call that it labels an argument of ({@code BIP086-I17}).
     */
    HoverHit hoverAt(String text, int line, int col) {
        int offset = 0;
        for (int l = 1; l < line; l++) {
            offset = text.indexOf('\n', offset) + 1;
        }
        offset = Math.min(offset + col - 1, text.length());
        int start = offset;
        while (start > 0 && Character.isJavaIdentifierPart(text.charAt(start - 1))) {
            start--;
        }
        int end = offset;
        while (end < text.length() && Character.isJavaIdentifierPart(text.charAt(end))) {
            end++;
        }
        String word = text.substring(start, end);
        if (word.isEmpty()) {
            return null;
        }
        boolean isMember = start > 0 && text.charAt(start - 1) == '.';
        boolean isCalled =
                text.startsWith("(", end)
                        && (isMember || TokenKind.lookupKeyword(word) == TokenKind.ID);
        int wordStart = start;
        int wordEnd = end;
        // The end columns of the entries are inclusive, but a cursor can be right after its word.
        Entry best =
                findBestEntry(
                        line,
                        col - (offset - start),
                        e -> {
                            int from = e.span().startIndex();
                            int to = e.span().stopIndex() + 1;
                            if (from == wordStart && to == wordEnd) {
                                return true;
                            }
                            if (word.equals(e.declaredName())) {
                                return indexOfWord(text, word, from) == wordStart;
                            }
                            return (isMember && to == wordEnd)
                                    || (isCalled && (isMember || from == wordStart));
                        });
        if (best == null) {
            return null;
        }
        return new HoverHit(
                best.typeText(), best.effectText(), best.capabilityText(), best.detail());
    }

    private static int indexOfWord(String text, String word, int from) {
        int at = text.indexOf(word, from);
        while (at >= 0) {
            int end = at + word.length();
            if ((at == 0 || !Character.isJavaIdentifierPart(text.charAt(at - 1)))
                    && (end == text.length()
                            || !Character.isJavaIdentifierPart(text.charAt(end)))) {
                return at;
            }
            at = text.indexOf(word, end);
        }
        return -1;
    }

    /** The Java type of the smallest expression whose last character is at {@code stopIndex}. */
    JavaTypeHit javaTypeEndingAt(int stopIndex) {
        return bestJavaType(
                e -> e.span().stopIndex() == stopIndex, Comparator.comparingInt(e -> -e.size()));
    }

    /**
     * The Java type of the last expression on or before {@code line} that reads {@code receiver} in
     * {@code text}, the source this index was built from.
     */
    JavaTypeHit javaTypeOfText(String text, String receiver, int line) {
        return bestJavaType(
                e -> {
                    int start = e.span().startIndex();
                    return e.startLine() <= line
                            && e.span().stopIndex() + 1 - start == receiver.length()
                            && text.startsWith(receiver, start);
                },
                Comparator.comparingInt(Entry::startLine));
    }

    private JavaTypeHit bestJavaType(Predicate<Entry> matches, Comparator<Entry> order) {
        return Stream.concat(entries.stream(), multilineEntries.stream())
                .filter(e -> javaType(e) != null && matches.test(e))
                .max(order)
                .map(TypedTreeOffsetIndex::javaType)
                .orElse(null);
    }

    private static JavaTypeHit javaType(Entry e) {
        if (e.rawType() == null) {
            return null;
        }
        return switch (unwrapNullable(e.rawType())) {
            case JavaInstanceType instance -> new JavaTypeHit(instance.type(), false);
            case Type.JavaClassValue value -> new JavaTypeHit(value.type(), true);
            default -> null;
        };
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

    private Entry findBestEntry(int line, int col, Predicate<Entry> matches) {
        Entry best = null;
        int bestScore = Integer.MAX_VALUE;
        // Binary search single-line entries for the range with startLine == line
        int lo = lowerBoundLine(line);
        for (int i = lo; i < entries.size(); i++) {
            Entry e = entries.get(i);
            if (e.startLine() > line || e.startCol() > col) {
                break;
            }
            if (col <= e.endCol() && isBetter(e, best, bestScore) && matches.test(e)) {
                bestScore = e.size();
                best = e;
            }
        }
        for (Entry e : multilineEntries) {
            if (contains(e, line, col) && isBetter(e, best, bestScore) && matches.test(e)) {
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
