package org.babblelang.tests;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.script.Compilable;
import javax.script.CompiledScript;
import javax.script.ScriptException;
import javax.script.SimpleBindings;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Evaluating one {@link CompiledScript} several times, one after the other and concurrently: each
 * evaluation sees its own top-level state, as a fresh interpretation would. A {@code record},
 * {@code class} or {@code enum} whose {@code BabbleClass} the compiler hoists to {@code
 * $babble$class$static} is shared by every evaluation, so it must not keep the first evaluation's
 * namespace when that namespace holds per-evaluation values ({@code BIP065-D5}). {@code .batest.md}
 * specs evaluate each program once, so they cannot observe this.
 */
public class CompiledScriptReuseTestCase {
    private static CompiledScript compile(String src) throws ScriptException {
        return ((Compilable) BabbleScriptEngineFactory.INSTANCE.getScriptEngine()).compile(src);
    }

    private static Object eval(CompiledScript script) throws ScriptException {
        return script.eval(new SimpleBindings());
    }

    /**
     * Evaluates {@code src} twice in a row, then 8 times on 4 threads: each must give {@code
     * expected}.
     */
    private static void assertEveryEvaluation(Object expected, String src) throws Exception {
        CompiledScript script = compile(src);
        Assertions.assertEquals(expected, eval(script), "first evaluation");
        Assertions.assertEquals(expected, eval(script), "second evaluation");
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<Object>> results = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                results.add(pool.submit(() -> eval(script)));
            }
            for (Future<Object> result : results) {
                Assertions.assertEquals(expected, result.get(), "concurrent evaluation");
            }
        } finally {
            pool.shutdown();
        }
    }

    @Test
    public void recordMethodsUseTheirEvaluationsMutableTopLevelObject() throws Exception {
        assertEveryEvaluation(
                "1 2",
                """
                def log: mut java.util.List of string = java.util.ArrayList()
                def Rec = record (x: int) (
                    def add = fn io (): int -> (log.add(string(this.x)); log.size())
                )
                discard(Rec(1).add())
                string(log.size()) + " " + string(Rec(2).add())
                """);
    }

    @Test
    public void classMethodsReadTheirEvaluationsVolatileTopLevelDef() throws Exception {
        assertEveryEvaluation(
                true,
                """
                def stamp: long = java.lang.System.nanoTime()
                def Cls = class (def x: int) (
                    def get = fn volatile (): long -> (stamp + long(this.x))
                )
                Cls(0).get() == stamp
                """);
    }

    @Test
    public void classStaticListIsPerEvaluation() throws Exception {
        assertEveryEvaluation(
                "1 1",
                """
                def C = class () () static (
                    def log: mut java.util.List of string = java.util.ArrayList()
                )
                def R = record (x: int) (def add = fn io (): int -> (C.log.add("x"); C.log.size()))
                string(R(1).add()) + " " + string(C.log.size())
                """);
    }

    @Test
    public void enumStaticMethodsUseTheirEvaluationsTopLevelVar() throws Exception {
        assertEveryEvaluation(
                "1 2 2",
                """
                var hits = 0
                def E = enum (def A; def B) static (
                    def bump = fn io (): int -> (hits += 1; hits)
                )
                string(E.bump()) + " " + string(E.bump()) + " " + string(hits)
                """);
    }

    @Test
    public void enumInstanceMethodsReadTheirEvaluationsVolatileTopLevelDef() throws Exception {
        assertEveryEvaluation(
                true,
                """
                def stamp: long = java.lang.System.nanoTime()
                def E = enum (def A; def B
                    def get = fn volatile (): long -> (stamp + long(this.ordinal))
                )
                E.A.get() == stamp and E.B.get() == stamp + 1L
                """);
    }

    @Test
    public void enumBackingValuesFromVolatileTopLevelDefArePerEvaluation() throws Exception {
        assertEveryEvaluation(
                true,
                """
                def stamp: long = java.lang.System.nanoTime()
                def E = enum of long (
                    def A = stamp
                    def B = A.value + 1L
                )
                E.A.value == stamp and E.B.value == stamp + 1L and E.fromValue(stamp + 1L) == E.B
                """);
    }

    @Test
    public void enumStaticBlockRunsOnEveryEvaluation() throws Exception {
        assertEveryEvaluation(
                1,
                """
                def log: mut java.util.List of string = java.util.ArrayList()
                def E = enum (def A) static (
                    log.add("init")
                )
                log.size()
                """);
    }
}
