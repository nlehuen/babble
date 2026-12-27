package org.babblelang.runtime.jvm;

import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.babblelang.common.CallSite;
import org.babblelang.runtime.jvm.natives.java.JavaClass;

/**
 * Runtime factories for Babble's core collection constructors ({@code list}, {@code set}, {@code
 * sortedset}, {@code map}, {@code sortedmap}, {@code entry}) ({@code BIP011-D10}).
 */
public final class CoreCollections {
    private static final class CoreConstructor implements Callable, HasMembers {
        private final String kind;
        private final JavaClass javaClass;

        private CoreConstructor(String kind, Class<?> javaInterface) {
            this.kind = kind;
            this.javaClass = JavaClass.of(javaInterface);
        }

        @Override
        public Object call(
                ScriptRuntime runtime, Object[] arguments, String[] names, CallSite site) {
            return construct(kind, arguments, names, runtime);
        }

        @Override
        public Object getMember(String name, boolean own) {
            return Members.select(javaClass, name, kind);
        }

        @Override
        public void setMember(String name, Object value, boolean own) {
            Members.assign(javaClass, value, name);
        }
    }

    private static final Map<String, Callable> CONSTRUCTORS =
            Map.of(
                    "list", new CoreConstructor("list", List.class),
                    "set", new CoreConstructor("set", Set.class),
                    "sortedset", new CoreConstructor("sortedset", SortedSet.class),
                    "map", new CoreConstructor("map", Map.class),
                    "sortedmap", new CoreConstructor("sortedmap", SortedMap.class),
                    "entry", new CoreConstructor("entry", Map.Entry.class),
                    "array", new CoreConstructor("array", Object[].class),
                    "tuple", new CoreConstructor("tuple", Tuple.class),
                    "tensor",
                            new CoreConstructor(
                                    "tensor", org.babblelang.runtime.tensor.Tensor.class));

    private CoreCollections() {}

    /**
     * First-class callable constructor for a core collection keyword ({@code list}, {@code set},
     * etc.).
     */
    public static Callable constructor(String kind) {
        Callable c = CONSTRUCTORS.get(kind);
        if (c == null) {
            throw new BabbleException("Unknown core collection: " + kind);
        }
        return c;
    }

    public static List<Object> listEmpty() {
        return new ArrayList<>();
    }

    public static List<Object> listOf(Object... elements) {
        ArrayList<Object> list = new ArrayList<>(elements.length);
        for (Object e : elements) {
            list.add(toJavaElement(e));
        }
        return list;
    }

    public static List<Object> listCapacity(int capacity) {
        if (capacity < 0) {
            throw new BabbleException(
                    "java.lang.IllegalArgumentException: Illegal Capacity: " + capacity);
        }
        return new ArrayList<>(capacity);
    }

    public static List<Object> listFilled(int len, Object value) {
        if (len < 0) {
            throw new BabbleException(
                    "java.lang.IllegalArgumentException: Illegal Capacity: " + len);
        }
        ArrayList<Object> list = new ArrayList<>(len);
        Object elem = toJavaElement(value);
        for (int i = 0; i < len; i++) {
            list.add(elem);
        }
        return list;
    }

    public static List<Object> listTabulate(int len, Callable fn, ScriptRuntime rt, CallSite site) {
        if (len < 0) {
            throw new BabbleException(
                    "java.lang.IllegalArgumentException: Illegal Capacity: " + len);
        }
        ArrayList<Object> list = new ArrayList<>(len);
        for (int i = 0; i < len; i++) {
            list.add(toJavaElement(fn.call(rt, new Object[] {i}, null, site)));
        }
        return list;
    }

    /** Fresh {@link ArrayList} range slice {@code [start, end)} ({@code BIP077-D6}). */
    public static List<Object> listSliceRange(List<?> rawList, int start, int end) {
        List<?> list = (List<?>) Faces.face(Values.unwrap(rawList));
        return listFrom(list.subList(start, end));
    }

