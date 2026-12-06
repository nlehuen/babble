package org.babblelang.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.stream.Stream;
import org.antlr.v4.runtime.BailErrorStrategy;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.ParseTree;
import org.babblelang.analysis.typed.SourceSpan;
import org.babblelang.analysis.typed.SourceTokens;
import org.babblelang.batest.BatestFile;
import org.babblelang.batest.BatestParser;
import org.babblelang.parser.BabbleLexer;
import org.babblelang.parser.BabbleParser;
import org.junit.jupiter.api.Test;

/**
 * Tree nodes carry {@link SourceSpan}s instead of source strings, and labels are rebuilt with
 * {@link SourceTokens#text(SourceSpan)} ({@code BIP053-I1}). Runtime and diagnostic messages must
 * not change, so the rebuilt text of every parse-tree node of every Babble source in the repository
 * must equal the parse tree's own {@code getText()}.
 */
public class SourceTokensParityTestCase {

    @Test
    void textJoinsTheTokensInsideASpan() {
        // a + NL b ;; c NL : tokens a, +, NL, b, NL
        String src = "a +\n  b ;; c\n";
        SourceTokens tokens =
                new SourceTokens(src, new int[] {0, 2, 3, 6, 12}, new int[] {0, 2, 3, 6, 12});
        assertEquals("a+\nb\n", tokens.text(new SourceSpan(1, 1, 3, 1, 0, 12)));
        assertEquals("+\nb", tokens.text(new SourceSpan(1, 3, 2, 3, 2, 6)));
        assertEquals("b", tokens.text(new SourceSpan(2, 3, 2, 3, 5, 6)));
        assertEquals("", tokens.text(new SourceSpan(2, 5, 2, 9, 7, 11)));
        assertNull(tokens.text(null));
        assertNull(tokens.text(SourceSpan.UNKNOWN));
        assertEquals("", SourceTokens.EMPTY.text(new SourceSpan(1, 1, 1, 1, 0, 0)));
        assertEquals(src, tokens.source());
        assertThrows(
                IllegalArgumentException.class,
                () -> new SourceTokens(src, new int[] {0}, new int[0]));
    }

    @Test
    void trickyLexemesRebuildLikeGetText() {
        List<String> failures = new ArrayList<>();
        check(
                "tricky",
                String.join(
                        "\r\n",
                        "def s = r\"C:\\dir\\\" ;; raw string ending in a backslash",
                        "def t = \"\"\"",
                        "  a \"quoted\" ;; not a comment",
                        "  \"\"\"",
                        "def u = 'c' + \"x // y\" ;;( block",
                        "comment ;;) + \"z\"",
                        "def v = (1 +",
                        "    2) // 3"),
                failures);
        assertEquals(List.of(), failures);
    }

    @Test
    void everyNodeOfEveryRepositorySourceRebuildsLikeGetText() throws IOException {
        List<String> failures = new ArrayList<>();
        int checked = 0;
        for (Path root :
                List.of(
                        org.babblelang.tests.RepoPaths.resolve("examples"),
                        org.babblelang.tests.RepoPaths.resolve(
                                "babble-core/src/main/java/org/babblelang"))) {
            try (Stream<Path> stream = Files.walk(root)) {
                for (Path file :
                        stream.filter(p -> p.toString().endsWith(".ba")).sorted().toList()) {
                    checked++;
                    check(
                            file.toString(),
                            Files.readString(file, StandardCharsets.UTF_8),
                            failures);
                }
            }
        }
        Path batestRoot = org.babblelang.tests.RepoPaths.resolve("babble-tests/src/test/batest");
        try (Stream<Path> stream = Files.walk(batestRoot)) {
            for (Path file :
                    stream.filter(p -> p.toString().endsWith(".batest.md")).sorted().toList()) {
                BatestFile parsed =
                        BatestParser.parse(file, batestRoot.relativize(file).toString());
                for (var mod : parsed.modules().entrySet()) {
                    checked++;
                    check(file + " module " + mod.getKey(), mod.getValue(), failures);
                }
                for (BatestFile.BatestCase testCase : parsed.cases()) {
                    String where = file + ":" + testCase.line();
                    for (var mod : testCase.caseModules().entrySet()) {
                        checked++;
                        check(where + " module " + mod.getKey(), mod.getValue(), failures);
                    }
                    for (String input : testCase.inputs()) {
                        checked++;
                        check(where, input, failures);
                    }
                }
            }
        }
        assertTrue(checked > 1000, "too few sources checked: " + checked);
        assertEquals(List.of(), failures.stream().limit(20).toList());
    }

    private static void check(String where, String source, List<String> failures) {
        BabbleParser.FileContext file;
        try {
            file = parse(source);
        } catch (IllegalStateException e) {
            return; // syntax-error specs: nothing is built from them
        }
        SourceTokens tokens = TypedTreeEmitter.sourceTokensOf(file);
        Deque<ParseTree> stack = new ArrayDeque<>();
        stack.push(file);
        while (!stack.isEmpty()) {
            ParseTree t = stack.pop();
            if (t instanceof ParserRuleContext ctx && ctx.getStart() != null) {
                if (ctx.getStop() != null
                        && ctx.getStop().getTokenIndex() >= ctx.getStart().getTokenIndex()) {
                    String rebuilt = tokens.text(TypedTreeEmitter.spanOf(ctx));
                    String expected = ctx.getText().replace("<EOF>", "");
                    if (!expected.equals(rebuilt)) {
                        failures.add(where + ": [" + expected + "] rebuilt as [" + rebuilt + "]");
                    }
                }
                for (int i = 0; i < ctx.getChildCount(); i++) {
                    stack.push(ctx.getChild(i));
                }
            }
        }
    }

    private static BabbleParser.FileContext parse(String source) {
        BabbleLexer lexer = new BabbleLexer(CharStreams.fromString(source));
        lexer.removeErrorListeners();
        BabbleParser parser = new BabbleParser(new CommonTokenStream(lexer));
        parser.removeErrorListeners();
        parser.setErrorHandler(new BailErrorStrategy());
        return parser.file();
    }
}
