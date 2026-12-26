package org.babblelang.tests;

import org.babblelang.ast.AstFile;
import org.babblelang.engine.impl.Interpreter;
import org.babblelang.parser.AstParser;
import org.babblelang.runtime.jvm.BabbleException;
import org.babblelang.runtime.jvm.Namespace;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * The interpreter tracks the current namespace in a field, entering and leaving scopes as it walks.
 * These tests drive a single Interpreter across two evaluations to check that a failed evaluation
 * leaves it where it started.
 *
 * <p>They cannot go through BabbleTestBase: the engine builds a fresh Interpreter for every script
 * and aborts on the first error, so a leaked scope is invisible from javax.script.
 */
public class InterpreterNamespaceTest {
    private AstFile parse(String code) {
        return AstParser.parse(code);
    }

    /**
     * Evaluates code that must fail, then defines a name and checks it landed in the root
     * namespace. If the failure left the interpreter inside an inner scope, the definition goes
     * there instead and the root never sees it.
     */
    private void assertNamespaceRestored(String failing) {
        Namespace root = new Namespace();
        Interpreter interpreter = new Interpreter(root);

        Assertions.assertThrows(
                BabbleException.class,
                () -> interpreter.evalFile(parse(failing)),
                "expected this snippet to fail: " + failing);

        interpreter.evalFile(parse("def marker = 1"));
        Assertions.assertTrue(
                root.isDeclared("marker"),
                "after the failure the interpreter was still inside an inner scope");
    }

    @Test
    public void testObjectBodyFailureRestoresNamespace() {
        assertNamespaceRestored("def o = (class () ( init ( nosuchname ) ))()");
    }

    @Test
    public void testCallFailureRestoresNamespace() {
        assertNamespaceRestored("def f = fn () -> ( nosuchname ); f()");
    }

    @Test
    public void testParameterBindingFailureRestoresNamespace() {
        assertNamespaceRestored("def f = fn (a) -> ( a ); f()");
    }
}
