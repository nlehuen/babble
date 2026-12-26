package org.babblelang.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.babblelang.analysis.typed.SourceTokens;
import org.babblelang.ast.AstFile;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstWalk;
import org.babblelang.batest.BatestFile;
import org.babblelang.batest.BatestParser;
import org.babblelang.common.SourceSpan;
import org.babblelang.parser.AstLexer;
import org.babblelang.parser.AstParser;
import org.babblelang.parser.LexToken;
import org.babblelang.parser.ParseException;
import org.babblelang.parser.TokenKind;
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
        // a + NL b # c NL : tokens a, +, NL, b, NL
        String src = "a +\n  b # c\n";
        SourceTokens tokens =
                new SourceTokens(src, new int[] {0, 2, 3, 6, 11}, new int[] {0, 2, 3, 6, 11});
        assertEquals("a+\nb\n", tokens.text(new SourceSpan(1, 1, 3, 1, 0, 11)));
        assertEquals("+\nb", tokens.text(new SourceSpan(1, 3, 2, 3, 2, 6)));
        assertEquals("b", tokens.text(new SourceSpan(2, 3, 2, 3, 5, 6)));
        assertEquals("", tokens.text(new SourceSpan(2, 5, 2, 8, 7, 10)));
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
                        "def s = r\"C:\\dir\\\" # raw string ending in a backslash",
                        "def t = \"\"\"",
                        "  a \"quoted\" # not a comment",
                        "  \"\"\"",
                        "def u = 'c' + \"x // y\" #( block",
                        "comment #) + \"z\"",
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
        AstFile file;
        List<LexToken> lexed;
        try {
            lexed = AstLexer.lex(source);
            file = AstParser.parse(source);
        } catch (ParseException e) {
            return; // syntax-error specs: nothing is built from them
        }
        SourceTokens tokens = TypedTreeEmitter.sourceTokensOf(source, lexed);
        checkWalk(where, file, lexed, tokens, failures);
    }

    private static void checkWalk(
            String where,
            AstNode node,
            List<LexToken> lexed,
            SourceTokens tokens,
            List<String> failures) {
        SourceSpan span = node.span();
        if (span != null && span.startIndex() >= 0 && span.stopIndex() >= span.startIndex()) {
            String rebuilt = tokens.text(span);
            StringBuilder expected = new StringBuilder();
            for (LexToken tok : lexed) {
                if (tok.kind() != TokenKind.EOF
                        && tok.startIndex() >= span.startIndex()
                        && tok.stopIndex() <= span.stopIndex()) {
                    expected.append(tok.text());
                }
            }
            if (!expected.toString().equals(rebuilt)) {
                failures.add(where + ": [" + expected + "] rebuilt as [" + rebuilt + "]");
            }
        }
        AstWalk.forEachChild(node, child -> checkWalk(where, child, lexed, tokens, failures));
    }
}
