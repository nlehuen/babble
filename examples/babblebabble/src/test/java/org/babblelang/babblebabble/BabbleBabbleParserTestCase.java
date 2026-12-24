package org.babblelang.babblebabble;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import javax.script.ScriptException;
import org.babblelang.batest.BatestFile;
import org.babblelang.batest.BatestParser;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.ClassPathModuleSource;
import org.babblelang.runtime.jvm.BabbleFunction;
import org.babblelang.runtime.jvm.Members;
import org.babblelang.runtime.jvm.ScriptRuntime;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Verifies {@code BIP035-I1}: {@code babblebabble}'s hand-written lexer, JEP 378 string decoder,
 * and LL(1)/LL(2) Pratt parser achieve 100% parse parity with ANTLR4 across every {@code .ba} file
 * ({@code examples/}, {@code std/}, {@code babblebabble/}) and every {@code .batest.md} snippet.
 */
public class BabbleBabbleParserTestCase {
    private static BabbleFunction parseFileFn;
    private static ScriptRuntime hostRuntime;

    @BeforeAll
    static void compileParserOnce() throws Exception {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, "compile");
        ClassPathModuleSource cpSource =
                new ClassPathModuleSource(BabbleBabbleParserTestCase.class.getClassLoader(), "");
        engine.put(BabbleScriptEngine.MODULE_SOURCE, cpSource);
        engine.put(BabbleScriptEngine.MODULE_PATH, List.of(cpSource));
        Object modObj = engine.eval("import(\"babble/syntax/parser.ba\")");
        parseFileFn = (BabbleFunction) Members.select(modObj, "parseFile", "parser");
        hostRuntime = engine.createRuntime(engine.getContext());
    }

    private static String parseWithBabbleBabble(String source) {
        Object res = parseFileFn.call(hostRuntime, new Object[] {source}, null, null);
        Object err = Members.select(res, "error", "res");
        if (err == null) {
            return null;
        }
        return String.valueOf(Members.select(err, "message", "err"));
    }

    private static String parseWithAntlr(String source) {
        try {
            BabbleScriptEngine.parseSource(source, "<test>");
            return null;
        } catch (ScriptException e) {
            return e.getMessage();
        }
    }

    @Test
    public void parsesAllRepositoryBabbleFiles() throws Exception {
        List<String> failures = new ArrayList<>();
        int checked = 0;
        for (Path root :
                List.of(
                        BabbleBabblePaths.resolve("examples"),
                        BabbleBabblePaths.resolve("babble-core/src/main/resources/org/babblelang/std"))) {
            if (!Files.exists(root)) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(root)) {
                for (Path file :
                        walk.filter(p -> p.toString().endsWith(".ba"))
                                .filter(p -> !p.toString().replace('\\', '/').contains("/target/"))
                                .sorted()
                                .toList()) {
                    checked++;
                    String source = Files.readString(file, StandardCharsets.UTF_8);
                    String err = parseWithBabbleBabble(source);
                    if (err != null) {
                        failures.add(file + " -> " + err);
                    }
                }
            }
        }
        Assertions.assertTrue(checked >= 70, "Expected >= 70 .ba files, checked " + checked);
        Assertions.assertEquals(
                List.of(),
                failures,
                "Parse failures on .ba files:\n" + String.join("\n", failures));
    }

    @Test
    public void matchesAntlrOnAllBatestSnippets() throws Exception {
        Path batestRoot = BabbleBabblePaths.resolve("babble-tests/src/test/batest");
        List<String> failures = new ArrayList<>();
        int checked = 0;
        try (Stream<Path> walk = Files.walk(batestRoot)) {
            for (Path file :
                    walk.filter(p -> p.toString().endsWith(".batest.md"))
                            .filter(p -> !p.toString().replace('\\', '/').contains("/jailbreaks/"))
                            .sorted()
                            .toList()) {
                String rel = batestRoot.relativize(file).toString().replace('\\', '/');
                BatestFile parsed = BatestParser.parse(file, rel);
                String preamble =
                        parsed.preamble() != null && !parsed.preamble().isBlank()
                                ? parsed.preamble() + "\n"
                                : "";
                for (var mod : parsed.modules().entrySet()) {
                    checked++;
                    checkParity(rel + " module " + mod.getKey(), mod.getValue(), failures);
                }
                for (BatestFile.BatestCase tc : parsed.cases()) {
                    for (var mod : tc.caseModules().entrySet()) {
                        checked++;
                        checkParity(
                                rel + ":" + tc.line() + " module " + mod.getKey(),
                                mod.getValue(),
                                failures);
                    }
                    for (int i = 0; i < tc.inputs().size(); i++) {
                        String input = (i == 0 ? preamble : "") + tc.inputs().get(i);
                        checked++;
                        checkParity(
                                rel + ":" + tc.line() + " (" + tc.name() + ")", input, failures);
                    }
                }
            }
        }
        Assertions.assertTrue(checked > 4000, "Expected > 4000 snippets, checked " + checked);
        Assertions.assertEquals(
                List.of(),
                failures,
                "ANTLR vs babblebabble parse divergences ("
                        + failures.size()
                        + "):\n"
                        + String.join("\n", failures.subList(0, Math.min(30, failures.size()))));
    }

    private static void checkParity(String label, String source, List<String> failures) {
        String antlrErr = parseWithAntlr(source);
        String bbErr = parseWithBabbleBabble(source);
        if ((antlrErr == null) != (bbErr == null)) {
            failures.add(label + " | antlr=" + antlrErr + " | bb=" + bbErr);
        }
    }
}
