package org.babblelang.tests;

import java.util.List;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeDef;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;
import org.babblelang.backend.wasm.WasmVerifier;
import org.babblelang.backend.wasm.WasmWriter;
import org.babblelang.backend.wasm.WatPrinter;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@code BIP025-I0} pure-Java WebAssembly 3.0 binary emission ({@link WasmWriter}),
 * text printing ({@link WatPrinter}), structural verification ({@link WasmVerifier}), and real
 * Node.js (V8) execution of WasmGC structs/arrays, typed function refs, tail calls, and {@code
 * try_table}/{@code exnref} exceptions.
 */
public class WasmWriterTestCase {

    @Test
    public void wasmGcStructSubtypingAndRefTestCast() {
        WasmModule mod = new WasmModule("gc_test");
        int baseIdx =
                mod.addStructType(
                        "Base", false, -1, List.of(WasmTypeDef.Field.imm("tag", WasmValType.I32)));
        int pointIdx =
                mod.addStructType(
                        "Point",
                        true,
                        baseIdx,
                        List.of(
                                WasmTypeDef.Field.imm("tag", WasmValType.I32),
                                WasmTypeDef.Field.imm("x", WasmValType.F64),
                                WasmTypeDef.Field.imm("y", WasmValType.F64)));
        int fnType =
                mod.addFuncType(
                        "dotSq",
                        List.of(WasmValType.F64, WasmValType.F64),
                        List.of(WasmValType.F64));
        WasmModule.FuncDef fn = mod.addFunction("dotSq", fnType, List.of("x", "y"));
        int baseLocal = fn.addLocal("b", WasmValType.refNull(baseIdx), 2);
        var c = fn.code();
        // Construct Point(1, x, y), upcast to Base, ref.test Point, ref.cast Point, return x*x +
        // y*y
        c.i32Const(1).localGet(0).localGet(1).structNew(pointIdx).localSet(baseLocal);
        c.localGet(baseLocal).refTest(pointIdx).if_(WasmValType.F64);
        c.localGet(baseLocal).refCast(pointIdx).structGet(pointIdx, 1);
        c.localGet(baseLocal)
                .refCast(pointIdx)
                .structGet(pointIdx, 1)
                .op(WasmInstr.SimpleOp.F64_MUL);
        c.localGet(baseLocal).refCast(pointIdx).structGet(pointIdx, 2);
        c.localGet(baseLocal)
                .refCast(pointIdx)
                .structGet(pointIdx, 2)
                .op(WasmInstr.SimpleOp.F64_MUL);
        c.op(WasmInstr.SimpleOp.F64_ADD);
        c.else_().f64Const(-1.0).end();
        mod.addExport("dotSq", WasmModule.ExportKind.FUNC, fn.funcIndex());

        WasmVerifier.verify(mod);
        String wat = WatPrinter.print(mod);
        Assertions.assertTrue(wat.contains("(type $Point (sub final $Base"), wat);
        byte[] wasm = WasmWriter.encode(mod, true);
        Assertions.assertTrue(wasm.length > 8);

        Assumptions.assumeTrue(NodeWasmRunner.isNodeAvailable());
        NodeWasmRunner.RunOutcome out = NodeWasmRunner.runBare(wasm, "dotSq", List.of(3.0, 4.0));
        Assertions.assertTrue(out.ok(), "Node error: " + out.error());
        Assertions.assertEquals("25", out.resultJson());
    }

    @Test
    public void wasmTailCallDeepRecursion() {
        WasmModule mod = new WasmModule("tail_call_test");
        int fnType =
                mod.addFuncType(
                        "sumTail",
                        List.of(WasmValType.I32, WasmValType.I32),
                        List.of(WasmValType.I32));
        WasmModule.FuncDef fn = mod.addFunction("sumTail", fnType, List.of("n", "acc"));
        var c = fn.code();
        // if n <= 0 return acc; else return_call sumTail(n - 1, acc + n)
        c.localGet(0).i32Const(0).op(WasmInstr.SimpleOp.I32_LE_S).if_();
        c.localGet(1).return_();
        c.end();
        c.localGet(0).i32Const(1).op(WasmInstr.SimpleOp.I32_SUB);
        c.localGet(1).localGet(0).op(WasmInstr.SimpleOp.I32_ADD);
        c.returnCall(fn.funcIndex());
        mod.addExport("sumTail", WasmModule.ExportKind.FUNC, fn.funcIndex());

        WasmVerifier.verify(mod);
        byte[] wasm = WasmWriter.encode(mod);

        Assumptions.assumeTrue(NodeWasmRunner.isNodeAvailable());
        // 500_000 iterations would overflow JS/Wasm call stacks without real return_call TCO!
        NodeWasmRunner.RunOutcome out =
                NodeWasmRunner.runBare(wasm, "sumTail", List.of(500_000, 0));
        Assertions.assertTrue(out.ok(), "Node error: " + out.error());
        // sum(1..500000) mod 2^32 as signed i32
        int expected = (int) (500_000L * 500_001L / 2L);
        Assertions.assertEquals(String.valueOf(expected), out.resultJson());
    }

    @Test
    public void wasmTryTableCatchRefAndThrowRef() {
        WasmModule mod = new WasmModule("exn_test");
        int tagSig = mod.addFuncType("exnSig", List.of(WasmValType.I32), List.of());
        int exnTag = mod.addTag("babble_exn", tagSig);

        int throwerSig =
                mod.addFuncType("throwerSig", List.of(WasmValType.I32), List.of(WasmValType.I32));
        WasmModule.FuncDef thrower = mod.addFunction("thrower", throwerSig);
        thrower.code().localGet(0).throw_(exnTag);

        // Block type for catch_ref: () -> (i32, (ref exn))
        int catchRefBlockType =
                mod.addFuncType(
                        "catchRefRes",
                        List.of(),
                        List.of(WasmValType.I32, WasmValType.NON_NULL_EXN));
        int mainSig =
                mod.addFuncType("mainSig", List.of(WasmValType.I32), List.of(WasmValType.I32));
        WasmModule.FuncDef main = mod.addFunction("run", mainSig);
        int valLocal = main.addLocal("v", WasmValType.I32, 1);
        int exnLocal = main.addLocal("e", WasmValType.EXNREF, 1);

        var c = main.code();
        // Outer catch that receives rethrown exn
        c.block(WasmValType.I32); // $outer (result i32)
        c.tryTable(
                WasmValType.I32,
                List.of(new WasmInstr.CatchClause(WasmInstr.CatchKind.CATCH, exnTag, 0)));
        // Inner catch_ref that inspects payload and rethrows via throw_ref if payload == 99
        c.blockType(catchRefBlockType); // $inner_catch -> (i32, ref exn)
        c.tryTable(
                WasmValType.I32,
                List.of(new WasmInstr.CatchClause(WasmInstr.CatchKind.CATCH_REF, exnTag, 0)));
        c.localGet(0).call(thrower.funcIndex());
        c.end(); // end inner try_table
        c.return_();
        c.end(); // end $inner_catch -> stack: [i32, ref exn]
        c.localSet(exnLocal);
        c.localSet(valLocal);
        c.localGet(valLocal).i32Const(99).op(WasmInstr.SimpleOp.I32_EQ).if_();
        c.localGet(exnLocal).refAsNonNull().throwRef();
        c.end();
        c.localGet(valLocal).i32Const(1000).op(WasmInstr.SimpleOp.I32_ADD);
        c.end(); // end outer try_table
        c.return_();
        c.end(); // end $outer -> caught rethrown payload on stack
        c.i32Const(2000).op(WasmInstr.SimpleOp.I32_ADD);

        mod.addExport("run", WasmModule.ExportKind.FUNC, main.funcIndex());

        WasmVerifier.verify(mod);
        byte[] wasm = WasmWriter.encode(mod);

        Assumptions.assumeTrue(NodeWasmRunner.isNodeAvailable());
        NodeWasmRunner.RunOutcome r1 = NodeWasmRunner.runBare(wasm, "run", List.of(42));
        Assertions.assertTrue(r1.ok(), "Node error: " + r1.error());
        Assertions.assertEquals("1042", r1.resultJson());

        NodeWasmRunner.RunOutcome r2 = NodeWasmRunner.runBare(wasm, "run", List.of(99));
        Assertions.assertTrue(r2.ok(), "Node error: " + r2.error());
        Assertions.assertEquals("2099", r2.resultJson());
    }

