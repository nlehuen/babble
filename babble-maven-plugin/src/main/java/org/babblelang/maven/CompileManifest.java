package org.babblelang.maven;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.babblelang.compiler.AotResult;
import org.babblelang.runtime.jvm.ProgramIndex;

/**
 * Fingerprinted per-module build manifest stored under {@code target/babble-status/} supporting
 * Phase A no-op skips & stale-class pruning plus Phase B per-module reverse-dependency incremental
 * recompilation ({@code BIP055-D6}, {@code BIP055-I5}).
 */
final class CompileManifest {
    static final String SCHEMA_VERSION = "3";
    private static final String SOURCE_PREFIX = "source.";
    private static final String MOD_PREFIX = "mod.";
    private static final String MOD_DISPLAY_SUFFIX = ".display";
    private static final String MOD_CLASS_SUFFIX = ".className";
    private static final String MOD_EXPORTS_SUFFIX = ".exports";
    private static final String MOD_DEPS_SUFFIX = ".deps";
    private static final String MOD_FILES_SUFFIX = ".files";

    /** Per-module metadata recorded for incremental dependency invalidation and index merging. */
    record ModuleRecord(
            String key,
            String displayName,
            String className,
            List<String> exports,
            Set<String> dependencies,
            Set<String> emittedClasses) {
        ModuleRecord {
            exports = exports != null ? List.copyOf(exports) : List.of();
            dependencies = dependencies != null ? new TreeSet<>(dependencies) : new TreeSet<>();
            emittedClasses =
                    emittedClasses != null ? new TreeSet<>(emittedClasses) : new TreeSet<>();
        }

        ProgramIndex.Entry toIndexEntry() {
            return new ProgramIndex.Entry(
                    key, displayName, className, exports.toArray(String[]::new));
        }
    }

    /** Planned incremental build action computed by comparing previous and current manifests. */
    enum PlanKind {
        UP_TO_DATE,
        FULL_RECOMPILE,
        PARTIAL_RECOMPILE
    }

    record BuildPlan(
            PlanKind kind,
            List<String> dirtySources,
            Set<String> affectedModuleKeys,
            Set<String> removedModuleKeys,
            Set<String> filesToPrune,
            Map<String, ModuleRecord> survivingModules) {}

    final String schemaVersion;
    final String compilerVersion;
    final int optLevel;
    final boolean debug;
    final boolean verify;
    final boolean allowStdOverride;
    final String mainScript;
    final String searchPathsFingerprint;
    final String classpathFingerprint;
    final Map<String, String> sourceHashes;
    final Map<String, ModuleRecord> modules;

    CompileManifest(
            String schemaVersion,
            String compilerVersion,
            int optLevel,
            boolean debug,
            boolean verify,
            boolean allowStdOverride,
            String mainScript,
            String searchPathsFingerprint,
            String classpathFingerprint,
            Map<String, String> sourceHashes,
            Map<String, ModuleRecord> modules) {
        this.schemaVersion = schemaVersion;
        this.compilerVersion = compilerVersion;
        this.optLevel = optLevel;
        this.debug = debug;
        this.verify = verify;
        this.allowStdOverride = allowStdOverride;
        this.mainScript = mainScript != null ? mainScript : "";
        this.searchPathsFingerprint = searchPathsFingerprint != null ? searchPathsFingerprint : "";
        this.classpathFingerprint = classpathFingerprint != null ? classpathFingerprint : "";
        this.sourceHashes = new TreeMap<>(sourceHashes);
        this.modules = new TreeMap<>(modules);
    }

    /** Returns true when all non-source configuration and classpath fingerprints match. */
    boolean configMatches(CompileManifest other) {
        if (other == null) {
            return false;
        }
        return Objects.equals(schemaVersion, other.schemaVersion)
                && Objects.equals(compilerVersion, other.compilerVersion)
                && optLevel == other.optLevel
                && debug == other.debug
                && verify == other.verify
                && allowStdOverride == other.allowStdOverride
                && Objects.equals(mainScript, other.mainScript)
                && Objects.equals(searchPathsFingerprint, other.searchPathsFingerprint)
                && Objects.equals(classpathFingerprint, other.classpathFingerprint);
    }

