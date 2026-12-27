package org.babblelang.analysis.model;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/**
 * A structural product type {@code tuple of (T0, ..., Tn-1)} ({@code BIP059}, {@code BIP098-D2}).
 */
public record TupleType(List<TupleElem> elements) implements Type {
    public static final TupleType EMPTY = new TupleType(List.of());

    public TupleType {
        elements = normalizeElements(elements);
    }

    public static TupleType of(List<Type> elementTypes) {
        if (elementTypes == null || elementTypes.isEmpty()) {
            return EMPTY;
        }
        List<TupleElem> out = new ArrayList<>(elementTypes.size());
        for (Type t : elementTypes) {
            out.add(new TupleElem(t, Capability.CONST_SHARED, false));
        }
        return new TupleType(out);
    }

    public static TupleType of(Type... elementTypes) {
        return of(Arrays.asList(elementTypes));
    }

    private static List<TupleElem> normalizeElements(List<TupleElem> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        boolean needsFlatten = false;
        for (TupleElem e : raw) {
            if (e.spread() && e.type() instanceof TupleType) {
                needsFlatten = true;
                break;
            }
        }
        if (!needsFlatten) {
            return List.copyOf(raw);
        }
        List<TupleElem> flat = new ArrayList<>(raw.size());
        for (TupleElem e : raw) {
            if (e.spread() && e.type() instanceof TupleType inner) {
                flat.addAll(inner.elements());
            } else {
                flat.add(e);
            }
        }
        return List.copyOf(flat);
    }

    public boolean isConcrete() {
        for (TupleElem e : elements) {
            if (e.spread()) {
                return false;
            }
        }
        return true;
    }

    public int size() {
        return elements.size();
    }

    public int fixedPrefixCount() {
        int n = 0;
        while (n < elements.size() && !elements.get(n).spread()) {
            n++;
        }
        return n;
    }

    public int fixedSuffixCount() {
        int lastSpread = -1;
        for (int i = elements.size() - 1; i >= 0; i--) {
            if (elements.get(i).spread()) {
                lastSpread = i;
                break;
            }
        }
        return lastSpread < 0 ? 0 : elements.size() - 1 - lastSpread;
    }

    public int minArity() {
        int count = 0;
        for (TupleElem e : elements) {
            if (!e.spread()) {
                count++;
            }
        }
        return count;
    }

    public int spreadCount() {
        int count = 0;
        for (TupleElem e : elements) {
            if (e.spread()) {
                count++;
            }
        }
        return count;
    }

    public Type elementUnion() {
        if (elements.isEmpty()) {
            return Type.NOTHING;
        }
        List<Type> types = new ArrayList<>(elements.size());
        for (TupleElem e : elements) {
            if (e.spread() && e.type() instanceof TypeVar tv) {
                types.add(tv.effectiveBound());
            } else {
                types.add(e.type());
            }
        }
        return Type.union(types);
    }

    @Override
    public String toString() {
        return "tuple of ("
                + elements.stream().map(TupleElem::toString).collect(Collectors.joining(", "))
                + ")";
    }
}