    @Test
    public void wasmArrayNewDataAndCallRef() {
        WasmModule mod = new WasmModule("arr_and_callref");
        int i16Arr = mod.addArrayType("CharArr", WasmValType.I16, false);
        int dataIdx = mod.addPassiveData(new byte[] {'H', 0, 'i', 0}); // UTF-16LE "Hi"
        int cbType = mod.addFuncType("cb", List.of(WasmValType.I32), List.of(WasmValType.I32));
        WasmModule.FuncDef dbl = mod.addFunction("dbl", cbType);
        dbl.code().localGet(0).i32Const(2).op(WasmInstr.SimpleOp.I32_MUL);

        int mainType = mod.addFuncType("main", List.of(), List.of(WasmValType.I32));
        WasmModule.FuncDef main = mod.addFunction("main", mainType);
        int arrLocal = main.addLocal("a", WasmValType.refNull(i16Arr), 0);
        var c = main.code();
        c.i32Const(0).i32Const(2).arrayNewData(i16Arr, dataIdx).localSet(arrLocal);
        // Load 'H' (72) and pass to call_ref dbl -> 144
        c.localGet(arrLocal).i32Const(0).arrayGetU(i16Arr);
        c.refFunc(dbl.funcIndex()).callRef(cbType);
        mod.addExport("main", WasmModule.ExportKind.FUNC, main.funcIndex());

        WasmVerifier.verify(mod);
        byte[] wasm = WasmWriter.encode(mod);

        Assumptions.assumeTrue(NodeWasmRunner.isNodeAvailable());
        NodeWasmRunner.RunOutcome out = NodeWasmRunner.runBare(wasm, "main", List.of());
        Assertions.assertTrue(out.ok(), "Node error: " + out.error());
        Assertions.assertEquals("144", out.resultJson());
    }

    @Test
    public void verifierRejectsStructSetOnImmutableRecordField() {
        WasmModule mod = new WasmModule("imm_fail");
        int vec =
                mod.addStructType(
                        "Vec3", true, -1, List.of(WasmTypeDef.Field.imm("x", WasmValType.F64)));
        int fnType = mod.addFuncType("bad", List.of(WasmValType.ref(vec)), List.of());
        WasmModule.FuncDef fn = mod.addFunction("bad", fnType);
        fn.code().localGet(0).f64Const(1.0).structSet(vec, 0);

        IllegalStateException ex =
                Assertions.assertThrows(
                        IllegalStateException.class, () -> WasmVerifier.verify(mod));
        Assertions.assertTrue(ex.getMessage().contains("immutable"), ex.getMessage());
    }

    @Test
    public void compilationTargetParsingAndDeferredWasiMessage() {
        Assertions.assertEquals(
                org.babblelang.analysis.model.CompilationTarget.JVM,
                org.babblelang.analysis.model.CompilationTarget.parse("jvm"));
        Assertions.assertEquals(
                org.babblelang.analysis.model.CompilationTarget.WASM_JS,
                org.babblelang.analysis.model.CompilationTarget.parse("wasm-js"));
        Assertions.assertEquals(
                org.babblelang.analysis.model.CompilationTarget.WASM_BARE,
                org.babblelang.analysis.model.CompilationTarget.parse("wasm-bare"));
        IllegalArgumentException wasi =
                Assertions.assertThrows(
                        IllegalArgumentException.class,
                        () -> org.babblelang.analysis.model.CompilationTarget.parse("wasm-wasi"));
        Assertions.assertTrue(wasi.getMessage().contains("deferred"), wasi.getMessage());
    }

    @Test
    public void portabilityCheckerRejectsJavaAndAllowsRaytracerArgon() throws Exception {
        var engine =
                (org.babblelang.engine.BabbleScriptEngine)
                        org.babblelang.engine.BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        // Non-portable Java usage rejected
        var badMods =
                engine.compileSourceToHir(
                        "def f = fn io () -> (java.io.File(\"x\"))\nf()",
                        "bad.ba",
                        org.babblelang.analysis.model.CompilationTarget.WASM_JS);
        var badDiags =
                org.babblelang.backend.wasm.WasmPortabilityChecker.check(
                        badMods.stream()
                                .map(org.babblelang.engine.BabbleScriptEngine.HirProgramModule::hir)
                                .toList(),
                        org.babblelang.analysis.model.CompilationTarget.WASM_JS);
        Assertions.assertFalse(badDiags.isEmpty(), "Expected portability error for java.io.File");
        Assertions.assertTrue(
                badDiags.get(0).format().contains("Not supported on target wasm"),
                badDiags.get(0).format());

        // wasm-bare rejects println
        var bareMods =
                engine.compileSourceToHir(
                        "println(42)",
                        "bare.ba",
                        org.babblelang.analysis.model.CompilationTarget.WASM_BARE);
        var bareDiags =
                org.babblelang.backend.wasm.WasmPortabilityChecker.check(
                        bareMods.stream()
                                .map(org.babblelang.engine.BabbleScriptEngine.HirProgramModule::hir)
                                .toList(),
                        org.babblelang.analysis.model.CompilationTarget.WASM_BARE);
        Assertions.assertFalse(bareDiags.isEmpty(), "Expected wasm-bare to reject println");

        // Pure core/ and scenes/ of examples/raytracer must be 100% portable even under wasm-bare
        // (zero java.*, zero axiom wasm.*, zero STDOUT/args)!
        java.nio.file.Path rtRoot = RepoPaths.resolve("examples/raytracer");
        var rtSource = org.babblelang.engine.FileModuleSource.rooted(rtRoot);
        var coreAndScenesMods =
                engine.compileProgramToHir(
                        rtSource,
                        rtRoot.resolve("scenes/registry.ba")
                                .toAbsolutePath()
                                .normalize()
                                .toString(),
                        org.babblelang.analysis.model.CompilationTarget.WASM_BARE);
        Assertions.assertTrue(
                coreAndScenesMods.size() >= 20,
                "Expected full core + scenes module graph, got " + coreAndScenesMods.size());
        var bareCoreDiags =
                org.babblelang.backend.wasm.WasmPortabilityChecker.check(
                        coreAndScenesMods.stream()
                                .map(org.babblelang.engine.BabbleScriptEngine.HirProgramModule::hir)
                                .toList(),
                        org.babblelang.analysis.model.CompilationTarget.WASM_BARE);
        Assertions.assertEquals(
                List.of(),
                bareCoreDiags,
                "Raytracer core/scenes wasm-bare errors: " + bareCoreDiags);

        // Portable PPM and browser canvas entrypoints must be 100% portable under wasm-js!
        for (String entry : List.of("raytracer_ppm.ba", "raytracer_wasm.ba")) {
            var mods =
                    engine.compileProgramToHir(
                            rtSource,
                            rtRoot.resolve(entry).toAbsolutePath().normalize().toString(),
                            org.babblelang.analysis.model.CompilationTarget.WASM_JS);
            var diags =
                    org.babblelang.backend.wasm.WasmPortabilityChecker.check(
                            mods.stream()
                                    .map(
                                            org.babblelang.engine.BabbleScriptEngine
                                                            .HirProgramModule
                                                    ::hir)
                                    .toList(),
                            org.babblelang.analysis.model.CompilationTarget.WASM_JS);
            Assertions.assertEquals(
                    List.of(), diags, "Raytracer " + entry + " wasm-js errors: " + diags);
        }
    }

