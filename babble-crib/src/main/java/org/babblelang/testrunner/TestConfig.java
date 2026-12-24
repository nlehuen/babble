package org.babblelang.testrunner;

import com.fasterxml.jackson.jr.ob.JSON;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.babblelang.crib.CribMode;

/**
 * Resolved configuration for {@code babble -test}, {@code babble -test --watch}, {@code babble-crib
 * --watch}, and Maven {@code babble:test} ({@code BIP088-D6}).
 *
 * <p>Precedence: {@code CLI flags > babble-test.json > pom.xml > built-in defaults}.
 */
public record TestConfig(
        Path rootDir,
        List<Path> targetPaths,
        List<Path> searchPaths,
        List<String> includes,
        List<String> excludes,
        List<CribMode> modes,
        boolean parity,
        String filter,
        String tag,
        String excludeTag,
        long seed,
        boolean updateSnapshots,
        boolean ci,
        boolean coverage,
        int workers,
        long timeoutMs,
        String format,
        Path reportJson,
        Path reportJunitDir,
        boolean watch,
        boolean affectedOnly,
        long debounceMs,
        String host,
        int port,
        boolean openBrowser) {

    public static final String DEFAULT_HOST = "127.0.0.1";
    public static final int DEFAULT_WATCH_PORT = 7332;
    public static final long DEFAULT_TIMEOUT_MS = 30_000L;
    public static final long DEFAULT_DEBOUNCE_MS = 100L;
    public static final List<String> DEFAULT_INCLUDES = List.of("**/*_test.ba");
    public static final List<String> DEFAULT_EXCLUDES =
            List.of("target/**", ".git/**", ".m2/**", "node_modules/**", ".idea/**", ".vscode/**");

    private static final Pattern POM_TAG =
            Pattern.compile(
                    "<(sourceDirectory|testSourceDirectory|searchPath)>\\s*([^<]+?)\\s*</\\1>");

    public TestConfig {
        rootDir = rootDir.toAbsolutePath().normalize();
        targetPaths = List.copyOf(targetPaths);
        searchPaths = List.copyOf(searchPaths);
        includes = includes.isEmpty() ? DEFAULT_INCLUDES : List.copyOf(includes);
        excludes = excludes.isEmpty() ? DEFAULT_EXCLUDES : List.copyOf(excludes);
        modes = modes.isEmpty() ? List.of(CribMode.O1) : List.copyOf(modes);
        filter = filter != null ? filter : "";
        tag = tag != null ? tag : "";
        excludeTag = excludeTag != null ? excludeTag : "";
        format = format != null ? format : "pretty";
        host = host != null && !host.isBlank() ? host : DEFAULT_HOST;
        if (timeoutMs <= 0) {
            timeoutMs = DEFAULT_TIMEOUT_MS;
        }
        if (debounceMs < 0) {
            debounceMs = DEFAULT_DEBOUNCE_MS;
        }
        if (workers <= 0) {
            workers = Math.max(1, Math.min(8, Runtime.getRuntime().availableProcessors()));
        }
    }

    public boolean isLoopbackHost() {
        String h = host.trim().toLowerCase(Locale.ROOT);
        return h.equals("127.0.0.1")
                || h.equals("localhost")
                || h.equals("::1")
                || h.equals("[::1]");
    }

    /**
     * Loads defaults from {@code pom.xml} and optional {@code babble-test.json} under {@code root}.
     */
    @SuppressWarnings("unchecked")
    public static Builder loadDefaults(Path root) {
        Path normRoot = root.toAbsolutePath().normalize();
        Builder b = new Builder(normRoot);

        // 1. Static pom.xml discovery (BIP086-D7 / BIP088-D6)
        Path pom = normRoot.resolve("pom.xml");
        if (Files.isRegularFile(pom)) {
            try {
                String xml = Files.readString(pom, StandardCharsets.UTF_8);
                Matcher m = POM_TAG.matcher(xml);
                while (m.find()) {
                    String tag = m.group(1);
                    String raw =
                            m.group(2).replace("${project.basedir}", normRoot.toString()).trim();
                    if (raw.contains("${")) {
                        continue;
                    }
                    switch (tag) {
                        case "sourceDirectory", "testSourceDirectory", "searchPath" -> {
                            Path p = resolveAgainst(normRoot, raw);
                            if (Files.isDirectory(p)) {
                                b.searchPaths.add(p);
                            }
                        }
                        case "exclude" -> b.excludes.add(raw);
                        default -> {}
                    }
                }
            } catch (IOException ignored) {
                // Non-fatal: fall back to convention roots.
            }
        }
        addIfDir(b.searchPaths, normRoot.resolve("src/main/babble"));
        addIfDir(b.searchPaths, normRoot.resolve("src/test/babble"));

        // 2. Optional babble-test.json overrides pom.xml defaults
        Path cfgFile = normRoot.resolve("babble-test.json");
        if (Files.isRegularFile(cfgFile)) {
            try {
                Map<String, Object> map =
                        JSON.std.mapFrom(Files.readString(cfgFile, StandardCharsets.UTF_8));
                if (map.get("roots") instanceof List<?> roots) {
                    b.targetPaths.clear();
                    for (Object item : roots) {
                        b.targetPaths.add(resolveAgainst(normRoot, String.valueOf(item)));
                    }
                }
                if (map.get("searchPaths") instanceof List<?> sps) {
                    for (Object item : sps) {
                        Path p = resolveAgainst(normRoot, String.valueOf(item));
                        if (Files.isDirectory(p)) {
                            b.searchPaths.add(p);
                        }
                    }
                }
                if (map.get("includes") instanceof List<?> incs) {
                    b.includes.clear();
                    for (Object item : incs) {
                        b.includes.add(String.valueOf(item));
                    }
                }
                if (map.get("excludes") instanceof List<?> excs) {
                    for (Object item : excs) {
                        b.excludes.add(String.valueOf(item));
                    }
                }
                if (map.get("modes") instanceof List<?> ms && !ms.isEmpty()) {
                    List<CribMode> parsed = new ArrayList<>();
                    for (Object item : ms) {
                        parsed.add(CribMode.parseOne(String.valueOf(item)));
                    }
                    b.modes = parsed;
                }
                if (map.get("parity") instanceof Boolean v) {
                    b.parity = v;
                }
                if (map.get("timeoutMs") instanceof Number n) {
                    b.timeoutMs = n.longValue();
                }
                if (map.get("workers") instanceof Number n && n.intValue() > 0) {
                    b.workers = n.intValue();
                }
                if (map.get("updateSnapshots") instanceof Boolean v) {
                    b.updateSnapshots = v;
                }
                if (map.get("debounceMs") instanceof Number n) {
                    b.debounceMs = n.longValue();
                }
                if (map.get("affectedOnly") instanceof Boolean v) {
                    b.affectedOnly = v;
                }
            } catch (IOException e) {
                throw new IllegalArgumentException(
                        "Failed to read " + cfgFile + ": " + e.getMessage(), e);
            }
        }
        return b;
    }

    private static Path resolveAgainst(Path root, String raw) {
        Path p = Path.of(raw);
        return (p.isAbsolute() ? p : root.resolve(p)).toAbsolutePath().normalize();
    }

    private static void addIfDir(Set<Path> out, Path dir) {
        if (Files.isDirectory(dir)) {
            out.add(dir.toAbsolutePath().normalize());
        }
    }

    public static final class Builder {
        public Path rootDir;
        public final List<Path> targetPaths = new ArrayList<>();
        public final Set<Path> searchPaths = new LinkedHashSet<>();
        public final List<String> includes = new ArrayList<>(DEFAULT_INCLUDES);
        public final Set<String> excludes = new LinkedHashSet<>(DEFAULT_EXCLUDES);
        public List<CribMode> modes = List.of(CribMode.O1);
        public boolean parity = false;
        public String filter = "";
        public String tag = "";
        public String excludeTag = "";
        public long seed = 0L;
        public boolean updateSnapshots = false;
        public boolean ci = false;
        public boolean coverage = false;
        public int workers = 0;
        public long timeoutMs = DEFAULT_TIMEOUT_MS;
        public String format = "pretty";
        public Path reportJson = null;
        public Path reportJunitDir = null;
        public boolean watch = false;
        public boolean affectedOnly = false;
        public long debounceMs = DEFAULT_DEBOUNCE_MS;
        public String host = DEFAULT_HOST;
        public int port = DEFAULT_WATCH_PORT;
        public boolean openBrowser = false;

        public Builder(Path rootDir) {
            this.rootDir = rootDir.toAbsolutePath().normalize();
        }

        public TestConfig build() {
            return new TestConfig(
                    rootDir,
                    targetPaths,
                    new ArrayList<>(searchPaths),
                    includes,
                    new ArrayList<>(excludes),
                    modes,
                    parity,
                    filter,
                    tag,
                    excludeTag,
                    seed,
                    ci ? false : updateSnapshots,
                    ci,
                    coverage,
                    workers,
                    timeoutMs,
                    format,
                    reportJson,
                    reportJunitDir,
                    watch,
                    affectedOnly,
                    debounceMs,
                    host,
                    port,
                    openBrowser);
        }
    }
}
