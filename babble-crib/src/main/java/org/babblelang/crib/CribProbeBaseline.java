package org.babblelang.crib;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.PatternSyntaxException;

/**
 * Discovers suite {@code .batest.md} files for {@code probeBaseline=<glob>}, measures what lines,
 * methods, and branch arms the suite already reaches in each probe's crediting modes, and caches
 * results per probe with automatic invalidation on suite file edits and {@code POST /recycle}
 * ({@code BIP041-I6}).
 */
final class CribProbeBaseline {

    /** One matched suite file and its metadata used for fingerprinting. */
    record MatchedFile(String relativePath, Path path, long size, long lastModifiedMillis) {}

    /** Matched files and their content-metadata fingerprint for one {@code probeBaseline} glob. */
    record FileMatch(String normalizedGlob, List<MatchedFile> files, String fingerprint) {}

    /** Baseline reachability of one branch arm. */
    record ArmBaseline(String name, long site, long bci, boolean reached) {}

    /** Baseline reachability of one probe (line, method, or branch). */
    record ProbeBaseline(boolean reached, List<ArmBaseline> arms) {}

    /** Complete baseline data attached to one {@code POST /crib} request. */
    record BaselineSnapshot(
            String glob,
            int fileCount,
            long elapsedMs,
            boolean cached,
            Map<String, ProbeBaseline> byLocation,
            String failure) {}

    private record CacheKey(
            String probeLocation, String normalizedGlob, boolean forcePortable, boolean verify) {}

    private record CachedEntry(String fingerprint, ProbeBaseline baseline) {}

    private record LockKey(String normalizedGlob, boolean forcePortable, boolean verify) {}

    private record ArmKey(String name, long site, long bci) {}

    private final CribConfig config;
    private final CribWorkerPool pool;
    private final ConcurrentHashMap<CacheKey, CachedEntry> cache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<LockKey, ReentrantLock> locks = new ConcurrentHashMap<>();

    CribProbeBaseline(CribConfig config, CribWorkerPool pool) {
        this.config = config;
        this.pool = pool;
    }

    /** Clears all cached baseline measurements (called on {@code POST /recycle}). */
    void clear() {
        cache.clear();
    }

    /** Number of cached per-probe baseline entries currently held. */
    int cacheSize() {
        return cache.size();
    }

    /** Matches {@code rawGlob} under {@link CribConfig#root()}. */
    FileMatch matchFiles(String rawGlob) {
        return matchFiles(config.root(), rawGlob);
    }