    @Test
    public void fbipReuseSkipsRecordReuseOnWasmTargets() throws Exception {
        String code =
                """
                export def Box = record (n: int, arr: mut array of int)
                export def inc = fn (b: mut unique Box): Box -> (
                    Box(b.n + 1, b.arr)
                )
                inc(Box(1, (array of int)(1)))
                """;
        var engine =
                (org.babblelang.engine.BabbleScriptEngine)
                        org.babblelang.engine.BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(org.babblelang.compiler.BabbleCompiler.OPT_LEVEL, 1);

        var jvmHir =
                engine.compileSourceToHir(
                                code,
                                "reuse.ba",
                                org.babblelang.analysis.model.CompilationTarget.JVM)
                        .get(0)
                        .hir();
        var wasmHir =
                engine.compileSourceToHir(
                                code,
                                "reuse.ba",
                                org.babblelang.analysis.model.CompilationTarget.WASM_BARE)
                        .get(0)
                        .hir();

        String jvmPrinted = org.babblelang.ir.hir.HirPrinter.print(jvmHir);
        String wasmPrinted = org.babblelang.ir.hir.HirPrinter.print(wasmHir);
        Assertions.assertTrue(
                jvmPrinted.contains("record-reuse"),
                "Expected JVM -O1 to emit RecordReuse: " + jvmPrinted);
        Assertions.assertFalse(
                wasmPrinted.contains("record-reuse"),
                "Expected Wasm -O1 to skip RecordReuse (BIP025-D11): " + wasmPrinted);
    }

    @Test
    public void batestV2ParsesWatBlocks() {
        String md =
                """
                ## Wasm wat golden
                ```babble
                def f = fn (x: int): int -> (x + 1)
                assert(f(2) == 3)
                ```
                ```wat
                ;; wat -O1 fn=f
                (func $M0_fn1_f (type $t1) (param $x i32) (result i32)
                ```
                """;
        var file = org.babblelang.batest.BatestParser.parseString(md, "wasm_sample.batest.md");
        Assertions.assertEquals(1, file.cases().size());
        Assertions.assertEquals(1, file.cases().get(0).irExpectations().size());
        Assertions.assertEquals(
                org.babblelang.ir.IrTier.WAT, file.cases().get(0).irExpectations().get(0).tier());
        Assertions.assertEquals(
                "(func $M0_fn1_f (type $t1) (param $x i32) (result i32)",
                file.cases().get(0).irExpectations().get(0).expected());
    }

    @Test
    public void verifierRejectsPackedLocalsNonConstGlobalsAndBadFieldReads() {
        // 1. Packed storage type used as function local
        WasmModule m1 = new WasmModule("bad_local");
        int ft1 = m1.addFuncType("f", List.of(), List.of());
        WasmModule.FuncDef fn1 = m1.addFunction("f", ft1);
        fn1.addLocal("bad", WasmValType.I8, 0);
        Assertions.assertThrows(IllegalStateException.class, () -> WasmVerifier.verify(m1));

        // 2. Non-constant instruction (call) inside GlobalDef.init()
        WasmModule m2 = new WasmModule("bad_global_init");
        int ft2 = m2.addFuncType("f", List.of(), List.of(WasmValType.I32));
        WasmModule.FuncDef fn2 = m2.addFunction("f", ft2);
        fn2.code().i32Const(1);
        m2.addGlobal(
                "g",
                WasmValType.I32,
                false,
                List.of(new WasmInstr.Idx(WasmInstr.IdxOp.CALL, fn2.funcIndex())));
        Assertions.assertThrows(IllegalStateException.class, () -> WasmVerifier.verify(m2));

        // 3. struct.get on packed i8 field (must use struct.get_s / struct.get_u)
        WasmModule m3 = new WasmModule("bad_packed_struct");
        int st3 =
                m3.addStructType(
                        "S", true, -1, List.of(new WasmTypeDef.Field("b", WasmValType.I8, false)));
        int ft3 = m3.addFuncType("f", List.of(WasmValType.ref(st3)), List.of(WasmValType.I32));
        WasmModule.FuncDef fn3 = m3.addFunction("f", ft3);
        fn3.code().localGet(0).structGet(st3, 0);
        Assertions.assertThrows(IllegalStateException.class, () -> WasmVerifier.verify(m3));

        // 4. array.get_u on unpacked i32 array
        WasmModule m4 = new WasmModule("bad_unpacked_arr");
        int at4 = m4.addArrayType("A", WasmValType.I32, true);
        int ft4 = m4.addFuncType("f", List.of(WasmValType.ref(at4)), List.of(WasmValType.I32));
        WasmModule.FuncDef fn4 = m4.addFunction("f", ft4);
        fn4.code().localGet(0).i32Const(0).arrayGetU(at4);
        Assertions.assertThrows(IllegalStateException.class, () -> WasmVerifier.verify(m4));

        // 5. Out-of-bounds declaredFuncRefs
        WasmModule m5 = new WasmModule("bad_funcref");
        m5.declareFuncRef(99);
        Assertions.assertThrows(IllegalStateException.class, () -> WasmVerifier.verify(m5));

        // 6. WasmModule rejects empty recGroup and addType while reserved slots exist
        WasmModule m6 = new WasmModule("bad_rec");
        m6.reserveTypeIndex();
        Assertions.assertThrows(IllegalArgumentException.class, () -> m6.commitRecGroup(List.of()));
        Assertions.assertThrows(
                IllegalStateException.class, () -> m6.addFuncType("f", List.of(), List.of()));
    }

    @Test
    public void writerOmitsEmptyNameSectionAndWatPrinterFormatsSpecialFloats() {
        WasmModule unnamed = new WasmModule();
        int ft = unnamed.addFuncType(null, List.of(), List.of(WasmValType.F64));
        WasmModule.FuncDef fn = unnamed.addFunction(null, ft);
        fn.code()
                .f64Const(Double.NaN)
                .f64Const(Double.POSITIVE_INFINITY)
                .op(WasmInstr.SimpleOp.F64_MIN)
                .f64Const(Double.NEGATIVE_INFINITY)
                .op(WasmInstr.SimpleOp.F64_ADD);
        WasmVerifier.verify(unnamed);

        byte[] withNames = WasmWriter.encode(unnamed, true);
        byte[] withoutNames = WasmWriter.encode(unnamed, false);
        Assertions.assertArrayEquals(withoutNames, withNames, "Empty name section must be omitted");

        String wat = WatPrinter.print(unnamed);
        Assertions.assertTrue(wat.contains("f64.const nan"), wat);
        Assertions.assertTrue(wat.contains("f64.const inf"), wat);
        Assertions.assertTrue(wat.contains("f64.const -inf"), wat);
    }

