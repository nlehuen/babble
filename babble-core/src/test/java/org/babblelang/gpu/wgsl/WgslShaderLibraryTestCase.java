package org.babblelang.gpu.wgsl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirExpr.FusedTensorStep;
import org.babblelang.ir.hir.HirExpr.TensorFusedKernel;
import org.babblelang.ir.hir.HirVar;
import org.junit.jupiter.api.Test;

/**
 * Unit and real-WebGPU Dawn/Tint compilation validation tests for {@code org.babblelang.gpu.wgsl}
 * ({@code BIP092-I1}).
 */
public class WgslShaderLibraryTestCase {

    @Test
    public void allBuiltinCoreAndNormShadersPassStaticValidation() {
        WgslShaderRegistry registry = new WgslShaderRegistry();
        for (WgslKernelId id : WgslKernelId.values()) {
            WgslCompiledShader s = registry.requireBuiltin(id);
            assertNotNull(s);
            assertEquals(id.id(), s.kernelId());
            assertSame(id, WgslKernelId.fromId(id.id()));
            assertSame(s, registry.requireBuiltin(id));
            WgslValidator.validate(s);
        }
        assertEquals(WgslKernelId.values().length, registry.size());
    }

    @Test
    public void quantizedShadersUseOverflowSafeBlockIndexingAnd1dSubgroupWorkgroups() {
        WgslShaderRegistry registry = new WgslShaderRegistry();
        for (WgslKernelId id :
                List.of(
                        WgslKernelId.QUANT_GATHER_F32,
                        WgslKernelId.QUANT_GEMV_F32,
                        WgslKernelId.QUANT_GEMV_SUBGROUP_F32,
                        WgslKernelId.QUANT_GEMM_F32,
                        WgslKernelId.QUANT_MATMUL_INDEXED_F32,
                        WgslKernelId.QUANT_MATMUL_INDEXED_SUBGROUP_F32)) {
            String src = registry.requireBuiltin(id).wgslSource();
            assertTrue(
                    src.contains("dequant_row_elem"),
                    id + " must route row-indexed fallbacks through dequant_row_elem");
            assertFalse(
                    src.contains("* params.k"),
                    id + " must not multiply row index by params.k in u32 before block shift");
            assertFalse(
                    src.contains("* params.cols"),
                    id + " must not multiply row index by params.cols in u32 before block shift");
        }
        for (WgslKernelId id : WgslKernelId.values()) {
            if (id.requiresSubgroups()) {
                WgslCompiledShader s = registry.requireBuiltin(id);
                assertEquals(
                        1,
                        s.workgroupSizeY(),
                        id + " must use 1D workgroup_size for Naga subgroup_invocation_id support");
                assertEquals(1, s.workgroupSizeZ(), id + " must use 1D workgroup_size");
            }
        }
    }

