package org.babblelang.runtime.jvm;

import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.ListIterator;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;

/**
 * Runtime implementations of Java-only {@link java.util.Collection}, {@link List}, {@link
 * SortedSet}, {@link Map}, {@link SortedMap}, and {@link Map.Entry} methods for Babble classes
 * implementing the open collection interfaces ({@code BIP106-D2}, {@code BIP106-D4}).
 *
 * <p>Shared identically between compiled JVM bridges ({@code OpenCollectionBridgeGen}) and
 * interpreted proxy faces ({@link Faces}).
 */
public final class OpenCollectionBridges {
    public static final int MASK_LIST = 1;
    public static final int MASK_SET = 1 << 1;
    public static final int MASK_SORTEDSET = 1 << 2;
    public static final int MASK_MAP = 1 << 3;
    public static final int MASK_SORTEDMAP = 1 << 4;
    public static final int MASK_ENTRY = 1 << 5;

    /** Sentinel returned by {@link #tryInvokeFace} when no synthesized bridge applies. */
    static final Object NOT_HANDLED = new Object();

    private OpenCollectionBridges() {}

    public static UnsupportedOperationException unsupported() {
        return new UnsupportedOperationException();
    }

    public static Object[] toArray(Collection<?> self) {
        List<Object> items = new ArrayList<>(Math.max(0, self.size()));
        for (Object e : self) {
            items.add(Faces.toJava(e, Object.class));
        }
        return items.toArray();
    }

    @SuppressWarnings("unchecked")
    public static <T> T[] toArrayTyped(Collection<?> self, T[] target) {
        Objects.requireNonNull(target);
        List<Object> items = new ArrayList<>(Math.max(0, self.size()));
        Class<?> comp = target.getClass().getComponentType();
        for (Object e : self) {
            items.add(Faces.toJava(e, comp));
        }
        int size = items.size();
        T[] out = target.length >= size ? target : (T[]) Array.newInstance(comp, size);
        for (int i = 0; i < size; i++) {
            out[i] = (T) items.get(i);
        }
        if (out.length > size) {
            out[size] = null;
        }
        return out;
    }

    public static boolean containsAll(Collection<?> self, Collection<?> other) {
        Objects.requireNonNull(other);
        for (Object e : other) {
            if (!self.contains(e)) {
                return false;
            }
        }
        return true;
    }

    @SuppressWarnings("unchecked")
    public static boolean listAdd(List<?> self, Object element) {
        ((List<Object>) self).add(self.size(), element);
        return true;
    }

    @SuppressWarnings("unchecked")
    public static boolean listAddAll(List<?> self, Collection<?> other) {
        Object[] snap = other.toArray();
        if (snap.length == 0) {
            return false;
        }
        List<Object> list = (List<Object>) self;
        for (Object e : snap) {
            list.add(list.size(), e);
        }
        return true;
    }

    @SuppressWarnings("unchecked")
    public static boolean listAddAllAt(List<?> self, int index, Collection<?> other) {
        Object[] snap = other.toArray();
        if (snap.length == 0) {
            if (index < 0 || index > self.size()) {
                throw new IndexOutOfBoundsException("Index: " + index);
            }
            return false;
        }
        List<Object> list = (List<Object>) self;
        int cur = index;
        for (Object e : snap) {
            list.add(cur++, e);
        }
        return true;
    }

    public static boolean listRemoveAll(List<?> self, Collection<?> other) {
        Objects.requireNonNull(other);
        boolean modified = false;
        for (int i = self.size() - 1; i >= 0; i--) {
            if (other.contains(self.get(i))) {
                self.remove(i);
                modified = true;
            }
        }
        return modified;
    }

    public static boolean listRetainAll(List<?> self, Collection<?> other) {
        Objects.requireNonNull(other);
        boolean modified = false;
        for (int i = self.size() - 1; i >= 0; i--) {
            if (!other.contains(self.get(i))) {
                self.remove(i);
                modified = true;
            }
        }
        return modified;
    }