    @Test
    public void codeBuilderDropsDeadCodeAndLinkerPrunesUnusedLocals() {
        // BIP071-D7: tee+drop becomes set, a push+drop pair vanishes, code after br/return is
        // dropped up to the end that closes its block (nested dead blocks included), and locals
        // no instruction touches are removed with the others renumbered.
        WasmModule m = new WasmModule();
        int ft = m.addFuncType("f", List.of(WasmValType.I32), List.of(WasmValType.I32));
        WasmModule.FuncDef fn = m.addFunction("f", ft, List.of("x"));
        int unused = fn.addLocal("unused", WasmValType.I32, 1);
        int kept = fn.addLocal("kept", WasmValType.I32, 1);
        fn.code()
                .localGet(0)
                .localTee(kept)
                .drop()
                .i32Const(7)
                .drop()
                .block()
                .br(0)
                .block()
                .unreachable()
                .end()
                .localGet(unused)
                .drop()
                .end()
                .localGet(kept)
                .return_()
                .i32Const(1);
        m.pruneUnusedLocals();
        WasmVerifier.verify(m);

        Assertions.assertEquals(List.of("kept"), fn.locals().stream().map(l -> l.name()).toList());
        Assertions.assertEquals(
                List.of(
                        new WasmInstr.Idx(WasmInstr.IdxOp.LOCAL_GET, 0),
                        new WasmInstr.Idx(WasmInstr.IdxOp.LOCAL_SET, 1),
                        new WasmInstr.Block(WasmInstr.BlockKind.BLOCK, WasmInstr.BlockType.EMPTY),
                        new WasmInstr.Idx(WasmInstr.IdxOp.BR, 0),
                        new WasmInstr.Simple(WasmInstr.SimpleOp.END),
                        new WasmInstr.Idx(WasmInstr.IdxOp.LOCAL_GET, 1),
                        new WasmInstr.Simple(WasmInstr.SimpleOp.RETURN)),
                fn.code().build());
    }

    @Test
    public void watCanonicalFnTargetNumbersDuplicateLocalsAndSkipsAdapters() {
        WasmModule mod = new WasmModule("dup_locals");
        int ft = mod.addFuncType(null, List.of(WasmValType.I32), List.of(WasmValType.I32));
        WasmModule.FuncDef fn = mod.addFunction("M0_fn1_f", ft, List.of("x"));
        int t0 = fn.addLocal("tmp", WasmValType.I32, 1);
        int t1 = fn.addLocal("tmp", WasmValType.I32, 1);
        fn.addLocal("u", WasmValType.I32, 1);
        fn.code()
                .localGet(0)
                .localSet(t0)
                .localGet(t0)
                .localSet(t1)
                .localGet(t1)
                .if_(WasmValType.I32)
                .i32Const(1)
                .else_()
                .i32Const(2)
                .end();
        WasmModule.FuncDef adapter = mod.addFunction("C0_bm_f", ft, List.of("y"));
        adapter.code().localGet(0);
        WasmVerifier.verify(mod);

        String dump =
                WatPrinter.asDumpable(mod).printCanonical(new org.babblelang.ir.IrTarget.Fn("f"));
        Assertions.assertEquals(
                """
                (func $M0_fn1_f (type $t1) (param $x i32) (result i32)
                  (local $tmp0 i32)
                  (local $tmp1 i32)
                  (local $u i32)
                  local.get 0
                  local.set 1
                  local.get 1
                  local.set 2
                  local.get 2
                  if (result i32)
                    i32.const 1
                  else
                    i32.const 2
                  end
                )\
                """,
                dump);
    }

    @Test
    public void portabilityCheckerHardenedRules() throws Exception {
        var engine =
                (org.babblelang.engine.BabbleScriptEngine)
                        org.babblelang.engine.BabbleScriptEngineFactory.INSTANCE.getScriptEngine();

        // STDIN rejected on wasm-js
        var stdinMods =
                engine.compileSourceToHir(
                        "axiom STDIN: any; def x = STDIN; x",
                        "stdin.ba",
                        org.babblelang.analysis.model.CompilationTarget.WASM_JS);
        var stdinDiags =
                org.babblelang.backend.wasm.WasmPortabilityChecker.check(
                        stdinMods.stream()
                                .map(org.babblelang.engine.BabbleScriptEngine.HirProgramModule::hir)
                                .toList(),
                        org.babblelang.analysis.model.CompilationTarget.WASM_JS);
        Assertions.assertFalse(stdinDiags.isEmpty(), "Expected STDIN to be rejected on wasm-js");

        // Non-portable Java interface rejected
        var runMods =
                engine.compileSourceToHir(
                        "def R = class () implements java.lang.Runnable (def run = fn () -> (null)); R()",
                        "run.ba",
                        org.babblelang.analysis.model.CompilationTarget.WASM_JS);
        var runDiags =
                org.babblelang.backend.wasm.WasmPortabilityChecker.check(
                        runMods.stream()
                                .map(org.babblelang.engine.BabbleScriptEngine.HirProgramModule::hir)
                                .toList(),
                        org.babblelang.analysis.model.CompilationTarget.WASM_JS);
        Assertions.assertFalse(
                runDiags.isEmpty(), "Expected java.lang.Runnable to be rejected on wasm-js");

        // Shadowed print allowed on wasm-bare
        var shadowMods =
                engine.compileSourceToHir(
                        "def print = fn (): int -> (42); print()",
                        "shadow.ba",
                        org.babblelang.analysis.model.CompilationTarget.WASM_BARE);
        var shadowDiags =
                org.babblelang.backend.wasm.WasmPortabilityChecker.check(
                        shadowMods.stream()
                                .map(org.babblelang.engine.BabbleScriptEngine.HirProgramModule::hir)
                                .toList(),
                        org.babblelang.analysis.model.CompilationTarget.WASM_BARE);
        Assertions.assertEquals(
                List.of(),
                shadowDiags,
                "Shadowed print should be allowed on wasm-bare: " + shadowDiags);

        // Unsupported Wasm host import ABI type (list) rejected
        var abiMods =
                engine.compileSourceToHir(
                        "axiom wasm.host.bad: fn (xs: list of int): int\nwasm.host.bad(list(1))",
                        "abi.ba",
                        org.babblelang.analysis.model.CompilationTarget.WASM_JS);
        var abiDiags =
                org.babblelang.backend.wasm.WasmPortabilityChecker.check(
                        abiMods.stream()
                                .map(org.babblelang.engine.BabbleScriptEngine.HirProgramModule::hir)
                                .toList(),
                        org.babblelang.analysis.model.CompilationTarget.WASM_JS);
        Assertions.assertFalse(
                abiDiags.isEmpty(),
                "Expected non-primitive wasm host import parameter to be rejected");
    }

