package org.babblelang.tests;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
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
 *   <li>The document describes the exhibits and links to their code: its directory deep-links each
 *       exhibit to its case, its links and anchors resolve, and it fences no Babble code.
 *   <li>Every exhibit links to a {@code .batest.md} case named {@code <id> — <title>}, anchored
 *       {@code <a id="<id>"></a>} and linking back, whose program is the exhibit's {@code Before}
 *       and whose {@code babble equivalent} block ({@code BIP029-D12}) is its {@code After}, or,
 *       for a representation or backend exhibit, to a case {@code <id> — After} as well; every zoo
 *       case is linked, and every program formatter-clean. The specs run them in every mode, with
 *       {@code HirVerifier} and ASM {@code CheckClassAdapter}, and check the equivalences and HIR
 *       goldens.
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

    private static final String VEC2_MODULE =
            "export def Vec2 = record (x: double, y: double) (\n"
                    + "    def dot = fn (o: Vec2): double -> (this.x * o.x + this.y * o.y)\n"
                    + ")\n";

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

    /**
     * An exhibit of the document with the programs of its spec: {@code before} is the case's,
     * {@code after} that of its equivalence or {@code <id> — After} case (with the {@code Before}
     * definitions it uses), and {@code preamble} the spec file's.
     */
    record ZooExhibit(
            String id,
            String title,
            String link,
            String afterLink,
            Path spec,
            String preamble,
            BatestFile.BatestCase testCase,
            BatestFile.BatestCase afterCase) {
        String before() {
            return testCase.code();
        }

        String after() {
            return afterCase != null
                    ? afterCase.code()
                    : testCase.equivalences().isEmpty()
                            ? null
                            : testCase.equivalences().get(0).code();
        }

        /** {@code code} as its spec compiles it, after the file's preamble. */
        String runnable(String code) {
            return preamble.isEmpty() ? code + "\n" : preamble + "\n" + code + "\n";
        }

        @Override
        public String toString() {
            return id + " — " + title;
        }
    }

    private static final Pattern EXHIBIT_HEADING =
            Pattern.compile("^### (Z\\d+\\.\\d+|Showcase [AB]) — (.+)$");
    private static final Pattern SPEC_LINK =
            Pattern.compile("\\]\\((\\.\\./\\.\\./src/test/batest/zoo/[^)#]+)#([^)]+)\\)");

    static String anchor(String id) {
        return id.replace(' ', '-');
    }

    /** The exhibits of the document, in its order, each resolved through its spec link. */
    static List<ZooExhibit> zooExhibits() throws IOException {
        List<String> lines = Files.readAllLines(ZOO_DOC);
        Path docDir = ZOO_DOC.toAbsolutePath().getParent();
        Map<Path, BatestFile> specs = new HashMap<>();
        List<ZooExhibit> exhibits = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            Matcher h = EXHIBIT_HEADING.matcher(lines.get(i));
            if (!h.matches()) {
                continue;
            }
            String id = h.group(1);
            String title = h.group(2);
            String linkLine = null;
            for (int k = i + 1; k < lines.size() && !lines.get(k).startsWith("#"); k++) {
                if (lines.get(k).startsWith("**Before / After:**")) {
                    linkLine = lines.get(k);
                    break;
                }
            }
            Assertions.assertNotNull(linkLine, id + ": no **Before / After:** link in BIP045");
            Matcher lm = SPEC_LINK.matcher(linkLine);
            Assertions.assertTrue(lm.find(), id + ": malformed spec link: " + linkLine);
            Path spec = docDir.resolve(lm.group(1)).normalize();
            String link = lm.group(2);
            String afterLink = lm.find() ? lm.group(2) : null;
            BatestFile file =
                    specs.computeIfAbsent(
                            spec,
                            p -> {
                                try {
                                    return BatestParser.parse(
                                            p,
                                            BatestTestCase.BATEST_ROOT
                                                    .toAbsolutePath()
                                                    .relativize(p)
                                                    .toString()
                                                    .replace('\\', '/'));
                                } catch (IOException e) {
                                    throw new java.io.UncheckedIOException(e);
                                }
                            });
            BatestFile.BatestCase testCase = findCase(file, id + " — " + title);
            BatestFile.BatestCase afterCase =
                    afterLink != null ? findCase(file, id + " — After") : null;
            exhibits.add(
                    new ZooExhibit(
                            id,
                            title,
                            link,
                            afterLink,
                            spec,
                            file.preamble(),
                            testCase,
                            afterCase));
        }
        return exhibits;
    }

    private static BatestFile.BatestCase findCase(BatestFile file, String name) {
        return file.cases().stream()
                .filter(c -> c.name().equals(name))
                .findFirst()
                .orElseThrow(() ->
                        new AssertionError("No case '" + name + "' in " + file.relativePath()));
    }

    // ------------------------------------------------------------------ 1. Doc structure & hygiene

    @Test
    public void testZooStructureLinksAndCodeFences() throws IOException {
        String text = Files.readString(ZOO_DOC);
        List<ZooExhibit> exhibits = zooExhibits();
        Assertions.assertEquals(
                52, exhibits.size(), "Expected 50 numbered exhibits + 2 showcases in BIP045");

        // Directory rows link each ID to its description and each name to its spec's case
        Map<String, String> specLinks = new HashMap<>();
        for (ZooExhibit e : exhibits) {
            specLinks.put(
                    e.id(),
                    "../../"
                            + BatestTestCase.BATEST_ROOT
                                    .resolve("zoo")
                                    .resolve(e.spec().getFileName())
                                    .toString()
                                    .replace('\\', '/')
                            + "#"
                            + anchor(e.id()));
        }
        List<String> tableIds = new ArrayList<>();
        Matcher tm =
                Pattern.compile(
                                "(?m)^\\|\\s*\\[\\*\\*(Z\\d+\\.\\d+)\\*\\*\\]\\(#(Z\\d+\\.\\d+)\\)"
                                        + "\\s*\\|\\s*\\[[^\\]]+\\]\\(([^)]+)\\)\\s*\\|")
                        .matcher(text);
        while (tm.find()) {
            String id = tm.group(1);
            Assertions.assertEquals(
                    id, tm.group(2), "Master Zoo Directory link target must match ID: " + id);
            Assertions.assertEquals(
                    specLinks.get(id),
                    tm.group(3),
                    "Master Zoo Directory must deep-link " + id + " to its spec");
            tableIds.add(id);
        }
        List<String> headingIds =
                exhibits.stream().map(ZooExhibit::id).filter(id -> id.startsWith("Z")).toList();
        Assertions.assertEquals(
                tableIds, headingIds, "Master Zoo Directory IDs must match exhibit headings");
        for (ZooExhibit e : exhibits) {
            Assertions.assertTrue(
                    text.contains("<a id=\"" + anchor(e.id()) + "\"></a>"),
                    "Missing <a id=\"" + anchor(e.id()) + "\"></a> anchor in BIP045");
        }

        // The specs own the code: only mermaid diagrams are fenced (BIP045-I1)
        Matcher fm = Pattern.compile("(?m)^```(\\w*)").matcher(text);
        while (fm.find()) {
            String lang = fm.group(1);
            Assertions.assertTrue(
                    lang.isEmpty() || "mermaid".equals(lang),
                    "Unexpected code fence language in BIP045 (exhibits link to their spec): "
                            + lang);
        }

        // All relative markdown links must resolve to existing files, and spec links to anchors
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
            if (filePart.endsWith(".batest.md") && link.contains("#")) {
                String id = link.substring(link.indexOf('#') + 1);
                Assertions.assertTrue(
                        Pattern.compile("(?m)^<a id=\"" + Pattern.quote(id) + "\"></a>\n## ")
                                .matcher(Files.readString(resolved))
                                .find(),
                        "No case anchored <a id=\"" + id + "\"></a> for BIP045 link " + link);
            }
        }
    }

    // ------------------------------------------------------------------ 2. Exhibits link to specs

    @Test
    public void testEveryExhibitLinksToItsSpec() throws Exception {
        Set<String> linked = new LinkedHashSet<>();
        for (ZooExhibit e : zooExhibits()) {
            String name = e.toString();
            Assertions.assertEquals(anchor(e.id()), e.link(), name + ": link to its own anchor");
            assertFormatterClean(name + " Before", e.before());
            String spec = Files.readString(e.spec());
            Assertions.assertTrue(
                    spec.contains("bip045_the-optimization-zoo.md#" + anchor(e.id()) + ")"),
                    name + ": its case must link back to BIP045");
            linked.add(e.spec().getFileName() + " " + name);
            if (REPRESENTATION_EXHIBITS.contains(e.id())) {
                Assertions.assertEquals(
                        anchor(e.id()) + "-After", e.afterLink(), name + ": link its After case");
                Assertions.assertEquals(
                        List.of(), e.testCase().equivalences(), name + ": unexpected equivalence");
                linked.add(e.spec().getFileName() + " " + e.id() + " — After");
            } else {
                Assertions.assertNull(e.afterLink(), name + ": unexpected After link");
                Assertions.assertEquals(
                        1,
                        e.testCase().equivalences().size(),
                        name + ": expected one babble equivalent block");
                Assertions.assertTrue(
                        e.testCase().equivalences().get(0).appliesTo(2),
                        name + ": the equivalence skips -O2");
            }
            assertFormatterClean(name + " After", e.after());
        }
        Set<String> cases = new LinkedHashSet<>();
        try (Stream<Path> walk = Files.walk(ZOO_SPECS)) {
            for (Path p : walk.filter(BatestTestCase::isBatestFile).sorted().toList()) {
                String rel = BatestTestCase.BATEST_ROOT.relativize(p).toString().replace('\\', '/');
                for (BatestFile.BatestCase c : BatestParser.parse(p, rel).cases()) {
                    cases.add(p.getFileName() + " " + c.name());
                }
            }
        }
        Assertions.assertEquals(
                new java.util.TreeSet<>(linked),
                new java.util.TreeSet<>(cases),
                "Every zoo case must be an exhibit BIP045 links to");
    }

    /**
     * Each enclosure's spec opens (under its title) and closes with the same navigation line: the
     * previous enclosure, BIP045, and the next one, in the document's order.
     */
    @Test
    public void testEnclosuresLinkToTheirNeighbours() throws Exception {
        List<Path> files = new ArrayList<>();
        for (ZooExhibit e : zooExhibits()) {
            if (!files.contains(e.spec())) {
                files.add(e.spec());
            }
        }
        try (Stream<Path> walk = Files.walk(ZOO_SPECS)) {
            Assertions.assertEquals(
                    walk.filter(BatestTestCase::isBatestFile).count(),
                    files.size(),
                    "Every zoo spec must hold exhibits of BIP045");
        }
        List<String> titles = new ArrayList<>();
        for (Path f : files) {
            String first = Files.readAllLines(f).get(0);
            Assertions.assertTrue(first.startsWith("# BIP045 zoo: "), f + ": title");
            titles.add(first.substring("# BIP045 zoo: ".length()));
        }
        for (int i = 0; i < files.size(); i++) {
            List<String> parts = new ArrayList<>();
            if (i > 0) {
                parts.add("[← " + titles.get(i - 1) + "](" + files.get(i - 1).getFileName() + ")");
            }
            parts.add("[BIP045](../../../../docs/design/bip045_the-optimization-zoo.md)");
            if (i < files.size() - 1) {
                parts.add("[" + titles.get(i + 1) + " →](" + files.get(i + 1).getFileName() + ")");
            }
            String nav = String.join(" · ", parts);
            List<String> lines = Files.readAllLines(files.get(i));
            Assertions.assertEquals(
                    nav, lines.get(2), files.get(i) + ": navigation under the title");
            Assertions.assertEquals(
                    nav, lines.get(lines.size() - 1), files.get(i) + ": navigation at the end");
        }
    }

    // ------------------------------------------------------------------ 3. Java-only checks

    static List<String> javaOnlyExhibits() {
        return List.of("Z5.2", "Z9.6", "Z9.7", "Z9.8");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("javaOnlyExhibits")
    public void testJavaOnlyExhibits(String id) throws Exception {
        ZooExhibit pair =
                zooExhibits().stream().filter(p -> p.id().equals(id)).findFirst().orElseThrow();
        String beforeSrc = pair.runnable(pair.before());
        switch (id) {
            case "Z5.2" -> {
                // babblec compiles the program at once, which inlines across modules: the
                // equivalence of BIP029-D12, on a whole program rather than a script.
                String afterSrc = pair.runnable(pair.after());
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
        for (ZooExhibit pair : zooExhibits()) {
            String sample = pair.runnable(pair.before());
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
}
