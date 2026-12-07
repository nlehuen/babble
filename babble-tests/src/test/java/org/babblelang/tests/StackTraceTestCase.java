package org.babblelang.tests;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.babblelang.common.BabbleFrame;
import org.babblelang.common.SourceSpan;
import org.babblelang.compiler.BabbleCompiler;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.DiagnosticCode;
import org.babblelang.diagnostics.DiagnosticFormat;
import org.babblelang.diagnostics.DiagnosticRenderer;
import org.babblelang.diagnostics.SourceLookup;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.DiagnosticScriptException;
import org.babblelang.engine.FileModuleSource;
import org.babblelang.runtime.jvm.BabbleStackTrace;
import org.babblelang.runtime.jvm.RuntimeDiagnosticFormat;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Focused stack-trace and {@link RuntimeDiagnosticFormat} vs. {@link DiagnosticRenderer} parity
 * tests ({@code BIP062-P8}).
 */
public class StackTraceTestCase {

    @Test
    public void runtimeDiagnosticFormatMatchesDiagnosticRendererByteForByte() {
        String source = "def boom = fn (x: int): int -> (\n\t10 // x\n)\nboom(0)\n";
        SourceSpan span = new SourceSpan("trace.ba", 2, 2, 2, 8);
        List<BabbleFrame> frames =
                List.of(
                        new BabbleFrame("trace.ba", "boom", 2, true),
                        new BabbleFrame("trace.ba", "<module>", 4, false));
        Diagnostic diag =
                Diagnostic.error(DiagnosticCode.E0601, "Division by zero", span)
                        .primaryLabel("runtime arithmetic error")
                        .build();
        SourceLookup lookup = SourceLookup.ofMap(java.util.Map.of("trace.ba", source));

        for (boolean ansi : new boolean[] {false, true}) {
            for (boolean showInlined : new boolean[] {false, true}) {
                String expectedRich =
                        DiagnosticRenderer.render(
                                diag,
                                lookup,
                                frames,
                                new DiagnosticRenderer.Options(
                                        DiagnosticFormat.RICH, ansi, false, showInlined));
                String actualRich =
                        RuntimeDiagnosticFormat.formatRich(
                                "E0601",
                                "Division by zero",
                                span,
                                "runtime arithmetic error",
                                source,
                                frames,
                                ansi,
                                showInlined);
                Assertions.assertEquals(
                        expectedRich,
                        actualRich,
                        "RuntimeDiagnosticFormat.formatRich must match DiagnosticRenderer (ansi="
                                + ansi
                                + ", showInlined="
                                + showInlined
                                + ")");
            }
        }

        String expectedJson =
                DiagnosticRenderer.render(diag, lookup, frames, DiagnosticRenderer.Options.JSON);
        String actualJson =
                RuntimeDiagnosticFormat.formatJson(
                        "E0601", "Division by zero", span, "runtime arithmetic error", frames);
        Assertions.assertEquals(
                expectedJson,
                actualJson,
                "RuntimeDiagnosticFormat.formatJson must match DiagnosticRenderer");
    }

    @Test
    public void stackTraceModesParseAndFormatCleanly() {
        Assertions.assertEquals(
                BabbleStackTrace.Mode.BABBLE,
                BabbleStackTrace.Mode.parse("babble", BabbleStackTrace.Mode.NONE));
        Assertions.assertEquals(
                BabbleStackTrace.Mode.NONE,
                BabbleStackTrace.Mode.parse("none", BabbleStackTrace.Mode.BABBLE));
        Assertions.assertEquals(
                BabbleStackTrace.Mode.FULL,
                BabbleStackTrace.Mode.parse("full", BabbleStackTrace.Mode.BABBLE));
        Assertions.assertEquals(
                BabbleStackTrace.Mode.BABBLE,
                BabbleStackTrace.Mode.parse("unknown", BabbleStackTrace.Mode.BABBLE));

        List<BabbleFrame> frames =
                List.of(
                        new BabbleFrame("math.ba", "clamp", 4, true),
                        new BabbleFrame("main.ba", "<module>", 2, false));
        Assertions.assertEquals(
                "    at clamp (math.ba:4) [inlined]\n    at <module> (main.ba:2)",
                BabbleStackTrace.formatFrames(frames, true));
        Assertions.assertEquals(
                "    at clamp (math.ba:4)\n    at <module> (main.ba:2)",
                BabbleStackTrace.formatFrames(frames, false));
    }

    @Test
    public void crossModuleTryCatchRethrowAndInitParityAcrossModes(@TempDir Path tmp)
            throws Exception {
        Files.writeString(
                tmp.resolve("helper.ba"),
                """
                export def Box = class () (
                    def v: int
                    init (n: int) -> (
                        if n == 0 then ( throw exception("zero box") )
                        this.v = n
                    )
                )
                export def build = fn (n: int): Box -> (
                    try (
                        Box(n)
                    ) catch e: exception then (
                        throw e
                    )
                )
                """);
        String main =
                """
                def h = import("helper.ba")
                def run = fn (x: int): int -> (
                    h.build(x).v
                )
                run(0)
                """;

        List<BabbleFrame> interpFrames = runAndExtractLogicalFrames(tmp, main, false, 0);
        List<BabbleFrame> o0Frames = runAndExtractLogicalFrames(tmp, main, true, 0);
        List<BabbleFrame> o1Frames = runAndExtractLogicalFrames(tmp, main, true, 1);
        List<BabbleFrame> o2Frames = runAndExtractLogicalFrames(tmp, main, true, 2);

        Assertions.assertTrue(
                interpFrames.size() >= 3,
                "Expected >= 3 frames (Box.init, build, run, <module>), got: " + interpFrames);
        Assertions.assertEquals(
                interpFrames, o0Frames, "Logical frames mismatch between interpret and -O0");
        Assertions.assertEquals(
                interpFrames, o1Frames, "Logical frames mismatch between interpret and -O1");
        Assertions.assertEquals(
                interpFrames, o2Frames, "Logical frames mismatch between interpret and -O2");
    }

    private static List<BabbleFrame> runAndExtractLogicalFrames(
            Path root, String main, boolean compile, int opt) throws Exception {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(
                BabbleScriptEngine.MODE,
                compile ? BabbleScriptEngine.Mode.COMPILE : BabbleScriptEngine.Mode.INTERPRET);
        engine.put(BabbleCompiler.OPT_LEVEL, opt);
        engine.put(BabbleCompiler.DEBUG, true);
        engine.put(BabbleScriptEngine.MODULE_SOURCE, FileModuleSource.rooted(root));
        DiagnosticScriptException ex =
                Assertions.assertThrows(DiagnosticScriptException.class, () -> engine.eval(main));
        return ex.frames().stream()
                .map(f -> new BabbleFrame(f.moduleName(), f.symbolName(), f.line(), false))
                .toList();
    }
}
