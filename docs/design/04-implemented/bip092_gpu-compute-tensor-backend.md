# BIP092: Compute GPU as a Tensor Backend (WebGPU / WGSL on WebAssembly 3.0 & Native GPU SPI on JVM)

|                   |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
|-------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 092                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| **Date**          | 2026-12-25                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| **Status**        | Implemented (`BIP092-D1`–`BIP092-D13` settled; `BIP092-Q1`–`BIP092-Q8` resolved; `BIP092-I1`–`BIP092-I6` implemented)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
| **Depends on**    | Tensors & dimensional safety ([bip033_tensors.md](bip033_tensors.md)), standard library ([bip051_standard-library.md](bip051_standard-library.md)), 2×3 capabilities & `AliasHeap` ([bip053_unified-capabilities-alias-heap-and-typed-tree.md](bip053_unified-capabilities-alias-heap-and-typed-tree.md)), eleven-engine parity ([bip067_eleven-engine-batest-matrix.md](bip067_eleven-engine-batest-matrix.md)), JDK 25 LTS & FFM ([bip074_upgrading-minimum-jdk-to-25.md](bip074_upgrading-minimum-jdk-to-25.md)), `babble-llm` ([bip075_streaming-http-and-deepseek-r1-llm-inference.md](bip075_streaming-http-and-deepseek-r1-llm-inference.md)), bit-exact tensor e-graph & fusion ([bip085_egraph-tensor-equivalence-rules-and-fusion.md](bip085_egraph-tensor-equivalence-rules-and-fusion.md)), symbolic-shape tensor e-graph ([bip087_symbolic-shape-tensor-egraph-rules.md](bip087_symbolic-shape-tensor-egraph-rules.md)), Wasm hybrid linear memory & SIMD ([bip089_wasm-hybrid-linear-memory-and-simd.md](bip089_wasm-hybrid-linear-memory-and-simd.md)), and generic tensor kernels, fused codegen & `matmulIndexed` ([bip090_generic-tensor-kernels-fused-codegen-and-matmul-indexed.md](bip090_generic-tensor-kernels-fused-codegen-and-matmul-indexed.md)) |
| **Amends**        | WebAssembly 3.0 backend ([bip025_compile-to-wasm.md](bip025_compile-to-wasm.md): optional `babble_gpu` host import namespace and `.wasm` passive WGSL segments under `-target wasm-js`), tensors ([bip033_tensors.md](bip033_tensors.md): lazy GPU-resident `TensorStorage` / `$Tensor` handle, VRAM lifecycle, and opt-in GPU numerical contract), standard library ([bip051_standard-library.md](bip051_standard-library.md): portable 6-function `std/gpu` module), and `babble-llm` ([bip075_streaming-http-and-deepseek-r1-llm-inference.md](bip075_streaming-http-and-deepseek-r1-llm-inference.md): WebGPU and native GPU offload for dense and sparse-MoE GGUF inference)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
| **Scope**         | Leveraging compute GPUs as a first-class, strictly opt-in tensor execution backend across **WebAssembly 3.0 (`-target wasm-js` via WebGPU / WGSL)** and **JVM (via an optional `ServiceLoader` `TensorBackend` provider over JDK 25 FFM `webgpu.h` / `wgpu-native` / Dawn sharing the exact same WGSL shader layer, while keeping `TensorBackend` open to vendor CUDA/Metal/Vulkan/PJRT plugins)** — covering lazy device-resident storage, self-contained `.wasm` passive WGSL shader segments, zero-copy `$mem_local` DMA transfers (`BIP089-D4`), JSPI synchronous readback, `const unique` VRAM buffer donation (`BIP053`), hybrid pinned-layer + LRU VRAM weight caching, AOT `HirExpr.TensorFusedKernel` → WGSL shader specialization (mirroring `BIP090-D3`), minimal portable `std/gpu` telemetry/budget hooks, dense tiled GEMM/GEMV and fused normalization/softmax/FlashAttention kernels, zero-repack GGML quantized (`Q4_0`/`Q8_0`/`Q4_K`/`Q5_K`/`Q6_K`/`MXFP4`) + `matmulIndexed` MoE shaders for `babble-llm`, and headless Chrome/SwiftShader + `libwgpu_native`/Lavapipe CI verification.                                                                                                                                                                  |
| **Compatibility** | Purely additive and strictly opt-in with zero grammar or core-type changes. Default execution across all eleven `BIP067` engines remains 100% bit-exact CPU (`Interpreter`, JVM `-O0`/`-O1`/`-O2`, Wasm `-O0`/`-O1`/`-O2`, `babblebabble`, and Lean). Modules compiled without GPU offload emit zero `babble_gpu` imports and retain unchanged minimal `.wasm` footprints (~4.5 KB). `-target wasm-bare` stays zero-host-import pure compute (`std/gpu` returns `false`/`""`/`0`/no-op), `babble-runtime` remains strictly `java.base`-only, and `literally (...)` (`BIP048`) forces bit-exact CPU execution.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |

---

## 1. Motivation & Why Babble's Tensor Stack Is Ready for Compute GPUs

Babble's tensor stack has matured through four implemented layers: dimensionally-safe immutable `tensor` types and zero-copy `MappedRegion` quantized storage ([BIP033](bip033_tensors.md)), bit-exact and symbolic e-graph fusion ([BIP085](bip085_egraph-tensor-equivalence-rules-and-fusion.md), [BIP087](bip087_symbolic-shape-tensor-egraph-rules.md)), hybrid linear memory and Fixed-Width `v128` SIMD on WebAssembly 3.0 ([BIP089](bip089_wasm-hybrid-linear-memory-and-simd.md)), and multi-ISA AVX-512 VNNI / ARM64 DotProd native kernels, compile-time `$fused$N` codegen, and `tensor.matmulIndexed` ([BIP090](bip090_generic-tensor-kernels-fused-codegen-and-matmul-indexed.md)).

Even after `BIP089` and `BIP090`, CPU execution hits hard physical ceilings on modern ML and numerical workloads:

1. **Memory-bandwidth ceiling on LLM decode & MoE GEMV:** Autoregressive token generation in `babble-llm` (`DeepSeek-R1-Distill-Llama-8B-Q4_K_M`, `NemoChonk-Nano-95B-A7B-MXFP4`) is dominated by streaming quantized weights through memory. Desktop DDR5 delivers ~60–100 GB/s across all CPU cores (yielding ~7–9 tok/s on `BIP090` AVX-512 VNNI), whereas Apple Silicon unified memory and discrete GPUs deliver 200–1,000+ GB/s.
2. **Browser & WebAssembly compute ceiling:** On `-target wasm-js`, single-threaded 128-bit `v128` SIMD (`WasmSimdKernelsGen`) is 5–15× slower than multi-core native AVX-512 CPU, and `BIP072` worker pools still face browser COOP/COEP constraints and CPU memory bandwidth. Interactive browser LLM inference and large matrix workloads on Wasm require GPU compute.
3. **Compute-bound prefill & dense contractions:** Prompt prefill (`N >= 16`), attention projections, `matmul`/`matmulNT`/`matmulTN`/`matmulBias`, and `matmulIndexed` (`BIP090-I3`) scale dramatically on SIMT workgroups with on-chip `var<workgroup>` shared-memory tiling (10–50× over Wasm CPU SIMD; 3–10× over desktop CPU).

### 1.1 Architectural Assets Babble Already Has

Adding a GPU tensor backend to an imperative, mutable dynamic language requires runtime graph tracing, alias tracking, and defensive copies. Babble's compiler and runtime already eliminate those problems by construction:

| Existing Babble Capability                                                                 | Where It Lives Today                                                                                                                                     | How `BIP092` Leverages It Directly                                                                                                                                                                                                |
|:-------------------------------------------------------------------------------------------|:---------------------------------------------------------------------------------------------------------------------------------------------------------|:----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Immutable, statically shaped tensors & zero-copy views** (`BIP033`)                      | `Tensor`, `TensorStorage`, `WasmTensorCoreGen`, `WasmTensorViewGen`                                                                                      | Views (`transpose`, `permute`, `slice`, `broadcast`, `reshape`, `unsqueeze`, `squeeze`) stay metadata-only over device buffers with zero GPU launches or copies.                                                                  |
| **2×3 ownership & `const unique` FBIP reuse** (`BIP053`, `BIP033-I5`)                      | `FbipReusePass` Pattern C (`reuseFirstUnique` on `HirExpr.TensorOp` & `TensorFusedKernel`)                                                               | Maps 1-to-1 onto **in-place VRAM mutation and immediate `GPUBuffer` pool recycling** for dead intermediates without waiting for host GC.                                                                                          |
| **E-graph canonicalization & multi-use DAG fusion** (`BIP085`, `BIP087`, `BIP090-I2`)      | `TensorOptPass`, `TensorO2Optimizer`, `HirExpr.TensorFusedKernel` (`FusedTensorStep` incl. ternary `CLAMP`)                                              | Eliminates redundant views, fuses residual+norm (`addRmsNorm` single/pair), `matmulNT`/`TN`/`Bias`/`Scale`, `softmax`/`logSoftmax`, and arbitrary `float` DAGs before GPU dispatch — minimizing kernel launches and VRAM traffic. |
| **Opt-in `$mem_local` linear memory & host slab** (`BIP089-I1`–`I9`)                       | `WasmLinearMemoryGen`, `WasmHostExports`, `WasmJsGlueGen` (`_babble_mem`, `_babble_io_alloc`/`_free`)                                                    | Directly supplies linear `ArrayBuffer` views (`new Uint8Array(mem.buffer, ptr, len)`) required by WebGPU's `queue.writeBuffer` and `GPUBuffer.getMappedRange()`, bypassing WasmGC's inability to expose raw typed-array views.    |
| **Pluggable `TensorBackend` SPI & `TensorStorage.backendHandle`** (`BIP033-D11`, `BIP074`) | `TensorBackend` (`ServiceLoader`, `matmulMulti`, `matmulIndexed`, `evalFusedFloat`, `supportsRegions`), `TensorStorage.backendHandle`, `FfmMappedRegion` | Drops a JVM GPU backend (`babble-gpu-wgpu`) in via `ServiceLoader` + JDK 25 FFM (`MemorySegment`) while keeping `babble-runtime` strictly `java.base`-only (`RuntimeBoundaryTestCase`).                                           |
| **Zero-dependency headless Chrome CDP harness** (`BIP080`)                                 | `src/tools/smoke_browser_pages.mjs`                                                                                                                      | Runs real browser WebGPU + WasmGC + JSPI compute tests over Chromium's built-in SwiftShader Vulkan driver in CI with zero npm dependencies.                                                                                       |

