# Babble LLM (`babble-llm`)

Standalone GGUF v3 LLM downloader, tokenizer, and CPU/GPU inference engine written in Babble (`BIP033`, `BIP075`, `BIP076`, `BIP092`) and compiled ahead-of-time at `-O2` via `babble-maven-plugin` into a single standalone executable JAR (`target/llm.jar`) plus a WebAssembly 3.0 + WebGPU bundle (`target/web/`). Ships an automatic `TensorBackend` SPI fallback chain ([LlmTensorBackend.java](src/main/java/org/babblelang/llm/LlmTensorBackend.java)) with zero incubator modules:

0. **Tier 0 (Native WebGPU / Vulkan / Metal / DX12 via `babble-gpu-wgpu`, optional):** when `babble-gpu-wgpu` is on the classpath (`-Pgpu` or `-cp target/llm.jar:../babble-gpu-wgpu/target/babble-gpu-wgpu-1.0-SNAPSHOT.jar`), executes zero-repack GGML quantized GEMV/GEMM (`Q4_K`/`Q6_K`/`Q8_0`/`MXFP4`), cooperative-matrix tensor-core prefill GEMM & FlashAttention (`VK_KHR_cooperative_matrix`), fused RoPE + in-place KV-cache append + Split-K GQA FlashDecode, axis-0/last-axis `addRmsNorm` pairs, two-stage device `argmax`, and single-pass `matmulIndexed` MoE shaders over JDK 25 FFM `webgpu.h` (`wgpu-native`), backed by compiler-inserted bytecode dead-tensor buffer donation (`JvmDeadTensorDonator`).
1. **Tier 1 (Native FFM `libbabble_vnni`, optional):** self-contained C11 multi-ISA quantized matmul microkernel (`Q4_K`/`Q6_K`/`Q5_K` × `Q8_K`, `Q4_0`/`Q8_0`/`MXFP4` × `Q8_0`) loaded via JDK 25 FFM `Linker.Option.critical(true)` with runtime CPUID/HWCAP dispatch (`AVX-512 VNNI` `vpdpbusd` → `AVX2+FMA` → `ARM64 DotProd` `vdotq_s32` → C11 scalar). Skips cleanly on hosts without a C compiler (`-Dbabble.llm.skipNative=true`) or when native access is denied (`--illegal-native-access=deny`), while all non-matmul tensor ops, norms, RoPE, and FlashAttention GQA run in pure `java.base` + Babble.
2. **Tier 2 (Pure `java.base`, always available):** `JvmCpuTensorBackend.INSTANCE` backed by parallel C2-auto-vectorizable `float[]` kernels (`CpuFloatKernels`) over `babble-runtime`'s shared `SpinPool`.

## Quickstart: Download and Run `DeepSeek-R1-Distill-Llama-8B`

