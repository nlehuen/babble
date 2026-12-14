package org.babblelang.bench;

import java.io.InputStream;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.script.CompiledScript;
import javax.script.ScriptContext;
import javax.script.ScriptEngine;
import javax.script.SimpleBindings;
import javax.script.SimpleScriptContext;
import org.babblelang.compiler.AotRequest;
import org.babblelang.compiler.BabbleCompiler;
import org.babblelang.compiler.Babblec;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.FileModuleSource;
import org.babblelang.engine.ModuleSource;
import org.babblelang.engine.TypeCheckException;

/**
 * A plain warm-up and timing harness comparing interpret, compile -O0, compile -O1 and compile -O2
 * (BIP001 §11, BIP014). Not a test: run its main method from the repository root, with the test
 * class path (it imports the modules of {@code examples/raytracer}).
 *
 * <p>Arguments: an optional filter on the benchmark names, then optionally the modes to run, among
 * {@code interpret}, {@code O0}, {@code O1} and {@code O2} (all of them by default); a mode left
 * out prints {@code -}.
 *
 * <p>The modes of one run share a JVM, so a mode profits from what the earlier ones warmed up (the
 * runtime's classes, the compiler's): to compare two levels closely, run each in a JVM of its own,
 * several times, with a fixed heap ({@code -Xms1g -Xmx1g -XX:+UseParallelGC}, as the test suite
 * runs), for example {@code Benchmarks argon O1} then {@code Benchmarks argon O2}. The argon rows
 * are what the whole ray tracer costs at a level: its render, and compiling its modules before the
 * first pixel.
 */
public final class Benchmarks {
    private static final int WARMUP = 50;
    private static final int RUNS = 20;

    /**
     * A small render of the unified ray tracer's cover scene (its 480 marbles behind the BVH, a 64
     * x 36 image at 4 samples per pixel): interface dispatch, records, closures and the numeric
     * kernels of {@code std/math} together, as in the full render. Its imports resolve against
     * {@link #ARGON_FILE}.
     */
    private static final String ARGON =
            """
            def Rng = import("std/sys").Lcg32
            def core = import("core/core.ba")
            def cover = import("scenes/weekend_cover.ba")
            def run = fn (): double -> (
                def scene: core.Scene = cover.build(imageWidth: 64, samplesPerPixel: 4, maxDepth: 12, gridRadius: 11, seed: 2026)
                def cam = scene.camera
                var sum: double = 0.0
                for j in 0..<cam.imageHeight then (
                    def rng = Rng.forRow(scene.defaultSeed, j)
                    for i in 0..<cam.imageWidth then (
                        def c: core.Vec3 = cam.renderPixel(i, j, scene.world, rng)
                        sum += c.x + c.y + c.z
                    )
                )
                sum
            )
            run()
            """;

    private static final Path ARGON_FILE =
            org.babblelang.tests.RepoPaths.resolve("examples/raytracer/benchmark.ba");

    private static final Path ARGON_MAIN =
            org.babblelang.tests.RepoPaths.resolve("examples/raytracer/raytracer_ppm.ba");
    private static final Path BABBLEBABBLE_MAIN =
            org.babblelang.tests.RepoPaths.resolve(
                    "examples/babblebabble/src/main/babble/babblebabble/api.ba");
    private static final Path BABBLEBABBLE_BENCH_FILE =
            org.babblelang.tests.RepoPaths.resolve(
                    "examples/babblebabble/src/main/babble/babblebabble/benchmark.ba");
    private static final String BABBLEBABBLE_EVAL =
            """
            def api = import("api.ba")
            def guest = "def fib = fn (n: int): int -> (if n <= 1 then (n) else (recurse(n - 1) + recurse(n - 2)))\\n" +
                "def Point = record (x: int, y: int) (def sum = fn (): int -> (this.x + this.y))\\n" +
                "var acc = 0\\n" +
                "for i in 1..20 then (acc += match Point(i, i * 2) case is Point(def a, def b) then (a + b) else (0))\\n" +
                "fib(16) + acc"
            def res = api.run(guest)
            assert(res.ok)
            api.asIntVal(res.value)
            """;
    private static final String BABBLEBABBLE_PARSE =
            """
            def api = import("api.ba")
            def snippet = "def f = fn (x: int, y: int = 1): int -> (match x case 1..10 then (x * y + 2) else (x - y))\\n"
            var src = ""
            var i = 0
            while i < 20 then (src = src + snippet; i += 1)
            def pr = api.parseFile(src)
            assert(pr.error == null)
            pr.file!.exprs.size()
            """;
    private static final Path ZSTD_MAIN =
            org.babblelang.tests.RepoPaths.resolve("babble-zstd/src/main/babble/zstd/zstd.ba");
    private static final Path ZSTD_BENCH_FILE =
            org.babblelang.tests.RepoPaths.resolve("babble-zstd/src/main/babble/zstd/benchmark.ba");
    private static final String ZSTD_ROUNDTRIP =
            """
            def zstd = import("zstd.ba")
            def data = array of byte(32768)
            for i in 0..<data.size() then (
                data.set(i, byte(((i * 37 + (i >> 5)) << 24) >> 24))
            )
            def frame = zstd.compress(data, level: 3, checksum: true)
            def out = zstd.decompress(frame)
            assert(out.size() == data.size())
            frame.size()
            """;
    private static final int COMPILE_WARMUP = 10;
    private static final int COMPILE_RUNS = 10;

