package org.babblelang.maven;

import java.io.File;
import java.io.IOException;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.apache.maven.artifact.DependencyResolutionRequiredException;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;
import org.babblelang.crib.CribMode;
import org.babblelang.runtime.wasm.WasmExecWorker;
import org.babblelang.testrunner.TestConfig;
import org.babblelang.testrunner.TestDiscovery;
import org.babblelang.testrunner.TestResultModel;
import org.babblelang.testrunner.TestResultModel.RunSnapshot;
import org.babblelang.testrunner.UnitTestRunner;

/**
 * Discovers and executes Babble {@code *_test.ba} unit test suites using {@code std/test}, writing
 * Surefire-compatible JUnit XML and structured JSON reports ({@code BIP088-D10}).
 */
@Mojo(
        name = "test",
        defaultPhase = LifecyclePhase.TEST,
        requiresDependencyResolution = ResolutionScope.TEST,
        threadSafe = true)
public final class TestMojo extends AbstractBabbleMojo {

    /** Project root directory for resolving relative imports and test paths. */
    @Parameter(property = "babble.test.rootDirectory", defaultValue = "${project.basedir}")
    private File rootDirectory;

    /** Root directory for main {@code .ba} modules (added to search paths when present). */
    @Parameter(
            property = "babble.sourceDirectory",
            defaultValue = "${project.basedir}/src/main/babble")
    private File sourceDirectory;

    /** Root directory for Babble test {@code *_test.ba} modules. */
    @Parameter(
            property = "babble.testSourceDirectory",
            defaultValue = "${project.basedir}/src/test/babble")
    private File testSourceDirectory;

    /**
     * Explicit directories or files to scan (defaults to {@code testSourceDirectory} if present).
     */
    @Parameter private List<File> targetPaths = new ArrayList<>();

    /** Glob patterns of test files to include (default: all {@code *_test.ba} files). */
    @Parameter private List<String> includes = new ArrayList<>();

    /** Glob patterns to exclude. */
    @Parameter private List<String> excludes = new ArrayList<>();

    /** Comma-separated execution modes (e.g. {@code O1}, {@code interpret,O1,wasm-O1}). */
    @Parameter(property = "babble.test.modes", defaultValue = "O1")
    private String modes = "O1";

    /** Assert cross-mode parity across all requested execution modes. */
    @Parameter(property = "babble.test.parity", defaultValue = "false")
    private boolean parity;

    /** Substring filter on suite/test full name. */
    @Parameter(property = "babble.test.filter", defaultValue = "")
    private String filter = "";

    /** Only run tests carrying this tag. */
    @Parameter(property = "babble.test.tag", defaultValue = "")
    private String tag = "";

    /** Skip tests carrying this tag. */
    @Parameter(property = "babble.test.excludeTag", defaultValue = "")
    private String excludeTag = "";

    /** Deterministic seed for property tests and {@code t.rng()}. */
    @Parameter(property = "babble.test.seed", defaultValue = "0")
    private long seed;

    /** Create or overwrite snapshot baselines (disabled when {@code ci=true}). */
    @Parameter(property = "babble.test.updateSnapshots", defaultValue = "false")
    private boolean updateSnapshots;

    /** CI mode: forbid snapshot updates and fail on missing baselines. */
    @Parameter(property = "babble.test.ci", defaultValue = "false")
    private boolean ci;

    /** Parallel worker count (0 = automatic). */
    @Parameter(property = "babble.test.workers", defaultValue = "0")
    private int workers;

    /** Per-file mode timeout in milliseconds. */
    @Parameter(property = "babble.test.timeoutMs", defaultValue = "60000")
    private long timeoutMs = 60_000L;

    /** Directory where Surefire-compatible {@code TEST-*.xml} reports are written. */
    @Parameter(
            property = "babble.test.reportsDirectory",
            defaultValue = "${project.build.directory}/surefire-reports")
    private File reportsDirectory;

    /** Optional JSON report output file. */
    @Parameter(
            property = "babble.test.jsonReportFile",
            defaultValue = "${project.build.directory}/babble-test-results.json")
    private File jsonReportFile;

    /** Standard Maven {@code -DskipTests} switch. */
    @Parameter(property = "skipTests", defaultValue = "false")
    private boolean skipTests;

    /** Standard Maven {@code -Dmaven.test.skip} switch. */
    @Parameter(property = "maven.test.skip", defaultValue = "false")
    private boolean mavenTestSkip;

    /** Fail if no {@code *_test.ba} files are discovered. */
    @Parameter(property = "babble.test.failIfNoTests", defaultValue = "false")
    private boolean failIfNoTests;

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        if (skip || skipTests || mavenTestSkip) {
            getLog().info("Skipping Babble unit tests");
            return;
        }

        Path root =
                (rootDirectory != null ? rootDirectory : project.getBasedir())
                        .toPath()
                        .toAbsolutePath()
                        .normalize();
        TestConfig.Builder builder = TestConfig.loadDefaults(root);

