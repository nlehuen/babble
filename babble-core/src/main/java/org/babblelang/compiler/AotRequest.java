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
        boolean embedSourcesContent,
        Boolean verify,
        boolean wasmOpt,
        List<Path> searchPaths,
        Boolean allowStdOverride,
        ClassLoader targetClassLoader,
        List<String> sourceFiles,
        String mainModuleKey,
        Set<String> modulesToEmit,
        NativeOptions nativeOptions) {

    /** Output mode for an AOT compilation request. */
    public enum Mode {
        /** Reproducible, tree-shaken standalone executable JAR ({@code babblec -target jvm}). */
        STANDALONE_JAR,
        /**
         * Loose {@code .class} files and {@code babble/modules.index} under an output directory.
         */
        CLASS_DIRECTORY,
        /** WebAssembly 3.0 {@code .wasm} binary (plus sibling {@code .mjs} for {@code wasm-js}). */
        WASM_MODULE,
        /**
         * Native Cosmopolitan APE / host executable compiled via {@code cosmoc++} or host C++17
         * toolchain ({@code babblec -target native}, {@code BIP050-I1}).
         */
        NATIVE_EXECUTABLE,
        /**
         * Self-contained restricted C++17 source emission ({@code babblec -target native
         * --emit-cpp}, {@code BIP050-I1}).
         */
        CPP_SOURCE
    }

    /**
     * Target-specific options for {@link CompilationTarget#NATIVE} and {@link
     * CompilationTarget#NATIVE_NOGC} ({@code BIP050-I1}, {@code BIP050-I5}).
     *
     * @param arch {@code "fat"} (default APE fat binary) or {@code "host"}
     * @param cpu {@code "baseline"} (default), {@code "x86-64-v3"}, or {@code "native"}
     * @param gc {@code "rc"} (default on {@code native}), {@code "none"} (default on {@code
     *     native-nogc}, deterministic {@code unique} heap), or {@code "zero"} (zero-heap embedded)
     * @param cxxCompiler optional explicit C++17 compiler binary/path override ({@code -cxx})
     * @param zipDir optional {@code /zip/...} asset directory to bundle into APE ({@code -zip})
     */
    public record NativeOptions(
            String arch, String cpu, String gc, String cxxCompiler, Path zipDir) {
        public static final NativeOptions DEFAULTS =
                new NativeOptions("fat", "baseline", null, null, null);
    }

    public AotRequest {
        searchPaths = searchPaths != null ? List.copyOf(searchPaths) : List.of();
        sourceFiles = sourceFiles != null ? List.copyOf(sourceFiles) : List.of();
        modulesToEmit = modulesToEmit != null ? Set.copyOf(modulesToEmit) : null;
        nativeOptions = nativeOptions != null ? nativeOptions : NativeOptions.DEFAULTS;
    }

    /** Backwards-compatible 17-argument constructor defaulting {@code nativeOptions}. */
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
                searchPaths,
                allowStdOverride,
                targetClassLoader,
                sourceFiles,
                mainModuleKey,
                modulesToEmit,
                NativeOptions.DEFAULTS);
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
                modulesToEmit,
                NativeOptions.DEFAULTS);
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
                searchPaths,
                allowStdOverride,
                null,
                List.of(),
                null,
                null,
                NativeOptions.DEFAULTS);
    }

    /**
     * Creates a native executable or C++17 source emission request ({@code BIP050-I1}).
     *
     * @param emitCpp {@code true} for {@link Mode#CPP_SOURCE} ({@code --emit-cpp}), {@code false}
     *     for {@link Mode#NATIVE_EXECUTABLE}
     */
    public static AotRequest nativeTarget(
            Path mainScript,
            Path sourceRoot,
            Path outputPath,
            boolean emitCpp,
            ScriptContext context,
            Integer optLevel,
            boolean debug,
            boolean embedSourcesContent,
            List<Path> searchPaths,
            Boolean allowStdOverride,
            NativeOptions nativeOptions) {
        return nativeTarget(
                CompilationTarget.NATIVE,
                mainScript,
                sourceRoot,
                outputPath,
                emitCpp,
                context,
                optLevel,
                debug,
                embedSourcesContent,
                searchPaths,
                allowStdOverride,
                nativeOptions);
    }

    /**
     * Creates a native ({@link CompilationTarget#NATIVE} or {@link CompilationTarget#NATIVE_NOGC})
     * executable or C++17 source emission request ({@code BIP050-I1}, {@code BIP050-I5}).
     */
    public static AotRequest nativeTarget(
            CompilationTarget target,
            Path mainScript,
            Path sourceRoot,
            Path outputPath,
            boolean emitCpp,
            ScriptContext context,
            Integer optLevel,
            boolean debug,
            boolean embedSourcesContent,
            List<Path> searchPaths,
            Boolean allowStdOverride,
            NativeOptions nativeOptions) {
        return new AotRequest(
                target != null ? target : CompilationTarget.NATIVE,
                emitCpp ? Mode.CPP_SOURCE : Mode.NATIVE_EXECUTABLE,
                mainScript,
                sourceRoot,
                outputPath,
                context,
                optLevel,
                debug,
                embedSourcesContent,
                null,
                false,
                searchPaths,
                allowStdOverride,
                null,
                List.of(),
                null,
                null,
                nativeOptions);
    }
}