    @Test
    public void fusedKernelGenCoversAllOpsMultiUseDagsAndFbipReuse() {
        String[] unaryOps = {
            "NEG", "ABS", "EXP", "LOG", "SQRT", "RSQRT", "SIN", "COS", "TANH", "SIGMOID", "SILU",
            "GELU"
        };
        for (String uop : unaryOps) {
            WgslCompiledShader s =
                    WgslFusedKernelGen.compile(
                            WgslKernelId.FIRST_FUSED_KERNEL_ID,
                            false,
                            new boolean[] {false},
                            new String[] {uop},
                            new int[] {0},
                            new int[] {-1},
                            new int[] {-1},
                            new boolean[] {true});
            WgslValidator.validate(s);
            assertEquals(2, s.storageBufferCount());
            assertFalse(s.inPlaceOutput0());
        }

        String[] binaryOps = {"ADD", "SUB", "MUL", "DIV", "MAX", "MIN", "POW"};
        for (String bop : binaryOps) {
            WgslCompiledShader s =
                    WgslFusedKernelGen.compile(
                            WgslKernelId.FIRST_FUSED_KERNEL_ID + 1,
                            true,
                            new boolean[] {false, false},
                            new String[] {bop},
                            new int[] {0},
                            new int[] {1},
                            new int[] {-1},
                            new boolean[] {false});
            WgslValidator.validate(s);
            assertEquals(2, s.storageBufferCount());
            assertTrue(s.inPlaceOutput0());
        }

        // NemoChonk clamped squared-ReLU multi-use DAG (BIP092 §4.2):
        // def c = (x / 16.0f).tanh() * 16.0f; def r = c.clamp(0.0f, 16.0f); r * r
        HirVar xVar = new HirVar(1, "x", null, 0, PrimitiveKind.NONE, false, true, false, true);
        HirExpr xIn = new HirExpr.VarRead(xVar, meta(PrimitiveKind.NONE));
        HirExpr s16 = new HirExpr.Const(16.0f, meta(PrimitiveKind.FLOAT));
        HirExpr s0 = new HirExpr.Const(0.0f, meta(PrimitiveKind.FLOAT));
        List<FusedTensorStep> steps =
                List.of(
                        new FusedTensorStep("DIV", 0, 1, false), // t0 = x / 16
                        new FusedTensorStep("TANH", 3, -1, true), // t1 = tanh(t0)
                        new FusedTensorStep("MUL", 4, 1, false), // t2 = t1 * 16
                        new FusedTensorStep("CLAMP", 5, 2, 1, false), // t3 = clamp(t2, 0, 16)
                        new FusedTensorStep("MUL", 6, 6, false) // t4 = t3 * t3 (multi-use!)
                        );
        TensorFusedKernel fkReuse =
                new TensorFusedKernel(
                        "float", steps, List.of(xIn, s16, s0), true, meta(PrimitiveKind.NONE));
        assertTrue(WgslFusedKernelGen.isSupported(fkReuse));

        WgslShaderRegistry reg = new WgslShaderRegistry();
        WgslCompiledShader s1 = reg.registerFused(fkReuse);
        WgslCompiledShader s2 = reg.registerFused(fkReuse);
        assertSame(s1, s2, "Identical fused DAGs must deduplicate in WgslShaderRegistry");
        assertEquals(WgslKernelId.FIRST_FUSED_KERNEL_ID, s1.kernelId());
        assertEquals(1, s1.storageBufferCount());
        assertTrue(s1.inPlaceOutput0());
        assertTrue(s1.wgslSource().contains("babble_clamp(t2, params.s1, params.s0)"));
        assertTrue(s1.wgslSource().contains("let t4 = (t3 * t3);"));
        assertTrue(s1.wgslSource().contains("buf0[params.off0 + i] = t4;"));
        WgslValidator.validate(s1);

        TensorFusedKernel fkAlloc = fkReuse.withReuse(false);
        WgslCompiledShader s3 = reg.registerFused(fkAlloc);
        assertEquals(WgslKernelId.FIRST_FUSED_KERNEL_ID + 1, s3.kernelId());
        assertEquals(2, s3.storageBufferCount());
        assertFalse(s3.inPlaceOutput0());
        WgslValidator.validate(s3);
    }

    @Test
    public void validatorRejectsMalformedUniformsBindingsAndDelimiters() {
        // 1. Non-16-byte-stride array<u32, 4> inside uniform struct
        WgslCompiledShader badUniform =
                new WgslCompiledShader(
                        99,
                        "bad_uniform",
                        "main",
                        """
                        struct Params {
                            arr: array<u32, 4>,
                        }
                        @group(0) @binding(0) var<uniform> params: Params;
                        @group(0) @binding(1) var<storage, read_write> out_buf: array<f32>;
                        @compute @workgroup_size(256)
                        fn main(@builtin(global_invocation_id) gid: vec3<u32>) {
                            out_buf[gid.x] = 0.0;
                        }
                        """,
                        16,
                        1,
                        256,
                        1,
                        1,
                        false,
                        false,
                        false);
        IllegalArgumentException ex1 =
                assertThrows(
                        IllegalArgumentException.class, () -> WgslValidator.validate(badUniform));
        assertTrue(ex1.getMessage().contains("non-16B-aligned array"));

        // 2. f16 storage without 'enable f16;'
        WgslCompiledShader badF16 =
                new WgslCompiledShader(
                        100,
                        "bad_f16",
                        "main",
                        """
                        struct Params {
                            a: u32, b: u32, c: u32, d: u32,
                        }
                        @group(0) @binding(0) var<uniform> params: Params;
                        @group(0) @binding(1) var<storage, read_write> out_buf: array<f16>;
                        @compute @workgroup_size(64)
                        fn main(@builtin(global_invocation_id) gid: vec3<u32>) {}
                        """,
                        16,
                        1,
                        64,
                        1,
                        1,
                        false,
                        false,
                        false);
        assertThrows(IllegalArgumentException.class, () -> WgslValidator.validate(badF16));

        // 3. Oversized var<workgroup> (> 16 KiB)
        WgslCompiledShader badWg =
                new WgslCompiledShader(
                        101,
                        "bad_wg",
                        "main",
                        """
                        struct Params {
                            a: u32, b: u32, c: u32, d: u32,
                        }
                        @group(0) @binding(0) var<uniform> params: Params;
                        @group(0) @binding(1) var<storage, read_write> out_buf: array<f32>;
                        var<workgroup> big: array<f32, 5000>;
                        @compute @workgroup_size(256)
                        fn main(@builtin(local_invocation_index) tid: u32) {
                            big[tid] = 1.0;
                        }
                        """,
                        16,
                        1,
                        256,
                        1,
                        1,
                        false,
                        false,
                        false);
        IllegalArgumentException ex3 =
                assertThrows(IllegalArgumentException.class, () -> WgslValidator.validate(badWg));
        assertTrue(ex3.getMessage().contains("16 KiB"));
    }

