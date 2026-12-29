# BIP108: Multi-Dimensional Arrays, Strided Slices, and Dense Tensor Subtyping

|                   |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      |
|-------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 108                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| **Date**          | 2026-12-28                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
| **Status**        | Partially implemented (`BIP108-D1`–`BIP108-D14` settled; `BIP108-Q1`–`BIP108-Q8` resolved; `BIP108-P1`, `BIP108-I2`, `BIP108-P3`–`BIP108-P5` planned)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                |
| **Depends on**    | `array of T` ([bip020_array-types.md](../04-implemented/bip020_array-types.md)), core tensors & dimensional safety ([bip033_tensors.md](../04-implemented/bip033_tensors.md)), verified structured parallelism ([bip043_parallelism.md](../04-implemented/bip043_parallelism.md)), scalar bounds ([bip047_scalar-bounds.md](../04-implemented/bip047_scalar-bounds.md)), 2×3 reference capabilities & `AliasHeap` ([bip053_unified-capabilities-alias-heap-and-typed-tree.md](../04-implemented/bip053_unified-capabilities-alias-heap-and-typed-tree.md)), SROA ([bip061_profile-guided-sroa-inlining-and-jvm-codegen.md](../04-implemented/bip061_profile-guided-sroa-inlining-and-jvm-codegen.md)), borrowed 1-D slices & BLAS-1 ([bip078_slices-scoped-parallel-borrows-and-blas1.md](../04-implemented/bip078_slices-scoped-parallel-borrows-and-blas1.md)), path-dependent dimensions ([bip079_existential-dim-packing-for-records.md](../04-implemented/bip079_existential-dim-packing-for-records.md)), compute GPU tensor backend ([bip092_gpu-compute-tensor-backend.md](../04-implemented/bip092_gpu-compute-tensor-backend.md)), `nothrow` bounds refinement ([bip096_exception-aware-optimizations-and-nothrow-inference.md](../04-implemented/bip096_exception-aware-optimizations-and-nothrow-inference.md)), contextual built-in names ([bip102_contextual-collection-keywords.md](../04-implemented/bip102_contextual-collection-keywords.md)), and open vs. closed built-in types ([bip106_open-collection-interfaces.md](../04-implemented/bip106_open-collection-interfaces.md)) |
| **Amends**        | `array of T` ([bip020_array-types.md](../04-implemented/bip020_array-types.md)), `tensor` factories & slicing ([bip033_tensors.md](../04-implemented/bip033_tensors.md), [bip077_numerical-ergonomics-codegen-and-stdlib.md](../04-implemented/bip077_numerical-ergonomics-codegen-and-stdlib.md)), and `slice of T` ([bip078_slices-scoped-parallel-borrows-and-blas1.md](../04-implemented/bip078_slices-scoped-parallel-borrows-and-blas1.md)); delivers the shaped slices and arrays deferred by `BIP079-D5` ([bip079_existential-dim-packing-for-records.md](../04-implemented/bip079_existential-dim-packing-for-records.md))                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| **Scope**         | Generalizing `array` and `slice` to rank $R \ge 1$ shapes (`array of (T, Shape...)`, `slice of (T, Shape...)`) with zero grammar changes; positive injective strides (`stride > 0`, `mdspan`) across 1-D and N-D slices; unified `.at(i0, ...)` scalar access (with compile-time `E0239` rejection on provably out-of-bounds static axes and `nothrow` check elision) and range/`_`/`int` `.slice[Mut](...)` views; zero-allocation deterministic 2-D BLAS-2/3 (`gemv`, `ger`, `gemm`) on `mut slice`; verified parallel 1..3-buffer `par.forEachSliceMut` and `par.forEachTileMut`; and two-way zero-copy integration with closed `tensor` (`const array`/`slice` of `DType <: tensor` slot coercion, `tensor.asSlice()`, `tensor.copyTo(mutSlice)`, and shaped `tensor.toArray()`), retiring manual `.fromUnique`/`.fromArray` and 2-int `slice`/`sliceLen` overloads outright.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |
| **Compatibility** | Breaking cleanup migrated in-repo in the same change (`AGENTS.md`): retires `(tensor of ...).fromUnique`, `(tensor of ...).fromArray`, 2-int `slice[Mut](start, end)`, `sliceLen[Mut](start, len)`, 3-arg `tensor.slice(axis, start, end)`, and `tensor.index(axis, i)`; promotes `tensor.toArray()` to return a shaped N-D `array`; and rejects provably out-of-bounds constant indices on static shapes with `E0239`. `array of T` (`array of (T, dyn)`), `slice of T` (`slice of (T, dyn)`), and jagged 1-arg `array of (array of T)` (`T[][]`) remain 100% compatible.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |

---

## 1. Motivation

Babble currently splits homogeneous contiguous memory across three closed built-in types (`BIP106-D1`) whose dimensional and capability axes do not line up:

|                Type                 |      Rank & Shape Today      |           Capabilities (`BIP053`)           |         Element Types          |                              Physical Backings                               |
|-------------------------------------|------------------------------|---------------------------------------------|--------------------------------|------------------------------------------------------------------------------|
| `array of T` (`BIP020`, `BIP077`)   | Strictly 1-D (`dyn` length)  | Full 2×3 (`mut` & `const`)                  | Any reifiable Babble type `T`  | Raw `T[]` (JVM) / WasmGC array                                               |
| `slice of T` (`BIP078`)             | Strictly 1-D (`stride == 1`) | `mut borrowed` & `const borrowed`           | Any Babble type `T`            | `(backing, offset, len)` (SROA to 3 registers)                               |
| `tensor of (DType, ...)` (`BIP033`) | $0$-D..$R$-D (`TensorShape`) | `const`-only (`unique`/`borrowed`/`shared`) | 9 numerical/bool `DType`s only | `DENSE_ARRAY`, strided/0-stride view, `mmap`/quantized GGML, `BIP092` WebGPU |

Because `tensor` is immutable (required for `0`-stride broadcasts, read-only block-quantized `Q4_K`/`MXFP4` `mmap` weights, lazy `BIP092` VRAM buffers, `-O2` `BIP085` E-graph rewrites, and functional autograd) while `array` and `slice` are 1-D only (and `array of (array of T)` is a jagged array of heap pointers `T[][]`), real Babble programs hit five recurring friction points:

1. **Manual `y * width + x` flattening of mutable grids.** `examples/doom/render/framebuffer.ba` (`pixels: array of byte (this.width * this.height)`), `examples/raytracer/scenes/fractal_terrain.ba` (`heights: array of double (stride * stride)`), and `babble-llm` (`kvcache.ba`, `model.ba`, `attention.ba`, `gpu_attn.ba`, `nemochonk.ba`) flatten 2-D..4-D buffers into 1-D arrays with unchecked manual offset arithmetic (`((mStart + mLocal) * nHeads + h0) * hDim + g * hDim`).
2. **Hand-rolled `(buf, base, stride)` column parameters.** Because 1-D `slice` is restricted to `stride == 1`, `babble-llm/src/main/babble/llm/attention.ba` (`accumulatePvRow`) passes `(scores, scoreBase, scoreStride)` manually to read either a row (`scoreStride = 1`) or a column (`scoreStride = wTotal`), and `nemochonk.ba` (`conv1dChannelBatch`) passes `(dst, dstStride, dstCol)` manually to write a column of `qSeq`/`kSeq`/`vSeq`.
3. **Ceremonial and copying `array` $\leftrightarrow$ `tensor` bridges.** After filling a mutable buffer, `babble-llm` repeats dimensions three times to wrap it via `(tensor of (float, nHeads * hDim, B)).fromUnique(move(attnMatBuf), nHeads * hDim, batch)`, calls copying `.fromArray(topIdx, topK)` in `nemochonk.ba` (`runMoeStep`) just to pass an existing `const shared` array to `matmulIndexed`, and allocates `.toArray()` copies or runs scalar `.get(...)` loops whenever reading dense CPU `matmul` outputs back into imperative `slice` kernels.
4. **Packed multi-array buffers for single-destination parallel loops.** Because `std/parallel.forEachChunkMut` accepts only one `mut` destination, `model.ba` (`runPrefillLayer`) packs K and V into `kvByTok = array of float (batch * 2 * kvTokElems)` and scatters them sequentially, while `nemochonk.ba` (`runGdpHeadBatch`) packs three differently shaped matrices into `res = array of float (outLen + stateLen + convLen)` per worker only to allocate `2 * h` `.toArray()` copies on the main thread.
5. **250+ lines of hand-unrolled tile matrix loops.** Inner CPU FlashAttention (`attention.ba`) and Gated DeltaProduct recurrence (`nemochonk.ba`) tiles cannot call `tensor.matmul` without allocating thousands of temporary `Tensor`s per token, forcing authors to hand-write 4-way/6-way register-unrolled GEMV/GEMM/outer-product loops.

### 1.1 The unifying insight: `array` and `slice` as dense host-memory tensor implementations

At runtime (`TensorStorage.java`), a `tensor` is an immutable N-D value backed by one of four closed storage representations: dense contiguous host arrays (`DENSE_ARRAY`), strided views (including `0`-stride broadcasts), read-only `mmap`/quantized blocks, or `BIP092` GPU buffers. Only dense, unquantized, non-broadcasted host memory guarantees 1-to-1 addressable slots for in-place mutation and arbitrary Babble reference elements.

Generalizing **`array of (T, Shape...)`** (owned contiguous row-major host RAM) and **`slice of (T, Shape...)`** (borrowed positive-strided host RAM view, `mdspan`) makes `array` and `slice` the concrete mutable/host implementations of N-D grids—coercing **zero-copy into `tensor`** whenever `T` is a `DType` and the target slot is `const`, and borrowing **zero-copy back from dense host `tensor`s** via `t.asSlice()`:

```mermaid
flowchart TB
    ARR["array of (T, Shape...)\nOwned contiguous row-major RAM (rank >= 1)\nCapabilities: full 2x3 (mut & const)\nElements: any reifiable T"]
    SLI["slice of (T, Shape...)\nBorrowed positive-strided RAM view (rank >= 1, stride > 0)\nCapabilities: mut borrowed & const borrowed\nElements: any T (1-to-1 injective coordinates)"]
    TEN["tensor of (DType, Shape...)\nClosed immutable N-D algebra & fused kernels (rank >= 0)\nCapabilities: const unique | const borrowed | const shared\nBackings: dense array | strided/0-stride view | mmap/quantized | BIP092 GPU"]

    ARR -- ".asSlice[Mut]() / .slice[Mut](...)\nO(1) zero-copy borrow" --> SLI
    ARR -- "T in DType & const slot\nO(1) zero-copy coercion (unique/borrowed/shared)" --> TEN
    SLI -- "T in DType & const borrowed slot\nO(1) zero-copy coercion" --> TEN
    TEN -- ".asSlice(): slice? (O(1) when dense RAM)\n.copyTo(mutSlice) / .toArray() (shaped)" --> SLI
    TEN -- ".toArray()\nshaped dense copy / dequantize" --> ARR
```

### 1.2 Before and after in Babble

```babble
# 1. Doom 2-D framebuffer with path-dependent dims & 2-D sub-box fill
export def Framebuffer = class (def width: dim, def height: dim) (
    def pixels = array of byte (this.height, this.width)   # mut unique array of (byte, this.height, this.width)

    def setPixel = fn mut (x: int, y: int, c: byte): void -> (
        if x >= 0 and x < this.width and y >= 0 and y < this.height then (
            this.pixels.at(y, x) = c
        )
    )

    def fillRect = fn mut (x0: int, y0: int, x1: int, y1: int, c: byte): void -> (
        this.pixels.sliceMut(y0..<y1, x0..<x1).fill(c)
    )
)

# 2. Unified RoPE (GGML interleaved [half, 2] vs. NEOX split-half [2, half]^T) in one loop
def rotateHead = fn threadsafe (
    dst: mut slice of float,
    cos: slice of float,
    sin: slice of float,
    interleaved: bool,
): void -> (
    def half = cos.size()
    def pairs: mut slice of (float, dyn, 2) = if interleaved then (
        dst.reshapeViewMut of (half, 2) ()
    ) else (
        dst.reshapeViewMut of (2, half) ().transposeMut()
    )
    for i in 0..<half do (
        def cs = cos.at(i); def sn = sin.at(i)
        def x0 = pairs.at(i, 0); def x1 = pairs.at(i, 1)
        pairs.at(i, 0) = x0 * cs - x1 * sn
        pairs.at(i, 1) = x0 * sn + x1 * cs
    )
)

# 3. babble-llm batched prefill & zero-alloc FlashAttention tile
def xBuf = array of float (dModel, batch)                  # mut unique array of (float, dModel, batch)
for m in 0..<batch do (
    # Dequantize row directly into strided column m of xBuf (zero intermediate row tensor!)
    model.tokenEmbd.slice(tokenIds.at(m), _).copyTo(xBuf.sliceMut(_, m))
)
var xMat: unique tensor of (float, dModel, batch) = freeze(xBuf)   # O(1) zero-copy, zero .fromUnique!

# Inside FlashAttention tile (zero heap allocation per tile, bit-exact across all 11 engines):
scoresTile.gemm(scale, qGroup, kTile.transpose(), 0.0f)
accTile.gemm(1.0f, scoresTile, vTile, alpha)
```

---

## 2. Settled Design Decisions

### 2.1 `BIP108-D1`: Unified `TensorShape` on `array` and `slice` (Zero Grammar Changes)

