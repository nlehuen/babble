package org.babblelang.tests;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.babblelang.Main;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.backend.wasm.WasmAotCompiler;
import org.babblelang.backend.wasm.WasmCompiler;
import org.babblelang.backend.wasm.WasmProgramLinker;
import org.babblelang.backend.wasm.WatPrinter;
import org.babblelang.compiler.AotRequest;
import org.babblelang.compiler.BabbleCompiler;
import org.babblelang.compiler.GpuMode;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.FileModuleSource;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;

/**
 * End-to-end verification of the WebAssembly 3.0 WebGPU tensor runtime, passive WGSL data segments,
 * {@code WasmModulePruner} dead-shader stripping, Node.js {@code --gpu=auto} CPU fallback, and live
 * headless Chrome/Chromium + SwiftShader GPU compute execution ({@code BIP092-I2}, {@code
 * BIP092-I3}).
 */
@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock("headless-chrome")
public class WasmWebGpuRuntimeTestCase {

    @Test
    public void testGpuNoneProducesByteIdenticalZeroGpuBloatWasm(@TempDir Path tmp)
            throws Exception {
        Assertions.assertEquals(GpuMode.NONE, GpuMode.parse(null));
        Assertions.assertEquals(GpuMode.NONE, GpuMode.parse("  "));
        Assertions.assertEquals(GpuMode.NONE, GpuMode.parse("off"));
        Assertions.assertEquals(GpuMode.AUTO, GpuMode.parse("auto"));
        Assertions.assertEquals(GpuMode.WEBGPU, GpuMode.parse("wgpu"));
        Assertions.assertFalse(GpuMode.NONE.isEnabled());
        Assertions.assertFalse(GpuMode.NONE.isRequired());
        Assertions.assertTrue(GpuMode.AUTO.isEnabled());
        Assertions.assertFalse(GpuMode.AUTO.isRequired());
        Assertions.assertTrue(GpuMode.WEBGPU.isEnabled());
        Assertions.assertTrue(GpuMode.WEBGPU.isRequired());
        Assertions.assertEquals("webgpu", GpuMode.WEBGPU.cliName());
        AotRequest defReq =
                AotRequest.wasmModule(
                        CompilationTarget.WASM_JS,
                        tmp.resolve("a.ba"),
                        tmp,
                        tmp.resolve("a.wasm"),
                        null,
                        2,
                        false,
                        false,
                        false,
                        List.of(),
                        null,
                        null);
        Assertions.assertEquals(GpuMode.NONE, defReq.gpuMode());

        Path src = tmp.resolve("dense.ba");
        Files.writeString(
                src,
                """
                def gpu = import("std/gpu")
                def a = (tensor of (float, 2, 2)).of(1.0f, 2.0f, 3.0f, 4.0f)
                def b = (tensor of (float, 2, 2)).of(5.0f, 6.0f, 7.0f, 8.0f)
                def c = a.matmul(b)
                println(gpu.isAvailable(), ":", gpu.deviceName(), ":", c.get(0, 0))
                """);

        Path outDefault = tmp.resolve("default.wasm");
        WasmAotCompiler.compile(
                src,
                tmp,
                outDefault,
                CompilationTarget.WASM_JS,
                new javax.script.SimpleScriptContext(),
                2,
                false);

        Path outExplicitNone = tmp.resolve("none.wasm");
        CompiledWasm rNone = compileWasmFile(src, outExplicitNone, 2, GpuMode.NONE);
        Assertions.assertArrayEquals(
                Files.readAllBytes(outDefault),
                Files.readAllBytes(outExplicitNone),
                "--gpu=none must emit byte-identical .wasm to default wasm-js compilation");
        Assertions.assertFalse(
                rNone.wat().contains("babble_gpu"), "--gpu=none must emit zero babble_gpu imports");
        Assertions.assertFalse(
                rNone.wat().contains("GpuTensorStorage"),
                "--gpu=none must emit zero $GpuTensorStorage types");
        Assertions.assertFalse(
                rNone.wat().contains("@compute"),
                "--gpu=none must emit zero passive WGSL shader segments");
    }

    @Test
    public void testCliRejectsWebGpuOnWasmBareAndInvalidFlag(@TempDir Path tmp) throws Exception {
        Path src = tmp.resolve("noop.ba");
        Files.writeString(src, "def x = 1\n");

        StringWriter out1 = new StringWriter();
        StringWriter err1 = new StringWriter();
        int code1 =
                Main.run(
                        new String[] {
                            "-compile",
                            "-target",
                            "wasm-bare",
                            "--gpu=webgpu",
                            "-o",
                            tmp.resolve("bare.wasm").toString(),
                            src.toString()
                        },
                        new BufferedReader(new StringReader("")),
                        new PrintWriter(out1, true),
                        new PrintWriter(err1, true),
                        false);
        Assertions.assertNotEquals(0, code1);
        Assertions.assertTrue(
                err1.toString().contains("wasm-bare does not support --gpu=webgpu"),
                "Expected wasm-bare rejection: " + err1);

        StringWriter out2 = new StringWriter();
        StringWriter err2 = new StringWriter();
        int code2 =
                Main.run(
                        new String[] {
                            "-compile",
                            "-target",
                            "wasm-js",
                            "--gpu=bogus",
                            "-o",
                            tmp.resolve("bad.wasm").toString(),
                            src.toString()
                        },
                        new BufferedReader(new StringReader("")),
                        new PrintWriter(out2, true),
                        new PrintWriter(err2, true),
                        false);
        Assertions.assertNotEquals(0, code2);
        Assertions.assertTrue(
                err2.toString().contains("Invalid --gpu mode"),
                "Expected flag diagnostic: " + err2);
    }

