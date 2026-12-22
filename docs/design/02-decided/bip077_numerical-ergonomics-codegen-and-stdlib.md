# BIP077: Numerical Ergonomics, C2-Friendly Loop Codegen & Stdlib Completeness

|                   |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
|-------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 077                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| **Date**          | 2026-12-22                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| **Status**        | Decided (`BIP077-D1`–`BIP077-D7` settled; `BIP077-P1`–`BIP077-P3` planned)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| **Depends on**    | Profile-guided SROA & codegen ([bip061_profile-guided-sroa-inlining-and-jvm-codegen.md](../04-implemented/bip061_profile-guided-sroa-inlining-and-jvm-codegen.md)), bulk array idioms ([bip064_zstd-profile-guided-hir-and-jvm-optimizations.md](../04-implemented/bip064_zstd-profile-guided-hir-and-jvm-optimizations.md)), compiler-first tensor & loop optimizations ([bip076_high-level-compiler-and-runtime-optimizations.md](../04-implemented/bip076_high-level-compiler-and-runtime-optimizations.md)), and the eleven-engine matrix ([bip067_eleven-engine-batest-matrix.md](../04-implemented/bip067_eleven-engine-batest-matrix.md))                                                                                                                                                            |
| **Amends**        | `array of T` ([bip020_array-types.md](../04-implemented/bip020_array-types.md)), standard library ([bip051_standard-library.md](../04-implemented/bip051_standard-library.md)), tuples & type packs ([bip059_tuples-and-variadic-type-packs.md](../04-implemented/bip059_tuples-and-variadic-type-packs.md)), and grammar consistency ([bip069_grammar-consistency-and-readability.md](../04-implemented/bip069_grammar-consistency-and-readability.md))                                                                                                                                                                                                                                                                                                                                                    |
| **Scope**         | Self-contained codegen, type-ergonomics, and standard-library improvements surfaced by reviewing `babble-llm/src/main/babble/llm/model.ba` (`BIP075`, `BIP076`): canonical C2-vectorizable `for i in lo..<hi` emission and typed JVM local slots (`[F`), immutable `def` field-chain flow narrowing, `def`-level tuple/record destructuring, `ScalarReplacePass` SROA for non-escaping `class`es, assignable `.at(idx)` read/write l-values on `array`/`slice`/`list`, N-D shaped `tensor.fromUnique`, implicit `: void` returns, and `array`/`std/parallel`/`std/math` completeness. Companion proposals: [BIP078](bip078_slices-scoped-parallel-borrows-and-blas1.md) (slices, scoped parallel borrows & BLAS-1) and [BIP079](bip079_existential-dim-packing-for-records.md) (existential `dim` packing). |
| **Compatibility** | Purely additive with zero new keywords. Preserves `BIP069`'s pure-`SLL` single-bracket `()` grammar, `java.base`-only runtime boundary, `BIP053` capabilities, and 11-engine parity (`BIP067`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |

---

## 1. Motivation

Moving FlashAttention-style GQA and parallel RoPE into pure Babble in `BIP076` turned [`babble-llm/src/main/babble/llm/model.ba`](../../../babble-llm/src/main/babble/llm/model.ba) (`1,611` LOC) into a demanding real-world benchmark of Babble's numerical ergonomics. Inspecting `model.ba` exposed six concrete friction points that require no changes to Babble's parallel memory model or dimensional type system (covered separately by [BIP078](bip078_slices-scoped-parallel-borrows-and-blas1.md) and [BIP079](bip079_existential-dim-packing-for-records.md)):

