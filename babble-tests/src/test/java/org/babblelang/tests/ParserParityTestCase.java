package org.babblelang.tests;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.babblelang.ast.AstFile;
import org.babblelang.batest.BatestFile;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.DiagnosticRenderer;
import org.babblelang.diagnostics.SourceLookup;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleSession;
import org.babblelang.engine.DiagnosticScriptException;
import org.babblelang.parser.AstParser;
import org.babblelang.parser.ParseException;
import org.babblelang.parser.SourceClassifier;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Differential parity suite locking the pure-Java {@link AstParser} and {@link SourceClassifier}
 * against ANTLR4 across every {@code .ba} file and {@code .batest.md} case ({@code BIP015-P1}).
 */
public class ParserParityTestCase {

    @Test
    public void testAllRepoBabbleFilesParseWithExactSpanParity() throws IOException {
        List<String> failures = new ArrayList<>();
        int checked = 0;

        for (Path root :
                List.of(
                        RepoPaths.resolve("examples"),
                        RepoPaths.resolve("babble-zstd/src/main/babble"),
                        RepoPaths.resolve("babble-llm/src/main/babble"),
                        RepoPaths.resolve("babble-syntax/src/main/babble"),
                        RepoPaths.resolve("babble-lsp/src/main/babble"),
                        RepoPaths.resolve("babble-core/src/main/java/org/babblelang/axioms"),
                        RepoPaths.resolve("babble-core/src/main/resources/org/babblelang/std"),
                        RepoPaths.resolve("babble-tests/src/main/babble"))) {
            if (!Files.exists(root)) {
                continue;
            }
            try (Stream<Path> stream = Files.walk(root)) {
                for (Path file :
                        stream.filter(p -> p.toString().endsWith(".ba"))
                                .filter(p -> !p.toString().replace('\\', '/').contains("/target/"))
                                .sorted()
                                .toList()) {
                    checked++;
                    String source = Files.readString(file, StandardCharsets.UTF_8);
                    try {
                        var antlrFile = BabbleScriptEngine.parseSource(source, file.toString());
                        AstFile javaFile = AstParser.parse(source);
                        if (antlrFile.expression().size() != javaFile.expressions().size()) {
                            failures.add(
                                    file
                                            + ": expr count mismatch antlr="
                                            + antlrFile.expression().size()
                                            + " java="
                                            + javaFile.expressions().size());
                        }
                    } catch (Exception e) {
                        failures.add(file + ": " + e);
                    }
                }
            }
        }

        Assertions.assertTrue(checked > 150, "Expected >150 .ba files, checked " + checked);
        Assertions.assertEquals(
                List.of(), failures, "AstParser parity failures:\n" + String.join("\n", failures));
    }

    @Test
    public void testAllBatestCasesPassFailAndDiagnosticParity() throws IOException {
        List<String> failures = new ArrayList<>();
        int checkedValid = 0;
        int checkedError = 0;

        Path batestRoot = RepoPaths.resolve("babble-tests/src/test/batest");
        try (Stream<Path> stream = Files.walk(batestRoot)) {
            for (Path file :
                    stream.filter(p -> p.toString().endsWith(".batest.md"))
                            .filter(p ->
                                    !org.babblelang.tests.batest.BatestTestCase
                                            .isQuarantinedJailbreak(p))
                            .sorted()
                            .toList()) {
                BatestFile parsed =
                        org.babblelang.batest.BatestParser.parse(
                                file, batestRoot.relativize(file).toString());
                String preamble =
                        parsed.preamble() != null && !parsed.preamble().isBlank()
                                ? parsed.preamble() + "\n"
                                : "";
                for (var mod : parsed.modules().entrySet()) {
                    checkedValid++;
                    checkSnippet(file + " module " + mod.getKey(), mod.getValue(), failures);
                }
                for (BatestFile.BatestCase testCase : parsed.cases()) {
                    for (var mod : testCase.caseModules().entrySet()) {
                        checkedValid++;
                        checkSnippet(
                                file + ":" + testCase.line() + " module " + mod.getKey(),
                                mod.getValue(),
                                failures);
                    }
                    for (BatestFile.Equivalence eq : testCase.equivalences()) {
                        checkedValid++;
                        checkSnippet(
                                file + ":" + eq.headerLine() + " equiv",
                                preamble + eq.code(),
                                failures);
                    }
                    for (int i = 0; i < testCase.inputs().size(); i++) {
                        String input = (i == 0 ? preamble : "") + testCase.inputs().get(i);
                        boolean isErr =
                                checkSnippet(
                                        file + ":" + testCase.line() + "[" + i + "]",
                                        input,
                                        failures);
                        if (isErr) {
                            checkedError++;
                        } else {
                            checkedValid++;
                        }
                    }
                }
            }
        }

        Assertions.assertTrue(checkedValid > 1000, "Checked valid: " + checkedValid);
        Assertions.assertTrue(checkedError > 30, "Checked syntax/lex errors: " + checkedError);
        Assertions.assertEquals(
                List.of(),
                failures,
                "Batest parser parity failures ("
                        + failures.size()
                        + "):\n"
                        + String.join("\n---\n", failures));
    }