    public static boolean setRemoveAll(Collection<?> self, Collection<?> other) {
        Objects.requireNonNull(other);
        List<Object> toRemove = new ArrayList<>();
        for (Object e : self) {
            if (other.contains(e)) {
                toRemove.add(e);
            }
        }
        boolean modified = false;
        for (Object e : toRemove) {
            if (self.remove(e)) {
                modified = true;
            }
        }
        return modified;
    }

    public static boolean setRetainAll(Collection<?> self, Collection<?> other) {
        Objects.requireNonNull(other);
        List<Object> toRemove = new ArrayList<>();
        for (Object e : self) {
            if (!other.contains(e)) {
                toRemove.add(e);
            }
        }
        boolean modified = false;
        for (Object e : toRemove) {
            if (self.remove(e)) {
                modified = true;
            }
        }
        return modified;
    }

    public static ListIterator<Object> listIterator(List<?> self) {
        return listIteratorAt(self, 0, false);
    }

    public static ListIterator<Object> listIteratorReadOnly(List<?> self) {
        return listIteratorAt(self, 0, true);
    }

    public static ListIterator<Object> listIteratorAt(List<?> self, int index) {
        return listIteratorAt(self, index, false);
    }

    public static ListIterator<Object> listIteratorAtReadOnly(List<?> self, int index) {
        return listIteratorAt(self, index, true);
    }

    @SuppressWarnings("unchecked")
    private static ListIterator<Object> listIteratorAt(
            List<?> rawSelf, int index, boolean readOnly) {
        int initialSize = rawSelf.size();
        if (index < 0 || index > initialSize) {
            throw new IndexOutOfBoundsException("Index: " + index + ", Size: " + initialSize);
        }
        List<Object> self = (List<Object>) rawSelf;
        return new ListIterator<>() {
            private int cursor = index;
            private int lastRet = -1;

            @Override
            public boolean hasNext() {
                return cursor < self.size();
            }

            @Override
            public Object next() {
                if (cursor >= self.size()) {
                    throw new NoSuchElementException();
                }
                int i = cursor;
                Object val = self.get(i);
                cursor = i + 1;
                lastRet = i;
                return val;
            }

            @Override
            public boolean hasPrevious() {
                return cursor > 0;
            }

            @Override
            public Object previous() {
                int i = cursor - 1;
                if (i < 0) {
                    throw new NoSuchElementException();
                }
                Object val = self.get(i);
                cursor = i;
                lastRet = i;
                return val;
            }

            @Override
            public int nextIndex() {
                return cursor;
            }

            @Override
            public int previousIndex() {
                return cursor - 1;
            }

            @Override
            public void remove() {
                if (readOnly) {
                    throw new UnsupportedOperationException();
                }
                if (lastRet < 0) {
                    throw new IllegalStateException();
                }
                self.remove(lastRet);
                if (lastRet < cursor) {
                    cursor--;
                }
                lastRet = -1;
            }

            @Override
            public void set(Object e) {
                if (readOnly) {
                    throw new UnsupportedOperationException();
                }
                if (lastRet < 0) {
                    throw new IllegalStateException();
                }
                self.set(lastRet, e);
            }

            @Override
            public void add(Object e) {
                if (readOnly) {
                    throw new UnsupportedOperationException();
                }
                int i = cursor;
                self.add(i, e);
                cursor = i + 1;
                lastRet = -1;
            }
        };
    }

    public static SortedSet<Object> subSet(
            SortedSet<?> self, Object from, Object to, boolean readOnly) {
        if (compareSorted(self.comparator(), from, to) > 0) {
            throw new IllegalArgumentException("fromKey > toKey");
        }
        return new RangeSortedSetView(self, true, from, true, to, readOnly);
    }

    public static SortedSet<Object> headSet(SortedSet<?> self, Object to, boolean readOnly) {
        var _ = compareSorted(self.comparator(), to, to);
        return new RangeSortedSetView(self, false, null, true, to, readOnly);
    }

    public static SortedSet<Object> tailSet(SortedSet<?> self, Object from, boolean readOnly) {
        var _ = compareSorted(self.comparator(), from, from);
        return new RangeSortedSetView(self, true, from, false, null, readOnly);
    }

