# BIP075: Streaming HTTP and Real-World `DeepSeek-R1-Distill-Llama-8B` LLM Inference (`babble-llm`)

|                |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |
|----------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**        | 075                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                |
| **Date**       | 2026-12-21                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| **Status**     | Implemented (`BIP075-D1`–`D13` settled; `BIP075-I1`–`I10` landed and verified live on `DeepSeek-R1-Distill-Llama-8B-Q4_K_M.gguf`)                                                                                                                                                                                                                                                                                                                                                                                  |
| **Depends on** | Tensors with dimensional safety & 64-bit `mmap` ([bip033_tensors.md](bip033_tensors.md)), Standard Library `std/io` / `std/net` ([bip051_standard-library.md](bip051_standard-library.md)), 2×3 capabilities ([bip053_unified-capabilities-alias-heap-and-typed-tree.md](bip053_unified-capabilities-alias-heap-and-typed-tree.md)), and JDK 25 LTS ([bip074_upgrading-minimum-jdk-to-25.md](bip074_upgrading-minimum-jdk-to-25.md)); amends `std/net` in [bip051_standard-library.md](bip051_standard-library.md) |
| **Scope**      | End-to-end downloading and interactive CPU inference of real multi-gigabyte open-weight GGUF checkpoints — headlined by **`DeepSeek-R1-Distill-Llama-8B`** (`Q4_K_M`, ~4.92 GiB) — written mostly in Babble inside `babble-llm/`, backed by first-class `std/net` HTTP response streaming (`http.open(...) -> mut unique HttpStream`) and strictly `java.base`-only `MemorySegment`-hoisted parallel quantized GEMV in `babble-runtime`                                                                            |

---

## 1. Executive Summary

[`BIP033`](bip033_tensors.md) delivered core `float16`/`bfloat16` scalars, dimensionally-safe `tensor` types, 64-bit FFM `mmap`, GGML quantized storage (`Q4_0`, `Q8_0`, `Q4_K`, `Q5_K`, `Q6_K`), and an initial dogfood project (`examples/gguf_infer/`) verified on synthetic dense Gemma-style fixtures.

Auditing what is needed to download and run a **real production 8B GGUF checkpoint** (`DeepSeek-R1-Distill-Llama-8B-Q4_K_M.gguf`, ~4.92 GiB, ungated) mostly in Babble revealed five concrete gaps:

1. **`std/net` cannot stream HTTP responses >2 GiB:** `net.jvm.ba` reads the entire response body via `stream.readAllBytes()` into a JVM `byte[]` with a fixed 15 s read timeout — guaranteed `OutOfMemoryError` on a 4.92 GiB GGUF download — and lacks manual cross-host redirect control (needed to strip `Authorization` headers when Hugging Face redirects to its CDN).
2. **Critical CPU quantized GEMV bottleneck in `babble-runtime`:** `JvmCpuTensorBackend.matmul` only dispatches `x.matmul(w.transpose(0, 1))` (mmap on right operand) to parallel fused `QuantizationKernels.dotRowFloat`, causing `w.matmul(x)` (mmap on left operand) to fall through to single-threaded element-by-element `matmulGeneric`. Furthermore, `QuantizationKernels` reads every quantized byte through the `MappedRegion.getByte` interface, paying a virtual call and a volatile `AtomicBoolean.get()` check per byte (~5 billion volatile loads per 8B decode token) instead of hoisting `MappedRegion.nativeSegment()` once per row.
3. **Llama 3.1 / Qwen2 architectural parity:** `DeepSeek-R1-Distill-Llama-8B` uses Llama 3.1 conventions — standard RMSNorm (`x * rsqrt(mean(x^2) + eps) * w`, `eps = 1e-5`), SwiGLU (`.silu()`), GGML interleaved `NORM` RoPE (`(2*i, 2*i+1)` rather than split-half `NEOX`), precomputed `rope_freqs.weight` Llama-3 frequency scaling (`rope.freq_base = 500000.0`), and full causal attention — while `DeepSeek-R1-Distill-Qwen-1.5B` / `Qwen2.5` adds only optional QKV biases and `NEOX` RoPE.
4. **34 GiB KV-cache over-allocation:** Pre-allocating KV caches for the full GGUF `context_length` (`131072` on Llama 3.1) allocates `32 * 2 * 131072 * 8 * 128 * 4 B = 34.4 GiB` of heap arrays before the first token.
5. **128k GPT-2 byte-level BPE tokenizer & CLI ergonomics:** `DeepSeek-R1-Distill-Llama-8B` uses `tokenizer.ggml.model = "gpt2"` (128,256 vocab, ~280k `tokenizer.ggml.merges` rules, `tokenizer.ggml.token_type` special tokens including `<｜begin▁of▁sentence｜>`, `<｜User｜>`, `<｜Assistant｜>`, `<think>`, `</think>`, and GPT-2 byte-to-Unicode encoding), plus streaming UTF-8 output and interactive multi-turn chat.

```mermaid
flowchart LR
    HF["Hugging Face CDN\n(bartowski/...-Q4_K_M.gguf)"] -->|"std/net http.open() stream\n+ Range resume (download.ba)"| Disk["~/.cache/babble-gguf/*.gguf\n(4.92 GiB)"]
    Disk -->|"64-bit FFM mmap\n(std/io MappedFile)"| GGUF["GGUF v3 Parser\n(gguf.ba)"]
    GGUF --> Tok["Pure-Babble GPT-2 BPE\n+ Special Tokens\n(tokenizer.ba)"]
    GGUF --> Model["Unified Llama 3.1 / Qwen2 / Gemma\nGQA + Interleaved/NEOX RoPE\n+ SwiGLU/GeGLU + Capped KV Cache\n(model.ba, nn.ba)"]
    Model -->|"MemorySegment-hoisted\nParallel Fused Q4_K/Q6_K GEMV\n(babble-runtime)"| Out["Top-K / Top-P / Temp Sampler\n+ Streaming UTF-8 CLI & REPL\n(sampler.ba, main.ba)"]
```

---

## 2. Settled Design Decisions (`BIP075-D1`–`D8`)

### `BIP075-D1`: End-to-End LLM Inference + Targeted Runtime and `std/net` Enablers

`BIP075` delivers both a real-world end-to-end LLM CLI/REPL (`babble-llm/`) and the minimal, general-purpose platform fixes exposed by dogfooding: streaming HTTP in `std/net` (`BIP075-D2`), a single curated JDK axiom (`HttpURLConnection.setInstanceFollowRedirects`), and strictly `java.base`-only quantized GEMV optimizations in `babble-runtime` (`BIP075-D3`). All GGUF parsing, resumable download orchestration, BPE tokenization, Transformer math, chat templating, sampling, and CLI/REPL logic are written in Babble.

### `BIP075-D2`: First-Class `std/net` Streaming via `http.open(req): mut unique HttpStream`

Amending [`BIP051`](bip051_standard-library.md), `std/net` adds streaming HTTP response consumption rather than baking file-download policy into `std/net`:

* Extend `HttpRequest` with optional fields (preserving source compatibility with existing callers):
  * `followRedirects: bool = true`
  * `readTimeoutMs: int = 15000` (with `0` or custom values such as `60000` for large streaming bodies)
