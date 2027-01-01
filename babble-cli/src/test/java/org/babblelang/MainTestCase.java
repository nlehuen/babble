package org.babblelang;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

/**
 * The command line (BIP004): a script given as an argument runs, without the interactive mode
 * unless {@code -keep-alive} asks for it.
 */
public class MainTestCase {
    @TempDir Path directory;

    private record Run(int status, List<String> out, List<String> err) {}

    private static List<String> lines(StringWriter writer) {
        return writer.toString().isEmpty() ? List.of() : List.of(writer.toString().split("\\R"));
    }

    /** Runs the command line, with {@code input} as what is typed, and no console. */
    private static Run run(String input, String... args) throws Exception {
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        int status =
                Main.run(
                        args,
                        new BufferedReader(new StringReader(input)),
                        new PrintWriter(out),
                        new PrintWriter(err),
                        false);
        return new Run(status, lines(out), lines(err));
    }

    private String script(String name, String source) throws Exception {
        Path path = directory.resolve(name);
        Files.writeString(path, source);
        return path.toString();
    }

    @Test
    public void testAScriptRunsWithoutTheInteractiveMode() throws Exception {
        String hello =
                script(
                        "hello.ba",
                        "# greets\ndef greet = fn (name: string): string -> ( \"Hello, \" + name )\nprintln(greet(\"world\"))\n42\n");
        // What is typed is not read, and the script's value is not shown.
        Run run = run("1 + 1\n", hello);
        Assertions.assertEquals(new Run(0, List.of("Hello, world"), List.of()), run);
    }

    @Test
    public void testAScriptGetsItsArguments() throws Exception {
        String echo =
                script(
                        "echo.ba",
                        "var i = 0\nwhile i < args.size() do ( println(i, \" \", args.get(i)); i = i + 1 )\nprintln(args.size())");
        Assertions.assertEquals(
                List.of("0 a", "1 -keep-alive", "2 b c", "3"),
                run("", echo, "a", "-keep-alive", "b c").out());
        Assertions.assertEquals(List.of("0"), run("", echo).out());
        // A script can define the name for itself.
        Assertions.assertEquals(
                List.of("mine"),
                run("", script("own.ba", "def args = \"mine\"; println(args)"), "a").out());
    }

    @Test
    public void testKeepAliveContinuesInTheInteractiveMode() throws Exception {
        String definitions =
                script(
                        "definitions.ba",
                        "def twice = fn (n: int): int -> ( n * 2 )\nprintln(\"loaded\")");
        Run run = run("twice(21)\nargs.get(0)\n", "-keep-alive", definitions, "x");
        Assertions.assertEquals(new Run(0, List.of("loaded", "42", "\"x\""), List.of()), run);
        Assertions.assertEquals(
                List.of("loaded", "4"), run("twice(2)\n", "--keep-alive", definitions).out());
    }

    /**
     * A script that no interactive mode follows can move its defs; with {@code -keep-alive}, the
     * inputs that follow can still name them, so it cannot (BIP032 round 30).
     */
    @Test
    public void testOnlyAKeptAliveScriptCannotMoveItsDefs() throws Exception {
        String moving =
                script(
                        "moving.ba",
                        "def Box = class (var n: int)\ndef b = Box(1)\ndef f = freeze(b)\nprintln(f.n)\n");
        Assertions.assertEquals(new Run(0, List.of("1"), List.of()), run("", moving));
        Run kept = run("", "-keep-alive", moving);
        Assertions.assertTrue(
                String.join("\n", kept.out())
                        .contains("a REPL definition stays visible to later inputs"),
                kept::toString);
    }

    /** After a script, the interactive mode's :type and :load see what it defined (BIP004 §9). */
    @Test
    public void testKeepAliveWithTypeAndLoad() throws Exception {
        String definitions = script("definitions.ba", "def twice = fn (n: int): int -> ( n * 2 )");
        String more =
                script(
                        "more.ba",
                        "def quad = fn (n: int): int -> ( twice(twice(n)) )\nprintln(\"more\")");
        Run run =
                run(
                        ":type twice\n:load " + more + "\n:type quad(1)\nquad(3)\n",
                        "-keep-alive",
                        definitions);
        Assertions.assertEquals(
                new Run(0, List.of("fn (n: int): int", "more", "int", "12"), List.of()), run);
    }

