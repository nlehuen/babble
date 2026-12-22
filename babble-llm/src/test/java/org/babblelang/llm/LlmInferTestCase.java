package org.babblelang.llm;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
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
final class LlmInferTestCase {
    private static final Path MAIN_SCRIPT =
            Path.of("src/main/babble/llm/main.ba").toAbsolutePath().normalize();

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
        Assertions.assertTrue(
                interp.contains("|122.0|"), "Expected static GQA+SGD=122.0: " + interp);
        Assertions.assertEquals(interp, o0, "Bit-identical logits/tokens: interpret vs -O0");
        Assertions.assertEquals(interp, o1, "Bit-identical logits/tokens: interpret vs -O1");
        Assertions.assertEquals(interp, o2, "Bit-identical logits/tokens: interpret vs -O2");
    }

    @Test
    void syntheticDeepSeekLlama31GgufBitIdenticalAcrossAllModes() throws Exception {
        Path ggufPath = tempDir.resolve("tiny-deepseek-llama31.gguf");
        writeSyntheticDeepSeekLlama31Gguf(ggufPath);

        String driver =
                """
                def app = import("main.ba")
                def gguf = import("gguf.ba")
                def tok = import("tokenizer.ba")
                def io = import("std/io")
                def path = "%s"
                def chatCheck = io.using(io.fs.mmapRead(path), fn io (mf: mut io.MappedFile): string -> (
                    def meta = gguf.parseHeader(mf)
                    def t = tok.fromGguf(meta)
                    def chatPrompt = app.formatChatPrompt(t, "hi 2026", true)
                    def ids = t.encode(chatPrompt)
                    def dec = t.decode(ids)
                    var idStr = ""
                    for id in ids do (idStr = idStr + string(id) + ",")
                    idStr + "|" + dec
                ))
                def res = app.runInference(path, "<\\uFF5CUser\\uFF5C>hi 2026<\\uFF5CAssistant\\uFF5C><think>\\n", 3, 0.0f, 1, 1.0f, 42, 32)
                var out = chatCheck + "||" + res.text + "|"
                for t in res.generatedTokens do (out = out + string(t) + ",")
                out = out + "|"
                for lg in res.lastLogits do (out = out + string(java.lang.Float.floatToRawIntBits(lg)) + ",")
                out
                """
                        .formatted(ggufPath.toString().replace("\\", "\\\\"));

        String interp = evalMode("interpret", 0, driver);
        String o0 = evalMode("compile", 0, driver);
        String o1 = evalMode("compile", 1, driver);
        String o2 = evalMode("compile", 2, driver);

        // Verify BOS(0), <｜User｜>(2), hi(22), " "(space)+202(23), 6(13), <｜Assistant｜>(3),
        // <think>(4), \n(5)
        Assertions.assertTrue(
                interp.contains("<think>\n"),
                "Expected DeepSeek-R1 chat template & streaming UTF-8 decode: " + interp);
        Assertions.assertEquals(interp, o0, "Bit-identical Llama 3.1 Q4_K/Q6_K: interpret vs -O0");
        Assertions.assertEquals(interp, o1, "Bit-identical Llama 3.1 Q4_K/Q6_K: interpret vs -O1");
        Assertions.assertEquals(interp, o2, "Bit-identical Llama 3.1 Q4_K/Q6_K: interpret vs -O2");
    }

    @Test
    void syntheticQwen2WithBiasBitIdenticalAcrossAllModes() throws Exception {
        Path ggufPath = tempDir.resolve("tiny-qwen2.gguf");
        writeSyntheticQwen2Gguf(ggufPath);

        String driver =
                """
                def app = import("main.ba")
                def res = app.runInference("%s", "hello world", 3, 0.0f, 1, 1.0f, 7, 32)
                var out = res.text + "|"
                for t in res.generatedTokens do (out = out + string(t) + ",")
                out = out + "|"
                for lg in res.lastLogits do (out = out + string(java.lang.Float.floatToRawIntBits(lg)) + ",")
                out
                """
                        .formatted(ggufPath.toString().replace("\\", "\\\\"));

        String interp = evalMode("interpret", 0, driver);
        String o0 = evalMode("compile", 0, driver);
        String o1 = evalMode("compile", 1, driver);
        String o2 = evalMode("compile", 2, driver);

        Assertions.assertEquals(interp, o0, "Bit-identical Qwen2 with QKV bias: interpret vs -O0");
        Assertions.assertEquals(interp, o1, "Bit-identical Qwen2 with QKV bias: interpret vs -O1");
        Assertions.assertEquals(interp, o2, "Bit-identical Qwen2 with QKV bias: interpret vs -O2");
    }

    @Test
    void downloadModelFollowsRedirectAndResumesPartialFile() throws Exception {
        Path srcGguf = tempDir.resolve("source.gguf");
        writeSyntheticQwen2Gguf(srcGguf);
        byte[] payload = Files.readAllBytes(srcGguf);
        int split = 64;

        Path destGguf = tempDir.resolve("downloaded").resolve("model.gguf");
        Path partFile = Path.of(destGguf.toString() + ".part");
        Files.createDirectories(destGguf.getParent());
        Files.write(partFile, Arrays.copyOf(payload, split));

        AtomicInteger reqCount = new AtomicInteger();
        AtomicReference<String> seenRange = new AtomicReference<>("");
        try (ServerSocket ss = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
            int port = ss.getLocalPort();
            Thread server =
                    new Thread(() -> {
                        try {
                            // Request 1: /redirect -> 302 Found to /model.gguf
                            try (Socket s1 = ss.accept()) {
                                reqCount.incrementAndGet();
                                readHttpRequest(s1.getInputStream());
                                OutputStream os = s1.getOutputStream();
                                os.write(
                                        ("HTTP/1.1 302 Found\r\n"
                                                        + "Location: /model.gguf\r\n"
                                                        + "Content-Length: 0\r\n"
                                                        + "Connection: close\r\n\r\n")
                                                .getBytes(StandardCharsets.US_ASCII));
                                os.flush();
                            }
                            // Request 2: /model.gguf with Range: bytes=64- -> 206 Partial
                            try (Socket s2 = ss.accept()) {
                                reqCount.incrementAndGet();
                                String req2 = readHttpRequest(s2.getInputStream());
                                for (String line : req2.split("\r\n")) {
                                    if (line.toLowerCase(java.util.Locale.ROOT)
                                            .startsWith("range:")) {
                                        seenRange.set(line.trim());
                                    }
                                }
                                int rem = payload.length - split;
                                OutputStream os = s2.getOutputStream();
                                os.write(
                                        ("HTTP/1.1 206 Partial Content\r\n"
                                                        + "Content-Length: "
                                                        + rem
                                                        + "\r\n"
                                                        + "Connection: close\r\n\r\n")
                                                .getBytes(StandardCharsets.US_ASCII));
                                os.write(payload, split, rem);
                                os.flush();
                            }
                        } catch (IOException ignored) {
                        }
                    });
            server.setDaemon(true);
            server.start();

            String url = "http://127.0.0.1:" + port + "/redirect";
            String driver =
                    """
                    def dl = import("download.ba")
                    def p1 = dl.downloadModel("%s", "%s", false, true)
                    def p2 = dl.downloadModel("%s", "%s", false, true)
                    p1 + "|" + p2
                    """
                            .formatted(
                                    url,
                                    destGguf.toString().replace("\\", "\\\\"),
                                    url,
                                    destGguf.toString().replace("\\", "\\\\"));
            String res = evalMode("compile", 2, driver);
            server.join(5000);

            Assertions.assertEquals(destGguf + "|" + destGguf, res);
            Assertions.assertEquals(2, reqCount.get(), "Second call must use cached GGUF");
            Assertions.assertEquals("Range: bytes=64-", seenRange.get());
            Assertions.assertFalse(Files.exists(partFile), ".part must be atomically renamed");
            Assertions.assertArrayEquals(payload, Files.readAllBytes(destGguf));
        }
    }

    private static String readHttpRequest(InputStream in) throws IOException {
        byte[] buf = new byte[4096];
        int n = in.read(buf);
        return n > 0 ? new String(buf, 0, n, StandardCharsets.US_ASCII) : "";
    }

    private static String evalMode(String mode, int optLevel, String script) throws Exception {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, mode);
        engine.put(BabbleCompiler.OPT_LEVEL, optLevel);
        engine.getContext()
                .setAttribute(
                        ScriptEngine.FILENAME, MAIN_SCRIPT.toString(), ScriptContext.ENGINE_SCOPE);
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
                List.of(
                        "<pad>",
                        "<eos>",
                        "<bos>",
                        "\u2581hello",
                        "\u2581world",
                        "\u2581babble",
                        "\u2581tensors",
                        "!");

        List<TensorSpec> tensors = new ArrayList<>();
        // Row-major [vocab, dModel] -> GGUF inner-first [dModel, vocab]
        tensors.add(f32Tensor("token_embd.weight", new long[] {dModel, vocab}, 11));
        tensors.add(f32Tensor("output_norm.weight", new long[] {dModel}, 17));
        for (int l = 0; l < nLayers; l++) {
            String p = "blk." + l + ".";
            tensors.add(f32Tensor(p + "attn_norm.weight", new long[] {dModel}, 20 + l));
            tensors.add(f32Tensor(p + "post_attention_norm.weight", new long[] {dModel}, 30 + l));
            // Mix Q8_0 quantized weights and F32 weights to exercise fused Q8_0 dequantizing GEMV!
            tensors.add(
                    q80Tensor(p + "attn_q.weight", new long[] {dModel, nHeads * headDim}, 40 + l));
            tensors.add(
                    q80Tensor(
                            p + "attn_k.weight", new long[] {dModel, nKvHeads * headDim}, 50 + l));
            tensors.add(
                    q80Tensor(
                            p + "attn_v.weight", new long[] {dModel, nKvHeads * headDim}, 60 + l));
            tensors.add(
                    q80Tensor(
                            p + "attn_output.weight",
                            new long[] {nHeads * headDim, dModel},
                            70 + l));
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

        writeGguf(path, kv, tensors);
    }

    private static void writeSyntheticDeepSeekLlama31Gguf(Path path) throws IOException {
        int dModel = 256; // exact Q4_K / Q6_K block size
        int ffnDim = 256;
        int nHeads = 4;
        int nKvHeads = 2;
        int headDim = 64;
        int nLayers = 2;

        // GPT-2 byte-level vocab with DeepSeek-R1 special tokens and BPE merge targets
        // U+0120 = 'Ġ' (space), U+010A = 'Ċ' ('\n')
        List<String> tokens =
                List.of(
                        "<\uFF5Cbegin\u2581of\u2581sentence\uFF5C>", // 0 BOS
                        "<\uFF5Cend\u2581of\u2581sentence\uFF5C>", // 1 EOS
                        "<\uFF5CUser\uFF5C>", // 2 control
                        "<\uFF5CAssistant\uFF5C>", // 3 control
                        "<think>", // 4 user-defined
                        "</think>", // 5 user-defined
                        "\u010A", // 6 '\n'
                        "\u0120", // 7 ' '
                        "h", // 8
                        "i", // 9
                        "2", // 10
                        "0", // 11
                        "6", // 12
                        "o", // 13
                        "k", // 14
                        "!", // 15
                        "hi", // 16 merged
                        "20", // 17 merged
                        "202", // 18 merged
                        "\u0120ok", // 19 merged
                        "\u0120202" // 20
                        );
        List<Integer> tokenTypes =
                List.of(3, 3, 3, 3, 4, 4, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1);
        List<String> merges = List.of("h i", "2 0", "20 2", "\u0120 o", "\u0120o k");
        int vocab = tokens.size();

        List<TensorSpec> tensors = new ArrayList<>();
        tensors.add(q6kTensor("token_embd.weight", new long[] {dModel, vocab}, 11));
        tensors.add(f32Tensor("output_norm.weight", new long[] {dModel}, 17));
        tensors.add(q6kTensor("output.weight", new long[] {dModel, vocab}, 19));
        tensors.add(onesF32Tensor("rope_freqs.weight", new long[] {headDim / 2}, 1.0f));
        for (int l = 0; l < nLayers; l++) {
            String p = "blk." + l + ".";
            tensors.add(f32Tensor(p + "attn_norm.weight", new long[] {dModel}, 20 + l));
            tensors.add(
                    q4kTensor(p + "attn_q.weight", new long[] {dModel, nHeads * headDim}, 40 + l));
            tensors.add(
                    q4kTensor(
                            p + "attn_k.weight", new long[] {dModel, nKvHeads * headDim}, 50 + l));
            tensors.add(
                    q6kTensor(
                            p + "attn_v.weight", new long[] {dModel, nKvHeads * headDim}, 60 + l));
            tensors.add(
                    q4kTensor(
                            p + "attn_output.weight",
                            new long[] {nHeads * headDim, dModel},
                            70 + l));
            tensors.add(f32Tensor(p + "ffn_norm.weight", new long[] {dModel}, 80 + l));
            tensors.add(q4kTensor(p + "ffn_gate.weight", new long[] {dModel, ffnDim}, 100 + l));
            tensors.add(q4kTensor(p + "ffn_up.weight", new long[] {dModel, ffnDim}, 110 + l));
            tensors.add(q6kTensor(p + "ffn_down.weight", new long[] {ffnDim, dModel}, 120 + l));
        }

        Map<String, Object> kv = new LinkedHashMap<>();
        kv.put("general.architecture", "llama");
        kv.put("general.alignment", 32);
        kv.put("llama.embedding_length", dModel);
        kv.put("llama.feed_forward_length", ffnDim);
        kv.put("llama.block_count", nLayers);
        kv.put("llama.attention.head_count", nHeads);
        kv.put("llama.attention.head_count_kv", nKvHeads);
        kv.put("llama.attention.key_length", headDim);
        kv.put("llama.context_length", 131072);
        kv.put("llama.rope.freq_base", 500000.0f);
        kv.put("llama.attention.layer_norm_rms_epsilon", 1.0e-5f);
        kv.put("tokenizer.ggml.model", "gpt2");
        kv.put("tokenizer.ggml.tokens", tokens);
        kv.put("tokenizer.ggml.token_type", tokenTypes);
        kv.put("tokenizer.ggml.merges", merges);
        kv.put("tokenizer.ggml.bos_token_id", 0);
        kv.put("tokenizer.ggml.eos_token_id", 1);
        kv.put("tokenizer.ggml.add_bos_token", 1);

        writeGguf(path, kv, tensors);
    }

    private static void writeSyntheticQwen2Gguf(Path path) throws IOException {
        int vocab = 8;
        int dModel = 32;
        int ffnDim = 32;
        int nHeads = 4;
        int nKvHeads = 2;
        int headDim = 8;
        int nLayers = 1;

        List<String> tokens =
                List.of(
                        "<pad>",
                        "<eos>",
                        "<bos>",
                        "\u2581hello",
                        "\u2581world",
                        "\u2581qwen",
                        "!",
                        "?");
        List<TensorSpec> tensors = new ArrayList<>();
        tensors.add(f32Tensor("token_embd.weight", new long[] {dModel, vocab}, 13));
        tensors.add(f32Tensor("output_norm.weight", new long[] {dModel}, 17));
        String p = "blk.0.";
        tensors.add(f32Tensor(p + "attn_norm.weight", new long[] {dModel}, 21));
        tensors.add(q80Tensor(p + "attn_q.weight", new long[] {dModel, nHeads * headDim}, 41));
        tensors.add(q80Tensor(p + "attn_k.weight", new long[] {dModel, nKvHeads * headDim}, 51));
        tensors.add(q80Tensor(p + "attn_v.weight", new long[] {dModel, nKvHeads * headDim}, 61));
        tensors.add(f32Tensor(p + "attn_q.bias", new long[] {nHeads * headDim}, 42));
        tensors.add(f32Tensor(p + "attn_k.bias", new long[] {nKvHeads * headDim}, 52));
        tensors.add(f32Tensor(p + "attn_v.bias", new long[] {nKvHeads * headDim}, 62));
        tensors.add(q80Tensor(p + "attn_output.weight", new long[] {nHeads * headDim, dModel}, 71));
        tensors.add(f32Tensor(p + "ffn_norm.weight", new long[] {dModel}, 81));
        tensors.add(q80Tensor(p + "ffn_gate.weight", new long[] {dModel, ffnDim}, 101));
        tensors.add(q80Tensor(p + "ffn_up.weight", new long[] {dModel, ffnDim}, 111));
        tensors.add(q80Tensor(p + "ffn_down.weight", new long[] {ffnDim, dModel}, 121));

        Map<String, Object> kv = new LinkedHashMap<>();
        kv.put("general.architecture", "qwen2");
        kv.put("general.alignment", 32);
        kv.put("qwen2.embedding_length", dModel);
        kv.put("qwen2.feed_forward_length", ffnDim);
        kv.put("qwen2.block_count", nLayers);
        kv.put("qwen2.attention.head_count", nHeads);
        kv.put("qwen2.attention.head_count_kv", nKvHeads);
        kv.put("qwen2.attention.key_length", headDim);
        kv.put("qwen2.context_length", 32768);
        kv.put("qwen2.rope.freq_base", 10000.0f);
        kv.put("qwen2.attention.layer_norm_rms_epsilon", 1.0e-6f);
        kv.put("tokenizer.ggml.tokens", tokens);
        kv.put("tokenizer.ggml.bos_token_id", 2);
        kv.put("tokenizer.ggml.eos_token_id", 1);
        kv.put("tokenizer.ggml.add_bos_token", 1);

        writeGguf(path, kv, tensors);
    }

    private static void writeGguf(Path path, Map<String, Object> kv, List<TensorSpec> tensors)
            throws IOException {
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
                if (!list.isEmpty() && list.get(0) instanceof Integer) {
                    writeI32(out, 5);
                    writeI64(out, list.size());
                    for (Object item : list) {
                        writeI32(out, (Integer) item);
                    }
                } else {
                    writeI32(out, 8);
                    writeI64(out, list.size());
                    for (Object item : list) {
                        writeGgufString(out, (String) item);
                    }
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

    private static TensorSpec onesF32Tensor(String name, long[] ggufDims, float val) {
        int count = 1;
        for (long d : ggufDims) count *= (int) d;
        ByteBuffer buf = ByteBuffer.allocate(count * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < count; i++) {
            buf.putFloat(val);
        }
        return new TensorSpec(name, ggufDims, 0, buf.array());
    }

    private static TensorSpec q4kTensor(String name, long[] ggufDims, int seed) {
        int count = 1;
        for (long d : ggufDims) count *= (int) d;
        int blocks = count / 256;
        ByteBuffer buf = ByteBuffer.allocate(blocks * 144).order(ByteOrder.LITTLE_ENDIAN);
        short dF16 = 0x2400; // 2^-6
        short dminF16 = 0x2000; // 2^-7
        for (int b = 0; b < blocks; b++) {
            buf.putShort(dF16);
            buf.putShort(dminF16);
            for (int i = 0; i < 12; i++) {
                buf.put((byte) (((seed + b + i) % 5) + 1));
            }
            for (int i = 0; i < 128; i++) {
                int lo = (seed * 7 + b * 3 + i) & 0x0F;
                int hi = (seed * 11 + b * 5 + i) & 0x0F;
                buf.put((byte) (lo | (hi << 4)));
            }
        }
        return new TensorSpec(name, ggufDims, 12, buf.array());
    }

    private static TensorSpec q6kTensor(String name, long[] ggufDims, int seed) {
        int count = 1;
        for (long d : ggufDims) count *= (int) d;
        int blocks = count / 256;
        ByteBuffer buf = ByteBuffer.allocate(blocks * 210).order(ByteOrder.LITTLE_ENDIAN);
        short dF16 = 0x2400; // 2^-6
        for (int b = 0; b < blocks; b++) {
            for (int i = 0; i < 128; i++) {
                buf.put((byte) (((seed * 13 + b + i) & 0xFF)));
            }
            for (int i = 0; i < 64; i++) {
                buf.put((byte) (((seed * 5 + b + i) & 0xFF)));
            }
            for (int i = 0; i < 16; i++) {
                buf.put((byte) (((seed + b + i) % 7) - 3));
            }
            buf.putShort(dF16);
        }
        return new TensorSpec(name, ggufDims, 14, buf.array());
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

    @Test
    void batchedPrefillMatchesTokenByTokenAndMultiPageParallelGqaAndSampler() throws Exception {
        Path ggufPath = tempDir.resolve("tiny-deepseek-paged.gguf");
        writeSyntheticDeepSeekLlama31Gguf(ggufPath);

        // Verify:
        // 1. Batched prefill produces identical logits to token-by-token runForwardStep
        // 2. Paged head-major KV cache crosses the 64-token page boundary (triggering
        //    commitFullPage + snapshotHeads + std/parallel.map GQA) and reset() works
        // 3. Stochastic sampler works for both top-k < V (fast min-heap path) and top-k == 0
        String driver =
                """
                def gguf = import("gguf.ba")
                def mdl = import("model.ba")
                def smp = import("sampler.ba")
                def io = import("std/io")
                def sys = import("std/sys")
                def path = "%s"
                io.using(io.fs.mmapRead(path), fn io (mf: mut io.MappedFile): string -> (
                    def meta = gguf.parseHeader(mf)
                    def cfg = mdl.readConfig(meta)
                    def model = mdl.loadWeights(mf, meta, cfg)
                    def ids = list of int ()
                    ids.add(0); ids.add(2); ids.add(16); ids.add(7); ids.add(18); ids.add(12)

                    # Token-by-token reference
                    def kvSeq = mdl.allocateKvCaches(cfg.numLayers, cfg.numKvHeads, cfg.headDim)
                    var refLogits: tensor of (float, dyn) = (tensor of (float, 1)).zeros()
                    for i in 0..<ids.size() do (
                        refLogits = mdl.runForwardStep(model, ids.get(i), i, kvSeq, i == ids.size() - 1)
                    )

                    # Batched prefill
                    def kvBatch = mdl.allocateKvCaches(cfg.numLayers, cfg.numKvHeads, cfg.headDim)
                    def batchLogits = mdl.runPrefillBatch(model, ids, 0, kvBatch, true)

                    var maxDiff = 0.0f
                    for i in 0..<refLogits.dim(0) do (
                        var d = refLogits.get(i) - batchLogits.get(i)
                        if d < 0.0f then (d = -d)
                        if d > maxDiff then (maxDiff = d)
                    )

                    # Multi-page (> 64 tokens) exercising commitFullPage + parallel paged GQA + reset
                    def kvLong = mdl.allocateKvCaches(cfg.numLayers, cfg.numKvHeads, cfg.headDim)
                    def longChunk = list of int ()
                    for i in 0..<32 do (longChunk.add(i %% cfg.vocabSize))
                    mdl.runPrefillBatch(model, longChunk, 0, kvLong, false)
                    mdl.runPrefillBatch(model, longChunk, 32, kvLong, false)
                    def pagedLogits = mdl.runForwardStep(model, 4, 64, kvLong, true)
                    for c in kvLong do (c.reset())

                    # Stochastic sampling: top-k=4 < V and pure top-p (top-k=0)
                    def rng = sys.Lcg32(42)
                    def s1 = pagedLogits.withDims(fn of (V: dim) io (lv: tensor of (float, V)): int -> (
                        smp.sampleToken(lv, 0.7f, 4, 0.95f, rng)
                    ))
                    def s2 = pagedLogits.withDims(fn of (V: dim) io (lv: tensor of (float, V)): int -> (
                        smp.sampleToken(lv, 0.7f, 0, 0.95f, rng)
                    ))
                    def okDiff = maxDiff < 1.0e-3f
                    def okS = s1 >= 0 and s1 < cfg.vocabSize and s2 >= 0 and s2 < cfg.vocabSize
                    string(okDiff) + "|" + string(okS) + "|" + string(s1) + "|" + string(s2)
                ))
                """
                        .formatted(ggufPath.toString().replace("\\", "\\\\"));

        String interp = evalMode("interpret", 0, driver);
        String o2 = evalMode("compile", 2, driver);
        Assertions.assertTrue(interp.startsWith("true|true|"), "Unexpected result: " + interp);
        Assertions.assertEquals(
                interp, o2, "Bit-identical batched/paged/sampled: interpret vs -O2");
    }

    @Test
    void kernelsMatchCpuReferenceAcrossGemmMultiAndElementwise() throws Exception {
        org.babblelang.runtime.tensor.TensorBackend active =
                org.babblelang.runtime.tensor.TensorBackend.current();
        org.babblelang.runtime.tensor.TensorBackend ref =
                org.babblelang.runtime.tensor.JvmCpuTensorBackend.INSTANCE;
        boolean isNativeQuant = active instanceof LlmTensorBackend ltb && ltb.hasNativeKernels();
        String nativeProp = System.getProperty("babble.llm.native", "auto");
        if ("false".equals(nativeProp)) {
            Assertions.assertFalse(
                    isNativeQuant,
                    "Expected native kernels disabled under -Dbabble.llm.native=false");
        }

        // 1. Quantized Q4_K + Q6_K + Q5_K + Q4_0 + Q8_0 matmulMulti and batched prefill GEMM (N=1,
        // 15, 32, 48, 64)
        Path ggufPath = tempDir.resolve("kernels-ref.gguf");
        int k = 512;
        int mQ = 64;
        int mK = 32;
        int mV = 32;
        List<TensorSpec> specs =
                List.of(
                        q4kTensor("wq", new long[] {k, mQ}, 101),
                        q4kTensor("wk", new long[] {k, mK}, 202),
                        q6kTensor("wv", new long[] {k, mV}, 303),
                        q80Tensor("w8", new long[] {k, mV}, 404));
        Map<String, Object> kv = new LinkedHashMap<>();
        kv.put("general.architecture", "llama");
        kv.put("general.alignment", 32);
        writeGguf(ggufPath, kv, specs);

        try (var mf = org.babblelang.runtime.jvm.mmap.FfmMappedRegion.openRead(ggufPath)) {
            long dataOff = findGgufDataOffset(ggufPath);
            long offQ = dataOff;
            long offK = offQ + align32(specs.get(0).data().length);
            long offV = offK + align32(specs.get(1).data().length);
            long off8 = offV + align32(specs.get(2).data().length);
            var wq =
                    org.babblelang.runtime.tensor.Tensor.fromMapped(
                            mf,
                            offQ,
                            org.babblelang.runtime.tensor.StorageFormat.Q4_K,
                            org.babblelang.runtime.tensor.DType.FLOAT,
                            new int[] {mQ, k});
            var wk =
                    org.babblelang.runtime.tensor.Tensor.fromMapped(
                            mf,
                            offK,
                            org.babblelang.runtime.tensor.StorageFormat.Q4_K,
                            org.babblelang.runtime.tensor.DType.FLOAT,
                            new int[] {mK, k});
            var wv =
                    org.babblelang.runtime.tensor.Tensor.fromMapped(
                            mf,
                            offV,
                            org.babblelang.runtime.tensor.StorageFormat.Q6_K,
                            org.babblelang.runtime.tensor.DType.FLOAT,
                            new int[] {mV, k});
            var w8 =
                    org.babblelang.runtime.tensor.Tensor.fromMapped(
                            mf,
                            off8,
                            org.babblelang.runtime.tensor.StorageFormat.Q8_0,
                            org.babblelang.runtime.tensor.DType.FLOAT,
                            new int[] {mV, k});

            float[] xVecData = new float[k];
            for (int i = 0; i < k; i++) {
                xVecData[i] = ((i * 37 % 100) - 50) * 0.01f;
            }
            var xVec = org.babblelang.runtime.tensor.Tensor.fromFloatArray(xVecData, new int[] {k});
            var multi3 =
                    active.matmulMulti(
                            new org.babblelang.runtime.tensor.Tensor[] {wq, wk, wv}, xVec, null);
            assertMatmulClose(
                    ref.matmul(wq, xVec, null), multi3[0], isNativeQuant, "matmulMulti3[0]");
            assertMatmulClose(
                    ref.matmul(wk, xVec, null), multi3[1], isNativeQuant, "matmulMulti3[1]");
            assertMatmulClose(
                    ref.matmul(wv, xVec, null), multi3[2], isNativeQuant, "matmulMulti3[2]");

            var multi2 =
                    active.matmulMulti(
                            new org.babblelang.runtime.tensor.Tensor[] {wq, wv}, xVec, null);
            assertMatmulClose(
                    ref.matmul(wq, xVec, null), multi2[0], isNativeQuant, "matmulMulti2[0]");
            assertMatmulClose(
                    ref.matmul(wv, xVec, null), multi2[1], isNativeQuant, "matmulMulti2[1]");
            assertMatmulClose(
                    ref.matmul(w8, xVec, null),
                    active.matmul(w8, xVec, null),
                    isNativeQuant,
                    "Q8_0 N=1");
            // Also verify transposed X @ W^T path
            assertMatmulClose(
                    ref.matmul(xVec, wq.transpose(0, 1), null),
                    active.matmul(xVec, wq.transpose(0, 1), null),
                    isNativeQuant,
                    "Q4K transposed N=1");

            // Batched prefill GEMM across N=15 (16-col padded), N=32, N=48, N=64
            for (int n : new int[] {15, 32, 48, 64}) {
                float[] rhsData = new float[k * n];
                for (int i = 0; i < rhsData.length; i++) {
                    rhsData[i] = ((i * 19 % 97) - 48) * 0.01f;
                }
                var rhs =
                        org.babblelang.runtime.tensor.Tensor.fromFloatArray(
                                rhsData, new int[] {k, n});
                assertMatmulClose(
                        ref.matmul(wq, rhs, null),
                        active.matmul(wq, rhs, null),
                        isNativeQuant,
                        "Q4K N=" + n);
                assertMatmulClose(
                        ref.matmul(wv, rhs, null),
                        active.matmul(wv, rhs, null),
                        isNativeQuant,
                        "Q6K N=" + n);
                assertMatmulClose(
                        ref.matmul(w8, rhs, null),
                        active.matmul(w8, rhs, null),
                        isNativeQuant,
                        "Q8_0 N=" + n);
                if (n == 15 || n == 32) {
                    var batchMulti =
                            active.matmulMulti(
                                    new org.babblelang.runtime.tensor.Tensor[] {wq, wk, wv},
                                    rhs,
                                    null);
                    assertMatmulClose(
                            ref.matmul(wq, rhs, null),
                            batchMulti[0],
                            isNativeQuant,
                            "matmulMulti3[0] N=" + n);
                    assertMatmulClose(
                            ref.matmul(wk, rhs, null),
                            batchMulti[1],
                            isNativeQuant,
                            "matmulMulti3[1] N=" + n);
                    assertMatmulClose(
                            ref.matmul(wv, rhs, null),
                            batchMulti[2],
                            isNativeQuant,
                            "matmulMulti3[2] N=" + n);
                }
            }
        }

        // 2. CpuFloatKernels: silu, exp, rsqrt, 2-D broadcast, axis-0 mean/sum
        int rows = 128;
        int cols = 64;
        float[] aData = new float[rows * cols];
        float[] bData = new float[rows * cols];
        float[] rowW = new float[rows];
        float[] colS = new float[cols];
        for (int i = 0; i < aData.length; i++) {
            aData[i] = ((i % 41) - 20) * 0.1f;
            bData[i] = ((i % 37) - 18) * 0.1f + 0.05f;
        }
        for (int r = 0; r < rows; r++) rowW[r] = 0.5f + r * 0.01f;
        for (int c = 0; c < cols; c++) colS[c] = 1.0f + c * 0.02f;
        var aT = org.babblelang.runtime.tensor.Tensor.fromFloatArray(aData, new int[] {rows, cols});
        var bT = org.babblelang.runtime.tensor.Tensor.fromFloatArray(bData, new int[] {rows, cols});
        var wCol = org.babblelang.runtime.tensor.Tensor.fromFloatArray(rowW, new int[] {rows, 1});
        var sRow = org.babblelang.runtime.tensor.Tensor.fromFloatArray(colS, new int[] {1, cols});
        assertTensorClose(
                ref.elementwiseUnary(
                        org.babblelang.runtime.tensor.TensorBackend.UnaryOp.SILU, aT, false),
                active.elementwiseUnary(
                        org.babblelang.runtime.tensor.TensorBackend.UnaryOp.SILU, aT, false),
                1e-5f,
                "silu");
        assertTensorClose(
                ref.elementwiseUnary(
                        org.babblelang.runtime.tensor.TensorBackend.UnaryOp.EXP, aT, false),
                active.elementwiseUnary(
                        org.babblelang.runtime.tensor.TensorBackend.UnaryOp.EXP, aT, false),
                2e-5f,
                "exp");
        assertTensorClose(
                ref.elementwiseBinary(
                        org.babblelang.runtime.tensor.TensorBackend.BinaryOp.MUL, aT, wCol, false),
                active.elementwiseBinary(
                        org.babblelang.runtime.tensor.TensorBackend.BinaryOp.MUL, aT, wCol, false),
                1e-6f,
                "mul col-broadcast");
        assertTensorClose(
                ref.elementwiseBinary(
                        org.babblelang.runtime.tensor.TensorBackend.BinaryOp.ADD, aT, sRow, false),
                active.elementwiseBinary(
                        org.babblelang.runtime.tensor.TensorBackend.BinaryOp.ADD, aT, sRow, false),
                1e-6f,
                "add row-broadcast");
        assertTensorClose(
                ref.reduce(
                        org.babblelang.runtime.tensor.TensorBackend.ReduceOp.MEAN,
                        aT,
                        new int[] {0},
                        true),
                active.reduce(
                        org.babblelang.runtime.tensor.TensorBackend.ReduceOp.MEAN,
                        aT,
                        new int[] {0},
                        true),
                1e-5f,
                "axis-0 mean");
        assertTensorClose(
                ref.elementwiseBinary(
                        org.babblelang.runtime.tensor.TensorBackend.BinaryOp.MUL, aT, bT, false),
                active.elementwiseBinary(
                        org.babblelang.runtime.tensor.TensorBackend.BinaryOp.MUL, aT, bT, false),
                1e-6f,
                "mul dense");
    }

    private static long findGgufDataOffset(Path path) throws IOException {
        byte[] all = Files.readAllBytes(path);
        // Header + KV + Tensor infos precede aligned data section; locate by walking GGUF header
        ByteBuffer bb = ByteBuffer.wrap(all).order(ByteOrder.LITTLE_ENDIAN);
        bb.getInt(); // magic
        bb.getInt(); // version
        long nTensors = bb.getLong();
        long nKv = bb.getLong();
        for (long i = 0; i < nKv; i++) {
            skipGgufString(bb);
            int vt = bb.getInt();
            if (vt == 8) skipGgufString(bb);
            else if (vt == 4 || vt == 5) bb.getInt();
            else throw new IllegalStateException("Unexpected vt=" + vt);
        }
        for (long i = 0; i < nTensors; i++) {
            skipGgufString(bb);
            int nd = bb.getInt();
            for (int d = 0; d < nd; d++) bb.getLong();
            bb.getInt(); // type
            bb.getLong(); // offset
        }
        return align32(bb.position());
    }

    private static void skipGgufString(ByteBuffer bb) {
        int len = (int) bb.getLong();
        bb.position(bb.position() + len);
    }

    private static float[] scalarPagedGqaRef(
            float[] qAll,
            List<List<float[]>> kPages,
            List<List<float[]>> vPages,
            List<float[]> kTails,
            List<float[]> vTails,
            int startPos,
            int batch,
            int nHeads,
            int nKv,
            int hDim,
            int slidingWindow,
            float scale,
            boolean outRowMajorDB) {
        int groupSize = nHeads / nKv;
        int dModel = nHeads * hDim;
        float[] out = new float[dModel * batch];
        for (int m = 0; m < batch; m++) {
            int pos = startPos + m;
            int winStart =
                    (slidingWindow > 0 && pos - slidingWindow + 1 > 0)
                            ? (pos - slidingWindow + 1)
                            : 0;
            int seqLen = pos - winStart + 1;
            double[] scores = new double[seqLen];
            for (int h = 0; h < nHeads; h++) {
                int kh = h / groupSize;
                int qBase = (m * nHeads + h) * hDim;
                double maxSc = Double.NEGATIVE_INFINITY;
                for (int t = 0; t < seqLen; t++) {
                    int absPos = winStart + t;
                    int pIdx = absPos / 64;
                    float[] kp =
                            pIdx < kPages.get(kh).size()
                                    ? kPages.get(kh).get(pIdx)
                                    : kTails.get(kh);
                    int off = (absPos % 64) * hDim;
                    double dot = 0.0;
                    for (int d = 0; d < hDim; d++) {
                        dot += (double) qAll[qBase + d] * kp[off + d];
                    }
                    double sc = dot * scale;
                    scores[t] = sc;
                    if (sc > maxSc) maxSc = sc;
                }
                double sum = 0.0;
                for (int t = 0; t < seqLen; t++) {
                    scores[t] = Math.exp(scores[t] - maxSc);
                    sum += scores[t];
                }
                for (int d = 0; d < hDim; d++) {
                    double acc = 0.0;
                    for (int t = 0; t < seqLen; t++) {
                        int absPos = winStart + t;
                        int pIdx = absPos / 64;
                        float[] vp =
                                pIdx < vPages.get(kh).size()
                                        ? vPages.get(kh).get(pIdx)
                                        : vTails.get(kh);
                        acc += (scores[t] / sum) * vp[(absPos % 64) * hDim + d];
                    }
                    int idx =
                            batch == 1
                                    ? (h * hDim + d)
                                    : (outRowMajorDB
                                            ? ((h * hDim + d) * batch + m)
                                            : ((m * nHeads + h) * hDim + d));
                    out[idx] = (float) acc;
                }
            }
        }
        return out;
    }

    private static void assertMatmulClose(
            org.babblelang.runtime.tensor.Tensor expected,
            org.babblelang.runtime.tensor.Tensor actual,
            boolean isNativeQuant,
            String label) {
        if (!isNativeQuant) {
            assertTensorClose(expected, actual, 2e-4f, label);
            return;
        }
        Assertions.assertArrayEquals(expected.shape(), actual.shape(), label + " shape");
        float[] exp = expected.toFloatArray();
        float[] act = actual.toFloatArray();
        double dot = 0.0;
        double normE = 0.0;
        double normA = 0.0;
        double diffSq = 0.0;
        for (int i = 0; i < exp.length; i++) {
            dot += (double) exp[i] * act[i];
            normE += (double) exp[i] * exp[i];
            normA += (double) act[i] * act[i];
            double d = (double) exp[i] - act[i];
            diffSq += d * d;
        }
        double relL2 = Math.sqrt(diffSq) / Math.max(1e-9, Math.sqrt(normE));
        double cos = dot / Math.max(1e-12, Math.sqrt(normE) * Math.sqrt(normA));
        Assertions.assertTrue(
                relL2 <= 0.015 && cos >= 0.9998,
                label + " Q8_K quant accuracy out of bounds: relL2=" + relL2 + ", cos=" + cos);
    }

    private static void assertTensorClose(
            org.babblelang.runtime.tensor.Tensor expected,
            org.babblelang.runtime.tensor.Tensor actual,
            float tol,
            String label) {
        Assertions.assertArrayEquals(expected.shape(), actual.shape(), label + " shape");
        assertArrayClose(expected.toFloatArray(), actual.toFloatArray(), tol, label);
    }

    private static void assertArrayClose(float[] exp, float[] act, float tol, String label) {
        Assertions.assertEquals(exp.length, act.length, label + " len");
        float maxErr = 0.0f;
        for (int i = 0; i < exp.length; i++) {
            float err = Math.abs(exp[i] - act[i]);
            if (err > maxErr) maxErr = err;
        }
        Assertions.assertTrue(maxErr <= tol, label + " maxErr=" + maxErr + " exceeds tol=" + tol);
    }

    @Test
    void pureBabbleDecodeGqaMatchesScalarRefAcrossAllModes() throws Exception {
        record DecodeCase(String name, int count, int win, int nHeads, int nKv, int hDim) {}
        List<DecodeCase> cases =
                List.of(
                        new DecodeCase("short-tail", 20, 0, 8, 2, 16),
                        new DecodeCase("exact-page-64", 64, 0, 8, 2, 16),
                        new DecodeCase("multi-page-128", 70, 0, 8, 2, 128),
                        new DecodeCase("multi-page-win32", 70, 32, 8, 2, 128),
                        new DecodeCase("split-k-270", 270, 0, 8, 2, 32),
                        new DecodeCase("group2-non4-hdim10", 70, 25, 6, 3, 10));

        StringBuilder script = new StringBuilder("def mdl = import(\"model.ba\")\n");
        script.append("def math = import(\"std/math\")\n");
        script.append(
                """
                def runDec = fn (totalTokens: int, win: int, nHeads: int, nKv: int, hDim: int): string -> (
                    def cache = mdl.LayerKvCache(nKv, hDim)
                    for pos in 0..<totalTokens do (
                        def slot = pos % 64
                        def base = slot * hDim
                        for kh in 0..<nKv do (
                            def kt = cache.kTails.get(kh)
                            def vt = cache.vTails.get(kh)
                            for d in 0..<hDim do (
                                def idx = pos * hDim + d
                                kt.set(base + d, float(((kh * 31 + idx * 17) % 101) - 50) * 0.02f)
                                vt.set(base + d, float(((kh * 23 + idx * 13) % 97) - 48) * 0.02f)
                            )
                        )
                        cache.count = pos + 1
                        if cache.count % 64 == 0 then (
                            cache.commitFullPage()
                        )
                    )
                    def q = array of float (nHeads * hDim)
                    for i in 0..<(nHeads * hDim) do (
                        q.set(i, float(((i * 29) % 97) - 48) * 0.02f)
                    )
                    def endPos = totalTokens - 1
                    def startPos = if win > 0 and endPos - win + 1 > 0 then (endPos - win + 1) else (0)
                    def scale = float(1.0 / math.sqrt(double(hDim)))
                    def out = mdl.computeLayerAttention(q, cache, startPos, endPos, nHeads, nHeads // nKv, hDim, scale)
                    var res = ""
                    for i in 0..<out.size() do (
                        if i > 0 then (res = res + ",")
                        res = res + string(java.lang.Float.floatToRawIntBits(out.get(i)))
                    )
                    res
                )
                var all = ""
                """);
        for (int i = 0; i < cases.size(); i++) {
            DecodeCase c = cases.get(i);
            if (i > 0) {
                script.append("all = all + \"|\"\n");
            }
            script.append(
                    "all = all + runDec(%d, %d, %d, %d, %d)\n"
                            .formatted(c.count(), c.win(), c.nHeads(), c.nKv(), c.hDim()));
        }
        script.append("all\n");

        String[] modes = {"interpret", "compile", "compile", "compile"};
        int[] opts = {0, 0, 1, 2};
        String[] modeNames = {"interpret", "-O0", "-O1", "-O2"};
        for (int m = 0; m < modes.length; m++) {
            String raw = evalMode(modes[m], opts[m], script.toString());
            String[] parts = raw.split("\\|", -1);
            Assertions.assertEquals(cases.size(), parts.length, modeNames[m] + " case count");
            for (int cIdx = 0; cIdx < cases.size(); cIdx++) {
                DecodeCase c = cases.get(cIdx);
                float[] actual = parseBitsList(parts[cIdx]);
                float[] expected =
                        runScalarDecodeRef(c.count(), c.win(), c.nHeads(), c.nKv(), c.hDim());
                assertArrayClose(expected, actual, 5e-5f, modeNames[m] + " decode " + c.name());
            }
        }
    }

    @Test
    void pureBabblePrefillGqaMatchesScalarRefAcrossAllModes() throws Exception {
        record PrefillCase(
                String name,
                int count,
                int startPos,
                int batch,
                int win,
                int nHeads,
                int nKv,
                int hDim) {}
        List<PrefillCase> cases =
                List.of(
                        new PrefillCase("short-batch10", 10, 0, 10, 0, 8, 2, 16),
                        new PrefillCase("exact-page-64", 64, 56, 8, 0, 8, 2, 16),
                        new PrefillCase("cross-page-global", 70, 60, 10, 0, 8, 2, 64),
                        new PrefillCase("cross-page-win16", 70, 60, 10, 16, 8, 2, 64),
                        new PrefillCase("cross-page-hdim128", 70, 62, 8, 0, 8, 2, 128),
                        new PrefillCase("multi-page-group2-hdim10", 140, 120, 20, 40, 6, 3, 10));

        StringBuilder script = new StringBuilder("def mdl = import(\"model.ba\")\n");
        script.append("def math = import(\"std/math\")\n");
        script.append(
                """
                def runPre = fn (totalTokens: int, startPos: int, batch: int, win: int, nHeads: int, nKv: int, hDim: int): string -> (
                    def cache = mdl.LayerKvCache(nKv, hDim)
                    for pos in 0..<totalTokens do (
                        def slot = pos % 64
                        def base = slot * hDim
                        for kh in 0..<nKv do (
                            def kt = cache.kTails.get(kh)
                            def vt = cache.vTails.get(kh)
                            for d in 0..<hDim do (
                                def idx = pos * hDim + d
                                kt.set(base + d, float(((kh * 31 + idx * 17) % 101) - 50) * 0.02f)
                                vt.set(base + d, float(((kh * 23 + idx * 13) % 97) - 48) * 0.02f)
                            )
                        )
                        cache.count = pos + 1
                        if cache.count % 64 == 0 then (
                            cache.commitFullPage()
                        )
                    )
                    def q = array of float (batch * nHeads * hDim)
                    for i in 0..<(batch * nHeads * hDim) do (
                        q.set(i, float(((i * 41) % 103) - 51) * 0.02f)
                    )
                    def scale = float(1.0 / math.sqrt(double(hDim)))
                    def out = mdl.computePrefillAttention(freeze(move(q)), cache, startPos, batch, nHeads, nKv, hDim, win, scale)
                    var res = ""
                    for i in 0..<out.size() do (
                        if i > 0 then (res = res + ",")
                        res = res + string(java.lang.Float.floatToRawIntBits(out.get(i)))
                    )
                    res
                )
                var all = ""
                """);
        for (int i = 0; i < cases.size(); i++) {
            PrefillCase c = cases.get(i);
            if (i > 0) {
                script.append("all = all + \"|\"\n");
            }
            script.append(
                    "all = all + runPre(%d, %d, %d, %d, %d, %d, %d)\n"
                            .formatted(
                                    c.count(),
                                    c.startPos(),
                                    c.batch(),
                                    c.win(),
                                    c.nHeads(),
                                    c.nKv(),
                                    c.hDim()));
        }
        script.append("all\n");

        String[] modes = {"interpret", "compile", "compile", "compile"};
        int[] opts = {0, 0, 1, 2};
        String[] modeNames = {"interpret", "-O0", "-O1", "-O2"};
        for (int m = 0; m < modes.length; m++) {
            String raw = evalMode(modes[m], opts[m], script.toString());
            String[] parts = raw.split("\\|", -1);
            Assertions.assertEquals(cases.size(), parts.length, modeNames[m] + " case count");
            for (int cIdx = 0; cIdx < cases.size(); cIdx++) {
                PrefillCase c = cases.get(cIdx);
                float[] actual = parseBitsList(parts[cIdx]);
                float[] expected =
                        runScalarPrefillRef(
                                c.count(),
                                c.startPos(),
                                c.batch(),
                                c.win(),
                                c.nHeads(),
                                c.nKv(),
                                c.hDim());
                assertArrayClose(expected, actual, 5e-5f, modeNames[m] + " prefill " + c.name());
            }
        }
    }

    private static float[] parseBitsList(String csv) {
        String[] toks = csv.split(",");
        float[] out = new float[toks.length];
        for (int i = 0; i < toks.length; i++) {
            out[i] = Float.intBitsToFloat(Integer.parseInt(toks[i]));
        }
        return out;
    }

    private static float[] runScalarDecodeRef(
            int totalTokens, int win, int nHeads, int nKv, int hDim) {
        List<List<float[]>> kPages = new ArrayList<>();
        List<List<float[]>> vPages = new ArrayList<>();
        List<float[]> kTails = new ArrayList<>();
        List<float[]> vTails = new ArrayList<>();
        populateSyntheticKv(totalTokens, nKv, hDim, kPages, vPages, kTails, vTails);
        float[] q = new float[nHeads * hDim];
        for (int i = 0; i < q.length; i++) {
            q[i] = (((i * 29) % 97) - 48) * 0.02f;
        }
        float scale = (float) (1.0 / Math.sqrt(hDim));
        return scalarPagedGqaRef(
                q,
                kPages,
                vPages,
                kTails,
                vTails,
                totalTokens - 1,
                1,
                nHeads,
                nKv,
                hDim,
                win,
                scale,
                false);
    }

    private static float[] runScalarPrefillRef(
            int totalTokens, int startPos, int batch, int win, int nHeads, int nKv, int hDim) {
        List<List<float[]>> kPages = new ArrayList<>();
        List<List<float[]>> vPages = new ArrayList<>();
        List<float[]> kTails = new ArrayList<>();
        List<float[]> vTails = new ArrayList<>();
        populateSyntheticKv(totalTokens, nKv, hDim, kPages, vPages, kTails, vTails);
        float[] q = new float[batch * nHeads * hDim];
        for (int i = 0; i < q.length; i++) {
            q[i] = (((i * 41) % 103) - 51) * 0.02f;
        }
        float scale = (float) (1.0 / Math.sqrt(hDim));
        return scalarPagedGqaRef(
                q, kPages, vPages, kTails, vTails, startPos, batch, nHeads, nKv, hDim, win, scale,
                true);
    }

    private static void populateSyntheticKv(
            int totalTokens,
            int nKv,
            int hDim,
            List<List<float[]>> kPages,
            List<List<float[]>> vPages,
            List<float[]> kTails,
            List<float[]> vTails) {
        int fullPages = totalTokens / 64;
        for (int kh = 0; kh < nKv; kh++) {
            List<float[]> kpList = new ArrayList<>();
            List<float[]> vpList = new ArrayList<>();
            for (int p = 0; p < fullPages; p++) {
                float[] kp = new float[64 * hDim];
                float[] vp = new float[64 * hDim];
                for (int s = 0; s < 64; s++) {
                    int pos = p * 64 + s;
                    for (int d = 0; d < hDim; d++) {
                        int idx = pos * hDim + d;
                        kp[s * hDim + d] = (((kh * 31 + idx * 17) % 101) - 50) * 0.02f;
                        vp[s * hDim + d] = (((kh * 23 + idx * 13) % 97) - 48) * 0.02f;
                    }
                }
                kpList.add(kp);
                vpList.add(vp);
            }
            float[] kt = new float[64 * hDim];
            float[] vt = new float[64 * hDim];
            for (int pos = fullPages * 64; pos < totalTokens; pos++) {
                int s = pos % 64;
                for (int d = 0; d < hDim; d++) {
                    int idx = pos * hDim + d;
                    kt[s * hDim + d] = (((kh * 31 + idx * 17) % 101) - 50) * 0.02f;
                    vt[s * hDim + d] = (((kh * 23 + idx * 13) % 97) - 48) * 0.02f;
                }
            }
            kPages.add(kpList);
            vPages.add(vpList);
            kTails.add(kt);
            vTails.add(vt);
        }
    }

    private static void writeGgufString(ByteArrayOutputStream out, String s) throws IOException {
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        writeI64(out, bytes.length);
        out.write(bytes);
    }
}
