# BIP090: Generic Native Quantized Kernels, Specialized Fused Elementwise Codegen & Core `tensor.matmulIndexed`

|                   |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |
|-------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 090                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      |
| **Date**          | 2026-12-25                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| **Status**        | Implemented (`BIP090-D1`–`D6`, `BIP090-I1`–`I3`)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| **Depends on**    | Tensors & dimensional safety ([bip033_tensors.md](bip033_tensors.md)), streaming HTTP & LLM engine ([bip075_streaming-http-and-deepseek-r1-llm-inference.md](bip075_streaming-http-and-deepseek-r1-llm-inference.md)), high-level compiler & minimal native kernels ([bip076_high-level-compiler-and-runtime-optimizations.md](bip076_high-level-compiler-and-runtime-optimizations.md)), path-dependent dimensions ([bip079_existential-dim-packing-for-records.md](bip079_existential-dim-packing-for-records.md)), and symbolic-shape tensor e-graph rules ([bip087_symbolic-shape-tensor-egraph-rules.md](bip087_symbolic-shape-tensor-egraph-rules.md))                                                             |
| **Amends**        | Tensors ([bip033_tensors.md](bip033_tensors.md)), high-level compiler & minimal native kernels ([bip076_high-level-compiler-and-runtime-optimizations.md](bip076_high-level-compiler-and-runtime-optimizations.md)), and `babble-llm` ([bip075_streaming-http-and-deepseek-r1-llm-inference.md](bip075_streaming-http-and-deepseek-r1-llm-inference.md))                                                                                                                                                                                                                                                                                                                                                                 |
| **Scope**         | Closes the remaining CPU throughput gap between `babble-llm` and `llama.cpp` on large sparse-MoE and dense GGUF models using three strictly generic pillars — zero ad-hoc model-specific tweaks — while preserving `babble-llm`'s sub-second zero-copy FFM mmap startup inside `-Xmx4g`: (1) multi-ISA L1d micro-repacked `Q8_0`/`MXFP4`/`Q4_0` GEMM, 4-row 512-bit GEMV, AVX-512 `quantize_q8_0`, native `F32`/`BF16` mmap matmul, and dynamic `AtomicInteger` tile work-stealing; (2) compile-time `$fused$N` unboxed `float[]` JVM bytecode specialization + `OP_CLAMP` & single-block dead-after-consumer multi-use `def` DAG fusion; and (3) first-class core `tensor.matmulIndexed(ids, x)` across all 11 engines. |
| **Compatibility** | Purely additive surface `tensor` method (`W.matmulIndexed(ids, x)` and `W.matmulIndexed of Acc (ids, x)`). Preserves exact IEEE-754 parity across Interpreter, JVM (`-O0`/`-O1`/`-O2`), and WebAssembly 3.0 (`WasmGC`), respects `literally (...)` (`BIP048`), keeps `babble-runtime` strictly `java.base`-only, and keeps zero eager model repacking in `babble-llm`.                                                                                                                                                                                                                                                                                                                                                   |

---

## 1. Motivation

Benchmarking `babble-llm` against official `llama.cpp b13705` (Zen 4/5 AVX-512 VNNI) on Mistral 5 Nano (`NemoChonk-Nano-95B-A7B-Preview-MXFP4.gguf`, 49.70 GiB, AMD Ryzen 9 9955HX3D 16C/32T) revealed an asymmetric profile:

* **Startup & memory:** `babble-llm` loaded the 49.7 GiB GGUF in **0.35–0.42 s** inside `-Xmx4g` via zero-copy JDK 25 FFM `mmap`, whereas `llama.cpp` spent **65–69 s** eagerly repacking every weight tensor into RAM (`REPACK=1`).
* **CPU throughput gaps (JFR profile):**
  1. **Native quantized matmul & spin-wait imbalance (`61.7%` + `22.1%` decode, `52.3%` + `17.3%` prefill):** `Q8_0`/`MXFP4`/`Q4_0` kernels lacked 4-row 512-bit GEMV and 16×8 L1d micro-repacked GEMM (already present for `Q4_K`/`Q6_K`), `quantize_q8_0` was scalar C11, `MMAP_F32`/`MMAP_BF16` fell back to Java `QuantizationKernels.dotRowFloat`, and static `sliceStart`/`sliceEnd` row splitting left cores spinning on asymmetric X3D/P+E CCDs and mmap page faults.
  2. **Interpreted fused elementwise kernels (`5.7%` decode, `9.4%` prefill):** `CpuFloatKernels.evalFusedFloat` only fast-pathed 4 hardcoded patterns; every other fused graph (e.g. `clampedReluSqr`, multi-stream hyper-connection sums) fell into an interpreted `double[] regs` + `String` switch loop, while `OP_CLAMP` and multi-use `def` DAGs (`def c = ...; c * c`) were not fused at all.
  3. **Per-expert MoE dispatch overhead:** `runMoeStep` issued 20 separate `SpinPool` barriers per layer and `runMoeBatch` issued ~800 `SpinPool` barriers per layer with imperative `ArrayList` bucketing and scalar gather/scatter loops.

