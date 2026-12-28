package org.babblelang.maven;

import java.io.File;
import java.io.IOException;
import java.io.StringWriter;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.script.ScriptContext;
import javax.script.ScriptException;
import org.apache.maven.artifact.DependencyResolutionRequiredException;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.compiler.AotRequest;
import org.babblelang.compiler.AotResult;
import org.babblelang.compiler.Babblec;
import org.babblelang.compiler.GpuMode;

/**
 * Compiles {@code mainScript} into a WebAssembly 3.0 {@code .wasm} module (plus sibling {@code
 * .mjs} loader for {@code wasm-js}) ({@code BIP055} §4.2).
 */
@Mojo(
        name = "compile-wasm",
        defaultPhase = LifecyclePhase.PACKAGE,
        requiresDependencyResolution = ResolutionScope.COMPILE_PLUS_RUNTIME,
        threadSafe = true)
public final class CompileWasmMojo extends AbstractBabbleMojo {

    /** Root directory for main {@code .ba} modules. */
    @Parameter(
            property = "babble.sourceDirectory",
            defaultValue = "${project.basedir}/src/main/babble")
    private File sourceDirectory;

    /** Entrypoint {@code .ba} script path (relative to {@code sourceDirectory} or absolute). */
    @Parameter(property = "babble.mainScript", required = true)
    private String mainScript;

    /** Output {@code .wasm} file path. */
    @Parameter(
            property = "babble.outputWasm",
            defaultValue = "${project.build.directory}/${project.build.finalName}.wasm")
    private File outputFile;

    /** WebAssembly target ({@code wasm-js} or {@code wasm-bare}). */
    @Parameter(property = "babble.wasmTarget", defaultValue = "wasm-js")
    private String wasmTarget = "wasm-js";

    /** Run Binaryen {@code wasm-opt -O3} post-processing. */
    @Parameter(property = "babble.wasmOpt", defaultValue = "false")
    private boolean wasmOpt;

    /** Embed {@code sourcesContent} inside emitted {@code .wasm.map} when {@code debug=true}. */
    @Parameter(property = "babble.embedSourcesContent", defaultValue = "true")
    private boolean embedSourcesContent = true;

    /** Opt-in compute GPU offload mode ({@code none}, {@code auto}, or {@code webgpu}). */
    @Parameter(property = "babble.gpu", defaultValue = "none")
    private String gpu = "none";

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        if (skip) {
            getLog().info("Skipping Babble WebAssembly compilation (babble.skip=true)");
            return;
        }
        validateOptLevel();
        CompilationTarget target = parseWasmTarget(wasmTarget);
        GpuMode gpuMode;
        try {
            gpuMode = GpuMode.parse(gpu);
            if (target == CompilationTarget.WASM_BARE && gpuMode == GpuMode.WEBGPU) {
                throw new MojoExecutionException(
                        "wasmTarget 'wasm-bare' does not support gpu='webgpu'");
            }
        } catch (IllegalArgumentException e) {
            throw new MojoExecutionException(e.getMessage(), e);
        }
        Path sourceRoot =
                sourceDirectory != null
                        ? sourceDirectory.toPath().toAbsolutePath().normalize()
                        : project.getBasedir().toPath().toAbsolutePath().normalize();
        Path mainPath = resolveMainScript(sourceRoot, mainScript);
        if (!Files.isRegularFile(mainPath)) {
            throw new MojoFailureException("Babble mainScript not found: " + mainPath);
        }
        Path outWasm = outputFile.toPath().toAbsolutePath().normalize();
        List<Path> classpath;
        try {
            classpath = toPaths(project.getCompileClasspathElements());
            for (Path p : toPaths(project.getRuntimeClasspathElements())) {
                if (!classpath.contains(p)) {
                    classpath.add(p);
                }
            }
        } catch (DependencyResolutionRequiredException e) {
            throw new MojoExecutionException("Failed to resolve project classpath", e);
        }
        StringWriter errorBuffer = new StringWriter();
        java.util.List<org.babblelang.diagnostics.Diagnostic> captured =
                new java.util.ArrayList<>();
        ScriptContext context = newDiagnosticContext(errorBuffer, captured, sourceRoot);
        try {
            Files.createDirectories(outWasm.getParent());
            AotResult result;
            try (URLClassLoader projectLoader = ProjectClassLoaderFactory.create(classpath)) {
                AotRequest request =
                        AotRequest.wasmModule(
                                target,
                                mainPath,
                                sourceRoot,
                                outWasm,
                                context,
                                optLevel,
                                debug,
                                embedSourcesContent,
                                wasmOpt,
                                gpuMode,
                                resolvedSearchPaths(List.of()),
                                allowStdOverride,
                                projectLoader);
                result = Babblec.compile(request);
            }
            logCapturedDiagnostics(errorBuffer, captured, sourceRoot, false);
            getLog().info(
                            "Compiled Babble WebAssembly module ("
                                    + result.moduleCount()
                                    + " module"
                                    + (result.moduleCount() == 1 ? "" : "s")
                                    + ", target="
                                    + wasmTarget
                                    + "): "
                                    + outWasm);
        } catch (ScriptException e) {
            logCapturedDiagnostics(errorBuffer, captured, sourceRoot, true);
            throw new MojoFailureException(
                    "Babble WebAssembly compilation failed: " + e.getMessage(), e);
        } catch (IOException e) {
            throw new MojoExecutionException("I/O error compiling Babble WebAssembly module", e);
        }
    }

    private static CompilationTarget parseWasmTarget(String value) throws MojoExecutionException {
        if (value == null || value.equalsIgnoreCase("wasm-js")) {
            return CompilationTarget.WASM_JS;
        }
        if (value.equalsIgnoreCase("wasm-bare")) {
            return CompilationTarget.WASM_BARE;
        }
        throw new MojoExecutionException(
                "wasmTarget must be 'wasm-js' or 'wasm-bare', got: " + value);
    }

    private Path resolveMainScript(Path sourceRoot, String script) {
        Path direct = Path.of(script);
        if (direct.isAbsolute()) {
            return direct.normalize();
        }
        Path underSource = sourceRoot.resolve(script).normalize();
        if (Files.isRegularFile(underSource)) {
            return underSource;
        }
        return project.getBasedir().toPath().resolve(script).toAbsolutePath().normalize();
    }
}
