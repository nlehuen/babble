package org.babblelang.backend.nativecpp;

import java.io.IOException;
import java.util.Set;
import javax.script.ScriptException;
import org.babblelang.analysis.CompilationTarget;
import org.babblelang.compiler.AotBackend;
import org.babblelang.compiler.AotRequest;
import org.babblelang.compiler.AotResult;

/**
 * {@link AotBackend} service provider for {@link CompilationTarget#NATIVE} and {@link
 * CompilationTarget#NATIVE_NOGC} ({@code BIP050-I1}, {@code BIP050-I5}).
 */
public final class NativeAotBackend implements AotBackend {
    private static final Set<CompilationTarget> TARGETS =
            Set.of(CompilationTarget.NATIVE, CompilationTarget.NATIVE_NOGC);

    @Override
    public Set<CompilationTarget> supportedTargets() {
        return TARGETS;
    }

    @Override
    public AotResult compile(AotRequest request) throws ScriptException, IOException {
        if (request.mode() != AotRequest.Mode.NATIVE_EXECUTABLE
                && request.mode() != AotRequest.Mode.CPP_SOURCE) {
            throw new IllegalArgumentException(
                    "NativeAotBackend does not support mode " + request.mode());
        }
        int moduleCount = NativeAotCompiler.compile(request);
        return AotResult.forNative(moduleCount);
    }
}
