package org.babblelang.tests;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import javax.script.ScriptContext;
import javax.script.SimpleScriptContext;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.MapModuleSource;
import org.jacoco.core.analysis.Analyzer;
import org.jacoco.core.analysis.CoverageBuilder;
import org.jacoco.core.analysis.IClassCoverage;
import org.jacoco.core.analysis.ICounter;
import org.jacoco.core.analysis.ILine;
import org.jacoco.core.analysis.IMethodCoverage;
import org.jacoco.core.analysis.ISourceFileCoverage;
import org.jacoco.core.tools.ExecFileLoader;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * End-to-end verification that stock JaCoCo ({@code -javaagent:org.jacoco.agent-*-runtime.jar} with
 * NO {@code inclnolocationclasses=true}, NO {@code ACC_SYNTHETIC}-stripping transformer, and NO
 * custom filters) measures compiled Babble ({@code .ba}) lines, branches, methods, and {@code
 * SourceFile} attribution accurately against source control flow.
 */
public class JacocoCoverageAccuracyTestCase {
    @TempDir static Path tempDir;

    private static CoverageBuilder coverage;
    private static Map<String, ISourceFileCoverage> sourceFiles;
    private static Map<String, List<IClassCoverage>> classesBySource;

    /**
     * Child-JVM driver invoked under the stock JaCoCo runtime agent. Runs every {@code .ba} module
     * scenario at {@code -O0} with {@code babble.dumpClasses} so stock JaCoCo {@link Analyzer} can
     * inspect the unmodified bytecode and execution probes.
     */
    public static final class AgentDriver {
        public static void main(String[] args) throws Exception {
            MapModuleSource modules = new MapModuleSource();
            modules.put("pkg/sub/control_flow.ba", CONTROL_FLOW_BA);
            modules.put("pkg/sub/loops_and_match.ba", LOOPS_AND_MATCH_BA);
            modules.put("pkg/sub/try_and_return.ba", TRY_AND_RETURN_BA);
            modules.put("pkg/sub/types_and_params.ba", TYPES_AND_PARAMS_BA);

            BabbleScriptEngine engine =
                    (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
            ScriptContext ctx = new SimpleScriptContext();
            engine.setContext(ctx);
            engine.put(BabbleScriptEngine.MODULE_SOURCE, modules);

            engine.eval(
                    """
                    def cf = import("pkg/sub/control_flow.ba")
                    cf.isDigit('5')
                    cf.isDigit('a')
                    cf.greet("hello", "world")
                    cf.manyParams("a", "b", "c", "d", "e", "f", "g", "h", "i")
                    cf.classifyOnlyPositive(10)
                    cf.classifyAll(-1)
                    cf.classifyAll(0)
                    cf.classifyAll(1)
                    cf.onlyFalseIfNoElse(false)
                    cf.shortCircuitAnd(false, true)
                    cf.shortCircuitOr(true, false)
                    cf.safeLen(null)
                    cf.bothReturn(1)

                    def lm = import("pkg/sub/loops_and_match.ba")
                    lm.whileZero(0)
                    lm.whileBreakContinue(5)
                    lm.forRangeZero(0)
                    lm.forArraySum(list(1, 2, 3))
                    lm.forPrimArrayZero(array of int (0))
                    lm.matchConstOnlyFirst(1)
                    lm.matchGeneralOnlyFirst(1)

                    def tr = import("pkg/sub/try_and_return.ba")
                    tr.tryNoThrow(10)
                    tr.tryThrows()
                    try (tr.tryBothThrow()) catch e then (null)
                    tr.earlyReturn(1)

                    def tp = import("pkg/sub/types_and_params.ba")
                    def p = tp.Point(3, 4)
                    def c = tp.Counter(5)
                    c.add(2)
                    c.greet()
                    def d = tp.Delegating()
                    tp.withDefault(5)
                    tp.withDefaultBoth(5)
                    tp.withDefaultBoth(5, 2)
                    tp.withRefDefault("hi")
                    def v = tp.Vec2(3, 4)
                    assert(v.norm2() == 25)
                    def s = tp.Scaled(5)
                    assert(s.scale() == 10)
                    def dr = tp.Derived(3)
                    assert(dr.total() == 10)
                    """);
        }
    }