* Add `HttpStream` implementing `io.Reader` and `Closer` (with `status: int`, `headers: shared map of (string, string)`, `contentLength: long` returning `-1L` when unknown, `read(...)`, and `close()`), returned as `mut unique HttpStream` from `HttpClient.open(req: HttpRequest): mut unique HttpStream`.
* On JVM (`std/net.jvm.ba`), `JvmHttpClient.open` stores the active `HttpURLConnection` + `InputStream` in thread-safe handle tables (matching `TcpStream` and `JvmFileReader` so `io.using(net.http.open(req), ...)` is borrow-clean under `BIP053`), sets `conn.setInstanceFollowRedirects(req.followRedirects)` (via a 1-line curated axiom in `babble-core/src/main/java/org/babblelang/axioms/java/net/curated.ba`), and streams directly without buffering the body in RAM.
* `babble-llm/src/main/babble/llm/download.ba` is therefore **100% idiomatic Babble** (`import("std/net")`, `import("std/io")`, `import("std/time")`, `import("std/sys")` — zero direct `java.net.*` or `java.io.*` imports):
  * Manually follows up to 10 `301`/`302`/`303`/`307`/`308` redirects with `followRedirects = false`, resolving relative `Location` headers and attaching `Authorization: Bearer $HF_TOKEN` only to `huggingface.co` (never leaking credentials to CDN redirect targets).
  * Resumes interrupted downloads via `<dest>.part` + `Range: bytes=<offset>-` (`206 Partial Content` appends via `io.fs.openWrite(partPath, true)`, `200 OK` restarts from zero, `416` handles already-complete files).
  * Streams in 1 MiB chunks, reports throttled progress (`MiB / total`, `%`, `MiB/s`, `ETA`) to `io.stderr`, verifies GGUF magic (`0x46554747`) and expected byte count, and atomically renames `.part` → final `.gguf`.

### `BIP075-D3`: Strictly `java.base`-Only `MemorySegment`-Hoisted Parallel Quantized GEMV

Keep `babble-runtime` strictly `java.base`-only with zero incubator flags (`jdk.incubator.vector`) and zero native libraries:

1. **Symmetric left-operand quantized GEMV (`JvmCpuTensorBackend.java`):** Add `matmulFusedQuantizedLeft(...)` when `a2.storage().format().isMmap() && sA.length == 2 && a2.stridesInternal()[0] == (long) k && a2.stridesInternal()[1] == 1L`. Parallelize over output rows `0..<m` via `ForkJoinPool.commonPool()` when `m * n * k >= PARALLEL_WORK_THRESHOLD && m >= 64`, calling `QuantizationKernels.dotRowFloat(...)` with fixed per-row summation order (preserving bit-identical determinism across `interpret`, `-O0`, `-O1`, `-O2`).
2. **Hoisted `MemorySegment` & factored inner loops (`QuantizationKernels.java`):** In `dotRowFloat`, hoist `MemorySegment seg = r.nativeSegment()` once per row (falling back to `MappedRegion` reads when `seg == null` for `HeapByteMappedRegion`). Read bytes/half-floats directly from `seg` (`ValueLayout.JAVA_BYTE` / unaligned little-endian `SHORT_LE`), eliminating per-byte volatile `closed.get()` checks and virtual dispatch. Factor `d1`/`m1` out of the 32-weight inner loops in `dotQ4_K` (`d1 * sumQ1X - m1 * sumX1 + d2 * sumQ2X - m2 * sumX2`), `dotQ5_K`, and `dotQ6_K` so HotSpot C2 auto-vectorizes the inner loops.
3. **Zero-boxing mmap materialization (`Tensor.java`):** In `copyContiguous()`, add a fast path when `contiguous && dtype == DType.FLOAT && storage.format().isMmap()` that calls `QuantizationKernels.dequantizeRow(...)` directly into `outStore.floatArray()`, avoiding per-element `Float` boxing on `tokenEmbd.index(0, tokenId).contiguous()`.

### `BIP075-D4`: Unified `llama` + `qwen2` + `gemma` Dense GQA Decoder

Extend `model.ba` and `nn.ba` into one clean architecture-parameterized dense GQA decoder driven by GGUF metadata (`general.architecture`):

|        Feature        |          `llama` (`DeepSeek-R1-Distill-Llama-8B`, Llama 3/3.1/3.2, SmolLM2)           |   `qwen2` (`DeepSeek-R1-Distill-Qwen-1.5B`, Qwen2.5)    |      `gemma` / `gemma4` (existing parity)      |
|-----------------------|---------------------------------------------------------------------------------------|---------------------------------------------------------|------------------------------------------------|
| **RMSNorm**           | `x * rsqrt(mean(x^2) + eps) * w` (`eps = 1e-5` default)                               | `x * rsqrt(mean(x^2) + eps) * w` (`eps = 1e-6` default) | `x * rsqrt(mean(x^2) + eps) * (1 + w)`         |
| **FFN activation**    | SwiGLU: `wDown @ (silu(wGate @ x) * (wUp @ x))`                                       | SwiGLU: `wDown @ (silu(wGate @ x) * (wUp @ x))`         | GeGLU: `wDown @ (gelu(wGate @ x) * (wUp @ x))` |
| **RoPE layout**       | GGML `NORM` interleaved pairs `(2*i, 2*i+1)`                                          | `NEOX` split-half `(i, i + half)`                       | `NEOX` split-half `(i, i + half)`              |
| **RoPE freq scaling** | Optional `rope_freqs.weight` (`[headDim/2]`) divisors + `rope.freq_base` (`500000.0`) | `rope.freq_base` (`10000.0` / `1000000.0`)              | Dual local/global `freq_base`                  |
| **QKV biases**        | Absent (`null`)                                                                       | Optional `attn_q.bias`, `attn_k.bias`, `attn_v.bias`    | Absent (`null`)                                |
| **Embedding scale**   | `1.0`                                                                                 | `1.0`                                                   | `sqrt(hiddenDim)`                              |
| **Attention window**  | Full causal (`slidingWindow = 0`)                                                     | Full causal (`slidingWindow = 0`)                       | Alternating local sliding / global             |

Inverse RoPE frequencies (`invFreq[headDim/2]`) are precomputed once at model load (incorporating `rope_freqs.weight` when present), eliminating `math.pow` from every attention step.

Gemma 4 does not fit this decoder: layers differ in head size, KV heads, and FFN width, some layers share a KV cache, and the 26B model adds routed experts. It has its own decoder ([gemma4.ba](../../../babble-llm/src/main/babble/llm/gemma4.ba)), and `--serve` exposes it through an OpenAI-compatible API (see the [babble-llm README](../../../babble-llm/README.md)).

### `BIP075-D5`: Exact Pure-Babble GPT-2 Byte-Level BPE Tokenizer

Extend `gguf.ba` to read `tokenizer.ggml.merges` (`VT_ARRAY` of `VT_STRING`) and `tokenizer.ggml.token_type` (`VT_ARRAY` of `VT_INT32`), and extend `tokenizer.ba` to dispatch on `tokenizer.ggml.model` (`"gpt2"` vs `"llama"`/`"spm"`):