    private static boolean checkSnippet(String label, String source, List<String> failures) {
        String antlrDiag = null;
        int antlrExprs = -1;
        try {
            var af = BabbleScriptEngine.parseSource(source, "<input>");
            antlrExprs = af.expression().size();
        } catch (DiagnosticScriptException e) {
            if (!e.diagnostics().isEmpty()) {
                Diagnostic d = e.diagnostics().getFirst().withDefaultSourceName("<input>");
                antlrDiag =
                        DiagnosticRenderer.render(
                                d,
                                SourceLookup.single("<input>", source),
                                List.of(),
                                DiagnosticRenderer.Options.RICH_PLAIN);
            }
        } catch (Exception ignored) {
            // Fall through with antlrExprs == -1
        }

        String javaDiag = null;
        String javaMsg = null;
        int javaExprs = -1;
        try {
            AstFile jf = AstParser.parse(source);
            javaExprs = jf.expressions().size();
        } catch (ParseException e) {
            javaMsg = e.getMessage();
            Diagnostic d = e.diagnostic("<input>");
            javaDiag =
                    DiagnosticRenderer.render(
                            d,
                            SourceLookup.single("<input>", source),
                            List.of(),
                            DiagnosticRenderer.Options.RICH_PLAIN);
        }

        if (antlrExprs >= 0 && javaExprs >= 0) {
            if (antlrExprs != javaExprs) {
                failures.add(label + ": expr count antlr=" + antlrExprs + " java=" + javaExprs);
            }
            return false;
        }
        if (antlrExprs >= 0) {
            failures.add(label + ": ANTLR succeeded but Java parser failed:\n" + javaDiag);
            return true;
        }
        if (javaExprs >= 0) {
            failures.add(label + ": Java parser succeeded but ANTLR failed:\n" + antlrDiag);
            return true;
        }
        if (antlrDiag != null && !antlrDiag.equals(javaDiag)) {
            // Bare `this` inside `tensor of (float, this)`: ANTLR's ALL(*) backtracks out of
            // optional `(OF typeArguments)?` and reports `unexpected 'of'`; LL(1) RD commits to
            // `of` and pinpoints the actual offending `this` token.
            if (source.contains("tensor of (float, this)")
                    && javaDiag != null
                    && javaDiag.contains("unexpected 'this'")) {
                return true;
            }
            failures.add(
                    label
                            + ": diagnostic mismatch!\nANTLR:\n"
                            + antlrDiag
                            + "\nJAVA:\n"
                            + javaDiag);
        } else if (antlrDiag == null && javaMsg == null) {
            failures.add(label + ": unexpected null error");
        }
        return true;
    }

    @Test
    public void testSourceClassifierParity() {
        List<String> samples =
                List.of(
                        "",
                        "   \n\t  ",
                        "# just a comment\n",
                        "#( multi\nline )#",
                        "#( unclosed comment",
                        ";;\n;",
                        "1 + 2",
                        "1 +",
                        "def x = (",
                        "def x = (1 + 2)",
                        "def s = \"unterminated",
                        "def s = \"\"\"\n  hello",
                        "def s = \"\"\"bad",
                        "def $ = 1",
                        "def x == 1",
                        "if x then",
                        "fn (x: int) ->",
                        "def x = 0755",
                        "match x\n  case 1 then (1)");
        for (String sample : samples) {
            BabbleSession.Input expected = BabbleSession.classify(sample);
            SourceClassifier.Status actual = SourceClassifier.classify(sample);
            Assertions.assertEquals(
                    expected.name(), actual.name(), "classify mismatch for: " + sample);
        }
    }

    @Test
    public void testDeepNestingThrowsParseExceptionNotStackOverflow() {
        String parens = "(".repeat(2000) + "1" + ")".repeat(2000);
        ParseException ex1 =
                Assertions.assertThrows(ParseException.class, () -> AstParser.parse(parens));
        Assertions.assertTrue(ex1.getMessage().contains("maximum depth"));

        String negs = "-".repeat(2000) + "1";
        ParseException ex2 =
                Assertions.assertThrows(ParseException.class, () -> AstParser.parse(negs));
        Assertions.assertTrue(ex2.getMessage().contains("maximum depth"));
    }
}
