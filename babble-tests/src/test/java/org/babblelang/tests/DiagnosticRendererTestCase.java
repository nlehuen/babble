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
}