    @Test
    public void wasmLinearMemoryMultiMemoryBulkOpsAndActiveData() {
        WasmModule mod = new WasmModule("lin_mem_test");
        int m0 = mod.addMemory("mem_local", WasmModule.Limits.unshared(1, 4));
        int m1 = mod.addMemory("mem_aux", WasmModule.Limits.unshared(1, 2));
        // Active data segment in memory 0 at offset 16: LE int 0x12345678
        mod.addActiveData(m0, 16, new byte[] {0x78, 0x56, 0x34, 0x12});
        // Active data segment in memory 1 at offset 32: LE int 1000
        mod.addActiveData(m1, 32, new byte[] {(byte) 0xE8, 0x03, 0x00, 0x00});
        mod.addExport("mem0", WasmModule.ExportKind.MEMORY, m0);

        int fnType = mod.addFuncType("run", List.of(), List.of(WasmValType.I32));
        WasmModule.FuncDef fn = mod.addFunction("run", fnType);
        var c = fn.code();
        // Grow mem0 by 1 page (old size == 1), fill 8 bytes at 64 with 0x01, copy 4 bytes from
        // mem0[16..20) to mem1[40..44), then return unaligned i32 from mem0[17]? No, exact test:
        // read mem0[16] (0x12345678) + mem1[32] (1000) + mem1[40] (0x12345678) + oldPages (1)
        // + byte at mem0[65] (1)
        c.i32Const(1).memoryGrow(m0); // pushes old size = 1
        c.i32Const(64).i32Const(1).i32Const(8).memoryFill(m0);
        c.i32Const(40).i32Const(16).i32Const(4).memoryCopy(m1, m0);
        c.i32Const(16).i32Load(0, 0, m0).op(WasmInstr.SimpleOp.I32_ADD);
        c.i32Const(32).i32Load(2, 0, m1).op(WasmInstr.SimpleOp.I32_ADD);
        c.i32Const(40).i32Load(0, 0, m1).op(WasmInstr.SimpleOp.I32_ADD);
        c.i32Const(65).i32Load8U(0).op(WasmInstr.SimpleOp.I32_ADD);
        mod.addExport("run", WasmModule.ExportKind.FUNC, fn.funcIndex());

        WasmVerifier.verify(mod);
        String wat = WatPrinter.print(mod);
        Assertions.assertTrue(wat.contains("(memory $mem_local 1 4)"), wat);
        Assertions.assertTrue(wat.contains("(memory $mem_aux 1 2)"), wat);
        Assertions.assertTrue(wat.contains("memory.copy $mem_aux $mem_local"), wat);
        Assertions.assertTrue(wat.contains("i32.load $mem_aux"), wat);
        byte[] wasm = WasmWriter.encode(mod, true);

        Assumptions.assumeTrue(NodeWasmRunner.isNodeAvailable());
        NodeWasmRunner.RunOutcome out = NodeWasmRunner.runBare(wasm, "run", List.of());
        Assertions.assertTrue(out.ok(), "Node error: " + out.error());
        int expected = 1 + 0x12345678 + 1000 + 0x12345678 + 1;
        Assertions.assertEquals(String.valueOf(expected), out.resultJson());
    }

    @Test
    public void wasmSimdV128DotAndI8x16QuantizedDot() {
        WasmModule mod = new WasmModule("simd_test");
        mod.addMemory("mem_local", WasmModule.Limits.unshared(1));
        int fnType = mod.addFuncType("simdTest", List.of(), List.of(WasmValType.I32));
        WasmModule.FuncDef fn = mod.addFunction("simdTest", fnType);
        int va = fn.addLocal("va", WasmValType.V128, 0);
        int vb = fn.addLocal("vb", WasmValType.V128, 0);
        int acc = fn.addLocal("acc", WasmValType.V128, 0);
        var c = fn.code();
        // Store 4 floats [1.0, 2.0, 3.0, 4.0] at offset 0 and [5.0, 6.0, 7.0, 8.0] at offset 16
        c.i32Const(0).f32Const(1.0f).f32Store(0);
        c.i32Const(4).f32Const(2.0f).f32Store(0);
        c.i32Const(8).f32Const(3.0f).f32Store(0);
        c.i32Const(12).f32Const(4.0f).f32Store(0);
        c.i32Const(16).f32Const(5.0f).f32Store(0);
        c.i32Const(20).f32Const(6.0f).f32Store(0);
        c.i32Const(24).f32Const(7.0f).f32Store(0);
        c.i32Const(28).f32Const(8.0f).f32Store(0);
        // f32x4 dot product: 1*5 + 2*6 + 3*7 + 4*8 = 5 + 12 + 21 + 32 = 70
        c.i32Const(0).v128Load(0).localSet(va);
        c.i32Const(16).v128Load(0).localSet(vb);
        c.localGet(va).localGet(vb).op(WasmInstr.SimpleOp.F32X4_MUL).localSet(acc);
        c.localGet(acc).simdLane(WasmInstr.SimdLaneOp.F32X4_EXTRACT_LANE, 0);
        c.localGet(acc).simdLane(WasmInstr.SimdLaneOp.F32X4_EXTRACT_LANE, 1);
        c.op(WasmInstr.SimpleOp.F32_ADD);
        c.localGet(acc).simdLane(WasmInstr.SimdLaneOp.F32X4_EXTRACT_LANE, 2);
        c.localGet(acc).simdLane(WasmInstr.SimdLaneOp.F32X4_EXTRACT_LANE, 3);
        c.op(WasmInstr.SimpleOp.F32_ADD);
        c.op(WasmInstr.SimpleOp.F32_ADD);
        c.op(WasmInstr.SimpleOp.I32_TRUNC_SAT_F32_S);
        // Add an i8x16 -> i16x8 -> i32x4.dot_i16x8_s check:
        // v1 = [1, 2, 3, 4, 5, 6, 7, 8, ...], v2 = [2, 2, 2, 2, 2, 2, 2, 2, ...]
        // low 8 dot = (1+2+3+4+5+6+7+8)*2 = 72
        byte[] b1 = {1, 2, 3, 4, 5, 6, 7, 8, 0, 0, 0, 0, 0, 0, 0, 0};
        byte[] b2 = {2, 2, 2, 2, 2, 2, 2, 2, 0, 0, 0, 0, 0, 0, 0, 0};
        c.v128Const(b1).op(WasmInstr.SimpleOp.I16X8_EXTEND_LOW_I8X16_S);
        c.v128Const(b2).op(WasmInstr.SimpleOp.I16X8_EXTEND_LOW_I8X16_S);
        c.op(WasmInstr.SimpleOp.I32X4_DOT_I16X8_S).localSet(acc);
        c.localGet(acc).simdLane(WasmInstr.SimdLaneOp.I32X4_EXTRACT_LANE, 0);
        c.localGet(acc).simdLane(WasmInstr.SimdLaneOp.I32X4_EXTRACT_LANE, 1);
        c.op(WasmInstr.SimpleOp.I32_ADD);
        c.localGet(acc).simdLane(WasmInstr.SimdLaneOp.I32X4_EXTRACT_LANE, 2);
        c.localGet(acc).simdLane(WasmInstr.SimdLaneOp.I32X4_EXTRACT_LANE, 3);
        c.op(WasmInstr.SimpleOp.I32_ADD);
        c.op(WasmInstr.SimpleOp.I32_ADD);
        c.op(WasmInstr.SimpleOp.I32_ADD);
        mod.addExport("simdTest", WasmModule.ExportKind.FUNC, fn.funcIndex());

        WasmVerifier.verify(mod);
        String wat = WatPrinter.print(mod);
        Assertions.assertTrue(wat.contains("f32x4.mul"), wat);
        Assertions.assertTrue(wat.contains("i32x4.dot_i16x8_s"), wat);
        byte[] wasm = WasmWriter.encode(mod, true);

        Assumptions.assumeTrue(NodeWasmRunner.isNodeAvailable());
        NodeWasmRunner.RunOutcome out = NodeWasmRunner.runBare(wasm, "simdTest", List.of());
        Assertions.assertTrue(out.ok(), "Node error: " + out.error());
        Assertions.assertEquals("142", out.resultJson());
    }

