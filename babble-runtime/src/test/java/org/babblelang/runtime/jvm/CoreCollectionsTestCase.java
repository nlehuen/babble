package org.babblelang.runtime.jvm;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/** Direct Java-value unit tests for {@link CoreCollections} factories and constructors. */
class CoreCollectionsTestCase {
    private static final ScriptRuntime RT = ScriptRuntime.current();

    @Test
    void constructorLookupAndMemberAccess() {
        for (String kind :
                List.of(
                        "list",
                        "set",
                        "sortedset",
                        "map",
                        "sortedmap",
                        "entry",
                        "array",
                        "tuple",
                        "tensor")) {
            Callable ctor = CoreCollections.constructor(kind);
            assertNotNull(ctor, kind);
        }
        assertThrows(BabbleException.class, () -> CoreCollections.constructor("unknown"));

        Callable listCtor = CoreCollections.constructor("list");
        assertEquals(List.of(1, 2), listCtor.call(RT, new Object[] {1, 2}, null, null));

        HasMembers listMembers = (HasMembers) listCtor;
        assertNotNull(listMembers.getMember("of", true));
        assertThrows(BabbleException.class, () -> listMembers.setMember("of", 1, true));
    }

    @Test
    void constructArrayBranches() {
        Object[] from =
                (Object[])
                        CoreCollections.construct(
                                "array", new Object[] {List.of(10, 20)}, new String[] {"from"});
        assertArrayEquals(new Object[] {10, 20}, from);

        Object[] zeroed =
                (Object[])
                        CoreCollections.construct("array", new Object[] {3}, new String[] {null});
        assertArrayEquals(new Object[] {null, null, null}, zeroed);

        Object[] zeroedNoNames =
                (Object[]) CoreCollections.construct("array", new Object[] {2}, null, RT);
        assertEquals(2, zeroedNoNames.length);

        assertThrows(
                BabbleException.class,
                () -> CoreCollections.construct("array", new Object[] {-1}, null, RT));

        Object[] filled =
                (Object[])
                        CoreCollections.construct(
                                "array", new Object[] {3, "x"}, new String[] {null, "init"}, RT);
        assertArrayEquals(new Object[] {"x", "x", "x"}, filled);

        assertThrows(
                BabbleException.class,
                () ->
                        CoreCollections.construct(
                                "array", new Object[] {-2, "x"}, new String[] {null, "init"}, RT));

        Callable initFn = (runtime, args, names, site) -> ((Number) args[0]).intValue() * 3;
        Object[] tabulated =
                (Object[]) CoreCollections.construct("array", new Object[] {3, initFn}, null, RT);
        assertArrayEquals(new Object[] {0, 3, 6}, tabulated);

        Object[] tabulatedNamedNull =
                (Object[])
                        CoreCollections.construct(
                                "array", new Object[] {2, initFn}, new String[] {null, null}, RT);
        assertArrayEquals(new Object[] {0, 3}, tabulatedNamedNull);

        assertThrows(
                BabbleException.class,
                () -> CoreCollections.construct("array", new Object[] {-1, initFn}, null, RT));

        for (Object[][] bad :
                new Object[][][] {
                    {new Object[0], null},
                    {new Object[] {1}, new String[] {"bad"}},
                    {new Object[] {1, "x"}, new String[] {"bad", "init"}},
                    {new Object[] {1, "x"}, new String[] {"bad", null}},
                    {new Object[] {1, "x"}, new String[] {null, "bad"}},
                    {new Object[] {1, 2, 3}, null}
                }) {
            assertThrows(
                    BabbleException.class,
                    () -> CoreCollections.construct("array", bad[0], (String[]) bad[1], RT));
        }
    }

    @Test
    void constructTupleEntryAndEmptyBranches() {
        assertEquals(
                Tuple.of(1, "a"),
                CoreCollections.construct("tuple", new Object[] {1, "a"}, null, RT));

        assertEquals(
                Map.entry("k", 1),
                CoreCollections.construct("entry", new Object[] {"k", 1}, null, RT));
        assertEquals(
                Map.entry("k", 1),
                CoreCollections.construct(
                        "entry", new Object[] {1, "k"}, new String[] {"value", "key"}, RT));
        assertEquals(
                Map.entry("k", 1),
                CoreCollections.construct(
                        "entry", new Object[] {"k", 1}, new String[] {"value", null}, RT));
        assertEquals(
                Map.entry("k", 1),
                CoreCollections.construct(
                        "entry", new Object[] {"k", 1}, new String[] {null, "key"}, RT));
        assertThrows(
                BabbleException.class,
                () -> CoreCollections.construct("entry", new Object[] {1}, null, RT));
        assertThrows(
                BabbleException.class,
                () -> CoreCollections.construct("entry", new Object[] {1, 2, 3}, null, RT));

        assertEquals(List.of(), CoreCollections.construct("list", new Object[0], null, RT));
        assertEquals(Set.of(), CoreCollections.construct("set", new Object[0], null, RT));
        assertInstanceOf(
                SortedSet.class, CoreCollections.construct("sortedset", new Object[0], null, RT));
        assertEquals(Map.of(), CoreCollections.construct("map", new Object[0], null, RT));
        assertInstanceOf(
                SortedMap.class, CoreCollections.construct("sortedmap", new Object[0], null, RT));
        assertThrows(
                BabbleException.class,
                () -> CoreCollections.construct("tensor", new Object[0], null, RT));
    }

