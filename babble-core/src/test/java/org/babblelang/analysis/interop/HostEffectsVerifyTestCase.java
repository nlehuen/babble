package org.babblelang.analysis.interop;

import java.util.Set;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * The host's {@code babble.verify} setting reaches the analysis per engine: one JVM compiles script
 * after script, each engine with its own binding (BIP010 §7.6).
 */
public class HostEffectsVerifyTestCase {
    @Test
    public void hostSettingWinsAndSurvivesCopies() {
        HostEffects on = HostEffects.DEFAULT.withVerify(true);
        HostEffects off = HostEffects.DEFAULT.withVerify(false);
        Assertions.assertTrue(on.verify());
        Assertions.assertFalse(off.verify());
        Assertions.assertTrue(on.withHostBindings(Set.of("x")).verify());
        Assertions.assertFalse(
                off.withHostBindings(Set.of("x")).withHostBindings(Set.of()).verify());
        Assertions.assertSame(on, on.withVerify(true));
        // The shared default is never changed by a copy.
        Assertions.assertEquals(Boolean.getBoolean("babble.verify"), HostEffects.DEFAULT.verify());
    }
}
