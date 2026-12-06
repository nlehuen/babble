package org.babblelang.tests;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import org.babblelang.runtime.jvm.BabbleException;
import org.babblelang.runtime.jvm.EnumRange;
import org.babblelang.runtime.jvm.EnumRuntime;
import org.babblelang.runtime.jvm.Ranges;
import org.junit.jupiter.api.Test;

/** Direct Java-value unit tests for {@link EnumRange} and {@link EnumRuntime} ({@code BIP056}). */
public class EnumRuntimeTestCase {
    private enum Sample {
        A,
        B,
        C,
        D
    }

    private enum Other {
        A,
        B
    }

    @Test
    void enumRangeContainsAndIterationEdgeCases() {
        List<Sample> all = List.of(Sample.values());
        EnumRange<Sample> r = EnumRange.of(all, 0, 3, true, 2);
        assertEquals(Sample.A, r.start());
        assertEquals(Sample.D, r.end());
        assertFalse(r.isEmpty());
        assertTrue(r.contains(Sample.A));
        assertFalse(r.contains(Sample.B));
        assertTrue(r.contains(Sample.C));
        assertFalse(r.contains(Sample.D));
        assertFalse(r.contains(null));
        assertFalse(r.contains("A"));
        assertFalse(r.contains(Other.A));
        assertFalse(r.containsOrdinal(-1));
        assertFalse(r.containsOrdinal(4));

        assertEquals("(A..D).step(2)", r.toString());
        assertEquals("(A..D).step(2).reversed()", r.reversed().toString());
        assertEquals("A..<C", EnumRange.of(all, 0, 2, false).toString());
        assertEquals("(A..D).reversed()", EnumRange.of(all, 0, 3, true).reversed().toString());
        assertEquals(r.hashCode(), EnumRange.of(all, 0, 3, true, 2).hashCode());

        Iterator<Sample> it = r.iterator();
        assertTrue(it.hasNext());
        assertEquals(Sample.A, it.next());
        assertEquals(Sample.C, it.next());
        assertFalse(it.hasNext());
        assertThrows(NoSuchElementException.class, it::next);

        EnumRange<Sample> empty = EnumRange.of(all, 3, 0, true);
        assertTrue(empty.isEmpty());
        Iterator<Sample> emptyIt = empty.iterator();
        assertFalse(emptyIt.hasNext());
        assertThrows(NoSuchElementException.class, emptyIt::next);

        assertThrows(BabbleException.class, () -> r.step(0));
        assertThrows(BabbleException.class, () -> r.step(-1));
    }

    @Test
    void rangesOfEnumValuesAndCheckUniqueValues() {
        EnumRange<Sample> r = Ranges.ofEnumValues(Sample.A, Sample.C, true);
        assertEquals(Sample.A, r.start());
        assertEquals(Sample.C, r.end());
        assertTrue(r.contains(Sample.B));
        assertThrows(BabbleException.class, () -> Ranges.ofEnumValues(Sample.A, Other.A, true));
        assertThrows(BabbleException.class, () -> Ranges.ofEnumValues("a", "b", true));

        assertDoesNotThrow(() -> EnumRuntime.checkUniqueValues(new Object[] {1, "1", null}));
        BabbleException dup =
                assertThrows(
                        BabbleException.class,
                        () -> EnumRuntime.checkUniqueValues(new Object[] {1, 1L}));
        assertTrue(dup.getMessage().contains("Duplicate enum value: 1"));

        BabbleException instErr = EnumRuntime.cannotInstantiate("Color");
        assertTrue(instErr.getMessage().contains("Cannot instantiate enum: Color"));
    }

