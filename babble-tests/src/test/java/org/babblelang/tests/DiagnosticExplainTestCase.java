package org.babblelang.tests;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.script.ScriptContext;
import javax.script.SimpleScriptContext;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.backend.wasm.WasmPortabilityChecker;
import org.babblelang.compiler.BabbleCompiler;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.DiagnosticCode;
import org.babblelang.diagnostics.ExplainLoader;
import org.babblelang.diagnostics.Severity;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.DiagnosticScriptException;
import org.babblelang.engine.EngineDiagnostics;
import org.babblelang.ir.hir.HirModule;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/**
 * Enforces {@code BIP062-D11} {@code --explain} documentation invariants:
 *
 * <ol>
 *   <li>Strict 1:1 bijection between active {@link DiagnosticCode} constants and {@code ## <CODE>:}
 *       headings across the eight {@code explain/*.md} resources.
 *   <li>Every {@code ```babble fail=<CODE>}, {@code warn=<CODE>}, {@code wasm-fail=<CODE>}, {@code
 *       wasm-bare-fail=<CODE>}, and {@code ok} doctest compiles/runs and matches its declared
 *       diagnostic code.
 * </ol>
 */
public class DiagnosticExplainTestCase {
    private static final Pattern HEADING = Pattern.compile("^## ([EW]\\d{4}):\\s+.+$");
    private static final Pattern FENCE_OPEN = Pattern.compile("^```babble\\s+(.+)$");

    private record Doctest(String resource, String sectionCode, String directive, String source) {}

    @Test
    public void strictBijectionBetweenActiveCodesAndExplainHeadings() {
        Map<String, String> explained = ExplainLoader.allExplanations();
        Set<String> enumCodes = new LinkedHashSet<>();
        for (DiagnosticCode c : DiagnosticCode.values()) {
            enumCodes.add(c.code());
        }
        Set<String> missingDocs = new LinkedHashSet<>(enumCodes);
        missingDocs.removeAll(explained.keySet());
        Set<String> orphanDocs = new LinkedHashSet<>(explained.keySet());
        orphanDocs.removeAll(enumCodes);

        Assertions.assertTrue(
                missingDocs.isEmpty(), "DiagnosticCodes missing --explain docs: " + missingDocs);
        Assertions.assertTrue(
                orphanDocs.isEmpty(),
                "--explain headings with no DiagnosticCode constant: " + orphanDocs);
        Assertions.assertEquals(enumCodes.size(), explained.size());
    }

    @TestFactory
    public List<DynamicTest> explainDoctests() throws Exception {
        List<Doctest> doctests = collectDoctests();
        Assertions.assertFalse(doctests.isEmpty(), "Expected doctests in explain/*.md");
        List<DynamicTest> tests = new ArrayList<>(doctests.size());
        for (int i = 0; i < doctests.size(); i++) {
            Doctest dt = doctests.get(i);
            String name = dt.resource() + " :: " + dt.sectionCode() + " [" + dt.directive() + "]";
            tests.add(DynamicTest.dynamicTest(name, () -> runDoctest(dt)));
        }
        return tests;
    }

    private static List<Doctest> collectDoctests() throws Exception {
        List<Doctest> out = new ArrayList<>();
        for (String file : ExplainLoader.RESOURCE_FILES) {
            InputStream in =
                    ExplainLoader.class.getResourceAsStream(ExplainLoader.RESOURCE_ROOT + file);
            Assertions.assertNotNull(in, "Missing explain resource: " + file);
            try (BufferedReader r =
                    new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String currentSection = null;
                String currentDirective = null;
                StringBuilder buf = new StringBuilder();
                String line;
                while ((line = r.readLine()) != null) {
                    if (currentDirective != null) {
                        if (line.equals("```")) {
                            out.add(
                                    new Doctest(
                                            file,
                                            currentSection,
                                            currentDirective,
                                            buf.toString()));
                            currentDirective = null;
                            buf.setLength(0);
                        } else {
                            buf.append(line).append('\n');
                        }
                        continue;
                    }
                    Matcher hm = HEADING.matcher(line);
                    if (hm.matches()) {
                        currentSection = hm.group(1);
                        continue;
                    }
                    Matcher fm = FENCE_OPEN.matcher(line);
                    if (fm.matches()) {
                        currentDirective = fm.group(1).trim();
                        buf.setLength(0);
                    }
                }
            }
        }
        return out;
    }

