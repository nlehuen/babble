# Babble LLM (`examples/llm`)

Standalone GGUF v3 LLM downloader, tokenizer, and CPU inference engine written mostly in Babble (`BIP033`, `BIP075`) and compiled ahead-of-time at `-O2` via `babble-maven-plugin` into a single `java.base`-only executable JAR (`target/llm.jar`).

## Quickstart: Download and Run `DeepSeek-R1-Distill-Llama-8B`

```bash
# From the repository root (JDK 25+, Maven 3.9+)
mvn install -DskipTests
mvn -f examples/llm/pom.xml package

# Single-shot prompt (auto-downloads ~4.69 GiB Q4_K_M to ~/.cache/babble-gguf/ with resume)
java -Xmx4g -jar examples/llm/target/llm.jar \
  --download \
  --prompt "What is 2 + 2? Answer briefly." \
  --max-tokens 256

# Multi-turn interactive chat REPL
java -Xmx4g -jar examples/llm/target/llm.jar --download --interactive
```

## Named Presets & CLI Options

| Flag                  | Default          | Description                                                                                                                                                                            |
|:----------------------|:-----------------|:---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `--download`          | off              | Download the selected preset (or `--url`) to `~/.cache/babble-gguf/` via resumable streaming HTTP (`std/net` `http.open`)                                                              |
| `--preset <name>`     | `deepseek-r1-8b` | Named Hugging Face GGUF preset: `deepseek-r1-8b` (`DeepSeek-R1-Distill-Llama-8B-Q4_K_M.gguf`, ~4.69 GiB) or `deepseek-r1-1.5b` (`DeepSeek-R1-Distill-Qwen-1.5B-Q4_K_M.gguf`, ~1.1 GiB) |
| `--url <url>`         | —                | Custom GGUF download URL (implies `--download`)                                                                                                                                        |
| `--model <path.gguf>` | cache path       | Local GGUF v2/v3 file path                                                                                                                                                             |
| `--prompt <text>`     | —                | Single-shot prompt                                                                                                                                                                     |
| `--interactive`, `-i` | off              | Interactive multi-turn REPL (`/reset` clears KV context, `/exit` quits)                                                                                                                |
| `--chat` / `--raw`    | `--chat`         | Auto-apply DeepSeek-R1 (`<｜User｜>...<｜Assistant｜><think>\n`) or ChatML template (`--raw` disables templating)                                                                          |
| `--max-tokens <int>`  | `256`            | Maximum tokens to generate per turn                                                                                                                                                    |
| `--max-seq <int>`     | `2048`           | KV-cache sequence length cap (keeps 8B KV cache at ~536 MiB instead of 34.4 GiB for 131k context)                                                                                      |
| `--temp <float>`      | `0.6`            | Sampling temperature (`0.0` for greedy argmax)                                                                                                                                         |
| `--top-k <int>`       | `40`             | Top-k cutoff                                                                                                                                                                           |
| `--top-p <float>`     | `0.95`           | Top-p (nucleus) cutoff                                                                                                                                                                 |
| `--seed <int>`        | `42`             | PRNG seed (`std/sys.Lcg32`)                                                                                                                                                            |
| `--force`             | off              | Re-download even if a cached valid GGUF exists                                                                                                                                         |

## Architecture Highlights

- **Pure-Babble streaming downloader** ([download.ba](src/main/babble/llm/download.ba)): streams >4 GiB checkpoints over `std/net` `http.open(...)` (`mut unique HttpStream`) + `std/io`, with manual cross-host redirect handling, `HF_TOKEN` isolation, `.part` HTTP `Range` resume, progress telemetry, GGUF magic verification, and atomic rename.
- **Zero-copy 64-bit FFM mmap & parallel quantized GEMV**: maps >4 GiB checkpoints inside `-Xmx4g` via `std/io.fs.mmapRead` (`FfmMappedRegion`) and runs parallel `MemorySegment`-hoisted `Q4_K` / `Q5_K` / `Q6_K` / `Q4_0` / `Q8_0` dot products directly over the mapped file.
- **Unified dense GQA decoder** ([model.ba](src/main/babble/llm/model.ba), [nn.ba](src/main/babble/llm/nn.ba)): supports `llama` (Llama 3 / 3.1 / `DeepSeek-R1-Distill-Llama-8B` with interleaved `NORM` RoPE, `rope_freqs.weight`, standard RMSNorm, SwiGLU), `qwen2` (`DeepSeek-R1-Distill-Qwen-1.5B` / `Qwen2.5` with optional QKV biases and `NEOX` RoPE), and `gemma`.
- **Pure-Babble tokenizer** ([tokenizer.ba](src/main/babble/llm/tokenizer.ba)): exact GPT-2 / Llama-3 byte-level BPE (`tokenizer.ggml.merges`, `tokenizer.ggml.token_type` special-token splitting, Llama-3 pre-tokenizer, streaming UTF-8 decoder) alongside SentencePiece `spm`.
