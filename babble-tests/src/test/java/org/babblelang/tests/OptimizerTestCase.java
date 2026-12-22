package org.babblelang.tests;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.Instruction;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import javax.script.CompiledScript;
import javax.script.ScriptException;
import javax.script.SimpleBindings;
import org.antlr.v4.runtime.CharStreams;
import org.babblelang.analysis.BlockScopes;
import org.babblelang.analysis.ScopeAnalysis;
import org.babblelang.backend.jvm.CompiledBabbleScript;
import org.babblelang.backend.jvm.Debugging;
import org.babblelang.compiler.BabbleCompiler;
import org.babblelang.compiler.Babblec;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.ir.hir.HirBuilder;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirPrinter;
import org.babblelang.ir.hir.HirVerifier;
import org.babblelang.opt.PassContext;
import org.babblelang.opt.PassManager;
import org.babblelang.parser.BabbleParser;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

/**
 * Soundness, API/plumbing, {@code babblec} AOT cross-module inlining, error line-number fidelity,
 * and bytecode inspection tests for the {@code BIP014} / {@code BIP027-I2} HIR optimizer ({@code
 * HirEGraphSimplifyPass}, {@code InlinePass}, {@code HirDcePass}, {@code HirLicmPass}, {@code
 * ScalarReplacePass}, {@code FbipReusePass}). Canonical {@code -O0} vs. {@code -O1} HIR goldens
 * live in {@code babble-tests/src/test/batest/compiler/*.batest.md} ({@code BIP029}).
 */
public class OptimizerTestCase {

    private static BabbleScriptEngine newEngine() {
        return (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
    }

    private static HirModule optimizeHir(String source, int optLevel) {
        var lexer = new org.babblelang.parser.BabbleLexer(CharStreams.fromString(source, "<test>"));
        var parser = new BabbleParser(new org.antlr.v4.runtime.CommonTokenStream(lexer));
        BabbleParser.FileContext file = parser.file();
        Assertions.assertEquals(
                0, parser.getNumberOfSyntaxErrors(), "Syntax error in test snippet");
        ScopeAnalysis scopes = BlockScopes.analyze(file);
        HirModule hir =
                HirBuilder.build(
                        "org/babblelang/generated/OptTest",
                        "<test>",
                        scopes.typedTree(),
                        Map.of(),
                        Map.of());
        HirVerifier.verify(hir);
        PassContext ctx = new PassContext(optLevel, true, null, false, Map.of());
        HirModule out = PassManager.defaultFor(optLevel).optimize(hir, ctx);
        HirVerifier.verify(out);
        return out;
    }

    private static Object evalInMode(String source, String mode, int optLevel) throws Exception {
        BabbleScriptEngine engine = newEngine();
        engine.put(BabbleScriptEngine.MODE, mode);
        if ("compile".equals(mode)) {
            engine.put(BabbleCompiler.OPT_LEVEL, optLevel);
        }
        CompiledScript script = engine.compile(source);
        if (script instanceof CompiledBabbleScript cbs) {
            for (byte[] bytes : cbs.getClasses().values()) {
                Debugging.verify(bytes, cbs.getScriptClass().getClassLoader());
            }
        }
        return script.eval(new SimpleBindings());
    }

    private static Object assertThreeWayEqual(String source) throws Exception {
        Object interp = evalInMode(source, "interpret", 0);
        Object o0 = evalInMode(source, "compile", 0);
        Object o1 = evalInMode(source, "compile", 1);
        Assertions.assertEquals(interp, o0, "interpret vs -O0 mismatch for:\n" + source);
        Assertions.assertEquals(interp, o1, "interpret vs -O1 mismatch for:\n" + source);
        return o1;
    }

    // ------------------------------------------------------------------ O1: Constant Folding
    // Soundness

    @Test
    public void testConstFoldDoesNotFoldDivisionByZero() throws Exception {
        String src = "def boom = fn io (): int -> (\n  java.lang.Math.floorDiv(1, 0)\n)\nboom()";
        ScriptException interp =
                Assertions.assertThrows(
                        ScriptException.class, () -> evalInMode(src, "interpret", 0));
        ScriptException o0 =
                Assertions.assertThrows(ScriptException.class, () -> evalInMode(src, "compile", 0));
        ScriptException o1 =
                Assertions.assertThrows(ScriptException.class, () -> evalInMode(src, "compile", 1));
        Assertions.assertEquals(interp.getLineNumber(), o0.getLineNumber());
        Assertions.assertEquals(interp.getLineNumber(), o1.getLineNumber());
        Assertions.assertEquals(2, o1.getLineNumber());
    }

    // ------------------------------------------------------------------ O8: InlinePass

    @Test
    public void testBip024SelfTailCallsAreLoweredAtEveryLevelAndNeverInlined() throws Exception {
        String src =
                ""
                        + "def count = fn (n: int, acc: int): int -> ( if n == 0 then ( acc ) else ( recurse(n - 1, acc + 1) ) )\n"
                        + "def caller = fn (n: int): int -> ( count(n, 0) )\n"
                        + "caller(1000000)";

        Assertions.assertEquals(1000000, assertThreeWayEqual(src));

        for (int level : new int[] {0, 1}) {
            String ir = HirPrinter.print(optimizeHir(src, level));
            int countStart = ir.indexOf("[count]");
            int callerStart = ir.indexOf("[caller]");
            Assertions.assertTrue(countStart >= 0 && callerStart > countStart, ir);
            // A self tail call is part of the language (BIP024-D2): lowered at -O0 already.
            Assertions.assertTrue(
                    ir.substring(countStart, callerStart).contains("(tail-call #1 "),
                    "-O" + level + ":\n" + ir);
            // Its jump only makes sense in its own method: the small count is never inlined into
            // caller.
            Assertions.assertTrue(
                    ir.substring(callerStart).contains("(call-fn #1 "), "-O" + level + ":\n" + ir);
        }
    }

    @Test
    public void testIntraModuleInliningAndConstFoldFixedPoint() throws Exception {
        String src =
                ""
                        + "def sq = fn (x: int): int -> ( x * x )\n"
                        + "def sumSq = fn (a: int, b: int): int -> ( sq(a) + sq(b) )\n"
                        + "def constFolded = fn (): int -> ( sq(5) )\n"
                        + "\"\" + sumSq(3, 4) + \":\" + constFolded()";

        Assertions.assertEquals("25:25", assertThreeWayEqual(src));

        String ir = HirPrinter.print(optimizeHir(src, 1));
        // Inside sumSq and constFolded, direct calls to sq should be inlined away.
        int sumSqStart = ir.indexOf("[sumSq]");
        int constStart = ir.indexOf("[constFolded]");
        Assertions.assertTrue(sumSqStart >= 0 && constStart > sumSqStart, ir);
        String sumSqIr = ir.substring(sumSqStart, constStart);
        Assertions.assertFalse(
                sumSqIr.contains("(call-fn "), "sq(a) + sq(b) should inline:\n" + sumSqIr);

        String constIr = ir.substring(constStart);
        Assertions.assertFalse(
                constIr.contains("(call-fn "), "sq(5) should inline & fold:\n" + constIr);
        Assertions.assertTrue(constIr.contains("25:int"), "sq(5) should fold to 25:\n" + constIr);
    }

    @Test
    public void testInlinedErrorPreservesCalleeLineNumber() throws Exception {
        // BIP014-D5: throwing inside an inlined helper must report the helper's exact source line
        // (line 2).
        String src =
                ""
                        + "def toInt = fn (v: any?): int -> (\n"
                        + "  v as int\n"
                        + ")\n"
                        + "def caller = fn (v: any?): int -> (\n"
                        + "  toInt(v)\n"
                        + ")\n"
                        + "caller(null)";

        ScriptException interp =
                Assertions.assertThrows(
                        ScriptException.class, () -> evalInMode(src, "interpret", 0));
        ScriptException o0 =
                Assertions.assertThrows(ScriptException.class, () -> evalInMode(src, "compile", 0));
        ScriptException o1 =
                Assertions.assertThrows(ScriptException.class, () -> evalInMode(src, "compile", 1));
        Assertions.assertEquals(2, interp.getLineNumber());
        Assertions.assertEquals(2, o0.getLineNumber());
        Assertions.assertEquals(2, o1.getLineNumber());
    }

    @Test
    public void testRecursiveFunctionIsNotInfinitelyInlined() throws Exception {
        String src =
                ""
                        + "def fib = fn (n: int): int -> ( if n < 2 then ( n ) else ( recurse(n - 1) + recurse(n - 2) ) )\n"
                        + "fib(10)";
        Assertions.assertEquals(55, assertThreeWayEqual(src));
    }

    @Test
    public void testCrossModuleDirectCallsAndSmallExportInlining(@TempDir Path dir)
            throws Exception {
        Files.writeString(
                dir.resolve("math.ba"),
                "export def sq = fn (x: int): int -> ( x * x )\n"
                        + "export def bigSq = fn (x: int): int -> ( if x < 0 then ( return x * x ); x * x )\n",
                StandardCharsets.UTF_8);
        Files.writeString(
                dir.resolve("main.ba"),
                "def m = import(\"math.ba\")\n"
                        + "export def calc = fn (n: int): int -> ( m.sq(n) + 1 )\n"
                        + "export def calcBig = fn (n: int): int -> ( m.bigSq(n) + 1 )\n"
                        + "println(calc(7) + calcBig(7))\n",
                StandardCharsets.UTF_8);

        Path jarO0 = dir.resolve("app-o0.jar");
        Path jarO1 = dir.resolve("app-o1.jar");
        Babblec.compile(
                dir.resolve("main.ba"), dir, jarO0, new javax.script.SimpleScriptContext(), 0);
        Babblec.compile(
                dir.resolve("main.ba"), dir, jarO1, new javax.script.SimpleScriptContext(), 1);

        // Both jars must print 100.
        Assertions.assertEquals("100", runJar(jarO0));
        Assertions.assertEquals("100", runJar(jarO1));

        // At -O0, both calls emit direct INVOKESTATIC to MathBa's typed entry points (no Bootstrap
        // indy).
        List<String> o0Calls = findCallsInMethod(jarO0, "calc");
        Assertions.assertTrue(
                o0Calls.stream().anyMatch(c -> c.endsWith(".sq")),
                "m.sq(n) should lower to direct INVOKESTATIC at -O0, found calls: " + o0Calls);

        // At -O1, small m.sq(n) is inlined (no call to sq or Module.exportAt), while non-inlineable
        // m.bigSq(n) stays a direct INVOKESTATIC to bigSq.
        List<String> o1Calls = findCallsInMethod(jarO1, "calc");
        Assertions.assertTrue(
                o1Calls.stream()
                        .noneMatch(c ->
                                c.contains("sq") || c.contains("exportAt") || c.contains("apply")),
                "m.sq(n) should be inlined cleanly at -O1, found calls: " + o1Calls);
        List<String> o1BigCalls = findCallsInMethod(jarO1, "calcBig");
        Assertions.assertTrue(
                o1BigCalls.stream().anyMatch(c -> c.endsWith(".bigSq")),
                "non-inlineable m.bigSq(n) should use direct INVOKESTATIC at -O1, found calls: "
                        + o1BigCalls);

        // Regular BabbleScriptEngine (not just babblec) also inlines m.sq(n) and emits direct
        // INVOKESTATIC for m.bigSq(n).
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, "compile");
        engine.put(BabbleCompiler.OPT_LEVEL, 1);
        engine.put(
                BabbleScriptEngine.MODULE_SOURCE,
                org.babblelang.engine.FileModuleSource.rooted(dir));
        org.babblelang.backend.jvm.CompiledBabbleScript compiled =
                (org.babblelang.backend.jvm.CompiledBabbleScript)
                        engine.compile(Files.readString(dir.resolve("main.ba")));
        byte[] mainBytes = compiled.getClassBytes();
        List<String> jitSqCalls = findCallsInClassBytes(mainBytes, "calc");
        Assertions.assertTrue(
                jitSqCalls.stream()
                        .noneMatch(c ->
                                c.contains("sq") || c.contains("exportAt") || c.contains("apply")),
                "m.sq(n) should inline in BabbleScriptEngine -O1 too, found calls: " + jitSqCalls);
        List<String> jitBigCalls = findCallsInClassBytes(mainBytes, "calcBig");
        Assertions.assertTrue(
                jitBigCalls.stream().anyMatch(c -> c.endsWith(".bigSq")),
                "m.bigSq(n) should lower to direct INVOKESTATIC in BabbleScriptEngine -O1, found calls: "
                        + jitBigCalls);
    }

