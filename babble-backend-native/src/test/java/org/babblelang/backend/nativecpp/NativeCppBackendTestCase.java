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

                ;; <= 32 B pure-scalar record lowered to register/inline Pod_* C++ struct (BIP050-D5)
                def Vec2 = record (x: double, y: double) (
                    def plus = fn (o: Vec2): Vec2 -> (Vec2(this.x + o.x, this.y + o.y))
                    def normSq = fn (): double -> (this.x * this.x + this.y * this.y)
                )

                ;; Heap record (> 32 B / string member) for 2x3 smart pointer & loan_ptr tests
                def TagBox = record (label: string, score: int) ()

                def borrowOrAlloc = fn (makeNew: bool, existing: TagBox): borrowed TagBox -> (
                    if makeNew then (TagBox("fresh", 99)) else (existing)
                )

                export def MutBuf = class (var total: int) (
                    def bump = fn mut (d: int) -> (this.total += d)
                )

                ;; Cyclic mut shared class graph + self-referential var closure cycle (BIP050-D3)
                def Node = class (def id: int, var next: mut shared Node? = null) ()

                def buildAndCollectCycles = fn io (): int -> (
                    for i in 0..<20 then (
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

                ;; 1. PodRecord value struct + inline POD array + nullable PodRecord loan_ptr
                def pts = (array of Vec2).of(Vec2(1.0, 2.0), Vec2(3.0, 4.0))
                def sum = pts.get(0) + pts.get(1)
                assert(sum == Vec2(4.0, 6.0) and sum.normSq() == 52.0)
                def maybeVec = fn (ok: bool): Vec2? -> (if ok then (Vec2(7.0, 8.0)) else (null))
                assert(maybeVec(true) == Vec2(7.0, 8.0) and maybeVec(false) == null)

                export def freezeMut = fn (b: mut unique MutBuf): unique MutBuf -> (
                    b.bump(32)
                    freeze(move(b))
                )

                ;; 2. mut unique -> mutation -> freeze -> const shared + borrowed loan_ptr
                def uBuf: mut unique MutBuf = MutBuf(10)
                def frozenBuf = freezeMut(move(uBuf))
                assert(frozenBuf.total == 42)

                def baseTag = TagBox("borrowed", 7)
                assert(borrowOrAlloc(false, baseTag).label == "borrowed")
                assert(borrowOrAlloc(true, baseTag).score == 99)

                ;; 3. Generational cycle collector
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

                ;; Unboxed PodRecord implementing two interfaces ($u0 companion + intersection bitset)
                def Coin = record (cents: int) implements Describable, Weighted (
                    def tag = fn (): string -> ("coin:" + string(this.cents))
                    def weight = fn (): int -> (this.cents)
                )

                ;; Heap class overriding default interface method and calling super(Describable).describe()
                def Bag = class (def label: string, def w: int) implements Describable, Weighted (
                    def tag = fn (): string -> (this.label)
                    def weight = fn (): int -> (this.w)
                    def describe = fn (): string -> ("bag=" + super(Describable).describe())
                )

                def checkBoth = fn (x: any): int -> (
                    if x is (Describable & Weighted) then (x.weight()) else (-1)
                )

                ;; Value-backed enum + range + fromValue
                def Tier = enum of string (
                    def BRONZE = "b"
                    def SILVER = "s"
                    def GOLD = "g"
                )

                ;; Open nominal user exception hierarchy
                def AppError = record (code: int, message: string) ()

                ;; Overload set + variadic tuple-pack forwarding
                def fmt = overload (
                    fn (n: int): string -> ("i:" + string(n)),
                    fn (s: string): string -> ("s:" + s)
                )
                def applyAll = fn of (Args..., R) calling f (f: fn (Args...): R, args: Args...): R -> (
                    f(...args)
                )

                ;; 1. Interface $ITable + $u0 PodRecord dispatch + default/super + classof
                def c: Describable = Coin(25)
                def b: Describable = Bag("loot", 100)
                assert(c.describe() == "[coin:25]" and b.describe() == "bag=[loot]")
                assert(checkBoth(Coin(10)) == 10 and checkBoth("nope") == -1)
                assert(classof(Coin(5)) == Coin and classof(Bag("x", 1)) == Bag)

                ;; 2. Enums & enum ranges
                assert(Tier.fromValue("s") == Tier.SILVER and Tier.fromValue("z") == null)
                var tierCodes = ""
                for t in Tier.BRONZE..Tier.GOLD then (tierCodes = tierCodes + t.value)
                assert(tierCodes == "bsg" and Tier.SILVER in Tier.BRONZE..Tier.GOLD)

                ;; 3. Closures (local var BabbleCell), overloads, union-split dispatch, and tuple-pack forwarding
                def checkClosureCell = fn io (): int -> (
                    var acc = 0
                    def addAcc = fn io (d: int): int -> (acc += d; acc)
                    assert(applyAll(addAcc, 5) == 5)
                    applyAll(addAcc, 7)
                )
                assert(checkClosureCell() == 12)
                def pickFmt = fn (v: int | string): string -> (fmt(v))
                assert(pickFmt(7) == "i:7" and pickFmt("hi") == "s:hi")

                ;; 4. Collections, live subList view, sortedset/sortedmap, and lazy infinite std/func
                def xs = list(10, 20, 30, 40)
                xs.subList(1, 3).set(0, 99)
                assert(xs == list(10, 99, 30, 40))
                def ss = sortedset(3, 1, 2, 1)
                assert(ss.first() == 1 and ss.last() == 3 and ss.size() == 3)
                def sm = sortedmap(entry("b", 2), entry("a", 1))
                assert(sm.firstKey() == "a" and sm.get("b") == 2)
                def firstFive = func.iterate(1, fn (n: int): int -> (n * 2)).take(5).toList()
                assert(firstFive == list(1, 2, 4, 8, 16))

                ;; 5. Destructuring match (records, tuples, sequences with rest)
                def item: any = tuple(Coin(50), list(1, 2, 3, 4))
                def matched = match item
                    case is tuple(is Coin(def cents), is list(def head: int, ...def tail)) if cents >= 25 then (
                        cents + head + tail.size()
                    )
                    else (-1)
                assert(matched == 54)

                ;; 6. Nominal user exception try / catch / finally
                var finCount = 0
                def caught = try (
                    throw AppError(404, "missing")
                ) catch e: AppError then (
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

                ;; StructLayout + Ptr value types
                def layout = c.StructLayout("Pair", 16, 8)
                assert(layout.byteSize == 16 and layout.alignment == 8)
                def p0 = c.Ptr(1024L)
                assert(p0.address == 1024L and not p0.isNull() and c.Ptr.NULL.isNull())

                ;; Dynamic host library lookup via cosmo_dlopen / dlopen ("self")
                def lib = c.Library.open("self")
                def absSym = lib.lookup("labs", c.Signature(list("long"), "long"))
                assert(absSym.callI64(list(-42L)) == 42L)
                var missingFailed = false
                try (
                    lib.lookup("__babble_nonexistent_sym_999__", c.Signature(list(), "int"))
                ) catch e: ffi.FfiError then (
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
                def Pt = record (x: int, y: int) ()

                ;; 1. Structured parallel (...) then (...) + nested parallel (...)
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

                ;; 2. Exception propagation & deterministic suppressed error aggregation
                def errMsg = try (
                    parallel (
                        def bad1: int = throw exception("boom-1")
                        def bad2: int = throw exception("boom-2")
                    ) then (bad1 + bad2)
                    "none"
                ) catch e: exception then (
                    "" + e.getMessage()
                )
                assert(errMsg == "boom-1" or errMsg == "boom-2")

                ;; 3. std/parallel data-parallel combinators across ranges, lists, and POD record arrays
                def sqs = par.map(1..64, fn (x: int): int -> (x * x), threads: 4, chunkSize: 5)
                assert(sqs.size() == 64 and sqs.get(0) == 1 and sqs.get(63) == 4096)

                def longs = par.mapLong(1L..10L, fn (x: long): long -> (x * 10L), threads: 3)
                assert(longs.size() == 10 and longs.get(9) == 100L)

                def evens = par.filter(1..50, fn (x: int): bool -> (x mod 2 == 0), threads: 4, chunkSize: 7)
                assert(evens.size() == 25 and evens.get(0) == 2 and evens.get(24) == 50)

                ;; Non-identity seed applied once across multi-chunk reduction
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

                ;; Unboxed POD record array through polymorphic std/parallel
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

                    ;; 1. std/time
                    def t0 = time.clock.now()
                    time.clock.sleep(time.Duration.millis(2L))
                    def t1 = time.clock.now()
                    assert(t1.since(t0).inNanos() >= 0L)
                    assert(time.clock.epochMillis() > 1700000000000L)

                    ;; 2. std/sys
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

                    ;; 3. std/io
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

                    ;; 4. std/net: DNS, UDP loopback, TCP loopback, and HTTP/1.1 loopback
                    assert(netMod.net.resolve("127.0.0.1").size() >= 1)

                    def udpSrv = netMod.net.bindUdp(netMod.SocketAddr("127.0.0.1", 0))
                    def udpCli = netMod.net.bindUdp(netMod.SocketAddr("127.0.0.1", 0))
                    def pingBytes = text.encodeUtf8("ping")
                    assert(udpCli.sendTo(pingBytes, udpSrv.localAddr()) == 4)
                    def pkt = udpSrv.recvFrom(64)
                    assert(text.decodeUtf8(pkt.data) == "ping" and pkt.sender.port == udpCli.localAddr().port)
                    udpCli.close()
                    udpSrv.close()

                    ;; TCP listener + client handshake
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

                    ;; HTTP/1.1 GET 200, POST 200, and GET 404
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
                    for i in 0..<n then (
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

                def Box = class (def v: int) ()
                def CyclicNode = class (def id: int, var next: mut shared CyclicNode? = null) ()

                ;; Exercise SIMD ASCII + mixed-UTF-8 length & Java hashCode across all vector tail lengths
                var baseAscii = ""
                for len in 0..96 then (
                    assert(baseAscii.length() == len)
                    var expectedH = 0
                    for k in 0..<len then (
                        expectedH = 31 * expectedH + int(baseAscii.charAt(k))
                    )
                    assert(baseAscii.hashCode() == expectedH)
                    baseAscii = baseAscii + char(int('A') + (len mod 26))
                )
                def mixed = "0123456789abcdef0123456789abcdef-é-🚀-0123456789abcdef0123456789abcdef"
                assert(mixed.length() == 70)
                var mixedExpectedH = 0
                for k in 0..<mixed.length() then (
                    mixedExpectedH = 31 * mixedExpectedH + int(mixed.charAt(k))
                )
                assert(mixed.hashCode() == mixedExpectedH)

                ;; Exercise SIMD u32/u64 array fill + disjoint BABBLE_RESTRICT kernel + same-type alias
                def dArr = (array of double)(40)
                def mArr = (array of int)(40)
                for i in 0..<dArr.size() then (dArr.set(i, 2.5))
                for i in 0..<mArr.size() then (mArr.set(i, 4))
                assert(scaleByMask(dArr, mArr) == 400.0)
                def otherArr = (array of double)(4)
                otherArr.set(0, 10.0)
                assert(mayAliasSameType(dArr, otherArr) == 11.0)

                ;; Exercise non-ASan 64 KiB thread-local size-classed slab allocator:
                ;; (a) Single-thread churn across small (32..512 B), large (> 512 B), and cyclic allocations
                var churnSum = 0
                for iter in 0..<15000 then (
                    def b = Box(iter)
                    def s = "item-" + iter + "-padding-for-slab-size-classes"
                    churnSum += b.v + s.length()
                    if (iter mod 500) == 0 then (
                        def big = (array of long)(128) ;; > 512 B large-malloc path
                        big.set(127, long(iter))
                        churnSum += int(big.get(127))
                        def c1: mut shared CyclicNode = CyclicNode(iter)
                        def c2: mut shared CyclicNode = CyclicNode(iter + 1)
                        c1.next = c2
                        c2.next = c1
                    )
                )
                sys.collectCycles()

                ;; (b) Cross-thread allocation & remote_free reclamation across parallel (...) workers
                def sharedBoxes = par.map(0..<2000, fn (i: int): shared Box -> (Box(i * 3)), threads: 4, chunkSize: 32)
                assert(sharedBoxes.size() == 2000 and sharedBoxes.get(1999).v == 5997)
                ;; Re-allocate on main thread after sharedBoxes drops to exercise remote_free draining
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
}
