# BIP093: Pure-Babble Browser 3D Game Engine (WebAssembly 3.0 + WebGPU / WebGL2 Rendering with `BIP092` Compute Interop)

|                   |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |
|-------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 093                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
| **Date**          | 2026-12-25                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      |
| **Status**        | Decided (`BIP093-D1`–`BIP093-D12` settled; `BIP093-Q1`–`BIP093-Q8` resolved; `BIP093-P1`–`BIP093-P6` planned)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| **Depends on**    | WebAssembly 3.0 backend ([bip025_compile-to-wasm.md](../04-implemented/bip025_compile-to-wasm.md)), tensors ([bip033_tensors.md](../04-implemented/bip033_tensors.md)), standard library ([bip051_standard-library.md](../04-implemented/bip051_standard-library.md)), 2×3 capabilities ([bip053_unified-capabilities-alias-heap-and-typed-tree.md](../04-implemented/bip053_unified-capabilities-alias-heap-and-typed-tree.md)), enumerations ([bip056_enums.md](../04-implemented/bip056_enums.md)), profile-guided SROA & `$u0` bridges ([bip061_profile-guided-sroa-inlining-and-jvm-codegen.md](../04-implemented/bip061_profile-guided-sroa-inlining-and-jvm-codegen.md)), slices & BLAS-1 ([bip078_slices-scoped-parallel-borrows-and-blas1.md](../04-implemented/bip078_slices-scoped-parallel-borrows-and-blas1.md)), `examples/doom` Wasm browser host & CI harness ([bip080_doom-wasm-and-playground.md](../04-implemented/bip080_doom-wasm-and-playground.md)), Wasm hybrid linear memory & SIMD ([bip089_wasm-hybrid-linear-memory-and-simd.md](../04-implemented/bip089_wasm-hybrid-linear-memory-and-simd.md)), and compute GPU tensor backend ([bip092_gpu-compute-tensor-backend.md](../04-implemented/bip092_gpu-compute-tensor-backend.md))                                  |
| **Amends**        | Standard library ([bip051_standard-library.md](../04-implemented/bip051_standard-library.md): `f32`/`f64` LE accessors on `MemoryBuffer` / `LinearMemoryBuffer`), Wasm hybrid linear memory ([bip089_wasm-hybrid-linear-memory-and-simd.md](../04-implemented/bip089_wasm-hybrid-linear-memory-and-simd.md): automatic zero-copy `LinearMemoryBuffer` `(ptr, len)` marshaling in `WasmHostExports`), and compute GPU tensor backend ([bip092_gpu-compute-tensor-backend.md](../04-implemented/bip092_gpu-compute-tensor-backend.md): `gpuTensorBufferId` bridge, host-requested device features, and a render-capable device without JSPI on the shared-device hook that landed in `BIP092-I2`)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |
| **Scope**         | Designing a reusable, target-neutral, data-oriented pure-Babble 3D game engine (`babble-engine3d/`, standalone root Maven project + separate playable demo `examples/engine3d/` + `examples/babblebabble` playground preset) optimized for real-time in-browser 3D action/FPS/3rd-person games (`60`–`120` FPS): WebAssembly 3.0 (`-target wasm-js -O2`) runs a handle-based SoA `World` + generic `ComponentTable of T`, level-sorted transform hierarchy, frustum culling, `64`-bit sort-key radix sort & auto-instancing, fixed-`60` Hz capsule/BVH physics, spatial 3D Web Audio, and pure-Babble glTF 2.0 (`.glb`) loading with zero steady-state allocations in the engine's own loops, while rendering crosses to the browser GPU in **one zero-copy call per frame** via a packed binary command buffer and frame-data slab in `BIP089`'s `$mem_local`. Reusable ES modules in `babble-engine3d/web/` plug directly into `BIP092`'s `WasmJsGlueGen` WebGPU runtime (hard dependency from `BIP093-P1`, guaranteeing a single `GPUDevice`/`GPUQueue`/`GPUCommandEncoder` and zero-copy Compute→Render VRAM interop for `100,000+` GPU particles/crowds/terrain) with a WebGL2 fallback executor over the exact same binary command stream and ~8 built-in PBR/shadow/skinned/HDR shaders. |
| **Compatibility** | Purely additive with zero grammar or core-type changes. `babble-backend-wasm` stays graphics-free (gaining only automatic `LinearMemoryBuffer` `(ptr, len)` host-import marshaling and the small extensions to `BIP092`'s shared-device hook in `BIP093-D2`). Modules that do not use `babble-engine3d` emit zero graphics imports and retain unchanged minimal `.wasm` footprints (`~4.5` KB on `--gpu=none`). `-target wasm-bare` stays zero-host-import pure compute, and the target-neutral engine core runs deterministically offline in Node.js and JVM via a mock `GfxHost` recorder while staying ready for a future JVM `wgpu-native` desktop host.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |

---

## 1. Motivation & Synergy with `BIP089` and `BIP092`

Babble's browser stack has progressed from a pure-WasmGC software ray tracer (`examples/raytracer/`, `BIP025`, `BIP035`) and a real-time `35` Hz software-rasterized Doom engine (`examples/doom/`, `BIP080`) to two foundational WebAssembly 3.0 capabilities:

1. **Hybrid linear memory, arenas & `v128` SIMD (`BIP089`):** High-level logic and scene handles stay on WasmGC while hot numeric slabs (world matrices, AABB bounds, vertex buffers, render command streams) live in `$mem_local` (`LinearMemoryBuffer` / `LinearBumpArena`) with unaligned loads/stores, `v128` SIMD, and zero-copy JS `ArrayBuffer` views (`exports._babble_mem.buffer`).
2. **Compute GPU tensor backend over WebGPU / WGSL (`BIP092`):** `BIP092` scopes itself strictly to **compute-only** tensor execution (`BIP092-D13` non-goal #1: no vertex/fragment pipelines or canvas swapchains), while already standing up a `GPUDevice`, `GPUQueue`, batched `GPUCommandEncoder`, bucketed `GPUBuffer` pool, `$GpuTensorStorage` handles, `const unique` VRAM buffer donation, and self-contained `.wasm` passive WGSL segments on `-target wasm-js`.

Building a reusable pure-Babble 3D engine (`babble-engine3d/`) directly on top of `BIP089` and `BIP092` delivers two decisive advantages for in-browser 3D games:

- **Compiled Wasm 3.0 speed without JS GC pauses:** Simulation, SoA ECS iteration, transform hierarchy propagation, culling, radix sorting, capsule/BVH physics, and `.glb` parsing execute in compiled WebAssembly 3.0 with zero steady-state allocations in the engine's own loops, while the browser GPU rasterizes PBR meshes, `2048×2048` PCF shadows, skeletal skinning, and HDR ACES tonemapping natively.
- **One `GPUDevice` for both Compute and Graphics (`BIP093-D2`):** Because `babble-engine3d` takes a hard dependency on `BIP092`'s `WasmJsGlueGen` WebGPU runtime, compute workloads expressed as ordinary Babble `tensor` math (GPU particle updates, crowd transforms, procedural heightfields, cloth/fluid steps, or in-game neural controllers) write directly into VRAM buffers that `babble-engine3d`'s render pass binds as vertex/instance/storage inputs on the **exact same `GPUCommandEncoder` and frame** with zero CPU readback and zero JSPI suspension.

### 1.1 Existing Babble Assets Leveraged Directly

| Existing Babble Asset                                                           | Where It Lives                                                                     | How `BIP093` Leverages It Directly                                                                                                                                                                                                                                                                                                                 |
|:--------------------------------------------------------------------------------|:-----------------------------------------------------------------------------------|:---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`BIP089` `$mem_local`, `LinearMemoryBuffer`, `LinearBumpArena`, `v128` SIMD** | `std/sys`, `WasmLinearMemoryGen`, `WasmJsGlueGen`                                  | Per-frame zero-GC binary command stream (`cmdArena`) and transform/instance slab (`dataArena`), exposed zero-copy to WebGPU `queue.writeBuffer` and WebGL2 `gl.bufferSubData` via `exports._babble_mem.buffer`.                                                                                                                                    |
| **`BIP092` WebGPU Runtime, `$GpuTensorStorage` & Passive WGSL Segments**        | `WasmJsGlueGen` (`babble_gpu`), `WasmTypeSystem`, `std/gpu`                        | Single shared `GPUDevice`/`GPUQueue`/`GPUCommandEncoder` exposed via `instance._babbleGpu` `{ device, queue, getEncoder, submitEncoder, resolveTensorBuf }`, enabling zero-copy `CMD_BIND_TENSOR_STORAGE` Compute→Render VRAM interop (`const unique` FBIP compute → graphics render).                                                             |
| **`BIP061` SROA & `<= 6`-Field Unboxed `record` `$u0` Bridges**                 | `HirSroaPass`, `WasmFuncEmitter`                                                   | `Vec3` (3 `f32`), `Vec4` / `Quat` / `Plane` (4 `f32`), `Aabb` / `Ray` (6 `f32`) stay unboxed as locals and as parameters across helper and interface calls. A `record` *returned* from a call that is not inlined is still boxed on Wasm (`BIP068` was archived), so hot loops keep such results in locals or write them into slabs (`BIP093-D5`). |
| **`BIP053` 2×3 Ownership & `BIP078` Borrowed `slice of T`**                     | `TypeChecker`, `CapabilityVerifier`, `WasmSliceOpsGen`                             | Zero-copy `mut slice of float` writes into transform/vertex slabs, `const shared` immutable meshes/materials, borrow-conflict-free `World` + `ComponentTable of T` gameplay mutation, and `const unique` GPU tensor donation (`move(particles)`).                                                                                                  |
| **`BIP056` `enum` `br_table` & `BIP082` `flagset of E`**                        | `WasmFuncEmitter`, `docs/design/02-decided/bip082_*`                               | Compact `br_table` dispatch for render states/pipelines/colliders, and zero-allocation unboxed bitmask sets for component masks, collision layers, and pipeline state flags once `BIP082-I2` lands.                                                                                                                                                |
| **`BIP080` Strict-CSP Browser Host, Web Audio & Headless Chrome CI**            | `examples/doom/`, `src/tools/smoke_browser_pages.mjs`, `FrontendJsHygieneTestCase` | Proven Pointer Lock + keyboard/mouse/gamepad loop, Web Audio API integration, `examples/babblebabble` `playground-worker.js` preset pattern, zero-npm strict-CSP hygiene, offline Node.js `selftest.wasm`, and headless Chrome SwiftShader visual CI.                                                                                              |

```mermaid
flowchart TB
    subgraph CORE["babble-engine3d Core (100% Target-Neutral Pure Babble)"]
        Game["Game Logic & Fixed-60 Hz Sim\n(accumulator + render alpha)"]
        World["Handle-Based SoA World +\nGeneric ComponentTable of T\n(level-sorted transforms, AABB bounds,\ncapsule/BVH physics, .glb loader)"]
        Cull["Frustum Culling, 64-bit Sort Keys,\nO(N) Radix Sort & Auto-Instancing"]
        B92["BIP092 Compute Tensors (Optional)\n(100k+ GPU particles, crowds, terrain,\nskinning, neural NPCs -> $GpuTensorStorage)"]
        HostIf["Target-Neutral GfxHost & AudioHost Interfaces\n(cmdArena + dataArena in BIP089 $mem_local)"]
    end

    Game --> World --> Cull --> HostIf
    Game --> B92

    subgraph WASM_HOST["Browser Host (babble-engine3d/web/*.mjs + BIP092 WasmJsGlueGen)"]
        Glue["BIP092 WasmJsGlueGen\nOwns GPUDevice, GPUQueue, active GPUCommandEncoder\nExposes { device, queue, getEncoder,\nsubmitEncoder, resolveTensorBuf }"]
        EngineHost["babble-gfx-host.mjs\nMain-thread default + opt-in OffscreenCanvas Worker\nInput slab, Pointer Lock, Gamepad, 3D Web Audio"]
        WebGPU["babble-gfx-webgpu.mjs (Primary)\n• Shares BIP092 GPUDevice/Encoder\n• Zero-copy CMD_BIND_TENSOR_STORAGE\n• Reversed-Z, 2048px PCF Shadow, HDR ACES, 4x MSAA"]
        WebGL2["babble-gfx-webgl2.mjs (Fallback)\n• Exact same binary command stream\n• VAOs, UBOs, Instancing, RGBA32F slabs\n• Matching GLSL ES 3.00 built-in suite"]
    end

    subgraph OTHER_HOSTS["Offline CI & Future Native Hosts"]
        Mock["Headless Mock GfxHost (Node.js & JVM CI)\n• Deterministic selftest.wasm command validator"]
        FutureJvm["Future JVM wgpu-native + Window Host\n(reuses 100% of babble-engine3d core + BIP092-I5)"]
    end

    HostIf -->|"1 call/frame: submitFrame(cmdBuf, dataBuf)"| EngineHost
    Glue -.->|"shared GPUDevice / Encoder / bufId"| WebGPU
    B92 -.->|"bufId (VRAM resident, 0 readback)"| Glue
    EngineHost --> WebGPU
    EngineHost --> WebGL2
    HostIf -.-> Mock
    HostIf -.-> FutureJvm
```

---

## 2. Rendering Architecture Trade-Offs (Why Option C)

| Architecture                                                                           | Wasm↔JS Boundary                                                                                      | `BIP092` Compute Interop                                                                                                     | Compatibility & CI                                                                                              | Verdict                                   |
|:---------------------------------------------------------------------------------------|:------------------------------------------------------------------------------------------------------|:-----------------------------------------------------------------------------------------------------------------------------|:----------------------------------------------------------------------------------------------------------------|:------------------------------------------|
| **Option A: Direct Per-Draw WebGPU Calls**                                             | Hundreds–thousands of `wasm.gpu.*` crossings per frame (`setPipeline`, `setBindGroup`, `drawIndexed`) | Native shared `GPUDevice`                                                                                                    | WebGPU-only; fails on older GPUs / browsers lacking WebGPU; higher JS glue overhead                             | *Rejected as hot-path ABI.*               |
| **Option B: Direct WebGL2 Only**                                                       | Chatty GL state machine across Wasm↔JS                                                                | **Broken** (cannot share `GPUBuffer`s with `BIP092` WebGPU compute; forces CPU readback)                                     | Universal browser & SwiftShader CI support                                                                      | *Rejected (sacrifices `BIP092` synergy).* |
| **Option C: WebGPU-First Packed Binary Command Buffer + WebGL2 Fallback *(Selected)*** | **1 zero-copy call per frame** (`submitFrame`) reading `$mem_local` directly                          | **Native zero-copy** on WebGPU (shared `BIP092` `GPUDevice` + `GPUCommandEncoder`); automatic CPU-slab degradation on WebGL2 | WebGPU on modern browsers, graceful WebGL2 fallback everywhere else, deterministic mock recorder on Node.js/JVM | ***Selected (`BIP093-D1`–`BIP093-D3`).*** |

### 2.1 Zero Added Frame Latency

Buffering commands inside `$mem_local` adds **0 frames of input-to-photon lag** and lowers intra-frame CPU time compared to per-draw Wasm→JS calls:

1. **Same `requestAnimationFrame` tick:** Input capture, fixed-timestep simulation, command packing, and `submitFrame(...)` all execute synchronously inside a single `rAF` tick before the browser composites the frame.
2. **L1-cache packing vs. Wasm↔JS trampoline cost:** Writing a 24–32 byte packet into `cmdArena` is sequential L1-cached `i32.store`/`f32.store` (`~10` µs for `1,000` draws; `< 1` µs once auto-instancing batches them into `20`–`150` packets). One `queue.writeBuffer(gpuBuf, 0, mem.buffer, dataPtr, dataBytes)` replaces hundreds of JS import crossings and WebIDL checks.
3. **WebGPU already buffers internally:** Chromium/Dawn and Firefox/wgpu already record `GPURenderPassEncoder` calls into a serialized wire buffer submitted on `queue.submit()`.
4. **Same-thread submission & cached views (`BIP093-D7`):** Wasm and the GPU executor always run on the same thread (main thread by default, or together inside a Worker driving an `OffscreenCanvas` ticked from main-thread `rAF`), JS caches typed-array views over `exports._babble_mem.buffer` (no new view per frame), and the hot render path performs zero GPU readbacks (`mapAsync` / `readPixels`).

---

## 3. Settled Design Decisions (`BIP093-D1`–`BIP093-D12`)

### 3.1 `BIP093-D1`: Single-Call-Per-Frame Packed Binary Command Buffer & Frame-Data Slab

Every frame, the renderer resets two reusable `LinearBumpArena` slabs (`BIP089-D6`) inside `$mem_local`:

- **`cmdArena` (default `64` KiB, auto-grows cleanly):** Contiguous `4`-byte-aligned binary stream of command packets (`u32` header `(opcode: 8 | wordCount: 24)` + fixed payload words).
- **`dataArena` (default `2` MiB, `16`-byte-aligned):** Contiguous `f32`/`i32` upload slab holding per-frame camera/light uniforms, packed `80`-byte instance records (`mat4` + `tintRgba`), bone palettes, and 2D HUD quads.

At frame end, the Wasm host adapter invokes one synchronous import:

```babble
wasm.babble_gfx.submitFrame(cmdBuf, cmdBytes, dataBuf, dataBytes)
```

- **Zero JSPI on the render path:** None of `babble_gfx`'s per-frame imports use `WebAssembly.Suspending`.
- **Buffer-detachment safety (`BIP089-D7`):** The JS executor caches `Int32Array` / `Float32Array` / `Uint8Array` views over `exports._babble_mem.buffer` and refreshes them whenever `view.buffer !== mem.buffer` (after `memory.grow`).

### 3.2 `BIP093-D2`: Hard Dependency on `BIP092` WebGPU Runtime & Zero-Copy Compute→Render VRAM Interop

`BIP093` builds directly on `BIP092`'s `WasmJsGlueGen` WebGPU runtime from `BIP093-P1` so there is **only ever one `GPUDevice`, `GPUQueue`, and active `GPUCommandEncoder` path**:

1. **Shared-device hook on `BIP092`'s `WasmJsGlueGen` (landed in `BIP092-I2`):** `WasmJsGlueGen` stays completely graphics-free. When it acquires a device under `--gpu=auto|webgpu`, `instantiateBabble()` exposes `instance._babbleGpu`:
   - `device`: the initialized `GPUDevice`, or `null` once the device is lost. The whole `_babbleGpu` object is absent when no device was acquired, which triggers the WebGL2 fallback.
   - `queue`: `device.queue`.
   - `getEncoder()`: returns the currently open `GPUCommandEncoder` (creating one if none is open) so `babble-gfx-webgpu.mjs` records render passes directly after pending `BIP092` compute passes.
   - `submitEncoder()`: finishes and submits the open encoder, then recycles `BIP092`'s pending buffers and uniforms. The executor ends every frame with this call, which flushes compute and render passes in **one `queue.submit()`**. It must never call `finish()` on the shared encoder itself: the runtime would keep recording into a finished encoder, and the next compute dispatch would fail validation.
   - `resolveTensorBuf(bufId)`: resolves a `BIP092` `$GpuTensorStorage.bufId` to its backing `GPUBuffer` (returning `null` if unknown/freed).
2. **Extensions to `BIP092`'s device initialization (`BIP093-P2`, amending `BIP092`):**
   - **Host-requested features:** `_initBabbleWebGpu` requests only `shader-f16` and `subgroups`, and a `GPUDevice` cannot gain features after creation. Add an `options` entry listing the optional features the host wants, each requested only when the adapter supports it, so that graphics features such as `texture-compression-bc` stay possible.
   - **Rendering without JSPI:** `_initBabbleWebGpu` acquires no device when the browser lacks JSPI, because lazy tensor readback needs it. Rendering does not, so let the host ask for the device anyway. `babble_gpu.available()` then stays `0`: tensors run on the CPU (`bufId == 0`) while the engine still renders with WebGPU.
3. **Zero-copy `$GpuTensorStorage` graphics binding (`CMD_BIND_TENSOR_STORAGE`):**
   - Expose a read-only `BIP092` bridge helper `gpuTensorBufferId(t: tensor of (float, dyn...)): int` returning the live `$GpuTensorStorage.bufId` (`> 0`) if `t` is contiguous and VRAM-resident, or `0` if CPU-resident / WebGL2 fallback.
   - `FrameRecorder` takes `t` as `const borrowed` and keeps no reference to it, so the caller remains the unique owner and can `move(t)` into the next compute step. Taking `t` as `shared`, or pinning it in a list, would make that `move` a compile error (`E0312`) and end in-place VRAM reuse.
   - When `bufId > 0`, `FrameRecorder` emits `CMD_BIND_TENSOR_STORAGE(slot, bufId, byteOffset, byteLen)`. A game keeps each bound tensor alive and does not step it again until `submitFrame(...)` returns. `BIP092` never reuses a `bufId`, so if the tensor was released anyway, `resolveTensorBuf` returns `null` and the executor reports a clear error instead of drawing another tensor's data.
   - When `bufId == 0` (WebGL2 fallback or CPU-resident tensor), `FrameRecorder` transparently copies `t`'s flat `f32` bytes into `dataArena` (`t.copyTo(...)`) and binds the `dataArena` slice — identical game code runs on WebGPU, WebGL2, and headless Node.js.

### 3.3 `BIP093-D3`: Reusable JS Executors (`babble-engine3d/web/`) & Fixed Built-In Shader Suite (`BIP093-Q2`)

To keep `babble-backend-wasm` lean and guarantee 100% WebGPU + WebGL2 parity in v1:

- **JS host modules live in `babble-engine3d/web/`:** `babble-gfx-host.mjs` (lifecycle, `rAF`, input slab, Pointer Lock, Gamepad, 3D Web Audio, optional Worker wrapper), `babble-gfx-webgpu.mjs` (primary WebGPU executor plugging into `BIP092`'s shared-device hook), and `babble-gfx-webgl2.mjs` (fallback WebGL2 executor).
- **Fixed built-in shader suite (~8 pipelines, ~600 LOC WGSL + ~600 LOC GLSL ES 3.00):**

| Built-In Pipeline (`PipelineKind` `enum`) | Purpose                                                                               | Lighting / State                                                                   | WebGPU (WGSL)                                                                             | WebGL2 (GLSL ES 3.00)                                                                                              |
|:------------------------------------------|:--------------------------------------------------------------------------------------|:-----------------------------------------------------------------------------------|:------------------------------------------------------------------------------------------|:-------------------------------------------------------------------------------------------------------------------|
| `PBR_OPAQUE`                              | Metallic-roughness PBR (albedo, normal, metallic-roughness, AO, emissive)             | 1 directional `2048×2048` PCF shadow + up to 16 point/spot lights + hemisphere sky | Storage-buffer instancing, reversed-Z `depth32float`, HDR `rgba16float`, optional 4× MSAA | Instanced attributes / `RGBA32F` DataTexture, reversed-Z `DEPTH_COMPONENT32F`, HDR `RGBA16F` FBO, optional 4× MSAA |
| `PBR_ALPHA_CUTOUT`                        | Foliage, fences, grates (`discard` below `alphaCutoff`)                               | Same as `PBR_OPAQUE`                                                               | Alpha-tested PBR                                                                          | Alpha-tested PBR                                                                                                   |
| `PBR_TRANSPARENT`                         | Glass, water, FX (back-to-front sorted, alpha blend, depth write off)                 | Same as `PBR_OPAQUE`                                                               | Alpha-blended PBR                                                                         | Alpha-blended PBR                                                                                                  |
| `SKINNED_PBR`                             | Skeletal characters (4 joints/weights per vertex, up to 128 bones/instance)           | Same PBR lighting + bone palette (`dataArena` or `BIP092` tensor `bufId`)          | Storage-buffer bones                                                                      | UBO / `RGBA32F` bone texture                                                                                       |
| `SHADOW_DEPTH`                            | Directional sun `2048×2048` shadow map (static + skinned variants, depth bias)        | Depth-only                                                                         | `depth32float` shadow texture + comparison sampler                                        | `DEPTH_COMPONENT24` FBO + `sampler2DShadow`                                                                        |
| `SKYBOX`                                  | Procedural Rayleigh/Mie sky gradient or cubemap (`depthCompare: equal`)               | Full-screen triangle (0 VBOs)                                                      | Procedural/cubemap WGSL                                                                   | Procedural/cubemap GLSL                                                                                            |
| `UNLIT_PARTICLE`                          | Billboards, wireframes, debug colliders, `BIP092` GPU compute particle clouds         | Instanced quad + `(pos, size, color)` storage / `BIP092` tensor `bufId`            | Direct `BIP092` storage binding                                                           | Instanced `dataArena` VBO                                                                                          |
| `TONEMAP_HUD`                             | HDR `rgba16float` → ACES filmic tonemap + sRGB + instanced 2D HUD quads / bitmap text | Full-screen triangle + screen-space HUD batch                                      | Render-pass post + HUD                                                                    | FBO post + HUD                                                                                                     |

- **Clip-space depth:** both executors receive the same reversed-Z matrices with a `[0, 1]` depth range. WebGL2 uses `EXT_clip_control` (`ZERO_TO_ONE`) with a `DEPTH_COMPONENT32F` buffer. Where the extension is missing, the GLSL vertex shaders remap depth to `[-1, 1]`: the image stays correct, but most of the extra precision of reversed-Z is lost.
- **Backend selection:** `auto` (default) uses WebGPU when `BIP092`'s runtime acquires a `GPUDevice` and canvas `GPUCanvasContext`, otherwise falls back seamlessly to WebGL2 (`?backend=webgpu|webgl2` override supported for testing).

### 3.4 `BIP093-D4`: Safe Zero-Copy `LinearMemoryBuffer` Host Marshaling & `f32` LE Accessors (`BIP093-Q3`)

Two minimal, generally useful amendments to `std/atoms`/`std/sys` (`BIP051`) and `babble-backend-wasm` (`BIP089`) eliminate every host-transfer byte copy without exposing raw linear pointers to Babble user code:

1. **`getF32LE`/`setF32LE` and `getF64LE`/`setF64LE` on `MemoryBuffer` & `LinearMemoryBuffer`:** Lowers to single `f32.load`/`f32.store`/`f64.load`/`f64.store` on Wasm (and `VarHandle` LE views on JVM), matching `array of byte` and `slice of byte`'s existing float LE methods.
2. **Automatic `(ptr, len)` marshaling in `WasmHostExports`:** Whenever an `axiom wasm.*` host import declares a parameter of type `LinearMemoryBuffer`, `WasmHostExports` checks `alive != 0` and passes `(ptr: i32, len: i32)` directly to the JS import (zero copy, zero `$I8Arr` bounce buffer, raw pointer stays strictly encapsulated per `BIP089-D7`). On JVM/Node mock hosts, `LinearMemoryBuffer` stays backed by its portable `byte[]`.

### 3.5 `BIP093-D5`: Handle-Based SoA `World` + Generic `ComponentTable of T` & `BIP061`-Friendly 3D Math (`BIP093-Q7`)

Designed specifically for Babble's erased generics, `BIP053` 2×3 borrow exclusivity, and `BIP061` `$u0` unboxed value bridges:

1. **Unboxed `<= 6`-field `f32` value `record`s (`math3d/`):**
   - `Vec3(x: float, y: float, z: float)` (3 fields), `Vec4(x, y, z, w)` (4 fields), `Quat(x, y, z, w)` (4 fields), `Plane(nx, ny, nz, d)` (4 fields), `Aabb(minX, minY, minZ, maxX, maxY, maxZ)` (6 fields), and `Ray(ox, oy, oz, dx, dy, dz)` (6 fields).
   - `Mat4` operations (`composeTRS`, `mul`, `lookAt`, `perspectiveReversedZ`, `invertRigid`) write directly into `16`-float slices (`mut slice of float`) or `LinearMemoryBuffer` offsets — never allocating 16-field heap objects per entity.
   - Engine loops over entities read and write `f32` components as locals. `Vec3`-returning helpers are fine in gameplay code, but each call that is not inlined allocates one small WasmGC `struct` (about `1.5` MB for `30,000` calls, measured at `fdfff64`).
2. **Handle-based SoA `World` (`ecs/world.ba`):**
   - Generational `Entity` (`int`: `20`-bit slot index + `12`-bit generation counter, max `1,048,576` live entities) plus typed opaque handles (`MeshHandle`, `MaterialHandle`, `TextureHandle`, `SkeletonHandle`, `SoundHandle`).
   - Hot engine tables live directly in flat parallel `array of float`/`array of int`/`LinearMemoryBuffer` columns on `World`:
     - `TransformStore`: `prevPos`/`currPos` (`3 * N` `f32`), `prevRot`/`currRot` (`4 * N` `f32`), `scale` (`3 * N` `f32`), `worldMats` (`16 * N` `f32` in `LinearMemoryBuffer`), `parentIdx`, `depth`, `dirty` (`BitSet`), and a depth-sorted `hierarchyOrder` array (`depth[parent] < depth[child]`) making world-matrix propagation a single sequential forward loop with zero recursion.
     - `RenderStore`: `meshId`, `materialId`, `pipelineKind`, `layerMask`, `skeletonId`, local & world bounds `(cx, cy, cz, ex, ey, ez)` (`6 * N` `f32`).
     - Component masks use `int` bitsets initially and upgrade cleanly to `BIP082` `flagset of ComponentKind` once `BIP082-I2` lands.
3. **Generic `ComponentTable of T` (`ecs/component_table.ba`) for user gameplay state:**
   - A dense sparse-set container keyed by `Entity` (`set(e, val)`, `get(e): T?`, `has(e): bool`, `remove(e)`, `forEach(fn (e: Entity, v: mut T): void)`).
   - Gives games clean, strongly typed gameplay components (`def health = ComponentTable of Health ()`, `def enemies = ComponentTable of EnemyAi ()`) with **zero `any` downcasts**, **zero RTTI boilerplate**, and **zero `BIP053` borrow conflicts** when mutating a user `ComponentTable` while reading `world` (`const borrowed`).
   - Supports optional despawn callbacks (`world.onDestroy(...)`) or bulk `table.pruneInvalid(world)` so destroyed entities are reclaimed deterministically.

### 3.6 `BIP093-D6`: Frustum Culling, `64`-Bit Sort Keys, O(N) Radix Sort, Auto-Instancing & Profile-First SIMD (`BIP093-Q4`)

1. **Linear zero-allocation visibility & batching pipeline:**
   - Extract 6 normalized frustum planes (Gribb-Hartmann) from `viewProj`.
   - Test world `(cx, cy, cz, ex, ey, ez)` against the 6 planes (`cx * nx + cy * ny + cz * nz + d + ex * |nx| + ey * |ny| + ez * |nz| >= 0`).
   - Pack a `64`-bit `long` sort key per visible entity:
     - **Opaque / cutout:** `(pass: 3 | pipeline: 5 | material: 16 | mesh: 16 | depthFrontToBack: 24)` (early-Z friendly + groups identical draws).
     - **Transparent:** `(pass: 3 | depthBackToFront: 24 | pipeline: 5 | material: 16 | mesh: 16)` (painter's order).
   - Run an **8-bit LSB radix sort** over visible `(keys, entityIndices)` using pre-allocated `$mem_local` scratch arrays (`O(N)`, zero allocations).
   - Walk sorted items once, coalescing consecutive runs sharing `(pass, pipeline, material, mesh)` into contiguous `80`-byte instance records in `dataArena` and **one `CMD_DRAW_INSTANCED`**.
2. **Profile-first CPU SIMD (`BIP093-Q4`):** Start with clean scalar `f32` loops lowered via `BIP089` Tier 2 linear specialization (`BIP093-P1`–`P4`), relying on `BIP092` GPU compute for massive crowds/particles (`>= 2,000`). Profile `10,000` dynamic entities in Chrome/V8 in `BIP093-P5`, adding dedicated `v128` `f32x4` `mat4MulBatch` / `cullAabbBatch` intrinsics in `babble-backend-wasm` **only if** CPU transform + cull time exceeds `1.5` ms.

### 3.7 `BIP093-D7`: Fixed-`60` Hz Simulation, Capsule/BVH Physics & Main-Thread + Opt-In `OffscreenCanvas` Worker (`BIP093-Q5`)

1. **Fixed-timestep accumulator (`60` Hz default, configurable):**
   - Clamps the incoming frame time to `4 * FIXED_DT` (about `66.7` ms at `60` Hz), so that `acc` always falls below `FIXED_DT` again and no backlog builds up on slow frames, runs `0..4` deterministic `fixedUpdate(FIXED_DT)` steps (snapshotting `prevPos`/`prevRot`), and interpolates `alpha = acc / FIXED_DT` into `frameData` during `render(alpha)` for smooth `60`/`120`/`144` Hz presentation.
2. **Action/FPS/3rd-person 3D physics (`physics/`):**
   - Static triangle-mesh BVH (built from `.glb` or procedural level meshes) + dynamic spatial-hash / AABB broadphase in SoA arrays.
   - Narrowphase: **Ray** (picking, hitscan, ground checks), **Sphere**, **AABB**, and **Capsule** (player character controller with smooth 3D sliding-plane resolution, step-up, and slope clamping) plus lightweight sphere/box impulse props and trigger volumes.
3. **Execution threading (`BIP093-Q5`):**
   - **Main-thread default:** `babble-gfx-host.mjs` runs Wasm + GPU directly on the main thread by default — zero `OffscreenCanvas` browser quirks, direct Pointer Lock, `navigator.getGamepads()`, `AudioContext`, and minimum input lag.
   - **Opt-in `OffscreenCanvas` Worker mode (`worker: true`):** Because `babble-gfx-host.mjs` separates DOM input/audio capture from the `stepAndRender` runner, the same engine runs inside a Web Worker with `canvas.transferControlToOffscreen()`, ticked from main-thread `rAF` input snapshots (avoiding `rAF` phase jitter on mouse look). This powers the `examples/babblebabble` playground preset cleanly inside `playground-worker.js` with zero pixel readback.

### 3.8 `BIP093-D8`: Pure-Babble glTF 2.0 (`.glb`), Procedural Meshes & Spatial 3D Web Audio (`BIP093-Q8`)

1. **Pure-Babble `.glb` parser (`assets/gltf.ba`):** Parses the 12-byte GLB header + JSON + BIN chunks using `std/binary.BinaryReader` (`BIP089` unaligned LE loads), supporting indexed meshes (`POSITION`, `NORMAL`, `TANGENT`, `TEXCOORD_0`, `JOINTS_0`, `WEIGHTS_0`), PBR metallic-roughness materials, embedded PNG/JPEG/WebP textures (decoded asynchronously on the host via `createImageBitmap` with a 1×1 white placeholder until ready — zero Wasm stall), node hierarchies, and skeletal animation clips.
2. **Procedural primitives (`assets/primitives.ba`):** Built-in `cube`, `uvSphere`, `icoSphere`, `plane`, `capsule`, `cylinder`, `cone`, `grid`, and procedural albedo/normal textures so demos, playground presets, and offline CI require **zero external binary assets in git** (`BIP080-D2`).
3. **Spatial 3D Web Audio (`BIP093-Q8`):** Host audio bridge supporting both browser-decoded compressed assets (`decodeAudioData` for WAV/OGG/MP3 SFX + optional looping BGM track with independent music/SFX gain buses) and procedural raw PCM upload (`uploadSfxPcm`, generalizing `BIP080-D4`), positioned in 3D via Web Audio `PannerNode` (HRTF/equalpower distance rolloff) and `AudioListener` updated from the active camera each frame.

### 3.9 `BIP093-D9`: Target-Neutral `GfxHost` / `AudioHost` Core & Offline / Dual-Backend CI

1. **100% target-neutral pure-Babble engine core (`BIP093-Q7`):** All engine modules (`math3d/`, `ecs/`, `render/`, `physics/`, `assets/`) depend **only** on portable `std/*` modules and Babble `GfxHost` / `AudioHost` interfaces — never importing `axiom wasm.*` directly. Only the thin `platform/wasm_host.ba` adapter binds `axiom wasm.babble_gfx.*`. This makes the engine core natively testable on Node.js **and** JVM, and lets a future native JVM `wgpu-native` (`BIP092-I5`) + windowing host reuse 100% of `babble-engine3d` untouched.
2. **Offline `selftest.wasm` + dual-backend headless Chrome CI:**
   - `selftest.wasm` (Node.js, milliseconds) runs against a deterministic mock `GfxHost` recorder asserting math invariants, hierarchy propagation, frustum culling, radix sort order, auto-instancing counts, capsule/BVH physics determinism, synthetic `.glb` parsing, and zero leaks over `1,000` simulated frames.
   - `src/tools/smoke_browser_pages.mjs` verifies the showcase app under strict CSP twice in headless Chromium:
     - **WebGPU leg** (`--use-angle=vulkan --use-vulkan=swiftshader --enable-unsafe-webgpu`, `?backend=webgpu`), testing PBR, `2048×2048` shadows, HDR ACES tonemap, and `BIP092` zero-copy GPU particles.
     - **WebGL2 leg** (`?backend=webgl2`), verifying fallback parity on the exact same `.wasm` binary and binary command stream.

### 3.10 `BIP093-D10`: Zero-Bloat Isolation & Explicit Non-Goals

- Modules that do not use `babble-engine3d` pay `0` bytes in `.wasm` binary size and `0` host imports.
- **Explicit non-goals for v1:**
  1. No visual WYSIWYG scene editor or asset-conversion daemon.
  2. No user-authored fragment-shader language or Babble-to-WGSL fragment compiler in v1 (compute shaders are handled by `BIP092`'s `WgslFusedKernelGen`).
  3. No ray-traced GI, deferred G-buffer renderer, cascaded shadow maps, bloom/SSAO, or ragdoll constraint physics middleware in v1.
  4. No networking / WebRTC multiplayer sync layer in this BIP.

### 3.11 `BIP093-D11`: Standalone Root `babble-engine3d/` Library, Separate `examples/engine3d/` Demo & Playground Preset (`BIP093-Q1`, `BIP093-Q6`)

- **`babble-engine3d/` (standalone root Maven project):** Mirrors `babble-zstd/` and `babble-llm/` (outside `babble-parent` so the 10-module core reactor stays fast; wired into `ci_gate.sh --dogfood` and `.github/workflows/maven.yml`). Houses the reusable pure-Babble library (`src/main/babble/engine3d/...`), reusable strict-CSP ES host modules (`web/babble-gfx-{host,webgpu,webgl2}.mjs`), and unit/selftest suites (`std/test` + `selftest.wasm`).
- **`examples/engine3d/` (separate showcase demo app):** Consumes `babble-engine3d/` via `-I` / `babble.path` to build a playable procedural 3D PBR action arena/island showcase (3rd-person/FPS capsule controller, dynamic point lights + `2048×2048` directional shadow, `.glb` animated character, `100,000` `BIP092` GPU compute particles, spatial 3D Web Audio, and live backend/FPS HUD).
- **`examples/babblebabble` playground preset:** Links compiled `engine3d_demo.wasm` into `playground-worker.js` via `OffscreenCanvas` (`BIP093-D7`) with a ~25-line editable interpreted Babble launcher (mirroring `examples/doom` in `BIP080-D3`) so visitors can tweak gravity, lighting, particle count, and camera mode in Babble source and immediately play at full Wasm + WebGPU speed.

### 3.12 `BIP093-D12`: Clean `babble_gfx` Host Import Surface (13 Functions)

All `LinearMemoryBuffer` parameters cross zero-copy as `(ptr: i32, len: i32)` via `BIP093-D4`:

- **Lifecycle (2):** `backendKind(): int` (`0=mock, 1=webgpu, 2=webgl2`), `resize(w: int, h: int, dpr: float): void`.
- **Static GPU resources (load-time, 5):** `createMesh(vb: LinearMemoryBuffer, vbBytes: int, ib: LinearMemoryBuffer, ibBytes: int, layoutFlags: int): int`, `destroyMesh(id: int): void`, `createTextureRgba(rgba: LinearMemoryBuffer, w: int, h: int, flags: int): int`, `loadTextureBlob(encoded: LinearMemoryBuffer, len: int, flags: int): int`, `destroyTexture(id: int): void`.
- **Hot frame loop (1 call/frame):** `submitFrame(cmdBuf: LinearMemoryBuffer, cmdBytes: int, dataBuf: LinearMemoryBuffer, dataBytes: int): void`.
- **Spatial 3D Web Audio (5):** `uploadSfxPcm(sfxId: int, sampleRate: int, pcm: array of byte): void`, `loadAudioBlob(soundId: int, encoded: LinearMemoryBuffer, len: int): void`, `playSfx3D(soundId: int, x: float, y: float, z: float, volume: float, pitch: float): void`, `playMusic(soundId: int, volume: float, loop: int): void`, `setListener(px: float, py: float, pz: float, fx: float, fy: float, fz: float, ux: float, uy: float, uz: float): void`.

---

## 4. Detailed Architecture & Wire Protocol

### 4.1 Binary Command Stream & `frameData` Layout

Every command in `cmdArena` starts with a `u32` header `(opcode: 8 bits | wordCount: 24 bits)` so unknown opcodes can be skipped cleanly by recorders/debuggers and every word stays 4-byte aligned:

| Opcode | Name                      | Payload Words (`u32` / `f32` bitcast)                                              | Semantics                                                                                                                                                                |
|:-------|:--------------------------|:-----------------------------------------------------------------------------------|:-------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `0x01` | `CMD_BEGIN_SHADOW_PASS`   | `resolution`, `lightViewProjOff`                                                   | Begin `2048×2048` depth-only directional shadow pass.                                                                                                                    |
| `0x02` | `CMD_BEGIN_MAIN_PASS`     | `clearFlags`, `clearR`, `clearG`, `clearB`, `clearA`, `frameUniOff`, `msaaSamples` | Begin HDR `rgba16float` main pass (+ depth) with camera & light uniform offset in `dataArena`.                                                                           |
| `0x03` | `CMD_SET_PIPELINE`        | `pipelineKind` (`PipelineKind.ordinal`)                                            | Switch active `GPURenderPipeline` / WebGL2 `WebGLProgram` + depth/blend state.                                                                                           |
| `0x04` | `CMD_SET_MATERIAL`        | `albedoTex`, `normalTex`, `mrTex`, `emissiveTex`, `matParamsOff`                   | Bind textures and material uniform slice (`baseColor`, `metallic`, `roughness`, `alphaCutoff`).                                                                          |
| `0x05` | `CMD_BIND_TENSOR_STORAGE` | `bindingSlot`, `gpuBufId`, `byteOffset`, `byteLen`                                 | **WebGPU zero-copy `BIP092` bridge:** bind a `BIP092` `$GpuTensorStorage` `GPUBuffer` directly as `@storage(read)` for particles, transforms, bones, or terrain heights. |
| `0x06` | `CMD_DRAW_INSTANCED`      | `meshId`, `instanceCount`, `dataOffset`, `instanceStride`                          | Draw `instanceCount` instances of `meshId` reading per-instance records at `dataOffset` in `dataArena` (or from `bindingSlot` when `dataOffset == -1`).                  |
| `0x07` | `CMD_DRAW_SKINNED`        | `meshId`, `boneDataOff`, `boneCount`, `instanceDataOff`                            | Draw skinned mesh reading `boneCount` `mat4`s from `dataArena` (or bound `BIP092` tensor).                                                                               |
| `0x08` | `CMD_DRAW_SKYBOX`         | `skyParamsOff`, `cubemapTexId`                                                     | Full-screen triangle procedural/cubemap skybox at far depth.                                                                                                             |
| `0x09` | `CMD_END_PASS`            | *(none)*                                                                           | End current shadow or main render pass.                                                                                                                                  |
| `0x0A` | `CMD_TONEMAP_AND_HUD`     | `exposureBits`, `hudQuadCount`, `hudDataOff`, `hudAtlasTexId`                      | Present HDR target through ACES filmic tonemap to swapchain + draw 2D HUD quad batch.                                                                                    |

**Packed per-instance record in `dataArena` (`80` bytes, `16`-byte aligned):**
- Bytes `0..63`: `modelMat4` (`16 × f32`, column-major, matching WGSL `mat4x4<f32>` & GLSL `mat4`).
- Bytes `64..79`: `tintRgba` (`4 × f32`).

```mermaid
sequenceDiagram
    participant RAF as Browser rAF (60-120 Hz)
    participant W as Wasm Core (babble-engine3d -O2)
    participant M as $mem_local (BIP089)
    participant B92 as BIP092 WebGPU Compute
    participant GFX as babble-gfx-webgpu.mjs
    participant GPU as Shared GPUQueue

    RAF->>M: Write 256 B input snapshot (keys, mouse, gamepad)
    RAF->>W: stepAndRender(dtMs)
    Note over W: Fixed 60 Hz sim + capsule/BVH physics + level-sorted transforms
    W->>B92: move(particles) + vel * dt (FBIP in-place WGSL compute)
    B92->>GPU: Record @compute pass on shared GPUCommandEncoder (0 readback!)
    Note over W: Frustum cull -> 64-bit sort -> O(N) radix sort -> auto-instance
    W->>M: Pack cmdArena (2-16 KiB) + dataArena (instances/uniforms)
    W->>GFX: submitFrame(cmdBuf, cmdBytes, dataBuf, dataBytes) [1 call!]
    GFX->>M: Zero-copy Int32Array/Float32Array view over exports._babble_mem.buffer
    GFX->>GPU: 1x queue.writeBuffer(frameData) + decode ~20-150 draw packets
    GFX->>GPU: Bind BIP092 particle bufId directly (VRAM-to-VRAM, 0 copies!)
    GFX->>GPU: submitEncoder() = one queue.submit() for compute + render
    GFX-->>W: return synchronously (0 frames added lag, 0 JSPI awaits!)
```

### 4.2 Idiomatic Babble Engine API Sketch

Hot value types stay `<= 6` primitive `float` fields (`BIP061`), gameplay components live in generic `ComponentTable of T` with zero `BIP053` borrow conflicts, and `BIP092` compute tensors bind zero-copy into the render pass:

```babble
# math3d/vec.ba — unboxed across SROA & $u0 bridges (3 f32 fields <= 6)
def math = import("std/math")

export def Vec3 = record (x: float, y: float, z: float) (
    def plus = fn nothrow (o: Vec3): Vec3 -> (
        Vec3(this.x + o.x, this.y + o.y, this.z + o.z)
    )
    def minus = fn nothrow (o: Vec3): Vec3 -> (
        Vec3(this.x - o.x, this.y - o.y, this.z - o.z)
    )
    def times = fn nothrow (k: float): Vec3 -> (
        Vec3(this.x * k, this.y * k, this.z * k)
    )
    def dot = fn nothrow (o: Vec3): float -> (
        this.x * o.x + this.y * o.y + this.z * o.z
    )
    def normalized = fn nothrow (): Vec3 -> (
        def lenSq = this.dot(this)
        if lenSq <= 1.0e-12f then (Vec3.ZERO) else (this * math.rsqrt(lenSq))
    )
)
static (
    def ZERO = this(0.0f, 0.0f, 0.0f)
    def UP = this(0.0f, 1.0f, 0.0f)
)
```

**Borrow-conflict-free gameplay loop (`World` + `ComponentTable of T`) + zero-copy `BIP092` GPU particles:**

```babble
def EnemyAi = class (var hp: float, var cooldown: float)

def stepEnemies = fn volatile (
    world: World,                         # const borrowed: read positions & raycasts
    enemies: mut ComponentTable of EnemyAi,
    playerPos: Vec3,
    dt: float,
): void -> (
    enemies.forEach(fn volatile (e: int, ai: mut EnemyAi): void -> (
        def pos = world.getPosition(e)
        if (playerPos - pos).dot(playerPos - pos) < 100.0f then (
            ai.cooldown = ai.cooldown - dt
        )
    ))
)

def stepParticles = fn (
    pos: unique tensor of (float, 100000, 4),
    vel: tensor of (float, 100000, 4),
    dt: float,
): unique tensor of (float, 100000, 4) -> (
    # BIP090 + BIP092 AOT WgslFusedKernelGen compiles to 1 in-place WGSL shader:
    move(pos) + vel * dt
)

def drawParticles = fn (
    rec: mut FrameRecorder,
    # const borrowed: the caller stays the unique owner and can step `pos` again.
    pos: tensor of (float, 100000, 4),
    quadMeshId: int,
): void -> (
    rec.setPipeline(PipelineKind.UNLIT_PARTICLE)
    # WebGPU: binds BIP092 GPUBuffer directly by its bufId.
    # WebGL2 fallback: streams flat f32 slice into dataArena automatically.
    rec.bindInstanceTensor(0, pos)
    rec.drawInstancedBound(quadMeshId, 100000)
)
```

### 4.3 Module Layout (`babble-engine3d/` + `examples/engine3d/`)

Every `.ba` module stays strictly below the `1,250`-LOC soft limit (`< 600` LOC target) and passes `babble-maven-plugin:format-check`:

```mermaid
flowchart TD
    subgraph LIB["babble-engine3d/ (Reusable Library Project)"]
        subgraph MATH["math3d/ — Unboxed f32 Math"]
            m_vec["math3d/vec.ba\nVec3, Vec4, Quat, Plane, Aabb, Ray"]
            m_mat["math3d/mat4.ba\nZero-alloc Mat4 slice/linear ops, TRS, reversed-Z"]
        end

        subgraph ECS["ecs/ — Handle-Based SoA World"]
            e_world["ecs/world.ba\nGenerational Entity handles, SoA stores, RenderStore"]
            e_xform["ecs/transform.ba\nSoA transforms, level-sorted hierarchy propagation"]
            e_table["ecs/component_table.ba\nGeneric ComponentTable of T sparse set"]
        end

        subgraph RENDER["render/ — Zero-Alloc Command Pipeline"]
            r_host["render/host.ba\nTarget-neutral GfxHost & AudioHost interfaces"]
            r_cmd["render/command_buf.ba\nLinearBumpArena binary encoder + BIP092 tensor bindings"]
            r_cull["render/cull_sort.ba\n6-plane frustum cull, 64-bit sort keys, O(N) radix sort"]
            r_pipe["render/renderer.ba\nAuto-instancing, shadow/main/skybox/HDR/HUD passes"]
        end

        subgraph PHYS["physics/ — Broadphase & Collision"]
            p_bvh["physics/bvh.ba\nStatic mesh BVH + dynamic AABB spatial hash"]
            p_col["physics/collision.ba\nRay, Sphere, AABB, Capsule sliding controller"]
        end

        subgraph ASSETS["assets/ — glTF & Procedural"]
            a_prim["assets/primitives.ba\nProcedural cube, sphere, capsule, plane, grid"]
            a_gltf["assets/gltf.ba\nPure-Babble glTF 2.0 (.glb) binary loader + skinning"]
        end

        p_wasm["platform/wasm_host.ba\nThin axiom wasm.babble_gfx.* adapter"]
        selftest["selftest.ba\nOffline Node.js & JVM deterministic command-stream tests"]

        subgraph WEB["web/ — Reusable Strict-CSP ES Modules"]
            h_boot["web/babble-gfx-host.mjs\nMain-thread default + opt-in OffscreenCanvas Worker,\ninput slab, Pointer Lock, Gamepad, 3D Web Audio"]
            h_wgpu["web/babble-gfx-webgpu.mjs\nWebGPU executor sharing BIP092 GPUDevice/Encoder"]
            h_wgl2["web/babble-gfx-webgl2.mjs\nWebGL2 fallback executor over same command stream"]
        end
    end

    subgraph DEMO["examples/engine3d/ & Playground"]
        d_app["examples/engine3d/arena_wasm.ba\nPlayable PBR arena + .glb character + 100k BIP092 particles"]
        d_html["examples/engine3d/index.html\nStandalone strict-CSP demo page"]
        d_pg["examples/babblebabble\nEditable playground preset (OffscreenCanvas in worker)"]
    end

    d_app --> r_pipe
    d_app --> e_world
    d_app --> e_table
    d_app --> p_col
    d_app --> a_gltf
    d_app --> p_wasm
    selftest --> r_pipe
    selftest --> p_col
    selftest --> a_gltf
    r_pipe --> r_cull
    r_pipe --> r_cmd
    r_pipe --> r_host
    r_pipe --> e_xform
    p_wasm --> r_host
    r_cull --> m_vec
    e_world --> e_xform
    e_xform --> m_mat
    p_col --> p_bvh
    p_bvh --> m_vec
    a_gltf --> m_mat
    a_prim --> m_vec
    p_wasm -. "submitFrame (1 call/frame)" .-> h_boot
    h_boot --> h_wgpu
    h_boot --> h_wgl2
    d_html --> h_boot
    d_pg --> h_boot
```

---

## 5. Settled Design Questions (`BIP093-Q1`–`BIP093-Q8`)

| Question        | Resolution                                                                                                                                                                                                                                                                                                                                                             | Settled By               |
|:----------------|:-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|:-------------------------|
| **`BIP093-Q1`** | Dedicated reusable standalone root Maven project (`babble-engine3d/`, like `babble-zstd/` and `babble-llm/`, wired into `--dogfood` CI) + separate showcase demo app (`examples/engine3d/`).                                                                                                                                                                           | `BIP093-D11`             |
| **`BIP093-Q2`** | Fixed ~8-pipeline built-in shader suite (PBR opaque/cutout/transparent, SkinnedPBR, `2048×2048` PCF shadow, skybox, unlit/particles, HDR ACES + 4× MSAA + HUD) in v1 for 100% WebGPU + WebGL2 parity, with `BIP092` compute storage bindings for dynamic particles/crowds/terrain.                                                                                     | `BIP093-D3`              |
| **`BIP093-Q3`** | Automatic zero-copy `(ptr, len)` marshaling of `LinearMemoryBuffer` parameters on `axiom wasm.*` imports in `WasmHostExports` (with `alive != 0` guard and zero raw pointer escape), plus `getF32LE`/`setF32LE` on `MemoryBuffer`.                                                                                                                                     | `BIP093-D4`              |
| **`BIP093-Q4`** | Profile scalar `f32` + `BIP089` linear specialization first; add `v128` `f32x4` `mat4MulBatch` / `cullAabbBatch` intrinsics in `BIP093-P5` only if CPU transform + cull time exceeds `1.5` ms on `10,000` dynamic entities.                                                                                                                                            | `BIP093-D6`              |
| **`BIP093-Q5`** | Main-thread default (minimum input lag, direct Pointer Lock/Gamepad/Audio, maximum browser & CI compatibility) + opt-in `OffscreenCanvas` Worker mode (`worker: true`, ticked from main-thread `rAF`, used by `examples/babblebabble`'s `playground-worker.js`).                                                                                                       | `BIP093-D7`              |
| **`BIP093-Q6`** | Lightweight 3D action/FPS/3rd-person playable demo (`examples/engine3d/`: PBR arena, `2048×2048` shadow, point lights, capsule/BVH controller, `.glb` character, `100,000` `BIP092` GPU particles, 3D audio) + editable `examples/babblebabble` playground preset.                                                                                                     | `BIP093-D11`             |
| **`BIP093-Q7`** | Ergonomic handle-based SoA `World` + generic `ComponentTable of T` for user gameplay state, 100% target-neutral behind `GfxHost` / `AudioHost` interfaces (browser Wasm + headless Node/JVM selftest in v1; future JVM `wgpu-native` desktop host plugs in without touching engine core).                                                                              | `BIP093-D5`, `BIP093-D9` |
| **`BIP093-Q8`** | Hard dependency on `BIP092`'s `WasmJsGlueGen` WebGPU runtime from `BIP093-P1` via its `{ device, queue, getEncoder, submitEncoder, resolveTensorBuf }` shared-device hook (reusable JS modules in `babble-engine3d/web/`, keeping `babble-backend-wasm` graphics-free), plus full spatial 3D Web Audio (`PannerNode`, `decodeAudioData`, looping BGM, procedural PCM). | `BIP093-D2`, `BIP093-D8` |

---

## 6. Staged Implementation Phases (`BIP093-P1`–`BIP093-P6`)

> **Prerequisites:** `BIP093-P1` and `BIP093-P2` have none left: `BIP089` and all of `BIP092` have landed. Landing [BIP108](../03-in-progress/bip108_multidimensional-arrays-and-slices.md) before `BIP093-P1` avoids migrating the engine's math code, because `BIP108` replaces the two-integer `slice`/`sliceLen` calls that `mat4.ba` would use.

| Phase           | Deliverables                                                                                                                                                | Key Modules / Files                                                                                                                                                                                                                                            | Exit Criteria                                                                                                                                                                                                                                                                                                                                                                                              |
|:----------------|:------------------------------------------------------------------------------------------------------------------------------------------------------------|:---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|:-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`BIP093-P1`** | **Linear-Memory Host Bridge, `babble-engine3d/` Scaffold, `math3d/` & Handle-Based SoA `World` (`BIP093-D4`, `BIP093-D5`, `BIP093-D9`)**                    | `std/atoms.ba` (`getF32LE`/`setF32LE`), `WasmHostExports` (`LinearMemoryBuffer` `(ptr, len)` marshaling), `babble-engine3d/pom.xml`, `math3d/{vec,mat4}.ba`, `ecs/{world,transform,component_table}.ba`, `render/host.ba`, `selftest.ba`                       | Zero-copy `LinearMemoryBuffer` host passing verified on Wasm; unboxed `Vec3`/`Quat`/`Aabb` verified via `.wat`; `10,000`-entity level-sorted hierarchy + `ComponentTable of T` passes offline `selftest.wasm` and JVM unit tests with zero steady-state allocations in the engine's loops; gzipped size of the core reported against §7.1.                                                                 |
| **`BIP093-P2`** | **Binary Command Buffer, Culling/Sorting, `BIP092` Shared-Device Hook & Dual WebGPU/WebGL2 Executors (`BIP093-D1`, `BIP093-D2`, `BIP093-D3`, `BIP093-D6`)** | `BIP092` `WasmJsGlueGen` extensions (host-requested features, device without JSPI), `render/{command_buf,cull_sort,renderer}.ba`, `assets/primitives.ba`, `platform/wasm_host.ba`, `babble-engine3d/web/babble-gfx-{host,webgpu,webgl2}.mjs`                   | Procedural PBR scene (`2048×2048` PCF shadow, point lights, instanced meshes, skybox, HDR `rgba16float` ACES tonemap, optional 4× MSAA, HUD) renders identically across `?backend=webgpu` and `?backend=webgl2` with `1` `submitFrame` call/frame and no JS allocation proportional to the number of entities or draws beyond the WebGPU objects a frame needs; headless Chrome CI green on both backends. |
| **`BIP093-P3`** | **Zero-Copy `BIP092` Compute→Render VRAM Interop (`BIP093-D2`)**                                                                                            | `gpuTensorBufferId` bridge, `CMD_BIND_TENSOR_STORAGE`, borrowed tensor binding, GPU compute particle renderer (`UNLIT_PARTICLE`)                                                                                                                               | `100,000` `BIP092` compute-stepped particles render directly from VRAM on the same `GPUCommandEncoder` with `0` CPU readbacks and `0` JSPI calls on WebGPU, and degrade cleanly to `dataArena` streaming on WebGL2.                                                                                                                                                                                        |
| **`BIP093-P4`** | **Pure-Babble glTF 2.0 (`.glb`), GPU Skeletal Skinning & Spatial 3D Web Audio (`BIP093-D8`)**                                                               | `assets/gltf.ba`, `SKINNED_PBR` WGSL + GLSL ES 3.00 shaders, animation clip sampler, host `createImageBitmap` async textures, 3D Web Audio (`PannerNode`, `decodeAudioData`, looping BGM, procedural PCM)                                                      | Pure-Babble `.glb` loader parses meshes, PBR materials, embedded textures, node hierarchies, and skeletal animations offline (synthetic `.glb` in `selftest.wasm`) and in browser; spatial 3D audio + BGM verified.                                                                                                                                                                                        |
| **`BIP093-P5`** | **Fixed-`60` Hz Capsule/BVH Physics, Opt-In `OffscreenCanvas` Worker & SIMD Profiling (`BIP093-D6`, `BIP093-D7`)**                                          | `physics/{bvh,collision}.ba`, fixed-`60` Hz accumulator + interpolation, `worker: true` `OffscreenCanvas` mode in `babble-gfx-host.mjs`, optional `v128` `mat4MulBatch`/`cullAabbBatch` intrinsics if `> 1.5` ms                                               | Deterministic capsule-vs-mesh sliding controller, raycast picking, and dynamic broadphase; `OffscreenCanvas` Worker mode green; `10,000` instanced meshes + physics stay `<= 2.0` ms Wasm CPU time per frame in Chromium.                                                                                                                                                                                  |
| **`BIP093-P6`** | **Playable `examples/engine3d/` Showcase, `babblebabble` Playground Preset, `BIP032` Audit & Docs (`BIP093-D11`)**                                          | `examples/engine3d/` standalone Maven app, `examples/babblebabble` preset (`OffscreenCanvas` in `playground-worker.js`), `smoke_browser_pages.mjs` dual-backend gate, `BIP032` lifetime/memory soundness checks, `README.md` / `ARCHITECTURE.md` / `AGENTS.md` | Full playable 3D browser showcase + playground preset; strict CSP (`FrontendJsHygieneTestCase`), `babble-maven-plugin:format-check`, offline `selftest.wasm`, and headless Chrome WebGPU + WebGL2 smoke tests all green in `--dogfood` CI.                                                                                                                                                                 |

---

## 7. Verification, Soundness (`BIP032`) & Performance Budgets

### 7.1 Target Performance Budgets (Desktop & Mid-Range Laptop Browser)

| Metric                                                                                        | Target                                                                                                                                                                                                                                                    |
|:----------------------------------------------------------------------------------------------|:----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Input-to-photon added latency from command buffer**                                         | **`0` frames** (synchronous `rAF` submit, same-thread execution)                                                                                                                                                                                          |
| **Wasm↔JS boundary calls per frame**                                                          | **`1`** (`stepAndRender` → `submitFrame`, excluding async load-time asset uploads)                                                                                                                                                                        |
| **Wasm CPU frame time (`5,000` visible objects, culling + radix sort + hierarchy + physics)** | **`<= 2.0` ms** (`-O2` Wasm32 + `BIP089` linear arenas)                                                                                                                                                                                                   |
| **`BIP092` GPU compute particles + PBR scene**                                                | **`100,000+` particles at `60`–`120` FPS** with **`0` B/frame** CPU↔GPU particle transfer                                                                                                                                                                 |
| **Per-frame steady-state heap allocations (WasmGC & JS)**                                     | **`0` B in Wasm engine loops** (all frame structs in `$mem_local` `LinearBumpArena`). Not counted: boxed `Vec3` returns in gameplay code (`BIP093-D5`), and the encoder, pass, texture-view and bind-group objects that WebGPU makes JS create each frame |
| **Compressed `.wasm` engine core footprint**                                                  | **`<= 100` KB gzipped** (`WasmModulePruner` strips unused stdlib/kernels). A program using only `std/sys` linear memory is already about `59` KB gzipped at `fdfff64`, so `BIP093-P1` measures what is left for the engine                                |

### 7.2 Soundness & Failure-Mode Controls

1. **`BIP092` buffer lifetime:** `CMD_BIND_TENSOR_STORAGE` carries only a `bufId`, resolved while `submitFrame(...)` runs. Because `bufId`s are never reused, a tensor released too early resolves to `null` and fails deterministically. Test a tensor released, and one stepped again, between recording and `submitFrame(...)`.
2. **`memory.grow` detachment safety (`BIP089-D7`):** Force `cmdArena`/`dataArena` growth mid-session in tests and assert both JS executors rebind `Int32Array`/`Float32Array` against the current `exports._babble_mem.buffer` before reading a single byte.
3. **Command-stream bounds validation:** JS validates `cmdPtr + cmdBytes <= mem.byteLength`, `dataPtr + dataBytes <= mem.byteLength`, and resource handle bounds before issuing WebGPU/WebGL calls so malformed streams fail deterministically.
4. **GPU context/device loss recovery:** Handle `device.lost` (WebGPU) and `webglcontextlost` (WebGL2) cleanly in `babble-gfx-host.mjs`, pausing the `rAF` loop and surfacing a clear diagnostic or re-uploading retained static resources from Babble.
5. **Strict CSP compliance (`BIP080`):** Zero `eval`, zero `new Function`, zero inline `<script>`/`<style>`, zero external CDN requests (`connect-src 'self'`), verified by `FrontendJsHygieneTestCase`.

---

## 8. Relationship to Other BIPs

- **Builds directly on & amends [BIP092](../04-implemented/bip092_gpu-compute-tensor-backend.md):** Takes a hard dependency on `BIP092`'s `WasmJsGlueGen` WebGPU runtime (`GPUDevice`, `GPUQueue`, `GPUCommandEncoder`), using its shared-device hook (`{ device, queue, getEncoder, submitEncoder, resolveTensorBuf }`) and adding `gpuTensorBufferId`, host-requested features and a device without JSPI, so `babble-engine3d/web/` delivers real-time 3D graphics and zero-copy `$GpuTensorStorage` Compute→Render interop that `BIP092-D13` deliberately kept out of scope.
- **Builds directly on & amends [BIP089](../04-implemented/bip089_wasm-hybrid-linear-memory-and-simd.md):** Uses `$mem_local`, `LinearMemoryBuffer`, `LinearBumpArena`, and `v128` SIMD for zero-GC frame arenas and SoA transform slabs, adding safe automatic zero-copy `LinearMemoryBuffer` `(ptr, len)` marshaling in `WasmHostExports` (`BIP093-D4`) and `f32`/`f64` LE accessors (`BIP051` amendment).
- **Follows [BIP080](../04-implemented/bip080_doom-wasm-and-playground.md):** Extends Babble's browser gaming showcase from software-rasterized 2.5D Doom (`35` Hz CPU framebuffer blit) to GPU-accelerated 3D rendering (`60`–`120` Hz WebGPU/WebGL2), reusing `BIP080`'s strict-CSP browser host, Web Audio SFX pattern, offline `selftest.wasm`, `examples/babblebabble` playground preset pattern, and headless Chrome CDP smoke tests.
- **Coordinates with [BIP061](../04-implemented/bip061_profile-guided-sroa-inlining-and-jvm-codegen.md), [BIP078](../04-implemented/bip078_slices-scoped-parallel-borrows-and-blas1.md), [BIP082](../04-implemented/bip082_type-safe-unboxed-flagsets.md), and [BIP072](../01-drafts/bip072_wasm-parallelism-on-workers.md):** Relies on `BIP061`'s `<= 6`-field `$u0` unboxed record parameters and `BIP078`'s scalarized `slice of float` for allocation-free 3D math, adopts `BIP082` `flagset of E` for component/layer masks once implemented, and keeps the pure-Babble engine core target-neutral for future `BIP092-I5` JVM `wgpu-native` desktop hosts.
