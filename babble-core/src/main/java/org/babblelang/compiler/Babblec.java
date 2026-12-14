package org.babblelang.compiler;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;
import java.util.Set;
import javax.script.ScriptContext;
import javax.script.ScriptException;
import org.babblelang.analysis.CompilationTarget;
import org.babblelang.runtime.jvm.ProgramIndex;

/**
 * Target-neutral {@code babblec} ahead-of-time compilation facade: dispatches compilation requests
 * to registered {@link AotBackend} providers via {@link ServiceLoader} ({@code BIP055-D2}).
 */
public final class Babblec {
    private Babblec() {}

    /** Dispatches an arbitrary {@link AotRequest} to the {@link AotBackend} for its target. */
    public static AotResult compile(AotRequest request) throws ScriptException, IOException {
        AotBackend backend = findBackend(request.target());
        return backend.compile(request);
    }

    private static AotBackend findBackend(CompilationTarget target) throws ScriptException {
        ClassLoader cl = Babblec.class.getClassLoader();
        for (AotBackend backend : ServiceLoader.load(AotBackend.class, cl)) {
            if (backend.supportedTargets().contains(target)) {
                return backend;
            }
        }
        ClassLoader tccl = Thread.currentThread().getContextClassLoader();
        if (tccl != null && tccl != cl) {
            for (AotBackend backend : ServiceLoader.load(AotBackend.class, tccl)) {
                if (backend.supportedTargets().contains(target)) {
                    return backend;
                }
            }
        }
        throw new ScriptException("No AOT backend on the classpath supports target " + target);
    }

    /** Compiles a Babble program ahead of time into a standalone JVM jar. */
    public static ProgramIndex compile(Path main, Path root, Path jar, ScriptContext context)
            throws ScriptException, IOException {
        return compile(main, root, jar, context, null);
    }

    /** Compiles a Babble program ahead of time into a standalone JVM jar at {@code optLevel}. */
    public static ProgramIndex compile(
            Path main, Path root, Path jar, ScriptContext context, Integer optLevel)
            throws ScriptException, IOException {
        return compile(main, root, jar, context, optLevel, false);
    }

    /**
     * Compiles a Babble program ahead of time into a standalone JVM jar at {@code optLevel} with
     * optional debug local-variable retention ({@code -dbg}).
     */
    public static ProgramIndex compile(
            Path main, Path root, Path jar, ScriptContext context, Integer optLevel, boolean debug)
            throws ScriptException, IOException {
        return compile(main, root, jar, context, optLevel, debug, null, null);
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
        return compile(
                        AotRequest.standaloneJar(
                                main,
                                root,
                                jar,
                                context,
                                optLevel,
                                debug,
                                searchPath,
                                allowStdOverride,
                                null))
                .programIndex();
    }

    /**
     * Compiles a directory of {@code .ba} modules into loose {@code .class} files and {@code
     * babble/modules.index} under {@code outputDirectory} ({@code BIP055} §4.3).
     */
    public static AotResult compileDirectory(
            Path sourceRoot,
            Path outputDirectory,
            List<String> sourceFiles,
            String mainModuleKey,
            ScriptContext context,
            Integer optLevel,
            boolean debug,
            Boolean verify,
            List<Path> searchPaths,
            Boolean allowStdOverride,
            ClassLoader targetClassLoader,
            Set<String> modulesToEmit)
            throws ScriptException, IOException {
        return compile(
                AotRequest.classDirectory(
                        sourceRoot,
                        outputDirectory,
                        sourceFiles,
                        mainModuleKey,
                        context,
                        optLevel,
                        debug,
                        verify,
                        searchPaths,
                        allowStdOverride,
                        targetClassLoader,
                        modulesToEmit));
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
        return compileWasm(main, root, outWasm, target, context, optLevel, wasmOpt, null, null);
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
        return compileWasm(
                main,
                root,
                outWasm,
                target,
                context,
                optLevel,
                false,
                true,
                wasmOpt,
                searchPath,
                allowStdOverride);
    }

    /**
     * Compiles a Babble program ahead of time to a WebAssembly 3.0 {@code .wasm} module with
     * explicit {@code -dbg} and {@code embedSourcesContent} options ({@code BIP062-D9}).
     */
    public static int compileWasm(
            Path main,
            Path root,
            Path outWasm,
            CompilationTarget target,
            ScriptContext context,
            Integer optLevel,
            boolean debug,
            boolean embedSourcesContent,
            boolean wasmOpt,
            List<Path> searchPath,
            Boolean allowStdOverride)
            throws ScriptException, IOException {
        return compile(
                        AotRequest.wasmModule(
                                target,
                                main,
                                root,
                                outWasm,
                                context,
                                optLevel,
                                debug,
                                embedSourcesContent,
                                wasmOpt,
                                searchPath,
                                allowStdOverride))
                .moduleCount();
    }

    /**
     * Compiles a Babble program ahead of time to a native Cosmopolitan APE / host executable or
     * restricted C++17 source bundle ({@code --emit-cpp}) ({@code BIP050-I1}).
     *
     * @return the number of linked modules compiled into the output
     */
    public static int compileNative(
            Path main,
            Path root,
            Path outputPath,
            boolean emitCpp,
            ScriptContext context,
            Integer optLevel,
            boolean debug,
            boolean embedSourcesContent,
            List<Path> searchPath,
            Boolean allowStdOverride,
            AotRequest.NativeOptions nativeOptions)
            throws ScriptException, IOException {
        return compileNative(
                CompilationTarget.NATIVE,
                main,
                root,
                outputPath,
                emitCpp,
                context,
                optLevel,
                debug,
                embedSourcesContent,
                searchPath,
                allowStdOverride,
                nativeOptions);
    }

    /**
     * Compiles a Babble program ahead of time for {@link CompilationTarget#NATIVE} or {@link
     * CompilationTarget#NATIVE_NOGC} ({@code BIP050-I1}, {@code BIP050-I5}).
     */
    public static int compileNative(
            CompilationTarget target,
            Path main,
            Path root,
            Path outputPath,
            boolean emitCpp,
            ScriptContext context,
            Integer optLevel,
            boolean debug,
            boolean embedSourcesContent,
            List<Path> searchPath,
            Boolean allowStdOverride,
            AotRequest.NativeOptions nativeOptions)
            throws ScriptException, IOException {
        return compile(
                        AotRequest.nativeTarget(
                                target,
                                main,
                                root,
                                outputPath,
                                emitCpp,
                                context,
                                optLevel,
                                debug,
                                embedSourcesContent,
                                searchPath,
                                allowStdOverride,
                                nativeOptions))
                .moduleCount();
    }
}
