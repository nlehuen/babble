package org.babblelang.babblebabble;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.backend.wasm.WasmPortabilityChecker;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.ClassPathModuleSource;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Verifies {@code BIP035-D10} portability invariants for {@code
 * examples/babblebabble/src/main/babble/babblebabble/}: zero {@code java.*} / {@code javax.*}
 * references in core modules, and full {@link WasmPortabilityChecker} compliance under {@link
 * CompilationTarget#WASM_BARE}.
 */
public class BabbleBabblePortabilityTestCase {
    private static final Path CORE_DIR =
            BabbleBabblePaths.resolve("examples/babblebabble/src/main/babble/babblebabble");
    private static final Set<String> HOST_WRAPPERS =
            Set.of(
                    "jvm_bridge.ba",
                    "jvm_cli.ba",
                    "wasm_playground.ba",
                    "wasm_raytracer.ba",
                    "wasm_doom.ba");

    @Test
    public void coreModulesHaveZeroJavaOrWasmAxiomReferences() throws Exception {
        List<String> violations = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(CORE_DIR)) {
            List<Path> files = walk.filter(p -> p.toString().endsWith(".ba")).sorted().toList();
            Assertions.assertFalse(files.isEmpty(), "Expected babblebabble .ba modules");
            for (Path file : files) {
                String name = file.getFileName().toString();
                if (HOST_WRAPPERS.contains(name)) {
                    continue;
                }
                String src = Files.readString(file, StandardCharsets.UTF_8);
                int lineNo = 0;
                for (String line : src.split("\n", -1)) {
                    lineNo++;
                    String trimmed = line.stripLeading();
                    if (trimmed.startsWith("#")) {
                        continue;
                    }
                    String codeOnly = line.replaceAll("\"([^\"\\\\]|\\\\.)*\"", "\"\"");
                    if (codeOnly.contains("java.") || codeOnly.contains("javax.")) {
                        violations.add(
                                file + ":" + lineNo + " references java.*/javax.*: " + trimmed);
                    }
                    if (codeOnly.contains("axiom wasm.")) {
                        violations.add(file + ":" + lineNo + " declares wasm axiom: " + trimmed);
                    }
                }
            }
        }
        Assertions.assertEquals(
                List.of(), violations, "Portability violations:\n" + String.join("\n", violations));
    }

    @Test
    public void coreEntryIsWasmBarePortable() throws Exception {
        String entry =
                Files.exists(CORE_DIR.resolve("api.ba"))
                        ? "babblebabble/api.ba"
                        : "babble/syntax/parser.ba";
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, "compile");
        ClassPathModuleSource cpSource =
                new ClassPathModuleSource(
                        BabbleBabblePortabilityTestCase.class.getClassLoader(), "");
        engine.put(BabbleScriptEngine.MODULE_SOURCE, cpSource);
        engine.put(BabbleScriptEngine.MODULE_PATH, List.of(cpSource));

        String driver = "def m = import(\"" + entry + "\")\n0";
        List<BabbleScriptEngine.HirProgramModule> mods =
                engine.compileSourceToHir(
                        driver, "portability_check.ba", CompilationTarget.WASM_BARE);
        List<WasmPortabilityChecker.Diagnostic> diags =
                WasmPortabilityChecker.check(
                        mods.stream().map(BabbleScriptEngine.HirProgramModule::hir).toList(),
                        CompilationTarget.WASM_BARE);
        Assertions.assertEquals(
                List.of(),
                diags.stream().map(WasmPortabilityChecker.Diagnostic::format).toList(),
                "babblebabble core must be 100% WASM_BARE portable");
    }
}
