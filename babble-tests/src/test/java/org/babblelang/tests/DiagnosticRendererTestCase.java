package org.babblelang.tests;

import java.util.List;
import java.util.Map;
import org.babblelang.common.BabbleFrame;
import org.babblelang.common.SourceSpan;
import org.babblelang.diagnostics.ColorMode;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.DiagnosticCode;
import org.babblelang.diagnostics.DiagnosticCollector;
import org.babblelang.diagnostics.DiagnosticFormat;
import org.babblelang.diagnostics.DiagnosticRenderer;
import org.babblelang.diagnostics.Levenshtein;
import org.babblelang.diagnostics.SourceLookup;
import org.babblelang.runtime.jvm.RuntimeDiagnosticFormat;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/** Unit tests for {@link DiagnosticRenderer}, {@link RuntimeDiagnosticFormat} parity & helpers. */
public class DiagnosticRendererTestCase {

    @Test
    public void crossModuleMultiSpanRichRendering() {
        String mainSrc = "\n".repeat(17) + "    cam.setWidth(\"wide\")\n";
        String camSrc = "\n".repeat(11) + "    def setWidth = fn mut (w: int): null -> (\n";
        SourceLookup lookup =
                SourceLookup.ofMap(Map.of("main.ba", mainSrc, "core/camera.ba", camSrc));

        Diagnostic diag =
                Diagnostic.error(
                                DiagnosticCode.E0201,
                                "Cannot assign 'string' to 'int'",
                                new SourceSpan("main.ba", 18, 18, 18, 23))
                        .primaryLabel("expected 'int', found 'string'")
                        .secondary(
                                new SourceSpan("core/camera.ba", 12, 28, 12, 33),
                                "parameter 'w' declared as 'int' here")
                        .help("convert the value with 'int(...)' or pass an 'int'")
                        .build();

        String rendered =
                DiagnosticRenderer.render(
                        diag,
                        lookup,
                        List.of(),
                        new DiagnosticRenderer.Options(DiagnosticFormat.RICH, false, true, true));

        String expected =
                """
                error[E0201]: Cannot assign 'string' to 'int'
                  --> main.ba:18:18
                   |
                18 |     cam.setWidth("wide")
                   |                  ^^^^^^ expected 'int', found 'string'
                   |
                  ::: core/camera.ba:12:28
                   |
                12 |     def setWidth = fn mut (w: int): null -> (
                   |                            ------ parameter 'w' declared as 'int' here
                   |
                   = help: convert the value with 'int(...)' or pass an 'int'
                   = note: run 'babble --explain E0201' for more details\
                """;
        Assertions.assertEquals(expected, rendered);
    }

    @Test
    public void runtimeDiagnosticFormatMatchesDiagnosticRendererByteForByte() {
        String mathSrc = "\n".repeat(13) + "    return total / count\n";
        SourceSpan span = new SourceSpan("core/math.ba", 14, 12, 14, 24);
        List<BabbleFrame> frames =
                List.of(
                        new BabbleFrame("core/math.ba", "clamp", 14, true),
                        new BabbleFrame("core/camera.ba", "Camera.renderPixel", 87, false),
                        new BabbleFrame("raytracer_ppm.ba", "<module>", 48, false));
        Diagnostic diag =
                Diagnostic.error(DiagnosticCode.E0601, "Division by zero", span)
                        .primaryLabel("runtime arithmetic error")
                        .build();

        String fromCore =
                DiagnosticRenderer.render(
                        diag,
                        SourceLookup.single("core/math.ba", mathSrc),
                        frames,
                        DiagnosticRenderer.Options.RICH_PLAIN);
        String fromRuntime =
                RuntimeDiagnosticFormat.formatRich(
                        "E0601",
                        "Division by zero",
                        span,
                        "runtime arithmetic error",
                        mathSrc,
                        frames,
                        false,
                        true);
        Assertions.assertEquals(fromCore, fromRuntime);

        String coreJson =
                DiagnosticRenderer.render(
                        diag, SourceLookup.EMPTY, frames, DiagnosticRenderer.Options.JSON);
        String rtJson =
                RuntimeDiagnosticFormat.formatJson(
                        "E0601", "Division by zero", span, "runtime arithmetic error", frames);
        Assertions.assertEquals(coreJson, rtJson);
    }

