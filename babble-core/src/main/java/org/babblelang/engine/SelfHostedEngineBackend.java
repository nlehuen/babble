package org.babblelang.engine;

import java.io.Reader;
import javax.script.CompiledScript;
import javax.script.ScriptContext;
import javax.script.ScriptException;

/**
 * {@link java.util.ServiceLoader} SPI for {@link BabbleScriptEngine.Mode#BABBLEBABBLE} ({@code
 * BIP055-D2}).
 *
 * <p>Implemented by {@code org.babblelang:babblebabble} so {@code babble-core} has no compile-time
 * dependency on {@code org.babblelang.babblebabble}.
 */
public interface SelfHostedEngineBackend {
    /** Compiles a guest script for execution by the self-hosted interpreter. */
    CompiledScript compile(
            BabbleScriptEngine engine, Reader script, String sourceName, ScriptContext context)
            throws ScriptException;

    /** Opens a persistent guest session for {@link BabbleSession}. */
    SelfHostedSession openSession(BabbleScriptEngine engine, ScriptContext context)
            throws ScriptException;
}
