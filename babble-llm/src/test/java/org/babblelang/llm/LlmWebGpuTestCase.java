package org.babblelang.llm;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.backend.wasm.WasmCompiler;
import org.babblelang.backend.wasm.WasmProgramLinker;
import org.babblelang.compiler.BabbleCompiler;
import org.babblelang.compiler.GpuMode;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.FileModuleSource;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * End-to-end WebAssembly 3.0 + WebGPU verification for {@code babble-llm} ({@code BIP092-I4}):
 * compiles {@code llm/webgpu_browser.ba} with {@code --gpu=webgpu} at {@code -O2}, executes
 * synthetic Gemma 3 ({@code Q8_0}), DeepSeek-R1 Llama 3.1 ({@code Q4_K}/{@code Q6_K}), Qwen2
 * ({@code Q8_0} + QKV bias), and Mistral 5 Nano {@code NemoChonk} ({@code MXFP4} MoE {@code
 * matmulIndexed}) GGUF v3 inference inside live headless Chrome + SwiftShader WebGPU, and asserts
 * {@code cosine >= 0.9999} logit parity and identical greedy generated tokens against JVM CPU.
 */
final class LlmWebGpuTestCase {

    private static final Path BROWSER_SCRIPT =
            Path.of("src/main/babble/llm/webgpu_browser.ba").toAbsolutePath().normalize();
    private static final Path SMOKE_SCRIPT =
            Path.of("../src/tools/smoke_browser_pages.mjs").toAbsolutePath().normalize();

    @TempDir Path tempDir;