    @Test
    void constructNamedParametersAndVarargs() {
        assertEquals(
                List.of(),
                CoreCollections.construct("list", new Object[] {4}, new String[] {"capacity"}, RT));
        assertEquals(
                Set.of(),
                CoreCollections.construct("set", new Object[] {4}, new String[] {"capacity"}, RT));
        assertEquals(
                Map.of(),
                CoreCollections.construct("map", new Object[] {4}, new String[] {"capacity"}, RT));
        assertThrows(
                BabbleException.class,
                () ->
                        CoreCollections.construct(
                                "sortedset", new Object[] {4}, new String[] {"capacity"}, RT));
        for (String kind : List.of("list", "set", "map")) {
            assertThrows(
                    BabbleException.class,
                    () ->
                            CoreCollections.construct(
                                    kind, new Object[] {-1}, new String[] {"capacity"}, RT));
        }

        Comparator<Integer> rev = Comparator.reverseOrder();
        Callable cmpFn =
                (runtime, args, names, site) ->
                        Integer.compare(
                                ((Number) args[1]).intValue(), ((Number) args[0]).intValue());
        assertInstanceOf(
                SortedSet.class,
                CoreCollections.construct(
                        "sortedset", new Object[] {rev}, new String[] {"comparator"}, RT));
        assertInstanceOf(
                SortedMap.class,
                CoreCollections.construct(
                        "sortedmap", new Object[] {cmpFn}, new String[] {"comparator"}, RT));
        assertInstanceOf(
                SortedSet.class,
                CoreCollections.construct(
                        "sortedset", new Object[] {null}, new String[] {"comparator"}, RT));
        assertThrows(
                BabbleException.class,
                () ->
                        CoreCollections.construct(
                                "list", new Object[] {rev}, new String[] {"comparator"}, RT));
        assertThrows(
                BabbleException.class,
                () ->
                        CoreCollections.construct(
                                "sortedset",
                                new Object[] {"bad"},
                                new String[] {"comparator"},
                                RT));

        Iterable<Object> nonCol = () -> List.<Object>of(3, 1, 2).iterator();
        assertEquals(
                List.of(3, 1, 2),
                CoreCollections.construct(
                        "list", new Object[] {nonCol}, new String[] {"from"}, RT));
        assertEquals(
                Set.of(1, 2, 3),
                CoreCollections.construct("set", new Object[] {nonCol}, new String[] {"from"}, RT));
        assertEquals(
                List.of(1, 2, 3),
                new ArrayList<>(
                        (SortedSet<?>)
                                CoreCollections.construct(
                                        "sortedset",
                                        new Object[] {nonCol},
                                        new String[] {"from"},
                                        RT)));
        assertEquals(
                Map.of("a", 1),
                CoreCollections.construct(
                        "map", new Object[] {Map.of("a", 1)}, new String[] {"from"}, RT));
        assertEquals(
                Map.of("a", 1),
                CoreCollections.construct(
                        "sortedmap", new Object[] {Map.of("a", 1)}, new String[] {"from"}, RT));
        assertThrows(
                BabbleException.class,
                () ->
                        CoreCollections.construct(
                                "tensor", new Object[] {nonCol}, new String[] {"from"}, RT));

        assertEquals(
                List.of("v", "v", "v"),
                CoreCollections.construct(
                        "list", new Object[] {3, "v"}, new String[] {null, "init"}, RT));
        assertThrows(
                BabbleException.class,
                () ->
                        CoreCollections.construct(
                                "list", new Object[] {-1, "v"}, new String[] {null, "init"}, RT));

        TreeSet<Integer> orderedSet = new TreeSet<>(rev);
        orderedSet.addAll(List.of(1, 2, 3));
        assertEquals(
                List.of(3, 2, 1),
                new ArrayList<>(CoreCollections.sortedSetFrom(orderedSet, null, RT)));
        assertEquals(
                List.of(3, 2, 1),
                new ArrayList<>(
                        (SortedSet<?>)
                                CoreCollections.construct(
                                        "sortedset",
                                        new Object[] {List.of(1, 2, 3), rev},
                                        new String[] {"from", "comparator"},
                                        RT)));
        assertEquals(
                List.of(3, 2, 1),
                new ArrayList<>(
                        (SortedSet<?>)
                                CoreCollections.construct(
                                        "sortedset",
                                        new Object[] {rev, List.of(1, 2, 3)},
                                        new String[] {"comparator", "from"},
                                        RT)));
        assertEquals(
                Map.of(1, "a", 2, "b"),
                CoreCollections.construct(
                        "sortedmap",
                        new Object[] {Map.of(1, "a", 2, "b"), rev},
                        new String[] {"from", "comparator"},
                        RT));
        assertThrows(
                BabbleException.class,
                () ->
                        CoreCollections.construct(
                                "list",
                                new Object[] {List.of(1), rev},
                                new String[] {"from", "comparator"},
                                RT));
        assertThrows(
                ClassCastException.class,
                () ->
                        CoreCollections.construct(
                                "sortedset",
                                new Object[] {List.of(1), rev},
                                new String[] {"from", "bad"},
                                RT));
        assertThrows(
                ClassCastException.class,
                () ->
                        CoreCollections.construct(
                                "sortedset",
                                new Object[] {rev, List.of(1)},
                                new String[] {"comparator", "bad"},
                                RT));

        assertEquals(
                List.of(1, 2), CoreCollections.construct("list", new Object[] {1, 2}, null, RT));
        assertEquals(Set.of(1, 2), CoreCollections.construct("set", new Object[] {1, 2}, null, RT));
        assertEquals(
                List.of(1, 2),
                new ArrayList<>(
                        (SortedSet<?>)
                                CoreCollections.construct(
                                        "sortedset", new Object[] {2, 1}, null, RT)));
        assertEquals(
                Map.of("a", 1),
                CoreCollections.construct(
                        "map", new Object[] {new AbstractMap.SimpleEntry<>("a", 1)}, null, RT));
        assertEquals(
                Map.of("a", 1),
                CoreCollections.construct("sortedmap", new Object[] {Map.entry("a", 1)}, null, RT));
        assertThrows(
                BabbleException.class,
                () -> CoreCollections.construct("tensor", new Object[] {1, 2}, null, RT));
    }

