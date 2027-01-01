# Precision Types: Bounded Scalars, Collections, Arrays, Slices & Tensors

Back to [Babble Language Guide](../SKILL.md).

## 1. Bounded Discrete Scalars (`BIP047`)

Discrete scalars (`byte`, `short`, `char`, `int`, `long`) accept parenthesized compile-time value bounds backed by a wraparound-sound disjoint-interval domain (`IntBounds`), erasing to unboxed primitives with zero runtime cost:

- **Syntax:** `int(> 0)`, `int(!= 0)`, `int(> 0, != 5)`, `int(0..255)`, `int(0..<100)`, `int(!= 0..100)`, `char('a'..'z')`, and the pre-bound synonym **`dim`** (`int(>= 0)`).
- **Subtyping, branch joins & runtime checks:** Set inclusion (`byte(0..9) <: int(>= 0) <: int`); `if`/`match` branches propagate condition refinements and join same-base bounded scalars via `IntBounds.join` (`BIP099`), so `def c = if raw < 0 then (0) else if raw > 255 then (255) else (raw)` retains `int(0..255)` even through an unannotated local; `is`/`as` perform runtime bound checks (`(x as any) is int(> 0)`).
- **Concrete payoffs:**
  1. **`nothrow` division & modulo:** `a // b` and `a % b` are statically `nothrow` whenever `b` excludes `0` (`b: int(!= 0)` or `if x != 1 then (100 // (x - 1))`); proven `a >= 0, b > 0` emits direct `IDIV`/`IREM` (JVM) and `i32.div_u`/`i32.rem_u` (Wasm).
  2. **Bounds-check elision (Wasm) & LICM:** `for i in 0..<arr.size()` proves `0 <= i < arr.size()`, making `arr.at(i)` `nothrow` and eliding Wasm `$arr_check_bounds`.
  3. **Exhaustive `match` without `else`:** `fn (axis: int(0..2)) -> (match axis case 0 then ("x") case 1 then ("y") case 2 then ("z"))`.

---

## 2. Core Collections, `array of T` & `slice of T` (`BIP011`, `BIP020`, `BIP077`, `BIP078`, `BIP106`)

### Core Collections

`list of T`, `set of T`, `sortedset of T`, `map of (K, V)`, `sortedmap of (K, V)`, `entry of (K, V)`: open collection interfaces (`BIP106`) with deterministic-order default implementations (`ArrayList`, `LinkedHashSet`, `TreeSet`, `LinkedHashMap`, `TreeMap`), zero-wrapper on JVM, acyclic pure-Babble on Wasm.

- **Factories:** `list(1, 2, 3)`, `list of int ()`, `list of int (n, init: 0)`, `list of int (n, fn (i: int): int -> (i * i))`, `list of int (capacity: n)`, `list(from: xs)`, `set("a", "b")`, `map(entry("k", 1))`.
- **Everyday & bulk operations:**
  - `list`: `xs.add(v)`, `xs.size()`, `xs.isEmpty()`, `xs.contains(v)`, `xs.at(i)` (read/write/compound), `xs.copy()`, `xs.toArray(): mut unique array of T`, `xs.slice(start, end = xs.size()): mut unique list of T`.
  - `map` / `sortedmap`: `m.get(k): V?`, `m.getOrDefault(k, defaultVal): V`, `m.getOrBuild(k, fn () -> (...))` / `fn (k) -> (...)` (read-only lazy default), `m.getOrFill(k, fn () -> (...))` / `fn (k) -> (...)` (`mut`, single-lookup lazy insert when non-null), `m.put(k, v)`, `m.containsKey(k)`, `m.remove(k)`, `m.size()`, `m.entrySet()` (`entry of (K, V)` with `.getKey()`/`.getValue()`) / `m.keySet()` / `m.values()`, `m.copy()`.
  - `set` / `sortedset`: `s.add(v)`, `s.contains(v)`, `s.remove(v)`, `s.size()`, `s.copy()`.
- **User implementations (`BIP106`):** Any `record`, `class`, `enum`, or sub-`interface` can `implements` / `extends` the six collection interfaces across JVM and Wasm (`Send`, plus `Sync` on `entry`, and pure/shallow/`nothrow` contracts are statically enforced; overriding `equals`, `hashCode`, or `toString` is rejected with `E0121` because `==`, hashing, and formatting are content-based across all implementations):
  - **Required read members:** `list` (`size`, `get`), `set` (`size`, `contains`, `iterator`), `sortedset` (+ `fn nothrow comparator`), `map` (`size`, `containsKey`, `get`, `fn nothrow entrySet`), `sortedmap` (+ `fn nothrow comparator`), `entry` (`getKey`, `getValue`).
  - **Optional change members (`E0312` when omitted):** `list` (`set`, `add(i, v)`, `removeAt`), `set`/`sortedset` (`add`, `remove`), `map`/`sortedmap` (`put`, `remove`), `entry` (`setValue`). Omitting them produces a statically checked read-only implementation usable anywhere a `const` collection is expected while rejecting `mut` bindings/calls at compile time (`E0312`).

  ```babble
  def Squares = record (n: int) implements list of int (
      def size = fn (): int -> (this.n)
      def get = fn (i: int): int -> (i * i)
  )
  assert(Squares(4) == list(0, 1, 4, 9) and 4 in Squares(4) and Squares(4).at(3) == 9)
  ```
