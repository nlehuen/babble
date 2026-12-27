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
import org.apache.maven.plugins.annotations.Component;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;
import org.apache.maven.project.MavenProjectHelper;
import org.babblelang.compiler.AotRequest;
import org.babblelang.compiler.AotResult;
import org.babblelang.compiler.Babblec;

/**
 * Packages a reproducible, tree-shaken standalone executable JAR from {@code mainScript} via {@code
 * JvmAotCompiler} ({@code BIP055} §4.2).
 */
@Mojo(
        name = "package-jar",
        defaultPhase = LifecyclePhase.PACKAGE,
        requiresDependencyResolution = ResolutionScope.COMPILE_PLUS_RUNTIME,
        threadSafe = true)
public final class PackageJarMojo extends AbstractBabbleMojo {

    @Component private MavenProjectHelper projectHelper;

    /** Root directory for main {@code .ba} modules. */
    @Parameter(
            property = "babble.sourceDirectory",
            defaultValue = "${project.basedir}/src/main/babble")
    private File sourceDirectory;

    /** Entrypoint {@code .ba} script path (relative to {@code sourceDirectory} or absolute). */
    @Parameter(property = "babble.mainScript", required = true)
    private String mainScript;

    /** Output standalone executable JAR path. */
    @Parameter(
            property = "babble.outputJar",
            defaultValue = "${project.build.directory}/${project.build.finalName}-standalone.jar")
    private File outputFile;

    /** Classifier used when attaching the standalone JAR to the Maven project. */
    @Parameter(property = "babble.jarClassifier", defaultValue = "standalone")
    private String classifier = "standalone";

    /** Attach the generated standalone JAR as a project artifact. */
    @Parameter(property = "babble.attachArtifact", defaultValue = "true")
    private boolean attachArtifact = true;

    /** Replace the main project artifact with the standalone JAR instead of attaching it. */
    @Parameter(property = "babble.replaceMainArtifact", defaultValue = "false")
    private boolean replaceMainArtifact;

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        if (skip) {
            getLog().info("Skipping Babble standalone JAR packaging (babble.skip=true)");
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
        Path outJar = outputFile.toPath().toAbsolutePath().normalize();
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
        List<org.babblelang.diagnostics.Diagnostic> captured = new java.util.ArrayList<>();
        ScriptContext context = newDiagnosticContext(errorBuffer, captured, sourceRoot);
        try {
            Files.createDirectories(outJar.getParent());
            AotResult result;
            try (URLClassLoader projectLoader = ProjectClassLoaderFactory.create(classpath)) {
                AotRequest request =
                        new AotRequest(
                                org.babblelang.analysis.model.CompilationTarget.JVM,
                                AotRequest.Mode.STANDALONE_JAR,
                                mainPath,
                                sourceRoot,
                                outJar,
                                context,
                                optLevel,
                                debug,
                                verify,
                                false,
                                resolvedSearchPaths(List.of()),
                                allowStdOverride,
                                projectLoader,
                                List.of(),
                                null,
                                null);
                result = Babblec.compile(request);
            } catch (ScriptException e) {
                logCapturedDiagnostics(errorBuffer, captured, sourceRoot, true);
                throw new MojoFailureException(
                        "Babble standalone JAR build failed: " + e.getMessage(), e);
            }
            logCapturedDiagnostics(errorBuffer, captured, sourceRoot, false);
            getLog().info(
                            "Packaged Babble standalone JAR ("
                                    + result.moduleCount()
                                    + " module"
                                    + (result.moduleCount() == 1 ? "" : "s")
                                    + "): "
                                    + outJar);
            if (replaceMainArtifact) {
                project.getArtifact().setFile(outJar.toFile());
            } else if (attachArtifact && projectHelper != null) {
                String cls = classifier != null && !classifier.isBlank() ? classifier.trim() : null;
                projectHelper.attachArtifact(project, "jar", cls, outJar.toFile());
            }
        } catch (IOException e) {
            throw new MojoExecutionException("I/O error packaging Babble standalone JAR", e);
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
