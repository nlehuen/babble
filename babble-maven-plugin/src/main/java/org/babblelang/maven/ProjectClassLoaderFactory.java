package org.babblelang.maven;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.babblelang.compiler.Babblec;

/**
 * Constructs an isolated {@link URLClassLoader} over a Maven project's classpath with a filtered
 * parent exposing only the JDK platform loader and {@code babble-runtime} packages, and computes a
 * deterministic classpath fingerprint for incremental compilation ({@code BIP055} §3.3, §4.4).
 */
final class ProjectClassLoaderFactory {
    private ProjectClassLoaderFactory() {}

    /**
     * Opens a new {@link URLClassLoader} containing all existing {@code classpathEntries}. The
     * caller owns closing the returned loader in a {@code try-with-resources} block.
     */
    static URLClassLoader create(List<Path> classpathEntries) throws IOException {
        Set<Path> unique = new LinkedHashSet<>();
        for (Path entry : classpathEntries) {
            if (entry != null && Files.exists(entry)) {
                unique.add(entry.toAbsolutePath().normalize());
            }
        }
        List<URL> urls = new ArrayList<>(unique.size());
        for (Path entry : unique) {
            urls.add(entry.toUri().toURL());
        }
        ClassLoader parent = new RuntimeFilteringClassLoader(Babblec.class.getClassLoader());
        return new URLClassLoader(urls.toArray(URL[]::new), parent);
    }

    /**
     * Computes a SHA-256 fingerprint of the project's classpath entries: JAR/file path, size, and
     * modification time, plus every non-{@code babble/**} {@code .class} file under directory
     * entries (so Java recompilations invalidate Babble compilation while Babble's own output does
     * not self-invalidate).
     */
    static String fingerprintClasspath(List<Path> classpathEntries) throws IOException {
        MessageDigest digest = sha256();
        List<Path> normalized = new ArrayList<>();
        for (Path entry : classpathEntries) {
            if (entry != null) {
                normalized.add(entry.toAbsolutePath().normalize());
            }
        }
        normalized.sort(Comparator.comparing(Path::toString));
        for (Path entry : normalized) {
            updateLine(digest, "E:" + entry);
            if (!Files.exists(entry)) {
                continue;
            }
            if (Files.isDirectory(entry)) {
                List<Path> classFiles = new ArrayList<>();
                try (Stream<Path> walk = Files.walk(entry)) {
                    walk.filter(Files::isRegularFile)
                            .forEach(file -> {
                                String rel = SourceDiscovery.toPosix(entry.relativize(file));
                                if (rel.endsWith(".class") && !rel.startsWith("babble/")) {
                                    classFiles.add(file);
                                }
                            });
                }
                classFiles.sort(Comparator.comparing(Path::toString));
                for (Path cls : classFiles) {
                    String rel = SourceDiscovery.toPosix(entry.relativize(cls));
                    long size = Files.size(cls);
                    long mtime = Files.getLastModifiedTime(cls).toMillis();
                    updateLine(digest, "C:" + rel + ":" + size + ":" + mtime);
                }
            } else {
                long size = Files.size(entry);
                long mtime = Files.getLastModifiedTime(entry).toMillis();
                updateLine(digest, "F:" + size + ":" + mtime);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    static String sha256File(Path file) throws IOException {
        MessageDigest digest = sha256();
        digest.update(Files.readAllBytes(file));
        return HexFormat.of().formatHex(digest.digest());
    }

    private static void updateLine(MessageDigest digest, String line) {
        digest.update(line.getBytes(StandardCharsets.UTF_8));
        digest.update((byte) '\n');
    }

    /**
     * Parent {@link ClassLoader} that delegates only JDK platform classes and {@code
     * babble-runtime} classes to the plugin classloader, hiding plugin-internal ANTLR/ASM/Jackson
     * dependencies from user projects.
     */
    static final class RuntimeFilteringClassLoader extends ClassLoader {
        private final ClassLoader runtimeLoader;

        RuntimeFilteringClassLoader(ClassLoader runtimeLoader) {
            super(ClassLoader.getPlatformClassLoader());
            this.runtimeLoader = runtimeLoader;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (isBabbleRuntimeClass(name)) {
                Class<?> cls = runtimeLoader.loadClass(name);
                if (resolve) {
                    resolveClass(cls);
                }
                return cls;
            }
            return super.loadClass(name, resolve);
        }

        @Override
        public URL getResource(String name) {
            if (isBabbleRuntimeResource(name)) {
                return runtimeLoader.getResource(name);
            }
            return super.getResource(name);
        }

        static boolean isBabbleRuntimeClass(String name) {
            return name.startsWith("org.babblelang.runtime.jvm.")
                    || name.startsWith("org.babblelang.runtime.tensor.")
                    || name.startsWith("org.babblelang.common.")
                    || name.startsWith("org.babblelang.effects.");
        }

        static boolean isBabbleRuntimeResource(String name) {
            return name.startsWith("org/babblelang/runtime/jvm/")
                    || name.startsWith("org/babblelang/runtime/tensor/")
                    || name.startsWith("org/babblelang/common/")
                    || name.startsWith("org/babblelang/effects/");
        }
    }
}