- **Variance:** Mutable collections are invariant; `const borrowed` views (`xs: list of Animal`) and read-only `record` implementations are covariant.
- **Choosing a set type:** Use **`flagset of E`** (`BIP082`, see [SKILL.md §4.6](../SKILL.md)) for zero-allocation immutable subsets of a Babble `enum` (`<= 64` flags—compiles to a single unboxed `int`/`long`, with `fs.size(): int(0..N)`), **`std/collections.BitSet`** for arbitrary/dynamic non-enum integer bit sets (`> 64` bits), and **`set of T`** for general hash sets.

### `array of T`

Plain JVM `int[]`/`T[]` and WasmGC arrays with zero wrapper object (`==` and printing inspect contents in Babble):

- **Factories:** `array of int (n)` (zero-filled; **non-null reference arrays and bounded scalar types excluding `0` like `array of int(> 0) (n)` reject length-only creation**—use `array of string? (n)`, `array of T (n, init: v)`, `array of T (n, fn (i: int): T -> (...))`, `(array of T).of(...)`, or `(array of T)(from: xs)`).
- **Generic caveats:** Cannot construct `array of T` for an erased type variable `T`, and primitive arrays (`array of int`) cannot bind a generic `array of T` parameter (use `list of T` or specialized overloads).
- **Bulk ops:** `a.size()`, `a.at(i)` (read/write/compound), `a.fill(v [, start, end])`, `a.copyOf([newLen])`, overlap-safe `a.copyTo(dst [, dstOff, srcOff, len])`, `a.equals(b)`, `a.mismatch(b): int` (`-1` if equal).
- **Direct LE/BE binary I/O on `array of byte` & `slice of byte`:** `getU8(off): int(0..255)`, `getI16LE`/`getU16LE`/`getI32LE`/`getI64LE`/`getF32LE`/`getF64LE` (+ `BE` variants; `getI16*`/`setI16*` use `int`, and for unsigned 32-bit use `getI32LE(off).toUnsignedLong()`) and `setI16LE`..`setF64LE` (+ `BE`) on `mut`—lowering directly to JVM `VarHandle` unaligned loads/stores.

### `slice of T` (`BIP078`, contextual keyword)

First-class, zero-allocation **borrowed view** (`slice of T` = `const borrowed`, `mut slice of T` = `mut borrowed`). Cannot escape into heap fields/collections (call `.toArray()` when ownership is needed); the optimizer scalar-replaces (SROA) it to `(array, offset, len)`.

- **Creation:** `arr.asSlice()`, `arr.slice(start..<end)` / `arr.sliceMut(start..<end)` (add `.step(k)` for a stride; the range must lie inside the array), `arr.splitAt(mid)`, `arr.splitAtMut(mid)`, `arr.chunksMut(chunkSize)`. *(Note: `splitAtMut`/`chunksMut` produce `mut borrowed` sequential views and cannot be mutated across `parallel (...)` branches; use `std/parallel.forEachChunkMut` for parallel disjoint slice mutation.)*
- **Operations:** `.size()`, `.at(i)`, `.fill(v)`, `.copyTo(dst)`, `.equals(other)`, `.mismatch(other)`, `.toArray()`, plus LE/BE binary ops on `slice of byte`.
- **Canonical 4-way deterministic BLAS-1 (`slice of float` / `slice of double`):**
  - `a.dot(b)`: fixed 4-way sum tree (`((s0 + s1) + (s2 + s3))` + tail)—bit-exact across all engines and C2 AVX/FMA vectorizable.
  - `dst.scale(alpha): void`, `dst.axpy(alpha, x): void` on `mut slice`.

### Several axes: `array of (T, d0, d1)` & `slice of (T, d0, d1)` (`BIP108`)

One row-major buffer, not an array of arrays (`array of (array of T)` stays jagged). `dyn` marks a run-time extent, and the dims take part in the same path-dependent checks as tensor dims.