    /**
     * A benchmark: its script, the file it is named as (for its imports) or null, whether to
     * interpret it, and whether to time compiling the program of {@code file} (its main module and
     * every module it imports, each time in a new engine, as {@code -compile} does) rather than
     * running {@code script}.
     */
    private record Bench(String script, Path file, boolean interpret, boolean compileOnly) {
        Bench(String script) {
            this(script, null, true, false);
        }
    }

    private static final String STACK_SOURCE =
            """
            ;;(
                Implementation of a simple LIFO stack
            ;;)
            def Node of T = class (def value: T, def next: (Node of T)?) ()

            def Stack of T = class () (
                var size = 0
                var head: (Node of T)? = null

                def push = fn mut (a: shared T) -> (
                    this.size = this.size + 1
                    this.head = Node(a, this.head)
                )

                def first = fn (): T? -> (
                    def head = this.head
                    if head == null then (
                        null
                    ) else (
                        head.value
                    )
                )

                def pop = fn mut (): T? -> (
                    def head = this.head
                    if head == null then (
                        null
                    ) else (
                        def result = head.value
                        this.head = head.next
                        this.size = this.size - 1
                        result
                    )
                )

                ;;(
                    A recursive method: "recurse" evaluates to the method bound to the
                    receiver, so that "this" still designates it in the recursive call.
                ;;)
                def clear = fn mut () -> (
                    if this.head == null then (
                        this.size
                    ) else (
                        this.pop()
                        recurse()
                    )
                )

                def join = fn (sep = " ") -> (
                    var current = this.head
                    var result = ""
                    var first = true

                    while current then (
                        if first then (
                            first = false
                        ) else (
                            result = result + sep
                        )

                        result = result + current.value
                        current = current.next
                    )

                    result
                )
            )

            def create of T = fn (): mut unique Stack of T -> (Stack())
            """;

    private Benchmarks() {}

