# BIP076: High-Level Compiler & `java.base` Tensor/Loop Optimizations with a Minimal Native Hardware Boundary

* **Status:** Implemented (`BIP076-I1`–`I6` all landed; `BIP076-D1`–`D9` settled; `BIP076-Q1`–`Q6` resolved)
* **Date:** 2026-12-22
* **Depends on:** `BIP033`, `BIP042`, `BIP043`, `BIP053`, `BIP064`, `BIP065`, `BIP075`
* **Amends:** `BIP033`, `BIP043`, `BIP075`

---

## 1. Motivation & Architectural Principle

`BIP075` proved that a real 8B-parameter open-weight LLM (`DeepSeek-R1-Distill-Llama-8B-Q4_K_M.gguf`, 4.58 GiB) written primarily in Babble (`babble-llm/`) can reach **`10.6–11.0 tok/s` decode** (~89%–92% of `llama.cpp`) and **`144.9–146.6 tok/s` long prefill** (~85%–86% of `llama.cpp`) with a **7.6× faster zero-copy mmap load time** (~220 ms vs. ~1,680 ms).

However, JFR profiling (`r7_vnni16x8_prefill.jfr`) and bytecode inspection (`javap` on `ModelBa`) uncovered an important structural imbalance:

|       Mode on `DeepSeek-R1-Distill-Llama-8B-Q4_K_M`        | Long Prefill (`1,462 tok`) | Decode (`128 tok`)  | Requires `--add-modules jdk.incubator.vector`? |
|------------------------------------------------------------|:--------------------------:|:-------------------:|:----------------------------------------------:|
| Native `libbabble_vnni` + `VectorTensorBackend`            |   **144.9–146.6 tok/s**    | **10.6–11.0 tok/s** |         Yes (emits incubator warning)          |
| Native `libbabble_vnni` **only** (plain `java.base` + FFM) |       **72.7 tok/s**       |    **8.4 tok/s**    |                       No                       |
| `llama.cpp` CPU (`-ngl 0 -t 16`, load-time repacked)       |        170.5 tok/s         |   11.3–11.9 tok/s   |                      N/A                       |

Why does omitting `--add-modules jdk.incubator.vector` drop prefill from `146.6 → 72.7 tok/s` and decode from `10.6 → 8.4 tok/s`, even though `libbabble_vnni` already handles 100% of the quantized matmuls (~46% of total prefill time)?

**Not** because FP32 attention, norms, RoPE, or `silu * up` require C11 or `jdk.incubator.vector`: HotSpot C2 SuperWord in plain `java.base` already auto-vectorizes contiguous `float[]` loops to 512-bit AVX-512 / 256-bit AVX2 FMA. Instead, four **general-purpose Babble compiler, runtime, and pure-Babble algorithmic gaps** are leaving performance on the table:

1. **Module-level scalar constants aren't folded across functions:** `javap` on `ModelBa.computeHeadBatchCausalPaged` shows even `def KV_PAGE_SIZE: int = 64` compiles to an `invokedynamic` `Namespace` lookup + `JavaTypes.unboxInt` inside hot loops.
2. **Incomplete high-level tensor fusion in `TensorOptPass`:** `TensorOptPass` currently fuses only elementwise unary/binary chains (`silu(gate) * up`), missing:
   * **Reduction + broadcast + elementwise fusion** (`rmsNorm`, `layerNorm`, `softmax`, `residual + rmsNorm` — currently `applyNormBatch` executes 5 separate passes and allocates 4 full `[4096, 256]` intermediate matrices per norm).
   * **Automatic sibling matmul fusion** (`wq.matmul(x)`, `wk.matmul(x)`, `wv.matmul(x)` sharing the same pure RHS `x` — currently `model.ba` works around this with manual `TB.matmul3`/`TB.matmul2` SPI escape hatches).
3. **Single-threaded, non-vectorizable `java.base` tensor runtime & 2-D indexing overhead:** `JvmCpuTensorBackend` and `TensorRuntimeBridge.evalFusedKernel` run elementwise/fused/reduction ops single-threaded and call scalar `Math.exp()` (blocking C2 auto-vectorization), while `model.ba`'s single-threaded RoPE + KV-cache scatter spends **~7.4% of total prefill time** calling `Tensor.getFloat2D(r, c)` millions of times.
4. **Pure-Babble attention loop structure blocks C2 auto-vectorization:** `model.ba`'s `computeHeadBatchCausalPaged` dispatches `par.map(0..<nHeads)` (reading shared KV pages 4× per GQA group) and computes `Q·K^T` via a scalar `dot = dot + q[d] * k[d]` loop whose IEEE-754 loop-carried `fadd` dependency prevents C2 SuperWord vectorization (~40× slower than AVX-512).