    @Test
    public void testAFailingScript() throws Exception {
        String failing =
                script(
                        "failing.ba",
                        "def a = 1\nprintln(\"before\")\nif a > 0 then (throw exception(\"boom\"))\nprintln(\"after\")");
        Run run = run("", failing);
        Assertions.assertEquals(Main.FAILED, run.status());
        Assertions.assertEquals(List.of("before"), run.out());
        String failingErr = String.join("\n", run.err());
        Assertions.assertTrue(failingErr.contains("error[E0606]: boom"), failingErr);
        Assertions.assertTrue(failingErr.contains("--> " + failing + ":3"), failingErr);
        // Plain format preserves legacy single-line output.
        Assertions.assertEquals(
                new Run(
                        Main.FAILED,
                        List.of("before"),
                        List.of("Error: boom in " + failing + " at line number 3")),
                run("", "--error-format=plain", failing));
        // With -keep-alive, the interactive mode starts all the same, with what the script defined
        // until then.
        Run keepAliveRun = run("a\n", "-keep-alive", failing);
        Assertions.assertEquals(0, keepAliveRun.status());
        Assertions.assertEquals(List.of(), keepAliveRun.err());
        Assertions.assertEquals("before", keepAliveRun.out().get(0));
        Assertions.assertTrue(
                String.join("\n", keepAliveRun.out()).contains("error[E0606]: boom"),
                keepAliveRun.out().toString());
        Assertions.assertEquals("1", keepAliveRun.out().get(keepAliveRun.out().size() - 1));

        String undeclared =
                script(
                        "undeclared.ba",
                        "def a = 1\nprintln(\"before\")\nnosuch\nprintln(\"after\")");
        Run undRun = run("", undeclared);
        Assertions.assertEquals(Main.FAILED, undRun.status());
        Assertions.assertEquals(List.of(), undRun.out());
        String undErr = String.join("\n", undRun.err());
        Assertions.assertTrue(undErr.contains("error[E0101]: No such name: nosuch"), undErr);
        Assertions.assertTrue(undErr.contains("--> " + undeclared + ":3:1"), undErr);

        String syntax = script("syntax.ba", "def a = 1\ndef = 2");
        Run synRun = run("", syntax);
        Assertions.assertEquals(Main.FAILED, synRun.status());
        String synErr = String.join("\n", synRun.err());
        Assertions.assertTrue(
                synErr.contains("error[E0010]: Syntax error: unexpected '='"), synErr);
        Assertions.assertTrue(synErr.contains("--> " + syntax + ":2:5"), synErr);

        String overflow =
                script("overflow.ba", "def r = fn (n: int): int -> ( 1 + recurse(n + 1) )\nr(1)");
        Run ovfRun = run("", overflow);
        Assertions.assertEquals(Main.FAILED, ovfRun.status());
        String ovfErr = String.join("\n", ovfRun.err());
        Assertions.assertTrue(ovfErr.contains("error[E0610]: Stack overflow"), ovfErr);
    }

    @Test
    public void testEmptyScripts() throws Exception {
        Assertions.assertEquals(new Run(0, List.of(), List.of()), run("", script("empty.ba", "")));
        Assertions.assertEquals(
                new Run(0, List.of(), List.of()),
                run("", script("comments.ba", "# nothing here\n\n")));
    }

    @Test
    public void testTheTypeCheckerAppliesToScripts() throws Exception {
        String typed = script("typed.ba", "def x: int = \"s\"\nprintln(\"ran\")");
        Run rich = run("", typed);
        Assertions.assertEquals(Main.FAILED, rich.status());
        Assertions.assertEquals(List.of(), rich.out());
        String richErr = String.join("\n", rich.err());
        Assertions.assertTrue(
                richErr.contains("error[E0201]: Type error: expected int, got string"), richErr);
        Assertions.assertTrue(richErr.contains("--> " + typed + ":1:14"), richErr);
        Assertions.assertTrue(richErr.contains("def x: int = \"s\""), richErr);

        Run json = run("", "--error-format=json", typed);
        Assertions.assertEquals(Main.FAILED, json.status());
        String jsonOut = String.join("\n", json.err());
        Assertions.assertTrue(jsonOut.contains("\"code\":\"E0201\""), jsonOut);
        Assertions.assertTrue(jsonOut.contains("\"severity\":\"error\""), jsonOut);

        Run explain = run("", "--explain", "E0201");
        Assertions.assertEquals(0, explain.status());
        Assertions.assertTrue(
                String.join("\n", explain.out()).contains("E0201"), explain.out().toString());
        Assertions.assertEquals(Main.USAGE_ERROR, run("", "--explain", "E9999").status());
    }

