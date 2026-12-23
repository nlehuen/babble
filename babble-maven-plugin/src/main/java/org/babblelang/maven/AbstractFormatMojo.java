package org.babblelang.maven;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import javax.script.ScriptException;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.project.MavenProject;
import org.babblelang.format.Formatter;

/** Shared formatting logic for {@code babble:format} and {@code babble:format-check}. */
abstract class AbstractFormatMojo extends AbstractMojo {

    @Parameter(defaultValue = "${project}", readonly = true, required = true)
    protected MavenProject project;

    /** Root directory for main {@code .ba} modules. */
    @Parameter(
            property = "babble.sourceDirectory",
            defaultValue = "${project.basedir}/src/main/babble")
    protected File sourceDirectory;

    /** Root directory for test {@code .ba} modules. */
    @Parameter(
            property = "babble.testSourceDirectory",
            defaultValue = "${project.basedir}/src/test/babble")
    protected File testSourceDirectory;

    /** Optional explicit list of directories to format/check (overrides default source dirs). */
    @Parameter protected List<File> directories = new ArrayList<>();

    /** Ant-style include patterns for {@code .ba} files. */
    @Parameter protected List<String> includes = new ArrayList<>();

    /** Ant-style exclude patterns for {@code .ba} files. */
    @Parameter protected List<String> excludes = new ArrayList<>();

    /** Skip execution of this Mojo. */
    @Parameter(property = "babble.skip", defaultValue = "false")
    protected boolean skip;

    protected void runFormat(boolean checkOnly)
            throws MojoExecutionException, MojoFailureException {
        if (skip) {
            getLog().info("Skipping Babble formatting (babble.skip=true)");
            return;
        }
        List<Path> targets = resolveTargetFiles();
        if (targets.isEmpty()) {
            getLog().info("No Babble source files to format");
            return;
        }
        Path baseDir = project.getBasedir().toPath().toAbsolutePath().normalize();
        List<Path> dirty = new ArrayList<>();
        int checked = 0;
        for (Path file : targets) {
            checked++;
            String display = displayPath(baseDir, file);
            try {
                String original = Files.readString(file, StandardCharsets.UTF_8);
                String formatted = Formatter.format(original, display);
                if (!original.equals(formatted)) {
                    dirty.add(file);
                    if (checkOnly) {
                        getLog().error("Unformatted Babble file: " + display);
                    } else {
                        Files.writeString(file, formatted, StandardCharsets.UTF_8);
                        getLog().info("Formatted " + display);
                    }
                }
            } catch (ScriptException e) {
                throw new MojoFailureException(
                        "Failed to format Babble file " + display + ": " + e.getMessage(), e);
            } catch (IOException e) {
                throw new MojoExecutionException("I/O error formatting " + display, e);
            }
        }
        if (checkOnly) {
            if (!dirty.isEmpty()) {
                throw new MojoFailureException(
                        dirty.size()
                                + " Babble source file"
                                + (dirty.size() == 1 ? " is" : "s are")
                                + " not formatted; run 'mvn babble:format' to fix.");
            }
            getLog().info(
                            "All "
                                    + checked
                                    + " Babble source file"
                                    + (checked == 1 ? "" : "s")
                                    + " are properly formatted");
        } else {
            getLog().info(
                            "Formatted "
                                    + dirty.size()
                                    + " of "
                                    + checked
                                    + " Babble source file"
                                    + (checked == 1 ? "" : "s"));
        }
    }

    private List<Path> resolveTargetFiles() throws MojoExecutionException {
        List<Path> roots = new ArrayList<>();
        if (directories != null && !directories.isEmpty()) {
            for (File dir : directories) {
                if (dir != null) {
                    roots.add(dir.toPath().toAbsolutePath().normalize());
                }
            }
        } else {
            if (sourceDirectory != null) {
                roots.add(sourceDirectory.toPath().toAbsolutePath().normalize());
            }
            if (testSourceDirectory != null) {
                roots.add(testSourceDirectory.toPath().toAbsolutePath().normalize());
            }
        }
        Set<Path> uniqueFiles = new LinkedHashSet<>();
        for (Path root : roots) {
            if (!Files.isDirectory(root)) {
                continue;
            }
            try {
                for (String rel : SourceDiscovery.discover(root, includes, excludes)) {
                    uniqueFiles.add(root.resolve(rel).normalize());
                }
            } catch (IOException e) {
                throw new MojoExecutionException("Failed to scan directory " + root, e);
            }
        }
        return new ArrayList<>(uniqueFiles);
    }

    private static String displayPath(Path baseDir, Path file) {
        if (file.startsWith(baseDir)) {
            return SourceDiscovery.toPosix(baseDir.relativize(file));
        }
        return file.toString();
    }
}
