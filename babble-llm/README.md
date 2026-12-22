# Babble LLM (`babble-llm`)

Standalone GGUF v3 LLM downloader, tokenizer, and CPU inference engine written mostly in Babble (`BIP033`, `BIP075`) and compiled ahead-of-time at `-O2` via `babble-maven-plugin` into a single standalone executable JAR (`target/llm.jar`). Ships a `java.base`-only 3-tier automatic `TensorBackend` SPI chain ([LlmTensorBackend.java](src/main/java/org/babblelang/llm/LlmTensorBackend.java)):

1. **Tier 1 (Native FFM `libbabble_vnni`, optional):** self-contained C11 multi-ISA quantized matmul microkernel (`Q4_K`/`Q6_K`/`Q5_K` × `Q8_K`, `Q4_0`/`Q8_0` × `Q8_0`) loaded via JDK 25 FFM `Linker.Option.critical(true)` with runtime CPUID/HWCAP dispatch (`AVX-512 VNNI` `vpdpbusd` → `AVX2+FMA` → `ARM64 DotProd` `vdotq_s32` → C11 scalar). Works even when `--add-modules jdk.incubator.vector` is omitted, and skips cleanly on hosts without a C compiler (`-Dbabble.llm.skipNative=true`) or when native access is denied (`--illegal-native-access=deny`).
2. **Tier 2 (Pure-Java SIMD, optional):** `VectorTensorBackend` (`jdk.incubator.vector` AVX-512 / AVX2 FP32 + paged GQA + elementwise), loaded reflectively so omitting the incubator module never throws `LinkageError`.
3. **Tier 3 (Pure `java.base`, always available):** `JvmCpuTensorBackend.INSTANCE`.

## Quickstart: Download and Run `DeepSeek-R1-Distill-Llama-8B`

```bash
# From the repository root (JDK 25+, Maven 3.9+; auto-builds libbabble_vnni if cc/gcc/clang is installed)
mvn install -DskipTests
mvn -f babble-llm/pom.xml package

# Recommended: Tier 1 Native VNNI/DotProd + Tier 2 Vector GQA/elementwise
# (~10.6–11.0 tok/s decode, ~83–147 tok/s prefill on Ryzen 9 9955HX3D — ~86–92% of llama.cpp)
# Auto-downloads ~4.69 GiB Q4_K_M to ~/.cache/babble-gguf/ with resume
java --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED -Xmx4g \
  -jar babble-llm/target/llm.jar \
  --download \
  --prompt "What is 2 + 2? Answer briefly." \
  --max-tokens 256

# Multi-turn interactive chat REPL
java --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED -Xmx4g \
  -jar babble-llm/target/llm.jar --download --interactive

# Native-only without incubator modules (no --add-modules jdk.incubator.vector required)
java --enable-native-access=ALL-UNNAMED -Xmx4g \
  -jar babble-llm/target/llm.jar --download --prompt "What is 2 + 2?"

# Pure-Java SIMD fallback (disables native FFM kernels explicitly; ~9.9–10.0 tok/s decode)
java --add-modules jdk.incubator.vector -Dbabble.llm.native=false -Xmx4g \
  -jar babble-llm/target/llm.jar --download --prompt "What is 2 + 2?"

# Pure java.base fallback (no incubator modules, no native access; ~4.4 tok/s decode)
java -Dbabble.llm.native=false -Xmx4g -jar babble-llm/target/llm.jar --download --prompt "What is 2 + 2?"
```

### Native Build & Runtime System Properties

| Property                                 | Default                                 | Description                                                                                                                      |
|:-----------------------------------------|:----------------------------------------|:---------------------------------------------------------------------------------------------------------------------------------|
| `-Dbabble.llm.skipNative=true`           | `false`                                 | Skip compiling `libbabble_vnni` during Maven `package`/`verify` (pure-Java build)                                                |
| `-Dbabble.llm.native=auto\|force\|false` | `auto`                                  | Control native FFM kernel loading (`auto` falls back silently; `force` fails fast if unavailable; `false`/`off` disables native) |
| `-Dbabble.llm.nativeLib=<path>`          | —                                       | Load an explicit prebuilt `libbabble_vnni.{so,dylib,dll}` instead of extracting from `META-INF/native/<os>-<arch>/`              |
| `-Dbabble.vector.threads=<N>`            | auto                                    | Override `SpinPool` worker count for both decode and prefill                                                                     |
| `-Dbabble.vector.decodeThreads=<N>`      | `avail/2` (native) / `3*avail/4` (SIMD) | Override `SpinPool` decode worker count                                                                                          |
| `-Dbabble.vector.prefillThreads=<N>`     | `3*avail/4`                             | Override `SpinPool` prefill worker count                                                                                         |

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
- **Zero-copy 64-bit FFM mmap, `SpinPool`, portable multi-ISA native VNNI/DotProd & pure-Java SIMD fallback**: maps >4 GiB checkpoints inside `-Xmx4g` via `std/io.fs.mmapRead` (`FfmMappedRegion`), dispatches fused QKV / Gate+Up decode GEMV (`129` barriers/token) and `M=256` fused prefill GEMM over a shared adaptive persistent [SpinPool](src/main/java/org/babblelang/llm/SpinPool.java) into either [NativeQuantKernels](src/main/java/org/babblelang/llm/NativeQuantKernels.java) (`libbabble_vnni`, ~55 KiB, zero C threads, `GlobalSession` `MemorySegment.ofAddress` `critical(true)` calls with on-the-fly L1d 16-row micro-repacking and `16×8` broadcast-`vpdpbusd` over reusable `ThreadLocal` `Q8_K` scratch buffers) or pure-Java Broadcast-FMA `12×32` (AVX-512) / `6×16` (AVX2) in [VectorGemmKernels](src/main/java/org/babblelang/llm/vector/VectorGemmKernels.java), with automatic `java.base` fallback to `JvmCpuTensorBackend`.
- **Lazy paged head-major KV cache & AVX-512 / `BIP043`-verified parallel GQA** ([model.ba](src/main/babble/llm/model.ba), [VectorGqaKernels.java](src/main/java/org/babblelang/llm/vector/VectorGqaKernels.java), [nn.ba](src/main/babble/llm/nn.ba)): allocates 64-token (32 KiB) head-major pages on demand, runs register-resident AVX-512 decode and single-barrier `GQA-Group4` prefill attention (with page-hoisted `std/parallel.map` pure-Babble fallback) plus parallel AVX-512 `silu`/`exp`/`rmsNorm` ([VectorElementwiseKernels.java](src/main/java/org/babblelang/llm/vector/VectorElementwiseKernels.java)), and supports `llama` (`DeepSeek-R1-Distill-Llama-8B`), `qwen2` (`DeepSeek-R1-Distill-Qwen-1.5B` / `Qwen2.5`), and `gemma`.
- **Fast $O(V \log k)$ sampler & pure-Babble tokenizer** ([sampler.ba](src/main/babble/llm/sampler.ba), [tokenizer.ba](src/main/babble/llm/tokenizer.ba)): monotonic `top-k` primitive min-heap before softmax (`~0.05 ms/tok` on 128k vocab), plus exact GPT-2 / Llama-3 byte-level BPE alongside SentencePiece `spm`.