```mermaid
flowchart TB
    Src["Babble Source\n(BIP033 Tensors, BIP090 matmulIndexed, std/gpu, babble-llm)"] --> Opt["HIR + BIP085/087 E-Graph + BIP090 DAG Fusion\n+ BIP053 const unique FBIP flags (reuseFirstUnique)"]

    Opt --> Wgsl["Shared Portable WGSL Layer (org.babblelang.gpu.wgsl)\n• Parameterized Dense, Norm, Softmax, FlashAttention & GGML Quantized Shaders\n• AOT WgslFusedKernelGen (TensorFusedKernel -> @compute WGSL)"]

    Opt --> WasmPath["WebAssembly 3.0 (-target wasm-js --gpu=webgpu|auto)\n• $Tensor with lazy $GpuTensorStorage handle\n• Self-contained .wasm passive WGSL data segments\n• BIP089 $mem_local DMA slab (zero-copy ArrayBuffer)\n• Thin babble_gpu host import ABI (9 functions)"]
    Wgsl --> WasmPath
    WasmPath --> JsGlue["WasmJsGlueGen WebGPU Runtime\n• options.gpu ?? globalThis.navigator?.gpu\n• GPUDevice + GPUCommandEncoder batcher + lazy pipelines\n• Bucketed GPUBuffer pool + JSPI Suspending readback"]
    JsGlue --> WebGpu["Browser navigator.gpu / Headless Chrome CI / Node Dawn\n(Vulkan / Metal / Direct3D 12)"]

    Opt --> JvmPath["JVM Backend (babble-gpu-wgpu, ServiceLoader TensorBackend)\n• TensorStorage.backendHandle (GpuBufferHandle)\n• Hybrid pinned-layer + LRU FfmMappedRegion weight cache\n• Automatic CPU fallback (BIP090 NativeQuant / JvmCpu)"]
    Wgsl --> JvmPath
    JvmPath --> Ffm["JDK 25 FFM webgpu.h C ABI\n(libwgpu_native / libwebgpu_dawn)"]
    Ffm --> NativeGpu["Native GPU Drivers\n(Vulkan / Metal / Direct3D 12 / Lavapipe CI)"]
```

---

## 2. Architectural Options Evaluated

| Option                                                                             | Compute API & Shader Model                                                                                                                               | Target Reach                                                                                                                         | Evaluation & Verdict                                                                                                                                                                                                                                                                                                                                  |
|:-----------------------------------------------------------------------------------|:---------------------------------------------------------------------------------------------------------------------------------------------------------|:-------------------------------------------------------------------------------------------------------------------------------------|:------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Option 1: Dual-Target WebGPU + WGSL as Unified Portable GPU Layer *(Selected)*** | Standard W3C WebGPU compute pipelines + WGSL shaders; JS `navigator.gpu` on Wasm, standard `webgpu.h` C ABI (`wgpu-native` / Dawn) via JDK 25 FFM on JVM | All modern browsers (Chrome, Edge, Firefox, Safari), Node.js (via `options.gpu`), and Linux/macOS/Windows JVMs (Vulkan, Metal, DX12) | **One shader language (`WGSL`) serves both Wasm and JVM** with zero vendor lock-in, zero C++ compiler required at user runtime, native storage buffers + `var<workgroup>` shared memory + bit-level `u32` GGML unpacking, and a clean `TensorBackend` SPI seam for optional CUDA/Metal/PJRT plugins later. ***Selected (`BIP092-D1`, `BIP092-D2`).*** |
| **Option 2: WebGL 2 GPGPU (Fragment Shaders)**                                     | Draw full-screen quads into floating-point textures                                                                                                      | Legacy browsers                                                                                                                      | No compute shaders, no storage buffers, no workgroup shared memory, no integer atomics, painful quantized bit-packing, and high driver overhead. *Rejected.*                                                                                                                                                                                          |
| **Option 3: WebNN / ONNX Runtime / OpenXLA-PJRT Only**                             | High-level fixed ML operator graphs                                                                                                                      | Chromium (WebNN) or native C++ PJRT runtimes                                                                                         | Cannot express custom GGML quantized GEMV/GEMM (`Q4_0`, `Q4_K`, `Q5_K`, `Q6_K`, `MXFP4`) or sparse-MoE `matmulIndexed` (`BIP090`) natively, nor arbitrary Babble `TensorFusedKernel` DAGs. Valuable as a future *additional* `TensorBackend.compileRegion` provider (`BIP033` §9.2), not as the sole GPU backend. *Deferred to optional SPI.*         |
| **Option 4: Per-Vendor Native Backends First (CUDA + Metal + Vulkan)**             | Separate PTX/CUDA, MSL, and SPIR-V codegens                                                                                                              | Native JVM only (zero browser Wasm story)                                                                                            | 3–4× shader maintenance cost and solves nothing for WebAssembly. `TensorBackend` SPI remains open for an optional vendor plugin if peak CUDA Tensor Core throughput is ever needed beyond `wgpu`/Dawn. *Rejected as baseline.*                                                                                                                        |

---

## 3. Settled Design Decisions (`BIP092-D1`–`BIP092-D13`)

### 3.1 `BIP092-D1`: Strictly Opt-In Dual-Target Activation & Zero-Overhead Default

GPU offload is never silently forced onto programs or tests that do not ask for it:

1. **WebAssembly AOT (`babblec`):** Add `--gpu=<none|auto|webgpu>` (default `none`) on `-target wasm-js`:
   - `--gpu=none` *(default)*: emits **zero** `babble_gpu` imports, zero `$GpuTensorStorage` struct types, zero passive WGSL data segments, and zero runtime GPU dispatch checks. Existing `.wasm` binaries and `.wat` goldens stay byte-identical (~4.5 KB minimal module size per `BIP073-I5` and `BIP089-D1`).
   - `--gpu=auto`: emits the `babble_gpu` bridge and passive WGSL segments; at instantiation time, if a WebGPU adapter and sync readback bridge are available, tensor ops execute on GPU above work thresholds, otherwise `gpu_available()` returns `0` and execution falls back transparently to `BIP089` `v128` SIMD CPU kernels.
   - `--gpu=webgpu`: same generated module as `--gpu=auto`, except `instantiateBabble()` throws a clear startup diagnostic if no WebGPU adapter is available (fail-fast for GPU benchmarks and apps that require GPU).
   - `-target wasm-bare` rejects `--gpu=webgpu` at compile time (`wasm-bare` preserves zero host imports; future `wasi:webgpu` will be a dedicated target once the WasmGC Component Model ABI stabilizes per `CompilationTarget.java`).
2. **JVM (`TensorBackend` SPI):** Ship an optional sibling Maven module `babble-gpu-wgpu` registering a `ServiceLoader` provider (`WgpuTensorBackend`), controlled by `-Dbabble.tensor.backend=auto|gpu|cpu` (default `cpu` when `babble-gpu-wgpu` is absent from the classpath; `auto` when present, degrading cleanly to `LlmTensorBackend` / `JvmCpuTensorBackend` if no GPU adapter or native `webgpu.h` library is found) and `-Dbabble.gpu.preference=high-performance|low-power`. `babble-runtime` remains strictly `java.base`-only.

### 3.2 `BIP092-D2`: Unified Portable WGSL Kernel & AOT Shader Generator (`org.babblelang.gpu.wgsl`)

Both WebAssembly (`babble-backend-wasm`) and JVM (`babble-gpu-wgpu`) share one pure-Java, zero-dependency WGSL code generator package (`org.babblelang.gpu.wgsl`), avoiding duplicated shader maintenance:

1. **Parameterized core WGSL compute shader library:**
   - **Dense contractions:** 2-D `var<workgroup>` shared-memory tiled `matmul`, `matmulNT` (`A @ B^T`), `matmulTN` (`A^T @ B`), `matmulBias`, `matmulScale`, `matmulMulti` (batched `grid.z` sibling projections), and `matmulIndexed` (rank-3 `W: (E, M, K)` indexed expert dispatch in a single compute pass).
   - **Fused normalization & softmax (`BIP085`):** single-pass workgroup-reduced `rmsNorm`, `layerNorm`, `addRmsNorm` (single and dual-output `h = x + r`, `y = norm(h)`), `addLayerNorm` (single and dual-output), `softmax`, and `logSoftmax` (two-pass max + exp-sum inside shared memory for rows fitting workgroup reduction, tiled fallback for ultra-wide axes).
   - **Elementwise, reductions & structural ops:** unary/binary/broadcast elementwise ops, `clamp`, `cast` (`f32`/`f16`/`bf16`/`i32`/`u32`), `where`, `gather`, `sliceUpdate`, `concat`, `stack`, on-device `gpu_contiguous`, and axis reductions (`SUM`, `MEAN`, `MAX`, `MIN`, `PROD`, `ARGMAX`) + `topk`.
   - **GGML quantized & low-precision kernels (`babble-llm`):** `Q4_0`, `Q8_0`, `Q4_K`, `Q5_K`, `Q6_K`, `MXFP4`, `MMAP_F16`, and `MMAP_BF16` GEMV (decode, `N = 1..4`) and tiled GEMM (prefill, `N >= 8`), plus quantized `matmulMulti` and `matmulIndexed`.
   - **Dedicated attention & subgroup kernels (`BIP092-Q7` → `BIP092-D13`):** Fused FlashAttention / paged-GQA WGSL compute kernel and optional `enable subgroups;` (`subgroupAdd` / `subgroupMax`) fast paths.
2. **AOT `WgslFusedKernelGen` (mirroring `BIP090-D3` `JvmFusedTensorKernelGen`):**
   - Consumes every `HirExpr.TensorFusedKernel` (`dtypeName == "float"`, `List<FusedTensorStep>` including unary, binary, ternary `CLAMP`, and shared multi-use `def` DAG registers from `TensorOptPass.fuseMultiUseDefs`) and emits a deduplicated `@compute @workgroup_size(256)` WGSL shader at compile time.
   - Example: `NemoChonk`'s clamped squared-ReLU (`def c = (x / 16.0f).tanh() * 16.0f; def r = c.clamp(0.0f, 16.0f); r * r`) lowers directly to one register-resident WGSL shader with zero intermediate VRAM traffic and optional in-place overwrite when `reuseFirstUnique == true`.
3. **Optional adapter capability specialization (`BIP092-Q5` → `BIP092-D8`):** Probe `shader-f16` and `subgroups` at device initialization; templates select native `f16` / subgroup variants when supported and fall back cleanly to core WebGPU 1.0 WGSL otherwise.

### 3.3 `BIP092-D3`: Lazy Device-Resident Tensor Storage & Deferred Host Materialization

Uploading operands and reading back results per op destroys GPU performance (PCIe / `mapAsync` latency dominates compute). `BIP092` keeps intermediate tensors **resident in VRAM** across chains of tensor operations:

1. **On WebAssembly (`WasmTypeSystem` `$Tensor`):**
   - `$Tensor` (`WasmTypeSystem.java`) already stores its backing payload in field `data: (ref any)`.
   - When `--gpu` is enabled, emit an additional WasmGC struct subtype:

     ```wat
     (type $GpuTensorStorage (sub (struct
       (field $bufId i32)                  ;; opaque host GPUBuffer handle (> 0)
       (field $byteOffset i32)             ;; byte offset into GPUBuffer (for zero-copy views/slices)
       (field $byteLen i32)                ;; logical payload length in bytes
       (field $format i32)                 ;; FMT_F32, FMT_F16, FMT_BF16, FMT_I32, FMT_Q4_0, ...
       (field $hostCache (mut (ref null any))) ;; lazily materialized WasmGC array on first host read
     )))
     ```
   - **Zero-copy views & on-device `contiguous`:** `transpose`, `permute`, `slice`, `index`, `broadcast`, `unsqueeze`, `squeeze`, `unfold`, and contiguous `reshape`/`flatten` construct a new `$Tensor` sharing the exact same `$GpuTensorStorage` reference with updated `shape`/`strides`/`offset` and `isView = 1` — zero GPU launches and zero copies. Whenever a downstream GPU kernel requires contiguous input (and `BIP085` view-op commutation or `matmulNT`/`matmulTN` did not already absorb the view), a compact on-device strided-copy WGSL kernel (`gpu_contiguous`) compacts the view directly in VRAM with zero CPU round-trip.
   - **Lazy readback:** Host readouts (`OP_GET`, `OP_ITEM`, `OP_TO_ARRAY`, `OP_TO_LIST`, `OP_COPY_TO`, `equals`/`hashCode`/formatting, or fallback to a CPU-only op) check `$hostCache`; on first read, they call `babble_gpu.readback` once, materialize into the canonical WasmGC primitive array (`$F32Arr`, `$I32Arr`, etc.), cache it in `$hostCache`, and serve all subsequent host reads locally with zero further GPU traffic.
2. **On JVM (`TensorStorage`):**
   - Leverages `TensorStorage.backendHandle` (`TensorStorage.java`) to store a `GpuBufferHandle` alongside lazy host materialization (`volatile Object materializedArray`).
   - Read-only `FfmMappedRegion` GGUF tensors remain `StorageFormat.Q4_0`/`Q4_K`/`MXFP4`/etc. on CPU and attach a lazily uploaded, cache-keyed `GpuBufferHandle` `(regionId, mappedByteOffset, mappedByteLength)` inside `WgpuTensorBackend`'s weight cache so static model weights upload at most once per residency epoch.

### 3.4 `BIP092-D4`: Zero-Copy `$mem_local` Linear-Memory DMA Bridge on WebAssembly

WebGPU's `queue.writeBuffer` and `GPUBuffer.getMappedRange()` operate strictly on `ArrayBufferView`s (`Uint8Array` / `Float32Array`), never on WasmGC `(array ...)`:

- `BIP092` reuses **`BIP089-D4`'s `$mem_local` linear memory (`_babble_mem`)** and `_babble_io_alloc` / `_babble_io_free` slab directly:
  - **Upload (`Wasm -> GPU`):**
    - If a tensor's host data is already in `$mem_local` (via `BIP089` linear specialization or `LinearMemoryBuffer`), pass `(ptr, byteLen)` straight to `babble_gpu.upload` — **zero extra Wasm-side copy** (`queue.writeBuffer(gpuBuf, 0, mem.buffer, ptr, byteLen)`).
    - If it resides in a WasmGC `$F32Arr`/`$I16Arr`/`$I8Arr`/`$I32Arr`, copy once into a scratch/slab buffer in `$mem_local` using `WasmLinearMemoryGen`'s bulk copy helpers (`fnF32CopyToMem`, `fnBytesCopyToMem`, plus `i16`/`i32` equivalents) and upload in one `queue.writeBuffer` call.
  - **Readback (`GPU -> Wasm`):**
    - Copy device buffer to a pooled `MAP_READ | COPY_DST` staging `GPUBuffer`, map it, blit `new Uint8Array(mem.buffer, ptr, byteLen).set(new Uint8Array(staging.getMappedRange()))`, unmap immediately, and bulk-copy into the target WasmGC array (`fnF32CopyFromMem`, etc.).
  - **Buffer-detachment invariant (`BIP089-D7`):** `WasmJsGlueGen` always reads `exports._babble_mem.buffer` *after* `_babble_io_alloc` returns (never across a call that might execute `memory.grow`).

### 3.5 `BIP092-D5`: Synchronous Babble Semantics Over Asynchronous WebGPU Readback

Babble has no `async`/`await` function coloring, and `BIP033` tensor operations are ordinary synchronous expressions. WebGPU's API has a decisive property that makes synchronous integration clean:

- **Everything on the hot dispatch path is synchronous:** `createBuffer`, `queue.writeBuffer`, `createCommandEncoder`, `beginComputePass`, `dispatchWorkgroups`, `copyBufferToBuffer`, and `queue.submit` all return synchronously.
- **Only two operations are asynchronous:**
  1. `navigator.gpu.requestAdapter()` / `adapter.requestDevice()` — executed once during `instantiateBabble()`, which is **already `async`** in `WasmJsGlueGen.java`.
  2. `stagingBuffer.mapAsync(GPUMapMode.READ)` — executed **only on lazy host materialization** (`babble_gpu.readback`).

`BIP092` bridges `babble_gpu.readback` with a two-tier strategy on `-target wasm-js`:

1. **Primary — WebAssembly JSPI (`WebAssembly.Suspending` / `WebAssembly.promising`):**
   - Shipping in V8 / Node.js 24+ and modern browsers.
   - `WasmJsGlueGen` wraps **only** `babble_gpu.readback` in `new WebAssembly.Suspending(async (bufId, srcOff, ptr, len) => ...)` and wraps `_babble_run` / exported entrypoints in `WebAssembly.promising(...)` (`runBabble` and `runWasmBytes` are already `async`).
   - Works on the browser main thread **and** in Node.js with **zero COOP/COEP headers** and **zero language-level `async` coloring**.
2. **Fallback — Worker + `SharedArrayBuffer` + `Atomics.wait`:**
   - When running inside a Worker on a cross-origin isolated page without JSPI, delegates `mapAsync` to a peer worker/main thread and blocks via `Atomics.wait` (same pattern as `BIP072-D6`).
