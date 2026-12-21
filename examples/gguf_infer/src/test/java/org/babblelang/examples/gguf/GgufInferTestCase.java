package org.babblelang.examples.gguf;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.script.CompiledScript;
import javax.script.ScriptContext;
import javax.script.ScriptEngine;
import javax.script.SimpleBindings;
import org.babblelang.compiler.BabbleCompiler;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * End-to-end GGUF v3 inference test suite ({@code BIP033-P6}): synthesizes a compact Gemma 4
 * architecture GGUF v3 file (metadata KV table, SentencePiece vocabulary, F32 + Q8_0 weights,
 * alternating sliding-window local and global GQA layers), runs full mmap-backed autoregressive
 * inference across {@code interpret}, {@code -O0}, {@code -O1}, and {@code -O2}, and asserts
 * bit-identical generated tokens and logits across every execution mode.
 */
final class GgufInferTestCase {
    private static final Path MAIN_SCRIPT =
            Path.of("src/main/babble/gguf_infer/main.ba").toAbsolutePath().normalize();

    @TempDir Path tempDir;

    @Test
    void syntheticGemma4GgufBitIdenticalAcrossAllModes() throws Exception {
        Path ggufPath = tempDir.resolve("tiny-gemma4.gguf");
        writeSyntheticGemma4Gguf(ggufPath);

        String driver =
                """
                def app = import("main.ba")
                def res = app.runInference("%s", "hello world", 4, 0.0f, 1, 1.0f, 42)
                def staticCheck = app.verifyStaticGqaAndSgd()
                var out = res.text + "|"
                for t in res.generatedTokens do (
                    out = out + string(t) + ","
                )
                out = out + "|" + string(staticCheck) + "|"
                for lg in res.lastLogits do (
                    out = out + string(java.lang.Float.floatToRawIntBits(lg)) + ","
                )
                out
                """
                        .formatted(ggufPath.toString().replace("\\", "\\\\"));

        String interp = evalMode("interpret", 0, driver);
        String o0 = evalMode("compile", 0, driver);
        String o1 = evalMode("compile", 1, driver);
        String o2 = evalMode("compile", 2, driver);

        Assertions.assertNotNull(interp);
        Assertions.assertTrue(interp.contains("|122.0|"), "Expected static GQA+SGD=122.0: " + interp);
        Assertions.assertEquals(interp, o0, "Bit-identical logits/tokens: interpret vs -O0");
        Assertions.assertEquals(interp, o1, "Bit-identical logits/tokens: interpret vs -O1");
        Assertions.assertEquals(interp, o2, "Bit-identical logits/tokens: interpret vs -O2");
    }