* **GPT-2 256-byte bijection table** built purely in Babble (`0x20` ↔ `U+0120` `Ġ`, `0x0A` ↔ `U+010A` `Ċ`, etc.).
* **Special / control token splitting before BPE:** Tokens marked with `token_type == 3` (control) or `token_type == 4` (user-defined) — including `<｜begin▁of▁sentence｜>`, `<｜end▁of▁sentence｜>`, `<｜User｜>`, `<｜Assistant｜>`, `<think>`, `</think>` — are matched greedily before BPE so chat templates tokenize to exact single special token IDs.
* **Pure-Babble Llama-3 pre-tokenizer & BPE merge loop:** Segments ordinary text into contractions (`'s`, `'t`, `'re`, `'ve`, `'m`, `'ll`, `'d`), letter runs, 1–3 digit runs, punctuation/newline runs, and whitespace runs without `java.util.regex`, converts each chunk's UTF-8 bytes via the GPT-2 table, and iteratively merges the lowest-rank adjacent pair in `mergeRanks: map of (string, int)`.
* **Streaming UTF-8 decoder:** Buffers incomplete multi-byte UTF-8 sequences across consecutive `decodeTokenStream(id)` calls so multi-byte characters split across BPE tokens render cleanly as soon as complete.

### `BIP075-D6`: Rich CLI, `--interactive` REPL, Presets, and Capped KV Cache

`babble-llm/target/llm.jar` exposes a self-contained CLI and multi-turn chat REPL:

* **Named presets** (plus arbitrary `--url <url>` and `--model <path.gguf>`):
  * `deepseek-r1-8b` *(default)*: `bartowski/DeepSeek-R1-Distill-Llama-8B-GGUF` `DeepSeek-R1-Distill-Llama-8B-Q4_K_M.gguf` (~4.92 GiB)
  * `deepseek-r1-1.5b`: `bartowski/DeepSeek-R1-Distill-Qwen-1.5B-GGUF` `DeepSeek-R1-Distill-Qwen-1.5B-Q4_K_M.gguf` (~1.1 GiB)
* **Flags:** `--download`, `--preset <name>`, `--url <url>`, `--model <path>`, `--prompt <text>`, `--interactive`, `--chat` (default when `<｜User｜>` exists in vocab), `--raw`, `--max-tokens <int>` (default `256`), `--max-seq <int>` (default `2048` — ~536 MiB KV cache on 8B instead of 34.4 GiB!), `--temp <float>` (default `0.6`), `--top-k <int>` (default `40`), `--top-p <float>` (default `0.95`), `--seed <int>` (default `42`), `--force`.
* **Live output & telemetry:** Streams decoded UTF-8 tokens immediately via `io.stdout.write` + `io.stdout.flush()`, and prints prefill and decode speed (`tok/s`) to `io.stderr` via `std/time`.

### `BIP075-D7`: Hermetic CI + Live Local 4.92 GiB Verification

* **CI stays 100% hermetic (zero external network):**
  * `babble-runtime` & `std/net` unit + `.batest.md` tests verify `matmulFusedQuantizedLeft`, `MemorySegment`-hoisted `Q4_0`/`Q8_0`/`Q4_K`/`Q5_K`/`Q6_K`, `copyContiguous` mmap slices, and `std/net` `http.open` streaming + `followRedirects` against an ephemeral localhost server.
  * `babble-llm` JUnit suite verifies synthetic **Llama 3.1** (`Q4_K` + `Q6_K` + `rope_freqs.weight` + GPT-2 BPE merges + DeepSeek special tokens), **Qwen2** (QKV bias + `NEOX` RoPE), and existing **Gemma** fixtures bit-identically across `interpret`, `-O0`, `-O1`, and `-O2`, plus an ephemeral localhost HTTP server testing `download.ba`'s 302 redirect, `Authorization` stripping, `206 Partial Content` `.part` resume, GGUF magic validation, and atomic rename.
* **Live manual smoke test during implementation:** Download the real 4.92 GiB `DeepSeek-R1-Distill-Llama-8B-Q4_K_M.gguf` into `~/.cache/babble-gguf/` and run `java -Xmx4g -jar babble-llm/target/llm.jar --download --prompt "How many r's are in strawberry?" --max-tokens 256` to verify real coherent `<think>...</think>` reasoning, streaming output, `<4 GiB` heap ceiling, and measured tokens/sec.

### `BIP075-D8`: Move `examples/gguf_infer/` → `babble-llm/`

Move the standalone dogfood project from `examples/gguf_infer/` (`babble-gguf-infer`, `gguf-infer.jar`, package `gguf_infer/`) to top-level **`babble-llm/`** (`org.babblelang:babble-llm`, `llm.jar`, package `llm/`, Java package `org.babblelang.llm`, matching `babble-zstd/`), updating `.github/workflows/maven.yml`, `src/tools/ci_gate.sh`, `AGENTS.md`, `README.md`, `docs/ARCHITECTURE.md`, and cross-references in `docs/design/` cleanly.

### `BIP075-D9`: Optional `jdk.incubator.vector` `VectorTensorBackend` SPI, Batched Prefill, Paged Parallel GQA & Fast Top-K Sampler (Landed in `BIP075-I6`)

Round 1 profiling of `DeepSeek-R1-Distill-Llama-8B-Q4_K_M.gguf` (`3.7 tok/s` greedy decode, `2.6 tok/s` sampled decode, `2.3 tok/s` at `pos = 1500`, `3.2 tok/s` prefill) established the hardware DRAM roofline on the Ryzen 9 9955HX3D benchmark host (**58.02 GB/s** at 16 threads → **`12.5 tok/s` / `80.0 ms/tok`** hard decode ceiling across the `4.617 GB` active working set) and motivated a three-part optimization pass (`BIP075-I6`) while keeping `babble-runtime` strictly `java.base`-only:

* **Optional SIMD `TensorBackend` SPI (`VectorTensorBackend`):** Lives inside the LLM artifact and registers via `META-INF/services/org.babblelang.runtime.tensor.TensorBackend`. Uses self-contained (zero `Vector` parameter/return) AVX-512 (`512-bit`) and AVX2 (`256-bit`) `jdk.incubator.vector` quantized GEMV/GEMM kernels with deterministic `laneBuf` tree reductions (`sumLanes16`/`sumLanes8`). When `--add-modules jdk.incubator.vector` is omitted, `TensorBackend.Holder` catches `LinkageError`/`ServiceConfigurationError` and falls back cleanly to `JvmCpuTensorBackend`.
* **Runtime & compiler wins (`babble-runtime`, `babble-core`, `babble-backend-jvm`):** Precomputed sub-block sums (`QuantizationKernels.computeSubBlockSums`), coarse-grained `ForkJoinPool` row-chunking, $O(V \log k)$ primitive min-heap `topk`, contiguous `float[]` fast paths in elementwise/reduce ops, unboxed `Tensor.getFloat1D`/`2D` & `getInt1D`, scalar-tensor `TensorFusedKernel` fusion, and AOT bundling of `META-INF/services/org.babblelang.runtime.tensor.TensorBackend`.
* **Algorithmic wins in Babble (`model.ba`, `sampler.ba`):** `.contiguous()` 1-D norm weights, lazy 64-token paged head-major `LayerKvCache` with `std/parallel.map` parallel GQA (`t`-outer/`d`-inner), `M = 32` batched prefill (`runPrefillBatch`) skipping the LM head on non-final tokens, and monotonic `topk` before `softmax` in `sampler.ba`.

