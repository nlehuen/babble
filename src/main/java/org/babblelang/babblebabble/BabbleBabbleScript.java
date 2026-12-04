package org.babblelang.babblebabble;

import javax.script.CompiledScript;
import javax.script.ScriptContext;
import javax.script.ScriptEngine;
import javax.script.ScriptException;
import org.babblelang.engine.BabbleScriptEngine;

/** {@link CompiledScript} backed by {@link BabbleBabbleHost} ({@code BIP035-P4}). */
public final class BabbleBabbleScript extends CompiledScript {
    private final BabbleScriptEngine engine;
    private final String source;
    private final String sourceName;

    BabbleBabbleScript(BabbleScriptEngine engine, String source, String sourceName) {
        this.engine = engine;
        this.source = source;
        this.sourceName = sourceName;
    }

    @Override
    public Object eval(ScriptContext context) throws ScriptException {
        return BabbleBabbleHost.evalSource(engine, source, sourceName, context);
    }

    @Override
    public ScriptEngine getEngine() {
        return engine;
    }
}
