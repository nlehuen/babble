package org.babblelang.tests;

import static org.junit.jupiter.api.Assertions.*;

import java.util.AbstractCollection;
import java.util.AbstractMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.IntersectionType;
import org.babblelang.analysis.model.OpenCollectionSpec;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.types.OpenCollectionCapRules;
import org.babblelang.runtime.jvm.CollectionEquality;
import org.babblelang.runtime.jvm.OpenCollectionBridges;
import org.babblelang.runtime.jvm.natives.java.JavaObject;
import org.junit.jupiter.api.Test;

/**
 * Focused Java-value unit tests for {@link OpenCollectionSpec}, {@link OpenCollectionCapRules}, and
 * {@link OpenCollectionBridges}.
 */
class OpenCollectionBridgesTestCase {

    private static boolean rawEquals(Object lhs, Object rhs) {
        return lhs.equals(rhs);
    }

    @Test
    void testOpenCollectionSpecLookupsAndNullGuards() {
        assertNull(OpenCollectionSpec.byKeyword(null));
        assertNull(OpenCollectionSpec.byKeyword("array"));
        assertNull(OpenCollectionSpec.byExportName(null));
        assertNull(OpenCollectionSpec.byExportName("Unknown"));
        assertNull(OpenCollectionSpec.byJavaInterface(null));
        assertNull(OpenCollectionSpec.byJavaInterface(CharSequence.class));
        assertNull(OpenCollectionSpec.forTargetJavaType(null));
        assertNull(OpenCollectionSpec.forTargetJavaType(String.class));

        for (OpenCollectionSpec spec : OpenCollectionSpec.values()) {
            assertSame(spec, OpenCollectionSpec.byKeyword(spec.keyword));
            assertSame(spec, OpenCollectionSpec.byExportName(spec.exportName));
            assertSame(spec, OpenCollectionSpec.byJavaInterface(spec.javaInterface));
            assertSame(spec, OpenCollectionSpec.forTargetJavaType(spec.javaInterface));
            assertTrue(spec.isSubSpecOf(spec));
        }
        assertTrue(OpenCollectionSpec.SORTEDSET.isSubSpecOf(OpenCollectionSpec.SET));
        assertTrue(OpenCollectionSpec.SORTEDMAP.isSubSpecOf(OpenCollectionSpec.MAP));
        assertFalse(OpenCollectionSpec.LIST.isSubSpecOf(OpenCollectionSpec.SET));
        assertFalse(OpenCollectionSpec.isClosedBuiltinType(null));
        assertTrue(OpenCollectionSpec.isClosedBuiltinType("array"));
        assertFalse(OpenCollectionSpec.isClosedBuiltinType("list"));
    }

    @Test
    void testOpenCollectionCapRulesDefensiveGuards() {
        assertNull(
                OpenCollectionCapRules.checkMutTransfer(null, Capability.MUT_BORROWED, Type.INT));
        assertNull(OpenCollectionCapRules.checkMutTransfer(Type.INT, null, Type.INT));
        assertNull(
                OpenCollectionCapRules.checkMutTransfer(
                        Type.INT, Capability.CONST_BORROWED, Type.INT));
        assertNull(
                OpenCollectionCapRules.checkMutTransfer(
                        Type.ERROR, Capability.MUT_BORROWED, Type.INT));
        assertNull(
                OpenCollectionCapRules.checkMutTransfer(
                        Type.INT, Capability.MUT_BORROWED, Type.ERROR));
        assertNull(
                OpenCollectionCapRules.checkMutTransfer(
                        Type.NOTHING, Capability.MUT_BORROWED, Type.INT));
        assertNull(OpenCollectionCapRules.checkDirectChangingCall(null, "add"));
        assertNull(OpenCollectionCapRules.checkDirectChangingCall(Type.INT, null));
        assertFalse(OpenCollectionCapRules.hasOpenCollectionSupertype(Type.INT));
        assertFalse(
                OpenCollectionCapRules.hasOpenCollectionSupertype(
                        IntersectionType.of(List.of(Type.INT, Type.STRING))));
    }

