package org.babblelang.maven;

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import org.apache.maven.artifact.DependencyResolutionRequiredException;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;

/**
 * Compiles main {@code .ba} modules under {@code sourceDirectory} into {@code outputDirectory}
 * ({@code BIP055} §4.2).
 */
@Mojo(
        name = "compile",
        defaultPhase = LifecyclePhase.COMPILE,
        requiresDependencyResolution = ResolutionScope.COMPILE,
        threadSafe = true)
public final class CompileMojo extends AbstractBabbleCompileMojo {

    /** Root directory for main {@code .ba} modules. */
    @Parameter(
            property = "babble.sourceDirectory",
            defaultValue = "${project.basedir}/src/main/babble")
    private File sourceDirectory;

    /**
     * Destination directory for generated {@code .class} files and {@code babble/modules.index}.
     */
    @Parameter(defaultValue = "${project.build.outputDirectory}", required = true)
    private File outputDirectory;

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        List<Path> classpath;
        try {
            classpath = toPaths(project.getCompileClasspathElements());
        } catch (DependencyResolutionRequiredException e) {
            throw new MojoExecutionException("Failed to resolve compile classpath", e);
        }
        Path outDir = outputDirectory.toPath().toAbsolutePath().normalize();
        if (!classpath.contains(outDir)) {
            classpath.add(0, outDir);
        }
        Path manifest =
                Path.of(project.getBuild().getDirectory())
                        .resolve("babble-status")
                        .resolve("compile-manifest.properties");
        compileDirectory(
                sourceDirectory != null ? sourceDirectory.toPath() : null,
                outDir,
                manifest,
                classpath,
                List.of(),
                mainScript);
    }
}