    /**
     * Single-lookup {@code map.getOrFill(key, fn (): V)} via {@link Map#computeIfAbsent}, inserting
     * in place on a miss without a second hash/tree probe.
     */
    @SuppressWarnings("unchecked")
    public static Object mapGetOrFill0(Object mapObj, Object key, Object builderObj) {
        Map<Object, Object> map = (Map<Object, Object>) Faces.face(Values.unwrap(mapObj));
        Callable builder = Calls.callable(builderObj, null);
        return map.computeIfAbsent(
                key, k -> builder.call(ScriptRuntime.current(), Arguments.NONE, null, null));
    }

    /**
     * Single-lookup {@code map.getOrFill(key, fn (K): V)} via {@link Map#computeIfAbsent},
     * inserting in place on a miss without a second hash/tree probe.
     */
    @SuppressWarnings("unchecked")
    public static Object mapGetOrFill1(Object mapObj, Object key, Object builderObj) {
        Map<Object, Object> map = (Map<Object, Object>) Faces.face(Values.unwrap(mapObj));
        Callable builder = Calls.callable(builderObj, null);
        return map.computeIfAbsent(
                key, k -> builder.call(ScriptRuntime.current(), new Object[] {k}, null, null));
    }

    public static List<Object> listFrom(Iterable<?> rawFrom) {
        Iterable<?> from = (Iterable<?>) Faces.face(Values.unwrap(rawFrom));
        if (from.getClass() == ArrayList.class) {
            return new ArrayList<>((Collection<?>) from);
        }
        int cap = from instanceof Collection<?> col ? Math.max(0, col.size()) : 10;
        ArrayList<Object> list = new ArrayList<>(cap);
        for (Object e : from) {
            list.add(e);
        }
        return list;
    }

    /** Fresh {@link ArrayList} tail slice starting at {@code start} ({@code BIP038-D7}). */
    public static List<Object> listSlice(List<?> rawList, int start) {
        List<?> list = (List<?>) Faces.face(Values.unwrap(rawList));
        int size = list.size();
        if (start < 0) {
            throw new BabbleException(
                    "java.lang.IndexOutOfBoundsException: Index: " + start + ", Size: " + size);
        }
        if (start >= size) {
            return new ArrayList<>(0);
        }
        ArrayList<Object> result = new ArrayList<>(size - start);
        for (int i = start; i < size; i++) {
            result.add(list.get(i));
        }
        return result;
    }

    public static Set<Object> setEmpty() {
        return new LinkedHashSet<>();
    }

    public static Set<Object> setOf(Object... elements) {
        Set<Object> set = LinkedHashSet.newLinkedHashSet(elements.length);
        for (Object e : elements) {
            set.add(toJavaElement(e));
        }
        return set;
    }

    public static Set<Object> setCapacity(int capacity) {
        if (capacity < 0) {
            throw new BabbleException(
                    "java.lang.IllegalArgumentException: Illegal Capacity: " + capacity);
        }
        return LinkedHashSet.newLinkedHashSet(capacity);
    }

    public static Set<Object> setFrom(Iterable<?> rawFrom) {
        Iterable<?> from = (Iterable<?>) Faces.face(Values.unwrap(rawFrom));
        if (from.getClass() == LinkedHashSet.class) {
            return new LinkedHashSet<>((Collection<?>) from);
        }
        int cap = from instanceof Collection<?> col ? Math.max(0, col.size()) : 16;
        Set<Object> set = LinkedHashSet.newLinkedHashSet(cap);
        for (Object e : from) {
            set.add(e);
        }
        return set;
    }

    public static SortedSet<Object> sortedSetEmpty() {
        return new TreeSet<>();
    }

    public static SortedSet<Object> sortedSetOf(Object... elements) {
        Object[] adapted = new Object[elements.length];
        boolean needsAdapter = false;
        for (int i = 0; i < elements.length; i++) {
            Object elem = toJavaElement(elements[i]);
            adapted[i] = elem;
            if (needsBabbleComparable(elem)) {
                needsAdapter = true;
            }
        }
        TreeSet<Object> set =
                needsAdapter ? new TreeSet<>(CoreCollections::compareBabble) : new TreeSet<>();
        Collections.addAll(set, adapted);
        return set;
    }

