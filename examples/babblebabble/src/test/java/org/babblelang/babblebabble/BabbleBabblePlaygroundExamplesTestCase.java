package org.babblelang.babblebabble;

import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.script.ScriptContext;
import javax.script.SimpleScriptContext;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.format.Formatter;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * The Language Tour examples written inline in {@code playground.js} are formatted, have no
 * warning, and print the same text and return the same value when compiled and when interpreted by
 * {@code babblebabble}.
 */
public class BabbleBabblePlaygroundExamplesTestCase {
    private static final Pattern TOUR_EXAMPLE =
            Pattern.compile(
                    "path: 'examples/([^']+)',\\s*category: 'Language Tour',\\s*title: '[^']+',"
                            + "\\s*source: `((?:[^`\\\\]++|\\\\.)*+)`",
                    Pattern.DOTALL);

    private static Map<String, String> tourExamples() throws Exception {
        String js =
                Files.readString(
                        BabbleBabbleWasmTestCase.PLAYGROUND_HTML_DIR.resolve("playground.js"),
                        StandardCharsets.UTF_8);
        Map<String, String> examples = new LinkedHashMap<>();
        Matcher m = TOUR_EXAMPLE.matcher(js);
        while (m.find()) {
            examples.put(m.group(1), m.group(2).replaceAll("\\\\([`\\\\])", "$1"));
        }
        Assertions.assertEquals(
                js.split("category: 'Language Tour'", -1).length - 1,
                examples.size(),
                "Every Language Tour example has an inline source");
        return examples;
    }

    private static String run(BabbleScriptEngine.Mode mode, String name, String code)
            throws Exception {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, mode);
        ScriptContext ctx = new SimpleScriptContext();
        ctx.setBindings(engine.createBindings(), ScriptContext.ENGINE_SCOPE);
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        ctx.setWriter(out);
        ctx.setErrorWriter(err);
        Object result = engine.eval(code, ctx);
        Assertions.assertEquals("", err.toString(), name + " has warnings in " + mode);
        return out + "=> " + result;
    }

    @Test
    public void languageTourExamplesRunCleanlyInBothEngines() throws Exception {
        for (Map.Entry<String, String> example : tourExamples().entrySet()) {
            String name = example.getKey();
            String code = example.getValue() + "\n";
            Assertions.assertEquals(Formatter.format(code, name), code, name + " is not formatted");
            String compiled = run(BabbleScriptEngine.Mode.COMPILE, name, code);
            Assertions.assertEquals(
                    compiled, run(BabbleScriptEngine.Mode.BABBLEBABBLE, name, code), name);
        }
    }
}
