package org.babblelang.tests;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarFile;
import java.util.stream.Collectors;
import javax.script.ScriptContext;
import javax.script.ScriptException;
import javax.script.SimpleScriptContext;
import org.babblelang.compiler.Babblec;
import org.babblelang.runtime.jvm.ProgramIndex;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code babblec} (BIP006 §5): a program compiled ahead of time into a jar, run in a fresh JVM with
 * that jar alone on its class path.
 */
public class BabblecTestCase {
    @TempDir Path directory;

    private final StringWriter errors = new StringWriter();

    private void file(String name, String content) throws IOException {
        Path path = directory.resolve(name);
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    private ProgramIndex compile(String main, String jar) throws Exception {
        ScriptContext context = new SimpleScriptContext();
        context.setErrorWriter(errors);
        return Babblec.compile(directory.resolve(main), directory, directory.resolve(jar), context);
    }

    record Run(int status, String out, String err) {}

    /**
     * {@code java -jar <jar> args…}, from another directory, with nothing else on the class path.
     */
    private Run run(String jar, String... args) throws Exception {
        List<String> command = new ArrayList<>();
        command.add("-jar");
        command.add(directory.resolve(jar).toString());
        Collections.addAll(command, args);
        return java(command);
    }

    /**
     * {@code java [-Dproperty…] -cp <jar>:<Babble> org.babblelang.runtime.jvm.Launcher args…}: with
     * Babble on the class path, as this test runs with it. Properties are the arguments that start
     * with "-D".
     */
    private Run runWithBabble(String jar, String... args) throws Exception {
        List<String> command = new ArrayList<>();
        int i = 0;
        for (; i < args.length && args[i].startsWith("-D"); i++) {
            command.add(args[i]);
        }
        command.add("-cp");
        command.add(
                directory.resolve(jar)
                        + java.io.File.pathSeparator
                        + System.getProperty("java.class.path"));
        command.add("org.babblelang.runtime.jvm.Launcher");
        command.addAll(List.of(args).subList(i, args.length));
        return java(command);
    }

    private Run java(List<String> arguments) throws Exception {
        Path elsewhere = Files.createDirectories(directory.resolve("elsewhere"));
        List<String> command = new ArrayList<>();
        command.add(ProcessHandle.current().info().command().orElse("java"));
        command.addAll(arguments);
        ProcessBuilder builder = new ProcessBuilder(command).directory(elsewhere.toFile());
        builder.environment().remove("JAVA_TOOL_OPTIONS");
        builder.environment().remove("CLASSPATH");
        Process process = builder.start();
        String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String err = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        Assertions.assertTrue(process.waitFor(60, TimeUnit.SECONDS), "the program did not finish");
        return new Run(process.exitValue(), out, err);
    }

    private static final String SHAPES =
            "export def Shape = interface ( def area: fn (): double; def describe = fn () -> ( \"area \" + this.area() ) )\n";

    private void program() throws IOException {
        file("lib/shapes.ba", SHAPES);
        file(
                "lib/square.ba",
                "def shapes = import(\"shapes.ba\")\n"
                        + "var made = 0\n"
                        + "export def Square = class (def side: int) implements shapes.Shape ( def area = fn (): double -> ( 1.0 * this.side * this.side ) )\n"
                        + "export def make = fn io (side: int) -> ( made = made + 1; Square(side) )\n"
                        + "export def count = fn volatile () -> ( made )\n");
        file(
                "main.ba",
                "def square = import(\"lib/square.ba\")\n"
                        + "println(square.make(3).describe(), \" \", args.get(0), \" \", args.size())\n"
                        + "import(\"lib/square.ba\").make(2)\n"
                        + "println(\"made \", square.count())\n");
    }

    @Test
    public void aCompiledProgramRunsOnItsOwn() throws Exception {
        program();
        ProgramIndex index = compile("main.ba", "app.jar");
        Assertions.assertEquals("main.ba", index.main());
        Assertions.assertEquals(
                List.of("main.ba", "lib/shapes.ba", "lib/square.ba"),
                List.copyOf(index.modules().keySet()));
        Run run = run("app.jar", "hello", "world");
        Assertions.assertEquals(0, run.status(), run.err());
        // The modules run once, share their state, and the program gets its arguments.
        Assertions.assertEquals(
                "area 9.0 hello 2" + System.lineSeparator() + "made 2" + System.lineSeparator(),
                run.out());
    }

    @Test
    public void theJarHoldsTheProgramAndTheRuntimeOnly() throws Exception {
        program();
        compile("main.ba", "app.jar");
        try (JarFile jar = new JarFile(directory.resolve("app.jar").toFile())) {
            Assertions.assertEquals(
                    "org.babblelang.runtime.jvm.Launcher",
                    jar.getManifest().getMainAttributes().getValue("Main-Class"));
            List<String> names = jar.stream().map(e -> e.getName()).collect(Collectors.toList());
            Assertions.assertTrue(names.contains(ProgramIndex.RESOURCE), names.toString());
            Assertions.assertTrue(names.contains("babble/main/MainBa.class"), names.toString());
            Assertions.assertTrue(
                    names.contains("babble/lib/square/SquareBa.class"), names.toString());
            Assertions.assertTrue(
                    names.contains("org/babblelang/runtime/jvm/Bootstrap.class"), names.toString());
            for (String name : names) {
                Assertions.assertFalse(
                        name.startsWith("org/antlr/")
                                || name.startsWith("org/objectweb/")
                                || name.startsWith("org/babblelang/parser/")
                                || name.startsWith("org/babblelang/analysis/")
                                || name.startsWith("org/babblelang/compiler/")
                                || (name.startsWith("org/babblelang/engine/")
                                        && !name.startsWith("org/babblelang/runtime/jvm/natives/")),
                        name);
            }
        }
    }

    @Test
    public void aProgramThatFailsSaysWhereAndExitsWithOne() throws Exception {
        file(
                "lib/broken.ba",
                "def id = fn (v: any?): any? -> ( v )\n"
                        + "export def y = fn io (): int -> ( 1 + (id(null) as int) )\n"
                        + "export def inlinedY = fn (): int -> ( 1 + (id(null) as int) )");
        file("main.ba", "println(\"started\")\nimport(\"lib/broken.ba\").y()");
        compile("main.ba", "app.jar");
        Run run = run("app.jar");
        Assertions.assertEquals(1, run.status());
        Assertions.assertEquals("started" + System.lineSeparator(), run.out());
        Assertions.assertTrue(
                run.err().contains("error[E0602]: Type error: expected int, got null")
                        && run.err().contains("--> lib/broken.ba:2")
                        && run.err().contains("at y (lib/broken.ba:2)")
                        && run.err().contains("at <module> (main.ba:2)"),
                run.err());

        file("main_dbg.ba", "println(\"started\")\nimport(\"lib/broken.ba\").inlinedY()");
        ScriptContext dbgCtx = new SimpleScriptContext();
        dbgCtx.setErrorWriter(errors);
        Babblec.compile(
                directory.resolve("main_dbg.ba"),
                directory,
                directory.resolve("app_dbg.jar"),
                dbgCtx,
                null,
                true);
        Run dbgRun = run("app_dbg.jar");
        Assertions.assertEquals(1, dbgRun.status());
        Assertions.assertEquals("started" + System.lineSeparator(), dbgRun.out());
        Assertions.assertTrue(
                dbgRun.err().contains("error[E0602]: Type error: expected int, got null")
                        && dbgRun.err().contains("--> lib/broken.ba:3")
                        && dbgRun.err().contains("at inlinedY")
                        && dbgRun.err().contains("(lib/broken.ba:3)")
                        && dbgRun.err().contains("at <module> (main_dbg.ba:2)"),
                dbgRun.err());
    }

    @Test
    public void dynamicImportsFindOnlyWhatTheJarHolds() throws Exception {
        file(
                "lib/a.ba",
                "export def loaded: mut java.util.Map of (string, string) = java.util.HashMap()\nloaded.put(\"a\", \"a\")");
        file("lib/b.ba", "import(\"a.ba\").loaded.put(\"b\", \"b\")");
        file(
                "main.ba",
                "def a = import(\"lib/a.ba\")\n"
                        + "def load = fn io (n: string): string -> ( import(\"lib/\" + n + \".ba\"); a.loaded.get(n) as string )\n"
                        + "println(load(\"a\"))\n"
                        + "println(load(\"b\"))\n");
        compile("main.ba", "app.jar");
        Run run = run("app.jar");
        // lib/a.ba is imported statically too: it is in the jar. lib/b.ba isn't.
        Assertions.assertEquals("a" + System.lineSeparator(), run.out());
        Assertions.assertEquals(1, run.status());
        Assertions.assertTrue(
                run.err()
                        .contains(
                                "Cannot import lib/b.ba: a compiled program only has the modules it imports statically"),
                run.err());
    }

    @Test
    public void aProgramCompilesToTheSameJarEveryTime() throws Exception {
        program();
        compile("main.ba", "one.jar");
        compile("main.ba", "two.jar");
        Assertions.assertArrayEquals(
                Files.readAllBytes(directory.resolve("one.jar")),
                Files.readAllBytes(directory.resolve("two.jar")));
    }

    @Test
    public void errorsAreFoundWhenCompiling() throws Exception {
        file("main.ba", "import(\"nowhere.ba\")");
        ScriptException e =
                Assertions.assertThrows(ScriptException.class, () -> compile("main.ba", "app.jar"));
        Assertions.assertTrue(e.getMessage().contains("Cannot import nowhere.ba"), e.getMessage());
        Assertions.assertFalse(Files.exists(directory.resolve("app.jar")));

        // Modules stay under the root.
        file("app/main.ba", "import(\"../outside.ba\")");
        file("outside.ba", "export def x = 1");
        ScriptContext context = new SimpleScriptContext();
        context.setErrorWriter(errors);
        e =
                Assertions.assertThrows(
                        ScriptException.class,
                        () ->
                                Babblec.compile(
                                        directory.resolve("app/main.ba"),
                                        directory.resolve("app"),
                                        directory.resolve("app.jar"),
                                        context));
        Assertions.assertTrue(
                e.getMessage().contains("Cannot import ../outside.ba: no such module"),
                e.getMessage());
    }

    /** A program whose main script imports b, c or what it is told, dynamically. */
    private void dynamicProgram() throws IOException {
        file(
                "lib/a.ba",
                "println(\"loading a\")\nvar n = 0\nexport def next = fn io (): int -> ( n = n + 1 )\nexport def names: mut java.util.Map of (string, string) = java.util.HashMap()\nexport def actions: mut java.util.Map of (string, mut java.lang.Runnable) = java.util.HashMap()");
        file(
                "lib/b.ba",
                "def a = import(\"a.ba\")\nimport(\"c.ba\")\nexport def name = \"b, \" + (a.names.get(\"c\") as string) + \", a at \" + a.next()\na.names.put(\"b\", name)");
        file(
                "lib/c.ba",
                "def a = import(\"a.ba\")\nexport def name = \"c\"\na.names.put(\"c\", name)\ndef id = fn (v: any?): any? -> ( v )\nexport def fail = fn (): int -> ( 1 + (id(null) as int) )\na.actions.put(\"c\", java.lang.Runnable(fn () -> ( fail() )))");
        file(
                "main.ba",
                "def a = import(\"lib/a.ba\")\n"
                        + "a.next()\n"
                        + "def load = fn io (n: string): string -> ( import(\"lib/\" + n + \".ba\"); a.names.get(n) as string )\n"
                        + "var i = 0\n"
                        + "while i < args.size() then ( println(load(args.get(i) as string)); i = i + 1 )\n");
    }

    @Test
    public void withBabbleOnTheClassPathDynamicImportsCompile() throws Exception {
        dynamicProgram();
        compile("main.ba", "app.jar");
        Run run = runWithBabble("app.jar", "b", "b", "c");
        Assertions.assertEquals(0, run.status(), run.err());
        // lib/b.ba is compiled from its file, and imports lib/c.ba, compiled too, and lib/a.ba,
        // which is the jar's: it runs once, and its state is the one the main script saw.
        Assertions.assertEquals(
                String.join(
                        System.lineSeparator(),
                        "loading a",
                        "b, c, a at 2",
                        "b, c, a at 2",
                        "c",
                        ""),
                run.out());

        // Without Babble, the same jar can't.
        run = run("app.jar", "b");
        Assertions.assertEquals(1, run.status());
        Assertions.assertTrue(
                run.err()
                        .contains(
                                "Cannot import lib/b.ba: a compiled program only has the modules it imports statically"),
                run.err());
    }

    @Test
    public void compiledModulesFailLikeTheOthers() throws Exception {
        dynamicProgram();
        file("lib/bad.ba", "export def x = (\n");
        file(
                "main.ba",
                "def a = import(\"lib/a.ba\"); import(\"lib/\" + (args.get(0) as string) + \".ba\"); (a.actions.get(args.get(0)) as java.lang.Runnable).run()\n");
        compile("main.ba", "app.jar");
        Run run = runWithBabble("app.jar", "c");
        Assertions.assertEquals(1, run.status());
        Assertions.assertTrue(
                run.err().contains("error[E0602]: Type error: expected int, got null")
                        && run.err().contains("--> lib/c.ba:5"),
                run.err());

        run = runWithBabble("app.jar", "bad");
        Assertions.assertEquals(1, run.status());
        Assertions.assertTrue(
                run.err()
                        .contains(
                                "Cannot import lib/bad.ba: Syntax error: unexpected end of input in lib/bad.ba at line number 2"),
                run.err());

        run = runWithBabble("app.jar", "nope");
        Assertions.assertEquals(1, run.status());
        Assertions.assertTrue(
                run.err().contains("Cannot import lib/nope.ba: no such file: "), run.err());

        run = runWithBabble("app.jar", "../../outside");
        Assertions.assertEquals(1, run.status());
        Assertions.assertTrue(
                run.err().contains("Cannot import lib/../../outside.ba: no such module"),
                run.err());
    }

    @Test
    public void theRootIsFoundFromTheJar() throws Exception {
        dynamicProgram();
        // The jar elsewhere: the index says where the root is, relative to it.
        ScriptContext context = new SimpleScriptContext();
        context.setErrorWriter(errors);
        ProgramIndex index =
                Babblec.compile(
                        directory.resolve("main.ba"),
                        directory,
                        directory.resolve("out/bin/app.jar"),
                        context);
        Assertions.assertEquals("../..", index.root());
        Assertions.assertEquals(
                "c" + System.lineSeparator(),
                runWithBabble("out/bin/app.jar", "c")
                        .out()
                        .replace("loading a" + System.lineSeparator(), ""));

        // Moved: the root is told.
        Path moved = Files.createDirectories(directory.resolve("moved"));
        Files.copy(directory.resolve("out/bin/app.jar"), moved.resolve("app.jar"));
        Run run = runWithBabble("moved/app.jar", "c");
        Assertions.assertEquals(1, run.status());
        Assertions.assertTrue(
                run.err().contains("Cannot import lib/c.ba: no such file"), run.err());
        run = runWithBabble("moved/app.jar", "-Dbabble.root=" + directory, "c");
        Assertions.assertEquals(0, run.status(), run.err());
        Assertions.assertTrue(run.out().endsWith("c" + System.lineSeparator()), run.out());
    }

    @Test
    public void exceptionHandlingWorksInAotJar() throws Exception {
        Files.writeString(
                directory.resolve("main.ba"),
                """
                def AppErr = record (code: int, msg: string) ()
                def v = try (
                    java.lang.Integer.parseInt("bad")
                ) catch: java.lang.NumberFormatException then (
                    try (
                        throw AppErr(404, "missing")
                    ) catch e: AppErr then (
                        e.code
                    ) finally (
                        println("cleaned")
                    )
                )
                println(v)
                if args.size() > 0 then (
                    throw AppErr(500, "uncaught")
                )
                """);
        compile("main.ba", "exc.jar");
        Run ok = run("exc.jar");
        Assertions.assertEquals(0, ok.status(), ok.err());
        Assertions.assertEquals(
                "cleaned" + System.lineSeparator() + "404" + System.lineSeparator(), ok.out());

        Run fail = run("exc.jar", "boom");
        Assertions.assertEquals(1, fail.status());
        Assertions.assertTrue(fail.err().contains("AppErr(code: 500, msg: uncaught)"), fail.err());
    }

    @Test
    public void staticProgramIsTreeShakenAndGeneratesMinimalImplicits() throws Exception {
        program();
        ProgramIndex index = compile("main.ba", "trimmed.jar");
        Assertions.assertEquals("babble.$Implicits", index.implicitsClass());
        try (JarFile jar = new JarFile(directory.resolve("trimmed.jar").toFile())) {
            List<String> names = jar.stream().map(e -> e.getName()).collect(Collectors.toList());
            Assertions.assertTrue(names.contains("babble/$Implicits.class"), names.toString());
            Assertions.assertFalse(
                    names.contains("org/babblelang/runtime/jvm/Implicits.class"), names.toString());
            Assertions.assertFalse(
                    names.contains("org/babblelang/runtime/jvm/InterpretedInstance.class"),
                    names.toString());
            Assertions.assertFalse(
                    names.contains("org/babblelang/runtime/jvm/IntRange.class"), names.toString());
            Assertions.assertFalse(
                    names.contains("org/babblelang/runtime/jvm/MatchSupport.class"),
                    names.toString());
            Assertions.assertFalse(
                    names.contains("org/babblelang/runtime/jvm/natives/AssertFunction.class"),
                    names.toString());
            Assertions.assertFalse(
                    names.contains("org/babblelang/runtime/jvm/natives/ClassofFunction.class"),
                    names.toString());
        }
        Run ok = run("trimmed.jar", "ok");
        Assertions.assertEquals(0, ok.status(), ok.err());
        Assertions.assertEquals(
                "area 9.0 ok 1" + System.lineSeparator() + "made 2" + System.lineSeparator(),
                ok.out());
    }

    @Test
    public void debugFlagControlsRuntimeLocalVariableTable() throws Exception {
        program();
        compile("main.ba", "stripped.jar");
        Path dbgJar = directory.resolve("debug.jar");
        StringWriter cliOut = new StringWriter();
        StringWriter cliErr = new StringWriter();
        int status =
                org.babblelang.Main.run(
                        new String[] {
                            "-compile",
                            "-dbg",
                            directory.resolve("main.ba").toString(),
                            "-root",
                            directory.toString(),
                            "-o",
                            dbgJar.toString()
                        },
                        new java.io.BufferedReader(new java.io.StringReader("")),
                        new java.io.PrintWriter(cliOut),
                        new java.io.PrintWriter(cliErr),
                        false);
        Assertions.assertEquals(0, status, cliErr.toString());
        Assertions.assertTrue(
                Files.size(dbgJar) > Files.size(directory.resolve("stripped.jar")),
                "-dbg jar should keep LocalVariableTable attributes and be larger");
        Assertions.assertFalse(
                hasLocalVariableTable(
                        directory.resolve("stripped.jar"),
                        "org/babblelang/runtime/jvm/Launcher.class"),
                "default jar should strip LocalVariableTable from runtime classes");
        Assertions.assertTrue(
                hasLineNumberTable(
                        directory.resolve("stripped.jar"),
                        "org/babblelang/runtime/jvm/Launcher.class"),
                "default jar must preserve LineNumberTable on runtime classes");
        Assertions.assertTrue(
                hasLocalVariableTable(dbgJar, "org/babblelang/runtime/jvm/Launcher.class"),
                "-dbg jar should preserve LocalVariableTable on runtime classes");
    }

    @Test
    public void dynamicImportSkipsRuntimeTrimming() throws Exception {
        dynamicProgram();
        ProgramIndex index = compile("main.ba", "dyn.jar");
        Assertions.assertNull(index.implicitsClass());
        try (JarFile jar = new JarFile(directory.resolve("dyn.jar").toFile())) {
            List<String> names = jar.stream().map(e -> e.getName()).collect(Collectors.toList());
            Assertions.assertFalse(names.contains("babble/$Implicits.class"), names.toString());
            Assertions.assertTrue(
                    names.contains("org/babblelang/runtime/jvm/Implicits.class"), names.toString());
        }
    }

    @Test
    public void aotShakerRetainsJavaImplicitForImplementedJavaInterfaces() throws Exception {
        file(
                "main.ba",
                """
                def SingleIter = class () implements Iterator of int (
                    private var done: bool = false
                    def hasNext = fn (): bool -> (not this.done)
                    def next = fn mut (): int -> (
                        this.done = true
                        42
                    )
                )
                def SingleBox = class () implements Iterable of int (
                    def iterator = fn (): Iterator of int -> (SingleIter())
                )
                var total = 0
                for x in SingleBox() then (
                    total += x
                )
                println(total)
                """);
        ProgramIndex index = compile("main.ba", "iter.jar");
        Assertions.assertEquals("babble.$Implicits", index.implicitsClass());
        Run out = run("iter.jar");
        Assertions.assertEquals(new Run(0, "42\n", ""), out);
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    public void compiledEnumsAreRealJavaEnums() throws Exception {
        file(
                "colors.ba",
                """
                export def Color = enum of int (
                    def RED = 1
                    def GREEN = 2
                    def BLUE = 3
                    def CRIMSON = RED
                )
                """);
        file(
                "main.ba",
                """
                def c = import("colors.ba")
                println(c.Color.CRIMSON.name + ":" + c.Color.BLUE.value)
                """);
        compile("main.ba", "enums.jar");
        Run out = run("enums.jar");
        Assertions.assertEquals(new Run(0, "RED:3\n", ""), out);

        Path jarPath = directory.resolve("enums.jar");
        String enumClassName = null;
        try (JarFile jar = new JarFile(jarPath.toFile())) {
            var entries = jar.entries();
            while (entries.hasMoreElements()) {
                String name = entries.nextElement().getName();
                if (name.endsWith(".class") && name.contains("Color")) {
                    enumClassName = name.substring(0, name.length() - 6).replace('/', '.');
                    break;
                }
            }
        }
        Assertions.assertNotNull(enumClassName, "Expected compiled Color enum class in JAR");
        try (var loader =
                new java.net.URLClassLoader(
                        new java.net.URL[] {jarPath.toUri().toURL()},
                        getClass().getClassLoader())) {
            Class<?> cls = loader.loadClass(enumClassName);
            Assertions.assertTrue(cls.isEnum(), "Compiled Babble enum must be a real Java enum");
            Assertions.assertTrue(Enum.class.isAssignableFrom(cls));
            Object[] constants = cls.getEnumConstants();
            Assertions.assertNotNull(constants);
            Assertions.assertEquals(
                    3, constants.length, "Aliases must not appear in getEnumConstants");
            Assertions.assertEquals("RED", ((Enum<?>) constants[0]).name());
            Assertions.assertEquals("GREEN", ((Enum<?>) constants[1]).name());
            Assertions.assertEquals("BLUE", ((Enum<?>) constants[2]).name());
            Assertions.assertSame(constants[1], Enum.valueOf((Class<? extends Enum>) cls, "GREEN"));
            Assertions.assertInstanceOf(
                    org.babblelang.runtime.jvm.BabbleEnumConstant.class, constants[0]);
            Assertions.assertEquals(
                    3,
                    ((org.babblelang.runtime.jvm.BabbleEnumConstant) constants[0])
                            .enumValues()
                            .size());
            Assertions.assertEquals(1, cls.getField("f$value").get(constants[0]));
        }
    }

    private static boolean hasLocalVariableTable(Path jarPath, String entryName) throws Exception {
        boolean[] found = {false};
        try (JarFile jar = new JarFile(jarPath.toFile())) {
            byte[] bytes = jar.getInputStream(jar.getEntry(entryName)).readAllBytes();
            new org.objectweb.asm.ClassReader(bytes)
                    .accept(
                            new org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9) {
                                @Override
                                public org.objectweb.asm.MethodVisitor visitMethod(
                                        int a, String n, String d, String s, String[] e) {
                                    return new org.objectweb.asm.MethodVisitor(
                                            org.objectweb.asm.Opcodes.ASM9) {
                                        @Override
                                        public void visitLocalVariable(
                                                String vn,
                                                String vd,
                                                String vs,
                                                org.objectweb.asm.Label start,
                                                org.objectweb.asm.Label end,
                                                int idx) {
                                            found[0] = true;
                                        }
                                    };
                                }
                            },
                            0);
        }
        return found[0];
    }

    private static boolean hasLineNumberTable(Path jarPath, String entryName) throws Exception {
        boolean[] found = {false};
        try (JarFile jar = new JarFile(jarPath.toFile())) {
            byte[] bytes = jar.getInputStream(jar.getEntry(entryName)).readAllBytes();
            new org.objectweb.asm.ClassReader(bytes)
                    .accept(
                            new org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9) {
                                @Override
                                public org.objectweb.asm.MethodVisitor visitMethod(
                                        int a, String n, String d, String s, String[] e) {
                                    return new org.objectweb.asm.MethodVisitor(
                                            org.objectweb.asm.Opcodes.ASM9) {
                                        @Override
                                        public void visitLineNumber(
                                                int line, org.objectweb.asm.Label start) {
                                            found[0] = true;
                                        }
                                    };
                                }
                            },
                            0);
        }
        return found[0];
    }
}