### `BIP075-D10`: Adaptive Persistent `SpinPool` (`physicalCores` for Decode) & Fused Multi-Output GEMV Dispatch

Round 2 profiling proved that `ForkJoinPool.commonPool()` (31 SMT threads) loses **~15 ms/tok** during decode (`99.91 ms` / `46.21 GB/s`) to park/unpark barrier overhead (`ForkJoinPool.deactivate` + worker scheduling = `7.39%` of steady-state JFR samples) and SMT cache/prefetch contention across 225 barriers/token, and that a dedicated `ForkJoinPool(16)` is even slower (`107.67 ms`).

* Replace `ForkJoinPool.commonPool()` inside `VectorTensorBackend` with an adaptive persistent **`SpinPool`** (daemon workers with short `Thread.onSpinWait()` epoch barrier falling back to `LockSupport.parkNanos` so idle CPU drops to `0%` between REPL turns).
* Default decode (`N = 1`, memory-bound) to **`physicalCores`** (`Math.max(1, Runtime.getRuntime().availableProcessors() / 2)`, overridable via `-Dbabble.vector.threads=N`), which empirically reaches **`84.92 ms` (`54.37 GB/s`, 93.7% of DRAM roofline)** while halving active threads and sustained thermal/power load compared to 31 SMT threads.
* Add optional fused multi-output GEMV dispatch (`matmulMulti` / fused `[wq, wk, wv]` and `[wGate, wUp]`), cutting decode barriers from `225 → 129` per token and reaching **`84.20 ms` (`54.83 GB/s`, 94.5% of the `58.02 GB/s` physical DRAM roofline)**.
* **Explicitly rejected by A/B measurement (do not implement):**
  * Copying quantized rows into a thread-local `byte[]` (`MemorySegment.copy` + `ByteVector.fromArray`) to avoid `Objects.checkIndex(long, long)` (`15.70%` of JFR samples) regressed by `+4.84 ms` (`89.76` vs. `84.92 ms`) due to `4.6 GB` of extra L1/L2 store traffic.
  * 2-row blocked decode GEMV (`dotQ4K_2Rows` / `dotQ6K_2Rows`) regressed by `+16.26 ms` (`100.46` vs. `84.20 ms`) due to ZMM register spills and dual stream-prefetch interference.

### `BIP075-D11`: Zero-Transpose Broadcast-FMA `12×32` Batched Prefill GEMM & `PREFILL_BATCH_SIZE = 64`

Round 2 prefill profiling showed `VectorTensorBackend.runLeftBatchedF512` (`1 row × 4 cols`) sustaining only **`~360 GFLOP/s`** (`1,236–1,252 ms` per 32-token chunk, `~15%` of Zen 5 AVX-512 peak) because it allocates and transposes `rhs` (`29%` of allocation pressure), streams `0.5–1.8 MiB` of `rhs` out of L1/L2 on every row, and executes `512–1,792` `laneBuf` horizontal reductions per row inside the `K`-block loop.

* Replace `runLeftBatchedF512`'s inner loop with a **zero-transpose, zero-horizontal-reduction Broadcast-FMA `12 rows × 32 cols` AVX-512 microkernel** (24 ZMM accumulators held across the full `K` dimension, dequantizing 12 rows × 256 weights = `12 KiB` into L1d, reading row-major `rhs` directly as two 512-bit loads `xL`/`xH`, and writing results once via `intoArray`), plus clean `8×16` / `4×16` tail paths for `N % 32 != 0` and an AVX2 `6×16` (`256-bit`) equivalent.
* Raise `PREFILL_BATCH_SIZE` in `model.ba` from `32 → 64`, halving DRAM weight reads during long-prompt prefill and lifting measured pure-Java throughput to **`1,583.6 GFLOP/s` (`4.56×`) on `Q4_K` `wGate`** and **`1,234.8 GFLOP/s` (`4.01×`) on `Q6_K` `wDown`** (max error `≤ 2.2e-6`; even capped at 16 physical cores for lower thermals, it reaches `1,415 GFLOP/s` / `4.07×` on `Q4_K` and `962 GFLOP/s` / `3.12×` on `Q6_K`).

### `BIP075-D12`: Single-Barrier Batched Causal GQA, Page-Hoisted AVX-512 Attention, Parallel AVX-512 `silu`/`rmsNorm` & Specialized `evalFusedKernel`

Round 2 wall-clock breakdowns isolated three non-GEMV/non-GEMM bottlenecks that grow sharply with context length and batch size:

* **Single-barrier batched causal GQA & page hoisting (`model.ba` + `VectorTensorBackend`):** In `runPrefillBatch`, rotate and append all `batch` tokens' K/V to `cache` first, take **one** `snapshotHeads()` per layer (cutting `1,024 → 32` snapshots and ForkJoin barriers per 32-token chunk), and iterate page-by-page (`for p in 0..<numPages`) instead of calling `kPages.get(absPos // 64)` per token. Back hot GQA paths with an optional SIMD attention helper in `VectorTensorBackend` using register-resident `q0..q7` (AVX-512 decode @ `pos = 1500`: **`17.06 → 4.16 ms`, `4.1×`**) and 4-query shared-KV grouping (`GQA-Group4` prefill `M = 32` @ `pos = 1024`: **`209.93 → 41.79 ms`, `5.0×`**). Defer FP16 KV cache (`short[]` pages) to very-long-context follow-ons (`>= 4096` tokens) or vectorized `F16 ↔ F32` support, since scalar `Float.float16ToFloat` measured `5.05 ms` vs. `4.16 ms` F32 at `pos = 1500` while halving KV RAM.
* **Parallel AVX-512 `silu` / `gelu` & fused `silu(gate) * up`:** Override `elementwiseUnary` (`SILU`, `EXP`, `GELU`) and contiguous `float[]` `elementwiseBinary` (`ADD`, `MUL`) in `VectorTensorBackend` using Cody-Waite range-reduced degree-5 minimax `fastExp` (`maxErr = 2.38e-7`, ~1 ULP of float32), parallelized over `SpinPool` when `n >= 32,768` — cutting decode `silu * up` from **`1.78 → 0.10 ms` (`17.6×`)** and prefill `[14336, 32]` from **`56.13 → 1.38 ms` (`40.8×`)**.
* **Fast `rmsNorm` & specialized `TensorRuntimeBridge.evalFusedKernel`:** Add specialized non-interpreting `float[]` fast-paths in `TensorRuntimeBridge.evalFusedKernel` (`babble-runtime`) for common 2-op/3-op chains (such as `x * inv * w` and `silu(x) * y`) rather than interpreting `switch (ops[s])` over `double[] regs`, plus an AVX-512 fused `rmsNorm` / row-major `rmsNormBatch` path cutting 65 decode norms from **`2.26 → 0.03 ms` (`85×`)** and 64 prefill batch norms from **`17.0 → < 1.0 ms`**.

### `BIP075-D13`: JVM Compiler Inline `instanceof` Fast-Path for Primitive Arrays Before `Types.check`

Disassembling `ModelBa.class` and inspecting `r2_long1200.jfr` revealed that accessing `list of (shared array of float)` inside `computeHeadAttentionPaged` emitted `Faces.toJava` + `Receivers.requireScope` + `List.get` + `Values.fromJava` + unconditional `Types.check(..., array of float)` — accounting for **`5.02%` of all 32-thread CPU samples** in `Types$JavaClassType.accepts(Object)` (whereas records like `KvHeadSnapshot` already emit an inline `instanceof` guard before `Types.check`).