    @Test
    void listAndReuseHelpersAndMapGetOrFill() {
        assertEquals(List.of(), CoreCollections.listEmpty());
        assertEquals(List.of(1, 2), CoreCollections.listOf(1, 2));
        Callable fn = (rt, args, names, site) -> ((Number) args[0]).intValue() + 1;
        assertEquals(List.of(1, 2, 3), CoreCollections.listTabulate(3, fn, RT, null));
        assertThrows(BabbleException.class, () -> CoreCollections.listTabulate(-1, fn, RT, null));
        assertEquals(List.of(2, 3), CoreCollections.listSliceRange(List.of(1, 2, 3, 4), 1, 3));
        assertEquals(List.of(), CoreCollections.listSlice(List.of(1, 2), 5));
        assertEquals(List.of(2), CoreCollections.listSlice(List.of(1, 2), 1));

        ArrayList<Object> exactList = new ArrayList<>(List.of(1, 2));
        assertSame(exactList, CoreCollections.listReuseOrCopy(exactList));
        assertNotSame(List.of(1, 2), CoreCollections.listReuseOrCopy(List.of(1, 2)));
        assertEquals(List.of(1, 2), CoreCollections.listReuseOrCopy(List.of(1, 2)));

        LinkedHashSet<Object> exactSet = new LinkedHashSet<>(Set.of(1, 2));
        assertSame(exactSet, CoreCollections.setReuseOrCopy(exactSet));
        assertEquals(Set.of(1, 2), CoreCollections.setReuseOrCopy(new HashSet<>(Set.of(1, 2))));

        LinkedHashMap<Object, Object> exactMap = new LinkedHashMap<>(Map.of("a", 1));
        assertSame(exactMap, CoreCollections.mapReuseOrCopy(exactMap));
        assertEquals(Map.of("a", 1), CoreCollections.mapReuseOrCopy(new HashMap<>(Map.of("a", 1))));

        Map<Object, Object> m = new LinkedHashMap<>();
        Callable build0 = (rt, args, names, site) -> 42;
        Callable build1 = (rt, args, names, site) -> ((String) args[0]).length();
        assertEquals(42, CoreCollections.mapGetOrFill0(m, "k0", build0));
        assertEquals(42, CoreCollections.mapGetOrFill0(m, "k0", build0));
        assertEquals(3, CoreCollections.mapGetOrFill1(m, "abc", build1));
        assertEquals(3, CoreCollections.mapGetOrFill1(m, "abc", build1));
        assertTrue(m.containsKey("k0") && m.containsKey("abc"));
    }
}
