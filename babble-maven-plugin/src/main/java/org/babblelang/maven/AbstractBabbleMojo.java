package org.babblelang.maven;

import java.io.File;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.script.ScriptContext;
import javax.script.SimpleScriptContext;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.project.MavenProject;

/** Shared parameters and diagnostic helpers for {@code babble-maven-plugin} Mojos. */
abstract class AbstractBabbleMojo extends AbstractMojo {

    @Parameter(defaultValue = "${project}", readonly = true, required = true)
    protected MavenProject project;

    /** Compiler optimization level ({@code 0}, {@code 1}, or {@code 2}). */
    @Parameter(property = "babble.opt", defaultValue = "1")
    protected int optLevel = 1;

    /** Retain full debug information ({@code -dbg}). */
    @Parameter(property = "babble.debug", defaultValue = "false")
    protected boolean debug;

    /** Run {@code HirVerifier} and ASM {@code CheckClassAdapter} on emitted classes. */
    @Parameter(property = "babble.verify", defaultValue = "false")
    protected boolean verify;

    /** Additional module search roots ({@code -I} / {@code babble.path}). */
    @Parameter(property = "babble.path")
    protected List<File> searchPaths = new ArrayList<>();

    /** Allow {@code searchPaths} to override embedded {@code std/...} modules. */
    @Parameter(property = "babble.allowStdOverride", defaultValue = "true")
    protected boolean allowStdOverride = true;

    /** Promote compiler warnings to build failures. */
    @Parameter(property = "babble.failOnWarning", defaultValue = "false")
    protected boolean failOnWarning;

    /** Skip execution of this Mojo. */
    @Parameter(property = "babble.skip", defaultValue = "false")
    protected boolean skip;

    protected void validateOptLevel() throws MojoExecutionException {
        if (optLevel < 0 || optLevel > 2) {
            throw new MojoExecutionException("optLevel must be 0, 1, or 2, got: " + optLevel);
        }
    }

    protected List<Path> resolvedSearchPaths(List<Path> extraFront) {
        List<Path> paths = new ArrayList<>();
        if (extraFront != null) {
            for (Path p : extraFront) {
                if (p != null) {
                    paths.add(p.toAbsolutePath().normalize());
                }
            }
        }
        if (searchPaths != null) {
            for (File f : searchPaths) {
                if (f != null) {
                    paths.add(f.toPath().toAbsolutePath().normalize());
                }
            }
        }
        return paths;
    }

    protected ScriptContext newDiagnosticContext(StringWriter errorBuffer) {
        SimpleScriptContext ctx = new SimpleScriptContext();
        ctx.setErrorWriter(errorBuffer);
        return ctx;
    }

    protected void logCapturedDiagnostics(StringWriter errorBuffer, boolean isFailure)
            throws MojoFailureException {
        String text = errorBuffer.toString();
        if (text.isBlank()) {
            return;
        }
        boolean sawWarning = false;
        for (String line : text.split("\\R")) {
            if (line.isBlank()) {
                continue;
            }
            if (isFailure || line.startsWith("Error:")) {
                getLog().error(line);
            } else {
                sawWarning = true;
                getLog().warn(line);
            }
        }
        if (!isFailure && failOnWarning && sawWarning) {
            throw new MojoFailureException(
                    "Babble compilation produced warnings and failOnWarning=true");
        }
    }

    protected List<Path> toPaths(List<String> classpathElements) {
        List<Path> paths = new ArrayList<>();
        if (classpathElements != null) {
            for (String element : classpathElements) {
                if (element != null && !element.isBlank()) {
                    paths.add(Path.of(element));
                }
            }
        }
        return paths;
    }
}
