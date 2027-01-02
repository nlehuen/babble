package org.babblelang.maven;

import java.io.IOException;
import java.io.StringWriter;
import java.io.Writer;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import javax.script.ScriptContext;
import javax.script.ScriptException;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.Parameter;
import org.babblelang.compiler.AotResult;
import org.babblelang.compiler.Babblec;
import org.babblelang.engine.FileModuleSource;
import org.babblelang.runtime.jvm.ProgramIndex;

/**
 * Shared directory-compilation workflow for {@code babble:compile} and {@code babble:test-compile}
 * supporting Phase A fingerprinted skips & stale pruning and Phase B per-module reverse-dependency
 * incremental recompilation ({@code BIP055} §4.3–§4.4, {@code BIP055-I5}).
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
                            Map.of());

            CompileManifest.BuildPlan plan =
                    CompileManifest.plan(previous, candidate, sources, outputDir);
            if (plan.kind() == CompileManifest.PlanKind.UP_TO_DATE) {
                getLog().info("Nothing to compile - all Babble classes are up to date");
                return;
            }

            if (!plan.filesToPrune().isEmpty()) {
                CompileManifest.pruneFiles(outputDir, plan.filesToPrune());
            }

            Map<String, CompileManifest.ModuleRecord> finalModules;
            if (plan.kind() == CompileManifest.PlanKind.FULL_RECOMPILE) {
                getLog().info(
                                "Compiling "
                                        + sources.size()
                                        + " Babble source file"
                                        + (sources.size() == 1 ? "" : "s")
                                        + " to "
                                        + outputDir);
                AotResult result =
                        invokeCompile(
                                sourceDir,
                                outputDir,
                                sources,
                                mainKey,
                                allSearchPaths,
                                classpathEntries,
                                null);
                finalModules = CompileManifest.recordsFromResult(result);
            } else {
                // Phase B partial incremental recompilation: compile only dirty modules and their
                // reverse transitive dependents; leave unrelated sibling .class files untouched.
                AotResult partialResult = null;
                if (!plan.dirtySources().isEmpty()) {
                    getLog().info(
                                    "Incrementally compiling "
                                            + plan.dirtySources().size()
                                            + " of "
                                            + sources.size()
                                            + " Babble source file"
                                            + (sources.size() == 1 ? "" : "s")
                                            + " to "
                                            + outputDir);
                    Set<String> modulesToEmit = new TreeSet<>(plan.dirtySources());
                    partialResult =
                            invokeCompile(
                                    sourceDir,
                                    outputDir,
                                    plan.dirtySources(),
                                    mainKey,
                                    allSearchPaths,
                                    classpathEntries,
                                    modulesToEmit);
                } else {
                    getLog().info(
                                    "Pruned "
                                            + plan.removedModuleKeys().size()
                                            + " removed Babble module"
                                            + (plan.removedModuleKeys().size() == 1 ? "" : "s")
                                            + " in "
                                            + outputDir);
                }
                CompileManifest.MergeResult merged =
                        CompileManifest.mergeModules(
                                plan.survivingModules(), partialResult, sourceHashes.keySet());
                if (!merged.orphanClassFiles().isEmpty()) {
                    CompileManifest.pruneFiles(outputDir, merged.orphanClassFiles());
                }
                finalModules = merged.modules();
                writeDeterministicIndex(sourceDir, outputDir, mainKey, finalModules);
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
                            finalModules);
            updated.write(manifestFile);
        } catch (IOException e) {
            throw new MojoExecutionException("I/O error during Babble compilation", e);
        }
    }

    private AotResult invokeCompile(
            Path sourceDir,
            Path outputDir,
            List<String> filesToCompile,
            String mainKey,
            List<Path> allSearchPaths,
            List<Path> classpathEntries,
            Set<String> modulesToEmit)
            throws IOException, MojoFailureException {
        StringWriter errorBuffer = new StringWriter();
        List<org.babblelang.diagnostics.Diagnostic> captured = new ArrayList<>();
        ScriptContext context = newDiagnosticContext(errorBuffer, captured, sourceDir);
        AotResult result;
        try (URLClassLoader projectLoader = ProjectClassLoaderFactory.create(classpathEntries)) {
            result =
                    Babblec.compileDirectory(
                            sourceDir,
                            outputDir,
                            filesToCompile,
                            mainKey,
                            context,
                            optLevel,
                            debug,
                            verify,
                            allSearchPaths,
                            allowStdOverride,
                            projectLoader,
                            modulesToEmit);
        } catch (ScriptException e) {
            logCapturedDiagnostics(errorBuffer, captured, sourceDir, true);
            throw new MojoFailureException("Babble compilation failed: " + e.getMessage(), e);
        }
        logCapturedDiagnostics(errorBuffer, captured, sourceDir, false);
        return result;
    }

    private static void writeDeterministicIndex(
            Path sourceDir,
            Path outputDir,
            String mainKey,
            Map<String, CompileManifest.ModuleRecord> modules)
            throws IOException, MojoFailureException {
        Map<String, ProgramIndex.Entry> entries = new TreeMap<>();
        for (Map.Entry<String, CompileManifest.ModuleRecord> e : modules.entrySet()) {
            entries.put(e.getKey(), e.getValue().toIndexEntry());
        }
        String resolvedMain = null;
        if (mainKey != null && !mainKey.isBlank()) {
            FileModuleSource src = FileModuleSource.rooted(sourceDir.toAbsolutePath().normalize());
            var id = src.identify(mainKey);
            resolvedMain = id != null ? id.key() : mainKey;
            if (!entries.containsKey(resolvedMain)) {
                throw new MojoFailureException(
                        "Main script '" + mainKey + "' was not compiled under " + sourceDir);
            }
        }
        ProgramIndex index =
                new ProgramIndex(resolvedMain, null, entries, null, Runtime.version().feature());
        Path indexPath = outputDir.resolve(ProgramIndex.RESOURCE);
        Files.createDirectories(indexPath.getParent());
        try (Writer writer = Files.newBufferedWriter(indexPath, StandardCharsets.UTF_8)) {
            index.write(writer);
        }
    }

    private void prunePreviousOnEmpty(Path manifestFile, Path outputDir)
            throws MojoExecutionException {
        CompileManifest previous = CompileManifest.read(manifestFile);
        if (previous == null) {
            return;
        }
        try {
            List<String> toDelete = new ArrayList<>(previous.allEmittedClasses());
            toDelete.add(ProgramIndex.RESOURCE);
            CompileManifest.pruneFiles(outputDir, toDelete);
            Files.deleteIfExists(manifestFile);
        } catch (IOException e) {
            throw new MojoExecutionException("Failed to prune stale Babble classes", e);
        }
    }
}
