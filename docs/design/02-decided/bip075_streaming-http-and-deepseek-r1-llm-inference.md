# BIP075: Streaming HTTP and Real-World `DeepSeek-R1-Distill-Llama-8B` LLM Inference (`examples/llm`)

|                |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |
|----------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**        | 075                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |
| **Date**       | 2026-12-21                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| **Status**     | Decided (`BIP075-D1`–`D8` settled; `BIP075-P1`–`P5` planned)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |
| **Depends on** | Tensors with dimensional safety & 64-bit `mmap` ([bip033_tensors.md](../04-implemented/bip033_tensors.md)), Standard Library `std/io` / `std/net` ([bip051_standard-library.md](../04-implemented/bip051_standard-library.md)), 2×3 capabilities ([bip053_unified-capabilities-alias-heap-and-typed-tree.md](../04-implemented/bip053_unified-capabilities-alias-heap-and-typed-tree.md)), and JDK 25 LTS ([bip074_upgrading-minimum-jdk-to-25.md](../04-implemented/bip074_upgrading-minimum-jdk-to-25.md)); amends `std/net` in [bip051_standard-library.md](../04-implemented/bip051_standard-library.md) |
| **Scope**      | End-to-end downloading and interactive CPU inference of real multi-gigabyte open-weight GGUF checkpoints — headlined by **`DeepSeek-R1-Distill-Llama-8B`** (`Q4_K_M`, ~4.92 GiB) — written mostly in Babble inside renamed `examples/llm/`, backed by first-class `std/net` HTTP response streaming (`http.open(...) -> mut unique HttpStream`) and strictly `java.base`-only `MemorySegment`-hoisted parallel quantized GEMV in `babble-runtime`                                                                                                                                                            |

---

## 1. Executive Summary

[`BIP033`](../04-implemented/bip033_tensors.md) delivered core `float16`/`bfloat16` scalars, dimensionally-safe `tensor` types, 64-bit FFM `mmap`, GGML quantized storage (`Q4_0`, `Q8_0`, `Q4_K`, `Q5_K`, `Q6_K`), and an initial dogfood project (`examples/gguf_infer/`) verified on synthetic dense Gemma-style fixtures.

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

`BIP075` delivers both a real-world end-to-end LLM CLI/REPL (`examples/llm/`) and the minimal, general-purpose platform fixes exposed by dogfooding: streaming HTTP in `std/net` (`BIP075-D2`), a single curated JDK axiom (`HttpURLConnection.setInstanceFollowRedirects`), and strictly `java.base`-only quantized GEMV optimizations in `babble-runtime` (`BIP075-D3`). All GGUF parsing, resumable download orchestration, BPE tokenization, Transformer math, chat templating, sampling, and CLI/REPL logic are written in Babble.

### `BIP075-D2`: First-Class `std/net` Streaming via `http.open(req): mut unique HttpStream`

Amending [`BIP051`](../04-implemented/bip051_standard-library.md), `std/net` adds streaming HTTP response consumption rather than baking file-download policy into `std/net`:

* Extend `HttpRequest` with optional fields (preserving source compatibility with existing callers):
  * `followRedirects: bool = true`
  * `readTimeoutMs: int = 15000` (with `0` or custom values such as `60000` for large streaming bodies)
* Add `HttpStream` implementing `io.Reader` and `Closer` (with `status: int`, `headers: shared map of (string, string)`, `contentLength: long` returning `-1L` when unknown, `read(...)`, and `close()`), returned as `mut unique HttpStream` from `HttpClient.open(req: HttpRequest): mut unique HttpStream`.
* On JVM (`std/net.jvm.ba`), `JvmHttpClient.open` stores the active `HttpURLConnection` + `InputStream` in thread-safe handle tables (matching `TcpStream` and `JvmFileReader` so `io.using(net.http.open(req), ...)` is borrow-clean under `BIP053`), sets `conn.setInstanceFollowRedirects(req.followRedirects)` (via a 1-line curated axiom in `babble-core/src/main/java/org/babblelang/axioms/java/net/curated.ba`), and streams directly without buffering the body in RAM.
* `examples/llm/src/main/babble/llm/download.ba` is therefore **100% idiomatic Babble** (`import("std/net")`, `import("std/io")`, `import("std/time")`, `import("std/sys")` — zero direct `java.net.*` or `java.io.*` imports):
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