    // Line numbers in each .ba module are 1-based and referenced directly by assertions below.
    private static final String CONTROL_FLOW_BA =
            String.join(
                    "\n",
                    "export def isDigit = fn (c: char): bool -> (", // 1
                    "    c >= '0' and c <= '9'", // 2
                    ")", // 3
                    "export def greet = fn (a: string, b: string): string -> (", // 4
                    "    a + \" \" + b", // 5
                    ")", // 6
                    "export def manyParams = fn (a: string, b: string, c: string, d: string, e: string, f: string, g: string, h: string, i: string): string -> (", // 7
                    "    a + i", // 8
                    ")", // 9
                    "export def classifyOnlyPositive = fn (x: int): int -> (", // 10
                    "    if x > 0 then (", // 11
                    "        1", // 12
                    "    ) else if x < 0 then (", // 13
                    "        -1", // 14
                    "    ) else (", // 15
                    "        0", // 16
                    "    )", // 17
                    ")", // 18
                    "export def classifyAll = fn (x: int): int -> (", // 19
                    "    if x > 0 then (", // 20
                    "        1", // 21
                    "    ) else if x < 0 then (", // 22
                    "        -1", // 23
                    "    ) else (", // 24
                    "        0", // 25
                    "    )", // 26
                    ")", // 27
                    "export def onlyFalseIfNoElse = fn (cond: bool): int? -> (", // 28
                    "    if cond then (", // 29
                    "        42", // 30
                    "    )", // 31
                    ")", // 32
                    "export def shortCircuitAnd = fn (a: bool, b: bool): bool -> (", // 33
                    "    a and", // 34
                    "    b", // 35
                    ")", // 36
                    "export def shortCircuitOr = fn (a: bool, b: bool): bool -> (", // 37
                    "    a or", // 38
                    "    b", // 39
                    ")", // 40
                    "export def safeLen = fn (s: string?): int? -> (", // 41
                    "    s?.length()", // 42
                    ")", // 43
                    "export def bothReturn = fn (x: int): int -> (", // 44
                    "    if x > 0 then (", // 45
                    "        return 1", // 46
                    "    ) else (", // 47
                    "        return -1", // 48
                    "    )", // 49
                    ")"); // 50

    private static final String LOOPS_AND_MATCH_BA =
            String.join(
                    "\n",
                    "export def whileZero = fn (n: int): int -> (", // 1
                    "    var acc = 0", // 2
                    "    while acc < n then (", // 3
                    "        acc += 1", // 4
                    "    )", // 5
                    "    acc", // 6
                    ")", // 7
                    "export def whileBreakContinue = fn (n: int): int -> (", // 8
                    "    var i = 0", // 9
                    "    var acc = 0", // 10
                    "    while i < n then (", // 11
                    "        i += 1", // 12
                    "        if i == 2 then (", // 13
                    "            continue", // 14
                    "        )", // 15
                    "        if i == 4 then (", // 16
                    "            break", // 17
                    "        )", // 18
                    "        acc += i", // 19
                    "    )", // 20
                    "    acc", // 21
                    ")", // 22
                    "export def forRangeZero = fn (n: int): int -> (", // 23
                    "    var acc = 0", // 24
                    "    for i in 0..<n then (", // 25
                    "        acc += i", // 26
                    "    )", // 27
                    "    acc", // 28
                    ")", // 29
                    "export def forArraySum = fn (xs: list of int): int -> (", // 30
                    "    var acc = 0", // 31
                    "    for x in xs then (", // 32
                    "        acc += x", // 33
                    "    )", // 34
                    "    acc", // 35
                    ")", // 36
                    "export def forPrimArrayZero = fn (xs: array of int): int -> (", // 37
                    "    var acc = 0", // 38
                    "    for x in xs then (", // 39
                    "        acc += x", // 40
                    "    )", // 41
                    "    acc", // 42
                    ")", // 43
                    "export def matchConstOnlyFirst = fn (x: int): int -> (", // 44
                    "    match x", // 45
                    "        case 1 then (10)", // 46
                    "        case 2 then (20)", // 47
                    "        case 3 then (30)", // 48
                    "        else (99)", // 49
                    ")", // 50
                    "export def matchGeneralOnlyFirst = fn (x: int): int -> (", // 51
                    "    match x", // 52
                    "        case < 5 then (", // 53
                    "            10", // 54
                    "        )", // 55
                    "        case < 10 then (", // 56
                    "            20", // 57
                    "        )", // 58
                    "        else (", // 59
                    "            99", // 60
                    "        )", // 61
                    ")"); // 62

