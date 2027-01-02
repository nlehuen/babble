package org.babblelang.runtime.jvm;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/** Verifies compile-time JDK mismatch warnings in {@link Launcher} ({@code BIP054-D7}). */
public class ProgramIndexAndLauncherTestCase {
    @Test
    public void warnsOnlyWhenJarJdkDiffersFromRunningJdk() {
        ProgramIndex mismatch = new ProgramIndex("main.ba", null, Map.of(), null, 21);
        StringWriter err = new StringWriter();
        Launcher launcher = new Launcher(mismatch, null, new StringWriter(), List.of());
        launcher.run(new PrintWriter(err, true));
        // main module missing stops before running; invoke warnOnJdkMismatch directly.
        err.getBuffer().setLength(0);
        // Ensure errOut is attached cleanly by calling package-private check after run().
        launcher.warnOnJdkMismatch(25);
        Assertions.assertTrue(
                err.toString().contains("Warning: jar was compiled with JDK 21, running on JDK 25"),
                err.toString());

        err.getBuffer().setLength(0);
        launcher.warnOnJdkMismatch(21);
        Assertions.assertEquals("", err.toString());

        ProgramIndex unknown = new ProgramIndex("main.ba", null, Map.of(), null, 0);
        Launcher unknownLauncher = new Launcher(unknown, null, new StringWriter(), List.of());
        unknownLauncher.run(new PrintWriter(err, true));
        err.getBuffer().setLength(0);
        unknownLauncher.warnOnJdkMismatch(25);
        Assertions.assertEquals("", err.toString());
    }
}
