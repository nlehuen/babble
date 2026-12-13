package org.babblelang.tests;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.script.Bindings;
import javax.script.Compilable;
import javax.script.CompiledScript;
import javax.script.ScriptEngine;
import javax.script.ScriptException;
import javax.script.SimpleBindings;
import org.babblelang.backend.jvm.CompiledBabbleScript;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.MapModuleSource;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Opcodes;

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

    private static CompiledScript compileWithModules(String src, Map<String, String> modules)
            throws ScriptException {
        ScriptEngine engine = BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        MapModuleSource source = new MapModuleSource();
        modules.forEach(source::put);
        engine.put(BabbleScriptEngine.MODULE_SOURCE, source);
        return ((Compilable) engine).compile(src);
    }

    private static Object eval(CompiledScript script) throws ScriptException {
        return script.eval(new SimpleBindings());
    }

    /**
     * Evaluates {@code src} twice in a row, then 8 times on 4 threads: each must give {@code
     * expected}.
     */
    private static void assertEveryEvaluation(Object expected, String src) throws Exception {
        assertEveryEvaluation(expected, compile(src));
    }

    private static void assertEveryEvaluation(Object expected, CompiledScript script)
            throws Exception {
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

    @Test
    public void importedHermeticModulePerEvaluationExportsStayIsolatedAcrossEvaluations()
            throws Exception {
        CompiledScript script =
                compileWithModules(
                        """
                        def s = import("state.ba")
                        def LogUser = record (x: int) (
                            def push = fn io (): int -> (s.log.add(string(this.x)); s.log.size())
                        )
                        def CounterUser = record () (
                            def next = fn io (): int -> (s.bump())
                        )
                        def SentinelUser = record () (
                            def getObj = fn () -> (s.sentinel)
                        )
                        def ModIdentityUser = record () (
                            def getMod = fn () -> (s)
                        )
                        string(LogUser(1).push()) + " " + string(s.log.size()) +
                            " " + string(CounterUser().next()) +
                            " " + string(same(SentinelUser().getObj(), s.sentinel)) +
                            " " + string(same(ModIdentityUser().getMod(), import("state.ba")))
                        """,
                        Map.of(
                                "state.ba",
                                """
                                var count = 0
                                export def log: mut java.util.List of string = java.util.ArrayList()
                                export def bump = fn io (): int -> (count += 1; count)
                                export def sentinel = object (def tag = fn (): int -> (7))
                                export def Sized = interface (def measure: fn (): double)
                                export def Pt = record (x: double, y: double) implements Sized (
                                    def measure = fn (): double -> (this.x + this.y)
                                )
                                """));
        assertEveryEvaluation("1 1 1 true true", script);
    }

    @Test
    public void mixedModuleInvariantExportsHoistSingletonWhileSysArgsStaysPerEvaluation()
            throws Exception {
        CompiledScript script =
                compileWithModules(
                        """
                        def math = import("std/math")
                        def sys = import("std/sys")
                        def Rng = import("std/sys").Lcg32
                        def mix = import("mixed.ba")
                        def Pt = import("mixed.ba").Pt

                        def FastVec = record (x: double, y: double) implements mix.Measurable (
                            def measure = fn (): double -> (
                                def rng = Rng(1337)
                                def bonus = if rng.nextInt() != 0 then (1.0) else (0.0)
                                math.sqrt(this.x * this.x + this.y * this.y) + Pt(1.0, 2.0).sum() + bonus
                            )
                        )
                        def CliReader = record () (
                            def first = fn volatile (): string -> (
                                if sys.args.isEmpty() then ("none") else (sys.args.get(0))
                            )
                        )
                        CliReader().first() + ":" + string(int(FastVec(3.0, 4.0).measure()))
                        """,
                        Map.of(
                                "mixed.ba",
                                """
                                export def Measurable = interface (def measure: fn (): double)
                                export def Pt = record (a: double, b: double) (
                                    def sum = fn (): double -> (this.a + this.b)
                                )
                                export def perEvalList: mut java.util.List of string = java.util.ArrayList()
                                """));

        if (script instanceof CompiledBabbleScript compiled) {
            byte[] fastVecBytes =
                    compiled.getClasses().entrySet().stream()
                            .filter(e -> e.getKey().endsWith("/FastVec"))
                            .findFirst()
                            .orElseThrow()
                            .getValue();
            List<String> fields = new ArrayList<>();
            new ClassReader(fastVecBytes)
                    .accept(
                            new ClassVisitor(Opcodes.ASM9) {
                                @Override
                                public FieldVisitor visitField(
                                        int access,
                                        String name,
                                        String descriptor,
                                        String signature,
                                        Object value) {
                                    fields.add(name);
                                    return null;
                                }
                            },
                            ClassReader.SKIP_CODE);
            Assertions.assertEquals(
                    List.of("$babble$class$static", "x", "y"),
                    fields,
                    "FastVec using invariant exports of mixed modules must hoist $babble$class$static");
        }

        Bindings first = new SimpleBindings();
        first.put("args", List.of("alpha"));
        Assertions.assertEquals("alpha:9", script.eval(first));

        Bindings second = new SimpleBindings();
        second.put("args", List.of("beta"));
        Assertions.assertEquals("beta:9", script.eval(second));

        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<String>> futures = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                String tag = "worker-" + i;
                futures.add(
                        pool.submit(() -> {
                            Bindings b = new SimpleBindings();
                            b.put("args", List.of(tag));
                            return tag + "|" + script.eval(b);
                        }));
            }
            for (int i = 0; i < 8; i++) {
                String tag = "worker-" + i;
                Assertions.assertEquals(tag + "|" + tag + ":9", futures.get(i).get());
            }
        } finally {
            pool.shutdown();
        }
    }

    @Test
    public void forwardReferencedTopLevelDefsPreservePreDefinitionTdzAcrossEvaluations()
            throws Exception {
        assertEveryEvaluation(
                "-1.0 -2.0 true",
                """
                def helper = fn (): double -> (math.PI)
                def Early = record () (
                    def direct = fn (): double -> (k)
                    def viaHelper = fn (): double -> (helper())
                )
                def b1 = try (Early().direct()) catch _ then (-1.0)
                def b2 = try (Early().viaHelper()) catch _ then (-2.0)
                def k: double = 4.0
                def math = import("std/math")
                string(b1) + " " + string(b2) + " " + string(Early().direct() == 4.0 and Early().viaHelper() > 3.0)
                """);
    }
}