    public static SortedMap<Object, Object> subMap(
            SortedMap<?, ?> self, Object from, Object to, boolean readOnly) {
        if (compareSorted(self.comparator(), from, to) > 0) {
            throw new IllegalArgumentException("fromKey > toKey");
        }
        return new RangeSortedMapView(self, true, from, true, to, readOnly);
    }

    public static SortedMap<Object, Object> headMap(
            SortedMap<?, ?> self, Object to, boolean readOnly) {
        var _ = compareSorted(self.comparator(), to, to);
        return new RangeSortedMapView(self, false, null, true, to, readOnly);
    }

    public static SortedMap<Object, Object> tailMap(
            SortedMap<?, ?> self, Object from, boolean readOnly) {
        var _ = compareSorted(self.comparator(), from, from);
        return new RangeSortedMapView(self, true, from, false, null, readOnly);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    static int compareSorted(Comparator<?> cmp, Object a, Object b) {
        if (cmp != null) {
            return ((Comparator<Object>) cmp).compare(a, b);
        }
        Object ca = Faces.face(a);
        Object cb = Faces.face(b);
        return ((Comparable) ca).compareTo(cb);
    }

    /**
     * Checks whether {@code method} on an interpreted {@link Faces} proxy should be handled by
     * open-collection read-only guards or Java-only collection bridges. Returns {@link
     * #NOT_HANDLED} when normal Babble member dispatch applies.
     */
    static Object tryInvokeFace(Object proxy, Object instance, Method method, Object[] args) {
        BabbleClass cls = BabbleObjects.babbleClass(instance);
        if (cls == null) {
            return NOT_HANDLED;
        }
        int openMask = cls.openCollectionMask();
        if (openMask == 0) {
            return NOT_HANDLED;
        }
        int roMask = cls.readOnlyOpenMask();
        String name = method.getName();
        int arity = method.getParameterCount();

        if (isBlockedReadOnlyMutator(roMask, name, arity)) {
            throw new UnsupportedOperationException();
        }

        // If the user class explicitly defined a non-default own method accepting this Java call,
        // let Faces invoke the user's method directly.
        if (hasCompatibleOwnMethod(cls, instance, method)) {
            return NOT_HANDLED;
        }

        if ((openMask & (MASK_LIST | MASK_SET | MASK_SORTEDSET)) != 0) {
            Collection<?> col = (Collection<?>) proxy;
            if ("toArray".equals(name)) {
                return arity == 0 ? toArray(col) : toArrayTyped(col, (Object[]) args[0]);
            }
            if ("containsAll".equals(name)) {
                return containsAll(col, (Collection<?>) args[0]);
            }
            if ((openMask & MASK_LIST) != 0) {
                List<?> list = (List<?>) proxy;
                boolean ro = (roMask & MASK_LIST) != 0;
                switch (name) {
                    case "addAll" -> {
                        return arity == 1
                                ? listAddAll(list, (Collection<?>) args[0])
                                : listAddAllAt(list, (Integer) args[0], (Collection<?>) args[1]);
                    }
                    case "removeAll" -> {
                        return listRemoveAll(list, (Collection<?>) args[0]);
                    }
                    case "retainAll" -> {
                        return listRetainAll(list, (Collection<?>) args[0]);
                    }
                    case "listIterator" -> {
                        return listIteratorAt(list, arity == 0 ? 0 : (Integer) args[0], ro);
                    }
                    default -> {}
                }
            } else if ("removeAll".equals(name)) {
                return setRemoveAll(col, (Collection<?>) args[0]);
            } else if ("retainAll".equals(name)) {
                return setRetainAll(col, (Collection<?>) args[0]);
            }
        }
        if ((openMask & MASK_SORTEDSET) != 0) {
            SortedSet<?> ss = (SortedSet<?>) proxy;
            boolean ro = (roMask & (MASK_SET | MASK_SORTEDSET)) != 0;
            switch (name) {
                case "subSet" -> {
                    return subSet(ss, args[0], args[1], ro);
                }
                case "headSet" -> {
                    return headSet(ss, args[0], ro);
                }
                case "tailSet" -> {
                    return tailSet(ss, args[0], ro);
                }
                default -> {}
            }
        }
        if ((openMask & MASK_SORTEDMAP) != 0) {
            SortedMap<?, ?> sm = (SortedMap<?, ?>) proxy;
            boolean ro = (roMask & (MASK_MAP | MASK_SORTEDMAP)) != 0;
            switch (name) {
                case "subMap" -> {
                    return subMap(sm, args[0], args[1], ro);
                }
                case "headMap" -> {
                    return headMap(sm, args[0], ro);
                }
                case "tailMap" -> {
                    return tailMap(sm, args[0], ro);
                }
                default -> {}
            }
        }
        return NOT_HANDLED;
    }

    private static boolean hasCompatibleOwnMethod(BabbleClass cls, Object instance, Method method) {
        int ownIdx = cls.shape().memberIndex(method.getName());
        if (ownIdx < 0 || !cls.shape().isMethod(ownIdx)) {
            return false;
        }
        Object member = BabbleObjects.methodOrOverload(instance, method.getName());
        if (member instanceof OverloadSet ov) {
            return ov.selectForJavaMethod(method) != null;
        }
        if (member instanceof BabbleFunction fn) {
            int arity = method.getParameterCount();
            if (arity < fn.minArity() || (fn.restIndex() < 0 && arity > fn.maxArity())) {
                return false;
            }
            return !method.isDefault() || fn.acceptsJavaDefaultOverload(method.getParameterTypes());
        }
        return false;
    }

    public static boolean isBlockedReadOnlyMutator(int roMask, String name, int arity) {
        if ((roMask & MASK_LIST) != 0) {
            switch (name) {
                case "set",
                        "add",
                        "remove",
                        "removeAt",
                        "addAll",
                        "removeAll",
                        "retainAll",
                        "clear",
                        "replaceAll",
                        "sort",
                        "removeIf",
                        "addFirst",
                        "addLast",
                        "removeFirst",
                        "removeLast" -> {
                    return true;
                }
                default -> {}
            }
        }
        if ((roMask & (MASK_SET | MASK_SORTEDSET)) != 0) {
            switch (name) {
                case "add", "remove", "addAll", "removeAll", "retainAll", "clear", "removeIf" -> {
                    return true;
                }
                default -> {}
            }
        }
        if ((roMask & (MASK_MAP | MASK_SORTEDMAP)) != 0) {
            switch (name) {
                case "put",
                        "remove",
                        "putAll",
                        "clear",
                        "putIfAbsent",
                        "replace",
                        "replaceAll",
                        "compute",
                        "computeIfAbsent",
                        "computeIfPresent",
                        "merge" -> {
                    return true;
                }
                default -> {}
            }
        }
        if ((roMask & MASK_ENTRY) != 0 && "setValue".equals(name) && arity == 1) {
            return true;
        }
        return false;
    }

    static boolean inSortedRange(
            Comparator<?> cmp, Object key, boolean hasFrom, Object from, boolean hasTo, Object to) {
        return (!hasFrom || compareSorted(cmp, key, from) >= 0)
                && (!hasTo || compareSorted(cmp, key, to) < 0);
    }

    static void checkNestedSubRange(
            Comparator<?> cmp,
            Object fromKey,
            Object toKey,
            boolean hasFrom,
            Object from,
            boolean hasTo,
            Object to) {
        if (compareSorted(cmp, fromKey, toKey) > 0
                || !inSortedRange(cmp, fromKey, hasFrom, from, hasTo, to)
                || (hasTo && compareSorted(cmp, toKey, to) > 0)) {
            throw new IllegalArgumentException("range out of bounds");
        }
    }

    static void checkNestedHeadBound(
            Comparator<?> cmp,
            Object toKey,
            boolean hasFrom,
            Object from,
            boolean hasTo,
            Object to) {
        if ((hasFrom && compareSorted(cmp, toKey, from) < 0)
                || (hasTo && compareSorted(cmp, toKey, to) > 0)) {
            throw new IllegalArgumentException("toKey out of range");
        }
    }

    static void checkNestedTailBound(
            Comparator<?> cmp,
            Object fromKey,
            boolean hasFrom,
            Object from,
            boolean hasTo,
            Object to) {
        if (!inSortedRange(cmp, fromKey, hasFrom, from, hasTo, to)) {
            throw new IllegalArgumentException("fromKey out of range");
        }
    }

    private static final class RangeSortedSetView extends AbstractSet<Object>
            implements SortedSet<Object> {
        private final SortedSet<Object> backing;
        private final boolean hasFrom;
        private final Object from;
        private final boolean hasTo;
        private final Object to;
        private final boolean readOnly;

        @SuppressWarnings("unchecked")
        RangeSortedSetView(
                SortedSet<?> backing,
                boolean hasFrom,
                Object from,
                boolean hasTo,
                Object to,
                boolean readOnly) {
            this.backing = (SortedSet<Object>) backing;
            this.hasFrom = hasFrom;
            this.from = from;
            this.hasTo = hasTo;
            this.to = to;
            this.readOnly = readOnly;
        }

        private boolean inRange(Object e) {
            return inSortedRange(backing.comparator(), e, hasFrom, from, hasTo, to);
        }

        @Override
        public Comparator<? super Object> comparator() {
            return backing.comparator();
        }

        @Override
        public Iterator<Object> iterator() {
            List<Object> items = new ArrayList<>();
            for (Object e : backing) {
                if (inRange(e)) {
                    items.add(e);
                }
            }
            Iterator<Object> it = items.iterator();
            return new Iterator<>() {
                private Object current;
                private boolean canRemove;

                @Override
                public boolean hasNext() {
                    return it.hasNext();
                }

                @Override
                public Object next() {
                    current = it.next();
                    canRemove = true;
                    return current;
                }

                @Override
                public void remove() {
                    if (readOnly) {
                        throw new UnsupportedOperationException();
                    }
                    if (!canRemove) {
                        throw new IllegalStateException();
                    }
                    canRemove = false;
                    var _ = backing.remove(current);
                }
            };
        }

        @Override
        public int size() {
            int n = 0;
            for (Object e : backing) {
                if (inRange(e)) {
                    n++;
                }
            }
            return n;
        }

        @Override
        public boolean contains(Object o) {
            try {
                return inRange(o) && backing.contains(o);
            } catch (ClassCastException | NullPointerException e) {
                return false;
            }
        }

        @Override
        public boolean add(Object e) {
            if (readOnly) {
                throw new UnsupportedOperationException();
            }
            if (!inRange(e)) {
                throw new IllegalArgumentException("key out of range");
            }
            return backing.add(e);
        }

        @Override
        public boolean remove(Object o) {
            if (readOnly) {
                throw new UnsupportedOperationException();
            }
            try {
                return inRange(o) && backing.remove(o);
            } catch (ClassCastException | NullPointerException e) {
                return false;
            }
        }

        @Override
        public Object first() {
            Iterator<Object> it = iterator();
            if (!it.hasNext()) {
                throw new NoSuchElementException();
            }
            return it.next();
        }

        @Override
        public Object last() {
            Iterator<Object> it = iterator();
            if (!it.hasNext()) {
                throw new NoSuchElementException();
            }
            Object cur = it.next();
            while (it.hasNext()) {
                cur = it.next();
            }
            return cur;
        }

        @Override
        public SortedSet<Object> subSet(Object fromElement, Object toElement) {
            checkNestedSubRange(comparator(), fromElement, toElement, hasFrom, from, hasTo, to);
            return new RangeSortedSetView(backing, true, fromElement, true, toElement, readOnly);
        }

        @Override
        public SortedSet<Object> headSet(Object toElement) {
            checkNestedHeadBound(comparator(), toElement, hasFrom, from, hasTo, to);
            return new RangeSortedSetView(backing, hasFrom, from, true, toElement, readOnly);
        }

        @Override
        public SortedSet<Object> tailSet(Object fromElement) {
            checkNestedTailBound(comparator(), fromElement, hasFrom, from, hasTo, to);
            return new RangeSortedSetView(backing, true, fromElement, hasTo, to, readOnly);
        }
    }

    private static final class RangeSortedMapView extends AbstractMap<Object, Object>
            implements SortedMap<Object, Object> {
        private final SortedMap<Object, Object> backing;
        private final boolean hasFrom;
        private final Object from;
        private final boolean hasTo;
        private final Object to;
        private final boolean readOnly;

        @SuppressWarnings("unchecked")
        RangeSortedMapView(
                SortedMap<?, ?> backing,
                boolean hasFrom,
                Object from,
                boolean hasTo,
                Object to,
                boolean readOnly) {
            this.backing = (SortedMap<Object, Object>) backing;
            this.hasFrom = hasFrom;
            this.from = from;
            this.hasTo = hasTo;
            this.to = to;
            this.readOnly = readOnly;
        }

        private boolean inRange(Object k) {
            return inSortedRange(backing.comparator(), k, hasFrom, from, hasTo, to);
        }

        @Override
        public Comparator<? super Object> comparator() {
            return backing.comparator();
        }

        @Override
        public boolean containsKey(Object key) {
            try {
                return inRange(key) && backing.containsKey(key);
            } catch (ClassCastException | NullPointerException e) {
                return false;
            }
        }

        @Override
        public Object get(Object key) {
            try {
                return inRange(key) ? backing.get(key) : null;
            } catch (ClassCastException | NullPointerException e) {
                return null;
            }
        }

        @Override
        public Object put(Object key, Object value) {
            if (readOnly) {
                throw new UnsupportedOperationException();
            }
            if (!inRange(key)) {
                throw new IllegalArgumentException("key out of range");
            }
            return backing.put(key, value);
        }

        @Override
        public Object remove(Object key) {
            if (readOnly) {
                throw new UnsupportedOperationException();
            }
            try {
                return inRange(key) ? backing.remove(key) : null;
            } catch (ClassCastException | NullPointerException e) {
                return null;
            }
        }

        @Override
        public Object firstKey() {
            Iterator<Entry<Object, Object>> it = entrySet().iterator();
            if (!it.hasNext()) {
                throw new NoSuchElementException();
            }
            return it.next().getKey();
        }

        @Override
        public Object lastKey() {
            Iterator<Entry<Object, Object>> it = entrySet().iterator();
            if (!it.hasNext()) {
                throw new NoSuchElementException();
            }
            Object cur = it.next().getKey();
            while (it.hasNext()) {
                cur = it.next().getKey();
            }
            return cur;
        }

        @Override
        public Set<Entry<Object, Object>> entrySet() {
            return new AbstractSet<>() {
                @Override
                public Iterator<Entry<Object, Object>> iterator() {
                    List<Entry<Object, Object>> entries = new ArrayList<>();
                    for (Entry<Object, Object> e : backing.entrySet()) {
                        if (inRange(e.getKey())) {
                            entries.add(e);
                        }
                    }
                    return entries.iterator();
                }

                @Override
                public int size() {
                    int n = 0;
                    for (Entry<Object, Object> e : backing.entrySet()) {
                        if (inRange(e.getKey())) {
                            n++;
                        }
                    }
                    return n;
                }
            };
        }

        @Override
        public SortedMap<Object, Object> subMap(Object fromKey, Object toKey) {
            checkNestedSubRange(comparator(), fromKey, toKey, hasFrom, from, hasTo, to);
            return new RangeSortedMapView(backing, true, fromKey, true, toKey, readOnly);
        }

        @Override
        public SortedMap<Object, Object> headMap(Object toKey) {
            checkNestedHeadBound(comparator(), toKey, hasFrom, from, hasTo, to);
            return new RangeSortedMapView(backing, hasFrom, from, true, toKey, readOnly);
        }

        @Override
        public SortedMap<Object, Object> tailMap(Object fromKey) {
            checkNestedTailBound(comparator(), fromKey, hasFrom, from, hasTo, to);
            return new RangeSortedMapView(backing, true, fromKey, hasTo, to, readOnly);
        }
    }
}
