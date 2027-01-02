package org.babblelang.tests;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringWriter;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import javax.script.ScriptContext;
import javax.script.ScriptException;
import javax.script.SimpleScriptContext;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.babblelang.compiler.AotResult;
import org.babblelang.compiler.Babblec;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.runtime.jvm.Callable;
import org.babblelang.runtime.jvm.Launcher;
import org.babblelang.runtime.jvm.Members;
import org.babblelang.runtime.jvm.Module;
import org.babblelang.runtime.jvm.ProgramIndex;
import org.babblelang.runtime.jvm.ScriptRuntime;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Unit tests for {@code BIP055-I1}: isolated {@code babble.classLoader} resolution, {@link
 * Babblec#compileDirectory}, and library-mode {@link ProgramIndex} / {@link Launcher}.
 */
public class AotDirectoryAndClassLoaderTestCase {
    @TempDir Path tempDir;

    private static final class FilteredRuntimeClassLoader extends ClassLoader {
        private final ClassLoader runtimeDelegate;

        FilteredRuntimeClassLoader(ClassLoader runtimeDelegate) {
            super(ClassLoader.getPlatformClassLoader());
            this.runtimeDelegate = runtimeDelegate;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.startsWith("org.babblelang.runtime.jvm.")
                    || name.startsWith("org.babblelang.common.")
                    || name.startsWith("org.babblelang.effects.")) {
                Class<?> c = runtimeDelegate.loadClass(name);
                if (resolve) {
                    resolveClass(c);
                }
                return c;
            }
            return super.loadClass(name, resolve);
        }
    }

    private Path compileJavaSources(Map<String, String> sources) throws IOException {
        Path srcDir = Files.createDirectories(tempDir.resolve("java-src"));
        Path outDir = Files.createDirectories(tempDir.resolve("java-classes"));
        List<String> fileArgs = new java.util.ArrayList<>();
        fileArgs.add("-d");
        fileArgs.add(outDir.toString());
        for (Map.Entry<String, String> entry : sources.entrySet()) {
            Path p = srcDir.resolve(entry.getKey());
            Files.createDirectories(p.getParent());
            Files.writeString(p, entry.getValue(), StandardCharsets.UTF_8);
            fileArgs.add(p.toString());
        }
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        Assertions.assertNotNull(compiler, "JDK JavaCompiler required");
        int rc = compiler.run(null, null, null, fileArgs.toArray(String[]::new));
        Assertions.assertEquals(0, rc, "javac failed on test fixture");
        return outDir;
    }

    @Test
    public void compileDirectoryProducesLooseClassesAndLibraryIndexWithoutRuntime()
            throws Exception {
        Path srcRoot = Files.createDirectories(tempDir.resolve("src"));
        Path outDir = Files.createDirectories(tempDir.resolve("classes"));
        Files.createDirectories(srcRoot.resolve("math"));
        Files.writeString(
                srcRoot.resolve("math/base.ba"),
                "export def add = fn (a: int, b: int): int -> ( a + b )\n",
                StandardCharsets.UTF_8);
        Files.writeString(
                srcRoot.resolve("math/calc.ba"),
                "def base = import(\"base.ba\")\n"
                        + "export def tripleAdd = fn (x: int): int -> ( base.add(x, x) + x )\n",
                StandardCharsets.UTF_8);

        ScriptContext ctx = new SimpleScriptContext();
        ctx.setErrorWriter(new StringWriter());
        AotResult result =
                Babblec.compileDirectory(
                        srcRoot, outDir, List.of(), null, ctx, 1, false, true, List.of(), true,
                        null, null);

        Assertions.assertEquals(2, result.moduleCount());
        Assertions.assertNull(result.programIndex().main());
        Assertions.assertEquals(
                Set.of("math/base.ba", "math/calc.ba"), result.programIndex().modules().keySet());
        Assertions.assertEquals(
                Set.of("math/base.ba"), result.moduleDependencies().get("math/calc.ba"));
        Assertions.assertTrue(Files.exists(outDir.resolve("babble/modules.index")));
        Assertions.assertTrue(Files.exists(outDir.resolve("babble/math/base/BaseBa.class")));
        Assertions.assertTrue(Files.exists(outDir.resolve("babble/math/calc/CalcBa.class")));

        // Verify no babble-runtime classes were bundled into outputDirectory.
        try (Stream<Path> walk = Files.walk(outDir)) {
            List<String> runtimeFiles =
                    walk.filter(Files::isRegularFile)
                            .map(p -> outDir.relativize(p).toString().replace('\\', '/'))
                            .filter(p -> p.startsWith("org/babblelang/runtime/"))
                            .toList();
            Assertions.assertEquals(List.of(), runtimeFiles);
        }

        // Load and run the compiled library module via Launcher.open with a URLClassLoader.
        try (URLClassLoader cl =
                new URLClassLoader(
                        new URL[] {outDir.toUri().toURL()}, getClass().getClassLoader())) {
            Launcher launcher = Launcher.open(cl, new StringWriter(), List.of());
            Module calc = launcher.loadModule("math/calc.ba");
            Callable tripleAdd = (Callable) Members.select(calc, "tripleAdd", "calc");
            Object val =
                    tripleAdd.call(
                            new ScriptRuntime(null, null, null), new Object[] {7}, null, null);
            Assertions.assertEquals(21, val);
        }
    }

    @Test
    public void targetClassLoaderResolvesProjectJavaClassesAndHidesCompilerInternals()
            throws Exception {
        Path javaClasses =
                compileJavaSources(
                        Map.of(
                                "demo/Greeter.java",
                                """
                                package demo;
                                public interface Greeter {
                                    String greet(String who);
                                }
                                """,
                                "demo/Helper.java",
                                """
                                package demo;
                                public final class Helper {
                                    public static String shout(String s) {
                                        return s.concat("!");
                                    }
                                }
                                """));

        Path baSrc = Files.createDirectories(tempDir.resolve("ba-src"));
        Path baOut = Files.createDirectories(tempDir.resolve("ba-classes"));
        Files.writeString(
                baSrc.resolve("impl.ba"),
                """
                def demo = import("demo")
                export def LoudGreeter = class () implements demo.Greeter (
                    def greet = fn (who: string?): string? -> (
                        def s = if (who != null) then (who) else ("")
                        demo.Helper.shout("hi " + s)
                    )
                )
                export def make = fn (): demo.Greeter -> ( LoudGreeter() )
                """,
                StandardCharsets.UTF_8);

        ClassLoader filteredParent =
                new FilteredRuntimeClassLoader(Launcher.class.getClassLoader());
        try (URLClassLoader projectLoader =
                new URLClassLoader(new URL[] {javaClasses.toUri().toURL()}, filteredParent)) {
            ScriptContext ctx = new SimpleScriptContext();
            StringWriter errs = new StringWriter();
            ctx.setErrorWriter(errs);

            AotResult res =
                    Babblec.compileDirectory(
                            baSrc,
                            baOut,
                            List.of(),
                            null,
                            ctx,
                            1,
                            false,
                            true,
                            List.of(),
                            true,
                            projectLoader,
                            null);
            Assertions.assertEquals(1, res.moduleCount(), errs.toString());

            // Verify compiler internals (parser) are hidden from babble.classLoader.
            BabbleScriptEngine isolatedEngine =
                    (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
            ScriptContext badCtx = new SimpleScriptContext();
            badCtx.setErrorWriter(new StringWriter());
            isolatedEngine.setContext(badCtx);
            isolatedEngine.put(BabbleScriptEngine.CLASS_LOADER, projectLoader);
            Assertions.assertThrows(
                    ScriptException.class,
                    () ->
                            isolatedEngine.compile(
                                    "def parser = import(\"org.babblelang.parser\")\n"
                                            + "def x: parser.AstParser? = null\n"));
        }

        // Load compiled Babble class together with compiled Java classes and invoke via Java
        // interface.
        try (URLClassLoader runLoader =
                new URLClassLoader(
                        new URL[] {javaClasses.toUri().toURL(), baOut.toUri().toURL()},
                        filteredParent)) {
            Launcher launcher = Launcher.open(runLoader, new StringWriter(), List.of());
            Module impl = launcher.loadModule("impl.ba");
            Callable make = (Callable) Members.select(impl, "make", "impl");
            Object greeter =
                    make.call(new ScriptRuntime(null, null, null), new Object[0], null, null);
            Class<?> greeterIface = runLoader.loadClass("demo.Greeter");
            Assertions.assertTrue(greeterIface.isInstance(greeter));
            Object greeted =
                    greeterIface.getMethod("greet", String.class).invoke(greeter, "babble");
            Assertions.assertEquals("hi babble!", greeted);
        }
    }

    @Test
    public void programIndexSupportsLibraryModeAndRejectsUnknownMain() throws Exception {
        ProgramIndex lib =
                new ProgramIndex(
                        null,
                        null,
                        Map.of(
                                "a.ba",
                                new ProgramIndex.Entry(
                                        "a.ba", "a.ba", "babble.a$ba", new String[] {"x"})));
        StringWriter w = new StringWriter();
        lib.write(w);
        Assertions.assertFalse(w.toString().contains("main\t"), w.toString());
        ProgramIndex roundTripped =
                ProgramIndex.read(
                        new ByteArrayInputStream(w.toString().getBytes(StandardCharsets.UTF_8)));
        Assertions.assertNull(roundTripped.main());
        Assertions.assertTrue(roundTripped.modules().containsKey("a.ba"));

        String bad = "main\tmissing.ba\nmodule\ta.ba\ta.ba\tbabble.a$ba\tx\n";
        Assertions.assertThrows(
                IOException.class,
                () ->
                        ProgramIndex.read(
                                new ByteArrayInputStream(bad.getBytes(StandardCharsets.UTF_8))));

        ProgramIndex withJdk = new ProgramIndex(null, null, lib.modules(), null, 25);
        StringWriter jw = new StringWriter();
        withJdk.write(jw);
        Assertions.assertTrue(jw.toString().contains("jdk\t25\n"), jw.toString());
        ProgramIndex readJdk =
                ProgramIndex.read(
                        new ByteArrayInputStream(jw.toString().getBytes(StandardCharsets.UTF_8)));
        Assertions.assertEquals(25, readJdk.jdkFeature());
        for (String badJdk : new String[] {"jdk\t0\n", "jdk\t-1\n", "jdk\tabc\n"}) {
            Assertions.assertThrows(
                    IOException.class,
                    () ->
                            ProgramIndex.read(
                                    new ByteArrayInputStream(
                                            badJdk.getBytes(StandardCharsets.UTF_8))));
        }
    }
}
