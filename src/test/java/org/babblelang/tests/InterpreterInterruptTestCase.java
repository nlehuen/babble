package org.babblelang.tests;

import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.ExecutionInterruptedError;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * The interpreter's cooperative cancellation ({@code BIP041-D7}): once its thread is interrupted, a
 * loop stops with {@link ExecutionInterruptedError}, which a Babble {@code catch} cannot swallow.
 * {@code -crib}'s timeout watchdog relies on it; a {@code .batest.md} case cannot interrupt the
 * thread that runs it.
 */
public class InterpreterInterruptTestCase {

    @Test
    public void testInterruptedLoopStopsWithAnUncatchableError() {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) new BabbleScriptEngineFactory().getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, "interpret");
        Thread.currentThread().interrupt();
        try {
            Assertions.assertThrows(
                    ExecutionInterruptedError.class,
                    () ->
                            engine.eval(
                                    "var n = 0\n"
                                            + "for i in 0..<10 then ( try ( n += 1 ) catch e then ( n = 0 ) )\n"));
        } finally {
            // Clear the flag so the worker thread runs the next test normally.
            Thread.interrupted();
        }
        Assertions.assertFalse(Thread.currentThread().isInterrupted());
    }
}
