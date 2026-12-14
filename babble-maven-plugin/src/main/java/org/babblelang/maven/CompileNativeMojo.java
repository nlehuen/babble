package org.babblelang.maven;

import java.io.File;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.script.ScriptContext;
import javax.script.ScriptException;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.babblelang.analysis.CompilationTarget;
import org.babblelang.compiler.AotRequest;
import org.babblelang.compiler.AotResult;
import org.babblelang.compiler.Babblec;
import org.babblelang.diagnostics.Diagnostic;

/**
 * Compiles {@code mainScript} into a native Cosmopolitan APE {@code .com} / host C++17 executable
 * or a self-contained restricted C++17 source bundle ({@code emitCpp=true}) ({@code BIP050-I4},
 * {@code BIP055}).
 */
@Mojo(name = "compile-native", defaultPhase = LifecyclePhase.PACKAGE, threadSafe = true)
public final class CompileNativeMojo extends AbstractBabbleMojo {

    /** Root directory for main {@code .ba} modules. */
    @Parameter(
            property = "babble.sourceDirectory",
            defaultValue = "${project.basedir}/src/main/babble")
    private File sourceDirectory;

    /** Entrypoint {@code .ba} script path (relative to {@code sourceDirectory} or absolute). */
    @Parameter(property = "babble.mainScript", required = true)
    private String mainScript;

    /** Output executable file (or output directory / {@code .cpp} file when {@code emitCpp}). */
    @Parameter(
            property = "babble.outputNative",
            defaultValue = "${project.build.directory}/${project.build.finalName}.com")
    private File outputFile;

    /** Emit restricted C++17 source bundle without invoking a C++ compiler ({@code --emit-cpp}). */
    @Parameter(property = "babble.emitCpp", defaultValue = "false")
    private boolean emitCpp;

    /** Architecture profile ({@code fat} for dual-arch Cosmopolitan APE, or {@code host}). */
    @Parameter(property = "babble.nativeArch", defaultValue = "fat")
    private String arch = "fat";

    /** CPU microarchitecture profile ({@code baseline}, {@code x86-64-v3}, or {@code native}). */
    @Parameter(property = "babble.nativeCpu", defaultValue = "baseline")
    private String cpu = "baseline";

    /** Native target profile ({@code native} default, or {@code native-nogc}). */
    @Parameter(property = "babble.nativeTarget", defaultValue = "native")
    private String target = "native";

    /** Memory management mode ({@code rc}, {@code none}, or {@code zero}). */
    @Parameter(property = "babble.nativeGc")
    private String gc;

    /** Optional explicit C++17 compiler command/path ({@code -cxx}). */
    @Parameter(property = "babble.nativeCxx")
    private String cxx;

    /** Optional asset directory bundled under {@code /zip/...} ({@code -zip}). */
    @Parameter(property = "babble.nativeZipDirectory")
    private File zipDirectory;

    /** Embed {@code sourcesContent} inside debug outputs when {@code debug=true}. */
    @Parameter(property = "babble.embedSourcesContent", defaultValue = "true")
    private boolean embedSourcesContent = true;

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        if (skip) {
            getLog().info("Skipping Babble native compilation (babble.skip=true)");
            return;
        }
        validateOptLevel();
        Path sourceRoot =
                sourceDirectory != null
                        ? sourceDirectory.toPath().toAbsolutePath().normalize()
                        : project.getBasedir().toPath().toAbsolutePath().normalize();
        Path mainPath = resolveMainScript(sourceRoot, mainScript);
        if (!Files.isRegularFile(mainPath)) {
            throw new MojoFailureException("Babble mainScript not found: " + mainPath);
        }
        Path outTarget = outputFile.toPath().toAbsolutePath().normalize();
        Path zipPath =
                zipDirectory != null ? zipDirectory.toPath().toAbsolutePath().normalize() : null;
        StringWriter errorBuffer = new StringWriter();
        List<Diagnostic> captured = new ArrayList<>();
        ScriptContext context = newDiagnosticContext(errorBuffer, captured, sourceRoot);
        try {
            if (outTarget.getParent() != null) {
                Files.createDirectories(outTarget.getParent());
            }
            CompilationTarget resolvedTarget = CompilationTarget.parse(target);
            if (!resolvedTarget.isNative()) {
                throw new IllegalArgumentException(
                        "babble:compile-native requires target 'native' or 'native-nogc', got: "
                                + target);
            }
            AotRequest.NativeOptions nativeOpts =
                    new AotRequest.NativeOptions(arch, cpu, gc, cxx, zipPath);
            AotRequest request =
                    AotRequest.nativeTarget(
                            resolvedTarget,
                            mainPath,
                            sourceRoot,
                            outTarget,
                            emitCpp,
                            context,
                            optLevel,
                            debug,
                            embedSourcesContent,
                            resolvedSearchPaths(List.of()),
                            allowStdOverride,
                            nativeOpts);
            AotResult result = Babblec.compile(request);
            logCapturedDiagnostics(errorBuffer, captured, sourceRoot, false);
            getLog().info(
                            "Compiled Babble native "
                                    + (emitCpp ? "C++17 bundle" : "executable")
                                    + " ("
                                    + result.moduleCount()
                                    + " module"
                                    + (result.moduleCount() == 1 ? "" : "s")
                                    + ", arch="
                                    + arch
                                    + ", cpu="
                                    + cpu
                                    + "): "
                                    + outTarget);
        } catch (IllegalArgumentException e) {
            throw new MojoExecutionException("Invalid Babble native option: " + e.getMessage(), e);
        } catch (ScriptException e) {
            logCapturedDiagnostics(errorBuffer, captured, sourceRoot, true);
            throw new MojoFailureException(
                    "Babble native compilation failed: " + e.getMessage(), e);
        } catch (IOException e) {
            throw new MojoExecutionException("I/O error compiling Babble native target", e);
        }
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