- **Creation:** `array of float (rows, cols)`, `array of float (rows, cols, init: 1.0f)`, `array of float (rows, cols, fn (r: int, c: int): float -> (...))`, `(array of (float, 2, 2)).of(1.0f, 2.0f, 3.0f, 4.0f)`.
- **Elements:** `m.at(r, c)` reads and writes. A constant index outside a fixed extent is `E0239` at compile time.
- **Views, without a copy:** one selector per axis, `m.slice(r, _)` (a row), `m.slice(_, 1..<3)`, `m.sliceMut((0..<rows).step(2), _)`; one axis, `m.sliceAxis(axis, a..<b)` and `m.select(axis, i)`; shape, `m.transpose()`, `m.permute(...)`, `m.flattenView()`, `m.reshapeView of (d0, d1) ()` (contiguous views only). Every view has a `Mut` form for writing.
- **Called directly only:** these methods are not function values, so `def f = m.slice` is an error.
- **Matrix kernels on `float`/`double` slices, bit-exact on every engine:** `y.gemv(alpha, a, x, beta)`, `a.ger(alpha, x, y)`, `c.gemm(alpha, a, b, beta)`.
- **Parallel writes:** `par.forEachSliceMut(...)` (one sub-slice per index of axis 0, for up to three buffers) and `par.forEachTileMut(...)`.

---

## 3. Dimensionally-Safe `tensor of (DType, ...)` & Path-Dependent Dims (`BIP033`, `BIP079`, `BIP085`)

`tensor of (DType, ...)` is an **immutable (`const`-only)** N-D dense/strided/quantized-mmap tensor over `{byte, short, int, long, float16, bfloat16, float, double, bool}` (`tensor of float` for 0-D scalar).

- **Compile-time shapes & generic `dim` functions:** static constants (`3`, `768`), symbolic dims (`B: dim`, usable as a read-only `int` inside the body), rank-polymorphic spreads (`Batch: shape` → `Batch...`), dynamic dims (`dyn`, `dyn...`), algebraic expressions (`H * K`, `N + 1`), and optional nominal labels (`batch: B, seq: T, d: D`):

```babble
def linear of (B: dim, In: dim, Out: dim) = fn (
    x: tensor of (float, B, In),
    w: tensor of (float, In, Out),
): shared tensor of (float, B, Out) -> (
    x.matmul(w)
)
```

- **Path-dependent `dim` fields, `where` & named refinements (`BIP079`):** Carry runtime architecture dimensions cleanly in records/classes without phantom type-parameter explosion:

```babble
export def ModelConfig = record (
    hiddenDim: dim,
    numHeads: dim,
    numKvHeads: dim,
    headDim: dim,
    groupSize: dim,
) where (
    hiddenDim == numHeads * headDim,
    numHeads == numKvHeads * groupSize,
)

def project = fn (
    cfg: ModelConfig,
    x: tensor of (float, dyn, cfg.hiddenDim),
    w: tensor of (float, cfg.hiddenDim, cfg.hiddenDim),
): shared tensor of (float, dyn, cfg.hiddenDim) -> (
    x.matmul(w)
)
```

