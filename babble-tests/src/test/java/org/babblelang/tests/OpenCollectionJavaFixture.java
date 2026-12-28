package org.babblelang.tests;

import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.ListIterator;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import org.babblelang.effects.Pure;
import org.babblelang.runtime.jvm.natives.java.JavaObject;

/**
 * External-Java-caller exercise harness for Babble open collection implementations ({@code
 * BIP106-D2}, {@code BIP106-D4}).
 */
public final class OpenCollectionJavaFixture {
    private OpenCollectionJavaFixture() {}

    private static void expectUnsupported(Runnable action) {
        try {
            action.run();
            throw new AssertionError("Expected UnsupportedOperationException");
        } catch (UnsupportedOperationException expected) {
            // expected
        }
    }

    private static void expectIllegalArg(Runnable action) {
        try {
            action.run();
            throw new AssertionError("Expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // expected
        }
    }

    private static void expectIllegalState(Runnable action) {
        try {
            action.run();
            throw new AssertionError("Expected IllegalStateException");
        } catch (IllegalStateException expected) {
            // expected
        }
    }

    private static void expectNoSuchElement(Runnable action) {
        try {
            action.run();
            throw new AssertionError("Expected NoSuchElementException");
        } catch (NoSuchElementException expected) {
            // expected
        }
    }

    private static void expectIndexOutOfBounds(Runnable action) {
        try {
            action.run();
            throw new AssertionError("Expected IndexOutOfBoundsException");
        } catch (IndexOutOfBoundsException expected) {
            // expected
        }
    }

    @Pure
    @SuppressWarnings("unchecked")
    public static boolean exerciseReadOnlyList(List<?> raw) {
        List<Object> xs = (List<Object>) raw;
        Object[] arr = xs.toArray();
        Integer[] exact = xs.toArray(new Integer[xs.size()]);
        Integer[] small = xs.toArray(new Integer[0]);
        Integer[] big = new Integer[] {9, 9, 9, 9, 9};
        Integer[] padded = xs.toArray(big);
        if (!Arrays.equals(arr, exact)
                || !Arrays.equals(exact, small)
                || padded[xs.size()] != null) {
            return false;
        }
        if (!xs.containsAll(List.of(0, 4)) || xs.containsAll(List.of(0, 99))) {
            return false;
        }
        expectUnsupported(() -> xs.add(1));
        expectUnsupported(() -> xs.add(0, 1));
        expectUnsupported(() -> xs.set(0, 1));
        expectUnsupported(() -> xs.remove(0));
        expectUnsupported(() -> xs.remove(Integer.valueOf(0)));
        expectUnsupported(() -> xs.addAll(List.of(1)));
        expectUnsupported(() -> xs.addAll(0, List.of(1)));
        expectUnsupported(() -> xs.removeAll(List.of(1)));
        expectUnsupported(() -> xs.retainAll(List.of(1)));
        expectUnsupported(xs::clear);
        expectUnsupported(() -> xs.replaceAll(v -> v));
        expectUnsupported(() -> xs.sort(null));
        expectUnsupported(() -> xs.removeIf(v -> true));
        expectUnsupported(() -> xs.addFirst(1));
        expectUnsupported(() -> xs.addLast(1));
        expectUnsupported(xs::removeFirst);
        expectUnsupported(xs::removeLast);

        ListIterator<Object> it = xs.listIterator();
        if (it.hasPrevious() || it.previousIndex() != -1 || it.nextIndex() != 0 || !it.hasNext()) {
            return false;
        }
        expectNoSuchElement(it::previous);
        Object first = it.next();
        if (!Integer.valueOf(0).equals(first) || !it.hasPrevious()) {
            return false;
        }
        expectUnsupported(it::remove);
        expectUnsupported(() -> it.set(99));
        expectUnsupported(() -> it.add(99));

        ListIterator<Object> endIt = xs.listIterator(xs.size());
        expectNoSuchElement(endIt::next);
        if (!Integer.valueOf(9).equals(endIt.previous())) {
            return false;
        }
        expectIndexOutOfBounds(() -> xs.listIterator(-1));
        expectIndexOutOfBounds(() -> xs.listIterator(xs.size() + 1));
        return true;
    }

    @Pure
    @SuppressWarnings("unchecked")
    public static boolean exerciseMutableList(List<?> raw) {
        List<Object> xs = (List<Object>) raw;
        xs.add(10);
        if (xs.addAll(Collections.emptyList()) || xs.addAll(0, Collections.emptyList())) {
            return false;
        }
        expectIndexOutOfBounds(() -> xs.addAll(-1, Collections.emptyList()));
        expectIndexOutOfBounds(() -> xs.addAll(99, Collections.emptyList()));
        if (!xs.addAll(List.of(30, 40)) || !xs.addAll(1, List.of(20))) {
            return false;
        }
        if (!xs.removeAll(List.of(40)) || xs.removeAll(List.of(999))) {
            return false;
        }
        if (!xs.retainAll(List.of(10, 30)) || xs.retainAll(List.of(10, 20, 30))) {
            return false;
        }
        ListIterator<Object> it = xs.listIterator();
        expectIllegalState(it::remove);
        expectIllegalState(() -> it.set(99));
        it.add(5);
        Object n = it.next();
        if (!Integer.valueOf(10).equals(n)) {
            return false;
        }
        it.set(15);
        it.remove();
        expectIllegalState(it::remove);
        it.next();
        it.previous();
        it.remove();
        ListIterator<Object> midIt = xs.listIterator(0);
        if (!Integer.valueOf(5).equals(midIt.next())) {
            return false;
        }
        return xs.equals(List.of(5));
    }

    private static boolean rawEquals(Object lhs, Object rhs) {
        return lhs.equals(rhs);
    }

    @Pure
    public static boolean exerciseJavaObjectWrapperEquality(List<?> raw) {
        JavaObject jo = JavaObject.of(raw);
        return rawEquals(jo, jo)
                && !rawEquals(jo, null)
                && rawEquals(jo, List.of())
                && !rawEquals(jo, List.of(1))
                && jo.hashCode() == List.of().hashCode()
                && "[]".equals(jo.toString());
    }

    @Pure
    @SuppressWarnings("unchecked")
    public static boolean exerciseReadOnlySetAndEntry(Set<?> rawSet, Map.Entry<?, ?> rawEntry) {
        Set<Object> s = (Set<Object>) rawSet;
        Map.Entry<Object, Object> e = (Map.Entry<Object, Object>) rawEntry;
        expectUnsupported(() -> s.add(1));
        expectUnsupported(() -> s.remove(1));
        expectUnsupported(() -> s.addAll(List.of(1)));
        expectUnsupported(() -> s.removeAll(List.of(1)));
        expectUnsupported(() -> s.retainAll(List.of(1)));
        expectUnsupported(s::clear);
        expectUnsupported(() -> s.removeIf(v -> true));
        expectUnsupported(() -> e.setValue(99));
        Integer[] small = s.toArray(new Integer[0]);
        Integer[] big = s.toArray(new Integer[] {1, 2, 3, 4});
        return s.toArray().length == 2
                && small.length == 2
                && big[2] == null
                && s.containsAll(List.of(2, 5))
                && !s.containsAll(List.of(2, 99));
    }

    @Pure
    @SuppressWarnings("unchecked")
    public static boolean exerciseMutableSet(Set<?> rawSet) {
        Set<Object> s = (Set<Object>) rawSet;
        s.add(1);
        s.add(2);
        s.add(3);
        if (!s.removeAll(List.of(2)) || s.removeAll(List.of(9))) {
            return false;
        }
        if (!s.retainAll(List.of(3)) || s.retainAll(List.of(3, 4))) {
            return false;
        }
        return s.equals(Set.of(3));
    }

    @Pure
    @SuppressWarnings("unchecked")
    public static boolean exerciseSortedSetViews(SortedSet<?> rawRo, SortedSet<?> rawMut) {
        SortedSet<Object> ro = (SortedSet<Object>) rawRo;
        expectIllegalArg(() -> ro.subSet(1, 9)); // descending comparator: compare(1, 9) > 0
        SortedSet<Object> subRo = ro.subSet(9, 1);
        if (subRo.size() != 2
                || !Integer.valueOf(9).equals(subRo.first())
                || !Integer.valueOf(5).equals(subRo.last())
                || !subRo.contains(5)
                || subRo.contains(1)
                || subRo.comparator() == null) {
            return false;
        }
        expectUnsupported(() -> subRo.add(7));
        expectUnsupported(() -> subRo.remove(5));
        Iterator<Object> roIt = subRo.iterator();
        roIt.next();
        expectUnsupported(roIt::remove);
        expectIllegalArg(() -> subRo.subSet(1, 9));
        expectIllegalArg(() -> subRo.headSet(10));
        expectIllegalArg(() -> subRo.tailSet(0));
        SortedSet<Object> emptyRo = subRo.subSet(8, 6);
        expectNoSuchElement(emptyRo::first);
        expectNoSuchElement(emptyRo::last);

        SortedSet<Object> ms = (SortedSet<Object>) rawMut;
        ms.add(2);
        ms.add(4);
        ms.add(6);
        ms.add(8);
        SortedSet<Object> head = ms.headSet(6);
        SortedSet<Object> tail = ms.tailSet(4);
        if (head.headSet(4).size() != 1
                || head.tailSet(4).size() != 1
                || tail.tailSet(6).size() != 2) {
            return false;
        }
        SortedSet<Object> mid = tail.headSet(8).subSet(4, 7).tailSet(4);
        if (head.size() != 2 || tail.size() != 3 || mid.size() != 2) {
            return false;
        }
        if (mid.contains(null)
                || mid.contains("bad")
                || mid.contains(5)
                || mid.remove(null)
                || mid.remove("bad")) {
            return false;
        }
        expectIllegalArg(() -> mid.add(9));
        expectIllegalArg(() -> mid.subSet(5, 9));
        if (!mid.add(5) || !mid.contains(5) || mid.remove(9) || !mid.remove(4)) {
            return false;
        }
        Iterator<Object> mit = mid.iterator();
        expectIllegalState(mit::remove);
        mit.next();
        mit.remove();
        return ms.contains(6) && !ms.contains(4);
    }

    @Pure
    @SuppressWarnings("unchecked")
    public static boolean exerciseMapAndSortedMapViews(
            Map<?, ?> rawRoMap, SortedMap<?, ?> rawRoSm, SortedMap<?, ?> rawMutSm) {
        Map<Object, Object> rm = (Map<Object, Object>) rawRoMap;
        expectUnsupported(() -> rm.put("x", 1));
        expectUnsupported(() -> rm.remove("a"));
        expectUnsupported(() -> rm.putAll(Map.of("x", 1)));
        expectUnsupported(rm::clear);
        expectUnsupported(() -> rm.putIfAbsent("x", 1));
        expectUnsupported(() -> rm.replace("a", 2));
        expectUnsupported(() -> rm.replace("a", 10, 2));
        expectUnsupported(() -> rm.replaceAll((k, v) -> v));
        expectUnsupported(() -> rm.compute("a", (k, v) -> v));
        expectUnsupported(() -> rm.computeIfAbsent("x", k -> 1));
        expectUnsupported(() -> rm.computeIfPresent("a", (k, v) -> v));
        expectUnsupported(() -> rm.merge("a", 1, (a, b) -> a));

        SortedMap<Object, Object> roSm = (SortedMap<Object, Object>) rawRoSm;
        expectIllegalArg(() -> roSm.subMap("a", "b")); // descending comparator
        SortedMap<Object, Object> subRo = roSm.subMap("c", "a");
        if (subRo.size() != 1
                || !"b".equals(subRo.firstKey())
                || !"b".equals(subRo.lastKey())
                || !subRo.containsKey("b")
                || subRo.containsKey("a")
                || !Integer.valueOf(2).equals(subRo.get("b"))
                || subRo.get("a") != null
                || subRo.comparator() == null) {
            return false;
        }
        expectUnsupported(() -> subRo.put("b", 9));
        expectUnsupported(() -> subRo.remove("b"));
        SortedMap<Object, Object> emptySm = subRo.subMap("c", "c");
        expectNoSuchElement(emptySm::firstKey);
        expectNoSuchElement(emptySm::lastKey);

        SortedMap<Object, Object> mutSm = (SortedMap<Object, Object>) rawMutSm;
        mutSm.put("a", 1);
        mutSm.put("c", 3);
        mutSm.put("e", 5);
        SortedMap<Object, Object> h = mutSm.headMap("e");
        SortedMap<Object, Object> t = mutSm.tailMap("b");
        if (h.headMap("c").size() != 1
                || h.tailMap("b").size() != 1
                || t.tailMap("c").size() != 2
                || !"e".equals(t.lastKey())
                || !"a".equals(h.firstKey())
                || h.entrySet().size() != 2) {
            return false;
        }
        SortedMap<Object, Object> m = t.headMap("f").subMap("b", "e").tailMap("b");
        if (h.size() != 2 || t.size() != 2 || m.size() != 1 || !"c".equals(m.lastKey())) {
            return false;
        }
        if (m.containsKey(null)
                || m.containsKey(123)
                || m.containsKey("d")
                || m.get(null) != null
                || m.get(123) != null
                || m.remove(null) != null
                || m.remove(123) != null) {
            return false;
        }
        expectIllegalArg(() -> m.put("z", 9));
        m.put("d", 4);
        if (!"d".equals(m.lastKey())
                || m.remove("z") != null
                || !Integer.valueOf(3).equals(m.remove("c"))) {
            return false;
        }
        expectIllegalArg(() -> m.subMap("a", "d"));
        expectIllegalArg(() -> m.headMap("z"));
        expectIllegalArg(() -> m.tailMap("a"));
        return mutSm.containsKey("d") && !mutSm.containsKey("c");
    }
}
