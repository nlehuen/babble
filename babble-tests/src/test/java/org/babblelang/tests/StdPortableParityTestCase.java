package org.babblelang.tests;

import java.util.List;
import org.babblelang.analysis.CompilationTarget;
import org.babblelang.engine.ClassPathModuleSource;
import org.babblelang.engine.MapModuleSource;
import org.babblelang.engine.ModuleId;
import org.babblelang.engine.StdModuleSource;
import org.babblelang.tests.batest.BatestTestCase;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Verifies {@code forcePortable = true} stdlib overlay selection ({@code BIP051-D18}). Full 4-mode
 * behavioral parity across every {@code babble-tests/src/test/batest/std/*.batest.md} spec runs
 * directly in {@link BatestTestCase} (under both default JVM overlays and {@code [portable]}).
 */
public class StdPortableParityTestCase {
    private static final ClassPathModuleSource EMBEDDED_STD =
            new ClassPathModuleSource(
                    StdModuleSource.class.getClassLoader(), StdModuleSource.STD_RESOURCE_PREFIX);

    @Test
    public void forcePortableSelectsBaseBaOverJvmOverlays() throws Exception {
        StdModuleSource jvm =
                new StdModuleSource(
                        new MapModuleSource(),
                        List.of(),
                        EMBEDDED_STD,
                        CompilationTarget.JVM,
                        true,
                        false);
        StdModuleSource portable =
                new StdModuleSource(
                        new MapModuleSource(),
                        List.of(),
                        EMBEDDED_STD,
                        CompilationTarget.JVM,
                        true,
                        true);

        for (String mod :
                List.of(
                        "std/math",
                        "std/collections",
                        "std/io",
                        "std/net",
                        "std/sys",
                        "std/time")) {
            ModuleId jvmId = jvm.resolve(mod, null);
            ModuleId portableId = portable.resolve(mod, null);
            Assertions.assertEquals(mod + ".jvm.ba", jvm.embeddedStdPathOf(jvmId));
            Assertions.assertEquals(mod + ".ba", portable.embeddedStdPathOf(portableId));
        }
        Assertions.assertTrue(BatestTestCase.isPortableStdFile("std/std_math.batest.md"));
        Assertions.assertFalse(
                BatestTestCase.isPortableStdFile("std/jvm/std_jvm_overlays.batest.md"));
        Assertions.assertFalse(BatestTestCase.isPortableStdFile("primitives/ints.batest.md"));
    }
}