- Named refinements (`ModelConfig of (hiddenDim = 4096)`) subtype naturally (`ModelConfig of (hiddenDim = 4096) <: ModelConfig`), are auto-synthesized by constructors, and support runtime `is`/`as` narrowing.
- **Strict dtype & broadcast discipline:** Tensor-tensor ops require matching dtypes (call `.cast of float ()`). Implicit broadcast occurs only for scalars or **fully labeled** shapes (subset of labels, shared labels equal or `1`); otherwise broadcast explicitly via `.broadcast of (...) ()`.
- **Zero-copy creation, views & materialization:**
  - Factories & builders: `(tensor of (float, 3, 4)).zeros()` / `.ones()` / `.full(v)` / `.of(...)` / `.builder()` (builder methods: `b.set(i0, ..., val)`, `b.fill(v)`, `b.build(): tensor of (...)`).
  - Zero-copy buffer transfer (`BIP108`): annotate the slot and freeze, `def t: tensor of (float, rows, cols) = freeze(buf)`, where `buf` is an `array of (float, rows, cols)`. An array or slice also passes as a `const` tensor argument without a copy; `t.asSlice(): slice?` goes the other way.
  - Zero-copy mmap / quantized weights: `(tensor of (float, dyn, dyn)).fromMmap(region, byteOff, format, rows, cols)` (when an axis is `dyn`, pass **all** runtime dimensions). `format` is a case-insensitive string (`"f32"`, `"f16"`, `"bf16"`, `"q8_0"`, `"q4_0"`, `"q2_k"`, `"q4_k"`, `"q5_k"`, `"q6_k"`, `"mxfp4"`); quantized GGML formats use logical dtype `float` (`tensor of (float, ...)`).
  - Metadata, indexing & ops: `t.rank()`, `t.size(): long` (note `long`, unlike `int` on `array`/`slice`/`list`), `t.shape()`, `t.dim(axis)`, `t.dtype()`, `t.isContiguous()`, `t.get(i, ...)`, `t.item()` (0-D scalar), `x.matmul(w)`, `weights3D.matmulIndexed(ids, x)` (rank-3 weights `(E, M, K)` indexed by `ids` against activation `x`, `BIP090`), `tensor.contract(a, b, "lbl1", ...)` (fixed-rank labeled tensors + constant string labels). `dim`, `sliceAxis`, `select`, and `transpose` accept constant `int` indices or string axis labels (e.g., `x.transpose("batch", "seq")`).
  - Combining, selection & comparisons (note **axis-first** arg order): `tensor.concat(axis, t1, t2, ...)` & `tensor.stack(axis, t1, t2, ...)` (constant `int` axis—or label for `concat`—plus variadic tensor args, not a `list`), `def (vals, idxs) = t.topk(axis, k)` (axis first → tuple of values & `int` indices), `t.gather(axis, indices)` (NumPy `take` semantics: replaces `axis` with `indices`'s shape), `t.scatterAdd(axis, indices, src)` (functional adjoint of `gather`, accumulating `src` along `axis` at 1-D `int`/`long` `indices`, `BIP107`), `t.sign()` (elementwise `-1`/`0`/`+1`, `NaN`-preserving on floats), `tensor.where(cond, x, y)` (build `bool` tensor `cond` with element-wise `.eq`/`.ne`/`.lt`/`.le`/`.gt`/`.ge`, since infix `<`/`>`/`==` are not element-wise tensor ops).
  - Materialize back: `t.toArray()`, `t.toList()`, `t.copyTo(dst, dstOff)`.
  - $O(1)$ zero-copy views: `relabel of (b: B, t: T) ()` (requires full dim expressions, not bare label names), `reshape of (...) ()`, `broadcast of (...) ()`, `flatten`, `transpose`, `permute`, `unsqueeze`, `squeeze`, `slice(a..<b, _, i)` (one selector per axis), `sliceAxis(axis, a..<b)`, `select(axis, i)`, `unfold`, `repeatInterleave`, `contiguous`.
  - Dynamic narrowing: `raw.withDims(fn of (B: dim, T: dim) (x: tensor of (float, B, T, 768)) -> (...))` binds each `dyn` axis of `raw` to a fresh symbolic `dim` variable (axis 2 must already be `768`—use `as` to assert concrete constant dims; escaping symbolic dims widen back to `dyn`).
- **Functional in-place (FBIP) updates:** Consuming a `const unique` tensor via `move(w) - lr * grad` or `move(cache).sliceUpdate(1, pos, k)` (`k` must have the **same rank** as `cache`, matching all non-target dims) reuses backing storage in place with zero copy (note: taking a view or alias demotes `const unique` → `const shared`).
- **Idiomatic `-O2` bit-exact fusion (`BIP085`, `BIP087`, `BIP090`, `BIP092`):** Write straight-line Babble for `RMSNorm`, `LayerNorm`, `Softmax`, `LogSoftmax`, residual+norm (`x = x + r; def y = rmsNorm(x)`), `A.matmul(B.transpose(-2, -1))`, `(A.matmul(B)) + bias`, sibling `w1.matmul(x); w2.matmul(x); w3.matmul(x)`, Scaled Dot-Product / Grouped-Query Attention (`softmax((q.matmul(k.transpose(-2, -1))) * scale [+ mask], axis: -1).matmul(v)` → `OP_FLASH_ATTENTION`), and compile-time checked `tensor.einsum("bqhd,bkhd->bhqk", q, k)`. `-O2` automatically collapses view chains (including symbolic and path-dependent shapes) and fuses these into single-pass parallel kernels—strictly bit-exact across CPU backends (call `x.rsqrt()` / `x.silu()` directly on `float` tensors, since `1.0f / x.sqrt()` and `x * x.sigmoid()` on `float` tensors are not bit-identical to those kernels; for scalar `float`, use `std/math.rsqrt(v)`).
- **Opt-in compute GPU acceleration & `literally (...)` CPU escape hatch (`BIP092`):** Compile `-target wasm-js` with `--gpu=auto` or `--gpu=webgpu` (default `--gpu=none` emits zero GPU imports/types/shaders) or place optional `babble-gpu-wgpu` (`WgpuTensorBackend` `ServiceLoader` SPI over JDK 25 FFM `webgpu.h`) on the JVM classpath to offload dense, fused-DAG (`WgslFusedKernelGen`), quantized GGML/MXFP4 (`fromMmap`), `matmulIndexed`, and `OP_FLASH_ATTENTION` kernels to WebGPU / Vulkan / Metal / DX12 with lazy host materialization and `const unique` VRAM buffer reuse. Wrap expressions requiring bit-exact IEEE-754 CPU evaluation even when a GPU backend is active in `literally (...)`, and query device telemetry/limits via `import("std/gpu")`.