    public static void main(String[] args) throws Exception {
        Map<String, String> scripts = new LinkedHashMap<>();
        Map<String, Bench> benches = new LinkedHashMap<>();
        scripts.put(
                "fib(25): calls and arithmetic",
                "def fib = fn (n: int): int -> ( if n < 2 then ( n ) else ( fib(n - 1) + fib(n - 2) ) ); fib(25)");
        scripts.put(
                "while loop: locals and while",
                "def loop = fn (n: int): int -> ( var i = 0; var s = 0; while i < n then ( s = s + i; i = i + 1 ); s ); loop(300000)");
        scripts.put(
                "tail-recursive sum: self tail calls (BIP024)",
                "def sum = fn (n: int, acc: int): int -> ( if n == 0 then ( acc ) else ( sum(n - 1, acc + n) ) ); sum(300000, 0)");
        scripts.put(
                "Counter.ba closure: captured variables",
                "def counter = fn () -> ( var c = 0; fn () -> ( c = c + 1 ) ); def c = counter(); var i = 0\n"
                        + "while i < 200000 then ( c(); i = i + 1 ); c()");
        scripts.put(
                "Stack.ba push/pop: objects and methods",
                STACK_SOURCE
                        + "def l: mut Stack of int = create(); var i = 0\n"
                        + "while i < 20000 then ( l.push(i); i = i + 1 )\n"
                        + "while l.size > 0 then ( l.pop() )");
        scripts.put(
                "ArrayList add/get: Java interop",
                "def l: mut java.util.ArrayList of int = java.util.ArrayList(); var i = 0; while i < 20000 then ( l.add(i); i = i + 1 )\n"
                        + "var s = 0; i = 0; while i < 20000 then ( s = s + l.get(i); i = i + 1 ); s");
        // BIP014 optimizer microbenchmarks
        scripts.put(
                "opt: const fold + dead branch + algebraic",
                "def f = fn (n: int): int -> (\n"
                        + "    def k = (2 + 3) * (10 - 4)\n"
                        + "    var i = 0\n"
                        + "    var s = 0\n"
                        + "    while i < n then (\n"
                        + "        def d = if true then ( (i * 1 + 0) + k ) else ( i * 999 )\n"
                        + "        s = s + d\n"
                        + "        i = i + 1\n"
                        + "    )\n"
                        + "    s\n"
                        + ")\n"
                        + "f(300000)");
        scripts.put(
                "opt: small helper inlining",
                "def sq = fn (x: int): int -> ( x * x )\n"
                        + "def inc = fn (x: int): int -> ( x + 1 )\n"
                        + "def run = fn (n: int): int -> (\n"
                        + "    var i = 0\n"
                        + "    var s = 0\n"
                        + "    while i < n then (\n"
                        + "        s = s + sq(inc(i))\n"
                        + "        i = i + 1\n"
                        + "    )\n"
                        + "    s\n"
                        + ")\n"
                        + "run(300000)");
        scripts.put(
                "opt: loop-invariant pure call (LICM)",
                "axiom java.lang.Math.sqrt: fn pure nothrow\n"
                        + "axiom java.lang.Math.sin: fn pure nothrow\n"
                        + "def heavy = fn (x: double): double -> ( java.lang.Math.sqrt(x * x + 1.0) + java.lang.Math.sin(x) )\n"
                        + "def run = fn (n: int, a: double): double -> (\n"
                        + "    var i = 0\n"
                        + "    var s = 0.0\n"
                        + "    while i < n then (\n"
                        + "        s = s + heavy(a) + double(i)\n"
                        + "        i = i + 1\n"
                        + "    )\n"
                        + "    s\n"
                        + ")\n"
                        + "run(200000, 1.5)");
        scripts.put(
                "opt: record Vec3 dot loop",
                "def Vec3 = record (x: double, y: double, z: double) (\n"
                        + "    def plus = fn (o: Vec3): Vec3 -> ( Vec3(this.x + o.x, this.y + o.y, this.z + o.z) )\n"
                        + "    def dot = fn (o: Vec3): double -> ( this.x * o.x + this.y * o.y + this.z * o.z )\n"
                        + ")\n"
                        + "def run = fn (n: int): double -> (\n"
                        + "    def a = Vec3(1.0, 2.0, 3.0)\n"
                        + "    def b = Vec3(0.5, -0.25, 0.125)\n"
                        + "    var i = 0\n"
                        + "    var s = 0.0\n"
                        + "    while i < n then (\n"
                        + "        def c = a + b\n"
                        + "        s = s + c.dot(a)\n"
                        + "        i = i + 1\n"
                        + "    )\n"
                        + "    s\n"
                        + ")\n"
                        + "run(200000)");
        scripts.put(
                "mir: header LICM + GVN/CSE + predicate reorder",
                "def slow = fn nothrow (x: double): bool -> (\n"
                        + "    java.lang.Math.sin(x) + java.lang.Math.cos(x) > 0.0\n"
                        + ")\n"
                        + "def run = fn (a: int, b: int, x: double): double -> (\n"
                        + "    var i = 0\n"
                        + "    var s = 0.0\n"
                        + "    while i < a * b + 10000 then (\n"
                        + "        def t = java.lang.Math.abs(java.lang.Math.abs(x))\n"
                        + "        if slow(x + i * 1.0) and (i < 10) then ( s = s + t )\n"
                        + "        i = i + 1\n"
                        + "    )\n"
                        + "    s\n"
                        + ")\n"
                        + "run(40, 1000, -2.5)");
        scripts.put(
                "mir: typedCall primitive return",
                "def stepA = fn (x: double): double -> ( if x > 100.0 then ( x * 0.25 + 1.0 ) else ( x * 0.5 + 1.5 ) )\n"
                        + "def stepB = fn (x: double): double -> ( if x > 100.0 then ( x * 0.2 + 2.0 ) else ( x * 0.4 + 2.5 ) )\n"
                        + "def run = fn (n: int, a: fn (double): double, b: fn (double): double): double -> (\n"
                        + "    if n <= 0 then ( return 0.0 )\n"
                        + "    var i = 0\n"
                        + "    var odd = false\n"
                        + "    var acc = 1.0\n"
                        + "    while i < n then (\n"
                        + "        odd = not odd\n"
                        + "        def f: fn (double): double = if odd then ( a ) else ( b )\n"
                        + "        acc = f(acc) + f(acc + 0.25)\n"
                        + "        i = i + 1\n"
                        + "    )\n"
                        + "    acc\n"
                        + ")\n"
                        + "run(100000, stepA, stepB) + run(100000, stepB, stepA)");
        scripts.put(
                "mir: branch-heavy math & AABB slab loop",
                "def sqrt = fn (x: double): double -> (\n"
                        + "    if x <= 0.0 then ( return 0.0 )\n"
                        + "    var g = if x > 1.0 then ( x * 0.5 ) else ( 1.0 )\n"
                        + "    while g * g > x * 16.0 then ( g = g * 0.25 )\n"
                        + "    while g * g * 16.0 < x then ( g = g * 4.0 )\n"
                        + "    var i = 0\n"
                        + "    while i < 10 then (\n"
                        + "        g = 0.5 * (g + x / g)\n"
                        + "        i = i + 1\n"
                        + "    )\n"
                        + "    g\n"
                        + ")\n"
                        + "def slab = fn (ox: double, dx: double, minX: double, maxX: double, tMin0: double, tMax0: double): bool -> (\n"
                        + "    var tMin = tMin0\n"
                        + "    var tMax = tMax0\n"
                        + "    def inv = 1.0 / dx\n"
                        + "    var t0 = (minX - ox) * inv\n"
                        + "    var t1 = (maxX - ox) * inv\n"
                        + "    if inv < 0.0 then ( def tmp = t0; t0 = t1; t1 = tmp )\n"
                        + "    if t0 > tMin then ( tMin = t0 )\n"
                        + "    if t1 < tMax then ( tMax = t1 )\n"
                        + "    tMax > tMin\n"
                        + ")\n"
                        + "def run = fn (n: int): double -> (\n"
                        + "    var i = 0\n"
                        + "    var s = 0.0\n"
                        + "    while i < n then (\n"
                        + "        def x = 1.0 + (i - int(i / 17) * 17) * 0.37\n"
                        + "        if slab(0.0, x, 0.5, 4.0, 0.001, 100.0) then ( s = s + sqrt(x) )\n"
                        + "        i = i + 1\n"
                        + "    )\n"
                        + "    s\n"
                        + ")\n"
                        + "run(3000) + run(3000)");
        scripts.put(
                "mir: BVH-style interface dispatch",
                "def Interval = record (min: double, max: double) ()\n"
                        + "def Box = record (lo: double, hi: double) (\n"
                        + "    def hit = fn (x: double, rayT: Interval): bool -> (\n"
                        + "        x >= this.lo and x <= this.hi and rayT.max > rayT.min\n"
                        + "    )\n"
                        + ")\n"
                        + "def Hit = record (t: double) ()\n"
                        + "def Hittable = interface ( def hit: fn (x: double, rayT: Interval): Hit? )\n"
                        + "def Leaf = class (def pos: double, def dist: double) implements Hittable (\n"
                        + "    def hit = fn (x: double, rayT: Interval): Hit? -> (\n"
                        + "        if x >= this.pos - 1.0 and x <= this.pos + 1.0 and this.dist > rayT.min and this.dist < rayT.max then (\n"
                        + "            Hit(this.dist)\n"
                        + "        ) else ( null )\n"
                        + "    )\n"
                        + ")\n"
                        + "def Node = class (def left: Hittable, def right: Hittable, def bbox: Box) implements Hittable (\n"
                        + "    def hit = fn (x: double, rayT: Interval): Hit? -> (\n"
                        + "        if not this.bbox.hit(x, rayT) then ( return null )\n"
                        + "        def hitLeft: Hit? = this.left.hit(x, rayT)\n"
                        + "        def rightT: Interval = if hitLeft != null then ( Interval(rayT.min, hitLeft.t) ) else ( rayT )\n"
                        + "        def hitRight: Hit? = this.right.hit(x, rightT)\n"
                        + "        if hitRight != null then ( hitRight ) else ( hitLeft )\n"
                        + "    )\n"
                        + ")\n"
                        + "def build = fn (lo: int, hi: int): shared Hittable -> (\n"
                        + "    if lo == hi then ( Leaf(lo * 1.0, 1.0 + (lo - int(lo / 7) * 7) * 0.5) )\n"
                        + "    else (\n"
                        + "        def mid = int((lo + hi) / 2)\n"
                        + "        Node(build(lo, mid), build(mid + 1, hi), Box(lo * 1.0 - 1.0, hi * 1.0 + 1.0))\n"
                        + "    )\n"
                        + ")\n"
                        + "def run = fn (n: int): double -> (\n"
                        + "    def root: Hittable = build(0, 31)\n"
                        + "    def rayT = Interval(0.001, 100.0)\n"
                        + "    var i = 0\n"
                        + "    var s = 0.0\n"
                        + "    while i < n then (\n"
                        + "        def h = root.hit((i - int(i / 32) * 32) * 1.0, rayT)\n"
                        + "        if h != null then ( s = s + h.t )\n"
                        + "        i = i + 1\n"
                        + "    )\n"
                        + "    s\n"
                        + ")\n"
                        + "run(1500) + run(1500)");

        scripts.forEach((name, script) -> benches.put(name, new Bench(script)));
        // BIP042 E-graph pipeline fusion, monotone range clamping & associative pairwise fold
        benches.put(
                "pipeline: fused map+filter+reduce & associative fold",
                new Bench(
                        "def encode = fn axiom pure nothrow monotone injective (x: int): double -> (\n"
                                + "    def r = x * 10.0 + 5.0\n"
                                + "    return r\n"
                                + "    r\n"
                                + ")\n"
                                + "def combineMax = fn axiom pure nothrow associative (a: int, b: int): int -> (\n"
                                + "    def r = if a > b then ( a ) else ( b )\n"
                                + "    return r\n"
                                + "    r\n"
                                + ")\n"
                                + "def run = fn (n: int): double -> (\n"
                                + "    def evens = list of int ()\n"
                                + "    for x in 0..<n then ( if x mod 2 == 0 then ( evens.add(x) ) )\n"
                                + "    def mapped = list of int ()\n"
                                + "    for y in evens then ( mapped.add(y * 3 + 1) )\n"
                                + "    var s1 = 0\n"
                                + "    for z in mapped then ( s1 += z )\n"
                                + "    def scores = list of double ()\n"
                                + "    for x in 0..n then ( scores.add(encode(x)) )\n"
                                + "    var s2 = 0.0\n"
                                + "    for sc in scores then ( if sc <= encode(50) then ( s2 += sc ) )\n"
                                + "    var best = -1\n"
                                + "    for i in 0..<n then ( best = combineMax(best, i) )\n"
                                + "    double(s1) + s2 + double(best)\n"
                                + ")\n"
                                + "run(50000)",
                        null,
                        false,
                        false));
        // Too slow to interpret 70 times: compiled modes only.
        benches.put(
                "argon ray tracer: 64x36, 4 samples per pixel",
                new Bench(ARGON, ARGON_FILE, false, false));
        // What -O2 costs before the first pixel: the analysis and the passes of its modules.
        benches.put(
                "argon ray tracer: compile its modules", new Bench(null, ARGON_MAIN, false, true));
        // Self-hosted portable interpreter (BIP035-I5 / M4): parser, evaluator, and full compile.
        benches.put(
                "babblebabble: parse 20 functions",
                new Bench(BABBLEBABBLE_PARSE, BABBLEBABBLE_BENCH_FILE, false, false));
        benches.put(
                "babblebabble: eval fib(16) + match",
                new Bench(BABBLEBABBLE_EVAL, BABBLEBABBLE_BENCH_FILE, false, false));
        benches.put(
                "babblebabble: compile its modules",
                new Bench(null, BABBLEBABBLE_MAIN, false, true));
        // Pure-Babble RFC 8878 Zstandard codec (BIP060 / BIP064): L3 roundtrip + full compile.
        benches.put(
                "babble-zstd: L3 compress + decompress 32 KiB",
                new Bench(ZSTD_ROUNDTRIP, ZSTD_BENCH_FILE, false, false));
        benches.put("babble-zstd: compile its modules", new Bench(null, ZSTD_MAIN, false, true));

        String filter = args.length > 0 ? args[0] : "";
        List<String> modes =
                args.length > 1
                        ? Arrays.asList(args).subList(1, args.length)
                        : List.of("interpret", "O0", "O1", "O2");
        boolean showNative =
                modes.contains("native-O1")
                        || modes.contains("native-O2")
                        || modes.contains("native-v3");
        if (showNative) {
            System.out.println(
                    "| Benchmark | interpret (ms) | -O0 (ms) | -O1 (ms) | -O2 (ms) | native-O1 (ms)"
                            + " | native-O2 (ms) | native-v3 (ms) | JVM-O2/native-v3 |");
            System.out.println("|---|---:|---:|---:|---:|---:|---:|---:|---:|");
        } else {
            System.out.println(
                    "| Benchmark | interpret (ms) | -O0 (ms) | -O1 (ms) | -O2 (ms) | -O2/-O0 |"
                            + " -O2/-O1 |");
            System.out.println("|---|---:|---:|---:|---:|---:|---:|");
        }
        for (Map.Entry<String, Bench> entry : benches.entrySet()) {
            if (!filter.isEmpty() && !entry.getKey().contains(filter)) {
                continue;
            }
            Bench bench = entry.getValue();
            double interpreted =
                    bench.interpret() && modes.contains("interpret")
                            ? time("interpret", 0, bench)
                            : Double.NaN;
            double opt0 = modes.contains("O0") ? time("compile", 0, bench) : Double.NaN;
            double opt1 = modes.contains("O1") ? time("compile", 1, bench) : Double.NaN;
            double opt2 = modes.contains("O2") ? time("compile", 2, bench) : Double.NaN;
            if (showNative) {
                double nat1 =
                        modes.contains("native-O1") ? timeNative(1, "baseline", bench) : Double.NaN;
                double nat2 =
                        modes.contains("native-O2") ? timeNative(2, "baseline", bench) : Double.NaN;
                double natV3 =
                        modes.contains("native-v3")
                                ? timeNative(2, "x86-64-v3", bench)
                                : Double.NaN;
                double bestNat = !Double.isNaN(natV3) ? natV3 : nat2;
                System.out.printf(
                        "| %s | %s | %s | %s | %s | %s | %s | %s | %s |%n",
                        entry.getKey(),
                        millis(interpreted),
                        millis(opt0),
                        millis(opt1),
                        millis(opt2),
                        millis(nat1),
                        millis(nat2),
                        millis(natV3),
                        ratio(opt2, bestNat));
            } else {
                System.out.printf(
                        "| %s | %s | %s | %s | %s | %s | %s |%n",
                        entry.getKey(),
                        millis(interpreted),
                        millis(opt0),
                        millis(opt1),
                        millis(opt2),
                        ratio(opt0, opt2),
                        ratio(opt1, opt2));
            }
        }
    }