- Extend `Type.Array(Type element, TensorShape shape, Capability elementCapability)` and `Type.Slice(Type element, TensorShape shape, Capability elementCapability)` to carry the same `TensorShape` model as `Type.Tensor` (`BIP033`, `BIP079`):
  - Supports static integer constants (`4`, `768`), `0`-extent axes (`array of (float, 0, hDim)`), symbolic `N: dim` parameters, path-dependent `DimExpr.Path` (`this.width`, `cfg.hiddenDim`), algebraic `DimExpr` (`H * K`, `N + 1`), dynamic `dyn` / `dyn...`, rank-polymorphic `S: shape` spreads (`S...`), and optional nominal axis labels (`row: H, col: W`).
  - **Zero grammar or lexer changes:** `docs/GRAMMAR.md`'s existing `simpleType ::= typeAtom ... ('of' typeArgs)?` rule and `BIP102`'s contextual built-in identifier resolution parse `array of (T, D0, D1, ...)` and `slice of (T, D0, D1, ...)` identically to `tensor of (DType, ...)`.
- **Rank $\ge 1$ invariant & 1-D compatibility:**
  - `array` and `slice` always have **rank $R \ge 1$** (`0`-D scalar `tensor of float` remains `tensor`-only; a shape variable `S: shape` appearing as the sole shape in `array of (T, S...)` or `slice of (T, S...)` unifies only with shapes of rank $\ge 1$).
  - Single-argument `array of T` is exact syntactic sugar for `array of (T, dyn)`, and `slice of T` is exact syntactic sugar for `slice of (T, dyn)`.
  - Single-argument `array of (array of T)` has one type argument (`T = array of T`) and remains a **1-D jagged array of 1-D arrays** (`T[][]` on JVM) for Java interop (`BIP020-D5`), whereas `array of (T, M, N)` has three arguments and is a contiguous row-major 2-D array.
- **Shape variance vs. element variance:**
  - Because an `array` or `slice`'s dimensions are immutable metadata fixed at creation (`BIP020-D7`), **shape dimensions widen covariantly (`4 <: dyn`, `this.width <: dyn`) even under `mut` capabilities** (`mut array of (byte, 200, 320) <: mut array of (byte, dyn, dyn)`), while element type `T` retains `BIP020-D8` invariance under `mut` and covariance under `const borrowed` / exact-store reference arrays.

### 2.2 `BIP108-D2`: Closed `tensor` With Two-Way Zero-Copy `array` / `slice` Integration

- **`tensor`, `array`, and `slice` remain closed built-in types (`BIP106-D1`):** Keeping `tensor`'s storage set compiler-known (`DENSE_ARRAY`, strided/broadcast view, `mmap`/quantized, `BIP092` GPU) preserves unconditional `-O2` `BIP085`/`BIP087`/`BIP090` E-graph algebraic and fusion rewrites without untrusted-implementation runtime guards.
- **Forward direction — Slot-coercion subtyping (`const array`/`slice` of `DType <: tensor`):**
  - Whenever `T` is one of the 9 tensor `DType`s (`byte`, `short`, `int`, `long`, `float16`, `bfloat16`, `float`, `double`, `bool`) and `S1` subtypes `S2` in `TensorTypeAlgebra`, `TypeAlgebra` relates `array of (T, S1)` and `slice of (T, S1)` to `tensor of (T, S2)` via zero-copy `Coercion` (analogous to `int <: double`):
    - **`const unique array of (T, S1)` $\implies$ `const unique tensor of (T, S2)`:** `freeze(buf)` on a `mut unique array` coerces in $O(1)$ zero-copy to `const unique tensor`, preserving `AliasHeap` uniqueness for `FbipReusePass` in-place buffer reuse.
    - **`const shared array of (T, S1)` $\implies$ `const shared tensor of (T, S2)`:** `Send & Sync` zero-copy coercion.
    - **Any `array of (T, S1)` or `slice of (T, S1)` (including `mut`) at a `const borrowed tensor of (T, S2)` slot or mixed `tensor` binary operator (`t + arr`, `w.matmul(slice)`):** borrows the underlying buffer in $O(1)$ zero-copy as a `const borrowed tensor`. `AliasHeap` and `BorrowLiveness` link the resulting `tensor` view to the source array's region so the backing array cannot be mutated, moved, or frozen while the borrow is live.
  - **Clean separation on untyped `array`/`slice` expressions:** Bare `a + b` on two `array`/`slice` operands is **not** implicitly lifted to `tensor` addition, and runtime `(a as any) is tensor` tests runtime `Tensor` instances rather than raw `float[]` or `Slice` (`x as tensor of (...)` remains rejected on `any` unless `x` is a `Tensor`, while typed coercion `def t: tensor of (float, 4) = a` converts statically).
- **Reverse direction — Zero-copy `t.asSlice()` & shaped `t.copyTo(mutSlice)`:**
  - **`t.asSlice(): slice? of (DType, Shape...)`** (`pure nothrow`): returns an $O(1)$ zero-copy `const borrowed slice` (tracked by `BorrowLiveness` against `t`) whenever `t` is backed by unquantized host `DENSE_ARRAY` storage with strictly positive strides (`stride > 0`, i.e., no `0`-stride broadcast axes, no quantized `mmap`, and not solely GPU-resident), and `null` otherwise.
  - **`t.copyTo(dst: mut slice of (DType, Shape...))`** (`pure` mutating `dst`): validates matching runtime shape and copies, dequantizes (`Q4_K`..`MXFP4`), or reads back (`BIP092` GPU) `t` directly into any contiguous or strided `mut slice` (or `mut array` coerced to `mut slice`), streaming row-by-row with zero intermediate heap allocation.

### 2.3 `BIP108-D3`: Physical Runtime Representation, Zero-Wrapper Rank-1 Invariant & Outright Factory Cleanup

- **Rank-1 `array of (T, D0)` (`array of T` when `D0 = dyn`):**
  - Remains a **raw zero-wrapper JVM `T[]` (`int[]`, `byte[]`, `Point[]`) and raw WasmGC array** (`BIP020-D5`), preserving zero-overhead Java FFI and `BIP073`/`BIP104` Wasm `Uint8Array` host transfers. `D0` erases at runtime (checked at `is`/`as` boundaries via `arr.length == d0`).
  - Coercing a rank-1 `array` (or any `slice`) to `tensor` wraps `(backing, offset, shape, strides)` in a `Tensor` header (`StorageFormat.DENSE_ARRAY`), elided at `-O2` when consumed locally by `TensorOptPass`.
