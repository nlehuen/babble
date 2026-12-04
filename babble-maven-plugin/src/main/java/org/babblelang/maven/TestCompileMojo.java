package org.babblelang.maven;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.apache.maven.artifact.DependencyResolutionRequiredException;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;

/**
 * Compiles test {@code .ba} modules under {@code testSourceDirectory} into {@code
 * testOutputDirectory}, with main Babble sources and the test classpath visible ({@code BIP055}
 * §4.2).
 */
@Mojo(
        name = "test-compile",
        defaultPhase = LifecyclePhase.TEST_COMPILE,
        requiresDependencyResolution = ResolutionScope.TEST,
        threadSafe = true)
public final class TestCompileMojo extends AbstractBabbleCompileMojo {

    /** Root directory for main {@code .ba} modules (added to search paths if present). */
    @Parameter(
            property = "babble.sourceDirectory",
            defaultValue = "${project.basedir}/src/main/babble")
    private File sourceDirectory;

    /** Root directory for test {@code .ba} modules. */
    @Parameter(
            property = "babble.testSourceDirectory",
            defaultValue = "${project.basedir}/src/test/babble")
    private File testSourceDirectory;

    /** Destination directory for generated test {@code .class} files. */
    @Parameter(defaultValue = "${project.build.testOutputDirectory}", required = true)
    private File testOutputDirectory;

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        List<Path> classpath;
        try {
            classpath = toPaths(project.getTestClasspathElements());
        } catch (DependencyResolutionRequiredException e) {
            throw new MojoExecutionException("Failed to resolve test classpath", e);
        }
        Path outDir = testOutputDirectory.toPath().toAbsolutePath().normalize();
        if (!classpath.contains(outDir)) {
            classpath.add(0, outDir);
        }
        List<Path> extraSearch = new ArrayList<>();
        if (sourceDirectory != null && Files.isDirectory(sourceDirectory.toPath())) {
            extraSearch.add(sourceDirectory.toPath());
        }
        Path manifest =
                Path.of(project.getBuild().getDirectory())
                        .resolve("babble-status")
                        .resolve("test-compile-manifest.properties");
        compileDirectory(
                testSourceDirectory != null ? testSourceDirectory.toPath() : null,
                outDir,
                manifest,
                classpath,
                extraSearch,
                null);
    }
}
