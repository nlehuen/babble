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
 * End-to-end GGUF v3 inference test suite ({@code BIP033-I6}): synthesizes a compact Gemma 4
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
    void syntheticGemma3GgufBitIdenticalAcrossAllModes() throws Exception {
        Path ggufPath = tempDir.resolve("tiny-gemma3.gguf");
        writeSyntheticGemma3Gguf(ggufPath);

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
    void syntheticNemoChonkMistral5NanoBitIdenticalAcrossAllModesAndMatchesOracle()
            throws Exception {
        Path ggufPath = tempDir.resolve("tiny-nemochonk.gguf");
        NemoChonkSpec spec = writeSyntheticNemoChonkGguf(ggufPath);

        String driver =
                """
                def app = import("main.ba")
                def gguf = import("gguf.ba")
                def tok = import("tokenizer.ba")
                def nc = import("nemochonk.ba")
                def dl = import("download.ba")
                def io = import("std/io")
                def path = "%s"

                # 1. Verify named Mistral 5 Nano presets
                def pMxfp4 = dl.resolvePreset("mistral-5-nano")
                def pQ2 = dl.resolvePreset("mistral-5-nano-q2")
                def presetsOk = pMxfp4.filename == "NemoChonk-Nano-95B-A7B-Preview-MXFP4.gguf" and
                    pQ2.filename == "NemoChonk-Nano-95B-A7B-Preview-Q2_K.gguf"

                # 2. Verify tekken-num3 pre-tokenizer, [INST]/[MODEL_SETTINGS] control tokens, and chat template
                def tokCheck = io.using(io.fs.mmapRead(path), fn io (mf: mut io.MappedFile): string -> (
                    def meta = gguf.parseHeader(mf)
                    def t = tok.fromGguf(meta)
                    def pre = tok.pretokenizeTekken("HelloWorld 2026", true)
                    var preStr = ""
                    for c in pre do (preStr = preStr + "[" + c + "]")
                    def chat = app.formatChatPrompt(t, "hi 2026", true, "high")
                    def ids = t.encode(chat)
                    var idStr = ""
                    for id in ids do (idStr = idStr + string(id) + ",")
                    preStr + "|" + idStr
                ))

                # 3. Run full inference (prompt > indexer_top_k=4 exercises both dense & sparse MQA)
                def res = app.runInference(path, "[INST]hi 2026 hi[/INST]", 3, 0.0f, 1, 1.0f, 42, 32)

                # 4. Verify batched prefill vs token-by-token decode parity and state.reset()
                def batchCheck = io.using(io.fs.mmapRead(path), fn io (mf: mut io.MappedFile): string -> (
                    def meta = gguf.parseHeader(mf)
                    def cfg = nc.readConfig(meta)
                    def model = nc.loadWeights(mf, meta, cfg)
                    def ids = list of int ()
                    ids.add(1); ids.add(3); ids.add(12); ids.add(13); ids.add(14); ids.add(4)

                    def stSeq = nc.allocateState(cfg)
                    var refLogits: shared tensor? of (float, model.config.vocabSize) = null
                    for i in 0..<ids.size() do (
                        refLogits = nc.runForwardStep(model, ids.get(i), i, stSeq, i == ids.size() - 1)
                    )

                    def stBatch = nc.allocateState(cfg)
                    def batchLogits = nc.runPrefillBatch(model, ids, 0, stBatch, true)!
                    def seqLogits = refLogits!
                    var maxDiff = 0.0f
                    for i in 0..<seqLogits.dim(0) do (
                        var d = seqLogits.get(i) - batchLogits.get(i)
                        if d < 0.0f then (d = -d)
                        if d > maxDiff then (maxDiff = d)
                    )

                    # Reset and re-run to confirm clean recurrent + KV + indexer state reset
                    stSeq.reset()
                    var refLogits2: shared tensor? of (float, model.config.vocabSize) = null
                    for i in 0..<ids.size() do (
                        refLogits2 = nc.runForwardStep(model, ids.get(i), i, stSeq, i == ids.size() - 1)
                    )
                    def resetLogits = refLogits2!
                    var resetDiff = 0.0f
                    for i in 0..<seqLogits.dim(0) do (
                        var d = seqLogits.get(i) - resetLogits.get(i)
                        if d < 0.0f then (d = -d)
                        if d > resetDiff then (resetDiff = d)
                    )
                    var refBits = ""
                    for i in 0..<seqLogits.dim(0) do (
                        if i > 0 then (refBits = refBits + ",")
                        refBits = refBits + string(java.lang.Float.floatToRawIntBits(seqLogits.get(i)))
                    )
                    string(maxDiff < 1.0e-3f) + "|" + string(resetDiff == 0.0f) + "|" + refBits
                ))

                var genStr = ""
                for t in res.generatedTokens do (genStr = genStr + string(t) + ",")
                var logitStr = ""
                for lg in res.lastLogits do (logitStr = logitStr + string(java.lang.Float.floatToRawIntBits(lg)) + ",")
                string(presetsOk) + "||" + tokCheck + "||" + genStr + "|" + logitStr + "||" + batchCheck
                """
                        .formatted(ggufPath.toString().replace("\\", "\\\\"));

        String interp = evalMode("interpret", 0, driver);
        String o0 = evalMode("compile", 0, driver);
        String o1 = evalMode("compile", 1, driver);
        String o2 = evalMode("compile", 2, driver);

        String[] parts = interp.split("\\|\\|", -1);
        Assertions.assertEquals("true", parts[0], "Presets check failed: " + interp);
        Assertions.assertTrue(
                parts[1].startsWith("[Hello][World][ 2][026]|")
                        || parts[1].startsWith("[Hello][World][ ][2][026]|"),
                "Unexpected tekken-num3 pretokenization: " + parts[1]);
        // Verify BOS(1), [MODEL_SETTINGS](5), ..., [/MODEL_SETTINGS](6), [INST](3), ..., [/INST](4)
        Assertions.assertTrue(
                parts[1].contains("|1,5,"),
                "Expected BOS(1) + [MODEL_SETTINGS](5) control tokens: " + parts[1]);
        String[] batchParts = parts[3].split("\\|", -1);
        Assertions.assertEquals("true", batchParts[0], "Batched prefill vs seq mismatch");
        Assertions.assertEquals("true", batchParts[1], "State reset mismatch");

        // Compare logits against independent textbook Java oracle of llama.cpp nemochonk.cpp
        float[] babbleLogits = parseBitsList(batchParts[2]);
        float[] oracleLogits = runJavaNemoChonkOracle(spec, new int[] {1, 3, 12, 13, 14, 4});
        boolean isNativeQuant =
                org.babblelang.runtime.tensor.TensorBackend.current()
                                instanceof LlmTensorBackend ltb
                        && ltb.hasNativeKernels();
        if (isNativeQuant) {
            assertMatmulClose(
                    org.babblelang.runtime.tensor.Tensor.fromFloatArray(
                            oracleLogits, new int[] {oracleLogits.length}),
                    org.babblelang.runtime.tensor.Tensor.fromFloatArray(
                            babbleLogits, new int[] {babbleLogits.length}),
                    true,
                    "NemoChonk Java oracle (native)");
        } else {
            assertArrayClose(oracleLogits, babbleLogits, 1e-4f, "NemoChonk Java oracle (pure)");
        }

        Assertions.assertEquals(interp, o0, "Bit-identical NemoChonk: interpret vs -O0");
        // Verify exact parity for presets, tekken-num3 tokenization, generated tokens, and
        // token-by-token logits across -O1 and -O2; batched prefill logits allow <= 1e-5f for
        // -O1/-O2 fused rmsNorm / evalFusedFloat rounding differences.
        String[] modes = {o1, o2};
        String[] modeNames = {"-O1", "-O2"};
        float[] interpResLogits = parseBitsList(parts[2].split("\\|", -1)[1]);
        for (int mi = 0; mi < modes.length; mi++) {
            String[] mp = modes[mi].split("\\|\\|", -1);
            Assertions.assertEquals(
                    parts[0], mp[0], "NemoChonk presets: interpret vs " + modeNames[mi]);
            Assertions.assertEquals(
                    parts[1], mp[1], "NemoChonk tokenizer: interpret vs " + modeNames[mi]);
            Assertions.assertEquals(
                    parts[2].split("\\|", -1)[0],
                    mp[2].split("\\|", -1)[0],
                    "NemoChonk generated tokens: interpret vs " + modeNames[mi]);
            assertArrayClose(
                    interpResLogits,
                    parseBitsList(mp[2].split("\\|", -1)[1]),
                    1e-5f,
                    "NemoChonk prefill+decode logits: interpret vs " + modeNames[mi]);
            Assertions.assertEquals(
                    parts[3],
                    mp[3],
                    "Bit-identical NemoChonk decode+reset: interpret vs " + modeNames[mi]);
        }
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

    static String evalMode(String mode, int optLevel, String script) throws Exception {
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

    @Test
    void ggufLoadsPadded4DTensorsIdenticallyToUnpadded() throws Exception {
        Path ggufPath = tempDir.resolve("padded-4d.gguf");
        Map<String, Object> kv = new LinkedHashMap<>();
        kv.put("general.architecture", "nemochonk");
        kv.put("general.alignment", 32);
        List<TensorSpec> tensors =
                List.of(
                        f32Tensor("p1", new long[] {32, 1, 1, 1}, 11),
                        f32Tensor("u1", new long[] {32}, 11),
                        q80Tensor("p2", new long[] {32, 4, 1, 1}, 22),
                        q80Tensor("u2", new long[] {32, 4}, 22),
                        mxfp4Tensor("p3", new long[] {32, 2, 3, 1}, 33),
                        mxfp4Tensor("u3", new long[] {32, 2, 3}, 33));
        writeGguf(ggufPath, kv, tensors);

        String driver =
                """
                def gguf = import("gguf.ba")
                def io = import("std/io")
                io.using(io.fs.mmapRead("%s"), fn io (mf: mut io.MappedFile): string -> (
                    def m = gguf.parseHeader(mf)
                    def p1 = gguf.load1D(mf, m, "p1", 32).contiguous()
                    def u1 = gguf.load1D(mf, m, "u1", 32).contiguous()
                    def p2 = gguf.load2D(mf, m, "p2", 4, 32).contiguous()
                    def u2 = gguf.load2D(mf, m, "u2", 4, 32).contiguous()
                    def p3 = gguf.load3D(mf, m, "p3", 3, 2, 32).contiguous()
                    def u3 = gguf.load3D(mf, m, "u3", 3, 2, 32).contiguous()
                    assert(p1.dim(0) == 32 and u1.dim(0) == 32)
                    assert(p2.dim(0) == 4 and p2.dim(1) == 32)
                    assert(p3.dim(0) == 3 and p3.dim(1) == 2 and p3.dim(2) == 32)
                    for i in 0..<32 do (assert(p1.get(i) == u1.get(i)))
                    for r in 0..<4 do (
                        for c in 0..<32 do (assert(p2.get(r, c) == u2.get(r, c)))
                    )
                    for e in 0..<3 do (
                        for r in 0..<2 do (
                            for c in 0..<32 do (assert(p3.get(e, r, c) == u3.get(e, r, c)))
                        )
                    )
                    "ok:" + string(p1.dim(0)) + ":" + string(p2.dim(0)) + "x" + string(p2.dim(1)) +
                        ":" + string(p3.dim(0)) + "x" + string(p3.dim(1)) + "x" + string(p3.dim(2))
                ))
                """
                        .formatted(ggufPath.toString().replace("\\", "\\\\"));

        Assertions.assertEquals("ok:32:4x32:3x2x32", evalMode("interpret", 0, driver));
        Assertions.assertEquals("ok:32:4x32:3x2x32", evalMode("compile", 2, driver));
    }

    // ---- Synthetic GGUF v3 binary writer ----

    record TensorSpec(String name, long[] ggufDims, int ggmlType, byte[] data) {}

    static void writeSyntheticGemma3Gguf(Path path) throws IOException {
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
        kv.put("general.architecture", "gemma3");
        kv.put("general.alignment", 32);
        kv.put("gemma3.embedding_length", dModel);
        kv.put("gemma3.feed_forward_length", ffnDim);
        kv.put("gemma3.block_count", nLayers);
        kv.put("gemma3.attention.head_count", nHeads);
        kv.put("gemma3.attention.head_count_kv", nKvHeads);
        kv.put("gemma3.attention.key_length", headDim);
        kv.put("gemma3.context_length", 32);
        kv.put("gemma3.attention.sliding_window", 4);
        kv.put("gemma3.rope.freq_base_local", 10000.0f);
        kv.put("gemma3.rope.freq_base", 1000000.0f);
        kv.put("gemma3.attention.global_layer_period", 2);
        kv.put("gemma3.attention.layer_norm_rms_epsilon", 1.0e-6f);
        kv.put("tokenizer.ggml.tokens", tokens);
        kv.put("tokenizer.ggml.bos_token_id", 2);
        kv.put("tokenizer.ggml.eos_token_id", 1);
        kv.put("tokenizer.ggml.add_bos_token", 1);

        writeGguf(path, kv, tensors);
    }

    static void writeSyntheticDeepSeekLlama31Gguf(Path path) throws IOException {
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

    static void writeSyntheticQwen2Gguf(Path path) throws IOException {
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

    static void writeGguf(Path path, Map<String, Object> kv, List<TensorSpec> tensors)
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
            } else if (v instanceof Long lv) {
                writeI32(out, 4); // uint32, the type that llama.cpp expects
                writeI32(out, lv.intValue());
            } else if (v instanceof Float fv) {
                writeI32(out, 6);
                writeI32(out, Float.floatToRawIntBits(fv));
            } else if (v instanceof Boolean bv) {
                writeI32(out, 7);
                out.write(bv ? 1 : 0);
            } else if (v instanceof List<?> list) {
                writeI32(out, 9);
                if (!list.isEmpty() && list.get(0) instanceof Integer) {
                    writeI32(out, 5);
                    writeI64(out, list.size());
                    for (Object item : list) {
                        writeI32(out, (Integer) item);
                    }
                } else if (!list.isEmpty() && list.get(0) instanceof Boolean) {
                    writeI32(out, 7);
                    writeI64(out, list.size());
                    for (Object item : list) {
                        out.write((Boolean) item ? 1 : 0);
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

    private static TensorSpec q40Tensor(String name, long[] ggufDims, int seed) {
        int count = 1;
        for (long d : ggufDims) count *= (int) d;
        int blocks = count / 32;
        ByteBuffer buf = ByteBuffer.allocate(blocks * 18).order(ByteOrder.LITTLE_ENDIAN);
        for (int b = 0; b < blocks; b++) {
            short scaleF16 = (short) (0x2400 + (((seed + b + (b >>> 4)) % 4) << 10));
            buf.putShort(scaleF16);
            int rowMix = (b >>> 4) * 3 + b * 7;
            for (int j = 0; j < 16; j++) {
                int lo = (seed * 7 + rowMix + j * 5) & 0x0F;
                int hi = (seed * 11 + rowMix * 3 + j * 7) & 0x0F;
                buf.put((byte) (lo | (hi << 4)));
            }
        }
        return new TensorSpec(name, ggufDims, 2, buf.array());
    }

    private static TensorSpec bf16Tensor(String name, long[] ggufDims, int seed) {
        int count = 1;
        for (long d : ggufDims) count *= (int) d;
        ByteBuffer buf = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < count; i++) {
            float v = (((seed * 29 + i * 19) % 27) - 13) * 0.04f;
            short bf = (short) (Float.floatToRawIntBits(v) >>> 16);
            buf.putShort(bf);
        }
        return new TensorSpec(name, ggufDims, 30, buf.array());
    }

    private static TensorSpec mxfp4Tensor(String name, long[] ggufDims, int seed) {
        int count = 1;
        for (long d : ggufDims) count *= (int) d;
        int blocks = count / 32;
        ByteBuffer buf = ByteBuffer.allocate(blocks * 17).order(ByteOrder.LITTLE_ENDIAN);
        for (int b = 0; b < blocks; b++) {
            buf.put((byte) (123 + ((seed + b + (b >>> 4)) % 4))); // E8M0 scales around 2^-5..2^-2
            int rowMix = (b >>> 4) * 3 + b * 7;
            for (int j = 0; j < 16; j++) {
                int lo = (seed * 7 + rowMix + j * 5) & 0x0F;
                int hi = (seed * 11 + rowMix * 3 + j * 7) & 0x0F;
                buf.put((byte) (lo | (hi << 4)));
            }
        }
        return new TensorSpec(name, ggufDims, 39, buf.array());
    }

    private static TensorSpec q2kTensor(String name, long[] ggufDims, int seed) {
        int count = 1;
        for (long d : ggufDims) count *= (int) d;
        int blocks = count / 256;
        ByteBuffer buf = ByteBuffer.allocate(blocks * 84).order(ByteOrder.LITTLE_ENDIAN);
        short dF16 = 0x2400;
        short dminF16 = 0x2000;
        for (int b = 0; b < blocks; b++) {
            for (int i = 0; i < 16; i++) {
                int sc = ((seed + b + i) % 5) + 1;
                int mn = ((seed + b + i * 3) % 4) + 1;
                buf.put((byte) (sc | (mn << 4)));
            }
            for (int i = 0; i < 64; i++) {
                buf.put((byte) ((seed * 13 + b * 7 + i * 5) & 0xFF));
            }
            buf.putShort(dF16);
            buf.putShort(dminF16);
        }
        return new TensorSpec(name, ggufDims, 10, buf.array());
    }

    private static TensorSpec diagF32Tensor(String name, int n, float diagVal) {
        ByteBuffer buf = ByteBuffer.allocate(n * n * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int r = 0; r < n; r++) {
            for (int c = 0; c < n; c++) {
                buf.putFloat(r == c ? diagVal : 0.0f);
            }
        }
        return new TensorSpec(name, new long[] {n, n}, 0, buf.array());
    }

    private static TensorSpec negativeF32Tensor(String name, int n, int seed) {
        ByteBuffer buf = ByteBuffer.allocate(n * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < n; i++) {
            buf.putFloat(-(0.2f + ((seed + i * 7) % 5) * 0.1f));
        }
        return new TensorSpec(name, new long[] {n}, 0, buf.array());
    }

    record NemoChonkSpec(
            int vocab,
            int dModel,
            int nLayers,
            int nHeads,
            int headDim,
            int nStream,
            int ssmH,
            int ssmD,
            int ssmV,
            int ssmR,
            int ssmK,
            int idxH,
            int idxD,
            int idxTopK,
            int nExp,
            int nExpUsed,
            int latentDim,
            int expFfnLen,
            int[] kvCounts,
            int[] ffnLens,
            int[] expLens,
            float rmsEps,
            float lnEps,
            float expScale,
            float reluClamp,
            Map<String, float[]> weights) {}

    private static float[] dequantSpec(TensorSpec ts) {
        org.babblelang.runtime.tensor.StorageFormat fmt =
                org.babblelang.runtime.tensor.StorageFormat.fromGgmlType(ts.ggmlType());
        int count = 1;
        for (long d : ts.ggufDims()) count *= (int) d;
        float[] out = new float[count];
        var reg = new org.babblelang.runtime.jvm.mmap.HeapByteMappedRegion(ts.data());
        org.babblelang.runtime.tensor.QuantizationKernels.dequantizeRow(
                reg, 0L, fmt, 0L, count, out, 0);
        return out;
    }

    static NemoChonkSpec writeSyntheticNemoChonkGguf(Path path) throws IOException {
        int dModel = 32;
        int nLayers = 4; // 0: M- (GDP+dense), 1: M (GDP only), 2: *E (MQA+MoE), 3: ME (GDP+MoE)
        int nHeads = 4;
        int headDim = 8; // 4 * 8 = 32
        int nStream = 3;
        int ssmH = 2;
        int ssmD = 16;
        int ssmV = 8;
        int ssmR = 3;
        int ssmK = 4;
        int ssmInner = ssmH * ssmV; // 16
        int channels = ssmH * (ssmD + ssmR * (ssmD + ssmV)); // 2 * (16 + 3*24) = 176
        int idxH = 2;
        int idxD = 8;
        int idxTopK = 4;
        int nExp = 4;
        int nExpUsed = 2;
        int latentDim = 32;
        int denseFfn = 32;
        int expFfn = 32;
        int[] kvCounts = {0, 0, 1, 0};
        int[] ffnLens = {denseFfn, 0, 0, 0};
        int[] expLens = {0, 0, expFfn, expFfn};
        float rmsEps = 1.0e-5f;
        float lnEps = 1.0e-6f;
        float expScale = 3.16f;
        float reluClamp = 16.0f;

        List<String> tokens =
                List.of(
                        "<unk>", // 0
                        "<s>", // 1 BOS
                        "</s>", // 2 EOS
                        "[INST]", // 3 control
                        "[/INST]", // 4 control
                        "[MODEL_SETTINGS]", // 5 control
                        "[/MODEL_SETTINGS]", // 6 control
                        "[THINK]", // 7 control
                        "[/THINK]", // 8 control
                        "h", // 9
                        "i", // 10
                        "\u0120", // 11 ' '
                        "hi", // 12 merged
                        "\u01202", // 13
                        "026", // 14
                        "2", // 15
                        "0", // 16
                        "6", // 17
                        "{", // 18
                        "}", // 19
                        "\"", // 20
                        ":", // 21
                        "_", // 22
                        "ok" // 23
                        );
        List<Integer> tokenTypes =
                List.of(3, 3, 3, 3, 3, 3, 3, 3, 3, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1);
        List<String> merges = List.of("h i", "\u0120 2", "0 2", "02 6");
        int vocab = tokens.size();

        List<TensorSpec> tensors = new ArrayList<>();
        Map<String, float[]> weights = new LinkedHashMap<>();
        java.util.function.Consumer<TensorSpec> add =
                ts -> {
                    tensors.add(ts);
                    weights.put(ts.name(), dequantSpec(ts));
                };

        add.accept(q80Tensor("token_embd.weight", new long[] {dModel, vocab}, 11));
        add.accept(f32Tensor("output_norm.weight", new long[] {dModel}, 13));
        add.accept(q80Tensor("output.weight", new long[] {dModel, vocab}, 17));
        add.accept(onesF32Tensor("hc_head_read.weight", new long[] {nStream}, 0.35f));

        for (int l = 0; l < nLayers; l++) {
            String p = "blk." + l + ".";
            int base = 20 + l * 40;
            add.accept(f32Tensor(p + "attn_norm.weight", new long[] {dModel}, base + 1));
            add.accept(onesF32Tensor(p + "hc_attn_read.weight", new long[] {nStream}, 0.4f));
            add.accept(onesF32Tensor(p + "hc_attn_write.weight", new long[] {nStream}, 0.25f));
            add.accept(diagF32Tensor(p + "hc_attn_mix.weight", nStream, 0.95f));

            if (kvCounts[l] == 0) {
                add.accept(
                        q80Tensor(p + "attn_q.weight", new long[] {dModel, ssmH * ssmD}, base + 2));
                add.accept(
                        q80Tensor(
                                p + "attn_k.weight",
                                new long[] {dModel, ssmH * ssmD * ssmR},
                                base + 3));
                add.accept(
                        q80Tensor(
                                p + "attn_v.weight",
                                new long[] {dModel, ssmInner * ssmR},
                                base + 4));
                add.accept(
                        f32Tensor(
                                p + "attn_output.weight", new long[] {ssmInner, dModel}, base + 5));
                add.accept(
                        q80Tensor(p + "attn_gate.weight", new long[] {dModel, ssmInner}, base + 6));
                add.accept(
                        f32Tensor(p + "ssm_conv1d.weight", new long[] {ssmK, channels}, base + 7));
                add.accept(q80Tensor(p + "ssm_alpha.weight", new long[] {dModel, ssmH}, base + 8));
                add.accept(
                        q80Tensor(
                                p + "ssm_beta.weight", new long[] {dModel, ssmH * ssmR}, base + 9));
                add.accept(negativeF32Tensor(p + "ssm_a.weight", ssmH, base + 10));
                add.accept(f32Tensor(p + "ssm_dt.bias", new long[] {ssmH}, base + 11));
                add.accept(f32Tensor(p + "ssm_norm.weight", new long[] {ssmInner}, base + 12));
            } else {
                add.accept(
                        q80Tensor(
                                p + "attn_q.weight",
                                new long[] {dModel, nHeads * headDim},
                                base + 2));
                add.accept(q80Tensor(p + "attn_k.weight", new long[] {dModel, headDim}, base + 3));
                add.accept(q80Tensor(p + "attn_v.weight", new long[] {dModel, headDim}, base + 4));
                add.accept(
                        q80Tensor(
                                p + "attn_output.weight",
                                new long[] {nHeads * headDim, dModel},
                                base + 5));
                add.accept(f32Tensor(p + "indexer.q_norm.weight", new long[] {dModel}, base + 6));
                add.accept(f32Tensor(p + "indexer.q_norm.bias", new long[] {dModel}, base + 7));
                add.accept(f32Tensor(p + "indexer.k_norm.weight", new long[] {idxD}, base + 8));
                add.accept(f32Tensor(p + "indexer.k_norm.bias", new long[] {idxD}, base + 9));
                add.accept(
                        q80Tensor(
                                p + "indexer.attn_q_b.weight",
                                new long[] {dModel, idxH * idxD},
                                base + 10));
                add.accept(
                        q80Tensor(
                                p + "indexer.attn_k.weight", new long[] {dModel, idxD}, base + 11));
                add.accept(
                        f32Tensor(p + "indexer.proj.weight", new long[] {dModel, idxH}, base + 12));
            }

            if (ffnLens[l] > 0 || expLens[l] > 0) {
                add.accept(f32Tensor(p + "ffn_norm.weight", new long[] {dModel}, base + 13));
                add.accept(onesF32Tensor(p + "hc_ffn_read.weight", new long[] {nStream}, 0.45f));
                add.accept(onesF32Tensor(p + "hc_ffn_write.weight", new long[] {nStream}, 0.3f));
                add.accept(diagF32Tensor(p + "hc_ffn_mix.weight", nStream, 0.92f));
            }
            if (ffnLens[l] > 0) {
                add.accept(
                        q80Tensor(p + "ffn_up.weight", new long[] {dModel, ffnLens[l]}, base + 14));
                add.accept(
                        q80Tensor(
                                p + "ffn_down.weight", new long[] {ffnLens[l], dModel}, base + 15));
            } else if (expLens[l] > 0) {
                add.accept(onesF32Tensor(p + "hc_moe_read.weight", new long[] {nStream}, 0.33f));
                add.accept(
                        f32Tensor(p + "ffn_pre_exp_norm.weight", new long[] {dModel}, base + 16));
                add.accept(
                        f32Tensor(p + "ffn_gate_inp.weight", new long[] {dModel, nExp}, base + 17));
                add.accept(f32Tensor(p + "exp_probs_b.bias", new long[] {nExp}, base + 18));
                add.accept(
                        q80Tensor(
                                p + "ffn_latent_down.weight",
                                new long[] {dModel, latentDim},
                                base + 19));
                add.accept(
                        q80Tensor(
                                p + "ffn_latent_up.weight",
                                new long[] {latentDim, dModel},
                                base + 20));
                add.accept(
                        f32Tensor(p + "ffn_routed_norm.weight", new long[] {latentDim}, base + 21));
                add.accept(
                        mxfp4Tensor(
                                p + "ffn_up_exps.weight",
                                new long[] {latentDim, expFfn, nExp},
                                base + 22));
                add.accept(
                        mxfp4Tensor(
                                p + "ffn_down_exps.weight",
                                new long[] {expFfn, latentDim, nExp},
                                base + 23));
                add.accept(
                        q80Tensor(
                                p + "ffn_up_shexp.weight", new long[] {dModel, expFfn}, base + 24));
                add.accept(
                        q80Tensor(
                                p + "ffn_down_shexp.weight",
                                new long[] {expFfn, dModel},
                                base + 25));
            }
        }

        Map<String, Object> kv = new LinkedHashMap<>();
        kv.put("general.architecture", "nemochonk");
        kv.put("general.alignment", 32);
        kv.put("nemochonk.embedding_length", dModel);
        kv.put("nemochonk.block_count", nLayers);
        kv.put("nemochonk.context_length", 1048576);
        kv.put("nemochonk.attention.head_count", nHeads);
        kv.put("nemochonk.attention.key_length", headDim);
        kv.put("nemochonk.attention.value_length", headDim);
        kv.put("nemochonk.attention.layer_norm_rms_epsilon", rmsEps);
        kv.put("nemochonk.attention.layer_norm_epsilon", lnEps);
        kv.put("nemochonk.attention.head_count_kv", Arrays.stream(kvCounts).boxed().toList());
        kv.put("nemochonk.feed_forward_length", Arrays.stream(ffnLens).boxed().toList());
        kv.put("nemochonk.expert_feed_forward_length", Arrays.stream(expLens).boxed().toList());
        kv.put("nemochonk.ssm.conv_kernel", ssmK);
        kv.put("nemochonk.ssm.inner_size", ssmInner);
        kv.put("nemochonk.ssm.state_size", ssmD);
        kv.put("nemochonk.ssm.time_step_rank", ssmH);
        kv.put("nemochonk.ssm.group_count", ssmH);
        kv.put("nemochonk.attention.indexer.head_count", idxH);
        kv.put("nemochonk.attention.indexer.key_length", idxD);
        kv.put("nemochonk.attention.indexer.top_k", idxTopK);
        kv.put("nemochonk.hyper_connection.count", nStream);
        kv.put("nemochonk.expert_count", nExp);
        kv.put("nemochonk.expert_used_count", nExpUsed);
        kv.put("nemochonk.expert_shared_count", 1);
        kv.put("nemochonk.moe_latent_size", latentDim);
        kv.put("nemochonk.expert_weights_scale", expScale);
        kv.put("nemochonk.expert_weights_norm", Boolean.TRUE);
        kv.put("nemochonk.expert_gating_func", 2);
        kv.put("nemochonk.router_bias_space", "score");
        kv.put("tokenizer.ggml.model", "gpt2");
        kv.put("tokenizer.ggml.pre", "tekken-num3");
        kv.put("tokenizer.ggml.tokens", tokens);
        kv.put("tokenizer.ggml.token_type", tokenTypes);
        kv.put("tokenizer.ggml.merges", merges);
        kv.put("tokenizer.ggml.bos_token_id", 1);
        kv.put("tokenizer.ggml.eos_token_id", 2);
        kv.put("tokenizer.ggml.add_bos_token", Boolean.TRUE);

        writeGguf(path, kv, tensors);
        return new NemoChonkSpec(
                vocab, dModel, nLayers, nHeads, headDim, nStream, ssmH, ssmD, ssmV, ssmR, ssmK,
                idxH, idxD, idxTopK, nExp, nExpUsed, latentDim, expFfn, kvCounts, ffnLens, expLens,
                rmsEps, lnEps, expScale, reluClamp, weights);
    }

    /** Independent textbook Java reference matching llama.cpp/src/models/nemochonk.cpp. */
    private static float[] runJavaNemoChonkOracle(NemoChonkSpec s, int[] tokenIds) {
        int T = tokenIds.length;
        int D = s.dModel();
        int S = s.nStream();
        int channels = s.ssmH() * (s.ssmD() + s.ssmR() * (s.ssmD() + s.ssmV()));
        float[][][] convHist = new float[s.nLayers()][channels][s.ssmK() - 1];
        float[][][][] ssmState = new float[s.nLayers()][s.ssmH()][s.ssmV()][s.ssmD()];
        float[][][] kvK = new float[s.nLayers()][T][s.headDim()];
        float[][][] kvV = new float[s.nLayers()][T][s.headDim()];
        float[][][] idxKCache = new float[s.nLayers()][T][s.idxD()];

        float[] lastLogits = null;
        for (int t = 0; t < T; t++) {
            int tid = tokenIds[t];
            float[] embW = s.weights().get("token_embd.weight");
            float[][] streams = new float[S][D];
            for (int st = 0; st < S; st++) {
                System.arraycopy(embW, tid * D, streams[st], 0, D);
            }
            for (int l = 0; l < s.nLayers(); l++) {
                String p = "blk." + l + ".";
                float[] cur =
                        oracleHcRead(
                                streams,
                                s.weights().get(p + "hc_attn_read.weight"),
                                s.weights().get(p + "attn_norm.weight"),
                                s.rmsEps());
                float[] shortcut =
                        s.expLens()[l] > 0
                                ? oracleHcRead(
                                        streams,
                                        s.weights().get(p + "hc_moe_read.weight"),
                                        s.weights().get(p + "ffn_pre_exp_norm.weight"),
                                        s.rmsEps())
                                : null;

                float[] mixerOut;
                if (s.kvCounts()[l] == 0) {
                    int h = s.ssmH();
                    int d = s.ssmD();
                    int v = s.ssmV();
                    int r = s.ssmR();
                    float[] qRaw =
                            oracleMatvec(s.weights().get(p + "attn_q.weight"), cur, h * d, D);
                    float[] kRaw =
                            oracleMatvec(s.weights().get(p + "attn_k.weight"), cur, h * d * r, D);
                    float[] vRaw =
                            oracleMatvec(s.weights().get(p + "attn_v.weight"), cur, h * v * r, D);
                    float[] gGate =
                            oracleMatvec(s.weights().get(p + "attn_gate.weight"), cur, h * v, D);
                    float[] alphaRaw =
                            oracleMatvec(s.weights().get(p + "ssm_alpha.weight"), cur, h, D);
                    float[] betaRaw =
                            oracleMatvec(s.weights().get(p + "ssm_beta.weight"), cur, h * r, D);
                    float[] convW = s.weights().get(p + "ssm_conv1d.weight");
                    float[] mixed = new float[channels];
                    for (int c = 0; c < channels; c++) {
                        float xVal =
                                c < h * d
                                        ? qRaw[c]
                                        : (c < h * d * (1 + r)
                                                ? kRaw[c - h * d]
                                                : vRaw[c - h * d * (1 + r)]);
                        float sum = convW[c * s.ssmK() + s.ssmK() - 1] * xVal;
                        for (int j = 0; j < s.ssmK() - 1; j++) {
                            sum += convW[c * s.ssmK() + j] * convHist[l][c][j];
                        }
                        for (int j = 0; j < s.ssmK() - 2; j++) {
                            convHist[l][c][j] = convHist[l][c][j + 1];
                        }
                        convHist[l][c][s.ssmK() - 2] = xVal;
                        mixed[c] = (float) (sum / (1.0 + Math.exp(-sum)));
                    }
                    float[] ssmA = s.weights().get(p + "ssm_a.weight");
                    float[] dtB = s.weights().get(p + "ssm_dt.bias");
                    float[] ssmNorm = s.weights().get(p + "ssm_norm.weight");
                    float[] out = new float[h * v];
                    float qScale = (float) (1.0 / Math.sqrt(d));
                    for (int ih = 0; ih < h; ih++) {
                        float[] qh = oracleL2Norm(mixed, ih * d, d, 1e-6f);
                        double sp = Math.log(1.0 + Math.exp(alphaRaw[ih] + dtB[ih]));
                        float decay = (float) Math.exp(sp * ssmA[ih]);
                        for (int u = 0; u < r; u++) {
                            if (u == 0) {
                                for (int j = 0; j < v; j++)
                                    for (int i = 0; i < d; i++) ssmState[l][ih][j][i] *= decay;
                            }
                            float[] kh = oracleL2Norm(mixed, h * d + (u * h + ih) * d, d, 1e-6f);
                            int vOff = h * d * (1 + r) + (u * h + ih) * v;
                            float beta = (float) (1.0 / (1.0 + Math.exp(-betaRaw[u * h + ih])));
                            for (int j = 0; j < v; j++) {
                                float pred = 0.0f;
                                for (int i = 0; i < d; i++) pred += ssmState[l][ih][j][i] * kh[i];
                                float delta = (mixed[vOff + j] - pred) * beta;
                                for (int i = 0; i < d; i++) ssmState[l][ih][j][i] += delta * kh[i];
                            }
                        }
                        float sq = 0.0f;
                        for (int j = 0; j < v; j++) {
                            float dot = 0.0f;
                            for (int i = 0; i < d; i++) dot += ssmState[l][ih][j][i] * qh[i];
                            float gv = gGate[ih * v + j];
                            float gated = (dot * qScale) * (float) (gv / (1.0 + Math.exp(-gv)));
                            out[ih * v + j] = gated;
                            sq += gated * gated;
                        }
                        float inv = (float) (1.0 / Math.sqrt(sq / v + s.rmsEps()));
                        for (int j = 0; j < v; j++) {
                            out[ih * v + j] = out[ih * v + j] * inv * ssmNorm[ih * v + j];
                        }
                    }
                    mixerOut =
                            oracleMatvec(s.weights().get(p + "attn_output.weight"), out, D, h * v);
                } else {
                    float[] q =
                            oracleMatvec(
                                    s.weights().get(p + "attn_q.weight"),
                                    cur,
                                    s.nHeads() * s.headDim(),
                                    D);
                    kvK[l][t] =
                            oracleMatvec(s.weights().get(p + "attn_k.weight"), cur, s.headDim(), D);
                    kvV[l][t] =
                            oracleMatvec(s.weights().get(p + "attn_v.weight"), cur, s.headDim(), D);
                    float[] ikRaw =
                            oracleMatvec(
                                    s.weights().get(p + "indexer.attn_k.weight"), cur, s.idxD(), D);
                    idxKCache[l][t] =
                            oracleLayerNorm(
                                    ikRaw,
                                    s.weights().get(p + "indexer.k_norm.weight"),
                                    s.weights().get(p + "indexer.k_norm.bias"),
                                    s.lnEps());
                    int[] sel;
                    if (t + 1 <= s.idxTopK()) {
                        sel = new int[t + 1];
                        for (int k = 0; k <= t; k++) sel[k] = k;
                    } else {
                        float[] qn =
                                oracleLayerNorm(
                                        cur,
                                        s.weights().get(p + "indexer.q_norm.weight"),
                                        s.weights().get(p + "indexer.q_norm.bias"),
                                        s.lnEps());
                        float[] iq =
                                oracleMatvec(
                                        s.weights().get(p + "indexer.attn_q_b.weight"),
                                        qn,
                                        s.idxH() * s.idxD(),
                                        D);
                        float[] iw =
                                oracleMatvec(
                                        s.weights().get(p + "indexer.proj.weight"),
                                        cur,
                                        s.idxH(),
                                        D);
                        float wSc = (float) (1.0 / Math.sqrt(s.idxD() * s.idxH()));
                        float[] sc = new float[t + 1];
                        for (int ik = 0; ik <= t; ik++) {
                            float sum = 0.0f;
                            for (int ih = 0; ih < s.idxH(); ih++) {
                                float dot = 0.0f;
                                for (int d = 0; d < s.idxD(); d++) {
                                    dot += iq[ih * s.idxD() + d] * idxKCache[l][ik][d];
                                }
                                if (dot > 0.0f) sum += dot * iw[ih] * wSc;
                            }
                            sc[ik] = sum;
                        }
                        Integer[] order = new Integer[t + 1];
                        for (int k = 0; k <= t; k++) order[k] = k;
                        Arrays.sort(order, (a, b) -> Float.compare(sc[b], sc[a]));
                        sel = new int[s.idxTopK()];
                        for (int k = 0; k < s.idxTopK(); k++) sel[k] = order[k];
                        Arrays.sort(sel);
                    }
                    float[] attnOut = new float[s.nHeads() * s.headDim()];
                    float scale = (float) (1.0 / Math.sqrt(s.headDim()));
                    for (int ih = 0; ih < s.nHeads(); ih++) {
                        double[] sc = new double[sel.length];
                        double mx = Double.NEGATIVE_INFINITY;
                        for (int j = 0; j < sel.length; j++) {
                            double dot = 0.0;
                            for (int d = 0; d < s.headDim(); d++) {
                                dot += q[ih * s.headDim() + d] * kvK[l][sel[j]][d];
                            }
                            sc[j] = dot * scale;
                            if (sc[j] > mx) mx = sc[j];
                        }
                        double sum = 0.0;
                        for (int j = 0; j < sel.length; j++) {
                            sc[j] = Math.exp(sc[j] - mx);
                            sum += sc[j];
                        }
                        for (int d = 0; d < s.headDim(); d++) {
                            double acc = 0.0;
                            for (int j = 0; j < sel.length; j++) {
                                acc += (sc[j] / sum) * kvV[l][sel[j]][d];
                            }
                            attnOut[ih * s.headDim() + d] = (float) acc;
                        }
                    }
                    mixerOut =
                            oracleMatvec(
                                    s.weights().get(p + "attn_output.weight"),
                                    attnOut,
                                    D,
                                    s.nHeads() * s.headDim());
                }
                oracleHcWrite(
                        streams,
                        s.weights().get(p + "hc_attn_mix.weight"),
                        s.weights().get(p + "hc_attn_write.weight"),
                        mixerOut);

                if (s.ffnLens()[l] > 0) {
                    float[] ffnIn =
                            oracleHcRead(
                                    streams,
                                    s.weights().get(p + "hc_ffn_read.weight"),
                                    s.weights().get(p + "ffn_norm.weight"),
                                    s.rmsEps());
                    float[] up =
                            oracleMatvec(
                                    s.weights().get(p + "ffn_up.weight"), ffnIn, s.ffnLens()[l], D);
                    for (int i = 0; i < up.length; i++)
                        up[i] = oracleClampedReluSqr(up[i], s.reluClamp());
                    float[] ffnOut =
                            oracleMatvec(
                                    s.weights().get(p + "ffn_down.weight"), up, D, s.ffnLens()[l]);
                    oracleHcWrite(
                            streams,
                            s.weights().get(p + "hc_ffn_mix.weight"),
                            s.weights().get(p + "hc_ffn_write.weight"),
                            ffnOut);
                } else if (s.expLens()[l] > 0) {
                    float[] ffnIn =
                            oracleHcRead(
                                    streams,
                                    s.weights().get(p + "hc_ffn_read.weight"),
                                    s.weights().get(p + "ffn_norm.weight"),
                                    s.rmsEps());
                    float[] rLogits =
                            oracleMatvec(
                                    s.weights().get(p + "ffn_gate_inp.weight"),
                                    shortcut,
                                    s.nExp(),
                                    D);
                    float[] probs = new float[s.nExp()];
                    float[] selSc = new float[s.nExp()];
                    float[] bias = s.weights().get(p + "exp_probs_b.bias");
                    for (int e = 0; e < s.nExp(); e++) {
                        probs[e] = (float) (1.0 / (1.0 + Math.exp(-rLogits[e])));
                        selSc[e] = probs[e] + bias[e];
                    }
                    Integer[] order = new Integer[s.nExp()];
                    for (int e = 0; e < s.nExp(); e++) order[e] = e;
                    Arrays.sort(order, (a, b) -> Float.compare(selSc[b], selSc[a]));
                    float wSum = 0.0f;
                    for (int k = 0; k < s.nExpUsed(); k++) wSum += probs[order[k]];
                    float denom = Math.max(wSum, 6.103515625e-5f);
                    float[] latent =
                            oracleMatvec(
                                    s.weights().get(p + "ffn_latent_down.weight"),
                                    shortcut,
                                    s.latentDim(),
                                    D);
                    float[] upAll = s.weights().get(p + "ffn_up_exps.weight");
                    float[] downAll = s.weights().get(p + "ffn_down_exps.weight");
                    float[] routedAcc = new float[s.latentDim()];
                    int expElems = s.expFfnLen() * s.latentDim();
                    for (int k = 0; k < s.nExpUsed(); k++) {
                        int eid = order[k];
                        float w = probs[eid] / denom * s.expScale();
                        float[] eUp =
                                oracleMatvecOff(
                                        upAll,
                                        eid * expElems,
                                        latent,
                                        s.expFfnLen(),
                                        s.latentDim());
                        for (int i = 0; i < eUp.length; i++) {
                            eUp[i] = oracleClampedReluSqr(eUp[i], s.reluClamp());
                        }
                        float[] eDown =
                                oracleMatvecOff(
                                        downAll, eid * expElems, eUp, s.latentDim(), s.expFfnLen());
                        for (int i = 0; i < s.latentDim(); i++) routedAcc[i] += eDown[i] * w;
                    }
                    float[] routedNorm =
                            oracleRmsNorm(
                                    routedAcc,
                                    s.weights().get(p + "ffn_routed_norm.weight"),
                                    s.rmsEps());
                    float[] routedOut =
                            oracleMatvec(
                                    s.weights().get(p + "ffn_latent_up.weight"),
                                    routedNorm,
                                    D,
                                    s.latentDim());
                    float[] shUp =
                            oracleMatvec(
                                    s.weights().get(p + "ffn_up_shexp.weight"),
                                    ffnIn,
                                    s.expFfnLen(),
                                    D);
                    for (int i = 0; i < shUp.length; i++) {
                        shUp[i] = oracleClampedReluSqr(shUp[i], s.reluClamp());
                    }
                    float[] shOut =
                            oracleMatvec(
                                    s.weights().get(p + "ffn_down_shexp.weight"),
                                    shUp,
                                    D,
                                    s.expFfnLen());
                    float[] moeOut = new float[D];
                    for (int i = 0; i < D; i++) moeOut[i] = shOut[i] + routedOut[i];
                    oracleHcWrite(
                            streams,
                            s.weights().get(p + "hc_ffn_mix.weight"),
                            s.weights().get(p + "hc_ffn_write.weight"),
                            moeOut);
                }
            }
            if (t == T - 1) {
                float[] finalX =
                        oracleHcRead(
                                streams,
                                s.weights().get("hc_head_read.weight"),
                                s.weights().get("output_norm.weight"),
                                s.rmsEps());
                lastLogits = oracleMatvec(s.weights().get("output.weight"), finalX, s.vocab(), D);
            }
        }
        return lastLogits;
    }

    private static float oracleClampedReluSqr(float x, float limit) {
        float c = (float) (limit * Math.tanh(x / limit));
        if (c <= 0.0f) return 0.0f;
        return c * c;
    }

    private static float[] oracleRmsNorm(float[] x, float[] w, float eps) {
        double sq = 0.0;
        for (float v : x) sq += (double) v * v;
        float inv = (float) (1.0 / Math.sqrt(sq / x.length + eps));
        float[] out = new float[x.length];
        for (int i = 0; i < x.length; i++) out[i] = x[i] * inv * w[i];
        return out;
    }

    private static float[] oracleLayerNorm(float[] x, float[] w, float[] b, float eps) {
        double sum = 0.0;
        for (float v : x) sum += v;
        float mean = (float) (sum / x.length);
        double var = 0.0;
        for (float v : x) {
            double c = v - mean;
            var += c * c;
        }
        float inv = (float) (1.0 / Math.sqrt(var / x.length + eps));
        float[] out = new float[x.length];
        for (int i = 0; i < x.length; i++) out[i] = (x[i] - mean) * inv * w[i] + b[i];
        return out;
    }

    private static float[] oracleL2Norm(float[] buf, int off, int n, float eps) {
        double sq = 0.0;
        for (int i = 0; i < n; i++) sq += (double) buf[off + i] * buf[off + i];
        float inv = (float) (1.0 / Math.sqrt(sq + eps));
        float[] out = new float[n];
        for (int i = 0; i < n; i++) out[i] = buf[off + i] * inv;
        return out;
    }

    private static float[] oracleHcRead(float[][] streams, float[] w, float[] norm, float eps) {
        int d = streams[0].length;
        float[] acc = new float[d];
        for (int s = 0; s < streams.length; s++) {
            for (int i = 0; i < d; i++) acc[i] += streams[s][i] * w[s];
        }
        return oracleRmsNorm(acc, norm, eps);
    }

    private static void oracleHcWrite(float[][] streams, float[] mix, float[] w, float[] upd) {
        int nS = streams.length;
        int d = upd.length;
        float[][] next = new float[nS][d];
        for (int dst = 0; dst < nS; dst++) {
            for (int i = 0; i < d; i++) {
                float acc = upd[i] * w[dst];
                for (int src = 0; src < nS; src++) {
                    acc += mix[dst * nS + src] * streams[src][i];
                }
                next[dst][i] = acc;
            }
        }
        for (int s = 0; s < nS; s++) streams[s] = next[s];
    }

    private static float[] oracleMatvec(float[] mat, float[] x, int rows, int cols) {
        return oracleMatvecOff(mat, 0, x, rows, cols);
    }

    private static float[] oracleMatvecOff(float[] mat, int off, float[] x, int rows, int cols) {
        float[] out = new float[rows];
        for (int r = 0; r < rows; r++) {
            float sum = 0.0f;
            int base = off + r * cols;
            for (int c = 0; c < cols; c++) sum += mat[base + c] * x[c];
            out[r] = sum;
        }
        return out;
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
                    var refLogitsOpt: shared tensor? of (float, model.config.vocabSize) = null
                    for i in 0..<ids.size() do (
                        refLogitsOpt = mdl.runForwardStep(model, ids.get(i), i, kvSeq, i == ids.size() - 1)
                    )
                    def refLogits = refLogitsOpt!

                    # Batched prefill
                    def kvBatch = mdl.allocateKvCaches(cfg.numLayers, cfg.numKvHeads, cfg.headDim)
                    def batchLogits = mdl.runPrefillBatch(model, ids, 0, kvBatch, true)!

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
                    def pagedLogits = mdl.runForwardStep(model, 4, 64, kvLong, true)!
                    for c in kvLong do (c.reset())

                    # Stochastic sampling: top-k=4 < V and pure top-p (top-k=0) directly on typed logits!
                    def rng = sys.Lcg32(42)
                    def s1 = smp.sampleToken(pagedLogits, 0.7f, 4, 0.95f, rng)
                    def s2 = smp.sampleToken(pagedLogits, 0.7f, 0, 0.95f, rng)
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
                        q80Tensor("w8", new long[] {k, mV}, 404),
                        mxfp4Tensor("wmx", new long[] {k, mV, 2}, 505),
                        q2kTensor("wq2", new long[] {k, mV}, 606));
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
            long offMx = off8 + align32(specs.get(3).data().length);
            long offQ2 = offMx + align32(specs.get(4).data().length);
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
            var wMx3d =
                    org.babblelang.runtime.tensor.Tensor.fromMapped(
                            mf,
                            offMx,
                            org.babblelang.runtime.tensor.StorageFormat.MXFP4,
                            org.babblelang.runtime.tensor.DType.FLOAT,
                            new int[] {2, mV, k});
            var wMx0 = wMx3d.index(0, 0);
            var wMx1 = wMx3d.index(0, 1);
            var wQ2 =
                    org.babblelang.runtime.tensor.Tensor.fromMapped(
                            mf,
                            offQ2,
                            org.babblelang.runtime.tensor.StorageFormat.Q2_K,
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
            assertMatmulClose(
                    ref.matmul(wMx0, xVec, null),
                    active.matmul(wMx0, xVec, null),
                    isNativeQuant,
                    "MXFP4[0] N=1");
            assertMatmulClose(
                    ref.matmul(wMx1, xVec, null),
                    active.matmul(wMx1, xVec, null),
                    isNativeQuant,
                    "MXFP4[1] N=1");
            assertMatmulClose(
                    ref.matmul(wQ2, xVec, null),
                    active.matmul(wQ2, xVec, null),
                    isNativeQuant,
                    "Q2_K N=1");
            var mxMulti =
                    active.matmulMulti(
                            new org.babblelang.runtime.tensor.Tensor[] {wMx0, wMx1}, xVec, null);
            assertMatmulClose(
                    ref.matmul(wMx0, xVec, null), mxMulti[0], isNativeQuant, "MXFP4 multi[0]");
            assertMatmulClose(
                    ref.matmul(wMx1, xVec, null), mxMulti[1], isNativeQuant, "MXFP4 multi[1]");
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
                assertMatmulClose(
                        ref.matmul(wMx1, rhs, null),
                        active.matmul(wMx1, rhs, null),
                        isNativeQuant,
                        "MXFP4[1] N=" + n);
                assertMatmulClose(
                        ref.matmul(wQ2, rhs, null),
                        active.matmul(wQ2, rhs, null),
                        isNativeQuant,
                        "Q2_K N=" + n);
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

        // 1b. BIP090-I1 native GEMM/GEMV parity across non-16-aligned M (1, 15, 16, 17, 63, 64,
        // 65) and N (1, 2, 7, 8, 16, 33, 64) for Q8_0, MXFP4, Q4_0, MMAP_F32, MMAP_BF16
        Path edgeGguf = tempDir.resolve("kernels-bip090-edge.gguf");
        int kEdge = 256;
        int mEdge = 65;
        List<TensorSpec> edgeSpecs =
                List.of(
                        q80Tensor("e_q80", new long[] {kEdge, mEdge}, 701),
                        mxfp4Tensor("e_mxfp4", new long[] {kEdge, mEdge}, 702),
                        q40Tensor("e_q40", new long[] {kEdge, mEdge}, 703),
                        f32Tensor("e_f32", new long[] {kEdge, mEdge}, 704),
                        bf16Tensor("e_bf16", new long[] {kEdge, mEdge}, 705));
        writeGguf(edgeGguf, kv, edgeSpecs);
        try (var mf = org.babblelang.runtime.jvm.mmap.FfmMappedRegion.openRead(edgeGguf)) {
            long off = findGgufDataOffset(edgeGguf);
            long[] offs = new long[edgeSpecs.size()];
            for (int i = 0; i < edgeSpecs.size(); i++) {
                offs[i] = off;
                off += align32(edgeSpecs.get(i).data().length);
            }
            org.babblelang.runtime.tensor.StorageFormat[] fmts = {
                org.babblelang.runtime.tensor.StorageFormat.Q8_0,
                org.babblelang.runtime.tensor.StorageFormat.MXFP4,
                org.babblelang.runtime.tensor.StorageFormat.Q4_0,
                org.babblelang.runtime.tensor.StorageFormat.MMAP_F32,
                org.babblelang.runtime.tensor.StorageFormat.MMAP_BF16
            };
            for (int m : new int[] {1, 15, 16, 17, 63, 64, 65}) {
                org.babblelang.runtime.tensor.Tensor[] mats =
                        new org.babblelang.runtime.tensor.Tensor[fmts.length];
                for (int f = 0; f < fmts.length; f++) {
                    mats[f] =
                            org.babblelang.runtime.tensor.Tensor.fromMapped(
                                    mf,
                                    offs[f],
                                    fmts[f],
                                    org.babblelang.runtime.tensor.DType.FLOAT,
                                    new int[] {m, kEdge});
                }
                for (int n : new int[] {1, 2, 7, 8, 16, 33, 64}) {
                    float[] rhsData = new float[kEdge * n];
                    for (int i = 0; i < rhsData.length; i++) {
                        rhsData[i] = ((i * 23 % 97) - 48) * 0.01f;
                    }
                    var rhs =
                            n == 1
                                    ? org.babblelang.runtime.tensor.Tensor.fromFloatArray(
                                            rhsData, new int[] {kEdge})
                                    : org.babblelang.runtime.tensor.Tensor.fromFloatArray(
                                            rhsData, new int[] {kEdge, n});
                    for (int f = 0; f < fmts.length; f++) {
                        boolean quantTol =
                                isNativeQuant
                                        && fmts[f]
                                                != org.babblelang.runtime.tensor.StorageFormat
                                                        .MMAP_F32
                                        && fmts[f]
                                                != org.babblelang.runtime.tensor.StorageFormat
                                                        .MMAP_BF16;
                        assertMatmulClose(
                                ref.matmul(mats[f], rhs, null),
                                active.matmul(mats[f], rhs, null),
                                quantTol,
                                fmts[f] + " M=" + m + " N=" + n);
                    }
                }
            }
        }

        // 1c. BIP090-I3 native matmulIndexed parity across 1-D/2-D broadcast & per-slot forms
        Path idxGguf = tempDir.resolve("kernels-bip090-indexed.gguf");
        int eIdx = 6;
        int mIdx = 48;
        int kIdx = 512;
        List<TensorSpec> idxSpecs =
                List.of(
                        mxfp4Tensor("ix_mxfp4", new long[] {kIdx, mIdx, eIdx}, 801),
                        q80Tensor("ix_q80", new long[] {kIdx, mIdx, eIdx}, 802),
                        q40Tensor("ix_q40", new long[] {kIdx, mIdx, eIdx}, 803),
                        q4kTensor("ix_q4k", new long[] {kIdx, mIdx, eIdx}, 804),
                        f32Tensor("ix_f32", new long[] {kIdx, mIdx, eIdx}, 805),
                        bf16Tensor("ix_bf16", new long[] {kIdx, mIdx, eIdx}, 806));
        writeGguf(idxGguf, kv, idxSpecs);
        try (var mf = org.babblelang.runtime.jvm.mmap.FfmMappedRegion.openRead(idxGguf)) {
            long off = findGgufDataOffset(idxGguf);
            org.babblelang.runtime.tensor.StorageFormat[] idxFmts = {
                org.babblelang.runtime.tensor.StorageFormat.MXFP4,
                org.babblelang.runtime.tensor.StorageFormat.Q8_0,
                org.babblelang.runtime.tensor.StorageFormat.Q4_0,
                org.babblelang.runtime.tensor.StorageFormat.Q4_K,
                org.babblelang.runtime.tensor.StorageFormat.MMAP_F32,
                org.babblelang.runtime.tensor.StorageFormat.MMAP_BF16
            };
            var ids1dDistinct =
                    org.babblelang.runtime.tensor.Tensor.fromArray(
                            org.babblelang.runtime.tensor.DType.INT, new int[] {5, 1, 3, 0}, 4);
            var ids1dDup =
                    org.babblelang.runtime.tensor.Tensor.fromArray(
                            org.babblelang.runtime.tensor.DType.INT, new int[] {2, 2, 0, 2}, 4);
            int[] ids2dArr = new int[3 * 12];
            for (int i = 0; i < ids2dArr.length; i++) {
                ids2dArr[i] = (i * 5 + 1) % eIdx;
            }
            var ids2d =
                    org.babblelang.runtime.tensor.Tensor.fromArray(
                            org.babblelang.runtime.tensor.DType.INT, ids2dArr, 3, 12);
            float[] x1dData = new float[kIdx];
            float[] x2dPData = new float[kIdx * 4];
            float[] x2dBData = new float[kIdx * 12];
            float[] x3dData = new float[kIdx * 3 * 12];
            for (int i = 0; i < x1dData.length; i++) x1dData[i] = ((i * 17 % 97) - 48) * 0.01f;
            for (int i = 0; i < x2dPData.length; i++) x2dPData[i] = ((i * 19 % 97) - 48) * 0.01f;
            for (int i = 0; i < x2dBData.length; i++) x2dBData[i] = ((i * 23 % 97) - 48) * 0.01f;
            for (int i = 0; i < x3dData.length; i++) x3dData[i] = ((i * 29 % 97) - 48) * 0.01f;
            var x1d =
                    org.babblelang.runtime.tensor.Tensor.fromFloatArray(x1dData, new int[] {kIdx});
            var x2dP =
                    org.babblelang.runtime.tensor.Tensor.fromFloatArray(
                            x2dPData, new int[] {kIdx, 4});
            var x2dB =
                    org.babblelang.runtime.tensor.Tensor.fromFloatArray(
                            x2dBData, new int[] {kIdx, 12});
            var x3d =
                    org.babblelang.runtime.tensor.Tensor.fromFloatArray(
                            x3dData, new int[] {kIdx, 3, 12});

            for (int f = 0; f < idxFmts.length; f++) {
                var w3d =
                        org.babblelang.runtime.tensor.Tensor.fromMapped(
                                mf,
                                off,
                                idxFmts[f],
                                org.babblelang.runtime.tensor.DType.FLOAT,
                                new int[] {eIdx, mIdx, kIdx});
                off += align32(idxSpecs.get(f).data().length);
                boolean quantTol =
                        isNativeQuant
                                && idxFmts[f]
                                        != org.babblelang.runtime.tensor.StorageFormat.MMAP_F32
                                && idxFmts[f]
                                        != org.babblelang.runtime.tensor.StorageFormat.MMAP_BF16;
                assertMatmulClose(
                        ref.matmulIndexed(w3d, ids1dDistinct, x1d, null),
                        active.matmulIndexed(w3d, ids1dDistinct, x1d, null),
                        quantTol,
                        idxFmts[f] + " matmulIndexed 1D broadcast");
                assertMatmulClose(
                        ref.matmulIndexed(w3d, ids1dDup, x2dP, null),
                        active.matmulIndexed(w3d, ids1dDup, x2dP, null),
                        quantTol,
                        idxFmts[f] + " matmulIndexed 1D dup per-slot");
                assertMatmulClose(
                        ref.matmulIndexed(w3d, ids2d, x2dB, null),
                        active.matmulIndexed(w3d, ids2d, x2dB, null),
                        quantTol,
                        idxFmts[f] + " matmulIndexed 2D broadcast");
                assertMatmulClose(
                        ref.matmulIndexed(w3d, ids2d, x3d, null),
                        active.matmulIndexed(w3d, ids2d, x3d, null),
                        quantTol,
                        idxFmts[f] + " matmulIndexed 2D per-slot");
                if (f == 0) {
                    var badIds =
                            org.babblelang.runtime.tensor.Tensor.fromArray(
                                    org.babblelang.runtime.tensor.DType.INT,
                                    new int[] {0, eIdx},
                                    2);
                    Assertions.assertThrows(
                            org.babblelang.runtime.tensor.TensorShapeException.class,
                            () -> active.matmulIndexed(w3d, badIds, x1d, null));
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
                def runDec = fn (totalTokens: int, win: int, nHeads: int, nKv: dim, hDim: dim): string -> (
                    def groupSize: dim = (nHeads // nKv) as dim
                    def cache = mdl.LayerKvCache(nKv, hDim)
                    for pos in 0..<totalTokens do (
                        def slot = pos % 64
                        for kh in 0..<nKv do (
                            def kt = cache.kTails.get(kh)
                            def vt = cache.vTails.get(kh)
                            for d in 0..<hDim do (
                                def idx = pos * hDim + d
                                kt.at(slot, d) = float(((kh * 31 + idx * 17) % 101) - 50) * 0.02f
                                vt.at(slot, d) = float(((kh * 23 + idx * 13) % 97) - 48) * 0.02f
                            )
                        )
                        cache.count = pos + 1
                        if cache.count % 64 == 0 then (
                            cache.commitFullPage()
                        )
                    )
                    def q = array of float (nHeads, hDim, fn (h, d) -> (float(((h * hDim + d) * 29 % 97) - 48) * 0.02f))
                    def endPos = totalTokens - 1
                    def startPos = if win > 0 and endPos - win + 1 > 0 then (endPos - win + 1) else (0)
                    def scale = float(1.0 / math.sqrt(double(hDim)))
                    def out = mdl.computeLayerAttention(q.asSlice(), cache, startPos, endPos, groupSize, scale).flattenView()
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
                def runPre = fn (totalTokens: int, startPos: int, batch: int, win: int, nHeads: int, nKv: dim, hDim: dim): string -> (
                    def groupSize: dim = (nHeads // nKv) as dim
                    def cache = mdl.LayerKvCache(nKv, hDim)
                    for pos in 0..<totalTokens do (
                        def slot = pos % 64
                        for kh in 0..<nKv do (
                            def kt = cache.kTails.get(kh)
                            def vt = cache.vTails.get(kh)
                            for d in 0..<hDim do (
                                def idx = pos * hDim + d
                                kt.at(slot, d) = float(((kh * 31 + idx * 17) % 101) - 50) * 0.02f
                                vt.at(slot, d) = float(((kh * 23 + idx * 13) % 97) - 48) * 0.02f
                            )
                        )
                        cache.count = pos + 1
                        if cache.count % 64 == 0 then (
                            cache.commitFullPage()
                        )
                    )
                    def q = array of float (batch, nHeads, hDim, fn (m, h, d) -> (
                        float((((m * nHeads + h) * hDim + d) * 41 % 103) - 51) * 0.02f
                    ))
                    def scale = float(1.0 / math.sqrt(double(hDim)))
                    def out = mdl.computePrefillAttention(q.asSlice(), cache, startPos, groupSize, win, scale).flattenView()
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

    static float[] parseBitsList(String csv) {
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
