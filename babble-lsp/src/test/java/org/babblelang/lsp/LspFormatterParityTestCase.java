package org.babblelang.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.babblelang.format.Formatter;
import org.junit.jupiter.api.Test;

/**
 * Verifies byte-for-byte parity between the pure-Babble formatter ({@code
 * babblelsp/features/formatter.ba}) and Java's {@link Formatter} ({@code BIP086-D6}).
 */
class LspFormatterParityTestCase {

    private static Path repoRoot() {
        Path cur = Path.of("").toAbsolutePath().normalize();
        while (cur != null) {
            if (Files.isDirectory(cur.resolve("babble-core"))
                    && Files.isDirectory(cur.resolve("examples"))) {
                return cur;
            }
            cur = cur.getParent();
        }
        return Path.of("").toAbsolutePath().normalize();
    }

    @Test
    void formatsSnippetsIdenticallyToJavaFormatter() throws Exception {
        List<String> snippets =
                List.of(
                        "def  x=1+2\n",
                        """
                        def f = fn (a: int, b: int): int -> (
                        def c = a + b
                        c * 2
                        )
                        """,
                        """
                        # Header comment
                        export def Point = record (x: int, y: int) (
                            def norm2 = fn (): int -> (this.x * this.x + this.y * this.y)
                        )
                        """,
                        """
                        def m = match x
                        case 1 then ("one")
                        case 2 | 3 then ("few")
                        else ("many")
                        """,
                        """
                        try (
                        risky()
                        ) catch e: exception (
                        recover(e)
                        ) finally (
                        cleanup()
                        )
                        """);

        for (String src : snippets) {
            String expected = Formatter.format(src);
            String actual = BabbleLspHost.formatPureBabble(src);
            assertNotNull(actual, "Pure-Babble formatter returned null for:\n" + src);
            assertEquals(expected, actual, "Formatter parity mismatch on snippet:\n" + src);
        }
    }

    @Test
    void matchesJavaFormatterAcrossStdAndAxiomsAndSelectedExamples() throws Exception {
        Path root = repoRoot();
        List<Path> dirs =
                List.of(
                        root.resolve("babble-core/src/main/resources/org/babblelang/std"),
                        root.resolve("babble-core/src/main/java/org/babblelang/axioms"),
                        root.resolve("examples/raytracer/core"));

        int checked = 0;
        List<String> mismatches = new ArrayList<>();
        for (Path dir : dirs) {
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(dir)) {
                for (Path file : walk.filter(p -> p.toString().endsWith(".ba")).sorted().toList()) {
                    String src = Files.readString(file, StandardCharsets.UTF_8);
                    String expected = Formatter.format(src);
                    String actual = BabbleLspHost.formatPureBabble(src);
                    checked++;
                    if (!expected.equals(actual)) {
                        mismatches.add(
                                describeFirstDiff(
                                        root.relativize(file).toString(), expected, actual));
                    }
                }
            }
        }
        assertTrue(checked >= 10, "Expected >= 10 corpus files checked, got " + checked);
        assertEquals(
                List.of(),
                mismatches,
                "Pure-Babble formatter diverged from Java Formatter:\n"
                        + String.join("\n", mismatches));
    }

    private static String describeFirstDiff(String path, String expected, String actual) {
        if (actual == null) {
            return path + ": pure-Babble formatter returned null";
        }
        String[] expLines = expected.split("\n", -1);
        String[] actLines = actual.split("\n", -1);
        int max = Math.max(expLines.length, actLines.length);
        for (int i = 0; i < max; i++) {
            String el = i < expLines.length ? expLines[i] : "<EOF>";
            String al = i < actLines.length ? actLines[i] : "<EOF>";
            if (!el.equals(al)) {
                return path
                        + ":"
                        + (i + 1)
                        + "\n  expected: ["
                        + el
                        + "]\n  actual:   ["
                        + al
                        + "]";
            }
        }
        return path + ": length mismatch (" + expected.length() + " vs " + actual.length() + ")";
    }
}