    public static SortedSet<Object> sortedSetComparator(Object comparator) {
        return sortedSetComparator(comparator, ScriptRuntime.current());
    }

    public static SortedSet<Object> sortedSetComparator(Object comparator, ScriptRuntime rt) {
        Comparator<Object> cmp = toComparator(comparator, rt);
        return cmp == null ? new TreeSet<>() : new TreeSet<>(cmp);
    }

    public static SortedSet<Object> sortedSetFrom(Iterable<?> from, Object comparator) {
        return sortedSetFrom(from, comparator, ScriptRuntime.current());
    }

    @SuppressWarnings("unchecked")
    public static SortedSet<Object> sortedSetFrom(
            Iterable<?> rawFrom, Object comparator, ScriptRuntime rt) {
        Iterable<?> from = (Iterable<?>) Faces.face(Values.unwrap(rawFrom));
        Comparator<Object> cmp = toComparator(comparator, rt);
        if (cmp == null && from instanceof SortedSet<?> ss && ss.comparator() != null) {
            cmp = (Comparator<Object>) ss.comparator();
        }
        TreeSet<Object> set = cmp == null ? new TreeSet<>() : new TreeSet<>(cmp);
        for (Object e : from) {
            if (cmp == null && needsBabbleComparable(e)) {
                TreeSet<Object> adapted = new TreeSet<>(CoreCollections::compareBabble);
                adapted.addAll(set);
                set = adapted;
                cmp = CoreCollections::compareBabble;
            }
            set.add(e);
        }
        return set;
    }

    public static Map<Object, Object> mapEmpty() {
        return new LinkedHashMap<>();
    }

    public static Map<Object, Object> mapOf(Object... entries) {
        Map<Object, Object> map = LinkedHashMap.newLinkedHashMap(entries.length);
        for (Object item : entries) {
            Map.Entry<?, ?> entry = toMapEntry(item);
            map.put(toJavaElement(entry.getKey()), toJavaElement(entry.getValue()));
        }
        return map;
    }

    public static Map<Object, Object> mapCapacity(int capacity) {
        if (capacity < 0) {
            throw new BabbleException(
                    "java.lang.IllegalArgumentException: Illegal Capacity: " + capacity);
        }
        return LinkedHashMap.newLinkedHashMap(capacity);
    }

    public static Map<Object, Object> mapFrom(Map<?, ?> rawFrom) {
        Map<?, ?> from = (Map<?, ?>) Faces.face(Values.unwrap(rawFrom));
        if (from.getClass() == LinkedHashMap.class) {
            return new LinkedHashMap<>(from);
        }
        Map<Object, Object> out = LinkedHashMap.newLinkedHashMap(Math.max(0, from.size()));
        for (Map.Entry<?, ?> entry : from.entrySet()) {
            out.put(toJavaElement(entry.getKey()), toJavaElement(entry.getValue()));
        }
        return out;
    }

    /**
     * Functional-but-in-place ({@code O10}) helper for {@code list(from: move(xs))} when {@code xs}
     * is statically unique: reuses {@code xs} directly if it is an exact {@link ArrayList},
     * otherwise falls back to {@link #listFrom(Iterable)}.
     */
    @SuppressWarnings("unchecked")
    public static List<Object> listReuseOrCopy(Iterable<?> rawFrom) {
        Object from = Values.unwrap(rawFrom);
        if (from != null && from.getClass() == ArrayList.class) {
            return (List<Object>) from;
        }
        return listFrom(rawFrom);
    }

    /**
     * Functional-but-in-place ({@code O10}) helper for {@code set(from: move(s))} when {@code s} is
     * statically unique: reuses {@code s} directly if it is an exact {@link LinkedHashSet},
     * otherwise falls back to {@link #setFrom(Iterable)}.
     */
    @SuppressWarnings("unchecked")
    public static Set<Object> setReuseOrCopy(Iterable<?> rawFrom) {
        Object from = Values.unwrap(rawFrom);
        if (from != null && from.getClass() == LinkedHashSet.class) {
            return (Set<Object>) from;
        }
        return setFrom(rawFrom);
    }

