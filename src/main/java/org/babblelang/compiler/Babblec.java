package org.babblelang.compiler;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import javax.script.ScriptContext;
import javax.script.ScriptException;
import org.babblelang.analysis.CompilationTarget;
import org.babblelang.backend.jvm.JvmAotCompiler;
import org.babblelang.backend.wasm.WasmAotCompiler;
import org.babblelang.runtime.jvm.ProgramIndex;

/**
 * Target-neutral {@code babblec} ahead-of-time compilation facade: dispatches JVM JAR builds to
 * {@link JvmAotCompiler} ({@code org.babblelang.backend.jvm}) and WebAssembly 3.0 builds to {@link
 * WasmAotCompiler} ({@code org.babblelang.backend.wasm}).
 */
public final class Babblec {
    private Babblec() {}

    /** Compiles a Babble program ahead of time into a standalone JVM jar. */
    public static ProgramIndex compile(Path main, Path root, Path jar, ScriptContext context)
            throws ScriptException, IOException {
        return JvmAotCompiler.compile(main, root, jar, context);
    }

    /** Compiles a Babble program ahead of time into a standalone JVM jar at {@code optLevel}. */
    public static ProgramIndex compile(
            Path main, Path root, Path jar, ScriptContext context, Integer optLevel)
            throws ScriptException, IOException {
        return JvmAotCompiler.compile(main, root, jar, context, optLevel);
    }

    /**
     * Compiles a Babble program ahead of time into a standalone JVM jar at {@code optLevel} with
     * optional debug local-variable retention ({@code -dbg}).
     */
    public static ProgramIndex compile(
            Path main, Path root, Path jar, ScriptContext context, Integer optLevel, boolean debug)
            throws ScriptException, IOException {
        return JvmAotCompiler.compile(main, root, jar, context, optLevel, debug);
    }

    /**
     * Compiles a Babble program ahead of time into a standalone JVM jar with optional {@code
     * babble.path} search roots and stdlib override toggle ({@code BIP051-I1}).
     */
    public static ProgramIndex compile(
            Path main,
            Path root,
            Path jar,
            ScriptContext context,
            Integer optLevel,
            boolean debug,
            List<Path> searchPath,
            Boolean allowStdOverride)
            throws ScriptException, IOException {
        return JvmAotCompiler.compile(
                main, root, jar, context, optLevel, debug, searchPath, allowStdOverride);
    }

    /**
     * Compiles a Babble program ahead of time to a WebAssembly 3.0 {@code .wasm} module (plus
     * sibling {@code .mjs} loader on {@code wasm-js}) ({@code BIP025-I1}).
     *
     * @return the number of linked modules compiled into the output binary
     */
    public static int compileWasm(
            Path main,
            Path root,
            Path outWasm,
            CompilationTarget target,
            ScriptContext context,
            Integer optLevel,
            boolean wasmOpt)
            throws ScriptException, IOException {
        return WasmAotCompiler.compile(main, root, outWasm, target, context, optLevel, wasmOpt);
    }

    /**
     * Compiles a Babble program ahead of time to a WebAssembly 3.0 {@code .wasm} module with
     * optional {@code babble.path} search roots and stdlib override toggle ({@code BIP051-I1}).
     */
    public static int compileWasm(
            Path main,
            Path root,
            Path outWasm,
            CompilationTarget target,
            ScriptContext context,
            Integer optLevel,
            boolean wasmOpt,
            List<Path> searchPath,
            Boolean allowStdOverride)
            throws ScriptException, IOException {
        return WasmAotCompiler.compile(
                main,
                root,
                outWasm,
                target,
                context,
                optLevel,
                wasmOpt,
                searchPath,
                allowStdOverride);
    }
}
