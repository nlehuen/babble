package org.babblelang.babblebabble;

import java.io.Reader;
import javax.script.CompiledScript;
import javax.script.ScriptContext;
import javax.script.ScriptException;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.SelfHostedEngineBackend;
import org.babblelang.engine.SelfHostedSession;

/**
 * {@link SelfHostedEngineBackend} SPI provider delegating {@code Mode.BABBLEBABBLE} to {@link
 * BabbleBabbleHost} ({@code BIP055-D2}).
 */
public final class BabbleBabbleEngineBackend implements SelfHostedEngineBackend {
    @Override
    public CompiledScript compile(
            BabbleScriptEngine engine, Reader script, String sourceName, ScriptContext context)
            throws ScriptException {
        return BabbleBabbleHost.compile(engine, script, sourceName, context);
    }

    @Override
    public SelfHostedSession openSession(BabbleScriptEngine engine, ScriptContext context) {
        return BabbleBabbleHost.openSession(engine, context);
    }
}