    // ------------------------------------------------------------------ O4: HirDcePass

    @Test
    public void testDceEliminatesScpTerminatingCallsAndPreservesNonTerminatingOnes()
            throws Exception {
        String src =
                ""
                        + "def fib = fn (n: int): int -> ( if n <= 1 then ( n ) else ( fib(n - 1) + fib(n - 2) ) )\n"
                        + "def sumList = fn (xs: list of int): int -> (\n"
                        + "  var total = 0\n"
                        + "  for x in xs do ( total += x )\n"
                        + "  total\n"
                        + ")\n"
                        + "def unguarded = fn (n: int): int -> ( if n == 0 then ( 0 ) else ( unguarded(n - 1) ) )\n"
                        + "def caller = fn (n: int, xs: list of int): int -> (\n"
                        + "  def deadFib = fib(n)\n"
                        + "  def deadSum = sumList(xs)\n"
                        + "  def maybeInf = unguarded(0)\n"
                        + "  n + 1\n"
                        + ")\n"
                        + "caller(6, list.of(1, 2, 3))";

        Assertions.assertEquals(7, assertThreeWayEqual(src));

        String ir = HirPrinter.print(optimizeHir(src, 1));
        int callerStart = ir.indexOf("[caller]");
        Assertions.assertTrue(callerStart >= 0, ir);
        String callerIr = ir.substring(callerStart);
        Assertions.assertFalse(
                callerIr.contains("deadFib"),
                "SCP-certified fib(n) dead local should be eliminated:\n" + callerIr);
        Assertions.assertFalse(
                callerIr.contains("deadSum"),
                "Finite-collection sumList(xs) dead local should be eliminated:\n" + callerIr);
        Assertions.assertTrue(
                callerIr.contains("(call-fn #3 0:int)"),
                "Non-terminating unguarded(0) call must be preserved:\n" + callerIr);
    }

    // ------------------------------------------------------------------ O6: HirLicmPass

    @Test
    public void testLicmDoesNotHoistImpureVolatileOrThrowingExpressions() throws Exception {
        // 1. Throwing expression inside a 0-iteration loop MUST NOT be hoisted!
        String zeroIterThrow =
                ""
                        + "def f = fn io (n: int, d: int): int -> (\n"
                        + "  var i = 0\n"
                        + "  var s = 0\n"
                        + "  while i < n do (\n"
                        + "    s = s + java.lang.Math.floorDiv(10, d)\n"
                        + "    i += 1\n"
                        + "  )\n"
                        + "  s\n"
                        + ")\n"
                        + "f(0, 0)";
        Assertions.assertEquals(0, assertThreeWayEqual(zeroIterThrow));

        // 2. Impure / mutating counter inside a loop MUST execute N times.
        String impureLoop =
                ""
                        + "var count = 0\n"
                        + "def tick = fn io (): int -> ( count = count + 1; count )\n"
                        + "def run = fn io (n: int): int -> (\n"
                        + "  var i = 0\n"
                        + "  var s = 0\n"
                        + "  while i < n do (\n"
                        + "    s = s + tick()\n"
                        + "    i += 1\n"
                        + "  )\n"
                        + "  s\n"
                        + ")\n"
                        + "run(5)";
        Assertions.assertEquals(15, assertThreeWayEqual(impureLoop));
    }

