package org.babblelang.testrunner;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Static {@code *_test.ba} file discovery, {@code import(...)} reverse-dependency graph, and
 * synthetic harness generation for JVM and WebAssembly 3.0 ({@code BIP088-D2}, {@code BIP088-D8}).
 */
public final class TestDiscovery {

    /** Prefix emitted on stdout by the synthetic harness for structured JSON handoff. */
    public static final String JSON_MARKER = "__BABBLE_TEST_JSON__:";

    private static final Pattern IMPORT_PATTERN =
            Pattern.compile("import\\s*\\(\\s*\"([^\"]+)\"\\s*\\)");
    private static final Pattern EXPORT_SUITE_PATTERN =
            Pattern.compile(
                    "(?m)^\\s*export\\s+def\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*(?::\\s*[^=\\n]+)?\\s*=\\s*[A-Za-z_][A-Za-z0-9_]*\\.suite\\s*\\(");

    private TestDiscovery() {}

    /** Discovers all matching test files under {@code config} in deterministic sorted order. */
    public static List<Path> discoverTestFiles(TestConfig config) throws IOException {
        List<PathMatcher> incMatchers = compileGlobs(config.includes());
        List<PathMatcher> excMatchers = compileGlobs(config.excludes());
        Set<Path> found = new LinkedHashSet<>();

        List<Path> targets =
                config.targetPaths().isEmpty() ? List.of(config.rootDir()) : config.targetPaths();
        for (Path target : targets) {
            Path norm = target.toAbsolutePath().normalize();
            if (!Files.exists(norm)) {
                continue;
            }
            if (Files.isRegularFile(norm)) {
                if (norm.toString().endsWith(".ba")) {
                    found.add(norm);
                }
                continue;
            }
            Path baseForGlob = config.rootDir();
            Files.walkFileTree(
                    norm,
                    new SimpleFileVisitor<>() {
                        @Override
                        public FileVisitResult preVisitDirectory(
                                Path dir, BasicFileAttributes attrs) {
                            if (dir.equals(norm)) {
                                return FileVisitResult.CONTINUE;
                            }
                            String name = dir.getFileName().toString();
                            if (name.startsWith(".")
                                    || name.equals("target")
                                    || name.equals("node_modules")
                                    || name.equals("__snapshots__")) {
                                return FileVisitResult.SKIP_SUBTREE;
                            }
                            Path rel = safeRelativize(baseForGlob, dir);
                            if (matchesAny(excMatchers, rel)
                                    || matchesAny(excMatchers, Path.of(rel + "/x"))) {
                                return FileVisitResult.SKIP_SUBTREE;
                            }
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                            if (!file.getFileName().toString().endsWith(".ba")) {
                                return FileVisitResult.CONTINUE;
                            }
                            Path rel = safeRelativize(baseForGlob, file);
                            if (matchesAny(excMatchers, rel)) {
                                return FileVisitResult.CONTINUE;
                            }
                            if (matchesAny(incMatchers, rel)) {
                                found.add(file.toAbsolutePath().normalize());
                            }
                            return FileVisitResult.CONTINUE;
                        }
                    });
        }
        List<Path> sorted = new ArrayList<>(found);
        Collections.sort(sorted);
        return sorted;
    }

    /**
     * Statically detects exported {@code test.suite(...)} names in {@code source} (falling back to
     * {@code ["suite"]} when a file re-exports a suite alias named {@code suite}).
     */
    public static List<String> findExportedSuiteNames(String source) {
        List<String> names = new ArrayList<>();
        Matcher m = EXPORT_SUITE_PATTERN.matcher(source);
        while (m.find()) {
            String n = m.group(1);
            if (!names.contains(n)) {
                names.add(n);
            }
        }
        if (names.isEmpty()
                && Pattern.compile("(?m)^\\s*export\\s+def\\s+suite\\b").matcher(source).find()) {
            names.add("suite");
        }
        return names;
    }

