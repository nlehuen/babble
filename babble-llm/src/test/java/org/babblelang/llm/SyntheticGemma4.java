package org.babblelang.llm;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.babblelang.llm.LlmInferTestCase.TensorSpec;

/**
 * Tiny Gemma 4 GGUF files with random weights, in the layout that llama.cpp reads. {@link
 * LlmGemma4TestCase} compares babble-llm with the logits that llama.cpp computes for them.
 */
final class SyntheticGemma4 {
    private static final int HIDDEN = 64;
    private static final int HEADS = 4;
    private static final int WINDOW = 8;

    static final int BOS = 2;
    static final int TURN_END = 9;

    private final Random random;
    private final List<TensorSpec> tensors = new ArrayList<>();

    /** Whether weights that are usually quantized are written as F32, with the same values. */
    private final boolean dequantized;

    private SyntheticGemma4(long seed, boolean dequantized) {
        this.random = new Random(seed);
        this.dequantized = dequantized;
    }

    /** Special tokens, the 256 byte tokens, printable ASCII characters, and some merged pieces. */
    static List<String> vocabulary() {
        List<String> tokens =
                new ArrayList<>(
                        List.of(
                                "<pad>",
                                "<eos>",
                                "<bos>",
                                "<unk>",
                                "<mask>",
                                "<|tool>",
                                "<tool|>",
                                "<|think|>",
                                "<|turn>",
                                "<turn|>",
                                "<|tool_call>",
                                "<tool_call|>",
                                "<|tool_response>",
                                "<tool_response|>",
                                "<|\"|>",
                                "<|channel>",
                                "<channel|>"));
        for (int b = 0; b < 256; b++) {
            tokens.add(String.format("<0x%02X>", b));
        }
        for (char c = '!'; c <= '~'; c++) {
            tokens.add(String.valueOf(c));
        }
        tokens.addAll(List.of("\u2581", "\n", "\n\n", "\t", "\u00E9"));
        for (String merge : merges()) {
            tokens.add(merge.replace(" ", ""));
        }
        return tokens;
    }

    static List<String> merges() {
        return List.of(
                "l l",
                "h e",
                "he ll",
                "hell o",
                "\u2581 w",
                "o r",
                "\u2581w or",
                "\u2581wor l",
                "\u2581worl d",
                "\u2581 \u2581",
                "l o");
    }

    private static List<Integer> tokenTypes(List<String> tokens) {
        List<Integer> types = new ArrayList<>();
        for (int i = 0; i < tokens.size(); i++) {
            String token = tokens.get(i);
            boolean userDefined = token.contains("tool_") || token.contains("channel") || i == 14;
            types.add(i >= 17 && i < 17 + 256 ? 6 : i >= 17 ? 1 : userDefined ? 4 : 3);
        }
        return types;
    }

    private float[] gaussian(int count, double mean, double deviation) {
        float[] out = new float[count];
        for (int i = 0; i < count; i++) {
            out[i] = (float) (mean + deviation * random.nextGaussian());
        }
        return out;
    }

    private static int count(long... dims) {
        int count = 1;
        for (long d : dims) {
            count *= (int) d;
        }
        return count;
    }

