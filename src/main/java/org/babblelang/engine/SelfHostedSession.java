package org.babblelang.engine;

import javax.script.ScriptException;

/**
 * Persistent interactive session backed by a self-hosted interpreter ({@link
 * SelfHostedEngineBackend}, {@code BIP055-D2}).
 */
public interface SelfHostedSession extends AutoCloseable {
    /** Evaluates an input snippet inside this persistent session. */
    Object eval(String source, String sourceName) throws ScriptException;

    @Override
    default void close() {}
}
