package org.babblelang.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringWriter;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.attribute.PermittedSubclassesAttribute;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.script.ScriptContext;
import javax.script.ScriptException;
import javax.script.SimpleScriptContext;
import org.babblelang.backend.jvm.JvmAotCompiler;
import org.babblelang.compiler.AotRequest;
import org.babblelang.compiler.AotResult;
import org.babblelang.engine.EngineDiagnostics;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Focused JVM-level unit tests for {@code BIP099} properties that {@code .batest.md} cannot observe
 * directly: transitive AOT error deduplication ({@code BIP099-D9}) and JVM {@code
 * PermittedSubclassesAttribute} emission on {@code sealed interface} classfiles ({@code
 * BIP099-D2}).
 */
public class Bip099UxAndSealedTestCase {

    @Test
    public void transitiveAotBuildPrintsLeafErrorExactlyOnce(@TempDir Path tempDir)
            throws Exception {
        Path srcDir = tempDir.resolve("src");
        Path outDir = tempDir.resolve("classes");
        Files.createDirectories(srcDir);
        Files.writeString(
                srcDir.resolve("leaf.ba"),
                "export def broken = fn (): int -> (missingHelper(1))\n");
        Files.writeString(
                srcDir.resolve("mid_a.ba"),
                "def leaf = import(\"leaf.ba\")\nexport def a = fn (): int -> (leaf.broken())\n");
        Files.writeString(
                srcDir.resolve("mid_b.ba"),
                "def leaf = import(\"leaf.ba\")\nexport def b = fn (): int -> (leaf.broken())\n");
        Files.writeString(
                srcDir.resolve("mid_c.ba"),
                "def a = import(\"mid_a.ba\")\ndef b = import(\"mid_b.ba\")\ndef leaf = import(\"leaf.ba\")\n"
                        + "export def c = fn (): int -> (a.a() + b.b() + leaf.broken())\n");
        Files.writeString(
                srcDir.resolve("root1.ba"),
                "def c = import(\"mid_c.ba\")\ndef a = import(\"mid_a.ba\")\nexport def r1 = fn (): int -> (c.c() + a.a())\n");
        Files.writeString(
                srcDir.resolve("root2.ba"),
                "def c = import(\"mid_c.ba\")\ndef b = import(\"mid_b.ba\")\nexport def r2 = fn (): int -> (c.c() + b.b())\n");

        SimpleScriptContext ctx = new SimpleScriptContext();
        StringWriter err = new StringWriter();
        ctx.setErrorWriter(err);
        ctx.setAttribute(EngineDiagnostics.DIAGNOSTICS_FORMAT, "rich", ScriptContext.ENGINE_SCOPE);

        AotRequest req =
                AotRequest.classDirectory(
                        srcDir,
                        outDir,
                        List.of("root1.ba", "root2.ba"),
                        null,
                        ctx,
                        1,
                        false,
                        false,
                        List.of(srcDir),
                        true,
                        null,
                        null);
        assertThrows(ScriptException.class, () -> JvmAotCompiler.compileDirectory(req));
        String rendered = err.toString();
        int count = rendered.split("No such name: missingHelper", -1).length - 1;
        assertEquals(1, count, "Leaf error must be printed exactly once, got:\n" + rendered);
        assertFalse(
                rendered.contains("violates deterministic guarantee"),
                "Type.ERROR must not trigger cascading determinism errors:\n" + rendered);
    }

    @Test
    public void sealedInterfaceEmitsVerifiedPermittedSubclassesAttribute(@TempDir Path tempDir)
            throws Exception {
        Path srcDir = tempDir.resolve("src");
        Path outDir = tempDir.resolve("classes");
        Files.createDirectories(srcDir);
        Files.writeString(
                srcDir.resolve("adt.ba"),
                """
                export def Expr = sealed interface ()
                export def Num = record (v: int) implements Expr
                export def Zero = record () implements Expr
                """);

        SimpleScriptContext ctx = new SimpleScriptContext();
        StringWriter err = new StringWriter();
        ctx.setErrorWriter(err);
        AotRequest req =
                AotRequest.classDirectory(
                        srcDir,
                        outDir,
                        List.of("adt.ba"),
                        null,
                        ctx,
                        1,
                        false,
                        false,
                        List.of(srcDir),
                        true,
                        null,
                        null);
        AotResult res = JvmAotCompiler.compileDirectory(req);
        assertTrue(res.moduleCount() >= 1);

        boolean foundSealed = false;
        try (var stream = Files.walk(outDir)) {
            for (Path p : stream.filter(f -> f.toString().endsWith(".class")).toList()) {
                byte[] bytes = Files.readAllBytes(p);
                List<VerifyError> verifyErrors = ClassFile.of().verify(bytes);
                assertTrue(
                        verifyErrors.isEmpty(),
                        "ClassFile.verify failed for " + p + ": " + verifyErrors);
                ClassModel model = ClassFile.of().parse(bytes);
                if (p.getFileName().toString().equals("Expr.class")) {
                    PermittedSubclassesAttribute attr =
                            model.findAttribute(Attributes.permittedSubclasses()).orElse(null);
                    if (attr != null) {
                        foundSealed = true;
                        assertEquals(2, attr.permittedSubclasses().size());
                    }
                }
            }
        }
        assertTrue(foundSealed, "Expected PermittedSubclassesAttribute on sealed interface Expr");
    }
}