    private static final String TRY_AND_RETURN_BA =
            String.join(
                    "\n",
                    "def Boom = class (def msg: string) ()", // 1
                    "export def tryNoThrow = fn (x: int): int -> (", // 2
                    "    var fin = 0", // 3
                    "    def r = try (", // 4
                    "        if x < 0 then (throw Boom(\"neg\")) else (x + 1)", // 5
                    "    ) catch e then (", // 6
                    "        -1", // 7
                    "    ) finally (", // 8
                    "        fin = 1", // 9
                    "    )", // 10
                    "    r + fin", // 11
                    ")", // 12
                    "export def tryThrows = fn (): int -> (", // 13
                    "    try (", // 14
                    "        throw Boom(\"boom\")", // 15
                    "    ) catch e then (", // 16
                    "        7", // 17
                    "    )", // 18
                    ")", // 19
                    "export def earlyReturn = fn (x: int): int -> (", // 20
                    "    if x > 0 then (", // 21
                    "        return 100", // 22
                    "    )", // 23
                    "    200", // 24
                    ")", // 25
                    "export def tryBothThrow = fn (): int -> (", // 26
                    "    try (", // 27
                    "        throw Boom(\"a\")", // 28
                    "    ) catch e then (", // 29
                    "        throw Boom(\"b\")", // 30
                    "    )", // 31
                    ")"); // 32

    private static final String TYPES_AND_PARAMS_BA =
            String.join(
                    "\n",
                    "export def Greeter = interface (", // 1
                    "    def greet = fn (): string -> (", // 2
                    "        \"hi\"", // 3
                    "    )", // 4
                    ")", // 5
                    "export def Point = record (x: int, y: int) ()", // 6
                    "export def Counter = class (var v: int) implements Greeter (", // 7
                    "    def add = fn mut (d: int): int -> (", // 8
                    "        this.v += d", // 9
                    "        this.v", // 10
                    "    )", // 11
                    ")", // 12
                    "export def withDefault = fn (x: int, y: int = 10): int -> (", // 13
                    "    x + y", // 14
                    ")", // 15
                    "export def withDefaultBoth = fn (x: int, y: int = 10): int -> (", // 16
                    "    x + y", // 17
                    ")", // 18
                    "export def withRefDefault = fn (a: string, b: string = \"!\"): string -> (", // 19
                    "    a + b", // 20
                    ")", // 21
                    "export def Delegating = class (def v: int) (", // 22
                    "    init () -> (this(42))", // 23
                    ")", // 24
                    "export def Vec2 = record (x: int, y: int) (", // 25
                    "    def norm2 = fn (): int -> (", // 26
                    "        this.x * this.x + this.y * this.y", // 27
                    "    )", // 28
                    "    def unused = fn (): int -> (", // 29
                    "        this.x - this.y", // 30
                    "    )", // 31
                    ")", // 32
                    "export def Scaled = record (x: int, factor: int = 2) (", // 33
                    "    def scale = fn (): int -> (", // 34
                    "        this.x * this.factor", // 35
                    "    )", // 36
                    ")", // 37
                    "export def Derived = record (x: int, y: int) (", // 38
                    "    def doubled: int = this.x * 2", // 39
                    "    init (n: int) -> (this(n, n + 1))", // 40
                    "    def total = fn (): int -> (", // 41
                    "        this.doubled + this.y", // 42
                    "    )", // 43
                    ")"); // 44

    @BeforeAll
    static void runUnderStockJacocoAgent() throws Exception {
        Path execFile = tempDir.resolve("stock.exec");
        Path classesDir = tempDir.resolve("classes");
        Files.createDirectories(classesDir);

        Path agentJar = locateJacocoRuntimeAgentJar();
        String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("java.class.path");

        // Plain stock JaCoCo agent: NO inclnolocationclasses=true, NO extra agents.
        String agentArg =
                "-javaagent:"
                        + agentJar
                        + "=includes=babble.*,destfile="
                        + execFile.toAbsolutePath();

        ProcessBuilder pb =
                new ProcessBuilder(
                        javaBin,
                        "-Xmx256m",
                        agentArg,
                        "-Dbabble.mode=compile",
                        "-Dbabble.opt=0",
                        "-Dbabble.verify=true",
                        "-Dbabble.dumpClasses=" + classesDir.toAbsolutePath(),
                        "-cp",
                        classpath,
                        AgentDriver.class.getName());
        pb.redirectErrorStream(true);
        Process proc = pb.start();
        String output = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int exit = proc.waitFor();
        Assertions.assertEquals(0, exit, "Stock JaCoCo child JVM failed:\n" + output);
        Assertions.assertTrue(Files.isRegularFile(execFile), "JaCoCo exec file was not written");

        ExecFileLoader loader = new ExecFileLoader();
        loader.load(execFile.toFile());
        Assertions.assertFalse(
                loader.getExecutionDataStore().getContents().isEmpty(),
                "Stock JaCoCo agent recorded 0 classes (check ScriptClassLoader CodeSource & ACC_SYNTHETIC)");

        coverage = new CoverageBuilder();
        Analyzer analyzer = new Analyzer(loader.getExecutionDataStore(), coverage);
        Path babbleDir = classesDir.resolve("babble");
        Assertions.assertTrue(Files.isDirectory(babbleDir), "No dumped babble/ classes");
        try (Stream<Path> walk = Files.walk(babbleDir)) {
            List<Path> classFiles =
                    walk.filter(p -> p.toString().endsWith(".class"))
                            .sorted(Comparator.comparing(Path::toString))
                            .toList();
            for (Path cf : classFiles) {
                analyzer.analyzeAll(cf.toFile());
            }
        }

        sourceFiles = new LinkedHashMap<>();
        for (ISourceFileCoverage sf : coverage.getSourceFiles()) {
            sourceFiles.put(sf.getName(), sf);
        }
        classesBySource = new TreeMap<>();
        for (IClassCoverage cc : coverage.getClasses()) {
            classesBySource.computeIfAbsent(cc.getSourceFileName(), k -> new ArrayList<>()).add(cc);
        }
    }