    @Test
    public void tabNormalizationGapBridgingAndElision() {
        String src =
                "def open = (\n"
                        + "\tx + 1\n"
                        + "line3\n"
                        + "line4\n"
                        + "line5\n"
                        + "line6\n"
                        + "def next = 1\n";
        Diagnostic diag =
                Diagnostic.error(
                                DiagnosticCode.E0011,
                                "Unclosed '(' before end of input",
                                new SourceSpan("a.ba", 7, 1, 7, 3))
                        .primaryLabel("expected ')' before this declaration")
                        .secondary(new SourceSpan("a.ba", 1, 12, 1, 12), "'(' opened here")
                        .build();
        String rendered =
                DiagnosticRenderer.render(
                        diag,
                        SourceLookup.single("a.ba", src),
                        List.of(),
                        DiagnosticRenderer.Options.RICH_PLAIN);
        Assertions.assertTrue(rendered.contains("..."), rendered);
        Assertions.assertTrue(rendered.contains("'(' opened here"), rendered);
        Assertions.assertTrue(rendered.contains("^^^ expected ')'"), rendered);

        // Tabs expand to 4 spaces consistently for display and caret column.
        Diagnostic tabDiag =
                Diagnostic.error(
                                DiagnosticCode.E0101,
                                "No such name: x",
                                new SourceSpan("a.ba", 2, 2, 2, 2))
                        .build();
        String tabRendered =
                DiagnosticRenderer.render(
                        tabDiag,
                        SourceLookup.single("a.ba", src),
                        List.of(),
                        DiagnosticRenderer.Options.RICH_PLAIN);
        Assertions.assertTrue(tabRendered.contains(" 2 |     x + 1\n   |     ^"), tabRendered);
    }

    @Test
    public void levenshteinAndCollectorAndColorMode() {
        Assertions.assertEquals(
                java.util.Optional.of("println"),
                Levenshtein.suggest("pritnln", List.of("print", "println", "printf")));
        Assertions.assertEquals(
                java.util.Optional.of("width"),
                Levenshtein.suggest("widht", List.of("height", "width", "depth")));
        Assertions.assertTrue(Levenshtein.suggest("zzzzzz", List.of("width", "height")).isEmpty());

        DiagnosticCollector collector = new DiagnosticCollector(2);
        Diagnostic d1 =
                Diagnostic.error(DiagnosticCode.E0101, "err1", new SourceSpan("b.ba", 5, 1, 5, 2))
                        .build();
        Diagnostic d2 =
                Diagnostic.error(DiagnosticCode.E0101, "err2", new SourceSpan("a.ba", 1, 1, 1, 2))
                        .build();
        Diagnostic d3 =
                Diagnostic.error(DiagnosticCode.E0101, "err3", new SourceSpan("c.ba", 1, 1, 1, 2))
                        .build();
        collector.add(d1);
        collector.add(d1); // duplicate dropped
        collector.add(d2);
        collector.add(d3); // capped
        Assertions.assertEquals(2, collector.errors().size());
        Assertions.assertEquals("a.ba", collector.errors().get(0).primarySpan().sourceName());
        Assertions.assertEquals(1, collector.suppressedErrors());
        Assertions.assertNotNull(collector.suppressedSummary());

        Assertions.assertTrue(ColorMode.AUTO.useColor(true, null));
        Assertions.assertFalse(ColorMode.AUTO.useColor(true, "1"));
        Assertions.assertFalse(ColorMode.AUTO.useColor(false, null));
        Assertions.assertTrue(ColorMode.ALWAYS.useColor(false, "1"));
        Assertions.assertFalse(ColorMode.NEVER.useColor(true, null));
    }