1. **Performance cliffs forcing unidiomatic loops and 18-parameter helpers:** Over 25 inner loops replace `for d in 0..<hDim` with `var d = 0; while d < hDim do (...; d = d + 1)` (`# while-loop inner vectorization`) because `LoopEmitter.emitCountedRangeFor` emits a post-test `do-while` loop with `if_icmpeq`, while `def kp: array of float = if p <= lastFullPage then (kPages.get(p)) else (kTail)` erases the local JVM slot to `Object` and inserts per-iteration `checkcast "[F"` unless factored into 14–18 parameter helper functions.
2. **Repeated `!` assertions on immutable `record` fields:** `Narrowing.narrowableDeclaration` only narrows bare locals (`selector.nonOrExpr() == null`), forcing 10 `if lw.bq != null then (... lw.bq!)` assertions across optional layer weights (`bq`, `bk`, `bv`, `postAttnNorm`, `postFfnNorm`).
3. **Flat-array struct packing, line-by-line config unpacking, and non-SROA scratch classes:** `computeDecodeGroupPartial` packs `(mRun, lRun, acc)` into a single untyped `array of float (2 * groupSize + groupSize * hDim)`, `runForwardStep`/`runPrefillBatch` unpack 7 `model.config` fields line by line, and `ScalarReplacePass` (`BIP061`) does not yet scalarize non-escaping `class` instances such as a `PrefillScratch` bundle holding scratch arrays and methods.
4. **Repeated index expressions & `.unfold` 2-D construction:** Inner loops write `acc.set(aOff + d, acc.get(aOff + d) + ...)` repeatedly, and constructing a `[D, B]` tensor from a flat array relies on `(tensor of (float, dyn)).fromUnique(move(xBuf)).unfold(0, batch, batch)`.
5. **Ritual trailing `null` in every `: void` function:** Nine `: void` functions in `model.ba` end with a bare `null` statement.
6. **Stdlib gaps for `float` numerical code:** ~10 manual copy/fill loops (relying on `-O2` `HirArrayIdiomPass`), zero `array of float` overloads in `std/parallel`, `double`-only `std/math` (`float(math.sqrt(double(...)))`), and a 16-line hand-rolled `fastExpF` duplicating `CpuFloatKernels.fastExpFloat`.

---

## 2. Settled Design Decisions

### 2.1 `BIP077-D1`: C2-Vectorizable `for` Loop Emission, Typed JVM Local Slots & Small-Tile Idiom Threshold

- **Canonical pre-test `for i in lo..<hi` lowering:** In `LoopEmitter.emitCountedRangeFor`, when `rk == PrimitiveKind.INT`, `constStep == 1`, `!cr.descending()`, and `!cr.inclusive()`, emit a canonical pre-test counted loop (`iload i; iload hi; if_icmpge end; ...; iinc i 1; goto head`), reserving the overflow-safe `lastLocal` / `if_icmpeq` template for inclusive `lo..hi` (where `hi` may be `Integer.MAX_VALUE`), `long`, descending, or non-unit steps. Verify with `javap` and benchmarks that `for d in 0..<hDim` triggers HotSpot C2 SuperWord identically to `while d < hDim`.
- **Precise JVM local slot typing:** Track concrete JVM reference/array descriptors (`[F`, `[D`, `[I`, `[B`, concrete Babble/Java classes) in `MethodEmitContext` for local `def`/`var` slots whose static HIR type is a concrete array or class (mirroring `BIP071-I2` on Wasm), emitting a single `checkcast` on initialization (`def kp: array of float = ...`) and zero casts inside loops.
- **Small-tile `HirArrayIdiomPass` guard:** Avoid rewriting tiny inner loops (e.g., tile-local `mRun`/`lTile` loops over small constant or tile-sized bounds) into out-of-line `ArraySupport.fill` calls when inline C2-vectorizable stores are faster.

### 2.2 `BIP077-D2`: Path-Based Flow Narrowing on Immutable `def` Field Chains

- Extend `Narrowing` (`babble-core`) from bare locals to `.field` chains `a.f1.f2...` where:
  1. the root `a` is a narrowable non-reassigned binding (`def`, non-`var` parameter, `for` variable, pattern binding), and
  2. every step `fi` is an immutable `def` field on a Babble `record` or `class` (never a `var` field, interface getter, or Java field).
- Checking `lw.bq != null` or `lw.bq is T` narrows `lw.bq` in the `then` branch (and inverts cleanly for `else` / `and` / `or`) with **zero grammar changes** across `Babble.g4`, `babblebabble`, and Lean 4.
- Nullable method chains continue to use Babble's existing `?.` operator (e.g. `gguf.load1DOpt(region, meta, name)?.contiguous()`); `if def` syntax is intentionally omitted.

