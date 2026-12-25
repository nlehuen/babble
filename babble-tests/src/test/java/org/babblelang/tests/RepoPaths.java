package org.babblelang.tests;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Resolves repository-root and multi-module paths regardless of the Maven submodule working
 * directory ({@code BIP055}).
 */
public final class RepoPaths {
    public static final List<String> PRODUCTION_MODULES =
            List.of(
                    "babble-runtime",
                    "babble-core",
                    "babble-backend-jvm",
                    "babble-backend-wasm",
                    "babble-syntax",
                    "babble-cli",
                    "babble-crib",
                    "babble-lsp",
                    "babble-maven-plugin");

    private static final Path ROOT = findRoot();

    private RepoPaths() {}

    public static Path root() {
        return ROOT;
    }

    public static Path resolve(String relative) {
        return ROOT.resolve(relative);
    }

    public static List<Path> existingModuleDirs() {
        return PRODUCTION_MODULES.stream().map(ROOT::resolve).filter(Files::isDirectory).toList();
    }

    private static Path findRoot() {
        String prop = System.getProperty("babble.repoRoot");
        if (prop != null && !prop.isBlank()) {
            Path p = Path.of(prop).toAbsolutePath().normalize();
            if (Files.isDirectory(p.resolve("babble-tests/src/test/batest"))) {
                return p;
            }
        }
        Path cur = Path.of("").toAbsolutePath().normalize();
        while (cur != null) {
            if (Files.isDirectory(cur.resolve("babble-tests/src/test/batest"))
                    && Files.isRegularFile(cur.resolve("pom.xml"))) {
                return cur;
            }
            cur = cur.getParent();
        }
        return Path.of("").toAbsolutePath().normalize();
    }
}