    @Test
    public void richSyntaxDiagnosticsAndPerPassAccumulation() throws Exception {
        var engine =
                (org.babblelang.engine.BabbleScriptEngine)
                        org.babblelang.engine.BabbleScriptEngineFactory.INSTANCE.getScriptEngine();

        // 1. Unclosed '(' produces E0011 with secondary opening-delimiter span.
        String unclosedSrc = "def f = fn (x: int): int -> (\n  x + 1\n";
        var unclosedEx =
                Assertions.assertThrows(
                        org.babblelang.engine.DiagnosticScriptException.class,
                        () ->
                                org.babblelang.engine.BabbleScriptEngine.parseSource(
                                        unclosedSrc, "m.ba"));
        Assertions.assertEquals(1, unclosedEx.diagnostics().size());
        Diagnostic unclosedDiag = unclosedEx.diagnostics().get(0);
        Assertions.assertEquals(DiagnosticCode.E0011, unclosedDiag.code());
        Assertions.assertEquals(1, unclosedDiag.secondary().size());
        Assertions.assertTrue(unclosedDiag.secondary().get(0).label().contains("'(' opened here"));

        // 2. Common mistake: `def x == 1` gets actionable help hint.
        var eqEx =
                Assertions.assertThrows(
                        org.babblelang.engine.DiagnosticScriptException.class,
                        () ->
                                org.babblelang.engine.BabbleScriptEngine.parseSource(
                                        "def x == 1", "m.ba"));
        Assertions.assertTrue(
                eqEx.diagnostics().get(0).helps().stream().anyMatch(h -> h.contains("not '=='")),
                eqEx.diagnostics().toString());

        // 3. Per-pass multi-error accumulation in BlockScopes (Pass 1).
        var scopeCtx = new javax.script.SimpleScriptContext();
        scopeCtx.setErrorWriter(new java.io.StringWriter());
        var scopeEx =
                Assertions.assertThrows(
                        org.babblelang.engine.TypeCheckException.class,
                        () -> engine.eval("def x = 1\ndef x = 2\nreturn 1\nbreak\n", scopeCtx));
        Assertions.assertTrue(
                scopeEx.diagnostics().size() >= 3,
                "Expected >= 3 accumulated Pass-1 errors, got " + scopeEx.diagnostics());

        // 4. Per-pass multi-error accumulation in TypeChecks (Pass 2).
        var checkEx =
                Assertions.assertThrows(
                        org.babblelang.engine.TypeCheckException.class,
                        () -> engine.eval("def a = 1\ndef b = 2\na = 3\nb = 4\n", scopeCtx));
        Assertions.assertEquals(2, checkEx.diagnostics().size(), checkEx.diagnostics().toString());

        // 5. Levenshtein suggestion on undefined name + cross-module provenance span.
        var typoEx =
                Assertions.assertThrows(
                        org.babblelang.engine.TypeCheckException.class,
                        () -> engine.eval("pritnln(1)", scopeCtx));
        Assertions.assertTrue(
                typoEx.diagnostics().get(0).helps().stream().anyMatch(h -> h.contains("println")),
                typoEx.diagnostics().toString());

        engine.put(
                org.babblelang.engine.BabbleScriptEngine.MODULE_SOURCE,
                new org.babblelang.engine.MapModuleSource(
                        Map.of("lib.ba", "export def greet = fn (n: int): int -> ( n + 1 )\n")));
        var xmodEx =
                Assertions.assertThrows(
                        org.babblelang.engine.TypeCheckException.class,
                        () ->
                                engine.eval(
                                        "def lib = import(\"lib.ba\")\nlib.greet(\"hi\")\n",
                                        scopeCtx));
        Assertions.assertTrue(
                xmodEx.diagnostics().get(0).secondary().stream()
                        .anyMatch(ls -> "lib.ba".equals(ls.span().sourceName())),
                xmodEx.diagnostics().toString());
    }
}