```babble
if lw.bq != null then (
    qFlat = qFlat + lw.bq           # Narrowed from tensor? to tensor; zero `!`
)
```

### 2.3 `BIP077-D3`: `def`-Level Destructuring & `ScalarReplacePass` SROA for Non-Escaping `class`es

- **Irrefutable `def` destructuring:** Extend `BIP059` tuple patterns and `BIP038` record patterns to `def` declarations (irrefutable single-constructor patterns only, keeping `def` total and non-throwing):

  ```babble
  def (mRun, lRun, acc) = chunkOuts.at(kh * nChunks + c)
  def ModelConfig(hiddenDim: dModel, numHeads: nHeads, numKvHeads: nKv, headDim: hDim, ...) = model.config
  ```

  Pure `SLL` in `Babble.g4`: `DEF '(' ... ')' '=' expr` and `DEF ident '(' ... ')' '=' expr` are unambiguously distinct from `DEF name (':' type)? '=' expr` (generic `def`s use `OF`).

- **SROA for non-escaping `class`es (keeping `record` value-oriented):** Keep `record` strictly for immutable value data (`BIP002`, `BIP065-I3`, ready for Valhalla `value class` in `BIP018-P4`), and extend `ScalarReplacePass` (`BIP061`) to scalarize non-escaping `class` instances (both local and top-level `class`es such as `PrefillScratch` holding `mut array of float` buffers and `mut` methods, as well as `std/collections` / `std/func` local iterators). No `borrowed record` syntax is added.

```babble
def PrefillScratch = class (wTotal: int, hDim: int) (
    def scores: mut array of float = array of float (GQA_PREFILL_TILE_K * wTotal)
    def mRun: mut array of float = array of float (wTotal, init: GQA_MIN_SCORE)
    def lRun: mut array of float = array of float (wTotal)
    def acc: mut array of float = array of float (wTotal * hDim)

    def runFullTile = fn mut threadsafe (...): void -> ( ... )
)
```

### 2.4 `BIP077-D4`: Assignable `.at(idx)` Read/Write L-Value & Shaped `tensor.fromUnique`

- **Symmetric `.at(idx)` indexer on `array`, `slice` ([BIP078](bip078_slices-scoped-parallel-borrows-and-blas1.md)), and `list`:**
  - Read: `def x = acc.at(i)`
  - Assign: `acc.at(i) = v`
  - All 13 compound assignment operators: `acc.at(aOff + d) += w * vp.at(vOff + d)`, `acc.at(aOff + d) *= alpha`, `bits.at(idx) |= mask`, etc.
  - Uses `Babble.g4`'s existing `lhs=expression op=(...) value=expression` rule (zero grammar change; preserves `BIP069`'s single-bracket `()` design). Evaluates receiver and index exactly once, enforces `mut` capability on the target for writes/compound updates, and lowers directly to existing `ArrayOp`/`List` HIR primitives.
  - Restricted to non-nullable indexed sequences (`array`, `slice`, `list`), avoiding `map.get(k): V?` nullability ambiguity.
  - *Future direction:* Once `.at(idx)` is adopted across the monorepo, a follow-on cleanup may migrate and retire `.get(i)`/`.set(i, v)` on `array`/`list` per Babble's no-dual-syntax convention.
- **N-D shaped `tensor.fromUnique`:** Allow `(tensor of (float, dyn, dyn)).fromUnique(move(buf), dModel, batch)` (and static `(tensor of (float, D, B)).fromUnique(move(buf))`) to validate `buf.size() == product(dims)` once and construct contiguous N-D tensors directly without `.unfold(0, batch, batch)` workarounds.

### 2.5 `BIP077-D5`: Implicit `: void` Function Return

- When a function or method declares an explicit `: void` return type, its body's trailing expression (if non-returning) is implicitly discarded—matching `BIP069`'s bare `return` in `: void` functions and removing ritual trailing `null` statements across `model.ba`, `std/parallel.ba`, and imperative helpers. Explicit `return expr` in a `: void` function remains a compile error.

### 2.6 `BIP077-D6`: Core Collection & Stdlib Completeness (`array`, `std/parallel`, `std/math`)

