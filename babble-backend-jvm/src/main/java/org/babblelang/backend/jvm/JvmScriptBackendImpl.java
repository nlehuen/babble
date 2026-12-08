package org.babblelang.backend.jvm;

import java.util.List;
import org.babblelang.compiler.BabbleCompiler;
import org.babblelang.compiler.JvmScriptBackend;
import org.babblelang.engine.BabbleScript;
import org.babblelang.engine.BabbleScriptEngine;

/** {@link JvmScriptBackend} SPI provider backed by {@link JvmCompiler} ({@code BIP055-D2}). */
public final class JvmScriptBackendImpl implements JvmScriptBackend {
    @Override
    public String internalNameFor(String moduleKey) {
        return JvmCompiler.internalNameFor(moduleKey);
    }

    @Override
    public String internalNameFor(
            String moduleKey, org.babblelang.analysis.typed.TypedProgramTree tree) {
        return JvmCompiler.internalNameFor(moduleKey, tree);
    }

    @Override
    public BabbleScript compile(
            BabbleScriptEngine engine,
            BabbleCompiler.HirPipelineResult hirRes,
            String sourceName,
            String moduleKey,
            String sourceFileOverride,
            List<ClassLoader> dependencyLoaders) {
        return JvmCompiler.compile(
                engine, hirRes, sourceName, moduleKey, sourceFileOverride, dependencyLoaders);
    }
}