    private void f32(String name, double mean, double deviation, long... ggufDims) {
        ByteBuffer buf = ByteBuffer.allocate(count(ggufDims) * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (float v : gaussian(count(ggufDims), mean, deviation)) {
            buf.putFloat(v);
        }
        tensors.add(new TensorSpec(name, ggufDims, 0, buf.array()));
    }

    private void quantized(String name, long[] ggufDims, int type, ByteBuffer blocks, float[] f32) {
        if (dequantized) {
            ByteBuffer buf = ByteBuffer.allocate(f32.length * 4).order(ByteOrder.LITTLE_ENDIAN);
            buf.asFloatBuffer().put(f32);
            tensors.add(new TensorSpec(name, ggufDims, 0, buf.array()));
        } else {
            tensors.add(new TensorSpec(name, ggufDims, type, blocks.array()));
        }
    }

    private void norm(String name, long size) {
        f32(name, 1.0, 0.2, size);
    }

    private void q8(String name, long... ggufDims) {
        float[] values = gaussian(count(ggufDims), 0, 0.15);
        ByteBuffer buf =
                ByteBuffer.allocate(values.length / 32 * 34).order(ByteOrder.LITTLE_ENDIAN);
        for (int b = 0; b < values.length; b += 32) {
            float scale = 1.0f / 128;
            buf.putShort(Float.floatToFloat16(scale));
            for (int i = b; i < b + 32; i++) {
                int q = Math.clamp(Math.round(values[i] / scale), -127, 127);
                buf.put((byte) q);
                values[i] = q * scale;
            }
        }
        quantized(name, ggufDims, 8, buf, values);
    }

    private void q4(String name, long... ggufDims) {
        float[] values = gaussian(count(ggufDims), 0, 0.15);
        ByteBuffer buf =
                ByteBuffer.allocate(values.length / 32 * 18).order(ByteOrder.LITTLE_ENDIAN);
        for (int b = 0; b < values.length; b += 32) {
            float scale = 1.0f / 16;
            buf.putShort(Float.floatToFloat16(scale));
            for (int i = b; i < b + 16; i++) {
                int lo = Math.clamp(Math.round(values[i] / scale) + 8, 0, 15);
                int hi = Math.clamp(Math.round(values[i + 16] / scale) + 8, 0, 15);
                buf.put((byte) (lo | hi << 4));
                values[i] = (lo - 8) * scale;
                values[i + 16] = (hi - 8) * scale;
            }
        }
        quantized(name, ggufDims, 2, buf, values);
    }

    private Map<String, Object> metadata(List<Boolean> sliding, List<Integer> kvHeads) {
        Map<String, Object> kv = new LinkedHashMap<>();
        kv.put("general.architecture", "gemma4");
        kv.put("general.alignment", 32L);
        kv.put("gemma4.embedding_length", (long) HIDDEN);
        kv.put("gemma4.block_count", (long) sliding.size());
        kv.put("gemma4.context_length", 65536L);
        kv.put("gemma4.attention.head_count", (long) HEADS);
        kv.put("gemma4.attention.head_count_kv", kvHeads);
        kv.put("gemma4.attention.key_length", 32L);
        kv.put("gemma4.attention.value_length", 32L);
        kv.put("gemma4.attention.key_length_swa", 16L);
        kv.put("gemma4.attention.value_length_swa", 16L);
        kv.put("gemma4.attention.sliding_window", (long) WINDOW);
        kv.put("gemma4.attention.sliding_window_pattern", sliding);
        kv.put("gemma4.attention.layer_norm_rms_epsilon", 1.0e-6f);
        kv.put("gemma4.rope.freq_base", 1000000.0f);
        kv.put("gemma4.rope.freq_base_swa", 10000.0f);
        kv.put("gemma4.rope.dimension_count", 32L);
        kv.put("gemma4.rope.dimension_count_swa", 16L);
        kv.put("gemma4.final_logit_softcapping", 30.0f);
        List<String> tokens = vocabulary();
        kv.put("tokenizer.ggml.model", "gemma4");
        kv.put("tokenizer.ggml.tokens", tokens);
        kv.put("tokenizer.ggml.token_type", tokenTypes(tokens));
        kv.put("tokenizer.ggml.merges", merges());
        kv.put("tokenizer.ggml.bos_token_id", (long) BOS);
        kv.put("tokenizer.ggml.eos_token_id", (long) TURN_END);
        kv.put("tokenizer.ggml.unknown_token_id", 3L);
        kv.put("tokenizer.ggml.padding_token_id", 0L);
        kv.put("tokenizer.ggml.add_bos_token", true);
        kv.put("tokenizer.ggml.add_space_prefix", false);
        return kv;
    }

    private void layer(String p, boolean sliding, int kvHeads, int ffn, boolean hasKv) {
        int headDim = sliding ? 16 : 32;
        norm(p + "attn_norm.weight", HIDDEN);
        q8(p + "attn_q.weight", HIDDEN, HEADS * headDim);
        norm(p + "attn_q_norm.weight", headDim);
        if (hasKv) {
            q8(p + "attn_k.weight", HIDDEN, kvHeads * headDim);
            q8(p + "attn_v.weight", HIDDEN, kvHeads * headDim);
            norm(p + "attn_k_norm.weight", headDim);
        }
        q8(p + "attn_output.weight", HEADS * headDim, HIDDEN);
        norm(p + "post_attention_norm.weight", HIDDEN);
        norm(p + "ffn_norm.weight", HIDDEN);
        q4(p + "ffn_gate.weight", HIDDEN, ffn);
        q4(p + "ffn_up.weight", HIDDEN, ffn);
        q4(p + "ffn_down.weight", ffn, HIDDEN);
        norm(p + "post_ffw_norm.weight", HIDDEN);
        f32(p + "layer_output_scale.weight", 0.9, 0.05, 1);
    }

    private void shared(int vocab) {
        f32("token_embd.weight", 0, 0.2, HIDDEN, vocab);
        norm("output_norm.weight", HIDDEN);
        ByteBuffer factors = ByteBuffer.allocate(16 * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 16; i++) {
            factors.putFloat(i < 4 ? 1.0f : 1.0e30f);
        }
        tensors.add(new TensorSpec("rope_freqs.weight", new long[] {16}, 0, factors.array()));
    }

    /**
     * Replaces the last two tensors with one that holds the matrices of each expert next to each
     * other, as Google's files do for the gate and up matrices.
     */
    private void mergeExperts(String name, int experts) {
        TensorSpec second = tensors.removeLast();
        TensorSpec first = tensors.removeLast();
        int size = first.data().length / experts;
        ByteBuffer merged = ByteBuffer.allocate(2 * first.data().length);
        for (int e = 0; e < experts; e++) {
            merged.put(first.data(), e * size, size).put(second.data(), e * size, size);
        }
        long[] dims = first.ggufDims().clone();
        dims[1] *= 2;
        tensors.add(new TensorSpec(name, dims, first.ggmlType(), merged.array()));
    }

    /**
     * A mixture of experts next to the dense FFN, like the 26B A4B. The gate and up matrices of the
     * experts are merged in some layers.
     */
    static void writeMoe(Path path, boolean dequantized) throws IOException {
        SyntheticGemma4 g = new SyntheticGemma4(4, dequantized);
        List<Boolean> sliding = List.of(true, true, false);
        List<Integer> kvHeads = List.of(2, 2, 1);
        int ffn = 96;
        int expertFfn = 32;
        int experts = 6;
        Map<String, Object> kv = g.metadata(sliding, kvHeads);
        kv.put("gemma4.feed_forward_length", (long) ffn);
        kv.put("gemma4.embedding_length_per_layer_input", 0L);
        kv.put("gemma4.expert_count", (long) experts);
        kv.put("gemma4.expert_used_count", 2L);
        kv.put("gemma4.expert_feed_forward_length", (long) expertFfn);
        g.shared(vocabulary().size());
        for (int l = 0; l < sliding.size(); l++) {
            String p = "blk." + l + ".";
            g.layer(p, sliding.get(l), kvHeads.get(l), ffn, true);
            g.f32(p + "ffn_gate_inp.weight", 0, 0.5, HIDDEN, experts);
            g.norm(p + "ffn_gate_inp.scale", HIDDEN);
            g.norm(p + "post_ffw_norm_1.weight", HIDDEN);
            g.norm(p + "pre_ffw_norm_2.weight", HIDDEN);
            g.norm(p + "post_ffw_norm_2.weight", HIDDEN);
            g.q4(p + "ffn_gate_exps.weight", HIDDEN, expertFfn, experts);
            g.q4(p + "ffn_up_exps.weight", HIDDEN, expertFfn, experts);
            if (l != 1) {
                g.mergeExperts(p + "ffn_gate_up_exps.weight", experts);
            }
            g.q4(p + "ffn_down_exps.weight", expertFfn, HIDDEN, experts);
            g.f32(p + "ffn_down_exps.scale", 1, 0.3, experts);
        }
        LlmInferTestCase.writeGguf(path, kv, g.tensors);
    }

    /** Per-layer embeddings, and last layers without keys and values, like E2B and E4B. */
    static void writePerLayer(Path path, boolean dequantized) throws IOException {
        SyntheticGemma4 g = new SyntheticGemma4(2, dequantized);
        List<Boolean> sliding = List.of(true, true, false, true, false);
        List<Integer> kvHeads = List.of(1, 1, 1, 1, 1);
        List<Integer> ffn = List.of(96, 96, 96, 128, 128);
        int layers = sliding.size();
        int perLayer = 32;
        int ownKv = 3;
        int vocab = vocabulary().size();
        Map<String, Object> kv = g.metadata(sliding, kvHeads);
        kv.put("gemma4.feed_forward_length", ffn);
        kv.put("gemma4.embedding_length_per_layer_input", (long) perLayer);
        kv.put("gemma4.attention.shared_kv_layers", (long) (layers - ownKv));
        g.shared(vocab);
        g.q8("per_layer_token_embd.weight", perLayer * layers, vocab);
        g.f32("per_layer_model_proj.weight", 0, 0.1, HIDDEN, perLayer * layers);
        g.norm("per_layer_proj_norm.weight", perLayer);
        for (int l = 0; l < layers; l++) {
            String p = "blk." + l + ".";
            g.layer(p, sliding.get(l), kvHeads.get(l), ffn.get(l), l < ownKv);
            g.f32(p + "inp_gate.weight", 0, 0.15, HIDDEN, perLayer);
            g.f32(p + "proj.weight", 0, 0.15, perLayer, HIDDEN);
            g.norm(p + "post_norm.weight", HIDDEN);
        }
        LlmInferTestCase.writeGguf(path, kv, g.tensors);
    }

    /**
     * Writes both files to the directory {@code args[0]}, to run them in llama.cpp. Its quantized
     * kernels also round the activations, so exact logits need the dequantized files.
     */
    public static void main(String[] args) throws IOException {
        writeMoe(Path.of(args[0], "gemma4-moe.gguf"), false);
        writeMoe(Path.of(args[0], "gemma4-moe-f32.gguf"), true);
        writePerLayer(Path.of(args[0], "gemma4-per-layer.gguf"), false);
        writePerLayer(Path.of(args[0], "gemma4-per-layer-f32.gguf"), true);
    }
}
