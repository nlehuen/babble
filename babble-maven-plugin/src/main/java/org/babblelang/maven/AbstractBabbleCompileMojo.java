package org.babblelang.maven;

import java.io.IOException;
import java.io.StringWriter;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import javax.script.ScriptContext;
import javax.script.ScriptException;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.Parameter;
import org.babblelang.compiler.AotResult;
import org.babblelang.compiler.Babblec;
import org.babblelang.runtime.jvm.ProgramIndex;

/**
 * Shared directory-compilation workflow for {@code babble:compile} and {@code babble:test-compile}
 * with fingerprinted no-op skip and stale {@code .class} pruning ({@code BIP055} §4.3–§4.4).
 */
abstract class AbstractBabbleCompileMojo extends AbstractBabbleMojo {

    /** Ant-style include patterns for {@code .ba} files under the source directory. */
    @Parameter protected List<String> includes = new ArrayList<>();

    /** Ant-style exclude patterns for {@code .ba} files under the source directory. */
    @Parameter protected List<String> excludes = new ArrayList<>();

    /**
     * Optional entrypoint logical path (e.g. {@code app/main.ba}) recorded as the main key in
     * {@code babble/modules.index}.
     */
    @Parameter(property = "babble.mainScript")
    protected String mainScript;

    protected void compileDirectory(
            Path sourceDir,
            Path outputDir,
            Path manifestFile,
            List<Path> classpathEntries,
            List<Path> extraSearchPaths,
            String mainKey)
            throws MojoExecutionException, MojoFailureException {
        if (skip) {
            getLog().info("Skipping Babble compilation (babble.skip=true)");
            return;
        }
        validateOptLevel();
        if (sourceDir == null || !Files.isDirectory(sourceDir)) {
            prunePreviousOnEmpty(manifestFile, outputDir);
            getLog().info("No Babble sources to compile (" + sourceDir + " does not exist)");
            return;
        }
        try {
            List<String> sources = SourceDiscovery.discover(sourceDir, includes, excludes);
            if (sources.isEmpty()) {
                prunePreviousOnEmpty(manifestFile, outputDir);
                getLog().info("No Babble sources to compile under " + sourceDir);
                return;
            }
            List<Path> allSearchPaths = resolvedSearchPaths(extraSearchPaths);
            Map<String, String> sourceHashes = CompileManifest.hashSources(sourceDir, sources);
            String searchFp = CompileManifest.fingerprintSearchPaths(allSearchPaths);
            String classpathFp = ProjectClassLoaderFactory.fingerprintClasspath(classpathEntries);
            CompileManifest previous = CompileManifest.read(manifestFile);
            CompileManifest candidate =
                    new CompileManifest(
                            CompileManifest.SCHEMA_VERSION,
                            CompileManifest.compilerVersion(),
                            optLevel,
                            debug,
                            verify,
                            allowStdOverride,
                            mainKey,
                            searchFp,
                            classpathFp,
                            sourceHashes,
                            Set.of());
            if (previous != null
                    && candidate.matchesInputs(previous)
                    && previous.outputsExist(outputDir)) {
                getLog().info("Nothing to compile - all Babble classes are up to date");
                return;
            }
            if (previous != null && !previous.emittedClasses.isEmpty()) {
                CompileManifest.pruneFiles(outputDir, previous.emittedClasses);
            }
            getLog().info(
                            "Compiling "
                                    + sources.size()
                                    + " Babble source file"
                                    + (sources.size() == 1 ? "" : "s")
                                    + " to "
                                    + outputDir);
            StringWriter errorBuffer = new StringWriter();
            ScriptContext context = newDiagnosticContext(errorBuffer);
            AotResult result;
            try (URLClassLoader projectLoader =
                    ProjectClassLoaderFactory.create(classpathEntries)) {
                result =
                        Babblec.compileDirectory(
                                sourceDir,
                                outputDir,
                                sources,
                                mainKey,
                                context,
                                optLevel,
                                debug,
                                verify,
                                allSearchPaths,
                                allowStdOverride,
                                projectLoader,
                                null);
            } catch (ScriptException e) {
                logCapturedDiagnostics(errorBuffer, true);
                throw new MojoFailureException("Babble compilation failed: " + e.getMessage(), e);
            }
            logCapturedDiagnostics(errorBuffer, false);
            Set<String> allEmitted = new TreeSet<>();
            for (Set<String> files : result.emittedClassesByModule().values()) {
                allEmitted.addAll(files);
            }
            CompileManifest updated =
                    new CompileManifest(
                            CompileManifest.SCHEMA_VERSION,
                            CompileManifest.compilerVersion(),
                            optLevel,
                            debug,
                            verify,
                            allowStdOverride,
                            mainKey,
                            searchFp,
                            classpathFp,
                            sourceHashes,
                            allEmitted);
            updated.write(manifestFile);
        } catch (IOException e) {
            throw new MojoExecutionException("I/O error during Babble compilation", e);
        }
    }

    private void prunePreviousOnEmpty(Path manifestFile, Path outputDir)
            throws MojoExecutionException {
        CompileManifest previous = CompileManifest.read(manifestFile);
        if (previous == null) {
            return;
        }
        try {
            List<String> toDelete = new ArrayList<>(previous.emittedClasses);
            toDelete.add(ProgramIndex.RESOURCE);
            CompileManifest.pruneFiles(outputDir, toDelete);
            Files.deleteIfExists(manifestFile);
        } catch (IOException e) {
            throw new MojoExecutionException("Failed to prune stale Babble classes", e);
        }
    }
}
