package org.babblelang.runtime.jvm;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Method;
import java.util.List;
import org.babblelang.common.ClassShape;
import org.junit.jupiter.api.Test;

/**
 * Package-level Java-value unit tests for {@link ErrorFormat}, {@link Members}, and {@link
 * OpenCollectionBridges} defensive branches ({@code SHARED_RUNTIME}).
 */
class ErrorFormatBuiltinNameTestCase {

    @Test
    void testBuiltinValueNamesAcrossPrimitivesArraysAndRanges() {
        assertNull(ErrorFormat.builtinValueName(null));
        assertNull(ErrorFormat.builtinValueName(""));
        assertNull(ErrorFormat.builtinValueName("com.example.Custom"));
        assertNull(ErrorFormat.builtinValueName("[Lcom.example.Custom;"));
        assertNull(ErrorFormat.builtinValueName("[[Lcom.example.Custom;"));

        assertEquals("array of byte", ErrorFormat.builtinValueName("[B"));
        assertEquals("array of short", ErrorFormat.builtinValueName("[S"));
        assertEquals("array of int", ErrorFormat.builtinValueName("[I"));
        assertEquals("array of long", ErrorFormat.builtinValueName("[J"));
        assertEquals("array of float", ErrorFormat.builtinValueName("[F"));
        assertEquals("array of double", ErrorFormat.builtinValueName("[D"));
        assertEquals("array of bool", ErrorFormat.builtinValueName("[Z"));
        assertEquals("array of char", ErrorFormat.builtinValueName("[C"));
        assertEquals("array of string", ErrorFormat.builtinValueName("[Ljava.lang.String;"));
        assertEquals("array of any", ErrorFormat.builtinValueName("[Ljava.lang.Object;"));
        assertEquals(
                "array of float16",
                ErrorFormat.builtinValueName("[Lorg.babblelang.runtime.jvm.Float16;"));
        assertEquals(
                "array of bfloat16",
                ErrorFormat.builtinValueName("[Lorg.babblelang.runtime.jvm.BFloat16;"));
        assertEquals(
                "array of tensor",
                ErrorFormat.builtinValueName("[Lorg.babblelang.runtime.tensor.Tensor;"));
        assertEquals("array of (array of int)", ErrorFormat.builtinValueName("[[I"));

        assertEquals("byte", ErrorFormat.builtinValueName("java.lang.Byte"));
        assertEquals("short", ErrorFormat.builtinValueName("java.lang.Short"));
        assertEquals("int", ErrorFormat.builtinValueName("java.lang.Integer"));
        assertEquals("long", ErrorFormat.builtinValueName("java.lang.Long"));
        assertEquals("float16", ErrorFormat.builtinValueName("org.babblelang.runtime.jvm.Float16"));
        assertEquals(
                "bfloat16", ErrorFormat.builtinValueName("org.babblelang.runtime.jvm.BFloat16"));
        assertEquals("float", ErrorFormat.builtinValueName("java.lang.Float"));
        assertEquals("double", ErrorFormat.builtinValueName("java.lang.Double"));
        assertEquals("bool", ErrorFormat.builtinValueName("java.lang.Boolean"));
        assertEquals("char", ErrorFormat.builtinValueName("java.lang.Character"));
        assertEquals("string", ErrorFormat.builtinValueName("java.lang.String"));
        assertEquals(
                "tensor", ErrorFormat.builtinValueName("org.babblelang.runtime.tensor.Tensor"));
        assertEquals("range", ErrorFormat.builtinValueName(IntRange.class.getName()));

        assertEquals(0, ErrorFormat.deepHashCode(null));
        assertEquals(
                java.util.Arrays.hashCode(new char[] {'a'}),
                ErrorFormat.deepHashCode(new char[] {'a'}));
        assertEquals("null", ErrorFormat.deepToString(null));
        assertEquals("[a]", ErrorFormat.deepToString(new Object[] {"a"}));
    }

    @Test
    void testTryInvokeFaceAndSyntheticMemberArityChecks() throws Exception {
        Method toStringMethod = Object.class.getMethod("toString");
        assertSame(
                OpenCollectionBridges.NOT_HANDLED,
                OpenCollectionBridges.tryInvokeFace(null, "plain", toStringMethod, null));

        ClassShape shape =
                new ClassShape(
                        ClassShape.Kind.CLASS,
                        "Plain",
                        new String[0],
                        new int[0],
                        new String[0],
                        new int[0],
                        0,
                        0,
                        new String[0],
                        new int[0],
                        "test#Plain",
                        new String[0],
                        new String[0],
                        null);
        BabbleClass plainCls = new BabbleClass(shape, null, null, null, new Object[0], null);
        InterpretedInstance plainInst = new InterpretedInstance(plainCls, null);
        assertSame(
                OpenCollectionBridges.NOT_HANDLED,
                OpenCollectionBridges.tryInvokeFace(null, plainInst, toStringMethod, null));

        Callable rmAt =
                (Callable)
                        Members.select(new java.util.ArrayList<>(List.of("a")), "removeAt", "xs");
        assertThrows(BabbleException.class, () -> rmAt.call(null, new Object[0], null, null));
        assertThrows(
                BabbleException.class,
                () -> rmAt.call(null, new Object[] {0}, new String[] {"i"}, null));
        assertThrows(
                BabbleException.class, () -> rmAt.call(null, new Object[] {"bad"}, null, null));

        List<Integer> sample = List.of(1, 2);
        Callable toArr = Members.syntheticCollectionMember(sample, "toArray");
        Callable eq = Members.syntheticCollectionMember(sample, "equals");
        Callable hc = Members.syntheticCollectionMember(sample, "hashCode");
        Callable ts = Members.syntheticCollectionMember(sample, "toString");
        assertNull(Members.syntheticCollectionMember(sample, "unknown"));
        assertNull(Members.syntheticCollectionMember("plain", "equals"));
        assertThrows(BabbleException.class, () -> toArr.call(null, new Object[] {1}, null, null));
        assertThrows(BabbleException.class, () -> eq.call(null, new Object[0], null, null));
        assertThrows(
                BabbleException.class,
                () -> eq.call(null, new Object[] {sample}, new String[] {"o"}, null));
        assertThrows(BabbleException.class, () -> hc.call(null, new Object[] {1}, null, null));
        assertThrows(BabbleException.class, () -> ts.call(null, new Object[] {1}, null, null));
    }
}
