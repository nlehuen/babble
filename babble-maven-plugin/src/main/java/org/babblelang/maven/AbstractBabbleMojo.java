package org.babblelang.maven;

import java.io.File;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import javax.script.ScriptContext;
import javax.script.SimpleScriptContext;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.project.MavenProject;
import org.babblelang.diagnostics.ColorMode;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.DiagnosticFormat;
import org.babblelang.diagnostics.DiagnosticRenderer;
import org.babblelang.diagnostics.Severity;
import org.babblelang.diagnostics.SourceLookup;
import org.babblelang.engine.EngineDiagnostics;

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

    /** Run {@code HirVerifier} and {@code java.lang.classfile} verification on emitted classes. */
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

    /** Diagnostic output format ({@code rich}, {@code plain}, or {@code json}). */
    @Parameter(property = "babble.diagnostics", defaultValue = "rich")
    protected String errorFormat = "rich";

    /** ANSI color mode ({@code auto}, {@code always}, or {@code never}). */
    @Parameter(property = "babble.color", defaultValue = "auto")
    protected String color = "auto";

    /** Skip execution of this Mojo. */
    @Parameter(property = "babble.skip", defaultValue = "false")
    protected boolean skip;

    private static final SourceLookup STD_LOOKUP = EngineDiagnostics.standardLibrarySourceLookup();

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

    protected ScriptContext newDiagnosticContext(
            StringWriter errorBuffer, List<Diagnostic> captured, Path sourceRoot) {
        SimpleScriptContext ctx = new SimpleScriptContext();
        ctx.setErrorWriter(errorBuffer);
        ctx.setAttribute(
                EngineDiagnostics.DIAGNOSTICS_FORMAT,
                DiagnosticFormat.PLAIN,
                ScriptContext.ENGINE_SCOPE);
        ctx.setAttribute(
                EngineDiagnostics.DIAGNOSTIC_CAPTURE, captured, ScriptContext.ENGINE_SCOPE);
        ctx.setAttribute(
                EngineDiagnostics.SOURCE_LOOKUP,
                buildSourceLookup(sourceRoot),
                ScriptContext.ENGINE_SCOPE);
        return ctx;
    }

    protected ScriptContext newDiagnosticContext(StringWriter errorBuffer) {
        return newDiagnosticContext(errorBuffer, new ArrayList<>(), null);
    }

    protected void logCapturedDiagnostics(
            StringWriter errorBuffer, List<Diagnostic> captured, Path sourceRoot, boolean isFailure)
            throws MojoFailureException {
        boolean sawWarning = false;
        if (captured != null && !captured.isEmpty()) {
            DiagnosticFormat fmt =
                    DiagnosticFormat.parseOrDefault(errorFormat, DiagnosticFormat.RICH);
            boolean ansi =
                    ColorMode.parseOrDefault(color, ColorMode.AUTO)
                            .useColor(org.babblelang.runtime.jvm.Launcher.isTerminal());
            SourceLookup lookup = buildSourceLookup(sourceRoot);
            DiagnosticRenderer.Options opts =
                    new DiagnosticRenderer.Options(fmt, ansi, fmt == DiagnosticFormat.RICH, true);
            for (Diagnostic diag : captured) {
                String rendered = DiagnosticRenderer.render(diag, lookup, List.of(), opts);
                boolean isError = diag.severity() == Severity.ERROR;
                if (!isError) {
                    sawWarning = true;
                }
                for (String line : rendered.split("\\R")) {
                    if (isError) {
                        getLog().error(line);
                    } else {
                        getLog().warn(line);
                    }
                }
            }
            if (!isFailure && failOnWarning && sawWarning) {
                throw new MojoFailureException(
                        "Babble compilation produced warnings and failOnWarning=true");
            }
            return;
        }
        String text = errorBuffer.toString();
        if (text.isBlank()) {
            return;
        }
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

    protected void logCapturedDiagnostics(StringWriter errorBuffer, boolean isFailure)
            throws MojoFailureException {
        logCapturedDiagnostics(errorBuffer, List.of(), null, isFailure);
    }

    private SourceLookup buildSourceLookup(Path sourceRoot) {
        return name -> {
            if (name == null || name.isEmpty() || name.startsWith("<")) {
                return Optional.empty();
            }
            try {
                if (sourceRoot != null) {
                    Path underRoot = sourceRoot.resolve(name).normalize();
                    if (Files.isRegularFile(underRoot)) {
                        return Optional.of(Files.readString(underRoot));
                    }
                }
                Path direct = Path.of(name);
                if (Files.isRegularFile(direct)) {
                    return Optional.of(Files.readString(direct));
                }
            } catch (IOException | RuntimeException ignored) {
                // Fall through to embedded stdlib lookup.
            }
            return STD_LOOKUP.sourceText(name);
        };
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