    // ------------------------------------------------------------------ Dump IR & Plumbing

    @Test
    @ResourceLock(Resources.GLOBAL)
    public void testDumpIrEmitsPreAndPostHir() throws Exception {
        BabbleScriptEngine engine = newEngine();
        engine.put(BabbleScriptEngine.MODE, "compile");
        engine.put(BabbleCompiler.OPT_LEVEL, 1);
        engine.put(BabbleCompiler.DUMP_IR, "hir");

        PrintStream origErr = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        try {
            System.setErr(new PrintStream(captured, true, StandardCharsets.UTF_8));
            CompiledScript cs = engine.compile("def x = 1 + 2; x");
            Assertions.assertEquals(3, cs.eval(new SimpleBindings()));
        } finally {
            System.setErr(origErr);
        }
        String errText = captured.toString(StandardCharsets.UTF_8);
        Assertions.assertTrue(errText.contains("hir-before"), errText);
        Assertions.assertTrue(errText.contains("hir-after"), errText);
    }

    @Test
    public void testInlineResolvedOverloadAlternative() throws Exception {
        String source =
                "def f = overload (\n"
                        + "  fn (x: int): int -> ( x * 2 + 1 ),\n"
                        + "  fn (s: string): int -> ( s.length() )\n"
                        + ")\n"
                        + "def calc = fn (n: int): int -> ( f(n) )\n"
                        + "calc(20)";
        BabbleScriptEngine engine = newEngine();
        engine.put(BabbleScriptEngine.MODE, "compile");
        engine.put(BabbleCompiler.OPT_LEVEL, 1);
        CompiledScript cs = engine.compile(source);
        Assertions.assertEquals(41, cs.eval(new SimpleBindings()));
        byte[] bytes = ((org.babblelang.backend.jvm.CompiledBabbleScript) cs).getClassBytes();
        ClassModel cm = ClassFile.of().parse(bytes);
        List<String> calls = methodCalls(cm, "calc");
        Assertions.assertTrue(
                calls.isEmpty(),
                "Expected resolved overload alternative to be inlined into calc, got calls: "
                        + calls);
    }

    @Test
    public void testBip028TryCatchOptimizerPasses() throws Exception {
        // 1. -O1 eliminates dead catch on a pure nothrow try body (zero exception_table entries)
        String deadCatch = "def f = fn (x: int): int -> ( try ( x + 1 ) catch ( 99 ) )\n" + "f(41)";
        BabbleScriptEngine engine = newEngine();
        engine.put(BabbleScriptEngine.MODE, "compile");
        engine.put(BabbleCompiler.OPT_LEVEL, 1);
        CompiledScript cs = engine.compile(deadCatch);
        Assertions.assertEquals(42, cs.eval(new SimpleBindings()));
        ClassModel cm =
                ClassFile.of()
                        .parse(
                                ((org.babblelang.backend.jvm.CompiledBabbleScript) cs)
                                        .getClassBytes());
        MethodModel fMethod =
                cm.methods().stream()
                        .filter(m -> m.methodName().stringValue().equals("f"))
                        .findFirst()
                        .orElseThrow();
        Assertions.assertTrue(
                fMethod.code().orElseThrow().exceptionHandlers().isEmpty(),
                "Expected -O1 HirDcePass to eliminate dead catch on pure nothrow try, got "
                        + fMethod.code().orElseThrow().exceptionHandlers());

        // 2. Dead code after throw is eliminated and LICM does not hoist a throwing expression out
        // of try
        String licmAndThrow =
                "def g = fn (n: int): int -> (\n"
                        + "  var acc = 0\n"
                        + "  var i = 0\n"
                        + "  while i < n do (\n"
                        + "    acc += try (\n"
                        + "      if i == 0 then ( throw exception(\"skip\"); 999 ) else ( 10 )\n"
                        + "    ) catch: exception ( 1 )\n"
                        + "    i += 1\n"
                        + "  )\n"
                        + "  acc\n"
                        + ")\n"
                        + "g(3)";
        CompiledScript cs2 = engine.compile(licmAndThrow);
        Assertions.assertEquals(21, cs2.eval(new SimpleBindings()));

        // 3. Helper inside try IS inlined; function containing try is NOT inlined into caller
        String inlineTry =
                "def inc = fn (x: int): int -> ( x + 1 )\n"
                        + "def wrapped = fn (x: int): int -> ( try ( inc(x) ) catch ( 0 ) )\n"
                        + "def caller = fn (x: int): int -> ( wrapped(x) )\n"
                        + "caller(5)";
        CompiledScript cs3 = engine.compile(inlineTry);
        Assertions.assertEquals(6, cs3.eval(new SimpleBindings()));
        ClassModel cm3 =
                ClassFile.of()
                        .parse(
                                ((org.babblelang.backend.jvm.CompiledBabbleScript) cs3)
                                        .getClassBytes());
        List<String> wrappedCalls = methodCalls(cm3, "wrapped");
        Assertions.assertTrue(
                wrappedCalls.stream().noneMatch(c -> c.contains("inc")),
                "Expected helper inc to be inlined into try body, got: " + wrappedCalls);
    }

    // ------------------------------------------------------------------ BIP014-I4: Record SROA,
    // $unboxed borrow, FBIP & record LICM

    @Test
    public void testRecordScalarReplacementZeroAllocationsInLoop() throws Exception {
        String src =
                ""
                        + "def Vec3 = record (x: double, y: double, z: double) (\n"
                        + "  def plus = fn (o: Vec3): Vec3 -> ( Vec3(this.x + o.x, this.y + o.y, this.z + o.z) )\n"
                        + "  def dot = fn (o: Vec3): double -> ( this.x * o.x + this.y * o.y + this.z * o.z )\n"
                        + "  def swapXY = fn (): Vec3 -> ( Vec3(this.y, this.x, this.z) )\n"
                        + ")\n"
                        + "def run = fn (n: int): double -> (\n"
                        + "  var acc = Vec3(0.0, 0.0, 0.0)\n"
                        + "  def step = Vec3(1.0, 2.0, 3.0)\n"
                        + "  var i = 0\n"
                        + "  while i < n do (\n"
                        + "    acc = (acc + step).swapXY()\n"
                        + "    i = i + 1\n"
                        + "  )\n"
                        + "  acc.dot(step)\n"
                        + ")\n"
                        + "run(10)";

        Assertions.assertEquals(135.0, (Double) assertThreeWayEqual(src), 1e-9);

        BabbleScriptEngine engine = newEngine();
        engine.put(BabbleScriptEngine.MODE, "compile");
        engine.put(BabbleCompiler.OPT_LEVEL, 1);
        CompiledBabbleScript cs = (CompiledBabbleScript) engine.compile(src);
        ClassModel cm = ClassFile.of().parse(cs.getClassBytes());
        MethodModel run =
                cm.methods().stream()
                        .filter(m -> m.methodName().stringValue().equals("fn$0$run"))
                        .findFirst()
                        .orElseThrow();
        List<String> calls = new ArrayList<>();
        List<String> news = new ArrayList<>();
        for (CodeElement elem : run.code().orElseThrow()) {
            if (elem instanceof InvokeInstruction mi) {
                calls.add(mi.owner().asInternalName() + "." + mi.name().stringValue());
            } else if (elem instanceof NewObjectInstruction ni) {
                news.add(ni.className().asInternalName());
            }
        }
        Assertions.assertTrue(
                calls.stream()
                        .noneMatch(c ->
                                c.contains("Vec3") || c.contains(".$new") || c.contains(".m$")),
                "Expected zero Vec3 allocations or method calls in scalar-replaced loop, got: "
                        + calls);
        Assertions.assertTrue(
                news.isEmpty(),
                "Expected zero NEW allocations in scalar-replaced loop, got: " + news);
    }