    @Test
    public void allShadersCompileInHeadlessChromeTintWhenBrowserAvailable() throws Exception {
        Path chrome = findChromiumBinary();
        Path node = findNodeBinary();
        if (chrome == null || node == null) {
            return;
        }
        List<WgslCompiledShader> all = new ArrayList<>();
        for (WgslKernelId id : WgslKernelId.values()) {
            all.add(WgslCoreShaders.build(id));
        }
        // Add fused shaders exercising unary, binary, clamp, multi-use DAG, and FBIP in-place
        all.add(
                WgslFusedKernelGen.compile(
                        1024,
                        true,
                        new boolean[] {false, true, true},
                        new String[] {
                            "DIV", "TANH", "MUL", "CLAMP", "MUL", "SILU", "GELU", "SIGMOID", "RSQRT"
                        },
                        new int[] {0, 3, 4, 5, 6, 7, 8, 9, 10},
                        new int[] {1, -1, 1, 2, 6, -1, -1, -1, -1},
                        new int[] {-1, -1, -1, 1, -1, -1, -1, -1, -1},
                        new boolean[] {false, true, false, false, false, true, true, true, true}));
        all.add(
                WgslFusedKernelGen.compile(
                        1025,
                        false,
                        new boolean[] {false, false},
                        new String[] {"ADD", "SUB", "MUL", "MAX", "MIN", "POW"},
                        new int[] {0, 2, 3, 4, 5, 6},
                        new int[] {1, 1, 0, 1, 0, 1},
                        new int[] {-1, -1, -1, -1, -1, -1},
                        new boolean[] {false, false, false, false, false, false}));

        StringBuilder shadersJson = new StringBuilder("[");
        for (int i = 0; i < all.size(); i++) {
            if (i > 0) {
                shadersJson.append(',');
            }
            WgslCompiledShader s = all.get(i);
            shadersJson
                    .append("{\"key\":")
                    .append(jsonQuote(s.cacheKey()))
                    .append(",\"f16\":")
                    .append(s.requiresShaderF16())
                    .append(",\"subgroups\":")
                    .append(s.requiresSubgroups())
                    .append(",\"wgsl\":")
                    .append(jsonQuote(s.wgslSource()))
                    .append('}');
        }
        shadersJson.append(']');

        Path tmpDir = Files.createTempDirectory("babble-wgsl-tint-");
        try {
            Path jsonPath = tmpDir.resolve("shaders.json");
            Files.writeString(jsonPath, shadersJson.toString(), StandardCharsets.UTF_8);
            Path scriptPath = tmpDir.resolve("validate_tint.mjs");
            Files.writeString(
                    scriptPath,
                    """
                    import fs from 'node:fs';
                    import http from 'node:http';
                    import path from 'node:path';
                    import { spawn } from 'node:child_process';

                    const jsonFile = process.argv[2];
                    const chromeBin = process.argv[3];
                    const workDir = path.dirname(jsonFile);

                    const html = `<!doctype html><script type="module">
                      const shaders = await (await fetch('/shaders.json')).json();
                      const out = { ok: true, tested: 0, skippedExt: 0, errors: [] };
                      try {
                        let adapter = await navigator.gpu?.requestAdapter({ powerPreference: 'high-performance' });
                        if (!adapter) adapter = await navigator.gpu?.requestAdapter();
                        if (!adapter) adapter = await navigator.gpu?.requestAdapter({ forceFallbackAdapter: true });
                        if (!adapter) {
                          out.ok = false;
                          out.errors.push('requestAdapter returned null');
                        } else {
                          const reqFeatures = [];
                          if (adapter.features.has('shader-f16')) reqFeatures.push('shader-f16');
                          if (adapter.features.has('subgroups')) reqFeatures.push('subgroups');
                          const maxStorage = Math.min(adapter.limits.maxStorageBuffersPerShaderStage, 16);
                          const device = await adapter.requestDevice({
                            requiredFeatures: reqFeatures,
                            requiredLimits: { maxStorageBuffersPerShaderStage: maxStorage }
                          });
                          await Promise.all(shaders.map(async (s) => {
                            if (s.f16 && !device.features.has('shader-f16')) {
                              out.skippedExt++;
                              return;
                            }
                            if (s.subgroups && !device.features.has('subgroups')) {
                              out.skippedExt++;
                              return;
                            }
                            const mod = device.createShaderModule({ label: s.key, code: s.wgsl });
                            const info = await mod.getCompilationInfo();
                            const errs = info.messages.filter((m) => m.type === 'error');
                            if (errs.length > 0) {
                              out.ok = false;
                              out.errors.push(s.key + ': ' + errs.map((e) => e.lineNum + ':' + e.linePos + ' ' + e.message).join('; '));
                              return;
                            }
                            try {
                              await device.createComputePipelineAsync({
                                label: s.key,
                                layout: 'auto',
                                compute: { module: mod, entryPoint: 'main' }
                              });
                              out.tested++;
                            } catch (e) {
                              out.ok = false;
                              out.errors.push(s.key + ' pipeline: ' + String(e?.message ?? e));
                            }
                          }));
                        }
                      } catch (e) {
                        out.ok = false;
                        out.fatal = true;
                        out.errors.push('fatal: ' + String(e?.message ?? e));
                      }
                      await fetch('/report', { method: 'POST', body: JSON.stringify(out) });
                    </script>`;

                    let resolveReport = null;
                    const server = http.createServer((req, res) => {
                      if (req.url === '/shaders.json') {
                        res.writeHead(200, { 'Content-Type': 'application/json' });
                        res.end(fs.readFileSync(jsonFile));
                        return;
                      }
                      if (req.url === '/report') {
                        let body = '';
                        req.on('data', (c) => { body += c; });
                        req.on('end', () => {
                          res.end('ok');
                          if (resolveReport) resolveReport(JSON.parse(body));
                        });
                        return;
                      }
                      res.writeHead(200, { 'Content-Type': 'text/html' });
                      res.end(html);
                    });
                    await new Promise((r) => server.listen(0, '127.0.0.1', r));
                    const port = server.address().port;

                    async function runAttempt(attempt) {
                      const profileDir = path.join(workDir, 'chrome-profile-' + attempt);
                      fs.mkdirSync(profileDir, { recursive: true });
                      const reportPromise = new Promise((r) => { resolveReport = r; });
                      let stderr = '';
                      const proc = spawn(chromeBin, [
                        '--headless=new', '--no-sandbox', '--disable-setuid-sandbox',
                        '--disable-dev-shm-usage', '--no-first-run', '--no-default-browser-check',
                        '--disable-background-networking', '--disable-extensions', '--mute-audio',
                        '--use-angle=vulkan', '--use-vulkan=swiftshader', '--enable-unsafe-webgpu',
                        '--enable-unsafe-swiftshader', '--use-webgpu-adapter=swiftshader',
                        '--disable-vulkan-surface', '--user-data-dir=' + profileDir,
                        `http://127.0.0.1:${port}/`
                      ], { stdio: ['ignore', 'ignore', 'pipe'] });
                      proc.stderr.on('data', (d) => { if (stderr.length < 4096) stderr += d.toString(); });
                      let timer;
                      try {
                        return await Promise.race([
                          reportPromise,
                          new Promise((_, rej) => {
                            timer = setTimeout(() => rej(new Error('Chrome Tint validation timed out: ' + stderr)), 60000);
                          })
                        ]);
                      } finally {
                        clearTimeout(timer);
                        try { proc.kill('SIGKILL'); } catch {}
                      }
                    }

                    try {
                      let res;
                      try {
                        res = await runAttempt(1);
                        // The GPU process died before judging every shader: a browser failure.
                        if (res.fatal) res = await runAttempt(2);
                      } catch (e1) {
                        res = await runAttempt(2);
                      }
                      console.log(JSON.stringify(res));
                      process.exitCode = res.ok && res.tested > 0 ? 0 : 1;
                    } finally {
                      server.closeAllConnections?.();
                      server.close();
                    }
                    """,
                    StandardCharsets.UTF_8);

            Process p =
                    new ProcessBuilder(
                                    node.toString(),
                                    scriptPath.toString(),
                                    jsonPath.toString(),
                                    chrome.toString())
                            .redirectErrorStream(true)
                            .start();
            boolean finished = p.waitFor(130, TimeUnit.SECONDS);
            if (!finished) {
                p.destroyForcibly();
                throw new AssertionError("Chrome Tint WGSL validation process timed out");
            }
            String out =
                    new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            assertEquals(0, p.exitValue(), "Chrome Tint WGSL compilation failed: " + out);
            assertTrue(
                    out.contains("\"ok\":true"),
                    "Expected ok:true from Chrome Tint WGSL validation, got: " + out);
        } finally {
            try (var s = Files.walk(tmpDir)) {
                s.sorted((a, b) -> b.compareTo(a))
                        .forEach(f -> {
                            try {
                                Files.deleteIfExists(f);
                            } catch (Exception ignored) {
                                // Best-effort temp cleanup.
                            }
                        });
            }
        }
    }