### Architectural Principle: Compiler First, Minimal Native Leaf

The goal of `BIP076` is to **improve Babble's compiler, `java.base` runtime, and idiomatic Babble algorithms first** so that **all workloads** (`examples/raytracer`, `babble-zstd`, `babblebabble`, scientific/numerical programs, and `babble-llm` on both JVM and WebAssembly) benefit — and keep the C11 native layer strictly limited to the **tiny hardware-instruction boundary** that the JVM/C2 genuinely cannot express (`vpdpbusd` / `sdot` / `usdot` int8 quantized matmul).

```mermaid
flowchart TD
    APP["Idiomatic Babble Program\n(model.ba, raytracer, babble-zstd, numerical code)\nNo manual TB.matmul3 / TB.tryPagedGqa escape hatches"]
    COMP["Babble HIR Optimizer (babble-core, JVM + Wasm)\n• Cross-fn module constant folding (BIP076-D2)\n• TensorOptPass: rmsNorm/softmax & sibling matmul fusion (D3, D4)\n• Contiguous tensor LICM hoisting (D5)"]
    RT["java.base Runtime (babble-runtime)\n• Parallel C2-auto-vectorizable float[] kernels (D6)\n• Shared low-latency SpinPool / ParallelSupport (Q1)\n• Zero jdk.incubator.vector anywhere in Babble"]
    NAT["Minimal C11 Native Leaf (libbabble_vnni, ~55 KiB)\nONLY hardware ops JVM lacks:\nint8 quantized matmul (vpdpbusd / sdot / AVX2 / scalar)\nPure java.base fallback when C11 is unavailable"]

    APP --> COMP
    COMP --> RT
    COMP --> NAT
```

---

## 2. Design Decisions

### `BIP076-D1`: Strict Minimal Native Hardware Boundary

* Native C11 code (`libbabble_vnni`) is scoped strictly to operations where the JVM has no hardware-intrinsic equivalent — today, the five quantized integer dot-product matmuls (`Q4_K`, `Q6_K`, `Q5_K`, `Q4_0`, `Q8_0` × `Q8_K`/`Q8_0` via `vpdpbusd` / `vpmaddubsw` / `vdotq_s32`).
* Attention, norms (`rmsNorm` / `layerNorm`), `softmax`, activations (`silu` / `gelu`), RoPE, KV-cache management, tokenization, and sampling **never** move into C11. They stay in Babble and `java.base` `babble-runtime`.
* `babble-runtime` remains strictly `java.base`-only (`RuntimeBoundaryTestCase`), with zero native libraries and zero `jdk.incubator.vector` imports.

### `BIP076-D2`: Cross-Function Module Constant Propagation (resolves `BIP076-Q6`)

* Extend `HirConstFolder` / `HirSccpPass` (`babble-core`) to propagate immutable module-level `def` bindings whose post-const-fold initializer is a **scalar literal** (`bool`, `byte`, `short`, `char`, `int`, `long`, `float`, `double`, `string`, `null`) or **`enum` constant** — **intra-module at `-O1` and `-O2`**, and **cross-module at `-O2`** via `TypedModuleSummary` / `CrossModuleInlineExporter`.
* **Static TDZ-safety guard:** intra-module folding only fires when no earlier top-level initializer statement before the `def` can execute arbitrary code / observe TDZ (e.g., pure constant/declaration prefixes at the top of a module such as `def KV_PAGE_SIZE: int = 64`), and cross-module folding is unconditionally TDZ-safe because imported modules finish initializing before callers access exports.
* Reuses `babble-maven-plugin`'s existing `CompileManifest` reverse-dependency invalidation (`BIP055-I5`) with zero incremental-build changes, respects `literally (...)` (`BIP048-D5`), and complements `BIP071-P5`'s typed module `var` globals on WebAssembly.

