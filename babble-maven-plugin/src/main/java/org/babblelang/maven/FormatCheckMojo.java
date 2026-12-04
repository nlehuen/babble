package org.babblelang.maven;

import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;

/** Fails the build if any {@code .ba} source file is not formatter-clean ({@code BIP055} §4.2). */
@Mojo(name = "format-check", defaultPhase = LifecyclePhase.VALIDATE, threadSafe = true)
public final class FormatCheckMojo extends AbstractFormatMojo {
    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        runFormat(true);
    }
}
