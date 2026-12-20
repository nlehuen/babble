package org.babblelang.engine.impl;

import java.util.List;
import javax.script.ScriptException;
import org.babblelang.analysis.ScopeAnalysis;
import org.babblelang.common.SourceSpan;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.engine.BabbleScript;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.DiagnosticScriptException;
import org.babblelang.engine.EngineDiagnostics;
import org.babblelang.parser.BabbleParser;
import org.babblelang.runtime.jvm.ArraySupport;
import org.babblelang.runtime.jvm.ScriptRuntime;

/** A script run by the interpreter. */
public class BabbleCompiledScript extends BabbleScript {
    private final BabbleParser.FileContext file;
    private final ScopeAnalysis scopes;
    private final String sourceName;

    public BabbleCompiledScript(
            BabbleScriptEngine engine,
            BabbleParser.FileContext file,
            ScopeAnalysis scopes,
            String sourceName) {
        super(engine);
        this.file = file;
        this.scopes = scopes;
        this.sourceName = sourceName;
    }

    @Override
    public String[] exports() {
        return scopes.exports();
    }

    @Override
    public Object eval(ScriptRuntime runtime) throws ScriptException {
        Interpreter interpreter = new Interpreter(runtime, scopes, sourceName);
        InterpreterState prev = interpreter.pushState(runtime.root());
        try {
            return ScriptRuntime.with(
                    runtime,
                    () -> {
                        InterpreterFrames prevFrames = InterpreterFrames.enter(true);
                        InterpreterFrames.push(interpreter, "<module>");
                        try {
                            return interpreter.visitFile(file);
                        } catch (Error e) {
                            InterpreterFrames.recordFailure(e);
                            throw e;
                        } catch (Throwable t) {
                            InterpreterFrames.FailureSnapshot snap =
                                    InterpreterFrames.consumeFailure(t, interpreter);
                            SourceSpan span = snap.span();
                            Diagnostic diag = EngineDiagnostics.runtimeDiagnostic(t, span);
                            throw new DiagnosticScriptException(
                                    ArraySupport.formatThrowable(t),
                                    span.sourceName(),
                                    span.line(),
                                    List.of(diag),
                                    snap.frames());
                        } finally {
                            InterpreterFrames.pop();
                            InterpreterFrames.leave(prevFrames);
                        }
                    });
        } finally {
            interpreter.popState(prev);
            BabbleScriptEngine.flush(runtime.writer());
        }
    }
}
