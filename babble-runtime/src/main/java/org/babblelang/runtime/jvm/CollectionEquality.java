package org.babblelang.runtime.jvm;

import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Equality and hash of the instances of a Babble class that implements {@link List}, {@link Set},
 * {@link Map} or {@link Map.Entry}: by contents, as the contracts of these interfaces require, so
 * that {@code a == b} and {@code b == a} agree whichever side is the user's class, in every
 * execution mode.
 */
public final class CollectionEquality {
    private CollectionEquality() {}

    /** Whether instances implementing {@code type} are compared by contents. */
    public static boolean isByContents(Class<?> type) {
        return List.class.isAssignableFrom(type)
                || Set.class.isAssignableFrom(type)
                || Map.class.isAssignableFrom(type)
                || Map.Entry.class.isAssignableFrom(type);
    }

    /** Whether a class implementing {@code interfaces} is compared by contents. */
    public static boolean isByContents(Iterable<Class<?>> interfaces) {
        for (Class<?> type : interfaces) {
            if (isByContents(type)) {
                return true;
            }
        }
        return false;
    }

    /** {@code self.equals(other)}, where the class of {@code self} is compared by contents. */
    public static boolean equal(Object self, Object other) {
        if (self == other) {
            return true;
        }
        Object a = view(self);
        Object b = view(other);
        if (a instanceof List<?> la) {
            return b instanceof List<?> lb && equalLists(la, lb);
        }
        if (a instanceof Set<?> sa) {
            return b instanceof Set<?> sb && sa.size() == sb.size() && containsEach(sb, sa);
        }
        if (a instanceof Map<?, ?> ma) {
            return b instanceof Map<?, ?> mb && ma.size() == mb.size() && containsEntries(mb, ma);
        }
        return a instanceof Map.Entry<?, ?> ea
                && b instanceof Map.Entry<?, ?> eb
                && equalElements(ea.getKey(), eb.getKey())
                && equalElements(ea.getValue(), eb.getValue());
    }

    /** {@code self.hashCode()}, where the class of {@code self} is compared by contents. */
    public static int hash(Object self) {
        Object a = view(self);
        int hash = 0;
        if (a instanceof List<?> list) {
            hash = 1;
            for (Object element : list) {
                hash = 31 * hash + Objects.hashCode(view(element));
            }
        } else if (a instanceof Set<?> set) {
            for (Object element : set) {
                hash += Objects.hashCode(view(element));
            }
        } else if (a instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                hash += hashEntry(entry);
            }
        } else if (a instanceof Map.Entry<?, ?> entry) {
            hash = hashEntry(entry);
        }
        return hash;
    }

    /** {@code self.toString()}, where the class of {@code self} is compared by contents. */
    public static String format(Object self) {
        Object a = view(self);
        if (a instanceof List<?> || a instanceof Set<?>) {
            Iterable<?> items = (Iterable<?>) a;
            StringBuilder sb = new StringBuilder("[");
            boolean first = true;
            for (Object elem : items) {
                if (!first) {
                    sb.append(", ");
                }
                first = false;
                sb.append(isSelf(self, a, elem) ? "(this Collection)" : formatElement(elem));
            }
            return sb.append(']').toString();
        }
        if (a instanceof Map<?, ?> map) {
            StringBuilder sb = new StringBuilder("{");
            boolean first = true;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!first) {
                    sb.append(", ");
                }
                first = false;
                Object k = entry.getKey();
                Object v = entry.getValue();
                sb.append(isSelf(self, a, k) ? "(this Map)" : formatElement(k))
                        .append('=')
                        .append(isSelf(self, a, v) ? "(this Map)" : formatElement(v));
            }
            return sb.append('}').toString();
        }
        if (a instanceof Map.Entry<?, ?> entry) {
            return formatElement(entry.getKey()) + "=" + formatElement(entry.getValue());
        }
        return String.valueOf(self);
    }

    private static boolean isSelf(Object self, Object viewedSelf, Object candidate) {
        if (candidate == self || candidate == viewedSelf) {
            return true;
        }
        return candidate instanceof FaceProxy fp && fp.instance() == self;
    }

    private static String formatElement(Object value) {
        return ErrorFormat.format(Values.fromJava(value));
    }

    /** What Java sees of {@code value}: an instance may need a proxy to implement interfaces. */
    public static Object view(Object value) {
        Object u = Values.unwrap(value);
        return BabbleObjects.isInstance(u) ? Faces.face(u) : u;
    }

    private static boolean equalLists(List<?> a, List<?> b) {
        Iterator<?> ia = a.iterator();
        Iterator<?> ib = b.iterator();
        while (ia.hasNext() && ib.hasNext()) {
            if (!equalElements(ia.next(), ib.next())) {
                return false;
            }
        }
        return !ia.hasNext() && !ib.hasNext();
    }

    private static boolean containsEach(Set<?> set, Set<?> elements) {
        try {
            for (Object element : elements) {
                if (!set.contains(view(element))) {
                    return false;
                }
            }
            return true;
        } catch (ClassCastException | NullPointerException e) {
            // As java.util.AbstractSet.equals: a sorted set cannot look up such an element.
            return false;
        }
    }

    private static boolean containsEntries(Map<?, ?> map, Map<?, ?> entries) {
        try {
            for (Map.Entry<?, ?> entry : entries.entrySet()) {
                Object key = view(entry.getKey());
                Object value = entry.getValue();
                if (!equalElements(value, map.get(key))
                        || (value == null && !map.containsKey(key))) {
                    return false;
                }
            }
            return true;
        } catch (ClassCastException | NullPointerException e) {
            // As java.util.AbstractMap.equals.
            return false;
        }
    }

    private static boolean equalElements(Object a, Object b) {
        return Objects.equals(view(a), view(b));
    }

    private static int hashEntry(Map.Entry<?, ?> entry) {
        return Objects.hashCode(view(entry.getKey())) ^ Objects.hashCode(view(entry.getValue()));
    }
}
