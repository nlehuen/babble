package org.babblelang.compiler;

import java.util.List;
import org.babblelang.engine.BabbleScript;
import org.babblelang.engine.BabbleScriptEngine;

/**
 * {@link java.util.ServiceLoader} SPI for in-process JVM bytecode compilation ({@code BIP055-D2}).
 *
 * <p>Implemented by {@code babble-backend-jvm} so {@code babble-core} never imports {@code
 * org.babblelang.backend.jvm}.
 */
public interface JvmScriptBackend {
    /** Returns the internal JVM class name for a module key, or a fresh script name if null. */
    String internalNameFor(String moduleKey);

    default String internalNameFor(
            String moduleKey, org.babblelang.analysis.typed.TypedProgramTree tree) {
        return internalNameFor(moduleKey);
    }

    /**
     * Emits, verifies (when enabled), and loads JVM bytecode from an already-optimized HIR module.
     */
    BabbleScript compile(
            BabbleScriptEngine engine,
            BabbleCompiler.HirPipelineResult hirRes,
            String sourceName,
            String moduleKey,
            String sourceFileOverride,
            List<ClassLoader> dependencyLoaders);
}
