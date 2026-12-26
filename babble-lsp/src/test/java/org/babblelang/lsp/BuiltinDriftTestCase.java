package org.babblelang.lsp;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Automated drift guard between {@code babble-core}'s prelude axioms ({@code builtins.ba}) and
 * {@code babble-syntax}'s portable builtin tables ({@code babble/types/builtins.ba}) ({@code
 * BIP095-D6}, {@code BIP095-P0}).
 */
class BuiltinDriftTestCase {

    private static final Pattern CORE_AXIOM =
            Pattern.compile("^axiom\\s+([a-zA-Z_][a-zA-Z0-9_]*)\\s*:");
    private static final Pattern CASE_QUOTED = Pattern.compile("\"([a-zA-Z_][a-zA-Z0-9_]*)\"");

    @Test
    void portablePreludeCoversAllCorePreludeAxioms() throws Exception {
        Path root = Path.of("").toAbsolutePath().normalize();
        if (root.getFileName().toString().equals("babble-lsp")) {
            root = root.getParent();
        }
        Path coreBuiltins =
                root.resolve("babble-core/src/main/java/org/babblelang/axioms/builtins.ba");
        Path portableBuiltins =
                root.resolve("babble-syntax/src/main/babble/babble/types/builtins.ba");

        Set<String> coreNames = new LinkedHashSet<>();
        for (String line : Files.readAllLines(coreBuiltins, StandardCharsets.UTF_8)) {
            Matcher m = CORE_AXIOM.matcher(line.strip());
            if (m.find()) {
                coreNames.add(m.group(1));
            }
        }

        String portableSrc = Files.readString(portableBuiltins, StandardCharsets.UTF_8);
        int preludeEnd = portableSrc.indexOf("export def builtinMembers");
        String preludeSection = preludeEnd > 0 ? portableSrc.substring(0, preludeEnd) : portableSrc;
        Set<String> portableNames = new LinkedHashSet<>();
        Matcher m = CASE_QUOTED.matcher(preludeSection);
        while (m.find()) {
            portableNames.add(m.group(1));
        }

        Set<String> missing = new LinkedHashSet<>(coreNames);
        missing.removeAll(portableNames);
        assertTrue(
                missing.isEmpty(),
                "babble/types/builtins.ba preludeType is missing core prelude axioms: " + missing);
    }

    @Test
    void portableStdAllowlistCoversAllBundledStdModules() throws Exception {
        Path root = Path.of("").toAbsolutePath().normalize();
        if (root.getFileName().toString().equals("babble-lsp")) {
            root = root.getParent();
        }
        Path stdDir = root.resolve("babble-core/src/main/resources/org/babblelang/std");
        Path envBa = root.resolve("babble-syntax/src/main/babble/babble/types/env.ba");
        String envSrc = Files.readString(envBa, StandardCharsets.UTF_8);

        Set<String> missing = new LinkedHashSet<>();
        try (var stream = Files.list(stdDir)) {
            for (Path p : stream.toList()) {
                String fn = p.getFileName().toString();
                if (!fn.endsWith(".ba") || fn.contains(".jvm.") || fn.contains(".wasm")) {
                    continue;
                }
                String mod = "std/" + fn.substring(0, fn.length() - 3);
                if (!envSrc.contains("\"" + mod + "\"")) {
                    missing.add(mod);
                }
            }
        }
        assertTrue(
                missing.isEmpty(),
                "babble/types/env.ba isValidStdModule is missing std modules: " + missing);
    }

    @Test
    void portableEffectBuiltinsCoverAllCorePreludeAxioms() throws Exception {
        Path root = Path.of("").toAbsolutePath().normalize();
        if (root.getFileName().toString().equals("babble-lsp")) {
            root = root.getParent();
        }
        Path coreBuiltins =
                root.resolve("babble-core/src/main/java/org/babblelang/axioms/builtins.ba");
        Path effectBuiltins =
                root.resolve("babble-syntax/src/main/babble/babble/effects/effect_builtins.ba");

        Set<String> coreNames = new LinkedHashSet<>();
        for (String line : Files.readAllLines(coreBuiltins, StandardCharsets.UTF_8)) {
            Matcher m = CORE_AXIOM.matcher(line.strip());
            if (m.find()) {
                coreNames.add(m.group(1));
            }
        }

        String effSrc = Files.readString(effectBuiltins, StandardCharsets.UTF_8);
        int end = effSrc.indexOf("export def builtinMemberEffect");
        String preludeSection = end > 0 ? effSrc.substring(0, end) : effSrc;
        Set<String> covered = new LinkedHashSet<>();
        Matcher m = CASE_QUOTED.matcher(preludeSection);
        while (m.find()) {
            covered.add(m.group(1));
        }

        Set<String> missing = new LinkedHashSet<>(coreNames);
        missing.removeAll(covered);
        assertTrue(
                missing.isEmpty(),
                "babble/effects/effect_builtins.ba preludeEffect is missing core prelude axioms: "
                        + missing);
    }
}