- **Rank $\ge 2$ `array of (T, D0, D1, ...)`:**
  - Backed by a single flat row-major `T[]` of length $\prod_{k=0}^{R-1} D_k$ ($\le \texttt{Integer.MAX\_VALUE}$, checked with `Math.multiplyExact`).
  - **Shared `Tensor` representation for `DType` elements:** On JVM (`org.babblelang.runtime.tensor.Tensor` with `StorageFormat.DENSE_ARRAY`, `offset = 0`, `contiguous = true`, `isView = false`) and WasmGC (`$Tensor`), rank $\ge 2$ `array of (DType, ...)` uses the **exact same runtime object** as a dense contiguous `Tensor`. Coercing a rank $\ge 2$ `const array of (DType, ...)` to `tensor` is an **$O(1)$ zero-allocation pointer identity**.
  - **Non-`DType` elements (`char`, `string`, nominal `record`/`class`/`interface`/`enum`, `flagset`, `tuple`, `T?`):** Uses a `java.base`-only `NdArray` (`Object[]` / `char[]` / primitive flagset backing + `int[] shape` + `ArraySupport` interpreter element-class check) on JVM and `$NdArray` on WasmGC.
- **Shaped materialization & outright retirement of `.fromUnique` / `.fromArray`:**
  - **`t.toArray()`** (on rank $R \ge 1$ `tensor`), **`s.toArray()`** (on rank-$R$ `slice`), and **0-arg `arr.copyOf()`** (on rank-$R$ `array`) all return **`mut unique array of (T, Shape...)`** preserving the receiver's static `TensorShape` (for a flat 1-D copy of an N-D tensor or array, write `t.flatten().toArray()` or `arr.flattenView().toArray()`; 1-arg `arr.copyOf(newLen)` remains rank-1 resize).
  - Retire `(tensor of ...).fromUnique(...)` and `(tensor of ...).fromArray(...)` outright across the monorepo in favor of `freeze(arr)`, direct `const borrowed` coercion, and `arr.copyOf()`.

### 2.4 `BIP108-D4`: Positive Injective Strided `slice of (T, Shape...)` (`mdspan`)

- Generalize `slice` across all ranks $R \ge 1$ to a borrowed view with **strictly positive strides (`stride_k >= 1` for every axis $k$)** (`0`-stride `broadcast` views belong exclusively to `const tensor`, and negative strides / `.reversed()` ranges are rejected).
- **Strict coordinate injectivity & monotone addressing:** Every `slice` is derived from a dense `array` (or parent `slice`) solely through sub-range slicing (`lo..hi`, `lo..<hi`, positive `.step(k)`), single-index cross-sections, distinct-axis permutations (`transpose` / `permute`), and contiguous `reshapeView` / `flattenView`. Consequently:
  1. Distinct valid index tuples $(i_0, \dots, i_{R-1}) \ne (j_0, \dots, j_{R-1})$ **always** map to distinct backing slots (`mut slice` never self-aliases).
  2. Backing offsets are monotone non-decreasing (`offset + sum(i_k * stride_k) >= offset`), matching `Tensor.java` (`step > 0`) and `BIP092` WGSL shaders so every `DType` `slice` coerces to `tensor` in $O(1)$ zero-copy.
- **Unboxed 1-D specialization & N-D `NdSlice`:**
  - Rank-1 `slice` uses a flat 4-field `Slice(Object backing, int offset, int length, int stride)` (zero heap `int[]` allocation even when boxed across non-inlined calls).
  - Rank $\ge 2$ `slice` uses `NdSlice(Object backing, int offset, int[] shape, int[] strides, boolean contiguous)` (scalarized to registers locally by SROA, §2.12).
- **Contiguity queries & bulk operations:**
  - `s.isContiguous(): bool` (`pure nothrow`): `true` when `length <= 1 || stride == 1` (1-D) or row-major contiguous (`strides[R - 1] == 1` and `strides[k] == shape[k + 1] * strides[k + 1]`).
  - `fill(v)`, shape-checked `copyTo(dst: mut slice of (T, Shape...))` (overlap-safe when sharing the same backing array; vectorizes innermost `stride == 1` spans via `System.arraycopy` / Wasm `memory.copy`), `equals`, and `mismatch` (1-D) work uniformly across arbitrary positive strides.
  - Multi-byte LE/BE binary codecs on 1-D `slice of byte` (`getI16LE`..`setF64BE`) require `stride == 1` (check folded away whenever SROA proves `stride == 1`; throws `IllegalArgumentException` on strided `stride > 1` byte slices, while 1-byte `getU8(i)` works for any stride).

### 2.5 `BIP108-D5`: N-D Array Factories, Automatic Shape Synthesis & Literal Forms

- **Dimension-allocated factories with automatic static/path shape synthesis:**
  - `array of T (d0, ..., d_{R-1})` (zero-filled; rejected when `T` is a non-null reference type or bounded scalar excluding `0`), `array of T (d0, ..., d_{R-1}, init: v)`, and `array of T (d0, ..., d_{R-1}, fn (i0: int, ..., i_{R-1}: int): shared T -> (...))` (`calling f`) allocate a rank-$R$ `mut unique array`.
  - When an argument `d_k` extracts to a constant literal or stable `BIP079` `DimExpr.Path` (`dModel`, `this.width`), the synthesized return type records that static/path dimension (`array of float (dModel, batch)` $\implies$ `mut unique array of (float, dModel, batch)`), widening automatically to `dyn` on unannotated `var` bindings and heterogeneous branch joins (`BIP079-D3`).
  - **Zero-argument static-shape allocation:** When every axis in `Shape...` is statically constant or path-known (`(array of (float, 3, 4))()`, `(array of (byte, this.height, this.width))()`, with optional `init: v` or index-tabulator callback), runtime dimension arguments are omitted and reified automatically by `DependentDimLowering`.
- **Literal factories & 1-D `match` rule:**
  - **Flat shape-checked `.of(...)`:** `(array of int).of(1, 2, 3)` synthesizes `mut unique array of (int, 3)`; `(array of (T, D0, ...)).of(v0, ...)` checks element count against $\prod D_k$ at compile time when all axes are constant (`E0240` on mismatch) and at runtime otherwise.
  - **Stacked row literal `array.rows(...)` / `(array of T).rows(...)`:** `array.rows(r0, r1, ...)` accepts $M \ge 1$ arguments of rank-$K$ `array` or `slice` with matching shape `(D1, ..., D_K)` (checked statically when constant, or at runtime) and allocates a single contiguous rank-$(K + 1)$ `mut unique array of (T, M, D1, ..., D_K)` (with `-O1`/`-O2` fusing inline `array.rows(array.of(1, 2, 3), array.of(4, 5, 6))` directly into a flat 6-element store sequence with zero intermediate row allocations).
  - **Pattern matching:** Sequence destructuring `case is array(def head, ...def tail)` remains restricted to rank-1 `array` and `slice` (`E0240` on rank $\ge 2$).

### 2.6 `BIP108-D6`: Unified `.at(i0, ...)` Scalar Access, `nothrow` Bounds Elision & Hard `E0239` Static OOB Check

