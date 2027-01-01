package org.babblelang.llm;

import java.nio.file.Path;
import org.babblelang.runtime.tensor.TensorBackend;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * End-to-end JVM {@code babble-gpu-wgpu} verification for {@code babble-llm} ({@code BIP092-I5}):
 * runs Gemma 4 ({@code Q8_0}), DeepSeek-R1 Llama 3.1 ({@code Q4_K}/{@code Q6_K}), Qwen2 ({@code
 * Q8_0} + QKV bias), and Mistral 5 Nano {@code NemoChonk} ({@code MXFP4} MoE {@code matmulIndexed})
 * with {@code --gpu-layers 0} (forced CPU), {@code --gpu-layers 1} (hybrid GPU + CPU), and {@code
 * --gpu-layers -1} (full GPU), asserting {@code cosine >= 0.9999} logit parity and identical greedy
 * generated tokens.
 */
final class LlmWgpuTestCase {

    @TempDir Path tempDir;

    @Test
    void fullGpuAndHybridGpuLayersMatchCpuOracleAcrossAllArchitectures() throws Exception {
        Assumptions.assumeTrue(
                TensorBackend.current().isGpuBackend(),
                "Activate -Pgpu to run LlmWgpuTestCase with babble-gpu-wgpu on classpath");
        Assertions.assertTrue(
                TensorBackend.gpuAvailable(),
                "Expected active native WebGPU adapter when -Pgpu is enabled (device="
                        + TensorBackend.current().gpuDeviceName()
                        + ")");

        Path gemmaPath = tempDir.resolve("gemma3.gguf");
        Path gemma4MoePath = tempDir.resolve("gemma4-moe.gguf");
        Path gemma4PerLayerPath = tempDir.resolve("gemma4-per-layer.gguf");
        Path llamaPath = tempDir.resolve("llama31.gguf");
        Path qwenPath = tempDir.resolve("qwen2.gguf");
        Path nemoPath = tempDir.resolve("nemochonk.gguf");
        LlmInferTestCase.writeSyntheticGemma3Gguf(gemmaPath);
        SyntheticGemma4.writeMoe(gemma4MoePath, false);
        SyntheticGemma4.writePerLayer(gemma4PerLayerPath, false);
        LlmInferTestCase.writeSyntheticDeepSeekLlama31Gguf(llamaPath);
        LlmInferTestCase.writeSyntheticQwen2Gguf(qwenPath);
        LlmInferTestCase.writeSyntheticNemoChonkGguf(nemoPath);

        verifyModel("Gemma3 Q8_0", gemmaPath, "hello world", 4, 42);
        // The prompt is longer than the sliding window.
        verifyModel("Gemma4 MoE Q4_0/Q8_0", gemma4MoePath, "hello world, hello", 4, 42);
        verifyModel("Gemma4 per-layer Q4_0/Q8_0", gemma4PerLayerPath, "hello world, hello", 4, 42);
        verifyModel(
                "DeepSeek-Llama3.1 Q4_K/Q6_K",
                llamaPath,
                "<\uFF5CUser\uFF5C>hi 2026<\uFF5CAssistant\uFF5C><think>\n",
                3,
                42);
        verifyModel("Qwen2 Q8_0+bias", qwenPath, "hello world", 3, 7);
        verifyModel("NemoChonk MXFP4 MoE", nemoPath, "[INST]hi 2026 hi[/INST]", 3, 42);
    }

    private static void verifyModel(
            String label, Path ggufPath, String prompt, int maxTokens, int seed) throws Exception {
        RunResult cpu = evalRunInference(ggufPath, prompt, maxTokens, seed, 0);
        RunResult hybrid = evalRunInference(ggufPath, prompt, maxTokens, seed, 1);
        RunResult fullGpu = evalRunInference(ggufPath, prompt, maxTokens, seed, -1);

        assertParity(label + " (full --gpu-layers=-1)", cpu, fullGpu);
        assertParity(label + " (hybrid --gpu-layers=1)", cpu, hybrid);
    }

    private record RunResult(String tokens, float[] logits) {}

    private static RunResult evalRunInference(
            Path ggufPath, String prompt, int maxTokens, int seed, int gpuLayers) throws Exception {
        String driver =
                """
                def app = import("main.ba")
                def gpu = import("std/gpu")
                def res = app.runInference("%s", %s, %d, 0.0f, 1, 1.0f, %d, 32, %d)
                gpu.sync()
                var tokStr = ""
                for t in res.generatedTokens do (tokStr = tokStr + string(t) + ",")
                var bitStr = ""
                for lg in res.lastLogits do (
                    bitStr = bitStr + string(java.lang.Float.floatToRawIntBits(lg)) + ","
                )
                tokStr + "||" + bitStr
                """
                        .formatted(
                                ggufPath.toString().replace("\\", "\\\\"),
                                quoteBabble(prompt),
                                maxTokens,
                                seed,
                                gpuLayers);
        String out = LlmInferTestCase.evalMode("compile", 2, driver);
        String[] parts = out.split("\\|\\|", -1);
        Assertions.assertEquals(2, parts.length, "Unexpected output: " + out);
        String[] bits = parts[1].split(",");
        int n = 0;
        for (String b : bits) {
            if (!b.isBlank()) n++;
        }
        float[] logits = new float[n];
        int idx = 0;
        for (String b : bits) {
            if (!b.isBlank()) {
                logits[idx++] = Float.intBitsToFloat(Integer.parseInt(b.trim()));
            }
        }
        return new RunResult(parts[0], logits);
    }

    private static void assertParity(String label, RunResult expected, RunResult actual) {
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
                TensorBackend.cpuFallback() instanceof LlmTensorBackend ltb
                        && ltb.hasNativeKernels();
        double minCosine = cpuUsesVnniQ8K ? 0.999 : 0.9999;
        Assertions.assertTrue(
                cosine >= minCosine,
                label
                        + " cosine similarity "
                        + cosine
                        + " < "
                        + minCosine
                        + " (expected[0..3]="
                        + java.util.Arrays.toString(java.util.Arrays.copyOf(expected.logits(), 4))
                        + ", actual[0..3]="
                        + java.util.Arrays.toString(java.util.Arrays.copyOf(actual.logits(), 4))
                        + ")");
        Assertions.assertEquals(
                expected.tokens(),
                actual.tokens(),
                label + " greedy tokens mismatch (cosine=" + cosine + ")");
    }

    private static String quoteBabble(String s) {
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
}