    private static ExprMeta meta(PrimitiveKind kind) {
        return new ExprMeta(1, kind, -1, null, null, kind != PrimitiveKind.NONE, false);
    }

    private static String jsonQuote(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 16);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
        return sb.toString();
    }

    private static Path findChromiumBinary() {
        String env = System.getenv("CHROME_BIN");
        if (env != null && !env.isBlank() && Files.isExecutable(Path.of(env))) {
            return Path.of(env);
        }
        Path home = Path.of(System.getProperty("user.home", ""));
        Path pwRoot = home.resolve(".cache/ms-playwright");
        if (Files.isDirectory(pwRoot)) {
            try (var dirs = Files.list(pwRoot)) {
                for (Path d : dirs.sorted().toList()) {
                    Path c = d.resolve("chrome-linux64/chrome");
                    if (Files.isExecutable(c)) {
                        return c;
                    }
                }
            } catch (Exception ignored) {
                // Fall through to system binary paths.
            }
        }
        for (String p :
                List.of(
                        "/usr/bin/google-chrome",
                        "/usr/bin/google-chrome-stable",
                        "/usr/bin/chromium",
                        "/usr/bin/chromium-browser")) {
            if (Files.isExecutable(Path.of(p))) {
                return Path.of(p);
            }
        }
        return null;
    }

    private static Path findNodeBinary() {
        Path home = Path.of(System.getProperty("user.home", ""));
        Path nvmRoot = home.resolve(".nvm/versions/node");
        if (Files.isDirectory(nvmRoot)) {
            try (var dirs = Files.list(nvmRoot)) {
                List<Path> list = dirs.sorted().toList();
                for (int i = list.size() - 1; i >= 0; i--) {
                    Path n = list.get(i).resolve("bin/node");
                    if (Files.isExecutable(n)) {
                        return n;
                    }
                }
            } catch (Exception ignored) {
                // Fall through to system binary paths.
            }
        }
        for (String p :
                List.of(
                        "/usr/local/bin/node",
                        "/usr/bin/node",
                        "/home/linuxbrew/.linuxbrew/bin/node")) {
            if (Files.isExecutable(Path.of(p))) {
                return Path.of(p);
            }
        }
        return null;
    }
}
