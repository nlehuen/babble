package org.babblelang.tests;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.babblelang.common.BabbleFrame;
import org.babblelang.common.DebugIndex;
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
import org.babblelang.runtime.jvm.BabbleException;
import org.babblelang.runtime.jvm.BabbleStackTrace;
import org.babblelang.runtime.jvm.RuntimeDiagnosticFormat;
import org.babblelang.runtime.jvm.ThrownException;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Focused stack-trace and {@link RuntimeDiagnosticFormat} vs. {@link DiagnosticRenderer} parity
 * tests ({@code BIP062-I8}).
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

    @Test
    public void debugIndexBinarySerializationAndEdgeCases() throws Exception {
        // Empty index round-trip
        Assertions.assertTrue(DebugIndex.EMPTY.isEmpty());
        Assertions.assertNull(DebugIndex.EMPTY.lookupSpan("a", "m", 1));
        Assertions.assertNull(DebugIndex.EMPTY.lookupInline("a", "m", 1));

        DebugIndex.Builder b = DebugIndex.builder();
        SourceSpan sp1 = new SourceSpan("a.ba", 10, 5, 10, 12);
        SourceSpan sp2 = new SourceSpan("a.ba", 10, 15, 10, 20);
        SourceSpan sp3 = new SourceSpan("b.ba", 3, 1, 3, 8);
        b.recordSpan("babble/a$ba", "fn$f", 10, sp1);
        b.recordSpan("babble/a$ba", "fn$f", 10, sp2); // coarse multi-site line
        b.recordSpan("babble/a$ba", "fn$g", 3, sp3); // single-site line
        b.recordInline(
                "babble/a$ba",
                "run",
                10001,
                List.of(
                        new BabbleFrame("b.ba", "leaf", 3, true),
                        new BabbleFrame("a.ba", "<module>", 8, false)),
                sp3);
        DebugIndex built = b.build();
        Assertions.assertFalse(built.isEmpty());
        Assertions.assertEquals(built, DebugIndex.builder().mergeFrom(built).build());
        Assertions.assertEquals(
                built.hashCode(), DebugIndex.builder().mergeFrom(built).build().hashCode());

        byte[] bytes = built.toBytes();
        DebugIndex decoded = DebugIndex.read(new ByteArrayInputStream(bytes));
        Assertions.assertEquals(built, decoded);

        DebugIndex.SpanEntry coarse = decoded.lookupSpan("babble/a$ba", "fn$f", 10);
        Assertions.assertNotNull(coarse);
        Assertions.assertEquals(10, coarse.line());
        Assertions.assertEquals(5, coarse.column());
        Assertions.assertEquals(20, coarse.endColumn());

        DebugIndex.SpanEntry single = decoded.lookupSpan("babble/a$ba", "fn$g", 3);
        Assertions.assertEquals(sp3, single.toSourceSpan());

        DebugIndex.InlineEntry inl = decoded.lookupInline("babble/a$ba", "run", 10001);
        Assertions.assertNotNull(inl);
        Assertions.assertEquals(2, inl.frames().size());
        Assertions.assertEquals(sp3, inl.innermostSpan().toSourceSpan());

        // Corrupt/unrecognized records throw IOException cleanly
        Assertions.assertThrows(
                java.io.IOException.class,
                () ->
                        DebugIndex.read(
                                new ByteArrayInputStream(
                                        "not-a-debug-index\n"
                                                .getBytes(
                                                        java.nio.charset.StandardCharsets.UTF_8))));
        Assertions.assertThrows(
                java.io.IOException.class,
                () ->
                        DebugIndex.read(
                                new ByteArrayInputStream(
                                        "v1\nS\tshort\n"
                                                .getBytes(
                                                        java.nio.charset.StandardCharsets.UTF_8))));
        Assertions.assertThrows(
                java.io.IOException.class,
                () ->
                        DebugIndex.read(
                                new ByteArrayInputStream(
                                        "v1\nI\tc\tm\t1\ta.ba\t1\t1\t1\t2\t0\n"
                                                .getBytes(
                                                        java.nio.charset.StandardCharsets.UTF_8))));
        Assertions.assertThrows(
                java.io.IOException.class,
                () ->
                        DebugIndex.read(
                                new ByteArrayInputStream(
                                        "v1\nI\tc\tm\t1\ta.ba\t1\t1\t1\t2\t0\t2\tf|s|1|1\n"
                                                .getBytes(
                                                        java.nio.charset.StandardCharsets.UTF_8))));
        Assertions.assertThrows(
                java.io.IOException.class,
                () ->
                        DebugIndex.read(
                                new ByteArrayInputStream(
                                        "v1\nI\tc\tm\t1\ta.ba\t1\t1\t1\t2\t0\t1\tbadframe\n"
                                                .getBytes(
                                                        java.nio.charset.StandardCharsets.UTF_8))));
        Assertions.assertThrows(
                java.io.IOException.class,
                () ->
                        DebugIndex.read(
                                new ByteArrayInputStream(
                                        "v1\nX\tc\tm\t1\ta.ba\t1\t1\t1\t2\t0\n"
                                                .getBytes(
                                                        java.nio.charset.StandardCharsets.UTF_8))));

        // Empty v1 stream returns DebugIndex.EMPTY; blank lines & null innermost span & escapes
        Assertions.assertSame(
                DebugIndex.EMPTY,
                DebugIndex.read(
                        new ByteArrayInputStream(
                                "v1\n\n".getBytes(java.nio.charset.StandardCharsets.UTF_8))));
        DebugIndex escapedIdx =
                DebugIndex.builder()
                        .recordSpan(
                                "babble/e\\s$ba",
                                "fn\tname\nline",
                                5,
                                new SourceSpan("dir\\a\tb.ba", 5, 1, 5, 4))
                        .recordInline(
                                "babble/e\\s$ba",
                                "run",
                                99,
                                List.of(new BabbleFrame("m|1\\a", "f|2\tb", 7, true)),
                                null)
                        .build();
        DebugIndex escapedRoundTrip =
                DebugIndex.read(new ByteArrayInputStream(escapedIdx.toBytes()));
        Assertions.assertEquals(escapedIdx, escapedRoundTrip);
        Assertions.assertNull(
                escapedRoundTrip.lookupInline("babble/e\\s$ba", "run", 99).innermostSpan());
        Assertions.assertEquals(
                "m|1\\a",
                escapedRoundTrip
                        .lookupInline("babble/e\\s$ba", "run", 99)
                        .frames()
                        .get(0)
                        .moduleName());

        // LineKey compareTo, SpanEntry.mergeCoarse(null), Builder null/invalid guards
        DebugIndex.LineKey k1 = new DebugIndex.LineKey("a", "m1", 1);
        DebugIndex.LineKey k2 = new DebugIndex.LineKey("b", "m1", 1);
        DebugIndex.LineKey k3 = new DebugIndex.LineKey("a", "m2", 1);
        DebugIndex.LineKey k4 = new DebugIndex.LineKey("a", "m1", 2);
        Assertions.assertTrue(k1.compareTo(k2) < 0);
        Assertions.assertTrue(k1.compareTo(k3) < 0);
        Assertions.assertTrue(k1.compareTo(k4) < 0);
        Assertions.assertSame(single, single.mergeCoarse(null));
        Assertions.assertTrue(
                DebugIndex.builder()
                        .recordSpan(null, "m", 1, sp1)
                        .recordSpan("c", null, 1, sp1)
                        .recordSpan("c", "m", 0, sp1)
                        .recordSpan("c", "m", 1, null)
                        .recordSpan("c", "m", 1, SourceSpan.UNKNOWN)
                        .recordInline(null, "m", 1, List.of(), sp1)
                        .recordInline("c", "m", 1, List.of(), sp1)
                        .mergeFrom(null)
                        .mergeFrom(DebugIndex.EMPTY)
                        .build()
                        .isEmpty());

        // Weak classloader registry + resource loading + scriptInternalNameOf variants
        ClassLoader cl = StackTraceTestCase.class.getClassLoader();
        DebugIndex.register(null, "babble/x$ba", built);
        DebugIndex.register(cl, "", built);
        DebugIndex.register(cl, "babble/x$ba", DebugIndex.EMPTY);
        DebugIndex.register(cl, "babble/test_reg$ba", built);
        Assertions.assertSame(built, DebugIndex.loadForClassName("babble.test_reg$ba$C0$Foo", cl));
        Assertions.assertSame(
                built,
                DebugIndex.loadForClassName("babble.test_reg$ba$C0$Foo", new ClassLoader() {}));
        Assertions.assertSame(
                DebugIndex.EMPTY, DebugIndex.loadForClassName("babble.nonexistent$ba", cl));
        Assertions.assertSame(DebugIndex.EMPTY, DebugIndex.loadForClassName("", cl));
        Assertions.assertSame(
                DebugIndex.EMPTY, DebugIndex.loadForClassName("java.lang.String", cl));
        Assertions.assertSame(
                DebugIndex.EMPTY, DebugIndex.loadForClassName("babble.nonexistent$ba", null));
        Assertions.assertSame(DebugIndex.EMPTY, DebugIndex.loadForClass(null));
        Assertions.assertSame(DebugIndex.EMPTY, DebugIndex.loadForClass(String.class));
        ClassLoader resourceLoader =
                new ClassLoader() {
                    @Override
                    public java.io.InputStream getResourceAsStream(String name) {
                        if ("babble/res_mod$ba.debug".equals(name)) {
                            return new ByteArrayInputStream(bytes);
                        }
                        if ("babble/bad_mod$ba.debug".equals(name)) {
                            return new ByteArrayInputStream(
                                    "corrupt\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        }
                        return null;
                    }
                };
        Assertions.assertEquals(
                built, DebugIndex.loadForClassName("babble.res_mod$ba", resourceLoader));
        Assertions.assertSame(
                DebugIndex.EMPTY, DebugIndex.loadForClassName("babble.bad_mod$ba", resourceLoader));
        Assertions.assertEquals(
                "babble/foo$ba", DebugIndex.scriptInternalNameOf("babble.foo$ba$C0$Bar"));
        Assertions.assertEquals(
                "org/babblelang/generated/Script$1",
                DebugIndex.scriptInternalNameOf("org.babblelang.generated.Script$1$C0$Box"));
        Assertions.assertEquals(
                "org/babblelang/generated/Script$1",
                DebugIndex.scriptInternalNameOf("org.babblelang.generated.Script$1"));
        Assertions.assertEquals(
                "babble/plain", DebugIndex.scriptInternalNameOf("babble.plain$Inner"));
        Assertions.assertEquals("babble/plain", DebugIndex.scriptInternalNameOf("babble.plain"));
        Assertions.assertNull(DebugIndex.scriptInternalNameOf(null));
        Assertions.assertNull(DebugIndex.scriptInternalNameOf("java.lang.Object"));
    }

    @Test
    public void sourceSpanAndBabbleFrameAndRuntimeDiagnosticFormatEdgeCases() {
        SourceSpan u = SourceSpan.UNKNOWN;
        Assertions.assertFalse(u.hasLocation());
        Assertions.assertFalse(u.hasColumn());
        Assertions.assertFalse(u.hasOffsets());
        Assertions.assertEquals("x.ba", u.withSourceName("x.ba").sourceName());

        SourceSpan p = SourceSpan.point("a.ba", 4, 7);
        Assertions.assertTrue(p.hasLocation());
        Assertions.assertTrue(p.hasColumn());
        SourceSpan l = SourceSpan.lineOnly("a.ba", 4);
        Assertions.assertTrue(l.hasLocation());
        Assertions.assertFalse(l.hasColumn());
        SourceSpan merged = p.merge(new SourceSpan("a.ba", 6, 2, 6, 10));
        Assertions.assertEquals(4, merged.line());
        Assertions.assertEquals(6, merged.endLine());
        Assertions.assertFalse(merged.contains(p));
        SourceSpan outerOff = new SourceSpan("a.ba", 1, 1, 2, 10, 0, 20);
        SourceSpan innerOff = new SourceSpan("a.ba", 1, 5, 1, 9, 4, 8);
        Assertions.assertTrue(outerOff.contains(innerOff));
        Assertions.assertFalse(outerOff.contains(new SourceSpan("b.ba", 1, 5, 1, 9, 4, 8)));
        Assertions.assertEquals(p, p.merge(SourceSpan.UNKNOWN));
        Assertions.assertEquals(p, SourceSpan.UNKNOWN.merge(p));

        Assertions.assertEquals(
                "at <module> (<unknown>)", new BabbleFrame("", "", 0, false).format());

        // RuntimeDiagnosticFormat classifiers & formatters across all exception types
        Assertions.assertEquals(
                "E0610", RuntimeDiagnosticFormat.classifyCode(new StackOverflowError()));
        Assertions.assertEquals(
                "E0606", RuntimeDiagnosticFormat.classifyCode(new ThrownException("x")));
        Assertions.assertEquals(
                "E0601",
                RuntimeDiagnosticFormat.classifyCode(new ArithmeticException("/ by zero")));
        Assertions.assertEquals(
                "E0607", RuntimeDiagnosticFormat.classifyCode(new ArithmeticException("overflow")));
        Assertions.assertEquals(
                "E0602", RuntimeDiagnosticFormat.classifyCode(new NullPointerException("npe")));
        Assertions.assertEquals(
                "E0603",
                RuntimeDiagnosticFormat.classifyCode(new ArrayIndexOutOfBoundsException(5)));
        Assertions.assertEquals(
                "E0603",
                RuntimeDiagnosticFormat.classifyCode(new NegativeArraySizeException("-1")));
        Assertions.assertEquals(
                "E0604", RuntimeDiagnosticFormat.classifyCode(new ClassCastException("bad")));
        Assertions.assertEquals(
                "E0604", RuntimeDiagnosticFormat.classifyCode(new ArrayStoreException("bad")));
        Assertions.assertEquals(
                "E0607", RuntimeDiagnosticFormat.classifyCode(new IllegalArgumentException("bad")));
        Assertions.assertEquals(
                "E0608", RuntimeDiagnosticFormat.classifyCode(new IllegalStateException("host")));
        Assertions.assertEquals(
                "E0601",
                RuntimeDiagnosticFormat.classifyCode(new BabbleException("Division by zero")));
        Assertions.assertEquals(
                "E0605",
                RuntimeDiagnosticFormat.classifyCode(new BabbleException("Assertion failed")));
        Assertions.assertEquals(
                "E0609",
                RuntimeDiagnosticFormat.classifyCode(new BabbleException("Cannot import x")));
        Assertions.assertEquals(
                "E0105",
                RuntimeDiagnosticFormat.classifyCode(
                        new BabbleException("Name used before definition: x")));
        Assertions.assertEquals(
                "E0602",
                RuntimeDiagnosticFormat.classifyCode(new BabbleException("Not a scope: x")));
        Assertions.assertEquals(
                "E0604", RuntimeDiagnosticFormat.classifyCode(new BabbleException("Cannot cast")));
        Assertions.assertEquals(
                "E0603",
                RuntimeDiagnosticFormat.classifyCode(new BabbleException("Index out of bounds")));
        Assertions.assertEquals(
                "E0607",
                RuntimeDiagnosticFormat.classifyCode(
                        new BabbleException("Range step cannot be 0")));
        Assertions.assertEquals(
                "E0606", RuntimeDiagnosticFormat.classifyCode(new BabbleException("custom")));

        for (String code :
                List.of(
                        "E0601", "E0602", "E0603", "E0604", "E0605", "E0606", "E0607", "E0608",
                        "E0609", "E0610", "OTHER")) {
            Assertions.assertFalse(RuntimeDiagnosticFormat.classifyLabel(code).isEmpty());
        }
        Assertions.assertEquals("runtime error", RuntimeDiagnosticFormat.classifyLabel(null));

        Assertions.assertEquals(
                "Stack overflow", RuntimeDiagnosticFormat.extractMessage(new StackOverflowError()));
        Assertions.assertEquals(
                "boom", RuntimeDiagnosticFormat.extractMessage(new BabbleException("boom")));
        Assertions.assertEquals(
                "val", RuntimeDiagnosticFormat.extractMessage(new ThrownException("val")));

        Assertions.assertEquals(
                "Error: boom in a.ba at line number 4, column 7",
                RuntimeDiagnosticFormat.formatPlain("boom", p));
        Assertions.assertEquals(
                "Error: boom in a.ba at line number 4",
                RuntimeDiagnosticFormat.formatPlain("boom", l));
        Assertions.assertEquals("Error: boom", RuntimeDiagnosticFormat.formatPlain("boom", u));

        // formatRich with line-only span, null sourceText, out-of-range line, and JSON control
        // chars
        String noSrc =
                RuntimeDiagnosticFormat.formatRich(
                        "E0601", "div", l, "", null, List.of(), false, false);
        Assertions.assertTrue(noSrc.contains("--> a.ba:4"), noSrc);
        String lineOnlyWithSrc =
                RuntimeDiagnosticFormat.formatRich(
                        "E0601",
                        "div",
                        SourceSpan.lineOnly("a.ba", 1),
                        "lbl",
                        "  1 // 0",
                        List.of(),
                        true,
                        true);
        Assertions.assertTrue(lineOnlyWithSrc.contains("^^^^^^ lbl"), lineOnlyWithSrc);
        String jsonEsc = RuntimeDiagnosticFormat.jsonStr("a\"b\\c\b\f\n\r\t\u0007");
        Assertions.assertTrue(jsonEsc.contains("\\u0007") && jsonEsc.contains("\\b"), jsonEsc);
        Assertions.assertEquals("null", RuntimeDiagnosticFormat.jsonStr(null));

        // BabbleStackTrace helpers & demangling edge cases
        Assertions.assertTrue(BabbleStackTrace.isBabbleClass("babble.foo"));
        Assertions.assertFalse(BabbleStackTrace.isBabbleClass("babble.$Implicits"));
        Assertions.assertFalse(BabbleStackTrace.isBabbleClass(""));
        Assertions.assertFalse(BabbleStackTrace.isBabbleClass(null));
        Assertions.assertTrue(BabbleStackTrace.isFilteredFrame(null));
        Assertions.assertTrue(BabbleStackTrace.isFilteredFrame(""));
        Assertions.assertTrue(BabbleStackTrace.isFilteredFrame("babble.$Implicits"));
        Assertions.assertTrue(BabbleStackTrace.isFilteredFrame("org.babblelang.runtime.jvm.Types"));
        Assertions.assertTrue(BabbleStackTrace.isFilteredFrame("java.lang.invoke.MethodHandle"));
        Assertions.assertTrue(BabbleStackTrace.isHostBoundaryFrame("org.babblelang.Main"));
        Assertions.assertTrue(BabbleStackTrace.isHostBoundaryFrame("org.babblelang.engine.Foo"));
        Assertions.assertFalse(BabbleStackTrace.isHostBoundaryFrame(null));
        Assertions.assertFalse(BabbleStackTrace.isHostBoundaryFrame("java.util.ArrayList"));
        Assertions.assertEquals(
                BabbleStackTrace.Mode.BABBLE,
                BabbleStackTrace.Mode.parse(null, BabbleStackTrace.Mode.BABBLE));
        Assertions.assertEquals(BabbleStackTrace.Mode.BABBLE, BabbleStackTrace.resolveMode());

        Assertions.assertEquals(
                "Vec.init",
                BabbleStackTrace.demangleSymbol("babble.a$ba$C0$Vec", "<init>", "a.ba", 1));
        Assertions.assertEquals(
                "Vec.<init>",
                BabbleStackTrace.demangleSymbol("babble.a$ba$C0$Vec", "<clinit>", "a.ba", 1));
        Assertions.assertEquals(
                "Vec.dot",
                BabbleStackTrace.demangleSymbol("babble.a$ba$C0$Vec", "m$dot$spec", "a.ba", 1));
        Assertions.assertEquals(
                "Vec.add",
                BabbleStackTrace.demangleSymbol("babble.a$ba$C0$Vec", "bm$add$raw", "a.ba", 1));
        Assertions.assertEquals(
                "Vec.helper",
                BabbleStackTrace.demangleSymbol("babble.a$ba$C0$Vec", "helper$2", "a.ba", 1));
        Assertions.assertEquals(
                "Box.init",
                BabbleStackTrace.demangleSymbol("babble.a$ba", "cls$0$Box$1", "a.ba", 1));
        Assertions.assertEquals(
                "outer.<fn>",
                BabbleStackTrace.demangleSymbol("babble.a$ba", "outer$fn$1", "a.ba", 1));
        Assertions.assertEquals(
                "<fn>", BabbleStackTrace.demangleSymbol("babble.a$ba", "fn$0", "", 0));
        Assertions.assertEquals(
                "<fn at a.ba:5>",
                BabbleStackTrace.demangleSymbol("babble.a$ba", "fn$0", "a.ba", 5));

        Assertions.assertTrue(BabbleStackTrace.extractFrames(null, null, null).isEmpty());
        RuntimeException synthetic = new RuntimeException("synth");
        synthetic.setStackTrace(
                new StackTraceElement[] {
                    new StackTraceElement("java.lang.Math", "floorDiv", "Math.java", 10),
                    new StackTraceElement("java.util.ArrayList", "get", null, -1),
                    new StackTraceElement("babble.a$ba", "$call", "a.ba", 3),
                    new StackTraceElement("babble.a$ba", "run", null, 4),
                    new StackTraceElement("org.babblelang.Main", "main", "Main.java", 1)
                });
        List<BabbleFrame> synthFrames = BabbleStackTrace.extractFrames(synthetic, null, null);
        Assertions.assertEquals(2, synthFrames.size(), synthFrames.toString());
        Assertions.assertEquals(
                "babble.a$ba",
                BabbleStackTrace.extractInnermostSpan(synthetic, null, 0, null, null).sourceName());
        Assertions.assertEquals(
                SourceSpan.UNKNOWN,
                BabbleStackTrace.extractInnermostSpan(null, null, 0, null, null));
        Assertions.assertEquals(
                "fallback.ba",
                BabbleStackTrace.extractInnermostSpan(null, "fallback.ba", 0, null, null)
                        .sourceName());
        Assertions.assertEquals(
                7,
                BabbleStackTrace.extractInnermostSpan(null, "fallback.ba", 7, null, null).line());

        // BabbleFrame withoutInlined & RuntimeDiagnosticFormat CRLF / out-of-range line / null-span
        // JSON
        BabbleFrame inlF = new BabbleFrame("a.ba", "f", 3, true);
        BabbleFrame nonInl = inlF.withoutInlined();
        Assertions.assertFalse(nonInl.inlined());
        Assertions.assertSame(nonInl, nonInl.withoutInlined());
        Assertions.assertTrue(
                RuntimeDiagnosticFormat.formatRich(
                                "",
                                "msg",
                                new SourceSpan("a.ba", 2, 1, 2, 3),
                                null,
                                "line1\r\nline2\r\n",
                                null,
                                false,
                                true)
                        .contains("2 | line2"));
        Assertions.assertFalse(
                RuntimeDiagnosticFormat.formatRich(
                                "E0601",
                                "msg",
                                new SourceSpan("a.ba", 99, 1, 99, 1),
                                "",
                                "line1",
                                null,
                                false,
                                true)
                        .contains("99 |"));
        Assertions.assertTrue(
                RuntimeDiagnosticFormat.formatJson("E0601", "msg", SourceSpan.UNKNOWN, null, null)
                        .contains("\"primary\":null"));
        Assertions.assertEquals(
                "Babble error",
                RuntimeDiagnosticFormat.extractMessage(new BabbleException((String) null)));
        Assertions.assertEquals(
                "a.ba", new SourceSpan(1, 2, 1, 5).withSourceName("a.ba").sourceName());
        Assertions.assertEquals(3, new SourceSpan(1, 2, 1, 5, 0, 3).stopIndex());

        Assertions.assertTrue(
                BabbleStackTrace.formatRawJvmStack(new RuntimeException("raw"))
                        .contains("Raw JVM stack trace:"));
        Assertions.assertEquals("", BabbleStackTrace.formatRawJvmStack(null));
        Assertions.assertEquals("", BabbleStackTrace.formatFrames(List.of(), true));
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