```bash
# From the repository root (JDK 25+, Maven 3.9+; auto-builds libbabble_vnni if cc/gcc/clang is installed)
mvn install -DskipTests
mvn -f babble-llm/pom.xml package

# Recommended: Tier 1 Native VNNI/DotProd quantized matmul + pure-Babble/java.base attention & norms
# Auto-downloads ~4.69 GiB Q4_K_M to ~/.cache/babble-gguf/ with resume
java --enable-native-access=ALL-UNNAMED -Xmx4g \
  -jar babble-llm/target/llm.jar \
  --download \
  --prompt "What is 2 + 2? Answer briefly." \
  --max-tokens 256

# Multi-turn interactive chat REPL
java --enable-native-access=ALL-UNNAMED -Xmx4g \
  -jar babble-llm/target/llm.jar --download --interactive

# Pure java.base fallback (disables native FFM kernels explicitly; zero native access required)
java --illegal-native-access=deny -Dbabble.llm.native=false -Xmx4g \
  -jar babble-llm/target/llm.jar --download --prompt "What is 2 + 2?"

# Mistral 5 Nano (NemoChonk-Nano-95B-A7B-Preview, MXFP4 ~53.4 GiB single-file GGUF, or mistral-5-nano-q2 ~44.2 GiB)
java --enable-native-access=ALL-UNNAMED -Xmx4g \
  -jar babble-llm/target/llm.jar \
  --download --preset mistral-5-nano \
  --reasoning-effort high \
  --prompt "What is 2 + 2? Answer briefly." \
  --max-tokens 256

# Supervised QLoRA fine-tuning on DeepSeek-R1-Distill-Qwen-1.5B inside -Xmx4g (BIP107)
# Base Q4_K_M weights stay frozen off-heap in mmap; trains F32 LoRA adapters via std/autograd + std/nn.adamW
java --enable-native-access=ALL-UNNAMED -Xmx4g \
  -jar babble-llm/target/llm.jar \
  --download --preset deepseek-r1-1.5b \
  --finetune sft_dataset.jsonl \
  --save-lora deepseek_1.5b.balora \
  --lora-rank 8 --lora-alpha 16.0 --lora-targets q,k,v,o \
  --epochs 8 --lr 0.0008 --max-seq 256

# Run inference with a saved .balora adapter
java --enable-native-access=ALL-UNNAMED -Xmx4g \
  -jar babble-llm/target/llm.jar \
  --download --preset deepseek-r1-1.5b \
  --lora deepseek_1.5b.balora \
  --prompt "Your fine-tuned question" \
  --temp 0.0 --max-tokens 128
```

## Serve Gemma 4 with an OpenAI-Compatible API

`--serve` loads a Gemma 4 model and answers the OpenAI chat completions API, so that agents and editors can use it as a local model:

```bash
# Gemma 4 26B A4B: 25.2B parameters, of which 3.8B are active per token (Q4_0 file from Google, 14.4 GB)
java --enable-native-access=ALL-UNNAMED -Xmx8g \
  -jar babble-llm/target/llm.jar --download --preset gemma-4-26b --serve

# The same on a GPU. --gpu-layers N keeps the other layers on the CPU when the VRAM is too small
java --enable-native-access=ALL-UNNAMED -Xmx8g \
  -cp babble-llm/target/llm.jar:babble-gpu-wgpu/target/babble-gpu-wgpu-1.0-SNAPSHOT.jar \
  org.babblelang.runtime.jvm.Launcher --download --preset gemma-4-26b --serve --gpu-layers 20

curl http://127.0.0.1:8080/v1/chat/completions \
  -d '{"messages": [{"role": "user", "content": "Hello"}], "stream": true}'
```

| Endpoint                    | Notes                                                                                                                                                                                                                                                                |
|:----------------------------|:---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `POST /v1/chat/completions` | Text messages, streaming (`stream`, `stream_options.include_usage`), function calls (`tools`, `tool_choice`), `reasoning_effort` (thoughts come back as `reasoning_content`), `temperature`, `top_p`, `top_k`, `seed`, `stop`, `max_tokens`, `max_completion_tokens` |
| `GET /v1/models`            | The one loaded model. Requests may name any model                                                                                                                                                                                                                    |
| `GET /health`               | `{"status":"ok"}` once the model is loaded                                                                                                                                                                                                                           |

- The server answers one request at a time. A prompt that starts like the previous conversation only runs its new tokens.
- `--kv-cache <dir>` keeps the KV cache of the last conversation on disk. After a restart, the same conversation continues without running its prompt again, except for its last tokens (at most 63, plus what is new). Every answer writes only the pages that changed, after the client has its answer. A full page of 64 tokens takes about 28 MB for the 26B model and 4 MB for E4B. The files hold the text of the conversation as tokens, so keep the directory private. Each server needs its own directory. Files of another model, or damaged ones, are ignored and replaced.
- A streamed answer that is silent for 10 seconds, such as during a long prompt or tool call, gets an SSE comment (`: keep-alive`), so that clients don't time out. `--keep-alive <seconds>` changes this, and `0` turns it off. Answers without `stream` can't have it.
- When the client of a streamed answer disconnects, the server stops the answer at the next comment or event, and keeps the part of the prompt that it has read.
- There is no authentication, so it listens on `127.0.0.1` by default. `--host 0.0.0.0` opens it to the network.
- The context is 32,768 tokens unless `--max-seq` says otherwise. On the CPU, a full context of the 26B model takes about 3.5 GB of Java heap.
- Images and audio are refused with an error.