    @Test
    public void testPassiveWgslPruningAndNodeAutoCpuFallback(@TempDir Path tmp) throws Exception {
        Path src = tmp.resolve("auto_fallback.ba");
        Files.writeString(
                src,
                """
                def gpu = import("std/gpu")
                def a = (tensor of (float, 3, 2)).of(1.0f, 2.0f, 3.0f, 4.0f, 5.0f, 6.0f)
                def b = (tensor of (float, 2, 2)).of(2.0f, 0.0f, 0.0f, 3.0f)
                def c = a.matmul(b).exp()
                assert(not gpu.isAvailable())
                assert(gpu.deviceName() == "")
                assert(c.dim(0) == 3 and c.dim(1) == 2)
                println("fallback-ok:", int(c.get(0, 0) * 10.0f))
                """);
        Path wasmOut = tmp.resolve("auto_fallback.wasm");
        CompiledWasm res = compileWasmFile(src, wasmOut, 2, GpuMode.AUTO);
        String wat = res.wat();
        Assertions.assertTrue(
                wat.contains("babble_gpu"), "Expected babble_gpu imports in --gpu=auto");
        Assertions.assertFalse(
                wat.contains("gpu_tensor_topk"),
                "WasmModulePruner must prune unreferenced GPU kernels and passive WGSL segments");

        Optional<String> nodeBin = findNodeBinary();
        Assumptions.assumeTrue(nodeBin.isPresent(), "Node.js 24+ not installed");

        Process proc =
                NodeWasmRunner.nodeProcess(res.jsGluePath().toString())
                        .redirectErrorStream(true)
                        .start();
        String output;
        try (var in = proc.getInputStream()) {
            output = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        Assertions.assertTrue(proc.waitFor(20, TimeUnit.SECONDS));
        Assertions.assertEquals(0, proc.exitValue(), "Node --gpu=auto output:\n" + output);
        Assertions.assertTrue(
                output.contains("fallback-ok:73"), "Unexpected Node output:\n" + output);
    }

    @Test
    public void testBrowserWebGpuDenseKernelsParityAndCspSmoke(@TempDir Path tmp) throws Exception {
        Optional<String> nodeBin = findNodeBinary();
        Optional<String> chromeBin = findChromeBinary();
        Assumptions.assumeTrue(
                nodeBin.isPresent() && chromeBin.isPresent(),
                "Requires Node.js 24+ and headless Chrome/Chromium for WebGPU runtime verification");

        String babbleProgram =
                """
                def gpu = import("std/gpu")
                def math = import("std/math")

                def approx = fn (actual: float, expected: float, tol: float = 1.0e-4f): void -> (
                    def diff = math.abs(double(actual) - double(expected))
                    def scale = math.max(1.0, math.abs(double(expected)))
                    assert(
                        diff <= double(tol) * scale,
                        "mismatch: actual=" + actual + ", expected=" + expected,
                    )
                )

                assert(gpu.isAvailable(), "Expected WebGPU active in headless Chrome + SwiftShader")
                assert(gpu.deviceName().length() > 0)
                assert(gpu.maxBufferSize() > 0L)

                # 1. Unaligned f32 unary + multi-use AOT fused DAG + FBIP unique donation
                def u0: unique tensor of (float, 17) = tensor.arange(17).cast of float () * 0.1f - 0.8f
                def h = move(u0) * 1.5f + 0.25f
                def fused = h.silu() + h.tanh() * 0.5f - h.sigmoid()
                for i in 0..<17 do (
                    def xv = (float(i) * 0.1f - 0.8f) * 1.5f + 0.25f
                    def silu = xv / (1.0f + float(math.exp(double(-xv))))
                    def th = float(math.tanh(double(xv)))
                    def sig = 1.0f / (1.0f + float(math.exp(double(-xv))))
                    approx(fused.get(i), silu + th * 0.5f - sig, 2.0e-4f)
                )

                # 2. Broadcast binary, clamp, comparisons, where, cast (f16 / bf16 / int), >256B view slice
                def big = tensor.arange(130).cast of float ()
                def subView = big.sliceAxis(0, 67..<82)
                def biasRow = tensor.arange(15).reshape of (1, 15) ().cast of float () * 0.5f
                def colVec = subView.reshape of (15, 1) ()
                def bcast = (colVec.broadcast of (15, 15) () + biasRow.broadcast of (15, 15) ()).clamp(68.0f, 80.0f)
                approx(bcast.get(0, 0), 68.0f)
                approx(bcast.get(2, 4), 71.0f)
                approx(bcast.get(14, 14), 80.0f)

                def mask = bcast.gt(72.0f)
                def picked = tensor.where(mask, bcast, (tensor of (float, 15, 15)).full(-1.0f))
                approx(picked.get(0, 0), -1.0f)
                approx(picked.get(10, 4), 79.0f)

                def asF16 = subView.cast of float16 ().cast of float ()
                def asBf16 = subView.cast of bfloat16 ().cast of float ()
                approx(asF16.get(5), 72.0f)
                approx(asBf16.get(5), 72.0f)

                # 3. Strided GPU view compaction (transpose -> contiguous), gather & OOB error parity
                def mat3x5 = tensor.arange(15).reshape of (3, 5) ()
                def tr = mat3x5.transpose(0, 1).contiguous()
                assert(tr.get(4, 2) == 14 and tr.get(1, 0) == 1)

                def gIdx = (tensor of (int, 3)).of(2, 0, 1)
                def gathered = mat3x5.gather(0, gIdx)
                assert(gathered.get(0, 4) == 14 and gathered.get(1, 3) == 3 and gathered.get(2, 0) == 5)

                var gatherThrew = false
                try (
                    def badIdx = ((tensor of (int, 2)).of(0, 2) + 2)
                    discard(mat3x5.gather(0, badIdx))
                ) catch (
                    gatherThrew = true
                )
                assert(gatherThrew, "GPU-resident gather OOB must throw")

                # 4. Zero-alloc const unique KV-cache sliceUpdate + hostCache invalidation
                var kv: unique tensor of (float, 4, 8) = (tensor of (float, 4, 8)).zeros()
                approx(kv.get(1, 0), 0.0f)
                def step1 = (tensor of (float, 1, 8)).full(3.5f)
                kv = move(kv).sliceUpdate(0, 1, step1)
                def step2 = (tensor of (float, 2, 8)).full(7.25f)
                kv = move(kv).sliceUpdate(0, 2, step2)
                approx(kv.get(0, 3), 0.0f)
                approx(kv.get(1, 3), 3.5f)
                approx(kv.get(3, 7), 7.25f)

                # 5. Reductions & topk
                def rMat = (tensor of (float, 3, 5)).of(
                    1.0f, 9.0f, 3.0f, 7.0f, 2.0f,
                    8.0f, 4.0f, 6.0f, 0.0f, 5.0f,
                    -2.0f, -5.0f, 11.0f, 3.0f, 1.0f,
                )
                def rSum = rMat.sum(axis: 1)
                def rArg = rMat.argmax(axis: 1)
                approx(rSum.get(0), 22.0f)
                approx(rSum.get(2), 8.0f)
                assert(rArg.get(0) == 1 and rArg.get(1) == 0 and rArg.get(2) == 2)
                def (tkVals, tkIdxs) = rMat.topk(1, 2)
                approx(tkVals.get(0, 0), 9.0f)
                approx(tkVals.get(0, 1), 7.0f)
                assert(tkIdxs.get(0, 0) == 1 and tkIdxs.get(0, 1) == 3 and tkIdxs.get(2, 0) == 2)

                # 6. Integer bit-exact matmul + unaligned f32 matmul / NT / TN / Bias / Scale / Multi / Indexed
                def ia = tensor.arange(255).reshape of (15, 17) () - 50
                def ib = tensor.arange(221).reshape of (17, 13) () - 30
                def icGpu = ia.matmul(ib)
                def icCpu = literally (ia.matmul(ib))
                for r in 0..<15 do (
                    for c in 0..<13 do (
                        assert(icGpu.get(r, c) == icCpu.get(r, c))
                    )
                )

                def fa = tensor.arange(1105).reshape of (17, 65) ().cast of float () * 0.01f
                def fb = tensor.arange(975).reshape of (65, 15) ().cast of float () * 0.02f - 0.5f
                def fBias = tensor.arange(15).cast of float () * 0.1f
                def fcGpu = fa.matmul(fb) * 0.5f + fBias.unsqueeze(0).broadcast of (17, 15) ()
                def fcCpu = literally (fa.matmul(fb) * 0.5f + fBias.unsqueeze(0).broadcast of (17, 15) ())
                for r in 0..<17 do (
                    for c in 0..<15 do (
                        approx(fcGpu.get(r, c), fcCpu.get(r, c), 2.0e-4f)
                    )
                )

                def fbT = fb.transpose(0, 1).contiguous()
                def ntGpu = fa.matmul(fbT.transpose(0, 1))
                def ntCpu = literally (fa.matmul(fb))
                approx(ntGpu.get(16, 14), ntCpu.get(16, 14), 2.0e-4f)

                def experts = tensor.arange(1980).reshape of (4, 15, 33) ().cast of float () * 0.01f
                def eIds = (tensor of (int, 3)).of(3, 1, 2)
                def eX = tensor.arange(99).reshape of (33, 3) ().cast of float () * 0.05f
                def moeGpu = experts.matmulIndexed(eIds, eX)
                def moeCpu = literally (experts.matmulIndexed(eIds, eX))
                for r in 0..<15 do (
                    for s in 0..<3 do (
                        approx(moeGpu.get(r, s), moeCpu.get(r, s), 2.0e-4f)
                    )
                )

                # 7. -O2 fused RMSNorm, AddRMSNorm, LayerNorm, Softmax, LogSoftmax
                def rmsFn = fn (x: tensor of (float, dyn, dyn), r: tensor of (float, dyn, dyn), w: tensor of (float, dyn)): tensor of (float, dyn, dyn) -> (
                    def s = x + r
                    (s * ((s * s).mean(1, true) + 1.0e-5f).rsqrt()) * w.unsqueeze(0)
                )
                def lnFn = fn (x: tensor of (float, dyn, dyn), w: tensor of (float, dyn), b: tensor of (float, dyn)): tensor of (float, dyn, dyn) -> (
                    def d = x - x.mean(1, true)
                    def v = (d * d).mean(1, true)
                    (d * (v + 1.0e-5f).rsqrt()) * w.unsqueeze(0) + b.unsqueeze(0)
                )
                def smFn = fn (x: tensor of (float, dyn, dyn)): tensor of (float, dyn, dyn) -> (
                    def m = x.max(axis: 1, keepDims: true)
                    def exps = (x - m).exp()
                    exps / exps.sum(axis: 1, keepDims: true)
                )
                def lsmFn = fn (x: tensor of (float, dyn, dyn)): tensor of (float, dyn, dyn) -> (
                    def m = x.max(axis: 1, keepDims: true)
                    def exps = (x - m).exp()
                    (exps / exps.sum(axis: 1, keepDims: true)).log()
                )
                def nx: tensor of (float, dyn, dyn) = tensor.arange(325).reshape of (5, 65) ().cast of float () * 0.02f - 1.5f
                def nr: tensor of (float, dyn, dyn) = (tensor of (float, 5, 65)).full(0.25f)
                def nw: tensor of (float, dyn) = (tensor of (float, 65)).full(1.1f)
                def nb: tensor of (float, dyn) = (tensor of (float, 65)).full(-0.05f)
                def rnGpu = rmsFn(nx, nr, nw)
                def rnCpu = literally (rmsFn(nx, nr, nw))
                def lnGpu = lnFn(nx + nr, nw, nb)
                def lnCpu = literally (lnFn(nx + nr, nw, nb))
                def smGpu = smFn(nx)
                def smCpu = literally (smFn(nx))
                def lsmGpu = lsmFn(nx)
                def lsmCpu = literally (lsmFn(nx))
                for c in 0..<65 do (
                    approx(rnGpu.get(3, c), rnCpu.get(3, c), 2.0e-4f)
                    approx(lnGpu.get(4, c), lnCpu.get(4, c), 2.0e-4f)
                    approx(smGpu.get(2, c), smCpu.get(2, c), 2.0e-4f)
                    approx(lsmGpu.get(2, c), lsmCpu.get(2, c), 5.0e-4f)
                )

                # 7b. -O2 Fused FlashAttention / Paged-GQA over zero-copy strided KV cache + causal mask
                var kvK: unique tensor of (float, 36, 2, 32) =
                    tensor.arange(36 * 2 * 32).reshape of (36, 2, 32) ().cast of float () * 0.01f - 1.0f
                var kvV: unique tensor of (float, 36, 2, 32) =
                    tensor.arange(36 * 2 * 32).reshape of (36, 2, 32) ().cast of float () * 0.01f + 0.1f
                kvK = move(kvK).sliceUpdate(0, 34, (tensor of (float, 1, 2, 32)).full(0.4f))
                kvV = move(kvV).sliceUpdate(0, 34, (tensor of (float, 1, 2, 32)).full(0.9f))
                def qGqa = tensor.arange(2 * 3 * 32).reshape of (2, 3, 32) ().cast of float () * 0.02f - 0.5f
                def flashGqa = fn (
                    q: tensor of (float, 2, 3, 32),
                    kc: tensor of (float, 36, 2, 32),
                    vc: tensor of (float, 36, 2, 32),
                ): tensor of (float, 2, 3, 32) -> (
                    def kk = kc.sliceAxis(0, 2..<35).transpose(0, 1)
                    def vv = vc.sliceAxis(0, 2..<35).transpose(0, 1)
                    def sc = q.matmul(kk.transpose(1, 2)) * 0.1767767f
                    def mx = sc.max(2, true)
                    def ex = (sc - mx.broadcast of (2, 3, 33) ()).exp()
                    (ex / ex.sum(2, true).broadcast of (2, 3, 33) ()).matmul(vv)
                )
                def fgGpu = flashGqa(qGqa, kvK, kvV)
                def fgCpu = literally (flashGqa(qGqa, kvK, kvV))
                for kh in 0..<2 do (
                    for g in 0..<3 do (
                        approx(fgGpu.get(kh, g, 0), fgCpu.get(kh, g, 0), 3.0e-4f)
                        approx(fgGpu.get(kh, g, 31), fgCpu.get(kh, g, 31), 3.0e-4f)
                    )
                )

                # 8. toArray() mutation isolation + literally unwind safety
                def arr = smGpu.flatten().toArray()
                def saved0 = smGpu.get(0, 0)
                arr.at(0) = 999.0f
                approx(smGpu.get(0, 0), saved0)

                var litCaught = false
                try (
                    literally (
                        def bad = experts.matmulIndexed((tensor of (int, 1)).of(99), (tensor of (float, 33)).zeros())
                        discard(bad)
                    )
                ) catch (
                    litCaught = true
                )
                assert(litCaught)
                # GPU offload must still be active after exception unwind from literally (...)!
                def postUnwind = rmsFn(nx, nr, nw)
                approx(postUnwind.get(0, 0), literally (rmsFn(nx, nr, nw)).get(0, 0), 2.0e-4f)

                assert(gpu.vramUsedBytes() > 0L, "Expected non-zero VRAM pool allocation after GPU ops")
                gpu.sync()
                println("WEBGPU_ALL_OK:", gpu.deviceName())
                """;

        // Verify the exact same program passes on JVM CPU first!
        BabbleScriptEngine jvmEngine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        jvmEngine.put(BabbleScriptEngine.MODE, "compile");
        String jvmAdapted =
                babbleProgram.replace(
                        "assert(gpu.isAvailable(), \"Expected WebGPU active in headless Chrome + SwiftShader\")\n"
                                + "assert(gpu.deviceName().length() > 0)\n"
                                + "assert(gpu.maxBufferSize() > 0L)",
                        "discard(gpu.isAvailable())");
        jvmAdapted =
                jvmAdapted.replace(
                        "assert(gpu.vramUsedBytes() > 0L, \"Expected non-zero VRAM pool allocation after GPU ops\")",
                        "assert(gpu.vramUsedBytes() >= 0L)");
        StringWriter jvmOut = new StringWriter();
        jvmEngine.getContext().setWriter(jvmOut);
        jvmEngine.eval(jvmAdapted);
        Assertions.assertTrue(jvmOut.toString().contains("WEBGPU_ALL_OK:"));

        // Compile to WasmGC + WebGPU (--gpu=webgpu, -O2 so TensorFusedKernel + fused norm/matmul
        // fire!)
        Path webDir = tmp.resolve("webgpu_page");
        Files.createDirectories(webDir);
        Path baFile = tmp.resolve("webgpu_suite.ba");
        Files.writeString(baFile, babbleProgram);
        Path wasmFile = webDir.resolve("suite.wasm");

        CompiledWasm compiled = compileWasmFile(baFile, wasmFile, 2, GpuMode.WEBGPU);
        Assertions.assertTrue(Files.exists(compiled.jsGluePath()));

        // Write strict CSP-compliant HTML + external ES module (zero inline script!)
        Files.writeString(
                webDir.resolve("index.html"),
                """
                <!doctype html>
                <html lang="en">
                <head>
                  <meta charset="utf-8">
                  <title>Babble WebGPU Conformance</title>
                </head>
                <body>
                  <div id="status">RUNNING</div>
                  <pre id="output"></pre>
                  <script type="module" src="./boot.mjs"></script>
                </body>
                </html>
                """);
        Files.writeString(
                webDir.resolve("boot.mjs"),
                """
                import { runBabble } from './suite.mjs';

                const statusEl = document.getElementById('status');
                const outEl = document.getElementById('output');
                const lines = [];

                try {
                  const inst = await runBabble({
                    stdout: (s) => lines.push(s),
                    stderr: (s) => lines.push('ERR:' + s),
                  });
                  const text = lines.join('');
                  outEl.textContent = text;
                  if (!text.includes('WEBGPU_ALL_OK:')) {
                    throw new Error('Missing WEBGPU_ALL_OK marker in output: ' + text);
                  }
                  const pipelines = inst._babbleGpu?.pipelineCount ?? 0;
                  if (pipelines < 10) {
                    throw new Error('Expected >= 10 lazily compiled WGSL pipelines, got ' + pipelines);
                  }
                  statusEl.textContent = 'PASS (' + pipelines + ' WGSL pipelines)';
                  statusEl.dataset.done = '1';
                } catch (err) {
                  const msg = err && err.stack ? err.stack : String(err);
                  outEl.textContent = lines.join('') + '\\n' + msg;
                  statusEl.textContent = 'FAIL: ' + msg;
                  statusEl.dataset.error = msg;
                  statusEl.dataset.done = '1';
                }
                """);

        Path smokeScript = RepoPaths.resolve("src/tools/smoke_browser_pages.mjs");
        Process proc =
                buildBrowserSmokeProcess(nodeBin.get(), smokeScript, webDir, chromeBin.get());
        String out;
        try (var in = proc.getInputStream()) {
            out = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        Assertions.assertTrue(
                proc.waitFor(60, TimeUnit.SECONDS), "Browser smoke timed out:\n" + out);
        Assertions.assertEquals(0, proc.exitValue(), "Browser WebGPU smoke failed:\n" + out);
        Assertions.assertTrue(out.contains("[PASS] WebGPU WasmGC + JSPI compute smoke"), out);
    }

    @Test
    public void testBrowserWebGpuQuantizedFormatsAndSubOffsets(@TempDir Path tmp) throws Exception {
        Optional<String> nodeBin = findNodeBinary();
        Optional<String> chromeBin = findChromeBinary();
        Assumptions.assumeTrue(
                nodeBin.isPresent() && chromeBin.isPresent(),
                "Requires Node.js 24+ and headless Chrome/Chromium for WebGPU quantized verification");

        // Deterministic synthetic raw byte buffers covering all 9 non-f32 mmap formats:
        // F16 (2B), BF16 (2B), Q4_0 (18B/32), Q8_0 (34B/32), MXFP4 (17B/32),
        // Q2_K (84B/256), Q4_K (144B/256), Q5_K (176B/256), Q6_K (210B/256).
        String babbleProgram =
                """
                def gpu = import("std/gpu")
                def io = import("std/io")
                def math = import("std/math")

                def approx = fn (actual: float, expected: float, tol: float = 1.0e-3f): void -> (
                    def diff = math.abs(double(actual) - double(expected))
                    def scale = math.max(1.0, math.abs(double(expected)))
                    assert(
                        diff <= double(tol) * scale + 1.0e-5,
                        "quant mismatch: actual=" + actual + ", expected=" + expected,
                    )
                )

                def makeFormatBytes = fn (
                    numBlocks: int, baseOff: int, blkBytes: int, fmt: string, seed: int
                ): shared array of byte -> (
                    def len = baseOff + numBlocks * blkBytes + 32
                    def b = array of byte (len)
                    for i in 0..<len do (
                        b.at(i) = byte.wrap(i * 131 + seed * 53 + 19)
                    )
                    if fmt == "f16" or fmt == "bf16" then (
                        def count = (numBlocks * blkBytes) // 2
                        for k in 0..<count do (
                            def hiPos = baseOff + k * 2 + 1
                            def rawHi = b.at(hiPos).toUnsignedInt()
                            b.at(hiPos) = byte.wrap((rawHi & 0x9F) | 0x20)
                        )
                    ) else (
                        for blk in 0..<numBlocks do (
                            def p = baseOff + blk * blkBytes
                            def dBits = 0x3400 + (blk & 3) * 0x0100
                            if fmt == "q4_0" or fmt == "q8_0" then (
                                b.setI16LE(p, dBits)
                            ) else if fmt == "mxfp4" then (
                                b.at(p) = byte.wrap(125 + (blk & 3))
                            ) else if fmt == "q2_k" then (
                                b.setI16LE(p + 80, dBits)
                                b.setI16LE(p + 82, 0x3000)
                            ) else if fmt == "q4_k" or fmt == "q5_k" then (
                                b.setI16LE(p, dBits)
                                b.setI16LE(p + 2, 0x3000)
                            ) else if fmt == "q6_k" then (
                                b.setI16LE(p + 208, dBits)
                            )
                        )
                    )
                    freeze(b)
                )

                def checkFormat32 = fn io (fmt: string, blkBytes: int, seed: int): void -> (
                    # 4 rows x 64 cols = 8 blocks of 32 weights
                    def raw = makeFormatBytes(8, 32, blkBytes, fmt, seed)
                    def reg = io.BytesMappedRegion(raw, 0L, long(raw.size()))
                    # Non-256-byte GGUF file offset (32B aligned!)
                    def w = (tensor of (float, 4, 64)).fromMmap(reg, 32L, fmt, 4, 64)
                    def x1 = tensor.arange(64).cast of float () * 0.05f - 1.0f
                    def x3 = tensor.arange(192).reshape of (64, 3) ().cast of float () * 0.03f - 0.5f
                    def x8 = tensor.arange(512).reshape of (64, 8) ().cast of float () * 0.02f - 0.4f

                    # 1. GEMV (N=1 & N=3) and tiled GEMM (N=8)
                    def y1Gpu = w.matmul(x1)
                    def y1Cpu = literally (w.matmul(x1))
                    def y3Gpu = w.matmul(x3)
                    def y3Cpu = literally (w.matmul(x3))
                    def y8Gpu = w.matmul(x8)
                    def y8Cpu = literally (w.matmul(x8))
                    for r in 0..<4 do (
                        approx(y1Gpu.get(r), y1Cpu.get(r))
                        for c in 0..<3 do (approx(y3Gpu.get(r, c), y3Cpu.get(r, c)))
                        for c in 0..<8 do (approx(y8Gpu.get(r, c), y8Cpu.get(r, c)))
                    )

                    # 2. Sub-offset row slice (non-256-byte GPU buffer offset!) + index.contiguous() + gather
                    def wSub = w.sliceAxis(0, 1..<4)
                    def ysGpu = wSub.matmul(x1)
                    def ysCpu = literally (wSub.matmul(x1))
                    for r in 0..<3 do (approx(ysGpu.get(r), ysCpu.get(r)))

                    def row2Gpu = w.select(0, 2).contiguous()
                    def row2Cpu = literally (w.select(0, 2).contiguous())
                    approx(row2Gpu.get(0), row2Cpu.get(0))
                    approx(row2Gpu.get(63), row2Cpu.get(63))

                    def gIds = (tensor of (int, 2)).of(3, 1)
                    def gGpu = w.gather(0, gIds)
                    def gCpu = literally (w.gather(0, gIds))
                    approx(gGpu.get(0, 17), gCpu.get(0, 17))
                    approx(gGpu.get(1, 49), gCpu.get(1, 49))
                )

                def checkFormat256 = fn io (fmt: string, blkBytes: int, seed: int): void -> (
                    # 4 rows x 256 cols -> row 2 slice sits at 2 * blkBytes (e.g. Q4_K: 288 = 256 + 32!)
                    def raw = makeFormatBytes(4, 64, blkBytes, fmt, seed)
                    def reg = io.BytesMappedRegion(raw, 0L, long(raw.size()))
                    def w = (tensor of (float, 4, 256)).fromMmap(reg, 64L, fmt, 4, 256)
                    def x1 = tensor.arange(256).cast of float () * 0.01f - 1.2f
                    def x8 = tensor.arange(2048).reshape of (256, 8) ().cast of float () * 0.005f - 0.5f

                    def y1Gpu = w.matmul(x1)
                    def y1Cpu = literally (w.matmul(x1))
                    def y8Gpu = w.matmul(x8)
                    def y8Cpu = literally (w.matmul(x8))
                    for r in 0..<4 do (
                        approx(y1Gpu.get(r), y1Cpu.get(r))
                        for c in 0..<8 do (approx(y8Gpu.get(r, c), y8Cpu.get(r, c)))
                    )

                    # Row 2..4 slice forces alignedOff = 256, byte_off_rem = 32 on Q4_K (2*144 = 288)!
                    def wSub = w.sliceAxis(0, 2..<4)
                    def ysGpu = wSub.matmul(x1)
                    def ysCpu = literally (wSub.matmul(x1))
                    approx(ysGpu.get(0), ysCpu.get(0))
                    approx(ysGpu.get(1), ysCpu.get(1))

                    def gGpu = w.gather(0, (tensor of (int, 2)).of(2, 0))
                    def gCpu = literally (w.gather(0, (tensor of (int, 2)).of(2, 0)))
                    approx(gGpu.get(0, 200), gCpu.get(0, 200))
                    approx(gGpu.get(1, 33), gCpu.get(1, 33))
                )

                checkFormat32("f16", 64, 1)
                checkFormat32("bf16", 64, 2)
                checkFormat32("q4_0", 18, 3)
                checkFormat32("q8_0", 34, 4)
                checkFormat32("mxfp4", 17, 5)
                checkFormat256("q2_k", 84, 6)
                checkFormat256("q4_k", 144, 7)
                checkFormat256("q5_k", 176, 8)
                checkFormat256("q6_k", 210, 9)

                # Single-pass rank-3 quantized MoE matmulIndexed (MXFP4 & Q4_K)
                def rawMoe = makeFormatBytes(4 * 5 * 2, 32, 17, "mxfp4", 19)
                def regMoe = io.BytesMappedRegion(rawMoe, 0L, long(rawMoe.size()))
                def wMoe = (tensor of (float, 4, 5, 64)).fromMmap(regMoe, 32L, "mxfp4", 4, 5, 64)
                def moeIds = (tensor of (int, 2, 2)).of(3, 0, 2, 1)
                def moeX = tensor.arange(128).reshape of (64, 2) ().cast of float () * 0.02f - 0.6f
                def moeGpu = wMoe.matmulIndexed(moeIds, moeX)
                def moeCpu = literally (wMoe.matmulIndexed(moeIds, moeX))
                for r in 0..<5 do (
                    for t in 0..<2 do (
                        for b in 0..<2 do (
                            approx(moeGpu.get(r, t, b), moeCpu.get(r, t, b))
                        )
                    )
                )

                println("QUANT_WEBGPU_OK:", gpu.isAvailable())
                """;

        // 1. Verify Node.js --gpu=auto Wasm CPU fallback runs all 9 quantized formats cleanly!
        Path autoSrc = tmp.resolve("quant_auto.ba");
        Files.writeString(autoSrc, babbleProgram);
        CompiledWasm autoCompiled =
                compileWasmFile(autoSrc, tmp.resolve("quant_auto.wasm"), 2, GpuMode.AUTO);
        Process nodeProc =
                NodeWasmRunner.nodeProcess(autoCompiled.jsGluePath().toString())
                        .redirectErrorStream(true)
                        .start();
        String nodeOut;
        try (var in = nodeProc.getInputStream()) {
            nodeOut = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        Assertions.assertTrue(nodeProc.waitFor(30, TimeUnit.SECONDS));
        Assertions.assertEquals(0, nodeProc.exitValue(), "Node quantized fallback:\n" + nodeOut);
        Assertions.assertTrue(nodeOut.contains("QUANT_WEBGPU_OK:false"), nodeOut);

        // 2. Verify live headless Chrome + SwiftShader WebGPU execution across all 9 formats!
        Path webDir = tmp.resolve("quant_webgpu_page");
        Files.createDirectories(webDir);
        compileWasmFile(autoSrc, webDir.resolve("suite.wasm"), 2, GpuMode.WEBGPU);
        Files.writeString(
                webDir.resolve("index.html"),
                """
                <!doctype html>
                <html lang="en"><head><meta charset="utf-8"><title>Quant WebGPU</title></head>
                <body><div id="status">RUNNING</div><pre id="output"></pre>
                <script type="module" src="./boot.mjs"></script></body></html>
                """);
        Files.writeString(
                webDir.resolve("boot.mjs"),
                """
                import { runBabble } from './suite.mjs';
                const statusEl = document.getElementById('status');
                const outEl = document.getElementById('output');
                const lines = [];
                try {
                  await runBabble({
                    stdout: (s) => lines.push(s),
                    stderr: (s) => lines.push('ERR:' + s),
                  });
                  const text = lines.join('');
                  outEl.textContent = text;
                  if (!text.includes('QUANT_WEBGPU_OK:true')) {
                    throw new Error('Missing QUANT_WEBGPU_OK:true in: ' + text);
                  }
                  statusEl.textContent = 'PASS';
                  statusEl.dataset.done = '1';
                } catch (err) {
                  const msg = err && err.stack ? err.stack : String(err);
                  outEl.textContent = lines.join('') + '\\n' + msg;
                  statusEl.textContent = 'FAIL: ' + msg;
                  statusEl.dataset.error = msg;
                  statusEl.dataset.done = '1';
                }
                """);
        Path smokeScript = RepoPaths.resolve("src/tools/smoke_browser_pages.mjs");
        Process browserProc =
                buildBrowserSmokeProcess(nodeBin.get(), smokeScript, webDir, chromeBin.get());
        String browserOut;
        try (var in = browserProc.getInputStream()) {
            browserOut = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        Assertions.assertTrue(browserProc.waitFor(60, TimeUnit.SECONDS), browserOut);
        Assertions.assertEquals(0, browserProc.exitValue(), browserOut);
    }

    @Test
    public void testBrowserWebGpuBip032SoundnessMemoryGrowOomAndDeviceLost(@TempDir Path tmp)
            throws Exception {
        Optional<String> nodeBin = findNodeBinary();
        Optional<String> chromeBin = findChromeBinary();
        Assumptions.assumeTrue(
                nodeBin.isPresent() && chromeBin.isPresent(),
                "Requires Node.js 24+ and headless Chrome/Chromium for WebGPU BIP032 soundness");

        String babbleProgram =
                """
                def gpu = import("std/gpu")
                def math = import("std/math")

                # 1. BIP092 §7.2..§7.6: view aliasing vs unique FBIP, memory.grow detachment across
                # JSPI readbacks, exception unwind across dispatches, >256-elem reduce/topk ties,
                # special floats (-Inf, NaN), and strict unbroadcast FlashAttention shape checks.
                export def runSoundnessChecks = fn io (): string -> (
                    assert(gpu.isAvailable(), "Expected active WebGPU before device.lost")

                    # §7.2: taking a view or alias prevents in-place GPUBuffer overwrite
                    def base = tensor.arange(65).cast of float () + 1.0f
                    def viewSlice = base.sliceAxis(0, 5..<25)
                    def derived = viewSlice * 2.0f + 3.0f
                    assert(base.get(5) == 6.0f and derived.get(0) == 15.0f)

                    # §7.3: force linear memory.grow (>8 MiB new linear allocations) between
                    # GPU upload, compute dispatch, and async JSPI mapAsync readback!
                    def preGrow = (tensor.arange(1025).cast of float () * 0.5f).exp()
                    def bigA = (tensor of (float, 1048576)).full(1.25f)
                    def bigB = bigA + 0.75f
                    assert(math.abs(double(preGrow.get(2)) - math.E) < 1.0e-4)
                    assert(bigB.get(1048575) == 2.0f)

                    # §7.4: interleaved GPU dispatches + TensorShapeException unwind restores $g_sp
                    def gqaDyn = fn (
                        q: tensor of (float, dyn, dyn, dyn),
                        k: tensor of (float, dyn, dyn, dyn),
                        v: tensor of (float, dyn, dyn, dyn),
                        m: tensor of (float, dyn, dyn, dyn),
                    ): tensor of (float, dyn, dyn, dyn) -> (
                        def sc = q.matmul(k.transpose(1, 2)) * 0.5f + m
                        def ex = (sc - sc.max(2, true)).exp()
                        (ex / ex.sum(2, true)).matmul(v)
                    )
                    def q3: tensor of (float, dyn, dyn, dyn) = (tensor of (float, 2, 3, 8)).ones()
                    def k3: tensor of (float, dyn, dyn, dyn) = (tensor of (float, 2, 5, 8)).ones()
                    def mBcast: tensor of (float, dyn, dyn, dyn) = (tensor of (float, 1, 3, 5)).zeros()
                    def mBad: tensor of (float, dyn, dyn, dyn) = (tensor of (float, 3, 3, 5)).zeros()
                    def kBad: tensor of (float, dyn, dyn, dyn) = (tensor of (float, 3, 5, 8)).ones()
                    def mOk: tensor of (float, dyn, dyn, dyn) = (tensor of (float, 2, 3, 5)).zeros()
                    assert(gqaDyn(q3, k3, k3, mBcast).dim(0) == 2)
                    assert(try (discard(gqaDyn(q3, k3, k3, mBad)); false) catch (true))
                    assert(try (discard(gqaDyn(q3, kBad, kBad, mOk)); false) catch (true))

                    # §7.6: >256-element workgroup-cooperative argmax/topk ties & NaN/-Inf attention
                    def b = (tensor of (float, 517)).builder()
                    for i in 0..<517 do (b.set(i, float(i % 17)))
                    b.set(37, 100.0f); b.set(300, 100.0f); b.set(510, 100.0f)
                    b.set(12, 99.5f); b.set(401, 99.5f)
                    def tied = b.build()
                    assert(tied.argmax().item() == 37)
                    def (tv, ti) = tied.topk(0, 5)
                    assert(ti.get(0) == 37 and ti.get(1) == 300 and ti.get(2) == 510)
                    assert(ti.get(3) == 12 and ti.get(4) == 401 and tv.get(0) == 100.0f)

                    def q2: tensor of (float, dyn, dyn) = (tensor of (float, 2, 4)).ones()
                    def k2: tensor of (float, dyn, dyn) = (tensor of (float, 3, 4)).ones()
                    def v2: tensor of (float, dyn, dyn) = (tensor of (float, 3, 4)).of(
                        2.0f, 2.0f, 2.0f, 2.0f,
                        10.0f, 10.0f, 10.0f, 10.0f,
                        999.0f, 999.0f, 999.0f, 999.0f,
                    )
                    def nInf = -1.0f / 0.0f
                    def nanF = 0.0f / 0.0f
                    def mSpec: tensor of (float, dyn, dyn) = (tensor of (float, 2, 3)).of(
                        0.0f, nInf, nInf,
                        0.0f, nanF, 0.0f,
                    )
                    def sdpa = fn (
                        qa: tensor of (float, dyn, dyn),
                        ka: tensor of (float, dyn, dyn),
                        va: tensor of (float, dyn, dyn),
                        ma: tensor of (float, dyn, dyn),
                    ): tensor of (float, dyn, dyn) -> (
                        def sc = qa.matmul(ka.transpose(0, 1)) * 0.5f + ma
                        def ex = (sc - sc.max(1, true)).exp()
                        (ex / ex.sum(1, true)).matmul(va)
                    )
                    def specOut = sdpa(q2, k2, v2, mSpec)
                    assert(math.abs(double(specOut.get(0, 0)) - 2.0) < 1.0e-4)
                    assert(math.isNaN(double(specOut.get(1, 0))))
                    "GPU_PHASE_OK"
                )

                # 2. §7.5a: strict VRAM budget cap throws java.lang.OutOfMemoryError (non-catchable Error
                # in Babble BIP028; unwinds cleanly to JS host while restoring $g_sp!).
                export def triggerVramOom = fn io (): float -> (
                    gpu.setVramBudgetBytes(1024L)
                    def huge = (tensor of (float, 32768)).ones() + 1.0f
                    huge.get(0)
                )

                export def resetVramBudget = fn io (): void -> (
                    gpu.setVramBudgetBytes(0L)
                )

                # 3. §7.5b: invoked AFTER host destroys GPUDevice under --gpu=auto; verifies clean
                # fallback to Wasm SIMD CPU with zero hung JSPI promises!
                export def runAfterDeviceLost = fn io (): string -> (
                    assert(not gpu.isAvailable(), "Expected gpu.isAvailable() == false after device.lost")
                    def a = tensor.arange(64).reshape of (8, 8) ().cast of float ()
                    def c = a.matmul(a)
                    assert(c.get(1, 2) > 0.0f)
                    "LOST_FALLBACK_OK:" + int(c.get(0, 1))
                )
                """;

        Path webDir = tmp.resolve("soundness_webgpu_page");
        Files.createDirectories(webDir);
        Path src = tmp.resolve("soundness.ba");
        Files.writeString(src, babbleProgram);
        // Compile with --gpu=auto so post-device.lost operations fall back cleanly to Wasm SIMD CPU
        compileWasmFile(src, webDir.resolve("suite.wasm"), 2, GpuMode.AUTO);

        Files.writeString(
                webDir.resolve("index.html"),
                """
                <!doctype html>
                <html lang="en"><head><meta charset="utf-8"><title>BIP032 WebGPU</title></head>
                <body><div id="status">RUNNING</div><pre id="output"></pre>
                <script type="module" src="./boot.mjs"></script></body></html>
                """);
        Files.writeString(
                webDir.resolve("boot.mjs"),
                """
                import { runBabble } from './suite.mjs';
                const statusEl = document.getElementById('status');
                const outEl = document.getElementById('output');
                try {
                  const inst = await runBabble();
                  const r1 = await inst.babble.runSoundnessChecks();
                  if (r1 !== 'GPU_PHASE_OK') {
                    throw new Error('Unexpected phase 1 result: ' + r1);
                  }
                  let oomMsg = '';
                  try {
                    await inst.babble.triggerVramOom();
                  } catch (oomErr) {
                    oomMsg = String(oomErr && oomErr.message ? oomErr.message : oomErr);
                  }
                  await inst.babble.resetVramBudget();
                  if (!oomMsg.includes('OutOfMemoryError')) {
                    throw new Error('Expected OutOfMemoryError from strict VRAM cap, got: ' + oomMsg);
                  }
                  const dev = inst._babbleGpu?.device;
                  if (!dev) {
                    throw new Error('Missing active GPUDevice on inst._babbleGpu');
                  }
                  const lostPromise = dev.lost;
                  dev.destroy();
                  await lostPromise;
                  const r2 = await inst.babble.runAfterDeviceLost();
                  if (!String(r2).startsWith('LOST_FALLBACK_OK:')) {
                    throw new Error('Unexpected post-lost fallback result: ' + r2);
                  }
                  outEl.textContent = r1 + '\\n' + r2;
                  statusEl.textContent = 'PASS';
                  statusEl.dataset.done = '1';
                } catch (err) {
                  const msg = err && err.stack ? err.stack : String(err);
                  outEl.textContent = msg;
                  statusEl.textContent = 'FAIL: ' + msg;
                  statusEl.dataset.error = msg;
                  statusEl.dataset.done = '1';
                }
                """);

        Path smokeScript = RepoPaths.resolve("src/tools/smoke_browser_pages.mjs");
        Process browserProc =
                buildBrowserSmokeProcess(nodeBin.get(), smokeScript, webDir, chromeBin.get());
        String browserOut;
        try (var in = browserProc.getInputStream()) {
            browserOut = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        Assertions.assertTrue(browserProc.waitFor(60, TimeUnit.SECONDS), browserOut);
        Assertions.assertEquals(0, browserProc.exitValue(), browserOut);
    }

    private record CompiledWasm(WasmCompiler.CompileResult result, String wat, Path jsGluePath) {}

    private static CompiledWasm compileWasmFile(
            Path src, Path outWasm, int optLevel, GpuMode gpuMode) throws Exception {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, "compile");
        engine.put(BabbleCompiler.OPT_LEVEL, optLevel);
        FileModuleSource source = FileModuleSource.rooted(src.getParent());
        List<BabbleScriptEngine.HirProgramModule> hirMods =
                engine.compileProgramToHir(
                        source,
                        src.toAbsolutePath().normalize().toString(),
                        CompilationTarget.WASM_JS);
        List<WasmProgramLinker.ModuleInput> inputs =
                hirMods.stream()
                        .map(m ->
                                new WasmProgramLinker.ModuleInput(
                                        m.id().key(),
                                        m.id().displayName(),
                                        m.hir(),
                                        m.staticImportKeys(),
                                        null))
                        .toList();
        WasmCompiler.Options opts =
                new WasmCompiler.Options(
                                CompilationTarget.WASM_JS,
                                true,
                                false,
                                false,
                                false,
                                false,
                                true,
                                optLevel)
                        .withGpuMode(gpuMode);
        WasmCompiler.CompileResult res =
                WasmCompiler.compile(inputs, opts, outWasm.getFileName().toString());
        Assertions.assertTrue(res.ok(), () -> "Portability errors: " + res.portabilityErrors());
        WasmCompiler.writeOutputs(res, outWasm, opts);
        String base = outWasm.getFileName().toString();
        String mjs =
                (base.endsWith(".wasm") ? base.substring(0, base.length() - 5) : base) + ".mjs";
        Path jsPath = outWasm.toAbsolutePath().normalize().getParent().resolve(mjs);
        return new CompiledWasm(res, WatPrinter.print(res.module()), jsPath);
    }

    private static Process buildBrowserSmokeProcess(
            String nodeBin, Path smokeScript, Path webDir, String chromeBin) throws Exception {
        ProcessBuilder pb =
                new ProcessBuilder(
                        nodeBin,
                        smokeScript.toString(),
                        "--webgpu",
                        webDir.toString(),
                        "--require-browser");
        pb.environment().put("CHROME_BIN", chromeBin);
        pb.redirectErrorStream(true);
        return pb.start();
    }

    private static Optional<String> findChromeBinary() {
        String env = System.getenv("CHROME_BIN");
        if (env != null && !env.isBlank() && Files.isExecutable(Path.of(env))) {
            return Optional.of(env);
        }
        for (String c :
                List.of(
                        "/usr/bin/google-chrome",
                        "/usr/bin/google-chrome-stable",
                        "/usr/bin/chromium",
                        "/usr/bin/chromium-browser")) {
            if (Files.isExecutable(Path.of(c))) {
                return Optional.of(c);
            }
        }
        Path pwRoot = Path.of(System.getProperty("user.home", ""), ".cache", "ms-playwright");
        if (Files.isDirectory(pwRoot)) {
            try (Stream<Path> s = Files.list(pwRoot)) {
                List<Path> dirs =
                        s.filter(p -> p.getFileName().toString().startsWith("chromium-"))
                                .sorted()
                                .toList();
                for (int i = dirs.size() - 1; i >= 0; i--) {
                    Path linux = dirs.get(i).resolve("chrome-linux64/chrome");
                    if (Files.isExecutable(linux)) {
                        return Optional.of(linux.toString());
                    }
                }
            } catch (Exception ignored) {
                // ignore
            }
        }
        return Optional.empty();
    }

    private static Optional<String> findNodeBinary() {
        String home = System.getProperty("user.home", "");
        List<String> candidates =
                List.of(
                        home + "/.nvm/versions/node/v24.14.0/bin/node",
                        "/home/linuxbrew/.linuxbrew/bin/node",
                        "/usr/local/bin/node",
                        "/usr/bin/node");
        for (String c : candidates) {
            if (Files.isExecutable(Path.of(c))) {
                return Optional.of(c);
            }
        }
        Path nvmDir = Path.of(home, ".nvm", "versions", "node");
        if (Files.isDirectory(nvmDir)) {
            try (Stream<Path> s = Files.list(nvmDir)) {
                Optional<Path> found =
                        s.sorted()
                                .map(d -> d.resolve("bin/node"))
                                .filter(Files::isExecutable)
                                .reduce((a, b) -> b);
                if (found.isPresent()) {
                    return Optional.of(found.get().toString());
                }
            } catch (Exception ignored) {
                // ignore
            }
        }
        return Optional.empty();
    }
}