    /** Returns true when all configuration, classpath, and source hashes match {@code other}. */
    boolean matchesInputs(CompileManifest other) {
        return configMatches(other) && Objects.equals(sourceHashes, other.sourceHashes);
    }

    /** Returns the union of all emitted class file paths across all recorded modules. */
    Set<String> allEmittedClasses() {
        Set<String> all = new TreeSet<>();
        for (ModuleRecord rec : modules.values()) {
            all.addAll(rec.emittedClasses());
        }
        return all;
    }

    /** Returns true when every emitted class file (and modules.index if non-empty) exists. */
    boolean outputsExist(Path outputDirectory) {
        if (sourceHashes.isEmpty()) {
            return true;
        }
        if (!Files.isRegularFile(outputDirectory.resolve(ProgramIndex.RESOURCE))) {
            return false;
        }
        for (String rel : allEmittedClasses()) {
            if (!Files.isRegularFile(outputDirectory.resolve(rel))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Plans whether this build can skip, partially recompile affected modules and their reverse
     * transitive dependents, or must fall back to a clean full recompile ({@code BIP055-I5}).
     */
    static BuildPlan plan(
            CompileManifest previous,
            CompileManifest current,
            List<String> currentSources,
            Path outputDirectory) {
        if (previous == null || !current.configMatches(previous)) {
            Set<String> prune = previous != null ? previous.allEmittedClasses() : Set.of();
            return new BuildPlan(
                    PlanKind.FULL_RECOMPILE,
                    List.copyOf(currentSources),
                    Set.of(),
                    Set.of(),
                    prune,
                    Map.of());
        }
        if (current.matchesInputs(previous) && previous.outputsExist(outputDirectory)) {
            return new BuildPlan(
                    PlanKind.UP_TO_DATE, List.of(), Set.of(), Set.of(), Set.of(), previous.modules);
        }

        // Seed dirty set with added, modified, or removed .ba files, plus any module whose
        // previously emitted .class file is missing from outputDirectory.
        Set<String> addedOrModified = new TreeSet<>();
        for (Map.Entry<String, String> entry : current.sourceHashes.entrySet()) {
            String prevHash = previous.sourceHashes.get(entry.getKey());
            if (!Objects.equals(prevHash, entry.getValue())) {
                addedOrModified.add(entry.getKey());
            }
        }
        Set<String> removed = new TreeSet<>();
        for (String oldKey : previous.sourceHashes.keySet()) {
            if (!current.sourceHashes.containsKey(oldKey)) {
                removed.add(oldKey);
            }
        }

        Set<String> affected = new TreeSet<>();
        affected.addAll(addedOrModified);
        affected.addAll(removed);

        // If any recorded root module's emitted class is missing on disk, mark it affected too.
        for (ModuleRecord rec : previous.modules.values()) {
            if (!affected.contains(rec.key()) && !moduleOutputsExist(rec, outputDirectory)) {
                affected.add(rec.key());
            }
        }

        // Reverse transitive closure over previous module dependency edges.
        boolean changed = true;
        while (changed) {
            changed = false;
            for (ModuleRecord rec : previous.modules.values()) {
                if (affected.contains(rec.key())) {
                    continue;
                }
                for (String dep : rec.dependencies()) {
                    if (affected.contains(dep)) {
                        affected.add(rec.key());
                        changed = true;
                        break;
                    }
                }
            }
        }

        List<String> dirtySources = new ArrayList<>();
        for (String src : currentSources) {
            if (affected.contains(src)) {
                dirtySources.add(src);
            }
        }

        Map<String, ModuleRecord> surviving = new TreeMap<>();
        Set<String> filesToPrune = new TreeSet<>();
        for (ModuleRecord rec : previous.modules.values()) {
            if (affected.contains(rec.key()) || removed.contains(rec.key())) {
                filesToPrune.addAll(rec.emittedClasses());
            } else {
                surviving.put(rec.key(), rec);
            }
        }

        // If a non-root transitive module (e.g. std/...) is missing from disk, ensure it is not
        // treated as surviving so compileDirectory re-emits it cleanly if still needed.
        if (dirtySources.size() == currentSources.size() && surviving.isEmpty()) {
            return new BuildPlan(
                    PlanKind.FULL_RECOMPILE,
                    List.copyOf(currentSources),
                    affected,
                    removed,
                    previous.allEmittedClasses(),
                    Map.of());
        }

        return new BuildPlan(
                PlanKind.PARTIAL_RECOMPILE,
                dirtySources,
                affected,
                removed,
                filesToPrune,
                surviving);
    }

    /**
     * Merges surviving unchanged modules with newly compiled modules from {@code result}, prunes
     * unreachable orphan transitive modules (e.g. {@code std/...} only imported by removed files),
     * and returns the live module table plus any extra orphan class files to delete.
     */
    static MergeResult mergeModules(
            Map<String, ModuleRecord> surviving,
            AotResult partialResult,
            Set<String> currentRootKeys) {
        Map<String, ModuleRecord> combined = new TreeMap<>(surviving);
        if (partialResult != null) {
            for (Map.Entry<String, ModuleRecord> e : recordsFromResult(partialResult).entrySet()) {
                combined.put(e.getKey(), e.getValue());
            }
        }
        // Keep only modules reachable from currentRootKeys via dependency edges.
        Set<String> reachable = new TreeSet<>();
        Deque<String> queue = new ArrayDeque<>();
        for (String root : currentRootKeys) {
            if (combined.containsKey(root) && reachable.add(root)) {
                queue.add(root);
            }
        }
        while (!queue.isEmpty()) {
            String key = queue.removeFirst();
            ModuleRecord rec = combined.get(key);
            if (rec == null) {
                continue;
            }
            for (String dep : rec.dependencies()) {
                if (combined.containsKey(dep) && reachable.add(dep)) {
                    queue.add(dep);
                }
            }
        }
        Map<String, ModuleRecord> live = new TreeMap<>();
        Set<String> orphanFiles = new TreeSet<>();
        for (Map.Entry<String, ModuleRecord> entry : combined.entrySet()) {
            if (reachable.contains(entry.getKey())) {
                live.put(entry.getKey(), entry.getValue());
            } else {
                orphanFiles.addAll(entry.getValue().emittedClasses());
            }
        }
        return new MergeResult(live, orphanFiles);
    }

    record MergeResult(Map<String, ModuleRecord> modules, Set<String> orphanClassFiles) {}

    /** Builds a {@link ModuleRecord} table from an {@link AotResult}. */
    static Map<String, ModuleRecord> recordsFromResult(AotResult result) {
        Map<String, ModuleRecord> records = new TreeMap<>();
        if (result == null || result.programIndex() == null) {
            return records;
        }
        for (Map.Entry<String, ProgramIndex.Entry> e : result.programIndex().modules().entrySet()) {
            String key = e.getKey();
            ProgramIndex.Entry entry = e.getValue();
            Set<String> deps = result.moduleDependencies().getOrDefault(key, Set.of());
            Set<String> classes = result.emittedClassesByModule().getOrDefault(key, Set.of());
            records.put(
                    key,
                    new ModuleRecord(
                            key,
                            entry.displayName(),
                            entry.className(),
                            entry.exports() != null ? List.of(entry.exports()) : List.of(),
                            deps,
                            classes));
        }
        return records;
    }

    private static boolean moduleOutputsExist(ModuleRecord rec, Path outputDirectory) {
        for (String rel : rec.emittedClasses()) {
            if (!Files.isRegularFile(outputDirectory.resolve(rel))) {
                return false;
            }
        }
        return true;
    }

    /** Computes hashes for all discovered {@code .ba} source files under {@code sourceRoot}. */
    static Map<String, String> hashSources(Path sourceRoot, List<String> relativeFiles)
            throws IOException {
        Map<String, String> hashes = new TreeMap<>();
        for (String rel : relativeFiles) {
            hashes.put(rel, ProjectClassLoaderFactory.sha256File(sourceRoot.resolve(rel)));
        }
        return hashes;
    }

    /** Fingerprints search path roots and all {@code .ba} files inside them. */
    static String fingerprintSearchPaths(List<Path> searchPaths) throws IOException {
        MessageDigest digest = ProjectClassLoaderFactory.sha256();
        if (searchPaths != null) {
            for (Path root : searchPaths) {
                if (root == null) {
                    continue;
                }
                Path norm = root.toAbsolutePath().normalize();
                digest.update(("R:" + norm + "\n").getBytes(StandardCharsets.UTF_8));
                if (Files.isDirectory(norm)) {
                    for (String rel : SourceDiscovery.discover(norm, null, null)) {
                        String hash = ProjectClassLoaderFactory.sha256File(norm.resolve(rel));
                        digest.update(
                                ("S:" + rel + "=" + hash + "\n").getBytes(StandardCharsets.UTF_8));
                    }
                }
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /** Reads a previously saved manifest, or returns {@code null} if absent or corrupt. */
    static CompileManifest read(Path manifestFile) {
        if (!Files.isRegularFile(manifestFile)) {
            return null;
        }
        Properties props = new Properties();
        try (Reader reader = Files.newBufferedReader(manifestFile, StandardCharsets.UTF_8)) {
            props.load(reader);
        } catch (IOException e) {
            return null;
        }
        String schema = props.getProperty("schemaVersion");
        if (!SCHEMA_VERSION.equals(schema)) {
            return null;
        }
        int opt;
        try {
            opt = Integer.parseInt(props.getProperty("optLevel", "1"));
        } catch (NumberFormatException e) {
            return null;
        }
        Map<String, String> sources = new TreeMap<>();
        Set<String> moduleKeys = new TreeSet<>();
        for (String name : props.stringPropertyNames()) {
            if (name.startsWith(SOURCE_PREFIX)) {
                sources.put(name.substring(SOURCE_PREFIX.length()), props.getProperty(name));
            } else if (name.startsWith(MOD_PREFIX) && name.endsWith(MOD_CLASS_SUFFIX)) {
                String key =
                        name.substring(
                                MOD_PREFIX.length(), name.length() - MOD_CLASS_SUFFIX.length());
                moduleKeys.add(key);
            }
        }
        Map<String, ModuleRecord> modules = new TreeMap<>();
        for (String key : moduleKeys) {
            String prefix = MOD_PREFIX + key;
            String display = props.getProperty(prefix + MOD_DISPLAY_SUFFIX, key);
            String className = props.getProperty(prefix + MOD_CLASS_SUFFIX, "");
            if (className.isBlank()) {
                return null;
            }
            List<String> exports = splitList(props.getProperty(prefix + MOD_EXPORTS_SUFFIX, ""));
            Set<String> deps =
                    new TreeSet<>(splitList(props.getProperty(prefix + MOD_DEPS_SUFFIX, "")));
            Set<String> classes =
                    new TreeSet<>(splitList(props.getProperty(prefix + MOD_FILES_SUFFIX, "")));
            modules.put(key, new ModuleRecord(key, display, className, exports, deps, classes));
        }
        return new CompileManifest(
                schema,
                props.getProperty("compilerVersion", ""),
                opt,
                Boolean.parseBoolean(props.getProperty("debug", "false")),
                Boolean.parseBoolean(props.getProperty("verify", "false")),
                Boolean.parseBoolean(props.getProperty("allowStdOverride", "true")),
                props.getProperty("mainScript", ""),
                props.getProperty("searchPathsFingerprint", ""),
                props.getProperty("classpathFingerprint", ""),
                sources,
                modules);
    }

    /** Writes this manifest deterministically to {@code manifestFile}. */
    void write(Path manifestFile) throws IOException {
        Files.createDirectories(manifestFile.getParent());
        StringBuilder sb = new StringBuilder();
        appendProp(sb, "schemaVersion", schemaVersion);
        appendProp(sb, "compilerVersion", compilerVersion);
        appendProp(sb, "optLevel", Integer.toString(optLevel));
        appendProp(sb, "debug", Boolean.toString(debug));
        appendProp(sb, "verify", Boolean.toString(verify));
        appendProp(sb, "allowStdOverride", Boolean.toString(allowStdOverride));
        appendProp(sb, "mainScript", mainScript);
        appendProp(sb, "searchPathsFingerprint", searchPathsFingerprint);
        appendProp(sb, "classpathFingerprint", classpathFingerprint);
        for (Map.Entry<String, String> entry : sourceHashes.entrySet()) {
            appendProp(sb, SOURCE_PREFIX + entry.getKey(), entry.getValue());
        }
        for (ModuleRecord rec : modules.values()) {
            String prefix = MOD_PREFIX + rec.key();
            appendProp(sb, prefix + MOD_DISPLAY_SUFFIX, rec.displayName());
            appendProp(sb, prefix + MOD_CLASS_SUFFIX, rec.className());
            appendProp(sb, prefix + MOD_EXPORTS_SUFFIX, String.join(",", rec.exports()));
            appendProp(sb, prefix + MOD_DEPS_SUFFIX, String.join(",", rec.dependencies()));
            appendProp(sb, prefix + MOD_FILES_SUFFIX, String.join(",", rec.emittedClasses()));
        }
        try (Writer writer = Files.newBufferedWriter(manifestFile, StandardCharsets.UTF_8)) {
            writer.write(sb.toString());
        }
    }

    /**
     * Deletes stale emitted class files and removes empty directories under {@code
     * outputDirectory}.
     */
    static void pruneFiles(Path outputDirectory, Collection<String> relativePaths)
            throws IOException {
        Path normalizedRoot = outputDirectory.toAbsolutePath().normalize();
        for (String rel : relativePaths) {
            if (rel == null || rel.isBlank()) {
                continue;
            }
            Path file = normalizedRoot.resolve(rel).normalize();
            if (!file.startsWith(normalizedRoot)) {
                continue;
            }
            Files.deleteIfExists(file);
            Path dir = file.getParent();
            while (dir != null && !dir.equals(normalizedRoot) && dir.startsWith(normalizedRoot)) {
                if (!Files.isDirectory(dir)) {
                    // Already pruned, e.g. by an earlier build whose compilation then failed.
                    dir = dir.getParent();
                    continue;
                }
                try (var stream = Files.list(dir)) {
                    if (stream.findAny().isPresent()) {
                        break;
                    }
                }
                Files.deleteIfExists(dir);
                dir = dir.getParent();
            }
        }
    }

    static String compilerVersion() {
        Package pkg = CompileManifest.class.getPackage();
        String v = pkg != null ? pkg.getImplementationVersion() : null;
        String base = v != null && !v.isBlank() ? v : "dev";
        List<Path> codeLocations = new ArrayList<>();
        for (Class<?> anchor :
                List.of(
                        CompileManifest.class,
                        org.babblelang.compiler.BabbleCompiler.class,
                        org.babblelang.backend.jvm.JvmCompiler.class,
                        org.babblelang.backend.wasm.WasmProgramLinker.class,
                        ProgramIndex.class)) {
            var pd = anchor.getProtectionDomain();
            var cs = pd != null ? pd.getCodeSource() : null;
            var loc = cs != null ? cs.getLocation() : null;
            if (loc != null && "file".equals(loc.getProtocol())) {
                try {
                    codeLocations.add(Path.of(loc.toURI()));
                } catch (Exception ignored) {
                    // Non-file URI: skip location fingerprint.
                }
            }
        }
        if (codeLocations.isEmpty()) {
            return base;
        }
        try {
            return base + ":" + ProjectClassLoaderFactory.fingerprintClasspath(codeLocations);
        } catch (IOException e) {
            return base;
        }
    }

    private static List<String> splitList(String csv) {
        if (csv == null || csv.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String part : csv.split(",")) {
            if (!part.isEmpty()) {
                out.add(part);
            }
        }
        return out;
    }

    private static void appendProp(StringBuilder sb, String key, String value) {
        sb.append(escapePropKey(key)).append('=').append(escapePropValue(value)).append('\n');
    }

    private static String escapePropKey(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' || c == '=' || c == ':' || c == ' ') {
                out.append('\\');
            }
            out.append(c);
        }
        return out.toString();
    }

    private static String escapePropValue(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') {
                out.append("\\\\");
            } else if (c == '\n') {
                out.append("\\n");
            } else if (c == '\r') {
                out.append("\\r");
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }
}