    @Test
    public void testUnboxedBorrowRecordEntryPoint() throws Exception {
        // Large enough (> 35 HIR nodes) that InlinePass will not inline heavyDot, so
        // ScalarReplacePass
        // synthesizes heavyDot$unboxed taking 6 primitive doubles directly.
        String src =
                ""
                        + "def Vec3 = record (x: double, y: double, z: double)\n"
                        + "def heavyDot = fn (a: Vec3, b: Vec3): double -> (\n"
                        + "  def d1 = a.x * b.x + a.y * b.y + a.z * b.z\n"
                        + "  def d2 = (a.x + 1.0) * (b.x - 0.5) + (a.y + 2.0) * (b.y - 0.25) + (a.z + 3.0) * (b.z - 0.125)\n"
                        + "  def d3 = (a.x - a.y) * (b.x - b.y) + (a.y - a.z) * (b.y - b.z) + (a.z - a.x) * (b.z - b.x)\n"
                        + "  d1 + d2 + d3\n"
                        + ")\n"
                        + "def run = fn (n: int): double -> (\n"
                        + "  def a = Vec3(1.0, 2.0, 3.0)\n"
                        + "  def b = Vec3(0.5, 1.5, 2.5)\n"
                        + "  var i = 0\n"
                        + "  var s = 0.0\n"
                        + "  while i < n do (\n"
                        + "    s = s + heavyDot(a, b)\n"
                        + "    i = i + 1\n"
                        + "  )\n"
                        + "  s\n"
                        + ")\n"
                        + "run(5)";

        Object expected = assertThreeWayEqual(src);
        Assertions.assertInstanceOf(Double.class, expected);

        BabbleScriptEngine engine = newEngine();
        engine.put(BabbleScriptEngine.MODE, "compile");
        engine.put(BabbleCompiler.OPT_LEVEL, 1);
        CompiledBabbleScript cs = (CompiledBabbleScript) engine.compile(src);
        ClassModel cm = ClassFile.of().parse(cs.getClassBytes());
        MethodModel unboxed =
                cm.methods().stream()
                        .filter(m -> m.methodName().stringValue().endsWith("$unboxed"))
                        .findFirst()
                        .orElseThrow(() ->
                                new AssertionError(
                                        "Expected $unboxed method, got: "
                                                + cm.methods().stream()
                                                        .map(m ->
                                                                m.methodName().stringValue()
                                                                        + m.methodType()
                                                                                .stringValue())
                                                        .toList()));
        Assertions.assertTrue(
                unboxed.methodType().stringValue().endsWith("DDDDDD)D"),
                "Expected 6 unboxed doubles, got: " + unboxed.methodType().stringValue());

        List<String> runCalls = methodCalls(cm, "fn$1$run");
        Assertions.assertTrue(
                runCalls.stream().anyMatch(c -> c.endsWith("$unboxed")),
                "Expected run to call $unboxed, got: " + runCalls);
        Assertions.assertTrue(
                runCalls.stream().noneMatch(c -> c.endsWith(".$new")),
                "Expected zero Vec3.$new allocations in run, got: " + runCalls);
    }

    @Test
    public void testFbipCollectionAndMutableRecordReuse() throws Exception {
        String src =
                ""
                        + "def Holder = record (items: mut list of int, count: int)\n"
                        + "def Vec2 = record (x: int, y: int)\n"
                        + "def reuseList = fn (xs: mut unique list of int): mut unique list of int -> (\n"
                        + "  def ys = list(from: move(xs))\n"
                        + "  ys.add(99)\n"
                        + "  ys\n"
                        + ")\n"
                        + "def reuseSet = fn (s: mut unique set of int): mut unique set of int -> (\n"
                        + "  def t = set(from: move(s))\n"
                        + "  t.add(7)\n"
                        + "  t\n"
                        + ")\n"
                        + "def reuseMap = fn (m: mut unique map of (string, int)): mut unique map of (string, int) -> (\n"
                        + "  def n = map(from: move(m))\n"
                        + "  n.put(\"b\", 2)\n"
                        + "  n\n"
                        + ")\n"
                        + "def bumpHolder = fn (h: mut unique Holder): Holder -> (\n"
                        + "  Holder(h.items, h.count + 1)\n"
                        + ")\n"
                        + "def bumpVec = fn (v: unique Vec2): Vec2 -> (\n"
                        + "  Vec2(v.x + 1, v.y)\n"
                        + ")\n"
                        + "def driver = fn (): string -> (\n"
                        + "  def a = list(1, 2)\n"
                        + "  def a2 = reuseList(move(a))\n"
                        + "  def s0 = set(3)\n"
                        + "  def s2 = reuseSet(move(s0))\n"
                        + "  def m0 = map(entry(\"a\", 1))\n"
                        + "  def m2 = reuseMap(move(m0))\n"
                        + "  def h0 = Holder(list(10), 1)\n"
                        + "  def h1 = bumpHolder(move(h0))\n"
                        + "  def v0 = Vec2(5, 6)\n"
                        + "  def v1 = bumpVec(v0)\n"
                        + "  \"\" + a2.size() + \":\" + s2.size() + \":\" + m2.size() + \":\" + h1.count + \":\" + v0.x + \":\" + v1.x\n"
                        + ")\n"
                        + "driver()";

        Assertions.assertEquals("3:2:2:2:5:6", assertThreeWayEqual(src));

        BabbleScriptEngine engine = newEngine();
        engine.put(BabbleScriptEngine.MODE, "compile");
        engine.put(BabbleCompiler.OPT_LEVEL, 1);
        CompiledBabbleScript cs = (CompiledBabbleScript) engine.compile(src);
        ClassModel cm = ClassFile.of().parse(cs.getClassBytes());

        List<String> listCalls = methodCalls(cm, "reuseList");
        Assertions.assertTrue(
                listCalls.contains("org/babblelang/runtime/jvm/CoreCollections.listReuseOrCopy"),
                "Expected listReuseOrCopy in reuseList, got: " + listCalls);
        List<String> setCalls = methodCalls(cm, "reuseSet");
        Assertions.assertTrue(
                setCalls.contains("org/babblelang/runtime/jvm/CoreCollections.setReuseOrCopy"),
                "Expected setReuseOrCopy in reuseSet, got: " + setCalls);
        List<String> mapCalls = methodCalls(cm, "reuseMap");
        Assertions.assertTrue(
                mapCalls.contains("org/babblelang/runtime/jvm/CoreCollections.mapReuseOrCopy"),
                "Expected mapReuseOrCopy in reuseMap, got: " + mapCalls);
        List<String> holderCalls = methodCalls(cm, "bumpHolder");
        Assertions.assertTrue(
                holderCalls.stream().noneMatch(c -> c.endsWith(".$new")),
                "Expected in-place RecordReuse (no $new) in bumpHolder, got: " + holderCalls);
    }

    @Test
    public void testCrossModuleRecordInliningInBabblecAot(@TempDir Path dir) throws Exception {
        // babblec AOT cross-module record method inlining + scalar replacement
        Files.writeString(
                dir.resolve("vec.ba"),
                ""
                        + "export def Vec3 = record (x: double, y: double, z: double) (\n"
                        + "  def plus = fn (o: Vec3): Vec3 -> ( Vec3(this.x + o.x, this.y + o.y, this.z + o.z) )\n"
                        + "  def dot = fn (o: Vec3): double -> ( this.x * o.x + this.y * o.y + this.z * o.z )\n"
                        + ")\n");
        Files.writeString(
                dir.resolve("main.ba"),
                ""
                        + "def v = import(\"vec.ba\")\n"
                        + "def calc = fn (n: int): double -> (\n"
                        + "  def a = v.Vec3(1.0, 2.0, 3.0)\n"
                        + "  def b = v.Vec3(0.5, -0.25, 0.125)\n"
                        + "  var i = 0\n"
                        + "  var s = 0.0\n"
                        + "  while i < n do (\n"
                        + "    def c = a + b\n"
                        + "    s = s + c.dot(a)\n"
                        + "    i = i + 1\n"
                        + "  )\n"
                        + "  s\n"
                        + ")\n"
                        + "println(calc(4))\n");
        Path jar = dir.resolve("app.jar");
        Babblec.compile(
                dir.resolve("main.ba"), dir, jar, new javax.script.SimpleScriptContext(), 1);
        Assertions.assertEquals("57.5", runJar(jar));
        List<String> calls = findCallsInMethod(jar, "fn$0$calc");
        Assertions.assertTrue(
                calls.stream()
                        .noneMatch(c ->
                                c.endsWith(".$new") || c.contains(".plus") || c.contains(".dot")),
                "Expected cross-module Vec3 methods to inline & scalar-replace in AOT jar, got: "
                        + calls);
    }

