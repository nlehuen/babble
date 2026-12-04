package org.babblelang.maven;

import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.Mojo;

/** Formats {@code .ba} source files in place ({@code BIP055} §4.2). */
@Mojo(name = "format", threadSafe = true)
public final class FormatMojo extends AbstractFormatMojo {
    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        runFormat(false);
    }
}