    private static void runDoctest(Doctest dt) throws Exception {
        String dir = dt.directive();
        if (dir.equals("ok")) {
            BabbleScriptEngine engine = newEngine();
            engine.eval(dt.source());
            return;
        }
        if (dir.startsWith("fail=")) {
            String expectedCode = dir.substring("fail=".length()).trim();
            BabbleScriptEngine engine = newEngine();
            DiagnosticScriptException ex =
                    Assertions.assertThrows(
                            DiagnosticScriptException.class,
                            () -> engine.eval(dt.source()),
                            "Expected failure " + expectedCode + " for:\n" + dt.source());
            List<String> actualCodes = ex.diagnostics().stream().map(d -> d.code().code()).toList();
            Assertions.assertTrue(
                    actualCodes.contains(expectedCode),
                    "Expected code "
                            + expectedCode
                            + " but got "
                            + actualCodes
                            + " (message: "
                            + ex.getMessage()
                            + ") for:\n"
                            + dt.source());
            return;
        }
        if (dir.startsWith("warn=")) {
            String expectedCode = dir.substring("warn=".length()).trim();
            BabbleScriptEngine engine = newEngine();
            SimpleScriptContext ctx = new SimpleScriptContext();
            List<Diagnostic> captured = new ArrayList<>();
            ctx.setAttribute(
                    EngineDiagnostics.DIAGNOSTIC_CAPTURE, captured, ScriptContext.ENGINE_SCOPE);
            engine.eval(dt.source(), ctx);
            List<String> warnCodes =
                    captured.stream()
                            .filter(d -> d.severity() == Severity.WARNING)
                            .map(d -> d.code().code())
                            .toList();
            Assertions.assertTrue(
                    warnCodes.contains(expectedCode),
                    "Expected warning "
                            + expectedCode
                            + " but got "
                            + warnCodes
                            + " (captured: "
                            + captured
                            + ") for:\n"
                            + dt.source());
            return;
        }
        if (dir.startsWith("wasm-fail=") || dir.startsWith("wasm-bare-fail=")) {
            boolean bare = dir.startsWith("wasm-bare-fail=");
            String expectedCode =
                    dir.substring(bare ? "wasm-bare-fail=".length() : "wasm-fail=".length()).trim();
            CompilationTarget target =
                    bare ? CompilationTarget.WASM_BARE : CompilationTarget.WASM_JS;
            BabbleScriptEngine engine = newEngine();
            List<BabbleScriptEngine.HirProgramModule> mods =
                    engine.compileSourceToHir(dt.source(), "explain.ba", target);
            List<HirModule> hirs =
                    mods.stream().map(BabbleScriptEngine.HirProgramModule::hir).toList();
            List<WasmPortabilityChecker.Diagnostic> diags =
                    WasmPortabilityChecker.check(hirs, target);
            List<String> actualCodes = diags.stream().map(d -> d.code().code()).toList();
            Assertions.assertTrue(
                    actualCodes.contains(expectedCode),
                    "Expected Wasm portability code "
                            + expectedCode
                            + " but got "
                            + actualCodes
                            + " ("
                            + diags
                            + ") for:\n"
                            + dt.source());
            return;
        }
        Assertions.fail("Unknown doctest directive: " + dir);
    }

    @Test
    public void unicodeDirectionalityControlCharactersTriggerE0005() {
        int[] bidiCodePoints = {
            0x202A, 0x202B, 0x202C, 0x202D, 0x202E, 0x2066, 0x2067, 0x2068, 0x2069
        };
        for (int cp : bidiCodePoints) {
            String src = "# comment " + Character.toString(cp) + "\n1\n";
            BabbleScriptEngine engine = newEngine();
            DiagnosticScriptException ex =
                    Assertions.assertThrows(
                            DiagnosticScriptException.class,
                            () -> engine.eval(src),
                            "Expected E0005 for U+" + Integer.toHexString(cp));
            Assertions.assertEquals(
                    List.of(DiagnosticCode.E0005),
                    ex.diagnostics().stream().map(Diagnostic::code).toList());
        }
    }

    private static BabbleScriptEngine newEngine() {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, BabbleScriptEngine.Mode.COMPILE);
        engine.put(BabbleCompiler.OPT_LEVEL, 1);
        return engine;
    }
}
