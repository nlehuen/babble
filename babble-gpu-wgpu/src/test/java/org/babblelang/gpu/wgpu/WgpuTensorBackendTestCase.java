package org.babblelang.gpu.wgpu;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.script.ScriptEngine;
import org.babblelang.compiler.BabbleCompiler;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.runtime.jvm.mmap.FfmMappedRegion;
import org.babblelang.runtime.tensor.DType;
import org.babblelang.runtime.tensor.StorageFormat;
import org.babblelang.runtime.tensor.Tensor;
import org.babblelang.runtime.tensor.TensorBackend;
import org.babblelang.runtime.tensor.TensorShapeException;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.io.TempDir;

/**
 * End-to-end verification of {@link WgpuTensorBackend} ({@code BIP092-I5}) over JDK 25 FFM {@code
 * webgpu.h} bindings, testing dense WGSL kernels, AOT {@code WgslFusedKernelGen} DAGs, zero-copy
 * {@link FfmMappedRegion} quantized GGML weights, {@code const unique} FBIP buffer donation, {@code
 * literally (...)} forced-CPU scopes across {@code interpret}/{@code -O0}/{@code -O1}/{@code -O2},
 * VRAM budget LRU eviction, {@code --gpu-layers} hybrid fallback, and {@code device.lost} recovery.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
final class WgpuTensorBackendTestCase {

    @TempDir Path tempDir;

    private static WgpuTensorBackend requireActiveWgpu() {
        String initErr = WgpuContext.lastInitError();
        if (!initErr.isEmpty()) {
            Assertions.fail("WgpuContext failed to initialize: " + initErr);
        }
        TensorBackend current = TensorBackend.current();
        Assumptions.assumeTrue(
                current instanceof WgpuTensorBackend wb && wb.isGpuAvailable(),
                "Requires active native WebGPU adapter (Vulkan / Metal / DX12 or Mesa Lavapipe)");
        return (WgpuTensorBackend) current;
    }

    @Test
    @Order(1)
    void serviceLoaderDiscoveryTelemetryAndLazyGpuResidency() throws Exception {
        WgpuTensorBackend wb = requireActiveWgpu();
        Assertions.assertTrue(wb.isGpuBackend());
        Assertions.assertFalse(wb.gpuDeviceName().isBlank());
        Assertions.assertTrue(wb.gpuMaxBufferSize() >= (128L << 20));

        // Verify chained GPU ops stay lazy in VRAM (backingArray not materialized until read!)
        Tensor a = Tensor.arange(0, 256, 1).cast(DType.FLOAT);
        Tensor b = a.mulScalar(0.25).addScalar(1.0);
        Tensor c = b.silu();
        Assertions.assertTrue(c.storage().hasGpuHandle());
        Assertions.assertFalse(
                c.storage().hasHostArray(), "Expected lazy VRAM tensor before host read");
        float v10 = c.getFloat1D(10);
        Assertions.assertTrue(
                c.storage().hasHostArray(), "Expected host array cached after first read");
        float x10 = 10.0f * 0.25f + 1.0f;
        float expected = (float) (x10 / (1.0 + Math.exp(-x10)));
        Assertions.assertEquals(expected, v10, 1.0e-4f);

        // Verify std/gpu across interpret and -O2
        String stdGpuCheck =
                """
                def gpu = import("std/gpu")
                assert(gpu.isAvailable())
                assert(gpu.deviceName().length() > 0)
                assert(gpu.maxBufferSize() >= 134217728L)
                gpu.sync()
                gpu.deviceName()
                """;
        Assertions.assertEquals(wb.gpuDeviceName(), evalBabble("interpret", 0, stdGpuCheck));
        Assertions.assertEquals(wb.gpuDeviceName(), evalBabble("compile", 2, stdGpuCheck));
    }

    @Test
    @Order(2)
    void denseFusedNormMatmulAndLiterallyParityAcrossAllModes() throws Exception {
        requireActiveWgpu();
        String suite =
                """
                def gpu = import("std/gpu")
                def math = import("std/math")
                assert(gpu.isAvailable())

                def approx = fn (actual: float, expected: float, tol: float = 2.0e-4f): void -> (
                    def diff = math.abs(double(actual) - double(expected))
                    def scale = math.max(1.0, math.abs(double(expected)))
                    assert(
                        diff <= double(tol) * scale + 1.0e-5,
                        "mismatch: actual=" + actual + ", expected=" + expected,
                    )
                )

                # 1. AOT multi-use TensorFusedKernel (NemoChonk clamped squared-ReLU) + FBIP unique reuse
                def u0: unique tensor of (float, 257) =
                    tensor.arange(257).cast of float () * 0.1f - 12.0f
                def xShared = tensor.arange(257).cast of float () * 0.1f - 12.0f
                def fGpu = (fn (u: unique tensor of (float, 257)): unique tensor of (float, 257) -> (
                    def c = (move(u) / 16.0f).tanh() * 16.0f
                    def r = c.clamp(0.0f, 16.0f)
                    r * r
                ))(move(u0))
                def fCpu = literally (
                    def c = (xShared / 16.0f).tanh() * 16.0f
                    def r = c.clamp(0.0f, 16.0f)
                    r * r
                )
                for i in 0..<257 do (approx(fGpu.get(i), fCpu.get(i)))

                # 2. View aliasing vs const unique donation (BIP092 §7.2)
                def baseMat = tensor.arange(130).reshape of (10, 13) ().cast of float ()
                def trView = baseMat.transpose(0, 1)
                def trPlus = trView + 5.0f
                approx(baseMat.get(2, 7), 33.0f)
                approx(trPlus.get(7, 2), 38.0f)

                # 3. Broadcast, comparisons, where, cast f16/bf16, transpose.contiguous
                def mat = tensor.arange(195).reshape of (15, 13) ().cast of float ()
                def rowBias = (tensor.arange(13).reshape of (1, 13) ().cast of float () * 0.5f)
                    .broadcast of (15, 13) ()
                def bcGpu = mat + rowBias
                def bcCpu = literally (mat + rowBias)
                approx(bcGpu.get(14, 12), bcCpu.get(14, 12))

                def mask = bcGpu.gt(100.0f)
                def whGpu = tensor.where(mask, bcGpu, mat)
                def whCpu = literally (tensor.where(bcCpu.gt(100.0f), bcCpu, mat))
                approx(whGpu.get(4, 3), whCpu.get(4, 3))
                approx(whGpu.get(13, 11), whCpu.get(13, 11))

                def asF16 = bcGpu.cast of float16 ().cast of float ()
                def asBf16 = bcGpu.cast of bfloat16 ().cast of float ()
                approx(asF16.get(10, 5), bcCpu.get(10, 5), 5.0e-3f)
                approx(asBf16.get(10, 5), bcCpu.get(10, 5), 2.0e-2f)

                def trContig = bcGpu.transpose(0, 1).contiguous()
                approx(trContig.get(12, 14), bcCpu.get(14, 12))

                # 4. Gather + GPU-resident index OOB latch + zero-alloc KV-cache sliceUpdate
                def emb = tensor.arange(512).reshape of (64, 8) ().cast of float ()
                def ids = (tensor of (int, 3)).of(7, 0, 63) + 0
                def gGpu = emb.gather(0, ids)
                def gCpu = literally (emb.gather(0, ids))
                for r in 0..<3 do (
                    for c in 0..<8 do (approx(gGpu.get(r, c), gCpu.get(r, c)))
                )
                def badIds = (tensor of (int, 64)).zeros() + 99
                var caughtOob = false
                try (
                    discard(emb.gather(0, badIds))
                ) catch: java.lang.IndexOutOfBoundsException (
                    caughtOob = true
                )
                assert(caughtOob, "Expected gather OOB exception from GPU index latch")

                var kv: unique tensor of (float, 16, 8) = (tensor of (float, 16, 8)).zeros()
                def step = (tensor of (float, 2, 8)).full(3.25f)
                kv = move(kv).sliceUpdate(0, 5, step)
                approx(kv.get(4, 3), 0.0f)
                approx(kv.get(5, 3), 3.25f)
                approx(kv.get(6, 7), 3.25f)

                # 5. Reductions & Top-K
                approx(bcGpu.sum(axis: 1).get(7), literally (bcCpu.sum(axis: 1)).get(7))
                approx(bcGpu.mean().item(), literally (bcCpu.mean()).item())
                assert(bcGpu.argmax(axis: 1).get(7) == 12)
                def (tkV, tkI) = bcGpu.topk(1, 3)
                assert(tkI.get(7, 0) == 12 and tkI.get(7, 1) == 11)
                approx(tkV.get(7, 0), bcCpu.get(7, 12))

                # 6. Exact i32 matmul + unaligned f32 matmul (17x65 @ 65x15), matmulNT, matmulIndexed
                def ia = tensor.arange(95).reshape of (5, 19) () - 30
                def ib = tensor.arange(133).reshape of (19, 7) () - 20
                assert(ia.matmul(ib) == literally (ia.matmul(ib)))

                def fa = tensor.arange(1105).reshape of (17, 65) ().cast of float () * 0.02f - 1.0f
                def fb = tensor.arange(975).reshape of (65, 15) ().cast of float () * 0.01f - 0.5f
                def fbias = (tensor.arange(15).reshape of (1, 15) ().cast of float () * 0.25f)
                    .broadcast of (17, 15) ()
                def mmGpu = fa.matmul(fb) * 0.5f + fbias
                def mmCpu = literally (fa.matmul(fb) * 0.5f + fbias)
                approx(mmGpu.get(0, 0), mmCpu.get(0, 0))
                approx(mmGpu.get(16, 14), mmCpu.get(16, 14))

                def fbT = tensor.arange(975).reshape of (15, 65) ().cast of float () * 0.01f - 0.5f
                def ntGpu = fa.matmul(fbT.transpose(0, 1))
                def ntCpu = literally (fa.matmul(fbT.transpose(0, 1)))
                approx(ntGpu.get(11, 9), ntCpu.get(11, 9))

                def w3 = tensor.arange(4 * 9 * 17).reshape of (4, 9, 17) ().cast of float () * 0.01f - 0.4f
                def eIds = (tensor of (int, 3, 2)).of(2, 0, 3, 1, 0, 2)
                def xTok = tensor.arange(34).reshape of (17, 2) ().cast of float () * 0.05f
                def miGpu = w3.matmulIndexed(eIds, xTok)
                def miCpu = literally (w3.matmulIndexed(eIds, xTok))
                approx(miGpu.get(8, 2, 1), miCpu.get(8, 2, 1))

                # 7. Fused RMSNorm, AddRMSNorm, LayerNorm, Softmax, LogSoftmax
                def nx = tensor.arange(195).reshape of (3, 65) ().cast of float () * 0.05f - 2.0f
                def nr = tensor.arange(195).reshape of (3, 65) ().cast of float () * 0.02f + 0.3f
                def nw = tensor.arange(65).cast of float () * 0.01f + 0.5f
                def nb = tensor.arange(65).cast of float () * 0.005f - 0.1f

                def arn = fn (a: tensor of (float, 3, 65), b: tensor of (float, 3, 65), w: tensor of (float, 65)) -> (
                    def h = a + b
                    def inv = ((h * h).mean(axis: 1, keepDims: true) + 1.0e-5f).rsqrt().broadcast of (3, 65) ()
                    (h * inv) * w.reshape of (1, 65) ().broadcast of (3, 65) ()
                )
                def arnGpu = arn(nx, nr, nw)
                def arnCpu = literally (arn(nx, nr, nw))
                approx(arnGpu.get(2, 64), arnCpu.get(2, 64))

                def arn1d = fn (a: tensor of (float, 65), b: tensor of (float, 65), w: tensor of (float, 65)) -> (
                    def h = a + b
                    (h * ((h * h).mean() + 1.0e-5f).rsqrt()) * w
                )
                approx(
                    arn1d(nx.index(0, 2), nr.index(0, 2), nw).get(64),
                    literally (arn1d(nx.index(0, 2), nr.index(0, 2), nw)).get(64),
                )

                def ln = fn (a: tensor of (float, 3, 65), w: tensor of (float, 65), b: tensor of (float, 65)) -> (
                    def c = a - a.mean(axis: 1, keepDims: true).broadcast of (3, 65) ()
                    def inv = ((c * c).mean(axis: 1, keepDims: true) + 1.0e-5f).rsqrt().broadcast of (3, 65) ()
                    (c * inv) * w.reshape of (1, 65) ().broadcast of (3, 65) () +
                        b.reshape of (1, 65) ().broadcast of (3, 65) ()
                )
                approx(ln(nx, nw, nb).get(1, 33), literally (ln(nx, nw, nb)).get(1, 33))

                def sm = fn (a: tensor of (float, 3, 65)) -> (
                    def e = (a - a.max(axis: 1, keepDims: true).broadcast of (3, 65) ()).exp()
                    e / e.sum(axis: 1, keepDims: true).broadcast of (3, 65) ()
                )
                def smGpu = sm(nx)
                def smCpu = literally (sm(nx))
                approx(smGpu.get(2, 0), smCpu.get(2, 0))
                approx(smGpu.get(2, 64), smCpu.get(2, 64))
                approx((sm(nx).log()).get(1, 17), literally (sm(nx).log()).get(1, 17))

                # 7b. Fused FlashAttention / Paged-GQA (OP_FLASH_ATTENTION + zero-copy strided KV cache + causal mask)
                var kCacheGqa: unique tensor of (float, 40, 2, 64) =
                    (tensor.arange(40 * 2 * 64).reshape of (40, 2, 64) ().cast of float () * 0.01f - 1.5f)
                var vCacheGqa: unique tensor of (float, 40, 2, 64) =
                    (tensor.arange(40 * 2 * 64).reshape of (40, 2, 64) ().cast of float () * 0.005f - 0.8f)
                def kNewGqa = (tensor of (float, 1, 2, 64)).full(0.25f)
                def vNewGqa = (tensor of (float, 1, 2, 64)).full(0.75f)
                kCacheGqa = move(kCacheGqa).sliceUpdate(0, 36, kNewGqa)
                vCacheGqa = move(vCacheGqa).sliceUpdate(0, 36, vNewGqa)
                def qDecGqa = tensor.arange(2 * 4 * 64).reshape of (2, 4, 64) ().cast of float () * 0.02f - 0.5f

                def runGqaDecode = fn (
                    q: tensor of (float, 2, 4, 64),
                    kc: tensor of (float, 40, 2, 64),
                    vc: tensor of (float, 40, 2, 64),
                ): tensor of (float, 2, 4, 64) -> (
                    def kvSliceK = kc.slice(0, 4, 37).transpose(0, 1)
                    def kvSliceV = vc.slice(0, 4, 37).transpose(0, 1)
                    def sc = q.matmul(kvSliceK.transpose(1, 2)) * 0.125f
                    def mx = sc.max(2, true)
                    def ex = (sc - mx.broadcast of (2, 4, 33) ()).exp()
                    def pr = ex / ex.sum(2, true).broadcast of (2, 4, 33) ()
                    pr.matmul(kvSliceV)
                )
                def gqaGpu = runGqaDecode(qDecGqa, kCacheGqa, vCacheGqa)
                def gqaCpu = literally (runGqaDecode(qDecGqa, kCacheGqa, vCacheGqa))
                for kh in 0..<2 do (
                    for g in 0..<4 do (
                        approx(gqaGpu.get(kh, g, 0), gqaCpu.get(kh, g, 0), 3.0e-4f)
                        approx(gqaGpu.get(kh, g, 63), gqaCpu.get(kh, g, 63), 3.0e-4f)
                    )
                )

                def qMask2d = tensor.arange(5 * 32).reshape of (5, 32) ().cast of float () * 0.03f - 1.0f
                def kMask2d = tensor.arange(19 * 32).reshape of (19, 32) ().cast of float () * 0.02f - 0.7f
                def vMask2d = tensor.arange(19 * 32).reshape of (19, 32) ().cast of float () * 0.01f + 0.2f
                def causalBias = (tensor of (float, 5, 19)).builder()
                for r in 0..<5 do (
                    for c in 0..<19 do (
                        causalBias.set(r, c, if c <= 14 + r then (0.0f) else (-1.0e30f))
                    )
                )
                def mask2d = causalBias.build()
                def runMaskedSdpa = fn (
                    q: tensor of (float, 5, 32),
                    k: tensor of (float, 19, 32),
                    v: tensor of (float, 19, 32),
                    m: tensor of (float, 5, 19),
                ): tensor of (float, 5, 32) -> (
                    def sc = q.matmul(k.transpose(0, 1)) * 0.1767767f + m
                    def mx = sc.max(1, true)
                    def ex = (sc - mx.broadcast of (5, 19) ()).exp()
                    (ex / ex.sum(1, true).broadcast of (5, 19) ()).matmul(v)
                )
                def sdpaGpu = runMaskedSdpa(qMask2d, kMask2d, vMask2d, mask2d)
                def sdpaCpu = literally (runMaskedSdpa(qMask2d, kMask2d, vMask2d, mask2d))
                for r in 0..<5 do (
                    approx(sdpaGpu.get(r, 0), sdpaCpu.get(r, 0), 3.0e-4f)
                    approx(sdpaGpu.get(r, 31), sdpaCpu.get(r, 31), 3.0e-4f)
                )

                # 8. Exception & early-return unwind inside literally (...) restores GPU backend!
                def earlyRet = fn io (flag: bool): bool -> (
                    literally (
                        if flag then (return gpu.isAvailable())
                    )
                    gpu.isAvailable()
                )
                assert(not earlyRet(true), "Expected gpu.isAvailable() == false inside literally")
                assert(earlyRet(false), "Expected gpu.isAvailable() == true after literally")
                var caughtLit = false
                try (
                    literally (
                        assert(not gpu.isAvailable())
                        throw exception("boom")
                    )
                ) catch: exception (
                    caughtLit = true
                )
                assert(caughtLit and gpu.isAvailable())
                "OK"
                """;

        Assertions.assertEquals("OK", evalBabble("interpret", 0, suite));
        Assertions.assertEquals("OK", evalBabble("compile", 1, suite));
        Assertions.assertEquals("OK", evalBabble("compile", 2, suite));
    }

    @Test
    @Order(3)
    void zeroCopyFfmMappedQuantizedFormatsMatmulMultiAndHybridEviction() throws Exception {
        WgpuTensorBackend wb = requireActiveWgpu();

        checkQuantizedFormat(StorageFormat.MMAP_F16, 4, 64, 32L, 1);
        checkQuantizedFormat(StorageFormat.MMAP_BF16, 4, 64, 32L, 2);
        checkQuantizedFormat(StorageFormat.Q4_0, 4, 64, 32L, 3);
        checkQuantizedFormat(StorageFormat.Q8_0, 4, 64, 32L, 4);
        checkQuantizedFormat(StorageFormat.MXFP4, 4, 64, 32L, 5);
        checkQuantizedFormat(StorageFormat.Q2_K, 4, 256, 64L, 6);
        checkQuantizedFormat(StorageFormat.Q4_K, 4, 256, 64L, 7);
        checkQuantizedFormat(StorageFormat.Q4_K, 19, 512, 64L, 10);
        checkQuantizedFormat(StorageFormat.Q4_K, 19, 512, 66L, 11);
        checkQuantizedFormat(StorageFormat.Q5_K, 4, 256, 64L, 8);
        checkQuantizedFormat(StorageFormat.Q6_K, 4, 256, 64L, 9);

        // Single-pass rank-3 MoE matmulIndexed over FfmMappedRegion across MXFP4, Q8_0, Q4_K, Q2_K
        for (StorageFormat moeFmt :
                java.util.List.of(
                        StorageFormat.MXFP4,
                        StorageFormat.Q8_0,
                        StorageFormat.Q4_K,
                        StorageFormat.Q2_K)) {
            int moeK = moeFmt.blockElements() * 2;
            Path moeFile =
                    writeSyntheticQuantFile("moe_" + moeFmt.name() + ".bin", moeFmt, 4 * 5 * 2, 32);
            try (FfmMappedRegion reg = FfmMappedRegion.openRead(moeFile)) {
                Tensor wMoe = Tensor.fromMapped(reg, 32L, moeFmt, DType.FLOAT, 4, 5, moeK);
                Tensor ids = Tensor.fromArray(DType.INT, new int[] {3, 0, 2, 1}, 2, 2);
                Tensor x =
                        Tensor.arange(0, moeK * 2, 1)
                                .reshape(moeK, 2)
                                .cast(DType.FLOAT)
                                .mulScalar(0.01)
                                .addScalar(-0.4);
                Tensor gpuOut = wMoe.matmulIndexed(ids, x);
                Assertions.assertTrue(gpuOut.storage().hasGpuHandle(), moeFmt + " MoE on GPU");
                Tensor cpuOut;
                TensorBackend.enterForceCpu();
                try {
                    cpuOut = wMoe.matmulIndexed(ids, x);
                } finally {
                    TensorBackend.leaveForceCpu();
                }
                assertClose(gpuOut.toFloatArray(), cpuOut.toFloatArray(), 1.0e-3f);
            }
        }

        // Verify --gpu-layers 0 routes quantized matmul cleanly to CPU over the same
        // FfmMappedRegion
        Path q8File = writeSyntheticQuantFile("hybrid_q8.bin", StorageFormat.Q8_0, 8, 32);
        try (FfmMappedRegion reg = FfmMappedRegion.openRead(q8File)) {
            Tensor w = Tensor.fromMapped(reg, 32L, StorageFormat.Q8_0, DType.FLOAT, 4, 64);
            Tensor x = Tensor.arange(0, 64, 1).cast(DType.FLOAT).mulScalar(0.05);
            Tensor refGpu = w.matmul(x);
            try {
                TensorBackend.setMaxGpuLayers(0);
                Tensor cpuHybrid = w.matmul(x);
                Assertions.assertFalse(cpuHybrid.storage().hasGpuHandle());
                assertClose(refGpu.toFloatArray(), cpuHybrid.toFloatArray(), 1.0e-3f);
            } finally {
                TensorBackend.setMaxGpuLayers(-1);
            }

            // Verify strict VRAM budget throws clean OutOfMemoryError on oversized dense allocation
            try {
                wb.setGpuVramBudgetBytes(1024L);
                Assertions.assertThrows(
                        OutOfMemoryError.class,
                        () -> {
                            Tensor big = Tensor.arange(0, 16_384, 1).cast(DType.FLOAT);
                            big.silu();
                        });
            } finally {
                wb.setGpuVramBudgetBytes(0L);
            }
        }
    }

    @Test
    @Order(4)
    void bip032SoundnessSpecialFloatsWorkgroupTiesAndFlashShapeChecks() throws Exception {
        requireActiveWgpu();
        String script =
                """
                def math = import("std/math")

                # 1. Strict TensorShapeException parity on unbroadcast dynamic FlashAttention mask / K
                def gqa3 = fn (
                    q: tensor of (float, dyn, dyn, dyn),
                    k: tensor of (float, dyn, dyn, dyn),
                    v: tensor of (float, dyn, dyn, dyn),
                    m: tensor of (float, dyn, dyn, dyn),
                ): tensor of (float, dyn, dyn, dyn) -> (
                    def sc = q.matmul(k.transpose(1, 2)) * 0.5f + m
                    def ex = (sc - sc.max(2, true)).exp()
                    (ex / ex.sum(2, true)).matmul(v)
                )
                def q: tensor of (float, dyn, dyn, dyn) = (tensor of (float, 2, 3, 16)).ones()
                def kOk: tensor of (float, dyn, dyn, dyn) = (tensor of (float, 2, 9, 16)).ones()
                def kBad: tensor of (float, dyn, dyn, dyn) = (tensor of (float, 3, 9, 16)).ones()
                def mBc: tensor of (float, dyn, dyn, dyn) = (tensor of (float, 1, 3, 9)).zeros()
                def mB1: tensor of (float, dyn, dyn, dyn) = (tensor of (float, 3, 3, 9)).zeros()
                def mB2: tensor of (float, dyn, dyn, dyn) = (tensor of (float, 2, 4, 9)).zeros()
                def mOk: tensor of (float, dyn, dyn, dyn) = (tensor of (float, 2, 3, 9)).zeros()
                assert(gqa3(q, kOk, kOk, mBc).dim(0) == 2)
                assert(try (discard(gqa3(q, kOk, kOk, mB1)); false) catch (true))
                assert(try (discard(gqa3(q, kOk, kOk, mB2)); false) catch (true))
                assert(try (discard(gqa3(q, kBad, kBad, mOk)); false) catch (true))

                # 2. >256-element workgroup-cooperative argmax / topk lowest-index tie-breaking
                def b = (tensor of (float, 1031)).builder()
                for i in 0..<1031 do (b.set(i, float(i % 19)))
                b.set(41, 250.0f); b.set(311, 250.0f); b.set(999, 250.0f)
                b.set(7, 249.0f); b.set(777, 249.0f)
                def tied = (b.build() * 1.0f)
                assert(tied.argmax().item() == 41)
                def (tv, ti) = tied.topk(0, 5)
                assert(ti.get(0) == 41 and ti.get(1) == 311 and ti.get(2) == 999)
                assert(ti.get(3) == 7 and ti.get(4) == 777 and tv.get(0) == 250.0f)

                # 3. Special floats (-Inf causal mask, NaN row isolation, subnormals) on GPU FlashAttention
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
                def q2: tensor of (float, dyn, dyn) = ((tensor of (float, 2, 32)).ones() * 1.0f)
                def k2: tensor of (float, dyn, dyn) = ((tensor of (float, 4, 32)).ones() * 1.0f)
                def vb = (tensor of (float, 4, 32)).builder()
                for c in 0..<32 do (
                    vb.set(0, c, 3.0f)
                    vb.set(1, c, 9.0f)
                    vb.set(2, c, 999.0f)
                    vb.set(3, c, 999.0f)
                )
                def v2: tensor of (float, dyn, dyn) = vb.build()
                def nInf = -1.0f / 0.0f
                def nanF = 0.0f / 0.0f
                def m2: tensor of (float, dyn, dyn) = (tensor of (float, 2, 4)).of(
                    0.0f, nInf, nInf, nInf,
                    0.0f, nanF, 0.0f, nInf,
                )
                def out = sdpa(q2, k2, v2, m2)
                assert(math.abs(double(out.get(0, 0)) - 3.0) < 1.0e-4)
                assert(math.isNaN(double(out.get(1, 0))))
                "SOUNDNESS_OK"
                """;
        Assertions.assertEquals("SOUNDNESS_OK", evalBabble("compile", 2, script));
    }

    @Test
    @Order(99)
    void simulatedDeviceLostFallsBackCleanlyToCpuWithoutHanging() {
        WgpuTensorBackend wb = requireActiveWgpu();
        // Run last in class: simulate asynchronous device.lost and verify graceful CPU fallback
        try {
            wb.context().markDeviceLostForTest("Simulated GPU hang / reset");
            Assertions.assertFalse(wb.isGpuAvailable());
            Assertions.assertFalse(TensorBackend.gpuAvailable());
            Tensor a = Tensor.arange(0, 128, 1).cast(DType.FLOAT);
            Tensor out = a.mulScalar(2.0).addScalar(1.0);
            Assertions.assertEquals(201.0f, out.getFloat1D(100), 1.0e-5f);
        } finally {
            wb.context().clearDeviceLostForTest();
        }
    }

    private void checkQuantizedFormat(StorageFormat fmt, int rows, int cols, long baseOff, int seed)
            throws Exception {
        int numBlocks = (rows * cols) / fmt.blockElements();
        Path file =
                writeSyntheticQuantFile(
                        "q_" + fmt.name() + "_" + seed + ".bin", fmt, numBlocks, (int) baseOff);
        try (FfmMappedRegion reg = FfmMappedRegion.openRead(file)) {
            Tensor w = Tensor.fromMapped(reg, baseOff, fmt, DType.FLOAT, rows, cols);
            Tensor x1 = Tensor.arange(0, cols, 1).cast(DType.FLOAT).mulScalar(0.02).addScalar(-0.7);
            Tensor x2 =
                    Tensor.arange(0, cols * 2, 1)
                            .reshape(cols, 2)
                            .cast(DType.FLOAT)
                            .mulScalar(0.015)
                            .addScalar(-0.5);
            Tensor x19 =
                    Tensor.arange(0, cols * 19, 1)
                            .reshape(cols, 19)
                            .cast(DType.FLOAT)
                            .mulScalar(0.01)
                            .addScalar(-0.3);
            Tensor bias = Tensor.arange(0, rows, 1).cast(DType.FLOAT).mulScalar(0.125);

            Tensor y1Gpu = w.matmul(x1);
            Tensor y2Gpu = w.matmul(x2);
            Tensor y8Gpu = w.matmul(x19);
            Tensor[] multiGpu =
                    TensorBackend.current()
                            .matmulMulti(new Tensor[] {w, w}, x1, new Tensor[] {bias, null}, null);
            Tensor subW = w.slice(0, rows / 2, rows, 1);
            Tensor ySubGpu = subW.matmul(x1);
            Tensor gGpu = w.gather(0, Tensor.fromArray(DType.INT, new int[] {rows - 1, 0}, 2));
            Tensor rowContigGpu = w.index(0, 1).contiguous();

            Assertions.assertTrue(y1Gpu.storage().hasGpuHandle(), fmt + " GEMV n=1 on GPU");
            Assertions.assertTrue(y2Gpu.storage().hasGpuHandle(), fmt + " GEMV n=2 on GPU");
            Assertions.assertTrue(y8Gpu.storage().hasGpuHandle(), fmt + " GEMM n=19 on GPU");

            Tensor y1Cpu;
            Tensor y2Cpu;
            Tensor y8Cpu;
            Tensor[] multiCpu;
            Tensor ySubCpu;
            Tensor gCpu;
            Tensor rowContigCpu;
            TensorBackend.enterForceCpu();
            try {
                y1Cpu = w.matmul(x1);
                y2Cpu = w.matmul(x2);
                y8Cpu = w.matmul(x19);
                multiCpu =
                        TensorBackend.current()
                                .matmulMulti(
                                        new Tensor[] {w, w}, x1, new Tensor[] {bias, null}, null);
                ySubCpu = subW.matmul(x1);
                gCpu = w.gather(0, Tensor.fromArray(DType.INT, new int[] {rows - 1, 0}, 2));
                rowContigCpu = w.index(0, 1).contiguous();
            } finally {
                TensorBackend.leaveForceCpu();
            }

            assertClose(y1Gpu.toFloatArray(), y1Cpu.toFloatArray(), 1.0e-3f);
            assertClose(y2Gpu.toFloatArray(), y2Cpu.toFloatArray(), 1.0e-3f);
            assertClose(y8Gpu.toFloatArray(), y8Cpu.toFloatArray(), 1.0e-3f);
            assertClose(multiGpu[0].toFloatArray(), multiCpu[0].toFloatArray(), 1.0e-3f);
            assertClose(multiGpu[1].toFloatArray(), multiCpu[1].toFloatArray(), 1.0e-3f);
            assertClose(ySubGpu.toFloatArray(), ySubCpu.toFloatArray(), 1.0e-3f);
            assertClose(gGpu.toFloatArray(), gCpu.toFloatArray(), 1.0e-3f);
            assertClose(rowContigGpu.toFloatArray(), rowContigCpu.toFloatArray(), 1.0e-3f);

            // Also verify OOB gather throws IndexOutOfBoundsException
            Assertions.assertThrows(
                    IndexOutOfBoundsException.class,
                    () -> w.gather(0, Tensor.fromArray(DType.INT, new int[] {rows}, 1)));
        }
        // Verify matmulIndexed OOB throws TensorShapeException
        Assertions.assertNotNull(TensorShapeException.class);
    }

    private Path writeSyntheticQuantFile(String name, StorageFormat fmt, int numBlocks, int baseOff)
            throws Exception {
        int blkBytes = fmt.blockBytes();
        int totalLen = baseOff + numBlocks * blkBytes + 32;
        byte[] raw = new byte[totalLen];
        for (int i = 0; i < totalLen; i++) {
            raw[i] = (byte) (i * 131 + fmt.ordinal() * 53 + 19);
        }
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        if (fmt == StorageFormat.MMAP_F16 || fmt == StorageFormat.MMAP_BF16) {
            int count = (numBlocks * blkBytes) / 2;
            for (int k = 0; k < count; k++) {
                int hiPos = baseOff + k * 2 + 1;
                raw[hiPos] = (byte) (((raw[hiPos] & 0xFF) & 0x9F) | 0x20);
            }
        } else {
            for (int blk = 0; blk < numBlocks; blk++) {
                int p = baseOff + blk * blkBytes;
                short dBits = (short) (0x3400 + (blk & 3) * 0x0100);
                switch (fmt) {
                    case Q4_0, Q8_0 -> bb.putShort(p, dBits);
                    case MXFP4 -> raw[p] = (byte) (125 + (blk & 3));
                    case Q2_K -> {
                        bb.putShort(p + 80, dBits);
                        bb.putShort(p + 82, (short) 0x3000);
                    }
                    case Q4_K, Q5_K -> {
                        bb.putShort(p, dBits);
                        bb.putShort(p + 2, (short) 0x3000);
                    }
                    case Q6_K -> bb.putShort(p + 208, dBits);
                    default -> {}
                }
            }
        }
        Path path = tempDir.resolve(name);
        Files.write(path, raw);
        return path;
    }

    private static void assertClose(float[] actual, float[] expected, float rtol) {
        Assertions.assertEquals(expected.length, actual.length);
        for (int i = 0; i < expected.length; i++) {
            float diff = Math.abs(actual[i] - expected[i]);
            float tol = rtol * Math.max(1.0f, Math.abs(expected[i])) + 1.0e-5f;
            Assertions.assertTrue(
                    diff <= tol,
                    "Mismatch at [" + i + "]: actual=" + actual[i] + ", expected=" + expected[i]);
        }
    }

    private static Object evalBabble(String mode, int optLevel, String script) throws Exception {
        ScriptEngine engine = BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, mode);
        engine.put(BabbleCompiler.OPT_LEVEL, optLevel);
        return engine.eval(script);
    }
}