```mermaid
flowchart TD
    P1["Pillar 1 (BIP090-I1): Multi-ISA Native Kernels\n4-row 512-bit GEMV + 16x8 L1d micro-repacked GEMM\nAVX-512 quantize_q8_0 + native F32/BF16 mmap\nAtomicInteger dynamic tile work-stealing"]
    P2["Pillar 2 (BIP090-I2): Generic Fused Codegen\nOP_CLAMP + multi-use def DAG fusion in TensorOptPass\nCompile-time $fused$N / $fusedLoop$N JVM bytecode\nRetires hardcoded tryFastFloatFused patterns"]
    P3["Pillar 3 (BIP090-I3): Core tensor.matmulIndexed\nRank-polymorphic W.matmulIndexed(ids, x)\nCore frontend, CpuIndexedMatmulKernels, JVM & WasmGC\nSingle-barrier native FFM MoE dispatch"]
    LLM["babble-llm (Zero-copy 0.35 s mmap startup)\nPrefill: 8.3 -> 28.0 tok/s (3.37x)\nDecode: 4.6 -> 7.2 tok/s (1.57x)"]

    P1 --> LLM
    P2 --> LLM
    P3 --> LLM
```

---

## 2. Settled Design Decisions

### 2.1 `BIP090-D1`: First-Class Core `tensor.matmulIndexed`

`matmulIndexed` is a first-class core `tensor` method across the entire language (`babble-core`, `babble-runtime`, `babble-backend-jvm`, `babble-backend-wasm`, and `babble-llm`), never a private LLM intrinsic.

### 2.2 `BIP090-D2`: Rank-Polymorphic 2-Arg API

On a rank-3 numeric tensor `W: tensor of (DType, E, M, K)`:

* **1-D `ids: (P)` (`int` or `long`):**
  * `x: (K)` (broadcast across all `P` slots) → `(M, P)`
  * `x: (K, P)` (per-slot input) → `(M, P)`
* **2-D `ids: (T, B)` (`int` or `long`):**
  * `x: (K, B)` (broadcast across `T` per batch item `b`, quantizing `x` only `B` times) → `(M, T, B)`
  * `x: (K, T, B)` (per-`(t, b)` input) → `(M, T, B)`
* Optional explicit accumulator dtype via `W.matmulIndexed of Acc (ids, x)`.
* Out-of-bounds expert IDs (`eid < 0 || eid >= E`) deterministically throw `TensorShapeException` up front (even when `M == 0` or `K == 0`) across Interpreter, JVM, native FFM, and WebAssembly 3.0.

### 2.3 `BIP090-D3`: Compile-Time `$fused$N` JVM Bytecode Specialization

`JvmFusedTensorKernelGen` (invoked from `JvmTensorOptEmitter`, routed to `Scope.OPTIMIZER` in `CoverageScopes`) emits a deduplicated pair of synthetic static methods on the owning module class for every contiguous `float32` `HirExpr.TensorFusedKernel`:

* `$fused$N(Tensor..., float...) -> Tensor`: unboxed entry point validating dense offset-0 same-shape contiguity via `TensorRuntimeBridge.checkDenseFloat`, running sequentially for small tensors or dispatching via `LambdaMetafactory` (`TensorRuntimeBridge.FloatRangeFn`) over `SpinPool` for large tensors (`>= 65,536` arithmetic / `>= 32,768` transcendental), and falling back cleanly to `TensorRuntimeBridge.evalFusedKernel` for broadcast/strided/mmap views.
* `$fusedLoop$N(float[] out, float[] a..., float s..., int lo, int hi)`: register-resident unboxed `float[]` loop with zero step-dispatch switch and zero intermediate allocations.
* Retires `CpuFloatKernels.tryFastFloatFused`'s 4 hardcoded pattern matchers entirely.

### 2.4 `BIP090-D4`: `OP_CLAMP` & Multi-Use `def` DAG Fusion

* Extends `HirExpr.FusedTensorStep` with `int thirdRef` (default `-1`, `isTernary() == thirdRef >= 0`) to represent ternary `CLAMP(v, lo, hi)` with exact IEEE-754 parity (`v < lo ? lo : (v > hi ? hi : v)`, preserving `NaN`, `-0.0f`, `±Inf`, and `lo > hi`).
* Extends `TensorOptPass` with `fuseMultiUseDefs`: folds single-block, immutable, non-cell, dead-after-consumer `def` bindings into the immediately following fusable `TensorOp`/`TensorFusedKernel` while sharing the producer's step index across all uses (`def c = ...; c * c` computes `c` once per element with zero intermediate tensor allocation). Respects `literally (...)` barriers and preserves exact left-to-right effect/exception ordering.