- **Unified `.at(i0, ..., i_{R-1})` across `array`, `slice`, and `tensor`:**
  - Takes $R$ `int` index arguments (arity checked statically when fixed-rank; variadic when shape contains `S...` / `dyn...`).
  - On `array` and `slice`: supports r-value reads (`grid.at(y, x)`), l-value writes (`grid.at(y, x) = v` on `mut`), and single-evaluation compound assignments (`grid.at(y, x) += delta` on `mut`, `BIP077-D4`). Legacy `.get(i0, ...)` and `.set(i0, ..., v)` generalize to $R$ indices as aliases.
  - On `tensor`: supports r-value reads (`t.at(i0, ...)` alongside `t.get(i0, ...)`; `0`-D scalar tensors use `.item()`), rejecting l-value writes with a clear diagnostic pointing to `mut array` / `mut slice`.
- **Compile-time `E0239` out-of-bounds rejection:** Whenever an axis has a statically known constant extent $C$ (or `IntBounds` proves `i_k < 0` on any axis, or `IntBounds` of `i_k` is disjoint from $[0, C)$), `.at(...)` (and `.slice(...)` / `select(...)`) is rejected at compile time with **`E0239`** (intentional runtime-exception tests use dynamic `def a: array of int = ...`).
- **Multi-axis `nothrow` & bounds-check elision (`BIP047` + `BIP096`):** Whenever `IntBounds` proves $0 \le i_k < D_k$ for all $k \in [0, R)$ (including counted loops `for y in 0..<grid.dim(0)` and bounded scalar indices `int(0..<8)` on `array of (Piece?, 8, 8)`), `.at(i0, ...)` is marked `nothrow` and backends elide per-axis bounds checks.

### 2.7 `BIP108-D7`: Unified Multi-Axis `.slice(...)` / `.sliceMut(...)` With `_` Wildcards & Single-Syntax Cleanup

- **Multi-axis `.slice(s0, ..., s_{R-1})` (on `array`, `slice`, and `tensor`) and `.sliceMut(s0, ..., s_{R-1})` (on `mut` `array` and `slice`):**
  - Takes $R$ positional selectors, one per axis, with **at least one kept axis** (dropping all $R$ axes is a scalar read—use `.at(...)`):
    1. **`_` whole-axis wildcard** (`AstExpr.Ident("_")`): keeps the entire axis `0..<dim(k)` with step `1`, preserving its exact static `DimExpr` and nominal axis label (`mat.slice(i, _)`, `xBuf.sliceMut(_, m)`).
    2. **`range of int` (`lo..<hi`, `lo..hi`, optional `.step(k)` with $k > 0$):** keeps the axis. When `lo`, `hi`, and `step` are compile-time constants (or algebraic `(off + C) - off` simplifying to constant $C$ in `DimAlgebra`, e.g. `src.slice(off..<off + 6)`), the output axis carries static constant dimension $\max(0, \lceil(\text{end} - \text{start}) / k\rceil)$; otherwise `dyn`. Reversed ranges (`.reversed()`, negative step) are rejected at compile time when statically known (`E0239`) and throw `IllegalArgumentException` at runtime.
    3. **`int` index:** fixes that axis at `idx` and drops it from the output shape (cross-section, reducing rank by `1`).
  - **Strict fail-fast bounds across all three types:** Every `int` selector must satisfy $0 \le \text{idx} < D_k$ and every `range` selector must satisfy $0 \le \text{start} \le \text{end} \le D_k$ (throwing `IndexOutOfBoundsException` on violation—no silent clamping or Python negative-index wrapping; provably out-of-bounds static selectors fail at compile time with `E0239`).
  - On `array` and `slice`, `.slice(...)` returns `const borrowed slice` and `.sliceMut(...)` returns `mut borrowed slice`; on `tensor`, `.slice(...)` returns a `tensor` view.
- **Rank-polymorphic & structural views:**
  - Single-axis helpers for rank-polymorphic (`S...`) or label-addressed shapes: `.sliceAxis(axis, lo..<hi)` / `.sliceAxisMut(axis, lo..<hi)` and `.select(axis, idx)` / `.selectMut(axis, idx)` (`axis` is a constant `int` or string axis label).
  - Retire 2-int 1-D `slice[Mut](start, end)`, `sliceLen[Mut](start, len)`, 3-arg `tensor.slice(axis, start, end)`, and `tensor.index(axis, idx)` outright across the monorepo.
  - Structural views on `array` and `slice`: `.asSlice[Mut]()`, `.transpose[Mut]([ax0, ax1])`, `.permute[Mut](p0, ...)`, and contiguous-only `.flattenView[Mut]()` / `.reshapeView[Mut] of (D0, ...) ()` (verifying element-count equality statically via `DimAlgebra` when known, and throwing `IllegalStateException` at runtime if `!isContiguous()`).
  - **`for` iteration:** On rank-1 `array`/`slice`, `for x in a` yields elements `T`; on rank $R \ge 2$ `array`/`slice`, `for sub in a` yields zero-copy `const borrowed slice` cross-sections of rank $R - 1$ along axis `0` (matching `for sub in tensor`).

### 2.8 `BIP108-D8`: Zero-Allocation Deterministic BLAS-1/2/3 on `slice of (float | double, ...)`

- Extend `BIP078-D5`'s deterministic `float`/`double` slice kernels from contiguous 1-D slices to strided 1-D and 2-D/N-D slices, mutating preallocated `mut slice` buffers in place with **zero heap allocation**:
  - **1-D `a.dot(b)`:** `a, b: slice of (T, N)` (fast SIMD path when `a.stride == 1 && b.stride == 1`, strided fallback otherwise; canonical 4-way sum tree `((s0 + s1) + (s2 + s3))` + scalar tail).
  - **N-D `dst.scale(alpha)` & `dst.axpy(alpha, x)`:** generalized to any matching rank-$R$ shape (`dst: mut slice of (T, Shape...)`, `x: slice of (T, Shape...)`).
  - **2-D BLAS-2 `dst.gemv(alpha, a, x, beta)`:** `dst: mut slice of (T, M)`, `a: slice of (T, M, K)`, `x: slice of (T, K)` computing $\text{dst} \leftarrow \alpha (A x) + \beta\,\text{dst}$ (`beta == 0` overwrites `dst` without reading `NaN`/uninitialized prior values), using `BIP078-D5`'s canonical 4-way `k`-tree per row with 4-row register blocking across `m`.
  - **2-D BLAS-2 `dst.ger(alpha, x, y)`:** `dst: mut slice of (T, M, N)`, `x: slice of (T, M)`, `y: slice of (T, N)` computing rank-1 outer-product update $\text{dst}_{i,j} \leftarrow \text{dst}_{i,j} + \alpha x_i y_j$.
  - **2-D BLAS-3 `dst.gemm(alpha, a, b, beta)`:** `dst: mut slice of (T, M, N)`, `a: slice of (T, M, K)`, `b: slice of (T, K, N)` (directly accepting zero-copy strided `kTile.transpose()`) computing $\text{dst} \leftarrow \alpha (A B) + \beta\,\text{dst}$. Steps `k = 0..<K` sequentially while vectorizing across `j = 0..<N` (HotSpot C2 AVX2/AVX-512 FMA & Wasm `v128` `f32x4`/`f64x2`) with 4-row `i` unrolling—delivering full SIMD throughput while matching standard sequential `k`-accumulation **bit-for-bit across all 11 `BIP067` engines**.