    private static String millis(double ms) {
        return Double.isNaN(ms) ? "-" : String.format(java.util.Locale.ROOT, "%.2f", ms);
    }

    private static String ratio(double base, double opt2) {
        return Double.isNaN(base) || Double.isNaN(opt2)
                ? "-"
                : String.format(java.util.Locale.ROOT, "%.2fx", base / Math.max(opt2, 1e-6));
    }

    @SuppressWarnings("UnusedVariable") // Prevents JIT dead-code elimination of benchmark results.
    private static volatile Object blackhole;

    /** The median time of an eval, in milliseconds, after warming up. */
    private static double time(String mode, int optLevel, Bench bench) throws Exception {
        if (bench.compileOnly()) {
            return timeCompile(optLevel, bench.file());
        }
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, mode);
        engine.put(BabbleCompiler.OPT_LEVEL, optLevel);
        if (bench.file() != null) {
            engine.getContext()
                    .setAttribute(
                            ScriptEngine.FILENAME,
                            bench.file().toAbsolutePath().normalize().toString(),
                            ScriptContext.ENGINE_SCOPE);
        }
        CompiledScript compiled = engine.compile(bench.script());
        for (int i = 0; i < WARMUP; i++) {
            blackhole = compiled.eval(new SimpleBindings());
        }
        long[] times = new long[RUNS];
        for (int i = 0; i < RUNS; i++) {
            long start = System.nanoTime();
            blackhole = compiled.eval(new SimpleBindings());
            times[i] = System.nanoTime() - start;
        }
        Arrays.sort(times);
        return times[RUNS / 2] / 1e6;
    }

    /**
     * The median time of compiling a program in a new engine, in milliseconds, after warming up.
     */
    private static double timeCompile(int optLevel, Path main) throws Exception {
        Path file = main.toAbsolutePath().normalize();
        ModuleSource source = FileModuleSource.rooted(file.getParent());
        for (int i = 0; i < COMPILE_WARMUP; i++) {
            compileProgram(optLevel, source, file);
        }
        long[] times = new long[COMPILE_RUNS];
        for (int i = 0; i < COMPILE_RUNS; i++) {
            long start = System.nanoTime();
            compileProgram(optLevel, source, file);
            times[i] = System.nanoTime() - start;
        }
        Arrays.sort(times);
        return times[COMPILE_RUNS / 2] / 1e6;
    }

    private static void compileProgram(int optLevel, ModuleSource source, Path file)
            throws Exception {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, "compile");
        engine.put(BabbleCompiler.OPT_LEVEL, optLevel);
        engine.compileProgram(source, file.toString());
    }

    /**
     * Compiles {@code bench} to a native executable ({@code BIP050-I4}) and times {@link #RUNS}
     * steady-state iterations after {@link #WARMUP} warmup iterations using {@code std/time}'s
     * monotonic clock inside the native process (returning {@code NaN} for non-portable JVM-interop
     * benchmarks). For {@code compileOnly} benchmarks, measures median HIR + C++17 emission time.
     */
    private static double timeNative(int optLevel, String cpu, Bench bench) throws Exception {
        Path tmpDir = Files.createTempDirectory("babble-bench-native-");
        try {
            if (bench.compileOnly()) {
                Path main = bench.file().toAbsolutePath().normalize();
                Path root = main.getParent();
                Path outCppDir = tmpDir.resolve("cpp_emit");
                AotRequest.NativeOptions opts =
                        new AotRequest.NativeOptions("host", cpu, "rc", null, null);
                for (int i = 0; i < COMPILE_WARMUP; i++) {
                    Babblec.compileNative(
                            main,
                            root,
                            outCppDir,
                            true,
                            new SimpleScriptContext(),
                            optLevel,
                            false,
                            false,
                            List.of(),
                            null,
                            opts);
                }
                long[] times = new long[COMPILE_RUNS];
                for (int i = 0; i < COMPILE_RUNS; i++) {
                    long t0 = System.nanoTime();
                    Babblec.compileNative(
                            main,
                            root,
                            outCppDir,
                            true,
                            new SimpleScriptContext(),
                            optLevel,
                            false,
                            false,
                            List.of(),
                            null,
                            opts);
                    times[i] = System.nanoTime() - t0;
                }
                Arrays.sort(times);
                return times[COMPILE_RUNS / 2] / 1e6;
            }
            Path root =
                    bench.file() != null
                            ? bench.file().toAbsolutePath().normalize().getParent()
                            : tmpDir;
            Path wrapperScript =
                    bench.file() != null
                            ? root.resolve(".__babble_bench_tmp_" + System.nanoTime() + ".ba")
                            : tmpDir.resolve("bench_main.ba");
            Path outExe = tmpDir.resolve("bench_bin");
            try {
                Files.writeString(
                        wrapperScript,
                        buildNativeBenchHarness(bench.script()),
                        StandardCharsets.UTF_8);
                try {
                    SimpleScriptContext quietCtx = new SimpleScriptContext();
                    quietCtx.setErrorWriter(Writer.nullWriter());
                    Babblec.compileNative(
                            wrapperScript,
                            root,
                            outExe,
                            false,
                            quietCtx,
                            optLevel,
                            false,
                            false,
                            List.of(),
                            null,
                            new AotRequest.NativeOptions("host", cpu, "rc", null, null));
                } catch (TypeCheckException nonPortable) {
                    return Double.NaN;
                }
                byte[] head = Files.readAllBytes(outExe);
                boolean isApe = head.length >= 2 && head[0] == (byte) 'M' && head[1] == (byte) 'Z';
                List<String> cmd = new ArrayList<>();
                if (isApe) {
                    cmd.add("sh");
                }
                cmd.add(outExe.toAbsolutePath().toString());
                Process proc = new ProcessBuilder(cmd).redirectErrorStream(true).start();
                String out;
                try (InputStream in = proc.getInputStream()) {
                    out = new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
                }
                int rc = proc.waitFor();
                if (rc != 0) {
                    throw new IllegalStateException(
                            "Native benchmark failed (exit " + rc + "): " + out);
                }
                String[] lines = out.split("\\R");
                long medianNanos = Long.parseLong(lines[lines.length - 1].trim());
                return medianNanos / 1e6;
            } finally {
                Files.deleteIfExists(wrapperScript);
            }
        } finally {
            try (var walk = Files.walk(tmpDir)) {
                for (Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(p);
                }
            }
        }
    }

    private static String buildNativeBenchHarness(String rawScript) {
        int split = findTopLevelWorkloadOffset(rawScript);
        String topDecls = rawScript.substring(0, split).stripTrailing();
        String workload = rawScript.substring(split).strip();
        StringBuilder sb = new StringBuilder();
        if (!topDecls.isEmpty()) {
            sb.append(topDecls).append('\n');
        }
        sb.append("def __benchClock = import(\"std/time\").clock\n")
                .append("var __benchSink: any? = null\n")
                .append("def __benchOnce = fn io (): any? -> (\n    ")
                .append(workload.replace("\n", "\n    "))
                .append("\n)\n")
                .append("for __w in 0..<")
                .append(WARMUP)
                .append(" then (__benchSink = __benchOnce())\n")
                .append("def __times = (array of long)(")
                .append(RUNS)
                .append(")\n")
                .append("for __r in 0..<")
                .append(RUNS)
                .append(" then (\n")
                .append("    def __t0 = __benchClock.now()\n")
                .append("    __benchSink = __benchOnce()\n")
                .append("    __times.set(__r, __benchClock.now().since(__t0).inNanos())\n")
                .append(")\n")
                .append(
                        "if __benchSink is string and __benchSink == \"__never_blackhole__\" then"
                                + " (println(__benchSink))\n")
                .append("for __i in 1..<")
                .append(RUNS)
                .append(" then (\n")
                .append("    def __key = __times.get(__i)\n")
                .append("    var __j = __i - 1\n")
                .append("    while __j >= 0 and __times.get(__j) > __key then (\n")
                .append("        __times.set(__j + 1, __times.get(__j))\n")
                .append("        __j -= 1\n")
                .append("    )\n")
                .append("    __times.set(__j + 1, __key)\n")
                .append(")\n")
                .append("println(__times.get(")
                .append(RUNS / 2)
                .append("))\n");
        return sb.toString();
    }

    private static int findTopLevelWorkloadOffset(String src) {
        int n = src.length();
        int stmtStart = 0;
        int depth = 0;
        int i = 0;
        while (i < n) {
            char c = src.charAt(i);
            if (c == '"') {
                i++;
                while (i < n && src.charAt(i) != '"') {
                    if (src.charAt(i) == '\\') i++;
                    i++;
                }
                i++;
                continue;
            }
            if (c == ';' && i + 1 < n && src.charAt(i + 1) == ';') {
                if (i + 2 < n && src.charAt(i + 2) == '(') {
                    int blockDepth = 1;
                    i += 3;
                    while (i < n && blockDepth > 0) {
                        if (i + 2 < n
                                && src.charAt(i) == ';'
                                && src.charAt(i + 1) == ';'
                                && src.charAt(i + 2) == '(') {
                            blockDepth++;
                            i += 3;
                        } else if (i + 2 < n
                                && src.charAt(i) == ';'
                                && src.charAt(i + 1) == ';'
                                && src.charAt(i + 2) == ')') {
                            blockDepth--;
                            i += 3;
                        } else {
                            i++;
                        }
                    }
                    continue;
                }
                while (i < n && src.charAt(i) != '\n') i++;
                continue;
            }
            if (c == '(' || c == '{' || c == '[') {
                depth++;
                i++;
                continue;
            }
            if (c == ')' || c == '}' || c == ']') {
                if (depth > 0) depth--;
                i++;
                continue;
            }
            if (depth == 0 && (c == '\n' || c == ';')) {
                String stmt = src.substring(stmtStart, i);
                String stripped = stripLeadingComments(stmt).trim();
                if (!stripped.isEmpty()) {
                    if (stripped.endsWith("+")
                            || stripped.endsWith("=")
                            || stripped.endsWith("->")
                            || stripped.endsWith(",")) {
                        i++;
                        continue;
                    }
                    if (!isHoistableTopDeclaration(stripped)) {
                        return stmtStart;
                    }
                }
                stmtStart = i + 1;
            }
            i++;
        }
        String tail = stripLeadingComments(src.substring(stmtStart)).trim();
        return tail.isEmpty() || isHoistableTopDeclaration(tail) ? n : stmtStart;
    }

    private static String stripLeadingComments(String s) {
        int i = 0;
        int n = s.length();
        while (i < n) {
            while (i < n && Character.isWhitespace(s.charAt(i))) i++;
            if (i + 1 < n && s.charAt(i) == ';' && s.charAt(i + 1) == ';') {
                if (i + 2 < n && s.charAt(i + 2) == '(') {
                    int d = 1;
                    i += 3;
                    while (i < n && d > 0) {
                        if (i + 2 < n
                                && s.charAt(i) == ';'
                                && s.charAt(i + 1) == ';'
                                && s.charAt(i + 2) == '(') {
                            d++;
                            i += 3;
                        } else if (i + 2 < n
                                && s.charAt(i) == ';'
                                && s.charAt(i + 1) == ';'
                                && s.charAt(i + 2) == ')') {
                            d--;
                            i += 3;
                        } else {
                            i++;
                        }
                    }
                } else {
                    while (i < n && s.charAt(i) != '\n') i++;
                }
            } else {
                break;
            }
        }
        return s.substring(i);
    }

    private static boolean isHoistableTopDeclaration(String stmt) {
        if (stmt.startsWith("axiom ")) {
            return true;
        }
        if (!stmt.startsWith("def ")) {
            return false;
        }
        int depth = 0;
        int eq = -1;
        for (int i = 4; i < stmt.length(); i++) {
            char c = stmt.charAt(i);
            if (c == '(' || c == '{' || c == '[') depth++;
            else if (c == ')' || c == '}' || c == ']') {
                if (depth > 0) depth--;
            } else if (c == '=' && depth == 0) {
                eq = i;
                break;
            }
        }
        if (eq < 0) {
            return false;
        }
        String rhs = stripLeadingComments(stmt.substring(eq + 1)).trim();
        return rhs.startsWith("import(")
                || rhs.startsWith("fn ")
                || rhs.startsWith("fn(")
                || rhs.startsWith("record ")
                || rhs.startsWith("record(")
                || rhs.startsWith("class ")
                || rhs.startsWith("class(")
                || rhs.startsWith("interface ")
                || rhs.startsWith("interface(")
                || rhs.startsWith("interface{")
                || rhs.startsWith("enum ")
                || rhs.startsWith("enum(")
                || rhs.startsWith("enum{")
                || rhs.startsWith("overload(");
    }
}