    @Test
    public void testWithoutAScriptTheInteractiveModeStarts() throws Exception {
        Assertions.assertEquals(new Run(0, List.of("2", "[]"), List.of()), run("1 + 1\nargs\n"));
        Assertions.assertEquals(new Run(0, List.of("2"), List.of()), run("1 + 1\n", "-keep-alive"));
    }

    @Test
    public void testCommandLineErrors() throws Exception {
        Run missing = run("", directory.resolve("missing.ba").toString());
        Assertions.assertEquals(
                new Run(
                        Main.USAGE_ERROR,
                        List.of(),
                        List.of(
                                "Cannot read "
                                        + directory.resolve("missing.ba")
                                        + ": no such file")),
                missing);

        Run unknown = run("1\n", "-nope", "x.ba");
        Assertions.assertEquals(Main.USAGE_ERROR, unknown.status());
        Assertions.assertEquals(List.of(), unknown.out());
        List<String> expected = new ArrayList<>(List.of("Unknown option: -nope"));
        expected.addAll(List.of(Main.USAGE.split("\\R")));
        Assertions.assertEquals(expected, unknown.err());

        Run help = run("1\n", "-help");
        Assertions.assertEquals(new Run(0, List.of(Main.USAGE.split("\\R")), List.of()), help);
    }

    @Test
    public void testCompile() throws Exception {
        script(
                "main.ba",
                "def lib = import(\"lib.ba\")\nprintln(lib.greeting, \" \", args.size())");
        script("lib.ba", "export def greeting = \"hello\"");
        Run run = run("", "-compile", directory.resolve("main.ba").toString());
        Path jar = directory.resolve("main.jar");
        Assertions.assertEquals(
                new Run(0, List.of("Wrote " + jar + ": 2 modules"), List.of()), run);
        Assertions.assertTrue(Files.isRegularFile(jar));

        Path other = directory.resolve("other.jar");
        run =
                run(
                        "",
                        "-compile",
                        directory.resolve("main.ba").toString(),
                        "-o",
                        other.toString(),
                        "-root",
                        directory.toString());
        Assertions.assertEquals(
                new Run(0, List.of("Wrote " + other + ": 2 modules"), List.of()), run);
        Assertions.assertArrayEquals(Files.readAllBytes(jar), Files.readAllBytes(other));

        String failing = script("failing.ba", "import(\"nowhere.ba\")");
        run = run("", "-compile", failing);
        Assertions.assertEquals(Main.FAILED, run.status());
        Assertions.assertTrue(
                run.err().get(0).contains("Cannot import nowhere.ba: no such file"),
                run.err().toString());

        Assertions.assertEquals(Main.USAGE_ERROR, run("", "-compile").status());
        Assertions.assertEquals(
                Main.USAGE_ERROR,
                run("", "-compile", directory.resolve("missing.ba").toString()).status());
        Assertions.assertEquals(Main.USAGE_ERROR, run("", "-compile", failing, "-x").status());
    }

    @Test
    public void testOptimizationLevelFlags() throws Exception {
        String s = script("opt.ba", "println(1 + 2 * 3)");
        Assertions.assertEquals(new Run(0, List.of("7"), List.of()), run("", "-O0", s));
        Assertions.assertEquals(new Run(0, List.of("7"), List.of()), run("", "-O1", s));
        Assertions.assertEquals(new Run(0, List.of("7"), List.of()), run("", "-O2", s));
        Assertions.assertEquals(Main.USAGE_ERROR, run("", "-O3", s).status());

        Path jar0 = directory.resolve("opt0.jar");
        Path jar1 = directory.resolve("opt1.jar");
        Assertions.assertEquals(0, run("", "-compile", s, "-O0", "-o", jar0.toString()).status());
        Assertions.assertEquals(0, run("", "-compile", s, "-O1", "-o", jar1.toString()).status());
        Assertions.assertEquals(
                Main.USAGE_ERROR, run("", "-compile", s, "-O3", "-o", jar0.toString()).status());
    }