    /**
     * Functional-but-in-place ({@code O10}) helper for {@code map(from: move(m))} when {@code m} is
     * statically unique: reuses {@code m} directly if it is an exact {@link LinkedHashMap},
     * otherwise falls back to {@link #mapFrom(Map)}.
     */
    @SuppressWarnings("unchecked")
    public static Map<Object, Object> mapReuseOrCopy(Map<?, ?> rawFrom) {
        Object from = Values.unwrap(rawFrom);
        if (from != null && from.getClass() == LinkedHashMap.class) {
            return (Map<Object, Object>) from;
        }
        return mapFrom(rawFrom);
    }

    public static SortedMap<Object, Object> sortedMapEmpty() {
        return new TreeMap<>();
    }

    public static SortedMap<Object, Object> sortedMapOf(Object... entries) {
        Map.Entry<?, ?>[] adapted = new Map.Entry<?, ?>[entries.length];
        boolean needsAdapter = false;
        for (int i = 0; i < entries.length; i++) {
            Map.Entry<?, ?> entry = toMapEntry(entries[i]);
            adapted[i] = entry;
            if (needsBabbleComparable(toJavaElement(entry.getKey()))) {
                needsAdapter = true;
            }
        }
        TreeMap<Object, Object> map =
                needsAdapter ? new TreeMap<>(CoreCollections::compareBabble) : new TreeMap<>();
        for (Map.Entry<?, ?> entry : adapted) {
            map.put(toJavaElement(entry.getKey()), toJavaElement(entry.getValue()));
        }
        return map;
    }

    public static SortedMap<Object, Object> sortedMapComparator(Object comparator) {
        return sortedMapComparator(comparator, ScriptRuntime.current());
    }

    public static SortedMap<Object, Object> sortedMapComparator(
            Object comparator, ScriptRuntime rt) {
        Comparator<Object> cmp = toComparator(comparator, rt);
        return cmp == null ? new TreeMap<>() : new TreeMap<>(cmp);
    }

    public static SortedMap<Object, Object> sortedMapFrom(Map<?, ?> from, Object comparator) {
        return sortedMapFrom(from, comparator, ScriptRuntime.current());
    }

    @SuppressWarnings("unchecked")
    public static SortedMap<Object, Object> sortedMapFrom(
            Map<?, ?> rawFrom, Object comparator, ScriptRuntime rt) {
        Map<?, ?> from = (Map<?, ?>) Faces.face(Values.unwrap(rawFrom));
        Comparator<Object> cmp = toComparator(comparator, rt);
        if (cmp == null && from instanceof SortedMap<?, ?> sm && sm.comparator() != null) {
            cmp = (Comparator<Object>) sm.comparator();
        }
        TreeMap<Object, Object> map = cmp == null ? new TreeMap<>() : new TreeMap<>(cmp);
        for (Map.Entry<?, ?> entry : from.entrySet()) {
            if (cmp == null && needsBabbleComparable(entry.getKey())) {
                TreeMap<Object, Object> adapted = new TreeMap<>(CoreCollections::compareBabble);
                adapted.putAll(map);
                map = adapted;
                cmp = CoreCollections::compareBabble;
            }
            map.put(entry.getKey(), entry.getValue());
        }
        return map;
    }

    private static boolean needsBabbleComparable(Object o) {
        return BabbleObjects.isInstance(o) && !(o instanceof Comparable<?>);
    }

    @SuppressWarnings("unchecked")
    private static int compareBabble(Object a, Object b) {
        Object ca = Faces.face(a);
        Object cb = Faces.face(b);
        return ((Comparable<Object>) ca).compareTo(cb);
    }

    public static Map.Entry<Object, Object> entry(Object key, Object value) {
        return new AbstractMap.SimpleImmutableEntry<>(toJavaElement(key), toJavaElement(value));
    }