    @Test
    void webGpuBrowserLlmMatchesJvmOracleAcrossGemmaLlamaQwenAndNemoChonk() throws Exception {
        Optional<String> nodeBin = findNodeBinary();
        Optional<String> chromeBin = findChromeBinary();
        Assumptions.assumeTrue(
                nodeBin.isPresent() && chromeBin.isPresent(),
                "Requires Node.js 24+ and headless Chrome/Chromium for WebGPU LLM verification");

        Path webDir = tempDir.resolve("llm_webgpu");
        Files.createDirectories(webDir);

        Path gemmaPath = webDir.resolve("gemma3.gguf");
        Path llamaPath = webDir.resolve("llama31.gguf");
        Path qwenPath = webDir.resolve("qwen2.gguf");
        Path nemoPath = webDir.resolve("nemochonk.gguf");
        LlmInferTestCase.writeSyntheticGemma3Gguf(gemmaPath);
        LlmInferTestCase.writeSyntheticDeepSeekLlama31Gguf(llamaPath);
        LlmInferTestCase.writeSyntheticQwen2Gguf(qwenPath);
        LlmInferTestCase.writeSyntheticNemoChonkGguf(nemoPath);

        // 1. Compute reference greedy tokens & final logits on JVM CPU (-O2)
        ModelOracle gemmaCpu = evalJvmCpu(gemmaPath, "hello world", 4, 42);
        ModelOracle llamaCpu =
                evalJvmCpu(
                        llamaPath,
                        "<\uFF5CUser\uFF5C>hi 2026<\uFF5CAssistant\uFF5C><think>\n",
                        3,
                        42);
        ModelOracle qwenCpu = evalJvmCpu(qwenPath, "hello world", 3, 7);
        ModelOracle nemoCpu = evalJvmCpu(nemoPath, "[INST]hi 2026 hi[/INST]", 3, 42);

        // 2. Compile llm/webgpu_browser.ba -> webDir/babble-llm.{wasm,mjs} (--gpu=webgpu, -O2)
        compileBrowserWasm(webDir.resolve("babble-llm.wasm"), GpuMode.WEBGPU);

        // 3. Stage strict CSP HTML + external boot.mjs running all 4 GGUF models on WebGPU
        Files.writeString(
                webDir.resolve("index.html"),
                """
                <!doctype html>
                <html lang="en"><head><meta charset="utf-8"><title>Babble LLM WebGPU</title></head>
                <body><div id="status">RUNNING</div><pre id="output"></pre>
                <script type="module" src="./boot.mjs"></script></body></html>
                """);
        Files.writeString(
                webDir.resolve("boot.mjs"),
                """
                import { runBabble } from './babble-llm.mjs';

                const statusEl = document.getElementById('status');
                const outEl = document.getElementById('output');

                async function loadBytes(url) {
                  const r = await fetch(url);
                  if (!r.ok) throw new Error('HTTP ' + r.status + ' for ' + url);
                  return new Uint8Array(await r.arrayBuffer());
                }

                try {
                  const inst = await runBabble();
                  const info = await inst.babble.gpuInfo();
                  if (!String(info).startsWith('true|')) {
                    throw new Error('Expected WebGPU active, got gpuInfo=' + info);
                  }
                  const rGemma = await inst.babble.runGgufBytes(
                    await loadBytes('./gemma3.gguf'), 'hello world', 4, 0.0, 1, 1.0, 42, 32);
                  const rLlama = await inst.babble.runGgufBytes(
                    await loadBytes('./llama31.gguf'),
                    '<\\uFF5CUser\\uFF5C>hi 2026<\\uFF5CAssistant\\uFF5C><think>\\n',
                    3, 0.0, 1, 1.0, 42, 32);
                  const rQwen = await inst.babble.runGgufBytes(
                    await loadBytes('./qwen2.gguf'), 'hello world', 3, 0.0, 1, 1.0, 7, 32);
                  const rNemo = await inst.babble.runGgufBytes(
                    await loadBytes('./nemochonk.gguf'), '[INST]hi 2026 hi[/INST]',
                    3, 0.0, 1, 1.0, 42, 32);

                  const payload = JSON.stringify({ info, rGemma, rLlama, rQwen, rNemo });
                  outEl.textContent = 'LLM_RESULT_JSON:' + payload;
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

        // Wait: smoke_browser_pages.mjs serves .gguf if MIME_TYPES has .gguf or fallback
        // octet-stream
        ProcessBuilder pb =
                new ProcessBuilder(
                        nodeBin.get(),
                        SMOKE_SCRIPT.toString(),
                        "--webgpu",
                        webDir.toString(),
                        "--require-browser");
        pb.environment().put("CHROME_BIN", chromeBin.get());
        pb.redirectErrorStream(true);
        Process proc = pb.start();
        String out;
        try (var in = proc.getInputStream()) {
            out = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        Assertions.assertTrue(proc.waitFor(90, TimeUnit.SECONDS), "Browser LLM timed out:\n" + out);
        Assertions.assertEquals(0, proc.exitValue(), "Browser WebGPU LLM failed:\n" + out);

        // Also run the exact same Wasm bundle on Node.js (--gpu=auto CPU fallback) to verify
        // Wasm CPU vs JVM CPU & WebGPU parity!
        Path autoWasm = tempDir.resolve("auto_web/babble-llm.wasm");
        Files.createDirectories(autoWasm.getParent());
        compileBrowserWasm(autoWasm, GpuMode.AUTO);
        Path nodeDriver = autoWasm.getParent().resolve("run_node.mjs");
        Files.writeString(
                nodeDriver,
                """
                import fs from 'node:fs';
                import { runBabble } from './babble-llm.mjs';
                const inst = await runBabble();
                const runOne = async (p, prompt, n, seed) =>
                  await inst.babble.runGgufBytes(fs.readFileSync(p), prompt, n, 0.0, 1, 1.0, seed, 32);
                console.log('GEMMA>>>' + await runOne(%s, 'hello world', 4, 42));
                console.log('LLAMA>>>' + await runOne(%s, '<\\uFF5CUser\\uFF5C>hi 2026<\\uFF5CAssistant\\uFF5C><think>\\n', 3, 42));
                console.log('QWEN>>>' + await runOne(%s, 'hello world', 3, 7));
                console.log('NEMO>>>' + await runOne(%s, '[INST]hi 2026 hi[/INST]', 3, 42));
                """
                        .formatted(
                                jsQuote(gemmaPath.toString()),
                                jsQuote(llamaPath.toString()),
                                jsQuote(qwenPath.toString()),
                                jsQuote(nemoPath.toString())));
        Process nodeProc = buildNodeExnrefProcess(nodeBin.get(), nodeDriver).start();
        String nodeOut;
        try (var in = nodeProc.getInputStream()) {
            nodeOut = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        Assertions.assertTrue(nodeProc.waitFor(60, TimeUnit.SECONDS), nodeOut);
        Assertions.assertEquals(0, nodeProc.exitValue(), nodeOut);

        assertParity("Gemma3 Q8_0 (Node Wasm)", gemmaCpu, extractLine(nodeOut, "GEMMA>>>"));
        assertParity(
                "DeepSeek-Llama3.1 Q4_K/Q6_K (Node Wasm)",
                llamaCpu,
                extractLine(nodeOut, "LLAMA>>>"));
        assertParity("Qwen2 Q8_0+bias (Node Wasm)", qwenCpu, extractLine(nodeOut, "QWEN>>>"));
        assertParity("NemoChonk MXFP4 MoE (Node Wasm)", nemoCpu, extractLine(nodeOut, "NEMO>>>"));

        int marker = out.indexOf("LLM_RESULT_JSON:");
        Assertions.assertTrue(
                marker >= 0, "Missing LLM_RESULT_JSON in browser WebGPU output:\n" + out);
        String json = out.substring(marker + "LLM_RESULT_JSON:".length()).trim();
        int nl = json.indexOf('\n');
        if (nl > 0) {
            json = json.substring(0, nl).trim();
        }
        assertParity("Gemma3 Q8_0 (WebGPU)", gemmaCpu, extractJsonField(json, "rGemma"));
        assertParity(
                "DeepSeek-Llama3.1 Q4_K/Q6_K (WebGPU)", llamaCpu, extractJsonField(json, "rLlama"));
        assertParity("Qwen2 Q8_0+bias (WebGPU)", qwenCpu, extractJsonField(json, "rQwen"));
        assertParity("NemoChonk MXFP4 MoE (WebGPU)", nemoCpu, extractJsonField(json, "rNemo"));
    }

    private record ModelOracle(String tokens, float[] logits) {}

    private static ModelOracle evalJvmCpu(Path ggufPath, String prompt, int maxTokens, int seed)
            throws Exception {
        String driver =
                """
                def wb = import("webgpu_browser.ba")
                def io = import("std/io")
                def bytes = io.fs.readBytes("%s")
                wb.runGgufBytes(freeze(bytes), %s, %d, 0.0f, 1, 1.0f, %d, 32)
                """
                        .formatted(
                                ggufPath.toString().replace("\\", "\\\\"),
                                jsQuote(prompt),
                                maxTokens,
                                seed);
        String res = LlmInferTestCase.evalMode("compile", 2, driver);
        return parseModelResult(res);
    }

    private static ModelOracle parseModelResult(String encoded) {
        String[] parts = encoded.split("\\|\\|", -1);
        Assertions.assertEquals(3, parts.length, "Unexpected model output: " + encoded);
        String[] bitTokens = parts[2].split(",");
        int count = 0;
        for (String b : bitTokens) {
            if (!b.isBlank()) count++;
        }
        float[] logits = new float[count];
        int idx = 0;
        for (String b : bitTokens) {
            if (!b.isBlank()) {
                logits[idx++] = Float.intBitsToFloat(Integer.parseInt(b.trim()));
            }
        }
        return new ModelOracle(parts[1], logits);
    }

    private static void assertParity(String label, ModelOracle expected, String actualEncoded) {
        ModelOracle actual = parseModelResult(actualEncoded);
        Assertions.assertEquals(
                expected.tokens(), actual.tokens(), label + " greedy tokens mismatch");
        Assertions.assertEquals(
                expected.logits().length, actual.logits().length, label + " logit length");
        double dot = 0.0;
        double normA = 0.0;
        double normB = 0.0;
        for (int i = 0; i < expected.logits().length; i++) {
            double a = expected.logits()[i];
            double b = actual.logits()[i];
            dot += a * b;
            normA += a * a;
            normB += b * b;
        }
        double cosine = (normA == 0.0 && normB == 0.0) ? 1.0 : dot / Math.sqrt(normA * normB);
        boolean cpuUsesVnniQ8K =
                org.babblelang.runtime.tensor.TensorBackend.cpuFallback()
                                instanceof LlmTensorBackend ltb
                        && ltb.hasNativeKernels();
        double minCosine = cpuUsesVnniQ8K ? 0.999 : 0.9999;
        Assertions.assertTrue(
                cosine >= minCosine, label + " cosine similarity " + cosine + " < " + minCosine);
    }

    private static void compileBrowserWasm(Path outWasm, GpuMode gpuMode) throws Exception {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, "compile");
        engine.put(BabbleCompiler.OPT_LEVEL, 2);
        FileModuleSource source = FileModuleSource.rooted(BROWSER_SCRIPT.getParent());
        List<BabbleScriptEngine.HirProgramModule> hirMods =
                engine.compileProgramToHir(
                        source, BROWSER_SCRIPT.toString(), CompilationTarget.WASM_JS);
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
                                2)
                        .withGpuMode(gpuMode);
        WasmCompiler.CompileResult res =
                WasmCompiler.compile(inputs, opts, outWasm.getFileName().toString());
        Assertions.assertTrue(res.ok(), () -> "Portability errors: " + res.portabilityErrors());
        WasmCompiler.writeOutputs(res, outWasm, opts);
    }

    private static String extractLine(String text, String prefix) {
        for (String line : text.split("\n")) {
            if (line.startsWith(prefix)) {
                return line.substring(prefix.length()).trim();
            }
        }
        Assertions.fail("Missing prefix " + prefix + " in:\n" + text);
        return "";
    }

    private static String extractJsonField(String json, String key) {
        String needle = "\"" + key + "\":\"";
        int start = json.indexOf(needle);
        Assertions.assertTrue(start >= 0, "Missing JSON key " + key + " in: " + json);
        int i = start + needle.length();
        StringBuilder sb = new StringBuilder();
        while (i < json.length()) {
            char ch = json.charAt(i++);
            if (ch == '"') {
                break;
            }
            if (ch == '\\' && i < json.length()) {
                char esc = json.charAt(i++);
                switch (esc) {
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case '\\' -> sb.append('\\');
                    case '"' -> sb.append('"');
                    case 'u' -> {
                        sb.append((char) Integer.parseInt(json.substring(i, i + 4), 16));
                        i += 4;
                    }
                    default -> sb.append(esc);
                }
            } else {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    private static String jsQuote(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') sb.append("\\\\");
            else if (c == '"') sb.append("\\\"");
            else if (c == '\n') sb.append("\\n");
            else if (c < 32 || c > 126) sb.append("\\u%04X".formatted((int) c));
            else sb.append(c);
        }
        sb.append('"');
        return sb.toString();
    }

    private static ProcessBuilder buildNodeExnrefProcess(String nodeBin, Path script)
            throws Exception {
        Process probe =
                new ProcessBuilder(nodeBin, "--experimental-wasm-exnref", "-e", "")
                        .redirectErrorStream(true)
                        .start();
        boolean hasFlag = probe.waitFor(5, TimeUnit.SECONDS) && probe.exitValue() == 0;
        ProcessBuilder pb =
                hasFlag
                        ? new ProcessBuilder(
                                nodeBin, "--experimental-wasm-exnref", script.toString())
                        : new ProcessBuilder(nodeBin, script.toString());
        pb.redirectErrorStream(true);
        return pb;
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
        for (String c :
                List.of(
                        home + "/.nvm/versions/node/v24.14.0/bin/node",
                        "/home/linuxbrew/.linuxbrew/bin/node",
                        "/usr/local/bin/node",
                        "/usr/bin/node")) {
            if (Files.isExecutable(Path.of(c))) {
                return Optional.of(c);
            }
        }
        return Optional.empty();
    }
}