### 2.5 `BIP090-D5`: Multi-ISA Zero-Copy L1d Micro-Repacked Native Kernels & Dynamic Tile Work-Stealing

* **AVX-512 VNNI (`babble_vnni.c`):** 4-row × 2-block 512-bit `vpdpbusd` GEMV (`n == 1`), zero-transpose small-`N` direct loop (`n == 2..3`, hot for sparse MoE prefill), `noinline` 16×8 L1d micro-repacked `transpose_16x8_u32` + shared `accumulate_u8_32_tile16_avx512vnni` GEMM (`n >= 4`) for `Q8_0`, `MXFP4`, and `Q4_0`, plus 16-wide `quantize_q8_0_avx512`.
* **AVX2 + ARM64 DotProd (`babble_vnni.c`):** row-outer 64-column tiled GEMM loops for `MXFP4`, `Q8_0`, and `Q4_0`.
* **Native `F32`/`BF16` mmap matmul:** `babble_matmul_f32` and `babble_matmul_bf16` (AVX-512 4-row GEMV + 4×4 GEMM, AVX2, and portable C11 scalar).
* **Dynamic tile work-stealing (`NativeQuantKernels.java`):** replaces static row slicing with `AtomicInteger` dynamic 16-row-aligned tiles across `tryQuantizedLeft`, `tryQuantizedTransposed`, `tryMatmulMulti`, and single-barrier `tryMatmulIndexed`.

### 2.6 `BIP090-D6`: Combined Implementation Phases

* `BIP090-I1`: Multi-ISA native kernels (`babble_vnni.h`, `babble_vnni.c`, `NativeQuantKernels.java`) + 245-case non-16-aligned `M`/`N` native-vs-Java parity tests.
* `BIP090-I2`: `FusedTensorStep.thirdRef`, `TensorOptPass` (`OP_CLAMP` + `fuseMultiUseDefs`), `JvmFusedTensorKernelGen`, `WasmTensorEmitter` ternary `CLAMP`, retirement of `tryFastFloatFused`, and `compiler/tensor_fused_specialization.batest.md`.
* `BIP090-I3`: Core `OP_MATMUL_INDEXED` across `babble-core`, `CpuIndexedMatmulKernels`, `JvmTensorEmitter`, `WasmTensorNormGen`, single-barrier `NativeQuantKernels.tryMatmulIndexed`, `nemochonk.ba` adoption, `types/tensor_matmul_indexed.batest.md`, `soundness/tensor_matmul_indexed_soundness.batest.md`, and native `matmulIndexed` tests in `LlmInferTestCase`.

---

## 3. Measured Benchmarks (`NemoChonk-Nano-95B-A7B-Preview-MXFP4.gguf`, 49.70 GiB, Ryzen 9 9955HX3D 16C/32T)

|                        Stage / Engine                        | Startup (mmap/load) | Test A Prefill (21 tok) |               Test A Decode (128 tok) |                       Test B Prefill (110 tok) |      Test B Decode (64 tok) |
|--------------------------------------------------------------|--------------------:|------------------------:|--------------------------------------:|-----------------------------------------------:|----------------------------:|
| `babble-llm` baseline (before `BIP090`)                      |          **0.42 s** |               4.3 tok/s |                             3.8 tok/s |                                      8.3 tok/s |                   4.6 tok/s |
| After `BIP090-I1` (Native kernels + dynamic tiles)           |          **0.35 s** |               9.0 tok/s |                             5.6 tok/s |                                     18.7 tok/s |                   6.1 tok/s |
| After `BIP090-I1` + `I2` (`$fused$N` + `CLAMP`/DAG fusion)   |          **0.35 s** |                       — |                                     — |                                     18.0 tok/s |                   6.7 tok/s |
| **After `BIP090-I1` + `I2` + `I3` (`matmulIndexed`)**        |          **0.35 s** |  **15.5 tok/s (3.60x)** |                 **7.0 tok/s (1.84x)** |                         **28.0 tok/s (3.37x)** |       **7.2 tok/s (1.57x)** |
| Reference: `llama.cpp b13705` (`-ngl 0 -t 16`, eager repack) |         64.7–68.9 s |   15.51 tok/s *(7 tok)* | 8.14 tok/s *(compl)* / 6.71 *(bench)* | 15.12 tok/s *(99 tok compl)* / 52.77 *(bench)* | 6.71 ± 1.83 tok/s *(bench)* |