    public static Object construct(String kind, Object[] args, String[] names) {
        return construct(kind, args, names, ScriptRuntime.current());
    }

    public static Object construct(String kind, Object[] args, String[] names, ScriptRuntime rt) {
        int count = args.length;
        String n0 = names != null && count > 0 ? names[0] : null;
        String n1 = names != null && count > 1 ? names[1] : null;
        if ("tuple".equals(kind)) {
            return Tuple.of(args);
        }
        if ("array".equals(kind)) {
            if (count == 1 && "from".equals(n0)) {
                return ArraySupport.from(Object.class, args[0], rt);
            }
            if (count == 1 && n0 == null) {
                int len = ((Number) args[0]).intValue();
                if (len < 0) {
                    throw new BabbleException("Negative array length: " + len);
                }
                return new Object[len];
            }
            if (count == 2 && n0 == null && "init".equals(n1)) {
                int len = ((Number) args[0]).intValue();
                if (len < 0) {
                    throw new BabbleException("Negative array length: " + len);
                }
                Object[] arr = new Object[len];
                ArraySupport.fillRangeAny(arr, 0, len, args[1], rt);
                return arr;
            }
            if (count == 2 && n0 == null && n1 == null) {
                int len = ((Number) args[0]).intValue();
                if (len < 0) {
                    throw new BabbleException("Negative array length: " + len);
                }
                Callable initFn = Calls.callable(args[1], null);
                Object[] arr = new Object[len];
                for (int i = 0; i < len; i++) {
                    arr[i] = initFn.call(rt, new Object[] {i}, null, null);
                }
                return arr;
            }
            throw new BabbleException("Invalid arguments for array");
        }
        if ("entry".equals(kind)) {
            if (count == 2) {
                Object key = "value".equals(n0) && "key".equals(n1) ? args[1] : args[0];
                Object val = "value".equals(n0) && "key".equals(n1) ? args[0] : args[1];
                return entry(key, val);
            }
            throw new BabbleException(
                    "Wrong number of arguments for entry: expected 2, got " + count);
        }
        if (count == 0) {
            return switch (kind) {
                case "list" -> listEmpty();
                case "set" -> setEmpty();
                case "sortedset" -> sortedSetEmpty();
                case "map" -> mapEmpty();
                case "sortedmap" -> sortedMapEmpty();
                default -> throw new BabbleException("Unknown collection: " + kind);
            };
        }
        if (count == 1 && "capacity".equals(n0)) {
            int cap = ((Number) args[0]).intValue();
            return switch (kind) {
                case "list" -> listCapacity(cap);
                case "set" -> setCapacity(cap);
                case "map" -> mapCapacity(cap);
                default -> throw new BabbleException("Unknown parameter capacity for " + kind);
            };
        }
        if (count == 1 && "comparator".equals(n0)) {
            return switch (kind) {
                case "sortedset" -> sortedSetComparator(args[0], rt);
                case "sortedmap" -> sortedMapComparator(args[0], rt);
                default -> throw new BabbleException("Unknown parameter comparator for " + kind);
            };
        }
        if (count == 1 && "from".equals(n0)) {
            return switch (kind) {
                case "list" -> listFrom(toIterable(args[0]));
                case "set" -> setFrom(toIterable(args[0]));
                case "sortedset" -> sortedSetFrom(toIterable(args[0]), null, rt);
                case "map" -> mapFrom(toMap(args[0]));
                case "sortedmap" -> sortedMapFrom(toMap(args[0]), null, rt);
                default -> throw new BabbleException("Unknown parameter from for " + kind);
            };
        }
        if (count == 2 && n0 == null && "init".equals(n1) && "list".equals(kind)) {
            return listFilled(((Number) args[0]).intValue(), args[1]);
        }
        if (count == 2
                && (("from".equals(n0) && "comparator".equals(n1))
                        || ("comparator".equals(n0) && "from".equals(n1)))) {
            Object from = "from".equals(n0) ? args[0] : args[1];
            Object comp = "comparator".equals(n0) ? args[0] : args[1];
            return switch (kind) {
                case "sortedset" -> sortedSetFrom(toIterable(from), comp, rt);
                case "sortedmap" -> sortedMapFrom(toMap(from), comp, rt);
                default -> throw new BabbleException("Unknown parameters for " + kind);
            };
        }
        return switch (kind) {
            case "list" -> listOf(args);
            case "set" -> setOf(args);
            case "sortedset" -> sortedSetOf(args);
            case "map" -> mapOf(args);
            case "sortedmap" -> sortedMapOf(args);
            default -> throw new BabbleException("Unknown collection: " + kind);
        };
    }