    @Test
    void testBlockedReadOnlyMutatorMasks() {
        int all =
                OpenCollectionBridges.MASK_LIST
                        | OpenCollectionBridges.MASK_SET
                        | OpenCollectionBridges.MASK_SORTEDSET
                        | OpenCollectionBridges.MASK_MAP
                        | OpenCollectionBridges.MASK_SORTEDMAP
                        | OpenCollectionBridges.MASK_ENTRY;
        assertTrue(OpenCollectionBridges.isBlockedReadOnlyMutator(all, "setValue", 1));
        assertFalse(OpenCollectionBridges.isBlockedReadOnlyMutator(all, "setValue", 2));
        assertFalse(OpenCollectionBridges.isBlockedReadOnlyMutator(all, "size", 0));
        assertFalse(OpenCollectionBridges.isBlockedReadOnlyMutator(0, "add", 1));

        assertSame(List.class, OpenCollectionSpec.LIST.javaInterface);
        assertSame(Set.class, OpenCollectionSpec.SET.javaInterface);
        assertSame(SortedSet.class, OpenCollectionSpec.SORTEDSET.javaInterface);
        assertSame(Map.class, OpenCollectionSpec.MAP.javaInterface);
        assertSame(SortedMap.class, OpenCollectionSpec.SORTEDMAP.javaInterface);
        assertSame(Map.Entry.class, OpenCollectionSpec.ENTRY.javaInterface);
    }

    @Test
    void testCollectionEqualityAndJavaObjectAndSetBridges() {
        assertTrue(CollectionEquality.isByContents(List.of(CharSequence.class, Set.class)));
        assertFalse(CollectionEquality.isByContents(List.of(CharSequence.class, Runnable.class)));

        Map.Entry<String, Integer> e1 = new AbstractMap.SimpleImmutableEntry<>("k", 1);
        Map.Entry<String, Integer> e2 = new AbstractMap.SimpleImmutableEntry<>("k", 2);
        assertTrue(CollectionEquality.equal(e1, new AbstractMap.SimpleImmutableEntry<>("k", 1)));
        assertFalse(CollectionEquality.equal(e1, e2));
        assertFalse(CollectionEquality.equal(e1, "notEntry"));
        assertEquals(e1.hashCode(), CollectionEquality.hash(e1));
        assertEquals(0, CollectionEquality.hash("plain"));
        assertEquals("k=1", CollectionEquality.format(e1));
        assertEquals("plain", CollectionEquality.format("plain"));

        Map<Object, Object> selfMap = new LinkedHashMap<>();
        selfMap.put(selfMap, selfMap);
        assertEquals("{(this Map)=(this Map)}", CollectionEquality.format(selfMap));

        Map<String, Object> mNull = new LinkedHashMap<>();
        mNull.put("a", null);
        Map<String, Object> mOther = new LinkedHashMap<>();
        mOther.put("b", null);
        assertFalse(CollectionEquality.equal(mNull, mOther));

        JavaObject jo = JavaObject.of("abc");
        assertTrue(rawEquals(jo, jo));
        assertTrue(rawEquals(jo, "abc"));
        assertFalse(rawEquals(jo, null));
        assertFalse(rawEquals(jo, "xyz"));
        assertEquals("abc".hashCode(), jo.hashCode());
        assertEquals("abc", jo.toString());

        AbstractCollection<Integer> stubborn =
                new AbstractCollection<>() {
                    @Override
                    public Iterator<Integer> iterator() {
                        return List.of(1, 2).iterator();
                    }

                    @Override
                    public int size() {
                        return 2;
                    }

                    @Override
                    public boolean remove(Object o) {
                        return false;
                    }
                };
        assertFalse(OpenCollectionBridges.setRemoveAll(stubborn, List.of(1)));
        assertFalse(OpenCollectionBridges.setRetainAll(stubborn, List.of(2)));
    }
}
