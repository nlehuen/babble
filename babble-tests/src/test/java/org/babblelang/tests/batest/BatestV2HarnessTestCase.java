package org.babblelang.tests.batest;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.babblelang.batest.BatestBlockParsers;
import org.babblelang.batest.BatestFile;
import org.babblelang.batest.BatestFilter;
import org.babblelang.batest.BatestParser;
import org.babblelang.batest.BatestRunner;
import org.babblelang.batest.BatestV2Parser;
import org.babblelang.batest.IrAssertionChecker;
import org.babblelang.engine.BabbleScriptEngine.Mode;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Unit tests for the {@code .batest.md} v2 format, explicit {@code stdout}/{@code stderr}/{@code
 * error} isolation, {@code DOTALL} {@code regex}, full-text HIR assertions, {@code BatestFilter}
 * {@code @name} selectors, and {@link BatestIrUpdater} ({@code BIP029-I2}).
 */
public class BatestV2HarnessTestCase {

    @Test
    public void testV2ParserAndExplicitStdoutStderrErrorIsolation() {
        String md =
                """
                # Sample v2 spec

                Free Markdown documentation outside fences.

                ```babble
                # babble module=math.ba
                export def add = fn (a: int, b: int): int -> ( a + b )
                ```

                ```babble
                # babble preamble
                def inc = fn (n: int): int -> ( n + 1 )
                ```

                ## Silent assert case

                ```babble
                def m = import("math.ba")
                assert(inc(m.add(2, 3)) == 6)
                ```

                ## Explicit stdout case

                ```babble
                println("hello")
                println("world")
                ```

                ```stdout
                hello
                world
                ```

                ## Explicit error cannot be satisfied by printing the error string

                ```babble
                println("boom")
                ```

                ```error
                boom
                ```

                ## Real compile error succeeds against diagnostic block

                ```babble
                def bad: int = "nope"
                ```

                ```diagnostic
                error[E0201]: Type error: expected int, got string
                  --> <input>:2:16
                   |
                 2 | def bad: int = "nope"
                   |          --- expected type declared here
                   |                ^^^^^^
                ```

                ## Real runtime error succeeds against error block

                ```babble
                assert(false, "boom")
                ```

                ```error
                boom
                ```
                """;

        BatestFile file = BatestParser.parseString(md, "sample.batest.md");
        Assertions.assertEquals(BatestFile.Format.V2, file.format());
        Assertions.assertEquals("def inc = fn (n: int): int -> ( n + 1 )", file.preamble());
        Assertions.assertEquals(5, file.cases().size());
        Assertions.assertEquals("Silent assert case", file.cases().get(0).name());

        // Case 3 asserts a static TypeChecker error (erased in BABBLEBABBLE before BIP035-I6).
        for (Mode mode : List.of(Mode.INTERPRET, Mode.COMPILE)) {
            // Case 0: silent assert
            var o0 = BatestRunner.run(file, file.cases().get(0), mode);
            Assertions.assertNull(
                    BatestRunner.evaluateBehavioral(file.cases().get(0), o0), mode.name());

            // Case 1: explicit stdout
            var o1 = BatestRunner.run(file, file.cases().get(1), mode);
            Assertions.assertNull(
                    BatestRunner.evaluateBehavioral(file.cases().get(1), o1), mode.name());

            // Case 2: printing the error text must FAIL a runtime error expectation!
            var o2 = BatestRunner.run(file, file.cases().get(2), mode);
            String err2 = BatestRunner.evaluateBehavioral(file.cases().get(2), o2);
            Assertions.assertNotNull(
                    err2, "Printing an error message must not satisfy an error block in " + mode);
            Assertions.assertTrue(err2.contains("expected runtime error:"), err2);

            // Case 3: real Type error matches diagnostic block
            var c3 = file.cases().get(3);
            var o3 = BatestRunner.run(file, c3, mode);
            Assertions.assertTrue(o3.compileTimeError(), mode.name());
            Assertions.assertNull(BatestRunner.evaluateBehavioral(c3, o3), mode.name());
            Assertions.assertEquals(
                    List.of(),
                    BatestBlockParsers.checkDiagnosticsAndStacktraces(
                            c3, o3, mode == Mode.COMPILE ? 1 : -1, mode == Mode.COMPILE),
                    mode.name());

            // Case 4: real runtime error matches error block
            var c4 = file.cases().get(4);
            var o4 = BatestRunner.run(file, c4, mode);
            Assertions.assertFalse(o4.compileTimeError(), mode.name());
            Assertions.assertNull(BatestRunner.evaluateBehavioral(c4, o4), mode.name());
        }
    }

    @Test
    public void testV2DotallRegexCaseModulesAndSessions() {
        String md =
                """
                # Regex, case-scoped modules, and sessions

                ## Multi-line DOTALL regex on stdout

                ```babble
                println("line1")
                println("middle 42")
                println("end")
                ```

                ```stdout
                # stdout regex
                line1.*42.*end
                ```

                ## Case-scoped virtual module

                ```babble
                # babble module=local.ba
                export def secret = 77
                ```

                ```babble
                def l = import("local.ba")
                assert(l.secret == 77)
                ```

                ## Multi-input session

                ```babble
                # babble session
                def x = 10
                ```

                ```babble
                # babble session
                assert(x + 5 == 15)
                ```
                """;
        BatestFile file = BatestParser.parseString(md, "features.batest.md");
        Assertions.assertEquals(3, file.cases().size());
        Assertions.assertTrue(file.cases().get(2).session());
        Assertions.assertEquals(2, file.cases().get(2).inputs().size());

        // Mode.BABBLEBABBLE is provided externally by examples/babblebabble (BIP055-I4) and
        // exercised by its own BabbleBabbleBatestTestCase.
        for (Mode mode : List.of(Mode.INTERPRET, Mode.COMPILE)) {
            for (BatestFile.BatestCase c : file.cases()) {
                var o = BatestRunner.run(file, c, mode);
                Assertions.assertNull(
                        BatestRunner.evaluateBehavioral(c, o), c.name() + " in " + mode);
            }
        }
    }

