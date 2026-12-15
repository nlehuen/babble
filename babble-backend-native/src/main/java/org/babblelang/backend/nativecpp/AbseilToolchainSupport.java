package org.babblelang.backend.nativecpp;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.JarURLConnection;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

/**
 * Manages extraction and per-configuration object caching of the bundled Abseil C++ ({@code
 * absl::flat_hash_map} / {@code absl::flat_hash_set}) SwissTable dependency ({@code BIP050}).
 */
final class AbseilToolchainSupport {
    static final String ABSEIL_VERSION = "20260817.0";
    private static final String RESOURCE_PREFIX = "org/babblelang/runtime/nativecpp/abseil/";
    private static final String LICENSE_RESOURCE = RESOURCE_PREFIX + "LICENSE";
    private static final String UNITY_CPP_NAME = "babble_absl.cpp";
    private static final String OBJ_NAME = "babble_absl.o";
    private static final String CACHE_STAMP = "abseil=" + ABSEIL_VERSION + ";unity=v2\n";

    private static final String BABBLE_ABSL_CPP =
            """
            #include "absl/base/internal/raw_logging.cc"
            #include "absl/base/throw_delegate.cc"
            #include "absl/hash/internal/city.cc"
            #include "absl/hash/internal/hash.cc"
            #include "absl/container/internal/raw_hash_set.cc"

            #if !defined(ABSL_INTERNAL_HASHTABLEZ_SAMPLE)
            namespace absl {
            ABSL_NAMESPACE_BEGIN
            namespace container_internal {
            HashtablezInfoHandle ForcedTrySample(size_t, size_t, size_t, uint16_t) {
                return HashtablezInfoHandle{nullptr};
            }
            } // namespace container_internal
            ABSL_NAMESPACE_END
            } // namespace absl
            #endif
            """;

    private static volatile Path cachedSourceDir;
    private static final ConcurrentHashMap<Path, Object> OBJ_BUILD_LOCKS =
            new ConcurrentHashMap<>();

    private AbseilToolchainSupport() {}

    private static Path cacheBaseDir() {
        String user = System.getProperty("user.name", "user").replaceAll("[^A-Za-z0-9._-]", "_");
        return Path.of(
                System.getProperty("java.io.tmpdir"),
                "babble-abseil-" + ABSEIL_VERSION + "-" + user);
    }

