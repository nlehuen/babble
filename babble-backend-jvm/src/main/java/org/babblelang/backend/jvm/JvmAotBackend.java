package org.babblelang.backend.jvm;

import java.io.IOException;
import java.util.Set;
import javax.script.ScriptException;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.compiler.AotBackend;
import org.babblelang.compiler.AotRequest;
import org.babblelang.compiler.AotResult;

/** {@link AotBackend} SPI provider for JVM JAR and class-directory builds ({@code BIP055-D2}). */
public final class JvmAotBackend implements AotBackend {
    private static final Set<CompilationTarget> TARGETS = Set.of(CompilationTarget.JVM);

    @Override
    public Set<CompilationTarget> supportedTargets() {
        return TARGETS;
    }

    @Override
    public AotResult compile(AotRequest request) throws ScriptException, IOException {
        return JvmAotCompiler.compile(request);
    }
}
