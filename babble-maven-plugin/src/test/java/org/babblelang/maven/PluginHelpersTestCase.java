package org.babblelang.maven;

import static org.junit.jupiter.api.Assertions.*;

import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.compiler.AotResult;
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
                    () -> loader.loadClass("org.babblelang.parser.AstParser"));
            assertThrows(
                    ClassNotFoundException.class,
                    () -> loader.loadClass("org.babblelang.backend.jvm.JvmCompiler"));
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
    void manifestV2RoundTripReverseClosureAndOrphanPruning(@TempDir Path dir) throws Exception {
        Path outDir = dir.resolve("classes");
        Path manifestFile = dir.resolve("status/compile-manifest.properties");
        for (String rel :
                List.of(
                        "babble/base$ba.class",
                        "babble/mid$ba.class",
                        "babble/top$ba.class",
                        "babble/sibling$ba.class",
                        "babble/std/helper$ba.class",
                        ProgramIndex.RESOURCE)) {
            Path p = outDir.resolve(rel);
            Files.createDirectories(p.getParent());
            Files.write(p, new byte[] {1});
        }

        Map<String, CompileManifest.ModuleRecord> records =
                Map.of(
                        "base.ba",
                        new CompileManifest.ModuleRecord(
                                "base.ba",
                                "base.ba",
                                "babble.base$ba",
                                List.of("factor"),
                                Set.of(),
                                Set.of("babble/base$ba.class")),
                        "mid.ba",
                        new CompileManifest.ModuleRecord(
                                "mid.ba",
                                "mid.ba",
                                "babble.mid$ba",
                                List.of("scale"),
                                Set.of("base.ba"),
                                Set.of("babble/mid$ba.class")),
                        "top.ba",
                        new CompileManifest.ModuleRecord(
                                "top.ba",
                                "top.ba",
                                "babble.top$ba",
                                List.of("run"),
                                Set.of("mid.ba", "std/helper.ba"),
                                Set.of("babble/top$ba.class")),
                        "sibling.ba",
                        new CompileManifest.ModuleRecord(
                                "sibling.ba",
                                "sibling.ba",
                                "babble.sibling$ba",
                                List.of("other"),
                                Set.of(),
                                Set.of("babble/sibling$ba.class")),
                        "std/helper.ba",
                        new CompileManifest.ModuleRecord(
                                "std/helper.ba",
                                "std/helper.ba",
                                "babble.std.helper$ba",
                                List.of("h"),
                                Set.of(),
                                Set.of("babble/std/helper$ba.class")));

        Map<String, String> hashes =
                Map.of("base.ba", "h1", "mid.ba", "h2", "top.ba", "h3", "sibling.ba", "h4");
        CompileManifest prev =
                new CompileManifest(
                        CompileManifest.SCHEMA_VERSION,
                        "1.0-SNAPSHOT",
                        2,
                        false,
                        true,
                        true,
                        "",
                        "sfp",
                        "cfp",
                        hashes,
                        records);
        prev.write(manifestFile);

        CompileManifest loaded = CompileManifest.read(manifestFile);
        assertNotNull(loaded);
        assertEquals(records.keySet(), loaded.modules.keySet());
        assertEquals(
                Set.of("mid.ba", "std/helper.ba"), loaded.modules.get("top.ba").dependencies());

        List<String> allSources = List.of("base.ba", "mid.ba", "sibling.ba", "top.ba");

        // Unchanged -> UP_TO_DATE
        CompileManifest.BuildPlan upToDate = CompileManifest.plan(loaded, prev, allSources, outDir);
        assertEquals(CompileManifest.PlanKind.UP_TO_DATE, upToDate.kind());

        // Edit base.ba -> reverse transitive closure hits base.ba, mid.ba, top.ba; sibling
        // survives!
        CompileManifest editedBase =
                new CompileManifest(
                        CompileManifest.SCHEMA_VERSION,
                        "1.0-SNAPSHOT",
                        2,
                        false,
                        true,
                        true,
                        "",
                        "sfp",
                        "cfp",
                        Map.of(
                                "base.ba",
                                "h1-new",
                                "mid.ba",
                                "h2",
                                "top.ba",
                                "h3",
                                "sibling.ba",
                                "h4"),
                        Map.of());
        CompileManifest.BuildPlan partial =
                CompileManifest.plan(loaded, editedBase, allSources, outDir);
        assertEquals(CompileManifest.PlanKind.PARTIAL_RECOMPILE, partial.kind());
        assertEquals(List.of("base.ba", "mid.ba", "top.ba"), partial.dirtySources());
        assertTrue(partial.survivingModules().containsKey("sibling.ba"));
        assertFalse(partial.filesToPrune().contains("babble/sibling$ba.class"));
        assertTrue(partial.filesToPrune().contains("babble/top$ba.class"));

        // Orphan pruning: if top.ba no longer imports std/helper.ba, std/helper.ba is pruned!
        ProgramIndex partialIdx =
                new ProgramIndex(
                        null,
                        null,
                        Map.of(
                                "top.ba",
                                new ProgramIndex.Entry(
                                        "top.ba", "top.ba", "babble.top$ba", new String[] {"run"})),
                        null);
        AotResult partialRes =
                new AotResult(
                        partialIdx,
                        1,
                        Map.of("top.ba", Set.of("mid.ba")),
                        Map.of("top.ba", Set.of("babble/top$ba.class")));
        CompileManifest.MergeResult merged =
                CompileManifest.mergeModules(
                        Map.of(
                                "base.ba", records.get("base.ba"),
                                "mid.ba", records.get("mid.ba"),
                                "sibling.ba", records.get("sibling.ba"),
                                "std/helper.ba", records.get("std/helper.ba")),
                        partialRes,
                        Set.of("base.ba", "mid.ba", "top.ba", "sibling.ba"));
        assertFalse(merged.modules().containsKey("std/helper.ba"));
        assertEquals(Set.of("babble/std/helper$ba.class"), merged.orphanClassFiles());

        // Changing optLevel falls back to FULL_RECOMPILE.
        CompileManifest changedOpt =
                new CompileManifest(
                        CompileManifest.SCHEMA_VERSION,
                        "1.0-SNAPSHOT",
                        1,
                        false,
                        true,
                        true,
                        "",
                        "sfp",
                        "cfp",
                        hashes,
                        Map.of());
        assertEquals(
                CompileManifest.PlanKind.FULL_RECOMPILE,
                CompileManifest.plan(loaded, changedOpt, allSources, outDir).kind());
    }

    @Test
    void pruneFilesToleratesDirectoriesRemovedByAnEarlierFailedBuild(@TempDir Path outDir)
            throws Exception {
        Path sibling = outDir.resolve("babble/demo/sibling/SiblingBa.class");
        Files.createDirectories(sibling.getParent());
        Files.writeString(sibling, "sibling");
        Path top = outDir.resolve("babble/demo/top/TopBa.class");
        Files.createDirectories(top.getParent());
        Files.writeString(top, "top");

        // A failed compile leaves the manifest unchanged, so the next build prunes the same files.
        List<String> stale = List.of("babble/demo/top/TopBa.class");
        CompileManifest.pruneFiles(outDir, stale);
        assertFalse(Files.exists(top.getParent()));
        CompileManifest.pruneFiles(outDir, stale);
        assertTrue(Files.exists(sibling));

        // Parents left empty above a missing directory are still removed.
        Files.delete(sibling);
        Files.delete(sibling.getParent());
        CompileManifest.pruneFiles(outDir, stale);
        assertFalse(Files.exists(outDir.resolve("babble")));
        assertTrue(Files.isDirectory(outDir));
    }
}
