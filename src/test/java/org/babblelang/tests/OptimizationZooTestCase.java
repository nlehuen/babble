package org.babblelang.tests;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.script.CompiledScript;
import javax.script.ScriptException;
import org.babblelang.analysis.CompilationTarget;
import org.babblelang.batest.BatestFile;
import org.babblelang.batest.BatestParser;
import org.babblelang.compiler.BabbleCompiler;
import org.babblelang.compiler.CompiledBabbleScript;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.MapModuleSource;
import org.babblelang.format.Formatter;
import org.babblelang.ir.IrObserver;
import org.babblelang.ir.IrSnapshot;
import org.babblelang.ir.IrTarget;
import org.babblelang.ir.IrTier;
import org.babblelang.ir.hir.HirCanonicalPrinter;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirPrinter;
import org.babblelang.tests.batest.BatestTestCase;
import org.babblelang.wasm.WasmCompiler;
import org.babblelang.wasm.WasmProgramLinker;
import org.babblelang.wasm.WatPrinter;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * Keeps {@code docs/design/bip045_the-optimization-zoo.md} ({@code BIP045}) and its specs in {@code
 * src/test/batest/zoo/} ({@code BIP045-I1}) together, checks what a {@code .batest.md} case cannot
 * observe, and tests end-to-end compiler determinism:
 *
 * <ol>
 *   <li>The document's directory, anchors, links and code fences are consistent.
 *   <li>Every exhibit is a {@code .batest.md} case named {@code <id> — <title>} whose program is
 *       the exhibit's formatter-clean {@code Before} snippet, with the {@code After} snippet (plus
 *       the {@code Before} definitions it uses) as its {@code babble equivalent} block ({@code
 *       BIP029-D12}) or, for a representation or backend exhibit, as the program of a case named
 *       {@code <id> — After}. The specs run them in every mode, with {@code HirVerifier} and ASM
 *       {@code CheckClassAdapter}, and check the equivalences and HIR goldens.
 *   <li>The exhibits a spec cannot check: {@code babblec} cross-module inlining ({@code Z5.2}), JVM
 *       switch tables and slot coloring ({@code Z9.6}, {@code Z9.7}), and WebAssembly 3.0 at {@code
 *       -O2} ({@code Z9.6}, {@code Z9.8}).
 *   <li>The compiler is strictly deterministic across repeated sequential and concurrent
 *       compilations for canonical HIR, raw HIR, JVM {@code .class} bytecode, and WebAssembly 3.0
 *       {@code .wasm} binaries.
 * </ol>
 */
public class OptimizationZooTestCase {
    private static final Path ZOO_DOC = Path.of("docs/design/bip045_the-optimization-zoo.md");

    private static final Path ZOO_SPECS = BatestTestCase.BATEST_ROOT.resolve("zoo");

    /** Definitions some exhibits call, which the specs of {@code zoo/} put in their preamble. */
    private static final String SHARED_STUBS =
            "def expensivePureCheck = fn (x: int): bool -> (x * x + 1 > 10)\n"
                    + "def isExpensive = fn (x: int): bool -> (x * x + 1 > 10)\n";

    private static final String VEC2_MODULE =
            "export def Vec2 = record (x: double, y: double) (\n"
                    + "    def dot = fn (o: Vec2): double -> (this.x * o.x + this.y * o.y)\n"
                    + ")\n";

    private static final Pattern TOP_DEF_HEADER =
            Pattern.compile("(?m)^(?=def\\s+[A-Za-z_][A-Za-z0-9_]*\\s*=)");
    private static final Pattern DEF_NAME =
            Pattern.compile("^def\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*=");

    /**
     * Exhibits whose {@code After} snippet illustrates a lower-level representation, FBIP, or
     * backend mechanism rather than an equivalent Babble program: their spec pins the
     * transformation with {@code hir} goldens, or leaves it to {@link #testJavaOnlyExhibits}, and
     * runs the {@code After} snippet in a case of its own.
     */
    private static final Set<String> REPRESENTATION_EXHIBITS =
            Set.of(
                    "Z5.2",
                    "Z6.2",
                    "Z6.3",
                    "Z6.4",
                    "Z6.5",
                    "Z6.6",
                    "Z9.2",
                    "Z9.4",
                    "Z9.6",
                    "Z9.7",
                    "Z9.8",
                    "Showcase B");