    private static Path locateJacocoRuntimeAgentJar() throws IOException {
        String cp = System.getProperty("java.class.path");
        for (String entry : cp.split(java.io.File.pathSeparator)) {
            if (entry.contains("org.jacoco.agent") && entry.endsWith(".jar")) {
                Path p = Path.of(entry);
                if (Files.isRegularFile(p)) {
                    return p;
                }
            }
        }
        throw new IOException("Could not locate org.jacoco.agent runtime jar on test classpath");
    }

    private static ISourceFileCoverage source(String fileName) {
        ISourceFileCoverage sf = sourceFiles.get(fileName);
        Assertions.assertNotNull(
                sf,
                "Missing SourceFileCoverage for "
                        + fileName
                        + "; available: "
                        + sourceFiles.keySet());
        return sf;
    }

    private static IMethodCoverage methodNamed(String sourceFile, String contains) {
        List<IClassCoverage> classes = classesBySource.getOrDefault(sourceFile, List.of());
        for (IClassCoverage cc : classes) {
            for (IMethodCoverage mc : cc.getMethods()) {
                if (mc.getName().contains(contains)) {
                    return mc;
                }
            }
        }
        Assertions.fail(
                "No method containing '"
                        + contains
                        + "' in "
                        + sourceFile
                        + "; classes="
                        + classes.stream().map(IClassCoverage::getName).toList());
        return null;
    }

    private static void assertLineStatus(ISourceFileCoverage sf, int line, int expectedStatus) {
        ILine l = sf.getLine(line);
        Assertions.assertEquals(
                expectedStatus,
                l.getStatus(),
                () ->
                        sf.getName()
                                + ":"
                                + line
                                + " expected status "
                                + statusName(expectedStatus)
                                + " but was "
                                + statusName(l.getStatus())
                                + " (ins "
                                + l.getInstructionCounter().getCoveredCount()
                                + "/"
                                + l.getInstructionCounter().getTotalCount()
                                + ", br "
                                + l.getBranchCounter().getCoveredCount()
                                + "/"
                                + l.getBranchCounter().getTotalCount()
                                + ")");
    }

    private static void assertLineBranches(
            ISourceFileCoverage sf, int line, int expectedCovered, int expectedTotal) {
        ILine l = sf.getLine(line);
        ICounter br = l.getBranchCounter();
        Assertions.assertEquals(
                expectedTotal,
                br.getTotalCount(),
                () ->
                        sf.getName()
                                + ":"
                                + line
                                + " total branches mismatch (covered="
                                + br.getCoveredCount()
                                + "/"
                                + br.getTotalCount()
                                + ")");
        Assertions.assertEquals(
                expectedCovered,
                br.getCoveredCount(),
                () ->
                        sf.getName()
                                + ":"
                                + line
                                + " covered branches mismatch (covered="
                                + br.getCoveredCount()
                                + "/"
                                + br.getTotalCount()
                                + ")");
    }

    private static String statusName(int st) {
        return switch (st) {
            case ICounter.EMPTY -> "EMPTY";
            case ICounter.NOT_COVERED -> "NOT_COVERED";
            case ICounter.PARTLY_COVERED -> "PARTLY_COVERED";
            case ICounter.FULLY_COVERED -> "FULLY_COVERED";
            default -> "UNKNOWN(" + st + ")";
        };
    }

    @Test
    void sourceFilesUseCleanBasenames() {
        Assertions.assertTrue(
                sourceFiles.containsKey("control_flow.ba"), "" + sourceFiles.keySet());
        Assertions.assertTrue(
                sourceFiles.containsKey("loops_and_match.ba"), "" + sourceFiles.keySet());
        Assertions.assertTrue(
                sourceFiles.containsKey("try_and_return.ba"), "" + sourceFiles.keySet());
        Assertions.assertTrue(
                sourceFiles.containsKey("types_and_params.ba"), "" + sourceFiles.keySet());
        for (String name : sourceFiles.keySet()) {
            Assertions.assertFalse(
                    name.contains("/") || name.contains("\\"),
                    "SourceFile attribute must be a basename, got: " + name);
        }
    }