- Static shape mismatches fail at compile time (`E0240`); dynamic mismatches throw `IllegalArgumentException` before mutating `dst`.

### 2.9 `BIP108-D9`: Metadata Harmonization (`.rank()`, `.dim(axis)`, `.shape()`, `.size()`)

- `array`, `slice`, and `tensor` share uniform dimensional metadata:
  - `.rank(): int(>= 0)` (`pure nothrow foldable`, refined to `int(R..R)` when fixed-rank).
  - `.dim(axis): dim` (`pure nothrow`, accepting constant `int` or string axis label; refined to `int(C..C)` when axis `axis` has static constant dimension `C`).
  - `.shape(): mut unique array of (int, R)` (returns a fresh 1-D `int` array of length `R`).
- **`.size()` return type:** `array.size()` and `slice.size()` return `dim` (`int(>= 0)`, total element count $\prod D_k \le \texttt{Integer.MAX\_VALUE}$, refined to `int(P..P)` when all axes are constant), whereas `tensor.size()` continues to return `long` (accommodating `0`-stride broadcasts and `> 2 Gi` 64-bit `MappedRegion` tensors). Under `BIP108-D2`'s slot-coercion model, each type retains its natural `.size()` signature without conflict.

### 2.10 `BIP108-D10`: Verified Parallel Disjoint & Multi-Buffer Views (`std/parallel` & Lean 4 DRF)

- **Axis-parameterized splitting & chunking on `array` and `slice`:**
  - `splitAt[Mut](mid)` (axis `0`) and `splitAt[Mut](axis, mid)`; `chunks[Mut](chunkSize)` (axis `0`) and `chunks[Mut](axis, chunkSize)`.
- **Structured parallel N-D mutation in `std/parallel`:**
  - **`par.forEachSliceMut` (1-, 2-, and 3-destination overloads):**
    - `par.forEachSliceMut(dst, fn threadsafe (i: int, s: mut slice of (T, D1, ...)): void -> (...))` (on rank $R \ge 2$ `dst`; for rank-1 `dst`, `par.forEachChunkMut` continues to chunk contiguous 1-D segments).
    - Co-indexed 2- and 3-destination overloads `par.forEachSliceMut(dst1, dst2[, dst3], fn threadsafe (i: int, s1: mut slice ..., s2: mut slice ...[, s3: mut slice ...]): void -> (...))`: `AliasHeap` statically verifies pairwise non-aliasing among `dst1`, `dst2`, `dst3` (standard `mut` parameter exclusivity), static/runtime checks enforce `dst1.dim(0) == dst2.dim(0) [== dst3.dim(0)]`, and each worker receives index `i` and disjoint rank-$(R_m - 1)$ `mut borrowed slice` cross-sections at axis-0 coordinate `i`.
  - **`par.forEachTileMut(dst, tileRows, tileCols, fn threadsafe (r0: int, c0: int, tile: mut slice of (T, dyn, dyn)): void -> (...))`:** partitions axes `(0, 1)` of a rank $\ge 2$ `mut array` or `mut slice` into disjoint 2-D tiles (`tileRows > 0, tileCols > 0`).
- **Mechanized Data-Race Freedom (`formal/BabbleFormal/ParallelDRF.lean`):** Extend `BIP046-I4` / `BIP078-I1` with the positive-stride injectivity lemma: for any injective strided view $(o, \mathbf{d}, \mathbf{s})$ with $s_k > 0$, partitioning any subset of axes into pairwise-disjoint index sub-intervals yields pairwise-disjoint backing memory index sets (zero `sorry`).

### 2.11 `BIP108-D11`: Structural Equality, Formatting, `is`/`as` Shape Narrowing & `withDims`

- **Equality, hashing & formatting:** `==`, `.equals`, `.hashCode`, and `toString()` compare and render N-D `array` and `slice` values structurally by shape and element contents (`[[1, 2, 3], [4, 5, 6]]`), matching `BIP020-D14`/`D17` and `Tensor.toString`. Comparing two `array`s or `slice`s with statically disjoint ranks or constant dimensions triggers `BIP066`'s `W0006` impossible-equality warning.
- **Runtime shape checks (`is` / `as`) & flow narrowing:** `x is array of (float, 3, 4)` and `x as array of (float, cfg.hiddenDim, batch)` check runtime container kind, reifiable element class (`BIP020-D9`), `rank == R`, and every non-`dyn` constant/path axis dimension (`dim(k) == expected_k`), narrowing `dyn` dimensions in `Narrowing` (mirroring `BIP079-D3`).
- **`withDims` on `array` and `slice`:** `arr.withDims(fn of (M: dim, N: dim) (x: array of (T, M, N)) -> (...))` (and `mut` / `slice` counterparts) binds dynamic axes to fresh symbolic `dim` variables inside a polymorphic callback, matching `tensor.withDims` (`BIP033`).

### 2.12 `BIP108-D12`: Optimizer — N-D SROA, Stride Folding, Contiguity Cloning & Tensor Fusion Forwarding

- **`ScalarReplacePass` (`SliceSroaHelper` & N-D array header SROA):**
  - Non-escaping local 1-D `slice` variables scalarize to 4 flat locals `($base, $off, $len, $stride)`. Contiguous slices bind `$stride = 1`, which `HirConstFolder` / `HirAeGraphPass` folds (`$off + i * 1` $\to$ `$off + i`) so contiguous 1-D slice loops emit byte-for-byte identical instructions to `BIP078`.
  - Non-escaping fixed-rank ($R \le 4$) N-D `slice` variables scalarize to `($base, $off, $d0..$d_{R-1}, $s0..$s_{R-1})`, eliminating `NdSlice`, `int[] shape`, and `int[] strides` allocations in hot loops.
  - Non-escaping fixed-rank ($R \le 4$) N-D `array` headers scalarize to `($data, $d0..$d_{R-1})`, lowering `grid.at(y, x)` directly to `<X>ALOAD`/`<X>ASTORE` at `y * $d1 + x`.
- **`-O2` contiguity specialization (`HirConstClonePass`):** Extend `BIP078-D4` to clone small/medium callees taking `slice` parameters when call sites pass statically contiguous (`stride == 1` / row-major) slices and the callee branches on contiguity (bulk ops, BLAS, LE/BE byte codecs, inner loops), staying within `BIP063-D6`'s `300 B` HotSpot C2 inlining budget.
- **`-O2` `TensorOptPass` coercion forwarding:** When a local `array` or `slice` is coerced to `tensor` and consumed by a fused `TensorOptPass` kernel (`BIP085`, `BIP090`), forward the underlying `DENSE_ARRAY` / strided buffer directly without allocating an intermediate `Tensor` wrapper.