    /**
     * Validates {@code rawGlob} relative to {@code root}, walks matching {@code .batest.md} files
     * without escaping {@code root}, excludes quarantined {@code jailbreaks/} unless explicitly
     * named, and returns a deterministically sorted list plus a path/size/mtime fingerprint.
     *
     * @throws IllegalArgumentException for invalid globs, path traversal, or zero matching files
     */
    static FileMatch matchFiles(Path root, String rawGlob) {
        if (rawGlob == null || rawGlob.isBlank()) {
            throw new IllegalArgumentException("probeBaseline must not be blank");
        }
        String normalized = normalizeGlob(rawGlob);
        Path rootAbs = root.toAbsolutePath().normalize();
        Path rootReal;
        try {
            rootReal = rootAbs.toRealPath();
        } catch (IOException e) {
            throw new IllegalArgumentException("Cannot access --root directory: " + rootAbs, e);
        }

        // Ergonomics: a plain directory path like "babble-tests/src/test/batest" expands to
        // "babble-tests/src/test/batest/**".
        String pattern = normalized;
        if (!hasGlobMeta(pattern)) {
            Path literal = rootAbs.resolve(pattern).normalize();
            if (Files.isDirectory(literal)) {
                pattern = pattern + "/**";
            }
        }

        List<PathMatcher> matchers = buildMatchers(pattern, rawGlob);
        boolean includeJailbreaks = mentionsJailbreaks(pattern);

        String staticPrefix = staticDirectoryPrefix(pattern);
        Path walkStart =
                staticPrefix.isEmpty() ? rootAbs : rootAbs.resolve(staticPrefix).normalize();
        if (!Files.exists(walkStart)) {
            throw new IllegalArgumentException(
                    "probeBaseline '" + rawGlob + "' matched no .batest.md files under " + rootAbs);
        }
        Path walkStartReal;
        try {
            walkStartReal = walkStart.toRealPath();
        } catch (IOException e) {
            throw new IllegalArgumentException(
                    "Cannot access probeBaseline path '" + rawGlob + "': " + e.getMessage(), e);
        }
        if (!walkStartReal.startsWith(rootReal)) {
            throw new IllegalArgumentException(
                    "probeBaseline '" + rawGlob + "' escapes --root (" + rootAbs + ")");
        }

        List<MatchedFile> matched = new ArrayList<>();
        try {
            if (Files.isRegularFile(walkStart)) {
                BasicFileAttributes attrs =
                        Files.readAttributes(walkStart, BasicFileAttributes.class);
                maybeAddFile(
                        rootAbs, rootReal, walkStart, attrs, matchers, includeJailbreaks, matched);
            } else {
                Files.walkFileTree(
                        walkStart,
                        new SimpleFileVisitor<>() {
                            @Override
                            public FileVisitResult preVisitDirectory(
                                    Path dir, BasicFileAttributes attrs) {
                                try {
                                    Path real = dir.toRealPath();
                                    if (!real.startsWith(rootReal)) {
                                        return FileVisitResult.SKIP_SUBTREE;
                                    }
                                } catch (IOException e) {
                                    return FileVisitResult.SKIP_SUBTREE;
                                }
                                if (!dir.equals(rootAbs)) {
                                    String rel =
                                            rootAbs.relativize(dir).toString().replace('\\', '/');
                                    if (isSkippedDirectory(rel, includeJailbreaks)) {
                                        return FileVisitResult.SKIP_SUBTREE;
                                    }
                                }
                                return FileVisitResult.CONTINUE;
                            }

                            @Override
                            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                                maybeAddFile(
                                        rootAbs,
                                        rootReal,
                                        file,
                                        attrs,
                                        matchers,
                                        includeJailbreaks,
                                        matched);
                                return FileVisitResult.CONTINUE;
                            }

                            @Override
                            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                                return FileVisitResult.CONTINUE;
                            }
                        });
            }
        } catch (IOException e) {
            throw new IllegalArgumentException(
                    "Failed to scan probeBaseline '" + rawGlob + "': " + e.getMessage(), e);
        }

        if (matched.isEmpty()) {
            throw new IllegalArgumentException(
                    "probeBaseline '" + rawGlob + "' matched no .batest.md files under " + rootAbs);
        }
        matched.sort(Comparator.comparing(MatchedFile::relativePath));
        return new FileMatch(pattern, List.copyOf(matched), computeFingerprint(matched));
    }

    /**
     * Returns baseline reachability for {@code probes} over {@code match}, serving cached entries
     * whose file fingerprint still matches and measuring only uncached probes in their crediting
     * modes.
     */
    BaselineSnapshot measure(
            String rawGlob,
            FileMatch match,
            List<CribProbeResolver.ResolvedProbe> probes,
            boolean verify,
            long timeoutMs,
            boolean forcePortable)
            throws IOException, InterruptedException {
        Map<String, ProbeBaseline> result = new LinkedHashMap<>();
        List<CribProbeResolver.ResolvedProbe> missing =
                collectMissing(match, probes, forcePortable, verify, result);
        if (missing.isEmpty()) {
            return new BaselineSnapshot(
                    rawGlob, match.files().size(), 0L, true, Map.copyOf(result), null);
        }

        LockKey lockKey = new LockKey(match.normalizedGlob(), forcePortable, verify);
        ReentrantLock lock = locks.computeIfAbsent(lockKey, k -> new ReentrantLock());
        lock.lock();
        try {
            result.clear();
            missing = collectMissing(match, probes, forcePortable, verify, result);
            if (missing.isEmpty()) {
                return new BaselineSnapshot(
                        rawGlob, match.files().size(), 0L, true, Map.copyOf(result), null);
            }

            long startNanos = System.nanoTime();
            Map<CribMode, List<CribProbeResolver.ResolvedProbe>> byMode = new LinkedHashMap<>();
            Map<String, MutableBaseline> accum = new LinkedHashMap<>();

            for (CribProbeResolver.ResolvedProbe probe : missing) {
                List<String> crediting = probe.scope().creditingModes();
                if (crediting.isEmpty()) {
                    // Excluded scope: never credited by the gate, no baseline run needed.
                    ProbeBaseline empty = new ProbeBaseline(false, List.of());
                    result.put(probe.location(), empty);
                    cache.put(
                            new CacheKey(
                                    probe.location(),
                                    match.normalizedGlob(),
                                    forcePortable,
                                    verify),
                            new CachedEntry(match.fingerprint(), empty));
                    continue;
                }
                accum.put(
                        probe.location(),
                        new MutableBaseline(probe.spec().kind() == CribProbeSpec.Kind.BRANCH));
                for (String modeLabel : crediting) {
                    CribMode mode = CribMode.parseOne(modeLabel);
                    byMode.computeIfAbsent(mode, k -> new ArrayList<>()).add(probe);
                }
            }

            String failure = null;
            if (!byMode.isEmpty()) {
                List<CribWorkerPool.BaselineFile> baselineFiles = readFiles(match.files());
                failure =
                        evaluateByMode(
                                byMode, baselineFiles, verify, timeoutMs, forcePortable, accum);
            }

            long elapsedMs = Math.max(1L, (System.nanoTime() - startNanos) / 1_000_000L);
            for (Map.Entry<String, MutableBaseline> entry : accum.entrySet()) {
                ProbeBaseline built = entry.getValue().freeze();
                result.put(entry.getKey(), built);
                if (failure == null) {
                    cache.put(
                            new CacheKey(
                                    entry.getKey(), match.normalizedGlob(), forcePortable, verify),
                            new CachedEntry(match.fingerprint(), built));
                }
            }
            return new BaselineSnapshot(
                    rawGlob, match.files().size(), elapsedMs, false, Map.copyOf(result), failure);
        } finally {
            lock.unlock();
        }
    }

    private record BaselineShard(
            CribMode mode,
            List<CribWorkerPool.BaselineFile> files,
            List<CribProbeResolver.ResolvedProbe> probes) {}

    private String evaluateByMode(
            Map<CribMode, List<CribProbeResolver.ResolvedProbe>> byMode,
            List<CribWorkerPool.BaselineFile> baselineFiles,
            boolean verify,
            long timeoutMs,
            boolean forcePortable,
            Map<String, MutableBaseline> accum)
            throws InterruptedException {
        int workerCount = Math.max(1, config.workers());
        if (workerCount <= 1) {
            for (Map.Entry<CribMode, List<CribProbeResolver.ResolvedProbe>> entry :
                    byMode.entrySet()) {
                CribMode mode = entry.getKey();
                List<CribProbeResolver.ResolvedProbe> modeProbes = entry.getValue();
                List<CribWorkerPool.BaselineFile> orderedFiles =
                        prioritizeFiles(baselineFiles, modeProbes);
                CribDebugSession.ProbeRun run =
                        pool.evaluateBaseline(
                                mode, orderedFiles, modeProbes, verify, timeoutMs, forcePortable);
                if (run.failure() != null) {
                    return run.failure();
                }
                mergeRun(modeProbes, run, accum);
            }
            return null;
        }

        int shardsPerMode = Math.max(1, (workerCount + byMode.size() - 1) / byMode.size());
        List<BaselineShard> shards = new ArrayList<>();
        for (Map.Entry<CribMode, List<CribProbeResolver.ResolvedProbe>> entry : byMode.entrySet()) {
            CribMode mode = entry.getKey();
            List<CribProbeResolver.ResolvedProbe> modeProbes = entry.getValue();
            List<CribWorkerPool.BaselineFile> ordered = prioritizeFiles(baselineFiles, modeProbes);
            int shardCount =
                    ordered.size() < 8
                            ? 1
                            : Math.min(shardsPerMode, Math.max(1, ordered.size() / 4));
            if (shardCount <= 1) {
                shards.add(new BaselineShard(mode, ordered, modeProbes));
            } else {
                int total = ordered.size();
                for (int s = 0; s < shardCount; s++) {
                    int from = (s * total) / shardCount;
                    int to = ((s + 1) * total) / shardCount;
                    if (from < to) {
                        shards.add(new BaselineShard(mode, ordered.subList(from, to), modeProbes));
                    }
                }
            }
        }

        if (shards.size() <= 1) {
            BaselineShard only = shards.get(0);
            CribDebugSession.ProbeRun run =
                    pool.evaluateBaseline(
                            only.mode(),
                            only.files(),
                            only.probes(),
                            verify,
                            timeoutMs,
                            forcePortable);
            if (run.failure() != null) {
                return run.failure();
            }
            mergeRun(only.probes(), run, accum);
            return null;
        }

        int threads = Math.min(workerCount, shards.size());
        ExecutorService exec =
                Executors.newFixedThreadPool(
                        threads,
                        r -> {
                            Thread t = new Thread(r, "crib-baseline");
                            t.setDaemon(true);
                            return t;
                        });
        try {
            List<Future<CribDebugSession.ProbeRun>> futures = new ArrayList<>(shards.size());
            for (BaselineShard shard : shards) {
                futures.add(
                        exec.submit(() ->
                                pool.evaluateBaseline(
                                        shard.mode(),
                                        shard.files(),
                                        shard.probes(),
                                        verify,
                                        timeoutMs,
                                        forcePortable)));
            }
            for (int i = 0; i < shards.size(); i++) {
                CribDebugSession.ProbeRun run;
                try {
                    run = futures.get(i).get();
                } catch (InterruptedException ie) {
                    for (Future<?> f : futures) {
                        f.cancel(true);
                    }
                    throw ie;
                } catch (ExecutionException ee) {
                    for (Future<?> f : futures) {
                        f.cancel(true);
                    }
                    Throwable cause = ee.getCause();
                    if (cause instanceof InterruptedException ie) {
                        throw ie;
                    }
                    return "baseline shard failed: "
                            + (cause != null ? cause.getMessage() : ee.getMessage());
                }
                if (run.failure() != null) {
                    for (Future<?> f : futures) {
                        f.cancel(true);
                    }
                    return run.failure();
                }
                mergeRun(shards.get(i).probes(), run, accum);
            }
            return null;
        } finally {
            exec.shutdownNow();
        }
    }

    private List<CribProbeResolver.ResolvedProbe> collectMissing(
            FileMatch match,
            List<CribProbeResolver.ResolvedProbe> probes,
            boolean forcePortable,
            boolean verify,
            Map<String, ProbeBaseline> hits) {
        List<CribProbeResolver.ResolvedProbe> missing = new ArrayList<>();
        for (CribProbeResolver.ResolvedProbe probe : probes) {
            CacheKey key =
                    new CacheKey(probe.location(), match.normalizedGlob(), forcePortable, verify);
            CachedEntry entry = cache.get(key);
            if (entry != null && entry.fingerprint().equals(match.fingerprint())) {
                hits.put(probe.location(), entry.baseline());
            } else {
                missing.add(probe);
            }
        }
        return missing;
    }

    private static List<CribWorkerPool.BaselineFile> readFiles(List<MatchedFile> files)
            throws IOException {
        List<CribWorkerPool.BaselineFile> loaded = new ArrayList<>(files.size());
        for (MatchedFile f : files) {
            loaded.add(
                    new CribWorkerPool.BaselineFile(
                            f.relativePath(), Files.readString(f.path(), StandardCharsets.UTF_8)));
        }
        return loaded;
    }

    /**
     * Orders files likely to hit {@code modeProbes} first so {@code allBaselineTargetsReached()}
     * early-exits faster without changing coverage semantics (union over all files).
     */
    private static List<CribWorkerPool.BaselineFile> prioritizeFiles(
            List<CribWorkerPool.BaselineFile> files,
            List<CribProbeResolver.ResolvedProbe> modeProbes) {
        if (files.size() <= 1) {
            return files;
        }
        List<String> stdHints = new ArrayList<>();
        boolean anyStdlib = false;
        for (CribProbeResolver.ResolvedProbe p : modeProbes) {
            if (p.scope() == org.babblelang.batest.CoverageScopes.Scope.STDLIB) {
                anyStdlib = true;
                String host = p.hostClass();
                if (host.startsWith("babble.std.") && host.endsWith(".ba")) {
                    String mod = host.substring("babble.std.".length(), host.length() - 3);
                    int dot = mod.lastIndexOf('.');
                    stdHints.add(dot >= 0 ? mod.substring(dot + 1) : mod);
                }
            }
        }
        if (!anyStdlib) {
            return files;
        }
        List<CribWorkerPool.BaselineFile> ordered = new ArrayList<>(files);
        ordered.sort(
                Comparator.comparingInt((CribWorkerPool.BaselineFile f) -> {
                    String p = f.relativePath();
                    boolean inStd = p.startsWith("std/") || p.contains("/std/");
                    if (inStd) {
                        for (String hint : stdHints) {
                            if (p.contains(hint)) {
                                return 0;
                            }
                        }
                        return 1;
                    }
                    return 2;
                }));
        return ordered;
    }

    private static void mergeRun(
            List<CribProbeResolver.ResolvedProbe> modeProbes,
            CribDebugSession.ProbeRun run,
            Map<String, MutableBaseline> accum) {
        for (int i = 0; i < modeProbes.size(); i++) {
            CribProbeResolver.ResolvedProbe probe = modeProbes.get(i);
            MutableBaseline mb = accum.get(probe.location());
            if (mb == null) {
                continue;
            }
            if (!mb.branch) {
                if (i < run.reachedIn().size() && !run.reachedIn().get(i).isEmpty()) {
                    mb.reached = true;
                }
            } else if (i < run.arms().size()) {
                List<CribDebugSession.Arm> arms = run.arms().get(i);
                for (int a = 0; a < arms.size(); a++) {
                    CribDebugSession.Arm arm = arms.get(a);
                    boolean hit = !arm.reachedIn().isEmpty();
                    mb.recordArm(a, arm.name(), arm.site(), arm.bci(), hit);
                }
            }
        }
    }

    private static final class MutableBaseline {
        final boolean branch;
        boolean reached;
        final List<MutableArm> indexedArms = new ArrayList<>();
        final Map<ArmKey, MutableArm> keyedArms = new LinkedHashMap<>();

        MutableBaseline(boolean branch) {
            this.branch = branch;
        }

        void recordArm(int index, String name, long site, long bci, boolean hit) {
            ArmKey key = new ArmKey(name, site, bci);
            if (index < indexedArms.size()) {
                MutableArm existing = indexedArms.get(index);
                if (existing.name.equals(name) && existing.site == site && existing.bci == bci) {
                    existing.reached |= hit;
                    return;
                }
            }
            MutableArm byKey = keyedArms.get(key);
            if (byKey != null) {
                byKey.reached |= hit;
                return;
            }
            MutableArm added = new MutableArm(name, site, bci, hit);
            indexedArms.add(added);
            keyedArms.putIfAbsent(key, added);
        }

        ProbeBaseline freeze() {
            if (!branch) {
                return new ProbeBaseline(reached, List.of());
            }
            List<ArmBaseline> frozen = new ArrayList<>(indexedArms.size());
            boolean allReached = !indexedArms.isEmpty();
            for (MutableArm a : indexedArms) {
                frozen.add(new ArmBaseline(a.name, a.site, a.bci, a.reached));
                allReached &= a.reached;
            }
            return new ProbeBaseline(allReached, List.copyOf(frozen));
        }
    }

    private static final class MutableArm {
        final String name;
        final long site;
        final long bci;
        boolean reached;

        MutableArm(String name, long site, long bci, boolean reached) {
            this.name = name;
            this.site = site;
            this.bci = bci;
            this.reached = reached;
        }
    }

    // ------------------------------------------------------------------ Glob & path helpers

    private static String normalizeGlob(String raw) {
        String s = raw.trim().replace('\\', '/');
        if (s.startsWith("/")
                || (s.length() >= 2 && Character.isLetter(s.charAt(0)) && s.charAt(1) == ':')) {
            throw new IllegalArgumentException(
                    "probeBaseline must be a relative glob under --root: " + raw);
        }
        while (s.startsWith("./")) {
            s = s.substring(2);
        }
        while (s.endsWith("/") && s.length() > 1) {
            s = s.substring(0, s.length() - 1);
        }
        if (s.isEmpty() || ".".equals(s)) {
            throw new IllegalArgumentException(
                    "probeBaseline must name a file or glob pattern under --root: " + raw);
        }
        for (String seg : s.split("[/{},]")) {
            if ("..".equals(seg)) {
                throw new IllegalArgumentException(
                        "probeBaseline must not contain '..' path traversal: " + raw);
            }
        }
        return s;
    }

    private static boolean hasGlobMeta(String pattern) {
        for (int i = 0; i < pattern.length(); i++) {
            char c = pattern.charAt(i);
            if (c == '*' || c == '?' || c == '[' || c == '{') {
                return true;
            }
        }
        return false;
    }

    private static List<PathMatcher> buildMatchers(String pattern, String raw) {
        FileSystem fs = FileSystems.getDefault();
        List<PathMatcher> matchers = new ArrayList<>(2);
        try {
            matchers.add(fs.getPathMatcher("glob:" + pattern));
            // Java NIO's glob "a/**/*.batest.md" does not match zero intermediate directories
            // ("a/foo.batest.md"); add the zero-directory variant so "**/" matches 0+ levels.
            if (pattern.contains("**/")) {
                String collapsed = pattern.replace("**/", "");
                if (!collapsed.isEmpty() && !collapsed.equals(pattern)) {
                    matchers.add(fs.getPathMatcher("glob:" + collapsed));
                }
            }
        } catch (PatternSyntaxException e) {
            throw new IllegalArgumentException(
                    "Invalid probeBaseline glob '" + raw + "': " + e.getMessage(), e);
        }
        return matchers;
    }

    private static String staticDirectoryPrefix(String pattern) {
        String[] parts = pattern.split("/");
        List<String> prefix = new ArrayList<>();
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i];
            if (hasGlobMeta(p)) {
                break;
            }
            // If this is the last segment and has no meta, keep it so a single-file glob walks only
            // that file; otherwise it is a leading static directory.
            prefix.add(p);
        }
        return String.join("/", prefix);
    }

    private static boolean mentionsJailbreaks(String pattern) {
        for (String seg : pattern.split("[/{},]")) {
            if ("jailbreaks".equals(seg)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isUnderJailbreaks(String rel) {
        return rel.equals("jailbreaks")
                || rel.startsWith("jailbreaks/")
                || rel.contains("/jailbreaks/");
    }

    private static boolean isSkippedDirectory(String rel, boolean includeJailbreaks) {
        if (rel.equals(".git") || rel.startsWith(".git/")) {
            return true;
        }
        return !includeJailbreaks && isUnderJailbreaks(rel);
    }

    private static void maybeAddFile(
            Path rootAbs,
            Path rootReal,
            Path file,
            BasicFileAttributes attrs,
            List<PathMatcher> matchers,
            boolean includeJailbreaks,
            List<MatchedFile> out) {
        if (!attrs.isRegularFile() || !file.getFileName().toString().endsWith(".batest.md")) {
            return;
        }
        try {
            if (!file.toRealPath().startsWith(rootReal)) {
                return;
            }
        } catch (IOException e) {
            return;
        }
        String rel = rootAbs.relativize(file).toString().replace('\\', '/');
        if (!includeJailbreaks && isUnderJailbreaks(rel)) {
            return;
        }
        Path relPath = Path.of(rel);
        for (PathMatcher matcher : matchers) {
            if (matcher.matches(relPath)) {
                out.add(
                        new MatchedFile(
                                rel, file, attrs.size(), attrs.lastModifiedTime().toMillis()));
                return;
            }
        }
    }

    private static String computeFingerprint(List<MatchedFile> sortedFiles) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (MatchedFile f : sortedFiles) {
                md.update(f.relativePath().getBytes(StandardCharsets.UTF_8));
                md.update((byte) 0);
                md.update(
                        (f.size() + ":" + f.lastModifiedMillis() + "\n")
                                .getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
