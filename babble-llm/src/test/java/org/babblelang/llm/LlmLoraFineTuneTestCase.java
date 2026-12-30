package org.babblelang.llm;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * End-to-end quantized LoRA ({@code QLoRA}) supervised fine-tuning, {@code .balora} persistence,
 * adapted inference, and multi-mode parity test suite ({@code BIP107-I6}).
 */
final class LlmLoraFineTuneTestCase {

    @TempDir Path tempDir;

    @Test
    void qwen2QuantizedLoraStep0IdentityConvergencePersistenceAndMultiModeParity()
            throws Exception {
        Path ggufPath = tempDir.resolve("tiny-qwen2-lora.gguf");
        LlmInferTestCase.writeSyntheticQwen2Gguf(ggufPath);
        Path sftPath = tempDir.resolve("qwen2-sft.jsonl");
        Files.writeString(
                sftPath,
                "{\"prompt\": \"hello\", \"response\": \" qwen!\"}\n",
                StandardCharsets.UTF_8);

        String driverTpl =
                """
                def app = import("main.ba")
                def gguf = import("gguf.ba")
                def tok = import("tokenizer.ba")
                def mdl = import("model.ba")
                def lora = import("lora.ba")
                def ft = import("finetune.ba")
                def io = import("std/io")

                def modelPath = "%s"
                def sftPath = "%s"
                def zeroLoraPath = "%s"
                def trainedLoraPath = "%s"

                def baseRes = app.runInference(modelPath, "hello", 2, 0.0f, 1, 1.0f, 7, 32, 0)

                def trainSummary = io.using(io.fs.mmapRead(modelPath), fn io (mf: mut io.MappedFile): string -> (
                    def meta = gguf.parseHeader(mf)
                    def tokenizer = tok.fromGguf(meta)
                    def cfg = mdl.readConfig(meta)
                    def model = mdl.loadWeights(mf, meta, cfg)

                    # 1. Step-0 adapter (B = 0) must preserve base logits bit-for-bit
                    def zeroAdapter = lora.initLoraForModel(model.config, 4, 8.0f, lora.TARGET_ALL, 42)
                    def _ = lora.saveLoraAdapter(zeroLoraPath, zeroAdapter)

                    # 2. Load SFT JSONL with prompt=0 / response=1 token masking and fine-tune
                    def examples = ft.loadSftDataset(
                        sftPath, tokenizer, app.formatChatPrompt, 32, false, "low",
                    )
                    def ftCfg = ft.FineTuneConfig(
                        4,
                        8.0f,
                        lora.TARGET_ALL,
                        16,
                        0.08,
                        0.01,
                        1.0,
                        1,
                        32,
                        42,
                        false,
                        "low",
                        true,
                    )
                    def res = ft.runFineTune(model, examples, ftCfg, trainedLoraPath)
                    def evalLoss = lora.forwardSequenceLoss(
                        model,
                        res.adapter,
                        examples.at(0).inputIds,
                        examples.at(0).targetIds,
                        examples.at(0).lossMask,
                    )
                    string(res.initialLoss) + "|" + string(res.finalLoss) + "|" +
                        string(evalLoss) + "|" + string(res.steps) + "|" +
                        string(res.trainableParams) + "|" + string(res.savedBytes)
                ))

                def zeroRes = app.runInference(
                    modelPath, "hello", 2, 0.0f, 1, 1.0f, 7, 32, 0, zeroLoraPath,
                )
                def adaptedRes = app.runInference(
                    modelPath, "hello", 2, 0.0f, 1, 1.0f, 7, 32, 0, trainedLoraPath,
                )

                var step0Identical = baseRes.generatedTokens == zeroRes.generatedTokens
                if step0Identical and baseRes.lastLogits.size() == zeroRes.lastLogits.size() then (
                    for i in 0..<baseRes.lastLogits.size() do (
                        if baseRes.lastLogits.at(i) != zeroRes.lastLogits.at(i) then (
                            step0Identical = false
                        )
                    )
                ) else (
                    step0Identical = false
                )

                string(step0Identical) + "||" + trainSummary + "||" + adaptedRes.text
                """;

        String[] modes = {"interpret", "compile", "compile", "compile"};
        int[] opts = {0, 0, 1, 2};
        String[] labels = {"interpret", "-O0", "-O1", "-O2"};
        float refInitLoss = -1.0f;
        float refEvalLoss = -1.0f;
        String refAdaptedText = null;

        for (int i = 0; i < modes.length; i++) {
            Path zeroLora = tempDir.resolve("zero-" + labels[i] + ".balora");
            Path trainedLora = tempDir.resolve("trained-" + labels[i] + ".balora");
            String script =
                    driverTpl.formatted(
                            esc(ggufPath), esc(sftPath), esc(zeroLora), esc(trainedLora));
            String out = LlmInferTestCase.evalMode(modes[i], opts[i], script);
            String[] top = out.split("\\|\\|", -1);
            Assertions.assertEquals(
                    "true", top[0], "Step-0 LoRA must preserve base logits in " + labels[i]);

            String[] metrics = top[1].split("\\|", -1);
            float initLoss = Float.parseFloat(metrics[0]);
            float finalLoss = Float.parseFloat(metrics[1]);
            float evalLoss = Float.parseFloat(metrics[2]);
            int steps = Integer.parseInt(metrics[3]);
            long trainable = Long.parseLong(metrics[4]);
            long savedBytes = Long.parseLong(metrics[5]);
            String adaptedText = top[2];

            Assertions.assertEquals(16, steps);
            Assertions.assertTrue(trainable > 0, "Expected non-zero trainable params");
            Assertions.assertTrue(
                    Files.exists(trainedLora) && savedBytes > 64, "Expected .balora file");
            Assertions.assertTrue(
                    evalLoss < initLoss * 0.45f && finalLoss < initLoss * 0.45f,
                    "Expected strong QLoRA loss convergence in " + labels[i] + ", got: " + out);
            Assertions.assertEquals(
                    " qwen!",
                    adaptedText,
                    "Expected adapted greedy decode to produce fine-tuned completion in "
                            + labels[i]);

            if (i == 0) {
                refInitLoss = initLoss;
                refEvalLoss = evalLoss;
                refAdaptedText = adaptedText;
            } else {
                Assertions.assertEquals(
                        refInitLoss, initLoss, 1.0e-4f, "Initial loss parity vs " + labels[i]);
                Assertions.assertEquals(
                        refEvalLoss, evalLoss, 1.0e-3f, "Final eval loss parity vs " + labels[i]);
                Assertions.assertEquals(
                        refAdaptedText, adaptedText, "Adapted decode parity vs " + labels[i]);
            }
        }
    }

