# BIP033: Tensors as core types with dimensional safety

|                |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
|----------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**        | 033                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| **Date**       | 2026-11-25 (refreshed 2026-12-20)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
| **Status**     | Decided (`BIP033-D1`–`D13` settled; `BIP033-P1`–`P6` planned)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| **Depends on** | Core scalar types & 8-primitive unboxing ([bip011_core-types.md](../04-implemented/bip011_core-types.md), `RM005`), predicate-free single-bracket `()` grammar ([bip012_grammar-improvements.md](../06-archived/bip012_grammar-improvements.md), `RM006`; [bip069_grammar-consistency-and-readability.md](../04-implemented/bip069_grammar-consistency-and-readability.md), `RM055`), `for` loops & static factories ([bip013_iterators.md](../04-implemented/bip013_iterators.md), `RM009`), unified AST-free `HIR` & Nanopass optimizer (`ScalarReplacePass`, `FbipReusePass`, `HirSccpPass`, `HirAeGraphPass`; [bip014_optimization-passes.md](../06-archived/bip014_optimization-passes.md) `BIP014-I0`–`I5`, [bip039_mir-deorbitation.md](../06-archived/bip039_mir-deorbitation.md)), pure-by-default effects, ownership & HOF `calling f` forwarding ([bip007_effects.md](../06-archived/bip007_effects.md), [bip016_consolidating-effect-annotations.md](../06-archived/bip016_consolidating-effect-annotations.md), [bip017_higher-order-function-effects.md](../04-implemented/bip017_higher-order-function-effects.md), [bip052_unified-call-contract-and-effect-checker.md](../04-implemented/bip052_unified-call-contract-and-effect-checker.md)), structured axioms ([bip019_refactoring-axioms.md](../04-implemented/bip019_refactoring-axioms.md), [bip030_axiom-nullability-and-inferred-effects.md](../04-implemented/bip030_axiom-nullability-and-inferred-effects.md)), `array of T` ([bip020_array-types.md](../04-implemented/bip020_array-types.md)), generic functions, bounds, overloads & variadic packs ([bip021_optional-variadic-overloaded-arguments.md](../04-implemented/bip021_optional-variadic-overloaded-arguments.md), [bip059_tuples-and-variadic-type-packs.md](../04-implemented/bip059_tuples-and-variadic-type-packs.md)), intersection types ([bip022_intersection-types.md](../04-implemented/bip022_intersection-types.md)), type aliases ([bip023_type-aliases.md](../04-implemented/bip023_type-aliases.md)), WebAssembly 3.0 backend ([bip025_compile-to-wasm.md](../04-implemented/bip025_compile-to-wasm.md), `RM018`), shared `org.babblelang.ir.egraph` core & modular analysis ([bip027_tackling-complexity-in-the-compiler.md](../06-archived/bip027_tackling-complexity-in-the-compiler.md)), exception handling ([bip028_exception-handling.md](../04-implemented/bip028_exception-handling.md)), `.batest.md` v2 differential & HIR/`wat` golden testing ([bip029_batest-v2-and-ir-goldens.md](../04-implemented/bip029_batest-v2-and-ir-goldens.md)), immutable `def` & mutable `var` bindings ([bip034_immutable-def-and-mutable-var.md](../04-implemented/bip034_immutable-def-and-mutable-var.md)), scalar bounds ([bip047_scalar-bounds.md](../04-implemented/bip047_scalar-bounds.md)), standard library `std/atoms.MemoryBuffer`, `std/io`, & `std/ffi/c` ([bip051_standard-library.md](../04-implemented/bip051_standard-library.md)), sound capability core ([bip053_unified-capabilities-alias-heap-and-typed-tree.md](../04-implemented/bip053_unified-capabilities-alias-heap-and-typed-tree.md)), multi-module `babble-runtime` `TensorBackend` SPI ([bip055_multi-module-maven-and-babble-plugin.md](../04-implemented/bip055_multi-module-maven-and-babble-plugin.md)), and IEEE-754 scalar FP comparisons ([bip061_profile-guided-sroa-inlining-and-jvm-codegen.md](../04-implemented/bip061_profile-guided-sroa-inlining-and-jvm-codegen.md)), and the JDK 25 LTS minimum baseline ([bip074_upgrading-minimum-jdk-to-25.md](../04-implemented/bip074_upgrading-minimum-jdk-to-25.md)); coordinates with multi-JDK SIMD/FFM ([bip018_tracking-java-improvements.md](../03-in-progress/bip018_tracking-java-improvements.md)), verified parallelism ([bip043_parallelism.md](../04-implemented/bip043_parallelism.md)), and native APE/C++ SIMD & SPIR-V GPU bridging ([bip050_compiling-to-native.md](../01-drafts/bip050_compiling-to-native.md)) |
| **Scope**      | Promoting `float16` and `bfloat16` to core scalar types across the language (expanding Babble from 9 to 11 core scalars); adding immutable, dimensionally-safe `tensor of (DType, ...)` core types with positional shapes, static integer constants, symbolic `dim` variables (usable as read-only `int` values in expressions), rank-polymorphic `Batch...` spreads, dynamic `dyn`/`dyn...`, optional nominal axis labels, and E-graph-backed algebraic dimension expressions (`+`, `-`, `*`, `/`, `==`); scalar and labeled-subset broadcasting; `matmul`, `matmulAccum`, `dot`, compile-time checked `einsum`/`contract`, `topk`, `repeatInterleave`, and `sliceUpdate`; strict linear `const unique` ownership on immutable tensors for `BIP014-I4` FBIP in-place buffer and KV-cache reuse; a cross-target 64-bit `mmap` API (`org.babblelang.runtime.jvm.mmap` + `std/io` `MappedRegion`/`MappedFile` across JVM, `wasm-js`, and `wasm-bare`); a `java.base`-only strided & quantized-mmap runtime behind a pluggable `TensorBackend` SPI; `HIR`/optimizer lowering (fusion, algebraic view rewrites, SROA, FBIP); functional autograd readiness; and an end-to-end GGUF v3 inference milestone targeting local **Google Gemma 4 E4B** (`google/gemma-4-E4B`) text inference                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |

---

