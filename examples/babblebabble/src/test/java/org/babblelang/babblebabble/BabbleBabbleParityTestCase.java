package org.babblelang.babblebabble;

import java.io.StringWriter;
import javax.script.ScriptContext;
import javax.script.ScriptException;
import javax.script.SimpleScriptContext;
import org.babblelang.crib.CribMode;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.BabbleSession;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * End-to-end tests for {@link BabbleScriptEngine.Mode#BABBLEBABBLE}, {@link BabbleBabbleHost} and
 * portable {@code std/...} execution ({@code BIP035-I4}). Parity on the {@code .batest.md} corpus
 * is the {@code interpreter-babble-jvm-o2} engine's ({@link BabbleBabbleJvmEngineTestCase}, {@code
 * BIP067}).
 */
public class BabbleBabbleParityTestCase {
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
}
