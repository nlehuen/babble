# BIP078: Zero-Copy Slices, Scoped Parallel Borrows & Specialization/BLAS-1 Kernels

|                   |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      |
|-------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 078                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| **Date**          | 2026-12-22                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
| **Status**        | Implemented (`BIP078-D1`–`BIP078-D5` settled; `BIP078-I1`–`BIP078-I5` implemented)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| **Depends on**    | 2×3 capabilities & `AliasHeap` ([bip053_unified-capabilities-alias-heap-and-typed-tree.md](bip053_unified-capabilities-alias-heap-and-typed-tree.md)), C2-aware HIR inlining ([bip063_jvm-c2-aware-hir-inlining.md](bip063_jvm-c2-aware-hir-inlining.md)), numerical ergonomics & `.at(idx)` ([bip077_numerical-ergonomics-codegen-and-stdlib.md](bip077_numerical-ergonomics-codegen-and-stdlib.md)), and the eleven-engine matrix ([bip067_eleven-engine-batest-matrix.md](bip067_eleven-engine-batest-matrix.md))                                                                                                                                                                 |
| **Amends**        | Verified structured parallelism ([bip043_parallelism.md](bip043_parallelism.md)) and standard library ([bip051_standard-library.md](bip051_standard-library.md))                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| **Scope**         | Eliminating defensive copies, per-worker allocations, sequential scatter loops, manual `(array, offset)` plumbing, and manual 4-way loop unrolling in parallel numerical and binary Babble (`babble-llm`, `examples/doom`, `babble-zstd`, `examples/raytracer`): implicit scoped `const borrowed` parallel captures for `borrowed fn threadsafe` callbacks, core unboxed 1-D `slice of T` (contextual keyword, including `BIP077-D6` LE/BE binary reads/writes on `slice of byte`), disjoint parallel `chunksMut` / `par.forEachChunkMut`, automatic `-O2` constant-argument function cloning, and canonical 4-way deterministic BLAS-1 `slice` intrinsics (`dot`, `axpy`, `scale`). |
| **Compatibility** | Purely additive. Only adds contextual `slice` (usable as an identifier like `io`); zero `borrow` or `inline` keywords. Preserves `BIP043` static DRF (extended in Lean 4 `ParallelDRF.lean`), `java.base`-only runtime, and bit-exact 11-engine parity (`BIP067`).                                                                                                                                                                                                                                                                                                                                                                                                                   |

---

## 1. Motivation

In [`babble-llm/src/main/babble/llm/model.ba`](../../../babble-llm/src/main/babble/llm/model.ba) (`BIP075`, `BIP076`), pure-Babble tiled FlashAttention GQA and parallel RoPE pay significant code-size and allocation overhead to bridge Babble's parallel safety rules:

1. **Defensive copies just to read in parallel:** `LayerKvCache.snapshotHeads()` clones every `kPages`/`vPages` list and copies every `kTails`/`vTails` array on every layer of every token, and `computeLayerAttention` copies `qRot` into `qCopy` + `freeze(qCopy)` purely to satisfy `Sync` inside `par.map`—even though neither `cache` nor `qRot` is mutated during the parallel join.
2. **Per-worker allocations + sequential scatter:** `computeLayerAttention`, `computePrefillAttention`, and `runPrefillBatch` RoPE each allocate one `array of float` per parallel task, `freeze(...)` it into a `list`, and then run nested sequential loops on the main thread to scatter results into `attnOutArr`, `attnMatBuf`, `qAll`, and `cache.kTails`/`vTails`.
3. **Manual `(array, baseOffset)` plumbing:** Helpers like `computeDecodePageTiled` and `computeDecodeGroupTiled` pass raw `(qRot, qGroupBase)` and `(outArr, outBase)` pairs because there is no zero-copy sub-array view. The same pattern recurs across [`examples/doom/`](../../../examples/doom/) (`wad/wad.ba`, `wad/assets.ba`, and `play/map.ba` pass `(data: array of byte, lumpOff: int, lumpSize: int)` triples and copy lumps via `copyLumpBytes`, while `render/bsp.ba` tracks `clipTopOff`/`clipBotOff` offsets into `clipPool`) and `babble-zstd`.
4. **Manual constant-mode duplication & 4-way unrolling:** RoPE rotation is copy-pasted 4× across `{interleaved, split-half} × {Q, K} × {decode, prefill}`, `computeDecodePageTiled` forks `if groupSize == 4` with 8 scalar accumulators, and inner `Q·K^T` / `P·V` loops manually unroll `d += 4` / `j += 4` with scalar tails so HotSpot C2 emits FMA.

---

## 2. Settled Design Decisions

### 2.1 `BIP078-D1`: Implicit Scoped `const borrowed` Parallel Captures