    @Test
    public void testO2UnifiedHirPipelineAndBytecode() throws Exception {
        String code =
                ""
                        + "def f = fn (flag: bool, x: double): double -> (\n"
                        + "  def k = if flag then (4) else (4)\n"
                        + "  def a = java.lang.Math.abs(x)\n"
                        + "  def b = java.lang.Math.abs(a)\n"
                        + "  b + (k * 10 + 2)\n"
                        + ")\n"
                        + "f(true, -3.5)\n";
        List<String> hirStages = new ArrayList<>();
        org.babblelang.ir.IrObserver obs =
                new org.babblelang.ir.IrObserver() {
                    @Override
                    public void onSnapshot(org.babblelang.ir.IrSnapshot snap) {
                        if (snap.tier() == org.babblelang.ir.IrTier.HIR) {
                            hirStages.add(snap.stage());
                        }
                    }

                    @Override
                    public boolean wants(
                            org.babblelang.ir.IrTier tier, int optLevel, String stage) {
                        return tier == org.babblelang.ir.IrTier.HIR;
                    }
                };
        BabbleScriptEngine engine = newEngine();
        engine.put(BabbleScriptEngine.MODE, "compile");
        engine.put(BabbleCompiler.OPT_LEVEL, 2);
        engine.put(BabbleCompiler.IR_OBSERVER, obs);
        CompiledBabbleScript cs = (CompiledBabbleScript) engine.compile(code);
        Assertions.assertTrue(
                hirStages.contains("before"), "Expected HIR before snapshot: " + hirStages);
        Assertions.assertTrue(
                hirStages.contains("after:HirSccp"),
                "Expected HIR after:HirSccp snapshot: " + hirStages);
        Assertions.assertTrue(
                hirStages.contains("after:HirAeGraph"),
                "Expected HIR after:HirAeGraph snapshot: " + hirStages);
        Assertions.assertTrue(
                hirStages.contains("final"), "Expected HIR final snapshot: " + hirStages);
        Object res = cs.eval();
        Assertions.assertEquals(45.5, ((Number) res).doubleValue(), 1e-9);
        ClassModel cm = ClassFile.of().parse(cs.getClassBytes());
        List<String> calls = methodCalls(cm, "f");
        long absCalls = calls.stream().filter(c -> c.equals("java/lang/Math.abs")).count();
        Assertions.assertEquals(
                1,
                absCalls,
                "Expected -O2 HirAeGraphPass to collapse Math.abs(Math.abs(x)) to 1 call, got: "
                        + calls);
    }

    @Test
    public void testO2BabblecAotJar(@TempDir Path dir) throws Exception {
        Files.writeString(
                dir.resolve("main.ba"),
                ""
                        + "def Lim = record (k: int)\n"
                        + "def sumTo = fn (lim: Lim, a: int, b: int): int -> (\n"
                        + "  var i = 0\n"
                        + "  var acc = 0\n"
                        + "  while i < a * b + lim.k do (\n"
                        + "    acc += i\n"
                        + "    i += 1\n"
                        + "  )\n"
                        + "  acc\n"
                        + ")\n"
                        + "println(sumTo(Lim(1), 2, 2))\n");
        Path jar = dir.resolve("app-o2.jar");
        Babblec.compile(
                dir.resolve("main.ba"), dir, jar, new javax.script.SimpleScriptContext(), 2);
        Assertions.assertEquals("10", runJar(jar));
    }

    @Test
    public void testO2TypedCallPrimitiveReturnNoBoxUnbox() throws Exception {
        String code =
                ""
                        + "def dA = fn (x: double): double -> ( x * 0.5 + 1.0 )\n"
                        + "def dB = fn (x: double): double -> ( x * 0.25 + 2.0 )\n"
                        + "def iA = fn (x: int): int -> ( x + 3 )\n"
                        + "def iB = fn (x: int): int -> ( x + 5 )\n"
                        + "def bA = fn (x: double): bool -> ( x > 1.0 )\n"
                        + "def bB = fn (x: double): bool -> ( x < 10.0 )\n"
                        + "def run = fn (flag: bool, x: double, k: int): double -> (\n"
                        + "  def fd: fn (double): double = if flag then (dA) else (dB)\n"
                        + "  def fi: fn (int): int = if flag then (iA) else (iB)\n"
                        + "  def fb: fn (double): bool = if flag then (bA) else (bB)\n"
                        + "  def d = fd(x)\n"
                        + "  def n = fi(k)\n"
                        + "  if fb(d) then ( d + n ) else ( d - n )\n"
                        + ")\n"
                        + "run(true, 4.0, 2)\n";
        BabbleScriptEngine engine = newEngine();
        engine.put(BabbleScriptEngine.MODE, "compile");
        engine.put(BabbleCompiler.OPT_LEVEL, 2);
        CompiledBabbleScript cs = (CompiledBabbleScript) engine.compile(code);
        Assertions.assertEquals(8.0, ((Number) cs.eval()).doubleValue(), 1e-9);

        ClassModel cm = ClassFile.of().parse(cs.getClassBytes());
        MethodModel mm =
                cm.methods().stream()
                        .filter(m -> m.methodName().stringValue().endsWith("$run"))
                        .findFirst()
                        .orElseThrow(() -> new AssertionError("Missing $run method"));
        List<String> calls = new ArrayList<>();
        int typedCalls = 0;
        for (CodeElement elem : mm.code().orElseThrow()) {
            if (elem instanceof InvokeInstruction mi) {
                calls.add(mi.owner().asInternalName() + "." + mi.name().stringValue());
            } else if (elem instanceof InvokeDynamicInstruction indy
                    && "typedCall".equals(indy.name().stringValue())) {
                typedCalls++;
            }
        }
        Assertions.assertEquals(3, typedCalls, "Expected 3 typedCall sites in $run");
        Assertions.assertTrue(
                calls.stream()
                        .noneMatch(c ->
                                c.equals("java/lang/Double.valueOf")
                                        || c.equals("java/lang/Integer.valueOf")
                                        || c.equals("java/lang/Boolean.valueOf")
                                        || c.startsWith(
                                                "org/babblelang/runtime/jvm/JavaTypes.unbox")),
                "Expected zero box/unbox round-trips for primitive typedCall returns at -O2, got: "
                        + calls);
    }