* Extend `babble-backend-jvm`'s type-check lowering so primitive array types (`[F`, `[D`, `[I`, `[J`, `[B`, `[S`, `[C`, `[Z`) emit the same inline `dup; instanceof [F; ifne skip` fast-path before falling back to `Types.check`.
* Lower typed primitive array zero-fills (`for d in 0..<n do arr.set(base + d, 0.0f)`) to typed `Arrays.fill(float[], ...)` rather than boxing through `ArraySupport.fillAny(..., Float.valueOf(0.0f))`.
* Both compiler improvements are general-purpose and accelerate every Babble program storing primitive arrays in collections or zeroing array slices.

---

## 3. Round 2 Empirical Profiling & Hardware Roofline Findings

Two rounds of JFR (`settings=profile`), bytecode disassembly (`javap -c -p`), 32-layer wall-clock phase breakdowns, and empirical A/B microbenchmarks were run on `DeepSeek-R1-Distill-Llama-8B-Q4_K_M.gguf` (`4.583 GiB` total, `4.617 GB` active per decode token = `72.8% Q4_K` + `27.2% Q6_K` + `0.02% MMAP_F32`) on an AMD Ryzen 9 9955HX3D (16 Zen 5 cores / 32 SMT threads, 512-bit AVX-512, 128 MiB 3D V-Cache, JDK 27.0.1.1, measured mmap DRAM roofline **58.02 GB/s** at 16 threads = **`12.5 tok/s` / `80.0 ms/tok`** decode speed-of-light).

### 3.1 Throughput Progression (Live End-to-End & Projected)

| Workload (`DeepSeek-R1-Distill-Llama-8B-Q4_K_M`) | Initial (`BIP075-I5`) |       Post-Round 1 (`BIP075-I6`) | Projected Post-Round 2 (`BIP075-I7`–`I10`) |      Hardware Roofline |
|--------------------------------------------------|----------------------:|---------------------------------:|-------------------------------------------:|-----------------------:|
| Short decode (`pos = 32`, greedy)                |             3.7 tok/s | **8.7 tok/s** (`104.3 ms` phase) |             **11.4–11.7 tok/s** (`~86 ms`) | 12.5 tok/s (`80.0 ms`) |
| Sampled decode (`temp = 0.6, k = 40, p = 0.95`)  |             2.6 tok/s |                    **8.6 tok/s** |                        **11.3–11.6 tok/s** |             12.5 tok/s |
| Long-context decode (`pos = 1310–1500`)          |             2.3 tok/s | **8.0 tok/s** (`121.3 ms` phase) |             **10.9–11.2 tok/s** (`~90 ms`) |             12.5 tok/s |
| Prompt prefill (`335–1,310` tok)                 |             3.2 tok/s |              **17.3–18.4 tok/s** |          **70–90 tok/s** (`~11–14 ms/tok`) |         ~110–150 tok/s |

### 3.2 Post-`BIP075-I6` Wall-Clock Phase Breakdowns (All 32 Real Layers)

**Single-Token Decode (`M = 1`, `VectorTensorBackend` AVX-512, `ForkJoinPool.commonPool()` 31T):**

|                    Phase                     |           `pos = 32` |          `pos = 350` |         `pos = 1500` |                      Observation                      |
|----------------------------------------------|---------------------:|---------------------:|---------------------:|-------------------------------------------------------|
| `wq` + `wo` (64× `Q4_K` `4096×4096`)         |             13.82 ms |             14.19 ms |             13.92 ms | ~43 GB/s                                              |
| `wk` + `wv` (64× `Q4/6` `1024×4096`)         |              5.35 ms |              5.42 ms |              5.39 ms | **~32 GB/s** (tiny matrix, barrier-bound)             |
| `wGate` + `wUp` (64× `Q4_K` `14336×4096`)    |             42.58 ms |             43.27 ms |             43.33 ms | ~49 GB/s                                              |
| `wDown` (32× `Q6/4` `4096×14336`)            |             26.29 ms |             27.36 ms |             26.89 ms | ~48 GB/s                                              |
| `output.weight` (1× `Q6_K` `128256×4096`)    |              8.12 ms |              8.43 ms |              8.33 ms | **53.1 GB/s** (91.5% of roofline)                     |
| **Subtotal GEMV (225 matmuls)**              | **96.16 ms (92.2%)** | **98.66 ms (89.4%)** | **97.86 ms (80.7%)** | **47.2–48.0 GB/s** *(vs. 58.0 GB/s roofline)*         |
| **GQA attention compute (32×)**              |       2.14 ms (2.0%) |       4.68 ms (4.2%) | **17.06 ms (14.1%)** | Scalar + `StrictMath.exp` (+ `Types.check` in Babble) |
| `rmsNorm` (65× `evalFusedKernel`)            |       2.82 ms (2.7%) |       2.51 ms (2.3%) |       2.42 ms (2.0%) | Interpreted `switch (ops[s])` + 11 allocs/call        |
| `silu` (32× 14,336 scalar `Math.exp`)        |       2.04 ms (2.0%) |       1.98 ms (1.8%) |       1.92 ms (1.6%) | Single-threaded                                       |
| `snapshotHeads` + `RoPE` + misc + `topk(40)` |       1.11 ms (1.1%) |       2.51 ms (2.3%) |       2.06 ms (1.7%) | `topk(40)` sampler is now `0.18 ms`                   |
| **Total Wall-Clock**                         |        **104.27 ms** |        **110.34 ms** |        **121.32 ms** |                                                       |

**Batched Prefill (`M = 32` Chunk, `446.7 GFLOP` GEMM per Chunk):**

|         Phase (`M = 32`, 32 layers)          |              `startPos = 256` |             `startPos = 1024` |                         Observation                          |
|----------------------------------------------|------------------------------:|------------------------------:|--------------------------------------------------------------|
| **Subtotal GEMM (224 matmuls)**              |       **1,235.68 ms (86.2%)** |       **1,251.63 ms (78.6%)** | **Only `~360 GFLOP/s`** (`wDown` `1.8 MiB` `rhs` spills L2!) |
| **GQA causal attention (`32 × 32` calls)**   |               84.70 ms (5.9%) |         **209.93 ms (13.2%)** | 1,024 sequential `snapshotHeads` + FJP barriers              |
| **`silu` (`32× [14336, 32]` = 14.7M exp)**   |           **67.67 ms (4.7%)** |           **67.41 ms (4.2%)** | 100% single-threaded scalar `Math.exp`                       |
| `applyNormBatch` (64× `[4096, 32]`)          |               16.84 ms (1.2%) |               17.20 ms (1.1%) | Strided column-major `getFloat2D`                            |
| `RoPE` + `snapshotHeads` + residuals + `mul` |               28.88 ms (2.0%) |               46.15 ms (2.9%) |                                                              |
| **Total per 32-Token Chunk**                 | **1,433.8 ms (`22.3 tok/s`)** | **1,592.3 ms (`20.1 tok/s`)** | Live CLI: `17.3–18.4 tok/s` (+ `Types.check` & LM head)      |