    @Test
    public void testV2HirExactAssertions() {
        String md =
                """
                # HIR goldens

                ## Constant fold and algebraic identity

                ```babble
                def f = fn (x: int): int -> ( (x + 0) * 1 + (x - x) )
                assert(f(7) == 7)
                ```

                ```diagnostic
                warning[W0013]: Identical operands on '-' ('x')
                  --> <input>:1:46
                   |
                 1 | def f = fn (x: int): int -> ( (x + 0) * 1 + (x - x) )
                   |                                              ^^^^^ both operands of '-' are identical
                ```

                ```hir
                ;; hir -O0 fn=f
                fn f (x:int) -> int {nothrow idempotent unique}
                  (+:int (*:int (+:int var(x) 0:int) 1:int) (-:int var(x) var(x)))
                ```

                ```hir
                ;; hir -O1 fn=f
                fn f (x:int) -> int {nothrow idempotent unique}
                  var(x)
                ```

                ```hir
                ;; hir -O1 fn=f stage=before
                fn f (x:int) -> int {nothrow idempotent unique}
                  (+:int (*:int (+:int var(x) 0:int) 1:int) (-:int var(x) var(x)))
                ```

                ## IEEE-754 double reassociation preserved at -O0 and -O1

                ```babble
                def add3 = fn (x: double): double -> ( x + 1.0 + 2.0 )
                assert(add3(1.0) == 4.0)
                ```

                ```hir
                ;; hir -O0,-O1 fn=add3
                fn add3 (x:double) -> double {nothrow monotone unique}
                  (+:double (+:double var(x) 1.0:double) 2.0:double)
                ```
                """;
        BatestFile file = BatestParser.parseString(md, "hir_checks.batest.md");

        for (BatestFile.BatestCase c : file.cases()) {
            var r0 = BatestRunner.runWithIr(file, c, Mode.COMPILE, 0);
            Assertions.assertNull(BatestRunner.evaluateBehavioral(c, r0.outcome()));
            Assertions.assertEquals(
                    List.of(),
                    BatestBlockParsers.checkDiagnosticsAndStacktraces(c, r0.outcome(), 0, true),
                    c.name() + " diag -O0");
            List<IrAssertionChecker.IrMismatch> m0 =
                    IrAssertionChecker.checkAll(c.irExpectations(), r0.capturedIr(), 0);
            Assertions.assertEquals(List.of(), m0, c.name() + " -O0");

            var r1 = BatestRunner.runWithIr(file, c, Mode.COMPILE, 1);
            Assertions.assertNull(BatestRunner.evaluateBehavioral(c, r1.outcome()));
            Assertions.assertEquals(
                    List.of(),
                    BatestBlockParsers.checkDiagnosticsAndStacktraces(c, r1.outcome(), 1, true),
                    c.name() + " diag -O1");
            List<IrAssertionChecker.IrMismatch> m1 =
                    IrAssertionChecker.checkAll(c.irExpectations(), r1.capturedIr(), 1);
            Assertions.assertEquals(List.of(), m1, c.name() + " -O1");
        }
    }

