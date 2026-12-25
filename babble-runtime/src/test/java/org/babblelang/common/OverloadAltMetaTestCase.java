package org.babblelang.common;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class OverloadAltMetaTestCase {

    @Test
    void fnDescriptorArityMatching() {
        assertTrue(OverloadAltMeta.descriptorAccepts("fn|(): int|", "fn|(): string|"));
        assertTrue(OverloadAltMeta.descriptorAccepts("fn|(string): int|", "fn|(int): double|"));
        assertTrue(
                OverloadAltMeta.descriptorAccepts(
                        "fn|(fn (): int, int): int|", "fn|(string, bool): void|"));
        assertFalse(OverloadAltMeta.descriptorAccepts("fn|(): int|", "fn|(string): int|"));
        assertFalse(OverloadAltMeta.descriptorAccepts("fn|(string): int|", "fn|(): int|"));
        assertFalse(OverloadAltMeta.descriptorAccepts("fn|(int, int): int|", "fn|(int): int|"));
        assertFalse(OverloadAltMeta.descriptorAccepts("fn|malformed|", "fn|(): int|"));
        assertFalse(OverloadAltMeta.descriptorAccepts("fn|(unclosed|", "fn|(): int|"));
        assertFalse(OverloadAltMeta.descriptorAccepts("fn|(): int|", "int|int|"));
    }
}