### 2.13 `BIP108-D13`: Monorepo Migration Scope

Migrate all existing callers cleanly in `BIP108-P1`, `BIP108-I2` with zero compatibility shims:

- **1-D slicing (`~25` `.sliceLen` sites + 2-int `.slice(start, end)` sites across `std/binary.ba`, `babble-zstd/`, `examples/doom/`, `babble-llm/`, `babble-tests/`):** `buf.slice(start, end)` $\to$ `buf.slice(start..<end)` and `buf.sliceLen(off, len)` $\to$ `buf.slice(off..<off + len)` (preserving static constant length `C` for `off..<off + C` via `DimAlgebra`).*(Note: `std/io` `MappedRegion.slice(offset: long, length: long)` is a 64-bit file-mapping method on a nominal `std/io` type, not `slice of T`, and keeps its `long` signature.)*
- **Tensor single-axis slicing & indexing:** `t.slice(0, start, end)` $\to$ `t.slice(start..<end, _)` (fixed-rank) or `t.sliceAxis(0, start..<end)`; `t.index(0, id)` $\to$ `t.slice(id, _)` or `t.select(0, id)`.
- **Tensor-array bridges & test updates:** `(tensor of ...).fromUnique(move(buf), ...)` $\to$ `freeze(buf)`; `(tensor of ...).fromArray(arr, ...)` $\to$ direct `const borrowed` coercion (or `freeze(arr.copyOf())`); `materialization.batest.md` rank-2 `tf.toArray()` updated for shaped `2×3` array output (`tf.flatten().toArray()` tested alongside it); intentional constant-OOB runtime-exception specs (such as `try_catch_finally.batest.md`) annotate `def a: array of int = (array of int).of(1, 2)` (`dyn` axis) alongside new `E0239` diagnostic specs for statically shaped arrays.

### 2.14 `BIP108-D14`: Dogfooding Scope (`babble-llm`, `examples/doom`, `examples/raytracer`)

- **`babble-llm/`:**
  - `kvcache.ba`: `kPages`/`vPages` and `kTails`/`vTails` become shaped 2-D `(KV_PAGE_SIZE, headDim)` arrays (`commitFullPage` uses shaped `.copyOf()`).
  - `model.ba` & `gpu_attn.ba`: adopt 2-D/3-D `qRot`, `qAll`, `xBuf` (direct `tokenEmbd.slice(id, _).copyTo(xBuf.sliceMut(_, m))` + `freeze(xBuf)`), unified 6-line `rotateHead` via `reshapeViewMut` + `transposeMut`, 2-buffer parallel K/V RoPE (retiring interleaved `kvByTok`), and zero `.fromUnique` calls.
  - `attention.ba`: replace manual `(scores, scoreBase, scoreStride)` plumbing, 4-way/6-way register-unrolled `Q @ K^T` and `P @ V` loops (`slice.gemm`), and the 40-line 4-deep prefill scatter loop (3-D sub-box `slice.copyTo`).
  - `nemochonk.ba`: replace `(dst, dstStride, dstCol)` column plumbing, `.fromArray(topIdx, topK)` / `qFlat.toArray()` / `selTensor` copies (via zero-copy `const` coercion and `t.asSlice()`), packed `res = outLen + stateLen + convLen` + `2 * h` `.toArray()` copies (via 3-buffer `par.forEachSliceMut` over `(outBuf, st.ssmStates, st.convStates)`), and manual 4-row Householder loops (`slice.gemv` + `slice.ger`).
- **`examples/doom/`:** migrate `Framebuffer` (`pixels`, `wipeOld`, `setPixel`, `fillRect` via 2-D `sliceMut(y0..<y1, x0..<x1).fill(b)`).
- **`examples/raytracer/`:** migrate `fractal_terrain.ba` (`heights: array of double (stride, stride)`) and `camera.ba` RGB/row buffers (`par.forEachSliceMut`), verifying `examples/raytracer/assets/scene.ppm` matches byte for byte.

---

## 3. Resolved Questions

- **`BIP108-Q1`: How should N-D `array` and `slice` relate to `tensor`—open interface (`BIP106`), full runtime `is` subtyping, explicit `.asTensor()` methods, or slot-coercion subtyping?** Slot-coercion subtyping (`BIP108-D2`, paired with reverse `t.asSlice()` and `t.copyTo(mutSlice)`). Making `tensor` an open interface was rejected because untrusted user implementations would force runtime law guards across `-O2` `BIP085` E-graph fusion and cannot run on `BIP092` WebGPU shaders; full runtime `is` subtyping would force `(x as any) is tensor` to test raw `byte[]`..`boolean[]` and allow accidental `a + b` `Tensor` allocation on mutable arrays; and explicit `.asTensor()` bridges would keep syntactic friction at every `array`/`slice` $\to$ `tensor` call.
- **`BIP108-Q2`: Which stride model should `slice of (T, Shape...)` use—contiguous-only, unit-stride 1-D + outer-strided N-D, signed non-zero strides (`stride != 0`), or strictly positive strides (`stride > 0`)?** Strictly positive injective strides (`stride > 0`) across all ranks, including 1-D (`BIP108-D4`). Unit-stride 1-D slices would break orthogonality by rejecting matrix columns (`mat.slice(_, j)`), stepped channels, and `transposeMut()`; a full monorepo scan found zero use cases for negative-stride (`.reversed()`) views, whereas `stride > 0` matches `Tensor.java` and `BIP092` WGSL kernels for unconditional $O(1)$ zero-copy coercion and monotone memory addresses, while SROA folds `stride == 1` locally to zero multiply cost.
- **`BIP108-Q3`: How should N-D indexing and sub-views be spelled, and should legacy 2-int `slice` / `sliceLen` / `fromUnique` remain?** `.at(i0, ...)` for scalar elements and range/`_`/`int` `.slice[Mut](...)` for sub-views, migrating legacy 2-int `slice(start, end)`, `sliceLen`, 3-arg `tensor.slice`, `tensor.index`, `fromUnique`, and `fromArray` outright (`BIP108-D3`, `BIP108-D6`, `BIP108-D7`). Partial `.at(i0)` returning a slice was rejected so `.at(...)` unambiguously denotes a single element, `_` provides zero-grammar-change whole-axis selection (`mat.slice(i, _)`), and retiring dual syntax prevents 2-arg `slice(a, b)` ambiguity between 1-D `[a, b)` and 2-D cross-sections.
- **`BIP108-Q4`: Why do `array` and `slice` have rank $\ge 1$ while `tensor` has rank $\ge 0$?** `array of float` and `slice of float` already denote 1-D dynamic sequences across the language (`(float, dyn)`), whereas `tensor of float` denotes a `0`-D scalar reduction result (`BIP033`). Keeping `array` and `slice` rank $\ge 1$ preserves 100% compatibility while `0`-D scalars use scalar variables or `tensor` (`BIP108-D1`).
- **`BIP108-Q5`: Is covariant shape widening (`array of (int, 4) <: array of (int, dyn)`) sound on `mut array` and `mut slice`?** Yes (`BIP108-D1`). Unlike `list`, neither `array` nor `slice` can ever resize its dimensions after creation; mutating through a `mut array of (int, dyn)` reference can only read or write `int` elements within `[0, 4)`, never alter the receiver's true shape `(4)` or violate element-type invariance.
- **`BIP108-Q6`: Should `array` factories synthesize static/path dimensions automatically, and how should provably out-of-bounds indices on static axes be handled?** Factories synthesize static/path dimensions automatically (widening to `dyn` on `var` bindings like `BIP079-D3`, `BIP108-D5`), and provably out-of-bounds indices or ranges against static axes are **hard compile-time errors (`E0239`, `BIP108-D6`)** so static shapes carry hard compile-time bounds guarantees.
- **`BIP108-Q7`: How do `array`/`slice` `.size(): dim` (`int(>= 0)`) and `tensor.size(): long` coexist?** Host `array` and `slice` buffers are bounded by `Integer.MAX_VALUE` elements (making `dim` directly usable in `BIP079` path-dependent types), whereas `0`-stride broadcasted and 64-bit `MappedRegion` `tensor`s can exceed $2^{31} - 1$ logical elements. Slot-coercion subtyping (`BIP108-D2`, `BIP108-D9`) preserves each receiver's exact `.size()` type.
- **`BIP108-Q8`: Why provide in-place 2-D `gemv`/`ger`/`gemm` on `mut slice` alongside `tensor.matmul`?** `tensor.matmul` is pure, fuses epilogues at `-O2`, and dispatches quantized `mmap` and `BIP092` WebGPU kernels, whereas CPU FlashAttention (`attention.ba`) and recurrent SSM/GDP inner tiles (`nemochonk.ba`) execute thousands of small L1-resident matrix updates per token into preallocated worker scratch buffers where per-tile allocation is prohibitive (`BIP108-D8`).

