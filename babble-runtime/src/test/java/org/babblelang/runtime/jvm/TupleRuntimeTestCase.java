package org.babblelang.runtime.jvm;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Iterator;
import java.util.NoSuchElementException;
import org.junit.jupiter.api.Test;

/** Direct Java-value unit tests for {@link Tuple} ({@code BIP059-I3}). */
public class TupleRuntimeTestCase {

    @Test
    public void factoryEdgeCasesAndCopies() {
        assertSame(Tuple.EMPTY, Tuple.of((Object[]) null));
        assertSame(Tuple.EMPTY, Tuple.of());
        assertSame(Tuple.EMPTY, Tuple.ofTrusted(null));
        assertSame(Tuple.EMPTY, Tuple.ofTrusted(new Object[0]));
        assertSame(Tuple.EMPTY, Tuple.fromSlice(null, 0));
        assertSame(Tuple.EMPTY, Tuple.fromSlice(new Object[] {1, 2}, 2));
        assertSame(Tuple.EMPTY, Tuple.fromSlice(new Object[] {1, 2}, 5));
        assertSame(Tuple.EMPTY, Tuple.ofParts(null, null));
        assertSame(Tuple.EMPTY, Tuple.ofParts(new Object[0], new boolean[0]));

        Tuple t = Tuple.ofParts(new Object[] {1, "a"}, null);
        assertEquals(2, t.size());
        assertArrayEquals(new Object[] {1, "a"}, t.elementsCopy());
        assertEquals(0, Tuple.EMPTY.elementsCopy().length);

        Tuple t2 = Tuple.ofParts(new Object[] {1, Tuple.of(2, 3), 4}, new boolean[] {false, true});
        assertEquals(Tuple.of(1, 2, 3, 4), t2);
        assertEquals(Tuple.of(2, 3, 4), t2.slice(1));
        assertSame(Tuple.EMPTY, t2.slice(4));
        assertSame(t2, t2.slice(0));
    }

    @Test
    public void requireTupleEqualitySameCompareAndIteratorEdgeCases() {
        Tuple a = Tuple.of(1, "x");
        Tuple b = Tuple.of(1, "x");
        Tuple c = Tuple.of(1);
        assertThrows(
                BabbleException.class,
                () -> Tuple.ofParts(new Object[] {"not-a-tuple"}, new boolean[] {true}));

        assertTrue(a.sameTuple(a));
        assertTrue(a.sameTuple(b));
        assertFalse(a.sameTuple(c));
        assertFalse(a.sameTuple(Tuple.of(1, "y")));

        assertEquals(a, a);
        assertEquals(a, b);
        assertNotEquals(a, c);
        assertNotEquals(a, "not-a-tuple");
        assertNotEquals(a, null);

        assertEquals(0, a.compareTo(b));
        assertTrue(c.compareTo(a) < 0);
        assertTrue(a.compareTo(c) > 0);
        assertThrows(BabbleException.class, () -> a.compareTo(null));

        assertThrows(IndexOutOfBoundsException.class, () -> a.get(-1));
        assertThrows(IndexOutOfBoundsException.class, () -> a.get(2));

        Iterator<Object> it = Tuple.of(42).iterator();
        assertTrue(it.hasNext());
        assertEquals(42, it.next());
        assertFalse(it.hasNext());
        assertThrows(NoSuchElementException.class, it::next);
    }
}