### 3.3 Empirical A/B Microbenchmark Summary (Real 8B Weights, Verified `maxErr ≤ 2.2e-6`)

|                                  Optimization Candidate                                  |               Baseline |                                    Measured Candidate |                        Gain |              Decision               |
|------------------------------------------------------------------------------------------|-----------------------:|------------------------------------------------------:|----------------------------:|-------------------------------------|
| Decode GEMV: `SpinPool(16T)` + direct `fromMemorySegment` + Fused QKV/GU (129 barriers)  |   99.91 ms (46.2 GB/s) |                             **84.20 ms (54.83 GB/s)** | **+18.7%** (94.5% roofline) | Adopt (`BIP075-I7`)                 |
| Decode GEMV: Dedicated `ForkJoinPool(16)` (225 barriers)                                 |               99.91 ms |                                 107.67 ms (42.9 GB/s) |                       -7.2% | Reject                              |
| Decode GEMV: `rowCopy` (`MemorySegment.copy` → `fromArray`)                              |    84.92 ms (16T Spin) |                                  89.76 ms (51.4 GB/s) |                       -5.4% | Reject                              |
| Decode GEMV: 2-row blocked direct `fromMemorySegment`                                    |    84.20 ms (16T Spin) |                                 100.46 ms (46.0 GB/s) |                      -16.2% | Reject                              |
| Prefill GEMM `wGate` (`Q4_K` `14336×4096`, `N = 64`): `Broadcast 12×32` (24T / 16T Spin) | 21.64 ms (347 GFLOP/s) | **4.75 ms (1,584 GFLOP/s)** / 5.31 ms (1,415 GFLOP/s) |           **4.56× / 4.07×** | Adopt (`BIP075-I8`)                 |
| Prefill GEMM `wDown` (`Q6_K` `4096×14336`, `N = 64`): `Broadcast 12×32` (24T / 16T Spin) | 24.42 ms (308 GFLOP/s) |   **6.09 ms (1,235 GFLOP/s)** / 7.82 ms (962 GFLOP/s) |           **4.01× / 3.12×** | Adopt (`BIP075-I8`)                 |
| Decode `rmsNorm` (65× `4096`): AVX-512 fused vs. `evalFusedKernel`                       |                2.26 ms |                                           **0.03 ms** |                   **85.0×** | Adopt (`BIP075-I9`)                 |
| Decode / Prefill `silu(gate) * up`: AVX-512 Cody-Waite `fastExp` (`maxErr = 2.38e-7`)    |     1.78 ms / 56.13 ms |                             **0.10 ms** / **1.38 ms** |           **17.6× / 40.8×** | Adopt (`BIP075-I9`)                 |
| Decode GQA @ `pos = 1500` (32L): AVX-512 F32 / FP16 KV                                   |               17.06 ms |                                 **4.16 ms** / 5.05 ms |             **4.1× / 3.4×** | Adopt F32 (`BIP075-I9`); defer FP16 |
| Prefill GQA (`M = 32` @ `pos = 1024`, 32L): Single-barrier `GQA-Group4` AVX-512          |              209.93 ms |                                          **41.79 ms** |                    **5.0×** | Adopt (`BIP075-I9`)                 |

```mermaid
flowchart LR
    subgraph Decode["Decode (pos=1500: 121.3 ms -> ~90 ms)"]
        D1["GEMV 225x (97.9 ms)\nFJP 31T, 47.2 GB/s"] -->|"BIP075-I7: SpinPool 16T\n+ Fused QKV/GU"| D1O["84.2 ms (54.8 GB/s)\n94.5% DRAM roofline"]
        D2["GQA + Types.check (17.1 ms)"] -->|"BIP075-I9/I10: Page-hoisted\nAVX-512 GQA + instanceof [F"| D2O["4.2 ms (4.1x)"]
        D3["rmsNorm + silu (4.3 ms)"] -->|"BIP075-I9: Fused AVX-512"| D3O["0.13 ms (33x)"]
    end
    subgraph Prefill["Prefill (M=32/64 @ 1024: 54 ms/tok -> ~11–14 ms/tok)"]
        P1["GEMM 224x (360 GFLOP/s)"] -->|"BIP075-I8: Broadcast 12x32\n@ N=64, zero transpose/hsum"| P1O["1.23–1.58 TFLOP/s\n(4.0–4.6x)"]
        P2["GQA 1024 barriers (210 ms)"] -->|"BIP075-I9: 1 barrier/layer\nGQA-Group4 AVX-512"| P2O["41.8 ms (5.0x)"]
        P3["silu 1T + normBatch (85 ms)"] -->|"BIP075-I9: 16T AVX-512"| P3O["2.3 ms (37x)"]
    end
```

---

## 4. Implementation Plan (`BIP075-I1`–`I6` Landed; `BIP075-I7`–`I10` Planned)

### `BIP075-I1`: Core Runtime Quantized GEMV & Axiom Enablers

* Add `setInstanceFollowRedirects` to [`babble-core/src/main/java/org/babblelang/axioms/java/net/curated.ba`](../../../babble-core/src/main/java/org/babblelang/axioms/java/net/curated.ba).
* Add `matmulFusedQuantizedLeft` in [`JvmCpuTensorBackend.java`](../../../babble-runtime/src/main/java/org/babblelang/runtime/tensor/JvmCpuTensorBackend.java).
* Hoist `MappedRegion.nativeSegment()` and factor scale/min inner loops in [`QuantizationKernels.java`](../../../babble-runtime/src/main/java/org/babblelang/runtime/tensor/QuantizationKernels.java).
* Add `QuantizationKernels.dequantizeRow` fast path in [`Tensor.java`](../../../babble-runtime/src/main/java/org/babblelang/runtime/tensor/Tensor.java) `copyContiguous()`.
* Add unit + `.batest.md` tests verifying bit-exact parity between `w.matmul(x)`, `x.matmul(w.transpose(0, 1))`, and dense reference matmul across all mmap/quantized formats and maintaining `Shared Runtime` JaCoCo floors (`>= 87.5%` combined, `>= 80.0%` `.batest`).

### `BIP075-I2`: First-Class `std/net` HTTP Response Streaming

* Extend `HttpRequest`, add `HttpStream` (`io.Reader` + `Closer`), and add `HttpClient.open(req): mut unique HttpStream` in [`std/internal/net_core.ba`](../../../babble-core/src/main/resources/org/babblelang/std/internal/net_core.ba), [`std/net.ba`](../../../babble-core/src/main/resources/org/babblelang/std/net.ba), [`std/net.jvm.ba`](../../../babble-core/src/main/resources/org/babblelang/std/net.jvm.ba), and [`std/net.wasm-js.ba`](../../../babble-core/src/main/resources/org/babblelang/std/net.wasm-js.ba) (clean portable/Wasm-JS contract).
* Add `.batest.md` specs in `babble-tests/src/test/batest/std/` testing streaming chunked reads, `contentLength`, `followRedirects = false`, `io.using(...)` cleanup, and error paths, keeping `Stdlib` JaCoCo floors green (`>= 86.5%` combined, `>= 80.0%` `.batest`).

### `BIP075-I3`: Move `examples/gguf_infer/` → `babble-llm/` & Pure-Babble Resumable Downloader

