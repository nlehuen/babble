package org.babblelang.tests;

import java.io.StringWriter;
import java.util.stream.Stream;
import org.babblelang.compiler.BabbleCompiler;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * What compiled code cannot differentiate ({@code BIP107-D7}). The compiler writes a derivative
 * before the program runs, so it has to know the function. The interpreter differentiates while the
 * program runs and accepts these programs, so they cannot be specs, on which all engines agree.
 */
class AutogradCompilerLimitsTestCase {

    static Stream<Arguments> programs() {
        return Stream.of(
                Arguments.of(
                        "The gradient of a function parameter",
                        """
                            def slope = fn (g: fn (double): double, x: double) -> (ag.grad(g, x))
                            println(slope(fn (y: double) -> (y * y), 2.0))
                        """,
                        "Cannot tell which function is differentiated at line 2"),
                Arguments.of(
                        "The forward derivative of a function parameter",
                        """
                            def slope = fn (g: fn (double): double, x: double) -> (ag.jvp(g, x, 1.0))
                            println(slope(fn (y: double) -> (y * y), 2.0))
                        """,
                        "Cannot tell which function is differentiated at line 2"),
                Arguments.of(
                        "A call of a function parameter",
                        """
                            def slope = fn (g: fn (double): double) -> (ag.grad(fn (x: double) -> (g(x) * x), 2.0))
                            println(slope(fn (y: double) -> (y * y)))
                        """,
                        "Cannot differentiate a call of an unknown function at line 2"),
                Arguments.of(
                        "Forwards, a call of a function parameter",
                        """
                            def slope = fn (g: fn (double): double) -> (ag.jvp(fn (x: double) -> (g(x) * x), 2.0, 1.0))
                            println(slope(fn (y: double) -> (y * y)))
                        """,
                        "Cannot differentiate a call of an unknown function at line 2"),
                Arguments.of(
                        "The checkpoint of a function parameter",
                        """
                            def slope = fn (g: fn (double): double) -> (ag.grad(fn (x: double) -> (ag.checkpoint(g, x)), 2.0))
                            println(slope(fn (y: double) -> (y * y)))
                        """,
                        "Cannot tell which function is differentiated at line 2"),
                Arguments.of(
                        "A custom rule from a function parameter",
                        """
                            def slope = fn (back: fn (double, double): double) -> (
                                ag.grad(fn (x: double) -> (ag.customVjp(x, fn (v: double) -> (tuple(v, v)), back)), 2.0)
                            )
                            println(slope(fn (r: double, dy: double) -> (dy)))
                        """,
                        "Cannot tell which function is differentiated at line 3"),
                Arguments.of(
                        "A function that calls its own derivative",
                        """
                            def f = fn (x: double): double -> (if x > 2.0 then (x) else (x * ag.grad(f, x + 1.0)))
                            println(f(1.0))
                        """,
                        "Cannot differentiate a function that calls its own derivative at line 2"),
                Arguments.of(
                        "A try expression",
                        """
                            def f = fn (x: double) -> (
                                try (if x > 5.0 then (throw exception("no")) else (x * x)) catch (0.0)
                            )
                            println(ag.grad(f, 2.0))
                        """,
                        "Cannot differentiate try/catch at line 3"),
                Arguments.of(
                        "Backwards, an early return",
                        """
                            def f = fn (x: double): double -> (
                                if x > 1.0 then (return x * x)
                                x * 3.0
                            )
                            println(ag.grad(f, 2.0))
                        """,
                        "Cannot differentiate a function that returns early at line 6; use if and else instead"),
                Arguments.of(
                        "A pattern with a rest",
                        """
                            def f = fn (x: double) -> (
                                match list(x, x * x) case is list(def a, ...def r) then (a * r.size()) else (0.0)
                            )
                            println(ag.grad(f, 2.0))
                        """,
                        "Cannot differentiate a match with a rest pattern at line 3"),
                Arguments.of(
                        "A call that writes to its parameter",
                        """
                            def put = fn (a: mut array of double, x: double) -> (a.set(0, x); ())
                            def f = fn (x: double): double -> (
                                def a = array of double (1)
                                put(a, x)
                                a.at(0) * x
                            )
                            println(ag.grad(f, 2.0))
                        """,
                        "Cannot differentiate a call of a function that changes its parameters at line 5"),
                Arguments.of(
                        "A safe call on a list",
                        """
                            def f = fn (x: double): double -> (
                                def l: (list of double)? = (if x > 1.0 then (list(x)) else (null))
                                (l?.get(0) otherwise 0.0) * x
                            )
                            println(ag.grad(f, 2.0))
                        """,
                        "Cannot differentiate a call of an unknown function at line 4"),
                Arguments.of(
                        "A function over any tree, passed as a value",
                        """
                            def nn = import("std/nn")
                            def app = fn (norm: fn (list of double): double) -> (norm(list(3.0, 4.0)))
                            println(app(nn.globalNorm))
                        """,
                        "Call globalNorm by its name: compiled code has to know the type of the tree"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("programs")
    void onlyTheInterpreterAcceptsIt(String name, String program, String message) {
        String source = "def ag = import(\"std/autograd\")\n" + program;
        Assertions.assertDoesNotThrow(() -> eval(source, "interpret", 0));
        for (int optLevel = 0; optLevel <= 2; optLevel++) {
            int level = optLevel;
            Exception e =
                    Assertions.assertThrows(
                            Exception.class, () -> eval(source, "compile", level), name);
            Assertions.assertTrue(e.getMessage().contains(message), e.getMessage());
        }
    }

    private static void eval(String source, String mode, int optLevel) throws Exception {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, mode);
        engine.put(BabbleCompiler.OPT_LEVEL, optLevel);
        engine.getContext().setWriter(new StringWriter());
        engine.eval(source);
    }
}
