package org.babblelang.runtime.jvm;

import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;

/**
 * Immutable discrete range record backing {@code range of E} for Babble {@code enum} types ({@code
 * BIP056-D15}, {@code BIP031}). Mirrors {@link IntRange} and {@link CharRange} semantics 1:1 over
 * canonical 0-based enum ordinals.
 */
public record EnumRange<T>(
        List<T> values,
        int startOrdinal,
        int endOrdinal,
        boolean inclusive,
        int step,
        boolean descending)
        implements Range<T>, Iterable<T> {

    public EnumRange {
        Range.validateStep(step);
    }

    public static <T> EnumRange<T> of(
            List<T> values, int startOrdinal, int endOrdinal, boolean inclusive) {
        return new EnumRange<>(values, startOrdinal, endOrdinal, inclusive, 1, false);
    }

    public static <T> EnumRange<T> of(
            List<T> values, int startOrdinal, int endOrdinal, boolean inclusive, int step) {
        return new EnumRange<>(values, startOrdinal, endOrdinal, inclusive, step, false);
    }

    @Override
    public T start() {
        return values.get(startOrdinal);
    }

    @Override
    public T end() {
        return values.get(endOrdinal);
    }

    @Override
    public boolean isEmpty() {
        return inclusive ? startOrdinal > endOrdinal : startOrdinal >= endOrdinal;
    }

    public boolean containsOrdinal(int ord) {
        if (ord < startOrdinal) {
            return false;
        }
        if (inclusive ? ord > endOrdinal : ord >= endOrdinal) {
            return false;
        }
        if (step == 1) {
            return true;
        }
        return ((ord - startOrdinal) % step) == 0;
    }

    @Override
    public boolean contains(Object value) {
        if (value == null) {
            return false;
        }
        int ord;
        if (value instanceof Enum<?> e) {
            ord = e.ordinal();
        } else if (value instanceof BabbleEnumConstant c) {
            ord = c.ordinal();
        } else {
            return false;
        }
        if (ord < 0 || ord >= values.size() || values.get(ord) != value) {
            return false;
        }
        return containsOrdinal(ord);
    }

    public EnumRange<T> step(int k) {
        return new EnumRange<>(values, startOrdinal, endOrdinal, inclusive, k, descending);
    }

    public EnumRange<T> reversed() {
        return new EnumRange<>(values, startOrdinal, endOrdinal, inclusive, step, !descending);
    }

    @Override
    public Iterator<T> iterator() {
        if (isEmpty()) {
            return new Iterator<>() {
                @Override
                public boolean hasNext() {
                    return false;
                }

                @Override
                public T next() {
                    throw new NoSuchElementException();
                }
            };
        }
        int last = Range.lastIntElement(startOrdinal, endOrdinal, inclusive, step);
        int first = descending ? last : startOrdinal;
        int stop = descending ? startOrdinal : last;
        int delta = descending ? -step : step;
        return new Iterator<>() {
            private int current = first;
            private boolean hasNext = true;

            @Override
            public boolean hasNext() {
                return hasNext;
            }

            @Override
            public T next() {
                if (!hasNext) {
                    throw new NoSuchElementException();
                }
                int ord = current;
                if (ord == stop) {
                    hasNext = false;
                } else {
                    current = ord + delta;
                }
                return values.get(ord);
            }
        };
    }

    @Override
    public String toString() {
        String base = start() + (inclusive ? ".." : "..<") + end();
        if (step == 1 && !descending) {
            return base;
        }
        StringBuilder sb = new StringBuilder("(").append(base).append(')');
        if (step != 1) {
            sb.append(".step(").append(step).append(')');
        }
        if (descending) {
            sb.append(".reversed()");
        }
        return sb.toString();
    }

    /** {@link Range#hash}: the same hash as the WebAssembly runtime's. */
    @Override
    public int hashCode() {
        return Range.hash(start(), end(), inclusive, step, descending);
    }
}