    @Test
    public void wasmAtomicsOnSharedMemory() {
        WasmModule mod = new WasmModule("atomic_test");
        int mShared = mod.addMemory("mem_shared", WasmModule.Limits.shared(1, 2));
        int fnType = mod.addFuncType("atomicTest", List.of(), List.of(WasmValType.I32));
        WasmModule.FuncDef fn = mod.addFunction("atomicTest", fnType);
        var c = fn.code();
        c.i32Const(0).i32Const(10).memOp(WasmInstr.MemOpKind.I32_ATOMIC_STORE, 2, 0, mShared);
        c.atomicFence();
        c.i32Const(0).i32Const(5).memOp(WasmInstr.MemOpKind.I32_ATOMIC_RMW_ADD, 2, 0, mShared);
        c.drop(); // old value 10, now 15
        c.i32Const(0)
                .i32Const(15)
                .i32Const(42)
                .memOp(WasmInstr.MemOpKind.I32_ATOMIC_RMW_CMPXCHG, 2, 0, mShared);
        c.drop(); // swapped 15 -> 42
        c.i32Const(0).memOp(WasmInstr.MemOpKind.I32_ATOMIC_LOAD, 2, 0, mShared);
        mod.addExport("atomicTest", WasmModule.ExportKind.FUNC, fn.funcIndex());

        WasmVerifier.verify(mod);
        String wat = WatPrinter.print(mod);
        Assertions.assertTrue(wat.contains("(memory $mem_shared 1 2 shared)"), wat);
        Assertions.assertTrue(wat.contains("i32.atomic.rmw.cmpxchg"), wat);
        byte[] wasm = WasmWriter.encode(mod, true);

        Assumptions.assumeTrue(NodeWasmRunner.isNodeAvailable());
        NodeWasmRunner.RunOutcome out = NodeWasmRunner.runBare(wasm, "atomicTest", List.of());
        Assertions.assertTrue(out.ok(), "Node error: " + out.error());
        Assertions.assertEquals("42", out.resultJson());
    }

    @Test
    public void verifierRejectsInvalidMemoryAndSimdEncodings() {
        // Bad alignment > natural width
        WasmModule m1 = new WasmModule("bad_align");
        m1.addMemory("m", WasmModule.Limits.unshared(1));
        int sig = m1.addFuncType("f", List.of(), List.of(WasmValType.I32));
        m1.addFunction("f", sig).code().i32Const(0).i32Load(3, 0, 0);
        Assertions.assertThrows(IllegalStateException.class, () -> WasmVerifier.verify(m1));

        // Atomic requires exact natural alignment
        WasmModule m2 = new WasmModule("bad_atomic_align");
        m2.addMemory("m", WasmModule.Limits.shared(1, 2));
        int sig2 = m2.addFuncType("f", List.of(), List.of(WasmValType.I32));
        m2.addFunction("f", sig2)
                .code()
                .i32Const(0)
                .memOp(WasmInstr.MemOpKind.I32_ATOMIC_LOAD, 0, 0, 0);
        Assertions.assertThrows(IllegalStateException.class, () -> WasmVerifier.verify(m2));

        // Out-of-range SIMD lane
        WasmModule m3 = new WasmModule("bad_lane");
        int sig3 = m3.addFuncType("f", List.of(WasmValType.V128), List.of(WasmValType.F32));
        m3.addFunction("f", sig3)
                .code()
                .localGet(0)
                .simdLane(WasmInstr.SimdLaneOp.F32X4_EXTRACT_LANE, 4);
        Assertions.assertThrows(IllegalStateException.class, () -> WasmVerifier.verify(m3));

        // Out-of-range memory index
        WasmModule m4 = new WasmModule("bad_mem_idx");
        int sig4 = m4.addFuncType("f", List.of(), List.of(WasmValType.I32));
        m4.addFunction("f", sig4).code().memorySize(0);
        Assertions.assertThrows(IllegalStateException.class, () -> WasmVerifier.verify(m4));

        // Shared memory without maxPages rejected by Limits
        Assertions.assertThrows(
                IllegalArgumentException.class, () -> new WasmModule.Limits(1, -1, true));
    }

    @Test
    public void wasmLinearMemoryAllocatorCoalescingAndScratchStack() {
        WasmModule mod = new WasmModule("lin_alloc_test");
        var ts =
                new org.babblelang.backend.wasm.WasmTypeSystem(
                        mod, org.babblelang.analysis.model.CompilationTarget.WASM_BARE);
        var rt =
                new org.babblelang.runtime.wasm.WasmRuntimeGen(
                        mod, ts, org.babblelang.analysis.model.CompilationTarget.WASM_BARE);
        var lin = new org.babblelang.runtime.wasm.WasmLinearMemoryGen(mod, ts, rt);
        int fnAlloc = lin.ensureHeapAlloc();
        int fnFree = lin.ensureHeapFree();
        int fnRealloc = lin.ensureHeapRealloc();
        int fnPush = lin.ensureScratchPush();
        int fnPop = lin.ensureScratchPop();
        int m = lin.localMemoryIndex();

        int fnType = mod.addFuncType("testAlloc", List.of(), List.of(WasmValType.I32));
        WasmModule.FuncDef fn = mod.addFunction("testAlloc", fnType);
        int p1 = fn.addLocal("p1", WasmValType.I32, 0);
        int p2 = fn.addLocal("p2", WasmValType.I32, 0);
        int p3 = fn.addLocal("p3", WasmValType.I32, 0);
        int p4 = fn.addLocal("p4", WasmValType.I32, 0);
        int savedSp = fn.addLocal("savedSp", WasmValType.I32, 0);
        int sp1 = fn.addLocal("sp1", WasmValType.I32, 0);
        var c = fn.code();
        // Allocate 3 blocks (100, 200, 100), write sentinels, free p1 + p2 (coalesce -> 336+),
        // allocate 250 bytes (reuses coalesced p1!), realloc p3 to 100000 bytes (triggers
        // memory.grow), verify sentinel preserved, free all, test scratch push/pop!
        c.i32Const(100).call(fnAlloc).localSet(p1);
        c.i32Const(200).call(fnAlloc).localSet(p2);
        c.i32Const(100).call(fnAlloc).localSet(p3);
        c.localGet(p3).i32Const(0x13572468).memOp(WasmInstr.MemOpKind.I32_STORE, 2, 0, m);
        c.localGet(p1).call(fnFree);
        c.localGet(p2).call(fnFree);
        c.i32Const(250).call(fnAlloc).localSet(p4);
        // p4 should reuse p1's exact address because p1 and p2 coalesced!
        c.localGet(p4)
                .localGet(p1)
                .op(WasmInstr.SimpleOp.I32_NE)
                .if_()
                .i32Const(-1)
                .return_()
                .end();
        // Realloc p3 past initial page boundary (100_000 bytes)
        c.localGet(p3).i32Const(100_000).call(fnRealloc).localSet(p3);
        c.localGet(p3)
                .memOp(WasmInstr.MemOpKind.I32_LOAD, 2, 0, m)
                .i32Const(0x13572468)
                .op(WasmInstr.SimpleOp.I32_NE)
                .if_()
                .i32Const(-2)
                .return_()
                .end();
        c.localGet(p4).call(fnFree);
        c.localGet(p3).call(fnFree);
        // Test scratch push/pop (small stack + large heap fallback)
        c.globalGet(lin.spGlobal()).localSet(savedSp);
        c.i32Const(64).call(fnPush).localSet(sp1);
        c.localGet(sp1).i32Const(99).memOp(WasmInstr.MemOpKind.I32_STORE, 2, 0, m);
        c.localGet(savedSp).localGet(sp1).call(fnPop);
        c.globalGet(lin.spGlobal())
                .localGet(savedSp)
                .op(WasmInstr.SimpleOp.I32_NE)
                .if_()
                .i32Const(-3)
                .return_()
                .end();
        c.i32Const(2_000_000).call(fnPush).localSet(sp1);
        c.localGet(savedSp).localGet(sp1).call(fnPop);
        c.i32Const(777);
        mod.addExport("testAlloc", WasmModule.ExportKind.FUNC, fn.funcIndex());
        rt.emitPolymorphicHelpers(
                -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1,
                false, false, false, false, false);
        rt.finalizeStrings();

        WasmVerifier.verify(mod);
        byte[] wasm = WasmWriter.encode(mod);
        Assumptions.assumeTrue(NodeWasmRunner.isNodeAvailable());
        NodeWasmRunner.RunOutcome out = NodeWasmRunner.runBare(wasm, "testAlloc", List.of());
        Assertions.assertTrue(out.ok(), "Node error: " + out.error());
        Assertions.assertEquals("777", out.resultJson());
    }

