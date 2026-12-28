package org.babblelang.runtime.jvm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.babblelang.runtime.tensor.Tensor;
import org.junit.jupiter.api.Test;

/**
 * Laws of the {@code bounded|<display>|<base>:<lo>..<hi>;...} runtime descriptor ({@code
 * BIP047-I7}): {@code is} needs the exact boxed kind and a value inside the intervals, {@code as}
 * widens integral values first and then checks, and a bounded parameter never accepts every value
 * of a Java parameter class.
 */
class BoundedScalarTypesTestCase {
    private static final String POS = "bounded|int(> 0, != 5)|int:1..4;6..2147483647";

    @Test
    void typeTestsNeedTheExactKindAndInBoundsValue() {
        assertTrue(Types.matches(1, POS));
        assertTrue(Types.matches(6, POS));
        assertFalse(Types.matches(5, POS));
        assertFalse(Types.matches(0, POS));
        assertFalse(Types.matches((byte) 1, POS));
        assertFalse(Types.matches(1L, POS));
        assertFalse(Types.matches(null, POS));
        assertFalse(Types.matches("1", POS));
        assertTrue(Types.matches('q', "bounded|char('a'..'z')|char:97..122"));
        assertFalse(Types.matches('Q', "bounded|char('a'..'z')|char:97..122"));
        assertTrue(Types.matches((short) -3, "bounded|short(< 0)|short:-32768..-1"));
        assertTrue(Types.matches((byte) 3, "bounded|byte(>= 0)|byte:0..127"));
        assertTrue(
                Types.matches(
                        Long.MAX_VALUE,
                        "bounded|long(== 9223372036854775807L)|long:9223372036854775807..9223372036854775807"));
    }

    @Test
    void castsWidenIntegralValuesThenCheckTheBounds() {
        assertEquals(1, Types.check((byte) 1, POS));
        assertEquals(Integer.class, Types.check((byte) 1, POS).getClass());
        assertEquals(7, Types.check(7, POS));
        BabbleException e = assertThrows(BabbleException.class, () -> Types.check((byte) -1, POS));
        assertEquals("Type error: expected int(> 0, != 5), got byte", e.getMessage());
        assertThrows(BabbleException.class, () -> Types.check(5, POS));
        assertThrows(BabbleException.class, () -> Types.check(1.0, POS));
        assertThrows(BabbleException.class, () -> Types.check(null, POS));
        assertEquals(3L, Types.check(3, "bounded|long(> 0L)|long:1..9223372036854775807"));
    }

    @Test
    void boundedParametersNeverAcceptWholeJavaParameterClasses() {
        assertFalse(Types.canAcceptJavaParamClass(POS, int.class));
        assertTrue(Types.canAcceptJavaParamClass("int|int|", int.class));
    }

    @Test
    void malformedBoundedDescriptorsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> Types.parse("bounded|int(> 0)|1..2"));
        assertThrows(
                IllegalArgumentException.class, () -> Types.parse("bounded|float(> 0)|float:1..2"));
    }

    @Test
    void descriptorParsingDescribeAndJavaParamAcceptance() {
        assertTrue(Types.canAcceptJavaParamClass("nullable_any|any?|", String.class));
        assertTrue(Types.canAcceptJavaParamClass("tuple|()|", Tuple.class));
        assertFalse(Types.canAcceptJavaParamClass("tuple|()|", String.class));
        assertTrue(Types.canAcceptJavaParamClass("slice|slice|", Slice.class));
        assertFalse(Types.canAcceptJavaParamClass("slice|slice|", String.class));
        assertTrue(Types.canAcceptJavaParamClass("tensor|tensor|*", Tensor.class));
        assertFalse(Types.canAcceptJavaParamClass("tensor|tensor|*", String.class));
        assertTrue(Types.canAcceptJavaParamClass("tensor|tensor|", Tensor.class));
        assertTrue(Types.canAcceptJavaParamClass("flagset|flagset of P|P", BabbleFlagSet.class));
        assertFalse(Types.canAcceptJavaParamClass("flagset|flagset of P|P", String.class));

        assertEquals("float16", Types.describe(Float16.fromFloat(1.5f)));
        assertEquals("bfloat16", Types.describe(BFloat16.fromFloat(2.0f)));
        assertEquals("slice of int", Types.describe(Slice.ofArray(new int[] {1, 2})));

        assertThrows(IllegalArgumentException.class, () -> Types.parse("malformed"));
        assertThrows(IllegalArgumentException.class, () -> Types.parse("onlyone|pipe"));
        assertThrows(IllegalArgumentException.class, () -> Types.parse("bogus|x|y"));
        assertThrows(IllegalArgumentException.class, () -> Types.parse("tensor|t|float"));
        assertThrows(IllegalArgumentException.class, () -> Types.parse("tensor|t|:2:1,2"));
        assertThrows(IllegalArgumentException.class, () -> Types.parse("tensor|t|float:2:1"));
        assertThrows(
                IllegalArgumentException.class,
                () -> Types.parse("java|Missing|no.such.MissingClass"));
    }
}
