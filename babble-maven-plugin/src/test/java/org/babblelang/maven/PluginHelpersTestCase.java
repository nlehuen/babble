package org.babblelang.maven;

import static org.junit.jupiter.api.Assertions.*;

import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.runtime.jvm.ProgramIndex;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Unit tests for {@code babble-maven-plugin} discovery, classloader isolation, and manifests. */
class PluginHelpersTestCase {

    @Test
    void sourceDiscoveryRespectsIncludesExcludesAndSortsDeterministically(@TempDir Path dir)
            throws Exception {
        Files.createDirectories(dir.resolve("sub/nested"));
        Files.writeString(dir.resolve("z.ba"), "1");
        Files.writeString(dir.resolve("a.ba"), "2");
        Files.writeString(dir.resolve("sub/b.ba"), "3");
        Files.writeString(dir.resolve("sub/nested/skip.ba"), "4");
        Files.writeString(dir.resolve("sub/readme.txt"), "text");

        assertEquals(
                List.of("a.ba", "sub/b.ba", "sub/nested/skip.ba", "z.ba"),
                SourceDiscovery.discover(dir, null, null));
        assertEquals(
                List.of("a.ba", "sub/b.ba", "z.ba"),
                SourceDiscovery.discover(dir, List.of("**/*.ba"), List.of("**/skip.ba")));
        assertEquals(
                List.of("sub/b.ba"), SourceDiscovery.discover(dir, List.of("sub/*.ba"), List.of()));
    }

    @Test
    void filteredParentExposesBabbleRuntimeButHidesPluginInternals(@TempDir Path dir)
            throws Exception {
        try (URLClassLoader loader = ProjectClassLoaderFactory.create(List.of(dir))) {
            assertSame(
                    ProgramIndex.class,
                    loader.loadClass("org.babblelang.runtime.jvm.ProgramIndex"));
            assertThrows(
                    ClassNotFoundException.class,
                    () -> loader.loadClass("org.antlr.v4.runtime.CharStreams"));
            assertThrows(
                    ClassNotFoundException.class,
                    () -> loader.loadClass("org.objectweb.asm.ClassWriter"));
        }
    }

    @Test
    void classpathFingerprintIgnoresBabbleOutputClassesButDetectsJavaChanges(@TempDir Path dir)
            throws Exception {
        Path classesDir = dir.resolve("classes");
        Files.createDirectories(classesDir.resolve("demo"));
        Files.createDirectories(classesDir.resolve("babble"));
        Files.write(classesDir.resolve("demo/App.class"), new byte[] {1, 2, 3});

        String fp1 = ProjectClassLoaderFactory.fingerprintClasspath(List.of(classesDir));
        Files.write(classesDir.resolve("babble/mod$ba.class"), new byte[] {4, 5, 6});
        String fp2 = ProjectClassLoaderFactory.fingerprintClasspath(List.of(classesDir));
        assertEquals(fp1, fp2, "babble/** outputs must not invalidate classpath fingerprint");

        Files.write(classesDir.resolve("demo/App.class"), new byte[] {1, 2, 3, 4});
        String fp3 = ProjectClassLoaderFactory.fingerprintClasspath(List.of(classesDir));
        assertNotEquals(fp1, fp3, "Java class edit must invalidate classpath fingerprint");
    }

    @Test
    void manifestRoundTripOutputChecksAndStalePruning(@TempDir Path dir) throws Exception {
        Path outDir = dir.resolve("classes");
        Path manifestFile = dir.resolve("status/compile-manifest.properties");
        Path cls1 = outDir.resolve("babble/a$ba.class");
        Path cls2 = outDir.resolve("babble/sub/b$ba.class");
        Path idx = outDir.resolve(ProgramIndex.RESOURCE);
        Files.createDirectories(cls2.getParent());
        Files.write(cls1, new byte[] {1});
        Files.write(cls2, new byte[] {2});
        Files.writeString(idx, "1\n\n\n\n");

        CompileManifest manifest =
                new CompileManifest(
                        CompileManifest.SCHEMA_VERSION,
                        "1.0-SNAPSHOT",
                        2,
                        false,
                        true,
                        true,
                        "a.ba",
                        "sfp",
                        "cfp",
                        Map.of("a.ba", "h1", "sub/b.ba", "h2"),
                        Set.of("babble/a$ba.class", "babble/sub/b$ba.class"));
        manifest.write(manifestFile);

        CompileManifest loaded = CompileManifest.read(manifestFile);
        assertNotNull(loaded);
        assertTrue(manifest.matchesInputs(loaded));
        assertTrue(loaded.outputsExist(outDir));

        CompileManifest.pruneFiles(outDir, Set.of("babble/sub/b$ba.class"));
        assertFalse(Files.exists(cls2));
        assertFalse(Files.exists(cls2.getParent()), "empty subdirectory should be removed");
        assertFalse(loaded.outputsExist(outDir), "missing emitted class must fail outputsExist");
        assertTrue(Files.exists(cls1));
    }
}
