package org.babblelang.compiler;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import javax.script.ScriptContext;
import org.babblelang.analysis.model.CompilationTarget;

/**
 * Immutable ahead-of-time compilation request dispatched through {@link AotBackend} ({@code
 * BIP055-D2}, {@code BIP092-D1}).
 */
public record AotRequest(
        CompilationTarget target,
        Mode mode,
        Path mainScript,
        Path sourceRoot,
        Path outputPath,
        ScriptContext context,
        Integer optLevel,
        boolean debug,
        boolean embedSourcesContent,
        Boolean verify,
        boolean wasmOpt,
        GpuMode gpuMode,
        List<Path> searchPaths,
        Boolean allowStdOverride,
        ClassLoader targetClassLoader,
        List<String> sourceFiles,
        String mainModuleKey,
        Set<String> modulesToEmit) {

    /** Output mode for an AOT compilation request. */
    public enum Mode {
        /** Reproducible, tree-shaken standalone executable JAR ({@code babblec -target jvm}). */
        STANDALONE_JAR,
        /**
         * Loose {@code .class} files and {@code babble/modules.index} under an output directory.
         */
        CLASS_DIRECTORY,
        /** WebAssembly 3.0 {@code .wasm} binary (plus sibling {@code .mjs} for {@code wasm-js}). */
        WASM_MODULE
    }

    public AotRequest {
        gpuMode = gpuMode != null ? gpuMode : GpuMode.NONE;
        searchPaths = searchPaths != null ? List.copyOf(searchPaths) : List.of();
        sourceFiles = sourceFiles != null ? List.copyOf(sourceFiles) : List.of();
        modulesToEmit = modulesToEmit != null ? Set.copyOf(modulesToEmit) : null;
    }

    /** Backwards-compatible constructor defaulting {@code gpuMode} to {@link GpuMode#NONE}. */
    public AotRequest(
            CompilationTarget target,
            Mode mode,
            Path mainScript,
            Path sourceRoot,
            Path outputPath,
            ScriptContext context,
            Integer optLevel,
            boolean debug,
            boolean embedSourcesContent,
            Boolean verify,
            boolean wasmOpt,
            List<Path> searchPaths,
            Boolean allowStdOverride,
            ClassLoader targetClassLoader,
            List<String> sourceFiles,
            String mainModuleKey,
            Set<String> modulesToEmit) {
        this(
                target,
                mode,
                mainScript,
                sourceRoot,
                outputPath,
                context,
                optLevel,
                debug,
                embedSourcesContent,
                verify,
                wasmOpt,
                GpuMode.NONE,
                searchPaths,
                allowStdOverride,
                targetClassLoader,
                sourceFiles,
                mainModuleKey,
                modulesToEmit);
    }

    /** Backwards-compatible constructor defaulting {@code embedSourcesContent} to {@code true}. */
    public AotRequest(
            CompilationTarget target,
            Mode mode,
            Path mainScript,
            Path sourceRoot,
            Path outputPath,
            ScriptContext context,
            Integer optLevel,
            boolean debug,
            Boolean verify,
            boolean wasmOpt,
            List<Path> searchPaths,
            Boolean allowStdOverride,
            ClassLoader targetClassLoader,
            List<String> sourceFiles,
            String mainModuleKey,
            Set<String> modulesToEmit) {
        this(
                target,
                mode,
                mainScript,
                sourceRoot,
                outputPath,
                context,
                optLevel,
                debug,
                true,
                verify,
                wasmOpt,
                searchPaths,
                allowStdOverride,
                targetClassLoader,
                sourceFiles,
                mainModuleKey,
                modulesToEmit);
    }

    /** Creates a standalone JVM executable JAR request. */
    public static AotRequest standaloneJar(
            Path mainScript,
            Path sourceRoot,
            Path outputJar,
            ScriptContext context,
            Integer optLevel,
            boolean debug,
            List<Path> searchPaths,
            Boolean allowStdOverride,
            ClassLoader targetClassLoader) {
        return new AotRequest(
                CompilationTarget.JVM,
                Mode.STANDALONE_JAR,
                mainScript,
                sourceRoot,
                outputJar,
                context,
                optLevel,
                debug,
                true,
                null,
                false,
                searchPaths,
                allowStdOverride,
                targetClassLoader,
                List.of(),
                null,
                null);
    }

    /** Creates a JVM class-directory compilation request (for {@code babble-maven-plugin}). */
    public static AotRequest classDirectory(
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
            Set<String> modulesToEmit) {
        return new AotRequest(
                CompilationTarget.JVM,
                Mode.CLASS_DIRECTORY,
                null,
                sourceRoot,
                outputDirectory,
                context,
                optLevel,
                debug,
                true,
                verify,
                false,
                searchPaths,
                allowStdOverride,
                targetClassLoader,
                sourceFiles,
                mainModuleKey,
                modulesToEmit);
    }

    /** Creates a WebAssembly 3.0 AOT compilation request (Release profile). */
    public static AotRequest wasmModule(
            CompilationTarget target,
            Path mainScript,
            Path sourceRoot,
            Path outputWasm,
            ScriptContext context,
            Integer optLevel,
            boolean wasmOpt,
            List<Path> searchPaths,
            Boolean allowStdOverride) {
        return wasmModule(
                target,
                mainScript,
                sourceRoot,
                outputWasm,
                context,
                optLevel,
                false,
                true,
                wasmOpt,
                searchPaths,
                allowStdOverride);
    }

    /** Creates a WebAssembly 3.0 AOT compilation request with explicit debug/source-map options. */
    public static AotRequest wasmModule(
            CompilationTarget target,
            Path mainScript,
            Path sourceRoot,
            Path outputWasm,
            ScriptContext context,
            Integer optLevel,
            boolean debug,
            boolean embedSourcesContent,
            boolean wasmOpt,
            List<Path> searchPaths,
            Boolean allowStdOverride) {
        return wasmModule(
                target,
                mainScript,
                sourceRoot,
                outputWasm,
                context,
                optLevel,
                debug,
                embedSourcesContent,
                wasmOpt,
                searchPaths,
                allowStdOverride,
                null);
    }

    /**
     * Creates a WebAssembly 3.0 AOT compilation request with explicit debug/source-map options and
     * an optional classpath loader for resolving library {@code .ba} modules.
     */
    public static AotRequest wasmModule(
            CompilationTarget target,
            Path mainScript,
            Path sourceRoot,
            Path outputWasm,
            ScriptContext context,
            Integer optLevel,
            boolean debug,
            boolean embedSourcesContent,
            boolean wasmOpt,
            List<Path> searchPaths,
            Boolean allowStdOverride,
            ClassLoader targetClassLoader) {
        return wasmModule(
                target,
                mainScript,
                sourceRoot,
                outputWasm,
                context,
                optLevel,
                debug,
                embedSourcesContent,
                wasmOpt,
                GpuMode.NONE,
                searchPaths,
                allowStdOverride,
                targetClassLoader);
    }

    /**
     * Creates a WebAssembly 3.0 AOT compilation request with explicit debug, source-map, and
     * compute GPU offload options ({@code BIP092-D1}).
     */
    public static AotRequest wasmModule(
            CompilationTarget target,
            Path mainScript,
            Path sourceRoot,
            Path outputWasm,
            ScriptContext context,
            Integer optLevel,
            boolean debug,
            boolean embedSourcesContent,
            boolean wasmOpt,
            GpuMode gpuMode,
            List<Path> searchPaths,
            Boolean allowStdOverride,
            ClassLoader targetClassLoader) {
        return new AotRequest(
                target,
                Mode.WASM_MODULE,
                mainScript,
                sourceRoot,
                outputWasm,
                context,
                optLevel,
                debug,
                embedSourcesContent,
                null,
                wasmOpt,
                gpuMode,
                searchPaths,
                allowStdOverride,
                targetClassLoader,
                List.of(),
                null,
                null);
    }
}