    /**
     * Ensures the bundled Abseil headers, core {@code .cc} sources, and {@code babble_absl.cpp}
     * unity translation unit are extracted under a user-scoped cache directory and returns that
     * directory for {@code -I}.
     */
    static Path ensureExtractedSourceDir() throws IOException {
        Path existing = cachedSourceDir;
        if (existing != null && isSourceCacheReady(existing)) {
            return existing;
        }
        synchronized (AbseilToolchainSupport.class) {
            existing = cachedSourceDir;
            if (existing != null && isSourceCacheReady(existing)) {
                return existing;
            }
            Path baseDir = cacheBaseDir();
            Path srcDir = baseDir.resolve("src");
            Files.createDirectories(baseDir);
            Path lockFile = baseDir.resolve(".extract.lock");
            try (FileChannel ch =
                            FileChannel.open(
                                    lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                    FileLock ignored = ch.lock()) {
                if (!isSourceCacheReady(srcDir)) {
                    extractSourcesFresh(srcDir);
                    Files.writeString(
                            srcDir.resolve(".ready"), CACHE_STAMP, StandardCharsets.UTF_8);
                }
            }
            cachedSourceDir = srcDir;
            return srcDir;
        }
    }

    private static boolean isSourceCacheReady(Path srcDir) {
        Path ready = srcDir.resolve(".ready");
        if (!Files.isRegularFile(ready) || !Files.isRegularFile(srcDir.resolve(UNITY_CPP_NAME))) {
            return false;
        }
        try {
            return CACHE_STAMP.equals(Files.readString(ready, StandardCharsets.UTF_8));
        } catch (IOException e) {
            return false;
        }
    }

    private static void extractSourcesFresh(Path srcDir) throws IOException {
        Files.createDirectories(srcDir);
        URL licenseUrl =
                AbseilToolchainSupport.class.getClassLoader().getResource(LICENSE_RESOURCE);
        if (licenseUrl == null) {
            throw new IOException("Missing bundled Abseil resource: " + LICENSE_RESOURCE);
        }
        String protocol = licenseUrl.getProtocol();
        if ("file".equals(protocol)) {
            Path resDir;
            try {
                resDir = Path.of(licenseUrl.toURI()).getParent();
            } catch (URISyntaxException e) {
                throw new IOException("Invalid Abseil resource URI: " + licenseUrl, e);
            }
            copyDirectoryTree(resDir, srcDir);
        } else if ("jar".equals(protocol)) {
            JarURLConnection conn = (JarURLConnection) licenseUrl.openConnection();
            try (JarFile jar = conn.getJarFile()) {
                Enumeration<JarEntry> entries = jar.entries();
                while (entries.hasMoreElements()) {
                    JarEntry entry = entries.nextElement();
                    String name = entry.getName();
                    if (!name.startsWith(RESOURCE_PREFIX)) {
                        continue;
                    }
                    String rel = name.substring(RESOURCE_PREFIX.length());
                    if (rel.isEmpty()) {
                        continue;
                    }
                    Path target = srcDir.resolve(rel).normalize();
                    if (!target.startsWith(srcDir)) {
                        throw new IOException("Unsafe Abseil resource path: " + rel);
                    }
                    if (entry.isDirectory()) {
                        Files.createDirectories(target);
                    } else {
                        Path parent = target.getParent();
                        if (parent != null) {
                            Files.createDirectories(parent);
                        }
                        try (InputStream in = jar.getInputStream(entry)) {
                            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
                        }
                    }
                }
            }
        } else {
            throw new IOException("Unsupported resource protocol for Abseil: " + licenseUrl);
        }
        Files.writeString(srcDir.resolve(UNITY_CPP_NAME), BABBLE_ABSL_CPP, StandardCharsets.UTF_8);
    }

    /** Returns whether the first token of {@code compiler} resolves to an executable binary. */
    static boolean isCompilerReachable(
            CosmoToolchain.ResolvedCompiler compiler, NativeCompileOptions options) {
        List<String> tokens = new ArrayList<>();
        CosmoToolchain.appendCompilerTokens(tokens, compiler, options);
        if (tokens.isEmpty()) {
            return false;
        }
        String exe = tokens.get(0);
        if (exe.indexOf('/') >= 0 || exe.indexOf('\\') >= 0) {
            return Files.isExecutable(Path.of(exe));
        }
        return CosmoToolchain.findOnPath(exe) != null;
    }

    static Path ensureExtractedSourceDirUnchecked() {
        try {
            return ensureExtractedSourceDir();
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to extract bundled Abseil sources", e);
        }
    }

    static Path ensureCompiledObjectUnchecked(
            CosmoToolchain.ResolvedCompiler compiler, NativeCompileOptions options) {
        try {
            return ensureCompiledObject(compiler, options);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to compile bundled Abseil object", e);
        }
    }

    /** Copies the Abseil headers, core sources, and {@code babble_absl.cpp} into {@code dstDir}. */
    static void copySourceIntoBundleDir(Path dstDir) throws IOException {
        Path srcDir = ensureExtractedSourceDir();
        copyDirectoryTree(srcDir, dstDir, true);
    }

    private static void copyDirectoryTree(Path fromDir, Path toDir) throws IOException {
        copyDirectoryTree(fromDir, toDir, false);
    }

    private static void copyDirectoryTree(Path fromDir, Path toDir, boolean skipMarker)
            throws IOException {
        Path normFrom = fromDir.toAbsolutePath().normalize();
        Path normTo = toDir.toAbsolutePath().normalize();
        try (Stream<Path> walk = Files.walk(normFrom)) {
            for (Path src : walk.toList()) {
                Path rel = normFrom.relativize(src);
                String relStr = rel.toString().replace('\\', '/');
                if (relStr.isEmpty()) {
                    continue;
                }
                if (skipMarker && (".ready".equals(relStr) || relStr.startsWith("."))) {
                    continue;
                }
                Path dst = normTo.resolve(rel);
                if (Files.isDirectory(src)) {
                    Files.createDirectories(dst);
                } else {
                    Path parent = dst.getParent();
                    if (parent != null) {
                        Files.createDirectories(parent);
                    }
                    Files.copy(src, dst, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    /**
     * Compiles and caches {@code babble_absl.o} once per {@code (compiler, optLevel, cpu, debug,
     * sanitizer)} configuration inside its own directory so dual-arch {@code cosmoc++} sibling
     * {@code .aarch64/babble_absl.o} files remain cleanly paired.
     */
    static Path ensureCompiledObject(
            CosmoToolchain.ResolvedCompiler compiler, NativeCompileOptions options)
            throws IOException {
        return ensureCompiledObject(compiler, options, cacheBaseDir(), ensureExtractedSourceDir());
    }

    static Path ensureCompiledObject(
            CosmoToolchain.ResolvedCompiler compiler,
            NativeCompileOptions options,
            Path baseDir,
            Path srcDir)
            throws IOException {
        int effOpt = options.optLevel() == 0 ? 0 : 2;
        String rawExe = compiler.executable();
        boolean hasSanitizer = rawExe.contains("-fsanitize");
        boolean dualArchCosmo = compiler.isCosmo() && !rawExe.contains("-unknown-cosmo-");
        String osName = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String cpu = options.cpu() == null ? "baseline" : options.cpu();
        String configKey =
                CACHE_STAMP
                        + "exe="
                        + rawExe
                        + "\ncosmo="
                        + compiler.isCosmo()
                        + "\nclang="
                        + compiler.isClangLike()
                        + "\nopt="
                        + effOpt
                        + "\ncpu="
                        + cpu
                        + "\ndbg="
                        + options.debug()
                        + "\nsan="
                        + hasSanitizer
                        + "\nos="
                        + osName;
        String digest = shortSha256Hex(configKey);
        Path objDir = baseDir.resolve("obj").resolve(digest).toAbsolutePath().normalize();
        Path objPath = objDir.resolve(OBJ_NAME);
        if (isObjCacheReady(objDir, objPath, configKey, dualArchCosmo)) {
            return objPath;
        }
        // Serialize same-JVM threads before taking the OS FileLock so concurrent JUnit workers
        // do not trigger OverlappingFileLockException on a cold object cache.
        Object jvmLock = OBJ_BUILD_LOCKS.computeIfAbsent(objDir, ignored -> new Object());
        synchronized (jvmLock) {
            if (isObjCacheReady(objDir, objPath, configKey, dualArchCosmo)) {
                return objPath;
            }
            Files.createDirectories(objDir);
            Path lockFile = objDir.resolve(".build.lock");
            try (FileChannel ch =
                            FileChannel.open(
                                    lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                    FileLock ignored = ch.lock()) {
                if (isObjCacheReady(objDir, objPath, configKey, dualArchCosmo)) {
                    return objPath;
                }
                List<String> cmd = new ArrayList<>();
                CosmoToolchain.appendCompilerTokens(cmd, compiler, options);
                cmd.add("-std=c++17");
                cmd.add(effOpt == 0 ? "-O0" : "-O2");
                if (options.debug() || hasSanitizer) {
                    cmd.add("-g");
                }
                cmd.add("-fno-strict-aliasing");
                cmd.add("-fwrapv");
                cmd.add("-ffp-contract=off");
                if (!hasSanitizer) {
                    cmd.add("-fno-rtti");
                }
                CosmoToolchain.appendCpuFlags(cmd, compiler, options.cpu());
                if (!compiler.isCosmo()) {
                    cmd.add("-pthread");
                }
                cmd.add("-w");
                cmd.add("-I");
                cmd.add(srcDir.toAbsolutePath().toString());
                cmd.add("-c");
                cmd.add(srcDir.resolve(UNITY_CPP_NAME).toAbsolutePath().toString());
                cmd.add("-o");
                cmd.add(objPath.toAbsolutePath().toString());

                ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
                Process proc = pb.start();
                String output;
                try (InputStream in = proc.getInputStream()) {
                    output = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                }
                int exit;
                try {
                    exit = proc.waitFor();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrupted while compiling Abseil runtime object", e);
                }
                if (exit != 0) {
                    throw new IOException(
                            "Failed to compile Abseil runtime object ("
                                    + rawExe
                                    + " exited with "
                                    + exit
                                    + "):\n"
                                    + output);
                }
                Files.writeString(objDir.resolve(".ready"), configKey, StandardCharsets.UTF_8);
                return objPath;
            }
        }
    }

    private static boolean isObjCacheReady(
            Path objDir, Path objPath, String configKey, boolean dualArchCosmo) {
        if (!Files.isRegularFile(objPath)) {
            return false;
        }
        if (dualArchCosmo && !Files.isRegularFile(objDir.resolve(".aarch64").resolve(OBJ_NAME))) {
            return false;
        }
        Path ready = objDir.resolve(".ready");
        if (!Files.isRegularFile(ready)) {
            return false;
        }
        try {
            return configKey.equals(Files.readString(ready, StandardCharsets.UTF_8));
        } catch (IOException e) {
            return false;
        }
    }

    private static String shortSha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] bytes = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                int v = bytes[i] & 0xFF;
                if (v < 16) {
                    sb.append('0');
                }
                sb.append(Integer.toHexString(v));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
