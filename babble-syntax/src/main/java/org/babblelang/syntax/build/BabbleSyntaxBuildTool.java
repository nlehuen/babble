package org.babblelang.syntax.build;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;
import javax.script.ScriptContext;
import javax.script.SimpleScriptContext;
import org.babblelang.backend.jvm.JvmAotCompiler;
import org.babblelang.compiler.AotRequest;
import org.babblelang.compiler.AotResult;
import org.babblelang.engine.EngineDiagnostics;

/**
 * Build-time driver executed during {@code babble-syntax} {@code process-classes}: precompiles
 * {@code babble/syntax/*.ba}, {@code babble/format/*.ba}, and (when present) {@code
 * babble/types/*.ba} at {@code -O2} into loose JVM {@code .class} files and {@code
 * babble/modules.index}, skipping recompilation when the SHA-256 input fingerprint is unchanged
 * ({@code BIP086-I7}).
 */
public final class BabbleSyntaxBuildTool {
    private static final String STAMP_NAME = ".babble-syntax-jvm.sha256";

    private BabbleSyntaxBuildTool() {}

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            throw new IllegalArgumentException(
                    "Usage: BabbleSyntaxBuildTool <babbleSrcDir> <classesDir>");
        }
        Path babbleSrcDir = Path.of(args[0]).toAbsolutePath().normalize();
        Path classesDir = Path.of(args[1]).toAbsolutePath().normalize();
        Files.createDirectories(classesDir);

        List<String> roots = new java.util.ArrayList<>();
        roots.add("babble/syntax/parser_resilient.ba");
        roots.add("babble/format/formatter.ba");
        if (Files.isRegularFile(babbleSrcDir.resolve("babble/types/api.ba"))) {
            roots.add("babble/types/api.ba");
        }

        String digest = hashTree(babbleSrcDir, roots);
        Path stamp = classesDir.resolve(STAMP_NAME);
        Path index = classesDir.resolve("babble/modules.index");
        if (Files.isRegularFile(index)
                && Files.isRegularFile(stamp)
                && digest.equals(Files.readString(stamp, StandardCharsets.UTF_8).trim())) {
            System.out.println("[babble-syntax] Pure-Babble JVM classes up-to-date (SHA-256 skip)");
            return;
        }

        SimpleScriptContext ctx = new SimpleScriptContext();
        StringWriter err = new StringWriter();
        ctx.setErrorWriter(err);
        ctx.setAttribute(EngineDiagnostics.DENY_WARNINGS, true, ScriptContext.ENGINE_SCOPE);

        try {
            AotRequest req =
                    AotRequest.classDirectory(
                            babbleSrcDir,
                            classesDir,
                            List.copyOf(roots),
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
            Files.writeString(stamp, digest + "\n", StandardCharsets.UTF_8);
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

    private static String hashTree(Path dir, List<String> roots) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(("v1:" + String.join(",", roots) + "\n").getBytes(StandardCharsets.UTF_8));
            if (Files.isDirectory(dir)) {
                try (Stream<Path> walk = Files.walk(dir)) {
                    List<Path> files =
                            walk.filter(Files::isRegularFile)
                                    .filter(p -> p.toString().endsWith(".ba"))
                                    .sorted()
                                    .toList();
                    for (Path f : files) {
                        String rel = dir.relativize(f).toString().replace('\\', '/');
                        md.update(rel.getBytes(StandardCharsets.UTF_8));
                        md.update((byte) 0);
                        md.update(Files.readAllBytes(f));
                        md.update((byte) 0);
                    }
                }
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