- Mark callback parameters of `std/parallel` combinators (`map`, `filter`, `reduce`, `forEach`, `fill`, `mapInPlace`, `forEachMut`, `forEachChunkMut`) as `borrowed` (non-escaping), and generalize `ParallelEffectAnalyzer` (`BIP043-D7`) to **any** structured parallel HOF taking a `borrowed fn threadsafe` callback:
  - Any locally accessible `mut` binding (e.g., `qRot: mut array of float`, or a local `mut LayerKvCache` whose fields hold `mut list`/`mut array` and `var count`) captured read-only by a `borrowed fn threadsafe` argument is temporarily demoted to **`const borrowed` (`Sync`)** for the lexical duration of the call, then restored to `mut` on return.
  - `AliasHeap` verifies that no alias reachable from any read-only capture is also passed mutably (or mutated via another argument) in the same parallel call, rejecting read-write data races statically with clear source spans.
- **Zero new syntax** (`Babble.g4`, `babblebabble`, and Lean 4 parsers stay unchanged). Mechanize the scoped `const borrowed` callback rule in `formal/BabbleFormal/ParallelDRF.lean` (`BIP046-I4`).

### 2.2 `BIP078-D2`: Core Built-In `slice of T` (Contextual Keyword)

- Add **`slice of T`** as a first-class core borrowed view type alongside `array of T`:
  - **Contextual keyword:** `slice` remains valid as an identifier and member name (just like `io`, `BIP051-D13`), avoiding any collision with `tensor.slice(...)` or local variables named `slice` (e.g. `nn.ba`).
  - **Always `borrowed` (non-escaping):** `slice of T` (`const borrowed slice of T`) and `mut slice of T` (`mut borrowed slice of T`) can be passed as parameters and held in locals, but never stored in heap fields, collections, or escaping returns (use `.toArray()` to materialize an owned `mut unique array of T`).
  - **Unboxed for all 11 core scalars:** Compiles without primitive boxing (`float[]`/`byte[]`/`int[]` + `offset` + `len`), scalarized by `BIP061` SROA into register-resident JVM locals / WasmGC locals in hot loops.
  - **Core API:**
    - Creation from `array` or `slice`: `arr.slice(start..<end)`, `arr.asSlice()`, `arr.sliceMut(start..<end)`, `arr.splitAt(mid)`, `arr.splitAtMut(mid)` ([BIP108](bip108_multidimensional-arrays-and-slices.md) replaced the former two-integer calls with ranges).
    - Access: `.size()`, `.at(i)` (read, assign, compound assign per `BIP077-D4`), `.fill(val)`, overlap-safe `.copyTo(dst)`, `.equals(other)`, `.mismatch(other)`, `.toArray()`, plus `BIP077-D6`'s power-of-two direct LE/BE binary read/write methods (`getU8`, `getI16LE`/`getU16LE`, `getI32LE`, `getI64LE`, `getF32LE`, `getF64LE`, `set*LE`/`BE`) on `slice of byte`. *(Non-power-of-two 24-bit `U24` helpers live on `std/binary`'s `ByteBuf`/`BinaryReader` in [BIP083](bip083_stdlib-ergonomics-and-dogfood-lifting.md).)*
    - Bounds are validated once on slice construction (`0 <= start <= end <= len`).

### 2.3 `BIP078-D3`: Disjoint Parallel Slice Writes (`par.forEachChunkMut`)

- Add `std/parallel.forEachChunkMut` (and `arr.chunksMut(chunkSize)` for sequential/parallel iteration):

  ```babble
  # Direct parallel write into disjoint regions of attnOutArr — zero snapshotHeads(), zero qCopy, zero scatter:
  par.forEachChunkMut(attnOutArr, groupElems, fn threadsafe (kh: int, outSlice: mut slice of float): void -> (
      computeDecodeGroupTiled(
          qRot.slice(kh * groupElems..<(kh + 1) * groupElems),
          cache.kPages.at(kh),
          cache.vPages.at(kh),
          cache.kTails.at(kh),
          cache.vTails.at(kh),
          tailStart, startPos, endPos, groupSize, hDim, scale,
          outSlice
      )
  ))
  ```
- Each worker receives a disjoint `mut borrowed slice of T` covering `[chunkIdx * chunkSize ..< min((chunkIdx + 1) * chunkSize, dst.size()))`. Because `dst` is `mut unique` (or exclusively borrowed for the call) and the slices are provably non-overlapping, `ParallelEffectAnalyzer` certifies DRF statically.
- Combined with `BIP078-D1`, `par.forEachMut(cache.kTails, ...)` and `par.forEachChunkMut(qAll, ...)` allow RoPE rotation to write directly into `cache.kTails`/`vTails` and `qAll` in parallel with zero intermediate `ropeSlices` arrays.

### 2.4 `BIP078-D4`: Automatic `-O2` Constant-Argument Function Cloning

