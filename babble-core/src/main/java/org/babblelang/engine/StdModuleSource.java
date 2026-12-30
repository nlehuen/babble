package org.babblelang.engine;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.common.LogicalPaths;
import org.babblelang.runtime.jvm.BabbleException;
import org.babblelang.runtime.jvm.Module;

/**
 * Target-aware module source composing a primary {@link ModuleSource}, optional {@code babble.path}
 * ({@code -I}) search roots, and the embedded {@code org/babblelang/std/} standard library ({@code
 * BIP051-D3}, {@code BIP051-D4}, {@code BIP051-D5}, {@code BIP051-D14}).
 *
 * <p>Resolution rules:
 *
 * <ul>
 *   <li>{@code std/<path>} probes {@code babble.path} roots first (unless {@code allowStdOverride}
 *       is {@code false}) and then embedded {@code org/babblelang/std/} resources using {@link
 *       CompilationTarget#overlaySuffixes()} (or {@code [".ba"]} when test-only {@code
 *       -Dbabble.std.forcePortable=true} is active). Canonical {@link ModuleId#displayName()} is
 *       always {@code std/<path>}.
 *   <li>{@code std/<path>.ba} fails with an actionable hint pointing to {@code
 *       import("std/<path>")}.
 *   <li>Relative {@code .ba} imports inside a {@code std/...} module (such as {@code
 *       internal/fdlibm.ba}) resolve inside the same {@code std} search chain.
 *   <li>Non-relative user {@code .ba} imports (not starting with {@code ./}, {@code ../}, or {@code
 *       /}) probe {@code primary} first and fall back to {@code babble.path} roots left-to-right.
 * </ul>
 */
public final class StdModuleSource implements ModuleSource {
    /** Classpath resource directory containing the embedded standard library. */
    public static final String STD_RESOURCE_PREFIX = "org/babblelang/std";

    /**
     * Test-only system property forcing portable {@code .ba} resolution instead of target overlays.
     */
    public static final String FORCE_PORTABLE_PROP = "babble.std.forcePortable";

    private static final ClassPathModuleSource EMBEDDED_STD =
            new ClassPathModuleSource(StdModuleSource.class.getClassLoader(), STD_RESOURCE_PREFIX);

    private record ResolvedStd(
            ModuleSource backing, ModuleId backingId, String logicalRel, boolean internalFile) {}

    private final ModuleSource primary;
    private final List<ModuleSource> searchPath;
    private final ModuleSource embeddedStd;
    private final CompilationTarget target;
    private final boolean allowStdOverride;
    private final boolean forcePortable;

    private final Map<String, ResolvedStd> resolvedStd = new ConcurrentHashMap<>();
    private final Map<String, ModuleSource> pathBacked = new ConcurrentHashMap<>();

    public StdModuleSource(
            ModuleSource primary,
            List<ModuleSource> searchPath,
            CompilationTarget target,
            boolean allowStdOverride) {
        this(
                primary,
                searchPath,
                EMBEDDED_STD,
                target,
                allowStdOverride,
                Boolean.getBoolean(FORCE_PORTABLE_PROP));
    }

    public StdModuleSource(
            ModuleSource primary,
            List<ModuleSource> searchPath,
            ModuleSource embeddedStd,
            CompilationTarget target,
            boolean allowStdOverride,
            boolean forcePortable) {
        this.primary = Objects.requireNonNull(primary, "primary");
        this.searchPath = searchPath == null ? List.of() : List.copyOf(searchPath);
        this.embeddedStd = Objects.requireNonNull(embeddedStd, "embeddedStd");
        this.target = Objects.requireNonNull(target, "target");
        this.allowStdOverride = allowStdOverride;
        this.forcePortable = forcePortable;
    }

    public ModuleSource primary() {
        return primary;
    }

    public List<ModuleSource> searchPath() {
        return searchPath;
    }

    public CompilationTarget target() {
        return target;
    }

    public boolean allowStdOverride() {
        return allowStdOverride;
    }

    public boolean forcePortable() {
        return forcePortable;
    }

    boolean usesDefaultEmbeddedStd() {
        return EMBEDDED_STD.equals(embeddedStd);
    }