    @Test
    void singleExpressionAndReferenceFunctionsHaveAccurateLinesAndZeroPhantomBranches() {
        ISourceFileCoverage sf = source("control_flow.ba");
        // Single-expression primitive function: line 2 MUST be present and have exact 4 branches
        // (c >= '0' and c <= '9')
        assertLineBranches(sf, 2, 3, 4); // '5' hits >= true, <= true; 'a' hits >= true, <= false

        // Reference-only spread function: 0 phantom branches from required-param/binder checks!
        IMethodCoverage greet = methodNamed("control_flow.ba", "greet");
        Assertions.assertEquals(
                0,
                greet.getBranchCounter().getTotalCount(),
                "Reference-only function greet should have 0 branches");
        assertLineStatus(sf, 5, ICounter.FULLY_COVERED);

        // Non-spread (9 params) function: 0 phantom branches from Binder.takeRequired!
        IMethodCoverage many = methodNamed("control_flow.ba", "manyParams");
        Assertions.assertEquals(
                0,
                many.getBranchCounter().getTotalCount(),
                "9-param function manyParams should have 0 branches");
        assertLineStatus(sf, 8, ICounter.FULLY_COVERED);
    }

    @Test
    void ifElseAndShortCircuitHaveNoMergeLabelLeaks() {
        ISourceFileCoverage sf = source("control_flow.ba");

        // classifyOnlyPositive(10): only line 12 ran; lines 13, 14, 16 must be NOT_COVERED!
        assertLineBranches(sf, 11, 1, 2);
        assertLineStatus(sf, 12, ICounter.FULLY_COVERED);
        assertLineStatus(sf, 13, ICounter.NOT_COVERED);
        assertLineStatus(sf, 14, ICounter.NOT_COVERED);
        assertLineStatus(sf, 16, ICounter.NOT_COVERED);

        // classifyAll(-1, 0, 1): every line and branch fully covered
        assertLineBranches(sf, 20, 2, 2);
        assertLineStatus(sf, 21, ICounter.FULLY_COVERED);
        assertLineBranches(sf, 22, 2, 2);
        assertLineStatus(sf, 23, ICounter.FULLY_COVERED);
        assertLineStatus(sf, 25, ICounter.FULLY_COVERED);

        // onlyFalseIfNoElse(false): implicit null else must NOT leak onto line 30
        assertLineBranches(sf, 29, 1, 2);
        assertLineStatus(sf, 30, ICounter.NOT_COVERED);

        // shortCircuitAnd(false, true): short-circuit must NOT leak onto line 35
        assertLineBranches(sf, 34, 1, 2);
        assertLineStatus(sf, 35, ICounter.NOT_COVERED);

        // shortCircuitOr(true, false): short-circuit must NOT leak onto line 39
        assertLineBranches(sf, 38, 1, 2);
        assertLineStatus(sf, 39, ICounter.NOT_COVERED);

        // safeLen(null): 1/2 branches covered on ?.
        assertLineBranches(sf, 42, 1, 2);

        // bothReturn(1): both branches terminate; line 46 FULLY_COVERED, line 48 NOT_COVERED
        assertLineBranches(sf, 45, 1, 2);
        assertLineStatus(sf, 46, ICounter.FULLY_COVERED);
        assertLineStatus(sf, 48, ICounter.NOT_COVERED);
    }

