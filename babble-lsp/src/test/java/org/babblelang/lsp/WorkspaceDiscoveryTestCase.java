package org.babblelang.lsp;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests build-independent instant workspace discovery ({@link WorkspaceDiscovery}, {@code
 * BIP086-D7}).
 */
class WorkspaceDiscoveryTestCase {

    @Test
    void discoversStandardSourceRootsClassesAndJarsWithoutRunningMaven(@TempDir Path tmp)
            throws Exception {
        Path srcBabble = tmp.resolve("src/main/babble");
        Path classes = tmp.resolve("target/classes");
        Path libDir = tmp.resolve("target/lib");
        Path gitDir = tmp.resolve(".git");
        Files.createDirectories(srcBabble);
        Files.createDirectories(classes);
        Files.createDirectories(libDir);
        Files.createDirectories(gitDir);

        Files.writeString(
                tmp.resolve("pom.xml"),
                """
                <project>
                  <build>
                    <plugins>
                      <plugin>
                        <artifactId>babble-maven-plugin</artifactId>
                        <configuration>
                          <sourceDirectory>custom-ba</sourceDirectory>
                        </configuration>
                      </plugin>
                    </plugins>
                  </build>
                </project>
                """,
                StandardCharsets.UTF_8);
        Path customBa = tmp.resolve("custom-ba");
        Files.createDirectories(customBa);
        Files.writeString(srcBabble.resolve("app.ba"), "def x = 1\n", StandardCharsets.UTF_8);
        Files.writeString(customBa.resolve("extra.ba"), "def y = 2\n", StandardCharsets.UTF_8);
        Files.writeString(gitDir.resolve("ignored.ba"), "def z = 3\n", StandardCharsets.UTF_8);
        Files.writeString(libDir.resolve("dep.jar"), "", StandardCharsets.UTF_8);

        WorkspaceDiscovery.WorkspaceLayout layout =
                WorkspaceDiscovery.discover(tmp, List.of(), List.of());

        assertTrue(layout.searchRoots().contains(srcBabble.toAbsolutePath().normalize()));
        assertTrue(layout.searchRoots().contains(customBa.toAbsolutePath().normalize()));
        assertTrue(layout.classpathEntries().contains(classes.toAbsolutePath().normalize()));
        assertTrue(
                layout.classpathEntries()
                        .contains(libDir.resolve("dep.jar").toAbsolutePath().normalize()));

        List<Path> files = WorkspaceDiscovery.listBabbleFiles(tmp);
        assertTrue(files.stream().anyMatch(p -> p.endsWith("app.ba")));
        assertTrue(files.stream().anyMatch(p -> p.endsWith("extra.ba")));
        assertFalse(files.stream().anyMatch(p -> p.endsWith("ignored.ba")));
    }
}