    @Test
    public void wasmSimdQ8_0QuantizedDotAndBlas1ScaleAxpy() {
        WasmModule mod = new WasmModule("simd_q8_test");
        var ts =
                new org.babblelang.backend.wasm.WasmTypeSystem(
                        mod, org.babblelang.analysis.model.CompilationTarget.WASM_BARE);
        var rt =
                new org.babblelang.runtime.wasm.WasmRuntimeGen(
                        mod, ts, org.babblelang.analysis.model.CompilationTarget.WASM_BARE);
        var lin = new org.babblelang.runtime.wasm.WasmLinearMemoryGen(mod, ts, rt);
        var simd = new org.babblelang.runtime.wasm.WasmSimdKernelsGen(mod, ts, lin);
        int fnQ8 = simd.ensureSimdDotQ8_0();
        int fnScale = simd.ensureLinScaleF32();
        int fnAxpy = simd.ensureLinAxpyF32();
        int fnDot = simd.ensureLinDotF32();
        int fnAlloc = lin.ensureHeapAlloc();
        int fnFree = lin.ensureHeapFree();
        int m = lin.localMemoryIndex();

        int fnType = mod.addFuncType("testSimdQ8", List.of(), List.of(WasmValType.I32));
        WasmModule.FuncDef fn = mod.addFunction("testSimdQ8", fnType);
        int wPtr = fn.addLocal("wPtr", WasmValType.I32, 0);
        int xPtr = fn.addLocal("xPtr", WasmValType.I32, 0);
        int wsPtr = fn.addLocal("wsPtr", WasmValType.I32, 0);
        int xsPtr = fn.addLocal("xsPtr", WasmValType.I32, 0);
        int i = fn.addLocal("i", WasmValType.I32, 0);
        int q8Res = fn.addLocal("q8Res", WasmValType.I32, 0);
        var c = fn.code();
        // 1 block of 32 bytes: w[i] = 2, x[i] = 3 -> int dot = 32 * 6 = 192; scales 0.5 * 2.0 = 1.0
        c.i32Const(32).call(fnAlloc).localSet(wPtr);
        c.i32Const(32).call(fnAlloc).localSet(xPtr);
        c.i32Const(4).call(fnAlloc).localSet(wsPtr);
        c.i32Const(4).call(fnAlloc).localSet(xsPtr);
        c.localGet(wPtr).i32Const(2).i32Const(32).memoryFill(m);
        c.localGet(xPtr).i32Const(3).i32Const(32).memoryFill(m);
        c.localGet(wsPtr).f32Const(0.5f).memOp(WasmInstr.MemOpKind.F32_STORE, 2, 0, m);
        c.localGet(xsPtr).f32Const(2.0f).memOp(WasmInstr.MemOpKind.F32_STORE, 2, 0, m);
        c.localGet(wPtr)
                .localGet(xPtr)
                .i32Const(1)
                .localGet(wsPtr)
                .localGet(xsPtr)
                .call(fnQ8)
                .op(WasmInstr.SimpleOp.I32_TRUNC_SAT_F32_S)
                .localSet(q8Res);
        c.localGet(wPtr).call(fnFree);
        c.localGet(xPtr).call(fnFree);
        c.localGet(wsPtr).call(fnFree);
        c.localGet(xsPtr).call(fnFree);

        // Now test f32 scale & axpy & dot over 5 elements (4 SIMD + 1 scalar tail):
        // y = [1, 2, 3, 4, 5], x = [1, 1, 1, 1, 1]; scale(y, 2) -> [2, 4, 6, 8, 10];
        // axpy(y, 3, x) -> [5, 7, 9, 11, 13]; dot(y, x) = 45
        c.i32Const(20).call(fnAlloc).localSet(wPtr);
        c.i32Const(20).call(fnAlloc).localSet(xPtr);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).i32Const(5).op(WasmInstr.SimpleOp.I32_GE_S).brIf(1);
        c.localGet(wPtr)
                .localGet(i)
                .i32Const(2)
                .op(WasmInstr.SimpleOp.I32_SHL)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .localGet(i)
                .i32Const(1)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .op(WasmInstr.SimpleOp.F32_CONVERT_I32_S)
                .memOp(WasmInstr.MemOpKind.F32_STORE, 2, 0, m);
        c.localGet(xPtr)
                .localGet(i)
                .i32Const(2)
                .op(WasmInstr.SimpleOp.I32_SHL)
                .op(WasmInstr.SimpleOp.I32_ADD)
                .f32Const(1.0f)
                .memOp(WasmInstr.MemOpKind.F32_STORE, 2, 0, m);
        c.localGet(i).i32Const(1).op(WasmInstr.SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        c.localGet(wPtr).i32Const(5).f32Const(2.0f).call(fnScale);
        c.localGet(wPtr).i32Const(5).f32Const(3.0f).localGet(xPtr).call(fnAxpy);
        c.localGet(q8Res)
                .localGet(wPtr)
                .localGet(xPtr)
                .i32Const(5)
                .call(fnDot)
                .op(WasmInstr.SimpleOp.I32_TRUNC_SAT_F32_S)
                .op(WasmInstr.SimpleOp.I32_ADD);
        c.localGet(wPtr).call(fnFree);
        c.localGet(xPtr).call(fnFree);
        mod.addExport("testSimdQ8", WasmModule.ExportKind.FUNC, fn.funcIndex());
        rt.emitPolymorphicHelpers(
                -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1,
                false, false, false, false, false);
        rt.finalizeStrings();

        WasmVerifier.verify(mod);
        byte[] wasm = WasmWriter.encode(mod);
        Assumptions.assumeTrue(NodeWasmRunner.isNodeAvailable());
        NodeWasmRunner.RunOutcome out = NodeWasmRunner.runBare(wasm, "testSimdQ8", List.of());
        Assertions.assertTrue(out.ok(), "Node error: " + out.error());
        // 192 + 45 = 237
        Assertions.assertEquals("237", out.resultJson());
    }