* Move `examples/gguf_infer/` → `babble-llm/` (Maven coordinates `org.babblelang:babble-llm`, output jar `target/llm.jar`, Babble sources under `src/main/babble/llm/`, JUnit tests under `src/test/java/org/babblelang/llm/`) and update `.github/workflows/maven.yml`, `src/tools/ci_gate.sh`, `AGENTS.md`, `README.md`, and `docs/ARCHITECTURE.md`.
* Implement `babble-llm/src/main/babble/llm/download.ba` purely on top of `std/net` `http.open` + `std/io` + `std/time` + `std/sys`, with named presets, manual cross-host redirect handling, `HF_TOKEN` isolation, `.part` `Range` resume, progress reporting, and GGUF magic validation.
* Add an ephemeral localhost HTTP JUnit test covering 302 redirect, `Authorization` stripping on cross-host redirect, `206 Partial Content` resume, and atomic rename.

### `BIP075-I4`: Llama 3.1 / Qwen2 Decoder, Exact Pure-Babble GPT-2 BPE & Interactive CLI

* Extend `gguf.ba` to parse `tokenizer.ggml.merges` and `tokenizer.ggml.token_type` plus `load1DOpt`.
* Implement exact GPT-2 byte-level BPE + pure-Babble Llama-3 pre-tokenizer + special-token splitting + streaming UTF-8 decoder in `tokenizer.ba`.
* Add `rmsNormLlama` and `swigluFfn` to `nn.ba`; update `model.ba` for `llama` (interleaved `NORM` RoPE, `rope_freqs.weight`, precomputed `invFreq`, SwiGLU, `rmsNormLlama`), `qwen2` (optional QKV biases, `NEOX` RoPE), existing `gemma` parity, and `--max-seq` KV cache cap.
* Update `main.ba` with `--download`, `--preset`, `--url`, `--model`, `--prompt`, `--interactive`, `--chat`/`--raw`, `--max-tokens`, `--max-seq`, `--temp`, `--top-k`, `--top-p`, `--seed`, live streaming stdout, and tok/s telemetry.
* Extend `LlmInferTestCase.java` with synthetic Llama 3.1 (`Q4_K`/`Q6_K` + `rope_freqs.weight` + GPT-2 BPE + DeepSeek special tokens) and Qwen2 (QKV biases) fixtures verified bit-identically across `interpret`, `-O0`, `-O1`, and `-O2`.

### `BIP075-I5`: Live 4.92 GiB Checkpoint Smoke Test, Docs & Promotion

* Run live local verification downloading and running `DeepSeek-R1-Distill-Llama-8B-Q4_K_M.gguf` under `-Xmx4g` to confirm coherent `<think>...</think>` generation, streaming UX, and measured CPU tok/s.
* Add `babble-llm/README.md` with exact quickstart instructions, pass full CI (`./src/tools/ci_gate.sh --full --dogfood --plugin-its` + PR GitHub Actions across all 11 engines), and promote `BIP075` to `04-implemented/`.

### `BIP075-I6`: Round 1 Performance Optimizations (`VectorTensorBackend` SPI, Batched Prefill, Paged Parallel GQA & Fast Top-K)

* Landed `BIP075-D9`: `QuantizationKernels.computeSubBlockSums`, coarse-grained `ForkJoinPool` chunked dispatch, primitive min-heap `topk`, contiguous `float[]` fast paths, unboxed `Tensor.getFloat1D`/`2D` + `getInt1D`, `TensorOptPass` scalar-tensor `TensorFusedKernel` fusion, AOT `TensorBackend` SPI bundling, `VectorTensorBackend` (`512-bit` AVX-512 / `256-bit` AVX2 with `java.base` fallback), lazy 64-token paged head-major `LayerKvCache` with `std/parallel.map` GQA, `M = 32` `runPrefillBatch`, and monotonic `topk`-before-`softmax` in `sampler.ba`.
* Verified live on `DeepSeek-R1-Distill-Llama-8B-Q4_K_M.gguf`: short decode `3.7 → 8.7 tok/s`, sampled decode `2.6 → 8.6 tok/s`, long-context decode (`pos = 1310`) `2.3 → 8.0 tok/s`, prefill `3.2 → 17.3–18.4 tok/s`.

### `BIP075-I7`: Adaptive Persistent `SpinPool` & Fused Multi-Output Decode GEMV (`BIP075-D10`)

* Replaced `ForkJoinPool.commonPool()` in `VectorTensorBackend` with an adaptive persistent `SpinPool` (`SpinPool.java`, defaulting to `avail * 3 / 4` = `24T` on 32-CPU SMT hosts and `avail / 2` on 4–15 CPUs, overridable via `-Dbabble.vector.{threads,decodeThreads,prefillThreads}`, with conditional `AtomicIntegerArray`-guarded `unpark` and `LockSupport.parkNanos` idle parking for 0% REPL idle CPU).
* Added `TensorBackend.matmulMulti` / `matmul2` / `matmul3` SPI hooks (plus curated axioms in `org/babblelang/runtime/tensor/curated.ba`) and fused `[wq, wk, wv]` and `[wGate, wUp]` in `model.ba` (`225 → 129` barriers/token) with proportional per-matrix row splitting across workers so mixed `Q4_K`/`Q6_K` matrices have zero tail-worker load imbalance.

### `BIP075-I8`: Zero-Transpose Broadcast-FMA `12×32` Batched Prefill GEMM & `PREFILL_BATCH_SIZE = 64` (`BIP075-D11`)

* Implemented zero-transpose, zero-horizontal-reduction Broadcast-FMA `12×32` + `8×16` (AVX-512, split into compact `runStrip32_F512`/`runStrip16_F512` helpers for fast single-pass C2 compilation) and `6×16` (AVX2) in `VectorGemmKernels.java` for `Q4_K` and `Q6_K` batched GEMM, with 16-column zero-padding for non-multiple-of-16 remainder batches (`N = 15 → 16`).
* Raised `PREFILL_BATCH_SIZE` in `model.ba` from `32 → 64`, lifting real 8B prompt prefill from `17.3–18.4 → 42.1–66.9 tok/s` (**2.4×–3.6×** over Round 1, **10.3×–16.3×** over Initial `java.base`).

### `BIP075-I9`: Single-Barrier Batched Causal GQA, Page-Hoisted AVX-512 Attention, Parallel AVX-512 `silu`/`rmsNorm` & Fast `evalFusedKernel` (`BIP075-D12`)

* Refactored `model.ba` `runPrefillBatch` to commit all `batch` tokens' rotated K/V before running single-barrier causal GQA (`1,024 → 32` barriers/chunk) with page-hoisted pure-Babble fallback (`computeHeadBatchCausalPaged`) and vectorized `applyNormBatch` / `addBiasBatch`.
* Added `TensorBackend.pagedGqa` / `tryPagedGqa` and `VectorGqaKernels.java` (`q0..q7` register-resident AVX-512 decode + `GQA-Group4` shared-KV prefill on `SpinPool`), `VectorElementwiseKernels.java` (parallel AVX-512/AVX2 `SILU`/`EXP`/`RSQRT` via Cody-Waite minimax `fastExp`, `ADD`/`SUB`/`MUL`/`DIV`, 2-D broadcast, axis-0 reduction, and fused float kernels), and specialized non-interpreting `float[]` fast-paths + broadcast shape support in `TensorRuntimeBridge.evalFusedKernel` and `JvmCpuTensorBackend.reduce`.