    @Test
    public void testO2CompactMirBytecodeConstantsAndDiscardPop() throws Exception {
        String code =
                ""
                        + "def sink = fn io (x: int): int -> ( x + 1 )\n"
                        + "def kernel = fn io (x: double, n: int): double -> (\n"
                        + "  sink(n)\n"
                        + "  if x <= 0.0 then ( return 0.0 )\n"
                        + "  var g = if x > 1.0 then ( x * 0.5 ) else ( 1.0 )\n"
                        + "  var i = 0\n"
                        + "  while i < n do (\n"
                        + "    g = 0.5 * (g + x / g)\n"
                        + "    i += 1\n"
                        + "  )\n"
                        + "  g\n"
                        + ")\n"
                        + "kernel(9.0, 6)\n";
        BabbleScriptEngine o1Engine = newEngine();
        o1Engine.put(BabbleScriptEngine.MODE, "compile");
        o1Engine.put(BabbleCompiler.OPT_LEVEL, 1);
        CompiledBabbleScript cs1 = (CompiledBabbleScript) o1Engine.compile(code);

        BabbleScriptEngine o2Engine = newEngine();
        o2Engine.put(BabbleScriptEngine.MODE, "compile");
        o2Engine.put(BabbleCompiler.OPT_LEVEL, 2);
        CompiledBabbleScript cs2 = (CompiledBabbleScript) o2Engine.compile(code);

        Assertions.assertEquals(
                ((Number) cs1.eval()).doubleValue(), ((Number) cs2.eval()).doubleValue(), 1e-12);

        ClassModel cm1 = ClassFile.of().parse(cs1.getClassBytes());
        MethodModel mm1 =
                cm1.methods().stream()
                        .filter(m -> m.methodName().stringValue().equals("kernel"))
                        .findFirst()
                        .orElseThrow();

        ClassModel cm2 = ClassFile.of().parse(cs2.getClassBytes());
        MethodModel mm2 =
                cm2.methods().stream()
                        .filter(m -> m.methodName().stringValue().equals("kernel"))
                        .findFirst()
                        .orElseThrow();

        boolean sawDconst0 = false;
        boolean sawDconst1 = false;
        boolean sawPop = false;
        int realInsns1 = 0;
        int realInsns2 = 0;
        for (CodeElement elem : mm1.code().orElseThrow()) {
            if (elem instanceof Instruction) realInsns1++;
        }
        for (CodeElement elem : mm2.code().orElseThrow()) {
            if (elem instanceof Instruction insn) {
                realInsns2++;
                Opcode op = insn.opcode();
                if (op == Opcode.DCONST_0) sawDconst0 = true;
                if (op == Opcode.DCONST_1) sawDconst1 = true;
                if (op == Opcode.POP) sawPop = true;
                if (insn instanceof ConstantInstruction.LoadConstantInstruction ldc
                        && ldc.constantValue() instanceof Double d) {
                    Assertions.assertFalse(
                            Double.doubleToRawLongBits(d) == 0L || d == 1.0d,
                            "Expected DCONST_0/DCONST_1 instead of LDC for " + d);
                }
            }
        }
        Assertions.assertTrue(
                sawDconst0 && sawDconst1, "Expected DCONST_0 and DCONST_1 in -O2 kernel");
        Assertions.assertTrue(sawPop, "Expected POP for discarded sink(n) result in -O2 kernel");
        Assertions.assertTrue(
                realInsns2 <= realInsns1,
                "Expected -O2 instruction count (" + realInsns2 + ") <= -O1 (" + realInsns1 + ")");
    }

    @Test
    public void testO2BoxUnboxConvertCancellation() throws Exception {
        String code =
                ""
                        + "def unboxBox = fn (x: int): int -> (\n"
                        + "  def a: any = x\n"
                        + "  (a as int) + 1\n"
                        + ")\n"
                        + "def boxUnbox = fn (x: int?): any? -> (\n"
                        + "  if x != null then (\n"
                        + "    def y: int = x\n"
                        + "    y\n"
                        + "  ) else ( null )\n"
                        + ")\n"
                        + "unboxBox(41) + (boxUnbox(5) as int)\n";
        BabbleScriptEngine engine = newEngine();
        engine.put(BabbleScriptEngine.MODE, "compile");
        engine.put(BabbleCompiler.OPT_LEVEL, 2);
        CompiledBabbleScript cs = (CompiledBabbleScript) engine.compile(code);
        Assertions.assertEquals(47, ((Number) cs.eval()).intValue());

        ClassModel cm = ClassFile.of().parse(cs.getClassBytes());

        String unboxBoxMethod =
                cm.methods().stream()
                        .map(m -> m.methodName().stringValue())
                        .filter(n -> n.equals("unboxBox"))
                        .findFirst()
                        .orElseThrow();
        List<String> unboxBoxCalls = methodCalls(cm, unboxBoxMethod);
        Assertions.assertTrue(
                unboxBoxCalls.stream()
                        .noneMatch(c ->
                                c.equals("java/lang/Integer.valueOf")
                                        || c.equals("org/babblelang/runtime/jvm/JavaTypes.unboxInt")
                                        || c.equals("org/babblelang/runtime/jvm/Types.check")),
                "Expected unbox(box(a)) + CheckCast eliminated at -O2, got: " + unboxBoxCalls);

        String boxUnboxMethod =
                cm.methods().stream()
                        .map(m -> m.methodName().stringValue())
                        .filter(n -> n.equals("boxUnbox"))
                        .findFirst()
                        .orElseThrow();
        List<String> boxUnboxCalls = methodCalls(cm, boxUnboxMethod);
        Assertions.assertTrue(
                boxUnboxCalls.stream()
                        .noneMatch(c ->
                                c.equals("java/lang/Integer.valueOf")
                                        || c.equals(
                                                "org/babblelang/runtime/jvm/JavaTypes.unboxInt")),
                "Expected box(unbox(narrow(a))) eliminated at -O2, got: " + boxUnboxCalls);
    }

