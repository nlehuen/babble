package org.babblelang.compiler;

import java.io.IOException;
import java.util.Set;
import javax.script.ScriptException;
import org.babblelang.analysis.model.CompilationTarget;

/**
 * {@link java.util.ServiceLoader} SPI for ahead-of-time compilation backends ({@code BIP055-D2}).
 *
 * <p>Implemented by {@code babble-backend-jvm} (for {@link CompilationTarget#JVM}) and {@code
 * babble-backend-wasm} (for {@link CompilationTarget#WASM_JS} and {@link
 * CompilationTarget#WASM_BARE}).
 */
public interface AotBackend {
    /** The compilation targets supported by this backend. */
    Set<CompilationTarget> supportedTargets();

    /** Executes the requested ahead-of-time compilation. */
    AotResult compile(AotRequest request) throws ScriptException, IOException;
}
