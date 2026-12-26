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
import org.babblelang.engine.BabbleSession;
import org.babblelang.parser.AstParser;
import org.babblelang.parser.ParseException;
import org.babblelang.parser.SourceClassifier;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Parser sweep, {@link SourceClassifier}, and deep-nesting guard tests for the pure-Java {@link
 * AstParser} ({@code BIP015-I1}).
 */
public class ParserParityTestCase {

    @Test
    public void testAllRepoBabbleFilesParseCleanly() throws IOException {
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
                        AstFile javaFile = AstParser.parse(source);
                        if (javaFile.expressions().isEmpty()) {
                            failures.add(file + ": empty AST");
                        }
                    } catch (Exception e) {
                        failures.add(file + ": " + e);
                    }
                }
            }
        }

        Assertions.assertTrue(checked > 150, "Expected >150 .ba files, checked " + checked);
        Assertions.assertEquals(
                List.of(), failures, "AstParser failures:\n" + String.join("\n", failures));
    }

    @Test
    public void testAllBatestCasesParseOrEmitRichDiagnostics() throws IOException {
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
                "Batest parser failures ("
                        + failures.size()
                        + "):\n"
                        + String.join("\n---\n", failures));
    }

    private static boolean checkSnippet(String label, String source, List<String> failures) {
        try {
            AstFile jf = AstParser.parse(source);
            if (jf.span() == null) {
                failures.add(label + ": null root span");
            }
            return false;
        } catch (ParseException e) {
            if (e.diagnostic("<input>") == null) {
                failures.add(label + ": null diagnostic");
            }
            return true;
        }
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
