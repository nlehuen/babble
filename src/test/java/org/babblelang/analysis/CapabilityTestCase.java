package org.babblelang.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Unit tests for {@link Capability} 2x3 value type ({@code BIP053-I1}). */
class CapabilityTestCase {
    @Test
    void allSixCapabilitiesExposeCorrectPredicates() {
        assertTrue(Capability.CONST_UNIQUE.isConst());
        assertFalse(Capability.CONST_UNIQUE.isMut());
        assertTrue(Capability.CONST_UNIQUE.isUnique());
        assertFalse(Capability.CONST_UNIQUE.isBorrowed());
        assertFalse(Capability.CONST_UNIQUE.isShared());

        assertTrue(Capability.MUT_UNIQUE.isMut());
        assertTrue(Capability.MUT_UNIQUE.isUnique());

        assertTrue(Capability.CONST_BORROWED.isConst());
        assertTrue(Capability.CONST_BORROWED.isBorrowed());

        assertTrue(Capability.MUT_BORROWED.isMut());
        assertTrue(Capability.MUT_BORROWED.isBorrowed());

        assertTrue(Capability.CONST_SHARED.isConst());
        assertTrue(Capability.CONST_SHARED.isShared());

        assertTrue(Capability.MUT_SHARED.isMut());
        assertTrue(Capability.MUT_SHARED.isShared());
    }

    @Test
    void ofTypeMapsFrozenToConstSharedAndOthersToDefault() {
        assertEquals(Capability.CONST_SHARED, Capability.ofType(new Type.Frozen(Type.INT)));
        assertEquals(Capability.DEFAULT, Capability.ofType(Type.INT));
        assertEquals(Capability.DEFAULT, Capability.ofType(null));
    }

    @Test
    void ofParamModifiersCoversAllCombinations() {
        assertEquals(Capability.CONST_BORROWED, Capability.ofParamModifiers(false, false, false));
        assertEquals(Capability.MUT_BORROWED, Capability.ofParamModifiers(true, false, false));
        assertEquals(Capability.CONST_SHARED, Capability.ofParamModifiers(false, true, false));
        assertEquals(Capability.MUT_SHARED, Capability.ofParamModifiers(true, true, false));
        assertEquals(Capability.MUT_UNIQUE, Capability.ofParamModifiers(false, false, true));
        assertEquals(Capability.MUT_UNIQUE, Capability.ofParamModifiers(true, false, true));
    }
}
