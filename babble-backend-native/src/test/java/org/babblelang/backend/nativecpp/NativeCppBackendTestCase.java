package org.babblelang.backend.nativecpp;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import javax.script.SimpleScriptContext;
import org.babblelang.compiler.AotRequest;
import org.babblelang.compiler.Babblec;
import org.babblelang.engine.TypeCheckException;
import org.babblelang.ir.IrTarget;
import org.babblelang.ir.IrTier;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Unit and end-to-end toolchain tests for {@code babble-backend-native} ({@code BIP050-I1}): {@code
 * --emit-cpp} directory & single-file source dumps, {@code IrTier.CPP} inspection, portability
 * diagnostics, multi-module linking, and native executable execution.
 */
public class NativeCppBackendTestCase {

    private record ExecResult(int exitCode, String stdout, String stderr) {}

    private static ExecResult runBinary(
            Path binary, Map<String, String> extraEnv, String... cliArgs) throws Exception {
        List<String> cmd = new java.util.ArrayList<>();
        cmd.add(binary.toAbsolutePath().toString());
        cmd.addAll(List.of(cliArgs));
        ProcessBuilder pb = new ProcessBuilder(cmd);
        if (extraEnv != null) {
            pb.environment().putAll(extraEnv);
        }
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

    @Test
    public void testEmitCppDirectoryBundleAndCompileScript(@TempDir Path tmp) throws Exception {
        Path mainBa = tmp.resolve("hello.ba");
        Files.writeString(
                mainBa,
                """
                def fib = fn (n: int): int -> (
                    if n <= 1 then (n) else (recurse(n - 1) + recurse(n - 2))
                )
                println("fib(10) = ", fib(10))
                """,
                StandardCharsets.UTF_8);

        Path outDir = tmp.resolve("cpp_dump");
        SimpleScriptContext ctx = new SimpleScriptContext();
        int modules =
                Babblec.compileNative(
                        mainBa,
                        tmp,
                        outDir,
                        true,
                        ctx,
                        2,
                        false,
                        true,
                        List.of(),
                        null,
                        AotRequest.NativeOptions.DEFAULTS);
        Assertions.assertEquals(1, modules);

        Path programCpp = outDir.resolve("program.cpp");
        Path rtHpp = outDir.resolve("babble_rt.hpp");
        Path compileSh = outDir.resolve("compile.sh");
        Assertions.assertTrue(Files.isRegularFile(programCpp));
        Assertions.assertTrue(Files.isRegularFile(rtHpp));
        Assertions.assertTrue(Files.isRegularFile(compileSh));

        String cppText = Files.readString(programCpp, StandardCharsets.UTF_8);
        Assertions.assertTrue(cppText.contains("#include \"babble_rt.hpp\""));
        Assertions.assertTrue(cppText.contains("noexcept"), "fib is pure nothrow");

        // Compile via generated compile.sh and run the resulting native executable
        Path outBin = outDir.resolve("hello_bin");
        ProcessBuilder pb = new ProcessBuilder("/bin/sh", compileSh.toString(), outBin.toString());
        pb.redirectErrorStream(true);
        Process compileProc = pb.start();
        String compileLog;
        try (InputStream in = compileProc.getInputStream()) {
            compileLog = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        Assertions.assertEquals(0, compileProc.waitFor(), compileLog);

        ExecResult run = runBinary(outBin, Map.of());
        Assertions.assertEquals(0, run.exitCode(), run.stderr());
        Assertions.assertEquals("fib(10) = 55\n", run.stdout());
    }

    @Test
    public void testEmitCppSingleFileModeAndDebugLineDirectives(@TempDir Path tmp)
            throws Exception {
        Path mainBa = tmp.resolve("dbg_demo.ba");
        Files.writeString(
                mainBa,
                """
                def sq = fn (x: int): int -> (x * x)
                println(sq(9))
                """,
                StandardCharsets.UTF_8);
        Path outCpp = tmp.resolve("single/dbg_demo.cpp");
        Babblec.compileNative(
                mainBa,
                tmp,
                outCpp,
                true,
                new SimpleScriptContext(),
                1,
                true,
                true,
                List.of(),
                null,
                new AotRequest.NativeOptions("host", "baseline", "rc", null, null));

        Assertions.assertTrue(Files.isRegularFile(outCpp));
        Assertions.assertTrue(Files.isRegularFile(outCpp.getParent().resolve("babble_rt.hpp")));
        String cpp = Files.readString(outCpp, StandardCharsets.UTF_8);
        Assertions.assertTrue(cpp.contains("#line "), "Expected #line directives under -dbg");
    }

    @Test
    public void testMultiModuleStaticImportsCompileAndRunNatively(@TempDir Path tmp)
            throws Exception {
        Files.writeString(
                tmp.resolve("math_util.ba"),
                """
                export def scale: int = 7
                export def mulAdd = fn (x: int, y: int): int -> (x * scale + y)
                """,
                StandardCharsets.UTF_8);
        Path main = tmp.resolve("app.ba");
        Files.writeString(
                main,
                """
                def m = import("math_util.ba")
                println(m.mulAdd(6, 0), " ", m.scale)
                """,
                StandardCharsets.UTF_8);
        Path outExe = tmp.resolve("app.com");
        int count =
                Babblec.compileNative(
                        main,
                        tmp,
                        outExe,
                        false,
                        new SimpleScriptContext(),
                        2,
                        false,
                        true,
                        List.of(),
                        null,
                        AotRequest.NativeOptions.DEFAULTS);
        Assertions.assertEquals(2, count);
        ExecResult res = runBinary(outExe, Map.of());
        Assertions.assertEquals(0, res.exitCode(), res.stderr());
        Assertions.assertEquals("42 7\n", res.stdout());
    }

    @Test
    public void testIrDumpableTargetsAndPortabilityRejection(@TempDir Path tmp) throws Exception {
        CppProgramLinker.LinkResult ok =
                NativeAotCompiler.compileInMemory(
                        """
                        def sumTail = fn (n: int, acc: long): long -> (
                            if n <= 0 then (acc) else (recurse(n - 1, acc + n))
                        )
                        println(sumTail(10, 0L))
                        """,
                        "tail.ba",
                        Map.of(),
                        null,
                        NativeCompileOptions.defaults(2, true));
        Assertions.assertTrue(ok.ok(), () -> ok.errors().toString());
        Assertions.assertEquals(IrTier.CPP, ok.model().tier());
        String fnDump = ok.model().printCanonical(new IrTarget.Fn("sumTail"));
        Assertions.assertTrue(fnDump.contains("BABBLE_MUSTTAIL"));
        Assertions.assertTrue(fnDump.contains("noexcept"));
        Assertions.assertFalse(fnDump.contains("#include \"babble_rt.hpp\""));
        String topDump = ok.model().printCanonical(new IrTarget.TopLevel());
        Assertions.assertTrue(topDump.contains("m0_init"));

        // Non-portable java.* call fails with clean target native diagnostic
        Path bad = tmp.resolve("bad_java.ba");
        Files.writeString(
                bad, "println(java.lang.System.lineSeparator())\n", StandardCharsets.UTF_8);
        SimpleScriptContext errCtx = new SimpleScriptContext();
        StringWriter errSw = new StringWriter();
        errCtx.setErrorWriter(new PrintWriter(errSw));
        TypeCheckException ex =
                Assertions.assertThrows(
                        TypeCheckException.class,
                        () ->
                                Babblec.compileNative(
                                        bad,
                                        tmp,
                                        tmp.resolve("bad.com"),
                                        true,
                                        errCtx,
                                        1,
                                        false,
                                        true,
                                        List.of(),
                                        null,
                                        AotRequest.NativeOptions.DEFAULTS));
        Assertions.assertTrue(
                ex.getMessage()
                        .contains("Not supported on target native: java.lang.System.lineSeparator"),
                ex.getMessage());
    }

    @Test
    public void testToolchainOptionsValidation() {
        CosmoToolchain.ResolvedCompiler fakeGxx =
                new CosmoToolchain.ResolvedCompiler("g++", false, false);
        NativeCompileOptions v3Opts =
                new NativeCompileOptions(
                        false, true, true, 2, "host", "x86-64-v3", "rc", "g++", null);
        List<String> cmd =
                CosmoToolchain.buildCompileCommand(
                        fakeGxx,
                        v3Opts,
                        Path.of("/tmp/program.cpp"),
                        Path.of("/tmp"),
                        Path.of("/tmp/out"));
        Assertions.assertTrue(cmd.contains("-std=c++17"));
        Assertions.assertTrue(cmd.contains("-O2"));
        Assertions.assertTrue(cmd.contains("-g"));
        Assertions.assertTrue(cmd.contains("-fwrapv"));
        Assertions.assertTrue(cmd.contains("-fno-rtti"));
        Assertions.assertTrue(cmd.contains("-march=x86-64-v3"));
        Assertions.assertThrows(
                IllegalArgumentException.class,
                () ->
                        new NativeCompileOptions(
                                false, false, true, 1, "pdp11", "baseline", "rc", null, null));
    }

    private static String probeSanitizerCompiler(Path tmp) {
        for (String candidate : List.of("clang++", "g++")) {
            if (CosmoToolchain.findOnPath(candidate) != null) {
                try {
                    Path probeOut = tmp.resolve("probe_san_" + candidate);
                    CosmoToolchain.compileToExecutable(
                            "int main() { return 0; }\n",
                            probeOut,
                            new NativeCompileOptions(
                                    false,
                                    true,
                                    false,
                                    1,
                                    "host",
                                    "baseline",
                                    "rc",
                                    candidate + " -fsanitize=address,leak,undefined",
                                    null));
                    return candidate + " -fsanitize=address,leak,undefined";
                } catch (IOException ignored) {
                    // Sanitizer runtime library not installed for this compiler; try next
                }
            }
        }
        return null;
    }

    @Test
    public void testRuntimeSmartPointersCycleCollectorAndUtf8IndexUnderSanitizers(@TempDir Path tmp)
            throws Exception {
        String cppTest =
                """
                #include "babble_rt.hpp"
                #include <cassert>

                struct AcyclicRec {
                    static constexpr bool kIsAcyclic = true;
                    babble::BabbleHeader hdr;
                    int32_t x;
                    babble::RcStr label;
                    static void destroy(babble::BabbleHeader* h) noexcept {
                        reinterpret_cast<AcyclicRec*>(h)->label.~RcStr();
                    }
                };

                struct CyclicNode {
                    static constexpr bool kIsAcyclic = false;
                    babble::BabbleHeader hdr;
                    int32_t val;
                    babble::RcStr tag;
                    babble::mut_shared_ptr<CyclicNode> next;
                    babble::shared_ptr<const AcyclicRec> frozen_child;

                    static void destroy(babble::BabbleHeader* h) noexcept {
                        auto* n = reinterpret_cast<CyclicNode*>(h);
                        n->tag.~RcStr();
                        n->next.~mut_shared_ptr();
                        n->frozen_child.~shared_ptr();
                    }
                    static void trace_mut(babble::BabbleHeader* h, void (*visit)(babble::BabbleHeader*, void*), void* ctx) noexcept {
                        auto* n = reinterpret_cast<CyclicNode*>(h);
                        if (!n->next.is_null()) visit(&n->next->hdr, ctx);
                    }
                    static void clear_mut(babble::BabbleHeader* h) noexcept {
                        reinterpret_cast<CyclicNode*>(h)->next = babble::kNull;
                    }
                };

                static const babble::BabbleTypeDesc kTestDescs[] = {
                    {64, babble::TypeKind::kRecord, true, "AcyclicRec", nullptr, 0, nullptr, 0,
                     &AcyclicRec::destroy, nullptr, nullptr, nullptr, nullptr, nullptr, nullptr},
                    {65, babble::TypeKind::kClass, false, "CyclicNode", nullptr, 0, nullptr, 0,
                     &CyclicNode::destroy, &CyclicNode::trace_mut, &CyclicNode::clear_mut,
                     nullptr, nullptr, nullptr, nullptr}
                };

                static babble::loan_ptr<const AcyclicRec> borrowOrAlloc(bool alloc, const AcyclicRec* existing) {
                    if (!alloc) return babble::loan_ptr<const AcyclicRec>::borrowed(existing);
                    auto* p = babble::bb_alloc_raw<AcyclicRec>(64);
                    p->x = 99;
                    new (&p->label) babble::RcStr(babble::RcStr::from_cstr("fresh-loan"));
                    return babble::loan_ptr<const AcyclicRec>::from_unique(babble::unique_ptr<AcyclicRec>(p));
                }

                int main() {
                    babble::bb_register_type_descs(kTestDescs, 2);

                    // 1. 2x3 smart pointers: unique -> freeze -> const shared + loan_ptr
                    auto* rawRec = babble::bb_alloc_raw<AcyclicRec>(64);
                    rawRec->x = 42;
                    new (&rawRec->label) babble::RcStr(babble::RcStr::from_cstr("immutable"));
                    babble::unique_ptr<AcyclicRec> uRec(rawRec);
                    babble::unique_ptr<const AcyclicRec> cuRec = babble::bb_freeze(std::move(uRec));
                    assert(uRec.is_null());
                    babble::shared_ptr<const AcyclicRec> sRec(std::move(cuRec));
                    assert(sRec->x == 42);
                    {
                        auto l1 = borrowOrAlloc(false, sRec.get());
                        auto l2 = borrowOrAlloc(true, sRec.get());
                        assert(l1->x == 42 && !l1.is_owned());
                        assert(l2->x == 99 && l2.is_owned());
                    }

                    // 2. Deep 50,000-node chain dropped iteratively in O(1) C stack space
                    {
                        babble::mut_shared_ptr<CyclicNode> head;
                        for (int i = 0; i < 50000; ++i) {
                            auto* n = babble::bb_alloc_raw<CyclicNode>(65);
                            n->val = i;
                            new (&n->tag) babble::RcStr();
                            new (&n->next) babble::mut_shared_ptr<CyclicNode>(std::move(head));
                            new (&n->frozen_child) babble::shared_ptr<const AcyclicRec>(sRec);
                            head = babble::mut_shared_ptr<CyclicNode>::adopt(n);
                        }
                    }

                    // 3. Unreachable 3-node mut_shared cycle + self-cyclic BabbleList & BabbleMap
                    // alongside a live externally-rooted 2-node cycle!
                    auto* liveA = babble::bb_alloc_raw<CyclicNode>(65);
                    auto* liveB = babble::bb_alloc_raw<CyclicNode>(65);
                    liveA->val = 10; new (&liveA->tag) babble::RcStr(babble::RcStr::from_cstr("liveA"));
                    new (&liveA->next) babble::mut_shared_ptr<CyclicNode>(); new (&liveA->frozen_child) babble::shared_ptr<const AcyclicRec>(sRec);
                    liveB->val = 20; new (&liveB->tag) babble::RcStr(babble::RcStr::from_cstr("liveB"));
                    new (&liveB->next) babble::mut_shared_ptr<CyclicNode>(); new (&liveB->frozen_child) babble::shared_ptr<const AcyclicRec>(sRec);
                    auto rootLive = babble::mut_shared_ptr<CyclicNode>::adopt(liveA);
                    rootLive->next = babble::mut_shared_ptr<CyclicNode>::adopt(liveB);
                    rootLive->next->next = rootLive;

                    {
                        auto* c1 = babble::bb_alloc_raw<CyclicNode>(65);
                        auto* c2 = babble::bb_alloc_raw<CyclicNode>(65);
                        auto* c3 = babble::bb_alloc_raw<CyclicNode>(65);
                        c1->val = 1; new (&c1->tag) babble::RcStr(babble::RcStr::from_cstr("dead1"));
                        new (&c1->next) babble::mut_shared_ptr<CyclicNode>(); new (&c1->frozen_child) babble::shared_ptr<const AcyclicRec>(sRec);
                        c2->val = 2; new (&c2->tag) babble::RcStr(babble::RcStr::from_cstr("dead2"));
                        new (&c2->next) babble::mut_shared_ptr<CyclicNode>(); new (&c2->frozen_child) babble::shared_ptr<const AcyclicRec>(sRec);
                        c3->val = 3; new (&c3->tag) babble::RcStr(babble::RcStr::from_cstr("dead3"));
                        new (&c3->next) babble::mut_shared_ptr<CyclicNode>(); new (&c3->frozen_child) babble::shared_ptr<const AcyclicRec>(sRec);
                        auto p1 = babble::mut_shared_ptr<CyclicNode>::adopt(c1);
                        auto p2 = babble::mut_shared_ptr<CyclicNode>::adopt(c2);
                        auto p3 = babble::mut_shared_ptr<CyclicNode>::adopt(c3);
                        p1->next = p2;
                        p2->next = p3;
                        p3->next = p1;

                        babble::mut_shared_ptr<babble::BabbleList> cycList(babble::BabbleList::create(2));
                        cycList->add(babble::bb_box(cycList));

                        babble::mut_shared_ptr<babble::BabbleMap> cycMap(babble::BabbleMap::create(false));
                        cycMap->put(babble::RcStr::from_cstr("self").to_any(), babble::bb_box(cycMap), 0u);
                    }
                    babble::bb_collect_cycles(true);
                    assert(rootLive->val == 10 && rootLive->next->val == 20);
                    // Break live cycle at shutdown and sweep
                    rootLive = babble::kNull;
                    babble::bb_collect_cycles(true);

                    // 4. UTF-8 32-char checkpoint CAS index across >100 astral + BMP code points
                    babble::RcStr unit = babble::RcStr::from_cstr("Aé😊B"); // 5 UTF-16 code units
                    babble::RcStr big = babble::bb_str_repeat(unit, 30, 0u); // 150 UTF-16 code units
                    assert(babble::bb_str_length(big, 0u) == 150);
                    for (int i = 0; i < 30; ++i) {
                        int base = i * 5;
                        assert(babble::bb_str_char_at(big, base, 0u) == u'A');
                        assert(babble::bb_str_char_at(big, base + 1, 0u) == 0x00E9u);
                        assert(babble::bb_str_char_at(big, base + 2, 0u) == 0xD83Du);
                        assert(babble::bb_str_char_at(big, base + 3, 0u) == 0xDE0Au);
                        assert(babble::bb_str_char_at(big, base + 4, 0u) == u'B');
                    }
                    babble::RcStr slice = babble::bb_str_substring(big, 65, 70, 0u);
                    assert(slice == unit);
                    std::printf("ASAN_RUNTIME_OK\\n");
                    return 0;
                }
                """;
        String sanCxx = probeSanitizerCompiler(tmp);
        Path outExe = tmp.resolve("rt_mem_test");
        NativeCompileOptions opts =
                new NativeCompileOptions(
                        false, true, false, 2, "host", "baseline", "rc", sanCxx, null);
        CosmoToolchain.compileToExecutable(cppTest, outExe, opts);
        ExecResult res = runBinary(outExe, Map.of("ASAN_OPTIONS", "detect_leaks=1"));
        Assertions.assertEquals(0, res.exitCode(), "Sanitizer failure:\n" + res.stderr());
        Assertions.assertEquals("ASAN_RUNTIME_OK\n", res.stdout());
    }

    @Test
    public void testPodRecords2x3CapabilitiesAndCycleCollectorEndToEnd(@TempDir Path tmp)
            throws Exception {
        Path mainBa = tmp.resolve("caps_and_pods.ba");
        Files.writeString(
                mainBa,
                """
                def sys = import("std/sys")

                # <= 32 B pure-scalar record lowered to register/inline Pod_* C++ struct (BIP050-D5)
                def Vec2 = record (x: double, y: double) (
                    def plus = fn (o: Vec2): Vec2 -> (Vec2(this.x + o.x, this.y + o.y))
                    def normSq = fn (): double -> (this.x * this.x + this.y * this.y)
                )

                # Heap record (> 32 B / string member) for 2x3 smart pointer & loan_ptr tests
                def TagBox = record (label: string, score: int)

                def borrowOrAlloc = fn (makeNew: bool, existing: TagBox): borrowed TagBox -> (
                    if makeNew then (TagBox("fresh", 99)) else (existing)
                )

                export def MutBuf = class (var total: int) (
                    def bump = fn mut (d: int) -> (this.total += d)
                )

                # Cyclic mut shared class graph + self-referential var closure cycle (BIP050-D3)
                def Node = class (def id: int, var next: mut shared Node? = null)

                def buildAndCollectCycles = fn io (): int -> (
                    for i in 0..<20 do (
                        def a: mut shared Node = Node(i)
                        def b: mut shared Node = Node(i + 100)
                        a.next = b
                        b.next = a

                        var selfFn: (fn volatile (int): int)? = null
                        selfFn = fn volatile (n: int): int -> (
                            if n <= 0 then (0) else (n + selfFn!(n - 1))
                        )
                        assert(selfFn!(4) == 10)
                    )
                    discard(sys.collectCycles())
                    1
                )

                # 1. PodRecord value struct + inline POD array + nullable PodRecord loan_ptr
                def pts = (array of Vec2).of(Vec2(1.0, 2.0), Vec2(3.0, 4.0))
                def sum = pts.get(0) + pts.get(1)
                assert(sum == Vec2(4.0, 6.0) and sum.normSq() == 52.0)
                def maybeVec = fn (ok: bool): Vec2? -> (if ok then (Vec2(7.0, 8.0)) else (null))
                assert(maybeVec(true) == Vec2(7.0, 8.0) and maybeVec(false) == null)

                export def freezeMut = fn (b: mut unique MutBuf): unique MutBuf -> (
                    b.bump(32)
                    freeze(move(b))
                )

                # 2. mut unique -> mutation -> freeze -> const shared + borrowed loan_ptr
                def uBuf: mut unique MutBuf = MutBuf(10)
                def frozenBuf = freezeMut(move(uBuf))
                assert(frozenBuf.total == 42)

                def baseTag = TagBox("borrowed", 7)
                assert(borrowOrAlloc(false, baseTag).label == "borrowed")
                assert(borrowOrAlloc(true, baseTag).score == 99)

                # 3. Generational cycle collector
                assert(buildAndCollectCycles() == 1)
                println("POD_CAPS_CYCLES_OK")
                """,
                StandardCharsets.UTF_8);

        String sanCxx = probeSanitizerCompiler(tmp);
        AotRequest.NativeOptions natOpts =
                new AotRequest.NativeOptions("host", "baseline", "rc", sanCxx, null);

        Path cppFile = tmp.resolve("caps_and_pods.cpp");
        Babblec.compileNative(
                mainBa,
                tmp,
                cppFile,
                true,
                new SimpleScriptContext(),
                2,
                false,
                true,
                List.of(),
                null,
                natOpts);
        String emittedCpp = Files.readString(cppFile, StandardCharsets.UTF_8);
        Assertions.assertTrue(
                emittedCpp.contains("struct Pod_"),
                "Expected <= 32 B Vec2 record to emit unboxed Pod_* value struct");
        Assertions.assertTrue(emittedCpp.contains("babble::loan_ptr<"));
        Assertions.assertTrue(emittedCpp.contains("babble::bb_freeze("));

        Path outExe = tmp.resolve("caps_and_pods_bin");
        Babblec.compileNative(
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
                natOpts);
        ExecResult res = runBinary(outExe, Map.of("ASAN_OPTIONS", "detect_leaks=1"));
        Assertions.assertEquals(0, res.exitCode(), res.stderr());
        Assertions.assertEquals("POD_CAPS_CYCLES_OK\n", res.stdout());
    }

    @Test
    public void testInterfacesEnumsClosuresOverloadsCollectionsMatchAndUserExceptionsEndToEnd(
            @TempDir Path tmp) throws Exception {
        Path mainBa = tmp.resolve("portable_core.ba");
        Files.writeString(
                mainBa,
                """
                def func = import("std/func")

                def Describable = interface (
                    def tag: fn (): string
                    def describe = fn (): string -> ("[" + this.tag() + "]")
                )
                def Weighted = interface (
                    def weight: fn (): int
                )

                # Unboxed PodRecord implementing two interfaces ($u0 companion + intersection bitset)
                def Coin = record (cents: int) implements Describable, Weighted (
                    def tag = fn (): string -> ("coin:" + string(this.cents))
                    def weight = fn (): int -> (this.cents)
                )

                # Heap class overriding default interface method and calling super(Describable).describe()
                def Bag = class (def label: string, def w: int) implements Describable, Weighted (
                    def tag = fn (): string -> (this.label)
                    def weight = fn (): int -> (this.w)
                    def describe = fn (): string -> ("bag=" + super(Describable).describe())
                )

                def checkBoth = fn (x: any): int -> (
                    if x is (Describable & Weighted) then (x.weight()) else (-1)
                )

                # Value-backed enum + range + fromValue
                def Tier = enum of string (
                    def BRONZE = "b"
                    def SILVER = "s"
                    def GOLD = "g"
                )

                # Open nominal user exception hierarchy
                def AppError = record (code: int, message: string)

                # Overload set + variadic tuple-pack forwarding
                def fmt = overload (
                    fn (n: int): string -> ("i:" + string(n)),
                    fn (s: string): string -> ("s:" + s)
                )
                def applyAll of (Args..., R) = fn calling f (f: fn (Args...): R, args: Args...): R -> (
                    f(...args)
                )

                # 1. Interface $ITable + $u0 PodRecord dispatch + default/super + classof
                def c: Describable = Coin(25)
                def b: Describable = Bag("loot", 100)
                assert(c.describe() == "[coin:25]" and b.describe() == "bag=[loot]")
                assert(checkBoth(Coin(10)) == 10 and checkBoth("nope") == -1)
                assert(classof(Coin(5)) == Coin and classof(Bag("x", 1)) == Bag)

                # 2. Enums & enum ranges
                assert(Tier.fromValue("s") == Tier.SILVER and Tier.fromValue("z") == null)
                var tierCodes = ""
                for t in Tier.BRONZE..Tier.GOLD do (tierCodes = tierCodes + t.value)
                assert(tierCodes == "bsg" and Tier.SILVER in Tier.BRONZE..Tier.GOLD)

                # 3. Closures (local var BabbleCell), overloads, union-split dispatch, and tuple-pack forwarding
                def checkClosureCell = fn io (): int -> (
                    var acc = 0
                    def addAcc = fn io (d: int): int -> (acc += d; acc)
                    assert(applyAll(addAcc, 5) == 5)
                    applyAll(addAcc, 7)
                )
                assert(checkClosureCell() == 12)
                def pickFmt = fn (v: int | string): string -> (fmt(v))
                assert(pickFmt(7) == "i:7" and pickFmt("hi") == "s:hi")

                # 4. Collections, live subList view, sortedset/sortedmap, and lazy infinite std/func
                def xs = list(10, 20, 30, 40)
                xs.subList(1, 3).set(0, 99)
                assert(xs == list(10, 99, 30, 40))
                def ss = sortedset(3, 1, 2, 1)
                assert(ss.first() == 1 and ss.last() == 3 and ss.size() == 3)
                def sm = sortedmap(entry("b", 2), entry("a", 1))
                assert(sm.firstKey() == "a" and sm.get("b") == 2)
                def firstFive = func.iterate(1, fn (n: int): int -> (n * 2)).take(5).toList()
                assert(firstFive == list(1, 2, 4, 8, 16))

                # 5. Destructuring match (records, tuples, sequences with rest)
                def item: any = tuple(Coin(50), list(1, 2, 3, 4))
                def matched = match item
                    case is tuple(is Coin(def cents), is list(def head: int, ...def tail)) if cents >= 25 then (
                        cents + head + tail.size()
                    )
                    else (-1)
                assert(matched == 54)

                # 6. Nominal user exception try / catch / finally
                var finCount = 0
                def caught = try (
                    throw AppError(404, "missing")
                ) catch e: AppError (
                    e.message + ":" + string(e.code)
                ) finally (
                    finCount += 1
                )
                assert(caught == "missing:404" and finCount == 1)
                println("PORTABLE_CORE_OK")
                """,
                StandardCharsets.UTF_8);

        String sanCxx = probeSanitizerCompiler(tmp);
        Path outExe = tmp.resolve("portable_core_bin");
        Babblec.compileNative(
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
                new AotRequest.NativeOptions("host", "baseline", "rc", sanCxx, null));
        ExecResult res = runBinary(outExe, Map.of("ASAN_OPTIONS", "detect_leaks=1"));
        Assertions.assertEquals(0, res.exitCode(), res.stderr());
        Assertions.assertEquals("PORTABLE_CORE_OK\n", res.stdout());
    }

    @Test
    public void testStaticCFfiAndDynamicDltrampFfi(@TempDir Path tmp) throws Exception {
        Path mainBa = tmp.resolve("ffi_demo.ba");
        Files.writeString(
                mainBa,
                """
                def c = import("std/ffi/c")
                def ffi = import("std/ffi")
                axiom native.c.cos: fn nothrow (x: double): double
                axiom native.c.strlen: fn nothrow (s: string): long

                assert(native.c.cos(0.0) == 1.0)
                assert(native.c.strlen("héllo") == 6L)

                # StructLayout + Ptr value types
                def layout = c.StructLayout("Pair", 16, 8)
                assert(layout.byteSize == 16 and layout.alignment == 8)
                def p0 = c.Ptr(1024L)
                assert(p0.address == 1024L and not p0.isNull() and c.Ptr.NULL.isNull())

                # Dynamic host library lookup via cosmo_dlopen / dlopen ("self")
                def lib = c.Library.open("self")
                def absSym = lib.lookup("labs", c.Signature(list("long"), "long"))
                assert(absSym.callI64(list(-42L)) == 42L)
                var missingFailed = false
                try (
                    lib.lookup("__babble_nonexistent_sym_999__", c.Signature(list(), "int"))
                ) catch e: ffi.FfiError (
                    missingFailed = (e.kind == ffi.FfiErrorKind.SYMBOL_NOT_FOUND)
                )
                assert(missingFailed)
                lib.close()
                println("FFI_OK")
                """,
                StandardCharsets.UTF_8);

        // Verify --emit-cpp emits BABBLE_ASM_CSYM for static C FFI axioms
        Path cppDir = tmp.resolve("ffi_cpp");
        Babblec.compileNative(
                mainBa,
                tmp,
                cppDir,
                true,
                new SimpleScriptContext(),
                2,
                false,
                true,
                List.of(),
                null,
                new AotRequest.NativeOptions("host", "baseline", "rc", null, null));
        String cppText = Files.readString(cppDir.resolve("program.cpp"), StandardCharsets.UTF_8);
        Assertions.assertTrue(cppText.contains("BABBLE_ASM_CSYM(\"cos\")"));
        Assertions.assertTrue(cppText.contains("BABBLE_ASM_CSYM(\"strlen\")"));

        String sanCxx = probeSanitizerCompiler(tmp);
        String hostDynCxx = sanCxx;
        if (hostDynCxx == null) {
            for (String candidate : List.of("g++", "clang++")) {
                if (CosmoToolchain.findOnPath(candidate) != null) {
                    hostDynCxx = candidate;
                    break;
                }
            }
        }
        Path outExe = tmp.resolve("ffi_bin");
        Babblec.compileNative(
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
                new AotRequest.NativeOptions("host", "baseline", "rc", hostDynCxx, null));
        ExecResult res = runBinary(outExe, Map.of("ASAN_OPTIONS", "detect_leaks=1"));
        Assertions.assertEquals(0, res.exitCode(), res.stderr());
        Assertions.assertEquals("FFI_OK\n", res.stdout());
    }

    @Test
    public void testParallelForkJoinAndStdParallelUnderSanitizers(@TempDir Path tmp)
            throws Exception {
        Path mainBa = tmp.resolve("par_demo.ba");
        Files.writeString(
                mainBa,
                """
                def par = import("std/parallel")
                def Pt = record (x: int, y: int)

                # 1. Structured parallel (...) then (...) + nested parallel (...)
                def total = parallel (
                    def a = parallel (
                        def x = 10 + 20
                        def y = 30 + 40
                    ) then (x + y)
                    def b = 100 + 200
                    def s = "shared" + "-ok"
                ) then (
                    assert(s == "shared-ok")
                    a + b
                )
                assert(total == 400)

                # 2. Exception propagation & deterministic suppressed error aggregation
                def errMsg = try (
                    parallel (
                        def bad1: int = throw exception("boom-1")
                        def bad2: int = throw exception("boom-2")
                    ) then (bad1 + bad2)
                    "none"
                ) catch e: exception (
                    "" + e.getMessage()
                )
                assert(errMsg == "boom-1" or errMsg == "boom-2")

                # 3. std/parallel data-parallel combinators across ranges, lists, and POD record arrays
                def sqs = par.map(1..64, fn (x: int): int -> (x * x), threads: 4, chunkSize: 5)
                assert(sqs.size() == 64 and sqs.get(0) == 1 and sqs.get(63) == 4096)

                def longs = par.mapLong(1L..10L, fn (x: long): long -> (x * 10L), threads: 3)
                assert(longs.size() == 10 and longs.get(9) == 100L)

                def evens = par.filter(1..50, fn (x: int): bool -> (x % 2 == 0), threads: 4, chunkSize: 7)
                assert(evens.size() == 25 and evens.get(0) == 2 and evens.get(24) == 50)

                # Non-identity seed applied once across multi-chunk reduction
                def sumPlusSeed = par.reduce(
                    1..100,
                    1000,
                    fn (a: int, b: int): int -> (a + b),
                    threads: 4,
                    chunkSize: 9
                )
                assert(sumPlusSeed == 6050)

                def arr = (array of int)(32)
                par.fill(arr, fn (i: int): int -> (i + 1), threads: 4, chunkSize: 6)
                par.mapInPlace(arr, fn (v: int): int -> (v * 2), threads: 4, chunkSize: 6)
                assert(arr.get(0) == 2 and arr.get(31) == 64)

                # Unboxed POD record array through polymorphic std/parallel
                def pts = (array of Pt).of(Pt(1, 2), Pt(3, 4), Pt(5, 6), Pt(7, 8))
                par.mapInPlace(pts, fn (p: Pt): Pt -> (Pt(p.x * 10, p.y * 10)), threads: 2, chunkSize: 1)
                def sums = par.map(pts, fn (p: Pt): int -> (p.x + p.y), threads: 2, chunkSize: 1)
                assert(sums == list(30, 70, 110, 150))

                println("PARALLEL_OK")
                """,
                StandardCharsets.UTF_8);

        String sanCxx = probeSanitizerCompiler(tmp);
        Path outExe = tmp.resolve("par_bin");
        Babblec.compileNative(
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
                new AotRequest.NativeOptions("host", "baseline", "rc", sanCxx, null));
        ExecResult res = runBinary(outExe, Map.of("ASAN_OPTIONS", "detect_leaks=1"));
        Assertions.assertEquals(0, res.exitCode(), res.stderr());
        Assertions.assertEquals("PARALLEL_OK\n", res.stdout());
    }

    @Test
    public void testNativeStdOverlaysTimeSysIoNetAndZipAssets(@TempDir Path tmp) throws Exception {
        Path workDir = tmp.resolve("work");
        Files.createDirectories(workDir);
        Path zipAssets = tmp.resolve("assets");
        Files.createDirectories(zipAssets);
        Files.writeString(zipAssets.resolve("hello.txt"), "zipped-asset", StandardCharsets.UTF_8);

        com.sun.net.httpserver.HttpServer httpSrv =
                com.sun.net.httpserver.HttpServer.create(
                        new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        httpSrv.createContext(
                "/ping",
                ex -> {
                    byte[] body = "pong-ok".getBytes(StandardCharsets.UTF_8);
                    ex.getResponseHeaders().add("Content-Type", "text/plain");
                    ex.sendResponseHeaders(200, body.length);
                    try (java.io.OutputStream os = ex.getResponseBody()) {
                        os.write(body);
                    }
                });
        httpSrv.createContext(
                "/missing",
                ex -> {
                    byte[] body = "nope".getBytes(StandardCharsets.UTF_8);
                    ex.sendResponseHeaders(404, body.length);
                    try (java.io.OutputStream os = ex.getResponseBody()) {
                        os.write(body);
                    }
                });
        httpSrv.start();
        int httpPort = httpSrv.getAddress().getPort();

        try {
            Path mainBa = tmp.resolve("std_pal_demo.ba");
            Files.writeString(
                    mainBa,
                    """
                    def time = import("std/time")
                    def sys = import("std/sys")
                    def io = import("std/io")
                    def netMod = import("std/net")
                    def text = import("std/text")

                    # 1. std/time
                    def t0 = time.clock.now()
                    time.clock.sleep(time.Duration.millis(2L))
                    def t1 = time.clock.now()
                    assert(t1.since(t0).inNanos() >= 0L)
                    assert(time.clock.epochMillis() > 1700000000000L)

                    # 2. std/sys
                    def ri = sys.runtimeInfo()
                    assert(ri.target == "native" and ri.cpuCount >= 1 and ri.os.length() > 0)
                    sys.collectCycles()
                    assert(sys.env.get("BABBLE_TEST_ENV") == "hello-native")
                    assert(sys.env.all().get("BABBLE_TEST_ENV") == "hello-native")
                    assert(sys.args.size() == 3 and sys.args.get(0) == "--alpha")
                    def rnd = sys.secureRandomBytes(16)
                    assert(rnd.size() == 16)
                    def pr = sys.process.exec(list("/bin/echo", "subproc-hi"))
                    assert(pr.exitCode == 0 and pr.stdout.trim() == "subproc-hi")

                    # 3. std/io
                    def base = sys.args.get(1)
                    def sub = io.Path(base).join("nested").raw
                    io.fs.mkdirs(sub)
                    def fpath = io.Path(sub).join("msg.txt").raw
                    io.writeText(fpath, "bonjour native")
                    assert(io.readText(fpath) == "bonjour native")
                    def st = io.fs.stat(fpath)
                    assert(st.isFile and not st.isDir and st.size == 14L)
                    assert(io.fs.listDir(sub).contains("msg.txt"))
                    def moved = io.Path(sub).join("moved.txt").raw
                    io.fs.rename(fpath, moved)
                    assert(io.fs.exists(moved) and not io.fs.exists(fpath))
                    assert(io.fs.remove(moved))

                    # 4. std/net: DNS, UDP loopback, TCP loopback, and HTTP/1.1 loopback
                    assert(netMod.net.resolve("127.0.0.1").size() >= 1)

                    def udpSrv = netMod.net.bindUdp(netMod.SocketAddr("127.0.0.1", 0))
                    def udpCli = netMod.net.bindUdp(netMod.SocketAddr("127.0.0.1", 0))
                    def pingBytes = text.encodeUtf8("ping")
                    assert(udpCli.sendTo(pingBytes, udpSrv.localAddr()) == 4)
                    def pkt = udpSrv.recvFrom(64)
                    assert(text.decodeUtf8(pkt.data) == "ping" and pkt.sender.port == udpCli.localAddr().port)
                    udpCli.close()
                    udpSrv.close()

                    # TCP listener + client handshake
                    def listener = netMod.net.listen(netMod.SocketAddr("127.0.0.1", 0))
                    def lAddr = listener.localAddr()
                    def tcpCli = netMod.net.connect(lAddr, time.Duration.millis(2000L))
                    def tcpSrv = listener.accept()
                    assert(tcpCli.write(pingBytes) == 4)
                    tcpCli.flush()
                    def tcpBuf = (array of byte)(4)
                    assert(tcpSrv.read(tcpBuf) == 4 and text.decodeUtf8(tcpBuf) == "ping")
                    tcpCli.close()
                    tcpSrv.close()
                    listener.close()

                    # HTTP/1.1 GET 200, POST 200, and GET 404
                    def httpBase = "http://127.0.0.1:" + sys.args.get(2)
                    def r200 = netMod.http.get(httpBase + "/ping")
                    assert(r200.status == 200 and r200.text() == "pong-ok")
                    def hdrs = map of (string, string) (entry("X-Babble", "native"))
                    def rPost = netMod.http.send(netMod.HttpRequest("POST", httpBase + "/ping", freeze(move(hdrs)), "payload"))
                    assert(rPost.status == 200 and rPost.text() == "pong-ok")
                    def r404 = netMod.http.get(httpBase + "/missing")
                    assert(r404.status == 404 and r404.text() == "nope")
                    println("STD_PAL_OK")
                    """,
                    StandardCharsets.UTF_8);

            String sanCxx = probeSanitizerCompiler(tmp);
            Path outExe = tmp.resolve("std_pal_bin");
            Babblec.compileNative(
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
                    new AotRequest.NativeOptions("host", "baseline", "rc", sanCxx, zipAssets));
            byte[] exeBytes = Files.readAllBytes(outExe);
            Assertions.assertTrue(
                    new String(exeBytes, StandardCharsets.ISO_8859_1).contains("hello.txt"),
                    "Expected -zip asset trailer in native executable");
            ExecResult res =
                    runBinary(
                            outExe,
                            Map.of(
                                    "ASAN_OPTIONS",
                                    "detect_leaks=1",
                                    "BABBLE_TEST_ENV",
                                    "hello-native"),
                            "--alpha",
                            workDir.toAbsolutePath().toString(),
                            Integer.toString(httpPort));
            Assertions.assertEquals(0, res.exitCode(), res.stderr());
            Assertions.assertEquals("STD_PAL_OK\n", res.stdout());
        } finally {
            httpSrv.stop(0);
        }
    }

    @Test
    public void testRestrictSimdCpuAndSlabAllocatorCrossThread(@TempDir Path tmp) throws Exception {
        // 1. Verify dual-arch cosmoc++ vs single-arch -cpu x86-64-v3 / native flag construction
        CosmoToolchain.ResolvedCompiler fakeDualCosmo =
                new CosmoToolchain.ResolvedCompiler("cosmoc++", true, false);
        List<String> cosmoV3Cmd =
                CosmoToolchain.buildCompileCommand(
                        fakeDualCosmo,
                        new NativeCompileOptions(
                                false, false, true, 2, "fat", "x86-64-v3", "rc", null, null),
                        tmp.resolve("a.cpp"),
                        tmp,
                        tmp.resolve("a.com"));
        Assertions.assertTrue(
                cosmoV3Cmd.contains("-Xx86_64-march=x86-64-v3")
                        && cosmoV3Cmd.contains("-Xaarch64-march=armv8.2-a+simd"),
                "Expected dual-arch -Xx86_64-march / -Xaarch64-march flags: " + cosmoV3Cmd);

        // 2. Emit C++17 and verify BABBLE_RESTRICT appears on provably disjoint concrete pointer
        //    parameters, and is omitted when two parameters of the same concrete array type may
        //    alias.
        Path mainBa = tmp.resolve("simd_slab_demo.ba");
        Files.writeString(
                mainBa,
                """
                def sys = import("std/sys")
                def par = import("std/parallel")

                def scaleByMask = fn (dst: mut array of double, mask: array of int): double -> (
                    var acc = 0.0
                    def n = dst.size()
                    for i in 0..<n do (
                        def v = dst.get(i) * double(mask.get(i))
                        dst.set(i, v)
                        acc += v
                    )
                    acc
                )

                def mayAliasSameType = fn (a: mut array of double, b: mut array of double): double -> (
                    a.set(0, b.get(0) + 1.0)
                    a.get(0)
                )

                def Box = class (def v: int)
                def CyclicNode = class (def id: int, var next: mut shared CyclicNode? = null)

                # Exercise SIMD ASCII + mixed-UTF-8 length & Java hashCode across all vector tail lengths
                var baseAscii = ""
                for len in 0..96 do (
                    assert(baseAscii.length() == len)
                    var expectedH = 0
                    for k in 0..<len do (
                        expectedH = 31 * expectedH + int(baseAscii.charAt(k))
                    )
                    assert(baseAscii.hashCode() == expectedH)
                    baseAscii = baseAscii + char(int('A') + (len % 26))
                )
                def mixed = "0123456789abcdef0123456789abcdef-é-🚀-0123456789abcdef0123456789abcdef"
                assert(mixed.length() == 70)
                var mixedExpectedH = 0
                for k in 0..<mixed.length() do (
                    mixedExpectedH = 31 * mixedExpectedH + int(mixed.charAt(k))
                )
                assert(mixed.hashCode() == mixedExpectedH)

                # Exercise SIMD u32/u64 array fill + disjoint BABBLE_RESTRICT kernel + same-type alias
                def dArr = (array of double)(40)
                def mArr = (array of int)(40)
                for i in 0..<dArr.size() do (dArr.set(i, 2.5))
                for i in 0..<mArr.size() do (mArr.set(i, 4))
                assert(scaleByMask(dArr, mArr) == 400.0)
                def otherArr = (array of double)(4)
                otherArr.set(0, 10.0)
                assert(mayAliasSameType(dArr, otherArr) == 11.0)

                # Exercise non-ASan 64 KiB thread-local size-classed slab allocator:
                # (a) Single-thread churn across small (32..512 B), large (> 512 B), and cyclic allocations
                var churnSum = 0
                for iter in 0..<15000 do (
                    def b = Box(iter)
                    def s = "item-" + iter + "-padding-for-slab-size-classes"
                    churnSum += b.v + s.length()
                    if (iter % 500) == 0 then (
                        def big = (array of long)(128) # > 512 B large-malloc path
                        big.set(127, long(iter))
                        churnSum += int(big.get(127))
                        def c1: mut shared CyclicNode = CyclicNode(iter)
                        def c2: mut shared CyclicNode = CyclicNode(iter + 1)
                        c1.next = c2
                        c2.next = c1
                    )
                )
                sys.collectCycles()

                # (b) Cross-thread allocation & remote_free reclamation across parallel (...) workers
                def sharedBoxes = par.map(0..<2000, fn (i: int): shared Box -> (Box(i * 3)), threads: 4, chunkSize: 32)
                assert(sharedBoxes.size() == 2000 and sharedBoxes.get(1999).v == 5997)
                # Re-allocate on main thread after sharedBoxes drops to exercise remote_free draining
                def after = par.reduce(0..<2000, 0, fn (x: int): int -> (Box(x).v), fn (a: int, b: int): int -> (a + b), threads: 4, chunkSize: 64)
                assert(after == 1999000)
                println("SIMD_SLAB_OK:" + churnSum)
                """,
                StandardCharsets.UTF_8);

        Path cppDir = tmp.resolve("cpp_out");
        Babblec.compileNative(
                mainBa,
                tmp,
                cppDir,
                true,
                new SimpleScriptContext(),
                2,
                false,
                true,
                List.of(),
                null,
                new AotRequest.NativeOptions("fat", "x86-64-v3", "rc", null, null));
        String emittedCpp = Files.readString(cppDir.resolve("program.cpp"), StandardCharsets.UTF_8);
        Assertions.assertTrue(
                emittedCpp.contains("BABBLE_RESTRICT"),
                "Expected BABBLE_RESTRICT on disjoint scaleByMask array pointer parameters");
        for (String line : emittedCpp.split("\n")) {
            if (line.contains("mayAliasSameType(") && line.startsWith("static ")) {
                Assertions.assertFalse(
                        line.contains("BABBLE_RESTRICT"),
                        "Must omit BABBLE_RESTRICT when two mut shared params share type: " + line);
            }
        }

        // Compile & run in non-ASan release mode so the 64 KiB thread-local slab allocator and
        // AVX2/v128 SIMD dispatch table execute directly!
        Path releaseExe = tmp.resolve("simd_slab_rel");
        Babblec.compileNative(
                mainBa,
                tmp,
                releaseExe,
                false,
                new SimpleScriptContext(),
                2,
                false,
                true,
                List.of(),
                null,
                new AotRequest.NativeOptions("host", "baseline", "rc", null, null));
        ExecResult relRes = runBinary(releaseExe, Map.of());
        Assertions.assertEquals(0, relRes.exitCode(), relRes.stderr());
        Assertions.assertTrue(
                relRes.stdout().startsWith("SIMD_SLAB_OK:"),
                "Unexpected stdout: " + relRes.stdout());
    }

    @Test
    public void testSwissTableBlockScopesAndInterfacePropertyITables(@TempDir Path tmp)
            throws Exception {
        Path mainBa = tmp.resolve("opt_suite.ba");
        Files.writeString(
                mainBa,
                """
                export def PodSpan = record (line: int, col: int)

                def CollideKey = record (a: int, b: int)

                export def BaseNode = interface (
                    def span: PodSpan
                    def tag: string
                )

                export def SubNode = interface extends BaseNode (
                    def count: int
                )

                def NodeImpl = class (
                    def span: PodSpan,
                    def tag: string,
                    var count: int
                ) implements SubNode

                def AltNode = class (
                    def span: PodSpan,
                    def tag: string,
                    var count: int
                ) implements SubNode

                def LeafNode = record (
                    span: PodSpan,
                    tag: string,
                    count: int
                ) implements SubNode

                export def BoxIface of T = interface (
                    def item: T
                )

                def IntBox = class (def item: int) implements BoxIface of int
                def StrBox = class (def item: string) implements BoxIface of string

                export def NamedIface = interface (
                    def name: string
                    def ordinal: int
                )

                def TagEnum = enum implements NamedIface (
                    def ALPHA;
                    def BETA
                )

                export def readSpanLine = fn (n: BaseNode): int -> (n.span.line)
                export def readSubTagAndCount = fn (n: SubNode): string -> (n.tag + ":" + n.count)
                export def readSafeLine = fn (n: SubNode?): int? -> (n?.span?.line)
                export def readEnumProp = fn (x: NamedIface): string -> (x.name + ":" + x.ordinal)
                export def readIntBox = fn (b: BoxIface of int): int -> (b.item + 1)
                export def readStrBox = fn (b: BoxIface of string): string -> (b.item + "!")

                def evalBranch = fn (mode: int, key: string): string -> (
                    if mode == 1 then (
                        def firstArmLocal = "[" + key + "]"
                        firstArmLocal + "!"
                    ) else (
                        def secondArmLocal = "<" + key + ">"
                        secondArmLocal + "?"
                    )
                )

                def tailSumLoop = fn (n: int, acc: int): int -> (
                    def step = n * 2
                    if n <= 0 then (acc) else (
                        def nextAcc = acc + step
                        recurse(n - 1, nextAcc)
                    )
                )

                def AstExpr = interface ()
                def LitNode = record (v: int) implements AstExpr
                def NegNode = class (def inner: shared AstExpr) implements AstExpr
                def AddNode = class (def left: shared AstExpr, def right: shared AstExpr) implements AstExpr
                def evalAstTail = fn (e: shared AstExpr, sign: int): int -> (
                    if e is LitNode then (return sign * e.v)
                    if e is NegNode then (return recurse(e.inner, -sign))
                    if e is AddNode then (return evalAstTail(e.left, sign) + evalAstTail(e.right, sign))
                    0
                )
                def evalAstMatch = fn (e: shared AstExpr): int -> (
                    match e
                        case def n: AddNode if n.left is LitNode then (1000 + evalAstMatch(n.right))
                        case def n: AddNode then (evalAstMatch(n.left) + evalAstMatch(n.right))
                        case def n: LitNode then (n.v)
                        case def n: NegNode then (-evalAstMatch(n.inner))
                        else (0)
                )

                # 1. SwissTable map/set unboxed int32_t / string / record / null / sorted tests
                def m: mut map of (int?, string) = map()
                assert(m.size() == 0)
                for i in 0..<250 do (
                    m.put(i, "v" + i)
                )
                assert(m.size() == 250)
                assert(m.get(0) == "v0")
                assert(m.get(249) == "v249")
                assert(m.get(999) == null)
                assert(m.containsKey(128) and not m.containsKey(-5))
                var seqLog = ""
                def godKey = fn io (x: int): int -> (seqLog += "K"; x)
                def godDef = fn io (): string -> (seqLog += "D"; "fallback")
                assert(m.getOrDefault(128, godDef()) == "v128")
                assert(m.getOrDefault(godKey(5000), godDef()) == "fallback")
                assert(seqLog == "DKD")

                # Remove last, middle, first + re-insert + keySet back-removal
                assert(m.remove(249) == "v249")
                assert(m.remove(100) == "v100")
                assert(m.remove(0) == "v0")
                assert(m.size() == 247 and m.get(100) == null and m.get(200) == "v200")
                def ks = m.keySet()
                assert(ks.remove(200) and not m.containsKey(200))
                assert(ks.remove(248) and not m.containsKey(248))
                assert(m.size() == 245)

                # Null key/value, string keys, colliding record keys, clear + shrink below threshold
                m.clear()
                assert(m.size() == 0 and m.get(1) == null)
                def sm: mut map of (string?, int) = map()
                sm.put("a", 1); sm.put("b", 2); sm.put("c", 3); sm.put("d", 4); sm.put("e", 5); sm.put("f", 6)
                sm.put(null, 99)
                assert(sm.containsKey(null) and sm.get(null) == 99 and sm.get("f") == 6)
                assert(sm.remove("a") == 1 and sm.remove("b") == 2 and sm.remove("c") == 3)
                assert(sm.size() == 4 and sm.get(null) == 99 and sm.get("e") == 5)

                def cm: mut map of (any?, int) = map()
                for c in 0..<20 do (cm.put(CollideKey(c, -31 * c), c * 10))
                cm.put(null, -1)
                cm.put(0L, -2)
                assert(cm.get(CollideKey(17, -31 * 17)) == 170 and cm.remove(CollideKey(0, 0)) == 0)
                assert(cm.get(CollideKey(1, -31)) == 10 and cm.containsKey(CollideKey(19, -31 * 19)))
                assert(cm.get(null) == -1 and cm.get(0L) == -2)

                def ss: mut set of string = set()
                for k in 0..<30 do (ss.add("s" + k))
                assert(ss.contains("s0") and ss.contains("s29") and not ss.contains("missing"))
                assert(ss.remove("s15") and not ss.contains("s15"))

                def tm = sortedmap(entry(100, "hundred"), entry(5, "five"), entry(300, "threehundred"))
                assert(tm.get(100) == "hundred" and tm.containsKey(300) and not tm.containsKey(7))
                assert(tm.firstKey() == 5 and tm.lastKey() == 300)

                def ts = sortedset(10, 200, 30, 400, 50)
                assert(ts.contains(200) and ts.remove(30) and not ts.contains(30))
                var nullThrew = false
                try (
                    def _x = ts.contains(null)
                ) catch _ (
                    nullThrew = true
                )
                assert(nullThrew)

                # 2. Interface field properties & block-scoped locals
                def n1: mut NodeImpl = NodeImpl(PodSpan(12, 4), "root", 10)
                def n2: mut AltNode = AltNode(PodSpan(34, 8), "alt", 3)
                def n3 = LeafNode(PodSpan(56, 9), "leaf", 5)
                assert(readSpanLine(n1) == 12 and readSpanLine(n2) == 34 and readSpanLine(n3) == 56)
                n1.count += 7
                assert(readSubTagAndCount(n1) == "root:17" and n1.count == 17)
                assert(readSubTagAndCount(n3) == "leaf:5")
                def maybeNone: SubNode? = null
                def maybeSome: SubNode? = n3
                assert(readSafeLine(maybeNone) == null and readSafeLine(maybeSome) == 56)
                assert(readEnumProp(TagEnum.BETA) == "BETA:1")
                assert(readIntBox(IntBox(41)) == 42 and readStrBox(StrBox("ok")) == "ok!")
                assert(evalBranch(1, "ok") == "[ok]!" and evalBranch(2, "no") == "<no>?")
                assert(tailSumLoop(5, 0) == 30)

                # Block scoping with break/continue + try/finally
                var loopSum = 0
                for idx in 0..<10 do (
                    if (idx % 2) == 0 then (continue)
                    def sq = idx * idx
                    loopSum += sq
                    if idx == 7 then (break)
                )
                assert(loopSum == (1 + 9 + 25 + 49))
                def astTree: shared AstExpr = AddNode(NegNode(LitNode(5)), AddNode(LitNode(12), LitNode(8)))
                assert(evalAstTail(astTree, 1) == 15)
                assert(evalAstMatch(astTree) == 1003)
                def astFallthrough: shared AstExpr = AddNode(NegNode(LitNode(2)), LitNode(9))
                assert(evalAstMatch(astFallthrough) == 7)
                def negLit = LitNode(4)
                assert(negLit is LitNode and negLit is AstExpr)
                println("OPT_SUITE_OK")
                """,
                StandardCharsets.UTF_8);

        Path cppDir = tmp.resolve("cpp_out");
        Babblec.compileNative(
                mainBa,
                tmp,
                cppDir,
                true,
                new SimpleScriptContext(),
                2,
                false,
                true,
                List.of(),
                null,
                new AotRequest.NativeOptions("host", "baseline", "rc", null, null));
        String emittedCpp = Files.readString(cppDir.resolve("program.cpp"), StandardCharsets.UTF_8);
        Assertions.assertTrue(
                emittedCpp.contains("->get_val_i32("), "Expected unboxed i32 map get");
        Assertions.assertTrue(
                emittedCpp.contains("->contains_str("), "Expected unboxed str set contains");
        String readSpanBody = extractCppFnDef(emittedCpp, "readSpanLine(");
        Assertions.assertTrue(
                readSpanBody.contains("babble::bb_itable_direct(g_itable_i"),
                "Expected ITable direct property dispatch in readSpanLine: " + readSpanBody);
        Assertions.assertFalse(
                readSpanBody.contains("bb_dynamic_get_member"),
                "Interface .span must lower via ITable instead of bb_dynamic_get_member: "
                        + readSpanBody);
        String evalBranchBody = extractCppFnDef(emittedCpp, "_evalBranch(");
        Assertions.assertTrue(
                evalBranchBody.contains("babble::RcStr v_firstArmLocal_"),
                "Expected block-scoped declaration for firstArmLocal: " + evalBranchBody);
        String evalAstTailBody = extractCppFnDef(emittedCpp, "_evalAstTail(");
        Assertions.assertTrue(
                evalAstTailBody.contains("->hdr.type_id =="),
                "Expected inline type_id check in evalAstTail: " + evalAstTailBody);
        Assertions.assertFalse(
                evalAstTailBody.contains("babble::BabbleAny _is_t"),
                "Unexpected BabbleAny _is_t copy in evalAstTail: " + evalAstTailBody);
        Assertions.assertFalse(
                evalAstTailBody.contains("_is_"),
                "Unexpected _is_ temporary copy in evalAstTail: " + evalAstTailBody);
        Assertions.assertFalse(
                evalAstTailBody.contains("shared_ptr<"),
                "Unexpected shared_ptr retain on narrowed field read in evalAstTail: "
                        + evalAstTailBody);
        Assertions.assertFalse(
                evalAstTailBody.contains("->to_pod()"),
                "Unexpected PodBox->to_pod() copy in evalAstTail: " + evalAstTailBody);

        Path releaseExe = tmp.resolve("opt_suite_rel");
        Babblec.compileNative(
                mainBa,
                tmp,
                releaseExe,
                false,
                new SimpleScriptContext(),
                2,
                false,
                true,
                List.of(),
                null,
                new AotRequest.NativeOptions("host", "baseline", "rc", null, null));
        ExecResult relRes = runBinary(releaseExe, Map.of());
        Assertions.assertEquals(0, relRes.exitCode(), relRes.stderr());
        Assertions.assertEquals("OPT_SUITE_OK\n", relRes.stdout());

        String sanCxx = probeSanitizerCompiler(tmp);
        if (sanCxx != null) {
            Path sanExe = tmp.resolve("opt_suite_san");
            Babblec.compileNative(
                    mainBa,
                    tmp,
                    sanExe,
                    false,
                    new SimpleScriptContext(),
                    2,
                    false,
                    true,
                    List.of(),
                    null,
                    new AotRequest.NativeOptions("host", "baseline", "rc", sanCxx, null));
            ExecResult sanRes = runBinary(sanExe, Map.of());
            Assertions.assertEquals(0, sanRes.exitCode(), sanRes.stderr());
            Assertions.assertEquals("OPT_SUITE_OK\n", sanRes.stdout());
        }

        // Interface-only program (0 concrete classes): verify g_itable_i* is still emitted
        Path ifaceOnlyBa = tmp.resolve("iface_only.ba");
        Files.writeString(
                ifaceOnlyBa,
                """
                def Holder = interface (def x: int)
                println("IF_ONLY_OK")
                """,
                StandardCharsets.UTF_8);
        Path ifaceOnlyExe = tmp.resolve("iface_only_bin");
        Babblec.compileNative(
                ifaceOnlyBa,
                tmp,
                ifaceOnlyExe,
                false,
                new SimpleScriptContext(),
                2,
                false,
                true,
                List.of(),
                null,
                new AotRequest.NativeOptions("host", "baseline", "rc", null, null));
        ExecResult ifOnlyRes = runBinary(ifaceOnlyExe, Map.of());
        Assertions.assertEquals(0, ifOnlyRes.exitCode(), ifOnlyRes.stderr());
        Assertions.assertEquals("IF_ONLY_OK\n", ifOnlyRes.stdout());
    }

    @Test
    public void testConcurrentAbseilObjectBuildAndSanitizerTailLoop(@TempDir Path tmp)
            throws Exception {
        NativeCompileOptions opts = NativeCompileOptions.defaults(2, false);
        CosmoToolchain.ResolvedCompiler compiler = CosmoToolchain.resolveCompiler(opts);
        Path srcDir = AbseilToolchainSupport.ensureExtractedSourceDir();
        Path coldCache = tmp.resolve("cold_absl_cache");
        int workers = 12;
        var ready = new java.util.concurrent.CountDownLatch(workers);
        var go = new java.util.concurrent.CountDownLatch(1);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(workers);
        try {
            List<java.util.concurrent.Future<Path>> futures = new java.util.ArrayList<>(workers);
            for (int i = 0; i < workers; i++) {
                futures.add(
                        pool.submit(() -> {
                            ready.countDown();
                            go.await();
                            return AbseilToolchainSupport.ensureCompiledObject(
                                    compiler, opts, coldCache, srcDir);
                        }));
            }
            ready.await();
            go.countDown();
            Path expected = futures.get(0).get();
            Assertions.assertTrue(Files.isRegularFile(expected));
            for (java.util.concurrent.Future<Path> f : futures) {
                Assertions.assertEquals(expected, f.get());
            }
        } finally {
            pool.shutdownNow();
        }

        // Sanitizer builds use tail-loop lowering instead of BABBLE_MUSTTAIL so Clang ASan
        // use-after-scope cleanups do not reject tail calls inside nested scopes.
        NativeCompileOptions sanDesignOpts =
                new NativeCompileOptions(
                        false,
                        false,
                        false,
                        2,
                        "host",
                        "baseline",
                        "rc",
                        "clang++ -fsanitize=address,leak,undefined",
                        null);
        CppProgramLinker.LinkResult sanLink =
                NativeAotCompiler.compileInMemory(
                        """
                        def tailSumLoop = fn (n: int, acc: int): int -> (
                            def step = n * 2
                            if n <= 0 then (acc) else (
                                def nextAcc = acc + step
                                recurse(n - 1, nextAcc)
                            )
                        )
                        println(tailSumLoop(20000, 0))
                        """,
                        "san_tail.ba",
                        Map.of(),
                        null,
                        sanDesignOpts);
        Assertions.assertTrue(sanLink.ok(), () -> sanLink.errors().toString());
        String sanFn = sanLink.model().printCanonical(new IrTarget.Fn("tailSumLoop"));
        Assertions.assertFalse(sanFn.contains("BABBLE_MUSTTAIL"), sanFn);
        Assertions.assertTrue(sanFn.contains("_bb_tail_entry:"), sanFn);
    }

    private static String extractCppFnDef(String cpp, String nameWithParen) {
        int pos = 0;
        while (true) {
            int idx = cpp.indexOf(nameWithParen, pos);
            Assertions.assertTrue(idx >= 0, "Expected C++ function definition: " + nameWithParen);
            int lineEnd = cpp.indexOf('\n', idx);
            String sigLine = lineEnd > idx ? cpp.substring(idx, lineEnd) : cpp.substring(idx);
            if (sigLine.endsWith("{")) {
                int bodyEnd = cpp.indexOf("\n}\n", idx);
                return bodyEnd > idx ? cpp.substring(idx, bodyEnd) : cpp.substring(idx);
            }
            pos = idx + nameWithParen.length();
        }
    }
}