### Connect the Antigravity SDK

The [Antigravity SDK](https://pypi.org/project/google-antigravity/) (`pip install google-antigravity`) takes any OpenAI-compatible server:

```python
import asyncio

from google.antigravity import Agent, LocalOpenAIAgentConfig


async def main():
    config = LocalOpenAIAgentConfig(model="gemma-4-26b", base_url="http://127.0.0.1:8080/v1").lightweight()
    async with Agent(config=config) as agent:
        response = await agent.chat("Which files are in this folder?")
        print(await response.text())


asyncio.run(main())
```

### Native Build & Runtime System Properties

| Property                                 | Default                                 | Description                                                                                                                      |
|:-----------------------------------------|:----------------------------------------|:---------------------------------------------------------------------------------------------------------------------------------|
| `-Dbabble.llm.skipNative=true`           | `false`                                 | Skip compiling `libbabble_vnni` during Maven `package`/`verify` (pure-Java build)                                                |
| `-Dbabble.llm.native=auto\|force\|false` | `auto`                                  | Control native FFM kernel loading (`auto` falls back silently; `force` fails fast if unavailable; `false`/`off` disables native) |
| `-Dbabble.llm.nativeLib=<path>`          | —                                       | Load an explicit prebuilt `libbabble_vnni.{so,dylib,dll}` instead of extracting from `META-INF/native/<os>-<arch>/`              |
| `-Dbabble.vector.threads=<N>`            | auto                                    | Override `SpinPool` worker count for both decode and prefill                                                                     |
| `-Dbabble.vector.decodeThreads=<N>`      | `avail/2` (native) / `3*avail/4` (pure) | Override `SpinPool` decode worker count                                                                                          |
| `-Dbabble.vector.prefillThreads=<N>`     | `3*avail/4`                             | Override `SpinPool` prefill worker count                                                                                         |

## Named Presets & CLI Options

| Flag                       | Default          | Description                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
|:---------------------------|:-----------------|:-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `--download`               | off              | Download the selected preset (or `--url`) to `~/.cache/babble-gguf/` via resumable streaming HTTP (`std/net` `http.open`)                                                                                                                                                                                                                                                                                                                                    |
| `--preset <name>`          | `deepseek-r1-8b` | Named Hugging Face GGUF preset: `deepseek-r1-8b` (`DeepSeek-R1-Distill-Llama-8B-Q4_K_M.gguf`, ~4.69 GiB), `deepseek-r1-1.5b` (`DeepSeek-R1-Distill-Qwen-1.5B-Q4_K_M.gguf`, ~1.1 GiB), `gemma-4-26b` (`gemma-4-26B_q4_0-it.gguf`, ~13.4 GiB), `gemma-4-e4b` (`gemma-4-E4B-it-Q4_0.gguf`, ~4.3 GiB), `mistral-5-nano` (`NemoChonk-Nano-95B-A7B-Preview-MXFP4.gguf`, ~53.4 GiB), or `mistral-5-nano-q2` (`NemoChonk-Nano-95B-A7B-Preview-Q2_K.gguf`, ~44.2 GiB) |
| `--reasoning-effort <lvl>` | `high` / `none`  | Reasoning effort for Mistral 5 Nano (`low`, `high`, or `max` in `[MODEL_SETTINGS]`; default `high`), or thinking for Gemma 4 (`none`, or any other value for on; default `none`)                                                                                                                                                                                                                                                                             |
| `--url <url>`              | —                | Custom GGUF download URL (implies `--download`)                                                                                                                                                                                                                                                                                                                                                                                                              |
| `--model <path.gguf>`      | cache path       | Local GGUF v2/v3 file path                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| `--prompt <text>`          | —                | Single-shot prompt                                                                                                                                                                                                                                                                                                                                                                                                                                           |
| `--interactive`, `-i`      | off              | Interactive multi-turn REPL (`/reset` clears KV context, `/exit` quits)                                                                                                                                                                                                                                                                                                                                                                                      |
| `--chat` / `--raw`         | `--chat`         | Auto-apply DeepSeek-R1 (`<｜User｜>...<｜Assistant｜><think>\n`) or ChatML template (`--raw` disables templating)                                                                                                                                                                                                                                                                                                                                                |
| `--max-tokens <int>`       | `256`            | Maximum tokens to generate per turn                                                                                                                                                                                                                                                                                                                                                                                                                          |
| `--max-seq <int>`          | `2048` / `32768` | KV-cache sequence length cap (keeps 8B KV cache at ~536 MiB instead of 34.4 GiB for 131k context; `32768` with `--serve`)                                                                                                                                                                                                                                                                                                                                    |
| `--serve`                  | off              | Serve the OpenAI chat completions API (Gemma 4 only, see above)                                                                                                                                                                                                                                                                                                                                                                                              |
| `--host <address>`         | `127.0.0.1`      | Address that `--serve` listens on                                                                                                                                                                                                                                                                                                                                                                                                                            |
| `--port <int>`             | `8080`           | Port that `--serve` listens on                                                                                                                                                                                                                                                                                                                                                                                                                               |
| `--kv-cache <dir>`         | —                | Keep the KV cache of the last conversation in this directory and load it at the next start (Gemma 4 only, see above)                                                                                                                                                                                                                                                                                                                                         |
| `--keep-alive <seconds>`   | `10`             | Longest silence of a streamed answer before `--serve` sends a comment (`0`: no comments)                                                                                                                                                                                                                                                                                                                                                                     |
| `--temp <float>`           | `0.6` / `1.0`    | Sampling temperature (`0.0` for greedy argmax); `1.0` for Gemma 4                                                                                                                                                                                                                                                                                                                                                                                            |
| `--top-k <int>`            | `40` / `64`      | Top-k cutoff; `64` for Gemma 4                                                                                                                                                                                                                                                                                                                                                                                                                               |
| `--top-p <float>`          | `0.95`           | Top-p (nucleus) cutoff                                                                                                                                                                                                                                                                                                                                                                                                                                       |
| `--seed <int>`             | `42`             | PRNG seed (`std/sys.Lcg32`)                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| `--gpu-layers <int>`       | `-1`             | Transformer layers offloaded to GPU when `babble-gpu-wgpu` is on the classpath (`-1` = all layers / VRAM-budget prefix, `0` = CPU only)                                                                                                                                                                                                                                                                                                                      |
| `--vram-budget-mib <int>`  | `0`              | Advisory GPU VRAM budget in MiB (`> 0` calls `std/gpu.setVramBudgetBytes` for thrash-free hybrid prefix residency on oversized checkpoints)                                                                                                                                                                                                                                                                                                                  |
| `--bench`                  | off              | Run synchronized cold-startup, warmup, exact-token prefill, and fixed-length decode benchmark (`BENCH_READY` + `BENCH_JSON\|...`)                                                                                                                                                                                                                                                                                                                            |
| `--prompt-tokens <int>`    | `0`              | Exact prompt token count synthesized for `--bench` (`> 0`)                                                                                                                                                                                                                                                                                                                                                                                                   |
| `--force`                  | off              | Re-download even if a cached valid GGUF exists                                                                                                                                                                                                                                                                                                                                                                                                               |
| `--finetune <path>`        | —                | Run QLoRA supervised fine-tuning on a `.jsonl` (`{"prompt","response"}` with assistant-only response loss masking, or `{"text"}`) or `.txt` dataset                                                                                                                                                                                                                                                                                                          |
| `--save-lora <path>`       | —                | Persist trained LoRA adapter weights in `.balora` (`BALORA01`) binary format                                                                                                                                                                                                                                                                                                                                                                                 |
| `--lora <path>`            | —                | Load a `.balora` adapter for single-shot or interactive inference                                                                                                                                                                                                                                                                                                                                                                                            |
| `--lora-rank <int>`        | `8`              | LoRA low-rank bottleneck dimension $r > 0$                                                                                                                                                                                                                                                                                                                                                                                                                   |
| `--lora-alpha <float>`     | `16.0`           | LoRA scaling numerator $\alpha$ (effective scale $\alpha / r$)                                                                                                                                                                                                                                                                                                                                                                                               |
| `--lora-targets <csv>`     | `q,k,v,o`        | Comma-separated target projections (`q,k,v,o,gate,up,down` or `all`)                                                                                                                                                                                                                                                                                                                                                                                         |
| `--epochs <int>`           | `3`              | Number of fine-tuning passes over the SFT dataset                                                                                                                                                                                                                                                                                                                                                                                                            |
| `--lr <double>`            | `0.0002`         | Peak decoupled `AdamW` learning rate (`warmupCosineDecaySchedule`)                                                                                                                                                                                                                                                                                                                                                                                           |
| `--weight-decay <double>`  | `0.01`           | Decoupled `AdamW` weight decay                                                                                                                                                                                                                                                                                                                                                                                                                               |
| `--grad-clip <double>`     | `1.0`            | Global Euclidean gradient L2 norm clipping threshold                                                                                                                                                                                                                                                                                                                                                                                                         |
| `--grad-accum <int>`       | `1`              | Micro-batch gradient accumulation steps per optimizer update                                                                                                                                                                                                                                                                                                                                                                                                 |

## Architecture Highlights

- **Pure-Babble streaming downloader** ([download.ba](src/main/babble/llm/download.ba)): streams >4 GiB checkpoints over `std/net` `http.open(...)` (`mut unique HttpStream`) + `std/io`, with manual cross-host redirect handling, `HF_TOKEN` isolation, `.part` HTTP `Range` resume, progress telemetry, GGUF magic verification, and atomic rename.
- **Zero-copy 64-bit FFM mmap, shared `SpinPool`, portable multi-ISA native VNNI/DotProd & pure `java.base` fallback**: maps >4 GiB checkpoints inside `-Xmx4g` via `std/io.fs.mmapRead` (`FfmMappedRegion`), fuses sibling `[wq, wk, wv] @ x` and `[wGate, wUp] @ x` projections automatically via `-O2` `TensorOptPass` (`OP_MATMUL_MULTI`), and dispatches over `babble-runtime`'s shared [SpinPool](../babble-runtime/src/main/java/org/babblelang/runtime/jvm/SpinPool.java) into either [NativeQuantKernels](src/main/java/org/babblelang/llm/NativeQuantKernels.java) (`libbabble_vnni`, ~55 KiB, zero C threads, `GlobalSession` `MemorySegment.ofAddress` `critical(true)` calls with on-the-fly L1d 16-row micro-repacking and `16×8` broadcast-`vpdpbusd` over reusable `ThreadLocal` `Q8_K` scratch buffers) or pure `java.base` `JvmCpuTensorBackend` (`CpuFloatKernels` + C2-auto-vectorizable quantized matmul fallbacks).
- **Lazy paged head-major KV cache & pure-Babble tiled FlashAttention GQA** ([model.ba](src/main/babble/llm/model.ba), [nn.ba](src/main/babble/llm/nn.ba)): allocates 64-token (32 KiB) head-major pages on demand, runs KV-head-grouped single-pass online-softmax tiled FlashAttention GQA (`std/parallel.map` over `SpinPool` with unrolled C2-auto-vectorizable `Q·K^T` / `P·V` loops and branchless pure-Babble Cody-Waite `fastExpF`), compiler-fused single-pass `rmsNorm` (`TensorOptPass` `-O2` e-graph rules), contiguous tensor LICM hoisting for parallel RoPE, and supports `llama` (`DeepSeek-R1-Distill-Llama-8B`), `qwen2` (`DeepSeek-R1-Distill-Qwen-1.5B` / `Qwen2.5`), and `gemma3`.
- **Gemma 4 and its server** ([gemma4.ba](src/main/babble/llm/gemma4.ba), [gemma4_chat.ba](src/main/babble/llm/gemma4_chat.ba), [server.ba](src/main/babble/llm/server.ba)): runs the mixture-of-experts (26B A4B), dense (12B, 31B), and per-layer-embedding (E2B, E4B) variants for text, on the CPU, the GPU, or both. Sliding-window layers drop the KV pages that left the window, [kvstore.ba](src/main/babble/llm/kvstore.ba) saves the pages to disk for the next start, layers that share a KV cache run next to its owner, and the chat format (thoughts, tool declarations, calls, and results) is built from tokens, so text in a message can't forge control tokens.
- **Mistral 5 Nano (`nemochonk`) hybrid architecture** ([nemochonk.ba](src/main/babble/llm/nemochonk.ba)): runs `mistralai/NemoChonk-Nano-95B-A7B-Preview` (95.2B total / 6.7B active) with 3-stream wide-residual hyper-connections, Gated DeltaProduct (GDP) linear attention (depthwise causal conv1d + SiLU, parallel 24-head $r=3$ Householder delta-net recurrence over cache-line-aligned in-place `slice` BLAS-1 state buffers, Mamba2 output gate + per-head RMSNorm), NoPE sparse MQA with DeepSeek-style Lightning Indexer top-k selection, clamped squared-ReLU dense FFNs, and latent shortcut MoE (512 zero-copy 3D `MXFP4` routed experts with top-10 normalized sigmoid routing + load-balancing bias + shared expert, overlapping GPU output/shared-expert dispatches with CPU routed experts via a single per-layer DMA sync on hybrid GPU budgets).
- **Fast $O(V \log k)$ sampler & pure-Babble tokenizer** ([sampler.ba](src/main/babble/llm/sampler.ba), [tokenizer.ba](src/main/babble/llm/tokenizer.ba)): monotonic `top-k` primitive min-heap before softmax (`~0.05 ms/tok` on 128k–262k vocab), plus exact GPT-2 / Llama-3 and Mistral `tekken-num3` byte-level BPE (with O(1) prefix-bucketed `<...>` / `[...]` control token matching) alongside SentencePiece `spm`.
- **Functional QLoRA supervised fine-tuning inside `-Xmx4g`** ([lora_types.ba](src/main/babble/llm/lora_types.ba), [lora.ba](src/main/babble/llm/lora.ba), [finetune.ba](src/main/babble/llm/finetune.ba)): freezes quantized `Q4_K`/`Q6_K`/`Q8_0` base GGUF weights off-heap in `mmap`, attaches refined `LoraProj` low-rank `B @ (A @ x)` adapters (`A` Kaiming-uniform, `B = 0` for exact step-0 logit identity), differentiates per-layer Transformer blocks + 16-token chunked 151k-vocab LM-head `std/nn.crossEntropyLoss` via `std/autograd.checkpoint` + `valueAndGrad` (capping active activation heap under ~120 MiB on 28-layer 1.5B models while streaming `W_quant^T @ dY` over `SpinPool`), updates adapters functionally with `std/nn.adamW` + `warmupCosineDecaySchedule` + `clipByGlobalNorm`, and serializes `.balora` (`BALORA01`) files for `--lora` inference.

## Benchmarks

See [BENCHMARKS.md](BENCHMARKS.md) for the full 3-model (`Qwen-1.5B`, `Llama-8B`, `NemoChonk-95B`) × 6-mode (`java.base` pure Java, Java FFM `AVX-512 VNNI`, Java `babble-gpu-wgpu` Vulkan, and `llama.cpp` `--no-repack`, `--repack`, Vulkan) benchmark report generated by [scripts/benchmark_llm.py](scripts/benchmark_llm.py):

```bash
python3 babble-llm/scripts/benchmark_llm.py --download
```