    @Test
    public void testAxiomsDumpCommand() throws Exception {
        Run cls = run("", "-axioms", "java.lang.Math");
        Assertions.assertEquals(0, cls.status(), cls.err().toString());
        String joined = String.join("\n", cls.out());
        Assertions.assertTrue(joined.contains("axiom java.lang.Math: class"), joined);
        Assertions.assertTrue(joined.contains("def abs:"), joined);

        Run pkg = run("", "-axioms", "java.util.function");
        Assertions.assertEquals(0, pkg.status(), pkg.err().toString());
        String pkgOut = String.join("\n", pkg.out());
        Assertions.assertTrue(
                pkgOut.contains("axiom java.util.function.Function of (T, R): class notnull ("),
                pkgOut);
        Assertions.assertFalse(pkgOut.contains("nullmarked"), pkgOut);

        Run sw = run("", "-axioms", "java.io.StringWriter");
        Assertions.assertEquals(0, sw.status(), sw.err().toString());
        String swOut = String.join("\n", sw.out());
        Assertions.assertTrue(
                swOut.contains("def getBuffer: fn nothrow view (): java.lang.StringBuffer!"),
                swOut);

        Run st = run("", "-axioms", "java.util.StringTokenizer");
        Assertions.assertEquals(0, st.status(), st.err().toString());
        String stOut = String.join("\n", st.out());
        Assertions.assertTrue(stOut.contains("# curated nullness, inferred effects"), stOut);
        Assertions.assertTrue(
                stOut.contains("(only on an object built in the same function): "), stOut);

        Assertions.assertEquals(Main.USAGE_ERROR, run("", "-axioms").status());
        Assertions.assertEquals(
                Main.USAGE_ERROR, run("", "-axioms", "no.such.ClassOrPackage").status());
    }

    @Test
    public void testCompileWasmTargetsAndWasmOpt() throws Exception {
        String hello = script("wasm_hello.ba", "println(\"hello wasm\")");
        Path outJs = directory.resolve("hello_js.wasm");
        Run rJs = run("", "-compile", hello, "-target", "wasm-js", "-o", outJs.toString());
        Assertions.assertEquals(
                new Run(0, List.of("Wrote " + outJs + ": 1 module"), List.of()), rJs);
        Assertions.assertTrue(Files.isRegularFile(outJs));
        Assertions.assertTrue(Files.isRegularFile(directory.resolve("hello_js.mjs")));

        String pure = script("wasm_pure.ba", "def x = 1 + 2\nx * 14");
        Path outBare = directory.resolve("hello_bare.wasm");
        Run rBare = run("", "-compile", pure, "-target", "wasm-bare", "-o", outBare.toString());
        Assertions.assertEquals(
                new Run(0, List.of("Wrote " + outBare + ": 1 module"), List.of()), rBare);
        Assertions.assertTrue(Files.isRegularFile(outBare));
        Assertions.assertFalse(Files.exists(directory.resolve("hello_bare.mjs")));

        // wasm-bare rejects host I/O (println) with exit 1
        Run bareReject =
                run(
                        "",
                        "-compile",
                        hello,
                        "-target",
                        "wasm-bare",
                        "-o",
                        directory.resolve("bad_bare.wasm").toString());
        Assertions.assertEquals(Main.FAILED, bareReject.status());
        Assertions.assertTrue(
                bareReject.err().get(0).contains("wasm-bare"), bareReject.err().toString());

        Run badTarget = run("", "-compile", hello, "-target", "wasm-unknown");
        Assertions.assertEquals(Main.USAGE_ERROR, badTarget.status());
        Assertions.assertTrue(
                badTarget.err().get(0).contains("Unknown compilation target"),
                badTarget.err().toString());

        // -wasm-opt either succeeds (if Binaryen wasm-opt is installed) or fails gracefully with
        // exit 1
        Path outOpt = directory.resolve("hello_opt.wasm");
        Run rOpt =
                run(
                        "",
                        "-compile",
                        hello,
                        "-target",
                        "wasm-js",
                        "-wasm-opt",
                        "-o",
                        outOpt.toString());
        if (rOpt.status() != 0) {
            Assertions.assertEquals(Main.FAILED, rOpt.status());
            Assertions.assertFalse(rOpt.err().isEmpty());
            Assertions.assertTrue(rOpt.err().get(0).contains("wasm-opt"), rOpt.err().toString());
        } else {
            Assertions.assertTrue(Files.isRegularFile(outOpt));
        }
    }

    @Test
    public void testDenyWarningsFlag() throws Exception {
        String warnScript = script("warn_demo.ba", "def x: int = 42\nprintln(x as int)");
        Run allowed = run("", warnScript);
        Assertions.assertEquals(0, allowed.status(), allowed.err().toString());
        Assertions.assertEquals(List.of("42"), allowed.out());
        Assertions.assertTrue(
                String.join("\n", allowed.err()).contains("W0004"), allowed.err().toString());

        Run denied = run("", "--deny-warnings", warnScript);
        Assertions.assertEquals(Main.FAILED, denied.status());
        Assertions.assertTrue(denied.out().isEmpty(), denied.out().toString());
        Assertions.assertTrue(
                String.join("\n", denied.err()).contains("W0004"), denied.err().toString());

        Path outJar = directory.resolve("warn_demo.jar");
        Run compileDenied = run("", "-compile", "--Werror", warnScript, "-o", outJar.toString());
        Assertions.assertEquals(Main.FAILED, compileDenied.status());
        Assertions.assertFalse(Files.exists(outJar));
    }

