package org.babblelang.maven;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.babblelang.runtime.jvm.ProgramIndex;

/**
 * Fingerprinted build manifest stored under {@code target/babble-status/} for incremental skips and
 * stale {@code .class} file pruning ({@code BIP055-D6}).
 */
final class CompileManifest {
    static final String SCHEMA_VERSION = "1";
    private static final String SOURCE_PREFIX = "source.";
    private static final String EMITTED_PREFIX = "emitted.";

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
    final Set<String> emittedClasses;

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
            Set<String> emittedClasses) {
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
        this.emittedClasses = new TreeSet<>(emittedClasses);
    }

    /** Returns true when all configuration, classpath, and source hashes match {@code other}. */
    boolean matchesInputs(CompileManifest other) {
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
                && Objects.equals(classpathFingerprint, other.classpathFingerprint)
                && Objects.equals(sourceHashes, other.sourceHashes);
    }

    /** Returns true when every emitted class file (and modules.index if non-empty) exists. */
    boolean outputsExist(Path outputDirectory) {
        if (sourceHashes.isEmpty()) {
            return true;
        }
        if (!Files.isRegularFile(outputDirectory.resolve(ProgramIndex.RESOURCE))) {
            return false;
        }
        for (String rel : emittedClasses) {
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
        Set<String> emitted = new TreeSet<>();
        for (String name : props.stringPropertyNames()) {
            if (name.startsWith(SOURCE_PREFIX)) {
                sources.put(name.substring(SOURCE_PREFIX.length()), props.getProperty(name));
            } else if (name.startsWith(EMITTED_PREFIX)) {
                emitted.add(props.getProperty(name));
            }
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
                emitted);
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
        int idx = 0;
        for (String rel : emittedClasses) {
            appendProp(sb, EMITTED_PREFIX + (idx++), rel);
        }
        try (Writer writer = Files.newBufferedWriter(manifestFile, StandardCharsets.UTF_8)) {
            writer.write(sb.toString());
        }
    }

    /** Deletes stale emitted class files and removes empty directories under {@code babble/}. */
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
        return v != null && !v.isBlank() ? v : "dev";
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