3. **JVM (`babble-gpu-wgpu`):** `wgpuDevicePoll(device, true)` blocks the calling JVM thread natively on `wgpuBufferMapAsync` completion — zero JSPI or extra worker needed.

### 3.6 `BIP092-D6`: Deterministic VRAM Lifecycle, `const unique` Buffer Donation & Hybrid Oversized-Model Policy (`BIP092-Q6`)

WebGPU's sandboxed `GPUBuffer` model cannot directly read host POSIX `mmap` pages: every weight byte a WGSL compute shader touches must be copied into a `GPUBuffer` within the adapter's finite VRAM and `maxBufferSize` limits. While `FfmMappedRegion` (`mmap`) keeps startup instant (`< 1 s`), keeps JVM heap tiny (`-Xmx4g`), and streams weights directly into `wgpuQueueWriteBuffer` with zero intermediate `byte[]` copies, oversized models (e.g., 49.7 GiB `NemoChonk-Nano-95B` on a 12–24 GiB GPU) still require explicit VRAM governance so they do not OOM or thrash PCIe on every token.

`BIP092` combines four deterministic mechanisms:

1. **Power-of-two / sub-bucketed `GPUBuffer` pool:** Returned storage buffers stay in size-bucketed free lists (`STORAGE | COPY_SRC | COPY_DST`) for O(1) reuse across compute passes, avoiding driver allocation stalls. When pooled free bytes exceed a configurable watermark (default 256 MiB or 25% of VRAM budget), LRU buckets call `buffer.destroy()`.
2. **Compile-time `const unique` buffer donation (`BIP053` + `FbipReusePass` Pattern C):**
   - Every `HirExpr.TensorOp` and `HirExpr.TensorFusedKernel` already carries `reuseFirstUnique: boolean`.
   - When `reuseFirstUnique == true` and operand 0 is a non-view contiguous `$GpuTensorStorage`:
     - **In-place-safe ops** (unary, binary with matching shape, `clamp`, `TensorFusedKernel`, `sliceUpdate`, `addRmsNorm` residual output): bind operand 0's `GPUBuffer` directly as `@group(0) @binding(...) read_write` output — **zero VRAM allocation**.
     - **Consuming unique ops & liveness-guided dead-tensor donation (`JvmDeadTensorDonator` / `JvmDeadTensorOrigin`):** schedule operand 0's `bufId` for immediate pool return once the current submitted command buffer completes (`onSubmittedWorkDone` / epoch fence), and on the JVM backend emit `TensorRuntimeBridge.donateDeadTensor(slot)` directly after the last bytecode read of any non-escaping, fresh-storage-proven local `tensor` (including `const shared` temporaries, `OP_MATMUL_MULTI` sibling projections via reference-counted `requiredDonations`, and loop-reassigned `var` accumulators while guarding view aliases, `const borrowed` vs. view-returning cross-module calls, and `try`/`catch`/`finally` unwind edges), keeping peak activation VRAM bounded to ~1 layer with zero GC pressure.
3. **Host GC backstop (`FinalizationRegistry` / `java.lang.ref.Cleaner`):** Attached strictly as a safety net for long-lived `const shared` GPU tensors (never relied upon for hot loop intermediates).
4. **Hybrid oversized-model VRAM policy (settling `BIP092-Q6`):**
   - **Explicit layer-prefix pinning (`--gpu-layers N` in `babble-llm` / `std/gpu.setVramBudgetBytes`):** Pins the first `N` layers' weights hot in VRAM (zero per-token PCIe uploads), while unpinned overflow layers execute directly on `BIP090` AVX-512 / ARM64 CPU from the exact same zero-copy `FfmMappedRegion` `mmap`.
   - **Automatic LRU weight cache eviction:** General tensor programs (and dynamic weights outside explicit layer pins) use a bounded VRAM weight cache with LRU eviction so workloads never crash with silent VRAM exhaustion.

### 3.7 `BIP092-D7`: Cost-Threshold Dispatch, Command Batching & Eager Validation

1. **Dtype routing:**
   - **GPU-native:** `float` (`f32`), `int` (`i32`), `float16` (`f16` natively when `shader-f16` is present, unpacked `f32` fallback otherwise), `bfloat16` (2-instruction bitwise unpack `bitcast<f32>(u32(bf16) << 16u)` in core WGSL), and all GGML quantized weight formats (`Q4_0`, `Q8_0`, `Q4_K`, `Q5_K`, `Q6_K`, `MXFP4`).
   - **CPU fallback:** `double` (`f64`, unsupported in WebGPU core), `long` (`i64`, unsupported in WebGPU core), and non-quantized `byte`/`short`/`bool` dense ops (unless packed inside `where`/`gather` masks).
2. **Residency-aware cost thresholds:**
   - If operands are **CPU-resident**, dispatch to GPU only when work exceeds break-even cutoffs (initial heuristic: `>= 16,384` elements for elementwise/norm/softmax, `>= 65,536` FLOPs for `matmul`/`matmulIndexed`). Tiny scalars/vectors (`[4]`, `3×3` matrices) stay on CPU with zero transfer overhead.
   - If **at least one operand is already GPU-resident**, keep subsequent GPU-compatible ops (including small 1-D residual adds, RMSNorms, RoPE, softmax, and KV `sliceUpdate`s) **on GPU** to preserve device residency and avoid breaking the command batch.
3. **Command-buffer batching:** Record consecutive dispatches into a single active `GPUCommandEncoder`. Flush via `queue.submit([encoder.finish()])` on (a) lazy host readback, (b) pending-pass watermark (default 64 passes, enabling CPU/GPU pipelining), or (c) VRAM pool pressure.
4. **Eager shape & bounds validation (`BIP033-D12`, `BIP090-D2`):** Validate all tensor shapes, axes, broadcasts, and slice bounds synchronously on CPU metadata *before* recording any GPU dispatch so `TensorShapeException` messages match CPU parity identically. For `matmulIndexed(ids, x)` and `gather(table, axis, indices)`, validate small CPU-resident `ids` up front (e.g., MoE `P <= 64` expert IDs), and for GPU-resident index tensors write a 4-byte atomic out-of-bounds latch checked on readback/flush.

### 3.8 `BIP092-D8`: Numerical Precision Policy vs. `BIP067` / `BIP085-D1` Bit-Exact CPU Parity (`BIP092-Q3`, `BIP092-Q5`)

Babble's eleven-engine CPU matrix (`BIP067`, `BIP085-D1`, `BIP089-D5`) enforces **strict bit-for-bit IEEE-754 parity**. Compute GPUs intentionally trade exact sequential rounding for massive parallelism (tree reductions across workgroup/subgroup lanes, hardware FMA, approximate `exp`/`tanh`/`inverseSqrt`, and vendor-dependent subnormal FTZ or NaN canonicalization).

`BIP092` settles `BIP092-Q3` (no `strict-gpu` mode) and `BIP092-Q5` (native `f16` when `shader-f16` exists) with a clean separation of contracts:

- **CPU engines remain 100% bit-exact:** Enabling `BIP092` never relaxes any rule in `BIP085`/`BIP087` or any CPU SIMD kernel in `BIP089`/`BIP090`.
- **Opt-in GPU precision contract:**
  - **Integer ops (`i32`):** **bit-exact** parity with CPU (`0` ULP).
  - **Floating-point ops (`f32` / `f16` / `bf16` / quantized):** **bounded numerical parity** (`<= 4 ULP` / `rtol <= 1e-5`, `atol <= 1e-6` for dense `f32` ops; native `f16` arithmetic when the adapter exposes `shader-f16` for 2× bandwidth/ALU throughput with `f16` tolerances, falling back to `f32` unpack otherwise; `rtol <= 1e-3` for `Q4_0`/`Q4_K`/`MXFP4` quantized GEMV; cosine similarity `>= 0.9999` on `babble-llm` logits).
  - **`literally (...)` barrier (`BIP048`):** Expressions wrapped in `literally (...)` bypass GPU offloading and execute on the exact CPU path whenever a user requires strict sequential IEEE-754 semantics for a specific subexpression.

### 3.9 `BIP092-D9`: Zero-Repack GGML Quantized & MoE Shaders for `babble-llm`

To preserve `babble-llm`'s sub-second zero-copy GGUF startup (`0.35 s` on 49.7 GiB `NemoChonk`, `0.22 s` on 4.92 GiB `DeepSeek-R1-8B`) on GPUs:

1. **Raw GGML byte streams in `array<u32>` storage buffers:** Upload GGML blocks (`Q4_0` 18 B, `Q8_0` 34 B, `Q4_K` 144 B, `Q5_K` 176 B, `Q6_K` 210 B, `MXFP4` 17 B) **verbatim without CPU repacking**. WGSL unpacks arbitrary byte offsets via tiny inline helpers (`read_u8`, `read_u16`, `unpack2x16float` / `bf16_to_f32`) over `array<u32>`.
2. **256-byte `minStorageBufferOffsetAlignment` handling:** GGUF tensor offsets are 32-byte aligned, whereas WebGPU requires 256-byte storage binding offsets (`limits.minStorageBufferOffsetAlignment`). `BIP092` aligns each sub-buffer binding down to a 256-byte boundary and passes `baseByteOffsetRem` (`0..255`) in the dispatch uniform struct.
3. **Decode GEMV vs. Prefill Tiled GEMM specialization:**
   - **Decode (`N <= 4`):** Assign 1 workgroup (or 1 subgroup of 32/64 threads) per `R` output rows (e.g., `R = 4` rows/workgroup to amortize input-vector `x` reads across rows), cooperatively accumulating along `K` with `subgroupAdd` (or `var<workgroup>` tree reduction).
   - **Prefill (`N >= 8`):** 2-D `var<workgroup>` shared-memory tiled GEMM (`BM × BN × BK`, e.g., `64 × 64 × 32`) dequantizing weight tiles cooperatively into shared memory once and reusing them across `BN` columns of `X`.
