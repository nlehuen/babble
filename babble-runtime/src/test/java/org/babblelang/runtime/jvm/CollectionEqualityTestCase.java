package org.babblelang.runtime.jvm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.AbstractMap;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/** {@link CollectionEquality} agrees with the {@code equals} and {@code hashCode} of the JDK. */
class CollectionEqualityTestCase {
    private static final List<Object> VALUES =
            List.of(
                    List.of(),
                    List.of(1, 2),
                    new LinkedList<>(List.of(1, 2)),
                    List.of(2, 1),
                    List.of(1, 2, 3),
                    Arrays.asList(1, null),
                    Set.of(),
                    Set.of(1, 2),
                    new TreeSet<>(Set.of(1, 2)),
                    new TreeSet<>(Set.of("a", "b")),
                    new LinkedHashSet<>(Arrays.asList(1, null)),
                    Set.of(1),
                    Map.of(),
                    Map.of(1, 2),
                    new TreeMap<>(Map.of(1, 2)),
                    new TreeMap<>(Map.of("a", 2)),
                    Map.of(1, 3),
                    Collections.singletonMap(1, null),
                    new HashMap<>(Collections.singletonMap(2, null)),
                    Collections.singletonMap(null, 1),
                    Map.entry(1, 2),
                    new AbstractMap.SimpleEntry<>(1, 2),
                    new AbstractMap.SimpleEntry<>(1, null),
                    Map.entry(2, 1),
                    "text");

    @Test
    void agreesWithTheJdkOnEveryPair() {
        for (Object a : VALUES) {
            if (a instanceof String) {
                continue;
            }
            assertEquals(a.hashCode(), CollectionEquality.hash(a), () -> "hash of " + a);
            for (Object b : VALUES) {
                assertEquals(a.equals(b), CollectionEquality.equal(a, b), () -> a + " == " + b);
            }
        }
    }

    @Test
    void appliesToListsSetsMapsAndEntriesOnly() {
        for (Class<?> type : List.of(List.class, TreeSet.class, Map.class, Map.Entry.class)) {
            assertTrue(CollectionEquality.isByContents(type), type::getName);
        }
        assertTrue(CollectionEquality.isByContents(List.of(Runnable.class, Set.class)));
        assertFalse(CollectionEquality.isByContents(List.of(Runnable.class, Iterable.class)));
        assertFalse(CollectionEquality.isByContents(java.util.Collection.class));
    }
}
