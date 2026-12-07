package org.babblelang.runtime.jvm;

import java.util.Arrays;
import java.util.Iterator;
import java.util.NoSuchElementException;

/**
 * First-class structural immutable tuple ({@code BIP059-D10}): single zero-monomorphization runtime
 * representation for {@code tuple of (T0, ..., Tn-1)}, backed by an erased {@code Object[]}.
 *
 * <p>Implements {@link Iterable} over its elements and lexicographic {@link Comparable}, with
 * structural {@link #equals}/{@link #hashCode} consistent with {@link Operators#equal} and {@link
 * Values#hash}, and constructor-style {@link #toString()} ({@code tuple()}, {@code tuple(42)},
 * {@code tuple(1, a)}, {@code BIP059-D9}).
 */
public final class Tuple implements Iterable<Object>, Comparable<Tuple> {
    public static final Tuple EMPTY = new Tuple(new Object[0]);

    private final Object[] elements;

    private Tuple(Object[] elements) {
        this.elements = elements;
    }

    /** Constructs a tuple copying {@code elements} (returns {@link #EMPTY} when empty). */
    public static Tuple of(Object... elements) {
        if (elements == null || elements.length == 0) {
            return EMPTY;
        }
        return new Tuple(elements.clone());
    }

    /** Internal fast constructor taking ownership of a freshly allocated array. */
    public static Tuple ofTrusted(Object[] elements) {
        if (elements == null || elements.length == 0) {
            return EMPTY;
        }
        return new Tuple(elements);
    }

    /** Packs {@code args[fromIndex..args.length)} into a tuple (used by {@code packRestIndex}). */
    public static Tuple fromSlice(Object[] args, int fromIndex) {
        if (args == null || fromIndex >= args.length) {
            return EMPTY;
        }
        if (fromIndex <= 0) {
            return new Tuple(args.clone());
        }
        return new Tuple(Arrays.copyOfRange(args, fromIndex, args.length));
    }

    /**
     * Constructs a tuple from positional parts where {@code spreads[i]} marks a {@link Tuple} to
     * splice inline ({@code tuple(a, ...rest, b)}).
     */
    public static Tuple ofParts(Object[] parts, boolean[] spreads) {
        if (parts == null || parts.length == 0) {
            return EMPTY;
        }
        int total = 0;
        for (int i = 0; i < parts.length; i++) {
            if (spreads != null && i < spreads.length && spreads[i]) {
                Tuple inner = requireTuple(parts[i]);
                total += inner.elements.length;
            } else {
                total++;
            }
        }
        if (total == 0) {
            return EMPTY;
        }
        Object[] out = new Object[total];
        int pos = 0;
        for (int i = 0; i < parts.length; i++) {
            if (spreads != null && i < spreads.length && spreads[i]) {
                Tuple inner = requireTuple(parts[i]);
                System.arraycopy(inner.elements, 0, out, pos, inner.elements.length);
                pos += inner.elements.length;
            } else {
                out[pos++] = parts[i];
            }
        }
        return new Tuple(out);
    }

    private static Tuple requireTuple(Object value) {
        if (value instanceof Tuple t) {
            return t;
        }
        throw new BabbleException("Type error: expected tuple, got " + Types.describe(value));
    }

    /** Number of elements in this tuple. */
    public int size() {
        return elements.length;
    }

    /** Element at {@code index}, throwing {@link IndexOutOfBoundsException} if out of range. */
    public Object get(int index) {
        if (index < 0 || index >= elements.length) {
            throw new IndexOutOfBoundsException(
                    "Index " + index + " out of bounds for length " + elements.length);
        }
        return elements[index];
    }

    /** Suffix tuple from {@code fromIndex} to {@link #size()} (for {@code ...def tail}). */
    public Tuple slice(int fromIndex) {
        if (fromIndex <= 0) {
            return this;
        }
        if (fromIndex >= elements.length) {
            return EMPTY;
        }
        return new Tuple(Arrays.copyOfRange(elements, fromIndex, elements.length));
    }

    /** Defensive copy of the element array. */
    public Object[] elementsCopy() {
        return elements.length == 0 ? new Object[0] : elements.clone();
    }

    /** Package-private zero-copy access for runtime internals (must never be mutated). */
    Object[] rawElements() {
        return elements;
    }

    /** Value-based identity for {@link Values#same(Object, Object)}. */
    boolean sameTuple(Tuple other) {
        if (this == other) {
            return true;
        }
        if (elements.length != other.elements.length) {
            return false;
        }
        for (int i = 0; i < elements.length; i++) {
            if (!Values.same(elements[i], other.elements[i])) {
                return false;
            }
        }
        return true;
    }

    @Override
    public Iterator<Object> iterator() {
        return new Iterator<>() {
            private int cursor;

            @Override
            public boolean hasNext() {
                return cursor < elements.length;
            }

            @Override
            public Object next() {
                if (cursor >= elements.length) {
                    throw new NoSuchElementException();
                }
                return elements[cursor++];
            }
        };
    }

    @Override
    public int compareTo(Tuple other) {
        if (other == null) {
            throw new BabbleException("Not comparable: tuple and null");
        }
        int min = Math.min(elements.length, other.elements.length);
        for (int i = 0; i < min; i++) {
            int cmp = Operators.compareValues(elements[i], other.elements[i]);
            if (cmp != 0) {
                return cmp;
            }
        }
        return Integer.compare(elements.length, other.elements.length);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof Tuple other) || elements.length != other.elements.length) {
            return false;
        }
        for (int i = 0; i < elements.length; i++) {
            if (!Operators.structuralEqual(elements[i], other.elements[i])) {
                return false;
            }
        }
        return true;
    }

    @Override
    public int hashCode() {
        int h = 1;
        for (Object e : elements) {
            h = 31 * h + Values.hash(e);
        }
        return h;
    }

    @Override
    public String toString() {
        if (elements.length == 0) {
            return "tuple()";
        }
        StringBuilder sb = new StringBuilder("tuple(");
        for (int i = 0; i < elements.length; i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(ErrorFormat.format(elements[i]));
        }
        return sb.append(')').toString();
    }
}
