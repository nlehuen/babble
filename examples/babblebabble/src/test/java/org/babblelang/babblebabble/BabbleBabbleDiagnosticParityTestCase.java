package org.babblelang.babblebabble;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import javax.script.ScriptContext;
import javax.script.ScriptEngine;
import javax.script.SimpleScriptContext;
import org.babblelang.common.BabbleFrame;
import org.babblelang.common.SourceSpan;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.DiagnosticCode;
import org.babblelang.diagnostics.DiagnosticFormat;
import org.babblelang.diagnostics.DiagnosticRenderer;
import org.babblelang.diagnostics.SourceLookup;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.DiagnosticScriptException;
import org.babblelang.engine.FileModuleSource;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Byte-for-byte parity tests between Java's {@link DiagnosticRenderer} / {@link
 * org.babblelang.runtime.jvm.BabbleStackTrace} and {@code babblebabble/diagnostic.ba} ({@code
 * BIP062-D14}, {@code BIP062-I7}).
 */
public class BabbleBabbleDiagnosticParityTestCase {
    private static final Path BB_ROOT =
            BabbleBabblePaths.resolve("examples/babblebabble/src/main/babble/babblebabble");

    private static Object evalInBabbleCore(String script) throws Exception {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, BabbleScriptEngine.Mode.COMPILE);
        engine.put(BabbleScriptEngine.MODULE_SOURCE, FileModuleSource.rooted(BB_ROOT));
        return engine.eval(script);
    }

    @Test
    public void richPlainAndJsonByteIdenticalAcrossSingleMultiLineTabsAndCrossFile()
            throws Exception {
        // 1. Cross-file secondary span + tabs + helps + notes + explain hint + frames
        String mainSrc = "def helper = import(\"util.ba\")\n\twidth = \"wide\"\n";
        String utilSrc = "export def width: int = 800\n";
        SourceLookup lookup = SourceLookup.ofMap(Map.of("main.ba", mainSrc, "util.ba", utilSrc));

        Diagnostic javaDiag =
                Diagnostic.error(
                                DiagnosticCode.E0201,
                                "Cannot assign 'string' to 'int'",
                                new SourceSpan("main.ba", 2, 10, 2, 15))
                        .primaryLabel("expected 'int', found 'string'")
                        .secondary(
                                new SourceSpan("util.ba", 1, 19, 1, 21),
                                "declared as 'int' here")
                        .note("implicit narrowing is disabled")
                        .help("convert with 'int(...)'")
                        .build();
        List<BabbleFrame> javaFrames =
                List.of(
                        new BabbleFrame("util.ba", "check", 4, true),
                        new BabbleFrame("main.ba", "<module>", 2, false));

        String javaRich =
                DiagnosticRenderer.render(
                        javaDiag,
                        lookup,
                        javaFrames,
                        new DiagnosticRenderer.Options(DiagnosticFormat.RICH, false, true, true));
        String javaRichAnsi =
                DiagnosticRenderer.render(
                        javaDiag,
                        lookup,
                        javaFrames,
                        new DiagnosticRenderer.Options(DiagnosticFormat.RICH, true, false, false));
        String javaPlain =
                DiagnosticRenderer.render(
                        javaDiag, lookup, javaFrames, DiagnosticRenderer.Options.PLAIN);
        String javaJson =
                DiagnosticRenderer.render(
                        javaDiag, lookup, javaFrames, DiagnosticRenderer.Options.JSON);

        String bbScript =
                """
                def d = import("diagnostic.ba")
                def srcs = map of (string, string) (
                    entry("main.ba", "def helper = import(\\"util.ba\\")\\n\\twidth = \\"wide\\"\\n"),
                    entry("util.ba", "export def width: int = 800\\n")
                )
                def primary = d.LabeledSpan(d.SourceSpan("main.ba", 2, 10, 2, 15), "expected 'int', found 'string'", d.LabelStyle.PRIMARY)
                def sec = list of d.LabeledSpan (
                    d.LabeledSpan(d.SourceSpan("util.ba", 1, 19, 1, 21), "declared as 'int' here", d.LabelStyle.SECONDARY)
                )
                def diag = d.Diagnostic(
                    "E0201",
                    d.Severity.ERROR,
                    "Cannot assign 'string' to 'int'",
                    primary,
                    freeze(move(sec)),
                    list("implicit narrowing is disabled"),
                    list("convert with 'int(...)'")
                )
                def frames = list of d.BabbleFrame (
                    d.BabbleFrame("util.ba", "check", 4, true),
                    d.BabbleFrame("main.ba", "<module>", 2, false)
                )
                def rich = d.renderRich(diag, srcs, frames, d.RenderOptions(false, true, true))
                def ansi = d.renderRich(diag, srcs, frames, d.RenderOptions(true, false, false))
                def plain = d.renderPlain(diag, frames, true)
                def json = d.renderJson(diag, frames)
                list(rich, ansi, plain, json)
                """;
        @SuppressWarnings("unchecked")
        List<String> bbOut = (List<String>) evalInBabbleCore(bbScript);
        Assertions.assertEquals(javaRich, bbOut.get(0), "RICH output mismatch");
        Assertions.assertEquals(javaRichAnsi, bbOut.get(1), "ANSI RICH output mismatch");
        Assertions.assertEquals(javaPlain, bbOut.get(2), "PLAIN output mismatch");
        Assertions.assertEquals(javaJson, bbOut.get(3), "JSON output mismatch");
    }

    @Test
    public void multilineSpanElisionAndBridgeGapsByteIdentical() throws Exception {
        StringBuilder srcBuilder = new StringBuilder();
        for (int i = 1; i <= 12; i++) {
            srcBuilder.append("line ").append(i).append('\n');
        }
        String src = srcBuilder.toString();
        SourceLookup lookup = SourceLookup.ofMap(Map.of("big.ba", src));

        Diagnostic elided =
                Diagnostic.error(
                                DiagnosticCode.E0011,
                                "Unclosed block",
                                new SourceSpan("big.ba", 2, 1, 10, 6))
                        .primaryLabel("block spans 9 lines")
                        .build();
        Diagnostic bridged =
                Diagnostic.error(
                                DiagnosticCode.E0201,
                                "Type mismatch",
                                new SourceSpan("big.ba", 9, 1, 9, 4))
                        .primaryLabel("here")
                        .secondary(new SourceSpan("big.ba", 2, 1, 2, 4), "earlier")
                        .secondary(new SourceSpan("big.ba", 4, 1, 4, 4), "nearby")
                        .build();

        String javaElided =
                DiagnosticRenderer.render(
                        elided, lookup, List.of(), DiagnosticRenderer.Options.RICH_PLAIN);
        String javaBridged =
                DiagnosticRenderer.render(
                        bridged, lookup, List.of(), DiagnosticRenderer.Options.RICH_PLAIN);

        String bbScript =
                """
                def d = import("diagnostic.ba")
                var src = ""
                var i = 1
                while i <= 12 then (
                    src = src + "line " + string(i) + "\\n"
                    i += 1
                )
                def srcs = map of (string, string) (entry("big.ba", src))
                def elided = d.Diagnostic(
                    "E0011",
                    d.Severity.ERROR,
                    "Unclosed block",
                    d.LabeledSpan(d.SourceSpan("big.ba", 2, 1, 10, 6), "block spans 9 lines", d.LabelStyle.PRIMARY)
                )
                def bridged = d.Diagnostic(
                    "E0201",
                    d.Severity.ERROR,
                    "Type mismatch",
                    d.LabeledSpan(d.SourceSpan("big.ba", 9, 1, 9, 4), "here", d.LabelStyle.PRIMARY),
                    list(
                        d.LabeledSpan(d.SourceSpan("big.ba", 2, 1, 2, 4), "earlier", d.LabelStyle.SECONDARY),
                        d.LabeledSpan(d.SourceSpan("big.ba", 4, 1, 4, 4), "nearby", d.LabelStyle.SECONDARY)
                    )
                )
                list(
                    d.renderRich(elided, srcs),
                    d.renderRich(bridged, srcs)
                )
                """;
        @SuppressWarnings("unchecked")
        List<String> bbOut = (List<String>) evalInBabbleCore(bbScript);
        Assertions.assertEquals(javaElided, bbOut.get(0), "Elided multiline span mismatch");
        Assertions.assertEquals(javaBridged, bbOut.get(1), "Bridge gap rendering mismatch");
    }

    @Test
    public void parseUnclosedDelimiterAndRuntimeMultiModuleAndTcoStackTraces(@TempDir Path tmp)
            throws Exception {
        // 1. Parse error with unclosed '(' emits E0011 + secondary span at '('
        BabbleScriptEngine bbEngine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        bbEngine.put(BabbleScriptEngine.MODE, BabbleScriptEngine.Mode.BABBLEBABBLE);
        DiagnosticScriptException unclosedEx =
                Assertions.assertThrows(
                        DiagnosticScriptException.class,
                        () -> bbEngine.eval("def f = fn (x: int): int -> (\n    x + 1\n"));
        Assertions.assertFalse(unclosedEx.diagnostics().isEmpty());
        Diagnostic unclosedDiag = unclosedEx.diagnostics().get(0);
        Assertions.assertEquals(DiagnosticCode.E0011, unclosedDiag.code());
        Assertions.assertFalse(
                unclosedDiag.secondary().isEmpty(),
                "Expected secondary span at unmatched '('");

        // 2. Cross-module multi-frame runtime stack trace parity vs Java interpreter
        java.nio.file.Files.writeString(
                tmp.resolve("math_helper.ba"),
                """
                export def boom = fn (x: int): int -> (
                    10 // x
                )
                """);
        String mainCode =
                """
                def mh = import("math_helper.ba")
                def outer = fn (n: int): int -> (
                    mh.boom(n)
                )
                outer(0)
                """;

        BabbleScriptEngine refEngine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        refEngine.put(BabbleScriptEngine.MODE, BabbleScriptEngine.Mode.INTERPRET);
        refEngine.put(BabbleScriptEngine.MODULE_SOURCE, FileModuleSource.rooted(tmp));
        ScriptContext refCtx = new SimpleScriptContext();
        refCtx.setAttribute(ScriptEngine.FILENAME, "main.ba", ScriptContext.ENGINE_SCOPE);
        DiagnosticScriptException refEx =
                Assertions.assertThrows(
                        DiagnosticScriptException.class, () -> refEngine.eval(mainCode, refCtx));

        BabbleScriptEngine bbModEngine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        bbModEngine.put(BabbleScriptEngine.MODE, BabbleScriptEngine.Mode.BABBLEBABBLE);
        bbModEngine.put(BabbleScriptEngine.MODULE_SOURCE, FileModuleSource.rooted(tmp));
        ScriptContext bbCtx = new SimpleScriptContext();
        bbCtx.setAttribute(ScriptEngine.FILENAME, "main.ba", ScriptContext.ENGINE_SCOPE);
        DiagnosticScriptException bbEx =
                Assertions.assertThrows(
                        DiagnosticScriptException.class, () -> bbModEngine.eval(mainCode, bbCtx));

        Assertions.assertEquals(
                DiagnosticCode.E0601,
                bbEx.diagnostics().get(0).code(),
                "Expected E0601 division by zero");
        Assertions.assertEquals(
                refEx.frames(),
                bbEx.frames(),
                "Multi-module BabbleFrame stack must match Java interpreter");

        // 3. TCO O(1) stack-frame parity (5,000 tail iterations produce 2 frames, not 5,001)
        String tcoCode =
                """
                def countdown = fn (n: int): int -> (
                    if n == 0 then (10 // n) else (recurse(n - 1))
                )
                countdown(5000)
                """;
        DiagnosticScriptException tcoEx =
                Assertions.assertThrows(
                        DiagnosticScriptException.class, () -> bbEngine.eval(tcoCode));
        Assertions.assertEquals(
                2,
                tcoEx.frames().size(),
                "Expected O(1) TCO stack frames, got: " + tcoEx.frames());
        Assertions.assertEquals("countdown", tcoEx.frames().get(0).symbolName());
        Assertions.assertEquals("<module>", tcoEx.frames().get(1).symbolName());
    }
}
