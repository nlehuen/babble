package org.babblelang.syntax.build;

import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.script.SimpleScriptContext;
import org.babblelang.backend.jvm.JvmAotCompiler;
import org.babblelang.compiler.AotRequest;
import org.babblelang.compiler.AotResult;

/**
 * Build-time driver executed during {@code babble-syntax} {@code process-classes}: precompiles
 * {@code babble/syntax/*.ba} and {@code babble/format/*.ba} at {@code -O2} into loose JVM {@code
 * .class} files and {@code babble/modules.index}.
 */
public final class BabbleSyntaxBuildTool {
    private BabbleSyntaxBuildTool() {}

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            throw new IllegalArgumentException(
                    "Usage: BabbleSyntaxBuildTool <babbleSrcDir> <classesDir>");
        }
        Path babbleSrcDir = Path.of(args[0]).toAbsolutePath().normalize();
        Path classesDir = Path.of(args[1]).toAbsolutePath().normalize();
        Files.createDirectories(classesDir);

        SimpleScriptContext ctx = new SimpleScriptContext();
        StringWriter err = new StringWriter();
        ctx.setErrorWriter(err);

        try {
            AotRequest req =
                    AotRequest.classDirectory(
                            babbleSrcDir,
                            classesDir,
                            List.of(
                                    "babble/syntax/parser_resilient.ba",
                                    "babble/format/formatter.ba"),
                            null,
                            ctx,
                            2,
                            false,
                            false,
                            List.of(babbleSrcDir),
                            true,
                            BabbleSyntaxBuildTool.class.getClassLoader(),
                            null);
            AotResult res = JvmAotCompiler.compileDirectory(req);
            System.out.println(
                    "[babble-syntax] Precompiled "
                            + res.moduleCount()
                            + " pure-Babble JVM modules (-O2) -> "
                            + classesDir);
        } catch (Exception e) {
            String diagOut = err.toString();
            if (!diagOut.isEmpty()) {
                System.err.println(diagOut);
            }
            throw e;
        }
    }
}