    @Test
    public void testBip031RangesAndFlooredDivisionBytecode() throws Exception {
        String code =
                ""
                        + "def sumCounted = fn (n: int): int -> (\n"
                        + "  var s = 0\n"
                        + "  for i in 0..<n do ( s += i )\n"
                        + "  s\n"
                        + ")\n"
                        + "def sumSteppedRev = fn (n: int): int -> (\n"
                        + "  var s = 0\n"
                        + "  for i in (3..<n).step(5).reversed() do ( s += i )\n"
                        + "  s\n"
                        + ")\n"
                        + "def inBounds = fn (x: int): bool -> ( (3..<100).step(5).contains(x) )\n"
                        + "def pow2Ops = fn (x: int, y: long): long -> (\n"
                        + "  (x % 8) + (x // 8) + (y % 16L) + (y // 16L)\n"
                        + ")\n"
                        + "def nonNegOps = fn (n: int, arr: array of int): int -> (\n"
                        + "  var s = (arr.size() % 3) + (arr.size() // 3)\n"
                        + "  for i in 0..<n do ( s += (i % 3) + (i // 3) )\n"
                        + "  s\n"
                        + ")\n"
                        + "def deadAfterDivZero = fn (x: int): int -> (\n"
                        + "  def d = 0\n"
                        + "  def q = x // d\n"
                        + "  q + 999\n"
                        + ")\n"
                        + "def a = array of int(7)\n"
                        + "sumCounted(10) + sumSteppedRev(20) + (if inBounds(18) and not inBounds(19) then (1) else (0)) + int(pow2Ops(-7, -17L)) + nonNegOps(6, a)\n";

        int expected = ((Number) evalInMode(code, "interpret", 0)).intValue();
        for (int opt : new int[] {1, 2}) {
            BabbleScriptEngine engine = newEngine();
            engine.put(BabbleScriptEngine.MODE, "compile");
            engine.put(BabbleCompiler.OPT_LEVEL, opt);
            CompiledBabbleScript cs = (CompiledBabbleScript) engine.compile(code);
            Assertions.assertEquals(
                    expected, ((Number) cs.eval()).intValue(), "Mismatch at -O" + opt);

            ClassModel cm = ClassFile.of().parse(cs.getClassBytes());

            String sumCountedM = findMethod(cm, "$sumCounted");
            List<String> sumCountedCalls = methodCalls(cm, sumCountedM);
            Assertions.assertTrue(
                    sumCountedCalls.stream()
                            .noneMatch(c -> c.contains("Range") || c.contains("Iterator")),
                    "-O"
                            + opt
                            + " sumCounted must allocate zero Range/Iterator, got: "
                            + sumCountedCalls);

            String sumSteppedM = findMethod(cm, "$sumSteppedRev");
            List<String> sumSteppedCalls = methodCalls(cm, sumSteppedM);
            Assertions.assertTrue(
                    sumSteppedCalls.stream()
                            .noneMatch(c ->
                                    c.contains("IntRange")
                                            || c.contains("Ranges.of")
                                            || c.contains("Iterator")),
                    "-O"
                            + opt
                            + " sumSteppedRev must allocate zero Range/Iterator, got: "
                            + sumSteppedCalls);

            String inBoundsM = findMethod(cm, "$inBounds");
            List<String> inBoundsCalls = methodCalls(cm, inBoundsM);
            Assertions.assertTrue(
                    inBoundsCalls.stream().noneMatch(c -> c.contains("Range")),
                    "-O"
                            + opt
                            + " inBounds must deforest Range.contains completely, got: "
                            + inBoundsCalls);

            String pow2M = findMethod(cm, "$pow2Ops");
            List<String> pow2Calls = methodCalls(cm, pow2M);
            Assertions.assertTrue(
                    pow2Calls.stream().noneMatch(c -> c.startsWith("java/lang/Math.floor")),
                    "-O" + opt + " pow2Ops must not call Math.floor*, got: " + pow2Calls);
            List<Opcode> pow2Ops = methodOpcodes(cm, pow2M);
            Assertions.assertTrue(
                    pow2Ops.contains(Opcode.IAND)
                            && pow2Ops.contains(Opcode.ISHR)
                            && pow2Ops.contains(Opcode.LAND)
                            && pow2Ops.contains(Opcode.LSHR),
                    "-O" + opt + " pow2Ops must emit IAND/ISHR/LAND/LSHR");

            String nonNegM = findMethod(cm, "$nonNegOps");
            List<String> nonNegCalls = methodCalls(cm, nonNegM);
            Assertions.assertTrue(
                    nonNegCalls.stream().noneMatch(c -> c.startsWith("java/lang/Math.floor")),
                    "-O"
                            + opt
                            + " nonNegOps must emit bare IREM/IDIV without Math.floor*, got: "
                            + nonNegCalls);
            List<Opcode> nonNegOps = methodOpcodes(cm, nonNegM);
            Assertions.assertTrue(
                    nonNegOps.contains(Opcode.IREM) && nonNegOps.contains(Opcode.IDIV),
                    "-O" + opt + " nonNegOps must emit IREM and IDIV");

            String deadM = findMethod(cm, "$deadAfterDivZero");
            List<String> deadCalls = methodCalls(cm, deadM);
            Assertions.assertTrue(
                    deadCalls.stream().noneMatch(c -> c.startsWith("java/lang/Math.floor")),
                    "-O"
                            + opt
                            + " deadAfterDivZero must fold zero divisor to throw, got: "
                            + deadCalls);
            Assertions.assertTrue(
                    methodOpcodes(cm, deadM).contains(Opcode.ATHROW),
                    "-O" + opt + " deadAfterDivZero must emit ATHROW");
            MethodModel deadNode =
                    cm.methods().stream()
                            .filter(m -> m.methodName().stringValue().equals(deadM))
                            .findFirst()
                            .orElseThrow();
            for (CodeElement elem : deadNode.code().orElseThrow()) {
                if (elem instanceof ConstantInstruction.ArgumentConstantInstruction aci) {
                    Assertions.assertNotEquals(
                            999,
                            aci.constantValue(),
                            "-O" + opt + " dead code +999 must be pruned");
                }
            }
        }
    }

    @Test
    public void testBip038MatchBytecodeLoweringAndSroa() throws Exception {
        String code =
                ""
                        + "def Circle = record (r: int)\n"
                        + "def Rect = record (w: int, h: int)\n"
                        + "def dense = fn (n: int): int -> (\n"
                        + "  match n\n"
                        + "  case 0 then (10)\n"
                        + "  case 1 then (20)\n"
                        + "  case 2 then (30)\n"
                        + "  case 3 then (40)\n"
                        + "  else (0)\n"
                        + ")\n"
                        + "def sparse = fn (n: int): int -> (\n"
                        + "  match n\n"
                        + "  case 100 then (1)\n"
                        + "  case 2000 then (2)\n"
                        + "  case 30000 then (3)\n"
                        + "  else (0)\n"
                        + ")\n"
                        + "def byName = fn (s: string): int -> (\n"
                        + "  match s\n"
                        + "  case \"alpha\" then (1)\n"
                        + "  case \"beta\" then (2)\n"
                        + "  case \"gamma\" then (3)\n"
                        + "  else (0)\n"
                        + ")\n"
                        + "def AM = java.nio.file.AccessMode\n"
                        + "def byEnum = fn (m: java.nio.file.AccessMode): int -> (\n"
                        + "  match m\n"
                        + "  case AM.READ then (1)\n"
                        + "  case AM.WRITE then (2)\n"
                        + "  case AM.EXECUTE then (4)\n"
                        + ")\n"
                        + "def area = fn (s: Circle | Rect): int -> (\n"
                        + "  match s\n"
                        + "  case is Circle(def r) then (r * r * 3)\n"
                        + "  case is Rect(def w, def h) then (w * h)\n"
                        + ")\n"
                        + "def circleArea = fn (r: int): int -> ( area(Circle(r)) )\n"
                        + "dense(2) + sparse(2000) + byName(\"gamma\") + byEnum(AM.EXECUTE) + circleArea(4)\n";

        int expected = ((Number) evalInMode(code, "interpret", 0)).intValue();
        Assertions.assertEquals(87, expected);

        for (int opt : new int[] {1, 2}) {
            BabbleScriptEngine engine = newEngine();
            engine.put(BabbleScriptEngine.MODE, "compile");
            engine.put(BabbleCompiler.OPT_LEVEL, opt);
            CompiledBabbleScript cs = (CompiledBabbleScript) engine.compile(code);
            Assertions.assertEquals(
                    expected, ((Number) cs.eval()).intValue(), "Mismatch at -O" + opt);

            ClassModel cm = ClassFile.of().parse(cs.getClassBytes());

            String denseM = findMethod(cm, "$dense");
            Assertions.assertTrue(
                    methodOpcodes(cm, denseM).contains(Opcode.TABLESWITCH),
                    "-O" + opt + " dense match must emit TABLESWITCH");

            String sparseM = findMethod(cm, "$sparse");
            Assertions.assertTrue(
                    methodOpcodes(cm, sparseM).contains(Opcode.LOOKUPSWITCH),
                    "-O" + opt + " sparse match must emit LOOKUPSWITCH");

            String byNameM = findMethod(cm, "$byName");
            Assertions.assertTrue(
                    methodOpcodes(cm, byNameM).contains(Opcode.LOOKUPSWITCH),
                    "-O" + opt + " string match must emit hashCode LOOKUPSWITCH");
            Assertions.assertTrue(
                    methodCalls(cm, byNameM).contains("java/lang/String.hashCode"),
                    "-O" + opt + " string match must call String.hashCode");

            String byEnumM = findMethod(cm, "$byEnum");
            Assertions.assertTrue(
                    methodOpcodes(cm, byEnumM).contains(Opcode.TABLESWITCH),
                    "-O" + opt + " Java enum match must emit TABLESWITCH");
            Assertions.assertTrue(
                    methodCalls(cm, byEnumM).contains("java/nio/file/AccessMode.ordinal")
                            || methodCalls(cm, byEnumM).contains("java/lang/Enum.ordinal"),
                    "-O" + opt + " Java enum match must dispatch on ordinal()");

            String circleAreaM = findMethod(cm, "$circleArea");
            List<Opcode> caOps = methodOpcodes(cm, circleAreaM);
            Assertions.assertFalse(
                    caOps.contains(Opcode.NEW),
                    "-O" + opt + " circleArea must eliminate Circle record allocation via SROA");
            Assertions.assertFalse(
                    caOps.contains(Opcode.INSTANCEOF),
                    "-O" + opt + " circleArea must eliminate INSTANCEOF dispatch via SROA");
        }
    }