    /**
     * Converts any runtime iterable or iterator (Java {@link Iterable}, Java {@link Iterator}, or
     * Babble custom {@code iterator()}/{@code hasNext()}/{@code next()} object) to a {@link
     * Iterator} for {@code DYNAMIC_UNION} {@code for} loops ({@code BIP032}).
     */
    public static java.util.Iterator<?> toJavaIterator(Object iterable, CallSite site) {
        return toJavaIterator(iterable, ScriptRuntime.current(), site);
    }

    public static java.util.Iterator<?> toJavaIterator(
            Object iterable, ScriptRuntime rt, CallSite site) {
        Object raw = Values.unwrap(iterable);
        if (BabbleObjects.isInstance(raw)) {
            Object face = Faces.face(raw);
            if (face instanceof java.util.Iterator<?> it) {
                return it;
            }
            if (face instanceof Iterable<?> it) {
                return it.iterator();
            }
        }
        if (raw instanceof java.util.Iterator<?> it) {
            return it;
        }
        if (raw instanceof Iterable<?> it) {
            return it.iterator();
        }
        Object iterObj = iterable;
        if (Members.hasMember(iterable, "iterator")) {
            Callable iterFn =
                    Calls.callable(Members.select(iterable, "iterator", "iterator"), site);
            iterObj = iterFn.call(rt, Arguments.NONE, null, site);
            Object unwrapped = Values.unwrap(iterObj);
            if (unwrapped instanceof java.util.Iterator<?> it) {
                return it;
            }
        }
        final Object babbleIter = iterObj;
        return new java.util.Iterator<>() {
            @Override
            public boolean hasNext() {
                Callable fn =
                        Calls.callable(Members.select(babbleIter, "hasNext", "hasNext"), site);
                return Truth.test(fn.call(rt, Arguments.NONE, null, site));
            }

            @Override
            public Object next() {
                Callable fn = Calls.callable(Members.select(babbleIter, "next", "next"), site);
                return fn.call(rt, Arguments.NONE, null, site);
            }
        };
    }

    private static Object toJavaElement(Object value) {
        Object u = Values.unwrap(value);
        return u instanceof DynamicInstance di ? di.face() : u;
    }

    private static Map.Entry<?, ?> toMapEntry(Object obj) {
        Object u = Values.unwrap(obj);
        if (BabbleObjects.isInstance(u)) {
            u = Faces.face(u);
        }
        return (Map.Entry<?, ?>) u;
    }

    private static Iterable<?> toIterable(Object obj) {
        Object u = Values.unwrap(obj);
        if (BabbleObjects.isInstance(u)) {
            u = Faces.face(u);
        }
        return (Iterable<?>) u;
    }

    private static Map<?, ?> toMap(Object obj) {
        Object u = Values.unwrap(obj);
        if (BabbleObjects.isInstance(u)) {
            u = Faces.face(u);
        }
        return (Map<?, ?>) u;
    }

    @SuppressWarnings("unchecked")
    private static Comparator<Object> toComparator(Object comparator, ScriptRuntime rt) {
        if (comparator == null) {
            return null;
        }
        if (comparator instanceof Comparator<?> cmp) {
            return (Comparator<Object>) cmp;
        }
        if (comparator instanceof Callable callable) {
            return (Comparator<Object>) Faces.function(callable, Comparator.class, rt);
        }
        throw new BabbleException(
                "Type error: expected java.util.Comparator, got " + JavaTypes.describe(comparator));
    }
}