    @Test
    void loopsAndMatchHaveAccurateLinesAndNoMergeLeaks() {
        ISourceFileCoverage sf = source("loops_and_match.ba");

        // whileZero(0): body line 4 must be NOT_COVERED; header line 3 has 1/2 branches
        assertLineStatus(sf, 2, ICounter.FULLY_COVERED);
        assertLineBranches(sf, 3, 1, 2);
        assertLineStatus(sf, 4, ICounter.NOT_COVERED);
        assertLineStatus(sf, 6, ICounter.FULLY_COVERED);

        // whileBreakContinue(5): all lines including continue (14) and break (17) fully covered
        assertLineStatus(sf, 14, ICounter.FULLY_COVERED);
        assertLineStatus(sf, 17, ICounter.FULLY_COVERED);
        assertLineStatus(sf, 19, ICounter.FULLY_COVERED);
        assertLineBranches(sf, 13, 2, 2);
        assertLineBranches(sf, 16, 2, 2);

        // forRangeZero(0): body line 26 must be NOT_COVERED
        assertLineStatus(sf, 26, ICounter.NOT_COVERED);
        assertLineStatus(sf, 28, ICounter.FULLY_COVERED);

        // forArraySum(list(1, 2, 3)): header & body fully covered
        assertLineStatus(sf, 33, ICounter.FULLY_COVERED);
        assertLineStatus(sf, 35, ICounter.FULLY_COVERED);

        // forPrimArrayZero(array of int (0)): body line 40 must be NOT_COVERED
        assertLineBranches(sf, 39, 1, 2);
        assertLineStatus(sf, 40, ICounter.NOT_COVERED);
        assertLineStatus(sf, 42, ICounter.FULLY_COVERED);

        // matchConstOnlyFirst(1): arm 46 covered; untaken arms 47, 48, 49 must be NOT_COVERED
        assertLineStatus(sf, 46, ICounter.FULLY_COVERED);
        assertLineStatus(sf, 47, ICounter.NOT_COVERED);
        assertLineStatus(sf, 48, ICounter.NOT_COVERED);
        assertLineStatus(sf, 49, ICounter.NOT_COVERED);

        // matchGeneralOnlyFirst(1): pattern < 5 on line 53 has 1/2 branches; body line 54 is
        // FULLY_COVERED; untaken arms 56, 57, 60 must be NOT_COVERED
        assertLineBranches(sf, 53, 1, 2);
        assertLineStatus(sf, 54, ICounter.FULLY_COVERED);
        assertLineStatus(sf, 56, ICounter.NOT_COVERED);
        assertLineStatus(sf, 57, ICounter.NOT_COVERED);
        assertLineStatus(sf, 60, ICounter.NOT_COVERED);
    }

    @Test
    void tryCatchFinallyAndEarlyReturnHaveAccurateLines() {
        ISourceFileCoverage sf = source("try_and_return.ba");

        // tryNoThrow(10): try (5) & finally (9) covered; untaken catch (7) must be NOT_COVERED
        assertLineStatus(sf, 5, ICounter.PARTLY_COVERED);
        assertLineStatus(sf, 7, ICounter.NOT_COVERED);
        assertLineStatus(sf, 9, ICounter.FULLY_COVERED);
        assertLineStatus(sf, 11, ICounter.FULLY_COVERED);

        // tryThrows(): throw (15) and catch (17) both covered
        assertLineStatus(sf, 15, ICounter.FULLY_COVERED);
        assertLineStatus(sf, 17, ICounter.FULLY_COVERED);

        // earlyReturn(1): return (22) is FULLY_COVERED (no dead ACONST_NULL); line 24 NOT_COVERED
        assertLineBranches(sf, 21, 1, 2);
        assertLineStatus(sf, 22, ICounter.FULLY_COVERED);
        assertLineStatus(sf, 24, ICounter.NOT_COVERED);

        // tryBothThrow(): both try (28) and catch (30) terminate via throw and are FULLY_COVERED
        assertLineStatus(sf, 28, ICounter.FULLY_COVERED);
        assertLineStatus(sf, 30, ICounter.FULLY_COVERED);
    }