        if (sourceDirectory != null && Files.isDirectory(sourceDirectory.toPath())) {
            builder.searchPaths.add(sourceDirectory.toPath().toAbsolutePath().normalize());
        }
        if (testSourceDirectory != null && Files.isDirectory(testSourceDirectory.toPath())) {
            builder.searchPaths.add(testSourceDirectory.toPath().toAbsolutePath().normalize());
        }
        for (Path sp : resolvedSearchPaths(List.of())) {
            if (Files.isDirectory(sp)) {
                builder.searchPaths.add(sp);
            }
        }

        if (targetPaths != null && !targetPaths.isEmpty()) {
            builder.targetPaths.clear();
            for (File f : targetPaths) {
                if (f != null) {
                    builder.targetPaths.add(f.toPath().toAbsolutePath().normalize());
                }
            }
        } else if (testSourceDirectory != null && Files.isDirectory(testSourceDirectory.toPath())) {
            builder.targetPaths.clear();
            builder.targetPaths.add(testSourceDirectory.toPath().toAbsolutePath().normalize());
        }

        if (includes != null && !includes.isEmpty()) {
            builder.includes.clear();
            builder.includes.addAll(includes);
        }
        if (excludes != null && !excludes.isEmpty()) {
            builder.excludes.addAll(excludes);
        }

        if (modes != null && !modes.isBlank()) {
            List<CribMode> parsed = CribMode.parseList(modes, WasmExecWorker.isNodeAvailable());
            if (!WasmExecWorker.isNodeAvailable()) {
                List<CribMode> filtered = parsed.stream().filter(m -> !m.isWasm()).toList();
                if (filtered.size() < parsed.size()) {
                    getLog().warn("Node.js unavailable; skipping Wasm modes in babble:test");
                }
                parsed = filtered.isEmpty() ? List.of(CribMode.O1) : filtered;
            }
            builder.modes = parsed;
        }
        builder.parity = parity;
        if (filter != null && !filter.isEmpty()) {
            builder.filter = filter;
        }
        if (tag != null && !tag.isEmpty()) {
            builder.tag = tag;
        }
        if (excludeTag != null && !excludeTag.isEmpty()) {
            builder.excludeTag = excludeTag;
        }
        if (seed != 0L) {
            builder.seed = seed;
        }
        builder.updateSnapshots = updateSnapshots;
        builder.ci = ci;
        if (workers > 0) {
            builder.workers = workers;
        }
        if (timeoutMs > 0) {
            builder.timeoutMs = timeoutMs;
        }
        if (reportsDirectory != null) {
            builder.reportJunitDir = reportsDirectory.toPath().toAbsolutePath().normalize();
        }
        if (jsonReportFile != null) {
            builder.reportJson = jsonReportFile.toPath().toAbsolutePath().normalize();
        }

        TestConfig config = builder.build();
        List<Path> discovered;
        try {
            discovered = TestDiscovery.discoverTestFiles(config);
        } catch (IOException e) {
            throw new MojoExecutionException("Failed to discover Babble test files", e);
        }
        if (discovered.isEmpty()) {
            if (failIfNoTests) {
                throw new MojoFailureException("No Babble *_test.ba files found under " + root);
            }
            getLog().info("No Babble *_test.ba files found; skipping babble:test");
            return;
        }

        List<Path> classpath;
        try {
            classpath = toPaths(project.getTestClasspathElements());
        } catch (DependencyResolutionRequiredException e) {
            throw new MojoExecutionException("Failed to resolve test classpath", e);
        }

        try (URLClassLoader loader = ProjectClassLoaderFactory.create(classpath);
                UnitTestRunner runner = new UnitTestRunner()) {
            runner.setUserClassLoader(loader);
            RunSnapshot snapshot =
                    runner.run(
                            config,
                            List.of("maven:test"),
                            Set.of(),
                            null,
                            UnitTestRunner.NOOP_LISTENER,
                            () -> false);

            if (config.reportJunitDir() != null) {
                TestResultModel.writeJunitXml(snapshot, config.reportJunitDir());
            }
            if (config.reportJson() != null) {
                Path parent = config.reportJson().getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Files.writeString(
                        config.reportJson(),
                        TestResultModel.toJson(snapshot),
                        StandardCharsets.UTF_8);
            }

            String summary = TestResultModel.formatTerminal(snapshot, false);
            for (String line : summary.split("\\R")) {
                if (snapshot.ok()) {
                    getLog().info(line);
                } else {
                    getLog().error(line);
                }
            }

            if (!snapshot.ok()) {
                throw new MojoFailureException(
                        "Babble unit tests failed: "
                                + snapshot.summary().failed()
                                + " failed, "
                                + snapshot.summary().errored()
                                + " errored, "
                                + snapshot.summary().timedOut()
                                + " timed out, "
                                + snapshot.summary().parityDivergences()
                                + " parity divergences");
            }
        } catch (IOException e) {
            throw new MojoExecutionException("Error executing Babble unit tests", e);
        }
    }
}