    @Test
    void interpretedEnumConstantAndRegisterStaticsJavaApi() {
        var shape =
                new org.babblelang.common.ClassShape(
                        org.babblelang.common.ClassShape.Kind.ENUM,
                        "Sample",
                        new String[] {"name", "ordinal", "value", "pub", "priv"},
                        new int[] {
                            0,
                            0,
                            0,
                            org.babblelang.common.ClassShape.METHOD,
                            org.babblelang.common.ClassShape.METHOD
                                    | org.babblelang.common.ClassShape.PRIVATE
                        },
                        new String[0],
                        new int[0],
                        0,
                        0,
                        new String[] {"values", "valueOf", "fromValue", "A", "ALIAS"},
                        new int[] {
                            org.babblelang.common.ClassShape.METHOD,
                            org.babblelang.common.ClassShape.METHOD,
                            org.babblelang.common.ClassShape.METHOD,
                            0,
                            0
                        },
                        "T_enum",
                        new String[5],
                        new String[5],
                        new org.babblelang.common.ClassShape.ConstructorShape[0]);
        var cls =
                org.babblelang.runtime.jvm.Classes.newClass(
                        shape,
                        null,
                        org.babblelang.runtime.jvm.Arguments.NONE,
                        EnumRuntime.CANNOT_INSTANTIATE,
                        new Object[0],
                        org.babblelang.runtime.jvm.InterpretedInstance::new);
        org.babblelang.runtime.jvm.BabbleFunction fn = (thiz, rt, args, names, site) -> "ok";
        var ec =
                new org.babblelang.runtime.jvm.InterpretedEnumConstant(
                        cls, null, "A", 0, 42, true, new Object[] {null, null, null, fn, fn});
        ec.setCanonicalValues(List.of(ec));
        assertEquals("A", ec.name());
        assertEquals(0, ec.ordinal());
        assertTrue(ec.hasValue());
        assertEquals(42, ec.value());
        assertEquals(42, ec.rawField(2));
        assertSame(ec, ec.face());
        assertThrows(BabbleException.class, () -> ec.initMember(0, "x"));

        // methodOrOverload branches: method, non-method, toString, compareTo, missing
        assertNotNull(ec.methodOrOverload("pub"));
        assertNull(ec.methodOrOverload("name"));
        var toStrFn = (org.babblelang.runtime.jvm.BabbleFunction) ec.methodOrOverload("toString");
        assertEquals("A", toStrFn.invoke(ec, null, new Object[0], null, null));
        var cmpFn = (org.babblelang.runtime.jvm.BabbleFunction) ec.methodOrOverload("compareTo");
        assertEquals(0, cmpFn.invoke(ec, null, new Object[] {ec}, null, null));
        assertThrows(
                BabbleException.class, () -> cmpFn.invoke(ec, null, new Object[0], null, null));
        assertThrows(
                BabbleException.class,
                () -> cmpFn.invoke(ec, null, new Object[] {"not-enum"}, null, null));
        assertNull(ec.methodOrOverload("missing"));

        // getMember / setMember / compareTo edge cases
        assertThrows(BabbleException.class, () -> ec.getMember("priv", false));
        assertNotNull(ec.getMember("priv", true));
        assertThrows(BabbleException.class, () -> ec.getMember("nope", false));
        var boundCmp = (org.babblelang.runtime.jvm.Callable) ec.getMember("compareTo", false);
        assertThrows(BabbleException.class, () -> boundCmp.call(null, new Object[0], null, null));
        assertThrows(
                BabbleException.class, () -> boundCmp.call(null, new Object[] {"x"}, null, null));
        assertThrows(BabbleException.class, () -> ec.setMember("name", "B", false));
        assertThrows(BabbleException.class, () -> ec.setMember("pub", "B", false));
        assertThrows(BabbleException.class, () -> ec.setMember("missing", "B", false));
        assertThrows(BabbleException.class, () -> ec.compareTo(null));

        // EnumRuntime.CANNOT_INSTANTIATE & registerEnumStatics
        assertThrows(
                BabbleException.class,
                () ->
                        EnumRuntime.CANNOT_INSTANTIATE.construct(
                                cls, null, null, new Object[0], null, null));
        EnumRuntime.registerEnumStatics(
                cls,
                List.of(ec),
                new String[] {"A"},
                new String[] {"ALIAS"},
                new int[] {0},
                s -> "A".equals(s) ? ec : null,
                v -> Integer.valueOf(42).equals(v) ? ec : null);
        var valuesFn = (org.babblelang.runtime.jvm.Callable) cls.getMember("values", false);
        assertEquals(List.of(ec), valuesFn.call(null, new Object[0], null, null));
        var valueOfFn = (org.babblelang.runtime.jvm.Callable) cls.getMember("valueOf", false);
        assertSame(ec, valueOfFn.call(null, new Object[] {"A"}, null, null));
        assertNull(valueOfFn.call(null, new Object[0], null, null));
        assertNull(valueOfFn.call(null, new Object[] {99}, null, null));
        var fromValFn = (org.babblelang.runtime.jvm.Callable) cls.getMember("fromValue", false);
        assertSame(ec, fromValFn.call(null, new Object[] {42}, null, null));
        assertNull(fromValFn.call(null, new Object[0], null, null));
    }
}
