package org.babblelang.babblebabble;

import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import javax.script.ScriptContext;
import javax.script.ScriptException;
import javax.script.SimpleScriptContext;
import org.babblelang.batest.BatestFile;
import org.babblelang.batest.BatestParser;
import org.babblelang.batest.BatestRunner;
import org.babblelang.crib.CribMode;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.BabbleSession;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * End-to-end tests for {@link BabbleScriptEngine.Mode#BABBLEBABBLE}, {@link BabbleBabbleHost},
 * portable {@code std/...} execution, and differential parity against the reference Java {@link
 * BabbleScriptEngine.Mode#INTERPRET} on portable {@code .batest.md} suites ({@code BIP035-I4}).
 */
public class BabbleBabbleParityTestCase {
    private static final Path BATEST_ROOT =
            BabbleBabblePaths.resolve("babble-tests/src/test/batest");

    private static final Set<String> NON_PORTABLE_DIRS =
            Set.of(
                    "interop",
                    "axioms",
                    "wasm",
                    "compiler",
                    "diagnostics",
                    "soundness",
                    "effects",
                    "java",
                    "caches",
                    "jailbreaks");

    /**
     * Cases whose assertions specifically depend on static-type-driven dispatch, unannotated static
     * type-inference widening, or a run-time error worded from a static type (an array's element
     * type, the operand type of {@code !}) rather than runtime values (tracked under {@code
     * BIP035-D11} / optional {@code BIP035-P6} self-hosted static type checker).
     */
    private static final Set<String> STATIC_TYPE_ONLY_CASES =
            Set.of(
                    "functions/overload_sets.batest.md:Static dispatch picks by the expression's static type (Shape), not the runtime class (Circle)",
                    "functions/overload_sets.batest.md:Generic alternative T accepts the whole union statically without splitting",
                    "types/inference_and_widening.batest.md:Int to double widening on if and early return joins",
                    "types/inference_and_widening.batest.md:Reassignment widening from null to int? and double?",
                    "types/arrays.batest.md:Error: java.lang.ArrayStoreException: Square",
                    "types/arrays.batest.md:Error: java.lang.ArrayStoreException: array of Square",
                    "types/non_null_assertion.batest.md:Error: Type error: expected string, got null");

    private static BabbleScriptEngine newBbEngine() {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, BabbleScriptEngine.Mode.BABBLEBABBLE);
        return engine;
    }

    private static String evalStdout(BabbleScriptEngine engine, String code)
            throws ScriptException {
        ScriptContext ctx = new SimpleScriptContext();
        ctx.setBindings(engine.createBindings(), ScriptContext.ENGINE_SCOPE);
        StringWriter out = new StringWriter();
        ctx.setWriter(out);
        engine.eval(code, ctx);
        return out.toString();
    }

    @Test
    public void engineModeSessionClassifyAndCribMode() throws Exception {
        Assertions.assertEquals(CribMode.BABBLEBABBLE, CribMode.parseOne("babblebabble"));
        Assertions.assertEquals(CribMode.BABBLEBABBLE, CribMode.parseOne("bb"));
        Assertions.assertEquals(BabbleSession.Input.EMPTY, BabbleBabbleHost.classify("  ;; hi\n"));
        Assertions.assertEquals(
                BabbleSession.Input.INCOMPLETE,
                BabbleBabbleHost.classify("def f = fn (x: int) -> ("));
        Assertions.assertEquals(BabbleSession.Input.COMPLETE, BabbleBabbleHost.classify("1 + 2"));

        BabbleScriptEngine engine = newBbEngine();
        Assertions.assertEquals(42, engine.eval("6 * 7"));
        Assertions.assertEquals("hi\n", evalStdout(engine, "println(\"hi\")"));

        // Persistent BabbleSession under Mode.BABBLEBABBLE
        ScriptContext ctx = new SimpleScriptContext();
        ctx.setBindings(engine.createBindings(), ScriptContext.ENGINE_SCOPE);
        StringWriter out = new StringWriter();
        ctx.setWriter(out);
        BabbleSession sess = engine.newSession(ctx);
        sess.eval("var x = 10");
        sess.eval("def add = fn (n: int): int -> (x + n)");
        Assertions.assertEquals(15, sess.eval("add(5)"));
        sess.eval("x = 20");
        Assertions.assertEquals(25, sess.eval("add(5)"));
        sess.eval("println(add(1))");
        Assertions.assertEquals("21\n", out.toString());

        // Host static check option (BIP035-D3)
        BabbleScriptEngine checked = newBbEngine();
        checked.put(BabbleBabbleHost.HOST_CHECK_PROP, true);
        Assertions.assertEquals(3, checked.eval("1 + 2"));
        Assertions.assertThrows(ScriptException.class, () -> checked.eval("def x: int = \"bad\""));
    }

    @Test
    public void portableStdlibModulesWorkUnderBabbleBabble() throws Exception {
        BabbleScriptEngine engine = newBbEngine();
        String code =
                """
                def m = import("std/math")
                def t = import("std/text")
                def f = import("std/func")
                def sb = t.StringBuilder()
                sb.append("sin0=")
                sb.append(string(m.round(m.sin(0.0))))
                sb.append(",sqrt=")
                sb.append(string(m.round(m.sqrt(81.0))))
                sb.append(",hex=")
                sb.append(string(t.isAsciiHexDigit('f')))
                def dbl = fn (x: int): int -> (x * 2)
                def inc = fn (x: int): int -> (x + 1)
                def comp = f.compose(dbl, inc)
                sb.append(",comp=")
                sb.append(string(comp(5)))
                println(sb.toString())
                """;
        Assertions.assertEquals("sin0=0,sqrt=9,hex=true,comp=11\n", evalStdout(engine, code));
    }

    @Test
    public void portableBatestCoreSuitesParity() throws Exception {
        // Test core pure-Babble .batest.md files across syntax, expressions, control, functions,
        // objects, collections, modules, stdlib.
        String rawFilter = System.getProperty("babblebabble.filter", "");
        String filter = rawFilter;
        List<Path> files = new ArrayList<>();
        try (var stream = Files.walk(BATEST_ROOT)) {
            stream.filter(p -> p.toString().endsWith(".batest.md"))
                    .sorted()
                    .forEach(p -> {
                        String rel = BATEST_ROOT.relativize(p).toString();
                        String top = rel.contains("/") ? rel.substring(0, rel.indexOf('/')) : "";
                        if (!NON_PORTABLE_DIRS.contains(top)
                                && (filter.isEmpty() || rel.contains(filter))) {
                            files.add(p);
                        }
                    });
        }

        int checked = 0;
        int skipped = 0;
        List<String> failures = new ArrayList<>();
        for (Path p : files) {
            String rel = BATEST_ROOT.relativize(p).toString();
            BatestFile bf = BatestParser.parse(p, rel);
            if ("functions/tail_calls.batest.md".equals(rel)
                    && bf.preamble().contains("def deep = 1000000")) {
                // 5,000 self-tail-calls still far exceeds babblebabble's host call stack (~500
                // frames) without TCO, while keeping the parity suite under ~30s total.
                bf =
                        new BatestFile(
                                bf.relativePath(),
                                bf.format(),
                                bf.preamble().replace("def deep = 1000000", "def deep = 5000"),
                                bf.modules(),
                                bf.cases());
            }
            for (BatestFile.BatestCase c : bf.cases()) {
                if (!isPortableCase(rel, bf, c)) {
                    skipped++;
                    continue;
                }
                BatestRunner.CaseOutcome ref =
                        BatestRunner.run(bf, c, BabbleScriptEngine.Mode.INTERPRET);
                // An error case is compared only when Java fails at run time: a type error comes
                // from the static checker, which babblebabble does not have, and carries no
                // Babble stack frames.
                boolean runtimeError =
                        c.expectedError() != null
                                && ref.kind() == BatestRunner.Kind.USER_ERROR
                                && c.expectedError().matches(ref.error())
                                && !ref.frames().isEmpty();
                if (c.expectedError() != null
                        ? !runtimeError
                        : ref.kind() != BatestRunner.Kind.OK) {
                    skipped++;
                    continue;
                }
                checked++;
                long t0 = System.nanoTime();
                BatestRunner.CaseOutcome bb =
                        BatestRunner.run(bf, c, BabbleScriptEngine.Mode.BABBLEBABBLE);
                long ms = (System.nanoTime() - t0) / 1_000_000L;
                if (ms > 500) {
                    System.err.println(
                            "[SLOW " + ms + "ms] " + rel + ":" + c.line() + " (" + c.name() + ")");
                }
                boolean bbMatches =
                        runtimeError
                                ? bb.kind() == BatestRunner.Kind.USER_ERROR
                                        && c.expectedError().matches(bb.error())
                                : bb.kind() == BatestRunner.Kind.OK;
                if (!bbMatches || !ref.stdout().equals(bb.stdout())) {
                    failures.add(
                            rel
                                    + ":"
                                    + c.line()
                                    + " ("
                                    + c.name()
                                    + ") | ref="
                                    + ref.stdout().replace("\n", "\\n")
                                    + " | bb="
                                    + (bb.kind() == BatestRunner.Kind.OK
                                            ? bb.stdout().replace("\n", "\\n")
                                            : bb.kind() + ":" + bb.error()));
                }
            }
        }
        System.out.println(
                "BabbleBabble portable .batest.md parity: checked="
                        + checked
                        + ", skipped="
                        + skipped
                        + ", failures="
                        + failures.size());
        if (filter.isEmpty()) {
            Assertions.assertTrue(
                    checked > 500, "Expected >500 portable cases checked, got " + checked);
        }
        Assertions.assertEquals(
                List.of(),
                failures,
                "BabbleBabble vs Java Interpreter divergences ("
                        + failures.size()
                        + " of "
                        + checked
                        + "):\n"
                        + String.join("\n", failures.subList(0, Math.min(40, failures.size()))));
    }

    private static boolean isPortableCase(String rel, BatestFile bf, BatestFile.BatestCase c) {
        if (!c.irExpectations().isEmpty()
                || !c.jvmOnly().isEmpty()
                || STATIC_TYPE_ONLY_CASES.contains(rel + ":" + c.name())) {
            return false;
        }
        String combined = bf.preamble() + "\n" + c.code() + "\n" + String.join("\n", c.inputs());
        for (String modSrc : bf.modules().values()) {
            combined = combined + "\n" + modSrc;
        }
        for (String modSrc : c.caseModules().values()) {
            combined = combined + "\n" + modSrc;
        }
        if (combined.contains("java.")
                || combined.contains("javax.")
                || combined.contains("org.babblelang.")
                || combined.contains("axiom wasm.")
                || combined.contains("import(\"std/fs\")")
                || combined.contains("import(\"std/io\")")
                || combined.contains("import(\"std/env\")")
                || combined.contains("import(\"std/time\")")
                || combined.contains("import(\"std/process\")")
                || combined.contains("import(\"std/net\")")
                || combined.contains("import(\"std/path\")")) {
            return false;
        }
        return true;
    }
}
