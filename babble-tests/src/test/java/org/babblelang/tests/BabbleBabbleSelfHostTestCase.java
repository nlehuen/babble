package org.babblelang.tests;

import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.script.Bindings;
import javax.script.ScriptContext;
import javax.script.ScriptEngine;
import javax.script.SimpleScriptContext;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.BabbleSession;
import org.babblelang.engine.FileModuleSource;
import org.babblelang.runtime.jvm.natives.java.JavaObject;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * Self-hosting proof points for {@code babblebabble} ({@code BIP035-I5}):
 *
 * <ul>
 *   <li><b>M2:</b> Running the unified ray tracer ({@code examples/raytracer/selftest.ba} and
 *       byte-identical PPM renders via {@code raytracer_ppm.ba}) under {@link
 *       BabbleScriptEngine.Mode#BABBLEBABBLE}.
 *   <li><b>M3:</b> Meta-circular Level-2 ("{@code babblebabblebabble}") execution — running {@code
 *       babblebabble} interpreted by {@code babblebabble} on a non-trivial guest program and
 *       verifying exact Level-0 == Level-1 == Level-2 parity.
 * </ul>
 */
public class BabbleBabbleSelfHostTestCase {
    private static BabbleScriptEngine newEngine(BabbleScriptEngine.Mode mode) {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, mode);
        return engine;
    }

    private static String runScriptFile(
            BabbleScriptEngine.Mode mode, Path scriptPath, List<String> scriptArgs)
            throws Exception {
        BabbleScriptEngine engine = newEngine(mode);
        ScriptContext ctx = new SimpleScriptContext();
        Bindings bindings = engine.createBindings();
        bindings.put("args", JavaObject.of(new ArrayList<>(scriptArgs)));
        ctx.setBindings(bindings, ScriptContext.ENGINE_SCOPE);
        StringWriter out = new StringWriter();
        ctx.setWriter(out);
        BabbleSession session = engine.newSession(ctx);
        String source = Files.readString(scriptPath);
        session.eval(source, scriptPath.toString());
        return out.toString();
    }

    private static void assumeRunInThisSurefireLeg() {
        boolean runHere =
                Boolean.getBoolean("babblebabble.fullParity")
                        || ("compile".equals(System.getProperty("babble.mode", "compile"))
                                && "1".equals(System.getProperty("babble.opt", "1")));
        Assumptions.assumeTrue(
                runHere, "Run once per test suite invocation (compile -O1 or -Pbabblebabble)");
    }

    @Test
    public void m2RaytracerSelftestAndByteIdenticalPpm() throws Exception {
        assumeRunInThisSurefireLeg();
        Path selftest = RepoPaths.resolve("examples/raytracer/selftest.ba");
        runScriptFile(BabbleScriptEngine.Mode.BABBLEBABBLE, selftest, List.of());

        Path ppmScript = RepoPaths.resolve("examples/raytracer/raytracer_ppm.ba");
        List<String> threeSpheresArgs = List.of("three-spheres", "32", "2", "8");
        String refThree =
                runScriptFile(BabbleScriptEngine.Mode.COMPILE, ppmScript, threeSpheresArgs);
        String bbThree =
                runScriptFile(BabbleScriptEngine.Mode.BABBLEBABBLE, ppmScript, threeSpheresArgs);
        Assertions.assertTrue(refThree.startsWith("P3\n32 "), "Expected P3 PPM header");
        Assertions.assertEquals(refThree, bbThree, "three-spheres PPM must be byte-identical");

        List<String> coverArgs = List.of("cover", "24", "2", "8", "3");
        String refCover = runScriptFile(BabbleScriptEngine.Mode.COMPILE, ppmScript, coverArgs);
        String bbCover = runScriptFile(BabbleScriptEngine.Mode.BABBLEBABBLE, ppmScript, coverArgs);
        Assertions.assertTrue(refCover.startsWith("P3\n24 "), "Expected P3 PPM header");
        Assertions.assertEquals(refCover, bbCover, "cover PPM must be byte-identical");
    }

    @Test
    public void m3MetaCircularLevel2BabbleBabbleBabble() throws Exception {
        assumeRunInThisSurefireLeg();
        String guestProgram =
                """
                def text = import("std/text")
                def Shape = interface (
                    def area: fn (): int
                    def label = fn (): string -> ("shape:" + this.area())
                )
                def Rect = record (w: int, h: int) implements Shape (
                    def area = fn (): int -> (this.w * this.h)
                    def label = fn (): string -> ("[" + super.label() + "]")
                )
                def sumTail = fn (n: int, acc: int): int -> (
                    if n == 0 then (acc) else (recurse(n - 1, acc + n))
                )
                def classify = fn (v: any): string -> (
                    match v
                        case in 1..5 then ("small")
                        case is Rect(def w, def h) if w == h then ("sq:" + w)
                        case is Rect(def w, def h) then ("rect:" + w + "x" + h)
                        else ("other")
                )
                var caught = ""
                try (
                    throw exception("boom")
                ) catch e: exception then (
                    caught = e.getMessage()!
                )
                def bits = ((240 & 60) | 5) ^ 1
                def shifted = (bits << 2) >> 1
                def sb = text.StringBuilder()
                sb.append(Rect(3, 4).label())
                sb.append("|sum=")
                sb.append(string(sumTail(20, 0)))
                sb.append("|m=")
                sb.append(classify(3))
                sb.append(",")
                sb.append(classify(Rect(5, 5)))
                sb.append(",")
                sb.append(classify(Rect(2, 6)))
                sb.append("|err=")
                sb.append(caught)
                sb.append("|bits=")
                sb.append(string(shifted))
                def lit = literally (10 + 20)
                def fin = forever (lit + 12)
                sb.append("|lit=")
                sb.append(string(fin))
                println(sb.toString())
                """;

        // Level 0: Reference Java interpreter
        String level0 = evalStdout(BabbleScriptEngine.Mode.INTERPRET, guestProgram, null);
        // Level 1: babblebabble compiled to JVM bytecode
        String level1 = evalStdout(BabbleScriptEngine.Mode.BABBLEBABBLE, guestProgram, null);
        Assertions.assertEquals(level0, level1, "Level-0 vs Level-1 mismatch");

        // Level 2: babblebabble interpreted by babblebabble ("babblebabblebabble")!
        String textSrc =
                Files.readString(
                        RepoPaths.resolve(
                                "babble-core/src/main/resources/org/babblelang/std/text.ba"));
        String atomsSrc =
                Files.readString(
                        RepoPaths.resolve(
                                "babble-core/src/main/resources/org/babblelang/std/atoms.ba"));
        String level2DriverWithStd =
                "def bb = import(\"api.ba\")\n"
                        + "def loader = bb.newMapModuleLoader()\n"
                        + "loader.put(\"std/atoms\", "
                        + quoteBabbleString(atomsSrc)
                        + ")\n"
                        + "loader.put(\"std/text\", "
                        + quoteBabbleString(textSrc)
                        + ")\n"
                        + "def sink = bb.newBufferSink()\n"
                        + "def res = bb.runWith("
                        + quoteBabbleString(guestProgram)
                        + ", loader, sink, list(), \"<level2>\")\n"
                        + "if not res.ok then (throw exception(\"Level-2 error: \" + res.error))\n"
                        + "print(sink.contents())\n";

        // Run Level-2 meta-circular evaluation with an explicit 8 MB stack so JUnit
        // ForkJoinPool worker thread stack limits cannot cause spurious StackOverflowError.
        String[] level2Holder = new String[1];
        Throwable[] errHolder = new Throwable[1];
        Thread t =
                new Thread(
                        null,
                        () -> {
                            try {
                                level2Holder[0] =
                                        evalStdout(
                                                BabbleScriptEngine.Mode.BABBLEBABBLE,
                                                level2DriverWithStd,
                                                RepoPaths.resolve(
                                                        "babble-tests/src/main/babble/babblebabble"));
                            } catch (Throwable ex) {
                                errHolder[0] = ex;
                            }
                        },
                        "babblebabble-level2",
                        8L * 1024L * 1024L);
        t.start();
        t.join();
        if (errHolder[0] != null) {
            if (errHolder[0] instanceof Exception ex) {
                throw ex;
            }
            if (errHolder[0] instanceof Error err) {
                throw err;
            }
            throw new RuntimeException(errHolder[0]);
        }
        String level2 = level2Holder[0];
        Assertions.assertEquals(
                level0, level2, "Level-0 vs Level-2 (babblebabblebabble) mismatch!");
        Assertions.assertEquals(
                "[shape:12]|sum=210|m=small,sq:5,rect:2x6|err=boom|bits=104|lit=42\n", level2);
    }

    private static String evalStdout(BabbleScriptEngine.Mode mode, String source, Path moduleRoot)
            throws Exception {
        BabbleScriptEngine engine = newEngine(mode);
        if (moduleRoot != null) {
            engine.put(BabbleScriptEngine.MODULE_SOURCE, FileModuleSource.rooted(moduleRoot));
        }
        ScriptContext ctx = new SimpleScriptContext();
        ctx.setBindings(engine.createBindings(), ScriptContext.ENGINE_SCOPE);
        StringWriter out = new StringWriter();
        ctx.setWriter(out);
        if (moduleRoot != null) {
            ctx.setAttribute(ScriptEngine.FILENAME, "driver.ba", ScriptContext.ENGINE_SCOPE);
        }
        engine.eval(source, ctx);
        return out.toString();
    }

    private static String quoteBabbleString(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 16);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '"' -> sb.append("\\\"");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> sb.append(c);
            }
        }
        sb.append('"');
        return sb.toString();
    }
}
