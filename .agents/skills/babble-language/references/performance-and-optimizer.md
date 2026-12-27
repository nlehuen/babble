# Writing Compiler-Friendly, High-Performance Babble

Back to [Babble Language Guide](../SKILL.md). Synthesizes [`BIP045`](../../../../docs/design/05-reference/bip045_the-optimization-zoo.md), `BIP042`, `BIP048`, `BIP057`, `BIP061`–`BIP065`, `BIP073`, `BIP076`, and `BIP085`.

Babble's shared structured HIR optimizer (`-O1` default, `-O2` full) runs a fixed-point loop (up to 3 rounds) benefiting both JVM (`V25`) and WebAssembly 3.0 (`WasmGC`). Knowing what becomes **zero-cost** lets you write clean, high-level code that runs at bare-metal speed.

> **Compiler- & stdlib-first principle:** When optimizing dogfood apps (`babble-llm`, `babble-zstd`, `examples/`), prefer lifting improvements into generic compiler passes (HIR / AEGraph / e-graph rewrites), reusable `std/` primitives, or small generic native kernels rather than adding ad-hoc, app-specific micro-optimizations to `.ba` application code.

## 1. What Becomes Zero-Cost Automatically

- **Local records, slices, and non-escaping classes (scalar replacement / SROA):** Unboxed directly into scalar registers—zero heap allocation.
- **Small primitive `record`s (`<= 6` fields) across interfaces (`$u0` bridges):** `sdf.distance(p - offset)` passes flat unboxed primitives across virtual/interface calls on both JVM and WasmGC—no `borrowed` annotation required.
- **`borrowed`-lambda devirtualization:** Capture-free lambdas passed to `borrowed` function parameters inline completely, eliminating closure allocations and indirect calls.
- **`std/func` & `for`-loop pipeline fusion (`-O2`, `BIP042`):** Pure non-escaping `for`+`list`/`set` pipelines and `std/func` `Seq` chains fuse into a single zero-allocation loop (`R1`–`R8`: stream fusion, filter fusion/reordering, map-filter push-down, `injective` `distinct` push-down, range clamping, `monotone` early-exit/`O(1)` skip, `associative` pairwise fold).
- **Unboxed `flagset of E` (`BIP082`):** Compiles to a single unboxed `int`/`long` (`I`/`J` on JVM, `i32`/`i64` on WasmGC) across locals, params, returns, and fields; `|`/`&`/`^`/`~`/`in` emit single bitwise instructions, `.size()` lowers to `bitCount`/`popcnt` with static `int(0..N)` bounds, constant expressions fold at `-O1`, and `for e in fs` emits a zero-allocation bit-scan loop (`numberOfTrailingZeros`/`ctz` + `m &= m - 1`).
- **Counted range & non-mutating `list` loops:** `for i in lo..<hi` and `for x in xs` (on non-mutated `list of T`) emit allocation-free indexed loops with zero iterator objects.
- **Bulk array & LE byte fusion (`-O2`, `BIP064`):** Canonical forward copy/fill loops fuse into `System.arraycopy`/`Arrays.fill` (JVM) and `array.copy`/`array.fill` (WasmGC); contiguous 2/4/8-byte LE shift assemblies fuse into `VarHandle` unaligned loads/stores on JVM.
- **Tensor kernel fusion (`-O2`, `BIP076`, `BIP085`, `BIP087`, `BIP090`):** Straight-line `RMSNorm`, `LayerNorm`, `Softmax`, `LogSoftmax`, residual+norm, `matmulNT`/`TN`/`Bias`/`Scale`, sibling `matmulMulti`, `matmulIndexed`, quantized kernels, and `einsum` lower to single-pass parallel kernels across static, symbolic, and path-dependent shapes; loop-invariant `tensor.get(r, c)` hoists stride checks for C2 AVX2/AVX-512 auto-vectorization.
- **Wasm `-O2` hybrid linear memory & `v128` SIMD (`BIP089`):** Non-escaping `mut unique` primitive arrays, bulk LE/BE ops, `mismatch`, BLAS-1, and tensor kernels transparently lower to linear memory and 128-bit `v128` SIMD on WebAssembly 3.0 while keeping pure-GC modules linear-memory-free.
- **Functional in-place (FBIP) reuse:** `list(from: move(xs))`, `set(from: move(s))`, `map(from: move(m))`, and `move(tensor)` updates reuse backing storage in place with zero copy.
- **Checked narrowing elimination (`BIP047` + `BIP064`):** `byte(x & 255)` or `byte((x << 24) >> 24)` is proven in-range by `IntBounds` and compiles to a single `i2b` instruction with zero range check.
- **Dispatch & codegen (`BIP065`, `BIP073`):** Capture-free top-level functions compile to `3 B` `INVOKESTATIC`; payload-only `record`s use direct `NEW` construction; WasmGC devirtualizes single-implementer interfaces to direct calls and prunes unused runtime/imports.