    @Test
    public void wasmSharedMemoryWorkerThreadsAtomicsAndSimdDot() throws Exception {
        Assumptions.assumeTrue(NodeWasmRunner.isNodeAvailable());
        WasmModule mod = new WasmModule();
        WasmTypeSystem ts =
                new WasmTypeSystem(mod, org.babblelang.analysis.model.CompilationTarget.WASM_BARE);
        org.babblelang.runtime.wasm.WasmSharedMemGen shared =
                new org.babblelang.runtime.wasm.WasmSharedMemGen(mod, ts);
        int shMem = shared.ensureSharedMemory(4, 16);
        int fnClaim = shared.ensureClaimChunk();
        int fnCancel = shared.ensureSetCancel();
        int fnIsCancelled = shared.ensureIsCancelled();
        int fnMarkDone = shared.ensureMarkDone();
        int fnWaitDone = shared.ensureWaitDone();
        int fnDot = shared.ensureSharedSimdDotF32();
        // Also define a private non-shared $mem_local (memory 1) to verify multi-memory coexistence
        int localMem = mod.addMemory("mem_local", new WasmModule.Limits(1, 4, false));

        // workerRun(ptrA, ptrB, totalElems, chunkSize, outPtr) -> i32 chunksProcessed
        WasmValType i32 = WasmValType.I32;
        var workerFn =
                mod.addFunction(
                        "worker_run",
                        ts.internFuncType(List.of(i32, i32, i32, i32, i32), List.of(i32)),
                        List.of("ptrA", "ptrB", "total", "chunk", "outPtr"));
        int start = workerFn.addLocal("start", i32, 5);
        int cnt = workerFn.addLocal("cnt", i32, 5);
        int processed = workerFn.addLocal("processed", i32, 5);
        int slot = workerFn.addLocal("slot", i32, 5);
        WasmCodeBuilder c = workerFn.code();
        // Touch private $mem_local to verify each worker has isolated local memory
        c.i32Const(0).i32Const(123).i32Store(2, 0, localMem);
        c.i32Const(0).localSet(processed);
        c.block().loop();
        c.localGet(3).call(fnClaim).localSet(start);
        c.localGet(start).localGet(2).op(WasmInstr.SimpleOp.I32_GE_S).brIf(1);
        c.localGet(2).localGet(start).op(WasmInstr.SimpleOp.I32_SUB).localSet(cnt);
        c.localGet(cnt).localGet(3).op(WasmInstr.SimpleOp.I32_GT_S).if_();
        c.localGet(3).localSet(cnt);
        c.end();
        c.localGet(start).localGet(3).op(WasmInstr.SimpleOp.I32_DIV_S).localSet(slot);
        c.localGet(4)
                .localGet(slot)
                .i32Const(2)
                .op(WasmInstr.SimpleOp.I32_SHL)
                .op(WasmInstr.SimpleOp.I32_ADD);
        c.localGet(0)
                .localGet(start)
                .i32Const(2)
                .op(WasmInstr.SimpleOp.I32_SHL)
                .op(WasmInstr.SimpleOp.I32_ADD);
        c.localGet(1)
                .localGet(start)
                .i32Const(2)
                .op(WasmInstr.SimpleOp.I32_SHL)
                .op(WasmInstr.SimpleOp.I32_ADD);
        c.localGet(cnt).call(fnDot);
        c.memOp(WasmInstr.MemOpKind.F32_STORE, 2, 0, shMem);
        c.localGet(processed).i32Const(1).op(WasmInstr.SimpleOp.I32_ADD).localSet(processed);
        c.br(0).end().end();
        c.call(fnMarkDone).drop();
        c.localGet(processed);

        mod.addExport("worker_run", WasmModule.ExportKind.FUNC, workerFn.funcIndex());
        mod.addExport("set_cancel", WasmModule.ExportKind.FUNC, fnCancel);
        mod.addExport("is_cancelled", WasmModule.ExportKind.FUNC, fnIsCancelled);
        mod.addExport("wait_done", WasmModule.ExportKind.FUNC, fnWaitDone);

        WasmVerifier.verify(mod);
        byte[] wasm = WasmWriter.encode(mod);

        java.nio.file.Path tmpDir = java.nio.file.Files.createTempDirectory("babble-shared-wasm");
        try {
            java.nio.file.Path wasmPath = tmpDir.resolve("shared.wasm");
            java.nio.file.Files.write(wasmPath, wasm);
            java.nio.file.Path runnerPath = tmpDir.resolve("run.mjs");
            String js =
                    """
                    import fs from "node:fs";
                    import { Worker, isMainThread, workerData, parentPort } from "node:worker_threads";
                    import { fileURLToPath } from "node:url";

                    const wasmBytes = fs.readFileSync(new URL("./shared.wasm", import.meta.url));
                    const TOTAL = 4096;
                    const CHUNK = 256;
                    const PTR_A = 4096;
                    const PTR_B = PTR_A + TOTAL * 4;
                    const PTR_OUT = PTR_B + TOTAL * 4;

                    if (isMainThread) {
                      const mem = new WebAssembly.Memory({ initial: 4, maximum: 16, shared: true });
                      const f32 = new Float32Array(mem.buffer);
                      for (let i = 0; i < TOTAL; i++) {
                        f32[(PTR_A >> 2) + i] = (i % 16) + 1;
                        f32[(PTR_B >> 2) + i] = 2.0;
                      }
                      const mainInst = (await WebAssembly.instantiate(wasmBytes, { babble_shared: { memory: mem } })).instance;
                      const workers = [];
                      for (let w = 0; w < 4; w++) {
                        workers.push(new Promise((resolve, reject) => {
                          const wk = new Worker(fileURLToPath(import.meta.url), { workerData: { mem } });
                          wk.on("message", resolve);
                          wk.on("error", reject);
                        }));
                      }
                      const counts = await Promise.all(workers);
                      const totalChunks = counts.reduce((a, b) => a + b, 0);
                      let sum = 0;
                      for (let c = 0; c < TOTAL / CHUNK; c++) {
                        sum += f32[(PTR_OUT >> 2) + c];
                      }
                      mainInst.exports.set_cancel(1);
                      const cancelled = mainInst.exports.is_cancelled();
                      console.log(JSON.stringify({ totalChunks, sum, cancelled }));
                    } else {
                      const { mem } = workerData;
                      const inst = (await WebAssembly.instantiate(wasmBytes, { babble_shared: { memory: mem } })).instance;
                      const processed = inst.exports.worker_run(PTR_A, PTR_B, TOTAL, CHUNK, PTR_OUT);
                      parentPort.postMessage(processed);
                    }
                    """;
            java.nio.file.Files.writeString(runnerPath, js);
            ProcessBuilder pb =
                    new ProcessBuilder("node", "--experimental-wasm-exnref", runnerPath.toString());
            pb.redirectErrorStream(true);
            Process p = pb.start();
            String output =
                    new String(
                                    p.getInputStream().readAllBytes(),
                                    java.nio.charset.StandardCharsets.UTF_8)
                            .trim();
            int code = p.waitFor();
            Assertions.assertEquals(0, code, "Node worker_threads failed: " + output);
            // Expected sum: 4096 / 16 = 256 blocks * (sum 1..16 = 136) * 2.0 = 69632
            Assertions.assertEquals("{\"totalChunks\":16,\"sum\":69632,\"cancelled\":1}", output);
        } finally {
            try (var walk = java.nio.file.Files.walk(tmpDir)) {
                walk.sorted(java.util.Comparator.reverseOrder())
                        .forEach(p -> {
                            try {
                                java.nio.file.Files.deleteIfExists(p);
                            } catch (Exception ignored) {
                                // best-effort temp dir cleanup
                            }
                        });
            }
        }
    }
}
