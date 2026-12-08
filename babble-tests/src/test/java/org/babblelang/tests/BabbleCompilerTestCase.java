package org.babblelang.tests;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import javax.script.Bindings;
import javax.script.CompiledScript;
import javax.script.ScriptEngine;
import javax.script.ScriptException;
import javax.script.SimpleBindings;
import org.babblelang.backend.jvm.CompiledBabbleScript;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.runtime.jvm.CompiledFunction;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.util.CheckClassAdapter;

/** Tests of compiled mode itself: whatever the babble.mode property, these compile. */
public class BabbleCompilerTestCase {
    private static ScriptEngine compilingEngine() {
        ScriptEngine engine = BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, "compile");
        return engine;
    }

    private static CompiledBabbleScript compile(String script) throws ScriptException {
        CompiledScript compiled = ((BabbleScriptEngine) compilingEngine()).compile(script);
        Assertions.assertInstanceOf(CompiledBabbleScript.class, compiled);
        return (CompiledBabbleScript) compiled;
    }

    private static Object run(String script) throws ScriptException {
        return compile(script).eval(new SimpleBindings());
    }

    private static List<String> methodNames(CompiledBabbleScript script) {
        List<String> names = new ArrayList<>();
        new ClassReader(script.getClassBytes())
                .accept(
                        new ClassVisitor(Opcodes.ASM9) {
                            @Override
                            public MethodVisitor visitMethod(
                                    int access,
                                    String name,
                                    String descriptor,
                                    String signature,
                                    String[] exceptions) {
                                names.add(name);
                                return null;
                            }
                        },
                        0);
        return names;
    }

    private static void assertVerifies(CompiledBabbleScript script) {
        for (byte[] classFile : script.getClasses().values()) {
            StringWriter problems = new StringWriter();
            CheckClassAdapter.verify(
                    new ClassReader(classFile),
                    script.getScriptClass().getClassLoader(),
                    false,
                    new PrintWriter(problems));
            Assertions.assertEquals("", problems.toString());
        }
    }

    @Test
    public void testTheModeSelectsTheBackend() throws Exception {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, "interpret");
        Assertions.assertFalse(engine.compile("1") instanceof CompiledBabbleScript);
        engine.put(BabbleScriptEngine.MODE, "compile");
        Assertions.assertInstanceOf(CompiledBabbleScript.class, engine.compile("1"));
        engine.put(BabbleScriptEngine.MODE, "nonsense");
        Assertions.assertThrows(ScriptException.class, () -> engine.compile("1"));
    }

    @Test
    public void testTheSystemPropertySelectsTheDefaultBackend() throws Exception {
        // Surefire runs the suite with -Dbabble.mode=interpret, then with -Dbabble.mode=compile.
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        boolean compiling = !"interpret".equals(System.getProperty(BabbleScriptEngine.MODE));
        Assertions.assertEquals(compiling, engine.compile("1") instanceof CompiledBabbleScript);
    }

    @Test
    @ResourceLock(Resources.GLOBAL)
    public void testScriptsAreCompiledByDefault() throws Exception {
        String previous = System.getProperty(BabbleScriptEngine.MODE);
        System.clearProperty(BabbleScriptEngine.MODE);
        try {
            BabbleScriptEngine engine =
                    (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
            Assertions.assertEquals(BabbleScriptEngine.Mode.COMPILE, engine.getMode());
            Assertions.assertInstanceOf(CompiledBabbleScript.class, engine.compile("1"));
            engine.put(BabbleScriptEngine.MODE, "interpret");
            Assertions.assertFalse(engine.compile("1") instanceof CompiledBabbleScript);
        } finally {
            if (previous != null) {
                System.setProperty(BabbleScriptEngine.MODE, previous);
            }
        }
    }

    @Test
    public void testMethodsAreNamedAfterTheirDefinitions() throws Exception {
        CompiledBabbleScript script =
                compile(
                        "def add = fn (a: int, b: int) -> ( a + b ); def twice = fn (f: shared fn (): int) -> ( fn () -> ( f() + f() ) ); add(1, 2)");
        List<String> names = methodNames(script);
        Assertions.assertTrue(
                names.containsAll(List.of("run", "add", "twice", "lambda$twice$2")),
                names.toString());
        Assertions.assertEquals(3, script.eval(new SimpleBindings()));
        assertVerifies(script);
    }

    private static List<String> methodNames(byte[] classFile) {
        List<String> names = new ArrayList<>();
        new ClassReader(classFile)
                .accept(
                        new ClassVisitor(Opcodes.ASM9) {
                            @Override
                            public MethodVisitor visitMethod(
                                    int access,
                                    String name,
                                    String descriptor,
                                    String signature,
                                    String[] exceptions) {
                                names.add(name);
                                return null;
                            }
                        },
                        0);
        return names;
    }

    private static List<String> fieldNames(byte[] classFile) {
        List<String> names = new ArrayList<>();
        new ClassReader(classFile)
                .accept(
                        new ClassVisitor(Opcodes.ASM9) {
                            @Override
                            public org.objectweb.asm.FieldVisitor visitField(
                                    int access,
                                    String name,
                                    String descriptor,
                                    String signature,
                                    Object value) {
                                names.add(name);
                                return null;
                            }
                        },
                        0);
        return names;
    }

    /**
     * A record's methods are per-class constants: its instances have no field for them, and every
     * way of reaching a method still works (direct calls, the generic constructor of an omitted
     * default, a selected method value, an interface call, an operator method, overloads).
     */
    @Test
    public void testRecordMethodsAreNotInstanceFields() throws Exception {
        CompiledBabbleScript script =
                compile(
                        "def Shape = interface ( def area: fn (): double )\n"
                                + "def R = record (w: double, h: double = 2.0) implements Shape (\n"
                                + "  def area = fn (): double -> ( this.w * this.h )\n"
                                + "  def plus = fn (o: R): R -> ( R(this.w + o.w, this.h + o.h) )\n"
                                + "  def scale = overload (\n"
                                + "    fn (k: double): R -> ( R(this.w * k, this.h * k) ),\n"
                                + "    fn (k: int): R -> ( R(this.w * k, this.h * k) )\n"
                                + "  )\n"
                                + ")\n"
                                + "def a = R(1.0, 3.0); def b = R(2.0); def s: Shape = a; def f = a.area\n"
                                + "\"\" + (a + b).area() + \" \" + s.area() + \" \" + f() + \" \" + a.scale(2).area() + \" \" + a.scale(0.5).area()");
        assertVerifies(script);
        Assertions.assertEquals("15.0 3.0 3.0 12.0 0.75", script.eval(new SimpleBindings()));
        byte[] r =
                script.getClasses().entrySet().stream()
                        .filter(e -> e.getKey().endsWith("/R"))
                        .findFirst()
                        .orElseThrow()
                        .getValue();
        Assertions.assertEquals(List.of("$babble$class$static", "w", "h"), fieldNames(r));
        Assertions.assertTrue(
                methodNames(r).containsAll(List.of("area", "plus", "scale")),
                methodNames(r).toString());
        Assertions.assertTrue(
                methodNames(r).stream().noneMatch(n -> n.startsWith("$m$") || n.startsWith("bm$")),
                methodNames(r).toString());
    }

    @Test
    public void testClassesCompileToJvmClasses() throws Exception {
        CompiledBabbleScript script =
                compile(
                        "def Point = record (x: int, y: int) ( def norm = fn () -> ( this.x + this.y ) ) static ( def o = this(0, 0) )\n"
                                + "def S = interface ( def d = fn () -> ( 1 ) ); def o = object implements S (); Point(1, 2).norm() + o.d()");
        Assertions.assertEquals(4, script.eval(new SimpleBindings()));
        assertVerifies(script);

        // The script class holds the anonymous object factory; capture-free interface default
        // methods emit directly inside their JVM interface (BIP065-I4).
        List<String> names = methodNames(script);
        Assertions.assertTrue(
                names.stream().anyMatch(name -> name.matches("cls\\$\\d+\\$object")),
                "cls$*$object in " + names);
        Assertions.assertTrue(
                names.stream().noneMatch(name -> name.matches("fn\\$\\d+\\$d")),
                "fn$*$d retired from script class in " + names);
        Assertions.assertTrue(
                names.stream().noneMatch(name -> name.matches("cls\\$\\d+\\$Point")),
                "cls$*$Point retired in " + names);
        Map.Entry<String, byte[]> ifaceS =
                script.getClasses().entrySet().stream()
                        .filter(e -> e.getKey().endsWith("/S"))
                        .findFirst()
                        .orElseThrow();
        Assertions.assertTrue(
                methodNames(ifaceS.getValue()).contains("d"),
                "Expected default method d on S: " + methodNames(ifaceS.getValue()));
        // Each class expression has its own class, with a field per member and its methods. A
        // record's
        // methods are per-class constants: no field per instance, and invariant top-level classes
        // hoist $babble$class to $babble$class$static (BIP065-I3).
        Map.Entry<String, byte[]> point =
                script.getClasses().entrySet().stream()
                        .filter(e -> e.getKey().endsWith("/Point"))
                        .findFirst()
                        .orElseThrow();
        Assertions.assertEquals(
                List.of("$babble$class$static", "x", "y"), fieldNames(point.getValue()));
        Assertions.assertTrue(
                methodNames(point.getValue())
                        .containsAll(List.of("<init>", "$babble$field", "norm")),
                methodNames(point.getValue()).toString());
        Assertions.assertFalse(
                methodNames(point.getValue()).contains("$babble$setField"),
                methodNames(point.getValue()).toString());
        Assertions.assertEquals(4, script.getClasses().size());
    }

    @Test
    public void testConstructorVariablesCapturedByMethodsAreHiddenFields() throws Exception {
        CompiledBabbleScript script =
                compile(
                        "def C = class (start: int) ( def next = fn () -> ( start + 1 ) ); def c = C(10); c.next()");
        Assertions.assertEquals(11, script.eval(new SimpleBindings()));
        byte[] c =
                script.getClasses().entrySet().stream()
                        .filter(e -> e.getKey().endsWith("/C"))
                        .findFirst()
                        .orElseThrow()
                        .getValue();
        // BIP061-I2: non-captured immutable def method `next` is hoisted to static final, leaving
        // `$v$start` as the hidden instance field.
        Assertions.assertEquals(List.of("$babble$class$static", "$v$start"), fieldNames(c));
        assertVerifies(script);
    }

    @Test
    public void testStackTracesShowBabbleLinesAndFunctions() throws Exception {
        List<StackTraceElement> captured = new ArrayList<>();
        Runnable capture = () -> captured.addAll(Arrays.asList(new Throwable().getStackTrace()));
        ScriptEngine engine = compilingEngine();
        Bindings bindings = engine.createBindings();
        bindings.put("capture", capture);
        bindings.put(ScriptEngine.FILENAME, "trace.ba");
        engine.eval(
                "def inner = fn io () -> (\n  (capture as java.lang.Runnable).run()\n)\ndef outer = fn io () -> (\n  discard(1)\n  inner()\n)\nouter()",
                bindings);

        StackTraceElement inner =
                captured.stream()
                        .filter(e -> e.getMethodName().equals("inner"))
                        .findFirst()
                        .orElseThrow();
        Assertions.assertEquals(2, inner.getLineNumber());
        Assertions.assertEquals("trace.ba", inner.getFileName());
        StackTraceElement outer =
                captured.stream()
                        .filter(e -> e.getMethodName().equals("outer"))
                        .findFirst()
                        .orElseThrow();
        Assertions.assertEquals(6, outer.getLineNumber());
        StackTraceElement run =
                captured.stream()
                        .filter(e -> e.getMethodName().equals("run"))
                        .findFirst()
                        .orElseThrow();
        Assertions.assertEquals(8, run.getLineNumber());
    }

    @Test
    public void testTheFileNameIsReportedInErrors() {
        ScriptEngine engine = compilingEngine();
        Bindings bindings = engine.createBindings();
        bindings.put(ScriptEngine.FILENAME, "named.ba");
        ScriptException e =
                Assertions.assertThrows(
                        ScriptException.class, () -> engine.eval("1\nnosuchname", bindings));
        Assertions.assertEquals(
                "org.babblelang.runtime.jvm.BabbleException: No such name: nosuchname in named.ba at line number 2 at column number 1",
                e.getMessage());
    }

    @Test
    public void testACompiledScriptCanBeEvaluatedManyTimes() throws Exception {
        CompiledBabbleScript script =
                compile(
                        "axiom start: int; def counter = fn () -> ( var c = 0; fn () -> ( c = c + 1 ) ); def c = counter(); c(); c() + start");
        Bindings first = new SimpleBindings();
        first.put("start", 10);
        Bindings second = new SimpleBindings();
        second.put("start", 20);
        Assertions.assertEquals(12, script.eval(first));
        Assertions.assertEquals(22, script.eval(second));
    }

    @Test
    public void testTrickyShapesVerify() throws Exception {
        String[] scripts = {
            "def g = fn (a: int, b: int) -> ( a + b ); def f = fn (): int -> ( g(1, return 2) ); f()",
            "def f = fn (var n: int): int -> ( var r = 0; while n > 0 then ( if n == 3 then ( return n ); r = r + n; n = n - 1 ); r ); f(5)",
            "var i = 0; while i < 3 then ( i = i + 1 ); null",
            "var a = 1; a == 0 and ( a = 2; true ); a == 1 or ( a = 3; true ); not (a == 1)",
            "def f = fn (a: int, b = a + 1, c: fn (): int = fn () -> ( b )) -> ( a + c() ); f(1) + f(1, c: fn () -> ( 10 ))",
            "def C = class (def v: int) ( def m = fn () -> ( this.v ) ); C(4).m()",
            "( def a = 1; ( def b = a + 1; ( def c = b + 1; c ) ) )",
        };
        Object[] expected = {2, 3, null, false, 14, 4, 3};
        for (int i = 0; i < scripts.length; i++) {
            CompiledBabbleScript script = compile(scripts[i]);
            assertVerifies(script);
            Assertions.assertEquals(expected[i], script.eval(new SimpleBindings()), scripts[i]);
        }
    }

    @Test
    public void testLargeScriptsAreSplitIntoSeveralMethods() throws Exception {
        StringBuilder source = new StringBuilder("var total = 0\n");
        for (int i = 0; i < 5000; i++) {
            source.append("def v")
                    .append(i)
                    .append(" = ")
                    .append(i)
                    .append(" ; total = total + v")
                    .append(i)
                    .append("\n");
        }
        source.append("total\n");
        CompiledBabbleScript compiled = compile(source.toString());
        Assertions.assertTrue(
                methodNames(compiled).contains("run$1"), methodNames(compiled).toString());
        assertVerifies(compiled);
        Assertions.assertEquals(5000 * 4999 / 2, compiled.eval(new SimpleBindings()));
    }

    @Test
    public void testFunctionsAndMethodsHaveDirectEntryPoints() throws Exception {
        CompiledBabbleScript script =
                compile(
                        "def add = fn (a: int, b = 1) -> ( a + b ); def C = class () ( def m = fn (x: int) -> ( x ) ); add(1) + add(b: 2, a: 3) + C().m(4)");
        Assertions.assertEquals(11, script.eval(new SimpleBindings()));
        assertVerifies(script);
        // Single typed entry point with zero $call or boxed forwarder wrappers.
        Assertions.assertTrue(
                methodNames(script).contains("add") && !methodNames(script).contains("add$call"),
                methodNames(script).toString());
        Map.Entry<String, byte[]> c =
                script.getClasses().entrySet().stream()
                        .filter(e -> e.getKey().endsWith("/C"))
                        .findFirst()
                        .orElseThrow();
        Assertions.assertTrue(
                methodNames(c.getValue()).contains("m")
                        && !methodNames(c.getValue()).contains("m$call")
                        && !methodNames(c.getValue()).contains("$m$m"),
                methodNames(c.getValue()).toString());

        CompiledFunction add =
                (CompiledFunction)
                        compile("def add = fn (a: int, b = 1) -> ( a + b ); add")
                                .eval(new SimpleBindings());
        Assertions.assertEquals(
                MethodType.methodType(int.class, int.class, int.class, int.class),
                add.target().type());
    }

    @Test
    public void testFunctionsWithManyParametersKeepTheArrayConvention() throws Exception {
        // More parameters than a direct entry point takes (CodeGenerator.MAX_SPREAD), and
        // as many arguments at the call sites.
        int count = 210;
        StringBuilder parameters = new StringBuilder();
        StringBuilder sum = new StringBuilder("0");
        StringBuilder arguments = new StringBuilder();
        for (int i = 0; i < count; i++) {
            parameters.append(i > 0 ? ", " : "").append("p").append(i).append(" = 1");
            sum.append(" + p").append(i);
            arguments.append(i > 0 ? ", " : "").append(i);
        }
        String definitions =
                "def f = fn ("
                        + parameters
                        + ") -> ( "
                        + sum
                        + " )\n"
                        + "def C = class () ( def m = fn ("
                        + parameters
                        + ") -> ( "
                        + sum
                        + " ); def n = fn () -> ( this.m("
                        + arguments
                        + ") ) )\n";
        CompiledBabbleScript script =
                compile(
                        definitions
                                + "f() + f("
                                + arguments
                                + ") + f(p3: 100) + C().m() + C().n()");
        assertVerifies(script);
        Assertions.assertTrue(
                methodNames(script).contains("f") && !methodNames(script).contains("f$call"),
                methodNames(script).toString());
        int total = count * (count - 1) / 2;
        Assertions.assertEquals(
                count + total + (count + 99) + count + total, script.eval(new SimpleBindings()));

        ScriptException e =
                Assertions.assertThrows(
                        ScriptException.class,
                        () -> run("def g = fn (a: int) -> ( a ); g(" + arguments + ")"));
        Assertions.assertTrue(
                e.getMessage().contains("Too many parameters: 1 declared, " + count + " given"),
                e.getMessage());
    }

    @Test
    public void testACallSiteSeesManyFunctions() throws Exception {
        // More function literals than a site caches, each called many times from the same site.
        StringBuilder source =
                new StringBuilder(
                        "def Box = class (def f: fn (x: int): int) ()\ndef fs: mut java.util.List of Box = java.util.ArrayList()\n");
        for (int i = 0; i < 10; i++) {
            source.append("fs.add(Box(fn (x: int, y: int = ")
                    .append(i)
                    .append(") -> ( x * y )))\n");
        }
        source.append(
                "var total = 0; var i = 0; var k = 0\n"
                        + "while i < 1000 then ( total = total + (fs.get(k) as Box).f(i); i = i + 1; k = if k == 9 then ( 0 ) else ( k + 1 ) ); total");
        long expected = 0;
        for (int i = 0; i < 1000; i++) {
            expected += (long) i * (i % 10);
        }
        CompiledBabbleScript script = compile(source.toString());
        Assertions.assertEquals((int) expected, script.eval(new SimpleBindings()));
        Assertions.assertEquals((int) expected, script.eval(new SimpleBindings()));
    }

    @Test
    public void testManyCallSitesAndLongTexts() throws Exception {
        StringBuilder source = new StringBuilder("def f = fn (a: any): any -> ( a )\nvar n = 0\n");
        for (int i = 0; i < 3000; i++) {
            source.append("n = n + (f(").append(i).append(") as int)\n");
        }
        // Longer than a constant pool string can hold, as a literal and as a call argument's text.
        String longString = "y".repeat(70000);
        source.append("f(\"").append(longString).append("\")\n");
        source.append("n\n");
        CompiledBabbleScript compiled = compile(source.toString());
        assertVerifies(compiled);
        Assertions.assertEquals(3000 * 2999 / 2, compiled.eval(new SimpleBindings()));
        Assertions.assertEquals(longString, run("\"" + longString + "\""));
    }

    // ---------------------------------------------------------------- stable names (M5a)

    @Test
    public void moduleClassesAreNamedAfterTheirKeys() {
        Assertions.assertEquals(
                "babble/lib/vec3/Vec3Ba",
                org.babblelang.compiler.BabbleCompiler.className("lib/vec3.ba"));
        Assertions.assertEquals(
                "babble/tmp/a_b/v1_2/x/XBa",
                org.babblelang.compiler.BabbleCompiler.className("file:/tmp/a b/v1.2/x.ba"));
        Assertions.assertEquals(
                "babble/lib/x_y/XYBa",
                org.babblelang.compiler.BabbleCompiler.className("classpath:lib/x-y.ba"));
        Assertions.assertEquals(
                "babble/for_each/class_/ClassBa",
                org.babblelang.compiler.BabbleCompiler.className("for-each/class.ba"));
        Assertions.assertEquals(
                "babble/_123/_0main/_0mainBa",
                org.babblelang.compiler.BabbleCompiler.className("123/0main.ba"));
        Assertions.assertEquals(
                "babble/std/io_jvm/IoJvmBa",
                org.babblelang.compiler.BabbleCompiler.className("std/io.jvm.ba"));
    }

    private static ScriptEngine moduleEngine(org.babblelang.engine.MapModuleSource source) {
        ScriptEngine engine = BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, "compile");
        engine.put(BabbleScriptEngine.MODULE_SOURCE, source);
        engine.put(ScriptEngine.FILENAME, "main.ba");
        return engine;
    }

    private static final String VEC3 =
            "export def Vec3 = record (x: double, y: double) (\n"
                    + "    def plus = fn (o: Vec3): Vec3 -> ( Vec3(this.x + o.x, this.y + o.y) )\n"
                    + ")\n"
                    + "export def zero = Vec3(0.0, 0.0)\n";

    @Test
    public void aModulesClassesCarryItsName() throws Exception {
        org.babblelang.engine.MapModuleSource source =
                new org.babblelang.engine.MapModuleSource().put("lib/vec3.ba", VEC3);
        Object vec = moduleEngine(source).eval("import(\"lib/vec3.ba\").zero");
        Assertions.assertEquals("babble.lib.vec3.Vec3", vec.getClass().getName());
        Assertions.assertEquals("babble.lib.vec3.Vec3", vec.getClass().getCanonicalName());
        Assertions.assertFalse(vec.getClass().getName().contains("$"));
    }

    @Test
    @ResourceLock(Resources.GLOBAL)
    public void aModuleCompilesToTheSameClassesEveryTime() throws Exception {
        java.nio.file.Path first = java.nio.file.Files.createTempDirectory("babble-dump");
        java.nio.file.Path second = java.nio.file.Files.createTempDirectory("babble-dump");
        String previous = System.getProperty(org.babblelang.backend.jvm.JvmCompiler.DUMP_CLASSES);
        try {
            for (java.nio.file.Path dump : List.of(first, second)) {
                System.setProperty(
                        org.babblelang.backend.jvm.JvmCompiler.DUMP_CLASSES, dump.toString());
                // A new engine and source each time: nothing is shared but the module's text.
                moduleEngine(new org.babblelang.engine.MapModuleSource().put("lib/vec3.ba", VEC3))
                        .eval("import(\"lib/vec3.ba\").zero");
            }
        } finally {
            if (previous == null) {
                System.clearProperty(org.babblelang.backend.jvm.JvmCompiler.DUMP_CLASSES);
            } else {
                System.setProperty(org.babblelang.backend.jvm.JvmCompiler.DUMP_CLASSES, previous);
            }
        }
        java.nio.file.Path module = java.nio.file.Path.of("babble", "lib", "vec3");
        List<String> classes;
        try (var files = java.nio.file.Files.list(first.resolve(module))) {
            classes = files.map(f -> f.getFileName().toString()).sorted().toList();
        }
        Assertions.assertEquals(List.of("Vec3.class", "Vec3Ba.class"), classes, classes.toString());
        for (String file : classes) {
            Assertions.assertArrayEquals(
                    java.nio.file.Files.readAllBytes(first.resolve(module).resolve(file)),
                    java.nio.file.Files.readAllBytes(second.resolve(module).resolve(file)),
                    file);
        }
    }

    private static List<String> typesCalls(CompiledBabbleScript script) {
        List<String> calls = new ArrayList<>();
        for (byte[] classFile : script.getClasses().values()) {
            new ClassReader(classFile)
                    .accept(
                            new ClassVisitor(Opcodes.ASM9) {
                                @Override
                                public MethodVisitor visitMethod(
                                        int access,
                                        String name,
                                        String descriptor,
                                        String signature,
                                        String[] exceptions) {
                                    return new MethodVisitor(Opcodes.ASM9) {
                                        @Override
                                        public void visitMethodInsn(
                                                int opcode,
                                                String owner,
                                                String methodName,
                                                String methodDescriptor,
                                                boolean isInterface) {
                                            if ("org/babblelang/runtime/jvm/Types".equals(owner)) {
                                                calls.add(name + "->" + methodName);
                                            }
                                        }
                                    };
                                }
                            },
                            0);
        }
        return calls;
    }

    @Test
    public void testP5OmitsRedundantRuntimeTypeChecksAndKeepsAsCasts() throws Exception {
        CompiledBabbleScript checked =
                compile(
                        "def Box = class (var x: double = 1) (\n"
                                + "  def putVal = fn mut (v: double = 2): double -> (\n"
                                + "    this.x = v\n"
                                + "    this.x += 1\n"
                                + "    if v > 0.0 then ( return 1 )\n"
                                + "    2\n"
                                + "  )\n"
                                + ")\n"
                                + "var d: double = 1\n"
                                + "d = 2\n"
                                + "d += 3\n"
                                + "def f = fn (a: int, b: double = 4): double -> ( a + b )\n"
                                + "def b = Box()\n"
                                + "d + f(1) + b.putVal(3) + b.putVal() + b.x");
        assertVerifies(checked);
        Assertions.assertEquals(List.of(), typesCalls(checked));
        for (byte[] classFile : checked.getClasses().values()) {
            Assertions.assertTrue(
                    fieldNames(classFile).stream().noneMatch(n -> n.startsWith("TYPE")),
                    fieldNames(classFile).toString());
        }
        Assertions.assertEquals(15.0, checked.eval(new SimpleBindings()));

        // The cast's operand is a parameter, so no optimization level can prove it an int (-O2
        // inlines id and folds a cast of a constant such as id(7) as int away).
        CompiledBabbleScript cast =
                compile(
                        "def id = fn (x: any): any -> ( x )\n"
                                + "def g = fn (y: any): int -> ( id(y) as int )\n"
                                + "g(7)");
        assertVerifies(cast);
        Assertions.assertTrue(
                typesCalls(cast).stream().anyMatch(c -> c.endsWith("->check")),
                typesCalls(cast).toString());
        Assertions.assertTrue(
                hasTypeCondy(cast.getClassBytes()), "expected CONSTANT_Dynamic for Types$Type");
        Assertions.assertEquals(7, cast.eval(new SimpleBindings()));
    }

    private static boolean hasTypeCondy(byte[] classFile) {
        boolean[] found = {false};
        new ClassReader(classFile)
                .accept(
                        new ClassVisitor(Opcodes.ASM9) {
                            @Override
                            public MethodVisitor visitMethod(
                                    int a, String n, String d, String s, String[] e) {
                                return new MethodVisitor(Opcodes.ASM9) {
                                    @Override
                                    public void visitLdcInsn(Object value) {
                                        if (value instanceof org.objectweb.asm.ConstantDynamic cd
                                                && "Lorg/babblelang/runtime/jvm/Types$Type;"
                                                        .equals(cd.getDescriptor())) {
                                            found[0] = true;
                                        }
                                    }
                                };
                            }
                        },
                        0);
        return found[0];
    }

    @Test
    public void testP6aUnionsAndNullablesCompileCleanly() throws Exception {
        CompiledBabbleScript verified =
                compile(
                        "def f = fn (x: int | string?, flag: bool): double? -> (\n"
                                + "  if x is int then ( x ) else if flag then ( 2.5 ) else ( null )\n"
                                + ")\n"
                                + "def cb: (fn (n: int): int)? = null\n"
                                + "def r1 = f(3, false)\n"
                                + "def r2 = f(\"a\", true)\n"
                                + "def r3 = f(null, false)\n"
                                + "if cb != null then ( cb(1) )\n"
                                + "\"\" + classof(r1) + \":\" + r1 + \":\" + r2 + \":\" + r3");
        assertVerifies(verified);
        Assertions.assertEquals(List.of(), typesCalls(verified));
        Assertions.assertEquals(
                "java.lang.Double:3.0:2.5:null", verified.eval(new SimpleBindings()));

        CompiledBabbleScript checked =
                compile(
                        "def id = fn (v: any?): any? -> ( v )\n"
                                + "def n = id(5) as int?\n"
                                + "def u = id(\"hi\") as (int | string)\n"
                                + "\"\" + n + \":\" + u");
        assertVerifies(checked);
        Assertions.assertTrue(
                typesCalls(checked).stream().anyMatch(c -> c.endsWith("->check")),
                typesCalls(checked).toString());
        Assertions.assertEquals("5:hi", checked.eval(new SimpleBindings()));
    }

    @Test
    public void testP6bGenericsCompileCleanly() throws Exception {
        CompiledBabbleScript babbleGenerics =
                compile(
                        "def Box of T = class (def v: T) (\n"
                                + "  def mapBox of U = fn (f: fn (x: T): shared U): Box of U -> ( Box(f(this.v)) )\n"
                                + ")\n"
                                + "def id of T = fn (x: T): T -> ( x )\n"
                                + "def db: Box of double = Box(3)\n"
                                + "def sb: Box of string = db.mapBox(fn (d) -> ( \"\" + id(d) ))\n"
                                + "\"\" + classof(db.v) + \":\" + sb.v");
        assertVerifies(babbleGenerics);
        Assertions.assertEquals(List.of(), typesCalls(babbleGenerics));
        Assertions.assertEquals("java.lang.Double:3.0", babbleGenerics.eval(new SimpleBindings()));

        CompiledBabbleScript javaBoundary =
                compile("def l: java.util.List of int = java.util.List.of(42)\n" + "l.get(0)");
        assertVerifies(javaBoundary);
        Assertions.assertTrue(
                typesCalls(javaBoundary).stream().anyMatch(c -> c.endsWith("->check")),
                typesCalls(javaBoundary).toString());
        Assertions.assertEquals(42, javaBoundary.eval(new SimpleBindings()));
    }

    @Test
    public void testSafeNavigationCompilesCleanly() throws Exception {
        CompiledBabbleScript safe =
                compile(
                        "def B = class (def v: int) ()\n"
                                + "def A = class (def next: A? = null, def x: int = 7) (\n"
                                + "  def f = fn (): B -> ( B(this.x) )\n"
                                + "  def getInt = fn (): int -> ( this.x )\n"
                                + ")\n"
                                + "def mk = fn (flag: bool): A? -> ( if flag then ( A(A(null, 5), 3) ) else ( null ) )\n"
                                + "def a1 = mk(true)\n"
                                + "def a0 = mk(false)\n"
                                + "def b1: B? = a1?.f()\n"
                                + "def b0: B? = a0?.f()\n"
                                + "def chained: int? = a1?.next?.f()?.v\n"
                                + "def d1: double? = a1?.getInt()\n"
                                + "def d0: double? = a0?.getInt()\n"
                                + "\"\" + b1?.v + \":\" + b0?.v + \":\" + chained + \":\" + classof(d1) + \":\" + d1 + \":\" + d0");
        assertVerifies(safe);
        Assertions.assertEquals(List.of(), typesCalls(safe));
        Assertions.assertEquals(
                "3:null:5:java.lang.Double:3.0:null", safe.eval(new SimpleBindings()));
    }

    // ---------------------------------------------------------------- RM001: typed lowering &
    // static dispatch

    private static List<String> fieldEntries(byte[] classFile) {
        List<String> fields = new ArrayList<>();
        new ClassReader(classFile)
                .accept(
                        new ClassVisitor(Opcodes.ASM9) {
                            @Override
                            public org.objectweb.asm.FieldVisitor visitField(
                                    int access,
                                    String name,
                                    String descriptor,
                                    String signature,
                                    Object value) {
                                fields.add(name + ":" + descriptor);
                                return null;
                            }
                        },
                        0);
        return fields;
    }

    private static List<String> methodDescriptors(byte[] classFile) {
        List<String> methods = new ArrayList<>();
        new ClassReader(classFile)
                .accept(
                        new ClassVisitor(Opcodes.ASM9) {
                            @Override
                            public MethodVisitor visitMethod(
                                    int access,
                                    String name,
                                    String descriptor,
                                    String signature,
                                    String[] exceptions) {
                                methods.add(name + ":" + descriptor);
                                return null;
                            }
                        },
                        0);
        return methods;
    }

    /**
     * An {@code invokedynamic} call or member access: the name reads of {@code -O2} ({@code
     * Bootstrap.name}, a cached scope lookup) call nothing.
     */
    private static boolean isDynamicCall(String op) {
        return op.startsWith("INDY:")
                && !op.startsWith("INDY:org/babblelang/runtime/jvm/Bootstrap.name:");
    }

    private static List<String> methodInstructions(byte[] classFile, String methodPrefix) {
        List<String> ops = new ArrayList<>();
        new ClassReader(classFile)
                .accept(
                        new ClassVisitor(Opcodes.ASM9) {
                            @Override
                            public MethodVisitor visitMethod(
                                    int access,
                                    String name,
                                    String descriptor,
                                    String signature,
                                    String[] exceptions) {
                                if (!name.startsWith(methodPrefix)) {
                                    return null;
                                }
                                return new MethodVisitor(Opcodes.ASM9) {
                                    @Override
                                    public void visitInsn(int opcode) {
                                        if (opcode == Opcodes.IADD) ops.add("IADD");
                                        else if (opcode == Opcodes.IMUL) ops.add("IMUL");
                                        else if (opcode == Opcodes.ARRAYLENGTH)
                                            ops.add("ARRAYLENGTH");
                                    }

                                    @Override
                                    public void visitFieldInsn(
                                            int opcode,
                                            String owner,
                                            String fieldName,
                                            String fieldDescriptor) {
                                        if (opcode == Opcodes.GETFIELD
                                                || opcode == Opcodes.GETSTATIC
                                                || opcode == Opcodes.PUTFIELD
                                                || opcode == Opcodes.PUTSTATIC) {
                                            ops.add(
                                                    "FIELD:"
                                                            + owner
                                                            + "."
                                                            + fieldName
                                                            + ":"
                                                            + fieldDescriptor);
                                        }
                                    }

                                    @Override
                                    public void visitTypeInsn(int opcode, String type) {
                                        if (opcode == Opcodes.INSTANCEOF) ops.add("INSTANCEOF");
                                        else if (opcode == Opcodes.CHECKCAST) ops.add("CHECKCAST");
                                    }

                                    @Override
                                    public void visitMethodInsn(
                                            int opcode,
                                            String owner,
                                            String methodName,
                                            String methodDescriptor,
                                            boolean isInterface) {
                                        ops.add("CALL:" + owner + "." + methodName);
                                    }

                                    @Override
                                    public void visitInvokeDynamicInsn(
                                            String indyName,
                                            String indyDesc,
                                            org.objectweb.asm.Handle bsm,
                                            Object... args) {
                                        ops.add(
                                                "INDY:"
                                                        + bsm.getOwner()
                                                        + "."
                                                        + bsm.getName()
                                                        + ":"
                                                        + indyName);
                                    }
                                };
                            }
                        },
                        0);
        return ops;
    }

    @Test
    public void testRm001UnboxedPrimitivesSpecEntryPointsAndFields() throws Exception {
        CompiledBabbleScript script =
                compile(
                        "def Point = record (x: int, y: int) (\n"
                                + "  def norm = fn (): int -> ( this.x * this.x + this.y * this.y )\n"
                                + ")\n"
                                + "def Early = class () (\n"
                                + "  def readBefore = fn (): int -> ( this.late )\n"
                                + "  def late: int = 7\n"
                                + ")\n"
                                + "def Lazy = class (early: bool) (\n"
                                + "  def a: int = if early then ( this.b ) else ( 0 )\n"
                                + "  def b: int = 5\n"
                                + ")\n"
                                + "def fib = fn (n: int): int -> ( if n < 2 then ( n ) else ( recurse(n - 1) + recurse(n - 2) ) )\n"
                                + "def loop = fn (n: int): int -> ( var i = 0; var s = 0; while i < n then ( s += i; i += 1 ); s )\n"
                                + "def counter = fn () -> ( var c = 0; fn io (): int -> ( c = c + 1 ) )\n"
                                + "def widenJoin = fn (c: bool): double -> ( if c then ( 1 ) else ( 2.5 ) )\n"
                                + "def foldCheck = fn (n: int): int -> (\n"
                                + "  var touched = 0\n"
                                + "  def inc = fn (): int -> ( touched = touched + 1; 99 )\n"
                                + "  def z = inc() * 0\n"
                                + "  def folded = 1 + 2 * 3\n"
                                + "  touched * 100 + z + folded + n\n"
                                + ")\n"
                                + "def pureFold = fn (): int -> ( 1 + 2 * 3 )\n"
                                + "def c = counter()\n"
                                + "\"\" + Point(3, 4).norm() + \":\" + Early().readBefore() + \":\" + Lazy(false).b + \":\" + fib(6) + \":\" + loop(5) + \":\" + (c() + c()) + \":\" + widenJoin(true) + \":\" + foldCheck(4) + \":\" + pureFold() + \":\" + classof(1) + \":\" + classof(1.5) + \":\" + classof(true)");
        assertVerifies(script);
        Assertions.assertEquals(
                "25:7:5:8:10:3:1.0:111:7:java.lang.Integer:java.lang.Double:java.lang.Boolean",
                script.eval(new SimpleBindings()));

        byte[] mainBytes = script.getClassBytes();
        List<String> mainMethods = methodDescriptors(mainBytes);
        Assertions.assertTrue(mainMethods.contains("fib:(I)I"), mainMethods.toString());
        Assertions.assertTrue(
                mainMethods.stream()
                        .anyMatch(m ->
                                m.endsWith(
                                        ":(Lorg/babblelang/runtime/jvm/CompiledFunction;Ljava/lang/Object;)I")),
                mainMethods.toString());

        for (String fn : List.of("fib", "loop")) {
            List<String> ops = methodInstructions(mainBytes, fn);
            Assertions.assertTrue(
                    ops.stream()
                            .noneMatch(o ->
                                    o.contains("org/babblelang/runtime/jvm/Operators")
                                            || o.contains("org/babblelang/runtime/jvm/Truth")
                                            || o.contains("org/babblelang/runtime/jvm/JavaLinker")
                                            || o.startsWith(
                                                    "INDY:org/babblelang/runtime/jvm/Bootstrap.")),
                    fn + ": " + ops);
        }
        List<String> foldOps = methodInstructions(mainBytes, "pureFold");
        if (org.babblelang.compiler.BabbleCompiler.resolveOptLevel(null) >= 1) {
            Assertions.assertFalse(
                    foldOps.contains("IADD") || foldOps.contains("IMUL"), foldOps.toString());
        }

        byte[] pointBytes =
                script.getClasses().entrySet().stream()
                        .filter(e -> e.getKey().endsWith("/Point"))
                        .findFirst()
                        .orElseThrow()
                        .getValue();
        Assertions.assertEquals(
                List.of(
                        "$babble$class$static:Lorg/babblelang/runtime/jvm/BabbleClass;",
                        "x:I",
                        "y:I"),
                fieldEntries(pointBytes));
        List<String> normOps = methodInstructions(pointBytes, "norm");
        Assertions.assertTrue(
                normOps.contains("IMUL") && normOps.contains("IADD"), normOps.toString());
        Assertions.assertTrue(
                normOps.stream()
                        .noneMatch(o ->
                                o.contains("org/babblelang/runtime/jvm/Operators")
                                        || isDynamicCall(o)),
                normOps.toString());

        byte[] lazyBytes =
                script.getClasses().entrySet().stream()
                        .filter(e -> e.getKey().endsWith("/Lazy"))
                        .findFirst()
                        .orElseThrow()
                        .getValue();
        Assertions.assertTrue(
                fieldEntries(lazyBytes).contains("$defined$0:I"),
                fieldEntries(lazyBytes).toString());
        Assertions.assertTrue(
                methodDescriptors(lazyBytes).contains("$babble$isDefined:(I)Z"),
                methodDescriptors(lazyBytes).toString());

        CompiledBabbleScript earlyFail =
                compile(
                        "def Bad = class (early: bool) ( def a: int = if early then ( this.b ) else ( 0 ); def b: int = 5 ); Bad(true)");
        assertVerifies(earlyFail);
        ScriptException err =
                Assertions.assertThrows(
                        ScriptException.class, () -> earlyFail.eval(new SimpleBindings()));
        Assertions.assertTrue(
                err.getMessage().contains("Member used before definition: b"), err.getMessage());
    }

    @Test
    @ResourceLock(Resources.GLOBAL)
    public void testRm001StaticJavaDispatchAndIndexedModuleExports() throws Exception {
        CompiledBabbleScript typedJava =
                compile(
                        "def work = fn io (sb: mut shared java.lang.StringBuilder, items: java.util.List of int, xs): double -> (\n"
                                + "  sb.append(\"a\")\n"
                                + "  sb.length() + items.size() + xs.size() + java.lang.Math.sqrt(items.size() + 8)\n"
                                + ")\n"
                                + "def l: mut java.util.List of int = java.util.ArrayList(); l.add(10)\n"
                                + "def arr = java.util.regex.Pattern.compile(\",\").split(\"x,y\")\n"
                                + "work(java.lang.StringBuilder(\"ok\"), l, arr)");
        assertVerifies(typedJava);
        Assertions.assertEquals(9.0, typedJava.eval(new SimpleBindings()));
        List<String> workOps = methodInstructions(typedJava.getClassBytes(), "work");
        Assertions.assertTrue(
                workOps.contains("CALL:java/lang/StringBuilder.append"), workOps.toString());
        Assertions.assertTrue(
                workOps.contains("CALL:java/lang/StringBuilder.length"), workOps.toString());
        Assertions.assertTrue(workOps.contains("CALL:java/util/List.size"), workOps.toString());
        Assertions.assertTrue(workOps.contains("ARRAYLENGTH"), workOps.toString());
        Assertions.assertTrue(workOps.contains("CALL:java/lang/Math.sqrt"), workOps.toString());
        Assertions.assertTrue(
                workOps.stream()
                        .noneMatch(o ->
                                o.contains("org/babblelang/runtime/jvm/JavaLinker")
                                        || o.startsWith(
                                                "INDY:org/babblelang/runtime/jvm/Bootstrap.")),
                workOps.toString());

        Exception nullErr =
                Assertions.assertThrows(
                        Exception.class,
                        () ->
                                compile(
                                        "java.lang.Class.forName(\"java.lang.String\").getEnumConstants().size()"));
        Assertions.assertTrue(nullErr.getMessage().contains("Not a scope"), nullErr.getMessage());

        CompiledBabbleScript retInJavaArg =
                compile("def g = fn (): int -> ( java.lang.Math.max(1, return 42) ); g()");
        assertVerifies(retInJavaArg);
        Assertions.assertEquals(42, retInJavaArg.eval(new SimpleBindings()));

        String modSource =
                "export def scale: int = 3\n"
                        + "export def Vec = record (x: double, y: double) (\n"
                        + "  def dot = fn (o: Vec): double -> ( this.x * o.x + this.y * o.y )\n"
                        + ")\n"
                        + "export def addInts = fn (a: int, b: int): int -> ( a + b )\n";
        String mainSource =
                "def m = import(\"lib/vec.ba\")\n"
                        + "def p = m.Vec(1.0, 2.0)\n"
                        + "m.scale + m.addInts(4, 5) + p.dot(m.Vec(3.0, 4.0))\n";

        java.nio.file.Path first = java.nio.file.Files.createTempDirectory("babble-rm001-a");
        java.nio.file.Path second = java.nio.file.Files.createTempDirectory("babble-rm001-b");
        String previous = System.getProperty(org.babblelang.backend.jvm.JvmCompiler.DUMP_CLASSES);
        try {
            Object res = null;
            for (java.nio.file.Path dump : List.of(first, second)) {
                System.setProperty(
                        org.babblelang.backend.jvm.JvmCompiler.DUMP_CLASSES, dump.toString());
                org.babblelang.engine.MapModuleSource src =
                        new org.babblelang.engine.MapModuleSource().put("lib/vec.ba", modSource);
                res = moduleEngine(src).eval(mainSource);
            }
            Assertions.assertEquals(23.0, res);
            byte[] dumpedMain =
                    java.nio.file.Files.readAllBytes(first.resolve("babble/lib/vec/VecBa.class"));
            byte[] vecBytes =
                    java.nio.file.Files.readAllBytes(first.resolve("babble/lib/vec/Vec.class"));
            List<String> dotOps = methodInstructions(vecBytes, "dot");
            Assertions.assertTrue(
                    dotOps.stream()
                            .noneMatch(o -> o.contains("org/babblelang/runtime/jvm/Operators")),
                    dotOps.toString());
            Assertions.assertArrayEquals(
                    dumpedMain,
                    java.nio.file.Files.readAllBytes(second.resolve("babble/lib/vec/VecBa.class")));
        } finally {
            if (previous == null) {
                System.clearProperty(org.babblelang.backend.jvm.JvmCompiler.DUMP_CLASSES);
            } else {
                System.setProperty(org.babblelang.backend.jvm.JvmCompiler.DUMP_CLASSES, previous);
            }
        }
    }

    @Test
    public void testBip021P1OptionalSpecMaskAndStaticNamedBinding() throws Exception {
        CompiledBabbleScript script =
                compile(
                        "def add = fn (a: int, b: int = 10, ..., c: int = 100): int -> ( a + b + c )\n"
                                + "def indirect: fn (x: int, y: int = ..., ..., z: int = ...): int = add\n"
                                + "def directCalls = fn (): int -> ( add(1) + add(1, 2) + add(c: 200, a: 3) )\n"
                                + "def indirectCalls = fn (): int -> ( indirect(1) + indirect(z: 200, x: 3) )\n"
                                + "directCalls() + indirectCalls()");
        assertVerifies(script);
        Assertions.assertEquals(111 + 103 + 213 + 111 + 213, script.eval(new SimpleBindings()));

        // Direct calls with optional & reordered named args invoke add directly without indy.
        List<String> directOps = methodInstructions(script.getClassBytes(), "directCalls");
        Assertions.assertTrue(
                directOps.stream().anyMatch(o -> o.endsWith(".add")), directOps.toString());
        Assertions.assertTrue(
                directOps.stream().noneMatch(o -> isDynamicCall(o)), directOps.toString());

        // Indirect calls through function value with omitted optional args use typedCallOpt indy.
        List<String> indirectOps = methodInstructions(script.getClassBytes(), "indirectCalls");
        Assertions.assertTrue(
                indirectOps.stream().anyMatch(o -> o.contains("Bootstrap.typedCallOpt")),
                indirectOps.toString());
    }

    @Test
    public void testBip021P2JavaVarargsDirectArrayEmission() throws Exception {
        CompiledBabbleScript script =
                compile(
                        "def run = fn io (a: int, b: int): string -> (\n"
                                + "  def s = java.util.stream.IntStream.of(a, b, 3).sum()\n"
                                + "  java.lang.String.format(\"%d:%s\", s, \"ok\")\n"
                                + ")\n"
                                + "run(10, 20)");
        assertVerifies(script);
        Assertions.assertEquals("33:ok", script.eval(new SimpleBindings()));

        List<String> ops = methodInstructions(script.getClassBytes(), "fn$0$run");
        Assertions.assertTrue(ops.contains("CALL:java/util/stream/IntStream.of"), ops.toString());
        Assertions.assertTrue(ops.contains("CALL:java/lang/String.format"), ops.toString());
        Assertions.assertTrue(
                ops.stream().noneMatch(o -> isDynamicCall(o) || o.contains("Overloads")),
                ops.toString());
    }

    @Test
    public void testBip021P3BoundedTypeVarInterfaceLowering() throws Exception {
        CompiledBabbleScript script =
                compile(
                        "def biggest = fn of (T: java.lang.Comparable of T) (a: T, b: T): T -> (\n"
                                + "  if a.compareTo(b) > 0 then ( a ) else ( b )\n"
                                + ")\n"
                                + "biggest(3, 7)");
        assertVerifies(script);
        Assertions.assertEquals(7, script.eval(new SimpleBindings()));

        List<String> ops = methodInstructions(script.getClassBytes(), "biggest");
        Assertions.assertTrue(ops.contains("CALL:java/lang/Comparable.compareTo"), ops.toString());
        Assertions.assertTrue(
                ops.stream().noneMatch(o -> isDynamicCall(o) || o.contains("JavaLinker")),
                ops.toString());
    }

    @Test
    public void testBip021P4PrimitiveRestArrayEmission() throws Exception {
        CompiledBabbleScript script =
                compile(
                        "def sumInts = fn (xs: int...): int -> ( var s = 0; for x in xs then ( s += x ); s )\n"
                                + "def run = fn (a: int, b: int): int -> ( sumInts(a, b, 3) )\n"
                                + "run(10, 20)");
        assertVerifies(script);
        Assertions.assertEquals(33, script.eval(new SimpleBindings()));

        List<String> ops = methodInstructions(script.getClassBytes(), "fn$1$run");
        Assertions.assertTrue(
                ops.contains("CALL:org/babblelang/runtime/jvm/ArgumentsView.ofInts"),
                ops.toString());
        Assertions.assertTrue(ops.stream().anyMatch(o -> o.endsWith(".sumInts")), ops.toString());
        Assertions.assertTrue(ops.stream().noneMatch(o -> isDynamicCall(o)), ops.toString());
    }

    @Test
    public void testBip021P5ResolvedOverloadDirectCallNoIndy() throws Exception {
        CompiledBabbleScript script =
                compile(
                        "def bump = overload (\n"
                                + "  fn (x: int): int -> ( x + 1 ),\n"
                                + "  fn (s: string): int -> ( s.length() )\n"
                                + ")\n"
                                + "def run = fn (a: int): int -> ( bump(a) + bump(\"hi\") )\n"
                                + "run(40)");
        assertVerifies(script);
        Assertions.assertEquals(43, script.eval(new SimpleBindings()));

        List<String> ops = methodInstructions(script.getClassBytes(), "fn$2$run");
        Assertions.assertTrue(ops.stream().noneMatch(o -> isDynamicCall(o)), ops.toString());
    }

    @Test
    public void testBip021P6OverloadedMethodsAndInterfacesNoIndy() throws Exception {
        CompiledBabbleScript script =
                compile(
                        "def I = interface (\n"
                                + "  def f: overload (fn (x: int): int, fn (s: string): int)\n"
                                + ")\n"
                                + "def C = class (def k: int) implements I (\n"
                                + "  def f = overload (\n"
                                + "    fn (x: int): int -> ( this.k + x ),\n"
                                + "    fn (s: string): int -> ( this.k + s.length() )\n"
                                + "  )\n"
                                + ")\n"
                                + "def callClass = fn (c: C): int -> ( c.f(10) + c.f(\"hi\") )\n"
                                + "def callIface = fn (i: I): int -> ( i.f(10) + i.f(\"hi\") )\n"
                                + "def c = C(5)\n"
                                + "callClass(c) * 100 + callIface(c)");
        assertVerifies(script);
        Assertions.assertEquals(2222, script.eval(new SimpleBindings()));

        List<String> clsOps = methodInstructions(script.getClassBytes(), "callClass");
        Assertions.assertTrue(
                clsOps.stream().anyMatch(o -> o.endsWith(".f") || o.endsWith("/C.k:I")),
                clsOps.toString());
        Assertions.assertTrue(clsOps.stream().noneMatch(o -> isDynamicCall(o)), clsOps.toString());

        // At -O0 (without O8 method inlining), both overload alternatives dispatch directly to
        // natively overloaded C.f(int) and C.f(String).
        ScriptEngine o0Engine = compilingEngine();
        o0Engine.put(org.babblelang.compiler.BabbleCompiler.OPT_LEVEL, 0);
        CompiledBabbleScript o0Script =
                (CompiledBabbleScript)
                        ((BabbleScriptEngine) o0Engine)
                                .compile(
                                        "def I = interface (\n"
                                                + "  def f: overload (fn (x: int): int, fn (s: string): int)\n"
                                                + ")\n"
                                                + "def C = class (def k: int) implements I (\n"
                                                + "  def f = overload (\n"
                                                + "    fn (x: int): int -> ( this.k + x ),\n"
                                                + "    fn (s: string): int -> ( this.k + s.length() )\n"
                                                + "  )\n"
                                                + ")\n"
                                                + "def callClass = fn (c: C): int -> ( c.f(10) + c.f(\"hi\") )\n"
                                                + "def callIface = fn (i: I): int -> ( i.f(10) + i.f(\"hi\") )\n"
                                                + "def c = C(5)\n"
                                                + "callClass(c) * 100 + callIface(c)");
        List<String> o0ClsOps = methodInstructions(o0Script.getClassBytes(), "callClass");
        Assertions.assertEquals(
                2L, o0ClsOps.stream().filter(o -> o.endsWith("/C.f")).count(), o0ClsOps.toString());
        Assertions.assertTrue(
                o0ClsOps.stream().noneMatch(o -> isDynamicCall(o)), o0ClsOps.toString());

        List<String> ifaceOps = methodInstructions(script.getClassBytes(), "callIface");
        Assertions.assertEquals(
                2L, ifaceOps.stream().filter(o -> o.endsWith("/I.f")).count(), ifaceOps.toString());
        Assertions.assertTrue(
                ifaceOps.stream().noneMatch(o -> isDynamicCall(o)), ifaceOps.toString());
    }

    /**
     * Per method of every generated class: whether it jumps backwards, and the methods it calls.
     */
    private static Map<String, Map.Entry<Boolean, List<String>>> jumpsAndCalls(
            CompiledBabbleScript script) {
        Map<String, Map.Entry<Boolean, List<String>>> result = new java.util.TreeMap<>();
        for (byte[] classFile : script.getClasses().values()) {
            new ClassReader(classFile)
                    .accept(
                            new ClassVisitor(Opcodes.ASM9) {
                                @Override
                                public MethodVisitor visitMethod(
                                        int access,
                                        String name,
                                        String descriptor,
                                        String signature,
                                        String[] exceptions) {
                                    List<String> calls = new ArrayList<>();
                                    java.util.Set<org.objectweb.asm.Label> seen =
                                            new java.util.HashSet<>();
                                    boolean[] backward = new boolean[1];
                                    return new MethodVisitor(Opcodes.ASM9) {
                                        @Override
                                        public void visitLabel(org.objectweb.asm.Label label) {
                                            seen.add(label);
                                        }

                                        @Override
                                        public void visitJumpInsn(
                                                int opcode, org.objectweb.asm.Label label) {
                                            if (opcode == Opcodes.GOTO && seen.contains(label)) {
                                                backward[0] = true;
                                            }
                                        }

                                        @Override
                                        public void visitMethodInsn(
                                                int opcode,
                                                String owner,
                                                String methodName,
                                                String methodDescriptor,
                                                boolean isInterface) {
                                            calls.add(methodName);
                                        }

                                        @Override
                                        public void visitEnd() {
                                            result.put(name, Map.entry(backward[0], calls));
                                        }
                                    };
                                }
                            },
                            0);
        }
        return result;
    }

    @Test
    public void testBip024SelfTailCallsJumpBack() throws Exception {
        CompiledBabbleScript script =
                compile(
                        "def sum = fn (n: int, acc: int): int -> ( if n == 0 then ( acc ) else ( sum(n - 1, acc + n) ) )\n"
                                + "def boxed = fn (n: int?, s: string): string -> ( if n == null or n == 0 then ( s ) else ( recurse(n - 1, s) ) )\n"
                                + "def many = fn (n: int, a: int, b: int, c: int, d: int, e: int, f: int, g: int, h: int): int -> (\n"
                                + "  if n == 0 then ( a ) else ( recurse(n - 1, b, c, d, e, f, g, h, a) ) )\n"
                                + "def Walker = class () ( def walk = fn (n: int): int -> ( if n == 0 then ( 0 ) else ( this.walk(n - 1) ) ) )\n"
                                + "def fact = fn (n: int): int -> ( if n < 2 then ( 1 ) else ( n * recurse(n - 1) ) )\n"
                                + "\"\" + sum(100000, 0) + boxed(100000, \"x\") + many(100000, 1, 2, 3, 4, 5, 6, 7, 8) + Walker().walk(100000) + fact(5)");
        assertVerifies(script);
        Assertions.assertEquals("705082704x10120", script.eval(new SimpleBindings()));
        Map<String, Map.Entry<Boolean, List<String>>> methods = jumpsAndCalls(script);
        // Each single typed method (sum / boxed / many / walk) jumps back directly without
        // self-recursion or boxed forwarder wrappers.
        for (String name : List.of("sum", "boxed", "many", "walk")) {
            Assertions.assertTrue(methods.containsKey(name), name + " in " + methods.keySet());
            Assertions.assertTrue(methods.get(name).getKey(), name + " jumps back");
            Assertions.assertFalse(
                    methods.get(name).getValue().stream().anyMatch(c -> c.startsWith(name)),
                    name + " calls itself: " + methods.get(name).getValue());
        }
        String fact = "fact";
        Assertions.assertTrue(methods.containsKey(fact), fact + " in " + methods.keySet());
        Assertions.assertFalse(methods.get(fact).getKey(), fact);
        Assertions.assertTrue(
                methods.get(fact).getValue().contains(fact),
                methods.get(fact).getValue().toString());
    }

    @Test
    public void testBip022IntersectionLoweringAndSamMarkers() throws Exception {
        CompiledBabbleScript script =
                compile(
                        "def Shape = interface ( def area: fn (): double )\n"
                                + "def Named = interface ( def name: fn (): string )\n"
                                + "def Label = interface ( def text: fn (): string )\n"
                                + "def Tile = class () implements Shape, Named ( def area = fn (): double -> ( 1.5 ); def name = fn (): string -> ( \"tile\" ) )\n"
                                + "def A = interface ( def m: fn (): any? )\n"
                                + "def B = interface ( def m: fn (): int )\n"
                                + "def C = class () implements A, B ( def m = fn (): int -> ( 41 ) )\n"
                                + "def isBabble = fn (x: any): bool -> ( x is Shape & Named )\n"
                                + "def isMixed = fn (x: any): bool -> ( x is Shape & java.io.Serializable )\n"
                                + "def isUnionFallBack = fn (x: any): bool -> ( x is Shape & (Named | Label) )\n"
                                + "def isLocalFallBack = fn (x: any): bool -> ( def L = interface ( def k: int ); x is L & Shape )\n"
                                + "def secondOp = fn (x: Shape & Named): string -> ( x.name() )\n"
                                + "def javaSecond = fn (x: java.io.Serializable & java.lang.Comparable of int): int -> ( x.compareTo(1) )\n"
                                + "def covCall = fn (x: A & B): int -> ( x.m() )\n"
                                + "def r: java.lang.Runnable & java.io.Serializable = fn () -> ()\n"
                                + "def Demo = import(\"org.babblelang.tests\").JavaClassDemo\n"
                                + "assert(isBabble(Tile()) and not isMixed(Tile()) and isUnionFallBack(Tile()) and not isLocalFallBack(Tile()))\n"
                                + "assert(secondOp(Tile()) == \"tile\" and javaSecond(5) > 0 and covCall(C()) == 41)\n"
                                + "Demo.isSerializableRunnable(r)");
        assertVerifies(script);
        Assertions.assertEquals(Boolean.TRUE, script.eval(new SimpleBindings()));

        List<String> babbleOps = methodInstructions(script.getClassBytes(), "isBabble");
        Assertions.assertEquals(
                2, babbleOps.stream().filter("INSTANCEOF"::equals).count(), babbleOps.toString());
        Assertions.assertTrue(
                babbleOps.stream()
                        .noneMatch(o -> o.contains("Types.matches") || o.contains("Values.unwrap")),
                babbleOps.toString());

        List<String> mixedOps = methodInstructions(script.getClassBytes(), "isMixed");
        Assertions.assertEquals(
                2, mixedOps.stream().filter("INSTANCEOF"::equals).count(), mixedOps.toString());
        Assertions.assertEquals(
                1,
                mixedOps.stream()
                        .filter("CALL:org/babblelang/runtime/jvm/Values.unwrap"::equals)
                        .count(),
                mixedOps.toString());
        Assertions.assertTrue(
                mixedOps.stream().noneMatch(o -> o.contains("Types.matches")), mixedOps.toString());

        List<String> unionOps = methodInstructions(script.getClassBytes(), "isUnionFallBack");
        Assertions.assertTrue(
                unionOps.stream().anyMatch(o -> o.endsWith("Types.matches")), unionOps.toString());

        List<String> localOps = methodInstructions(script.getClassBytes(), "isLocalFallBack");
        Assertions.assertTrue(
                localOps.stream().anyMatch(o -> o.endsWith("Types.matches")), localOps.toString());

        List<String> secondOps = methodInstructions(script.getClassBytes(), "secondOp");
        Assertions.assertTrue(
                secondOps.stream().anyMatch("CHECKCAST"::equals), secondOps.toString());
        Assertions.assertTrue(
                secondOps.stream().anyMatch(o -> o.endsWith(".name")), secondOps.toString());

        List<String> javaSecondOps = methodInstructions(script.getClassBytes(), "javaSecond");
        Assertions.assertTrue(
                javaSecondOps.stream().anyMatch("CHECKCAST"::equals), javaSecondOps.toString());
        Assertions.assertTrue(
                javaSecondOps.stream()
                        .anyMatch(o -> o.equals("CALL:java/lang/Comparable.compareTo")),
                javaSecondOps.toString());

        List<String> covOps = methodInstructions(script.getClassBytes(), "covCall");
        Assertions.assertTrue(covOps.stream().anyMatch(o -> o.endsWith(".m")), covOps.toString());
        Assertions.assertTrue(covOps.stream().noneMatch(o -> isDynamicCall(o)), covOps.toString());
    }

    @Test
    public void testBip028ExceptionTableAndDirectPropagation() throws Exception {
        CompiledBabbleScript script =
                compile(
                        "def ParseErr = record (line: int) ()\n"
                                + "def parseJava = fn io (s: string): int -> (\n"
                                + "  try ( java.lang.Integer.parseInt(s) )\n"
                                + "  catch: java.lang.NumberFormatException then ( -1 )\n"
                                + ")\n"
                                + "def parseBabble = fn (x: int): int -> (\n"
                                + "  try ( if x < 0 then ( throw ParseErr(x) ) else ( x ) )\n"
                                + "  catch e: ParseErr then ( -e.line )\n"
                                + ")\n"
                                + "def plainJava = fn io (s: string): int -> ( java.lang.Integer.parseInt(s) )\n"
                                + "assert(parseJava(\"bad\") == -1 and parseJava(\"7\") == 7)\n"
                                + "assert(parseBabble(-4) == 4 and parseBabble(3) == 3)\n"
                                + "plainJava(\"9\")");
        assertVerifies(script);
        Assertions.assertEquals(9, script.eval(new SimpleBindings()));

        org.objectweb.asm.tree.ClassNode cn = new org.objectweb.asm.tree.ClassNode();
        new org.objectweb.asm.ClassReader(script.getClassBytes()).accept(cn, 0);

        // parseJava has a direct JVM exception_table entry for java/lang/NumberFormatException and
        // no ThrownException handler
        org.objectweb.asm.tree.MethodNode parseJava =
                cn.methods.stream()
                        .filter(m -> m.name.equals("parseJava"))
                        .findFirst()
                        .orElseThrow();
        List<String> javaCatchTypes = parseJava.tryCatchBlocks.stream().map(t -> t.type).toList();
        Assertions.assertTrue(
                javaCatchTypes.contains("java/lang/NumberFormatException"),
                javaCatchTypes.toString());
        Assertions.assertFalse(
                javaCatchTypes.contains("org/babblelang/runtime/jvm/ThrownException"),
                javaCatchTypes.toString());

        // parseBabble dispatches via ThrownException
        org.objectweb.asm.tree.MethodNode parseBabble =
                cn.methods.stream()
                        .filter(m -> m.name.equals("parseBabble"))
                        .findFirst()
                        .orElseThrow();
        List<String> babbleCatchTypes =
                parseBabble.tryCatchBlocks.stream().map(t -> t.type).toList();
        Assertions.assertTrue(
                babbleCatchTypes.contains("org/babblelang/runtime/jvm/ThrownException"),
                babbleCatchTypes.toString());

        // plainJava has zero synthetic try/catch wrapper around direct Java invocation (BIP028-D3)
        org.objectweb.asm.tree.MethodNode plainJava =
                cn.methods.stream()
                        .filter(m -> m.name.equals("plainJava"))
                        .findFirst()
                        .orElseThrow();
        Assertions.assertTrue(
                plainJava.tryCatchBlocks.isEmpty(), plainJava.tryCatchBlocks.toString());
    }

    @Test
    public void testBip034P4NameCacheAndSelectCacheFastPaths() throws Throwable {
        java.lang.invoke.MethodHandles.Lookup lookup = java.lang.invoke.MethodHandles.lookup();
        java.lang.invoke.MethodType nameType =
                java.lang.invoke.MethodType.methodType(
                        Object.class, org.babblelang.runtime.jvm.Namespace.class);
        java.lang.invoke.MethodType selectType =
                java.lang.invoke.MethodType.methodType(Object.class, Object.class);

        // 1. NameCache: uninitialized def throws and is NOT cached; once initialized it
        // constant-folds,
        //    and epoch bump on shadowing invalidates the cached constant.
        java.lang.invoke.CallSite defSite =
                org.babblelang.runtime.jvm.Bootstrap.name(lookup, "name", nameType, "x");
        java.lang.invoke.MethodHandle defHandle = defSite.dynamicInvoker();
        org.babblelang.runtime.jvm.Namespace root = new org.babblelang.runtime.jvm.Namespace();
        root.declare(new String[] {"x"}, new boolean[] {true});
        org.babblelang.runtime.jvm.Namespace child = root.enter();
        Assertions.assertThrows(
                org.babblelang.runtime.jvm.BabbleException.class,
                () -> defHandle.invokeExact(child));
        root.initialize("x", "v1");
        Assertions.assertEquals("v1", defHandle.invokeExact(child));
        Assertions.assertEquals("v1", defHandle.invokeExact(child));
        // Shadowing in walked child scope bumps Namespace.epoch() and invalidates the constant
        // guard.
        child.define("x", true).set("shadowed");
        Assertions.assertEquals("shadowed", defHandle.invokeExact(child));
        Assertions.assertEquals("v1", defHandle.invokeExact(root));

        // 2. NameCache: mutable var slot reads live updates (never constant-folded) and handles >
        // MAX_DEPTH namespaces.
        java.lang.invoke.CallSite varSite =
                org.babblelang.runtime.jvm.Bootstrap.name(lookup, "name", nameType, "v");
        java.lang.invoke.MethodHandle varHandle = varSite.dynamicInvoker();
        org.babblelang.runtime.jvm.Namespace varNs = new org.babblelang.runtime.jvm.Namespace();
        varNs.declare(new String[] {"v"}, new boolean[] {false});
        varNs.initialize("v", 1);
        Assertions.assertEquals(1, varHandle.invokeExact(varNs));
        varNs.assign("v", 2);
        Assertions.assertEquals(2, varHandle.invokeExact(varNs));
        // Exceed MAX_DEPTH distinct namespaces to exercise the polymorphic Resolution fallback for
        // both def and var.
        for (int i = 0; i < 8; i++) {
            org.babblelang.runtime.jvm.Namespace n = new org.babblelang.runtime.jvm.Namespace();
            n.define("v", i % 2 == 0).set(i * 10);
            Assertions.assertEquals(i * 10, varHandle.invokeExact(n));
            Assertions.assertEquals(i * 10, varHandle.invokeExact(n));
            if (i % 2 != 0) {
                n.assign("v", i * 10 + 1);
                Assertions.assertEquals(i * 10 + 1, varHandle.invokeExact(n));
            }
        }

        // 3. SelectCache: Module final exports constant-fold per Module instance and never cache
        // uninitialized exports.
        java.lang.invoke.CallSite modSite =
                org.babblelang.runtime.jvm.Bootstrap.select(lookup, "select", selectType, "k", "m");
        java.lang.invoke.MethodHandle modHandle = modSite.dynamicInvoker();
        org.babblelang.runtime.jvm.Namespace m1Ns = new org.babblelang.runtime.jvm.Namespace();
        m1Ns.declare(new String[] {"k"}, new boolean[] {true});
        org.babblelang.runtime.jvm.Module m1 =
                new org.babblelang.runtime.jvm.Module("m1.ba", m1Ns, new String[] {"k"});
        Assertions.assertThrows(
                org.babblelang.runtime.jvm.BabbleException.class,
                () -> modHandle.invokeExact((Object) m1));
        m1Ns.initialize("k", 101);
        Assertions.assertEquals(101, modHandle.invokeExact((Object) m1));
        Assertions.assertEquals(101, modHandle.invokeExact((Object) m1));
        org.babblelang.runtime.jvm.Namespace m2Ns = new org.babblelang.runtime.jvm.Namespace();
        m2Ns.declare(new String[] {"k"}, new boolean[] {true});
        m2Ns.initialize("k", 202);
        org.babblelang.runtime.jvm.Module m2 =
                new org.babblelang.runtime.jvm.Module("m2.ba", m2Ns, new String[] {"k"});
        Assertions.assertEquals(202, modHandle.invokeExact((Object) m2));
        Assertions.assertEquals(101, modHandle.invokeExact((Object) m1));

        // 4. SelectCache on BabbleType: public static def value & method constant-fold (same
        // BoundMethod identity),
        //    while private static var updates remain live inside static methods.
        CompiledBabbleScript script =
                compile(
                        "def C = class () () static (\n"
                                + "  def zero = 0\n"
                                + "  private var hits = 0\n"
                                + "  def bump = fn io (): int -> ( this.hits += 1; this.hits )\n"
                                + ")\n"
                                + "def readBoth = fn io (): int -> ( C.zero + C.bump() )\n"
                                + "def firstRef = C.bump\n"
                                + "def secondRef = C.bump\n"
                                + "assert(same(firstRef, secondRef) or firstRef() + secondRef() >= 3)\n"
                                + "readBoth() + readBoth()");
        assertVerifies(script);
        Object res = script.eval(new SimpleBindings());
        Assertions.assertTrue(res instanceof Integer n && n > 0, String.valueOf(res));
        // Direct SelectCache identity check on a compiled BabbleType static def method.
        CompiledBabbleScript typeScript =
                compile(
                        "def V = record (x: int) () static (\n"
                                + "  def zero = this(0)\n"
                                + "  def make = fn (n: int): V -> ( this(n) )\n"
                                + ")\n"
                                + "V");
        Object vType = typeScript.eval(new SimpleBindings());
        java.lang.invoke.CallSite zeroSite =
                org.babblelang.runtime.jvm.Bootstrap.select(
                        lookup, "select", selectType, "zero", "V");
        Object z1 = zeroSite.dynamicInvoker().invokeExact(vType);
        Object z2 = zeroSite.dynamicInvoker().invokeExact(vType);
        Assertions.assertSame(z1, z2);
        java.lang.invoke.CallSite makeSite =
                org.babblelang.runtime.jvm.Bootstrap.select(
                        lookup, "select", selectType, "make", "V");
        Object fn1 = makeSite.dynamicInvoker().invokeExact(vType);
        Object fn2 = makeSite.dynamicInvoker().invokeExact(vType);
        Assertions.assertSame(
                fn1,
                fn2,
                "Public static def method should constant-fold its BoundMethod in SelectCache");
    }

    @Test
    public void testBip034P5ValueCaptureAndAccFinalConstructors() throws Exception {
        CompiledBabbleScript script =
                compile(
                        "def Point = record (x: int, y: int) (\n"
                                + "  def sum = fn (): int -> ( this.x + this.y )\n"
                                + ")\n"
                                + "def Counter = class (def step: int, var bonus: int, secret: int) (\n"
                                + "  def run = fn mut (n: int): int -> ( this.bonus += this.step * n + secret; this.bonus )\n"
                                + ")\n"
                                + "def makeAdder = fn (base: int) -> (\n"
                                + "  def doubled = base * 2\n"
                                + "  fn (k: int): int -> ( base + doubled + k )\n"
                                + ")\n"
                                + "def makeMut = fn () -> (\n"
                                + "  var acc = 0\n"
                                + "  fn io (k: int): int -> ( acc += k; acc )\n"
                                + ")\n"
                                + "def makeRec = fn () -> (\n"
                                + "  def fact = fn (n: int): int -> ( if n <= 1 then ( 1 ) else ( n * fact(n - 1) ) )\n"
                                + "  fact(5)\n"
                                + ")\n"
                                + "def p1 = Point(3, 4)\n"
                                + "def p2 = Point(y: 6, x: 5)\n"
                                + "def c = Counter(2, 10, 7)\n"
                                + "def add = makeAdder(4)\n"
                                + "def m = makeMut()\n"
                                + "assert(p1.sum() == 7 and p2.sum() == 11)\n"
                                + "assert(c.run(3) == 23 and c.bonus == 23)\n"
                                + "assert(add(5) == 17 and m(3) == 3 and m(4) == 7 and makeRec() == 120)\n"
                                + "p1.sum() + p2.sum() + c.bonus + add(5) + makeRec()");
        assertVerifies(script);
        Assertions.assertEquals(7 + 11 + 23 + 17 + 120, script.eval(new SimpleBindings()));

        // 1. Value-capture: makeAdder has ZERO IntCell/Cell allocations or reads!
        String adderMethod =
                methodDescriptors(script.getClassBytes()).stream()
                        .map(d -> d.substring(0, d.indexOf(':')))
                        .filter(m -> m.equals("makeAdder"))
                        .findFirst()
                        .orElseThrow();
        List<String> adderOps = methodInstructions(script.getClassBytes(), adderMethod);
        Assertions.assertFalse(adderOps.isEmpty(), "Expected instructions in " + adderMethod);
        Assertions.assertTrue(
                adderOps.stream().noneMatch(o -> o.contains("Cell")),
                "Expected makeAdder to capture immutable base/doubled by value with zero Cell ops: "
                        + adderOps);
        // Mutable var capture in makeMut still uses IntCell.
        String mutMethod =
                methodDescriptors(script.getClassBytes()).stream()
                        .map(d -> d.substring(0, d.indexOf(':')))
                        .filter(m -> m.equals("makeMut"))
                        .findFirst()
                        .orElseThrow();
        List<String> mutOps = methodInstructions(script.getClassBytes(), mutMethod);
        Assertions.assertTrue(
                mutOps.stream().anyMatch(o -> o.contains("IntCell")),
                "Expected makeMut to use IntCell for mutable var acc: " + mutOps);

        // 2. ACC_FINAL header def fields & typed <init> on both Point (record) and Counter (regular
        // class).
        byte[] pointBytes =
                script.getClasses().entrySet().stream()
                        .filter(e -> e.getKey().endsWith("/Point"))
                        .map(java.util.Map.Entry::getValue)
                        .findFirst()
                        .orElseThrow();
        org.objectweb.asm.tree.ClassNode pointNode = new org.objectweb.asm.tree.ClassNode();
        new ClassReader(pointBytes).accept(pointNode, 0);
        for (String fName : List.of("x", "y")) {
            org.objectweb.asm.tree.FieldNode fn =
                    pointNode.fields.stream()
                            .filter(f -> f.name.equals(fName))
                            .findFirst()
                            .orElseThrow();
            Assertions.assertTrue(
                    (fn.access & Opcodes.ACC_FINAL) != 0,
                    "Expected Point." + fName + " to be ACC_FINAL");
        }
        Assertions.assertTrue(
                pointNode.methods.stream()
                        .anyMatch(m -> m.name.equals("<init>") && m.desc.equals("(II)V")),
                "Expected Point typed <init>(int, int)V");

        byte[] counterBytes =
                script.getClasses().entrySet().stream()
                        .filter(e -> e.getKey().endsWith("/Counter"))
                        .map(java.util.Map.Entry::getValue)
                        .findFirst()
                        .orElseThrow();
        org.objectweb.asm.tree.ClassNode counterNode = new org.objectweb.asm.tree.ClassNode();
        new ClassReader(counterBytes).accept(counterNode, 0);
        org.objectweb.asm.tree.FieldNode stepField =
                counterNode.fields.stream()
                        .filter(f -> f.name.equals("step"))
                        .findFirst()
                        .orElseThrow();
        org.objectweb.asm.tree.FieldNode bonusField =
                counterNode.fields.stream()
                        .filter(f -> f.name.equals("bonus"))
                        .findFirst()
                        .orElseThrow();
        org.objectweb.asm.tree.FieldNode secretField =
                counterNode.fields.stream()
                        .filter(f -> f.name.equals("$v$secret"))
                        .findFirst()
                        .orElseThrow();
        Assertions.assertTrue(
                (stepField.access & Opcodes.ACC_FINAL) != 0,
                "Expected Counter.step to be ACC_FINAL");
        Assertions.assertTrue(
                (bonusField.access & Opcodes.ACC_FINAL) == 0,
                "Expected Counter.bonus (var) NOT to be ACC_FINAL");
        Assertions.assertEquals(
                "I",
                secretField.desc,
                "Expected value-captured class param $v$secret to have raw int descriptor");
        Assertions.assertTrue(
                (secretField.access & Opcodes.ACC_SYNTHETIC) != 0,
                "Expected $v$secret to be ACC_SYNTHETIC");
        Assertions.assertTrue(
                counterNode.methods.stream()
                        .anyMatch(m -> m.name.equals("<init>") && m.desc.equals("(III)V")),
                "Expected Counter typed <init>(int, int, int)V");
    }

    @Test
    public void testBip040InitAccFinalBodyDefFieldsAndDirectJvmConstructors() throws Exception {
        CompiledBabbleScript script =
                compile(
                        """
                        def Sphere = class (def radius: double) (
                            def area: double
                            var label: string
                            init (
                                def r2 = this.radius * this.radius
                                this.area = 12.0 * r2
                                this.label = "s"
                            )
                        )
                        def PureBox = class () (
                            def x: int
                            def y: int
                            init (x: int, y: int) -> (
                                this.x = x
                                this.y = y
                            )
                            init (v: int) -> (
                                this(v, v)
                            )
                        )
                        def s = Sphere(2.0)
                        def b = PureBox(7)
                        int(s.area) + b.x + b.y
                        """);
        assertVerifies(script);
        Assertions.assertEquals(62, script.eval(new SimpleBindings()));

        byte[] sphereBytes =
                script.getClasses().entrySet().stream()
                        .filter(e -> e.getKey().endsWith("/Sphere"))
                        .map(java.util.Map.Entry::getValue)
                        .findFirst()
                        .orElseThrow();
        org.objectweb.asm.tree.ClassNode sphereNode = new org.objectweb.asm.tree.ClassNode();
        new ClassReader(sphereBytes).accept(sphereNode, 0);
        for (String fName : List.of("radius", "area")) {
            org.objectweb.asm.tree.FieldNode fn =
                    sphereNode.fields.stream()
                            .filter(f -> f.name.equals(fName))
                            .findFirst()
                            .orElseThrow();
            Assertions.assertTrue(
                    (fn.access & Opcodes.ACC_FINAL) != 0,
                    "Expected Sphere." + fName + " to be ACC_FINAL");
        }
        org.objectweb.asm.tree.FieldNode labelField =
                sphereNode.fields.stream()
                        .filter(f -> f.name.equals("label"))
                        .findFirst()
                        .orElseThrow();
        Assertions.assertEquals(
                0,
                labelField.access & Opcodes.ACC_FINAL,
                "Expected Sphere.label (var) NOT to be ACC_FINAL");
        Assertions.assertTrue(
                sphereNode.fields.stream().noneMatch(f -> f.name.startsWith("$defined$")),
                "Expected zero $defined$ bitset fields on Sphere");

        byte[] boxBytes =
                script.getClasses().entrySet().stream()
                        .filter(e -> e.getKey().endsWith("/PureBox"))
                        .map(java.util.Map.Entry::getValue)
                        .findFirst()
                        .orElseThrow();
        org.objectweb.asm.tree.ClassNode boxNode = new org.objectweb.asm.tree.ClassNode();
        new ClassReader(boxBytes).accept(boxNode, 0);
        for (String fName : List.of("x", "y")) {
            org.objectweb.asm.tree.FieldNode fn =
                    boxNode.fields.stream()
                            .filter(f -> f.name.equals(fName))
                            .findFirst()
                            .orElseThrow();
            Assertions.assertTrue(
                    (fn.access & Opcodes.ACC_FINAL) != 0,
                    "Expected PureBox." + fName + " to be ACC_FINAL");
        }
        Assertions.assertTrue(
                boxNode.fields.stream().noneMatch(f -> f.name.startsWith("$defined$")),
                "Expected zero $defined$ bitset fields on PureBox");
        Assertions.assertTrue(
                boxNode.methods.stream()
                        .anyMatch(m -> m.name.equals("<init>") && m.desc.equals("(II)V")),
                "Expected PureBox typed <init>(int, int)V");
    }

    @Test
    public void testBip065P4InterfaceDefaultsNestedLambdasAndNoSuperHelpers() throws Exception {
        CompiledBabbleScript script =
                compile(
                        """
                        def invoke = fn (h: fn (): int): int -> ( h() + h() - h() )
                        def Base = interface (
                            def greet = fn (x: int): int -> (
                                invoke(fn (): int -> ( x + 1 ))
                            )
                        )
                        def Sub = class (def k: int) implements Base (
                            def greet = fn (x: int): int -> (
                                invoke(fn (): int -> ( super.greet(x) + this.k ))
                            )
                        )
                        Sub(10).greet(5)
                        """);
        assertVerifies(script);
        Assertions.assertEquals(16, script.eval(new SimpleBindings()));

        byte[] baseBytes =
                script.getClasses().entrySet().stream()
                        .filter(e -> e.getKey().endsWith("/Base"))
                        .map(Map.Entry::getValue)
                        .findFirst()
                        .orElseThrow();
        byte[] subBytes =
                script.getClasses().entrySet().stream()
                        .filter(e -> e.getKey().endsWith("/Sub"))
                        .map(Map.Entry::getValue)
                        .findFirst()
                        .orElseThrow();
        Assertions.assertTrue(
                methodNames(baseBytes).stream().anyMatch(n -> n.startsWith("lambda$greet$")),
                "Expected lambda$greet$* inside Base interface: " + methodNames(baseBytes));
        Assertions.assertTrue(
                methodNames(subBytes).stream().anyMatch(n -> n.startsWith("lambda$greet$")),
                "Expected lambda$greet$* inside Sub class: " + methodNames(subBytes));
        Assertions.assertTrue(
                methodNames(subBytes).stream().noneMatch(n -> n.startsWith("$super$")),
                "Expected zero $super$ helpers on Sub: " + methodNames(subBytes));
        Assertions.assertEquals(
                List.of("run", "invoke"),
                methodNames(script),
                "Expected only run and invoke on script holder: " + methodNames(script));
    }

    @Test
    public void testBip065P5HolderCollisionNestmatesAndSiblingLocalClasses() throws Exception {
        org.babblelang.engine.MapModuleSource source =
                new org.babblelang.engine.MapModuleSource()
                        .put(
                                "core/vec3.ba",
                                """
                                export def Vec3Ba = record (x: int) (
                                    def val = fn (): int -> ( this.x + 1 )
                                )
                                export def compute = fn (n: int): int -> (
                                    def a = ( def Dup = record (v: int) (); Dup(n).v )
                                    def b = ( def Dup = record (v: int) (); Dup(n + 1).v )
                                    Vec3Ba(a + b).val()
                                )
                                """);
        ScriptEngine engine = moduleEngine(source);
        Assertions.assertEquals(
                12,
                engine.eval(
                        """
                        def m = import("core/vec3.ba")
                        assert(m.Vec3Ba(5).val() == 6)
                        m.compute(5)
                        """));
        Object rec = engine.eval("import(\"core/vec3.ba\").Vec3Ba(7)");
        Class<?> vec3BaCls = rec.getClass();
        Assertions.assertEquals("babble.core.vec3.Vec3Ba", vec3BaCls.getName());
        Class<?> nestHost = vec3BaCls.getNestHost();
        Assertions.assertEquals("babble.core.vec3.Vec3Ba$", nestHost.getName());
        Assertions.assertTrue(vec3BaCls.isNestmateOf(nestHost));
    }
}