### `BIP075-D5`: Exact Pure-Babble GPT-2 Byte-Level BPE Tokenizer

Extend `gguf.ba` to read `tokenizer.ggml.merges` (`VT_ARRAY` of `VT_STRING`) and `tokenizer.ggml.token_type` (`VT_ARRAY` of `VT_INT32`), and extend `tokenizer.ba` to dispatch on `tokenizer.ggml.model` (`"gpt2"` vs `"llama"`/`"spm"`):

* **GPT-2 256-byte bijection table** built purely in Babble (`0x20` ↔ `U+0120` `Ġ`, `0x0A` ↔ `U+010A` `Ċ`, etc.).
* **Special / control token splitting before BPE:** Tokens marked with `token_type == 3` (control) or `token_type == 4` (user-defined) — including `<｜begin▁of▁sentence｜>`, `<｜end▁of▁sentence｜>`, `<｜User｜>`, `<｜Assistant｜>`, `<think>`, `</think>` — are matched greedily before BPE so chat templates tokenize to exact single special token IDs.
* **Pure-Babble Llama-3 pre-tokenizer & BPE merge loop:** Segments ordinary text into contractions (`'s`, `'t`, `'re`, `'ve`, `'m`, `'ll`, `'d`), letter runs, 1–3 digit runs, punctuation/newline runs, and whitespace runs without `java.util.regex`, converts each chunk's UTF-8 bytes via the GPT-2 table, and iteratively merges the lowest-rank adjacent pair in `mergeRanks: map of (string, int)`.
* **Streaming UTF-8 decoder:** Buffers incomplete multi-byte UTF-8 sequences across consecutive `decodeTokenStream(id)` calls so multi-byte characters split across BPE tokens render cleanly as soon as complete.

### `BIP075-D6`: Rich CLI, `--interactive` REPL, Presets, and Capped KV Cache

`examples/llm/target/llm.jar` exposes a self-contained CLI and multi-turn chat REPL:

* **Named presets** (plus arbitrary `--url <url>` and `--model <path.gguf>`):
  * `deepseek-r1-8b` *(default)*: `bartowski/DeepSeek-R1-Distill-Llama-8B-GGUF` `DeepSeek-R1-Distill-Llama-8B-Q4_K_M.gguf` (~4.92 GiB)
  * `deepseek-r1-1.5b`: `bartowski/DeepSeek-R1-Distill-Qwen-1.5B-GGUF` `DeepSeek-R1-Distill-Qwen-1.5B-Q4_K_M.gguf` (~1.1 GiB)
* **Flags:** `--download`, `--preset <name>`, `--url <url>`, `--model <path>`, `--prompt <text>`, `--interactive`, `--chat` (default when `<｜User｜>` exists in vocab), `--raw`, `--max-tokens <int>` (default `256`), `--max-seq <int>` (default `2048` — ~536 MiB KV cache on 8B instead of 34.4 GiB!), `--temp <float>` (default `0.6`), `--top-k <int>` (default `40`), `--top-p <float>` (default `0.95`), `--seed <int>` (default `42`), `--force`.
* **Live output & telemetry:** Streams decoded UTF-8 tokens immediately via `io.stdout.write` + `io.stdout.flush()`, and prints prefill and decode speed (`tok/s`) to `io.stderr` via `std/time`.

### `BIP075-D7`: Hermetic CI + Live Local 4.92 GiB Verification

