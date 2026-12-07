package org.babblelang.engine;

import java.util.List;
import javax.script.ScriptEngine;
import javax.script.ScriptEngineFactory;

public class BabbleScriptEngineFactory implements ScriptEngineFactory {
    public static final BabbleScriptEngineFactory INSTANCE = new BabbleScriptEngineFactory();

    @Override
    public String getEngineName() {
        return "Babble";
    }

    @Override
    public String getEngineVersion() {
        return "0.1";
    }

    @Override
    public List<String> getExtensions() {
        return List.of("ba");
    }

    @Override
    public List<String> getMimeTypes() {
        return List.of("application/x-babble");
    }

    @Override
    public List<String> getNames() {
        return List.of("babble");
    }

    @Override
    public String getLanguageName() {
        return "Babble";
    }

    @Override
    public String getLanguageVersion() {
        return "0.1";
    }

    @Override
    public Object getParameter(String key) {
        return null;
    }

    @Override
    public String getMethodCallSyntax(String obj, String m, String... args) {
        return obj + '.' + m + '(' + String.join(",", args) + ')';
    }

    @Override
    public String getOutputStatement(String toDisplay) {
        return "print(" + toDisplay + ")";
    }

    @Override
    public String getProgram(String... statements) {
        return String.join("\n", statements);
    }

    @Override
    public ScriptEngine getScriptEngine() {
        return new BabbleScriptEngine(this);
    }
}