    private static String evalMode(String mode, int optLevel, String script) throws Exception {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, mode);
        engine.put(BabbleCompiler.OPT_LEVEL, optLevel);
        engine.getContext()
                .setAttribute(
                        ScriptEngine.FILENAME,
                        MAIN_SCRIPT.toString(),
                        ScriptContext.ENGINE_SCOPE);
        CompiledScript compiled = engine.compile(script);
        Object res = compiled.eval(new SimpleBindings());
        return String.valueOf(res);
    }

    // ---- Synthetic GGUF v3 binary writer ----

    private record TensorSpec(String name, long[] ggufDims, int ggmlType, byte[] data) {}

    private static void writeSyntheticGemma4Gguf(Path path) throws IOException {
        int vocab = 8;
        int dModel = 32; // multiple of 32 for Q8_0 quantized weight blocks!
        int ffnDim = 32;
        int nHeads = 4;
        int nKvHeads = 2;
        int headDim = 8; // 4 * 8 = 32
        int nLayers = 2; // layer 0 local sliding window, layer 1 global

        List<String> tokens =
                List.of("<pad>", "<eos>", "<bos>", "\u2581hello", "\u2581world", "\u2581babble", "\u2581tensors", "!");

        List<TensorSpec> tensors = new ArrayList<>();
        // Row-major [vocab, dModel] -> GGUF inner-first [dModel, vocab]
        tensors.add(f32Tensor("token_embd.weight", new long[] {dModel, vocab}, 11));
        tensors.add(f32Tensor("output_norm.weight", new long[] {dModel}, 17));
        for (int l = 0; l < nLayers; l++) {
            String p = "blk." + l + ".";
            tensors.add(f32Tensor(p + "attn_norm.weight", new long[] {dModel}, 20 + l));
            tensors.add(f32Tensor(p + "post_attention_norm.weight", new long[] {dModel}, 30 + l));
            // Mix Q8_0 quantized weights and F32 weights to exercise fused Q8_0 dequantizing GEMV!
            tensors.add(q80Tensor(p + "attn_q.weight", new long[] {dModel, nHeads * headDim}, 40 + l));
            tensors.add(q80Tensor(p + "attn_k.weight", new long[] {dModel, nKvHeads * headDim}, 50 + l));
            tensors.add(q80Tensor(p + "attn_v.weight", new long[] {dModel, nKvHeads * headDim}, 60 + l));
            tensors.add(q80Tensor(p + "attn_output.weight", new long[] {nHeads * headDim, dModel}, 70 + l));
            tensors.add(f32Tensor(p + "ffn_norm.weight", new long[] {dModel}, 80 + l));
            tensors.add(f32Tensor(p + "post_ffw_norm.weight", new long[] {dModel}, 90 + l));
            tensors.add(q80Tensor(p + "ffn_gate.weight", new long[] {dModel, ffnDim}, 100 + l));
            tensors.add(q80Tensor(p + "ffn_up.weight", new long[] {dModel, ffnDim}, 110 + l));
            tensors.add(q80Tensor(p + "ffn_down.weight", new long[] {ffnDim, dModel}, 120 + l));
        }

        Map<String, Object> kv = new LinkedHashMap<>();
        kv.put("general.architecture", "gemma4");
        kv.put("general.alignment", 32);
        kv.put("gemma4.embedding_length", dModel);
        kv.put("gemma4.feed_forward_length", ffnDim);
        kv.put("gemma4.block_count", nLayers);
        kv.put("gemma4.attention.head_count", nHeads);
        kv.put("gemma4.attention.head_count_kv", nKvHeads);
        kv.put("gemma4.attention.key_length", headDim);
        kv.put("gemma4.context_length", 32);
        kv.put("gemma4.attention.sliding_window", 4);
        kv.put("gemma4.rope.freq_base_local", 10000.0f);
        kv.put("gemma4.rope.freq_base", 1000000.0f);
        kv.put("gemma4.attention.global_layer_period", 2);
        kv.put("gemma4.attention.layer_norm_rms_epsilon", 1.0e-6f);
        kv.put("tokenizer.ggml.tokens", tokens);
        kv.put("tokenizer.ggml.bos_token_id", 2);
        kv.put("tokenizer.ggml.eos_token_id", 1);
        kv.put("tokenizer.ggml.add_bos_token", 1);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeI32(out, 0x46554747); // "GGUF"
        writeI32(out, 3); // version 3
        writeI64(out, tensors.size());
        writeI64(out, kv.size());

        for (Map.Entry<String, Object> e : kv.entrySet()) {
            writeGgufString(out, e.getKey());
            Object v = e.getValue();
            if (v instanceof String s) {
                writeI32(out, 8);
                writeGgufString(out, s);
            } else if (v instanceof Integer iv) {
                writeI32(out, 5);
                writeI32(out, iv);
            } else if (v instanceof Float fv) {
                writeI32(out, 6);
                writeI32(out, Float.floatToRawIntBits(fv));
            } else if (v instanceof List<?> list) {
                writeI32(out, 9);
                writeI32(out, 8);
                writeI64(out, list.size());
                for (Object item : list) {
                    writeGgufString(out, (String) item);
                }
            }
        }

        long relOffset = 0;
        for (TensorSpec ts : tensors) {
            writeGgufString(out, ts.name());
            writeI32(out, ts.ggufDims().length);
            for (long d : ts.ggufDims()) {
                writeI64(out, d);
            }
            writeI32(out, ts.ggmlType());
            writeI64(out, relOffset);
            relOffset = align32(relOffset + ts.data().length);
        }

        // Pad header to 32-byte alignment
        while (out.size() % 32 != 0) {
            out.write(0);
        }
        for (TensorSpec ts : tensors) {
            out.write(ts.data());
            int rem = ts.data().length % 32;
            if (rem != 0) {
                for (int pad = 0; pad < 32 - rem; pad++) {
                    out.write(0);
                }
            }
        }
        Files.write(path, out.toByteArray());
    }

    private static TensorSpec f32Tensor(String name, long[] ggufDims, int seed) {
        int count = 1;
        for (long d : ggufDims) count *= (int) d;
        ByteBuffer buf = ByteBuffer.allocate(count * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < count; i++) {
            float v = (((seed * 31 + i * 17) % 23) - 11) * 0.05f;
            buf.putFloat(v);
        }
        return new TensorSpec(name, ggufDims, 0, buf.array());
    }

    private static TensorSpec q80Tensor(String name, long[] ggufDims, int seed) {
        int count = 1;
        for (long d : ggufDims) count *= (int) d;
        int blocks = count / 32;
        ByteBuffer buf = ByteBuffer.allocate(blocks * 34).order(ByteOrder.LITTLE_ENDIAN);
        // IEEE-754 float16 bits for 0.015625 (2^-6 = 0x2400)
        short scaleF16 = 0x2400;
        for (int b = 0; b < blocks; b++) {
            buf.putShort(scaleF16);
            for (int j = 0; j < 32; j++) {
                int q = (((seed * 13 + b * 7 + j * 5) % 19) - 9);
                buf.put((byte) q);
            }
        }
        return new TensorSpec(name, ggufDims, 8, buf.array());
    }

    private static long align32(long n) {
        long r = n % 32;
        return r == 0 ? n : n + (32 - r);
    }

    private static void writeI32(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >>> 8) & 0xFF);
        out.write((v >>> 16) & 0xFF);
        out.write((v >>> 24) & 0xFF);
    }

    private static void writeI64(ByteArrayOutputStream out, long v) {
        for (int i = 0; i < 8; i++) {
            out.write((int) ((v >>> (i * 8)) & 0xFF));
        }
    }

    private static void writeGgufString(ByteArrayOutputStream out, String s) throws IOException {
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        writeI64(out, bytes.length);
        out.write(bytes);
    }
}
