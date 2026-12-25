package org.babblelang.tests.batest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Specs cover the implementation through Babble source ({@code BIP041-D19}): the Babble code of a
 * {@code .batest.md} file (cases, preambles and virtual modules, not expected-output blocks, prose
 * or skip declarations) may not reach Babble's own Java classes through Java interop, except the
 * {@code org.babblelang.tests} fixtures. Otherwise a spec could earn coverage-gate credit by
 * calling an internal method directly, pinning a Java API instead of language behaviour.
 */
public class BatestInteropPolicyTestCase {

    private static final Pattern INTERNAL = Pattern.compile("org\\.babblelang\\.(?!tests\\b)\\w");

    /** A skip declaration ({@code BIP067-D2}): metadata whose reason may name a Java class. */
    private static final Pattern SKIP_DECLARATION = Pattern.compile("^#\\s*skip\\s");

    @Test
    public void specsDoNotReachBabbleInternalsThroughInterop() throws IOException {
        List<String> violations = new ArrayList<>();
        try (Stream<Path> files = Files.walk(BatestTestCase.BATEST_ROOT)) {
            for (Path file : files.filter(BatestTestCase::isBatestFile).sorted().toList()) {
                violations.addAll(
                        violations(file, Files.readAllLines(file, StandardCharsets.UTF_8)));
            }
        }
        Assertions.assertEquals(
                List.of(),
                violations,
                "Reach Babble's implementation through Babble source, not Java interop"
                        + " (BIP041-D19); fixtures belong in org.babblelang.tests");
    }

    @Test
    public void onlyBabbleCodeBlocksCount() {
        List<String> lines =
                List.of(
                        "# References org.babblelang.opt.HirEffectAnalysis in prose",
                        "",
                        "```babble",
                        "# skip wasm: not portable: org.babblelang.runtime.jvm.Tuple.size",
                        "def d = import(\"org.babblelang.tests\").JavaClassDemo",
                        "def x = org.babblelang.runtime.jvm.Values",
                        "```",
                        "",
                        "```error",
                        "org.babblelang.runtime.jvm.BabbleException: boom",
                        "```");
        Assertions.assertEquals(
                List.of("t.batest.md:6: def x = org.babblelang.runtime.jvm.Values"),
                violations(Path.of("t.batest.md"), lines));
    }

    static List<String> violations(Path file, List<String> lines) {
        List<String> found = new ArrayList<>();
        boolean inBlock = false;
        boolean babble = false;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.startsWith("```")) {
                if (!inBlock) {
                    String info = line.substring(3).trim();
                    babble = info.equals("babble") || info.startsWith("babble ");
                }
                inBlock = !inBlock;
                continue;
            }
            if (inBlock
                    && babble
                    && INTERNAL.matcher(line).find()
                    && !SKIP_DECLARATION.matcher(line).find()) {
                found.add(file + ":" + (i + 1) + ": " + line.strip());
            }
        }
        return found;
    }
}