### `BIP076-D3`: Pure `-O2` E-Graph-Driven Algebraic Simplification & Kernel Fusion in `TensorOptPass` (resolves `BIP076-Q2`, `BIP076-Q3`)

* Keep `BIP033`'s core `tensor` surface API minimal — add **zero** new composite ML methods (`rmsNorm`/`softmax`) to `tensor`. Retain lightweight direct view and elementwise fusion at `-O1`, and leverage Babble's existing bounded `EGraph` (`babble-core/src/main/java/org/babblelang/ir/egraph/EGraph.java`, proven in `BIP042`'s `PipelineRewritePass`) inside `TensorOptPass` at **`-O2`** (invoked only on blocks containing `HirExpr.TensorOp` so non-tensor code pays zero compile-time cost):
  * **Lift straight-line pure tensor DAGs** (`HirTensorLifter`, preserving multi-use `def` sharing across e-classes) into a compact `TENSOR_*` e-node dialect (`ADD`, `MUL`, `DIV`, `SQRT`, `RSQRT`, `EXP`, `SILU`, `MEAN`, `MAX`, `SUM`, `MATMUL`, `TRANSPOSE`, `PERMUTE`, `RESHAPE`, plus fused targets `RMS_NORM`, `RMS_NORM_DIV`, `LAYER_NORM`, `SOFTMAX`, `FUSED_ELEM`).
  * **Strictly bit-exact declarative `TensorRules`** (preserving exact cross-mode floating-point parity under `BIP029`/`BIP032`):
    * **View & scale algebra:** `transpose(transpose(x)) -> x`, `permute` composition, `(A * c) @ B <-> (A @ B) * c`, view commutation across elementwise ops, and shape-aware matmul chain reassociation (`(A @ B) @ C` vs. `A @ (B @ C)` guided by static `TensorShape` dimensions in the cost model).
    * **Commutativity & normalization fusion:** `a + b <-> b + a`, `a * b <-> b * a`, and multi-`def` e-class sharing canonicalize equivalent spellings of **RMSNorm** (`x * ((x * x).mean(axis) + eps).rsqrt() * w`, Gemma `(1 + w)` variant, and exact-division `x / sqrt(...)` -> `RMS_NORM_DIV`), **LayerNorm**, **Softmax**, and **Residual + Norm** without introducing 1-ULP reassociation drift.
  * **DAG-aware cost-guided extraction (`TensorRules.costModel()`):** prefers single-pass fused kernels over multi-pass intermediate allocations, tracks shared e-classes so multi-use heavy producers (`matmul`, `norm`) are never duplicated, and preserves `FbipReusePass` Pattern C `const unique` in-place reuse (`BIP033-I5`).
  * **Formal auditability:** declarative `TensorRules` mirror `BIP042`'s `PipelineRules` and can be verified by `BIP046-I2`'s Z3 / Lean 4 harness.

### `BIP076-D4`: Automatic Sibling Matmul Fusion in `TensorOptPass` (resolves `BIP076-Q4`)

* Run a lightweight post-extraction block pass in `TensorOptPass` that detects sibling `w1.matmul(x)`, `w2.matmul(x)`, …, `wk.matmul(x)` statements (including runtime `dyn` shapes) in the same block sharing an identical `HirExpr.Var` RHS `x`, where every `w_i` is `HirPurity.isPure` (e.g., local or field load) and no intervening side-effecting or throwing statement appears between them (only other pure non-dependent `def`s), rewriting them into a single `MATMUL_MULTI` HIR op.
* `MATMUL_MULTI` validates all `(w_i, x)` shapes and dtypes in **left-to-right source order** before dispatching any parallel compute, guaranteeing exact `TensorShapeException` order parity with sequential execution across all 11 engines (`BIP067`).
* Eliminates manual `TB.matmul2` / `TB.matmul3` SPI escape hatches from user code (`model.ba`).

### `BIP076-D5`: Pure Compiler Contiguous Tensor Loop-Hoisting (resolves `BIP076-Q5`)

* Keep `tensor`'s immutable abstraction leak-free (add **zero** `asConstArray()` / backing-array escape surface API).
* Implement counted-loop contiguous tensor hoisting in `HirLicmPass` + `JvmTensorEmitter` / `TensorRuntimeBridge`: for any counted `for` loop indexing a loop-invariant `tensor of (float, ...)` via `t.get(i)` or `t.get(r, c)`, hoist a single pre-loop contiguity + shape guard extracting the backing `float[]` base array, flat offset, and row stride (falling back cleanly to the general strided path for non-contiguous views or quantized mmap).
* Inside the loop body, emit direct `faload` on the hoisted `float[]` — eliminating millions of virtual/strided `Tensor.getFloat2D(int, int)` calls (currently ~7.4% of 146 tok/s prefill in `model.ba`'s RoPE + KV scatter) and unlocking HotSpot C2 range-check elimination and SuperWord auto-vectorization for every Babble tensor program on JVM and WebAssembly.

### `BIP076-D6`: Shared `babble-runtime` `SpinPool`, Parallel `java.base` Kernels & Shared `fastExpFloat` (resolves `BIP076-Q1`, `BIP076-Q3`)

* **Shared low-latency `SpinPool` in `babble-runtime`:** promote `SpinPool` (strictly `java.base`-only, lazy daemon init, `LockSupport.parkNanos` idle parking to 0% idle CPU) into `babble-runtime` to back **both** `JvmCpuTensorBackend` and flat (non-nested) `PlatformRuntime.parallelFor` calls in `Jdk25PlatformRuntime` — propagating ambient `ScriptRuntime` (`ScopedValue`), fail-fast cancellation (`ParallelProtocol.lean`), and falling back automatically to `ForkJoinPool` for nested `parallel (...)`. This eliminates `ForkJoinPool` wake latency across `JvmCpuTensorBackend`, `model.ba`'s pure-Babble GQA & RoPE, and `examples/raytracer`.
* **Parallel C2-auto-vectorizable `java.base` tensor kernels:** parallelize `JvmCpuTensorBackend` and `TensorRuntimeBridge` (`elementwiseBinary`, `elementwiseUnary`, `evalFusedKernel`, `rmsNorm`, `layerNorm`, `softmax`, `reduce`, and fallback `Q4_K`/`Q6_K` matmul) over `SpinPool` using contiguous `float[]` loops structured for HotSpot C2 SuperWord 512-bit AVX-512 / 256-bit AVX2 auto-vectorization.
* **Shared deterministic `fastExpFloat` precision contract (`BIP076-Q3`):** use a shared, branchless, C2-auto-vectorizable Cody-Waite degree-6 minimax `fastExpFloat` (`<= 3 ULP` max error, exact on `0`, `±inf`, `NaN`) for `float32` ML activations (`silu`, `sigmoid`, `gelu`) identically across `CpuFloatKernels` / `JvmCpuTensorBackend` (so `Interpreter`, `-O0`, `-O1`, and `-O2` remain 100% bit-identical on JVM) and `WasmTensorNormGen` / `WasmTensorOpsGen`, while keeping strict `(float) Math.exp` / `fdlibm` on `tensor.exp()`, `math.exp()`, all `double` tensors, and fused `-O2` `OP_SOFTMAX` (so `OP_SOFTMAX` preserves exact 4-mode `floatToRawIntBits` parity with `(x - x.max).exp() / sum`; pure-Babble GQA in `model.ba` uses its inline Cody-Waite `fastExpF` per `BIP076-D7`).

### `BIP076-D7`: Pure-Babble Tiled FlashAttention-Style GQA & Parallel RoPE in `model.ba`

* Rewrite `model.ba`'s pure-Babble causal GQA attention so it needs zero C11 and zero `jdk.incubator.vector`:
  * **GQA KV-head grouping:** Dispatch over `(kvHead, queryBlock)` via `std/parallel` so all `G = nHeads / nKv` query heads (4 in Llama-3 8B) share each K/V page load once instead of 4×.
  * **FlashAttention-style online softmax tiling:** Process KV pages in fixed tiles (`KV_PAGE_SIZE = 64`), maintaining running `(max, sumExp, acc[hDim])` without materializing a full `scores[maxSeq]` array across the entire context.
  * **C2-auto-vectorizable tiled `Q·K^T`, softmax, and `P·V` loops:** Structure `Q·K^T` over a tile of query/key pairs (`scores[j] += q_d * k[j][d]`, broadcast-FMA across a 16-wide tile with **no** loop-carried `fadd` dependency!), compute tile exponentials with a branchless pure-Babble Cody-Waite polynomial `exp` helper on `array of float` (avoiding scalar `math.exp(...)` stubs), and keep the already-vectorizable `V` AXPY loop (`out[d] += w * v[d]`), so HotSpot C2 emits 512-bit AVX-512 FMA directly from Babble-compiled bytecode!
* Parallelize RoPE rotation and KV-cache scatter in `model.ba` across batch tokens/heads using `BIP043` `std/parallel` (`par.forEach` / `par.map`) on top of `BIP076-D5`'s hoisted contiguous tensor indexing.

### `BIP076-D8`: Retiring `jdk.incubator.vector` Entirely & Shrinking `TensorBackend` SPI

* Once pure Babble + `java.base` reaches `>= 90%` of the current non-matmul baseline, **drop `--add-modules jdk.incubator.vector` and the entire `org.babblelang.llm.vector` backend completely** (`VectorTensorBackend`, `VectorGemmKernels`, `VectorGqaKernels`, `VectorElementwiseKernels`), along with all `--add-modules jdk.incubator.vector` compiler/Surefire/CLI flags and the bespoke `TensorBackend.pagedGqa` / `TB.tryPagedGqa` / manual `TB.matmul2` / `TB.matmul3` escape hatches in `model.ba` and `babble-runtime`.
* Simplify `babble-llm`'s `LlmTensorBackend` to a clean **2-tier `java.base`-only architecture** (zero incubator modules anywhere in the repository):
  1. **Tier 1 (Default native leaf):** `NativeQuantKernels` (`libbabble_vnni`, quantized matmul only, via standard JDK 25 FFM) + `java.base` `JvmCpuTensorBackend` + pure-Babble GQA/RoPE — runs at full speed with plain **`java --enable-native-access=ALL-UNNAMED -jar llm.jar`** and zero incubator warnings.
  2. **Tier 2 (Always-available pure `java.base` fallback):** `JvmCpuTensorBackend.INSTANCE` (parallelized over `SpinPool` with C2-auto-vectorizable `float[]` kernels, including C2-friendly `Q4_K`/`Q6_K` fallback loops when native is unavailable or disabled via `-Dbabble.llm.native=false` / `--illegal-native-access=deny`).
* `TensorBackend` SPI shrinks back to the minimal core contract (`matmul`, `matmulMulti`, elementwise/fused/norm/reduce), removing `pagedGqa` and all `jdk.incubator.vector`-specific hooks.

### `BIP076-D9`: Target-Neutral Verification Across All Engines & Workloads

* All compiler passes (`BIP076-D2`–`D5`) live in `babble-core` and apply identically to both JVM and WebAssembly 3.0, tested with `hir`/`jvm`/`wat` goldens under `babble-tests/src/test/batest/compiler/`, preemptive `BIP032` adversarial soundness trials, and cross-workload benchmarks on `examples/raytracer`, `babble-zstd`, `examples/babblebabble`, and `babble-llm`.

---

## 3. Settled Questions

All design questions (`BIP076-Q1`–`Q6`) are resolved:

|  Question   |         Decision         |                                                                                                              Resolution                                                                                                              |
|-------------|--------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `BIP076-Q1` | `BIP076-D6`              | Promote `SpinPool` to `babble-runtime` for both `JvmCpuTensorBackend` and flat `PlatformRuntime.parallelFor` (keeping `ForkJoinPool` for nested `parallel (...)` and preserving `ScopedValue` / `ParallelProtocol.lean` invariants). |
| `BIP076-Q2` | `BIP076-D3`              | Pure `-O2` `EGraph` (`TensorRules`) fusion with zero new `tensor` surface methods; retain lightweight direct view/elementwise fusion at `-O1`.                                                                                       |
| `BIP076-Q3` | `BIP076-D3`, `BIP076-D6` | Shared deterministic Cody-Waite `fastExpFloat` on `float32` ML activations (`silu`/`sigmoid`/`gelu`/`softmax`) across JVM & Wasm; strict `Math.exp` on `exp()` and `double`; strictly bit-exact `TensorRules`.                       |
| `BIP076-Q4` | `BIP076-D4`              | Fuse sibling matmuls across pure straight-line windows (including `dyn` shapes) with left-to-right shape validation before parallel dispatch.                                                                                        |
| `BIP076-Q5` | `BIP076-D5`              | Pure compiler LICM hoisting of `t.get(i)` / `t.get(r, c)` on loop-invariant contiguous tensors; zero `asConstArray()` surface escape hatch.                                                                                          |
| `BIP076-Q6` | `BIP076-D2`              | Fold immutable module scalar & `enum` `def`s (intra-module `-O1`/`-O2`, cross-module `-O2`) with a static TDZ-safety guard, reusing `CompileManifest`'s existing reverse-dependency invalidation.                                    |

---

## 4. Planned Implementation Phases

```mermaid
flowchart LR
    P1["P1: Module Constant\nFolding (D2)"] --> P5["P5: Pure-Babble Tiled\nFlashAttention GQA (D7)"]
    P2["P2: babble-runtime SpinPool,\nParallel java.base Kernels &\nfastExpFloat (D6)"] --> P3["P3: E-Graph TensorOptPass\n& Sibling Matmul Fusion (D3, D4)"]
    P2 --> P4["P4: Contiguous Tensor LICM\n& Parallel RoPE (D5)"]
    P2 --> P5
    P4 --> P5
    P3 --> P6["P6: Drop jdk.incubator.vector\n& Full Benchmark Gate (D8, D9)"]
    P5 --> P6
```

### `BIP076-I1`: Cross-Function Module Constant Folding (`BIP076-D2`)

* Implement intra-module (`-O1`/`-O2`) and cross-module (`-O2`) immutable module scalar and `enum` `def` constant propagation in `HirConstFolder` / `HirSccpPass` with the static TDZ-safety guard (respecting `literally (...)` and `CompileManifest` reverse dependencies).
* Verify with `hir`/`jvm`/`wat` goldens (`compiler/module_const_fold.batest.md`), preemptive `BIP032` trials (TDZ before init, throwing initializers, `var` vs. `def`), and bytecode inspection of `ModelBa`, `examples/raytracer`, and `babble-zstd`.

### `BIP076-I2`: `babble-runtime` `SpinPool`, Parallel C2-Vectorizable `java.base` Kernels & `fastExpFloat` (`BIP076-D6`)

* Promote `SpinPool` (`java.base`-only, lazy daemon init, idle parking to 0% CPU) into `babble-runtime`, wiring it into both `JvmCpuTensorBackend` and flat (non-nested) `PlatformRuntime.parallelFor` in `Jdk25PlatformRuntime` (propagating `ScopedValue` `ScriptRuntime`, preserving `ParallelProtocol.lean` fail-fast cancellation, and falling back to `ForkJoinPool` for nested `parallel (...)`).
* Parallelize `JvmCpuTensorBackend` and `TensorRuntimeBridge` over `SpinPool` with C2-auto-vectorizable `float[]` loops across elementwise, fused elementwise, reduction, fallback `Q4_K`/`Q6_K` quantized matmul, and new single-pass runtime entry points for `rmsNorm` (`* rsqrt` and exact `/ sqrt` variants), `layerNorm`, and `softmax`.
* Land shared deterministic Cody-Waite `fastExpFloat` for `float32` ML activations (`silu`, `sigmoid`, `gelu`, `softmax`) identically across `JvmCpuTensorBackend` and `WasmTensorOpsGen`, keeping strict `Math.exp`/`fdlibm` on `exp()` and `double`.
* Verify `RuntimeBoundaryTestCase`, `BIP032` concurrency/cancellation stress tests, and `-Pbatest` `Shared Runtime` coverage.

### `BIP076-I3`: E-Graph `TensorOptPass` & Automatic Sibling `MATMUL_MULTI` Fusion (`BIP076-D3`, `BIP076-D4`)

* Add the `-O2` `TENSOR_*` e-node dialect, `HirTensorLifter`, strictly bit-exact `TensorRules`, and DAG-aware cost-guided extraction (mirroring `BIP042`'s `PipelineRewritePass`) inside `TensorOptPass` targeting `BIP076-I2`'s fused `rmsNorm` / `layerNorm` / `softmax` runtime entry points and view/scale algebra (keeping fast direct view/elementwise fusion at `-O1`).
* Add the post-extraction straight-line sibling `MATMUL_MULTI` fusion pass (supporting `dyn` shapes with left-to-right validation) and migrate `model.ba` from manual `TB.matmul2`/`TB.matmul3` calls back to idiomatic `.matmul(...)`.
* Verify with `hir`/`jvm`/`wat` goldens, `-Pbatest` `Optimizer`/`Compiler` coverage, and `BIP032` exception-order / aliasing trials.

### `BIP076-I4`: Contiguous Tensor LICM Hoisting & Pure-Babble Parallel RoPE (`BIP076-D5`)

* Implement counted-loop contiguous tensor array/stride hoisting in `HirLicmPass` + `JvmTensorEmitter` (eliminating per-element `Tensor.getFloat2D` overhead inside hot loops with zero new surface API).
* Refactor `model.ba` RoPE + KV-cache scatter to run in parallel via `std/parallel` (backed by `BIP076-I2`'s `SpinPool`) over hoisted contiguous tensor accesses. *(Independent of `BIP076-I3`.)*

### `BIP076-I5`: Pure-Babble Tiled FlashAttention-Style GQA in `model.ba` (`BIP076-D7`)

* Building on `BIP076-I1` (`KV_PAGE_SIZE` constant-folded), `BIP076-I2` (`SpinPool` `std/parallel`), and `BIP076-I4` (fast contiguous indexing), replace `model.ba`'s scalar `computeHeadBatchCausalPaged` with a pure-Babble, KV-head-grouped (`GQA-Group4`), single-pass online-softmax tiled attention kernel using C2-vectorizable broadcast-FMA `Q·K^T`/`P·V` loops and a branchless pure-Babble Cody-Waite polynomial tile `exp`.
* Verify exact numerical parity against the scalar reference across `interpret`, `-O0`, `-O1`, `-O2`, and short/long/sliding-window contexts.

### `BIP076-I6`: Drop `jdk.incubator.vector` Completely & End-to-End Verification (`BIP076-D8`, `BIP076-D9`)

* Once `BIP076-I1`–`I5` hit target speed without incubator modules, delete `org.babblelang.llm.vector.*` (`VectorTensorBackend`, `VectorGemmKernels`, `VectorGqaKernels`, `VectorElementwiseKernels`), remove `--add-modules jdk.incubator.vector` from `babble-llm/pom.xml` (simplifying Surefire to 2 clean tiers: pure `java.base` and `java.base` + native FFM) and all docs, and remove `TensorBackend.pagedGqa` + `TB.tryPagedGqa` + manual `TB.matmul2`/`TB.matmul3` hooks from `babble-runtime` and `model.ba`.
* Benchmark `DeepSeek-R1-Distill-Llama-8B-Q4_K_M.gguf` on plain `java --enable-native-access=ALL-UNNAMED -Xmx4g -jar babble-llm/target/llm.jar` alongside `examples/raytracer`, `babble-zstd`, and `examples/babblebabble`, and promote `BIP076` to `04-implemented/`.

---

## 5. Verification & Target Exit Criteria

* **Zero `jdk.incubator.vector` anywhere in the codebase:** zero `--add-modules jdk.incubator.vector` flags in POMs, tests, scripts, or READMEs, zero `jdk.incubator.vector` imports, and `java --enable-native-access=ALL-UNNAMED -Xmx4g -jar babble-llm/target/llm.jar` reaches **`>= 135–160 tok/s` long prefill** and **`>= 10.5–11.0 tok/s` decode** on `DeepSeek-R1-Distill-Llama-8B-Q4_K_M.gguf` (Ryzen 9 9955HX3D), with zero incubator warning banner.
* **Minimal native boundary preserved:** `babble-llm/src/main/native/babble_vnni.c` contains strictly quantized matmul primitives (`Q4_K`/`Q6_K`/`Q5_K`/`Q4_0`/`Q8_0`), and `-Dbabble.llm.skipNative=true` + `--illegal-native-access=deny` continue to pass all tests cleanly.
* **Broad workload wins & zero regressions:** Measurable or neutral-to-positive benchmarks on `examples/raytracer` (byte-identical `scene.ppm`), `babble-zstd`, and `examples/babblebabble`; full CI green across all 11 `BIP067` engines, `RuntimeBoundaryTestCase`, `ArchitectureBoundaryTestCase`, `AxiomsTestCase`, Spotless (`Java`, `C11`, `Markdown`), and all 7 `-Pbatest` JaCoCo scopes.