---

## 2. Practical Performance Do's and Don'ts

|                                                         Do (Unlocks Optimizations)                                                         |                                                   Avoid (Optimization Blockers)                                                    |
|--------------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------|
| Keep hot value types as **`record`s with `<= 6` primitive fields** (`Vec3`, `Interval`, `Hit`).                                            | Mutable fields or `> 6` fields on hot interface value params, or letting temp records escape unnecessarily.                        |
| Keep leaf helpers small (**`<= 35` HIR nodes**, `pure nothrow`) and hot callers under **`~300 B`** (HotSpot C2 `FreqInlineSize` cliff).    | Monolithic 500+ byte leaf helpers that block cross-module/C2 inlining (throwing cold branches are already excluded automatically). |
| Place top-level immutable scalar/`enum` constants (`def K = 64`) at the **top of the module** before effectful init statements.            | Putting constants after side-effecting top-level code (blocks intra-module constant folding) or using `var`.                       |
| Initialize all `def` and `var` fields inside `init` **before** reading/escaping `this`.                                                    | Passing `this` to a helper in `init` before fields are assigned (forces boxed field erasure and uninitialized-field checks).       |
| Annotate pure helpers with `injective`, `monotone`, `idempotent`, `associative`, `commutative` when true.                                  | Omitting algebraic contracts on pure mappers/combiners used in `Seq`/`for` pipelines or `parallel.reduce`.                         |
| Use **`slice.dot`** / **`slice.axpy`** / **`slice.scale`** and tiled broadcast-FMA (`scores.at(j) += q * k.at(j)`) for FP32 inner loops.   | Hand-written scalar `dot += a.at(i) * b.at(i)` in FP32 loops (serial IEEE-754 `fadd` prevents C2 SIMD vectorization).              |
| Group sibling `w1.matmul(x); w2.matmul(x)` calls adjacently with no intervening side effects.                                              | Interleaving I/O or mutation between sibling `matmul`s or mutating a `list` inside `for x in xs`.                                  |
| Use `byte.wrap(v)`, `b.toUnsignedInt()`, and `0..<arr.size()` ranges to feed bounds-check elision (BCE) and unchecked narrowing.           | Routing hot inner-loop conversions through `any`, boxed values, or strings.                                                        |
| Wrap micro-benchmark inputs and optimizer test expressions in **`literally (...)`** (`BIP048`) to keep `-O1`/`-O2` from folding them away. | Using dummy `io` or `var` hacks to prevent constant folding in benchmarks.                                                         |

*(Soundness note: Babble never applies integer algebraic identities like `x * 0.0 -> 0.0`, `x + 0.0 -> x`, `(a + b) + c -> a + (b + c)`, or `x == x -> true` to `float`/`double` because IEEE-754 `-0.0`/`NaN`/`Infinity`/rounding semantics are strictly preserved.)*