> **Alignment note (2026-12-20):** Nine landed proposals plus the concrete GGUF inference target refine `BIP033-P1`–`P6`: (1) [`BIP051`](../04-implemented/bip051_standard-library.md) landed `std/...`, `std/io`, `std/ffi/c` (replacing `std/foreign`), and `std/atoms.MemoryBuffer`; (2) [`BIP052`](../04-implemented/bip052_unified-call-contract-and-effect-checker.md) and [`BIP053-I1`–`I3`](../04-implemented/bip053_unified-capabilities-alias-heap-and-typed-tree.md) replaced `EffectBodyWalker`, `frozen`, and pre-name parameter modifiers (`unique w: tensor...` → `w: const unique tensor...`) with AST-free `TypedTree` and the 2×3 capability grid — `Type.Tensor` is **`const`-only** (mutability axis fixed to `const`, bare return/stored positions defaulting to `const shared`, while `ModalKindTable.isDeeplyImmutable` stays `false` on `Type.Tensor` so the 3 ownership cells `{const unique, const borrowed, const shared}` do not collapse and `AliasHeap` tracks `const unique` tensors for `FbipReusePass`, retiring §7.3's bespoke workaround); (3) [`BIP043`](../04-implemented/bip043_parallelism.md) landed `Send`/`Sync` (`const shared` tensors are automatically `Send & Sync` across `parallel (...)` and `std/parallel`); (4) [`BIP059-D3`](../04-implemented/bip059_tuples-and-variadic-type-packs.md) landed postfix `Args...` variadic type packs, so §5.2's shape-pack spreads unify onto `typeArg`'s existing postfix `type pack=ELLIPSIS?` rule (`Batch...`, `dyn...`) rather than prefix `...Batch`; (5) [`BIP061-I5`](../04-implemented/bip061_profile-guided-sroa-inlining-and-jvm-codegen.md) (`BIP061-D4`) aligned scalar FP comparisons to IEEE-754 (`float16` and `bfloat16` follow the same IEEE-754 scalar comparison + `Double.compare`/`Float.compare` structural-equality split in `BIP033-P1`); (6) [`BIP055`](../04-implemented/bip055_multi-module-maven-and-babble-plugin.md) requires `exports org.babblelang.runtime.jvm.mmap`, `exports org.babblelang.runtime.tensor`, and `uses org.babblelang.runtime.tensor.TensorBackend` in `babble-runtime/src/main/java/module-info.java`; (7) [`BIP057`](../04-implemented/bip057_cranelift-style-acyclic-egraph.md) (`EGraphView` / `AeGraph`) and [`BIP062`](../04-implemented/bip062_diagnostics-stack-traces-and-debug-info.md) (`DiagnosticCode`s `E0240`–`E0243`, `E0610`) are now the active optimizer and diagnostic surfaces; (8) [`BIP067`](../04-implemented/bip067_eleven-engine-batest-matrix.md) enforces `.batest.md` parity across the 11-engine matrix (`examples/babblebabble/` and Lean `formal/` included); (9) [`BIP069`](../04-implemented/bip069_grammar-consistency-and-readability.md) (`RM055`) switched comments to `#`, `for x in t do (...)` to `do`, numeric literals to shared `DEC_DIGITS`/`HEX_DIGITS`/`DEC_EXP`/`BIN_EXP` lexer fragments (supporting `_` separators & hex floats), type/call/arg lists to optional trailing commas `(NL* ',')?`, `simpleType` to local `?`/`!` attachment before `OF typeArguments` (with `FROZEN` removed), and `memberName` to all keywords; and (10) `BIP033-P6` targets a concrete, locally runnable **GGUF v3 inference engine (`examples/gguf_infer/`) capable of loading Google Gemma 4 E4B (`google/gemma-4-E4B`)** and running autoregressive text inference — driving a cross-target 64-bit `mmap` API (`std/io` `MappedRegion`/`MappedFile`, using `java.lang.foreign.MemorySegment` + `Arena` directly on JVM once [`BIP074`](../04-implemented/bip074_upgrading-minimum-jdk-to-25.md) raises the baseline to JDK 25 LTS), read-only quantized `TensorStorage` (`Q8_0`/`Q4_0`/`Q4_K`/`Q5_K`/`Q6_K`), fused on-the-fly dequantizing GEMV/GEMM, and core `topk`/`repeatInterleave`/`sliceUpdate`/`rsqrt`/`gelu`/`sigmoid`/`silu` ops.

## 1. Summary & Motivation

### 1.1 Why tensors as core types in Babble

Machine learning and deep-learning workloads suffer from a notorious class of bugs that ordinary static type systems do not catch:

1. **Silent shape mismatches and axis swaps.** Multiplying `(B, T, D)` by `(F, D)` instead of `(D, F)` only fails at runtime — and swapping two axes that happen to have the same numeric length (e.g., `Batch = 32` and `Heads = 32`, `SeqQ = 512` and `SeqK = 512`, or `Height = 224` and `Width = 224`) does not even fail at runtime; it silently trains garbage.
2. **Silent broadcasting bugs.** In NumPy and PyTorch, adding a `(B, 1)` tensor to a `(B,)` tensor silently outer-broadcasts to `(B, B)`, turning a missing `.squeeze()` into an `O(B^2)` memory explosion and a wrong gradient.
3. **Aliasing and in-place mutation hazards.** Mutable tensors with zero-copy strided views (`transpose`, `slice`, `reshape`) create subtle aliasing bugs and invalidate values saved for backpropagation.
4. **Silent precision blowups.** In mixed-precision training (`bfloat16` / `float16` activations with `float` master weights), accidentally adding a `float` scalar or mismatched tensor silently upcasts gigabytes of activations to `float32`.
5. **Library-level shape typing hits a ceiling.** Plain generics (`array of (array of float)`) cannot check matrix multiplication dimensions, track `concat` (`T1 + T2`) or causal slicing (`T - 1`), enforce head-splitting (`D == H * K`), validate `einsum` subscripts at compile time, or fuse elementwise pipelines without intermediate allocations.

Babble is unusually well-positioned to solve all five cleanly because of capabilities that have already landed:

* **Pure-by-default effects & `unique` ownership (`BIP007`, `BIP016`, `BIP017`, `BIP053`)** enable immutable, alias-free tensor values whose backing buffers are still safely reused in place when uniquely owned (`BIP014-I4` `FbipReusePass`).
* **Zero-dependency `org.babblelang.ir.egraph` (`BIP027-I2`)** already lives in the compiler and can power deterministic algebraic dimension equivalence (`H + 2 * 1 - 3 + 1 == H`, `D == H * K`) without pulling in an external SMT solver.
* **AST-free `HIR` & Nanopass optimizer (`BIP014-I1`–`I4`)** provide a clean place for elementwise loop fusion, view simplification, small-tensor SROA (`O9`), and future functional source-to-source automatic differentiation.
* **`BIP011` / `BIP020` core types & `BIP023` type aliases** establish the exact `of`-generic, predicate-free `SLL`, `java.base`-only runtime idiom that `tensor`, `float16`, and `bfloat16` extend.

### 1.2 A taste of dimensionally-safe ML in Babble

```babble
# Reusable aliases (BIP023)
def Vec of (T, N: dim) = type tensor of (T, N)
def Mat of (T, M: dim, N: dim) = type tensor of (T, M, N)

# Rank-polymorphic linear layer: works on (D), (B, D), (B, T, D), (B, H, T, D)
def linear of (Batch: shape, In: dim, Out: dim) = fn (
    x: tensor of (bfloat16, Batch..., In),
    w: tensor of (bfloat16, In, Out),
    b: tensor of (bfloat16, Out)
): tensor of (bfloat16, Batch..., Out) -> (
    x.matmul(w) + b.broadcast of (Batch..., Out) ()
)

# Multi-head causal self-attention with nominal axis labels & algebraic dim constraint
def selfAttention of (B: dim, T: dim, H: dim, K: dim, D: dim == H * K) = fn (
    x: tensor of (bfloat16, batch: B, seq: T, d: D),
    wq: tensor of (bfloat16, d: D, proj: D),
    wk: tensor of (bfloat16, d: D, proj: D),
    wv: tensor of (bfloat16, d: D, proj: D),
    wo: tensor of (bfloat16, proj: D, d: D),
    causalMask: tensor of (bfloat16, seqQ: T, seqK: T)
): tensor of (bfloat16, batch: B, seq: T, d: D) -> (
    def q = x.matmul(wq).reshape of (batch: B, seqQ: T, heads: H, headDim: K) ()
    def k = x.matmul(wk).reshape of (batch: B, seqK: T, heads: H, headDim: K) ()
    def v = x.matmul(wv).reshape of (batch: B, seqK: T, heads: H, headDim: K) ()

    # Compile-time checked einsum; scores: tensor of (bfloat16, batch: B, heads: H, seqQ: T, seqK: T)
    # K is an in-scope dim parameter, readable as a read-only int in value expressions
    def scale = bfloat16(1.0 / java.lang.Math.sqrt(double(K)))
    def scores = tensor.einsum("bqhd,bkhd->bhqk", q, k) * scale

    # Labeled-subset implicit broadcast: (seqQ: T, seqK: T) broadcasts into (batch: B, heads: H, seqQ: T, seqK: T)
    def masked = scores + causalMask

    # Softmax over "seqK" (in float32 for numerical stability; labeled-subset broadcast needs no keepDims)
    def logits = masked.cast of float ()
    def shifted = logits - logits.max(axis: "seqK")
    def exps = shifted.exp()
    def probs = (exps / exps.sum(axis: "seqK")).cast of bfloat16 ()

    # Context contraction & head merge back to D == H * K (wo's inner label `proj: D` checked statically!)
    def ctx = tensor.einsum("bhqk,bkhd->bqhd", probs, v)
    ctx.reshape of (batch: B, seq: T, proj: D) ().matmul(wo)
)

# Dynamic runtime batch bridged cleanly into static symbolic dims
def inferBatch = fn (
    raw: tensor of (bfloat16, dyn, dyn, 768),
    wq: tensor of (bfloat16, d: 768, proj: 768),
    wk: tensor of (bfloat16, d: 768, proj: 768),
    wv: tensor of (bfloat16, d: 768, proj: 768),
    wo: tensor of (bfloat16, proj: 768, d: 768)
): tensor of (bfloat16, dyn, dyn, 768) -> (
    raw.withDims(fn of (B: dim, T: dim) (x: tensor of (bfloat16, B, T, 768)) -> (
        def labeled = x.relabel of (batch: B, seq: T, d: 768) ()
        def mask = (tensor of (bfloat16, seqQ: T, seqK: T)).zeros()
        selfAttention of (B, T, 12, 64, 768) (labeled, wq, wk, wv, wo, mask)
    ))
)

# In-place SGD weight update via BIP053 const unique + FbipReusePass (zero array copy!)
def sgdStep of (S: shape) = fn (
    w: const unique tensor of (float, S...),
    grad: tensor of (float, S...),
    lr: float
): const unique tensor of (float, S...) -> (
    move(w) - lr * grad
)
```

### 1.3 Goals and non-goals

**Goals:**

* Catch rank mismatches, dimension mismatches, axis-swap bugs, invalid `reshape`/`slice`/`concat`/`einsum` shapes, silent unlabeled outer-broadcasting, and accidental mixed-precision upcasts **at compile time**.
* Promote `float16` and `bfloat16` to first-class core scalar types across Babble alongside dense `tensor` support.
* Keep Babble's grammar 100% predicate-free, zero `@parser::members`, single-bracket `()`, pure `PredictionMode.SLL`, and zero-breakage on the existing test corpus.
* Preserve Babble's `java.base`-only runtime boundary (`RuntimeBoundaryTestCase`) and deterministic multi-mode parity (`Interpreter`, `-O0`, `-O1`, `-O2`, and `BIP025` WebAssembly 3.0), while exposing a clean internal `TensorBackend` SPI for optional SIMD/FFM/GPU acceleration (`BIP018`).
* Pair immutable tensor value semantics with strict linear `unique` tracking (`BIP016`, `BIP053`) and `BIP014-I4` FBIP reuse so pure functional ML code (including autoregressive KV-cache updates and SGD steps) runs without redundant copies.
* Prove end-to-end real-world readiness by loading real **GGUF v3** model files — specifically targeting local **Google Gemma 4 E4B (`google/gemma-4-E4B`)** text inference (~4.5B effective / ~8B total parameters across 42 layers with Per-Layer Embeddings, alternating sliding-window local / global GQA with dual RoPE, shared KV cache layers, pre-/post-RMSNorm + QK-Norm, GeGLU FFN, and standard GGML quantizations `F32`/`F16`/`BF16`/`Q8_0`/`Q4_0`/`Q4_K`/`Q5_K`/`Q6_K`) — backed by a cross-target 64-bit `mmap` API (`std/io` `MappedRegion`/`MappedFile`) and zero-copy quantized `TensorStorage`.

**Non-goals (explicitly deferred to follow-on BIPs):**

* **Automatic differentiation (`grad`, `valueAndGrad`, `vjp`, `jvp`):** lives in a dedicated follow-up BIP (`BIP033-D13`); this proposal guarantees the core `Tensor` representation and `HIR` nodes are AD-ready with zero mutable `.grad` baggage.
* **High-level neural network library (`std/nn`):** reusable layers (`Conv2d`, `MultiHeadAttention`, `LayerNorm`), losses, and optimizers (`AdamW`) live in `std/nn` on top of BIP033's core primitives (`BIP033-D10`); `examples/gguf_infer/` implements its Gemma 4 E4B blocks directly in pure Babble.
* **User-level sub-byte scalar/tensor dtypes (`uint8`, `int4`, `fp8`) and sparse/ragged tensors:** read-only GGML quantized block storage (`Q8_0`, `Q4_0`, `Q4_K`, `Q5_K`, `Q6_K`) lives behind `TensorStorage` (`StorageFormat`) exposing a standard compute `DType` (`float`/`bfloat16`/`float16`) so dimensional safety works unchanged; first-class user-level sub-byte dtypes and sparse/ragged tensors are deferred (§12).
* **Multimodal `mmproj` encoders (vision, video, audio):** `examples/gguf_infer/` focuses on text-only GGUF inference first; multimodal `mmproj` encoders for Gemma 4 E4B are deferred as follow-on work on the same tensor engine (§12).
* **Static device placement types (`on gpu`):** execution placement stays inside the `TensorBackend` SPI, not in static tensor types (`BIP033-D11`).
* **General inequality / Presburger SMT proving (`0 <= i < N`):** index bounds and non-constant slice validity remain runtime checks (§6.2).

---

## 2. State of the Art

Before settling Babble's tensor design (§3), we survey how mainstream ML frameworks, tensor compiler IRs, systems languages, and statically typed functional array languages handle tensors. Hardware targets, accelerator microarchitectures, and raw benchmark numbers are deliberately **out of scope**; our focus is strictly on **language and API design** along two questions:

1. **Developer ergonomics & dimensional correctness:** Does the language or API let developers express tensor computations concisely while preventing rank/shape mismatches, equal-size axis swaps, silent broadcasting bugs, dtype mismatches, and view-aliasing errors — ideally at compile time — without semantic surprises between eager and compiled execution?
2. **Compiler optimization opportunities & preconditions:** Under what exact language/API conditions can a compiler legally perform **kernel/loop fusion**, **intermediate-buffer elimination**, **algebraic view simplification**, and **in-place buffer reuse** — and what language features break those optimizations?

### 2.1 The core tension in existing tensor ecosystems

Across the literature and production systems, tensor tooling splits along an acute ergonomics-versus-optimizability fault line:

* **Dynamic host-language frameworks** (TensorFlow, PyTorch, JAX) embed tensor APIs inside Python, gaining familiar imperative or NumPy-like ergonomics at the cost of **no static dimensional typing** in the host language. To recover cross-operator fusion and memory planning, they bolt on **staging or tracing compilers** (`@tf.function` / AutoGraph, `jax.jit` → `jaxpr`, `torch.compile` / TorchDynamo → FX → AOTAutograd → TorchInductor), which introduce graph breaks, trace-time side-effect pitfalls, recompilation guards, or functionalization overhead.
* **Tensor compiler IRs** (XLA / StableHLO) demonstrate that a **pure, value-semantic, statically shaped tensor IR** makes fusion and buffer reuse systematic — but provide no human-facing source language or nominal axis safety.
* **Compiled systems languages with MLIR integration** (Mojo + MAX) embed compile-time shape/layout parameters and ownership checking directly into the language, eliminating Python tracing overhead within kernels — yet split low-level layout-typed kernels from a separate high-level graph compiler for cross-operator fusion.
* **Statically typed functional array languages** (Dex, Futhark) prove that language-integrated static shape/index typing, enforced purity, and uniqueness/effect systems yield **both** compile-time dimensional safety and unconditional fusion/in-place reuse — though as specialized array DSLs rather than general-purpose OO/interop languages.

```mermaid
flowchart LR
    subgraph Dyn["Python-Hosted Frameworks"]
        TF["TensorFlow\n(@tf.function + AutoGraph)"]
        PT["PyTorch 2\n(TorchDynamo + AOTAutograd + Inductor)"]
        JAX["JAX\n(jax.jit -> jaxpr)"]
    end
    subgraph IR["Compiler IR Layer"]
        XLA["StableHLO / XLA\n(pure static HLO fusion)"]
    end
    subgraph Compiled["Compiled Static Languages"]
        MOJO["Mojo + MAX\n(TileTensor kernels + MAX Graph)"]
        DF["Dex & Futhark\n(static shapes/indices + pure fusion)"]
        BAB["Babble (BIP033)\n(static dims/labels + unique + HIR fusion)"]
    end

    TF -. "jit_compile=True\n(must infer shapes)" .-> XLA
    JAX -- "pure static jaxpr" --> XLA
    PT -- "bytecode guards +\nfunctionalization" --> PT
    MOJO -- "graph/kernel split" --> MOJO
```

### 2.2 Production ML frameworks, compiler IRs, and tensor languages

#### TensorFlow (`tf.Tensor`, `@tf.function`, `AutoGraph`)

* **Ergonomics & dimensional correctness (`[TF16]`, `[AG19]`, `[TFG]`):** TensorFlow 2 defaults to eager execution over dynamically typed `tf.Tensor` values with positional NumPy-style broadcasting. Partial static shape metadata can be attached via `tf.TensorSpec` / `input_signature`, but shape, rank, axis-swap, and broadcasting mistakes remain runtime (or trace-time) errors with no host-language dimensional type checker. To bridge eager ergonomics and whole-graph optimization, `@tf.function` combines tracing with **AutoGraph** (`[AG19]`), which rewrites Python AST control flow (`if`, `for`, `while`) into TensorFlow graph ops (`StatelessIf`, `tf.while_loop`). However, this dual execution model creates subtle semantic divergences documented in TensorFlow's own guide (`[TFG]`):
  * **Trace-time side effects:** Pure Python statements (prints, list mutations, counter increments) execute only when tracing a new `ConcreteFunction` and silently vanish on subsequent calls with matching signatures.
  * **Non-strict execution:** Graph execution prunes unused subgraphs, so an out-of-bounds operation (e.g., an unused `tf.gather`) that raises an error eagerly can silently disappear inside `@tf.function` (`[TFG]`).
  * **Polymorphic retracing:** Calling a `@tf.function` with varying Python arguments or tensor shapes triggers repeated tracing unless shapes are widened with `None` in `TensorSpec`.
* **Optimization & fusion conditions (`[TFG]`, `[XLA]`):** Inside `tf.Graph`, `Grappler` performs graph-level constant folding, layout, and arithmetic rewrites, while true **producer-consumer kernel fusion** requires lowering to XLA via `@tf.function(jit_compile=True)` or auto-clustering (`[XLA]`). XLA compilation succeeds **only** when every intermediate tensor's dimensions are statically inferrable without executing the computation (`jit_compile=True` enforces must-compile semantics and rejects data-dependent output shapes such as `tf.unique(x)`), and varying input shapes trigger recompilation on launch (`[XLA]`).

#### JAX (`jax.Array`, `jax.jit`, `jaxpr`, `jax.export`)

* **Ergonomics & dimensional correctness (`[JAX18]`, `[JAXD]`):** JAX pairs a NumPy-like API with **immutable** `jax.Array` values (functional indexed updates via `x.at[i].set(v)`) and composable function transformations (`jit`, `grad`, `vmap`). Immutability completely eliminates PyTorch-style view-aliasing and autograd-invalidation bugs. Yet because JAX is embedded in Python:
  * **No static dimensional or axis-label checking:** Rank, shape, and axis-swap errors surface only when tracing or executing. Developers routinely layer third-party runtime/trace-time annotation checkers such as `jaxtyping` (`[JXT]`) on top.
  * **Unenforced purity ("Sharp Bits", `[JAXD]`):** `jax.jit` assumes functions are referentially transparent, but Python cannot enforce purity; mutating global state or performing I/O inside a jitted function runs once at trace time and silently produces stale or dropped effects afterward.
  * **Structured control flow required:** Branching on a traced tensor value (`if x > 0:`) raises `TracerBoolConversionError`, requiring explicit `jax.lax.cond`, `jax.lax.scan`, or `jax.lax.while_loop` (`[JAXD]`).
  * **Shape polymorphism caveats (`[JAXD]`):** `jax.export` introduces symbolic dimension expressions (`export.symbolic_shape("a, b")`) to avoid re-tracing serialized functions, but exported functions still **recompile on demand for every concrete shape**, require every dimension variable to be linearly solvable from input array shapes (passing a standalone symbolic scalar `k` fails with `UnexpectedDimVar`, requiring dummy empty arrays like `i32[0, k]`), and define symbolic equality as total (`a == b` evaluates to `False` rather than inconclusive) — an explicitly documented unsoundness for conditionals like `if x.shape[0] != 1: return 1` (`[JAXD]`).
* **Optimization & fusion conditions (`[JAX18]`, `[JAXD]`, `[XLA]`):** Tracing a pure function with abstract `ShapedArray` tracers produces a first-order, statically typed, statically shaped A-normal form (**`jaxpr`**) lowered to StableHLO/XLA. Because the entire jitted region is pure, alias-free, and concretely shaped, **XLA systematically fuses elementwise/reduction chains and eliminates intermediate buffers** — *provided* shapes and `static_argnums` remain fixed (each new shape/dtype triggers a fresh trace and compile) and control flow stays inside `jax.lax`. In-place buffer reuse is opt-in via `donate_argnums` / `donate_argnames` (`[JAXD]`), which maps to XLA buffer aliasing, **but** ownership is checked only at runtime: reusing a donated array in caller Python code raises a runtime error instead of a compile-time error.

#### XLA / OpenXLA and StableHLO

* **Role & design (`[XLA]`, `[SHLO]`):** XLA is not an end-user programming language, but it defines the canonical compiler IR design point that TensorFlow, JAX, and PyTorch/XLA all target via **StableHLO** (`[SHLO]`). StableHLO is a formally specified, MLIR-based portability opset (~100 pure, value-semantic tensor operations with verifiers, type/shape inference, and multi-year compatibility guarantees) that XLA ingests and lowers to its internal HLO dialect (`[XLA]`).
* **Optimization & fusion conditions (`[XLA]`):** OpenXLA explicitly states that *"Fusion is XLA's single most important optimization"* (`[XLA]`): streaming producer-consumer operations (`tf.reduce_sum(x + y * z)`) without materializing intermediate tensors to memory, paired with algebraic simplification, CSE, reshape movement, dead-code elimination, and whole-program buffer assignment (`[XLA]`). Two IR invariants make this systematic:
  1. **Pure value semantics:** HLO operations never mutate inputs in place and carry no view-aliasing ambiguity inside the computation graph. Input-output buffer reuse is expressed explicitly at module boundaries (`SetUpAlias` / `ExecutionInput` ownership donation, with automatic copy-protection if the caller does not donate ownership at runtime, `[XLA]`).
  2. **Statically inferrable shapes:** XLA's fusion and static buffer-planning passes rely on statically known shapes; although StableHLO supports dynamic-shape representations, XLA must refine or specialize shapes before emitting fused code (`[XLA]`, `[JAXD]`).
* **Takeaway:** XLA proves that a **pure, value-semantic, statically shaped IR** is the ideal substrate for fusion and buffer planning — while leaving all ergonomics, static axis safety, purity enforcement, and ownership checking to the front-end language.

#### PyTorch (`torch.Tensor`, `torch.compile`, TorchDynamo, AOTAutograd, TorchInductor)

* **Ergonomics & dimensional correctness (`[PT24]`, `[PTD]`):** PyTorch popularized eager, define-by-run Python execution over **mutable** `torch.Tensor` objects with zero-copy strided views (`view`, `transpose`, `slice`, `expand`) sharing underlying storage. Arbitrary Python control flow, debugging, and dynamic shapes work seamlessly in eager mode, but at three correctness costs:
  * **Runtime-only positional shapes & silent broadcasting:** Shape errors fail only when executed; silent NumPy-style broadcasting (e.g., `(B, 1) + (B,) -> (B, B)`) and equal-size axis swaps go unchecked.
  * **Mutable view aliasing & autograd hazards:** Because views alias storage and operations like `add_()` mutate in place, mutating a view silently mutates every alias and can invalidate tensors saved for backward propagation (requiring runtime version-counter checks and manual `ctx.mark_dirty()` contracts in custom functions, `[PTD]`).
  * **Named Tensors ecosystem friction:** PyTorch introduced runtime Named Tensors (`refine_names`, inspired by `[RUSH19]`), but the feature remained at *Prototype* status (`[PTD]`) with incomplete operator coverage because retrofitting axis names onto thousands of existing positional operators creates pervasive boundary mismatches.
* **Optimization & fusion conditions (`[PT24]`, `[PTD]`):** Eager PyTorch dispatches one operator at a time with no cross-op fusion. PyTorch 2's **`torch.compile`** (`[PT24]`) recovers fusion without forcing users out of imperative Python via a three-stage stack:
  1. **TorchDynamo** hooks CPython's Frame Evaluation API to trace Python bytecode into **FX graphs** guarded by runtime checks (`TENSOR_MATCH` on type, dtype, device, shape, and contiguity) plus residual Python bytecode (`[PTD]`). **What breaks fusion:** Any **graph break** — data-dependent control flow, unsupported Python features, external C calls, or side effects — terminates the current FX graph and resumes in Python, splitting the computation into separate subgraphs across which **no fusion can occur** (`[PTD]`). Guard failures trigger recompilation.
  2. **AOTAutograd** traces forward and backward graphs via `FakeTensor` metadata, decomposes operators into a core ATen set, and runs **functionalization** (`torch.func.functionalize`, `[PTD]`): rewriting every in-place mutation (`add_`) and aliasing view (`view`) into functional, non-aliasing equivalents (`add`, `view_copy`) while tracking aliases out-of-line. Crucially, PyTorch must *synthetically reconstruct* functional purity before downstream fusion is even legal.
  3. **TorchInductor** lowers the functionalized graph into a loop-level IR with SymPy symbolic indexing (`SymInt`), fusing pointwise and reduction loops and planning in-place buffer reuse. Dynamic shapes are supported via automatic dynamic tracing or explicit `mark_dynamic` / `maybe_mark_dynamic` (`[PTD]`), though sizes `0` and `1` still specialize and guard violations recompile.

#### Mojo and Modular MAX (`TileTensor`, `comptime`, MAX Graph)

* **Ergonomics & dimensional correctness (`[MOJO]`):** Mojo is a compiled, MLIR-native systems language designed to eliminate Python's two-world split. Two language features directly address tensor ergonomics and safety:
  * **Syntactic separation of compile-time parameters `[...]` and runtime arguments `(...)`:** Structs and functions can be parameterized by element types (`dtype: DType`), `comptime` integer dimensions (including variadic `*dimensions: Int`), and structured layouts, enabling compile-time shape/dtype checks and `comptime for` specialization without runtime tracing (`[MOJO]`).
  * **Ownership and borrow origins (`Origin[mut]`, `mut`, `var`, `^`):** Single-owner value semantics with explicit move transfer (`^`) and tracked mutable/immutable references eliminate use-after-free and silent aliasing bugs (`[MOJO]`).
  * **Kernel-level tensor types (`TileTensor` / `OwnedTensor`):** Mojo's `TileTensor[mut, //, dtype, LayoutType, origin]` (replacing legacy `LayoutTensor`) couples a `DType`, a mixed compile-time/runtime `Layout` (`ComptimeInt` vs. runtime `Scalar` coordinates), and a borrowed storage origin (`origin_of(owned)`), supporting zero-copy `.tile()` views whose lifetimes cannot outlive their owner (`[MOJO]`).
  * **Gaps for high-level dimensional safety:** Mojo's core type system focuses on low-level coordinate-to-memory layouts rather than high-level ML dimensional invariants — it does not build in nominal axis labels, labeled-subset broadcasting, compile-time `einsum` checking, or automatic algebraic dimension equivalence (`D == H * K`, convolution output identities).
* **Optimization & fusion conditions (`[MOJO]`):** Within a single kernel, Mojo's `comptime` parameters and explicit layouts allow full static specialization and manual/tiled fusion with zero abstraction overhead. However, **automatic cross-operator fusion** across high-level neural-network layers lives in a separate layer — **Modular's MAX Graph compiler** (`max.graph` / `GraphCompiler`, `[MOJO]`), where models are built as graphs (typically via Python `max.graph` / `Module` APIs) with symbolic dimensions so `GraphCompiler` can fuse ops, select kernels, and invoke custom Mojo ops. Developers thus still navigate a **two-layer boundary** between high-level model graphs (where automatic cross-op fusion happens) and low-level Mojo kernels (where static layout/ownership typing lives).

### 2.3 Language-integrated dimensional safety and fusion: Dex, Futhark, and Python ergonomics libraries

Research array languages and Python ergonomics libraries illuminate the remaining halves of the design space:

* **Dex (`[DEX21]`):** Treats arrays as eagerly memoized functions over **typed index sets** (`n => a`), where distinct index types cannot be interchanged even when their runtime sizes coincide — statically eliminating both out-of-bounds indexing and equal-length axis swaps. Explicit pointful `for i. ...` comprehensions make **loop fusion a straightforward inlining pass** rather than a fragile graph-tracing problem, while a fine-grained typed `Accum` effect supports safe in-place updates and parallelism-preserving reverse-mode AD.
* **Futhark (`[FUT17]`, `[FUT21]`):** A purely functional, statically typed array language combining Hindley-Milner **size-dependent types** (`[n][m]f32`, verifying array-size compatibility statically across function boundaries, `[FUT21]`) with **uniqueness types** (`*[]f32`, statically guaranteeing a single live reference so in-place array updates remain referentially transparent, `[FUT17]`). Because all second-order array combinators (`map`, `reduce`, `scan`) are statically pure and size-checked, Futhark's compiler performs aggressive producer-consumer **SOAC loop fusion** and in-place reuse unconditionally — with zero graph breaks, zero tracing divergence, and zero runtime buffer-donation crashes.
* **NamedTensor (`[RUSH19]`), Einops (`[EIN22]`), and `jaxtyping` (`[JXT]`):** Three widely adopted ergonomics proposals inside Python highlight exactly what developers want — and where host-language limits bite:
  * Rush's *Tensor Considered Harmful* (`[RUSH19]`) diagnosed the core pathologies of positional tensors (implicit axis conventions, silent positional broadcasting, index-by-comment) and proposed human-readable dimension names with name-matched broadcasting; its subsequent prototype in PyTorch showed that retrofitting names onto an untyped positional ecosystem stalls unless labels are lightweight, zero-cost, and seamlessly interoperable with unlabeled generic ops.
  * **Einops** (`[EIN22]`) popularized self-documenting, structure-checked Einstein-like rearrangements and contractions across PyTorch, JAX, and TensorFlow — catching rank and split errors clearly, though still only at **runtime**.
  * **`jaxtyping`** (`[JXT]`) brought concise symbolic-dimension annotations (`Float32[Array, "batch seq d"]`) to Python, while explicitly documenting why Python's static type checkers (`mypy`, `pyright`, PEP 646 variadic generics) cannot practically verify shape arithmetic (`concat`, `stack`, broadcasting, `reshape`) statically, confining verification to runtime or trace-time checks.

### 2.4 Comparative summary matrix

|                       System                        |                        Shape & rank checking                         |                          Axis identity / swap safety                          |                               Broadcasting rules                               |                       Mutability, views & aliasing                       |                    Eager vs. compiled fidelity                    |                               Kernel / loop fusion & what breaks it                                |                    In-place buffer reuse safety                    |
|-----------------------------------------------------|----------------------------------------------------------------------|-------------------------------------------------------------------------------|--------------------------------------------------------------------------------|--------------------------------------------------------------------------|-------------------------------------------------------------------|----------------------------------------------------------------------------------------------------|--------------------------------------------------------------------|
| **TensorFlow** (`[TF16]`, `[AG19]`, `[TFG]`)        | Runtime / trace-time (`TensorSpec` hints)                            | Positional only                                                               | Implicit positional (NumPy-style)                                              | Immutable `Tensor` + mutable `Variable`                                  | Divergent (trace-only side effects, non-strict pruning)           | XLA via `jit_compile=True` / auto-clustering; breaks on uninferrable shapes (`tf.unique`)          | XLA buffer assignment inside compiled cluster                      |
| **JAX** (`[JAX18]`, `[JAXD]`)                       | Runtime / trace-time (optional `jaxtyping` `[JXT]`)                  | Positional only                                                               | Implicit positional (NumPy-style)                                              | Immutable `jax.Array` (alias-free)                                       | Divergent if impure (unenforced purity; `lax` control flow)       | `jaxpr` → XLA fusion; breaks outside `jit`, on host callbacks, or shape changes (recompiles)       | `donate_argnums` (opt-in, **runtime error** if reused)             |
| **XLA / StableHLO** (`[XLA]`, `[SHLO]`)             | Static IR verifier (no user language)                                | Positional only                                                               | Explicit `broadcast_in_dim` in IR                                              | Pure value-semantic IR (zero internal aliasing)                          | N/A (compiler IR)                                                 | Whole-graph HLO fusion; requires statically inferrable shapes                                      | Explicit `SetUpAlias` + runtime copy-protection fallback           |
| **PyTorch 2** (`[PT24]`, `[PTD]`)                   | Runtime (`SymInt` guards under `compile`)                            | Positional (`NamedTensor` prototype, partial op coverage)                     | Implicit positional (NumPy-style)                                              | Mutable `Tensor` + aliased zero-copy views                               | Guarded bytecode trace (preserves Python semantics via fallback)  | TorchDynamo + AOTAutograd **functionalization** + Inductor; **breaks at every graph break**        | Inductor buffer planning post-functionalization                    |
| **Mojo + MAX** (`[MOJO]`)                           | Static `[comptime]` dims/layouts in Mojo; symbolic dims in MAX Graph | Positional / layout-indexed (no nominal labels)                               | Explicit kernel indexing; graph-level ops in MAX                               | Owned values + borrow-checked `Origin[mut]` views (`TileTensor`)         | Compiled AOT (no Python tracing in Mojo)                          | Manual/tiled in Mojo kernels; automatic cross-op fusion in separate **MAX Graph** layer            | Compile-time ownership & mutable references (`mut` / `var` / `^`)  |
| **Dex / Futhark** (`[DEX21]`, `[FUT17]`, `[FUT21]`) | **Static** (typed index sets / size-dependent types)                 | **Static** in Dex (typed index sets); positional in Futhark                   | Explicit / indexed (no silent outer-broadcast)                                 | Pure immutable + typed `Accum` (Dex) / uniqueness `*[]T` (Futhark)       | Single compiled semantics (100% pure)                             | Unconditional loop/SOAC fusion (inlining / pure combinators); zero graph breaks                    | **Compile-time verified** (uniqueness types / `Accum` effect)      |
| **Babble (`BIP033`)**                               | **Static** (`dim`, `Shape...`, E-graph algebra, strict `dyn`)        | **Static optional nominal labels** (erased at runtime, preserved by generics) | Scalar + **labeled-subset** implicit; unlabeled mismatches rejected statically | **Immutable `const` value semantics** + zero-copy views + `const unique` | **100% eager parity** across Interpreter, `-O0`/`-O1`/`-O2`, Wasm | Direct **`HIR` fusion** (`TensorFusionPass`) + E-graph view rewrites; zero tracing or graph breaks | **Compile-time verified** `const unique` + `FbipReusePass` (`O10`) |

### 2.5 Synthesis: lessons applied directly to `BIP033`

Babble's existing compiler architecture — static typing, pure-by-default effects (`BIP016`), linear `unique` ownership (`BIP007`/`BIP016`), `FbipReusePass` (`BIP014-I4`), AST-free `HIR` (`BIP014-I1`), and the zero-dependency `org.babblelang.ir.egraph` core (`BIP027-I2`) — lets `BIP033` synthesize the strongest lessons from every system above without inheriting their host-language compromises:

1. **Compile-time dimensional safety without library-stub ceilings (`BIP033-D2`, `D3`, `D4`):** Combining Futhark's size-dependent types (`[FUT21]`) with `org.babblelang.ir.egraph` equality saturation solves the exact shape-arithmetic gap (`concat`, `reshape` product checks, `D == H * K`, convolution output formulas) that `jaxtyping` (`[JXT]`) and JAX `export` (`[JAXD]`) cannot check statically, while strict one-way `dyn` subtyping + `withDims` cleanly bridges runtime-sized batches without unsound symbolic equality.
2. **Zero-cost nominal axis labels without PyTorch's ecosystem fragmentation (`BIP033-D6`, `D9`):** Applying Rush's named-axis and name-matched broadcasting insights (`[RUSH19]`) and Einops's structural clarity (`[EIN22]`) at **compile time** — with covariant erasure to unlabeled parameters and automatic label preservation through polymorphic `dim`/`shape` variables — prevents equal-size axis swaps (`batch: 32` vs. `heads: 32`) and silent `(B, 1) + (B,)` outer broadcasts while keeping every generic helper 100% reusable and incurring zero runtime overhead.
3. **Pure immutable values + statically checked `unique` ownership (`BIP033-D8`):** Adopting JAX/XLA/Futhark's immutable value semantics eliminates PyTorch's mutable view-aliasing bugs and AOTAutograd's functionalization machinery (`[PT24]`). Unlike JAX, Babble's `EffectChecker` **enforces purity statically** and tracks **linear `unique` tensor ownership at compile time**, turning JAX/XLA's runtime-checked `donate_argnums` (`[JAXD]`, `[XLA]`) into Futhark-style compile-time-verified FBIP in-place buffer reuse (`BIP014-I4`).
4. **Direct `HIR` fusion with single-language eager semantics (`BIP033-D12`, `D13`):** Because tensors, shapes, and purity are first-class in `HIR`, elementwise loop fusion (`TensorFusionPass`), E-graph view simplification, static shape-check elimination, and future functional reverse-mode AD operate directly on compiled Babble code — avoiding TensorFlow's non-strict trace divergence (`[TFG]`), PyTorch's bytecode graph breaks (`[PTD]`), and Mojo+MAX's graph-vs-kernel language split (`[MOJO]`).

---

## 3. Settled Design Decisions

|        ID        |                     Topic                     |                                                                                                                                                                                                                                                                                                                                            Decision                                                                                                                                                                                                                                                                                                                                            |
|------------------|-----------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`BIP033-D1`**  | Target workload                               | **ML & deep-learning first (anchored by local GGUF / Gemma 4 E4B inference):** optimize core tensor semantics, dtypes, broadcasting, contractions, `mmap`/quantized weight loading, KV-cache FBIP reuse, and optimization/autograd hooks around real neural-network inference and training workloads (while naturally serving general numerical/linear-algebra code).                                                                                                                                                                                                                                                                                                                          |
| **`BIP033-D2`**  | Dimensional-safety paradigm                   | **Positional shapes with static constants, symbolic `dim` vars, dynamic `dyn`/`dyn...`, rank-polymorphic `Shape...` prefixes, and optional nominal axis labels:** axis order is explicit (matching memory layout and `matmul`), symbolic vars and labels prevent accidental swaps even on equal numeric sizes, and named contractions/broadcasts build directly on top.                                                                                                                                                                                                                                                                                                                        |
| **`BIP033-D3`**  | Dimension arithmetic & solver                 | **Algebraic dimension expressions (`+`, `-`, `*`, `/`) with deterministic canonicalization + E-graph equality saturation** (reusing `org.babblelang.ir.egraph`, `BIP027-I2`) and explicit equality constraints (`D == H * K`, `M * N == P * Q`). Zero external SMT dependencies; covers `concat`, slicing, head splitting/flattening, and conv/pool output formulas.                                                                                                                                                                                                                                                                                                                           |
| **`BIP033-D4`**  | Dynamic dimensions & bridging                 | **Strict one-way subtyping + explicit narrowing + existential capture / `withDims`:** static dims widen to `dyn` (fixed rank widens to `dyn...`); `dyn` never silently narrows to a static dim (compile error; requires `is`/`as` or `withDims`). Unconstrained single-occurrence fresh `dim` params may capture `dyn` at call sites (widening escaping dims back to `dyn`), while multi-tensor equality (`B` shared across `q` and `k`) requires explicit `withDims` + `as`/`is`. `TypeAlgebra` remains 100% type-level (zero value-dependent local bindings).                                                                                                                                |
| **`BIP033-D5`**  | Grammar & surface syntax                      | **Flat core keyword syntax in Babble's single-bracket `()` pure-`SLL` grammar:** `tensor of (float, B, T, D)`, `tensor of float` (0-D), `tensor of (float, batch: B, seq: T)`, `tensor of (float, Batch..., In)`, `tensor of (float, dyn, 768)`, kinded params `of (Batch: shape, B: dim, D: dim == H * K)`, and `of (...)` for shape/type-transforming methods (`reshape of (...) ()`, `broadcast of (...) ()`, `relabel of (...) ()`, `cast of U ()`). Only `tensor`, `float16`, `bfloat16` are new reserved lexer tokens (`memberName`-exempted per `BIP069-D10`); `dim`, `shape`, `dyn` stay contextual identifiers (zero breakage on existing corpus). Zero new operator tokens (no `@`). |
| **`BIP033-D6`**  | Optional nominal axis labels                  | **Directional + label-preserving generics:** distinct labels never match (`h: 224 != w: 224`); labeled axes widen to unlabeled parameters, and polymorphic `dim`/`shape` vars (`S...`, `N`) preserve captured labels into return types; unlabeled axes require explicit `.relabel of (...) ()` (or `as`/factory) to enter a labeled parameter.                                                                                                                                                                                                                                                                                                                                                 |
| **`BIP033-D7`**  | Element dtypes & `float16`/`bfloat16` scalars | **Promote `float16` and `bfloat16` to full core scalar types** across Babble (expanding core scalars from 9 to 11; unboxed `short` carrier, `Float16`/`BFloat16 extends Number` wrappers, contextual literals + `f16`/`bf16` suffixes). Valid tensor dtypes are the 9 non-null dense primitives `{byte, short, int, long, float16, bfloat16, float, double, bool}`. Scalar widening forms a DAG `float16 -> float -> double` and `bfloat16 -> float -> double` (never between `float16` and `bfloat16`); **tensor-tensor ops require identical dtypes** (explicit `.cast of U ()`), while numeric literals and matching scalars contextually adapt to the tensor's dtype.                      |
| **`BIP033-D8`**  | Mutability, views & ownership                 | **Immutable `const` value semantics by default (`BIP053`):** value `==`/`!=`, bare return/stored defaults to `const shared` (`Send`→`Sync`), `mut tensor` is rejected statically, zero-copy strided views (`slice`, `transpose`, `reshape`, `broadcast`, `unfold`, `relabel`) are always `pure deterministic` and alias-safe, while `AliasHeap` tracks strict linear `const unique`/`MOVED` ownership on tensors so `BIP014-I4` FBIP (`O10`) safely reuses contiguous non-view buffers in place, paired with `.fromUnique(move(arr))` and `.builder()` for zero-copy imperative construction.                                                                                                  |
| **`BIP033-D9`**  | Operators, broadcasting & contractions        | **Elementwise `+`, `-`, `*`, `/` + unary `-`** (plus `+=`/`-=`/`*=`/`/=` on `BIP034` `var` bindings); `==`/`!=` are scalar `bool` value equality; elementwise `.eq`/`.lt`/`.gt`/`.le`/`.ge` return `tensor of (bool, ...)`. **Scalar + labeled-subset implicit broadcast** (including same-label static `1` expansion on fully labeled shapes, e.g., `seqK: 1` → `seqK: T`), while unlabeled rank/size-1 mismatches require explicit `.broadcast of (...) ()`. Method-based `x.matmul(w)`, `x.matmulAccum of Acc (w)`, `.dot(w)`, and compile-time checked `tensor.einsum(...)` / `tensor.contract(...)`.                                                                                      |
| **`BIP033-D10`** | Core primitives vs. `std/nn`                  | **Minimal, complete core primitive set on `tensor`** (factories including `fromMmap`, structural views including `unfold`/`relabel`/`repeatInterleave`/`sliceUpdate`, elementwise math/comparisons including `rsqrt`/`gelu`/`sigmoid`/`silu`, reductions, `topk`, `matmul`, `matmulAccum`, `dot`, `einsum`, `contract`, `gather`, `where`, `cast`, `withDims`, `for` iteration); high-level ML ops (`relu`, `softmax`, `layerNorm`, `rmsNorm`, `conv2d`, `attention`, losses, optimizers) live in pure Babble (`std/nn` / `examples/gguf_infer/`) with optional `TensorBackend` fast-paths.                                                                                                    |
| **`BIP033-D11`** | Runtime storage, `mmap` & `TensorBackend` SPI | **Pure `java.base`-only strided primitive-array + quantized `mmap` baseline** (`Tensor`, `TensorStorage` with `StorageFormat`, `QuantizationKernels`, `TensorShapeException`, `JvmCpuTensorBackend`) paired with a cross-target 64-bit `std/io` `MappedRegion`/`MappedFile` API (direct JDK 25 `java.lang.foreign.MemorySegment`/`Arena` per `BIP074`, `wasm-js` paged binary host bridge, `wasm-bare` `BytesMappedRegion`) guaranteeing 100% parity across `Interpreter`, `-O0`/`-O1`/`-O2`, `babblec`, and `BIP025` Wasm, behind an internal `TensorBackend` SPI so target-gated accelerators (`BIP018` Vector API SIMD, Panama FFM BLAS/GPU) plug in cleanly without static device types.   |
| **`BIP033-D12`** | Execution & optimization model                | **Eager execution semantics everywhere** (identical across modes, exact error lines), paired with `BIP014`/`BIP039` unified `HIR` compile-time elementwise loop fusion, E-graph tensor view simplification, static shape-check elimination, small fixed-shape SROA (`O9`), and `BIP014-I4` FBIP buffer reuse (`O10`).                                                                                                                                                                                                                                                                                                                                                                          |
| **`BIP033-D13`** | Automatic differentiation                     | **Dedicated follow-up BIP:** zero mutable `.grad` / `requiresGrad` fields on core `Tensor`; immutable pure tensors and structured `HIR` tensor nodes are designed upfront for clean functional JAX-style AD (`grad`, `valueAndGrad`, `vjp`, `jvp`).                                                                                                                                                                                                                                                                                                                                                                                                                                            |

---

## 4. New Core Scalar Types: `float16` and `bfloat16` (`BIP033-D7`)

ML training and inference rely heavily on 16-bit floating-point formats: IEEE-754 binary16 (`float16`, high 10-bit precision for inference/graphics) and Google Brain float16 (`bfloat16`, full `float32` exponent range for stable deep-learning training). Promoting both to full core scalar types expands Babble's scalar roster from 9 (`BIP011`) to 11 (`byte`, `short`, `int`, `long`, `float16`, `bfloat16`, `float`, `double`, `bool`, `char`, `string`), making scalar math, tensor element extraction (`t.get(...)`), constants, and user-defined ML helpers completely uniform.

### 4.1 Bit formats and exact arithmetic

|    Type    |      Format       | Sign / Exp / Mantissa |                     Range                     |                                      JDK 21 `java.base` Conversion                                       |
|------------|-------------------|-----------------------|-----------------------------------------------|----------------------------------------------------------------------------------------------------------|
| `float16`  | IEEE-754 binary16 | 1 / 5 / 10            | $\pm 65504$, min normal $6.10 \times 10^{-5}$ | `Float.float16ToFloat(short)` / `Float.floatToFloat16(float)` (hardware F16C/FP16 intrinsics on JDK 21+) |
| `bfloat16` | Brain float16     | 1 / 8 / 7             | $\pm 3.39 \times 10^{38}$ (matches `float`)   | `Float.intBitsToFloat((bits & 0xFFFF) << 16)` and round-to-nearest-even bit-twiddle preserving quiet NaN |

**Exact single-rounding arithmetic property:** For both `float16` (11-bit significand) and `bfloat16` (8-bit significand), binary32 (`float`, 24-bit significand) satisfies $24 > 2p + 1$ ($24 > 23$ and $24 > 17$). Consequently, widening both operands to `float`, computing `+`, `-`, `*`, `/`, or `sqrt` in `float`, and rounding back once to `float16` / `bfloat16` produces the **bit-exact** IEEE-754 / bfloat16 rounded result with zero double-rounding error across every hardware platform (`Interpreter`, JVM bytecode, and Wasm).

### 4.2 Literals, conversions, and numeric promotion DAG

* **Suffix literals:** `1.5f16` / `1.5F16` (`FLOAT16_LIT`) and `1.5bf16` / `1.5BF16` (`BFLOAT16_LIT`), sharing `DEC_DIGITS` / `HEX_DIGITS` / `DEC_EXP` / `BIN_EXP` (`BIP069-D8` underscores & hex floats) and placed ahead of `FLOAT_LIT` and `DOUBLE_LIT` in `Babble.g4` so longest-match lexing resolves them unambiguously with zero predicates.
* **Contextual numeric literals (`BIP011-D3`):** Just as `def b: byte = 10` adapts integer literals to `byte`, `def x: bfloat16 = 1.5`, `def y: float16 = 0`, and `t * 0.5` (where `t: tensor of (bfloat16, ...)`) adapt numeric literals directly to `bfloat16` / `float16` at compile time, reporting an overflow error if a constant literal exceeds `float16`'s finite range ($\pm 65504$).
* **Explicit conversions (`BIP011-D3`):** `float16(x)` and `bfloat16(x)` join `byte(x)`..`string(x)` in `builtins.ba`, accepting any numeric scalar (`byte | short | int | long | float16 | bfloat16 | float | double | java.lang.Number`) or decimal `string` (`pure`, `nothrow` for numeric inputs). Existing scalar conversion axioms in `builtins.ba` (`byte`, `short`, `long`, `float`) add `float16 | bfloat16` to their parameter unions.
* **Scalar widening DAG:** Extends `BIP011-D4`'s linear chain into a small join-semilattice with `float` as the least upper bound of both 16-bit formats:

```mermaid
flowchart LR
    byte --> short --> int --> long --> float --> double
    float16 --> float
    bfloat16 --> float
```

* `float16` and `bfloat16` **never implicitly convert to each other** (neither is a precision/range superset of the other; `float16(x)` or `bfloat16(x)` must be written explicitly).
* Binary arithmetic between `float16` and `float16` yields `float16`; between `bfloat16` and `bfloat16` yields `bfloat16`; between `float16` and `bfloat16` is a **type error** (`Cannot mix float16 and bfloat16: convert explicitly`); between either 16-bit float and `float`/`double` widens to `float`/`double` (and with `byte`/`short`/`int`/`long` widens to `float`, preserving integer precision rather than silently losing bits in `bfloat16`'s 7-bit mantissa).
* In `org.babblelang.analysis.PrimitiveKind`, binary promotion replaces the linear `numericRank()` lookup with `PrimitiveKind.binaryPromote(PrimitiveKind a, PrimitiveKind b)` reflecting this DAG directly.
* **Strict tensor mixed-dtype rule:** Unlike scalars, **tensor-tensor binary operations and contractions require identical element dtypes**:

```babble
def a: tensor of (bfloat16, 4, 8) = ...
def b: tensor of (float, 4, 8) = ...
# a + b                       # Type error: tensor dtype mismatch (bfloat16 vs float; use .cast of float ())
def c = a.cast of float () + b # OK: tensor of (float, 4, 8)
def d = a * 0.5                # OK: contextual literal 0.5 adapts to bfloat16 -> tensor of (bfloat16, 4, 8)
def s: bfloat16 = 2.0bf16
def e = a * s                  # OK: matching scalar -> tensor of (bfloat16, 4, 8)
```

### 4.3 JVM representation, `PrimitiveKind` & `Bootstrap` disambiguation

* **Boxed wrappers (`java.base` only):** `org.babblelang.runtime.Float16` and `org.babblelang.runtime.BFloat16` (`public final class ... extends Number implements Comparable<...>`) hold `private final short bits` and provide `fromBits(short)`, `rawBits()`, `floatValue()`, `doubleValue()`, and Babble total-order `==`/`compareTo` (`Float.compare` parity). Extending `java.lang.Number` integrates automatically with `Values.hash`, `Values.same` (`isPlain`), `Values.toDouble`, and `Values.isBuiltin` (`"float16"` / `"bfloat16"`), while remaining fully compatible with JEP 401 Valhalla value classes (`BIP018-P4`).
* **Unboxed storage (`RM001` / `BIP011-D13`):** `PrimitiveKind` gains `FLOAT16` and `BFLOAT16` (10 unboxed JVM kinds total), both carried unboxed in JVM `short` (`S`) locals, compiled class/record fields, direct/static/`$spec`/interface `bm$<name>$spec` calls, `SelfTailCall`s, and `Float16Cell` / `BFloat16Cell` closure cells in `org.babblelang.runtime`.
* **Disambiguating `short`, `float16`, and `bfloat16` across the `S` JVM descriptor:**
  * Because `short`, `float16`, and `bfloat16` all use JVM descriptor `S`, naive `MethodHandle.asType` conversion in `Bootstrap.TypedCallCache`'s generic fallback or `Bootstrap.SelectCache`'s field getter would box raw `short` bits into `java.lang.Short` instead of `Float16` / `BFloat16` (and fail unboxing with `ClassCastException`).
  * Therefore:
    1. **Direct static calls, interface `$spec` calls, `record` constructors/fields, locals, cells, and tail calls** know the exact `PrimitiveKind` at compile time and pass/store raw `short` (`S`) bits directly with zero boxing.
    2. **Compiled overload sets (`BIP021`)** that differentiate two `S`-carried kinds mangle `$spec` method names with kind tags (e.g., `$spec$f16`, `$spec$bf16`).
    3. **Dynamic `invokedynamic` call/select sites (`Bootstrap.typedCall`, `Bootstrap.select`):** when a higher-order `typedCall` site has any `FLOAT16` or `BFLOAT16` parameter or return, `CallEmitter` emits `Bootstrap.typedCallTagged` with a constant kind-tag string so `TypedCallCache`'s generic fallback boxes/unboxes through `Float16.fromBits`/`rawBits` and `BFloat16.fromBits`/`rawBits` (never `java.lang.Short`). Likewise, `ClassShape` records field `PrimitiveKind` so `SelectCache` wraps `FLOAT16`/`BFLOAT16` fields on dynamic reads.
* **E-graph & constant pool alignment (`BIP027-I2`):** `ENode.isFloating()` adds `FLOAT16` and `BFLOAT16`, and `ENode.literalHash` / `literalEquals` compare `Float16.rawBits()` / `BFloat16.rawBits()` to preserve `-0.0` vs. `+0.0` and NaN fidelity; `ENode.isReflexiveEq()` holds automatically via `kind.isPrimitive()`.
* **Arrays vs. tensors (`BIP020` alignment):** `array of short` is JVM `short[]`. To keep `is array of short` vs. `is array of float16` vs. `is array of bfloat16` runtime-exact without colliding on `[S`, `array of float16` erases to `Float16[]` and `array of bfloat16` erases to `BFloat16[]` (becoming flattened in Valhalla `BIP018-P4`), whereas `tensor of (float16, ...)` and `tensor of (bfloat16, ...)` store **dense unboxed `short[]`** inside `TensorStorage` tagged with `DType.FLOAT16` / `DType.BFLOAT16` — zero per-element boxing in tensors on JDK 21 today.

---

## 5. Grammar & Surface Syntax (`BIP033-D5`)

Babble's grammar invariants (`BIP012`) are non-negotiable: **zero `@parser::members`, zero semantic predicates, single bracket type `()`, and pure `PredictionMode.SLL`** across every `.ba` and `.batest.md` file (`ParserGrammarTestCase`).

### 5.1 Keyword budget and corpus compatibility

Scanning the entire repository (`babble-tests/src/test/batest/`, `examples/`, `babble-core/src/main/java/org/babblelang/axioms/`) confirms that `dyn` is heavily used as a test helper (`def dyn = fn (v: any): any -> (v)`) and `shape` is used as a local variable, whereas `tensor`, `float16`, and `bfloat16` have **zero** collisions.

Therefore:

* **Only 3 new reserved lexer tokens:** `TENSOR: 'tensor'`, `FLOAT16_KW: 'float16'`, `BFLOAT16_KW: 'bfloat16'` — all three exempted in `memberName` (so `.tensor`, `.float16`, `.bfloat16` remain valid member names). `FLOAT16_KW` and `BFLOAT16_KW` join `coreScalarKeyword` (automatically available in `coreTypeKeyword`, `axiomTarget`, and `# coreScalarRef`); `TENSOR` joins `coreCollectionKeyword` (automatically available in `coreTypeKeyword` and `# coreCollection`, where `CallSolver.applyTypes` dispatches `"tensor"` to `TensorTypes` for variable-arity `of` application).
* **Zero breakage from `dim`, `shape`, `dyn`:** `dim`, `shape`, and `dyn` are **NOT** reserved lexer keywords. They remain ordinary `ID` tokens recognized contextually by `TypeAnnotations` inside kind annotations (`B: dim`, `Batch: shape`) and `dimExpr` positions (`tensor of (float, dyn, 768)`, `dyn...`). Existing `def dyn = ...`, `def shape: Shape = ...`, `t.shape()`, and `t.dim(0)` work untouched.
* **Zero new operator tokens:** matrix multiplication uses `x.matmul(w)` (`BIP033-D9`); no `@` token is added.

### 5.2 Exact `Babble.g4` additions and `SLL` disjointness proof

```antlr
// 1. Core keywords (all exempted in memberName via BIP069-D10)
coreScalarKeyword: BYTE | SHORT | INT_KW | LONG_KW | FLOAT16_KW | BFLOAT16_KW
                 | FLOAT_KW | DOUBLE_KW | BOOL_KW | CHAR_KW | STRING_KW;

coreCollectionKeyword: LIST | SET | SORTEDSET | MAP | SORTEDMAP | ENTRY | ARRAY | TENSOR;

// 2. Half-precision float literals (reusing BIP069-D8 fragments; placed BEFORE FLOAT_LIT and DOUBLE_LIT)
FLOAT16_LIT
    : ( DEC_DIGITS '.' DEC_DIGITS DEC_EXP?
      | DEC_DIGITS DEC_EXP?
      | '0' [xX] HEX_DIGITS ('.' HEX_DIGITS)? BIN_EXP
      ) ('f16' | 'F16')
    ;
BFLOAT16_LIT
    : ( DEC_DIGITS '.' DEC_DIGITS DEC_EXP?
      | DEC_DIGITS DEC_EXP?
      | '0' [xX] HEX_DIGITS ('.' HEX_DIGITS)? BIN_EXP
      ) ('bf16' | 'BF16')
    ;

expression: ... ;
nonOrExpr: ...
         | FLOAT16_LIT                                        # float16Literal
         | BFLOAT16_LIT                                       # bfloat16Literal
         ... ;

// 3. Kinded type parameters, variadic packs (BIP059), and algebraic dimension constraints
typeParam: ID rest=ELLIPSIS? (':' type ('==' NL* dimExpr)?)?  # namedTypeParam
         | dimExpr '==' NL* dimExpr                           # dimConstraintParam
         ;

// 4. Unified type & dimension arguments (trailing commas via BIP069-D11; postfix pack via BIP059-D3)
typeArguments: '(' NL* (typeArg (NL* ',' NL* typeArg)* (NL* ',')?)? NL* ')'
             | capPrefix? nonParenNullableType
             | INT
             ;

typeArg: label=ID ':' NL* dimExpr                             # labeledDimArg
       | dimExprNonType                                       # dimExprArg
       | type pack=ELLIPSIS?                                  # typeOrDimRefArg
       ;

// Full precedence-exact dim expressions (* and / tighter than + and -; NL* only after operators):
dimExpr: dimMul (op=('+' | '-') NL* dimMul)*;
dimMul:  dimAtom (op=('*' | '/') NL* dimAtom)*;
dimAtom: INT
       | ID
       | '(' NL* dimExpr NL* ')'
       ;

// Precedence-exact dim expressions GUARANTEED disjoint from `type`
// (every derived string contains at least one INT or one +, -, *, / operator):
dimExprNonType: dimMulNonType (op=('+' | '-') NL* dimMul)*
              | dimAtomId (op=('+' | '-') NL* dimMul)+
              ;

dimMulNonType:  dimAtomNonType (op=('*' | '/') NL* dimAtom)*
              | dimAtomId (op=('*' | '/') NL* dimAtom)+
              ;

dimAtomNonType: INT
              | '(' NL* dimExprNonType NL* ')'
              ;

dimAtomId:      ID
              | '(' NL* dimAtomId NL* ')'
              ;

// 5. `simpleType` (BIP069-D5) attaches `?`/`!` locally before `OF typeArguments` (and supports `INT`)
simpleType
    : scalar=coreScalarKeyword scalarBounds? nullMod=('?' | '!')? (OF typeArguments)?
    | typeName nullMod=('?' | '!')? (OF typeArguments)?
    ;
```

**Formal `PredictionMode.SLL` disjointness proof:**

1. **`typeParam`:** `namedTypeParam` has `ID` followed by `...` (`BIP059`), `:`, `,`, `)`, or `NL`, whereas `dimConstraintParam` either starts with `INT` / `(` or has `ID` followed by `+`, `-`, `*`, `/`, or `==` (`NL*` is permitted only *after* operators, never before, matching `Babble.g4`). The two alternatives are strictly LL(2)-disjoint. Thus `of (B: dim, H: dim, K: dim, D: dim == H * K)` and `of (M: dim, N: dim, P: dim, Q: dim, M * N == P * Q)` parse deterministically with zero `where` keyword.
2. **`typeArg`:** The three alternatives recognize strictly disjoint token languages:
   * `labeledDimArg` starts with `ID ':'`, which never starts `type` or `dimExpr` (`fn (...)` starts with `FN`).
   * `dimExprArg` (`dimExprNonType`): by structural induction, every string in $L(\text{dimExprNonType})$ contains at least one token in `{INT, '+', '-', '*', '/'}` and contains zero `OF` tokens; conversely, no `OF`-free string in $L(\text{type})$ contains any token in `{INT, '+', '-', '*', '/'}` (types use only `|` and `&`). Hence $L(\text{dimExprNonType}) \cap L(\text{type}) = \emptyset$. Within `dimExprNonType` and `dimMulNonType`, `dimAtomNonType` vs. `dimAtomId` are likewise disjoint, while preserving exact arithmetic precedence (`2 + 3 * N` parses as `2 + (3 * N)`, `A * B + C` as `(A * B) + C`, and `(H + 2 * P - K) / S + 1` as `((H + (2 * P) - K) / S) + 1`).
   * `typeOrDimRefArg` (`type pack=ELLIPSIS?`) parses all types, variadic packs (`Args...`, `BIP059`), shape spreads (`Batch...`, `dyn...`), AND bare `ID` / `(ID)` atoms (`B`, `dyn`, `float`), which `TypeAnnotations` classifies cleanly as `Type`, `DimExpr`, or `ShapeItem.Spread` using the target parameter's kind and trailing `...` (`ELLIPSIS`).
3. **Uniform `of` application:** Because `simpleType` and `typeArguments` share `typeArg`, both type annotations (`Vec of (float, 3)`, `Mat of (bfloat16, H * K, Out)`, `Linear of (768, 3072)`, `SquareMatrix of 4`) and expression-level type/shape applications (`(tensor of (float, B, T + 1)).zeros()`, `x.reshape of (batch: B, seq: T, d: D) ()`, `b.broadcast of (Batch..., Out) ()`, `x.relabel of (batch: B, seq: T, d: 768) ()`, `masked.cast of float ()`, `makeCausalMask of 64 ()`) parse through one unified rule with zero expression-grammar hacks.

### 5.3 Formatting and REPL `classify`

* **Formatter:** `tensor of (float, B, T, D)`, `tensor of (float, batch: B, seq: T + 1)`, `tensor of (float, Batch..., In)`, `of (B: dim, H: dim, K: dim, D: dim == H * K)`, `x.reshape of (batch: B, seq: T) ()`, `masked.cast of float ()` — single space around `of`, binary dim ops (`+`, `-`, `*`, `/`, `==`), and after `:` and `,`; no space between `Batch` and `...` (`BIP069-D11` trailing comma rules apply identically in `typeParameters` / `typeArguments`).
* **REPL `classify`:** No new unmatched delimiters are introduced (`()` only), so `BabbleSession.classify` works unchanged.

---

## 6. Dimensional Type System & Algebraic Solver (`BIP033-D2`, `D3`, `D4`, `D6`)

All dimensional type structures live in `org.babblelang.analysis` (AST-free, respecting `BIP027-D3` and the 2,000-LOC ceiling of `BIP027-D9` via dedicated collaborators `DimAlgebra`, `TensorTypes`, and `EinsumChecker`).

### 6.1 Type representation

```java
// Inside org.babblelang.analysis (AST-free):
record Tensor(Type element, Shape shape) implements Type { ... }
record CoreTensor(Type element, Shape shape) implements Type { ... } // `tensor of (...)` factory value

record Shape(List<ShapeItem> items) { ... }

sealed interface ShapeItem {
    record Axis(String label /* nullable */, DimExpr dim) implements ShapeItem {}
    record Spread(ShapeVar var /* null means dyn... */) implements ShapeItem {}
}

record DimVar(Type.SymbolId owner, String name, int index) {}
record ShapeVar(Type.SymbolId owner, String name, int index) {}
record DimConstraint(DimExpr left, DimExpr right) {}

sealed interface DimExpr {
    record Const(long value) implements DimExpr {}          // >= 0
    record Var(DimVar var) implements DimExpr {}            // symbolic dim parameter
    record Dyn() implements DimExpr {}                      // runtime-known single axis
    record Add(DimExpr left, DimExpr right) implements DimExpr {}
    record Sub(DimExpr left, DimExpr right) implements DimExpr {}
    record Mul(DimExpr left, DimExpr right) implements DimExpr {}
    record Div(DimExpr left, DimExpr right) implements DimExpr {}  // floor-div for conv/pool
}
```

* **`Type.Tensor` validity rules:**
  * `element` must be one of the 9 tensor dtypes (`byte`, `short`, `int`, `long`, `float16`, `bfloat16`, `float`, `double`, `bool`) or an in-scope `TypeVar` (rejected at instantiation if bound to a non-dtype such as `string`, `char`, `T?`, or a class).
  * Bare `tensor` without `of` in a type annotation is rejected (`tensor requires at least a dtype argument: tensor of (T, ...)`).
  * At most one `Spread` (`Batch...` or `dyn...`) may appear in a single `Shape` (prevents ambiguous split unification such as `(A..., B...)` matching `(3, 4, 5)`).
  * Duplicate non-null axis labels in the same `Shape` are a **compile error** (`Duplicate axis label in tensor shape: seq`).
  * Constant dim expressions evaluating to `< 0` (e.g., `2 - 5`) are a compile error (`Negative tensor dimension: -3`); `0` is allowed for empty tensors. Constant division by zero (e.g., `N / 0`) is a compile error (`Division by zero in tensor dimension`).
  * `Type.Tensor` has its mutability axis fixed to `const` (`BIP033-D8`, `BIP053`; `mut tensor` is rejected statically, bare return/stored positions default to `const shared`, and `const shared` tensors satisfy `Send`/`Sync`).
  * **Intersections (`BIP022`):** `tensor of ...` is a concrete final value type (not an interface), so it cannot be an operand of `&` (`Only interfaces intersect`).

### 6.2 Algebraic dimension canonicalizer & E-graph solver (`BIP033-D3`)

Dimension equivalence (`d1 == d2`) is checked by a deterministic two-layer solver in `DimAlgebra` with **zero external dependencies**:

1. **Polynomial + rational/floor-div normal form (fast path, covers >95% of checks in nanoseconds):**
   * Every `Add`/`Sub`/`Mul` expression expands and flattens into a canonical sorted sum-of-monomials $\sum_i c_i \prod_j v_{ij}^{e_{ij}} + c_0$ with integer coefficients (`long`, checked for overflow).
   * Constant-fold identities simplify immediately: `x + 0 -> x`, `x - x -> 0`, `x * 1 -> x`, `x * 0 -> 0`, `(a * b) / a -> b` (when $a$ is a positive constant or positive-constrained dim), `(x + c * k) / k -> x / k + c` (for constant $k > 0$), and constant `Div(a, b) -> Math.floorDiv(a, b)`.
   * Example (ResNet same-padding Conv2d): `((H + 2 * 1 - 3) / 1) + 1` normalizes directly to `H`.
   * Example (concat & slice): `(T - 1) + 1` normalizes to `T`; `A + B` equals `B + A`; `(H * K) * B` equals `B * H * K`.
2. **Scoped E-graph equality saturation (`org.babblelang.ir.egraph`, `BIP027-I2`):**
   * When a function, class, or record declares explicit equality constraints — e.g., `of (B: dim, T: dim, H: dim, K: dim, D: dim == H * K)` or `of (M: dim, N: dim, P: dim, Q: dim, M * N == P * Q)` — `DimAlgebra` seeds a small bounded `org.babblelang.ir.egraph.EGraph` (`PrimitiveKind.LONG` `CONST`/`OPAQUE`/`ADD`/`SUB`/`MUL`/`DIV` nodes with a dedicated non-negative dim rewrite rule set, separate from `AlgebraicRules.hirRules()`) with those equalities plus ring/div rewrite rules (`commutativity`, `associativity`, `distributivity`, cancellation) and checks `egraph.areEquivalent(id1, id2)`.
   * Bounds: hard saturation cap (e.g., 512 e-nodes / 8 iterations) guarantees microsecond termination on every input.
   * For `x.reshape of (...) ()`, `DimAlgebra` computes the product of all static dims on both sides and checks `prod(oldShape) == prod(newShape)` in the scoped E-graph (if either side contains `dyn` or `dyn...`, the compiler emits a single runtime element-count / divisibility check).
3. **Unification in `CallSolver`:**
   * Structural matching solves `Var = d` directly.
   * Linear/monomial matching handles common ML splits such as matching `tensor of (float, 768)` against `tensor of (float, H * 64)` → solves `H = 12` (exact integer division; rejects if non-divisible).
   * Matching `(Batch..., In)` against `(B, T, 768)` aligns from the right (suffix `In = 768`, prefix `Batch = (B, T)`); prefix-spread + suffix-axis matching is unique because at most one `Spread` is allowed per `Shape`.
   * Side constraints (`D == H * K`) are verified at every call site once type/dim arguments are solved (`Dimension constraint failed: expected D == H * K, got 768 == 12 * 32`).

### 6.3 Optional nominal axis labels (`BIP033-D6`)

Nominal axis labels give NamedTensor-level protection against axis swaps while keeping positional layout explicit:

|   Source axis   |   Target axis   |                                                                    Static relation                                                                     |
|-----------------|-----------------|--------------------------------------------------------------------------------------------------------------------------------------------------------|
| `batch: B`      | `batch: B`      | **Exact match**                                                                                                                                        |
| `batch: B`      | `seq: B`        | **Compile error** (`Axis label mismatch: expected seq, got batch`) — even if `B` is the same constant `32`!                                            |
| `batch: B`      | `B` (unlabeled) | **Allowed** (covariant label erasure when passing to concrete unlabeled param; **label-preserving** when bound to a polymorphic `dim` or `shape` var!) |
| `B` (unlabeled) | `batch: B`      | **Compile error** (`Missing axis label: expected batch: B, got unlabeled B — use .relabel of (...) ()`)                                                |

**Label preservation through generics:** When `def relu of (T, S: shape) = fn (x: tensor of (T, S...)): tensor of (T, S...)` is called with `tensor of (float, batch: B, seq: T, d: 768)`, `S` captures `(batch: B, seq: T, d: 768)` *with its labels*, so the return type is `tensor of (float, batch: B, seq: T, d: 768)`. Similarly, `def linear of (Batch: shape, In: dim, Out: dim)` preserves all labels inside `Batch`. Explicit `x.relabel of (batch: B, seq: T, d: 768) ()` (zero-copy, pure `nothrow`, compile-time no-op at runtime!) attaches, renames, or strips labels (`x.relabel of (B, T, 768) ()`).

### 6.4 Dynamic dimensions, narrowing, overloads & existential bridging (`BIP033-D4`)

Because `tensor` is immutable (`BIP033-D8`), shape widening is sound in **all** positions (fields, returns, parameters, collections):

* **One-way subtyping:**
  * For every static `DimExpr d`, `d <: dyn` (and `label: d <: label: dyn <: dyn`).
  * Any fixed-rank `Shape` (and any `Shape` with `Batch...`) is a subtype of `(dyn...)`.
  * **`dyn` is NEVER a subtype of any static constant `768` or in-scope symbolic `B`.** Passing `tensor of (float, dyn, 768)` to `fn (x: tensor of (float, 32, 768))` is a compile error (`Dimension mismatch: expected 32, got dyn — narrow with 'is' or 'as'`).
* **Runtime narrowing (`is` and `as`) and `BIP020-D9` unchecked-cast parity:**
  * `x is tensor of (float, 32, 768)` checks runtime dtype, rank (`== 2`), and exact dimensions (`shape[0] == 32 && shape[1] == 768`), narrowing `x` flow-sensitively in the `then` branch (`Narrowing`) with **zero** unchecked warning.
  * `x as tensor of (float, B, dyn, 768)` checks runtime dtype, rank (`== 3`), `shape[0] == B` (using the reified runtime `int` value of in-scope `B`, §9.3), and `shape[2] == 768`, throwing `TensorShapeException` (a subclass of `BabbleException`, catchable via `catch e: exception` per `BIP028-D2`) on mismatch.
  * Because axis labels are erased at runtime (zero runtime overhead), `x is tensor of (float, batch: 32, d: 768)` and `x as tensor of (float, batch: 32, d: 768)` check dtype, rank, and numeric dims at runtime and emit an `Unchecked cast` warning for the erased labels (matching `BIP020-D9` for erased array nullness/generics), unless `x`'s static type already carries those labels; prefer narrowing unlabeled `x as tensor of (float, B, 768)` followed by `.relabel of (batch: B, d: 768) ()` for warning-free code.
* **Overload sets (`BIP021-D10`, `D11`):**
  * Tensors with differing dtypes, ranks, or statically unequal concrete dims (`(float, 3, 4)` vs. `(float, 4, 3)`) are statically disjoint; `(float, dyn, 4)` overlaps `(float, 3, 4)`.
  * Runtime union splits (`BIP021-D11`) distinguish tensors by dtype, rank, and concrete numeric dims, never by erased axis labels.
* **Call-site existential capture (ergonomic single-tensor path):**
  * When calling `f of (B: dim, T: dim)` with `raw: tensor of (float, dyn, dyn, 768)`, if `B` and `T` are each bound by **a single `dyn` argument position** and appear in **no unchecked multi-argument equality constraint**, `CallSolver` binds fresh existential dims `B#1`, `T#1` for the call (passing `raw.dim(0)` and `raw.dim(1)` as runtime dim arguments), and widens any occurrence of `B#1` / `T#1` in the return type back to `dyn`.
  * If **two** `dyn` positions both bind the **same** dim variable `B` (e.g., `crossAttention(rawQ, rawK)` where both `q` and `k` have `dyn` batch), call-site capture is **rejected** (`Cannot unify distinct dyn dimensions for dim B: unpack with .withDims(...) and narrow with 'as'`)!
* **Scoped `withDims` combinator (zero-allocation multi-tensor path):**
  * `raw.withDims(fn of (B: dim, T: dim) (t: tensor of (float, B, T, 768)) -> ( ... ))` binds fresh symbolic `dim` variables to `raw`'s runtime `dyn` positions inside the callback scope, forwarding callback effects via `BIP017` `calling f` (so `withDims` is `pure` when the callback is `pure`, and `-O1` `InlinePass` inlines the `borrow` lambda to zero allocation!).
  * Any symbolic dim introduced by `withDims` that would escape the callback's return type widens cleanly back to `dyn`.
* **Runtime-checked dynamic ops:** When both operands of `+`, `matmul`, `concat`, etc. have `dyn` on a checked axis (e.g., `tensor of (float, dyn, dyn).matmul(tensor of (float, dyn, dyn))`), the operation compiles cleanly and emits a runtime shape check throwing `TensorShapeException` on mismatch.

### 6.5 In-scope `dim` parameters as read-only `int` expressions

In ML code, functions frequently need the numeric value of a symbolic `dim` parameter inside expressions (e.g., `double(K)` for attention scaling $1/\sqrt{K}$, `T - 1` for causal slicing, or `tensor.arange(0, T)`):

* Every in-scope `dim` parameter `K` is bound in `BlockScopes` / `Resolver` as a **read-only `int` value** in expression positions (as well as a `DimVar` in type/dim positions).
* Reassigning a `dim` parameter (`K = 4`) is a compile error (`Cannot reassign dim parameter: K`), matching `for`-loop variables (`BIP013`).
* Reading `K` in a value expression marks `K` as **runtime-needed** in `LoweringAnalyzer` (§9.3).
* In `slice(axis, start, end, step)` and `tensor.arange(start, end, step)`, arguments built purely from `INT` literals, in-scope `dim` parameters, and `+`, `-`, `*`, `/` are extracted directly as static `DimExpr`s by `TensorTypes` (so `x.slice(1, 0, T - 1)` statically has dim `T - 1` and `tensor.arange(0, T)` statically has dim `T`), falling back cleanly to `dyn` for arbitrary runtime `int` expressions.
* By contrast, a `shape` parameter (`Batch: shape`) is NOT an `int` expression; its runtime dims are accessed via a tensor carrying it (`x.shape()`, `x.rank()`) or reified automatically inside `of (Batch..., ...)` factories and `.broadcast of (Batch..., ...) ()` (§9.3).

### 6.6 Cross-module & interactive session persistence (`BIP004`, `BIP005`, `BIP010-D3`)

`DimVar` and `ShapeVar` are keyed by `Type.SymbolId` (identical to `Type.TypeVar` in `BIP010-D3`). `TypedModuleSummary` and `AnalysisSession` persist `DimVar`/`ShapeVar` parameter lists, `List<DimConstraint>`, and `LoweringAnalyzer`'s runtime-needed `reifiedDimMask` / `reifiedShapeMask` alongside function, class, record, interface, and `BIP023` type-alias summaries — completely AST-detached and lock-free.

---

## 7. Immutability, Ownership, Views & `BIP016` Effects (`BIP033-D8`)

### 7.1 Immutable value semantics

`tensor of (T, ...)` is an **immutable value type**, just like `string` and immutable `record`s:

* **Equality, `same`, & hashing:** `a == b` (and `!=`) compares dtype, shape, and elements by value (using Babble's `==` on each scalar, matching `BIP020-D17` NaN / signed-zero semantics). `a.equals(b)` and `a.hashCode()` match `==`, so tensors work safely as `map` keys, `set` elements, and `record` fields. `same(a, b)` checks object identity (as for records); because FBIP reuse (§7.3) only mutates a buffer when zero aliases can exist, `same` remains completely sound.
* **Printing:** `print`/`println`/`toString()` render dtype, shape, and formatted nested slices (truncating cleanly with `...` for large tensors > 1,000 elements so REPL/debugging never floods stdout).
* **`const`-only 2×3 capabilities (`BIP053`):** `Type.Tensor` restricts mutability to `const` (`mut tensor` is rejected statically); bare parameter types default to `const borrowed`, bare return/field types default to `const shared`, and `const shared` tensors satisfy `Send`/`Sync` (`BIP043`) so they pass freely across threads and `pure` closures.

### 7.2 Zero-copy strided views

Because the underlying buffer of an immutable `Tensor` is never mutated while any alias exists, structural operations return **O(1) zero-copy views** sharing the same `TensorStorage` with adjusted `offset`, `shape`, and `strides`:

* `transpose`, `permute`, `slice`, `index`, `broadcast`, `unsqueeze`, `squeeze`, `unfold`, `relabel`, and contiguous `reshape` / `flatten` allocate **zero element storage** and copy **zero bytes**.
* Every view operation is **`pure deterministic`** (`nothrow` whenever static dimensions guarantee validity, such as `transpose`, `permute`, `relabel`, `unsqueeze`, `squeeze` on static `1`, and `broadcast` on static dims).
* Unlike PyTorch, views can **never** silently corrupt another tensor or invalidate a tensor saved for backpropagation.

### 7.3 Strict linear `unique` tracking on immutable tensors & FBIP reuse

Immutable semantics do **not** mean copying 100 MB weight tensors on every SGD/Adam update or intermediate activation. Babble already has `unique`/`MOVED` ownership (`BIP007-I2`, `BIP016`) and `FbipReusePass` (`BIP014-I4`, `O10`), with one critical precision refinement in `EffectChecker`:

* **Integrating `const unique` tracking into `BIP053`'s `ModalKindTable` & `AliasHeap`:**
  Today, deeply immutable values collapse `{const unique, const borrowed, const shared}` when `ModalKindTable.isDeeplyImmutable` is `true` (which disables `move(x)` and lets aliased values satisfy `unique` parameters). On `Type.Tensor`, those two concerns stay cleanly separated:
  1. **`const`-only immutability (`Type.Tensor` allows `const` only):** Reading tensor elements is always `pure deterministic`, and `const shared` satisfies `Send`/`Sync`.
  2. **`ModalKindTable.isDeeplyImmutable(Type.Tensor)` returns `false`:** `AliasHeap` and `CapabilityVerifier` therefore keep `{const unique, const borrowed, const shared}`, `MOVED`, and alias demotion **strictly** separated on tensors!
     * Fresh tensor producers (`.zeros()`, `a + b`, `matmul`, `.fromUnique(move(arr))`, `.builder().build()`) return a `const unique` tensor.
     * Binding `def w = (tensor of (float, 3, 4)).zeros()` gives `w` `const unique` capability in `AliasHeap`.
     * **Aliasing `w` without `move(w)`** (`def alias = w`, passing `w` to a `const shared` param, or taking a zero-copy view `def v = w.transpose(0, 1)`) **demotes `w` from `const unique` to `const shared`**. Aliasing remains 100% legal — it simply removes `unique` permission so `w` can no longer be moved or reused in place!
     * **Zero-copy view ops** (`transpose`, `slice`, `reshape`, `broadcast`, `unfold`, `index`) demote their receiver and return a `const shared` view (`isView = true` at runtime), so a buffer shared with a view is never overwritten in place.
     * **`move(w)`** succeeds iff `w` is still `const unique` (zero live aliases and zero views), marks `w` as `MOVED`, and passes sole buffer ownership into a `const unique` parameter or elementwise consumer.
     * **`const unique` parameter checking** for `Type.Tensor` strictly checks `Capability.UNIQUE` in `CapabilityVerifier` (never bypassing via `isDeeplyImmutable`).
* **`FbipReusePass` (`BIP014-I4`, `O10`) extension (`TensorReuse`):**
  * When an elementwise op (`a + b`, `move(w) - lr * grad`, `x.exp()`, `x.clamp(...)`) or functional slice write (`move(kvCache).sliceUpdate(1, pos, kNew)`) consumes a statically `const unique` operand (`move(w)`, `move(kvCache)`, a fresh intermediate expression, or a reassigned `var` local `w -= lr * grad` whose prior binding is statically unaliased and dead), `FbipReusePass` sets `reuseFirstUnique = true` on `HirExpr.TensorElemOp` / `HirExpr.TensorFusedKernel` / `HirExpr.TensorUpdate`.
  * At runtime, `TensorOps.*Reuse(dst, ...)` verifies `!dst.isView && dst.contiguous && dst.storage.isMutableDenseArray()` (static `CapabilityVerifier` uniqueness guarantees zero live aliases — no runtime reference counting is needed!) and writes the result directly into `dst`'s existing primitive array.
  * In `def sgdStep`: `move(w) - lr * grad` fuses `lr * grad` and writes `w[i] - lr * grad[i]` straight into `w`'s `float[]` — **zero allocation, zero copy, 100% pure functional surface syntax**. Likewise, in Gemma 4 E4B autoregressive decoding, `move(kvCache).sliceUpdate(1, pos, kNew)` writes the new token's K/V slice in place into the owning layer's cache with zero cache copy, while downstream shared-KV layers cleanly take read-only `const borrowed` views of that cache!
* **Zero-copy imperative & `mmap` construction:**
  * **`(tensor of (float, 3, 4)).fromUnique(move(arr))`** (or 1-D `tensor.fromUnique(move(arr))` returning `const unique tensor of (T, dyn)`): transfers a `unique array of T` (`BIP020`) directly into a `const unique tensor` with **zero array copy** (`move(arr)` statically invalidates `arr` in `CapabilityVerifier`, guaranteeing no mutable alias survives; checks `arr.size() == prod(dims)` at runtime).
  * **`(tensor of (bfloat16, Out, In)).fromMmap(region, byteOffset, format)`:** binds a `std/io` `MappedRegion` slice directly into an immutable read-only `Tensor` (`StorageFormat`: `MMAP_F32`, `MMAP_F16`, `MMAP_BF16`, `Q8_0`, `Q4_0`, `Q4_K`, `Q5_K`, `Q6_K`) with zero weight-buffer heap copies.
  * **`(tensor of (float, 3, 4)).builder()`:** returns a `mut unique` mutable `TensorBuilder` (`mut .set(...)`, `mut .fill(...)`, consuming `mut unique .build(): const unique tensor of (float, 3, 4)`) for imperative construction inside `pure` functions (just like local `mut unique` list construction in `BIP053`), transferring the backing primitive array with zero copy on `.build()` and introducing zero new reserved keywords.

### 7.4 Effect and algebraic-property profile (`BIP016` / `BIP019`)

|                                                                                                                                           Operation category                                                                                                                                            |                                `BIP016` Effects                                |             Return ownership             |                                            Notes                                             |
|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------|------------------------------------------|----------------------------------------------------------------------------------------------|
| `.shape()`, `.rank()`, `.size()`, `.dim(axis)`, `.relabel of (...) ()`                                                                                                                                                                                                                                  | `pure nothrow`                                                                 | fresh / preserves receiver               | Fixed metadata; `dim(axis)` `nothrow` when static axis index/label is in range               |
| `.transpose`, `.permute`, `.unsqueeze`, `.broadcast of (...) ()` (static), `.flatten` (static)                                                                                                                                                                                                          | `pure nothrow`                                                                 | non-unique view                          | Zero-copy O(1); demotes receiver's uniqueness                                                |
| `.reshape of (...) ()`, `.slice`, `.index`, `.get`, `.item`, `.squeeze`, `.unfold`, `.repeatInterleave`                                                                                                                                                                                                 | `pure` (`nothrow` if statically proved in-bounds / product-equal)              | non-unique view / scalar                 | Throws `TensorShapeException` or `IndexOutOfBoundsException` on dynamic invalid args         |
| `+`, `-`, `*`, `/`, unary `-`, math ufuncs (`exp`, `log`, `sqrt`, `rsqrt`, `abs`, `sin`, `cos`, `tanh`, `gelu`, `sigmoid`, `silu`, `clamp`), comparisons, reductions, `topk`, `matmul`, `matmulAccum`, `dot`, `einsum`, `contract`, `concat`, `stack`, `gather`, `where`, `sliceUpdate`, `cast of U ()` | `pure` (`nothrow` when static shapes are non-`dyn` & non-empty where required) | `unique`                                 | Eligible for `-O1` fusion & FBIP `TensorReuse` (`sliceUpdate` reuses `move(cache)` in place) |
| `.zeros()`, `.ones()`, `.full(v)`, `.of(...)`, `.fromArray(a)`, `.fromUnique(move(a))`, `.fromMmap(region, off, fmt)`, `.arange`, `.eye`, `.builder()`                                                                                                                                                  | `pure` (`nothrow` on static non-negative dims)                                 | `unique` (`const shared` for `fromMmap`) | `fromArray` reads `a`; `fromUnique` consumes `move(a)`; `fromMmap` borrows/views `region`    |
| `tensor.rand(rng)` (seeded PRNG)                                                                                                                                                                                                                                                                        | `pure` (`mut rng`)                                                             | `unique`                                 | Deterministic given explicit seed/PRNG                                                       |
| `tensor.rand()` (unseeded)                                                                                                                                                                                                                                                                              | `volatile`                                                                     | `unique`                                 | Explicitly marks non-determinism per `BIP016`                                                |
| `.withDims(f)`                                                                                                                                                                                                                                                                                          | `fn calling f` (`BIP017`)                                                      | forwards `f`'s result                    | Zero-allocation once inlined                                                                 |

---

## 8. Operations, Broadcasting, Contractions & `std/nn` Boundary (`BIP033-D9`, `D10`)

### 8.1 Factories and creation

Consistent with `BIP011` collections and `BIP020` arrays (`CoreCollection` + `HasMembers`), tensor factories support both explicit `of` type/shape application and expected-type inference:

```babble
def a = (tensor of (float, 3, 4)).zeros()
def b: tensor of (bfloat16, 3, 4) = tensor.ones()              # shape & dtype from expected type
def c = (tensor of (float, batch: B, d: D)).full(0.5)          # runtime dims B, D passed implicitly
def d = tensor.of(1.0f, 2.0f, 3.0f)                            # tensor of (float, 3)
def e = (tensor of (bfloat16, 3)).of(1.0, 2.0, 3.0)            # contextual literal adaptation + count check
def f = (tensor of (float, 2, 2)).of(1.0, 2.0, 3.0, 4.0)       # flat row-major init (checks 4 == 2 * 2)
def m = tensor.of(tensor.of(1, 2), tensor.of(3, 4))            # nested init: tensor of (int, 2, 2)
def eye = (tensor of (float, N, N)).eye()                      # identity matrix
def idx = tensor.arange(0, T)                                  # tensor of (int, T) (or dyn if runtime end)
def t1 = (tensor of (float, 2, 3)).fromArray(arr)              # copies & checks arr.size() == 6
def t2 = (tensor of (float, 2, 3)).fromUnique(move(arr))       # zero-copy ownership transfer
def t3 = tensor.fromUnique(move(arr))                          # 1-D zero-copy: tensor of (T, dyn)
def w = (tensor of (bfloat16, Out, In)).fromMmap(region, off, StorageFormat.Q4_K) # zero-copy mmap/quantized weight
def bld = (tensor of (float, 2, 3)).builder()                  # mutable TensorBuilder -> .build()
```

*(Note on symbolic dims & shapes at runtime: whenever a factory like `(tensor of (float, B, D)).zeros()` or `(tensor of (float, Batch..., D)).ones()` uses in-scope symbolic `dim`/`shape` variables, the compiler passes their reified runtime `int`/`int[]` values automatically — see §9.3.)*

### 8.2 Structural, view & iteration operations

Axis arguments accept either a **compile-time constant `int` index** (`0`, `1`, `-1` for last axis) OR a **compile-time constant `string` axis label** (`"seqK"`, `"batch"`) when the tensor carries that label (a non-constant `string` variable is a compile error; an unknown label is a compile error `Unknown axis label: nope in ...`). Shape/label-transforming methods use Babble's standard `of (...) ()` type-argument syntax (§5.2).

|                       Operation                       |                                                                                                  Signature / Shape transformation                                                                                                  |          Zero-copy?          |
|-------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|------------------------------|
| `t.shape()` / `t.rank()` / `t.size()` / `t.dim(axis)` | `array of int` / `int` / `long` / `int`                                                                                                                                                                                            | Metadata                     |
| `t.relabel of (...) ()`                               | Attaches, renames, or strips static axis labels (same rank & dims)                                                                                                                                                                 | Yes (compile-time no-op)     |
| `t.reshape of (...) ()`                               | Checks `prod(oldDims) == prod(newDims)` in `DimAlgebra` (allows at most one `dyn` wildcard solved at runtime)                                                                                                                      | Yes if contiguous, else copy |
| `t.flatten(start, end)`                               | Replaces axes `[start..end]` with their algebraic product `D_start * ... * D_end`                                                                                                                                                  | Yes if contiguous            |
| `t.transpose(a, b)` / `t.permute(p0, p1, ...)`        | Swaps axes `a, b` / permutes all axes (preserving labels!)                                                                                                                                                                         | Yes                          |
| `t.unsqueeze(axis)` / `t.squeeze(axis)`               | Inserts an axis of dim `1` / removes an axis statically proved `== 1` (or checks `== 1` on `dyn`)                                                                                                                                  | Yes                          |
| `t.broadcast of (...) ()`                             | Explicitly expands size-`1` or prepended axes to target shape (checked statically)                                                                                                                                                 | Yes (stride `0`)             |
| `t.slice(axis, start, end, step = 1)`                 | For constant/dim-extractable `start`/`end` and static `step > 0`, replaces axis dim `N` with `((end - start) + step - 1) / step` (e.g., `slice(1, 0, T - 1)` → `T - 1`), else `dyn`                                                | Yes                          |
| `t.index(axis, i)`                                    | Removes `axis` (rank - 1); runtime bounds check `0 <= i < dim`                                                                                                                                                                     | Yes                          |
| `t.get(i0, i1, ...)` / `t.item()`                     | Scalar element readout (`T`): requires exact `rank` `int` indices (variadic `int...` on `dyn...`); `t.item()` (or `t.get()`) reads a 0-D scalar tensor                                                                             | Direct array read            |
| `tensor.concat(axis, t1, t2, ...)`                    | Requires all non-`axis` dims equal; output axis dim is `D1 + D2 + ...`                                                                                                                                                             | Allocates contiguous         |
| `tensor.stack(axis, t1, t2, ...)`                     | Requires identical shapes; inserts new axis of constant dim `k` (number of inputs)                                                                                                                                                 | Allocates contiguous         |
| `t.unfold(axis, size, step)`                          | Sliding window view (`size >= 1`, `step >= 1`) replacing `axis` (dim `N`) with two axes: `((N - size) / step) + 1` (preserving `axis`'s label) and `size` (unlabeled) — enables dimensionally-safe `conv2d` & pooling in `std/nn`! | Yes (strided view)           |
| `t.repeatInterleave(axis, repeats)`                   | Repeats each slice along `axis` `repeats` times (`N` → `N * repeats`, preserving label) — enables local 2:1 and global 8:1 Grouped-Query Attention (GQA) KV-head expansion (`H == H_kv * G`)!                                      | Zero-copy view or contiguous |
| `t.sliceUpdate(axis, start, value)`                   | Functional slice replacement along `axis` starting at `start` (checks non-`axis` dims statically); lowers via `FbipReusePass` (`O10`) to an **in-place write** when called on `move(t)` (`const unique` KV-cache updates!)         | In-place on `const unique`   |
| `t.contiguous()`                                      | Returns `t` unchanged if already C-contiguous, else a contiguous copy                                                                                                                                                              | If already contiguous        |
| `for x in t do (...)` (`BIP013`, `BIP069-D3`)         | Iterates slices along axis `0` (yielding `tensor of (T, Rest...)` for rank $\ge 2$, or scalar `T` for 1-D; 0-D rejected statically as non-iterable)                                                                                | Zero-copy slice views        |

### 8.3 Broadcasting rules (`BIP033-D9`)

Elementwise binary operations (`+`, `-`, `*`, `/`, `.eq`, `.ne`, `.lt`, `.le`, `.gt`, `.ge`, `.max`, `.min`, `.pow`) follow a strict, bug-preventing broadcasting decision rule:

```mermaid
flowchart TD
    Start["a op b  (same dtype)"] --> Scalar{"Is either operand\na scalar or 0-D tensor?"}
    Scalar -->|Yes| ScalarBC["Broadcast scalar to other's exact shape\n(preserves all axis labels)"]
    Scalar -->|No| SameShape{"Do a and b have\nidentical rank & dims\n(compatible labels)?"}
    SameShape -->|Yes| Direct["Elementwise op\nResult shape = unified shape"]
    SameShape -->|No| Labeled{"Are BOTH shapes fully labeled,\nis one label-set a subset of the other,\nand does every shared label match\n(equal dim OR static 1 on one side)?"}
    Labeled -->|Yes| LabelBC["Align by axis label & broadcast missing\nor static-1 axes (stride 0)\nResult shape = superset shape with non-1 dims"]
    Labeled -->|No| Error["Compile error:\nShape mismatch (use .broadcast of (...) () explicitly)"]
```

**Why this rule is ideal for ML:**

* `2.0f * x` and `x + 1.0` work effortlessly.
* `(batch: B, seq: T, d: D) + (d: D)` (bias addition), `(batch: B, heads: H, seqQ: T, seqK: T) + (seqQ: T, seqK: T)` (causal attention mask), `logits - logits.max(axis: "seqK")` (missing reduced label), AND `logits - logits.max(axis: "seqK", keepDims: true)` (same label `seqK: 1` → `seqK: T`) all work **implicitly and unambiguously** because every axis identity is explicit.
* `(B, 1) + (B,)` (unlabeled!) is a **compile error**, completely eliminating the infamous silent `(B, B)` outer-product bug; if an outer product is genuinely intended, the programmer writes `a.broadcast of (B, B) () + b.unsqueeze(0).broadcast of (B, B) ()` or uses `tensor.einsum("i,j->ij", a, b)`.

### 8.4 Contractions (`matmul`, `matmulAccum`, `dot`, and compile-time checked `einsum` / `contract`)

* **`.matmul(other)`** (and **`.matmulAccum of Acc (other)`** for explicit mixed-precision accumulation, e.g. `a.matmulAccum of float (b)` accumulating inner products in `float32` while returning `a`'s dtype `bfloat16`/`float16`):
  * 2-D: `(M, K) × (K, N) → (M, N)`.
  * Batched N-D: `(Batch..., M, K) × (Batch..., K, N) → (Batch..., M, N)` (and unbatched weights `(Batch..., M, K) × (K, N) → (Batch..., M, N)`, matching standard ML linear projections).
  * 1-D matrix-vector and vector-matrix forms: `(M, K) × (K) → (M)` and `(K) × (K, N) → (N)`.
  * **Axis label discipline:** the contracted inner axis `K` checks label compatibility (matching labels such as `d: D` × `d: D`, or one/both unlabeled; conflicting labels like `d: D` × `proj: D` are a **compile error**, catching accidental `x.matmul(wo)`!); the output preserves batch labels (`Batch...`), `M`'s label from the left operand, and `N`'s label from the right operand.
* **`.dot(other)` / `.dotScalar(other)`:** 1-D inner product `(K) × (K) → tensor of T` (0-D tensor) or scalar `T`.
* **Compile-time checked `tensor.einsum(spec, t1, t2, ...)`:**
  * `spec` must be a **compile-time constant `string` literal** (e.g., `"bqhd,bkhd->bhqk"`, `"ij,jk->ik"`, `"btd->bd"`).
  * `EinsumChecker` parses `spec` during type checking, verifies that each input term's letter count matches its tensor's rank (supporting `...` ellipsis for rank-polymorphic batch prefixes), unifies every repeated subscript letter across all inputs via `DimAlgebra` (checking both dim equality and label compatibility — catching e.g. `q` having `headDim: 64` and `k` having `headDim: 32` at compile time!), and synthesizes the exact output `Shape` (preserving axis labels when uniquely determined).
  * **Named-axis contraction shorthand:** When inputs have nominal axis labels, `tensor.contract(q, k, "headDim")` (or variadic `tensor.contract(q, k, "heads", "headDim")`) contracts matching labeled axes directly without needing a letter string.

### 8.5 Reductions, indexing, selection, and `cast`

* **Reductions & selection:**
  * `.sum(axis, keepDims = false)`, `.mean(...)`, `.max(...)`, `.min(...)`, `.prod(...)`, `.argmax(axis)` (returns `tensor of (int, ...)`). Omitting `axis` (e.g., `t.sum()`) reduces over all elements to a 0-D scalar tensor `tensor of T` (or `tensor of int` for `argmax`). When `keepDims: true`, the reduced axis stays in place with static dim `1` (preserving its label).
  * `.topk(axis, k)`: returns a `tuple of (tensor of (T, ...k...), tensor of (int, ...k...))` of the top-$k$ values and indices along `axis` (checking `k <= axisDim` statically when known, or at runtime on `dyn`), powering top-$k$ / top-$p$ token sampling.
* **Elementwise math ufuncs:** `.exp()`, `.log()`, `.sqrt()`, `.rsqrt()` (RMSNorm & QK-Norm), `.abs()`, `.sin()`, `.cos()`, `.tanh()` (logit soft-capping & tanh-approx GeLU), `.gelu()` (GeGLU FFN), `.sigmoid()`, `.silu()`, `.clamp(lo, hi)`.
* **Conditional & indexing ops:**
  * `tensor.where(cond: tensor of (bool, S...), x: tensor of (T, S...), y: tensor of (T, S...)): tensor of (T, S...)` (also supports scalar / labeled-subset broadcast).
  * `t.gather(axis, indices: tensor of (int | long, ...))` (embedding lookup & Per-Layer Embeddings `embed_tokens_per_layer` directly over dense or quantized `mmap` tables, checking non-axis dims statically).
  * `t.cast of U ()`: converts dtype `T` → `U` while preserving exact `Shape` and all axis labels.

### 8.6 Clean boundary with `std/nn` (`BIP033-D10`)

The core `tensor` type stays lean and composable. Higher-level ML building blocks live in Babble `std/nn` modules (once `std/` lands), written in pure Babble with full dimensional safety:

* **Activations:** `relu`, `silu`, `gelu`, `sigmoid`, `leakyRelu`, `softmax`, `logSoftmax`
* **Normalization:** `layerNorm`, `rmsNorm`, `batchNorm`
* **Layers:** `Linear`, `Embedding`, `MultiHeadAttention`, `Conv2d` (using `.unfold` + `.matmul`, statically proving output spatial dimensions `((H + 2*P - K) / S) + 1`), `MaxPool2d`, `AvgPool2d`, `Dropout`
* **Losses & optimizers:** `mseLoss`, `crossEntropy`, `sgd`, `adamW` (using `unique` / `move(w)` for zero-copy FBIP updates!)

Where performance matters (e.g., fused `softmax`, `flashAttention`, or im2col-free `conv2d`), `TensorBackend` may expose optional internal kernel hooks that `std/nn` dispatches to when available, falling back seamlessly to the portable pure-Babble implementation.

---

## 9. Runtime Representation, `TensorBackend` SPI & Acceleration (`BIP033-D11`)

### 9.1 Architecture overview

```mermaid
flowchart TB
    Source["Babble Source (.ba)\ntensor of (bfloat16, batch: B, seq: T, d: D)"] --> FrontEnd["Front End (org.babblelang.analysis)\nTypeAnnotations · DimAlgebra (ir.egraph) · TensorTypes · EinsumChecker · EffectChecker"]
    FrontEnd --> Interp["Interpreter\n(parse-tree reference)"]
    FrontEnd --> HIR["HIR & Nanopass Optimizer (org.babblelang.ir.hir / opt)\nElementwise Fusion · E-Graph View Rewrites · SROA (O9) · FBIP TensorReuse (O10)"]
    HIR --> JvmEmit["JVM Bytecode Backend (ASM / BIP018 Class-File API)"]
    HIR --> WasmEmit["BIP025 WebAssembly 3.0 Backend"]
    HIR -. "Optional BIP018 FFM\n(pure nothrow regions)" .-> XlaRegion["StableHLO / XLA (PJRT)\nRegion Backend (deferred)"]
    Interp --> Runtime["java.base-only Runtime (org.babblelang.runtime.tensor)\nTensor · DType · TensorStorage · TensorOps · TensorBuilder"]
    JvmEmit --> Runtime
    XlaRegion -. "opaque buffer handles" .-> Runtime
    Runtime --> SPI["TensorBackend SPI"]
    SPI --> CpuBase["JvmCpuTensorBackend (default, java.base)\nCache-tiled matmul · Contiguous fast-paths"]
    SPI -. "Optional BIP018 target-gated" .-> Simd["VectorApiTensorBackend\n(jdk.incubator.vector SIMD)"]
    SPI -. "Optional BIP018 target-gated" .-> Ffm["PanamaFfmTensorBackend\n(OpenBLAS / cuBLAS / Metal / ONNX)"]
```

### 9.2 `java.base`-only runtime representation (`org.babblelang.runtime.tensor`) & cross-target 64-bit `mmap` API

To satisfy `RuntimeBoundaryTestCase` (zero external dependencies, runs inside standalone `babblec` AOT jars on JDK 25 per [`BIP074`](../04-implemented/bip074_upgrading-minimum-jdk-to-25.md)), handle multi-GB GGUF model files (such as Gemma 4 E4B at ~5–16 GB, exceeding JVM's 2 GB single-array limit), and guarantee 100% deterministic parity across `Interpreter`, `-O0`, `-O1`, `-O2`, and `BIP025` Wasm:

#### Cross-target 64-bit `mmap` API (`org.babblelang.runtime.jvm.mmap` & `std/io`)

Babble exposes a uniform `long`-indexed `MappedRegion` / `MappedFile` (extending `Closer` for `io.using(fs.mmapRead(path), fn (mf: mut MappedFile) -> ...)` compile-time borrow-checked lifetime safety) in `std/io` (`io_core.ba`), backed per target:

|                                          Target                                           |                                                                                                                      Backing implementation                                                                                                                       |                                                                                                                                                                        Key properties                                                                                                                                                                         |
|-------------------------------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **JVM (JDK 25+ via [`BIP074`](../04-implemented/bip074_upgrading-minimum-jdk-to-25.md))** | `FfmMappedRegion` (`org.babblelang.runtime.jvm.mmap`) using `java.lang.foreign.Arena.ofShared()` + `FileChannel.map(MapMode.READ_ONLY, ..., arena)` + `MemorySegment` **directly** (zero `MethodHandle` reflection or JDK 21 chunked `MappedByteBuffer` fallback) | True OS `mmap`, single contiguous 64-bit mapping (zero 2 GB chunking), single-instruction unaligned LE loads (`ValueLayout.JAVA_*_UNALIGNED.withOrder(LITTLE_ENDIAN)`), `load()`/`unload()` OS paging hints, deterministic `Arena.close()` unmapping, and direct `MemorySegment` accessor (`segment()`) for `QuantizationKernels`, Vector API, and FFM.       |
| **`wasm-js` (Node / Browser)**                                                            | Paged 64-bit binary host bridge in `WasmJsGlueGen.java` + `std/io.wasm-js.ba` (`babble_io.mmap_open`, `mmap_size`, `mmap_read_into`, `mmap_close`)                                                                                                                | Backed under Node.js by `fs.openSync` + an LRU cache of fixed-size `Uint8Array` pages via `fs.readSync` at 64-bit offsets (and pluggable in browsers with OPFS `FileSystemSyncAccessHandle` or `Blob`/`ArrayBuffer` slices); transfers bulk byte ranges directly into WasmGC `array of byte` buffers without hex-encoding or loading >4 GB files into memory. |
| **`wasm-bare` / in-memory**                                                               | `BytesMappedRegion` (`io_core.ba`) / `HeapByteMappedRegion` (JVM)                                                                                                                                                                                                 | Zero host imports; keeps in-memory GGUF parsing and unit tests 100% portable.                                                                                                                                                                                                                                                                                 |

#### Strided & quantized `TensorStorage` (`org.babblelang.runtime.tensor`)

```java
// All in org.babblelang.runtime.tensor (java.base only):
public enum DType { BYTE, SHORT, INT, LONG, FLOAT16, BFLOAT16, FLOAT, DOUBLE, BOOL }

public enum StorageFormat {
    DENSE_ARRAY,
    MMAP_F32, MMAP_F16, MMAP_BF16,
    Q8_0, Q4_0, Q4_K, Q5_K, Q6_K
}

public final class TensorShapeException extends BabbleException { ... }

public final class TensorStorage {
    final DType dtype;
    final StorageFormat format;
    final Object backingArray;    // byte[], short[], int[], long[], float[], double[], boolean[] (null if mmap)
    final MappedRegion mapped;    // non-null for zero-copy mmap / quantized GGUF weight storage
    final long mappedByteOffset;
    final long mappedByteLength;
    // Optional opaque backend handle for accelerator-resident buffers (null on CPU baseline)
}

public final class Tensor {
    final TensorStorage storage;
    final long offset;
    final int[] shape;     // defensive / immutable copy
    final long[] strides;  // stride 0 for broadcasted axes!
    final boolean contiguous;
    final boolean isView;  // true for views sharing storage; FBIP reuse requires !isView && contiguous && isMutableDenseArray()
}
```

* **Zero boxing of elements:** Dense elements live in primitive JVM arrays (`short[]` for `FLOAT16` and `BFLOAT16`, `float[]` for `FLOAT`, `double[]` for `DOUBLE`, `boolean[]` for `BOOL`, etc.); read-only GGUF weight tensors attach directly to `MappedRegion` slices with `StorageFormat` (`MMAP_F32`/`MMAP_F16`/`MMAP_BF16`/`Q8_0`/`Q4_0`/`Q4_K`/`Q5_K`/`Q6_K`) while keeping their static Babble compute type (`tensor of (float | bfloat16 | float16, ...)`) unchanged.
* **Stride-0 broadcasting:** `.broadcast of (...) ()` sets the expanded axis's stride to `0` — zero memory allocation, zero copies.
* **`JvmCpuTensorBackend` (default):**
  * Fast contiguous linear-loop paths when `a.contiguous && b.contiguous` (eliminating multi-dimensional index div/mod arithmetic).
  * Cache-blocked / tiled `matmul` (64×64×64 L1-friendly micro-tiles with `ikj` loop order so HotSpot C2 auto-vectorizes the inner loop into AVX2/NEON instructions even on plain JDK 21).
  * **Fused on-the-fly dequantizing GEMV/GEMM & `gather` (`QuantizationKernels`):** reads GGML quantized blocks (`Q8_0`, `Q4_0`, `Q4_K`, `Q5_K`, `Q6_K`) directly from `MappedRegion` row windows (`asByteBuffer` / `MemorySegment`) and accumulates dot products in `float32` with zero intermediate dequantized weight buffers.
  * **Deterministic parallel row-block fan-out:** partitions large GEMV/GEMM output rows across `ForkJoinPool` threads above a work threshold with fixed per-row summation order so `Interpreter`, `-O0`, `-O1`, and `-O2` produce bit-identical results.
* **Pluggable `TensorBackend` SPI:**
  * Internal `TensorBackend` interface (`matmul`, `matmulAccum`, `einsum`, `elementwise`, `reduce`, `topk`, `gather`, `sliceUpdate`, `allocate`, `materialize`) discovered via `ServiceLoader` or explicit `BabbleScriptEngine` configuration, defaulting to `JvmCpuTensorBackend`.
  * **Optional compiled-region hook (`supportsRegions`, `compileRegion`, `executeRegion`):** Graph compilers such as **OpenXLA / StableHLO via PJRT** (`[XLA]`, `[SHLO]`) should *not* be invoked op-by-op (which sacrifices cross-op fusion and adds dispatch overhead). Instead, `TensorBackend` exposes an optional region-compilation capability — defaulting to unsupported on `JvmCpuTensorBackend` — that accepts a serialized whole-region tensor IR payload plus an input `unique`-donation bitmask, executes on opaque `TensorStorage` device handles, and materializes lazily back to primitive arrays only on host reads.
  * Enables `BIP018` editions (`babble-25`, `babble-28`, `babble-29+`) to drop in a `Vector API` SIMD backend, a `java.lang.foreign` (Panama FFM) BLAS / Metal / CUDA backend, or an optional **StableHLO / XLA (PJRT)** region backend without altering a single line of Babble syntax or static types.
* **WebAssembly 3.0 portability (`BIP025`):** Because `Tensor` is a plain immutable struct over flat primitive arrays (`$FloatArray`, `$ShortArray`, `$IntArray`, etc.) and `JvmCpuTensorBackend` uses zero reflection or native code, `BIP025` lowers `Tensor` directly to WasmGC structs + primitive arrays (and pairs with `std/io.wasm-js.ba`'s paged `MappedRegion` host bridge for GGUF loading).

### 9.3 Reified runtime `dim` and `shape` parameters

Polymorphic functions such as:

```babble
def zerosLikeBatch of (Batch: shape, D: dim) = fn (
    x: tensor of (float, Batch..., D)
): tensor of (float, Batch..., D) -> (
    (tensor of (float, Batch..., D)).zeros()
)
```

need the runtime `int` value of `D` and `int[]` values of `Batch` inside their bodies (for `.zeros()`, `as` shape checks, `reshape of (...) ()`, `broadcast of (...) ()`, or expression reads like `double(K)`), even though `D` and `Batch` are type-level parameters.

* **Implicit erased-or-reified lowering:** `LoweringAnalyzer` inspects each polymorphic function / class / record to determine which `dim` and `shape` parameters are **runtime-needed** (used in a factory, `as`/`is` check, `reshape`, `broadcast`, a value expression like `double(K)`, or forwarded to a callee that needs them) vs. **erased** (only used for static checking).
* **Argument-derived extraction optimization:** Whenever a runtime-needed `dim` or `shape` parameter already appears at a fixed position on a non-`dyn...` parameter (e.g., `Batch` in `x: tensor of (float, Batch..., In)`), the callee can read it directly from `x.dim(i)` / `Arrays.copyOf(x.shape, x.rank() - 1)` with **zero** extra call parameters.
* **Hidden leading parameters when not parameter-derivable:** For remaining runtime-needed `dim` / `shape` parameters (e.g., `H` and `K` in `selfAttention` or `T` in `makeCausalMask of (T: dim) = fn (): ...`), `HirBuilder` emits hidden leading unboxed `int` (for `dim`) and `int[]` (for `shape`) parameters on `$spec` / `$direct` (and stores `final int` / `final int[]` fields on compiled generic classes/records), supplied automatically at every call site from compile-time constants (`BIPUSH`/`SIPUSH`/`LDC`), enclosing `dim`/`shape` parameters, or `arg.dim(axis)`!
* Functions whose `dim`/`shape` parameters are never needed at runtime (`def add of (S: shape) = fn (a, b) -> (a + b)`) pass **zero** hidden arguments.

### 9.4 Java interoperability & axioms (`BIP019`, `BIP030`)

* `Tensor` exposes clean `java.base` conversion helpers (`toFloatArray()`, `toDoubleArray()`, `toFloatBuffer()`, `fromFloatArray(float[], int...)`, `fromMapped(MappedRegion, long, StorageFormat, DType, int...)`) so Java libraries and GGUF loaders exchange buffers cleanly.
* On JDK 22+ (`BIP018`), `MappedRegion.nativeSegment()` exposes the underlying `java.lang.foreign.MemorySegment` directly for zero-copy C/BLAS/ONNX/GPU handoff via `std/ffi/c`.
* **Axiom placement (`AxiomsTestCase`):**
  * Top-level scalar conversion built-ins `float16` and `bfloat16` (and updated unions for `byte`, `short`, `long`, `float`, `double`) live in `babble-core/src/main/java/org/babblelang/axioms/builtins.ba`.
  * Java-side contracts for `org.babblelang.runtime.jvm.Float16` and `BFloat16` live in `org/babblelang/runtime/jvm/curated.ba`, for `MappedRegion`/`MappedFile`/`MappedFiles` in `org/babblelang/runtime/jvm/mmap/curated.ba`, and for `Tensor`/`TensorBuilder`/`DType`/`StorageFormat`/`TensorShapeException` in `org/babblelang/runtime/tensor/curated.ba` (so `AxiomsTestCase` stays green with `BuiltinAxioms.EMPTY`!).
  * Core `tensor` type members and factories follow `BIP020` `array`'s core-type profile pattern in `TensorTypes` / `TensorEffectAnalyzer` / `HirPurity`.

---

## 10. Compiler Lowering, Optimizations & Autograd Readiness (`BIP033-D12`, `D13`)

### 10.1 `HIR` representation

`org.babblelang.ir.hir.HirExpr` gains compact, target-neutral nodes (following `BIP014-I1` and `BIP025-I0` target neutrality):

* `HirExpr.Float16Conv` / `HirExpr.BFloat16Conv` / `HirExpr.HalfArith` — lowered to `Float.float16ToFloat` / `Float.floatToFloat16` and inline bit-ops for `bfloat16` (zero wrapper allocation).
* `HirExpr.TensorFactory(DType, FactoryKind, List<HirExpr> dims, List<HirExpr> args)`
* `HirExpr.TensorElemOp(TensorOpKind, DType, List<HirExpr> operands, boolean reuseFirstUnique)` — structured elementwise node enabling fusion and FBIP reuse.
* `HirExpr.TensorFusedKernel(DType, FusedDag dag, List<HirExpr> inputs, boolean reuseFirstUnique)` — emitted by `TensorFusionPass` at `-O1`.
* `HirExpr.TensorViewOp(ViewKind, HirExpr target, ...)` — structured zero-copy view node enabling algebraic simplification.
* `HirExpr.TensorContract(ContractKind /* MATMUL, DOT, EINSUM */, EinsumPlan plan, DType accumDType, List<HirExpr> operands)`
* `HirExpr.TensorReduce(ReduceKind, HirExpr target, int[] axes, boolean keepDims)`
* `HirExpr.TensorUpdate(HirExpr target, int axis, HirExpr start, HirExpr value, boolean reuseFirstUnique)` — functional `sliceUpdate` node lowered in-place by `FbipReusePass` (`O10`) on `const unique` KV caches.
* `HirExpr.TensorShapeCheck(HirExpr target, DType, int expectedRank, List<HirExpr> expectedDims)` — emitted for `is`/`as` and dynamic boundary checks.

All nodes integrate with `HirVerifier`, `HirCanonicalPrinter` (`.batest.md` `-O0`/`-O1` HIR goldens, `BIP029`), and `HirRewriter`.

### 10.2 `-O1` and `-O2` compiler optimizations

1. **Elementwise loop fusion (`TensorFusionPass`, `-O1`):**
   * Chains of pure `TensorElemOp` nodes with single-use `unique` intermediates (e.g., `((x * scale) + bias).exp()`) fuse into a **single `HirExpr.TensorFusedKernel`** (lowering to one tight contiguous primitive loop with zero intermediate array allocations — turning 3 full memory round-trips into 1).
   * Preserves exact IEEE-754 / `bfloat16` eager rounding semantics (no reassociation across floating-point ops).
2. **E-graph tensor view & algebraic simplification (`HirEGraphSimplifyPass`, `-O1`):**
   * Reuses `org.babblelang.ir.egraph` (`BIP027-I2`) for sound view identities:
     * `transpose(transpose(x, a, b), a, b) -> x`
     * `permute(permute(x, p1), p2) -> permute(x, compose(p1, p2))`
     * `reshape(reshape(x, s1), s2) -> reshape(x, s2)`
     * `x.cast of T () -> x` (identity cast)
     * `x.contiguous()` on a known-contiguous `unique` producer → `x`
     * `x.dim(i)` / `x.rank()` / `x.size()` on statically known shapes → compile-time `int`/`long` constants!
   * *(Note: `x.relabel of (...) ()` carries purely static axis labels and is erased directly in `HirBuilder` to `x`, incurring zero runtime cost even at `-O0`.)*
3. **Static shape-check elimination (`-O1`):**
   * Drops redundant runtime shape/dtype assertions when `Type.Tensor` already proves exact static dims (`dyn`-free ops execute with zero runtime shape-validation overhead).
4. **FBIP in-place buffer & KV-cache reuse (`FbipReusePass` `O10`, `-O1`):**
   * Sets `reuseFirstUnique = true` on `TensorElemOp`, `TensorFusedKernel`, and `TensorUpdate` (`sliceUpdate`) whenever the target operand is statically `const unique` and dead after the operation (e.g., `move(w) - lr * grad` or `move(kvCache).sliceUpdate(1, pos, kNew)`), reusing the backing primitive array in place with zero heap allocation (`!dst.isView && dst.contiguous && dst.storage.isMutableDenseArray()`).
5. **Small fixed-shape SROA (`ScalarReplacePass` `O9`, `-O1`/`-O2`):**
   * Non-escaping small fixed-shape tensors (e.g., `Vec of (double, 3)` or `Mat of (float, 4, 4)` with $\le 16$ static elements) can be scalar-replaced into unboxed primitive locals — giving ray-tracer/physics code `record Vec3`-level performance (`BIP014-I4`) directly with `tensor`.
6. **Whole-region lowering readiness for StableHLO / XLA (`§9.2`, `§12`):**
   * Because every structured tensor `HIR` node (§10.1) is pure, alias-free, and statically shaped (or carries explicit symbolic `dim` params), maximal connected `pure nothrow` tensor subgraphs (with any `dyn`/bounds `TensorShapeCheck` hoisted ahead of the region entry to preserve `BIP033-D12` eager error semantics) can be lowered directly to **StableHLO** (`[SHLO]`) and executed through `TensorBackend`'s optional region SPI (`[XLA]`), mapping `EffectChecker`'s static `unique` flags directly to compile-time-verified XLA buffer donation (`SetUpAlias`) with zero runtime tracing and zero graph breaks.

### 10.3 Functional automatic differentiation readiness (`BIP033-D13`)

Automatic differentiation is intentionally left to a dedicated follow-up BIP, and BIP033's design ensures it slots in with zero breaking changes to `Tensor`:

* **No mutable `.grad` or `requiresGrad` fields on `Tensor`:** Core `Tensor` stays a lean, pure, immutable value object.
* **Functional JAX-style AD (`grad(f)`, `valueAndGrad(f)`, `vjp(f, x)`, `jvp(f, x, v)`):** Because Babble functions are pure by default (`BIP016`), tensors are immutable (`BIP033-D8`), and every core tensor primitive has a clean, structured `HIR` node (§10.1) with well-defined vector-Jacobian product (VJP) rules (including `matmul`, `einsum`, `reshape`, `transpose`, `slice`, `concat`, `unfold`, `sum`, `where`, `gather`), a future AD BIP can implement **compile-time source-to-source reverse-mode AD directly on `HIR`** (or a lightweight VJP tracing pass) that preserves 100% static dimensional safety on gradients (`grad` of `fn (x: tensor of (T, S...)): tensor of T` is statically typed as returning `tensor of (T, S...)`) and automatically feeds the generated backward pass through `-O1` fusion and FBIP reuse.

---

## 11. Phased Implementation Plan & Verification

### 11.1 Architectural guardrails & modular collaborator layout

* **Hard 2,000-LOC file-size ceilings (`ArchitectureBoundaryTestCase`):** Because `GRANDFATHERED_CEILINGS` is empty and central front-end files (`TypeAlgebra`, `AliasHeap`, `CallSolver`, `TypeAnnotations`, `TypeChecker`, `Type`) sit near 2,000 LOC, all substantial new logic lives in dedicated AST-free collaborator classes (registered in `AST_FREE_ANALYSIS_CORES` where applicable): `HalfFloatTypes`, `TensorShape`, `DimAlgebra`, `TensorTypes`, `TensorTypeAnnotations`, `TensorTypeAlgebra`, `TensorCallSolver`, `TensorEffectAnalyzer`, `DimReificationAnalyzer`, `EinsumChecker`, `TensorHirBuilder`, `TensorFusionPass`, `TensorViewRules`, `JvmTensorEmitter`, `WasmTensorEmitter`, and `WasmTensorRuntimeGen` — leaving only thin delegation hooks in existing files.
* **`BIP062` `DiagnosticCode` allocations:** `E0240` (tensor shape/rank/dimension mismatch, `dyn` narrowing, `reshape` product mismatch), `E0241` (axis label mismatch, missing/duplicate/unknown axis label), `E0242` (invalid/mixed tensor dtype, `float16`/`bfloat16` mix or literal overflow), `E0243` (invalid `einsum`/`contract` spec or `DimConstraint` violation), and `E0610` (runtime `TensorShapeException` in `RuntimeDiagnosticFormat`), each backed by doctested `--explain` entries in `E02xx_types.md` / `E06xx_runtime.md`.
* **11-engine matrix (`BIP067`) policy:** Full parity across JVM (`interpret`, `-O0`, `-O1`, `-O2`) and Wasm 3.0 (`-O0`, `-O1`, `-O2`) across `P1`–`P5` (including file-backed `Fs.mmapRead` on both JVM and `wasm-js`, and `BytesMappedRegion` on `wasm-bare`); `examples/babblebabble/` parity for `P1`–`P4` (skipping only static-type-error specs until `BIP035-P6`); and file-level `skip` blocks for `interpreter-lean` (implying `verifier-lean`, matching `byte` and `array`) blessed via `-Dbatest.updateSkips=true` and verified with `BatestEngineGate`.

### 11.2 Six-phase roadmap (`BIP033-P1`–`P6`)

Each phase keeps `mvn -B package -PO2` green across all execution modes (`interpret`, `compile -O1`, `compile -O0`, `compile -O2`, `wasm-js -O0`/`-O1`/`-O2`, and `examples/babblebabble/`), `ParserGrammarTestCase` (pure `SLL`), `RuntimeBoundaryTestCase` (`java.base`-only), `ArchitectureBoundaryTestCase`, `AxiomsTestCase`, `-format -check`, and `-Pbatest` (`>= 80%` `.batest.md` / `>= 90%` combined line and branch coverage across all 7 JaCoCo scopes).

|      Phase      |                                       Scope                                       |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      Key Deliverables & Exit Criteria                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
|-----------------|-----------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`BIP033-P1`** | Core `float16` & `bfloat16` scalars                                               | Grammar (`FLOAT16_KW`, `BFLOAT16_KW`, `FLOAT16_LIT`, `BFLOAT16_LIT` with `BIP069-D8` underscores/hex floats + `BIP069-D10` `memberName`), `Formatter`, `SourceTokens`, `Float16`/`BFloat16 extends Number` wrappers & `Float16Cell`/`BFloat16Cell` in `org.babblelang.runtime.jvm`, `HalfFloatTypes` & `PrimitiveKind.binaryPromote` DAG, unboxed `short` lowering with `Bootstrap.typedCallTagged` / `ClassShape` / `$spec$f16`/`$spec$bf16` disambiguation, `BIP061-D4` IEEE-754 scalar comparisons + bit-exact `ENode`/`ENodeConstFolder` updates, contextual literals (`float16` $\pm 65504$ overflow check), `float16(x)`/`bfloat16(x)`, `array of float16`/`bfloat16` (`Float16[]`/`BFloat16[]`), `builtins.ba` & `curated.ba` axioms, Wasm 3.0 & `babblebabble` parity, `.batest.md` specs + HIR goldens.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| **`BIP033-P2`** | Grammar, `Type.Tensor` & `DimAlgebra` front end                                   | `TENSOR` keyword, unified precedence-exact `SLL` `typeArg` & `typeParam` (`dim`, `shape`, `dyn`, postfix `Batch...` unified with `BIP059-D3`, `label: dim`, `D == H * K`, `H == H_kv * G`, single-`INT` `typeArguments`), `TensorShape`, `const`-only `Type.Tensor` (`const shared` bare return/stored default, non-collapsing `ModalKindTable.isDeeplyImmutable == false` + `Send`/`Sync`), `DimAlgebra` (polynomial canonicalizer + bounded `org.babblelang.ir.egraph` equality saturation), `TensorTypes`, `TensorTypeAnnotations`, `TensorTypeAlgebra`, `TensorCallSolver`, directional nominal labels, `dyn` one-way subtyping, `is`/`as` narrowing, call-site single-`dyn` existential capture & `withDims`, in-scope `dim` params as read-only `int` expressions, `TypedTree` & `TypedModuleSummary` persistence, `BIP062` `DiagnosticCode`s (`E0240`–`E0243`, `E0610`) + `--explain` doctests, `ParserGrammarTestCase` pure `SLL` verification.                                                                                                                                                                                                                                                                                                                                                                                     |
| **`BIP033-P3`** | Cross-target `mmap` API, `java.base` Tensor runtime, factories, views & ownership | `org.babblelang.runtime.jvm.mmap` (`MappedRegion`, `MappedFile`, direct JDK 25 `FfmMappedRegion` over `java.lang.foreign.MemorySegment` + `Arena.ofShared()` per `BIP074`, `HeapByteMappedRegion`, `MappedFiles`), `std/io` `MappedRegion`/`MappedFile`/`Fs.mmapRead`/`BytesMappedRegion` across JVM (`io.jvm.ba`), `wasm-js` (paged `node:fs` / browser binary host bridge in `WasmJsGlueGen.java` + `io.wasm-js.ba`), and `wasm-bare`; `org.babblelang.runtime.tensor` (`DType`, `StorageFormat`, `TensorStorage`, `QuantizationKernels` for `Q8_0`/`Q4_0`/`Q4_K`/`Q5_K`/`Q6_K`, `Tensor` with `isView`, `TensorShapeException`, `TensorBackend`, `JvmCpuTensorBackend`, `TensorBuilder`, `exports` + `uses` in `babble-runtime/module-info.java`), `curated.ba` axioms, `DimReificationAnalyzer` & `TensorEffectAnalyzer`, factories (`zeros`, `ones`, `full`, `of`, `fromArray`, `fromUnique`, `fromMmap`, `arange`, `eye`, `rand`, `builder`), structural views & updates (`reshape of (...) ()`, `flatten`, `transpose`, `permute`, `relabel of (...) ()`, `broadcast of (...) ()`, `unsqueeze`, `squeeze`, `slice`, `index`, `get`, `item`, `concat`, `stack`, `unfold`, `repeatInterleave`, `sliceUpdate`, `contiguous`), `BIP013` `for`-loop axis-0 iteration, `AliasHeap` `const unique` tracking, multi-mode `.batest.md` specs. |
| **`BIP033-P4`** | Arithmetic, broadcasting, math, reductions, `topk`, quantized `matmul` & `einsum` | Elementwise `+`, `-`, `*`, `/`, unary `-`, comparisons & math ufuncs (`exp`, `log`, `sqrt`, `rsqrt`, `abs`, `sin`, `cos`, `tanh`, `gelu`, `sigmoid`, `silu`, `clamp`), scalar + labeled-subset (+ same-label-1) broadcasting, reductions (`sum`, `mean`, `max`, `min`, `argmax`, `prod` by `int` index or constant `string` label), `topk(axis, k)`, `gather` (dense & quantized mmap tables), `where`, `cast of U ()`, cache-tiled batched `matmul` & `matmulAccum of Acc` + fused on-the-fly dequantizing GEMV/GEMM (`Q8_0`/`Q4_0`/`Q4_K`/`Q5_K`/`Q6_K`) with deterministic parallel row-block fan-out, `dot`/`dotScalar`, compile-time checked `EinsumChecker` + `tensor.einsum(...)` & labeled `tensor.contract(...)`, multi-mode `.batest.md` specs covering all positive & `BIP062` `diagnostic` golden error cases.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| **`BIP033-P5`** | `HIR` tensor nodes & `-O1`/`-O2` optimizations                                    | Structured `HirExpr.Tensor*` (`TensorFactory`, `TensorElemOp`, `TensorFusedKernel`, `TensorViewOp`, `TensorContract`, `TensorReduce`, `TensorUpdate`, `TensorShapeCheck`) + `HirExpr.Half*` nodes + `HirVerifier`/`HirCanonicalPrinter`, `TensorFusionPass` (`TensorFusedKernel`), `EGraphView` (`HirENodeSupport` `-O1` & `BIP057` `AeGraph` `-O2`) + `TensorViewRules` view & shape-metadata folding, static shape-check elimination, `FbipReusePass` (`O10`) Pattern C `TensorReuse` on `const unique` elementwise ops & KV-cache `sliceUpdate`, small fixed-shape `ScalarReplacePass` (`O9`), `.batest.md` `-O0`/`-O1`/`-O2` HIR goldens & `Benchmarks` entries.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| **`BIP033-P6`** | GGUF v3 inference engine (**Gemma 4 E4B** target), benchmarks & docs promotion    | Standalone dogfood Maven project `examples/gguf_infer/` (built with `babble-maven-plugin` `-O2`, `babble-runtime`-only): complete GGUF v3 binary reader (`gguf.ba`) with zero-copy `MappedFile` + `fromMmap` + `withDims`/`as` binding; SentencePiece/BPE tokenizer (`tokenizer.ba`); dimensionally-safe Gemma 4 E4B & dense Transformer inference engine (`nn.ba`, `model.ba`, `sampler.ba`) implementing Per-Layer Embeddings (`embed_tokens_per_layer` + `per_layer_model_projection`), alternating sliding-window local 2:1 & global 8:1 GQA with dual RoPE and `H == H_kv * G` constraints, shared KV cache layers (`const unique` in-place `sliceUpdate` + read-only `const borrowed` reuse), pre-/post-RMSNorm + QK-Norm, GeGLU FFN, and CLI (`--model /path/to/gemma-4-E4B-Q4_K_M.gguf --prompt "..."`); CI-fast synthetic Gemma 4 E4B & dense GGUF v3 test suite asserting bit-identical logits/tokens across `interpret`, `-O0`, `-O1`, `-O2`, and `babblec` AOT jar (plus `const unique` SGD step test); `Benchmarks` entries; and BIP lifecycle promotion (`04-implemented/bip033_tensors.md`).                                                                                                                                                                                                                                 |

### 11.3 Verification & `BIP032` adversarial soundness plan

* **Per-phase inner loop (`P1`–`P6`):** `-crib` multi-mode parity & coverage probes (`?modes=all&fresh=true&strict=true`), targeted JUnit & boundary suites (`ParserGrammarTestCase`, `ArchitectureBoundaryTestCase`, `AxiomsTestCase`, `FormatterTestCase`), targeted `--coverage-scope` checks (`frontEnd`, `sharedRuntime`, `optimizer`), and preemptive `BIP032` adversarial trials:
  * **P1:** `-0.0f16` vs `+0.0f16`, `NaN` propagation & `BIP061-D4` comparisons, `float16` subnormals/overflow, `bfloat16` RNE tie-to-even rounding, `short` vs `float16` vs `bfloat16` across `invokedynamic`, closures, records, overloads, `any`, `array of`, and `match`.
  * **P2:** `SLL` ambiguity stress tests, equal-size axis swap rejection (`h: 32` vs `w: 32`, `d: D` vs `ple: D_ple`), unlabeled-to-labeled rejection, `dyn` narrowing soundness, shared-`dyn` capture rejection, `D == H * K` / `H == H_kv * G` constraint failures, `mut tensor` rejection, `const unique` aliasing/view demotion & use-after-move.
  * **P3/P4:** view-backed FBIP non-aliasing, `sliceUpdate` uniqueness & bounds checks, `mmap` parity & lifecycle safety (`FfmMappedRegion` over JDK 25 `MemorySegment`/`Arena`, `HeapByteMappedRegion`, `wasm-js` paged `Fs.mmapRead` in Node, `BytesMappedRegion`, large offsets, OOB slices, use-after-`close()`), GGML quantization bit-accuracy (`Q8_0`/`Q4_0`/`Q4_K`/`Q5_K`/`Q6_K`), unlabeled `(B, 1) + (B,)` broadcast rejection, mixed-dtype rejection, `topk` ties/bounds, `einsum` malformed/mismatched subscripts, NaN/Inf reduction parity across all modes.
  * **P5:** fusion with NaN/overflow/exceptions/side-effect ordering (zero FP reassociation drift across `-O0`/`-O1`/`-O2`), FBIP reuse on aliased vs `const unique` KV caches and weights, SROA escaping-tensor soundness.
* **Final milestone verification (`P6`):** `mvn spotless:check`, `-format -check`, `./src/tools/ci_gate.sh --full --dogfood --plugin-its`, `mvn -B -f examples/gguf_infer/pom.xml verify`, `mvn -B -f examples/babblebabble/pom.xml verify`, `mvn -B -f examples/raytracer/pom.xml package` (byte-for-byte `scene.ppm` parity), and manual greedy (`--temp 0.0`) inference verification against a local Gemma 4 E4B GGUF v3 file.

---

## 12. Deferred Follow-Ups

* **Functional Automatic Differentiation BIP:** Compile-time `HIR` reverse-mode / forward-mode AD (`grad`, `valueAndGrad`, `vjp`, `jvp`, `stopGradient`) leveraging `BIP033`'s immutable pure tensors and structured `HIR` ops.
* **User-Level Sub-Byte & Quantized Dtypes:** While `BIP033` supports read-only GGML quantized weight storage (`Q8_0`, `Q4_0`, `Q4_K`, `Q5_K`, `Q6_K`) behind `TensorStorage`, adding first-class user-level sub-byte/unsigned tensor dtypes (`uint8`, `int4`, `fp8_e4m3`, `fp8_e5m2`, `mxfp4`) and quantized training/activation ops remains a clean extension.
* **Multimodal `mmproj` Encoders & Sparse MoE GGUF Architectures:** Extending `examples/gguf_infer/` with vision/video/audio `mmproj` encoders for Gemma 4 E4B and Sparse MoE (`MXFP4_MOE`, hybrid linear-attention) architectures on top of the same `BIP033` tensor and `mmap` engine.
* **Accelerated `TensorBackend` Implementations (`BIP018`):** Target-gated `jdk.incubator.vector` SIMD backend (consuming `MappedRegion.nativeSegment()` directly once Vector API graduates post-Valhalla) and `java.lang.foreign` Panama FFM backends (`std/ffi/c`, OpenBLAS / Apple Accelerate / cuBLAS / Metal / WebGPU) plugged into `BIP033`'s `TensorBackend` SPI.
* **Optional StableHLO / XLA (PJRT) Region Backend (`BIP018`):** Target-gated, zero-tracing `HIR`-to-StableHLO lowering (`[SHLO]`) paired with OpenXLA's C-ABI PJRT plugin runtime (`[XLA]`) via `java.lang.foreign` Panama FFM. Compiles maximal `pure nothrow` tensor regions (hoisting `dyn`/bounds checks ahead of region entry to preserve `BIP033-D12` eager parity), specializes symbolic `dim` regions per concrete shape signature, maps static `const unique` flags directly to compile-time-verified XLA buffer donation, and keeps heavy native XLA libraries strictly outside core `java.base` Babble and default `babblec` jars.
* **`std/nn` Standard Library Module:** Reusable high-level neural network layers, activations, normalizations, `Conv2d`, losses, and optimizers built in pure Babble on top of `BIP033` and Babble's landed `std/...` hierarchy (`BIP051`).
* **Indexing & Slicing Sugar (`BIP008` §5.1):** If Babble later adopts concise indexing syntax for `array`, `list`, `map`, and `string`, it lowers uniformly to `tensor.get(...)` / `tensor.slice(...)`.

---

## 13. References

All external references below were verified against publicly available documentation and peer-reviewed publications:

|      Tag       |                         System / Topic                         |                                                                                                                                                                                                                                                                                                                               Source                                                                                                                                                                                                                                                                                                                                |
|----------------|----------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`[TF16]`**   | TensorFlow dataflow model                                      | Abadi et al., *TensorFlow: A System for Large-Scale Machine Learning* (OSDI 2016) — [USENIX](https://www.usenix.org/conference/osdi16/technical-sessions/presentation/abadi), [PDF](https://files.usenix.org/s3fs-public/cdn/osdi16-abadi.pdf)                                                                                                                                                                                                                                                                                                                                                                                                                      |
| **`[AG19]`**   | TensorFlow AutoGraph                                           | Moldovan et al., *AutoGraph: Imperative-style Coding with Graph-based Performance* (MLSys 2019) — [PDF](https://mlsys.org/Conferences/2019/doc/2019/194.pdf)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| **`[TFG]`**    | `tf.function` & graph semantics                                | TensorFlow Core Guides — [Introduction to graphs and `tf.function`](https://www.tensorflow.org/guide/intro_to_graphs), [Better performance with `tf.function`](https://www.tensorflow.org/guide/function)                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
| **`[JAX18]`**  | JAX tracing JIT design                                         | Frostig, Johnson & Leary, *Compiling machine learning programs via high-level tracing* (SysML 2018) — [PDF](https://cs.stanford.edu/~rfrostig/pubs/jax-mlsys2018.pdf)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| **`[JAXD]`**   | JAX JIT, `jaxpr`, sharp bits & export                          | JAX Documentation — [Just-in-time compilation](https://docs.jax.dev/en/latest/201/jit.html), [The Sharp Bits](https://docs.jax.dev/en/latest/notebooks/Common_Gotchas_in_JAX.html), [The jaxpr language](https://docs.jax.dev/en/latest/601/jaxpr.html), [Shape polymorphism](https://docs.jax.dev/en/latest/export/shape_poly.html)                                                                                                                                                                                                                                                                                                                                |
| **`[XLA]`**    | XLA fusion, passes, aliasing & PJRT                            | OpenXLA Documentation — [XLA architecture](https://openxla.org/xla/architecture), [XLA overview & `jit_compile`](https://openxla.org/xla/tf2xla), [HLO Passes](https://openxla.org/xla/hlo_passes), [Aliasing in XLA](https://openxla.org/xla/aliasing), [PJRT - Uniform Device API](https://openxla.org/xla/pjrt)                                                                                                                                                                                                                                                                                                                                                  |
| **`[SHLO]`**   | StableHLO portability opset                                    | OpenXLA — [StableHLO Specification](https://openxla.org/stablehlo/spec), [openxla/stablehlo](https://github.com/openxla/stablehlo)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| **`[PT24]`**   | PyTorch 2 compiler stack                                       | Ansel et al., *PyTorch 2: Faster Machine Learning Through Dynamic Python Bytecode Transformation and Graph Compilation* (ASPLOS 2024) — [PDF](https://docs.pytorch.org/assets/pytorch2-2.pdf)                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
| **`[PTD]`**    | TorchDynamo, functionalization, dynamic shapes & Named Tensors | PyTorch Documentation — [Dynamo Core Concepts](https://docs.pytorch.org/docs/stable/user_guide/torch_compiler/compile/programming_model.dynamo_core_concepts.html), [Common Graph Breaks](https://docs.pytorch.org/docs/stable/user_guide/torch_compiler/compile/programming_model.common_graph_breaks.html), [Dynamic Shapes](https://docs.pytorch.org/docs/stable/user_guide/torch_compiler/torch.compiler_dynamic_shapes.html), [`torch.func.functionalize`](https://docs.pytorch.org/docs/stable/generated/torch.func.functionalize.html), [Feature classification (Named Tensors Prototype)](https://pytorch.org/blog/pytorch-feature-classification-changes/) |
| **`[MOJO]`**   | Mojo parameterization, ownership, `TileTensor` & MAX Graph     | Modular Documentation — [Parameterization](https://docs.modular.com/mojo/manual/parameters/), [Ownership](https://mojolang.org/docs/manual/values/ownership/), [Using TileTensor](https://max.modular.com/tile-tensor/tensors/), [TileTensor layouts](https://max.modular.com/tile-tensor/layouts/), [Build a model graph with Module](https://max.modular.com/develop/modules/), [Build custom ops](https://max.modular.com/develop/build-custom-ops/)                                                                                                                                                                                                             |
| **`[DEX21]`**  | Dex typed index sets & fusion                                  | Paszke et al., *Getting to the Point: Index Sets and Parallelism-Preserving Autodiff for Pointful Array Programming* (ICFP 2021) — [arXiv](https://arxiv.org/abs/2104.05372)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| **`[FUT17]`**  | Futhark uniqueness & SOAC fusion                               | Henriksen et al., *Futhark: Purely Functional GPU-Programming with Nested Parallelism and In-Place Array Updates* (PLDI 2017) — [PDF](https://elsman.com/pdf/pldi17.pdf)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| **`[FUT21]`**  | Futhark size-dependent types                                   | Henriksen & Elsman, *Towards Size-Dependent Types for Array Programming* (ARRAY@PLDI 2021) — [PDF](https://futhark-lang.org/publications/array21.pdf)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| **`[RUSH19]`** | NamedTensor motivation                                         | Rush, *Tensor Considered Harmful* (Harvard NLP, 2019) — [Blog post](https://nlp.seas.harvard.edu/NamedTensor)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
| **`[EIN22]`**  | Einops notation                                                | Rogozhnikov, *Einops: Clear and Reliable Tensor Manipulations with Einstein-like Notation* (ICLR 2022 Oral) — [OpenReview](https://openreview.net/forum?id=oapKSVM2bcj)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
| **`[JXT]`**    | `jaxtyping` & Python typing limits                             | Kidger, *`jaxtyping`* — [Documentation](https://docs.kidger.site/jaxtyping/), [FAQ (static typing & PEP 646)](https://docs.kidger.site/jaxtyping/faq/)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |
