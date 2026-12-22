package org.babblelang.tests;

import javax.script.ScriptContext;
import javax.script.SimpleScriptContext;
import org.babblelang.compiler.BabbleCompiler;
import org.babblelang.diagnostics.DiagnosticRenderer;
import org.babblelang.diagnostics.SourceLookup;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.DiagnosticScriptException;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Runtime diagnostic parity tests for {@code E06xx} cases whose column span legitimately differs
 * between the AST interpreter and compiled JVM modes (see {@code
 * debug/runtime_errors_and_locals.batest.md}).
 */
public class RuntimeDiagnosticsParityTestCase {

    private static final String NEGATIVE_ARRAY_SIZE_SOURCE =
            """
            def n = -3
            def a = array of int (n)
            """;

    private static String evalAndRender(String mode, int optLevel) {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, mode);
        if ("compile".equals(mode)) {
            engine.put(BabbleCompiler.OPT_LEVEL, optLevel);
        }
        ScriptContext context = new SimpleScriptContext();
        context.setBindings(engine.createBindings(), ScriptContext.ENGINE_SCOPE);
        DiagnosticScriptException thrown =
                Assertions.assertThrows(
                        DiagnosticScriptException.class,
                        () -> engine.eval(NEGATIVE_ARRAY_SIZE_SOURCE, context));
        Assertions.assertFalse(
                thrown.diagnostics().isEmpty(),
                "expected non-empty diagnostics for mode=" + mode + " O" + optLevel);
        return DiagnosticRenderer.renderAll(
                thrown.diagnostics(),
                SourceLookup.single("<input>", NEGATIVE_ARRAY_SIZE_SOURCE),
                DiagnosticRenderer.Options.RICH_PLAIN);
    }

    @Test
    public void negativeArraySizeDiagnosticAcrossModes() {
        String expectedInterpret =
                """
                error[E0603]: java.lang.NegativeArraySizeException: -3
                  --> <input>:2:9
                   |
                 2 | def a = array of int (n)
                   |         ^^^^^^^^^^^^^^^^ index out of bounds\
                """;
        String expectedCompiled =
                """
                error[E0603]: java.lang.NegativeArraySizeException: -3
                  --> <input>:2:1
                   |
                 2 | def a = array of int (n)
                   | ^^^^^^^^^^^^^^^^^^^^^^^^ index out of bounds\
                """;
        Assertions.assertEquals(expectedInterpret, evalAndRender("interpret", 1));
        for (int opt : new int[] {0, 1, 2}) {
            Assertions.assertEquals(
                    expectedCompiled,
                    evalAndRender("compile", opt),
                    "mismatch at compile -O" + opt);
        }
    }
}
