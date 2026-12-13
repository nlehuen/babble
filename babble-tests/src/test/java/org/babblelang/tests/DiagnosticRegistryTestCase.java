package org.babblelang.tests;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.babblelang.backend.wasm.WasmPortabilityChecker;
import org.babblelang.common.SourceSpan;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.DiagnosticCode;
import org.babblelang.diagnostics.Severity;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Enforces {@code BIP062-D11} diagnostic-code registry invariants: valid code naming/severity
 * partitioning, non-null code enforcement on {@link Diagnostic}, Wasm portability code mapping, and
 * zero uncoded diagnostic emission sites in production sources.
 */
public class DiagnosticRegistryTestCase {
    private static final Pattern CODE_PATTERN = Pattern.compile("^[EW]\\d{4}$");
    private static final Pattern UNCODED_CALL =
            Pattern.compile("Diagnostic\\.(?:error|warning|builder)\\s*\\(\\s*null\\b");

    @Test
    public void allDiagnosticCodesHaveValidFormatAndPartition() {
        for (DiagnosticCode code : DiagnosticCode.values()) {
            Assertions.assertTrue(
                    CODE_PATTERN.matcher(code.code()).matches(),
                    "Invalid code format: " + code.code());
            Assertions.assertNotNull(code.severity(), code.code());
            Assertions.assertNotNull(code.category(), code.code());
            Assertions.assertFalse(code.title().isBlank(), "Blank title on " + code.code());
            Assertions.assertEquals(code, DiagnosticCode.parse(code.code()).orElseThrow());
            if (code.code().startsWith("W")) {
                Assertions.assertEquals(
                        Severity.WARNING,
                        code.severity(),
                        "W-code must have WARNING severity: " + code.code());
            } else {
                Assertions.assertEquals(
                        Severity.ERROR,
                        code.severity(),
                        "E-code must have ERROR severity: " + code.code());
            }
        }
    }

    @Test
    public void diagnosticRejectsNullCode() {
        Assertions.assertThrows(
                NullPointerException.class,
                () -> Diagnostic.error(null, "bad", SourceSpan.UNKNOWN).build());
        Assertions.assertThrows(
                NullPointerException.class,
                () -> Diagnostic.warning(null, "warn", SourceSpan.UNKNOWN).build());
    }

    @Test
    public void wasmPortabilityDiagnosticsAlwaysCarryE05xxCodes() {
        WasmPortabilityChecker.Diagnostic javaDiag =
                new WasmPortabilityChecker.Diagnostic(3, "Java class java.io.File");
        Assertions.assertEquals(DiagnosticCode.E0502, javaDiag.code());
        Assertions.assertEquals(DiagnosticCode.E0502, javaDiag.toDiagnostic("app.ba").code());

        WasmPortabilityChecker.Diagnostic dynImport =
                new WasmPortabilityChecker.Diagnostic(5, "dynamic import(expr)");
        Assertions.assertEquals(DiagnosticCode.E0503, dynImport.code());

        WasmPortabilityChecker.Diagnostic barePrint =
                new WasmPortabilityChecker.Diagnostic(2, "host I/O 'println' on wasm-bare");
        Assertions.assertEquals(DiagnosticCode.E0504, barePrint.code());
    }

    @Test
    public void productionSourcesHaveZeroUncodedDiagnosticSites() throws Exception {
        Path repoRoot = Path.of("").toAbsolutePath();
        if (!Files.isDirectory(repoRoot.resolve("babble-core"))) {
            repoRoot = repoRoot.getParent();
        }
        List<Path> roots =
                List.of(
                        repoRoot.resolve("babble-core/src/main/java"),
                        repoRoot.resolve("babble-backend-jvm/src/main/java"),
                        repoRoot.resolve("babble-backend-wasm/src/main/java"),
                        repoRoot.resolve("babble-backend-native/src/main/java"),
                        repoRoot.resolve("babble-cli/src/main/java"));
        Set<String> scanned = new java.util.HashSet<>();
        for (Path root : roots) {
            if (!Files.isDirectory(root)) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(root)) {
                for (Path p : walk.filter(f -> f.toString().endsWith(".java")).toList()) {
                    scanned.add(p.toString());
                    String text = Files.readString(p, StandardCharsets.UTF_8);
                    Assertions.assertFalse(
                            UNCODED_CALL.matcher(text).find(),
                            "Found uncoded Diagnostic construction in " + p);
                }
            }
        }
        Assertions.assertFalse(scanned.isEmpty(), "Expected to scan production Java sources");
    }
}