    @Test
    public void testV2ParserValidationErrorsAndFilterByCaseName() {
        Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> BatestParser.parseString("# Only header\n", "no_cases.batest.md"));
        Assertions.assertThrows(
                IllegalArgumentException.class,
                () ->
                        BatestParser.parseString(
                                "## \n```babble\n1\n```\n", "empty_title.batest.md"));
        Assertions.assertThrows(
                IllegalArgumentException.class,
                () ->
                        BatestParser.parseString(
                                "## A\n```babble\n1\n```\n## A\n```babble\n2\n```\n",
                                "dup_title.batest.md"));
        Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> BatestParser.parseString("## A\n```babble\n1\n", "unclosed.batest.md"));
        Assertions.assertThrows(
                IllegalArgumentException.class,
                () ->
                        BatestParser.parseString(
                                "## A\n```babble\n1\n```\n```unknown\n```\n",
                                "bad_kind.batest.md"));
        Assertions.assertThrows(
                IllegalArgumentException.class,
                () ->
                        BatestParser.parseString(
                                "## A\n```babble\n# babble session\n1\n```\n```hir\n;; hir -O1 fn=f\n```\n",
                                "session_ir.batest.md"));
        Assertions.assertThrows(
                IllegalArgumentException.class,
                () ->
                        BatestParser.parseString(
                                "## A\n```babble\n1\n```\n```stdout\n# stdout regex\n(bad\n```\n",
                                "bad_regex.batest.md"));
        // IR blocks only compare the full canonical text: partial modes are not options.
        for (String mode : List.of("check", "regex")) {
            IllegalArgumentException partial =
                    Assertions.assertThrows(
                            IllegalArgumentException.class,
                            () ->
                                    BatestParser.parseString(
                                            "## A\n```babble\n1\n```\n```hir\n;; hir -O1 fn=f "
                                                    + mode
                                                    + "\ncontains x\n```\n",
                                            "partial_ir.batest.md"));
            Assertions.assertTrue(
                    partial.getMessage().contains("unexpected token '" + mode + "'"),
                    partial.getMessage());
        }

        // Fence-line options are rejected in favor of first-line comment directives.
        IllegalArgumentException fenceOpt =
                Assertions.assertThrows(
                        IllegalArgumentException.class,
                        () ->
                                BatestParser.parseString(
                                        "## A\n```babble\n1\n```\n```hir -O1 fn=f\n```\n",
                                        "fence_opt.batest.md"));
        Assertions.assertTrue(
                fenceOpt.getMessage().contains(";; hir -O1 fn=f"), fenceOpt.getMessage());

        IllegalArgumentException stdoutFenceOpt =
                Assertions.assertThrows(
                        IllegalArgumentException.class,
                        () ->
                                BatestParser.parseString(
                                        "## A\n```babble\n1\n```\n```stdout regex\na\n```\n",
                                        "stdout_opt.batest.md"));
        Assertions.assertTrue(
                stdoutFenceOpt.getMessage().contains("# stdout regex"),
                stdoutFenceOpt.getMessage());

        // Wrong comment token on directive line is rejected clearly.
        IllegalArgumentException wrongTokHir =
                Assertions.assertThrows(
                        IllegalArgumentException.class,
                        () ->
                                BatestParser.parseString(
                                        "## A\n```babble\n1\n```\n```hir\n# hir -O1 fn=f\n```\n",
                                        "wrong_tok_hir.batest.md"));
        Assertions.assertTrue(
                wrongTokHir.getMessage().contains("wrong comment token '#'"),
                wrongTokHir.getMessage());

        IllegalArgumentException wrongTokStdout =
                Assertions.assertThrows(
                        IllegalArgumentException.class,
                        () ->
                                BatestParser.parseString(
                                        "## A\n```babble\n1\n```\n```stdout\n;; stdout regex\na\n```\n",
                                        "wrong_tok_out.batest.md"));
        Assertions.assertTrue(
                wrongTokStdout.getMessage().contains("wrong comment token ';;'"),
                wrongTokStdout.getMessage());

        String md =
                "## Alpha test\n```babble\nassert(true)\n```\n## Beta guard\n```babble\nassert(true)\n```\n";
        BatestFile file = BatestParser.parseString(md, "types/sample.batest.md");
        Assertions.assertTrue(BatestFilter.parse("sample@beta").matches(file, file.cases().get(1)));
        Assertions.assertFalse(
                BatestFilter.parse("sample@beta").matches(file, file.cases().get(0)));
        Assertions.assertTrue(BatestFilter.parse("@alpha").matches(file, file.cases().get(0)));

        // Options on diagnostic blocks (including `# diagnostic regex`) are rejected.
        for (String opt : List.of("regex", "backend:jvm", "foo")) {
            IllegalArgumentException diagOptErr =
                    Assertions.assertThrows(
                            IllegalArgumentException.class,
                            () ->
                                    BatestParser.parseString(
                                            "## A\n```babble\n1\n```\n```diagnostic\n# diagnostic "
                                                    + opt
                                                    + "\nerror[E0201]: x\n```\n",
                                            "diag_opt.batest.md"),
                            opt);
            Assertions.assertTrue(
                    diagOptErr
                            .getMessage()
                            .contains("unexpected attribute '" + opt + "' on 'diagnostic' block"),
                    diagOptErr.getMessage());
        }
        // `;; diagnostic regex` is NOT misclassified as a wrong-token `# diagnostic regex` hint.
        BatestFile literalSemi =
                BatestParser.parseString(
                        "## A\n```babble\n1\n```\n```diagnostic\n;; diagnostic regex\n```\n",
                        "diag_semi.batest.md");
        Assertions.assertEquals(
                ";; diagnostic regex", literalSemi.cases().get(0).expectedDiagnostic().expected());

        // Simultaneous `error` block and non-warning `diagnostic` block is rejected.
        for (String errBlock :
                List.of(
                        "```error\nboom\n```\n",
                        "```error\n# error backend:jvm\njvm\n```\n",
                        "```error\n# error backend:wasm\nwasm\n```\n")) {
            IllegalArgumentException conflict =
                    Assertions.assertThrows(
                            IllegalArgumentException.class,
                            () ->
                                    BatestParser.parseString(
                                            "## A\n```babble\n1\n```\n"
                                                    + errBlock
                                                    + "```diagnostic\nerror[E0201]: bad\n```\n",
                                            "conflict.batest.md"));
            Assertions.assertTrue(
                    conflict.getMessage()
                            .contains(
                                    "cannot declare both an 'error' block (reserved for runtime"
                                            + " errors) and an error 'diagnostic' block"),
                    conflict.getMessage());
        }
        // Warning-only `diagnostic` block + `error` block IS allowed (warning + runtime error).
        BatestFile warnPlusRuntimeParse =
                BatestParser.parseString(
                        "## A\n```babble\n1\n```\n```diagnostic\nwarning[W0004]: Redundant\n```\n```error\nboom\n```\n",
                        "warn_runtime.batest.md");
        Assertions.assertTrue(
                warnPlusRuntimeParse.cases().get(0).expectedDiagnostic().expectsWarningOnly());
    }

    @Test
    public void testDiagnosticExpectationFlagsAndChannelSeparation() {
        // 1. Unit tests for BatestFile.DiagnosticExpectation classification helpers.
        BatestFile.DiagnosticExpectation empty = new BatestFile.DiagnosticExpectation("", 1, 2, 2);
        Assertions.assertFalse(empty.hasErrorDiagnostic());
        Assertions.assertFalse(empty.expectsWarningOnly());
        Assertions.assertFalse(empty.hasWarnings());

        BatestFile.DiagnosticExpectation warnOnlyWithCodeContainingError =
                new BatestFile.DiagnosticExpectation(
                        """
                        warning[W0004]: Redundant cast: int
                          --> <input>:1:9
                           |
                         1 | def s = "error: ok"; def x = 1 as int
                           |                              ^^^^^^^^
                        """,
                        1,
                        2,
                        7);
        Assertions.assertFalse(warnOnlyWithCodeContainingError.hasErrorDiagnostic());
        Assertions.assertTrue(warnOnlyWithCodeContainingError.expectsWarningOnly());
        Assertions.assertTrue(warnOnlyWithCodeContainingError.hasWarnings());

        BatestFile.DiagnosticExpectation errOnly =
                new BatestFile.DiagnosticExpectation("error[E0201]: Type error", 1, 2, 2);
        Assertions.assertTrue(errOnly.hasErrorDiagnostic());
        Assertions.assertFalse(errOnly.expectsWarningOnly());
        Assertions.assertFalse(errOnly.hasWarnings());

        BatestFile.DiagnosticExpectation bareErr =
                new BatestFile.DiagnosticExpectation("error: generic", 1, 2, 2);
        Assertions.assertTrue(bareErr.hasErrorDiagnostic());
        Assertions.assertFalse(bareErr.expectsWarningOnly());

        BatestFile.DiagnosticExpectation combined =
                new BatestFile.DiagnosticExpectation(
                        """
                        warning[W0004]: Redundant cast: int
                          --> <input>:1:9
                           |
                         1 | def x = 1 as int
                           |         ^^^^^^^^

                        error[E0201]: Type error: expected int, got string
                          --> <input>:2:16
                           |
                         2 | def bad: int = "nope"
                           |          --- expected type declared here
                           |                ^^^^^^
                        """,
                        1,
                        2,
                        14);
        Assertions.assertTrue(combined.hasErrorDiagnostic());
        Assertions.assertFalse(combined.expectsWarningOnly());
        Assertions.assertTrue(combined.hasWarnings());

        // 2. End-to-end channel separation across INTERPRET and COMPILE.
        String md =
                """
                # Channel separation

                ## Compile error in error block fails

                ```babble
                def bad: int = "nope"
                ```

                ```error
                Type error: expected int, got string
                ```

                ## Warning without diagnostic block fails

                ```babble
                def x = 1 as int
                println(x)
                ```

                ```stdout
                1
                ```

                ## Combined warning and compile error in one diagnostic block

                ```babble
                def x = 1 as int
                def bad: int = "nope"
                ```

                ```diagnostic
                warning[W0004]: Redundant cast: int
                  --> <input>:1:9
                   |
                 1 | def x = 1 as int
                   |         ^^^^^^^^

                error[E0201]: Type error: expected int, got string
                  --> <input>:2:16
                   |
                 2 | def bad: int = "nope"
                   |          --- expected type declared here
                   |                ^^^^^^
                ```

                ## Warning plus runtime error uses diagnostic and error

                ```babble
                def x = 1 as int
                assert(x == 0, "boom")
                ```

                ```diagnostic
                warning[W0004]: Redundant cast: int
                  --> <input>:1:9
                   |
                 1 | def x = 1 as int
                   |         ^^^^^^^^
                ```

                ```error
                boom
                ```
                """;
        BatestFile file = BatestParser.parseString(md, "channels.batest.md");
        BatestFile.BatestCase compileInError = file.cases().get(0);
        BatestFile.BatestCase missingWarnDiag = file.cases().get(1);
        BatestFile.BatestCase combinedCase = file.cases().get(2);
        BatestFile.BatestCase warnPlusRuntime = file.cases().get(3);

        Assertions.assertFalse(combinedCase.expectedDiagnostic().expectsWarningOnly());
        Assertions.assertTrue(combinedCase.expectedDiagnostic().hasErrorDiagnostic());
        Assertions.assertTrue(combinedCase.expectedDiagnostic().hasWarnings());
        Assertions.assertTrue(warnPlusRuntime.expectedDiagnostic().expectsWarningOnly());

        for (Mode mode : List.of(Mode.INTERPRET, Mode.COMPILE)) {
            int opt = mode == Mode.COMPILE ? 1 : -1;
            boolean compiled = mode == Mode.COMPILE;

            var o0 = BatestRunner.run(file, compileInError, mode);
            Assertions.assertTrue(o0.compileTimeError(), mode.name());
            String err0 = BatestRunner.evaluateBehavioral(compileInError, o0);
            Assertions.assertNotNull(err0, mode.name());
            Assertions.assertTrue(
                    err0.contains("error block is reserved for runtime errors"), err0);

            var o1 = BatestRunner.run(file, missingWarnDiag, mode);
            Assertions.assertTrue(o1.hasCompilerWarnings(), mode.name());
            Assertions.assertEquals("", o1.stderr(), mode.name());
            String err1 = BatestRunner.evaluateBehavioral(missingWarnDiag, o1);
            Assertions.assertNotNull(err1, mode.name());
            Assertions.assertTrue(
                    err1.contains("unexpected compiler warning(s) without a 'diagnostic' block"),
                    err1);

            var o2 = BatestRunner.run(file, combinedCase, mode);
            Assertions.assertTrue(o2.compileTimeError(), mode.name());
            Assertions.assertTrue(o2.hasCompilerWarnings(), mode.name());
            Assertions.assertEquals("", o2.stderr(), mode.name());
            Assertions.assertNull(BatestRunner.evaluateBehavioral(combinedCase, o2), mode.name());
            Assertions.assertEquals(
                    List.of(),
                    BatestBlockParsers.checkDiagnosticsAndStacktraces(
                            combinedCase, o2, opt, compiled),
                    mode.name());

            var o3 = BatestRunner.run(file, warnPlusRuntime, mode);
            Assertions.assertFalse(o3.compileTimeError(), mode.name());
            Assertions.assertTrue(o3.hasCompilerWarnings(), mode.name());
            Assertions.assertEquals("", o3.stderr(), mode.name());
            Assertions.assertNull(
                    BatestRunner.evaluateBehavioral(warnPlusRuntime, o3), mode.name());
            Assertions.assertEquals(
                    List.of(),
                    BatestBlockParsers.checkDiagnosticsAndStacktraces(
                            warnPlusRuntime, o3, opt, compiled),
                    mode.name());
        }
    }

    @Test
    public void testIrUpdaterAndReporterIrGoldenMismatch(@TempDir Path tempDir) throws Exception {
        String original =
                """
                ## Fold

                ```babble
                def f = fn (): int -> ( 1 + 2 )
                assert(f() == 3)
                ```

                ```hir
                ;; hir -O1 fn=f
                OLD_STALE_IR
                ```
                """;
        BatestFile file = BatestParser.parseString(original, "upd.batest.md");
        BatestFile.BatestCase c = file.cases().get(0);
        var r1 = BatestRunner.runWithIr(file, c, Mode.COMPILE, 1);
        List<IrAssertionChecker.IrMismatch> mismatches =
                IrAssertionChecker.checkAll(c.irExpectations(), r1.capturedIr(), 1);
        Assertions.assertEquals(1, mismatches.size());

        Path p = tempDir.resolve("upd.batest.md");
        Files.writeString(p, original, StandardCharsets.UTF_8);
        BatestIrUpdater updater = new BatestIrUpdater();
        updater.record(p, mismatches.get(0).expectation(), mismatches.get(0).actualCanonical());
        String summary = updater.flushAll();
        Assertions.assertTrue(
                summary.contains("Updated 1 IR golden block(s) in 1 file(s)"), summary);

        String updatedText = Files.readString(p, StandardCharsets.UTF_8);
        Assertions.assertTrue(
                updatedText.contains("```hir\n;; hir -O1 fn=f\n"),
                "Updater must preserve the first-line ';; hir ...' directive:\n" + updatedText);

        BatestFile reloaded = BatestParser.parse(p, "upd.batest.md");
        List<IrAssertionChecker.IrMismatch> after =
                IrAssertionChecker.checkAll(
                        reloaded.cases().get(0).irExpectations(), r1.capturedIr(), 1);
        Assertions.assertEquals(List.of(), after, "Reloaded updated golden must match cleanly");

        // Verify BatestCoverageReporter classifies IR mismatch separately from behavioral parity.
        Path reportDir = tempDir.resolve("rep");
        Files.createDirectories(reportDir);
        Files.writeString(
                reportDir.resolve("outcomes-interpret.jsonl"),
                "{\"file\":\"a.batest.md\",\"index\":1,\"line\":1,\"name\":\"Fold\",\"expected\":\"\",\"kind\":\"OK\",\"text\":\"\",\"passed\":true}\n");
        Files.writeString(
                reportDir.resolve("outcomes-compile.jsonl"),
                "{\"file\":\"a.batest.md\",\"index\":1,\"line\":1,\"name\":\"Fold\",\"expected\":\"\",\"kind\":\"OK\",\"text\":\"\",\"passed\":false,\"irError\":\"IR mismatch\"}\n");
        Files.writeString(
                reportDir.resolve("outcomes-compile-O0.jsonl"),
                "{\"file\":\"a.batest.md\",\"index\":1,\"line\":1,\"name\":\"Fold\",\"expected\":\"\",\"kind\":\"OK\",\"text\":\"\",\"passed\":true}\n");

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        AssertionError ae =
                Assertions.assertThrows(
                        AssertionError.class,
                        () ->
                                BatestCoverageReporter.run(
                                        reportDir,
                                        reportDir.resolve("missing1.xml"),
                                        reportDir.resolve("missing2.xml"),
                                        reportDir.resolve("missing3.xml"),
                                        reportDir.resolve("missing4.xml"),
                                        org.babblelang.tests.RepoPaths.root(),
                                        "",
                                        "",
                                        0.0,
                                        5,
                                        BatestCoverageReporter.SortMode.SCORE,
                                        new PrintStream(baos, true, StandardCharsets.UTF_8)));
        String reportText = baos.toString(StandardCharsets.UTF_8);
        Assertions.assertTrue(
                reportText.contains("0 divergences"),
                "Behavioral parity must remain 0 divergences:\n" + reportText);
        Assertions.assertTrue(reportText.contains("[IR GOLDEN MISMATCH]"), reportText);
        Assertions.assertTrue(reportText.contains("(Fold)"), reportText);
        Assertions.assertTrue(ae.getMessage().contains("1 .batest case failure"), ae.getMessage());
    }

    @Test
    public void testEveryCompilerBatestCaseHasHirO0O1AndMirO2BeforeAfterExpectations()
            throws Exception {
        Path compilerDir = BatestTestCase.BATEST_ROOT.resolve("compiler");
        Assertions.assertTrue(Files.isDirectory(compilerDir), "Missing " + compilerDir);
        List<String> violations = new java.util.ArrayList<>();
        int checkedCases = 0;
        try (var walk = Files.walk(compilerDir)) {
            List<Path> files =
                    walk.filter(Files::isRegularFile)
                            .filter(BatestTestCase::isBatestFile)
                            .sorted()
                            .toList();
            for (Path p : files) {
                String rel = BatestTestCase.BATEST_ROOT.relativize(p).toString().replace('\\', '/');
                BatestFile file = BatestParser.parse(p, rel);
                for (BatestFile.BatestCase c : file.cases()) {
                    if (c.expectedError() != null
                            || c.jvmOnly().error() != null
                            || c.wasmOnly().error() != null
                            || (c.expectedDiagnostic() != null
                                    && !c.expectedDiagnostic().expectsWarningOnly())
                            || !c.stacktraceExpectations().isEmpty()
                            || c.session()) {
                        continue;
                    }
                    checkedCases++;
                    boolean hasO0 =
                            c.irExpectations().stream()
                                            .anyMatch(e ->
                                                    (e.tier() == org.babblelang.ir.IrTier.HIR
                                                                    || e.tier()
                                                                            == org.babblelang.ir
                                                                                    .IrTier.JVM)
                                                            && e.appliesTo(0))
                                    || c.equivalences().stream().anyMatch(e -> e.appliesTo(0));
                    boolean hasO1 =
                            c.irExpectations().stream()
                                            .anyMatch(e ->
                                                    (e.tier() == org.babblelang.ir.IrTier.HIR
                                                                    || e.tier()
                                                                            == org.babblelang.ir
                                                                                    .IrTier.JVM)
                                                            && e.appliesTo(1))
                                    || c.equivalences().stream().anyMatch(e -> e.appliesTo(1));
                    boolean hasO2 =
                            c.irExpectations().stream()
                                            .anyMatch(e ->
                                                    (e.tier() == org.babblelang.ir.IrTier.HIR
                                                                    || e.tier()
                                                                            == org.babblelang.ir
                                                                                    .IrTier.JVM)
                                                            && e.appliesTo(2))
                                    || c.equivalences().stream().anyMatch(e -> e.appliesTo(2));
                    if (!hasO0 || !hasO1 || !hasO2) {
                        violations.add(
                                rel
                                        + ":"
                                        + c.line()
                                        + " ("
                                        + c.displayName()
                                        + ") missing"
                                        + (!hasO0 ? " hir -O0" : "")
                                        + (!hasO1 ? " hir -O1" : "")
                                        + (!hasO2 ? " hir -O2" : ""));
                    }
                }
            }
        }
        Assertions.assertTrue(
                checkedCases > 0, "Expected compiler batest cases under " + compilerDir);
        Assertions.assertEquals(
                List.of(),
                violations,
                "Every non-error compiler batest case must assert hir -O0, hir -O1, and hir -O2"
                        + " (with hir, jvm, or babble equivalent blocks):\n"
                        + String.join("\n", violations));
    }

    @Test
    public void testCompilerSuiteParserEnforcementAndMultiStage() {
        String missingO2 =
                """
                # Demo

                ## Missing O2
                ```babble
                def f = fn (x: int): int -> (x + 1)
                assert(f(1) == 2)
                ```
                ```hir
                ;; hir -O0,-O1 fn=f
                fn f (x:int) -> int
                  (+:int var(x) 1:int)
                ```
                """;
        IllegalArgumentException ex =
                Assertions.assertThrows(
                        IllegalArgumentException.class,
                        () -> BatestV2Parser.parseString(missingO2, "compiler/demo.batest.md"));
        Assertions.assertTrue(ex.getMessage().contains("hir -O2"), ex.getMessage());

        String validCombined =
                """
                # Demo

                ## Combined stage
                ```babble
                def f = fn (x: int): int -> (x + 1)
                assert(f(1) == 2)
                ```
                ```hir
                ;; hir -O0,-O1 fn=f
                fn f (x:int) -> int
                  (+:int var(x) 1:int)
                ```
                ```hir
                ;; hir -O2 fn=f stage=before,final
                fn f (x:int) -> int
                  (+:int var(x) 1:int)
                ```
                """;
        BatestFile parsed = BatestV2Parser.parseString(validCombined, "compiler/demo.batest.md");
        BatestFile.IrExpectation o2 = parsed.cases().get(0).irExpectations().get(1);
        Assertions.assertEquals(org.babblelang.ir.IrTier.HIR, o2.tier());
        Assertions.assertTrue(o2.appliesTo(2));
        Assertions.assertTrue(o2.matchesStage("before"));
        Assertions.assertTrue(o2.matchesStage("final"));
        Assertions.assertFalse(o2.matchesStage("after:HirSccp"));
    }

    @Test
    public void testQuarantinedJailbreaksExcludedFromNormalDiscovery() {
        Path quarantined =
                BatestTestCase.BATEST_ROOT.resolve(
                        "jailbreaks/effects_e2_object_calling_io_exit.batest.md");
        Path quarantinedNested =
                BatestTestCase.BATEST_ROOT.resolve("jailbreaks/sub/nested.batest.md");
        Path permanentSoundness =
                BatestTestCase.BATEST_ROOT.resolve("soundness/type_soundness.batest.md");
        Path regularSpec = BatestTestCase.BATEST_ROOT.resolve("types/type_aliases.batest.md");

        Assertions.assertTrue(BatestTestCase.isQuarantinedJailbreak(quarantined));
        Assertions.assertTrue(BatestTestCase.isQuarantinedJailbreak(quarantinedNested));
        Assertions.assertFalse(BatestTestCase.isQuarantinedJailbreak(permanentSoundness));
        Assertions.assertFalse(BatestTestCase.isQuarantinedJailbreak(regularSpec));
        Assertions.assertFalse(BatestTestCase.isQuarantinedJailbreak(null));

        Assertions.assertFalse(BatestTestCase.isBatestFile(quarantined));
        Assertions.assertFalse(BatestTestCase.isBatestFile(quarantinedNested));
        Assertions.assertTrue(BatestTestCase.isBatestFile(permanentSoundness));
        Assertions.assertTrue(BatestTestCase.isBatestFile(regularSpec));
    }

    private static final String SCOPED_CASE =
            "## A\n```babble\n1\n```\n"
                    + "```error\n# error backend:jvm\njvm text\n```\n"
                    + "```error\n# error backend:wasm\nwasm text\n```\n";

    private static BatestRunner.CaseOutcome failedWith(String error) {
        return new BatestRunner.CaseOutcome(
                BatestRunner.Kind.USER_ERROR, error, "", "", error, null);
    }

    @Test
    public void testBackendScopedOutcomeBlocksParseAndSelectPerBackend() {
        BatestFile.BatestCase c =
                BatestParser.parseString(SCOPED_CASE, "scoped.batest.md").cases().get(0);
        Assertions.assertNull(c.expectedError());
        Assertions.assertEquals(java.util.Set.of("error"), c.backendScopedChannels());
        Assertions.assertEquals(
                "jvm text", c.forBackend(BatestFile.Backend.JVM).expectedError().text());
        Assertions.assertEquals(
                "wasm text", c.forBackend(BatestFile.Backend.WASM).expectedError().text());

        // Each backend is checked against its own block, and the default overload means the JVM.
        Assertions.assertNull(BatestRunner.evaluateBehavioral(c, failedWith("jvm text")));
        Assertions.assertNotNull(BatestRunner.evaluateBehavioral(c, failedWith("wasm text")));
        Assertions.assertNull(
                BatestRunner.evaluateBehavioral(
                        c, failedWith("wasm text"), BatestFile.Backend.WASM));
        Assertions.assertNotNull(
                BatestRunner.evaluateBehavioral(
                        c, failedWith("jvm text"), BatestFile.Backend.WASM));

        // A Wasm outcome that also satisfies the JVM's blocks means the divergence is gone.
        BatestFile.BatestCase stale =
                BatestParser.parseString(
                                "## A\n```babble\n1\n```\n"
                                        + "```error\n# error backend:jvm regex\n.* text\n```\n"
                                        + "```error\n# error backend:wasm\nwasm text\n```\n",
                                "stale.batest.md")
                        .cases()
                        .get(0);
        String staleError =
                BatestRunner.evaluateBehavioral(
                        stale, failedWith("wasm text"), BatestFile.Backend.WASM);
        Assertions.assertNotNull(staleError);
        Assertions.assertTrue(staleError.contains("no longer differ"), staleError);

        // A block for one backend only: the other backend gets the channel's default (success).
        BatestFile.BatestCase wasmOnly =
                BatestParser.parseString(
                                "## A\n```babble\n1\n```\n```error\n# error backend:wasm regex\nw.*\n```\n",
                                "wasm_only.batest.md")
                        .cases()
                        .get(0);
        Assertions.assertNull(wasmOnly.forBackend(BatestFile.Backend.JVM).expectedError());
        Assertions.assertTrue(wasmOnly.forBackend(BatestFile.Backend.WASM).expectedError().regex());
        Assertions.assertNull(
                BatestRunner.evaluateBehavioral(
                        wasmOnly,
                        new BatestRunner.CaseOutcome(
                                BatestRunner.Kind.OK, "", "", "", null, null)));
    }

    @Test
    public void testErrorAnyBlockAcceptsEachDeclaredErrorOnly() {
        String babble = "## A\n```babble\n1\n```\n";
        BatestFile.BatestCase c =
                BatestParser.parseString(babble + "```error-any\nA\nB\n```\n", "any.batest.md")
                        .cases()
                        .get(0);
        Assertions.assertNull(BatestRunner.evaluateBehavioral(c, failedWith("A")));
        Assertions.assertNull(BatestRunner.evaluateBehavioral(c, failedWith("B")));
        for (String undeclared : List.of("A\nB", "AB", "", "java.lang.NullPointerException")) {
            String failure = BatestRunner.evaluateBehavioral(c, failedWith(undeclared));
            Assertions.assertNotNull(failure, undeclared);
            Assertions.assertTrue(failure.contains("expected: any of <A\nB>"), failure);
        }
        // Dropping the error is never accepted.
        Assertions.assertNotNull(
                BatestRunner.evaluateBehavioral(
                        c,
                        new BatestRunner.CaseOutcome(
                                BatestRunner.Kind.OK, "", "", "", null, null)));

        BatestFile.BatestCase regex =
                BatestParser.parseString(
                                babble + "```error-any\n# error-any regex\nA.*\nB\\d\n```\n",
                                "any_regex.batest.md")
                        .cases()
                        .get(0);
        Assertions.assertNull(BatestRunner.evaluateBehavioral(regex, failedWith("Axy")));
        Assertions.assertNull(BatestRunner.evaluateBehavioral(regex, failedWith("B7")));
        Assertions.assertNotNull(BatestRunner.evaluateBehavioral(regex, failedWith("Bx")));

        // {expected message fragment, outcome blocks}
        for (String[] r :
                List.of(
                        new String[] {"at least two distinct errors", "```error-any\nA\n```\n"},
                        new String[] {"at least two distinct errors", "```error-any\nA\nA\n```\n"},
                        new String[] {
                            "at least two distinct errors", "```error-any\nA\n\nB\n```\n"
                        },
                        new String[] {
                            "either an 'error' or an 'error-any' block",
                            "```error\nA\n```\n```error-any\nA\nB\n```\n"
                        },
                        new String[] {
                            "only 'regex' is supported",
                            "```error-any\n# error-any backend:jvm\nA\nB\n```\n"
                        },
                        new String[] {
                            "invalid regular expression",
                            "```error-any\n# error-any regex\nA\n(\n```\n"
                        })) {
            IllegalArgumentException e =
                    Assertions.assertThrows(
                            IllegalArgumentException.class,
                            () -> BatestParser.parseString(babble + r[1], "bad.batest.md"),
                            r[1]);
            Assertions.assertTrue(e.getMessage().contains(r[0]), e.getMessage());
        }
    }

    @Test
    public void testCoverageReporterParityWithErrorAny() {
        var key = new BatestCoverageReporter.CaseKey("a.batest.md", 1, 1);
        Assertions.assertTrue(outcome(key, "A", true).agreesWith(outcome(key, "B", true)));
        // An engine whose error is not declared is recorded without the flag.
        Assertions.assertFalse(outcome(key, "A", true).agreesWith(outcome(key, "C", false)));
        Assertions.assertFalse(outcome(key, "A", false).agreesWith(outcome(key, "B", false)));
    }

    private static BatestCoverageReporter.RecordedOutcome outcome(
            BatestCoverageReporter.CaseKey key, String error, boolean errorAny) {
        return new BatestCoverageReporter.RecordedOutcome(
                key, "", "A\nB", "USER_ERROR", error, true, null, null, 0.0, errorAny);
    }

    @Test
    public void testBackendScopedOutcomeBlocksRejectBadSelectorsAndOverlaps() {
        String babble = "## A\n```babble\n1\n```\n";
        // {expected message fragment, outcome blocks}
        List<String[]> rejected =
                List.of(
                        new String[] {
                            "unknown backend 'js'", "```stdout\n# stdout backend:js\nx\n```\n"
                        },
                        new String[] {
                            "unknown backend '-wasm'", "```stdout\n# stdout backend:-wasm\nx\n```\n"
                        },
                        new String[] {
                            "unknown backend 'jvm,wasm'",
                            "```stdout\n# stdout backend:jvm,wasm\nx\n```\n"
                        },
                        new String[] {
                            "overlaps a backend-scoped one",
                            "```stdout\n# stdout backend:wasm\nx\n```\n```stdout\ny\n```\n"
                        },
                        new String[] {
                            "overlaps a block without backend",
                            "```stdout\ny\n```\n```stdout\n# stdout backend:wasm\nx\n```\n"
                        },
                        new String[] {
                            "duplicate 'stderr' block for backend:jvm",
                            "```stderr\n# stderr backend:jvm\nx\n```\n"
                                    + "```stderr\n# stderr backend:jvm\ny\n```\n"
                        },
                        new String[] {
                            "identical",
                            "```error\n# error backend:jvm\nx\n```\n"
                                    + "```error\n# error backend:wasm\nx\n```\n"
                        });
        for (String[] r : rejected) {
            IllegalArgumentException ex =
                    Assertions.assertThrows(
                            IllegalArgumentException.class,
                            () -> BatestParser.parseString(babble + r[1], "bad.batest.md"),
                            r[0]);
            Assertions.assertTrue(ex.getMessage().contains(r[0]), ex.getMessage());
        }
    }

    @Test
    public void testBatestCorpusDirectoryAndFileNamingHygiene() throws java.io.IOException {
        java.util.Set<String> allowedDirs =
                java.util.Set.of(
                        "syntax",
                        "primitives",
                        "control",
                        "functions",
                        "objects",
                        "types",
                        "tensors",
                        "effects",
                        "modules",
                        "sessions",
                        "java",
                        "std",
                        "std/jvm",
                        "diagnostics",
                        "debug",
                        "runtime",
                        "compiler",
                        "zoo",
                        "soundness");
        java.util.regex.Pattern forbiddenStem =
                java.util.regex.Pattern.compile(
                        "(?:^|_)(?:bip\\d+|rm\\d+|p\\d+|edges?|edge_cases|extra|misc|more|coverage|\\d+)(?:$|_)",
                        java.util.regex.Pattern.CASE_INSENSITIVE);
        java.util.List<String> violations = new java.util.ArrayList<>();
        try (java.util.stream.Stream<Path> walk =
                java.nio.file.Files.walk(BatestTestCase.BATEST_ROOT)) {
            for (Path p : walk.filter(java.nio.file.Files::isRegularFile).sorted().toList()) {
                if (!BatestTestCase.isBatestFile(p)) {
                    continue;
                }
                String rel = BatestTestCase.BATEST_ROOT.relativize(p).toString().replace('\\', '/');
                int slash = rel.lastIndexOf('/');
                String dir = slash >= 0 ? rel.substring(0, slash) : "";
                String name = slash >= 0 ? rel.substring(slash + 1) : rel;
                String stem = name.substring(0, name.length() - ".batest.md".length());
                if (!allowedDirs.contains(dir)) {
                    violations.add(rel + ": unlisted topic directory '" + dir + "'");
                }
                if (forbiddenStem.matcher(stem).find()) {
                    violations.add(
                            rel
                                    + ": filename must name the feature, not a BIP/RM/phase id,"
                                    + " grab-bag bucket, or chunk number");
                }
                if ((dir.equals("std") || dir.equals("std/jvm")) && stem.startsWith("std_")) {
                    violations.add(rel + ": drop redundant 'std_' prefix inside std/");
                }
                if (dir.equals("java") && stem.startsWith("java_")) {
                    violations.add(rel + ": drop redundant 'java_' prefix inside java/");
                }
                if (dir.equals("runtime") && stem.startsWith("runtime_")) {
                    violations.add(rel + ": drop redundant 'runtime_' prefix inside runtime/");
                }
                if (dir.equals("tensors")
                        && (stem.startsWith("tensor_") || stem.startsWith("tensors_"))) {
                    violations.add(rel + ": drop redundant 'tensor(s)_' prefix inside tensors/");
                }
            }
        }
        Assertions.assertTrue(
                violations.isEmpty(),
                "Batest directory/filename hygiene violations:\n" + String.join("\n", violations));
    }
}