    @Test
    void generatedBoilerplateExcludedAndUserMethodsAndDefaultsMeasured() {
        ISourceFileCoverage sf = source("types_and_params.ba");

        // Fast record Point has NO uncovered methods (equals, hashCode, toString, <init>, $new,
        // $babble$field, $babble$setField are all excluded via @BabbleGenerated / ACC_SYNTHETIC).
        List<IClassCoverage> classes = classesBySource.get("types_and_params.ba");
        Assertions.assertNotNull(classes);
        IClassCoverage pointCls =
                classes.stream()
                        .filter(c -> c.getName().endsWith("$Point"))
                        .findFirst()
                        .orElseThrow();
        Assertions.assertEquals(
                0,
                pointCls.getMethodCounter().getTotalCount(),
                "Record Point boilerplate methods must all be excluded by JaCoCo, found: "
                        + pointCls.getMethods().stream().map(IMethodCoverage::getName).toList());

        // Counter class: ONLY user method add$spec should appear (BIP061-I2 hoists add to a
        // static final METHOD constant so <init> has zero user body statements and is synthetic,
        // along with equals/toString/$call/boxed forwarder/interface bridges)
        IClassCoverage counterCls =
                classes.stream()
                        .filter(c -> c.getName().endsWith("$Counter"))
                        .findFirst()
                        .orElseThrow();
        List<String> counterMethods =
                counterCls.getMethods().stream().map(IMethodCoverage::getName).sorted().toList();
        Assertions.assertEquals(
                List.of("m$add$spec"),
                counterMethods,
                "Counter should expose only user method m$add$spec to JaCoCo");
        assertLineStatus(sf, 9, ICounter.FULLY_COVERED);
        assertLineStatus(sf, 10, ICounter.FULLY_COVERED);

        // Interface Greeter default method body (line 3) is covered via script class; interface
        // forwarding stubs are excluded.
        IClassCoverage greeterIface =
                classes.stream()
                        .filter(c -> c.getName().endsWith("$Greeter"))
                        .findFirst()
                        .orElseThrow();
        Assertions.assertEquals(
                0,
                greeterIface.getMethodCounter().getTotalCount(),
                "Interface Greeter forwarding stubs must be excluded, found: "
                        + greeterIface.getMethods().stream()
                                .map(IMethodCoverage::getName)
                                .toList());
        assertLineStatus(sf, 3, ICounter.FULLY_COVERED);

        // Optional default parameter branch: withDefault(5) -> 1/2 branches; withDefaultBoth -> 2/2
        assertLineBranches(sf, 13, 1, 2);
        assertLineStatus(sf, 14, ICounter.FULLY_COVERED);
        assertLineBranches(sf, 16, 2, 2);
        assertLineStatus(sf, 17, ICounter.FULLY_COVERED);

        // Non-spec reference function with optional default: 1/2 branches on line 19, 0 branches on
        // line 20 (string concat has no phantom isInstance branch!)
        assertLineBranches(sf, 19, 1, 2);
        assertLineStatus(sf, 20, ICounter.FULLY_COVERED);
        assertLineBranches(sf, 20, 0, 0);

        // Delegating constructor line 23 is covered
        assertLineStatus(sf, 23, ICounter.FULLY_COVERED);

        // Fast record Vec2 with methods: cls$*$Vec2 is ACC_SYNTHETIC and emits no dead
        // getstatic METHOD; pop pairs, so method def header lines (26, 29) have no phantom
        // uncovered instructions while method bodies (27, 30) are measured accurately.
        IClassCoverage vec2Cls =
                classes.stream()
                        .filter(c -> c.getName().endsWith("$Vec2"))
                        .findFirst()
                        .orElseThrow();
        List<String> vec2Methods =
                vec2Cls.getMethods().stream().map(IMethodCoverage::getName).sorted().toList();
        Assertions.assertEquals(
                List.of("m$norm2$spec", "m$unused$spec"),
                vec2Methods,
                "Vec2 should expose only user methods m$norm2$spec and m$unused$spec to JaCoCo");
        IClassCoverage scriptCls =
                classes.stream()
                        .filter(c -> c.getName().endsWith("types_and_params$ba"))
                        .findFirst()
                        .orElseThrow();
        Assertions.assertTrue(
                scriptCls.getMethods().stream().noneMatch(m -> m.getName().endsWith("$Vec2")),
                "Fast record cls$*$Vec2 must be ACC_SYNTHETIC and excluded from JaCoCo");
        assertLineStatus(sf, 26, ICounter.EMPTY);
        assertLineStatus(sf, 27, ICounter.FULLY_COVERED);
        assertLineStatus(sf, 29, ICounter.EMPTY);
        assertLineStatus(sf, 30, ICounter.NOT_COVERED);

        // Fast record Scaled with methods AND default parameter: Scaled.$new is NOT synthetic
        // (default parameter branch on line 33 is measured there), while cls$*$Scaled is
        // ACC_SYNTHETIC and emits no dead getstatic/pop or line number for static method line 34.
        assertLineBranches(sf, 33, 1, 2);
        assertLineStatus(sf, 34, ICounter.EMPTY);
        assertLineStatus(sf, 35, ICounter.FULLY_COVERED);

        // Fast record Derived with derived body def field, pure method, and delegating init:
        // derived field line 39, delegating init line 40, and method body line 42 are covered;
        // static method def header line 41 emits no phantom line number in <init> or cls$*.
        assertLineStatus(sf, 39, ICounter.FULLY_COVERED);
        assertLineStatus(sf, 40, ICounter.FULLY_COVERED);
        assertLineStatus(sf, 41, ICounter.EMPTY);
        assertLineStatus(sf, 42, ICounter.FULLY_COVERED);
    }

