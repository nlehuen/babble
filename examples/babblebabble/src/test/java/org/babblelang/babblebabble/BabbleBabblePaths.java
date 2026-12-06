package org.babblelang.babblebabble;

import java.nio.file.Files;
import java.nio.file.Path;

/** Resolves repository-root paths for standalone {@code examples/babblebabble} tests. */
final class BabbleBabblePaths {
    private static final Path REPO_ROOT = findRoot();

    private BabbleBabblePaths() {}

    static Path resolve(String relative) {
        return REPO_ROOT.resolve(relative);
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