    @Test
    public void testEffectsCommand() throws Exception {
        String fxScript =
                script(
                        "effects_demo.ba",
                        """
                        def safe = fn (n: int): int -> (if n != 0 then (100 // n) else (0))
                        def risky = fn (n: int): int -> (100 // n)
                        def refined = fn (x: int): int -> (try (100 // x) catch (0))
                        println("RAN")
                        """);
        Run o0 = run("", "-effects", "-O0", fxScript);
        Assertions.assertEquals(0, o0.status(), o0.err().toString());
        String o0Out = String.join("\n", o0.out());
        Assertions.assertFalse(o0Out.contains("RAN"), o0Out);
        Assertions.assertTrue(o0Out.contains("safe ("), o0Out);
        Assertions.assertTrue(o0Out.contains("fe=["), o0Out);
        Assertions.assertTrue(o0Out.contains("opt=["), o0Out);
        Assertions.assertTrue(o0Out.contains("throws:"), o0Out);

        Run o2 = run("", "-effects", "-O2", fxScript);
        Assertions.assertEquals(0, o2.status(), o2.err().toString());
        String o2Out = String.join("\n", o2.out());
        Assertions.assertFalse(o2Out.contains("RAN"), o2Out);
        Assertions.assertTrue(o2Out.contains("safe ("), o2Out);
        Assertions.assertTrue(o2Out.contains("risky ("), o2Out);
        Assertions.assertTrue(o2Out.contains("throws:"), o2Out);
        Assertions.assertTrue(o2Out.contains("DIV_BY_ZERO"), o2Out);
        Assertions.assertTrue(o2Out.contains("refined ("), o2Out);
        Assertions.assertTrue(o2Out.contains("nothrow"), o2Out);

        // Non-executing and disk-free: no .jar or .wasm artifacts emitted.
        try (var stream = Files.list(directory)) {
            List<Path> artifacts =
                    stream.filter(p ->
                                    p.getFileName().toString().endsWith(".jar")
                                            || p.getFileName().toString().endsWith(".wasm"))
                            .toList();
            Assertions.assertEquals(List.of(), artifacts);
        }

        Assertions.assertEquals(Main.USAGE_ERROR, run("", "-effects").status());
        Assertions.assertEquals(
                Main.USAGE_ERROR,
                run("", "-effects", directory.resolve("missing.ba").toString()).status());
    }

    @Test
    @ResourceLock(Resources.GLOBAL)
    public void testEffectsReportSystemProperty() throws Exception {
        String fxScript =
                script(
                        "effects_prop.ba",
                        """
                        export def mayDiv = fn (x: int): int -> (10 // x)
                        println(mayDiv(2))
                        """);
        String prev = System.getProperty(org.babblelang.compiler.BabbleCompiler.EFFECTS_REPORT);
        java.io.PrintStream prevErr = System.err;
        java.io.ByteArrayOutputStream captured = new java.io.ByteArrayOutputStream();
        try {
            System.setProperty(org.babblelang.compiler.BabbleCompiler.EFFECTS_REPORT, "true");
            System.setErr(
                    new java.io.PrintStream(
                            captured, true, java.nio.charset.StandardCharsets.UTF_8));
            Run r =
                    run(
                            "",
                            "-compile",
                            "-O2",
                            fxScript,
                            "-o",
                            directory.resolve("effects_prop.jar").toString());
            Assertions.assertEquals(0, r.status(), r.err().toString());
            Assertions.assertTrue(Files.isRegularFile(directory.resolve("effects_prop.jar")));
            String report = captured.toString(java.nio.charset.StandardCharsets.UTF_8);
            Assertions.assertTrue(report.contains("mayDiv ("), report);
            Assertions.assertTrue(report.contains("fe=["), report);
            Assertions.assertTrue(report.contains("opt=["), report);
            Assertions.assertTrue(report.contains("throws:"), report);
        } finally {
            System.setErr(prevErr);
            if (prev == null) {
                System.clearProperty(org.babblelang.compiler.BabbleCompiler.EFFECTS_REPORT);
            } else {
                System.setProperty(org.babblelang.compiler.BabbleCompiler.EFFECTS_REPORT, prev);
            }
        }
    }
}