- **Explicit `array` / `list` bulk methods** (lowering directly to `ArraySupport.fill`/`copyForward` on JVM and `array.fill`/`array.copy` on Wasm at all opt levels, `-O0` through `-O2` and `Interpreter`):
  - `array of T (len, init: value)`
  - `arr.fill(val)` / `arr.fill(val, start, end)`
  - `arr.copyOf(newLen = arr.size())`
  - `arr.copyTo(dst, dstOff = 0, srcOff = 0, len = arr.size() - srcOff)`
  - `xs.copy()` on `list`, `set`, and `map`
- **`std/parallel` primitive array parity:** Add `float`, `byte`, `short`, `char`, and `bool` primitive array overloads alongside `int`/`long`/`double` across `std/parallel.ba` and `std/parallel.jvm.ba`.
- **`std/math` `float` & numerical intrinsics:** Add `float` overloads for `sqrt`, `sin`, `cos`, `exp`, `log`, `pow`, plus portable `math.fma(a, b, c)` (`Math.fma` on JVM, exact Wasm/software fallback) and `math.fastExp(x: float)` sharing `BIP076-D6`'s deterministic Cody-Waite degree-6 minimax contract.

### 2.7 `BIP077-D7`: `babble-llm` Dogfood Cleanups

Apply the four file-specific improvements surfaced during the `model.ba` review alongside adopting `BIP077-D1`–`D6`:
1. Apply `lw.qNorm` and `lw.kNorm` in `runForwardStep` and `runPrefillBatch` (for Gemma 3/4 and Qwen3 checkpoints).
2. Replace `if t != null then (t.contiguous()) else (null)` in `load1DDenseOpt` with `gguf.load1DOpt(region, meta, name)?.contiguous()` (ensuring `TensorOp` safe-call lowering works across all 11 engines).
3. Compute only one cos/sin table when `localRopeTheta == globalRopeTheta`, and return `shared tensor? of (float, dyn)` (`null`) instead of `(tensor of (float, 1)).zeros()` when `computeLogits == false`.
4. Split `babble-llm/src/main/babble/llm/model.ba` (`1,611` LOC) into `kvcache.ba`, `attention.ba`, and `model.ba` (keeping every file below 1,250 LOC).

---

## 3. Planned Implementation Phases

```mermaid
flowchart LR
    P1["P1: C2 for-Loops, Typed JVM Locals,\nImplicit void & Stdlib Bulk/Float (D1, D5, D6)"] --> P3["P3: Dogfood babble-llm\n& 11-Engine CI Gate (D7)"]
    P2["P2: def Field Narrowing, def Destructuring,\nClass SROA, .at() & Shaped fromUnique (D2, D3, D4)"] --> P3
```

- **`BIP077-P1` — Codegen, `: void`, and stdlib completeness (`BIP077-D1`, `BIP077-D5`, `BIP077-D6`):** Canonical `for i in lo..<hi` emission, precise JVM local array/ref slot typing, small-tile `HirArrayIdiomPass` threshold, implicit `: void` body discard, explicit `array`/`list` bulk ops, `std/parallel` remaining primitive array overloads, and `std/math` `float` + `fastExp` + `fma` across all 11 engines (`BIP067`) with `hir`/`jvm`/`wat` goldens.
- **`BIP077-P2` — Field narrowing, `def` destructuring, `class` SROA, `.at()` & shaped `fromUnique` (`BIP077-D2`, `BIP077-D3`, `BIP077-D4`):** Immutable `def` field-chain narrowing in `Narrowing`, irrefutable `def` tuple/record destructuring across `Babble.g4`/`babblebabble`/Lean 4, `ScalarReplacePass` non-escaping `class` SROA, `.at(idx)` read/write/compound l-value lowering on `array`/`list`, N-D `tensor.fromUnique`, plus positive and adversarial `BIP032` soundness specs.
- **`BIP077-P3` — Dogfood `babble-llm` & verification (`BIP077-D7`):** Refactor `model.ba` into `kvcache.ba`, `attention.ba`, and `model.ba` adopting `BIP077-D1`–`D7`, verify `>= 100%` decode/prefill throughput parity on `DeepSeek-R1-Distill-Llama-8B-Q4_K_M.gguf`, and pass the full CI gate.
