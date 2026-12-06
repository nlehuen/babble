package org.babblelang.diagnostics;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Loads {@code --explain <CODE>} documentation sections from the eight subsystem Markdown resources
 * under {@code /org/babblelang/diagnostics/explain/} ({@code BIP062-D11}).
 */
public final class ExplainLoader {
    public static final String RESOURCE_ROOT = "/org/babblelang/diagnostics/explain/";

    public static final List<String> RESOURCE_FILES =
            List.of(
                    "E00xx_syntax.md",
                    "E01xx_scope.md",
                    "E02xx_types.md",
                    "E03xx_effects.md",
                    "E04xx_init_match.md",
                    "E05xx_portability.md",
                    "E06xx_runtime.md",
                    "W00xx_warnings.md");

    private static final Pattern SECTION_HEADING = Pattern.compile("^## ([EW]\\d{4}):\\s+.+$");

    private static volatile Map<String, String> cached;

    private ExplainLoader() {}

    /** Returns the full Markdown explanation for {@code code} (case-insensitive), if documented. */
    public static Optional<String> explain(String code) {
        if (code == null || code.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(allExplanations().get(code.trim().toUpperCase(Locale.ROOT)));
    }

    /** Returns the full Markdown explanation for a {@link DiagnosticCode}, if documented. */
    public static Optional<String> explain(DiagnosticCode code) {
        return code == null ? Optional.empty() : explain(code.code());
    }

    /** Returns an unmodifiable map of all documented {@code CODE -> sectionMarkdown} entries. */
    public static Map<String, String> allExplanations() {
        Map<String, String> local = cached;
        if (local == null) {
            local = loadAll();
            cached = local;
        }
        return local;
    }

    private static Map<String, String> loadAll() {
        Map<String, String> result = new LinkedHashMap<>();
        for (String file : RESOURCE_FILES) {
            InputStream in = ExplainLoader.class.getResourceAsStream(RESOURCE_ROOT + file);
            if (in == null) {
                continue;
            }
            try (BufferedReader reader =
                    new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                parseResource(reader, result);
            } catch (IOException e) {
                throw new IllegalStateException("Failed to read explain resource " + file, e);
            }
        }
        return Collections.unmodifiableMap(result);
    }

    static void parseResource(BufferedReader reader, Map<String, String> out) throws IOException {
        String currentCode = null;
        StringBuilder body = new StringBuilder();
        boolean inFence = false;
        String line;
        while ((line = reader.readLine()) != null) {
            if (line.startsWith("```")) {
                inFence = !inFence;
            }
            if (!inFence) {
                Matcher m = SECTION_HEADING.matcher(line);
                if (m.matches()) {
                    if (currentCode != null) {
                        out.put(currentCode, body.toString().stripTrailing());
                    }
                    currentCode = m.group(1);
                    body.setLength(0);
                    body.append(line).append('\n');
                    continue;
                }
            }
            if (currentCode != null) {
                body.append(line).append('\n');
            }
        }
        if (currentCode != null) {
            out.put(currentCode, body.toString().stripTrailing());
        }
    }
}