- Rather than adding an `inline fn` keyword or type-level `const` value parameters, add a bounded **`-O2` constant-argument specialization pass** (`HirConstClonePass`) ahead of `InlinePass`:
  - When a direct Babble call passes a constant `bool` or `int` argument whose parameter directly controls an `if` or `match` condition inside a small/medium callee (e.g., `rotateHead(..., true)` vs `rotateHead(..., false)`, or `computeDecodePageTiled(..., 4)`), clone a specialized callee (`rotateHead$c4_true`), let `HirSccpPass`/`HirConstFolder` prune the dead branch, and leave the specialized callee compact enough to stay under `BIP063-D6`'s `300 B` HotSpot C2 `FreqInlineSize` budget.
  - Strictly bounded clone cap per callee (e.g., max 4 clones, only when branch elimination shrinks HIR node count) to guarantee zero code-size blowup.
  - Zero new syntax and 100% semantically transparent across all 11 engines (`BIP067`).

### 2.5 `BIP078-D5`: Canonical 4-Way Deterministic BLAS-1 `slice` Primitives

- Add portable BLAS-1 operations on `slice of float` / `slice of double` (and `array` via `.asSlice()`):
  - `a.dot(b: slice of float): float`
  - `dst.scale(alpha: float): void` (on `mut slice of float`)
  - `dst.axpy(alpha: float, x: slice of float): void` (on `mut slice of float`)
- **Cross-engine IEEE-754 parity contract (`BIP029`/`BIP032`/`BIP067`):** `dot` uses a fixed canonical 4-way unrolled accumulation order (`((s0 + s1) + (s2 + s3))` + scalar tail) identically across `Interpreter`, JVM (`CpuFloatKernels`), and WebAssembly 3.0 (`BIP073`), guaranteeing bit-exact results across all 11 engines while breaking the loop-carried `fadd` dependency for HotSpot C2 AVX-512/AVX2 FMA auto-vectorization.
- Length mismatches throw `IndexOutOfBoundsException` / `IllegalArgumentException` consistently across all modes before writing.

---

## 3. Implementation Phases

```mermaid
flowchart LR
    I1["BIP078-I1: Scoped const borrowed Parallel Captures\n& Lean 4 ParallelDRF Proof (D1)"] --> I4["BIP078-I4: Zero-Copy babble-llm\n& examples/doom Refactor"]
    I2["BIP078-I2: Core slice of T, SROA &\npar.forEachChunkMut (D2, D3)"] --> I3["BIP078-I3: Automatic -O2 Const-Arg Cloning\n& Canonical 4-Way BLAS-1 Ops (D4, D5)"]
    I3 --> I4
    I4 --> I5["BIP078-I5: Slice equals/mismatch,\nnemochonk.ba & babble-zstd Slice Adoption"]
```

- **`BIP078-I1` — Scoped `const borrowed` parallel captures (`BIP078-D1`):** Add `borrowed` callback parameter annotations on `std/parallel`, generalize `ParallelEffectAnalyzer` + `AliasHeap` non-aliasing conflict checks, extend `formal/BabbleFormal/ParallelDRF.lean` (zero `sorry`), and add positive + adversarial `BIP032` DRF `.batest.md` suites.
- **`BIP078-I2` — Core `slice of T` & `par.forEachChunkMut` (`BIP078-D2`, `BIP078-D3`):** Implement contextual `slice` in `Babble.g4`/`babblebabble`/Lean 4, `Type.Slice`, `AliasHeap` sub-view borrowing, SROA scalarization, JVM + WasmGC lowering, `chunksMut`/`splitAtMut`, and `std/parallel.forEachChunkMut`.
- **`BIP078-I3` — Automatic `-O2` const-arg cloning & BLAS-1 intrinsics (`BIP078-D4`, `BIP078-D5`):** Implement bounded `HirConstClonePass` (`hir`/`jvm`/`wat` goldens) and canonical 4-way `dot`/`scale`/`axpy` across `Interpreter`, `CpuFloatKernels`, and Wasm.
- **`BIP078-I4` — Dogfood `babble-llm` & `examples/doom` benchmarks:** Retire `LayerKvCache.snapshotHeads()`, `qCopy`, per-worker attention/RoPE allocations, sequential scatter loops, 4× RoPE duplication, and manual 4-way unrolling in `babble-llm/`, and adopt `slice of byte` WAD lump views + `mut slice of short` clip-pool slices in `examples/doom/`.
- **`BIP078-I5` — Slice `equals`/`mismatch`, overlap-safe `copyTo`, `nemochonk.ba` & `babble-zstd` adoption (`BIP078-D2`):** Add overlap-safe `slice.copyTo`, `slice.equals`/`mismatch`, retire `nemochonk.ba`'s `prevStates` defensive clones, and adopt `slice of byte` views across `babble-zstd/` (`decode.ba`, `encode.ba`, `lz77.ba`, `fse.ba`, `huff.ba`, `seq.ba`).