---

## 4. Planned Phases

```mermaid
flowchart LR
    BIP108_P1["BIP108-P1: Front-End Shapes,\nCoercions, .at/.slice & E0239"] --> BIP108_P2["BIP108-I2: Runtime, Interpreter,\nJVM/Wasm & 2-D Slice BLAS"]
    BIP108_P2 --> BIP108_P3["BIP108-P3: 1-D/N-D SROA, Bounds\nElision & -O2 Fusion Forwarding"]
    BIP108_P2 --> BIP108_P4["BIP108-P4: std/parallel, Lean 4 DRF,\nbabble-syntax & BIP032 Round"]
    BIP108_P3 --> BIP108_P5["BIP108-P5: Dogfood babble-llm,\ndoom & raytracer + Docs"]
    BIP108_P4 --> BIP108_P5
```

- **`BIP108-P1` (Front end, type algebra, capabilities & monorepo syntax migration in `babble-core`):** Generalize `Type.Array` and `Type.Slice` to `TensorShape` (`BIP108-D1`), implement factory shape synthesis + `var` widening + `array.rows(...)` (`BIP108-D5`), N-D `.at(...)` + hard `E0239` static OOB checking (`BIP108-D6`), multi-axis `.slice[Mut](...)` with `_` wildcards + `sliceAxis[Mut]`/`select[Mut]`/`transpose[Mut]`/`permute[Mut]`/`flattenView[Mut]`/`reshapeView[Mut]` (`BIP108-D7`), two-way `tensor` slot-coercion + `BorrowLiveness` + `t.asSlice()` + `t.copyTo(mutSlice)` (`BIP108-D2`), metadata/`is`/`as`/`withDims` (`BIP108-D9`, `BIP108-D11`), and migrate existing `slice(start, end)` / `sliceLen` / `tensor.slice` / `tensor.index` / `fromUnique` / `fromArray` sites (`BIP108-D13`).
- **`BIP108-I2` (Runtime, Interpreter, JVM & WebAssembly 3.0 backends + 2-D `slice` BLAS):** Implement 4-field strided 1-D `Slice`, `NdSlice`, `NdArray`, shared rank $\ge 2$ `Tensor` (`DENSE_ARRAY`) representation, shaped `t.toArray()` / `s.toArray()` / `arr.copyOf()`, and canonical deterministic strided `dot` / N-D `scale` / `axpy` / 2-D `gemv` / `ger` / `gemm` across `Interpreter`, `CpuFloatKernels` / `HirEmitter`, and WebAssembly 3.0 (`WasmSliceOpsGen` + `v128` SIMD) (`BIP108-D3`, `BIP108-D4`, `BIP108-D8`).
- **`BIP108-P3` (Optimizer passes & IR goldens):** Extend `SliceSroaHelper` to 4-register 1-D strided slices (folding `$stride = 1`) and fixed-rank ($R \le 4$) N-D `slice` / N-D `array` headers, wire multi-axis `IntBounds` `nothrow` & bounds-check elision (`BIP096`), add `-O2` `HirConstClonePass` contiguity specialization, and forward coerced `array`/`slice` buffers in `TensorOptPass`, locked in with `hir`/`jvm`/`wat` `.batest.md` goldens (`BIP108-D6`, `BIP108-D12`).
- **`BIP108-P4` (`std/parallel`, Lean 4 `ParallelDRF.lean`, `babble-syntax`, `babblebabble` & `BIP032` soundness):** Add axis-parameterized `splitAt[Mut]`/`chunks[Mut]`, 1..3-destination `par.forEachSliceMut`, and `par.forEachTileMut`, mechanize positive-stride partition disjointness in `formal/BabbleFormal/ParallelDRF.lean` (zero `sorry`), mirror `BIP108` typing/capability/execution support in `babble-syntax` (`babble-lsp`) and `examples/babblebabble`, and run an adversarial `BIP032` soundness round probing borrow mutation during `tensor` coercion, aliasing arguments to multi-buffer `forEachSliceMut`, `D0 * D1` integer overflow, non-contiguous `reshapeView` / multi-byte LE/BE calls, and 11-engine BLAS bit-exactness (`BIP108-D10`).
- **`BIP108-P5` (Dogfood migrations & documentation):** Migrate `babble-llm` (`kvcache.ba`, `model.ba`, `attention.ba`, `gpu_attn.ba`, `nemochonk.ba`), `examples/doom` (`framebuffer.ba`), and `examples/raytracer` (`fractal_terrain.ba`, `camera.ba`, verifying byte-identical `scene.ppm`), and update `README.md`, `docs/ARCHITECTURE.md`, `BIP044`, and `.agents/skills/babble-language/` (`BIP108-D14`).
