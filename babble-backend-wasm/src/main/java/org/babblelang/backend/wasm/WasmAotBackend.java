package org.babblelang.backend.wasm;

import java.io.IOException;
import java.util.Set;
import javax.script.ScriptException;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.compiler.AotBackend;
import org.babblelang.compiler.AotRequest;
import org.babblelang.compiler.AotResult;

/** {@link AotBackend} SPI provider for WebAssembly 3.0 builds ({@code BIP055-D2}). */
public final class WasmAotBackend implements AotBackend {
    private static final Set<CompilationTarget> TARGETS =
            Set.of(CompilationTarget.WASM_JS, CompilationTarget.WASM_BARE);

    @Override
    public Set<CompilationTarget> supportedTargets() {
        return TARGETS;
    }

    @Override
    public AotResult compile(AotRequest request) throws ScriptException, IOException {
        if (request.mode() != AotRequest.Mode.WASM_MODULE) {
            throw new IllegalArgumentException(
                    "WasmAotBackend does not support mode " + request.mode());
        }
        int modules =
                WasmAotCompiler.compile(
                        request.mainScript(),
                        request.sourceRoot(),
                        request.outputPath(),
                        request.target(),
                        request.context(),
                        request.optLevel(),
                        request.debug(),
                        request.embedSourcesContent(),
                        request.wasmOpt(),
                        request.gpuMode(),
                        request.searchPaths(),
                        request.allowStdOverride(),
                        request.targetClassLoader());
        return AotResult.forWasm(modules);
    }
}
