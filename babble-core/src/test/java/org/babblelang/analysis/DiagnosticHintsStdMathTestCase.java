package org.babblelang.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Ensures {@link DiagnosticHints#stdMathExports()} stays in exact sync with every {@code export
 * def} declared in {@code org/babblelang/std/math.ba} ({@code BIP101-D5}).
 */
class DiagnosticHintsStdMathTestCase {
    private static final Pattern EXPORT_DEF =
            Pattern.compile("^export\\s+def\\s+([A-Za-z_][A-Za-z0-9_]*)", Pattern.MULTILINE);

    @Test
    void stdMathExportsMatchMathModule() throws IOException {
        Set<String> declared = new TreeSet<>();
        try (InputStream in =
                DiagnosticHints.class
                        .getClassLoader()
                        .getResourceAsStream("org/babblelang/std/math.ba")) {
            assertNotNull(in, "std/math.ba resource must be on the classpath");
            String source = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            Matcher m = EXPORT_DEF.matcher(source);
            while (m.find()) {
                declared.add(m.group(1));
            }
        }
        assertEquals(declared, new TreeSet<>(DiagnosticHints.stdMathExports()));
    }
}
