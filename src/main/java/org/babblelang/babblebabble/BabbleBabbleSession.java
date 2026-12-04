package org.babblelang.babblebabble;

import javax.script.ScriptException;

/** Persistent REPL/script session backed by {@code babblebabble/session.ba} ({@code BIP035-P4}). */
public final class BabbleBabbleSession implements AutoCloseable {
    private final BabbleBabbleHost.CompiledHost host;
    private final Object sessionHandle;
    private boolean closed;

    BabbleBabbleSession(BabbleBabbleHost.CompiledHost host, Object sessionHandle) {
        this.host = host;
        this.sessionHandle = sessionHandle;
    }

    public Object eval(String source, String sourceName) throws ScriptException {
        if (closed) {
            throw new IllegalStateException("BabbleBabbleSession is closed");
        }
        return BabbleBabbleHost.evalSessionInput(host, sessionHandle, source, sourceName);
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            BabbleBabbleHost.closeSessionHandle(host, sessionHandle);
        }
    }
}