* **CI stays 100% hermetic (zero external network):**
  * `babble-runtime` & `std/net` unit + `.batest.md` tests verify `matmulFusedQuantizedLeft`, `MemorySegment`-hoisted `Q4_0`/`Q8_0`/`Q4_K`/`Q5_K`/`Q6_K`, `copyContiguous` mmap slices, and `std/net` `http.open` streaming + `followRedirects` against an ephemeral localhost server.
  * `examples/llm` JUnit suite verifies synthetic **Llama 3.1** (`Q4_K` + `Q6_K` + `rope_freqs.weight` + GPT-2 BPE merges + DeepSeek special tokens), **Qwen2** (QKV bias + `NEOX` RoPE), and existing **Gemma** fixtures bit-identically across `interpret`, `-O0`, `-O1`, and `-O2`, plus an ephemeral localhost HTTP server testing `download.ba`'s 302 redirect, `Authorization` stripping, `206 Partial Content` `.part` resume, GGUF magic validation, and atomic rename.
* **Live manual smoke test during implementation:** Download the real 4.92 GiB `DeepSeek-R1-Distill-Llama-8B-Q4_K_M.gguf` into `~/.cache/babble-gguf/` and run `java -Xmx4g -jar examples/llm/target/llm.jar --download --prompt "How many r's are in strawberry?" --max-tokens 256` to verify real coherent `<think>...</think>` reasoning, streaming output, `<4 GiB` heap ceiling, and measured tokens/sec.

### `BIP075-D8`: Rename `examples/gguf_infer/` → `examples/llm/`

Rename the standalone dogfood project from `examples/gguf_infer/` (`babble-gguf-infer`, `gguf-infer.jar`, package `gguf_infer/`) to **`examples/llm/`** (`babble-llm`, `llm.jar`, package `llm/`), updating `.github/workflows/maven.yml`, `src/tools/ci_gate.sh`, `AGENTS.md`, `README.md`, `docs/ARCHITECTURE.md`, and cross-references in `docs/design/` cleanly in the same change.

---

## 3. Implementation Plan (`BIP075-P1`–`P5`)

### `BIP075-P1`: Core Runtime Quantized GEMV & Axiom Enablers

* Add `setInstanceFollowRedirects` to [`babble-core/src/main/java/org/babblelang/axioms/java/net/curated.ba`](../../../babble-core/src/main/java/org/babblelang/axioms/java/net/curated.ba).
* Add `matmulFusedQuantizedLeft` in [`JvmCpuTensorBackend.java`](../../../babble-runtime/src/main/java/org/babblelang/runtime/tensor/JvmCpuTensorBackend.java).
* Hoist `MappedRegion.nativeSegment()` and factor scale/min inner loops in [`QuantizationKernels.java`](../../../babble-runtime/src/main/java/org/babblelang/runtime/tensor/QuantizationKernels.java).
* Add `QuantizationKernels.dequantizeRow` fast path in [`Tensor.java`](../../../babble-runtime/src/main/java/org/babblelang/runtime/tensor/Tensor.java) `copyContiguous()`.
* Add unit + `.batest.md` tests verifying bit-exact parity between `w.matmul(x)`, `x.matmul(w.transpose(0, 1))`, and dense reference matmul across all mmap/quantized formats and maintaining `Shared Runtime` JaCoCo floors (`>= 87.5%` combined, `>= 80.0%` `.batest`).

### `BIP075-P2`: First-Class `std/net` HTTP Response Streaming

* Extend `HttpRequest`, add `HttpStream` (`io.Reader` + `Closer`), and add `HttpClient.open(req): mut unique HttpStream` in [`std/internal/net_core.ba`](../../../babble-core/src/main/resources/org/babblelang/std/internal/net_core.ba), [`std/net.ba`](../../../babble-core/src/main/resources/org/babblelang/std/net.ba), [`std/net.jvm.ba`](../../../babble-core/src/main/resources/org/babblelang/std/net.jvm.ba), and [`std/net.wasm-js.ba`](../../../babble-core/src/main/resources/org/babblelang/std/net.wasm-js.ba) (clean portable/Wasm-JS contract).
* Add `.batest.md` specs in `babble-tests/src/test/batest/std/` testing streaming chunked reads, `contentLength`, `followRedirects = false`, `io.using(...)` cleanup, and error paths, keeping `Stdlib` JaCoCo floors green (`>= 86.5%` combined, `>= 80.0%` `.batest`).