    record ZooPair(String id, String title, String before, String after) {
        @Override
        public String toString() {
            return id + " — " + title;
        }
    }

    static List<ZooPair> zooPairs() throws IOException {
        List<String> lines = Files.readAllLines(ZOO_DOC);
        Map<String, String> titles = new LinkedHashMap<>();
        Map<String, String> befores = new LinkedHashMap<>();
        Map<String, String> afters = new LinkedHashMap<>();
        String curId = null;
        String curRole = null;

        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.startsWith("### ")) {
                String heading = line.substring(4).trim();
                int sep = heading.indexOf(" — ");
                if (sep > 0) {
                    curId = heading.substring(0, sep).trim();
                    titles.put(curId, heading.substring(sep + 3).trim());
                } else {
                    curId = null;
                }
                curRole = null;
            } else if ("**Before**".equals(line.trim())) {
                curRole = "Before";
            } else if ("**After**".equals(line.trim())) {
                curRole = "After";
            } else if ("```babble".equals(line.trim()) && curId != null && curRole != null) {
                StringBuilder buf = new StringBuilder();
                i++;
                while (i < lines.size() && !"```".equals(lines.get(i).trim())) {
                    if (!buf.isEmpty()) {
                        buf.append('\n');
                    }
                    buf.append(lines.get(i));
                    i++;
                }
                if ("Before".equals(curRole)) {
                    befores.put(curId, buf.toString());
                } else {
                    afters.put(curId, buf.toString());
                }
            }
        }

        List<ZooPair> pairs = new ArrayList<>();
        for (Map.Entry<String, String> e : titles.entrySet()) {
            String id = e.getKey();
            String b = befores.get(id);
            String a = afters.get(id);
            if (b != null && a != null) {
                pairs.add(new ZooPair(id, e.getValue(), b, a));
            }
        }
        return pairs;
    }

    // ------------------------------------------------------------------ 1. Doc structure & hygiene

    @Test
    public void testZooStructureLinksAndCodeFences() throws IOException {
        String text = Files.readString(ZOO_DOC);
        List<ZooPair> pairs = zooPairs();
        Assertions.assertEquals(
                52, pairs.size(), "Expected 50 numbered exhibits + 2 showcases in BIP045");

        // Directory table IDs must link to matching <a id="Z#.#"></a> anchors and ### Z#.# headings
        List<String> tableIds = new ArrayList<>();
        Matcher tm =
                Pattern.compile(
                                "(?m)^\\|\\s*\\[\\*\\*(Z\\d+\\.\\d+)\\*\\*\\]\\(#(Z\\d+\\.\\d+)\\)\\s*\\|")
                        .matcher(text);
        while (tm.find()) {
            String id = tm.group(1);
            Assertions.assertEquals(
                    id, tm.group(2), "Master Zoo Directory link target must match ID: " + id);
            Assertions.assertTrue(
                    text.contains("<a id=\"" + id + "\"></a>"),
                    "Missing <a id=\"" + id + "\"></a> anchor in BIP045");
            tableIds.add(id);
        }
        List<String> headingIds =
                pairs.stream().map(ZooPair::id).filter(id -> id.startsWith("Z")).toList();
        Assertions.assertEquals(
                tableIds, headingIds, "Master Zoo Directory IDs must match exhibit headings");

        // Only babble and mermaid code fences are allowed (no HIR, bytecode, or WAT blocks)
        Matcher fm = Pattern.compile("(?m)^```(\\w*)").matcher(text);
        while (fm.find()) {
            String lang = fm.group(1);
            Assertions.assertTrue(
                    lang.isEmpty() || "babble".equals(lang) || "mermaid".equals(lang),
                    "Unexpected code fence language in BIP045: " + lang);
        }

        // All relative markdown links must resolve to existing files
        Matcher lm = Pattern.compile("\\[[^\\]]+\\]\\(([^)]+)\\)").matcher(text);
        Path docDir = ZOO_DOC.toAbsolutePath().getParent();
        while (lm.find()) {
            String link = lm.group(1);
            if (link.startsWith("http://") || link.startsWith("https://") || link.startsWith("#")) {
                continue;
            }
            String filePart = link.contains("#") ? link.substring(0, link.indexOf('#')) : link;
            Path resolved = docDir.resolve(filePart).normalize();
            Assertions.assertTrue(
                    Files.exists(resolved), "Broken relative link in BIP045: " + link);
        }
    }

    // ------------------------------------------------------------------ 2. Exhibits are specs

    @Test
    public void testEveryExhibitIsABatestCase() throws Exception {
        Map<String, BatestFile.BatestCase> cases = new LinkedHashMap<>();
        try (Stream<Path> walk = Files.walk(ZOO_SPECS)) {
            for (Path p : walk.filter(BatestTestCase::isBatestFile).sorted().toList()) {
                String rel = BatestTestCase.BATEST_ROOT.relativize(p).toString().replace('\\', '/');
                for (BatestFile.BatestCase c : BatestParser.parse(p, rel).cases()) {
                    Assertions.assertNull(
                            cases.put(c.name(), c), "Duplicate zoo case name: " + c.name());
                }
            }
        }
        Set<String> expectedNames = new LinkedHashSet<>();
        for (ZooPair pair : zooPairs()) {
            assertFormatterClean(pair.id() + " Before", pair.before());
            assertFormatterClean(pair.id() + " After", pair.after());
            String name = pair.id() + " — " + pair.title();
            expectedNames.add(name);
            BatestFile.BatestCase c = cases.get(name);
            Assertions.assertNotNull(c, "No case '" + name + "' in " + ZOO_SPECS);
            Assertions.assertEquals(
                    pair.before(), c.code(), name + ": the case is not the Before snippet");
            String afterProgram = afterProgram(pair);
            if (REPRESENTATION_EXHIBITS.contains(pair.id())) {
                Assertions.assertEquals(
                        List.of(), c.equivalences(), name + ": unexpected equivalence");
                String afterName = pair.id() + " — After";
                expectedNames.add(afterName);
                BatestFile.BatestCase after = cases.get(afterName);
                Assertions.assertNotNull(after, "No case '" + afterName + "' in " + ZOO_SPECS);
                Assertions.assertEquals(
                        afterProgram,
                        after.code(),
                        afterName + ": the case is not the After snippet");
            } else {
                Assertions.assertEquals(
                        1, c.equivalences().size(), name + ": expected one equivalence");
                BatestFile.Equivalence eq = c.equivalences().get(0);
                Assertions.assertEquals(
                        afterProgram,
                        eq.code(),
                        name + ": the equivalence is not the After snippet");
                Assertions.assertTrue(eq.appliesTo(2), name + ": the equivalence skips -O2");
            }
        }
        Assertions.assertEquals(
                expectedNames,
                cases.keySet(),
                "Zoo cases must match the exhibits of BIP045, in document order");
    }

    /**
     * The {@code After} snippet preceded by the {@code Before} definitions it uses but does not
     * redefine, as its spec runs it.
     */
    private static String afterProgram(ZooPair pair) {
        return buildProgram(pair.after(), extractTopDefs(pair.before())).strip();
    }

    // ------------------------------------------------------------------ 3. Java-only checks

    static List<String> javaOnlyExhibits() {
        return List.of("Z5.2", "Z9.6", "Z9.7", "Z9.8");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("javaOnlyExhibits")
    public void testJavaOnlyExhibits(String id) throws Exception {
        ZooPair pair = zooPairs().stream().filter(p -> p.id().equals(id)).findFirst().orElseThrow();
        String beforeSrc = buildRunnableSource(pair.before(), Map.of());
        switch (id) {
            case "Z5.2" -> {
                // babblec compiles the program at once, which inlines across modules: the
                // equivalence of BIP029-D12, on a whole program rather than a script.
                String afterSrc = afterProgram(pair) + "\n";
                HirModule before = compileProgramHirAtO2(beforeSrc, CompilationTarget.JVM);
                HirModule after = compileProgramHirAtO2(afterSrc, CompilationTarget.JVM);
                IrTarget target = new IrTarget.Fn("len2");
                Assertions.assertEquals(
                        HirCanonicalPrinter.printAlphaNormalized(after, target),
                        HirCanonicalPrinter.printAlphaNormalized(before, target),
                        "Z5.2 cross-module inlining at -O2");
            }
            case "Z9.8" -> {
                BabbleScriptEngine wasmEngine = newEngine(2);
                MapModuleSource src = new MapModuleSource().put("main.ba", beforeSrc);
                List<BabbleScriptEngine.HirProgramModule> mods =
                        wasmEngine.compileProgramToHir(src, "main.ba", CompilationTarget.WASM_JS);
                List<WasmProgramLinker.ModuleInput> inputs =
                        mods.stream()
                                .map(m ->
                                        new WasmProgramLinker.ModuleInput(
                                                m.id().key(),
                                                m.id().displayName(),
                                                m.hir(),
                                                m.staticImportKeys()))
                                .toList();
                WasmCompiler.CompileResult wasmRes =
                        WasmCompiler.compile(
                                inputs,
                                new WasmCompiler.Options(
                                        CompilationTarget.WASM_JS, true, true, false, false),
                                "z98.wasm");
                Assertions.assertTrue(wasmRes.ok(), "Z9.8 should compile cleanly to Wasm 3.0");
                String fnWat =
                        WatPrinter.asDumpable(wasmRes.module())
                                .printCanonical(new IrTarget.Fn("sumScaled"));
                Assertions.assertFalse(
                        fnWat.contains("call $arr_check_bounds"),
                        "Z9.8 Wasm sumScaled() should elide $arr_check_bounds:\n" + fnWat);
                Assertions.assertTrue(
                        fnWat.contains("i32.div_u"),
                        "Z9.8 Wasm sumScaled() should lower i // d to i32.div_u:\n" + fnWat);
            }
            case "Z9.6" -> {
                // Verify JVM jump table for dayType
                CompiledBabbleScript compiled = compileScript(beforeSrc, 2);
                boolean foundSwitch = false;
                for (byte[] bytes : compiled.getClasses().values()) {
                    ClassNode cn = new ClassNode();
                    new ClassReader(bytes).accept(cn, 0);
                    for (MethodNode mn : cn.methods) {
                        if (mn.name.contains("dayType")) {
                            for (AbstractInsnNode insn : mn.instructions) {
                                if (insn.getOpcode() == Opcodes.TABLESWITCH
                                        || insn.getOpcode() == Opcodes.LOOKUPSWITCH) {
                                    foundSwitch = true;
                                }
                            }
                        }
                    }
                }
                Assertions.assertTrue(foundSwitch, "Z9.6 dayType should emit a JVM switch table");

                // Verify Wasm 3.0 single-implementer devirtualization for measure(s: Shape)
                BabbleScriptEngine wasmEngine = newEngine(2);
                MapModuleSource src = new MapModuleSource().put("main.ba", beforeSrc);
                List<BabbleScriptEngine.HirProgramModule> mods =
                        wasmEngine.compileProgramToHir(src, "main.ba", CompilationTarget.WASM_JS);
                List<WasmProgramLinker.ModuleInput> inputs =
                        mods.stream()
                                .map(m ->
                                        new WasmProgramLinker.ModuleInput(
                                                m.id().key(),
                                                m.id().displayName(),
                                                m.hir(),
                                                m.staticImportKeys()))
                                .toList();
                WasmCompiler.CompileResult wasmRes =
                        WasmCompiler.compile(
                                inputs,
                                new WasmCompiler.Options(
                                        CompilationTarget.WASM_JS, true, true, false, false),
                                "z96.wasm");
                Assertions.assertTrue(wasmRes.ok(), "Z9.6 should compile cleanly to Wasm 3.0");
                String wat = WatPrinter.print(wasmRes.module());
                // Single-implementer measure() emits direct `call` to Circle.area, not `call_ref`
                int measureIdx = wat.indexOf("measure");
                Assertions.assertTrue(measureIdx >= 0, "Expected measure function in WAT");
                int funcEnd = wat.indexOf("\n  (func ", measureIdx + 1);
                String measureWat =
                        funcEnd > measureIdx
                                ? wat.substring(measureIdx, funcEnd)
                                : wat.substring(measureIdx);
                Assertions.assertFalse(
                        measureWat.contains("call_ref"),
                        "Z9.6 Wasm measure() should devirtualize single-implementer Shape.area:\n"
                                + measureWat);
            }
            case "Z9.7" -> {
                // Verify HirSlotAllocator reduces JVM maxLocals at -O1/-O2 vs -O0
                int localsO0 = findMethodMaxLocals(compileScript(beforeSrc, 0), "staged");
                int localsO2 = findMethodMaxLocals(compileScript(beforeSrc, 2), "staged");
                Assertions.assertTrue(
                        localsO2 < localsO0,
                        "Z9.7 slot coloring should reduce maxLocals at -O2 ("
                                + localsO2
                                + ") vs -O0 ("
                                + localsO0
                                + ")");
            }
            default -> Assertions.fail("Unhandled Java-only exhibit: " + id);
        }
    }

    // ------------------------------------------------------------------ 4. Compiler determinism

    @Test
    public void testCompilerDeterminismAcrossHirJvmAndWasm() throws Exception {
        String multiFeatureProgram =
                """
                def Vec2 = record (x: double, y: double) (
                    def plus = fn (o: Vec2): Vec2 -> (Vec2(this.x + o.x, this.y + o.y))
                    def dot = fn (o: Vec2): double -> (this.x * o.x + this.y * o.y)
                )
                def Box = class (v0: int) (
                    var v = v0
                    def setAndDouble = fn mut (nv: int): int -> (
                        this.v = nv
                        this.v + this.v
                    )
                )
                def Shape = interface (
                    def area: fn (): double
                )
                def Circle = record (r: double) implements Shape (
                    def area = fn (): double -> (3.141592653589793 * this.r * this.r)
                )
                def encode = fn axiom pure nothrow monotone injective (x: int): double -> (
                    x * 10.0 + 5.0
                )
                def combineMax = fn associative (a: int, b: int): int -> (
                    if a > b then (a) else (b)
                )
                def mix = fn commutative (a: int, b: int): int -> (
                    a * a + b * b + 1
                )
                def heavyDot = fn (a: Vec2, b: Vec2): double -> (
                    if a.x < 0.0 then (return 0.0)
                    a.x * b.x + a.y * b.y
                )

                export def zoo = fn (
                    n: int, flag: bool, unique b1: Box, unique b2: Box, s: Shape
                ): double -> (
                    def scores = list of double ()
                    for x in 0..500 then (scores.add(encode(x)))
                    var total = 0.0
                    for s2 in scores then (
                        if s2 <= encode(20) then (total += s2)
                    )
                    var m = 0
                    for i in 0..<n then (m = combineMax(m, i * 3 + 1))
                    var pos = Vec2(0.0, 0.0)
                    for i in 0..<n then (pos = pos.plus(Vec2(1.0, 2.0)))
                    def g = mix(n, 3) + mix(3, n)
                    def x0 = b1.v
                    b2.v = 20
                    def bv = x0 + b1.v + b2.setAndDouble(7)
                    def hd = heavyDot(Vec2(1.0, 2.0), Vec2(3.0, 4.0))
                    def tagCode = match n
                        case 0 | 1 | 2 then (10)
                        case 3 | 4 | 5 then (20)
                        case 6 | 7 | 8 then (30)
                        else (40)
                    total + m + pos.dot(pos) + g + bv + hd + s.area() + tagCode
                )
                assert(zoo(5, true, Box(1), Box(2), Circle(2.0)) > 0.0)
                """;

        MapModuleSource src = new MapModuleSource().put("det/main.ba", multiFeatureProgram);

        // A. Sequential determinism across 5 fresh engines at -O0, -O1, -O2 (HIR + JVM + Wasm)
        for (int opt : new int[] {0, 1, 2}) {
            String baselineCanonical = null;
            String baselineRawHir = null;
            Map<String, byte[]> baselineJvmClasses = null;
            byte[] baselineWasm = null;

            for (int run = 0; run < 5; run++) {
                // HIR determinism
                BabbleScriptEngine hirEng = newEngine(opt);
                List<BabbleScriptEngine.HirProgramModule> hirMods =
                        hirEng.compileProgramToHir(src, "det/main.ba", CompilationTarget.JVM);
                HirModule mainHir = hirMods.get(0).hir();
                String canon = HirCanonicalPrinter.print(mainHir, new IrTarget.Module());
                String raw = HirPrinter.print(mainHir);
                if (baselineCanonical == null) {
                    baselineCanonical = canon;
                    baselineRawHir = raw;
                } else {
                    Assertions.assertEquals(
                            baselineCanonical,
                            canon,
                            "Non-deterministic canonical HIR at -O" + opt + " run " + run);
                    Assertions.assertEquals(
                            baselineRawHir,
                            raw,
                            "Non-deterministic raw HIR at -O" + opt + " run " + run);
                }

                // JVM bytecode determinism (named module => deterministic class names & type IDs)
                BabbleScriptEngine jvmEng = newEngine(opt);
                List<BabbleScriptEngine.ProgramModule> progMods =
                        jvmEng.compileProgram(src, "det/main.ba");
                Map<String, byte[]> classes = new TreeMap<>();
                for (BabbleScriptEngine.ProgramModule pm : progMods) {
                    classes.putAll(pm.script().getClasses());
                }
                if (baselineJvmClasses == null) {
                    baselineJvmClasses = classes;
                } else {
                    Assertions.assertEquals(
                            baselineJvmClasses.keySet(),
                            classes.keySet(),
                            "JVM class set changed at -O" + opt + " run " + run);
                    for (String clsName : baselineJvmClasses.keySet()) {
                        Assertions.assertArrayEquals(
                                baselineJvmClasses.get(clsName),
                                classes.get(clsName),
                                "Non-deterministic JVM bytecode for "
                                        + clsName
                                        + " at -O"
                                        + opt
                                        + " run "
                                        + run);
                    }
                }

                // WebAssembly 3.0 binary determinism (at -O1 and -O2)
                if (opt >= 1) {
                    BabbleScriptEngine wasmEng = newEngine(opt);
                    List<BabbleScriptEngine.HirProgramModule> wasmMods =
                            wasmEng.compileProgramToHir(
                                    src, "det/main.ba", CompilationTarget.WASM_JS);
                    List<WasmProgramLinker.ModuleInput> inputs =
                            wasmMods.stream()
                                    .map(m ->
                                            new WasmProgramLinker.ModuleInput(
                                                    m.id().key(),
                                                    m.id().displayName(),
                                                    m.hir(),
                                                    m.staticImportKeys()))
                                    .toList();
                    WasmCompiler.CompileResult wres =
                            WasmCompiler.compile(
                                    inputs,
                                    new WasmCompiler.Options(
                                            CompilationTarget.WASM_JS, true, true, false, false),
                                    "det.wasm");
                    Assertions.assertTrue(
                            wres.ok(), "Wasm compile failed: " + wres.portabilityErrors());
                    if (baselineWasm == null) {
                        baselineWasm = wres.wasmBytes();
                    } else {
                        Assertions.assertArrayEquals(
                                baselineWasm,
                                wres.wasmBytes(),
                                "Non-deterministic Wasm binary at -O" + opt + " run " + run);
                    }
                }
            }
        }

        // B. Concurrent multi-threaded compilation determinism at -O2
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Callable<Map<String, byte[]>>> tasks = new ArrayList<>();
            for (int t = 0; t < 4; t++) {
                tasks.add(() -> {
                    BabbleScriptEngine eng = newEngine(2);
                    List<BabbleScriptEngine.ProgramModule> mods =
                            eng.compileProgram(src, "det/main.ba");
                    Map<String, byte[]> out = new TreeMap<>();
                    for (BabbleScriptEngine.ProgramModule pm : mods) {
                        out.putAll(pm.script().getClasses());
                    }
                    return out;
                });
            }
            List<Future<Map<String, byte[]>>> futures = pool.invokeAll(tasks);
            Map<String, byte[]> first = futures.get(0).get();
            for (int t = 1; t < futures.size(); t++) {
                Map<String, byte[]> other = futures.get(t).get();
                Assertions.assertEquals(first.keySet(), other.keySet());
                for (String cls : first.keySet()) {
                    Assertions.assertArrayEquals(
                            first.get(cls),
                            other.get(cls),
                            "Concurrent compilation bytecode drift on thread " + t + " for " + cls);
                }
            }
        } finally {
            pool.shutdownNow();
        }

        // C. Zoo-wide -O2 HIR determinism: every Zoo Before sample compiles identically twice
        for (ZooPair pair : zooPairs()) {
            String sample = buildRunnableSource(pair.before(), Map.of());
            HirModule h1 =
                    "Z5.2".equals(pair.id())
                            ? compileProgramHirAtO2(sample, CompilationTarget.JVM)
                            : compileSingleHir(sample, 2);
            HirModule h2 =
                    "Z5.2".equals(pair.id())
                            ? compileProgramHirAtO2(sample, CompilationTarget.JVM)
                            : compileSingleHir(sample, 2);
            Assertions.assertEquals(
                    HirCanonicalPrinter.print(h1, new IrTarget.Module()),
                    HirCanonicalPrinter.print(h2, new IrTarget.Module()),
                    "Non-deterministic -O2 HIR for Zoo exhibit " + pair.id());
        }
    }

    // ------------------------------------------------------------------ Helpers

    private static void assertFormatterClean(String label, String code) throws Exception {
        String formatted = Formatter.format(code, label).stripTrailing();
        Assertions.assertEquals(
                code.stripTrailing(),
                formatted,
                "Zoo snippet is not formatter-clean (" + label + ")");
    }

    private static BabbleScriptEngine newEngine(int optLevel) {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, "compile");
        engine.put(BabbleCompiler.OPT_LEVEL, optLevel);
        engine.put(BabbleCompiler.VERIFY, true);
        engine.put(
                BabbleScriptEngine.MODULE_SOURCE,
                new MapModuleSource().put("vec2.ba", VEC2_MODULE));
        return engine;
    }

    private static CompiledBabbleScript compileScript(String source, int optLevel)
            throws ScriptException {
        BabbleScriptEngine engine = newEngine(optLevel);
        CompiledScript compiled = engine.compile(source);
        return (CompiledBabbleScript) compiled;
    }

    private static HirModule compileSingleHir(String source, int optLevel) throws ScriptException {
        BabbleScriptEngine engine = newEngine(optLevel);
        HirModule[] captured = {null};
        engine.put(
                BabbleCompiler.IR_OBSERVER,
                new IrObserver() {
                    @Override
                    public boolean wants(IrTier tier, int level, String stage) {
                        return tier == IrTier.HIR && IrSnapshot.STAGE_FINAL.equals(stage);
                    }

                    @Override
                    public void onSnapshot(IrSnapshot snapshot) {
                        captured[0] = (HirModule) snapshot.ir();
                    }
                });
        engine.compile(source);
        Assertions.assertNotNull(captured[0], "Expected final HIR snapshot");
        return captured[0];
    }

    private static HirModule compileProgramHirAtO2(String mainSrc, CompilationTarget target)
            throws ScriptException {
        BabbleScriptEngine engine = newEngine(2);
        MapModuleSource source =
                new MapModuleSource().put("vec2.ba", VEC2_MODULE).put("main.ba", mainSrc);
        List<BabbleScriptEngine.HirProgramModule> mods =
                engine.compileProgramToHir(source, "main.ba", target);
        return mods.get(0).hir();
    }

    private static int findMethodMaxLocals(CompiledBabbleScript cbs, String fnName) {
        for (byte[] bytes : cbs.getClasses().values()) {
            ClassNode cn = new ClassNode();
            new ClassReader(bytes).accept(cn, 0);
            for (MethodNode mn : cn.methods) {
                if (mn.name.endsWith("$" + fnName + "$spec")) {
                    return mn.maxLocals;
                }
            }
        }
        throw new AssertionError("No $spec method found for " + fnName);
    }

    private static Map<String, String> extractTopDefs(String source) {
        Map<String, String> defs = new LinkedHashMap<>();
        for (String chunk : TOP_DEF_HEADER.split(source)) {
            Matcher m = DEF_NAME.matcher(chunk);
            if (m.find()) {
                defs.put(m.group(1), chunk.trim());
            }
        }
        return defs;
    }

    private static String buildRunnableSource(String code, Map<String, String> inheritedDefs) {
        String own = buildProgram(code, inheritedDefs);
        return code.contains("expensivePureCheck") || code.contains("isExpensive")
                ? SHARED_STUBS + "\n\n" + own
                : own;
    }

    /** {@code code} preceded by the {@code inheritedDefs} it uses but does not define. */
    private static String buildProgram(String code, Map<String, String> inheritedDefs) {
        List<String> parts = new ArrayList<>();
        if (!inheritedDefs.isEmpty()) {
            Map<String, String> ownDefs = extractTopDefs(code);
            Set<String> needed = new LinkedHashSet<>();
            boolean progress = true;
            while (progress) {
                progress = false;
                StringBuilder hay = new StringBuilder(code);
                for (String n : needed) {
                    hay.append('\n').append(inheritedDefs.get(n));
                }
                for (String name : inheritedDefs.keySet()) {
                    if (!ownDefs.containsKey(name)
                            && !needed.contains(name)
                            && Pattern.compile("\\b" + Pattern.quote(name) + "\\b")
                                    .matcher(hay)
                                    .find()) {
                        needed.add(name);
                        progress = true;
                    }
                }
            }
            for (String name : inheritedDefs.keySet()) {
                if (needed.contains(name)) {
                    parts.add(inheritedDefs.get(name));
                }
            }
        }
        parts.add(code);
        return String.join("\n\n", parts) + "\n";
    }
}
