# Babble LLM (`babble-llm`)

Standalone GGUF v3 LLM downloader, tokenizer, and CPU inference engine written mostly in Babble (`BIP033`, `BIP075`) and compiled ahead-of-time at `-O2` via `babble-maven-plugin` into a single standalone executable JAR (`target/llm.jar`). Runs out of the box on plain `java.base`, and automatically activates AVX-512 / AVX2 SIMD kernels (`VectorTensorBackend` via `TensorBackend` SPI) when launched with `--add-modules jdk.incubator.vector`.

## Quickstart: Download and Run `DeepSeek-R1-Distill-Llama-8B`

```bash
# From the repository root (JDK 25+, Maven 3.9+)
mvn install -DskipTests
mvn -f babble-llm/pom.xml package

# Single-shot prompt with SIMD acceleration (recommended; ~9.9–10.0 tok/s decode, ~42–67 tok/s prefill on Ryzen 9 9955HX3D)
# Auto-downloads ~4.69 GiB Q4_K_M to ~/.cache/babble-gguf/ with resume
java --add-modules jdk.incubator.vector -Xmx4g -jar babble-llm/target/llm.jar \
  --download \
  --prompt "What is 2 + 2? Answer briefly." \
  --max-tokens 256

# Multi-turn interactive chat REPL
java --add-modules jdk.incubator.vector -Xmx4g -jar babble-llm/target/llm.jar --download --interactive

# Pure java.base fallback (no incubator modules required; ~4.4 tok/s decode)
java -Xmx4g -jar babble-llm/target/llm.jar --download --prompt "What is 2 + 2?"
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
- **Zero-copy 64-bit FFM mmap, `SpinPool`, fused multi-output GEMV & Broadcast-FMA `12×32` prefill GEMM**: maps >4 GiB checkpoints inside `-Xmx4g` via `std/io.fs.mmapRead` (`FfmMappedRegion`), dispatches fused QKV / Gate+Up decode GEMV (`129` barriers/token) and `M=64` zero-transpose Broadcast-FMA `12×32` (AVX-512) / `6×16` (AVX2) prefill GEMM over an adaptive persistent [SpinPool](src/main/java/org/babblelang/llm/vector/SpinPool.java) (tunable via `-Dbabble.vector.threads`, `-Dbabble.vector.decodeThreads`, `-Dbabble.vector.prefillThreads`), with automatic `java.base` fallback to `JvmCpuTensorBackend` when `--add-modules jdk.incubator.vector` is omitted.
- **Lazy paged head-major KV cache & AVX-512 / `BIP043`-verified parallel GQA** ([model.ba](src/main/babble/llm/model.ba), [VectorGqaKernels.java](src/main/java/org/babblelang/llm/vector/VectorGqaKernels.java), [nn.ba](src/main/babble/llm/nn.ba)): allocates 64-token (32 KiB) head-major pages on demand, runs register-resident AVX-512 decode and single-barrier `GQA-Group4` prefill attention (with page-hoisted `std/parallel.map` pure-Babble fallback) plus parallel AVX-512 `silu`/`exp`/`rmsNorm` ([VectorElementwiseKernels.java](src/main/java/org/babblelang/llm/vector/VectorElementwiseKernels.java)), and supports `llama` (`DeepSeek-R1-Distill-Llama-8B`), `qwen2` (`DeepSeek-R1-Distill-Qwen-1.5B` / `Qwen2.5`), and `gemma`.
- **Fast $O(V \log k)$ sampler & pure-Babble tokenizer** ([sampler.ba](src/main/babble/llm/sampler.ba), [tokenizer.ba](src/main/babble/llm/tokenizer.ba)): monotonic `top-k` primitive min-heap before softmax (`~0.05 ms/tok` on 128k vocab), plus exact GPT-2 / Llama-3 byte-level BPE alongside SentencePiece `spm`.