    @Test
    public void testO2PipelineFusionZeroListAllocation() throws Exception {
        String code =
                ""
                        + "def encode = fn axiom pure nothrow monotone injective (x: int): double -> (\n"
                        + "  def r = x * 10.0 + 5.0\n"
                        + "  return r\n"
                        + "  r\n"
                        + ")\n"
                        + "def run = fn (): double -> (\n"
                        + "  def scores = list of double ()\n"
                        + "  for x in 0..1000000 do ( scores.add(encode(x)) )\n"
                        + "  var total = 0.0\n"
                        + "  for s in scores do (\n"
                        + "    if s <= encode(50) then ( total += s )\n"
                        + "  )\n"
                        + "  total\n"
                        + ")\n"
                        + "run()\n";

        BabbleScriptEngine engine = newEngine();
        engine.put(BabbleScriptEngine.MODE, "compile");
        engine.put(BabbleCompiler.OPT_LEVEL, 2);
        CompiledBabbleScript cs = (CompiledBabbleScript) engine.compile(code);
        Assertions.assertEquals(13005.0, ((Number) cs.eval()).doubleValue(), 1e-9);

        ClassModel cm = ClassFile.of().parse(cs.getClassBytes());
        String runMethod = findMethod(cm, "$run");
        List<String> calls = methodCalls(cm, runMethod);
        Assertions.assertTrue(
                calls.stream()
                        .noneMatch(c ->
                                c.contains("CoreCollections.list")
                                        || c.contains("ArrayList")
                                        || c.contains("Iterator")),
                "Expected -O2 PipelineRewritePass to eliminate all list/iterator allocations in run, got: "
                        + calls);
        Assertions.assertFalse(
                methodOpcodes(cm, runMethod).contains(Opcode.NEW),
                "Expected zero NEW allocations in fused -O2 pipeline");
    }

    private static String findMethod(ClassModel cm, String suffix) {
        String plain = suffix.startsWith("$") ? suffix.substring(1) : suffix;
        return cm.methods().stream()
                .filter(m -> {
                    String name = m.methodName().stringValue();
                    return name.endsWith(suffix)
                            || (name.equals(plain)
                                    && !m.methodType().stringValue().contains("ScriptRuntime"));
                })
                .map(m -> m.methodName().stringValue())
                .findFirst()
                .orElseThrow(() ->
                        new AssertionError(
                                "Missing method matching "
                                        + suffix
                                        + " in "
                                        + cm.methods().stream()
                                                .map(m -> m.methodName().stringValue())
                                                .toList()));
    }

    private static List<Opcode> methodOpcodes(ClassModel cm, String methodName) {
        MethodModel mm =
                cm.methods().stream()
                        .filter(m -> m.methodName().stringValue().equals(methodName))
                        .findFirst()
                        .orElseThrow();
        List<Opcode> ops = new ArrayList<>();
        mm.code()
                .ifPresent(code -> {
                    for (CodeElement elem : code) {
                        if (elem instanceof Instruction insn) {
                            ops.add(insn.opcode());
                        }
                    }
                });
        return ops;
    }

    private static List<String> methodCalls(ClassModel cm, String methodName) {
        MethodModel mm =
                cm.methods().stream()
                        .filter(m -> m.methodName().stringValue().equals(methodName))
                        .findFirst()
                        .orElseThrow(() ->
                                new AssertionError(
                                        "Missing method "
                                                + methodName
                                                + " in "
                                                + cm.methods().stream()
                                                        .map(m -> m.methodName().stringValue())
                                                        .toList()));
        List<String> calls = new ArrayList<>();
        mm.code()
                .ifPresent(code -> {
                    for (CodeElement elem : code) {
                        if (elem instanceof InvokeInstruction mi) {
                            calls.add(mi.owner().asInternalName() + "." + mi.name().stringValue());
                        }
                    }
                });
        return calls;
    }

    // ------------------------------------------------------------------ Helpers

    private static String runJar(Path jar) throws Exception {
        String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        // Standard error stays apart from the output: a JVM reports JAVA_TOOL_OPTIONS /
        // _JAVA_OPTIONS
        // there ("Picked up ..."), which must not end up in the program's output.
        ProcessBuilder builder = new ProcessBuilder(javaBin, "-jar", jar.toString());
        builder.environment().remove("JAVA_TOOL_OPTIONS");
        Process p = builder.start();
        String output =
                new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        String error = new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        int exit = p.waitFor();
        Assertions.assertEquals(0, exit, "Jar exited with " + exit + ":\n" + output + "\n" + error);
        return output;
    }

    private static List<String> findCallsInMethod(Path jar, String methodName) throws Exception {
        List<String> calls = new ArrayList<>();
        try (JarFile jf = new JarFile(jar.toFile())) {
            var entries = jf.entries();
            while (entries.hasMoreElements()) {
                JarEntry e = entries.nextElement();
                if (!e.getName().endsWith(".class")
                        || (!e.getName().startsWith("babble/")
                                && !e.getName().startsWith("org/babblelang/generated/"))) {
                    continue;
                }
                calls.addAll(
                        findCallsInClassBytes(jf.getInputStream(e).readAllBytes(), methodName));
            }
        }
        return calls;
    }

    private static List<String> findCallsInClassBytes(byte[] bytes, String methodName) {
        List<String> calls = new ArrayList<>();
        ClassModel cm = ClassFile.of().parse(bytes);
        for (MethodModel mm : cm.methods()) {
            if (mm.methodName().stringValue().equals(methodName)) {
                mm.code()
                        .ifPresent(code -> {
                            for (CodeElement elem : code) {
                                if (elem instanceof InvokeInstruction mi) {
                                    calls.add(
                                            mi.owner().asInternalName()
                                                    + "."
                                                    + mi.name().stringValue());
                                }
                            }
                        });
            }
        }
        return calls;
    }

    @Test
    public void testTrustedRuntimePackageChainBeforeModuleConstDefFoldsInBytecode()
            throws Exception {
        String source =
                """
                def DT = import("org.babblelang.runtime.tensor").DType
                def KV_PAGE_SIZE: int = 64
                def compute = fn (n: int): int -> ( n * KV_PAGE_SIZE )
                def dtPresent = fn io (): bool -> ( DT.FLOAT.byteWidth() > 0 )
                if dtPresent() then ( compute(3) ) else ( 0 )
                """;
        Assertions.assertEquals(192, assertThreeWayEqual(source));
        for (int opt : new int[] {1, 2}) {
            BabbleScriptEngine engine = newEngine();
            engine.put(BabbleScriptEngine.MODE, "compile");
            engine.put(BabbleCompiler.OPT_LEVEL, opt);
            CompiledBabbleScript cbs = (CompiledBabbleScript) engine.compile(source);
            byte[] scriptBytes =
                    cbs.getClasses().get(cbs.getScriptClass().getName().replace('.', '/'));
            if (scriptBytes == null) {
                scriptBytes = cbs.getClasses().get(cbs.getScriptClass().getName());
            }
            ClassModel cm = ClassFile.of().parse(scriptBytes);
            MethodModel computeMethod =
                    cm.methods().stream()
                            .filter(m -> m.methodName().stringValue().equals("compute"))
                            .findFirst()
                            .orElseThrow();
            boolean hasIndyNameLookup = false;
            boolean hasBipush64 = false;
            for (CodeElement elem : computeMethod.code().orElseThrow()) {
                if (elem instanceof InvokeDynamicInstruction) {
                    hasIndyNameLookup = true;
                } else if (elem instanceof ConstantInstruction.ArgumentConstantInstruction aci
                        && aci.constantValue() == 64) {
                    hasBipush64 = true;
                }
            }
            Assertions.assertFalse(
                    hasIndyNameLookup,
                    "Expected KV_PAGE_SIZE to fold without Namespace indy at -O" + opt);
            Assertions.assertTrue(hasBipush64, "Expected bipush 64 in compute() at -O" + opt);
        }
    }
}
