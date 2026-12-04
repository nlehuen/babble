package org.babblelang.compiler;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import javax.script.ScriptContext;
import org.babblelang.analysis.CompilationTarget;

/**
 * Immutable ahead-of-time compilation request dispatched through {@link AotBackend} ({@code
 * BIP055-D2}).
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
        Boolean verify,
        boolean wasmOpt,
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
        searchPaths = searchPaths != null ? List.copyOf(searchPaths) : List.of();
        sourceFiles = sourceFiles != null ? List.copyOf(sourceFiles) : List.of();
        modulesToEmit = modulesToEmit != null ? Set.copyOf(modulesToEmit) : null;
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
                verify,
                false,
                searchPaths,
                allowStdOverride,
                targetClassLoader,
                sourceFiles,
                mainModuleKey,
                modulesToEmit);
    }

    /** Creates a WebAssembly 3.0 AOT compilation request. */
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
        return new AotRequest(
                target,
                Mode.WASM_MODULE,
                mainScript,
                sourceRoot,
                outputWasm,
                context,
                optLevel,
                false,
                null,
                wasmOpt,
                searchPaths,
                allowStdOverride,
                null,
                List.of(),
                null,
                null);
    }
}