    /**
     * Whether {@code module} comes from the embedded standard library now, with no {@code
     * babble.path} root overriding it.
     */
    boolean servesEmbedded(ModuleId module) {
        if (searchPath.isEmpty() || !allowStdOverride) {
            return true;
        }
        try {
            ResolvedStd std = lookupOrReconstructStd(module);
            ResolvedStd active = std != null ? probeActive(std) : null;
            return active != null && active.backing() == embeddedStd;
        } catch (IOException e) {
            return false;
        }
    }

    static StdModuleSource canonicalEmbedded(CompilationTarget target, boolean forcePortable) {
        return new StdModuleSource(
                new MapModuleSource(Map.of()),
                List.of(),
                EMBEDDED_STD,
                target,
                false,
                forcePortable);
    }

    /**
     * Parses a {@code File.pathSeparator}-delimited {@code babble.path} string into search roots.
     */
    public static List<ModuleSource> parseSearchPath(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            return List.of();
        }
        List<ModuleSource> roots = new ArrayList<>();
        for (String part : rawPath.split(java.util.regex.Pattern.quote(File.pathSeparator))) {
            String trimmed = part.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            Path dir = Path.of(trimmed);
            if (Files.isDirectory(dir)) {
                try {
                    roots.add(FileModuleSource.rooted(dir));
                } catch (IOException ignored) {
                    // Unreadable root: skip cleanly.
                }
            }
        }
        return List.copyOf(roots);
    }

    /** Converts a list of filesystem directories into rooted {@link FileModuleSource}s. */
    public static List<ModuleSource> fromDirectories(List<Path> dirs) throws IOException {
        if (dirs == null || dirs.isEmpty()) {
            return List.of();
        }
        List<ModuleSource> roots = new ArrayList<>(dirs.size());
        for (Path dir : dirs) {
            roots.add(FileModuleSource.rooted(dir));
        }
        return List.copyOf(roots);
    }

    @Override
    public ModuleId resolve(String name, ModuleId importer) throws IOException {
        if (Module.isStdWithBaExtension(name)) {
            String stripped = name.substring(0, name.length() - Module.EXTENSION.length());
            throw new BabbleException(
                    "Use import(\""
                            + stripped
                            + "\") without the .ba suffix for standard library modules");
        }
        if (Module.isStdPath(name)) {
            return resolveStdModule(name);
        }
        String stdImporterRel = stdLogicalRelOf(importer);
        if (stdImporterRel != null) {
            return resolveStdInternalFile(name, stdImporterRel);
        }
        // If the importing module itself came from a babble.path search root (including across a
        // fresh runtime StdModuleSource), resolve its relative and sibling imports against that
        // search root first so multi-file libraries under -I resolve internal modules cleanly.
        ModuleSource importerRoot = importer != null ? pathBacked.get(importer.key()) : null;
        if (importerRoot == null && importer != null && !searchPath.isEmpty()) {
            String impName =
                    importer.displayName() != null ? importer.displayName() : importer.key();
            if (safeResolve(primary, impName, null) == null) {
                for (ModuleSource root : searchPath) {
                    if (safeResolve(root, impName, null) != null) {
                        importerRoot = root;
                        pathBacked.put(importer.key(), root);
                        break;
                    }
                }
            }
        }
        if (importerRoot != null) {
            ModuleId inSameRoot = safeResolve(importerRoot, name, importer);
            if (inSameRoot != null) {
                pathBacked.put(inSameRoot.key(), importerRoot);
                return inSameRoot;
            }
        }
        // User .ba module: probe primary first, then babble.path for non-relative paths
        // (BIP051-D14).
        NoSuchFileException primaryMissing = null;
        ModuleId id = null;
        try {
            id = primary.resolve(name, importer);
        } catch (NoSuchFileException e) {
            if (searchPath.isEmpty() || isExplicitlyRelativeOrAbsolute(name)) {
                throw e;
            }
            primaryMissing = e;
        }
        if (id != null) {
            return id;
        }
        if (!searchPath.isEmpty() && !isExplicitlyRelativeOrAbsolute(name)) {
            for (ModuleSource root : searchPath) {
                ModuleId found = safeResolve(root, name, null);
                if (found != null) {
                    pathBacked.put(found.key(), root);
                    return found;
                }
            }
        }
        if (primaryMissing != null) {
            throw primaryMissing;
        }
        return null;
    }

    @Override
    public ModuleId identify(String sourceName) {
        if (Module.isStdPath(sourceName)) {
            try {
                return resolveStdModule(sourceName);
            } catch (IOException | RuntimeException e) {
                return null;
            }
        }
        return primary.identify(sourceName);
    }

    @Override
    public ModuleText read(ModuleId module) throws IOException {
        ResolvedStd std = lookupOrReconstructStd(module);
        if (std != null) {
            ResolvedStd active = probeActive(std);
            if (active == null) {
                throw new IOException("No such module: " + module.displayName());
            }
            resolvedStd.put(module.key(), active);
            ModuleText text = active.backing().read(active.backingId());
            return new ModuleText(text.text(), active.backingId().key() + ":" + text.version());
        }
        ModuleSource fromPath = pathBacked.get(module.key());
        if (fromPath != null) {
            return fromPath.read(module);
        }
        return primary.read(module);
    }

    @Override
    public String version(ModuleId module) throws IOException {
        ResolvedStd std = lookupOrReconstructStd(module);
        if (std != null) {
            ResolvedStd active = probeActive(std);
            if (active == null) {
                throw new IOException("No such module: " + module.displayName());
            }
            resolvedStd.put(module.key(), active);
            return active.backingId().key() + ":" + active.backing().version(active.backingId());
        }
        ModuleSource fromPath = pathBacked.get(module.key());
        if (fromPath != null) {
            return fromPath.version(module);
        }
        return primary.version(module);
    }

    private String stdLogicalRelOf(ModuleId id) {
        if (id == null) {
            return null;
        }
        ResolvedStd cached = resolvedStd.get(id.key());
        if (cached != null) {
            return cached.logicalRel();
        }
        if ((id.key().startsWith("std:") || id.key().startsWith("std-file:"))
                && id.displayName() != null
                && id.displayName().startsWith(Module.STD_PREFIX)) {
            return id.displayName().substring(Module.STD_PREFIX.length());
        }
        return null;
    }

    private ResolvedStd lookupOrReconstructStd(ModuleId id) throws IOException {
        if (id == null) {
            return null;
        }
        ResolvedStd cached = resolvedStd.get(id.key());
        if (cached != null) {
            return cached;
        }
        if (id.displayName() != null && id.displayName().startsWith(Module.STD_PREFIX)) {
            String rel = id.displayName().substring(Module.STD_PREFIX.length());
            if (id.key().startsWith("std:")) {
                return probeStdOverlay(rel);
            }
            if (id.key().startsWith("std-file:")) {
                return probeStdInternal(rel);
            }
        }
        return null;
    }

    /** Returns the resolved backing source path/key for a resolved {@code std/...} module id. */
    public ModuleId backingIdOf(ModuleId module) {
        ResolvedStd std = module != null ? resolvedStd.get(module.key()) : null;
        return std != null ? std.backingId() : null;
    }

    /**
     * Returns the embedded stdlib resource path relative to {@code org/babblelang/} (for example
     * {@code "std/math.jvm.ba"} or {@code "std/internal/col_list.ba"}) when {@code module} resolved
     * to the embedded stdlib rather than a {@code babble.path} override, or {@code null} otherwise.
     */
    public String embeddedStdPathOf(ModuleId module) {
        ResolvedStd std = module != null ? resolvedStd.get(module.key()) : null;
        if (std == null || std.backing() != embeddedStd) {
            return null;
        }
        String rel = std.backingId().displayName();
        if (rel == null || rel.isEmpty()) {
            return null;
        }
        return Module.STD_PREFIX + rel;
    }

    private ModuleId resolveStdModule(String name) throws IOException {
        String rawRel = name.substring(Module.STD_PREFIX.length());
        String rel = LogicalPaths.normalize(rawRel);
        if (rel == null || rel.isEmpty()) {
            throw new BabbleException("Cannot import " + name + ": invalid standard library path");
        }
        ResolvedStd found = probeStdOverlay(rel);
        if (found == null) {
            if (existsOnAnyOtherTarget(rel)) {
                throw new BabbleException(
                        "Module " + name + " is not available on target " + target.cliName());
            }
            throw new BabbleException("No such standard library module: " + name);
        }
        String displayName = Module.STD_PREFIX + rel;
        String key = "std:" + rel + "@" + target.cliName();
        resolvedStd.put(key, found);
        return new ModuleId(key, displayName);
    }

    private ModuleId resolveStdInternalFile(String name, String importerLogicalRel)
            throws IOException {
        String rel = LogicalPaths.resolve(name, importerLogicalRel);
        if (rel == null) {
            return null;
        }
        ResolvedStd found = probeStdInternal(rel);
        if (found == null) {
            return null;
        }
        String displayName = Module.STD_PREFIX + rel;
        String key = "std-file:" + rel + "@" + target.cliName();
        resolvedStd.put(key, found);
        return new ModuleId(key, displayName);
    }

    private ResolvedStd probeActive(ResolvedStd prev) throws IOException {
        return prev.internalFile()
                ? probeStdInternal(prev.logicalRel())
                : probeStdOverlay(prev.logicalRel());
    }

    private boolean existsOnAnyOtherTarget(String rel) throws IOException {
        for (CompilationTarget other : CompilationTarget.values()) {
            if (other == target) {
                continue;
            }
            for (String suffix : other.overlaySuffixes()) {
                if (allowStdOverride) {
                    for (ModuleSource root : searchPath) {
                        if (safeResolve(root, Module.STD_PREFIX + rel + suffix, null) != null) {
                            return true;
                        }
                    }
                }
                if (safeResolve(embeddedStd, rel + suffix, null) != null) {
                    return true;
                }
            }
        }
        return false;
    }

    private ResolvedStd probeStdOverlay(String rel) throws IOException {
        List<String> suffixes =
                forcePortable ? List.of(Module.EXTENSION) : target.overlaySuffixes();
        if (allowStdOverride) {
            for (ModuleSource root : searchPath) {
                for (String suffix : suffixes) {
                    String candidate = Module.STD_PREFIX + rel + suffix;
                    ModuleId found = safeResolve(root, candidate, null);
                    if (found != null) {
                        return new ResolvedStd(root, found, rel, false);
                    }
                }
            }
        }
        for (String suffix : suffixes) {
            String candidate = rel + suffix;
            ModuleId found = safeResolve(embeddedStd, candidate, null);
            if (found != null) {
                return new ResolvedStd(embeddedStd, found, rel, false);
            }
        }
        return null;
    }

    private ResolvedStd probeStdInternal(String rel) throws IOException {
        if (allowStdOverride) {
            for (ModuleSource root : searchPath) {
                ModuleId found = safeResolve(root, Module.STD_PREFIX + rel, null);
                if (found != null) {
                    return new ResolvedStd(root, found, rel, true);
                }
            }
        }
        ModuleId found = safeResolve(embeddedStd, rel, null);
        if (found != null) {
            return new ResolvedStd(embeddedStd, found, rel, true);
        }
        return null;
    }

    private static ModuleId safeResolve(ModuleSource source, String name, ModuleId importer)
            throws IOException {
        try {
            return source.resolve(name, importer);
        } catch (NoSuchFileException e) {
            return null;
        }
    }

    private static boolean isExplicitlyRelativeOrAbsolute(String name) {
        return name.startsWith("./")
                || name.startsWith("../")
                || name.startsWith("/")
                || name.startsWith("\\");
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof StdModuleSource other)) {
            return false;
        }
        return allowStdOverride == other.allowStdOverride
                && forcePortable == other.forcePortable
                && target == other.target
                && primary.equals(other.primary)
                && searchPath.equals(other.searchPath)
                && embeddedStd.equals(other.embeddedStd);
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                primary, searchPath, embeddedStd, target, allowStdOverride, forcePortable);
    }

    @Override
    public String toString() {
        return "std-aware(" + target.cliName() + ", " + primary + ")";
    }
}
