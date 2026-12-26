package org.babblelang.lsp;

import com.fasterxml.jackson.jr.ob.JSON;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Build-independent instant workspace & Java classpath discovery ({@code BIP086-D7}).
 *
 * <p>Never blocks editor startup on {@code mvn}. Statically inspects standard Babble/Maven layouts
 * ({@code src/main/babble}, {@code src/test/babble}, {@code pom.xml} {@code <sourceDirectory>} /
 * {@code <searchPaths>}, {@code target/classes}, {@code target/lib/*.jar}) and combines them with
 * explicit CLI {@code -I} / {@code --classpath} entries. An explicit {@link
 * #reloadMavenClasspath(Path)} hook supports opt-in background Maven classpath resolution.
 */
public final class WorkspaceDiscovery {

    /** How deep below the workspace root a project may be that no {@code <module>} names. */
    private static final int MAX_PROJECT_DEPTH = 5;

    private static final Pattern SOURCE_DIR_TAG =
            Pattern.compile("<sourceDirectory>\\s*([^<]+?)\\s*</sourceDirectory>");
    private static final Pattern SEARCH_PATH_TAG =
            Pattern.compile("<searchPath>\\s*([^<]+?)\\s*</searchPath>");
    private static final Pattern MODULE_TAG = Pattern.compile("<module>\\s*([^<]+?)\\s*</module>");

    private static final Set<String> IGNORED_NAMES =
            Set.of(
                    ".babble",
                    ".git",
                    ".hg",
                    ".idea",
                    ".m2",
                    ".svn",
                    ".vscode",
                    "build",
                    "dist",
                    "node_modules",
                    "out",
                    "target");

    public record WorkspaceLayout(Path root, List<Path> searchRoots, List<Path> classpathEntries) {}

    private WorkspaceDiscovery() {}

    /** Performs instant, build-independent discovery rooted at {@code root}. */
    public static WorkspaceLayout discover(
            Path root, List<Path> extraSearchPaths, List<Path> extraClasspath) {
        Path normRoot = (root != null ? root : Path.of(".")).toAbsolutePath().normalize();
        Set<Path> search = new LinkedHashSet<>();
        Set<Path> cp = new LinkedHashSet<>();

        if (extraSearchPaths != null) {
            for (Path p : extraSearchPaths) {
                if (p != null) {
                    search.add(p.toAbsolutePath().normalize());
                }
            }
        }
        if (extraClasspath != null) {
            for (Path p : extraClasspath) {
                if (p != null && Files.exists(p)) {
                    cp.add(p.toAbsolutePath().normalize());
                }
            }
        }

        // Standard Babble / Maven source roots, multi-module pom.xml, and babble-test.json
        // (BIP086-D7, BIP086-I12)
        discoverDirectory(normRoot, search, cp, 0);
        discoverNestedProjects(normRoot, search, cp, 1);

        return new WorkspaceLayout(normRoot, List.copyOf(search), List.copyOf(cp));
    }

    /**
     * Adds projects that no {@code <module>} names, such as standalone examples in a monorepo. An
     * import looks at the roots nearest to its file first, so projects don't see each other's
     * modules of the same name.
     */
    private static void discoverNestedProjects(
            Path dir, Set<Path> search, Set<Path> cp, int depth) {
        List<Path> children;
        try (Stream<Path> s = Files.list(dir)) {
            children = s.filter(Files::isDirectory).sorted().toList();
        } catch (IOException e) {
            return;
        }
        for (Path child : children) {
            if (isIgnoredName(child.getFileName().toString())) {
                continue;
            }
            if (!search.contains(child)
                    && (Files.isRegularFile(child.resolve("pom.xml"))
                            || Files.isRegularFile(child.resolve("babble-test.json"))
                            || Files.isDirectory(child.resolve("src/main/babble")))) {
                discoverDirectory(child, search, cp, 0);
            }
            if (depth < MAX_PROJECT_DEPTH) {
                discoverNestedProjects(child, search, cp, depth + 1);
            }
        }
    }

    private static void discoverDirectory(Path dir, Set<Path> search, Set<Path> cp, int depth) {
        if (depth > 2 || !Files.isDirectory(dir)) {
            return;
        }
        addIfDir(search, dir.resolve("src/main/babble"));
        addIfDir(search, dir.resolve("src/test/babble"));
        addIfDir(search, dir);

        Path testCfg = dir.resolve("babble-test.json");
        if (Files.isRegularFile(testCfg)) {
            parseBabbleTestConfig(dir, testCfg, search);
        }

        addIfDir(cp, dir.resolve("target/classes"));
        addIfDir(cp, dir.resolve("target/test-classes"));
        Path targetLib = dir.resolve("target/lib");
        if (Files.isDirectory(targetLib)) {
            try (Stream<Path> s = Files.list(targetLib)) {
                s.filter(p -> p.toString().endsWith(".jar")).sorted().forEach(cp::add);
            } catch (IOException ignored) {
                // Best-effort discovery
            }
        }

        Path pom = dir.resolve("pom.xml");
        if (Files.isRegularFile(pom)) {
            parsePomStatic(dir, pom, search, cp, depth);
        }
    }

    /** Creates an isolated {@link URLClassLoader} over discovered classpath entries. */
    public static ClassLoader buildClassLoader(List<Path> classpathEntries, ClassLoader parent) {
        if (classpathEntries == null || classpathEntries.isEmpty()) {
            return parent;
        }
        List<URL> urls = new ArrayList<>();
        for (Path entry : classpathEntries) {
            try {
                if (Files.exists(entry)) {
                    urls.add(entry.toUri().toURL());
                }
            } catch (IOException ignored) {
                // Skip invalid entry
            }
        }
        if (urls.isEmpty()) {
            return parent;
        }
        return new URLClassLoader(urls.toArray(URL[]::new), parent);
    }

    /** Lists all {@code .ba} files under {@code root}, skipping build/VCS output directories. */
    public static List<Path> listBabbleFiles(Path root) {
        if (root == null || !Files.isDirectory(root)) {
            return List.of();
        }
        List<Path> out = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(root, 12)) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".ba"))
                    .filter(p -> !isIgnoredPath(root, p))
                    .sorted()
                    .limit(2000)
                    .forEach(out::add);
        } catch (IOException ignored) {
            // Best-effort walk
        }
        return out;
    }

    /**
     * Opt-in background Maven classpath resolver ({@code mvn dependency:build-classpath}), invoked
     * only on explicit user command ({@code babble/reloadClasspath}).
     */
    public static List<Path> reloadMavenClasspath(Path root) {
        if (root == null || !Files.isRegularFile(root.resolve("pom.xml"))) {
            return List.of();
        }
        try {
            Path tmpOut = Files.createTempFile("babble-lsp-cp-", ".txt");
            try {
                Process proc =
                        new ProcessBuilder(
                                        "mvn",
                                        "-q",
                                        "dependency:build-classpath",
                                        "-Dmdep.outputFile=" + tmpOut.toAbsolutePath())
                                .directory(root.toFile())
                                .redirectErrorStream(true)
                                .start();
                int exit = proc.waitFor();
                if (exit != 0) {
                    return List.of();
                }
                String raw = Files.readString(tmpOut, StandardCharsets.UTF_8).trim();
                if (raw.isEmpty()) {
                    return List.of();
                }
                List<Path> entries = new ArrayList<>();
                for (String part : raw.split(Pattern.quote(java.io.File.pathSeparator))) {
                    if (!part.isBlank()) {
                        Path p = Path.of(part.trim());
                        if (Files.exists(p)) {
                            entries.add(p.toAbsolutePath().normalize());
                        }
                    }
                }
                return List.copyOf(entries);
            } finally {
                Files.deleteIfExists(tmpOut);
            }
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return List.of();
        }
    }

    private static void parsePomStatic(
            Path root, Path pom, Set<Path> search, Set<Path> cp, int depth) {
        try {
            String xml = Files.readString(pom, StandardCharsets.UTF_8);
            extractPaths(root, xml, SOURCE_DIR_TAG, search);
            extractPaths(root, xml, SEARCH_PATH_TAG, search);
            if (depth < 2) {
                Matcher mm = MODULE_TAG.matcher(xml);
                while (mm.find()) {
                    String modRel = mm.group(1).trim();
                    if (!modRel.isEmpty() && !modRel.contains("${")) {
                        Path modDir = root.resolve(modRel).toAbsolutePath().normalize();
                        if (Files.isDirectory(modDir) && !modDir.equals(root)) {
                            discoverDirectory(modDir, search, cp, depth + 1);
                        }
                    }
                }
            }
        } catch (IOException ignored) {
            // Best-effort static POM inspection
        }
    }

    private static void parseBabbleTestConfig(Path root, Path cfgPath, Set<Path> search) {
        try {
            Map<String, Object> obj =
                    JSON.std.mapFrom(Files.readString(cfgPath, StandardCharsets.UTF_8));
            for (String key : List.of("roots", "searchPaths", "includePaths")) {
                Object val = obj.get(key);
                if (val instanceof List<?> items) {
                    for (Object item : items) {
                        if (item instanceof String s && !s.isBlank()) {
                            Path p = Path.of(s.trim());
                            if (!p.isAbsolute()) {
                                p = root.resolve(p);
                            }
                            addIfDir(search, p.toAbsolutePath().normalize());
                        }
                    }
                }
            }
        } catch (IOException ignored) {
            // Best-effort babble-test.json inspection
        }
    }

    private static void extractPaths(Path root, String xml, Pattern pat, Set<Path> out) {
        Matcher m = pat.matcher(xml);
        while (m.find()) {
            String raw = m.group(1).replace("${project.basedir}", root.toString()).trim();
            if (raw.contains("${")) {
                continue;
            }
            Path p = Path.of(raw);
            if (!p.isAbsolute()) {
                p = root.resolve(p);
            }
            addIfDir(out, p.toAbsolutePath().normalize());
        }
    }

    private static void addIfDir(Set<Path> out, Path dir) {
        if (Files.isDirectory(dir)) {
            out.add(dir.toAbsolutePath().normalize());
        }
    }

    private static boolean isIgnoredPath(Path root, Path file) {
        Path rel = root.relativize(file);
        for (Path seg : rel) {
            if (isIgnoredName(seg.toString())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isIgnoredName(String name) {
        return IGNORED_NAMES.contains(name);
    }
}