    @Test
    void deepSeekQ4KQ6KStreamingBackwardAndGradAccumulationConverges() throws Exception {
        Path ggufPath = tempDir.resolve("tiny-deepseek-q4k.gguf");
        LlmInferTestCase.writeSyntheticDeepSeekLlama31Gguf(ggufPath);
        Path sftPath = tempDir.resolve("deepseek-sft.jsonl");
        Files.writeString(
                sftPath,
                "{\"prompt\": \"hi\", \"response\": \" ok!\"}\n"
                        + "{\"prompt\": \"hi 202\", \"response\": \"6\"}\n",
                StandardCharsets.UTF_8);
        Path loraPath = tempDir.resolve("deepseek-q4k.balora");

        String script =
                """
                def app = import("main.ba")
                def gguf = import("gguf.ba")
                def tok = import("tokenizer.ba")
                def mdl = import("model.ba")
                def lora = import("lora.ba")
                def ft = import("finetune.ba")
                def io = import("std/io")

                io.using(io.fs.mmapRead("%s"), fn io (mf: mut io.MappedFile): string -> (
                    def meta = gguf.parseHeader(mf)
                    def tokenizer = tok.fromGguf(meta)
                    def cfg = mdl.readConfig(meta)
                    def model = mdl.loadWeights(mf, meta, cfg)
                    def mask = lora.parseTargetMask("q,k,v,o")
                    def examples = ft.loadSftDataset(
                        "%s", tokenizer, app.formatChatPrompt, 64, true, "low",
                    )
                    def ftCfg = ft.FineTuneConfig(
                        4, 8.0f, mask, 6, 0.02, 0.01, 1.0, 2, 64, 42, true, "low", true,
                    )
                    def res = ft.runFineTune(model, examples, ftCfg, "%s")
                    def reloaded = lora.loadLoraForModel("%s", model.config)
                    def lossAfterReload = lora.forwardSequenceLoss(
                        model,
                        reloaded,
                        examples.at(0).inputIds,
                        examples.at(0).targetIds,
                        examples.at(0).lossMask,
                    )
                    string(res.initialLoss) + "|" + string(res.finalLoss) + "|" +
                        string(lossAfterReload) + "|" + string(res.steps)
                ))
                """
                        .formatted(esc(ggufPath), esc(sftPath), esc(loraPath), esc(loraPath));

        String o2 = LlmInferTestCase.evalMode("compile", 2, script);
        String[] parts = o2.split("\\|", -1);
        float initLoss = Float.parseFloat(parts[0]);
        float finalLoss = Float.parseFloat(parts[1]);
        float reloadLoss = Float.parseFloat(parts[2]);
        int steps = Integer.parseInt(parts[3]);

        // 6 epochs * 2 examples with gradAccum=2 -> 6 optimizer steps
        Assertions.assertEquals(6, steps);
        Assertions.assertTrue(
                finalLoss < initLoss * 0.6f && reloadLoss < initLoss * 0.6f,
                "Expected Q4_K/Q6_K QLoRA with gradAccum=2 to reduce loss, got: " + o2);
    }

    private static String esc(Path p) {
        return p.toAbsolutePath().normalize().toString().replace("\\", "\\\\");
    }
}