### `BIP075-I10`: JVM Compiler Inline `instanceof` Fast-Path for Primitive Arrays & Typed Array Fill (`BIP075-D13`)

* Extended `ControlAndOpEmitter.resolveSingleFastCheckJvm` in `babble-backend-jvm` to emit an inline `dup; instanceof; ifne` guard before falling back to `Types.check` for all 8 primitive arrays (`[Z`, `[B`, `[S`, `[C`, `[I`, `[J`, `[F`, `[D`) plus `List`/`Map`/`Set`/`Tensor` (cutting `Types$JavaClassType.accepts` from `5.02% → 0.00%` of JFR samples).
* Extended `BulkArrayOpEmitter` (`FILL` and `COPY`) and `ArraySupport` to support typed primitive fast paths across all 8 JVM primitive array types, and updated `JvmAotCompiler.bundleTensorBackends` to recursively bundle multi-class SPI packages and `META-INF/native/**` resources into standalone AOT JARs.

### `BIP075-I11`: Portable Multi-ISA Native VNNI / DotProd FFM Kernels with Pure-Java Fallback

* Added a tiny, self-contained C11 multi-ISA quantized matmul library (`babble-llm/src/main/native/{babble_vnni.h,babble_vnni.c,build.sh}`, ~55 KiB, zero external dependencies, zero C threads, never compiled with `-march=native`) compiled at `babble-llm` package time when a C compiler is present and skipped cleanly otherwise (`-Dbabble.llm.skipNative=true`). Runtime CPUID/HWCAP dispatch selects `AVX-512 VNNI` (`vpdpbusd`, 2-row unrolled decode + on-the-fly L1d 16-row micro-repacking with `16×8` broadcast-`vpdpbusd` prefill at 8:1 `vpdpbusd:vpmulld` for `Q4_K` and zero horizontal reductions over L1-contiguous block-major `Q8_K` activations), `AVX2+FMA` (`vpmaddubsw`), `ARM64 DotProd` (`vdotq_s32`), or portable C11 scalar across `Q4_K`/`Q6_K`/`Q5_K` × `Q8_K` and `Q4_0`/`Q8_0` × `Q8_0`.
* Moved `SpinPool` to `org.babblelang.llm.SpinPool` (`java.base`-only, defaulting native decode to `avail / 2` physical cores on `>= 16`-CPU SMT hosts and prefill to `avail * 3 / 4`), added `NativeQuantKernels` (JDK 25 FFM `Linker.Option.critical(true)` with `GlobalSession` `MemorySegment.ofAddress` + `Reference.reachabilityFence`, reusable `ThreadLocal` `Q8_K` scratch buffers, 16-row aligned worker splits, and fused 2-D `matmulMulti` prefill dispatch), and registered `LlmTensorBackend` as the `java.base`-only 3-tier SPI façade (`NativeQuantKernels` → reflective `VectorTensorBackend` → `JvmCpuTensorBackend.INSTANCE`).
* Raised `PREFILL_BATCH_SIZE` in `model.ba` to `256` with fused `TB.matmul3`/`TB.matmul2` prefill projections, formatted C11 + Java via Spotless `eclipseCdt`/`google-java-format`, and added 3-tier Surefire verification in `babble-llm/pom.xml` (`default-test` pure `java.base`, `vector-tests`, and `native-vector-tests`), keeping `babble-runtime` 100% `java.base`-only (`RuntimeBoundaryTestCase`).

---

## 5. Measured Live 8B Results & Verification Criteria

Measured end-to-end on `DeepSeek-R1-Distill-Llama-8B-Q4_K_M.gguf` (4.58 GiB, Ryzen 9 9955HX3D, JDK 27, `-Xmx4g`), compared against native C++ `llama.cpp` `1.2.0` (`libggml-cpu-zen4` + OpenBLAS, CPU-only `-ngl 0 -t 16`):

|                      Workload                      | Initial (`BIP075-I5`, `java.base`) | Round 1 (`BIP075-I6`, SIMD) | Round 2 (`BIP075-I7`–`I10`, Pure-Java SIMD) | Round 3 (`BIP075-I11`, Native VNNI FFM) | `llama.cpp` CPU (`-t 16`) | Native VNNI vs. `llama.cpp`  |
|----------------------------------------------------|:----------------------------------:|:---------------------------:|:-------------------------------------------:|:---------------------------------------:|:-------------------------:|:----------------------------:|
| **Short greedy decode** (`16 → 128 tok`)           |             4.4 tok/s              |          8.7 tok/s          |                 10.0 tok/s                  |           **10.6–11.0 tok/s**           |        11.94 tok/s        |         **89%–92%**          |
| **Short sampled decode** (`16 → 128 tok`, `T=0.6`) |             4.3 tok/s              |          8.6 tok/s          |                  9.9 tok/s                  |           **10.6–10.8 tok/s**           |        11.96 tok/s        |         **89%–90%**          |
| **Short prompt prefill** (`16 tok`)                |             4.1 tok/s              |              —              |                  6.7 tok/s                  |           **20.2–22.3 tok/s**           |             —             | **3.3× vs. Pure-Java SIMD**  |
| **Medium prompt prefill** (`335–362 tok`)          |             4.1 tok/s              |         17.3 tok/s          |                 42.1 tok/s                  |             **85.6 tok/s**              |       173.33 tok/s        |   **49% (2.03× vs. SIMD)**   |
| **Medium prompt decode** (`335–362 → 128 tok`)     |             4.2 tok/s              |          8.5 tok/s          |                 10.0 tok/s                  |           **10.4–10.8 tok/s**           |        11.73 tok/s        |         **89%–92%**          |
| **Long prompt prefill** (`1,295–1,462 tok`)        |             4.1 tok/s              |         18.4 tok/s          |                 66.9 tok/s                  |          **144.9–146.6 tok/s**          |       170.51 tok/s        | **85%–86% (2.19× vs. SIMD)** |
| **Long prompt decode** (`1,295–1,462 → 128 tok`)   |             3.7 tok/s              |          7.1 tok/s          |                  9.1 tok/s                  |            **9.6–9.9 tok/s**            |        11.29 tok/s        |         **85%–88%**          |
| **Model load time** (4.58 GiB GGUF)                |                 —                  |              —              |                   ~210 ms                   |               **~220 ms**               |         ~1,680 ms         |     **7.6× faster load**     |

* **Core parity & coverage:** `AxiomsTestCase`, `ArchitectureBoundaryTestCase`, `RuntimeBoundaryTestCase` (`babble-runtime` remains strictly `java.base`-only), `FormatterTestCase`, and `.batest.md` specs covering primitive-array bulk ops, inline `instanceof` checks, fused broadcast float kernels, and axis-0 reductions pass across all execution modes.
* **3-tier fallback & numerical parity:** `mvn -B -f babble-llm/pom.xml clean verify` (both default native-enabled and `-Dbabble.llm.skipNative=true`) passes all 6 suites across all 3 Surefire tiers (`default-test` pure `java.base`, `vector-tests`, and `native-vector-tests`), including `Q4_K`/`Q6_K`/`Q8_0` direct & transposed matmul checks, native-only execution without `--add-modules jdk.incubator.vector`, and graceful fallback under `--illegal-native-access=deny`.