4. **Single-pass GPU `matmulMulti` (`BIP075-D10`) & `matmulIndexed` (`BIP090-I3`):**
   - `W.matmulIndexed(ids, x)` dispatches `(ceil(M / BM), ceil(B / BN), P)` workgroups in a single compute pass, indexing expert `eid = ids[p]` directly in VRAM — eliminating all per-expert host barriers for sparse MoE (`NemoChonk`'s 512 MXFP4 experts, top-10 active).
5. **Device-resident KV cache:** `kvcache.ba` stores K/V layers as `const unique tensor`; `sliceUpdate` with `reuseFirstUnique == true` writes new K/V tokens directly into the resident `GPUBuffer` in VRAM. During decode, an entire Transformer forward pass executes on GPU and reads back **only** the final logits (or 4-byte `argmax` token ID).

### 3.10 `BIP092-D10`: Transparent Tensor Surface + Minimal Portable `std/gpu` Module (`BIP092-Q1`)

Tensor code stays 100% portable and device-agnostic (zero device-tagged tensor types or surface syntax changes). Alongside transparent dispatch, `BIP092` adds a compact 6-function Layer-2 portable `std/gpu` module (overlays `std/gpu.jvm.ba`, `std/gpu.wasm-js.ba`, `std/gpu.wasm-bare.ba`, amending [BIP051](bip051_standard-library.md)) for observability, synchronization, and VRAM budgeting:

```babble
# Portable std/gpu surface (BIP092-D10)
export def isAvailable = fn () io: bool -> ...
export def deviceName = fn () io: string -> ...
export def maxBufferSize = fn () io: long -> ...
export def vramUsedBytes = fn () io: long -> ...
export def sync = fn () io: void -> ...
export def setVramBudgetBytes = fn (bytes: long) io: void -> ...
```

On `-target wasm-bare` (or any CPU-only runtime), `isAvailable()` returns `false`, `deviceName()` returns `""`, `maxBufferSize()` and `vramUsedBytes()` return `0L`, and `sync()` / `setVramBudgetBytes(...)` are no-ops.

### 3.11 `BIP092-D11`: Self-Contained `.wasm` Passive WGSL Data Segments & Lazy Pipeline Compilation (`BIP092-Q2`)

On `-target wasm-js --gpu=webgpu|auto`, all module WGSL shaders (both referenced core kernels and AOT `WgslFusedKernelGen` shaders) are embedded as **`.wasm` passive data segments** (Section 11 Data + Section 12 DataCount), leaving `app.mjs` completely free of shader source strings and keeping `.wasm` binaries 100% self-contained for non-JS hosts:

- A compact `$g_shader_ready` bitset/byte-array in `$mem_local` tracks which `kernelId`s have been registered with the host.
- On the **first** dispatch of `kernelId`: Wasm copies the passive segment into `$mem_local` via `memory.init $seg_k $mem_local`, invokes `babble_gpu.register_wgsl(kernelId, ptr, byteLen)` (which compiles and caches the `GPUShaderModule` + `GPUComputePipeline` lazily on the host), and immediately reclaims the passive segment via `data.drop $seg_k`.
- Unused kernels never compile and never touch linear memory; `WasmModulePruner` strips unreferenced passive WGSL segments at link time.

### 3.12 `BIP092-D12`: Host WebGPU Discovery, JVM `webgpu.h` FFM Packaging & Headless CI Verification (`BIP092-Q3`, `BIP092-Q4`, `BIP092-Q8`)

1. **JS host discovery (`WasmJsGlueGen`, settling `BIP092-Q8`):** `instantiateBabble(bytes, options)` resolves `const gpu = options.gpu ?? globalThis.navigator?.gpu ?? null`, so browsers work out of the box and Node.js users can optionally inject Dawn (`webgpu` package) via `options.gpu` with **zero mandatory npm dependencies** in Babble's repository.
2. **JVM native `webgpu.h` packaging (settling `BIP092-Q4`):** `babble-gpu-wgpu` binds strictly to the standard `webgpu.h` C ABI via JDK 25 `java.lang.foreign`, resolving `libwgpu_native` or `libwebgpu_dawn` dynamically via `BABBLE_WGPU_LIB` / `java.library.path` — paired with a local fetch/build script (`babble-gpu-wgpu/src/main/native/fetch_wgpu.sh`, matching `babble-llm`'s zero-binary-bloat pattern instead of bundling 30–80 MB platform JARs).
3. **CI verification without GPU runners (settling `BIP092-Q3`):** Every PR verifies `BIP092` through three deterministic layers:
   - **Static WGSL validation:** Unit tests validate 100% of generated WGSL shaders (`WgslFusedKernelGen` + core/quantized templates) via `naga` / Dawn WGSL validation.
   - **Wasm WebGPU runtime smoke via headless Chrome/Chromium + SwiftShader:** Reuses Babble's existing zero-dependency CDP harness (`src/tools/smoke_browser_pages.mjs`) launched with `--headless=new --use-angle=vulkan --use-vulkan=swiftshader --enable-unsafe-webgpu --disable-vulkan-surface`, exercising the exact real browser `navigator.gpu` + V8 WasmGC + JSPI stack with zero extra JS runtimes or npm packages.
   - **JVM FFM `babble-gpu-wgpu` smoke via `libwgpu_native` + Mesa Lavapipe:** Software Vulkan ICD (`mesa-vulkan-drivers` / `lvp_icd`) in `Containerfile.ci` executes real `WgpuTensorBackend` compute tests on CPU-only CI runners.

### 3.13 `BIP092-D13`: Phase 6 Focus, Cross-BIP Decoupling & Explicit Non-Goals (`BIP092-Q7`)

- **Phase 6 focus (settling `BIP092-Q7`):** `BIP092-I6` delivers a dedicated fused **FlashAttention / paged-GQA WGSL kernel** and `enable subgroups;` fast paths targeting `babble-llm`'s long-context memory-bandwidth bottleneck, while keeping `TensorBackend.compileRegion()` cleanly open for a separate future mega-kernel / XLA-PJRT BIP.
- **Decoupled from `BIP091`:** Whether tensor ops live as `HirExpr.TensorOp` or `HirExpr.Intrinsic(TensorIntrinsic)` after `BIP091-I4`, `BIP092` hooks cleanly into `WasmTensorEmitter`, `TensorRuntimeBridge`, `TensorBackend`, and `HirExpr.TensorFusedKernel`.
- **Orthogonal to `BIP072` (Wasm Worker Pools):** WebGPU achieves massive parallelism from a single JS thread with zero COOP/COEP headers. When a module enables both `BIP072` and `BIP092`, GPU device ownership stays on the coordinator thread (worker threads run CPU code without sharing `GPUBuffer` handles).
- **Explicit non-goals:**
  1. No graphics/rendering API (vertex/fragment pipelines, canvas swapchains, UI textures) — `BIP092` is strictly **compute GPU as a tensor backend**.
  2. No general-purpose Babble `std/parallel` loop → WGSL compiler (e.g., GPU raytracer) in `BIP092`; that belongs in a separate follow-on BIP reusing `BIP092`'s WebGPU runtime and JSPI bridge.
  3. No automatic differentiation / training graph engine in `BIP092` (though all tensor ops accelerate forward and manual backward passes alike).
  4. No WebGL 2 fallback and no custom garbage collector inside VRAM.

---

## 4. Detailed Architecture & Wire Protocol

### 4.1 Thin Host Import ABI on WebAssembly (`babble_gpu` Namespace)

Keeping the Wasm↔Host GPU ABI to **9 minimal functions** makes it easy to implement in `WasmJsGlueGen`, easy to prune in `WasmModulePruner` when `--gpu=none`, and clean to remap onto a future `wasi:webgpu` host:

```wat
;; Imported ONLY when compiled with --gpu=webgpu or --gpu=auto (BIP092-D1)
(import "babble_gpu" "available"      (func $gpu_available (result i32)))
(import "babble_gpu" "register_wgsl"  (func $gpu_register_wgsl (param $kernelId i32) (param $memPtr i32) (param $byteLen i32)))
(import "babble_gpu" "alloc"          (func $gpu_alloc (param $byteLen i32) (param $usage i32) (result i32)))
(import "babble_gpu" "upload"         (func $gpu_upload (param $bufId i32) (param $dstOff i32) (param $memPtr i32) (param $byteLen i32)))
(import "babble_gpu" "readback"       (func $gpu_readback (param $bufId i32) (param $srcOff i32) (param $memPtr i32) (param $byteLen i32))) ;; JSPI Suspending
(import "babble_gpu" "release"        (func $gpu_release (param $bufId i32)))
(import "babble_gpu" "dispatch"       (func $gpu_dispatch (param $kernelId i32) (param $uniPtr i32) (param $uniLen i32) (param $bufIdsPtr i32) (param $bufCount i32) (param $wgX i32) (param $wgY i32) (param $wgZ i32)))
(import "babble_gpu" "copy_buf"       (func $gpu_copy_buf (param $srcId i32) (param $srcOff i32) (param $dstId i32) (param $dstOff i32) (param $byteLen i32)))
(import "babble_gpu" "flush"          (func $gpu_flush))
```

- **`$kernelId` & `register_wgsl` (`BIP092-D11`):** On first dispatch of `kernelId`, Wasm copies the corresponding `.wasm` passive data segment into `$mem_local` (`memory.init`), calls `$gpu_register_wgsl(kernelId, ptr, len)` so the host compiles/caches the `GPUComputePipeline`, and drops the segment (`data.drop`).
- **`$uniPtr` / `$bufIdsPtr`:** Tiny scratch structs written onto `$mem_local`'s bump stack (`$g_sp` from `BIP089`), immediately consumed synchronously inside `gpu_dispatch` before `$g_sp` is restored — zero JS array allocations per dispatch.
- **Readback (`$gpu_readback`):** The **only** `WebAssembly.Suspending` import in the entire module.

```mermaid
sequenceDiagram
    participant W as Wasm ($Tensor)
    participant M as $mem_local (BIP089)
    participant G as WasmJsGlueGen (WebGPU)
    participant D as GPUDevice / Queue

    Note over W,D: Instantiation (async instantiateBabble)
    G->>D: await (options.gpu ?? navigator.gpu).requestAdapter() / requestDevice()

    Note over W,D: First-Use Lazy Shader Registration (once per kernelId)
    W->>M: memory.init $wgsl_matmul -> scratch ptr
    W->>G: gpu_register_wgsl(MATMUL_F32, ptr, len) + data.drop $wgsl_matmul
    G->>D: createShaderModule + createComputePipeline (cached)

    Note over W,D: Synchronous Hot Path (zero awaits, zero readbacks)
    W->>M: copy input float[] -> scratch ptr (or 0-copy linear)
    W->>G: gpu_upload(bufA, 0, ptr, bytes)
    G->>D: queue.writeBuffer(bufA, 0, mem.buffer, ptr, bytes)
    W->>G: gpu_dispatch(MATMUL_F32, uniPtr, ..., [bufA, bufB, bufC], gx, gy, 1)
    G->>D: pass.dispatchWorkgroups(gx, gy, 1) (recorded in open encoder)
    W->>G: gpu_dispatch(ADD_RMS_NORM, uniPtr, ..., [bufC, bufR, bufW, bufOut], ...)
    G->>D: pass.dispatchWorkgroups(...) (bufC stays in VRAM!)
    W->>G: gpu_release(bufC) [const unique FBIP donation -> pool]

    Note over W,D: Lazy Materialization (only on host readout)
    W->>G: gpu_readback(bufOut, 0, dstPtr, bytes) [JSPI Suspending]
    G->>D: copyBufferToBuffer(bufOut -> staging) + queue.submit()
    G->>D: await staging.mapAsync(READ)
    G->>M: Uint8Array(mem.buffer, dstPtr).set(staging.getMappedRange())
    G-->>W: resume Wasm stack (zero async coloring in Babble!)
```

### 4.2 AOT `WgslFusedKernelGen` Lowering Example

Given `HirExpr.TensorFusedKernel` emitted by `TensorOptPass` (`BIP090-I2`), e.g. `NemoChonk`'s clamped squared-ReLU:

```babble
# Babble source (babble-llm/src/main/babble/llm/nemochonk.ba)
def c = (x / 16.0f).tanh() * 16.0f
def r = c.clamp(0.0f, 16.0f)
r * r
```

`WgslFusedKernelGen` emits one specialized WGSL shader (mirroring `JvmFusedTensorKernelGen`'s `$fusedLoop$N`), reusing the input storage buffer in place when `reuseFirstUnique == true`:

```wgsl
struct Params {
    len: u32,
    s0: f32,
    s1: f32,
    s2: f32,
}

@group(0) @binding(0) var<uniform> params: Params;
@group(0) @binding(1) var<storage, read_write> buf0: array<f32>; // in-place FBIP when reuseFirstUnique

@compute @workgroup_size(256)
fn main(@builtin(global_invocation_id) gid: vec3<u32>) {
    let i = gid.x;
    if (i >= params.len) {
        return;
    }
    let v0 = buf0[i];
    let t0 = tanh(v0 / params.s0) * params.s0;
    let t1 = clamp(t0, params.s1, params.s2);
    buf0[i] = t1 * t1;
}
```

Every `FusedTensorStep` supported by `JvmFusedTensorKernelGen` (`ADD`, `SUB`, `MUL`, `DIV`, `MAX`, `MIN`, `POW`, `NEG`, `ABS`, `EXP`, `LOG`, `SQRT`, `RSQRT`, `SIN`, `COS`, `TANH`, `SIGMOID`, `SILU`, `GELU`, and ternary `CLAMP`) translates directly 1-to-1 to WGSL per `BIP092-D8`.

### 4.3 Optional JVM `babble-gpu-wgpu` Module (`TensorBackend` SPI)

On the JVM, `babble-gpu-wgpu` is a standalone optional module (never imported by `babble-core` or `babble-runtime`) providing:

- `WgpuTensorBackend implements TensorBackend` (registered via `META-INF/services/org.babblelang.runtime.tensor.TensorBackend`).
- Thin JDK 25 `java.lang.foreign` (`Linker.nativeLinker()`) bindings to the standard C `webgpu.h` ABI (`wgpuCreateInstance`, `wgpuInstanceRequestAdapter`, `wgpuAdapterRequestDevice`, `wgpuDeviceCreateBuffer`, `wgpuQueueWriteBuffer`, `wgpuDeviceCreateShaderModule`, `wgpuDeviceCreateComputePipeline`, `wgpuCommandEncoderBeginComputePass`, `wgpuQueueSubmit`, `wgpuBufferMapAsync`, `wgpuDevicePoll`), loaded dynamically from `BABBLE_WGPU_LIB` / `java.library.path` (`BIP092-D12`).
- **Zero-copy `FfmMappedRegion` upload & dynamic-uniform bind-group cache:** Passes `FfmMappedRegion.nativeSegment().asSlice(byteOffset, byteLen)` directly to `wgpuQueueWriteBuffer` with zero intermediate `byte[]` copy, stages per-dispatch uniforms in a multi-slot host ring buffer uploaded once per encoder flush, and caches `WGPUBindGroup`s against dynamic-offset uniform binding 0 (`WgpuBindGroupCache`) so steady-state decode dispatches allocate zero native bind groups.
- **Subgroup decode & cooperative-matrix tensor-core prefill:** Uses 32-lane subgroup `Q4_K`/`Q6_K`/`Q8_0`/`MXFP4`/`f32` GEMVs (including fused `[wq, wk, wv]` and lazy dual-GLU `[wGate, wUp]` + SwiGLU/GeGLU), fused split-half RoPE + in-place KV-cache append + Split-K GQA FlashDecode (`WgpuFlashDecodeKernels`), two-stage device `argmax`, and — when `EXPERIMENTAL_COOPERATIVE_MATRIX` (`VK_KHR_cooperative_matrix`, optionally built via `build_wgpu_native_coop.sh`) is available — zero-bank-conflict `16×16` `f16` tensor-core prefill GEMMs (`64×128`, `128×256` with Split-K reduction, fused `64×256` SwiGLU/GeGLU, and multi-`Q4_K`) plus cooperative-matrix GQA FlashAttention (`WgpuCoopKernels`, `WgpuCoopWideKernels`, `WgpuCoopFlashKernels`).
- **Unified shader sharing:** Invokes the exact same `org.babblelang.gpu.wgsl` templates and `WgslFusedKernelGen` (generating WGSL once per unique `TensorFusedKernel` signature from `evalFusedFloat` or compile-time registry and caching the `WGPUComputePipeline`).
- **Fallback chain:** `WgpuTensorBackend` → `NativeQuantKernels` (if `babble-llm` native VNNI is present) → `JvmCpuTensorBackend`.

---

## 5. Settled Design Questions (`BIP092-Q1`–`BIP092-Q8`)

| Question        | Resolution                                                                                                                                                                                                                                                  | Settled By                |
|:----------------|:------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|:--------------------------|
| **`BIP092-Q1`** | Transparent tensor execution + minimal portable 6-function `std/gpu` module (`isAvailable`, `deviceName`, `maxBufferSize`, `vramUsedBytes`, `sync`, `setVramBudgetBytes`).                                                                                  | `BIP092-D10`              |
| **`BIP092-Q2`** | Self-contained `.wasm` passive data segments (`memory.init` → `register_wgsl` → `data.drop`) with lazy `GPUComputePipeline` creation on first dispatch.                                                                                                     | `BIP092-D11`              |
| **`BIP092-Q3`** | Standard GPU FP (no `strict-gpu` mode; `literally (...)` forces bit-exact CPU); CI verifies every PR via static WGSL validation, headless Chrome/SwiftShader (`smoke_browser_pages.mjs`), and `libwgpu_native` + Mesa Lavapipe.                             | `BIP092-D8`, `BIP092-D12` |
| **`BIP092-Q4`** | Standard `webgpu.h` C ABI via JDK 25 FFM (`BABBLE_WGPU_LIB` / `java.library.path`, supporting both `wgpu-native` and Dawn) + local fetch/build script like `babble-llm`.                                                                                    | `BIP092-D12`              |
| **`BIP092-Q5`** | Native `f16` compute on `tensor of (float16, ...)` when the adapter exposes `shader-f16`, falling back to `f32` unpack otherwise.                                                                                                                           | `BIP092-D8`               |
| **`BIP092-Q6`** | Hybrid oversized-model VRAM policy: explicit layer-prefix pinning (`--gpu-layers N` / `std/gpu.setVramBudgetBytes`) + automatic LRU weight cache eviction, with overflow layers executing on `BIP090` CPU over the same zero-copy `FfmMappedRegion` `mmap`. | `BIP092-D6`               |
| **`BIP092-Q7`** | Prioritize dedicated FlashAttention / paged-GQA WGSL kernel + `subgroups` fast paths in `BIP092-I6`; defer general multi-op `TensorBackend.compileRegion()` mega-kernels to a future BIP.                                                                   | `BIP092-D13`              |
| **`BIP092-Q8`** | `WasmJsGlueGen` resolves `options.gpu ?? globalThis.navigator?.gpu` with zero mandatory npm dependencies; CI runs real browser WebGPU tests via headless Chrome + SwiftShader (`smoke_browser_pages.mjs`).                                                  | `BIP092-D12`              |

---

## 6. Staged Implementation Phases (`BIP092-I1`–`BIP092-I6`)

| Phase           | Deliverables                                                                                                                                     | Key Modules / Files                                                                                                                                                                                                                       | Exit Criteria                                                                                                                                                                                                                                                                                                                                                                                                                                               |
|:----------------|:-------------------------------------------------------------------------------------------------------------------------------------------------|:------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|:------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`BIP092-I1`** | **Shared WGSL Library & AOT `WgslFusedKernelGen` (`BIP092-D2`)**                                                                                 | `org.babblelang.gpu.wgsl` (core templates + `WgslFusedKernelGen`), `WasmTensorEmitter` shader table hook                                                                                                                                  | Pure-Java WGSL generation for all `TensorFusedKernel` ops (incl. ternary `CLAMP` & multi-use DAGs) and core dense/norm/softmax shaders; 100% of generated WGSL shaders pass static validation (`naga` / Dawn WGSL parser) in unit tests.                                                                                                                                                                                                                    |
| **`BIP092-I2`** | **Wasm WebGPU Host Runtime, Passive WGSL Segments, `std/gpu` & JSPI Readback (`BIP092-D1`, `BIP092-D3`–`BIP092-D6`, `BIP092-D10`–`BIP092-D12`)** | `WasmAotCompiler`, `WasmTypeSystem` (`$GpuTensorStorage`), `WasmProgramLinker`, `WasmModulePruner`, `WasmJsGlueGen`, `std/gpu.{jvm,wasm-js,wasm-bare}.ba`, `babble-cli` (`--gpu=none\|auto\|webgpu`), `src/tools/smoke_browser_pages.mjs` | `--gpu=none` produces byte-identical `.wasm` binaries (0 GPU imports); `--gpu=auto` runs end-to-end passive WGSL registration (`memory.init`/`data.drop`), buffer upload, compute dispatch, `const unique` pool donation, JSPI `mapAsync` readback, `std/gpu` telemetry, and graceful CPU fallback when `navigator.gpu` is absent; headless Chrome + SwiftShader smoke green in CI.                                                                         |
| **`BIP092-I3`** | **Core Dense WGSL Compute Kernels on WebAssembly (`BIP092-D7`, `BIP092-D8`)**                                                                    | `WasmTensorOpsGen`, `WasmTensorFusedGen`, `WasmTensorNormGen`, `WasmTensorEmitter`, GPU conformance test suite                                                                                                                            | GPU-accelerated tiled `matmul`/`matmulNT`/`matmulTN`/`matmulBias`/`matmulScale`, `addRmsNorm`/`addLayerNorm` (single & pair), `softmax`/`logSoftmax`, reductions, `gather`, `sliceUpdate`, `where`, `gpu_contiguous`, native `f16` (`shader-f16`), and AOT `TensorFusedKernel`; exact `i32` parity and `<= 4 ULP` / `rtol <= 1e-5` `f32` parity across edge shapes (`1, 3, 15, 17, 63, 65, 257`) + eager `TensorShapeException` & `literally (...)` parity. |
| **`BIP092-I4`** | **Quantized GGML & MoE WGSL Kernels + Browser `babble-llm` (`BIP092-D9`)**                                                                       | `org.babblelang.gpu.wgsl` (`Q4_0`/`Q8_0`/`Q4_K`/`Q5_K`/`Q6_K`/`MXFP4`/`F16`/`BF16` GEMV/GEMM, `matmulMulti`, `matmulIndexed`), `babble-llm` Wasm WebGPU target                                                                            | Zero-repack quantized GEMV/GEMM and single-pass `matmulIndexed` on WebGPU with 256-byte offset alignment; device-resident KV cache via `const unique` `sliceUpdate`; synthetic Gemma/Llama/Qwen2/NemoChonk logit parity (`cosine >= 0.9999`) + interactive browser WebGPU demo.                                                                                                                                                                             |
| **`BIP092-I5`** | **Optional JVM `babble-gpu-wgpu` Module (`TensorBackend` SPI + JDK 25 FFM, `BIP092-D6`, `BIP092-D12`)**                                          | New optional module `babble-gpu-wgpu` (`WgpuTensorBackend`, `WgpuFfmBindings`, `GpuBufferPool`, `GpuWeightCache`, `fetch_wgpu.sh`), `TensorStorage` lazy host materialization hook, `Containerfile.ci` (`mesa-vulkan-drivers` Lavapipe)   | `babble-runtime` stays strictly `java.base`-only (`RuntimeBoundaryTestCase`); zero-copy `FfmMappedRegion` upload; Lavapipe CI smoke green; `babble-llm` runs `DeepSeek-R1-Distill-Llama-8B-Q4_K_M` and hybrid `--gpu-layers` `NemoChonk` on Vulkan/Metal/DX12 with instant startup and coherent streaming output.                                                                                                                                           |
| **`BIP092-I6`** | **FlashAttention / Paged-GQA, `subgroups`, `BIP032` Soundness Round & Benchmarks (`BIP092-D13`)**                                                | Dedicated FlashAttention / paged-GQA WGSL kernel, `subgroups` WGSL fast paths, `BIP032` GPU soundness specs, docs (`README.md`, `AGENTS.md`, `ARCHITECTURE.md`)                                                                           | Full `BIP032` adversarial GPU round (VRAM OOM, `device.lost`, view-aliasing vs. FBIP donation, `memory.grow` detachment, `literally (...)` CPU escape hatch); published WebGPU + JVM `wgpu` benchmark table vs. `BIP089` SIMD and `BIP090` AVX-512 VNNI.                                                                                                                                                                                                    |

---

## 7. Verification, Soundness (`BIP032`) & Failure-Mode Controls

Every phase touching GPU storage, buffer donation, or JSPI suspension must pass targeted adversarial checks:

1. **Zero-bloat & zero-import regression (`BIP092-D1`):** Compiling any program with default `--gpu=none` (or `-target wasm-bare`) must emit zero `babble_gpu` imports, zero `$GpuTensorStorage` struct types, zero passive WGSL segments, and unchanged `.wat` goldens across all eleven `BIP067` engines.
2. **View aliasing vs. `const unique` FBIP donation (`BIP092-D6`):** Verify that creating a view (`transpose`, `slice`, `broadcast`) demotes `const unique` to `const shared` (`BIP033`, `BIP053`) and **never** allows a subsequent GPU kernel to overwrite a live shared `GPUBuffer` in place.
3. **JS `memory.grow` buffer-detachment probe (`BIP092-D4`):** Force linear-memory growth between consecutive uploads/readbacks and verify `WasmJsGlueGen` always reads a fresh view of `exports._babble_mem.buffer` (never a detached `ArrayBuffer`).
4. **JSPI re-entrancy & exception unwind (`BIP092-D5`):** Trigger `TensorShapeException` and user `throw`/`catch` across interleaved GPU dispatches and lazy readbacks; verify open `GPUCommandEncoder` state stays valid, pooled scratch buffers are not leaked, and `$g_sp` restores cleanly (`BIP089-D7`).
5. **VRAM exhaustion & `device.lost` recovery (`BIP092-D6`):** Allocate tensors exceeding the pool watermark / `setVramBudgetBytes` and simulate `GPUDevice.lost`; verify LRU eviction reclaims dead buffers, OOM throws a clean `OutOfMemoryError`, and `device.lost` either falls back cleanly to CPU (under `--gpu=auto`) or surfaces an actionable diagnostic without hanging any JSPI promise.
6. **Non-aligned shapes & boundary values:** Test `matmul`, `matmulNT`/`TN`, `matmulIndexed`, `addRmsNorm`, `softmax`, and quantized GEMV on unaligned dimensions (`M, N, K ∈ {0, 1, 2, 3, 7, 15, 16, 17, 31, 32, 33, 63, 64, 65, 255, 256, 257}`) and special floats (`+0.0`, `-0.0`, `±Inf`, `NaN`, subnormals), plus `literally (...)` forced-CPU bit-exactness checks.
7. **256-byte GGUF alignment probe (`BIP092-D9`):** Verify quantized `MappedRegion` slices starting at 32-byte (non-256-byte) file offsets decode identically to CPU across `Q4_0`, `Q8_0`, `Q4_K`, `Q5_K`, `Q6_K`, and `MXFP4`.

---

## 8. Target & Measured Performance Benchmarks

Measured on a 32-thread Linux workstation with **NVIDIA GeForce RTX 5080 Laptop GPU (`Vulkan`, 16 GiB VRAM)**, OpenJDK 27 (`release 25`), `wgpu-native v29.0.1.1`, Node.js `v24.14.0`, and Chromium 149:

| Workload                                                                                               | Baseline (Measured)                                                       | `BIP092` Target                                     | `BIP092` Measured (RTX 5080 Vulkan / WebGPU WGSL)                                                                                                            |
|:-------------------------------------------------------------------------------------------------------|:--------------------------------------------------------------------------|:----------------------------------------------------|:-------------------------------------------------------------------------------------------------------------------------------------------------------------|
| Minimal Wasm module (`1 + 2`, `--gpu=none` vs default)                                                 | `5,636 B` (`0` memories, `0` GPU imports)                                 | **Identical** (`0 B` overhead)                      | **`5,636 B`** (**byte-identical, `0 B` overhead**)                                                                                                           |
| `f32` `matmul` (`1024×1024`, workgroup-tiled WGSL vs `BIP089` single-thread `v128` SIMD)               | `84.39 ms` (`BIP089` Wasm `v128` SIMD) · `203.41 ms` (32T `java.base`)    | **>= 15×–50× faster**                               | **`1.85 ms`** (**`45.6×` faster** vs Wasm `v128` SIMD · **`109.8×` faster** vs 32T `java.base`)                                                              |
| `DeepSeek-R1-Distill-Qwen-1.5B-Q4_K_M` (`1.04 GiB`, 28L, `d=1536`, `vocab=151936`)                     | `~1.1 tok/s` (Wasm `BIP089` SIMD) · `459.3` prefill / `42.7 tok/s` (CPU)  | **>= 8×–20× faster** vs Wasm SIMD, VRAM KV cache    | **`0.90 s` cold startup**, **`12,625.3 tok/s` prefill** (**`27.5×`** vs 32T AVX-512), **`309.0 tok/s` decode** (**`7.24×`** vs 32T AVX-512, `1.96 GiB` VRAM) |
| JVM `babble-llm` (`DeepSeek-R1-Distill-Llama-8B-Q4_K_M`, `4.58 GiB`, 32L, `d=4096`)                    | `0.90 s` startup · `207.4 tok/s` prefill · `10.5 tok/s` decode (`BIP090`) | **>= 3×–6× decode**, `< 1.5 s` zero-repack startup  | **`1.37 s` cold startup**, **`3,199.7 tok/s` prefill** (**`15.4×`**), **`86.4 tok/s` decode** (**`8.23×` faster**, `6.96 GiB` VRAM)                          |
| JVM `babble-llm` (`NemoChonk-Nano-95B-A7B-MXFP4`, `49.70 GiB`, 40L, 512 experts, `14 GiB` VRAM budget) | `7.22 s` startup · `17.7 tok/s` prefill · `6.7 tok/s` decode (`BIP090`)   | Single-pass `matmulIndexed` MoE hybrid VRAM offload | **`3.71 s` cold startup**, **`50.8 tok/s` prefill** (**`2.87×`**), **`15.1 tok/s` decode** (**`2.25×` faster**, `13.35 GiB` VRAM)                            |

### 8.1 End-to-End 3-Model × 6-Mode Babble vs. `llama.cpp` Benchmark Report

See [`babble-llm/BENCHMARKS.md`](../../../babble-llm/BENCHMARKS.md) (reproducible via [`babble-llm/scripts/benchmark_llm.py`](../../../babble-llm/scripts/benchmark_llm.py)) for the full cold-process benchmark matrix across all three `babble-llm` GGUF presets (`DeepSeek-R1-Distill-Qwen-1.5B-Q4_K_M`, `DeepSeek-R1-Distill-Llama-8B-Q4_K_M`, and `NemoChonk-Nano-95B-A7B-Preview-MXFP4`) and six execution modes (`java.base` pure Java, Java FFM `AVX-512 VNNI`, Java `babble-gpu-wgpu` Vulkan, and `llama.cpp` `b13743` `--no-repack`, `--repack`, and Vulkan `-ctk f32 -ctv f32 -fa on`), measuring cold startup time, prefill `tok/s`, decode `tok/s`, peak anonymous RAM vs. total RSS, and peak VRAM:

- **Prefill & decode parity against `llama.cpp` `ggml-vulkan`**: Combining cooperative-matrix tensor-core prefill GEMMs/FlashAttention, 32-lane subgroup `Q4_K`/`Q6_K`/`Q8_0`/`MXFP4` GEMVs, fused RoPE + in-place KV-cache append + Split-K GQA FlashDecode, dynamic-uniform `WgpuBindGroupCache`, and compiler-inserted `JvmDeadTensorDonator` buffer recycling, `babble-gpu-wgpu` reaches **`12,625.3 tok/s` prefill (`138%` of `llama.cpp` `9,128.4 tok/s`)** and **`309.0 tok/s` decode (`78%` of `396.5 tok/s`)** on `Qwen-1.5B`, and **`3,199.7 tok/s` prefill (`79%` of `4,049.4 tok/s`)** and **`86.4 tok/s` decode (`83%` of `104.2 tok/s`)** on `Llama-8B`.
- **Hybrid `50 GiB` `NemoChonk-95B` (`MXFP4`) MoE overlap & zero-repack startup**: With hybrid prefix residency (`--vram-budget-mib 14336`), in-place `slice` BLAS-1 `GdpLayerState` recurrence, and single-sync GPU/CPU MoE overlap, `babble-gpu-wgpu` reaches **`50.8 tok/s` prefill (`485%` of `llama.cpp` Vulkan `--fit on` `10.5 tok/s`)** and **`15.1 tok/s` decode (`99%` of `15.2 tok/s`)** with **`3.71 s`** cold startup (and `0.83 GiB` anonymous heap inside `-Xmx4g`), compared to **`8.40 s`** on `llama.cpp` Vulkan and **`111.08 s`** (plus **`37.35 GiB`** anonymous RAM) on `llama.cpp --repack`.

---

## 9. Relationship to Other BIPs

- **Builds directly on [BIP089](bip089_wasm-hybrid-linear-memory-and-simd.md):** Uses `$mem_local`, `_babble_mem`, `_babble_io_alloc`/`_free`, and bulk WasmGC↔linear copy helpers (`BIP089-D4`) as the zero-copy DMA transport for WebGPU buffer uploads and readbacks without inventing a second linear-memory mechanism.
- **Builds directly on [BIP090](bip090_generic-tensor-kernels-fused-codegen-and-matmul-indexed.md):** Mirrors `BIP090-D3`'s `JvmFusedTensorKernelGen` with AOT `WgslFusedKernelGen` over the exact same `HirExpr.TensorFusedKernel` DAGs, and brings `BIP090-D1` `matmulIndexed` and `Q4_0`/`Q8_0`/`Q4_K`/`Q5_K`/`Q6_K`/`MXFP4` quantized kernels to compute GPUs.
- **Amends [BIP033](bip033_tensors.md):** Activates `TensorStorage.backendHandle` and `TensorBackend` for lazy GPU-resident storage, adds `$GpuTensorStorage` on Wasm, and defines the opt-in GPU precision contract alongside CPU bit-exactness.
- **Amends [BIP025](bip025_compile-to-wasm.md):** Adds the opt-in `babble_gpu` import namespace, self-contained passive WGSL data segments, and JSPI readback wrapper to `-target wasm-js` while keeping default `--gpu=none` and `-target wasm-bare` untouched.
- **Amends [BIP051](bip051_standard-library.md):** Adds the portable 6-function `std/gpu` module across `jvm`, `wasm-js`, and `wasm-bare` overlays.
- **Amends [BIP075](bip075_streaming-http-and-deepseek-r1-llm-inference.md):** Enables interactive WebGPU inference in browsers/Node and native Vulkan/Metal/DX12 GPU acceleration (including hybrid `--gpu-layers` offload) on JVM for `babble-llm`.
- **Coordinates with [BIP085](bip085_egraph-tensor-equivalence-rules-and-fusion.md), [BIP087](bip087_symbolic-shape-tensor-egraph-rules.md), [BIP053](bip053_unified-capabilities-alias-heap-and-typed-tree.md), [BIP072](../01-drafts/bip072_wasm-parallelism-on-workers.md), and [BIP091](bip091_orthogonal-core-hir-and-pass-unification.md):** Consumes e-graph fused kernels (`BIP085`/`BIP087`) and `const unique` FBIP flags (`BIP053`), stays orthogonal to `BIP072` worker pools, and remains cleanly decoupled from `BIP091`'s core HIR compression.
