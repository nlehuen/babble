package org.babblelang.backend.nativecpp;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.script.SimpleScriptContext;
import org.babblelang.analysis.CompilationTarget;
import org.babblelang.compiler.AotRequest;
import org.babblelang.compiler.Babblec;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Verification suite for {@code BIP050-I5}: {@link CompilationTarget#NATIVE_NOGC} ({@code -target
 * native-nogc}), compile-time {@link CppNoGcChecker} (Level A {@code -gc none} deterministic {@code
 * unique} heap and Level B {@code -gc zero} zero-heap embedded mode), {@code -fno-exceptions}
 * abort-on-trap runtime behavior, and the {@code examples/esp32/} firmware proof of concept.
 */
public class NativeNoGcAndEsp32TestCase {

    private record ExecResult(int exitCode, String stdout, String stderr) {}

    private static ExecResult runProcess(List<String> cmd) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        Process p = pb.start();
        String stdout;
        String stderr;
        try (InputStream out = p.getInputStream();
                InputStream err = p.getErrorStream()) {
            stdout = new String(out.readAllBytes(), StandardCharsets.UTF_8);
            stderr = new String(err.readAllBytes(), StandardCharsets.UTF_8);
        }
        int code = p.waitFor();
        return new ExecResult(code, stdout.replace("\r\n", "\n"), stderr.replace("\r\n", "\n"));
    }

    private static Path resolveRepoRoot() {
        Path cwd = Path.of("").toAbsolutePath().normalize();
        if (Files.isDirectory(cwd.resolve("examples/esp32"))) {
            return cwd;
        }
        Path parent = cwd.getParent();
        if (parent != null && Files.isDirectory(parent.resolve("examples/esp32"))) {
            return parent;
        }
        throw new IllegalStateException("Cannot locate repo root from " + cwd);
    }

    @Test
    public void testCompilationTargetAndOptionValidation() {
        Assertions.assertEquals(
                CompilationTarget.NATIVE_NOGC, CompilationTarget.parse("native-nogc"));
        Assertions.assertEquals(
                CompilationTarget.NATIVE_NOGC, CompilationTarget.parse("NATIVE_NOGC"));
        Assertions.assertTrue(CompilationTarget.NATIVE_NOGC.isNative());
        Assertions.assertTrue(CompilationTarget.NATIVE_NOGC.isNativeNoGc());
        Assertions.assertFalse(CompilationTarget.NATIVE.isNativeNoGc());
        Assertions.assertEquals(
                List.of(".native-nogc.ba", ".native.ba", ".ba"),
                CompilationTarget.NATIVE_NOGC.overlaySuffixes());

        NativeCompileOptions defNoGc = NativeCompileOptions.noGcDefaults(2, null);
        Assertions.assertEquals(CompilationTarget.NATIVE_NOGC, defNoGc.target());
        Assertions.assertEquals("none", defNoGc.gc());
        Assertions.assertTrue(defNoGc.isNoGc());
        Assertions.assertFalse(defNoGc.isZeroHeap());

        NativeCompileOptions zeroOpts = NativeCompileOptions.noGcDefaults(2, "zero");
        Assertions.assertEquals("zero", zeroOpts.gc());
        Assertions.assertTrue(zeroOpts.isNoGc());
        Assertions.assertTrue(zeroOpts.isZeroHeap());

        Assertions.assertThrows(
                IllegalArgumentException.class,
                () ->
                        new NativeCompileOptions(
                                CompilationTarget.NATIVE_NOGC,
                                false,
                                false,
                                true,
                                1,
                                "host",
                                "baseline",
                                "rc",
                                null,
                                null));
    }

    @Test
    public void testLevelANoGcAcceptsUniqueBorrowedPodOptEnumObjectAndExecutes(@TempDir Path tmp)
            throws Exception {
        Path mainBa = tmp.resolve("nogc_ok.ba");
        Files.writeString(
                mainBa,
                """
                def Mode = enum (def IDLE; def RUN)
                def MathUtil = object (
                    def scale = fn nothrow (x: int, k: int): int -> (x * k)
                )
                def Vec2 = record (x: double, y: double) (
                    def normSq = fn nothrow (): double -> (this.x * this.x + this.y * this.y)
                )
                def Acc = class (var total: int, var peak: int) (
                    def push = fn mut nothrow (v: int): null -> (
                        this.total += v
                        if v > this.peak then (this.peak = v)
                        null
                    )
                )
                def fillBuf = fn (buf: mut array of int, factor: int): null -> (
                    for i in 0..<buf.size() then (
                        buf.set(i, MathUtil.scale(i + 1, factor))
                    )
                    null
                )
                def tailSum = fn (arr: array of int, idx: int, acc: int): int -> (
                    if idx >= arr.size() then (
                        acc
                    ) else (
                        recurse(arr, idx + 1, acc + arr.get(idx))
                    )
                )
                def maybeHalf = fn nothrow (x: int): int? -> (
                    if (x & 1) == 1 then (null) else (x // 2)
                )
                def run = fn io (): null -> (
                    def buf: mut unique array of int = (array of int)(4)
                    fillBuf(buf, 3)
                    def tracker: mut unique Acc = Acc(0, 0)
                    for v in buf then (
                        tracker.push(v)
                    )
                    def frozen: unique Acc = freeze(move(tracker))
                    def v = Vec2(3.0, 4.0)
                    def m = Mode.RUN
                    def h1 = maybeHalf(10)
                    def h2 = maybeHalf(7)
                    def tag = "NOGC-OK"
                    println(
                        tag,
                        " len=",
                        tag.length(),
                        " ord=",
                        m.ordinal,
                        " sum=",
                        tailSum(buf, 0, 0),
                        " total=",
                        frozen.total,
                        " peak=",
                        frozen.peak,
                        " nsq=",
                        v.normSq(),
                        " h1=",
                        h1,
                        " h2=",
                        h2
                    )
                    null
                )
                run()
                """,
                StandardCharsets.UTF_8);

        Path dumpDir = tmp.resolve("dump");
        Babblec.compileNative(
                CompilationTarget.NATIVE_NOGC,
                mainBa,
                tmp,
                dumpDir,
                true,
                new SimpleScriptContext(),
                2,
                false,
                true,
                List.of(),
                null,
                AotRequest.NativeOptions.DEFAULTS);

        String cpp = Files.readString(dumpDir.resolve("program.cpp"), StandardCharsets.UTF_8);
        Assertions.assertTrue(cpp.contains("#define BABBLE_NO_EXCEPTIONS 1"));
        Assertions.assertTrue(cpp.contains("#define BABBLE_NO_GC 1"));
        Assertions.assertTrue(cpp.contains("extern \"C\" void app_main(void)"));
        Assertions.assertFalse(cpp.contains("catch (const babble::BabbleThrown&"));

        Path outExe = tmp.resolve("nogc_ok_bin");
        Babblec.compileNative(
                CompilationTarget.NATIVE_NOGC,
                mainBa,
                tmp,
                outExe,
                false,
                new SimpleScriptContext(),
                2,
                false,
                true,
                List.of(),
                null,
                new AotRequest.NativeOptions("host", "baseline", "none", null, null));

        ExecResult res = runProcess(List.of(outExe.toString()));
        Assertions.assertEquals(0, res.exitCode(), res.stderr());
        Assertions.assertEquals(
                "NOGC-OK len=7 ord=1 sum=30 total=30 peak=12 nsq=25.0 h1=5 h2=null\n",
                res.stdout());
    }

    @Test
    public void testLevelANoGcRejectsDisallowedConstructs() throws Exception {
        assertRejected(
                "none",
                """
                def Box = class (def x: int) ()
                def run = fn (): int -> (
                    def u: mut unique Box = Box(1)
                    def b: shared Box = freeze(move(u))
                    b.x
                )
                run()
                """,
                "shared reference-counted type");

        assertRejected(
                "none",
                """
                def Box = class (var x: int) ()
                def run = fn (): int -> (
                    def a: mut Box = Box(1)
                    def b: mut Box = a
                    a.x + b.x
                )
                run()
                """,
                "shared reference-counted type");

        assertRejected(
                "none",
                """
                def run = fn (): int -> (
                    var count = 0
                    def inc = fn (): int -> (count += 1; count)
                    inc()
                )
                run()
                """,
                "mutable closure capture cell");

        assertRejected(
                "none",
                """
                def makeAdder = fn (k: int): fn (x: int): int -> (
                    fn (x: int): int -> (x + k)
                )
                makeAdder(3)(4)
                """,
                "(-gc none)");

        assertRejected(
                "none",
                """
                def run = fn (x: int): int -> (
                    try (10 // x) catch: exception then (0)
                )
                run(1)
                """,
                "-fno-exceptions");

        assertRejected(
                "none",
                """
                def run = fn (): int -> (
                    throw exception("boom")
                )
                run()
                """,
                "-fno-exceptions");

        assertRejected(
                "none",
                """
                def xs = list.of(1, 2, 3)
                """,
                "(-gc none)");

        assertRejected(
                "none",
                """
                def run = fn (s: string): string -> ("hi " + s)
                run("world")
                """,
                "dynamic string concatenation");

        assertRejected(
                "none",
                """
                def run = fn (s: string): string -> (s.substring(0, 1))
                run("abc")
                """,
                "allocates a reference-counted RcStr");

        assertRejected(
                "none",
                """
                def io = import("std/io")
                """,
                "desktop POSIX runtime module");

        assertRejected(
                "none",
                """
                def State = object (var ticks: int = 0)
                """,
                "stateful 'object' singleton");
    }

    @Test
    public void testLevelBZeroHeapRejectsDynamicUniqueAllocations() throws Exception {
        assertRejected(
                "zero",
                """
                def run = fn (): int -> (
                    def arr: mut unique array of int = (array of int)(8)
                    arr.size()
                )
                run()
                """,
                "-gc zero");

        assertRejected(
                "zero",
                """
                def Box = class (var x: int) ()
                def run = fn (): int -> (
                    def b: mut unique Box = Box(7)
                    b.x
                )
                run()
                """,
                "-gc zero");

        assertRejected(
                "zero",
                """
                def Pt = record (x: int, y: int) ()
                def run = fn io (): null -> (
                    println(Pt(1, 2))
                    null
                )
                run()
                """,
                "printing a 'record' directly boxes it on the heap");
    }

    @Test
    public void testAbortOnTrapPrintsBip062SiteWithoutExceptions(@TempDir Path tmp)
            throws Exception {
        Path trapBa = tmp.resolve("trap.ba");
        Files.writeString(
                trapBa,
                """
                def divBy = fn (a: int, b: int): int -> (a // b)
                println(divBy(100, 0))
                """,
                StandardCharsets.UTF_8);

        Path outExe = tmp.resolve("trap_bin");
        Babblec.compileNative(
                CompilationTarget.NATIVE_NOGC,
                trapBa,
                tmp,
                outExe,
                false,
                new SimpleScriptContext(),
                0,
                false,
                true,
                List.of(),
                null,
                new AotRequest.NativeOptions("host", "baseline", "zero", null, null));

        ExecResult res = runProcess(List.of(outExe.toString()));
        Assertions.assertNotEquals(0, res.exitCode(), "Expected abort on division by zero");
        Assertions.assertTrue(
                res.stderr().contains("/ by zero") && res.stderr().contains("(at trap.ba:1)"),
                "Unexpected stderr: " + res.stderr());
    }

    @Test
    public void testEsp32FirmwarePoCZeroHeapAndDeterministicUniqueHeapAudit(@TempDir Path tmp)
            throws Exception {
        Path gxx = CosmoToolchain.findOnPath("g++");
        Path gcc = CosmoToolchain.findOnPath("gcc");
        Assumptions.assumeTrue(gxx != null && gcc != null, "Requires host gcc/g++ toolchain");

        Path repoRoot = resolveRepoRoot();
        Path espDir = repoRoot.resolve("examples/esp32");
        Path pidBa = espDir.resolve("pid_control.ba");
        Path fwBa = espDir.resolve("firmware.ba");
        Path halBridgeC = espDir.resolve("main/esp_hal_bridge.c");

        // 1. Emit Level B (-gc zero) and Level A (-gc none) C++17 firmware bundles
        Path zeroDir = tmp.resolve("esp32_zero");
        Path noneDir = tmp.resolve("esp32_none");
        Babblec.compileNative(
                CompilationTarget.NATIVE_NOGC,
                pidBa,
                espDir,
                zeroDir.resolve("firmware.cpp"),
                true,
                new SimpleScriptContext(),
                2,
                false,
                true,
                List.of(),
                null,
                new AotRequest.NativeOptions("host", "baseline", "zero", null, null));
        Babblec.compileNative(
                CompilationTarget.NATIVE_NOGC,
                fwBa,
                espDir,
                noneDir.resolve("firmware.cpp"),
                true,
                new SimpleScriptContext(),
                2,
                false,
                true,
                List.of(),
                null,
                new AotRequest.NativeOptions("host", "baseline", "none", null, null));

        // 2. Compile C HAL simulator with -DESP_PLATFORM -DBABBLE_HOST_ESP_SIM
        Path halObj = tmp.resolve("hal.o");
        ExecResult halComp =
                runProcess(
                        List.of(
                                gcc.toString(),
                                "-O2",
                                "-Wall",
                                "-Wextra",
                                "-Werror",
                                "-DESP_PLATFORM",
                                "-DBABBLE_HOST_ESP_SIM",
                                "-c",
                                halBridgeC.toString(),
                                "-o",
                                halObj.toString()));
        Assertions.assertEquals(0, halComp.exitCode(), halComp.stderr());

        // 3. Compile Level B & Level A firmware objects with strict ESP-IDF-matching flags
        Path zeroObj = zeroDir.resolve("fw.o");
        Path noneObj = noneDir.resolve("fw.o");
        for (var pair : List.of(Map.entry(zeroDir, zeroObj), Map.entry(noneDir, noneObj))) {
            ExecResult fwComp =
                    runProcess(
                            List.of(
                                    gxx.toString(),
                                    "-std=c++17",
                                    "-Os",
                                    "-ffunction-sections",
                                    "-fdata-sections",
                                    "-fno-exceptions",
                                    "-fno-rtti",
                                    "-fwrapv",
                                    "-ffp-contract=off",
                                    "-Wno-unused-function",
                                    "-Wno-unused-variable",
                                    "-Wno-unused-but-set-variable",
                                    "-Wno-unused-label",
                                    "-Wno-unused-parameter",
                                    "-Wall",
                                    "-Wextra",
                                    "-Werror",
                                    "-DESP_PLATFORM",
                                    "-I",
                                    pair.getKey().toString(),
                                    "-c",
                                    pair.getKey().resolve("firmware.cpp").toString(),
                                    "-o",
                                    pair.getValue().toString()));
            Assertions.assertEquals(0, fwComp.exitCode(), fwComp.stderr());
        }

        // 4. Symbol audit via `nm -u`: zero C++ exception, RTTI, pthread, or cycle-GC symbols
        Path nm = CosmoToolchain.findOnPath("nm");
        if (nm != null) {
            for (Path obj : List.of(zeroObj, noneObj)) {
                ExecResult nmRes = runProcess(List.of(nm.toString(), "-u", obj.toString()));
                Assertions.assertEquals(0, nmRes.exitCode(), nmRes.stderr());
                String syms = nmRes.stdout();
                Assertions.assertFalse(syms.contains("__cxa_throw"), syms);
                Assertions.assertFalse(syms.contains("__cxa_begin_catch"), syms);
                Assertions.assertFalse(syms.contains("__gxx_personality"), syms);
                Assertions.assertFalse(syms.contains("pthread_create"), syms);
                Assertions.assertFalse(syms.contains("tls_gc"), syms);
            }
        }

        boolean isLinux =
                System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("linux");
        List<String> extraObjs = new ArrayList<>();
        List<String> extraLdFlags = new ArrayList<>();
        if (isLinux) {
            // Wrap malloc/free via GNU ld --wrap to count exact runtime heap allocations
            Path wrapC = tmp.resolve("wrap_alloc.c");
            Path wrapObj = tmp.resolve("wrap_alloc.o");
            Files.writeString(
                    wrapC,
                    """
                    #include <stddef.h>
                    #include <stdio.h>
                    extern void* __real_malloc(size_t n);
                    extern void __real_free(void* p);
                    static long g_mallocs = 0;
                    static long g_frees = 0;
                    void* __wrap_malloc(size_t n) { g_mallocs++; return __real_malloc(n); }
                    void __wrap_free(void* p) { if (p) g_frees++; __real_free(p); }
                    __attribute__((destructor)) static void report_heap(void) {
                        printf("heap-audit mallocs=%ld frees=%ld\\n", g_mallocs, g_frees);
                    }
                    """,
                    StandardCharsets.UTF_8);
            ExecResult wrapComp =
                    runProcess(
                            List.of(
                                    gcc.toString(),
                                    "-O2",
                                    "-c",
                                    wrapC.toString(),
                                    "-o",
                                    wrapObj.toString()));
            Assertions.assertEquals(0, wrapComp.exitCode(), wrapComp.stderr());
            extraObjs.add(wrapObj.toString());
            extraLdFlags.add("-Wl,--gc-sections");
            extraLdFlags.add("-Wl,--wrap=malloc");
            extraLdFlags.add("-Wl,--wrap=free");
        }

        // 5. Link & run Level B (-gc zero): 0 mallocs, 0 frees
        Path zeroExe = zeroDir.resolve("esp32_zero_sim");
        List<String> linkZero = new ArrayList<>();
        linkZero.add(gxx.toString());
        linkZero.add(zeroObj.toString());
        linkZero.add(halObj.toString());
        linkZero.addAll(extraObjs);
        linkZero.addAll(extraLdFlags);
        linkZero.add("-lm");
        linkZero.add("-o");
        linkZero.add(zeroExe.toString());
        ExecResult lz = runProcess(linkZero);
        Assertions.assertEquals(0, lz.exitCode(), lz.stderr());

        ExecResult runZero = runProcess(List.of(zeroExe.toString()));
        Assertions.assertEquals(0, runZero.exitCode(), runZero.stderr());
        Assertions.assertTrue(
                runZero.stdout().contains("esp32-zero-heap totalDuty=603"), runZero.stdout());
        Assertions.assertTrue(
                runZero.stdout().contains("hal-sim ledHighs=1 lastPwm=0"), runZero.stdout());
        if (isLinux) {
            Assertions.assertTrue(
                    runZero.stdout().contains("heap-audit mallocs=0 frees=0"),
                    "Expected 0 heap allocations in -gc zero:\n" + runZero.stdout());
        }

        // 6. Link & run Level A (-gc none): deterministic RAII unique_ptr allocs == frees
        Path noneExe = noneDir.resolve("esp32_none_sim");
        List<String> linkNone = new ArrayList<>();
        linkNone.add(gxx.toString());
        linkNone.add(noneObj.toString());
        linkNone.add(halObj.toString());
        linkNone.addAll(extraObjs);
        linkNone.addAll(extraLdFlags);
        linkNone.add("-lm");
        linkNone.add("-o");
        linkNone.add(noneExe.toString());
        ExecResult ln = runProcess(linkNone);
        Assertions.assertEquals(0, ln.exitCode(), ln.stderr());

        ExecResult runNone = runProcess(List.of(noneExe.toString()));
        Assertions.assertEquals(0, runNone.exitCode(), runNone.stderr());
        Assertions.assertTrue(
                runNone.stdout()
                        .contains("esp32-firmware count=12 min=0 max=194 winSum=415 crc=6597"),
                runNone.stdout());
        if (isLinux) {
            Assertions.assertTrue(
                    runNone.stdout().contains("heap-audit mallocs=2 frees=2"),
                    "Expected deterministic 2 mallocs / 2 frees in -gc none:\n" + runNone.stdout());
        }

        // 7. SRAM budget check via `size`: .data + .bss well within ESP32's ~320 KB SRAM (< 32 KB)
        Path sizeTool = CosmoToolchain.findOnPath("size");
        if (sizeTool != null && isLinux) {
            for (Path exe : List.of(zeroExe, noneExe)) {
                ExecResult szRes = runProcess(List.of(sizeTool.toString(), exe.toString()));
                Assertions.assertEquals(0, szRes.exitCode(), szRes.stderr());
                String[] lines = szRes.stdout().strip().split("\n");
                Assertions.assertTrue(lines.length >= 2, szRes.stdout());
                String[] cols = lines[1].trim().split("\\s+");
                long dataBytes = Long.parseLong(cols[1]);
                long bssBytes = Long.parseLong(cols[2]);
                Assertions.assertTrue(
                        dataBytes + bssBytes < 32_768L,
                        "Expected .data+.bss < 32 KiB for ESP32 320 KB SRAM budget, got "
                                + (dataBytes + bssBytes)
                                + " B:\n"
                                + szRes.stdout());
            }
        }
    }

    private static void assertRejected(String gcMode, String sourceCode, String expectedSubstring)
            throws Exception {
        CppProgramLinker.LinkResult res =
                NativeAotCompiler.compileInMemory(
                        sourceCode,
                        "rejected.ba",
                        Map.of(),
                        new SimpleScriptContext(),
                        NativeCompileOptions.noGcDefaults(1, gcMode));
        Assertions.assertFalse(
                res.ok(), "Expected compilation under -gc " + gcMode + " to fail:\n" + sourceCode);
        String joined = String.join("\n", res.errors().stream().map(e -> e.format()).toList());
        Assertions.assertTrue(
                joined.contains("Not supported on target native-nogc"),
                "Expected target native-nogc diagnostic, got:\n" + joined);
        Assertions.assertTrue(
                joined.contains(expectedSubstring),
                "Expected '" + expectedSubstring + "' in:\n" + joined);
    }
}