    @Test
    void fastRecordClassBodiesEmitNoDeadMethodConstantLoads() throws Exception {
        Path scriptClassFile;
        Path scaledClassFile;
        Path derivedClassFile;
        try (Stream<Path> walk = Files.walk(tempDir.resolve("classes"))) {
            List<Path> classFiles = walk.filter(p -> p.toString().endsWith(".class")).toList();
            scriptClassFile =
                    classFiles.stream()
                            .filter(p ->
                                    p.getFileName().toString().equals("types_and_params$ba.class"))
                            .findFirst()
                            .orElseThrow();
            scaledClassFile =
                    classFiles.stream()
                            .filter(p -> p.getFileName().toString().endsWith("$Scaled.class"))
                            .findFirst()
                            .orElseThrow();
            derivedClassFile =
                    classFiles.stream()
                            .filter(p -> p.getFileName().toString().endsWith("$Derived.class"))
                            .findFirst()
                            .orElseThrow();
        }
        ClassNode cn = new ClassNode();
        new ClassReader(Files.readAllBytes(scriptClassFile)).accept(cn, 0);

        MethodNode vec2Body =
                cn.methods.stream()
                        .filter(m -> m.name.startsWith("cls$") && m.name.endsWith("$Vec2"))
                        .findFirst()
                        .orElseThrow();
        Assertions.assertTrue(
                (vec2Body.access & Opcodes.ACC_SYNTHETIC) != 0,
                "cls$*$Vec2 should be ACC_SYNTHETIC");
        assertNoMethodConstantGetstatic(vec2Body);

        MethodNode scaledBody =
                cn.methods.stream()
                        .filter(m -> m.name.startsWith("cls$") && m.name.endsWith("$Scaled"))
                        .findFirst()
                        .orElseThrow();
        Assertions.assertTrue(
                (scaledBody.access & Opcodes.ACC_SYNTHETIC) != 0,
                "cls$*$Scaled should be ACC_SYNTHETIC (default parameter expression lives in $new)");
        assertNoMethodConstantGetstatic(scaledBody);
        for (AbstractInsnNode insn = scaledBody.instructions.getFirst();
                insn != null;
                insn = insn.getNext()) {
            if (insn instanceof LineNumberNode lnn) {
                Assertions.assertNotEquals(
                        34,
                        lnn.line,
                        "cls$*$Scaled must not emit a line number for static method def line 34");
            }
        }

        List<MethodNode> derivedBodies =
                cn.methods.stream()
                        .filter(m -> m.name.startsWith("cls$") && m.name.contains("$Derived$"))
                        .toList();
        Assertions.assertEquals(
                2, derivedBodies.size(), "Expected 2 synthetic cls$*$Derived$<k> adapters");
        for (MethodNode dm : derivedBodies) {
            Assertions.assertTrue(
                    (dm.access & Opcodes.ACC_SYNTHETIC) != 0, dm.name + " should be ACC_SYNTHETIC");
            assertNoMethodConstantGetstatic(dm);
        }

        ClassNode scaledCn = new ClassNode();
        new ClassReader(Files.readAllBytes(scaledClassFile)).accept(scaledCn, 0);
        MethodNode scaledNew =
                scaledCn.methods.stream()
                        .filter(m -> m.name.equals("$new"))
                        .findFirst()
                        .orElseThrow();
        Assertions.assertEquals(
                0,
                scaledNew.access & Opcodes.ACC_SYNTHETIC,
                "Scaled.$new has a default parameter expression so must not be ACC_SYNTHETIC");

        ClassNode derivedCn = new ClassNode();
        new ClassReader(Files.readAllBytes(derivedClassFile)).accept(derivedCn, 0);
        MethodNode derivedInit =
                derivedCn.methods.stream()
                        .filter(m -> m.name.equals("<init>"))
                        .findFirst()
                        .orElseThrow();
        assertNoMethodConstantGetstatic(derivedInit);
        for (AbstractInsnNode insn = derivedInit.instructions.getFirst();
                insn != null;
                insn = insn.getNext()) {
            if (insn instanceof LineNumberNode lnn) {
                Assertions.assertNotEquals(
                        41,
                        lnn.line,
                        "Derived.<init> must not emit a line number for static method def line 41");
            }
        }
        MethodNode derivedNew1 =
                derivedCn.methods.stream()
                        .filter(m -> m.name.equals("$new$1"))
                        .findFirst()
                        .orElseThrow();
        Assertions.assertEquals(
                0,
                derivedNew1.access & Opcodes.ACC_SYNTHETIC,
                "Derived.$new$1 holds user delegating init code so must not be ACC_SYNTHETIC");
    }

    private static void assertNoMethodConstantGetstatic(MethodNode mn) {
        for (AbstractInsnNode insn = mn.instructions.getFirst();
                insn != null;
                insn = insn.getNext()) {
            if (insn instanceof FieldInsnNode fin && fin.getOpcode() == Opcodes.GETSTATIC) {
                Assertions.assertFalse(
                        fin.desc.equals("Lorg/babblelang/runtime/jvm/CompiledMethod;")
                                || fin.desc.equals("Lorg/babblelang/runtime/jvm/OverloadSet;"),
                        mn.name + " should not emit dead GETSTATIC for " + fin.name);
            }
        }
    }
}