### `BIP075-P3`: Rename `examples/gguf_infer/` → `examples/llm/` & Pure-Babble Resumable Downloader

* Rename `examples/gguf_infer/` → `examples/llm/` (Maven artifact `babble-llm`, output jar `target/llm.jar`, Babble sources under `src/main/babble/llm/`, JUnit tests under `src/test/java/org/babblelang/examples/llm/`) and update `.github/workflows/maven.yml`, `src/tools/ci_gate.sh`, `AGENTS.md`, `README.md`, and `docs/ARCHITECTURE.md`.
* Implement `examples/llm/src/main/babble/llm/download.ba` purely on top of `std/net` `http.open` + `std/io` + `std/time` + `std/sys`, with named presets, manual cross-host redirect handling, `HF_TOKEN` isolation, `.part` `Range` resume, progress reporting, and GGUF magic validation.
* Add an ephemeral localhost HTTP JUnit test covering 302 redirect, `Authorization` stripping on cross-host redirect, `206 Partial Content` resume, and atomic rename.

### `BIP075-P4`: Llama 3.1 / Qwen2 Decoder, Exact Pure-Babble GPT-2 BPE & Interactive CLI

* Extend `gguf.ba` to parse `tokenizer.ggml.merges` and `tokenizer.ggml.token_type` plus `load1DOpt`.
* Implement exact GPT-2 byte-level BPE + pure-Babble Llama-3 pre-tokenizer + special-token splitting + streaming UTF-8 decoder in `tokenizer.ba`.
* Add `rmsNormLlama` and `swigluFfn` to `nn.ba`; update `model.ba` for `llama` (interleaved `NORM` RoPE, `rope_freqs.weight`, precomputed `invFreq`, SwiGLU, `rmsNormLlama`), `qwen2` (optional QKV biases, `NEOX` RoPE), existing `gemma` parity, and `--max-seq` KV cache cap.
* Update `main.ba` with `--download`, `--preset`, `--url`, `--model`, `--prompt`, `--interactive`, `--chat`/`--raw`, `--max-tokens`, `--max-seq`, `--temp`, `--top-k`, `--top-p`, `--seed`, live streaming stdout, and tok/s telemetry.
* Extend `LlmInferTestCase.java` with synthetic Llama 3.1 (`Q4_K`/`Q6_K` + `rope_freqs.weight` + GPT-2 BPE + DeepSeek special tokens) and Qwen2 (QKV biases) fixtures verified bit-identically across `interpret`, `-O0`, `-O1`, and `-O2`.

### `BIP075-P5`: Live 4.92 GiB Checkpoint Smoke Test, Docs & Promotion

* Run live local verification downloading and running `DeepSeek-R1-Distill-Llama-8B-Q4_K_M.gguf` under `-Xmx4g` to confirm coherent `<think>...</think>` generation, streaming UX, and measured CPU tok/s.
* Add `examples/llm/README.md` with exact quickstart instructions, pass full CI (`./src/tools/ci_gate.sh --full --dogfood --plugin-its` + PR GitHub Actions across all 11 engines), and promote `BIP075` to `04-implemented/`.

---

## 4. Verification Criteria

* **Core parity & coverage:** `AxiomsTestCase`, `ArchitectureBoundaryTestCase`, `RuntimeBoundaryTestCase`, `Shared Runtime` and `Stdlib` JaCoCo scopes, and all 11 `BIP067` engines pass with zero floor regressions.
* **Dogfood parity:** `mvn -B -f examples/llm/pom.xml verify` passes all synthetic Gemma, Llama 3.1 (`Q4_K`/`Q6_K`), Qwen2, GPT-2 BPE, and localhost HTTP redirect/resume tests with bit-identical tokens and logits across `interpret`, `-O0`, `-O1`, and `-O2`, zero warnings, and `-format -check` clean.
* **Live checkpoint sanity:** Real `DeepSeek-R1-Distill-Llama-8B-Q4_K_M.gguf` downloads via `llm.jar --download`, resumes cleanly on interruption, maps >4.9 GiB inside `-Xmx4g`, and streams coherent reasoning output.