    /**
     * Synthesizes a pure-Babble runner script importing {@code testImportPath} and executing its
     * exported {@code Suite} bindings, printing {@value #JSON_MARKER} + JSON to stdout.
     */
    public static String synthesizeHarness(
            String testImportPath,
            List<String> suiteExports,
            TestConfig config,
            String snapshotBaseDir,
            String testFileStem,
            boolean withClock) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("def __t = import(\"std/test\")\n");
        if (withClock) {
            sb.append("def __time = import(\"std/time\")\n");
            sb.append("def __Hooks = class () implements __t.RunnerHooks (\n");
            sb.append("    def nowNanos = fn io (): long -> (__time.clock.now().monotonicNanos)\n");
            sb.append("    def onTestStart = fn mut io (id: string, name: string): void -> ()\n");
            sb.append("    def onTestEnd = fn mut io (res: __t.TestResult): void -> ()\n");
            sb.append(")\n");
        }
        sb.append("def __mod = import(\"").append(escapeBabble(testImportPath)).append("\")\n");
        sb.append("def __suites = list of __t.Suite (");
        for (int i = 0; i < suiteExports.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append("__mod.").append(suiteExports.get(i));
        }
        sb.append(")\n");
        sb.append("def __opts = __t.RunOptions(\n");
        sb.append("    filter: \"").append(escapeBabble(config.filter())).append("\",\n");
        sb.append("    tag: \"").append(escapeBabble(config.tag())).append("\",\n");
        sb.append("    excludeTag: \"").append(escapeBabble(config.excludeTag())).append("\",\n");
        sb.append("    seed: ").append(config.seed()).append("L,\n");
        sb.append("    updateSnapshots: ").append(config.updateSnapshots()).append(",\n");
        sb.append("    snapshotBaseDir: \"").append(escapeBabble(snapshotBaseDir)).append("\",\n");
        sb.append("    testFileStem: \"").append(escapeBabble(testFileStem)).append("\"\n");
        sb.append(")\n");
        if (withClock) {
            sb.append("def __hooks: mut shared __t.RunnerHooks? = __Hooks()\n");
            sb.append("def __rep = __t.runAll(freeze(__suites), __opts, __hooks)\n");
        } else {
            sb.append("def __rep = __t.runAll(freeze(__suites), __opts)\n");
        }
        sb.append("println(\"").append(JSON_MARKER).append("\" + __t.reportToJson(__rep))\n");
        return sb.toString();
    }

    /**
     * Reverse-dependency import graph mapping any edited {@code .ba} file to the set of {@code
     * *_test.ba} files that transitively depend on it ({@code BIP088-D8}).
     */
    public static final class ImportGraph {
        private final Path rootDir;
        private final List<Path> searchPaths;
        private final Map<Path, Set<Path>> forward = new HashMap<>();
        private final Map<Path, Set<Path>> reverse = new HashMap<>();

        public ImportGraph(Path rootDir, List<Path> searchPaths) {
            this.rootDir = rootDir.toAbsolutePath().normalize();
            this.searchPaths = List.copyOf(searchPaths);
        }

        public synchronized void rebuild(Collection<Path> allBaFiles) {
            forward.clear();
            reverse.clear();
            for (Path file : allBaFiles) {
                updateFile(file);
            }
        }

        public synchronized void updateFile(Path rawFile) {
            Path file = rawFile.toAbsolutePath().normalize();
            Set<Path> oldDeps = forward.remove(file);
            if (oldDeps != null) {
                for (Path dep : oldDeps) {
                    Set<Path> rev = reverse.get(dep);
                    if (rev != null) {
                        rev.remove(file);
                    }
                }
            }
            if (!Files.isRegularFile(file)) {
                return;
            }
            Set<Path> deps = new LinkedHashSet<>();
            try {
                String src = Files.readString(file, StandardCharsets.UTF_8);
                Matcher m = IMPORT_PATTERN.matcher(src);
                while (m.find()) {
                    String spec = m.group(1).trim();
                    if (spec.startsWith("std/") || !spec.endsWith(".ba")) {
                        continue;
                    }
                    Path resolved = resolveImport(file, spec);
                    if (resolved != null) {
                        deps.add(resolved);
                    }
                }
            } catch (IOException ignored) {
                // Best-effort scan; full run fallback still covers changes.
            }
            forward.put(file, deps);
            for (Path dep : deps) {
                reverse.computeIfAbsent(dep, k -> new LinkedHashSet<>()).add(file);
            }
        }

        /**
         * Returns the subset of {@code allTestFiles} transitively affected by {@code changedFiles},
         * preserving deterministic order.
         */
        public synchronized List<Path> affectedTests(
                Collection<Path> changedFiles, List<Path> allTestFiles) {
            Set<Path> testSet = new HashSet<>(allTestFiles);
            Set<Path> visited = new HashSet<>();
            Queue<Path> queue = new ArrayDeque<>();
            for (Path c : changedFiles) {
                Path norm = c.toAbsolutePath().normalize();
                if (visited.add(norm)) {
                    queue.add(norm);
                }
                // Snapshot edit under __snapshots__/<stem>/* maps directly to <stem>.ba
                Path snapOwner = inferSnapshotOwner(norm, allTestFiles);
                if (snapOwner != null && visited.add(snapOwner)) {
                    queue.add(snapOwner);
                }
            }
            while (!queue.isEmpty()) {
                Path cur = queue.poll();
                Set<Path> rev = reverse.get(cur);
                if (rev != null) {
                    for (Path dependent : rev) {
                        if (visited.add(dependent)) {
                            queue.add(dependent);
                        }
                    }
                }
            }
            List<Path> affected = new ArrayList<>();
            for (Path tf : allTestFiles) {
                if (visited.contains(tf) && testSet.contains(tf)) {
                    affected.add(tf);
                }
            }
            return affected;
        }

        private Path resolveImport(Path importer, String spec) {
            Path dir = importer.getParent();
            if (spec.startsWith("./") || spec.startsWith("../")) {
                if (dir != null) {
                    Path p = dir.resolve(spec).normalize();
                    if (Files.isRegularFile(p)) {
                        return p;
                    }
                }
                return null;
            }
            if (spec.startsWith("/")) {
                Path p = rootDir.resolve(spec.substring(1)).normalize();
                return Files.isRegularFile(p) ? p : null;
            }
            if (dir != null) {
                Path rel = dir.resolve(spec).normalize();
                if (Files.isRegularFile(rel)) {
                    return rel;
                }
            }
            Path fromRoot = rootDir.resolve(spec).normalize();
            if (Files.isRegularFile(fromRoot)) {
                return fromRoot;
            }
            for (Path sp : searchPaths) {
                Path p = sp.resolve(spec).normalize();
                if (Files.isRegularFile(p)) {
                    return p;
                }
            }
            return null;
        }

        private static Path inferSnapshotOwner(Path changed, List<Path> allTestFiles) {
            String unix = changed.toString().replace('\\', '/');
            int marker = unix.indexOf("/__snapshots__/");
            if (marker < 0) {
                return null;
            }
            String after = unix.substring(marker + "/__snapshots__/".length());
            int slash = after.indexOf('/');
            if (slash <= 0) {
                return null;
            }
            String stem = after.substring(0, slash);
            for (Path tf : allTestFiles) {
                String fn = tf.getFileName().toString();
                if (fn.equals(stem + ".ba")) {
                    return tf;
                }
            }
            return null;
        }
    }

    /**
     * Collects every {@code .ba} file under {@code rootDir} for dependency graph initialization.
     */
    public static List<Path> discoverAllBabbleFiles(Path rootDir) throws IOException {
        Path norm = rootDir.toAbsolutePath().normalize();
        if (!Files.isDirectory(norm)) {
            return List.of();
        }
        List<Path> out = new ArrayList<>();
        Files.walkFileTree(
                norm,
                new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                        if (!dir.equals(norm)) {
                            String name = dir.getFileName().toString();
                            if (name.startsWith(".")
                                    || name.equals("target")
                                    || name.equals("node_modules")) {
                                return FileVisitResult.SKIP_SUBTREE;
                            }
                        }
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                        if (file.getFileName().toString().endsWith(".ba")) {
                            out.add(file.toAbsolutePath().normalize());
                        }
                        return FileVisitResult.CONTINUE;
                    }
                });
        return out;
    }

    private static List<PathMatcher> compileGlobs(List<String> globs) {
        List<PathMatcher> matchers = new ArrayList<>(globs.size());
        for (String g : globs) {
            String normalized = g.replace('\\', '/');
            matchers.add(FileSystems.getDefault().getPathMatcher("glob:" + normalized));
            if (normalized.startsWith("**/")) {
                matchers.add(
                        FileSystems.getDefault().getPathMatcher("glob:" + normalized.substring(3)));
            }
        }
        return matchers;
    }

    private static boolean matchesAny(List<PathMatcher> matchers, Path rel) {
        for (PathMatcher m : matchers) {
            if (m.matches(rel)) {
                return true;
            }
        }
        return false;
    }

    static Path safeRelativize(Path base, Path p) {
        try {
            return base.relativize(p.toAbsolutePath().normalize());
        } catch (IllegalArgumentException e) {
            return p.getFileName();
        }
    }

    private static String escapeBabble(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '"' -> sb.append("\\\"");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }
}
